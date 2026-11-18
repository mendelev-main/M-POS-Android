package com.mendelev.mpos

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.workspace.*
import com.mendelev.mpos.domain.sale.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class CartPartitionRepositoryTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private suspend fun seed(db:CatalogDatabase):WorkspaceSnapshot {
        val c=CatalogRepository(db);c.initialize()
        c.saveProduct(ProductInput("p",null,"Чай",null,"10","2","20",null,true,"product"))
        val w=WorkspaceRepository(db);w.initialize()
        var s=w.snapshot();w.cart(CartAction.Add("p",1,emptySet(),null,"line"),"add",s.cart.sessionId)
        s=w.snapshot();w.cart(CartAction.SetOptions("line","3","Без сахара","d",SaleDiscount("percent","10"),s.cartRevision),"quantity",s.cart.sessionId)
        s=w.snapshot();w.cart(CartAction.SetDetails(OrderDetails("Исходный","delivery",phone="123",customerName="Анна",deliveryTariff=DeliveryCharge("d","Город",500,1)),s.cartRevision),"details",s.cart.sessionId)
        return w.snapshot()
    }
    private suspend fun reject(block:suspend ()->Unit) {assertTrue(runCatching {block()}.exceptionOrNull() is CatalogFailure)}
    @Test fun splitIsDurableIdempotentAndOperationalWithoutStockOrMoneyWrites()=runBlocking {
        val name="partition-${UUID.randomUUID()}.db"
        fun open()=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build()
        var db=open()
        try {
            val before=seed(db);val repo=WorkspaceRepository(db)
            val balance=db.catalog().balance("p");val movements=db.catalog().movementCount("p")
            Administration.session.logout()
            repo.splitOrder(mapOf("line" to "1"),"separate","Новый",before.cartRevision,before.cart.sessionId,"split")
            val after=repo.snapshot();val moved=after.parked.single()
            assertEquals("2",after.cart.lines.single().quantity);assertEquals("1",moved.cart.lines.single().quantity)
            assertEquals(before.cart.details,after.cart.details.copy(deliveryEdited=before.cart.details.deliveryEdited))
            assertEquals("here",moved.cart.details.type);assertNull(moved.cart.details.deliveryTariff);assertEquals("",moved.cart.details.phone)
            assertEquals("Без сахара",moved.cart.lines.single().comment);assertEquals(SaleDiscount("percent","10"),moved.cart.lines.single().discount)
            assertEquals(balance,db.catalog().balance("p"));assertEquals(movements,db.catalog().movementCount("p"));assertTrue(db.sales().history().isEmpty())
            assertEquals(OrderReservations.total(listOf(before.cart)).mapValues {it.value.stripTrailingZeros()},OrderReservations.total(listOf(after.cart,moved.cart)).mapValues {it.value.stripTrailingZeros()})
            repo.splitOrder(mapOf("line" to "1"),"separate","Новый",before.cartRevision,before.cart.sessionId,"split")
            assertEquals(after,repo.snapshot())
            reject {repo.splitOrder(mapOf("line" to "2"),"separate","Новый",before.cartRevision,before.cart.sessionId,"split")}
            db.close();db=open();assertEquals(after,WorkspaceRepository(db).snapshot())
            reject {WorkspaceRepository(db).splitOrder(mapOf("line" to "1"),"other","Новый",before.cartRevision,before.cart.sessionId,"stale")}
        } finally {db.close();context.deleteDatabase(name)}
    }
    @Test fun eachWriteFailureRollsBackBothOrdersAndAllowsSameCommandRetry()=runBlocking {
        for(failAt in 1..3) {
            val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
            try {
                val before=seed(db);var writes=0
                val failed=WorkspaceRepository(db) {if(++writes==failAt) throw java.io.IOException("injected")}
                assertTrue(runCatching {failed.splitOrder(mapOf("line" to "1"),"new","Новый",before.cartRevision,before.cart.sessionId,"split")}.isFailure)
                assertEquals(before,WorkspaceRepository(db).snapshot());assertNull(db.catalog().result("split"))
                WorkspaceRepository(db).splitOrder(mapOf("line" to "1"),"new","Новый",before.cartRevision,before.cart.sessionId,"split")
                assertEquals(1,WorkspaceRepository(db).snapshot().parked.size)
            } finally {db.close()}
        }
    }
    @Test fun unpaidCheckoutIsInvalidatedAtomicallyButPaidPartsBlockPartition()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            var before=seed(db);val shift=ShiftRepository(db);shift.initializeCashierFixture();var sh=shift.snapshot();shift.open("open",0,null,sh.ownerId);sh=shift.snapshot()
            val checkout=CheckoutRepository(db)
            val saved=checkout.save(0,CheckoutDraft("pay",before.cart.sessionId,before.cartRevision,sh.active!!.id,sh.revision,sh.ownerId,
                discounts=before.sourceDiscounts,delivery=before.sourceDelivery,parts=listOf(PaymentInput("card",3200))))
            assertNotNull(checkout.load())
            val failure=WorkspaceRepository(db) {throw java.io.IOException("injected")}
            assertTrue(runCatching {failure.splitOrder(mapOf("line" to "1"),"new","Новый",before.cartRevision,before.cart.sessionId,"split")}.isFailure)
            assertEquals(saved,checkout.load());assertEquals(before,WorkspaceRepository(db).snapshot())
            WorkspaceRepository(db).splitOrder(mapOf("line" to "1"),"new","Новый",before.cartRevision,before.cart.sessionId,"split")
            assertNull(checkout.load());assertEquals(saved.revision+1,checkout.revision())
            before=WorkspaceRepository(db).snapshot();sh=shift.snapshot()
            val next=checkout.save(checkout.revision(),CheckoutDraft("split-pay",before.cart.sessionId,before.cartRevision,sh.active!!.id,sh.revision,sh.ownerId,
                discounts=before.sourceDiscounts,delivery=before.sourceDelivery,parts=listOf(PaymentInput("card",1000),PaymentInput("card",1300))))
            SplitPaymentRepository(db).confirm(next,0,0)
            val paid=SplitPaymentRepository(db).load()!!
            reject {WorkspaceRepository(db).splitOrder(mapOf("line" to "1"),"third","Третий",before.cartRevision,before.cart.sessionId,"blocked")}
            assertEquals(before,WorkspaceRepository(db).snapshot());assertEquals(paid,SplitPaymentRepository(db).load())
        } finally {db.close()}
    }
    @Test fun invalidSelectionAndActiveOnlineOrderLeaveDocumentsUnchanged()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val before=seed(db);val w=WorkspaceRepository(db)
            for(selection in listOf(emptyMap(),mapOf("line" to "3"),mapOf("line" to "4"))) {
                reject {w.splitOrder(selection,"new","Новый",before.cartRevision,before.cart.sessionId,"invalid-$selection")}
                assertEquals(before,w.snapshot())
            }
            val online=OnlineAcceptance("o","external",before.cart.sessionId,"a".repeat(64),"dataset","15m",true,false,false,false)
            db.workspace().put(WorkspaceDocument(OnlineOrderCodec.PREFIX+before.cart.sessionId,1,OnlineOrderCodec.encode(listOf(online))))
            reject {w.splitOrder(mapOf("line" to "1"),"new","Новый",before.cartRevision,before.cart.sessionId,"online")}
            assertEquals(before,w.snapshot())
        } finally {db.close()}
    }
    @Test fun preparedPaymentOfAnotherParkedOrderIsPreserved()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val first=seed(db);val shifts=ShiftRepository(db);shifts.initializeCashierFixture();var sh=shifts.snapshot();shifts.open("open",0,null,sh.ownerId);sh=shifts.snapshot()
            val checkout=CheckoutRepository(db)
            val saved=checkout.save(0,CheckoutDraft("pay-a",first.cart.sessionId,first.cartRevision,sh.active!!.id,sh.revision,sh.ownerId,
                discounts=first.sourceDiscounts,delivery=first.sourceDelivery,parts=listOf(PaymentInput("card",3200))))
            val w=WorkspaceRepository(db);w.park(first.cartRevision,first.cart.sessionId,"А","park-a")
            var b=w.snapshot();w.cart(CartAction.Add("p",1,emptySet(),null,"line-b"),"add-b",b.cart.sessionId)
            b=w.snapshot();w.cart(CartAction.SetQuantity("line-b","3",b.cartRevision),"qty-b",b.cart.sessionId)
            b=w.snapshot();w.splitOrder(mapOf("line-b" to "1"),"new-b","Б",b.cartRevision,b.cart.sessionId,"split-b")
            assertEquals(saved,checkout.load());assertEquals(2,w.snapshot().parked.size)
        } finally {db.close()}
    }

}

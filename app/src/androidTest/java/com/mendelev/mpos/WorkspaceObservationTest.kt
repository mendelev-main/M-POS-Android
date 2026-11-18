package com.mendelev.mpos

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.workspace.*
import com.mendelev.mpos.domain.sale.*
import com.mendelev.mpos.domain.warehouse.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean

class WorkspaceObservationTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private fun memory(counter: AtomicInteger=AtomicInteger())=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java)
        .setQueryCallback({sql,_->if(sql=="SELECT * FROM products") counter.incrementAndGet()},Executor {it.run()}).build()
    private suspend fun seed(db: CatalogDatabase,name: String="Товар"): WorkspaceRepository {
        val r=WorkspaceRepository(db);r.initialize()
        CatalogRepository(db).saveProduct(ProductInput("p",null,name,null,"2","1","10",null,true,"create"))
        return r
    }
    private val all get()=WorkspaceObservationReader.TABLES.toSet()
    @Test fun cartAndForeignDocumentsReuseCatalogWhileMetadataPayloadChangesInvalidateIt()=runBlocking {
        val count=AtomicInteger();val db=memory(count)
        try {
            val repo=seed(db);val reader=WorkspaceObservationReader(db);val first=reader.read(all)!!
            assertEquals(db.legacyWorkspaceOracle(),first)
            repo.cart(CartAction.Add("p",1,emptySet(),null,"line"),"add",first.cart.sessionId)
            count.set(0)
            val next=reader.read(setOf("workspace_documents"))!!
            assertEquals(0,count.get());assertSame(first.products,next.products);assertSame(first.graph,next.graph)
            assertEquals(db.legacyWorkspaceOracle(),next)
            for(key in listOf("settings:telegram","suppliers","receivings","inventory","cash-entry:junk","backend-online:junk","web-receipt:junk","loyalty-result:junk","web-original-source:orphan")) {
                db.workspace().put(WorkspaceDocument(key,1,"x".repeat(3*1024*1024)))
                count.set(0);assertNull(reader.read(setOf("workspace_documents")));assertEquals(0,count.get())
            }
            val key=ProductDetailsCodec.PREFIX+"p"
            for(symbol in listOf("⭐","✨")) {
                db.workspace().put(WorkspaceDocument(key,1,ProductDetailsCodec.encode("p",ProductDetails(symbol=symbol))))
                val changed=reader.read(setOf("workspace_documents"))!!
                assertEquals(symbol,changed.products.single().symbol);assertEquals(db.legacyWorkspaceOracle(),changed)
            }
        } finally {db.close()}
    }
    @Test fun cancelledCatalogReadRetainsDirtyDependenciesAndCommandsAlwaysReadFresh()=runBlocking {
        val db=memory();val entered=CompletableDeferred<Unit>();val block=AtomicBoolean(false)
        try {
            val repo=seed(db)
            val reader=WorkspaceObservationReader(db) {if(block.getAndSet(false)) {entered.complete(Unit);awaitCancellation()}}
            val first=reader.read(all)!!
            db.catalog().updateProduct(db.catalog().product("p")!!.copy(name="Новое имя",price="3"))
            block.set(true)
            val job=launch(Dispatchers.IO) {reader.read(setOf("products"))}
            withTimeout(15_000) {entered.await()};job.cancelAndJoin()
            db.catalog().updateBalance(db.catalog().balance("p")!!.copy(quantity="7",revision=2))
            val next=reader.read(setOf("stock_balances"))!!
            assertEquals("Новое имя",next.products.single().name);assertEquals(db.legacyWorkspaceOracle(),next)
            // A rollback must not publish temporary catalogue/balance values into the cache.
            runCatching {db.withTransaction {db.catalog().updateProduct(db.catalog().product("p")!!.copy(name="Откат"));error("injected rollback")}}
            assertNull(reader.read(setOf("products")))
            db.catalog().updateBalance(db.catalog().balance("p")!!.copy(quantity="6",revision=3))
            val fresh=repo.snapshot() // Before delivering any invalidation to the observation cache.
            assertEquals("6".toBigDecimal(),fresh.balances.getValue("p"));assertEquals("Новое имя",fresh.products.single().name)
            assertEquals(fresh,reader.read(setOf("stock_balances")))
            assertEquals("Товар",first.products.single().name)
        } finally {db.close()}
    }
    @Test fun actualFlowTracksRecipeModifierAndBalanceChangesWithoutParentRevisionBumps()=runBlocking {
        val db=memory();val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        try {
            val repo=seed(db)
            CatalogRepository(db).saveProduct(ProductInput("dish",null,"Блюдо",null,"5","0","0",null,false,"dish",type="composite",components=listOf(IngredientInput("p","1","piece"))))
            val observed=repo.observe().stateIn(scope,SharingStarted.Eagerly,null)
            suspend fun waitFor(test: (WorkspaceSnapshot)->Boolean)=withTimeout(15_000) {observed.filterNotNull().first(test)}
            val first=waitFor {it.products.size==2}
            db.withTransaction {db.catalog().clearRecipe("dish");db.catalog().insertComponents(listOf(RecipeComponentEntity("dish",0,"p","2","piece")))}
            val changed=waitFor {it.graph!=first.graph};assertEquals(db.legacyWorkspaceOracle(),changed)
            val before=changed.products
            db.catalog().insertModifierGroups(listOf(ModifierGroupEntity("dish","g","Соус",0,1,0)))
            val groups=waitFor {it.products.first {p->p.id=="dish"}.groups.isNotEmpty()}
            assertNotEquals(before,groups.products)
            db.catalog().insertModifierOptions(listOf(ModifierOptionEntity("dish","o","g","p","","1","1",0)))
            val options=waitFor {it.products.first {p->p.id=="dish"}.groups.single().options.isNotEmpty()}
            assertEquals(db.legacyWorkspaceOracle(),options)
            db.withTransaction {db.catalog().updateBalance(db.catalog().balance("p")!!.copy(quantity="4",revision=2))}
            val balance=waitFor {it.balances["p"]=="4".toBigDecimal()}
            assertSame(options.graph,balance.graph);assertEquals(db.legacyWorkspaceOracle(),balance)
            val availability=WorkspaceAvailability(balance.products,balance.graph,balance.cart,balance.balances,balance.parked.map {it.cart})
            assertEquals(0,"2".toBigDecimal().compareTo(availability.physicalStockLabel("dish").replace(',','.').toBigDecimal()))
        } finally {scope.cancel();scope.coroutineContext.job.join();db.close()}
    }
    @Test fun salesRefundManualReceivingAndInventoryRefreshObservedStock()=runBlocking {
        val db=memory();val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        try {
            val repo=seed(db);val shifts=ShiftRepository(db);shifts.initializeCashierFixture();val initial=shifts.snapshot();shifts.open("open",initial.revision,null,initial.ownerId)
            val observed=repo.observe().stateIn(scope,SharingStarted.Eagerly,null)
            suspend fun stock(id: String,value: String)=withTimeout(20_000) {observed.filterNotNull().first {it.balances[id]?.compareTo(value.toBigDecimal())==0}}
            var w=stock("p","10");repo.cart(CartAction.Add("p",1,emptySet(),null,"line"),"add",w.cart.sessionId)
            w=repo.snapshot();val s=shifts.snapshot()
            val checkout=CheckoutRepository(db);val draft=checkout.save(checkout.revision(),CheckoutDraft("sale",w.cart.sessionId,w.cartRevision,s.active!!.id,s.revision,s.ownerId,parts=listOf(PaymentInput("cash",200,200))))
            val sale=SaleRepository(db);val id=sale.commit(draft);assertEquals(db.legacyWorkspaceOracle(),stock("p","9"));sale.acknowledge(id)
            RefundRepository(db).let {it.commit("refund",it.preview(id,s.ownerId))};stock("p","10")
            val p=db.catalog().product("p")!!;val b=db.catalog().balance("p")!!
            CatalogRepository(db).saveProduct(ProductInput("p",p.revision,p.name,null,p.price,p.cost,"8",b.revision,true,"manual"));stock("p","8")
            val invoice=standaloneInvoice(db,"observed",openShift=true)
            val receiving=ReceivingRepository(db);val rs=receiving.snapshot()
            receiving.commit(ReceivingCommand("save",rs.ownerId,invoice.key,0,invoice))
            ReceivingPostingRepository(db).commit(ReceivingPostCommand("post",rs.ownerId,1,invoice))
            stock("p-observed","20")
            val inventory=InventoryRepository(db,generation="observation");var inv=inventory.snapshot();val product=inv.products.single {it.id=="p-observed"}
            inventory.commit(InventoryCommand("config",inv.ownerId,inv.revision,InventoryAction.Configure(InventoryConfig(true,"monthly",setOf(product.id)))))
            inv=inventory.snapshot();inventory.commit(InventoryCommand("start",inv.ownerId,inv.revision,InventoryAction.Start("inventory","adhoc")))
            inv=inventory.snapshot();val counted=inv.products.single {it.id==product.id}
            inventory.commit(InventoryCommand("count",inv.ownerId,inv.revision,InventoryAction.Count("inventory",counted,"7","observation")))
            inv=inventory.snapshot();inventory.commit(InventoryCommand("fix",inv.ownerId,inv.revision,InventoryAction.Fix("inventory",counted.id,"observation")))
            assertEquals(db.legacyWorkspaceOracle(),stock(product.id,"7"))
        } finally {scope.cancel();scope.coroutineContext.job.join();db.close()}
    }
    @Test fun partialPaymentCacheCannotBypassFreezeAndFinalSaleStillRefreshesStock()=runBlocking {
        val db=memory()
        try {
            val repo=seed(db);val shift=ShiftRepository(db);shift.initializeCashierFixture();val before=shift.snapshot();shift.open("open",before.revision,null,before.ownerId)
            var w=repo.snapshot();repo.cart(CartAction.Add("p",1,emptySet(),null,"line"),"add",w.cart.sessionId)
            w=repo.snapshot();val sh=shift.snapshot();val checkout=CheckoutRepository(db)
            val saved=checkout.save(checkout.revision(),CheckoutDraft("split-sale",w.cart.sessionId,w.cartRevision,sh.active!!.id,sh.revision,sh.ownerId,parts=listOf(PaymentInput("cash",100,100),PaymentInput("card",100))))
            val reader=WorkspaceObservationReader(db);val first=reader.read(all)!!
            val split=SplitPaymentRepository(db);split.confirm(saved,0,0)
            assertEquals(first,db.legacyWorkspaceOracle());assertNull(reader.read(setOf("workspace_documents")))
            assertTrue(runCatching {repo.cart(CartAction.Clear(first.cartRevision),"forbidden",first.cart.sessionId)}.exceptionOrNull() is CatalogFailure)
            assertEquals("10",db.catalog().balance("p")!!.quantity)
            split.confirm(saved,1,1);SaleRepository(db).commit(saved)
            val paid=reader.read(setOf("workspace_documents","stock_balances","receipts"))!!
            assertEquals("9".toBigDecimal(),paid.balances["p"]);assertTrue(paid.cart.lines.isEmpty());assertEquals(db.legacyWorkspaceOracle(),paid)
        } finally {db.close()}
    }
    @Test fun foreignConnectionDataVersionInvalidatesEqualRevisionCatalog()=runBlocking {
        val name="workspace-observe-${java.util.UUID.randomUUID()}.db"
        val db=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build()
        try {
            seed(db);val reader=WorkspaceObservationReader(db);reader.read(all)
            context.openOrCreateDatabase(name,android.content.Context.MODE_PRIVATE,null).use {other->
                other.execSQL("UPDATE products SET name='Внешнее изменение' WHERE id='p'")
            }
            val refreshed=reader.read(emptySet())!!
            assertEquals("Внешнее изменение",refreshed.products.single().name);assertEquals(db.legacyWorkspaceOracle(),refreshed)
        } finally {db.close();context.deleteDatabase(name)}
    }
    @Test fun oversizedRawInputsBypassCacheWithoutChangingSnapshot()=runBlocking {
        val count=AtomicInteger();val db=memory(count)
        try {
            seed(db);val reader=WorkspaceObservationReader(db,maxInputChars=0)
            val first=reader.read(all)!!;count.set(0)
            val again=reader.read(emptySet())!!
            assertEquals(1,count.get());assertNotSame(first.products,again.products)
            assertEquals(first,again);assertEquals(db.legacyWorkspaceOracle(),again)
        } finally {db.close()}
    }
    @Test fun rapidTransactionsPublishFinalCatalogBalanceAndCartTogether()=runBlocking {
        val db=memory();val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        try {
            val repo=seed(db);val observed=repo.observe().stateIn(scope,SharingStarted.Eagerly,null)
            withTimeout(15_000) {observed.filterNotNull().first()}
            repeat(30) {i->db.withTransaction {
                val p=db.catalog().product("p")!!;val b=db.catalog().balance("p")!!
                db.catalog().updateProduct(p.copy(name="Товар $i",revision=p.revision+1))
                db.catalog().updateBalance(b.copy(quantity=(100+i).toString(),revision=b.revision+1))
                val doc=db.workspace().document("current")!!;val cart=WorkspaceCodec.cart(doc.payload)
                db.workspace().put(doc.copy(revision=doc.revision+1,payload=WorkspaceCodec.cart(cart.copy(details=cart.details.copy(label="Заказ $i")))))
            }}
            val final=withTimeout(15_000) {observed.filterNotNull().first {it.products.single().name=="Товар 29" && it.balances["p"]=="129".toBigDecimal() && it.cart.details.label=="Заказ 29"}}
            assertEquals(db.legacyWorkspaceOracle(),final)
        } finally {scope.cancel();scope.coroutineContext.job.join();db.close()}
    }
    @Test fun collectorRestartAndDifferentDatasetWithEqualRevisionsNeverReuseOldCatalog()=runBlocking {
        val first=memory();val second=memory()
        try {
            val a=seed(first,"Первая база");val b=seed(second,"Вторая база")
            assertEquals(first.catalog().product("p")!!.revision,second.catalog().product("p")!!.revision)
            val old=withTimeout(15_000) {a.observe().first()};val fresh=withTimeout(15_000) {b.observe().first()}
            assertEquals("Первая база",old.products.single().name);assertEquals("Вторая база",fresh.products.single().name)
            assertNotSame(old.products,fresh.products)
            assertEquals(first.legacyWorkspaceOracle(),withTimeout(15_000) {a.observe().first()})
        } finally {first.close();second.close()}
    }
}

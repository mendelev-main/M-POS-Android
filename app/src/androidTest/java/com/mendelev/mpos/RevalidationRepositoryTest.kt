package com.mendelev.mpos

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.workspace.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class RevalidationRepositoryTest {
    @Test fun recipeMassToOnePieceRefreshesCurrentAndParkedAtomicallyWithoutChangingQuantitiesOrStock()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),CatalogDatabase::class.java).build()
        try {
            val catalog=CatalogRepository(db);val workspace=WorkspaceRepository(db);workspace.initialize()
            catalog.saveProduct(ProductInput("milk",null,"Молоко",null,"1","0.01","2000",null,true,"ingredient",unit="g",displayUnit="g"))
            val original=ProductInput("meal",null,"Блюдо",null,"12","0","0",null,false,"recipe",type="composite",unit="g",displayUnit="g",recipeYield="300",
                components=listOf(IngredientInput("milk","300","g")),details=ProductDetails(sellingBasis="recipe-batch",recipeYieldManual=true))
            catalog.saveProduct(original)
            var state=workspace.snapshot()
            workspace.cart(CartAction.Add("meal",1,emptySet(),null,"parked-line"),"parked-add",state.cart.sessionId)
            state=workspace.snapshot();workspace.cart(CartAction.Step("parked-line",1),"two-portions",state.cart.sessionId)
            state=workspace.snapshot();workspace.park(state.cartRevision,state.cart.sessionId,"Две порции","park")
            state=workspace.snapshot();workspace.cart(CartAction.Add("meal",1,emptySet(),null,"current-line"),"current-add",state.cart.sessionId)
            val before=workspace.snapshot();val balance=db.catalog().balance("milk");val movements=db.catalog().movementCount("milk")
            val change=original.copy(expectedRevision=1,unit="piece",displayUnit="piece",recipeYield="1",commandId="to-piece")
            try {CatalogRepository(db,afterProductWrite={error("fixture disk failure")}).saveProduct(change);fail()} catch(_:IllegalStateException) { }
            assertEquals(before,workspace.snapshot());assertEquals("g",db.catalog().product("meal")!!.unit)
            catalog.saveProduct(change)
            val after=workspace.snapshot()
            assertEquals("piece",after.cart.lines.single().unit);assertEquals("1",after.cart.lines.single().quantity)
            assertEquals("piece",after.parked.single().cart.lines.single().unit);assertEquals("2",after.parked.single().cart.lines.single().quantity)
            assertEquals("12",after.cart.lines.single().unitPrice);assertEquals("12",after.parked.single().cart.lines.single().unitPrice)
            assertEquals(before.cart.sessionId,after.cart.sessionId);assertEquals(before.parked.single().id,after.parked.single().id)
            assertEquals(0,CartEngine.reserved(before.cart).getValue("milk").compareTo(CartEngine.reserved(after.cart).getValue("milk")))
            assertEquals(0,CartEngine.reserved(before.parked.single().cart).getValue("milk").compareTo(CartEngine.reserved(after.parked.single().cart).getValue("milk")))
            assertEquals(balance,db.catalog().balance("milk"));assertEquals(movements,db.catalog().movementCount("milk"))
            assertEquals("1",db.catalog().product("meal")!!.recipeYield)
            catalog.saveProduct(change);assertEquals(after,workspace.snapshot())
        } finally {db.close()}
    }
    private fun preview(s: WorkspaceSnapshot)=CartRevalidator.preview(s.cart,s.products,s.graph,s.balances,OrderReservations.total(s.parked.map {it.cart}))
    @Test fun catalogueSaveRefreshesCurrentAndParkedAtomicallyAndRepeatDoesNotRefreshTwice() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),CatalogDatabase::class.java).build()
        try {
            val c=CatalogRepository(db);val r=WorkspaceRepository(db);r.initialize()
            val p=ProductInput("p",null,"Чай",null,"2","1","10",null,true,"create")
            c.saveProduct(p);var s=r.snapshot()
            r.cart(CartAction.Add("p",1,emptySet(),null,"a"),"add-a",s.cart.sessionId)
            s=r.snapshot();r.park(s.cartRevision,s.cart.sessionId,"Первый","park")
            s=r.snapshot();r.cart(CartAction.Add("p",1,emptySet(),null,"b"),"add-b",s.cart.sessionId)
            val before=r.snapshot();val change=p.copy(expectedRevision=1,stockEdited=false,price="3",commandId="change")
            try {CatalogRepository(db,afterProductWrite={throw IllegalStateException("disk")}).saveProduct(change);fail()} catch(_:IllegalStateException) {}
            assertEquals(before,r.snapshot())
            c.saveProduct(change);val after=r.snapshot()
            assertEquals("3",after.cart.lines.single().unitPrice)
            assertEquals("3",after.parked.single().cart.lines.single().unitPrice)
            assertEquals("10",db.catalog().balance("p")!!.quantity)
            c.saveProduct(change);assertEquals(after,r.snapshot())
        } finally {db.close()}
    }
    @Test fun confirmIsAtomicRejectsChangedPreviewAndReplaysAfterOwnerChanged() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),CatalogDatabase::class.java).build()
        try {
            val catalog=CatalogRepository(db);catalog.initialize()
            val input=ProductInput("p",null,"Чай",null,"2","1","10",null,true,"create")
            catalog.saveProduct(input);val repo=WorkspaceRepository(db);repo.initialize();var s=repo.snapshot()
            repo.cart(CartAction.Add("p",1,emptySet(),null,"line"),"add",s.cart.sessionId)
            catalog.saveProduct(input.copy(expectedRevision=1,stockEdited=false,price="3",commandId="price"))
            s=repo.snapshot();val plan=preview(s);val original=s
            try {WorkspaceRepository(db) {throw IllegalStateException("disk")}.revalidate(s.cartRevision,s.cart.sessionId,plan.token,"fault");fail()} catch(_:IllegalStateException) {}
            assertEquals(original,repo.snapshot());assertNull(db.catalog().result("fault"))
            catalog.saveProduct(input.copy(expectedRevision=2,stockEdited=false,price="4",commandId="price-again"))
            try {repo.revalidate(s.cartRevision,s.cart.sessionId,plan.token,"stale");fail()} catch(_:CatalogFailure) {}
            assertEquals("4",repo.snapshot().cart.lines.single().unitPrice)
            s=repo.snapshot();val token=preview(s).token
            repo.revalidate(s.cartRevision,s.cart.sessionId,token,"confirm")
            assertEquals("4",repo.snapshot().cart.lines.single().unitPrice)
            assertEquals(original.cart.sessionId,repo.snapshot().cart.sessionId)
            assertEquals("10",db.catalog().balance("p")!!.quantity);assertEquals(1,db.catalog().movementCount("p"))
            val now=repo.snapshot();repo.park(now.cartRevision,now.cart.sessionId,"Стол","park")
            repo.revalidate(s.cartRevision,s.cart.sessionId,token,"confirm")
            assertTrue(repo.snapshot().cart.lines.isEmpty());assertEquals("4",repo.snapshot().parked.single().cart.lines.single().unitPrice)
        } finally {db.close()}
    }
    @Test fun competingConfirmationsHaveOneWinnerAndCommittedSnapshotSurvivesReopen() = runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>();val name="revalidate-${java.util.UUID.randomUUID()}.db"
        fun open()=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build()
        var db=open()
        try {
            val c=CatalogRepository(db);c.initialize();val input=ProductInput("p",null,"Чай",null,"2","1","10",null,true,"create")
            c.saveProduct(input);var repo=WorkspaceRepository(db);repo.initialize();var s=repo.snapshot()
            repo.cart(CartAction.Add("p",1,emptySet(),null,"line"),"add",s.cart.sessionId)
            c.saveProduct(input.copy(expectedRevision=1,stockEdited=false,price="3",commandId="change"))
            s=repo.snapshot();val token=preview(s).token
            val results=(1..2).map {n->async(Dispatchers.IO) {try {repo.revalidate(s.cartRevision,s.cart.sessionId,token,"confirm-$n");true} catch(_:CatalogFailure) {false}}}.awaitAll()
            assertEquals(1,results.count {it});val committed=repo.snapshot().cart
            db.close();db=open();repo=WorkspaceRepository(db);repo.initialize()
            assertEquals(committed,repo.snapshot().cart);assertEquals("3",committed.lines.single().unitPrice)
        } finally {db.close();context.deleteDatabase(name)}
    }

}

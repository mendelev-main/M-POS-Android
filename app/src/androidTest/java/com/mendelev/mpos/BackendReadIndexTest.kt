package com.mendelev.mpos

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.workspace.*
import com.mendelev.mpos.domain.sale.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.Executor

class BackendReadIndexTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private val target="a".repeat(64);private val other="b".repeat(64)
    private fun row(i: Int,t: String=target)=OnlineAcceptance("order$i","external$i","s$i",t,"dataset","15m",accepted=true,ready=true,readyConfirmed=true,paid=true,settled=true)
    private suspend fun put(db: CatalogDatabase,r: OnlineAcceptance) {db.workspace().put(WorkspaceDocument(OnlineOrderCodec.PREFIX+r.sessionId,1,OnlineOrderCodec.encode(listOf(r))))}
    private fun dump(db: CatalogDatabase)=db.openHelper.readableDatabase.query("SELECT id,revision,payload FROM workspace_documents ORDER BY id").use {c->buildList {while(c.moveToNext()) add(Triple(c.getString(0),c.getLong(1),c.getString(2)))}}
    @Test fun warmPendingSelectionEqualsOracleAndUsesIndexesAndReceiptSessionLookup(): Unit=runBlocking {
        val statements=java.util.Collections.synchronizedList(mutableListOf<Pair<String,List<Any?>>>())
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).setQueryCallback({sql,args->if(sql.startsWith("SELECT d.id,d.revision,d.payload FROM temp.mpos_a11_online")) statements.add(sql to args.toList())},Executor {it.run()}).build()
        try {
            db.withTransaction {
                repeat(1000) {put(db,row(it))}
                put(db,row(1001).copy(accepted=false,ready=false,readyConfirmed=false,settled=false,paid=false))
                put(db,row(1002).copy(readyConfirmed=false,settled=false,paid=false))
                put(db,row(1003).copy(cancelPending=true,settled=false,paid=false))
                put(db,row(1004).copy(settled=false))
                put(db,row(1005).copy(settled=false,paid=false)) // no receipt: no settlement request
                put(db,row(1006,other).copy(accepted=false,ready=false,readyConfirmed=false,settled=false))
                put(db,row(1007).copy(dataset="old-dataset",accepted=false,ready=false,readyConfirmed=false,settled=false))
                db.shifts().insert(ShiftEntity("shift","register","actor","Fixture",0,"UTC",0,null,null,null,null,null,1))
                db.sales().insert(ReceiptEntity("receipt","command","s1004","shift",1,1,100,100,0,0,"{}"))
            }
            val repo=OnlineOrderRepository(db);val before=dump(db)
            val all=before.filter {it.first.startsWith(OnlineOrderCodec.PREFIX)}.flatMap {OnlineOrderCodec.decode(it.third)}
            val expected=all.filter {r->r.target==target && r.dataset=="dataset" && !r.cancelled && (r.cancelPending || r.conflict.isEmpty() && (!r.accepted || r.ready && !r.readyConfirmed) || !r.settled && r.sessionId=="s1004")}.map {it.sessionId}.sorted()
            assertEquals(expected,repo.recoveryRecords(target,"dataset").map {it.sessionId}.sorted())
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM temp.mpos_a11_online").use {it.moveToFirst();assertTrue(it.getLong(0)<20)}
            assertEquals(all.filter {it.target==target && !it.cancelled && (!it.settled || !it.readyConfirmed)}.map {it.sessionId}.sorted(),repo.activeRecords(target).map {it.sessionId}.sorted())
            val (sql,args)=statements.first()
            val plan=db.openHelper.readableDatabase.query("EXPLAIN QUERY PLAN $sql",args.toTypedArray()).use {c->buildList {while(c.moveToNext()) add(c.getString(3))}}
            assertTrue(plan.toString(),plan.any {it.contains("mpos_a11_online_ack")})
            assertTrue(plan.toString(),plan.any {it.contains("mpos_a11_online_settlement")})
            assertTrue(plan.toString(),plan.any {it.contains("index_receipts_sessionId")})
            assertFalse(plan.toString(),plan.any {it.contains("SCAN d") || it.contains("SCAN i")})
            assertEquals(before,dump(db))
            put(db,row(1001));assertFalse(repo.recoveryRecords(target,"dataset").any {it.sessionId=="s1001"})
            db.openHelper.writableDatabase.execSQL("DELETE FROM workspace_documents WHERE id=?",arrayOf(OnlineOrderCodec.PREFIX+"s1002"))
            assertFalse(repo.recoveryRecords(target,"dataset").any {it.sessionId=="s1002"})
            assertTrue(runCatching {db.withTransaction {put(db,row(2000).copy(accepted=false,ready=false,readyConfirmed=false,settled=false));error("rollback")}}.isFailure)
            assertFalse(repo.recoveryRecords(target,"dataset").any {it.sessionId=="s2000"})
        } finally {db.close()}
    }
    @Test fun malformedRouteIsValidatedAndLegacyBooleanCoercionNeverMixesTargets(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val local=row(1).copy(accepted=false,ready=false,readyConfirmed=false,settled=false,paid=false)
            val legacy=JSONObject(OnlineOrderCodec.encode(listOf(local)));legacy.getJSONArray("records").getJSONObject(0).put("accepted","false")
            db.workspace().put(WorkspaceDocument(OnlineOrderCodec.PREFIX+local.sessionId,1,legacy.toString()))
            val foreign=local.copy(orderId="foreign",sessionId="foreign",target=other)
            val j=JSONObject(OnlineOrderCodec.encode(listOf(foreign)));j.getJSONArray("records").getJSONObject(0).put("accepted","false")
            db.workspace().put(WorkspaceDocument(OnlineOrderCodec.PREFIX+foreign.sessionId,1,j.toString()))
            val repo=OnlineOrderRepository(db)
            assertEquals(listOf(local),repo.recoveryRecords(target,"dataset"))
            put(db,local.copy(sessionId="broken"))
            db.workspace().put(WorkspaceDocument(OnlineOrderCodec.PREFIX+"broken",1,"not json"))
            assertTrue(runCatching {repo.recoveryRecords(target,"dataset")}.isFailure)
        } finally {db.close()}
    }
    @Test fun availabilityTracksOnlyPhysicalDependenciesAndRollbackAndBurstAreSafe(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        try {
            val c=CatalogRepository(db);c.initialize();c.saveProduct(ProductInput("p",null,"Товар",null,"2","1","10",null,true,"create"))
            c.saveProduct(ProductInput("dish",null,"Блюдо",null,"5","0","0",null,false,"dish",type="composite",components=listOf(IngredientInput("p","1","piece"))))
            suspend fun token()=db.withTransaction {BackendReadIndex(db).availabilityToken()}
            val first=token()
            db.workspace().put(WorkspaceDocument("current",1,"not needed by token"));assertEquals(first,token())
            val p=db.catalog().product("p")!!;db.catalog().updateProduct(p.copy(name="Новое имя",price="5",cost="9",revision=2));assertEquals(first,token())
            val meta=ProductDetailsCodec.PREFIX+"p"
            db.workspace().put(WorkspaceDocument(meta,1,ProductDetailsCodec.encode("p",ProductDetails(symbol="⭐"))))
            val created=token()
            db.workspace().put(WorkspaceDocument(meta,2,ProductDetailsCodec.encode("p",ProductDetails(symbol="✨"))));assertEquals(created,token())
            db.workspace().put(WorkspaceDocument(meta,3,ProductDetailsCodec.encode("p",ProductDetails(alwaysAvailableOnline=true))));val always=token();assertNotEquals(created,always)
            runCatching {db.withTransaction {db.catalog().updateBalance(db.catalog().balance("p")!!.copy(quantity="999"));error("rollback")}}
            assertEquals(always,token())
            db.catalog().updateBalance(db.catalog().balance("p")!!.copy(quantity="8"));val stock=token();assertNotEquals(always,stock)
            db.withTransaction {db.catalog().clearRecipe("dish");db.catalog().insertComponents(listOf(RecipeComponentEntity("dish",0,"p","2","piece")))}
            val recipe=token();assertNotEquals(stock,recipe)
            db.withTransaction {db.catalog().clearRecipe("dish");db.catalog().insertComponents(listOf(RecipeComponentEntity("dish",0,"p","2","piece")))}
            assertEquals(recipe,token())
            val signals=OnlineAvailabilityChanges(db).observe().stateIn(scope,SharingStarted.Eagerly,null)
            withTimeout(5000) {signals.filterNotNull().first()}
            repeat(30) {i->db.withTransaction {db.catalog().updateBalance(db.catalog().balance("p")!!.copy(quantity=(100+i).toString()))}}
            val final=token();withTimeout(5000) {signals.first {it==final}}
        } finally {scope.cancel();scope.coroutineContext.job.join();db.close()}
    }
    @Test fun failedAvailabilityReadRetriesWithoutAnotherDatabaseWrite(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            var reads=0
            val value=withTimeout(5000) {OnlineAvailabilityChanges(db,retryDelay=1) {if(reads++==0) error("transient read");"ready"}.observe().filterNotNull().first()}
            assertEquals("ready",value);assertEquals(2,reads)
        } finally {db.close()}
    }
    @Test fun temporaryTriggersPreserveSaleRefundRollbackAndCommandReplay(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val catalog=CatalogRepository(db);catalog.initialize();catalog.saveProduct(ProductInput("p",null,"Товар",null,"2","1","10",null,true,"create"))
            val work=WorkspaceRepository(db);work.initialize()
            val shifts=ShiftRepository(db);shifts.initializeCashierFixture();var shift=shifts.snapshot();shifts.open("open",shift.revision,null,shift.ownerId)
            var w=work.snapshot();work.cart(CartAction.Add("p",1,emptySet(),null,"line"),"add",w.cart.sessionId)
            w=work.snapshot();shift=shifts.snapshot()
            val checkout=CheckoutRepository(db);val saved=checkout.save(checkout.revision(),CheckoutDraft("sale",w.cart.sessionId,w.cartRevision,shift.active!!.id,shift.revision,shift.ownerId,parts=listOf(PaymentInput("cash",200,200))))
            suspend fun token()=db.withTransaction {BackendReadIndex(db).availabilityToken()}
            val before=token();OnlineOrderRepository(db).recoveryRecords(target,"dataset")
            var writes=0
            assertTrue(runCatching {SaleRepository(db,afterWrite={if(++writes==3) error("after stock write")}).commit(saved)}.isFailure)
            assertEquals("10",db.catalog().balance("p")!!.quantity);assertTrue(db.sales().history().isEmpty());assertEquals(before,token())
            val sales=SaleRepository(db);val id=sales.commit(saved);assertEquals(id,sales.commit(saved))
            assertEquals("9",db.catalog().balance("p")!!.quantity);assertNotEquals(before,token())
            val refunds=RefundRepository(db);val preview=refunds.preview(id,shift.ownerId)
            val returned=refunds.commit("return",preview);assertEquals(returned,refunds.commit("return",preview))
            assertEquals("10",db.catalog().balance("p")!!.quantity);assertEquals(before,token())
            assertEquals(1,db.sales().history().size);assertEquals(1,db.refunds().history().size)
        } finally {db.close()}
    }
    @Test fun foreignCommitAndConnectionReopenRebuildDerivedState(): Unit=runBlocking {
        val name="backend-index-${UUID.randomUUID()}.db";fun open()=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build()
        var db=open()
        try {
            put(db,row(1));val first=db.withTransaction {BackendReadIndex(db).availabilityToken()}
            OnlineOrderRepository(db).recoveryRecords(target,"dataset")
            context.openOrCreateDatabase(name,android.content.Context.MODE_PRIVATE,null).use {other->
                other.execSQL("UPDATE workspace_documents SET payload=? WHERE id=?",arrayOf(OnlineOrderCodec.encode(listOf(row(1).copy(accepted=false,ready=false,readyConfirmed=false,settled=false))),OnlineOrderCodec.PREFIX+"s1"))
            }
            assertEquals(1,OnlineOrderRepository(db).recoveryRecords(target,"dataset").size)
            assertNotEquals(first,db.withTransaction {BackendReadIndex(db).availabilityToken()})
            db.close();db=open();assertEquals(1,OnlineOrderRepository(db).recoveryRecords(target,"dataset").size)
            assertNotEquals(first,db.withTransaction {BackendReadIndex(db).availabilityToken()})
        } finally {db.close();context.deleteDatabase(name)}
    }
}

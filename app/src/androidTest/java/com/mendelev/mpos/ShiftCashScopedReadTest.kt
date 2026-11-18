package com.mendelev.mpos

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.shift.*
import com.mendelev.mpos.domain.workspace.*
import com.mendelev.mpos.domain.sale.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class ShiftCashScopedReadTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private fun memory()=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
    private fun clock(i: Int)=Clock.fixed(Instant.ofEpochMilli(1000L+i*100L),ZoneOffset.UTC)
    private suspend fun seed(db: CatalogDatabase): ShiftRepository {
        ShiftRepository(db).initializeCashierFixture()
        for(i in 0..22) {
            val r=ShiftRepository(db,clock(i));var s=r.snapshot()
            r.open("open-$i",s.revision,s.last?.id,s.ownerId);s=r.snapshot()
            if(i==0) db.workspace().put(WorkspaceDocument(WebCandidateDatabase.BASELINE,1,JSONObject().put("cashDeltas",JSONObject().put(s.active!!.id,2000)).toString()))
            s=r.snapshot()
            ShiftCashRepository(db,clock(i)).commit(ShiftCashCommand("deposit-$i",s.active!!.id,s.revision,s.ownerId,"deposit",100+i*10L,"Размен $i"))
            s=r.snapshot()
            ShiftCashRepository(db,clock(i)).commit(ShiftCashCommand("withdraw-$i",s.active!!.id,s.revision,s.ownerId,"withdrawal",10,"Инкассация"))
            if(i<22) {s=r.snapshot();r.close("close-$i",s.active!!.id,s.revision,ShiftRules.token(s),s.currentCash-(if(i==3) 50 else 0),s.ownerId)}
        }
        val s=ShiftRepository(db).snapshot()
        // A source chain can disagree with timestamp ordering; both IDs must retain their old numbers.
        db.shifts().insert(ShiftEntity("import-older",s.registerId,s.ownerId,"Импорт",1000,"UTC",0,null,2000,0,0,0,null))
        db.shifts().insert(ShiftEntity("import-newer",s.registerId,s.ownerId,"Импорт",900,"UTC",0,"import-older",2000,0,0,0,null))
        return ShiftRepository(db)
    }
    /** Previous full-cash reader is the reference for selected page totals/order/numbering. */
    private suspend fun oracle(db: CatalogDatabase,before: ShiftHistoryCursor?=null): ShiftDashboard=db.withTransaction {
        val state=ShiftRepository(db).snapshot();val manual=ShiftCashCodec.all(db)
        state.active?.let {active->
            val legacy=db.workspace().document(WebCandidateDatabase.BASELINE)?.let {JSONObject(it.payload).getJSONObject("cashDeltas").optLong(active.id,0)} ?: 0L
            var amount=active.openingCash.toBigInteger()+legacy.toBigInteger()
            db.sales().inShift(active.id).forEach {amount+=it.cash.toBigInteger()-it.deliveryCashOut.toBigInteger()}
            db.refunds().inShift(active.id).forEach {amount+=it.deliveryCashCredit.toBigInteger()-it.cash.toBigInteger()}
            manual.filter {it.command.shiftId==active.id}.forEach {amount+=if(it.command.type=="deposit") it.command.amount.toBigInteger() else -it.command.amount.toBigInteger()}
            assertEquals(amount.longValueExact(),state.currentCash)
        }
        val page=db.shifts().historyPage(before?.closedAt,before?.id,11);val closed=page.take(10)
        val shifts=(closed+listOfNotNull(state.active?.id?.let {db.shifts().shift(it)})).distinctBy {it.id};val ids=shifts.map {it.id}
        val sales=db.sales().inShifts(ids).map {r->val saved=ReceiptCodec.decode(r.payload);ShiftSaleFact(r.id,r.shiftId,r.createdAt,r.total,r.cash,r.card,r.deliveryCashOut,saved.quote.discount)}
        val refunds=db.refunds().inShifts(ids).map {ShiftRefundFact(it.id,it.shiftId,it.createdAt,it.total,it.cash,it.card,it.deliveryCashCredit)}
        val imported=db.workspace().document(WebCandidateDatabase.BASELINE)?.let {JSONObject(it.payload).getJSONObject("cashDeltas").keys().asSequence().toSet()}.orEmpty()
        val data=ShiftDashboardRules.build(state,shifts.map {it.domain()},sales,refunds,manual.filter {it.command.shiftId in ids},imported,SplitPaymentRepository(db).load()?.pendingCash ?: 0)
        val numbers=ShiftDashboardRules.numbers(db.shifts().sequence())
        return@withTransaction data.copy(summaries=data.summaries.map {it.copy(number=numbers.getValue(it.shift.id))},nextHistory=closed.lastOrNull()?.takeIf {page.size>10}?.let {ShiftHistoryCursor(it.closedAt!!,it.id)})
    }
    @Test fun allPagesAndImportedSourceNumbersMatchFullHistoryInBothFormatsWithoutWrites(): Unit=runBlocking {
        val db=memory()
        try {
            val repo=seed(db);val all=ShiftCashCodec.all(db);val root=db.workspace().document(ShiftCashCodec.KEY)!!
            for(legacy in listOf(false,true)) {
                if(legacy) {
                    db.workspace().cashRecordDocuments().forEach {db.workspace().delete(it.id)}
                    db.workspace().put(root.copy(payload=ShiftCashCodec.encode(all)))
                }
                val docs=db.workspace().documents();val register=db.shifts().register();var cursor: ShiftHistoryCursor?=null
                val ids=mutableListOf<String>();val numbers=mutableMapOf<String,Int>()
                do {
                    val data=repo.dashboard(cursor);assertEquals(oracle(db,cursor),data)
                    assertTrue(data.history.size<=10);ids+=data.history.map {it.shift.id};data.summaries.forEach {numbers[it.shift.id]=it.number}
                    cursor=data.nextHistory
                } while(cursor!=null)
                assertEquals(24,ids.size);assertEquals(ids.size,ids.distinct().size)
                assertTrue(numbers.getValue("import-older")<numbers.getValue("import-newer"))
                val activeId=repo.snapshot().active!!.id
                assertEquals(all.filter {it.command.shiftId==activeId},ShiftCashRecordStore(db).inShifts(listOf(activeId)))
                assertEquals(docs,db.workspace().documents());assertEquals(register,db.shifts().register())
            }
        } finally {db.close()}
    }
    @Test fun unselectedBusinessPayloadIsNotDecodedButSelectingOrFullValidationStillRejectsIt(): Unit=runBlocking {
        val db=memory()
        try {
            val repo=seed(db);val all=ShiftCashCodec.all(db);val first=all.first();val last=all.last()
            val doc=db.workspace().document(ShiftCashRecordStore.PREFIX+first.id)!!
            val corrupt=JSONObject(doc.payload);corrupt.getJSONArray("items").getJSONObject(0).put("amount",0)
            db.workspace().put(doc.copy(payload=corrupt.toString()));val docs=db.workspace().documents();val register=db.shifts().register()
            assertNotNull(repo.snapshot().active);assertEquals(10,repo.dashboard().history.size)
            assertEquals(2,ShiftCashRepository(db).history(last.command.shiftId).size)
            assertEquals(last.id,ShiftCashRepository(db).outcome(last.command))
            assertTrue(runCatching {ShiftCashRepository(db).history(first.command.shiftId)}.isFailure)
            assertTrue(runCatching {ShiftCashRecordStore(db).movement(first.id)}.isFailure)
            assertTrue(runCatching {ShiftCashCodec.all(db)}.isFailure)
            assertEquals(docs,db.workspace().documents());assertEquals(register,db.shifts().register())
            val unroutable=JSONObject(doc.payload);unroutable.getJSONArray("items").getJSONObject(0).remove("shiftId")
            db.workspace().put(doc.copy(payload=unroutable.toString()))
            // A broken routing field cannot silently hide a movement from the current cash calculation.
            assertTrue(runCatching {repo.snapshot()}.isFailure)
            db.workspace().put(doc)
            db.workspace().delete(doc.id)
            // Structural count corruption is still detected even for another selected shift.
            assertTrue(runCatching {repo.snapshot()}.isFailure)
        } finally {db.close()}
    }
    @Test fun batchesEmptySelectionReplayAndSelectedOrdinalsPreserveExactFacts(): Unit=runBlocking {
        val db=memory()
        try {
            val repo=ShiftRepository(db);repo.initializeCashierFixture();val s=repo.snapshot()
            val rows=(0 until 450).map {i->
                val id="bulk-$i"
                db.shifts().insert(ShiftEntity(id,s.registerId,s.ownerId,"Кассир",0,"UTC",0,null,1,1,1,0,null))
                ShiftCashMovement("movement-$i",ShiftCashCommand("command-$i",id,0,s.ownerId,"deposit",1,"Комментарий $i"),0,0,1)
            }
            db.workspace().put(WorkspaceDocument(ShiftCashCodec.KEY,450,ShiftCashCodec.encode(rows)))
            ShiftCashRecordStore(db).upgradeOnStartup()
            val store=ShiftCashRecordStore(db);val docs=db.workspace().documents()
            assertTrue(store.inShifts(emptyList()).isEmpty());assertNull(store.movement("unknown"))
            val ids=rows.map {it.command.shiftId}.reversed()+rows.first().command.shiftId
            assertEquals(rows,store.inShifts(ids));assertEquals(rows[3],store.movement(rows[3].id))
            val r=rows[3];db.catalog().result(ResultEntity(r.command.commandId,r.command.fingerprint(),r.id))
            assertEquals(r.id,ShiftCashRepository(db).commit(r.command));assertEquals(docs,db.workspace().documents())
            assertTrue(runCatching {ShiftCashRepository(db).outcome(r.command.copy(amount=2))}.isFailure)
            val doc=db.workspace().document(ShiftCashRecordStore.PREFIX+r.id)!!
            db.workspace().put(doc.copy(payload=JSONObject(doc.payload).put("ordinal",9999).toString()))
            assertTrue(runCatching {store.inShifts(listOf(r.command.shiftId))}.isFailure)
            assertTrue(runCatching {ShiftCashRepository(db).outcome(r.command)}.isFailure)
        } finally {db.close()}
    }
    @Test fun realSaleRefundAndPendingCashRemainEqualToReferenceAfterScoping(): Unit=runBlocking {
        val db=memory()
        try {
            standaloneInvoice(db,"a10");val repo=seed(db);val work=WorkspaceRepository(db);work.initialize()
            suspend fun checkout(id: String,parts: List<PaymentInput>): SavedCheckout {
                val w=work.snapshot();val s=repo.snapshot()
                val checkout=CheckoutRepository(db)
                return checkout.save(checkout.revision(),CheckoutDraft(id,w.cart.sessionId,w.cartRevision,s.active!!.id,s.revision,s.ownerId,parts=parts))
            }
            work.cart(CartAction.Add("p-a10",1,emptySet(),null,"sale-line"),"add-sale",work.snapshot().cart.sessionId)
            val sale=SaleRepository(db).commit(checkout("sale",listOf(PaymentInput("cash",500,1000))))
            assertEquals(oracle(db),repo.dashboard())
            val refunds=RefundRepository(db);refunds.commit("refund",refunds.preview(sale,repo.snapshot().ownerId))
            assertEquals(oracle(db),repo.dashboard())
            work.cart(CartAction.Add("p-a10",1,emptySet(),null,"split-line"),"add-split",work.snapshot().cart.sessionId)
            val split=checkout("split",listOf(PaymentInput("cash",250,250),PaymentInput("card",250)))
            val before=repo.snapshot().currentCash;SplitPaymentRepository(db).confirm(split,0,0)
            val data=repo.dashboard();assertEquals(250L,data.pendingCash);assertEquals(before,data.snapshot.currentCash);assertEquals(oracle(db),data)
        } finally {db.close()}
    }
}

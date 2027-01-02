package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.sale.*
import com.mendelev.mpos.domain.workspace.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Confirmed manual parts are not receipts or bank SDK acknowledgements. */
data class SplitProgress(val revision: Long,val checkout: SavedCheckout,val paid: Set<Int>,
    val partIds: List<Long> = checkout.draft.parts.indices.map {it.toLong()+1},
    val nextPartId: Long = checkout.draft.parts.size.toLong()+1,val format: Int=1,
    val importedOrigin: String?=null,val importedParts: Map<Long,Int> = emptyMap(),
    val terminalJson: String? = null) {
    internal val terminal: SmartXAttempt? get() = terminalJson?.let { SmartXAttempt.from(JSONObject(it)) }
    fun editable(): EditableSplit=EditableSplit(checkout.draft.parts.fold(0L) {sum,p->Math.addExact(sum,p.amount)},
        nextPartId,checkout.draft.parts.mapIndexed {i,p->SplitPart(partIds[i],p,i in paid)})
    val complete: Boolean get()=paid.size==checkout.draft.parts.size
    val paidAmount: Long get()=paid.fold(0L) {sum,index->Math.addExact(sum,checkout.draft.parts[index].amount)}
    val pendingCash: Long get()=paid.filter {checkout.draft.parts[it].method=="cash"}.fold(0L) {sum,index->Math.addExact(sum,checkout.draft.parts[index].amount)}
}
class SplitPaymentRepository(private val db: CatalogDatabase,private val afterWrite: (() -> Unit)?=null) {
    private val key="split-progress"
    private fun conflict(): Nothing=throw CatalogFailure("split","Раздельная оплата изменилась. Откройте сохранённый прогресс заново")
    suspend fun load(knownSource: com.mendelev.mpos.domain.backup.WebBackupDocument?=null): SplitProgress?=db.withTransaction {
        val doc=db.workspace().document(key) ?: return@withTransaction null
        val j=JSONObject(doc.payload)
        val version=j.getInt("version")
        if(version !in 1..3) throw CatalogFailure("split","Неизвестный формат раздельной оплаты")
        if(j.getBoolean("completed")) return@withTransaction null
        val saved=SavedCheckout(j.getLong("checkoutRevision"),CheckoutCodec.decode(j.getJSONObject("checkout").toString()))
        val a=j.getJSONArray("paid");val paid=(0 until a.length()).map {a.getInt(it)}
        require(saved.draft.parts.size in 2..10 && paid.isNotEmpty() && paid.distinct().size==paid.size && paid.all {it in saved.draft.parts.indices})
        val progress=if(version==1) SplitProgress(doc.revision,saved,paid.toSet()) else {
            val ids=j.getJSONArray("partIds");require(ids.length()==saved.draft.parts.size)
            SplitProgress(doc.revision,saved,paid.toSet(),(0 until ids.length()).map {ids.getLong(it)},j.getLong("nextPartId"),version,if(version==3) j.getString("importedOrigin") else null,
                if(version==3) j.getJSONArray("importedParts").let {a->(0 until a.length()).associate {i->a.getJSONObject(i).let {it.getLong("id") to it.getInt("position")}}.also {require(it.size==a.length())}} else emptyMap())
        }
        SplitEditor.validate(progress.editable())
        if(version==3) WebPaidProvenance.validate(db,progress,knownSource)
        progress.copy(terminalJson = j.optJSONObject(SmartXAttempt.FIELD)?.let {
            JSONObject().put(SmartXAttempt.FIELD, it).toString()
        })
    }
    suspend fun revision(): Long=db.withTransaction {db.workspace().document(key)?.revision ?: 0L}
    /** Must be invoked by each durable writer inside its own transaction. */
    suspend fun requireNone(pendingRefund: String? = null) {
        check(db.inTransaction())
        SmartXCheckout(db).requireNone()
        SmartXRegisterStore(db).requireNone(pendingRefund)
        if(load()!=null) throw CatalogFailure("split","Сначала завершите сохранённую раздельную оплату")
    }
    suspend fun requireProductUnlocked(id: String) {
        check(db.inTransaction())
        SmartXRefundStore(db).requireNone()
        val locked = load()?.checkout ?: SmartXCheckout(db).load()?.let { checkNotNull(CheckoutRepository(db).load()) } ?: return
        val doc=db.workspace().document("current") ?: conflict()
        val cart=WorkspaceCodec.cart(doc.payload)
        OnlineOrderRepository(db).requirePayable(cart.sessionId)
        if(cart.sessionId!=locked.draft.sessionId || doc.revision!=locked.draft.cartRevision) conflict()
        if(cart.lines.any {it.productId==id || id in it.references} || cart.graph.any {it.id==id})
            throw CatalogFailure("split","Товар участвует в заказе с незавершённой оплатой. Сначала завершите оплату")
    }
    suspend fun requireCategoryUnlocked(id: String) {
        check(db.inTransaction())
        SmartXRefundStore(db).requireNone()
        if(load()==null && SmartXCheckout(db).load()==null) return
        for(p in db.catalog().allProducts().filter {it.categoryId==id}) requireProductUnlocked(p.id)
    }
    /** Deterministic part identity survives taps, process restart and final receipt commit. */
    suspend fun confirm(saved: SavedCheckout,index: Int,expectedRevision: Long): String=InstallationGate.write {db.withTransaction {
        SmartXCheckout(db).requireNone()
        if (load()?.terminal != null) conflict()
        val d=CheckoutCodec.decode(CheckoutCodec.encode(saved.draft));val frozen=SavedCheckout(saved.revision,d)
        require(d.parts.size in 2..10 && index in d.parts.indices)
        val command=CatalogRules.fingerprint("split.part.command.v1",d.commandId,index)
        val fp=CatalogRules.fingerprint("split.part.v1",saved.revision,CheckoutCodec.encode(d),index)
        db.catalog().result(command)?.let {old->if(old.fingerprint!=fp) conflict();return@withTransaction old.resultId}
        val prior=load();val revision=revision()
        if(revision!=expectedRevision || prior!=null && (prior.checkout!=frozen || prior.format!=1)) conflict()
        if(CheckoutRepository(db).load()!=frozen) conflict()
        val now=validateContext(d,false)
        val paid=prior?.paid.orEmpty()+index
        require(revision<Long.MAX_VALUE)
        val payload=JSONObject().put("version",1).put("completed",false).put("checkoutRevision",saved.revision)
            .put("checkout",JSONObject(CheckoutCodec.encode(d))).put("paid",JSONArray(paid.sorted())).toString()
        db.workspace().put(WorkspaceDocument(key,revision+1,payload));afterWrite?.invoke()
        db.catalog().result(ResultEntity(command,fp,command));afterWrite?.invoke()
        db.catalog().audit(AuditEntity(UUID.randomUUID().toString(),command,d.actorId,"sale.part.confirmed",d.commandId,now));afterWrite?.invoke()
        command
    }}
    internal suspend fun validateContext(d: CheckoutDraft,allowIncomplete: Boolean): Long {
        SmartXRegisterStore(db).requireNone()
        val shift=ShiftRepository(db).snapshot()
        if(shift.active?.id!=d.shiftId || shift.revision!=d.shiftRevision || shift.active?.actorId!=d.actorId) conflict()
        val now=System.currentTimeMillis()
        if(now<shift.active!!.openedAt) throw CatalogFailure("clock","Время подтверждения раньше открытия смены")
        val work=WorkspaceRepository(db).snapshot();val cart=work.cart
        OnlineOrderRepository(db).requirePayable(cart.sessionId)
        if(cart.sessionId!=d.sessionId || work.cartRevision!=d.cartRevision || cart.lines.any {CartEngine.stale(it,work.products)}) conflict()
        if(d.discounts.keys.any {id->cart.lines.none {it.id==id}}) conflict()
        com.mendelev.mpos.domain.loyalty.LoyaltyRules.requireVerified(cart,d.discounts)
        val quote=com.mendelev.mpos.domain.loyalty.LoyaltyRules.quote(cart,d.discounts,d.delivery)
        SaleMoney.payments(quote,if(allowIncomplete) d.parts.map {
            if(it.method=="cash" && it.given==null) it.copy(given=it.amount) else it
        } else d.parts,shift.currentCash)
        val calculator=RecipeCalculator(cart.graph)
        if(calculator.shortages(CartEngine.requests(cart),work.balances,OrderReservations.total(work.parked.map {it.cart})).isNotEmpty())
            throw CatalogFailure("stock","Недостаточно остатка для раздельной оплаты")
        return now
    }

    private fun partCommand(d: CheckoutDraft,id: Long)=CatalogRules.fingerprint("split.part.command.v2",d.commandId,id)
    private fun partFingerprint(d: CheckoutDraft,id: Long,p: PaymentInput)=CatalogRules.fingerprint(
        "split.part.v2",CheckoutCodec.encode(d.copy(parts=emptyList())),id,p.method,p.amount,p.given)
    internal fun payload(progress: SplitProgress): String=JSONObject().put("version",if(progress.importedOrigin==null) 2 else 3).put("completed",false)
        .put("checkoutRevision",progress.checkout.revision).put("checkout",JSONObject(CheckoutCodec.encode(progress.checkout.draft)))
        .put(SmartXAttempt.FIELD, progress.terminal?.json())
        .put("paid",JSONArray(progress.paid.sorted())).put("partIds",JSONArray(progress.partIds)).put("nextPartId",progress.nextPartId).also {j->if(progress.importedOrigin!=null) {
            j.put("importedOrigin",progress.importedOrigin).put("importedParts",JSONArray(progress.importedParts.toSortedMap().map {(id,position)->JSONObject().put("id",id).put("position",position)}))
        }}.toString()

    /** Preserve legacy result keys and add stable-ID aliases in the same transaction as migration. */
    private suspend fun aliasLegacy(progress: SplitProgress) {
        if(progress.format!=1) return
        val d=progress.checkout.draft
        for(index in progress.paid.sorted()) {
            val oldCommand=CatalogRules.fingerprint("split.part.command.v1",d.commandId,index)
            val old=db.catalog().result(oldCommand) ?: conflict()
            if(old.fingerprint!=CatalogRules.fingerprint("split.part.v1",progress.checkout.revision,CheckoutCodec.encode(d),index)) conflict()
            val id=progress.partIds[index];val command=partCommand(d,id);val fp=partFingerprint(d,id,d.parts[index])
            val alias=db.catalog().result(command)
            if(alias==null) {db.catalog().result(ResultEntity(command,fp,old.resultId));afterWrite?.invoke()}
            else if(alias.fingerprint!=fp || alias.resultId!=old.resultId) conflict()
        }
    }

    /** The target snapshot is enough for replay even when row positions or other parts changed. */
    suspend fun confirmPart(saved: SavedCheckout,id: Long,payment: PaymentInput,expectedRevision: Long): String=InstallationGate.write {
        db.withTransaction {confirmPartInTransaction(saved,id,payment,expectedRevision)}
    }
    internal suspend fun confirmTerminal(progress: SplitProgress, attempt: SmartXAttempt, confirmed: SmartXAttempt) =
        InstallationGate.write { db.withTransaction {
            val id = requireNotNull(attempt.splitPartId)
            val payment = progress.editable().parts.single { it.id == id }.payment
            SmartXCheckout(db).replace(attempt, null)
            confirmPartInTransaction(progress.checkout, id, payment, progress.revision, confirmed)
        } }

    private suspend fun confirmPartInTransaction(saved: SavedCheckout,id: Long,payment: PaymentInput,expectedRevision: Long,
        terminal: SmartXAttempt? = null): String {
        SmartXCheckout(db).requireNone()
        val d=CheckoutCodec.decode(CheckoutCodec.encode(saved.draft));val frozen=SavedCheckout(saved.revision,d)
        val command=partCommand(d,id);val fp=partFingerprint(d,id,payment)
        db.catalog().result(command)?.let {old->if(old.fingerprint!=fp) conflict();return old.resultId}
        val prior=load();val revision=revision()
        if(revision!=expectedRevision || prior!=null && prior.checkout!=frozen || CheckoutRepository(db).load()!=frozen) conflict()
        val progress=prior ?: SplitProgress(revision,frozen,emptySet(),format=2)
        val index=progress.partIds.indexOf(id)
        if(index<0 || d.parts[index]!=payment || index in progress.paid) conflict()
        require(revision<Long.MAX_VALUE)
        if (progress.terminal != null && terminal == null) conflict()
        val next=progress.copy(revision=revision+1,paid=progress.paid+index,format=if(progress.importedOrigin==null) 2 else 3,
            terminalJson = terminal?.let { JSONObject().put(SmartXAttempt.FIELD, it.json()).toString() })
        SplitEditor.validate(next.editable())
        val now=validateContext(d,true)
        if(prior!=null) aliasLegacy(prior)
        db.workspace().put(WorkspaceDocument(key,next.revision,payload(next)));afterWrite?.invoke()
        db.catalog().result(ResultEntity(command,fp,command));afterWrite?.invoke()
        db.catalog().audit(AuditEntity(UUID.randomUUID().toString(),command,d.actorId,"sale.part.confirmed",d.commandId,now));afterWrite?.invoke()
        return command
    }

    /** Atomic candidate edit; only this path may replace checkout while confirmed progress exists. */
    suspend fun edit(command: String,saved: SavedCheckout,expectedRevision: Long,action: SplitEdit): String=InstallationGate.write {db.withTransaction {
        SmartXCheckout(db).requireNone()
        require(command.isNotBlank() && command.length<=100)
        val d=CheckoutCodec.decode(CheckoutCodec.encode(saved.draft));val frozen=SavedCheckout(saved.revision,d)
        val fp=CatalogRules.fingerprint("split.edit.v1",saved.revision,CheckoutCodec.encode(d),expectedRevision,when(action) {
            is SplitEdit.Count->JSONArray().put("count").put(action.count)
            is SplitEdit.Amount->JSONArray().put("amount").put(action.id).put(action.amount)
            is SplitEdit.Method->JSONArray().put("method").put(action.id).put(action.method)
            is SplitEdit.Given->JSONArray().put("given").put(action.id).put(action.given ?: JSONObject.NULL)
        }.toString())
        db.catalog().result(command)?.let {old->if(old.fingerprint!=fp) conflict();return@withTransaction old.resultId}
        val prior=load() ?: conflict()
        if(prior.revision!=expectedRevision || prior.checkout!=frozen || CheckoutRepository(db).load()!=frozen) conflict()
        if(prior.complete) throw CatalogFailure("split","Все части уже подтверждены. Завершите продажу")
        val edited=action.apply(prior.editable())
        require(saved.revision<Long.MAX_VALUE && prior.revision<Long.MAX_VALUE)
        val nextSaved=SavedCheckout(saved.revision+1,d.copy(parts=edited.parts.map {it.payment}))
        val now=validateContext(nextSaved.draft,true)
        val next=SplitProgress(prior.revision+1,nextSaved,edited.parts.indices.filter {edited.parts[it].paid}.toSet(),
            edited.parts.map {it.id},edited.nextId,if(prior.importedOrigin==null) 2 else 3,prior.importedOrigin,prior.importedParts,prior.terminalJson)
        aliasLegacy(prior)
        db.workspace().put(WorkspaceDocument("checkout",nextSaved.revision,CheckoutCodec.encode(nextSaved.draft)));afterWrite?.invoke()
        db.workspace().put(WorkspaceDocument(key,next.revision,payload(next)));afterWrite?.invoke()
        db.catalog().result(ResultEntity(command,fp,command));afterWrite?.invoke()
        db.catalog().audit(AuditEntity(UUID.randomUUID().toString(),command,d.actorId,"sale.split.edited",d.commandId,now));afterWrite?.invoke()
        command
    }}

    /** Cancel manual accounting only. No receipt/stock/cash or terminal refund is created. */
    suspend fun cancel(command: String,expected: SplitProgress): String=InstallationGate.write {db.withTransaction {
        SmartXCheckout(db).requireNone()
        if (expected.terminal != null) throw CatalogFailure("split","Завершите оплату на терминале. Подтверждённые платежи нельзя отменить в M‑POS")
        require(command.isNotBlank() && command.length<=100)
        val d=expected.checkout.draft
        val fp=CatalogRules.fingerprint("split.cancel.v1",expected.revision,expected.checkout.revision,payload(expected))
        db.catalog().result(command)?.let {if(it.fingerprint!=fp) conflict();return@withTransaction it.resultId}
        if(expected.importedOrigin!=null) throw CatalogFailure("split","Части оплаты из Web-копии нельзя отменить этим действием")
        if(db.sales().command(d.commandId)!=null || db.sales().session(d.sessionId)!=null) conflict()
        if(load()!=expected || CheckoutRepository(db).load()!=expected.checkout) conflict()
        validateContext(d,true)
        val now=System.currentTimeMillis()
        db.workspace().put(WorkspaceDocument(key,Math.addExact(expected.revision,1),"{\"version\":1,\"completed\":true,\"cancelled\":true}"));afterWrite?.invoke()
        db.workspace().put(WorkspaceDocument("checkout",Math.addExact(expected.checkout.revision,1),"{\"version\":1,\"discarded\":true}"));afterWrite?.invoke()
        db.catalog().result(ResultEntity(command,fp,command));afterWrite?.invoke()
        db.catalog().audit(AuditEntity(UUID.randomUUID().toString(),command,d.actorId,"sale.split.cancelled",d.commandId,now));afterWrite?.invoke()
        command
    }}

    /** Only the enclosing final Sale transaction can consume confirmed progress. */
    internal suspend fun finish(progress: SplitProgress) {
        check(db.inTransaction())
        if(load()!=progress || !progress.complete) conflict()
        require(progress.revision<Long.MAX_VALUE)
        db.workspace().put(WorkspaceDocument(key,progress.revision+1,"{\"version\":1,\"completed\":true}"))
    }
    suspend fun requireReady(saved: SavedCheckout): SplitProgress? {
        check(db.inTransaction())
        val p=load() ?: return null
        if(p.checkout!=saved || !p.complete) throw CatalogFailure("split","Подтвердите все части сохранённой оплаты")
        return p
    }
    suspend fun requireInstallAllowed()=db.withTransaction {requireNone()}
}

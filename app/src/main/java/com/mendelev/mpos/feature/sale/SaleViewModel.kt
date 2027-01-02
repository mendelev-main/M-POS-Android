package com.mendelev.mpos.feature.sale

import androidx.room.withTransaction
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.sale.*
import com.mendelev.mpos.domain.shift.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.workspace.CartAction
import com.mendelev.mpos.smartx.SmartXHttp
import com.mendelev.mpos.smartx.SmartXIntegration
import com.mendelev.mpos.smartx.SmartXTarget
import com.mendelev.mpos.smartx.SmartXTerminal
import com.mendelev.mpos.smartx.SmartXExchange
import com.mendelev.mpos.smartx.SmartXOpenTrace
import com.mendelev.mpos.core.access.AdminAuthorization
import com.mendelev.mpos.core.access.Administration
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.math.BigDecimal
import java.util.UUID

data class DiscountField(val type: String="none",val value: String="",val name: String="Скидка")
data class PartField(val method: String="cash",val amount: String="",val given: String="")
data class SaleForm(val mode: String="cash",val given: String="",val parts: List<PartField> = emptyList(),
    val discounts: Map<String,DiscountField> = emptyMap(),val tariff: String="",val fee: String="")
data class SaleUi(val loading: Boolean=true,val autoCommitting: Boolean=false,val pending: Boolean=false,val fatal: Boolean=false,val message: String?=null,
    val work: WorkspaceSnapshot?=null,val shift: ShiftSnapshot?=null,val draft: SavedCheckout?=null,val draftRevision: Long=0,
    val receiptTypes: Map<String,String> = emptyMap(),val receiptMethods: Map<String,String> = emptyMap(),val receiptDiscounts:Set<String> = emptySet(),val form: SaleForm=SaleForm(),val preview: SavedCheckout?=null,val quote: SaleQuote?=null,val payment: SalePayment?=null,
    val completed: Pair<ReceiptEntity,ReceiptSnapshot>?=null,val history: List<ReceiptEntity> = emptyList(),val selected: Pair<ReceiptEntity,ReceiptSnapshot>?=null,
    val historyRefunds: List<RefundEntity> = emptyList(),val webHistory: Map<String,WebReceiptRecord> = emptyMap(),val historyMore: Boolean=false,val historyLoading: Boolean=false,val historyCursor: ReceiptHistoryCursor=ReceiptHistoryCursor(),
    val paymentEditing: Pair<ReceiptEntity,ReceiptSnapshot>?=null,val paymentEditError: String?=null,val unresolved: SavedCheckout?=null,val split: SplitProgress?=null,val partPreview: SplitPart?=null,val splitUncertain: Boolean=false,val loyaltyBlocked: Boolean=false,val terminalOperation: String?=null,val terminalAmount: Long?=null,val terminalBusy: Boolean=false,val terminalSaleFailure: String?=null,
    val terminalPaidReceipts: Set<String> = emptySet(),
    val terminalMessage: String? = null, val terminalCancelled: Boolean = false,
    val savingManual: Boolean = false, val manualFailed: Boolean = false, val retryPartId: Long? = null, val splitDialogClosed: Boolean = false,
    val pendingCardPartId: Long? = null, val terminalCardBusy: Boolean = false) {
    val canRetryCard: Boolean
        get() = !loading && !pending && !fatal && completed == null && !manualFailed &&
            (terminalMessage != null || terminalOperation != null) &&
            (retryPartId != null || draft?.draft?.parts?.singleOrNull()?.method == "card")
}
class SaleViewModel(private val db: CatalogDatabase,private val verifyLoyalty: suspend (WorkspaceSnapshot,Map<String,SaleDiscount>)->WorkspaceSnapshot={work,_->
    if(work.cart.loyalty?.selected?.isNotEmpty()==true) throw CatalogFailure("loyalty","Проверка лояльности недоступна");work
},private val historyPage: suspend (ReceiptHistoryCursor)->ReceiptHistoryPageResult={ReceiptHistoryPaging(db).page(it)},private val smartXTarget: (SmartXIntegration)->SmartXTarget?={null},
    internal val cashTerminalDefault: suspend () -> Boolean = { false },
    terminal: SmartXTerminal = SmartXHttp): ViewModel() {
    private val repo=SaleRepository(db);private val checkout=CheckoutRepository(db);private val splits=SplitPaymentRepository(db)
    private val splitTerminal = SmartXSplitPayments(db, terminal)
    private val smartX = SmartXPayments(db, terminal, repo)
    private var terminalJob: Job? = null
    private var cancellingCard = false
    private val mutable=MutableStateFlow(SaleUi());val state=mutable.asStateFlow()
    internal data class TerminalPreview(val checkout: SavedCheckout, val target: SmartXTarget, val json: String, val permit: AdminAuthorization)
    internal data class TerminalDiagnostic(val generation: Long, val exchanges: List<SmartXExchange>)
    private val pendingInspection = MutableStateFlow<TerminalPreview?>(null)
    internal val terminalPreview = pendingInspection.asStateFlow()
    private val lastExchange = MutableStateFlow<TerminalDiagnostic?>(null)
    internal val terminalDiagnostic = lastExchange.asStateFlow()
    private fun decimal(value: Long)=BigDecimal.valueOf(value,2).toPlainString()
    private fun form(d: CheckoutDraft?,w: WorkspaceSnapshot): SaleForm {
        if(d==null || d.sessionId!=w.cart.sessionId || d.cartRevision!=w.cartRevision) return SaleForm(
            given=runCatching {decimal(com.mendelev.mpos.domain.loyalty.LoyaltyRules.quote(w.cart,w.sourceDiscounts,w.sourceDelivery).total)}.getOrDefault(""),
            discounts=w.sourceDiscounts.mapValues {DiscountField(it.value.type,it.value.value,it.value.name)},tariff=w.sourceDelivery?.name.orEmpty(),fee=w.sourceDelivery?.fee?.let(::decimal).orEmpty())
        return SaleForm(if(d.parts.size>1) "split" else d.parts.firstOrNull()?.method ?: "cash",d.parts.singleOrNull()?.given?.let(::decimal) ?: "",
            d.parts.map {PartField(it.method,decimal(it.amount),it.given?.let(::decimal) ?: "")},
            d.discounts.mapValues {DiscountField(it.value.type,it.value.value,it.value.name)},d.delivery?.name ?: "",d.delivery?.fee?.let(::decimal) ?: "")
    }
    private var historyEpoch=0L
    private var historyJob: Job?=null
    init {
        refresh()
        viewModelScope.launch {
            Administration.session.state.collect {
                if (pendingInspection.value?.permit?.current() == false) pendingInspection.value = null
                if (lastExchange.value?.let { trace -> !Administration.session.current(trace.generation) } == true)
                    lastExchange.value = null
            }
        }
    }
    fun open() {
        pendingInspection.value = null
        lastExchange.value = null
        if(!state.value.pending && state.value.unresolved==null) mutable.update {it.copy(loading=true,preview=null,partPreview=null,completed=null,split=null)}
        refresh()
    }
    fun openHistory() {
        pendingInspection.value = null
        refreshState(preserveHistorySelection=true)
    }
    fun refresh()=refreshState(preserveHistorySelection=false)
    private fun refreshState(preserveHistorySelection: Boolean) {
        if(state.value.pending || state.value.unresolved!=null) return
        historyEpoch++;historyJob?.cancel();historyJob=null
        mutable.update {it.copy(pending=true,message=null,preview=null,historyLoading=false)}
        viewModelScope.launch {
            try {
                val next=withContext(Dispatchers.IO) {readState()}
                val selected=state.value.selected?.takeIf {old->next.history.any {it.id==old.first.id && it.payload==old.first.payload}}
                mutable.value=if(preserveHistorySelection) next.copy(selected=selected) else next
            } catch(e:CancellationException) {throw e}
            catch(_:Exception) {mutable.update {it.copy(loading=false,fatal=true,message="Не удалось прочитать оплату. Данные сохранены; повторите открытие")}}
            finally {mutable.update {it.copy(pending=false)}}
        }
    }
    private suspend fun readState(includeHistory: Boolean=true): SaleUi=db.withTransaction {
        WorkspaceRepository(db).initialize();ShiftRepository(db).initialize()
        val w=WorkspaceRepository(db).snapshot();val s=ShiftRepository(db).snapshot();val d=checkout.load();val progress=splits.load();val terminal=SmartXCheckout(db).load()
        if(progress!=null && progress.checkout!=d) error("Сохранённые части не совпадают с оплатой")
        val split=progress ?: d?.takeIf {it.draft.parts.size>1}?.let {SplitProgress(splits.revision(),it,emptySet(),format=2)}
        if(!includeHistory) return@withTransaction SaleUi(loading=false,work=w,shift=s,draft=d,draftRevision=checkout.revision(),form=form(d?.draft,w),split=split,
            completed=repo.unacknowledged()?.let {repo.receipt(it)},terminalOperation=terminal?.operationId,terminalAmount=terminal?.amount,terminalSaleFailure=terminal?.saleFailure,
            pendingCardPartId=terminal?.takeIf { it.method == "card" }?.splitPartId)
        val page=historyPage(ReceiptHistoryCursor())
        val history=(page.native+page.web.map {it.summary()}).sortedWith(compareByDescending<ReceiptEntity> {it.createdAt}.thenBy {it.id})
        val snapshots=page.native.mapNotNull {r->runCatching {r.id to ReceiptCodec.decode(r.payload)}.getOrNull()}.toMap()
        val types=snapshots.mapValues {it.value.cart.details.type}+page.web.mapNotNull {r->r.type()?.let {r.id to it}}.toMap()
        val methods=snapshots.mapValues {receiptPaymentLabel(it.value)}+page.web.associate {it.id to it.paymentLabel()}
        SaleUi(loading=false,work=w,shift=s,draft=d,receiptTypes=types,receiptMethods=methods,receiptDiscounts=snapshots.filterValues {it.quote.discount>0}.keys,draftRevision=checkout.revision(),form=form(d?.draft,w),history=history,historyRefunds=db.refunds().forReceipts(page.native.map {it.id}),webHistory=page.web.associateBy {it.id},historyMore=page.more,historyCursor=page.cursor,
            completed=repo.unacknowledged()?.let {repo.receipt(it)},split=split,terminalOperation=terminal?.operationId,terminalAmount=terminal?.amount,terminalSaleFailure=terminal?.saleFailure,
            terminalPaidReceipts=snapshots.filterValues {it.terminalReceipt!=null}.keys,
            pendingCardPartId=terminal?.takeIf { it.method == "card" }?.splitPartId)
    }
    private fun splitOperation(block: suspend ()->Unit) {
        if(state.value.pending || state.value.splitUncertain || state.value.unresolved!=null) return
        val previousForm=state.value.form
        mutable.update {it.copy(pending=true,message=null,partPreview=null)}
        viewModelScope.launch {
            try {
                val next=withContext(Dispatchers.IO) {block();readState(false)}
                mutable.value=next
            } catch(e:CancellationException) {throw e}
            catch(e:Exception) {
                try {
                    val next=withContext(Dispatchers.IO) {readState(false)}
                    mutable.value=next.copy(form=if(next.split==null) previousForm else next.form,loyaltyBlocked=e is CatalogFailure && e.kind=="loyalty",message=if(e is CatalogFailure || e is IllegalArgumentException) e.message else "Не удалось сохранить изменение. Показано сохранённое состояние; повторите действие")
                } catch(e2:CancellationException) {throw e2}
                catch(_:Exception) {mutable.update {it.copy(splitUncertain=true,message="Не удалось прочитать результат. Повторите открытие сохранённой оплаты; новые действия временно запрещены")}}
            } finally {mutable.update {it.copy(pending=false)}}
        }
    }
    fun startSplit() {
        val ui=state.value
        if(ui.loading || ui.fatal || ui.completed!=null || ui.split!=null || ui.terminalOperation!=null) return
        splitOperation {
            val discounts=ui.form.discounts.filterValues {it.type!="none"}.mapValues {SaleDiscount(it.value.type,it.value.value,it.value.name)}
            val w=verifyLoyalty(ui.work!!,discounts);mutable.update {it.copy(work=w)}
            val s=ui.shift!!;val active=s.active ?: throw CatalogFailure("shift","Откройте смену перед оплатой")
            val q=quote(ui.copy(work=w));val f=ui.form
            val parts=f.parts.map {PaymentInput(it.method,ShiftRules.cash(it.amount),if(it.method=="cash" && it.given.isNotBlank()) ShiftRules.cash(it.given) else null)}
            val old=ui.draft?.draft
            val command=old?.takeIf {it.sessionId==w.cart.sessionId && it.cartRevision==w.cartRevision && it.shiftId==active.id && it.shiftRevision==s.revision}?.commandId ?: UUID.randomUUID().toString()
            checkout.saveSplit(ui.draftRevision,CheckoutDraft(command,w.cart.sessionId,w.cartRevision,active.id,s.revision,active.actorId,
                f.discounts.filterValues {it.type!="none"}.mapValues {SaleDiscount(it.value.type,it.value.value,it.value.name)},q.delivery,parts))
        }
    }
    fun changeSplit(action: SplitEdit) {
        val p=state.value.split ?: return
        splitOperation {
            if(p.paid.isEmpty()) {
                val edited=action.apply(p.editable())
                // Before any confirmation IDs have no financial result; checkout1 stores the inputs.
                checkout.saveSplit(p.checkout.revision,p.checkout.draft.copy(parts=edited.parts.map {it.payment}))
            } else splits.edit(UUID.randomUUID().toString(),p.checkout,p.revision,action)
        }
    }
    fun splitValue(kind: String,id: Long,value: String) {
        try {changeSplit(when(kind) {
            "count"->SplitEdit.Count(value.toIntOrNull() ?: 0)
            "amount"->SplitEdit.Amount(id,ShiftRules.cash(value))
            else->SplitEdit.Given(id,if(value.isBlank()) null else ShiftRules.cash(value))
        })} catch(e:Exception) {error(e,"Проверьте сумму")}
    }
    fun reviewPart(id: Long) {
        val ui=state.value;if(ui.pending || ui.splitUncertain || ui.unresolved!=null) return
        try {
            val p=ui.split ?: return;val target=p.editable().parts.single {it.id==id}
            if(target.paid) return
            SplitEditor.validate(p.editable().copy(parts=p.editable().parts.map {if(it.id==id) it.copy(paid=true) else it}))
            mutable.update {it.copy(partPreview=target,message=null)}
        } catch(e:Exception) {error(e,"Проверьте часть оплаты")}
    }
    fun dismissPart() {if(!state.value.pending) mutable.update {it.copy(partPreview=null)}}
    /** Persist tender, then confirm the same durable part; a failed tender write never confirms. */
    fun payCashPart(id: Long,raw: String, useTerminal: Boolean = false) {
        val p=state.value.split ?: return
        val given=try {ShiftRules.cash(raw)} catch(e:Exception) {error(e,"Проверьте внесённую сумму");return}
        val action=SplitEdit.Given(id,given)
        val candidate=try {action.apply(p.editable())} catch(e:Exception) {error(e,"Проверьте внесённую сумму");return}
        val mixed = p.checkout.draft.parts.any { it.method == "card" }
        val cashBlocked = if (p.terminal != null) !useTerminal else mixed && terminalEnabled() && !canTakeCashFirst(p)
        if (cashBlocked) {
            mutable.update { it.copy(message = "Сначала оплатите картой, затем внесите остаток наличными на терминале") }
            return
        }
        if (useTerminal && candidate.parts.count { !it.paid } > 1) {
            mutable.update { it.copy(message = "Сначала оплатите остальные части. Наличные отправляются на терминал последними") }
            return
        }
        val save: suspend () -> SplitProgress = {
            if(p.paid.isEmpty()) checkout.saveSplit(p.checkout.revision,p.checkout.draft.copy(parts=candidate.parts.map {it.payment}))
            else splits.edit(UUID.randomUUID().toString(),p.checkout,p.revision,action)
            val saved=checkout.load() ?: throw CatalogFailure("split","Оплата не найдена")
            val current=splits.load()
            current ?: SplitProgress(splits.revision(),saved,emptySet(),format=2)
        }
        if (useTerminal) {
            runTerminal(partId = id, partAmount = candidate.parts.single { it.id == id }.payment.amount) {
                val target = smartXTarget(SmartXIntegration.CASH) ?: throw CatalogFailure("smartx","Включите оплату наличными на терминале")
                val progress = save()
                splitTerminal.pay(progress, id, target, observer())
            }
        } else splitOperation {
            val progress = save()
            val payment = progress.editable().parts.single { it.id == id }.payment
            splits.confirmPart(progress.checkout,id,payment,progress.revision)
        }
    }

    fun integratedCard(): Boolean = state.value.split?.let { it.terminal != null || terminalEnabled() } == true

    fun canTakeCashFirst(progress: SplitProgress): Boolean = progress.terminal == null && cashTerminalEnabled() &&
        progress.checkout.draft.parts.count { it.method == "card" } == 1 &&
        progress.paid.none { progress.checkout.draft.parts[it].method == "card" }

    private fun payCardPart(p: SplitProgress, id: Long) {
        val part = p.editable().parts.single { it.id == id }
        lastExchange.value = null
        runTerminal(partId = id, partAmount = part.payment.amount) {
            val target = smartXTarget(SmartXIntegration.CARD) ?: throw CatalogFailure("smartx","Включите оплату картой на терминале")
            if (p.checkout.draft.parts.any { it.method == "cash" } && smartXTarget(SmartXIntegration.CASH) != target)
                throw CatalogFailure("smartx","Для смешанного чека включите оплату наличными на этом же терминале")
            splitTerminal.pay(p, id, target, observer())
        }
    }

    fun confirmPart() {
        val ui=state.value;val p=ui.split ?: return;val target=ui.partPreview ?: return
        if (integratedCard()) {
            dismissPart()
            payCardPart(p, target.id)
            return
        }
        splitOperation {splits.confirmPart(p.checkout,target.id,target.payment,p.revision)}
    }
    fun completeSplit() {
        val ui=state.value;val p=ui.split ?: return
        if(ui.pending || ui.splitUncertain || !p.complete) return
        try {
            val q=quote(ui);val payment=SaleMoney.payments(q,p.checkout.draft.parts,ui.shift!!.currentCash)
            mutable.update {it.copy(preview=p.checkout,quote=q,payment=payment,message=null,autoCommitting=true)}
            commit()
        } catch(e:Exception) {error(e,"Не удалось подготовить завершение продажи")}
    }
    fun leaveSplit() {
        val p=state.value.split ?: return
        splitOperation {
            if(p.paid.isNotEmpty()) splits.cancel(UUID.randomUUID().toString(),p)
            else checkout.discard(p.checkout.revision)
        }
    }
    fun edit(change: (SaleForm)->SaleForm) {if(!state.value.pending && state.value.unresolved==null && state.value.split==null && state.value.terminalOperation==null && !state.value.splitUncertain) mutable.update {it.copy(form=change(it.form),preview=null,message=null)}}
    fun dismissPreview() {if(!state.value.pending) mutable.update {
        it.copy(preview=null)
    }}
    fun equal(count: Int) {
        try {
            val values=SaleMoney.equalParts(quote(state.value).total,count)
            edit {it.copy(mode="split",parts=values.map {v->PartField("cash",decimal(v),"")})}
        } catch(e:Exception) {mutable.update {it.copy(message=e.message ?: "Проверьте сумму заказа")}}
    }
    private fun quote(ui: SaleUi): SaleQuote {
        val cart=ui.work!!.cart;val f=ui.form
        val discounts=f.discounts.filterValues {it.type!="none"}.mapValues {SaleDiscount(it.value.type,it.value.value,it.value.name)}
        val delivery=if(cart.details.type=="delivery") ui.work.sourceDelivery?.takeIf {it.name==f.tariff && it.fee==ShiftRules.cash(f.fee)} ?: DeliveryCharge("manual",f.tariff,ShiftRules.cash(f.fee),1) else null
        return com.mendelev.mpos.domain.loyalty.LoyaltyRules.quote(cart,discounts,delivery)
    }
    fun estimate(): SaleQuote?=runCatching {quote(state.value)}.getOrNull()
    fun terminalEnabled(): Boolean = runCatching { smartXTarget(SmartXIntegration.CARD)!=null }.getOrDefault(false)
    fun cashTerminalEnabled(): Boolean = runCatching { smartXTarget(SmartXIntegration.CASH) != null }.getOrDefault(false)

    fun payCash(useTerminal: Boolean) {
        edit { it.copy(mode = "cash", given = it.given.ifBlank { "0" }.trimEnd(',', '.')) }
        prepare(autoCommit = true, inspection = null, cashTerminal = useTerminal)
    }

    internal fun inspectTerminal(generation: Long) {
        val permit = AdminAuthorization(Administration.session, generation)
        if (!permit.current() || !terminalEnabled() || state.value.pending) return
        edit { it.copy(mode = "card") }
        prepare(false, permit)
    }

    internal fun dismissTerminalPreview() { pendingInspection.value = null }

    internal fun sendTerminalPreview() {
        val review = pendingInspection.value ?: return
        pendingInspection.value = null
        if (!review.permit.current() || state.value.pending || state.value.draft != review.checkout) return
        runTerminal {
            smartX.start(review.checkout, review.target, review.json, review.permit, observer())
        }
    }

    private fun observer(): ((SmartXExchange) -> Unit)? {
        val session = Administration.session
        val generation = session.state.value.generation
        if (!session.current(generation)) return null
        return { exchange ->
            lastExchange.update { previous ->
                if (!session.current(generation)) return@update previous
                val steps = previous?.takeIf { it.generation == generation }?.exchanges.orEmpty()
                val last = steps.lastOrNull()
                val completed = last?.http == null && last?.command == exchange.command && last.request == exchange.request
                TerminalDiagnostic(generation, ((if (completed) steps.dropLast(1) else steps) + exchange).takeLast(8))
            }
        }
    }

    fun payCard() = payCard(state.value)

    private fun payCard(ui: SaleUi, retry: SavedCheckout? = null) {
        prepare(autoCommit = false, inspection = null, retry = retry, ui = ui.copy(form = ui.form.copy(mode = "card")))
    }

    fun prepare()=prepare(false)
    fun prepare(autoCommit: Boolean) = prepare(autoCommit, null)
    private fun prepare(autoCommit: Boolean, inspection: AdminAuthorization?, cashTerminal: Boolean? = null,
        retry: SavedCheckout? = null, ui: SaleUi = state.value) {
        if(ui.loading || ui.pending || ui.fatal || ui.unresolved!=null || ui.completed!=null || ui.split!=null || ui.terminalOperation!=null) return
        if (retry == null) lastExchange.value = null
        mutable.value = ui.copy(pending = true, message = null, terminalMessage = null, terminalCancelled = false)
        viewModelScope.launch {
            var preparedSuccessfully=false
            var target: SmartXTarget?=null
            try {
                target=when(ui.form.mode) {
                    "card" -> smartXTarget(SmartXIntegration.CARD)
                    "cash" -> if (cashTerminal == false) null else smartXTarget(SmartXIntegration.CASH).also {
                        if (cashTerminal == true && it == null) {
                            throw CatalogFailure("smartx", "Оплата наличными через терминал отключена в сетевых настройках")
                        }
                    }
                    else -> null
                }
                if (retry != null && target == null)
                    throw CatalogFailure("smartx", "Оплата картой через терминал отключена в сетевых настройках")
                val prepared=withContext(Dispatchers.IO) {
                    val discounts=ui.form.discounts.filterValues {it.type!="none"}.mapValues {SaleDiscount(it.value.type,it.value.value,it.value.name)}
                    val w=verifyLoyalty(ui.work!!,discounts);mutable.update {it.copy(work=w)}
                    val s=ui.shift!!;val active=s.active ?: throw CatalogFailure("shift","Откройте смену перед оплатой")
                    val q=quote(ui.copy(work=w));val f=ui.form
                    val parts=when(f.mode) {
                        "cash"->listOf(PaymentInput("cash",q.total,ShiftRules.cash(f.given)))
                        "card"->listOf(PaymentInput("card",q.total))
                        else->f.parts.map {PaymentInput(it.method,ShiftRules.cash(it.amount),if(it.method=="cash") ShiftRules.cash(it.given) else null)}
                    }
                    val p=SaleMoney.payments(q,parts,s.currentCash)
                    val old=ui.draft?.draft
                    val command=old?.takeIf {it.sessionId==w.cart.sessionId && it.cartRevision==w.cartRevision && it.shiftId==active.id && it.shiftRevision==s.revision}?.commandId ?: UUID.randomUUID().toString()
                    val d=CheckoutDraft(command,w.cart.sessionId,w.cartRevision,active.id,s.revision,active.actorId,
                        f.discounts.filterKeys {id->w.cart.lines.any {it.id==id}}.filterValues {it.type!="none"}.mapValues {SaleDiscount(it.value.type,it.value.value,it.value.name)},q.delivery,parts)
                    if (retry != null && retry.draft.copy(commandId = command) != d)
                        throw CatalogFailure("smartx", "Заказ изменился. Откройте оплату заново")
                    val saved = checkout.save(ui.draftRevision, d)
                    Triple(saved,q,p)
                }
                mutable.update {it.copy(draft=prepared.first,draftRevision=prepared.first.revision,preview=prepared.first.takeIf {target==null},loyaltyBlocked=false,autoCommitting=autoCommit,quote=prepared.second,payment=prepared.third)}
                if (inspection != null) {
                    val terminal = target ?: throw CatalogFailure("smartx", "Подключите оплату картой через iKassa")
                    val json = withContext(Dispatchers.IO) {
                        inspection.write { repo.prepareSmartX(prepared.first, terminal, previewOnly = true).second.toString() }
                    }
                    if (inspection.current()) pendingInspection.value = TerminalPreview(prepared.first, terminal, json, inspection)
                    return@launch
                }
                preparedSuccessfully=true
            } catch(e:CancellationException) {throw e}
            catch(e:Exception) {error(e,"Не удалось сохранить подготовленную оплату. Повторите проверку")}
            finally {
                // Automatic payments stay busy until the terminal or local sale finishes.
                if (!preparedSuccessfully || (target == null && !autoCommit)) mutable.update { it.copy(pending = false) }
            }
            if (preparedSuccessfully) {
                val terminal = target
                if (terminal != null) {
                    val saved = checkNotNull(state.value.draft)
                    runTerminal(prepared = true) { smartX.start(saved, terminal, observe = observer()) }
                } else if (autoCommit) commit(prepared = true)
            }
        }
    }
    private fun error(e: Exception,fallback: String) {mutable.update {it.copy(message=if(e is CatalogFailure || e is IllegalStateException || e is IllegalArgumentException) e.message ?: fallback else fallback,loyaltyBlocked=e is CatalogFailure && e.kind=="loyalty")}}
    fun continueWithoutGift() {
        val ui=state.value;val w=ui.work ?: return;val selection=w.cart.loyalty ?: return
        if(ui.pending || ui.unresolved!=null || ui.completed!=null || ui.split!=null) return
        mutable.update {it.copy(pending=true)}
        viewModelScope.launch {
            try {
                val next=withContext(Dispatchers.IO) {
                    WorkspaceRepository(db).cart(CartAction.SetLoyalty(if(selection.selected.isEmpty()) null else selection.copy(selected=emptySet(),verified=""),w.cartRevision),UUID.randomUUID().toString(),w.cart.sessionId)
                    readState()
                }
                mutable.value=next
            } catch(e:CancellationException) {throw e} catch(e:Exception) {error(e,"Не удалось убрать подарок")}
            finally {mutable.update {it.copy(pending=false)}}
        }
    }
    fun retryTerminalCard() {
        val ui = state.value
        if (!ui.canRetryCard) return
        if (ui.retryPartId != null) {
            payCardPart(ui.split ?: return, ui.retryPartId)
            return
        }
        val saved = ui.draft ?: return
        closeCardPayment(retry = true) { reopened ->
            // Rebuild the payment from the reopened order, retaining the cashier's discounts and delivery.
            val work = checkNotNull(reopened.work)
            payCard(reopened.copy(form = form(saved.draft, work)), saved)
        }
    }

    fun checkTerminal() {
        val ui = state.value
        val saved = ui.draft ?: return
        if (ui.terminalOperation != null) runTerminal {
            if (ui.split != null) splitTerminal.check(saved, observer()) else smartX.resume(saved, observer())
        }
    }

    fun cancelCardPayment(onBack: () -> Unit) = closeCardPayment(retry = false) { reopened ->
        mutable.value = reopened
        onBack()
    }

    private fun closeCardPayment(retry: Boolean, onReleased: (SaleUi) -> Unit) {
        val ui = state.value
        if (cancellingCard || ui.savingManual || ui.completed != null || ui.pending && !ui.terminalBusy) return
        val activeJob = terminalJob?.takeIf { it.isActive }
        cancellingCard = true
        runTerminal(prepared = true, onReleased = onReleased) {
            activeJob?.cancelAndJoin()
            val saved = checkout.load() ?: return@runTerminal
            if (saved != ui.draft) throw CatalogFailure("smartx", "Заказ изменился. Откройте оплату заново")
            val attempt = SmartXCheckout(db).load()
            val target = if (retry) smartXTarget(SmartXIntegration.CARD)
                ?: throw CatalogFailure("smartx", "Оплата картой через терминал отключена в сетевых настройках")
            else null
            if (attempt != null) {
                if (attempt.splitPartId == null) smartX.closePayment(saved, target, observer())
                else splitTerminal.confirmUnpaid(saved, attempt.operationId)
            }
            if (checkout.load() == saved && splits.load() == null) checkout.discard(saved.revision)
        }
    }

    fun closeTerminal() {
        val ui = state.value
        if (ui.pending) return
        val saved = ui.draft
        if (ui.split != null) {
            mutable.update { it.copy(terminalMessage = null, terminalCancelled = false, retryPartId = null, splitDialogClosed = true) }
            return
        }
        if (ui.terminalOperation != null && saved != null) {
            runTerminal { smartX.closePayment(saved) }
        } else {
            mutable.update { it.copy(terminalMessage = null, terminalCancelled = false, terminalAmount = null) }
        }
    }

    fun confirmManualCard() {
        val ui = state.value
        val saved = ui.draft ?: return
        if (saved.draft.parts.singleOrNull()?.method != "card" ||
            (ui.terminalOperation == null && ui.terminalMessage == null)) return
        runTerminal(manual = true) { repo.confirmManualCard(saved, ui.terminalOperation) }
    }

    fun reopenSplitPayment() { mutable.update { it.copy(splitDialogClosed = false) } }

    fun reconcileSplit(paid: Boolean, retryCard: Boolean = false) {
        val ui = state.value
        val saved = ui.split?.checkout ?: return
        val operation = ui.terminalOperation ?: return
        runTerminal(manual = paid, partId = ui.pendingCardPartId) {
            if (paid) splitTerminal.confirmManually(saved, operation)
            else if (retryCard) {
                val target = smartXTarget(SmartXIntegration.CARD) ?: throw CatalogFailure("smartx","Включите оплату картой на терминале")
                splitTerminal.retryCard(saved, operation, target, observer())
            } else splitTerminal.confirmUnpaid(saved, operation)
        }
    }

    private fun runTerminal(manual: Boolean = false, prepared: Boolean = false, partId: Long? = null,
        partAmount: Long? = null, onReleased: ((SaleUi) -> Unit)? = null, block: suspend () -> Unit) {
        val ui = state.value
        if (ui.pending && !prepared) return
        val amount = partAmount ?: ui.terminalAmount ?: ui.quote?.total
        val card = ui.draft?.draft?.parts?.singleOrNull()?.method == "card" ||
            ui.split?.editable()?.parts?.any { it.id == partId && it.payment.method == "card" } == true || ui.terminalCardBusy
        mutable.update { it.copy(pending = true, message = null, terminalBusy = true, savingManual = manual, terminalCardBusy = card,
            terminalAmount = amount, terminalMessage = null, terminalCancelled = false, splitDialogClosed = false, retryPartId = null) }
        terminalJob = viewModelScope.launch {
            var released: SaleUi? = null
            try {
                val diagnostic = observer()
                val trace = SmartXOpenTrace(active = { diagnostic != null }) { entry, _ ->
                    diagnostic?.invoke(SmartXExchange(entry.request, entry.http, entry.response, entry.operation))
                }
                val next = withContext(Dispatchers.IO + trace) {
                    block()
                    readState(false)
                }
                if (onReleased != null && next.completed == null && next.terminalOperation == null && next.split == null) {
                    released = next
                } else mutable.value = next
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val next = try {
                    withContext(Dispatchers.IO) { readState(false) }
                } catch (readError: CancellationException) {
                    throw readError
                } catch (_: Exception) {
                    mutable.update { it.copy(fatal = true, message = "Не удалось прочитать результат оплаты. Откройте оплату повторно") }
                    return@launch
                }
                if (next.completed != null) {
                    mutable.value = next
                    return@launch
                }
                val detail = if (manual) {
                    "Не удалось сохранить чек. Не списывайте деньги повторно. " +
                        ((e as? CatalogFailure)?.message ?: "Повторите сохранение.")
                } else (e as? CatalogFailure)?.message ?: if (next.terminalOperation == null) {
                    "Проверьте подключение терминала"
                } else {
                    "Проверьте результат оплаты на терминале"
                }
                val retry = partId?.takeIf { id -> next.terminalOperation == null &&
                    next.split?.editable()?.parts?.any { it.id == id && it.payment.method == "card" && !it.paid } == true }
                mutable.value = next.copy(terminalAmount = next.terminalAmount ?: amount, terminalMessage = detail, manualFailed = manual, retryPartId = retry,
                    terminalCancelled = e is CatalogFailure && e.kind == "smartx-cancelled")
            } finally {
                if (onReleased != null) cancellingCard = false
                if (!cancellingCard && released == null) mutable.update { it.copy(pending = false, terminalBusy = false, savingManual = false, terminalCardBusy = false) }
            }
            // Hand the reopened order directly to the next action without publishing an idle state on retry.
            released?.let { onReleased?.invoke(it) }
        }
    }

    fun commit() = commit(prepared = false)

    private fun commit(prepared: Boolean) {
        val ui=state.value;val saved=ui.preview ?: ui.unresolved ?: return
        if (ui.pending && !prepared) return
        mutable.update {it.copy(pending=true,message=null)}
        viewModelScope.launch {
            try {
                val result=withContext(Dispatchers.IO) {val id=repo.commit(saved);repo.receipt(id) ?: error("Не найден чек")}
                mutable.update {it.copy(completed=result,preview=null,unresolved=null)}
            } catch(e:CancellationException) {throw e}
            catch(e:Exception) {
                // A failed response can follow a successful commit. Never create a new command to retry.
                try {
                    val result=withContext(Dispatchers.IO) {repo.outcome(saved.draft.commandId)?.let {repo.receipt(it.id)}}
                    if(result!=null) mutable.update {it.copy(completed=result,preview=null,unresolved=null)}
                    else {
                        mutable.update { it.copy(preview = null, unresolved = null) }
                        error(e, "Продажа не сохранена. Заказ и оплата сохранены для повтора")
                    }
                } catch(e2:CancellationException) {throw e2}
                catch(_:Exception) {mutable.update {it.copy(unresolved=saved,preview=null,message="Не удалось определить результат. Повторите проверку результата; новую оплату не создавайте")}}
            } finally {mutable.update {it.copy(pending=false)}}
        }
    }
    fun finish(done: ()->Unit) {
        val id=state.value.completed?.first?.id ?: return
        if(state.value.pending) return
        mutable.update {it.copy(pending=true)}
        viewModelScope.launch {
            try {withContext(Dispatchers.IO) {repo.acknowledge(id);readState(false)}.let {mutable.value=it.copy(pending=true)};done()}
            catch(e:CancellationException) {throw e}
            catch(e:Exception) {error(e,"Не удалось закрыть результат. Чек сохранён")}
            finally {mutable.update {it.copy(pending=false)}}
        }
    }
    private var paymentAuthority: com.mendelev.mpos.core.access.AdminAuthorization?=null
    private var paymentCommand: String?=null
    fun editReceiptPayment() {
        val u=state.value;val selected=u.selected ?: return
        if(u.pending) return
        val admin=com.mendelev.mpos.core.access.Administration.session.state.value.active
        if(!admin && u.shift?.active?.id!=selected.first.shiftId) {mutable.update {it.copy(message="После закрытия смены изменить оплату может только администратор")};return}
        paymentAuthority=try {if(admin) com.mendelev.mpos.core.access.AdminForms(viewModelScope).permit() else null} catch(e:Exception) {mutable.update {it.copy(message=e.message)};return}
        paymentCommand=UUID.randomUUID().toString()
        mutable.update {it.copy(paymentEditing=selected,paymentEditError=null,message=null)}
    }
    fun dismissPaymentEdit() {if(!state.value.pending) {paymentAuthority=null;paymentCommand=null;mutable.update {it.copy(paymentEditing=null,paymentEditError=null)}}}
    fun confirmReceiptPayment() {
        val u=state.value;val selected=u.paymentEditing ?: return
        val command=paymentCommand ?: return
        if(u.pending) return
        val to=if(selected.second.payment.parts.single().method=="cash") "card" else "cash"
        val permit=paymentAuthority
        mutable.update {it.copy(pending=true,paymentEditError=null)}
        viewModelScope.launch {
            try {
                val latest=withContext(Dispatchers.IO) {
                    val repo=ReceiptPaymentCorrectionRepository(db)
                    if(repo.outcome(command)!=selected.first.id) {
                        if(permit!=null) permit.write {repo.commit(command,selected.first.id,selected.first.payload,to,true)}
                        else repo.commit(command,selected.first.id,selected.first.payload,to,false)
                    }
                    SaleRepository(db).receipt(selected.first.id) ?: error("Не найден чек")
                }
                val shift=withContext(Dispatchers.IO) {ShiftRepository(db).snapshot()}
                mutable.update {it.copy(selected=latest,history=it.history.map {r->if(r.id==latest.first.id) latest.first else r},
                    receiptMethods=it.receiptMethods+(latest.first.id to receiptPaymentLabel(latest.second)),shift=shift,paymentEditing=null,paymentEditError=null)}
            } catch(e:CancellationException) {throw e}
            catch(e:Exception) {mutable.update {it.copy(paymentEditError=e.message ?: "Не удалось проверить исправление. Повторите той же кнопкой")}}
            finally {mutable.update {it.copy(pending=false)}}
        }
    }
    private var receiptRequest=0L
    fun moreHistory() {
        val before=state.value
        if(before.pending || before.historyLoading || !before.historyMore) return
        val request=++historyEpoch
        mutable.update {it.copy(historyLoading=true)}
        historyJob=viewModelScope.launch {
            try {
                val page=withContext(Dispatchers.IO) {historyPage(before.historyCursor)}
                val snapshots=withContext(Dispatchers.IO) {page.native.associate {it.id to ReceiptCodec.decode(it.payload)}}
                val refunds=withContext(Dispatchers.IO) {db.refunds().forReceipts(page.native.map {it.id})}
                if(request!=historyEpoch || state.value.historyCursor!=before.historyCursor || state.value.pending) return@launch
                mutable.update {it.copy(
                    history=(it.history+page.native+page.web.map {r->r.summary()}).distinctBy {r->r.id}.sortedWith(compareByDescending<ReceiptEntity> {r->r.createdAt}.thenBy {r->r.id}),
                    historyRefunds=(it.historyRefunds+refunds).distinctBy {r->r.id},webHistory=it.webHistory+page.web.associateBy {r->r.id},historyMore=page.more,historyCursor=page.cursor,
                    receiptTypes=it.receiptTypes+snapshots.mapValues {v->v.value.cart.details.type}+page.web.mapNotNull {r->r.type()?.let {r.id to it}}.toMap(),
                    receiptDiscounts=it.receiptDiscounts+snapshots.filterValues {s->s.quote.discount>0}.keys,
                    terminalPaidReceipts=it.terminalPaidReceipts+snapshots.filterValues {s->s.terminalReceipt!=null}.keys,
                    receiptMethods=it.receiptMethods+snapshots.mapValues {v->receiptPaymentLabel(v.value)}+page.web.associate {r->r.id to r.paymentLabel()})}
            } catch(e:CancellationException) {throw e}
            catch(_:Exception) {if(request==historyEpoch) mutable.update {it.copy(message="Не удалось загрузить следующие чеки. Повторите действие")}}
            finally {if(request==historyEpoch) {historyJob=null;mutable.update {it.copy(historyLoading=false)}}}
        }
    }
    fun select(id: String) {
        if(id in state.value.webHistory) {mutable.update {it.copy(selected=null)};return}
        val request=++receiptRequest
        mutable.update {it.copy(selected=null,message=null)}
        viewModelScope.launch {
            try {
                val r=withContext(Dispatchers.IO) {repo.receipt(id) ?: error("Чек не найден")}
                if(request==receiptRequest) mutable.update {it.copy(selected=r)}
            } catch(e:CancellationException) {throw e}
            catch(_:Exception) {if(request==receiptRequest) mutable.update {it.copy(message="Не удалось прочитать чек")}}
        }
    }
    fun closeDetails() {receiptRequest++;mutable.update {it.copy(selected=null)}}
}

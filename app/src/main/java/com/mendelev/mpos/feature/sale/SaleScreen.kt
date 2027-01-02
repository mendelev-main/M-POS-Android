package com.mendelev.mpos.feature.sale

import androidx.activity.compose.BackHandler
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.sale.*
import com.mendelev.mpos.domain.shift.ShiftRules
import com.mendelev.mpos.domain.workspace.OrderRules
import com.mendelev.mpos.domain.workspace.CartEngine
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private fun money(value: Long)=ShiftRules.money(value)
private fun date(value: Long)=DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(value))
private fun saleNavigationLocked(ui: SaleUi,refund: RefundUi)=(ui.pending && !ui.terminalBusy) || refund.pending || refund.unresolved!=null || ui.unresolved!=null || ui.splitUncertain || (ui.split?.paid?.isNotEmpty()==true && ui.completed==null)

/** The history shell survives loading and selection; only its body can show a spinner. */
@Composable fun SaleScreen(model: SaleViewModel,history: Boolean,onBack: ()->Unit,onHistory: ()->Unit,onShift: ()->Unit,refundModel: RefundViewModel) {
    if(history) {
        val ui by model.state.collectAsStateWithLifecycle()
        val refund by refundModel.state.collectAsStateWithLifecycle()
        ReceiptHistoryShell(onBack,!saleNavigationLocked(ui,refund)) {SaleScreenContent(model,true,onBack,onHistory,onShift,refundModel)}
    } else SaleScreenContent(model,false,onBack,onHistory,onShift,refundModel)
}
@Composable internal fun ReceiptHistoryShell(onBack: ()->Unit,navigationEnabled: Boolean=true,content: @Composable ()->Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        MposAppBar("M-POS · История чеков",navigationEnabled=navigationEnabled) {MposNavigationAction("Назад",{if(navigationEnabled)onBack()})}
        Box(Modifier.weight(1f)) {content()}
    }
}
@Composable private fun SaleScreenContent(model: SaleViewModel,history: Boolean,onBack: ()->Unit,onHistory: ()->Unit,onShift: ()->Unit,refundModel: RefundViewModel) {
    val presets by com.mendelev.mpos.feature.settings.settingsCatalogModel().state.collectAsStateWithLifecycle()
    val ui by model.state.collectAsStateWithLifecycle()
    val admin by com.mendelev.mpos.core.access.Administration.session.state.collectAsStateWithLifecycle()
    val terminalPreview by model.terminalPreview.collectAsStateWithLifecycle()
    val diagnostic by model.terminalDiagnostic.collectAsStateWithLifecycle()
    val exchange = diagnostic?.takeIf { admin.active && it.generation == admin.generation }?.exchange
    var showJson by remember(admin.generation, history) { mutableStateOf(false) }
    val printerContext=androidx.compose.ui.platform.LocalContext.current
    val printer=remember {com.mendelev.mpos.print.PrintRuntime.get(printerContext)}
    var entryReady by remember(model,history) {mutableStateOf(false)}
    LaunchedEffect(model,history) {
        if(history) model.openHistory() else model.open()
        refundModel.refresh()
        model.state.first {!it.loading && (!it.pending || it.terminalBusy)}
        entryReady=true
    }
    if(!history && (!entryReady || ui.loading)) {
        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {CircularProgressIndicator()}
        return
    }
    LaunchedEffect(ui.completed?.first?.id) {ui.completed?.let {printer.autoSale(it)}}
    val refund by refundModel.state.collectAsStateWithLifecycle()
    var hidePendingRefund by remember(refund.unresolved?.command) { mutableStateOf(false) }
    LaunchedEffect(refund.result?.id) {refund.result?.let {if(it.cash>0) printer.drawer("refund:${it.id}",automatic=true);model.refresh()}}
    val locked=saleNavigationLocked(ui,refund)
    BackHandler {if(!ui.pending) {if(refund.review!=null || refund.result!=null) refundModel.dismiss() else if(!history && ui.selected!=null && refund.unresolved==null && !refund.pending) model.closeDetails() else if(ui.partPreview!=null) model.dismissPart() else if(!history && ui.split!=null && !ui.splitUncertain && ui.unresolved==null) model.leaveSplit() else if(ui.preview!=null) model.dismissPreview() else if(!history && ui.completed!=null) model.finish(onBack) else if(!locked) onBack()}}
    val webPayment=!history && !ui.fatal
    var options by androidx.compose.runtime.saveable.rememberSaveable(ui.work?.cart?.sessionId) {mutableStateOf(false)}
    var confirmCash by remember(ui.work?.cart?.sessionId) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        if(!webPayment && !history) {
            MposAppBar(if(history) "M-POS · История чеков" else "M-POS · Оплата", navigationEnabled=!locked) {
                MposNavigationAction("Назад",{if(!locked) onBack()})
                if(!history) MposNavigationAction("История чеков",{if(!locked) onHistory()})
            }
            if(LocalMposTopNavigation.current != null && !history) {
                Row(Modifier.padding(horizontal=20.dp, vertical=8.dp)) {
                    MposButton("Назад", onBack, enabled=!locked, style=ActionStyle.Secondary)
                }
            }
        }
        if(ui.loading && !history) Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {CircularProgressIndicator()}
        else if(ui.fatal) Column(Modifier.padding(20.dp)) {MposNotice(ui.message ?: "Не удалось открыть оплату",true);MposButton("Повторить открытие",model::refresh)}
        else if(history) {
            if (exchange != null) {
                MposButton("JSON последней оплаты", { showJson = true },
                    Modifier.padding(horizontal = 20.dp), style = ActionStyle.Outline)
            }
            if(ui.message!=null) MposNotice(ui.message!!,true)
            if(refund.message!=null) MposNotice(refund.message!!,true)
            if (refund.unresolved != null && hidePendingRefund) {
                MposButton("Открыть незавершённый возврат", { hidePendingRefund = false }, style = ActionStyle.Outline)
            }
            if(refund.blocked && refund.unresolved==null) MposButton("Прочитать возвраты",refundModel::refresh,busy=refund.pending,style=ActionStyle.Secondary)
            var picked by androidx.compose.runtime.saveable.rememberSaveable {mutableStateOf(ui.selected?.first?.id.orEmpty())}
            var printNotice by remember {mutableStateOf(false)}
            val chosen=picked.takeIf {id->ui.history.any {it.id==id}} ?: ui.history.firstOrNull()?.id.orEmpty()
            LaunchedEffect(chosen,ui.selected?.first?.id,ui.history,ui.pending,ui.loading) {
                if(!ui.pending && !ui.loading && chosen.isNotEmpty() && ui.selected?.first?.id!=chosen) model.select(chosen)
            }
            ReceiptHistoryPage(ui.history,ui.receiptTypes,ui.receiptMethods,chosen,ui.selected?.takeIf {it.first.id==chosen},(ui.historyRefunds+refund.history).distinctBy {it.id},!locked,
                ui.shift?.active!=null && !refund.blocked && ui.split?.paid.isNullOrEmpty(),
                {id->picked=id;model.select(id)},
                {ui.selected?.takeIf {it.first.id==chosen}?.let {refundModel.prepare(it.first.id,ui.shift!!.active!!.actorId)}},
                {printNotice=true},ui.message,web=ui.webHistory,more=ui.historyMore,loadingMore=ui.historyLoading,onMore=model::moreHistory,onChangePayment=model::editReceiptPayment,initialLoading=ui.loading || !entryReady,discounted=ui.receiptDiscounts,
                terminalPaid=ui.terminalPaidReceipts)
            if(printNotice) ui.selected?.let {com.mendelev.mpos.print.ReceiptPrintMenu(it) {printNotice=false}}
        } else if(ui.split!=null) {
            SplitPaymentPage(ui,model)
        } else {
            val work=ui.work!!;val enabled=!locked
            PaymentPage(work.cart,model.estimate(),ui.form.given,enabled,work.cart.lines.isNotEmpty() && ui.shift?.active!=null,
                ui.message,ui.draft!=null,{value->model.edit {it.copy(given=value)}},onBack,
                {model.equal(2);model.startSplit()},
                { method ->
                    if (method == "cash") confirmCash = true
                    else {
                        model.edit { it.copy(mode = method) }
                        model.prepare()
                    }
                },
                {options=true},notice={
                    if(admin.active && exchange != null)
                        MposButton("Посмотреть JSON",{showJson=true},style=ActionStyle.Outline)
                    if(admin.active && model.terminalEnabled() && work.cart.lines.isNotEmpty() && ui.shift?.active!=null)
                        MposButton("Посмотреть JSON карты",{model.inspectTerminal(admin.generation)},enabled=enabled,style=ActionStyle.Outline)
                    if(ui.loyaltyBlocked) MposButton(if(work.cart.loyalty?.selected.isNullOrEmpty()) "Продолжить без лояльности" else "Продолжить без подарка",model::continueWithoutGift,enabled=enabled,style=ActionStyle.Secondary,modifier=Modifier.testTag("payWithoutLoyaltyGift"))
                    if(work.cart.lines.isEmpty()) Text("Заказ пуст. Добавьте товары в рабочей зоне",Modifier.testTag("checkoutEmpty"))
                    if(ui.shift?.active==null) {MposNotice("Откройте смену перед оплатой",true);MposButton("Перейти к смене",onShift,enabled=enabled,style=ActionStyle.Secondary)}
                },resolve=if(ui.unresolved!=null) {{MposButton("Проверить результат оплаты",model::commit,Modifier.fillMaxWidth().testTag("saleResolve"),busy=ui.pending)}} else null)
            if(options) MposDialog("Параметры оплаты",{if(!ui.pending) options=false},!ui.pending,wide=true) {
                val work=ui.work!!;val f=ui.form;val enabled=!locked
                if(ui.message!=null) MposNotice(ui.message!!,true)
                LazyColumn(Modifier.heightIn(max=420.dp).fillMaxWidth().testTag("checkoutOptionsFields"),verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(vertical=16.dp)) {
                    item {
                        Text("Оплата заказа",style=MaterialTheme.typography.headlineSmall)
                        Text(listOf(work.cart.details.label,OrderRules.typeLabel(work.cart.details.type)).filter {it.isNotBlank()}.joinToString(" · "))
                        Text(if(model.terminalEnabled()) "Оплата картой через терминал." else "Карта учитывается вручную. Банковский терминал не подключён.",style=MaterialTheme.typography.bodySmall)
                        if(work.cart.lines.isEmpty()) Text("Заказ пуст. Добавьте товары в рабочей зоне",Modifier.testTag("checkoutEmpty"))
                        if(ui.shift?.active==null) {MposNotice("Откройте смену перед оплатой",true);MposButton("Перейти к смене",onShift,enabled=enabled,style=ActionStyle.Secondary)}
                    }
                    items(work.cart.lines,key={it.id}) {line->
                        val discount=f.discounts[line.id] ?: DiscountField()
                        Surface(shape=MaterialTheme.shapes.large) {Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            Text(line.name,style=MaterialTheme.typography.titleMedium)
                            Text(if(line.soldByWeight) "${line.quantity.replace('.',',')} кг × ${line.unitPrice} BYN/кг" else "${line.unitPrice} BYN × ${line.quantity}")
                            if(line.options.isNotEmpty()) Text(line.options.joinToString {it.name})
                            val discounts=presets.catalog.rows(com.mendelev.mpos.domain.settings.SettingKind.DISCOUNT)
                            if(discounts.isNotEmpty()) MposSelect("Шаблон скидки",discounts.find {it.name==discount.name && it.type==discount.type && it.value==discount.value}?.id.orEmpty(),listOf("" to "Своя скидка / без скидки")+discounts.map {it.id to it.name},{id->
                                val preset=discounts.find {it.id==id}
                                model.edit {it.copy(discounts=it.discounts+(line.id to if(preset==null) DiscountField() else DiscountField(preset.type,preset.value,preset.name)))}
                            },enabled,Modifier.testTag("discountPreset:${line.id}"))
                            MposSelect("Скидка строки",discount.type,listOf("none" to "Без скидки","percent" to "Процент","fixed" to "BYN за единицу"),{type->model.edit {it.copy(discounts=it.discounts+(line.id to discount.copy(type=type)))}},enabled)
                            if(discount.type!="none") MposField(discount.value,{value->model.edit {it.copy(discounts=it.discounts+(line.id to discount.copy(value=value)))}},if(discount.type=="percent") "Скидка, %" else "Скидка на единицу, BYN",Modifier.testTag("discount:${line.id}"),enabled,numeric=true)
                        }}
                    }
                    if(work.cart.details.type=="delivery") item {
                        Text("Доставка",style=MaterialTheme.typography.titleMedium)
                        val tariffs=presets.catalog.rows(com.mendelev.mpos.domain.settings.SettingKind.DELIVERY)
                        if(tariffs.isNotEmpty()) MposSelect("Тариф доставки",tariffs.find {it.name==f.tariff && it.value==f.fee}?.id.orEmpty(),listOf("" to "Своя стоимость")+tariffs.map {it.id to "${it.name} — ${it.value} BYN"},{id->
                            tariffs.find {it.id==id}?.let {rate->model.edit {it.copy(tariff=rate.name,fee=rate.value)}}
                        },enabled,Modifier.testTag("deliveryPreset"))
                        MposField(f.tariff,{v->model.edit {it.copy(tariff=v)}},"Название тарифа",Modifier.testTag("deliveryName"),enabled)
                        MposField(f.fee,{v->model.edit {it.copy(fee=v)}},"Стоимость доставки, BYN (0 — бесплатно)",Modifier.testTag("deliveryFee"),enabled,numeric=true)
                    }
                    item {
                        Text("Способ оплаты",style=MaterialTheme.typography.titleMedium)
                        MposSelect("Оплата",f.mode,listOf("cash" to "Наличные","card" to "Карта","split" to "Разделить / смешанная"),{v->model.edit {it.copy(mode=v)}},enabled,Modifier.testTag("saleMode"))
                        if(f.mode=="cash") MposField(f.given,{v->model.edit {it.copy(given=v)}},"Получено наличными, BYN",Modifier.testTag("cashGiven"),enabled,numeric=true)
                        if(f.mode=="split") {
                            Text("Сначала сохраните части. Затем подтвердите каждую отдельно; наличные вводятся при оплате части.",style=MaterialTheme.typography.bodySmall)
                            var count by remember {mutableStateOf("2")}
                            MposField(count,{count=it},"Количество равных частей (2–10)",Modifier.testTag("splitCount"),enabled,numeric=true)
                            MposButton("Разделить поровну",{model.equal(count.toIntOrNull() ?: 0)},Modifier.testTag("splitEqual"),enabled=enabled,style=ActionStyle.Secondary)
                        }
                    }
                    if(f.mode=="split") items(f.parts.indices.toList(),key={"part$it"}) {i->
                        val p=f.parts[i]
                        fun change(next: PartField)=model.edit {it.copy(parts=it.parts.mapIndexed {n,old->if(n==i) next else old})}
                        Surface(shape=MaterialTheme.shapes.large) {Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            Text("Часть ${i+1}",style=MaterialTheme.typography.titleMedium)
                            MposSelect("Способ части",p.method,listOf("cash" to "Наличные","card" to "Карта"),{change(p.copy(method=it))},enabled)
                            MposField(p.amount,{change(p.copy(amount=it))},"Сумма части, BYN",Modifier.testTag("partAmount:$i"),enabled,numeric=true)
                            if(p.method=="cash") MposField(p.given,{change(p.copy(given=it))},"Получено, BYN",Modifier.testTag("partGiven:$i"),enabled,numeric=true)
                        }}
                    }
                    item {MposButton("Обновить заказ и смену",model::refresh,enabled=enabled,style=ActionStyle.Secondary)}
                }
                model.estimate()?.let {Text("Итого: ${money(it.total)}",Modifier.padding(horizontal=20.dp),style=MaterialTheme.typography.titleMedium)}
                if(ui.unresolved!=null) MposButton("Проверить результат оплаты",model::commit,Modifier.fillMaxWidth().padding(16.dp).testTag("saleResolve"),busy=ui.pending)
                else if(f.mode=="split") MposButton("Начать оплату по частям",model::startSplit,Modifier.fillMaxWidth().padding(16.dp).testTag("splitStart"),enabled=work.cart.lines.isNotEmpty() && ui.shift?.active!=null,busy=ui.pending)
                else MposButton("Проверить оплату",{
                    if (f.mode == "cash") {
                        options = false
                        confirmCash = true
                    } else model.prepare()
                },Modifier.fillMaxWidth().padding(16.dp).testTag("salePrepare"),enabled=work.cart.lines.isNotEmpty() && ui.shift?.active!=null,busy=ui.pending)
            }

        }
    }
    if (!history && confirmCash && !locked) {
        val terminalAvailable = model.cashTerminalEnabled()
        val suggested by produceState<Boolean?>(null, terminalAvailable) {
            value = if (terminalAvailable) model.cashTerminalDefault() else false
        }
        var useTerminal by remember(suggested) { mutableStateOf(suggested == true) }
        MposDialog("Оплата наличными", { confirmCash = false }, maxWidth = 420.dp) {
            model.estimate()?.let { Text(money(it.total), style = MaterialTheme.typography.headlineSmall) }
            if (terminalAvailable) {
                MposFlag("Терминал", useTerminal, { useTerminal = it }, enabled = suggested != null)
                Text(
                    when {
                        suggested == null -> "Проверяем настройки отправки"
                        useTerminal -> "Чек будет отправлен на терминал"
                        else -> "Чек будет проведён только в M‑POS"
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            MposButton("Оплатить", {
                confirmCash = false
                model.payCash(terminalAvailable && useTerminal)
            }, Modifier.fillMaxWidth(), enabled = !terminalAvailable || suggested != null)
        }
    }
    var printing by remember {mutableStateOf(false)}
    val paid=ui.completed
    val terminalReceipt = paid?.second?.takeIf { it.terminalReceipt != null }
    var confirmManualCard by remember(ui.terminalOperation) { mutableStateOf(false) }
    var confirmUnpaid by remember(ui.terminalOperation) { mutableStateOf(false) }
    val lastSplitPayment = ui.terminalOperation != null && ui.split?.editable()?.parts?.count { !it.paid } == 1
    if (!history && !ui.splitDialogClosed && (ui.terminalBusy || ui.terminalOperation != null || ui.terminalMessage != null || terminalReceipt != null)) {
        val status = when {
            ui.terminalBusy -> TerminalPaymentStatus.Waiting
            terminalReceipt != null -> TerminalPaymentStatus.Paid
            ui.terminalOperation != null -> TerminalPaymentStatus.Unknown
            ui.manualFailed && ui.terminalOperation == null -> TerminalPaymentStatus.SaveFailed
            ui.terminalCancelled -> TerminalPaymentStatus.Cancelled
            else -> TerminalPaymentStatus.Rejected
        }
        TerminalPaymentDialog(
            status = status,
            amount = (terminalReceipt?.quote?.total ?: ui.terminalAmount)?.let(::money),
            detail = if (ui.savingManual) "Сохраняем чек без повторного списания"
                else if (ui.terminalBusy && ui.terminalOperation != null) "Проверяем результат оплаты"
                else ui.terminalMessage ?: ui.message ?: ui.terminalSaleFailure,
            busy = ui.pending,
            onCheck = model::checkTerminal,
            onRetry = when {
                status == TerminalPaymentStatus.Unknown && (ui.canRetryCard || ui.pendingCardPartId != null) -> ({ confirmUnpaid = true })
                ui.canRetryCard -> ({ model.retryTerminalCard() })
                else -> null
            },
            onClose = {
                if (ui.split != null) model.closeTerminal() else {
                    if (terminalReceipt != null) model.finish {}
                    onBack()
                }
            },
            onJson = if (exchange != null) ({ showJson = true }) else null,
            onUnpaid = if (ui.pendingCardPartId == null && ui.draft?.draft?.parts?.singleOrNull()?.method != "card")
                ({ confirmUnpaid = true }) else null,
            onManualCard = if (lastSplitPayment && status == TerminalPaymentStatus.Unknown) {
                { confirmManualCard = true }
            } else if (status in setOf(TerminalPaymentStatus.Unknown, TerminalPaymentStatus.SaveFailed, TerminalPaymentStatus.Rejected,
                    TerminalPaymentStatus.Cancelled) && ui.draft?.draft?.parts?.singleOrNull()?.method == "card") {
                { confirmManualCard = true }
            } else null
        )
    }
    if (!history && confirmUnpaid && ui.terminalOperation != null) {
        val retry = ui.canRetryCard || ui.pendingCardPartId != null
        MposDialog(if (retry) "Повторить попытку?" else "Оплата не прошла?", { confirmUnpaid = false }, maxWidth = 420.dp) {
            Text("Убедитесь, что терминал завершил операцию без списания и больше не ожидает карту.")
            if (retry) Text("M‑POS проверит предыдущий платёж и при отсутствии признаков оплаты отправит новый запрос.")
            MposButton(if (retry) "Списания не было · повторить" else "Подтверждаю отсутствие оплаты", {
                confirmUnpaid = false
                if (ui.split != null) model.reconcileSplit(false, retryCard = retry)
                else if (retry) model.retryTerminalCard(confirmedUnpaid = true)
                else model.closeTerminal()
            }, Modifier.fillMaxWidth(), enabled = !ui.pending)
            MposButton("Отмена", { confirmUnpaid = false }, Modifier.fillMaxWidth(), style = ActionStyle.Outline)
        }
    }
    val card = ui.draft?.draft?.parts?.singleOrNull()?.takeIf { it.method == "card" }
    if (!history && confirmManualCard && lastSplitPayment) {
        MposDialog("Сверка с терминалом", { confirmManualCard = false }, maxWidth = 420.dp) {
            Text("Проверьте готовый чек терминала на сумму ${money(ui.split!!.editable().total)} и все платежи. Подтвердите только полностью оплаченный чек.")
            MposButton("Чек оплачен · сохранить вручную", {
                confirmManualCard = false
                model.reconcileSplit(true)
            }, Modifier.fillMaxWidth(), enabled = !ui.pending)
        }
    }
    if (!history && confirmManualCard && card != null) {
        MposDialog("Оплата вручную", { confirmManualCard = false }, maxWidth = 420.dp) {
            Text("Проверьте на терминале оплату на ${money(card.amount)}. Если деньги уже списаны, повторно карту не прикладывайте. Подтвердите только успешную оплату.")
            MposButton("Оплата прошла · сохранить чек", {
                confirmManualCard = false
                model.confirmManualCard()
            }, Modifier.fillMaxWidth())
        }
    }
    if(!history && (paid!=null && terminalReceipt==null || ui.preview!=null && ui.form.mode=="card")) MposDialog(if(paid!=null) "Чек оплачен" else "Оплата картой",{if(paid!=null) model.finish(onBack) else model.dismissPreview()},!ui.pending,maxWidth=560.dp) {
        if(paid!=null) {
            Column(Modifier.heightIn(max=480.dp).verticalScroll(rememberScrollState()).testTag("saleSuccess")) {ReceiptBody(paid)}
            ui.message?.let {MposNotice(it,true)}
            if(exchange!=null) MposButton("Посмотреть JSON",{showJson=true},style=ActionStyle.Outline)
            Row(Modifier.fillMaxWidth().padding(top=16.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                MposPosControl("Печать",{printing=true},Modifier.weight(1f).testTag("receiptPrint"),!ui.pending,PosControl.Secondary,height=48.dp,radius=16.dp)
                MposPosControl("Готово",{model.finish(onBack)},Modifier.weight(1f).testTag("saleDone"),!ui.pending,PosControl.Cash,height=48.dp,radius=16.dp)
            }
        } else {
            Text("Проведите оплату на терминале", style=MaterialTheme.typography.bodyLarge)
            Text(money(ui.quote!!.total),Modifier.fillMaxWidth().padding(vertical=24.dp).testTag("salePreviewTotal"),style=MaterialTheme.typography.displaySmall,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
            ui.message?.let {MposNotice(it,true)}
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                MposPosControl("Отмена",model::dismissPreview,Modifier.weight(1f),!ui.pending,PosControl.Secondary,height=52.dp,radius=16.dp)
                MposPosControl("Оплата прошла",
                    model::commit,Modifier.weight(1f).testTag("saleConfirm"),!ui.pending,PosControl.Card,height=52.dp,radius=16.dp)
            }
        }
    }
    val review = terminalPreview?.takeIf { admin.active && it.permit.generation == admin.generation }
    if(!history && review!=null) MposDialog("JSON запроса SALE",model::dismissTerminalPreview,maxWidth=760.dp) {
        TerminalJsonBody(listOf("Запрос перед отправкой" to org.json.JSONObject(review.json).toString(2)))
        MposButton("Отправить на терминал",model::sendTerminalPreview,Modifier.fillMaxWidth(),enabled=!ui.pending)
    }
    if(showJson && exchange!=null) MposDialog("JSON оплаты через терминал",{showJson=false},maxWidth=760.dp) {
        TerminalJsonBody(listOf("Отправленный запрос ${exchange.command}" to exchange.request,
            ("Ответ терминала"+(exchange.http?.let {" · HTTP $it"} ?: "")) to
                (exchange.response ?: if(ui.terminalBusy) "Ожидаем ответ…" else "JSON-ответ не получен")))
    }
    if(printing && paid!=null) com.mendelev.mpos.print.ReceiptPrintWindow(paid) {printing=false}
    if(ui.preview!=null && !history && ui.form.mode!="card" && !ui.autoCommitting) MposDialog("Подтверждение оплаты",model::dismissPreview,!ui.pending,wide=true) {
        val q=ui.quote!!;val p=ui.payment!!
        Column(Modifier.heightIn(max=400.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("Итого: ${money(q.total)}",Modifier.testTag("salePreviewTotal"),style=MaterialTheme.typography.titleLarge)
            Text("Скидки: ${money(q.discount)}")
            Text("Наличные: ${money(p.cash)} · Карта: ${money(p.card)}")
            p.parts.filter {it.method=="cash"}.forEachIndexed {i,part->Text("Сдача ${i+1}: ${money(part.change!!)}",Modifier.testTag("saleChange:$i"))}
            if(p.deliveryCashOut>0) Text("Выдать за доставку: ${money(p.deliveryCashOut)}")
            Text("После продажи в кассе: ${money(p.expectedCashAfter)}")
            Text("Подтверждение сохранит чек и спишет товары. Карта — ручной учёт.",style=MaterialTheme.typography.bodySmall)
        }
        if(ui.message!=null) MposNotice(ui.message!!,true)
        MposButton("Подтвердить оплату",model::commit,Modifier.fillMaxWidth().testTag("saleConfirm"),busy=ui.pending)
    }
    ui.paymentEditing?.let {selected->ReceiptPaymentEditWindow(selected,ui.pending,ui.paymentEditError,model::dismissPaymentEdit,model::confirmReceiptPayment)}
    ui.partPreview?.let {part->MposDialog("Оплата картой",model::dismissPart,!ui.pending) {
        val integrated = model.integratedCard()
        val mixed = ui.split?.checkout?.draft?.parts?.any { it.method == "cash" } == true
        Text(when {
            integrated && mixed && ui.split!!.pendingCash > 0 ->
                "Наличные уже приняты. На терминале оплатите картой только остаток."
            integrated && mixed -> "Сначала карта. Остаток наличными также пройдёт через терминал."
            integrated -> "Отправить платёж на терминал"
            else -> "Оплатите картой на терминале"
        },Modifier.align(Alignment.CenterHorizontally))
        Text(money(part.payment.amount),Modifier.align(Alignment.CenterHorizontally),style=MaterialTheme.typography.headlineLarge)
        ui.message?.let {MposNotice(it,true)}
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            MposButton("Отмена",model::dismissPart,Modifier.weight(1f),!ui.pending,ActionStyle.Secondary)
            MposButton(if (integrated) "Оплатить" else "Оплата прошла",model::confirmPart,Modifier.weight(1f).testTag("splitConfirm"),busy=ui.pending)
        }
    }}
    if(!history && refund.review==null && refund.unresolved==null && refund.result==null) ui.selected?.let {selected->
        MposDialog("Чек №${selected.first.number}",{if(!refund.pending) {refundModel.dismiss();model.closeDetails()}},!refund.pending,wide=true) {
            Column(Modifier.heightIn(max=400.dp).verticalScroll(rememberScrollState()).testTag("receiptDetails")) {
                ReceiptBody(selected)
                refund.history.firstOrNull {it.receiptId==selected.first.id}?.let {RefundResultBody(it)}
            }
            if(refund.message!=null) MposNotice(refund.message!!,true)
            if(refund.history.none {it.receiptId==selected.first.id}) {
                if(ui.shift?.active==null) Text("Для возврата откройте смену")
                MposButton("Вернуть чек",{refundModel.prepare(selected.first.id,ui.shift!!.active!!.actorId)},Modifier.fillMaxWidth().testTag("refundPrepare"),
                    enabled=!ui.pending && !refund.blocked && ui.shift?.active!=null && ui.split?.paid.isNullOrEmpty(),style=ActionStyle.Danger,busy=refund.pending)
            }
        }
    }
    refund.review?.let {submission->MposDialog("Возврат товара",refundModel::dismiss,!refund.pending,maxWidth=560.dp) {
        val p=submission.preview.amounts
        val terminal = submission.preview.terminalReceipt
        var rrn by remember(submission.command) { mutableStateOf("") }
        Text(ui.selected?.let {"Чек №"+it.first.number+" · "+receiptDate(it.first.createdAt)} ?: "Чек",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(Modifier.fillMaxWidth(),shape=androidx.compose.foundation.shape.RoundedCornerShape(16.dp),color=MaterialTheme.colorScheme.background) {
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text("К возврату",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
                Text(money(p.total),Modifier.testTag("refundPreviewTotal"),style=MaterialTheme.typography.headlineLarge,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                ReceiptMoneyRow("Наличными",p.cash,amountTag="refundPreviewCash")
                if(p.card>0) ReceiptMoneyRow("На карту",p.card,amountTag="refundPreviewCard")
                if(p.deliveryCashCredit>0) ReceiptMoneyRow("Возврат оплаты курьеру в кассу",p.deliveryCashCredit,amountTag="refundPreviewDeliveryCredit")
            }
        }
        Column(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("Полный возврат. Товары вернутся на остатки.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(p.deliveryCashCredit>0) Text("Отменяется оплата курьеру: "+money(p.deliveryCashCredit)+". Верните эти наличные в кассу.",style=MaterialTheme.typography.bodySmall)
            if (terminal != null) {
                Text("Чек iKassa №$terminal. Подтвердите возврат и дождитесь ответа терминала.")
                if (p.card > 0) Text("Следуйте подсказкам терминала. Если он запросит карту, используйте карту покупателя, которой оплатили чек.")
                if (p.cash > 0) Text("Выдайте наличные покупателю после подтверждения возврата.")
                if (submission.preview.needsRrn) {
                    MposField(rrn, { rrn = it.filter { char -> char in '0'..'9' }.take(32) },
                        "RRN с банковского чека продажи", enabled = !refund.pending, numeric = true)
                }
            } else if(p.card>0) Text("Возврат на карту выполните через банковский терминал.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        refund.message?.let {Text(it,color=MaterialTheme.colorScheme.error)}
        Row(Modifier.fillMaxWidth().padding(top=8.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            MposPosControl("Отмена",refundModel::dismiss,Modifier.weight(1f),!refund.pending,PosControl.Secondary,48.dp,16.dp)
            MposPosControl("Вернуть "+money(p.total),{refundModel.confirm(rrn)},Modifier.weight(1f).testTag("refundConfirm"),
                !refund.pending && (!submission.preview.needsRrn || rrn.length >= 6),PosControl.Delete,48.dp,16.dp)
        }
    }}
    refund.unresolved?.takeUnless { hidePendingRefund }?.let { submission ->
        MposDialog("Возврат средств", { hidePendingRefund = true }, closable = !refund.pending && history, maxWidth = 460.dp) {
            Text(money(submission.preview.amounts.total), style = MaterialTheme.typography.headlineMedium)
            if (refund.pending) {
                CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                Text(if (submission.preview.terminalReceipt != null) "Следуйте подсказкам терминала. Ожидаем подтверждение возврата." else "Сохраняем возврат")
            } else {
                Text(refund.message ?: submission.preview.terminalReceipt?.let { "Проверьте возврат по чеку iKassa №$it" }
                    ?: "Проверьте результат возврата")
                MposButton("Проверить результат", refundModel::confirm, Modifier.fillMaxWidth())
            }
        }
    }
    refund.result?.let {result->MposDialog("Возврат выполнен",refundModel::dismiss,!refund.pending,maxWidth=560.dp) {
        Text("Товары возвращены на остатки.",style=MaterialTheme.typography.bodyMedium)
        Text(money(result.total),Modifier.testTag("refundSavedTotal"),style=MaterialTheme.typography.headlineLarge)
        ReceiptMoneyRow("Наличными",result.cash)
        if(result.card>0) ReceiptMoneyRow("На карту",result.card)
        if (result.terminalReceipt != null) {
            Text("Возврат подтверждён iKassa · чек №${result.terminalReceipt}")
            if (result.cash > 0) Text("Выдайте покупателю ${money(result.cash)} наличными.")
        } else if (result.card > 0) Text("Карточная часть возвращается через банковский терминал.",style=MaterialTheme.typography.bodySmall)
        if(result.deliveryCashCredit>0) ReceiptMoneyRow("Расход на доставку возвращён в кассу",result.deliveryCashCredit)
        refund.message?.let {Text(it,color=MaterialTheme.colorScheme.error)}
        MposPosControl("Готово",refundModel::dismiss,Modifier.fillMaxWidth().testTag("refundDone"),!refund.pending,PosControl.Cash,48.dp,16.dp)
    }}

}
@Composable private fun ReceiptBody(value: Pair<ReceiptEntity,ReceiptSnapshot>) {
    val (r,s)=value
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
        if(s.cart.details.label.isNotBlank()) Text(s.cart.details.label,style=MaterialTheme.typography.titleLarge)
        Text("${receiptDate(r.createdAt)} · ${receiptPaymentLabel(s)} · ${OrderRules.typeLabel(s.cart.details.type)}",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        val customer=listOf(s.cart.details.customerName,s.cart.details.phone,s.cart.details.address).filter {it.isNotBlank()}
        if(customer.isNotEmpty()) Text(customer.joinToString(" · "),style=MaterialTheme.typography.bodySmall)
        s.cart.lines.forEach {line->
            val net=s.quote.lines.first {it.id==line.id}
            ReceiptMoneyRow("${line.name} × ${line.quantity.replace('.',',')}${if(line.soldByWeight) " кг" else ""}",net.net,"receiptLine:${line.id}")
            if(net.discount>0) ReceiptMoneyRow("↳ Скидка",-net.discount,accent=true)
            if(line.options.isNotEmpty()) Text("↳ "+line.options.joinToString(" · ") {it.name},style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(line.comment.isNotBlank()) Text("Комментарий: ${line.comment}",style=MaterialTheme.typography.bodySmall)
        }
        s.quote.delivery?.takeUnless { it == DeliveryCharge.Waived }?.let {
            ReceiptMoneyRow("${it.lineName} × 1", it.fee)
        }
        if(s.quote.discount>0) ReceiptMoneyRow("Скидки на товары",-s.quote.discount,accent=true)
        HorizontalDivider(Modifier.padding(top = 8.dp))
        Text("Платежи", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        val splitPayment = s.payment.parts.size > 1
        s.payment.parts.forEachIndexed { index, payment ->
            val method = if (payment.method == "cash") "Наличные" else "Карта"
            val label = if (splitPayment) "Платёж ${index + 1} · $method" else method
            ReceiptMoneyRow(label, payment.amount)
            payment.given?.let { ReceiptMoneyRow("Получено наличных", it, fontSize = 15.sp) }
            payment.change?.let { ReceiptMoneyRow("Сдача", it, accent = true, fontSize = 15.sp) }
        }
        HorizontalDivider(Modifier.padding(top = 8.dp))
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Итого", style = MaterialTheme.typography.titleLarge)
            Text(money(r.total), Modifier.testTag("receiptTotal"), style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable private fun RefundResultBody(refund: RefundEntity) {
    Text("Полный возврат · ${date(refund.createdAt)}",style=MaterialTheme.typography.titleMedium)
    Text("Возвращено: ${money(refund.total)}",Modifier.testTag("refundSavedTotal"))
    Text("Наличные покупателю: ${money(refund.cash)}")
    if (refund.card > 0) Text("На карту: ${money(refund.card)}")
    refund.terminalReceipt?.let { Text("Чек возврата iKassa №$it") }
    if(refund.deliveryCashCredit>0) Text("Отменён расход курьеру: ${money(refund.deliveryCashCredit)}. Наличные должны быть возвращены в кассу.")
    Text("Товары восстановлены по историческому расходу. Повторный возврат этого чека недоступен.")
}

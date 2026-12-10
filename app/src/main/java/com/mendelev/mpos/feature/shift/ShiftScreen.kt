package com.mendelev.mpos.feature.shift

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.domain.shift.ShiftRules

@Composable fun ShiftScreen(model: ShiftViewModel,onCatalog: ()->Unit,onWorkspace: ()->Unit,onSettings: ()->Unit) {
    val ui by model.state.collectAsStateWithLifecycle();val s=ui.snapshot
    val notice by model.notices.collectAsStateWithLifecycle()
    val terminalClosePreview by model.terminalClosePreview.collectAsStateWithLifecycle()
    val terminalCashVersion by model.terminalCashVersion.collectAsStateWithLifecycle()
    val printerContext=androidx.compose.ui.platform.LocalContext.current
    val printer=remember {com.mendelev.mpos.print.PrintRuntime.get(printerContext)}
    val printStatus by printer.status.collectAsStateWithLifecycle()
    var printReport by rememberSaveable {mutableStateOf<String?>(null)}
    var showTerminal by rememberSaveable {mutableStateOf(false)}
    LaunchedEffect(ui.committedCashId) {ui.committedCashId?.let {printer.drawer("cash:$it",automatic=true)}}
    val admin by Administration.session.state.collectAsStateWithLifecycle()
    val lastOpenDiagnostic by model.openDiagnostic.collectAsStateWithLifecycle()
    val openDiagnostic = lastOpenDiagnostic?.takeIf { admin.active && Administration.session.current(it.generation) }
    var showOpenJson by remember(admin.generation) { mutableStateOf(false) }
    LaunchedEffect(model) {model.loadCashiers()}
    var dialog by rememberSaveable {mutableStateOf<String?>(null)}
    var report by rememberSaveable {mutableStateOf<String?>(null)}
    var planned by rememberSaveable {mutableStateOf<String?>(null)}
    var revision by rememberSaveable {mutableStateOf(0L)};var previous by rememberSaveable {mutableStateOf<String?>(null)}
    var actor by rememberSaveable {mutableStateOf("")};var token by rememberSaveable {mutableStateOf("")}
    var expected by rememberSaveable {mutableStateOf(0L)}
    LaunchedEffect(dialog) {
        if (dialog == "close" && ui.terminalPending == null) model.loadTerminalClose()
    }
    fun open() {if(s!=null) {revision=s.revision;previous=s.last?.id;actor="";expected=s.carry;dialog="open";model.dismiss()}}
    fun close() {if(s?.active!=null) {revision=s.revision;previous=s.active!!.id;actor=s.active!!.actorId;token=ShiftRules.token(s);expected=s.currentCash;dialog="close";model.dismiss()}}
    fun shiftCommitted(id: String,closed: Boolean) {
        dialog=null
        printer.shiftCommitted(id,closed)
        com.mendelev.mpos.telegram.TelegramRuntime.get(printerContext).shiftCommitted(id,closed)
    }
    val navigationEnabled=!ui.pending && !showTerminal && dialog==null && report==null && planned==null && ui.cashForm==null && ui.cashUnresolved==null && ui.terminalPending==null
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        MposAppBar("M-POS · Смена",navigationEnabled=navigationEnabled && !(showOpenJson && openDiagnostic != null)) {
            if (openDiagnostic != null && dialog == null)
                MposNavigationAction("JSON открытия смены") { showOpenJson = true }
            MposNavigationAction("Товары",onCatalog);MposNavigationAction("Рабочая зона",onWorkspace);MposNavigationAction("Настройки",onSettings)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start=26.dp,end=26.dp,top=22.dp,bottom=40.dp)) {
            if(ui.loading) CircularProgressIndicator()
            else if(ui.fatal || s==null) {
                MposNotice(ui.message ?: "Смена недоступна",true)
                if(ui.cashUnresolved==null && ui.cashForm==null) MposButton("Повторить чтение",model::refresh,enabled=!ui.pending)
            } else {
                if(ui.message!=null && dialog==null && ui.cashForm==null) MposNotice(ui.message!!,true)
                if(ui.dashboardMessage!=null) {MposNotice(ui.dashboardMessage!!,true);MposButton("Повторить чтение",model::refresh,enabled=navigationEnabled)}
                val data=ui.dashboard
                if(data!=null) ShiftOverview(data,!ui.pending && ui.cashForm==null && ui.cashUnresolved==null && ui.terminalPending==null,
                    !ui.staffLoading && ui.staffMessage==null && ui.cashiers.isNotEmpty(),admin.active,::open,::close,
                    {model.cashOpen("deposit")},{model.cashOpen("withdrawal")},{printer.clearStatus();printer.drawer();planned="Кассовый ящик"},{report=it},
                    onTerminal={model.dismiss();showTerminal=true},historyLoading=ui.historyLoading,historyMessage=ui.historyMessage,onMore=model::loadMoreHistory)
                else if(ui.dashboardMessage==null) Text("Загрузка итогов смены…")
                if(s.active==null) {
                    ui.staffMessage?.let {MposNotice(it,true);MposButton("Повторить чтение сотрудников",model::loadCashiers)}
                    if(!ui.staffLoading && ui.staffMessage==null && ui.cashiers.isEmpty()) {
                        Text("В панели администратора откройте «Управление» и разрешите сотруднику открывать смену.",Modifier.padding(top=16.dp),fontSize=13.sp)
                        MposButton("Настройки сотрудников",onSettings,Modifier.testTag("shiftSetupEmployees"),style=ActionStyle.Secondary)
                    }
                }
            }
        }
    }
    if(showTerminal && ui.terminalPending==null) {
        val configuration = com.mendelev.mpos.smartx.SmartXSettings(printerContext).read()
        ShiftTerminalDialog(configuration?.target,
            movementsEnabled=configuration?.integrations?.contains(com.mendelev.mpos.smartx.SmartXIntegration.MOVEMENTS)==true,
            movementPending=ui.pending, movementError=ui.message, cashVersion=terminalCashVersion,
            onMovement=model::moveTerminalCash, onDismissError=model::dismiss) { showTerminal=false;model.dismiss() }
    }
    MposTopNotice(notice)
    }
    val cashForm=ui.cashForm
    if(cashForm!=null && ui.terminalPending==null) {
        val editable=!ui.pending && ui.cashUnresolved==null
        MposWebModal(if(cashForm.type=="deposit") "Внести наличные" else "Изъять наличные",model::cashClose,editable) {
            MposWebField(cashForm.amount,{model.cashEdit(amount=it)},"Сумма","shiftCashAmount",editable,true,"0,00")
            MposWebField(cashForm.note,{model.cashEdit(note=it)},"Комментарий","shiftCashNote",editable,placeholder="Необязательно")
            ui.message?.let {MposNotice(it,true)}
            if(ui.cashUnresolved!=null) MposPosControl("Проверить результат",model::cashRetry,Modifier.fillMaxWidth().testTag("shiftCashRetry"),enabled=!ui.pending,kind=PosControl.Cash)
            else MposWebActions(model::cashClose,if(cashForm.type=="deposit") "Внести" else "Изъять",model::cashSave,!ui.pending,saveEnabled=!ui.fatal,tag="shiftCashSave")
        }
    }
    val terminalClose = dialog=="close" && model.terminalCloseEnabled()
    val balance = terminalClosePreview?.cashByCurrency
    val withdrawal = terminalClose && balance?.values?.any { (it ?: 0) > 0 } == true
    val dismissShift = { dialog = null; model.dismiss() }
    if (dialog == "open" && ui.terminalPending == null) {
        MposDialog("Открыть смену", dismissShift, closable = !ui.pending, maxWidth = 560.dp, header = {
            Text("Открыть смену", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            MposCloseButton(dismissShift, enabled = !ui.pending)
        }) {
            ShiftBalance("Наличные в M‑POS", listOf(ShiftRules.money(expected)),
                "Сумма перенесена с прошлой смены", Modifier.testTag("shiftCarry"))
            MposWebSelect("Сотрудник", actor, ui.cashiers.map { it.id to it.name },
                { actor = it }, !ui.pending, "shiftEmployeeSelection")
            ui.message?.let { MposNotice(it, true) }
            if (openDiagnostic != null)
                MposButton("Посмотреть JSON", { showOpenJson = true }, Modifier.fillMaxWidth(),
                    enabled = !ui.pending, style = ActionStyle.Outline)
            ShiftConfirmationActions(dismissShift, "Открыть смену", ui.pending, ui.cashiers.any { it.id == actor }) {
                model.open(revision, previous, actor) {
                    model.state.value.snapshot?.last?.id?.let { shiftCommitted(it, false) }
                }
            }
        }
    }
    val closingId = previous
    if (dialog == "close" && ui.terminalPending == null && closingId != null) {
        MposDialog("Закрыть смену", dismissShift, closable = !ui.pending, maxWidth = 560.dp, header = {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Закрыть смену", style = MaterialTheme.typography.titleLarge)
                ui.dashboard?.active?.number?.let {
                    Text("Смена № $it", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            MposCloseButton(dismissShift, enabled = !ui.pending)
        }) {
            ShiftBalance("Наличные в M‑POS", listOf(ShiftRules.money(expected)),
                "Остаток будет перенесён в новую смену")
            if (terminalClose) {
                val amounts = balance.orEmpty().mapNotNull { (currency, amount) ->
                    amount?.let { "${java.math.BigDecimal.valueOf(it,2).toPlainString().replace('.', ',')} $currency" }
                }
                ShiftBalance("Наличные в терминале", amounts,
                    "Перед закрытием вся сумма будет изъята".takeIf { withdrawal }) {
                    if (balance == null) {
                        if (ui.pending) Text("Запрашиваем остаток…", style = MaterialTheme.typography.bodyMedium)
                        else MposButton("Проверить остаток", model::loadTerminalClose, style = ActionStyle.Outline)
                    }
                }
            }
            ui.message?.let { MposNotice(it,true) }
            ShiftConfirmationActions(dismissShift, if (withdrawal) "Изъять всё и закрыть смену" else "Закрыть смену",
                ui.pending, !terminalClose || balance != null) {
                model.close(closingId, revision, token, actor) { shiftCommitted(closingId, true) }
            }
        }
    }
    ui.terminalPending?.let { operation ->
        var showPin by remember { mutableStateOf(false) }
        var pin by remember { mutableStateOf("") }
        MposWebModal(operation,{},false) {
            Text("Проверьте выполнение операции на терминале iKassa.")
            ui.message?.let { MposNotice(it,true) }
            if (openDiagnostic != null)
                MposButton("Посмотреть JSON", { showOpenJson = true }, Modifier.fillMaxWidth(),
                    enabled = !ui.pending, style = ActionStyle.Outline)
            MposButton("Проверить результат",{model.resumeTerminal(shiftDone=::shiftCommitted)},Modifier.fillMaxWidth(),busy=ui.pending)
            if(showPin) {
                MposField(pin,{pin=it.take(32)},"PIN СКО",enabled=!ui.pending,password=true)
                MposButton("Авторизовать и проверить",{
                    val entered=pin
                    pin=""
                    showPin=false
                    model.resumeTerminal(entered,::shiftCommitted)
                },Modifier.fillMaxWidth(),enabled=!ui.pending && pin.isNotBlank(),style=ActionStyle.Outline)
            } else MposButton("Авторизовать iKassa",{showPin=true},Modifier.fillMaxWidth(),enabled=!ui.pending,style=ActionStyle.Outline)
        }
    }
    if (showOpenJson && openDiagnostic != null) {
        MposDialog("JSON открытия смены", { showOpenJson = false }, maxWidth = 760.dp) {
            TerminalJsonBody(openDiagnostic.exchanges.flatMapIndexed { index, exchange ->
                val label = "${index + 1}. ${exchange.operation}"
                val status = exchange.http?.let { " · HTTP $it" }.orEmpty()
                listOf("$label · Запрос" to exchange.request, "Ответ$status" to
                    (exchange.response ?: if (exchange.http == null) "HTTP-ответ не получен" else "Ответ без JSON"))
            })
        }
    }
    val reportRow=ui.dashboard?.summaries?.find {it.shift.id==report && !it.shift.isOpen}
    if(reportRow!=null) ShiftReportWindow(reportRow,{report=null},{printReport=reportRow.shift.id})
    ui.dashboard?.summaries?.find {it.shift.id==printReport}?.let {com.mendelev.mpos.print.PrintWindow(com.mendelev.mpos.print.PrintDocuments.shift(it)) {printReport=null}}
    if(planned!=null) MposWebModal(planned!!,{planned=null}) {
        Text(printStatus ?: "Отправка команды ящика…")
        Spacer(Modifier.height(18.dp));MposPosControl("Понятно",{planned=null},Modifier.fillMaxWidth(),kind=PosControl.Cash)
    }
}


@Composable
private fun ShiftBalance(
    title: String, amounts: List<String>, note: String?, modifier: Modifier = Modifier,
    content: @Composable () -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(15.dp), color = colors.background,
        border = BorderStroke(1.dp, colors.outline)) {
        Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Column(horizontalAlignment = Alignment.End) {
                    amounts.forEach { Text(it, style = MaterialTheme.typography.titleMedium) }
                }
            }
            note?.let { MposWebWarningNote(it, Modifier.fillMaxWidth()) }
            content()
        }
    }
}


@Composable
private fun ShiftConfirmationActions(
    onCancel: () -> Unit, label: String, pending: Boolean, canConfirm: Boolean, onConfirm: () -> Unit
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MposButton("Отмена", onCancel, Modifier.weight(.7f), enabled = !pending, style = ActionStyle.Outline)
        MposButton(label, onConfirm, Modifier.weight(1.7f).testTag("shiftConfirm"),
            enabled = canConfirm, busy = pending)
    }
}

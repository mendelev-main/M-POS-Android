package com.mendelev.mpos.feature.shift

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.smartx.SmartXHttp
import com.mendelev.mpos.smartx.SmartXTarget
import com.mendelev.mpos.smartx.SmartXTerminalStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

@Composable internal fun ShiftTerminalDialog(
    target: SmartXTarget?, movementsEnabled: Boolean, movementPending: Boolean, movementError: String?,
    cashVersion: Int, onMovement: (Boolean, String) -> Unit, onDismissError: () -> Unit, onClose: () -> Unit
) {
    var status by remember(target) { mutableStateOf<SmartXTerminalStatus?>(null) }
    var error by remember(target) { mutableStateOf<String?>(null) }
    var refreshing by remember(target) { mutableStateOf(target != null) }
    var refresh by remember(target) { mutableIntStateOf(0) }
    var deposit by remember(target, cashVersion) { mutableStateOf<Boolean?>(null) }
    var cashAmount by remember(target, cashVersion) { mutableStateOf("") }
    LaunchedEffect(target, refresh, cashVersion) {
        if (target == null) return@LaunchedEffect
        refreshing = true
        status = null
        error = null
        try { status = withContext(Dispatchers.IO) { SmartXHttp.terminalStatus(target) } }
        catch (e: CancellationException) { throw e }
        catch (e: CatalogFailure) { error = e.message }
        catch (_: Exception) { error = "Не удалось получить данные F20. Проверьте подключение терминала" }
        finally { refreshing = false }
    }

    val movement = deposit
    val title = when(movement) {
        true -> "Внести в терминал"
        false -> "Изъять из терминала"
        null -> "Терминал"
    }
    fun cancelMovement() { deposit=null;cashAmount="";onDismissError() }
    MposDialog(title, { if(movement == null) onClose() else cancelMovement() }, closable=!movementPending, maxWidth=680.dp) {
        if (movement != null) {
            MposField(cashAmount,{cashAmount=it},"Сумма в BYN",enabled=!movementPending,numeric=true)
            movementError?.let { MposNotice(it, true) }
            MposWebActions(::cancelMovement, if(movement) "Внести" else "Изъять",
                {onMovement(movement,cashAmount)},enabled=!movementPending,saveEnabled=cashAmount.isNotBlank())
            return@MposDialog
        }
        if (target == null) Text("Подключите iKassa в сетевых настройках.")
        if (refreshing) Text("Получаем данные F20…")
        error?.let { MposNotice(it, true) }
        if (movementsEnabled && status?.info?.open == true) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                ShiftAction("Внести в терминал",{onDismissError();deposit=true},!movementPending,Modifier.weight(1f),deposit=true)
                ShiftAction("Изъять из терминала",{onDismissError();deposit=false},!movementPending,Modifier.weight(1f))
            }
        }
        status?.let { data ->
            Column(Modifier.fillMaxWidth().heightIn(max=440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement=Arrangement.spacedBy(12.dp)) {
                TerminalSection("Наличные в F20", data.info.cashByCurrency.map { (currency, amount) ->
                    currency to (amount?.let { BigDecimal.valueOf(it, 2).toPlainString().replace('.', ',') } ?: "Нет данных")
                })
                data.report?.let { report ->
                    TerminalSection("Продажи за смену", report.fields(
                        "Итого" to "sumSalePerShift", "Наличными" to "sumSaleCashPerShift",
                        "Картой" to "sumSaleCardPerShift", "Другими способами" to "sumSaleOtherPerShift",
                        "Количество продаж" to "amountOfSale", "Количество документов" to "amountDocument",
                        "Первый чек" to "numberFirstCheck", "Последний чек" to "numberLastCheck"))
                    TerminalSection("Движение наличных и возвраты", report.fields(
                        "Внесения" to "sumDepositPerShift", "Количество внесений" to "amountDepositPerShift",
                        "Изъятия" to "sumWithdrawPerShift", "Количество изъятий" to "amountWithdrawPerShift",
                        "Возвраты" to "sumMoneyBackPerShift", "Наличными" to "sumMoneyBackCashPerShift",
                        "Картой" to "sumMoneyBackCardPerShift", "Другими способами" to "sumMoneyBackOtherPerShift",
                        "Количество возвратов" to "amountMoneyBackPerShift",
                        "Аннулирования" to "sumRollbackPerShift", "Количество аннулирований" to "amountRollbackPerShift",
                        "Аннулировано наличными" to "sumRollBackCashPerShift",
                        "Аннулировано по карте" to "sumRollbackCardPerShift",
                        "Аннулировано другими способами" to "sumRollbackOtherPerShift",
                        "Выдача держателям карт" to "cardHolderWithdrawSum", "Количество выдач" to "cardHolderWithdrawCount"))
                    TerminalSection("Накопительный оборот", report.fields(
                        "BYN" to "bynIncome", "USD" to "usdIncome", "EUR" to "eurIncome", "RUB" to "rubIncome"))
                    TerminalSection("Маркировка и продажи третьих лиц", report.fields(
                        "Продажи с СИ" to "saleSiSum", "Единиц с СИ" to "saleSiCount",
                        "Продажи с УКЗ" to "saleUkzSum", "Единиц с УКЗ" to "saleUkzCount",
                        "Возвраты с СИ" to "moneyBackSiSum", "Возвраты с УКЗ" to "moneyBackUkzSum",
                        "Аннулирования с СИ" to "rollbackSiSum", "Аннулирования с УКЗ" to "rollbackUkzSum",
                        "Продажи третьих лиц" to "saleThirdPartySum", "Количество продаж третьих лиц" to "saleThirdPartyCount",
                        "Аннулирования третьих лиц" to "rollbackThirdPartySum", "Количество аннулирований третьих лиц" to "rollbackThirdPartyCount"))
                    TerminalSection("Заказы iKassa", report.fields(
                        "Создано на сумму" to "ordersTotalSum", "Количество заказов" to "ordersTotalCount",
                        "Отменено на сумму" to "ordersCancelledSum", "Количество отменённых" to "ordersCancelledCount",
                        "Закрыто на сумму" to "ordersClosedSum", "Количество закрытых" to "ordersClosedCount",
                        "Скорректировано на сумму" to "ordersCorrectedSum", "Количество скорректированных" to "ordersCorrectedCount",
                        "Перемещено на сумму" to "ordersMovedSum", "Количество перемещённых" to "ordersMovedCount"))
                }
                data.reportError?.let { MposNotice("X-отчёт недоступен. $it", true) }
                TerminalSection("Смена и терминал", buildList {
                    add("Смена" to if (data.info.open) "Открыта" else "Закрыта или просрочена")
                    data.info.openShiftNumber?.let { add("Номер смены" to it.toString()) }
                    data.info.openedAt?.let { add("Открытие" to terminalDate(it)) }
                    data.info.closedAt?.let { add("Последнее закрытие" to terminalDate(it)) }
                    add("Адрес" to "${data.info.target.ip}:${data.info.target.port}")
                    add("Регистрационный номер СКО" to data.info.target.register)
                    add("Серийный номер СКО" to data.info.target.serial)
                    val methods = data.details.optJSONArray("list_payment_method")
                    if (methods != null && methods.length() > 0) add("Способы оплаты" to
                        (0 until methods.length()).joinToString(", ") { methods.getString(it) })
                    addAll(data.details.fields("Последний документ" to "last_number_document",
                        "Неотправленные документы" to "count_un_send_documents",
                        "Версия iKassa" to "version_code_apk", "Версия ядра" to "coreVersion"))
                    data.details.optJSONObject("printerInfo")?.let { printers ->
                        val names = printers.keys().asSequence().mapNotNull { printers.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank) }.toList()
                        if (names.isNotEmpty()) add("Принтеры F20" to names.joinToString(", "))
                    }
                })
            }
        }
        if (target != null) MposButton("Обновить",{refresh++},Modifier.fillMaxWidth(),busy=refreshing,style=ActionStyle.Outline)
    }
}

@Composable private fun TerminalSection(title: String, rows: List<Pair<String, String>>) {
    if (rows.isEmpty()) return
    ShiftCard {
        Text(title, style=MaterialTheme.typography.titleSmall, modifier=Modifier.padding(bottom=8.dp))
        rows.forEach { (label, value) ->
            Row(Modifier.fillMaxWidth().padding(vertical=4.dp), horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Text(label, Modifier.weight(1f), style=MaterialTheme.typography.bodyMedium, color=MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style=MaterialTheme.typography.bodyMedium, modifier=Modifier.weight(1f),
                    textAlign=androidx.compose.ui.text.style.TextAlign.End)
            }
        }
    }
}

private fun JSONObject.fields(vararg fields: Pair<String, String>): List<Pair<String, String>> =
    fields.mapNotNull { (label, key) -> if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }?.let { label to it } }

private fun terminalDate(value: String): String = runCatching {
    OffsetDateTime.parse(value).format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss"))
}.getOrDefault(value)

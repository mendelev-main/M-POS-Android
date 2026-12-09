package com.mendelev.mpos.telegram

import com.mendelev.mpos.data.local.SmartXZReport
import com.mendelev.mpos.telegram.MPosShiftReceipt.Kind
import com.mendelev.mpos.telegram.MPosShiftReceipt.Row
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Receipt layout for data reported by iKassa. Absent terminal fields are omitted. */
internal object SmartXZReceipt {
    private val dateFormat=DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss", Locale.ROOT)

    fun message(report: SmartXZReport): TelegramMessage {
        val terminal=JSONObject(report.payload)
        val number=number(report,terminal)
        val caption=if(number==null) "Z‑отчёт iKassa · Feitian F20"
            else "Z‑отчёт iKassa · смена № ${TelegramMessages.escape(number)}"
        return TelegramMessage(caption,TelegramAttachment("ikassa-z-report.png","image/png",
            MPosShiftReceiptImage.renderFiscal(rows(report))))
    }

    private fun JSONObject.text(key: String) = if(isNull(key)) null else optString(key).trim().takeIf {it.isNotBlank()}
    private fun number(report: SmartXZReport, terminal: JSONObject) =
        terminal.text("numberCheck") ?: report.shiftNumber?.toString()

    fun rows(report: SmartXZReport): List<Row> {
        val j=JSONObject(report.payload)
        fun date(key: String)=j.text(key)?.let {raw->runCatching {OffsetDateTime.parse(raw).format(dateFormat)}.getOrDefault(raw)}
        fun money(key: String)=j.text(key)?.toBigDecimalOrNull()
            ?.let {it.setScale(maxOf(2,it.scale())).toPlainString()}
        return buildList {
            fun separator() {add(Row("",kind=Kind.SEPARATOR))}
            fun center(text: String,bold: Boolean=false) {add(Row(text,kind=Kind.CENTER,bold=bold,size=if(bold) 23f else 20f))}
            fun pair(label: String,value: String?,bold: Boolean=false) {
                if(value!=null) add(Row(label,value,bold=bold,size=19f))
            }
            fun movement(label: String,countKey: String,sumKey: String) {
                val count=j.text(countKey)
                pair(if(count==null) label else "$label (*$count)",money(sumKey) ?: count?.let {"—"})
            }
            fun amounts(vararg values: Pair<String,String>) {values.forEach {(label,key)->pair(label,money(key))}}

            report.company.forEach {center(it)}
            val register=j.text("registerNumberSKO")
            if(report.taxNumber.isNotBlank()) pair("УНП ${report.taxNumber}",register?.let {"РН СККО $it"})
            else if(register!=null) center("РН СККО $register")
            center("СУТОЧНЫЙ (СМЕННЫЙ) ОТЧЁТ",true)
            center("Z-ОТЧЁТ · iKassa / Feitian F20",true)
            number(report,j)?.let {center("№ смены $it")}
            separator()
            pair("Смена открыта",date("dateOpenShift"))
            pair("Документ сформирован",date("dateCloseShift") ?: date("dateTime"))
            pair("Количество валют",j.text("amountCurrency"))
            separator()
            center("ВАЛЮТА BYN")
            movement("Внесения","amountDepositPerShift","sumDepositPerShift")
            movement("Изъятия","amountWithdrawPerShift","sumWithdrawPerShift")
            movement("Выдача","cardHolderWithdrawCount","cardHolderWithdrawSum")
            movement("Возвраты","amountMoneyBackPerShift","sumMoneyBackPerShift")
            movement("Аннулирования","amountRollbackPerShift","sumRollbackPerShift")
            movement("Продажи","amountOfSale","sumSalePerShift")
            amounts("  Наличными" to "sumSaleCashPerShift","  Банковской картой" to "sumSaleCardPerShift",
                "  Другими способами" to "sumSaleOtherPerShift")
            movement("[СИ] Продажи","saleSiCount","saleSiSum")
            movement("[УКЗ] Продажи","saleUkzCount","saleUkzSum")
            pair("[СИ] Возвраты (ед.)",j.text("moneyBackSiCount"))
            pair("[УКЗ] Возвраты (ед.)",j.text("moneyBackUkzCount"))
            pair("[СИ] Аннулирования (ед.)",j.text("rollbackSiCount"))
            pair("[УКЗ] Аннулирования (ед.)",j.text("rollbackUkzCount"))
            pair("Итог сменных продаж",money("sumSalePerShift"),true)
            separator()
            pair("Количество платёжных документов",j.text("amountDocument"))
            pair("Первый платёжный документ",j.text("numberFirstCheck"))
            pair("Последний платёжный документ",j.text("numberLastCheck"))
            j.text("uid")?.let {separator();center("УИ $it")}
        }
    }
}

internal class ClosedShiftGroupDelivery(
    private val journal: TelegramDeliveryJournal,
    private val delivery: TelegramDelivery
) {
    private val mutex = Mutex()

    suspend fun send(
        id: String, destination: String, settings: TelegramSettings, guard: () -> Unit,
        tablet: suspend () -> TelegramMessage, terminal: (suspend () -> TelegramMessage)? = null
    ): List<TelegramDeliveryResult> = mutex.withLock {
        guard()
        val tabletKey = "shift:closed:$id:$destination"
        val terminalKey = "smartx-z:v1:$id:$destination"
        val albumKey = "shift:closed:album:v1:$id:$destination"
        val albumState = journal.state(albumKey)
        if (terminal == null && albumState != null) return@withLock emptyList()

        // Keep the original keys for shifts already attempted as separate messages.
        if (terminal != null && (albumState != null ||
                (journal.state(tabletKey) == null && journal.state(terminalKey) == null))) {
            return@withLock listOf(delivery.send(albumKey, settings, beforeSend = guard) {
                val summary = tablet()
                TelegramMessage(summary.text, album = listOf(
                    requireNotNull(summary.attachment), requireNotNull(terminal().attachment)
                ))
            })
        }
        buildList {
            add(delivery.send(tabletKey, settings, beforeSend = guard, message = tablet))
            if (terminal != null) add(delivery.send(terminalKey, settings, beforeSend = guard, message = terminal))
        }
    }
}

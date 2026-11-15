package com.mendelev.mpos.telegram

import com.mendelev.mpos.domain.warehouse.InventoryClosingRules
import com.mendelev.mpos.domain.warehouse.InventoryRecord
import com.mendelev.mpos.domain.warehouse.effectiveActual
import com.mendelev.mpos.domain.warehouse.effectiveDelta
import com.mendelev.mpos.domain.catalog.unitLabel
import com.mendelev.mpos.domain.shift.ShiftRules
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Immutable completed count, never the current catalogue or current stock. */
object InventoryTelegramReport {
    fun pages(record: InventoryRecord): List<String> {
        require(!record.cancelled) {"Отменённый пересчёт не является завершённым"}
        InventoryClosingRules.validate(record)
        val totals=InventoryClosingRules.summary(record.draft)
        val header="✅ <b>Инвентаризация завершена</b>\n"+
            "Дата: ${LocalDate.parse(record.date).format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))}\n"+
            "Проверено товаров: ${totals.fixed}\nНедостачи: ${totals.shortages} · Излишки: ${totals.surpluses}\n"+
            "Оценка недостач: ${totals.lossMinor?.let {ShiftRules.money(it)} ?: "вне диапазона"}\n\n"
        val pages=mutableListOf<String>()
        var page=header
        for(count in record.draft.counts) {
            val fixed=requireNotNull(count.fixed)
            val delta=count.effectiveDelta
            val line="<b>${TelegramMessages.escape(fixed.product.name.take(180))}</b>\n"+
                "Учёт: ${fixed.product.stock} · Факт: ${count.effectiveActual} ${unitLabel(fixed.product.unit)}\n"+
                "Разница: ${if(delta.toBigDecimal().signum()>0) "+" else ""}$delta\n\n"
            if(page.length+line.length>3500) {pages+=page;page=header}
            page+=line
        }
        pages+=page
        return pages
    }
}

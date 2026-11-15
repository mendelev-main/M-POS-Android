package com.mendelev.mpos

import com.mendelev.mpos.domain.warehouse.*
import com.mendelev.mpos.telegram.InventoryTelegramReport
import org.junit.Assert.*
import org.junit.Test

class InventoryTelegramReportTest {
    private fun record(size: Int=1): InventoryRecord {
        val counts=(1..size).map {i->
            val p=InventoryProduct("p$i","Сыр <$i>","Сырьё","kg",1,1,"3","2.35")
            InventoryCount(p,"1.5","runtime",InventoryFix(p,"1.5","-1.5",1,"owner","fix$i","move$i",2))
        }
        val draft=InventoryDraft("draft","scheduled",1,"2026-11-01",counts.map {it.product},counts)
        return InventoryRecord(draft,false,2,"2026-11-15","owner","close",InventoryClosingRules.summary(draft).lossMinor)
    }
    @Test fun completedReportUsesHistoricalQuantitiesEscapesNamesAndValuesShortage() {
        val text=InventoryTelegramReport.pages(record()).single()
        assertTrue(text.contains("Сыр &lt;1&gt;"))
        assertTrue(text.contains("Учёт: 3 · Факт: 1.5 кг"))
        assertTrue(text.contains("3,53 BYN"))
        assertTrue(text.contains("15.11.2026"))
    }
    @Test fun largeInventoryIsChunkedWithoutLosingProducts() {
        val pages=InventoryTelegramReport.pages(record(120))
        assertTrue(pages.size>1)
        assertTrue(pages.all {it.length<=3500})
        for(i in 1..120) assertEquals(1,pages.sumOf {Regex("Сыр &lt;$i&gt;").findAll(it).count()})
    }
    @Test fun cancelledOrIncompleteInventoryCannotProduceCompletedReport() {
        val r=record()
        assertTrue(runCatching {InventoryTelegramReport.pages(r.copy(cancelled=true))}.isFailure)
        assertTrue(runCatching {InventoryTelegramReport.pages(r.copy(draft=r.draft.copy(counts=emptyList())))}.isFailure)
    }
}

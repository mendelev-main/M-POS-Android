package com.mendelev.mpos.domain.warehouse

import com.mendelev.mpos.data.local.InventoryCodec
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class InventoryYearlyScheduleTest {
    private fun date(value:String)=LocalDate.parse(value)
    @Test fun yearlyReminderIsDueFromJanuaryFirstUntilCompletionAndReturnsNextJanuary() {
        val config=InventoryConfig(true,"yearly",setOf("p"),"2025-12-31")
        assertEquals(date("2026-01-01"),InventorySchedule.describe(config,date("2026-11-18")).next)
        assertTrue(InventoryRules.due(config,date("2026-12-31")))
        val completed=config.copy(lastCompleted="2026-11-18")
        assertFalse(InventoryRules.due(completed,date("2026-12-31")))
        assertEquals(date("2027-01-01"),InventorySchedule.describe(completed,date("2026-11-18")).next)
        assertTrue(InventoryRules.due(completed,date("2027-01-01")))
    }
    @Test fun monthlyAndQuarterlyUseFirstDayOfTheirPeriodIncludingYearBoundary() {
        val config=InventoryConfig(true,"quarterly",setOf("p"),"2026-03-31")
        assertTrue(InventoryRules.due(config,date("2026-04-01")))
        assertEquals(date("2026-04-01"),InventorySchedule.describe(config,date("2026-06-30")).next)
        assertEquals(date("2026-07-01"),InventorySchedule.describe(config.copy(lastCompleted="2026-06-30"),date("2026-06-30")).next)
        assertEquals(date("2027-01-01"),InventorySchedule.describe(config.copy(lastCompleted="2026-12-31"),date("2026-12-31")).next)
        assertEquals(date("2026-12-01"),InventorySchedule.describe(config.copy(frequency="monthly",lastCompleted="2026-11-18"),date("2026-11-18")).next)
    }
    @Test fun codecRoundTripsYearlyAndStillReadsLegacyWeeklyWithoutChangingFacts() {
        for(frequency in listOf("weekly","monthly","quarterly","yearly")) {
            val document=InventoryDocument(InventoryConfig(true,frequency,setOf("p"),"2026-11-18"))
            assertEquals(document,InventoryCodec.decode(InventoryCodec.encode(document)))
        }
    }
}

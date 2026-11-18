package com.mendelev.mpos.domain.warehouse

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class InventoryEntryRulesTest {
    private val today=LocalDate.parse("2026-11-18")
    private val config=InventoryConfig(true,"monthly",setOf("p"))

    @Test fun operatorCanOnlyReachStockInputForAnyRequestedInventoryPage() {
        InventoryPage.entries.forEach { requested -> assertEquals(InventoryPage.COUNT,InventoryEntryRules.allowed(requested,false)) }
    }
    @Test fun administratorKeepsConfigurationAndHistoryButBannerStillRequestsCount() {
        InventoryPage.entries.forEach { requested -> assertEquals(requested,InventoryEntryRules.allowed(requested,true)) }
        assertEquals(InventoryPage.COUNT,InventoryEntryRules.allowed(InventoryPage.COUNT,true))
    }
    @Test fun logoutImmediatelyRemovesAccessToAlreadyOpenedAdministrativePages() {
        for(page in listOf(InventoryPage.CONFIGURATION,InventoryPage.HISTORY)) {
            val opened=InventoryEntryRules.allowed(page,true)
            assertEquals(InventoryPage.COUNT,InventoryEntryRules.allowed(opened,false))
        }
    }
    @Test fun reminderStartsOnlyConfiguredDueCountAndNeverReplacesActiveDraft() {
        assertTrue(InventoryEntryRules.startScheduled(config,false,today))
        assertFalse(InventoryEntryRules.startScheduled(config,true,today))
        assertFalse(InventoryEntryRules.startScheduled(config.copy(enabled=false),false,today))
        assertFalse(InventoryEntryRules.startScheduled(config.copy(productIds=emptySet()),false,today))
    }
    @Test fun completedPeriodDoesNotRestartButNewPeriodCanStart() {
        val completed=config.copy(lastCompleted="2026-11-18")
        assertFalse(InventoryEntryRules.startScheduled(completed,false,today))
        assertTrue(InventoryEntryRules.startScheduled(completed,false,LocalDate.parse("2026-12-01")))
    }
}

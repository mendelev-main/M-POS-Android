package com.mendelev.mpos.domain.warehouse

import java.time.LocalDate

enum class InventoryPage { COUNT, CONFIGURATION, HISTORY }

/** Operational stock input is public to staff; configuration and history belong to administration. */
object InventoryEntryRules {
    fun allowed(page: InventoryPage, adminActive: Boolean): InventoryPage =
        if (adminActive) page else InventoryPage.COUNT

    fun startScheduled(config: InventoryConfig, hasDraft: Boolean, today: LocalDate): Boolean =
        !hasDraft && config.enabled && config.productIds.isNotEmpty() && InventoryRules.due(config, today)
}

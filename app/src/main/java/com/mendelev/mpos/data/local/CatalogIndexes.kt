package com.mendelev.mpos.data.local

/** Schema10 adds only these indexes; every business column/table is unchanged from9. */
internal object CatalogIndexes {
    val statements=listOf(
        "CREATE INDEX IF NOT EXISTS index_receipts_createdAt_id ON receipts(createdAt DESC,id ASC)",
        "CREATE INDEX IF NOT EXISTS index_refunds_createdAt_id ON refunds(createdAt,id)",
        "CREATE INDEX IF NOT EXISTS index_stock_movements_productId_createdAt_id ON stock_movements(productId,createdAt DESC,id DESC)",
        "CREATE INDEX IF NOT EXISTS index_shifts_closedAt_id ON shifts(closedAt DESC,id DESC)"
    )
    val names=setOf("index_receipts_createdAt_id","index_refunds_createdAt_id","index_stock_movements_productId_createdAt_id","index_shifts_closedAt_id")
}

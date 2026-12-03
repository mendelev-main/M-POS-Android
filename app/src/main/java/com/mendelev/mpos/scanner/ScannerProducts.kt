package com.mendelev.mpos.scanner

import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.workspace.WorkspaceProduct

internal fun scannerProduct(products: List<WorkspaceProduct>, sku: String): WorkspaceProduct {
    val code = sku.trim()
    val matching = products.filter { code.isNotEmpty() && it.sku == code }
    if (matching.isEmpty()) throw CatalogFailure("sku", "Товар с этим артикулом не найден")
    if (matching.size > 1) throw CatalogFailure("sku", "Артикул совпадает у нескольких товаров")
    return matching.single()
}

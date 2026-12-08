package com.mendelev.mpos.scanner

import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.workspace.WorkspaceProduct

internal fun scannerMatches(products: List<WorkspaceProduct>, sku: String): List<WorkspaceProduct> {
    val code=sku.trim()
    return if(code.isEmpty()) emptyList() else products.filter {it.sku==code || code in it.barcodes}
}

internal fun scannerProduct(products: List<WorkspaceProduct>, sku: String): WorkspaceProduct {
    val matching=scannerMatches(products,sku)
    if (matching.isEmpty()) throw CatalogFailure("sku", "Товар с этим артикулом не найден")
    if (matching.size > 1) throw CatalogFailure("sku", "Артикул совпадает у нескольких товаров")
    return matching.single()
}

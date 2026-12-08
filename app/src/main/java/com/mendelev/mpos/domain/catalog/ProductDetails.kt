package com.mendelev.mpos.domain.catalog

/** Editable local metadata; never modifies the immutable Web import sidecar. */
data class ProductDetails(val sku: String="",val note: String="",val symbol: String="",val sellingBasis: String?=null,val recipeYieldManual: Boolean?=null,val purchaseContentUnit: String?=null,
    val description: String?=null,val onlineOrder: Boolean?=null,val onlineMenu: Boolean?=null,val alwaysAvailableOnline: Boolean?=null,val minimumStockSamples: List<String> = emptyList(),val barcodes: List<String> = emptyList(),val dynamicPrice: DynamicPrice?=null) {
    fun validated(): ProductDetails {
        val code=sku.trim();val text=note.trim()
        if(code.length>80 || code.any {it.isISOControl()}) throw CatalogFailure("sku","Артикул: до 80 символов без переносов")
        if(text.length>2000 || text.any {it.isISOControl() && it!='\n' && it!='\t'}) throw CatalogFailure("note","Заметка: до 2000 символов")
        if(sellingBasis!=null && sellingBasis !in setOf("stock-unit","recipe-batch",WeightSale.BASIS)) throw CatalogFailure("basis","Некорректная единица продажи")
        purchaseContentUnit?.let(::quantityUnit)
        require(minimumStockSamples.size<=3 && minimumStockSamples.all {
            CatalogRules.decimal(it,12,"Остаток при закупке")==it && it.toBigDecimal().signum()>0
        })
        require(barcodes.size<=100 && barcodes.distinct()==barcodes && barcodes.all {it==it.trim() && it.isNotEmpty() && it.length<=80 && it.none(Char::isISOControl)})
        dynamicPrice?.validated()
        description?.let {if(it.toByteArray(Charsets.UTF_8).size>65536 || it.any {c->c.isISOControl() && c!='\n' && c!='\t'}) throw CatalogFailure("description","Описание: до 64 КБ без управляющих символов")}
        return copy(sku=code,note=text,symbol=CategoryAppearance.symbol(symbol),description=description?.trim())
    }
}

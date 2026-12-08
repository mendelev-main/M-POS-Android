package com.mendelev.mpos.domain.warehouse

import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.catalog.CatalogRules
import java.math.BigDecimal

fun receivingScanLine(product: ReceivingProduct, outsideOrder: Boolean) =
    ReceivingLine(product,"",product.unit,"",product.unit,outsideOrder=outsideOrder)

fun receivingScanIncrement(line: ReceivingLine): String? = when {
    line.unit=="piece" -> "1"
    line.unit in PurchaseDraftRules.packs &&
        runCatching {PurchaseDraftRules.expected(line.copy(quantity="1").purchaseLine())?.signum()==1}.getOrDefault(false) -> "1"
    else -> null
}

fun receivingScanQuantity(line: ReceivingLine, increment: String): String {
    val added=PurchaseDraftRules.number(increment)?.takeIf {it.signum()>0}
        ?: throw CatalogFailure("receiving","Укажите положительное количество")
    val current=PurchaseDraftRules.number(line.quantity) ?: BigDecimal.ZERO
    val next=CatalogRules.canonical(current+added)
    PurchaseDraftRules.number(next)
    if(line.unit !in PurchaseDraftRules.packs || line.packSize.isNotBlank())
        PurchaseDraftRules.expected(line.copy(quantity=next).purchaseLine())
    return next
}

data class ReceivingScanTarget(
    val key: String,
    val supplierName: String,
    val orderCreatedAt: Long? = null,
    val draft: ReceivingDraft? = null
)

fun receivingScanTargets(orders: List<PurchaseOrder>, records: List<ReceivingRecord>, productId: String): List<ReceivingScanTarget> {
    val drafts=records.mapNotNull {it.draft}.associateBy {it.key}
    fun containsProduct(draft: ReceivingDraft?)=draft?.lines?.any {it.product.id==productId}==true
    val linked=orders.filter {order->
        order.status=="pending" && (order.source.lines.any {it.productId==productId} ||
            drafts[order.id]?.lines?.any {it.outsideOrder && it.product.id==productId}==true)
    }.map {ReceivingScanTarget(it.id,it.source.supplierName,it.createdAt,drafts[it.id])}
    val standalone=drafts.values.filter {it.order==null && containsProduct(it)}
        .map {ReceivingScanTarget(it.key,it.supplierName,draft=it)}
    return linked+standalone
}

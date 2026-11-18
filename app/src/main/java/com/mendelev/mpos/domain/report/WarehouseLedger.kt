package com.mendelev.mpos.domain.report

import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.catalog.quantityUnit
import java.math.BigDecimal
import java.math.BigInteger

/** Exact streaming reducer; the database caller guarantees unique movement primary keys.
 * No SQL SUM/REAL conversion and no cutoff of the ledger used for balance completeness.
 */
internal class WarehouseLedger(private val period: ReportPeriod,private val products: List<WarehouseProduct>) {
    private val allowed=setOf("opening","product_card","sale","refund","receiving","inventory")
    private fun bad(): Nothing=throw CatalogFailure("report","Повреждены данные складского отчёта")
    private class Amount {
        var value=BigDecimal.ZERO;var unknown=false
        fun add(m: WarehouseMovement,known: Boolean,negate: Boolean=false) {value+=if(negate) -m.delta else m.delta;if(!known) unknown=true}
        fun result(): BigDecimal?=if(unknown) null else value
    }
    private class Row(val product: WarehouseProduct) {
        var all=BigDecimal.ZERO
        val from=Amount();val end=Amount();val incoming=Amount();val outgoing=Amount();val returned=Amount();val adjustments=Amount()
        var invalid=false
    }
    private val byId=products.associate {it.id to Row(it)}
    init {
        if(byId.size!=products.size) bad()
        products.forEach {if(it.id.isBlank() || it.name.isBlank() || it.cost.signum()<0) bad();quantityUnit(it.unit)}
    }
    fun add(m: WarehouseMovement) {
        val row=byId[m.productId] ?: bad()
        if(m.at<0) bad()
        row.all+=m.delta
        if(m.at<period.start) return
        val known=m.unit==row.product.unit
        row.from.add(m,known)
        if(m.at>=period.endExclusive) row.end.add(m,known)
        if(m.source !in allowed ||
            m.source=="sale" && m.delta.signum()>0 || (m.source=="refund" || m.source=="receiving") && m.delta.signum()<0) row.invalid=true
        if(!period.contains(m.at)) return
        when(m.source) {
            "receiving"->row.incoming.add(m,known)
            "sale"->row.outgoing.add(m,known,true)
            "refund"->row.returned.add(m,known)
            "opening","product_card","inventory"->row.adjustments.add(m,known)
        }
    }
    fun finish(purchases: List<WarehousePurchase>): WarehouseReport {
        purchases.forEach {if(it.productId !in byId || it.at<0 || it.quantity.signum()<0 || it.totalMinor<0) bad();quantityUnit(it.unit)}
        val documents=purchases.filter {period.contains(it.at)}.groupBy {it.productId}
        val rows=products.sortedWith(compareBy({it.name},{it.id})).map {p->
            val r=byId.getValue(p.id);val warnings=linkedSetOf<String>()
            val complete=p.current!=null && r.all.compareTo(p.current)==0
            if(p.current==null) warnings.add("Учёт остатка отключён")
            else if(!complete) warnings.add("Журнал движений не сходится с текущим остатком")
            if(r.from.unknown) warnings.add("Историческая базовая единица части движений не подтверждена")
            if(r.invalid) warnings.add("Некорректный тип или знак движения")
            val docs=documents[p.id].orEmpty()
            val invoiceQty=if(docs.any {it.unit!=p.unit}) null else docs.fold(BigDecimal.ZERO) {s,d->s+d.quantity}
            if(invoiceQty==null) warnings.add("Единица накладной не совпадает с базовой")
            fun boundary(amount: Amount)=if(!complete || amount.unknown || r.invalid) null else p.current!!-amount.value
            WarehouseRow(p,boundary(r.from),boundary(r.end),if(r.invalid) null else r.incoming.result(),
                if(r.invalid) null else r.outgoing.result(),if(r.invalid) null else r.returned.result(),if(r.invalid) null else r.adjustments.result(),
                invoiceQty,docs.fold(BigInteger.ZERO) {s,d->s+d.totalMinor.toBigInteger()},warnings.toList())
        }
        return WarehouseReport(rows,rows.fold(BigInteger.ZERO) {s,r->s+r.invoiceValue})
    }
}

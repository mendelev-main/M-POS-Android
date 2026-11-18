package com.mendelev.mpos
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.report.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.catalog.quantityUnit
import kotlinx.coroutines.CancellationException
import java.math.BigDecimal
import java.math.BigInteger

internal object LegacyWarehouseReports {
    /** Current balance is the anchor; only proven base-unit movements may be reversed across a boundary. */
    fun build(period: ReportPeriod,products: List<WarehouseProduct>,movements: List<WarehouseMovement>,purchases: List<WarehousePurchase>): WarehouseReport {
        fun bad(): Nothing=throw CatalogFailure("report","Повреждены данные складского отчёта")
        if(products.map {it.id}.distinct().size!=products.size || movements.map {it.id}.distinct().size!=movements.size) bad()
        val byId=products.associateBy {it.id}
        products.forEach {if(it.id.isBlank() || it.name.isBlank() || it.cost.signum()<0) bad();quantityUnit(it.unit)}
        movements.forEach {if(it.productId !in byId || it.at<0) bad()}
        purchases.forEach {if(it.productId !in byId || it.at<0 || it.quantity.signum()<0 || it.totalMinor<0) bad();quantityUnit(it.unit)}
        val rows=products.sortedWith(compareBy({it.name},{it.id})).map {p->
            val all=movements.filter {it.productId==p.id};val relevant=all.filter {it.at>=period.start}
            val within=relevant.filter {period.contains(it.at)}
            val warnings=linkedSetOf<String>()
            val complete=p.current!=null && all.fold(BigDecimal.ZERO) {s,m->s+m.delta}.compareTo(p.current)==0
            if(p.current==null) warnings.add("Учёт остатка отключён")
            else if(!complete) warnings.add("Журнал движений не сходится с текущим остатком")
            fun known(m: WarehouseMovement)=m.unit==p.unit
            if(relevant.any {!known(it)}) warnings.add("Историческая базовая единица части движений не подтверждена")
            fun boundary(at: Long): BigDecimal? {
                val after=all.filter {it.at>=at}
                return if(!complete || after.any {!known(it)}) null else p.current!!-after.fold(BigDecimal.ZERO) {s,m->s+m.delta}
            }
            fun sum(rows: List<WarehouseMovement>,negate: Boolean=false): BigDecimal? =
                if(rows.any {!known(it)}) null else rows.fold(BigDecimal.ZERO) {s,m->s+if(negate) -m.delta else m.delta}
            val allowed=setOf("opening","product_card","sale","refund","receiving","inventory")
            if(relevant.any {it.source !in allowed || it.source=="sale" && it.delta.signum()>0 || it.source in setOf("refund","receiving") && it.delta.signum()<0})
                warnings.add("Некорректный тип или знак движения")
            val valid=warnings.none {it=="Некорректный тип или знак движения"}
            val docs=purchases.filter {it.productId==p.id && period.contains(it.at)}
            val invoiceQty=if(docs.any {it.unit!=p.unit}) null else docs.fold(BigDecimal.ZERO) {s,d->s+d.quantity}
            if(invoiceQty==null) warnings.add("Единица накладной не совпадает с базовой")
            WarehouseRow(p,if(valid) boundary(period.start) else null,if(valid) boundary(period.endExclusive) else null,
                if(valid) sum(within.filter {it.source=="receiving"}) else null,
                if(valid) sum(within.filter {it.source=="sale"},true) else null,
                if(valid) sum(within.filter {it.source=="refund"}) else null,
                if(valid) sum(within.filter {it.source in setOf("opening","product_card","inventory")}) else null,
                invoiceQty,docs.fold(BigInteger.ZERO) {s,d->s+d.totalMinor.toBigInteger()},warnings.toList())
        }
        return WarehouseReport(rows,rows.fold(BigInteger.ZERO) {s,r->s+r.invoiceValue})
    }
}

internal suspend fun CatalogDatabase.legacyWarehouseOracle(period: ReportPeriod,invoiceFrom: Long?=null,invoiceThrough: Long?=null): WarehouseReport {
    val balances=catalog().allBalances().associateBy {it.productId}
    val products=catalog().allProducts().filter {it.type=="simple"}.map {p->
        val b=balances[p.id] ?: throw CatalogFailure("report","Не найден остаток товара")
        WarehouseProduct(p.id,p.name,p.unit,if(p.noStockTracking) null else b.quantity.toBigDecimal(),p.cost.toBigDecimal())
    }
    val reader=StockDocumentReader(this)
    val movements=catalog().movements().map {m->
        val unit=m.unit ?: if(m.source in setOf("sale","refund","receiving","inventory"))
            try {reader.read(m.id).unit} catch(e: CancellationException) {throw e} catch(_:Exception) {null} else null
        WarehouseMovement(m.id,m.productId,m.createdAt,m.source,m.delta.toBigDecimal(),unit)
    }
    val purchases=PostedReceivingStore(this).all().filter {(invoiceFrom==null || it.at>=invoiceFrom) && (invoiceThrough==null || it.at<=invoiceThrough)}.flatMap {r->r.result.lines.map {l->
        WarehousePurchase(l.productId,r.at,l.actual.toBigDecimal(),r.draft.lines.single {it.product.id==l.productId}.product.unit,l.totalMinor)
    }}
    return LegacyWarehouseReports.build(period,products,movements,purchases)
}

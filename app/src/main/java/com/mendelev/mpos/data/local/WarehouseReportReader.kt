package com.mendelev.mpos.data.local

import com.mendelev.mpos.domain.report.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Read within the caller's authorized report transaction. Legacy units come only from verified documents. */
internal suspend fun CatalogDatabase.warehouseReport(period: ReportPeriod,invoiceFrom: Long?=null,invoiceThrough: Long?=null): WarehouseReport =
    captureWarehouseReport(period,invoiceFrom,invoiceThrough).invoke()

/** Streaming accumulation stays inside the snapshot, final grouping/valuation can run after it closes. */
internal suspend fun CatalogDatabase.captureWarehouseReport(period: ReportPeriod,invoiceFrom: Long?=null,invoiceThrough: Long?=null): ()->WarehouseReport {
    val balances=catalog().allBalances().associateBy {it.productId}
    val products=catalog().allProducts().filter {it.type=="simple"}.map {p->
        val b=balances[p.id] ?: throw CatalogFailure("report","Не найден остаток товара")
        WarehouseProduct(p.id,p.name,p.unit,if(p.noStockTracking) null else b.quantity.toBigDecimal(),p.cost.toBigDecimal())
    }
    val reader=StockDocumentReader(this)
    val ledger=WarehouseLedger(period,products)
    // The whole ledger is required for the exact completeness check. Stream it rather than
    // materializing all rows and scanning that list separately for every product.
    openHelper.readableDatabase.query("SELECT id,productId,createdAt,source,delta,unit FROM stock_movements").use {c->
        while(c.moveToNext()) {
            currentCoroutineContext().ensureActive()
            val id=c.getString(0);val at=c.getLong(2);val source=c.getString(3)
            val unit=if(!c.isNull(5)) c.getString(5) else if(at>=period.start && source in setOf("sale","refund","receiving","inventory"))
                try {reader.read(id).unit} catch(e: CancellationException) {throw e} catch(_:Exception) {null} else null
            ledger.add(WarehouseMovement(id,c.getString(1),at,source,c.getString(4).toBigDecimal(),unit))
        }
    }
    val from=maxOf(period.start,invoiceFrom ?: period.start)
    val through=minOf(period.endExclusive-1,invoiceThrough ?: (period.endExclusive-1))
    val purchases=PostedReceivingRecordStore(this).between(from,through).flatMap {r->r.result.lines.map {l->
        WarehousePurchase(l.productId,r.at,l.actual.toBigDecimal(),r.draft.lines.single {it.product.id==l.productId}.product.unit,l.totalMinor)
    }}
    return {ledger.finish(purchases)}
}

package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.core.access.*
import kotlinx.coroutines.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.catalog.CatalogRules
import com.mendelev.mpos.domain.report.*
import java.time.Clock
import java.time.LocalDate
import org.json.JSONObject

interface SalesReportAccess { suspend fun snapshot(period: ReportPeriod): SalesReport }

/** Authorized read transaction, no initialization/result/audit writes or remote calls.
 * Sales use historical snapshots; warehouse valuation intentionally uses the current catalogue cost. */
class SalesReportRepository(private val db: CatalogDatabase,private val clock: Clock=Clock.systemUTC()): SalesReportAccess {
    override suspend fun snapshot(period: ReportPeriod): SalesReport = Administration.session.readAuthorized(currentCoroutineContext()[AdminAuthorization],AdminCapability.ANALYTICS) {
        fun guard() {check(com.mendelev.mpos.data.recovery.AppDataset.runtime.blocking.value==null) {"Рабочие данные изменились"}}
        guard()
        val captured=db.withTransaction {db.captureSalesReport(period,clock)}
        currentCoroutineContext().ensureActive();guard()
        val report=withContext(Dispatchers.Default) {captured()}
        currentCoroutineContext().ensureActive();guard()
        report
    }
}
internal data class ReportReadWindow(val fromInclusive: Long,val throughInclusive: Long,val shiftId: String?=null) {
    fun includes(at: Long,shift: String)=at in fromInclusive..throughInclusive && (shiftId==null || shiftId==shift)
}
/** Compatibility reader: caller holds one coherent read transaction and its own authorization. */
internal suspend fun CatalogDatabase.readSalesReport(period: ReportPeriod,clock: Clock,window: ReportReadWindow?=null): SalesReport =
    captureSalesReport(period,clock,window).invoke()

/** Captures immutable DB rows; the returned pure calculation never reads the database or authority. */
internal suspend fun CatalogDatabase.captureSalesReport(period: ReportPeriod,clock: Clock,window: ReportReadWindow?=null): suspend ()->SalesReport {
    val db=this
    if(period.through>LocalDate.now(clock.withZone(period.zone))) throw CatalogFailure("report","Дата окончания не может быть в будущем")
    val start=maxOf(period.start,window?.fromInclusive ?: period.start)
    val cutoff=minOf(period.endExclusive-1,window?.throughInclusive ?: (period.endExclusive-1))
    val selected=if(start>cutoff) emptyList() else window?.shiftId?.let {db.sales().analyticsShiftRange(start,cutoff,it)} ?: db.sales().analyticsRange(start,cutoff)
    val refundRows=if(start>cutoff) emptyList() else window?.shiftId?.let {db.refunds().analyticsShiftRange(start,cutoff,it)} ?: db.refunds().analyticsRange(start,cutoff)
    val missing=refundRows.map {it.receiptId}.toSet()-selected.map {it.id}.toSet()
    val originals=missing.toList().chunked(400).flatMap {db.sales().byIds(it)}
    if(originals.map {it.id}.toSet()!=missing) throw CatalogFailure("report","Не найден чек возврата")
    val receipts=(selected+originals).sortedWith(compareByDescending<ReceiptEntity> {it.createdAt}.thenByDescending {it.id})
    val reportShifts=db.shifts().reportRange(period.start,period.endExclusive)
    val shiftIds=reportShifts.map {it.id}
    val shiftSales=shiftIds.chunked(400).flatMap {db.sales().shiftReportFacts(it)}
    val shiftRefunds=shiftIds.chunked(400).flatMap {db.refunds().shiftReportFacts(it)}
    val cash=if(shiftIds.isEmpty()) emptyList() else ShiftCashRecordStore(db).inShifts(shiftIds)
    val actualRows=db.catalog().financialStockForReport(period.start,period.endExclusive,start,cutoff,window?.shiftId,window==null)
    val actors=receipts.map {it.shiftId}.distinct().chunked(400).flatMap {db.shifts().byIds(it)}.associateBy {it.id}
    val archived=db.workspace().document(WebOrderDefaults.KEY)?.let {WebOrderDefaults.historyCount(it.payload)} ?: 0
    val warehouse=db.captureWarehouseReport(period,window?.fromInclusive,window?.throughInclusive)
    val staff=EmployeeRepository(db).let { it.withPayHistory(it.rows()) }
    val expenseRates=ManagementContactsRepository(db).reportExpenses()
    val generatedAt=clock.millis()
    return {
        val job=currentCoroutineContext()[Job]
        job?.ensureActive()
        val snapshots=receipts.associate {job?.ensureActive();it.id to ReceiptCodec.decode(it.payload)}
        val sales=receipts.map {r->
            job?.ensureActive()
            val saved=snapshots.getValue(r.id)
            if(saved.quote.total!=r.total || saved.payment.cash!=r.cash || saved.payment.card!=r.card ||
                saved.payment.deliveryCashOut!=r.deliveryCashOut || (r.deliveryCashOut!=0L && (saved.quote.delivery?.fee ?: 0)!=r.deliveryCashOut))
                throw CatalogFailure("report","Суммы чека не совпадают с историческим снимком")
            ReportSale(r.id,r.createdAt,r.total,r.cash,r.card,saved.quote.delivery?.fee ?: 0,r.deliveryCashOut,saved.cart.details.type)
        }
        val byId=receipts.associateBy {it.id}
        val refunds=refundRows.map {r->
            job?.ensureActive()
            val original=byId[r.receiptId] ?: throw CatalogFailure("report","Не найден чек возврата")
            if(r.receiptHash!=CatalogRules.fingerprint("refund.receipt.v1",original.payload))
                throw CatalogFailure("report","Исторический снимок возврата не совпадает с чеком")
            ReportRefund(r.id,r.receiptId,r.createdAt,r.total,r.cash,r.card,snapshots.getValue(r.receiptId).quote.delivery?.fee ?: 0,r.deliveryCashCredit)
        }
        val selectedSales=selected.map {it.id}.toSet()
        val selectedRefunds=refundRows.map {it.id}.toSet()
        val summary=SalesReports.build(period,generatedAt,sales,refunds,selectedSales,selectedRefunds)
        val selectedDocs=summary.events.map {it.kind to it.id}.toSet()
        // Reconcile complete overlapping shifts, not just the part inside the calendar interval.
        // These projections contain no receipt/refund JSON; details use only selected events and originals.
        val shiftEvents=shiftSales.map {ShiftReportEvent("sale:${it.id}",it.shiftId,it.createdAt,"sale",it.cash,it.card,it.deliveryCashOut)}+
            shiftRefunds.map {ShiftReportEvent("refund:${it.id}",it.shiftId,it.createdAt,"refund",it.cash,it.card,it.deliveryCashCredit)}+
            cash.map {ShiftReportEvent("cash:${it.id}",it.command.shiftId,it.at,it.command.type,it.command.amount)}
        val expected=buildList {
            receipts.filter {("sale" to it.id) in selectedDocs}.forEach {r->snapshots.getValue(r.id).consumption.forEach {(product,qty)->
                add(ReportStockFact("sale",r.id,product,CatalogRules.fingerprint("sale.stock.v1",r.commandId,product),r.createdAt,-qty.toBigDecimal()))
            }}
            refundRows.forEach {r->
                val saved=snapshots.getValue(r.receiptId);val j=JSONObject(r.payload)
                if(j.getInt("version")!=1 || j.getString("currency")!="BYN" || ReceiptCodec.decode(j.getJSONObject("receipt").toString())!=saved)
                    throw CatalogFailure("report","Повреждён снимок возврата")
                val stock=j.getJSONArray("stock");val changes=(0 until stock.length()).map {stock.getJSONObject(it)}
                if(changes.map {it.getString("productId")}.toSet()!=saved.consumption.keys || changes.size!=saved.consumption.size ||
                    changes.any {it.getString("delta").toBigDecimal().compareTo(saved.consumption.getValue(it.getString("productId")).toBigDecimal())!=0})
                    throw CatalogFailure("report","Складской снимок возврата не совпадает с чеком")
                if(("refund" to r.id) in selectedDocs) changes.forEach {c->val product=c.getString("productId")
                    add(ReportStockFact("refund",r.id,product,CatalogRules.fingerprint("refund.stock.v1",r.commandId,product),r.createdAt,c.getString("delta").toBigDecimal()))
                }
            }
        }
        // Include linked movements even if their timestamp is damaged/outside the interval,
        // and unlinked financial movements inside the period (reported as extras).
        val actual=actualRows.map {
            ReportStockFact(it.source,it.reason,it.productId,it.commandId,it.createdAt,it.delta.toBigDecimal())
        }
        val history=buildReportHistory(receipts,snapshots,actors)
        val detailed=summary.copy(details=ReportGroups.build(summary,history))
        val shifts=reportShifts.map { it.domain() }
        val reportCutoff=minOf(cutoff,generatedAt)
        detailed.copy(staffCosts=StaffCosts.build(period,reportCutoff,staff,shifts,window?.shiftId),
            shiftExpenseContext=window?.shiftId!=null,
            staffWithoutShiftAdmission=staff.filterNot { it.canOpenCashShift }.map { it.id }.toSet(),
            operatingExpenses=OperatingExpenses.build(period,reportCutoff,expenseRates,shifts,window?.shiftId),
            trend=ReportTrends.build(detailed,history),archivedWebReceipts=archived,
            shifts=ShiftReports.build(period,shifts,shiftEvents),stock=StockReconciler.compare(expected,actual),warehouse=warehouse(),consumption=consumptionReport(summary.events,snapshots))
}
}

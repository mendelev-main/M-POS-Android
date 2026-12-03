package com.mendelev.mpos.domain.report

import com.mendelev.mpos.domain.shift.Shift
import com.mendelev.mpos.domain.staff.Employee
import com.mendelev.mpos.domain.staff.EmployeePay
import com.mendelev.mpos.domain.staff.EmployeePayPeriod
import java.math.BigInteger
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate

data class StaffAccrual(val rate: EmployeePay, val count: Long, val amount: BigInteger)
data class StaffCost(val id: String, val name: String, val accruals: List<StaffAccrual>) {
    val total: BigInteger get() = accruals.fold(BigInteger.ZERO) { sum, row -> sum + row.amount }
}

object StaffCosts {
    fun build(period: ReportPeriod, through: Long, employees: List<Employee>,
        shifts: List<Shift>, shiftId: String? = null): List<StaffCost> {
        fun date(at: Long): LocalDate = Instant.ofEpochMilli(at).atZone(period.zone).toLocalDate()
        fun start(date: LocalDate): Long = date.atStartOfDay(period.zone).toInstant().toEpochMilli()
        val cutoff = minOf(through, period.endExclusive - 1)
        if (cutoff < period.start) return emptyList()
        val selected = shifts.filter { it.openedAt in period.start..cutoff }
        val paidShifts = selected.sortedWith(compareBy({ it.openedAt }, { it.id }))
            .distinctBy { it.actorId to date(it.openedAt) }
        val trigger = selected.firstOrNull { it.id == shiftId }
        val monthlyDay = trigger?.let { date(it.openedAt) }
        val byActor = paidShifts.filter { shift ->
            shiftId == null || (trigger?.actorId == shift.actorId && monthlyDay == date(shift.openedAt))
        }.groupBy { it.actorId }
        return employees.mapNotNull { employee ->
            val history = employee.payHistory
            if (history.isEmpty()) return@mapNotNull null
            fun rate(at: Long): EmployeePay? {
                val index = history.binarySearchBy(at) { it.at }
                return history.getOrNull(if (index >= 0) index else -index - 2)?.pay
            }
            fun monthlyRate(day: LocalDate): EmployeePay? {
                val opening = start(day)
                val first = history.first()
                // Initial monthly enrollment counts on its first calendar day.
                val at = if (first.at > opening && first.at <= cutoff && date(first.at) == day) first.at else opening
                return rate(at)?.takeIf { it.period == EmployeePayPeriod.MONTH }
            }
            val accruals = mutableMapOf<EmployeePay,StaffAccrual>()
            fun accrue(pay: EmployeePay, minor: Long) {
                val previous = accruals[pay] ?: StaffAccrual(pay,0,BigInteger.ZERO)
                accruals[pay] = previous.copy(count=previous.count+1,amount=previous.amount+minor.toBigInteger())
            }
            byActor[employee.id].orEmpty().forEach { shift ->
                val first = history.first()
                // A first rate assigned during this shift applies immediately, even before a sale.
                val pay = rate(shift.openedAt) ?: first.pay.takeIf {
                    first.at > shift.openedAt && first.at <= minOf(cutoff,shift.closedAt ?: cutoff)
                }
                if (pay?.period == EmployeePayPeriod.SHIFT &&
                    monthlyRate(date(shift.openedAt)) == null)
                    accrue(pay,pay.amountMinor)
            }
            if (shiftId == null || monthlyDay != null) {
                var day = monthlyDay ?: maxOf(period.from,date(history.first().at))
                val lastDay = monthlyDay ?: date(cutoff)
                while (day <= lastDay) {
                    val pay = monthlyRate(day)
                    if (pay != null) {
                        val days = day.lengthOfMonth()
                        val extra = if (day.dayOfMonth <= pay.amountMinor % days) 1 else 0
                        accrue(pay,pay.amountMinor / days + extra)
                    }
                    day = day.plusDays(1)
                }
            }
            if (accruals.isEmpty()) null else StaffCost(employee.id,employee.name,accruals.values.toList())
        }
    }
}

data class StaffReportRow(val id: String,val names: List<String>,val sales: ReportGroup?,val cost: StaffCost?) {
    val efficiency: BigInteger? get() = staffEfficiency(sales?.net ?: BigInteger.ZERO,cost?.total ?: BigInteger.ZERO)
}

fun staffEfficiency(revenue: BigInteger, accrued: BigInteger): BigInteger? =
    if (accrued.signum() <= 0) null
    else ((revenue-accrued)*100.toBigInteger()).toBigDecimal()
        .divide(accrued.toBigDecimal(),0,RoundingMode.HALF_UP).toBigIntegerExact()

fun SalesReport.staffRows(): List<StaffReportRow> {
    val sales = details?.employees.orEmpty().associateBy { it.id }
    val costs = staffCosts.associateBy { it.id }
    return (sales.keys + costs.keys).map { id ->
        StaffReportRow(id,sales[id]?.names ?: listOf(costs.getValue(id).name),sales[id],costs[id])
    }
}

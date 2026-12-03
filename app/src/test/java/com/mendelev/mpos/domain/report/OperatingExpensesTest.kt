package com.mendelev.mpos.domain.report

import com.mendelev.mpos.domain.management.IndirectExpense
import com.mendelev.mpos.domain.management.IndirectExpensePeriod
import com.mendelev.mpos.domain.shift.Shift
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class OperatingExpensesTest {
    private val zone=ZoneOffset.UTC
    private val month=ReportPeriod(LocalDate.parse("2026-11-01"),LocalDate.parse("2026-11-30"),zone)
    private val monthly=IndirectExpense("power","Электроэнергия",150001,IndirectExpensePeriod.MONTH)
    private val perShift=IndirectExpense("cleaning","Уборка",2000,IndirectExpensePeriod.SHIFT)
    private fun shift(id: String,at: String)=Shift(id,"register","cashier","Кассир",
        Instant.parse(at).toEpochMilli(),zone.id,0,null)

    @Test fun monthlyCostsIncludeDaysWithoutShiftsAndKeepEveryCent() {
        val amounts=OperatingExpenses.build(month,month.endExclusive,listOf(monthly,perShift),emptyList())
        assertEquals(150001L,amounts.single().amount.toLong())
        val cutoff=Instant.parse("2026-11-02T18:00:00Z").toEpochMilli()
        assertEquals(10001L,OperatingExpenses.build(month,cutoff,listOf(monthly),emptyList()).single().amount.toLong())
    }

    @Test fun shiftCostsUseOpeningDateAndDailyAmountsAppearInEachShiftReport() {
        val shifts=listOf(
            shift("old","2026-10-31T23:00:00Z"),
            shift("first","2026-11-02T08:00:00Z"),
            shift("second","2026-11-02T19:00:00Z"))
        val rates=listOf(monthly,perShift)
        assertEquals(listOf(150001L,4000L),OperatingExpenses.build(month,month.endExclusive,rates,shifts).map {it.amount.toLong()})
        assertEquals(listOf(5000L,2000L),OperatingExpenses.build(month,month.endExclusive,rates,shifts,"first").map {it.amount.toLong()})
        assertEquals(listOf(5000L,2000L),OperatingExpenses.build(month,month.endExclusive,rates,shifts,"second").map {it.amount.toLong()})
    }

    @Test fun periodCrossingMonthsUsesEachMonthsLength() {
        val period=ReportPeriod(LocalDate.parse("2026-11-30"),LocalDate.parse("2026-12-01"),zone)
        assertEquals(9839L,OperatingExpenses.build(period,period.endExclusive,listOf(monthly),emptyList()).single().amount.toLong())
    }

    @Test fun profitSubtractsCostThenStaffThenOtherExpenses() {
        val revenue=1260000.toBigInteger()
        val cost=630000.toBigInteger()
        val zero=0.toBigInteger()
        val staffRate=com.mendelev.mpos.domain.staff.EmployeePay(240000,com.mendelev.mpos.domain.staff.EmployeePayPeriod.MONTH)
        val amounts=ReportAmounts(revenue,revenue,zero,zero)
        val report=SalesReports.build(month,month.start,emptyList(),emptyList()).copy(
            net=amounts,
            details=ReportDetails(emptyList(),emptyList(),emptyList(),cost,zero,zero,zero,revenue-cost),
            staffCosts=listOf(StaffCost("cashier","Кассир",listOf(StaffAccrual(staffRate,30,240000.toBigInteger())))),
            operatingExpenses=listOf(OperatingExpense(monthly,170000.toBigInteger()))
        )
        assertEquals(220000.toBigInteger(),report.operatingProfit)
    }
}

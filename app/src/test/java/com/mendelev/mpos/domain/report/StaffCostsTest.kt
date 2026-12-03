package com.mendelev.mpos.domain.report

import com.mendelev.mpos.domain.shift.Shift
import com.mendelev.mpos.domain.staff.Employee
import com.mendelev.mpos.domain.staff.EmployeePay
import com.mendelev.mpos.domain.staff.EmployeePayChange
import com.mendelev.mpos.domain.staff.EmployeePayPeriod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class StaffCostsTest {
    private val zone = ZoneOffset.UTC
    private val period = ReportPeriod(LocalDate.parse("2026-11-01"),LocalDate.parse("2026-11-30"),zone)
    private fun time(value: String) = Instant.parse(value).toEpochMilli()
    private fun employee(id: String,vararg history: EmployeePayChange) =
        Employee(id,id,"","employee",1,payHistory=history.toList())
    private fun shift(id: String,actor: String,at: String) =
        Shift(id,"register",actor,actor,time(at),zone.id,0,null)

    @Test fun monthlyRateTotalsExactlyEvenWithoutShiftsAndDoesNotIncludeFutureDays() {
        val monthly = EmployeePay(120001,EmployeePayPeriod.MONTH)
        val staff = listOf(employee("cook",EmployeePayChange(period.start-1,monthly)))
        val month = StaffCosts.build(period,period.endExclusive,staff,emptyList()).single()
        assertEquals(120001L,month.total.toLong())
        assertEquals(30L,month.accruals.single().count)
        val partial = StaffCosts.build(period,time("2026-11-03T08:00:00Z"),staff,emptyList()).single()
        assertEquals(12001L,partial.total.toLong())
    }

    @Test fun eachEmployeeIsPaidForOnlyTheirFirstShiftPerDayAtHistoricRate() {
        val rates = employee("cashier",
            EmployeePayChange(period.start-1,EmployeePay(5000,EmployeePayPeriod.SHIFT)),
            EmployeePayChange(time("2026-11-10T12:00:00Z"),EmployeePay(6000,EmployeePayPeriod.SHIFT)),
            EmployeePayChange(time("2026-11-12T00:00:00Z"),null))
        val shifts = listOf(
            shift("one","cashier","2026-11-10T09:00:00Z"),
            shift("two","cashier","2026-11-10T15:00:00Z"),
            shift("three","cashier","2026-11-11T08:00:00Z"),
            shift("four","cashier","2026-11-12T08:00:00Z"),
            shift("other","second-employee","2026-11-10T18:00:00Z"))
        val other=employee("second-employee",EmployeePayChange(period.start-1,EmployeePay(7000,EmployeePayPeriod.SHIFT)))
        val staff=listOf(rates,other)
        val results=StaffCosts.build(period,period.endExclusive,staff,shifts.reversed()).associateBy { it.id }
        assertEquals(11000L,results.getValue("cashier").total.toLong())
        assertEquals(7000L,results.getValue("second-employee").total.toLong())
        assertEquals(5000L,StaffCosts.build(period,period.endExclusive,staff,shifts,"one").single().total.toLong())
        assertEquals(5000L,StaffCosts.build(period,period.endExclusive,staff,shifts,"two").single().total.toLong())
    }

    @Test fun eachShiftReportShowsMonthlyDailyExpense() {
        val staff = listOf(employee("cook",EmployeePayChange(period.start-1,EmployeePay(120000,EmployeePayPeriod.MONTH))))
        val shifts = listOf(shift("one","cashier","2026-11-10T09:00:00Z"),shift("two","other","2026-11-10T15:00:00Z"))
        assertEquals(4000L,StaffCosts.build(period,period.endExclusive,staff,shifts,"one").single().total.toLong())
        assertEquals(4000L,StaffCosts.build(period,period.endExclusive,staff,shifts,"two").single().total.toLong())
    }

    @Test fun firstDayIncludesMonthlyRateSavedAfterMidnight() {
        val savedAt = time("2026-11-10T12:00:00Z")
        val monthly = EmployeePay(120000,EmployeePayPeriod.MONTH)
        val staff = listOf(employee("cook",EmployeePayChange(savedAt,monthly)))
        val shifts = listOf(shift("one","cashier","2026-11-10T08:00:00Z"))
        assertEquals(emptyList<StaffCost>(),StaffCosts.build(period,savedAt-1,staff,shifts))
        assertEquals(4000L,StaffCosts.build(period,savedAt,staff,shifts).single().total.toLong())
        assertEquals(4000L,StaffCosts.build(period,savedAt,staff,shifts,"one").single().total.toLong())
    }

    @Test fun efficiencyMeasuresSurplusOrShortfallRelativeToAccrual() {
        assertEquals(50.toBigInteger(),staffEfficiency(150.toBigInteger(),100.toBigInteger()))
        assertEquals((-25).toBigInteger(),staffEfficiency(75.toBigInteger(),100.toBigInteger()))
        assertEquals((-100).toBigInteger(),staffEfficiency(0.toBigInteger(),100.toBigInteger()))
        assertEquals(null,staffEfficiency(100.toBigInteger(),0.toBigInteger()))
    }

    @Test fun firstRateAssignedDuringAnOpenShiftIsAccruedWithoutSales() {
        val opened = shift("open","cashier","2026-11-10T09:00:00Z")
        val assignedAt = time("2026-11-10T12:00:00Z")
        val pay = EmployeePay(8000,EmployeePayPeriod.SHIFT)
        val staff = listOf(employee("cashier",EmployeePayChange(assignedAt,pay)))
        assertTrue(StaffCosts.build(period,assignedAt-1,staff,listOf(opened)).isEmpty())
        assertEquals(8000L,StaffCosts.build(period,assignedAt,staff,listOf(opened)).single().total.toLong())
        assertEquals(8000L,StaffCosts.build(period,assignedAt,staff,listOf(opened),"open").single().total.toLong())
        val closedBeforeAssignment=opened.copy(closedAt=assignedAt-1)
        assertTrue(StaffCosts.build(period,assignedAt,staff,listOf(closedBeforeAssignment)).isEmpty())
    }
}

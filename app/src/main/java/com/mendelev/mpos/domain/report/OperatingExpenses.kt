package com.mendelev.mpos.domain.report

import com.mendelev.mpos.domain.management.IndirectExpense
import com.mendelev.mpos.domain.management.IndirectExpensePeriod
import com.mendelev.mpos.domain.shift.Shift
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate

data class OperatingExpense(val expense: IndirectExpense,val amount: BigInteger)

object OperatingExpenses {
    fun build(period: ReportPeriod,through: Long,expenses: List<IndirectExpense>,
        shifts: List<Shift>,shiftId: String?=null): List<OperatingExpense> {
        val cutoff=minOf(through,period.endExclusive-1)
        if(expenses.isEmpty() || cutoff<period.start) return emptyList()
        fun date(at: Long)=Instant.ofEpochMilli(at).atZone(period.zone).toLocalDate()
        val opened=shifts.filter { it.openedAt in period.start..cutoff }
        val count=if(shiftId==null) opened.size else opened.count { it.id==shiftId }
        // A shift PDF includes the opening day's monthly portion for context.
        val monthlyDay=if(shiftId==null) null else opened.find { it.id==shiftId }?.let { date(it.openedAt) }
        return expenses.mapNotNull { expense ->
            val amount=when(expense.period) {
                IndirectExpensePeriod.SHIFT -> expense.amountMinor.toBigInteger()*count.toBigInteger()
                IndirectExpensePeriod.MONTH -> when {
                    shiftId==null -> monthly(expense.amountMinor,period.from,date(cutoff))
                    monthlyDay!=null -> monthly(expense.amountMinor,monthlyDay,monthlyDay)
                    else -> BigInteger.ZERO
                }
            }
            if(amount.signum()==0) null else OperatingExpense(expense,amount)
        }
    }

    private fun monthly(amount: Long,from: LocalDate,through: LocalDate): BigInteger {
        var day=from
        var total=BigInteger.ZERO
        while(day<=through) {
            val days=day.lengthOfMonth()
            val last=minOf(through,day.withDayOfMonth(days))
            val firstNumber=day.dayOfMonth
            val lastNumber=last.dayOfMonth
            val remainder=amount%days
            val extras=(minOf(lastNumber.toLong(),remainder)-firstNumber+1).coerceAtLeast(0)
            total+=(amount/days*(lastNumber-firstNumber+1)+extras).toBigInteger()
            day=last.plusDays(1)
        }
        return total
    }
}

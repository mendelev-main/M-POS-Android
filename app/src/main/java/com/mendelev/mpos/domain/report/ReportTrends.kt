package com.mendelev.mpos.domain.report

import com.mendelev.mpos.domain.catalog.CatalogFailure
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.format.DateTimeFormatter

data class ReportTrendPoint(val from: LocalDate,val through: LocalDate,val revenue: BigInteger,val profit: BigInteger,val hourStart: Long?=null) {
    fun label(period: ReportPeriod): String = hourStart?.let {
        Instant.ofEpochMilli(it).atZone(period.zone).format(hourFormat)
    } ?: from.format(dayFormat)

    private companion object {
        val hourFormat: DateTimeFormatter=DateTimeFormatter.ofPattern("HH:mm")
        val dayFormat: DateTimeFormatter=DateTimeFormatter.ofPattern("dd.MM")
    }
}
object ReportTrends {
    /** Hourly or daily buckets, with the same historical line costs as ReportGroups. */
    fun build(report: SalesReport,history: List<ReportDetailSale>): List<ReportTrendPoint> {
        if(history.map {it.receiptId}.distinct().size!=history.size) throw CatalogFailure("report","Повтор исторического чека")
        val costs=history.associate {it.receiptId to it.lines.fold(BigInteger.ZERO) {sum,line->sum+line.costMinor}}
        val period=report.period
        val days=ChronoUnit.DAYS.between(period.from,period.through)+1
        val hourly=days==1L
        val hourMillis=3_600_000L
        val count=if(hourly) ((period.endExclusive-period.start+hourMillis-1)/hourMillis).toInt() else Math.toIntExact(days)
        val revenue=MutableList(count) {BigInteger.ZERO};val profit=MutableList(count) {BigInteger.ZERO}
        report.events.forEach {event->
            if(!period.contains(event.at) || event.kind !in setOf("sale","refund")) throw CatalogFailure("report","Некорректное событие графика")
            val cost=costs[event.receiptId] ?: throw CatalogFailure("report","Не найдена историческая себестоимость графика")
            if(cost.signum()<0) throw CatalogFailure("report","Некорректная себестоимость графика")
            val day=Instant.ofEpochMilli(event.at).atZone(period.zone).toLocalDate()
            val index=if(hourly) ((event.at-period.start)/hourMillis).toInt()
            else ChronoUnit.DAYS.between(period.from,day).toInt()
            val sign=if(event.kind=="refund") -BigInteger.ONE else BigInteger.ONE
            revenue[index]+=event.total.toBigInteger()*sign
            profit[index]+=(event.total.toBigInteger()-cost)*sign
        }
        return (0 until count).map {index->
            val day=if(hourly) period.from else period.from.plusDays(index.toLong())
            ReportTrendPoint(day,day,revenue[index],profit[index],
                if(hourly) period.start+index*hourMillis else null)
        }.also {points->
            if(points.fold(BigInteger.ZERO) {sum,p->sum+p.revenue}!=report.net.total ||
                report.details?.let {d->points.fold(BigInteger.ZERO) {sum,p->sum+p.profit}!=report.net.total-d.netCost}==true)
                throw CatalogFailure("report","График не совпадает с итогом отчёта")
        }
    }
}

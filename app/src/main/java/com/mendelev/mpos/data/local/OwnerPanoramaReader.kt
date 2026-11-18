package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import kotlinx.coroutines.*
import com.mendelev.mpos.domain.report.*
import com.mendelev.mpos.telegram.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

data class OwnerPanoramaReport(val report: SalesReport,val shift: OwnerShiftInfo,val kind: OwnerStatsKind,val finalPeriod: Boolean)
/** Trusted event-driven reader; a persisted committed shift is required. Never impersonates an administrator. */
internal suspend fun CatalogDatabase.ownerPanorama(triggerId: String,kind: OwnerStatsKind,completed: OwnerReportPeriod?=null): OwnerPanoramaReport {
    val captured=withTransaction {
    val trigger=shifts().shift(triggerId) ?: error("Не найдена смена для отчёта")
    val zone=ZoneId.of(trigger.zoneId)
    val cutoff: Long;val period: ReportPeriod;val window: ReportReadWindow
    if(kind==OwnerStatsKind.SHIFT) {
        require(completed==null)
        cutoff=trigger.closedAt ?: error("Смена ещё открыта")
        period=ReportPeriod(OwnerReportSchedule.date(trigger.openedAt,zone),OwnerReportSchedule.date(cutoff,zone),zone)
        window=ReportReadWindow(trigger.openedAt,cutoff,trigger.id)
    } else if(completed!=null) {
        require(completed.kind==kind && completed.zone==zone)
        require(completed==OwnerReportSchedule.period(kind,completed.from,zone))
        period=completed.range
        require(maxOf(trigger.openedAt,trigger.closedAt ?: trigger.openedAt)>=period.endExclusive) {"Период ещё не завершён"}
        cutoff=period.endExclusive-1
        window=ReportReadWindow(period.start,cutoff)
    } else {
        cutoff=trigger.closedAt ?: error("Смена ещё открыта")
        val day=OwnerReportSchedule.date(cutoff,zone)
        val calendar=OwnerReportSchedule.period(kind,day,zone)
        require(day==calendar.through) {"Не последний день отчётного периода"}
        period=calendar.range;window=ReportReadWindow(period.start,cutoff)
    }
    val number=ShiftReadIndex(this).numbers(listOf(trigger.id)).getValue(trigger.id)
    val info=OwnerShiftInfo(number,trigger.openedAt,trigger.closedAt ?: trigger.openedAt,trigger.actorName,zone.id)
    val report=captureSalesReport(period,Clock.fixed(Instant.ofEpochMilli(cutoff),zone),window)
    val build: suspend ()->OwnerPanoramaReport={OwnerPanoramaReport(report(),info,kind,completed!=null)}
    build
    }
    return withContext(Dispatchers.Default) {captured()}
}
/** Whether a full period acquired reportable facts after its latest successful end-day closing report. */
internal suspend fun CatalogDatabase.ownerPeriodChanged(period: OwnerReportPeriod,after: Long): Boolean=withTransaction {
    val range=period.range
    if(after==Long.MAX_VALUE) return@withTransaction false
    val from=maxOf(range.start,after+1);val through=range.endExclusive-1
    if(from>through) return@withTransaction false
    sales().hasAnalyticsRange(from,through) || refunds().hasAnalyticsRange(from,through) ||
        PostedReceivingRecordStore(this@ownerPeriodChanged).between(from,through).isNotEmpty()
}

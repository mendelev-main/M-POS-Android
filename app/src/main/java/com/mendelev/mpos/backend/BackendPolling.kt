package com.mendelev.mpos.backend

import kotlinx.coroutines.flow.*

/** Shared settings feed plus dataset admission; no credentials in an auxiliary signature/log. */
internal fun backendConfigurations(
    settings: Flow<BackendSettingsState>, blocked: Flow<Boolean>, dataset: String,
    siteEnabled: Flow<Boolean> = flowOf(true),
): Flow<BackendSettings?> =
    combine(settings, blocked, siteEnabled) { state, stop, enabled ->
        state.settings?.takeIf { enabled && !state.failed && !stop && it.url.isNotBlank() && it.datasetId == dataset }
    }.distinctUntilChanged()

internal class BackendRetry(private val interval: Long=5000) {
    private var next=0L;private var failures=0
    fun due(now: Long)=now>=next
    fun success(now: Long) {failures=0;next=now+interval}
    fun postpone(now: Long,delay: Long) {next=now+delay}
    fun failure(now: Long,status: Int?=null) {
        val wait=if(status in listOf(401,403,429)) 60_000L else minOf(60_000L,5000L shl minOf(failures++,4))
        next=now+wait
    }
}
/** Acknowledging token A must not consume a newer token B received while A was in flight. */
internal class AvailabilityDelivery {
    private var sent: String?=null
    private var uncertain=false
    fun begin() {uncertain=true}
    private val retry=BackendRetry(0)
    fun isCurrent(token: String?)=token!=null && !uncertain && token==sent
    fun due(token: String?,now: Long)=token!=null && (uncertain || token!=sent) && retry.due(now)
    fun success(token: String,now: Long) {sent=token;uncertain=false;retry.success(now)}
    fun failure(now: Long,status: Int?=null) {uncertain=true;retry.failure(now,status)}
}
internal fun backendStreamDelay(attempt: Int,serverRetry: Long,status: Int?,jitter: Long): Long {
    val requested=if(status in listOf(401,403)) maxOf(60_000L,serverRetry) else serverRetry
    return maxOf(requested,minOf(60_000L,1000L shl attempt.coerceIn(0,6))+jitter)
}

/** Keep one target's successful sends across brief foreground/background transitions. */
internal class BackendDeliverySchedules {
    class Session(val availability: AvailabilityDelivery=AvailabilityDelivery(),val heartbeat: BackendRetry=BackendRetry(15_000))
    private var key: BackendSettings?=null
    private var session=Session()
    @Synchronized fun forSettings(settings: BackendSettings): Session {
        if(key!=settings) {key=settings;session=Session()}
        return session
    }
}

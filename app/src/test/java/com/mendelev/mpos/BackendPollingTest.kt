package com.mendelev.mpos

import com.mendelev.mpos.backend.*
import com.mendelev.mpos.data.local.OnlineAcceptance
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BackendPollingTest {
    private fun settings()=BackendSettings(url="https://example.org",deviceKey="fixture-device-key",datasetId="first",receiveOrders=true)
    @Test fun paidOrderStillBlocksUntilReadinessIsRecorded() {
        val accepted = OnlineAcceptance("order", "125", "session", "target", "first", "15", accepted = true)
        assertTrue(siteOrderBlocksDisconnect(accepted))
        assertTrue(siteOrderBlocksDisconnect(accepted.copy(paid = true)))
        assertFalse(siteOrderBlocksDisconnect(accepted.copy(paid = true, ready = true)))
        assertFalse(siteOrderBlocksDisconnect(accepted.copy(cancelled = true)))
    }

    @Test fun siteToggleOnlyStopsThisTabletEvenWithSharedCredentials() = runTest {
        val configuration = settings()
        val saved = MutableStateFlow(BackendSettingsState(configuration))
        val local = MutableStateFlow(true)
        val other = MutableStateFlow(true)
        val first = mutableListOf<BackendSettings?>()
        val second = mutableListOf<BackendSettings?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            backendConfigurations(saved, flowOf(false), "first", local).toList(first)
        }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            backendConfigurations(saved, flowOf(false), "first", other).toList(second)
        }
        runCurrent()
        local.value = false
        runCurrent()
        assertEquals(listOf(configuration, null), first)
        assertEquals(listOf(configuration), second)
        assertEquals(configuration, saved.value.settings)
        local.value = true
        runCurrent()
        assertEquals(listOf(configuration, null, configuration), first)
    }

    @Test fun upgradeAutoconnectOnlyForAlreadyConfiguredCurrentDataset() {
        assertTrue(siteInitiallyEnabled(settings(), "first"))
        assertTrue(siteInitiallyEnabled(settings().copy(receiveOrders = false), "first"))
        assertFalse(siteInitiallyEnabled(settings(), "restored"))
        assertFalse(siteInitiallyEnabled(BackendSettings(), "first"))
    }

    @Test fun settingsAndDatasetChangesCancelOldSessionAndForegroundStopsAllChildren()=runTest {
        val state=MutableStateFlow(BackendSettingsState(settings()));val blocked=MutableStateFlow(false)
        val started=mutableListOf<BackendSettings>();val ended=mutableListOf<BackendSettings>()
        val job=backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            backendConfigurations(state,blocked,"first").collectLatest {s->if(s!=null) {started+=s;try {awaitCancellation()} finally {ended+=s}}}
        }
        runCurrent();assertEquals(1,started.size)
        state.value=BackendSettingsState(settings().copy(deviceKey="another-fixture-key",revision=1));runCurrent()
        assertEquals(2,started.size);assertEquals(1,ended.size)
        blocked.value=true;runCurrent();assertEquals(2,ended.size)
        state.value=BackendSettingsState(settings().copy(datasetId="restored"));blocked.value=false;runCurrent();assertEquals(2,started.size)
        state.value=BackendSettingsState(settings().copy(receiveOrders=false));runCurrent();assertFalse(started.last().receiveOrders)
        job.cancelAndJoin();assertEquals(started,ended)
    }
    @Test fun failedReadAndBlankUrlNeverAdmitBackendSession()=runTest {
        val state=MutableStateFlow(BackendSettingsState(failed=true));val stop=MutableStateFlow(false)
        val seen=mutableListOf<BackendSettings?>()
        val job=backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {backendConfigurations(state,stop,"first").toList(seen)}
        runCurrent();assertEquals(listOf<BackendSettings?>(null),seen)
        state.value=BackendSettingsState(BackendSettings(datasetId="first"));runCurrent();assertEquals(1,seen.size)
        state.value=BackendSettingsState(settings());runCurrent();assertEquals(settings(),seen.last());job.cancelAndJoin()
    }
    @Test fun reconnectPreservesServerSleepingDelayAndAuthenticationBackoff() {
        assertEquals(1000L,backendStreamDelay(0,0,null,0))
        assertEquals(60_499L,backendStreamDelay(99,0,null,499))
        assertEquals(60_000L,backendStreamDelay(0,0,401,0));assertEquals(60_000L,backendStreamDelay(0,0,403,0))
        assertEquals(7_200_000L,backendStreamDelay(1,7_200_000,null,250))
        assertEquals(7_200_000L,backendStreamDelay(1,7_200_000,403,250))
    }
    @Test fun retryBounds401403429AndOfflineThenResetsAfterSuccess() {
        for(code in listOf(401,403,429)) {val r=BackendRetry();r.failure(100,code);assertFalse(r.due(60_099));assertTrue(r.due(60_100))}
        val r=BackendRetry();r.failure(0);assertFalse(r.due(4999));assertTrue(r.due(5000))
        r.failure(5000);assertFalse(r.due(14999));assertTrue(r.due(15000))
        r.success(15000);assertFalse(r.due(19999));assertTrue(r.due(20000))
        val heartbeat=BackendRetry(15_000);heartbeat.success(0);assertFalse(heartbeat.due(14999));assertTrue(heartbeat.due(15000))
    }
    @Test fun briefForegroundResumeDoesNotResendUnchangedAvailabilityOrHeartbeat() {
        val schedules=BackendDeliverySchedules();val first=schedules.forSettings(settings())
        first.heartbeat.success(0);first.availability.success("same-input",0)
        val resumed=schedules.forSettings(settings())
        assertSame(first,resumed);assertFalse(resumed.heartbeat.due(1000));assertFalse(resumed.availability.due("same-input",1000))
        val changed=schedules.forSettings(settings().copy(url="https://other.example.org"))
        assertNotSame(first,changed);assertTrue(changed.heartbeat.due(1000));assertTrue(changed.availability.due("same-input",1000))
    }
    @Test fun lostResponseOrCancelledAttemptRequiresResendEvenIfQuantitiesReturnToPreviousState() {
        val d=AvailabilityDelivery();d.success("A",0)
        d.begin();assertFalse(d.isCurrent("A"));assertTrue(d.due("A",1)) // cancellation before acknowledgement
        d.failure(1);assertFalse(d.due("A",5000));assertTrue(d.due("A",5001))
        d.begin();d.success("A",5001);assertTrue(d.isCurrent("A"));assertFalse(d.due("A",5001))
    }
    @Test fun mutationDuringAvailabilityRequestRemainsDirtyAndFailureDoesNotConsumeIt() {
        val d=AvailabilityDelivery();assertFalse(d.isCurrent(null));assertFalse(d.isCurrent("A"));assertFalse(d.due(null,0));assertTrue(d.due("A",0))
        d.success("A",100);assertTrue(d.isCurrent("A"));assertFalse(d.isCurrent("B"));assertFalse(d.due("A",100));assertTrue(d.due("B",100))
        d.failure(100,429);assertFalse(d.due("B",60_099));assertTrue(d.due("B",60_100))
        d.success("B",60_100);assertTrue(d.due("C",60_100));assertFalse(d.due("B",60_100))
    }
}

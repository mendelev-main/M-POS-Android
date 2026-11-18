package com.mendelev.mpos

import com.mendelev.mpos.core.operations.InstallationGate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class InstallationGateTimingTest {
    @Test fun waitingAndHoldingAreSeparateAndObserverCannotChangeResult(): Unit=runBlocking {
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val first=launch {InstallationGate.write {entered.complete(Unit);release.await()}}
        entered.await();var timing:InstallationGate.Timing?=null
        val next=async(start=CoroutineStart.UNDISPATCHED) {InstallationGate.measuredWrite({timing=it;error("diagnostics only")}) {42}}
        assertFalse(next.isCompleted);release.complete(Unit);first.join()
        assertEquals(42,next.await());assertTrue(timing!!.waitNanos>0);assertTrue(timing!!.heldNanos>=0)
        assertEquals(7,InstallationGate.write {7})
    }
    @Test fun cancelledWaiterNeverRunsAndReportsNoHeldTime(): Unit=runBlocking {
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val first=launch {InstallationGate.write {entered.complete(Unit);release.await()}}
        entered.await();var timing:InstallationGate.Timing?=null;var ran=false
        val waiter=launch(start=CoroutineStart.UNDISPATCHED) {InstallationGate.measuredWrite({timing=it}) {ran=true}}
        waiter.cancelAndJoin();assertFalse(ran);assertEquals(0L,timing!!.heldNanos);assertTrue(timing!!.waitNanos>0)
        release.complete(Unit);first.join()
    }
    @Test fun failureReleasesGateAndInstallationAdmissionRemainsUnchanged(): Unit=runBlocking {
        var measured:InstallationGate.Timing?=null
        try {InstallationGate.measuredWrite({measured=it}) {error("injected")};fail()} catch(_:IllegalStateException) {}
        assertTrue(measured!!.heldNanos>=0)
        InstallationGate.prepare("timing-fixture") {}
        try {
            var ran=false
            try {InstallationGate.measuredWrite({measured=it}) {ran=true};fail()} catch(_:IllegalStateException) {}
            assertFalse(ran);assertEquals(0L,measured!!.heldNanos)
        } finally {InstallationGate.release("timing-fixture")}
        assertEquals("ok",InstallationGate.write {"ok"})
    }
}

package com.mendelev.mpos.core.access

import com.mendelev.mpos.domain.catalog.CatalogFailure
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class TemporaryAdminSessionTest {
    private fun session(clock:()->Long)=AdminSession(PasswordVerifier {it.concatToString()=="fixture"},clock)
    private suspend fun issue(s:AdminSession,binding:String="device"):String {var value="";s.requestTemporaryCode(binding) {value=it.concatToString()};return value}
    @Test fun singleUseCodeAndCapabilityMatrixAndExpiry()=runBlocking {
        var now=0L;val s=session {now};val code=issue(s)
        try {
            assertTrue(Regex("[0-9]{4}").matches(code));now=179_000
            val input=code.toCharArray();assertTrue(s.loginTemporary(input,"device"));assertTrue(input.all {it=='\u0000'})
            assertEquals(AdminAccess.TEMPORARY,s.state.value.access)
            for(c in AdminCapability.entries) {
                assertTrue(c.name,s.allows(c))
                assertEquals(c,s.authorized(capability=c) {c})
            }
            val permit=AdminAuthorization(s,s.state.value.generation)
            assertTrue(runCatching {s.copyBackupCredential(permit,"wrong".toCharArray())}.isFailure)
            val backupPassword=s.copyBackupCredential(permit,"fixture".toCharArray())
            assertArrayEquals("fixture".toCharArray(),backupPassword)
            backupPassword.fill('\u0000')
            now+=30*60_000-1;assertTrue(s.allows());now++;assertFalse(s.allows())
            assertTrue(runCatching {s.authorized {error("expired")}}.exceptionOrNull() is CatalogFailure)
            assertFalse(s.state.value.active)
            assertFalse(s.loginTemporary(code.toCharArray(),"device"))
        } finally {s.logout()}
    }
    @Test fun codeExpiresAtFiveMinutesAndOwnerChangeInvalidatesIt()=runBlocking {
        var now=0L;val s=session {now};val code=issue(s)
        now=300_000;assertFalse(s.loginTemporary(code.toCharArray(),"device"))
        val next=issue(s);assertFalse(s.loginTemporary(next.toCharArray(),"another-owner"))
        assertFalse(s.loginTemporary(next.toCharArray(),"device"))
    }
    @Test fun failedAndCancelledDeliveryNeverAuthorize()=runBlocking {
        var now=0L;val s=session {now};var value="";var supplied:CharArray?=null
        assertTrue(runCatching {s.requestTemporaryCode("device") {supplied=it;value=it.concatToString();error("network")}}.isFailure)
        assertTrue(supplied!!.all {it=='\u0000'});assertFalse(s.loginTemporary(value.toCharArray(),"device"))
        now=60_000
        assertTrue(runCatching {s.requestTemporaryCode("device") {value=it.concatToString();throw CancellationException()}}.isFailure)
        assertFalse(s.loginTemporary(value.toCharArray(),"device"))
    }
    @Test fun attemptsAndResendAreLimitedAndProcessRestartLosesCode()=runBlocking {
        var now=0L;val s=session {now};val first=issue(s)
        assertTrue(runCatching {issue(s)}.exceptionOrNull() is CatalogFailure)
        repeat(5) {assertFalse(s.loginTemporary("wrong".toCharArray(),"device"))}
        assertTrue(runCatching {s.loginTemporary(first.toCharArray(),"device")}.exceptionOrNull() is CatalogFailure)
        now=60_000;val next=issue(s)
        assertFalse(session {now}.loginTemporary(next.toCharArray(),"device"))
        assertTrue(s.loginTemporary(next.toCharArray(),"device"));s.logout()
        assertFalse(s.loginTemporary(next.toCharArray(),"device"))
    }
    @Test fun fullSessionDoesNotExpireAndOldPermitCannotCrossSessions()=runBlocking {
        var now=0L;val s=session {now};s.login("fixture".toCharArray())
        val old=AdminAuthorization(s,s.state.value.generation);now=100_000_000
        assertTrue(s.allows(AdminCapability.BACKUP));s.logout()
        val code=issue(s);s.loginTemporary(code.toCharArray(),"device")
        try {assertFalse(old.current());assertTrue(runCatching {s.authorized(old) {}}.isFailure)} finally {s.logout()}
    }
    @Test fun expirationRevokesRemoteJobAndDoesNotExtendOnUse()=runBlocking {
        var now=0L;val s=session {now};s.loginTemporary(issue(s).toCharArray(),"device")
        val entered=CompletableDeferred<Unit>()
        val job=launch {s.remoteAuthorized(s.state.value.generation) {entered.complete(Unit);awaitCancellation()}}
        entered.await();val deadline=s.state.value.expiresAtMillis
        now=60_000;s.refreshExpiration();s.authorized { };assertEquals(deadline,s.state.value.expiresAtMillis)
        now=30*60_000;s.refreshExpiration();job.join();assertTrue(job.isCancelled);assertFalse(s.state.value.active)
    }
}

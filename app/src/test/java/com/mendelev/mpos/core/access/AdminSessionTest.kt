package com.mendelev.mpos.core.access

import com.mendelev.mpos.domain.catalog.CatalogFailure
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class AdminSessionTest {
    private fun session(clock: ()->Long={0})=AdminSession(PasswordVerifier {it.concatToString()=="fixture"},clock)
    @Test fun lockedWrongCorrectLogoutAndNewRuntime()=runBlocking {
        val s=session();var writes=0
        try {s.authorized {writes++};fail()} catch(_: CatalogFailure) {}
        val bad="wrong".toCharArray();assertFalse(s.login(bad));assertTrue(bad.all {it=='\u0000'});assertFalse(s.state.value.active)
        val good="fixture".toCharArray();assertTrue(s.login(good));assertTrue(good.all {it=='\u0000'})
        s.authorized {writes++};assertEquals(1,writes)
        s.logout();try {s.authorized {writes++};fail()} catch(_: CatalogFailure) {}
        assertEquals(1,writes);assertFalse(session().state.value.active)
    }
    @Test fun throttlesConcurrentAttemptsAndExpiresMonotonically()=runBlocking {
        var now=0L;val s=session {now}
        repeat(5) {assertFalse(s.login("bad".toCharArray()))}
        val p="fixture".toCharArray()
        try {s.login(p);fail()} catch(_: CatalogFailure) {}
        assertTrue(p.all {it=='\u0000'});assertFalse(s.state.value.active)
        now=30_000;assertTrue(s.login("fixture".toCharArray()))
    }
    @Test fun logoutWaitsForAdmittedCommitThenRefusesQueuedCommand()=runBlocking {
        val s=session();s.login("fixture".toCharArray())
        val admitted=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();val order=mutableListOf<String>()
        val write=launch {s.authorized {admitted.complete(Unit);release.await();order.add("commit")}}
        admitted.await();val logout=launch(start=CoroutineStart.UNDISPATCHED) {s.logout();order.add("logout")}
        assertFalse(logout.isCompleted);release.complete(Unit);write.join();logout.join()
        try {s.authorized {order.add("invalid")};fail()} catch(_: CatalogFailure) {}
        assertEquals(listOf("commit","logout"),order)
    }
    @Test fun exceptionReleasesAuthorizationWithoutChangingSession()=runBlocking {
        val s=session();s.login("fixture".toCharArray())
        try {s.authorized {throw IllegalStateException("disk")}} catch(_: IllegalStateException) {}
        s.logout();assertFalse(s.state.value.active)
        assertFalse(EmbeddedPasswordVerifier().matches("wrong-fixture-password".toCharArray()))
    }
    @Test fun slowVerifierAcceptsOnlyExactFixtureIncludingCaseAndWhitespace() {
        val verifier=EmbeddedPasswordVerifier("00000000000000000000000000000000","c4450018bc3b5008a6e051d0f52b0581c535c8dfc614b8d80ee02abf5eacb7a6")
        assertTrue(verifier.matches("fixture".toCharArray()))
        assertFalse(verifier.matches("Fixture".toCharArray()))
        assertFalse(verifier.matches("fixture ".toCharArray()))
        assertFalse(verifier.matches(CharArray(129) {'a'}))
    }

    @Test fun backupCredentialIsACopyAndRequiresTheOriginalCurrentSession()=runBlocking {
        val s=session();s.login("fixture".toCharArray())
        val permit=AdminAuthorization(s,s.state.value.generation)
        val copy=s.copyBackupCredential(permit);assertEquals("fixture",copy.concatToString());copy.fill('0')
        val next=s.copyBackupCredential(permit);assertEquals("fixture",next.concatToString());next.fill('0')
        s.logout();s.login("fixture".toCharArray())
        try {s.copyBackupCredential(permit);fail("stale authority")} catch(_:CatalogFailure) {}
        val other=session();other.login("fixture".toCharArray())
        try {s.copyBackupCredential(AdminAuthorization(other,other.state.value.generation));fail("different session")} catch(_:CatalogFailure) {}
        s.logout();other.logout()
    }
    @Test fun backendProofIsTransientRevokedAndWipedEvenWhenRequestFails()=runBlocking {
        val s=session();s.login("fixture".toCharArray());val generation=s.state.value.generation
        var exposed: CharArray?=null
        try {s.withBackendCredential(generation) {p->exposed=p;assertEquals("fixture",p.concatToString());throw IllegalStateException("fixture")}} catch(_:IllegalStateException) {}
        assertTrue(exposed!!.all {it=='\u0000'})
        s.logout();s.login("fixture".toCharArray())
        try {s.withBackendCredential(generation) {fail("stale form")};fail()} catch(_:CatalogFailure) {}
        s.logout()
        try {s.withBackendCredential(s.state.value.generation) {fail("logged out")};fail()} catch(_:CatalogFailure) {}
    }

    @Test fun readDoesNotHoldLogoutLockAndCannotPublishAcrossNewLogin(): Unit=runBlocking {
        val s=session();s.login("fixture".toCharArray())
        val started=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val result=async {runCatching {s.readAuthorized {started.complete(Unit);release.await();"private-report"}}}
        started.await()
        withTimeout(1000) {s.logout()}
        s.login("fixture".toCharArray());release.complete(Unit)
        assertTrue(result.await().exceptionOrNull() is CatalogFailure)
    }
    @Test fun cancelledReadCannotReturnAndReleasesNoCommandAuthority(): Unit=runBlocking {
        val s=session();s.login("fixture".toCharArray())
        val started=CompletableDeferred<Unit>();var published=false
        val reader=launch {s.readAuthorized {started.complete(Unit);awaitCancellation()};published=true}
        started.await();reader.cancelAndJoin();assertFalse(published)
        withTimeout(1000) {s.authorized {assertTrue(s.state.value.active)};s.logout()}
    }
    @Test fun waitingReadAdmissionIsCancellableAndCannotRunItsBody(): Unit=runBlocking {
        val s=session();s.login("fixture".toCharArray())
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var reads=0
        val write=launch {s.authorized {entered.complete(Unit);release.await()}}
        entered.await()
        val reader=launch(start=CoroutineStart.UNDISPATCHED) {s.readAuthorized {reads++}}
        reader.cancelAndJoin();release.complete(Unit);write.join();assertEquals(0,reads)
    }

    @Test fun logoutCancelsRemoteOperationAndWipesItsCredentialWithoutWaiting(): Unit=runBlocking {
        val s=session();s.login("fixture".toCharArray());val generation=s.state.value.generation
        val entered=CompletableDeferred<Unit>();var copy:CharArray?=null;var published=false
        val remote=launch {s.withBackendCredential(generation) {p->copy=p;entered.complete(Unit);awaitCancellation()};published=true}
        entered.await();withTimeout(1000) {s.logout();remote.join()}
        assertFalse(published);assertTrue(copy!!.all {it=='\u0000'})
        s.login("fixture".toCharArray())
        try {s.remoteAuthorized(generation) {fail("stale command")};fail()} catch(_:CatalogFailure) {}
        s.remoteAuthorized(s.state.value.generation) {assertTrue(s.state.value.active)}
    }
    @Test fun newLoginAlsoRevokesOldRemoteWorkAndCancellationDoesNotAffectOtherCommands(): Unit=runBlocking {
        val s=session();s.login("fixture".toCharArray());val old=s.state.value.generation
        val entered=CompletableDeferred<Unit>()
        val remote=launch {s.remoteAuthorized(old) {entered.complete(Unit);awaitCancellation()}}
        entered.await();withTimeout(1000) {s.login("fixture".toCharArray());remote.join()}
        assertTrue(remote.isCancelled)
        val next=s.state.value.generation
        val cancelled=launch {s.remoteAuthorized(next) {awaitCancellation()}}
        yield();cancelled.cancelAndJoin()
        withTimeout(1000) {s.authorized {assertEquals(next,s.state.value.generation)};s.logout()}
    }

    @Test fun lateUncooperativeRemoteResultCannotReviveAfterLogoutAndLogin(): Unit=runBlocking {
        val s=session();s.login("fixture".toCharArray());val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        var copy:CharArray?=null;var published=false
        val remote=launch {s.withBackendCredential(s.state.value.generation) {p->
            copy=p;entered.complete(Unit);withContext(NonCancellable) {release.await()};"late-response"
        };published=true}
        entered.await();withTimeout(1000) {s.logout()};assertTrue(copy!!.all {it=='\u0000'})
        s.login("fixture".toCharArray());release.complete(Unit);remote.join()
        assertTrue(remote.isCancelled);assertFalse(published)
    }

}

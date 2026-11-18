package com.mendelev.mpos

import com.mendelev.mpos.backend.*
import com.mendelev.mpos.telegram.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okio.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class HttpCancellationTest {
    private val settings=BackendSettings(url="https://fixture.example.org",deviceKey="fixture-only-key")
    private val telegram=TelegramSettings(enabled=true,botToken="123456:"+"A".repeat(32),chatId="-1001234567890")
    private class SlowResponse : AutoCloseable {
        val entered=CompletableDeferred<Unit>();val cancelled=CompletableDeferred<Unit>();val closed=CompletableDeferred<Unit>()
        val calls=AtomicInteger();val pipe=Pipe(4096)
        val client=OkHttpClient.Builder().eventListener(object:EventListener() {
            override fun canceled(call:Call) {runCatching {pipe.sink.close()};cancelled.complete(Unit)}
        }).addInterceptor {chain->
            calls.incrementAndGet()
            val source=object:ForwardingSource(pipe.source) {override fun close() {closed.complete(Unit);super.close()}}.buffer()
            entered.complete(Unit)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(object:ResponseBody() {override fun contentType()="application/json".toMediaType();override fun contentLength()=-1L;override fun source()=source}).build()
        }.build()
        override fun close() {runCatching {pipe.sink.close()};runCatching {pipe.source.close()};client.dispatcher.executorService.shutdownNow();client.connectionPool.evictAll()}
    }
    @Test fun backendCancellationClosesBodyAndNeverReturnsSuccessOrRetries(): Unit=runBlocking {
        SlowResponse().use {f->
            var success=false
            val job=launch {BackendHttp(f.client).json(settings,"/mutation","POST",org.json.JSONObject());success=true}
            withTimeout(5000) {f.entered.await()}
            withTimeout(1000) {job.cancelAndJoin();f.cancelled.await();f.closed.await()}
            assertFalse(success);assertEquals(1,f.calls.get())
        }
    }
    @Test fun telegramCancellationAfterSendingRemainsUnknownAcrossDispatcherReopen(): Unit=runBlocking {
        SlowResponse().use {f->
            val states=mutableMapOf<String,String>()
            val journal=object:TelegramDeliveryJournal {override fun state(key:String)=states[key];override fun put(key:String,state:String) {states[key]=state}}
            val transport=TelegramHttpTransport(f.client)
            val delivery=TelegramDelivery(journal,transport)
            val job=launch {delivery.send("shift",telegram) {TelegramMessage("fixture")}}
            withTimeout(5000) {f.entered.await()}
            withTimeout(1000) {job.cancelAndJoin();f.cancelled.await();f.closed.await()}
            assertEquals("unknown",states["shift"])
            assertTrue(TelegramDelivery(journal,transport).send("shift",telegram) {error("no auto retry")}.skipped)
            assertEquals(1,f.calls.get())
        }
    }
    @Test fun cancellingBeforeHeadersReleasesCallWithoutWaitingForTimeout(): Unit=runBlocking {
        val entered=CompletableDeferred<Unit>();val cancelled=CompletableDeferred<Unit>();val release=CountDownLatch(1)
        val calls=AtomicInteger()
        val client=OkHttpClient.Builder().eventListener(object:EventListener() {override fun canceled(call:Call) {cancelled.complete(Unit);release.countDown()}})
            .addInterceptor {calls.incrementAndGet();entered.complete(Unit);check(release.await(5,TimeUnit.SECONDS));throw IOException("fixture")}.build()
        try {
            val job=launch {BackendHttp(client).check(settings)}
            withTimeout(5000) {entered.await()}
            withTimeout(1000) {job.cancelAndJoin();cancelled.await()}
            assertEquals(1,calls.get())
        } finally {release.countDown();client.dispatcher.executorService.shutdownNow();client.connectionPool.evictAll()}
    }
    @Test fun cancelledCallerDoesNotEnqueueNewRequest(): Unit=runBlocking {
        val calls=AtomicInteger()
        val client=OkHttpClient.Builder().addInterceptor {calls.incrementAndGet();error("must not enqueue")}.build()
        try {
            val job=launch {
                currentCoroutineContext().cancel()
                try {BackendHttp(client).json(settings,"/mutation","POST",org.json.JSONObject());fail()} catch(_:CancellationException) {}
            }
            job.join();assertEquals(0,calls.get())
        } finally {client.dispatcher.executorService.shutdownNow();client.connectionPool.evictAll()}
    }
    @Test fun logoutCancelsAnAlreadyAdmittedRemoteWriteWithoutProjectingAcknowledgement(): Unit=runBlocking {
        SlowResponse().use {f->
            val session=com.mendelev.mpos.core.access.AdminSession(com.mendelev.mpos.core.access.PasswordVerifier {true})
            session.login("fixture".toCharArray());var removed=false
            val service=OnlineOrderDeletion(OnlineOrderTransport(BackendHttp(f.client)),session)
            val job=launch {service.delete(settings,"order-1",session.state.value.generation,after={removed=true})}
            withTimeout(5000) {f.entered.await()}
            // The request reached the server: cancellation cannot prove that it did not commit there.
            withTimeout(1000) {session.logout();job.join();f.cancelled.await();f.closed.await()}
            assertTrue(job.isCancelled);assertFalse(removed);assertEquals(1,f.calls.get())
            session.login("fixture".toCharArray())
            assertFalse(removed);assertEquals(1,f.calls.get())
        }
    }
    @Test fun logoutCancelsCredentialBoundHttpAndWipesCopy(): Unit=runBlocking {
        SlowResponse().use {f->
            val session=com.mendelev.mpos.core.access.AdminSession(com.mendelev.mpos.core.access.PasswordVerifier {true})
            session.login("fixture".toCharArray());var copy:CharArray?=null;var success=false
            val job=launch {session.withBackendCredential(session.state.value.generation) {p->
                copy=p;BackendHttp(f.client).json(settings,"/adjustment","POST",org.json.JSONObject().put("requestId","stable-fixture").put("adminPassword",p.concatToString()))
                success=true
            }}
            withTimeout(5000) {f.entered.await()}
            withTimeout(1000) {session.logout();job.join();f.cancelled.await()}
            assertFalse(success);assertTrue(copy!!.all {it=='\u0000'});assertEquals(1,f.calls.get())
        }
    }

}

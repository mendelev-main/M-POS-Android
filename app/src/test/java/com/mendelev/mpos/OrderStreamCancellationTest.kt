package com.mendelev.mpos

import com.mendelev.mpos.backend.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class OrderStreamCancellationTest {
    @Test fun leavingForegroundCancelsActiveSseCallAndStopsDelivery()=runBlocking {
        val pipe=Pipe(4096);val received=CompletableDeferred<Unit>();val cancelled=CompletableDeferred<Unit>();val count=AtomicInteger()
        val client=OkHttpClient.Builder().eventListener(object: EventListener() {
            override fun canceled(call: Call) {pipe.sink.close();cancelled.complete(Unit)}
        }).addInterceptor {chain->Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
            .header("Content-Type","text/event-stream").body(object: ResponseBody() {
                private val stream=pipe.source.buffer()
                override fun contentType()="text/event-stream".toMediaType()
                override fun contentLength()=-1L
                override fun source()=stream
            }).build()}.build()
        try {
            val job=launch(Dispatchers.IO) {OrderStream(client).read(BackendSettings(url="https://example.org",deviceKey="fixture-only-key")) {count.incrementAndGet();received.complete(Unit)}}
            val sink=pipe.sink.buffer();sink.writeUtf8("event: ready\ndata: {}\n\n").flush()
            withTimeout(5000) {received.await()};job.cancelAndJoin();withTimeout(5000) {cancelled.await()}
            assertEquals(1,count.get())
        } finally {runCatching {pipe.sink.close()};runCatching {pipe.source.close()};client.dispatcher.executorService.shutdownNow();client.connectionPool.evictAll()}
    }
    @Test fun slowConsumerReceivesAllEventsInOrderWithBoundedReadAhead(): Unit=runBlocking {
        val received=mutableListOf<String>();val first=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val frame=60_000;val bytes=AtomicInteger();val raw=(0 until 20).joinToString("") {"event: ready\nid: $it\ndata: "+"x".repeat(frame)+"\n\n"}
        val client=OkHttpClient.Builder().addInterceptor {chain->
            val source=object:ForwardingSource(Buffer().writeUtf8(raw)) {
                override fun read(sink:Buffer,byteCount:Long):Long=super.read(sink,byteCount).also {if(it>0) bytes.addAndGet(it.toInt())}
            }.buffer()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture").header("Content-Type","text/event-stream")
                .body(object:ResponseBody() {override fun contentType()="text/event-stream".toMediaType();override fun contentLength()=-1L;override fun source()=source}).build()
        }.build()
        try {
            val job=launch {OrderStream(client).read(BackendSettings(url="https://example.org",deviceKey="fixture-only-key")) {
                received+=it.id!!;if(received.size==1) {first.complete(Unit);release.await()}
            }}
            withTimeout(5000) {first.await()};delay(100)
            assertTrue("bounded parser/channel must stop reading",bytes.get()<frame*8)
            release.complete(Unit);withTimeout(5000) {job.join()}
            assertEquals((0 until 20).map {it.toString()},received)
        } finally {client.dispatcher.executorService.shutdownNow();client.connectionPool.evictAll()}
    }
    @Test fun consumerFailureStopsQueuedEventsAndClosesResponse(): Unit=runBlocking {
        val closed=AtomicInteger();var received=0
        val client=OkHttpClient.Builder().addInterceptor {chain->
            val source=object:ForwardingSource(Buffer().writeUtf8((0 until 20).joinToString("") {"event: ready\ndata: {}\n\n"})) {
                override fun close() {closed.incrementAndGet();super.close()}
            }.buffer()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture").header("Content-Type","text/event-stream")
                .body(object:ResponseBody() {override fun contentType()="text/event-stream".toMediaType();override fun contentLength()=-1L;override fun source()=source}).build()
        }.build()
        try {
            try {OrderStream(client).read(BackendSettings(url="https://example.org",deviceKey="fixture-only-key")) {received++;error("consumer")};fail()}
            catch(e:IllegalStateException) {assertEquals("consumer",e.message)}
            assertEquals(1,received);assertTrue(closed.get()>0)
        } finally {client.dispatcher.executorService.shutdownNow();client.connectionPool.evictAll()}
    }

    @Test fun producerFailureDrainsEarlierFramesBeforeReportingReconnect(): Unit=runBlocking {
        val first=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();val received=mutableListOf<String>()
        val frames=(0 until 3).joinToString("") {"event: ready\nid: $it\ndata: {}\n\n"}
        val client=OkHttpClient.Builder().addInterceptor {chain->Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
            .message("fixture").header("Content-Type","text/event-stream").body((frames+"x".repeat(65_537)).toResponseBody("text/event-stream".toMediaType())).build()}.build()
        try {
            val result=async {runCatching {OrderStream(client).read(BackendSettings(url="https://example.org",deviceKey="fixture-only-key")) {
                received+=it.id!!;if(received.size==1) {first.complete(Unit);release.await()}
            }}}
            withTimeout(5000) {first.await()};delay(100);release.complete(Unit)
            assertTrue(withTimeout(5000) {result.await()}.exceptionOrNull() is BackendFailure)
            assertEquals(listOf("0","1","2"),received)
        } finally {client.dispatcher.executorService.shutdownNow();client.connectionPool.evictAll()}
    }

}

package com.mendelev.mpos.backend

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.*
import java.util.concurrent.TimeUnit

/** Ordered bounded handoff; the consumer may suspend without blocking an OkHttp callback thread. */
class OrderStream(private val client: OkHttpClient=OkHttpClient()) {
    suspend fun read(input: BackendSettings,receive: suspend (ServerEvent)->Unit) {
        val s=input.validated()
        channelFlow {
            val call=client.newBuilder().callTimeout(0,TimeUnit.SECONDS).connectTimeout(10,TimeUnit.SECONDS).readTimeout(45,TimeUnit.SECONDS)
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
                .newCall(Request.Builder().url(s.url+s.eventsPath).header("X-Device-Key",s.deviceKey).header("Accept","text/event-stream").header("Cache-Control","no-store").build())
            // This child cancels a blocking socket read even when its producer is inside execute/read.
            val closer=launch(start=CoroutineStart.UNDISPATCHED) {
                try {awaitCancellation()} finally {call.cancel()}
            }
            try {
                withContext(Dispatchers.IO) {
                    call.execute().use {r->
                        if(!r.isSuccessful) throw BackendFailure("Канал заказов: HTTP ${r.code}",r.code)
                        require(r.header("Content-Type")?.substringBefore(';')?.trim()=="text/event-stream")
                        val body=r.body ?: error("empty")
                        for(event in OrderEvents.events(body.charStream())) {ensureActive();send(event)}
                    }
                }
            } catch(e:CancellationException) {throw e}
            catch(e:Exception) {
                currentCoroutineContext().ensureActive()
                // Preserve valid frames queued before a failed read; propagate the error after draining.
                close(if(e is BackendFailure) e else BackendFailure("Канал заказов прерван или содержит некорректные данные"))
            } finally {closer.cancel();call.cancel()}
        }.buffer(2).collect {currentCoroutineContext().ensureActive();receive(it)}
    }
}

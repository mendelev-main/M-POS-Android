package com.mendelev.mpos.core.network

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Consumes and closes the response before resuming. No response/socket escapes cancellation ownership. */
internal suspend fun <T> Call.consumeResponse(read: (Response)->T): T = suspendCancellableCoroutine {continuation->
    continuation.invokeOnCancellation {cancel()}
    if(!continuation.isActive) return@suspendCancellableCoroutine
    enqueue(object: Callback {
        override fun onFailure(call: Call,e: IOException) {
            if(continuation.isActive) continuation.resumeWithException(e)
        }
        override fun onResponse(call: Call,response: Response) {
            try {
                val result=response.use {r->
                    if(!continuation.isActive) return
                    read(r)
                }
                if(continuation.isActive) continuation.resume(result)
            } catch(e:Exception) {if(continuation.isActive) continuation.resumeWithException(e)}
        }
    })
}

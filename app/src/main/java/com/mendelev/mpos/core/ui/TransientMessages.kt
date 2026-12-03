package com.mendelev.mpos.core.ui

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TransientNotice(val message: String,val isError: Boolean)

/** One current operation result. A new result replaces the old one and restarts the timer. */
class TransientMessages(private val scope: CoroutineScope) {
    companion object {
        const val ENTER_MS=200
        const val EXIT_MS=240
        const val DURATION_MS=1500L
        const val VISIBLE_MS=DURATION_MS-EXIT_MS
    }
    private val mutable=MutableStateFlow<TransientNotice?>(null)
    val state=mutable.asStateFlow()
    private var expiry: Job?=null
    fun show(message: String,isError: Boolean=false) {
        expiry?.cancel()
        mutable.value=TransientNotice(message,isError)
        expiry=scope.launch {delay(VISIBLE_MS);mutable.value=null}
    }
    fun clear() {expiry?.cancel();expiry=null;mutable.value=null}
}

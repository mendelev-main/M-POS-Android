package com.mendelev.mpos.smartx

import org.json.JSONObject
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal data class SmartXOpenExchange(
    val operation: String,
    val request: String,
    val http: Int? = null,
    val response: String? = null
)

/** Captures only the HTTP exchanges inside one explicitly scoped shift opening. */
internal class SmartXOpenTrace(
    private val active: () -> Boolean,
    private val publish: (SmartXOpenExchange, Boolean) -> Unit
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SmartXOpenTrace>

    fun begin(operation: String, request: JSONObject): SmartXOpenExchange? {
        if (!active() || operation !in setOf("OTHER_INFO", "AUTH", "OPEN_SHIFT")) return null
        return SmartXOpenExchange(operation, smartXDiagnosticResponse(request)).also { publish(it, false) }
    }

    fun finish(entry: SmartXOpenExchange, http: Int, response: JSONObject?) {
        if (!active()) return
        val safeResponse = response?.let { runCatching { smartXDiagnosticResponse(it) }.getOrNull() }
        publish(entry.copy(http = http, response = safeResponse), true)
    }
}

package com.mendelev.mpos.core.operations

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Process-wide boundary. Room handles durable rollback if Android terminates the process. */
object InstallationGate {
    private val mutex=Mutex()
    private var installing: String?=null
    suspend fun <T> write(block: suspend () -> T): T=mutex.withLock {
        check(installing==null) {"Установка обновления уже начата. Повторите действие после её завершения"}
        block()
    }
    internal data class Timing(val waitNanos: Long,val heldNanos: Long)
    /** Optional measurement preserves write's admission/cancellation semantics and emits after unlock. */
    internal suspend fun <T> measuredWrite(observe: (Timing)->Unit,block: suspend ()->T): T {
        val start=System.nanoTime();var admitted:Long?=null;var held=0L
        try {return write {
            admitted=System.nanoTime()
            try {block()} finally {held=System.nanoTime()-admitted!!}
        }} finally {
            val wait=(admitted ?: System.nanoTime())-start
            runCatching {observe(Timing(wait,held))}
        }
    }
    suspend fun <T> prepare(owner: String,block: suspend () -> T): T=mutex.withLock {
        check(installing==null) {"Установка уже запущена"}
        require(owner.isNotBlank())
        block().also {installing=owner}
    }
    suspend fun release(owner: String)=mutex.withLock {if(installing==owner) installing=null}
}

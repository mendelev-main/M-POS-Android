package com.mendelev.mpos.core.access

import com.mendelev.mpos.domain.catalog.CatalogFailure
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

fun interface PasswordVerifier { fun matches(password: CharArray): Boolean }

/** Salt and slow verifier are public APK material; this is not a device-specific secret. */
class EmbeddedPasswordVerifier(private val salt: String=SALT,private val expected: String=EXPECTED) : PasswordVerifier {
    override fun matches(password: CharArray): Boolean {
        if(password.isEmpty() || password.size>128) return false
        val spec=PBEKeySpec(password,hex(salt),600_000,256)
        return try {
            val actual=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            try { MessageDigest.isEqual(actual,hex(expected)) } finally { actual.fill(0) }
        } finally { spec.clearPassword() }
    }
    private fun hex(value: String)=value.chunked(2).map {it.toInt(16).toByte()}.toByteArray()
    private companion object {
        const val SALT="83a9fb4a264daaa9a401670968f3405c"
        const val EXPECTED="24e92300f5b326d61813f48ab3b7c40b57c406672880c8324b2caa4d642b6e4c"
    }
}

data class AdminState(val active: Boolean=false,val generation: Long=0)

/** Process-memory only: never SavedState/Room/preferences. Background and recreation preserve it. */
class AdminSession(private val verifier: PasswordVerifier=EmbeddedPasswordVerifier(),
    private val monotonicMillis: ()->Long={System.nanoTime()/1_000_000}) {
    private val mutex=Mutex()
    private val mutable=MutableStateFlow(AdminState())
    val state=mutable.asStateFlow()
    private var failures=0
    private var blockedUntil=0L
    private var backendCredential: CharArray?=null
    // Identity key: wiping a credential must never change the registry entry hash.
    private class RemoteOperation(val job: Job,val credential: CharArray?)
    private val remoteOperations=mutableSetOf<RemoteOperation>()
    /** Called with mutex held; network cancellation never waits for the response or this mutex. */
    private fun revokeRemote() {
        remoteOperations.forEach {it.credential?.fill('\u0000');it.job.cancel(CancellationException("Administrative session ended"))}
        remoteOperations.clear()
    }
    suspend fun login(password: CharArray): Boolean {
        try {
            // Serialize verification as well: concurrent attempts cannot evade the attempt limit.
            return mutex.withLock {
                if(monotonicMillis()<blockedUntil) throw CatalogFailure("access","Слишком много попыток. Повторите вход через 30 секунд")
                val valid=withContext(Dispatchers.Default) {verifier.matches(password)}
                if(valid) {revokeRemote();backendCredential?.fill('\u0000');backendCredential=password.copyOf();failures=0;blockedUntil=0;mutable.value=AdminState(true,mutable.value.generation+1)}
                else if(++failures>=5) {failures=0;blockedUntil=monotonicMillis()+30_000}
                valid
            }
        } finally {password.fill('\u0000')}
    }
    suspend fun logout()=mutex.withLock {revokeRemote();backendCredential?.fill('\u0000');backendCredential=null;mutable.value=AdminState(false,mutable.value.generation+1)}
    /** Short locked copy; the caller wipes the returned value after encryption. */
    internal suspend fun copyBackupCredential(expected: AdminAuthorization): CharArray = authorized(expected) {
        backendCredential?.copyOf() ?: throw CatalogFailure("access","Войдите в администрирование заново")
    }
    /** A remote write may already have committed when revoked. Never automatically retry it. */
    internal suspend fun <T> remoteAuthorized(generation: Long,block: suspend ()->T): T =
        remote(generation,false) {block()}

    /** The operation owns a short-lived copy. Logout wipes it and cancels its HTTP call. */
    internal suspend fun <T> withBackendCredential(generation: Long,block: suspend (CharArray)->T): T =
        remote(generation,true) {block(it!!)}

    private suspend fun <T> remote(generation: Long,credential: Boolean,block: suspend (CharArray?)->T): T=coroutineScope {
        val permit=AdminAuthorization(this@AdminSession,generation)
        val operation=authorized(permit) {
            currentCoroutineContext().ensureActive()
            val copy=if(credential) backendCredential?.copyOf() ?: throw CatalogFailure("access","Войдите в администрирование заново") else null
            RemoteOperation(currentCoroutineContext()[Job]!!,copy).also {remoteOperations.add(it)}
        }
        try {
            ensureActive()
            val result=block(operation.credential)
            ensureActive()
            authorized(permit) {result}
        } finally {
            operation.credential?.fill('\u0000')
            withContext(NonCancellable) {mutex.withLock {remoteOperations.remove(operation)}}
        }
    }
    /** Read-only work cannot commit or publish effects. Logout need not wait for its computation. */
    internal suspend fun <T> readAuthorized(expected: AdminAuthorization?=null,block: suspend ()->T): T {
        val permit=authorized(expected) {AdminAuthorization(this,mutable.value.generation)}
        val result=withContext(permit) {block()}
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        return authorized(permit) {result}
    }
    /** A command admitted before logout finishes before logout; logout winning the lock refuses it. */
    suspend fun <T> authorized(expected: AdminAuthorization?=null,block: suspend ()->T): T=mutex.withLock {
        if(expected!=null && (expected.session!==this || expected.generation!=mutable.value.generation)) throw CatalogFailure("access","Сессия этой формы завершена. Откройте форму заново")
        if(!mutable.value.active) throw CatalogFailure("access","Откройте сессию администрирования в Настройках")
        block()
    }
}

object Administration {
    // Replaced only by the instrumentation test adapter; default is locked in every APK variant.
    internal var session=AdminSession()
}

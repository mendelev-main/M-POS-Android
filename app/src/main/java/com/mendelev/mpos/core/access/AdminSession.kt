package com.mendelev.mpos.core.access

import com.mendelev.mpos.domain.catalog.CatalogFailure
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

data class AdminState(val active: Boolean=false,val generation: Long=0,val access: AdminAccess=AdminAccess.FULL,
    val expiresAtMillis: Long?=null,val remainingMinutes: Int?=null)

/** Process-memory only: never SavedState/Room/preferences. Background and recreation preserve it. */
class AdminSession(private val verifier: PasswordVerifier=EmbeddedPasswordVerifier(),
    private val monotonicMillis: ()->Long={System.nanoTime()/1_000_000}) {
    private val mutex=Mutex()
    private val mutable=MutableStateFlow(AdminState())
    val state=mutable.asStateFlow()
    private var failures=0
    private var blockedUntil=0L
    private var backendCredential: CharArray?=null
    private val random=java.security.SecureRandom()
    private data class Code(val nonce:String,val binding:String,val salt:ByteArray,val hash:ByteArray,val expires:Long) {
        fun wipe() {salt.fill(0);hash.fill(0)}
        override fun toString()="TemporaryCode(REDACTED)"
    }
    private var code:Code?=null
    private var pendingCode:String?=null
    private var lastCodeRequest:Long?=null
    private var expiryJob:Job?=null
    fun allows(capability:AdminCapability=AdminCapability.GENERAL):Boolean {
        val s=mutable.value
        return s.permits(capability) && (s.expiresAtMillis?.let {monotonicMillis()<it} ?: true)
    }
    internal fun current(generation:Long)=mutable.value.generation==generation && allows()
    fun requireCapability(capability:AdminCapability) {
        if(!allows(capability)) throw CatalogFailure("access","Раздел или действие недоступны для этой сессии администратора")
    }
    private fun clearCode() {code?.wipe();code=null;pendingCode=null}
    private fun closeSession() {
        expiryJob?.cancel();expiryJob=null;clearCode();revokeRemote();backendCredential?.fill('\u0000');backendCredential=null
        mutable.value=AdminState(false,mutable.value.generation+1)
    }
    private fun expireLocked() {
        val s=mutable.value
        if(s.active && s.expiresAtMillis!=null) {
            val remaining=s.expiresAtMillis-monotonicMillis()
            if(remaining<=0) closeSession()
            else {
                val minutes=((remaining+59_999)/60_000).toInt()
                if(minutes!=s.remainingMinutes) mutable.value=s.copy(remainingMinutes=minutes)
            }
        }
    }
    suspend fun refreshExpiration()=mutex.withLock {expireLocked()}
    private fun requireAttempt() {if(monotonicMillis()<blockedUntil) throw CatalogFailure("access","Слишком много попыток. Повторите вход через 30 секунд")}
    private fun failedAttempt() {if(++failures>=5) {failures=0;blockedUntil=monotonicMillis()+30_000;clearCode()}}
    private fun digest(salt:ByteArray,value:CharArray):ByteArray {
        val bytes=ByteArray(value.size) {value[it].code.toByte()}
        return try {MessageDigest.getInstance("SHA-256").apply {update(salt)}.digest(bytes)} finally {bytes.fill(0)}
    }
    /** No owner payload is persisted. A failed/uncertain/cancelled delivery never activates a code. */
    internal suspend fun requestTemporaryCode(binding:String,send:suspend (CharArray)->Unit) {
        val digits=CharArray(4)
        val challenge=mutex.withLock {
            expireLocked()
            if(mutable.value.active) throw CatalogFailure("access","Сначала закройте текущую сессию администратора")
            val now=monotonicMillis()
            if(pendingCode!=null || lastCodeRequest?.let {now-it<60_000}==true) throw CatalogFailure("access","Новый код можно запросить через минуту")
            clearCode();lastCodeRequest=now
            var number=random.nextInt(10_000)
            for(i in 3 downTo 0) {digits[i]=('0'.code+number%10).toChar();number/=10}
            val salt=ByteArray(32).also(random::nextBytes)
            Code(java.util.UUID.randomUUID().toString(),binding,salt,digest(salt,digits),now+5*60_000).also {pendingCode=it.nonce}
        }
        var accepted=false
        try {
            send(digits)
            currentCoroutineContext().ensureActive()
            mutex.withLock {
                if(pendingCode!=challenge.nonce || mutable.value.active || monotonicMillis()>=challenge.expires)
                    throw CatalogFailure("access","Запрос кода устарел. Запросите новый код")
                code=challenge;pendingCode=null;accepted=true
            }
        } finally {
            digits.fill('\u0000')
            withContext(NonCancellable) {mutex.withLock {if(pendingCode==challenge.nonce) pendingCode=null;if(!accepted) challenge.wipe()}}
        }
    }
    internal suspend fun loginTemporary(password:CharArray,binding:String):Boolean {
        try {return mutex.withLock {
            expireLocked();requireAttempt()
            val saved=code
            if(saved!=null && (monotonicMillis()>=saved.expires || saved.binding!=binding)) clearCode()
            val active=code
            val valid=active!=null && password.size==4 && password.all {it in '0'..'9'} &&
                digest(active.salt,password).let {hash->try {MessageDigest.isEqual(hash,active.hash)} finally {hash.fill(0)}}
            if(!valid) {failedAttempt();return@withLock false}
            closeSession();failures=0;blockedUntil=0
            mutable.value=AdminState(true,mutable.value.generation+1,AdminAccess.TEMPORARY,monotonicMillis()+30*60_000,30)
            expiryJob=CoroutineScope(SupervisorJob()+Dispatchers.Default).launch {
                while(isActive) {delay(1000);refreshExpiration();if(!allows()) break}
            }
            true
        }} finally {password.fill('\u0000')}
    }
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
                expireLocked();requireAttempt()
                val valid=withContext(Dispatchers.Default) {verifier.matches(password)}
                if(valid) {expiryJob?.cancel();expiryJob=null;clearCode();revokeRemote();backendCredential?.fill('\u0000');backendCredential=password.copyOf();failures=0;blockedUntil=0;mutable.value=AdminState(true,mutable.value.generation+1)}
                else failedAttempt()
                valid
            }
        } finally {password.fill('\u0000')}
    }
    suspend fun logout()=mutex.withLock {closeSession()}
    /** Short locked copy; the caller wipes the returned value after encryption. */
    internal suspend fun copyBackupCredential(expected: AdminAuthorization, entered: CharArray?=null): CharArray = authorized(expected,AdminCapability.BACKUP) {
        if(entered==null) return@authorized backendCredential?.copyOf()
            ?: throw CatalogFailure("access","Введите пароль администратора для шифрования копии")
        requireAttempt()
        if(!withContext(Dispatchers.Default) {verifier.matches(entered)}) {
            failedAttempt()
            throw CatalogFailure("access","Неверный пароль администратора")
        }
        requireCapability(AdminCapability.BACKUP)
        failures=0
        entered.copyOf()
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
    internal suspend fun <T> readAuthorized(expected: AdminAuthorization?=null,capability:AdminCapability=AdminCapability.GENERAL,block: suspend ()->T): T {
        val permit=authorized(expected,capability) {AdminAuthorization(this,mutable.value.generation)}
        val result=withContext(permit) {block()}
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        return authorized(permit,capability) {result}
    }
    /** A command admitted before logout finishes before logout; logout winning the lock refuses it. */
    suspend fun <T> authorized(expected: AdminAuthorization?=null,capability:AdminCapability=AdminCapability.GENERAL,block: suspend ()->T): T=mutex.withLock {
        expireLocked()
        if(expected!=null && (expected.session!==this || expected.generation!=mutable.value.generation)) throw CatalogFailure("access","Сессия этой формы завершена. Откройте форму заново")
        if(!mutable.value.active) throw CatalogFailure("access","Откройте сессию администрирования в Настройках")
        requireCapability(capability)
        block()
    }
}

object Administration {
    // Replaced only by the instrumentation test adapter; default is locked in every APK variant.
    internal var session=AdminSession(monotonicMillis={android.os.SystemClock.elapsedRealtime()})
}

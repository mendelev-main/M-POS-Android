package com.mendelev.mpos.data.backup

import android.content.Context
import com.mendelev.mpos.core.access.*
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.data.local.CatalogDatabase
import com.mendelev.mpos.data.media.ProductPhotoStore
import com.mendelev.mpos.data.media.PhotoPinOwner
import com.mendelev.mpos.data.media.PhotoPinKind
import com.mendelev.mpos.domain.backup.NativeBackupFiles
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File

/** Opt-in, monotonic, aggregate diagnostics only. No paths, IDs, payloads, credentials or retained history. */
internal data class NativeCaptureMetrics(val gateWaitNanos: Long,val gateHeldNanos: Long,
    val authorityWaitNanos: Long,val roomWaitNanos: Long,val cloneNanos: Long,val photosNanos: Long,
    val validationNanos: Long,val rows: Long,val databaseBytes: Long,val photoBytes: Long,val photoCount: Int,
    val outcome: String)
internal class NativeCaptureTrace {
    private var phaseAt=0L
    var authorityWait=0L;var roomWait=0L;var clone=0L;var photos=0L;var validation=0L
    var rows=0L;var databaseBytes=0L;var photoBytes=0L;var photoCount=0
    private var requested=0L
    fun requestRoom() {requested=System.nanoTime()}
    fun enteredRoom() {val now=System.nanoTime();roomWait=now-requested;phaseAt=now}
    fun cloned(count: Long,bytes: Long) {val now=System.nanoTime();clone=now-phaseAt;phaseAt=now;rows=count;databaseBytes=bytes}
    fun copied(count: Int,bytes: Long) {val now=System.nanoTime();photos=now-phaseAt;phaseAt=now;photoCount=count;photoBytes=bytes}
    fun validated() {validation=System.nanoTime()-phaseAt}
}

/** Short coherent DB/pin barrier, then guarded detached photo work. Activation retains its own atomic path. */
internal object NativeSnapshotCapture {
    // Waiting for a slot never holds gate/session/Room or creates a pin.
    private val workers=Semaphore(2)
    suspend fun capture(db:CatalogDatabase,photos:ProductPhotoStore,directory:File,context:Context?,
        permit:AdminAuthorization,purpose:PhotoPinKind?=null,checkpoint:suspend (String)->Unit={},
        additionalGuard:()->Unit={},observe:((NativeCaptureMetrics)->Unit)?=null):NativeBackupFiles {
        val dataset=context?.let {com.mendelev.mpos.data.recovery.AppDataset.paths(it).id}
        val owner=if(purpose==null) PhotoPinOwner.direct() else PhotoPinOwner(dataset ?: "legacy",
            com.mendelev.mpos.data.recovery.AppDataset.runtime.processId,purpose,directory.parentFile!!.name.removePrefix(".stage-"))
        val coroutine=currentCoroutineContext()
        fun guard() {
            coroutine.ensureActive()
            if(permit.session!==Administration.session) throw com.mendelev.mpos.domain.catalog.CatalogFailure("access","Сессия завершена")
            permit.requireCurrent()
            if(context!=null) check(com.mendelev.mpos.data.recovery.AppDataset.runtime.blocking.value==null &&
                com.mendelev.mpos.data.recovery.AppDataset.paths(context).id==dataset) {"Рабочие данные изменились. Повторите резервное копирование"}
            additionalGuard()
        }
        val trace=if(observe==null) null else NativeCaptureTrace()
        var pinned:NativeSnapshotDatabase.PinnedSnapshot?=null
        var gateWait=0L;var gateHeld=0L;var outcome="failed"
        try {
            val result=workers.withPermit {
                var primary:Throwable?=null
                try {
                guard()
                suspend fun acquire():Unit {
                    val at=if(trace==null) 0 else System.nanoTime()
                    Administration.session.authorized(permit) {
                        guard();trace?.authorityWait=System.nanoTime()-at;trace?.requestRoom()
                        pinned=NativeSnapshotDatabase.pinSnapshot(db,photos,directory,context,trace,owner)
                    }
                }
                if(observe==null) InstallationGate.write {acquire()} else
                    InstallationGate.measuredWrite({gateWait=it.waitNanos;gateHeld=it.heldNanos}) {acquire()}
                // All source locks are released before this checkpoint or any photo copying/validation.
                guard();checkpoint("detached");guard()
                val files=NativeSnapshotDatabase.copyPinned(checkNotNull(pinned),photos,::guard,trace,checkpoint)
                guard();pinned?.close();pinned=null
                // No large work under this final authority check. A later logout cannot revive the result.
                Administration.session.authorized(permit) {guard();files}
                } catch(e:Throwable) {primary=e;throw e}
                finally {
                    try {pinned?.close()} catch(close:Throwable) {
                        if(primary!=null) primary.addSuppressed(close) else throw close
                    }
                }
            }
            outcome="success";return result
        } catch(e:CancellationException) {outcome="cancelled";throw e}
        finally {
            // Aggregate diagnostics execute only after all source locks, leases and worker slot release.
            if(observe!=null) runCatching {observe(NativeCaptureMetrics(gateWait,gateHeld,trace!!.authorityWait,trace.roomWait,
                trace.clone,trace.photos,trace.validation,trace.rows,trace.databaseBytes,trace.photoBytes,trace.photoCount,outcome))}
        }
    }
}

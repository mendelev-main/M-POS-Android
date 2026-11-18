package com.mendelev.mpos.data.recovery

import java.io.Closeable
import java.io.File
import java.util.UUID

internal enum class StorageOperationKind { EXPORT, RECOVERY }
internal data class StorageOperation(val stage: File, val kind: StorageOperationKind) {
    override fun toString() = "StorageOperation(REDACTED)"
}
internal data class StorageOperationSnapshot(val revision: Long, val operations: List<StorageOperation>) {
    override fun toString() = "StorageOperationSnapshot(revision=$revision,count=${operations.size})"
}
/** Process-local liveness evidence only. Absence, including after restart, NEVER proves abandonment.
 * Registration precedes directory creation; release follows owned cleanup/publication. No filesystem I/O
 * occurs under this monitor. Capture covers stage work after the photo pin has already been released.
 */
internal class StorageOperations(private val limit: Int = 128) {
    private val operations = linkedMapOf<String, StorageOperation>()
    private var revision = 0L
    fun register(stage: File, kind: StorageOperationKind): Closeable {
        val operation = StorageOperation(stage.canonicalFile, kind)
        val token = UUID.randomUUID().toString()
        synchronized(this) {
            check(operations.size < limit) { "Too many storage operations" }
            check(operations.values.none { it.stage == operation.stage }) { "Stage already owned" }
            operations[token] = operation; revision++
        }
        return object : Closeable {
            override fun close() { synchronized(this@StorageOperations) { if (operations.remove(token) != null) revision++ } }
        }
    }
    @Synchronized fun snapshot() = StorageOperationSnapshot(revision, operations.values.toList())
    companion object { val live = StorageOperations() }
}

/** Immutable process selection, read without initializing/repairing AppDataset. */
internal data class StorageProcessObservation(val initialized: Boolean, val dataset: String?, val recoveryBlocked: Boolean)

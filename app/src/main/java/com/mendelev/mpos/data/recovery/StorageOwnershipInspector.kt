package com.mendelev.mpos.data.recovery

import com.mendelev.mpos.data.media.PhotoPinKind
import com.mendelev.mpos.data.media.PhotoPinRegistry
import kotlinx.coroutines.CancellationException
import java.nio.file.Path

enum class StorageOwnerState { LIVE_STAGE, DIRECT_UNPROVEN, UNPROVEN }
data class StorageStageOwner(val stage: String, val liveInProcess: Boolean)
data class StoragePinOwner(val pin: String, val scope: String, val dataset: String, val stage: String?, val photoCount: Int, val state: StorageOwnerState)
/** Liveness observations only. A stable process registry is not an exclusive filesystem/GC barrier. */
data class StorageOwnership(val stages: List<StorageStageOwner>, val pins: List<StoragePinOwner>, val ownersUnchanged: Boolean)

internal class StorageOwnershipInspector(
    private val roots: Map<StorageArea, Path>,
    private val process: StorageProcessObservation,
    private val processId: String,
    private val operations: StorageOperationSnapshot,
    private val check: () -> Unit = {},
) {
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    fun inspect(): ManagedStorageReport {
        var registries = emptyMap<Path, String>()
        val base = ManagedStorageInventory(roots, check = check, onPinRoots = { registries = it }).scan()
        val issues = base.issues.toMutableSet()
        val references = base.references.toMutableSet()
        val live = operations.operations.mapNotNull { operation ->
            val path = operation.stage.toPath()
            val name = path.fileName.toString()
            val id = if (operation.kind == StorageOperationKind.RECOVERY) name.removePrefix(".stage-") else name
            if (!uuid.matches(id)) return@mapNotNull null
            when {
                operation.kind == StorageOperationKind.EXPORT && path.parent == roots[StorageArea.CACHE]?.resolve("native-backup-staging") -> "export-stage/$id"
                operation.kind == StorageOperationKind.RECOVERY && name == ".stage-$id" && path.parent == roots[StorageArea.NO_BACKUP]?.resolve("native-recovery") -> "recovery-stage/$id"
                else -> null // Injected/unknown paths are never guessed or exposed.
            }
        }.toSet()
        val stages = (base.footprints.map { it.key }.filter { it.startsWith("export-stage/") || it.startsWith("recovery-stage/") } + live).toSortedSet()
        live.forEach { references += StorageReference("live-operation", it) }
        if (!process.initialized || process.dataset == null || process.dataset != "legacy" && !uuid.matches(process.dataset)) issues += StorageIssue.PROCESS_UNKNOWN
        else {
            val selected = if (process.dataset == "legacy") "legacy" else "generation/${process.dataset}"
            references += StorageReference("process-selected", selected)
            val disk = base.references.firstOrNull { it.from == "disk-active" || it.from == "disk-default" }?.to
            if (disk != null && disk != selected) issues += StorageIssue.PROCESS_DISK_MISMATCH
        }
        if (process.recoveryBlocked) issues += StorageIssue.RECOVERY_BLOCKED
        val pins = mutableListOf<StoragePinOwner>()
        var reserved = 0
        var allDecoded = base.traversalComplete
        // Each decode is capped by the existing registry at 1MiB/5000 refs. Global reservation is
        // capped at 32 manifests (32MiB worst-case input), including failed attempts, across all roots.
        for ((directory, scope) in registries) {
            check()
            try {
                val observations = PhotoPinRegistry(directory.parent.toFile()).inspectReadOnly(check) {
                    check(++reserved <= 32) { "Pin observation limit" }
                }
                for (pin in observations) {
                    check()
                    val owner = pin.owner
                    val expectedDataset = if (scope.startsWith("generation/")) scope.removePrefix("generation/") else "legacy"
                    if (owner.dataset != expectedDataset) issues += StorageIssue.INVALID_PIN_SCOPE
                    val stage = when (owner.kind) {
                        PhotoPinKind.EXPORT -> "export-stage/${owner.stagingId}"
                        PhotoPinKind.PROTECTION -> "recovery-stage/${owner.stagingId}"
                        PhotoPinKind.DIRECT -> null
                    }
                    val state = when {
                        owner.kind == PhotoPinKind.DIRECT -> StorageOwnerState.DIRECT_UNPROVEN
                        owner.dataset == expectedDataset && owner.process == processId && stage in live -> StorageOwnerState.LIVE_STAGE
                        else -> StorageOwnerState.UNPROVEN
                    }
                    pins += StoragePinOwner(pin.id, scope, owner.dataset, stage, pin.photoCount, state)
                    references += StorageReference("pin/${pin.id}", if (scope.startsWith("generation/")) scope else "legacy")
                    if (stage != null) references += StorageReference("pin/${pin.id}", stage)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                // No exception messages/paths/payloads enter the report. The registry is kept intact.
                check(); allDecoded = false; issues += StorageIssue.PIN_OWNER_UNVERIFIED
                if (reserved > 32) issues += StorageIssue.LIMIT
            }
        }
        val observedScopes = registries.values.toSet()
        val expectedScopes = base.references.filter { it.from.startsWith("pins/") }.map { it.from.removePrefix("pins/") }.toSet()
        if (allDecoded && observedScopes == expectedScopes && pins.all { it.state == StorageOwnerState.LIVE_STAGE }) issues -= StorageIssue.PIN_OWNER_UNVERIFIED
        else if (expectedScopes.isNotEmpty()) issues += StorageIssue.PIN_OWNER_UNVERIFIED
        check()
        return base.copy(references = references.toList(), issues = issues,
            ownership = StorageOwnership(stages.map { StorageStageOwner(it, it in live) }, pins, ownersUnchanged = false))
    }
    companion object {
        internal fun finish(report: ManagedStorageReport, before: StorageOperationSnapshot, after: StorageOperationSnapshot,
            processBefore: StorageProcessObservation, processAfter: StorageProcessObservation): ManagedStorageReport {
            val unchanged = before.revision == after.revision && processBefore == processAfter
            val issues = report.issues.toMutableSet()
            if (!unchanged) issues += StorageIssue.CHANGED
            if (processAfter.recoveryBlocked) issues += StorageIssue.RECOVERY_BLOCKED
            return report.copy(issues = issues, ownership = report.ownership?.copy(ownersUnchanged = unchanged))
        }
    }
}

package com.mendelev.mpos

import com.mendelev.mpos.data.recovery.*
import com.mendelev.mpos.data.media.PhotoPinRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CancellationException

class StorageOwnershipTest {
    private val process = UUID.randomUUID().toString()
    private val selected = StorageProcessObservation(true, "legacy", false)
    private val stage = "00000000-0000-0000-0000-000000000001"
    private fun roots(root: Path) = mapOf(StorageArea.FILES to root.resolve("files"), StorageArea.NO_BACKUP to root.resolve("no_backup"), StorageArea.CACHE to root.resolve("cache"))
    private fun isolated(block: (Path) -> Unit) {
        val root = Files.createTempDirectory("storage-owner-").toRealPath()
        try { block(root) } finally { root.toFile().deleteRecursively() }
    }
    private fun write(root: Path, path: String, text: String) = root.resolve(path).also { Files.createDirectories(it.parent); Files.write(it, text.toByteArray()) }
    private fun pin(root: Path, location: String = "files", kind: String = "export", owner: String = process, dataset: String = "legacy", id: String = UUID.randomUUID().toString()): Path {
        val photo = "00000000-0000-0000-0000-000000000002.jpg"
        val fields = listOf("mpos-photo-pin-v1", id, dataset, owner, kind, stage, photo)
        val digest = MessageDigest.getInstance("SHA-256")
        fields.forEach { digest.update(it.toByteArray()); digest.update(0.toByte()) }
        val checksum = digest.digest().joinToString("") { "%02x".format(it) }
        return write(root, "$location/backup-photo-pins-v1/$id.json", """{"version":1,"pinId":"$id","dataset":"$dataset","processOwner":"$owner","stagingKind":"$kind","stagingId":"$stage","photoIds":["$photo"],"checksum":"$checksum"}""")
    }
    private fun inspect(root: Path, registry: StorageOperations = StorageOperations(), selection: StorageProcessObservation = selected) =
        StorageOwnershipInspector(roots(root), selection, process, registry.snapshot()).inspect()
    private fun snapshot(root: Path) = Files.walk(root).use { paths -> paths.toList().associate { path ->
        root.relativize(path).toString() to (Files.getLastModifiedTime(path).toString() + ":" + if (Files.isRegularFile(path)) path.toFile().readText() else "dir")
    } }

    @Test fun liveStageAndStrictPinMatchWhileObservationDoesNotWriteOrUnlock() = isolated { root ->
        val directory = root.resolve("cache/native-backup-staging/$stage").toFile()
        val registry = StorageOperations()
        registry.register(directory, StorageOperationKind.EXPORT).use {
            assertFalse(directory.exists()) // Registered before creation.
            directory.mkdirs(); pin(root)
            val before = snapshot(root); val report = inspect(root, registry)
            assertEquals(StorageOwnerState.LIVE_STAGE, report.ownership!!.pins.single().state)
            assertTrue(report.ownership!!.stages.single().liveInProcess)
            assertFalse(StorageIssue.PIN_OWNER_UNVERIFIED in report.issues)
            assertTrue(report.references.contains(StorageReference("process-selected", "legacy")))
            assertEquals(before, snapshot(root)); assertFalse(report.cleanupAuthorized)
            assertFalse(File(root.toFile(), "files/backup-photo-pins-v1/.lock").exists())
        }
        val after = inspect(root, registry)
        assertEquals(StorageOwnerState.UNPROVEN, after.ownership!!.pins.single().state)
        assertFalse(after.ownership!!.stages.single().liveInProcess)
        assertTrue(StorageIssue.PIN_OWNER_UNVERIFIED in after.issues)
    }

    @Test fun restartAndForeignProcessDoNotProveAbandonment() = isolated { root ->
        pin(root, owner = UUID.randomUUID().toString())
        val registry = StorageOperations()
        registry.register(root.resolve("cache/native-backup-staging/$stage").toFile(), StorageOperationKind.EXPORT).use {
            val report = inspect(root, registry)
            assertEquals(StorageOwnerState.UNPROVEN, report.ownership!!.pins.single().state)
            assertFalse(report.cleanupAuthorized)
        }
        assertTrue(inspect(root, StorageOperations()).ownership!!.pins.all { it.state == StorageOwnerState.UNPROVEN })
    }

    @Test fun directAndWrongDatasetPinsAreRetainedEvenWithCurrentProcessId() = isolated { root ->
        pin(root, kind = "direct")
        pin(root, dataset = UUID.randomUUID().toString())
        val before = snapshot(root); val report = inspect(root)
        assertTrue(StorageIssue.INVALID_PIN_SCOPE in report.issues)
        assertTrue(report.ownership!!.pins.any { it.state == StorageOwnerState.DIRECT_UNPROVEN })
        assertTrue(report.ownership!!.pins.none { it.state == StorageOwnerState.LIVE_STAGE })
        assertEquals(before, snapshot(root))
    }

    @Test fun protectionStageMapsToRecoveryNamespaceAndOldStageIsNotADeletionCandidate() = isolated { root ->
        val registry = StorageOperations()
        val directory = root.resolve("no_backup/native-recovery/.stage-$stage").toFile()
        registry.register(directory, StorageOperationKind.RECOVERY).use {
            directory.mkdirs(); pin(root, kind = "protection")
            directory.setLastModified(1)
            val report = inspect(root, registry)
            assertEquals("recovery-stage/$stage", report.ownership!!.pins.single().stage)
            assertEquals(StorageOwnerState.LIVE_STAGE, report.ownership!!.pins.single().state)
            assertTrue(directory.exists()); assertFalse(report.cleanupAuthorized)
        }
    }

    @Test fun invalidChecksumSidecarsAndSymlinkPinsCannotBecomeLive() = isolated { root ->
        val file = pin(root)
        val original = file.toFile().readText()
        file.toFile().writeText(original.replace("\"photoIds\":[", "\"unknown\":true,\"photoIds\":["))
        val before = snapshot(root); val report = inspect(root)
        assertTrue(StorageIssue.PIN_OWNER_UNVERIFIED in report.issues)
        assertTrue(report.ownership!!.pins.isEmpty()); assertEquals(before, snapshot(root))
        file.toFile().writeText(original.dropLast(3) + "x\"}")
        assertTrue(inspect(root).ownership!!.pins.isEmpty())
        Files.delete(file); Files.createSymbolicLink(file, write(root, "private", original))
        assertTrue(StorageIssue.SYMLINK in inspect(root).issues)
        assertFalse(inspect(root).cleanupAuthorized)
    }

    @Test fun readOnlyRegistryDoesNotCreateAnAbsentDirectoryAndPropagatesCancellation() = isolated { root ->
        val files = root.resolve("files").toFile().apply { mkdir() }
        val before = snapshot(root)
        assertTrue(PhotoPinRegistry(files).inspectReadOnly().isEmpty())
        assertEquals(before, snapshot(root))
        pin(root)
        try { PhotoPinRegistry(files).inspectReadOnly(check = { throw CancellationException() }); fail() } catch (_: CancellationException) { }
        assertFalse(File(files, "backup-photo-pins-v1/.lock").exists())
    }

    @Test fun globalPinBudgetIsBoundedAcrossGenerationsAndNeverEvicts() = isolated { root ->
        repeat(32) { pin(root) }
        val generation = UUID.randomUUID().toString()
        pin(root, "no_backup/native-activation/generations/$generation", dataset = generation)
        val before = snapshot(root); val report = inspect(root)
        assertTrue(StorageIssue.LIMIT in report.issues)
        assertTrue(StorageIssue.PIN_OWNER_UNVERIFIED in report.issues)
        assertTrue(report.ownership!!.pins.size <= 32)
        assertEquals(before, snapshot(root)); assertFalse(report.cleanupAuthorized)
    }

    @Test fun processSelectionAndRecoveryBarrierAreSeparateFromDiskDefault() = isolated { root ->
        val dataset = UUID.randomUUID().toString()
        val report = inspect(root, selection = StorageProcessObservation(true, dataset, true))
        assertTrue(report.issues.containsAll(setOf(StorageIssue.PROCESS_DISK_MISMATCH, StorageIssue.RECOVERY_BLOCKED)))
        assertTrue(report.references.contains(StorageReference("process-selected", "generation/$dataset")))
        assertTrue(StorageIssue.PROCESS_UNKNOWN in inspect(root, selection = StorageProcessObservation(false, null, false)).issues)
    }

    @Test fun transientOperationAndActivationChangesInvalidateOwnerObservation() = isolated { root ->
        val registry = StorageOperations(); val before = registry.snapshot(); val report = inspect(root, registry)
        val lease = registry.register(root.resolve("cache/native-backup-staging/$stage").toFile(), StorageOperationKind.EXPORT)
        lease.close(); lease.close()
        assertTrue(registry.snapshot().operations.isEmpty()); assertEquals(before.revision + 2, registry.snapshot().revision)
        val changed = StorageOwnershipInspector.finish(report, before, registry.snapshot(), selected, selected)
        assertTrue(StorageIssue.CHANGED in changed.issues); assertFalse(changed.ownership!!.ownersUnchanged)
        val activated = StorageOwnershipInspector.finish(report, before, before, selected, selected.copy(recoveryBlocked = true))
        assertTrue(activated.issues.containsAll(setOf(StorageIssue.CHANGED, StorageIssue.RECOVERY_BLOCKED)))
        val stable = StorageOwnershipInspector.finish(report, before, before, selected, selected)
        assertTrue(stable.ownership!!.ownersUnchanged); assertFalse(stable.cleanupAuthorized)
    }

    @Test fun boundedRegistryRejectsDuplicateOwnersWithoutDroppingExistingLease() = isolated { root ->
        val registry = StorageOperations(1); val directory = root.resolve(stage).toFile()
        val lease = registry.register(directory, StorageOperationKind.EXPORT)
        try { registry.register(directory, StorageOperationKind.EXPORT); fail() } catch (_: IllegalStateException) { }
        assertEquals(1, registry.snapshot().operations.size)
        assertFalse(registry.snapshot().toString().contains(root.toString()))
        lease.close(); assertTrue(registry.snapshot().operations.isEmpty())
    }
}

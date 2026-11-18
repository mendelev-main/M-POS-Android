package com.mendelev.mpos

import com.mendelev.mpos.data.recovery.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class ManagedStorageInventoryTest {
    private val generation = "00000000-0000-0000-0000-000000000001"
    private val prepared = "00000000-0000-0000-0000-000000000002"
    private val protection = "00000000-0000-0000-0000-000000000003"
    private val hash = "a".repeat(64)
    private fun roots(root: Path) = mapOf(StorageArea.FILES to root.resolve("files"), StorageArea.DATABASES to root.resolve("databases"),
        StorageArea.NO_BACKUP to root.resolve("no_backup"), StorageArea.CACHE to root.resolve("cache"))
    private fun write(root: Path, path: String, text: String): Path = root.resolve(path).also { Files.createDirectories(it.parent); Files.write(it, text.toByteArray()) }
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun fixture(root: Path) {
        write(root, "files/product-photos/customer-private.jpg", "photo")
        write(root, "databases/mpos.db", "database")
        write(root, "databases/mpos.db-wal", "wal")
        write(root, "no_backup/backend-settings-v1.enc", "secret-token")
        write(root, "no_backup/telegram-delivery-v1/private-employee.json", "journal")
        write(root, "cache/native-backup-staging/$prepared/temporary", "staging")
        write(root, "no_backup/native-recovery/protections/$protection/record.json", """{"version":1,"id":"$protection","sha256":"$hash","fingerprint":"$hash"}""")
        write(root, "no_backup/native-recovery/protections/$protection/backup.mposnative", "archive")
        write(root, "no_backup/native-recovery/prepared/$prepared/record.json", """{"version":1,"id":"$prepared","sha256":"$hash","fingerprint":"$hash","protection":"$protection"}""")
        write(root, "no_backup/native-recovery/prepared/$prepared/source.mposnative", "prepared-archive")
        val record = write(root, "no_backup/native-activation/generations/$generation/generation.json", """{"version":1,"id":"$generation","source":"$hash","target":"$hash","prepared":"$prepared","protection":"$protection"}""")
        write(root, "no_backup/native-activation/generations/$generation/working.db", "active-db")
        Files.createDirectories(root.resolve("no_backup/native-activation/generations/$generation/product-photos"))
        write(root, "no_backup/native-activation/active.json", """{"version":1,"id":"$generation","record":"${digest(Files.readAllBytes(record))}"}""")
    }
    private fun snapshot(root: Path): Map<String, String> = Files.walk(root).use { paths -> paths.filter { !Files.isSymbolicLink(it) }.toList().associate { path ->
        root.relativize(path).toString() to (Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toString() + ":" +
            if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) digest(Files.readAllBytes(path)) else "directory")
    } }
    private fun isolated(block: (Path) -> Unit) {
        val root = Files.createTempDirectory("mpos-storage-inventory-").toRealPath()
        try { block(root) } finally { root.toFile().deleteRecursively() }
    }

    @Test fun completeInventoryCountsEveryFileAndPreservesBytesAndModificationTimes() = isolated { root ->
        fixture(root)
        val before = snapshot(root)
        val expected = Files.walk(root).use { paths -> paths.filter { Files.isRegularFile(it) }.mapToLong { Files.size(it) }.sum() }
        val report = ManagedStorageInventory(roots(root)).scan()
        assertEquals(expected, report.logicalBytes)
        assertTrue(report.traversalComplete); assertTrue(report.issues.isEmpty()); assertFalse(report.cleanupAuthorized)
        assertTrue(report.references.contains(StorageReference("disk-active", "generation/$generation")))
        assertTrue(report.references.contains(StorageReference("generation/$generation", "prepared/$prepared")))
        assertTrue(report.references.contains(StorageReference("prepared/$prepared", "protections/$protection")))
        assertEquals(before, snapshot(root))
        assertEquals(report, ManagedStorageInventory(roots(root)).scan())
        assertFalse(report.toString().contains(root.toString())); assertFalse(report.toString().contains("private-employee"))
        assertFalse(report.toString().contains("secret-token")); assertFalse(report.toString().contains(hash))
    }

    @Test fun absentRootsStayAbsentAndEmptyScanCannotAuthorizeCleanup() = isolated { root ->
        val before = snapshot(root); val report = ManagedStorageInventory(roots(root)).scan()
        assertTrue(report.traversalComplete); assertEquals(0L, report.logicalBytes)
        assertEquals(before, snapshot(root)); assertFalse(report.cleanupAuthorized)
    }

    @Test fun pendingRetainsBothDatasetsWithoutRepairingAtomicSidecars() = isolated { root ->
        fixture(root)
        write(root, "no_backup/native-activation/pending.json", """{"version":1,"old":"legacy","next":"$generation","origin":"$prepared","target":"$hash","source":"$hash"}""")
        write(root, "no_backup/native-activation/active.json.bak", "previous-pointer")
        write(root, "no_backup/native-activation/pending.json.new", "unfinished")
        val before = snapshot(root); val report = ManagedStorageInventory(roots(root)).scan()
        assertTrue(report.issues.containsAll(setOf(StorageIssue.PENDING_ACTIVATION, StorageIssue.ATOMIC_SIDECAR)))
        assertTrue(report.references.contains(StorageReference("pending", "legacy")))
        assertTrue(report.references.contains(StorageReference("pending", "generation/$generation")))
        assertEquals(before, snapshot(root))
    }

    @Test fun invalidMissingAndDuplicateManifestsAreUncertainWithoutPayloadLeak() = isolated { root ->
        fixture(root)
        Files.delete(root.resolve("no_backup/native-recovery/protections/$protection/backup.mposnative"))
        root.resolve("no_backup/native-recovery/protections/$protection").toFile().deleteRecursively()
        write(root, "no_backup/native-activation/active.json", """{"version":1,"version":1,"password":"secret-token"}""")
        val report = ManagedStorageInventory(roots(root)).scan()
        assertTrue(report.issues.containsAll(setOf(StorageIssue.INVALID_RECORD, StorageIssue.MISSING_REFERENCE, StorageIssue.UNKNOWN_ACTIVE)))
        assertFalse(report.toString().contains("secret-token"))
    }

    @Test fun generationWithoutPointerIsNeverInferredActive() = isolated { root ->
        fixture(root); Files.delete(root.resolve("no_backup/native-activation/active.json"))
        val report = ManagedStorageInventory(roots(root)).scan()
        assertTrue(StorageIssue.UNKNOWN_ACTIVE in report.issues)
        assertFalse(report.references.any { it.from == "disk-active" || it.from == "disk-default" })
    }

    @Test fun pointerDigestMismatchDoesNotSelectGeneration() = isolated { root ->
        fixture(root)
        write(root, "no_backup/native-activation/active.json", """{"version":1,"id":"$generation","record":"$hash"}""")
        val report = ManagedStorageInventory(roots(root)).scan()
        assertTrue(StorageIssue.UNKNOWN_ACTIVE in report.issues); assertFalse(report.references.any { it.from == "disk-active" })
    }

    @Test fun missingPayloadIsReportedEvenWhenMetadataAndPointerAreValid() = isolated { root ->
        fixture(root)
        Files.delete(root.resolve("no_backup/native-activation/generations/$generation/working.db"))
        Files.delete(root.resolve("no_backup/native-recovery/prepared/$prepared/source.mposnative"))
        val report = ManagedStorageInventory(roots(root)).scan()
        assertTrue(report.issues.containsAll(setOf(StorageIssue.MISSING_REFERENCE, StorageIssue.UNKNOWN_ACTIVE)))
        assertFalse(report.references.any { it.from == "disk-active" })
    }

    @Test fun generationPinsRetainTheirOwningGenerationWithoutResolvingOrDeletingOwners() = isolated { root ->
        fixture(root)
        write(root, "no_backup/native-activation/generations/$generation/backup-photo-pins-v1/.lock", "")
        val report = ManagedStorageInventory(roots(root)).scan()
        assertTrue(StorageIssue.PIN_OWNER_UNVERIFIED in report.issues)
        assertTrue(report.references.contains(StorageReference("pins/generation/$generation", "generation/$generation")))
        assertFalse(report.cleanupAuthorized)
    }

    @Test fun pinsAndOpaqueOperationalJournalsRemainRetainedWithoutReadingTheirContents() = isolated { root ->
        write(root, "files/backup-photo-pins-v1/.lock", "")
        write(root, "files/backup-photo-pins-v1/unknown.new", "invalid-secret-payload")
        write(root, "no_backup/print-claims-v1/private.json", "not-json-and-must-not-be-read")
        val before = snapshot(root); val report = ManagedStorageInventory(roots(root)).scan()
        assertTrue(StorageIssue.PIN_OWNER_UNVERIFIED in report.issues)
        assertTrue(report.footprints.any { it.key == "journals/print-claims-v1" && it.files == 1L })
        assertTrue(report.references.contains(StorageReference("pins/photo-pins/FILES", "media-retained")))
        assertEquals(before, snapshot(root)); assertFalse(report.cleanupAuthorized)
    }

    @Test fun symlinkAndAncestorSymlinkAreNotFollowed() = isolated { root ->
        val outside = Files.createDirectory(root.resolve("outside"))
        write(outside, "private-secret", "must-not-count")
        Files.createDirectories(root.resolve("files"))
        Files.createSymbolicLink(root.resolve("files/link"), outside)
        val report = ManagedStorageInventory(roots(root)).scan()
        assertEquals(0L, report.logicalBytes); assertFalse(report.traversalComplete); assertTrue(StorageIssue.SYMLINK in report.issues)
        Files.createSymbolicLink(root.resolve("alias"), root.resolve("files"))
        val viaAncestor = ManagedStorageInventory(mapOf(StorageArea.CACHE to root.resolve("alias/anything"))).scan()
        assertTrue(StorageIssue.SYMLINK in viaAncestor.issues)
    }

    @Test fun entryDepthAndMetadataBoundsReportIncompleteTraversal() = isolated { root ->
        fixture(root)
        val entries = ManagedStorageInventory(roots(root), maxEntries = 3).scan()
        assertFalse(entries.traversalComplete); assertTrue(StorageIssue.LIMIT in entries.issues)
        val depth = ManagedStorageInventory(roots(root), maxDepth = 2).scan()
        assertFalse(depth.traversalComplete); assertTrue(StorageIssue.LIMIT in depth.issues)
        val metadata = ManagedStorageInventory(roots(root), maxRecords = 2).scan()
        assertFalse(metadata.traversalComplete); assertTrue(StorageIssue.LIMIT in metadata.issues)
    }

    @Test fun oversizedManifestIsRejectedAndNotRepaired() = isolated { root ->
        write(root, "no_backup/native-activation/active.json", "x".repeat(8193))
        val before = snapshot(root); val report = ManagedStorageInventory(roots(root)).scan()
        assertTrue(StorageIssue.INVALID_RECORD in report.issues); assertTrue(StorageIssue.UNKNOWN_ACTIVE in report.issues)
        assertEquals(before, snapshot(root))
    }

    @Test fun cancellationPropagatesWithoutMutatingFiles() = isolated { root ->
        fixture(root); val before = snapshot(root); var checks = 0
        try {
            ManagedStorageInventory(roots(root), check = { if (++checks == 10) throw CancellationException() }).scan()
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
        assertEquals(before, snapshot(root))
    }

    @Test fun overlappingRootsCannotDoubleCountStorage() = isolated { root ->
        try {
            ManagedStorageInventory(mapOf(StorageArea.FILES to root, StorageArea.CACHE to root.resolve("cache"))).scan()
            fail("Expected disjoint roots")
        } catch (_: IllegalArgumentException) { }
    }
}

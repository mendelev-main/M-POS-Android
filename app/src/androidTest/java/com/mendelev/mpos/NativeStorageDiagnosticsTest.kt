package com.mendelev.mpos

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.core.access.*
import com.mendelev.mpos.data.recovery.*
import com.mendelev.mpos.data.media.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Data-only fixtures; never scans/modifies the user's working database or settings. */
class NativeStorageDiagnosticsTest {
    private fun isolated(block: suspend (File, NativeStorageDiagnostics) -> Unit) = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "storage-diagnostics-${UUID.randomUUID()}").apply { mkdir() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getDataDir(): File = root
        }
        try { block(root, NativeStorageDiagnostics(context)) } finally { root.deleteRecursively() }
    }

    @Test fun androidReadOnlyScanLeavesAtomicFilesAndOpaqueSettingsUntouched() = isolated { root, service ->
        val files = mapOf(
            "databases/mpos.db" to "database",
            "databases/mpos.db-wal" to "live-wal",
            "no_backup/native-activation/active.json.bak" to "do-not-repair",
            "no_backup/native-activation/pending.json" to "corrupt-pending",
            "no_backup/backend-settings-v1.enc" to "secret-token",
            "files/backup-photo-pins-v1/.lock" to "",
            "files/backup-photo-pins-v1/unknown.new" to "uncommitted-pin",
        )
        files.forEach { (path, text) -> File(root, path).apply { parentFile!!.mkdirs(); writeText(text) } }
        val before = root.walkTopDown().filter { it.isFile }.associate { it.relativeTo(root).path to (it.readText() to it.lastModified()) }
        val report = service.inspect()
        assertEquals(files.values.sumOf { it.toByteArray().size }.toLong(), report.logicalBytes)
        assertTrue(report.issues.containsAll(setOf(StorageIssue.ATOMIC_SIDECAR, StorageIssue.PENDING_ACTIVATION, StorageIssue.INVALID_RECORD, StorageIssue.UNKNOWN_ACTIVE, StorageIssue.PIN_OWNER_UNVERIFIED)))
        assertFalse(report.cleanupAuthorized)
        assertEquals(before, root.walkTopDown().filter { it.isFile }.associate { it.relativeTo(root).path to (it.readText() to it.lastModified()) })
        assertFalse(File(root, "cache").exists()); assertFalse(report.toString().contains("secret-token"))
    }

    @Test fun loggedOutAndStaleSessionsCannotReadEvenEmptyStorage() = isolated { root, service ->
        val session = Administration.session
        var old: AdminAuthorization? = null
        session.readAuthorized { old = kotlinx.coroutines.currentCoroutineContext()[AdminAuthorization] }
        session.logout()
        try { service.inspect(); fail("Expected locked session") } catch (_: CatalogFailure) { }
        assertTrue(session.login("fixture-admin".toCharArray()))
        try { service.inspect(old); fail("Expected stale session") } catch (_: CatalogFailure) { }
        assertEquals(0L, service.inspect().logicalBytes)
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    @Test fun livePinCanBeObservedWhileOsLockIsBusyWithoutRepairAndBecomesUnprovenAfterLeaseEnds() = isolated { root, service ->
        val media = File(root, "files").apply { mkdir() }
        val id = "${UUID.randomUUID()}.jpg"
        File(File(media, "product-photos").apply { mkdir() }, id).writeBytes(byteArrayOf(1, 2, 3))
        val stageId = UUID.randomUUID().toString()
        val stage = File(root, "cache/native-backup-staging/$stageId")
        val operation = StorageOperations.live.register(stage, StorageOperationKind.EXPORT)
        stage.mkdirs()
        val lease = PhotoPinRegistry(media).acquire(setOf(id), PhotoPinOwner("legacy", AppDataset.runtime.processId, PhotoPinKind.EXPORT, stageId))
        try {
            val directory = File(media, PhotoPinRegistry.DIRECTORY)
            val manifest = directory.listFiles()!!.single { it.name.endsWith(".json") }
            val bytes = manifest.readBytes(); val modified = manifest.lastModified()
            java.io.RandomAccessFile(File(directory, ".lock"), "rw").use { lock ->
                lock.channel.lock().use {
                    val report = service.inspect()
                    assertEquals(StorageOwnerState.LIVE_STAGE, report.ownership!!.pins.single().state)
                    assertTrue(report.ownership!!.ownersUnchanged)
                    assertFalse(StorageIssue.PIN_OWNER_UNVERIFIED in report.issues)
                    assertFalse(report.cleanupAuthorized)
                }
            }
            assertArrayEquals(bytes, manifest.readBytes()); assertEquals(modified, manifest.lastModified())
            operation.close()
            val unresolved = service.inspect()
            assertEquals(StorageOwnerState.UNPROVEN, unresolved.ownership!!.pins.single().state)
            assertTrue(manifest.exists()); assertTrue(File(media, "product-photos/$id").exists())
        } finally { operation.close(); lease.close() }
    }
}

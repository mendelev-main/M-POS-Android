package com.mendelev.mpos

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.core.access.AdminForms
import com.mendelev.mpos.data.backup.NativeBackupRepository
import com.mendelev.mpos.data.local.CatalogDatabase
import com.mendelev.mpos.data.media.ProductPhotoStore
import com.mendelev.mpos.data.recovery.*
import com.mendelev.mpos.domain.backup.BackupFailure
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class BackupStageRetentionTest {
    @Test fun startingInspectionNeverDeletesOldUnownedOrLiveStageAndReleasesItsOwnFailedWork() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(target.cacheDir, "stage-retention-${UUID.randomUUID()}").apply { mkdir() }
        val cache = File(root, "cache").apply { mkdir() }
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir(): File = cache
        }
        val db = Room.inMemoryDatabaseBuilder(target, CatalogDatabase::class.java).build()
        val parent = File(cache, "native-backup-staging").apply { mkdir() }
        val old = File(parent, UUID.randomUUID().toString()).apply { mkdir() }
        val live = File(parent, UUID.randomUUID().toString()).apply { mkdir() }
        File(old, "snapshot").writeText("unproven-old-data")
        File(live, "snapshot").writeText("live-data")
        assertTrue(old.setLastModified(1)); assertTrue(live.setLastModified(1))
        val registration = StorageOperations.live.register(live, StorageOperationKind.EXPORT)
        val before = StorageOperations.live.snapshot()
        try {
            val source = File(root, "invalid.mposnative").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val repository = NativeBackupRepository(context, db, ProductPhotoStore(File(root, "media")))
            val permit = AdminForms(this).permit()
            try { permit.write { repository.inspectNative(Uri.fromFile(source).toString()) }; fail("Invalid archive accepted") } catch (_: BackupFailure) { }
            assertEquals("unproven-old-data", File(old, "snapshot").readText())
            assertEquals("live-data", File(live, "snapshot").readText())
            assertEquals(setOf(old.name, live.name), parent.listFiles()!!.map { it.name }.toSet())
            assertEquals(before.operations, StorageOperations.live.snapshot().operations)
            assertEquals(before.revision + 2, StorageOperations.live.snapshot().revision)
        } finally { registration.close(); db.close(); root.deleteRecursively() }
    }
}

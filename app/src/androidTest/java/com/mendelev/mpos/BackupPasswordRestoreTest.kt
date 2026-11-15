package com.mendelev.mpos

import android.net.Uri
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.core.access.*
import com.mendelev.mpos.data.backup.*
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.data.media.ProductPhotoStore
import com.mendelev.mpos.domain.backup.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class BackupPasswordRestoreTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    @Test fun restoreWithFormerPasswordOverrideAndWrongPasswordNeverTouchesTarget(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        val root=File(context.cacheDir,"backup-password-${UUID.randomUUID()}").apply {mkdir()}
        try {
            CatalogRepository(db).initialize();val p=AdminForms(this).permit();val photos=ProductPhotoStore(root)
            val plain=File(root,"source.zip")
            val snapshot=NativeSnapshotDatabase.capture(db,photos,File(root,"source").apply {mkdir()},context)
            NativeBackupArchive.write(plain,snapshot)
            val protected=File(root,"protected.mposnative");ProtectedNativeBackup.seal(plain,protected,"former-fixture".toCharArray())
            val repo=NativeBackupRepository(context,db,photos);val before=db.workspace().documents()
            try {p.write {repo.inspectNative(Uri.fromFile(protected).toString())};fail()} catch(e:BackupFailure) {assertEquals("password",e.kind)}
            assertEquals(before,db.workspace().documents())
            val report=withContext(BackupPassword("former-fixture".toCharArray())) {p.write {repo.inspectNative(Uri.fromFile(protected).toString())}}
            assertEquals(0L,report.products)
            val vault=File(root,"vault");val recovery=NativeRecoveryPreparation(context,db,photos,vault)
            try {p.write {recovery.prepare(Uri.fromFile(protected).toString())};fail()} catch(e:BackupFailure) {assertEquals("password",e.kind)}
            assertEquals(before,db.workspace().documents())
            assertTrue(File(vault,"protections").listFiles().orEmpty().isEmpty())
            val prepared=withContext(BackupPassword("former-fixture".toCharArray())) {p.write {recovery.prepare(Uri.fromFile(protected).toString())}}
            assertEquals(0L,prepared.source.products)
            val discovered=p.write {NativeRecoveryPreparation(context,db,photos,vault).inventory()}
            assertEquals(listOf(prepared),discovered.prepared)
            assertEquals(before,db.workspace().documents())
        } finally {db.close();root.deleteRecursively()}
    }
}

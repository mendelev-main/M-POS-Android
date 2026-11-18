package com.mendelev.mpos

import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.data.media.*
import com.mendelev.mpos.data.backup.NativeSnapshotDatabase
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.backup.*
import com.mendelev.mpos.domain.catalog.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

class PhotoPinRegistryTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun root()=File(context.cacheDir,"photo-pins-${UUID.randomUUID()}").apply {mkdir()}
    private fun photo(root:File):String {
        val id="${UUID.randomUUID()}.jpg";val f=File(File(root,"product-photos"),id);f.parentFile!!.mkdirs()
        val bitmap=Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888)
        try {f.outputStream().use {check(bitmap.compress(Bitmap.CompressFormat.JPEG,80,it))}} finally {bitmap.recycle()}
        check(f.setLastModified(1));return id
    }
    private fun manifests(root:File)=File(root,PhotoPinRegistry.DIRECTORY).listFiles().orEmpty().filter {it.name.endsWith(".json")}
    @Test fun durablePinsSurviveNewInstancesAndProtectOnlyTheirRoot(): Unit=runBlocking {
        val root=root();val other=root()
        try {
            val id=photo(root);val unused=photo(root);val elsewhere=photo(other)
            val lease=PhotoPinRegistry(root).acquire(setOf(id),PhotoPinOwner.direct())
            try {
                ProductPhotoStore(File(root,".")).cleanup(emptySet())
                assertTrue(ProductPhotoStore(root).file(id).exists());assertFalse(ProductPhotoStore(root).file(unused).exists())
                ProductPhotoStore(other).cleanup(emptySet());assertFalse(ProductPhotoStore(other).file(elsewhere).exists())
                assertEquals(1,manifests(root).size)
            } finally {lease.close()}
            lease.close();assertTrue(manifests(root).isEmpty())
            ProductPhotoStore(root).cleanup(emptySet());assertFalse(ProductPhotoStore(root).file(id).exists())
        } finally {root.deleteRecursively();other.deleteRecursively()}
    }
    @Test fun pinPublicationAndCleanupOfAnotherInstanceSerialize(): Unit=runBlocking {
        val root=root();val entered=CountDownLatch(1);val release=CountDownLatch(1)
        try {
            val id=photo(root);val registry=PhotoPinRegistry(root) {if(it=="published") {entered.countDown();check(release.await(5,TimeUnit.SECONDS))}}
            val pin=async(Dispatchers.IO) {registry.acquire(setOf(id),PhotoPinOwner.direct())}
            try {
                assertTrue(withContext(Dispatchers.IO) {entered.await(5,TimeUnit.SECONDS)})
                val started=CompletableDeferred<Unit>()
                val cleanup=async(Dispatchers.IO) {started.complete(Unit);ProductPhotoStore(root).cleanup(emptySet())}
                started.await();assertFalse(cleanup.isCompleted);release.countDown()
                val lease=pin.await();try {cleanup.await();assertTrue(ProductPhotoStore(root).file(id).exists())} finally {lease.close()}
            } finally {release.countDown()}
        } finally {root.deleteRecursively()}
    }
    @Test fun ambiguousOrMalformedRegistryNeverDeletesPhotosOrAdmitsNewPin(): Unit=runBlocking {
        val root=root()
        try {
            val id=photo(root);val registry=PhotoPinRegistry(root)
            registry.acquire(setOf(id),PhotoPinOwner.direct()).close()
            val dir=File(root,PhotoPinRegistry.DIRECTORY)
            val invalid=listOf("pending.new" to "partial", "pending.bak" to "partial", "unknown" to "x",
                "${UUID.randomUUID()}.json" to "{}", "${UUID.randomUUID()}.json" to "{\"version\":1,\"version\":2}",
                "${UUID.randomUUID()}.json" to "x".repeat(1024*1024+1))
            for((name,text) in invalid) {
                val file=File(dir,name);file.writeText(text)
                ProductPhotoStore(root).cleanup(emptySet());assertTrue(ProductPhotoStore(root).file(id).exists())
                try {registry.acquire(setOf(id),PhotoPinOwner.direct());fail()} catch(_:BackupFailure) {}
                check(file.delete())
            }
            val malformed=File(dir,"${UUID.randomUUID()}.json");malformed.writeBytes(byteArrayOf(0xc3.toByte(),0x28))
            ProductPhotoStore(root).cleanup(emptySet());assertTrue(ProductPhotoStore(root).file(id).exists());malformed.delete()
            ProductPhotoStore(root).cleanup(emptySet());assertFalse(ProductPhotoStore(root).file(id).exists())
        } finally {root.deleteRecursively()}
    }
    @Test fun releaseRejectsChangedOwnerAndCanRetryAfterDefiniteFailure(): Unit=runBlocking {
        val root=root();var failRelease=true
        try {
            val id=photo(root);val registry=PhotoPinRegistry(root) {if(it=="beforeRelease" && failRelease) throw IOException("fixture")}
            val lease=registry.acquire(setOf(id),PhotoPinOwner.direct())
            try {lease.close();fail()} catch(_:BackupFailure) {}
            ProductPhotoStore(root).cleanup(emptySet());assertTrue(ProductPhotoStore(root).file(id).exists())
            val manifest=manifests(root).single();val saved=manifest.readText()
            manifest.writeText(JSONObject(saved).put("processOwner",UUID.randomUUID().toString()).toString())
            failRelease=false
            try {lease.close();fail()} catch(_:BackupFailure) {}
            assertTrue(manifest.exists());manifest.writeText(saved)
            lease.close();ProductPhotoStore(root).cleanup(emptySet());assertFalse(ProductPhotoStore(root).file(id).exists())
        } finally {root.deleteRecursively()}
    }
    @Test fun publishFailureIsSafeBeforeAndAfterDurabilityBoundary(): Unit=runBlocking {
        for(phase in listOf("writing","written","committed","published")) {
            val root=root()
            try {
                val id=photo(root);val registry=PhotoPinRegistry(root) {if(it==phase) throw IOException("fixture")}
                try {registry.acquire(setOf(id),PhotoPinOwner.direct());fail()} catch(_:BackupFailure) {}
                ProductPhotoStore(root).cleanup(emptySet())
                val retained=phase in setOf("committed","published")
                assertEquals(retained,ProductPhotoStore(root).file(id).exists())
                assertEquals(if(retained) 1 else 0,manifests(root).size)
            } finally {root.deleteRecursively()}
        }
    }
    @Test fun boundedPinCountNeverEvictsExistingProtection(): Unit=runBlocking {
        val root=root();val leases=mutableListOf<PhotoPinLease>()
        try {
            val id=photo(root);val registry=PhotoPinRegistry(root)
            repeat(PhotoPinRegistry.MAX_PINS) {leases+=registry.acquire(setOf(id),PhotoPinOwner.direct())}
            try {registry.acquire(setOf(id),PhotoPinOwner.direct());fail()} catch(_:BackupFailure) {}
            ProductPhotoStore(root).cleanup(emptySet());assertTrue(ProductPhotoStore(root).file(id).exists())
            assertEquals(PhotoPinRegistry.MAX_PINS,manifests(root).size)
        } finally {leases.forEach {it.close()};root.deleteRecursively()}
    }
    @Test fun busyOsLockAndSymlinkManifestFailClosed(): Unit=runBlocking {
        val root=root()
        try {
            val id=photo(root);val registry=PhotoPinRegistry(root);registry.acquire(setOf(id),PhotoPinOwner.direct()).close()
            val dir=File(root,PhotoPinRegistry.DIRECTORY)
            RandomAccessFile(File(dir,".lock"),"rw").use {f->f.channel.lock().use {
                ProductPhotoStore(root).cleanup(emptySet());assertTrue(ProductPhotoStore(root).file(id).exists())
                try {registry.acquire(setOf(id),PhotoPinOwner.direct());fail()} catch(_:BackupFailure) {}
            }}
            val outside=File(root,"outside").apply {writeText("fixture")};val link=File(dir,"${UUID.randomUUID()}.json")
            android.system.Os.symlink(outside.path,link.path)
            ProductPhotoStore(root).cleanup(emptySet());assertTrue(ProductPhotoStore(root).file(id).exists());assertEquals("fixture",outside.readText())
            link.delete();ProductPhotoStore(root).cleanup(emptySet());assertFalse(ProductPhotoStore(root).file(id).exists())
        } finally {root.deleteRecursively()}
    }
    @Test fun snapshotPinsBothProductAndDraftAndNeverExportsRegistry(): Unit=runBlocking {
        val root=root();val photos=ProductPhotoStore(root);val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val id=photo(root);val draft=photo(root);val orphan=photo(root)
            val catalog=CatalogRepository(db,photos);catalog.initialize()
            catalog.saveProduct(ProductInput("p",null,"Товар",null,"1","1","10",null,true,"seed",photoId=id))
            catalog.saveDraft(DraftEntity(payload=JSONObject().put("photoId",draft).toString()))
            val keep=PhotoPinRegistry(root).acquire(setOf(orphan),PhotoPinOwner.direct())
            try {
                val watching=ProductPhotoStore(root) {if(it=="pin:published") {
                    val sets=manifests(root).map {JSONObject(it.readText()).getJSONArray("photoIds").let {a->List(a.length()) {i->a.getString(i)}.toSet()}}
                    assertTrue(sets.contains(setOf(id,draft)))
                }}
                val files=NativeSnapshotDatabase.capture(db,watching,File(root,"snapshot").apply {mkdir()})
                assertEquals(setOf(id,draft),files.photos.keys);assertEquals(1,manifests(root).size)
                val archive=File(root,"archive.zip");NativeBackupArchive.write(archive,files)
                ZipFile(archive).use {zip->assertTrue(zip.entries().asSequence().none {it.name.contains(PhotoPinRegistry.DIRECTORY)})}
            } finally {keep.close()}
        } finally {db.close();root.deleteRecursively()}
    }
    @Test fun snapshotFailureOrCancellationAfterPinNeverPublishesSuccessOrLosesProtection(): Unit=runBlocking {
        for(cancel in listOf(false,true)) {
            val root=root();val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
            try {
                val id=photo(root);val photos=ProductPhotoStore(root) {if(it=="pin:published") {
                    if(cancel) throw CancellationException("fixture") else throw IOException("fixture")
                }}
                val catalog=CatalogRepository(db,photos);catalog.initialize()
                catalog.saveProduct(ProductInput("p",null,"Товар",null,"1","1","10",null,true,"seed",photoId=id))
                try {NativeSnapshotDatabase.capture(db,photos,File(root,"snapshot").apply {mkdir()});fail()}
                catch(e:Exception) {if(cancel) assertTrue(e is CancellationException) else assertTrue(e is BackupFailure)}
                assertEquals(id,db.catalog().allProducts().single().photoId);assertEquals(1,manifests(root).size)
                ProductPhotoStore(root).cleanup(emptySet());assertTrue(ProductPhotoStore(root).file(id).exists())
            } finally {db.close();root.deleteRecursively()}
        }
    }
    @Test fun strictManifestShapeVersionAndReferenceBoundsFailClosed(): Unit=runBlocking {
        val root=root()
        try {
            val id=photo(root);val registry=PhotoPinRegistry(root);val lease=registry.acquire(setOf(id),PhotoPinOwner.direct())
            val manifest=manifests(root).single();val valid=manifest.readText()
            val mutations:List<(JSONObject)->JSONObject> = listOf(
                {it.put("version",2)}, {it.put("checksum","0".repeat(64))}, {it.remove("checksum");it}, {it.put("photoIds",org.json.JSONArray())}, {it.put("extra",true)}, {it.put("dataset","../outside")},
                {it.put("processOwner","invalid")}, {it.put("stagingKind","unknown")},
                {it.put("pinId",UUID.randomUUID().toString())}, {it.put("photoIds",org.json.JSONArray(listOf("../photo.jpg")))},
                {it.put("photoIds",org.json.JSONArray(listOf(id,id)))},
                {it.put("photoIds",org.json.JSONArray(List(5001) {id}))}
            )
            try {
                for(mutate in mutations) {
                    manifest.writeText(mutate(JSONObject(valid)).toString())
                    ProductPhotoStore(root).cleanup(emptySet());assertTrue(ProductPhotoStore(root).file(id).exists())
                    try {registry.acquire(setOf(id),PhotoPinOwner.direct());fail()} catch(_:BackupFailure) {}
                }
            } finally {manifest.writeText(valid);lease.close()}
        } finally {root.deleteRecursively()}
    }

    @Test fun emptyReferencesNeedNoMediaRootAndNeverClearExistingUnknownProtection(): Unit=runBlocking {
        val missing=File(context.cacheDir,"missing-media-${UUID.randomUUID()}")
        try {
            val lease=PhotoPinRegistry(missing).acquire(emptySet(),PhotoPinOwner.direct());lease.close();lease.close()
            assertFalse(missing.exists())
            try {PhotoPinRegistry(missing).acquire(setOf("${UUID.randomUUID()}.jpg"),PhotoPinOwner.direct());fail()} catch(_:BackupFailure) {}
            assertFalse(missing.exists())
        } finally {missing.deleteRecursively()}
        val root=root()
        try {
            val id=photo(root);val registry=PhotoPinRegistry(root)
            registry.acquire(setOf(id),PhotoPinOwner.direct()).close()
            File(File(root,PhotoPinRegistry.DIRECTORY),"unknown.new").writeText("incomplete")
            registry.acquire(emptySet(),PhotoPinOwner.direct()).close()
            ProductPhotoStore(root).cleanup(emptySet());assertTrue(ProductPhotoStore(root).file(id).exists())
            try {registry.acquire(setOf(id),PhotoPinOwner.direct());fail()} catch(_:BackupFailure) {}
        } finally {root.deleteRecursively()}
    }

}

package com.mendelev.mpos

import android.graphics.Bitmap
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.core.access.*
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.data.backup.*
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.data.media.*
import com.mendelev.mpos.domain.backup.*
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.sale.*
import com.mendelev.mpos.domain.workspace.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class NativeDetachedCaptureTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun root()=File(context.cacheDir,"detached-${UUID.randomUUID()}").apply {mkdir()}
    private fun output(root:File)=File(root,UUID.randomUUID().toString()).apply {mkdir()}
    private fun photo(root:File):String {
        val id="${UUID.randomUUID()}.jpg";val file=ProductPhotoStore(root).file(id);file.parentFile!!.mkdirs()
        val bitmap=Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888)
        try {file.outputStream().use {check(bitmap.compress(Bitmap.CompressFormat.JPEG,80,it))}} finally {bitmap.recycle()}
        check(file.setLastModified(1));return id
    }
    private suspend fun seed(db:CatalogDatabase,root:File):Pair<String,String> {
        val id=photo(root);val draft=photo(root);val c=CatalogRepository(db,ProductPhotoStore(root));c.initialize()
        c.saveProduct(ProductInput("p",null,"Товар",null,"1","1","10",null,true,"seed",photoId=id))
        c.saveDraft(DraftEntity(payload=JSONObject().put("photoId",draft).toString()))
        return id to draft
    }
    private fun pins(root:File)=File(root,PhotoPinRegistry.DIRECTORY).listFiles().orEmpty().count {it.name.endsWith(".json")}
    @Test fun detachedCopyAllowsRealSalePhotoEditAndCleanupWithoutMixingSnapshots(): Unit=runBlocking {
        val root=root();val photos=ProductPhotoStore(root);val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        val copying=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        try {
            val (id,draftPhoto)=seed(db,root);val garbage=photo(root)
            val w=WorkspaceRepository(db);w.initialize();val shifts=ShiftRepository(db);shifts.initializeCashierFixture()
            val initial=shifts.snapshot();shifts.open("open",initial.revision,null,initial.ownerId)
            w.cart(CartAction.Add("p",1,emptySet(),null,"line"),"add",w.snapshot().cart.sessionId)
            val work=w.snapshot();val active=shifts.snapshot()
            val checkout=CheckoutRepository(db).save(0,CheckoutDraft("sale",work.cart.sessionId,work.cartRevision,active.active!!.id,active.revision,active.ownerId,parts=listOf(PaymentInput("card",100))))
            val expected=NativeSnapshotDatabase.fingerprint(NativeSnapshotDatabase.capture(db,photos,output(root)))
            val bytes=mapOf(id to photos.file(id).readBytes(),draftPhoto to photos.file(draftPhoto).readBytes())
            val permit=AdminForms(this).permit()
            val captured=async(Dispatchers.IO) {NativeSnapshotCapture.capture(db,photos,output(root),null,permit,checkpoint={
                if(it=="copying") {copying.complete(Unit);release.await()}
            })}
            try {
                withTimeout(5000) {copying.await()}
                val receipt=withTimeout(2000) {SaleRepository(db).commit(checkout)}
                assertEquals(receipt,SaleRepository(db).commit(checkout));assertEquals("9",db.catalog().balance("p")!!.quantity)
                val replacement=photo(root)
                withTimeout(2000) {db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE products SET photoId=?",arrayOf(replacement))
                    db.catalog().draft(DraftEntity(payload=JSONObject().put("photoId",replacement).toString()))
                };CatalogRepository(db,ProductPhotoStore(root)).cleanupPhotos()}
                assertTrue(photos.file(id).exists());assertTrue(photos.file(draftPhoto).exists());assertFalse(photos.file(garbage).exists())
                assertEquals(1,pins(root));release.complete(Unit)
                val files=captured.await();assertEquals(expected,NativeSnapshotDatabase.fingerprint(files))
                assertEquals(0L,NativeSnapshotDatabase.validate(files).getValue("receipts"))
                bytes.forEach {(name,raw)->assertArrayEquals(raw,files.photos.getValue(name).readBytes())}
                assertEquals(1,db.sales().history().size);assertEquals(0,pins(root))
                CatalogRepository(db,ProductPhotoStore(root)).cleanupPhotos()
                assertFalse(photos.file(id).exists());assertFalse(photos.file(draftPhoto).exists())
            } finally {release.complete(Unit)}
        } finally {release.complete(Unit);db.close();root.deleteRecursively()}
    }
    @Test fun cancelDuringDetachedCopyReleasesPinsAndAllSourceLocks(): Unit=runBlocking {
        val root=root();val photos=ProductPhotoStore(root);val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            seed(db,root);val permit=AdminForms(this).permit();val copying=CompletableDeferred<Unit>();var metrics:NativeCaptureMetrics?=null
            val job=launch(Dispatchers.IO) {NativeSnapshotCapture.capture(db,photos,output(root),null,permit,
                checkpoint={if(it=="copying") {copying.complete(Unit);awaitCancellation()}},observe={metrics=it})}
            withTimeout(5000) {copying.await()}
            withTimeout(1000) {InstallationGate.write {Administration.session.authorized(permit) {db.withTransaction {assertEquals(1,db.catalog().allProducts().size)}}}}
            job.cancelAndJoin();assertTrue(job.isCancelled);assertEquals(0,pins(root));assertEquals("cancelled",metrics!!.outcome)
            assertEquals("10",db.catalog().balance("p")!!.quantity)
        } finally {db.close();root.deleteRecursively()}
    }
    @Test fun logoutAndNewLoginCannotPublishOldDetachedSnapshot(): Unit=runBlocking {
        val root=root();val photos=ProductPhotoStore(root);val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        val release=CompletableDeferred<Unit>();val detached=CompletableDeferred<Unit>()
        try {
            seed(db,root);val permit=AdminForms(this).permit()
            val result=async(Dispatchers.IO) {runCatching {NativeSnapshotCapture.capture(db,photos,output(root),null,permit,
                checkpoint={if(it=="detached") {detached.complete(Unit);release.await()}})}}
            try {
                withTimeout(5000) {detached.await()}
                withTimeout(1000) {Administration.session.logout()}
                assertTrue(Administration.session.login("fixture-admin".toCharArray()));release.complete(Unit)
                assertTrue(result.await().exceptionOrNull() is CatalogFailure);assertEquals(0,pins(root))
            } finally {release.complete(Unit)}
        } finally {release.complete(Unit);db.close();root.deleteRecursively()}
    }
    @Test fun changedDatasetGuardRefusesResultAndValidationFailureDoesNotBlockLiveCommands(): Unit=runBlocking {
        val root=root();val photos=ProductPhotoStore(root);val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            seed(db,root);val permit=AdminForms(this).permit();val current=AtomicBoolean(true)
            try {NativeSnapshotCapture.capture(db,photos,output(root),null,permit,
                checkpoint={if(it=="detached") current.set(false)},additionalGuard={check(current.get())});fail()} catch(_:IllegalStateException) {}
            assertEquals(0,pins(root));current.set(true)
            try {NativeSnapshotCapture.capture(db,photos,output(root),null,permit,checkpoint={if(it=="validating") {
                withTimeout(1000) {InstallationGate.write {db.withTransaction {assertEquals(1,db.catalog().allProducts().size)}}}
                throw IOException("validation failure")
            }});fail()} catch(_:IOException) {}
            assertEquals(0,pins(root));assertEquals("10",db.catalog().balance("p")!!.quantity)
        } finally {db.close();root.deleteRecursively()}
    }
    @Test fun onlyTwoDetachedWorkersAndCancelledQueuedCaptureNeverCreatesPin(): Unit=runBlocking {
        val root=root();val photos=ProductPhotoStore(root);val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        val release=CompletableDeferred<Unit>();val both=CompletableDeferred<Unit>();val count=AtomicInteger()
        try {
            seed(db,root);val permit=AdminForms(this).permit()
            val jobs=List(2) {async(Dispatchers.IO) {NativeSnapshotCapture.capture(db,photos,output(root),null,permit,checkpoint={
                if(it=="copying") {if(count.incrementAndGet()==2) both.complete(Unit);release.await()}
            })}}
            try {
                withTimeout(5000) {both.await()};assertEquals(2,pins(root));var metrics:NativeCaptureMetrics?=null
                val queued=launch(start=CoroutineStart.UNDISPATCHED) {NativeSnapshotCapture.capture(db,photos,output(root),null,permit,observe={metrics=it})}
                assertFalse(queued.isCompleted);queued.cancelAndJoin();assertEquals("cancelled",metrics!!.outcome);assertEquals(0L,metrics!!.gateHeldNanos)
                withTimeout(1000) {InstallationGate.write {}}
                release.complete(Unit);jobs.forEach {it.await()};assertEquals(0,pins(root))
            } finally {release.complete(Unit)}
        } finally {release.complete(Unit);db.close();root.deleteRecursively()}
    }
    @Test fun releaseFailureNeverReportsSuccessOrMasksPrimaryCancellation(): Unit=runBlocking {
        val root=root();val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            seed(db,root);val permit=AdminForms(this).permit();var metrics:NativeCaptureMetrics?=null
            val photos=ProductPhotoStore(root) {if(it=="pin:beforeRelease") throw IOException("fixture release failure")}
            try {NativeSnapshotCapture.capture(db,photos,output(root),null,permit,observe={metrics=it});fail()} catch(_:BackupFailure) {}
            assertEquals("failed",metrics!!.outcome);assertEquals(1,pins(root))
            try {NativeSnapshotCapture.capture(db,photos,output(root),null,permit,checkpoint={if(it=="copying") throw CancellationException("primary")});fail()}
            catch(e:CancellationException) {assertEquals("primary",e.message);assertTrue(e.suppressed.isNotEmpty())}
            assertEquals(2,pins(root));withTimeout(1000) {InstallationGate.write {}}
        } finally {db.close();root.deleteRecursively()}
    }
}

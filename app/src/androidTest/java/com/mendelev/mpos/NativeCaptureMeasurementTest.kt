package com.mendelev.mpos

import android.graphics.Bitmap
import android.os.Bundle
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.core.access.*
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.data.backup.*
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.data.media.ProductPhotoStore
import com.mendelev.mpos.domain.backup.*
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.sale.*
import com.mendelev.mpos.domain.workspace.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Synthetic private fixtures only; measures current barriers, never asserts a speed budget. */
class NativeCaptureMeasurementTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun root()=File(context.cacheDir,"capture-metrics-${UUID.randomUUID()}").apply {mkdir()}
    private fun jpeg(): ByteArray {
        val bitmap=Bitmap.createBitmap(600,600,Bitmap.Config.ARGB_8888)
        val random=java.util.Random(17);val colors=IntArray(600*600) {random.nextInt() or (0xff shl 24)}
        bitmap.setPixels(colors,0,600,0,0,600,600)
        return try {java.io.ByteArrayOutputStream().also {check(bitmap.compress(Bitmap.CompressFormat.JPEG,85,it))}.toByteArray()}
            finally {bitmap.recycle()}
    }
    private suspend fun seed(db:CatalogDatabase,photos:ProductPhotoStore,count:Int): List<String> {
        val bytes=jpeg();val ids=List(count) {"${UUID.randomUUID()}.jpg"}
        val catalog=CatalogRepository(db,photos);catalog.initialize()
        repeat(maxOf(1,count)) {i->
            val photo=ids.getOrNull(i)
            if(photo!=null) {photos.file(photo).parentFile!!.mkdirs();photos.file(photo).writeBytes(bytes);photos.file(photo).setLastModified(1)}
            catalog.saveProduct(ProductInput("p$i",null,"Товар $i",null,"1","1","10",null,true,"seed-$i",photoId=photo))
        }
        return ids
    }
    private fun output(root:File)=File(root,UUID.randomUUID().toString()).apply {mkdir()}
    private fun emit(count:Int,m:NativeCaptureMetrics,writerWait:Long,mode:String) {
        val j=JSONObject().put("mode",mode).put("photos",count).put("databaseBytes",m.databaseBytes).put("photoBytes",m.photoBytes).put("rows",m.rows)
            .put("writerWaitNs",writerWait).put("gateWaitNs",m.gateWaitNanos).put("gateHeldNs",m.gateHeldNanos).put("authorityWaitNs",m.authorityWaitNanos)
            .put("roomWaitNs",m.roomWaitNanos).put("cloneNs",m.cloneNanos).put("photoCopyNs",m.photosNanos).put("validationNs",m.validationNanos)
        InstrumentationRegistry.getInstrumentation().sendStatus(2,Bundle().apply {putString("stream","A03_BASELINE $j\n")})
    }
    @Test fun baselineForZeroSixteenAndSixtyFourPhotosPreservesFingerprint(): Unit=runBlocking {
        for(count in listOf(0,16,64)) {
            val root=root();val photos=ProductPhotoStore(root)
            val started=java.util.concurrent.atomic.AtomicReference<CompletableDeferred<Unit>?>(null)
            val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).setQueryCallback({sql,_->
                if(sql.startsWith("SELECT type,name,sql FROM sqlite_master")) started.get()?.complete(Unit)
            },java.util.concurrent.Executor {it.run()}).build()
            try {
                seed(db,photos,count);val permit=AdminForms(this).permit();var fingerprint:String?=null
                repeat(3) {iteration->
                    val modes=if(iteration%2==0) listOf("serialized","detached") else listOf("detached","serialized")
                    for(mode in modes) {
                    var metrics:NativeCaptureMetrics?=null
                    val signal=CompletableDeferred<Unit>();started.set(signal)
                    var writerTiming:InstallationGate.Timing?=null
                    val writer=async(Dispatchers.IO,start=CoroutineStart.UNDISPATCHED) {
                        withTimeout(5000) {signal.await()}
                        InstallationGate.measuredWrite({writerTiming=it}) {}
                    }
                    val files=if(mode=="detached") NativeSnapshotCapture.capture(db,photos,output(root),null,permit) {metrics=it}
                    else {
                        val trace=NativeCaptureTrace();var wait=0L;var held=0L
                        val files=InstallationGate.measuredWrite({wait=it.waitNanos;held=it.heldNanos}) {
                            val at=System.nanoTime()
                            Administration.session.authorized(permit) {
                                trace.authorityWait=System.nanoTime()-at;trace.requestRoom()
                                NativeSnapshotDatabase.capture(db,photos,output(root),null,trace)
                            }
                        }
                        metrics=NativeCaptureMetrics(wait,held,trace.authorityWait,trace.roomWait,trace.clone,trace.photos,trace.validation,
                            trace.rows,trace.databaseBytes,trace.photoBytes,trace.photoCount,"success")
                        files
                    }
                    writer.await();val writerWait=writerTiming!!.waitNanos
                    val m=metrics!!;assertEquals("success",m.outcome);assertEquals(count,m.photoCount);assertTrue(m.databaseBytes>0)
                    assertEquals(files.photos.values.sumOf {it.length()},m.photoBytes)
                    assertTrue(m.gateHeldNanos>=m.cloneNanos) // Detached photo/validation phases are no longer held by the gate.
                    assertTrue(m.gateWaitNanos>=0 && m.authorityWaitNanos>=0 && m.roomWaitNanos>=0)
                    val current=NativeSnapshotDatabase.fingerprint(files)
                    if(fingerprint==null) fingerprint=current else assertEquals(fingerprint,current)
                    emit(count,m,writerWait,mode)
                    }
                }
            } finally {db.close();root.deleteRecursively()}
        }
    }
    private fun paused(entered:CountDownLatch,release:CountDownLatch,pause:AtomicBoolean): CatalogDatabase =
        Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).setQueryCallback({sql,_->
            if(sql.startsWith("SELECT type,name,sql FROM sqlite_master") && pause.compareAndSet(true,false)) {
                entered.countDown();check(release.await(10,TimeUnit.SECONDS))
            }
        },java.util.concurrent.Executor {it.run()}).build()
    @Test fun currentCaptureBlocksSaleThenPreservesBothOriginalSnapshotAndCommittedSale(): Unit=runBlocking {
        val root=root();val photos=ProductPhotoStore(root);val entered=CountDownLatch(1);val release=CountDownLatch(1);val pause=AtomicBoolean(false)
        val db=paused(entered,release,pause)
        try {
            seed(db,photos,1)
            val work=WorkspaceRepository(db);work.initialize();val shifts=ShiftRepository(db);shifts.initializeCashierFixture()
            val s=shifts.snapshot();shifts.open("open",s.revision,null,s.ownerId)
            work.cart(CartAction.Add("p0",1,emptySet(),null,"line"),"add",work.snapshot().cart.sessionId)
            val w=work.snapshot();val active=shifts.snapshot()
            val checkout=CheckoutRepository(db).save(0,CheckoutDraft("sale",w.cart.sessionId,w.cartRevision,active.active!!.id,active.revision,active.ownerId,parts=listOf(PaymentInput("card",100))))
            val permit=AdminForms(this).permit();pause.set(true)
            val captured=async(Dispatchers.IO) {NativeSnapshotCapture.capture(db,photos,output(root),null,permit)}
            try {
                assertTrue(withContext(Dispatchers.IO) {entered.await(5,TimeUnit.SECONDS)})
                val started=CompletableDeferred<Unit>()
                val sale=async(Dispatchers.IO) {started.complete(Unit);SaleRepository(db).commit(checkout)}
                started.await();assertFalse(sale.isCompleted);release.countDown()
                val files=captured.await();val receipt=sale.await()
                assertEquals(0L,NativeSnapshotDatabase.validate(files).getValue("receipts"))
                assertNotNull(db.sales().receipt(receipt));assertEquals("9",db.catalog().balance("p0")!!.quantity)
                assertEquals(receipt,SaleRepository(db).commit(checkout));assertEquals(1,db.sales().history().size)
                assertTrue(files.photos.values.all {it.isFile})
            } finally {release.countDown()}
        } finally {release.countDown();db.close();root.deleteRecursively()}
    }
    @Test fun photoEditAndCleanupRespectPinnedSnapshotUntilItCompletes(): Unit=runBlocking {
        val root=root();val photos=ProductPhotoStore(root);val entered=CountDownLatch(1);val release=CountDownLatch(1);val pause=AtomicBoolean(false)
        val db=paused(entered,release,pause)
        try {
            val id=seed(db,photos,1).single();val expected=photos.file(id).readBytes();val permit=AdminForms(this).permit();pause.set(true)
            val captured=async(Dispatchers.IO) {NativeSnapshotCapture.capture(db,photos,output(root),null,permit)}
            try {
                assertTrue(withContext(Dispatchers.IO) {entered.await(5,TimeUnit.SECONDS)})
                val started=CompletableDeferred<Unit>()
                val cleanup=async(Dispatchers.IO) {
                    started.complete(Unit);db.withTransaction {db.openHelper.writableDatabase.execSQL("UPDATE products SET photoId=NULL")}
                    CatalogRepository(db,ProductPhotoStore(root)).cleanupPhotos()
                }
                started.await();assertFalse(cleanup.isCompleted);release.countDown()
                val files=captured.await();cleanup.await()
                CatalogRepository(db,ProductPhotoStore(root)).cleanupPhotos()
                assertFalse(photos.file(id).exists());assertArrayEquals(expected,files.photos.getValue(id).readBytes())
                assertEquals(1,NativeSnapshotDatabase.validate(files).getValue("products").toInt())
            } finally {release.countDown()}
        } finally {release.countDown();db.close();root.deleteRecursively()}
    }
    @Test fun cancelledWaiterAndFailedCaptureReleaseLocksAndKeepSource(): Unit=runBlocking {
        val root=root();val photos=ProductPhotoStore(root);val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val id=seed(db,photos,1).single();val permit=AdminForms(this).permit()
            val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
            val blocker=launch {InstallationGate.write {entered.complete(Unit);release.await()}}
            entered.await();var cancelled:NativeCaptureMetrics?=null
            val waiting=launch(start=CoroutineStart.UNDISPATCHED) {NativeSnapshotCapture.capture(db,photos,output(root),null,permit) {cancelled=it}}
            try {waiting.cancelAndJoin();assertEquals("cancelled",cancelled!!.outcome);assertEquals(0L,cancelled!!.gateHeldNanos)}
            finally {release.complete(Unit);blocker.join()}
            photos.file(id).delete();var failed:NativeCaptureMetrics?=null
            try {NativeSnapshotCapture.capture(db,photos,output(root),null,permit) {failed=it};fail()} catch(_:CatalogFailure) {}
            assertEquals("failed",failed!!.outcome);assertEquals(id,db.catalog().allProducts().single().photoId)
            withTimeout(1000) {InstallationGate.write {Administration.session.authorized(permit) {db.withTransaction {assertEquals(1,db.catalog().allProducts().size)}}}}
        } finally {db.close();root.deleteRecursively()}
    }
}

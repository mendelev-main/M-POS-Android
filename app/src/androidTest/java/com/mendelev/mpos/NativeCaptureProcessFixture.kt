package com.mendelev.mpos

import android.graphics.Bitmap
import android.os.Bundle
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.core.access.*
import com.mendelev.mpos.data.backup.*
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.data.media.ProductPhotoStore
import com.mendelev.mpos.data.recovery.AppDataset
import com.mendelev.mpos.domain.catalog.ProductInput
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch

/** A process-killed private capture, independent of the user's working DB/active generation. */
internal object NativeCaptureProcessFixture {
    suspend fun run(mode:String,fixture:String,phase:String):String {
        require(UUID.fromString(fixture).toString()==fixture)
        require(mode in setOf("seed","verify") && phase in setOf("detached","validating"))
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(context.cacheDir,"native-capture-process-$fixture")
        val media=File(root,"media");val metadata=File(root,"fixture.json")
        val database=File(root,"source.db")
        if(mode=="seed") {
            check(!root.exists() && root.mkdir());check(media.mkdir())
            val photos=ProductPhotoStore(media)
            fun photo():String {
                val id="${UUID.randomUUID()}.jpg";val file=photos.file(id);file.parentFile!!.mkdirs()
                val bitmap=Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888)
                try {file.outputStream().use {check(bitmap.compress(Bitmap.CompressFormat.JPEG,80,it))}} finally {bitmap.recycle()}
                check(file.setLastModified(1));return id
            }
            val pinned=photo();val unused=photo()
            val db=Room.databaseBuilder(context,CatalogDatabase::class.java,database.path).build()
            try {
                Administration.session=AdminSession(PasswordVerifier {true});Administration.session.login("fixture-only".toCharArray())
                val catalog=CatalogRepository(db,photos);catalog.initialize()
                catalog.saveProduct(ProductInput("p",null,"Fixture",null,"1","1","10",null,true,"seed",photoId=pinned))
                metadata.writeText(JSONObject().put("pinned",pinned).put("unused",unused).put("process",AppDataset.runtime.processId).toString())
                val snapshot=File(root,"snapshot").apply {check(mkdir())}
                NativeSnapshotCapture.capture(db,photos,snapshot,null,AdminForms(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.currentCoroutineContext())).permit(),checkpoint={at->
                    if(at==phase) {
                        InstrumentationRegistry.getInstrumentation().sendStatus(2,Bundle().apply {putString("stream","NATIVE CAPTURE PHASE READY\n")})
                        CountDownLatch(1).await() // Host deliberately stops the debug process here.
                    }
                })
                File(root,"success.marker").writeText("success")
                error("seed must be interrupted")
            } finally {db.close()}
        }
        val db=Room.databaseBuilder(context,CatalogDatabase::class.java,database.path).build()
        try {
            val saved=JSONObject(metadata.readText());check(saved.getString("process")!=AppDataset.runtime.processId)
            check(!File(root,"success.marker").exists())
            check(db.catalog().allProducts().single().photoId==saved.getString("pinned"))
            check(db.catalog().balance("p")!!.quantity=="10" && db.sales().history().isEmpty())
            val photos=ProductPhotoStore(media);photos.cleanup(emptySet())
            check(photos.file(saved.getString("pinned")).isFile);check(!photos.file(saved.getString("unused")).exists())
            check(File(File(root,"snapshot"),"database.sqlite").isFile)
            if(phase=="validating") {
                val target=File(root,"snapshot/database.sqlite")
                NativeSnapshotDatabase.validate(com.mendelev.mpos.domain.backup.NativeBackupFiles(target,
                    NativeSnapshotDatabase.referencedPhotos(target).associateWith {File(root,"snapshot/$it")},0))
            }
            return "NATIVE CAPTURE VERIFY PASSED: $phase"
        } finally {db.close();check(root.deleteRecursively())}
    }
}

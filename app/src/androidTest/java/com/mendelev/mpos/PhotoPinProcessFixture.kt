package com.mendelev.mpos

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.data.media.*
import com.mendelev.mpos.data.recovery.AppDataset
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch

/** Explicit two-process adapter, not a UI test. Its caller force-stops only the debug fixture process. */
internal object PhotoPinProcessFixture {
    fun run(mode:String,fixture:String,phase:String):String {
        require(UUID.fromString(fixture).toString()==fixture)
        require(mode in setOf("seed","verify") && phase in setOf("written","published"))
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(context.cacheDir,"photo-pin-process-$fixture")
        val metadata=File(root,"fixture.json")
        if(mode=="seed") {
            check(!root.exists() && root.mkdir())
            val photos=File(root,"product-photos").apply {check(mkdir())}
            fun photo():String="${UUID.randomUUID()}.jpg".also {id->File(photos,id).apply {writeBytes(byteArrayOf(1,2,3));check(setLastModified(1))}}
            val pinned=photo();val unused=photo()
            metadata.writeText(JSONObject().put("pinned",pinned).put("unused",unused).put("process",AppDataset.runtime.processId).toString())
            PhotoPinRegistry(root) {at->if(at==phase) {
                InstrumentationRegistry.getInstrumentation().sendStatus(2,Bundle().apply {putString("stream","PHOTO PIN PHASE READY\n")})
                CountDownLatch(1).await() // Deliberately killed by the host at this durable boundary.
            }}.acquire(setOf(pinned),PhotoPinOwner.direct())
            error("seed must be interrupted")
        }
        try {
            val saved=JSONObject(metadata.readText())
            check(saved.getString("process")!=AppDataset.runtime.processId) {"A new process is required"}
            val store=ProductPhotoStore(root)
            store.cleanup(emptySet())
            check(store.file(saved.getString("pinned")).isFile)
            check(store.file(saved.getString("unused")).exists()==(phase=="written"))
            // Published pin keeps only its references. Incomplete .new disables all deletion.
            return "PHOTO PIN VERIFY PASSED: $phase"
        } finally {check(root.deleteRecursively())}
    }
}

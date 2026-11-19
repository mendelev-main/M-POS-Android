package com.mendelev.mpos

import android.net.Uri
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.core.access.AdminForms
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.data.backup.*
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.data.media.ProductPhotoStore
import com.mendelev.mpos.data.recovery.NativeRestoreValidator
import com.mendelev.mpos.domain.backup.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.warehouse.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class PostedReceivingRecordMigrationTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private suspend fun prepare(db: CatalogDatabase,key: String): ReceivingPostCommand {
        val d=standaloneInvoice(db,key,openShift=true)
        val s=ReceivingRepository(db).snapshot()
        val revision=s.records.find {it.orderId==d.key}?.revision ?: 0
        ReceivingRepository(db).commit(ReceivingCommand("save-$key",s.ownerId,d.key,revision,d))
        return ReceivingPostCommand("post-$key",s.ownerId,revision+1,d,false)
    }
    @Test fun allLegacyVersionsPreservePoliciesStockResultsAndPromoteWithoutReposting(): Unit=runBlocking {
        for(version in 1..4) {
            val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
            try {
                val original=seedLegacyPostedReceiving(db)
                val doc=db.workspace().document(PostedReceivingCodec.KEY)!!
                if(version!=1) db.workspace().put(doc.copy(payload=JSONObject(PostedReceivingCodec.encode(listOf(original))).put("version",version).toString()))
                val rows=PostedReceivingStore(db).all();assertEquals(1,rows.single().costPolicy)
                assertEquals(rows.single(),PostedReceivingStore(db).find(original.id));assertNull(PostedReceivingStore(db).find("missing"))
                val beforeDocs=db.workspace().documents();val balances=db.catalog().allBalances();val products=db.catalog().allProducts();val moves=db.catalog().movements()
                val result=db.catalog().result(original.commandId)
                assertEquals(original.id,ReceivingPostingRepository(db).commit(original.command()));assertEquals(beforeDocs,db.workspace().documents())
                for(failAt in 1..2) {
                    var writes=0
                    assertTrue(runCatching {db.withTransaction {PostedReceivingRecordStore(db).promoteLegacy {if(++writes==failAt) error("migration fault")}}}.isFailure)
                    assertEquals(beforeDocs,db.workspace().documents());assertEquals(balances,db.catalog().allBalances())
                }
                PostedReceivingRecordStore(db).upgradeOnStartup()
                assertEquals(rows,PostedReceivingStore(db).all());assertEquals(rows.single(),PostedReceivingStore(db).find(original.id));assertNull(PostedReceivingStore(db).find("missing"));assertEquals(balances,db.catalog().allBalances());assertEquals(products,db.catalog().allProducts());assertEquals(moves,db.catalog().movements());assertEquals(result,db.catalog().result(original.commandId))
                val marker=db.workspace().document(PostedReceivingCodec.KEY)!!;assertEquals(doc.revision,marker.revision);assertEquals(5,JSONObject(marker.payload).getInt("version"))
                val promoted=db.workspace().documents()
                InstallationGate.prepare("receiving-migration-installer") {}
                try {PostedReceivingRecordStore(db).upgradeOnStartup()} finally {InstallationGate.release("receiving-migration-installer")}
                assertEquals(original.id,ReceivingPostingRepository(db).commit(original.command()));assertEquals(promoted,db.workspace().documents())
            } finally {db.close()}
        }
    }
    @Test fun reopenAppendAndBackupRoundtripKeepHistoricalInvoiceExactly(): Unit=runBlocking {
        val root=File(context.cacheDir,"receiving-record-${UUID.randomUUID()}").apply {mkdir()};val name=File(root,"source.db").path
        var db=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build();var clone: CatalogDatabase?=null
        try {
            val c1=prepare(db,"first");val repo=ReceivingPostingRepository(db);repo.commit(c1)
            val old=repo.history();val rootDoc=db.workspace().document(PostedReceivingCodec.KEY)!!
            db.workspace().postedReceivingRecordDocuments().forEach {db.workspace().delete(it.id)}
            db.workspace().put(rootDoc.copy(payload=PostedReceivingCodec.encode(old)))
            val photos=ProductPhotoStore(root)
            val legacySnapshot=NativeSnapshotDatabase.capture(db,photos,File(root,"legacy").apply {mkdir()})
            NativeRestoreValidator.validate(context,legacySnapshot,File(root,"check-legacy").apply {mkdir()})
            val oldProducts=db.catalog().allProducts();val oldBalances=db.catalog().allBalances();val oldDocs=db.workspace().documents()
            db.close();db=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build()
            assertEquals(old,ReceivingPostingRepository(db).history());assertEquals(oldDocs,db.workspace().documents())
            PostedReceivingRecordStore(db).upgradeOnStartup()
            assertEquals(oldProducts,db.catalog().allProducts());assertEquals(oldBalances,db.catalog().allBalances())
            val immutable=db.workspace().postedReceivingRecordDocuments().single()
            val c2=prepare(db,"second")
            ReceivingPostingRepository(db).commit(c2)
            assertEquals(immutable,db.workspace().document(immutable.id))
            assertEquals(old.single(),PostedReceivingStore(db).all().first())
            assertEquals(2,PostedReceivingStore(db).all().size)
            val output=File(root,"copy.mposnative");val p=AdminForms(this).permit()
            p.write {NativeBackupRepository(context,db,photos).export(Uri.fromFile(output).toString())}
            val clear=File(root,"copy.zip");ProtectedNativeBackup.open(output,clear,"fixture-admin".toCharArray())
            val extracted=clear.inputStream().use {NativeBackupArchive.read(it,File(root,"extract").apply {mkdir()})}
            NativeRestoreValidator.validate(context,extracted,File(root,"check-new").apply {mkdir()})
            clone=Room.databaseBuilder(context,CatalogDatabase::class.java,File(root,"clone.db").path).createFromFile(extracted.database).build()
            assertEquals(PostedReceivingStore(db).all(),PostedReceivingStore(clone!!).all())
            assertEquals(db.catalog().allBalances(),clone!!.catalog().allBalances());assertEquals(db.catalog().allProducts(),clone!!.catalog().allProducts())
            val facts=clone!!.workspace().documents();val moves=clone!!.catalog().movements()
            assertEquals(ReceivingPostingRepository(clone!!).outcome(c1),ReceivingPostingRepository(clone!!).commit(c1))
            assertEquals(ReceivingPostingRepository(clone!!).outcome(c2),ReceivingPostingRepository(clone!!).commit(c2))
            assertEquals(facts,clone!!.workspace().documents());assertEquals(moves,clone!!.catalog().movements())
            val firstId=ReceivingPostingRepository(clone!!).outcome(c1)!!
            clone!!.workspace().delete(PostedReceivingRecordStore.PREFIX+firstId)
            try {ReceivingPostingRepository(clone!!).outcome(c1);fail()} catch(e:CatalogFailure) {assertEquals("receivingsFormat",e.kind)}
            assertEquals(moves,clone!!.catalog().movements());assertEquals(db.catalog().allBalances(),clone!!.catalog().allBalances())
        } finally {clone?.close();db.close();root.deleteRecursively()}
    }
    @Test fun everyWriteOfLegacyPromotionAndNewReceiptRollsBackTogether(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            seedLegacyPostedReceiving(db);val next=prepare(db,"next")
            val docs=db.workspace().documents();val balances=db.catalog().allBalances();val products=db.catalog().allProducts();val moves=db.catalog().movements()
            // Standalone: stock/cost3 + migrated row1 + new row/marker2 + draft/result/audit3.
            for(failAt in 1..9) {
                var writes=0
                assertTrue(runCatching {ReceivingPostingRepository(db,afterWrite={if(++writes==failAt) error("post fault")}).commit(next)}.isFailure)
                assertEquals(docs,db.workspace().documents());assertEquals(balances,db.catalog().allBalances());assertEquals(products,db.catalog().allProducts());assertEquals(moves,db.catalog().movements());assertNull(db.catalog().result(next.commandId))
            }
            assertTrue(runCatching {ReceivingPostingRepository(db,afterCommit={error("lost reply")}).commit(next)}.isFailure)
            val committed=db.workspace().documents();val committedBalances=db.catalog().allBalances()
            val repo=ReceivingPostingRepository(db);assertEquals(repo.outcome(next),repo.commit(next));assertEquals(committed,db.workspace().documents());assertEquals(committedBalances,db.catalog().allBalances())
        } finally {db.close()}
    }
    @Test fun multiMegabyteLegacyHistoryAndCorruptionChecks(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val d=standaloneInvoice(db,"large-history")
            val owner=db.catalog().config()!!.ownerId
            val records=(0 until 3000).map {i->PostedReceiving("r$i","c$i",owner,i.toLong(),1,d.copy(id="invoice-$i"),false)}
            val json=PostedReceivingCodec.encode(records);assertTrue(json.toByteArray().size>2*1024*1024)
            db.workspace().put(WorkspaceDocument(PostedReceivingCodec.KEY,3000,json))
            assertEquals(records,PostedReceivingStore(db).all())
            val balance=db.catalog().allBalances();val product=db.catalog().allProducts()
            PostedReceivingRecordStore(db).upgradeOnStartup()
            assertEquals(records,PostedReceivingStore(db).all());assertEquals(balance,db.catalog().allBalances());assertEquals(product,db.catalog().allProducts())
            assertTrue(db.workspace().document(PostedReceivingCodec.KEY)!!.payload.length<100)
            val doc=db.workspace().postedReceivingRecordDocuments().first();db.workspace().delete(doc.id)
            try {PostedReceivingStore(db).all();fail()} catch(e:CatalogFailure) {assertEquals("receivingsFormat",e.kind)}
            db.workspace().put(doc)
            val marker=db.workspace().document(PostedReceivingCodec.KEY)!!
            db.workspace().put(marker.copy(payload=JSONObject(marker.payload).put("items",org.json.JSONArray()).toString()))
            try {PostedReceivingStore(db).all();fail()} catch(e:CatalogFailure) {assertEquals("receivingsFormat",e.kind)}
            db.workspace().put(marker.copy(payload=PostedReceivingCodec.encode(emptyList())))
            try {PostedReceivingStore(db).all();fail()} catch(e:CatalogFailure) {assertEquals("receivingsFormat",e.kind)}
            assertEquals(3000,db.workspace().postedReceivingRecordDocuments().size)
        } finally {db.close()}
    }
}

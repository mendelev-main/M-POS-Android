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
import com.mendelev.mpos.domain.warehouse.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class InventoryRecordMigrationTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private suspend fun seed(db: CatalogDatabase): List<InventoryCommand> {
        standaloneInvoice(db,"inventory-record")
        val r=InventoryRepository(db,generation="fixture");val commands=mutableListOf<InventoryCommand>()
        suspend fun send(id: String,a: InventoryAction) {
            val s=r.snapshot();val c=InventoryCommand(id,s.ownerId,s.revision,a);r.commit(c);commands+=c
        }
        val p=r.snapshot().products.single {it.id=="p-inventory-record"}
        send("configure",InventoryAction.Configure(InventoryConfig(true,"monthly",setOf(p.id))))
        send("start-closed",InventoryAction.Start("closed","scheduled"))
        send("count-closed",InventoryAction.Count("closed",p,"8","fixture"))
        send("fix-closed",InventoryAction.Fix("closed",p.id,"fixture"))
        send("correct-closed",InventoryAction.Correct("closed",p.id,"8","9"))
        send("finish-closed",InventoryAction.Finish("closed",false))
        send("start-cancelled",InventoryAction.Start("cancelled","adhoc"))
        send("count-cancelled",InventoryAction.Count("cancelled",r.snapshot().products.single {it.id==p.id},"0,0004","fixture"))
        send("finish-cancelled",InventoryAction.Finish("cancelled",true))
        send("start-active",InventoryAction.Start("active","adhoc"))
        send("count-active",InventoryAction.Count("active",r.snapshot().products.single {it.id==p.id},"7.125","fixture"))
        val s=r.snapshot()
        db.workspace().inventoryRecordDocuments().forEach {db.workspace().delete(it.id)}
        db.workspace().put(WorkspaceDocument(InventoryCodec.KEY,s.revision,InventoryCodec.encode(s.document)))
        return commands
    }
    @Test fun allLegacyVersionsKeepDraftHistoryCorrectionsAndRevisionsWithoutReplayingStock(): Unit=runBlocking {
        for(version in 1..4) {
            val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
            try {
                val commands=seed(db);val raw=db.workspace().document(InventoryCodec.KEY)!!
                val j=JSONObject(raw.payload).put("version",version)
                if(version<=2) j.remove("history")
                if(version==1) j.getJSONObject("draft").remove("counts")
                db.workspace().put(raw.copy(payload=j.toString()))
                val expected=InventoryCodec.decode(j.toString())
                val docs=db.workspace().documents();val products=db.catalog().allProducts();val balances=db.catalog().allBalances();val moves=db.catalog().movements()
                assertEquals(expected,InventoryRecordStore(db).state().document);assertEquals(docs,db.workspace().documents())
                for(failAt in 1..expected.history.size+1) {
                    var writes=0
                    assertTrue(runCatching {db.withTransaction {InventoryRecordStore(db).promoteLegacy {if(++writes==failAt) error("migration")}}}.isFailure)
                    assertEquals(docs,db.workspace().documents());assertEquals(balances,db.catalog().allBalances())
                }
                InventoryRecordStore(db).upgradeOnStartup()
                val s=InventoryRecordStore(db).state();assertEquals(raw.revision,s.revision);assertEquals(expected,s.document)
                assertEquals(products,db.catalog().allProducts());assertEquals(balances,db.catalog().allBalances());assertEquals(moves,db.catalog().movements())
                val promoted=db.workspace().documents()
                InstallationGate.prepare("inventory-migration") {}
                try {InventoryRecordStore(db).upgradeOnStartup()} finally {InstallationGate.release("inventory-migration")}
                // Replay stored commands does not promote or mutate financial facts again.
                for(c in commands) assertNotNull(InventoryRepository(db).commit(c))
                assertEquals(promoted,db.workspace().documents());assertEquals(moves,db.catalog().movements())
                if(version==4) {
                    // Editing a live count must succeed even when writes to immutable history are forbidden.
                    db.openHelper.writableDatabase.execSQL("CREATE TRIGGER history_immutable BEFORE INSERT ON workspace_documents WHEN NEW.id LIKE 'inventory-entry:%' BEGIN SELECT RAISE(ABORT,'history immutable'); END")
                    val live=InventoryRepository(db,generation="fixture").snapshot()
                    InventoryRepository(db,generation="fixture").commit(InventoryCommand("edit-raw",live.ownerId,live.revision,InventoryAction.Count("active",live.products.single {it.id=="p-inventory-record"},"6.25","fixture")))
                    assertEquals(expected.history,InventoryRecordStore(db).state().document.history)
                    assertEquals("6.25",InventoryRecordStore(db).state().document.draft!!.counts.single().raw)
                    assertEquals(balances,db.catalog().allBalances())
                    db.openHelper.writableDatabase.execSQL("DROP TRIGGER history_immutable")
                }
                val current=InventoryRepository(db,generation="new-process").snapshot()
                if(version!=1) assertTrue(runCatching {InventoryRepository(db,generation="new-process").commit(InventoryCommand("stale-fix",current.ownerId,current.revision,InventoryAction.Fix("active","p-inventory-record","fixture")))}.isFailure)
            } finally {db.close()}
        }
    }
    @Test fun everyLegacyPromotionAndStockFixWriteRollsBackAndLostReplyIsIdempotent(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            seed(db);val r=InventoryRepository(db,generation="fixture");val s=r.snapshot()
            val c=InventoryCommand("new-fix",s.ownerId,s.revision,InventoryAction.Fix("active","p-inventory-record","fixture"))
            val docs=db.workspace().documents();val balances=db.catalog().allBalances();val moves=db.catalog().movements()
            // Two ledger/balance writes + two migrated records + head/result/audit.
            for(failAt in 1..7) {
                var n=0
                assertTrue(runCatching {InventoryRepository(db,generation="fixture",afterWrite={if(++n==failAt) error("fix")}).commit(c)}.isFailure)
                assertEquals(docs,db.workspace().documents());assertEquals(balances,db.catalog().allBalances());assertEquals(moves,db.catalog().movements());assertNull(db.catalog().result(c.commandId))
            }
            assertTrue(runCatching {InventoryRepository(db,generation="fixture",afterCommit={error("lost reply")}).commit(c)}.isFailure)
            val fixed=db.workspace().documents();val stock=db.catalog().allBalances()
            assertEquals("active",r.outcome(c));assertEquals("active",r.commit(c));assertEquals(fixed,db.workspace().documents());assertEquals(stock,db.catalog().allBalances())
            val immutable=db.workspace().inventoryRecordDocuments()
            val next=r.snapshot();r.commit(InventoryCommand("finish-active",next.ownerId,next.revision,InventoryAction.Finish("active",false)))
            assertEquals(immutable,db.workspace().inventoryRecordDocuments().filter {it.id in immutable.map {d->d.id}})
            assertEquals(3,r.snapshot().document.history.size);assertEquals(stock,db.catalog().allBalances())
        } finally {db.close()}
    }
    @Test fun diskReopenAndBothBackupFormatsKeepActiveAndClosedCounts(): Unit=runBlocking {
        val root=File(context.cacheDir,"inventory-record-${UUID.randomUUID()}").apply {mkdir()};val name=File(root,"source.db").path
        var db=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build();var clone: CatalogDatabase?=null
        try {
            val commands=seed(db);val before=InventoryRecordStore(db).state();val balances=db.catalog().allBalances();val moves=db.catalog().movements()
            val photos=ProductPhotoStore(root)
            val legacy=NativeSnapshotDatabase.capture(db,photos,File(root,"legacy").apply {mkdir()})
            NativeRestoreValidator.validate(context,legacy,File(root,"check-old").apply {mkdir()})
            db.close();db=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build()
            InventoryRecordStore(db).upgradeOnStartup();assertEquals(before,InventoryRecordStore(db).state())
            val output=File(root,"backup.mposnative");AdminForms(this).permit().write {NativeBackupRepository(context,db,photos).export(Uri.fromFile(output).toString())}
            val clear=File(root,"copy.zip");ProtectedNativeBackup.open(output,clear,"fixture-admin".toCharArray())
            val extracted=clear.inputStream().use {NativeBackupArchive.read(it,File(root,"extract").apply {mkdir()})}
            NativeRestoreValidator.validate(context,extracted,File(root,"check-new").apply {mkdir()})
            clone=Room.databaseBuilder(context,CatalogDatabase::class.java,File(root,"clone.db").path).createFromFile(extracted.database).build()
            assertEquals(before,InventoryRecordStore(clone!!).state());assertEquals(balances,clone!!.catalog().allBalances());assertEquals(moves,clone!!.catalog().movements())
            val docs=clone!!.workspace().documents()
            commands.forEach {InventoryRepository(clone!!).commit(it)}
            assertEquals(docs,clone!!.workspace().documents());assertEquals(moves,clone!!.catalog().movements())
        } finally {clone?.close();db.close();root.deleteRecursively()}
    }
    @Test fun multiMegabyteHistoryPromotesAndRejectsMissingMixedOrInvalidOrdinals(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            seed(db);val old=InventoryRecordStore(db).state();val sample=old.document.history.first()
            val rows=(0 until 2200).map {i->sample.copy(draft=sample.draft.copy(id="closed-$i"),commandId="close-$i")}
            val d=old.document.copy(history=rows);val json=InventoryCodec.encode(d);assertTrue(json.toByteArray().size>2*1024*1024)
            db.workspace().put(WorkspaceDocument(InventoryCodec.KEY,old.revision,json))
            assertEquals(d,InventoryRecordStore(db).state().document)
            val balances=db.catalog().allBalances();val moves=db.catalog().movements()
            InventoryRecordStore(db).upgradeOnStartup();assertEquals(d,InventoryRecordStore(db).state().document)
            val marker=db.workspace().document(InventoryCodec.KEY)!!;assertTrue(marker.payload.length<4000)
            val first=db.workspace().inventoryRecordDocuments().first();db.workspace().delete(first.id)
            assertTrue(runCatching {InventoryRecordStore(db).state()}.isFailure);db.workspace().put(first)
            db.workspace().put(first.copy(payload=JSONObject(first.payload).put("ordinal",999999).toString()))
            assertTrue(runCatching {InventoryRecordStore(db).state()}.isFailure);db.workspace().put(first)
            db.workspace().put(marker.copy(payload=InventoryCodec.encode(d.copy(history=emptyList()))))
            assertTrue(runCatching {InventoryRecordStore(db).state()}.isFailure)
            assertEquals(2200,db.workspace().inventoryRecordDocuments().size);assertEquals(balances,db.catalog().allBalances());assertEquals(moves,db.catalog().movements())
        } finally {db.close()}
    }
}

package com.mendelev.mpos

import android.net.Uri
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.core.access.AdminForms
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.data.backup.*
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.data.recovery.NativeRestoreValidator
import com.mendelev.mpos.data.media.ProductPhotoStore
import com.mendelev.mpos.domain.backup.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.shift.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class ShiftCashRecordMigrationTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private suspend fun open(db: CatalogDatabase): ShiftRepository {
        val shifts=ShiftRepository(db);shifts.initializeCashierFixture();val s=shifts.snapshot()
        shifts.open("open",s.revision,null,s.ownerId);return shifts
    }
    private suspend fun command(shifts: ShiftRepository,id: String,amount: Long=100): ShiftCashCommand {
        val s=shifts.snapshot();return ShiftCashCommand(id,s.active!!.id,s.revision,s.ownerId,"deposit",amount,"Размен")
    }
    private suspend fun legacy(db: CatalogDatabase,shifts: ShiftRepository): List<ShiftCashMovement> {
        val cash=ShiftCashRepository(db)
        cash.commit(command(shifts,"one"));cash.commit(command(shifts,"two",200))
        val rows=ShiftCashCodec.all(db);val doc=db.workspace().document(ShiftCashCodec.KEY)!!
        db.workspace().documentsByPrefix(ShiftCashRecordStore.PREFIX).forEach {db.workspace().delete(it.id)}
        db.workspace().put(doc.copy(payload=ShiftCashCodec.encode(rows)))
        return rows
    }
    @Test fun oldFormatReopensPromotesAtomicallyAndRoundtripsBothBackupFormats(): Unit=runBlocking {
        val root=File(context.cacheDir,"cash-migration-${UUID.randomUUID()}").apply {mkdir()}
        val name=File(root,"working.db").path;var db=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build()
        var clone: CatalogDatabase?=null
        try {
            val shifts=open(db);val original=legacy(db,shifts);val before=shifts.snapshot();val beforeDocs=db.workspace().documents()
            val results=original.associate {it.command.commandId to db.catalog().result(it.command.commandId)}
            val photos=ProductPhotoStore(root)
            val old=NativeSnapshotDatabase.capture(db,photos,File(root,"old-snapshot").apply {mkdir()})
            NativeRestoreValidator.validate(context,old,File(root,"validate-old").apply {mkdir()})
            assertEquals(beforeDocs,db.workspace().documents()) // validation must not upgrade a frozen candidate
            db.close();db=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build()
            val reopened=ShiftRepository(db);assertEquals(before,reopened.snapshot());assertEquals(original,ShiftCashCodec.all(db))
            val cash=ShiftCashRepository(db)
            original.forEach {assertEquals(it.id,cash.commit(it.command))};assertEquals(beforeDocs,db.workspace().documents())
            ShiftCashRecordStore(db).upgradeOnStartup()
            assertEquals(before,reopened.snapshot());assertEquals(original,ShiftCashCodec.all(db))
            val promoted=db.workspace().documents()
            InstallationGate.prepare("migration-test-installer") {}
            try {ShiftCashRecordStore(db).upgradeOnStartup()} finally {InstallationGate.release("migration-test-installer")}
            assertEquals(promoted,db.workspace().documents())
            db.withTransaction {ShiftCashRecordStore(db).promoteLegacy()};assertEquals(promoted,db.workspace().documents())
            cash.commit(command(reopened,"three",50))
            assertEquals(350L,reopened.snapshot().currentCash)
            assertEquals(2,JSONObject(db.workspace().document(ShiftCashCodec.KEY)!!.payload).getInt("version"))
            assertEquals(original,ShiftCashCodec.all(db).take(2))
            results.forEach {(id,result)->assertEquals(result,db.catalog().result(id))}
            val frozen=db.workspace().documentsByPrefix(ShiftCashRecordStore.PREFIX).associate {it.id to it.payload}
            cash.commit(command(reopened,"four",25))
            assertTrue(frozen.all {(id,payload)->db.workspace().document(id)!!.payload==payload})
            val permit=AdminForms(this).permit();val file=File(root,"new.mposnative")
            permit.write {NativeBackupRepository(context,db,photos).export(Uri.fromFile(file).toString())}
            val clear=File(root,"new.zip");ProtectedNativeBackup.open(file,clear,"fixture-admin".toCharArray())
            val extracted=clear.inputStream().use {NativeBackupArchive.read(it,File(root,"extracted").apply {mkdir()})}
            NativeRestoreValidator.validate(context,extracted,File(root,"validate-new").apply {mkdir()})
            clone=Room.databaseBuilder(context,CatalogDatabase::class.java,File(root,"clone.db").path).createFromFile(extracted.database).build()
            assertEquals(ShiftCashCodec.all(db),ShiftCashCodec.all(clone!!));assertEquals(375L,ShiftRepository(clone!!).snapshot().currentCash)
            val documents=clone!!.workspace().documents()
            ShiftCashCodec.all(clone!!).forEach {assertEquals(it.id,ShiftCashRepository(clone!!).commit(it.command))}
            assertEquals(documents,clone!!.workspace().documents())
        } finally {clone?.close();db.close();root.deleteRecursively()}
    }
    @Test fun everyPromotionWriteRollsBackAndBrokenMixedOrMissingRecordsAreRefused(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val shifts=open(db);legacy(db,shifts)
            val before=db.workspace().documents();val state=shifts.snapshot();val c=command(shifts,"new")
            for(failAt in 1..3) {
                var writes=0
                assertTrue(runCatching {db.withTransaction {ShiftCashRecordStore(db).promoteLegacy {if(++writes==failAt) error("startup fault")}}}.isFailure)
                assertEquals(before,db.workspace().documents());assertEquals(state,shifts.snapshot())
            }
            // Two old rows + new row + marker + register + result + audit.
            for(failAt in 1..7) {
                var writes=0
                assertTrue(runCatching {ShiftCashRepository(db,afterWrite={if(++writes==failAt) error("fault")}).commit(c)}.isFailure)
                assertEquals(before,db.workspace().documents());assertEquals(state,shifts.snapshot());assertNull(db.catalog().result("new"))
            }
            assertTrue(runCatching {ShiftCashRepository(db,afterCommit={error("lost reply")}).commit(c)}.isFailure)
            val snapshot=shifts.snapshot();val docs=db.workspace().documents()
            assertEquals(ShiftCashRepository(db).outcome(c),ShiftCashRepository(db).commit(c));assertEquals(snapshot,shifts.snapshot());assertEquals(docs,db.workspace().documents())
            val record=db.workspace().documentsByPrefix(ShiftCashRecordStore.PREFIX).first()
            db.workspace().delete(record.id)
            try {ShiftCashCodec.all(db);fail()} catch(e:CatalogFailure) {assertEquals("cashFormat",e.kind)}
            db.workspace().put(record)
            val marker=db.workspace().document(ShiftCashCodec.KEY)!!
            db.workspace().put(marker.copy(payload=ShiftCashCodec.encode(emptyList())))
            try {ShiftCashCodec.all(db);fail()} catch(e:CatalogFailure) {assertEquals("cashFormat",e.kind)}
            assertEquals(3,db.workspace().documentsByPrefix(ShiftCashRecordStore.PREFIX).size)
        } finally {db.close()}
    }
    @Test fun multiMegabyteLegacyRootIsReadAsIndividualRowsWithoutCursorWindowBlob(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val shifts=open(db);val s=shifts.snapshot()
            val rows=(0 until 6000).map {i->ShiftCashMovement("legacy-$i",ShiftCashCommand("cmd-$i",s.active!!.id,i.toLong(),s.ownerId,"deposit",1,"x".repeat(300)),s.active!!.openedAt,i.toLong(),i+1L)}
            val payload=ShiftCashCodec.encode(rows);assertTrue(payload.toByteArray().size>2*1024*1024)
            db.workspace().put(WorkspaceDocument(ShiftCashCodec.KEY,6000,payload))
            assertEquals(rows,ShiftCashCodec.all(db));assertEquals(6000L,shifts.snapshot().currentCash)
            db.withTransaction {ShiftCashRecordStore(db).promoteLegacy()}
            assertEquals(rows,ShiftCashCodec.all(db));assertEquals(6000L,shifts.snapshot().currentCash)
            ShiftCashRepository(db).commit(command(shifts,"next",1))
            assertEquals(6001L,shifts.snapshot().currentCash)
            assertEquals(6001,db.workspace().documentsByPrefix(ShiftCashRecordStore.PREFIX).size)
            assertTrue(db.workspace().document(ShiftCashCodec.KEY)!!.payload.length<100)
        } finally {db.close()}
    }
}

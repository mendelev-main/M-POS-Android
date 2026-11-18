package com.mendelev.mpos

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.data.backup.NativeSnapshotDatabase
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.data.media.ProductPhotoStore
import com.mendelev.mpos.data.recovery.NativeRestoreValidator
import com.mendelev.mpos.domain.shift.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

class ShiftReadIndexTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private suspend fun seed(db: CatalogDatabase): List<ShiftCashMovement> {
        val r=ShiftRepository(db);r.initializeCashierFixture();var s=r.snapshot()
        r.open("open",s.revision,null,s.ownerId)
        for(i in 0..1) {s=r.snapshot();ShiftCashRepository(db).commit(ShiftCashCommand("cash-$i",s.active!!.id,s.revision,s.ownerId,"deposit",100,"Размен $i"))}
        return ShiftCashCodec.all(db)
    }
    private fun schema(db: CatalogDatabase)=db.openHelper.readableDatabase.query("SELECT type,name,sql FROM main.sqlite_master ORDER BY type,name").use {c->buildList {while(c.moveToNext()) add(List(3) {c.getString(it)})}}
    @Test fun numbersAreReusedUntilSequenceChangesAndRollbackAndCyclesKeepOldSemantics(): Unit=runBlocking {
        val reads=AtomicInteger()
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).setQueryCallback({sql,_->if(sql=="SELECT id, openedAt, sourceShiftId FROM shifts") reads.incrementAndGet()},Executor {it.run()}).build()
        try {
            val r=ShiftRepository(db);r.initializeCashierFixture();val s=r.snapshot()
            val a=ShiftEntity("a",s.registerId,s.ownerId,"Кассир",100,"UTC",0,null,300,0,0,0,null)
            val b=a.copy(id="b",openedAt=50,sourceShiftId="a")
            db.shifts().insert(a);db.shifts().insert(b)
            val index=ShiftReadIndex(db)
            val first=db.withTransaction {index.numbers(listOf("a","b"))};assertEquals(mapOf("a" to 1,"b" to 2),first);assertEquals(1,reads.get())
            repeat(3) {assertEquals(first,db.withTransaction {index.numbers(listOf("a","b"))})};assertEquals(1,reads.get())
            db.shifts().update(a.copy(countedCash=10,difference=10)) // Closing fields do not affect the sequence.
            assertEquals(first,db.withTransaction {index.numbers(listOf("a","b"))});assertEquals(1,reads.get())
            val c=a.copy(id="c",openedAt=0,sourceShiftId="b");db.shifts().insert(c)
            val expected=ShiftDashboardRules.numbers(listOf(a,b,c).map {ShiftSequence(it.id,it.openedAt,it.sourceShiftId)})
            assertEquals(expected,db.withTransaction {index.numbers(expected.keys)});assertEquals(2,reads.get())
            val changed=b.copy(sourceShiftId=null)
            assertEquals("rollback",runCatching {db.withTransaction {db.shifts().update(changed);index.numbers(expected.keys);error("rollback")}}.exceptionOrNull()?.message)
            assertEquals(expected,db.withTransaction {index.numbers(expected.keys)});assertEquals(3,reads.get())
            db.shifts().update(a.copy(sourceShiftId="c"))
            assertTrue(runCatching {db.withTransaction {index.numbers(expected.keys)}}.isFailure)
            db.shifts().update(a)
            assertEquals(expected,db.withTransaction {index.numbers(expected.keys)})
        } finally {db.close()}
    }
    @Test fun cashUsesIndexesAndReplaceDeleteIdChangesAndRollbackKeepCountExact(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val rows=seed(db);val index=ShiftReadIndex(db);val id=rows.first().command.shiftId
            db.withTransaction {
                assertEquals(2L,index.cashCount())
                val plan=db.openHelper.writableDatabase.query("EXPLAIN QUERY PLAN "+ShiftReadIndex.cashSelectionSql(1),arrayOf(id)).use {c->buildList {while(c.moveToNext()) add(c.getString(3))}.joinToString("\n")}
                assertTrue(plan,plan.contains("mpos_a10_cash_shift"));assertTrue(plan,plan.contains("mpos_a10_cash_bad"));assertTrue(plan,plan.contains("sqlite_autoindex_workspace_documents"));assertFalse(plan,plan.contains("SCAN d"))
            }
            val doc=db.workspace().document(ShiftCashRecordStore.PREFIX+rows.first().id)!!
            db.workspace().put(doc) // INSERT OR REPLACE must not double the TEMP count.
            assertEquals(rows,ShiftCashRecordStore(db).inShifts(listOf(id)))
            var replacementCount=-1L
            assertEquals("rollback",runCatching {db.withTransaction {
                db.openHelper.writableDatabase.execSQL("UPDATE OR REPLACE workspace_documents SET id=? WHERE id=?",arrayOf(ShiftCashRecordStore.PREFIX+rows.last().id,doc.id))
                replacementCount=index.cashCount();error("rollback")
            }}.exceptionOrNull()?.message)
            assertEquals(1L,replacementCount)
            assertEquals(rows,ShiftCashRecordStore(db).inShifts(listOf(id)))
            db.withTransaction {
                db.workspace().delete(doc.id);assertEquals(1L,index.cashCount())
                db.workspace().put(doc);assertEquals(2L,index.cashCount())
                db.openHelper.writableDatabase.execSQL("UPDATE workspace_documents SET id='temporary-fixture' WHERE id=?",arrayOf(doc.id));assertEquals(1L,index.cashCount())
                db.openHelper.writableDatabase.execSQL("UPDATE workspace_documents SET id=? WHERE id='temporary-fixture'",arrayOf(doc.id));assertEquals(2L,index.cashCount())
            }
            db.workspace().put(doc.copy(payload="broken")) // Indexing never turns an invalid test fixture into a successful cash read.
            assertTrue(runCatching {ShiftCashRecordStore(db).inShifts(listOf(id))}.isFailure)
            db.workspace().put(doc);assertEquals(rows,ShiftCashRecordStore(db).inShifts(listOf(id)))
            val before=db.workspace().documents();val state=ShiftRepository(db).snapshot()
            val command=ShiftCashCommand("cache-fault",id,state.revision,state.ownerId,"deposit",1,"")
            db.withTransaction {db.openHelper.writableDatabase.execSQL("CREATE TEMP TRIGGER fixture_fail_a10 BEFORE INSERT ON mpos_a10_cash BEGIN SELECT RAISE(ABORT,'cache fault'); END")}
            assertTrue(runCatching {ShiftCashRepository(db).commit(command)}.isFailure)
            assertEquals(before,db.workspace().documents());assertEquals(state,ShiftRepository(db).snapshot());assertNull(db.catalog().result(command.commandId))
            db.withTransaction {db.openHelper.writableDatabase.execSQL("DROP TRIGGER temp.fixture_fail_a10")}
            ShiftCashRepository(db).commit(command)
            assertEquals(201L,ShiftRepository(db).snapshot().currentCash);assertEquals(3,ShiftCashCodec.all(db).size)
        } finally {db.close()}
    }
    @Test fun coldInitializationRollbackLeavesNoMainChanges(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val r=ShiftRepository(db);r.initializeCashierFixture();val s=r.snapshot()
            db.shifts().insert(ShiftEntity("shift",s.registerId,s.ownerId,"Кассир",0,"UTC",0,null,1,100,100,0,null))
            val row=ShiftCashMovement("movement",ShiftCashCommand("command","shift",0,s.ownerId,"deposit",100,""),0,0,100)
            val json=JSONObject(ShiftCashCodec.encode(listOf(row))).put("ordinal",0).toString()
            db.workspace().put(WorkspaceDocument(ShiftCashRecordStore.PREFIX+row.id,1,json));db.workspace().put(WorkspaceDocument(ShiftCashCodec.KEY,1,"{\"version\":2,\"count\":1}"))
            val before=db.workspace().documents();val beforeSchema=schema(db)
            assertEquals("abort cold cache",runCatching {db.withTransaction {assertEquals(1L,ShiftReadIndex(db).cashCount());ShiftReadIndex(db).numbers(listOf("shift"));error("abort cold cache")}}.exceptionOrNull()?.message)
            assertEquals(before,db.workspace().documents());assertEquals(beforeSchema,schema(db))
            assertEquals(listOf(row),ShiftCashRecordStore(db).inShifts(listOf("shift")))
            assertEquals(mapOf("shift" to 1),db.withTransaction {ShiftReadIndex(db).numbers(listOf("shift"))})
        } finally {db.close()}
    }
    @Test fun reopenBackupAndForeignConnectionChangesRebuildDerivedStateWithoutChangingArchiveSchema(): Unit=runBlocking {
        val root=File(context.cacheDir,"shift-index-${UUID.randomUUID()}").apply {mkdir()};val name=File(root,"source.db").path
        var db=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build();var clone: CatalogDatabase?=null
        try {
            val rows=seed(db);db.close();db=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build()
            val docs=db.workspace().documents();val shifts=db.shifts().history();val beforeSchema=schema(db)
            val expected=ShiftDashboardRules.numbers(shifts.map {ShiftSequence(it.id,it.openedAt,it.sourceShiftId)})
            db.withTransaction {assertEquals(2L,ShiftReadIndex(db).cashCount());assertEquals(expected,ShiftReadIndex(db).numbers(expected.keys))}
            assertEquals(docs,db.workspace().documents());assertEquals(beforeSchema,schema(db))
            val files=NativeSnapshotDatabase.capture(db,ProductPhotoStore(root),File(root,"snapshot").apply {mkdir()})
            NativeRestoreValidator.validate(context,files,File(root,"validation").apply {mkdir()})
            clone=Room.databaseBuilder(context,CatalogDatabase::class.java,File(root,"clone.db").path).createFromFile(files.database).build()
            assertEquals(rows,ShiftCashRecordStore(clone!!).inShifts(listOf(rows.first().command.shiftId)))
            assertEquals(expected,clone!!.withTransaction {ShiftReadIndex(clone!!).numbers(expected.keys)})
            val last=rows.last();val state=ShiftRepository(db).snapshot()
            val added=ShiftCashMovement("foreign",ShiftCashCommand("foreign-command",last.command.shiftId,state.revision,state.ownerId,"deposit",25,""),last.at+1,state.currentCash,state.currentCash+25)
            val rootDoc=db.workspace().document(ShiftCashCodec.KEY)!!
            // TEMP triggers cannot see a separate SQLite connection. data_version must invalidate both caches.
            SQLiteDatabase.openDatabase(name,null,SQLiteDatabase.OPEN_READWRITE).use {foreign->
                foreign.beginTransaction()
                try {
                    foreign.execSQL("INSERT INTO workspace_documents(id,revision,payload) VALUES(?,1,?)",arrayOf(ShiftCashRecordStore.PREFIX+added.id,JSONObject(ShiftCashCodec.encode(listOf(added))).put("ordinal",2).toString()))
                    foreign.execSQL("UPDATE workspace_documents SET revision=?,payload=? WHERE id=?",arrayOf(rootDoc.revision+1,"{\"version\":2,\"count\":3}",ShiftCashCodec.KEY))
                    foreign.execSQL("INSERT INTO shifts SELECT 'foreign-shift',registerId,actorId,actorName,0,zoneId,0,NULL,1,0,0,0,NULL FROM shifts WHERE id=?",arrayOf(last.command.shiftId))
                    foreign.setTransactionSuccessful()
                } finally {foreign.endTransaction()}
            }
            assertEquals(rows+added,ShiftCashRecordStore(db).inShifts(listOf(last.command.shiftId)))
            assertEquals(225L,ShiftRepository(db).snapshot().currentCash)
            val after=ShiftDashboardRules.numbers(db.shifts().sequence())
            assertEquals(after,db.withTransaction {ShiftReadIndex(db).numbers(after.keys)})
        } finally {clone?.close();db.close();root.deleteRecursively()}
    }
}

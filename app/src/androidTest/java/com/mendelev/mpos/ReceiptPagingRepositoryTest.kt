package com.mendelev.mpos

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.data.local.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReceiptPagingRepositoryTest {
    private var number=0L
    private fun db()=Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,CatalogDatabase::class.java).build()
    private suspend fun seed(db: CatalogDatabase) {db.shifts().insert(ShiftEntity("s","register","employee","Тест",1,"Europe/Minsk",0,null,100000,0,0,0,null))}
    private suspend fun native(db: CatalogDatabase,id: String,at: Long) {db.sales().insert(ReceiptEntity(id,"c-$id","session-$id","s",++number,at,100,100,0,0,"{}"))}
    private suspend fun web(db: CatalogDatabase,id: String,at: Long) {
        val payload=JSONObject().put("version",1).put("id",id).put("sourceId",id).put("source","a".repeat(64)).put("createdAt",at).put("total",100).put("rawJson",JSONObject().put("id",id).toString()).toString()
        db.workspace().put(WorkspaceDocument(WebReceiptIndex.key(at,id),1,payload))
    }
    private val order=compareByDescending<Pair<Long,String>> {it.first}.thenBy {it.second}
    private fun rows(p: ReceiptHistoryPageResult)=(p.native.map {it.createdAt to it.id}+p.web.map {it.time to it.id}).sortedWith(order)
    @Test fun sqliteMixedHistoryWithDenseTiesMatchesFullSortAndPreservesFacts()=runBlocking {
        val db=db()
        try {
            seed(db);val expected=mutableListOf<Pair<Long,String>>()
            repeat(73) {i->val at=1000L-i/9;native(db,"n-$i",at);expected+=at to "n-$i"}
            repeat(84) {i->val at=1000L-i/11;web(db,"web:$i",at);expected+=at to "web:$i"}
            val before=db.sales().history();var cursor=ReceiptHistoryCursor();val seen=mutableListOf<Pair<Long,String>>();var pages=0
            do {val page=ReceiptHistoryPaging(db).page(cursor);assertTrue(rows(page).size<=20);seen+=rows(page);cursor=page.cursor;pages++} while(page.more)
            assertEquals(expected.sortedWith(order),seen);assertEquals(157,seen.map {it.second}.toSet().size);assertEquals(8,pages)
            assertEquals(before,db.sales().history());assertEquals(21,db.sales().historyFirst(21).size)
            assertEquals(21,db.workspace().webReceiptFirst(21).size)
        } finally {db.close()}
    }
    @Test fun insertsAheadAndDeletionOfEmittedRowDoNotShiftMixedCursor()=runBlocking {
        val db=db()
        try {
            seed(db);repeat(41) {native(db,"n-$it",1000L-it)}
            web(db,"web:old",900)
            val pager=ReceiptHistoryPaging(db);val first=pager.page()
            assertNull(first.cursor.webKey)
            native(db,"new-native",2000);web(db,"web:new",2000)
            native(db,"a-tie",981);web(db,"web:tie",981)
            native(db,"backdated",950)
            // Delete a row before the saved position; OFFSET would skip one unread row.
            db.openHelper.writableDatabase.execSQL("DELETE FROM receipts WHERE id='n-0'")
            var cursor=first.cursor;val tail=mutableListOf<Pair<Long,String>>()
            do {val page=pager.page(cursor);tail+=rows(page);cursor=page.cursor} while(page.more)
            val expected=(List(21) {(980L-it) to "n-${it+20}"}+listOf(981L to "web:tie",950L to "backdated",900L to "web:old")).sortedWith(order)
            assertEquals(expected,tail);assertTrue(tail.none {it.second in setOf("new-native","web:new","a-tie")})
            val refreshed=rows(pager.page()).map {it.second};assertTrue("new-native" in refreshed);assertTrue("web:new" in refreshed)
        } finally {db.close()}
    }
    @Test fun webDominantPageEpochAndMaximumTimestampAndBoundParameters()=runBlocking {
        val db=db()
        try {
            seed(db);repeat(25) {web(db,"web:$it",Long.MAX_VALUE)}
            native(db,"n-'quoted",0);web(db,"web:zero",0)
            val pager=ReceiptHistoryPaging(db);val first=pager.page();assertNull(first.cursor.native)
            native(db,"n-new",Long.MAX_VALUE)
            val second=pager.page(first.cursor)
            assertEquals(7,rows(second).size);assertFalse(second.more);assertFalse(rows(second).any {it.second=="n-new"})
            assertTrue(rows(second).any {it.second=="n-'quoted"});assertTrue(rows(second).any {it.second=="web:zero"})
        } finally {db.close()}
    }
    @Test fun queryPlanSeeksBothTimestampRangesAndWebPrimaryKey()=runBlocking {
        val db=db()
        try {
            seed(db)
            fun plan(sql: String): String=db.openHelper.writableDatabase.query("EXPLAIN QUERY PLAN $sql").use {c->buildList {while(c.moveToNext()) add(c.getString(3))}.joinToString("\n")}
            val native=plan("SELECT * FROM receipts WHERE createdAt=100 AND id>'n-0' UNION ALL SELECT * FROM receipts WHERE createdAt<100 ORDER BY createdAt DESC,id ASC LIMIT 21")
            assertTrue(native,native.contains("SEARCH receipts",true));assertFalse(native,native.contains("SCAN receipts",true));assertFalse(native,native.contains("TEMP B-TREE",true))
            val web=plan("SELECT * FROM workspace_documents WHERE id>'web-receipt:5' AND id < 'web-receipt;' ORDER BY id LIMIT 21")
            assertTrue(web,web.contains("SEARCH workspace_documents",true));assertFalse(web,web.contains("TEMP B-TREE",true))
        } finally {db.close()}
    }
}

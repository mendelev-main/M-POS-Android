package com.mendelev.mpos

import com.mendelev.mpos.data.local.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReceiptPagingTest {
    private fun native(i: Int,time: Long=1000L-i)=ReceiptEntity("n-$i","c-$i","session-$i","shift",i.toLong(),time,100,100,0,0,"")
    private fun web(i: Int,time: Long=1000L-i): WebReceiptRecord {
        val id="web:$i"
        val j=JSONObject().put("id",id).put("sourceId",i.toString()).put("createdAt",time).put("total",100)
            .put("rawJson",JSONObject().put("id",i).put("total",1).toString())
        return WebReceiptRecord(WebReceiptIndex.key(time,id),j.toString())
    }
    private val order=compareByDescending<Pair<Long,String>> {it.first}.thenBy {it.second}
    private fun ids(page: ReceiptHistoryPageResult)=(page.native.map {it.createdAt to it.id}+page.web.map {it.time to it.id}).sortedWith(order).map {it.second}
    @Test fun mixedSourcesAndDenseTimestampTiesHaveNoGapsOrDuplicates() {
        for(dense in listOf(false,true)) {
            val n=List(121) {native(it*2,if(dense) 1000 else 1000L-it*2)}.sortedWith(compareByDescending<ReceiptEntity> {it.createdAt}.thenBy {it.id})
            val w=List(137) {web(it*2+1,if(dense) 1000 else 999L-it*2)}.sortedWith(compareByDescending<WebReceiptRecord> {it.time}.thenBy {it.id})
            val expected=(n.map {it.createdAt to it.id}+w.map {it.time to it.id}).sortedWith(order).map {it.second}
            var cursor=ReceiptHistoryCursor();val actual=mutableListOf<String>();var iterations=0
            do {
                val after=cursor.nativeAfter()
                val batchN=n.filter {after==null || order.compare(it.createdAt to it.id,after.createdAt to after.id)>0}.take(21)
                val webAfter=cursor.webAfter()
                val batchW=w.filter {webAfter==null || it.key>webAfter}.take(21)
                val page=ReceiptHistoryPaging.combine(batchN,batchW,cursor)
                assertTrue(ids(page).size<=20);actual+=ids(page);cursor=page.cursor;iterations++
            } while(page.more)
            assertEquals(13,iterations);assertEquals(expected,actual);assertEquals(258,actual.toSet().size)
        }
    }
    @Test fun lookaheadAndSourceWithoutEmittedRowsRetainTheirPositions() {
        val first=ReceiptHistoryPaging.combine(List(21) {native(it)},listOf(web(100)))
        assertNull(first.cursor.webKey)
        assertEquals(WebReceiptIndex.key(981,"n-19"),first.cursor.webAfter())
        assertEquals(ReceiptOrderCursor(981,"n-19"),first.cursor.nativeAfter())
        val next=ReceiptHistoryPaging.combine(listOf(native(20)),listOf(web(100)),first.cursor)
        assertEquals(listOf("n-20","web:100"),ids(next));assertFalse(next.more)
    }
    @Test fun exactlyTwentyAndEmptyHistoryDoNotOfferPhantomNextPage() {
        val page=ReceiptHistoryPaging.combine(List(20) {native(it)},emptyList())
        assertFalse(page.more);assertEquals(ReceiptOrderCursor(981,"n-19"),page.cursor.after)
        val empty=ReceiptHistoryPaging.combine(emptyList(),emptyList(),page.cursor)
        assertFalse(empty.more);assertEquals(page.cursor,empty.cursor)
    }
    @Test fun cursorBoundsSupportEpochAndMaximumTimestamp() {
        assertTrue(WebReceiptIndex.key(Long.MAX_VALUE,"a")<WebReceiptIndex.key(0,"a"))
        assertTrue(WebReceiptIndex.key(100,"a")<WebReceiptIndex.key(100,"b"))
        assertEquals(ReceiptOrderCursor(0,"z"),ReceiptHistoryCursor(ReceiptOrderCursor(1,"a"),after=ReceiptOrderCursor(0,"z")).nativeAfter())
    }
    @Test(expected=IllegalArgumentException::class) fun duplicateIdsAreNotSilentlyLost() {
        ReceiptHistoryPaging.combine(listOf(native(1),native(1)),emptyList())
    }
}

package com.mendelev.mpos

import androidx.room.Room
import androidx.lifecycle.*
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.feature.sale.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/** Data/concurrency tests; no Compose or screen interaction. */
class ReceiptPagingViewModelTest {
    private suspend fun seed(db: CatalogDatabase) {
        repeat(45) {i->
            val id="web:$i";val at=1000L-i
            val payload=JSONObject().put("version",1).put("id",id).put("sourceId",id).put("source","a".repeat(64)).put("createdAt",at).put("total",100).put("rawJson",JSONObject().put("id",id).toString()).toString()
            db.workspace().put(WorkspaceDocument(WebReceiptIndex.key(at,id),1,payload))
        }
    }
    private suspend fun model(db: CatalogDatabase,store: ViewModelStore,page: suspend(ReceiptHistoryCursor)->ReceiptHistoryPageResult)=withContext(Dispatchers.Main) {
        ViewModelProvider(store,object: ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T: ViewModel> create(modelClass: Class<T>): T=SaleViewModel(db,historyPage=page) as T
        })[SaleViewModel::class.java]
    }
    private suspend fun ready(m: SaleViewModel)=withTimeout(20_000) {m.state.first {!it.loading && !it.pending && !it.historyLoading}}
    @Test fun failedPageRetainsRowsAndCursorAndRetryContinues()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,CatalogDatabase::class.java).build();val store=ViewModelStore()
        try {
            seed(db);val fail=AtomicBoolean(true)
            val m=model(db,store) {cursor->if(cursor.after!=null && fail.getAndSet(false)) error("injected read failure");ReceiptHistoryPaging(db).page(cursor)}
            val first=ready(m);assertEquals(20,first.history.size)
            withContext(Dispatchers.Main) {m.moreHistory()};val failed=ready(m)
            assertEquals(first.history,failed.history);assertEquals(first.historyCursor,failed.historyCursor);assertTrue(failed.historyMore);assertNotNull(failed.message)
            withContext(Dispatchers.Main) {m.moreHistory()};val next=ready(m)
            assertEquals(40,next.history.size);assertEquals(40,next.history.map {it.id}.toSet().size)
            withContext(Dispatchers.Main) {m.moreHistory()};val last=ready(m)
            assertEquals(45,last.history.size);assertFalse(last.historyMore)
        } finally {withContext(Dispatchers.Main) {store.clear()};db.close()}
    }
    @Test fun refreshRejectsOldFailure()=refreshRejectsOldPage(true)
    @Test fun refreshRejectsOldSuccessfulPage()=refreshRejectsOldPage(false)
    private fun refreshRejectsOldPage(failure: Boolean)=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,CatalogDatabase::class.java).build();val store=ViewModelStore()
        val started=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();val ended=CompletableDeferred<Unit>();val delayOnce=AtomicBoolean(true)
        try {
            seed(db)
            val m=model(db,store) {cursor->
                if(cursor.after!=null && delayOnce.getAndSet(false)) {
                    val old=ReceiptHistoryPaging(db).page(cursor)
                    return@model withContext(NonCancellable) {started.complete(Unit);release.await();ended.complete(Unit);if(failure) error("late failure");old}
                }
                ReceiptHistoryPaging(db).page(cursor)
            }
            val first=ready(m)
            withContext(Dispatchers.Main) {m.moreHistory()};withTimeout(20_000) {started.await()}
            withContext(Dispatchers.Main) {m.openHistory()};val refreshed=ready(m)
            assertEquals(first.history,refreshed.history);assertEquals(first.historyCursor,refreshed.historyCursor)
            release.complete(Unit);withTimeout(20_000) {ended.await()}
            // Joining the cancelled scope's IO completion must not clear/append the refreshed page.
            withContext(Dispatchers.Main) {yield();m.moreHistory()};val next=ready(m)
            assertEquals(40,next.history.size);assertNull(next.message)
        } finally {release.complete(Unit);withContext(Dispatchers.Main) {store.clear()};db.close()}
    }
    @Test fun discountFlagsFollowLoadedPagesAndRefreshWithoutLoadingWholeHistory()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,CatalogDatabase::class.java).build();val store=ViewModelStore()
        try {
            fun receipt(i:Int,discount:com.mendelev.mpos.domain.sale.SaleDiscount?):ReceiptEntity {
                val quote=com.mendelev.mpos.domain.sale.SaleMoney.quote(listOf(com.mendelev.mpos.domain.sale.SaleLineInput("line","10","1",discount)))
                val payment=com.mendelev.mpos.domain.sale.SaleMoney.payments(quote,listOf(com.mendelev.mpos.domain.sale.PaymentInput("card",quote.total)),0)
                val payload=ReceiptCodec.encode(com.mendelev.mpos.domain.workspace.CurrentCart(sessionId="session-$i"),CheckoutDraft("command-$i","session-$i",1,"shift",1,"actor"),quote,payment,emptyMap(),emptyList())
                return ReceiptEntity("n$i","command-$i","session-$i","shift",i.toLong(),1000L-i,quote.total,0,quote.total,0,payload)
            }
            val rows=(0..24).map {i->receipt(i,when(i) {
                1->com.mendelev.mpos.domain.sale.SaleDiscount("percent","10")
                21->com.mendelev.mpos.domain.sale.SaleDiscount("fixed","1")
                2->com.mendelev.mpos.domain.sale.SaleDiscount("percent","0")
                else->null
            })}
            var calls=0
            val m=model(db,store) {cursor->calls++;ReceiptHistoryPaging.combine(if(cursor.after==null) rows.take(21) else rows.drop(20),emptyList(),cursor)}
            val first=ready(m);assertEquals(20,first.history.size);assertEquals(setOf("n1"),first.receiptDiscounts);assertEquals(1,calls)
            withContext(Dispatchers.Main) {m.moreHistory()};val next=ready(m)
            assertEquals(25,next.history.size);assertEquals(setOf("n1","n21"),next.receiptDiscounts);assertEquals(2,calls)
            withContext(Dispatchers.Main) {m.openHistory()};val refreshed=ready(m)
            assertEquals(20,refreshed.history.size);assertEquals(setOf("n1"),refreshed.receiptDiscounts);assertEquals(3,calls)
        } finally {withContext(Dispatchers.Main) {store.clear()};db.close()}
    }

}

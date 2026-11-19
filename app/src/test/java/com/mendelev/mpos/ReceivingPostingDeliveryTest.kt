package com.mendelev.mpos

import androidx.lifecycle.*
import com.mendelev.mpos.data.local.ReceivingPostingAccess
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.warehouse.*
import com.mendelev.mpos.feature.receiving.*
import com.mendelev.mpos.telegram.TelegramDeliveryResult
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class,DelicateCoroutinesApi::class)
class ReceivingPostingDeliveryTest {
    private class Fake:ReceivingPostingAccess {
        @Volatile var calls=0;@Volatile var saved=false;@Volatile var outcomeFail=false
        var lostReply=false;var reject=false
        val commands=mutableListOf<ReceivingPostCommand>()
        override suspend fun history()=emptyList<PostedReceiving>()
        override suspend fun outcome(c:ReceivingPostCommand):String? {if(outcomeFail) error("unavailable");return if(saved) "posted" else null}
        override suspend fun commit(c:ReceivingPostCommand):String {
            calls++;commands+=c
            if(reject) throw CatalogFailure("conflict","Данные изменились")
            saved=true
            if(lostReply) {outcomeFail=true;throw java.io.IOException("reply lost")}
            return "posted"
        }
    }
    private fun draft():ReceivingDraft {
        val p=ReceivingProduct("p","Товар","kg",1,1,"5","2",false)
        return ReceivingDraft("invoice",null,"123","2026-11-19",listOf(ReceivingLine(p,"2","kg","","kg","10")))
    }
    private fun model(store:ViewModelStore,f:Fake,send:suspend(String,Boolean)->TelegramDeliveryResult?)=
        ViewModelProvider(store,object:ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T:ViewModel> create(modelClass:Class<T>):T=ReceivingPostingViewModel(f,send) as T
        })[ReceivingPostingViewModel::class.java]
    private suspend fun ready(m:ReceivingPostingViewModel)=withTimeout(5000) {m.state.first {!it.pending}}
    private fun runCase(block:suspend(CoroutineDispatcher,ViewModelStore)->Unit)=runBlocking {
        val main=newSingleThreadContext("receiving-delivery-test");Dispatchers.setMain(main);val store=ViewModelStore()
        try {block(main,store)} finally {withContext(main) {store.clear()};Dispatchers.resetMain();main.close()}
    }
    @Test fun savedStockAwaitsAckAndDoublePostIsIgnored()=runCase {main,store->
        val f=Fake();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var sends=0
        val m=withContext(main) {model(store,f) {id,retry->assertEquals("posted",id);assertFalse(retry);assertTrue(f.saved);sends++;entered.complete(Unit);release.await();TelegramDeliveryResult(true,"sent")}}
        withContext(main) {m.post("owner",1,draft(),false)};entered.await()
        withContext(main) {
            assertEquals("posted",m.state.value.committed);assertEquals(ReceivingTtnState.SENDING,m.state.value.ttnState)
            assertTrue(m.state.value.pending);assertFalse(m.state.value.readyToClose)
            m.post("owner",1,draft(),false);m.retry();m.retryTtn();m.closeSaved();m.refresh()
        }
        assertEquals(1,f.calls);assertEquals(1,sends)
        release.complete(Unit);val done=ready(m);assertTrue(done.readyToClose);assertEquals(ReceivingTtnState.SENT,done.ttnState)
    }
    @Test fun failedSendRetryNeverRepostsStockAndCloseKeepsSavedResult()=runCase {main,store->
        val f=Fake();val flags=mutableListOf<Boolean>()
        val m=withContext(main) {model(store,f) {_,retry->flags+=retry;TelegramDeliveryResult(retry,if(retry) "sent" else "timeout")}}
        withContext(main) {m.post("owner",1,draft(),false)};val failed=ready(m)
        assertEquals("posted",failed.committed);assertEquals(ReceivingTtnState.FAILED,failed.ttnState);assertFalse(failed.readyToClose);assertNull(failed.unresolved)
        withContext(main) {m.post("owner",1,draft(),false);m.retry();m.retryTtn()};val done=ready(m)
        assertTrue(done.readyToClose);assertEquals(listOf(false,true),flags);assertEquals(1,f.calls)
        withContext(main) {m.acknowledge()};assertNull(m.state.value.committed)
    }
    @Test fun closeAfterFailureDoesNotUndoOrResendAnything()=runCase {main,store->
        val f=Fake();var sends=0
        val m=withContext(main) {model(store,f) {_,_->sends++;throw java.io.IOException("network")}}
        withContext(main) {m.post("owner",1,draft(),false)};ready(m)
        withContext(main) {m.closeSaved()};assertTrue(m.state.value.readyToClose);assertTrue(f.saved);assertEquals(1,f.calls);assertEquals(1,sends)
    }
    @Test fun notificationsDisabledSkipsWaitAndDoesNotInventTelegramSuccess()=runCase {main,store->
        val f=Fake();val m=withContext(main) {model(store,f) {_,_->null}}
        withContext(main) {m.post("owner",1,draft(),false)};val result=ready(m)
        assertTrue(result.readyToClose);assertEquals(ReceivingTtnState.SKIPPED,result.ttnState);assertEquals(1,f.calls)
    }
    @Test fun unknownFinancialResultIsCheckedBeforeAnyTelegramAndSameCommandIsRetained()=runCase {main,store->
        val f=Fake();f.lostReply=true;var sends=0
        val m=withContext(main) {model(store,f) {_,_->sends++;TelegramDeliveryResult(true,"sent")}}
        withContext(main) {m.post("owner",1,draft(),false)};val unknown=ready(m)
        assertNotNull(unknown.unresolved);assertNull(unknown.committed);assertEquals(0,sends)
        f.outcomeFail=false
        withContext(main) {m.retry()};val result=ready(m)
        assertTrue(result.readyToClose);assertEquals(1,f.calls);assertEquals(1,sends)
    }
    @Test fun definiteRejectionNeverCallsTelegramAndCancelledSendLeavesRetryableSavedState()=runCase {main,store->
        val f=Fake();f.reject=true;var sends=0
        val m=withContext(main) {model(store,f) {_,_->sends++;throw CancellationException("transport aborted")}}
        withContext(main) {m.post("owner",1,draft(),false)};val rejected=ready(m)
        assertNull(rejected.committed);assertEquals(0,sends)
        f.reject=false
        withContext(main) {m.post("owner",1,draft(),false)};val cancelled=ready(m)
        assertEquals("posted",cancelled.committed);assertEquals(ReceivingTtnState.FAILED,cancelled.ttnState);assertFalse(cancelled.readyToClose)
    }
}

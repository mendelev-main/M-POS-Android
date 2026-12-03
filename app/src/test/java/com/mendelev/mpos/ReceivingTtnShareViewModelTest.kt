package com.mendelev.mpos

import com.mendelev.mpos.feature.purchasing.*
import com.mendelev.mpos.telegram.TelegramDeliveryResult
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class,DelicateCoroutinesApi::class)
class ReceivingTtnShareViewModelTest {
    @Test fun failureRemainsReadableUntilDismissedAndNextAttemptCanSucceed()=runBlocking {
        val main=newSingleThreadContext("ttn-share-error-test");Dispatchers.setMain(main);val store=ViewModelStore()
        var calls=0
        try {
            val m=withContext(main) {ViewModelProvider(store,object:ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST") override fun <T:ViewModel> create(modelClass:Class<T>):T=ReceivingTtnShareViewModel {_,_,_->
                    calls++;TelegramDeliveryResult(calls>1,if(calls>1) "sent" else "ТТН [PAGE/VALUE]: ошибка страницы")
                } as T
            })[ReceivingTtnShareViewModel::class.java]}
            val target=TtnShareTarget("receipt","dataset","123","2026-11-19","Поставщик")
            withContext(main) {m.prepare(target);m.submit()}
            withTimeout(5000) {m.state.first {!it.sending}}
            assertEquals("ТТН [PAGE/VALUE]: ошибка страницы",m.state.value.error)
            delay(2100);assertNotNull(m.state.value.error)
            withContext(main) {m.dismiss();assertNull(m.state.value.error);m.prepare(target);m.submit()}
            withTimeout(5000) {m.state.first {!it.sending}}
            assertNull(m.state.value.error);assertEquals(2,calls)
        } finally {withContext(main) {store.clear()};Dispatchers.resetMain();main.close()}
    }
    @Test fun doubleTapIsIgnoredJobSurvivesDialogCloseAndNextIntentHasFreshIdentity()=runBlocking {
        val main=newSingleThreadContext("ttn-share-test");Dispatchers.setMain(main);val store=ViewModelStore()
        val requests=mutableListOf<String>();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        try {
            val m=withContext(main) {ViewModelProvider(store,object:ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST") override fun <T:ViewModel> create(modelClass:Class<T>):T=ReceivingTtnShareViewModel {id,dataset,request->
                    assertEquals("receipt",id);assertEquals("dataset",dataset);synchronized(requests) {requests+=request}
                    entered.complete(Unit);release.await();TelegramDeliveryResult(true,"ТТН отправлена")
                } as T
            })[ReceivingTtnShareViewModel::class.java]}
            val target=TtnShareTarget("receipt","dataset","123","2026-11-19","Поставщик")
            withContext(main) {m.prepare(target);m.submit();m.submit();assertNull(m.state.value.target);assertTrue(m.state.value.sending);m.dismiss()}
            entered.await();assertEquals(1,requests.size)
            release.complete(Unit);withTimeout(5000) {m.state.first {!it.sending}}
            withContext(main) {assertEquals(com.mendelev.mpos.core.ui.TransientNotice("ТТН отправлена",false),m.notices.value);m.prepare(target);m.submit()}
            withTimeout(5000) {m.state.first {!it.sending}}
            assertEquals(2,requests.size);assertNotEquals(requests[0],requests[1])
        } finally {release.complete(Unit);withContext(main) {store.clear()};Dispatchers.resetMain();main.close()}
    }
}

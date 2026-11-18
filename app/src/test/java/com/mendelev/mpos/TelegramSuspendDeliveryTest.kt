package com.mendelev.mpos

import com.mendelev.mpos.telegram.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class TelegramSuspendDeliveryTest {
    private val settings=TelegramSettings()
    private class Journal: TelegramDeliveryJournal {
        val states=mutableMapOf<String,String>()
        override fun state(key: String)=states[key]
        override fun put(key: String,state: String) {states[key]=state}
    }
    @Test fun cancellationDuringPreparationNeverStartsDelivery(): Unit=runBlocking {
        val journal=Journal();var sent=0;val entered=CompletableDeferred<Unit>()
        val delivery=TelegramDelivery(journal,TelegramTransport {_,_->sent++})
        val job=launch {delivery.send("key",settings) {entered.complete(Unit);awaitCancellation()}}
        entered.await();job.cancelAndJoin()
        assertEquals(0,sent);assertNull(journal.state("key"))
        assertTrue(delivery.send("key",settings) {TelegramMessage("fixture")}.sent)
    }
    @Test fun concurrentSameJobIsPreparedAndSentOnceAndWaiterIsCancellable(): Unit=runBlocking {
        val journal=Journal();var prepared=0;var sent=0
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val delivery=TelegramDelivery(journal,TelegramTransport {_,_->sent++})
        val first=async {delivery.send("key",settings) {prepared++;entered.complete(Unit);release.await();TelegramMessage("fixture")}}
        entered.await()
        val waiter=launch(start=CoroutineStart.UNDISPATCHED) {delivery.send("other",settings) {prepared++;TelegramMessage("wrong")}}
        waiter.cancelAndJoin()
        val duplicate=async(start=CoroutineStart.UNDISPATCHED) {delivery.send("key",settings) {prepared++;TelegramMessage("wrong")}}
        release.complete(Unit);assertTrue(first.await().sent);assertTrue(duplicate.await().skipped)
        assertEquals(1,prepared);assertEquals(1,sent);assertNull(journal.state("other"))
    }
    @Test fun cancelledTransportIsUnknownAndNeverAutoRetried(): Unit=runBlocking {
        val journal=Journal();var calls=0
        val delivery=TelegramDelivery(journal,TelegramTransport {_,_->calls++;throw CancellationException("fixture")})
        try {delivery.send("key",settings) {TelegramMessage("fixture")};fail()} catch(_:CancellationException) {}
        assertEquals("unknown",journal.state("key"))
        assertTrue(delivery.send("key",settings) {error("no repeat")}.skipped);assertEquals(1,calls)
    }
    @Test fun revokedDatasetAfterSuspendingPreparationNeverWritesSending(): Unit=runBlocking {
        val journal=Journal();var current=true;var calls=0
        val delivery=TelegramDelivery(journal,TelegramTransport {_,_->calls++})
        val result=delivery.send("key",settings,beforeSend={check(current)}) {yield();current=false;TelegramMessage("fixture")}
        assertFalse(result.sent);assertNull(journal.state("key"));assertEquals(0,calls)
    }
}

package com.mendelev.mpos

import com.mendelev.mpos.telegram.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ReceivingTtnDeliveryTest {
    private class Journal:TelegramDeliveryJournal {
        val states=mutableMapOf<String,String>()
        override fun state(key:String)=states[key]
        override fun put(key:String,state:String) {states[key]=state}
    }
    private val settings=TelegramSettings(enabled=true,botToken="123456:"+"A".repeat(32),chatId="-1001234567890",threadId="12")
    private fun message(range:IntRange)=TelegramMessage("fixture "+range.first,if(range.count()==1) TelegramAttachment("ttn.png","image/png",byteArrayOf(1)) else null,
        if(range.count()>1) range.map {TelegramAttachment("$it.png","image/png",byteArrayOf(1))} else emptyList())
    @Test fun automaticOnceManualResendsWholeDocumentAndRequestReplayDoesNotSendAgain()=runBlocking {
        val j=Journal();var sends=0
        val sender=ReceivingTtnDelivery(j,TelegramDelivery(j,TelegramTransport {s,m->assertEquals(settings,s);assertEquals(3,m.album.size);sends++}))
        assertTrue(sender.send("ttn",settings,3,message=::message).sent)
        assertTrue(sender.send("ttn",settings,3,message=::message).skipped);assertEquals(1,sends)
        assertTrue(sender.send("ttn",settings,3,"manual-01",message=::message).sent);assertEquals(2,sends)
        assertTrue(sender.send("ttn",settings,3,"manual-01",message=::message).skipped);assertEquals(2,sends)
        assertTrue(sender.send("ttn",settings,3,"manual-02",message=::message).sent);assertEquals(3,sends)
        assertTrue(sender.send("ttn",settings,3,message=::message).skipped);assertEquals(3,sends)
    }
    @Test fun unknownAutomaticFailureCanBeManuallyRecoveredWithoutSubsequentAutomaticDuplicate()=runBlocking {
        val j=Journal();var sends=0
        val sender=ReceivingTtnDelivery(j,TelegramDelivery(j,TelegramTransport {_,_->if(++sends==1) throw TelegramFailure("fixture timeout")}))
        assertFalse(sender.send("ttn",settings,1,message=::message).sent);assertEquals("unknown",j.state("ttn:batch:0"))
        assertFalse(sender.send("ttn",settings,1,message=::message).sent);assertEquals(1,sends)
        assertTrue(sender.send("ttn",settings,1,"manual-01",message=::message).sent)
        assertEquals("sent",j.state("ttn"));assertEquals("sent",j.state("ttn:batch:0"))
        sender.send("ttn",settings,1,message=::message);assertEquals(2,sends)
    }
    @Test fun unknownManualOutcomeBlocksAutomaticRetryButFreshExplicitRequestCanResend()=runBlocking {
        val j=Journal();var sends=0
        val sender=ReceivingTtnDelivery(j,TelegramDelivery(j,TelegramTransport {_,_->if(++sends==1) throw TelegramFailure("timeout")}))
        assertFalse(sender.send("ttn",settings,1,"manual-01",message=::message).sent)
        assertEquals("unknown",j.state("ttn:batch:0"));assertNull(j.state("ttn"))
        assertFalse(sender.send("ttn",settings,1,message=::message).sent);assertEquals(1,sends)
        assertTrue(sender.send("ttn",settings,1,"manual-02",message=::message).sent);assertEquals(2,sends)
    }
    @Test fun partiallyFailedManualAlbumsPreserveAcknowledgedPagesAndAllPagesRecover()=runBlocking {
        val j=Journal();var sends=0;val sizes=mutableListOf<Int>()
        val sender=ReceivingTtnDelivery(j,TelegramDelivery(j,TelegramTransport {_,m->
            sizes+=if(m.album.isEmpty()) 1 else m.album.size
            if(++sends==2) throw TelegramFailure("forbidden",true)
        }))
        assertFalse(sender.send("ttn",settings,21,"manual-01",message=::message).sent)
        assertEquals("sent",j.state("ttn:batch:0"));assertEquals("rejected",j.state("ttn:batch:1"));assertNull(j.state("ttn"))
        assertFalse(sender.send("ttn",settings,21,message=::message).sent);assertEquals(2,sends)
        assertTrue(sender.send("ttn",settings,21,"manual-02",message=::message).sent)
        assertEquals(listOf(10,10,10,10,1),sizes);assertEquals("sent",j.state("ttn"))
    }
    @Test fun cancelledManualSendAlsoMarksCanonicalBatchUnknown()=runBlocking {
        val j=Journal();val entered=CompletableDeferred<Unit>();var calls=0
        val sender=ReceivingTtnDelivery(j,TelegramDelivery(j,TelegramTransport {_,_->calls++;entered.complete(Unit);awaitCancellation()}))
        val job=launch {sender.send("ttn",settings,1,"manual-01",message=::message)}
        entered.await();job.cancelAndJoin()
        assertEquals("unknown",j.state("ttn:batch:0"));assertFalse(sender.send("ttn",settings,1,message=::message).sent);assertEquals(1,calls)
    }
    @Test fun preparationOrDatasetGuardFailureNeverStartsHttp()=runBlocking {
        val j=Journal();var calls=0
        val sender=ReceivingTtnDelivery(j,TelegramDelivery(j,TelegramTransport {_,_->calls++}))
        assertFalse(sender.send("ttn",settings,1,"manual-01") {error("renderer failure")}.sent)
        assertTrue(runCatching {sender.send("ttn",settings,1,"manual-02",guard={error("dataset changed")},message=::message)}.isFailure)
        var current=true
        assertFalse(sender.send("ttn",settings,1,"manual-03",guard={check(current)}) {range->current=false;message(range)}.sent)
        assertEquals(0,calls);assertNull(j.state("ttn:batch:0"))
    }
    @Test fun concurrentReplayAndFailedJournalDoNotDuplicateHttp()=runBlocking {
        val j=Journal();var calls=0
        val transport=TelegramTransport {_,_->calls++;yield()}
        val sender=ReceivingTtnDelivery(j,TelegramDelivery(j,transport))
        val results=awaitAll(async {sender.send("ttn",settings,1,"manual-01",message=::message)},async {sender.send("ttn",settings,1,"manual-01",message=::message)})
        assertTrue(results.all {it.sent});assertEquals(1,calls)
        val failed=object:TelegramDeliveryJournal {override fun state(key:String):String?=null;override fun put(key:String,state:String) {error("disk failure")}}
        assertFalse(ReceivingTtnDelivery(failed,TelegramDelivery(failed,transport)).send("ttn",settings,1,"manual-02",message=::message).sent)
        assertEquals(1,calls)
    }
    @Test fun canonicalRateLimitIsRespectedEvenForFreshManualRequest()=runBlocking {
        val j=Journal();var now=1000L;var calls=0
        val sender=ReceivingTtnDelivery(j,TelegramDelivery(j,TelegramTransport {_,_->if(++calls==1) throw TelegramFailure("rate",true,30)}) {now}) {now}
        assertFalse(sender.send("ttn",settings,1,message=::message).sent)
        assertFalse(sender.send("ttn",settings,1,"manual-01",message=::message).sent);assertEquals(1,calls)
        now=31_000
        assertTrue(sender.send("ttn",settings,1,"manual-01",message=::message).sent);assertEquals(2,calls)
    }
    @Test fun receivingDialogRetryOnlyResumesUnconfirmedBatchAndDoesNotDuplicateAcknowledgedPages()=runBlocking {
        val j=Journal();var calls=0;val sizes=mutableListOf<Int>()
        val sender=ReceivingTtnDelivery(j,TelegramDelivery(j,TelegramTransport {_,m->
            sizes+=if(m.album.isEmpty()) 1 else m.album.size
            if(++calls==2) throw TelegramFailure("timeout")
        }))
        assertFalse(sender.send("ttn",settings,11,message=::message).sent)
        assertEquals("sent",j.state("ttn:batch:0"));assertEquals("unknown",j.state("ttn:batch:1"))
        assertTrue(sender.send("ttn",settings,11,retryFailed=true,message=::message).sent)
        assertEquals(listOf(10,1,1),sizes);assertEquals("sent",j.state("ttn"))
        assertTrue(sender.send("ttn",settings,11,retryFailed=true,message=::message).skipped);assertEquals(3,calls)
    }

}

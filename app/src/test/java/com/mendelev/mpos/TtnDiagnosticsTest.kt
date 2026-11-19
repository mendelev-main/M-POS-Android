package com.mendelev.mpos

import com.mendelev.mpos.telegram.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class TtnDiagnosticsTest {
    @Test fun rendererErrorKeepsSafeStageAndDoesNotStartHttpOrPoisonRetry():Unit=runBlocking {
        val states=mutableMapOf<String,String>();var calls=0
        val journal=object:TelegramDeliveryJournal {
            override fun state(key:String)=states[key]
            override fun put(key:String,state:String) {states[key]=state}
        }
        val delivery=TelegramDelivery(journal,TelegramTransport {_,_->calls++})
        val result=delivery.send("ttn",TelegramSettings()) {
            ttnStep(TtnStage.PAGE) {throw IllegalArgumentException("botToken=private customer@example.org")}
        }
        assertFalse(result.sent);assertTrue(result.message.contains("[PAGE/VALUE]"))
        assertFalse(result.message.contains("private"));assertFalse(result.message.contains("customer"))
        assertEquals(0,calls);assertNull(states["ttn"])
        assertTrue(delivery.send("ttn",TelegramSettings()) {TelegramMessage("fixture")}.sent)
        assertEquals(1,calls)
    }
    @Test fun readFailureDoesNotExposeContentsAndCancellationIsNeverWrapped() {
        try {ttnStep(TtnStage.READ) {throw java.io.IOException("secret /private/path")};fail()}
        catch(e:TelegramFailure) {assertTrue(e.safeMessage.contains("[READ/IO]"));assertFalse(e.safeMessage.contains("secret"))}
        val cancelled=CancellationException("cancel")
        try {ttnStep(TtnStage.LAYOUT) {throw cancelled};fail()}
        catch(e:CancellationException) {assertSame(cancelled,e)}
        val transport=TelegramFailure("Боту запрещено писать в чат",true)
        try {ttnStep(TtnStage.QUEUE) {throw transport};fail()}
        catch(e:TelegramFailure) {assertSame(transport,e)}
    }
}

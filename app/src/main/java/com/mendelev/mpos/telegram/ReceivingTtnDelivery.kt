package com.mendelev.mpos.telegram

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Serializes whole TTNs. Manual attempts have their own identity and mirror canonical batch states. */
internal class ReceivingTtnDelivery(private val journal:TelegramDeliveryJournal,private val delivery:TelegramDelivery,
    private val now:()->Long={System.currentTimeMillis()}) {
    private val mutex=Mutex()
    suspend fun send(key:String,settings:TelegramSettings,pages:Int,manualRequest:String?=null,retryFailed:Boolean=false,
        guard:()->Unit={},message:suspend(IntRange)->TelegramMessage):TelegramDeliveryResult=mutex.withLock {
        require(manualRequest==null || Regex("[A-Za-z0-9-]{8,100}").matches(manualRequest))
        guard()
        val root=manualRequest?.let {"$key:manual:$it"} ?: key
        if(journal.state(root)=="sent") return@withLock TelegramDeliveryResult(true,"Отправлено в Telegram",true)
        for((batch,range) in TtnPages.batches(pages).withIndex()) {
            guard()
            val canonical="$key:batch:$batch"
            val attempt=if(manualRequest==null) canonical else "$root:batch:$batch"
            val retry=journal.state(canonical)?.takeIf {it.startsWith("retry:")}?.substringAfter(":")?.toLongOrNull()
            if(retry!=null && retry>now())
                return@withLock TelegramDeliveryResult(false,"Telegram ограничил отправку. Повторите через ${((retry-now()+999)/1000).coerceAtLeast(1)} с")
            var admitted=false
            val result=try {
                delivery.send(attempt,settings,explicitRetry=retryFailed,beforeSend={
                    guard()
                    if(manualRequest!=null) {journal.put(canonical,"sending");admitted=true}
                }) {message(range)}
            } finally {
                // Unknown manual HTTP outcome must also stop an automatic resend of the same pages.
                if(manualRequest!=null && admitted) withContext(NonCancellable) {
                    journal.put(canonical,journal.state(attempt) ?: "unknown")
                }
            }
            if(!result.sent) return@withLock result
            if(manualRequest!=null) journal.put(canonical,"sent")
        }
        journal.put(key,"sent")
        if(root!=key) journal.put(root,"sent")
        TelegramDeliveryResult(true,"ТТН отправлена в Telegram")
    }
}

package com.mendelev.mpos.telegram

import android.content.Context
import android.util.AtomicFile
import androidx.room.withTransaction
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.shift.ShiftSummary
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.security.MessageDigest

internal class FileTelegramJournal(private val directory: File,private val normalize: (String)->String={it}): TelegramDeliveryJournal {
    private fun file(key: String)=AtomicFile(File(directory,MessageDigest.getInstance("SHA-256").digest(normalize(key).toByteArray()).joinToString("") {"%02x".format(it)}))
    @Synchronized override fun state(key: String): String? = synchronized(com.mendelev.mpos.data.backup.NativeRuntimeSnapshot.journalLock) {val f=file(key);return@synchronized if(!f.baseFile.exists() && !File(f.baseFile.path+".bak").exists()) null else f.openRead().bufferedReader().use {it.readText()}}
    @Synchronized override fun put(key: String,state: String): Unit = synchronized(com.mendelev.mpos.data.backup.NativeRuntimeSnapshot.journalLock) {
        check(directory.isDirectory || directory.mkdirs())
        val file=file(key);val out=file.startWrite()
        try {out.write(state.toByteArray());file.finishWrite(out)} catch(e:Exception) {file.failWrite(out);throw e}
    }
}
class TelegramRuntime private constructor(private val context: Context) {
    companion object {
        @Volatile private var instance: TelegramRuntime?=null
        fun get(context: Context): TelegramRuntime=instance ?: synchronized(this) {instance ?: TelegramRuntime(context.applicationContext).also {instance=it}}
    }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val journal=FileTelegramJournal(File(context.noBackupFilesDir,"telegram-delivery-v1")) {com.mendelev.mpos.data.backup.NativeRuntimeSnapshot.journalKey(context,it)}
    private val transport: TelegramTransport=TelegramHttpTransport()
    private val delivery=TelegramDelivery(journal,transport)
    private val shiftGroupDelivery=ClosedShiftGroupDelivery(journal,delivery)
    private val ttnDelivery=ReceivingTtnDelivery(journal,delivery)
    private val mutable=MutableStateFlow<String?>(null);val status=mutable.asStateFlow()
    private val working=MutableStateFlow(0);val pending=working.asStateFlow()
    fun settingsStore(generation: Long?=null)=TelegramSettingsStore(File(context.noBackupFilesDir,"telegram-settings-v1.enc"),TelegramKeystoreCipher(),dataset={com.mendelev.mpos.data.recovery.AppDataset.paths(context).id}) {
        Administration.session.state.value.let {Administration.session.allows(com.mendelev.mpos.core.access.AdminCapability.NETWORK) && (generation==null || it.generation==generation)}
    }
    private var receivingCacheKey=""
    private var receivingCache=emptyList<com.mendelev.mpos.domain.warehouse.PostedReceiving>()
    private val receivingLock=kotlinx.coroutines.sync.Mutex()
    private var inventoryCacheKey=""
    private var inventoryCache=emptyList<com.mendelev.mpos.domain.warehouse.InventoryRecord>()
    init { scope.launch {while(isActive) {
        try {sendInventoryReports()} catch(e:CancellationException) {throw e} catch(_:Exception) { /* Retry reading durable completed inventories next pass. */ }
        try {sendReceivingTtn()} catch(e:CancellationException) {throw e} catch(_:Exception) { /* Persisted receipts remain eligible on the next pass. */ }
        try {sendQueuedTerminalReports()} catch(e:CancellationException) {throw e} catch(_:Exception) { /* Keep saved reports for the next pass. */ }
        delay(30_000)
    }}}
    private suspend fun sendInventoryReports() {
        val dataset=com.mendelev.mpos.data.recovery.AppDataset.paths(context).id
        if(com.mendelev.mpos.data.recovery.AppDataset.runtime.blocking.value!=null) return
        val preferences=context.getSharedPreferences("inventory-telegram",Context.MODE_PRIVATE)
        val sinceKey="since:$dataset"
        if(!preferences.contains(sinceKey)) {
            check(preferences.edit().putLong(sinceKey,System.currentTimeMillis()).commit())
        }
        val since=preferences.getLong(sinceKey,Long.MAX_VALUE)
        val s=settingsStore().read()
        if(!s.enabled || s.botToken.isBlank() || s.chatId.isBlank()) return
        val network=context.getSystemService(android.net.ConnectivityManager::class.java)
        if(network.getNetworkCapabilities(network.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)!=true) return
        fun guard() {check(com.mendelev.mpos.data.recovery.AppDataset.paths(context).id==dataset && com.mendelev.mpos.data.recovery.AppDataset.runtime.blocking.value==null && settingsStore().read()==s)}
        val db=CatalogDatabase.get(context)
        val key="$dataset:${db.workspace().documentRevision(InventoryCodec.KEY)}"
        if(inventoryCacheKey!=key) {
            inventoryCache=InventoryRecordStore(db).state().document.history
            inventoryCacheKey=key
        }
        for(record in inventoryCache.filter {!it.cancelled && it.at>=since}) {
            val reportKey="inventory:v1:$dataset:${record.id}"
            if(journal.state(reportKey)=="sent") continue
            val pages=InventoryTelegramReport.pages(record)
            var complete=true
            for((index,text) in pages.withIndex()) {
                guard()
                val result=delivery.send("$reportKey:$index",s,beforeSend=::guard) {guard();TelegramMessage(text)}
                if(!result.sent) {complete=false;break}
            }
            if(complete) journal.put(reportKey,"sent")
        }
    }
    fun receivingCommitted() {scope.launch {try {sendReceivingTtn()} catch(e:CancellationException) {throw e} catch(_:Exception) {mutable.value="ТТН ожидает отправки в рабочую группу"}}}
    private suspend fun sendReceivingTtn() {
        receivingLock.lock()
        try {
            val s=settingsStore().read()
            if(!s.enabled || !s.receivingTtn || s.receivingSince<=0 || s.chatId.isBlank()) return
            val dataset=com.mendelev.mpos.data.recovery.AppDataset.paths(context).id
            if(s.receivingDataset!=dataset || com.mendelev.mpos.data.recovery.AppDataset.runtime.blocking.value!=null) return
            val network=context.getSystemService(android.net.ConnectivityManager::class.java)
            val capabilities=network.getNetworkCapabilities(network.activeNetwork)
            if(capabilities?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)!=true) return
            fun guard() {check(com.mendelev.mpos.data.recovery.AppDataset.paths(context).id==dataset && com.mendelev.mpos.data.recovery.AppDataset.runtime.blocking.value==null && settingsStore().read()==s) {"Данные или настройки изменились"}}
            guard()
            val db=CatalogDatabase.get(context)
            val revision=db.workspace().documentRevision(PostedReceivingCodec.KEY)
            val cacheKey="$dataset:$revision:${s.receivingSince}"
            if(receivingCacheKey!=cacheKey) {
                receivingCache=ReceivingPostingRepository(db).history().filter {it.at>=s.receivingSince}.sortedBy {it.at}
                receivingCacheKey=cacheKey
            }
            val rows=receivingCache
            for(record in rows) {
                guard()
                val key="receiving-ttn:v1:$dataset:${record.id}"
                if(journal.state(key)=="sent") continue
                val report=ReceivingTtn.from(record,record.receivedByName.ifBlank {"Не указан"},java.time.ZoneId.of(record.receivedZone.ifBlank {"UTC"}))
                val image=ReceivingTtnImage(report,context.resources.getFont(com.mendelev.mpos.R.font.manrope))
                val result=ttnDelivery.send(key,s,image.pages,guard=::guard) {range->
                    guard();ttnMessage(report,image,range)
                }
                if(!result.sent) mutable.value="ТТН: ${result.message}"
            }
        } finally {receivingLock.unlock()}
    }
    /** Wait after the financial commit. Null means automatic TTN notifications are disabled. */
    suspend fun confirmReceivingTtn(id:String,expectedDataset:String,retryFailed:Boolean=false):TelegramDeliveryResult? =
        sendReceivingTtnRecord(id,expectedDataset,onlyIfAutomatic=!retryFailed,retryFailed=retryFailed)
    /** Explicit history action sends the whole document, including previously acknowledged pages. */
    suspend fun resendReceivingTtn(id:String,expectedDataset:String,requestId:String):TelegramDeliveryResult =
        sendReceivingTtnRecord(id,expectedDataset,manualRequest=requestId)
            ?: TelegramDeliveryResult(false,"Telegram отключён")
    private suspend fun sendReceivingTtnRecord(id:String,expectedDataset:String,manualRequest:String?=null,
        onlyIfAutomatic:Boolean=false,retryFailed:Boolean=false):TelegramDeliveryResult?=withContext(Dispatchers.IO) {
        // The shared whole-document sender serializes HTTP; do not wait behind the entire auto backlog.
        try {
            val s=ttnStep(TtnStage.SETTINGS) {settingsStore().read()}
            if(onlyIfAutomatic && (!s.enabled || !s.receivingTtn)) return@withContext null
            if(!s.enabled) return@withContext TelegramDeliveryResult(false,"Включите Telegram в сетевых настройках")
            if(s.botToken.isBlank() || s.chatId.isBlank()) return@withContext TelegramDeliveryResult(false,"Укажите бота и рабочую группу в настройках Telegram")
            if(onlyIfAutomatic && (s.receivingSince<=0 || s.receivingDataset!=expectedDataset))
                return@withContext TelegramDeliveryResult(false,"Пересохраните настройки Telegram для текущей базы")
            ttnStep(TtnStage.SETTINGS) {s.validated(test=true)}
            fun guard() {if(com.mendelev.mpos.data.recovery.AppDataset.paths(context).id!=expectedDataset ||
                com.mendelev.mpos.data.recovery.AppDataset.runtime.blocking.value!=null || settingsStore().read()!=s) throw TelegramFailure("ТТН [DATASET]: данные или настройки изменились. Откройте историю заново")}
            guard()
            val record=ttnStep(TtnStage.READ) {PostedReceivingStore(CatalogDatabase.get(context)).find(id)}
                ?: return@withContext TelegramDeliveryResult(false,"Приёмка не найдена. Обновите историю")
            val report=ttnStep(TtnStage.CALC) {ReceivingTtn.from(record,record.receivedByName.ifBlank {"Не указан"},java.time.ZoneId.of(record.receivedZone.ifBlank {"UTC"}))}
            val image=ttnStep(TtnStage.LAYOUT) {ReceivingTtnImage(report,context.resources.getFont(com.mendelev.mpos.R.font.manrope))}
            val result=ttnStep(TtnStage.QUEUE) {ttnDelivery.send("receiving-ttn:v1:$expectedDataset:${record.id}",s,image.pages,manualRequest=manualRequest,retryFailed=retryFailed,guard=::guard) {range->
                guard();ttnMessage(report,image,range)
            }}.let {if(!it.sent && it.skipped) it.copy(message="Telegram не подтвердил отправку. Проверьте группу перед повтором") else it}
            mutable.value=result.message
            result
        } catch(e:CancellationException) {throw e}
        catch(e:Exception) {TelegramDeliveryResult(false,TelegramFailure.safe(e))}
    }
    private fun ttnMessage(report:ReceivingTtn,image:ReceivingTtnImage,range:IntRange):TelegramMessage = ttnStep(TtnStage.PAGE) {
        val attachments=range.map {page->TelegramAttachment("ttn-${page+1}.png","image/png",image.render(page))}
        if(attachments.size==1) TelegramMessage(report.caption,attachments.single()) else TelegramMessage(report.caption,album=attachments)
    }
    fun clearStatus() {mutable.value=null}
    private fun destination(s: TelegramSettings)=MessageDigest.getInstance("SHA-256").digest("${s.botToken}:${s.chatId}:${s.threadId}".toByteArray()).joinToString("") {"%02x".format(it)}
    private fun launch(block: suspend ()->Unit) {
        working.update {it+1}
        scope.launch {try {block()} catch(e:CancellationException) {throw e} catch(e:Exception) {mutable.value=TelegramFailure.safe(e)} finally {working.update {it-1}}}
    }
    fun test(draft: TelegramSettings,generation: Long,onResult: (String,Boolean)->Unit) {
        if(working.value>0) return
        launch {
            val result=try {
                check(Administration.session.state.value.let {it.active && it.generation==generation})
                val s=draft.validated(test=true)
                transport.send(s,TelegramMessage("🟢 <b>Telegram подключён</b>\nM POS Android успешно связался с рабочей группой."))
                "Тестовое сообщение отправлено" to false
            } catch(e:CancellationException) {throw e}
            catch(e:Exception) {TelegramFailure.safe(e) to true}
            withContext(Dispatchers.Main.immediate) {
                if(Administration.session.state.value.generation==generation) onResult(result.first,result.second)
            }
        }
    }
    internal fun shiftReportDestination(): String? = settingsStore().read()
        .takeIf {it.enabled && it.shiftClosed && it.botToken.isNotBlank() && it.chatId.isNotBlank()}
        ?.let(::destination)

    private suspend fun sendClosedGroup(s: TelegramSettings,id: String,guard: ()->Unit): List<String> {
        val recipient=destination(s)
        val db=CatalogDatabase.get(context)
        val reports=SmartXZReportStore(db)
        val terminal: (suspend ()->TelegramMessage)? = if(reports.isPending(id,recipient)) {
            { SmartXZReceipt.message(checkNotNull(reports.find(id))) }
        } else null
        val results=shiftGroupDelivery.send(id,recipient,s,guard,{shiftMessage(db.closedShiftSummary(id))},terminal)
        if(terminal!=null && results.all {it.sent}) {
            com.mendelev.mpos.core.operations.InstallationGate.write {guard();reports.sent(id,recipient)}
        }
        return results.mapIndexedNotNull {index,result->
            val title=if(index==0) "Рабочая группа" else "Z-отчёт iKassa"
            if(result.skipped) null else "$title: ${result.message}"
        }
    }

    private suspend fun sendQueuedTerminalReports() {
        val dataset=com.mendelev.mpos.data.recovery.AppDataset.paths(context).id
        if(com.mendelev.mpos.data.recovery.AppDataset.runtime.blocking.value!=null) return
        val s=settingsStore().read()
        if(!s.enabled || !s.shiftClosed || s.botToken.isBlank() || s.chatId.isBlank()) return
        val network=context.getSystemService(android.net.ConnectivityManager::class.java)
        if(network.getNetworkCapabilities(network.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)!=true) return
        fun guard() {check(com.mendelev.mpos.data.recovery.AppDataset.runtime.blocking.value==null &&
            com.mendelev.mpos.data.recovery.AppDataset.paths(context).id==dataset && settingsStore().read()==s)}
        for(id in SmartXZReportStore(CatalogDatabase.get(context)).pending(destination(s))) {
            guard()
            val delivered=sendClosedGroup(s,id,::guard)
            if(delivered.isNotEmpty()) mutable.value=delivered.joinToString(" · ")
        }
    }

    fun shiftCommitted(id: String,closed: Boolean) {
        launch {
            val s=settingsStore().read()
            if(!s.enabled || s.botToken.isBlank()) return@launch
            val dataset=com.mendelev.mpos.data.recovery.AppDataset.paths(context).id
            fun guard() {check(com.mendelev.mpos.data.recovery.AppDataset.runtime.blocking.value==null && com.mendelev.mpos.data.recovery.AppDataset.paths(context).id==dataset && settingsStore().read()==s) {"Данные или настройки изменились"}}
            guard()
            val results=mutableListOf<String>()
            if(s.chatId.isNotBlank() && (if(closed) s.shiftClosed else s.shiftOpened)) {
                try {
                    if(closed) results+=sendClosedGroup(s,id,::guard)
                    else {
                        val db=CatalogDatabase.get(context)
                        val result=delivery.send("shift:opened:$id:${destination(s)}",s,beforeSend=::guard) {
                            val (shift,number)=db.withTransaction {
                                val shift=db.shifts().shift(id) ?: error("Не найдена смена")
                                shift to ShiftReadIndex(db).numbers(listOf(id)).getValue(id)
                            }
                            TelegramMessage(TelegramMessages.opened(shift.actorName,com.mendelev.mpos.print.PrintDocuments.date(shift.openedAt),number))
                        }
                        if(!result.skipped) results+="Рабочая группа: ${result.message}"
                    }
                } catch(e:CancellationException) {throw e}
                catch(e:Exception) {results+="Рабочая группа: ${TelegramFailure.safe(e)}"}
            }
            // A group failure or disabled group notification must never suppress owner jobs.
            try {results+=ownerReports(s,id,closed)} catch(e:CancellationException) {throw e} catch(_:Exception) {results+="Не удалось подготовить статистику владельцу"}
            if(results.isNotEmpty()) mutable.value=results.joinToString(" · ")
        }
    }
    private val ownerReportsLock=kotlinx.coroutines.sync.Mutex()
    private suspend fun ownerReports(s: TelegramSettings,id: String,closedEvent: Boolean): List<String> {
        if(!s.enabled || s.botToken.isBlank() || s.ownerChatId.isBlank()) return emptyList()
        ownerReportsLock.lock()
        try {
            val db=CatalogDatabase.get(context)
            val shift=db.shifts().shift(id) ?: return listOf("Не найдена смена для отчёта владельцу")
            val at=if(closedEvent) shift.closedAt ?: return emptyList() else shift.openedAt
            val zone=java.time.ZoneId.of(shift.zoneId);val recipient=OwnerStatsRouting.recipient(s)
            val dataset=com.mendelev.mpos.data.recovery.AppDataset.paths(context).id
            val suffix=":$dataset:${destination(recipient)}"
            val results=mutableListOf<String>()
            fun guard() {check(com.mendelev.mpos.data.recovery.AppDataset.runtime.blocking.value==null && com.mendelev.mpos.data.recovery.AppDataset.paths(context).id==dataset && settingsStore().read()==s) {"Рабочие данные изменились"}}
            suspend fun send(kind: OwnerStatsKind,key: String,completed: OwnerReportPeriod?=null) {
                guard()
                val result=delivery.send(key,recipient,beforeSend=::guard) {
                    val value=db.ownerPanorama(id,kind,completed)
                    guard();OwnerPanoramaDelivery.message(context,value)
                }
                if(!result.sent && result.skipped) results+="${OwnerPanoramaDelivery.label(kind)}: проверьте результат предыдущей отправки в Telegram"
                else if(!result.skipped) results+="${OwnerPanoramaDelivery.label(kind)} владельцу: ${result.message}"
            }
            // Completed missed periods, including a holiday on the last day, are checked on next open/close.
            for(period in OwnerReportSchedule.completed(s,at,zone)) {
                guard()
                val key=OwnerReportSchedule.finalKey(period)+suffix
                if(journal.state(key) in setOf("sent","covered")) continue
                val closes=db.shifts().history().mapNotNull {past->past.closedAt?.let {time->
                    if(OwnerReportSchedule.date(time,zone)==period.through) time to journal.state(OwnerReportSchedule.closeKey(period,past.id)+suffix) else null
                }}
                if(OwnerReportCoverage.uncertain(closes)) {results+="${OwnerPanoramaDelivery.label(period.kind)}: проверьте результат предыдущей отправки в Telegram";continue}
                if(OwnerReportCoverage.retryNotDue(closes,System.currentTimeMillis())) continue
                val covered=OwnerReportCoverage.latestSent(closes)
                if(covered!=null && !db.ownerPeriodChanged(period,covered)) {journal.put(key,"covered");continue}
                send(period.kind,key,period)
            }
            if(closedEvent) {
                for(kind in OwnerReportSchedule.closingKinds(s,at,zone)) {
                    if(kind==OwnerStatsKind.SHIFT) {
                        // Preserve the prior delivery journal: upgrading an already reported shift must not resend it.
                        val old="bundle:v2:"+OwnerStatsRouting.key(kind,id,at,zone,0)+":${destination(recipient)}"
                        if(journal.state(old)!=null) continue
                        val oldFirst=OwnerStatsRouting.key(kind,id,at,zone,0)+":${destination(recipient)}"
                        if(journal.state(oldFirst)!=null) continue
                        send(kind,"owner-panorama:v1:SHIFT:close:$id"+suffix)
                    } else {
                        val period=OwnerReportSchedule.period(kind,OwnerReportSchedule.date(at,zone),zone)
                        send(kind,OwnerReportSchedule.closeKey(period,id)+suffix)
                    }
                }
            }
            return results
        } finally {ownerReportsLock.unlock()}
    }
    private fun shiftMessage(summary: ShiftSummary): TelegramMessage {
        check(!summary.shift.isOpen) {"Смена ещё открыта"}
        val report=TelegramReports.shift(summary)
        val bytes=MPosShiftReceiptImage.render(report)
        return TelegramMessage(MPosShiftReceipt.caption(report),TelegramAttachment("shift-report.png","image/png",bytes))
    }
    private val onlineSync=kotlinx.coroutines.sync.Mutex()
    private var onlineSignature: String?=null
    internal suspend fun syncOnline(backend: com.mendelev.mpos.backend.BackendSettings) {
        val site = com.mendelev.mpos.backend.SiteConnection.get(context)
        onlineSync.lock()
        try {
            if (!site.enabled.value) return
            val s=settingsStore().read()
            if(s.revision==0L || !com.mendelev.mpos.backend.DeviceTelegramSettings.shouldSync(s) || backend.url.isBlank() || backend.datasetId!=com.mendelev.mpos.data.recovery.AppDataset.paths(context).id || com.mendelev.mpos.data.recovery.AppDataset.runtime.blocking.value!=null) return
            val signature="${backend.target()}:${backend.datasetId}:${backend.telegramSettingsPath}:${s.revision}"
            if(signature==onlineSignature) return
            val store=com.mendelev.mpos.backend.BackendAccess(context,0).store
            check(store.read()==backend) {"Подключение изменилось"}
            withContext(Dispatchers.IO) {
                site.requireEnabled()
                com.mendelev.mpos.backend.DeviceTelegramSettings().sync(backend,s)
            }
            check(store.read()==backend && settingsStore().read()==s) {"Настройки изменились; синхронизация будет повторена"}
            onlineSignature=signature
            mutable.value=if(s.enabled && s.onlineOrders) "Уведомления рабочего устройства подключены на backend" else "Уведомления рабочего устройства отключены на backend"
        } finally {onlineSync.unlock()}
    }
    fun configurationSaved() {receivingCommitted();launch {
        try {syncOnline(com.mendelev.mpos.backend.BackendAccess(context,0).store.read())}
        catch(e:CancellationException) {throw e}
        catch(_:Exception) {mutable.value="Настройки сохранены на планшете. Уведомления рабочего устройства ожидают подключения к backend."}
    }}
}

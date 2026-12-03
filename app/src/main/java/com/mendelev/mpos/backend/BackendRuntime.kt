package com.mendelev.mpos.backend

import android.content.Context
import androidx.room.withTransaction
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.data.recovery.AppDataset
import com.mendelev.mpos.telegram.TelegramKeystoreCipher
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.random.Random

class BackendRuntime private constructor(private val context: Context) {
    companion object {
        @Volatile private var instance: BackendRuntime?=null
        fun get(context: Context)=instance ?: synchronized(this) {instance ?: BackendRuntime(context.applicationContext).also {instance=it}}
    }
    private val connectionState=MutableStateFlow<String?>(null);val connection=connectionState.asStateFlow()
    private val operation=Mutex()
    private val projection=Any()
    private val acceptedHere=mutableSetOf<String>()
    private val inboxState=MutableStateFlow<List<JSONObject>>(emptyList());val orders=inboxState.asStateFlow()
    private val recordState=MutableStateFlow<List<OnlineAcceptance>>(emptyList());val accepted=recordState.asStateFlow()
    private val statusState=MutableStateFlow("Backend не настроен");val status=statusState.asStateFlow()
    private val busyState=MutableStateFlow(false);val busy=busyState.asStateFlow()
    private val demandState=MutableStateFlow(false);val overloaded=demandState.asStateFlow()
    private val deliverySchedules=BackendDeliverySchedules()
    private val publication=BackendPublication(context,availabilityStarted={deliverySchedules.forSettings(it).availability.begin()})
    private val settings=BackendAccess(context,0).store
    private val site = SiteConnection.get(context)
    val siteEnabled = site.enabled

    suspend fun setSiteEnabled(enabled: Boolean, generation: Long) = withContext(Dispatchers.IO) {
        operation.withLock {
            val access = BackendAccess(context, generation)
            access.requireSession()
            check(AppDataset.runtime.blocking.value == null) { "Дождитесь завершения восстановления" }
            val configuration = settings.read()
            if (enabled) {
                configuration.validated()
                check(configuration.datasetId == AppDataset.paths(context).id) {
                    "Сохраните подключение для текущих данных планшета"
                }
            } else if (site.enabled.value) {
                val db = CatalogDatabase.get(context)
                db.withTransaction {
                    val pending = OnlineOrderRepository(db).activeRecords(configuration.target())
                        .firstOrNull { it.dataset == configuration.datasetId && siteOrderBlocksDisconnect(it) }
                    check(pending == null) { "Завершите или отмените онлайн-заказ № ${pending?.let { it.externalId.ifBlank { it.orderId } }}" }
                    val documents = db.workspace().workspaceDocuments()
                    val current = documents.firstOrNull { it.id == "current" }?.let { WorkspaceCodec.cart(it.payload) }
                    check(current?.loyalty == null) { "Завершите текущий чек с клиентом или уберите клиента" }
                    val parked = documents.filter { it.id.startsWith("parked:") }
                        .map { WorkspaceCodec.parked(it.id, it.revision, it.payload) }
                        .firstOrNull { it.cart.loyalty != null }
                    check(parked == null) { "Завершите отложенный чек с клиентом «${parked?.cart?.details?.label}» или уберите клиента" }
                }
            }
            access.requireSession()
            site.save(enabled)
            if (!enabled) {
                connectionState.value = null
                synchronized(projection) { inboxState.value = emptyList(); recordState.value = emptyList() }
                demandState.value = false
                statusState.value = "Сайт отключён на этом планшете"
            }
        }
    }

    private fun usable(s: BackendSettings)=s.url.isNotBlank() && s.datasetId==AppDataset.paths(context).id && AppDataset.runtime.blocking.value==null
    private fun current(expected: BackendSettings): BackendSettings {
        site.requireEnabled()
        check(expected.url.isNotBlank()) {"Сначала сохраните подключение в настройках backend"}
        check(usable(expected)) {"После восстановления копии сохраните подключение заново"}
        return settings.read().also {check(it==expected) {"Подключение изменилось; действие остановлено"}}
    }
    private fun inbox(s: BackendSettings)=OrderInbox(File(context.noBackupFilesDir,"backend-inbox-${s.target()}-${s.datasetId}.enc"),TelegramKeystoreCipher("mpos.backend.inbox.v1"))
    private fun showInbox(rows: List<JSONObject>)=synchronized(projection) {
        val filtered=rows.filter {"${it.optString("_mposTarget")}:${it.getString("id")}" !in acceptedHere}
        if(inboxState.value.map {it.toString()}!=filtered.map {it.toString()}) inboxState.value=filtered
    }
    /** Called from repeatOnLifecycle(STARTED); leaving the foreground cancels SSE and retries. */
    suspend fun foreground(): Unit=withContext(Dispatchers.IO) {
        backendConfigurations(settings.refreshState(),AppDataset.runtime.blocking.map { it != null },AppDataset.paths(context).id,site.enabled).collectLatest {s->
            connectionState.value=s?.let {it.target()+":"+it.datasetId}
            synchronized(projection) {inboxState.value=emptyList();recordState.value=emptyList()}
            if(s==null) {statusState.value=if(site.enabled.value) "Backend не настроен или временно недоступен" else "Сайт отключён на этом планшете";return@collectLatest}
            coroutineScope {
                val inventory=MutableStateFlow<String?>(null)
                if(s.receiveOrders) {
                    launch {listen(s)}
                    launch {OnlineAvailabilityChanges(CatalogDatabase.get(context)).observe().collect {inventory.value=it;if(it==null) statusState.value="Не удалось прочитать остатки для сайта; проверка будет повторена"}}
                }
                launch {poll(s,inventory)}
                awaitCancellation()
            }
        }
    }
    private suspend fun listen(s: BackendSettings) {
        val job=currentCoroutineContext()[Job]!!
        val repo=OnlineOrderRepository(CatalogDatabase.get(context))
        var bootstrapFailures=0
        while(currentCoroutineContext().isActive) {
            try {
                val records=repo.activeRecords(s.target())
                val stored=inbox(s).read()
                val known=stored.mapNotNull {repo.record(OnlineOrderCodec.session(s.target(),it.getString("id")))?.orderId}.toSet()
                synchronized(projection) {job.ensureActive();current(s);recordState.value=records;showInbox(inbox(s).merge(emptyList(),known+records.map {it.orderId}.toSet()))}
                break
            } catch(e:CancellationException) {throw e}
            catch(_:Exception) {
                statusState.value="Не удалось прочитать события. Перезапись остановлена; проверка будет повторена"
                delay(minOf(60_000L,5000L shl minOf(bootstrapFailures++,4)))
            }
        }
            var attempt=0
            while(currentCoroutineContext().isActive) {
                var retry=0L;var status: Int?=null
                try {
                    current(s)
                    statusState.value="Подключаем канал заказов…"
                    OrderStream().read(s) {event->
                        job.ensureActive();current(s)
                        event.retryMillis?.let {retry=it}
                        if(event.type=="sleeping") statusState.value="Сайт в режиме сна; подключение повторится по расписанию сервера"
                        if(event.type=="ready") {attempt=0;statusState.value="Канал заказов подключён"}
                        OrderEvents.orders(event)?.let {rows->
                            val records=repo.activeRecords(s.target())
                            val known=(rows+inbox(s).read()).mapNotNull {row->repo.record(OnlineOrderCodec.session(s.target(),row.getString("id")))?.orderId}.toSet()
                            job.ensureActive();current(s)
                            rows.forEach {it.put("_mposTarget",s.target()).put("_mposDataset",s.datasetId)}
                            synchronized(projection) {job.ensureActive();current(s);recordState.value=records;showInbox(inbox(s).merge(rows,records.map {it.orderId}.toSet()+known))}
                            attempt=0;statusState.value="Канал заказов подключён"
                        }
                    }
                } catch(e:CancellationException) {throw e}
                catch(e:BackendFailure) {statusState.value=e.message ?: "Нет связи с backend";status=e.status}
                catch(_:Exception) {statusState.value="Не удалось сохранить или прочитать события. Повтор после восстановления связи"}
                delay(backendStreamDelay(attempt++,retry,status,Random.nextLong(500)))
            }
    }
    private suspend fun poll(s: BackendSettings,inventory: StateFlow<String?>) {
        val recovery=BackendRetry();val telegram=BackendRetry();val loyalty=BackendRetry()
        val session=deliverySchedules.forSettings(s);val heartbeat=session.heartbeat;val availability=session.availability
        var recovered=false
        while(currentCoroutineContext().isActive) {
            if(recovery.due(System.currentTimeMillis())) {
                try {recover(s);recovered=true;recovery.success(System.currentTimeMillis())}
                catch(e:CancellationException) {throw e}
                catch(e:Exception) {recovered=false;recovery.failure(System.currentTimeMillis(),(e as? BackendFailure)?.status);statusState.value=if(e is BackendFailure) e.message.orEmpty() else "Подтверждения заказов ожидают связи с backend"}
            }
            if(telegram.due(System.currentTimeMillis())) {
                try {com.mendelev.mpos.telegram.TelegramRuntime.get(context).syncOnline(s);telegram.success(System.currentTimeMillis())}
                catch(e:CancellationException) {throw e}
                catch(_:Exception) {telegram.postpone(System.currentTimeMillis(),30_000)}
            }
            if(loyalty.due(System.currentTimeMillis())) {
                try {LoyaltyDelivery.sync(context,s);loyalty.success(System.currentTimeMillis())}
                catch(e:CancellationException) {throw e}
                catch(_:Exception) {loyalty.failure(System.currentTimeMillis())}
            }
            val token=inventory.value
            if(s.receiveOrders && availability.due(token,System.currentTimeMillis())) {
                try {operation.withLock {val sent=publication.availability(current(s),emptyList());currentCoroutineContext().ensureActive();current(s);availability.success(sent,System.currentTimeMillis())}}
                catch(e:CancellationException) {throw e}
                catch(e:Exception) {availability.failure(System.currentTimeMillis(),(e as? BackendFailure)?.status);statusState.value="Доступность товаров ожидает связи с backend"}
            }
            if(s.receiveOrders && recovered && availability.isCurrent(inventory.value) && heartbeat.due(System.currentTimeMillis())) {
                try {val job=currentCoroutineContext()[Job]!!;operation.withLock {if(heartbeat.due(System.currentTimeMillis()) && availability.isCurrent(inventory.value)) {demandState.value=publication.demand(s);publication.heartbeat(current(s)) {job.ensureActive();current(s)};heartbeat.success(System.currentTimeMillis())}}}
                catch(e:CancellationException) {throw e}
                catch(e:Exception) {heartbeat.failure(System.currentTimeMillis(),(e as? BackendFailure)?.status);statusState.value="Активность планшета ожидает связи с backend"}
            }
            delay(2000)
        }
    }
    suspend fun preview(generation: Long): Pair<BackendSettings,MenuPublication> = withContext(Dispatchers.IO) {
        val access=BackendAccess(context,generation);access.requireSession();val s=access.store.read();current(s)
        s to publication.preview(s)
    }
    suspend fun publish(s: BackendSettings,p: MenuPublication,generation: Long): Result<String> = withContext(Dispatchers.IO) {operation.withLock {
        busyState.value=true
        try {Result.success(publication.publish(s,p,{BackendAccess(context,generation).requireSession();current(s)}) {statusState.value=it}.also {statusState.value=it})}
        catch(e:CancellationException) {throw e}
        catch(e:Exception) {val message="Публикация не завершена. Часть данных могла сохраниться на сервере. "+(if(e is BackendFailure || e is IllegalStateException) e.message else "Проверьте подключение и повторите действие");statusState.value=message;Result.failure(IllegalStateException(message,e))}
        finally {busyState.value=false}
    }}
    suspend fun setDemand(value: Boolean): String=withContext(Dispatchers.IO) {operation.withLock {
        val s=settings.read();current(s);publication.storeDemand(s,value);demandState.value=value
        try {publication.heartbeat(s);"Загрузка передана на сайт"} catch(e:CancellationException) {throw e} catch(_:Exception) {"Загрузка сохранена на планшете; отправка на сайт ожидает связи"}
    }}
    suspend fun refreshInbox(): Unit=withContext(Dispatchers.IO) {operation.withLock {
        busyState.value=true
        try {
            val s=settings.read();current(s)
            check(s.receiveOrders) {"Включите получение онлайн-заказов в настройках"}
            val fresh=OrderDirectory().current(s)
            currentCoroutineContext().ensureActive();current(s)
            val repo=OnlineOrderRepository(CatalogDatabase.get(context))
            val records=repo.activeRecords(s.target())
            val known=records.map {it.orderId}.toSet()+fresh.mapNotNull {row->repo.record(OnlineOrderCodec.session(s.target(),row.getString("id")))?.orderId}.toSet()
            fresh.forEach {it.put("_mposTarget",s.target()).put("_mposDataset",s.datasetId)}
            synchronized(projection) {
                showInbox(inbox(s).reconcileCurrent(fresh,known))
                recordState.value=records
            }
        } finally {busyState.value=false}
    }}
    internal suspend fun orderHistory(cursor: String?): OrderHistoryPage=withContext(Dispatchers.IO) {
        val s=settings.read();current(s)
        val page=OrderDirectory().history(s,cursor)
        currentCoroutineContext().ensureActive();current(s)
        page.orders.forEach {it.put("_mposTarget",s.target()).put("_mposDataset",s.datasetId)}
        page
    }
    suspend fun accept(order: JSONObject,estimate: String): String=withContext(Dispatchers.IO) {operation.withLock {
        busyState.value=true
        try {
            val s=settings.read();current(s)
            check(s.receiveOrders) {"Включите получение онлайн-заказов в сетевых настройках"}
            check(!inbox(s).isRemoved(order.getString("id"))) {"Заказ уже удалён. Откройте актуальный список событий"}
            check(order.optString("_mposTarget")==s.target() && order.optString("_mposDataset")==s.datasetId) {"Подключение изменилось. Откройте заказ из актуального списка событий"}
            val repo=OnlineOrderRepository(CatalogDatabase.get(context))
            val customerId=order.optString("customer_id").takeIf {Regex("[A-Za-z0-9_-]{1,100}").matches(it) && it!="null"}
            val loyalty=customerId?.let {id->
                try {LoyaltyServices.api(context).profile(id)}
                catch(e:CancellationException) {throw e}
                catch(_:Exception) {com.mendelev.mpos.domain.loyalty.LoyaltySelection(s.loyaltyTarget(),com.mendelev.mpos.domain.loyalty.LoyaltyCustomer(id,order.optString("customer_name").takeUnless {it.isBlank() || it=="null"} ?: "Клиент",order.optString("phone").takeUnless {it=="null"}.orEmpty()),emptyList(),datasetId=s.datasetId)}
            }
            current(s)
            val record=repo.accept(order,s.target(),s.datasetId,estimate,loyalty)
            synchronized(projection) {
                acceptedHere+="${s.target()}:${record.orderId}"
                inboxState.value=inboxState.value.filterNot {it.getString("id")==record.orderId}
            }
            recordState.value=repo.activeRecords(s.target())
            showInbox(inbox(s).merge(emptyList(),recordState.value.map {it.orderId}.toSet()))
            // The accepted order already exists locally. A network error must not present it as absent.
            val confirmed=try {acknowledge(s,record,repo)} catch(e:CancellationException) {throw e} catch(_:Exception) {false}
            com.mendelev.mpos.print.PrintRuntime.get(context).autoPark(record.sessionId)
            if(confirmed) "Заказ принят и добавлен в Отложенные" else "Заказ сохранён в Отложенных. Подтверждение на сервере ожидает связи"
        } finally {busyState.value=false}
    }}
    suspend fun deleteNewOrder(order: JSONObject,generation: Long)=withContext(Dispatchers.IO) {operation.withLock {
        busyState.value=true
        try {
            val s=settings.read();current(s)
            val id=order.getString("id")
            OnlineOrderDeletion().delete(s,id,generation,before={
                current(s)
                check(order.optString("_mposTarget")==s.target() && order.optString("_mposDataset")==s.datasetId) {"Подключение изменилось. Откройте заказ из актуального списка"}
                check(order.optString("status")=="new") {"Удалить можно только новый заказ из событий"}
                check(OnlineOrderRepository(CatalogDatabase.get(context)).record(OnlineOrderCodec.session(s.target(),id))==null) {"Заказ уже принят на этом планшете"}
            },after={
                current(s)
                val remaining=inbox(s).remove(id)
                synchronized(projection) {acceptedHere+="${s.target()}:$id";inboxState.value=inboxState.value.filterNot {it.getString("id")==id}}
                showInbox(remaining)
            })
        } finally {busyState.value=false}
    }}
    suspend fun retryAcceptance(session: String): String=withContext(Dispatchers.IO) {operation.withLock {
        val s=settings.read();current(s);val repo=OnlineOrderRepository(CatalogDatabase.get(context))
        val record=repo.record(session)?.takeIf {it.target==s.target() && it.dataset==s.datasetId} ?: error("Онлайн-заказ не найден для текущего подключения")
        check(!record.cancelPending && record.conflict.isEmpty()) {"Проверьте состояние заказа"}
        check(acknowledge(s,record,repo)) {"Подтверждение ожидает связи"}
        "Принятие подтверждено на сервере"
    }}
    suspend fun ready(session: String): String=withContext(Dispatchers.IO) {operation.withLock {
        val s=settings.read();current(s);val repo=OnlineOrderRepository(CatalogDatabase.get(context))
        val record=repo.record(session)?.takeIf {it.target==s.target() && it.dataset==s.datasetId} ?: error("Онлайн-заказ не найден для текущего подключения")
        repo.markReady(session)
        recordState.value=repo.activeRecords(s.target())
        val confirmed=try {acknowledge(s,record.copy(ready=true),repo)} catch(e:CancellationException) {throw e} catch(_:Exception) {false}
        if(confirmed) "Готовность подтверждена на сервере" else "Готово на планшете. Подтверждение на сервере ожидает связи"
    }}
    suspend fun cancel(session: String): String=withContext(Dispatchers.IO) {operation.withLock {
        val s=settings.read();current(s);val repo=OnlineOrderRepository(CatalogDatabase.get(context))
        val r=repo.record(session)?.takeIf {it.target==s.target() && it.dataset==s.datasetId} ?: error("Онлайн-заказ не найден для текущего подключения")
        repo.cancel(session)
        val done=try {acknowledge(s,r.copy(cancelPending=true),repo)} catch(e:CancellationException) {throw e} catch(_:Exception) {false}
        recordState.value=repo.activeRecords(s.target())
        if(done) "Заказ отменён на сайте и на планшете" else "Отмена сохранена. Подтверждение на сайте ожидает связи; оплата заблокирована"
    }}
    private suspend fun acknowledge(s: BackendSettings,r: OnlineAcceptance,repo: OnlineOrderRepository): Boolean {
        if(r.dataset!=s.datasetId || r.target!=s.target() || !repo.localExists(r)) return false
        val http=BackendHttp()
        if(r.cancelPending) {
            current(s)
            val result=http.json(s,s.ordersPath+"/${r.orderId}/status","PATCH",JSONObject().put("status","cancelled"))
            check(result.opt("ok")==true && result.optJSONObject("order")?.optString("id")==r.orderId && result.getJSONObject("order").optString("status")=="cancelled")
            currentCoroutineContext().ensureActive();current(s)
            repo.finishCancel(r.sessionId)
            try {publication.availability(current(s),listOf(r.orderId))} catch(e:CancellationException) {throw e} catch(_:Exception) {}
            return true
        }
        if(!r.accepted) {
            current(s)
            val result=try {OnlineOrderTransport(http).accept(s,r.orderId,r.estimate)} catch(e:BackendFailure) {
                currentCoroutineContext().ensureActive();current(s)
                if(e.status==409 && e.orderId==r.orderId && e.orderStatus in setOf("ready","preparing")) {
                    repo.update(r.sessionId) {current(s);it.copy(accepted=true,ready=e.orderStatus=="ready",readyConfirmed=e.orderStatus=="ready")}
                    return true
                }
                if(e.status==409 && e.orderId==r.orderId && e.orderStatus=="cancelled") repo.update(r.sessionId) {current(s);it.copy(conflict="cancelled")}
                throw e
            }
            check(result.opt("ok")==true && result.optJSONObject("order")?.optString("id")==r.orderId && result.getJSONObject("order").optString("status")=="accepted") {"Backend не подтвердил принятие"}
            currentCoroutineContext().ensureActive();current(s)
            repo.update(r.sessionId) {current(s);it.copy(accepted=true)}
        }
        if(r.ready && !r.readyConfirmed) {
            current(s)
            OnlineOrderTransport(http).ready(s,r.orderId)
            currentCoroutineContext().ensureActive();current(s)
            repo.update(r.sessionId) {current(s);it.copy(readyConfirmed=true)}
        }
        recordState.value=repo.activeRecords(s.target())
        return true
    }
    private suspend fun recover(s: BackendSettings)=operation.withLock {
        val db=CatalogDatabase.get(context);val repo=OnlineOrderRepository(db)
        val records=repo.recoveryRecords(s.target(),s.datasetId)
        records.filter {!it.cancelled && (it.cancelPending || it.conflict.isEmpty() && (!it.accepted || it.ready && !it.readyConfirmed))}.forEach {r->
            try {acknowledge(s,r,repo)} catch(e:CancellationException) {throw e}
            catch(e:BackendFailure) {if(e.status !in listOf(404,409)) throw e;statusState.value="Проверьте подтверждение заказа ${r.externalId}: HTTP ${e.status}"}
        }
        val paid=records.filter {!it.settled && db.sales().session(it.sessionId)!=null}
        paid.chunked(100).forEach {batch->
            // A complete new availability snapshot is necessary before releasing website reservations.
            publication.availability(current(s),batch.map {it.orderId})
            currentCoroutineContext().ensureActive();current(s)
            batch.forEach {r->repo.update(r.sessionId) {current(s);it.copy(settled=true)}}
        }
        recordState.value=repo.activeRecords(s.target())

    }
}

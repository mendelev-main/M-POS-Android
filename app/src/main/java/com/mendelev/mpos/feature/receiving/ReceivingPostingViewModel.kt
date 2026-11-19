package com.mendelev.mpos.feature.receiving

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mendelev.mpos.data.local.ReceivingPostingAccess
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.warehouse.*
import com.mendelev.mpos.telegram.TelegramDeliveryResult
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID

enum class ReceivingTtnState { NONE, SENDING, FAILED, SENT, SKIPPED }
data class ReceivingPostingUi(val pending:Boolean=false,val unresolved:ReceivingPostCommand?=null,val committed:String?=null,
    val history:List<PostedReceiving> = emptyList(),val message:String?=null,
    val ttnState:ReceivingTtnState=ReceivingTtnState.NONE,val ttnError:String?=null,val readyToClose:Boolean=false)
class ReceivingPostingViewModel(private val access:ReceivingPostingAccess,
    private val sendTtn:suspend(String,Boolean)->TelegramDeliveryResult?={_,_->null}):ViewModel() {
    private val mutable=MutableStateFlow(ReceivingPostingUi());val state=mutable.asStateFlow()
    fun reopenForms()=Unit
    fun refresh() {
        if(state.value.pending || state.value.unresolved!=null || (state.value.committed!=null && !state.value.readyToClose)) return
        mutable.update {it.copy(pending=true)}
        viewModelScope.launch {
            try {val rows=withContext(Dispatchers.IO) {access.history()};mutable.update {it.copy(history=rows,message=null)}}
            catch(e:CancellationException) {throw e}
            catch(_:Exception) {mutable.update {it.copy(message="Не удалось прочитать историю приходов. Данные не сброшены")}}
            finally {mutable.update {it.copy(pending=false)}}
        }
    }
    fun post(owner:String,revision:Long,draft:ReceivingDraft,overage:Boolean) {
        if(state.value.pending || state.value.unresolved!=null || state.value.committed!=null) return
        val c=ReceivingPostCommand(UUID.randomUUID().toString(),owner,revision,draft,overage)
        try {c.validate()} catch(e:Exception) {mutable.update {it.copy(message=e.message)};return}
        submit(c)
    }
    fun retry() {if(!state.value.pending && state.value.committed==null) state.value.unresolved?.let(::submit)}
    fun acknowledge() {
        if(!state.value.pending && state.value.unresolved==null) mutable.update {it.copy(committed=null,message=null,ttnState=ReceivingTtnState.NONE,ttnError=null,readyToClose=false)}
    }
    fun closeSaved() {
        if(!state.value.pending && state.value.committed!=null) mutable.update {it.copy(readyToClose=true)}
    }
    fun retryTtn() {
        val before=state.value;val id=before.committed ?: return
        if(before.pending || before.ttnState!=ReceivingTtnState.FAILED) return
        mutable.update {it.copy(pending=true,ttnState=ReceivingTtnState.SENDING,ttnError=null,readyToClose=false)}
        viewModelScope.launch {try {deliver(id,true)} finally {mutable.update {it.copy(pending=false)}}}
    }
    private fun submit(c:ReceivingPostCommand) {
        mutable.update {it.copy(pending=true,unresolved=c,message=null,readyToClose=false)}
        viewModelScope.launch {
            try {
                val id=try {withContext(Dispatchers.IO) {access.outcome(c) ?: access.commit(c)}}
                catch(e:CancellationException) {throw e}
                catch(e:Exception) {
                    try {
                        val known=withContext(Dispatchers.IO) {access.outcome(c)}
                        if(known==null) mutable.update {it.copy(unresolved=null,message=if(e is CatalogFailure) e.message else "Приход не проведён. Введённые данные сохранены")}
                        known
                    } catch(e2:CancellationException) {throw e2}
                    catch(_:Exception) {mutable.update {it.copy(unresolved=c,message="Результат проведения неизвестен. Проверьте ту же команду")};null}
                }
                if(id!=null) {
                    mutable.update {it.copy(unresolved=null,committed=id,message=if(c.draft.order==null) "Приход проведён без заказа" else "Приход проведён. Заказ закрыт",ttnState=ReceivingTtnState.SENDING,ttnError=null)}
                    // A network failure belongs only to the saved document, never to access.commit().
                    deliver(id,false)
                    try {val rows=withContext(Dispatchers.IO) {access.history()};mutable.update {it.copy(history=rows)}}
                    catch(e:CancellationException) {throw e}
                    catch(_:Exception) {mutable.update {it.copy(message="Приход проведён. Не удалось перечитать историю; повторите чтение")}}
                }
            } finally {mutable.update {it.copy(pending=false)}}
        }
    }
    private suspend fun deliver(id:String,retry:Boolean) {
        try {
            val result=withContext(Dispatchers.IO) {sendTtn(id,retry)}
            mutable.update {it.copy(ttnState=when {result==null->ReceivingTtnState.SKIPPED;result.sent->ReceivingTtnState.SENT;else->ReceivingTtnState.FAILED},
                ttnError=result?.takeUnless {r->r.sent}?.message,readyToClose=result==null || result.sent)}
        } catch(e:CancellationException) {
            mutable.update {it.copy(ttnState=ReceivingTtnState.FAILED,ttnError="Подтверждение отправки прервано. Проверьте группу перед повтором",readyToClose=false)}
            throw e
        }
        catch(_:Exception) {mutable.update {it.copy(ttnState=ReceivingTtnState.FAILED,ttnError="Telegram не подтвердил отправку. Проверьте группу перед повтором",readyToClose=false)}}
    }
}

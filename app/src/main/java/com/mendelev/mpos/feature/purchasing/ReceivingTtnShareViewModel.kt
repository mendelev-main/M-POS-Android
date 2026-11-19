package com.mendelev.mpos.feature.purchasing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mendelev.mpos.core.ui.TransientMessages
import com.mendelev.mpos.telegram.TelegramDeliveryResult
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

internal data class TtnShareTarget(val id:String,val dataset:String,val number:String,val date:String,val supplier:String)
internal class ReceivingTtnShareViewModel(private val send:suspend(String,String,String)->TelegramDeliveryResult):ViewModel() {
    data class Ui(val target:TtnShareTarget?=null,val sending:Boolean=false,val error:String?=null)
    private val mutable=MutableStateFlow(Ui());val state=mutable.asStateFlow()
    private val feedback=TransientMessages(viewModelScope);val notices=feedback.state
    fun prepare(target:TtnShareTarget) {if(!state.value.sending) mutable.value=Ui(target)}
    fun dismiss() {if(!state.value.sending) mutable.value=Ui()}
    fun submit() {
        val before=state.value;val target=before.target ?: return
        if(before.sending) return
        mutable.value=Ui(sending=true)
        val request=UUID.randomUUID().toString()
        feedback.show("Отправка ТТН в Telegram…")
        viewModelScope.launch {
            try {val result=withContext(Dispatchers.IO) {send(target.id,target.dataset,request)}
                if(result.sent) feedback.show(result.message) else mutable.value=state.value.copy(error=result.message)
            }
            catch(e:CancellationException) {throw e}
            catch(_:Exception) {mutable.value=state.value.copy(error="Не удалось подтвердить отправку ТТН. Проверьте рабочую группу")}
            finally {mutable.value=state.value.copy(sending=false)}
        }
    }
}

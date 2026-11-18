package com.mendelev.mpos.feature.access

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.core.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AdminViewModel : ViewModel() {
    data class Ui(val busy: Boolean=false,val error: String?=null,val temporaryAvailable:Boolean=false,val codeSent:Boolean=false)
    private val mutable=MutableStateFlow(Ui())
    val state=mutable.asStateFlow()
    fun availability(context: android.content.Context) {viewModelScope.launch {val available=TemporaryAdminAccess(context.applicationContext).available();mutable.value=state.value.copy(temporaryAvailable=available)}}
    fun temporary(context:android.content.Context,code:CharArray?=null) {
        if(state.value.busy) {code?.fill('\u0000');return}
        mutable.value=state.value.copy(busy=true,error=null)
        viewModelScope.launch {
            try {
                val access=TemporaryAdminAccess(context.applicationContext)
                if(code==null) {access.request();mutable.value=state.value.copy(busy=false,codeSent=true)}
                else {val ok=access.login(code);mutable.value=state.value.copy(busy=false,error=if(ok) null else "Неверный или истёкший код")}
            } catch(e:CancellationException) {throw e}
            catch(e:com.mendelev.mpos.domain.catalog.CatalogFailure) {mutable.value=state.value.copy(busy=false,error=e.message)}
            catch(_:Exception) {mutable.value=state.value.copy(busy=false,error="Не удалось выполнить вход. Проверьте Telegram владельца или повторите позже")}
            finally {code?.fill('\u0000')}
        }
    }
    fun login(password: CharArray) {
        if(state.value.busy) {password.fill('\u0000');return}
        mutable.value=state.value.copy(busy=true,error=null)
        viewModelScope.launch {
            try {val ok=Administration.session.login(password);mutable.value=state.value.copy(busy=false,error=if(ok) null else "Неверный пароль")}
            catch(e: CancellationException) {throw e}
            catch(_: Exception) {mutable.value=state.value.copy(busy=false,error="Вход недоступен. При нескольких неверных попытках подождите 30 секунд")}
            finally {password.fill('\u0000')}
        }
    }
    fun logout() {
        if(state.value.busy) return
        mutable.value=Ui(true)
        viewModelScope.launch {try {Administration.session.logout()} finally {mutable.value=Ui()}}
    }
}

@Composable fun AdminControl(model: AdminViewModel=viewModel(),compact: Boolean=false,onPanel: (() -> Unit)?=null,iconOnly: Boolean=false) {
    val context=androidx.compose.ui.platform.LocalContext.current
    var temporary by remember {mutableStateOf(false)}
    val session by Administration.session.state.collectAsStateWithLifecycle()
    val ui by model.state.collectAsStateWithLifecycle()
    var opened by remember {mutableStateOf(false)}
    // Deliberately not rememberSaveable: password never enters saved instance state.
    var password by remember {mutableStateOf("")}
    LaunchedEffect(session.active) {
        if(session.active && opened) {opened=false;password="";onPanel?.invoke()}
        if(!session.active) password=""
    }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        if(iconOnly) Surface(onClick={if(session.active) onPanel?.invoke() else opened=true},enabled=!ui.busy,
            modifier=Modifier.size(48.dp).testTag("adminControl").semantics {contentDescription="Панель администратора";selected=session.active},
            shape=RoundedCornerShape(14.dp),color=if(session.active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
            contentColor=if(session.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            border=BorderStroke(1.dp,if(session.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)) {
            Box(contentAlignment=Alignment.Center) {MposPosIcon("admin",Modifier.size(22.dp))}
        } else
        MposButton("Панель администратора",
            {if(session.active) onPanel?.invoke() else opened=true},enabled=!ui.busy,style=ActionStyle.Secondary,
            modifier=Modifier.testTag("adminControl"))
    }
    LaunchedEffect(opened) {if(opened) {temporary=false;model.availability(context)}}
    if(opened && !session.active) MposDialog("Панель администратора",{opened=false;password=""},closable=!ui.busy,maxWidth=440.dp,contentPadding=24.dp,spacing=20.dp) {
        MposField(password,{password=com.mendelev.mpos.core.access.RemotePasswordInput.restore(password,it)},if(temporary) "Код из Telegram" else "Пароль администратора",Modifier.testTag("adminPassword"),
            enabled=!ui.busy,password=true,numeric=temporary,error=ui.error)
        MposButton("Войти",{val submitted=password.toCharArray();password="";if(temporary) model.temporary(context,submitted) else model.login(submitted)},
            enabled=password.isNotEmpty() && !ui.busy,busy=ui.busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("adminLogin"))
        if(ui.temporaryAvailable) MposButton(if(temporary) "Отправить новый код" else "Временный доступ",{temporary=true;password="";model.temporary(context)},style=ActionStyle.Secondary,enabled=!ui.busy,modifier=Modifier.fillMaxWidth())
        if(temporary && ui.codeSent) Text("Код отправлен владельцу. Действует 5 минут.",style=MaterialTheme.typography.bodySmall)
    }
}

@Composable fun AdminAccessDenied(onBack:()->Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Text("Раздел недоступен для этой сессии",style=MaterialTheme.typography.titleLarge)
        MposButton("Назад",onBack,style=ActionStyle.Secondary)
    }
}
@Composable fun AdminCapabilityContent(capability:com.mendelev.mpos.core.access.AdminCapability,onBack:()->Unit,content:@Composable ()->Unit) {
    val session by Administration.session.state.collectAsStateWithLifecycle()
    if(session.active && Administration.session.allows(capability)) content() else AdminAccessDenied(onBack)
}

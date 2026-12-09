package com.mendelev.mpos.feature.backup

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.core.ui.*

@Composable fun BackupScreen(model: BackupViewModel,onSettings: ()->Unit,onBack: ()->Unit) {
    val ui by model.state.collectAsStateWithLifecycle()
    val admin by Administration.session.state.collectAsStateWithLifecycle()
    LaunchedEffect(model,admin.generation) {model.open()}
    var selectedUri by androidx.compose.runtime.saveable.rememberSaveable {mutableStateOf<String?>(null)}
    val recoveryChooser=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if(it==null || !admin.active) model.preparationSelected(null) else selectedUri=it.toString()
    }
    val notice by model.messages.state.collectAsStateWithLifecycle()
    LaunchedEffect(admin.generation) {if(!admin.active) {if(selectedUri!=null) model.preparationSelected(null);selectedUri=null}}
    selectedUri?.takeIf {admin.active}?.let {file->
        var password by remember(file) {mutableStateOf("")}
        fun cancel() {password="";selectedUri=null;model.preparationSelected(null)}
        MposDialog("Пароль резервной копии",{cancel()},maxWidth=460.dp) {
            MposField(password,{password=com.mendelev.mpos.core.access.RemotePasswordInput.restore(password,it)},"Пароль",password=true)
            if(admin.access!=com.mendelev.mpos.core.access.AdminAccess.TEMPORARY)
                Text("Оставьте пустым, чтобы использовать пароль текущего входа администратора.",style=MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                BackupAction("Отмена",{cancel()},Modifier.weight(1f),style=ActionStyle.Secondary)
                BackupAction("Открыть",{val chars=password.toCharArray();password="";selectedUri=null;model.preparationSelected(file,chars)},Modifier.weight(1f),enabled=password.isNotEmpty() || admin.access!=com.mendelev.mpos.core.access.AdminAccess.TEMPORARY)
            }
        }
    }
    var exportUri by remember(admin.generation) {mutableStateOf<String?>(null)}
    exportUri?.takeIf {admin.active}?.let {file->
        var password by remember(file) {mutableStateOf("")}
        fun cancel() {password="";exportUri=null;model.exportSelected(null)}
        MposDialog("Пароль администратора",{cancel()},maxWidth=460.dp) {
            MposField(password,{password=com.mendelev.mpos.core.access.RemotePasswordInput.restore(password,it)},"Пароль",password=true)
            BackupAction("Сохранить",{
                val chars=password.toCharArray()
                password="";exportUri=null
                model.exportSelected(file,chars)
            },Modifier.fillMaxWidth(),enabled=password.isNotEmpty())
        }
    }
    val exporter=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        if(it!=null && admin.active && admin.access==com.mendelev.mpos.core.access.AdminAccess.TEMPORARY) exportUri=it.toString()
        else model.exportSelected(it?.toString())
    }
    ui.confirmation?.takeIf {admin.active && ui.epoch==admin.generation}?.let {p->
        var activeConfirmed by remember(p.id) {mutableStateOf(false)}
        val needsActive=p.protection.activity.openShifts>0 || p.protection.activity.partials==null || p.protection.activity.partials!!>0
        MposDialog("Заменить рабочие данные?",{model.dismissApply()}) {
            Text("Будет применён выбранный набор данных целиком. Текущие данные сохранены в защитной копии ${p.protection.id.take(8)}. Объединения историй и повторного приёма оплаченных частей не будет")
            Text("После применения закройте M-POS и откройте снова. До нового запуска рабочие операции будут остановлены")
            if(needsActive) Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(activeConfirmed,{activeConfirmed=it},Modifier.testTag("recoveryActiveConfirmation"))
                Text("Подтверждаю замену открытой смены и частичных оплат. Их текущее состояние сохранено в защитной копии")
            }
            BackupAction("Заменить данные",{model.confirmApply(activeConfirmed)},Modifier.testTag("recoveryConfirmApply"),style=ActionStyle.Danger,enabled=!needsActive || activeConfirmed)
            BackupAction("Отмена",{model.dismissApply()},style=ActionStyle.Secondary)
        }
    }
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        MposAppBar("Резервная копия") {BackupAction("Назад",onBack,style=ActionStyle.Secondary)}
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp),verticalArrangement=Arrangement.spacedBy(18.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                Text("Резервная копия",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                MposPosControl("Назад",onBack,height=48.dp,radius=14.dp)
            }
            if(!admin.active) BackupCard {
                Text("Для работы с резервными копиями войдите в администрирование")
                BackupAction("Открыть настройки",onSettings)
            }
            if(admin.active) {
                if(ui.picking && selectedUri==null && exportUri==null) Text("Выберите файл в системном окне")
                if(ui.busy) Text("Подготавливаем и проверяем копию…",Modifier.testTag("backupBusy"))
                ui.error?.let {MposNotice(it,true)}
                if(model.nativeEnabled) BackupCard(Modifier.testTag("nativeBackupActions")) {
                    Text("Сохранить копию",style=MaterialTheme.typography.titleMedium)
                    BackupAction("Сохранить копию",{if(model.beginExport()) try {
                        exporter.launch("M-POS-"+java.time.LocalDate.now()+".mposnative")
                    } catch(_:Exception) {model.exportSelected(null)}},Modifier.fillMaxWidth().testTag("nativeBackupExport"),enabled=!ui.picking && !ui.busy)
                }
                if(model.recoveryEnabled) BackupCard(Modifier.testTag("recoveryActions")) {
                    Text("Восстановить из резервной копии",style=MaterialTheme.typography.titleMedium)
                    BackupAction("Выбрать файл",{if(model.beginPreparation()) try {
                        recoveryChooser.launch(arrayOf("*/*"))
                    } catch(_:Exception) {model.preparationSelected(null)}},Modifier.fillMaxWidth().testTag("recoveryPrepare"),enabled=!ui.picking && !ui.busy && !ui.activated)
                    ui.prepared?.takeIf {ui.epoch==admin.generation}?.let {p->
                        Text("Товаров: ${p.source.products} · Смен: ${p.source.shifts} · Чеков: ${p.source.receipts}")
                        if(model.activationEnabled) BackupAction("Восстановить",{model.requestApply(p)},Modifier.fillMaxWidth().testTag("recoveryApply"),enabled=!ui.busy)
                        BackupAction("Отмена",{model.clear()},Modifier.fillMaxWidth(),style=ActionStyle.Secondary,enabled=!ui.busy)
                    }
                    if(ui.activated) Text("Закройте и снова откройте M-POS для завершения восстановления")
                }
            }

        }
    }
    MposTopNotice(notice)
    }
}
@Composable private fun BackupCard(modifier: Modifier=Modifier,content: @Composable ColumnScope.()->Unit) {
    Surface(modifier.fillMaxWidth(),shape=androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
        border=androidx.compose.foundation.BorderStroke(1.dp,MaterialTheme.colorScheme.outline),color=MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp),content=content)
    }
}
@Composable private fun BackupAction(label: String,onClick: ()->Unit,modifier: Modifier=Modifier,enabled: Boolean=true,style: ActionStyle=ActionStyle.Primary) {
    MposPosControl(label,onClick,modifier,enabled,when(style) {
        ActionStyle.Primary->PosControl.Cash;ActionStyle.Danger->PosControl.Delete
        ActionStyle.Secondary->PosControl.Secondary;ActionStyle.Outline->PosControl.Outline
    },height=48.dp,radius=14.dp)
}

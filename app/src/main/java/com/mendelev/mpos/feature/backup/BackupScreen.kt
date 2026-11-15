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
import java.math.BigDecimal
import java.math.BigInteger

@OptIn(ExperimentalLayoutApi::class)
@Composable fun BackupScreen(model: BackupViewModel,onSettings: ()->Unit,onBack: ()->Unit) {
    val ui by model.state.collectAsStateWithLifecycle()
    val admin by Administration.session.state.collectAsStateWithLifecycle()
    LaunchedEffect(model,admin.generation) {model.open()}
    val recoveryChooser=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {model.preparationSelected(it?.toString())}
    val nativeChooser=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {model.nativeSelected(it?.toString())}
    val exporter=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {model.exportSelected(it?.toString())}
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
            if(admin.active && (ui.picking || ui.busy || ui.error!=null)) BackupCard(Modifier.fillMaxWidth()) {
                if(ui.picking) Text("Завершите выбор файла в системном окне")
                if(ui.busy) Text("Подготавливаем или проверяем копию…",Modifier.testTag("backupBusy"))
                ui.error?.let {MposNotice(it,true)}
            }
            if(model.nativeEnabled && admin.active) BackupCard(Modifier.fillMaxWidth().testTag("nativeBackupActions")) {
                Text("Сохранить копию",style=MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    BackupAction("Создать копию",{if(model.beginExport()) try {exporter.launch("M-POS-"+java.time.LocalDate.now()+".mposnative")} catch(_:Exception) {model.exportSelected(null)}},Modifier.testTag("nativeBackupExport"),enabled=!ui.picking && !ui.busy)
                    BackupAction("Проверить файл",{if(model.beginNativeInspection()) try {nativeChooser.launch(arrayOf("*/*"))} catch(_:Exception) {model.nativeSelected(null)}},Modifier.testTag("nativeBackupInspect"),style=ActionStyle.Secondary,enabled=!ui.picking && !ui.busy)
                }
            }
            if(admin.active) BackupCard(Modifier.fillMaxWidth().testTag("recoveryActions")) {
                Text("Восстановить данные",style=MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    if(model.recoveryEnabled) BackupAction("Копия M-POS",{if(model.beginPreparation()) try {recoveryChooser.launch(arrayOf("*/*"))} catch(_:Exception) {model.preparationSelected(null)}},Modifier.testTag("recoveryPrepare"),enabled=!ui.picking && !ui.busy)
                    if(model.recoveryEnabled) BackupAction("Защитные копии",model::loadRecovery,Modifier.testTag("recoveryInventory"),style=ActionStyle.Secondary,enabled=!ui.picking && !ui.busy)
                }
                Text("Перед заменой приложение проверит файл и сохранит защитную копию.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if(ui.activated && admin.active) MposNotice("Для завершения проверки закройте M-POS и откройте снова",false)
            ui.prepared?.takeIf {admin.active && ui.epoch==admin.generation}?.let {p->
                BackupCard(Modifier.fillMaxWidth().testTag("recoveryPrepared")) {
                    Text("Готово к восстановлению",style=MaterialTheme.typography.titleMedium)
                    Text("В выбранной копии: товаров ${p.source.products}, смен ${p.source.shifts}, чеков ${p.source.receipts}")
                    RecoveryActivity("Выбранная копия",p.sourceActivity)
                    RecoveryActivity("Защитная копия текущих данных",p.protection.activity)
                    Text("Защитная копия: ${p.protection.id.take(8)} · "+java.time.Instant.ofEpochMilli(p.protection.createdAt).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().toString().replace('T',' '))
                    if(model.activationEnabled) BackupAction("Применить восстановление",{model.requestApply(p)},Modifier.testTag("recoveryApply"),enabled=!ui.busy)
                    BackupAction("Очистить предпросмотр",{model.clear()},style=ActionStyle.Secondary)
                }
            }
            ui.recovery?.takeIf {admin.active && ui.epoch==admin.generation}?.let {r->
                BackupCard(Modifier.fillMaxWidth().testTag("recoveryInventoryResult")) {
                    Text("Защитные копии",style=MaterialTheme.typography.titleMedium)
                    Text("Проверено: ${r.protections.size} · Подготовлено восстановлений: ${r.prepared.size}")
                    if(r.damaged>0) MposNotice("Записей, не прошедших проверку: ${r.damaged}. Их файлы сохранены и не будут применены автоматически",true)
                    if(r.protections.isEmpty()) Text("Проверенных защитных копий пока нет")
                    r.protections.forEach {p->
                        Text("Копия ${p.id.take(8)} · "+java.time.Instant.ofEpochMilli(p.createdAt).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().toString().replace('T',' '))
                        Text("Товаров: ${p.report.products} · Смен: ${p.report.shifts} · Чеков: ${p.report.receipts}")
                        RecoveryActivity("Сохранённое состояние",p.activity)
                        if(model.activationEnabled) BackupAction("Подготовить копию ${p.id.take(8)}",{model.prepareProtection(p.id)},style=ActionStyle.Secondary,enabled=!ui.busy)
                    }
                    if(model.activationEnabled) r.prepared.forEach {p->BackupAction("Применить подготовку ${p.id.take(8)}",{model.requestApply(p)},style=ActionStyle.Secondary,enabled=!ui.busy)}
                }
            }
            ui.native?.takeIf {admin.active && ui.epoch==admin.generation}?.let {n->
                BackupCard(Modifier.fillMaxWidth().testTag("nativeBackupResult")) {
                    Text(if(n.exported) "Копия сохранена" else "Файл проверен",style=MaterialTheme.typography.titleMedium)
                    Text("Товаров: ${n.report.products} · Смен: ${n.report.shifts} · Чеков: ${n.report.receipts} · Фото: ${n.report.photos}")
                    Text("Размер: ${n.report.bytes} байт")
                    BackupAction("Очистить результат",{model.clear()},style=ActionStyle.Secondary)
                }
            }

        }
    }
}
private fun money(minor: BigInteger)=BigDecimal(minor,2).toPlainString().replace('.',',')+" BYN"

@Composable private fun RecoveryActivity(label: String,a: com.mendelev.mpos.data.backup.NativeSnapshotActivity) {
    Text("$label: открытых смен ${a.openShifts}; "+(a.partials?.let {"частичных оплат $it"} ?: "частичные оплаты требуют отдельной проверки"))
    a.paidMinor?.let {Text("$label — отмечено оплаченным: "+money(it.toBigInteger()))}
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

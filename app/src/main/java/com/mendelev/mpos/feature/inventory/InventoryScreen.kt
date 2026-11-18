package com.mendelev.mpos.feature.inventory

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.warehouse.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private fun date(raw: String)=LocalDate.parse(raw).format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))
private fun money(minor: Long?)=minor?.let(com.mendelev.mpos.domain.shift.ShiftRules::money) ?: "Оценка вне диапазона"
@Composable private fun Caption(text: String)=Text(text,fontSize=13.sp,lineHeight=19.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
@Composable internal fun InventoryCard(modifier: Modifier=Modifier,content: @Composable ColumnScope.()->Unit) {
    Surface(modifier.fillMaxWidth(),shape=RoundedCornerShape(20.dp),border=BorderStroke(1.dp,MaterialTheme.colorScheme.outline),color=MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp),content=content)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun InventoryScreen(model: InventoryViewModel,onBack: ()->Unit,onWork: ()->Unit={},work: Boolean=false,onPause: ()->Unit=onBack,history: Boolean=false,onHistory: ()->Unit={}) {
    val administration by com.mendelev.mpos.core.access.Administration.session.state.collectAsStateWithLifecycle()
    val page=InventoryEntryRules.allowed(when {work->InventoryPage.COUNT;history->InventoryPage.HISTORY;else->InventoryPage.CONFIGURATION},administration.active)
    val showWork=page==InventoryPage.COUNT
    val showHistory=page==InventoryPage.HISTORY
    val ui by model.state.collectAsStateWithLifecycle()
    val locked=ui.pending || ui.unresolved!=null
    var correction by rememberSaveable(administration.generation) {mutableStateOf<String?>(null)}
    var correctedRaw by rememberSaveable(administration.generation) {mutableStateOf("")}
    var correctedExpected by rememberSaveable(administration.generation) {mutableStateOf("")}
    var correcting by rememberSaveable(administration.generation) {mutableStateOf(false)}
    var summary by rememberSaveable(administration.generation) {mutableStateOf(false)}
    var cancel by rememberSaveable(administration.generation) {mutableStateOf(false)}
    var discard by rememberSaveable(administration.generation) {mutableStateOf(false)}
    var starting by rememberSaveable(administration.generation) {mutableStateOf(false)}
    var recordId by rememberSaveable(administration.generation) {mutableStateOf<String?>(null)}
    val close: ()->Unit={if(!locked || ui.autosaving) {if(showWork) model.flushInline(onPause) else if(ui.configurationSaving) model.flushConfiguration(onBack) else if(ui.dirty) discard=true else onBack()}}
    BackHandler(onBack=close)
    LaunchedEffect(model,showWork,showHistory,administration.generation) {model.refresh()}
    LaunchedEffect(starting,ui.pending,ui.snapshot?.document?.draft?.id) {
        if(starting && !ui.pending && ui.snapshot?.document?.draft!=null) {starting=false;onWork()}
        else if(starting && !ui.pending && ui.message!=null) starting=false
    }
    LaunchedEffect(ui.closedId,ui.pending) {
        if(ui.closedId!=null && !ui.pending) {val wasCancelled=cancel;model.consumeClosed();summary=false;cancel=false;if(showWork) {if(wasCancelled) onBack() else onPause()}}
    }
    val s=ui.snapshot;val form=ui.form ?: s?.document?.config;val draft=s?.document?.draft
    Column(Modifier.fillMaxSize().safeDrawingPadding().testTag("inventoryScreen")) {
        MposAppBar("Инвентаризация",navigationEnabled=!(locked && !ui.autosaving)) {}
        Column(Modifier.padding(22.dp).weight(1f),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if(!showWork) InventoryControl("Назад",close,Modifier.testTag("inventoryBack"),!locked || ui.autosaving,height=44.dp,radius=14.dp)
                Column(Modifier.weight(1f).widthIn(min=240.dp)) {
                    Text(if(showWork && draft?.type=="adhoc") "Внеплановая инвентаризация" else "Инвентаризация",fontSize=22.sp,fontWeight=FontWeight.ExtraBold)
                    if(showWork && draft!=null) Text("Зафиксировано: ${draft.counts.count {it.fixed!=null}} из ${draft.products.size}",Modifier.testTag("inventoryActive"),fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if(!showWork && !showHistory) InventoryControl("История",onHistory,enabled=!locked && !ui.configurationSaving,kind=PosControl.Outline,height=44.dp,radius=14.dp,icon="history")
                if(showWork && draft!=null) Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    InventoryControl("Продолжить позже",{model.flushInline(onPause)},Modifier.testTag("inventoryPause"),!locked,PosControl.Warning,44.dp,radius=16.dp,fontSize=13f)
                    InventoryControl("Завершить инвентаризацию",{if(InventoryClosingRules.summary(draft).remaining==0) summary=true else model.explainIncomplete()},Modifier.testTag("inventoryComplete"),!locked && ui.canEdit,PosControl.Cash,44.dp,radius=16.dp,fontSize=13f)
                    if(ui.canEdit) InventoryControl("",{cancel=true},Modifier.size(44.dp).testTag("inventoryCancel"),!locked,PosControl.Close,44.dp,radius=16.dp,icon="close")
                }
            }
            if(ui.message!=null && ui.message!="Изменение инвентаризации сохранено") Text(ui.message!!,color=MaterialTheme.colorScheme.error,fontSize=13.sp)
            if(ui.unresolved!=null && !ui.pending) MposButton("Проверить результат",model::retry,Modifier.testTag("inventoryRetry"),!ui.pending)
            if(ui.blocked && !ui.pending && ui.unresolved==null && s!=null) MposButton("Повторить чтение",model::refresh,style=ActionStyle.Secondary)
            if(s==null || form==null) {if(ui.pending) CircularProgressIndicator() else MposButton("Повторить",model::refresh)}
            else if(showWork) {
                if(draft==null) Caption("Нет активной инвентаризации.") else {
                    InventoryWork(ui,model,{id,actual->correction=id;correctedRaw=actual;correctedExpected=actual},Modifier.weight(1f))

                }
            } else if(!showHistory) InventorySettingsPanel(ui,model,{
                if(draft!=null) model.flushConfiguration(onWork) else {starting=true;model.startConfigured("adhoc")}
            },Modifier.weight(1f))
            else LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(18.dp)) {
                item {
                    InventoryCard {
                        Text("История",fontSize=17.sp,fontWeight=FontWeight.ExtraBold)
                        if(s.document.history.isEmpty()) Caption("Инвентаризаций пока не было")
                        s.document.history.asReversed().take(50).forEach {r->
                            val totals=InventoryClosingRules.summary(r.draft)
                            Column(Modifier.fillMaxWidth().clickable {recordId=r.id}.padding(vertical=10.dp).testTag("inventoryRecord:${r.id}"),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                Text(date(r.date)+(if(r.draft.type=="adhoc") " · Внеплановая" else "")+(if(r.cancelled) " · Отменена" else ""),fontWeight=FontWeight.Bold,fontSize=14.sp)
                                Caption(if(r.cancelled) "Фиксации сохранены: ${totals.fixed}; не зафиксировано: ${totals.remaining}" else "${totals.fixed} товаров · расхождений: ${totals.shortages+totals.surpluses} · недостач: ${totals.shortages}")
                            }
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(ui.pending,correcting) {
        if(correcting && !ui.pending) {
            if(ui.snapshot?.document?.draft?.counts?.find {it.product.id==correction}?.effectiveActual==runCatching {InventoryRules.actual(correctedRaw)}.getOrNull()) correction=null
            correcting=false
        }
    }
    if(correction!=null) MposDialog("Исправить остаток",{if(!locked) correction=null},!locked) {
        val c=draft?.counts?.find {it.product.id==correction}
        Text(c?.product?.name ?: "",fontWeight=FontWeight.Bold)
        Caption("Зафиксировано: $correctedExpected ${c?.product?.unit?.let(::unitLabel) ?: ""}")
        MposField(correctedRaw,{correctedRaw=it},"Верное количество при пересчёте",Modifier.testTag("inventoryCorrectionActual"),!locked,numeric=true)
        Caption("Исправьте количество, которое было при фиксации. Продажи и приёмки после неё сохранятся. Для нового пересчёта текущего склада начните отдельную инвентаризацию.")
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            MposButton("Отмена",{correction=null},Modifier.weight(1f),!locked,ActionStyle.Secondary)
            MposButton("Сохранить исправление",{correcting=true;model.correct(correction!!,correctedExpected,correctedRaw)},Modifier.weight(1f).testTag("inventoryCorrectionSave"),!locked && ui.canEdit)
        }
    }
    if(summary && draft!=null) MposDialog("Сводка инвентаризации",{summary=false},!locked,wide=true) {
        InventorySummaryContent(draft)
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            MposButton("Вернуться",{summary=false},Modifier.weight(1f),!locked,ActionStyle.Secondary)
            MposButton("Завершить инвентаризацию",{model.finish(false)},Modifier.weight(1f).testTag("inventoryFinishConfirm"),!locked && ui.canEdit)
        }
    }
    if(cancel && draft!=null) MposDialog("Отменить инвентаризацию?",{cancel=false},!locked) {
        Caption("Незафиксированный пересчёт будет прекращён. Уже зафиксированные остатки (${draft.counts.count {it.fixed!=null}}) останутся на складе и в истории. Последующие продажи и приёмки не откатываются.")
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            MposButton("Нет, продолжить",{cancel=false},Modifier.weight(1f),!locked,ActionStyle.Secondary)
            MposButton("Да, отменить",{model.finish(true)},Modifier.weight(1f).testTag("inventoryFinishConfirm"),!locked && ui.canEdit,ActionStyle.Danger)
        }
    }
    if(discard && !showWork) MposDialog("Закрыть без сохранения?",{discard=false},!locked) {
        Caption("Изменения настроек ещё не сохранены.")
        MposButton("Продолжить редактирование",{discard=false},style=ActionStyle.Secondary)
        MposButton("Закрыть без сохранения",{model.discard();discard=false;onBack()},Modifier.testTag("inventoryDiscard"),style=ActionStyle.Danger)
    }
    if(!showWork && administration.active) s?.document?.history?.find {it.id==recordId}?.let {r->MposDialog(if(r.cancelled) "Инвентаризация отменена" else "Сводка инвентаризации",{recordId=null},wide=true) {Text((if(r.cancelled) "Отменена" else "Завершена")+" · "+date(r.date),Modifier.testTag("inventoryRecordStatus"));InventorySummaryContent(r.draft)}}
}

@Composable private fun InventoryWork(ui: InventoryUi,model: InventoryViewModel,onCorrect: (String,String)->Unit,modifier: Modifier) {
    val s=ui.snapshot!!;val draft=s.document.draft!!
    val enabled=ui.canEdit && (!ui.blocked || ui.pending) && (ui.unresolved==null || ui.pending)
    LazyColumn(modifier.fillMaxWidth().testTag("inventoryWorkList"),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            draft.products.groupBy {it.category}.forEach {(category,products)->
                item(key="category:$category") {
                  Surface(Modifier.fillMaxWidth().testTag("inventoryCategory:$category"),shape=RoundedCornerShape(20.dp),border=BorderStroke(1.dp,MaterialTheme.colorScheme.outline)) {
                   Column(Modifier.padding(horizontal=16.dp,vertical=8.dp)) {
                    Row(Modifier.padding(top=12.dp,bottom=6.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {Text(category,fontSize=14.sp,fontWeight=FontWeight.ExtraBold);Caption("${products.size}")}
                products.forEach {p->
                    val count=draft.counts.find {it.product.id==p.id};val fixed=count?.fixed;val live=s.products.find {it.id==p.id}
                    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical=10.dp)) {
                        val name: @Composable ()->Unit={
                            Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                Text(p.name,fontSize=14.sp,fontWeight=FontWeight.Bold)
                                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                                    Text("${if(fixed==null) "Учётный" else "Расчётный"} остаток: ${fixed?.product?.stock ?: live?.stock ?: "—"} ${unitLabel(p.unit)}",fontSize=13.sp,lineHeight=19.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,softWrap=false)
                                    if(fixed!=null) Text("Разница: ${if(count!!.effectiveDelta.toBigDecimal().signum()>0) "+" else ""}${count.effectiveDelta} ${unitLabel(p.unit)}",fontSize=12.sp,maxLines=1,softWrap=false,color=if(count.effectiveDelta.toBigDecimal().signum()<0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                        val controls: @Composable ()->Unit={
                            if(fixed!=null) Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {Caption("Зафиксированный остаток");Text("${count!!.effectiveActual} ${unitLabel(p.unit)}",Modifier.testTag("inventoryFixed:${p.id}"),fontSize=16.sp,fontWeight=FontWeight.ExtraBold);InventoryControl("Изменить",{onCorrect(p.id,count!!.effectiveActual)},Modifier.width(140.dp).testTag("inventoryCorrect:${p.id}"),enabled && !ui.pending,PosControl.Secondary,44.dp,radius=22.dp,fontSize=13f)}
                            else Column(Modifier.widthIn(max=360.dp)) {
                                val input=ui.inlineInputs[p.id];val raw=input?.raw ?: count?.raw ?: ""
                                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                    Caption("Факт, ${unitLabel(p.unit)}")
                                    OutlinedTextField(raw,{model.inlineRaw(p.id,it)},Modifier.weight(1f).testTag("inventoryActual:${p.id}"),enabled=enabled,singleLine=true,shape=RoundedCornerShape(50),keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Decimal))
                                    InventoryControl("Фиксировать",{model.fixInline(p.id)},Modifier.width(140.dp).testTag("inventoryFix:${p.id}"),enabled && !ui.pending && raw.isNotBlank(),PosControl.Cash,44.dp,radius=22.dp,fontSize=13f)
                                }
                                val baseline=input?.product ?: count?.product;val token=input?.generation ?: count?.generation
                                if(baseline!=null && (live==null || !InventoryRules.sameStock(baseline,live) || token!=s.generation)) Caption("Остаток изменился — пересчитайте и введите факт заново.")
                            }
                        }
                        if(maxWidth<650.dp) Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {name();controls()} else Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)) {Box(Modifier.weight(1f)) {name()};controls()}
                    }
                }
                   }
                  }
                }
            }
    }
}

@Composable private fun InventorySummaryContent(draft: InventoryDraft) {
    val summary=InventoryClosingRules.summary(draft)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        listOf("Недостачи" to summary.shortages.toString(),"Излишки" to summary.surpluses.toString(),"Примерный убыток" to money(summary.lossMinor)).forEach {(label,value)->
            Surface(Modifier.weight(1f),shape=RoundedCornerShape(14.dp),color=MaterialTheme.colorScheme.background) {Column(Modifier.padding(12.dp)) {Caption(label);Text(value,if(label=="Примерный убыток") Modifier.testTag("inventoryLoss") else Modifier,fontSize=20.sp,fontWeight=FontWeight.ExtraBold)}}
        }
    }
    val changed=draft.counts.filter {it.fixed!=null && it.effectiveDelta.toBigDecimal().signum()!=0}
    LazyColumn(Modifier.heightIn(max=360.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        if(changed.isEmpty()) item {Caption("Расхождений нет")}
        items(changed,key={it.product.id}) {c->val f=c.fixed!!
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {Text(f.product.name,fontWeight=FontWeight.Bold);Caption("Было: ${f.product.stock} ${unitLabel(f.product.unit)} · Стало: ${c.effectiveActual} ${unitLabel(f.product.unit)}")}
                Column(horizontalAlignment=Alignment.End) {
                    Text("${if(c.effectiveDelta.toBigDecimal().signum()>0) "+" else ""}${c.effectiveDelta} ${unitLabel(f.product.unit)}",color=if(c.effectiveDelta.toBigDecimal().signum()<0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,fontWeight=FontWeight.Bold)
                    if(c.effectiveDelta.toBigDecimal().signum()<0) Caption("≈ −${money(InventoryClosingRules.lineLoss(c))}")
                }
            }
        }
    }
}

/** Background writes block repeated commands without flashing the labels. */
@Composable private fun InventoryControl(label: String,onClick: ()->Unit,modifier: Modifier=Modifier,enabled: Boolean=true,
    kind: PosControl=PosControl.Surface,height: androidx.compose.ui.unit.Dp=46.dp,radius: androidx.compose.ui.unit.Dp=12.dp,
    fontSize: Float=14f,icon: String?=null) {
    MposPosControl(label,onClick,modifier,enabled,kind,height,radius,fontSize,icon,retainingAppearance=true,singleLine=true)
}

package com.mendelev.mpos.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.data.local.PrinterConfiguration
import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun PrinterConfigurationDialog(initial: PrinterConfiguration,busy: Boolean,error: String?,onClose: ()->Unit,onSave: (PrinterConfiguration)->Unit,onDelete: (PrinterConfiguration)->Unit,onTest: (PrinterConfiguration)->Unit) {
    var form by remember(initial.id,initial.revision) {mutableStateOf(initial)}
    var deleting by remember(initial.id) {mutableStateOf(false)}
    var preview by remember(initial.id) {mutableStateOf(false)}
    var advanced by remember(initial.id) {mutableStateOf(false)}
    val context=androidx.compose.ui.platform.LocalContext.current
    val runtime=remember {com.mendelev.mpos.print.PrintRuntime.get(context)}
    val status by runtime.status.collectAsStateWithLifecycle()
    val printPending by runtime.pendingJobs.collectAsStateWithLifecycle()
    var categories by remember {mutableStateOf<List<String>>(emptyList())}
    LaunchedEffect(Unit) {
        runtime.clearStatus()
        try {categories=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {com.mendelev.mpos.data.local.CatalogDatabase.get(context).catalog().categorySnapshot().map {it.name}}}
        catch(e:CancellationException) {throw e} catch(_:Exception) { }
    }
    val sample=remember(initial.id) {com.mendelev.mpos.print.PrintDocument("test:${initial.id}",com.mendelev.mpos.print.PrintKind.TEST,System.currentTimeMillis())}
    if(preview) PrinterPreview(sample,form) {preview=false}
    if(deleting) {
        MposDialog("Удалить принтер?",{deleting=false},closable=!busy,maxWidth=480.dp) {
            Text("«${initial.name}» будет удалён из списка подключённых принтеров.",fontSize=15.sp)
            error?.let {Text(it,color=MaterialTheme.colorScheme.error,fontSize=13.sp)}
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                PrinterAction("Отмена",{deleting=false},Modifier.weight(1f),!busy)
                PrinterAction("Удалить",{onDelete(initial)},Modifier.weight(1f).testTag("printerSave"),!busy,PosControl.Delete)
            }
        }
        return
    }
    val edit: ((PrinterConfiguration)->PrinterConfiguration)->Unit={change->form=change(form)}
    MposDialog(if(initial.revision==0L) "Подключить принтер" else "Настройки принтера",onClose,closable=!busy,maxWidth=980.dp,contentPadding=24.dp,spacing=18.dp) {
        Column(Modifier.weight(1f,fill=false).fillMaxWidth().verticalScroll(rememberScrollState()).testTag("printerConfiguration"),verticalArrangement=Arrangement.spacedBy(18.dp)) {
            error?.let {Text(it,color=MaterialTheme.colorScheme.error,fontSize=13.sp)}
            PrinterSection("Подключение") {
                PrinterToggle("Принтер включён",form.enabled,!busy) {form=form.copy(enabled=it)}
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if(maxWidth>=600.dp) Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        MposField(form.name,{form=form.copy(name=it)},"Название",Modifier.weight(1f).testTag("printerName"),!busy)
                        MposField(form.ip,{form=form.copy(ip=it)},"IP-адрес · порт 9100",Modifier.weight(1f).testTag("printerIp"),!busy)
                    } else Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        MposField(form.name,{form=form.copy(name=it)},"Название",Modifier.testTag("printerName"),!busy)
                        MposField(form.ip,{form=form.copy(ip=it)},"IP-адрес · порт 9100",Modifier.testTag("printerIp"),!busy)
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("Бумага",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            listOf("58","80").forEach {width->PrinterAction("$width мм",{form=form.copy(paperWidth=width)},Modifier.weight(1f),!busy,if(form.paperWidth==width) PosControl.Cash else PosControl.Outline)}
                        }
                    }
                    MposField(form.copies,{form=form.copy(copies=it)},"Копий",Modifier.width(130.dp),!busy,numeric=true)
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if(maxWidth>=680.dp) Row(horizontalArrangement=Arrangement.spacedBy(18.dp),verticalAlignment=Alignment.Top) {
                    PrinterReceiptOptions(form,busy,edit,Modifier.weight(1f))
                    PrinterOrderOptions(form,busy,categories,edit,Modifier.weight(1f))
                } else Column(verticalArrangement=Arrangement.spacedBy(18.dp)) {
                    PrinterReceiptOptions(form,busy,edit)
                    PrinterOrderOptions(form,busy,categories,edit)
                }
            }
            PrinterSection {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text("Параметры печати",Modifier.weight(1f),fontSize=16.sp,fontWeight=FontWeight.Bold)
                    PrinterAction(if(advanced) "Свернуть" else "Настроить",{advanced=!advanced},enabled=!busy)
                }
                if(advanced) {
                    MposSelect("Режим печати",form.printMode,listOf("graphic" to "Графический","text" to "Текстовый"),{form=form.copy(printMode=it)},!busy)
                    MposSelect("Ширина печати",form.printWidth,listOf("auto" to "Автоматически","384" to "384 точки","576" to "576 точек"),{form=form.copy(printWidth=it)},!busy)
                    MposField(form.dpi,{form=form.copy(dpi=it)},"Разрешение DPI",enabled=!busy,numeric=true)
                    MposField(form.initCommand,{form=form.copy(initCommand=it)},"Инициализация · HEX",enabled=!busy)
                    MposField(form.cutCommand,{form=form.copy(cutCommand=it)},"Отрезка · HEX",enabled=!busy)
                    MposField(form.drawerCommand,{form=form.copy(drawerCommand=it)},"Денежный ящик · HEX",enabled=!busy)
                }
            }
            PrinterSection("Проверка принтера") {
                FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    PrinterAction("Вид чека",{preview=true},Modifier.weight(1f),!busy)
                    PrinterAction("Проверить связь",{runtime.check(form)},Modifier.weight(1f),!busy)
                    PrinterAction("Пробная печать",{onTest(form)},Modifier.weight(1f),!busy && printPending==0)
                }
                status?.let {Text(it,fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)}
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            if(initial.revision>0) PrinterAction("Удалить",{deleting=true},Modifier.weight(1f),!busy,PosControl.Delete)
            PrinterAction("Отмена",onClose,Modifier.weight(1f),!busy)
            PrinterAction("Сохранить",{onSave(form)},Modifier.weight(1f).testTag("printerSave"),!busy,PosControl.Cash)
        }
    }
}

@Composable private fun PrinterReceiptOptions(form:PrinterConfiguration,busy:Boolean,edit:((PrinterConfiguration)->PrinterConfiguration)->Unit,modifier:Modifier=Modifier) {
    PrinterSection("Платёжные чеки",modifier) {
        PrinterToggle("Печатать чеки",form.printReceipts,!busy) {v->edit {it.copy(printReceipts=v)}}
        PrinterToggle("Автопечать после оплаты",form.autoReceipt,!busy) {v->edit {it.copy(autoReceipt=v)}}
        PrinterToggle("Комментарии в чеке",form.paymentComments,!busy) {v->edit {it.copy(paymentComments=v)}}
        MposField(form.receiptTitle,{v->edit {it.copy(receiptTitle=v)}},"Название в чеке",enabled=!busy)
        MposField(form.registerLabel,{v->edit {it.copy(registerLabel=v)}},"Название кассы",enabled=!busy)
        MposField(form.phrases,{v->edit {it.copy(phrases=v)}},"Фразы · каждая с новой строки",enabled=!busy,singleLine=false)
        PrinterToggle("Открывать ящик после оплаты",form.drawer,!busy && form.printReceipts) {v->edit {it.copy(drawer=v)}}
    }
}

@Composable private fun PrinterOrderOptions(form:PrinterConfiguration,busy:Boolean,categories:List<String>,edit:((PrinterConfiguration)->PrinterConfiguration)->Unit,modifier:Modifier=Modifier) {
    PrinterSection("Заказы на кухню",modifier) {
        PrinterToggle("Печатать заказы",form.printOrders,!busy) {v->edit {it.copy(printOrders=v)}}
        PrinterToggle("Автопечать заказа",form.autoKitchen,!busy) {v->edit {it.copy(autoKitchen=v)}}
        if(form.printOrders) {
            val selected=form.categories.lines().filter {it.isNotBlank()}.toSet()
            Text(if(selected.isEmpty()) "Все категории" else "Категории: ${selected.size}",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.fillMaxWidth().heightIn(max=220.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                (categories+selected).distinct().sorted().forEach {name->
                    val toggle:()->Unit={edit {current->
                        val values=current.categories.lines().filter {it.isNotBlank()}.toSet()
                        current.copy(categories=(if(name in values) values-name else values+name).joinToString("\n"))
                    }}
                    Surface(onClick=toggle,enabled=!busy,shape=RoundedCornerShape(13.dp),color=MaterialTheme.colorScheme.background,
                        border=BorderStroke(1.dp,MaterialTheme.colorScheme.outline),modifier=Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(name in selected,{toggle()},enabled=!busy)
                            Text(name,Modifier.weight(1f),fontSize=14.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun PrinterSection(title:String?=null,modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit) {
    Surface(modifier.fillMaxWidth(),shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surface,border=BorderStroke(1.dp,MaterialTheme.colorScheme.outline)) {
        Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            title?.let {Text(it,fontSize=16.sp,fontWeight=FontWeight.Bold)}
            content()
        }
    }
}
@Composable private fun PrinterAction(label:String,onClick:()->Unit,modifier:Modifier=Modifier,enabled:Boolean=true,kind:PosControl=PosControl.Outline) {
    MposPosControl(label,onClick,modifier,enabled,kind,height=44.dp,radius=14.dp,fontSize=14f,retainingAppearance=true,singleLine=true)
}
@Composable private fun PrinterToggle(label: String,value: Boolean,enabled: Boolean,onChange: (Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=44.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Text(label,Modifier.weight(1f),fontSize=14.sp);Switch(value,onChange,enabled=enabled)
    }
}

@Composable private fun PrinterPreview(document: com.mendelev.mpos.print.PrintDocument,p: PrinterConfiguration,onClose: ()->Unit) {
    var bitmap by remember {mutableStateOf<android.graphics.Bitmap?>(null)}
    var error by remember {mutableStateOf<String?>(null)}
    LaunchedEffect(p) {try {bitmap=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {com.mendelev.mpos.print.ReceiptRenderer.render(com.mendelev.mpos.print.PrintDocuments.page(document,p))}} catch(e:Exception) {error=e.message}}
    MposDialog("Пробный чек",onClose,maxWidth=480.dp) {
        error?.let {Text(it)}
        bitmap?.let {image->Box(Modifier.heightIn(max=500.dp).verticalScroll(rememberScrollState())) {androidx.compose.foundation.Image(image.asImageBitmap(),"Вид пробного чека",Modifier.fillMaxWidth().aspectRatio(image.width.toFloat()/image.height))}}
    }
}

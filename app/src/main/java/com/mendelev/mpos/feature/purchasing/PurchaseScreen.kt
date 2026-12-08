package com.mendelev.mpos.feature.purchasing

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.warehouse.*
import com.mendelev.mpos.feature.receiving.ReceivingScanPicker
import com.mendelev.mpos.feature.receiving.ReceivingScanner
import com.mendelev.mpos.data.local.CatalogRepository

@OptIn(ExperimentalLayoutApi::class)
@Composable fun PurchaseScreen(model: PurchaseViewModel,onReceive: (String)->Unit,section: MposFolderTab=MposFolderTab.Supplies,
    onSection: (MposFolderTab)->Unit={},catalog: CatalogRepository?=null,
    initialScan: String?=null,consumeScan: ()->Unit={},onScanReceipt: (String,String)->Unit={_,_->},
    onCreateScannedProduct: (String)->Unit={},onBack: ()->Unit) {
    MposSupplyTheme {
    val administration by com.mendelev.mpos.core.access.Administration.session.state.collectAsStateWithLifecycle()
    val ui by model.state.collectAsStateWithLifecycle();val form=ui.form;val snapshot=ui.snapshot
    val locked=ui.pending || ui.unresolved!=null || ui.orderUnresolved!=null
    var showProgress by remember {mutableStateOf(false)}
    LaunchedEffect(ui.pending) {
        showProgress=false
        if(ui.pending) {kotlinx.coroutines.delay(600);showProgress=true}
    }
    val editable=!locked && !ui.blocked && ui.canEdit
    var expanded by rememberSaveable {mutableStateOf(false)}
    var history by rememberSaveable {mutableStateOf(false)}
    var selectedOrder by rememberSaveable {mutableStateOf<String?>(null)}
    LaunchedEffect(section) {expanded=section==MposFolderTab.New;history=section==MposFolderTab.History}
    val context=LocalContext.current
    val ttnContext=context.applicationContext
    val ttn:ReceivingTtnShareViewModel=androidx.lifecycle.viewmodel.compose.viewModel(factory=object:androidx.lifecycle.ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST") override fun <T:androidx.lifecycle.ViewModel> create(modelClass:Class<T>):T = ReceivingTtnShareViewModel {id,dataset,request->
            com.mendelev.mpos.telegram.TelegramRuntime.get(ttnContext).resendReceivingTtn(id,dataset,request)
        } as T
    })
    val ttnUi by ttn.state.collectAsStateWithLifecycle()
    val ttnNotice by ttn.notices.collectAsStateWithLifecycle()
    val scannerScope=rememberCoroutineScope()
    val scannerFeedback=remember(scannerScope) {TransientMessages(scannerScope)}
    val receivingNotice by scannerFeedback.state.collectAsStateWithLifecycle()
    val clipboard=LocalClipboardManager.current
    var dialog by rememberSaveable {mutableStateOf<String?>(null)}
    val canScan=section==MposFolderTab.Supplies && snapshot!=null && !locked && !ui.blocked &&
        dialog==null && ui.editing==null && ttnUi.target==null && ttnUi.error==null
    if(catalog!=null && section==MposFolderTab.Supplies && snapshot!=null) {
        val receivingProducts=remember(snapshot.products) {snapshot.products.map {it.id to it.name}}
        ReceivingScanner(catalog,null,canScan,initialScan,consumeScan,onCreateScannedProduct,
            ReceivingScanPicker(snapshot.orders,snapshot.receivingRecords,receivingProducts,onScanReceipt),
            notice={message,error->scannerFeedback.show(message,isError=error)})
    }
    LaunchedEffect(model) {model.refresh();model.refreshOrders()}
    LaunchedEffect(ui.lastPlacedId) {ui.lastPlacedId?.let {selectedOrder=it;expanded=false;history=false;onSection(MposFolderTab.Supplies);model.dismissPlaced()}}
    fun back() {if(!locked) onBack()}
    BackHandler {back()}
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().semantics {testTagsAsResourceId=true}) {
        MposAppBar("Заказы поставщикам",navigationEnabled=!locked && dialog==null && ui.editing==null && ttnUi.target==null && ttnUi.error==null) {}
        PurchasePanels(snapshot?.orders.orEmpty(),history,expanded,locked,!ui.blocked && ui.canEdit,ui.canEdit,
            {history=true;expanded=false;onSection(MposFolderTab.History)},{expanded=true;history=false;onSection(MposFolderTab.New)},{dialog="order:${it.id}"},{model.openEdit(it)},
            onSupplies={history=false;expanded=false;onSection(MposFolderTab.Supplies)},onReceive=onReceive,
            onCopy={clipboard.setText(AnnotatedString(purchaseOrderViewText(it)))},onCancel={dialog="cancel:${it.id}"},canCancel=administration.active,
            drafts=snapshot?.receivingRecords.orEmpty(),receipts=snapshot?.receipts.orEmpty(),
            onSendTtn={r->ttn.prepare(TtnShareTarget(r.id,com.mendelev.mpos.data.recovery.AppDataset.paths(context.applicationContext).id,r.draft.invoiceNumber,r.draft.invoiceDate,r.draft.supplierName))},ttnSending=ttnUi.sending,initialOrder=selectedOrder,
            notice={
                if(ui.blocked) PurchaseAction("Перечитать",model::refresh,Modifier.testTag("purchaseReload"),!locked,ActionStyle.Secondary)
                ui.message?.let {Text(it,fontSize=13.sp,color=if(ui.blocked || ui.unresolved!=null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)}
                ui.autoError?.let {Text(it,fontSize=13.sp,color=MaterialTheme.colorScheme.error);PurchaseAction("Повторить сохранение",model::retryAutosave,enabled=!locked,style=ActionStyle.Secondary,modifier=Modifier.testTag("purchaseAutosaveRetry"))}
                if(ui.pending && showProgress) LinearProgressIndicator(Modifier.fillMaxWidth())
                if(ui.orderUnresolved!=null && ui.editing==null) PurchaseAction("Проверить результат",model::retryOrder,enabled=!ui.pending,modifier=Modifier.testTag("purchaseOrderRetry"))
                if(ui.unresolved!=null) PurchaseAction("Проверить результат",model::retry,enabled=!ui.pending,modifier=Modifier.testTag("purchaseRetry"))
            }) {
            if(snapshot!=null) {
                PurchaseSupplierSelect("Поставщик",form?.supplierId ?: "",listOf("" to "Выберите поставщика")+snapshot.suppliers.map {it.id to it.name},model::supplier,
                    enabled=!locked && !ui.blocked && ui.canEdit && (form==null || !PurchaseDraftRules.hasRequestedLines(form)),modifier=Modifier.testTag("purchaseSupplier"))
                if(form!=null) {
                    val supplier=snapshot.suppliers.find {it.id==form.supplierId}
                    val available=snapshot.products.filter {it.id in supplier?.productIds.orEmpty()}
                    val missing=form.lines.filter {l->available.none {it.id==l.productId}}
                    Column(Modifier.fillMaxWidth().testTag("purchaseLines")) {
                        available.sortedBy {it.name.lowercase()}.forEach {p->
                            val line=form.lines.find {it.productId==p.id} ?: PurchaseDraftRules.editableUnit(p.blankLine())
                            PurchaseRequestRow(p,line,editable,onActivate={model.activate(p.id)}) {next->if(line.quantity.isNotBlank() && next.quantity.isBlank()) model.remove(p.id) else model.line(p.id) {next}}
                        }
                        missing.forEach {l->
                            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                                Text("${l.productName}: товар недоступен у поставщика. Введено ${l.quantity} ${purchaseUnitLabel(l.unit)}")
                                PurchaseAction("Убрать строку",{model.remove(l.productId)},enabled=!locked,style=ActionStyle.Danger,modifier=Modifier.testTag("purchaseRemove:${l.productId}"))
                            }
                        }
                        if(available.isEmpty() && missing.isEmpty()) Text("Закрепите простые товары за поставщиком в Настройках → Поставщики")
                    }
                }
                if(form!=null) {
                    var comment by rememberSaveable(form.id) {mutableStateOf(form.note.isNotBlank())}
                    TextButton(onClick={comment=!comment}) {Text("Комментарий",color=MaterialTheme.colorScheme.onSurfaceVariant)}
                    if(comment) OutlinedTextField(form.note,model::note,Modifier.fillMaxWidth(),enabled=editable,placeholder={Text("При необходимости")},shape=androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                }
                Row(Modifier.fillMaxWidth().padding(top=18.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
                    Text("Позиций: ${form?.lines.orEmpty().count {runCatching {PurchaseDraftRules.number(it.quantity)?.signum()==1}.getOrDefault(false)}}",Modifier.weight(1f),fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    MposPosControl("Сформировать заказ",model::saveAndPlace,Modifier.testTag("purchasePlace"),editable && form?.lines.orEmpty().any {runCatching {PurchaseDraftRules.number(it.quantity)?.signum()==1}.getOrDefault(false)},PosControl.Cash,height=44.dp,radius=16.dp)

                }

            }
        }

    }
    MposTopNotice(ttnNotice ?: receivingNotice)
    }
    val order=if(ui.orderReloadNeeded) null else dialog?.takeIf {it.startsWith("order:")}?.substringAfter("order:")?.let {id->snapshot?.orders?.find {it.id==id}}
    val orderDialog=dialog?.startsWith("order:")==true
    if(orderDialog && order!=null) PurchaseOrderWindow(order,editable,locked,
        onClose={dialog=null;model.dismissPlaced()},
        onEdit={dialog=null;model.openEdit(order)},
        onCopy={clipboard.setText(AnnotatedString(purchaseOrderViewText(order)))},
        onShare={
            val intent=android.content.Intent(android.content.Intent.ACTION_SEND).apply {type="text/plain";putExtra(android.content.Intent.EXTRA_SUBJECT,"Заказ поставщику — ${order.source.supplierName}");putExtra(android.content.Intent.EXTRA_TEXT,purchaseOrderViewText(order))}
            context.startActivity(android.content.Intent.createChooser(intent,"Поделиться заказом"))
        },
        onReceive={dialog=null;model.dismissPlaced();onReceive(order.id)},
        onCancel={model.dismissPlaced();dialog="cancel:${order.id}"},canReceive=true,canCancel=administration.active)
    else if(dialog!=null && (dialog?.startsWith("cancel:")!=true || administration.active)) MposDialog(when {orderDialog->"Заказ поставщику";dialog?.startsWith("cancel:")==true->"Отменить заказ?";dialog=="place"->"Сформировать заказ?";dialog=="soon"->"Скоро будет подключено";dialog=="clear"->"Удалить черновик?";else->"Закрыть без сохранения?"},
        {if(!locked) {dialog=null;model.dismissPlaced()}},!locked,wide=orderDialog) {
        when {
            orderDialog -> {
                Text(ui.message ?: "Перечитайте историю, чтобы открыть карточку заказа")
                PurchaseAction("Перечитать историю",model::refreshOrders,enabled=!locked,modifier=Modifier.testTag("purchaseOrderReload"))
            }
            dialog?.startsWith("cancel:")==true -> {
                val target=snapshot?.orders?.find {it.id==dialog?.substringAfter("cancel:")}
                target?.let {Text(it.source.supplierName,fontSize=15.sp,fontWeight=FontWeight.Bold)}
                Text("Заказ останется в истории с отметкой «Отменена».",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    MposPosControl("Назад",{dialog=null},Modifier.weight(1f),!locked,PosControl.Outline,height=44.dp,radius=16.dp)
                    MposPosControl("Отменить заказ",{if(target!=null) {dialog=null;model.cancelOrder(target)}},Modifier.weight(1f).testTag("purchaseCancelConfirm"),editable && target!=null,PosControl.Delete,height=44.dp,radius=16.dp)
                }
            }

        }
    }
    ttnUi.target?.let {target->MposDialog("Отправить ТТН в Telegram?",ttn::dismiss,maxWidth=520.dp,contentPadding=24.dp) {
        Text("ТТН № ${target.number} · ${target.date}",fontWeight=FontWeight.Bold)
        Text(target.supplier,fontSize=14.sp)
        Text("Документ будет отправлен в рабочую группу. Если он уже есть в группе, появится ещё одна копия.",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            MposButton("Отмена",ttn::dismiss,Modifier.weight(1f),style=ActionStyle.Secondary)
            MposButton("Отправить",ttn::submit,Modifier.weight(1f),enabled=!ttnUi.sending)
        }
    }}
    ttnUi.error?.let {error->MposDialog("ТТН не отправлена",ttn::dismiss,maxWidth=520.dp,contentPadding=24.dp) {
        Text(error,fontSize=14.sp)
        Text("Приёмка сохранена. Перед повторной отправкой проверьте рабочую группу.",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        MposButton("Понятно",ttn::dismiss,Modifier.fillMaxWidth(),style=ActionStyle.Secondary)
    }}
    PurchaseOrderEditDialog(ui,model)
    }
}
internal fun purchaseDate(timestamp: Long)=DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").format(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()))

internal fun units(base: String)=QuantityUnit.entries.filter {it.dimension==quantityUnit(base).dimension}.map {
    val code=when(it) {QuantityUnit.PIECE->"piece";QuantityUnit.KG->"kg";QuantityUnit.G->"g";QuantityUnit.L->"l";QuantityUnit.ML->"ml"};code to unitLabel(code)
}
internal fun expectation(line: PurchaseLine): String=try {
    val qty=PurchaseDraftRules.number(line.quantity)
    val expected=PurchaseDraftRules.expected(line)
    when {
        qty==null -> "Укажите количество"
        qty.signum()==0 -> "Не включён в заказ"
        expected==null -> "Количество внутри уточняется при приёмке"
        else -> "На склад поступит: ${CatalogRules.canonical(expected).replace('.',',')} ${unitLabel(line.stockUnit)}"
    }
} catch(e:CatalogFailure) {e.message ?: "Проверьте строку"}

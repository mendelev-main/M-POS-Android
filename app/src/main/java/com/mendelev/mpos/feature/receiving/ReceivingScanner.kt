package com.mendelev.mpos.feature.receiving

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mendelev.mpos.core.access.AdminAuthorization
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.data.local.CatalogRepository
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.catalog.unitLabel
import com.mendelev.mpos.domain.warehouse.*
import com.mendelev.mpos.feature.purchasing.purchaseDate
import com.mendelev.mpos.scanner.ScannerInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface ScanPrompt {
    data class PickReceipt(val product: ReceivingProduct,val code: String) : ScanPrompt
    data class BeginCounting(val product: ReceivingProduct) : ScanPrompt
    data class Extra(val product: ReceivingProduct) : ScanPrompt
    data class Quantity(val product: ReceivingProduct,val line: ReceivingLine) : ScanPrompt
    data class Unknown(val code: String,val pickProduct: Boolean=false) : ScanPrompt
}

internal data class ReceivingScanPicker(
    val orders: List<PurchaseOrder>,
    val records: List<ReceivingRecord>,
    val products: List<Pair<String,String>>,
    val onChoose: (String,String)->Unit
)

@Composable
internal fun ReceivingScanner(
    catalog: CatalogRepository,
    model: ReceivingViewModel?,
    enabled: Boolean,
    initialCode: String?,
    consumeCode: () -> Unit,
    onCreateProduct: (String) -> Unit,
    picker: ReceivingScanPicker?=null,
    notice: (String,Boolean)->Unit={message,error->model?.scanNotice(message,error)}
) {
    val context=LocalContext.current
    val scanner=remember(context) {ScannerInput.get(context)}
    val ui=model?.state?.collectAsStateWithLifecycle()?.value
    val administration by Administration.session.state.collectAsStateWithLifecycle()
    val scope=rememberCoroutineScope()
    val queue=remember {Channel<String>(Channel.BUFFERED)}
    var prompt by remember {mutableStateOf<ScanPrompt?>(null)}
    var search by remember {mutableStateOf("")}
    var amount by remember {mutableStateOf("")}
    var binding by remember {mutableStateOf(false)}
    var bindingError by remember {mutableStateOf<String?>(null)}
    val ready by rememberUpdatedState(enabled && (picker!=null || ui?.snapshot!=null && ui.form!=null))
    val canChoose=ready && prompt==null && !binding

    fun apply(product: ReceivingProduct,allowExtra: Boolean=false) {
        val editor=model ?: return
        val draft=editor.state.value.form ?: return
        val existing=draft.lines.find {it.product.id==product.id}
        when {
            draft.order!=null && !draft.scanCounting -> prompt=ScanPrompt.BeginCounting(product)
            draft.order!=null && existing==null && !allowExtra -> prompt=ScanPrompt.Extra(product)
            else -> {
                val line=existing ?: receivingScanLine(product,draft.order!=null)
                val increment=receivingScanIncrement(line)
                if(increment!=null) {
                    if(editor.addScannedQuantity(product,increment,allowExtra)) prompt=null
                } else {
                    amount=""
                    prompt=ScanPrompt.Quantity(product,line)
                }
            }
        }
    }

    fun onProduct(product: ReceivingProduct,code: String) {
        if(picker!=null) prompt=ScanPrompt.PickReceipt(product,code) else apply(product)
    }

    val resolve by rememberUpdatedState<suspend (String)->Unit> { code->
        val (ids,product)=withContext(Dispatchers.IO) {
            val matches=catalog.productIdsForSku(code)
            matches to matches.singleOrNull()?.let {catalog.receivingProduct(it)}
        }
        if(ready && prompt==null) when {
            ids.size>1 -> notice("Этот код совпадает у нескольких товаров",true)
            product!=null -> onProduct(product,code)
            ids.isNotEmpty() -> notice("Этот товар недоступен для приёмки",true)
            !Administration.session.state.value.active -> notice(
                "Данный товар не зарегистрирован. У вас нет прав на создание новых товаров. Обратитесь к администратору",true)
            else -> prompt=ScanPrompt.Unknown(code)
        }
    }
    DisposableEffect(scanner) {
        val stop=scanner.listen {_,code->
            if(ready && prompt==null && queue.trySend(code).isFailure)
                notice("Повторите сканирование",true)
        }
        onDispose {stop()}
    }
    LaunchedEffect(queue) {
        for(code in queue) if(ready && prompt==null) {
            try {resolve(code)}
            catch(e: CancellationException) {throw e}
            catch(e: CatalogFailure) {notice(e.message ?: "Не удалось проверить код",true)}
            catch(_: Exception) {notice("Не удалось проверить код",true)}
        }
    }
    LaunchedEffect(initialCode,canChoose) {
        if(initialCode!=null && canChoose && queue.trySend(initialCode).isSuccess) consumeCode()
    }
    LaunchedEffect(administration.generation) {
        if(!administration.active && prompt is ScanPrompt.Unknown) prompt=null
    }

    when(val current=prompt) {
        null -> Unit
        is ScanPrompt.PickReceipt -> if(picker!=null) MposWebModal("Приёмка товара",{prompt=null}) {
            Text(current.product.name,style=MaterialTheme.typography.titleMedium)
            val targets=receivingScanTargets(picker.orders,picker.records,current.product.id)
            Column(Modifier.fillMaxWidth().padding(top=12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                if(targets.isNotEmpty()) Column(Modifier.fillMaxWidth().heightIn(max=320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    targets.forEach {target->
                        val orderDate=target.orderCreatedAt
                        val label=if(orderDate!=null) {
                            val action=if(target.draft!=null) "Продолжить" else "Принять"
                            "$action · ${target.supplierName} · ${purchaseDate(orderDate)}"
                        } else {
                            val draft=checkNotNull(target.draft)
                            val description=draft.invoiceNumber.takeIf {it.isNotBlank()}?.let {"ТТН № $it"}
                                ?: "${draft.lines.size} поз."
                            "Продолжить без заказа · ${draft.supplierName} · $description"
                        }
                        MposSupplyAction(label,{
                            prompt=null
                            picker.onChoose(target.key,current.code)
                        },Modifier.fillMaxWidth(),enabled,PosControl.Outline)
                    }
                }
                MposSupplyAction("Новая приёмка без заказа",{
                    prompt=null
                    picker.onChoose(ReceivingRules.standaloneKey(java.util.UUID.randomUUID().toString()),current.code)
                },Modifier.fillMaxWidth(),enabled,PosControl.Cash,icon="add")
            }
        }
        is ScanPrompt.BeginCounting -> MposWebModal("Количество в черновике",{prompt=null}) {
            Text("Как учитывать сканирование в этом черновике?")
            MposSupplyAction("Добавлять к текущему количеству",{
                if(model?.beginScanCounting(reset=false)==true) apply(current.product)
            },Modifier.fillMaxWidth(),enabled,PosControl.Cash)
            MposSupplyAction("Начать подсчёт с нуля",{
                if(model?.beginScanCounting(reset=true)==true) apply(current.product)
            },Modifier.fillMaxWidth(),enabled,PosControl.Outline)
        }
        is ScanPrompt.Extra -> MposWebModal("Товар вне заказа",{prompt=null}) {
            Text(current.product.name,style=MaterialTheme.typography.titleMedium)
            MposWebActions({prompt=null},"Добавить вне заказа",{apply(current.product,allowExtra=true)},enabled)
        }
        is ScanPrompt.Quantity -> MposWebModal("Количество товара",{prompt=null}) {
            Text(current.product.name,style=MaterialTheme.typography.titleMedium)
            val unit=if(current.line.unit in PurchaseDraftRules.packs) "упаковки" else unitLabel(current.line.unit)
            MposSupplyField("Добавить, $unit",amount,{amount=it},Modifier.fillMaxWidth(),enabled)
            val positive=runCatching {PurchaseDraftRules.number(amount)?.signum()==1}.getOrDefault(false)
            MposWebActions({prompt=null},"Добавить",{
                if(model?.addScannedQuantity(current.product,amount,current.line.outsideOrder)==true) prompt=null
            },enabled,saveEnabled=positive)
        }
        is ScanPrompt.Unknown -> if(administration.active) MposWebModal(
            if(current.pickProduct) "Добавить код к товару" else "Товар не зарегистрирован",
            {if(!binding) prompt=null},!binding
        ) {
            Text(current.code,style=MaterialTheme.typography.titleMedium)
            if(!current.pickProduct) {
                Column(Modifier.fillMaxWidth().padding(top=12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    MposSupplyAction("Добавить код к товару",{
                        search=""
                        bindingError=null
                        prompt=current.copy(pickProduct=true)
                    },Modifier.fillMaxWidth(),enabled,PosControl.Outline)
                    MposSupplyAction("Создать товар",{prompt=null;onCreateProduct(current.code)},
                        Modifier.fillMaxWidth(),enabled,PosControl.Cash,icon="add")
                }
            } else {
                bindingError?.let {Text(it,color=MaterialTheme.colorScheme.error)}
                MposSupplyField("Поиск товара",search,{search=it},Modifier.fillMaxWidth(),!binding,numeric=false)
                Column(Modifier.fillMaxWidth().heightIn(max=320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    val products=picker?.products ?: ui?.snapshot?.products.orEmpty().map {it.id to it.name}
                    products.asSequence().filter {(_,name)->name.contains(search.trim(),ignoreCase=true)}
                        .sortedBy {it.second}.take(60).forEach {(id,name)->
                            MposSupplyAction(name,{
                                binding=true
                                bindingError=null
                                val authorization=AdminAuthorization(Administration.session,administration.generation)
                                scope.launch {
                                    try {
                                        val product=withContext(Dispatchers.IO+authorization) {
                                            catalog.bindBarcode(id,current.code)
                                            catalog.receivingProduct(id)
                                        }
                                        prompt=null
                                        if(product!=null) onProduct(product,current.code)
                                    } catch(e: CancellationException) {throw e}
                                    catch(e: CatalogFailure) {bindingError=e.message ?: "Не удалось сохранить код"}
                                    catch(_: Exception) {bindingError="Не удалось сохранить код"}
                                    finally {binding=false}
                                }
                            },Modifier.fillMaxWidth(),enabled && !binding,PosControl.Outline)
                        }
                }
            }
        }
    }
}

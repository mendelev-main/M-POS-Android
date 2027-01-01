package com.mendelev.mpos.feature.workspace

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.data.media.ProductPhotoStore
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.workspace.*
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalDensity

private fun money(value: String)=value.replace('.',',')+" BYN"

@Composable fun WorkspaceScreen(model: WorkspaceViewModel, photos: ProductPhotoStore, onCatalog: () -> Unit, onSettings: () -> Unit, onShift: () -> Unit = {}, onCheckout: () -> Unit = {}, onHistory: () -> Unit = {}, scannersEnabled: Boolean = true) {
    val dictionaries by com.mendelev.mpos.feature.settings.settingsCatalogModel().state.collectAsStateWithLifecycle()
    val ui by model.state.collectAsStateWithLifecycle()
    val printerContext=androidx.compose.ui.platform.LocalContext.current
    DisposableEffect(model) {model.onParked={com.mendelev.mpos.print.PrintRuntime.get(printerContext).autoPark(it)};onDispose {model.onParked=null}}
    val backend=com.mendelev.mpos.backend.BackendRuntime.get(printerContext)
    val overloaded by backend.overloaded.collectAsStateWithLifecycle()
    val s=ui.snapshot
    var comingSoon by rememberSaveable {mutableStateOf<String?>(null)}
    val navigation=LocalMposTopNavigation.current
    val shiftOpen=navigation?.shiftOpen ?: true
    val siteEnabled = navigation?.siteEnabled ?: true
    LaunchedEffect(siteEnabled) {
        if (!siteEnabled && comingSoon in setOf("Клиент заказа", "Управление загрузкой сайта")) comingSoon = null
    }
    var compactOrder by rememberSaveable { mutableStateOf(false) }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var folder by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var editingState by rememberSaveable { mutableStateOf(false) }
    val editing=editingState
    var weightGrams by rememberSaveable { mutableStateOf("") }
    var configId by rememberSaveable { mutableStateOf<String?>(null) }
    var configOwner by rememberSaveable { mutableStateOf("") }
    var configRevision by rememberSaveable { mutableStateOf(0L) }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var manual by rememberSaveable { mutableStateOf("") }
    var manageId by rememberSaveable { mutableStateOf<String?>(null) }
    var manageRevision by rememberSaveable { mutableStateOf(0L) }
    var quantityId by rememberSaveable { mutableStateOf<String?>(null) }
    var quantity by rememberSaveable { mutableStateOf("") }
    var quantityOwner by rememberSaveable { mutableStateOf("") }
    var clearOwner by rememberSaveable { mutableStateOf("") }
    var quantityRevision by rememberSaveable { mutableStateOf(0L) }
    var revalidationToken by rememberSaveable { mutableStateOf<String?>(null) }
    var revalidationOwner by rememberSaveable { mutableStateOf("") }
    var revalidationRevision by rememberSaveable { mutableStateOf(0L) }
    var revalidationOpen by rememberSaveable { mutableStateOf(false) }
    var ordersDialog by rememberSaveable { mutableStateOf<String?>(null) }
    var clearRevision by rememberSaveable { mutableStateOf<Long?>(null) }
    var noteProductId by rememberSaveable {mutableStateOf<String?>(null)}
    var newFolderSlot by rememberSaveable {mutableStateOf<Int?>(null)}
    val busy=ui.pending>0
    var removalId by remember(s?.cart?.sessionId, s?.cartRevision) { mutableStateOf<String?>(null) }
    var removingDelivery by remember(s?.cart?.sessionId, s?.cartRevision) { mutableStateOf(false) }
    val modal=removingDelivery || removalId!=null || noteProductId!=null || comingSoon!=null || revalidationOpen || configId!=null || manageId!=null || quantityId!=null || clearRevision!=null || ordersDialog!=null
    // Lazy item callbacks can outlive a composition; always target the current persisted owner.
    val currentSnapshot by rememberUpdatedState(s)
    fun configure(p: WorkspaceProduct) {
        val active=currentSnapshot
        if(editing) return
        if(p.sellingBasis==WeightSale.BASIS || p.groups.isNotEmpty() || p.price.toBigDecimal().signum()==0) {
            configId=p.id;configRevision=p.revision;configOwner=active?.cart?.sessionId ?: "";selected=emptyList();manual="";weightGrams="";model.dismiss()
        } else model.add(p,expectedOwner=active?.cart?.sessionId)
    }
    val scanner = remember(printerContext) { com.mendelev.mpos.scanner.ScannerInput.get(printerContext) }
    val scannerScope = rememberCoroutineScope()
    val workspaceFeedback = remember(scannerScope) { TransientMessages(scannerScope) }
    val workspaceNotice by workspaceFeedback.state.collectAsStateWithLifecycle()
    val scanHandler by rememberUpdatedState<(String) -> Unit> { sku ->
        val snapshot = model.state.value.snapshot
        if (!modal && !editing && !ui.loading && !ui.fatal && snapshot != null) {
            try {
                configure(com.mendelev.mpos.scanner.scannerProduct(snapshot.products, sku))
            } catch (e: CatalogFailure) {
                workspaceFeedback.show(e.message ?: "Не удалось найти товар",isError=true)
            }
        }
    }
    DisposableEffect(scanner, scannersEnabled, modal, editing) {
        val disconnect = if (scannersEnabled && !modal && !editing) {
            scanner.listen { _, sku -> scanHandler(sku) }
        } else null
        onDispose { disconnect?.invoke() }
    }
    fun manage(item: LayoutItem) {
        newFolderSlot=null;manageId=item.id
        manageRevision=s?.layoutRevision ?: 0L;model.dismiss()
    }
    LaunchedEffect(s?.layoutRevision,s?.products,s?.categories) {
        if(category!=null && category!="" && s!=null && s.categories.none { it.id==category }) { category=null;folder=null }
        if(folder!=null && s!=null && s.layout.none { it.type=="folder" && it.id==folder }) folder=null
    }
    BackHandler(enabled=!modal && (folder!=null || category!=null || editing)) {
        when { folder!=null -> folder=null; editing -> editingState=false;else -> {category=null;search=""} }
    }
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().semantics {testTagsAsResourceId=true}) {
        MposAppBar("M-POS · Рабочая зона", navigationEnabled=!busy && !modal) {
            MposNavigationAction("Товары",onCatalog)
            MposNavigationAction("Смена",onShift)
            MposNavigationAction("Настройки",onSettings)
        }
        if(ui.loading) Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) { CircularProgressIndicator() }
        else if(ui.fatal || s==null) MposNotice(ui.message ?: "Рабочая зона недоступна",true)
        else {
            BoxWithConstraints(Modifier.weight(1f).padding(16.dp).testTag("workspaceBody")) {
                val config=LocalConfiguration.current
                val viewportWidth=config.screenWidthDp
                val portrait=config.screenHeightDp>viewportWidth
                val cols=when {viewportWidth<=600->2;viewportWidth<=700->3;portrait->4;viewportWidth>=900->5;else->4}
                val geometry=WorkspaceGeometry(cols,if(portrait && viewportWidth>=700) 5 else 4)
                val grid: @Composable (Modifier)->Unit = { modifier ->
                    CompositionLocalProvider(LocalWorkspaceGeometry provides geometry) {
                    Column(modifier,verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        WorkspaceToolbar(if(category==null) "Рабочая зона" else s.categories.find {it.id==category}?.name ?: "Без категории",
                            category!=null,editing,busy,s.parked.size,{category=null;folder=null;search=""},
                            {editingState=!editing},{ordersDialog="list"},{comingSoon=it},overloaded=overloaded)
                        if(ui.message!=null && !modal && folder==null) MposNotice(ui.message!!,true)
                        if(category==null && search.isBlank()) WorkspaceHome(s,ui,editing,model,photos,Modifier.weight(1f),{category=it;search=""},{configure(it)},onProductNote={noteProductId=it.id})
                        else WorkspaceGrid(s,category,null,search,editing,photos,Modifier.weight(1f),ui.pending<100,
                            {category=it;search=""},{folder=it.id},{configure(it)},{manage(it)},availabilityIndex=ui.availability,onProductNote={noteProductId=it.id},onPlace={tile,index->model.layout(LayoutAction.Place(tile.type,tile.id,index),s.layoutRevision)},layoutSaving=busy,
                            onMoveIntoFolder={tile,destination->model.layout(LayoutAction.MoveProduct(tile.id,destination.id),s.layoutRevision)},
                            onEmptyCell={cell->
                                newFolderSlot=cell;manageId=UUID.randomUUID().toString()
                                manageRevision=s.layoutRevision;model.dismiss()
                            })
                    }
                    }
                }
                val cart: @Composable (Modifier)->Unit = { modifier ->
                    WorkspaceCartPanel(s,ui.pending,modifier,{id -> quantityId=id;quantity=s.cart.lines.first {it.id==id}.quantity;quantityRevision=s.cartRevision;quantityOwner=s.cart.sessionId;model.dismiss()},
                        {id,delta -> model.step(id,delta,s.cart.sessionId)},{id -> removalId = id},
                        { removingDelivery = true },
                        {clearRevision=s.cartRevision;clearOwner=s.cart.sessionId},{ordersDialog="details"},{if(s.cart.details.label.isBlank()) ordersDialog="park" else model.park(s.cart.details.label,s.cartRevision,s.cart.sessionId) {}},{
                            revalidationOwner=s.cart.sessionId;revalidationRevision=s.cartRevision
                            revalidationToken=runCatching {CartRevalidator.preview(s.cart,s.products,s.graph,s.balances,OrderReservations.total(s.parked.map {it.cart})).token}.getOrNull()
                            revalidationOpen=true;model.dismiss()
                        },if(shiftOpen) onCheckout else onShift,{comingSoon=it},shiftOpen,onTransfer={ordersDialog="transfer"},onSplitOrder={model.dismiss();ordersDialog="splitOrder"},onOptions={action,owner,done->model.options(action,owner,done)},error=ui.message,discounts=dictionaries.catalog.rows(com.mendelev.mpos.domain.settings.SettingKind.DISCOUNT),onlineFooter={if(siteEnabled) CurrentOnlineOrder(s.cart.sessionId,busy)})
                }
                val scale=LocalDensity.current.fontScale.coerceIn(1f,2f)
                val cartWidth=(380*scale).dp
                if(maxWidth>=cartWidth+(420*scale).dp+16.dp) Row(horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                    grid(Modifier.weight(1f));cart(Modifier.width(cartWidth).fillMaxHeight())
                } else if(maxHeight>=(650*scale).dp) Column(verticalArrangement=Arrangement.spacedBy(16.dp)) {
                    grid(Modifier.weight(1f));cart(Modifier.fillMaxWidth().height((300*scale).dp))
                } else Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        MposButton("Товары",{compactOrder=false},style=if(compactOrder) ActionStyle.Secondary else ActionStyle.Primary,modifier=Modifier.testTag("workspaceShowCatalog"))
                        MposButton("Заказ (${s.cart.lines.size})",{compactOrder=true},style=if(compactOrder) ActionStyle.Primary else ActionStyle.Secondary,modifier=Modifier.testTag("workspaceShowOrder"))
                    }
                    if(compactOrder) cart(Modifier.weight(1f).fillMaxWidth()) else grid(Modifier.weight(1f))
                }
            }
        }
    }
        MposTopNotice(workspaceNotice)
    }
    val item = s?.cart?.lines?.firstOrNull { it.id == removalId }
    val delivery = s?.sourceDelivery?.takeIf { removingDelivery }
    if (s != null && (item != null || delivery != null)) {
        val name = item?.name ?: checkNotNull(delivery).lineName
        val cancelRemoval: () -> Unit = {
            if (removalId != null || removingDelivery) {
                removalId = null
                removingDelivery = false
                workspaceFeedback.show("Удаление отменено")
            }
        }
        val title = if (item != null) "Товар будет удалён" else "Стоимость доставки будет удалена"
        MposDialog(
            title, cancelRemoval, maxWidth = 420.dp, contentPadding = 24.dp, spacing = 20.dp,
            header = {
                Text(
                    title,
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center
                )
            }
        ) {
            val colors = MaterialTheme.colorScheme
            val quantityLabel = when {
                item == null -> "1 шт."
                item.soldByWeight -> "${item.quantity.replace('.', ',')} кг"
                else -> "${item.quantity} шт."
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = colors.background,
                border = BorderStroke(1.dp, colors.outline)
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        name,
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        quantityLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    if (item != null && item.options.isNotEmpty()) {
                        Text(
                            item.options.joinToString(" · ") { it.name },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MposButton("Отмена", cancelRemoval, Modifier.weight(1f), style = ActionStyle.Outline)
                MposButton("Удалить", {
                    if (item != null && removalId == item.id && !busy) {
                        removalId = null
                        model.remove(item.id, s.cart.sessionId) {
                            workspaceFeedback.show("Товар «${item.name}» удалён")
                        }
                    } else if (removingDelivery && !busy) {
                        removingDelivery = false
                        val details = OrderRules.withoutDeliveryFee(s.cart.details)
                        model.details(details, s.cartRevision, s.cart.sessionId) {
                            workspaceFeedback.show("Стоимость доставки удалена")
                        }
                    }
                }, Modifier.weight(1f), enabled = !busy, style = ActionStyle.Danger)
            }
        }
    }
    if(comingSoon in listOf("Печать счёта","Печать заказа") && s!=null) {
        val quote=if(comingSoon=="Печать заказа") com.mendelev.mpos.domain.sale.SaleQuote(s.cart.lines.map {com.mendelev.mpos.domain.sale.SaleLineMoney(it.id,0,0,0)},0,0,0,null,0) else runCatching {com.mendelev.mpos.domain.loyalty.LoyaltyRules.quote(s.cart,s.sourceDiscounts,s.sourceDelivery)}.getOrNull()
        if(quote!=null) com.mendelev.mpos.print.PrintWindow(com.mendelev.mpos.print.PrintDocuments.cart(s.cart,quote,if(comingSoon=="Печать заказа") com.mendelev.mpos.print.PrintKind.KITCHEN else com.mendelev.mpos.print.PrintKind.BILL,navigation?.shiftName ?: "Сотрудник",s.products.associate {p->p.id to (s.categories.find {it.id==p.categoryId}?.name ?: "")})) {comingSoon=null}
        else LaunchedEffect(comingSoon) {
            workspaceFeedback.show("Проверьте состав заказа и тариф доставки перед печатью",isError=true)
            comingSoon=null
        }
    } else if(comingSoon=="Клиент заказа" && s!=null) com.mendelev.mpos.feature.loyalty.CustomerWindow(s.cart,busy,ui.message,{comingSoon=null},persist={selection->
        val current=model.state.value.snapshot ?: error("Рабочая зона недоступна")
        check(current.cart.sessionId==s.cart.sessionId) {"Текущий заказ изменился"}
        model.attachCustomer(selection,current.cartRevision,s.cart.sessionId)
    }) {selection->
        val current=model.state.value.snapshot
        if(current?.cart?.sessionId==s.cart.sessionId) model.loyalty(selection,current.cartRevision,s.cart.sessionId) {comingSoon=null}
    }
    else if(comingSoon=="Управление загрузкой сайта") BackendDemandDialog {comingSoon=null}
    else if(comingSoon!=null) MposDialog("Скоро будет подключено",{comingSoon=null},!busy) {
        Text("${comingSoon}. Скоро будет подключено.")
        MposButton("Понятно",{comingSoon=null},style=ActionStyle.Secondary)
    }
    if(s!=null) {
        if(revalidationOpen) WorkspaceRevalidationDialog(s,ui,revalidationOwner,revalidationRevision,revalidationToken,
            {revalidationOpen=false;model.dismiss()},{token -> model.revalidate(revalidationRevision,revalidationOwner,token) {revalidationOpen=false}})
        WorkspaceOrdersDialogs(ordersDialog,{ordersDialog=it},s,ui,model)
        val folderItem=s.layout.find { it.type=="folder" && it.id==folder }
        if(folderItem!=null && (!modal || noteProductId!=null)) {
            val folderTiles = s.layout.filter { it.type == "product" && it.folderId == folderItem.id }
            val extent = (LayoutEngine.positions(folderTiles).keys.maxOrNull() ?: -1) + 1
            WorkspaceFolderWindow(folderItem, extent, busy, editing, folderTiles.any { it.slot != null }, {folder=null}) {columns,rowHeight,gridHeight->
                Column {
                    if(ui.message!=null) Text(ui.message!!,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                    WorkspaceGrid(s,folderItem.categoryId,folderItem.id,"",editing,photos,Modifier.heightIn(max=gridHeight.dp),ui.pending<100,
                        {},{},{configure(it)},{manage(it)},availabilityIndex=ui.availability,onProductNote={noteProductId=it.id},folderColumns=columns,
                        onPlace={tile,index->model.layout(LayoutAction.Place(tile.type,tile.id,index),s.layoutRevision)},folderTileHeight=rowHeight,layoutSaving=busy,
                        exitLabel="Вернуть в категорию",
                        onExitFolder={tile->model.layout(LayoutAction.MoveProduct(tile.id,""),s.layoutRevision)})
                }
            }
        }
        noteProductId?.let {id->
            val noted=s.products.find {it.id==id}
            if(noted!=null) WorkspaceProductNoteWindow(noted.id,noted.name,onClose={noteProductId=null})
            else LaunchedEffect(id) {noteProductId=null}
        }
        val product=s.products.find { it.id==configId }
        if(configId!=null) MposWebModal(product?.name ?: "Товар недоступен",{configId=null;model.dismiss()},!busy,wide=true) {
            if(product==null || product.revision!=configRevision) MposNotice("Товар изменился. Закройте окно и выберите его заново",true)
            else {
                val weighted=product.sellingBasis==WeightSale.BASIS
                val kg=if(weighted) runCatching {WeightSale.kilograms(weightGrams).toBigDecimal()}.getOrNull() else java.math.BigDecimal.ONE
                Column(Modifier.heightIn(max=350.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    if(weighted) {
                        MposField(weightGrams,{weightGrams=it;model.dismiss()},"Вес, г",Modifier.fillMaxWidth().testTag("workspaceWeightGrams"),!busy,numeric=true)
                        Text("${money(product.price)} / кг",style=MaterialTheme.typography.labelLarge)
                    }
                    product.groups.forEach { g ->
                        Text(g.name,style=MaterialTheme.typography.labelLarge)
                        val columns=if(LocalConfiguration.current.screenWidthDp>700) 3 else 2
                        g.options.chunked(columns).forEach {options->
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                options.forEach {o->
                                    val chosen=o.id in selected
                                    val limit=g.maximum.toIntOrNull() ?: 1
                                    Surface(onClick={
                                        selected=if(chosen) selected-o.id else if(limit==1) selected.filterNot {id->g.options.any {it.id==id}}+o.id else selected+o.id
                                        model.dismiss()
                                    },enabled=!busy && (chosen || limit==1 || g.options.count {it.id in selected}<limit),modifier=Modifier.weight(1f).heightIn(min=44.dp).testTag("modifierChoice:${o.id}"),shape=androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
                                        color=if(chosen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.background,
                                        border=androidx.compose.foundation.BorderStroke(1.5.dp,if(chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)) {
                                        Row(Modifier.padding(horizontal=10.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                                            Text(o.posName.ifBlank {s.products.find {it.id==o.productId}?.name ?: "Товар недоступен"},Modifier.weight(1f),style=MaterialTheme.typography.labelMedium,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                            if(o.priceDelta.toBigDecimal().signum()!=0) Text((if(o.priceDelta.toBigDecimal().signum()>0) "+" else "")+money(o.priceDelta),style=MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                                repeat(columns-options.size) {Spacer(Modifier.weight(1f))}
                            }
                        }
                    }
                    if(product.price.toBigDecimal().signum()==0) MposField(manual,{manual=it;model.dismiss()},"Цена продажи, BYN",Modifier.testTag("workspaceManualPrice"),!busy,numeric=true)
                    val pricePreview=runCatching {
                        val base=if(product.price.toBigDecimal().signum()==0) CatalogRules.decimal(manual,2,"Цена").toBigDecimal().also {
                            if(it.signum()<=0) throw CatalogFailure("price","Укажите цену больше 0")
                        } else product.price.toBigDecimal()
                        val rate=ModifierRules.selectionPrice(base,product.groups,selected.toSet(),requireComplete=false)
                        if(weighted) kg?.let {com.mendelev.mpos.domain.shift.ShiftRules.money(com.mendelev.mpos.domain.sale.SaleMoney.minor(rate*it))}
                        else money(CatalogRules.canonical(rate))
                    }
                    Text(pricePreview.getOrNull()?.let {"Итого: $it"} ?: if(weighted) "Введите вес целым числом в граммах" else "Укажите корректную цену для расчёта суммы",
                        style=MaterialTheme.typography.titleMedium,modifier=Modifier.fillMaxWidth().padding(top=12.dp,bottom=4.dp).testTag("workspaceConfigurationTotal"))
                }
                ui.message?.let {message->
                    Text(message,Modifier.fillMaxWidth().padding(top=10.dp).testTag("modifierSelectionError"),fontSize=13.sp,lineHeight=18.sp,color=MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    MposPosControl("Отмена",{configId=null;model.dismiss()},Modifier.weight(1f),!busy,PosControl.Secondary,height=48.dp,radius=16.dp)
                    MposPosControl("Добавить в заказ",{model.add(product,selected.toSet(),manual.takeIf { product.price.toBigDecimal().signum()==0 },configOwner,weightGrams.takeIf {weighted}) {configId=null}},Modifier.weight(1f),!busy && kg!=null,PosControl.Cash,height=48.dp,radius=16.dp)
                }
            }
        }
        if(manageId!=null) {
            val id=manageId!!
            val item=s.layout.find {it.id==id && it.type=="folder"}
            WorkspaceFolderEditor(id,item,busy,ui.message,{manageId=null;model.dismiss()},
                {name,appearance->model.layout(LayoutAction.SaveFolder(id,item?.categoryId ?: category ?: "",name,appearance,newFolderSlot),manageRevision){manageId=null}},
                {model.layout(LayoutAction.DeleteFolder(id),manageRevision){manageId=null;if(folder==id)folder=null}})
        }
        if(quantityId!=null) MposDialog("Количество",{quantityId=null;model.dismiss()},!busy) {
            if(ui.message!=null) MposNotice(ui.message!!,true)
            MposField(quantity,{quantity=it;model.dismiss()},"Количество в базовых единицах",Modifier.testTag("workspaceQuantity"),!busy,numeric=true)
            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                MposButton("Отмена",{quantityId=null;model.dismiss()},enabled=!busy,style=ActionStyle.Secondary)
                MposButton("Применить количество",{model.quantity(quantityId!!,quantity,quantityRevision,quantityOwner){quantityId=null}},busy=busy)
            }
        }
        if(clearRevision!=null) MposDialog("Очистить текущий заказ?",{clearRevision=null},!busy) {
            Text("Все позиции будут удалены из текущего заказа")
            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                MposButton("Отмена",{clearRevision=null},enabled=!busy,style=ActionStyle.Secondary)
                MposButton("Очистить заказ",{model.clear(clearRevision!!,clearOwner);clearRevision=null},busy=busy,style=ActionStyle.Danger)
            }
        }
    }
}

@Composable internal fun WorkspaceGrid(s: WorkspaceSnapshot,category: String?,folder: String?,search: String,editing: Boolean,
    photos: ProductPhotoStore,modifier: Modifier,enabled: Boolean,onCategory: (String)->Unit,onFolder: (LayoutItem)->Unit,
    onProduct: (WorkspaceProduct)->Unit,onManage: (LayoutItem)->Unit,availabilityIndex: WorkspaceAvailability? = null,folderColumns: Int? = null,onPlace: ((LayoutItem,Int)->Unit)? = null,folderTileHeight: Int=144,onProductNote: (WorkspaceProduct)->Unit={},layoutSaving: Boolean=false,onMoveIntoFolder: ((LayoutItem,LayoutItem)->Unit)? = null,onEmptyCell: ((Int)->Unit)? = null,cellLimit: Int=LayoutEngine.LAST_SLOT+1,exitLabel: String?=null,onExitFolder: ((LayoutItem)->Unit)?=null) {
    val query=CatalogRules.key(search)
    val products=remember(s.products) {s.products.associateBy {it.id}}
    // Category/folder order is already an immutable snapshot; do not blank the grid between drag updates.
    val projection=if(query.isEmpty()) remember(s.layout,category,folder) {
        s.layout.filter {it.categoryId==category && it.folderId==(folder ?: "")}
    } else {
        val projectionKey=remember(s.products,query,category) {Any()}
        val result by produceState<Pair<Any,List<LayoutItem>>?>(null,projectionKey) {
            value=projectionKey to withContext(Dispatchers.Default) {
                s.products.filter {(category==null || it.categoryId==category) && CatalogRules.key(it.name).contains(query)}.map {LayoutItem("product",it.id,it.categoryId)}
            }
        }
        result?.takeIf {it.first===projectionKey}?.second
    }
    val tiles=projection.orEmpty()
    val gridState=rememberLazyGridState()
    val slots = remember(tiles) { LayoutEngine.positions(tiles) }
    val exitHeight = if (editing && exitLabel != null && onExitFolder != null && tiles.isNotEmpty()) 54.dp else 0.dp
    val dragContext = remember(category, folder, tiles) { Triple(category, folder, tiles) }
    val drag=workspaceDrag(gridState,editing && enabled && !layoutSaving && query.isEmpty() && category!=null && onPlace!=null,
        layoutSaving,s.layoutRevision,dragContext,canStart={it in slots},canDropInto={from,to->
            onMoveIntoFolder != null && slots[from]?.type == "product" && slots[to]?.type == "folder"
        },exitHeight=exitHeight) {move->
        val tile = slots[move.source]
        if (tile != null) {
            if (move.outOfFolder) onExitFolder?.invoke(tile)
            else if (move.intoFolder) slots[move.target]?.let { onMoveIntoFolder?.invoke(tile,it) }
            else onPlace?.invoke(tile,move.target)
        }
    }
    val displayed = remember(slots, drag.preview, drag.folderHover, drag.exitHover) {
        val move = drag.preview
        when {
            move == null || drag.folderHover != null || drag.exitHover -> slots
            move.intoFolder || move.outOfFolder -> slots - move.source
            else -> LayoutEngine.place(slots, move.source, move.target)
        }
    }
    BoxWithConstraints(modifier) {
    val density=LocalDensity.current
    val geometry=LocalWorkspaceGeometry.current
    val tileHeight=if(folder!=null) folderTileHeight.dp else with(density) {
        workspaceRowHeightPx(maxHeight.toPx(),geometry.homeRows,4.dp.toPx(),12.dp.toPx()).toDp()
    }
    @Composable fun render(tile: LayoutItem, tileModifier: Modifier) {
        if(tile.type=="folder") {
            WorkspaceFolderTile(tile,editing,enabled,tileModifier.testTag("workspaceFolder:"+tile.id),{onManage(tile)},{onFolder(tile)})
        } else products[tile.id]?.let { p ->
            MposWorkspaceTile(if(editing) null else ({onProduct(p)}),tileModifier.testTag("workspaceProduct:${p.id}"),enabled,symbol=p.symbol,compact=folder!=null,editing=editing,onLongClick=if(!editing) {{onProductNote(p)}} else null) {
                Text(p.name,style=MaterialTheme.typography.titleSmall.copy(fontSize=if(folder!=null || editing) 13.5.sp else 14.5.sp,lineHeight=if(folder!=null || editing) 16.2.sp else 18.125.sp),maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Spacer(Modifier.weight(1f))
                WorkspaceTileFooter(availabilityIndex,p)
            }
        }
    }
    val dragInset = if (editing) 4.dp else 0.dp
    val columns = folderColumns ?: geometry.columns
    val extent = (slots.keys.maxOrNull() ?: -1) + 1
    val layoutEditing = editing && query.isEmpty() && category != null
    val cellCount = if(layoutEditing && (extent > 0 || onEmptyCell != null)) {
        val rows = ((extent + columns - 1) / columns + 1).coerceAtLeast(if(folder == null) geometry.homeRows else 3)
        (rows * columns).coerceAtMost(cellLimit).coerceAtLeast(extent)
    } else extent
    if (exitHeight > 0.dp) {
        val colors = MaterialTheme.colorScheme
        Surface(Modifier.fillMaxWidth().padding(horizontal=dragInset).height(exitHeight-8.dp),
            color=if(drag.exitHover) colors.primaryContainer else colors.surface,
            shape=MaterialTheme.shapes.large,
            border=androidx.compose.foundation.BorderStroke(1.dp,if(drag.exitHover) colors.primary else colors.outline)) {
            Box(contentAlignment=Alignment.Center) {
                Text(requireNotNull(exitLabel),fontWeight=FontWeight.SemiBold,
                    color=if(drag.exitHover) colors.primary else colors.onSurfaceVariant)
            }
        }
    }
    LazyVerticalGrid(GridCells.Fixed(columns),Modifier.fillMaxSize().padding(top=exitHeight).padding(dragInset).then(drag.modifier).testTag(if(folder==null) "workspaceGrid" else "workspaceFolderGrid"),state=gridState,
        contentPadding=PaddingValues(4.dp - dragInset),horizontalArrangement=Arrangement.spacedBy(if(folder==null)12.dp else 10.dp),verticalArrangement=Arrangement.spacedBy(if(folder==null)12.dp else 10.dp)) {
        if(category==null && query.isEmpty()) {
            items(s.categories,key={"category:${it.id}"}) { c -> MposWorkspaceTile({onCategory(c.id)},Modifier.height(tileHeight).testTag("workspaceCategory:${c.id}"),categoryColor=c.color,symbol=c.symbol) {
                Text(c.name,style=MaterialTheme.typography.titleSmall.copy(fontSize=14.5.sp),maxLines=2)
                Spacer(Modifier.weight(1f));Text("Категория",style=MaterialTheme.typography.bodySmall.copy(fontSize=11.5.sp))
            } }
            if(s.products.any { it.categoryId.isEmpty() }) item { MposWorkspaceTile({onCategory("")},Modifier.testTag("workspaceCategory:")) { Text("Без категории",style=MaterialTheme.typography.titleMedium) } }
            if(s.categories.isEmpty() && s.products.isEmpty()) item(span={GridItemSpan(maxLineSpan)}) { Text("Добавьте товары в каталоге") }
        } else {
            if(folder!=null && tiles.isEmpty()) item(span={GridItemSpan(maxLineSpan)}) {Text("В папке пока нет товаров")}
            items(cellCount, key = { slot -> displayed[slot]?.let { "${it.type}:${it.id}" } ?: "slot:$slot" }) { slot ->
                val tile = displayed[slot]
                val holding = drag.tile != null && (
                    if (drag.folderHover == null && !drag.exitHover) drag.preview?.target == slot else drag.tile.source == slot
                )
                if (tile == null || holding) {
                    val cell = Modifier.fillMaxWidth().height(tileHeight)
                    if (layoutEditing) {
                        WorkspaceEmptyCell(cell, holding, if (holding || drag.tile != null || !enabled || layoutSaving || folder != null) null
                            else onEmptyCell?.let { action -> { action(slot) } })
                    } else Spacer(cell)
                } else {
                    val placement = if(editing) Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null) else Modifier
                    val highlight = if (drag.folderReady && drag.folderHover == slot) {
                        Modifier.border(3.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.large)
                    } else Modifier
                    render(tile, placement.height(tileHeight).then(highlight))
                }
            }
            if(folder==null && tiles.isEmpty() && cellCount==0) item(span={GridItemSpan(maxLineSpan)}) { Text(if(projection==null) "Ищем товары…" else if(query.isEmpty()) "Здесь пока нет товаров" else "Ничего не найдено") }
        }
    }
    drag.tile?.let { held ->
        slots[held.source]?.let { tile ->
            Box(Modifier.fillMaxSize().padding(top=exitHeight).padding(dragInset)) {
                DraggedWorkspaceTile(held, enteringFolder = drag.folderReady || drag.exitHover) { render(tile, Modifier.fillMaxSize()) }
            }
        }
    }
    }
}

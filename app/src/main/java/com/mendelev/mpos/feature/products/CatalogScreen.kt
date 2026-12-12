package com.mendelev.mpos.feature.products

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.data.local.CategoryEntity
import com.mendelev.mpos.data.local.CategoryChannels
import com.mendelev.mpos.domain.catalog.CategoryAppearance
import com.mendelev.mpos.domain.catalog.CatalogRules
import com.mendelev.mpos.domain.catalog.unitLabel
import com.mendelev.mpos.domain.catalog.quantityUnit
import java.util.UUID
import com.mendelev.mpos.scanner.ScannerInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable fun CatalogScreen(model: CatalogViewModel, onSettings: () -> Unit, onGallery: () -> Unit, onWorkspace: () -> Unit = {}, onShift: () -> Unit = {},
    receivingSku: String?=null,onReturnToReceiving: (Boolean)->Unit={}) {
    val state by model.state.collectAsStateWithLifecycle()
    val notice by model.notices.collectAsStateWithLifecycle()
    val administration by com.mendelev.mpos.core.access.Administration.session.state.collectAsStateWithLifecycle()
    val context=LocalContext.current
    LaunchedEffect(model,administration.generation) {model.reopenForms()}
    var photoSession by rememberSaveable(administration.generation) { mutableStateOf<String?>(null) }
    val photoPicker=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val session=photoSession
        photoSession=null
        if(uri!=null && session!=null) model.importPhoto(session) {
            context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Photo stream unavailable")
        }
    }
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    var categories by rememberSaveable(administration.generation) { mutableStateOf(false) }
    var categoryId by rememberSaveable(administration.generation) { mutableStateOf<String?>(null) }
    var categoryMenu by rememberSaveable(administration.generation) {mutableStateOf(true)}
    var categoryOrder by rememberSaveable(administration.generation) {mutableStateOf(true)}
    var categoryName by rememberSaveable(administration.generation) { mutableStateOf("") }
    var categoryColor by rememberSaveable(administration.generation) { mutableStateOf(CategoryAppearance.DEFAULT_COLOR) }
    var categorySymbol by rememberSaveable(administration.generation) { mutableStateOf("") }
    var categoryRevision by rememberSaveable(administration.generation) { mutableStateOf<Long?>(null) }
    var categoryCommand by rememberSaveable(administration.generation) { mutableStateOf("") }
    var nextProduct by rememberSaveable(administration.generation) {mutableStateOf<String?>(null)}
    var confirmDiscard by rememberSaveable(administration.generation) { mutableStateOf(false) }
    var confirmDelete by rememberSaveable(administration.generation) { mutableStateOf(false) }
    var deleteCategory by rememberSaveable(administration.generation) { mutableStateOf(false) }
    val fromReceiving=receivingSku!=null
    var receivingDraftId by rememberSaveable(receivingSku) {mutableStateOf<String?>(null)}
    val receivingDraft=state.draft?.takeIf {
        it.expectedRevision==null && (it.id==receivingDraftId || it.details?.sku==receivingSku)
    }
    LaunchedEffect(receivingSku,receivingDraft?.id) {if(fromReceiving && receivingDraft!=null) receivingDraftId=receivingDraft.id}
    val d=state.draft.takeIf {administration.active && (!fromReceiving || receivingDraft!=null)}
    var startedFromReceiving by rememberSaveable(receivingSku) {mutableStateOf(false)}
    LaunchedEffect(receivingSku,state.loading,state.busy,administration.active) {
        if(receivingSku!=null && administration.active && !state.loading && !state.busy && !startedFromReceiving) {
            startedFromReceiving=true
            if(state.draft==null && !state.hasSavedDraft && !state.fatal) model.edit(scannedSku=receivingSku,requireNew=true)
        }
    }
    fun closeEditor() {
        nextProduct=null
        if(!state.busy) {
            if(d?.dirty==true) confirmDiscard=true
            else if(fromReceiving) {
                if(d!=null) model.discardAndContinue {onReturnToReceiving(false)}
                else onReturnToReceiving(false)
            } else model.discard()
        }
    }
    fun saveReceivingProduct() {
        val candidate=state.draft ?: return
        if(candidate.type!="simple" || candidate.details?.sku!=receivingSku) {
            model.showNotice("Для приёмки нужен простой товар с отсканированным артикулом",isError=true)
            return
        }
        model.saveAndContinue {onReturnToReceiving(true)}
    }
    BackHandler(enabled=state.draft!=null || fromReceiving) { closeEditor() }
    var scannedProductId by rememberSaveable {mutableStateOf<String?>(null)}
    var unknownSku by rememberSaveable(administration.generation) {mutableStateOf<String?>(null)}
    var scanning by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val scanner=remember(context) {ScannerInput.get(context)}
    val canScan=!fromReceiving && d==null && !state.loading && !state.fatal && !state.busy && !categories && unknownSku==null
    val currentCanScan by rememberUpdatedState(canScan)
    val canEdit by rememberUpdatedState(administration.active)
    DisposableEffect(scanner,canScan) {
        val disconnect=if(canScan) scanner.listen {_,sku->
            if(!scanning) {
                scanning=true
                scope.launch {
                    try {
                        val ids=model.productIdsForSku(sku)
                        if(currentCanScan) when(ids.size) {
                            0 -> {scannedProductId=null;unknownSku=sku}
                            1 -> {
                                val id=ids.single()
                                val row=model.state.value.products.firstOrNull {it.product.id==id}
                                if(canEdit && row!=null) model.edit(row)
                                else {search=row?.product?.name.orEmpty();filter=null;scannedProductId=id}
                            }
                            else -> model.showNotice("Артикул совпадает у нескольких товаров",isError=true)
                        }
                    } catch(e: CancellationException) {
                        throw e
                    } catch(_: Exception) {
                        if(currentCanScan) model.showNotice("Не удалось проверить артикул",isError=true)
                    } finally {scanning=false}
                }
            }
        } else null
        onDispose {disconnect?.invoke()}
    }
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        MposAppBar(subtitle="Локальный владелец", navigationEnabled=!state.busy && !fromReceiving) {
            if(d==null && !fromReceiving) {
                MposNavigationAction("Рабочая зона",onWorkspace)
                MposNavigationAction("Смена",onShift)
                if(com.mendelev.mpos.BuildConfig.DEBUG) MposNavigationAction("Компоненты",onGallery)
                MposNavigationAction("Настройки",onSettings)
            }
        }
        if(state.loading) Box(Modifier.fillMaxSize(), contentAlignment=Alignment.Center) { CircularProgressIndicator() }
        else if(state.fatal) Column(Modifier.padding(24.dp), verticalArrangement=Arrangement.spacedBy(16.dp)) {
            MposNotice(state.message ?: "Каталог недоступен", true); MposButton("Повторить", model::retryOpen)
        } else if(d!=null) {
            ProductEditorScreen(model,state,d,{closeEditor()},{confirmDelete=true},onOpenProduct={id->
                nextProduct=id
                if(d.dirty) confirmDiscard=true else model.discardAndContinue {state.products.find {it.product.id==id}?.let {model.edit(it)};nextProduct=null}
            },onSave=if(fromReceiving) ::saveReceivingProduct else model::save) {
                photoSession=d.sessionId;photoPicker.launch("image/*")
            }
        } else if(fromReceiving) {
            Column(Modifier.padding(24.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                if(!state.busy && startedFromReceiving) Text(state.message ?: "Завершите сохранённую карточку товара в разделе «Товары»")
                MposPosControl("Вернуться к приёмке",{onReturnToReceiving(false)},enabled=!state.busy,kind=PosControl.Outline)
            }
        } else {
            CatalogPage(state,search,{search=it;scannedProductId=null},filter,{filter=it;scannedProductId=null},
                administration.active,{categories=true},{model.edit()},{model.edit(it)},scannedProductId=scannedProductId)
        }
    }
    MposTopNotice(notice)
    }
    unknownSku?.let {sku->
        MposWebModal("Товар не найден",{unknownSku=null}) {
            Text("Артикул: $sku")
            if(!administration.active) Text("Для создания товара откройте сессию администратора.")
            MposWebActions({unknownSku=null},"Создать товар",{
                unknownSku=null
                model.edit(scannedSku=sku)
            },saveEnabled=administration.active && !state.busy)
        }
    }
    val siteEnabled = LocalMposTopNavigation.current?.siteEnabled != false
    fun openCategory(c: CategoryEntity?) {
        categoryMenu=state.categoryChannels[c?.id]?.menu ?: true;categoryOrder=state.categoryChannels[c?.id]?.order ?: true
        categoryId=c?.id ?: UUID.randomUUID().toString();categoryRevision=c?.revision;categoryName=c?.name.orEmpty();categoryColor=c?.color ?: CategoryAppearance.DEFAULT_COLOR;categorySymbol=c?.symbol.orEmpty();categoryCommand=UUID.randomUUID().toString();model.dismissMessage()
    }
    if(categories && categoryId==null) CategoryListWindow(state.categories,state.products.groupingBy {it.product.categoryId}.eachCount(),!state.busy,administration.active,state.message.takeIf {state.error},
        {categories=false},{openCategory(null)},::openCategory,{id,direction->model.moveCategory(id,direction)},state.categoryChannels,model::categoryChannel)
    if(administration.active && categoryId!=null && !deleteCategory) MposWebModal(if(categoryRevision==null) "Новая категория" else "Изменить категорию", { categoryId=null }, !state.busy) {
        if(state.error && state.message!=null) MposNotice(state.message!!, true)
        Column(Modifier.heightIn(max=380.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            MposWebField(categoryName,{categoryName=it;categoryCommand=UUID.randomUUID().toString();model.dismissMessage()},"Название категории","categoryName",!state.busy,placeholder="Например, Напитки")
            MposWebField(categorySymbol,{categorySymbol=it;categoryCommand=UUID.randomUUID().toString();model.dismissMessage()},"Обозначение на плитке","categorySymbol",!state.busy)
            Text("Цвет категории",style=MaterialTheme.typography.titleSmall)
            MposColorPicker(CategoryAppearance.palette,categoryColor,{
                categoryColor=it;categoryCommand=UUID.randomUUID().toString();model.dismissMessage()
            },enabled=!state.busy && administration.active)
            if(LocalMposTopNavigation.current?.siteEnabled != false) listOf("Онлайн меню" to "Показывать категорию в меню для просмотра.","Онлайн заказ" to "Разрешить товары категории для онлайн-заказа.").forEach {(title,note)->
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {Text(title,fontWeight=FontWeight.Bold);Text(note,style=MaterialTheme.typography.bodySmall)}
                    val menu=title=="Онлайн меню"
                    Switch(if(menu) categoryMenu else categoryOrder,{if(menu) categoryMenu=it else categoryOrder=it;categoryCommand=UUID.randomUUID().toString()},enabled=!state.busy)
                }
            }
        }
        MposWebActions({categoryId=null;model.dismissMessage()},"Сохранить",{model.categorySave(categoryId!!,categoryRevision,categoryName,categoryCommand,categoryColor,categorySymbol,CategoryChannels(categoryMenu,categoryOrder).takeUnless { !siteEnabled }) {categoryId=null}},!state.busy,tag="categorySave")
        if (categoryRevision != null) {
            Spacer(Modifier.height(10.dp))
            MposPosControl(
                "Удалить категорию", { deleteCategory = true },
                Modifier.fillMaxWidth().testTag("categoryEditorDelete"), !state.busy,
                PosControl.Delete, height = 48.dp, radius = 16.dp, fontSize = 14.5f
            )
        }
    }
    if (administration.active && confirmDiscard) MposWebModal("Сохранить изменения?", { confirmDiscard = false }, !state.busy) {
        Text("В карточке есть несохранённые изменения.")
        Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            MposPosControl("Сохранить изменения", {
                confirmDiscard = false
                if (fromReceiving) saveReceivingProduct()
                else {
                    val target = nextProduct
                    model.saveAndContinue { target?.let { id -> state.products.find { it.product.id == id }?.let { model.edit(it) } } }
                    nextProduct = null
                }
            }, Modifier.fillMaxWidth(), !state.busy, PosControl.Cash, height = 48.dp, radius = 16.dp)
            MposPosControl("Отменить изменения", {
                confirmDiscard = false
                val target = nextProduct
                model.discardAndContinue {
                    if (fromReceiving) onReturnToReceiving(false)
                    else target?.let { id -> state.products.find { it.product.id == id }?.let { model.edit(it) } }
                }
                nextProduct = null
            }, Modifier.fillMaxWidth(), !state.busy, PosControl.Secondary, height = 48.dp, radius = 16.dp)
        }
    }
    if(administration.active && confirmDelete) MposWebModal("Удаление товара",{confirmDelete=false},!state.busy) {
        Text("Удалить «${d?.name.orEmpty()}»?")
        Row(Modifier.fillMaxWidth().padding(top=18.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            MposPosControl("Отмена",{confirmDelete=false},Modifier.weight(1f),!state.busy,PosControl.Secondary)
            MposPosControl("Удалить",{confirmDelete=false;model.deleteProduct()},Modifier.weight(1f),!state.busy,PosControl.Delete)
        }
    }
    if(administration.active && deleteCategory) MposWebModal("Удаление категории",{deleteCategory=false},!state.busy) {
        Text("Удалить «$categoryName»?")
        Row(Modifier.fillMaxWidth().padding(top=18.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            MposPosControl("Отмена",{deleteCategory=false},Modifier.weight(1f),!state.busy,PosControl.Secondary)
            MposPosControl("Удалить",{
                deleteCategory=false
                state.categories.find {it.id==categoryId}?.let {model.categoryDelete(it) {categoryId=null}}
            },Modifier.weight(1f),!state.busy,PosControl.Delete)
        }
    }
}

@Composable fun ComponentGallery(onBack: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var dialog by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement=Arrangement.spacedBy(16.dp)) {
        MposButton("Назад", onBack, style=ActionStyle.Secondary)
        Text("Компоненты M-POS", style=MaterialTheme.typography.titleLarge)
        MposButton("Основная кнопка", {})
        MposButton("Вторичная кнопка", {}, style=ActionStyle.Secondary)
        MposButton("Опасное действие", {}, style=ActionStyle.Danger)
        MposButton("Недоступно", {}, enabled=false)
        MposButton("Сохранение", {}, busy=true)
        MposField(text,{text=it},"Поле ввода")
        MposNotice("Изменения сохранены")
        MposNotice("Пример сообщения об ошибке",true)
        MposButton("Пример окна", {dialog=true})
    }
    if(dialog) MposDialog("Общее окно", {dialog=false}) {
        Text("Одинаковые заголовок, кнопка закрытия и действия во всех разделах.")
        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            MposButton("Отмена",{dialog=false},style=ActionStyle.Secondary)
            MposButton("Подтвердить",{dialog=false})
        }
    }
}

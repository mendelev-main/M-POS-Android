package com.mendelev.mpos.feature.workspace

import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.data.local.WorkspaceSnapshot
import com.mendelev.mpos.data.media.ProductPhotoStore
import com.mendelev.mpos.domain.catalog.CatalogRules
import com.mendelev.mpos.domain.workspace.*

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun WorkspaceHome(s: WorkspaceSnapshot,ui: WorkspaceUi,editing: Boolean,model: WorkspaceViewModel,photos: ProductPhotoStore,
    modifier: Modifier,onCategory: (String)->Unit,onProduct: (WorkspaceProduct)->Unit,onProductNote: (WorkspaceProduct)->Unit={}) {
    var dialog by rememberSaveable {mutableStateOf<String?>(null)}
    var id by rememberSaveable {mutableStateOf("")}
    var revision by rememberSaveable {mutableStateOf(0L)}
    var cell by rememberSaveable { mutableStateOf(0) }
    var folderName by rememberSaveable { mutableStateOf("") }
    var productQuery by rememberSaveable { mutableStateOf("") }
    var openedFolder by rememberSaveable { mutableStateOf<String?>(null) }
    val busy=ui.pending>0
    val state=rememberLazyGridState()
    val tiles=s.home.tiles.associateBy {it.slot}
    val folders = remember(s.home.folders) { s.home.folders.associateBy { it.id } }
    val drag=workspaceDrag(state,editing && !busy,busy,s.homeRevision,s.home,canStart={it in tiles},
        canDropInto={from,to->tiles[from]?.type=="product" && tiles[to]?.type=="folder"}) {move->
        tiles[move.source]?.let { tile ->
            val action = if (move.intoFolder) HomeAction.PutInFolder(tile.id,tiles.getValue(move.target).id)
                else HomeAction.Place(tile.type,tile.id,move.target)
            model.home(action,s.homeRevision)
        }
    }
    val displayed = remember(s.home.tiles, drag.preview, drag.folderHover) {
        val move = drag.preview
        when {
            move == null || drag.folderHover != null -> tiles
            move.intoFolder -> tiles - move.source
            else -> HomeEngine.place(s.home.tiles, move.source, move.target).associateBy { it.slot }
        }
    }
    fun title(tile: HomeTile) = when(tile.type) {
        "category" -> s.categories.find { it.id == tile.id }?.name ?: "Без категории"
        "folder" -> folders[tile.id]?.name ?: "Папка"
        else -> s.products.find { it.id == tile.id }?.name ?: "Недоступен"
    }
    fun manage(tile: HomeTile) {
        id=tile.id;revision=s.homeRevision;folderName=title(tile)
        dialog=if(tile.type=="category") "removeCategory" else "manage"
        model.dismiss()
    }
    Column(modifier,verticalArrangement=Arrangement.spacedBy(10.dp)) {
        BoxWithConstraints(Modifier.weight(1f)) {
            val geometry=LocalWorkspaceGeometry.current
            val columns=geometry.columns
            val density=LocalDensity.current
            val rowHeight=with(density) {workspaceRowHeightPx(maxHeight.toPx(),geometry.homeRows,4.dp.toPx(),12.dp.toPx()).toDp()}
            val last=tiles.keys.maxOrNull() ?: -1
            val count=if(editing) (((last/columns+1)*columns).coerceAtLeast(columns*geometry.homeRows)).coerceAtMost(HomeEngine.MAX_SLOTS) else last+1
            @Composable fun render(tile: HomeTile, tileModifier: Modifier) {
                if (tile.type == "folder") {
                    val folder = folders[tile.id] ?: return
                    val item = LayoutItem("folder",folder.id,"",name=folder.name)
                    WorkspaceFolderTile(item,editing,!busy,tileModifier,{manage(tile)},{ openedFolder=folder.id })
                    return
                }
                val tag=if(tile.type=="category") "workspaceCategory:${tile.id}" else "workspaceHomeProduct:${tile.id}"
                val click: (() -> Unit)? = when {
                    tile.type == "category" -> { { if(editing) manage(tile) else onCategory(tile.id) } }
                    !editing -> { { s.products.find {it.id==tile.id}?.let(onProduct) } }
                    else -> null
                }
                MposWorkspaceTile(click,
                    tileModifier.testTag(tag).semantics {contentDescription=title(tile)},if(editing) !busy else ui.pending<100,
                    categoryColor=if(tile.type=="category") s.categories.find {it.id==tile.id}?.color else null,
                    symbol=if(tile.type=="category") s.categories.find {it.id==tile.id}?.symbol else s.products.find {it.id==tile.id}?.symbol,editing=editing,onLongClick=if(!editing && tile.type=="product") { {s.products.find {it.id==tile.id}?.let(onProductNote)} } else null) {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        Text(title(tile),Modifier.weight(1f),style=MaterialTheme.typography.titleSmall.copy(fontSize=if(editing) 13.5.sp else 14.5.sp),maxLines=2,overflow=TextOverflow.Ellipsis)
                        if (editing && tile.type == "product") MposPosControl("", {
                            model.home(HomeAction.Remove(tile.type,tile.id),s.homeRevision)
                        }, Modifier.width(36.dp).semantics {contentDescription="Убрать товар с рабочей зоны"},
                            !busy, PosControl.Delete, height=32.dp, radius=8.dp, horizontalPadding=0.dp, icon="delete")
                    }
                    Spacer(Modifier.weight(1f))
                    if(!editing && tile.type=="category") Text("Категория",style=MaterialTheme.typography.bodySmall.copy(fontSize=11.5.sp,fontWeight=FontWeight.SemiBold))
                    else if(!editing) s.products.find {it.id==tile.id}?.let {p->WorkspaceTileFooter(ui.availability,p)}
                }
            }
            val dragInset = if (editing) 4.dp else 0.dp
            LazyVerticalGrid(GridCells.Fixed(columns),Modifier.fillMaxSize().padding(dragInset).testTag("workspaceGrid").then(drag.modifier),state=state,contentPadding=PaddingValues(4.dp - dragInset),
                horizontalArrangement=Arrangement.spacedBy(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                items(count,key={ index -> displayed[index]?.let { "${it.type}:${it.id}" } ?: "slot:$index" }) {index->
                    val tile = displayed[index]
                    val holding = drag.tile != null && if (drag.folderHover == null) drag.preview?.target == index else drag.tile.source == index
                    if(tile==null || holding) {
                        if(editing) WorkspaceEmptyCell(Modifier.fillMaxWidth().height(rowHeight).testTag("homeSlot:$index"),holding,
                            if (holding || busy || drag.tile != null) null else {{
                                cell=index;revision=s.homeRevision;dialog="choose";model.dismiss()
                            }})
                        else Spacer(Modifier.height(rowHeight))
                    } else {
                        val placement=if(editing) Modifier.animateItem(fadeInSpec=null,fadeOutSpec=null) else Modifier
                        val highlight=if(drag.folderReady && drag.folderHover==index)
                            Modifier.border(3.dp,MaterialTheme.colorScheme.primary,MaterialTheme.shapes.large) else Modifier
                        render(tile,placement.height(rowHeight).then(highlight))
                    }
                }
            }
            drag.tile?.let { held ->
                tiles[held.source]?.let { tile ->
                    Box(Modifier.fillMaxSize().padding(dragInset)) {
                        DraggedWorkspaceTile(held, enteringFolder=drag.folderReady) { render(tile, Modifier.fillMaxSize()) }
                    }
                }
            }
            if(!editing && tiles.isEmpty()) Text("Нет плиток. Добавьте их в режиме раскладки")
        }
    }

    openedFolder?.let { folders[it] }?.let { folder ->
        val item = LayoutItem("folder",folder.id,"",name=folder.name)
        val extent = (folder.tiles.maxOfOrNull { it.slot } ?: -1) + 1
        val folderLayout = remember(folder) {
            folder.tiles.map { LayoutItem("product",it.id,"",folderId=folder.id,slot=it.slot) }
        }
        WorkspaceFolderWindow(item,extent,busy,editing,true,{openedFolder=null}) { columns, rowHeight, gridHeight ->
            if(ui.message!=null) MposNotice(ui.message!!,true)
            WorkspaceGrid(s.copy(layout=folderLayout,layoutRevision=s.homeRevision),"",folder.id,"",editing,photos,
                Modifier.heightIn(max=gridHeight.dp),!busy,{},{},onProduct,{},
                availabilityIndex=ui.availability,folderColumns=columns,folderTileHeight=rowHeight,onProductNote=onProductNote,
                layoutSaving=busy,cellLimit=HomeEngine.MAX_SLOTS,exitLabel="Вернуть на рабочую зону",
                onExitFolder={tile->model.home(HomeAction.TakeOutOfFolder(tile.id,folder.id),s.homeRevision)},onPlace={tile,destination->
                    model.home(HomeAction.PlaceInFolder(tile.id,folder.id,destination),s.homeRevision)
                })
        }

    }

    if(editing && dialog!=null) MposDialog(when(dialog) {
        "choose" -> "Добавить в ячейку"
        "category" -> "Выбрать категорию"
        "product" -> "Выбрать товар"
        "folder" -> "Создать папку"
        "remove" -> "Удалить папку?"
        "removeCategory" -> title(HomeTile("category",id,0))
        else -> "Настройки папки"
    },{dialog=null;model.dismiss()},!busy) {
        if(ui.message!=null) MposNotice(ui.message!!,true)
        when(dialog) {
            "choose" -> {
                MposButton("Поместить категорию",{dialog="category"},Modifier.fillMaxWidth(),style=ActionStyle.Outline)
                MposButton("Поместить товар",{productQuery="";dialog="product"},Modifier.fillMaxWidth(),style=ActionStyle.Outline)
                MposButton("Создать папку",{id=java.util.UUID.randomUUID().toString();folderName="";dialog="folder"},
                    Modifier.fillMaxWidth(),style=ActionStyle.Outline)
            }
            "category","product" -> {
                val entries = if (dialog == "category") {
                    s.categories.map { it.id to it.name } + listOfNotNull(("" to "Без категории").takeIf { s.products.any { p -> p.categoryId.isEmpty() } })
                } else {
                    val query = CatalogRules.key(productQuery)
                    val indexed = remember(s.products) {
                        s.products.map { it to (CatalogRules.key(it.name) to CatalogRules.key(it.sku)) }
                    }
                    remember(indexed,query) {
                        indexed.filter { (_, keys) -> query in keys.first || query in keys.second }
                            .map { (product,_) -> product.id to product.name }
                    }
                }
                val tileType = requireNotNull(dialog)
                if (tileType == "product") MposField(productQuery,{productQuery=it},"Название или артикул",
                    Modifier.testTag("homeProductSearch"),enabled=!busy)
                LazyColumn(Modifier.weight(1f,fill=false).heightIn(max=400.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    if (entries.isEmpty()) item { Text(if(tileType=="product" && productQuery.isNotBlank()) "Товары не найдены" else "Нет доступных позиций") }
                    items(entries,key={it.first}) { (entryId,name) ->
                        val exists=s.home.tiles.any {it.type==tileType && it.id==entryId}
                        MposButton(name,{model.home(HomeAction.AddAt(tileType,entryId,cell),revision) {dialog=null}},
                            enabled=!busy && !exists,style=ActionStyle.Secondary,
                            modifier=Modifier.fillMaxWidth().testTag("homeChoice:$tileType:$entryId"))
                    }
                }
            }
            "folder" -> {
                MposField(folderName,{folderName=it},"Название папки",enabled=!busy)
                MposButton("Создать",{model.home(HomeAction.CreateFolder(id,folderName,cell),revision) {dialog=null}},
                    Modifier.fillMaxWidth(),enabled=!busy && folderName.isNotBlank())
            }
            "removeCategory" -> {
                MposButton("Удалить", {model.home(HomeAction.Remove("category",id),revision) {dialog=null}},
                    Modifier.fillMaxWidth(),enabled=!busy,style=ActionStyle.Danger)
            }
            "manage" -> {
                MposField(folderName,{folderName=it},"Название папки",enabled=!busy)
                MposButton("Сохранить название",{
                    model.home(HomeAction.RenameFolder(id,folderName),revision) {dialog=null}
                },enabled=!busy && folderName.isNotBlank(),style=ActionStyle.Outline)
                MposButton("Удалить папку",{dialog="remove"},enabled=!busy,style=ActionStyle.Danger)
            }
            "remove"->{
                Text("Товары и категории останутся в каталоге")
                MposButton("Удалить папку",{model.home(HomeAction.Remove("folder",id),revision) {dialog=null}},enabled=!busy,style=ActionStyle.Danger)
            }
        }
    }
}

@Composable internal fun WorkspaceEmptyCell(modifier: Modifier, holding: Boolean, onAdd: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val border = BorderStroke(if (holding) 2.dp else 1.dp, if (holding) colors.primary else colors.outline.copy(alpha=.45f))
    if (onAdd == null) {
        Surface(modifier, shape=MaterialTheme.shapes.large, color=androidx.compose.ui.graphics.Color.Transparent, border=border) {}
    } else {
        Surface(onClick=onAdd,modifier=modifier.semantics {contentDescription="Добавить в ячейку"},
            shape=MaterialTheme.shapes.large,color=androidx.compose.ui.graphics.Color.Transparent,border=border) {
            Box(contentAlignment=androidx.compose.ui.Alignment.Center) {
                MposPosIcon("add",Modifier.size(20.dp),tint=colors.primary)
            }
        }
    }
}

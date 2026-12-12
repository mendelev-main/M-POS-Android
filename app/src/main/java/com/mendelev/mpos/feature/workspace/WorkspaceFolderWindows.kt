package com.mendelev.mpos.feature.workspace

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.domain.workspace.*

@Composable internal fun WorkspaceFolderEditor(id: String,item: LayoutItem?,busy: Boolean,error: String?,
    onClose: ()->Unit,onSave: (String,FolderAppearance)->Unit,onDelete: ()->Unit) {
    var name by rememberSaveable(id) {mutableStateOf(item?.name.orEmpty())}
    var color by rememberSaveable(id) {mutableStateOf(item?.appearance?.color.orEmpty())}
    var columns by rememberSaveable(id) {mutableIntStateOf(item?.appearance?.columns ?: 0)}
    var height by rememberSaveable(id) {mutableIntStateOf(item?.appearance?.tileHeight ?: 144)}
    var deleting by rememberSaveable(id) {mutableStateOf(false)}
    MposWebModal(if(deleting)"Удалить папку?" else if(item==null)"Новая папка" else "Изменить папку",onClose,!busy,wide=true) {
        error?.let {Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)}
        if(deleting) {
            Text("Товары вернутся в корень категории.")
            Row(Modifier.fillMaxWidth().padding(top=20.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                MposPosControl("Отмена",{deleting=false},Modifier.weight(1f),!busy,PosControl.Secondary,height=48.dp,radius=16.dp)
                MposPosControl("Удалить",onDelete,Modifier.weight(1f),!busy,PosControl.Delete,height=48.dp,radius=16.dp,icon="delete")
            }
        } else {
            Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                MposWebField(name,{name=it},"Название","workspaceFolderName",!busy)
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("Цвет",Modifier.weight(1f),fontWeight=FontWeight.Bold)
                    MposPosControl("Без цвета",{color=""},enabled=!busy,
                        kind=if(color.isEmpty()) PosControl.Cash else PosControl.Secondary,height=36.dp,radius=10.dp)
                }
                val palette = listOf("#FF5B61","#FF9C32","#F4D330","#25C77A","#428AF5","#A45BF3")
                val currentColor = item?.appearance?.color.orEmpty()
                MposColorPicker(palette + listOfNotNull(currentColor.takeIf { it.isNotBlank() && it !in palette }),
                    color,{color=it},enabled=!busy,colorDescription="Цвет папки")
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    @Composable fun columnControls(modifier: Modifier) {
                        Column(modifier,verticalArrangement=Arrangement.spacedBy(6.dp)) {
                            Text("Колонки",fontWeight=FontWeight.Bold)
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                                (0..4).forEach {n->MposPosControl(if(n==0)"Авто" else n.toString(),
                                    {columns=n},Modifier.weight(if(n==0)1.55f else 1f).testTag("folderColumns:$n"),
                                    !busy,if(columns==n)PosControl.Cash else PosControl.Secondary,
                                    height=40.dp,radius=10.dp,fontSize=12f,horizontalPadding=0.dp)}
                            }
                        }
                    }
                    @Composable fun sizeControls(modifier: Modifier) {
                        Column(modifier,verticalArrangement=Arrangement.spacedBy(6.dp)) {
                            Text("Размер плиток",fontWeight=FontWeight.Bold)
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                                listOf(120 to "Мелкие",144 to "Средние",168 to "Крупные").forEach {(value,label)->
                                    MposPosControl(label,{height=value},Modifier.weight(1f).testTag("folderHeight:$value"),!busy,
                                        if(height==value)PosControl.Cash else PosControl.Secondary,
                                        height=40.dp,radius=10.dp,fontSize=12f,horizontalPadding=0.dp)
                                }
                            }
                        }
                    }
                    if(maxWidth >= 470.dp) Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        columnControls(Modifier.weight(1f))
                        sizeControls(Modifier.weight(1f))
                    } else Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        columnControls(Modifier.fillMaxWidth())
                        sizeControls(Modifier.fillMaxWidth())
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top=4.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    if(item!=null) MposPosControl("",{deleting=true},Modifier.width(48.dp)
                        .semantics {contentDescription="Удалить папку"},!busy,PosControl.Delete,height=48.dp,radius=16.dp,
                        horizontalPadding=0.dp,icon="delete")
                    MposPosControl("Отмена",onClose,Modifier.weight(1f),!busy,PosControl.Secondary,height=48.dp,radius=16.dp)
                    MposPosControl("Сохранить",{onSave(name,FolderAppearance(color,item?.appearance?.symbol.orEmpty(),columns,height))},
                        Modifier.weight(1f).testTag("workspaceFolderSave"),!busy,PosControl.Cash,height=48.dp,radius=16.dp)
                }
            }
        }
    }
}

/** Source folder window: widths280/448/660/872, padding18, header44, grid gap10, up to three visible rows. */
@Composable internal fun WorkspaceFolderWindow(item: LayoutItem,extent: Int,busy: Boolean,editing: Boolean,positioned: Boolean,
    onClose: ()->Unit,content: @Composable (Int,Int,Int)->Unit) {
    val config=LocalConfiguration.current
    val columns=item.appearance.columns.takeIf { it != 0 } ?: if (editing || positioned) 4 else extent.coerceIn(1,4)
    val rowHeight=item.appearance.tileHeight.coerceAtMost(((config.screenHeightDp-176)/3).coerceAtLeast(120))
    val rows=if(editing) 3 else ((extent+columns-1)/columns).coerceAtLeast(1)
    val gridHeight=(rows*rowHeight+(rows-1)*10+8).coerceAtMost(rowHeight*3+28).coerceAtMost((config.screenHeightDp-180).coerceAtLeast(120))
    Dialog({if(!busy)onClose()},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        MposDialogStatusBar()
        Surface(Modifier.dismissKeyboardOnBackgroundTap().padding(20.dp).widthIn(max=listOf(280,448,660,872)[columns-1].dp).fillMaxWidth()
            .heightIn(max=(config.screenHeightDp-40).dp).testTag("workspaceFolderWindow"),shape=RoundedCornerShape(22.dp),color=MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(18.dp)) {
                Row(Modifier.fillMaxWidth().padding(bottom=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text(item.name,Modifier.weight(1f),fontSize=20.sp,lineHeight=24.sp,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
                    MposCloseButton(onClose,!busy,Modifier.testTag("workspaceFolderClose"),description="Закрыть папку")
                }
                content(columns,rowHeight,gridHeight)
            }
        }
    }
}


/** In layout mode a tap edits the folder; the explicit top-right action opens its editable contents. */
@Composable internal fun WorkspaceFolderTile(item: LayoutItem,editing: Boolean,enabled: Boolean,
    modifier: Modifier=Modifier,onManage: ()->Unit,onOpen: ()->Unit) {
    MposWorkspaceTile(onOpen,modifier,enabled,
        categoryColor=item.appearance.color.takeIf {it.isNotBlank()},symbol=item.appearance.symbol,editing=editing) {
        Box(Modifier.fillMaxSize()) {
            Text(item.name,Modifier.align(Alignment.Center).padding(top=if(editing)20.dp else 0.dp),
                fontSize=19.sp,lineHeight=22.8.sp,fontWeight=FontWeight.ExtraBold,
                textAlign=androidx.compose.ui.text.style.TextAlign.Center,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(editing) MposPosControl("",onManage,Modifier.align(Alignment.TopEnd).width(40.dp)
                .testTag("workspaceFolderSettings:"+item.id).semantics {contentDescription="Настройки папки ${item.name}"},
                enabled,PosControl.Secondary,height=36.dp,radius=10.dp,horizontalPadding=0.dp,icon="settings")
        }
    }
}

package com.mendelev.mpos.feature.inventory

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.domain.catalog.CatalogRules
import com.mendelev.mpos.domain.catalog.unitLabel
import com.mendelev.mpos.domain.warehouse.InventorySchedule
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Same 20dp cards, 18dp insets and outlined 14dp actions as the cash-shift overview. */
@Composable internal fun InventorySettingsPanel(ui: InventoryUi,model: InventoryViewModel,onStart: ()->Unit,modifier: Modifier=Modifier) {
    val snapshot=ui.snapshot ?: return
    val form=ui.form ?: snapshot.document.config
    val colors=MaterialTheme.colorScheme
    val softGreen=if(isMposDarkTheme()) Color(0xFF233E34) else Color(0xFFE3F3EB)
    val green=if(isMposDarkTheme()) Color(0xFF8FE0BE) else Color(0xFF167451)
    val admin by com.mendelev.mpos.core.access.Administration.session.state.collectAsStateWithLifecycle()
    val writingConfig=ui.pending && ui.autosaving && ui.configurationSaving && (ui.unresolved==null || ui.unresolved.action is com.mendelev.mpos.domain.warehouse.InventoryAction.Configure)
    val editable=admin.active && !ui.blocked && (ui.unresolved==null || writingConfig) && (!ui.pending || writingConfig)
    var query by rememberSaveable {mutableStateOf("")}
    var category by rememberSaveable {mutableStateOf<String?>(null)}
    Column(modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(18.dp)) {
        InventoryCard {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(18.dp),verticalAlignment=Alignment.CenterVertically) {
                Text("Периодичность",Modifier.weight(1f),fontSize=16.sp,fontWeight=FontWeight.Bold)
                val next=InventorySchedule.describe(form,LocalDate.parse(snapshot.today)).next
                Text(if(form.frequency=="weekly") "Текущий график: неделя" else if(next==null) "Товары не выбраны" else "Следующая: ${next.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))}",fontSize=13.sp,color=colors.onSurfaceVariant)
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                listOf("monthly" to "Месяц","quarterly" to "Квартал","yearly" to "Год").forEach {(key,label)->
                    Surface(onClick={model.configure {it.copy(frequency=key)}},enabled=editable,
                        modifier=Modifier.weight(1f).height(46.dp).testTag("inventoryFrequency:$key"),shape=RoundedCornerShape(14.dp),
                        color=if(form.frequency==key) softGreen else colors.background,
                        contentColor=if(form.frequency==key) green else colors.onSurface,
                        border=BorderStroke(1.dp,if(form.frequency==key) green.copy(alpha=.5f) else colors.outline)) {
                        Box(contentAlignment=Alignment.Center) {Text(label,fontSize=14.sp,fontWeight=FontWeight.SemiBold)}
                    }
                }
            }
            MposPosControl(if(snapshot.document.draft==null) "Внеплановая инвентаризация" else "Продолжить инвентаризацию",
                onStart,Modifier.fillMaxWidth().testTag("inventoryStart"),editable && (snapshot.document.draft!=null || form.productIds.isNotEmpty()),PosControl.Warning,height=48.dp,radius=14.dp,retainingAppearance=true,singleLine=true)
        }
        InventoryCard(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text("Товары для инвентаризации",Modifier.weight(1f),fontSize=16.sp,fontWeight=FontWeight.Bold)
                Text("Выбрано: ${form.productIds.size}",fontSize=13.sp,color=green,fontWeight=FontWeight.SemiBold)
            }
            MposField(query,{query=it},"Поиск товара",Modifier.fillMaxWidth().testTag("inventorySearch"))
            val categories=remember(snapshot.products) {snapshot.products.map {it.category}.distinct().sorted()}
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                (listOf<String?>(null)+categories).forEach {name->
                    MposPosControl(name?.ifBlank {"Без категории"} ?: "Все",{category=name},kind=if(category==name) PosControl.Cash else PosControl.Outline,
                        height=38.dp,radius=14.dp,fontSize=13f,retainingAppearance=true,singleLine=true)
                }
            }
            val rows=remember(snapshot.products,category,query) {
                snapshot.products.filter {(category==null || it.category==category) && CatalogRules.key(it.name).contains(CatalogRules.key(query))}
                    .sortedWith(compareBy({CatalogRules.key(it.category)},{CatalogRules.key(it.name)}))
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("inventorySettingsList"),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if(rows.isEmpty()) item {Text("Товары не найдены",fontSize=14.sp,color=colors.onSurfaceVariant)}
                rows.groupBy {it.category}.forEach {(name,products)->
                    item(key="category:$name") {Text(name.ifBlank {"Без категории"},Modifier.padding(top=8.dp,bottom=4.dp),fontSize=14.sp,fontWeight=FontWeight.Bold)}
                    items(products,key={"product:${it.id}"}) {product->
                        val selected=product.id in form.productIds
                        val toggle: ()->Unit={model.configure {it.copy(productIds=if(product.id in it.productIds) it.productIds-product.id else it.productIds+product.id)}}
                        Surface(onClick=toggle,enabled=editable,modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(13.dp),
                            color=if(selected) softGreen else colors.background,
                            border=BorderStroke(1.dp,if(selected) green.copy(alpha=.45f) else colors.outline)) {
                            Row(Modifier.padding(horizontal=10.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                                Checkbox(selected,{toggle()},enabled=editable,modifier=Modifier.testTag("inventoryProduct:${product.id}"),colors=CheckboxDefaults.colors(checkedColor=green))
                                Text(product.name,Modifier.weight(1f),fontSize=14.sp,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
                                Text("${product.stock} ${unitLabel(product.unit)}",fontSize=13.sp,color=colors.onSurfaceVariant)
                            }
                        }
                    }
                }
                val unavailable=form.productIds-snapshot.products.map {it.id}.toSet()
                items(unavailable.sorted(),key={"unavailable:$it"}) {id->
                    Surface(onClick={model.configure {it.copy(productIds=it.productIds-id)}},enabled=editable,shape=RoundedCornerShape(13.dp),
                        border=BorderStroke(1.dp,colors.outline),color=colors.background,modifier=Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(10.dp),verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(true,{model.configure {it.copy(productIds=it.productIds-id)}},enabled=editable)
                            Text("Недоступный товар",fontSize=14.sp,color=colors.error)
                        }
                    }
                }
            }
        }
    }
}

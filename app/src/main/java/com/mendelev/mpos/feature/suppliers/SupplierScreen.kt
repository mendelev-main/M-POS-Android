package com.mendelev.mpos.feature.suppliers

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.domain.catalog.CatalogRules

/** Pinned suppliers.js modal: name + searchable checklist of simple products. */
@Composable fun SupplierScreen(model: SupplierViewModel,embedded: Boolean=false,onBack: ()->Unit) {
    val administration by com.mendelev.mpos.core.access.Administration.session.state.collectAsStateWithLifecycle()
    val ui by model.state.collectAsStateWithLifecycle()
    val locked=ui.pending || ui.unresolved!=null
    val form=ui.form
    var query by rememberSaveable(form?.id) {mutableStateOf("")}
    LaunchedEffect(model,administration.generation) {model.refresh()}
    val close={if(form?.discarding==true) model.change {it.copy(discarding=false)} else if(form?.deleting==true) model.change {it.copy(deleting=false)} else model.dismiss()}
    BackHandler {if(!locked) {if(form!=null) close() else onBack()}}
    val notice by model.notices.collectAsStateWithLifecycle()
    if(!embedded) Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().semantics {testTagsAsResourceId=true}) {
            MposAppBar("Поставщики",navigationEnabled=!locked && form==null) {}
            Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    MposButton("Настройки",onBack,enabled=!locked,style=ActionStyle.Secondary)
                    Text("Поставщики",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                    MposButton("Новый поставщик",{model.edit()},enabled=!locked && !ui.blocked && ui.canEdit,modifier=Modifier.testTag("supplierNew"))
                }
                if(ui.message!=null && form==null) MposNotice(ui.message!!,ui.blocked)
                if(ui.unresolved!=null && form==null) MposButton("Проверить результат",model::retry,enabled=!ui.pending,modifier=Modifier.testTag("supplierRetry"))
                if(ui.blocked && ui.unresolved==null) MposButton("Повторить чтение",model::refresh,enabled=!ui.pending)
                if(ui.pending) LinearProgressIndicator(Modifier.fillMaxWidth())
                LazyColumn(Modifier.weight(1f).testTag("supplierList"),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    items(ui.snapshot?.suppliers.orEmpty(),key={it.id}) {s->
                        Surface(onClick={model.edit(s.id)},enabled=!locked && !ui.blocked && ui.canEdit,shape=MaterialTheme.shapes.large,modifier=Modifier.fillMaxWidth().testTag("supplier:${s.id}")) {
                            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                Text(s.name,style=MaterialTheme.typography.titleMedium)
                                Text("Товаров: ${s.productIds.size}",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if(!ui.pending && !ui.blocked && ui.canEdit && ui.snapshot?.suppliers?.isEmpty()==true) item {Text("Поставщиков пока нет")}
                }
            }
        }
        MposTopNotice(notice)
    }
    if(embedded && form==null && ui.blocked && !ui.pending) MposDialog("Поставщики",onBack) {
        MposNotice(ui.message ?: "Не удалось прочитать поставщиков",true)
        MposButton("Повторить чтение",model::refresh)
    }
    if (form != null) {
        val title = when {
            form.discarding -> "Сохранить изменения?"
            form.deleting -> "Удалить поставщика?"
            form.revision == null -> "Новый поставщик"
            else -> "Редактировать поставщика"
        }
        MposDialog(title, close, !locked, maxWidth = 700.dp) {
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ui.message?.let { MposNotice(it, true) }
                when {
                    form.discarding -> {
                        Text("В карточке поставщика есть несохранённые изменения.")
                        SupplierAction("Сохранить изменения", {
                            model.change { it.copy(discarding = false) }
                            model.save()
                        }, Modifier.fillMaxWidth(), !locked, PosControl.Cash)
                        SupplierAction("Отменить изменения", model::discard, Modifier.fillMaxWidth(), !locked)
                    }
                    form.deleting -> {
                        Text("Поставщик «${form.name}» будет убран из списка. Товары и остатки останутся без изменений.")
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SupplierAction("Отмена", { model.change { it.copy(deleting = false) } },
                                Modifier.weight(1f), !locked)
                            SupplierAction("Удалить", model::save,
                                Modifier.weight(1f).testTag("supplierDeleteConfirm"), !locked, PosControl.Delete)
                        }
                    }
                    else -> {
                        MposWebField(form.name, { value -> model.change { it.copy(name = value) } },
                            "Название поставщика", "supplierName", !locked, placeholder = "Например, ООО Поставщик")
                        Text("Товары поставщика", style = MaterialTheme.typography.titleMedium)
                        MposWebField(query, { query = it }, "", "supplierSearch", !locked, placeholder = "Поиск товара или категории")
                        val products = ui.snapshot?.products.orEmpty().filter {
                            CatalogRules.key(it.name + " " + it.category).contains(CatalogRules.key(query))
                        }.sortedWith(compareBy(java.text.Collator.getInstance(java.util.Locale.forLanguageTag("ru"))) { it.name })
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(products, key = { it.id }) { product ->
                                val checked = product.id in form.productIds
                                SupplierProductRow(product.name, product.category, checked, !locked,
                                    Modifier.testTag("supplierProduct:${product.id}")) { selected ->
                                    model.change {
                                        it.copy(productIds = if (selected) it.productIds + product.id else it.productIds - product.id)
                                    }
                                }
                            }
                            if (products.isEmpty()) item {
                                Text(if (ui.snapshot?.products?.isEmpty() == true) "Сначала создайте простые товары" else "Товары не найдены")
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SupplierAction("Отмена", model::dismiss, Modifier.weight(1f), !locked)
                            SupplierAction("Сохранить", model::save, Modifier.weight(1f).testTag("supplierSave"), !locked, PosControl.Cash)
                            if (form.revision != null && administration.active) {
                                SupplierAction("Удалить", { model.change { it.copy(deleting = true) } },
                                    Modifier.weight(1f).testTag("supplierDelete"), !locked, PosControl.Delete)
                            }
                        }
                    }
                }
                if (ui.unresolved != null)
                    MposButton("Проверить результат", model::retry, enabled = !ui.pending, modifier = Modifier.testTag("supplierRetry"))
            }
        }
    }
}

@Composable
private fun SupplierProductRow(name: String, category: String, checked: Boolean, enabled: Boolean,
    modifier: Modifier, onCheckedChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (checked) colors.primary else colors.outline),
        color = if (checked) colors.primaryContainer else colors.surface
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp)
                .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked, onCheckedChange = null, enabled = enabled)
            Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(category.ifBlank { "Без категории" }, Modifier.widthIn(max = 128.dp),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SupplierAction(label: String, onClick: () -> Unit, modifier: Modifier, enabled: Boolean,
    kind: PosControl = PosControl.Outline) {
    MposPosControl(label, onClick, modifier, enabled, kind, height = 48.dp, radius = 16.dp, horizontalPadding = 8.dp)
}

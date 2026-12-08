package com.mendelev.mpos.feature.workspace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.data.local.WorkspaceSnapshot
import com.mendelev.mpos.domain.catalog.CatalogRules
import com.mendelev.mpos.domain.catalog.WeightSale
import com.mendelev.mpos.domain.catalog.unitLabel
import com.mendelev.mpos.domain.sale.*
import com.mendelev.mpos.domain.shift.ShiftRules
import com.mendelev.mpos.domain.workspace.*
import java.math.BigDecimal
import java.util.UUID

@Composable internal fun CartPartitionWindow(snapshot:WorkspaceSnapshot,ui:WorkspaceUi,model:WorkspaceViewModel,onClose:()->Unit) {
    val source=remember {snapshot}
    val sourceLines=remember(source) {source.cart.lines.associateBy {it.id}}
    val sourceQuantities=remember(source) {sourceLines.mapValues {it.value.quantity.toBigDecimal()}}
    val newSession=remember {UUID.randomUUID().toString()}
    var label by remember {mutableStateOf(OrderRules.uniqueLabel("Отдельный чек",source.parked.map {it.cart.details.label}+source.cart.details.label))}
    var moved by remember {mutableStateOf(emptyMap<String,String>())}
    // A retry of the same visible intent uses the same command identity.
    val movedQuantities=remember(moved) {moved.mapValues {it.value.toBigDecimal()}}
    val command=remember(moved,label) {UUID.randomUUID().toString()}
    var choice by remember {mutableStateOf<Pair<String,Boolean>?>(null)}
    var quantity by remember {mutableStateOf("")}
    var quantityError by remember {mutableStateOf<String?>(null)}
    val busy=ui.pending>0
    val stale=snapshot.cart.sessionId!=source.cart.sessionId || snapshot.cartRevision!=source.cartRevision
    val result=remember(moved) {runCatching {CartPartitionRules.divide(source.cart,moved,newSession,"",source.sourceDiscounts,source.sourceDelivery,requireBoth=false)}}
    val divided=result.getOrNull()
    fun quote(cart:CurrentCart):SaleQuote?=if(cart.lines.isEmpty()) null else runCatching {
        SaleMoney.quote(cart.lines.map {SaleLineInput(it.id,it.unitPrice,it.quantity,it.discount)})
    }.getOrNull()
    val leftQuote=remember(divided) {divided?.current?.let(::quote)};val rightQuote=remember(divided) {divided?.moved?.let(::quote)}
    val fee=source.sourceDelivery?.fee ?: 0L
    val leftTotal=if(divided?.current?.lines?.isEmpty()==true) fee else leftQuote?.total?.let {runCatching {Math.addExact(it,fee)}.getOrNull()}
    val rightTotal=if(divided?.moved?.lines?.isEmpty()==true) 0L else rightQuote?.total
    val original=remember(source) {runCatching {Math.addExact(SaleMoney.quote(source.cart.lines.map {SaleLineInput(it.id,it.unitPrice,it.quantity,source.sourceDiscounts[it.id])}).total,fee)}.getOrNull()}
    val roundedTotal=runCatching {Math.addExact(requireNotNull(leftTotal),requireNotNull(rightTotal))}.getOrNull()
    val canSave=!busy && !stale && label.isNotBlank() && divided?.current?.lines?.isNotEmpty()==true && divided.moved.lines.isNotEmpty() && leftQuote!=null && rightQuote!=null && leftTotal!=null && rightTotal!=null
    fun available(id:String,toRight:Boolean):BigDecimal {
        val originalQty=sourceQuantities.getValue(id)
        val selected=movedQuantities[id] ?: BigDecimal.ZERO
        return if(toRight) originalQty-selected else selected
    }
    fun move(id:String,toRight:Boolean,amount:BigDecimal) {
        val maximum=available(id,toRight)
        require(amount.signum()>0 && amount<=maximum) {"Укажите количество от 0 до ${CatalogRules.canonical(maximum)}"}
        val old=movedQuantities[id] ?: BigDecimal.ZERO
        val next=if(toRight) old+amount else old-amount
        moved=if(next.signum()==0) moved-id else moved+(id to CatalogRules.canonical(next))
        model.dismiss()
    }
    fun choose(id:String,toRight:Boolean) {
        val maximum=available(id,toRight)
        val line=sourceLines.getValue(id)
        if(maximum.compareTo(BigDecimal.ONE)==0 && line.unit=="piece") move(id,toRight,maximum)
        else {choice=id to toRight;quantity=if(line.soldByWeight) WeightSale.grams(maximum.toPlainString()) else CatalogRules.canonical(maximum);quantityError=null}
    }
    val height=(LocalConfiguration.current.screenHeightDp.dp-190.dp).coerceIn(300.dp,650.dp)
    MposDialog("Разделить чек",onClose,closable=!busy,maxWidth=1160.dp,contentPadding=24.dp,spacing=16.dp) {
        Column(Modifier.fillMaxWidth().height(height),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth().weight(1f),horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                @Composable fun panel(right:Boolean) {
                    val lines=remember(moved,right) {source.cart.lines.mapNotNull {line->val q=available(line.id,!right);if(q.signum()>0) line.copy(quantity=CatalogRules.canonical(q)) else null}}
                    Surface(Modifier.weight(1f).fillMaxHeight(),shape=RoundedCornerShape(16.dp),color=MaterialTheme.colorScheme.background,border=BorderStroke(1.dp,MaterialTheme.colorScheme.outline)) {
                        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                            Text(if(right) "Новый чек" else "Текущий чек",fontSize=17.sp,fontWeight=FontWeight.Bold)
                            if(right) MposField(label,{label=it.take(80);model.dismiss()},"Название нового чека",Modifier.fillMaxWidth(),enabled=!busy)
                            else Box(Modifier.fillMaxWidth().heightIn(min=64.dp),contentAlignment=Alignment.CenterStart) {
                                Text(source.cart.details.label.ifBlank {"Без подписи"},fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                                if(lines.isEmpty()) item {Box(Modifier.fillMaxWidth().padding(vertical=36.dp),contentAlignment=Alignment.Center) {Text(if(right) "Выберите позиции слева" else "Перенесены все позиции",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)}}
                                items(lines,key={it.id}) {line->
                                    Surface(onClick={choose(line.id,!right)},enabled=!busy && !stale,shape=RoundedCornerShape(14.dp),color=MaterialTheme.colorScheme.surface,border=BorderStroke(1.dp,MaterialTheme.colorScheme.outline)) {
                                        Row(Modifier.fillMaxWidth().padding(14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                                            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                                Text(line.name,fontSize=14.sp,fontWeight=FontWeight.Bold)
                                                Text("${line.quantity}${if(line.soldByWeight) " кг" else ""} × ${posMoney(line.unitPrice.toBigDecimal())}${if(line.soldByWeight) "/кг" else ""}",fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                                val extra=(line.options.map {it.name}+listOfNotNull(source.sourceDiscounts[line.id]?.name,line.comment.takeIf {it.isNotBlank()})).joinToString(" · ")
                                                if(extra.isNotEmpty()) Text(extra,fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            Text(if(right) "←" else "→",fontSize=22.sp,color=MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                }
                            }
                            if(!right && fee>0) Text("Доставка · ${ShiftRules.money(fee)}",fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                                Text("Итого",fontSize=14.sp,fontWeight=FontWeight.Bold)
                                Text((if(right) rightTotal else leftTotal)?.let(ShiftRules::money) ?: "—",fontSize=20.sp,fontWeight=FontWeight.Bold)
                            }
                        }
                    }
                }
                panel(false);panel(true)
            }
            val error=if(stale && !busy) "Чек изменился. Закройте окно и откройте разделение заново" else result.exceptionOrNull()?.message ?: ui.message
            if(error!=null) Text(error,color=MaterialTheme.colorScheme.error,fontSize=12.sp)
            else if(divided?.current?.lines?.isEmpty()==true) Text("В текущем чеке должна остаться хотя бы одна позиция",fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            else if(roundedTotal!=null && original!=null && roundedTotal!=original) Text("После округления строк итог двух чеков: ${ShiftRules.money(roundedTotal)} вместо ${ShiftRules.money(original)}",fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                MposButton("Отмена",onClose,Modifier.weight(1f).heightIn(min=48.dp),enabled=!busy,style=ActionStyle.Secondary)
                MposButton("Разделить чек",{model.splitOrder(moved.toMap(),newSession,label,source.cartRevision,source.cart.sessionId,command,onClose)},Modifier.weight(1f).heightIn(min=48.dp),enabled=canSave,busy=busy)
            }
        }
    }
    choice?.let {(id,toRight)->
        val line=sourceLines.getValue(id);val maximum=available(id,toRight)
        MposDialog(if(toRight) "Перенести в новый чек" else "Вернуть в текущий чек",{choice=null},maxWidth=440.dp,contentPadding=24.dp) {
            Text(line.name,fontSize=16.sp,fontWeight=FontWeight.Bold)
            Text(if(line.soldByWeight) "Доступно: ${WeightSale.grams(maximum.toPlainString())} г" else "Доступно: ${CatalogRules.canonical(maximum)} ${unitLabel(line.unit)}",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            MposField(quantity,{quantity=it;quantityError=null},if(line.soldByWeight) "Вес, г" else "Количество",Modifier.fillMaxWidth(),numeric=true,error=quantityError)
            Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                MposButton("Отмена",{choice=null},Modifier.weight(1f),style=ActionStyle.Secondary)
                MposButton("Перенести",{
                    try {val q=(if(line.soldByWeight) WeightSale.kilograms(quantity) else CatalogRules.decimal(quantity,9,"Количество")).toBigDecimal();move(id,toRight,q);choice=null}
                    catch(e:Exception) {quantityError=e.message ?: "Проверьте количество"}
                },Modifier.weight(1f),enabled=quantity.isNotBlank() && !stale && !busy)
            }
        }
    }
}

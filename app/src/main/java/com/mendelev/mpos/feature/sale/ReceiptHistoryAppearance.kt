package com.mendelev.mpos.feature.sale

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import com.mendelev.mpos.core.ui.isMposDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.shift.ShiftRules
import com.mendelev.mpos.domain.workspace.OrderRules
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun receiptDate(value: Long)=DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(value))
internal fun receiptPaymentLabel(snapshot: ReceiptSnapshot): String = when(snapshot.payment.parts.map {it.method}.distinct()) {
    listOf("cash")->"Наличные"
    listOf("card")->"Карта"
    else->"Наличные + карта"
}

/** Pinned receipts screen: 26/22/40 gutters, .82:1.18 columns, gap16, shared history selection. */
@Composable internal fun ReceiptHistoryPage(receipts: List<ReceiptEntity>,types: Map<String,String>,methods: Map<String,String>,selectedId: String,
    detail: Pair<ReceiptEntity,ReceiptSnapshot>?,returns: List<RefundEntity>,enabled: Boolean,canRefund: Boolean,
    onSelect: (String)->Unit,onRefund: ()->Unit,onPrint: ()->Unit,error: String?=null,web: Map<String,WebReceiptRecord> = emptyMap(),more: Boolean=false,loadingMore: Boolean=false,onMore: ()->Unit={},onChangePayment: ()->Unit={},initialLoading: Boolean=false,discounted:Set<String> = emptySet(),terminalPaid:Set<String> = emptySet()) {
    ProvideTextStyle(LocalTextStyle.current.copy(platformStyle=PlatformTextStyle(includeFontPadding=false),letterSpacing=0.sp)) {
        BoxWithConstraints(Modifier.fillMaxSize().testTag("receiptsPage")) {
            val narrow=maxWidth<=900.dp
            val small=maxWidth<=600.dp
            val listMax=maxHeight*.34f
            Column(Modifier.fillMaxSize().padding(start=if(small) 12.dp else 26.dp,end=if(small) 12.dp else 26.dp,top=12.dp,bottom=0.dp)) {
                if(narrow) Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                    ReceiptList(receipts,types,methods,selectedId,returns,enabled,onSelect,Modifier.fillMaxWidth().heightIn(max=listMax),web,more,loadingMore,onMore,initialLoading,discounted,terminalPaid)
                    if(web[selectedId]!=null) WebReceiptDetail(web.getValue(selectedId),Modifier.fillMaxWidth().weight(1f)) else ReceiptDetail(detail,returns,enabled,canRefund,onRefund,onPrint,onChangePayment,error,{onSelect(selectedId)},Modifier.fillMaxWidth().weight(1f))
                } else Row(Modifier.fillMaxWidth().weight(1f),horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                    ReceiptList(receipts,types,methods,selectedId,returns,enabled,onSelect,Modifier.weight(.82f).fillMaxHeight(),web,more,loadingMore,onMore,initialLoading,discounted,terminalPaid)
                    if(web[selectedId]!=null) WebReceiptDetail(web.getValue(selectedId),Modifier.weight(1.18f).fillMaxHeight()) else ReceiptDetail(detail,returns,enabled,canRefund,onRefund,onPrint,onChangePayment,error,{onSelect(selectedId)},Modifier.weight(1.18f).fillMaxHeight())
                }
            }
        }
    }
}
@Composable private fun ReceiptList(receipts: List<ReceiptEntity>,types: Map<String,String>,methods: Map<String,String>,selectedId: String,returns: List<RefundEntity>,enabled: Boolean,onSelect: (String)->Unit,modifier: Modifier,web: Map<String,WebReceiptRecord>,more: Boolean,loadingMore: Boolean,onMore: ()->Unit,initialLoading: Boolean,discounted:Set<String>,terminalPaid:Set<String>) {
    Surface(modifier.testTag("receiptsListPanel"),shape=RoundedCornerShape(topStart=22.dp,topEnd=22.dp),shadowElevation=1.dp) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start=18.dp,end=18.dp,top=18.dp,bottom=14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("История чеков",Modifier.weight(1f),fontSize=16.sp,lineHeight=20.8.sp,fontWeight=FontWeight.ExtraBold)
                Text("Показано: ${receipts.size}",fontSize=12.sp,fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider(color=MaterialTheme.colorScheme.outline)
            LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("receiptHistory"),contentPadding=PaddingValues(10.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if(receipts.isEmpty()) item {Text(if(initialLoading) "Загрузка чеков…" else "Чеков пока нет — они появятся здесь после первой оплаты.",Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=30.dp),fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,textAlign=androidx.compose.ui.text.style.TextAlign.Center)}
                items(receipts,key={it.id}) {r->
                    val active=selectedId==r.id;val returned=returns.any {it.receiptId==r.id} || web[r.id]?.returned==true;val c=MaterialTheme.colorScheme
                    Surface(onClick={onSelect(r.id)},enabled=enabled,modifier=Modifier.fillMaxWidth().testTag("receipt:${r.commandId}").semantics {selected=active},shape=RoundedCornerShape(16.dp),
                        color=if(active) c.primaryContainer else if(returned) c.background else c.surface,border=BorderStroke(if(active) 2.dp else 1.dp,if(active) c.primary else c.outline)) {
                        Column(Modifier.padding(horizontal=15.dp,vertical=11.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                                Text(web[r.id]?.label ?: "Чек №${r.number}",Modifier.weight(1f),fontSize=13.sp,fontWeight=FontWeight.ExtraBold,color=c.onSurfaceVariant)
                                if(r.id in terminalPaid) ReceiptTerminalSticker()
                                Text(if(web[r.id]?.data?.isNull("total")==true) "—" else ShiftRules.money(r.total),fontSize=18.sp,lineHeight=21.6.sp,fontWeight=FontWeight.ExtraBold)
                            }
                            Text("${if(web[r.id]!=null && r.createdAt==0L) "Дата не указана" else receiptDate(r.createdAt)}",fontSize=12.5.sp,lineHeight=17.5.sp,color=c.onSurfaceVariant)
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                                if(returned) ReturnSticker(Modifier.width(128.dp).height(23.dp).testTag("returned:${r.id}"))
                                Spacer(Modifier.weight(1f))
                                if(r.id in discounted) ReceiptDiscountSticker()
                                types[r.id]?.let {com.mendelev.mpos.feature.workspace.ParkedType(it,compact=true)}
                                ReceiptPaymentSticker(methods[r.id] ?: "—")
                            }
                        }
                    }
                }
                if(more) item {
                    MposButton("Показать следующие 20",onMore,Modifier.fillMaxWidth().testTag("receiptsLoadMore"),enabled=enabled && !loadingMore,busy=loadingMore,style=ActionStyle.Secondary)
                }
            }
        }
    }
}
@Composable private fun ReceiptDetail(detail: Pair<ReceiptEntity,ReceiptSnapshot>?,returns: List<RefundEntity>,enabled: Boolean,canRefund: Boolean,
    onRefund: ()->Unit,onPrint: ()->Unit,onChangePayment: ()->Unit,error: String?,retry: ()->Unit,modifier: Modifier) {
    Surface(modifier.testTag("receiptDetailPanel"),shape=RoundedCornerShape(topStart=22.dp,topEnd=22.dp),shadowElevation=1.dp) {
        Column(Modifier.padding(20.dp)) {
            if(detail==null) {
                Text(error ?: "Выберите чек слева.",Modifier.fillMaxWidth().padding(vertical=30.dp),fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                if(error!=null) MposButton("Повторить открытие чека",retry,enabled=enabled,style=ActionStyle.Secondary)
            } else {
                val (r,s)=detail;val returned=returns.firstOrNull {it.receiptId==r.id}
                Row(Modifier.fillMaxWidth().padding(bottom=14.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.Top) {
                    Text("Чек №${r.number}",Modifier.weight(1f),fontSize=20.sp,lineHeight=27.sp,fontWeight=FontWeight.ExtraBold)
                    if(returned!=null) ReceiptReturnStatus(returned.createdAt)
                }
                val scroll=rememberScrollState()
                LaunchedEffect(r.id) {scroll.scrollTo(0)}
                Column(Modifier.weight(1f).fillMaxWidth().padding(end=4.dp).verticalScroll(scroll).testTag("receiptDetails")) {
                    if(s.cart.details.label.isNotBlank()) Text(s.cart.details.label,Modifier.padding(bottom=5.dp),fontSize=18.sp,lineHeight=24.3.sp,fontWeight=FontWeight.ExtraBold)
                    Text("${receiptDate(r.createdAt)} · ${receiptPaymentLabel(s)} · ${OrderRules.typeLabel(s.cart.details.type)}",Modifier.padding(bottom=10.dp),fontSize=12.5.sp,lineHeight=18.125.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    if(s.cart.details.address.isNotBlank() || s.cart.details.phone.isNotBlank()) Text(listOf(s.cart.details.phone,s.cart.details.address).filter {it.isNotBlank()}.joinToString(" · "),fontSize=12.5.sp)
                    s.cart.lines.forEach {line->
                        val net=s.quote.lines.first {it.id==line.id}
                        ReceiptMoneyRow("${line.name} × ${line.quantity.replace('.',',')}${if(line.soldByWeight) " кг" else ""}",net.net,"receiptLine:${line.id}")
                        if(net.discount>0) ReceiptMoneyRow("↳ Скидка",-net.discount,accent=true)
                        if(line.options.isNotEmpty()) Text("↳ "+line.options.joinToString(" · ") {it.name},Modifier.padding(start=10.dp,bottom=5.dp),fontSize=12.sp,lineHeight=18.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        if(line.comment.isNotBlank()) Text("Комментарий: ${line.comment}",Modifier.padding(start=10.dp,bottom=5.dp),fontSize=12.sp,lineHeight=18.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if(s.cart.details.comment.isNotBlank()) Text("Комментарий: ${s.cart.details.comment}",fontSize=12.sp,lineHeight=18.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    com.mendelev.mpos.feature.loyalty.ReceiptLoyaltyInfo(r,s)
                    s.quote.delivery?.takeUnless { it == com.mendelev.mpos.domain.sale.DeliveryCharge.Waived }?.let {
                        ReceiptMoneyRow("${it.lineName} × 1", it.fee)
                    }
                    if(s.quote.discount>0) ReceiptMoneyRow("Скидки на товары",-s.quote.discount,accent=true)
                    HorizontalDivider(Modifier.padding(top=10.dp),color=MaterialTheme.colorScheme.outline)
                    Text("Платежи",Modifier.padding(top=10.dp),fontSize=12.sp,fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    s.payment.parts.forEachIndexed {i,p->ReceiptMoneyRow("Платёж ${i+1} · ${if(p.method=="cash") "Наличные" else "Карта"}",p.amount)}
                    s.payment.parts.filter {it.method=="cash" && it.given!=null}.forEach {p->ReceiptMoneyRow("Наличные · внесено",p.given!!,small=true);ReceiptMoneyRow("Сдача",p.change!!,small=true)}
                    val border=MaterialTheme.colorScheme.outline
                    Canvas(Modifier.fillMaxWidth().padding(top=8.dp).height(1.5.dp)) {drawLine(border,Offset(0f,center.y),Offset(size.width,center.y),size.height,pathEffect=PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(),3.dp.toPx())))}
                    Row(Modifier.fillMaxWidth().padding(top=10.dp),horizontalArrangement=Arrangement.SpaceBetween) {
                        Text("Итого",fontSize=17.sp,fontWeight=FontWeight.ExtraBold)
                        Text(ShiftRules.money(r.total),Modifier.testTag("receiptTotal"),fontSize=17.sp,fontWeight=FontWeight.ExtraBold)
                    }
                if(s.originalReceiptJson!=null) {
                    Text("Исправления оплаты",fontSize=12.sp,fontWeight=FontWeight.Bold)
                    val changes=org.json.JSONArray(s.paymentCorrections)
                    for(i in changes.length()-1 downTo 0) {
                        val change=changes.getJSONObject(i)
                        Text((if(change.getString("from")=="cash") "Наличные" else "Карта")+" → "+(if(change.getString("to")=="cash") "Наличные" else "Карта")+" · "+receiptDate(change.getLong("at"))+" · "+change.getString("name"),fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                }
                Row(Modifier.fillMaxWidth().padding(top=18.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    ReceiptAction("Печать",onPrint,enabled,false,Modifier.weight(1f).testTag("receiptPrint"))
                    if(returned==null && s.payment.parts.size==1 && s.terminalReceipt==null) ReceiptAction("Изменить оплату",onChangePayment,enabled,false,Modifier.weight(1f).testTag("receiptChangePayment"),payment=true)
                    if(returned==null) ReceiptAction("Вернуть",onRefund,enabled && canRefund,true,Modifier.weight(1f).testTag("refundPrepare"))
                }
            }
        }
    }
}
@Composable internal fun ReceiptMoneyRow(label: String,amount: Long,tag: String?=null,accent: Boolean=false,small: Boolean=false,amountTag: String?=null,
    fontSize: androidx.compose.ui.unit.TextUnit = if (small || accent) 12.sp else 13.5.sp) {
    Row(Modifier.fillMaxWidth().padding(vertical=5.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Text(label,Modifier.weight(1f).then(if(tag!=null) Modifier.testTag(tag) else Modifier),fontSize=fontSize,lineHeight=18.5.sp,color=if(accent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        Text(ShiftRules.money(amount),if(amountTag!=null) Modifier.testTag(amountTag) else Modifier,fontSize=fontSize,lineHeight=18.5.sp,color=if(accent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
    }
}
@Composable internal fun ReturnSticker(modifier: Modifier=Modifier) {
    Surface(modifier.semantics(mergeDescendants=true) {},shape=RoundedCornerShape(100.dp),color=MaterialTheme.colorScheme.errorContainer,border=BorderStroke(1.dp,MaterialTheme.colorScheme.error)) {
        Box(Modifier.padding(horizontal=7.dp),contentAlignment=Alignment.Center) {Text("Возврат",fontSize=10.sp,fontWeight=FontWeight.ExtraBold,color=MaterialTheme.colorScheme.error)}
    }
}
@Composable private fun ReceiptAction(label: String,onClick: ()->Unit,enabled: Boolean,danger: Boolean,modifier: Modifier,payment: Boolean=false) {
    val dark=isMposDarkTheme();val c=MaterialTheme.colorScheme
    Surface(onClick=onClick,enabled=enabled,modifier=modifier.height(46.dp),shape=RoundedCornerShape(12.dp),
        color=if(payment) c.primaryContainer else if(danger) c.errorContainer else if(dark) Color(0xFF4A3B16) else Color(0xFFFFF0B8),
        border=BorderStroke(1.5.dp,if(payment) c.primary else if(danger) c.error else if(dark) Color(0xFF8D752B) else Color(0xFFE3B82F))) {
        Box(Modifier.padding(horizontal=12.dp,vertical=11.dp),contentAlignment=Alignment.Center) {Text(label,fontSize=14.sp,fontWeight=FontWeight.ExtraBold,color=if(!enabled) c.onSurfaceVariant else if(payment) c.onSurface else if(danger) c.error else if(dark) Color(0xFFFFE58A) else Color(0xFF6B5200))}
    }
}

/** Same badge geometry as parked order type; payment has its own semantic colour. */
@Composable internal fun ReceiptPaymentSticker(method: String) {
    val dark=isMposDarkTheme();val card=method=="Карта"
    val bg=if(card) {if(dark) 0xFF372C4A else 0xFFF0E8FF} else {if(dark) 0xFF1D4638 else 0xFFE3F6E8}
    val fg=if(card) {if(dark) 0xFFD9BEFF else 0xFF7040A0} else {if(dark) 0xFF8FE0BE else 0xFF26733A}
    val border=if(card) {if(dark) 0xFF61477F else 0xFFD9C5F2} else {if(dark) 0xFF43C38D else 0xFFC9EBCF}
    Surface(Modifier.width(128.dp).testTag("receiptPayment:$method"),shape=RoundedCornerShape(100.dp),color=Color(bg),contentColor=Color(fg),border=BorderStroke(1.dp,Color(border))) {
        Row(Modifier.height(23.dp).padding(horizontal=7.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center) {
            MposPosIcon(if(card) "card" else "cash",Modifier.size(12.dp));Spacer(Modifier.width(5.dp))
            Text(method,fontSize=10.sp,lineHeight=13.sp,fontWeight=FontWeight.Bold,maxLines=1)
        }
    }
}


@Composable internal fun ReceiptReturnStatus(at: Long) {
    val date=DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(at))
    Surface(Modifier.testTag("receiptReturnStatus"),shape=RoundedCornerShape(100.dp),
        color=MaterialTheme.colorScheme.errorContainer,contentColor=MaterialTheme.colorScheme.error,
        border=BorderStroke(1.dp,MaterialTheme.colorScheme.error)) {
        Text("Возврат · $date",Modifier.padding(horizontal=12.dp,vertical=5.dp),fontSize=10.sp,lineHeight=13.sp,fontWeight=FontWeight.Bold,maxLines=1)
    }
}

/** Same 23dp height as fulfilment/payment badges; compact percentage symbol only. */
@Composable private fun ReceiptDiscountSticker() {
    val dark=isMposDarkTheme()
    ReceiptCircleSticker(Modifier.testTag("receiptDiscount").semantics {contentDescription="В чеке применена скидка"},
        if(dark) Color(0xFF4A3B16) else Color(0xFFFFF0B8),
        if(dark) Color(0xFFFFE58A) else Color(0xFF6B5200),
        if(dark) Color(0xFF8D752B) else Color(0xFFE3B82F)) {
        Text("%", fontSize=12.sp, lineHeight=14.sp, fontWeight=FontWeight.ExtraBold)
    }
}

@Composable private fun ReceiptTerminalSticker() {
    val dark=isMposDarkTheme()
    ReceiptCircleSticker(Modifier.semantics {contentDescription="Оплата подтверждена терминалом iKassa"},
        if(dark) Color(0xFF183D32) else Color(0xFFDCF6E8),
        if(dark) Color(0xFF87E5BD) else Color(0xFF126644),
        if(dark) Color(0xFF387E64) else Color(0xFF83C6AA)) {
        val ink = LocalContentColor.current
        Canvas(Modifier.size(12.dp)) {
            val check = Path().apply {
                moveTo(size.width * 0.13f, size.height * 0.52f)
                lineTo(size.width * 0.38f, size.height * 0.77f)
                lineTo(size.width * 0.87f, size.height * 0.23f)
            }
            drawPath(check, ink, style=Stroke(width=1.8.dp.toPx()))
        }
    }
}

@Composable private fun ReceiptCircleSticker(modifier: Modifier, background: Color, foreground: Color, outline: Color, content: @Composable () -> Unit) {
    Surface(modifier.size(23.dp),shape=RoundedCornerShape(100.dp),color=background,contentColor=foreground,border=BorderStroke(1.dp,outline)) {
        Box(contentAlignment=Alignment.Center) { content() }
    }
}

package com.mendelev.mpos.feature.report

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mendelev.mpos.core.ui.isMposDarkTheme
import com.mendelev.mpos.domain.report.ReportAnalytics
import com.mendelev.mpos.domain.report.SalesReport
import java.math.BigInteger
import java.math.RoundingMode
import kotlin.math.roundToInt

internal fun trendLabelIndices(size: Int): List<Int> =
    if(size<=5) (0 until size).toList() else (0..4).map { ((size-1).toLong()*it/4).toInt() }

@Composable internal fun AnalyticsTrendChart(report: SalesReport) {
    val points=report.trend.orEmpty()
    var selected by remember(report.period,points) {mutableStateOf<Int?>(null)}
    val revenueColor=MaterialTheme.colorScheme.primary
    val profitColor=if(isMposDarkTheme()) Color(0xFFE5BD66) else Color(0xFF986B19)
    val muted=MaterialTheme.colorScheme.onSurfaceVariant
    PanoramaCard(Modifier.fillMaxWidth(),"Динамика выручки") {
        Text(if(report.period.from==report.period.through) "BYN / час" else "BYN / день",fontSize=12.sp,color=muted)
        if(points.isEmpty()) {
            Text("Динамика недоступна",fontSize=12.sp,color=muted)
            return@PanoramaCard
        }
        val high=maxOf(BigInteger.ZERO,points.maxOf {maxOf(it.revenue,it.profit)})
        val low=minOf(BigInteger.ZERO,points.minOf {minOf(it.revenue,it.profit)})
        val span=(high-low).takeIf {it.signum()!=0} ?: BigInteger.ONE
        val grid=MaterialTheme.colorScheme.outline
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text(reportNumber(high),fontSize=11.sp,color=muted)
            if(low.signum()<0) Text(reportNumber(low),fontSize=11.sp,color=muted)
        }
        Canvas(Modifier.fillMaxWidth().height(160.dp)
            .semantics {contentDescription="Динамика выручки и валовой прибыли"}
            .pointerInput(points) {
                detectTapGestures {tap->
                    selected=(((tap.x-8.dp.toPx())/(size.width-16.dp.toPx()).coerceAtLeast(1f))*(points.size-1))
                        .roundToInt().coerceIn(points.indices)
                }
            }) {
            val pad=8.dp.toPx()
            val width=(size.width-2*pad).coerceAtLeast(1f)
            val height=(size.height-2*pad).coerceAtLeast(1f)
            fun x(i: Int)=if(points.size==1) size.width/2 else pad+i.toFloat()/(points.size-1)*width
            fun y(v: BigInteger)=pad+(high-v).toBigDecimal().divide(span.toBigDecimal(),8,RoundingMode.HALF_UP).toFloat()*height
            (listOf(pad,size.height/2,size.height-pad)+listOfNotNull(y(BigInteger.ZERO).takeIf {low.signum()<0})).forEach {yy->
                drawLine(grid,Offset(pad,yy),Offset(size.width-pad,yy),1.dp.toPx())
            }
            selected?.let { drawLine(grid,Offset(x(it),pad),Offset(x(it),size.height-pad),1.dp.toPx()) }
            fun series(color: Color,value: (com.mendelev.mpos.domain.report.ReportTrendPoint)->BigInteger) {
                val path=Path()
                points.forEachIndexed {i,p->
                    if(i==0) path.moveTo(x(i),y(value(p))) else path.lineTo(x(i),y(value(p)))
                }
                drawPath(path,color,style=Stroke(2.dp.toPx()))
                val marker=selected ?: 0.takeIf {points.size==1}
                marker?.let {drawCircle(color,4.dp.toPx(),Offset(x(it),y(value(points[it]))))}
            }
            series(revenueColor) {it.revenue}
            series(profitColor) {it.profit}
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            trendLabelIndices(points.size).forEach {i->Text(points[i].label(report.period),fontSize=11.sp,color=muted)}
        }
        val point=selected?.let(points::get)
        Text(point?.label(report.period) ?: "За период",fontSize=12.sp,color=muted)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            TrendLegend("Выручка",point?.revenue ?: report.net.total,revenueColor)
            TrendLegend("Валовая прибыль",point?.profit ?: ReportAnalytics.grossProfit(report),profitColor)
        }
    }
}

@Composable
private fun TrendLegend(label: String,value: BigInteger?,color: Color) {
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        Canvas(Modifier.size(12.dp,8.dp)) {drawLine(color,Offset(0f,center.y),Offset(size.width,center.y),2.dp.toPx())}
        Text("$label · ${value?.let(::reportMoney) ?: "—"}",fontSize=12.sp)
    }
}

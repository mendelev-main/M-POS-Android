package com.mendelev.mpos.feature.report

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import com.mendelev.mpos.R
import com.mendelev.mpos.domain.report.*
import java.io.File
import java.math.BigInteger
import java.math.RoundingMode
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max

/** Native vector counterpart of Panorama: all rows, one page, no screenshot bitmap or database writes. */
internal object AnalyticsPdf {
    private data class Palette(val bg: Int,val panel: Int,val ink: Int,val sub: Int,val line: Int,val green: Int,val blue: Int,val yellow: Int,val soft: Int,val red: Int)
    private fun palette(dark: Boolean)=if(dark) Palette(0xff171a21.toInt(),0xff222731.toInt(),0xffeef1f5.toInt(),0xffa5adbb.toInt(),0xff363e4b.toInt(),0xff32c99f.toInt(),0xff79a9ec.toInt(),0xffe5bd66.toInt(),0xff1e3a32.toInt(),0xffed8b8b.toInt())
        else Palette(0xfff3f4f6.toInt(),Color.WHITE,0xff202633.toInt(),0xff616b7a.toInt(),0xffdce0e6.toInt(),0xff087c60.toInt(),0xff3474bb.toInt(),0xff986b19.toInt(),0xffe2f4ec.toInt(),0xffb54549.toInt())
    data class Options(val dark: Boolean,val width: Int=1280,val title: String="Учёт и аналитика",val subtitle: String?=null)
    fun newFile(context: Context,report: SalesReport): File {
        val dir=File(context.cacheDir,"analytics-share");check(dir.isDirectory || dir.mkdirs())
        val oldest=System.currentTimeMillis()-7L*24*60*60*1000
        dir.listFiles()?.filter {it.isFile && it.lastModified()<oldest}?.forEach {it.delete()}
        return File(dir,"M-POS_Analytics_${report.period.from}_${report.period.through}_${UUID.randomUUID().toString().take(8)}.pdf")
    }
    fun shareIntent(context: Context,file: File): Intent {
        require(file.isFile && file.extension=="pdf")
        val uri=FileProvider.getUriForFile(context,"${context.packageName}.reports",file)
        return Intent(Intent.ACTION_SEND).apply {
            type="application/pdf";putExtra(Intent.EXTRA_STREAM,uri);putExtra(Intent.EXTRA_SUBJECT,"M-POS — Учёт и аналитика")
            clipData=ClipData.newRawUri("M-POS Analytics",uri);addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    fun write(context: Context,file: File,report: SalesReport,options: Options,checkCancelled: ()->Unit={}) {
        require(report.details!=null && report.consumption!=null)
        val width=options.width.coerceIn(960,1920)
        val font=ResourcesCompat.getFont(context,R.font.manrope) ?: Typeface.DEFAULT
        val colors=palette(options.dark)
        val measured=draw(null,report,options,width.toFloat(),font,colors,checkCancelled)
        require(measured.isFinite() && measured>0 && measured<Int.MAX_VALUE-1)
        val fit=ReportExportLayout.fit(width,ceil(measured.toDouble()).toInt())
        val temporary=File(file.parentFile,file.name+".partial")
        try {
            val doc=PdfDocument()
            var pending: PdfDocument.Page?=null
            try {
                val page=doc.startPage(PdfDocument.PageInfo.Builder(fit.width,fit.height,1).create())
                pending=page
                page.canvas.scale(fit.scale,fit.scale)
                page.canvas.drawColor(colors.bg)
                draw(page.canvas,report,options,width.toFloat(),font,colors,checkCancelled)
                doc.finishPage(page);pending=null;checkCancelled()
                temporary.outputStream().use {doc.writeTo(it)}
            } finally {pending?.let {runCatching {doc.finishPage(it)}};doc.close()}
            checkCancelled();check(temporary.renameTo(file))
        } catch(e: Throwable) {temporary.delete();file.delete();throw e}
    }
    private class Draw(val canvas: Canvas?,val font: Typeface,val c: Palette,val checkCancelled: ()->Unit) {
        private val fonts=mutableMapOf<Int,Typeface>()
        fun measuring()=Draw(null,font,c,checkCancelled)
        fun text(value: String,x: Float,y: Float,width: Float,size: Float=12f,bold: Boolean=false,color: Int=c.ink,right: Boolean=false): Float {
            val weight=if(bold) 700 else 400
            val p=TextPaint(Paint.ANTI_ALIAS_FLAG).apply {textSize=size;this.color=color;typeface=fonts.getOrPut(weight) {Typeface.create(font,weight,false)}}
            val layout=StaticLayout.Builder.obtain(value,0,value.length,p,width.toInt().coerceAtLeast(1)).setIncludePad(false)
                .setAlignment(if(right) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL).build()
            canvas?.let {val save=it.save();it.translate(x,y);layout.draw(it);it.restoreToCount(save)}
            return layout.height.toFloat()
        }
        fun centeredText(value: String, x: Float, y: Float, width: Float, size: Float, bold: Boolean, color: Int) {
            val target = canvas ?: return
            val weight = if (bold) 700 else 400
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = size
                this.color = color
                typeface = fonts.getOrPut(weight) { Typeface.create(font, weight, false) }
                textAlign = Paint.Align.CENTER
                val measured = measureText(value)
                if (measured > width) textScaleX = width / measured
            }
            target.drawText(value, x, y - (paint.ascent() + paint.descent()) / 2f, paint)
        }
        fun rect(x: Float,y: Float,w: Float,h: Float,color: Int,r: Float=0f,stroke: Boolean=false) {
            canvas?.drawRoundRect(x,y,x+w,y+h,r,r,Paint(Paint.ANTI_ALIAS_FLAG).apply {this.color=color;style=if(stroke) Paint.Style.STROKE else Paint.Style.FILL;strokeWidth=1f})
        }
        fun line(x: Float,y: Float,w: Float) {canvas?.drawLine(x,y,x+w,y,Paint().apply {color=c.line;strokeWidth=1f})}
        fun card(x: Float,y: Float,w: Float,h: Float) {rect(x,y,w,h,c.panel,19f);rect(x,y,w,h,c.line,19f,true)}
        fun dot(x: Float,y: Float,color: Int) {canvas?.drawCircle(x,y,4f,Paint(Paint.ANTI_ALIAS_FLAG).apply {this.color=color})}
        fun table(x: Float,y: Float,w: Float,headers: List<String>,rows: List<List<String>>): Float {
            val weights=listOf(1.7f)+List(headers.size-1) {1f};val total=weights.sum()
            val widths=weights.map {(w-14f-12f*(headers.size-1))*it/total}
            var top=y
            (listOf(headers)+rows).forEachIndexed {index,row->
                checkCancelled();val heading=index==0
                if(!heading) line(x,top,w)
                val pad=if(heading) 9f else 12f
                var left=x+7;var h=0f
                row.forEachIndexed {i,value->h=max(h,text(value,left,top+pad,widths[i],12f,false,if(heading) c.sub else c.ink,i>0));left+=widths[i]+12}
                top+=h+pad*2
            }
            if(rows.isEmpty()) top+=text("Нет данных",x+7,top+12,w-14,12f,color=c.sub)+24
            return top-y
        }
        fun tableCard(x: Float, y: Float, w: Float, title: String, headers: List<String>, rows: List<List<String>>,
                      stationary: List<List<String>> = emptyList(), highlight: Int = c.panel): Float {
            val measure = measuring()
            val innerWidth = w - 40
            val titleHeight = measure.text(title, 0f, 0f, innerWidth, 16f, true)
            val showMainTable = rows.isNotEmpty() || stationary.isEmpty()
            val mainHeight = if (showMainTable) measure.table(0f, 0f, innerWidth, headers, rows) else 0f
            val subsectionTitle = "Товары без движения"
            val subsectionWidth = innerWidth - 24
            val subsectionHeight = if (stationary.isEmpty()) 0f else {
                12 + measure.text(subsectionTitle, 0f, 0f, subsectionWidth, 13f, true) + 4 +
                    measure.table(0f, 0f, subsectionWidth, headers, stationary) + 12
            }
            val gap = if (showMainTable && stationary.isNotEmpty()) 12f else 0f
            val h = 20 + titleHeight + 12 + mainHeight + gap + subsectionHeight + 20
            card(x, y, w, h)
            text(title, x + 20, y + 20, innerWidth, 16f, true)
            val tableY = y + 20 + titleHeight + 12
            if (showMainTable) table(x + 20, tableY, innerWidth, headers, rows)
            if (stationary.isNotEmpty()) {
                val top = tableY + mainHeight + gap
                rect(x + 20, top, innerWidth, subsectionHeight, highlight, 12f)
                rect(x + 20, top, innerWidth, subsectionHeight, c.yellow, 12f, true)
                val labelHeight = text(subsectionTitle, x + 32, top + 12, subsectionWidth, 13f, true, c.yellow)
                table(x + 32, top + 16 + labelHeight, subsectionWidth, headers, stationary)
            }
            return h
        }
    }
    private fun draw(canvas: Canvas?,report: SalesReport,options: Options,width: Float,font: Typeface,c: Palette,checkCancelled: ()->Unit): Float {
        val d=Draw(canvas,font,c,checkCancelled);val m=d.measuring();val details=requireNotNull(report.details)
        val available=width-48;var y=24f
        val dates="${report.period.from.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))} — ${report.period.through.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))} · BYN"
        val titleHeight=m.text(options.title,0f,0f,available*.5f,25f,true)
        val dateWidth=available*.45f
        val dateHeight=m.text(dates,0f,0f,dateWidth-26,13f)+18
        d.text(options.title,24f,y,available*.5f,25f,true)
        d.rect(width-24-dateWidth,y,dateWidth,dateHeight,c.panel,11f)
        d.rect(width-24-dateWidth,y,dateWidth,dateHeight,c.line,11f,true)
        d.text(dates,width-24-dateWidth+13,y+9,dateWidth-26,13f,color=c.sub)
        y+=max(titleHeight,dateHeight)
        options.subtitle?.let {y+=8;y+=d.text(it,24f,y,available,12f,color=c.sub)}
        y+=20
        val summaryWidth=(available-42)/4
        val metrics=listOf(
            listOf("Выручка",reportMoney(report.net.total),"Продажи ${reportNumber(report.sales.total)}","Возвраты −${reportNumber(report.refunds.total)}"),
            listOf("Валовая прибыль",ReportAnalytics.grossProfit(report)?.let(::reportMoney) ?: "—","Себестоимость ${reportNumber(details.netCost)}",""),
            listOf("Доход",report.operatingProfit?.let(::reportMoney) ?: "—",incomeMarginLabel(report),""),
            listOf("Средний чек",reportMoney(report.averageSale),"Чеков: ${report.saleCount}","Возвратов: ${report.refundCount}"))
        val metricHeight=metrics.maxOf {v->
            val footerWidth=if(v[3].isEmpty()) summaryWidth-40 else (summaryWidth-52)/2
            20+m.text(v[0],0f,0f,summaryWidth-40,12f)+12+m.text(v[1],0f,0f,summaryWidth-40,28f,true)+12+
                max(m.text(v[2],0f,0f,footerWidth,12f),m.text(v[3],0f,0f,footerWidth,12f))+20
        }
        metrics.forEachIndexed {i,metric->
            val x=24+i*(summaryWidth+14);d.card(x,y,summaryWidth,metricHeight)
            var top=y+20;top+=d.text(metric[0],x+20,top,summaryWidth-40,12f,color=c.sub)+12
            top+=d.text(metric[1],x+20,top,summaryWidth-40,28f,true,if(i==0 || i==2) c.green else c.ink)+12
            if(metric[3].isEmpty()) d.text(metric[2],x+20,top,summaryWidth-40,12f,color=c.sub)
            else {
                d.text(metric[2],x+20,top,(summaryWidth-52)/2,12f,color=c.sub)
                d.text(metric[3],x+summaryWidth/2+6,top,(summaryWidth-52)/2,12f,color=c.sub,right=true)
            }
        }
        y+=metricHeight+20
        val leftWidth=(available-16)*1.7f/2.7f;val rightWidth=available-16-leftWidth;val rightX=24+leftWidth+16
        var leftY=y;var rightY=y
        leftY+=trend(d,report,24f,leftY,leftWidth)+16
        leftY+=categories(d,report,24f,leftY,leftWidth)
        rightY+=payments(d,report,rightX,rightY,rightWidth)+16
        rightY+=fulfillment(d,report,rightX,rightY,rightWidth)+16
        y=max(leftY,rightY)+20
        y+=expenses(d,report,24f,y,available)+20
        val products = ReportAnalytics.products(details.products, "", true).map(::productTableCells)
        y += d.tableCard(24f, y, available, "Товары", listOf("Товар", "Продано", "Возвращено", "Итого", "Себестоимость", "Выручка"), products) + 20
        val (moving, stationary) = ConsumptionStockReports.dashboardSections(
            ConsumptionStockReports.build(requireNotNull(report.consumption), report.warehouse)
        )
        y += d.tableCard(24f, y, available, "Движение товаров", listOf("Товар", "Поступило", "Израсходовано"),
            moving.map(::movementTableCells), stationary.map(::movementTableCells), movementHighlight(options.dark))
        return y+24
    }
    private fun trend(d: Draw,report: SalesReport,x: Float,y: Float,w: Float): Float {
        val points=report.trend.orEmpty()
        val h=332f
        d.card(x,y,w,h)
        d.text("Динамика выручки",x+20,y+20,w-40,16f,true)
        d.text(if(report.period.from==report.period.through) "BYN / час" else "BYN / день",
            x+20,y+53,w-40,12f,color=d.c.sub)
        if(points.isNotEmpty()) {
            val low=minOf(BigInteger.ZERO,points.minOf {minOf(it.revenue,it.profit)})
            val high=maxOf(BigInteger.ZERO,points.maxOf {maxOf(it.revenue,it.profit)})
            val span=(high-low).takeIf {it.signum()!=0} ?: BigInteger.ONE
            val plotX=x+28;val plotY=y+90;val plotW=w-56;val plotH=150f
            fun yy(v: BigInteger)=plotY+(high-v).toBigDecimal().divide(span.toBigDecimal(),8,RoundingMode.HALF_UP).toFloat()*plotH
            fun xx(i: Int)=if(points.size==1) plotX+plotW/2 else plotX+i.toFloat()/(points.size-1)*plotW
            d.text(reportNumber(high),plotX,plotY-18,plotW/2,11f,color=d.c.sub)
            if(low.signum()<0) {
                d.text(reportNumber(low),plotX+plotW/2,plotY-18,plotW/2,11f,color=d.c.sub,right=true)
                d.line(plotX,yy(BigInteger.ZERO),plotW)
            }
            listOf(plotY,plotY+plotH/2,plotY+plotH).forEach {d.line(plotX,it,plotW)}
            d.canvas?.let {canvas->
                fun series(color: Int,value: (ReportTrendPoint)->BigInteger) {
                    val line=Path()
                    points.forEachIndexed {i,point->
                        if(i==0) line.moveTo(xx(i),yy(value(point))) else line.lineTo(xx(i),yy(value(point)))
                    }
                    val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply {this.color=color;style=Paint.Style.STROKE;strokeWidth=2.5f}
                    canvas.drawPath(line,pen)
                    if(points.size==1) canvas.drawCircle(xx(0),yy(value(points[0])),3f,pen)
                }
                series(d.c.green) {it.revenue}
                series(d.c.yellow) {it.profit}
            }
            val indices=trendLabelIndices(points.size)
            indices.forEachIndexed {i,index->
                val cell=plotW/indices.size
                d.text(points[index].label(report.period),plotX+i*cell,plotY+plotH+12,cell,11f,color=d.c.sub)
            }
        } else d.text("Динамика недоступна",x+20,y+110,w-40,12f,color=d.c.sub)
        d.dot(x+24,y+h-48,d.c.green)
        d.text("Выручка · ${reportMoney(report.net.total)}",x+36,y+h-55,w-56,12f)
        d.dot(x+24,y+h-27,d.c.yellow)
        d.text("Валовая прибыль · ${ReportAnalytics.grossProfit(report)?.let(::reportMoney) ?: "—"}",x+36,y+h-34,w-56,12f)
        return h
    }
    private fun categories(d: Draw,report: SalesReport,x: Float,y: Float,w: Float): Float {
        val rows=report.details!!.categories.sortedWith(compareByDescending<ReportGroup> {it.net}.thenBy {it.id})
        val data=rows.map {listOf(it.names.joinToString(" / "),reportQuantities(netQuantities(it)),reportNumber(it.sales),reportNumber(it.refunds),reportNumber(it.net))}
        val measure=d.measuring()
        val title=measure.text("Категории",0f,0f,w-40,16f,true)
        val heights=rows.map {max(28f,measure.text(it.names.joinToString(" / "),0f,0f,(w-64)*.35f,13f)+8)}
        val h=20+title+16+heights.sum()+12+measure.table(0f,0f,w-40,listOf("Категория","Количество","Продажи","Возвраты","Выручка"),data)+20
        d.card(x,y,w,h);d.text("Категории",x+20,y+20,w-40,16f,true)
        var top=y+20+title+16;val max=rows.maxOfOrNull {it.net.abs()} ?: BigInteger.ZERO
        rows.forEachIndexed {i,row->
            d.checkCancelled();val nameW=(w-64)*.35f;val barW=(w-64)*.4f;val valueW=(w-64)*.25f
            d.text(row.names.joinToString(" / "),x+20,top,nameW,13f)
            val barX=x+20+nameW+12;d.rect(barX,top+5,barW,8f,d.c.bg,5f)
            if(max.signum()>0) d.rect(barX,top+5,barW*row.net.abs().toBigDecimal().divide(max.toBigDecimal(),8,RoundingMode.HALF_UP).toFloat(),8f,if(row.net.signum()<0) d.c.red else d.c.green,5f)
            d.text(reportNumber(row.net),barX+barW+12,top,valueW,12f,right=true);top+=heights[i]
        }
        d.table(x+20,top+12,w-40,listOf("Категория","Количество","Продажи","Возвраты","Выручка"),data)
        return h
    }
    private fun payments(d: Draw,report: SalesReport,x: Float,y: Float,w: Float): Float {
        val rows=ReportAnalytics.payments(report).reversed();val colors=listOf(d.c.green,d.c.blue);val h=218f
        d.card(x,y,w,h);d.text("Оплата",x+20,y+20,w-40,16f,true)
        val cx=x+20+63;val cy=y+64+63
        d.canvas?.let {canvas->
            val rect=RectF(cx-55.5f,cy-55.5f,cx+55.5f,cy+55.5f)
            val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {color=d.c.line;style=Paint.Style.STROKE;strokeWidth=15f}
            canvas.drawArc(rect,-90f,360f,false,paint)
            if(rows.all {it.percent!=null}) {var start=-90f;rows.forEachIndexed {i,row->
                val sweep=row.amount.toBigDecimal().divide(report.net.total.toBigDecimal(),8,RoundingMode.HALF_UP).toFloat()*360
                paint.color=colors[i];canvas.drawArc(rect,start,sweep,false,paint);start+=sweep
            }}
        }
        d.centeredText(reportNumber(report.net.total), cx, cy - 8, 88f, 12f, true, d.c.ink)
        d.centeredText("BYN", cx, cy + 8, 40f, 11f, false, d.c.sub)
        val labelX=x+168;val labelW=w-188
        rows.forEachIndexed {i,row->
            val top=y+76+i*55;d.dot(labelX,top+7,colors[i]);d.text(row.label,labelX+12,top,labelW-12,12f)
            d.text("${reportNumber(row.amount)} · ${row.percent?.let {"$it %"} ?: "—"}",labelX+12,top+20,labelW-12,12f,true)
        }
        return h
    }
    private fun fulfillment(d: Draw,report: SalesReport,x: Float,y: Float,w: Float): Float {
        val rows=ReportAnalytics.fulfillment(report);val colors=listOf(d.c.green,d.c.blue,d.c.yellow);val h=258f
        d.card(x,y,w,h);d.text("Получение заказа",x+20,y+20,w-40,16f,true)
        if(rows.all {it.percent!=null}) {
            var start=x+20;rows.forEachIndexed {i,row->if(row.amount.signum()>0) {
                val width=(w-46)*row.amount.toBigDecimal().divide(report.net.total.toBigDecimal(),8,RoundingMode.HALF_UP).toFloat()
                d.rect(start,y+57,width,12f,colors[i],7f);start+=width+3
            }}
        }
        rows.forEachIndexed {i,row->
            val top=y+87+i*50;if(i>0) d.line(x+20,top-8,w-40)
            d.dot(x+24,top+7,colors[i]);d.text(row.label,x+36,top,(w-52)/2,13f)
            d.text("Чеков: ${row.checks}",x+36,top+20,(w-52)/2,11f,color=d.c.sub)
            d.text(reportNumber(row.amount),x+w/2,top,w/2-20,13f,true,right=true)
            d.text(row.percent?.let {"$it %"} ?: "—",x+w/2,top+20,w/2-20,12f,color=d.c.sub,right=true)
        }
        return h
    }
    private fun expenses(d: Draw,report: SalesReport,x: Float,y: Float,w: Float): Float {
        val columnWidth=(w-50)/2
        val measure=d.measuring()
        val rows=expenseCardRows(report)
        fun width(card: ExpenseCard)=if(card.staff) w-40 else columnWidth
        fun tile(card: ExpenseCard,x: Float,y: Float,target: Draw): Float {
            val width=width(card)
            val labelWidth=(width-24)*.60f
            var top=y+12
            var labelHeight=target.text(card.title,x+12,top,labelWidth-8,14f,true)
            if(card.staff) card.lines.forEach {
                labelHeight+=4+target.text(it,x+12,top+labelHeight+4,labelWidth-8,12f,color=target.c.sub)
            }
            val amountX=x+12+labelWidth
            val amountWidth=width-24-labelWidth
            val amountLabel=if(card.staff) target.text("Начислено",amountX,top,amountWidth,12f,color=target.c.sub,right=true)+3 else 0f
            val sum=amountLabel+target.text(card.amount,amountX,top+amountLabel,amountWidth,14f,true,right=true)
            top+=max(labelHeight,sum)+6
            if(card.metrics.isNotEmpty()) {
                target.line(x+12,top,width-24)
                top+=8
                val cell=(width-24)/card.metrics.size
                top+=card.metrics.mapIndexed {index,(label,value)->
                    val left=x+12+index*cell
                    val labelHeight=target.text(label,left,top,cell-6,11f,color=target.c.sub)
                    labelHeight+3+target.text(value,left,top+labelHeight+3,cell-6,13f,true)
                }.maxOrNull() ?: 0f
            } else if(!card.staff) top+=target.text(card.lines.joinToString("   •   "),x+12,top,width-24,12f,color=target.c.sub)+3
            return top-y+9
        }
        val rowHeights=rows.map { row->row.maxOf { tile(it,0f,0f,measure) } }
        val total=reportMoney(report.totalStaffCost+report.totalOperatingExpenses)
        val header=max(27f,measure.text(total,0f,0f,w/2-20,18f,true))
        val note=if(report.shiftExpenseContext && rows.isNotEmpty())
            "Дневные начисления показаны за день открытия смены. В отчёте за период они учитываются один раз."
            else ""
        val noteHeight=if(note.isEmpty()) 0f else measure.text(note,0f,0f,w-40,12f)+10
        val height=20+header+12+rowHeights.sum()+10*rows.size+10+noteHeight+(if(rows.isEmpty()) 22 else 0)
        d.card(x,y,w,height)
        d.text("Расходы",x+20,y+20,w/2-20,16f,true)
        d.text(total,x+w/2,y+20,w/2-20,18f,true,right=true)
        var top=y+20+header+12
        if(rows.isEmpty()) d.text("Нет данных",x+20,top,w-40,12f,color=d.c.sub)
        rows.forEachIndexed { index,row->
            d.checkCancelled()
            row.forEachIndexed { column,card->
                val width=width(card)
                val left=x+20+column*(columnWidth+10)
                d.rect(left,top,width,rowHeights[index],if(card.staff) d.c.soft else d.c.bg,12f)
                d.rect(left,top,width,rowHeights[index],if(card.staff) d.c.green else d.c.line,12f,true)
                tile(card,left,top,d)
            }
            top+=rowHeights[index]+10
        }
        if(note.isNotEmpty()) d.text(note,x+20,top,w-40,12f,color=d.c.sub)
        return height
    }
}

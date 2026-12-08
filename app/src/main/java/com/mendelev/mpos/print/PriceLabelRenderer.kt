package com.mendelev.mpos.print

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.mendelev.mpos.data.local.PrinterConfiguration
import java.math.BigDecimal
import kotlin.math.roundToInt

internal data class PriceLabel(
    val name: String,
    val price: String,
    val sku: String,
    val establishment: String,
    val legalName: String,
    val address: String,
    val soldByWeight: Boolean=false,
)

internal object PriceLabelRenderer {
    private fun dots(mm: Float, dpi: Int) = (mm * dpi / 25.4f).roundToInt()

    fun encode(label: PriceLabel, printer: PrinterConfiguration): ByteArray {
        val dpi = printer.dpi.toInt()
        val printableWidth = printer.printWidth.toIntOrNull() ?: if (printer.paperWidth == "58") 384 else 576
        require(dots(60f, dpi) + 2 <= printableWidth && printer.paperWidth.toInt() >= 60) {
            "Для ценника 60 × 40 мм нужна печатная ширина 60 мм с полями для меток"
        }
        val cut = EscPosCommands.hex(printer.cutCommand)
        require(cut.isNotEmpty()) { "Настройте команду отрезки в настройках принтера" }
        val bitmap = render(label, dpi, printableWidth)
        try {
            // The raster advances 40 mm. Leave the final positioning to the printer's cut command.
            return EscPosCommands.hex(printer.initCommand) + ReceiptRenderer.raster(bitmap) + cut
        } finally {
            bitmap.recycle()
        }
    }

    private fun render(label: PriceLabel, dpi: Int, printableWidth: Int): Bitmap {
        require(label.sku.isNotBlank()) { "Укажите артикул и сохраните товар" }
        fun mm(value: Float) = dots(value, dpi)
        val width = mm(60f)
        val height = mm(40f)
        val offset = (printableWidth - width) / 2
        val qrSize = mm(21f)
        val qr = QRCodeWriter().encode(
            label.sku, BarcodeFormat.QR_CODE, qrSize, qrSize,
            mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"),
        )
        val bitmap = Bitmap.createBitmap(printableWidth, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val qrLeft = width - mm(2f) - qr.width
        val qrTop = mm(8f)
        val pixels = IntArray(qr.width * qr.height) { i ->
            if (qr[i % qr.width, i / qr.width]) Color.BLACK else Color.WHITE
        }
        bitmap.setPixels(pixels, 0, qr.width, offset + qrLeft, qrTop, qr.width, qr.height)

        val trimPaint = Paint().apply { color = Color.BLACK }
        val dash = mm(1.5f)
        val step = mm(3f)
        for (y in 0 until height step step) {
            val bottom = (y + dash).coerceAtMost(height).toFloat()
            for (x in listOf(offset, offset + width)) {
                canvas.drawRect(x.toFloat(), y.toFloat(), (x + 1).toFloat(), bottom, trimPaint)
            }
        }
        canvas.translate(offset.toFloat(), 0f)

        fun draw(text: String, x: Int, y: Int, available: Int, size: Float, lines: Int,
                 bold: Boolean = false, centered: Boolean = false) {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = mm(size).toFloat()
                typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            }
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, available)
                .setIncludePad(false)
                .setMaxLines(lines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setAlignment(if (centered) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
                .build()
            canvas.save()
            canvas.translate(x.toFloat(), y.toFloat())
            layout.draw(canvas)
            canvas.restore()
        }

        val left = mm(3f)
        val right = width - left
        val leftWidth = qrLeft - left
        val boldPaint = Paint().apply { typeface = Typeface.create("sans-serif", Typeface.BOLD) }
        fun fit(text: String, preferred: Float, available: Int): Float {
            boldPaint.textSize = mm(preferred).toFloat()
            return preferred * (available / boldPaint.measureText(text) * .98f).coerceAtMost(1f)
        }
        draw(label.name, left, mm(2.7f), right - left, fit(label.name, 4.7f, right - left).coerceAtLeast(3f), 1, bold = true)
        val price = BigDecimal(label.price).setScale(2).toPlainString().replace('.', ',')
        draw(price, left, mm(10.2f), leftWidth, fit(price, 14f, leftWidth), 1, bold = true)
        if(label.soldByWeight) draw("ЗА КГ", left, mm(25f), leftWidth, 3f, 1, bold = true)
        draw(label.sku, qrLeft, mm(28.7f), qr.width, fit(label.sku, 2.4f, qr.width).coerceAtLeast(1.7f),
            1, bold = true, centered = true)
        val ruleY = mm(31.8f).toFloat()
        canvas.drawLine(left.toFloat(), ruleY, right.toFloat(), ruleY, Paint().apply {
            color = Color.BLACK
            strokeWidth = mm(.25f).coerceAtLeast(1).toFloat()
        })
        draw(label.establishment, left, mm(33f), right - left, 2.5f, 1, bold = true)
        val details = listOf(label.legalName, label.address).filter(String::isNotBlank).joinToString(" · ")
        draw(details, left, mm(36f), right - left, 1.85f, 2)
        return bitmap
    }
}

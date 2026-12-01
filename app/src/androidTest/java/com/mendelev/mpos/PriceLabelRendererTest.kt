package com.mendelev.mpos

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.mendelev.mpos.data.local.PrinterConfiguration
import com.mendelev.mpos.print.PriceLabel
import com.mendelev.mpos.print.PriceLabelRenderer
import org.junit.Assert.*
import org.junit.Test

class PriceLabelRendererTest {
    private val label = PriceLabel("Чай с лимоном", "12.5", "ЧАЙ-42", "Кафе", "ООО Кафе", "Почтовая 6")

    @Test fun printsFortyMillimeterRasterWithTrimGuidesAndCut() {
        val payload = PriceLabelRenderer.encode(label, PrinterConfiguration(initCommand = ""))
        assertArrayEquals(byteArrayOf(29, 118, 48, 0, 72, 0, 64, 1), payload.copyOf(8))
        val endOfRaster = 8 + 72 * 320
        assertArrayEquals(byteArrayOf(29, 86, 66, 0), payload.copyOfRange(endOfRaster, payload.size))

        val pixels = IntArray(576 * 320) { pixel ->
            val mask = 128 shr (pixel % 8)
            if (payload[8 + pixel / 8].toInt() and mask != 0) 0xff000000.toInt() else 0xffffffff.toInt()
        }
        assertEquals(0xff000000.toInt(), pixels[48])
        assertEquals(0xff000000.toInt(), pixels[528])
        assertEquals(0xffffffff.toInt(), pixels[12 * 576 + 48])
        assertEquals(0xffffffff.toInt(), pixels[12 * 576 + 528])

        val luminance = RGBLuminanceSource(576, 320, pixels)
        val qrArea = luminance.crop(343, 63, 170, 170)
        assertEquals(label.sku, QRCodeReader().decode(BinaryBitmap(HybridBinarizer(qrArea))).text)
    }

    @Test fun usesTheConfiguredCutCommand() {
        val payload = PriceLabelRenderer.encode(label, PrinterConfiguration(initCommand = "", cutCommand = "1D,56,00"))
        assertArrayEquals(byteArrayOf(29, 86, 0), payload.copyOfRange(8 + 72 * 320, payload.size))
    }

    @Test fun refusesToClipTheLabelOnANarrowPrinter() {
        val failure = runCatching {
            PriceLabelRenderer.encode(label, PrinterConfiguration(paperWidth = "58"))
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
    }
}

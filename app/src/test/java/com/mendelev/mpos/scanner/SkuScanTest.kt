package com.mendelev.mpos.scanner

import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.workspace.WorkspaceProduct
import org.junit.Assert.*
import org.junit.Test

class SkuScanTest {
    @Test fun eachEnterCompletesOneScanAndIdenticalScansAreIndependent() {
        val frame = SkuScanFrame()
        repeat(2) { index ->
            assertNull(frame.push('A'.code, index * 1000L + 10, false))
            assertNull(frame.push('7'.code, index * 1000L + 20, false))
            assertEquals("A7", frame.push(0, index * 1000L + 30, true))
        }
        assertNull(frame.push(0, 2040, true))
    }

    @Test fun interruptedAndOversizedScansCannotMatchAShorterSku() {
        val frame = SkuScanFrame()
        frame.push('X'.code, 10, false)
        frame.push('A'.code, 500, false)
        assertNull(frame.push(0, 510, true))
        repeat(81) { frame.push('A'.code, 600L + it, false) }
        assertNull(frame.push(0, 700, true))
        frame.push('A'.code, 800, false)
        assertEquals("A", frame.push(0, 810, true))
    }

    @Test fun expiredScanCannotMatchItsTrailingCharacters() {
        val frame=SkuScanFrame()
        frame.push('X'.code,10,false)
        frame.expire()
        assertTrue(frame.hasInput)
        frame.push('A'.code,800,false)
        assertNull(frame.push(0,810,true))
        assertFalse(frame.hasInput)
        frame.push('A'.code,900,false)
        assertEquals("A",frame.push(0,910,true))
    }

    @Test fun catalogLookupDistinguishesUnknownAndDuplicateArticles() {
        val product=WorkspaceProduct("one","Чай","","2",1,"piece",sku="000123")
        val duplicate=product.copy(id="two")
        assertEquals(listOf(product),scannerMatches(listOf(product),"000123"))
        assertTrue(scannerMatches(listOf(product),"123").isEmpty())
        assertEquals(listOf(product,duplicate),scannerMatches(listOf(product,duplicate),"000123"))
        val draft=com.mendelev.mpos.feature.products.ProductDraft(
            details=com.mendelev.mpos.domain.catalog.ProductDetails(sku="000123"),dirty=true)
        assertEquals("000123",com.mendelev.mpos.feature.products.ProductDraft.parse(draft.json()).details?.sku)
    }

    @Test fun lookupUsesTheExactExistingArticleAndRejectsAmbiguousCodes() {
        val product = WorkspaceProduct("one", "Чай", "", "2", 1, "piece", sku = "TEA-01")
        assertEquals(product, scannerProduct(listOf(product), "TEA-01"))
        assertThrows(CatalogFailure::class.java) { scannerProduct(listOf(product), "tea-01") }
        assertThrows(CatalogFailure::class.java) {
            scannerProduct(listOf(product, product.copy(id = "two")), "TEA-01")
        }
    }
}

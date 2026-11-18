package com.mendelev.mpos.domain.catalog

import org.junit.Assert.*
import org.junit.Test

class CatalogPresentationTest {
    @Test fun searchMatchesWebCaseYoWhitespaceAndCategory() {
        assertTrue(CatalogPresentationRules.matches("Ёлка  2","Кофе"," елка 2 "))
        assertTrue(CatalogPresentationRules.matches("Капучино","Горячие напитки","ГОРЯЧИЕ\u00a0НАПИТКИ"))
        assertTrue(CatalogPresentationRules.matches("Йогурт","Десерты","ЙОГУРТ"))
        assertFalse(CatalogPresentationRules.matches("Чай","Напитки","кофе"))
        assertTrue(CatalogPresentationRules.compareNames("Товар 2","Товар 10")<0)
    }
    @Test fun metadataValidationAndFingerprintDoNotChangeLegacyCommands() {
        val base=ProductInput("p",null,"Чай",null,"2","1","0",null,true,"create")
        assertEquals(base.fingerprint(),base.copy(details=null).fingerprint())
        val edited=base.copy(details=ProductDetails(" A-1 "," заметка\nдля сотрудников ","☕" )).validated()
        assertEquals("A-1",edited.details!!.sku);assertEquals("заметка\nдля сотрудников",edited.details!!.note)
        assertNotEquals(base.fingerprint(),edited.fingerprint())
        assertTrue(runCatching {base.copy(details=ProductDetails(sku="x".repeat(81))).validated()}.isFailure)
        assertTrue(runCatching {base.copy(details=ProductDetails(note="x".repeat(2001))).validated()}.isFailure)
        assertTrue(runCatching {base.copy(details=ProductDetails(symbol="АБВГ")).validated()}.isFailure)
    }
    @Test fun compositeMarkupWarningUsesSeventyPercentAboveCostWithExactBoundary() {
        fun warning(price:String,cost:String="5")=CatalogPresentationRules.lowCompositeMarkup("composite",price.toBigDecimal(),cost.toBigDecimal())
        assertTrue(warning("8.49"));assertTrue(warning("8.499999999999"))
        assertFalse(warning("8.50"));assertFalse(warning("8.500000000001"));assertFalse(warning("10"))
        assertTrue(warning("0"))
        assertTrue(warning("0.016999999999","0.01"));assertFalse(warning("0.017","0.01"))
    }
    @Test fun simpleProductsAndUnavailableOrZeroCostsAreNotFlagged() {
        assertFalse(CatalogPresentationRules.lowCompositeMarkup("simple","1".toBigDecimal(),"5".toBigDecimal()))
        assertFalse(CatalogPresentationRules.lowCompositeMarkup("composite",null,"5".toBigDecimal()))
        assertFalse(CatalogPresentationRules.lowCompositeMarkup("composite","1".toBigDecimal(),null))
        assertFalse(CatalogPresentationRules.lowCompositeMarkup("composite","0".toBigDecimal(),"0".toBigDecimal()))
    }

}

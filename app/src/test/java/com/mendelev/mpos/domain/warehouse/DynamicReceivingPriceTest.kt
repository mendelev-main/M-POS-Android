package com.mendelev.mpos.domain.warehouse

import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.catalog.DynamicPrice
import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test

class DynamicReceivingPriceTest {
    private val product=ReceivingProduct("p","Товар","piece",1,1,"0","0",false,DynamicPrice("25","25"))
    private val direct=ReceivingLine(product,"1","piece","","piece","12.00",inputVat="2.00",wholesalePercent="0")

    @Test fun directPurchaseAddsActualInputVatOnce() {
        assertEquals(BigDecimal("14.50"),dynamicReceivingPrice(direct,BigDecimal.ONE))
        assertNull(dynamicReceivingPrice(direct.copy(product=product.copy(dynamicPrice=null)),BigDecimal.ONE))
    }

    @Test fun wholesaleUsesOnlyRemainingAllowance() {
        val line=direct.copy(total="13.80",inputVat="2.30",manufacturerPrice="10",wholesalePercent="15")
        assertEquals(BigDecimal("14.80"),dynamicReceivingPrice(line,BigDecimal.ONE))
        assertThrows(CatalogFailure::class.java) {dynamicReceivingPrice(line.copy(manufacturerPrice="11"),BigDecimal.ONE)}
        assertThrows(CatalogFailure::class.java) {dynamicReceivingPrice(line.copy(inputVat=""),BigDecimal.ONE)}
    }
}

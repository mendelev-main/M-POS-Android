package com.mendelev.mpos.domain.warehouse

import com.mendelev.mpos.domain.catalog.CatalogFailure
import org.junit.Assert.*
import org.junit.Test

class ReceivingScanTest {
    private fun product(unit: String)=ReceivingProduct("p","Товар",unit,1,1,"0","1",false)

    @Test fun scansCountPiecesAndConfiguredPacks() {
        val piece=receivingScanLine(product("piece"),false)
        val pack=ReceivingLine(product("kg"),"2","pack","500","g")
        assertEquals("1",receivingScanIncrement(piece))
        assertEquals("2",receivingScanQuantity(piece.copy(quantity="1"),"1"))
        assertEquals("1",receivingScanIncrement(pack))
        assertEquals("3",receivingScanQuantity(pack,"1"))
        assertNull(receivingScanIncrement(pack.copy(packSize="")))
    }

    @Test fun weightRequiresAmountAndKeepsDecimalPrecision() {
        val line=receivingScanLine(product("kg"),true).copy(quantity="0.12501")
        assertNull(receivingScanIncrement(line))
        assertEquals("0.25002",receivingScanQuantity(line,"0,12501"))
        assertThrows(CatalogFailure::class.java) {receivingScanQuantity(line,"0")}
        assertThrows(CatalogFailure::class.java) {receivingScanQuantity(line.copy(quantity="1,,"),"1")}
    }
    @Test fun pickerFindsPendingOrderAndMatchingStandaloneDrafts() {
        val p=product("piece")
        val requested=PurchaseLine(p.id,p.revision,p.name,p.unit,"1",p.unit)
        val purchase=PurchaseDraft("order-draft","supplier",1,"Поставка",listOf(requested))
        val order=PurchaseOrderRules.create("pending",purchase,1)
        val posted=order.copy(id="posted",status="received")
        val linked=ReceivingRules.open("linked-draft",order,listOf(p))
        val legacy=ReceivingDraft("old",null,lines=listOf(receivingScanLine(p,false)))
        val newer=legacy.copy(id="new",separateStandalone=true)
        val other=newer.copy(id="other",lines=emptyList())
        val records=listOf(linked,legacy,newer,other).map {ReceivingRecord(it.key,1,it)}
        val targets=receivingScanTargets(listOf(order,posted),records,p.id)
        assertEquals(listOf(order.id,legacy.key,newer.key),targets.map {it.key})
        assertEquals(linked,targets.first().draft)
        assertEquals(legacy,targets[1].draft)
    }
}

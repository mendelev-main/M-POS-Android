package com.mendelev.mpos

import com.mendelev.mpos.domain.warehouse.*
import com.mendelev.mpos.feature.purchasing.purchaseOrderViewText
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class PurchasePresentationTest {
    @Test fun reorderSamplesUseRollingMedianAndPreserveManualMinimum() {
        val first=PurchaseMinimumStock.sample(null,emptyList(),"3.0")!!
        assertEquals(listOf("3"),first)
        val second=PurchaseMinimumStock.sample("3",first,"2.5")!!
        val third=PurchaseMinimumStock.sample("2.75",second,"3.5")!!
        assertEquals("3",PurchaseMinimumStock.estimate(third))
        val next=PurchaseMinimumStock.sample("3",third,"1")!!
        assertEquals(listOf("2.5","3.5","1"),next)
        assertEquals("2.5",PurchaseMinimumStock.estimate(next))
        assertNull(PurchaseMinimumStock.sample("8",third,"1"))
        assertNull(PurchaseMinimumStock.sample("8",emptyList(),"1"))
        assertNull(PurchaseMinimumStock.sample(null,emptyList(),"0"))
    }

    @Test fun purchasingHighlightsStockAgainstTheMinimumAndItsTwentyPercentMargin() {
        val product=PurchaseProduct("p","Сыр",1,"kg","","9.99",minimumStock="10")
        assertEquals(PurchaseStockLevel.BELOW_MINIMUM,product.stockLevel())
        assertEquals(PurchaseStockLevel.NEAR_MINIMUM,product.copy(stock="10").stockLevel())
        assertEquals(PurchaseStockLevel.NEAR_MINIMUM,product.copy(stock="12").stockLevel())
        assertEquals(PurchaseStockLevel.NORMAL,product.copy(stock="12.0001").stockLevel())
        assertEquals(PurchaseStockLevel.NORMAL,product.copy(minimumStock=null).stockLevel())
    }

    @Test fun legacyPurchaseUnitsConvertForEditingWithoutChangingPhysicalQuantity() {
        val box=PurchaseLine("p",1,"Товар","piece","2","box","12","piece")
        val pack=PurchaseDraftRules.editableUnit(box)
        assertEquals("pack",pack.unit)
        assertEquals(PurchaseDraftRules.expected(box),PurchaseDraftRules.expected(pack))

        val bottle=box.copy(unit="bottle",packSize="1")
        val pieces=PurchaseDraftRules.editableUnit(bottle)
        assertEquals("piece",pieces.unit)
        assertEquals("2",pieces.quantity)
        assertEquals("",pieces.packSize)

        val byVolume=bottle.copy(stockUnit="l",packSize="500",contentUnit="ml")
        val liters=PurchaseDraftRules.editableUnit(byVolume)
        assertEquals("l",liters.unit)
        assertEquals("1",liters.quantity)
        assertEquals(0,PurchaseDraftRules.expected(byVolume)!!.compareTo(PurchaseDraftRules.expected(liters)))
        assertEquals("bottle",byVolume.unit)
    }

    @Test fun noteIsDurableAndChangesFingerprintButLegacyEmptyNotesRemainCompatible() {
        val legacy="""{"version":1,"draft":{"id":"d","supplierId":"s","supplierRevision":1,"supplierName":"Поставка","lines":[]}}"""
        val d=com.mendelev.mpos.data.local.PurchaseDraftCodec.decode(legacy)!!
        assertEquals("",d.note)
        val before=PurchaseCommand("c","owner",0,PurchaseAction.Save(d)).fingerprint()
        assertEquals(com.mendelev.mpos.domain.catalog.CatalogRules.fingerprint("purchase.draft.v1","owner",0,"save","d","s",1L,"Поставка"),before)
        val noted=d.copy(note="До 10:00\nПозвонить по прибытии")
        assertEquals(noted,com.mendelev.mpos.data.local.PurchaseDraftCodec.decode(com.mendelev.mpos.data.local.PurchaseDraftCodec.encodeWorking(noted)))
        assertNotEquals(before,PurchaseCommand("c","owner",0,PurchaseAction.Save(noted)).fingerprint())
    }
    @Test fun supplierCopyUsesHistoricalNamesUnitsAndLocalDateWithoutInternalAuditFields() {
        val draft=PurchaseDraft("draft","supplier",1,"Поставка",listOf(PurchaseLine("p",1,"Молоко","l","24","bottle","500","ml")))
        val order=PurchaseOrderRules.create("internal-order-id",draft,Instant.parse("2026-11-10T09:00:00Z").toEpochMilli())
        val text=purchaseOrderViewText(order,ZoneId.of("Europe/Moscow"))
        assertTrue(text.startsWith("Заказ поставщику: Поставка\nДата: 10.11.2026 12:00\n\n"))
        assertTrue(text.contains("1. Молоко — 24 бутылка × 500 мл"))
        assertTrue(text.endsWith("Просьба подтвердить наличие и сроки поставки."))
        assertFalse(text.contains(order.id));assertFalse(text.contains("Версия"));assertFalse(text.contains("UTC"))
        assertEquals(listOf("12"),order.expectedQuantities)
    }
}

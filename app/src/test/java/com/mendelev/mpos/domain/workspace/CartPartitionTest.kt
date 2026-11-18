package com.mendelev.mpos.domain.workspace

import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.sale.*
import com.mendelev.mpos.domain.loyalty.*
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class CartPartitionTest {
    private val graph=listOf(RecipeProduct.Simple("milk",QuantityUnit.L,BigDecimal("2")),
        RecipeProduct.Composite("drink",QuantityUnit.PIECE,BigDecimal("2"),listOf(RecipeComponent("milk",BigDecimal.ONE,QuantityUnit.L))))
    private val line=CartLine("line","drink","Напиток","10",true,"12","3","piece",
        listOf(ChosenOption("extra","Молоко","0.1","2")),listOf(RecipeRequest("drink",BigDecimal("2"),QuantityUnit.PIECE),RecipeRequest("milk",BigDecimal("0.1"),QuantityUnit.L)),
        mapOf("drink" to 1L,"milk" to 1L),sellingBasis="recipe-batch",comment="Без сахара",quotedPrice="12")
    private fun cart()=CurrentCart(listOf(line),graph,"source",123,OrderDetails(label="Стол 1",type="delivery",phone="123",customerName="Анна"))
    @Test fun partialTransferPreservesSnapshotsAndPhysicalReservationsAndMetadata() {
        val source=cart();val discount=SaleDiscount("percent","10","Скидка")
        val delivery=DeliveryCharge("d","Доставка",500,1)
        val result=CartPartitionRules.divide(source,mapOf("line" to "1"),"target","Чек 2",mapOf("line" to discount),delivery)
        val a=result.current.lines.single();val b=result.moved.lines.single()
        assertEquals("2",a.quantity);assertEquals("1",b.quantity);assertEquals("line",a.id);assertNotEquals(a.id,b.id)
        assertEquals(a.copy(id=b.id,quantity=b.quantity),b)
        assertEquals(line.requests,b.requests);assertEquals(line.options,b.options);assertEquals("12",b.quotedPrice)
        assertEquals(discount,b.discount);assertEquals(source.details.copy(deliveryTariff=delivery,deliveryEdited=true),result.current.details)
        assertEquals(OrderDetails(label="Чек 2"),result.moved.details);assertNull(result.moved.loyalty)
        val total=OrderReservations.total(listOf(result.current,result.moved))
        assertEquals(0,CartEngine.reserved(source).getValue("milk").compareTo(total.getValue("milk")))
        assertEquals("3",source.lines.single().quantity)
        assertEquals(result,CartPartitionRules.divide(source,mapOf("line" to "1"),"target","Чек 2",mapOf("line" to discount),delivery))
    }
    @Test fun wholeLinesAndFractionalQuantitiesStayExactAndPreviewCanBeEmpty() {
        val source=cart().copy(lines=listOf(line.copy(quantity="1.23456789",unit="l"),line.copy(id="other",quantity="1")))
        val result=CartPartitionRules.divide(source,mapOf("line" to "0.23456789","other" to "1"),"target","Новый")
        assertEquals("1",result.current.lines.single().quantity)
        assertEquals(listOf("0.23456789","1"),result.moved.lines.map {it.quantity})
        val preview=CartPartitionRules.divide(source,emptyMap(),"target","Новый",requireBoth=false)
        assertTrue(preview.moved.lines.isEmpty());assertEquals(source,preview.current)
    }
    @Test fun invalidOrEmptyPartitionsNeverMutateSource() {
        val source=cart()
        for(q in listOf(emptyMap(),mapOf("line" to "3"),mapOf("line" to "4"),mapOf("line" to "-1"),mapOf("line" to "0.0000000001"),mapOf("missing" to "1")))
            assertThrows(CatalogFailure::class.java) {CartPartitionRules.divide(source,q,"target","Новый")}
        assertThrows(CatalogFailure::class.java) {CartPartitionRules.divide(source,mapOf("line" to "1"),"source","Новый")}
        assertEquals("3",source.lines.single().quantity)
    }
    @Test fun customerStaysOnSourceAndSelectedRewardsRequireExplicitRemoval() {
        val selection=LoyaltySelection("a".repeat(64),LoyaltyCustomer("c","Анна","123"),emptyList())
        val source=cart().copy(loyalty=selection)
        val divided=CartPartitionRules.divide(source,mapOf("line" to "1"),"target","Новый")
        assertEquals(selection,divided.current.loyalty);assertNull(divided.moved.loyalty)
        assertThrows(CatalogFailure::class.java) {CartPartitionRules.divide(source.copy(loyalty=selection.copy(selected=setOf("gift"))),mapOf("line" to "1"),"target","Новый")}
    }
    @Test fun eachNewReceiptUsesExistingLineRoundingPolicy() {
        val source=cart().copy(lines=listOf(line.copy(unitPrice="0.05",quantity="2",discount=SaleDiscount("percent","10"))))
        val d=CartPartitionRules.divide(source,mapOf("line" to "1"),"target","Новый")
        fun total(c:CurrentCart)=SaleMoney.quote(c.lines.map {SaleLineInput(it.id,it.unitPrice,it.quantity,it.discount)}).total
        assertEquals(9L,total(source));assertEquals(10L,total(d.current)+total(d.moved))
    }
}

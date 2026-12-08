package com.mendelev.mpos.domain.workspace

import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.catalog.QuantityUnit
import com.mendelev.mpos.domain.catalog.RecipeProduct
import com.mendelev.mpos.domain.catalog.WeightSale
import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test

class WeightedCartTest {
    private val product = WorkspaceProduct("cheese", "Сыр", "", "32", 1, "kg", sellingBasis = WeightSale.BASIS)
    private val node = RecipeProduct.Simple("cheese", QuantityUnit.KG, BigDecimal("10"))
    private val action = CartAction.Add("cheese", 1, emptySet(), null, "line", weightGrams = "375")

    @Test fun smallKilogramBalanceSupportsOneGramMinimumAndExactReservation() {
        val stock = mapOf(product.id to BigDecimal("0.4"))
        val graph = listOf(node)
        val products = listOf(product)
        val empty = CurrentCart()
        assertEquals(ProductAvailability.AVAILABLE, WorkspaceAvailability(products, graph, empty, stock, emptyList()).status(product.id))
        val cart = CartEngine.apply(empty, action, products, graph, stock)
        assertEquals("0.375", cart.lines.single().quantity)
        assertEquals(0, BigDecimal("0.375").compareTo(CartEngine.reserved(cart).getValue(product.id)))
        assertThrows(CatalogFailure::class.java) {
            CartEngine.apply(cart, action.copy(lineId = "second", weightGrams = "26"), products, graph, stock)
        }
    }

    @Test fun revalidationKeepsGramsAndRefreshesTheKilogramPrice() {
        val stock = mapOf(product.id to BigDecimal.ONE)
        val cart = CartEngine.apply(CurrentCart(), action, listOf(product), listOf(node), stock)
        val updated = product.copy(price = "33", revision = 2)
        val fresh = CartRevalidator.refresh(cart, listOf(updated), listOf(node))
        assertEquals("0.375", fresh.lines.single().quantity)
        assertEquals("33", fresh.lines.single().unitPrice)
        assertEquals(cart.lines.single().id, fresh.lines.single().id)
        assertEquals(CartEngine.reserved(cart), CartEngine.reserved(fresh))
    }

    @Test fun rejectsFractionalGramsAndOnlineQuotes() {
        for (invalid in listOf("", "0", "1.5", "-1")) {
            assertThrows(CatalogFailure::class.java) { WeightSale.kilograms(invalid) }
        }
        assertThrows(CatalogFailure::class.java) {
            CartEngine.quoted(product.id, product.price, "online", listOf(product), listOf(node))
        }
    }
}

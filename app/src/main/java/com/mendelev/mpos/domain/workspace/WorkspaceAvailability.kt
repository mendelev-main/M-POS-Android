package com.mendelev.mpos.domain.workspace

import com.mendelev.mpos.domain.catalog.*
import java.math.BigDecimal
import java.util.concurrent.ConcurrentHashMap

enum class ProductAvailability { AVAILABLE, SHORTAGE, STALE, INVALID }

/** Immutable calculation snapshot with a bounded, thread-safe cache evaluated only for requested products. */
class WorkspaceAvailability(products: List<WorkspaceProduct>,graph: List<RecipeProduct>,cart: CurrentCart,
    balances: Map<String,BigDecimal>,parked: List<CurrentCart>) {
    private val byId=products.associateBy {it.id}
    private val recipeById=graph.associateBy {it.id}
    private val physicalCache=ConcurrentHashMap<String,String>()
    private val calculator=RecipeCalculator(graph)
    private val requests=CartEngine.requests(cart)
    private val stock=balances.toMap()
    private val reserved=OrderReservations.total(parked)
    private val stale=cart.lines.any {line->line.references.any {(id,revision)->byId[id]?.revision!=revision}}
    private val cache=ConcurrentHashMap<String,ProductAvailability>()
    val evaluatedProducts: Int get()=cache.size
    /** Physical warehouse label from pinned posDisplayStock, independent of sale reservations/negative-sale permission. */
    fun physicalStockLabel(id: String): String = physicalCache.computeIfAbsent(id) {
        runCatching {
            val recipe=recipeById.getValue(id)
            if(recipe is RecipeProduct.Simple) {
                if(recipe.noStockTracking) "∞" else CatalogRules.canonical(stock[id] ?: BigDecimal.ZERO).replace('.',',')
            } else {
                calculator.physicalPortions(RecipeRequest(id,BigDecimal.ONE,recipe.unit),stock)?.toPlainString() ?: "∞"
            }
        }.getOrDefault("—")
    }
    private val availableStock by lazy {
        val used=calculator.consumption(requests)
        (stock.keys+used.keys+reserved.keys).associateWith { id ->
            (stock[id] ?: BigDecimal.ZERO)-(used[id] ?: BigDecimal.ZERO)-(reserved[id] ?: BigDecimal.ZERO)
        }
    }
    fun availableStockLabel(id: String): String = runCatching {
        val recipe=recipeById.getValue(id)
        if(recipe is RecipeProduct.Simple) {
            if(recipe.noStockTracking) "∞" else CatalogRules.canonical(availableStock[id] ?: BigDecimal.ZERO).replace('.',',')
        } else calculator.physicalPortions(RecipeRequest(id,BigDecimal.ONE,recipe.unit),availableStock)?.toPlainString() ?: "∞"
    }.getOrDefault("—")
    fun status(id: String): ProductAvailability {
        val p=byId[id] ?: return ProductAvailability.INVALID
        return cache.computeIfAbsent(id) {
            if(stale) ProductAvailability.STALE
            else runCatching {
                val minimum=if(p.sellingBasis==WeightSale.BASIS) RecipeRequest(p.id,BigDecimal.ONE,QuantityUnit.G)
                    else RecipeRequest(p.id,BigDecimal.ONE,quantityUnit(p.unit))
                if(calculator.shortages(requests+minimum,stock,reserved).isEmpty()) ProductAvailability.AVAILABLE
                else ProductAvailability.SHORTAGE
            }.getOrDefault(ProductAvailability.INVALID)
        }
    }
}

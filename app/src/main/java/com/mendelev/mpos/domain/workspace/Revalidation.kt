package com.mendelev.mpos.domain.workspace

import com.mendelev.mpos.domain.catalog.*
import java.math.BigDecimal

data class CartRevalidation(val before: CurrentCart, val after: CurrentCart,
    val oldConsumption: Map<String,BigDecimal>, val newConsumption: Map<String,BigDecimal>, val token: String)

/** Preview is pure. Confirmation recomputes it inside the same transaction as the write. */
object CartRevalidator {
    private fun wholeRecipeBecomesOnePiece(old: CartLine,p: WorkspaceProduct,before: List<RecipeProduct>,after: List<RecipeProduct>): Boolean {
        if(old.sellingBasis!="recipe-batch" || p.sellingBasis!="recipe-batch" || p.unit!="piece") return false
        val previous=before.find {it.id==old.productId} as? RecipeProduct.Composite ?: return false
        val next=after.find {it.id==p.id} as? RecipeProduct.Composite ?: return false
        val request=old.requests.firstOrNull() ?: return false
        return previous.unit.dimension=="mass" && previous.unit==quantityUnit(old.unit) && next.unit==QuantityUnit.PIECE &&
            next.yield.compareTo(BigDecimal.ONE)==0 && request.productId==old.productId && request.unit==previous.unit && request.quantity.compareTo(previous.yield)==0
    }
    /** Refresh unpaid snapshots without posting stock or payment movements. */
    fun refresh(cart: CurrentCart, products: List<WorkspaceProduct>, graph: List<RecipeProduct>): CurrentCart {
        val lines=cart.lines.map { old ->
            val p=products.find {it.id==old.productId} ?: throw CatalogFailure("reference","Товар ${old.name} больше не существует")
            val saleUnit=if(p.sellingBasis==WeightSale.BASIS) WeightSale.UNIT else p.unit
            if((saleUnit!=old.unit || p.sellingBasis!=old.sellingBasis) && !wholeRecipeBecomesOnePiece(old,p,cart.graph,graph)) throw CatalogFailure("unit","Изменилась единица товара ${old.name}. Удалите позицию и добавьте заново")
            if(old.quotedPrice!=null) return@map CartEngine.quoted(p.id,old.quotedPrice,old.id,products,graph,old.options.map {it.id}.toSet())
                .copy(name=old.name,quantity=old.quantity,comment=old.comment,discountId=old.discountId,discount=old.discount,discountEdited=old.discountEdited)
            val manual=if(p.price.toBigDecimal().signum()==0) {
                if(old.manual!=true) throw CatalogFailure("price","Для ${p.name} теперь требуется ручная цена. Добавьте позицию заново")
                old.basePrice
            } else null
            CartEngine.configure(CartAction.Add(p.id,p.revision,old.options.map {it.id}.toSet(),manual,old.id,if(old.soldByWeight) WeightSale.grams(old.quantity) else null),products,graph)
                .copy(quantity=old.quantity,comment=old.comment,discountId=old.discountId,discount=old.discount,discountEdited=old.discountEdited)
        }
        val needed=lines.flatMap {it.references.keys}.toSet()
        return cart.copy(lines=lines,graph=graph.filter {it.id in needed})
    }
    fun preview(cart: CurrentCart, products: List<WorkspaceProduct>, graph: List<RecipeProduct>,
        balances: Map<String,BigDecimal>, otherReservations: Map<String,BigDecimal>): CartRevalidation {
        if(cart.lines.isEmpty()) throw CatalogFailure("empty","Заказ пуст")
        val next=refresh(cart,products,graph)
        fun composition(value: CurrentCart)=RecipeCalculator(value.graph.map {
            if(it is RecipeProduct.Simple) it.copy(noStockTracking=false) else it
        }).consumption(CartEngine.requests(value))
        val oldConsumption=composition(cart);val newConsumption=composition(next)
        val shortage=RecipeCalculator(next.graph).shortages(CartEngine.requests(next),balances,otherReservations).firstOrNull()
        if(shortage!=null) throw CatalogFailure("stock","Недостаточно остатка: ${products.find {it.id==shortage.productId}?.name ?: shortage.productId}. Уменьшите количество или исправьте заказ")
        fun quantities(values: Map<String,BigDecimal>)=CatalogRules.fingerprint(*values.toSortedMap().flatMap {(id,q)->listOf(id,CatalogRules.canonical(q))}.toTypedArray())
        // Include full snapshots, not just total: recipe, option and revision changes require another review.
        val token=CatalogRules.fingerprint(cart.toString(),next.toString(),quantities(balances),quantities(otherReservations))
        return CartRevalidation(cart,next,oldConsumption,newConsumption,token)
    }
}

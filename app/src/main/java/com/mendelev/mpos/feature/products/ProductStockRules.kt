package com.mendelev.mpos.feature.products

import com.mendelev.mpos.data.local.recipeSnapshot
import com.mendelev.mpos.domain.catalog.*
import java.math.BigDecimal

/** Editor quantities stay physical; a composite ingredient is not a count of its recipes. */
internal object ProductStockRules {
    fun convertStock(draft: ProductDraft, next: String, rawFactor: String): ProductDraft {
        val factor=CatalogRules.decimal(rawFactor,12,"Коэффициент пересчёта").toBigDecimal()
        if(factor.signum()<=0) throw CatalogFailure("unit","Укажите количество больше нуля")
        fun scaled(raw: String, label: String): String {
            if(raw.isBlank()) return ""
            val quantity=raw.trim().replace(',','.').toBigDecimalOrNull()
                ?: throw CatalogFailure("unit","Исправьте значение «$label»")
            val result=CatalogRules.canonical(quantity*factor)
            CatalogRules.decimal(result.removePrefix("-"),12,label)
            return result
        }
        val cost=CatalogRules.decimal(draft.cost,12,"Себестоимость").toBigDecimal()
        val details=draft.details?.copy(purchaseContentUnit=null,
            sellingBasis=draft.details.sellingBasis?.takeUnless {it==WeightSale.BASIS && quantityUnit(next).dimension!="mass"})
        val pack=draft.packSize.takeIf {draft.purchaseLabel in setOf("pack","box","bottle")}
        val oldPackUnit=quantityUnit(draft.details?.purchaseContentUnit ?: draft.displayUnit)
        val packInDisplay=pack?.takeIf(String::isNotBlank)?.let {
            CatalogRules.canonical(oldPackUnit.convert(it.replace(',','.').toBigDecimal(),quantityUnit(draft.displayUnit)))
        }.orEmpty()
        return draft.copy(unit=next,displayUnit=next,stock=scaled(draft.stock,"Остаток"),stockEdited=true,
            cost=CatalogRules.canonical(cost.divide(factor,12,java.math.RoundingMode.HALF_EVEN)),
            minimumStock=scaled(draft.minimumStock,"Минимальный остаток"),
            purchaseLabel=if(pack!=null) draft.purchaseLabel else "",
            packSize=scaled(packInDisplay,"Упаковка"),details=details,unitChangeConfirmed=true)
    }

    fun changeWeightSale(draft: ProductDraft, enabled: Boolean): ProductDraft {
        val details=(draft.details ?: ProductDetails()).copy(sellingBasis=if(enabled) WeightSale.BASIS else null)
        if(!enabled || draft.expectedRevision!=null || quantityUnit(draft.unit).dimension=="mass") {
            return draft.copy(details=details)
        }
        val purchaseLabel=draft.purchaseLabel.takeIf {it in setOf("pack","box","bottle")}.orEmpty()
        return draft.copy(unit=WeightSale.UNIT,displayUnit=WeightSale.UNIT,purchaseLabel=purchaseLabel,
            details=details.copy(purchaseContentUnit=null))
    }

    /** One complete mass-based recipe becomes one piece; ingredient quantities stay physical. */
    fun changeYieldUnit(d: ProductDraft,next: String): ProductDraft {
        val onePiece=d.type=="composite" && quantityUnit(d.unit).dimension=="mass" && next=="piece"
        return d.copy(unit=next,displayUnit=next,recipeYield=if(onePiece) "1" else d.recipeYield,
            details=(d.details ?: ProductDetails()).copy(recipeYieldManual=true))
    }
    fun inferYield(d: ProductDraft): ProductDraft {
        if(d.type!="composite" || d.details?.recipeYieldManual==true || d.expectedRevision!=null && d.details?.recipeYieldManual==null || d.components.isEmpty()) return d
        return runCatching {
            val dimensions=d.components.map {quantityUnit(it.unit).dimension}.distinct()
            if(dimensions.size!=1) return d
            val unit=when(quantityUnit(d.components.first().unit)) {
                QuantityUnit.KG,QuantityUnit.G->"g"
                QuantityUnit.L,QuantityUnit.ML->"ml"
                else->"piece"
            }
            val total=d.components.fold(BigDecimal.ZERO) {sum,c->
                val q=c.quantity.replace(',','.').toBigDecimal();require(q.signum()>0)
                sum+quantityUnit(c.unit).convert(q,quantityUnit(unit))
            }
            require(total.stripTrailingZeros().scale()<=12)
            d.copy(unit=unit,displayUnit=unit,recipeYield=CatalogRules.canonical(total))
        }.getOrDefault(d)
    }
    fun add(d: ProductDraft,id: String,state: CatalogUi): ProductDraft {
        if(id==d.id) throw CatalogFailure("cycle","Рецептура содержит цикл")
        val p=state.products.single {it.product.id==id}.product
        val children=state.components.groupBy {it.ownerId}
        val completed=mutableSetOf<String>()
        fun visit(current: String,path: Set<String>) {
            if(current==d.id || current in path || path.size>=64) throw CatalogFailure("cycle","Рецептура содержит цикл")
            if(current in completed) return
            children[current].orEmpty().forEach {visit(it.productId,path+current)}
            completed.add(current)
        }
        visit(id,emptySet())
        val index=d.components.indexOfFirst {it.productId==id}
        val rows=if(index<0) d.components+IngredientInput(id,"1",p.unit) else d.components.mapIndexed {i,c->
            if(i!=index) c else c.copy(quantity=CatalogRules.canonical(c.quantity.replace(',','.').toBigDecimal()+quantityUnit(p.unit).convert(BigDecimal.ONE,quantityUnit(c.unit))))
        }
        return inferYield(d.copy(components=rows))
    }
    fun changeUnit(c: IngredientInput,next: String)=c.copy(unit=next,quantity=CatalogRules.canonical(quantityUnit(c.unit).convert(c.quantity.replace(',','.').toBigDecimal(),quantityUnit(next))))
    fun lineCost(c: IngredientInput,state: CatalogUi): BigDecimal = RecipeCalculator(recipeSnapshot(state.products.map {it.product},state.components))
        .cost(listOf(RecipeRequest(c.productId,c.quantity.replace(',','.').toBigDecimal(),quantityUnit(c.unit))))
    fun totalCost(d: ProductDraft,state: CatalogUi): BigDecimal = RecipeCalculator(recipeSnapshot(state.products.map {it.product},state.components))
        .cost(d.components.map {RecipeRequest(it.productId,it.quantity.replace(',','.').toBigDecimal(),quantityUnit(it.unit))})
    fun packInput(d: ProductDraft): String?=if(d.packSize.isBlank()) null else CatalogRules.canonical(
        quantityUnit(d.details?.purchaseContentUnit ?: d.displayUnit).convert(CatalogRules.decimal(d.packSize,12,"Упаковка").toBigDecimal(),quantityUnit(d.displayUnit)))
}

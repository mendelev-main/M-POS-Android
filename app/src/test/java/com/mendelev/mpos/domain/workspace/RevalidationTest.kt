package com.mendelev.mpos.domain.workspace

import com.mendelev.mpos.domain.catalog.*
import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test

class RevalidationTest {
    private fun batchFixture(unit:String="g",output:String="300"):Pair<List<WorkspaceProduct>,List<RecipeProduct>> {
        val ps=listOf(WorkspaceProduct("meal","Блюдо","","12",1,unit,sellingBasis="recipe-batch"),WorkspaceProduct("milk","Молоко","","1",1,"kg"))
        val gs=listOf(RecipeProduct.Composite("meal",quantityUnit(unit),output.toBigDecimal(),listOf(RecipeComponent("milk",BigDecimal("0.3"),QuantityUnit.KG))),RecipeProduct.Simple("milk",QuantityUnit.KG,BigDecimal.ONE))
        return ps to gs
    }
    @Test fun fullRecipeMassToPieceKeepsTwoPortionsExtrasPriceAndPhysicalReservations() {
        for((unit,output) in listOf("g" to "300","kg" to "0.3")) {
            val (ps,gs)=batchFixture(unit,output)
            val groups=listOf(ModifierGroupInput("options","Молоко","0","1",listOf(ModifierOptionInput("extra","milk",quantity="0.05",priceDelta="1"))))
            val products=ps.map {if(it.id=="meal") it.copy(groups=groups) else it}
            val initial=CartEngine.apply(CurrentCart(sessionId="session",details=OrderDetails("Стол 2")),CartAction.Add("meal",1,setOf("extra"),null,"meal-line"),products,gs,mapOf("milk" to BigDecimal.TEN))
            val old=initial.copy(lines=initial.lines.map {it.copy(quantity="2",comment="Без сахара",discountId="discount",discount=com.mendelev.mpos.domain.sale.SaleDiscount("percent","10"),discountEdited=true)})
            val nextProducts=products.map {if(it.id=="meal") it.copy(unit="piece",revision=2) else it}
            val nextGraph=gs.map {if(it is RecipeProduct.Composite) it.copy(unit=QuantityUnit.PIECE,yield=BigDecimal.ONE) else it}
            val next=CartRevalidator.refresh(old,nextProducts,nextGraph)
            val line=next.lines.single();val before=old.lines.single()
            assertEquals("2",line.quantity);assertEquals("piece",line.unit);assertEquals(before.id,line.id)
            assertEquals(before.comment,line.comment);assertEquals(before.discount,line.discount);assertEquals(before.options,line.options)
            assertEquals(before.unitPrice,line.unitPrice);assertEquals(old.details,next.details);assertEquals(old.sessionId,next.sessionId)
            assertEquals(0,CartEngine.total(old).compareTo(CartEngine.total(next)))
            assertEquals(0,CartEngine.reserved(old).getValue("milk").compareTo(CartEngine.reserved(next).getValue("milk")))
            assertEquals(next,CartRevalidator.refresh(next,nextProducts,nextGraph))
        }
    }
    @Test fun recipeUnitRefreshKeepsWebsiteQuotedPrice() {
        val (products,gs)=batchFixture()
        val old=CurrentCart(lines=listOf(CartEngine.quoted("meal","9.50","quoted",products,gs).copy(quantity="3")),graph=gs)
        val nextProducts=products.map {if(it.id=="meal") it.copy(unit="piece",revision=2,price="20") else it}
        val nextGraph=gs.map {if(it is RecipeProduct.Composite) it.copy(unit=QuantityUnit.PIECE,yield=BigDecimal.ONE) else it}
        val next=CartRevalidator.refresh(old,nextProducts,nextGraph).lines.single()
        assertEquals("3",next.quantity);assertEquals("9.5",next.quotedPrice);assertEquals("9.5",next.unitPrice);assertEquals("piece",next.unit)
    }
    @Test fun unitExceptionDoesNotAllowWeightedSalesOtherBasesOrNonUnitPieceOutput() {
        val (ps,gs)=batchFixture()
        val line=CartEngine.apply(CurrentCart(),CartAction.Add("meal",1,emptySet(),null,"line"),ps,gs,mapOf("milk" to BigDecimal.TEN))
        val nextProducts=ps.map {if(it.id=="meal") it.copy(unit="piece",revision=2) else it}
        val nextGraph=gs.map {if(it is RecipeProduct.Composite) it.copy(unit=QuantityUnit.PIECE,yield=BigDecimal.ONE) else it}
        reject {CartRevalidator.refresh(line,nextProducts.map {if(it.id=="meal") it.copy(sellingBasis="stock-unit") else it},nextGraph)}
        reject {CartRevalidator.refresh(line.copy(lines=line.lines.map {it.copy(sellingBasis="stock-unit")}),nextProducts,nextGraph)}
        reject {CartRevalidator.refresh(line,nextProducts,nextGraph.map {if(it is RecipeProduct.Composite) it.copy(yield=BigDecimal("2")) else it})}
        reject {CartRevalidator.refresh(line.copy(lines=line.lines.map {it.copy(requests=it.requests.map {r->r.copy(quantity=BigDecimal.ONE)})}),nextProducts,nextGraph)}
    }
    private val products=listOf(WorkspaceProduct("p","Чай","","2",1,"piece"))
    private val graph=listOf(RecipeProduct.Simple("p",QuantityUnit.PIECE,BigDecimal.ONE))
    private val balances=mapOf("p" to BigDecimal.TEN)
    private fun cart(ps: List<WorkspaceProduct> = products,manual: String? = null)=CartEngine.apply(CurrentCart(sessionId="owner",createdAt=123,details=OrderDetails("Стол")),
        CartAction.Add("p",1,emptySet(),manual,"line"),ps,graph,balances)
    private fun reject(block: () -> Unit) {try {block();fail("Expected refusal")} catch(_:CatalogFailure) {}}
    @Test fun automaticRefreshPreservesExtrasAndUpdatesSnapshotWithoutSpendingStock() {
        val old=cart().let {it.copy(lines=it.lines.map {l->l.copy(comment="Без сахара",discountId="d",discountEdited=true)})}
        val ps=products.map {it.copy(price="3",revision=2)}
        val next=CartRevalidator.refresh(old,ps,graph)
        assertEquals("3",next.lines.single().unitPrice)
        assertEquals("Без сахара",next.lines.single().comment)
        assertEquals("d",next.lines.single().discountId)
        assertTrue(next.lines.single().discountEdited)
        assertEquals(CartEngine.reserved(old),CartEngine.reserved(next))
        assertEquals(next,CartRevalidator.refresh(next,ps,graph))
    }
    @Test fun previewPreservesIdentityQuantityAndMetadataWithoutChangingOriginal() {
        val old=cart().let {it.copy(lines=it.lines.map {line->line.copy(quantity="0.5")})}
        val next=products.map {it.copy(name="Новый чай",price="3",revision=2)}
        val plan=CartRevalidator.preview(old,next,graph,balances,emptyMap())
        assertEquals(BigDecimal("1.5"),CartEngine.total(plan.after));assertEquals(BigDecimal("1.0"),CartEngine.total(old))
        assertEquals("line",plan.after.lines.single().id);assertEquals("0.5",plan.after.lines.single().quantity)
        assertEquals(old.details,plan.after.details);assertEquals(old.sessionId,plan.after.sessionId);assertEquals(123L,plan.after.createdAt)
        assertFalse(CartEngine.stale(plan.after.lines.single(),next));assertEquals("Чай",old.lines.single().name)
    }
    @Test fun manualPriceIsRetainedOnlyWhileManualModeIsStillApplicable() {
        val manualProducts=products.map {it.copy(price="0")};val old=cart(manualProducts,"7")
        assertEquals("7",CartRevalidator.preview(old,manualProducts,graph,balances,emptyMap()).after.lines.single().unitPrice)
        assertEquals("2",CartRevalidator.preview(old,products,graph,balances,emptyMap()).after.lines.single().unitPrice)
        reject {CartRevalidator.preview(cart(),manualProducts,graph,balances,emptyMap())}
        reject {CartRevalidator.preview(cart(),products.map {it.copy(unit="kg")},graph,balances,emptyMap())}
    }
    @Test fun stockAndParkedReserveAreCheckedTogetherAndTokenChangesAfterRelevantEdits() {
        val old=cart();val first=CartRevalidator.preview(old,products,graph,balances,emptyMap())
        reject {CartRevalidator.preview(old,products,graph,balances,mapOf("p" to BigDecimal.TEN))}
        val changed=CartRevalidator.preview(old,products,graph,balances,mapOf("p" to BigDecimal.ONE))
        assertNotEquals(first.token,changed.token)
        assertNotEquals(first.token,CartRevalidator.preview(old,products.map {it.copy(revision=2)},graph,balances,emptyMap()).token)
        val negative=graph.map {(it as RecipeProduct.Simple).copy(allowNegativeStock=true)}
        CartRevalidator.preview(old,products,negative,mapOf("p" to BigDecimal.ZERO),mapOf("p" to BigDecimal.TEN))
    }
    @Test fun missingSelectedOptionOrNewRequiredGroupNeverSilentlyChangesConfiguration() {
        val old=cart().let {it.copy(lines=it.lines.map {line->line.copy(options=listOf(ChosenOption("gone","Молоко","1","1")))})}
        reject {CartRevalidator.preview(old,products,graph,balances,emptyMap())}
        reject {CartRevalidator.preview(cart(),emptyList(),graph,balances,emptyMap())}
    }
    @Test fun recipeAndModifierChangesRecomputePhysicalConsumptionWithoutRoundingToThousandths() {
        val ps=products+WorkspaceProduct("milk","Молоко","","1",1,"kg")
        val groups=listOf(ModifierGroupInput("g","Добавки","0","1",listOf(ModifierOptionInput("o","milk",quantity="0.0004",priceDelta="0.5"))))
        val configured=ps.map {if(it.id=="p") it.copy(groups=groups) else it}
        val gs=listOf(RecipeProduct.Composite("p",QuantityUnit.PIECE,BigDecimal.ONE,listOf(RecipeComponent("milk",BigDecimal("0.0004"),QuantityUnit.KG))),RecipeProduct.Simple("milk",QuantityUnit.KG,BigDecimal.ONE))
        val stock=mapOf("milk" to BigDecimal.ONE)
        val old=CartEngine.apply(CurrentCart(sessionId="owner"),CartAction.Add("p",1,setOf("o"),null,"line"),configured,gs,stock)
        val changed=gs.map {if(it is RecipeProduct.Composite) it.copy(components=listOf(RecipeComponent("milk",BigDecimal("0.0008"),QuantityUnit.KG))) else it}
        val plan=CartRevalidator.preview(old,configured.map {it.copy(revision=2)},changed,stock,emptyMap())
        assertEquals(0,BigDecimal("0.0008").compareTo(plan.oldConsumption.getValue("milk")))
        assertEquals(0,BigDecimal("0.0012").compareTo(plan.newConsumption.getValue("milk")))
        assertEquals("2.5",plan.after.lines.single().unitPrice)
        val untracked=changed.map {if(it is RecipeProduct.Simple) it.copy(noStockTracking=true) else it}
        val untrackedPlan=CartRevalidator.preview(old,configured,untracked,emptyMap(),emptyMap())
        assertEquals(plan.newConsumption,untrackedPlan.newConsumption)
        assertTrue(CartEngine.reserved(untrackedPlan.after).isEmpty())
    }

}

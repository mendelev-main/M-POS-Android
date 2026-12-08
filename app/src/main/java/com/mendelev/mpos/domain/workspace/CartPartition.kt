package com.mendelev.mpos.domain.workspace

import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.catalog.CatalogRules
import com.mendelev.mpos.domain.sale.DeliveryCharge
import com.mendelev.mpos.domain.sale.SaleDiscount
import java.math.BigDecimal
import java.util.UUID

data class CartPartition(val current:CurrentCart,val moved:CurrentCart)

/** Redistributes quantities only; recipes/options/prices stay frozen and stock never moves. */
object CartPartitionRules {
    fun divide(cart:CurrentCart,quantities:Map<String,String>,newSession:String,label:String,
        discounts:Map<String,SaleDiscount> = emptyMap(),delivery:DeliveryCharge?=null,requireBoth:Boolean=true):CartPartition {
        fun invalid(message:String):Nothing=throw CatalogFailure("partition",message)
        if(cart.sessionId.isBlank() || newSession.isBlank() || newSession.length>100 || newSession.any {it.isISOControl()} || cart.sessionId==newSession) invalid("Не удалось создать отдельный чек")
        if(cart.lines.isEmpty()) invalid("В текущем чеке нет товаров")
        val lineIds=cart.lines.map {it.id}.toSet()
        if(lineIds.size!=cart.lines.size) invalid("Позиции чека повреждены")
        if(!cart.loyalty?.selected.isNullOrEmpty()) invalid("Перед разделением отмените выбранные подарки клиента")
        if(quantities.keys.any {it !in lineIds}) invalid("Состав чека изменился. Откройте разделение заново")
        val left=mutableListOf<CartLine>();val right=mutableListOf<CartLine>()
        cart.lines.forEach {original->
            val frozen=original.discount ?: discounts[original.id]
            val line=if(frozen!=null) original.copy(discount=frozen,discountEdited=true) else original
            val available=CatalogRules.decimal(line.quantity,9,"Количество").toBigDecimal()
            if(available.signum()<=0) invalid("Некорректное количество в чеке")
            val moved=quantities[line.id]?.let {CatalogRules.decimal(it,if(line.soldByWeight) 3 else 9,"Количество").toBigDecimal()} ?: BigDecimal.ZERO
            if(moved.signum()<0 || moved>available) invalid("Количество должно быть от нуля до ${line.quantity}")
            val remaining=available-moved
            if(remaining.signum()>0) left+=line.copy(quantity=CatalogRules.canonical(remaining))
            if(moved.signum()>0) right+=line.copy(id=UUID.nameUUIDFromBytes("$newSession:${line.id}".toByteArray(Charsets.UTF_8)).toString(),quantity=CatalogRules.canonical(moved))
        }
        if(requireBoth && (left.isEmpty() || right.isEmpty())) invalid("В каждом чеке должна остаться хотя бы одна позиция")
        val details=if(cart.details.type=="delivery" && delivery!=null) cart.details.copy(deliveryTariff=delivery,deliveryEdited=true) else cart.details
        return CartPartition(cart.copy(lines=left,details=details),CurrentCart(lines=right,graph=cart.graph,
            sessionId=newSession,createdAt=cart.createdAt,details=OrderRules.details(OrderDetails(label=label))))
    }
}

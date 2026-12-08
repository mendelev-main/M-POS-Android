package com.mendelev.mpos.domain.warehouse

import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.catalog.DynamicPrice
import java.math.BigDecimal
import java.math.RoundingMode

fun dynamicReceivingPrice(line: ReceivingLine, quantity: BigDecimal): BigDecimal? {
    val rule=line.product.dynamicPrice ?: return null
    val gross=ReceivingRules.lineTotal(line)?.let {BigDecimal.valueOf(it,2)}
        ?: throw CatalogFailure("price","Укажите сумму с НДС для «${line.product.name}»")
    val vat=ReceivingRules.money(line.inputVat)?.let {BigDecimal.valueOf(it,2)}
        ?: throw CatalogFailure("price","Укажите сумму НДС по ТТН для «${line.product.name}»")
    val wholesale=DynamicPrice.percent(line.wholesalePercent)
    val limit=DynamicPrice.percent(rule.limit)
    val net=gross-vat
    if(net.signum()<=0 || wholesale>limit)
        throw CatalogFailure("price","Проверьте сумму НДС и предел надбавки для «${line.product.name}»")
    val own=DynamicPrice.percent(rule.desired).min(limit-wholesale)
    val factor=BigDecimal.ONE+wholesale.movePointLeft(2)
    if(wholesale.signum()==0 && line.manufacturerPrice.isBlank())
        return (gross+net*own.movePointLeft(2)).divide(quantity,2,RoundingMode.DOWN)
    val base=PurchaseDraftRules.number(line.manufacturerPrice)?.takeIf {it.signum()>0}
        ?: throw CatalogFailure("price","Укажите отпускную цену производителя для «${line.product.name}»")
    if((base*quantity*factor-net).abs()>BigDecimal("0.01"))
        throw CatalogFailure("price","Сумма ТТН не совпадает с отпускной ценой и надбавкой для «${line.product.name}»")
    val ceiling=base*quantity*(BigDecimal.ONE+limit.movePointLeft(2))+vat
    return (gross+base*quantity*own.movePointLeft(2)).min(ceiling).divide(quantity,2,RoundingMode.DOWN)
}

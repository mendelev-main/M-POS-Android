package com.mendelev.mpos.domain.catalog

import java.math.BigDecimal

object WeightSale {
    const val BASIS = "weight-kg"
    const val UNIT = "kg"

    fun validate(type: String, unit: QuantityUnit, price: String) {
        if (type != "simple" || unit.dimension != "mass") {
            throw CatalogFailure("basis", "Продажа на вес доступна простым товарам с остатком в граммах или килограммах")
        }
        if (price.toBigDecimal().signum() <= 0) throw CatalogFailure("Цена", "Укажите цену за килограмм больше нуля")
    }

    fun kilograms(grams: String): String {
        val quantity = CatalogRules.decimal(grams, 0, "Вес").toBigDecimal()
        if (quantity.signum() <= 0) throw CatalogFailure("quantity", "Введите вес больше нуля")
        return CatalogRules.canonical(quantity.movePointLeft(3))
    }

    fun grams(kilograms: String): String = CatalogRules.canonical(kilograms.toBigDecimal().movePointRight(3))

    fun quantity(kilograms: String): String = kilograms(grams(CatalogRules.decimal(kilograms, 3, "Вес")))
}

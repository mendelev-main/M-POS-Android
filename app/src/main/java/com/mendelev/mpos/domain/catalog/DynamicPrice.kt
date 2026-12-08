package com.mendelev.mpos.domain.catalog

import java.math.BigDecimal

/** Domestic regulated resale by an individual entrepreneur without output VAT. */
data class DynamicPrice(val limit: String,val desired: String) {
    fun validated(): DynamicPrice {
        percent(limit)
        percent(desired)
        return this
    }

    companion object {
        fun percent(raw: String): BigDecimal {
            val value=raw.trim().replace(',','.').toBigDecimalOrNull()
            if(raw.length>24 || value==null || value.signum()<0 || value.scale() !in 0..6 || value>BigDecimal("1000"))
                throw CatalogFailure("price","Укажите корректный процент надбавки")
            return value
        }
    }
}

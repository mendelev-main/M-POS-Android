package com.mendelev.mpos.domain.management

enum class IndirectExpensePeriod { SHIFT, MONTH }

data class IndirectExpense(val id: String,val name: String,val amountMinor: Long,val period: IndirectExpensePeriod) {
    fun validated(): IndirectExpense {
        val title = name.trim()
        require(id.isNotBlank() && id.length<=100 && id.none { it.isISOControl() }) {"Некорректный идентификатор расхода"}
        require(title.isNotEmpty() && title.length<=120 && title.none { it.isISOControl() }) {"Введите название расхода до 120 символов"}
        require(amountMinor in 1..99_999_999_999L) {"Введите положительную сумму расхода"}
        return copy(name=title)
    }
}

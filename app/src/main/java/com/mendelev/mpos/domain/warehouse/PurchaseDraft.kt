package com.mendelev.mpos.domain.warehouse

import com.mendelev.mpos.domain.catalog.*
import java.math.BigDecimal

data class PurchaseProduct(val id: String,val name: String,val revision: Long,val unit: String,val category: String,
    val stock: String,val purchaseUnit: String="",val packSize: String="",val minimumStock: String?=null) {
    fun stockLevel(): PurchaseStockLevel {
        val minimum=minimumStock?.toBigDecimalOrNull() ?: return PurchaseStockLevel.NORMAL
        val current=stock.toBigDecimalOrNull() ?: return PurchaseStockLevel.NORMAL
        return when {
            current<minimum -> PurchaseStockLevel.BELOW_MINIMUM
            current<=minimum*BigDecimal("1.2") -> PurchaseStockLevel.NEAR_MINIMUM
            else -> PurchaseStockLevel.NORMAL
        }
    }

    fun blankLine()=PurchaseLine(id,revision,name,unit,"",purchaseUnit.ifBlank {unit},packSize,unit)
}
internal object PurchaseMinimumStock {
    fun estimate(samples: List<String>): String {
        val sorted=samples.map(String::toBigDecimal).sorted()
        val middle=sorted.size/2
        val median=if(sorted.size%2==1) sorted[middle]
            else (sorted[middle-1]+sorted[middle]).divide(BigDecimal("2"),12,java.math.RoundingMode.HALF_UP)
        return CatalogRules.canonical(median)
    }

    fun sample(currentMinimum: String?, previous: List<String>, stock: String?): List<String>? {
        if(currentMinimum!=null && (previous.isEmpty() || estimate(previous)!=currentMinimum)) return null
        val quantity=stock?.toBigDecimalOrNull() ?: return null
        if(quantity.signum()<=0) return null
        val canonical=CatalogRules.canonical(quantity)
        if(runCatching {CatalogRules.decimal(canonical,12,"Остаток")}.isFailure) return null
        return ((if(currentMinimum==null) emptyList() else previous)+canonical).takeLast(3)
    }
}

enum class PurchaseStockLevel { NORMAL, BELOW_MINIMUM, NEAR_MINIMUM }

data class PurchaseLine(val productId: String,val productRevision: Long,val productName: String,val stockUnit: String,
    val quantity: String,val unit: String,val packSize: String="",val contentUnit: String=stockUnit)
data class PurchaseDraft(val id: String,val supplierId: String,val supplierRevision: Long,val supplierName: String,val lines: List<PurchaseLine>,val note: String="")
sealed interface PurchaseAction {
    /** Raw, bounded operator input. Economic validation belongs to Save/Place. */
    data class Working(val draft: PurchaseDraft?): PurchaseAction
    data class Save(val draft: PurchaseDraft): PurchaseAction
    data class Place(val orderId: String,val draft: PurchaseDraft): PurchaseAction
    data object Clear: PurchaseAction
}
data class PurchaseCommand(val commandId: String,val actorId: String,val revision: Long,val action: PurchaseAction) {
    fun validate() {
        PurchaseDraftRules.id(commandId);PurchaseDraftRules.id(actorId)
        if(revision<0) throw CatalogFailure("purchase","Некорректная версия черновика")
        if(action is PurchaseAction.Save) PurchaseDraftRules.validate(action.draft)
        if(action is PurchaseAction.Working) action.draft?.let(PurchaseDraftRules::validateWorking)
        if(action is PurchaseAction.Place) {PurchaseDraftRules.id(action.orderId);PurchaseOrderRules.create(action.orderId,action.draft,0)}
    }
    fun fingerprint(): String {
        validate()
        val d=when(action) {is PurchaseAction.Save->action.draft;is PurchaseAction.Place->action.draft;is PurchaseAction.Working->action.draft;PurchaseAction.Clear->null}
        val parts=mutableListOf<Any?>("purchase.draft.v1",actorId,revision,if(action is PurchaseAction.Working) "working" else if(action is PurchaseAction.Place) "place" else if(d==null) "clear" else "save")
        if(action is PurchaseAction.Place) parts.add(action.orderId)
        if(d!=null) {
            parts.addAll(listOf(d.id,d.supplierId,d.supplierRevision,d.supplierName))
            d.lines.forEach {parts.addAll(listOf(it.productId,it.productRevision,it.productName,it.stockUnit,it.quantity,it.unit,it.packSize,it.contentUnit))}
            if(d.note.isNotEmpty()) parts.addAll(listOf("purchase.note.v1",d.note))
        }
        return CatalogRules.fingerprint(*parts.toTypedArray())
    }
}
object PurchaseDraftRules {
    fun included(line: PurchaseLine)=runCatching {number(line.quantity)?.signum()==1}.getOrDefault(false)
    fun activate(line: PurchaseLine)=if(included(line)) line else line.copy(quantity="1")
    private fun note(d: PurchaseDraft) {if(d.note.length>1000 || d.note.any {it.isISOControl() && it!='\n' && it!='\t'}) throw CatalogFailure("purchase","Комментарий: до 1000 символов")}
    fun validateWorking(d: PurchaseDraft) {
        note(d)
        id(d.id);id(d.supplierId)
        require(d.supplierRevision>0 && CatalogRules.name(d.supplierName)==d.supplierName)
        require(d.lines.size<=500 && d.lines.map {it.productId}.distinct().size==d.lines.size)
        d.lines.forEach {l->
            id(l.productId);require(l.productRevision>0 && CatalogRules.name(l.productName)==l.productName)
            quantityUnit(l.stockUnit);quantityUnit(l.contentUnit)
            require(l.unit in packs || runCatching {quantityUnit(l.unit)}.isSuccess)
            require(l.quantity.length<=64 && l.packSize.length<=64 && (l.quantity+l.packSize).none {it.isISOControl()})
        }
    }
    fun hasRequestedLines(d: PurchaseDraft)=d.lines.any {l->
        l.quantity.isNotBlank() && runCatching {number(l.quantity)?.signum()!=0}.getOrDefault(true)
    }
    val packs=setOf("pack","box","bottle")
    const val PACKAGE="pack"

    /** The editor uses current units. Saved legacy orders and receipts retain their original quantities. */
    fun editableUnit(line: PurchaseLine): PurchaseLine = when(line.unit) {
        "box" -> line.copy(unit=PACKAGE)
        "bottle" -> {
            val quantity=runCatching {
                if(number(line.quantity)?.signum()==0) "0" else expected(line)?.let(CatalogRules::canonical).orEmpty()
            }.getOrDefault("")
            line.copy(unit=line.stockUnit,quantity=quantity,packSize="",contentUnit=line.stockUnit)
        }
        else -> line
    }

    fun editableUnits(draft: PurchaseDraft): PurchaseDraft =
        draft.copy(lines=draft.lines.map(::editableUnit))
    fun id(value: String) {if(value.isBlank() || value.length>200) throw CatalogFailure("purchase","Некорректный идентификатор закупки")}
    fun number(raw: String): BigDecimal? {
        if(raw.isBlank()) return null
        val s=raw.trim().replace(',','.')
        if(s.length>64 || !s.matches(Regex("[0-9]+(?:\\.[0-9]*)?"))) throw CatalogFailure("quantity","Введите неотрицательное количество")
        return s.toBigDecimal().also {if(it.scale()>12 || it.precision()-it.scale()>18) throw CatalogFailure("precision","Количество вне допустимой точности склада")}
    }
    private fun exactBase(n: BigDecimal): BigDecimal=n.also {
        val c=it.stripTrailingZeros()
        if(c.scale()>12 || c.precision()-c.scale()>18) throw CatalogFailure("precision","Пересчёт вне допустимой точности склада")
    }
    fun expected(line: PurchaseLine): BigDecimal? {
        val base=quantityUnit(line.stockUnit)
        val qty=number(line.quantity)
        number(line.packSize)
        if(line.unit in packs) {
            quantityUnit(line.contentUnit).convert(BigDecimal.ONE,base)
            val size=number(line.packSize)
            if(size!=null && size.signum()<=0) throw CatalogFailure("pack","Количество в единице закупки должно быть больше нуля")
            if(qty==null || qty.signum()==0 || size==null) return null
            return exactBase(quantityUnit(line.contentUnit).convert(qty*size,base))
        }
        val from=quantityUnit(line.unit)
        from.convert(BigDecimal.ONE,base)
        quantityUnit(line.contentUnit).convert(BigDecimal.ONE,base)
        return qty?.takeIf {it.signum()>0}?.let {exactBase(from.convert(it,base))}
    }
    fun validate(d: PurchaseDraft) {
        note(d)
        id(d.id);id(d.supplierId)
        if(d.supplierRevision<1 || CatalogRules.name(d.supplierName)!=d.supplierName) throw CatalogFailure("purchase","Некорректный снимок поставщика")
        if(d.lines.map {it.productId}.distinct().size!=d.lines.size) throw CatalogFailure("purchase","Товар повторяется в черновике")
        d.lines.forEach {l->
            id(l.productId)
            if(l.productRevision<1 || CatalogRules.name(l.productName)!=l.productName) throw CatalogFailure("purchase","Некорректный снимок товара")
            if(l.quantity.length>64 || l.packSize.length>64) throw CatalogFailure("quantity","Слишком длинное количество")
            expected(l)
        }
    }
    fun validateReferences(d: PurchaseDraft,suppliers: List<Supplier>,products: List<PurchaseProduct>) {
        validate(d)
        val supplier=suppliers.find {it.id==d.supplierId && !it.deleted}
        if(supplier==null || supplier.revision!=d.supplierRevision || supplier.name!=d.supplierName)
            throw CatalogFailure("conflict","Поставщик изменился. Обновите ссылки черновика")
        val ps=products.associateBy {it.id}
        d.lines.forEach {l->
            val p=ps[l.productId]
            if(p==null || l.productId !in supplier.productIds || p.revision!=l.productRevision || p.name!=l.productName || p.unit!=l.stockUnit)
                throw CatalogFailure("conflict","Товар «${l.productName}» изменился или больше не закреплён за поставщиком. Обновите ссылки")
        }
    }
    fun revalidate(d: PurchaseDraft,suppliers: List<Supplier>,products: List<PurchaseProduct>): PurchaseDraft {
        val s=suppliers.find {it.id==d.supplierId && !it.deleted} ?: throw CatalogFailure("supplier","Поставщик недоступен")
        val ps=products.associateBy {it.id}
        return d.copy(supplierRevision=s.revision,supplierName=s.name,lines=d.lines.map {l->
            val p=ps[l.productId] ?: throw CatalogFailure("product","Товар «${l.productName}» недоступен. Уберите строку")
            if(p.id !in s.productIds || p.unit!=l.stockUnit) throw CatalogFailure("product","Проверьте привязку и единицу товара «${l.productName}». Уберите строку при необходимости")
            l.copy(productRevision=p.revision,productName=p.name)
        }).also {validateReferences(it,suppliers,products)}
    }
}
fun purchaseUnitLabel(code: String)=when(code) {"pack"->"упаковка";"box"->"коробка";"bottle"->"бутылка";else->unitLabel(code)}

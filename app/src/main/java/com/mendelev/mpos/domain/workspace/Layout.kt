package com.mendelev.mpos.domain.workspace

import com.mendelev.mpos.domain.catalog.*

data class FolderAppearance(val color: String="",val symbol: String="",val columns: Int=0,val tileHeight: Int=144) {
    fun validated(): FolderAppearance {
        if(columns !in 0..4 || tileHeight !in listOf(120,144,168)) throw CatalogFailure("folder","Проверьте размеры папки")
        return copy(color=if(color.isBlank()) "" else CategoryAppearance.color(color),symbol=CategoryAppearance.symbol(symbol))
    }
}
data class LayoutItem(val type: String, val id: String, val categoryId: String, val folderId: String = "", val name: String = "",val appearance: FolderAppearance=FolderAppearance(), val slot: Int? = null)
sealed interface LayoutAction {
    data class SaveFolder(val id: String, val categoryId: String, val name: String,val appearance: FolderAppearance?=null, val slot: Int?=null): LayoutAction
    data class DeleteFolder(val id: String): LayoutAction
    data class MoveProduct(val productId: String, val folderId: String): LayoutAction
    data class ResetProduct(val productId: String): LayoutAction
    data class Place(val type: String, val id: String, val slot: Int): LayoutAction
    data class Reorder(val type: String,val id: String,val index: Int): LayoutAction
    data class Step(val type: String, val id: String, val delta: Int): LayoutAction
}
object LayoutEngine {
    const val LAST_SLOT = 99_999

    /** Existing lists are compact. Once positioned, new tiles append beyond the assigned cells. */
    fun positions(items: List<LayoutItem>): Map<Int, LayoutItem> {
        val placed = items.mapNotNull { item -> item.slot?.let { it to item } }.toMap()
        var next = (placed.keys.maxOrNull() ?: -1) + 1
        return placed + items.filter { it.slot == null }.associateBy { next++ }
    }

    fun place(positions: Map<Int, LayoutItem>, from: Int, to: Int): Map<Int, LayoutItem> {
        val tile = positions[from] ?: return positions
        if (from == to) return positions
        val destination = positions[to]
        val remaining = positions - from + (to to tile)
        return if (destination == null) remaining else remaining + (from to destination)
    }

    fun validatePositions(items: List<LayoutItem>) {
        val explicit = items.filter { it.slot != null }
        require(explicit.all { it.slot!! in 0..LAST_SLOT })
        require(explicit.distinctBy { Triple(it.categoryId, it.folderId, it.slot) }.size == explicit.size)
    }

    fun project(items: List<LayoutItem>, products: List<WorkspaceProduct>, categories: Set<String>): List<LayoutItem> {
        val byId=products.associateBy { it.id };val seen=mutableSetOf<String>()
        val valid=items.filter {
            (it.type=="folder" && it.categoryId in categories || it.type=="product" && byId[it.id]?.categoryId==it.categoryId) && seen.add("${it.type}:${it.id}")
        }
        val folders=valid.filter { it.type=="folder" }.associateBy { it.id }
        val placed=valid.filter {it.type=="product"}.mapTo(hashSetOf()) {it.id}
        return valid.map { if(it.type=="product" && it.folderId.isNotEmpty() && folders[it.folderId]?.categoryId!=it.categoryId) it.copy(folderId="",slot=null) else it } +
            products.filter { p -> p.id !in placed }.map { LayoutItem("product",it.id,it.categoryId) }
    }
    fun apply(saved: List<LayoutItem>, products: List<WorkspaceProduct>, categories: Set<String>, action: LayoutAction): List<LayoutItem> {
        val items=project(saved,products,categories).toMutableList()
        when(action) {
            is LayoutAction.SaveFolder -> {
                if(action.categoryId !in categories || action.id.isBlank() || action.id.length>100) throw CatalogFailure("folder","Категория или папка недоступны")
                val name=CatalogRules.name(action.name,80)
                val old=items.find { it.type=="folder" && it.id==action.id }
                if(old!=null && old.categoryId!=action.categoryId) throw CatalogFailure("folder","Папка принадлежит другой категории")
                if(items.any { it.type=="folder" && it.categoryId==action.categoryId && it.id!=action.id && CatalogRules.key(it.name)==CatalogRules.key(name) })
                    throw CatalogFailure("folder","Папка с таким названием уже есть")
                val appearance=(action.appearance ?: old?.appearance ?: FolderAppearance()).validated()
                if(old==null) {
                    val siblings = positions(items.filter { it.categoryId == action.categoryId && it.folderId.isEmpty() })
                    action.slot?.let { slot ->
                        if (slot !in 0..LAST_SLOT || slot in siblings) throw CatalogFailure("layout", "Эта ячейка занята или недоступна")
                    }
                    if (action.slot != null) {
                        val byId = siblings.entries.associate { ("${it.value.type}:${it.value.id}") to it.key }
                        items.indices.forEach { index ->
                            val item = items[index]
                            if (item.categoryId == action.categoryId && item.folderId.isEmpty())
                                items[index] = item.copy(slot = byId.getValue("${item.type}:${item.id}"))
                        }
                    }
                    items.add(LayoutItem("folder",action.id,action.categoryId,name=name,appearance=appearance,slot=action.slot))
                }
                else items[items.indexOf(old)]=old.copy(name=name,appearance=appearance)
            }
            is LayoutAction.DeleteFolder -> {
                val old=items.find { it.type=="folder" && it.id==action.id } ?: throw CatalogFailure("folder","Папка больше не существует")
                items.remove(old)
                items.indices.forEach { i -> if(items[i].folderId==old.id) items[i]=items[i].copy(folderId="",slot=null) }
            }
            is LayoutAction.MoveProduct -> {
                val old=items.find { it.type=="product" && it.id==action.productId } ?: throw CatalogFailure("reference","Товар больше не существует")
                if(action.folderId.isNotEmpty() && items.none { it.type=="folder" && it.id==action.folderId && it.categoryId==old.categoryId })
                    throw CatalogFailure("folder","Выберите папку этой категории")
                if (old.folderId != action.folderId) {items.remove(old);items.add(old.copy(folderId=action.folderId,slot=null))}
            }
            is LayoutAction.ResetProduct -> return items.filterNot { it.type=="product" && it.id==action.productId }
            is LayoutAction.Place -> {
                if (action.slot !in 0..LAST_SLOT) throw CatalogFailure("layout", "Некорректная ячейка")
                val indexes = siblingIndexes(items, action.type, action.id)
                val positioned = positions(indexes.map { items[it] })
                val source = positioned.entries.single { it.value.type == action.type && it.value.id == action.id }.key
                val result = place(positioned, source, action.slot).toSortedMap()
                if (result.lastKey() > LAST_SLOT) throw CatalogFailure("layout", "Слишком много ячеек")
                val siblings = result.map { (slot, tile) -> tile.copy(slot = slot) }
                indexes.forEachIndexed { index, position -> items[position] = siblings[index] }
            }
            is LayoutAction.Reorder -> reorder(items, action.type, action.id, action.index)
            is LayoutAction.Step -> {
                if (action.delta !in listOf(-1, 1)) throw CatalogFailure("layout", "Некорректный шаг раскладки")
                reorder(items, action.type, action.id, null, action.delta)
            }
        }
        return items
    }

    private fun siblingIndexes(items: List<LayoutItem>, type: String, id: String): List<Int> {
        val tile = items.find { it.type == type && it.id == id } ?: throw CatalogFailure("layout", "Плитка больше не существует")
        return items.indices.filter { items[it].categoryId == tile.categoryId && items[it].folderId == tile.folderId }
    }

    private fun reorder(items: MutableList<LayoutItem>, type: String, id: String, destination: Int?, delta: Int = 0) {
        val indexes = siblingIndexes(items, type, id)
        val positioned = positions(indexes.map { items[it] }).toSortedMap()
        val slots = positioned.keys.toList()
        val siblings = positioned.values.toMutableList()
        val source = siblings.indexOfFirst { it.type == type && it.id == id }
        val target = destination ?: source + delta
        if (target !in siblings.indices) throw CatalogFailure("layout",
            if (destination == null) "Плитка уже на краю списка" else "Некорректная позиция")
        siblings.add(target, siblings.removeAt(source))
        val explicit = siblings.any { it.slot != null }
        indexes.forEachIndexed { index, position ->
            items[position] = siblings[index].copy(slot = slots[index].takeIf { explicit })
        }
    }

}

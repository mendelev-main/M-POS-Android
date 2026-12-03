package com.mendelev.mpos.domain.workspace

import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.catalog.CatalogRules

data class HomeTile(val type: String,val id: String,val slot: Int)
data class HomeFolder(val id: String, val name: String, val tiles: List<HomeTile> = emptyList())
data class HomeLayout(val customized: Boolean = false,val tiles: List<HomeTile> = emptyList(), val folders: List<HomeFolder> = emptyList())
sealed interface HomeAction {
    data class Add(val type: String,val id: String): HomeAction
    data class AddAt(val type: String, val id: String, val slot: Int): HomeAction
    data class CreateFolder(val id: String, val name: String, val slot: Int): HomeAction
    data class RenameFolder(val id: String, val name: String): HomeAction
    data class PutInFolder(val productId: String, val folderId: String): HomeAction
    data class PlaceInFolder(val productId: String, val folderId: String, val slot: Int): HomeAction
    data class TakeOutOfFolder(val productId: String, val folderId: String): HomeAction
    data class RemoveFromFolder(val productId: String, val folderId: String): HomeAction
    data class Move(val type: String,val id: String,val slot: Int): HomeAction
    data class Place(val type: String,val id: String,val slot: Int): HomeAction
    data class Remove(val type: String,val id: String): HomeAction
    data object Reset: HomeAction
}
object HomeEngine {
    const val MAX_TILES=20
    const val MAX_SLOTS=100
    fun validate(layout: HomeLayout): HomeLayout {
        if(layout.tiles.size>MAX_TILES || layout.tiles.any {it.type !in setOf("category","product","folder") || it.slot !in 0 until MAX_SLOTS} ||
            layout.tiles.map {it.type to it.id}.distinct().size!=layout.tiles.size || layout.tiles.map {it.slot}.distinct().size!=layout.tiles.size)
            throw CatalogFailure("layout","Некорректная раскладка главного экрана")
        require(layout.folders.map { it.id }.toSet() == layout.tiles.filter { it.type == "folder" }.map { it.id }.toSet())
        require(layout.folders.size == layout.folders.distinctBy { it.id }.size)
        layout.folders.forEach { folder ->
            require(folder.id.isNotBlank() && folder.id.length <= 100 && CatalogRules.name(folder.name, 80) == folder.name)
            require(folder.tiles.size <= MAX_SLOTS && folder.tiles.all { it.type == "product" && it.slot in 0 until MAX_SLOTS })
            require(folder.tiles.distinctBy { it.id }.size == folder.tiles.size && folder.tiles.distinctBy { it.slot }.size == folder.tiles.size)
        }
        return layout
    }
    fun project(layout: HomeLayout,products: List<WorkspaceProduct>,categories: List<String>): HomeLayout {
        validate(layout)
        val validCategories=categories.toSet()+""
        if(!layout.customized) return HomeLayout(false,(categories+listOfNotNull("".takeIf {products.any {p->p.categoryId.isEmpty()}})).distinct().take(MAX_TILES).mapIndexed {index,id->HomeTile("category",id,index)})
        val productIds = products.mapTo(hashSetOf()) { it.id }
        return layout.copy(
            tiles = layout.tiles.filter { when(it.type) {"category" -> it.id in validCategories; "folder" -> true; else -> it.id in productIds} },
            folders = layout.folders.map { it.copy(tiles = it.tiles.filter { tile -> tile.id in productIds }) },
        )
    }
    internal fun place(tiles: List<HomeTile>, from: Int, to: Int): List<HomeTile> =
        tiles.map { tile ->
            when (tile.slot) {
                from -> tile.copy(slot = to)
                to -> tile.copy(slot = from)
                else -> tile
            }
        }

    fun apply(layout: HomeLayout,products: List<WorkspaceProduct>,categories: List<String>,action: HomeAction): HomeLayout {
        if(action is HomeAction.Reset) return HomeLayout()
        val projected = project(layout, products, categories)
        val tiles = projected.tiles.toMutableList()
        val folders = projected.folders.toMutableList()
        fun free(slot: Int) {
            if (slot !in 0 until MAX_SLOTS || tiles.any { it.slot == slot })
                throw CatalogFailure("layout", "Эта ячейка занята или недоступна")
        }
        fun add(type: String, id: String, slot: Int) {
            if (type !in setOf("category","product") || (if(type=="category") id !in categories+"" else products.none {it.id==id}))
                throw CatalogFailure("reference","Плитка больше не существует")
            if (tiles.any { it.type == type && it.id == id }) throw CatalogFailure("layout","Плитка уже добавлена")
            if (tiles.size >= MAX_TILES) throw CatalogFailure("layout","Можно разместить максимум 20 плиток")
            free(slot)
            tiles.add(HomeTile(type,id,slot))
        }
        fun changeFolder(id: String, change: (HomeFolder) -> HomeFolder) {
            val index = folders.indexOfFirst { it.id == id }
            if (index < 0) throw CatalogFailure("folder", "Папка больше не существует")
            folders[index] = change(folders[index])
        }
        fun firstFree(start: Int = 0): Int = (start until MAX_SLOTS).firstOrNull {slot->tiles.none {it.slot==slot}}
            ?: (0 until start).firstOrNull {slot->tiles.none {it.slot==slot}}
            ?: throw CatalogFailure("layout","Нет свободного места")
        when(action) {
            is HomeAction.Add -> add(action.type, action.id, firstFree())
            is HomeAction.AddAt -> add(action.type, action.id, action.slot)
            is HomeAction.CreateFolder -> {
                free(action.slot)
                if (tiles.size >= MAX_TILES || folders.any { it.id == action.id })
                    throw CatalogFailure("layout", "Нельзя добавить ещё одну плитку")
                tiles.add(HomeTile("folder", action.id, action.slot))
                folders.add(HomeFolder(action.id, CatalogRules.name(action.name, 80)))
            }
            is HomeAction.RenameFolder -> changeFolder(action.id) { it.copy(name = CatalogRules.name(action.name, 80)) }
            is HomeAction.PutInFolder -> {
                val product = tiles.find { it.type == "product" && it.id == action.productId }
                    ?: throw CatalogFailure("layout", "Плитка товара больше не существует")
                changeFolder(action.folderId) { folder ->
                    if (folder.tiles.any { it.id == product.id }) throw CatalogFailure("layout", "Товар уже в папке")
                    val slot = (0 until MAX_SLOTS).firstOrNull { cell -> folder.tiles.none { it.slot == cell } }
                        ?: throw CatalogFailure("layout", "В папке нет свободного места")
                    folder.copy(tiles = folder.tiles + product.copy(slot = slot))
                }
                tiles.remove(product)
            }
            is HomeAction.PlaceInFolder -> changeFolder(action.folderId) { folder ->
                val source = folder.tiles.find { it.id == action.productId } ?: throw CatalogFailure("layout", "Плитка больше не существует")
                if (action.slot !in 0 until MAX_SLOTS) throw CatalogFailure("layout", "Некорректная ячейка")
                folder.copy(tiles = place(folder.tiles, source.slot, action.slot))
            }
            is HomeAction.TakeOutOfFolder -> {
                changeFolder(action.folderId) { folder ->
                    if (folder.tiles.none { it.id == action.productId })
                        throw CatalogFailure("layout", "Товар больше не находится в папке")
                    if (tiles.none { it.type == "product" && it.id == action.productId })
                        add("product",action.productId,firstFree())
                    folder.copy(tiles = folder.tiles.filterNot { it.id == action.productId })
                }
            }
            is HomeAction.RemoveFromFolder -> changeFolder(action.folderId) { folder ->
                folder.copy(tiles = folder.tiles.filterNot { it.id == action.productId })
            }
            is HomeAction.Move -> {
                if(action.slot !in 0 until MAX_SLOTS) throw CatalogFailure("layout","Укажите место от 1 до 100")
                val old=tiles.find {it.type==action.type && it.id==action.id} ?: throw CatalogFailure("conflict","Плитка больше не существует")
                // Like Web nearestFreeCell: an occupied destination never displaces another tile.
                val occupied=tiles.any {it.slot==action.slot && it!=old}
                val target=if(occupied) (0 until MAX_SLOTS).filter {slot->tiles.none {it!=old && it.slot==slot}}
                    .minWith(compareBy<Int> {kotlin.math.abs(it%5-action.slot%5)+kotlin.math.abs(it/5-action.slot/5)}.thenBy {it}) else action.slot
                tiles[tiles.indexOf(old)]=old.copy(slot=target)
            }
            is HomeAction.Place -> {
                if (action.slot !in 0 until MAX_SLOTS) throw CatalogFailure("layout", "Укажите место от 1 до 100")
                val tile = tiles.find { it.type == action.type && it.id == action.id }
                    ?: throw CatalogFailure("conflict", "Плитка больше не существует")
                return validate(HomeLayout(true, place(tiles, tile.slot, action.slot), folders))
            }
            is HomeAction.Remove -> {
                if(!tiles.removeAll {it.type==action.type && it.id==action.id}) throw CatalogFailure("conflict","Плитка больше не существует")
                if (action.type == "folder") folders.removeAll { it.id == action.id }
            }
            is HomeAction.Reset -> Unit
        }
        return validate(HomeLayout(true,tiles,folders))
    }
}

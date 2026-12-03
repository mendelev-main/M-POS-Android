package com.mendelev.mpos

import com.mendelev.mpos.domain.workspace.*
import com.mendelev.mpos.data.local.WorkspaceCodec
import com.mendelev.mpos.domain.catalog.CatalogFailure
import org.junit.Assert.*
import org.junit.Test

class FolderLayoutTest {
    private val products=listOf(WorkspaceProduct("a","Кофе","c","2",1,"piece"),WorkspaceProduct("b","Чай","c","3",1,"piece"))
    private val style=FolderAppearance("#DDEBFF","☕",2,120)
    @Test fun folderCreatedFromAnEmptyCellKeepsExistingCategoryPositions() {
        val categories = setOf("c")
        val created = LayoutEngine.apply(emptyList(), products, categories,
            LayoutAction.SaveFolder("f", "c", "Напитки", slot = 7))
        val cells = LayoutEngine.positions(WorkspaceCodec.layout(WorkspaceCodec.layout(created)))
        assertEquals(setOf(0, 1, 7), cells.keys)
        assertEquals("f", cells.getValue(7).id)
        assertThrows(CatalogFailure::class.java) {
            LayoutEngine.apply(created, products, categories, LayoutAction.SaveFolder("other", "c", "Другое", slot = 0))
        }
    }

    @Test fun droppingProductIntoFolderAppendsWithoutOverwritingConfiguredCells() {
        val categories = setOf("c")
        val initial = listOf(
            LayoutItem("folder", "folder", "c", name = "Напитки", slot = 2),
            LayoutItem("product", "a", "c", slot = 5),
            LayoutItem("product", "b", "c", folderId = "folder", slot = 7),
        )
        val moved = LayoutEngine.apply(initial, products, categories, LayoutAction.MoveProduct("a", "folder"))
        assertEquals(setOf(2), LayoutEngine.positions(moved.filter { it.folderId.isEmpty() }).keys)
        val contents = LayoutEngine.positions(WorkspaceCodec.layout(WorkspaceCodec.layout(moved)).filter { it.folderId == "folder" })
        assertEquals("b", contents.getValue(7).id)
        assertEquals("a", contents.getValue(8).id)
        assertEquals(1, moved.count { it.type == "product" && it.id == "a" })
        val returned = LayoutEngine.apply(moved,products,categories,LayoutAction.MoveProduct("a",""))
        assertEquals("a",LayoutEngine.positions(returned.filter { it.folderId.isEmpty() }).getValue(3).id)
        assertEquals(listOf("b"),returned.filter { it.folderId == "folder" }.map { it.id })
    }

    @Test fun freeCellsArePreservedInEachContainerAcrossSerialization() {
        val categories = setOf("c")
        val folder = LayoutItem("folder", "folder", "c", name = "Напитки")
        val original = LayoutEngine.project(listOf(folder), products, categories)
        val placed = LayoutEngine.apply(original, products, categories, LayoutAction.Place("product", "a", 9))
        val root = LayoutEngine.positions(placed.filter { it.folderId.isEmpty() })
        assertEquals(setOf(0, 2, 9), root.keys)
        assertEquals("a", root.getValue(9).id)
        val swapped = LayoutEngine.apply(placed, products, categories, LayoutAction.Place("product", "b", 9))
        val moved = LayoutEngine.apply(swapped, products, categories, LayoutAction.MoveProduct("a", "folder"))
        val nested = LayoutEngine.apply(moved, products, categories, LayoutAction.Place("product", "a", 9))
        val json = WorkspaceCodec.layout(nested)
        assertTrue(json.contains("\"version\":3"))
        val restored = WorkspaceCodec.layout(json)
        assertEquals(nested, restored)
        assertEquals("b", LayoutEngine.positions(restored.filter { it.folderId.isEmpty() }).getValue(9).id)
        assertEquals(setOf(9), LayoutEngine.positions(restored.filter { it.folderId == "folder" }).keys)
        val deleted = LayoutEngine.apply(restored, products, categories, LayoutAction.DeleteFolder("folder"))
        assertEquals("b", LayoutEngine.positions(deleted).getValue(9).id)
        assertEquals("a", LayoutEngine.positions(deleted).getValue(10).id)
    }

    @Test fun corruptedOrUnsupportedSlotsAreRejected() {
        val initial = LayoutEngine.project(emptyList(), products, setOf("c"))
        val placed = LayoutEngine.apply(initial, products, setOf("c"), LayoutAction.Place("product", "a", 9))
        val json = WorkspaceCodec.layout(placed)
        for (invalid in listOf(json.replace("\"slot\":9", "\"slot\":1"), json.replace("\"slot\":9", "\"slot\":-1"),
            json.replace("\"version\":3", "\"version\":2"))) {
            assertThrows(IllegalArgumentException::class.java) { WorkspaceCodec.layout(invalid) }
        }
    }

    @Test fun appearanceSurvivesRenameProjectionAndReorderWithoutTouchingStock() {
        var items=LayoutEngine.apply(emptyList(),products,setOf("c"),LayoutAction.SaveFolder("f","c","Напитки",style))
        items=LayoutEngine.apply(items,products,setOf("c"),LayoutAction.MoveProduct("a","f"))
        items=LayoutEngine.apply(items,products,setOf("c"),LayoutAction.MoveProduct("b","f"))
        items=LayoutEngine.apply(items,products,setOf("c"),LayoutAction.Reorder("product","b",0))
        assertEquals(listOf("b","a"),items.filter {it.folderId=="f"}.map {it.id})
        items=LayoutEngine.apply(items,products,setOf("c"),LayoutAction.SaveFolder("f","c","Бар"))
        assertEquals(style,items.single {it.type=="folder"}.appearance)
        assertEquals(items,LayoutEngine.project(items,products,setOf("c")))
        val restored=WorkspaceCodec.layout(WorkspaceCodec.layout(items))
        assertEquals(items,restored)
        assertTrue(WorkspaceCodec.layout(items).contains("\"version\":2"))
        val deleted=LayoutEngine.apply(restored,products,setOf("c"),LayoutAction.DeleteFolder("f"))
        assertTrue(deleted.all {it.type=="product" && it.folderId.isEmpty()})
        assertEquals(setOf("a","b"),deleted.map {it.id}.toSet())
    }
    @Test fun legacyLayoutKeepsOriginalDimensionsAndVersion() {
        val old="""{"version":1,"items":[{"type":"folder","id":"f","categoryId":"c","folderId":"","name":"Старое"}]}"""
        val item=WorkspaceCodec.layout(old).single()
        assertEquals(FolderAppearance(),item.appearance)
        assertTrue(WorkspaceCodec.layout(listOf(item)).contains("\"version\":1"))
    }
    @Test fun badAppearanceAndProductStyleAreRejected() {
        listOf(style.copy(color="red"),style.copy(symbol="АБВГ"),style.copy(columns=5),style.copy(tileHeight=0)).forEach {bad->
            try {LayoutEngine.apply(emptyList(),products,setOf("c"),LayoutAction.SaveFolder("f","c","Папка",bad));fail()} catch(_:CatalogFailure) {}
        }
        try {WorkspaceCodec.layout(listOf(LayoutItem("product","a","c",appearance=style)));fail()} catch(_:IllegalArgumentException) {}
        val raw=WorkspaceCodec.layout(listOf(LayoutItem("folder","f","c",name="Папка",appearance=style)))
        listOf(raw.replace("\"columns\":2","\"columns\":\"2\""),raw.replace("\"columns\":2","\"columns\":9"),raw.replace("\"version\":2","\"version\":1")).forEach {
            try {WorkspaceCodec.layout(it);fail()} catch(_:IllegalArgumentException) {}
        }
    }
}

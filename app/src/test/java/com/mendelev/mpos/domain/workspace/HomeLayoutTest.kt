package com.mendelev.mpos.domain.workspace

import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.data.local.WorkspaceCodec
import org.junit.Assert.*
import org.junit.Test

class HomeLayoutTest {
    private val products=listOf(WorkspaceProduct("p","Чай","a","2",1,"piece"))
    private val cats=listOf("a","b")
    @Test fun productCanReturnToFreeHomeCellAndFolderCanBeDeleted() {
        var layout = HomeEngine.apply(HomeLayout(), products, cats, HomeAction.AddAt("product", "p", 8))
        layout = HomeEngine.apply(layout,products,cats,HomeAction.CreateFolder("f","Напитки",13))
        layout = HomeEngine.apply(layout,products,cats,HomeAction.PutInFolder("p","f"))
        val returned = HomeEngine.apply(layout,products,cats,HomeAction.TakeOutOfFolder("p","f"))
        assertEquals(HomeTile("product","p",2),returned.tiles.single { it.id == "p" })
        assertTrue(returned.folders.single().tiles.isEmpty())
        val removed = HomeEngine.apply(layout,products,cats,HomeAction.Remove("folder","f"))
        assertTrue(removed.folders.isEmpty())
        assertFalse(removed.tiles.any { it.id == "f" })
        assertEquals(removed,WorkspaceCodec.home(WorkspaceCodec.home(removed)))
        assertEquals("a",products.single().categoryId)
    }

    @Test fun targetedCellAndHomeFolderSurviveSaveAndMovement() {
        var layout = HomeEngine.apply(HomeLayout(), products, cats, HomeAction.AddAt("product", "p", 8))
        assertEquals(8,layout.tiles.single { it.id == "p" }.slot)
        assertThrows(CatalogFailure::class.java) {
            HomeEngine.apply(layout,products,cats,HomeAction.CreateFolder("f","Напитки",8))
        }
        layout = HomeEngine.apply(layout,products,cats,HomeAction.CreateFolder("f","Напитки",13))
        layout = HomeEngine.apply(layout,products,cats,HomeAction.PutInFolder("p","f"))
        layout = HomeEngine.apply(layout,products,cats,HomeAction.PlaceInFolder("p","f",7))
        layout = HomeEngine.apply(layout,products,cats,HomeAction.Place("folder","f",1))
        val restored = WorkspaceCodec.home(WorkspaceCodec.home(layout))
        assertEquals(layout,restored)
        assertEquals(1,restored.tiles.single { it.id == "f" }.slot)
        assertEquals(13,restored.tiles.single { it.id == "b" }.slot)
        assertEquals(listOf(HomeTile("product","p",7)),restored.folders.single().tiles)
        assertFalse(restored.tiles.any { it.id == "p" })
        assertEquals("a",products.single().categoryId)
    }

    @Test fun placingATileSwapsOnlyTheOccupiedDestinationAndKeepsOtherSlots() {
        val initial = HomeLayout(true, listOf(HomeTile("category", "a", 0), HomeTile("category", "b", 1), HomeTile("product", "p", 8)))
        val swapped = HomeEngine.apply(initial, products, cats, HomeAction.Place("category", "a", 1))
        assertEquals(listOf(HomeTile("category", "a", 1), HomeTile("category", "b", 0), HomeTile("product", "p", 8)), swapped.tiles)
        val moved = HomeEngine.apply(swapped, products, cats, HomeAction.Place("category", "a", 7))
        assertEquals(listOf(HomeTile("category", "a", 7), HomeTile("category", "b", 0), HomeTile("product", "p", 8)), moved.tiles)
    }

    @Test fun moveLeavesHoleAndOccupiedTargetFindsNearestFreeCellWithoutDisplacingOthers() {
        val initial=HomeEngine.project(HomeLayout(),products,cats)
        val moved=HomeEngine.apply(initial,products,cats,HomeAction.Move("category","a",7))
        assertEquals(listOf(7,1),moved.tiles.map {it.slot})
        assertTrue(moved.customized)
        val occupied=HomeEngine.apply(moved,products,cats,HomeAction.Move("category","a",1))
        assertEquals(1,occupied.tiles.single {it.id=="b"}.slot)
        assertEquals(0,occupied.tiles.single {it.id=="a"}.slot)
        assertEquals(occupied,HomeEngine.project(occupied,products,cats+"c"))
    }
    @Test fun removalAdditionAndResetPreserveReferencesAndLimitTwentyTiles() {
        var layout=HomeEngine.apply(HomeLayout(),products,cats,HomeAction.Remove("category","a"))
        layout=HomeEngine.apply(layout,products,cats,HomeAction.Add("product","p"))
        assertEquals(0,layout.tiles.single {it.id=="p"}.slot)
        assertThrows(CatalogFailure::class.java) {HomeEngine.apply(layout,products,cats,HomeAction.Move("product","p",100))}
        assertThrows(CatalogFailure::class.java) {HomeEngine.apply(layout,products,cats,HomeAction.Add("product","gone"))}
        val many=(0..25).map {"c$it"};val full=HomeEngine.project(HomeLayout(),products,many)
        assertEquals(20,full.tiles.size)
        assertThrows(CatalogFailure::class.java) {HomeEngine.apply(full,products,many,HomeAction.Add("product","p"))}
        assertEquals(HomeLayout(),HomeEngine.apply(layout,products,cats,HomeAction.Reset))
    }
    @Test fun malformedSlotsAreRejectedAndDeletedReferenceDoesNotShiftOtherTiles() {
        assertThrows(CatalogFailure::class.java) {HomeEngine.validate(HomeLayout(true,listOf(HomeTile("category","a",0),HomeTile("category","b",0))))}
        val layout=HomeLayout(true,listOf(HomeTile("category","a",0),HomeTile("product","p",9)))
        assertEquals(listOf(HomeTile("product","p",9)),HomeEngine.project(layout,products,listOf("b")).tiles)
    }
    @Test fun categoryReorderChangesOnlySelectedSiblingList() {
        val items=listOf(LayoutItem("product","p","a"),LayoutItem("folder","f","a",name="Папка"),LayoutItem("product","q","b"))
        val ps=products+WorkspaceProduct("q","Другой","b","1",1,"piece")
        val result=LayoutEngine.apply(items,ps,cats.toSet(),LayoutAction.Reorder("product","p",1))
        assertEquals(listOf("f","p","q"),result.map {it.id})
        assertEquals(items.last(),result.last())
    }
}

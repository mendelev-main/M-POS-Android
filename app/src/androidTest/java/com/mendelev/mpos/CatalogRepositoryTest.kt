package com.mendelev.mpos

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class CatalogRepositoryTest {
    @Test fun convertingStockUnitClosesOldLedgerUnitAndOpensNewOneAtomically(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val catalog=CatalogRepository(db);catalog.initialize()
            val original=ProductInput("p",null,"Сыр",null,"8","4","10",null,true,"create")
            catalog.saveProduct(original)
            val converted=original.copy(expectedRevision=1,expectedStockRevision=1,unit="kg",displayUnit="kg",
                stock="5",cost="8",commandId="convert",unitChangeConfirmed=true)
            try {
                CatalogRepository(db,afterProductWrite={throw IllegalStateException("rollback")}).saveProduct(converted)
                fail("Expected rollback")
            } catch(_:IllegalStateException) {}
            assertEquals("piece",db.catalog().product("p")!!.unit)
            assertEquals("10",db.catalog().balance("p")!!.quantity)
            assertEquals(1,db.catalog().movementCount("p"))
            assertEquals("p",catalog.saveProduct(converted))
            assertEquals("p",catalog.saveProduct(converted))
            assertEquals("kg",db.catalog().product("p")!!.unit)
            assertEquals("5",db.catalog().balance("p")!!.quantity)
            assertEquals(2L,db.catalog().balance("p")!!.revision)
            val movements=db.catalog().stockHistory("p").map {it.unit to it.delta}.toSet()
            assertEquals(setOf("piece" to "10","piece" to "-10","kg" to "5"),movements)
        } finally {db.close()}
    }

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun input(id: String="p", command: String="create", revision: Long?=null, stockRevision: Long?=null,
        stock: String="10", edited: Boolean=false, name: String="Чай") =
        ProductInput(id,revision,name,null,"2.50","0.5",stock,stockRevision,edited,command)
    private suspend fun expectFailure(block: suspend () -> Unit) {
        try { block(); fail("Expected failure") } catch(_: CatalogFailure) { }
    }
    @Test fun blankSkuIsGeneratedOnceAndCanBeReplaced() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        try {
            val repo = CatalogRepository(db)
            repo.initialize()
            val draft = input().copy(details = ProductDetails(sku = "  ", note = "Заметка"))
            repo.saveProduct(draft)
            val generated = repo.editorSnapshot("p").details
            assertTrue(generated.sku.matches(Regex("[0-9a-f]{20}")))
            assertEquals("Заметка", generated.note)
            repo.saveProduct(draft)
            assertEquals(generated, repo.editorSnapshot("p").details)
            repo.saveProduct(input(command = "edit", revision = 1).copy(details = generated.copy(sku = "  TEA-42  ")))
            assertEquals("TEA-42", repo.editorSnapshot("p").details.sku)
            repo.saveProduct(input(id = "coffee", command = "coffee", name = "Кофе").copy(details = ProductDetails(sku = "COFFEE")))
            assertEquals("COFFEE", repo.editorSnapshot("coffee").details.sku)
        } finally {
            db.close()
        }
    }

    @Test fun aBoundBarcodeRetainsPrimarySkuAndSurvivesAnOlderCardDraft(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val repo=CatalogRepository(db);repo.initialize()
            repo.saveProduct(input().copy(details=ProductDetails(sku="TEA")))
            repo.saveProduct(input(id="coffee",command="coffee",name="Кофе"))
            val oldCard=repo.editorSnapshot("p").details
            val code="0012345678905"
            val revision=repo.dao.product("p")!!.revision
            repo.bindBarcode("p",code)
            repo.bindBarcode("p",code)
            assertEquals(revision,repo.dao.product("p")!!.revision)
            expectFailure {repo.bindBarcode("coffee",code)}
            expectFailure {repo.saveProduct(input(id="water",command="water",name="Вода").copy(details=ProductDetails(sku=code)))}
            repo.saveProduct(input(command="edit",revision=revision).copy(details=oldCard.copy(note="Обновлено")))
            assertEquals(listOf("p"),repo.productIdsForSku(code))
            assertEquals(listOf("p"),repo.productIdsForSku("TEA"))
            assertTrue(repo.productIdsForSku(code.trimStart('0')).isEmpty())
            assertEquals(listOf(code),repo.editorSnapshot("p").details.barcodes)
        } finally {db.close()}
    }

    @Test fun cardCostEditPersistsWithoutStockMovementAndRejectsStaleOrInvalidInput() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val repo=CatalogRepository(db);repo.initialize()
            repo.saveProduct(input().copy(unit="kg",displayUnit="kg"))
            val balance=repo.dao.balance("p")
            val movements=repo.dao.movementCount("p")
            // 0.003 BYN/g is saved as 3 BYN/kg, without changing the quantity.
            val change=input(command="cost",revision=1,stockRevision=1).copy(unit="kg",displayUnit="g",cost="0.003")
            repo.saveProduct(change);repo.saveProduct(change)
            assertEquals("3",repo.dao.product("p")!!.cost)
            assertEquals(2L,repo.dao.product("p")!!.revision)
            assertEquals(balance,repo.dao.balance("p"));assertEquals(movements,repo.dao.movementCount("p"))
            expectFailure {repo.saveProduct(change.copy(commandId="stale",cost="0.004"))}
            expectFailure {repo.saveProduct(change.copy(commandId="negative",expectedRevision=2,cost="-1"))}
            assertEquals("3",repo.dao.product("p")!!.cost)
            assertEquals(balance,repo.dao.balance("p"))
        } finally {db.close()}
    }
    @Test fun repeatConflictAndStockChangesAreAtomic() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val repo = CatalogRepository(db);repo.initialize()
            val original=input(); repo.saveProduct(original);repo.saveProduct(original)
            assertEquals(1,repo.dao.products().first().size);assertEquals(1,repo.dao.movementCount("p"))
            expectFailure { repo.saveProduct(original.copy(name="Другой")) }
            val adjust=input(command="adjust",revision=1,stockRevision=1,stock="8",edited=true)
            repo.saveProduct(adjust);repo.saveProduct(adjust)
            assertEquals("8",repo.dao.balance("p")!!.quantity);assertEquals(2,repo.dao.movementCount("p"))
            expectFailure { repo.saveProduct(input(command="stale",revision=2,stockRevision=1,stock="5",edited=true,name="Потеря")) }
            assertEquals("Чай",repo.dao.product("p")!!.name);assertEquals("8",repo.dao.balance("p")!!.quantity)
            // Metadata-only save must preserve stock changed since the editor opened.
            repo.saveProduct(input(command="rename",revision=2,stockRevision=1,stock="10",name="Чай новый"))
            assertEquals("8",repo.dao.balance("p")!!.quantity)
            expectFailure { repo.deleteProduct("p",3,"delete") }
        } finally { db.close() }
    }
    @Test fun actualTransactionRollsBackAfterProductWrite() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val repo=CatalogRepository(db) { throw java.io.IOException("injected disk failure") };repo.initialize()
            try { repo.saveProduct(input());fail("Expected write failure") } catch(_: java.io.IOException) { }
            assertNull(repo.dao.product("p"));assertNull(repo.dao.balance("p"));assertNull(repo.dao.result("create"))
            assertEquals(0,repo.dao.movementCount("p"))
        } finally { db.close() }
    }
    @Test fun categoryReferencesDuplicateNamesAndConcurrentRevisions() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val repo=CatalogRepository(db);repo.initialize()
            repo.saveCategory("c",null,"Напитки","cat")
            expectFailure { repo.saveCategory("d",null," напитки ","duplicate") }
            repo.saveProduct(input(stock="0").copy(categoryId="c"))
            repo.saveCategory("c",1,"Горячие","rename-category")
            assertEquals("c",repo.dao.product("p")!!.categoryId)
            expectFailure { repo.deleteCategory("c",2,"delcat") }
            val outcomes=coroutineScope {
                (1..2).map { n -> async(Dispatchers.IO) {
                    try { repo.saveProduct(input(command="edit$n",revision=1,stockRevision=1,stock="0",name="Чай$n").copy(categoryId="c"));true }
                    catch(_: CatalogFailure) { false }
                } }.awaitAll()
            }
            assertEquals(1,outcomes.count { it }); assertEquals(2,repo.dao.product("p")!!.revision)
        } finally { db.close() }
    }
    @Test fun diskReopenPreservesCommittedDataAndEditorDraft() = runBlocking {
        val name="catalog-test-${UUID.randomUUID()}.db"
        fun open()=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build()
        var db=open()
        try {
            var repo=CatalogRepository(db);repo.initialize();repo.saveProduct(input())
            val draft=com.mendelev.mpos.feature.products.ProductDraft(name="Черновик",dirty=true)
            repo.dao.draft(DraftEntity(payload=draft.json()))
            val owner=repo.dao.config()!!.ownerId
            db.close();db=open();repo=CatalogRepository(db);repo.initialize()
            assertEquals("Чай",repo.dao.product("p")!!.name);assertEquals("10",repo.dao.balance("p")!!.quantity)
            assertEquals("Черновик",com.mendelev.mpos.feature.products.ProductDraft.parse(repo.dao.draft()!!.payload).name)
            assertEquals(owner,repo.dao.config()!!.ownerId)
        } finally { db.close();context.deleteDatabase(name) }
    }
}

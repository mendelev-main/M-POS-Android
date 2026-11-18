package com.mendelev.mpos

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.warehouse.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.*
import java.util.UUID

class InventoryConfigurationRepositoryTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val clock=Clock.fixed(Instant.parse("2026-12-31T10:00:00Z"),ZoneOffset.UTC)

    @Test fun yearlySelectionAndEmptyDisabledSelectionSurviveReopenWithoutChangingStock()=runBlocking {
        val name="inventory-config-${UUID.randomUUID()}.db"
        fun open()=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build()
        var db=open()
        try {
            standaloneInvoice(db,"yearly-config")
            var repository=InventoryRepository(db,clock);var snapshot=repository.snapshot()
            val product=snapshot.products.first()
            val balance=db.catalog().balance(product.id);val movements=db.catalog().movementCount(product.id)
            val yearly=InventoryConfig(true,"yearly",setOf(product.id))
            repository.commit(InventoryCommand("yearly",snapshot.ownerId,snapshot.revision,InventoryAction.Configure(yearly)))
            db.close();db=open();repository=InventoryRepository(db,clock);snapshot=repository.snapshot()
            assertEquals(yearly,snapshot.document.config)
            repository.commit(InventoryCommand("empty",snapshot.ownerId,snapshot.revision,InventoryAction.Configure(yearly.copy(enabled=false,productIds=emptySet()))))
            db.close();db=open();repository=InventoryRepository(db,clock);snapshot=repository.snapshot()
            assertFalse(snapshot.document.config.enabled);assertTrue(snapshot.document.config.productIds.isEmpty())
            assertEquals(balance,db.catalog().balance(product.id));assertEquals(movements,db.catalog().movementCount(product.id))
            assertTrue(snapshot.document.history.isEmpty())
        } finally {db.close();context.deleteDatabase(name)}
    }

    @Test fun settingsChangesPreserveActiveScopeAndCannotBypassAdministrationOrForgeCompletion()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            standaloneInvoice(db,"config-scope")
            val repository=InventoryRepository(db,clock)
            suspend fun send(id:String,action:InventoryAction) {val s=repository.snapshot();repository.commit(InventoryCommand(id,s.ownerId,s.revision,action))}
            val product=repository.snapshot().products.first()
            send("config",InventoryAction.Configure(InventoryConfig(true,"monthly",setOf(product.id))))
            send("start",InventoryAction.Start("draft","scheduled"))
            val draft=repository.snapshot().document.draft!!
            send("disable",InventoryAction.Configure(InventoryConfig(false,"yearly",emptySet())))
            assertEquals(draft,repository.snapshot().document.draft)
            val before=repository.snapshot()
            try {send("forged",InventoryAction.Configure(before.document.config.copy(lastCompleted="2026-12-31")));fail()} catch(_:CatalogFailure) { }
            Administration.session.logout()
            try {send("operator-config",InventoryAction.Configure(before.document.config.copy(enabled=true,productIds=setOf(product.id))));fail()} catch(_:CatalogFailure) { }
            assertEquals(before,repository.snapshot())
        } finally {db.close()}
    }

    @Test fun completedYearlyCountRemovesReminderUntilFirstDayOfNextYear()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            standaloneInvoice(db,"yearly-complete")
            val repository=InventoryRepository(db,clock,generation="yearly-runtime")
            suspend fun send(id:String,action:InventoryAction) {val s=repository.snapshot();repository.commit(InventoryCommand(id,s.ownerId,s.revision,action))}
            val product=repository.snapshot().products.first()
            send("config",InventoryAction.Configure(InventoryConfig(true,"yearly",setOf(product.id))))
            Administration.session.logout()
            send("start",InventoryAction.Start("yearly-draft","scheduled"))
            assertEquals("2026-01-01",repository.snapshot().document.draft!!.scheduledDate)
            send("count",InventoryAction.Count("yearly-draft",product,product.stock,"yearly-runtime"))
            send("fix",InventoryAction.Fix("yearly-draft",product.id,"yearly-runtime"))
            send("finish",InventoryAction.Finish("yearly-draft",false))
            val result=repository.snapshot().document
            assertNull(result.draft);assertEquals("2026-12-31",result.config.lastCompleted)
            assertFalse(InventoryRules.due(result.config,LocalDate.parse("2026-12-31")))
            assertTrue(InventoryRules.due(result.config,LocalDate.parse("2027-01-01")))
            assertEquals("2026-12-31",result.history.single().date)
        } finally {db.close()}
    }
}

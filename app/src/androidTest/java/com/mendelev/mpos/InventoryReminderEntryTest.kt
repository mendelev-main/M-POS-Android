package com.mendelev.mpos

import androidx.lifecycle.*
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.ProductInput
import com.mendelev.mpos.domain.warehouse.*
import com.mendelev.mpos.feature.inventory.InventoryViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.time.*

class InventoryReminderEntryTest {
    @Test fun bannerRequestDuringLoadingStartsSavedScheduledCountWithoutAdminAndContinuesSameDraft() = runBlocking {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val db=Room.inMemoryDatabaseBuilder(instrumentation.targetContext,CatalogDatabase::class.java).build()
        val store=ViewModelStore()
        try {
            val catalog=CatalogRepository(db);catalog.initialize()
            catalog.saveProduct(ProductInput("p",null,"Товар",null,"2","1","10",null,true,"product"))
            val repository=InventoryRepository(db,Clock.fixed(Instant.parse("2026-11-18T09:00:00Z"),ZoneOffset.UTC))
            val initial=repository.snapshot()
            val config=InventoryConfig(true,"monthly",setOf("p"))
            repository.commit(InventoryCommand("configure",initial.ownerId,initial.revision,InventoryAction.Configure(config)))
            Administration.session.logout()
            lateinit var model: InventoryViewModel
            instrumentation.runOnMainSync {
                val owner=object:ViewModelStoreOwner {override val viewModelStore=store}
                model=ViewModelProvider(owner,object:ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST") override fun <T:ViewModel> create(modelClass:Class<T>):T=InventoryViewModel(repository) as T
                })[InventoryViewModel::class.java]
                model.openScheduledWork(LocalDate.parse("2026-11-18"))
            }
            val state=withTimeout(20_000) {model.state.first { !it.pending && it.snapshot?.document?.draft!=null }}
            val draft=state.snapshot!!.document.draft!!
            assertEquals("scheduled",draft.type);assertEquals(listOf("p"),draft.products.map {it.id})
            assertEquals(config,state.snapshot!!.document.config)
            instrumentation.runOnMainSync {model.openScheduledWork(LocalDate.parse("2026-11-18"))}
            instrumentation.waitForIdleSync()
            assertEquals(draft,repository.snapshot().document.draft)
            assertFalse(Administration.session.state.value.active)
        } finally {instrumentation.runOnMainSync {store.clear()};db.close()}
    }
}

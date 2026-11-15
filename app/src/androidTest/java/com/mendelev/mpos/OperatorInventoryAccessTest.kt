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

class OperatorInventoryAccessTest {
    @Test fun operatorCanStartCountFixCorrectFinishAndReplayWithoutAdmin()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,CatalogDatabase::class.java).build()
        try {
            standaloneInvoice(db,"operator-inventory")
            val repo=InventoryRepository(db,generation="runtime")
            val initial=repo.snapshot();val p=initial.products.first()
            repo.commit(InventoryCommand("config",initial.ownerId,initial.revision,
                InventoryAction.Configure(InventoryConfig(true,"monthly",setOf(p.id)))))
            Administration.session.logout()
            suspend fun execute(id: String,action: InventoryAction): InventoryCommand {
                val s=repo.snapshot();return InventoryCommand(id,s.ownerId,s.revision,action).also {repo.commit(it)}
            }
            execute("start",InventoryAction.Start("draft","scheduled"))
            // Incomplete count is refused, even though the operator has access.
            try {execute("early",InventoryAction.Finish("draft",false));fail()} catch(e:CatalogFailure) {assertEquals("inventory",e.kind)}
            execute("count",InventoryAction.Count("draft",p,"7","runtime"))
            execute("fix",InventoryAction.Fix("draft",p.id,"runtime"))
            execute("correct",InventoryAction.Correct("draft",p.id,"7","8"))
            val finish=execute("finish",InventoryAction.Finish("draft",false))
            val before=db.catalog().balance(p.id)
            assertEquals("draft",repo.commit(finish));assertEquals(before,db.catalog().balance(p.id))
            val done=repo.snapshot()
            assertNull(done.document.draft);assertEquals("8",done.document.history.single().draft.counts.single().effectiveActual)
            assertNotNull(done.document.config.lastCompleted)
            try {execute("configure-denied",InventoryAction.Configure(done.document.config));fail()} catch(e:CatalogFailure) {assertEquals("access",e.kind)}
            assertFalse(Administration.session.state.value.active)
        } finally {db.close()}
    }
}

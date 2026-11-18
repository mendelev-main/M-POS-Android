package com.mendelev.mpos

import androidx.lifecycle.ViewModelStore
import com.mendelev.mpos.core.access.*
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.warehouse.*
import com.mendelev.mpos.feature.inventory.InventoryViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class,DelicateCoroutinesApi::class,ExperimentalStdlibApi::class)
class InventoryConfigurationAutosaveTest {
    private class Fake:InventoryAccess {
        @Volatile var value=InventorySnapshot("owner",0,InventoryDocument(InventoryConfig(true,"monthly",setOf("p1"),"2026-10-31")),
            (1..3).map {InventoryProduct("p$it","Товар $it","Товары","kg",0,0,"10","2")},"2026-11-18","runtime")
        val writes=mutableListOf<InventoryCommand>()
        val outcomes=mutableMapOf<String,Pair<String,String>>()
        var gate:CompletableDeferred<Unit>?=null
        val entered=CompletableDeferred<Unit>()
        var reject=false;var loseReply=false;var unavailable=false
        override suspend fun snapshot():InventorySnapshot {if(unavailable) error("fixture offline");return value}
        override suspend fun outcome(c:InventoryCommand):String? {
            if(unavailable) error("fixture offline")
            return outcomes[c.commandId]?.also {require(it.first==c.fingerprint())}?.second
        }
        override suspend fun commit(c:InventoryCommand):String {
            entered.complete(Unit);gate?.await();c.validate()
            outcomes[c.commandId]?.let {require(it.first==c.fingerprint());return it.second}
            if(reject) throw CatalogFailure("fixture","Запись отклонена")
            require(c.revision==value.revision)
            val document=when(val action=c.action) {
                is InventoryAction.Configure->{
                    currentCoroutineContext()[AdminAuthorization]?.requireCurrent() ?: error("Missing admin authority")
                    require(action.config.lastCompleted==value.document.config.lastCompleted)
                    value.document.copy(config=action.config)
                }
                is InventoryAction.Start->{
                    require(value.document.draft==null)
                    value.document.copy(draft=InventoryDraft(action.id,action.type,1,"2026-11-01",value.products.filter {it.id in value.document.config.productIds}))
                }
                else->error("Unexpected fixture action")
            }
            value=value.copy(revision=value.revision+1,document=document)
            writes+=c;val id=document.draft?.id ?: "inventory"
            outcomes[c.commandId]=c.fingerprint() to id
            if(loseReply) {loseReply=false;unavailable=true;error("Committed without acknowledgement")}
            return id
        }
    }
    private suspend fun idle(model:InventoryViewModel)=withTimeout(5000) {model.state.first {it.snapshot!=null && !it.pending && !it.configurationSaving && !it.dirty && !it.blocked}}
    private fun fixture(block:suspend (Fake,InventoryViewModel,CoroutineDispatcher)->Unit)=runBlocking {
        val main=newSingleThreadContext("inventory-config-test");Dispatchers.setMain(main)
        val previous=Administration.session;val store=ViewModelStore()
        try {
            Administration.session=AdminSession(PasswordVerifier {true})
            Administration.session.login("fixture".toCharArray())
            val fake=Fake()
            val model=withContext(main) {InventoryViewModel(fake).also {store.put("fixture",it)}}
            idle(model);block(fake,model,main)
        } finally {withContext(main) {store.clear()};Administration.session=previous;Dispatchers.resetMain();main.close()}
    }

    @Test fun rapidSelectionAndPeriodChangesKeepLatestInputDuringSlowWrite()=fixture {fake,model,main->
        fake.gate=CompletableDeferred()
        withContext(main) {model.configure {it.copy(productIds=it.productIds+"p2")}}
        withTimeout(5000) {fake.entered.await()}
        withContext(main) {
            model.configure {it.copy(productIds=it.productIds+"p3")}
            model.configure {it.copy(productIds=it.productIds-"p2",frequency="yearly")}
        }
        assertEquals(setOf("p1","p3"),model.state.value.form!!.productIds)
        assertEquals("yearly",model.state.value.form!!.frequency)
        fake.gate!!.complete(Unit);idle(model)
        assertEquals(model.state.value.form,fake.value.document.config)
        assertEquals(setOf("p1","p3"),fake.value.document.config.productIds)
        assertEquals("2026-10-31",fake.value.document.config.lastCompleted)
        assertEquals(listOf(0L,1L),fake.writes.map {it.revision})
    }

    @Test fun deselectingLastProductDisablesScheduleAndSelectingAgainEnablesIt()=fixture {fake,model,main->
        withContext(main) {model.configure {it.copy(productIds=emptySet())}};idle(model)
        assertFalse(fake.value.document.config.enabled)
        assertFalse(InventoryRules.due(fake.value.document.config,java.time.LocalDate.parse(fake.value.today)))
        withContext(main) {model.configure {it.copy(productIds=setOf("p2"))}};idle(model)
        assertTrue(fake.value.document.config.enabled);assertEquals(setOf("p2"),fake.value.document.config.productIds)
    }

    @Test fun returningToOriginalSelectionWhileWriteIsPendingStillPersistsTheFinalChoice()=fixture {fake,model,main->
        fake.gate=CompletableDeferred()
        withContext(main) {model.configure {it.copy(productIds=it.productIds+"p2")}}
        withTimeout(5000) {fake.entered.await()}
        withContext(main) {model.configure {it.copy(productIds=it.productIds-"p2")}}
        fake.gate!!.complete(Unit);idle(model)
        assertEquals(setOf("p1"),fake.value.document.config.productIds);assertEquals(2,fake.writes.size)
    }

    @Test fun knownFailureRollsBackUnconfirmedSelectionAndKeepsConfirmedConfiguration()=fixture {fake,model,main->
        val before=fake.value.document.config;fake.reject=true
        withContext(main) {model.configure {it.copy(frequency="quarterly")}};idle(model)
        assertEquals(before,fake.value.document.config);assertEquals(before,model.state.value.form)
        assertNotNull(model.state.value.message);assertTrue(fake.writes.isEmpty())
    }

    @Test fun unknownResultIsResolvedWithSameCommandBeforeNewerSelectionIsWritten()=fixture {fake,model,main->
        fake.gate=CompletableDeferred();fake.loseReply=true
        withContext(main) {model.configure {it.copy(productIds=it.productIds+"p2")}}
        withTimeout(5000) {fake.entered.await()}
        withContext(main) {model.configure {it.copy(frequency="yearly")}}
        fake.gate!!.complete(Unit)
        val blocked=withTimeout(5000) {model.state.first {!it.pending && it.blocked && it.unresolved!=null}}
        val command=blocked.unresolved!!
        assertEquals(command.commandId,fake.writes.single().commandId)
        fake.unavailable=false
        withContext(main) {model.retry()};idle(model)
        assertEquals(2,fake.writes.size)
        assertEquals(1,fake.writes.count {it.commandId==command.commandId})
        assertEquals("yearly",fake.value.document.config.frequency)
        assertEquals(setOf("p1","p2"),fake.value.document.config.productIds)
    }

    @Test fun adhocStartWaitsForSelectionAndUsesAllConfirmedProducts()=fixture {fake,model,main->
        fake.gate=CompletableDeferred()
        withContext(main) {model.configure {it.copy(productIds=it.productIds+"p2")}}
        withTimeout(5000) {fake.entered.await()}
        withContext(main) {model.startConfigured("adhoc")}
        assertNull(fake.value.document.draft)
        fake.gate!!.complete(Unit)
        withTimeout(5000) {model.state.first {!it.pending && it.snapshot?.document?.draft!=null}}
        assertEquals(listOf("p1","p2"),fake.value.document.draft!!.products.map {it.id})
        assertEquals(listOf("configure","start"),fake.writes.map {if(it.action is InventoryAction.Configure) "configure" else "start"})
    }

    @Test fun logoutDropsQueuedEditsAndNeverCommitsWithStaleAuthority()=fixture {fake,model,main->
        val before=fake.value.document.config;fake.gate=CompletableDeferred()
        withContext(main) {model.configure {it.copy(productIds=it.productIds+"p2")}}
        withTimeout(5000) {fake.entered.await()}
        withContext(main) {
            model.configure {it.copy(frequency="yearly")}
            Administration.session.logout()
        }
        fake.gate!!.complete(Unit)
        withTimeout(5000) {model.state.first {!it.pending && !it.configurationSaving}}
        assertEquals(before,fake.value.document.config);assertTrue(fake.writes.isEmpty())
        withContext(main) {model.configure {it.copy(frequency="quarterly")}}
        assertEquals(before,model.state.value.form)
    }

    @Test fun changingSettingsDoesNotRewriteTheAlreadyStartedCount()=fixture {fake,model,main->
        withContext(main) {model.startConfigured("adhoc")}
        withTimeout(5000) {model.state.first {!it.pending && it.snapshot?.document?.draft!=null}}
        val draft=fake.value.document.draft!!
        withContext(main) {model.configure {it.copy(frequency="yearly",productIds=setOf("p2","p3"))}};idle(model)
        assertEquals(draft,fake.value.document.draft)
        assertEquals(setOf("p2","p3"),fake.value.document.config.productIds)
    }
}

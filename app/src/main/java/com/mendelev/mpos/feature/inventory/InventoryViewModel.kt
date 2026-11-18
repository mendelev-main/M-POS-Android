package com.mendelev.mpos.feature.inventory

import com.mendelev.mpos.core.access.AdminForms
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.warehouse.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID

data class InventoryInlineCount(val draftId: String,val product: InventoryProduct,val generation: String,val raw: String)
data class InventoryCountForm(val draftId: String,val product: InventoryProduct,val generation: String,val raw: String="",val discarding: Boolean=false)
data class InventoryUi(val snapshot: InventorySnapshot?=null,val form: InventoryConfig?=null,val pending: Boolean=false,val autosaving: Boolean=false,val blocked: Boolean=true,val unresolved: InventoryCommand?=null,val message: String?=null,val countForm: InventoryCountForm?=null,val closedId: String?=null,val canEdit: Boolean=false,val inlineInputs: Map<String,InventoryInlineCount> = emptyMap(),val configurationSaving: Boolean=false) {
    val dirty get()=(form!=null && form!=snapshot?.document?.config) || countForm!=null
}
class InventoryViewModel(private val access: InventoryAccess): ViewModel() {
    private val mutable=MutableStateFlow(InventoryUi());val state=mutable.asStateFlow()
    private val forms=AdminForms(viewModelScope)
    // Configuration is administrative; the active stock count is operational.
    private var configurationRequest: InventoryConfig?=null
    private var configurationJob: Job?=null
    // Only one autosave can be unresolved; retain its first authority without adding every
    // checkbox click to the long-lived administrative form's command registry.
    private var configurationAuthority: Pair<String,com.mendelev.mpos.core.access.AdminAuthorization>?=null
    private fun revoke() {configurationRequest=null;mutable.update {it.copy(form=it.snapshot?.document?.config,configurationSaving=false)}}
    private fun update(change: (InventoryUi)->InventoryUi) {mutable.update {change(it).copy(canEdit=true)}}
    init {forms.watch(::revoke);refresh()}
    private fun available()=!state.value.pending && !state.value.blocked && state.value.unresolved==null
    fun refresh() {
        if(state.value.pending || state.value.unresolved!=null || state.value.dirty || state.value.configurationSaving) return
        forms.reopen(::revoke)
        update {it.copy(pending=true,message=null)}
        viewModelScope.launch {
            try {val s=withContext(Dispatchers.IO) {access.snapshot()};update {it.copy(snapshot=s,form=s.document.config,blocked=false)}}
            catch(e:CancellationException) {throw e}
            catch(_:Exception) {update {it.copy(blocked=true,message="Не удалось прочитать инвентаризацию. Данные не удалены")}}
            finally {update {it.copy(pending=false)}}
        }
    }
    fun change(edit: (InventoryConfig)->InventoryConfig) {if(forms.current() && available() && state.value.countForm==null) update {it.copy(form=it.form?.let(edit),message=null)}}
    /** Latest desired config is retained while the previous revision is being committed. */
    fun configure(edit: (InventoryConfig)->InventoryConfig) {
        val ui=state.value
        val writingConfig=ui.pending && ui.autosaving && ui.configurationSaving && (ui.unresolved==null || ui.unresolved.action is InventoryAction.Configure)
        if(!forms.current() || ui.blocked || ui.countForm!=null || ui.pending && !writingConfig || ui.unresolved!=null && !writingConfig) return
        val base=ui.form ?: ui.snapshot?.document?.config ?: return
        val next=edit(base).let {it.copy(enabled=it.productIds.isNotEmpty(),productIds=it.productIds.toSet())}
        try {InventoryRules.validate(next)} catch(e:Exception) {update {it.copy(message=e.message)};return}
        configurationRequest=next
        update {it.copy(form=next,configurationSaving=true,message=null)}
        drainConfiguration()
    }
    private fun drainConfiguration() {
        if(configurationJob?.isActive==true) return
        configurationJob=viewModelScope.launch {
            try {
                while(true) {
                    state.first {!it.pending}
                    if(!forms.current() || state.value.blocked || state.value.unresolved!=null) break
                    val desired=configurationRequest ?: break
                    val snapshot=state.value.snapshot ?: break
                    if(desired==snapshot.document.config) {configurationRequest=null;break}
                    val command=InventoryCommand(UUID.randomUUID().toString(),snapshot.ownerId,snapshot.revision,InventoryAction.Configure(desired))
                    submit(command,autosaving=true,configurationAutosave=true)?.join()
                    if(state.value.blocked || state.value.unresolved!=null || state.value.snapshot?.document?.config!=desired) {
                        // A known rejection rolls back the selection. Unknown outcomes retain the
                        // same command for retry and do not admit another configuration write.
                        if(state.value.unresolved==null) {configurationRequest=null;update {it.copy(form=it.snapshot?.document?.config)}}
                        break
                    }
                    if(configurationRequest==desired) configurationRequest=null
                }
            } finally {update {it.copy(configurationSaving=configurationRequest!=null)}}
        }
    }
    fun flushConfiguration(done: ()->Unit) {
        viewModelScope.launch {
            configurationJob?.join()
            if(configurationRequest==null && available() && !state.value.dirty) done()
        }
    }
    fun discard() {if(!state.value.pending && state.value.unresolved==null) update {it.copy(form=it.snapshot?.document?.config,message=null)}}
    fun save() {if(!forms.current() || state.value.countForm!=null) return;state.value.form?.let {submitAction(InventoryAction.Configure(it.copy(enabled=true)))}}
    fun start(type: String) {
        if(state.value.dirty) {update {it.copy(message="Сначала сохраните настройки")};return}
        submitAction(InventoryAction.Start(UUID.randomUUID().toString(),type))
    }
    /** Top-bar reminder uses the saved schedule, never the administrative configuration page. */
    fun openScheduledWork(today: java.time.LocalDate=java.time.LocalDate.now()) {
        if(state.value.configurationSaving) {flushConfiguration {openScheduledWork(today)};return}
        viewModelScope.launch {
            state.first { !it.pending }
            if(!available() || state.value.dirty) return@launch
            val snapshot=state.value.snapshot ?: return@launch
            if(InventoryEntryRules.startScheduled(snapshot.document.config,snapshot.document.draft!=null,today)) start("scheduled")
        }
    }
    fun explainIncomplete() {update {it.copy(message="Сначала зафиксируйте остаток каждого товара")}}
    fun startConfigured(type: String) {
        if(state.value.configurationSaving) {flushConfiguration {startConfigured(type)};return}
        if(!available()) return
        if(!state.value.dirty) {start(type);return}
        val snapshot=state.value.snapshot ?: return
        val config=state.value.form ?: return
        val command=InventoryCommand(UUID.randomUUID().toString(),snapshot.ownerId,snapshot.revision,InventoryAction.Configure(config.copy(enabled=true)))
        try {command.validate()} catch(e:Exception) {update {it.copy(message=e.message)};return}
        viewModelScope.launch {
            submit(command)?.join()
            if(!state.value.blocked && state.value.unresolved==null && state.value.snapshot?.document?.config==config.copy(enabled=true)) start(type)
        }
    }
    fun openCount(id: String) {
        if(!available() || state.value.dirty) return
        update {it.copy(pending=true,message=null)}
        viewModelScope.launch {
            try {
                val s=withContext(Dispatchers.IO) {access.snapshot()}
                val d=s.document.draft?.takeIf {it.products.any {p->p.id==id} && it.counts.none {c->c.product.id==id && c.fixed!=null}} ?: throw CatalogFailure("inventory","Строка уже зафиксирована или недоступна")
                val p=s.products.find {it.id==id} ?: throw CatalogFailure("inventory","Для товара недоступен учёт остатков")
                update {it.copy(snapshot=s,form=s.document.config,countForm=InventoryCountForm(d.id,p,s.generation),blocked=false)}
            } catch(e:CancellationException) {throw e}
            catch(e:Exception) {update {it.copy(message=e.message ?: "Не удалось открыть пересчёт")}}
            finally {update {it.copy(pending=false)}}
        }
    }
    fun countRaw(raw: String) {if(available()) update {it.copy(countForm=it.countForm?.copy(raw=raw),message=null)}}
    fun closeCount(force: Boolean=false) {
        if(!available()) return
        update {it.copy(countForm=it.countForm?.let {f->if(!force && f.raw.isNotBlank()) f.copy(discarding=true) else null})}
    }
    fun continueCount() {if(available()) update {it.copy(countForm=it.countForm?.copy(discarding=false))}}
    fun recount() {
        if(!available()) return
        val id=state.value.countForm?.product?.id ?: return
        closeCount(true);openCount(id)
    }
    fun saveCount() {
        val f=state.value.countForm?.takeUnless {it.discarding} ?: return
        submitAction(InventoryAction.Count(f.draftId,f.product,f.raw,f.generation))
    }
    fun fix(id: String) {
        if(state.value.dirty) return
        val s=state.value.snapshot ?: return;val d=s.document.draft ?: return
        submitAction(InventoryAction.Fix(d.id,id,s.generation))
    }
    fun correct(id: String,expected: String,actual: String) {
        if(!available()) return
        val d=state.value.snapshot?.document?.draft ?: return
        submitAction(InventoryAction.Correct(d.id,id,expected,actual))
    }
    fun finish(cancelled: Boolean) {
        if(!available() || state.value.dirty) return
        val d=state.value.snapshot?.document?.draft ?: return
        if(!cancelled && InventoryClosingRules.summary(d).remaining!=0) {update {it.copy(message="Сначала зафиксируйте остаток каждого товара")};return}
        submitAction(InventoryAction.Finish(d.id,cancelled))
    }
    fun consumeClosed() {update {it.copy(closedId=null)}}
    private fun submitAction(a: InventoryAction) {
        if(!available()) return
        val s=state.value.snapshot ?: return
        val c=InventoryCommand(UUID.randomUUID().toString(),s.ownerId,s.revision,a)
        try {c.validate();submit(c)} catch(e:Exception) {update {it.copy(message=e.message ?: "Проверьте настройки")}}
    }
    private var inlineJob: Job?=null
    private var requestedFix: String?=null
    private var afterFlush: (() -> Unit)?=null
    fun inlineRaw(id: String,raw: String) {
        val u=state.value
        if((u.blocked || u.unresolved!=null) && !u.pending) return
        val snapshot=u.snapshot ?: return;val draft=snapshot.document.draft ?: return
        if(draft.counts.any {it.product.id==id && it.fixed!=null}) return
        val product=snapshot.products.find {it.id==id} ?: return
        update {it.copy(inlineInputs=it.inlineInputs+(id to InventoryInlineCount(draft.id,product,snapshot.generation,raw)),message=null)}
        drainInline()
    }
    fun fixInline(id: String) {
        if(!available()) return
        val input=state.value.inlineInputs[id]
        if(input==null) {fix(id);return}
        try {InventoryRules.actual(input.raw)} catch(e:Exception) {update {it.copy(message=e.message)};return}
        requestedFix=id;drainInline()
    }
    fun flushInline(done: ()->Unit) {
        if((state.value.unresolved!=null || state.value.blocked) && !state.value.pending) return
        afterFlush=done;drainInline()
    }
    private fun drainInline() {
        if(inlineJob?.isActive==true) return
        inlineJob=viewModelScope.launch {
            delay(300)
            while(true) {
                if(state.value.pending) {delay(30);continue}
                if(state.value.blocked || state.value.unresolved!=null) break
                val entry=state.value.inlineInputs.entries.firstOrNull()
                if(entry==null) {
                    val id=requestedFix;requestedFix=null
                    if(id!=null) {fix(id);while(state.value.pending) delay(20);if(state.value.snapshot?.document?.draft?.counts?.find {it.product.id==id}?.fixed==null) {afterFlush=null;break}}
                    val done=afterFlush;afterFlush=null;done?.invoke();break
                }
                val (id,input)=entry
                val snapshot=state.value.snapshot ?: break
                if(snapshot.document.draft?.id!=input.draftId) {afterFlush=null;requestedFix=null;update {it.copy(inlineInputs=it.inlineInputs-id)};continue}
                val action=InventoryAction.Count(input.draftId,input.product,input.raw,input.generation)
                val command=InventoryCommand(UUID.randomUUID().toString(),snapshot.ownerId,snapshot.revision,action)
                try {command.validate()} catch(e:Exception) {afterFlush=null;requestedFix=null;update {it.copy(message=e.message)};break}
                submit(command,autosaving=true)?.join()
                val saved=state.value.snapshot?.document?.draft?.counts?.find {it.product.id==id}
                if(state.value.blocked || state.value.unresolved!=null || saved?.raw!=input.raw || !InventoryRules.sameStock(saved.product,input.product) || saved.generation!=input.generation) {afterFlush=null;requestedFix=null;break}
                update {it.copy(inlineInputs=if(it.inlineInputs[id]==input) it.inlineInputs-id else it.inlineInputs)}
            }
        }
    }
    fun retry() {
        if(!state.value.pending) state.value.unresolved?.let {command->
            val job=submit(command,autosaving=command.action is InventoryAction.Configure)
            if(command.action is InventoryAction.Configure) viewModelScope.launch {job?.join();drainConfiguration()}
        }
    }
    private fun submit(c: InventoryCommand,autosaving: Boolean=false,configurationAutosave: Boolean=false): Job? {
        val permit=try {if(c.action is InventoryAction.Configure) {
            configurationAuthority?.takeIf {it.first==c.commandId}?.second
                ?: if(configurationAutosave) forms.permit().also {configurationAuthority=c.commandId to it} else forms.command(c.commandId)
        } else null} catch(e:CatalogFailure) {update {it.copy(message=e.message)};return null}
        update {it.copy(pending=true,autosaving=autosaving,unresolved=c,message=null)}
        return viewModelScope.launch {
            try {withContext(Dispatchers.IO) {access.outcome(c) ?: if(permit!=null) permit.write {access.commit(c)} else access.commit(c)};saved(c)}
            catch(e:CancellationException) {throw e}
            catch(e:Exception) {
                try {
                    if(withContext(Dispatchers.IO) {access.outcome(c)}!=null) saved(c)
                    else {val s=withContext(Dispatchers.IO) {access.snapshot()};update {it.copy(snapshot=s,unresolved=null,blocked=false,message=if(e is CatalogFailure) e.message else "Изменение не сохранено. Повторите действие")}}
                } catch(e2:CancellationException) {throw e2}
                catch(_:Exception) {update {it.copy(blocked=true,unresolved=c,message="Результат неизвестен. Проверьте результат той же команды")}}
            } finally {update {it.copy(pending=false,autosaving=false)}}
        }
    }
    private suspend fun saved(c: InventoryCommand) {
        // Keep the current form and rows mounted until the fresh snapshot is ready.
        update {it.copy(unresolved=null,countForm=null,closedId=(c.action as? InventoryAction.Finish)?.draftId,message=null)}
        try {val s=withContext(Dispatchers.IO) {access.snapshot()};update {it.copy(snapshot=s,form=if(c.action is InventoryAction.Configure && configurationRequest!=null) it.form else s.document.config,blocked=false)}}
        catch(e:CancellationException) {throw e}
        catch(_:Exception) {update {it.copy(blocked=true,form=null,message="Изменение сохранено. Повторите чтение")}}
    }
}

package com.mendelev.mpos.feature.shift

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.shift.*
import com.mendelev.mpos.smartx.SmartXInfo
import com.mendelev.mpos.smartx.SmartXOpenExchange
import com.mendelev.mpos.smartx.SmartXOpenTrace
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID

data class CashForm(val type: String,val shiftId: String,val revision: Long,val actor: String,val available: Long,val amount: String="",val note: String="")
data class ShiftUi(val loading: Boolean=true,val pending: Boolean=false,val fatal: Boolean=false,val snapshot: ShiftSnapshot?=null,val message: String?=null,val cashForm: CashForm?=null,val cashUnresolved: ShiftCashCommand?=null,val cashHistory: List<ShiftCashMovement> = emptyList(),val cashiers: List<com.mendelev.mpos.domain.staff.Employee> = emptyList(),val staffLoading: Boolean=true,val staffMessage: String?=null,val dashboard: ShiftDashboard?=null,val dashboardMessage: String?=null,val historyLoading: Boolean=false,val historyMessage: String?=null,val committedCashId: String?=null,val terminalPending: String?=null)
class ShiftViewModel(private val repo: ShiftRepository,private val cash: ShiftCashAccess=repo.cashAccess()): ViewModel() {
    private val mutable=MutableStateFlow(ShiftUi());val state=mutable.asStateFlow()
    private val closePreview=MutableStateFlow<SmartXInfo?>(null)
    internal val terminalClosePreview=closePreview.asStateFlow()
    private val terminalCashChanges=MutableStateFlow(0)
    internal val terminalCashVersion=terminalCashChanges.asStateFlow()
    private val feedback=com.mendelev.mpos.core.ui.TransientMessages(viewModelScope)
    val notices=feedback.state
    private var watcher: Job?=null
    private var watchGeneration=0L
    private var historyGeneration=0L
    private var historyJob: Job?=null
    internal data class OpenDiagnostic(val generation: Long, val exchanges: List<SmartXOpenExchange>)
    private val openTrace = MutableStateFlow<OpenDiagnostic?>(null)
    internal val openDiagnostic = openTrace.asStateFlow()

    init {
        watch()
        viewModelScope.launch {
            Administration.session.state.collect {
                openTrace.update { trace -> trace?.takeIf { Administration.session.current(it.generation) } }
            }
        }
    }
    private fun watch() {val generation=++watchGeneration;watcher?.cancel();watcher=viewModelScope.launch {
        try {
            withContext(Dispatchers.IO) {repo.initialize()}
            loadTerminalPending()
            repo.observe().flowOn(Dispatchers.IO).collect {s->val h=withContext(Dispatchers.IO) {s.last?.id?.let {cash.history(it)}.orEmpty()};if(generation==watchGeneration) publish(s,h)}
        } catch(e:CancellationException) {throw e}
        catch(_:Exception) {currentCoroutineContext().ensureActive();if(generation==watchGeneration) mutable.update {it.copy(loading=false,fatal=true,message="Не удалось прочитать смену. Перезапустите приложение")}}
    }}
    private suspend fun publish(s: ShiftSnapshot,history: List<ShiftCashMovement>?=null) {
        ++historyGeneration;historyJob?.cancel()
        mutable.update {it.copy(historyLoading=false,historyMessage=null)}
        val dashboard=try {withContext(Dispatchers.IO) {repo.dashboard()}} catch(e: CancellationException) {throw e} catch(_:Exception) {null}
        mutable.update {if((it.snapshot?.revision ?: -1)>s.revision) it else it.copy(loading=false,snapshot=s,cashHistory=history ?: it.cashHistory,
            dashboard=dashboard?.takeIf {d->d.snapshot.revision==s.revision},dashboardMessage=if(dashboard==null) "Не удалось прочитать итоги и историю смен. Повторите чтение." else null)}
    }

    fun loadMoreHistory() {
        val ui=state.value;val base=ui.dashboard ?: return;val cursor=base.nextHistory ?: return
        if(ui.loading || ui.pending || ui.fatal || ui.historyLoading) return
        val generation=historyGeneration
        mutable.update {it.copy(historyLoading=true,historyMessage=null)}
        historyJob=viewModelScope.launch {
            try {
                val page=withContext(Dispatchers.IO) {repo.dashboard(cursor)}
                if(generation==historyGeneration && state.value.dashboard?.nextHistory==cursor) {
                    if(page.snapshot.revision==base.snapshot.revision) mutable.update {it.copy(
                        dashboard=base.copy(summaries=(base.summaries+page.history).distinctBy {row->row.shift.id},nextHistory=page.nextHistory))}
                    else mutable.update {it.copy(historyMessage="Смена изменилась. Обновите историю.")}
                }
            } catch(e:CancellationException) {throw e}
            catch(_:Exception) {if(generation==historyGeneration) mutable.update {it.copy(historyMessage="Не удалось загрузить предыдущие смены. Повторите попытку.")}}
            finally {if(generation==historyGeneration) mutable.update {it.copy(historyLoading=false)}}
        }
    }

    private var staffJob: Job?=null
    fun loadCashiers() {
        staffJob?.cancel()
        mutable.update {it.copy(staffLoading=true,staffMessage=null)}
        staffJob=viewModelScope.launch {
            try {val rows=withContext(Dispatchers.IO) {repo.employeeAccess().snapshot().employees.filter {it.cashierEligible}};mutable.update {it.copy(cashiers=rows,staffLoading=false)}}
            catch(e:CancellationException) {throw e}
            catch(_:Exception) {mutable.update {it.copy(staffLoading=false,cashiers=emptyList(),staffMessage="Не удалось прочитать сотрудников. Повторите чтение")}}
        }
    }
    private suspend fun loadTerminalPending(): Boolean {
        val label=withContext(Dispatchers.IO) {repo.pendingTerminal()?.command?.kind?.label}
        mutable.update {it.copy(terminalPending=label)}
        return label!=null
    }

    fun resumeTerminal(pin: String?=null, shiftDone: (String,Boolean)->Unit) {
        if(state.value.pending || state.value.terminalPending==null) return
        mutable.update {it.copy(pending=true,message=null)}
        viewModelScope.launch {
            try {
                val (command,snapshot)=withContext(Dispatchers.IO) {
                    if(!pin.isNullOrBlank()) repo.authorizeTerminal(pin)
                    repo.resumeTerminal() to repo.snapshot()
                }
                loadTerminalPending()
                when(command.kind) {
                    RegisterKind.DEPOSIT, RegisterKind.WITHDRAW -> {
                        if (command.terminalOnly) terminalCashSaved()
                        else {
                            mutable.update {it.copy(cashUnresolved=command.cashCommand())}
                            cashSaved()
                        }
                    }
                    RegisterKind.OPEN, RegisterKind.CLOSE -> {
                        publish(snapshot)
                        snapshot.last?.id?.let {shiftDone(it,command.kind==RegisterKind.CLOSE)}
                        feedback.show(if(command.kind==RegisterKind.CLOSE) "Смена закрыта" else "Смена открыта")
                    }
                }
            } catch(e:CancellationException) {throw e}
            catch(e:Exception) {
                loadTerminalPending()
                mutable.update {it.copy(message=if(e is CatalogFailure) e.message else "Не удалось проверить результат iKassa")}
            } finally {mutable.update {it.copy(pending=false)}}
        }
    }

    fun dismiss() {mutable.update {it.copy(message=null)}}
    internal fun moveTerminalCash(deposit: Boolean, amount: String) {
        val ui = state.value
        if (ui.loading || ui.pending || ui.fatal || ui.terminalPending != null || ui.cashUnresolved != null || ui.cashForm!=null) return
        mutable.update { it.copy(pending=true, message=null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val kind = if(deposit) RegisterKind.DEPOSIT else RegisterKind.WITHDRAW
                    repo.moveTerminalCash(UUID.randomUUID().toString(),kind,ShiftRules.cash(amount))
                }
                terminalCashSaved()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                loadTerminalPending()
                mutable.update { it.copy(message=if(e is CatalogFailure) e.message else "Не удалось выполнить операцию на F20") }
            } finally { mutable.update { it.copy(pending=false) } }
        }
    }

    private fun terminalCashSaved() {
        terminalCashChanges.update { it+1 }
        feedback.show("Наличные в F20 обновлены")
    }
    private fun command(block: suspend (String) -> Unit,done: () -> Unit) {
        if(state.value.loading || state.value.pending || state.value.fatal || state.value.cashForm!=null || state.value.cashUnresolved!=null || state.value.terminalPending!=null) return
        mutable.update {it.copy(pending=true,message=null)}
        val id=UUID.randomUUID().toString()
        viewModelScope.launch {
            try {
                val next=withContext(Dispatchers.IO) {block(id);repo.snapshot()}
                publish(next);done();feedback.show(if(next.active!=null) "Смена открыта" else "Смена закрыта")
            } catch(e:CancellationException) {throw e}
            catch(e:CatalogFailure) {loadTerminalPending();mutable.update {it.copy(message=e.message)}}
            catch(e:IllegalStateException) {loadTerminalPending();mutable.update {it.copy(message=e.message ?: "Не удалось сохранить смену")}}
            catch(_:Exception) {loadTerminalPending();mutable.update {it.copy(message="Не удалось сохранить смену. Повторите действие")}}
            finally {mutable.update {it.copy(pending=false)}}
        }
    }
    fun open(revision: Long, previous: String?, actor: String, done: () -> Unit) {
        val session = Administration.session
        val generation = session.state.value.generation
        command({ id ->
            openTrace.value = null
            if (session.current(generation)) {
                val trace = SmartXOpenTrace(active = { session.current(generation) }) { exchange, complete ->
                    openTrace.update { old ->
                        if (!session.current(generation)) old
                        else {
                            val steps = old?.exchanges.orEmpty()
                            OpenDiagnostic(generation, (if (complete) steps.dropLast(1) else steps) + exchange)
                        }
                    }
                }
                withContext(trace) { repo.open(id, revision, previous, actor) }
            } else repo.open(id, revision, previous, actor)
        }, done)
    }
    internal fun terminalCloseEnabled() = repo.terminalCloseEnabled()

    internal fun loadTerminalClose() {
        if (state.value.pending) return
        closePreview.value = null
        if (!terminalCloseEnabled()) return
        mutable.update { it.copy(pending=true, message=null) }
        viewModelScope.launch {
            try { closePreview.value = withContext(Dispatchers.IO) { repo.previewTerminalClose() } }
            catch (e: CancellationException) { throw e }
            catch (e: CatalogFailure) { mutable.update { it.copy(message=e.message) } }
            catch (_: Exception) { mutable.update { it.copy(message="Не удалось прочитать остаток наличных F20") } }
            finally { mutable.update { it.copy(pending=false) } }
        }
    }

    fun close(id: String,revision: Long,token: String,actor: String,done: () -> Unit) {
        val approved = closePreview.value
        if (terminalCloseEnabled() && approved == null) return
        command({
            closePreview.value = null
            repo.closeWithCarry(it,id,revision,token,actor,approved)
        },done)
    }
    fun refresh() {if(!state.value.pending && state.value.cashUnresolved==null && state.value.cashForm==null) {mutable.update {it.copy(loading=true,fatal=false,message=null)};watch()}}
    fun cashOpen(type: String) {
        val ui=state.value;val s=ui.snapshot ?: return;val active=s.active ?: return
        if(ui.pending || ui.loading || ui.fatal || ui.cashForm!=null || ui.cashUnresolved!=null || ui.terminalPending!=null) return
        mutable.update {it.copy(cashForm=CashForm(type,active.id,s.revision,active.actorId,s.currentCash),message=null)}
    }
    fun cashEdit(amount: String?=null,note: String?=null) {
        if(state.value.pending || state.value.cashUnresolved!=null) return
        mutable.update {it.copy(cashForm=it.cashForm?.let {f->f.copy(amount=amount ?: f.amount,note=note ?: f.note)},message=null)}
    }
    fun cashClose() {if(!state.value.pending && state.value.cashUnresolved==null) mutable.update {it.copy(cashForm=null,message=null)}}
    fun cashSave() {
        val ui=state.value;val f=ui.cashForm ?: return
        if(ui.pending || ui.fatal || ui.cashUnresolved!=null || ui.terminalPending!=null) return
        try {val c=ShiftCashCommand(UUID.randomUUID().toString(),f.shiftId,f.revision,f.actor,f.type,ShiftCashRules.amount(f.amount),f.note.trim());c.validate();cashSubmit(c)}
        catch(e:Exception) {mutable.update {it.copy(message=e.message ?: "Проверьте сумму и комментарий")}}
    }
    fun cashRetry() {if(!state.value.pending) state.value.cashUnresolved?.let(::cashSubmit)}
    private fun cashSubmit(c: ShiftCashCommand) {
        mutable.update {it.copy(pending=true,cashUnresolved=c,message=null)}
        viewModelScope.launch {
            try {withContext(Dispatchers.IO) {cash.outcome(c) ?: cash.commit(c)};cashSaved()}
            catch(e:CancellationException) {throw e}
            catch(e:Exception) {
                try {
                    if(loadTerminalPending()) mutable.update {it.copy(cashForm=null,cashUnresolved=null,
                        message=if(e is CatalogFailure) e.message else "Проверьте результат операции iKassa")}
                    else if(withContext(Dispatchers.IO) {cash.outcome(c)}!=null) cashSaved()
                    else {val s=withContext(Dispatchers.IO) {repo.snapshot()};publish(s);mutable.update {it.copy(cashUnresolved=null,message=if(e is CatalogFailure) e.message else "Операция не сохранена. Повторите действие")}}
                } catch(e2:CancellationException) {throw e2}
                catch(_:Exception) {mutable.update {it.copy(cashUnresolved=c,message="Результат неизвестен. Проверьте результат той же операции")}}
            } finally {mutable.update {it.copy(pending=false)}}
        }
    }
    private suspend fun cashSaved() {
        feedback.show("Операция с наличными сохранена")
        mutable.update {it.copy(cashForm=null,committedCashId=it.cashUnresolved?.commandId,cashUnresolved=null,message=null)}
        try {val s=withContext(Dispatchers.IO) {repo.snapshot()};val h=withContext(Dispatchers.IO) {s.last?.id?.let {cash.history(it)}.orEmpty()};publish(s,h);mutable.update {it.copy(fatal=false)};if(watcher?.isActive!=true) watch()}
        catch(e:CancellationException) {throw e}
        catch(_:Exception) {mutable.update {it.copy(fatal=true,message="Операция сохранена. Повторите чтение смены")}}
    }

}

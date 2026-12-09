package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.shift.*
import com.mendelev.mpos.smartx.SmartXIntegration
import com.mendelev.mpos.smartx.SmartXTarget
import com.mendelev.mpos.smartx.SmartXInfo
import kotlinx.coroutines.flow.*
import java.time.Clock
import java.util.UUID

class ShiftRepository(private val db: CatalogDatabase,private val clock: Clock=Clock.systemDefaultZone(),private val afterWrite: (() -> Unit)?=null,
    private val terminalTarget: (SmartXIntegration)->SmartXTarget?={null},
    private val terminalReportDestination: ()->String?={null}) {
    private val dao=db.shifts()
    suspend fun dashboard(before: ShiftHistoryCursor?=null)=db.shiftDashboard(before)
    fun employeeAccess(): EmployeeAccess=EmployeeRepository(db)
    fun cashAccess(): ShiftCashAccess=ShiftCashRepository(db,clock)
    private fun register() = SmartXRegister(db,this,ShiftCashRepository(db,clock))
    internal suspend fun pendingTerminal() = SmartXRegisterStore(db).load()
    internal suspend fun resumeTerminal() = register().resume()
    internal suspend fun moveTerminalCash(id: String, kind: RegisterKind, amount: Long) {
        val target = terminalTarget(SmartXIntegration.MOVEMENTS)
            ?: throw CatalogFailure("smartx", "Включите внесение и изъятие для iKassa в сетевых настройках")
        val current = snapshot()
        val shift = current.active
        register().start(RegisterCommand(kind, id, current.revision, shift?.id, shift?.actorId ?: current.ownerId,
            amount, terminalOnly = true), target)
    }
    internal suspend fun authorizeTerminal(pin: String) {
        val target = checkNotNull(pendingTerminal()).target
        com.mendelev.mpos.smartx.SmartXHttp.authorize(target.ip,target.port,pin)
    }
    internal suspend fun validateTerminalCommand(command: RegisterCommand, cash: ShiftCashRepository) {
        check(db.inTransaction())
        val s = snapshot()
        check(s.revision < Long.MAX_VALUE && db.catalog().result(command.id) == null)
        with(command) {
            when (kind) {
                RegisterKind.OPEN -> ShiftRules.open(s,revision,shift,EmployeeRepository(db).cashier(actor),id,clock.millis(),clock.zone.id)
                RegisterKind.CLOSE -> ShiftRules.close(s,checkNotNull(shift),revision,token,amount,actor,clock.millis())
                RegisterKind.DEPOSIT, RegisterKind.WITHDRAW -> cash.movement(cashCommand(),s)
            }
        }
    }
    suspend fun initialize() {CatalogRepository(db).initialize();db.withTransaction {dao.initialize(ShiftRegisterEntity())}}
    fun observe(): Flow<ShiftSnapshot> = dao.observe().filterNotNull().map {snapshot()}
    suspend fun snapshot(): ShiftSnapshot=db.withTransaction {
        val config=db.catalog().config() ?: error("Хранилище не открыто")
        val register=dao.register() ?: error("Касса не открыта")
        val last=register.lastShiftId?.let {dao.shift(it) ?: error("Не найдена смена")}
        val active=dao.active()
        check(active.size<=1 && active.all {it.id==last?.id && it.activeSlot==1 && it.closedAt==null}) {"Нарушен журнал смен"}
        check(last==null || last.registerId==config.registerId && (last.closedAt==null)==(last.activeSlot==1)) {"Нарушен статус смены"}
        val cash=if(last==null) 0L else if(last.closedAt!=null) last.expectedCash ?: error("Не сохранён итог смены") else {
            val manual=ShiftCashRecordStore(db).inShifts(listOf(last.id))
            // Exact aggregate: historical event ordering must not create a temporary negative/overflow.
            val legacy=db.workspace().document(WebCandidateDatabase.BASELINE)?.let {org.json.JSONObject(it.payload).getJSONObject("cashDeltas").optLong(last.id,0)} ?: 0L
            val sales=db.sales().inShift(last.id).fold(last.openingCash.toBigInteger()+legacy.toBigInteger()) {sum,r->
                check(r.cash>=0 && r.deliveryCashOut>=0)
                sum+r.cash.toBigInteger()-r.deliveryCashOut.toBigInteger()
            }
            val withManual=manual.fold(sales) {sum,m->if(m.command.type=="deposit") sum+m.command.amount.toBigInteger() else sum-m.command.amount.toBigInteger()}
            db.refunds().inShift(last.id).fold(withManual) {sum,r->
                check(r.cash>=0 && r.deliveryCashCredit>=0)
                sum+r.deliveryCashCredit.toBigInteger()-r.cash.toBigInteger()
            }.longValueExact().also {check(it>=0) {"Некорректный остаток кассы"}}
        }
        ShiftSnapshot(config.registerId,config.ownerId,register.revision,last?.domain(),Math.subtractExact(cash,last?.openingCash ?: 0L))
    }
    private suspend fun replay(command: String,fp: String): String? {
        require(command.isNotBlank())
        val old=db.catalog().result(command) ?: return null
        if(old.fingerprint!=fp) throw CatalogFailure("conflict","Команда уже использована для другого изменения")
        check(dao.shift(old.resultId)!=null) {"Не найден результат смены"}
        return old.resultId
    }
    private suspend fun record(command: String,fp: String,shift: Shift,revision: Long,action: String) {
        dao.register(ShiftRegisterEntity(revision=revision+1,lastShiftId=shift.id));afterWrite?.invoke()
        db.catalog().result(ResultEntity(command,fp,shift.id));afterWrite?.invoke()
        db.catalog().audit(AuditEntity(UUID.randomUUID().toString(),command,shift.actorId,"shift.$action",shift.id,clock.millis()));afterWrite?.invoke()
    }
    suspend fun open(command: String,revision: Long,previousId: String?,actor: String): String {
        val target = terminalTarget(SmartXIntegration.OPEN)
        if (target == null) return openLocal(command,revision,previousId,actor)
        db.withTransaction { replay(command,CatalogRules.fingerprint("shift.open.v1",revision,previousId,actor)) }?.let { return it }
        return register().start(RegisterCommand(RegisterKind.OPEN,command,revision,previousId,actor),target)
    }
    internal suspend fun openLocal(command: String,revision: Long,previousId: String?,actor: String,
        attempt: RegisterAttempt?=null): String=InstallationGate.write {db.withTransaction {
        val fp=CatalogRules.fingerprint("shift.open.v1",revision,previousId,actor)
        replay(command,fp)?.let {return@withTransaction it}
        SmartXRegisterStore(db).consume(attempt,command)
        val state=snapshot();check(state.revision<Long.MAX_VALUE)
        val shift=ShiftRules.open(state,revision,previousId,EmployeeRepository(db).cashier(actor),UUID.randomUUID().toString(),clock.millis(),clock.zone.id)
        dao.insert(shift.entity());afterWrite?.invoke();record(command,fp,shift,state.revision,"open");shift.id
    }}
    internal fun terminalCloseEnabled() = terminalTarget(SmartXIntegration.CLOSE) != null
    internal suspend fun previewTerminalClose(): SmartXInfo? =
        terminalTarget(SmartXIntegration.CLOSE)?.let { register().previewClose(it) }

    internal suspend fun closeWithCarry(command: String, id: String, revision: Long, token: String,
        actor: String, approved: SmartXInfo? = null): String {
        val currentCash = snapshot().currentCash
        return close(command, id, revision, token, currentCash, actor, approved)
    }

    suspend fun close(command: String,id: String,revision: Long,token: String,counted: Long,actor: String, approved: SmartXInfo? = null): String {
        val target = terminalTarget(SmartXIntegration.CLOSE)
        if (approved != null && approved.target != target) throw CatalogFailure("smartx", "Подключение F20 изменилось. Проверьте данные заново")
        if (target == null) return closeLocal(command,id,revision,token,counted,actor)
        db.withTransaction { replay(command,CatalogRules.fingerprint("shift.close.v1",id,revision,token,counted,actor)) }?.let { return it }
        return register().start(RegisterCommand(RegisterKind.CLOSE,command,revision,id,actor,counted,token),target,approved)
    }
    internal suspend fun closeLocal(command: String,id: String,revision: Long,token: String,counted: Long,actor: String,
        attempt: RegisterAttempt?=null): String=InstallationGate.write {db.withTransaction {
        val fp=CatalogRules.fingerprint("shift.close.v1",id,revision,token,counted,actor)
        replay(command,fp)?.let {return@withTransaction it}
        SmartXRegisterStore(db).consume(attempt,command)
        val state=snapshot();check(state.revision<Long.MAX_VALUE)
        SplitPaymentRepository(db).requireNone()
        val shift=ShiftRules.close(state,id,revision,token,counted,actor,clock.millis())
        dao.update(shift.entity());afterWrite?.invoke()
        if(attempt?.zReport!=null) {
            val recipient=runCatching {terminalReportDestination()}.getOrNull()
            SmartXZReportStore(db).record(id,attempt,recipient)
        }
        record(command,fp,shift,state.revision,"close");shift.id
    }}
    /** Future sale must call this inside its own Room transaction, never just from a button. */
    suspend fun requireActive(id: String,revision: Long): Shift {
        check(db.inTransaction()) {"Допуск продажи требует транзакции"}
        val state=snapshot()
        if(state.revision!=revision || state.active?.id!=id) throw CatalogFailure("shift","Для операции нужна актуальная открытая смена")
        return state.active!!
    }
}

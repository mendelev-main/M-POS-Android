package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.core.access.AdminAuthorization
import com.mendelev.mpos.core.access.AdminCapability
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.staff.*
import java.time.Clock
import java.util.UUID

/** Missing document means a new, empty directory; never materialize the legacy owner as an employee. */
data class EmployeeSnapshot(val ownerId: String,val employees: List<Employee>,val activeActorId: String?)
interface EmployeeAccess {
    suspend fun snapshot(): EmployeeSnapshot
    suspend fun commit(command: EmployeeCommand): String
    suspend fun outcome(command: EmployeeCommand): String?
}
class EmployeeRepository(private val db: CatalogDatabase,private val clock: Clock=Clock.systemUTC(),
    private val afterWrite: (() -> Unit)?=null,private val afterCommit: (() -> Unit)?=null): EmployeeAccess {
    internal suspend fun rows(): List<Employee> =db.workspace().document(EmployeeCodec.KEY)?.let {EmployeeCodec.decode(it.payload)}.orEmpty()
    internal suspend fun withPayHistory(employees: List<Employee>): List<Employee> {
        val legacy = employees.filter { it.payHistory.isEmpty() && !it.deleted && it.management.pay != null }
        val dates = legacy.map { it.id }.chunked(400).flatMap { db.catalog().employeeConfigurationDates(it) }
            .associate { it.targetId to it.at }
        return employees.map { employee ->
            val at = dates[employee.id]
            if (at == null) employee else employee.copy(payHistory=listOf(EmployeePayChange(at,employee.management.pay)))
        }
    }

    override suspend fun snapshot(): EmployeeSnapshot = directory(false)
    suspend fun managementSnapshot(generation: Long): EmployeeSnapshot =
        Administration.session.readAuthorized(AdminAuthorization(Administration.session,generation),AdminCapability.MANAGEMENT) {
            directory(true)
        }
    private suspend fun directory(includeManagement: Boolean): EmployeeSnapshot {
        CatalogRepository(db).initialize()
        return db.withTransaction {
            val active=db.shifts().active();check(active.size<=1) {"Нарушен журнал смен"}
            val employees = rows().filterNot {it.deleted}.sortedWith(compareBy({CatalogRules.key(it.name)},{it.id}))
            EmployeeSnapshot(db.catalog().config()!!.ownerId,
                if (includeManagement) employees else employees.map {it.copy(management=EmployeeManagement(),payHistory=emptyList())},active.singleOrNull()?.actorId)
        }
    }
    override suspend fun outcome(command: EmployeeCommand): String? {
        val c=command.validated()
        return db.catalog().result(c.commandId)?.let {
            if(it.fingerprint!=c.fingerprint()) throw CatalogFailure("conflict","Команда уже использована для другого изменения")
            it.resultId
        }
    }
    override suspend fun commit(command: EmployeeCommand): String {
        val c=command.validated()
        val capability = if(c.action is EmployeeAction.Configure) AdminCapability.MANAGEMENT else AdminCapability.GENERAL
        val result=InstallationGate.write {db.adminTransaction(capability) {
            SmartXRegisterStore(db).requireNone()
            val config=db.catalog().config() ?: error("Хранилище не открыто")
            if(config.ownerId!=c.actorId) throw CatalogFailure("owner","Недопустимый автор изменения сотрудников")
            outcome(c)?.let {return@adminTransaction it}
            val doc=db.workspace().document(EmployeeCodec.KEY)
            val active=db.shifts().active();check(active.size<=1) {"Нарушен журнал смен"}
            val previousRows=withPayHistory(rows())
            val resultRows=EmployeeMutations.apply(previousRows,c,active.singleOrNull()?.actorId)
            val now=clock.millis();require(now>=0)
            val legacyNew = (c.action as? EmployeeAction.Save)?.takeIf { it.revision == null }
            val admissionAdjusted = if (legacyNew != null && !Administration.session.allows(AdminCapability.MANAGEMENT))
                resultRows.map { if(it.id==legacyNew.id) it.copy(canOpenCashShift=false) else it } else resultRows
            val target=when(val a=c.action) {is EmployeeAction.Save->a.id;is EmployeeAction.Configure->a.id;is EmployeeAction.Delete->a.id}
            val previous=previousRows.find { it.id==target }
            val next=admissionAdjusted.map { employee ->
                if(employee.id!=target) employee else {
                    val pay=employee.management.pay.takeUnless { employee.deleted }
                    val prior=employee.payHistory
                    val last=prior.lastOrNull()
                    if(pay==last?.pay) employee else {
                        val at=maxOf(now,last?.at ?: now)
                        employee.copy(payHistory=prior.dropLast(if(last?.at==at) 1 else 0)+EmployeePayChange(at,pay))
                    }
                }
            }
            db.workspace().put(WorkspaceDocument(EmployeeCodec.KEY,Math.addExact(doc?.revision ?: 0,1),EmployeeCodec.encode(next)));afterWrite?.invoke()
            db.catalog().result(ResultEntity(c.commandId,c.fingerprint(),target));afterWrite?.invoke()
            db.catalog().audit(AuditEntity(UUID.randomUUID().toString(),c.commandId,c.actorId,when(c.action) {is EmployeeAction.Save->"employee.save";is EmployeeAction.Configure->"employee.configure";is EmployeeAction.Delete->"employee.delete"},target,now));afterWrite?.invoke()
            target
        }}
        afterCommit?.invoke();return result
    }
    /** Resolve at shift commit; UI identity and role are never trusted. */
    internal suspend fun cashier(id: String): Employee =rows().singleOrNull {it.id==id && it.cashierEligible}
        ?: throw CatalogFailure("employee","У сотрудника нет допуска к открытию смены")
}

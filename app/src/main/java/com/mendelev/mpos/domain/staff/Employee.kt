package com.mendelev.mpos.domain.staff

import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.catalog.CatalogRules

/** Stable identity; deleted IDs stay reserved. Historical documents keep their own name snapshot. */
data class Employee(val id: String,val name: String,val phone: String,val role: String,val revision: Long,val deleted: Boolean=false,
    val canOpenCashShift: Boolean = true, val management: EmployeeManagement = EmployeeManagement(),
    val payHistory: List<EmployeePayChange> = emptyList()) {
    val selectable: Boolean get()=!deleted
    val cashierEligible: Boolean get()=selectable && canOpenCashShift
}
enum class EmployeePayPeriod { SHIFT, MONTH }
data class EmployeePay(val amountMinor: Long, val period: EmployeePayPeriod)
data class EmployeePayChange(val at: Long, val pay: EmployeePay?)
data class EmployeeManagement(val position: String = "", val telegramId: String = "", val pay: EmployeePay? = null) {
    fun validated(): EmployeeManagement {
        val title = position.trim()
        val telegram = telegramId.trim()
        if (title.length > 100 || title.any { it.isISOControl() })
            throw CatalogFailure("employee", "Должность должна быть не длиннее 100 символов")
        if (telegram.isNotEmpty() && !telegram.matches(Regex("[1-9][0-9]{0,19}")))
            throw CatalogFailure("employee", "Введите числовой Telegram ID сотрудника")
        if (pay != null && pay.amountMinor !in 0..99_999_999_999L)
            throw CatalogFailure("employee", "Проверьте размер ставки")
        return copy(position = title, telegramId = telegram)
    }
}
sealed interface EmployeeAction {
    data class Save(val id: String,val revision: Long?,val name: String,val phone: String,val role: String): EmployeeAction
    data class Configure(val id: String,val revision: Long?,val name: String,val phone: String,
        val canOpenCashShift: Boolean,val management: EmployeeManagement): EmployeeAction
    data class Delete(val id: String,val revision: Long): EmployeeAction
}
data class EmployeeCommand(val commandId: String,val actorId: String,val action: EmployeeAction) {
    fun validated(): EmployeeCommand {
        EmployeeRules.id(commandId);EmployeeRules.id(actorId)
        val a=when(val v=action) {
            is EmployeeAction.Save->{
                EmployeeRules.id(v.id)
                if(v.revision!=null && v.revision<1) throw CatalogFailure("employee","Некорректная версия сотрудника")
                v.copy(name=EmployeeRules.name(v.name),phone=EmployeeRules.phone(v.phone),role=EmployeeRules.role(v.role))
            }
            is EmployeeAction.Configure -> {
                EmployeeRules.id(v.id)
                if (v.revision != null && v.revision < 1) throw CatalogFailure("employee", "Некорректная версия сотрудника")
                v.copy(name=EmployeeRules.name(v.name),phone=EmployeeRules.phone(v.phone),management=v.management.validated())
            }
            is EmployeeAction.Delete->{EmployeeRules.id(v.id);if(v.revision<1) throw CatalogFailure("employee","Некорректная версия сотрудника");v}
        }
        return copy(action=a)
    }
    fun fingerprint(): String=when(val a=validated().action) {
        is EmployeeAction.Save->CatalogRules.fingerprint("employee.save.v1",actorId,a.id,a.revision,a.name,a.phone,a.role)
        is EmployeeAction.Configure -> CatalogRules.fingerprint("employee.configure.v1",actorId,a.id,a.revision,a.name,a.phone,
            a.canOpenCashShift,a.management.position,a.management.telegramId,a.management.pay?.amountMinor,a.management.pay?.period)
        is EmployeeAction.Delete->CatalogRules.fingerprint("employee.delete.v1",actorId,a.id,a.revision)
    }
}
object EmployeeRules {
    fun id(value: String) {
        if(value.isBlank() || value!=value.trim() || value.length>100 || value.any {it.isISOControl()}) throw CatalogFailure("employee","Некорректный идентификатор сотрудника или команды")
    }
    fun name(value: String): String {
        val name=value.trim()
        if(name.isEmpty() || name.codePointCount(0,name.length)>200 || name.any {it.isISOControl()}) throw CatalogFailure("name","Введите ФИО сотрудника от 1 до 200 символов")
        return name
    }
    fun phone(value: String): String {
        val phone=value.trim()
        if(phone.length>64 || phone.any {it.isISOControl()}) throw CatalogFailure("phone","Телефон — до 64 символов без управляющих знаков")
        return phone
    }
    fun role(value: String): String {
        if(value !in setOf("employee","admin")) throw CatalogFailure("role","Выберите сотрудника или администратора")
        return value
    }
    fun validate(record: Employee) {
        id(record.id)
        if(record.revision<1 || name(record.name)!=record.name || phone(record.phone)!=record.phone) throw CatalogFailure("employee","Некорректная запись сотрудника")
        role(record.role)
        require(record.management.validated() == record.management)
        require(record.payHistory.zipWithNext().all { (first, next) -> first.at < next.at })
        record.payHistory.forEach {
            require(it.at >= 0)
            EmployeeManagement(pay=it.pay).validated()
        }
        if(record.payHistory.isNotEmpty())
            require(record.payHistory.last().pay == record.management.pay.takeUnless { record.deleted })
    }
    /** Source employeeDisplayName, including hyphenated given names. This is presentation only. */
    fun displayName(name: String): String {
        val parts=name.trim().split(Regex("\\s+")).filter {it.isNotEmpty()}
        return when(parts.size) {
            0->"Сотрудник"
            1->parts[0]
            else->parts[0]+" "+parts.drop(1).take(2).joinToString(" ") {part->
                part.split('-').filter {it.isNotEmpty()}.joinToString("-") {piece->String(Character.toChars(piece.codePointAt(0))).uppercase(java.util.Locale.forLanguageTag("ru"))+"."}
            }
        }
    }
}

/** Caller supplies the active shift from the same transaction as the write. */
object EmployeeMutations {
    fun apply(rows: List<Employee>,command: EmployeeCommand,activeActorId: String?): List<Employee> {
        val c=command.validated()
        val id=when(val a=c.action) {is EmployeeAction.Save->a.id;is EmployeeAction.Configure->a.id;is EmployeeAction.Delete->a.id}
        val existing=rows.find {it.id==id}
        if(id==activeActorId && c.action !is EmployeeAction.Configure) throw CatalogFailure("activeEmployee","Сначала закройте смену: любые изменения её кассира запрещены")
        val next=when(val a=c.action) {
            is EmployeeAction.Save->{
                if(a.revision==null) {
                    if(existing!=null) conflict()
                    Employee(id,a.name,a.phone,a.role,1)
                } else {
                    if(existing==null || existing.deleted || existing.revision!=a.revision) conflict()
                    existing.copy(name=a.name,phone=a.phone,role=a.role,revision=Math.addExact(existing.revision,1))
                }
            }
            is EmployeeAction.Configure -> {
                if (a.revision == null) {
                    if (existing != null) conflict()
                    Employee(id,a.name,a.phone,"employee",1,canOpenCashShift=a.canOpenCashShift,management=a.management)
                } else {
                    if (existing == null || existing.deleted || existing.revision != a.revision) conflict()
                    if (id == activeActorId && (a.name != existing.name || a.phone != existing.phone))
                        throw CatalogFailure("activeEmployee","ФИО и телефон кассира можно изменить после закрытия смены")
                    existing.copy(name=a.name,phone=a.phone,revision=Math.addExact(existing.revision,1),
                        canOpenCashShift=a.canOpenCashShift,management=a.management)
                }
            }
            is EmployeeAction.Delete->{
                if(existing==null || existing.deleted || existing.revision!=a.revision) conflict()
                existing.copy(deleted=true,revision=Math.addExact(existing.revision,1))
            }
        }
        return rows.filterNot {it.id==id}+next
    }
    private fun conflict(): Nothing=throw CatalogFailure("conflict","Сотрудник изменился. Повторите чтение и откройте карточку заново")
}

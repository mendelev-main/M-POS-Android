package com.mendelev.mpos.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mendelev.mpos.core.access.AdminAuthorization
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.CatalogRules
import com.mendelev.mpos.domain.management.IndirectExpense
import com.mendelev.mpos.domain.management.IndirectExpensePeriod
import com.mendelev.mpos.domain.staff.*
import com.mendelev.mpos.feature.staff.EmployeeEditorDialog
import kotlinx.coroutines.*
import java.math.BigDecimal
import java.util.UUID

@Composable internal fun ManagementContactsScreen(generation: Long,onBack: ()->Unit) {
    val context = LocalContext.current
    val db = remember(context) { CatalogDatabase.get(context) }
    val employees = remember(db) { EmployeeRepository(db) }
    val contacts = remember(db) { ManagementContactsRepository(db) }
    val authorization = remember(generation) { AdminAuthorization(Administration.session,generation) }
    val scope = rememberCoroutineScope()
    val feedback=remember(scope) {TransientMessages(scope)}
    val notice by feedback.state.collectAsState()
    var directory by remember(generation) { mutableStateOf<EmployeeSnapshot?>(null) }
    var owner by remember(generation) { mutableStateOf<ManagementContacts?>(null) }
    var selected by remember(generation) { mutableStateOf<Employee?>(null) }
    var expenseId by remember(generation) { mutableStateOf<String?>(null) }
    var ownerOpen by remember(generation) { mutableStateOf(false) }
    var busy by remember(generation) { mutableStateOf(false) }
    var error by remember(generation) { mutableStateOf<String?>(null) }
    var refresh by remember(generation) { mutableIntStateOf(0) }

    LaunchedEffect(generation,refresh) {
        try {
            val (staff, savedContacts) = withContext(Dispatchers.IO + authorization) {
                employees.managementSnapshot(generation) to contacts.read()
            }
            directory = staff
            owner = savedContacts
        } catch(e: CancellationException) {
            throw e
        } catch(e: Exception) {
            error = e.message ?: "Не удалось открыть «Управление»"
        }
    }

    fun save(success: String,command: suspend () -> Unit,done: () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO + authorization) { command() }
                done()
                feedback.show(success)
                directory = null
                owner = null
                refresh++
            } catch(e: CancellationException) {
                throw e
            } catch(e: Exception) {
                error = e.message ?: "Не удалось сохранить данные"
            } finally {
                busy = false
            }
        }
    }

    BackHandler(enabled=!busy) { onBack() }
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(Modifier.fillMaxSize().testTag("managementScreen")) {
            MposAppBar {}
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(26.dp),
                verticalArrangement=Arrangement.spacedBy(16.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                    MposButton("Назад",onBack,enabled=!busy,style=ActionStyle.Outline)
                    Text("Управление",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
                }
                if(selected==null && !ownerOpen && expenseId==null) error?.let { MposNotice(it,true) }
                val staff = directory
                if (staff == null || owner == null) {
                    if(error==null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else MposButton("Повторить",{error=null;refresh++},style=ActionStyle.Outline)
                } else {
                    ManagementSection("Сотрудники", actions={
                        SettingsRoundAction("+","Добавить сотрудника",{
                            selected=Employee(UUID.randomUUID().toString(),"","","employee",0,canOpenCashShift=false)
                            error=null
                        },enabled=!busy)
                    }) {
                        if(staff.employees.isEmpty()) Text("Сотрудников пока нет")
                        staff.employees.forEach { employee ->
                            val details = listOf(employee.management.position,
                                if(employee.cashierEligible) "Может открывать смену" else "Без допуска к смене")
                            SettingsDirectoryRow(employee.name,details.filter(String::isNotBlank).joinToString(" · "),
                                Modifier.fillMaxWidth(),onClick={selected=employee;error=null})
                        }
                    }
                    ManagementSection("Косвенные расходы", actions={
                        SettingsRoundAction("+","Добавить расход",{
                            expenseId=UUID.randomUUID().toString()
                            error=null
                        },enabled=!busy)
                    }) {
                        val expenses=owner!!.indirectExpenses
                        if(expenses.isEmpty()) Text("Расходов пока нет")
                        expenses.forEach { expense ->
                            val amount=expenseAmount(expense.amountMinor)
                            SettingsDirectoryRow(expense.name,"$amount BYN · ${expense.period.label()}",
                                Modifier.fillMaxWidth(),onClick={expenseId=expense.id;error=null})
                        }
                    }
                    ManagementSection("Владелец") {
                        val contact = owner!!.owner
                        SettingsDirectoryRow(contact.name.ifBlank { "Контакты владельца" },
                            listOf(contact.phone,contact.email).filter(String::isNotBlank).joinToString(" · "),
                            Modifier.fillMaxWidth(),onClick={ownerOpen=true;error=null})
                    }
                }
            }
        }

        MposTopNotice(notice)
    }

    selected?.let { employee ->
        ManagementEmployeeDialog(employee,directory?.activeActorId==employee.id,busy,error,
            onClose={selected=null;error=null}) { action ->
            val ownerId = directory?.ownerId ?: return@ManagementEmployeeDialog
            val command=EmployeeCommand(UUID.randomUUID().toString(),ownerId,action)
            save("Изменение сотрудника сохранено",{ employees.commit(command) },{selected=null})
        }
    }
    val savedManagement=owner
    val currentExpenseId=expenseId
    if(savedManagement!=null && currentExpenseId!=null) {
        val expenses=savedManagement.indirectExpenses
        val expense=expenses.find { it.id==currentExpenseId }
        IndirectExpenseDialog(currentExpenseId,expense,busy,error,onClose={expenseId=null;error=null}) { edited ->
            val list=when {
                edited==null -> expenses.filterNot { it.id==currentExpenseId }
                expense==null -> expenses+edited
                else -> expenses.map { if(it.id==edited.id) edited else it }
            }
            save(if(edited==null) "Расход удалён" else "Расход сохранён",{contacts.save(savedManagement.copy(indirectExpenses=list),generation)},{expenseId=null})
        }
    }
    if(ownerOpen) owner?.let { saved ->
        ManagementOwnerDialog(saved.owner,busy,error,onClose={ownerOpen=false;error=null}) { contact ->
            save("Контакты владельца сохранены",{ contacts.save(saved.copy(owner=contact),generation) },{ownerOpen=false})
        }
    }
}

@Composable private fun ManagementSection(title: String,actions: @Composable RowScope.()->Unit={},content: @Composable ColumnScope.()->Unit) {
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(22.dp),
        border=BorderStroke(1.dp,MaterialTheme.colorScheme.outline),color=MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                actions()
            }
            content()
        }
    }
}

@Composable private fun ManagementEmployeeDialog(employee: Employee,active: Boolean,busy: Boolean,error: String?,
    onClose: ()->Unit,onSave: (EmployeeAction.Configure)->Unit) {
    var name by remember(employee.id) { mutableStateOf(employee.name) }
    var phone by remember(employee.id) { mutableStateOf(employee.phone) }
    var position by remember(employee.id) { mutableStateOf(employee.management.position) }
    var telegram by remember(employee.id) { mutableStateOf(employee.management.telegramId) }
    var allowed by remember(employee.id) { mutableStateOf(employee.canOpenCashShift) }
    val rate = employee.management.pay
    var pay by remember(employee.id) { mutableStateOf(rate?.let { BigDecimal.valueOf(it.amountMinor,2).toPlainString().replace('.',',') }.orEmpty()) }
    var period by remember(employee.id) { mutableStateOf(rate?.period ?: EmployeePayPeriod.SHIFT) }
    var inputError by remember(employee.id) { mutableStateOf<String?>(null) }
    EmployeeEditorDialog(
        isNew=employee.revision==0L,
        name=name,
        phone=phone,
        onNameChange={name=it},
        onPhoneChange={phone=it},
        onClose=onClose,
        onSave=save@{
            val payment = try {
                pay.takeIf(String::isNotBlank)?.let {
                    EmployeePay(CatalogRules.decimal(it,2,"ставка").toBigDecimal().movePointRight(2).longValueExact(),period)
                }
            } catch(e: Exception) {
                inputError=e.message ?: "Проверьте размер ставки"
                return@save
            }
            inputError=null
            onSave(EmployeeAction.Configure(employee.id,employee.revision.takeIf {it>0},name,phone,allowed,
                EmployeeManagement(position,telegram,payment)))
        },
        enabled=!busy,
        error=inputError ?: error,
        identityEditable=!active,
    ) {
        MposWebField(position,{position=it},"Должность","managementEmployeePosition",!busy)
        MposWebField(telegram,{telegram=it},"Telegram ID","managementEmployeeTelegram",!busy)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("Может открывать кассовую смену",Modifier.weight(1f))
            Switch(allowed,{allowed=it},enabled=!busy)
        }
        MposWebField(pay,{pay=it;inputError=null},"Ставка, BYN","managementEmployeePay",!busy,numeric=true)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf(EmployeePayPeriod.SHIFT to "За смену",EmployeePayPeriod.MONTH to "За месяц").forEach { (value,label) ->
                MposPosControl(label,{period=value},Modifier.weight(1f),!busy,
                    if(period==value) PosControl.Cash else PosControl.Secondary)
            }
        }
    }
}

@Composable private fun ManagementOwnerDialog(contact: ManagementContact,busy: Boolean,error: String?,
    onClose: ()->Unit,onSave: (ManagementContact)->Unit) {
    var form by remember(contact) { mutableStateOf(contact) }
    MposWebModal("Владелец",onClose,!busy) {
        error?.let { MposNotice(it,true) }
        MposWebField(form.name,{form=form.copy(name=it)},"ФИО","managementOwnerName",!busy)
        MposWebField(form.phone,{form=form.copy(phone=it)},"Телефон","managementOwnerPhone",!busy)
        MposWebField(form.email,{form=form.copy(email=it)},"Почта","managementOwnerEmail",!busy)
        MposWebField(form.telegramId,{form=form.copy(telegramId=it)},"Telegram ID","managementOwnerTelegram",!busy)
        MposWebActions(onClose,"Сохранить",{
            onSave(form.copy(name=form.name.trim(),phone=form.phone.trim(),email=form.email.trim(),telegramId=form.telegramId.trim()))
        },!busy)
    }
}

private fun expenseAmount(amountMinor: Long): String =
    BigDecimal.valueOf(amountMinor,2).toPlainString().replace('.',',')

private fun IndirectExpensePeriod.label(): String = when(this) {
    IndirectExpensePeriod.SHIFT -> "За смену"
    IndirectExpensePeriod.MONTH -> "За месяц"
}

@Composable
private fun IndirectExpenseDialog(id: String,expense: IndirectExpense?,busy: Boolean,error: String?,
    onClose: ()->Unit,onSave: (IndirectExpense?)->Unit) {
    var name by remember(id) { mutableStateOf(expense?.name.orEmpty()) }
    var amount by remember(id) { mutableStateOf(expense?.amountMinor?.let(::expenseAmount).orEmpty()) }
    var period by remember(id) { mutableStateOf(expense?.period ?: IndirectExpensePeriod.MONTH) }
    var inputError by remember(id) { mutableStateOf<String?>(null) }
    var confirmDelete by remember(id) { mutableStateOf(false) }
    if(confirmDelete) {
        MposWebModal("Удалить расход?",{confirmDelete=false},!busy) {
            error?.let { MposNotice(it,true) }
            Text(expense?.name.orEmpty())
            Row(Modifier.fillMaxWidth().padding(top=18.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                MposPosControl("Отмена",{confirmDelete=false},Modifier.weight(1f),!busy,PosControl.Secondary)
                MposPosControl("Удалить",{onSave(null)},Modifier.weight(1f),!busy,PosControl.Delete)
            }
        }
        return
    }
    MposWebModal(if(expense==null) "Новый расход" else "Косвенный расход",onClose,!busy) {
        (inputError ?: error)?.let { MposNotice(it,true) }
        MposWebField(name,{name=it;inputError=null},"Название","indirectExpenseName",!busy,placeholder="Электроэнергия")
        MposWebField(amount,{amount=it;inputError=null},"Сумма, BYN","indirectExpenseAmount",!busy,numeric=true)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            IndirectExpensePeriod.entries.forEach { value ->
                MposPosControl(value.label(),{period=value},Modifier.weight(1f),!busy,
                    if(period==value) PosControl.Cash else PosControl.Secondary)
            }
        }
        MposWebActions(onClose,if(expense==null) "Добавить" else "Сохранить",{
            val edited=try {
                val minor=CatalogRules.decimal(amount,2,"сумма расхода").toBigDecimal().movePointRight(2).longValueExact()
                IndirectExpense(id,name,minor,period).validated()
            } catch(e: IllegalArgumentException) {
                inputError=e.message ?: "Проверьте данные расхода"
                return@MposWebActions
            }
            onSave(edited)
        },!busy,saveEnabled=name.isNotBlank() && amount.isNotBlank())
        if(expense!=null) MposPosControl("Удалить",{confirmDelete=true},Modifier.fillMaxWidth().padding(top=10.dp),
            !busy,PosControl.Delete,height=48.dp,radius=16.dp)
    }
}

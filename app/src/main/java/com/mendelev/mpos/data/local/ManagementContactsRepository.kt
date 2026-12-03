package com.mendelev.mpos.data.local

import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.domain.management.IndirectExpense
import com.mendelev.mpos.domain.management.IndirectExpensePeriod
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

data class ManagementContact(val id: String,val phone: String="",val email: String="",val telegramId: String="",val name: String="")
data class ManagementContacts(val revision: Long=0,val owner: ManagementContact=ManagementContact("owner"),val administrators: List<ManagementContact> = emptyList(),
    val indirectExpenses: List<IndirectExpense> = emptyList())

object ManagementContactsCodec {
    const val KEY="management.contacts.v1"
    fun validate(c: ManagementContacts): ManagementContacts {
        require(c.revision>=0 && c.owner.id=="owner" && c.administrators.size<=100) {"Некорректные контакты"}
        val rows=listOf(c.owner)+c.administrators
        require(rows.map {it.id}.distinct().size==rows.size && rows.all {it.id.isNotBlank() && it.id.length<=100}) {"Повторяющийся контакт"}
        rows.forEach {
            require(it.phone.length<=64 && it.email.length<=254 && it.telegramId.length<=64 && it.name.length<=200 && it.name.none { c->c.isISOControl() }) {"Слишком длинное значение"}
            require(it.email.isBlank() || Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+").matches(it.email)) {"Проверьте почту"}
            require(it.telegramId.isBlank() || Regex("-?[0-9]+").matches(it.telegramId)) {"Telegram ID должен содержать цифры"}
        }
        require(c.indirectExpenses.map { it.id }.distinct().size==c.indirectExpenses.size) {"Повторяющийся расход"}
        c.indirectExpenses.forEach { require(it.validated()==it) {"Некорректное название расхода"} }
        return c
    }
    private fun json(c: ManagementContact)=JSONObject().put("id",c.id).put("phone",c.phone).put("email",c.email).put("telegramId",c.telegramId).apply { if(c.name.isNotBlank()) put("name",c.name) }
    private fun contact(j: JSONObject)=ManagementContact(j.getString("id"),j.getString("phone"),j.getString("email"),j.getString("telegramId"),j.optString("name"))
    fun encode(c: ManagementContacts): String {
        validate(c)
        val version=when {
            c.indirectExpenses.isNotEmpty() -> 3
            (listOf(c.owner)+c.administrators).any { it.name.isNotBlank() } -> 2
            else -> 1
        }
        return JSONObject().put("version",version).put("owner",json(c.owner))
            .put("administrators",JSONArray(c.administrators.map(::json))).apply {
                if(version==3) put("indirectExpenses",JSONArray(c.indirectExpenses.map { expense ->
                    JSONObject().put("id",expense.id).put("name",expense.name)
                        .put("amountMinor",expense.amountMinor).put("period",expense.period.name)
                }))
            }.toString()
    }

    fun decode(raw: String,revision: Long): ManagementContacts {
        val j=JSONObject(raw)
        val version=j.getInt("version")
        require(version in 1..3) {"Неизвестная версия данных управления"}
        val administrators=j.getJSONArray("administrators")
        val expenses=if(version==3) j.getJSONArray("indirectExpenses").let { entries ->
            List(entries.length()) { index ->
                val entry=entries.getJSONObject(index)
                val amount=entry.get("amountMinor")
                require(amount is Number) {"Некорректная сумма расхода"}
                IndirectExpense(entry.getString("id"),entry.getString("name"),amount.toString().toLong(),
                    IndirectExpensePeriod.valueOf(entry.getString("period")))
            }
        } else emptyList()
        return validate(ManagementContacts(revision,contact(j.getJSONObject("owner")),
            List(administrators.length()) {contact(administrators.getJSONObject(it))},expenses))
    }
}

class ManagementContactsRepository(private val db: CatalogDatabase,private val afterWrite: (() -> Unit)?=null) {
    private suspend fun readUnchecked(): ManagementContacts = db.workspace().document(ManagementContactsCodec.KEY)?.let {ManagementContactsCodec.decode(it.payload,it.revision)} ?: ManagementContacts()
    /** Used inside the report's authorized or trusted owner-report read transaction. */
    internal suspend fun reportExpenses(): List<IndirectExpense> = readUnchecked().indirectExpenses

    suspend fun read():ManagementContacts=Administration.session.readAuthorized(capability=com.mendelev.mpos.core.access.AdminCapability.MANAGEMENT) {readUnchecked()}
    fun observe()=db.workspace().observeDocument(ManagementContactsCodec.KEY).map {row->Administration.session.readAuthorized(capability=com.mendelev.mpos.core.access.AdminCapability.MANAGEMENT) {row?.let {ManagementContactsCodec.decode(it.payload,it.revision)} ?: ManagementContacts()}}
    suspend fun save(value: ManagementContacts,generation: Long) {
        val payload=ManagementContactsCodec.encode(value)
        InstallationGate.write {db.adminTransaction(com.mendelev.mpos.core.access.AdminCapability.MANAGEMENT) {
            check(Administration.session.state.value.generation==generation) {"Сессия администратора завершена"}
            check(readUnchecked().revision==value.revision) {"Данные управления изменились. Откройте окно заново"}
            db.workspace().put(WorkspaceDocument(ManagementContactsCodec.KEY,Math.addExact(value.revision,1),payload))
            afterWrite?.invoke()
        }}
    }
}

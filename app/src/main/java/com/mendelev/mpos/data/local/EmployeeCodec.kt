package com.mendelev.mpos.data.local

import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.staff.*
import org.json.JSONArray
import org.json.JSONObject

/** Legacy directories retain their shift admission and have empty management fields. */
object EmployeeCodec {
    const val KEY="employees"
    fun encode(records: List<Employee>): String {
        records.forEach(EmployeeRules::validate)
        require(records.map {it.id}.distinct().size==records.size)
        val dated = records.any { it.payHistory.isNotEmpty() }
        val extended = dated || records.any { !it.canOpenCashShift || it.management != EmployeeManagement() }
        return JSONObject().put("version",if(dated) 3 else if(extended) 2 else 1).put("items",JSONArray(records.map {
            JSONObject().put("id",it.id).put("name",it.name).put("phone",it.phone).put("role",it.role)
                .put("revision",it.revision).put("deleted",it.deleted).apply {
                    if (extended) {
                        put("canOpenCashShift",it.canOpenCashShift)
                        put("position",it.management.position)
                        put("telegramId",it.management.telegramId)
                        it.management.pay?.let { rate ->
                            put("pay",encodePay(rate))
                        }
                    }
                    if (dated) put("payHistory",JSONArray(it.payHistory.map { change ->
                        JSONObject().put("at",change.at).apply { change.pay?.let { rate -> put("pay",encodePay(rate)) } }
                    }))
                }
        })).toString()
    }
    private fun encodePay(rate: EmployeePay) = JSONObject().put("amountMinor",rate.amountMinor).put("period",rate.period.name)
    private fun pay(row: JSONObject): EmployeePay? {
        if (!row.has("pay")) return null
        val value = row.getJSONObject("pay")
        require(value.get("amountMinor") is Number)
        return EmployeePay(value.get("amountMinor").toString().toLong(),EmployeePayPeriod.valueOf(value.getString("period")))
    }

    fun decode(raw: String): List<Employee> =try {
        val j=JSONObject(raw)
        require(j.get("version") is Int && j.getInt("version") in 1..3)
        val version = j.getInt("version")
        val extended = version >= 2
        val a=j.getJSONArray("items")
        (0 until a.length()).map {i->
            val row=a.getJSONObject(i)
            fun text(key: String): String {val value=row.get(key);require(value is String);return value}
            require(row.get("revision") is Number && row.get("deleted") is Boolean)
            val pay = if (extended) pay(row) else null
            val history = if (version == 3) row.getJSONArray("payHistory").let { entries ->
                List(entries.length()) { index ->
                    val entry = entries.getJSONObject(index)
                    require(entry.get("at") is Number)
                    EmployeePayChange(entry.get("at").toString().toLong(),pay(entry))
                }
            } else emptyList()
            if (extended) require(row.get("canOpenCashShift") is Boolean)
            val management = if (extended) EmployeeManagement(text("position"),text("telegramId"),pay) else EmployeeManagement()
            Employee(text("id"),text("name"),text("phone"),text("role"),row.get("revision").toString().toLong(),row.getBoolean("deleted"),
                !extended || row.getBoolean("canOpenCashShift"),management,history)
                .also(EmployeeRules::validate)
        }.also {rows->require(rows.map {it.id}.distinct().size==rows.size)}
    } catch(_: Exception) {throw CatalogFailure("employeeFormat","Не удалось прочитать сотрудников. Данные не сброшены")}
}

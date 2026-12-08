package com.mendelev.mpos.smartx

import android.content.Context
import androidx.room.withTransaction
import com.mendelev.mpos.core.access.AdminCapability
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.data.local.CatalogDatabase
import com.mendelev.mpos.data.local.SmartXCheckout
import com.mendelev.mpos.domain.catalog.CatalogFailure
import org.json.JSONObject

/** Device-local binding: a restored database must never select another tablet's terminal. */
internal class SmartXSettings(context: Context) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences("smartx-terminal", Context.MODE_PRIVATE)

    fun target(): SmartXTarget? = preferences.getString("target", null)?.let {
        JSONObject(it).let { j -> SmartXTarget(j.getString("ip"), j.getString("register"), j.getString("serial")) }
    }

    suspend fun save(target: SmartXTarget?, generation: Long) = InstallationGate.write {
        val db = CatalogDatabase.get(app)
        db.withTransaction {
            SmartXCheckout(db).requireNone()
            Administration.session.requireCapability(AdminCapability.NETWORK)
            if (!Administration.session.current(generation)) throw CatalogFailure("access", "Сессия администрирования закрыта")
            val encoded = target?.let { JSONObject().put("ip", it.ip).put("register", it.register).put("serial", it.serial).toString() }
            check(preferences.edit().putString("target", encoded).commit()) { "Не удалось сохранить настройки терминала" }
        }
    }
}

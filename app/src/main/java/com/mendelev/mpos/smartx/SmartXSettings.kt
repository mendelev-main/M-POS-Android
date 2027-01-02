package com.mendelev.mpos.smartx

import android.content.Context
import androidx.room.withTransaction
import com.mendelev.mpos.core.access.AdminCapability
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.data.local.CatalogDatabase
import com.mendelev.mpos.data.local.SmartXCheckout
import com.mendelev.mpos.data.local.SaleRepository
import com.mendelev.mpos.domain.catalog.CatalogFailure
import org.json.JSONObject

enum class SmartXIntegration(val label: String) {
    CARD("Оплата картой"), CASH("Оплата наличными"), REFUND("Возврат средств"), OPEN("Открытие смены"),
    CLOSE("Закрытие смены"), MOVEMENTS("Изъятие и внесение наличных")
}

internal data class SmartXConfiguration(
    val target: SmartXTarget,
    val integrations: Set<SmartXIntegration>,
    val cashSendEvery: Int = 0,
    val cashSendBaseline: Long = 0
) {
    fun json(): JSONObject = target.json().put("integrations", org.json.JSONArray(integrations.map { it.name }))
        .put("cashSendEvery", cashSendEvery).put("cashSendBaseline", cashSendBaseline)

    fun sendNextCashSale(completed: Long): Boolean {
        if (cashSendEvery <= 0 || SmartXIntegration.CASH !in integrations) return false
        val sinceBaseline = if (completed >= cashSendBaseline) completed - cashSendBaseline else completed
        return sinceBaseline % cashSendEvery.toLong() == cashSendEvery.toLong() - 1
    }
    companion object {
        fun fromJson(json: JSONObject): SmartXConfiguration {
            val rows = json.optJSONArray("integrations")
            val enabled = if (rows == null) setOf(SmartXIntegration.CARD) else
                (0 until rows.length()).map { SmartXIntegration.valueOf(rows.getString(it)) }.toSet()
            return SmartXConfiguration(SmartXTarget.fromJson(json), enabled,
                json.optInt("cashSendEvery").coerceAtLeast(0), json.optLong("cashSendBaseline").coerceAtLeast(0L))
        }
    }
}

/** Device-local binding: a restored database must never select another tablet's terminal. */
internal class SmartXSettings(context: Context) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences("smartx-terminal", Context.MODE_PRIVATE)

    fun read(): SmartXConfiguration? = preferences.getString("target", null)?.let {
        SmartXConfiguration.fromJson(JSONObject(it))
    }

    fun target(integration: SmartXIntegration): SmartXTarget? =
        read()?.takeIf { integration in it.integrations }?.target

    suspend fun defaultCashTerminal(): Boolean {
        val config = read() ?: return false
        if (config.cashSendEvery == 0 || SmartXIntegration.CASH !in config.integrations) return false
        return config.sendNextCashSale(SaleRepository(CatalogDatabase.get(app)).completedCashSales())
    }

    suspend fun save(config: SmartXConfiguration?, generation: Long) = InstallationGate.write {
        val db = CatalogDatabase.get(app)
        db.withTransaction {
            Administration.session.requireCapability(AdminCapability.NETWORK)
            if (!Administration.session.current(generation)) throw CatalogFailure("access", "Сессия администрирования закрыта")
            val previous = read()
            com.mendelev.mpos.data.local.SmartXRefundStore(db).requireNone()
            if (config != null) {
                val onlyDisabling = previous?.target == config.target &&
                    previous?.integrations?.containsAll(config.integrations) == true
                if (!onlyDisabling) {
                    SmartXCheckout(db).requireNone()
                    com.mendelev.mpos.data.local.SmartXRegisterStore(db).requireNone()
                }
            }
            val encoded = config?.let {
                val baseline = if (previous?.cashSendEvery == it.cashSendEvery) previous.cashSendBaseline
                    else SaleRepository(db).completedCashSales()
                it.copy(cashSendBaseline = baseline).json().toString()
            }
            check(preferences.edit().putString("target", encoded).commit()) { "Не удалось сохранить настройки терминала" }
        }
    }
}

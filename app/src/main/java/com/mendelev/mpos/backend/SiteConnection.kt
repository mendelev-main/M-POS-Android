package com.mendelev.mpos.backend

import android.content.Context
import com.mendelev.mpos.data.local.OnlineAcceptance
import com.mendelev.mpos.data.recovery.AppDataset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** This tablet's participation is independent of the shared backend key and portable backups. */
internal class SiteConnection private constructor(context: Context) {
    companion object {
        @Volatile private var instance: SiteConnection? = null
        fun get(context: Context): SiteConnection = instance ?: synchronized(this) {
            instance ?: SiteConnection(context.applicationContext).also { instance = it }
        }
    }

    private val preferences = context.getSharedPreferences("local-site-participation", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(
        if (preferences.contains("enabled")) preferences.getBoolean("enabled", false)
        else runCatching {
            val existing = BackendAccess(context, 0).store.read()
            siteInitiallyEnabled(existing, AppDataset.paths(context).id)
        }.getOrDefault(false)
    )
    val enabled = state.asStateFlow()

    init {
        // Seal the upgrade default before the administrator can save a new URL or restore data.
        if (!preferences.contains("enabled")) preferences.edit().putBoolean("enabled", state.value).apply()
    }

    fun requireEnabled() {
        check(enabled.value) { "Подключение к сайту на этом планшете выключено" }
    }

    internal fun save(enabled: Boolean) {
        check(preferences.edit().putBoolean("enabled", enabled).commit()) {
            "Не удалось сохранить режим подключения планшета"
        }
        state.value = enabled
    }
}

internal fun siteInitiallyEnabled(settings: BackendSettings, dataset: String): Boolean =
    settings.url.isNotBlank() && settings.deviceKey.isNotBlank() && settings.datasetId == dataset


// Paid orders may still need a cashier to mark them ready. A recorded ready intent can wait.
internal fun siteOrderBlocksDisconnect(order: OnlineAcceptance): Boolean =
    !order.cancelled && (!order.paid || !order.ready && order.conflict.isEmpty())

package com.mendelev.mpos.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.smartx.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SmartXSettingsCard(modifier: Modifier, generation: Long, onSaved: (String) -> Unit) {
    val context = LocalContext.current
    val settings = remember(context) { SmartXSettings(context) }
    var target by remember(settings) { mutableStateOf(settings.target()) }
    var editing by remember(generation) { mutableStateOf(false) }
    NetworkCard("Терминал iKassa", "Полная оплата банковской картой",
        target?.let { "Подключён · ${it.ip}" } ?: "Подключение отключено", modifier, pending = false) {
        MposButton("Настроить", { editing = true }, Modifier.fillMaxWidth(), style = ActionStyle.Outline)
    }
    if (!editing) return

    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(target != null) }
    var ip by remember { mutableStateOf(target?.ip.orEmpty()) }
    var pin by remember { mutableStateOf("") }
    var verified by remember { mutableStateOf<SmartXInfo?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }

    fun perform(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        problem = null
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: CatalogFailure) { problem = e.message }
            catch (_: Exception) { problem = "Не удалось выполнить действие. Проверьте адрес и режим сервера iKassa." }
            finally { busy = false }
        }
    }

    suspend fun checkTerminal(): SmartXInfo {
        val address = ip.trim()
        val entered = pin.takeIf { it.isNotBlank() }
        pin = ""
        val info = withContext(Dispatchers.IO) {
            if (entered != null) SmartXHttp.authorize(address, entered)
            SmartXHttp.info(address)
        }
        if (!info.internal) throw CatalogFailure("smartx", "Терминал ответил. Включите встроенную оплату картой в iKassa.")
        return info
    }

    MposDialog("Терминал iKassa", { editing = false }, closable = !busy, maxWidth = 540.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Подключить к терминалу", Modifier.weight(1f))
            Switch(enabled, { enabled = it; problem = null; status = null }, enabled = !busy)
        }
        if (enabled) {
            MposField(ip, { ip = it; verified = null; problem = null; status = null },
                "Локальный IP терминала", enabled = !busy)
            MposField(pin, { pin = it.take(32); verified = null }, "PIN СКО, если требуется", enabled = !busy, password = true)
            Text("Включите режим сервера на Feitian F20 и подключите планшет к той же сети. Порт 37015.")
            MposButton("Проверить связь", {
                perform {
                    val info = checkTerminal()
                    verified = info
                    status = if (info.open) "Связь установлена · смена iKassa открыта" else "Связь установлена · смена iKassa закрыта"
                }
            }, Modifier.fillMaxWidth(), enabled = !busy && SmartXTarget.isLanIp(ip.trim()), style = ActionStyle.Outline)
        }
        status?.let { MposNotice(it) }
        problem?.let { MposNotice(it, true) }
        MposButton("Сохранить", {
            perform {
                val selected = if (enabled) (verified ?: checkTerminal()).target else null
                withContext(Dispatchers.IO) { settings.save(selected, generation) }
                target = selected
                editing = false
                onSaved("Настройки терминала сохранены")
            }
        }, Modifier.fillMaxWidth(), enabled = !busy && (!enabled || SmartXTarget.isLanIp(ip.trim())), busy = busy)
    }
}

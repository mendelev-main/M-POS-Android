package com.mendelev.mpos.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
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
    var config by remember(settings) { mutableStateOf(settings.read()) }
    val target = config?.target
    var editing by remember(generation) { mutableStateOf(false) }
    NetworkCard("Терминал iKassa", "Оплаты и кассовые операции",
        target?.let { "Подключён · ${it.ip}:${it.port}" } ?: "Подключение отключено", modifier, pending = false) {
        MposButton("Настроить", { editing = true }, Modifier.fillMaxWidth(), style = ActionStyle.Outline)
    }
    if (!editing) return

    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(target != null) }
    var ip by remember { mutableStateOf(target?.ip.orEmpty()) }
    var portInput by remember { mutableStateOf((target?.port ?: SmartXTarget.DEFAULT_PORT).toString()) }
    var integrations by remember { mutableStateOf(config?.integrations ?: setOf(SmartXIntegration.CARD)) }
    var cashSendInput by remember { mutableStateOf((config?.cashSendEvery ?: 0).toString()) }
    val cashSendEvery = cashSendInput.toIntOrNull()
    var pin by remember { mutableStateOf("") }
    var verified by remember { mutableStateOf<SmartXInfo?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    val port = portInput.toIntOrNull()?.takeIf { it in 1..65535 }
    val validEndpoint = SmartXTarget.isLanIp(ip.trim()) && port != null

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
        val checkedPort = requireNotNull(port)
        val entered = pin.takeIf { it.isNotBlank() }
        pin = ""
        val info = withContext(Dispatchers.IO) {
            if (entered != null) SmartXHttp.authorize(address, checkedPort, entered)
            SmartXHttp.info(address, checkedPort)
        }
        if (SmartXIntegration.CARD in integrations && !info.internal) throw CatalogFailure("smartx", "Терминал ответил. Включите встроенную оплату картой в iKassa.")
        return info
    }

    MposDialog("Терминал iKassa", { editing = false }, closable = !busy, maxWidth = 540.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Подключить к терминалу", Modifier.weight(1f))
            Switch(enabled, { enabled = it; problem = null; status = null }, enabled = !busy)
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (enabled) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MposField(ip, { ip = it; verified = null; problem = null; status = null },
                    "Локальный IP терминала", Modifier.weight(2f), enabled = !busy)
                MposField(portInput, { value ->
                    portInput = value.filter { it in '0'..'9' }.take(5)
                    verified = null
                    problem = null
                    status = null
                }, "Порт", Modifier.weight(1f), enabled = !busy, numeric = true,
                    error = "От 1 до 65535".takeIf { portInput.isNotEmpty() && port == null })
            }
            MposField(pin, { pin = it.take(32); verified = null }, "PIN СКО, если требуется", enabled = !busy, password = true)
            Text("Необходимо включить режим сервера на терминале")
            MposButton("Проверить связь", {
                perform {
                    val info = checkTerminal()
                    verified = info
                    status = if (info.open) "Связь установлена · смена iKassa открыта" else "Связь установлена · смена iKassa закрыта"
                }
            }, Modifier.fillMaxWidth(), enabled = !busy && validEndpoint, style = ActionStyle.Outline)
        }
        Text("Интеграции", style = MaterialTheme.typography.titleMedium)
        SmartXIntegration.entries.forEach { integration ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(integration.label, Modifier.weight(1f))
                Switch(integration in integrations, { checked ->
                    integrations = if (checked) integrations + integration else integrations - integration
                    verified = null
                    problem = null
                    status = null
                }, enabled = enabled && !busy)
            }
        }
        if (enabled && SmartXIntegration.REFUND in integrations) {
            Text("В «Чеках» выберите чек с зелёной галочкой и нажмите «Вернуть». Подтвердите сумму и следуйте указаниям терминала. Наличные выдайте после подтверждения.",
                style = MaterialTheme.typography.bodySmall)
        }
        if (enabled && SmartXIntegration.CASH in integrations) {
            MposField(cashSendInput, { value -> cashSendInput = value.filter { it in '0'..'9' }.take(9) },
                "Отправка", enabled = !busy, numeric = true)
            Text("Номер чека в цикле оплаты наличными. Например, 5 — каждый пятый чек. 0 — только вручную.",
                style = MaterialTheme.typography.bodySmall)
        }
        }
        status?.let { MposNotice(it) }
        problem?.let { MposNotice(it, true) }
        MposButton("Сохранить", {
            perform {
                val previous = config
                val unchangedTarget = previous?.target?.takeIf { it.ip == ip.trim() && it.port == port }
                val selected = if (!enabled) null else {
                    val destination = if (unchangedTarget != null && previous?.integrations?.containsAll(integrations) == true) unchangedTarget
                        else (verified ?: checkTerminal()).target
                    SmartXConfiguration(destination, integrations, cashSendEvery ?: previous?.cashSendEvery ?: 0)
                }
                withContext(Dispatchers.IO) { settings.save(selected, generation) }
                config = settings.read()
                editing = false
                onSaved("Настройки терминала сохранены")
            }
        }, Modifier.fillMaxWidth(), enabled = !busy && (!enabled || validEndpoint &&
            (SmartXIntegration.CASH !in integrations || cashSendEvery != null)), busy = busy)
    }
}

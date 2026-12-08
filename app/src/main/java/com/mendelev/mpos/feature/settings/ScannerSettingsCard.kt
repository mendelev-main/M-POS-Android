package com.mendelev.mpos.feature.settings

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.room.withTransaction
import com.mendelev.mpos.core.access.AdminCapability
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.core.ui.ActionStyle
import com.mendelev.mpos.core.ui.MposButton
import com.mendelev.mpos.data.local.CatalogDatabase
import com.mendelev.mpos.data.local.WorkspaceRepository
import com.mendelev.mpos.scanner.ScannerDevice
import com.mendelev.mpos.scanner.ScannerInput
import com.mendelev.mpos.scanner.scannerProduct
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable internal fun ScannerSettingsCard(modifier: Modifier, generation: Long,feedback: (String,Boolean)->Unit) {
    val context = LocalContext.current
    val scanner = remember(context) { ScannerInput.get(context) }
    val scope = rememberCoroutineScope()
    var devices by remember(scanner) { mutableStateOf(scanner.devices()) }
    var connected by remember(scanner) { mutableStateOf(emptyList<ScannerDevice>()) }
    DisposableEffect(scanner) {
        val disconnect=scanner.observeConnectedDevices {connected=it}
        onDispose {disconnect()}
    }

    var enrolling by remember(generation) { mutableStateOf(false) }
    var testing by remember(generation) { mutableStateOf(false) }
    var candidate by remember(generation) { mutableStateOf<ScannerDevice?>(null) }
    var selected by remember(generation) { mutableStateOf<ScannerDevice?>(null) }
    var status by remember(generation) { mutableStateOf("") }

    fun authorized() = Administration.session.state.value.generation == generation &&
        Administration.session.allows(AdminCapability.NETWORK)

    DisposableEffect(scanner, enrolling, generation) {
        val disconnect = if (enrolling) scanner.listen(enrolling = true) { device, sku ->
            if (!testing && authorized()) {
                candidate = null
                testing = true
                scope.launch {
                    try {
                        val product = withContext(Dispatchers.IO) {
                            val db = CatalogDatabase.get(context)
                            db.withTransaction { scannerProduct(WorkspaceRepository(db).readCatalog().products, sku) }
                        }
                        if (enrolling && authorized()) {
                            candidate = device
                            status = "${device.name} · ${product.name} · ${product.sku}"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (enrolling && authorized()) {
                            candidate = device
                            status = "${device.name} · Код считан. ${e.message ?: "Товар не удалось проверить"}"
                        }
                    } finally {
                        testing = false
                    }
                }
            }
        } else null
        onDispose { disconnect?.invoke() }
    }

    NetworkCard("Сканеры", "", status, modifier, pending = false, headerAction = {
        SettingsRoundAction("+", "Добавить сканер", {
            enrolling = true
            candidate = null
            selected = null
            status = ""
        }, enabled = !enrolling && !testing)
    }, body = {
        devices.forEach { device ->
            val connection=if(connected.any {it.descriptor==device.descriptor}) "Подключён" else "Отключён"
            SettingsDirectoryRow(device.name, "Зарегистрирован · $connection", Modifier.fillMaxWidth(),
                if (enrolling) null else {{ selected = device; status = "" }})
        }
        val available=connected.filter {device->devices.none {it.descriptor==device.descriptor}}
        available.forEach { device ->
            val subtitle=if(candidate?.descriptor==device.descriptor) "Выбран для регистрации" else "Подключён как клавиатура · Нажмите, чтобы добавить"
            SettingsDirectoryRow(device.name,subtitle,Modifier.fillMaxWidth(),if(testing) null else {{
                if(authorized()) {
                    selected=null
                    enrolling=true
                    candidate=device
                    status=""
                }
            }})
        }
        if(connected.isEmpty()) Text("Android не видит подключённый сканер как клавиатуру. Проверьте режим Bluetooth HID.")
        if (enrolling) {
            Text("Выберите сканер из списка или считайте код. Суффикс — Enter или Tab.")
            MposButton("Настройки Bluetooth", { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                enabled = !testing, style = ActionStyle.Outline)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MposButton("Отмена", { enrolling = false; candidate = null; status = "" },
                    Modifier.weight(1f), enabled = !testing, style = ActionStyle.Outline)
                MposButton("Сохранить", {
                    val device = candidate
                    if (device != null && authorized()) {
                        scanner.save(device)
                        devices = scanner.devices()
                        enrolling = false
                        candidate = null
                        status = ""
                        feedback("Сканер добавлен",false)
                    }
                }, Modifier.weight(1f), enabled = candidate != null && !testing)
            }
        }
        selected?.let { device ->
            MposButton("Удалить сканер", {
                if (authorized()) {
                    scanner.save(null, remove = device)
                    devices = scanner.devices()
                    selected = null
                    feedback("Сканер удалён",false)
                }
            }, style = ActionStyle.Outline)
        }
    })
}

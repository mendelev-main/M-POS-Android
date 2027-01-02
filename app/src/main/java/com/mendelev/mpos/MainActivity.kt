package com.mendelev.mpos

import android.os.Bundle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mendelev.mpos.core.ui.*
import android.content.Context.MODE_PRIVATE
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.activity.compose.BackHandler
import com.mendelev.mpos.update.UpdatePolicy
import com.mendelev.mpos.update.UpdateRepository
import com.mendelev.mpos.update.UpdateViewModel
import com.mendelev.mpos.update.UpdatesScreen
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.safeDrawingPadding

class MainActivity : ComponentActivity() {
    private var acceptDatasetState=false
    override fun onCreate(savedInstanceState: Bundle?) {
        val generation=runCatching {com.mendelev.mpos.data.recovery.AppDataset.paths(this).id}.getOrNull()
        val filtered=com.mendelev.mpos.data.recovery.DatasetSavedState.filter(savedInstanceState,generation)
        acceptDatasetState=savedInstanceState==null || filtered!=null
        super.onCreate(filtered)
        enableEdgeToEdge()
        window.hideMposStatusBar()
        // Test fixture override is restricted to loopback/emulator host in DEBUG; release never accepts an endpoint from Intent.
        val fixture = if (BuildConfig.DEBUG) intent.getStringExtra("mpos.testUpdateUrl")
            ?.takeIf(UpdatePolicy::isLocalUrl) else null
        setContent {
            Box(Modifier.fillMaxSize().dismissKeyboardOnBackgroundTap()) {
                com.mendelev.mpos.feature.backup.RecoveryStartupScreen(applicationContext,
                    {finishAndRemoveTask();android.os.Process.killProcess(android.os.Process.myPid())}) {
                    FoundationScreen(fixture)
                }
            }
        }
        val originalCallback = window.callback
        // Consume scanner frames before the focused field, then use normal dispatch for other keyboards.
        window.callback = object : android.view.Window.Callback by originalCallback {
            override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
                scanner.dispatch(event) || originalCallback.dispatchKeyEvent(event)
        }
    }
    private val scanner by lazy { com.mendelev.mpos.scanner.ScannerInput.get(this) }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus) window.hideMposStatusBar() else scanner.clearFrame()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        runCatching {com.mendelev.mpos.data.recovery.AppDataset.paths(this).id}.getOrNull()?.let {outState.putString(com.mendelev.mpos.data.recovery.DatasetSavedState.KEY,it)}
        super.onSaveInstanceState(outState)
    }
    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        if(acceptDatasetState) super.onRestoreInstanceState(savedInstanceState)
    }

}

@Composable
fun FoundationScreen(fixtureUrl: String? = null) {
    var route by rememberSaveable { mutableStateOf("workspace") }
    var supplySection by rememberSaveable {mutableStateOf(com.mendelev.mpos.core.ui.MposFolderTab.Supplies)}
    val context = LocalContext.current
    androidx.compose.runtime.LaunchedEffect(context) {
        val pendingRoute = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val db=com.mendelev.mpos.data.local.CatalogDatabase.get(context)
                val payment=com.mendelev.mpos.data.local.SmartXCheckout(db).load()
                when {
                    payment!=null -> {
                        val integration=if(payment.method=="cash") com.mendelev.mpos.smartx.SmartXIntegration.CASH
                            else com.mendelev.mpos.smartx.SmartXIntegration.CARD
                        if(com.mendelev.mpos.smartx.SmartXSettings(context).target(integration)!=null) "checkout" else "workspace"
                    }
                    com.mendelev.mpos.data.local.SmartXRegisterStore(db).load()!=null -> "shift"
                    else -> null
                }
            } catch(e:kotlinx.coroutines.CancellationException) { throw e }
            catch(_:Exception) { null }
        }
        if(pendingRoute!=null) route=pendingRoute
    }
    val scanner=androidx.compose.runtime.remember(context) {com.mendelev.mpos.scanner.ScannerInput.get(context)}
    val scannerScope=androidx.compose.runtime.rememberCoroutineScope()
    val scannerProblems=androidx.compose.runtime.remember(scannerScope) {TransientMessages(scannerScope)}
    val scannerNotice by scannerProblems.state.collectAsStateWithLifecycle()
    androidx.compose.runtime.DisposableEffect(scanner,scannerProblems) {
        val disconnect=scanner.listenForProblems {scannerProblems.show(it,isError=true)}
        onDispose {disconnect()}
    }
    val backend=androidx.compose.runtime.remember {com.mendelev.mpos.backend.BackendRuntime.get(context)}
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {com.mendelev.mpos.core.access.Administration.session.refreshExpiration();backend.foreground()}
    }
    val onlineOrders by backend.orders.collectAsStateWithLifecycle()
    val siteEnabled by backend.siteEnabled.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(siteEnabled, route) {
        if (!siteEnabled && route == "events") route = "workspace"
    }
    val preferences = context.getSharedPreferences("debugUpdateFixture", MODE_PRIVATE)
    val fixture = if (BuildConfig.DEBUG) fixtureUrl ?: preferences.getString("url", null) else null
    if (BuildConfig.DEBUG && fixtureUrl != null) preferences.edit().putString("url", fixtureUrl).apply()
    BackHandler(enabled = route != "workspace") { route = "workspace" }
    val shiftModel: com.mendelev.mpos.feature.shift.ShiftViewModel = viewModel(factory=object: ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T: ViewModel> create(modelClass: Class<T>): T = com.mendelev.mpos.feature.shift.ShiftViewModel(
            com.mendelev.mpos.data.local.ShiftRepository(com.mendelev.mpos.data.local.CatalogDatabase.get(context.applicationContext),
                terminalTarget=com.mendelev.mpos.smartx.SmartXSettings(context)::target,
                terminalReportDestination={com.mendelev.mpos.telegram.TelegramRuntime.get(context).shiftReportDestination()})) as T
    })
    val inventoryModel: com.mendelev.mpos.feature.inventory.InventoryViewModel = viewModel(factory=object: ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST") override fun <T: ViewModel> create(modelClass: Class<T>): T = com.mendelev.mpos.feature.inventory.InventoryViewModel(
            com.mendelev.mpos.data.local.InventoryRepository(com.mendelev.mpos.data.local.CatalogDatabase.get(context.applicationContext))) as T
    })
    val inventoryUi by inventoryModel.state.collectAsStateWithLifecycle()
    var calendarDay by androidx.compose.runtime.remember {mutableStateOf(java.time.LocalDate.now())}
    androidx.compose.runtime.LaunchedEffect(Unit) {while(true) {kotlinx.coroutines.delay(60_000);calendarDay=java.time.LocalDate.now()}}
    var receivingOrder by rememberSaveable { mutableStateOf<String?>(null) }
    var returnToSuppliesAfterProduct by rememberSaveable {mutableStateOf(false)}
    var purchasePickerScan by rememberSaveable {mutableStateOf<String?>(null)}
    var receivingScan by rememberSaveable {mutableStateOf<String?>(null)}
    var receivingSku by rememberSaveable {mutableStateOf<String?>(null)}
    val catalogAccess=androidx.compose.runtime.remember(context) {
        com.mendelev.mpos.data.local.CatalogRepository(
            com.mendelev.mpos.data.local.CatalogDatabase.get(context.applicationContext),
            photos=com.mendelev.mpos.data.media.ProductPhotoStore(context.applicationContext.filesDir))
    }
    val shiftUi by shiftModel.state.collectAsStateWithLifecycle()
    val admin by com.mendelev.mpos.core.access.Administration.session.state.collectAsStateWithLifecycle()
    var navigationRequest by rememberSaveable {mutableStateOf(0L)}
    // One update state for the top bar and settings, independent of the active route.
    val updateModel: UpdateViewModel = viewModel(factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            UpdateViewModel(UpdateRepository(context.applicationContext, fixture)) as T
    })
    val updateUi by updateModel.state.collectAsStateWithLifecycle()
    val navigation = MposTopNavigation(route, shiftUi.snapshot?.active != null,
        shiftUi.loading, shiftUi.fatal, shiftUi.pending || shiftUi.cashForm!=null || shiftUi.cashUnresolved!=null, shiftUi.snapshot?.active?.actorName ?: "Кассир не выбран",
        adminActive=admin.active,siteEnabled=siteEnabled,eventsCount=onlineOrders.size,updateAvailable=updateUi.candidate!=null,
        inventoryReminder=!inventoryUi.blocked && inventoryUi.snapshot?.document?.let {it.draft!=null || com.mendelev.mpos.domain.warehouse.InventoryRules.due(it.config,calendarDay)}==true) {
            if(it in setOf("workspace","settings","settingsAdmin","settingsUpdates")) navigationRequest++
            if(it=="inventoryWork") inventoryModel.openScheduledWork(calendarDay)
            route=it
        }
    com.mendelev.mpos.core.ui.MposTheme {
        CompositionLocalProvider(LocalMposTopNavigation provides navigation) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                val printFeedback by com.mendelev.mpos.print.PrintRuntime.get(context).notices.collectAsStateWithLifecycle()
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                when (route) {
                    "settings","settingsAdmin","settingsUpdates" -> {
                        androidx.compose.runtime.key(route,navigationRequest) {
                        UpdatesScreen(updateModel, initialUpdateWindow=route=="settingsUpdates", initialAdminPanel=route=="settingsAdmin", onCatalog={route="catalog"}, onGallery={route="gallery"},onSuppliers={route="suppliers"},onInventory={route="inventory"},onStock={route="stock"},onEmployees={route="employees"},onBackup={route="backup"}) { route = "catalog" }
                        }
                    }
                    "backup" -> {
                        com.mendelev.mpos.feature.access.AdminCapabilityContent(com.mendelev.mpos.core.access.AdminCapability.BACKUP,{route="settings"}) {
                        val model: com.mendelev.mpos.feature.backup.BackupViewModel = viewModel(factory=object: ViewModelProvider.Factory {
                            @Suppress("UNCHECKED_CAST") override fun <T: ViewModel> create(modelClass: Class<T>): T =
                                com.mendelev.mpos.data.backup.NativeRecoveryPreparation(context.applicationContext).let {recovery -> com.mendelev.mpos.feature.backup.BackupViewModel(nativeAccess=com.mendelev.mpos.data.backup.NativeBackupRepository(context.applicationContext),recoveryAccess=recovery) } as T
                        })
                        com.mendelev.mpos.feature.backup.BackupScreen(model,{route="settings"},{route="settings"})
                        }
                    }
                    "inventory", "inventoryWork", "inventoryHistory" -> {
                        com.mendelev.mpos.feature.inventory.InventoryScreen(inventoryModel,
                            onBack={route=when { !admin.active || route=="inventoryWork" -> "workspace";route=="inventoryHistory" -> "inventory";else -> "settingsAdmin" }},onWork={route="inventoryWork"},work=route=="inventoryWork",onPause={route="workspace"},history=route=="inventoryHistory",onHistory={route="inventoryHistory"})
                    }
                    "stock" -> {
                        com.mendelev.mpos.feature.access.AdminCapabilityContent(com.mendelev.mpos.core.access.AdminCapability.ANALYTICS,{route="settings"}) {
                        val model: com.mendelev.mpos.feature.stock.StockViewModel = viewModel(factory=object: ViewModelProvider.Factory {
                            @Suppress("UNCHECKED_CAST") override fun <T: ViewModel> create(modelClass: Class<T>): T = com.mendelev.mpos.feature.stock.StockViewModel(
                                com.mendelev.mpos.data.local.StockReadRepository(com.mendelev.mpos.data.local.CatalogDatabase.get(context.applicationContext))) as T
                        })
                        com.mendelev.mpos.feature.stock.StockScreen(model) {route="analytics"}
                        }
                    }
                    "employees" -> {
                        val model: com.mendelev.mpos.feature.staff.EmployeeViewModel = viewModel(factory=object: ViewModelProvider.Factory {
                            @Suppress("UNCHECKED_CAST") override fun <T: ViewModel> create(modelClass: Class<T>): T = com.mendelev.mpos.feature.staff.EmployeeViewModel(
                                com.mendelev.mpos.data.local.EmployeeRepository(com.mendelev.mpos.data.local.CatalogDatabase.get(context.applicationContext))) as T
                        })
                        com.mendelev.mpos.feature.staff.EmployeeScreen(model) {route="settings"}
                    }
                    "suppliers" -> {
                        val model: com.mendelev.mpos.feature.suppliers.SupplierViewModel = viewModel(factory=object: ViewModelProvider.Factory {
                            @Suppress("UNCHECKED_CAST")
                            override fun <T: ViewModel> create(modelClass: Class<T>): T = com.mendelev.mpos.feature.suppliers.SupplierViewModel(
                                com.mendelev.mpos.data.local.SupplierRepository(com.mendelev.mpos.data.local.CatalogDatabase.get(context.applicationContext))) as T
                        })
                        com.mendelev.mpos.feature.suppliers.SupplierScreen(model) {route="settings"}
                    }
                    "shift" -> {
                        com.mendelev.mpos.feature.shift.ShiftScreen(shiftModel,{route="catalog"},{route="workspace"},{route="settings"})
                    }
                    "checkout", "history" -> {
                        val model: com.mendelev.mpos.feature.sale.SaleViewModel = viewModel(factory=object: ViewModelProvider.Factory {
                            @Suppress("UNCHECKED_CAST")
                            override fun <T: ViewModel> create(modelClass: Class<T>): T = com.mendelev.mpos.feature.sale.SaleViewModel(
                                com.mendelev.mpos.data.local.CatalogDatabase.get(context.applicationContext),{work,discounts->com.mendelev.mpos.backend.LoyaltyCheckout.verify(context.applicationContext,work,discounts)},
                                smartXTarget=com.mendelev.mpos.smartx.SmartXSettings(context)::target,
                                cashTerminalDefault=com.mendelev.mpos.smartx.SmartXSettings(context)::defaultCashTerminal) as T
                        })
                        val refunds: com.mendelev.mpos.feature.sale.RefundViewModel = viewModel(factory=object: ViewModelProvider.Factory {
                            @Suppress("UNCHECKED_CAST")
                            override fun <T: ViewModel> create(modelClass: Class<T>): T = com.mendelev.mpos.feature.sale.RefundViewModel(
                                com.mendelev.mpos.data.local.CatalogDatabase.get(context.applicationContext),
                                { com.mendelev.mpos.smartx.SmartXSettings(context).target(com.mendelev.mpos.smartx.SmartXIntegration.REFUND) }) as T
                        })
                        com.mendelev.mpos.feature.sale.SaleScreen(model,route=="history",{route="workspace"},{route="history"},{route="shift"},refunds)
                    }
                    "workspace","events" -> {
                        val model: com.mendelev.mpos.feature.workspace.WorkspaceViewModel = viewModel(factory = object : ViewModelProvider.Factory {
                            @Suppress("UNCHECKED_CAST")
                            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                                com.mendelev.mpos.feature.workspace.WorkspaceViewModel(com.mendelev.mpos.data.local.WorkspaceRepository(
                                    com.mendelev.mpos.data.local.CatalogDatabase.get(context.applicationContext))) as T
                        })
                        val photos=androidx.compose.runtime.remember(context) { com.mendelev.mpos.data.media.ProductPhotoStore(context.applicationContext.filesDir) }
                        androidx.compose.runtime.key(navigationRequest) {
                        com.mendelev.mpos.feature.workspace.WorkspaceScreen(model,photos,{route="catalog"},{route="settings"},{route="shift"},{route="checkout"},{route="history"}, scannersEnabled = route=="workspace")
                        }
                        if(route=="events" && siteEnabled) com.mendelev.mpos.feature.workspace.OnlineOrdersScreen {route="workspace"}
                    }
                    "gallery" -> com.mendelev.mpos.feature.products.ComponentGallery { route = "catalog" }
                    "purchaseOrders" -> {
                        val model: com.mendelev.mpos.feature.purchasing.PurchaseViewModel = viewModel(factory=object: ViewModelProvider.Factory {
                            @Suppress("UNCHECKED_CAST")
                            override fun <T: ViewModel> create(modelClass: Class<T>): T = com.mendelev.mpos.feature.purchasing.PurchaseViewModel(
                                com.mendelev.mpos.data.local.PurchaseDraftRepository(com.mendelev.mpos.data.local.CatalogDatabase.get(context.applicationContext))) as T
                        })
                        com.mendelev.mpos.feature.purchasing.PurchaseScreen(
                            model,{id->receivingScan=null;receivingOrder=id;route="receiving"},
                            section=supplySection,onSection={supplySection=it},catalog=catalogAccess,
                            initialScan=purchasePickerScan,consumeScan={purchasePickerScan=null},
                            onScanReceipt={id,code->receivingOrder=id;receivingScan=code;route="receiving"},
                            onCreateScannedProduct={code->receivingSku=code;returnToSuppliesAfterProduct=true;route="receivingProduct"}
                        ) {route="workspace"}
                    }
                    "receiving" -> {
                        val receivingModel: com.mendelev.mpos.feature.receiving.ReceivingViewModel = viewModel(factory=object: ViewModelProvider.Factory {
                            @Suppress("UNCHECKED_CAST")
                            override fun <T: ViewModel> create(modelClass: Class<T>): T = com.mendelev.mpos.feature.receiving.ReceivingViewModel(
                                com.mendelev.mpos.data.local.ReceivingRepository(com.mendelev.mpos.data.local.CatalogDatabase.get(context.applicationContext))) as T
                        })
                        val posting: com.mendelev.mpos.feature.receiving.ReceivingPostingViewModel = viewModel(factory=object: ViewModelProvider.Factory {
                            @Suppress("UNCHECKED_CAST") override fun <T: ViewModel> create(modelClass: Class<T>): T {
                                val appContext=context.applicationContext
                                val dataset=com.mendelev.mpos.data.recovery.AppDataset.paths(appContext).id
                                return com.mendelev.mpos.feature.receiving.ReceivingPostingViewModel(
                                    com.mendelev.mpos.data.local.ReceivingPostingRepository(com.mendelev.mpos.data.local.CatalogDatabase.get(appContext)),
                                    sendTtn={id,retry->com.mendelev.mpos.telegram.TelegramRuntime.get(appContext).confirmReceivingTtn(id,dataset,retry)}) as T
                            }
                        })
                        com.mendelev.mpos.feature.receiving.ReceivingScreen(
                            receivingModel,posting,receivingOrder,{receivingOrder=null},
                            onSection={receivingScan=null;supplySection=it;route="purchaseOrders"},
                            catalog=catalogAccess,initialScan=receivingScan,consumeScan={receivingScan=null},
                            onCreateScannedProduct={code,key->
                                receivingOrder=key;receivingSku=code;returnToSuppliesAfterProduct=false;route="receivingProduct"
                            }
                        ) {receivingScan=null;supplySection=com.mendelev.mpos.core.ui.MposFolderTab.Supplies;route="purchaseOrders"}
                    }
                    "analytics" -> {
                        com.mendelev.mpos.feature.access.AdminCapabilityContent(com.mendelev.mpos.core.access.AdminCapability.ANALYTICS,{route="settings"}) {
                        val model: com.mendelev.mpos.feature.report.ReportViewModel = viewModel(factory=object: ViewModelProvider.Factory {
                            @Suppress("UNCHECKED_CAST") override fun <T: ViewModel> create(modelClass: Class<T>,extras: androidx.lifecycle.viewmodel.CreationExtras): T =
                                com.mendelev.mpos.feature.report.ReportViewModel(com.mendelev.mpos.data.local.SalesReportRepository(
                                    com.mendelev.mpos.data.local.CatalogDatabase.get(context.applicationContext)),extras.createSavedStateHandle()) as T
                        })
                        com.mendelev.mpos.feature.report.ReportScreen(model,{route="settingsAdmin"},{route="settingsAdmin"},onStock={route="stock"})
                        }
                    }
                    else -> {
                        val model: com.mendelev.mpos.feature.products.CatalogViewModel = viewModel(factory = object : ViewModelProvider.Factory {
                            @Suppress("UNCHECKED_CAST")
                            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                                com.mendelev.mpos.feature.products.CatalogViewModel(catalogAccess) as T
                        })
                        com.mendelev.mpos.feature.products.CatalogScreen(model, { route = "settings" }, { route = "gallery" }, { route = "workspace" }, {route="shift"},
                            receivingSku=receivingSku.takeIf {route=="receivingProduct"},
                            onReturnToReceiving={saved->
                                val code=receivingSku.takeIf {saved}
                                if(returnToSuppliesAfterProduct) {
                                    purchasePickerScan=code
                                    route="purchaseOrders"
                                } else {
                                    receivingScan=code
                                    route="receiving"
                                }
                                receivingSku=null
                            })
                    }
                }
                MposTopNotice(scannerNotice ?: printFeedback)
                }
            }
        }
    }
}

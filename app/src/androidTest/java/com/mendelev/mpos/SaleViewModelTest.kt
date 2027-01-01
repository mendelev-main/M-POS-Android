package com.mendelev.mpos

import androidx.room.Room
import androidx.lifecycle.*
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.sale.*
import com.mendelev.mpos.domain.shift.*
import com.mendelev.mpos.domain.workspace.*
import com.mendelev.mpos.feature.sale.*
import com.mendelev.mpos.smartx.SmartXIntegration
import com.mendelev.mpos.smartx.SmartXTarget
import com.mendelev.mpos.print.PrintDocuments
import com.mendelev.mpos.print.PrintKind
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.dropWhile
import org.junit.Assert.*
import org.junit.Test

class SaleViewModelTest {
    @Test fun removingDeliveryKeepsAddressAndAllowsPaymentWithoutSelectingAnotherTariff(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        val store = ViewModelStore()
        try {
            val catalog = CatalogRepository(db)
            catalog.initialize()
            catalog.saveProduct(ProductInput("p", null, "Пицца", null, "20", "1", "10", null, true, "create"))
            val work = WorkspaceRepository(db)
            work.initialize()
            val shifts = ShiftRepository(db)
            shifts.initializeCashierFixture()
            shifts.open("open", 0, null, shifts.snapshot().ownerId)
            val owner = work.snapshot().cart.sessionId
            work.cart(CartAction.Add("p", 1, emptySet(), null, "line"), "add", owner)
            val rate = DeliveryCharge("city", "По городу", 500, 1)
            val details = OrderDetails(type = "delivery", address = "Почтовая 6", phone = "123",
                deliveryTariff = rate, deliveryEdited = true)
            work.cart(CartAction.SetDetails(details, work.snapshot().cartRevision), "delivery", owner)
            val withFee = work.snapshot()
            val quote = com.mendelev.mpos.domain.loyalty.LoyaltyRules.quote(withFee.cart, emptyMap(), withFee.sourceDelivery)
            val bill = PrintDocuments.cart(withFee.cart, quote, PrintKind.BILL, "Кассир", emptyMap())
            assertEquals(2500L, bill.total)
            assertEquals(listOf("Пицца", "Доставка · По городу"), bill.items.map { it.name })
            assertEquals("1", bill.items.last().quantity)
            assertEquals(500L, bill.items.last().net)
            val rows = PrintDocuments.page(bill, PrinterConfiguration()).rows
            assertEquals(1, rows.count { it.right == "5.00 BYN" })
            assertEquals(1, PrintDocuments.cart(withFee.cart, quote, PrintKind.KITCHEN, "Кассир", emptyMap()).items.size)

            work.cart(CartAction.SetDetails(OrderRules.withoutDeliveryFee(details), withFee.cartRevision), "remove-fee", owner)
            val after = work.snapshot()
            assertEquals(withFee.cart.lines, after.cart.lines)
            assertEquals(details.address, after.cart.details.address)
            assertEquals(details.phone, after.cart.details.phone)
            assertEquals("delivery", after.cart.details.type)
            assertEquals(DeliveryCharge.Waived, after.sourceDelivery)
            work.park(after.cartRevision, owner, "Курьер", "park")
            val parked = work.snapshot()
            work.resume(owner, parked.parked.single().revision, parked.cartRevision, parked.cart.sessionId, "resume")
            val model = withContext(Dispatchers.Main) {
                ViewModelProvider(store, object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T = SaleViewModel(db) as T
                })[SaleViewModel::class.java]
            }
            suspend fun ready() = withTimeout(20_000) { model.state.first { !it.loading && !it.pending } }
            ready()
            assertEquals(2000L, model.estimate()?.total)
            val result = withTimeout(20_000) {
                val firstIdle = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                    model.state.dropWhile { !it.pending }.first { !it.pending }
                }
                withContext(Dispatchers.Main) {
                    model.payCash(useTerminal = false)
                    model.payCash(useTerminal = false)
                }
                firstIdle.await()
            }
            assertNotNull("Первая готовность после оплаты должна содержать чек: ${result.message}", result.completed)
            val paid = checkNotNull(result.completed)
            assertEquals(1, db.sales().history().size)
            assertEquals(2000L, paid.first.total)
            assertEquals(listOf("Пицца"), PrintDocuments.receipt(paid, "Кассир").items.map { it.name })
            assertEquals("9", db.catalog().balance("p")!!.quantity)
        } finally {
            withContext(Dispatchers.Main) { store.clear() }
            db.close()
        }
    }

    @Test fun cashCanStayLocalWhenTerminalIsEnabledAndNeverFallsBackWhenUnavailable(): Unit=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build();val store=ViewModelStore()
        try {
            val catalog=CatalogRepository(db);catalog.initialize()
            catalog.saveProduct(ProductInput("p",null,"Товар",null,"20","1","10",null,true,"create"))
            val work=WorkspaceRepository(db);work.initialize()
            val shifts=ShiftRepository(db);shifts.initializeCashierFixture();shifts.open("open",0,null,shifts.snapshot().ownerId)
            work.cart(CartAction.Add("p",1,emptySet(),null,"line"),"add",work.snapshot().cart.sessionId)
            var terminal: SmartXTarget? = null
            var terminalLookups = 0
            val model=withContext(Dispatchers.Main) {ViewModelProvider(store,object: ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST") override fun <T: ViewModel> create(modelClass: Class<T>): T =
                    SaleViewModel(db, smartXTarget = { integration ->
                        check(integration == SmartXIntegration.CASH)
                        terminalLookups++
                        terminal
                    }) as T
            })[SaleViewModel::class.java]}
            withTimeout(20_000) {model.state.first {!it.loading && !it.pending}}
            withContext(Dispatchers.Main) {
                model.edit { it.copy(given = "50") }
                model.payCash(useTerminal = true)
            }
            val unavailable = withTimeout(20_000) { model.state.first { !it.pending } }
            assertNotNull(unavailable.message)
            assertTrue(db.sales().history().isEmpty())
            assertEquals(0L, SaleRepository(db).completedCashSales())
            assertEquals(1, terminalLookups)
            terminal = SmartXTarget("192.168.10.20", "test-register", "test-serial")
            withContext(Dispatchers.Main) { model.payCash(useTerminal = false) }
            withTimeout(20_000) {model.state.first {it.completed!=null && !it.pending}}
            assertEquals("9",db.catalog().balance("p")!!.quantity)
            assertEquals(2000L,shifts.snapshot().currentCash)
            assertNull(model.state.value.completed?.second?.terminalReceipt)
            assertEquals(1L, SaleRepository(db).completedCashSales())
            assertEquals(1, terminalLookups)
            withContext(Dispatchers.Main) {model.payCash(useTerminal = false)}
            assertEquals("9",db.catalog().balance("p")!!.quantity)
            assertEquals(1L, SaleRepository(db).completedCashSales())
            var left=false
            withContext(Dispatchers.Main) {model.finish {left=true}}
            withTimeout(20_000) {model.state.first {!it.pending && left}}
            assertNull(model.state.value.completed);assertNull(model.state.value.split)
            assertNull(model.state.value.preview);assertTrue(model.state.value.work!!.cart.lines.isEmpty())
            work.cart(CartAction.Add("p",1,emptySet(),null,"next-line"),"next-add",work.snapshot().cart.sessionId)
            withContext(Dispatchers.Main) {model.open();assertTrue(model.state.value.loading);assertNull(model.state.value.split);assertNull(model.state.value.completed)}
            val fresh=withTimeout(20_000) {model.state.first {!it.pending && !it.loading}}
            assertEquals("next-line",fresh.work!!.cart.lines.single().id);assertEquals("cash",fresh.form.mode)
        } finally {withContext(Dispatchers.Main) {store.clear()};db.close()}
    }

    @Test fun cardDeliveryCashAdmissionWriteFailureRetryAndMixedDiscountMapping(): Unit=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build();val store=ViewModelStore()
        try {
            val c=CatalogRepository(db);c.initialize();c.saveProduct(ProductInput("p",null,"Блюдо",null,"20","1","10",null,true,"create"))
            val w=WorkspaceRepository(db);w.initialize();val shifts=ShiftRepository(db);shifts.initializeCashierFixture();val initial=shifts.snapshot();shifts.open("open",0,null,initial.ownerId)
            suspend fun add(command: String) {w.cart(CartAction.Add("p",1,emptySet(),null,"line-$command"),command,w.snapshot().cart.sessionId)}
            add("first");var current=w.snapshot();w.cart(CartAction.SetDetails(OrderDetails(type="delivery"),current.cartRevision),"delivery",current.cart.sessionId)
            val model=withContext(Dispatchers.Main) {ViewModelProvider(store,object: ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST") override fun <T: ViewModel> create(modelClass: Class<T>): T=SaleViewModel(db) as T
            })[SaleViewModel::class.java]}
            suspend fun ready(): SaleUi=withTimeout(20_000) {model.state.first {!it.loading && !it.pending}}
            ready()
            withContext(Dispatchers.Main) {model.edit {it.copy(mode="card",tariff="Курьер",fee="5")};model.prepare()}
            val prepared=ready();assertEquals(2500L,prepared.quote!!.total);assertEquals(0L,prepared.payment!!.expectedCashAfter)
            val command=prepared.preview!!.draft.commandId
            db.openHelper.writableDatabase.execSQL("CREATE TEMP TRIGGER refuse_sale BEFORE INSERT ON receipts BEGIN SELECT RAISE(ABORT, 'injected'); END")
            withContext(Dispatchers.Main) {model.commit()};val failed=ready();assertNull(failed.completed);assertNotNull(failed.message)
            assertEquals(command,CheckoutRepository(db).load()!!.draft.commandId);assertEquals("10",db.catalog().balance("p")!!.quantity)
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER refuse_sale")
            withContext(Dispatchers.Main) {model.prepare()};assertEquals(command,ready().preview!!.draft.commandId)
            withContext(Dispatchers.Main) {model.commit()};val completed=ready().completed!!
            assertEquals(2500L,completed.second.payment.card);assertEquals(0L,shifts.snapshot().currentCash)
            withContext(Dispatchers.Main) {model.finish {}};ready()
            add("second")
            withContext(Dispatchers.Main) {model.refresh()};ready()
            val line=w.snapshot().cart.lines.single().id
            withContext(Dispatchers.Main) {
                model.edit {it.copy(discounts=mapOf(line to DiscountField("percent","10")))}
                model.equal(3)
                model.edit {it.copy(parts=it.parts.mapIndexed {i,p->if(i==0) p.copy(method="card") else p.copy(given=p.amount)})}
                model.prepare()
            }
            val mixed=ready();assertEquals(1800L,mixed.quote!!.total);assertEquals(600L,mixed.payment!!.card);assertEquals(1200L,mixed.payment.cash)
            withContext(Dispatchers.Main) {model.commit()};assertNotNull(ready().completed)
            assertEquals(1200L,shifts.snapshot().currentCash);assertEquals(2,db.sales().history().size);assertEquals("8",db.catalog().balance("p")!!.quantity)
        } finally {withContext(Dispatchers.Main) {store.clear()};db.close()}
    }
    @Test fun sequentialSplitRestoresFreezesPaidInputsAndRetriesStorageFailure(): Unit=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build();var store=ViewModelStore()
        try {
            val c=CatalogRepository(db);c.initialize();c.saveProduct(ProductInput("p",null,"Заказ",null,"100","1","10",null,true,"product"))
            val w=WorkspaceRepository(db);w.initialize();w.cart(CartAction.Add("p",1,emptySet(),null,"line"),"add",w.snapshot().cart.sessionId)
            val shifts=ShiftRepository(db);shifts.initializeCashierFixture();val initial=shifts.snapshot();shifts.open("open",0,null,initial.ownerId)
            suspend fun model()=withContext(Dispatchers.Main) {ViewModelProvider(store,object: ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST") override fun <T: ViewModel> create(modelClass: Class<T>): T=SaleViewModel(db) as T
            })[SaleViewModel::class.java]}
            var vm=model()
            suspend fun ready(): SaleUi=withTimeout(20_000) {vm.state.first {!it.loading && !it.pending}}
            ready()
            suspend fun start() {withContext(Dispatchers.Main) {vm.equal(3);vm.startSplit()};ready()}
            start();assertTrue(ready().split!!.paid.isEmpty());assertTrue(ready().split!!.checkout.draft.parts.all {it.given==null})
            assertNull(SplitPaymentRepository(db).load())
            try {SaleRepository(db).commit(ready().split!!.checkout);fail()} catch(_:CatalogFailure) {}
            assertEquals("10",db.catalog().balance("p")!!.quantity);assertTrue(db.sales().history().isEmpty())
            withContext(Dispatchers.Main) {vm.leaveSplit()};assertNull(ready().split)
            start()
            withContext(Dispatchers.Main) {vm.reviewPart(1)}
            assertNull(vm.state.value.partPreview);assertNotNull(vm.state.value.message)
            withContext(Dispatchers.Main) {vm.changeSplit(SplitEdit.Given(1,4000))};ready()
            withContext(Dispatchers.Main) {vm.reviewPart(1);vm.confirmPart()}
            val paid=ready().split!!;assertEquals(3334L,paid.pendingCash);assertEquals(setOf(0),paid.paid)
            assertEquals(0L,shifts.snapshot().currentCash);assertEquals("10",db.catalog().balance("p")!!.quantity)
            withContext(Dispatchers.Main) {vm.edit {it.copy(mode="card",fee="99")}}
            assertEquals("split",vm.state.value.form.mode);assertEquals("",vm.state.value.form.fee)
            withContext(Dispatchers.Main) {store.clear();store=ViewModelStore()};vm=model()
            assertEquals(paid,ready().split)
            db.openHelper.writableDatabase.execSQL("CREATE TEMP TRIGGER refuse_split_ui BEFORE INSERT ON workspace_documents WHEN NEW.id='split-progress' BEGIN SELECT RAISE(ABORT, 'injected'); END")
            withContext(Dispatchers.Main) {vm.changeSplit(SplitEdit.Method(2,"card"))}
            assertNotNull(ready().message);assertEquals(paid,vm.state.value.split);assertFalse(vm.state.value.splitUncertain)
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER refuse_split_ui")
            withContext(Dispatchers.Main) {vm.changeSplit(SplitEdit.Method(2,"card"))};ready()
            withContext(Dispatchers.Main) {vm.changeSplit(SplitEdit.Amount(2,2000))};ready()
            withContext(Dispatchers.Main) {vm.reviewPart(2);vm.confirmPart()};ready()
            withContext(Dispatchers.Main) {vm.changeSplit(SplitEdit.Given(3,5000))};ready()
            withContext(Dispatchers.Main) {vm.reviewPart(3);vm.confirmPart()}
            assertTrue(ready().split!!.complete);assertNull(vm.state.value.completed)
            withContext(Dispatchers.Main) {store.clear();store=ViewModelStore()};vm=model();assertTrue(ready().split!!.complete)
            withContext(Dispatchers.Main) {vm.completeSplit()}
            assertEquals(8000L,vm.state.value.payment!!.cash);assertEquals(2000L,vm.state.value.payment!!.card)
            withContext(Dispatchers.Main) {vm.commit()}
            assertNotNull(ready().completed);assertEquals(8000L,shifts.snapshot().currentCash);assertEquals("9",db.catalog().balance("p")!!.quantity)
            assertEquals(1,db.sales().history().size)
        } finally {withContext(Dispatchers.Main) {store.clear()};db.close()}
    }

}

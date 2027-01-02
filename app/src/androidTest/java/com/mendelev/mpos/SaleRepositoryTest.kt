package com.mendelev.mpos

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.mendelev.mpos.feature.sale.SaleViewModel
import kotlinx.coroutines.flow.first
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.sale.*
import com.mendelev.mpos.domain.shift.*
import com.mendelev.mpos.domain.workspace.*
import kotlinx.coroutines.*
import com.mendelev.mpos.smartx.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class SaleRepositoryTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private suspend fun reject(block: suspend ()->Unit) {try {block();fail("Expected refusal")} catch(_:CatalogFailure) {}}
    private suspend fun seed(db: CatalogDatabase, payment: PaymentInput = PaymentInput("cash",200,500)): SavedCheckout {
        val catalog=CatalogRepository(db);catalog.initialize();catalog.saveCategory("c",null,"Категория","category")
        catalog.saveProduct(ProductInput("p",null,"Чай","c","2","1","10",null,true,"product"))
        val work=WorkspaceRepository(db);work.initialize()
        work.cart(CartAction.Add("p",1,emptySet(),null,"line"),"add",work.snapshot().cart.sessionId)
        val shifts=ShiftRepository(db);shifts.initializeCashierFixture();val initial=shifts.snapshot();shifts.open("open",initial.revision,null,initial.ownerId)
        val s=shifts.snapshot();val w=work.snapshot()
        return CheckoutRepository(db).save(0,CheckoutDraft("sale",w.cart.sessionId,w.cartRevision,s.active!!.id,s.revision,s.ownerId,parts=listOf(payment)))
    }
    private class Terminal : SmartXTerminal {
        val target = SmartXTarget("192.168.10.8","123","serial",37123)
        val evidence = SmartXEvidence("fiscal-id","3192","ref")
        var charges = 0
        var checks = 0
        var operation: String? = null
        var salePayload: String? = null
        var statusResponse: SmartXResult? = null
        var statusFailure: Exception? = null
        var saleResponse: suspend () -> SmartXResult = { SmartXResult.Confirmed(evidence) }
        override suspend fun info(ip: String, port: Int): SmartXInfo {
            assertEquals(target.ip,ip)
            assertEquals(target.port,port)
            return SmartXInfo(target,true,true)
        }
        override suspend fun sale(target: SmartXTarget,payload: JSONObject,amount: Long,method: String,given: Long?,
            observe: ((SmartXExchange) -> Unit)?): SmartXResult {
            assertEquals(this.target,target)
            charges++
            operation = payload.getString("operationId")
            salePayload = payload.toString()
            assertEquals("Администратор", payload.getString("cashier"))
            assertEquals(200L,amount)
            if(method=="card") {
                assertEquals("2.00",payload.getString("cashless"))
                assertEquals("INTERNAL",payload.getString("payment_method"))
            } else {
                assertEquals("0",payload.getString("cashless"))
                assertEquals("5.00",payload.getString("cash"))
                assertEquals(500L,given)
                assertFalse(payload.has("payment_method"))
            }
            val item = payload.getJSONArray("itemList").getJSONObject(0)
            assertTrue(item.getString("codeNumber").matches(Regex("[1-9][0-9]{12}")))
            assertFalse(item.has("taxRate"))
            return saleResponse()
        }
        override suspend fun status(target: SmartXTarget,operation: String,amount: Long,method: String,given: Long?,
            observe: ((SmartXExchange) -> Unit)?): SmartXResult {
            checks++
            assertEquals(this.target,target)
            assertEquals(this.operation,operation)
            assertEquals(200L,amount)
            statusFailure?.let { throw it }
            return statusResponse ?: SmartXResult.Confirmed(evidence)
        }
    }

    @Test fun retryCardPreparesFreshCheckoutAndStopsOnUnknownResult(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        val store = ViewModelStore()
        val terminal = Terminal()
        try {
            seed(db, PaymentInput("card", 200))
            val model = withContext(Dispatchers.Main) {
                ViewModelProvider(store, object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        SaleViewModel(db, smartXTarget = { terminal.target }, terminal = terminal) as T
                })[SaleViewModel::class.java]
            }
            suspend fun settled() = withTimeout(20_000) { model.state.first { !it.loading && !it.pending } }
            settled()
            terminal.saleResponse = { SmartXResult.Rejected(440) }
            withContext(Dispatchers.Main) { model.payCard() }
            val cancelled = settled()
            assertTrue(cancelled.terminalCancelled)
            assertTrue(cancelled.canRetryCard)
            val original = JSONObject(terminal.salePayload!!)
            terminal.saleResponse = { SmartXResult.Rejected(494) }
            withContext(Dispatchers.Main) {
                model.retryTerminalCard()
                model.retryTerminalCard()
            }
            val declined = settled()
            assertTrue(declined.canRetryCard)
            assertFalse(declined.terminalCancelled)
            assertEquals(2, terminal.charges)
            val retry = JSONObject(terminal.salePayload!!)
            assertNotEquals(original.remove("operationId"), retry.remove("operationId"))
            assertEquals(original.toString(), retry.toString())
            assertNotEquals(cancelled.draft!!.draft.commandId, declined.draft!!.draft.commandId)
            assertEquals(cancelled.draft!!.draft.copy(commandId = declined.draft!!.draft.commandId), declined.draft!!.draft)
            assertEquals(cancelled.draft!!.revision + 2, declined.draft!!.revision)

            terminal.saleResponse = { SmartXResult.Unknown() }
            withContext(Dispatchers.Main) { model.retryTerminalCard() }
            val unknown = settled()
            assertTrue(unknown.canRetryCard)
            assertEquals(terminal.operation, unknown.terminalOperation)
            terminal.statusResponse = SmartXResult.Unknown(499)
            withContext(Dispatchers.Main) { model.retryTerminalCard() }
            val busy = settled()
            assertEquals(unknown.terminalOperation, busy.terminalOperation)
            assertTrue(busy.terminalMessage.orEmpty().contains("уже выполняется"))
            assertEquals(3, terminal.charges)
            terminal.statusResponse = SmartXResult.Unknown()
            withContext(Dispatchers.Main) { model.retryTerminalCard() }
            assertEquals(unknown.terminalOperation, settled().terminalOperation)
            assertEquals(3, terminal.charges)
            terminal.statusResponse = SmartXResult.Confirmed(terminal.evidence)
            withContext(Dispatchers.Main) {
                model.retryTerminalCard()
                model.checkTerminal()
            }
            val paid = settled()
            assertEquals("3192", paid.completed?.second?.terminalReceipt)
            assertFalse(paid.canRetryCard)
            assertEquals(3, terminal.charges)
            assertEquals(3, terminal.checks)
            assertEquals(1, db.sales().history().size)
            assertEquals("9", db.catalog().balance("p")!!.quantity)
        } finally {
            withContext(Dispatchers.Main) { store.clear() }
            db.close()
        }
    }

    @Test fun retryAfterUnknownRequiresConfirmedRefusalAndUsesANewOperation(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        try {
            val saved = seed(db, PaymentInput("card", 200))
            val terminal = Terminal().apply { saleResponse = { SmartXResult.Unknown() } }
            val payments = SmartXPayments(db, terminal)
            reject { payments.start(saved, terminal.target) }
            val first = terminal.operation!!
            val cancelled = JSONObject().put("operationId", first).put("operationType", "Sale")
                .put("isSucceed", false).put("total", "0").put("payments", org.json.JSONArray())
                .put("header", JSONObject().put("currency", "BYN").put("chequeNumber", 0))
            terminal.statusResponse = SmartXProtocol.statusResult(200, cancelled, first, 200)
            terminal.saleResponse = { SmartXResult.Confirmed(terminal.evidence) }
            payments.closePayment(saved, terminal.target)
            assertNull(SmartXCheckout(db).load())
            val checkout = CheckoutRepository(db)
            checkout.discard(saved.revision)
            val fresh = checkout.save(checkout.revision(), saved.draft.copy(commandId = UUID.randomUUID().toString()))
            val receipt = payments.start(fresh, terminal.target)
            assertNotEquals(first, terminal.operation)
            assertEquals(receipt, payments.resume(fresh))
            assertEquals(2, terminal.charges)
            assertEquals(1, terminal.checks)
            assertEquals(1, db.sales().history().size)
            assertEquals("9", db.catalog().balance("p")!!.quantity)
        } finally { db.close() }
    }

    @Test fun cancelledStatusNeedsNoFiscalNumberButCannotOverridePaymentEvidence(): Unit {
        val status = JSONObject().put("type", "OPERATION_ID").put("resultCode", 440)
        assertEquals(SmartXResult.Rejected(440), SmartXProtocol.statusResult(400, status, "first", 200))
        status.put("operationId", "other")
        assertTrue(SmartXProtocol.statusResult(400, status, "first", 200) is SmartXResult.Unknown)
        status.put("operationId", "first").put("uid", "paid")
        assertTrue(SmartXProtocol.statusResult(400, status, "first", 200) is SmartXResult.Unknown)
        status.remove("uid")
        status.put("payments", org.json.JSONArray().put(JSONObject().put("type", "Cashless").put("sum", "2.00")))
        assertTrue(SmartXProtocol.statusResult(400, status, "first", 200) is SmartXResult.Unknown)
    }

    @Test fun cancelledCardCanHaveZeroPaymentRowButNeverABankReference() {
        val row = JSONObject().put("type", "Cashless").put("sum", "0.00")
        val cancelled = JSONObject().put("type", "SALE").put("resultCode", 440)
            .put("numberCheck", 0).put("payments", org.json.JSONArray().put(row))
        assertEquals(SmartXResult.Rejected(440), SmartXProtocol.saleResult(400, cancelled, "123", 200))
        val status = JSONObject().put("operationId", "original").put("operationType", "Sale")
            .put("resultCode", 399).put("isSucceed", false).put("payments", org.json.JSONArray().put(row))
        assertEquals(SmartXResult.Rejected(440), SmartXProtocol.statusResult(200, status, "original", 200))
        row.put("ref", "bank-ref")
        assertTrue((SmartXProtocol.saleResult(400, cancelled, "123", 200) as SmartXResult.Unknown).hasPaymentEvidence)
        assertTrue((SmartXProtocol.statusResult(200, status, "original", 200) as SmartXResult.Unknown).hasPaymentEvidence)
        row.remove("ref")
        row.put("sum", "2.00")
        assertTrue(SmartXProtocol.statusResult(200, status, "original", 200) is SmartXResult.Unknown)
    }

    @Test fun everyThirdCashReceiptUsesOneSaleAndRecoversMissingResponse(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        val store = ViewModelStore()
        val terminal = Terminal()
        val config = SmartXConfiguration(terminal.target, setOf(SmartXIntegration.CASH), cashSendEvery = 3)
        val sales = SaleRepository(db)
        try {
            seed(db)
            val model = withContext(Dispatchers.Main) {
                ViewModelProvider(store, object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        SaleViewModel(db, smartXTarget = { config.target.takeIf { _ -> it in config.integrations } },
                            cashTerminalDefault = { config.sendNextCashSale(sales.completedCashSales()) },
                            terminal = terminal) as T
                })[SaleViewModel::class.java]
            }
            suspend fun settled() = withTimeout(20_000) { model.state.first { !it.loading && !it.pending } }
            settled()
            val work = WorkspaceRepository(db)
            for (index in 1..4) {
                if (index > 1) {
                    work.cart(CartAction.Add("p", 1, emptySet(), null, "line-$index"), "add-$index", work.snapshot().cart.sessionId)
                    withContext(Dispatchers.Main) { model.open() }
                    settled()
                }
                val send = model.cashTerminalDefault()
                assertEquals(index == 3, send)
                terminal.saleResponse = { SmartXResult.Unknown() }
                withContext(Dispatchers.Main) {
                    model.edit { it.copy(given = "5") }
                    model.payCash(send)
                }
                val result = settled()
                assertNotNull(result.terminalMessage ?: result.message, result.completed)
                val receipt = result.completed!!.second
                assertEquals(if (send) "3192" else null, receipt.terminalReceipt)
                assertEquals(300L, receipt.payment.parts.single().change)
                assertEquals(index.toLong(), sales.completedCashSales())
                withContext(Dispatchers.Main) { model.finish {} }
                settled()
            }
            assertEquals(1, terminal.charges)
            assertEquals(1, terminal.checks)
            assertEquals(800L, ShiftRepository(db).snapshot().currentCash)
            assertEquals("6", db.catalog().balance("p")!!.quantity)
        } finally {
            withContext(Dispatchers.Main) { store.clear() }
            db.close()
        }
    }

    @Test fun cashierRetryAfterInconclusiveLookupSendsOneNewSale(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        val store = ViewModelStore()
        val terminal = Terminal()
        try {
            seed(db, PaymentInput("card", 200))
            val model = withContext(Dispatchers.Main) {
                ViewModelProvider(store, object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        SaleViewModel(db, smartXTarget = { terminal.target }, terminal = terminal) as T
                })[SaleViewModel::class.java]
            }
            suspend fun settled() = withTimeout(20_000) { model.state.first { !it.loading && !it.pending } }
            settled()
            terminal.saleResponse = { SmartXResult.Unknown(399) }
            withContext(Dispatchers.Main) { model.payCard() }
            val first = checkNotNull(settled().terminalOperation)
            val reply = JSONObject().put("type", "OPERATION_ID").put("resultCode", 399)
            terminal.saleResponse = { SmartXResult.Confirmed(terminal.evidence) }
            for (code in listOf(410, 489, 499)) {
                terminal.statusResponse = SmartXProtocol.statusResult(400, reply.put("resultCode", code), first, 200)
                withContext(Dispatchers.Main) { model.retryTerminalCard() }
                assertEquals(first, settled().terminalOperation)
                assertEquals(1, terminal.charges)
            }
            reply.put("resultCode", 399).put("operationId", "another")
            terminal.statusResponse = SmartXProtocol.statusResult(400, reply, first, 200)
            withContext(Dispatchers.Main) { model.retryTerminalCard() }
            assertEquals(first, settled().terminalOperation)
            assertEquals(1, terminal.charges)
            reply.remove("operationId")
            terminal.statusResponse = SmartXProtocol.statusResult(400, reply, first, 200)
            withContext(Dispatchers.Main) {
                model.retryTerminalCard()
                model.retryTerminalCard()
            }
            assertEquals("3192", settled().completed?.second?.terminalReceipt)
            assertNotEquals(first, terminal.operation)
            assertEquals(2, terminal.charges)
            assertEquals(1, db.sales().history().size)
            assertEquals("9", db.catalog().balance("p")!!.quantity)
        } finally {
            withContext(Dispatchers.Main) { store.clear() }
            db.close()
        }
    }

    @Test fun retryMissingChequeButNeverRepeatEvidenceOfPayment(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        val store = ViewModelStore()
        val terminal = Terminal().apply {
            saleResponse = { SmartXResult.Unknown(399) }
            statusResponse = SmartXResult.Unknown(427)
        }
        try {
            seed(db, PaymentInput("card", 200))
            val model = withContext(Dispatchers.Main) {
                ViewModelProvider(store, object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        SaleViewModel(db, smartXTarget = { terminal.target }, terminal = terminal) as T
                })[SaleViewModel::class.java]
            }
            suspend fun settled() = withTimeout(20_000) { model.state.first { !it.loading && !it.pending } }
            settled()
            withContext(Dispatchers.Main) { model.prepare() }
            val initial = settled()
            assertNotNull(initial.terminalOperation)
            withContext(Dispatchers.Main) {
                model.retryTerminalCard()
                model.retryTerminalCard()
            }
            val retried = settled()
            assertNotEquals(initial.terminalOperation, retried.terminalOperation)
            assertNotEquals(initial.draft!!.draft.commandId, retried.draft!!.draft.commandId)
            assertEquals(initial.draft!!.revision + 2, retried.draft!!.revision)
            assertEquals(2, terminal.charges)
            assertEquals(1, terminal.checks)
            terminal.statusResponse = SmartXResult.Unknown(hasPaymentEvidence = true)
            withContext(Dispatchers.Main) { model.retryTerminalCard() }
            assertEquals(retried.terminalOperation, settled().terminalOperation)
            assertTrue(SmartXCheckout(db).load()!!.hasPaymentEvidence)
            terminal.statusResponse = SmartXResult.Unknown(427)
            withContext(Dispatchers.Main) { model.retryTerminalCard() }
            assertEquals(retried.terminalOperation, settled().terminalOperation)
            assertEquals(2, terminal.charges)
            terminal.statusResponse = SmartXResult.Confirmed(terminal.evidence)
            withContext(Dispatchers.Main) { model.retryTerminalCard() }
            assertEquals("3192", settled().completed?.second?.terminalReceipt)
            assertEquals(2, terminal.charges)
            assertEquals(1, db.sales().history().size)
            assertEquals("9", db.catalog().balance("p")!!.quantity)
        } finally {
            withContext(Dispatchers.Main) { store.clear() }
            db.close()
        }
    }

    @Test fun cancelCardReturnsEditableOrderOnlyAfterReconciliation(): Unit = runBlocking {
        for (scenario in listOf("unpaid", "paid", "waiting")) {
            val paid = scenario == "paid"
            val waiting = scenario == "waiting"
            val sent = CompletableDeferred<Unit>()
            val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
            val store = ViewModelStore()
            val terminal = Terminal().apply {
                saleResponse = {
                    sent.complete(Unit)
                    if (waiting) awaitCancellation()
                    SmartXResult.Unknown(399)
                }
                statusResponse = if (paid) SmartXResult.Confirmed(evidence) else SmartXResult.Unknown(427)
            }
            try {
                seed(db, PaymentInput("card", 200))
                val model = withContext(Dispatchers.Main) {
                    ViewModelProvider(store, object : ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : ViewModel> create(modelClass: Class<T>): T =
                            SaleViewModel(db, smartXTarget = { terminal.target }, terminal = terminal) as T
                    })[SaleViewModel::class.java]
                }
                suspend fun settled() = withTimeout(20_000) { model.state.first { !it.loading && !it.pending } }
                settled()
                withContext(Dispatchers.Main) { model.prepare() }
                withTimeout(20_000) { sent.await() }
                if (waiting) assertTrue(model.state.value.terminalBusy) else assertNotNull(settled().terminalOperation)
                val returned = CompletableDeferred<Unit>()
                withContext(Dispatchers.Main) {
                    model.cancelCardPayment { returned.complete(Unit) }
                    model.cancelCardPayment { fail("Unexpected second cancellation") }
                }
                val result = settled()
                assertEquals(1, terminal.charges)
                assertEquals(1, terminal.checks)
                assertNull(SmartXCheckout(db).load())
                if (paid) {
                    assertFalse(returned.isCompleted)
                    assertNotNull(result.completed)
                    assertEquals(1, db.sales().history().size)
                } else {
                    withTimeout(20_000) { returned.await() }
                    assertNull(result.draft)
                    assertTrue(db.sales().history().isEmpty())
                    val work = WorkspaceRepository(db)
                    val cart = work.snapshot().cart
                    work.cart(CartAction.Step(cart.lines.single().id, 1), "increase", cart.sessionId)
                    val updated = work.snapshot()
                    work.park(updated.cartRevision, cart.sessionId, "Отложенный заказ", "park")
                    assertEquals("2", work.snapshot().parked.single().cart.lines.single().quantity)
                    assertEquals("10", db.catalog().balance("p")!!.quantity)
                }
            } finally {
                withContext(Dispatchers.Main) { store.clear() }
                db.close()
            }
        }
    }

    @Test fun smartXTimeoutSurvivesReopenAndCannotChargeAgain(): Unit=runBlocking {
        val name = "smartx-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context,CatalogDatabase::class.java,name).build()
        var db = open()
        val terminal = Terminal()
        try {
            val saved = seed(db,PaymentInput("card",200))
            terminal.saleResponse = {
                assertEquals(terminal.operation,SmartXCheckout(db).load()?.operationId)
                throw java.net.SocketTimeoutException()
            }
            reject { SmartXPayments(db,terminal).start(saved,terminal.target) }
            assertTrue(db.sales().history().isEmpty())
            assertEquals("10",db.catalog().balance("p")!!.quantity)
            db.close(); db=open()
            val restored = CheckoutRepository(db).load()!!
            assertEquals(saved,restored)
            reject { CheckoutRepository(db).discard(restored.revision) }
            reject { SaleRepository(db).commit(restored) }
            reject { SmartXPayments(db,terminal).start(restored,terminal.target) }
            val service = SmartXPayments(db,terminal)
            val completed = service.resume(restored)
            assertEquals(completed,service.resume(restored))
            assertEquals(1,terminal.charges)
            assertEquals(1,terminal.checks)
            assertEquals(1,db.sales().history().size)
            assertEquals("9",db.catalog().balance("p")!!.quantity)
            assertEquals("3192",SaleRepository(db).receipt(completed)?.second?.terminalReceipt)
            assertNull(SmartXCheckout(db).load())
        } finally { db.close(); context.deleteDatabase(name) }
    }

    @Test fun smartXDefiniteRefusalCanRetryButLocalWriteFailureDoesNotChargeAgain(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        val terminal=Terminal()
        try {
            val saved=seed(db,PaymentInput("card",200))
            terminal.saleResponse = {
                SmartXProtocol.saleResult(400, JSONObject().put("type", "SALE").put("resultCode", 440),
                    terminal.target.register, 200)
            }
            try {
                SmartXPayments(db, terminal).start(saved, terminal.target)
                fail("Expected terminal cancellation")
            } catch (e: CatalogFailure) {
                assertEquals("smartx-cancelled", e.kind)
            }
            assertNull(SmartXCheckout(db).load())
            assertEquals(saved, CheckoutRepository(db).load())
            val refused=terminal.operation
            terminal.saleResponse={ SmartXResult.Confirmed(terminal.evidence) }
            val fault=SaleRepository(db,afterWrite={throw java.io.IOException("write failure")})
            try {
                SmartXPayments(db,terminal,fault).start(saved,terminal.target)
                fail("Expected write failure")
            } catch(_:java.io.IOException) {}
            assertNotEquals(refused,terminal.operation)
            assertEquals(terminal.evidence,SmartXCheckout(db).load()?.evidence)
            assertTrue(db.sales().history().isEmpty())
            assertEquals("10",db.catalog().balance("p")!!.quantity)
            SmartXPayments(db,terminal).resume(saved)
            assertEquals(2,terminal.charges)
            assertEquals(0,terminal.checks)
            assertEquals(1,db.sales().history().size)
            assertEquals("9",db.catalog().balance("p")!!.quantity)
        } finally {db.close()}
    }

    @Test fun smartXCashSaleKeepsTenderChangeAndExactCashBalance(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val terminal=Terminal()
            val draft=seed(db)
            val receipt=SmartXPayments(db,terminal).start(draft,terminal.target)
            val stored=SaleRepository(db).receipt(receipt)!!.second
            assertEquals(200L,stored.payment.cash)
            assertEquals(300L,stored.payment.parts.single().change)
            assertEquals(200L,ShiftRepository(db).snapshot().currentCash)
            assertEquals("9",db.catalog().balance("p")!!.quantity)
        } finally { db.close() }
    }

    @Test fun closingUnresolvedPaymentAllowsCashWithoutCreatingReceiptOrChangingStock(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val terminal=Terminal()
            val draft=seed(db,PaymentInput("card",200))
            val payments=SmartXPayments(db,terminal)
            terminal.saleResponse={ SmartXResult.Unknown(399) }
            reject {payments.start(draft,terminal.target)}
            terminal.statusResponse=SmartXResult.Unknown(499)
            payments.closePayment(draft)
            assertNull(SmartXCheckout(db).load())
            assertEquals(1,terminal.charges)
            assertTrue(db.sales().history().isEmpty())
            assertEquals("10",db.catalog().balance("p")!!.quantity)
            val cash=CheckoutRepository(db).save(draft.revision,draft.draft.copy(parts=listOf(PaymentInput("cash",200,200))))
            SaleRepository(db).commit(cash)
            assertEquals("9",db.catalog().balance("p")!!.quantity)
        } finally {db.close()}
    }

    @Test fun manualCardRecoversPartialEvidenceWithoutAnotherRequest(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        try {
            val saved = seed(db, PaymentInput("card", 200))
            val terminal = Terminal().apply { saleResponse = { SmartXResult.Unknown(399, hasPaymentEvidence = true) } }
            val payments = SmartXPayments(db, terminal)
            val repo = SaleRepository(db)
            reject { payments.start(saved, terminal.target) }
            val operation = SmartXCheckout(db).load()!!.operationId
            reject { repo.confirmManualCard(saved, "wrong") }
            reject { repo.commit(saved) }
            val id = repo.confirmManualCard(saved, operation)
            assertEquals(id, repo.confirmManualCard(saved, operation))
            assertEquals(id, payments.resume(saved))
            assertNull(SmartXCheckout(db).load())
            assertNull(repo.receipt(id)!!.second.terminalReceipt)
            assertEquals(200L, repo.receipt(id)!!.second.payment.card)
            assertEquals(1, db.sales().history().size)
            assertEquals("9", db.catalog().balance("p")!!.quantity)
            assertEquals(1, terminal.charges)
            assertEquals(0, terminal.checks)
        } finally { db.close() }
    }

    @Test fun manualCardCannotConfirmCash(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        try {
            val saved = seed(db)
            reject { SaleRepository(db).confirmManualCard(saved, null) }
            assertTrue(db.sales().history().isEmpty())
        } finally { db.close() }
    }

    @Test fun lateSaleResponseCannotOverwriteManualReceipt(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        try {
            val saved = seed(db, PaymentInput("card", 200))
            val repo = SaleRepository(db)
            val terminal = Terminal()
            terminal.saleResponse = {
                repo.confirmManualCard(saved, terminal.operation)
                SmartXResult.Confirmed(terminal.evidence)
            }
            val payments = SmartXPayments(db, terminal)
            val completed = payments.start(saved, terminal.target)
            val receipt = db.sales().history().single()
            assertEquals(receipt.id, completed)
            assertEquals(receipt.id, payments.resume(saved))
            assertNull(repo.receipt(receipt.id)!!.second.terminalReceipt)
            assertEquals("9", db.catalog().balance("p")!!.quantity)
            assertEquals(1, terminal.charges)
        } finally { db.close() }
    }

    @Test fun manualCardAfterUnansweredTerminalKeepsTheCheckoutAndCreatesNoTerminalSticker(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        try {
            val saved = seed(db, PaymentInput("card", 200))
            val terminal = Terminal().apply {
                saleResponse = { SmartXResult.Unknown() }
                statusFailure = java.net.SocketTimeoutException()
            }
            val repo = SaleRepository(db)
            val payments = SmartXPayments(db, terminal)
            reject { payments.start(saved, terminal.target) }
            reject { repo.previewManualCard(saved) }
            payments.closePayment(saved)
            assertEquals(200L, repo.previewManualCard(saved).total)
            assertTrue(db.sales().history().isEmpty())

            val id = repo.commit(saved)
            assertEquals(id, repo.commit(saved))
            val receipt = repo.receipt(id)!!.second
            assertEquals(200L, receipt.payment.card)
            assertNull(receipt.terminalReceipt)
            assertEquals("9", db.catalog().balance("p")!!.quantity)
            assertEquals(1, terminal.charges)
        } finally { db.close() }
    }

    @Test fun smartXOfflineReconciliationRestoresEditingAndParkingAfterReopen(): Unit=runBlocking {
        val name = "smartx-offline-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, CatalogDatabase::class.java, name).build()
        var db = open()
        val terminal = Terminal()
        try {
            val saved = seed(db, PaymentInput("card", 200))
            val workBefore = WorkspaceRepository(db).snapshot()
            val shiftBefore = ShiftRepository(db).snapshot()
            terminal.saleResponse = { SmartXResult.Unknown(399) }
            reject { SmartXPayments(db, terminal).start(saved, terminal.target) }
            db.close()
            db = open()
            terminal.statusFailure = java.net.SocketTimeoutException()
            SmartXPayments(db, terminal).closePayment(CheckoutRepository(db).load()!!)

            val work = WorkspaceRepository(db)
            assertNull(SmartXCheckout(db).load())
            assertEquals(workBefore.cart, work.snapshot().cart)
            assertEquals(shiftBefore, ShiftRepository(db).snapshot())
            assertTrue(db.sales().history().isEmpty())
            assertEquals("10", db.catalog().balance("p")!!.quantity)
            assertEquals(1, terminal.charges)

            val current = work.snapshot()
            work.cart(CartAction.Step(current.cart.lines.single().id, 1), "step-recovered", current.cart.sessionId)
            val edited = work.snapshot()
            assertEquals("2", edited.cart.lines.single().quantity)
            work.park(edited.cartRevision, edited.cart.sessionId, "Отложенный заказ", "park-recovered")
            val parked = work.snapshot()
            val order = parked.parked.single()
            assertEquals(edited.cart.lines, order.cart.lines)
            work.resume(order.id, order.revision, parked.cartRevision, parked.cart.sessionId, "resume-recovered")
            work.cart(CartAction.Remove(edited.cart.lines.single().id), "remove-recovered", edited.cart.sessionId)
            assertTrue(work.snapshot().cart.lines.isEmpty())
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun closingTerminalPaymentKeepsEvidenceUntilPaymentIsVerified(): Unit=runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        val terminal = Terminal()
        try {
            val draft = seed(db, PaymentInput("card", 200))
            val payments = SmartXPayments(db, terminal)
            terminal.saleResponse = { SmartXResult.Unknown(399) }
            reject { payments.start(draft, terminal.target) }
            terminal.statusResponse = SmartXResult.Unknown(hasPaymentEvidence = true)
            reject { payments.closePayment(draft) }
            assertTrue(SmartXCheckout(db).load()!!.hasPaymentEvidence)
            terminal.statusFailure = java.net.SocketTimeoutException()
            reject { payments.closePayment(draft) }
            assertTrue(db.sales().history().isEmpty())
            terminal.statusFailure = null
            terminal.statusResponse = SmartXResult.Confirmed(terminal.evidence)
            payments.closePayment(draft)
            assertNull(SmartXCheckout(db).load())
            assertEquals(1, db.sales().history().size)
            assertEquals(1, terminal.charges)
        } finally { db.close() }
    }

    @Test fun smartXRetainsOriginalFailureWhileCheckingTheSameOperation(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val terminal=Terminal()
            val draft=seed(db,PaymentInput("card",200))
            val payments=SmartXPayments(db,terminal)
            terminal.saleResponse={SmartXProtocol.saleResult(400,JSONObject()
                .put("resultCode",399).put("type","SALE").put("messageDetail","Ошибка запуска оплаты 4111 1111 1111 1111"),
                terminal.target.register,200)}
            terminal.statusResponse=SmartXResult.Unknown(427)
            reject {payments.start(draft,terminal.target)}
            assertEquals("Ошибка запуска оплаты [номер скрыт]",SmartXCheckout(db).load()?.saleFailure)
            reject {payments.resume(draft)}
            assertEquals("Ошибка запуска оплаты [номер скрыт]",SmartXCheckout(db).load()?.saleFailure)
            assertEquals(1,terminal.charges)
            assertTrue(db.sales().history().isEmpty())
        } finally {db.close()}
    }

    @Test fun cashTerminalDefaultFollowsSavedIntervalAndBaseline() {
        val target = Terminal().target
        val cash = setOf(SmartXIntegration.CASH)
        val third = SmartXConfiguration(target, cash, cashSendEvery = 3, cashSendBaseline = 10)
        val restored = SmartXConfiguration.fromJson(third.json())
        assertFalse(restored.sendNextCashSale(11))
        assertTrue(restored.sendNextCashSale(12))
        assertFalse(restored.sendNextCashSale(13))
        assertTrue(restored.sendNextCashSale(15))
        val fifth = restored.copy(cashSendEvery = 5, cashSendBaseline = 16)
        assertFalse(fifth.sendNextCashSale(19))
        assertTrue(fifth.sendNextCashSale(20))
        assertFalse(fifth.copy(integrations = emptySet()).sendNextCashSale(20))
        assertFalse(SmartXConfiguration(target, cash).sendNextCashSale(20))
    }

    @Test fun smartXRestoresLegacyEndpointWithDefaultPort() {
        val legacy = JSONObject("""{"ip":"192.168.10.8","register":"123","serial":"serial"}""")
        assertEquals(37015,SmartXTarget.fromJson(legacy).port)
        val custom = SmartXTarget.fromJson(legacy.put("port",37123))
        assertEquals(37123,custom.port)
        assertEquals(custom,SmartXTarget.fromJson(custom.json()))
    }

    @Test fun smartXUsesStableNumericCodesForProductsAndDelivery(): Unit=runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        try {
            seed(db)
            val first = WorkspaceRepository(db).snapshot().cart.lines.single()
            val second = first.copy(id = "line-2", productId = "other", name = "Кофе")
            val cart = CurrentCart(lines = listOf(first, second))
            val quote = SaleMoney.quote(
                cart.lines.map { SaleLineInput(it.id, it.unitPrice, it.quantity) },
                "delivery",
                DeliveryCharge("delivery", "Доставка", 300, 1)
            )
            val card = SmartXProtocol.sale("card-attempt", cart, quote)
            val cash = SmartXProtocol.sale("cash-attempt", cart, quote, "cash", 1000)
            val items = card.getJSONArray("itemList")
            val cashItems = cash.getJSONArray("itemList")
            assertEquals(3, items.length())
            val codes = (0 until items.length()).map { index ->
                items.getJSONObject(index).getString("codeNumber").also { code ->
                    assertTrue(code.matches(Regex("[0-9]{1,13}")))
                    assertEquals(code, cashItems.getJSONObject(index).getString("codeNumber"))
                }
            }
            assertEquals(3, codes.toSet().size)
            assertEquals("0", items.getJSONObject(0).getString("typeCode"))
            assertEquals("3", items.getJSONObject(2).getString("typeCode"))
            assertEquals("3.00", items.getJSONObject(2).getString("price"))
            assertEquals("7.00", card.getString("cashless"))
            assertEquals("10.00", cash.getString("cash"))
        } finally { db.close() }
    }

    @Test fun smartXExplainsDifferentScreenRefusalsWithoutBlockingTheOrder(): Unit=runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        try {
            val saved = seed(db, PaymentInput("card", 200))
            val terminal = Terminal()
            val payments = SmartXPayments(db, terminal)
            for ((code, reason) in listOf(494 to "экран заблокирован", 495 to "не на переднем плане")) {
                terminal.saleResponse = {
                    SmartXProtocol.saleResult(400, JSONObject().put("type", "SALE").put("resultCode", code),
                        terminal.target.register, 200)
                }
                try {
                    payments.start(saved, terminal.target)
                    fail("Expected refusal from F20")
                } catch (e: CatalogFailure) {
                    assertTrue(e.message.orEmpty().contains("SALE · $code"))
                    assertTrue(e.message.orEmpty().contains(reason))
                }
                assertNull(SmartXCheckout(db).load())
                assertEquals(saved, CheckoutRepository(db).load())
                assertTrue(db.sales().history().isEmpty())
                assertEquals("10", db.catalog().balance("p")!!.quantity)
            }
            assertEquals(2, terminal.charges)
            assertEquals(0, terminal.checks)
        } finally { db.close() }
    }

    @Test fun smartXPreviewNeverCreatesAnAttemptAndApprovedJsonMatchesTheSale(): Unit=runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        try {
            val saved = seed(db, PaymentInput("card", 200))
            val terminal = Terminal()
            val repo = SaleRepository(db)
            val preview = repo.prepareSmartX(saved, terminal.target, previewOnly = true).second
            assertNull(SmartXCheckout(db).load())
            assertEquals(0, terminal.charges)
            reject { repo.prepareSmartX(saved, terminal.target,
                expectedRequest = JSONObject(preview.toString()).put("cashless", "0.01").toString()) }
            assertNull(SmartXCheckout(db).load())
            val admin = com.mendelev.mpos.core.access.Administration.session
            val permit = com.mendelev.mpos.core.access.AdminAuthorization(admin, admin.state.value.generation)
            SmartXPayments(db, terminal).start(saved, terminal.target, preview.toString(), permit)
            assertEquals(preview.toString(), terminal.salePayload)
            assertEquals(1, terminal.charges)
        } finally { db.close() }
    }

    @Test fun smartXDiagnosticMasksPaymentSecretsAndKeepsTheResponseStatus() {
        val response = JSONObject("""{"type":"SALE","resultCode":399,"messageDetail":"Ошибка 4111 1111 1111 1111","token":"secret","payments":[{"type":"Cashless","sum":"1.00","pan":"4111111111111111"}]}""")
        val view = JSONObject(smartXDiagnosticResponse(response))
        assertEquals(399, view.getInt("resultCode"))
        assertEquals("Ошибка [номер скрыт]", view.getString("messageDetail"))
        assertEquals("[скрыто]", view.getString("token"))
        assertEquals("1.00", view.getJSONArray("payments").getJSONObject(0).getString("sum"))
        assertEquals("[скрыто]", view.getJSONArray("payments").getJSONObject(0).getString("pan"))
    }

    @Test fun smartXResponseRequiresMatchingAmountMethodAndFiscalDocument() {
        val sale=JSONObject("""{"resultCode":200,"type":"SALE","registerNumberSKO":"123","uid":"fiscal","numberCheck":"78","total":"2.00","payments":[{"type":"Cashless","sum":"2.00"}]}""")
        assertTrue(SmartXProtocol.saleResult(200,sale,"123",200) is SmartXResult.Confirmed)
        assertTrue((SmartXProtocol.saleResult(200,sale,"123",201) as SmartXResult.Unknown).hasPaymentEvidence)
        assertTrue(SmartXProtocol.saleResult(200,sale,"456",200) is SmartXResult.Unknown)
        val cash = JSONObject(sale.toString())
        cash.getJSONArray("payments").getJSONObject(0).put("type","Cash").put("sum","5.00")
        assertTrue(SmartXProtocol.saleResult(200,cash,"123",200,"cash",500) is SmartXResult.Confirmed)
        assertTrue(SmartXProtocol.saleResult(200,cash,"123",200,"cash",400) is SmartXResult.Unknown)
        assertTrue(SmartXProtocol.saleResult(200,cash,"123",200,"card") is SmartXResult.Unknown)
        sale.put("resultCode",410)
        assertTrue(SmartXProtocol.saleResult(400,sale,"123",200) is SmartXResult.Unknown)
        val status=JSONObject("""{"operationId":"same","operationType":"Sale","isSucceed":true,"uid":"fiscal","header":{"currency":"BYN","chequeNumber":78},"total":"2.00","payments":[{"type":"Cashless","sum":"2.00"}]}""")
        assertTrue(SmartXProtocol.statusResult(200,status,"same",200) is SmartXResult.Confirmed)
        assertTrue(SmartXProtocol.statusResult(200,status,"other",200) is SmartXResult.Unknown)
        status.getJSONArray("payments").getJSONObject(0).put("type","Cash")
        assertTrue((SmartXProtocol.statusResult(200,status,"same",200) as SmartXResult.Unknown).hasPaymentEvidence)
        status.put("payments", org.json.JSONArray().put("Cash"))
        assertTrue(SmartXProtocol.statusResult(200,status,"same",200,"cash") is SmartXResult.Confirmed)
        assertTrue(SmartXProtocol.statusResult(200,status,"same",200) is SmartXResult.Unknown)
        status.put("payments", org.json.JSONArray().put("Cashless"))
        assertTrue(SmartXProtocol.statusResult(200,status,"same",200) is SmartXResult.Confirmed)
        assertTrue(SmartXProtocol.statusResult(200,status,"same",201) is SmartXResult.Unknown)
        assertTrue(SmartXProtocol.statusResult(200,status,"wrong",200) is SmartXResult.Unknown)
        status.put("resultCode", 399)
        assertTrue(SmartXProtocol.statusResult(200,status,"same",200) is SmartXResult.Unknown)
        status.put("resultCode",200).put("isSucceed",false).remove("uid")
        status.getJSONObject("header").remove("chequeNumber")
        status.put("payments", org.json.JSONArray())
        assertTrue(SmartXProtocol.statusResult(200,status,"same",200) is SmartXResult.Rejected)
        assertTrue(SmartXProtocol.statusResult(200,status,"other",200) is SmartXResult.Unknown)
        status.put("uid", "evidence")
        assertTrue(SmartXProtocol.statusResult(200,status,"same",200) is SmartXResult.Unknown)
    }

    @Test fun atomicSaleReplayReopenHistoricalSnapshotAndClosePreview(): Unit=runBlocking {
        val name="sale-${UUID.randomUUID()}.db";fun open()=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build()
        var db=open()
        try {
            val draft=seed(db);val before=ShiftRepository(db).snapshot();val sale=SaleRepository(db)
            val id=sale.commit(draft);assertEquals(id,sale.commit(draft));assertEquals(id,sale.outcome("sale")!!.id)
            assertEquals("9",db.catalog().balance("p")!!.quantity);assertEquals(2,db.catalog().movementCount("p"))
            assertTrue(WorkspaceRepository(db).snapshot().cart.lines.isEmpty());assertNull(CheckoutRepository(db).load())
            val receipt=sale.receipt(id)!!;assertEquals(1L,receipt.first.number);assertEquals(200L,receipt.second.quote.total)
            assertEquals(300L,receipt.second.payment.parts.single().change);assertEquals(mapOf("p" to "1"),receipt.second.consumption)
            val after=ShiftRepository(db).snapshot();assertEquals(200L,after.currentCash)
            reject {ShiftRepository(db).close("stale-close",before.active!!.id,before.revision,ShiftRules.token(before),200,before.ownerId)}
            val product=db.catalog().product("p")!!
            db.catalog().updateProduct(product.copy(name="Новое имя",price="99",cost="8",revision=2))
            assertEquals(receipt,sale.receipt(id));reject {CatalogRepository(db).deleteProduct("p",2,"delete")}
            reject {sale.commit(draft.copy(draft=draft.draft.copy(parts=listOf(PaymentInput("card",200)))))}
            ShiftRepository(db).close("close",after.active!!.id,after.revision,ShiftRules.token(after),190,after.ownerId)
            assertEquals(200L,ShiftRepository(db).snapshot().last!!.expectedCash);assertEquals(-10L,ShiftRepository(db).snapshot().last!!.difference)
            db.close();db=open()
            assertEquals(receipt,SaleRepository(db).receipt(id));assertEquals(id,SaleRepository(db).commit(draft));assertEquals(1,SaleRepository(db).history().size)
            assertEquals(id,SaleRepository(db).unacknowledged())
            SaleRepository(db).acknowledge("another-receipt");assertEquals(id,SaleRepository(db).unacknowledged())
            SaleRepository(db).acknowledge(id);assertNull(SaleRepository(db).unacknowledged())
            assertEquals(id,SaleRepository(db).commit(draft));assertNull(SaleRepository(db).unacknowledged())
        } finally {db.close();context.deleteDatabase(name)}
    }
    @Test fun eachWriteFailureAndSqlRefusalLeaveNoPartialSaleThenConcurrentRetryWritesOnce(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val draft=seed(db);val work=WorkspaceRepository(db).snapshot();val shift=ShiftRepository(db).snapshot();val balance=db.catalog().balance("p")
            // Receipt, cash counter, reference, balance, movement, register, current, checkout, result, audit.
            for(boundary in 1..10) {
                var writes=0
                try {SaleRepository(db,afterWrite={if(++writes==boundary) throw java.io.IOException("write")}).commit(draft);fail()} catch(_:java.io.IOException) {}
                assertEquals(work,WorkspaceRepository(db).snapshot());assertEquals(shift,ShiftRepository(db).snapshot())
                assertEquals(balance,db.catalog().balance("p"));assertEquals(draft,CheckoutRepository(db).load())
                assertNull(db.catalog().result("sale"));assertTrue(db.sales().history().isEmpty());assertEquals(1,db.catalog().movementCount("p"))
                assertEquals(0L, SaleRepository(db).completedCashSales())
            }
            db.openHelper.writableDatabase.execSQL("CREATE TEMP TRIGGER refuse_sale BEFORE INSERT ON receipts BEGIN SELECT RAISE(ABORT, 'injected'); END")
            try {SaleRepository(db).commit(draft);fail()} catch(_:android.database.sqlite.SQLiteException) {}
            assertEquals(work,WorkspaceRepository(db).snapshot());assertNull(db.catalog().result("sale"))
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER refuse_sale")
            val ids=coroutineScope {(1..2).map {async(Dispatchers.IO) {SaleRepository(db).commit(draft)}}.awaitAll()}
            assertEquals(1,ids.distinct().size);assertEquals(1,db.sales().history().size);assertEquals("9",db.catalog().balance("p")!!.quantity)
            assertEquals(1L, SaleRepository(db).completedCashSales())
        } finally {db.close()}
    }
    @Test fun stockChangesAndClosedShiftCannotBeSilentlyPaid(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val draft=seed(db);val balance=db.catalog().balance("p")!!
            db.catalog().updateBalance(balance.copy(quantity="0.0004",revision=2))
            reject {SaleRepository(db).commit(draft)};assertEquals(draft,CheckoutRepository(db).load())
            db.catalog().updateBalance(balance)
            val s=ShiftRepository(db).snapshot();ShiftRepository(db).close("close",s.active!!.id,s.revision,ShiftRules.token(s),0,s.ownerId)
            reject {SaleRepository(db).commit(draft)};assertTrue(db.sales().history().isEmpty())
        } finally {db.close()}
    }
    @Test fun exactRecipeFlagsDeliveryCashAndHistoricalReferences(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val catalog=CatalogRepository(db);catalog.initialize()
            for(id in listOf("tracked","negative","untracked")) catalog.saveProduct(ProductInput(id,null,id,null,"1","3",if(id=="tracked") "0.001" else "0",null,true,"create-$id",
                unit="kg",noStockTracking=id=="untracked",allowNegativeStock=id=="negative"))
            catalog.saveProduct(ProductInput("dish",null,"Блюдо",null,"20","0","0",null,false,"dish",type="composite",
                components=listOf("tracked","negative","untracked").map {IngredientInput(it,"0.0004","kg")}))
            val work=WorkspaceRepository(db);work.initialize();val shifts=ShiftRepository(db);shifts.initializeCashierFixture();val initial=shifts.snapshot();shifts.open("open",0,null,initial.ownerId)
            suspend fun add(key: String) {work.cart(CartAction.Add("dish",1,emptySet(),null,"line-$key"),key,work.snapshot().cart.sessionId)}
            add("parked");val parked=work.snapshot();work.park(parked.cartRevision,parked.cart.sessionId,"Резерв","park")
            add("current");var w=work.snapshot()
            work.cart(CartAction.SetDetails(OrderDetails(type="delivery"),w.cartRevision),"details",w.cart.sessionId)
            w=work.snapshot();val shift=shifts.snapshot()
            val d=CheckoutDraft("recipe-sale",w.cart.sessionId,w.cartRevision,shift.active!!.id,shift.revision,shift.ownerId,
                delivery=DeliveryCharge("courier","Курьер",500,1),parts=listOf(PaymentInput("card",2500)))
            val repo=CheckoutRepository(db);var saved=repo.save(0,d)
            // Card delivery no longer requires cash for an automatic courier payout.
            saved=repo.save(saved.revision,d.copy(parts=listOf(PaymentInput("cash",1000,1500),PaymentInput("card",1500))))
            val baseline=db.catalog().balance("tracked")!!
            db.catalog().updateBalance(baseline.copy(quantity="0.0007",revision=baseline.revision+1))
            reject {SaleRepository(db).commit(saved)} // 0.0004 current + 0.0004 parked.
            db.catalog().updateBalance(baseline)
            val id=SaleRepository(db).commit(saved);val receipt=SaleRepository(db).receipt(id)!!.second
            assertEquals(mapOf("tracked" to "0.0004","negative" to "0.0004"),receipt.consumption)
            assertEquals("0.0006",db.catalog().balance("tracked")!!.quantity)
            assertEquals("-0.0004",db.catalog().balance("negative")!!.quantity)
            assertEquals("0",db.catalog().balance("untracked")!!.quantity)
            assertEquals(1000L,shifts.snapshot().currentCash);assertEquals(0L,receipt.payment.deliveryCashOut)
            assertEquals(1,work.snapshot().parked.size)
            // Even the composite and untracked ingredients have historical FK references.
            assertEquals(1,db.sales().productUses("dish"));assertEquals(1,db.sales().productUses("untracked"))
            reject {catalog.deleteProduct("dish",1,"delete-dish")}
        } finally {db.close()}
    }
    @Test fun saleCloseRaceHasOneWinnerAndInstallationBlocksSale(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val draft=seed(db);val state=ShiftRepository(db).snapshot()
            InstallationGate.prepare("sale-test") {Unit}
            try {SaleRepository(db).commit(draft);fail()} catch(_:IllegalStateException) {} finally {InstallationGate.release("sale-test")}
            assertTrue(db.sales().history().isEmpty());assertEquals(draft,CheckoutRepository(db).load())
            val results=coroutineScope {listOf(
                async(Dispatchers.IO) {runCatching {SaleRepository(db).commit(draft)}},
                async(Dispatchers.IO) {runCatching {ShiftRepository(db).close("close",state.active!!.id,state.revision,ShiftRules.token(state),0,state.ownerId)}}
            ).awaitAll()}
            assertEquals(1,results.count {it.isSuccess})
            val after=ShiftRepository(db).snapshot();assertEquals(state.revision+1,after.revision)
            if(results[0].isSuccess) {
                assertNotNull(after.active);assertEquals(200L,after.currentCash);assertEquals("9",db.catalog().balance("p")!!.quantity)
            } else {
                assertNull(after.active);assertTrue(db.sales().history().isEmpty());assertEquals("10",db.catalog().balance("p")!!.quantity)
            }
        } finally {db.close()}
    }
    @Test fun migrationSixToSevenPreservesShiftDraftAndExactStock(): Unit=runBlocking {
        val name="sale-migration-${UUID.randomUUID()}.db"
        val schema=InstrumentationRegistry.getInstrumentation().context.assets.open("com.mendelev.mpos.data.local.CatalogDatabase/6.json").bufferedReader().use {JSONObject(it.readText()).getJSONObject("database")}
        val old=context.openOrCreateDatabase(name,Context.MODE_PRIVATE,null)
        try {
            val es=schema.getJSONArray("entities")
            for(i in 0 until es.length()) {val e=es.getJSONObject(i);val table=e.getString("tableName");old.execSQL(e.getString("createSql").replace("\${TABLE_NAME}",table));e.optJSONArray("indices")?.let {ix->for(k in 0 until ix.length()) old.execSQL(ix.getJSONObject(k).getString("createSql").replace("\${TABLE_NAME}",table))}}
            val setup=schema.getJSONArray("setupQueries");for(i in 0 until setup.length()) old.execSQL(setup.getString(i))
            old.execSQL("INSERT INTO app_config VALUES(1,'r','owner','BYN')")
            old.execSQL("INSERT INTO products(id,name,searchKey,price,cost,revision,currency,unit,type) VALUES('p','Чай','чай','2','1',1,'BYN','piece','simple')")
            old.execSQL("INSERT INTO stock_balances VALUES('p','0.0004',8)")
            old.execSQL("INSERT INTO shifts VALUES('s','r','owner','Владелец',1,'UTC',14000,NULL,NULL,NULL,NULL,NULL,1)")
            old.execSQL("INSERT INTO shift_register VALUES(1,9,'s')")
            old.execSQL("INSERT INTO workspace_documents VALUES('checkout',3,'{\"version\":1,\"discarded\":true}')");old.version=6
        } finally {old.close()}
        val db=Room.databaseBuilder(context,CatalogDatabase::class.java,name).addMigrations(CatalogDatabase.MIGRATION_6_7,CatalogDatabase.MIGRATION_7_8,CatalogDatabase.MIGRATION_8_9,CatalogDatabase.MIGRATION_9_10).build()
        try {
            assertEquals("0.0004",db.catalog().balance("p")!!.quantity);assertEquals(14000L,ShiftRepository(db).snapshot().currentCash)
            assertEquals(3L,CheckoutRepository(db).revision());assertNull(CheckoutRepository(db).load());assertTrue(db.sales().history().isEmpty())
        } finally {db.close();context.deleteDatabase(name)}
    }
}

package com.mendelev.mpos

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.shift.ShiftRules
import com.mendelev.mpos.smartx.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class SmartXRegisterTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private class Terminal : SmartXRegisterTerminal {
        val target = SmartXTarget("192.168.10.8","123","serial",37123)
        val sent = mutableListOf<RegisterKind>()
        val printRequests = mutableListOf<Boolean>()
        var queries = 0
        var opened = false
        var terminalCash: Long? = 0
        var foreignCash: Map<String, Long?> = emptyMap()
        var onSend: suspend (RegisterAttempt)->SmartXResult = { confirm(it) }

        override suspend fun info(ip: String, port: Int): SmartXInfo {
            assertEquals(target.ip,ip)
            assertEquals(target.port,port)
            return SmartXInfo(target, opened, true, cashInShift = terminalCash, foreignCashInShift = foreignCash)
        }

        override suspend fun submit(attempt: RegisterAttempt, printCheque: Boolean): SmartXResult {
            assertEquals("Администратор",SmartXRegisterHttp.requestBody(attempt, printCheque).getString("cashier"))
            sent += attempt.command.kind
            printRequests += printCheque
            return onSend(attempt)
        }

        override suspend fun status(attempt: RegisterAttempt): SmartXResult {
            queries++
            return confirm(attempt)
        }

        fun confirm(attempt: RegisterAttempt) = SmartXResult.Confirmed(SmartXEvidence("proof-${attempt.operation}","13",null))
    }

    private suspend fun rejects(block: suspend ()->Unit) {
        try { block(); fail("Expected refusal") } catch (_: CatalogFailure) {}
    }

    @Test fun terminalOnlyMovementsKeepLocalCashUnchangedAfterRecovery(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val shifts = ShiftRepository(db)
            shifts.initializeCashierFixture()
            val local = shifts.snapshot()
            val shiftId = shifts.open("open",local.revision,null,local.ownerId)
            val state = shifts.snapshot()
            val cash = ShiftCashRepository(db)
            val terminal = Terminal().apply { opened = true; terminalCash = 5000 }
            val register = SmartXRegister(db,shifts,cash,terminal)
            val deposit = RegisterCommand(RegisterKind.DEPOSIT,"deposit",state.revision,shiftId,state.ownerId,1000,terminalOnly=true)
            val withdrawal = deposit.copy(kind=RegisterKind.WITHDRAW,id="withdraw",amount=2000)
            rejects { register.start(withdrawal.copy(amount=5500),terminal.target) }
            assertTrue(terminal.sent.isEmpty())
            register.start(deposit,terminal.target)
            terminal.onSend = { throw java.net.SocketTimeoutException() }
            rejects { register.start(withdrawal,terminal.target) }
            assertEquals(withdrawal,SmartXRegisterStore(db).load()?.command)
            assertEquals(withdrawal,SmartXRegister(db,shifts,cash,terminal).resume())
            assertEquals(listOf(RegisterKind.DEPOSIT,RegisterKind.WITHDRAW),terminal.sent)
            assertEquals(state,shifts.snapshot())
            assertTrue(cash.history(shiftId).isEmpty())
            assertNull(SmartXRegisterStore(db).load())
        } finally { db.close() }
    }

    @Test fun closeWithdrawsTerminalBalanceWithoutPostingALocalCashMovement(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        try {
            val shifts = ShiftRepository(db)
            shifts.initializeCashierFixture()
            val initial = shifts.snapshot()
            val shift = shifts.open("open", initial.revision, null, initial.ownerId)
            val active = shifts.snapshot()
            val cash = ShiftCashRepository(db)
            val terminal = Terminal().apply { opened = true; terminalCash = 12302; foreignCash = mapOf("EUR" to 250L) }
            val close = RegisterCommand(RegisterKind.CLOSE, "close", active.revision, shift, active.ownerId,
                690, ShiftRules.token(active))
            terminal.onSend = { attempt ->
                val body = SmartXRegisterHttp.requestBody(attempt)
                assertEquals("Администратор", body.getString("cashier"))
                if (attempt.command.kind == RegisterKind.WITHDRAW) {
                    if (body.getString("currency") == "BYN") {
                        assertEquals("123.02", body.getString("sum"))
                        terminal.terminalCash = 0
                    } else {
                        assertEquals("EUR", body.getString("currency"))
                        assertEquals("2.50", body.getString("sum"))
                        terminal.foreignCash = emptyMap()
                    }
                } else {
                    assertEquals(RegisterKind.CLOSE, attempt.command.kind)
                    assertFalse(body.has("sum"))
                    assertTrue(body.getBoolean("printCheque"))
                }
                terminal.confirm(attempt)
            }
            val register = SmartXRegister(db, shifts, cash, terminal)
            rejects { register.start(close, terminal.target) }
            val preview = register.previewClose(terminal.target)
            assertEquals(mapOf("BYN" to 12302L, "EUR" to 250L), preview.cashByCurrency)
            assertTrue(terminal.sent.isEmpty())
            terminal.terminalCash = 12400
            rejects { register.start(close, terminal.target, preview) }
            assertTrue(terminal.sent.isEmpty())
            terminal.terminalCash = 12302
            register.start(close, terminal.target, preview)
            assertEquals(listOf(RegisterKind.WITHDRAW, RegisterKind.WITHDRAW, RegisterKind.CLOSE), terminal.sent)
            assertEquals(listOf(false, false, true), terminal.printRequests)
            assertEquals(690L, shifts.snapshot().last?.countedCash)
            assertTrue(cash.history(shift).isEmpty())
        } finally { db.close() }
    }

    @Test fun closeRecoversTheWithdrawalWithoutSendingItTwice(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        try {
            val shifts = ShiftRepository(db)
            shifts.initializeCashierFixture()
            val initial = shifts.snapshot()
            val shift = shifts.open("open", initial.revision, null, initial.ownerId)
            val active = shifts.snapshot()
            val cash = ShiftCashRepository(db)
            val terminal = Terminal().apply { opened = true }
            val close = RegisterCommand(RegisterKind.CLOSE, "close", active.revision, shift, active.ownerId,
                0, ShiftRules.token(active))
            val register = SmartXRegister(db, shifts, cash, terminal)
            terminal.terminalCash = null
            rejects { register.start(close, terminal.target) }
            assertTrue(terminal.sent.isEmpty())
            terminal.terminalCash = 5000
            terminal.onSend = { throw java.net.SocketTimeoutException() }
            rejects { register.start(close, terminal.target, register.previewClose(terminal.target)) }
            assertEquals(mapOf("BYN" to 5000L), SmartXRegisterStore(db).load()?.withdrawalsBeforeClose)
            assertNotNull(shifts.snapshot().active)

            val restored = SmartXRegister(db, shifts, cash, terminal)
            terminal.terminalCash = null
            rejects { restored.resume() }
            assertTrue(SmartXRegisterStore(db).load()!!.readyToClose)
            terminal.terminalCash = 0
            terminal.onSend = { terminal.confirm(it) }
            assertEquals(close, restored.resume())
            assertEquals(listOf(RegisterKind.WITHDRAW, RegisterKind.CLOSE), terminal.sent)
            assertEquals(1, terminal.queries)
            assertNull(shifts.snapshot().active)
            assertTrue(cash.history(shift).isEmpty())
        } finally { db.close() }
    }

    @Test fun nonzeroBalanceAfterWithdrawalNeverSendsCloseShift(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        try {
            val shifts = ShiftRepository(db)
            shifts.initializeCashierFixture()
            val initial = shifts.snapshot()
            val shift = shifts.open("open", initial.revision, null, initial.ownerId)
            val active = shifts.snapshot()
            val terminal = Terminal().apply { opened = true; terminalCash = 300 }
            terminal.onSend = { attempt ->
                terminal.terminalCash = 100
                terminal.confirm(attempt)
            }
            val register = SmartXRegister(db, shifts, ShiftCashRepository(db), terminal)
            val close = RegisterCommand(RegisterKind.CLOSE, "close", active.revision, shift, active.ownerId,
                0, ShiftRules.token(active))
            rejects { register.start(close, terminal.target, register.previewClose(terminal.target)) }
            assertEquals(listOf(RegisterKind.WITHDRAW), terminal.sent)
            assertNotNull(shifts.snapshot().active)
            assertNull(SmartXRegisterStore(db).load())
        } finally { db.close() }
    }

    @Test fun shiftAndBothCashMovementsAreOnlyPostedAfterTerminalConfirmation(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val shifts = ShiftRepository(db)
            val cash = ShiftCashRepository(db)
            val terminal = Terminal()
            val register = SmartXRegister(db,shifts,cash,terminal)
            shifts.initializeCashierFixture()
            val initial = shifts.snapshot()
            terminal.onSend = { attempt ->
                assertEquals(attempt,SmartXRegisterStore(db).load())
                assertEquals(initial,shifts.snapshot())
                terminal.confirm(attempt)
            }
            val shift = register.start(RegisterCommand(RegisterKind.OPEN,"open-f20",initial.revision,null,initial.ownerId),terminal.target)
            terminal.opened = true
            val opened = shifts.snapshot()
            assertEquals(shift,opened.active?.id)
            assertEquals(initial.ownerId,opened.active?.actorId)
            terminal.onSend = { attempt ->
                assertEquals(attempt.command.revision,shifts.snapshot().revision)
                terminal.confirm(attempt)
            }
            register.start(RegisterCommand(RegisterKind.DEPOSIT,"deposit-f20",opened.revision,shift,opened.ownerId,1000),terminal.target)
            val deposited = shifts.snapshot()
            assertEquals(1000L,deposited.currentCash)
            register.start(RegisterCommand(RegisterKind.WITHDRAW,"withdraw-f20",deposited.revision,shift,deposited.ownerId,300),terminal.target)
            val withdrawing = shifts.snapshot()
            assertEquals(700L,withdrawing.currentCash)
            register.start(RegisterCommand(RegisterKind.CLOSE,"close-f20",withdrawing.revision,shift,withdrawing.ownerId,
                690,ShiftRules.token(withdrawing)),terminal.target)
            assertNull(shifts.snapshot().active)
            assertEquals(690L,shifts.snapshot().last?.countedCash)
            assertEquals(listOf(RegisterKind.OPEN,RegisterKind.DEPOSIT,RegisterKind.WITHDRAW,RegisterKind.CLOSE),terminal.sent)
            assertEquals(setOf("deposit","withdrawal"),cash.history(shift).map {it.command.type}.toSet())
            assertNull(SmartXRegisterStore(db).load())
        } finally { db.close() }
    }

    @Test fun lostResponseReopensAndRecoversTheSameCashMovementWithoutReissuingIt(): Unit = runBlocking {
        val name = "register-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context,CatalogDatabase::class.java,name).build()
        var db = open()
        val terminal = Terminal()
        try {
            val shifts = ShiftRepository(db)
            shifts.initializeCashierFixture()
            val initial = shifts.snapshot()
            val shift = shifts.open("local-open",initial.revision,null,initial.ownerId)
            val opened = shifts.snapshot()
            val command = RegisterCommand(RegisterKind.DEPOSIT,"lost",opened.revision,shift,opened.ownerId,567)
            terminal.opened = true
            terminal.onSend = { throw java.net.SocketTimeoutException() }
            rejects { SmartXRegister(db,shifts,ShiftCashRepository(db),terminal).start(command,terminal.target) }
            db.close(); db=open()
            val recoveredShifts = ShiftRepository(db)
            val recoveredCash = ShiftCashRepository(db)
            assertEquals(0L,recoveredShifts.snapshot().currentCash)
            rejects { recoveredCash.commit(command.cashCommand().copy(commandId="duplicate")) }
            rejects { recoveredShifts.close("close",shift,opened.revision,ShiftRules.token(opened),0,opened.ownerId) }
            assertEquals(command,SmartXRegister(db,recoveredShifts,recoveredCash,terminal).resume())
            assertEquals(567L,recoveredShifts.snapshot().currentCash)
            assertEquals(1,recoveredCash.history(shift).size)
            assertEquals(1,terminal.sent.size)
            assertEquals(1,terminal.queries)
        } finally { db.close(); context.deleteDatabase(name) }
    }

    @Test fun recordedConfirmationSurvivesFailedLocalWriteAndDoesNotQueryOrSendAgain(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val shifts = ShiftRepository(db)
            shifts.initializeCashierFixture()
            val initial = shifts.snapshot()
            val shift = shifts.open("local-open",initial.revision,null,initial.ownerId)
            val opened = shifts.snapshot()
            val terminal = Terminal().apply {this.opened=true}
            val command = RegisterCommand(RegisterKind.DEPOSIT,"failed-write",opened.revision,shift,opened.ownerId,567)
            val fault = ShiftCashRepository(db,afterWrite={throw java.io.IOException("test")})
            try {
                SmartXRegister(db,shifts,fault,terminal).start(command,terminal.target)
                fail("Expected write failure")
            } catch (_: java.io.IOException) {}
            assertNotNull(SmartXRegisterStore(db).load()?.confirmation)
            assertEquals(0L,shifts.snapshot().currentCash)
            SmartXRegister(db,shifts,ShiftCashRepository(db),terminal).resume()
            assertEquals(567L,shifts.snapshot().currentCash)
            assertEquals(1,terminal.sent.size)
            assertEquals(0,terminal.queries)
        } finally { db.close() }
    }

    @Test fun confirmedTerminalReportSurvivesFailedLocalCloseAndKeepsItsOwnFigures(): Unit = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        val destination="a".repeat(64)
        val terminal=Terminal().apply {opened=true}
        try {
            val shifts=ShiftRepository(db,terminalReportDestination={destination})
            shifts.initializeCashierFixture()
            val initial=shifts.snapshot()
            val shift=shifts.open("local-open",initial.revision,null,initial.ownerId)
            val state=shifts.snapshot()
            val close=RegisterCommand(RegisterKind.CLOSE,"z-close",state.revision,shift,state.ownerId,0,ShiftRules.token(state))
            val response=JSONObject("""{"type":"Z_REPORT","resultCode":200,"registerNumberSKO":"123","numberCheck":"572","uid":"fiscal-uid","dateOpenShift":"2026-12-08T09:58:35+03:00","dateCloseShift":"2026-12-08T23:06:43+03:00","amountCurrency":"1","amountOfSale":"17","sumSalePerShift":"341.00","sumSaleCashPerShift":"32","sumSaleCardPerShift":"309","amountDepositPerShift":"1","sumDepositPerShift":"50","numberFirstCheck":"21730","numberLastCheck":"21746","amountDocument":"17"}""")
            terminal.onSend={attempt->
                assertEquals(SmartXResult.Unknown(200),SmartXRegisterHttp.response(attempt,200,
                    JSONObject(response.toString()).put("registerNumberSKO","other")))
                SmartXRegisterHttp.response(attempt,200,response)
            }
            val failing=ShiftRepository(db,afterWrite={throw java.io.IOException("local write")},terminalReportDestination={destination})
            try {
                SmartXRegister(db,failing,ShiftCashRepository(db),terminal).start(close,terminal.target)
                fail("Expected close write failure")
            } catch(_:java.io.IOException) {}
            val store=SmartXZReportStore(db)
            assertNotNull(SmartXRegisterStore(db).load()?.zReport)
            assertNotNull(shifts.snapshot().active)
            assertNull(store.find(shift))
            assertEquals(close,SmartXRegister(db,shifts,ShiftCashRepository(db),terminal).resume())
            assertNull(shifts.snapshot().active)
            assertEquals(1,terminal.sent.size)
            assertEquals(0,terminal.queries)
            val report=store.find(shift)!!
            val rows=com.mendelev.mpos.telegram.SmartXZReceipt.rows(report)
            assertEquals("341.00",rows.single {it.label=="Итог сменных продаж"}.value)
            assertEquals("309.00",rows.single {it.label.trim()=="Банковской картой"}.value)
            assertTrue(rows.any {it.label=="№ смены 572"})
            assertEquals(listOf(shift),store.pending(destination))
            assertTrue(store.pending("b".repeat(64)).isEmpty())
            val image=com.mendelev.mpos.telegram.SmartXZReceipt.message(report).attachment!!.bytes
            val bitmap=android.graphics.BitmapFactory.decodeByteArray(image,0,image.size)
            assertEquals(720,bitmap.width)
            assertTrue(bitmap.height>600)
            bitmap.recycle()
            store.sent(shift,destination)
            assertTrue(store.pending(destination).isEmpty())
            assertNotNull(store.find(shift))
        } finally {db.close()}
    }

    @Test fun groupDeliveryRetriesOnlyTheMissingImage() : Unit=runBlocking {
        val states=mutableMapOf<String,String>()
        val journal=object : com.mendelev.mpos.telegram.TelegramDeliveryJournal {
            override fun state(key: String) = states[key]
            override fun put(key: String,state: String) {states[key]=state}
        }
        var now=1000L
        val delivered=mutableListOf<com.mendelev.mpos.telegram.TelegramMessage>()
        var firstZ=true
        val transport=com.mendelev.mpos.telegram.TelegramTransport {settings,message->
            assertEquals("-123",settings.chatId)
            if(message.text=="terminal" && firstZ) {
                firstZ=false
                throw com.mendelev.mpos.telegram.TelegramFailure("retry",definite=true,retryAfterSeconds=1)
            }
            delivered+=message
        }
        val group=com.mendelev.mpos.telegram.ClosedShiftGroupDelivery(
            journal,com.mendelev.mpos.telegram.TelegramDelivery(journal,transport,now={now}))
        val settings=com.mendelev.mpos.telegram.TelegramSettings(chatId="-123")
        suspend fun send()=group.send("shift","work-group",settings,{},
            {com.mendelev.mpos.telegram.TelegramMessage("tablet")},
            {com.mendelev.mpos.telegram.TelegramMessage("terminal")})
        states["shift:closed:shift:work-group"] = "sent"
        assertEquals(listOf(true,false),send().map {it.sent})
        now+=1001
        assertTrue(send().all {it.sent})
        assertTrue(send().all {it.skipped})
        assertEquals(listOf("terminal"),delivered.map { it.text })

        val tablet = com.mendelev.mpos.telegram.TelegramAttachment("tablet.png", "image/png", byteArrayOf(1))
        val terminal = com.mendelev.mpos.telegram.TelegramAttachment("terminal.png", "image/png", byteArrayOf(2))
        val summary = { com.mendelev.mpos.telegram.TelegramMessage("tablet caption", tablet) }
        suspend fun album() = group.send("new", "work-group", settings, {}, summary,
            { com.mendelev.mpos.telegram.TelegramMessage("terminal caption", terminal) })
        assertTrue(album().single().sent)
        assertTrue(album().single().skipped)
        group.send("new", "work-group", settings, {}, summary)
        assertEquals(2, delivered.size)
        assertEquals("tablet caption", delivered.last().text)
        assertEquals(listOf(tablet, terminal), delivered.last().album)

        group.send("tablet-only", "work-group", settings, {}, summary)
        assertEquals(tablet, delivered.last().attachment)
        assertEquals(3, delivered.size)
    }

    @Test fun openingTraceRecordsCommandsAndMasksSecretsUntilSessionEnds() {
        var active = true
        val exchanges = mutableListOf<SmartXOpenExchange>()
        val trace = SmartXOpenTrace({ active }) { entry, complete ->
            if (complete) exchanges[exchanges.lastIndex] = entry else exchanges += entry
        }
        val info = trace.begin("OTHER_INFO", JSONObject())!!
        trace.finish(info, 400, JSONObject().put("resultCode", 401))
        val auth = trace.begin("AUTH", JSONObject().put("pin", "1234"))!!
        trace.finish(auth, 200, JSONObject().put("token", "do-not-show"))
        val open = trace.begin("OPEN_SHIFT", JSONObject())!!
        trace.finish(open, 400, JSONObject().put("resultCode", 494).put("messageDetail", "Экран заблокирован"))
        assertEquals(listOf("OTHER_INFO", "AUTH", "OPEN_SHIFT"), exchanges.map { it.operation })
        assertEquals(listOf(400, 200, 400), exchanges.map { it.http })
        assertFalse(exchanges[1].request.contains("1234"))
        assertFalse(exchanges[1].response!!.contains("do-not-show"))
        assertEquals(494, JSONObject(exchanges.last().response!!).getInt("resultCode"))
        assertNull(trace.begin("SALE", JSONObject()))
        active = false
        trace.finish(open, 200, JSONObject().put("resultCode", 200))
        assertEquals(400, exchanges.last().http)
        assertNull(trace.begin("OPEN_SHIFT", JSONObject()))
    }

    @Test fun existingBindingKeepsOnlyCardEnabledAndEachNewChoiceRoundTrips() {
        val legacy = JSONObject("""{"ip":"192.168.10.8","register":"123","serial":"serial"}""")
        val old = SmartXConfiguration.fromJson(legacy)
        assertEquals(setOf(SmartXIntegration.CARD),old.integrations)
        assertEquals(37015,old.target.port)
        val config = old.copy(integrations=setOf(SmartXIntegration.CASH,SmartXIntegration.OPEN))
        assertEquals(config,SmartXConfiguration.fromJson(config.json()))
        assertEquals(config.copy(integrations=config.integrations+SmartXIntegration.MOVEMENTS),
            SmartXConfiguration.fromJson(config.json().put("integrations",org.json.JSONArray(listOf("CASH","OPEN","MOVEMENTS")))))
        val noOperations = config.copy(integrations=emptySet())
        assertEquals(noOperations,SmartXConfiguration.fromJson(noOperations.json()))
    }
}

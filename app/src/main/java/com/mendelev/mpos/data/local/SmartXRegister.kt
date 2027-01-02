package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.shift.ShiftCashCommand
import com.mendelev.mpos.smartx.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.math.BigDecimal
import java.util.UUID

internal enum class RegisterKind(val wire: String, val label: String, val statusType: String? = null) {
    OPEN("OPEN_SHIFT", "Открытие смены"),
    CLOSE("CLOSE_SHIFT", "Закрытие смены"),
    DEPOSIT("DEPOSIT", "Внесение наличных", "Deposit"),
    WITHDRAW("WITHDRAW", "Изъятие наличных", "Withdraw")
}

internal data class RegisterCommand(
    val kind: RegisterKind, val id: String, val revision: Long, val shift: String?, val actor: String,
    val amount: Long = 0, val token: String = "", val note: String = "", val currency: String = "BYN",
    val terminalOnly: Boolean = false
) {
    fun cashCommand() = ShiftCashCommand(id, checkNotNull(shift), revision, actor,
        if (kind == RegisterKind.DEPOSIT) "deposit" else "withdrawal", amount, note)

    fun json() = JSONObject().put("kind", kind.name).put("id", id).put("revision", revision)
        .put("shift", shift).put("actor", actor).put("amount", amount).put("token", token).put("note", note).put("currency", currency)
        .put("terminalOnly", terminalOnly)

    companion object {
        fun fromJson(j: JSONObject) = RegisterCommand(RegisterKind.valueOf(j.getString("kind")), j.getString("id"),
            j.getLong("revision"), j.optString("shift").takeIf { it.isNotBlank() }, j.getString("actor"),
            j.getLong("amount"), j.getString("token"), j.getString("note"), j.optString("currency", "BYN"),
            j.optBoolean("terminalOnly"))
    }
}

internal data class RegisterAttempt(
    val operation: String, val command: RegisterCommand, val target: SmartXTarget,
    val previousClose: String?, val previousOpen: String?, val confirmation: String? = null,
    val terminalShiftNumber: Long? = null, val zReport: String? = null,
    val withdrawalsBeforeClose: Map<String, Long> = emptyMap(),
    val nextWithdrawalReady: Boolean = false, val readyToClose: Boolean = false
) {
    fun json(): JSONObject = JSONObject().put("operation", operation).put("command", command.json())
        .put("target", target.json()).put("previousClose", previousClose).put("previousOpen", previousOpen)
        .put("confirmation", confirmation).put("terminalShiftNumber", terminalShiftNumber).put("zReport", zReport)
        .put("withdrawalsBeforeClose", JSONObject(withdrawalsBeforeClose))
        .put("nextWithdrawalReady", nextWithdrawalReady).put("readyToClose", readyToClose)

    fun terminalWithdrawal(): RegisterAttempt {
        val currency = withdrawalsBeforeClose.keys.min()
        val amount = withdrawalsBeforeClose.getValue(currency)
        return copy(command = command.copy(kind = RegisterKind.WITHDRAW, amount = amount, token = "", currency = currency),
            withdrawalsBeforeClose = emptyMap(), nextWithdrawalReady = false)
    }

    companion object {
        fun fromJson(j: JSONObject) = RegisterAttempt(j.getString("operation"), RegisterCommand.fromJson(j.getJSONObject("command")),
            SmartXTarget.fromJson(j.getJSONObject("target")), j.optString("previousClose").takeIf { it.isNotBlank() },
            j.optString("previousOpen").takeIf { it.isNotBlank() }, j.optString("confirmation").takeIf { it.isNotBlank() },
            j.optLong("terminalShiftNumber").takeIf { it > 0 }, j.optString("zReport").takeIf { it.isNotBlank() },
            j.optJSONObject("withdrawalsBeforeClose")?.let { amounts ->
                amounts.keys().asSequence().associateWith { amounts.getLong(it) }
            }.orEmpty(), j.optBoolean("nextWithdrawalReady"), j.optBoolean("readyToClose"))
    }
}

internal class SmartXRegisterStore(private val db: CatalogDatabase) {
    companion object { const val KEY = "smartx-register-pending" }
    suspend fun load(): RegisterAttempt? = db.workspace().document(KEY)?.let { RegisterAttempt.fromJson(JSONObject(it.payload)) }

    suspend fun requireNone(pendingRefund: String? = null) {
        check(db.inTransaction())
        SmartXRefundStore(db).requireNone(pendingRefund)
        if (load() != null) throw CatalogFailure("smartx", "Проверьте незавершённую операцию iKassa в кассовой смене")
    }

    suspend fun replace(expected: RegisterAttempt?, value: RegisterAttempt?) {
        check(db.inTransaction())
        check(load() == expected)
        if (value == null) db.workspace().delete(KEY)
        else db.workspace().put(WorkspaceDocument(KEY, (db.workspace().documentRevision(KEY) ?: 0) + 1, value.json().toString()))
    }

    suspend fun consume(attempt: RegisterAttempt?, commandId: String) {
        if (attempt == null) requireNone()
        else {
            check(attempt.confirmation != null && attempt.command.id == commandId)
            replace(attempt, null)
            db.catalog().audit(AuditEntity(UUID.randomUUID().toString(), commandId, attempt.command.actor,
                "smartx.${attempt.command.kind.name.lowercase()}", attempt.confirmation, System.currentTimeMillis()))
        }
    }
}

internal interface SmartXRegisterTerminal {
    suspend fun info(ip: String, port: Int): SmartXInfo
    suspend fun submit(attempt: RegisterAttempt, printCheque: Boolean = true): SmartXResult
    suspend fun status(attempt: RegisterAttempt): SmartXResult
}

internal object SmartXRegisterHttp : SmartXRegisterTerminal {
    override suspend fun info(ip: String, port: Int) = SmartXHttp.info(ip, port)
    private fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }
    private fun JSONObject.amount(key: String) = optString(key).toBigDecimalOrNull()
        ?.let { runCatching { it.movePointRight(2).longValueExact() }.getOrNull() }
    private fun confirmed(id: String) = SmartXResult.Confirmed(SmartXEvidence(id, id, null))

    internal fun requestBody(attempt: RegisterAttempt, printCheque: Boolean = true): JSONObject {
        val c = attempt.command
        val body = JSONObject().put("cashier", SmartXProtocol.TERMINAL_CASHIER).put("printCheque", printCheque)
        if (c.kind.statusType != null) body.put("operationId", attempt.operation)
            .put("currency", c.currency).put("sum", BigDecimal.valueOf(c.amount, 2).toPlainString())
        else body.put("bankShiftRequired", true)
        return body
    }

    override suspend fun submit(attempt: RegisterAttempt, printCheque: Boolean): SmartXResult {
        val body = requestBody(attempt, printCheque)
        val (http, json) = SmartXHttp.call(attempt.target.ip, attempt.target.port, attempt.command.kind.wire, body, 45)
        return response(attempt,http,json)
    }

    internal fun response(attempt: RegisterAttempt,http: Int,json: JSONObject): SmartXResult {
        val c = attempt.command
        val type = json.optString("type")
        val code = json.optInt("resultCode", -1)
        if (http in setOf(200, 400) && type == c.kind.wire && code in setOf(400,401,402,405,406,408,409,412,413,414,425,430,435,494,495))
            return SmartXResult.Rejected(code)
        if (http != 200 || code != 200 || json.optString("registerNumberSKO") != attempt.target.register)
            return SmartXResult.Unknown(code.takeIf { it > 0 })
        return when (c.kind) {
            RegisterKind.OPEN -> json.text("numberCheck")?.takeIf { type == c.kind.wire }?.let(::confirmed)
            RegisterKind.CLOSE -> if (type == "Z_REPORT") {
                (json.text("uid") ?: json.text("numberCheck") ?: json.text("dateOpenShift"))?.let { id ->
                    val report = json.toString().takeIf { json.amount("sumSalePerShift") != null }
                    SmartXResult.Confirmed(SmartXEvidence(id,id,null),report)
                }
            } else null
            RegisterKind.DEPOSIT, RegisterKind.WITHDRAW -> json.text("uid")
                ?.takeIf { type == c.kind.wire && json.amount("sum") == c.amount &&
                    (json.text("currency") == null || json.text("currency") == c.currency) }?.let(::confirmed)
        } ?: SmartXResult.Unknown()
    }

    override suspend fun status(attempt: RegisterAttempt): SmartXResult {
        val info = info(attempt.target.ip, attempt.target.port)
        if (info.target != attempt.target) throw CatalogFailure("smartx", "По этому адресу отвечает другое СКО")
        // Shift commands lack operationId. Require the requested state and evidence of the state transition.
        when (attempt.command.kind) {
            RegisterKind.OPEN -> return info.openShiftNumber?.takeIf {
                info.open && info.openedAt != null && (attempt.previousClose == null ||
                    runCatching { java.time.OffsetDateTime.parse(info.openedAt).isAfter(java.time.OffsetDateTime.parse(attempt.previousClose)) }.getOrDefault(false))
            }
                ?.let { confirmed(it.toString()) } ?: SmartXResult.Unknown()
            RegisterKind.CLOSE -> return info.closedAt?.takeIf { closed ->
                !info.open && closed != attempt.previousClose && attempt.previousOpen != null &&
                    runCatching { !java.time.OffsetDateTime.parse(closed).isBefore(java.time.OffsetDateTime.parse(attempt.previousOpen)) }.getOrDefault(false)
            }
                ?.let(::confirmed) ?: SmartXResult.Unknown()
            else -> Unit
        }
        val (http, json) = SmartXHttp.call(attempt.target.ip, attempt.target.port, "OPERATION_ID",
            JSONObject().put("operationId", attempt.operation), 8)
        val header = json.optJSONObject("header")
        if (http != 200 || json.optString("operationId") != attempt.operation ||
            json.optString("operationType") != attempt.command.kind.statusType ||
            header?.optString("currency") != attempt.command.currency || json.amount("total") != attempt.command.amount) return SmartXResult.Unknown()
        val uid = json.text("uid")
        if (json.opt("isSucceed") == false && uid == null) return SmartXResult.Rejected(440)
        return uid?.takeIf { json.opt("isSucceed") == true && header?.text("chequeNumber") != null }
            ?.let(::confirmed) ?: SmartXResult.Unknown()
    }
}

internal class SmartXRegister(
    private val db: CatalogDatabase,
    private val shifts: ShiftRepository,
    private val cash: ShiftCashRepository,
    private val terminal: SmartXRegisterTerminal = SmartXRegisterHttp
) {
    companion object { private val mutex = Mutex() }
    private val store = SmartXRegisterStore(db)

    suspend fun previewClose(target: SmartXTarget): SmartXInfo {
        val info = terminal.info(target.ip, target.port)
        if (info.target != target) throw CatalogFailure("smartx", "По этому адресу отвечает другое СКО")
        if (!info.open) throw CatalogFailure("smartx", "Откройте смену в iKassa")
        if (info.cashByCurrency.values.any { it == null })
            throw CatalogFailure("smartx", "F20 не сообщил остаток наличных. Проверьте сумму в iKassa")
        return info
    }

    suspend fun start(command: RegisterCommand, target: SmartXTarget, approved: SmartXInfo? = null): String = mutex.withLock {
        val info = terminal.info(target.ip, target.port)
        if (info.target != target) throw CatalogFailure("smartx", "По этому адресу отвечает другое СКО")
        if (command.kind == RegisterKind.OPEN && info.open)
            throw CatalogFailure("smartx", "В iKassa уже открыта смена. Сверьте её перед открытием новой")
        if (command.kind != RegisterKind.OPEN && !info.open)
            throw CatalogFailure("smartx", "Откройте смену в iKassa")
        if (command.terminalOnly) {
            require(command.kind == RegisterKind.DEPOSIT || command.kind == RegisterKind.WITHDRAW)
            if (command.amount !in 1..9_999_999_999_999L) throw CatalogFailure("smartx", "Введите допустимую сумму для F20")
            if (command.kind == RegisterKind.WITHDRAW) {
                val balance = info.cashByCurrency[command.currency]
                    ?: throw CatalogFailure("smartx", "F20 не сообщил остаток наличных")
                if (command.amount > balance) throw CatalogFailure("smartx", "На F20 недостаточно наличных")
            }
        }
        val withdrawals = if (command.kind == RegisterKind.CLOSE) {
            if (approved != null && (approved.target != info.target || approved.openShiftNumber != info.openShiftNumber ||
                    approved.openedAt != info.openedAt || approved.cashByCurrency != info.cashByCurrency))
                throw CatalogFailure("smartx", "Остаток или смена F20 изменились. Проверьте данные заново")
            info.cashByCurrency.mapValues { (_, amount) ->
                amount ?: throw CatalogFailure("smartx", "F20 не сообщил остаток наличных. Проверьте сумму в iKassa")
            }.filterValues { it > 0 }
        } else emptyMap()
        if (withdrawals.isNotEmpty() && approved == null)
            throw CatalogFailure("smartx", "Подтвердите изъятие остатка F20 перед закрытием")
        val attempt = RegisterAttempt(UUID.randomUUID().toString(), command, target, info.closedAt, info.openedAt,
            terminalShiftNumber=info.openShiftNumber, withdrawalsBeforeClose=withdrawals, nextWithdrawalReady=withdrawals.isNotEmpty(),
            readyToClose=command.kind==RegisterKind.CLOSE && withdrawals.isEmpty())
        InstallationGate.write { db.withTransaction {
            SplitPaymentRepository(db).requireNone()
            if (!command.terminalOnly) shifts.validateTerminalCommand(command, cash)
            store.replace(null, attempt)
        } }
        if (withdrawals.isNotEmpty()) sendNextWithdrawal(attempt)
        else if (attempt.readyToClose) closeAfterWithdrawal(attempt)
        else resolve(attempt, request { terminal.submit(attempt) })
    }

    suspend fun resume(): RegisterCommand = mutex.withLock {
        val attempt = checkNotNull(store.load())
        when {
            attempt.confirmation != null -> complete(attempt)
            attempt.nextWithdrawalReady -> sendNextWithdrawal(attempt)
            attempt.withdrawalsBeforeClose.isNotEmpty() ->
                resolveWithdrawal(attempt, request { terminal.status(attempt.terminalWithdrawal()) })
            attempt.readyToClose -> closeAfterWithdrawal(attempt)
            else -> resolve(attempt, request { terminal.status(attempt) })
        }
        attempt.command
    }

    private suspend fun sendNextWithdrawal(ready: RegisterAttempt): String {
        val info = terminal.info(ready.target.ip, ready.target.port)
        if (info.target != ready.target) throw CatalogFailure("smartx", "По этому адресу отвечает другое СКО")
        if (!info.open || info.openShiftNumber != ready.terminalShiftNumber || info.openedAt != ready.previousOpen)
            throw CatalogFailure("smartx", "Смена на F20 изменилась перед изъятием. Сверьте её в iKassa")
        val withdrawal = ready.terminalWithdrawal()
        if (info.cashByCurrency[withdrawal.command.currency] != withdrawal.command.amount)
            return requireNewCloseConfirmation(ready)
        val pending = ready.copy(nextWithdrawalReady = false)
        InstallationGate.write { db.withTransaction { store.replace(ready, pending) } }
        return resolveWithdrawal(pending, request { terminal.submit(withdrawal, printCheque = false) })
    }

    private suspend fun resolveWithdrawal(attempt: RegisterAttempt, result: SmartXResult): String = when (result) {
        is SmartXResult.Confirmed -> {
            val remaining = attempt.withdrawalsBeforeClose - attempt.withdrawalsBeforeClose.keys.min()
            val ready = attempt.copy(operation = UUID.randomUUID().toString(), withdrawalsBeforeClose = remaining,
                nextWithdrawalReady = remaining.isNotEmpty(), readyToClose = remaining.isEmpty())
            InstallationGate.write { db.withTransaction { store.replace(attempt, ready) } }
            if (ready.readyToClose) closeAfterWithdrawal(ready) else sendNextWithdrawal(ready)
        }
        is SmartXResult.Rejected -> {
            InstallationGate.write { db.withTransaction { store.replace(attempt, null) } }
            throw CatalogFailure("smartx", SmartXProtocol.problem(result.code, "WITHDRAW"))
        }
        is SmartXResult.Unknown -> throw CatalogFailure("smartx", "Проверьте результат изъятия в iKassa. Смена ещё не закрыта")
    }

    private suspend fun closeAfterWithdrawal(ready: RegisterAttempt): String {
        val info = terminal.info(ready.target.ip, ready.target.port)
        if (info.target != ready.target) throw CatalogFailure("smartx", "По этому адресу отвечает другое СКО")
        if (!info.open) return resolve(ready, request { terminal.status(ready) })
        if (info.openShiftNumber != ready.terminalShiftNumber || info.openedAt != ready.previousOpen)
            throw CatalogFailure("smartx", "Смена на F20 изменилась после изъятия. Сверьте её в iKassa")
        if (info.cashByCurrency.values.any { it == null })
            throw CatalogFailure("smartx", "F20 не подтвердил нулевой остаток после изъятия. Проверьте наличные в iKassa")
        if (info.cashByCurrency.values.any { it != 0L }) return requireNewCloseConfirmation(ready)
        val closing = ready.copy(readyToClose = false)
        InstallationGate.write { db.withTransaction { store.replace(ready, closing) } }
        return resolve(closing, request { terminal.submit(closing) })
    }

    private suspend fun requireNewCloseConfirmation(ready: RegisterAttempt): Nothing {
        InstallationGate.write { db.withTransaction { store.replace(ready, null) } }
        throw CatalogFailure("smartx", "Остаток наличных F20 изменился. Проверьте и подтвердите новую сумму")
    }

    private suspend fun request(body: suspend () -> SmartXResult): SmartXResult = try { body() }
    catch (e: CancellationException) { throw e }
    catch (e: CatalogFailure) { throw e }
    catch (_: Exception) { SmartXResult.Unknown() }

    private suspend fun resolve(attempt: RegisterAttempt, result: SmartXResult): String = when (result) {
        is SmartXResult.Confirmed -> {
            val confirmed = attempt.copy(confirmation = result.evidence.uid, zReport = result.zReport)
            InstallationGate.write { db.withTransaction { store.replace(attempt,confirmed) } }
            complete(confirmed)
        }
        is SmartXResult.Rejected -> {
            InstallationGate.write { db.withTransaction { store.replace(attempt,null) } }
            val message = if (result.code == 425 && attempt.command.kind == RegisterKind.CLOSE)
                "F20 не закрыл смену (425). Проверьте остаток наличных в iKassa"
            else SmartXProtocol.problem(result.code, attempt.command.kind.wire)
            throw CatalogFailure("smartx", message)
        }
        is SmartXResult.Unknown -> throw CatalogFailure("smartx", "Результат iKassa пока неизвестен. Проверьте эту операцию на терминале")
    }

    private suspend fun complete(attempt: RegisterAttempt): String = with(attempt.command) {
        when (kind) {
            RegisterKind.OPEN -> shifts.openLocal(id,revision,shift,actor,attempt)
            RegisterKind.CLOSE -> shifts.closeLocal(id,checkNotNull(shift),revision,token,amount,actor,attempt)
            RegisterKind.DEPOSIT, RegisterKind.WITHDRAW -> if(terminalOnly) {
                InstallationGate.write { db.withTransaction { store.consume(attempt,id) } }
                id
            } else cash.commitLocal(cashCommand(),attempt)
        }
    }
}

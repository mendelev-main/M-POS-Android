package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.loyalty.LoyaltyRules
import com.mendelev.mpos.domain.sale.PaymentInput
import com.mendelev.mpos.smartx.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.util.UUID

/** One fiscal cheque per checkout. A pending part is durable before the first payment request. */
internal class SmartXSplitPayments(private val db: CatalogDatabase, private val terminal: SmartXTerminal) {
    private val splits = SplitPaymentRepository(db)
    private val attempts = SmartXCheckout(db)
    private val sales = SaleRepository(db)

    companion object {
        private val operations = Mutex()
        private fun money(amount: Long) = BigDecimal.valueOf(amount, 2).toPlainString()
        private fun JSONObject.minor(field: String) = getString(field).toBigDecimal().movePointRight(2).longValueExact()
        private fun fail(message: String): Nothing = throw CatalogFailure("smartx", message)
        private fun uncertain(): Nothing = fail("Проверьте платёж на терминале. Повторное списание не выполнялось.")
    }

    private suspend fun current(saved: SavedCheckout): SplitProgress {
        if (CheckoutRepository(db).load() != saved) fail("Оплата изменилась. Откройте её заново")
        return splits.load() ?: SplitProgress(splits.revision(), saved, emptySet(), format = 2)
    }

    suspend fun pay(progress: SplitProgress, id: Long, target: SmartXTarget, observe: ((SmartXExchange) -> Unit)? = null) =
        operations.withLock {
            val info = terminal.info(target.ip, target.port)
            if (info.target != target || !info.open) fail("Проверьте подключение и открытую смену терминала")
            val part = progress.editable().parts.single { it.id == id && !it.paid }.payment
            if (part.method == "card" && !info.internal) fail("На терминале недоступна оплата картой")
            val remaining = progress.editable().parts.filterNot { it.paid }
            if (remaining.any { it.payment.amount <= 0 }) fail("Укажите сумму каждой части")
            if (part.method == "cash" && remaining.size > 1) fail("Наличные принимаются последними")
            if (part.method == "card" && remaining.count { it.payment.method == "cash" } > 1)
                fail("Объедините наличные в один последний платёж или выберите карту")
            val cashOnly = progress.checkout.draft.parts.all { it.method == "cash" }
            val cashFirst = part.method == "card" && progress.terminal == null && remaining.size == 1 &&
                progress.paid.isNotEmpty() && progress.paid.all { progress.checkout.draft.parts[it].method == "cash" }
            if (!cashOnly && !cashFirst && progress.paid.isNotEmpty() && progress.terminal == null) {
                if (progress.paid.any { progress.checkout.draft.parts[it].method == "card" })
                    fail("Карта уже оплачена вручную. Завершите этот чек вручную")
                fail("Для оплаты через терминал оставьте один платёж картой после принятых наличных")
            }
            if (progress.terminal?.target?.let { it != target } == true) fail("Продолжите оплату на исходном терминале")
            val operation = UUID.randomUUID().toString()
            val uuid = if (cashOnly || cashFirst) null else progress.terminal?.chequeId ?: operation
            val attempt = SmartXAttempt(operation, target, part.amount, method = part.method, splitPartId = id, chequeId = uuid)
            val sale = InstallationGate.write { db.withTransaction {
                attempts.requireNone()
                if (current(progress.checkout) != progress) fail("Оплата изменилась. Откройте её заново")
                val draft = progress.checkout.draft
                splits.validateContext(draft, true)
                val cart = WorkspaceRepository(db).snapshot().cart
                val quote = LoyaltyRules.quote(cart, draft.discounts, draft.delivery)
                SmartXProtocol.sale(operation, cart, quote, if (cashOnly) "cash" else "card",
                    if (cashOnly) cashTender(progress) else null)
                    .also { payload ->
                        if (cashFirst) {
                            payload.put("cash", money(cashTender(progress))).put("cashless", money(part.amount))
                        }
                        if (uuid == null) attempts.replace(null, attempt)
                    }
            } }
            if (cashOnly) {
                val result = terminal.sale(target, sale, progress.editable().total, "cash", sale.minor("cash"), observe)
                return@withLock finishSale(progress, attempt, result)
            }
            if (cashFirst) {
                val result = mixedSale(progress, attempt, sale, observe)
                return@withLock finishSale(progress, attempt, result)
            }
            val chequeId = requireNotNull(uuid)
            if (progress.terminal == null) {
                val (http, response) = terminal.cheque(target, "ADD_OR_EDIT_CHEQUES", precheque(chequeId, sale))
                if (!response.success(http, "ADD_OR_EDIT_CHEQUES", target)) fail("iKassa не создала предчек. Проверьте настройки терминала")
            }
            val before = readCheque(target, chequeId)
            if (before.minor("total") != progress.editable().total || !matches(before, progress, null)) {
                if (progress.paid.isEmpty() && before.optJSONArray("payments")?.length() == 0) remove(target, chequeId)
                fail("Сумма или платежи предчека отличаются от M‑POS. Проверьте терминал")
            }
            InstallationGate.write { db.withTransaction {
                if (current(progress.checkout) != progress) fail("Оплата изменилась. Откройте её заново")
                splits.validateContext(progress.checkout.draft, true)
                attempts.replace(null, attempt)
            } }
            val payload = JSONObject().put("uuid", chequeId).put("cashier", SmartXProtocol.TERMINAL_CASHIER)
                .put("cash", part.given?.let(::money) ?: "0").put("cashless", if (part.method == "card") money(part.amount) else "0")
                .put("certificate", "0").put("oplati", "0").put("printCheque", true)
            if (part.method == "card") payload.put("payment_method", "INTERNAL")
            observe?.invoke(SmartXExchange(payload.toString(), command = "CHEQUE_PAYMENT"))
            val (http, response) = terminal.cheque(target, "CHEQUE_PAYMENT", payload)
            observe?.invoke(SmartXExchange(payload.toString(), http, smartXDiagnosticResponse(response), "CHEQUE_PAYMENT"))
            val code = response.optInt("resultCode")
            if (http in listOf(200, 400) && response.optString("type") == "CHEQUE_PAYMENT" &&
                code in SmartXProtocol.preflightRejections && response.optJSONArray("payments") == null &&
                !response.has("uid") && !response.has("rrn") && !response.has("numberCheck")) {
                if (progress.paid.isEmpty()) remove(target, chequeId)
                reject(attempt, code)
            }
            val remainder = progress.editable().total - progress.paidAmount - part.amount
            val type = if (remainder == 0L) "SALE" else "CHEQUE_PAYMENT"
            if (!response.success(http, type, target) || response.optString("uuid") != chequeId ||
                !matches(response, progress, part)) uncertain()
            val evidence = if (remainder == 0L) {
                if (response.minor("total") != progress.editable().total ||
                    response.minor("change") != (part.given ?: part.amount) - part.amount) uncertain()
                val uid = response.optString("uid")
                val number = response.optString("numberCheck")
                if (uid.isBlank() || number.isBlank() || response.isNull("uid") || response.isNull("numberCheck")) uncertain()
                SmartXEvidence(uid, number, response.optString("rrn").takeIf { it.isNotBlank() })
            } else {
                if (response.minor("remain") != remainder) uncertain()
                null
            }
            confirm(progress, attempt, evidence)
        }

    private fun precheque(uuid: String, sale: JSONObject): JSONObject {
        val source = sale.getJSONArray("itemList")
        val items = JSONArray()
        var discount = 0L
        for (i in 0 until source.length()) {
            val line = source.getJSONObject(i)
            val code = JSONObject().put("type", line.getString("typeCode")).put("value", line.getString("codeNumber"))
            items.put(JSONObject().put("name", line.getString("nameTitle")).put("code", code)
                .put("price", line.getString("price")).put("quantity", line.getString("amount")))
            if (line.has("discount")) discount += line.minor("discount")
        }
        val info = JSONObject().put("uuid", uuid).put("number", "M-POS").put("type", "sale")
        val cheque = JSONObject().put("info", info).put("currency", "BYN").put("isEdit", false).put("items", items)
        if (discount > 0) cheque.put("chequeDiscount", JSONObject().put("isPercent", false).put("value", money(discount)))
        return JSONObject().put("cheques", JSONArray().put(cheque))
    }

    private fun JSONObject.success(http: Int, type: String, target: SmartXTarget) =
        http == 200 && optInt("resultCode") == 200 && optString("type") == type &&
            optString("registerNumberSKO") == target.register

    private suspend fun readCheque(target: SmartXTarget, uuid: String): JSONObject {
        val (http, response) = terminal.cheque(target, "GET_CHEQUES", JSONObject().put("uuids", JSONArray().put(uuid)))
        if (http != 200 || response.optInt("resultCode") != 200 || response.optString("type") != "GET_CHEQUES" ||
            response.optString("registerNumberSKO", target.register) != target.register) uncertain()
        val list = response.getJSONArray("cheques")
        if (list.length() != 1) uncertain()
        val cheque = list.getJSONObject(0)
        if (cheque.getJSONObject("info").optString("uuid") != uuid || cheque.optString("currency") != "BYN") uncertain()
        return cheque
    }

    private suspend fun remove(target: SmartXTarget, uuid: String) {
        val (http, response) = terminal.cheque(target, "REMOVE_CHEQUES", JSONObject().put("uuids", JSONArray().put(uuid)))
        if (http != 200 || response.optInt("resultCode") != 200 || response.optString("type") != "REMOVE_CHEQUES") uncertain()
    }

    private fun matches(response: JSONObject, progress: SplitProgress, part: PaymentInput?): Boolean {
        val expected = progress.paid.map { progress.checkout.draft.parts[it] } + listOfNotNull(part)
        val payments = response.optJSONArray("payments") ?: return expected.isEmpty()
        val actual = (0 until payments.length()).map { i ->
            val payment = payments.getJSONObject(i)
            val type = payment.getString("type")
            val sum = payment.minor("sum")
            // Some terminals report the tendered amount, others the net cash after change.
            type to if (type == "Cash" && part?.method == "cash" && sum == part.given) part.amount else sum
        }
        val amounts = expected.map { (if (it.method == "card") "Cashless" else "Cash") to it.amount }
        return actual.groupingBy { it }.eachCount() == amounts.groupingBy { it }.eachCount()
    }

    private fun cashTender(progress: SplitProgress): Long =
        progress.checkout.draft.parts.filter { it.method == "cash" }.fold(0L) { total, part ->
            val given = requireNotNull(part.given)
            if (given > SmartXProtocol.MAX_MINOR - total) fail("Проверьте сумму наличных для iKassa")
            total + given
        }

    private suspend fun mixedSale(progress: SplitProgress, attempt: SmartXAttempt, sale: JSONObject?,
        observe: ((SmartXExchange) -> Unit)?): SmartXResult {
        val command = if (sale == null) "OPERATION_ID" else "SALE"
        val payload = sale ?: JSONObject().put("operationId", attempt.operationId)
        val target = attempt.target
        if (sale == null && terminal.info(target.ip, target.port).target != target) uncertain()
        val trace = SmartXExchange(payload.toString(2), command = command)
        observe?.invoke(trace)
        val (http, response) = terminal.cheque(target, command, payload)
        observe?.invoke(trace.copy(http = http, response = smartXDiagnosticResponse(response)))
        val total = progress.editable().total
        val given = cashTender(progress)
        return if (sale == null) {
            SmartXProtocol.statusResult(http, response, attempt.operationId, total, given = given, cardAmount = attempt.amount)
        } else {
            SmartXProtocol.saleResult(http, response, target.register, total, given = given, cardAmount = attempt.amount)
        }
    }

    private suspend fun saleStatus(progress: SplitProgress, attempt: SmartXAttempt, observe: ((SmartXExchange) -> Unit)? = null): SmartXResult {
        if (attempt.method == "card") return mixedSale(progress, attempt, null, observe)
        return terminal.status(attempt.target, attempt.operationId, progress.editable().total, "cash",
            cashTender(progress), observe)
    }

    suspend fun check(saved: SavedCheckout, observe: ((SmartXExchange) -> Unit)? = null) = operations.withLock {
        val (progress, attempt) = db.withTransaction { current(saved) to requireNotNull(attempts.load()) }
        val part = progress.editable().parts.single { it.id == attempt.splitPartId }.payment
        val uuid = attempt.chequeId
        if (uuid == null) {
            return@withLock finishSale(progress, attempt, saleStatus(progress, attempt, observe))
        }
        val cheque = readCheque(attempt.target, uuid)
        if (cheque.minor("total") != progress.editable().total || !matches(cheque, progress, part) ||
            progress.paidAmount + part.amount == progress.editable().total) uncertain()
        confirm(progress, attempt, null)
    }

    /** A fiscalized cheque may already be absent from GET_CHEQUES. Only the cashier can
     * confirm this case after checking the printed receipt. Never manufacture terminal evidence. */
    suspend fun confirmManually(saved: SavedCheckout, operation: String) = operations.withLock {
        val (progress, attempt) = db.withTransaction { current(saved) to requireNotNull(attempts.load()) }
        if (attempt.operationId != operation || attempt.splitPartId == null ||
            progress.editable().parts.count { !it.paid } != 1) uncertain()
        splits.confirmTerminal(progress, attempt, attempt)
        sales.commit(saved)
    }

    suspend fun retryCard(saved: SavedCheckout, operation: String, target: SmartXTarget, observe: ((SmartXExchange) -> Unit)?) {
        val attempt = confirmUnpaid(saved, operation, target, observe) ?: return
        val progress = db.withTransaction { current(saved) }
        pay(progress, requireNotNull(attempt.splitPartId), target, observe)
    }

    suspend fun confirmUnpaid(saved: SavedCheckout, operation: String, retryTarget: SmartXTarget? = null,
        observe: ((SmartXExchange) -> Unit)? = null): SmartXAttempt? = operations.withLock {
        val (progress, attempt) = db.withTransaction { current(saved) to requireNotNull(attempts.load()) }
        if (attempt.operationId != operation || attempt.splitPartId == null) uncertain()
        if (retryTarget != null && (attempt.method != "card" || attempt.target != retryTarget)) uncertain()
        val uuid = attempt.chequeId
        if (uuid == null) {
            val result = saleStatus(progress, attempt, observe)
            if (result is SmartXResult.Confirmed) {
                finishSale(progress, attempt, result)
                return@withLock null
            }
            if (result !is SmartXResult.Rejected) uncertain()
        } else {
            val cheque = readCheque(attempt.target, uuid)
            val part = progress.editable().parts.single { it.id == attempt.splitPartId }.payment
            if (cheque.minor("total") == progress.editable().total && matches(cheque, progress, part) &&
                progress.paidAmount + part.amount < progress.editable().total) {
                confirm(progress, attempt, null)
                return@withLock null
            }
            if (cheque.minor("total") != progress.editable().total || !matches(cheque, progress, null)) uncertain()
            if (progress.paid.isEmpty()) remove(attempt.target, uuid)
        }
        InstallationGate.write { db.withTransaction { attempts.replace(attempt, null) } }
        attempt
    }

    private suspend fun finishSale(progress: SplitProgress, attempt: SmartXAttempt, result: SmartXResult) {
        when (result) {
            is SmartXResult.Confirmed -> confirm(progress, attempt, result.evidence)
            is SmartXResult.Rejected -> reject(attempt, result.code)
            is SmartXResult.Unknown -> uncertain()
        }
    }

    private suspend fun reject(attempt: SmartXAttempt, code: Int): Nothing {
        InstallationGate.write { db.withTransaction { attempts.replace(attempt, null) } }
        val command = if (attempt.chequeId == null) "SALE" else "CHEQUE_PAYMENT"
        throw CatalogFailure(if (code == 440) "smartx-cancelled" else "smartx", SmartXProtocol.problem(code, command))
    }

    private suspend fun confirm(progress: SplitProgress, attempt: SmartXAttempt, evidence: SmartXEvidence?) {
        splits.confirmTerminal(progress, attempt, attempt.copy(evidence = evidence))
        if (evidence != null) sales.commit(progress.checkout)
    }
}

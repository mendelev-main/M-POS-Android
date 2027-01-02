package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.smartx.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal data class PendingRefund(
    val command: String, val receiptId: String, val actor: String, val token: String,
    val target: SmartXTarget, val evidence: SmartXEvidence? = null
) {
    fun json() = JSONObject().put("command", command).put("receiptId", receiptId)
        .put("actor", actor).put("token", token).put("target", target.json())
        .put("uid", evidence?.uid).put("number", evidence?.receipt)

    companion object {
        fun decode(json: JSONObject) = PendingRefund(
            json.getString("command"), json.getString("receiptId"), json.getString("actor"),
            json.getString("token"), SmartXTarget.fromJson(json.getJSONObject("target")),
            if (json.has("uid")) SmartXEvidence(json.getString("uid"), json.getString("number"), null) else null
        )
    }
}

internal class SmartXRefundStore(private val db: CatalogDatabase) {
    private val key = "smartx-refund-pending"
    suspend fun load() = db.workspace().document(key)?.let { PendingRefund.decode(JSONObject(it.payload)) }

    suspend fun requireNone(allowedCommand: String? = null) {
        val pending = load() ?: return
        if (pending.command != allowedCommand) throw CatalogFailure("smartx", "Проверьте незавершённый возврат в разделе «Чеки»")
    }

    suspend fun replace(expected: PendingRefund?, next: PendingRefund?) {
        check(db.inTransaction() && load() == expected)
        if (next == null) db.workspace().delete(key)
        else db.workspace().put(WorkspaceDocument(key, (db.workspace().documentRevision(key) ?: 0) + 1, next.json().toString()))
    }
}

/** MONEY_BACK is sent once. A retry of a persisted command only checks status or completes local posting. */
internal class SmartXRefunds(
    private val db: CatalogDatabase,
    private val target: () -> SmartXTarget?,
    private val terminal: SmartXTerminal = SmartXHttp,
    private val refunds: RefundRepository = RefundRepository(db)
) {
    private val store = SmartXRefundStore(db)
    companion object { private val operations = Mutex() }

    private fun fail(message: String): Nothing = throw CatalogFailure("smartx", message)

    private suspend fun previewFor(receiptId: String, actor: String, destination: SmartXTarget?,
        command: String? = null): RefundPreview {
        val preview = refunds.previewInTransaction(receiptId, actor, command)
        if (destination == null) return preview
        val receipt = requireNotNull(db.sales().receipt(receiptId))
        val sale = JSONObject(receipt.payload).optJSONObject("smartx") ?: return preview
        val number = sale.optString("receipt").takeIf { it.isNotBlank() && !sale.isNull("receipt") } ?: return preview
        if (sale.optString("register") != destination.register)
            fail("Для возврата подключите терминал, на котором проведена продажа")
        val saved = ReceiptCodec.decode(receipt.payload)
        if (saved.payment.parts.count { it.method == "card" && it.amount > 0 } > 1)
            fail("В чеке несколько карточных платежей. Проведите возврат каждой операции в iKassa по её RRN")
        return preview.copy(terminalReceipt = number, needsRrn = receipt.card > 0 && bankReference(sale) == null)
    }

    private fun bankReference(sale: JSONObject) = sale.optString("rrn").takeIf {
        !sale.isNull("rrn") && it.isNotBlank() && !it.contains("NO_RRN", ignoreCase = true) && ',' !in it
    }

    suspend fun preview(receiptId: String, actor: String) = db.withTransaction {
        previewFor(receiptId, actor, target())
    }

    suspend fun pending(): Pair<String, RefundPreview>? = db.withTransaction {
        val attempt = store.load() ?: return@withTransaction null
        val preview = previewFor(attempt.receiptId, attempt.actor, attempt.target, attempt.command)
        if (preview.token != attempt.token || preview.terminalReceipt == null) fail("Данные возврата изменились. Проверьте чек iKassa")
        attempt.command to preview
    }

    suspend fun commit(command: String, submitted: RefundPreview): String = operations.withLock {
        refunds.outcome(command)?.let {
            if (it.receiptId != submitted.receiptId || it.actorId != submitted.actorId ||
                JSONObject(it.payload).optString("previewToken") != submitted.token) fail("Данные возврата изменились")
            return@withLock it.id
        }
        val existing = store.load()
        if (existing != null) {
            if (existing.command != command || existing.token != submitted.token || existing.receiptId != submitted.receiptId)
                fail("Сначала проверьте незавершённый возврат")
            val saved = pending()?.second ?: fail("Сначала проверьте незавершённый возврат")
            return@withLock recover(existing, saved)
        }
        val destination = target()
        if (submitted.terminalReceipt == null) {
            return@withLock InstallationGate.write { db.withTransaction {
                if (previewFor(submitted.receiptId, submitted.actorId, target()) != submitted)
                    fail("Настройки возврата изменились. Откройте чек заново")
                refunds.commitInTransaction(command, submitted)
            } }
        }
        if (destination == null) fail("Включите возврат средств через терминал или откройте чек заново")
        val info = terminal.info(destination.ip, destination.port)
        if (info.target != destination || !info.open) fail("Проверьте подключение и открытую смену в iKassa")
        if (submitted.amounts.card > 0 && !info.internal) fail("Включите встроенную оплату картой в iKassa")
        require(command.isNotBlank() && command.length <= 100)
        val attempt = PendingRefund(command, submitted.receiptId, submitted.actorId, submitted.token, destination)
        val payload = InstallationGate.write { db.withTransaction {
            val actual = previewFor(submitted.receiptId, submitted.actorId, target())
            if (target() != destination || actual != submitted.copy(rrnInput = ""))
                fail("Данные возврата изменились. Откройте чек заново")
            val receipt = requireNotNull(db.sales().receipt(actual.receiptId))
            val sale = JSONObject(receipt.payload).getJSONObject("smartx")
            val saved = ReceiptCodec.decode(receipt.payload)
            val rrn = bankReference(sale) ?: submitted.rrnInput.trim().takeIf { it.matches(Regex("[0-9]{6,32}")) }
            val request = SmartXProtocol.refund(command, saved.cart, saved.quote, receipt.cash, receipt.card, rrn)
            store.replace(null, attempt)
            request
        } }
        val (http, response) = terminal.cheque(destination, "MONEY_BACK", payload)
        resolve(attempt, submitted, http, response, false)
    }

    private suspend fun recover(attempt: PendingRefund, preview: RefundPreview): String {
        if (attempt.evidence != null) return finish(attempt, preview)
        val target = attempt.target
        if (terminal.info(target.ip, target.port).target != target) fail("Подключите исходный терминал")
        val (http, response) = terminal.cheque(target, "OPERATION_ID", JSONObject().put("operationId", attempt.command))
        return resolve(attempt, preview, http, response, true)
    }

    private suspend fun resolve(attempt: PendingRefund, preview: RefundPreview, http: Int, response: JSONObject,
        status: Boolean): String {
        val result = SmartXProtocol.refundResult(http, response, attempt.target.register, attempt.command,
            preview.amounts.cash, preview.amounts.card, status)
        when (result) {
            is SmartXResult.Rejected -> {
                InstallationGate.write { db.withTransaction { store.replace(attempt, null) } }
                fail(when (result.code) {
                    418 -> "iKassa запрашивает RRN исходной оплаты. Проверьте номер на банковском чеке"
                    420 -> "Суммы возврата не совпадают с чеком iKassa"
                    425 -> "Недостаточно наличных в кассе iKassa"
                    440 -> "Возврат отменён на терминале"
                    else -> SmartXProtocol.problem(result.code, "MONEY_BACK")
                })
            }
            is SmartXResult.Unknown -> fail("Результат возврата неизвестен. Проверьте операцию на терминале и нажмите «Проверить результат»")
            is SmartXResult.Confirmed -> {
                val confirmed = attempt.copy(evidence = result.evidence.copy(rrn = null))
                InstallationGate.write { db.withTransaction { store.replace(attempt, confirmed) } }
                return finish(confirmed, preview)
            }
        }
    }

    private suspend fun finish(attempt: PendingRefund, preview: RefundPreview): String = InstallationGate.write {
        db.withTransaction {
            val proof = requireNotNull(attempt.evidence)
            store.replace(attempt, null)
            val evidence = JSONObject().put("operationId", attempt.command).put("register", attempt.target.register)
                .put("uid", proof.uid).put("receipt", proof.receipt)
            refunds.commitInTransaction(attempt.command, preview.copy(terminalReceipt = null, needsRrn = false, rrnInput = ""), evidence)
        }
    }
}

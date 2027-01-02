package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.smartx.SmartXProtocol
import com.mendelev.mpos.smartx.SmartXResult
import com.mendelev.mpos.smartx.SmartXTarget
import com.mendelev.mpos.smartx.SmartXTerminal
import com.mendelev.mpos.smartx.SmartXExchange
import com.mendelev.mpos.core.access.AdminAuthorization
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal class SmartXPayments(
    private val db: CatalogDatabase,
    private val terminal: SmartXTerminal,
    private val sales: SaleRepository = SaleRepository(db)
) {
    companion object { private val operations = Mutex() }
    private val attempts = SmartXCheckout(db)

    /** A persisted attempt is checked by its original ID and is never submitted twice. */
    suspend fun start(
        saved: SavedCheckout, target: SmartXTarget, expectedRequest: String? = null,
        permit: AdminAuthorization? = null, observe: ((SmartXExchange) -> Unit)? = null
    ): String = operations.withLock {
        startLocked(saved, target, expectedRequest, permit, observe)
    }

    private suspend fun startLocked(saved: SavedCheckout, target: SmartXTarget, expectedRequest: String?,
        permit: AdminAuthorization?, observe: ((SmartXExchange) -> Unit)?): String {
        val info = terminal.info(target.ip, target.port)
        if (info.target != target) throw CatalogFailure("smartx", "По этому адресу отвечает другое СКО")
        if (!info.open) throw CatalogFailure("smartx", "Откройте смену в iKassa")
        if (saved.draft.parts.singleOrNull()?.method == "card" && !info.internal) throw CatalogFailure("smartx", "На терминале недоступна встроенная оплата картой")
        val (attempt, payload) = if (expectedRequest == null) sales.prepareSmartX(saved, target)
        else checkNotNull(permit).write { sales.prepareSmartX(saved, target, expectedRequest = expectedRequest) }
        val given = saved.draft.parts.single().given
        val result = request { terminal.sale(target, payload, attempt.amount, attempt.method, given, observe) }
        sales.outcome(saved.draft.commandId)?.let { return it.id }
        if (attempt.method == "cash" && result is SmartXResult.Unknown) {
            // A fiscal receipt may have been printed even if the SALE response is incomplete.
            val recorded = rememberUnknown(saved, attempt, result)
            val status = request { terminal.status(target, attempt.operationId, attempt.amount, "cash", given, observe) }
            if (status !is SmartXResult.Unknown || status.hasPaymentEvidence) return resolve(saved, recorded, status)
            return resolve(saved, recorded, result)
        }
        return resolve(saved, attempt, result)
    }

    suspend fun retryCard(saved: SavedCheckout, target: SmartXTarget, operation: String,
        observe: ((SmartXExchange) -> Unit)? = null): String = operations.withLock {
        sales.outcome(saved.draft.commandId)?.let { return@withLock it.id }
        val attempt = db.withTransaction {
            check(CheckoutRepository(db).load() == saved)
            checkNotNull(attempts.load())
        }
        if (attempt.operationId != operation || attempt.method != "card" || attempt.splitPartId != null ||
            attempt.target != target) throw CatalogFailure("smartx", "Проверьте исходную операцию на том же терминале")
        if (attempt.evidence != null) return@withLock sales.commit(saved, operation)
        val result = request { terminal.status(target, operation, attempt.amount, "card", null, observe) }
        // A missing cheque can be retried by the cashier. A timeout or an active operation cannot.
        if (result is SmartXResult.Confirmed || result is SmartXResult.Unknown && result.code != 427)
            return@withLock resolve(saved, attempt, result)
        releaseAfterCheck(saved, attempt, result, "smartx.payment.retry_unpaid")
        // Let iKassa return to its sale screen after the bank app closes.
        delay(1_000)
        startLocked(saved, target, null, null, observe)
    }

    suspend fun resume(saved: SavedCheckout, observe: ((SmartXExchange) -> Unit)? = null): String = operations.withLock {
        sales.outcome(saved.draft.commandId)?.let { return@withLock it.id }
        val attempt = db.withTransaction {
            check(CheckoutRepository(db).load() == saved)
            checkNotNull(attempts.load())
        }
        if (attempt.evidence != null) return@withLock sales.commit(saved, attempt.operationId)
        resolve(saved, attempt, request { terminal.status(attempt.target, attempt.operationId, attempt.amount, attempt.method, saved.draft.parts.single().given, observe) })
    }

    /** Closing an unresolved payment checks for a receipt before releasing the checkout. */
    suspend fun closePayment(saved: SavedCheckout) = operations.withLock {
        if (sales.outcome(saved.draft.commandId) != null) return@withLock
        val attempt = db.withTransaction {
            check(CheckoutRepository(db).load() == saved)
            checkNotNull(attempts.load())
        }
        if (attempt.evidence != null) {
            sales.commit(saved,attempt.operationId)
            return@withLock
        }
        // A short status check can recover an existing payment. An unavailable terminal does not prevent closing an attempt without payment evidence.
        val result = try {
            withTimeoutOrNull(5_000) {
                terminal.status(attempt.target, attempt.operationId, attempt.amount, attempt.method, saved.draft.parts.single().given)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (result is SmartXResult.Confirmed) {
            resolve(saved, attempt, result)
            return@withLock
        }
        releaseAfterCheck(saved, attempt, result, "smartx.payment.closed_unresolved")
    }

    private suspend fun releaseAfterCheck(saved: SavedCheckout, attempt: SmartXAttempt, result: SmartXResult?, action: String) {
        check(result !is SmartXResult.Confirmed)
        val checked = if (result is SmartXResult.Unknown) rememberUnknown(saved, attempt, result) else attempt
        if (checked.hasPaymentEvidence)
            throw CatalogFailure("smartx", "Терминал вернул признаки оплаты, но данные чека не удалось сверить. Проверьте платёжный документ на терминале")
        InstallationGate.write { db.withTransaction {
            check(CheckoutRepository(db).load() == saved)
            attempts.replace(checked,null)
            db.catalog().audit(AuditEntity(java.util.UUID.randomUUID().toString(),saved.draft.commandId,
                saved.draft.actorId,action,attempt.operationId,System.currentTimeMillis()))
        } }
    }

    private suspend fun request(block: suspend () -> SmartXResult): SmartXResult = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: CatalogFailure) {
        throw e
    } catch (_: Exception) {
        SmartXResult.Unknown()
    }

    private suspend fun resolve(saved: SavedCheckout, attempt: SmartXAttempt, result: SmartXResult): String = when (result) {
        is SmartXResult.Confirmed -> {
            update(saved, attempt, attempt.copy(evidence = result.evidence))
            sales.commit(saved, attempt.operationId)
        }
        is SmartXResult.Rejected -> {
            if (attempt.hasPaymentEvidence)
                throw CatalogFailure("smartx", "Терминал ранее сообщил о платеже. Сверьте чек перед повтором")
            update(saved, attempt, null)
            throw CatalogFailure(if (result.code == 440) "smartx-cancelled" else "smartx", SmartXProtocol.problem(result.code, "SALE"))
        }
        is SmartXResult.Unknown -> {
            rememberUnknown(saved, attempt, result)
            val reason = when (result.code) {
                410, 499 -> SmartXProtocol.problem(result.code, "SALE")
                else -> result.detail ?: attempt.saleFailure
            }
            throw CatalogFailure("smartx", "Результат оплаты пока неизвестен" +
                (result.code?.let { " (код $it)" } ?: "") + ". " +
                (reason ?: "Проверьте эту операцию на терминале."))
        }
    }

    private suspend fun rememberUnknown(saved: SavedCheckout, attempt: SmartXAttempt, result: SmartXResult.Unknown): SmartXAttempt {
        val recorded = attempt.copy(
            saleFailure = attempt.saleFailure ?: result.detail,
            hasPaymentEvidence = attempt.hasPaymentEvidence || result.hasPaymentEvidence
        )
        if (recorded != attempt) update(saved, attempt, recorded)
        return recorded
    }

    private suspend fun update(saved: SavedCheckout, previous: SmartXAttempt, next: SmartXAttempt?) = InstallationGate.write {
        db.withTransaction {
            check(CheckoutRepository(db).load() == saved)
            attempts.replace(previous, next)
        }
    }
}

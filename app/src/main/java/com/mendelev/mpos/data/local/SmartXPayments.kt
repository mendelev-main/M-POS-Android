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

    /** Only this entry point can send SALE. It never sends an already-persisted attempt again. */
    suspend fun start(
        saved: SavedCheckout, target: SmartXTarget, expectedRequest: String? = null,
        permit: AdminAuthorization? = null, observe: ((SmartXExchange) -> Unit)? = null
    ): String = operations.withLock {
        val info = terminal.info(target.ip, target.port)
        if (info.target != target) throw CatalogFailure("smartx", "По этому адресу отвечает другое СКО")
        if (!info.open) throw CatalogFailure("smartx", "Откройте смену в iKassa")
        if (saved.draft.parts.singleOrNull()?.method == "card" && !info.internal) throw CatalogFailure("smartx", "На терминале недоступна встроенная оплата картой")
        val (attempt, payload) = if (expectedRequest == null) sales.prepareSmartX(saved, target)
        else checkNotNull(permit).write { sales.prepareSmartX(saved, target, expectedRequest = expectedRequest) }
        val result = request { terminal.sale(target, payload, attempt.amount, attempt.method, saved.draft.parts.single().given, observe) }
        resolve(saved, attempt, result)
    }

    suspend fun resume(saved: SavedCheckout): String = operations.withLock {
        sales.outcome(saved.draft.commandId)?.let { return@withLock it.id }
        val attempt = db.withTransaction {
            check(CheckoutRepository(db).load() == saved)
            checkNotNull(attempts.load())
        }
        if (attempt.evidence != null) return@withLock sales.commit(saved, attempt.operationId)
        resolve(saved, attempt, request { terminal.status(attempt.target, attempt.operationId, attempt.amount, attempt.method, saved.draft.parts.single().given) })
    }

    /** An administrator reconciles a verified absence of payment. Never discard terminal proof. */
    suspend fun releaseUncharged(saved: SavedCheckout, generation: Long) = operations.withLock {
        val admin = com.mendelev.mpos.core.access.Administration.session
        val permit = com.mendelev.mpos.core.access.AdminAuthorization(admin,generation)
        permit.requireCurrent()
        val attempt = db.withTransaction {
            check(CheckoutRepository(db).load() == saved)
            checkNotNull(attempts.load())
        }
        if (attempt.evidence != null) {
            sales.commit(saved,attempt.operationId)
            return@withLock
        }
        // A short status check can recover an existing payment. An unavailable terminal cannot veto manual reconciliation.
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
        val checked = if (result is SmartXResult.Unknown) rememberUnknown(saved, attempt, result) else attempt
        if (checked.hasPaymentEvidence)
            throw CatalogFailure("smartx", "iKassa вернула признаки оплаты, но данные чека не удалось сверить. Проверьте платёжный документ на F20")
        InstallationGate.write { admin.authorized(permit) { db.withTransaction {
            check(CheckoutRepository(db).load() == saved)
            attempts.replace(checked,null)
            db.catalog().audit(AuditEntity(java.util.UUID.randomUUID().toString(),saved.draft.commandId,
                db.catalog().config()!!.ownerId,"smartx.payment.checked_no_charge",attempt.operationId,System.currentTimeMillis()))
        } } }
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
            update(saved, attempt, null)
            throw CatalogFailure("smartx", SmartXProtocol.problem(result.code, "SALE"))
        }
        is SmartXResult.Unknown -> {
            rememberUnknown(saved, attempt, result)
            throw CatalogFailure("smartx", "Результат iKassa пока неизвестен" +
                (result.code?.let { " (код $it)" } ?: "") + ". Проверьте эту операцию на терминале.")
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

package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.smartx.SmartXProtocol
import com.mendelev.mpos.smartx.SmartXResult
import com.mendelev.mpos.smartx.SmartXTarget
import com.mendelev.mpos.smartx.SmartXTerminal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class SmartXPayments(
    private val db: CatalogDatabase,
    private val terminal: SmartXTerminal,
    private val sales: SaleRepository = SaleRepository(db)
) {
    companion object { private val operations = Mutex() }
    private val attempts = SmartXCheckout(db)

    /** Only this entry point can send SALE. It never sends an already-persisted attempt again. */
    suspend fun start(saved: SavedCheckout, target: SmartXTarget): String = operations.withLock {
        val info = terminal.info(target.ip, target.port)
        if (info.target != target) throw CatalogFailure("smartx", "По этому адресу отвечает другое СКО")
        if (!info.open) throw CatalogFailure("smartx", "Откройте смену в iKassa")
        if (saved.draft.parts.singleOrNull()?.method == "card" && !info.internal) throw CatalogFailure("smartx", "На терминале недоступна встроенная оплата картой")
        val (attempt, payload) = sales.prepareSmartX(saved, target)
        resolve(saved, attempt, request { terminal.sale(target, payload, attempt.amount, attempt.method, saved.draft.parts.single().given) })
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
            throw CatalogFailure("smartx", SmartXProtocol.problem(result.code))
        }
        is SmartXResult.Unknown -> throw CatalogFailure("smartx", "Результат iKassa пока неизвестен" +
            (result.code?.let { " (код $it)" } ?: "") + ". Проверьте эту операцию на терминале.")
    }

    private suspend fun update(saved: SavedCheckout, previous: SmartXAttempt, next: SmartXAttempt?) = InstallationGate.write {
        db.withTransaction {
            check(CheckoutRepository(db).load() == saved)
            attempts.replace(previous, next)
        }
    }
}

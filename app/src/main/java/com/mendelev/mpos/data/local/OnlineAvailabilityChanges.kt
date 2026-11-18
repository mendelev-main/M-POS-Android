package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Committed physical-stock dependencies only; retry a failed local read even without another write. */
internal class OnlineAvailabilityChanges(private val db: CatalogDatabase,private val retryDelay: Long=5000,
    private val readToken: suspend ()->String={db.withTransaction {BackendReadIndex(db).availabilityToken()}}) {
    init {require(retryDelay>0)}
    @OptIn(FlowPreview::class,ExperimentalCoroutinesApi::class)
    fun observe(): Flow<String?> = db.invalidationTracker.createFlow("products","recipe_components","stock_balances","workspace_documents")
        .transformLatest {
            var failures=0
            while(currentCoroutineContext().isActive) {
                val token=try {readToken()} catch(e:CancellationException) {throw e} catch(_:Exception) {null}
                emit(token)
                if(token!=null) break
                delay(minOf(60_000L,retryDelay*(1L shl minOf(failures++,4))))
            }
        }.retryWhen {cause,attempt->
            if(cause is CancellationException || cause !is Exception) false else {
                emit(null);delay(minOf(60_000L,retryDelay*(1L shl minOf(attempt,4L).toInt())));true
            }
        }.distinctUntilChanged().debounce(300)
}

package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.domain.catalog.RecipeProduct
import com.mendelev.mpos.domain.workspace.WorkspaceProduct
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class WorkspaceCatalog(val products: List<WorkspaceProduct>,val categories: List<CategoryEntity>,val graph: List<RecipeProduct>)

/** One bounded cache per collector and fixed Room/dataset instance. Never used by commands.
 * Keep pending invalidations until a complete successful read: mapLatest cancellation must not lose them.
 */
internal class WorkspaceObservationReader(private val db: CatalogDatabase,private val maxInputChars: Long=2L*1024*1024,private val beforeCache: suspend ()->Unit={}) {
    companion object {
        val TABLES=arrayOf("products","categories","recipe_components","modifier_groups","modifier_options","stock_balances","workspace_documents","receipts")
        private val CATALOG=setOf("products","categories","recipe_components","modifier_groups","modifier_options")
    }
    init {require(maxInputChars>=0)}
    private val mutex=Mutex()
    private val pending=mutableSetOf<String>()
    private data class State(val catalog: WorkspaceCatalog,val metadata: List<WorkspaceDocument>,val documents: List<WorkspaceDocument>,
        val balances: List<BalanceEntity>,val dataVersion: Long,val legacy: Boolean,val snapshot: WorkspaceSnapshot)
    private var cached: State?=null
    suspend fun read(tables: Set<String>): WorkspaceSnapshot?=mutex.withLock {
        pending.addAll(tables.map {it.lowercase(java.util.Locale.ROOT)})
        val old=cached
        val next=db.withTransaction {
            val version=db.openHelper.readableDatabase.query("PRAGMA data_version").use {it.moveToFirst();it.getLong(0)}
            val reset=old==null || old.dataVersion!=version
            val docsDirty=reset || "workspace_documents" in pending
            val metadata=if(docsDirty) db.workspace().workspaceMetadata() else old!!.metadata
            val documents=if(docsDirty) db.workspace().workspaceDocuments() else old!!.documents
            val legacy=if(docsDirty) metadata.none {it.id.startsWith("web-product-metadata:")} && db.workspace().documentRevision("web-original-source")!=null else old!!.legacy
            // Legacy source chunks have no live revision contract; conservatively rebuild on any doc tick.
            val catalogDirty=reset || pending.any {it in CATALOG} || metadata!=old!!.metadata || docsDirty && (legacy || old.legacy)
            val catalog=if(catalogDirty) WorkspaceRepository(db).readCatalog() else old!!.catalog
            val balances=if(reset || "stock_balances" in pending) db.catalog().allBalances() else old!!.balances
            val receiptCheck="receipts" in pending && old?.snapshot?.completedReceiptId!=null
            val changed=old==null || catalog!=old.catalog || documents!=old.documents || balances!=old.balances || receiptCheck
            val snapshot=if(changed) WorkspaceRepository(db).readSnapshot(catalog,documents.associateBy {it.id},balances) else old!!.snapshot
            State(catalog,metadata,documents,balances,version,legacy,snapshot)
        }
        beforeCache()
        currentCoroutineContext().ensureActive()
        // Bound additional retained raw JSON. Oversized input falls back to fresh reads;
        // catalogue/cart result objects are still owned by the UI, never a history of revisions.
        val chars=(next.metadata.asSequence()+next.documents.asSequence()).sumOf {it.payload.length.toLong()}
        cached=next.takeIf {chars<=maxInputChars}
        pending.clear()
        if(old==null || next.snapshot!=old.snapshot) next.snapshot else null
    }
}

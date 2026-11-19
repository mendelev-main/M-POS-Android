package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.core.operations.InstallationGate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.warehouse.PostedReceiving
import org.json.JSONObject

/** Row format inside the existing Room table: no SQLite/schema/identity change.
 * Reading never migrates a frozen restore candidate. Promotion runs after verified startup, or inside the next receiving transaction.
 */
internal class PostedReceivingRecordStore(private val db: CatalogDatabase) {
    companion object {const val PREFIX="receiving-entry:"}
    private data class Header(val revision: Long,val version: Int,val count: Long)
    private fun bad(): Nothing=throw CatalogFailure("receivingsFormat","Не удалось прочитать историю приходов. Данные не сброшены")
    private fun header(): Header {
        try {
            val actual=db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM workspace_documents WHERE id>=? AND id<?",arrayOf(PREFIX,"receiving-entry;")).use {it.moveToFirst();it.getLong(0)}
            return db.openHelper.readableDatabase.query("SELECT revision,json_extract(payload,'$.version'),json_type(payload,'$.version'),json_type(payload,'$.items'),json_extract(payload,'$.count'),json_type(payload,'$.count') FROM workspace_documents WHERE id=?",arrayOf(PostedReceivingCodec.KEY)).use {c->
                if(!c.moveToFirst()) {if(actual!=0L) bad();return@use Header(0,0,0)}
                if(c.getString(2)!="integer" || c.getLong(0)<0) bad()
                when(c.getLong(1)) {
                    in 1L..4L->{if(c.getString(3)!="array" || actual!=0L) bad();Header(c.getLong(0),c.getInt(1),0)}
                    5L->{if(!c.isNull(3) || c.getString(5)!="integer" || c.getLong(4)!=actual || actual<0) bad();Header(c.getLong(0),5,actual)}
                    else->bad()
                }
            }
        } catch(e:CatalogFailure) {throw e} catch(_:Exception) {bad()}
    }
    private suspend fun legacy(version: Int): List<PostedReceiving> {
        // JSON1 returns one item per cursor row, even when the old root exceeds CursorWindow.
        val rows=mutableListOf<PostedReceiving>()
        db.openHelper.readableDatabase.query("SELECT value,type FROM json_each((SELECT payload FROM workspace_documents WHERE id=?),'$.items') ORDER BY CAST(key AS INTEGER)",arrayOf(PostedReceivingCodec.KEY)).use {c->
            while(c.moveToNext()) {
                currentCoroutineContext().ensureActive()
                if(c.getString(1)!="object") bad()
                rows+=PostedReceivingCodec.decode("{\"version\":$version,\"items\":[${c.getString(0)}]}").single()
            }
        }
        return rows
    }
    suspend fun all(): List<PostedReceiving> = db.withTransaction {
        val h=header()
        val rows=when(h.version) {
            0->emptyList()
            in 1..4->legacy(h.version)
            else->db.workspace().postedReceivingRecordDocuments().map {doc->
                val json=JSONObject(doc.payload)
                val rawOrdinal=json.get("ordinal");if(rawOrdinal !is Number) bad()
                val n=rawOrdinal.toString().toLongOrNull() ?: bad()
                val row=PostedReceivingCodec.decodeObject(json).single()
                if(doc.revision!=1L || doc.id!=PREFIX+row.id) bad()
                n to row
            }.sortedBy {it.first}.also {entries->
                if(entries.size.toLong()!=h.count || entries.withIndex().any {it.value.first!=it.index.toLong()}) bad()
            }.map {it.second}
        }
        if(rows.map {it.id}.distinct().size!=rows.size || rows.map {it.commandId}.distinct().size!=rows.size) bad()
        if(rows.map {it.draft.id}.distinct().size!=rows.size || rows.mapNotNull {it.draft.order?.id}.distinct().size!=rows.count {it.draft.order!=null}) bad()
        rows
    }
    /** Single immutable TTN read: never decodes the full normalized history for a manual send. */
    suspend fun find(id:String):PostedReceiving? = db.withTransaction {
        val h=header()
        if(h.version==0) return@withTransaction null
        if(h.version in 1..4) return@withTransaction all().singleOrNull {it.id==id}
        val doc=db.workspace().document(PREFIX+id) ?: return@withTransaction null
        try {
            val json=JSONObject(doc.payload)
            val rawOrdinal=json.get("ordinal");if(rawOrdinal !is Number) bad()
            val ordinal=rawOrdinal.toString().toLongOrNull() ?: bad()
            val row=PostedReceivingCodec.decodeObject(json).single()
            if(doc.revision!=1L || row.id!=id || ordinal<0 || ordinal>=h.count) bad()
            row
        } catch(e:CatalogFailure) {throw e} catch(_:Exception) {bad()}
    }
    /** Bounded report read. Legacy snapshots retain the complete validated fallback. */
    suspend fun between(from: Long,through: Long): List<PostedReceiving> = db.withTransaction {
        if(from>through) return@withTransaction emptyList()
        val h=header()
        if(h.version==0) return@withTransaction emptyList()
        if(h.version in 1..4) return@withTransaction all().filter {it.at in from..through}
        // Guard malformed routing data: include it for validation instead of silently skipping it.
        val at="CASE WHEN json_valid(payload) THEN CASE WHEN json_type(payload,'$.items[0].at')='integer' AND typeof(json_extract(payload,'$.items[0].at'))='integer' AND json_extract(payload,'$.items[0].at')>=0 THEN json_extract(payload,'$.items[0].at') ELSE NULL END ELSE NULL END"
        val entries=db.openHelper.readableDatabase.query("SELECT id,revision,payload FROM workspace_documents WHERE id>=? AND id<? AND (($at) IS NULL OR ($at)>=? AND ($at)<=?)",arrayOf(PREFIX,"receiving-entry;",from,through)).use {c->
            buildList {while(c.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val json=JSONObject(c.getString(2));val rawOrdinal=json.get("ordinal")
                if(rawOrdinal !is Number) bad()
                val n=rawOrdinal.toString().toLongOrNull() ?: bad()
                val row=PostedReceivingCodec.decodeObject(json).single()
                if(c.getLong(1)!=1L || c.getString(0)!=PREFIX+row.id || n<0 || n>=h.count || row.at !in from..through) bad()
                add(n to row)
            }}
        }.sortedBy {it.first}
        val rows=entries.map {it.second}
        if(entries.map {it.first}.distinct().size!=entries.size || rows.map {it.commandId}.distinct().size!=rows.size ||
            rows.map {it.draft.id}.distinct().size!=rows.size || rows.mapNotNull {it.draft.order?.id}.distinct().size!=rows.count {it.draft.order!=null}) bad()
        rows
    }
    private suspend fun insert(row: PostedReceiving,ordinal: Long) {
        val key=PREFIX+row.id
        if(db.workspace().document(key)!=null) bad()
        val payload=JSONObject(PostedReceivingCodec.encode(listOf(row))).put("ordinal",ordinal).toString()
        db.workspace().put(WorkspaceDocument(key,1,payload))
    }
    suspend fun upgradeOnStartup() {
        val needed=db.withTransaction {header().version in 1..4}
        // A normal recreation during the APK installer must not acquire its already closed write gate.
        if(needed) InstallationGate.write {db.withTransaction {promoteLegacy()}}
    }
    /** Run only after startup has verified any pending restore fingerprint. No financial revisions change. */
    suspend fun promoteLegacy(checkpoint: ()->Unit={}) {
        check(db.inTransaction())
        val h=header();if(h.version !in 1..4) return
        val old=all()
        old.forEachIndexed {i,m->insert(m,i.toLong());checkpoint()}
        db.workspace().put(WorkspaceDocument(PostedReceivingCodec.KEY,h.revision,JSONObject().put("version",5).put("count",old.size).toString()))
        checkpoint()
    }
    /** All inserts, root replacement, stock, cost, order, result and audit commit or roll back together. */
    suspend fun append(row: PostedReceiving,checkpoint: ()->Unit={}) {
        check(db.inTransaction())
        val h=header()
        var count=h.count
        if(h.version in 1..4) {
            val old=all() // Preserve and validate facts before replacing the root; no commands are replayed.
            for(m in old) {insert(m,count++);checkpoint()}
        }
        insert(row,count);checkpoint()
        db.workspace().put(WorkspaceDocument(PostedReceivingCodec.KEY,Math.addExact(h.revision,1),JSONObject().put("version",5).put("count",Math.addExact(count,1)).toString()))
        checkpoint()
    }
}

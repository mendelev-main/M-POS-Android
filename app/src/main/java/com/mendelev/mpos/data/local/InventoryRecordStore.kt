package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.warehouse.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** Separates immutable closed counts from the live config/draft without changing Room schema. */
internal class InventoryRecordStore(private val db: CatalogDatabase) {
    companion object {const val PREFIX="inventory-entry:"}
    data class State(val revision: Long,val document: InventoryDocument)
    private data class Header(val revision: Long,val version: Int,val count: Long,val head: String)
    private fun bad(): Nothing=throw CatalogFailure("inventoryFormat","Не удалось прочитать инвентаризацию. Данные не сброшены")
    private fun header(): Header = try {
        val actual=db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM workspace_documents WHERE id>=? AND id<?",arrayOf(PREFIX,"inventory-entry;")).use {it.moveToFirst();it.getLong(0)}
        db.openHelper.readableDatabase.query("SELECT revision,json_extract(payload,'$.version'),json_type(payload,'$.version'),json_type(payload,'$.history'),json_extract(payload,'$.historyCount'),json_type(payload,'$.historyCount'),json_remove(payload,'$.history') FROM workspace_documents WHERE id=?",arrayOf(InventoryCodec.KEY)).use {c->
            if(!c.moveToFirst()) {if(actual!=0L) bad();return@use Header(0,0,0,InventoryCodec.encode(InventoryDocument()))}
            if(c.getString(2)!="integer" || c.getLong(0)<0) bad()
            val version=c.getLong(1)
            when(version) {
                1L,2L->{if(actual!=0L) bad()}
                3L,4L->{if(actual!=0L || c.getString(3)!="array") bad()}
                5L->{if(!c.isNull(3) || c.getString(5)!="integer" || c.getLong(4)!=actual) bad()}
                else->bad()
            }
            Header(c.getLong(0),version.toInt(),actual,c.getString(6))
        }
    } catch(e:CatalogFailure) {throw e} catch(_:Exception) {bad()}
    private fun head(h: Header): InventoryDocument {
        val j=JSONObject(h.head)
        if(h.version==5) j.put("version",4)
        j.put("history",JSONArray())
        return InventoryCodec.decode(j.toString())
    }
    private fun record(raw: String,version: Int): InventoryRecord {
        val j=JSONObject(InventoryCodec.encode(InventoryDocument()))
            .put("version",version).put("history",JSONArray().put(JSONObject(raw)))
        return InventoryCodec.decode(j.toString()).history.single()
    }
    private suspend fun history(h: Header): List<InventoryRecord> = when(h.version) {
        0,1,2->emptyList()
        3,4->buildList {
            // Extract one legacy history item per CursorWindow row; the root may exceed 2MiB.
            db.openHelper.readableDatabase.query("SELECT value,type FROM json_each((SELECT payload FROM workspace_documents WHERE id=?),'$.history') ORDER BY CAST(key AS INTEGER)",arrayOf(InventoryCodec.KEY)).use {c->
                while(c.moveToNext()) {currentCoroutineContext().ensureActive();if(c.getString(1)!="object") bad();add(record(c.getString(0),h.version))}
            }
        }
        else->db.workspace().inventoryRecordDocuments().map {d->
            currentCoroutineContext().ensureActive()
            val j=JSONObject(d.payload)
            if(j.get("version").toString()!="4" || j.get("ordinal") !is Number) bad()
            val n=j.get("ordinal").toString().toLongOrNull() ?: bad()
            val decoded=InventoryCodec.decode(j.toString())
            if(decoded.config!=InventoryConfig() || decoded.draft!=null || decoded.history.size!=1) bad()
            val row=decoded.history.single()
            if(d.revision!=1L || d.id!=PREFIX+row.id) bad()
            n to row
        }.sortedBy {it.first}.also {rows->
            if(rows.size.toLong()!=h.count || rows.withIndex().any {it.value.first!=it.index.toLong()}) bad()
        }.map {it.second}
    }
    fun hasActiveProduct(id: String): Boolean=head(header()).draft?.products?.any {it.id==id}==true
    suspend fun state(): State=db.withTransaction {
        val h=header()
        val d=head(h).copy(history=history(h))
        InventoryRules.validate(d)
        State(h.revision,d)
    }
    private suspend fun insert(r: InventoryRecord,ordinal: Long) {
        val key=PREFIX+r.id
        if(db.workspace().document(key)!=null) bad()
        val json=JSONObject(InventoryCodec.encode(InventoryDocument(history=listOf(r)))).put("ordinal",ordinal)
        db.workspace().put(WorkspaceDocument(key,1,json.toString()))
    }
    private suspend fun putHead(d: InventoryDocument,revision: Long) {
        val j=JSONObject(InventoryCodec.encode(d.copy(history=emptyList()))).put("version",5).put("historyCount",d.history.size)
        j.remove("history")
        db.workspace().put(WorkspaceDocument(InventoryCodec.KEY,revision,j.toString()))
    }
    suspend fun upgradeOnStartup() {
        if(db.withTransaction {header().version in 1..4}) InstallationGate.write {db.withTransaction {promoteLegacy()}}
    }
    /** Never call on a frozen restore candidate; startup verifies activation fingerprint first. */
    suspend fun promoteLegacy(checkpoint: ()->Unit={}) {
        check(db.inTransaction())
        if(header().version !in 1..4) return
        val s=state()
        s.document.history.forEachIndexed {i,r->insert(r,i.toLong());checkpoint()}
        putHead(s.document,s.revision);checkpoint()
    }
    /** Called in the same transaction as stock/result/audit. Existing records cannot change. */
    suspend fun write(old: State,next: InventoryDocument,checkpoint: ()->Unit={}) {
        check(db.inTransaction())
        val h=header()
        if(h.revision!=old.revision) bad()
        InventoryRules.validate(next)
        val previous=old.document.history
        if(next.history.size !in previous.size..previous.size+1 || next.history.take(previous.size)!=previous) bad()
        if(h.version in 1..4) previous.forEachIndexed {i,r->insert(r,i.toLong());checkpoint()}
        if(next.history.size>previous.size) {insert(next.history.last(),previous.size.toLong());checkpoint()}
        putHead(next,Math.addExact(old.revision,1));checkpoint()
    }
}

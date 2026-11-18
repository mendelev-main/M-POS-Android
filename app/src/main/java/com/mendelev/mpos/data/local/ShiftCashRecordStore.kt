package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.core.operations.InstallationGate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.shift.ShiftCashMovement
import org.json.JSONObject

/** Row format inside the existing Room table: no SQLite/schema/identity change.
 * Reading never migrates a frozen restore candidate. Promotion runs after verified startup, or inside the next cash transaction.
 */
internal class ShiftCashRecordStore(private val db: CatalogDatabase) {
    companion object {const val PREFIX="cash-entry:"}
    private data class Header(val revision: Long,val version: Int,val count: Long)
    private fun bad(): Nothing=throw CatalogFailure("cashFormat","Не удалось прочитать движения наличных. Данные не сброшены")
    private fun header(indexed: Boolean=false): Header {
        try {
            val actual=if(indexed) ShiftReadIndex(db).cashCount() else db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM workspace_documents WHERE id>=? AND id<?",arrayOf(PREFIX,"cash-entry;")).use {it.moveToFirst();it.getLong(0)}
            return db.openHelper.readableDatabase.query("SELECT revision,json_extract(payload,'$.version'),json_type(payload,'$.version'),json_type(payload,'$.items'),json_extract(payload,'$.count'),json_type(payload,'$.count') FROM workspace_documents WHERE id=?",arrayOf(ShiftCashCodec.KEY)).use {c->
                if(!c.moveToFirst()) {if(actual!=0L) bad();return@use Header(0,0,0)}
                if(c.getString(2)!="integer" || c.getLong(0)<0) bad()
                when(c.getLong(1)) {
                    1L->{if(c.getString(3)!="array" || actual!=0L) bad();Header(c.getLong(0),1,0)}
                    2L->{if(!c.isNull(3) || c.getString(5)!="integer" || c.getLong(4)!=actual || actual<0) bad();Header(c.getLong(0),2,actual)}
                    else->bad()
                }
            }
        } catch(e:CatalogFailure) {throw e} catch(_:Exception) {bad()}
    }
    private suspend fun legacy(): List<ShiftCashMovement> {
        // JSON1 returns one item per cursor row, even when the old root exceeds CursorWindow.
        val rows=mutableListOf<ShiftCashMovement>()
        db.openHelper.readableDatabase.query("SELECT value,type FROM json_each((SELECT payload FROM workspace_documents WHERE id=?),'$.items') ORDER BY CAST(key AS INTEGER)",arrayOf(ShiftCashCodec.KEY)).use {c->
            while(c.moveToNext()) {
                currentCoroutineContext().ensureActive()
                if(c.getString(1)!="object") bad()
                rows+=ShiftCashCodec.decode("{\"version\":1,\"items\":[${c.getString(0)}]}").single()
            }
        }
        return rows
    }
    suspend fun all(): List<ShiftCashMovement> = db.withTransaction {
        val h=header()
        val rows=when(h.version) {
            0->emptyList()
            1->legacy()
            else->db.workspace().cashRecordDocuments().map {doc->modernRow(doc,h)
            }.sortedBy {it.first}.also {entries->
                if(entries.size.toLong()!=h.count || entries.withIndex().any {it.value.first!=it.index.toLong()}) bad()
            }.map {it.second}
        }
        if(rows.map {it.id}.distinct().size!=rows.size || rows.map {it.command.commandId}.distinct().size!=rows.size) bad()
        for(id in rows.map {it.command.shiftId}.distinct()) if(db.shifts().shift(id)==null) bad()
        rows
    }
    private fun modernRow(doc: WorkspaceDocument,h: Header): Pair<Long,ShiftCashMovement> {
        val json=JSONObject(doc.payload)
        if(json.get("ordinal") !is Number) bad()
        val n=json.get("ordinal").toString().toLongOrNull() ?: bad()
        val row=ShiftCashCodec.decodeObject(json).single()
        if(doc.revision!=1L || doc.id!=PREFIX+row.id || n<0 || n>=h.count) bad()
        return n to row
    }
    /** Select payloads in SQLite; global backup validation still uses all(). Legacy remains read-only. */
    suspend fun inShifts(ids: Collection<String>): List<ShiftCashMovement> = db.withTransaction {
        val h=header(indexed=true)
        val selected=ids.toSet()
        if(selected.isEmpty() || h.version==0) return@withTransaction emptyList()
        if(h.version==1) return@withTransaction all().filter {it.command.shiftId in selected}
        // Stay below the SQLite bind limit even for internal callers selecting many shifts.
        val entries=selected.toList().chunked(400).flatMap {part->
            ShiftReadIndex(db).cashDocuments(part).map {modernRow(it,h)}
        }.sortedBy {it.first}
        val rows=entries.map {it.second}
        if(entries.map {it.first}.distinct().size!=entries.size || rows.map {it.command.commandId}.distinct().size!=rows.size) bad()
        for(id in rows.map {it.command.shiftId}.distinct()) if(id !in selected || db.shifts().shift(id)==null) bad()
        rows
    }
    /** A replay verifies its exact immutable result instead of decoding unrelated cash history. */
    suspend fun movement(id: String): ShiftCashMovement? = db.withTransaction {
        val h=header(indexed=true)
        when(h.version) {
            0->null
            1->all().singleOrNull {it.id==id}
            else->db.workspace().document(PREFIX+id)?.let {doc->
                modernRow(doc,h).second.also {if(db.shifts().shift(it.command.shiftId)==null) bad()}
            }
        }
    }
    private suspend fun insert(row: ShiftCashMovement,ordinal: Long) {
        val key=PREFIX+row.id
        if(db.workspace().document(key)!=null) bad()
        val payload=JSONObject(ShiftCashCodec.encode(listOf(row))).put("ordinal",ordinal).toString()
        db.workspace().put(WorkspaceDocument(key,1,payload))
    }
    suspend fun upgradeOnStartup() {
        val needed=db.withTransaction {header().version==1}
        // A normal recreation during the APK installer must not acquire its already closed write gate.
        if(needed) InstallationGate.write {db.withTransaction {promoteLegacy()}}
    }
    /** Run only after startup has verified any pending restore fingerprint. No financial revisions change. */
    suspend fun promoteLegacy(checkpoint: ()->Unit={}) {
        check(db.inTransaction())
        val h=header();if(h.version!=1) return
        val old=all()
        old.forEachIndexed {i,m->insert(m,i.toLong());checkpoint()}
        db.workspace().put(WorkspaceDocument(ShiftCashCodec.KEY,h.revision,JSONObject().put("version",2).put("count",old.size).toString()))
        checkpoint()
    }
    /** All inserts, root replacement, shift register, result and audit commit or roll back together. */
    suspend fun append(row: ShiftCashMovement,checkpoint: ()->Unit={}) {
        check(db.inTransaction())
        val h=header(indexed=true)
        var count=h.count
        if(h.version==1) {
            val old=all() // Preserve and validate facts before replacing the root; no commands are replayed.
            for(m in old) {insert(m,count++);checkpoint()}
        }
        insert(row,count);checkpoint()
        db.workspace().put(WorkspaceDocument(ShiftCashCodec.KEY,Math.addExact(h.revision,1),JSONObject().put("version",2).put("count",Math.addExact(count,1)).toString()))
        checkpoint()
    }
}

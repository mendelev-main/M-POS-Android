package com.mendelev.mpos.data.local

import com.mendelev.mpos.domain.shift.ShiftDashboardRules

/** Derived, connection-local TEMP state. Must run on Room's primary connection in withTransaction.
 * Nothing here is included in main.sqlite_master, archive fingerprints or financial facts.
 */
internal class ShiftReadIndex(private val db: CatalogDatabase) {
    companion object {
        private const val META="mpos_a10_meta"
        private const val CASH="mpos_a10_cash"
        private const val NUMBERS="mpos_a10_numbers"
        private val triggers=listOf("mpos_a10_cash_insert","mpos_a10_cash_update","mpos_a10_cash_delete","mpos_a10_shift_insert","mpos_a10_shift_update","mpos_a10_shift_delete")
        internal fun cashSelectionSql(bindCount: Int): String {
            require(bindCount in 1..400)
            val binds=List(bindCount) {"?"}.joinToString(",")
            // Unroutable rows have NULL shiftId: UNION ALL cannot duplicate them.
            return "SELECT d.id,d.revision,d.payload FROM temp.$CASH i JOIN main.workspace_documents d ON d.id=i.id WHERE i.shiftId IN ($binds) UNION ALL SELECT d.id,d.revision,d.payload FROM temp.$CASH i JOIN main.workspace_documents d ON d.id=i.id WHERE i.bad=1 ORDER BY 1"
        }
        private fun prefix(id: String)="($id>='cash-entry:' AND $id<'cash-entry;')"
        private fun bad(payload: String)="CASE WHEN json_valid($payload) THEN CASE WHEN json_type($payload,'$.items')='array' AND json_array_length($payload,'$.items')=1 AND json_type($payload,'$.items[0].shiftId')='text' THEN 0 ELSE 1 END ELSE 1 END"
        private fun route(payload: String)="CASE WHEN (${bad(payload)})=0 THEN json_extract($payload,'$.items[0].shiftId') ELSE NULL END"
    }
    private val sql get()=db.openHelper.writableDatabase
    private fun long(query: String)=sql.query(query).use {check(it.moveToFirst());it.getLong(0)}
    private fun common() {
        check(db.inTransaction()) {"Shift read index requires the primary transaction connection"}
        val version=long("PRAGMA main.data_version")
        val present=long("SELECT COUNT(*) FROM sqlite_temp_master WHERE type='table' AND name='$META'")!=0L
        if(present && sql.query("SELECT format,dataVersion FROM temp.$META WHERE id=1").use {it.moveToFirst() && it.getLong(0)==1L && it.getLong(1)==version}) return
        // Another connection committed, or the primary connection was replaced: rebuild from main.
        for(name in triggers) sql.execSQL("DROP TRIGGER IF EXISTS temp.$name")
        for(name in listOf(CASH,NUMBERS,META)) sql.execSQL("DROP TABLE IF EXISTS temp.$name")
        sql.execSQL("CREATE TEMP TABLE $META(id INTEGER PRIMARY KEY,format INTEGER NOT NULL,dataVersion INTEGER NOT NULL,cashReady INTEGER NOT NULL,cashCount INTEGER NOT NULL,numbersDirty INTEGER NOT NULL)")
        sql.execSQL("INSERT INTO temp.$META VALUES(1,1,?,0,0,1)",arrayOf(version))
        sql.execSQL("CREATE TEMP TABLE $NUMBERS(id TEXT PRIMARY KEY,number INTEGER NOT NULL)")
        for(action in listOf("INSERT","DELETE")) sql.execSQL("CREATE TEMP TRIGGER mpos_a10_shift_${action.lowercase()} AFTER $action ON main.shifts BEGIN UPDATE $META SET numbersDirty=1 WHERE id=1; END")
        sql.execSQL("CREATE TEMP TRIGGER mpos_a10_shift_update AFTER UPDATE OF id,openedAt,sourceShiftId ON main.shifts WHEN OLD.id IS NOT NEW.id OR OLD.openedAt IS NOT NEW.openedAt OR OLD.sourceShiftId IS NOT NEW.sourceShiftId BEGIN UPDATE $META SET numbersDirty=1 WHERE id=1; END")
    }
    private fun cash() {
        common()
        if(long("SELECT cashReady FROM temp.$META WHERE id=1")==1L) return
        sql.execSQL("CREATE TEMP TABLE $CASH(id TEXT PRIMARY KEY,shiftId TEXT,bad INTEGER NOT NULL)")
        sql.execSQL("CREATE INDEX temp.mpos_a10_cash_shift ON $CASH(shiftId)")
        sql.execSQL("CREATE INDEX temp.mpos_a10_cash_bad ON $CASH(bad)")
        sql.execSQL("INSERT INTO temp.$CASH SELECT id,${route("payload")},${bad("payload")} FROM main.workspace_documents WHERE ${prefix("id")}")
        sql.execSQL("UPDATE temp.$META SET cashReady=1,cashCount=(SELECT COUNT(*) FROM temp.$CASH) WHERE id=1")
        val add="UPDATE $META SET cashCount=cashCount+1-(SELECT COUNT(*) FROM $CASH WHERE id=NEW.id) WHERE id=1; INSERT OR REPLACE INTO $CASH VALUES(NEW.id,${route("NEW.payload")},${bad("NEW.payload")});"
        val remove="UPDATE $META SET cashCount=cashCount-(SELECT COUNT(*) FROM $CASH WHERE id=OLD.id) WHERE id=1; DELETE FROM $CASH WHERE id=OLD.id;"
        sql.execSQL("CREATE TEMP TRIGGER mpos_a10_cash_insert AFTER INSERT ON main.workspace_documents WHEN ${prefix("NEW.id")} BEGIN $add END")
        sql.execSQL("CREATE TEMP TRIGGER mpos_a10_cash_delete AFTER DELETE ON main.workspace_documents WHEN ${prefix("OLD.id")} BEGIN $remove END")
        // Handles ordinary updates, ID changes and UPDATE OR REPLACE without relying on recursive delete triggers.
        sql.execSQL("CREATE TEMP TRIGGER mpos_a10_cash_update AFTER UPDATE ON main.workspace_documents WHEN ${prefix("OLD.id")} OR ${prefix("NEW.id")} BEGIN $remove UPDATE $META SET cashCount=cashCount+1-(SELECT COUNT(*) FROM $CASH WHERE id=NEW.id) WHERE id=1 AND ${prefix("NEW.id")}; INSERT OR REPLACE INTO $CASH SELECT NEW.id,${route("NEW.payload")},${bad("NEW.payload")} WHERE ${prefix("NEW.id")}; END")
    }
    fun cashCount(): Long {cash();return long("SELECT cashCount FROM temp.$META WHERE id=1")}
    fun cashDocuments(ids: List<String>): List<WorkspaceDocument> {
        cash()
        return sql.query(cashSelectionSql(ids.size),ids.toTypedArray()).use {c->buildList {while(c.moveToNext()) add(WorkspaceDocument(c.getString(0),c.getLong(1),c.getString(2)))}}
    }
    suspend fun numbers(ids: Collection<String>): Map<String,Int> {
        common()
        if(ids.isEmpty()) return emptyMap()
        if(long("SELECT numbersDirty FROM temp.$META WHERE id=1")==1L) {
            val numbers=ShiftDashboardRules.numbers(db.shifts().sequence())
            sql.execSQL("DELETE FROM temp.$NUMBERS")
            sql.compileStatement("INSERT INTO temp.$NUMBERS(id,number) VALUES(?,?)").use {stmt->numbers.forEach {(id,n)->stmt.clearBindings();stmt.bindString(1,id);stmt.bindLong(2,n.toLong());stmt.executeInsert()}}
            sql.execSQL("UPDATE temp.$META SET numbersDirty=0 WHERE id=1")
        }
        return buildMap {for(part in ids.toSet().toList().chunked(400)) {
            sql.query("SELECT id,number FROM temp.$NUMBERS WHERE id IN (${List(part.size) {"?"}.joinToString(",")})",part.toTypedArray()).use {c->while(c.moveToNext()) put(c.getString(0),c.getInt(1))}
        }}.also {check(it.keys==ids.toSet()) {"Не найдены номера смен"}}
    }
}

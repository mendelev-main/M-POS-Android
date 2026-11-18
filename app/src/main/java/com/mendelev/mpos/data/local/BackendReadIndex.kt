package com.mendelev.mpos.data.local

import java.util.UUID

/** Connection-local derived state. Caller holds a Room transaction on the primary connection.
 * Neither indices nor counters are part of the main schema, backup or financial facts.
 */
internal class BackendReadIndex(private val db: CatalogDatabase) {
    companion object {
        private const val META="mpos_a11_meta"
        private const val ONLINE="mpos_a11_online"
        private val actions=listOf("insert","update","delete")
        private val tables=listOf("products","recipe_components","stock_balances","workspace_documents")
        private val triggerNames=tables.flatMap {t->actions.map {"mpos_a11_${t}_$it"}}+actions.map {"mpos_a11_online_$it"}
        private fun prefix(id: String)="($id>='backend-online:' AND $id<'backend-online;')"
        private fun valid(p: String)="""CASE WHEN json_valid($p) THEN CASE WHEN
            json_type($p,'$.records')='array' AND json_array_length($p,'$.records')=1 AND
            json_type($p,'$.records[0].target')='text' AND json_type($p,'$.records[0].dataset')='text' AND json_type($p,'$.records[0].sessionId')='text' AND
            json_type($p,'$.records[0].accepted') IN ('true','false') AND json_type($p,'$.records[0].ready') IN ('true','false') AND
            json_type($p,'$.records[0].readyConfirmed') IN ('true','false') AND json_type($p,'$.records[0].settled') IN ('true','false') AND
            (json_type($p,'$.records[0].cancelled') IS NULL OR json_type($p,'$.records[0].cancelled') IN ('true','false')) AND
            (json_type($p,'$.records[0].cancelPending') IS NULL OR json_type($p,'$.records[0].cancelPending') IN ('true','false'))
            THEN 1 ELSE 0 END ELSE 0 END"""
        private fun field(p: String,name: String)="CASE WHEN (${valid(p)})=1 THEN json_extract($p,'$.records[0].$name') ELSE NULL END"
        private fun projection(id: String,p: String): String {
            val good="((${valid(p)})=1 AND $id=('backend-online:' || ${field(p,"sessionId")}))"
            val accepted=field(p,"accepted");val ready=field(p,"ready");val confirmed=field(p,"readyConfirmed");val settled=field(p,"settled")
            val cancelled="COALESCE(${field(p,"cancelled")},0)";val cancel="COALESCE(${field(p,"cancelPending")},0)";val conflict="COALESCE(${field(p,"conflict")},'')"
            return "$id AS id,${field(p,"target")} AS target,${field(p,"dataset")} AS dataset,${field(p,"sessionId")} AS session,CASE WHEN $good THEN 0 ELSE 1 END AS bad,"+
                "CASE WHEN $good AND $cancelled=0 AND ($settled=0 OR $confirmed=0) THEN 1 ELSE 0 END AS active,"+
                "CASE WHEN $good AND $cancelled=0 AND ($settled=0 OR $confirmed=0) AND ($cancel=1 OR $conflict='' AND ($accepted=0 OR $ready=1 AND $confirmed=0)) THEN 1 ELSE 0 END AS ack,"+
                "CASE WHEN $good AND $cancelled=0 AND $settled=0 THEN 1 ELSE 0 END AS settlement"
        }
        private fun flag(p: String,field: String)="CASE WHEN json_valid($p) THEN json_extract($p,'$.$field') ELSE $p END"
        private fun metadata(id: String)="($id='web-catalog-basis' OR $id='web-original-source' OR ($id>='catalog-product:' AND $id<'catalog-product;'))"
    }
    private val sql get()=db.openHelper.writableDatabase
    private fun long(query: String)=sql.query(query).use {check(it.moveToFirst());it.getLong(0)}
    private fun common() {
        check(db.inTransaction())
        val version=long("PRAGMA main.data_version")
        val present=long("SELECT COUNT(*) FROM sqlite_temp_master WHERE type='table' AND name='$META'")!=0L
        if(present && sql.query("SELECT dataVersion FROM temp.$META WHERE id=1").use {it.moveToFirst() && it.getLong(0)==version}) return
        triggerNames.forEach {sql.execSQL("DROP TRIGGER IF EXISTS temp.$it")}
        sql.execSQL("DROP TABLE IF EXISTS temp.$ONLINE");sql.execSQL("DROP TABLE IF EXISTS temp.$META")
        sql.execSQL("CREATE TEMP TABLE $META(id INTEGER PRIMARY KEY,nonce TEXT NOT NULL,dataVersion INTEGER NOT NULL,inventoryDirty INTEGER NOT NULL,metadataDirty INTEGER NOT NULL,inventoryHash TEXT NOT NULL,metadataHash TEXT NOT NULL,onlineReady INTEGER NOT NULL)")
        sql.execSQL("INSERT INTO temp.$META VALUES(1,?,?,1,1,'','',0)",arrayOf(UUID.randomUUID().toString(),version))
        for(table in tables) for(action in actions) {
            val whenClause=when {
                table=="workspace_documents" && action=="insert"->"WHEN ${metadata("NEW.id")}"
                table=="workspace_documents" && action=="delete"->"WHEN ${metadata("OLD.id")}"
                table=="workspace_documents"->"WHEN ${metadata("OLD.id")} OR ${metadata("NEW.id")}"
                action!="update"->""
                table=="products"->"WHEN OLD.id IS NOT NEW.id OR OLD.unit IS NOT NEW.unit OR OLD.type IS NOT NEW.type OR OLD.noStockTracking IS NOT NEW.noStockTracking OR OLD.recipeYield IS NOT NEW.recipeYield"
                table=="stock_balances"->"WHEN OLD.productId IS NOT NEW.productId OR OLD.quantity IS NOT NEW.quantity"
                else->"WHEN OLD.ownerId IS NOT NEW.ownerId OR OLD.position IS NOT NEW.position OR OLD.productId IS NOT NEW.productId OR OLD.quantity IS NOT NEW.quantity OR OLD.unit IS NOT NEW.unit"
            }
            val field=if(table=="workspace_documents") "metadataDirty" else "inventoryDirty"
            sql.execSQL("CREATE TEMP TRIGGER mpos_a11_${table}_$action AFTER ${action.uppercase()} ON main.$table $whenClause BEGIN UPDATE $META SET $field=1 WHERE id=1; END")
        }
    }
    /** Stream exact length-delimited values into a digest; no retained raw history or list of all cells. */
    private fun fingerprint(queries: List<String>): String {
        val hash=java.security.MessageDigest.getInstance("SHA-256");val size=ByteArray(4)
        fun feed(value: String?) {
            if(value==null) {hash.update(0.toByte());return}
            hash.update(1.toByte());val bytes=value.toByteArray(Charsets.UTF_8)
            for(i in 0..3) size[i]=(bytes.size ushr (i*8)).toByte()
            hash.update(size);hash.update(bytes)
        }
        queries.forEachIndexed {i,query->
            feed("query$i")
            sql.query(query).use {c->while(c.moveToNext()) {feed("row");for(column in 0 until c.columnCount) {feed(c.getType(column).toString());feed(if(c.isNull(column)) null else c.getString(column))}}}
        }
        return hash.digest().joinToString("") {"%02x".format(it)}
    }
    fun availabilityToken(): String {
        common()
        val dirty=sql.query("SELECT inventoryDirty,metadataDirty FROM temp.$META WHERE id=1").use {it.moveToFirst();(it.getInt(0)!=0) to (it.getInt(1)!=0)}
        if(dirty.first) {
            val hash=fingerprint(listOf("SELECT id,unit,type,noStockTracking,recipeYield FROM main.products ORDER BY id",
                "SELECT ownerId,position,productId,quantity,unit FROM main.recipe_components ORDER BY ownerId,position",
                "SELECT productId,quantity FROM main.stock_balances ORDER BY productId"))
            sql.execSQL("UPDATE temp.$META SET inventoryHash=?,inventoryDirty=0 WHERE id=1",arrayOf(hash))
        }
        if(dirty.second) {
            val hash=fingerprint(listOf("SELECT id,CASE WHEN id IN ('web-catalog-basis','web-original-source') THEN payload ELSE NULL END,${flag("payload","sellingBasis")},${flag("payload","alwaysAvailableOnline")} FROM main.workspace_documents WHERE ${metadata("id")} ORDER BY id"))
            sql.execSQL("UPDATE temp.$META SET metadataHash=?,metadataDirty=0 WHERE id=1",arrayOf(hash))
        }
        return sql.query("SELECT nonce,inventoryHash,metadataHash FROM temp.$META WHERE id=1").use {it.moveToFirst();it.getString(0)+":"+it.getString(1)+":"+it.getString(2)}
    }
    private fun online() {
        common();if(long("SELECT onlineReady FROM temp.$META WHERE id=1")==1L) return
        sql.execSQL("CREATE TEMP TABLE $ONLINE(id TEXT PRIMARY KEY,target TEXT,dataset TEXT,session TEXT,bad INTEGER NOT NULL,active INTEGER NOT NULL,ack INTEGER NOT NULL,settlement INTEGER NOT NULL)")
        for(field in listOf("active","ack","settlement")) sql.execSQL("CREATE INDEX temp.mpos_a11_online_$field ON $ONLINE(target,$field,dataset)")
        sql.execSQL("CREATE INDEX temp.mpos_a11_online_bad ON $ONLINE(bad)")
        sql.execSQL("INSERT INTO temp.$ONLINE SELECT * FROM (SELECT ${projection("id","payload")} FROM main.workspace_documents WHERE ${prefix("id")}) WHERE bad=1 OR active=1")
        sql.execSQL("UPDATE temp.$META SET onlineReady=1 WHERE id=1")
        val add="DELETE FROM $ONLINE WHERE id=NEW.id; INSERT OR REPLACE INTO $ONLINE SELECT * FROM (SELECT ${projection("NEW.id","NEW.payload")}) WHERE ${prefix("NEW.id")} AND (bad=1 OR active=1);"
        sql.execSQL("CREATE TEMP TRIGGER mpos_a11_online_insert AFTER INSERT ON main.workspace_documents WHEN ${prefix("NEW.id")} BEGIN $add END")
        sql.execSQL("CREATE TEMP TRIGGER mpos_a11_online_delete AFTER DELETE ON main.workspace_documents WHEN ${prefix("OLD.id")} BEGIN DELETE FROM $ONLINE WHERE id=OLD.id; END")
        sql.execSQL("CREATE TEMP TRIGGER mpos_a11_online_update AFTER UPDATE ON main.workspace_documents WHEN ${prefix("OLD.id")} OR ${prefix("NEW.id")} BEGIN DELETE FROM $ONLINE WHERE id=OLD.id; $add END")
    }
    fun records(target: String,dataset: String?=null,recovery: Boolean=false): List<WorkspaceDocument> {
        online()
        val base="SELECT d.id,d.revision,d.payload FROM temp.$ONLINE i JOIN main.workspace_documents d ON d.id=i.id WHERE "
        val bad=base+"i.bad=1 ORDER BY 1"
        val query: String;val args: Array<out Any?>
        if(recovery) {
            require(dataset!=null)
            query=base+"i.target=? AND i.dataset=? AND i.ack=1 UNION ALL "+base+
                "i.target=? AND i.dataset=? AND i.settlement=1 AND i.ack=0 AND EXISTS(SELECT 1 FROM main.receipts r WHERE r.sessionId=i.session) UNION ALL "+bad
            args=arrayOf(target,dataset,target,dataset)
        } else {query=base+"i.target=? AND i.active=1 AND (? IS NULL OR i.dataset=?) UNION ALL "+bad;args=arrayOf(target,dataset,dataset)}
        return sql.query(query,args).use {c->buildList {while(c.moveToNext()) add(WorkspaceDocument(c.getString(0),c.getLong(1),c.getString(2)))}}
    }
}

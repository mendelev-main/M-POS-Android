package com.mendelev.mpos

import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.data.local.CatalogIndexes
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import kotlin.math.ceil

/** Synthetic SQL-only workload: measurements are evidence, never timing assertions or financial fixtures. */
class IndexQueryBenchmarkTest {
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private val context=instrumentation.targetContext
    private data class Query(val name: String,val sql: String,val args: Array<String>,val index: String)
    private fun create(file: File): SQLiteDatabase {
        val schema=instrumentation.context.assets.open("com.mendelev.mpos.data.local.CatalogDatabase/9.json").bufferedReader().use {JSONObject(it.readText()).getJSONObject("database")}
        return SQLiteDatabase.openOrCreateDatabase(file,null).also {db->
            val a=schema.getJSONArray("entities")
            for(i in 0 until a.length()) {val e=a.getJSONObject(i);val table=e.getString("tableName");db.execSQL(e.getString("createSql").replace("\${TABLE_NAME}",table));val indexes=e.optJSONArray("indices");if(indexes!=null) for(j in 0 until indexes.length()) db.execSQL(indexes.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}",table))}
            val setup=schema.getJSONArray("setupQueries");for(i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.version=9;db.enableWriteAheadLogging();db.execSQL("PRAGMA foreign_keys=ON");db.execSQL("PRAGMA synchronous=NORMAL")
        }
    }
    private fun row(db: SQLiteDatabase,id: String,time: Long,product: String) {
        db.execSQL("INSERT INTO shifts VALUES(?,'r','a','Cashier',?,'UTC',0,NULL,?,0,0,0,NULL)",arrayOf(id,time,time))
        db.execSQL("INSERT INTO receipts VALUES(?,?,?,?,1,?,100,0,100,0,?)",arrayOf(id,"c-$id","s-$id",id,time,"x".repeat(64)))
        db.execSQL("INSERT INTO refunds VALUES(?,?,?,?, 'a',?,100,0,100,0,'h',?)",arrayOf(id,id,"f-$id",id,time,"x".repeat(64)))
        db.execSQL("INSERT INTO stock_movements VALUES(?,?,'1','opening',?,?,NULL,'piece')",arrayOf(id,product,"m-$id",time))
    }
    private fun checkpoint(db: SQLiteDatabase) {db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null).use {check(it.moveToFirst() && it.getInt(0)==0)}}
    private fun populate(db: SQLiteDatabase,n: Int) {
        db.beginTransaction();try {
            for(i in 0..1000) db.execSQL("INSERT INTO products(id,name,searchKey,price,cost,revision,currency,unit,type) VALUES(?,?,?,'1','1',1,'BYN','piece','simple')",arrayOf("p-$i","Product $i","product $i"))
            for(i in 0 until n) row(db,"r${i.toString().padStart(8,'0')}",i/5L,if(i%4==0) "p-0" else "p-${i%1000}")
            db.setTransactionSuccessful()
        } finally {db.endTransaction()}
        checkpoint(db)
    }
    private fun values(db: SQLiteDatabase,q: Query): List<List<String?>> = db.rawQuery(q.sql,q.args).use {c->buildList {while(c.moveToNext()) add(List(c.columnCount) {if(c.isNull(it)) null else c.getString(it)})}}
    private fun plan(db: SQLiteDatabase,q: Query)=db.rawQuery("EXPLAIN QUERY PLAN "+q.sql,q.args).use {c->buildList {while(c.moveToNext()) add(c.getString(3))}.joinToString("; ")}
    private fun p95(samples: List<Double>)=samples.sorted()[(ceil(samples.size*.95).toInt()-1).coerceAtLeast(0)]
    private fun reads(db: SQLiteDatabase,queries: List<Query>)=JSONObject().also {report->queries.forEach {q->
        repeat(3) {values(db,q)}
        val times=List(15) {val start=SystemClock.elapsedRealtimeNanos();values(db,q);(SystemClock.elapsedRealtimeNanos()-start)/1_000_000.0}
        report.put(q.name,JSONObject().put("p95ms",p95(times)).put("plan",plan(db,q)))
    }}
    private fun writes(db: SQLiteDatabase,file: File,stage: String): JSONObject {
        var peak=0L
        val times=List(51) {i->
            val start=SystemClock.elapsedRealtimeNanos();db.beginTransaction();try {row(db,"$stage-$i",0,"p-1000");db.setTransactionSuccessful()} finally {db.endTransaction()}
            val elapsed=(SystemClock.elapsedRealtimeNanos()-start)/1_000_000.0;peak=maxOf(peak,File(file.path+"-wal").length());elapsed
        }
        val wal=File(file.path+"-wal").length();checkpoint(db)
        return JSONObject().put("transactionP95ms",p95(times)).put("dbBytes",file.length()).put("observedWriteWalPeakBytes",peak).put("walBeforeCheckpointBytes",wal)
    }
    @Test fun plansResultsReadWriteP95AndStorageOn10kAnd100k(): Unit {
        val reports=JSONArray()
        for(n in listOf(10_000,100_000)) {
            val root=File(context.cacheDir,"index-bench-${UUID.randomUUID()}").apply {mkdir()};val file=File(root,"data.db");val db=create(file)
            try {
                populate(db,n)
                val queries=listOf(
                    Query("receiptPage","SELECT * FROM receipts ORDER BY createdAt DESC,id ASC LIMIT 20 OFFSET 1000",emptyArray(),"index_receipts_createdAt_id"),
                    Query("refundRange","SELECT * FROM refunds WHERE createdAt>=? AND createdAt<=? ORDER BY createdAt,id",arrayOf((n/10).toString(),(n/10+50).toString()),"index_refunds_createdAt_id"),
                    Query("productStockHot","SELECT * FROM stock_movements WHERE productId=? ORDER BY createdAt DESC,id DESC",arrayOf("p-0"),"index_stock_movements_productId_createdAt_id"),
                    Query("productStockSparse","SELECT * FROM stock_movements WHERE productId=? ORDER BY createdAt DESC,id DESC",arrayOf("p-1"),"index_stock_movements_productId_createdAt_id"),
                    Query("shiftPage","SELECT * FROM shifts WHERE closedAt IS NOT NULL AND (? IS NULL OR closedAt<? OR (closedAt=? AND id<?)) ORDER BY closedAt DESC,id DESC LIMIT 11",arrayOf((n/10).toString(),(n/10).toString(),(n/10).toString(),"r99999999"),"index_shifts_closedAt_id")
                )
                val expected=queries.associate {it.name to values(db,it)}
                val before=reads(db,queries);val beforeWrite=writes(db,file,"before")
                val start=SystemClock.elapsedRealtimeNanos();db.beginTransaction();try {CatalogIndexes.statements.forEach(db::execSQL);db.setTransactionSuccessful()} finally {db.endTransaction()}
                val buildMs=(SystemClock.elapsedRealtimeNanos()-start)/1_000_000.0;val buildWal=File(file.path+"-wal").length();checkpoint(db)
                for(q in queries) {assertEquals(q.name,expected.getValue(q.name),values(db,q));val p=plan(db,q);assertTrue(p,p.contains(q.index));assertFalse(p,p.contains("TEMP B-TREE"))}
                val after=reads(db,queries);val afterWrite=writes(db,file,"after")
                reports.put(JSONObject().put("rowsPerTable",n).put("beforeReads",before).put("afterReads",after).put("beforeWrite",beforeWrite).put("afterWrite",afterWrite).put("indexBuildMs",buildMs).put("indexBuildWalBytes",buildWal))
            } finally {db.close();root.deleteRecursively()}
        }
        File(context.cacheDir,"a08-index-benchmark.json").writeText(JSONObject().put("benchmarkVersion",2).put("sdk",android.os.Build.VERSION.SDK_INT).put("sqliteVersion",SQLiteDatabase.create(null).use {db->db.rawQuery("SELECT sqlite_version()",null).use {it.moveToFirst();it.getString(0)}}).put("journal","WAL/NORMAL").put("workload","25% stock movements: hot product p-0; remaining spread across1000products; synthetic64-byte receipt/refund payloads").put("results",reports).toString(2))
    }
}

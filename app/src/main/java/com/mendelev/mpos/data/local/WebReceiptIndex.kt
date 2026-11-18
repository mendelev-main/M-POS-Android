package com.mendelev.mpos.data.local

import com.mendelev.mpos.domain.backup.*
import androidx.room.withTransaction
import org.json.JSONObject

/** Historical documents only: never ReceiptEntity/RefundEntity inserts or stock/cash commands. */
data class WebReceiptRecord(val key: String,val payload: String) {
    override fun toString()="WebReceiptRecord(REDACTED)"
    val data: JSONObject by lazy {JSONObject(payload)}
    val id get()=data.getString("id")
    val raw: JSONObject by lazy {JSONObject(data.getString("rawJson"))}
    val time get()=data.optLong("createdAt")
    val returned get()=raw.opt("returnedAt")?.toString()?.toBigDecimalOrNull()?.signum()==1
    val label get()=raw.optString("receiptDisplayNumber").takeIf {it.isNotBlank()}?.let {"Чек $it"} ?: "Чек Web · "+data.getString("sourceId")
    fun type()=when(raw.optString("orderType")) {"На месте"->"here";"С собой","На вынос"->"takeaway";"Доставка"->"delivery";else->null}
    fun paymentLabel()=when(raw.optString("method")) {"cash"->"Наличные";"card"->"Карта";"split","mixed"->"Наличные + карта";else->"Оплата Web"}
    /** UI summary only. This object is never passed to checkout/refund persistence. */
    fun summary()=ReceiptEntity(id,id,id,"",0,time,data.optLong("total"),0,0,0,"")
}
internal object WebReceiptIndex {
    const val PREFIX="web-receipt:"
    fun key(time: Long,id: String): String {require(time>=0);return PREFIX+(Long.MAX_VALUE-time).toString().padStart(19,'0')+":"+id}
    fun documents(source: WebBackupDocument): List<WorkspaceDocument> {
        val raw=WebValues.rows(source.root.fields["orders"])
        return WebReceiptHistory.map(source).mapIndexed {i,r->
            val id="web:"+r.id
            val key=key(r.timestamp ?: 0L,id)
            val p=JSONObject().put("version",1).put("id",id).put("sourceId",r.sourceId).put("source",source.preview.sha256)
                .put("createdAt",r.timestamp ?: JSONObject.NULL).put("total",r.total ?: JSONObject.NULL)
                .put("rawJson",WebSettingsMapping.value(raw[i]).toString())
            WorkspaceDocument(key,1,p.toString())
        }
    }
    fun validate(row: WorkspaceDocument) {
        require(row.id.startsWith(PREFIX) && row.revision==1L)
        val p=JSONObject(row.payload);require(p.getInt("version")==1 && p.getString("id").startsWith("web:"))
        val time=if(p.isNull("createdAt")) 0L else p.getLong("createdAt")
        require(time>=0 && row.id==key(time,p.getString("id")))
        require(JSONObject(p.getString("rawJson")).has("id") && Regex("[0-9a-f]{64}").matches(p.getString("source")))
    }
}
/** Transient read positions, never persisted to backups or financial records. */
data class ReceiptOrderCursor(val createdAt: Long,val id: String) {
    init {require(createdAt>=0 && id.isNotBlank())}
}
data class ReceiptHistoryCursor(val native: ReceiptOrderCursor?=null,val webKey: String?=null,val after: ReceiptOrderCursor?=null) {
    internal fun nativeAfter(): ReceiptOrderCursor?=listOfNotNull(native,after).maxWithOrNull(compareByDescending<ReceiptOrderCursor> {it.createdAt}.thenBy {it.id})
    internal fun webAfter(): String?=listOfNotNull(webKey,after?.let {WebReceiptIndex.key(it.createdAt,it.id)}).maxOrNull()
}
data class ReceiptHistoryPageResult(val native: List<ReceiptEntity>,val web: List<WebReceiptRecord>,val cursor: ReceiptHistoryCursor,val more: Boolean)
internal class ReceiptHistoryPaging(private val db: CatalogDatabase) {
    suspend fun page(cursor: ReceiptHistoryCursor=ReceiptHistoryCursor()): ReceiptHistoryPageResult = db.withTransaction {
        require(cursor.webKey==null || cursor.webKey.startsWith(WebReceiptIndex.PREFIX))
        val after=cursor.nativeAfter()
        val n=if(after==null) db.sales().historyFirst(PAGE_SIZE+1) else db.sales().historyAfter(after.createdAt,after.id,PAGE_SIZE+1)
        val webAfter=cursor.webAfter()
        val docs=if(webAfter==null) db.workspace().webReceiptFirst(PAGE_SIZE+1) else db.workspace().webReceiptAfter(webAfter,PAGE_SIZE+1)
        val w=docs.map {WebReceiptIndex.validate(it);WebReceiptRecord(it.id,it.payload)}
        combine(n,w,cursor)
    }
    companion object {
        const val PAGE_SIZE=20
        fun combine(n: List<ReceiptEntity>,w: List<WebReceiptRecord>,cursor: ReceiptHistoryCursor=ReceiptHistoryCursor()): ReceiptHistoryPageResult {
            require(n.size<=PAGE_SIZE+1 && w.size<=PAGE_SIZE+1)
            val all=n.map {Triple(it.createdAt,it.id,false)}+w.map {Triple(it.time,it.id,true)}
            require(all.map {it.second}.distinct().size==all.size) {"Повтор идентификатора чека"}
            val candidates=all.sortedWith(compareByDescending<Triple<Long,String,Boolean>> {it.first}.thenBy {it.second}).take(PAGE_SIZE)
            val ids=candidates.map {it.second}.toSet();val nr=n.filter {it.id in ids};val wr=w.filter {it.id in ids}
            // Only emitted rows advance source cursors; unconsumed lookahead must be re-read.
            val next=ReceiptHistoryCursor(nr.lastOrNull()?.let {ReceiptOrderCursor(it.createdAt,it.id)} ?: cursor.native,wr.lastOrNull()?.key ?: cursor.webKey,
                candidates.lastOrNull()?.let {ReceiptOrderCursor(it.first,it.second)} ?: cursor.after)
            return ReceiptHistoryPageResult(nr,wr,next,all.size>PAGE_SIZE)
        }
    }
}

package com.mendelev.mpos.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName="refunds", foreignKeys=[
    ForeignKey(entity=ReceiptEntity::class,parentColumns=["id"],childColumns=["receiptId"],onDelete=ForeignKey.RESTRICT),
    ForeignKey(entity=ShiftEntity::class,parentColumns=["id"],childColumns=["shiftId"],onDelete=ForeignKey.RESTRICT)
], indices=[Index(value=["receiptId"],unique=true),Index(value=["commandId"],unique=true),Index("shiftId"),Index(value=["createdAt","id"])])
data class RefundEntity(@PrimaryKey val id: String,val receiptId: String,val commandId: String,val shiftId: String,
    val actorId: String,val createdAt: Long,val total: Long,val cash: Long,val card: Long,val deliveryCashCredit: Long,
    val receiptHash: String,val payload: String) {
    val terminalReceipt: String? get() = org.json.JSONObject(payload).optJSONObject("smartx")?.optString("receipt")?.takeIf { it.isNotBlank() }
}

@Dao interface RefundDao {
    @Insert suspend fun insert(value: RefundEntity)
    @Query("SELECT * FROM refunds WHERE id=:id") suspend fun refund(id: String): RefundEntity?
    @Query("SELECT * FROM refunds WHERE receiptId=:id") suspend fun forReceipt(id: String): RefundEntity?
    @Query("SELECT * FROM refunds WHERE commandId=:id") suspend fun command(id: String): RefundEntity?
    @Query("SELECT * FROM refunds WHERE shiftId=:id ORDER BY createdAt,id") suspend fun inShift(id: String): List<RefundEntity>
    @Query("SELECT * FROM refunds WHERE shiftId IN (:ids) ORDER BY createdAt,id") suspend fun inShifts(ids: List<String>): List<RefundEntity>
    @Query("SELECT EXISTS(SELECT 1 FROM refunds WHERE createdAt>=:start AND createdAt<=:cutoff)")
    suspend fun hasAnalyticsRange(start: Long,cutoff: Long): Boolean
    @Query("SELECT * FROM refunds WHERE createdAt>=:start AND createdAt<=:cutoff ORDER BY createdAt,id") suspend fun analyticsRange(start: Long,cutoff: Long): List<RefundEntity>
    @Query("SELECT * FROM refunds WHERE createdAt>=:start AND createdAt<=:cutoff AND shiftId=:shift ORDER BY createdAt,id")
    suspend fun analyticsShiftRange(start: Long,cutoff: Long,shift: String): List<RefundEntity>
    @Query("SELECT id,shiftId,createdAt,cash,card,deliveryCashCredit FROM refunds WHERE shiftId IN (:ids) ORDER BY createdAt,id")
    suspend fun shiftReportFacts(ids: List<String>): List<RefundShiftFact>
    @Query("SELECT * FROM refunds WHERE receiptId IN (:ids)") suspend fun forReceipts(ids: List<String>): List<RefundEntity>
    @Query("SELECT * FROM refunds ORDER BY createdAt DESC,id DESC LIMIT :limit") suspend fun recent(limit: Int): List<RefundEntity>
    @Query("SELECT * FROM refunds ORDER BY createdAt DESC,id DESC") suspend fun history(): List<RefundEntity>
    @Query("SELECT * FROM refunds ORDER BY createdAt DESC,id DESC") fun observe(): Flow<List<RefundEntity>>
}

data class RefundShiftFact(val id: String,val shiftId: String,val createdAt: Long,val cash: Long,val card: Long,val deliveryCashCredit: Long)

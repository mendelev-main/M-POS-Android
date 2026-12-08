package com.mendelev.mpos.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName="receipts",foreignKeys=[ForeignKey(entity=ShiftEntity::class,parentColumns=["id"],childColumns=["shiftId"],onDelete=ForeignKey.RESTRICT)],indices=[Index(value=["commandId"],unique=true),Index(value=["sessionId"],unique=true),Index(value=["shiftId","number"],unique=true),Index(value=["createdAt","id"],orders=[Index.Order.DESC,Index.Order.ASC])])
data class ReceiptEntity(@PrimaryKey val id: String,val commandId: String,val sessionId: String,val shiftId: String,
    val number: Long,val createdAt: Long,val total: Long,val cash: Long,val card: Long,val deliveryCashOut: Long,val payload: String)
@Entity(tableName="receipt_products",primaryKeys=["receiptId","productId"],foreignKeys=[
    ForeignKey(entity=ReceiptEntity::class,parentColumns=["id"],childColumns=["receiptId"],onDelete=ForeignKey.RESTRICT),
    ForeignKey(entity=ProductEntity::class,parentColumns=["id"],childColumns=["productId"],onDelete=ForeignKey.RESTRICT)],indices=[Index("productId")])
data class ReceiptProductEntity(val receiptId: String,val productId: String)
@Dao interface SaleDao {
    @Insert suspend fun insert(receipt: ReceiptEntity)
    @Update suspend fun update(receipt: ReceiptEntity)
    @Insert suspend fun reference(value: ReceiptProductEntity)
    @Query("SELECT * FROM receipts WHERE id=:id") suspend fun receipt(id: String): ReceiptEntity?
    @Query("SELECT * FROM receipts WHERE id IN (:ids)") suspend fun byIds(ids: List<String>): List<ReceiptEntity>
    @Query("SELECT EXISTS(SELECT 1 FROM receipts WHERE createdAt>=:start AND createdAt<=:cutoff)")
    suspend fun hasAnalyticsRange(start: Long,cutoff: Long): Boolean
    @Query("SELECT * FROM receipts WHERE createdAt>=:start AND createdAt<=:cutoff AND shiftId=:shift ORDER BY createdAt,id")
    suspend fun analyticsShiftRange(start: Long,cutoff: Long,shift: String): List<ReceiptEntity>
    @Query("SELECT id,shiftId,createdAt,cash,card,deliveryCashOut FROM receipts WHERE shiftId IN (:ids) ORDER BY createdAt,id")
    suspend fun shiftReportFacts(ids: List<String>): List<SaleShiftFact>
    @Query("SELECT * FROM receipts WHERE commandId=:command") suspend fun command(command: String): ReceiptEntity?
    @Query("SELECT * FROM receipts WHERE sessionId=:session LIMIT 1") suspend fun session(session: String): ReceiptEntity?
    @Query("SELECT * FROM receipts WHERE shiftId=:shift ORDER BY number") suspend fun inShift(shift: String): List<ReceiptEntity>
    @Query("SELECT * FROM receipts WHERE shiftId IN (:ids) ORDER BY number") suspend fun inShifts(ids: List<String>): List<ReceiptEntity>
    @Query("SELECT * FROM receipts WHERE createdAt>=:start AND createdAt<=:cutoff ORDER BY createdAt,id") suspend fun analyticsRange(start: Long,cutoff: Long): List<ReceiptEntity>
    @Query("SELECT * FROM receipts ORDER BY createdAt DESC,id ASC LIMIT :limit") suspend fun historyFirst(limit: Int): List<ReceiptEntity>
    // Disjoint branches preserve the original keyset predicate while both seek into the mixed-order index.
    @Query("SELECT * FROM receipts WHERE createdAt=:time AND id>:id UNION ALL SELECT * FROM receipts WHERE createdAt<:time ORDER BY createdAt DESC,id ASC LIMIT :limit")
    suspend fun historyAfter(time: Long,id: String,limit: Int): List<ReceiptEntity>
    @Query("SELECT * FROM receipts ORDER BY createdAt DESC,id DESC") suspend fun history(): List<ReceiptEntity>
    @Query("SELECT * FROM receipts ORDER BY createdAt DESC,id DESC") fun observe(): Flow<List<ReceiptEntity>>
    @Query("""SELECT EXISTS(
        SELECT 1 FROM stock_movements m
        WHERE m.productId=:id AND m.source='sale'
        AND NOT EXISTS(SELECT 1 FROM refunds f WHERE f.receiptId=m.reason)
    )""")
    suspend fun unrefundedStockUse(id: String): Boolean
    @Query("SELECT COUNT(*) FROM receipt_products WHERE productId=:id") suspend fun productUses(id: String): Int
}

data class SaleShiftFact(val id: String,val shiftId: String,val createdAt: Long,val cash: Long,val card: Long,val deliveryCashOut: Long)

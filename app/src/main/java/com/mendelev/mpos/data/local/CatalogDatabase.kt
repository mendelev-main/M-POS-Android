package com.mendelev.mpos.data.local

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "categories", indices = [Index(value = ["normalizedKey"], unique = true)])
data class CategoryEntity(@PrimaryKey val id: String, val name: String, val normalizedKey: String, val sortOrder: Int, val revision: Long,
    @ColumnInfo(defaultValue = "'#EEF1F5'") val color: String = "#EEF1F5",
    @ColumnInfo(defaultValue = "''") val symbol: String = "")

@Entity(tableName = "products", foreignKeys = [ForeignKey(entity = CategoryEntity::class, parentColumns = ["id"], childColumns = ["categoryId"], onDelete = ForeignKey.RESTRICT)], indices = [Index("categoryId")])
data class ProductEntity(@PrimaryKey val id: String, val categoryId: String?, val name: String, val searchKey: String,
    val price: String, val cost: String, val revision: Long, val currency: String = "BYN", val unit: String = "piece", val type: String = "simple",
    @ColumnInfo(defaultValue = "'piece'") val displayUnit: String = unit,
    @ColumnInfo(defaultValue = "0") val noStockTracking: Boolean = false,
    @ColumnInfo(defaultValue = "0") val allowNegativeStock: Boolean = false,
    val minimumStock: String? = null, @ColumnInfo(defaultValue = "''") val purchaseLabel: String = "",
    val packSize: String? = null, @ColumnInfo(defaultValue = "'1'") val recipeYield: String = "1", val photoId: String? = null)

@Entity(tableName = "recipe_components", primaryKeys = ["ownerId", "position"], foreignKeys = [
    ForeignKey(entity = ProductEntity::class, parentColumns = ["id"], childColumns = ["ownerId"], onDelete = ForeignKey.CASCADE),
    ForeignKey(entity = ProductEntity::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.RESTRICT)
], indices = [Index("productId")])
data class RecipeComponentEntity(val ownerId: String, val position: Int, val productId: String, val quantity: String, val unit: String)

@Entity(tableName = "modifier_groups", primaryKeys = ["ownerId", "id"], foreignKeys = [
    ForeignKey(entity = ProductEntity::class, parentColumns = ["id"], childColumns = ["ownerId"], onDelete = ForeignKey.CASCADE)])
data class ModifierGroupEntity(val ownerId: String, val id: String, val name: String, val minimum: Int, val maximum: Int, val position: Int)

@Entity(tableName = "modifier_options", primaryKeys = ["ownerId", "id"], foreignKeys = [
    ForeignKey(entity = ModifierGroupEntity::class, parentColumns = ["ownerId", "id"], childColumns = ["ownerId", "groupId"], onDelete = ForeignKey.CASCADE),
    ForeignKey(entity = ProductEntity::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.RESTRICT)
], indices = [Index(value = ["ownerId", "groupId"]), Index("productId")])
data class ModifierOptionEntity(val ownerId: String, val id: String, val groupId: String, val productId: String, val posName: String,
    val quantity: String, val priceDelta: String, val position: Int)

@Entity(tableName = "stock_balances", foreignKeys = [ForeignKey(entity = ProductEntity::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.RESTRICT)])
data class BalanceEntity(@PrimaryKey val productId: String, val quantity: String, val revision: Long)

@Entity(tableName = "stock_movements", foreignKeys = [ForeignKey(entity = ProductEntity::class, parentColumns = ["id"], childColumns = ["productId"], onDelete = ForeignKey.RESTRICT)], indices = [Index("productId"), Index(value = ["commandId"], unique = true), Index(value=["productId","createdAt","id"],orders=[Index.Order.ASC,Index.Order.DESC,Index.Order.DESC])])
data class MovementEntity(@PrimaryKey val id: String, val productId: String, val delta: String, val source: String,
    val commandId: String, val createdAt: Long, val reason: String? = null, val unit: String? = null)

@Entity(tableName = "operation_results")
data class ResultEntity(@PrimaryKey val commandId: String, val fingerprint: String, val resultId: String)
@Entity(tableName = "audit_events", indices = [Index("commandId")])
data class AuditEntity(@PrimaryKey val id: String, val commandId: String, val actorId: String, val action: String, val targetId: String, val createdAt: Long)
data class EmployeeConfigurationDate(val targetId: String,val at: Long)
@Entity(tableName = "editor_drafts")
data class DraftEntity(@PrimaryKey val id: String = "product", val payload: String)
@Entity(tableName = "app_config")
data class ConfigEntity(@PrimaryKey val id: Int = 1, val registerId: String, val ownerId: String, val currency: String = "BYN")

@Entity(tableName = "workspace_documents")
data class WorkspaceDocument(@PrimaryKey val id: String, val revision: Long, val payload: String)

data class WorkspaceRevision(val id: String,val revision: Long)

@Dao
interface WorkspaceDao {
    @Query("SELECT * FROM workspace_documents WHERE id >= 'cash-entry:' AND id < 'cash-entry;' ORDER BY id")
    suspend fun cashRecordDocuments(): List<WorkspaceDocument>
    @Query("SELECT * FROM workspace_documents WHERE id >= 'receiving-entry:' AND id < 'receiving-entry;' ORDER BY id")
    suspend fun postedReceivingRecordDocuments(): List<WorkspaceDocument>
    @Query("SELECT * FROM workspace_documents WHERE id >= 'inventory-entry:' AND id < 'inventory-entry;' ORDER BY id")
    suspend fun inventoryRecordDocuments(): List<WorkspaceDocument>
    @Query("SELECT revision FROM workspace_documents WHERE id=:id") suspend fun documentRevision(id: String): Long?
    @Query("SELECT * FROM workspace_documents WHERE id >= 'backend-online:' AND id < 'backend-online;' AND (json_extract(payload, '$.records[0].settled')=0 OR json_extract(payload, '$.records[0].readyConfirmed')=0) AND json_extract(payload, '$.records[0].cancelled')=0")
    suspend fun activeOnlineOrders(): List<WorkspaceDocument>
    @Query("SELECT id, revision FROM workspace_documents WHERE (id < 'inventory-entry:' OR id >= 'inventory-entry;') AND (id < 'receiving-entry:' OR id >= 'receiving-entry;') AND (id < 'cash-entry:' OR id >= 'cash-entry;') AND (id < 'web-receipt:' OR id >= 'web-receipt;') AND (id < 'backend-online:' OR id >= 'backend-online;') AND (id < 'loyalty-pending:' OR id >= 'loyalty-pending;') AND (id < 'loyalty-result:' OR id >= 'loyalty-result;') ORDER BY id") fun observeRevisions(): Flow<List<WorkspaceRevision>>
    @Query("SELECT * FROM workspace_documents WHERE id IN ('current','layout','orders','home','checkout','web-order-defaults') OR (id>='parked:' AND id<'parked;') ORDER BY id")
    suspend fun workspaceDocuments(): List<WorkspaceDocument>
    @Query("SELECT * FROM workspace_documents WHERE id='web-catalog-basis' OR (id>='catalog-product:' AND id<'catalog-product;') OR (id>='web-product-metadata:' AND id<'web-product-metadata;') ORDER BY id")
    suspend fun workspaceMetadata(): List<WorkspaceDocument>
    @Query("SELECT * FROM workspace_documents WHERE id >= 'web-receipt:' AND id < 'web-receipt;' ORDER BY id LIMIT :limit")
    suspend fun webReceiptFirst(limit: Int): List<WorkspaceDocument>
    @Query("SELECT * FROM workspace_documents WHERE id>:after AND id < 'web-receipt;' ORDER BY id LIMIT :limit")
    suspend fun webReceiptAfter(after: String,limit: Int): List<WorkspaceDocument>
    @Query("SELECT * FROM workspace_documents WHERE id=:id") fun observeDocument(id: String): Flow<WorkspaceDocument?>
    @Query("SELECT * FROM workspace_documents WHERE id >= :prefix AND id < (:prefix || char(1114111)) ORDER BY id") suspend fun documentsByPrefix(prefix: String): List<WorkspaceDocument>
    @Query("SELECT * FROM workspace_documents WHERE id >= :prefix AND id < (:prefix || char(1114111)) ORDER BY id LIMIT :limit") suspend fun documentsByPrefixLimited(prefix: String,limit: Int): List<WorkspaceDocument>
    @Query("SELECT * FROM workspace_documents WHERE id >= 'loyalty-pending:' AND id < 'loyalty-pending;' AND json_extract(payload,'$.target')=:target AND json_extract(payload,'$.dataset')=:dataset ORDER BY id LIMIT :limit")
    suspend fun pendingLoyalty(target: String,dataset: String,limit: Int): List<WorkspaceDocument>
    @Query("SELECT * FROM workspace_documents ORDER BY id") fun observe(): Flow<List<WorkspaceDocument>>
    @Query("SELECT * FROM workspace_documents ORDER BY id") suspend fun documents(): List<WorkspaceDocument>
    @Query("SELECT * FROM workspace_documents WHERE id LIKE 'web-product-metadata:%' ORDER BY id") suspend fun productMetadataDocuments(): List<WorkspaceDocument>
    @Query("DELETE FROM workspace_documents WHERE id=:id") suspend fun delete(id: String)
    @Query("SELECT * FROM workspace_documents WHERE id=:id") suspend fun document(id: String): WorkspaceDocument?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(value: WorkspaceDocument)
}

data class ProductRow(@Embedded val product: ProductEntity, val quantity: String, val stockRevision: Long, val categoryName: String?)

@Dao
interface CatalogDao {
    @Query("SELECT * FROM categories ORDER BY sortOrder, name, id") fun categories(): Flow<List<CategoryEntity>>
    @Query("SELECT p.*, COALESCE(b.quantity, '0') AS quantity, COALESCE(b.revision, 0) AS stockRevision, c.name AS categoryName FROM products p LEFT JOIN stock_balances b ON p.id=b.productId LEFT JOIN categories c ON c.id=p.categoryId ORDER BY p.name, p.id")
    fun products(): Flow<List<ProductRow>>
    @Query("SELECT * FROM modifier_groups WHERE ownerId=:id ORDER BY position") suspend fun modifierGroups(id: String): List<ModifierGroupEntity>
    @Query("SELECT * FROM modifier_options WHERE ownerId=:id ORDER BY position") suspend fun modifierOptions(id: String): List<ModifierOptionEntity>
    @Query("SELECT COUNT(*) FROM modifier_options WHERE productId=:id") suspend fun modifierUses(id: String): Int
    @Query("DELETE FROM modifier_options WHERE ownerId=:id") suspend fun clearModifierOptions(id: String)
    @Query("DELETE FROM modifier_groups WHERE ownerId=:id") suspend fun clearModifierGroups(id: String)
    @Insert suspend fun insertModifierGroups(values: List<ModifierGroupEntity>)
    @Insert suspend fun insertModifierOptions(values: List<ModifierOptionEntity>)
    @Query("SELECT * FROM stock_balances") suspend fun allBalances(): List<BalanceEntity>
    @Query("SELECT * FROM modifier_groups ORDER BY ownerId, position") suspend fun allModifierGroups(): List<ModifierGroupEntity>
    @Query("SELECT * FROM modifier_options ORDER BY ownerId, position") suspend fun allModifierOptions(): List<ModifierOptionEntity>
    @Query("SELECT * FROM products") suspend fun allProducts(): List<ProductEntity>
    @Query("SELECT * FROM recipe_components ORDER BY ownerId, position") suspend fun allComponents(): List<RecipeComponentEntity>
    @Query("SELECT * FROM recipe_components ORDER BY ownerId, position") fun components(): Flow<List<RecipeComponentEntity>>
    @Query("SELECT * FROM recipe_components WHERE ownerId=:id ORDER BY position") suspend fun recipe(id: String): List<RecipeComponentEntity>
    @Query("SELECT COUNT(*) FROM recipe_components WHERE productId=:id") suspend fun recipeUses(id: String): Int
    @Query("DELETE FROM recipe_components WHERE ownerId=:id") suspend fun clearRecipe(id: String)
    @Insert suspend fun insertComponents(values: List<RecipeComponentEntity>)
    @Query("SELECT * FROM products WHERE id=:id") suspend fun product(id: String): ProductEntity?
    @Query("SELECT * FROM categories WHERE id=:id") suspend fun category(id: String): CategoryEntity?
    @Query("SELECT * FROM categories WHERE normalizedKey=:key") suspend fun categoryByKey(key: String): CategoryEntity?
    @Query("SELECT * FROM stock_balances WHERE productId=:id") suspend fun balance(id: String): BalanceEntity?
    @Query("SELECT * FROM operation_results WHERE commandId=:id") suspend fun result(id: String): ResultEntity?
    @Query("SELECT * FROM editor_drafts WHERE id='product'") suspend fun draft(): DraftEntity?
    @Query("SELECT * FROM app_config WHERE id=1") suspend fun config(): ConfigEntity?
    @Query("SELECT * FROM categories ORDER BY sortOrder, name, id") suspend fun categorySnapshot(): List<CategoryEntity>
    @Query("SELECT COALESCE(MAX(sortOrder), -1) + 1 FROM categories") suspend fun nextCategoryOrder(): Int
    @Query("SELECT COUNT(*) FROM categories") suspend fun categoryCount(): Int
    @Query("SELECT COUNT(*) FROM products WHERE categoryId=:id") suspend fun categoryUses(id: String): Int
    @Query("SELECT * FROM stock_movements WHERE source IN ('sale','refund') ORDER BY createdAt,id") suspend fun financialStock(): List<MovementEntity>
    // One ledger scan; IN subqueries use event-time indexes and do not multiply scans by ID batches.
    @Query("""SELECT m.* FROM stock_movements m WHERE m.source IN ('sale','refund') AND (
        (:includePeriod AND m.createdAt>=:periodStart AND m.createdAt<:periodEnd) OR
        (m.source='sale' AND m.reason IN (SELECT r.id FROM receipts r WHERE r.createdAt>=:selectedStart AND r.createdAt<=:cutoff AND (:shift IS NULL OR r.shiftId=:shift))) OR
        (m.source='refund' AND m.reason IN (SELECT f.id FROM refunds f WHERE f.createdAt>=:selectedStart AND f.createdAt<=:cutoff AND (:shift IS NULL OR f.shiftId=:shift))))""")
    suspend fun financialStockForReport(periodStart: Long,periodEnd: Long,selectedStart: Long,cutoff: Long,shift: String?,includePeriod: Boolean): List<MovementEntity>
    @Query("SELECT * FROM stock_movements WHERE id=:id") suspend fun stockMovement(id: String): MovementEntity?
    @Query("SELECT * FROM stock_movements WHERE productId=:id ORDER BY createdAt DESC, id DESC") suspend fun stockHistory(id: String): List<MovementEntity>
    @Query("SELECT COUNT(*) FROM stock_movements WHERE productId=:id") suspend fun movementCount(id: String): Int
    @Insert suspend fun insertProduct(value: ProductEntity)
    @Update suspend fun updateProduct(value: ProductEntity)
    @Insert suspend fun insertCategory(value: CategoryEntity)
    @Update suspend fun updateCategory(value: CategoryEntity)
    @Insert suspend fun insertBalance(value: BalanceEntity)
    @Update suspend fun updateBalance(value: BalanceEntity)
    @Insert suspend fun insertMovement(value: MovementEntity)
    @Transaction suspend fun movement(value: MovementEntity) {
        val p=checkNotNull(product(value.productId)) {"Не найден товар движения"}
        require(p.type=="simple" && (value.unit==null || value.unit==p.unit)) {"Единица движения не совпадает с базовой"}
        insertMovement(value.copy(unit=p.unit))
    }
    @Query("SELECT * FROM stock_movements ORDER BY createdAt,id") suspend fun movements(): List<MovementEntity>
    @Insert suspend fun result(value: ResultEntity)
    @Query("SELECT targetId, MAX(createdAt) AS at FROM audit_events WHERE action='employee.configure' AND targetId IN (:ids) GROUP BY targetId")
    suspend fun employeeConfigurationDates(ids: List<String>): List<EmployeeConfigurationDate>
    @Insert suspend fun audit(value: AuditEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun draft(value: DraftEntity)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun config(value: ConfigEntity)
    @Query("DELETE FROM editor_drafts WHERE id='product'") suspend fun clearDraft()
    @Query("DELETE FROM categories WHERE id=:id") suspend fun deleteCategory(id: String)
    @Query("DELETE FROM stock_balances WHERE productId=:id") suspend fun deleteBalance(id: String)
    @Query("DELETE FROM products WHERE id=:id") suspend fun deleteProduct(id: String)
}

@Database(entities = [CategoryEntity::class, ProductEntity::class, BalanceEntity::class, MovementEntity::class,
    ResultEntity::class, AuditEntity::class, DraftEntity::class, ConfigEntity::class, RecipeComponentEntity::class, ModifierGroupEntity::class, ModifierOptionEntity::class, WorkspaceDocument::class, ShiftEntity::class, ShiftRegisterEntity::class, ReceiptEntity::class, ReceiptProductEntity::class, RefundEntity::class], version = 10, exportSchema = true, autoMigrations = [AutoMigration(from=9,to=10)])
abstract class CatalogDatabase : RoomDatabase() {
    abstract fun catalog(): CatalogDao
    abstract fun workspace(): WorkspaceDao
    abstract fun shifts(): ShiftDao
    abstract fun sales(): SaleDao
    abstract fun refunds(): RefundDao
    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE products ADD COLUMN displayUnit TEXT NOT NULL DEFAULT 'piece'")
                db.execSQL("ALTER TABLE products ADD COLUMN noStockTracking INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE products ADD COLUMN allowNegativeStock INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE products ADD COLUMN minimumStock TEXT")
                db.execSQL("ALTER TABLE products ADD COLUMN purchaseLabel TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE products ADD COLUMN packSize TEXT")
                db.execSQL("ALTER TABLE products ADD COLUMN recipeYield TEXT NOT NULL DEFAULT '1'")
                db.execSQL("UPDATE products SET displayUnit=unit")
                db.execSQL("CREATE TABLE IF NOT EXISTS recipe_components (ownerId TEXT NOT NULL, position INTEGER NOT NULL, productId TEXT NOT NULL, quantity TEXT NOT NULL, unit TEXT NOT NULL, PRIMARY KEY(ownerId, position), FOREIGN KEY(ownerId) REFERENCES products(id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(productId) REFERENCES products(id) ON UPDATE NO ACTION ON DELETE RESTRICT)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_recipe_components_productId ON recipe_components (productId)")
            }
        }
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE products ADD COLUMN photoId TEXT")
                db.execSQL("CREATE TABLE IF NOT EXISTS modifier_groups (ownerId TEXT NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL, minimum INTEGER NOT NULL, maximum INTEGER NOT NULL, position INTEGER NOT NULL, PRIMARY KEY(ownerId, id), FOREIGN KEY(ownerId) REFERENCES products(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE TABLE IF NOT EXISTS modifier_options (ownerId TEXT NOT NULL, id TEXT NOT NULL, groupId TEXT NOT NULL, productId TEXT NOT NULL, posName TEXT NOT NULL, quantity TEXT NOT NULL, priceDelta TEXT NOT NULL, position INTEGER NOT NULL, PRIMARY KEY(ownerId, id), FOREIGN KEY(ownerId, groupId) REFERENCES modifier_groups(ownerId, id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(productId) REFERENCES products(id) ON UPDATE NO ACTION ON DELETE RESTRICT)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_modifier_options_ownerId_groupId ON modifier_options(ownerId, groupId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_modifier_options_productId ON modifier_options(productId)")
            }
        }
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE categories ADD COLUMN color TEXT NOT NULL DEFAULT '#EEF1F5'")
                db.execSQL("ALTER TABLE categories ADD COLUMN symbol TEXT NOT NULL DEFAULT ''")
            }
        }
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS workspace_documents (id TEXT NOT NULL PRIMARY KEY, revision INTEGER NOT NULL, payload TEXT NOT NULL)")
            }
        }
        val MIGRATION_5_6 = object : Migration(5,6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS shifts (id TEXT NOT NULL PRIMARY KEY, registerId TEXT NOT NULL, actorId TEXT NOT NULL, actorName TEXT NOT NULL, openedAt INTEGER NOT NULL, zoneId TEXT NOT NULL, openingCash INTEGER NOT NULL, sourceShiftId TEXT, closedAt INTEGER, countedCash INTEGER, expectedCash INTEGER, difference INTEGER, activeSlot INTEGER)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_shifts_activeSlot ON shifts(activeSlot)")
                db.execSQL("CREATE TABLE IF NOT EXISTS shift_register (id INTEGER NOT NULL PRIMARY KEY, revision INTEGER NOT NULL, lastShiftId TEXT, FOREIGN KEY(lastShiftId) REFERENCES shifts(id) ON UPDATE NO ACTION ON DELETE RESTRICT)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_shift_register_lastShiftId ON shift_register(lastShiftId)")
            }
        }
        val MIGRATION_6_7 = object : Migration(6,7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS receipts (id TEXT NOT NULL PRIMARY KEY, commandId TEXT NOT NULL, sessionId TEXT NOT NULL, shiftId TEXT NOT NULL, number INTEGER NOT NULL, createdAt INTEGER NOT NULL, total INTEGER NOT NULL, cash INTEGER NOT NULL, card INTEGER NOT NULL, deliveryCashOut INTEGER NOT NULL, payload TEXT NOT NULL, FOREIGN KEY(shiftId) REFERENCES shifts(id) ON UPDATE NO ACTION ON DELETE RESTRICT)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_receipts_commandId ON receipts(commandId)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_receipts_sessionId ON receipts(sessionId)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_receipts_shiftId_number ON receipts(shiftId,number)")
                db.execSQL("CREATE TABLE IF NOT EXISTS receipt_products (receiptId TEXT NOT NULL, productId TEXT NOT NULL, PRIMARY KEY(receiptId,productId), FOREIGN KEY(receiptId) REFERENCES receipts(id) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(productId) REFERENCES products(id) ON UPDATE NO ACTION ON DELETE RESTRICT)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_receipt_products_productId ON receipt_products(productId)")
            }
        }
        val MIGRATION_7_8 = object : Migration(7,8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS refunds (id TEXT NOT NULL PRIMARY KEY, receiptId TEXT NOT NULL, commandId TEXT NOT NULL, shiftId TEXT NOT NULL, actorId TEXT NOT NULL, createdAt INTEGER NOT NULL, total INTEGER NOT NULL, cash INTEGER NOT NULL, card INTEGER NOT NULL, deliveryCashCredit INTEGER NOT NULL, receiptHash TEXT NOT NULL, payload TEXT NOT NULL, FOREIGN KEY(receiptId) REFERENCES receipts(id) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(shiftId) REFERENCES shifts(id) ON UPDATE NO ACTION ON DELETE RESTRICT)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_refunds_receiptId ON refunds(receiptId)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_refunds_commandId ON refunds(commandId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_refunds_shiftId ON refunds(shiftId)")
            }
        }
        val MIGRATION_8_9 = object : Migration(8,9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // A missing historical unit is unknown, never backfilled from the mutable catalogue.
                db.execSQL("ALTER TABLE stock_movements ADD COLUMN unit TEXT")
            }
        }
        val MIGRATION_9_10 = object : Migration(9,10) {
            override fun migrate(db: SupportSQLiteDatabase) {CatalogIndexes.statements.forEach(db::execSQL)}
        }
        @Volatile private var instance: CatalogDatabase? = null
        fun get(context: Context): CatalogDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, CatalogDatabase::class.java, com.mendelev.mpos.data.recovery.AppDataset.paths(context).database.absolutePath)
                .addMigrations(MIGRATION_1_2,MIGRATION_2_3,MIGRATION_3_4,MIGRATION_4_5,MIGRATION_5_6,MIGRATION_6_7,MIGRATION_7_8,MIGRATION_8_9,MIGRATION_9_10).build().also { instance = it }
        }
    }
}

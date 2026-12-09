package com.mendelev.mpos

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.core.access.AdminForms
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.data.backup.*
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.data.media.ProductPhotoStore
import com.mendelev.mpos.data.recovery.*
import com.mendelev.mpos.domain.backup.*
import com.mendelev.mpos.domain.shift.*
import com.mendelev.mpos.domain.workspace.*
import com.mendelev.mpos.domain.sale.*
import com.mendelev.mpos.domain.warehouse.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.DataOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

class IndexSchemaCompatibilityTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private fun folder()=File(context.cacheDir,"schema-index-${UUID.randomUUID()}").apply {mkdir()}
    private fun open(file: File)=Room.databaseBuilder(context,CatalogDatabase::class.java,file.path).addMigrations(CatalogDatabase.MIGRATION_9_10).build()
    private suspend fun seed(db: CatalogDatabase,photos: ProductPhotoStore) {
        standaloneInvoice(db,"index",openShift=true)
        val bitmap=android.graphics.Bitmap.createBitmap(4,4,android.graphics.Bitmap.Config.ARGB_8888).apply {eraseColor(android.graphics.Color.GREEN)}
        val bytes=java.io.ByteArrayOutputStream().also {bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}.toByteArray();bitmap.recycle()
        val photo=photos.prepare {bytes.inputStream()}
        CatalogRepository(db,photos).saveProduct(com.mendelev.mpos.domain.catalog.ProductInput("photo-product",null,"Фото",null,"1","1","1",null,true,"photo-product",photoId=photo))
        val shifts=ShiftRepository(db);var s=shifts.snapshot()
        ShiftCashRepository(db).commit(ShiftCashCommand("deposit",s.active!!.id,s.revision,s.ownerId,"deposit",1000,"Размен"))
        val work=WorkspaceRepository(db);work.initialize()
        work.cart(CartAction.Add("p-index",1,emptySet(),null,"line"),"add",work.snapshot().cart.sessionId)
        var w=work.snapshot();s=shifts.snapshot()
        val saved=CheckoutRepository(db).save(0,CheckoutDraft("sale",w.cart.sessionId,w.cartRevision,s.active!!.id,s.revision,s.ownerId,parts=listOf(PaymentInput("cash",500,1000))))
        val receipt=SaleRepository(db).commit(saved);val refunds=RefundRepository(db);refunds.commit("refund",refunds.preview(receipt,s.ownerId))
        val inventory=InventoryRepository(db);var i=inventory.snapshot();val p=i.products.single {it.id=="p-index"}
        inventory.commit(InventoryCommand("config",i.ownerId,i.revision,InventoryAction.Configure(InventoryConfig(true,"monthly",setOf(p.id)))))
        i=inventory.snapshot();inventory.commit(InventoryCommand("start",i.ownerId,i.revision,InventoryAction.Start("draft","adhoc")))
        i=inventory.snapshot();inventory.commit(InventoryCommand("count",i.ownerId,i.revision,InventoryAction.Count("draft",p,"0,0004",i.generation)))
        work.cart(CartAction.Add("p-index",1,emptySet(),null,"partial-line"),"add-partial",work.snapshot().cart.sessionId)
        w=work.snapshot();s=shifts.snapshot();val checkout=CheckoutRepository(db)
        val partial=checkout.save(checkout.revision(),CheckoutDraft("partial",w.cart.sessionId,w.cartRevision,s.active!!.id,s.revision,s.ownerId,parts=listOf(PaymentInput("cash",250,250),PaymentInput("card",250))))
        SplitPaymentRepository(db).confirm(partial,0,0)
    }
    private fun legacy(files: NativeBackupFiles): NativeBackupFiles {
        SQLiteDatabase.openDatabase(files.database.path,null,SQLiteDatabase.OPEN_READWRITE).use {db->
            db.beginTransaction();try {
                CatalogIndexes.names.forEach {db.execSQL("DROP INDEX $it")}
                db.execSQL("UPDATE room_master_table SET identity_hash=? WHERE id=42",arrayOf(NativeSnapshotDatabase.identities.getValue(9)))
                db.version=9;db.setTransactionSuccessful()
            } finally {db.endTransaction()}
        }
        return NativeBackupFiles(files.database,files.photos,files.createdAt,9)
    }
    /** Independent byte-for-byte implementation of the released schema9 logical fingerprint. */
    private fun fingerprint9(files: NativeBackupFiles): String {
        val digest=MessageDigest.getInstance("SHA-256")
        val out=DataOutputStream(java.security.DigestOutputStream(object: OutputStream() {override fun write(b: Int) {};override fun write(b: ByteArray,off: Int,len: Int) {}},digest))
        fun bytes(b: ByteArray) {out.writeInt(b.size);out.write(b)}
        fun text(s: String)=bytes(s.toByteArray(Charsets.UTF_8))
        fun quote(s: String)="\""+s.replace("\"","\"\"")+"\""
        text("mpos-target-v1");out.writeInt(9)
        SQLiteDatabase.openDatabase(files.database.path,null,SQLiteDatabase.OPEN_READONLY).use {db->
            for(t in NativeSnapshotDatabase.tables.sorted()) {
                text(t)
                db.rawQuery("SELECT * FROM "+quote(t)+" LIMIT 0",null).use {shape->
                    val cols=shape.columnNames;text(cols.joinToString("|"))
                    db.rawQuery("SELECT * FROM "+quote(t)+" ORDER BY "+cols.joinToString(",",transform=::quote),null).use {c->
                        while(c.moveToNext()) {out.writeByte(1);for(i in cols.indices) {val type=c.getType(i);out.writeByte(type);when(type) {Cursor.FIELD_TYPE_NULL->Unit;Cursor.FIELD_TYPE_INTEGER->out.writeLong(c.getLong(i));Cursor.FIELD_TYPE_STRING->text(c.getString(i));Cursor.FIELD_TYPE_BLOB->bytes(c.getBlob(i));else->error("float")}}};out.writeByte(0)
                    }
                }
            }
        }
        files.photos.toSortedMap().forEach {(id,file)->text(id);text(NativeBackupArchive.sha256(file))};out.flush()
        return digest.digest().joinToString("") {"%02x".format(it)}
    }
    @Test fun realMigrationKeepsLegacyFingerprintEveryFactPartialAndReplay(): Unit=runBlocking {
        val root=folder();val name=File(root,"source.db");var db=open(name)
        try {
            val photos=ProductPhotoStore(root);seed(db,photos)
            val before=ShiftRepository(db).snapshot();val partial=SplitPaymentRepository(db).load();val cash=ShiftCashCodec.all(db)
            val snap=legacy(NativeSnapshotDatabase.capture(db,photos,File(root,"old").apply {mkdir()}));val oldHash=fingerprint9(snap)
            assertEquals(oldHash,NativeSnapshotDatabase.fingerprint(snap));val frozen=NativeBackupArchive.sha256(snap.database)
            NativeRestoreValidator.validate(context,snap,File(root,"validate9").apply {mkdir()})
            assertEquals(frozen,NativeBackupArchive.sha256(snap.database))
            db.close();name.delete();File(name.path+"-wal").delete();File(name.path+"-shm").delete();snap.database.copyTo(name)
            for(failAt in 1..4) {
                var writes=0
                val failing=Room.databaseBuilder(context,CatalogDatabase::class.java,name.path).addMigrations(object: androidx.room.migration.Migration(9,10) {
                    override fun migrate(storage: androidx.sqlite.db.SupportSQLiteDatabase) {writes=0;for(sql in CatalogIndexes.statements) {storage.execSQL(sql);if(++writes==failAt) error("index fault")}}
                }).build()
                try {assertTrue(runCatching {failing.openHelper.writableDatabase}.isFailure);assertEquals(failAt,writes)} finally {failing.close()}
                val intact=NativeSnapshotDatabase.activeFiles(name,root)
                assertEquals(9,intact.schemaVersion);assertEquals(oldHash,NativeSnapshotDatabase.fingerprint(intact));NativeRestoreValidator.validate(context,intact,File(root,"rollback-$failAt").apply {mkdir()})
            }
            // AutoMigration is also available to ordinary builders / existing prepackaged data paths.
            db=Room.databaseBuilder(context,CatalogDatabase::class.java,name.path).build();assertEquals(10,db.openHelper.writableDatabase.version)
            assertEquals(before,ShiftRepository(db).snapshot());assertEquals(partial,SplitPaymentRepository(db).load())
            assertEquals(1L, SaleRepository(db).completedCashSales())
            val current=NativeSnapshotDatabase.capture(db,photos,File(root,"new").apply {mkdir()})
            assertEquals(10,current.schemaVersion);assertEquals(oldHash,NativeSnapshotDatabase.fingerprint(current))
            cash.forEach {assertEquals(it.id,ShiftCashRepository(db).commit(it.command))}
            assertEquals(before,ShiftRepository(db).snapshot());assertEquals(1,db.sales().history().size);assertEquals(1,db.refunds().history().size)
            NativeRestoreValidator.validate(context,current,File(root,"validate10").apply {mkdir()})
            db.close();db=open(name);assertEquals(before,ShiftRepository(db).snapshot())
        } finally {db.close();root.deleteRecursively()}
    }
    @Test fun encryptedSchema9RestoreMigratesOnlyIsolatedGenerationAndFailureLeavesTargetUntouched(): Unit=runBlocking {
        val root=folder();val source=open(File(root,"source.db"));val target=open(File(root,"target.db"));val photos=ProductPhotoStore(root)
        val store=NativeGenerationStore(File(root,"switch"),File(root,"target.db"),root)
        try {
            seed(source,photos);ShiftRepository(target).initialize()
            val snap=legacy(NativeSnapshotDatabase.capture(source,photos,File(root,"old").apply {mkdir()}));val original=fingerprint9(snap)
            val zip=File(root,"old.zip");NativeBackupArchive.write(zip,snap)
            val encrypted=File(root,"input.mposnative");ProtectedNativeBackup.seal(zip,encrypted,"fixture-admin".toCharArray());val encryptedHash=NativeBackupArchive.sha256(encrypted)
            val runtime=RecoveryRuntime();val vault=File(root,"vault");val p=AdminForms(this).permit()
            fun repo(fail: Boolean=false)=NativeRecoveryPreparation(context,target,photos,vault,store,runtime) {if(fail && it=="candidateMigrated") error("migration checkpoint")}
            val prepared=p.write {repo().prepare(Uri.fromFile(encrypted).toString())};val facts=target.workspace().documents();val state=ShiftRepository(target).snapshot()
            assertEquals("migration checkpoint",runCatching {p.write {repo(true).apply(prepared.id,true,true)}}.exceptionOrNull()?.message)
            assertEquals("legacy",store.selected().id);assertNull(store.journal());assertEquals(facts,target.workspace().documents());assertEquals(state,ShiftRepository(target).snapshot())
            p.write {repo().apply(prepared.id,true,true)}
            assertTrue(NativeActivationStartup(context,store,RecoveryRuntime()).open().ready)
            val selected=store.selected();val files=NativeSnapshotDatabase.activeFiles(selected.database,selected.mediaRoot)
            assertEquals(10,files.schemaVersion);assertEquals(original,NativeSnapshotDatabase.fingerprint(files));assertEquals(encryptedHash,NativeBackupArchive.sha256(encrypted))
            val installed=open(selected.database)
            try {assertEquals(250L,SplitPaymentRepository(installed).load()!!.paidAmount);assertEquals(1000L,ShiftRepository(installed).snapshot().currentCash)} finally {installed.close()}
        } finally {File(store.root,"generations").listFiles().orEmpty().forEach {InstallationGate.release("restore:${it.name}")};source.close();target.close();root.deleteRecursively()}
    }
    @Test fun oldPendingJournalsRecoverBeforeOrAfterPointerAndThenUpgradeWithoutChangingTheirFingerprint(): Unit=runBlocking {
        for(published in listOf(false,true)) for(upgraded in listOf(false,true)) {
            com.mendelev.mpos.core.access.Administration.session.login("fixture-admin".toCharArray())
            val root=folder();val source=open(File(root,"source.db"));val target=open(File(root,"target.db"));val photos=ProductPhotoStore(root)
            try {
                seed(source,photos);ShiftRepository(target).initialize()
                val from=legacy(NativeSnapshotDatabase.capture(source,photos,File(root,"from").apply {mkdir()}))
                val to=legacy(NativeSnapshotDatabase.capture(target,photos,File(root,"to").apply {mkdir()}))
                target.close();File(root,"target.db").delete();to.database.copyTo(File(root,"target.db"))
                val store=NativeGenerationStore(File(root,"switch"),File(root,"target.db"),root);val next=store.createGeneration();from.database.copyTo(next.database)
                from.photos.forEach {(id,file)->NativeGenerationStore.durableCopy(file,File(File(next.mediaRoot,"product-photos"),id))}
                val sourceHash=fingerprint9(from);val targetHash=fingerprint9(to)
                store.generationRecord(next.id,sourceHash,targetHash,UUID.randomUUID().toString(),UUID.randomUUID().toString())
                store.begin(ActivationJournal("legacy",next.id,UUID.randomUUID().toString(),targetHash,sourceHash))
                SQLiteDatabase.openDatabase(File(root,"target.db").path,null,SQLiteDatabase.OPEN_READWRITE).use {raw->
                    for(t in NativeSnapshotDatabase.tables.filter {it!="room_master_table"}) for(e in listOf("INSERT","UPDATE","DELETE")) raw.execSQL("CREATE TRIGGER mpos_restore_${t}_${e.lowercase()} BEFORE $e ON $t BEGIN SELECT RAISE(ABORT,'frozen'); END")
                }
                if(published) store.activate(next.id)
                if(upgraded) {val migrated=open(store.selected().database);try {assertEquals(10,migrated.openHelper.writableDatabase.version)} finally {migrated.close()}}
                assertTrue(NativeActivationStartup(context,store,RecoveryRuntime()).open().ready);assertNull(store.journal())
                val selected=store.selected();val installed=open(selected.database)
                try {
                    assertEquals(10,installed.openHelper.writableDatabase.version)
                    assertEquals(if(published) sourceHash else targetHash,NativeSnapshotDatabase.fingerprint(NativeSnapshotDatabase.activeFiles(selected.database,selected.mediaRoot)))
                    assertEquals(if(published) 250L else null,SplitPaymentRepository(installed).load()?.paidAmount)
                } finally {installed.close()}
            } finally {source.close();target.close();root.deleteRecursively()}
        }
    }
    @Test fun schemaIdentityMismatchAndUnexpectedLegacyIndexesStillRefuseWithoutRepairingSource(): Unit=runBlocking {
        val root=folder();val db=open(File(root,"source.db"))
        try {
            seed(db,ProductPhotoStore(root));val files=legacy(NativeSnapshotDatabase.capture(db,ProductPhotoStore(root),File(root,"old").apply {mkdir()}))
            assertTrue(runCatching {NativeSnapshotDatabase.validate(NativeBackupFiles(files.database,files.photos,0,10))}.isFailure)
            SQLiteDatabase.openDatabase(files.database.path,null,SQLiteDatabase.OPEN_READWRITE).use {it.execSQL("INSERT INTO room_master_table VALUES(43,X'00ff')")}
            assertTrue(runCatching {NativeRestoreValidator.validate(context,files,File(root,"bad-metadata").apply {mkdir()})}.isFailure)
            SQLiteDatabase.openDatabase(files.database.path,null,SQLiteDatabase.OPEN_READWRITE).use {it.execSQL("DELETE FROM room_master_table WHERE id=43");it.execSQL("CREATE INDEX fixture_unknown ON products(name)")}
            val original=NativeBackupArchive.sha256(files.database)
            assertTrue(runCatching {NativeRestoreValidator.validate(context,files,File(root,"bad").apply {mkdir()})}.isFailure)
            assertEquals(original,NativeBackupArchive.sha256(files.database))
        } finally {db.close();root.deleteRecursively()}
    }
}

package com.mendelev.mpos

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.util.AtomicFile
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.backend.*
import com.mendelev.mpos.data.backup.*
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.data.media.ProductPhotoStore
import com.mendelev.mpos.data.recovery.*
import com.mendelev.mpos.domain.backup.*
import com.mendelev.mpos.print.FilePrintClaims
import com.mendelev.mpos.telegram.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class NativeDeviceSnapshotTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext
    private class Isolated(base: Context,val root: File): ContextWrapper(base) {
        private val preferences=mutableSetOf<String>()
        override fun getFilesDir()=File(root,"files").apply {mkdirs()}
        override fun getNoBackupFilesDir()=File(root,"private").apply {mkdirs()}
        override fun getCacheDir()=File(root,"cache").apply {mkdirs()}
        override fun getSharedPreferences(name: String,mode: Int): SharedPreferences {
            val key="snapshot-test-${root.name}-$name";preferences+=key
            return super.getSharedPreferences(key,mode)
        }
        fun cleanup() {preferences.forEach {deleteSharedPreferences(it)};root.deleteRecursively()}
    }
    @Test fun freshNativeSnapshotRestoresSecretsSettingsJournalsAndCanBeBackedUpAgain(): Unit=runBlocking {
        val root=File(app.cacheDir,"portable-${UUID.randomUUID()}").apply {mkdir()}
        val source=Isolated(app,File(root,"source-${UUID.randomUUID()}"));val target=Isolated(app,File(root,"target-${UUID.randomUUID()}"))
        val db=Room.inMemoryDatabaseBuilder(app,CatalogDatabase::class.java).build()
        val copyName=File(root,"restored.db").absolutePath
        var copy: CatalogDatabase?=null
        try {
            CatalogRepository(db).initialize()
            assertNull(db.workspace().document(WebSettingsMapping.DEVICE))
            val dataset=AppDataset.paths(app).id
            val origin=UUID.randomUUID().toString()
            File(source.noBackupFilesDir,"native-runtime-origin.json").writeText(JSONObject().put("dataset",dataset).put("origin",origin).toString())
            val backend=BackendSettingsStore(File(source.noBackupFilesDir,"backend-settings-v1.enc"),TelegramKeystoreCipher("mpos.backend.settings.v1")) {true}
                .save(BackendSettings(url="https://example.invalid",deviceKey="fixture-private-device",deviceName="Перенос",datasetId=origin))
            val telegram=TelegramSettingsStore(File(source.noBackupFilesDir,"telegram-settings-v1.enc"),TelegramKeystoreCipher(),dataset={origin}) {true}
                .save(TelegramSettings(enabled=true,botToken="123456:"+"a".repeat(32),chatId="-12345",ownerChatId="23456",receivingTtn=true,ownerShiftStats=true,ownerMonthReport=true,ownerQuarterReport=true))
            val printer=PrinterSettingsStore(File(source.filesDir,"printer-configurations-v1.json")) {true}.save(PrinterConfiguration(name="Кухня",ip="192.168.1.5",printOrders=true,phrases="Спасибо",drawer=true)).single()
            source.getSharedPreferences("mpos-appearance",0).edit().putString("theme","dark").commit()
            source.getSharedPreferences("inventory-telegram",0).edit().putLong("since:$dataset",1234).commit()
            val deliveryKey="receiving-ttn:v1:$dataset:fixture"
            FileTelegramJournal(File(source.noBackupFilesDir,"telegram-delivery-v1")).put(deliveryKey.replace(dataset,origin),"sent")
            FilePrintClaims(File(source.noBackupFilesDir,"print-claims-v1")).claim("receipt-fixture")
            val inbox=OrderInbox(File(source.noBackupFilesDir,"backend-inbox-${backend.target()}-$origin.enc"),TelegramKeystoreCipher("mpos.backend.inbox.v1"))
            inbox.remove("removed-order")
            val dir=File(root,"snapshot").apply {mkdir()}
            db.withTransaction {BackendReadIndex(db).availabilityToken();BackendReadIndex(db).records(backend.target())}
            val snapshot=NativeSnapshotDatabase.capture(db,ProductPhotoStore(source.filesDir),dir,source)
            NativeRestoreValidator.validate(app,snapshot,File(root,"validate").apply {mkdir()})
            copy=Room.databaseBuilder(app,CatalogDatabase::class.java,copyName).createFromFile(snapshot.database).build()
            val liveFeed=BackendSettingsStore(File(target.noBackupFilesDir,"backend-settings-v1.enc"),TelegramKeystoreCipher("mpos.backend.settings.v1")) {false}.observe()
            RestoredDeviceSettings.apply(target,copy!!)
            val restoredBackend=BackendSettingsStore(File(target.noBackupFilesDir,"backend-settings-v1.enc"),TelegramKeystoreCipher("mpos.backend.settings.v1")) {false}.read()
            assertEquals(backend.copy(datasetId=dataset),restoredBackend)
            assertEquals(restoredBackend,liveFeed.value.settings)
            assertEquals(telegram.copy(receivingDataset=dataset),TelegramSettingsStore(File(target.noBackupFilesDir,"telegram-settings-v1.enc"),TelegramKeystoreCipher()) {false}.read())
            assertEquals(listOf(printer),PrinterSettingsStore(File(target.filesDir,"printer-configurations-v1.json")) {false}.read())
            assertEquals("dark",target.getSharedPreferences("mpos-appearance",0).getString("theme",null))
            assertEquals(1234L,target.getSharedPreferences("inventory-telegram",0).getLong("since:$dataset",0))
            assertEquals("sent",FileTelegramJournal(File(target.noBackupFilesDir,"telegram-delivery-v1")) {NativeRuntimeSnapshot.journalKey(target,it)}.state(deliveryKey))
            assertFalse(FilePrintClaims(File(target.noBackupFilesDir,"print-claims-v1")).claim("receipt-fixture"))
            assertTrue(OrderInbox(File(target.noBackupFilesDir,"backend-inbox-${backend.target()}-$dataset.enc"),TelegramKeystoreCipher("mpos.backend.inbox.v1")).isRemoved("removed-order"))
            assertFalse(File(source.noBackupFilesDir,"telegram-settings-v1.enc").readBytes().contentEquals(File(target.noBackupFilesDir,"telegram-settings-v1.enc").readBytes()))
            RestoredDeviceSettings.apply(target,copy!!) // marker makes repeated startup harmless
            assertNotNull(NativeSnapshotDatabase.capture(copy!!,ProductPhotoStore(target.filesDir),File(root,"again").apply {mkdir()},target))
            assertNull(db.workspace().document(WebSettingsMapping.DEVICE)) // export never mutates live data
        } finally {copy?.close();db.close();app.deleteDatabase(copyName);source.cleanup();target.cleanup();root.deleteRecursively()}
    }
    @Test fun emptyNativeAndLargeJournalChunksValidateAndUnsafePathsAreRejected(): Unit=runBlocking {
        val root=File(app.cacheDir,"portable-${UUID.randomUUID()}").apply {mkdir()};val c=Isolated(app,File(root,"empty"))
        val db=Room.inMemoryDatabaseBuilder(app,CatalogDatabase::class.java).build()
        try {
            val dir=File(c.noBackupFilesDir,"kitchen-claims-v1").apply {mkdir()}
            val contents=JSONObject().put("кириллица 🍕","1".repeat(150000)).toString()
            File(dir,"a".repeat(64)).writeText(contents)
            val files=NativeSnapshotDatabase.capture(db,ProductPhotoStore(c.filesDir),File(root,"snapshot").apply {mkdir()},c)
            NativeRestoreValidator.validate(app,files,File(root,"validate").apply {mkdir()})
            val rows=SQLiteDatabase.openDatabase(files.database.path,null,SQLiteDatabase.OPEN_READONLY).use {s->s.rawQuery("SELECT id,payload FROM workspace_documents WHERE id LIKE ?",arrayOf(NativeRuntimeSnapshot.PREFIX+"%")).use {cursor->buildMap {while(cursor.moveToNext()) put(cursor.getString(0),cursor.getString(1))}}}
            assertTrue(rows.size>1)
            val payload=NativeRuntimeSnapshot.decode(rows)!!
            assertEquals(contents,String(java.util.Base64.getDecoder().decode(payload.getJSONObject("files").getString("kitchen-claims-v1/"+"a".repeat(64)))))
            payload.getJSONObject("files").put("../../outside","YQ==")
            val chunks=java.util.Base64.getEncoder().encodeToString(payload.toString().toByteArray()).chunked(48*1024)
            val invalid=chunks.mapIndexed {i,s->NativeRuntimeSnapshot.PREFIX+i to JSONObject().put("version",1).put("parts",chunks.size).put("data",s).toString()}.toMap()
            try {NativeRuntimeSnapshot.decode(invalid);fail("unsafe path accepted")} catch(_:IllegalArgumentException) {}
        } finally {db.close();c.cleanup();root.deleteRecursively()}
    }
}

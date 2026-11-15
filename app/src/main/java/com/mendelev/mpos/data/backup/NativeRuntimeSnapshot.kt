package com.mendelev.mpos.data.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.AtomicFile
import com.mendelev.mpos.backend.*
import com.mendelev.mpos.data.recovery.AppDataset
import com.mendelev.mpos.telegram.TelegramKeystoreCipher
import org.json.JSONObject
import java.io.File
import java.util.Base64

/** Portable durable side-effect state. Separate small rows avoid Android CursorWindow limits. */
internal object NativeRuntimeSnapshot {
    internal val journalLock=Any()
    const val PREFIX="native-runtime-snapshot:"
    private const val LIMIT=64*1024*1024
    private val directories=setOf("telegram-delivery-v1","print-claims-v1","kitchen-claims-v1")
    private val hash=Regex("[0-9a-f]{64}")
    private fun read(f: File): ByteArray? = try {AtomicFile(f).openRead().use {input->input.readNBytes(LIMIT+1).also {require(it.size<=LIMIT)}}} catch(e:java.io.FileNotFoundException) {if(f.exists()) throw e else null}
    private fun write(f: File,bytes: ByteArray) {
        check(f.parentFile!!.isDirectory || f.parentFile!!.mkdirs());val a=AtomicFile(f);val out=a.startWrite()
        try {out.write(bytes);a.finishWrite(out)} catch(e:Exception) {a.failWrite(out);throw e}
    }
    private fun originFile(c: Context)=File(c.noBackupFilesDir,"native-runtime-origin.json")
    fun journalKey(c: Context,key: String): String {
        val dataset=AppDataset.paths(c).id
        val origin=read(originFile(c))?.let {JSONObject(it.toString(Charsets.UTF_8))}?.takeIf {it.optString("dataset")==dataset}?.getString("origin") ?: dataset
        return key.split(':').joinToString(":") {if(it==dataset) origin else it}
    }
    fun capture(c: Context,db: SQLiteDatabase) {
        val dataset=AppDataset.paths(c).id
        val origin=read(originFile(c))?.let {JSONObject(it.toString(Charsets.UTF_8))}?.takeIf {it.optString("dataset")==dataset}?.getString("origin") ?: dataset
        val files=JSONObject();var encodedSize=0L
        synchronized(journalLock) {for(dir in directories.sorted()) {
            val folder=File(c.noBackupFilesDir,dir)
            val names=folder.listFiles().orEmpty().map {it.name.removeSuffix(".bak")}.filter {hash.matches(it)}.distinct().sorted()
            for(name in names) read(File(folder,name))?.let {
                require(it.size<=1024*1024);val encoded=Base64.getEncoder().encodeToString(it)
                encodedSize+=encoded.length;require(encodedSize<=LIMIT && files.length()<500000)
                files.put("$dir/$name",encoded)
            }
        }
        }
        val backend=BackendSettingsStore(File(c.noBackupFilesDir,"backend-settings-v1.enc"),TelegramKeystoreCipher("mpos.backend.settings.v1")) {false}.read()
        val runtime=JSONObject()
        if(backend.url.isNotBlank() && backend.deviceKey.isNotBlank()) {
            runtime.put("inbox",OrderInbox(File(c.noBackupFilesDir,"backend-inbox-${backend.target()}-${backend.datasetId}.enc"),TelegramKeystoreCipher("mpos.backend.inbox.v1")).portableSnapshot())
            runtime.put("publication",BackendPublication(c).portableState(backend))
        }
        val since=c.getSharedPreferences("inventory-telegram",Context.MODE_PRIVATE).getLong("since:$dataset",0)
        val payload=JSONObject().put("version",1).put("origin",origin).put("inventorySince",since).put("files",files).put("backend",runtime).toString()
        require(payload.toByteArray().size<=LIMIT) {"Журналы превышают размер резервной копии"}
        val chunks=Base64.getEncoder().encodeToString(payload.toByteArray()).chunked(48*1024)
        db.execSQL("DELETE FROM workspace_documents WHERE id LIKE ?",arrayOf(PREFIX+"%"))
        for((i,chunk) in chunks.withIndex()) db.execSQL("INSERT INTO workspace_documents(id,revision,payload) VALUES(?,1,?)",arrayOf(PREFIX+i,JSONObject().put("version",1).put("parts",chunks.size).put("data",chunk).toString()))
    }
    fun decode(rows: Map<String,String>): JSONObject? {
        if(rows.isEmpty()) return null
        require(rows.size<=2048)
        val first=JSONObject(rows.getValue(PREFIX+0));val count=first.getInt("parts");require(count==rows.size)
        var total=0
        val text=(0 until count).joinToString("") {i->val j=JSONObject(rows.getValue(PREFIX+i));require(j.getInt("version")==1 && j.getInt("parts")==count);j.getString("data").also {require(it.length<=48*1024);total+=it.toByteArray().size;require(total<=LIMIT*4/3+4)}}
        val bytes=Base64.getDecoder().decode(text);require(bytes.size<=LIMIT)
        val j=JSONObject(bytes.toString(Charsets.UTF_8));require(j.getInt("version")==1)
        require(j.getString("origin")=="legacy" || com.mendelev.mpos.data.recovery.NativeGenerationStore.UUID_PATTERN.matches(j.getString("origin")))
        require(j.getLong("inventorySince")>=0)
        val files=j.getJSONObject("files");require(files.length()<=500000)
        files.keys().forEach {key->val parts=key.split('/');require(parts.size==2 && parts[0] in directories && hash.matches(parts[1]));require(Base64.getDecoder().decode(files.getString(key)).size<=1024*1024)}
        val backend=j.getJSONObject("backend");require(backend.keys().asSequence().all {it in setOf("inbox","publication")})
        backend.optString("inbox").takeIf {it.isNotEmpty()}?.let {InboxSnapshot.decode(it)}
        backend.optString("publication").takeIf {it.isNotEmpty()}?.let {require(JSONObject(it).getInt("version")==1)}
        return j
    }
    fun restore(c: Context,rows: Map<String,String>) {
        val j=decode(rows) ?: return
        val dataset=AppDataset.paths(c).id
        // Only explicitly allowlisted files can be installed; archive paths are never used as paths.
        for(dir in directories) {
            val folder=File(c.noBackupFilesDir,dir)
            folder.listFiles().orEmpty().filter {hash.matches(it.name.removeSuffix(".bak"))}.forEach {check(it.delete())}
        }
        val files=j.getJSONObject("files")
        files.keys().forEach {key->val parts=key.split('/');write(File(File(c.noBackupFilesDir,parts[0]),parts[1]),Base64.getDecoder().decode(files.getString(key)))}
        val backend=BackendSettingsStore(File(c.noBackupFilesDir,"backend-settings-v1.enc"),TelegramKeystoreCipher("mpos.backend.settings.v1")) {false}.read()
        val state=j.getJSONObject("backend")
        for(kind in listOf("inbox","publication")) {
            val f=File(c.noBackupFilesDir,"backend-$kind-${backend.target()}-$dataset.enc")
            if(state.has(kind)) write(f,TelegramKeystoreCipher("mpos.backend.$kind.v1").encrypt(state.getString(kind).toByteArray())) else AtomicFile(f).delete()
        }
        check(c.getSharedPreferences("inventory-telegram",Context.MODE_PRIVATE).edit().putLong("since:$dataset",j.getLong("inventorySince")).commit())
        write(originFile(c),JSONObject().put("dataset",dataset).put("origin",j.getString("origin")).toString().toByteArray())
    }
}

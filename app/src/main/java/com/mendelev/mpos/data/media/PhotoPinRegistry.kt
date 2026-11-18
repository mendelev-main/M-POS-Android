package com.mendelev.mpos.data.media

import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import com.mendelev.mpos.data.recovery.AppDataset
import com.mendelev.mpos.domain.backup.*
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.lang.ref.WeakReference
import java.util.UUID

internal enum class PhotoPinKind { EXPORT, PROTECTION, DIRECT }
internal data class PhotoPinOwner(val dataset:String,val process:String,val kind:PhotoPinKind,val stagingId:String) {
    override fun toString()="PhotoPinOwner(REDACTED)"
    companion object {
        fun direct()=PhotoPinOwner("legacy",AppDataset.runtime.processId,PhotoPinKind.DIRECT,UUID.randomUUID().toString())
    }
}
internal class PhotoPinLease internal constructor(private val release:()->Unit): Closeable {
    private var closed=false
    @Synchronized override fun close() {if(!closed) {release();closed=true}}
    override fun toString()="PhotoPinLease(REDACTED)"
}
internal data class PhotoPinObservation(val id:String,val owner:PhotoPinOwner,val photoCount:Int) {
    override fun toString()="PhotoPinObservation(REDACTED)"
}

/** Device-local coordination, deliberately excluded from business DB/runtime archive. No age-based unpin. */
internal class PhotoPinRegistry(root:File,private val checkpoint:(String)->Unit={}) {
    private val suppliedRoot=root.absoluteFile
    private val root=root.canonicalFile
    private val directory=File(this.root,DIRECTORY)
    private val monitor=monitor(this.root.path)
    private data class Record(val id:String,val owner:PhotoPinOwner,val photos:Set<String>)
    companion object {
        const val DIRECTORY="backup-photo-pins-v1"
        const val MAX_PINS=32
        private const val MAX_BYTES=1024*1024
        private const val MAX_PHOTOS=5000
        private val photo=Regex("[0-9a-f-]{36}\\.jpg")
        private val monitors=mutableMapOf<String,WeakReference<Any>>()
        @Synchronized private fun monitor(path:String):Any {
            monitors.entries.removeAll {it.value.get()==null}
            return monitors[path]?.get() ?: Any().also {monitors[path]=WeakReference(it)}
        }
        private fun uuid(value:String)=runCatching {UUID.fromString(value).toString()==value}.getOrDefault(false)
        private fun bad():Nothing=throw BackupFailure("photoPin","Не удалось проверить защиту фотографий. Удаление файлов остановлено")
        private fun sync(dir:File) {
            val fd=Os.open(dir.path,OsConstants.O_RDONLY,0)
            try {Os.fsync(fd)} finally {Os.close(fd)}
        }
    }
    private fun ownerValid(owner:PhotoPinOwner) {
        if(owner.dataset!="legacy" && !uuid(owner.dataset) || !uuid(owner.process) || !uuid(owner.stagingId)) bad()
    }
    private fun safe(file:File) {if(file.canonicalFile!=file.absoluteFile || !file.isFile) bad()}
    private fun <T> locked(block:()->T): T = synchronized(monitor) {
        try {
            if(!root.isDirectory) bad()
            if(!directory.exists()) {if(!directory.mkdir()) bad();sync(root)}
            if(!directory.isDirectory || directory.canonicalFile!=directory.absoluteFile) bad()
            val lock=File(directory,".lock")
            if(lock.exists()) safe(lock)
            RandomAccessFile(lock,"rw").use {f->
                // Fail closed rather than blocking a Room writer indefinitely on another process.
                val lease=f.channel.tryLock() ?: bad()
                lease.use {block()}
            }
        } catch(e:CancellationException) {throw e} catch(e:BackupFailure) {throw e} catch(_:Exception) {bad()}
    }
    private fun checksum(record:Record):String {
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        // All fields are strict UUIDs/enums/photo IDs: NUL cannot occur and delimiters are unambiguous.
        val fields=sequenceOf("mpos-photo-pin-v1",record.id,record.owner.dataset,record.owner.process,
            record.owner.kind.name.lowercase(),record.owner.stagingId)+record.photos.sorted().asSequence()
        fields.forEach {digest.update(it.toByteArray(Charsets.UTF_8));digest.update(0.toByte())}
        return digest.digest().joinToString("") {"%02x".format(it)}
    }
    private fun decode(file:File): Record {
        safe(file)
        if(file.length() !in 1..MAX_BYTES.toLong()) bad()
        val bytes=file.inputStream().use {it.readNBytes(MAX_BYTES+1)}
        if(bytes.size>MAX_BYTES) bad()
        val text=Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        val fields=(BackupJsonParser(text).parse() as? BackupJson.Obj)?.fields ?: bad()
        if(fields.keys!=setOf("version","pinId","dataset","processOwner","stagingKind","stagingId","photoIds","checksum") || (fields["version"] as? BackupJson.Num)?.raw!="1") bad()
        fun string(key:String)=(fields[key] as? BackupJson.Str)?.value ?: bad()
        val id=string("pinId");if(!uuid(id) || file.name!="$id.json") bad()
        val kind=PhotoPinKind.entries.singleOrNull {it.name.lowercase()==string("stagingKind")} ?: bad()
        val owner=PhotoPinOwner(string("dataset"),string("processOwner"),kind,string("stagingId"));ownerValid(owner)
        val rows=(fields["photoIds"] as? BackupJson.Arr)?.values ?: bad()
        if(rows.size>MAX_PHOTOS) bad()
        val ids=rows.map {(it as? BackupJson.Str)?.value ?: bad()}
        if(ids.any {!photo.matches(it)} || ids!=ids.distinct().sorted()) bad()
        val record=Record(id,owner,ids.toSet())
        if(string("checksum")!=checksum(record)) bad()
        return record
    }
    private fun records(check:()->Unit={},reserve:()->Unit={}): List<Record> {
        val manifests=mutableListOf<File>()
        java.nio.file.Files.newDirectoryStream(directory.toPath()).use {stream->
            for(path in stream) {
                check()
                val file=path.toFile();if(file.name==".lock") continue
                if(manifests.size>=MAX_PINS || !file.name.endsWith(".json") || !uuid(file.name.removeSuffix(".json"))) bad()
                manifests+=file
            }
        }
        // Unknown .new/.bak/tombstone is ambiguous: no recovery-by-deletion in this protocol.
        return manifests.sortedBy {it.name}.map {check();reserve();decode(it)}
    }
    /** No locked(), AtomicFile, .lock open, repair, mkdir or release. A racing writer may cause failure.
     * Callers retain the whole root on any uncertainty, and bound total decoding with reserve().
     */
    fun inspectReadOnly(check:()->Unit={},reserve:()->Unit={}):List<PhotoPinObservation> {
        check()
        if(suppliedRoot!=root) bad()
        if(java.nio.file.Files.notExists(directory.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)) return emptyList()
        if(!directory.isDirectory || directory.canonicalFile!=directory.absoluteFile) bad()
        val lock=File(directory,".lock");if(lock.exists() || java.nio.file.Files.isSymbolicLink(lock.toPath())) safe(lock)
        return records(check,reserve).map {PhotoPinObservation(it.id,it.owner,it.photos.size)}
    }
    fun acquire(ids:Set<String>,owner:PhotoPinOwner): PhotoPinLease {
        ownerValid(owner)
        if(ids.size>MAX_PHOTOS || ids.any {!photo.matches(it)}) bad()
        // A fresh install may have no media directory. No source reader exists for an empty set.
        if(ids.isEmpty()) return PhotoPinLease {}
        val record=locked {
            if(records().size>=MAX_PINS) bad()
            ids.forEach {id->
                val file=File(File(root,"product-photos"),id);safe(file)
                if(file.length() !in 1..600_000L) bad()
            }
            val record=Record(UUID.randomUUID().toString(),owner,ids.toSortedSet())
            val bytes=JSONObject().put("version",1).put("pinId",record.id).put("dataset",owner.dataset).put("processOwner",owner.process)
                .put("stagingKind",owner.kind.name.lowercase()).put("stagingId",owner.stagingId).put("photoIds",JSONArray(record.photos.toList())).put("checksum",checksum(record)).toString().toByteArray(Charsets.UTF_8)
            if(bytes.size>MAX_BYTES) bad()
            val file=File(directory,"${record.id}.json");if(file.exists()) bad()
            val atomic=AtomicFile(file);val out=atomic.startWrite()
            try {
                checkpoint("writing");out.write(bytes);out.fd.sync();checkpoint("written")
                atomic.finishWrite(out)
            } catch(e:Exception) {atomic.failWrite(out);throw e}
            checkpoint("committed")
            if(decode(file)!=record) bad()
            sync(directory);checkpoint("published")
            record
        }
        return PhotoPinLease {release(record)}
    }
    private fun release(record:Record):Unit=locked {
        val all=records();val saved=all.singleOrNull {it.id==record.id}
        if(saved!=null) {
            if(saved!=record) bad()
            checkpoint("beforeRelease")
            if(!File(directory,"${record.id}.json").delete()) bad()
            sync(directory);checkpoint("released")
        }
    }
    /** Executes deletion under the same root/OS lock as pin publication. Uncertainty means no deletion. */
    fun protecting(delete:(Set<String>)->Unit): Boolean = try {
        locked {val protected=records().flatMap {it.photos}.toSet();delete(protected)};true
    } catch(e:CancellationException) {throw e} catch(_:Exception) {false}
}

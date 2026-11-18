package com.mendelev.mpos.data.recovery

import com.mendelev.mpos.domain.backup.BackupJson
import com.mendelev.mpos.domain.backup.BackupJsonParser
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

enum class StorageArea { FILES, DATABASES, NO_BACKUP, CACHE }
enum class StorageIssue { UNREADABLE, SYMLINK, SPECIAL_FILE, LIMIT, CHANGED, INVALID_RECORD, ATOMIC_SIDECAR, MISSING_REFERENCE, UNKNOWN_ACTIVE, PENDING_ACTIVATION, PIN_OWNER_UNVERIFIED, PROCESS_UNKNOWN, PROCESS_DISK_MISMATCH, RECOVERY_BLOCKED, INVALID_PIN_SCOPE }
data class StorageFootprint(val key: String, val files: Long, val logicalBytes: Long)
data class StorageReference(val from: String, val to: String)
/** Observations, never a deletion authorization. Sizes count names (including hard links), not allocated blocks.
 * No absolute paths, unknown filenames, payloads, hashes or credentials leave this report.
 */
data class ManagedStorageReport(
    val footprints: List<StorageFootprint>,
    val references: List<StorageReference>,
    val issues: Set<StorageIssue>,
    val traversalComplete: Boolean,
    val ownership: StorageOwnership? = null,
) {
    val logicalBytes: Long get() = footprints.fold(0L) { total, item -> Math.addExact(total, item.logicalBytes) }
    val cleanupAuthorized: Boolean get() = false
}

/** Explicit, disjoint application roots. No Context, SQL, AtomicFile, locks or directory creation.
 * The filesystem can change during scanning: even a complete traversal is NOT a coherent snapshot.
 * Only small, known recovery manifests are read. All remaining contents are stat-only.
 */
internal class ManagedStorageInventory(
    private val roots: Map<StorageArea, Path>,
    private val maxEntries: Int = 100_000,
    private val maxDepth: Int = 24,
    private val maxRecords: Int = 2048,
    private val check: () -> Unit = {},
    private val onPinRoots: (Map<Path, String>) -> Unit = {},
) {
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val hash = Regex("[0-9a-f]{64}")
    private data class Count(var files: Long = 0, var bytes: Long = 0)
    private data class Record(val path: Path, val attributes: BasicFileAttributes)

    fun scan(): ManagedStorageReport {
        require(maxEntries > 0 && maxDepth > 0 && maxRecords > 0)
        val normalized = roots.mapValues { it.value.toAbsolutePath().normalize() }
        require(normalized.values.all { a -> normalized.values.none { b -> a != b && a.startsWith(b) } })
        require(normalized.values.toSet().size == normalized.size)
        val counts = linkedMapOf<String, Count>()
        val records = linkedMapOf<String, Record>()
        val present = mutableSetOf<String>()
        val pinScopes = mutableSetOf<String>()
        val pinRoots = linkedMapOf<Path, String>()
        val payloads = mutableSetOf<String>()
        val issues = linkedSetOf<StorageIssue>()
        val edges = linkedSetOf<StorageReference>()
        var complete = true
        var entries = 0
        var totalBytes = 0L
        fun incomplete(issue: StorageIssue) { issues += issue; complete = false }
        fun group(area: StorageArea, relative: Path): String {
            val parts = relative.map { it.toString() }
            if (area == StorageArea.CACHE && parts.getOrNull(0) == "native-backup-staging" && uuid.matches(parts.getOrNull(1).orEmpty())) return "export-stage/${parts[1]}"
            if (area == StorageArea.NO_BACKUP) {
                if (parts.getOrNull(0) == "native-activation" && parts.getOrNull(1) == "generations" && uuid.matches(parts.getOrNull(2).orEmpty()))
                    return "generation/${parts[2]}"
                if (parts.getOrNull(0) == "native-recovery" && parts.getOrNull(1) in setOf("protections", "prepared") && uuid.matches(parts.getOrNull(2).orEmpty()))
                    return "${parts[1]}/${parts[2]}"
                if (parts.getOrNull(0) in setOf("telegram-delivery-v1", "print-claims-v1", "kitchen-claims-v1")) return "journals/${parts[0]}"
                if (parts.getOrNull(0) == "native-recovery" && parts.getOrNull(1)?.startsWith(".stage-") == true) {
                    val id = parts[1].removePrefix(".stage-")
                    return if (uuid.matches(id)) "recovery-stage/$id" else "recovery-staging"
                }
                if (parts.getOrNull(0) == "native-activation") return "activation-other"
            }
            if (parts.any { it == "backup-photo-pins-v1" }) return "photo-pins/${area.name}"
            if (parts.any { it == "product-photos" }) return "photos/${area.name}"
            if (parts.any { it == "product-photo-staging" }) return "photo-staging/${area.name}"
            return area.name
        }
        fun metadataKey(area: StorageArea, relative: Path): String? {
            if (area != StorageArea.NO_BACKUP) return null
            val p = relative.joinToString("/")
            if (p in setOf("native-activation/active.json", "native-activation/pending.json")) return p
            val s = p.split('/')
            if (s.size != 4 || !uuid.matches(s[2])) return null
            return when {
                s[0] == "native-activation" && s[1] == "generations" && s[3] == "generation.json" -> p
                s[0] == "native-recovery" && s[1] in setOf("prepared", "protections") && s[3] == "record.json" -> p
                else -> null
            }
        }
        for ((area, root) in normalized) {
            check()
            // Refuse even an ancestor symlink: NOFOLLOW on the final component alone is insufficient.
            var ancestor: Path? = root
            var linked = false
            while (ancestor != null) {
                if (Files.isSymbolicLink(ancestor)) { linked = true; break }
                ancestor = ancestor.parent
            }
            if (linked) { incomplete(StorageIssue.SYMLINK); continue }
            if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) continue
            try {
                Files.walkFileTree(root, emptySet(), maxDepth, object : SimpleFileVisitor<Path>() {
                    fun visit(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                        check()
                        if (++entries > maxEntries) { incomplete(StorageIssue.LIMIT); return FileVisitResult.TERMINATE }
                        val relative = root.relativize(path)
                        if (path == root && !attrs.isDirectory) incomplete(StorageIssue.SPECIAL_FILE)
                        val key = group(area, relative)
                        if (key !in counts && counts.size >= maxRecords) { incomplete(StorageIssue.LIMIT); return FileVisitResult.TERMINATE }
                        present += key
                        if (relative.any { it.toString() == "backup-photo-pins-v1" }) pinScopes += key
                        if (path.fileName.toString() == "backup-photo-pins-v1" && attrs.isDirectory &&
                            (area == StorageArea.FILES && relative.nameCount == 1 || area == StorageArea.NO_BACKUP && key.startsWith("generation/") && relative.nameCount == 4)) pinRoots[path] = key
                        val count = counts.getOrPut(key) { Count() }
                        if (key.startsWith("generation/") && ((attrs.isRegularFile && path.fileName.toString() == "working.db") || (attrs.isDirectory && path.fileName.toString() == "product-photos"))) {
                            // Only the immediate generation child is its payload, not a nested lookalike.
                            if (relative.nameCount == 4) payloads += "$key/${path.fileName}"
                        }
                        if (attrs.isSymbolicLink) incomplete(StorageIssue.SYMLINK)
                        else if (attrs.isRegularFile) {
                            try {
                                val nextTotal = Math.addExact(totalBytes, attrs.size())
                                val nextCount = Math.addExact(count.bytes, attrs.size())
                                totalBytes = nextTotal; count.bytes = nextCount; count.files++
                            }
                            catch (_: ArithmeticException) { incomplete(StorageIssue.LIMIT); return FileVisitResult.TERMINATE }
                            if ((key.startsWith("prepared/") && path.fileName.toString() == "source.mposnative" || key.startsWith("protections/") && path.fileName.toString() == "backup.mposnative") && relative.nameCount == 4) payloads += "$key/${path.fileName}"
                            val name = path.fileName.toString()
                            if (area == StorageArea.NO_BACKUP && (name.endsWith(".bak") || name.endsWith(".new")) && relative.startsWith("native-activation")) issues += StorageIssue.ATOMIC_SIDECAR
                            metadataKey(area, relative)?.let { m ->
                                if (records.size < maxRecords) records[m] = Record(path, attrs) else incomplete(StorageIssue.LIMIT)
                            }
                        } else if (!attrs.isDirectory) incomplete(StorageIssue.SPECIAL_FILE)
                        return FileVisitResult.CONTINUE
                    }
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes) = visit(dir, attrs)
                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (attrs.isDirectory) incomplete(StorageIssue.LIMIT) // depth boundary
                        return visit(file, attrs)
                    }
                    override fun visitFileFailed(file: Path, exc: java.io.IOException): FileVisitResult {
                        check(); incomplete(StorageIssue.UNREADABLE); return FileVisitResult.CONTINUE
                    }
                    override fun postVisitDirectory(dir: Path, exc: java.io.IOException?): FileVisitResult {
                        check(); if (exc != null) incomplete(StorageIssue.UNREADABLE); return FileVisitResult.CONTINUE
                    }
                })
            } catch (_: java.io.IOException) { incomplete(StorageIssue.UNREADABLE) }
            catch (_: SecurityException) { incomplete(StorageIssue.UNREADABLE) }
            if (entries > maxEntries) break
        }
        fun link(from: String, to: String) {
            edges += StorageReference(from, to)
            if (to != "legacy" && to !in present) issues += StorageIssue.MISSING_REFERENCE
        }
        fun read(key: String): Pair<Map<String, BackupJson>, ByteArray>? {
            val record = records[key] ?: return null
            try {
                check()
                if (record.attributes.size() !in 1..8192) throw IllegalArgumentException()
                var parent: Path? = record.path.parent
                while (parent != null) {
                    if (Files.isSymbolicLink(parent)) throw IllegalArgumentException()
                    parent = parent.parent
                }
                val buffer = ByteBuffer.allocate(8193)
                Files.newByteChannel(record.path, setOf<OpenOption>(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { channel: SeekableByteChannel ->
                    while (buffer.hasRemaining()) { check(); if (channel.read(buffer) < 0) break }
                }
                val after = Files.readAttributes(record.path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                if (!after.isRegularFile || after.size() != record.attributes.size() || after.lastModifiedTime() != record.attributes.lastModifiedTime() || after.fileKey() != record.attributes.fileKey()) {
                    issues += StorageIssue.CHANGED; return null
                }
                if (buffer.position() !in 1..8192) throw IllegalArgumentException()
                val bytes = buffer.array().copyOf(buffer.position())
                val obj = BackupJsonParser(bytes.decodeToString(throwOnInvalidSequence = true)).parse() as? BackupJson.Obj ?: throw IllegalArgumentException()
                if ((obj.fields["version"] as? BackupJson.Num)?.raw != "1") throw IllegalArgumentException()
                return obj.fields to bytes
            } catch (_: java.io.IOException) { issues += StorageIssue.UNREADABLE }
            catch (_: IllegalArgumentException) { issues += StorageIssue.INVALID_RECORD }
            catch (_: SecurityException) { issues += StorageIssue.UNREADABLE }
            return null
        }
        fun text(m: Map<String, BackupJson>, key: String, pattern: Regex = uuid): String =
            ((m[key] as? BackupJson.Str)?.value ?: throw IllegalArgumentException()).also { require(pattern.matches(it)) }
        val generationDigests = mutableMapOf<String, String>()
        for (key in records.keys.filter { it.endsWith("generation.json") || it.endsWith("record.json") }) {
            val (m, bytes) = read(key) ?: continue
            try {
                val parts = key.split('/')
                val id = text(m, "id"); require(id == parts[2])
                if (parts[1] == "generations") {
                    require(m.keys == setOf("version", "id", "source", "target", "prepared", "protection"))
                    text(m, "source", hash); text(m, "target", hash)
                    val prepared = text(m, "prepared"); val protection = text(m, "protection")
                    if ("generation/$id/working.db" !in payloads || "generation/$id/product-photos" !in payloads) issues += StorageIssue.MISSING_REFERENCE
                    link("generation/$id", "prepared/$prepared"); link("generation/$id", "protections/$protection")
                    generationDigests[id] = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                } else {
                    val expected = setOf("version", "id", "sha256", "fingerprint") + if (parts[1] == "prepared") setOf("protection") else emptySet()
                    require(m.keys == expected); text(m, "sha256", hash); text(m, "fingerprint", hash)
                    val archive = if (parts[1] == "prepared") "source.mposnative" else "backup.mposnative"
                    if ("${parts[1]}/$id/$archive" !in payloads) issues += StorageIssue.MISSING_REFERENCE
                    if (parts[1] == "prepared") link("prepared/$id", "protections/${text(m, "protection")}")
                }
            } catch (_: IllegalArgumentException) { issues += StorageIssue.INVALID_RECORD }
        }
        // Pins retain their whole media scope. Ownership reconciliation belongs to A16.2;
        // a stat-only pass must not acquire the registry's write/repair lock.
        pinScopes.forEach {
            issues += StorageIssue.PIN_OWNER_UNVERIFIED
            edges += StorageReference("pins/$it", if (it.startsWith("generation/")) it else "media-retained")
        }
        val active = read("native-activation/active.json")?.first
        if (active != null) {
            try {
                require(active.keys == setOf("version", "id", "record"))
                val id = text(active, "id"); require(text(active, "record", hash) == generationDigests[id])
                require("generation/$id/working.db" in payloads && "generation/$id/product-photos" in payloads)
                link("disk-active", "generation/$id")
            } catch (_: IllegalArgumentException) { issues += StorageIssue.UNKNOWN_ACTIVE }
        } else if (StorageArea.NO_BACKUP !in roots || !complete || StorageIssue.ATOMIC_SIDECAR in issues || present.any { it.startsWith("generation/") } || "native-activation/active.json" in records) issues += StorageIssue.UNKNOWN_ACTIVE
        else edges += StorageReference("disk-default", "legacy")
        if ("native-activation/pending.json" in records) issues += StorageIssue.PENDING_ACTIVATION
        read("native-activation/pending.json")?.first?.let { m ->
            issues += StorageIssue.PENDING_ACTIVATION
            try {
                require(m.keys == setOf("version", "old", "next", "origin", "target", "source"))
                val old = text(m, "old", Regex("legacy|${uuid.pattern}")); val next = text(m, "next")
                text(m, "origin"); text(m, "target", hash); text(m, "source", hash)
                link("pending", if (old == "legacy") old else "generation/$old"); link("pending", "generation/$next")
            } catch (_: IllegalArgumentException) { issues += StorageIssue.INVALID_RECORD }
        }
        check()
        if (complete) onPinRoots(pinRoots.toMap())
        return ManagedStorageReport(counts.map { (key, c) -> StorageFootprint(key, c.files, c.bytes) }, edges.toList(), issues, complete)
    }
}

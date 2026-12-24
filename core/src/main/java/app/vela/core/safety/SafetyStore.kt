package app.vela.core.safety

import app.vela.core.util.AtomicFiles
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

/** Where assessments and city baselines are kept between launches. Entries older than the repository's TTL are ignored. */
interface SafetyStore {
    fun get(key: String): Pair<Long, String>?
    fun put(key: String, atMs: Long, json: String)

    /** Forgets every entry. */
    fun clear()
}

/** Keeps the [maxEntries] most recently used entries. */
class MemorySafetyStore(private val maxEntries: Int = 500) : SafetyStore {
    private val map = object : LinkedHashMap<String, Pair<Long, String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, String>>) = size > maxEntries
    }
    @Synchronized override fun get(key: String) = map[key]
    @Synchronized override fun put(key: String, atMs: Long, json: String) { map[key] = atMs to json }
    @Synchronized override fun clear() = map.clear()

    /** Stores [entry] only when [key] has none, and returns the entry that is kept. */
    @Synchronized internal fun putIfAbsent(key: String, entry: Pair<Long, String>): Pair<Long, String> = map.getOrPut(key) { entry }
}

/**
 * One small file per key in [dir], named by a hash of the key, behind a [MemorySafetyStore]. A [put] shows in [get] at once and is written
 * on [writer], one write at a time. Past [maxBytes] the oldest files go. The name hides the place, the contents do not: an answer holds the
 * center of its grid cell. The first [get] of a key reads its file, so call it off the main thread.
 */
class FileSafetyStore(
    private val dir: File,
    private val maxBytes: Long = 4L * 1024 * 1024,
    writer: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) : SafetyStore {
    private val memory = MemorySafetyStore()
    private val writes = CoroutineScope(SupervisorJob() + writer)

    /** The first line of a file is the time, the rest is the JSON. */
    override fun get(key: String): Pair<Long, String>? {
        memory.get(key)?.let { return it }
        val text = try { fileFor(key).readText() } catch (e: IOException) { return null }
        val at = text.substringBefore('\n').toLongOrNull() ?: return null
        val json = text.substringAfter('\n')
        return memory.putIfAbsent(key, at to json) // a put since the read above is newer than the file
    }

    override fun put(key: String, atMs: Long, json: String) {
        memory.put(key, atMs, json)
        writes.launch {
            try {
                dir.mkdirs()
                val file = fileFor(key)
                val replaced = file.length()
                AtomicFiles.writeText(file, "$atMs\n$json")
                bytes = if (bytes < 0) folderBytes() else bytes + file.length() - replaced
                if (bytes > maxBytes) trim()
            } catch (e: IOException) {
                // A cache that cannot be written is only a cache miss next time.
            }
        }
    }

    /** Deletes the files on the calling thread, and again after the writes that were already waiting. Call it off the main thread. */
    override fun clear() {
        deleteFiles()
        memory.clear()
        writes.launch {
            deleteFiles()
            bytes = -1L
        }
    }

    private fun deleteFiles() = dir.listFiles().orEmpty().forEach { it.delete() }

    /** The size of the folder, -1 until a write lists it. Only [writer] touches it. */
    private var bytes = -1L

    private fun folderBytes(): Long = dir.listFiles().orEmpty().sumOf { it.length() }

    /** Deletes the files last written more than [maxAgeMs] ago, on [writer]. */
    fun deleteExpired(maxAgeMs: Long = MAX_AGE_MS, nowMs: Long = System.currentTimeMillis()) {
        writes.launch {
            dir.listFiles().orEmpty().filter { nowMs - it.lastModified() > maxAgeMs }.forEach { it.delete() }
            bytes = -1L
        }
    }

    /** Leaves an eighth free, so a full store does not list its folder on every write. */
    private fun trim() {
        val limit = maxBytes - maxBytes / 8
        var kept = 0L
        for (f in dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }) {
            val size = f.length()
            if (kept + size <= limit) kept += size else f.delete()
        }
        bytes = kept
    }

    private fun fileFor(key: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        return File(dir, hash.joinToString("") { "%02x".format(Locale.ROOT, it) })
    }

    companion object {
        /** No answer is used after 30 days, so no file is kept longer. */
        const val MAX_AGE_MS = 30L * 24 * 3_600_000
    }
}

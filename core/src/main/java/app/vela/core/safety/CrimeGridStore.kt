package app.vela.core.safety

import app.vela.core.VelaConfig
import app.vela.core.model.LatLngBounds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * The crime grid files on the phone (SPEC 7.8). The [bundle] is copied to [dir] once per version, [refresh] downloads the files that
 * are missing or have a newer bake, and [squares] answers from [dir] with no request. All files are fetched, wherever the user is, so
 * the download does not say where that is. [http] must have no call timeout.
 */
class CrimeGridStore(private val dir: () -> File, private val http: OkHttpClient, private val bundle: Bundle? = null) {
    /** The files that ship in the app: their bake's [version], their [names] and how to [open] one. */
    interface Bundle {
        val version: Int
        val names: List<String>
        fun open(name: String): InputStream
    }

    @Serializable
    private class Manifest(val version: Int, val files: List<Entry>)

    @Serializable
    private class Entry(val id: String, val url: String, val sizeBytes: Long)

    private val refreshing = Mutex()
    @Volatile private var grids: Map<String, CrimeGrid>? = null

    /** The squares of every file that touch [view], each once; empty where no source reports. */
    suspend fun squares(view: LatLngBounds): List<CrimeSquare> = withContext(Dispatchers.IO) {
        read(view).groupBy { it.bounds }.map { (_, same) -> same.reduce(CrimeSquare::plus) }
    }

    /** A lookup that ran while [replace] swapped the files is done again: it may have read a new file by an old file's tile list. */
    private fun read(view: LatLngBounds): List<CrimeSquare> {
        while (true) {
            val using = loaded()
            val found = using.values.flatMap { grid -> runCatching { grid.squares(view) }.getOrDefault(emptyList()) }
            if (loaded() === using) return found
        }
    }

    /**
     * Reads the manifest at [manifestUrl] and fetches what is newer. True when a file changed. A failure keeps the files there are, and so does
     * a manifest older than they are: an app can ship a newer bake than the last published one.
     */
    suspend fun refresh(manifestUrl: String): Boolean = withContext(Dispatchers.IO) {
        refreshing.withLock {
            val have = loaded()
            try {
                val manifest = get(manifestUrl) { SAFETY_JSON.decodeFromString(Manifest.serializer(), it.reader().readText()) }
                if (manifest.version < (have.values.maxOfOrNull { it.version } ?: 0)) return@withLock false
                val stale = manifest.files.filter { FILE_ID.matches(it.id) && (have[it.id]?.version ?: 0) < manifest.version }
                val staged = stale.associate { it.id to download(it) }
                // A file the bake no longer makes has lost its source or its license.
                val gone = have.keys - manifest.files.map { it.id }.toSet()
                replace(have, staged, gone)
                staged.isNotEmpty() || gone.isNotEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                dir().listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }
                grids = null // some files may have been swapped before the failure: look again
                false
            }
        }
    }

    @Synchronized private fun loaded(): Map<String, CrimeGrid> = grids ?: run {
        val have = opened()
        val installed = bundle != null && try { install(bundle, have) } catch (e: IOException) { false }
        (if (installed) opened() else have).also { grids = it }
    }

    private fun opened(): Map<String, CrimeGrid> = dir().listFiles().orEmpty()
        .mapNotNull { f -> FILE_NAME.matchEntire(f.name)?.let { it.groupValues[1] to f } }
        .mapNotNull { (id, f) -> runCatching { id to CrimeGrid.open(f) }.getOrNull() }
        .toMap()

    /** Copies the [bundle] over older files. False when it was copied before or a download is newer. */
    private fun install(bundle: Bundle, have: Map<String, CrimeGrid>): Boolean {
        val done = File(dir().apply { mkdirs() }, INSTALLED)
        val version = bundle.version
        if (done.exists() && (done.readText().toIntOrNull() ?: 0) >= version) return false
        if (have.values.any { it.version > version }) return false
        val names = bundle.names.filter(FILE_NAME::matches)
        for (name in names) {
            val staged = File(dir(), "$name.tmp")
            bundle.open(name).use { from -> staged.outputStream().use { from.copyTo(it) } }
            if (!staged.renameTo(File(dir(), name))) throw IOException("$name: not saved")
        }
        have.keys.map(::file).filter { it.name !in names }.forEach { it.delete() }
        // Last, so a copy that was cut off starts over.
        done.writeText(version.toString())
        return true
    }

    /** Swaps the files and the open grids in one step: [loaded] waits for it. */
    @Synchronized private fun replace(have: Map<String, CrimeGrid>, staged: Map<String, File>, gone: Set<String>) {
        val fresh = staged.mapValues { (id, from) ->
            if (!from.renameTo(file(id))) throw IOException("$id: not saved")
            CrimeGrid.open(file(id))
        }
        gone.forEach { file(it).delete() }
        grids = have - gone + fresh
    }

    /** Fetches one file beside its place and opens it there, so a bad download never replaces a working file. */
    private fun download(entry: Entry): File {
        val staged = File(file(entry.id).path + ".tmp")
        try {
            get(entry.url) { body -> staged.outputStream().use { body.copyTo(it) } }
            if (staged.length() != entry.sizeBytes) throw IOException("${entry.id}: ${staged.length()} bytes")
            CrimeGrid.open(staged)
            return staged
        } catch (e: Exception) {
            staged.delete()
            throw e
        }
    }

    private fun file(id: String) = File(dir().apply { mkdirs() }, "crime-$id.bin")

    private fun <T> get(url: String, read: (InputStream) -> T): T =
        http.newCall(Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()).execute().use { reply ->
            if (!reply.isSuccessful) throw IOException("HTTP ${reply.code}")
            read(reply.body!!.byteStream())
        }

    private companion object {
        val FILE_ID = Regex("[a-z0-9-]+")
        val FILE_NAME = Regex("crime-($FILE_ID)\\.bin")

        /** Holds the version of the last bundle copied. */
        const val INSTALLED = "bundled.txt"
    }
}

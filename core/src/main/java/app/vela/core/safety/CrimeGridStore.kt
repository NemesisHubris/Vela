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

/**
 * The crime grid files on the phone (SPEC 7.8). [refresh] downloads the ones that are missing or have a newer bake; [squares]
 * answers from [dir] with no request. All files are fetched, wherever the user is, so the download does not say where that is.
 * [http] must have no call timeout.
 */
class CrimeGridStore(private val dir: () -> File, private val http: OkHttpClient) {
    @Serializable
    private class Manifest(val version: Int, val files: List<Entry>)

    @Serializable
    private class Entry(val id: String, val url: String, val sizeBytes: Long)

    private val refreshing = Mutex()
    @Volatile private var grids: Map<String, CrimeGrid>? = null

    /** The squares of every file that touch [view]; empty where no source reports or nothing is downloaded yet. */
    suspend fun squares(view: LatLngBounds): List<CrimeSquare> = withContext(Dispatchers.IO) {
        loaded().values.flatMap { grid -> runCatching { grid.squares(view) }.getOrDefault(emptyList()) }
    }

    /** Reads the manifest at [manifestUrl] and fetches what is newer. True when a file changed. A failure keeps the files there are. */
    suspend fun refresh(manifestUrl: String): Boolean = withContext(Dispatchers.IO) {
        refreshing.withLock {
            try {
                val manifest = get(manifestUrl) { SAFETY_JSON.decodeFromString(Manifest.serializer(), it.reader().readText()) }
                val have = loaded()
                val stale = manifest.files.filter { FILE_ID.matches(it.id) && (have[it.id]?.version ?: 0) < manifest.version }
                val fresh = stale.associate { it.id to download(it) }
                // A file the bake no longer makes has lost its source or its license.
                val gone = have.keys - manifest.files.map { it.id }.toSet()
                gone.forEach { file(it).delete() }
                grids = have - gone + fresh
                fresh.isNotEmpty() || gone.isNotEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                grids = null // some files may have been swapped before the failure: look again
                false
            }
        }
    }

    private fun loaded(): Map<String, CrimeGrid> = grids ?: dir().listFiles().orEmpty()
        .mapNotNull { f -> FILE_NAME.matchEntire(f.name)?.let { it.groupValues[1] to f } }
        .mapNotNull { (id, f) -> runCatching { id to CrimeGrid.open(f) }.getOrNull() }
        .toMap().also { grids = it }

    /** Fetches one file beside its place and opens it there first, so a bad download never replaces a good file. */
    private fun download(entry: Entry): CrimeGrid {
        val target = file(entry.id)
        val staged = File(target.path + ".tmp")
        try {
            get(entry.url) { body -> staged.outputStream().use { body.copyTo(it) } }
            if (staged.length() != entry.sizeBytes) throw IOException("${entry.id}: ${staged.length()} bytes")
            CrimeGrid.open(staged)
            if (!staged.renameTo(target)) throw IOException("${entry.id}: not saved")
            return CrimeGrid.open(target)
        } finally {
            staged.delete()
        }
    }

    private fun file(id: String) = File(dir().apply { mkdirs() }, "crime-$id.bin")

    private fun <T> get(url: String, read: (java.io.InputStream) -> T): T =
        http.newCall(Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()).execute().use { reply ->
            if (!reply.isSuccessful) throw IOException("HTTP ${reply.code}")
            read(reply.body!!.byteStream())
        }

    private companion object {
        val FILE_ID = Regex("[a-z0-9-]+")
        val FILE_NAME = Regex("crime-($FILE_ID)\\.bin")
    }
}

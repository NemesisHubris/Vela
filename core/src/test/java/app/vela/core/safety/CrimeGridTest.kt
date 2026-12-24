package app.vela.core.safety

import app.vela.core.model.LatLngBounds
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.DeflaterOutputStream

/** SPEC 7.8: reading the baked crime grid. The file is written here by the layout in `scripts/crime_grid.py`. */
class CrimeGridTest {
    @get:Rule val folder = TemporaryFolder()

    private val replies = HashMap<String, ByteArray>()
    private val asked = mutableListOf<String>()
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url.toString()
        asked += url
        val body = replies[url]
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (body == null) 404 else 200).message("x")
            .body((body ?: ByteArray(0)).toResponseBody()).build()
    }.build()
    private lateinit var dir: File

    @Before fun setUp() { dir = File(folder.root, "crime") }

    private fun deflate(bytes: ByteArray) = ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(bytes) } }.toByteArray()

    private fun varints(vararg values: Int) = ByteArrayOutputStream().also { out ->
        for (value in values) {
            var v = value
            while (v >= 0x80) { out.write(v and 0x7F or 0x80); v = v ushr 7 }
            out.write(v)
        }
    }.toByteArray()

    /** Davis: a city and a county, both with reports in square (7708, -24349), which is index 851 of tile (77, -244). */
    private fun davis(version: Int = 1): ByteArray {
        val city = varints(0, 2, 851, 4, 0, 300, 2, 0, 0, 1, 1, 0, 0, 0, 0, 0)
        val county = varints(1, 1, 851, 0, 0, 0, 5, 0, 0)
        val tile = deflate(city + county)
        fun source(id: String, squares: Int, totals: String, more: String = "") =
            """{"id":"$id","name":"$id","license":"CC0 1.0","from":"2025-12","to":"2026-11","months":12,"squares":$squares,"totals":$totals$more}"""
        val header = """{"version":$version,"squaresPerDegree":200,"tileSquares":100,"kinds":["theft_person","vehicle","robbery","violence","bike","new_kind"],
            "sources":[${source("city", 100, "[50,0,1000,200,0,9]")},${source("county", 10, "[0,0,0,20,0,0]", ""","unplaced":[0,0,0,50,0,0],"partial":["violence","new_kind"]""")}],"tiles":[77,-244,${tile.size}]}"""
        val packed = deflate(header.toByteArray())
        return ByteArrayOutputStream().also { out ->
            DataOutputStream(out).run { writeBytes("VELACRM1"); writeInt(packed.size); write(packed); write(tile) }
        }.toByteArray()
    }

    private fun grid(bytes: ByteArray = davis()) = CrimeGrid.open(File(folder.root, "g.bin").apply { writeBytes(bytes) })
    private val view = LatLngBounds(38.53, -121.76, 38.56, -121.73)

    @Test fun `two sources in one square are added and the larger one is named`() {
        val both = grid().squares(view).first { it.counts.size > 2 }
        assertEquals(mapOf(SafetyCategory.THEFT_PERSON to 4, SafetyCategory.ROBBERY to 300, SafetyCategory.VIOLENCE to 7), both.counts)
        assertEquals("city", both.source.id)
        assertEquals(38.54, both.bounds.south, 1e-9)
        assertEquals(-121.745, both.bounds.west, 1e-9)
    }

    @Test fun `a kind the source never reports is missing and not zero`() {
        val counts = grid().squares(view).map { it.counts.keys }
        assertTrue(counts.none { SafetyCategory.VEHICLE in it || SafetyCategory.BIKE_THEFT in it })
    }

    @Test fun `a kind published only in part is marked on the square and its answer`() {
        val both = grid().squares(view).first { it.counts.size > 2 }
        assertEquals(setOf(SafetyCategory.VIOLENCE), both.partial)
        assertEquals(setOf(SafetyCategory.VIOLENCE), SafetyScorer.scoreSquare(both, both.bounds.center, "Davis", 0L).partial)
        assertTrue(grid().squares(view).filter { it !== both && it.source.id == "city" }.all { it.partial.isEmpty() || it.counts.size > 2 })
    }

    @Test fun `a square far above the source's average is not typical`() {
        val square = grid().squares(view).first { it.source.id == "city" && it.counts[SafetyCategory.ROBBERY] == 300 }
        assertEquals(SafetyScorer.levelFor(300, 10.0, SafetyCategory.ROBBERY, 12).first, square.level(SafetyCategory.ROBBERY))
    }

    @Test fun `a place with no source has no squares`() {
        assertEquals(emptyList<CrimeSquare>(), grid().squares(LatLngBounds(51.4, -0.2, 51.6, 0.1)))
    }

    @Test fun `a view across the antimeridian does not read the whole row`() {
        assertEquals(emptyList<CrimeSquare>(), grid().squares(LatLngBounds(38.0, 179.0, 39.0, -179.0)))
    }

    @Test fun `a file cut short or of another kind is refused`() {
        assertThrows(java.io.IOException::class.java) { grid(davis().dropLast(1).toByteArray()) }
        assertThrows(java.io.IOException::class.java) { grid(ByteArray(64)) }
    }

    private fun publish(version: Int, bytes: ByteArray = davis(version), size: Int = bytes.size) {
        replies["https://x/us.bin"] = bytes
        replies["https://x/m.json"] = """{"version":$version,"files":[{"id":"us","url":"https://x/us.bin","sizeBytes":$size}]}""".toByteArray()
    }

    @Test fun `a refresh downloads once per bake and the answer needs no request`() = runBlocking {
        val store = CrimeGridStore({ dir }, http)
        assertEquals(0, store.squares(view).size)
        publish(1)
        assertTrue(store.refresh("https://x/m.json"))
        assertFalse(store.refresh("https://x/m.json"))
        asked.clear()
        assertEquals(2, store.squares(view).size)
        assertEquals(2, CrimeGridStore({ dir }, http).squares(view).size)
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun `a bad download keeps the file there is`() = runBlocking {
        val store = CrimeGridStore({ dir }, http)
        publish(1)
        store.refresh("https://x/m.json")
        publish(2, davis(2).dropLast(3).toByteArray(), davis(2).size)
        assertFalse(store.refresh("https://x/m.json"))
        assertEquals(2, store.squares(view).size)
        assertEquals(listOf("crime-us.bin"), dir.list()!!.toList())
    }

    private class Shipped(override val version: Int, val files: Map<String, ByteArray>) : CrimeGridStore.Bundle {
        var opened = 0
        override val names get() = files.keys.toList() + "version.txt"
        override fun open(name: String) = files.getValue(name).inputStream().also { opened++ }
    }

    @Test fun `the bundled files answer with no request and are copied once`() = runBlocking {
        val shipped = Shipped(5, mapOf("crime-us.bin" to davis(5)))
        assertEquals(2, CrimeGridStore({ dir }, http, shipped).squares(view).size)
        assertEquals(2, CrimeGridStore({ dir }, http, shipped).squares(view).size)
        assertEquals(1, shipped.opened)
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun `the newer of the bundled and the downloaded files is used`() = runBlocking {
        val old = Shipped(5, mapOf("crime-us.bin" to davis(5)))
        publish(6)
        assertTrue(CrimeGridStore({ dir }, http, old).refresh("https://x/m.json"))
        CrimeGridStore({ dir }, http, old).squares(view)
        assertEquals(6, CrimeGrid.open(File(dir, "crime-us.bin")).version)
        // An app update brings a newer bake, without a file that lost its source.
        val new = Shipped(7, mapOf("crime-ca.bin" to davis(7)))
        CrimeGridStore({ dir }, http, new).squares(view)
        assertEquals(setOf("crime-ca.bin", "bundled.txt"), dir.list()!!.toSet())
        assertFalse(CrimeGridStore({ dir }, http, new).refresh("https://x/none.json"))
    }

    @Test fun `a square in two files is given once with both counts`() = runBlocking {
        val shipped = Shipped(5, mapOf("crime-us.bin" to davis(5), "crime-us-odbl.bin" to davis(5)))
        val squares = CrimeGridStore({ dir }, http, shipped).squares(view)
        assertEquals(2, squares.size)
        assertEquals(600, squares.first { it.counts.size > 2 }.counts[SafetyCategory.ROBBERY])
    }

    @Test fun `a file the bake dropped is deleted`() = runBlocking {
        val store = CrimeGridStore({ dir }, http)
        publish(1)
        store.refresh("https://x/m.json")
        replies["https://x/m.json"] = """{"version":2,"files":[]}""".toByteArray()
        assertTrue(store.refresh("https://x/m.json"))
        assertEquals(0, store.squares(view).size)
        assertEquals(0, dir.list()!!.size)
    }

    @Test fun `a published bake older than the bundled one changes nothing`() = runBlocking {
        val shipped = Shipped(7, mapOf("crime-us.bin" to davis(7), "crime-ca.bin" to davis(7)))
        val store = CrimeGridStore({ dir }, http, shipped)
        publish(6)
        assertFalse(store.refresh("https://x/m.json"))
        assertEquals(setOf("crime-us.bin", "crime-ca.bin", "bundled.txt"), dir.list()!!.toSet())
        assertEquals(7, CrimeGrid.open(File(dir, "crime-us.bin")).version)
    }

    @Test fun `the squares stay readable while a refresh is loading its files`() = runBlocking {
        publish(1)
        var during: Int? = null
        lateinit var store: CrimeGridStore
        val watched = OkHttpClient.Builder().addInterceptor { chain ->
            // The second file is asked for when the first is on the phone.
            if (chain.request().url.toString() == "https://x/us2.bin") during = runBlocking { store.squares(view).size }
            chain.proceed(chain.request())
        }.addInterceptor(http.interceptors.single()).build()
        store = CrimeGridStore({ dir }, watched)
        store.refresh("https://x/m.json")
        val longer = davis(20_261_224)
        replies["https://x/us.bin"] = longer
        replies["https://x/us2.bin"] = longer
        replies["https://x/m.json"] = """{"version":20261224,"files":[{"id":"us","url":"https://x/us.bin","sizeBytes":${longer.size}},{"id":"us2","url":"https://x/us2.bin","sizeBytes":${longer.size}}]}""".toByteArray()
        assertTrue(store.refresh("https://x/m.json"))
        assertEquals(2, during)
        assertEquals(2, store.squares(view).size)
    }
}

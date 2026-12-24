package app.vela.core.safety

import app.vela.core.data.OverpassEndpoints
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Counts what stands around a place, the exposure proxy for "how many people and how much activity the offences came from". */
fun interface ExposureSource {
    suspend fun at(lat: Double, lng: Double, radiusM: Int): Exposure?
}

/**
 * Overpass `out count` over three sets inside the radius: amenity and shop nodes, building ways, transit stop nodes.
 * One request through [OverpassEndpoints]; null when no mirror answers (the scorer then uses the city's typical circle
 * and says the exposure adjustment was not applied). Overpass is often slow, so a mirror gets [CALL_TIMEOUT_SEC] at most.
 */
class OverpassExposure(
    private val http: OkHttpClient = OkHttpClient.Builder().callTimeout(CALL_TIMEOUT_SEC, TimeUnit.SECONDS).build(),
) : ExposureSource {
    private val areaHttp by lazy { http.newBuilder().callTimeout(AREA_WAIT_MS, TimeUnit.MILLISECONDS).build() }

    fun query(lat: Double, lng: Double, r: Int): String {
        val a = "around:$r,${"%.5f".format(java.util.Locale.ROOT, lat)},${"%.5f".format(java.util.Locale.ROOT, lng)}"
        return "[out:json][timeout:12];(node($a)[amenity];node($a)[shop];);out count;" +
            "way($a)[building];out count;" +
            "(node($a)[highway=bus_stop];node($a)[railway~\"station|tram_stop|subway_entrance\"];node($a)[public_transport=stop_position];);out count;"
    }

    /** A blocked socket outlives a deadline, so the lookup of an area runs here, where the deadline can leave it behind. */
    private val lookups = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override suspend fun at(lat: Double, lng: Double, radiusM: Int): Exposure? {
        if (radiusM != SafetyModel.AREA_RADIUS_M) return ask(http, lat, lng, radiusM)
        val lookup = lookups.async { ask(areaHttp, lat, lng, radiusM) }
        return try { withTimeoutOrNull(AREA_WAIT_MS) { lookup.await() } } finally { lookup.cancel() }
    }

    private suspend fun ask(http: OkHttpClient, lat: Double, lng: Double, radiusM: Int): Exposure? = runInterruptible(Dispatchers.IO) {
        OverpassEndpoints.run(http, query(lat, lng, radiusM)) { parse(it.string()) ?: throw IOException("not a count") }
    }

    fun parse(body: String): Exposure? {
        val els = parseObject(body)?.get("elements") as? JsonArray ?: return null
        val totals = els.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            if (o.s("type") != "count") return@mapNotNull null
            ((o["tags"] as? JsonObject)?.s("total"))?.toIntOrNull()
        }
        if (totals.size < 3) return null
        return Exposure(pois = totals[0], buildings = totals[1], stops = totals[2])
    }

    internal companion object {
        const val CALL_TIMEOUT_SEC = 15L

        /** The answer for an area waits for this lookup, which only fine-tunes it; most replies take under a second. A point is rescored later instead. */
        const val AREA_WAIT_MS = 2_000L
    }
}

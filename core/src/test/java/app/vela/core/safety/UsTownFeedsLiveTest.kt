package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Asks the US town feeds for real, one town at a time. Skipped without -DvelaLive=true:
 *   ./gradlew :core:testDebugUnitTest --tests '*UsTownFeedsLiveTest' -DvelaLive=true --rerun-tasks
 * It prints one line per town: how a 5 km view and a place went, the newest report and the yearly rates per 100,000.
 */
class UsTownFeedsLiveTest {
    private val fetcher = SafetyFetcher()
    private val sources = SafetySources.default(fetcher)
    private val window = SafetyWindow(LocalDate.now())

    /** The middle of the town's largest rectangles, largest first: the first ones of a county can be mountains. */
    private fun middles(p: SafetyProfile): List<LatLng> =
        p.boxes.sortedByDescending { (it.north - it.south) * (it.east - it.west) }.take(8).map { LatLng((it.north + it.south) / 2, (it.east + it.west) / 2) }

    private suspend fun probe(p: SafetyProfile): Boolean {
        val source = sources.getValue(p.sourceId)
        var view: SafetyResult<SafetyData> = SafetyResult.Empty
        for (middle in middles(p)) if (view == SafetyResult.Empty) view = source.loadResult(SafetyRequest(middle, window, 5_000))
        val data = (view as? SafetyResult.Data)?.value as? PointData
        val busiest = data?.records?.groupBy { "%.3f,%.3f".format(it.lat, it.lng) }?.maxByOrNull { it.value.size }?.value?.first()
        val place = busiest?.let { source.loadResult(SafetyRequest(LatLng(it.lat, it.lng), window)) as? SafetyResult.Data }?.value as? PointData
        val totals = if (p.placeBaseline) null else source.cityTotals(window)
        println(
            "${p.id}: view ${data?.records?.size ?: view} cut ${data?.truncated} ${data?.records?.groupingBy { it.category.key }?.eachCount()} newest " +
                "${data?.records?.maxOfOrNull { it.epochDay }?.let(LocalDate::ofEpochDay)}; place ${place?.records?.size}; per 100k " +
                "${totals?.mapValues { it.value * 100_000L / p.residents }?.mapKeys { it.key.key }}",
        )
        return data != null
    }

    private fun probeAll(profiles: List<SafetyProfile>, pauseMs: Long) = runBlocking {
        assumeTrue("set -DvelaLive=true to reach the feeds", System.getProperty("velaLive") == "true")
        val silent = profiles.filterNot { p -> probe(p).also { delay(pauseMs) } }
        assertTrue("no report from ${silent.map { it.id }}", silent.isEmpty())
    }

    /** Every eighth town, because the service is one company's. */
    @Test fun cityProtect() = probeAll(CityProtectSource.profiles.filterIndexed { i, _ -> i % 8 == 0 }, 500)

    @Test fun crimeMapping() = probeAll(CrimeMappingSource.profiles.filterIndexed { i, _ -> i % 10 == 0 }, 500)

    /** One city: the site refuses after some 70 requests. */
    @Test fun spotCrime() = probeAll(SpotCrimeSource.profiles.take(1), 0)

    @Test fun official() = probeAll(OfficialUsFeeds.profiles, 500)
}

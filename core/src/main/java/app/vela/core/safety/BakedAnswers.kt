package app.vela.core.safety

import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.floor

/**
 * Answers from the squares of the crime grid, counted ahead of time and read with no request. [hoodAt] is the neighborhood table's answer,
 * [profileAt] the profile whose source answers the map layer at a point.
 */
internal class BakedAnswers(
    private val grid: CrimeGridStore?,
    private val sourceIds: Set<String>,
    private val clock: () -> Long,
    private val today: () -> LocalDate,
    private val hoodAt: (LatLng) -> SafetyAssessment?,
    private val profileAt: (LatLng) -> SafetyProfile?,
) {
    /**
     * The baked square that holds [cell] and the profile of the live feed behind it, null when only the bake reads that police service. An area
     * table keeps its place, because its figures carry the level, except under the sources of [OVER_AREAS].
     */
    suspend fun at(profiles: List<SafetyProfile>, cell: LatLng): Pair<SafetyProfile?, CrimeSquare>? {
        val first = profiles.firstOrNull { it.sourceId in sourceIds }
        val square = grid?.squares(LatLngBounds(cell.lat, cell.lng, cell.lat, cell.lng))?.firstOrNull { it.counts.isNotEmpty() } ?: return null
        return when {
            first?.listsReports == true -> first to square
            square.source.id in OVER_AREAS || (first == null && hoodAt(cell) == null) -> null to square
            else -> null
        }
    }

    /**
     * The answer from [square], with the details of [live], the stored live answer; once the bake is old, a live answer from after it comes
     * first. With no [profile] there is no live feed, and a place under an area table keeps the level of its area ([areaLevel]).
     */
    suspend fun answer(
        square: CrimeSquare,
        profile: SafetyProfile?,
        cell: LatLng,
        live: SafetyAssessment?,
        areaLevel: suspend () -> CrimeClassification?,
    ): SafetyAssessment {
        if (live != null && !isCurrent(square)) {
            val bakedOn = square.bakedOn
            if (bakedOn == null || Instant.ofEpochMilli(live.computedAtMs).atZone(ZoneOffset.UTC).toLocalDate() > bakedOn) return live
        }
        val baked = SafetyScorer.scoreSquare(square, cell, areaOf(square, profile), clock())
        if (square.source.id in OVER_AREAS && profile == null) return baked.withClassification(areaLevel())
        return if (live == null) baked else SafetyScorer.withDetails(baked, live)
    }

    /** True while the feed behind [square] can hardly have a month the bake did not. */
    fun isCurrent(square: CrimeSquare): Boolean = square.bakedOn?.let { today() <= it.plusDays(SafetyRepository.BAKED_CURRENT_DAYS) } == true

    /** See [SafetyRepository.baked]. */
    suspend fun view(south: Double, west: Double, north: Double, east: Double): SafetyRepository.BakedView {
        val up = (ReportSquares.nearbyRows() + 1.0) / ReportSquares.PER_DEGREE
        val side = (ReportSquares.nearbyCols(maxOf(abs(south), abs(north))) + 1.0) / ReportSquares.PER_DEGREE
        val wide = if (west <= east) LatLngBounds(south - up, (west - side).coerceAtLeast(-180.0), north + up, (east + side).coerceAtMost(180.0))
        else LatLngBounds(south - up, west, north + up, east)
        val around = drawable(grid?.squares(wide).orEmpty())
        val squares = around.filter { s ->
            boxMeetsView(doubleArrayOf(s.bounds.south, s.bounds.west, s.bounds.north, s.bounds.east), south, west, north, east)
        }
        val recent = squares.filter(::isCurrent)
        fun isNearRecent(p: LatLng) = recent.any {
            abs(it.bounds.south - p.lat) <= SafetyRepository.BAKED_NEAR_DEG && Longitudes.distance(it.bounds.west, p.lng) <= SafetyRepository.BAKED_NEAR_DEG
        }
        val current = squares.isNotEmpty() && centerAndCorners(south, west, north, east)
            .mapNotNull { p -> profileAt(p)?.takeIf { it.listsReports }?.let { it.sourceId to p } }
            .distinctBy { it.first }
            .all { (_, p) -> isNearRecent(p) }
        return SafetyRepository.BakedView(squares, current, ReportSquares.ofBaked(squares, around))
    }

    /** The [squares] a place sheet would answer from ([at]), so the map never draws counts the sheet does not use. Looked up once per service and small block. */
    private suspend fun drawable(squares: List<CrimeSquare>): List<CrimeSquare> = squares
        .groupBy {
            Triple(it.source.id, floor(it.bounds.south / SafetyRepository.ANSWER_BLOCK_DEG), floor(it.bounds.west / SafetyRepository.ANSWER_BLOCK_DEG))
        }
        .values.flatMap { block ->
            val b = block.first().bounds
            val middle = LatLng((b.south + b.north) / 2, (b.west + b.east) / 2)
            if (at(SafetyProfiles.matching(middle), middle) != null) block else emptyList()
        }

    /** What a place in [square] is labeled with: the police force's area where one profile covers many forces, else the profile's city, else the source's area. */
    private fun areaOf(square: CrimeSquare, profile: SafetyProfile?): String = when {
        profile == null -> OVER_AREAS[square.source.id] ?: square.source.name.substringBefore(",")
        profile.sourceId == UkPoliceSource.ID -> UkForceRates.areaName(square.source.id.substringAfter('/'))
        else -> profile.cityName
    }

    private companion object {
        /** Police services that only the bake reads, in places an area table covers too: their squares are finer than its areas. By id, with the name of the area. */
        val OVER_AREAS = mapOf(
            "lt" to "Lithuania",
            "ca-durham" to "Durham Region",
            "ca-sherbrooke" to "Sherbrooke",
            "ca-maple-ridge" to "Maple Ridge",
        )
    }
}

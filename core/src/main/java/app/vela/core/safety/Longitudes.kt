package app.vela.core.safety

import kotlin.math.abs

/** Longitudes in degrees, for boxes that may cross the antimeridian (west > east). */
internal object Longitudes {
    /** [lng] in -180..180. */
    fun normalize(lng: Double): Double {
        var x = lng
        while (x > 180.0) x -= 360.0
        while (x < -180.0) x += 360.0
        return x
    }

    /** The shorter way around between two longitudes (0..180). */
    fun distance(a: Double, b: Double): Double = abs(normalize(a - b))

    /** The middle of a box. */
    fun center(west: Double, east: Double): Double {
        val e = if (west > east) east + 360.0 else east
        return normalize((west + e) / 2)
    }

    /** True when [lng] lies in a box. */
    fun inBox(lng: Double, west: Double, east: Double): Boolean =
        if (west <= east) lng in west..east else lng >= west || lng <= east
}

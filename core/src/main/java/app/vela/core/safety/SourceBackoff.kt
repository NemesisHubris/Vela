package app.vela.core.safety

/**
 * What failed lately, in memory only, so a re-open does not hammer a host that refused. A cell remembers a lookup that failed or came back
 * empty for [failTtlMs]; a source that failed is left alone by every cell and map view for [SafetyRepository.SOURCE_WAIT_MS].
 * Sources are told apart by profile, so one crimemapping agency that fails never holds back another city.
 */
internal class SourceBackoff(private val clock: () -> Long, private val failTtlMs: Long) {
    private val cells = HashMap<String, Long>()
    private val sources = HashMap<String, Long>()
    private val corners = HashMap<String, Long>()

    /** True while the source of [profile] is left alone: its cells go to the next one. */
    @Synchronized fun sourceWaiting(profile: SafetyProfile): Boolean {
        val at = sources[profile.id] ?: return false
        if (clock() - at in 0 until SafetyRepository.SOURCE_WAIT_MS) return true
        sources.remove(profile.id)
        return false
    }

    @Synchronized fun markSource(profile: SafetyProfile) {
        if (!profile.rules.failsPerCell) sources[profile.id] = clock()
    }

    /** True while the source of [profile] failed at a map corner within [SafetyRepository.CORNER_WAIT_MS]. Only the corners of other views skip it: its own places still ask. */
    @Synchronized fun cornerWaiting(profile: SafetyProfile): Boolean =
        corners[profile.id].let { it != null && clock() - it in 0 until SafetyRepository.CORNER_WAIT_MS }

    @Synchronized fun markCorner(profile: SafetyProfile) { corners[profile.id] = clock() }

    /** True while the cell behind [key] had no answer from [profile] lately. */
    @Synchronized fun cellWaiting(profile: SafetyProfile, key: String): Boolean {
        if (cells.size > SafetyRepository.MAX_BOOKKEEPING) cells.entries.removeAll { clock() - it.value !in 0 until failTtlMs }
        val at = cells[key] ?: return false
        return clock() - at in 0 until minOf(failTtlMs, profile.rules.failTtlMs)
    }

    @Synchronized fun markCell(key: String) { cells[key] = clock() }

    /** Lets the sources of [profileIds] be asked again at once. */
    @Synchronized fun retry(profileIds: Set<String>) {
        sources.keys.removeAll(profileIds)
        corners.keys.removeAll(profileIds)
    }

    /** Forgets the cells, which stand for places. */
    @Synchronized fun clearCells() = cells.clear()
}

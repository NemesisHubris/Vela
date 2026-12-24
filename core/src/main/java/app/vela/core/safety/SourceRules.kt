package app.vela.core.safety

/** How the repository keeps and retries the answers of one source, where that differs from every other source. The rules sit beside their source. */
internal class SourceRules(
    /** How long a stored answer is used; null = as long as the repository keeps any answer. */
    val answerTtlMs: Long? = null,
    /** The longest a failed lookup is remembered; null = as long as the repository remembers any failure. */
    val failTtlMs: Long = Long.MAX_VALUE,
    /** True when the source publishes a range of months that moves: the month is then part of the stored answer's key. */
    val keyedByMonth: Boolean = false,
    /** True when a failure at one cell says nothing about the others, so the source is never held back for all of them. */
    val failsPerCell: Boolean = false,
) {
    companion object {
        val DEFAULT = SourceRules()

        fun of(sourceId: String): SourceRules = if (sourceId == UkPoliceSource.ID) UkPoliceSource.RULES else DEFAULT
    }
}

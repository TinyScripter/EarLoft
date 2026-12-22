package de.kleinabersmart.earloft.clip

/**
 * The part of an episode a clip covers, in ms of the episode. Always at least [MIN_MS] and at most [MAX_MS] long and within the
 * episode ([durationMs]); the edits keep it so by moving the other end along.
 */
data class ClipRange(val startMs: Long, val endMs: Long, val durationMs: Long) {
    val lengthMs: Long get() = endMs - startMs

    /** Start at [ms]; the end follows if the clip would get too short or too long. */
    fun withStart(ms: Long): ClipRange {
        val start = ms.coerceIn(0, (durationMs - MIN_MS).coerceAtLeast(0))
        val end = endMs.coerceIn(start + MIN_MS, start + MAX_MS).coerceAtMost(durationMs)
        return copy(startMs = start, endMs = end)
    }

    /** End at [ms]; the start follows if the clip would get too short or too long. */
    fun withEnd(ms: Long): ClipRange {
        val end = ms.coerceIn(MIN_MS.coerceAtMost(durationMs), durationMs)
        val start = startMs.coerceIn(end - MAX_MS, end - MIN_MS).coerceAtLeast(0)
        return copy(startMs = start, endMs = end)
    }

    /**
     * The part of the episode a slider for this clip shows: the clip with [SLIDER_MARGIN_MS] on both sides. Over the whole
     * episode both ends would lie on top of each other and a pixel would be several seconds.
     */
    fun sliderWindow(): LongRange =
        (startMs - SLIDER_MARGIN_MS).coerceAtLeast(0)..(endMs + SLIDER_MARGIN_MS).coerceAtMost(durationMs)

    fun isWithin(window: LongRange): Boolean = startMs >= window.first && endMs <= window.last

    companion object {
        const val DEFAULT_MS = 30_000L
        const val SLIDER_MARGIN_MS = 2 * 60_000L
        const val MIN_MS = 1_000L

        /** Long enough for a thought, short enough for a messenger's file limit (AAC at 128 kbit/s: about 5 MB). */
        const val MAX_MS = 5 * 60_000L

        /** A clip of [DEFAULT_MS] from [positionMs]; near the end it reaches back from the end instead. */
        fun from(positionMs: Long, durationMs: Long): ClipRange {
            val duration = durationMs.coerceAtLeast(MIN_MS)
            val end = (positionMs.coerceIn(0, duration) + DEFAULT_MS).coerceAtMost(duration)
            return ClipRange((end - DEFAULT_MS).coerceAtLeast(0), end, duration)
        }
    }
}

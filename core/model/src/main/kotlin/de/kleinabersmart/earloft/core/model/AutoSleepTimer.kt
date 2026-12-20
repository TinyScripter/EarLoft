package de.kleinabersmart.earloft.core.model

/**
 * Automatic sleep timer for books and episodes: whenever playback of one starts between [fromMinute] and [untilMinute] (minutes of the
 * day, local time; the window may run past midnight), the sleep timer starts with [minutes] unless one is already running. One setting
 * for both sections, like shaking to extend.
 */
data class AutoSleepTimer(
    val enabled: Boolean = false,
    val fromMinute: Int = DEFAULT_FROM_MINUTE,
    val untilMinute: Int = DEFAULT_UNTIL_MINUTE,
    val minutes: Int = DEFAULT_MINUTES,
) {
    /** [minuteOfDay] lies in the window; the start belongs to it, the end doesn't. The same start and end mean the whole day. */
    fun covers(minuteOfDay: Int): Boolean = when {
        fromMinute == untilMinute -> true
        fromMinute < untilMinute -> minuteOfDay in fromMinute until untilMinute
        else -> minuteOfDay >= fromMinute || minuteOfDay < untilMinute
    }

    companion object {
        const val MINUTES_PER_DAY = 24 * 60
        const val DEFAULT_FROM_MINUTE = 22 * 60
        const val DEFAULT_UNTIL_MINUTE = 6 * 60
        const val DEFAULT_MINUTES = 30

        /** Durations to choose from. */
        val MINUTE_CHOICES = listOf(15, 30, 45, 60, 90, 120)
    }
}

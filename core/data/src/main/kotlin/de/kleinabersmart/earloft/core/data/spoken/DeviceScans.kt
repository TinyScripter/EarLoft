package de.kleinabersmart.earloft.core.data.spoken

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * When the scans of the books ([LocalBooks.sync]) and podcasts ([LocalPodcasts.sync]) on the device last got through in this process
 * (wall clock; 0 = not yet), also with them switched off. The backup holds the watch until then (review5 8.12, 8.16 W2) and wakes
 * on a change: a scan that finds nothing writes no table (8.16 W3). Process-wide like the singletons themselves, so the backup can
 * read them without depending on the whole book stack.
 */
internal object DeviceScans {
    val books = MutableStateFlow(0L)
    val podcasts = MutableStateFlow(0L)
}

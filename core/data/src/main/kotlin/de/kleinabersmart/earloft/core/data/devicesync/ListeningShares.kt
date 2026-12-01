package de.kleinabersmart.earloft.core.data.devicesync

import de.kleinabersmart.earloft.core.database.entity.ListeningDayEntity
import de.kleinabersmart.earloft.core.database.entity.ListeningStatEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.LOCAL_PODCAST_PREFIX

/** The listening time of one device in one podcast ([SyncKind.LISTENING]). */
internal data class ListeningShare(val deviceId: String, val feedKey: String, val payload: ListeningPayload) {
    val key: String get() = SyncKeys.listening(deviceId, feedKey)

    /** The last listen, `null` if unknown (imported numbers only). */
    val lastListenedAt: Long? get() = payload.items.maxOfOrNull { it.at }?.takeIf { it > 0 }
}

/**
 * The podcast listening time in the database, per device and podcast (`sync_konzept.md` 11): this device's own ([ownDeviceId]; counted
 * and imported together) and the shares of other devices ([ListeningStatEntity.deviceSource]). Podcasts from the device's folders
 * stay here. Several addresses of the same podcast (`http` and `https`) are one share.
 */
internal fun listeningShares(
    stats: List<ListeningStatEntity>,
    days: List<ListeningDayEntity>,
    ownDeviceId: String,
): List<ListeningShare> {
    fun deviceOf(source: String) = ListeningStatEntity.deviceOf(source) ?: ownDeviceId
    fun synced(groupKey: String) = !groupKey.startsWith(LOCAL_PODCAST_PREFIX)
    val statsByShare = stats.filter { it.kind == BookKind.EPISODE && synced(it.groupKey) }
        .groupBy { deviceOf(it.source) to SyncKeys.feedKey(it.groupKey) }
    val daysByShare = days.filter { it.kind == BookKind.EPISODE && synced(it.groupKey) }
        .groupBy { deviceOf(it.source) to SyncKeys.feedKey(it.groupKey) }
    return (statsByShare.keys + daysByShare.keys).map { share ->
        val rows = statsByShare[share].orEmpty()
        val newestFirst = compareByDescending<ListeningStatEntity> { it.lastListenedAt }.thenByDescending { it.itemTitle }
        val items = rows.groupBy { it.itemKey }.map { (key, same) ->
            ListeningItem(key, same.sortedWith(newestFirst).first().itemTitle, same.sumOf { it.listenedMs }, same.maxOf { it.lastListenedAt })
        }.sortedBy { it.key }
        val dayRows = daysByShare[share].orEmpty().groupBy { it.day }.map { (day, same) ->
            ListeningDay(day, same.sumOf { it.listenedMs }, same.sumOf { it.savedMs })
        }.sortedBy { it.day }
        val title = rows.sortedWith(compareByDescending<ListeningStatEntity> { it.lastListenedAt }.thenByDescending { it.groupTitle })
            .firstOrNull()?.groupTitle.orEmpty()
        ListeningShare(share.first, share.second, ListeningPayload(title, items, dayRows))
    }
}

/** The rows of [payload] in the group [groupKey] under [source] ([listeningShares] backwards). */
internal fun listeningRows(
    payload: ListeningPayload,
    groupKey: String,
    source: String,
): Pair<List<ListeningStatEntity>, List<ListeningDayEntity>> {
    val stats = payload.items.map {
        ListeningStatEntity(
            source = source,
            kind = BookKind.EPISODE,
            groupKey = groupKey,
            groupTitle = payload.title,
            itemKey = it.key,
            itemTitle = it.title,
            listenedMs = it.ms,
            lastListenedAt = it.at,
        )
    }
    val days = payload.days.map { ListeningDayEntity(it.day, BookKind.EPISODE, groupKey, it.ms, it.savedMs, source) }
    return stats to days
}

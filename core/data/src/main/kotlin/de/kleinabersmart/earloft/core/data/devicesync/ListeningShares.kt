package de.kleinabersmart.earloft.core.data.devicesync

import de.kleinabersmart.earloft.core.database.entity.ListeningDayEntity
import de.kleinabersmart.earloft.core.database.entity.ListeningStatEntity
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.LOCAL_PODCAST_PREFIX

/**
 * The listening time of one device in one podcast ([SyncKind.LISTENING]) or in the books of one source ([SyncKind.BOOK_LISTENING]);
 * [scope] is the podcast's feed key or the books' [SyncKeys.bookStatsScope].
 */
internal data class ListeningShare(val deviceId: String, val scope: String, val payload: ListeningPayload) {
    val key: String get() = SyncKeys.listening(deviceId, scope)

    /** The last listen, `null` if unknown (imported numbers only). */
    val lastListenedAt: Long? get() = payload.items.maxOfOrNull { it.at }?.takeIf { it > 0 }
}

/** The podcast of a statistics group: its feed key; `null` for podcasts from the device's folders, which stay here. */
internal fun podcastStatsScope(groupKey: String): String? = if (groupKey.startsWith(LOCAL_PODCAST_PREFIX)) null else SyncKeys.feedKey(groupKey)

/**
 * The listening time of [kind] in the database, per device and [scopeOf] its group (`sync_konzept.md` 11): this device's own
 * ([ownDeviceId]; counted and imported together) and the shares of other devices ([ListeningStatEntity.deviceSource]). Groups
 * without a scope stay here. Several groups of the same scope (a podcast's `http` and `https` address) are one share.
 */
internal fun listeningShares(
    stats: List<ListeningStatEntity>,
    days: List<ListeningDayEntity>,
    ownDeviceId: String,
    kind: BookKind = BookKind.EPISODE,
    scopeOf: (groupKey: String) -> String? = ::podcastStatsScope,
): List<ListeningShare> {
    fun deviceOf(source: String) = ListeningStatEntity.deviceOf(source) ?: ownDeviceId
    val scopes = HashMap<String, String?>()
    fun scope(groupKey: String) = scopes.getOrPut(groupKey) { scopeOf(groupKey) }
    val statsByShare = stats.filter { it.kind == kind && scope(it.groupKey) != null }
        .groupBy { deviceOf(it.source) to scope(it.groupKey)!! }
    val daysByShare = days.filter { it.kind == kind && scope(it.groupKey) != null }
        .groupBy { deviceOf(it.source) to scope(it.groupKey)!! }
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
    kind: BookKind = BookKind.EPISODE,
): Pair<List<ListeningStatEntity>, List<ListeningDayEntity>> {
    val stats = payload.items.map {
        ListeningStatEntity(
            source = source,
            kind = kind,
            groupKey = groupKey,
            groupTitle = payload.title,
            itemKey = it.key,
            itemTitle = it.title,
            listenedMs = it.ms,
            lastListenedAt = it.at,
        )
    }
    val days = payload.days.map { ListeningDayEntity(it.day, kind, groupKey, it.ms, it.savedMs, source) }
    return stats to days
}

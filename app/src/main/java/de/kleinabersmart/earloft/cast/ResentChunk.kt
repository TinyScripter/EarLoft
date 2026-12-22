package de.kleinabersmart.earloft.cast

/** A title in the receiver's queue: its receiver item ID and its media ID. */
internal data class RemoteTitle(val uid: Any, val mediaId: String)

/**
 * The item IDs under which the titles of a chunk ([mediaIds]) arrived in [queue]: those the receiver didn't hold before ([known]),
 * in the queue's order and at most one per title of the chunk. If the receiver took the chunk twice, these are the first copy.
 */
internal fun arrivedChunk(queue: List<RemoteTitle>, known: Set<Any>, mediaIds: List<String>): List<Any> {
    val wanted = mediaIds.toHashSet()
    return queue.filter { it.uid !in known && it.mediaId in wanted }.take(mediaIds.size).map { it.uid }
}

/**
 * A chunk ([mediaIds], in order) that went to the receiver a second time because its first report didn't come in time. If the
 * receiver had taken the first one after all, the titles are in its queue twice. [known] are the item IDs it held once the chunk
 * was reported, including the reported copy.
 */
internal class ResentChunk(val mediaIds: List<String>, val known: Set<Any>) {
    /**
     * The positions of the second copy in [queue], or empty while there is none. Only the whole chunk in one piece and in order:
     * single titles the user added meanwhile are no copy.
     */
    fun copyIn(queue: List<RemoteTitle>): IntRange? {
        val wanted = mediaIds.toHashSet()
        val added = queue.indices.filter { queue[it].uid !in known && queue[it].mediaId in wanted }
        if (added.size != mediaIds.size || added.last() - added.first() != added.size - 1) return null
        return if (added.map { queue[it].mediaId } == mediaIds) added.first()..added.last() else null
    }
}

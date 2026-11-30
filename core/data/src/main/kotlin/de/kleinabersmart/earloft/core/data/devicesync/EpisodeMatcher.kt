package de.kleinabersmart.earloft.core.data.devicesync

import de.kleinabersmart.earloft.core.database.dao.EpisodeAudio

/**
 * Finds the episode of a subscription that an episode action of a gpodder server means (`sync_konzept.md` 5.3). Other apps
 * mostly send only the address of the audio file, rarely a guid; addresses change with tracking prefixes and tokens. In this order:
 * guid, the same address (without scheme), the same address without query, the same file name if only one episode has it.
 */
class EpisodeMatcher(episodes: List<EpisodeAudio>) {
    private val byGuid = episodes.associateBy { it.remoteId }
    private val byAddress = episodes.associateBy { address(it.audioUrl) }
    private val byPath = episodes.associateBy { path(it.audioUrl) }
    private val byFileName: Map<String, EpisodeAudio> = episodes.groupBy { fileName(it.audioUrl) }
        .filter { (name, list) -> name.isNotEmpty() && list.size == 1 }
        .mapValues { it.value.single() }

    /** The `remoteId` of the episode; `null` if none fits. */
    fun match(guid: String?, episodeUrl: String): String? =
        (guid?.takeIf { it.isNotBlank() }?.let(byGuid::get)
            ?: byAddress[address(episodeUrl)]
            ?: byPath[path(episodeUrl)]
            ?: byFileName[fileName(episodeUrl)])?.remoteId

    /** The audio address of an episode, for sending; `null` if it has none here. */
    fun audioOf(remoteId: String): String? = byGuid[remoteId]?.audioUrl

    companion object {
        private fun address(url: String) = url.trim().substringAfter("://").lowercase()

        private fun path(url: String) = address(url).substringBefore('?').substringBefore('#')

        internal fun fileName(url: String) = path(url).trimEnd('/').substringAfterLast('/')
    }
}

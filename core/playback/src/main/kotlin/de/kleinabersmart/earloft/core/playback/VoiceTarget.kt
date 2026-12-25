package de.kleinabersmart.earloft.core.playback

import de.kleinabersmart.earloft.core.data.search.AreaSearchResults
import de.kleinabersmart.earloft.core.model.Song

/** What plays on "Play …" (Android Auto, Assistant, `MEDIA_PLAY_FROM_SEARCH`). */
internal sealed interface VoiceTarget {
    /** A book or an episode. */
    data class Spoken(val bookId: Long) : VoiceTarget

    /** A podcast: its next episode ([PodcastBrowse.startEpisodeOf]). */
    data class Feed(val feedId: String) : VoiceTarget
    data class Songs(val songs: List<Song>) : VoiceTarget
    data class Artist(val artistId: Long) : VoiceTarget
    data class Album(val albumId: Long) : VoiceTarget

    /** A genre in any spelling ([de.kleinabersmart.earloft.core.model.Genre.key]): its songs, shuffled. */
    data class Genre(val name: String) : VoiceTarget

    /** A fixed or dynamic playlist, by its browse folder ([MediaIds.playlist], [MediaIds.smartPlaylist]). */
    data class Playlist(val folderId: String) : VoiceTarget
    data object None : VoiceTarget
}

/**
 * Picks from the results of the enabled areas: exact titles first (book, podcast, a playlist's name, a genre, song, episode), then, as
 * before for music, the first artist or the first album, then the first podcast, the first book (search also finds books via
 * the author), the first episode, and finally all matching songs. [playlists] are the names and folders of the fixed and dynamic
 * playlists (empty with music off); only an exact name counts, as the user chose it.
 */
internal fun chooseVoiceTarget(
    query: String,
    hits: AreaSearchResults,
    playlists: List<Pair<String, String>> = emptyList(),
): VoiceTarget {
    val wanted = query.trim()
    fun String.isWanted() = trim().equals(wanted, ignoreCase = true)

    hits.books.firstOrNull { it.book.title.isWanted() }?.let { return VoiceTarget.Spoken(it.book.id) }
    hits.feeds.firstOrNull { it.title.isWanted() }?.let { return VoiceTarget.Feed(it.id) }
    playlists.firstOrNull { (name, _) -> name.isWanted() }?.let { (_, folderId) -> return VoiceTarget.Playlist(folderId) }
    // Before the songs: "Play Jazz" means the genre, not the one song of that name; without this it played the first artist "Jazz …".
    hits.music.genres.firstOrNull { it.name.isWanted() }?.let { return VoiceTarget.Genre(it.name) }
    hits.music.songs.filter { it.title.isWanted() }.takeIf { it.isNotEmpty() }?.let { return VoiceTarget.Songs(it) }
    hits.episodes.firstOrNull { it.book.title.isWanted() }?.let { return VoiceTarget.Spoken(it.book.id) }
    hits.music.artists.firstOrNull()?.let { return VoiceTarget.Artist(it.id) }
    hits.music.albums.firstOrNull()?.let { return VoiceTarget.Album(it.id) }
    hits.feeds.firstOrNull()?.let { return VoiceTarget.Feed(it.id) }
    hits.books.firstOrNull()?.let { return VoiceTarget.Spoken(it.book.id) }
    hits.episodes.firstOrNull()?.let { return VoiceTarget.Spoken(it.book.id) }
    return if (hits.music.songs.isNotEmpty()) VoiceTarget.Songs(hits.music.songs) else VoiceTarget.None
}

/**
 * [chooseVoiceTarget] and [resolve] it; a playlist without songs to play (empty, or a dynamic one with none playable right now)
 * gives way to the other hits, e.g. the artist the playlist is named after, instead of "nothing found".
 */
internal suspend fun resolveVoiceTarget(
    query: String,
    hits: AreaSearchResults,
    playlists: List<Pair<String, String>>,
    resolve: suspend (VoiceTarget) -> VoiceTarget,
): VoiceTarget {
    var candidates = playlists
    while (true) {
        val target = chooseVoiceTarget(query, hits, candidates)
        val resolved = resolve(target)
        if (target !is VoiceTarget.Playlist || resolved != VoiceTarget.Songs(emptyList())) return resolved
        candidates = candidates.filter { (_, folderId) -> folderId != target.folderId }
    }
}

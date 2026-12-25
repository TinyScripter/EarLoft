package de.kleinabersmart.earloft.core.playback

import de.kleinabersmart.earloft.core.data.search.AreaSearchResults
import de.kleinabersmart.earloft.core.model.Album
import de.kleinabersmart.earloft.core.model.Artist
import de.kleinabersmart.earloft.core.model.Book
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.BookWithProgress
import de.kleinabersmart.earloft.core.model.Genre
import de.kleinabersmart.earloft.core.model.PodcastFeed
import de.kleinabersmart.earloft.core.model.SearchResults
import de.kleinabersmart.earloft.core.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceTargetTest {

    private fun song(id: Long, title: String) = Song(id, title, "Artist", 1, "Album", 1000, 1, 1, isFavorite = false)
    private fun book(id: Long, title: String, kind: BookKind = BookKind.BOOK) =
        BookWithProgress(Book(id = id, serverId = "s", kind = kind, title = title, author = "Author", durationMs = 1, remoteId = "r$id"), null)
    private fun feed(id: String, title: String) =
        PodcastFeed(id, "https://x/$id", title, "", "", null, autoDownload = false, lastRefreshAt = 0)

    private val music = SearchResults(
        songs = listOf(song(1, "Harry Potter Theme"), song(2, "Hedwig")),
        albums = listOf(Album(5, "Harry Potter Soundtrack", "Williams", null, 2)),
        artists = listOf(Artist(9, "John Williams", 3)),
    )

    @Test
    fun `an exact book title wins over music`() {
        val hits = AreaSearchResults(music = music, books = listOf(book(20, "Harry Potter Theme")))
        assertEquals(VoiceTarget.Spoken(20), chooseVoiceTarget("harry potter theme", hits))
    }

    @Test
    fun `an exact podcast title starts that podcast`() {
        val hits = AreaSearchResults(music = music, feeds = listOf(feed("f", "Hedwig")))
        assertEquals(VoiceTarget.Feed("f"), chooseVoiceTarget("Hedwig", hits))
    }

    @Test
    fun `an exact song title plays those songs`() {
        assertEquals(VoiceTarget.Songs(listOf(song(2, "Hedwig"))), chooseVoiceTarget("hedwig", AreaSearchResults(music = music)))
    }

    @Test
    fun `without an exact title music keeps its order of artist and album`() {
        val hits = AreaSearchResults(music = music, books = listOf(book(20, "Harry Potter and the Philosopher's Stone")))
        assertEquals(VoiceTarget.Artist(9), chooseVoiceTarget("Harry", hits))
        assertEquals(VoiceTarget.Album(5), chooseVoiceTarget("Harry", hits.copy(music = music.copy(artists = emptyList()))))
    }

    @Test
    fun `with music turned off partial spoken hits are used`() {
        val hits = AreaSearchResults(
            books = listOf(book(20, "Harry Potter and the Philosopher's Stone")),
            episodes = listOf(book(30, "Episode about Harry", BookKind.EPISODE)),
        )
        assertEquals(VoiceTarget.Spoken(20), chooseVoiceTarget("Harry", hits))
        assertEquals(VoiceTarget.Spoken(30), chooseVoiceTarget("Harry", hits.copy(books = emptyList())))
        assertEquals(VoiceTarget.Feed("f"), chooseVoiceTarget("Harry", hits.copy(feeds = listOf(feed("f", "Harry's Podcast")))))
    }

    @Test
    fun `the exact name of a playlist plays it, fixed or dynamic`() {
        val playlists = listOf("Hedwig" to MediaIds.smartPlaylist(4), "Road Trip" to MediaIds.playlist(2))
        val hits = AreaSearchResults(music = music)
        // Over a song of the same title: the user named the playlist that way.
        assertEquals(VoiceTarget.Playlist(MediaIds.smartPlaylist(4)), chooseVoiceTarget(" hedwig ", hits, playlists))
        assertEquals(VoiceTarget.Playlist(MediaIds.playlist(2)), chooseVoiceTarget("road trip", AreaSearchResults.EMPTY, playlists))
        // Only the whole name; an exact book title still comes first.
        assertEquals(VoiceTarget.None, chooseVoiceTarget("Road", AreaSearchResults.EMPTY, playlists))
        assertEquals(VoiceTarget.Spoken(20), chooseVoiceTarget("Hedwig", hits.copy(books = listOf(book(20, "Hedwig"))), playlists))
    }

    @Test
    fun `the exact name of a genre plays it instead of an artist or song that is only called similar`() {
        val hits = AreaSearchResults(
            music = SearchResults(
                songs = listOf(song(1, "Jazz")),
                albums = listOf(Album(5, "Jazz", "Queen", null, 13)),
                artists = listOf(Artist(9, "Jazzkantine", 3)),
                genres = listOf(Genre("Acid Jazz", 1, 8), Genre("Jazz", 4, 40)),
            ),
        )
        assertEquals(VoiceTarget.Genre("Jazz"), chooseVoiceTarget(" jazz ", hits))
        // A playlist of that name was named so by the user; part of a genre's name is no genre.
        assertEquals(
            VoiceTarget.Playlist(MediaIds.playlist(2)),
            chooseVoiceTarget("Jazz", hits, listOf("Jazz" to MediaIds.playlist(2))),
        )
        assertEquals(VoiceTarget.Artist(9), chooseVoiceTarget("Acid", hits))
    }

    @Test
    fun `a playlist without playable songs gives way to the other hits`() = runBlocking {
        val hits = AreaSearchResults(music = music)
        val playlists = listOf("John Williams" to MediaIds.smartPlaylist(4), "John Williams" to MediaIds.playlist(2))
        val playable = mutableMapOf(MediaIds.smartPlaylist(4) to emptyList<Song>(), MediaIds.playlist(2) to emptyList())
        val resolve: suspend (VoiceTarget) -> VoiceTarget = { target ->
            when (target) {
                is VoiceTarget.Playlist -> VoiceTarget.Songs(playable.getValue(target.folderId))
                is VoiceTarget.Artist -> VoiceTarget.Songs(listOf(song(7, "Star Wars")))
                else -> target
            }
        }
        // Both playlists of that name have nothing to play right now (e.g. over mobile data): the artist plays.
        assertEquals(VoiceTarget.Songs(listOf(song(7, "Star Wars"))), resolveVoiceTarget("john williams", hits, playlists, resolve))
        // The second one has songs: it still comes before the artist.
        playable[MediaIds.playlist(2)] = listOf(song(2, "Hedwig"))
        assertEquals(VoiceTarget.Songs(listOf(song(2, "Hedwig"))), resolveVoiceTarget("john williams", hits, playlists, resolve))
    }

    @Test
    fun `nothing found plays nothing`() {
        assertEquals(VoiceTarget.None, chooseVoiceTarget("xyz", AreaSearchResults.EMPTY))
    }
}

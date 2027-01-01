package de.kleinabersmart.earloft.navigation

import androidx.navigation3.runtime.NavKey
import de.kleinabersmart.earloft.core.model.BookKind
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.ui.layout.LayoutPage
import de.kleinabersmart.earloft.ui.settings.SettingsTopic
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import java.util.UUID

/*
 * Detail routes carry an instance ID: the same album can be in the Home stack and the
 * current tab stack at the same time (or twice in one stack), but needs its own UI state
 * and its own ViewModel for each.
 */

/** [coverOrigin]: the row of the tile it was opened from ([CoverKey]), whose cover the page's cover flies back into. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AlbumRoute(
    val albumId: Long,
    @EncodeDefault val instanceId: String = newInstanceId(),
    val coverOrigin: String? = null,
) : NavKey

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ArtistRoute(
    val artistId: Long,
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

/** The year review of the music statistics for [year]. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class MusicYearReviewRoute(
    val year: Int,
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class PlaylistRoute(
    val playlistId: Long,
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

/** A dynamic playlist (smart playlist). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SmartPlaylistRoute(
    val smartPlaylistId: Long,
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

/** Editor of a dynamic playlist; [smartPlaylistId] `null` creates a new one. */
@Serializable
data class SmartPlaylistEditorRoute(val smartPlaylistId: Long? = null) : NavKey

/** A book or an episode; [coverOrigin] as in [AlbumRoute]. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class BookRoute(
    val bookId: Long,
    @EncodeDefault val instanceId: String = newInstanceId(),
    val coverOrigin: String? = null,
) : NavKey

/** Detail page of a subscribed podcast; [coverOrigin] as in [AlbumRoute]. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class PodcastRoute(
    val feedId: String,
    @EncodeDefault val instanceId: String = newInstanceId(),
    val coverOrigin: String? = null,
) : NavKey

/** Info page of a podcast (description, feed address). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class PodcastInfoRoute(
    val feedId: String,
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

/**
 * Search in the current area (music, podcasts or books), opened via the magnifier in the header of Home and Library;
 * lives in the stack of the tab it came from.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SearchRoute(
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

/** Search within a podcast's episodes (title and summary). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class PodcastSearchRoute(
    val feedId: String,
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

/** Settings of a podcast. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class PodcastSettingsRoute(
    val feedId: String,
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

/** "Add podcast" page: feed address, OPML import and directory search (concept 12.10). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AddPodcastRoute(
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

/** Preview of a directory hit; title, author and image come from the directory until the feed is loaded. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class PodcastPreviewRoute(
    val feedUrl: String,
    val title: String,
    val author: String,
    val imageUrl: String?,
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

/** "ARD Sounds" page in *Books*: audiobook/radio play categories and search (`books_improvements.md` M9). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ArdSoundsRoute(
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

/** The books of an ARD Sounds show. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ArdShowRoute(
    val showId: String,
    val title: String,
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

/** Preview of a book from ARD Sounds; [key] is its ID there. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ArdBookRoute(
    val key: String,
    val title: String,
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

enum class BookGroupKind { SERIES, AUTHOR, NARRATOR, GENRE }

/** All books of a series, author, narrator or genre. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class BookGroupRoute(
    val kind: BookGroupKind,
    val name: String,
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

@Serializable
data object AddAudiobookshelfRoute : NavKey

@Serializable
data class EditAudiobookshelfRoute(val serverId: String) : NavKey

/** A WebDAV share with audiobooks: new ([serverId] `null`) or existing. */
@Serializable
data class WebDavBooksRoute(val serverId: String? = null) : NavKey

@Serializable
data object FavoritesRoute : NavKey

@Serializable
data object NowPlayingRoute : NavKey

/** The music queue; [overPlayer]: opened over the playback screen (full screen), otherwise from Home. */
@Serializable
data class QueueRoute(val overPlayer: Boolean) : NavKey

/** Edit the podcast queue ("Continue listening" row). */
@Serializable
data object PodcastQueueRoute : NavKey

/** Edit the book queue ("Continue listening" row). */
@Serializable
data object BookQueueRoute : NavKey

/** Search only within the podcast queue. */
@Serializable
data object PodcastQueueSearchRoute : NavKey

/** History of played episodes (from the podcasts' "Statistics" tab). */
@Serializable
data object PodcastHistoryRoute : NavKey

/** Transcript of an episode as its own page (from the episode page, concept 12.5 "Transcripts"). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class EpisodeTranscriptRoute(
    val bookId: Long,
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

/** The year review of the podcast statistics for [year] (from a year in the podcasts' "Statistics" tab). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class PodcastYearReviewRoute(
    val year: Int,
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

/** The year review of the audiobooks for [year] (from a year in the books' "Statistics" tab). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class BookYearReviewRoute(
    val year: Int,
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

/** The year review of [area] for [year] as a story over the whole screen (from Home or the review page). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class YearRecapRoute(
    val area: SpokenMode,
    val year: Int,
    @EncodeDefault val instanceId: String = newInstanceId(),
) : NavKey

/** Collected bookmarks of books and episodes (from the library header). */
@Serializable
data class BookmarksRoute(val kind: BookKind) : NavKey

@Serializable
data object SettingsRoute : NavKey

@Serializable
data object AddServerRoute : NavKey

/** [alreadySetUp]: opened instead of creating the same server a second time (review H23); the form says so. */
@Serializable
data class EditServerRoute(val sourceId: String, val alreadySetUp: Boolean = false) : NavKey

/** Settings → Music, Podcasts or Audiobooks: the overview of the area's subpages ([SettingsTopicRoute]). */
@Serializable
data class SettingsAreaRoute(val area: SpokenMode) : NavKey

/** A subpage of an area's settings, e.g. Music → Playback. */
@Serializable
data class SettingsTopicRoute(val area: SpokenMode, val topic: SettingsTopic) : NavKey

/** Settings → Podcasts → Sources → Archived subscriptions. */
@Serializable
data object ArchivedPodcastsRoute : NavKey

/** Podcasts or Audiobooks → Playback → Sleep timer, shared by both. */
@Serializable
data object SleepTimerSettingsRoute : NavKey

/** Search in the settings, from their overview. */
@Serializable
data object SettingsSearchRoute : NavKey

/** Settings → Appearance and sections. */
@Serializable
data object AppearanceSettingsRoute : NavKey

/** Settings → Sync and backup. */
@Serializable
data object SyncBackupSettingsRoute : NavKey

/** Order and visibility of the shelves on Home and the tabs of the library of [area]; [page] is shown first. */
@Serializable
data class CustomizeLayoutRoute(val area: SpokenMode, val page: LayoutPage) : NavKey

@Serializable
data object WatchSettingsRoute : NavKey

/** Settings → Sync and backup → Sync between devices. */
@Serializable
data object DeviceSyncRoute : NavKey

/** Sync between devices → Pair car (concept 18.4a); [link]: the car's code opened as `earloft://pair?…`, sent after asking. */
@Serializable
data class PairCarRoute(val link: String? = null) : NavKey

/** Settings → Notifications. */
@Serializable
data object NotificationSettingsRoute : NavKey

/** Connecting a gpodder or Nextcloud account; [reconnect]: entering a new password for the connected one. */
@Serializable
data class GpodderConnectRoute(val reconnect: Boolean = false) : NavKey

@Serializable
data object AboutRoute : NavKey

@Serializable
data object LicensesRoute : NavKey

@Serializable
data object PrivacyRoute : NavKey

/** Pages of the setup wizard (concept 15) in their order. */
enum class SetupPage { WELCOME, AREAS, MUSIC, PODCASTS, BOOKS, NOTIFICATIONS, WATCH, DESIGN, DONE }

/**
 * A page of the setup wizard. Each page is a separate entry in the stack: "Back" and the back gesture
 * thus lead to the previous page, and forms (server, subscription) open on top and return here.
 */
@Serializable
data class SetupRoute(val page: SetupPage) : NavKey

/** Screens on which the bottom bar and mini player are hidden. */
val NavKey.isFullScreenPlayer: Boolean
    get() = this == NowPlayingRoute || (this is QueueRoute && overPlayer)

private fun newInstanceId(): String = UUID.randomUUID().toString()

/**
 * [this] shows the same page as [other], whatever their instance IDs: opening it again on top of itself (a quick double tap,
 * "Go to artist" on that artist's page) would only stack a copy (review H30).
 */
fun NavKey.isSamePage(other: NavKey): Boolean = withoutInstance() == other.withoutInstance()

private fun NavKey.withoutInstance(): NavKey = when (this) {
    is AlbumRoute -> copy(instanceId = "", coverOrigin = null)
    is ArtistRoute -> copy(instanceId = "")
    is MusicYearReviewRoute -> copy(instanceId = "")
    is PodcastYearReviewRoute -> copy(instanceId = "")
    is BookYearReviewRoute -> copy(instanceId = "")
    is YearRecapRoute -> copy(instanceId = "")
    is EpisodeTranscriptRoute -> copy(instanceId = "")
    is PlaylistRoute -> copy(instanceId = "")
    is SmartPlaylistRoute -> copy(instanceId = "")
    is BookRoute -> copy(instanceId = "", coverOrigin = null)
    is PodcastRoute -> copy(instanceId = "", coverOrigin = null)
    is PodcastInfoRoute -> copy(instanceId = "")
    is SearchRoute -> copy(instanceId = "")
    is PodcastSearchRoute -> copy(instanceId = "")
    is PodcastSettingsRoute -> copy(instanceId = "")
    is AddPodcastRoute -> copy(instanceId = "")
    is PodcastPreviewRoute -> copy(instanceId = "")
    is ArdSoundsRoute -> copy(instanceId = "")
    is ArdShowRoute -> copy(instanceId = "")
    is ArdBookRoute -> copy(instanceId = "")
    is BookGroupRoute -> copy(instanceId = "")
    else -> this
}

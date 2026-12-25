package de.kleinabersmart.earloft.core.playback

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import de.kleinabersmart.earloft.core.model.SpokenMode

/** A fixed folder of the browse tree: a root tab or a subfolder of an area. */
internal data class BrowseFolder(
    val mediaId: String,
    @param:StringRes val title: Int,
    val mediaType: Int,
    /** Content as a grid (cover folders). */
    val gridChildren: Boolean = false,
    /**
     * White symbol: Android Auto shows it on the tab (and next to the folder in lists); monochrome white icons are what the car
     * documentation asks for, the system tints them itself.
     */
    @param:DrawableRes val icon: Int? = null,
) {
    fun toMediaItem(context: Context): MediaItem =
        folderMediaItem(mediaId, context.getString(title), mediaType, gridChildren, artworkUri = icon?.let { drawableUri(context, it) })
}

/**
 * `android.resource://<package>/drawable/<name>`: the form Android Auto loads from another process (car media artwork). The package
 * is the app's, into which the library's resources are merged.
 */
internal fun drawableUri(context: Context, @DrawableRes id: Int): Uri {
    val resources = context.resources
    return Uri.Builder()
        .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
        .authority(resources.getResourcePackageName(id))
        .appendPath(resources.getResourceTypeName(id))
        .appendPath(resources.getResourceEntryName(id))
        .build()
}

/**
 * Android Auto's tabs (at most four) for the enabled [areas]: with several, "Recent" plus one tab per
 * area; with a single area its folders themselves, so no level is wasted (music only: as before).
 */
internal fun rootFolders(areas: List<SpokenMode>): List<BrowseFolder> {
    if (areas.size > 1) {
        return listOf(
            BrowseFolder(MediaIds.HOME, R.string.browse_recent, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, icon = R.drawable.ic_browse_recent),
        ) + areas.map(::areaFolder)
    }
    return when (areas.singleOrNull() ?: SpokenMode.MUSIC) {
        SpokenMode.MUSIC -> listOf(
            MUSIC_RECENT,
            BrowseFolder(MediaIds.LIBRARY, R.string.library, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, icon = R.drawable.ic_browse_library),
            MUSIC_PLAYLISTS,
            MUSIC_FAVORITES,
        )
        SpokenMode.PODCASTS -> podcastFolders()
        // "Library" holds all books and the downloaded ones: a fifth tab isn't possible.
        SpokenMode.BOOKS -> listOf(
            BOOKS_CONTINUE,
            BrowseFolder(MediaIds.BOOKS_LIBRARY, R.string.library, MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS, icon = R.drawable.ic_browse_library),
            BOOK_AUTHORS,
            BOOK_SERIES,
        )
    }
}

/** The books-only "Library" tab ([MediaIds.BOOKS_LIBRARY]). */
internal fun bookLibraryFolders(): List<BrowseFolder> = listOf(BOOKS_ALL, BOOKS_DOWNLOADED)

/** Music's "Downloaded" and "Music sources", in the area's tab or, with music alone, in "Library". */
internal fun musicExtraFolders(): List<BrowseFolder> = listOf(MUSIC_DOWNLOADED, MUSIC_SOURCES)

/** An area's tab when several are enabled. */
internal fun areaFolder(area: SpokenMode): BrowseFolder = when (area) {
    SpokenMode.MUSIC -> BrowseFolder(MediaIds.MUSIC, R.string.area_music, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, icon = R.drawable.ic_browse_music)
    SpokenMode.PODCASTS ->
        BrowseFolder(MediaIds.PODCASTS, R.string.area_podcasts, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS, icon = R.drawable.ic_browse_podcasts)
    SpokenMode.BOOKS -> BrowseFolder(MediaIds.BOOKS, R.string.area_books, MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS, icon = R.drawable.ic_browse_books)
}

/** The folders in an area's tab ([areaFolder]). */
internal fun areaChildren(area: SpokenMode): List<BrowseFolder> = when (area) {
    SpokenMode.MUSIC -> listOf(
        MUSIC_RECENT,
        MUSIC_FAVORITES,
        MUSIC_PLAYLISTS,
        BrowseFolder(MediaIds.ALBUMS, R.string.albums, MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS, gridChildren = true, icon = R.drawable.ic_browse_library),
        BrowseFolder(MediaIds.ARTISTS, R.string.artists, MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS, icon = R.drawable.ic_browse_authors),
        BrowseFolder(MediaIds.GENRES, R.string.genres, MediaMetadata.MEDIA_TYPE_FOLDER_GENRES, icon = R.drawable.ic_browse_genres),
    ) + musicExtraFolders()
    SpokenMode.PODCASTS -> podcastFolders()
    SpokenMode.BOOKS -> listOf(
        BOOKS_CONTINUE,
        BrowseFolder(
            MediaIds.BOOKS_RECENT, R.string.recently_added, MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS, gridChildren = true,
            icon = R.drawable.ic_browse_new,
        ),
        BOOKS_ALL,
        BOOKS_DOWNLOADED,
        BOOK_AUTHORS,
        BOOK_SERIES,
    )
}

/** The tab or folder behind [mediaId] ([MediaIds.MUSIC] etc.); `null` for other IDs. */
internal fun areaOfTab(mediaId: String): SpokenMode? = SpokenMode.entries.firstOrNull { areaFolder(it).mediaId == mediaId }

private fun podcastFolders() = listOf(
    BrowseFolder(
        MediaIds.EPISODES_CONTINUE, R.string.continue_listening, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS, icon = R.drawable.ic_browse_continue,
    ),
    BrowseFolder(MediaIds.EPISODES_NEW, R.string.new_episodes, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS, icon = R.drawable.ic_browse_new),
    BrowseFolder(
        MediaIds.FEEDS, R.string.subscriptions, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS, gridChildren = true,
        icon = R.drawable.ic_browse_podcasts,
    ),
    BrowseFolder(
        MediaIds.EPISODES_DOWNLOADED, R.string.downloaded, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS, icon = R.drawable.ic_browse_downloaded,
    ),
)

private val MUSIC_RECENT = BrowseFolder(
    MediaIds.RECENT, R.string.recently_played, MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS, gridChildren = true, icon = R.drawable.ic_browse_recent,
)
private val MUSIC_PLAYLISTS =
    BrowseFolder(MediaIds.PLAYLISTS, R.string.playlists, MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, icon = R.drawable.ic_browse_playlists)
private val MUSIC_FAVORITES =
    BrowseFolder(MediaIds.FAVORITES, R.string.favorites, MediaMetadata.MEDIA_TYPE_PLAYLIST, icon = R.drawable.ic_browse_favorites)

private val BOOKS_CONTINUE = BrowseFolder(
    MediaIds.BOOKS_CONTINUE, R.string.continue_listening, MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS, gridChildren = true,
    icon = R.drawable.ic_browse_continue,
)
private val MUSIC_DOWNLOADED = BrowseFolder(
    MediaIds.DOWNLOADED, R.string.downloaded, MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS, gridChildren = true, icon = R.drawable.ic_browse_downloaded,
)
private val MUSIC_SOURCES =
    BrowseFolder(MediaIds.SOURCES, R.string.music_sources, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, icon = R.drawable.ic_browse_sources)

private val BOOKS_ALL = BrowseFolder(
    MediaIds.BOOKS_ALL, R.string.all_books, MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS, gridChildren = true, icon = R.drawable.ic_browse_library,
)
private val BOOKS_DOWNLOADED = BrowseFolder(
    MediaIds.BOOKS_DOWNLOADED, R.string.downloaded, MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS, gridChildren = true,
    icon = R.drawable.ic_browse_downloaded,
)
private val BOOK_AUTHORS =
    BrowseFolder(MediaIds.AUTHORS, R.string.authors, MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS, icon = R.drawable.ic_browse_authors)
private val BOOK_SERIES =
    BrowseFolder(MediaIds.SERIES, R.string.series, MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS, icon = R.drawable.ic_browse_series)

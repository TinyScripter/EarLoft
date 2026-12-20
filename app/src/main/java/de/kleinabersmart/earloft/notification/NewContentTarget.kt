package de.kleinabersmart.earloft.notification

import android.content.Intent
import android.os.Bundle
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.safeBundleExtra

/**
 * Where tapping a new-content notification leads: Home in area [mode]; if it concerns exactly one album,
 * podcast or book, its page on top right away; for several new books of a subscribed ARD Sounds show
 * ([ardShowId], [ardShowTitle]) that show's page. The widgets of one item ([de.kleinabersmart.earloft.widget.ItemWidget]) open its
 * page the same way: a subscription, which is synced as well ([refreshFeed]), an artist ([artistId]) or an author ([authorName]).
 * The queue widget ([de.kleinabersmart.earloft.widget.QueueWidget]) opens the podcast queue ([podcastQueue]).
 */
data class NewContentTarget(
    val mode: SpokenMode,
    val albumId: Long? = null,
    val feedId: String? = null,
    val bookId: Long? = null,
    val ardShowId: String? = null,
    val ardShowTitle: String? = null,
    /** Sync the subscription [feedId] right away, as with pull-to-refresh on its page. */
    val refreshFeed: Boolean = false,
    val artistId: Long? = null,
    val authorName: String? = null,
    val podcastQueue: Boolean = false,
) {
    fun toBundle(): Bundle = Bundle().apply {
        putString(KEY_MODE, mode.name)
        albumId?.let { putLong(KEY_ALBUM, it) }
        feedId?.let { putString(KEY_FEED, it) }
        bookId?.let { putLong(KEY_BOOK, it) }
        ardShowId?.let { putString(KEY_ARD_SHOW, it) }
        ardShowTitle?.let { putString(KEY_ARD_SHOW_TITLE, it) }
        if (refreshFeed) putBoolean(KEY_REFRESH_FEED, true)
        artistId?.let { putLong(KEY_ARTIST, it) }
        authorName?.let { putString(KEY_AUTHOR, it) }
        if (podcastQueue) putBoolean(KEY_PODCAST_QUEUE, true)
    }

    companion object {
        const val ACTION_OPEN = "de.kleinabersmart.earloft.OPEN_NEW_CONTENT"
        private const val EXTRA_TARGET = "de.kleinabersmart.earloft.NEW_CONTENT_TARGET"
        private const val KEY_MODE = "mode"
        private const val KEY_ALBUM = "albumId"
        private const val KEY_FEED = "feedId"
        private const val KEY_BOOK = "bookId"
        private const val KEY_ARD_SHOW = "ardShowId"
        private const val KEY_ARD_SHOW_TITLE = "ardShowTitle"
        private const val KEY_REFRESH_FEED = "refreshFeed"
        private const val KEY_ARTIST = "artistId"
        private const val KEY_AUTHOR = "authorName"
        private const val KEY_PODCAST_QUEUE = "podcastQueue"

        fun Intent.putNewContentTarget(target: NewContentTarget): Intent = putExtra(EXTRA_TARGET, target.toBundle())

        fun from(intent: Intent?): NewContentTarget? =
            // A foreign app could send this action with an unknown parcelable inside (review4 T33). From API 33 on, such a value stays
            // packed, and the typed reads in `from(bundle)` don't unpack it: they see no string or number and give `null`.
            if (intent?.action == ACTION_OPEN) from(intent.safeBundleExtra(EXTRA_TARGET)) else null

        fun from(bundle: Bundle?): NewContentTarget? {
            if (bundle == null) return null
            val mode = bundle.getString(KEY_MODE)?.let { name -> SpokenMode.entries.firstOrNull { it.name == name } } ?: return null
            return NewContentTarget(
                mode = mode,
                albumId = if (bundle.containsKey(KEY_ALBUM)) bundle.getLong(KEY_ALBUM) else null,
                feedId = bundle.getString(KEY_FEED),
                bookId = if (bundle.containsKey(KEY_BOOK)) bundle.getLong(KEY_BOOK) else null,
                ardShowId = bundle.getString(KEY_ARD_SHOW),
                ardShowTitle = bundle.getString(KEY_ARD_SHOW_TITLE),
                refreshFeed = bundle.getBoolean(KEY_REFRESH_FEED),
                artistId = if (bundle.containsKey(KEY_ARTIST)) bundle.getLong(KEY_ARTIST) else null,
                authorName = bundle.getString(KEY_AUTHOR),
                podcastQueue = bundle.getBoolean(KEY_PODCAST_QUEUE),
            )
        }
    }
}

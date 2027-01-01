package de.kleinabersmart.earloft.ui.settings

import android.os.Build
import androidx.annotation.StringRes
import androidx.navigation3.runtime.NavKey
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.network.podcast.directory.PodcastDirectory
import de.kleinabersmart.earloft.core.ui.settings.areaSummary
import de.kleinabersmart.earloft.core.ui.settings.areaTitle
import de.kleinabersmart.earloft.navigation.AboutRoute
import de.kleinabersmart.earloft.navigation.AppearanceSettingsRoute
import de.kleinabersmart.earloft.navigation.DeviceSyncRoute
import de.kleinabersmart.earloft.navigation.DownloadsRoute
import de.kleinabersmart.earloft.navigation.LicensesRoute
import de.kleinabersmart.earloft.navigation.NotificationSettingsRoute
import de.kleinabersmart.earloft.navigation.PrivacyRoute
import de.kleinabersmart.earloft.navigation.SettingsAreaRoute
import de.kleinabersmart.earloft.navigation.SettingsRoute
import de.kleinabersmart.earloft.navigation.SettingsTopicRoute
import de.kleinabersmart.earloft.navigation.SleepTimerSettingsRoute
import de.kleinabersmart.earloft.navigation.SyncBackupSettingsRoute
import de.kleinabersmart.earloft.navigation.WatchSettingsRoute
import de.kleinabersmart.earloft.ui.spoken.label
import de.kleinabersmart.earloft.ui.spoken.summary
import java.text.Normalizer
import java.util.Locale
import de.kleinabersmart.earloft.core.ui.R as UiR

/**
 * A setting the search finds: its [title] and [summary] as on its page, the [path] to it, the [route] of the page and the [key] of
 * its row there (`null`: the page itself, or a page without rows to jump to). [words] are further texts it is found by, such as the
 * options of its choice; they aren't shown. With a [link] the hit opens that address in the browser instead of a page.
 */
data class SettingsEntry(
    @param:StringRes val title: Int,
    @param:StringRes val summary: Int?,
    val path: List<Int>,
    val route: NavKey,
    val key: String?,
    val words: List<Int> = emptyList(),
    @param:StringRes val link: Int? = null,
)

/** What decides which settings exist on this device at the moment. */
data class SettingsAvailability(
    val state: SettingsUiState,
    val mobileData: Boolean,
    val watch: Boolean,
    val sdk: Int = Build.VERSION.SDK_INT,
)

/** Every setting that has a row at the moment, in the order of the pages. A new row belongs in here too (`SettingsSearchTest`). */
fun settingsEntries(available: SettingsAvailability): List<SettingsEntry> = buildList {
    val state = available.state
    val mobile = available.mobileData
    if (SpokenMode.MUSIC in state.areas) music(mobile)
    if (SpokenMode.PODCASTS in state.areas) podcasts(state, mobile)
    if (SpokenMode.BOOKS in state.areas) books(state, mobile)
    if (SpokenMode.PODCASTS in state.areas || SpokenMode.BOOKS in state.areas) {
        // One page for both; the path names the first area that is switched on.
        val area = if (SpokenMode.PODCASTS in state.areas) SpokenMode.PODCASTS else SpokenMode.BOOKS
        page(listOf(areaTitle(area), SettingsTopic.PLAYBACK.title, R.string.sleep_timer_title), SleepTimerSettingsRoute) {
            entry("auto-sleep", R.string.settings_auto_sleep, R.string.settings_auto_sleep_summary)
            entry("sleep-shake", R.string.settings_sleep_shake, R.string.settings_sleep_shake_summary)
        }
    }
    if (available.watch) {
        page(listOf(R.string.settings_watch), WatchSettingsRoute) {
            entry(null, R.string.watch_quality)
            entry(null, R.string.watch_storage_limit)
            entry(null, R.string.watch_require_charging, R.string.watch_require_charging_summary)
            entry(null, R.string.watch_clear, R.string.watch_clear_text)
        }
    }
    app(available)
}

private fun MutableList<SettingsEntry>.music(mobile: Boolean) {
    topic(SpokenMode.MUSIC, SettingsTopic.SOURCES, mobile) {
        entry("add", UiR.string.settings_add_server, UiR.string.settings_area_music_summary)
        entry("local-media", R.string.settings_local_media, R.string.settings_local_media_summary)
        entry("sync-interval", R.string.settings_music_sync_interval)
        entry("refresh-music", R.string.settings_refresh_music)
        entry("artist-images", R.string.settings_artist_images, R.string.settings_artist_images_summary)
        entry("album-covers", R.string.settings_album_covers, R.string.settings_album_covers_summary)
        entry("online-lyrics", R.string.settings_online_lyrics, R.string.settings_online_lyrics_summary)
    }
    topic(SpokenMode.MUSIC, SettingsTopic.PLAYBACK, mobile) {
        entry("replay-gain", R.string.settings_replay_gain)
        entry("pre-amp", R.string.settings_pre_amp, R.string.settings_pre_amp_summary)
        entry("endless-mix", R.string.settings_endless_mix, R.string.settings_endless_mix_summary)
        entry("smart-shuffle", R.string.settings_smart_shuffle, R.string.settings_smart_shuffle_summary)
        entry("scrobble", R.string.settings_scrobble, R.string.settings_scrobble_summary)
    }
    topic(SpokenMode.MUSIC, SettingsTopic.APPEARANCE, mobile) {
        entry("customize", R.string.customize_title, R.string.customize_summary)
        entry("seek-bar", R.string.settings_seek_bar, R.string.settings_seek_bar_description)
        entry("mini-player-lyrics", R.string.settings_mini_player_lyrics, R.string.settings_mini_player_lyrics_summary)
        entry("recap", R.string.settings_recap, R.string.settings_recap_summary)
    }
    topic(SpokenMode.MUSIC, SettingsTopic.DOWNLOADS, mobile) {
        if (mobile) {
            entry("music-mobile", R.string.settings_music_mobile, R.string.settings_music_mobile_summary)
            entry("mobile-quality", UiR.string.settings_mobile_stream_quality)
            entry("smart-playlists-mobile", R.string.settings_smart_playlists_mobile, R.string.settings_smart_playlists_mobile_summary)
        }
        entry("auto-favorites", R.string.settings_auto_download_favorites, R.string.settings_auto_download_favorites_summary)
        entry("auto-favorite-artists", R.string.settings_auto_download_favorite_artists, R.string.settings_auto_download_favorite_artists_summary)
        entry("auto-newest-albums", R.string.settings_auto_download_newest_albums, R.string.settings_auto_download_newest_albums_summary)
        entry("auto-most-played-albums", R.string.settings_auto_download_most_played_albums, R.string.settings_auto_download_most_played_albums_summary)
        entry("music-limit", R.string.settings_music_limit, R.string.settings_music_limit_summary)
    }
}

private fun MutableList<SettingsEntry>.podcasts(state: SettingsUiState, mobile: Boolean) {
    topic(SpokenMode.PODCASTS, SettingsTopic.SOURCES, mobile) {
        entry("podcast-add", R.string.podcast_add, R.string.settings_podcast_add_summary)
        if (state.archivedPodcasts.isNotEmpty()) entry("archived", R.string.settings_section_archived)
        entry("podcast-refresh", R.string.settings_podcast_refresh)
        entry("refresh-podcasts", R.string.settings_refresh_podcasts)
        state.podcastDirectories.forEach { directory ->
            entry("directory-${directory.name}", directory.label, directory.summary)
            if (directory == PodcastDirectory.APPLE && directory in state.enabledPodcastDirectories) {
                entry("apple-country", R.string.settings_directory_apple_country)
            }
        }
        entry("local-podcasts", R.string.settings_local_podcasts, R.string.settings_local_podcasts_summary)
    }
    topic(SpokenMode.PODCASTS, SettingsTopic.PLAYBACK, mobile) {
        effects("podcast-effects")
        entry("podcast-auto-play-next", R.string.settings_podcast_auto_play_next, R.string.settings_podcast_auto_play_next_summary)
        skipAndResume("podcast-seek", "podcast-resume")
    }
    topic(SpokenMode.PODCASTS, SettingsTopic.APPEARANCE, mobile) {
        entry("customize", R.string.customize_title, R.string.customize_summary)
        entry("podcast-swipe", R.string.settings_podcast_swipe, R.string.settings_podcast_swipe_summary)
        entry("recap", R.string.settings_recap, R.string.settings_recap_summary)
    }
    topic(SpokenMode.PODCASTS, SettingsTopic.DOWNLOADS, mobile) {
        if (mobile) {
            entry("podcast-mobile", R.string.settings_podcast_mobile, R.string.settings_podcast_mobile_summary)
            entry("ask-mobile-stream", R.string.settings_ask_mobile_stream, R.string.settings_ask_mobile_stream_summary)
        }
        entry("podcast-auto-new", R.string.settings_podcast_auto_new, R.string.settings_podcast_auto_new_summary)
        entry("podcast-auto-count", R.string.settings_podcast_auto_count)
        entry("podcast-delete-heard", R.string.settings_podcast_delete_heard)
        entry("podcast-episode-limit", R.string.settings_podcast_episode_limit, R.string.settings_podcast_episode_limit_summary)
    }
    topic(SpokenMode.PODCASTS, SettingsTopic.DATA, mobile) {
        entry("opml-import", R.string.settings_opml_import, R.string.settings_opml_import_summary)
        entry("opml-export", R.string.settings_opml_export, R.string.settings_opml_export_summary)
        entry("rss-bridge", R.string.settings_rss_bridge, R.string.settings_rss_bridge_message)
        entry("db-import", R.string.settings_db_import, R.string.settings_db_import_summary)
        entry("db-export", R.string.settings_db_export, R.string.settings_db_export_summary)
        entry("stats-reset", R.string.settings_stats_reset, R.string.settings_stats_reset_summary)
    }
}

private fun MutableList<SettingsEntry>.books(state: SettingsUiState, mobile: Boolean) {
    topic(SpokenMode.BOOKS, SettingsTopic.SOURCES, mobile) {
        entry("abs-add", UiR.string.spoken_abs_add)
        entry("webdav-add", UiR.string.webdav_books_add)
        entry("local-books", R.string.settings_local_books, R.string.settings_local_books_summary)
        if (state.useLocalBooks) entry("local-books-folder", R.string.settings_local_books_folder, R.string.settings_local_books_folder_summary)
        entry("ard-sounds-books", R.string.directory_ard_sounds, R.string.settings_ard_sounds_books_summary)
        entry("refresh-audiobooks", R.string.settings_refresh_audiobooks)
        entry("author-images", R.string.settings_author_images, R.string.settings_author_images_summary)
    }
    topic(SpokenMode.BOOKS, SettingsTopic.PLAYBACK, mobile) {
        effects("book-effects")
        skipAndResume("book-seek", "book-resume")
        entry("book-buttons", R.string.settings_book_buttons, R.string.settings_book_buttons_summary)
        entry("chapter-restart", R.string.settings_chapter_restart, R.string.settings_chapter_restart_summary)
    }
    topic(SpokenMode.BOOKS, SettingsTopic.APPEARANCE, mobile) {
        entry("customize", R.string.customize_title, R.string.customize_summary)
        entry("recap", R.string.settings_recap, R.string.settings_recap_summary)
    }
    topic(SpokenMode.BOOKS, SettingsTopic.DOWNLOADS, mobile) {
        if (mobile) {
            entry("book-mobile", R.string.settings_book_mobile, R.string.settings_book_mobile_summary)
            entry("ask-mobile-stream", R.string.settings_ask_mobile_stream, R.string.settings_ask_mobile_stream_summary)
        }
        entry("book-auto-started", R.string.settings_book_auto_started, R.string.settings_book_auto_started_summary)
        entry("book-auto-next", R.string.settings_book_auto_next, R.string.settings_book_auto_next_summary)
        if (state.ardSoundsBooks) entry("book-load-expiring", R.string.settings_book_load_expiring, R.string.settings_book_load_expiring_summary)
        entry("book-delete-finished", R.string.settings_book_delete_finished)
        entry("book-limit", R.string.settings_book_limit, R.string.settings_book_limit_summary)
    }
    page(listOf(areaTitle(SpokenMode.BOOKS)), SettingsAreaRoute(SpokenMode.BOOKS)) {
        entry("stats-reset", R.string.settings_book_stats_reset, R.string.settings_book_stats_reset_summary)
    }
}

private fun MutableList<SettingsEntry>.app(available: SettingsAvailability) {
    page(listOf(R.string.settings_appearance_sections), AppearanceSettingsRoute) {
        entry("theme", R.string.settings_theme, words = listOf(R.string.theme_light, R.string.theme_dark, R.string.settings_search_theme))
        if (available.sdk >= Build.VERSION_CODES.TIRAMISU) {
            entry("language", R.string.settings_language, R.string.settings_language_summary, listOf(R.string.settings_search_language))
        }
        // Material You only exists from Android 12 on.
        if (available.sdk >= Build.VERSION_CODES.S) entry("system-colors", R.string.settings_system_colors, R.string.settings_system_colors_summary)
        entry("player-cover-colors", R.string.settings_player_cover_colors, R.string.settings_player_cover_colors_summary)
        entry("always-nav", R.string.settings_always_navigation_bar, R.string.settings_always_navigation_bar_summary)
        entry("hide-mini-player", R.string.settings_hide_mini_player_on_scroll, R.string.settings_hide_mini_player_on_scroll_summary)
        entry("holiday-logos", R.string.settings_holiday_logos, R.string.settings_holiday_logos_summary)
        entry(areaRowKey(SpokenMode.entries.first()), UiR.string.settings_section_areas, UiR.string.settings_areas_hint)
        // By their names, also while they are switched off: that is where they come back.
        SpokenMode.entries.forEach { entry(areaRowKey(it), areaTitle(it), areaSummary(it)) }
    }
    page(emptyList(), DownloadsRoute) { entry(null, R.string.settings_storage_downloads, R.string.settings_downloads_summary) }
    page(emptyList(), NotificationSettingsRoute) { entry(null, R.string.settings_notifications, R.string.settings_notifications_summary) }
    page(listOf(R.string.settings_sync_backup), DeviceSyncRoute) {
        entry(null, UiR.string.settings_device_sync, UiR.string.settings_device_sync_summary)
    }
    page(listOf(R.string.settings_sync_backup), SyncBackupSettingsRoute) {
        entry("refresh-all", R.string.settings_refresh_all)
        entry("backup-export", R.string.settings_backup_export, R.string.settings_backup_export_summary, listOf(R.string.settings_search_backup))
        entry("backup-import", R.string.settings_backup_import, R.string.settings_backup_import_summary, listOf(R.string.settings_search_backup))
    }
    page(emptyList(), SettingsRoute) {
        entry(null, R.string.settings_help, R.string.settings_help_summary, listOf(R.string.settings_search_help), link = R.string.about_help_url)
    }
    page(listOf(R.string.settings_about), AboutRoute) {
        entry(null, R.string.settings_setup_again, R.string.settings_setup_again_summary)
    }
    page(listOf(R.string.settings_about), LicensesRoute) { entry(null, R.string.settings_licenses) }
    page(listOf(R.string.settings_about), PrivacyRoute) { entry(null, R.string.privacy_title) }
}

/** Adds the entries of one page. */
private class PageEntries(private val path: List<Int>, private val route: NavKey, private val entries: MutableList<SettingsEntry>) {
    fun entry(
        key: String?,
        @StringRes title: Int,
        @StringRes summary: Int? = null,
        words: List<Int> = emptyList(),
        @StringRes link: Int? = null,
    ) {
        entries += SettingsEntry(title, summary, path, route, key, words, link)
    }

    /** Speed, silence and volume share one row of the page. */
    fun effects(key: String) {
        entry(key, R.string.playback_default_speed)
        entry(key, R.string.playback_skip_silence, R.string.playback_skip_silence_summary)
        entry(key, R.string.playback_volume_boost)
    }

    fun skipAndResume(seekKey: String, resumeKey: String) {
        entry(seekKey, R.string.settings_seek_back)
        entry(seekKey, R.string.settings_seek_forward)
        entry(resumeKey, R.string.settings_resume_after)
        entry(resumeKey, R.string.settings_resume_rewind)
    }
}

private fun MutableList<SettingsEntry>.page(path: List<Int>, route: NavKey, build: PageEntries.() -> Unit) =
    PageEntries(path, route, this).build()

private fun MutableList<SettingsEntry>.topic(area: SpokenMode, topic: SettingsTopic, mobile: Boolean, build: PageEntries.() -> Unit) =
    page(listOf(areaTitle(area), topic.titleFor(mobile)), SettingsTopicRoute(area, topic), build)

/** An [entry] with its texts in the language of the app. */
data class SettingsSearchItem(
    val entry: SettingsEntry,
    val title: String,
    val summary: String?,
    val path: String,
    val words: String = "",
) {
    private val foldedTitle = title.foldedForSearch()
    private val foldedAll = listOfNotNull(title, path, summary, words).joinToString(" ").foldedForSearch()

    /** 0 = the title starts with the search, 1 = the title has all words, 2 = all texts together; `null` = no hit. */
    fun rank(query: String): Int? {
        val folded = query.foldedForSearch()
        val words = folded.split(' ').filter { it.isNotEmpty() }
        return when {
            words.isEmpty() -> null
            foldedTitle.startsWith(folded) -> 0
            words.all { it in foldedTitle } -> 1
            words.all { it in foldedAll } -> 2
            else -> null
        }
    }
}

/** The hits for [query], those in the title first, otherwise in the order of the pages. */
fun List<SettingsSearchItem>.search(query: String): List<SettingsSearchItem> =
    mapNotNull { item -> item.rank(query)?.let { it to item } }.sortedBy { it.first }.map { it.second }

private val MARKS = Regex("\\p{Mn}+")
private val GAPS = Regex("[^\\p{L}\\p{N}]+")

/** Without case, accents, punctuation and the soft hyphens some texts carry. */
private fun String.foldedForSearch(): String =
    Normalizer.normalize(replace("\u00AD", ""), Normalizer.Form.NFD)
        .replace(MARKS, "")
        .lowercase(Locale.ROOT)
        .replace("ß", "ss")
        .replace(GAPS, " ")
        .trim()

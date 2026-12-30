package de.kleinabersmart.earloft.wear.sync

import de.kleinabersmart.earloft.core.data.spoken.SeekSteps
import de.kleinabersmart.earloft.core.data.spoken.SpokenSettings
import de.kleinabersmart.earloft.core.wearsync.WearSettingsDto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Takes over the phone's skip intervals from [settings]; playback service, player and tile read them from [SpokenSettings].
 * [onChanged] runs only if they differ from the stored ones, so not every time the process starts.
 */
internal suspend fun SpokenSettings.followPhoneSeekSteps(settings: Flow<WearSettingsDto>, onChanged: () -> Unit) {
    settings.map {
        SeekSteps(it.bookSeekBackSeconds, it.bookSeekForwardSeconds) to
            SeekSteps(it.podcastSeekBackSeconds, it.podcastSeekForwardSeconds)
    }.distinctUntilChanged().collect { (book, podcast) ->
        if (book == bookSeek.first() && podcast == podcastSeek.first()) return@collect
        setBookSeek(book)
        setPodcastSeek(podcast)
        onChanged()
    }
}

package de.kleinabersmart.earloft.ui.recap

import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.stats.BookYearReviews
import de.kleinabersmart.earloft.core.data.stats.MusicStatsRepository
import de.kleinabersmart.earloft.core.data.stats.StatsRepository
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.AlbumEntity
import de.kleinabersmart.earloft.core.database.entity.PlayEventEntity
import de.kleinabersmart.earloft.core.database.entity.SongEntity
import de.kleinabersmart.earloft.core.database.entity.SongSourceEntity
import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.model.SourceType
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.testing.awaitReal
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

/** The card of the year review on Home: back on Home it is there from the first draw. */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class RecapCardViewModelTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject lateinit var settings: YearRecapSettings
    @Inject lateinit var music: MusicStatsRepository
    @Inject lateinit var podcasts: StatsRepository
    @Inject lateinit var books: BookYearReviews
    @Inject lateinit var db: EarLoftDatabase

    private val viewModel by lazy { RecapCardViewModel(settings, music, podcasts, books) }

    @Before
    fun setUp() {
        hilt.inject()
    }

    @Test
    fun `the last card is known without waiting, until it is hidden`() = runTest {
        playTwoHours()
        assertNull(viewModel.lastCard(SpokenMode.MUSIC, YEAR))

        val card = awaitReal { viewModel.card(SpokenMode.MUSIC, YEAR).first { it != null } }
        assertEquals(card, viewModel.lastCard(SpokenMode.MUSIC, YEAR))
        assertNull(viewModel.lastCard(SpokenMode.PODCASTS, YEAR))

        settings.hideOnce(SpokenMode.MUSIC, YEAR)
        awaitReal { viewModel.card(SpokenMode.MUSIC, YEAR).first { it == null } }
        assertNull(viewModel.lastCard(SpokenMode.MUSIC, YEAR))
    }

    private suspend fun playTwoHours() {
        db.sourceDao().upsert(SourceEntity(sourceId = "local", type = SourceType.LOCAL, name = "Device"))
        val library = db.mergeDao()
        val album = library.insertAlbum(AlbumEntity(title = "A", sortTitle = "A", normTitle = "a", albumArtistDisplay = "Artist", normAlbumArtist = "artist"))
        val song = library.insertSong(
            SongEntity(albumId = album, title = "S", normTitle = "s", artistDisplay = "Artist", trackNumber = 1, durationMs = 200_000, dateAdded = 0),
        )
        library.insertSongSource(SongSourceEntity(uid = "local:1", songId = song, sourceId = "local", remoteId = "1", seenInGeneration = 1))
        val playedAt = LocalDate.of(YEAR, 6, 1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        db.playbackDao().insertPlayEventIfSongExists(PlayEventEntity(songId = song, playedAt = playedAt, listenedMs = 2 * 3_600_000L))
    }

    private companion object {
        const val YEAR = 2026
    }
}

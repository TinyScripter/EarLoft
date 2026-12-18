package de.kleinabersmart.earloft.automotive

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import de.kleinabersmart.earloft.core.data.backup.UserDataBackup
import de.kleinabersmart.earloft.core.data.devicesync.DeviceSync
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.podcast.FeedCredentials
import de.kleinabersmart.earloft.core.data.podcast.PodcastRefresher
import de.kleinabersmart.earloft.core.data.source.ServerAddressWatcher
import de.kleinabersmart.earloft.core.data.spoken.SpokenRefresher
import de.kleinabersmart.earloft.core.data.sync.LibraryRefresher
import de.kleinabersmart.earloft.core.data.sync.SyncQueueStarter
import de.kleinabersmart.earloft.core.download.AutoDownloads
import de.kleinabersmart.earloft.core.download.BookDownloads
import de.kleinabersmart.earloft.core.download.DownloadRepository
import de.kleinabersmart.earloft.core.download.EpisodeDownloads
import de.kleinabersmart.earloft.core.download.SharedLimitDownloads
import de.kleinabersmart.earloft.core.network.ApiCachePurge
import de.kleinabersmart.earloft.core.playback.QueuePersistence
import de.kleinabersmart.earloft.core.playback.TrialPodcastCleaner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The car app (concept 18). Starts the same background parts as the phone app, without what only the phone has: the watch,
 * the widget, Cast and the image loader of the phone UI (the car loads covers through the CoverProvider).
 */
@HiltAndroidApp
class AutomotiveApplication : Application() {

    @Inject lateinit var userDataBackup: UserDataBackup
    @Inject lateinit var feedCredentials: FeedCredentials
    @Inject lateinit var libraryRefresher: LibraryRefresher
    @Inject lateinit var spokenRefresher: SpokenRefresher
    @Inject lateinit var podcastRefresher: PodcastRefresher
    @Inject lateinit var deviceSync: DeviceSync
    @Inject lateinit var downloadRepository: DownloadRepository
    @Inject lateinit var autoDownloads: AutoDownloads
    @Inject lateinit var episodeDownloads: EpisodeDownloads
    @Inject lateinit var bookDownloads: BookDownloads
    @Inject lateinit var sharedLimitDownloads: SharedLimitDownloads
    @Inject lateinit var trialPodcastCleaner: TrialPodcastCleaner
    @Inject lateinit var queuePersistence: QueuePersistence
    @Inject lateinit var syncQueueStarter: SyncQueueStarter
    @Inject lateinit var apiCachePurge: ApiCachePurge
    @Inject lateinit var serverAddressWatcher: ServerAddressWatcher
    @Inject @ApplicationScope lateinit var applicationScope: CoroutineScope

    override fun onCreate() {
        super.onCreate()
        // Same order as on the phone (EarLoftApplication): restore user data first, then the credentials of protected feeds,
        // then only observers and schedules.
        userDataBackup.start()
        feedCredentials.start()
        libraryRefresher.start()
        spokenRefresher.start()
        podcastRefresher.start()
        deviceSync.start()
        autoDownloads.start(applicationScope)
        episodeDownloads.start(applicationScope, queuePersistence.lastBookIds)
        bookDownloads.start(applicationScope, queuePersistence.lastBookIds)
        // The car's own choice of downloads under one limit; the phone's automations above stay off here (concept 18.8).
        sharedLimitDownloads.start(applicationScope, queuePersistence.lastBookIds)
        trialPodcastCleaner.start(applicationScope)
        applicationScope.launch { apiCachePurge.runOnce() }
        applicationScope.launch {
            downloadRepository.resumePending()
            syncQueueStarter.startIfPending()
        }
        serverAddressWatcher.start(applicationScope)
    }
}

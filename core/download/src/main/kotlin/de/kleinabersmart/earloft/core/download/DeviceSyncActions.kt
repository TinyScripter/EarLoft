package de.kleinabersmart.earloft.core.download

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import de.kleinabersmart.earloft.core.data.devicesync.FeedLoginRequiredException
import de.kleinabersmart.earloft.core.data.devicesync.SyncActions
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.data.podcast.PodcastSourceSwitch
import de.kleinabersmart.earloft.core.data.podcast.SubscribeResult
import de.kleinabersmart.earloft.core.data.spoken.ArdBooks
import javax.inject.Inject
import javax.inject.Singleton

/** [SyncActions] with the downloads: ending or archiving a subscription removes its files, as when done by hand. */
@Singleton
internal class DeviceSyncActions @Inject constructor(
    private val podcasts: PodcastRepository,
    private val downloads: EpisodeDownloads,
    private val ardBooks: ArdBooks,
    private val sourceSwitch: PodcastSourceSwitch,
) : SyncActions {

    override suspend fun subscribe(url: String): String? =
        when (val result = podcasts.withoutAutomation { podcasts.subscribe(url) }) {
            is SubscribeResult.Added -> result.feedId
            is SubscribeResult.AlreadySubscribed -> result.feedId
            is SubscribeResult.Archived -> result.feedId
            is SubscribeResult.CredentialsNeeded -> throw FeedLoginRequiredException()
            else -> null
        }

    override suspend fun follow(feedId: String, newUrl: String): Boolean = sourceSwitch.followSynced(feedId, newUrl)

    override suspend fun unsubscribe(feedId: String) {
        downloads.removeAllOf(feedId)
        podcasts.unsubscribe(feedId)
    }

    override suspend fun archived(feedId: String) {
        downloads.removeAllOf(feedId)
    }

    override suspend fun reactivated(feedId: String) {
        podcasts.refresh(feedId)
    }

    override suspend fun addArdBook(key: String, addedAt: Long): Long? = ardBooks.addSynced(key, addedAt)

    override suspend fun removeArdBook(bookId: Long) = ardBooks.remove(bookId)
}

@Module
@InstallIn(SingletonComponent::class)
internal interface DeviceSyncActionsModule {
    @Binds
    fun bindSyncActions(actions: DeviceSyncActions): SyncActions
}

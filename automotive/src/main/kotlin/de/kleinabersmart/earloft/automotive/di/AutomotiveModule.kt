package de.kleinabersmart.earloft.automotive.di

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import de.kleinabersmart.earloft.core.data.refresh.NewContent
import de.kleinabersmart.earloft.core.data.refresh.NewContentNotifier
import de.kleinabersmart.earloft.core.data.repository.PlayReporter
import de.kleinabersmart.earloft.core.data.repository.SyncQueuePlayReporter
import de.kleinabersmart.earloft.core.download.DownloadScheduler
import de.kleinabersmart.earloft.core.download.WorkManagerDownloadScheduler

/** The bindings the phone app makes in `:app/di`, for the car (concept 18.3). */
@Module
@InstallIn(SingletonComponent::class)
internal interface AutomotiveModule {
    /** Downloads with WorkManager, like on the phone. */
    @Binds
    fun bindScheduler(scheduler: WorkManagerDownloadScheduler): DownloadScheduler

    /** Plays go to the servers through the sync queue, like on the phone. */
    @Binds
    fun bindReporter(reporter: SyncQueuePlayReporter): PlayReporter

    companion object {
        /** Notifications about new content are left out for now: whether the car shows them at all is open (concept 18.6, stage 2). */
        @Provides
        fun provideNewContentNotifier(): NewContentNotifier = object : NewContentNotifier {
            override suspend fun show(content: NewContent) = Unit
        }
    }
}

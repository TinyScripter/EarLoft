package de.kleinabersmart.earloft.automotive.di

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import de.kleinabersmart.earloft.automotive.settings.CarSettingsActivity
import de.kleinabersmart.earloft.core.data.devicesync.SyncTiming
import de.kleinabersmart.earloft.core.data.refresh.NewContent
import de.kleinabersmart.earloft.core.data.refresh.NewContentNotifier
import de.kleinabersmart.earloft.core.data.repository.PlayReporter
import de.kleinabersmart.earloft.core.data.repository.StreamingNetwork
import de.kleinabersmart.earloft.core.data.repository.SyncQueuePlayReporter
import de.kleinabersmart.earloft.core.download.DownloadScheduler
import de.kleinabersmart.earloft.core.download.SharedDownloadLimit
import de.kleinabersmart.earloft.core.download.WorkManagerDownloadScheduler
import de.kleinabersmart.earloft.core.playback.CarHintTarget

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
        /**
         * No notifications about new episodes or books in the car: they would only distract while driving, and the media app shows
         * what is new anyway (concept 18.3, stage 2). Downloads keep the system's notification of their foreground work.
         */
        @Provides
        fun provideNewContentNotifier(): NewContentNotifier = object : NewContentNotifier {
            override suspend fun show(content: NewContent) = Unit
        }

        /**
         * The car only runs while it is driven (concept 18.5): it pulls when its media system connects and before playback resumes,
         * sends right after a pause, and leaves a run for Garage Mode after it was switched off.
         */
        @Provides
        fun provideSyncTiming(): SyncTiming = SyncTiming.CAR

        /**
         * Downloads only from "Continue listening" and the favorites, under one small limit (concept 18.8, decision A3); the phone's
         * automations (subscription switch, whole servers, albums, book switches) stay off.
         */
        @Provides
        fun provideSharedDownloadLimit(): SharedDownloadLimit = SharedDownloadLimit.CAR

        /**
         * The car's data connection counts as mobile data for streams, as Android reports it (concept 18.8, decision A5); background
         * work keeps treating it as Wi-Fi, so syncs and refreshes run while driving.
         */
        @Provides
        fun provideStreamingNetwork(): StreamingNetwork = StreamingNetwork.CAR

        /** Hints in the car open the car's own settings instead of "Open on phone" (concept 18.3). */
        @Provides
        fun provideCarHintTarget(): CarHintTarget = object : CarHintTarget {
            override fun intent(context: Context) = CarSettingsActivity.intent(context)
        }
    }
}

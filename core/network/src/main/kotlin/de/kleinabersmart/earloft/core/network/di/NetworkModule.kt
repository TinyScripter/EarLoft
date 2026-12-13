package de.kleinabersmart.earloft.core.network.di

import android.content.Context
import android.os.Build
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.kleinabersmart.earloft.core.network.AccountInterceptor
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsAuthInterceptor
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsSentTokenInterceptor
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsTokenAuthenticator
import de.kleinabersmart.earloft.core.network.jellyfin.JellyfinAuthInterceptor
import de.kleinabersmart.earloft.core.network.jellyfin.JellyfinClientInfo
import de.kleinabersmart.earloft.core.network.plex.PlexAuthInterceptor
import de.kleinabersmart.earloft.core.network.plex.PlexClientInfo
import de.kleinabersmart.earloft.core.network.plex.PlexTranscodeInterceptor
import de.kleinabersmart.earloft.core.network.podcast.FeedAuthInterceptor
import de.kleinabersmart.earloft.core.network.subsonic.CoverArtCacheInterceptor
import de.kleinabersmart.earloft.core.network.subsonic.SubsonicAuthInterceptor
import de.kleinabersmart.earloft.core.network.webdav.WebDavAuthInterceptor
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal object NetworkModule {

    /** The single client for API, covers and streams (concept 3): shared auth, pools and cache. */
    @Provides
    @Singleton
    fun provideOkHttpClient(
        @ApplicationContext context: Context,
        accountInterceptor: AccountInterceptor,
        authInterceptor: SubsonicAuthInterceptor,
        absAuthInterceptor: AbsAuthInterceptor,
        absSentTokenInterceptor: AbsSentTokenInterceptor,
        absTokenAuthenticator: AbsTokenAuthenticator,
        jellyfinAuthInterceptor: JellyfinAuthInterceptor,
        plexAuthInterceptor: PlexAuthInterceptor,
        plexTranscodeInterceptor: PlexTranscodeInterceptor,
        webDavAuthInterceptor: WebDavAuthInterceptor,
        coverArtCacheInterceptor: CoverArtCacheInterceptor,
        feedAuthInterceptor: FeedAuthInterceptor,
    ): OkHttpClient =
        OkHttpClient.Builder()
            .cache(Cache(File(context.cacheDir, "http"), HTTP_CACHE_BYTES))
            // First: the account named in a stream URL becomes a tag before anyone else sees the URL.
            .addInterceptor(accountInterceptor)
            // Before the network interceptors: lets the authenticator know which Audiobookshelf token a stream sent.
            .addInterceptor(absSentTokenInterceptor)
            // Plex converts only after a decision call for the same request; the decision gets its token from the network interceptor.
            .addInterceptor(plexTranscodeInterceptor)
            .addNetworkInterceptor(authInterceptor)
            .addNetworkInterceptor(absAuthInterceptor)
            .addNetworkInterceptor(jellyfinAuthInterceptor)
            .addNetworkInterceptor(plexAuthInterceptor)
            // After the servers whose authorization it leaves alone, before the feeds: a share's folder is its own.
            .addNetworkInterceptor(webDavAuthInterceptor)
            // After the servers: their auth takes precedence on the same host.
            .addNetworkInterceptor(feedAuthInterceptor)
            .addNetworkInterceptor(coverArtCacheInterceptor)
            .authenticator(absTokenAuthenticator)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

    /** Device name and app version, as shown in the Jellyfin device list. */
    @Provides
    @Singleton
    fun provideJellyfinClientInfo(@ApplicationContext context: Context): JellyfinClientInfo {
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        return JellyfinClientInfo(deviceName = Build.MODEL ?: "Android", version = version ?: "1")
    }

    /** Device name and app version, as shown in the device list of the plex.tv account. */
    @Provides
    @Singleton
    fun providePlexClientInfo(@ApplicationContext context: Context): PlexClientInfo {
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        return PlexClientInfo(deviceName = Build.MODEL ?: "Android", version = version ?: "1")
    }

    private const val HTTP_CACHE_BYTES = 100L * 1024 * 1024
}

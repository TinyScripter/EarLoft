package de.kleinabersmart.earloft.wear.download

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Network
import android.os.Build
import androidx.core.content.ContextCompat
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.kleinabersmart.earloft.core.data.share.ShareLinks
import de.kleinabersmart.earloft.core.data.spoken.WebDavBookServers
import de.kleinabersmart.earloft.core.database.dao.BookDao
import de.kleinabersmart.earloft.core.database.dao.DownloadDao
import de.kleinabersmart.earloft.core.database.dao.SourceDao
import de.kleinabersmart.earloft.core.data.repository.ArtworkRepository
import de.kleinabersmart.earloft.core.data.repository.CoverFiles
import de.kleinabersmart.earloft.core.data.spoken.AudiobookshelfServers
import de.kleinabersmart.earloft.core.data.spoken.BookCovers
import de.kleinabersmart.earloft.core.database.entity.BookTrackEntity
import de.kleinabersmart.earloft.core.database.entity.DownloadEntity
import de.kleinabersmart.earloft.core.download.BookDownloader
import de.kleinabersmart.earloft.core.download.DownloadOutcome
import de.kleinabersmart.earloft.core.download.DownloadProfile
import de.kleinabersmart.earloft.core.download.Downloader
import de.kleinabersmart.earloft.core.download.EpisodeDownloader
import de.kleinabersmart.earloft.wear.sync.CredentialsRequester
import de.kleinabersmart.earloft.wear.sync.PhoneReturn
import de.kleinabersmart.earloft.wear.sync.WatchStatusPublisher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** The permission for the home network, which exists from Android 17 on. */
internal object LocalNetwork {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    fun isGranted(context: Context): Boolean =
        Build.VERSION.SDK_INT < 37 || ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED
}

/** Progress of a transfer: bytes done and, if known, the total. */
internal typealias TransferProgress = suspend (bytesDone: Long, bytesTotal: Long?) -> Unit

/**
 * The ways out of the [WearDownloadWorker]: Wi-Fi, the servers, the phone and the image sources. Everything the worker
 * decides on top of them (failed attempts, retries, the way via the phone, storage) is tested against a fake of this
 * interface, with the real database, files and [WatchState] (review2 section 5).
 *
 * Like the classes behind it, every transfer updates the state of its entry itself (running, done, failed).
 */
internal interface WearDownloadEdges {
    /** @return `null` if no Wi-Fi became available. */
    suspend fun acquireWifi(): WifiLease?

    /** Whether the watch knows the server of song [uid] (credentials present). */
    suspend fun knowsSource(uid: String): Boolean

    /**
     * The server of [download] is on the home network and the watch lacks the permission to reach it (Android 17,
     * `ACCESS_LOCAL_NETWORK`): every connection would run into a timeout (review6 X84). A name on the internet counts by what it
     * resolves to ([ShareLinks.leadsToHomeNetwork]).
     */
    suspend fun homeNetworkBlocked(download: DownloadEntity): Boolean

    /** Like [homeNetworkBlocked] for an episode or book file. */
    suspend fun homeNetworkBlocked(track: BookTrackEntity): Boolean

    suspend fun downloadSong(download: DownloadEntity, profile: DownloadProfile, network: Network, onProgress: TransferProgress): DownloadOutcome

    suspend fun downloadEpisode(track: BookTrackEntity, network: Network, onProgress: TransferProgress): DownloadOutcome

    suspend fun downloadBookTrack(track: BookTrackEntity, network: Network, onProgress: TransferProgress): DownloadOutcome

    /** Whether the watch has the key of Audiobookshelf server [serverId], or the password of WebDAV share [serverId]. */
    suspend fun hasBookServer(serverId: String): Boolean

    /** Audiobookshelf servers whose access token expires within [withinSeconds]. */
    suspend fun expiringBookKeys(withinSeconds: Long): List<String>

    /** Asks the phone for fresh credentials of [sourceIds]; the answer arrives later. */
    suspend fun requestCredentials(sourceIds: Collection<String>)

    /** Asks the phone to say when it is back ([PhoneReturn]). */
    suspend fun announcePhoneWait()

    suspend fun songFromPhone(download: DownloadEntity, onProgress: TransferProgress): DownloadOutcome

    suspend fun episodeFromPhone(track: BookTrackEntity, onProgress: TransferProgress): DownloadOutcome

    suspend fun bookTrackFromPhone(track: BookTrackEntity, onProgress: TransferProgress): DownloadOutcome

    /** The image of an episode or book from the phone; `null` if it has none or is unreachable. */
    suspend fun coverFromPhone(bookId: Long): ByteArray?

    /** Whether the image of [bookId] is cached (loading it if possible). */
    suspend fun ensureBookCover(bookId: Long): Boolean

    suspend fun storeBookCover(bookId: Long, bytes: ByteArray)

    /** Caches the cover of [albumId] as a file; `false` if there is none. */
    suspend fun cacheAlbumCover(albumId: Long, sizePx: Int): Boolean

    /** The cover of album [albumId] from the phone; `null` if it has none or is unreachable. */
    suspend fun albumCoverFromPhone(albumId: Long): ByteArray?

    /** Stores [bytes] as the cover file of [albumId]; `false` if they are no readable image. */
    suspend fun storeAlbumCover(albumId: Long, bytes: ByteArray): Boolean

    /** Sends the state of the downloads to the phone at once ([WatchStatusPublisher.publishNow]); never throws. */
    suspend fun reportStatus()
}

internal class WearDownloadEdgesImpl @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val downloadDao: DownloadDao,
    private val sourceDao: SourceDao,
    private val bookDao: BookDao,
    private val wifi: WifiNetwork,
    private val downloader: Downloader,
    private val episodeDownloader: EpisodeDownloader,
    private val bookDownloader: BookDownloader,
    private val audiobookshelf: AudiobookshelfServers,
    private val webDavBookServers: WebDavBookServers,
    private val credentials: CredentialsRequester,
    private val phoneReturn: PhoneReturn,
    private val phone: PhoneFileFetcher,
    private val bookCovers: BookCovers,
    private val artwork: ArtworkRepository,
    private val coverFiles: CoverFiles,
    private val homeAddresses: HomeNetworkAddresses,
    private val statusPublisher: WatchStatusPublisher,
) : WearDownloadEdges {
    override suspend fun acquireWifi(): WifiLease? = wifi.acquire()

    override suspend fun knowsSource(uid: String): Boolean = downloader.knowsSource(uid)

    override suspend fun homeNetworkBlocked(download: DownloadEntity): Boolean {
        if (LocalNetwork.isGranted(context)) return false
        val sourceId = downloadDao.getSongSource(download.sourceUid)?.sourceId ?: return false
        return isHomeNetwork(sourceDao.get(sourceId)?.baseUrl)
    }

    override suspend fun homeNetworkBlocked(track: BookTrackEntity): Boolean {
        if (LocalNetwork.isGranted(context)) return false
        // Episodes (and books from ARD Sounds) name their address, files of Audiobookshelf only their ID on the server.
        val address = track.remoteFileId.takeIf { "://" in it }
            ?: bookDao.book(track.bookId)?.serverId?.let { bookDao.server(it)?.baseUrl }
        return isHomeNetwork(address)
    }

    private suspend fun isHomeNetwork(address: String?): Boolean = homeAddresses.isHomeNetwork(address)

    override suspend fun downloadSong(download: DownloadEntity, profile: DownloadProfile, network: Network, onProgress: TransferProgress) =
        downloader.download(download, profile, network, onProgress)

    override suspend fun downloadEpisode(track: BookTrackEntity, network: Network, onProgress: TransferProgress) =
        episodeDownloader.download(track, network, onProgress)

    override suspend fun downloadBookTrack(track: BookTrackEntity, network: Network, onProgress: TransferProgress) =
        bookDownloader.download(track, network, onProgress)

    override suspend fun hasBookServer(serverId: String): Boolean =
        audiobookshelf.server(serverId) != null || webDavBookServers.server(serverId) != null

    override suspend fun expiringBookKeys(withinSeconds: Long): List<String> = audiobookshelf.withExpiringToken(withinSeconds)

    override suspend fun requestCredentials(sourceIds: Collection<String>) {
        credentials.request(sourceIds)
    }

    override suspend fun announcePhoneWait() {
        phoneReturn.announce()
    }

    override suspend fun songFromPhone(download: DownloadEntity, onProgress: TransferProgress) = phone.fetch(download, onProgress)

    override suspend fun episodeFromPhone(track: BookTrackEntity, onProgress: TransferProgress) = phone.fetchEpisode(track, onProgress)

    override suspend fun bookTrackFromPhone(track: BookTrackEntity, onProgress: TransferProgress) = phone.fetchBookTrack(track, onProgress)

    override suspend fun coverFromPhone(bookId: Long): ByteArray? = phone.fetchCover(bookId)

    override suspend fun ensureBookCover(bookId: Long): Boolean = bookCovers.ensureCached(bookId)

    override suspend fun storeBookCover(bookId: Long, bytes: ByteArray) {
        bookCovers.store(bookId, bytes)
    }

    override suspend fun cacheAlbumCover(albumId: Long, sizePx: Int): Boolean = artwork.cacheAlbumCover(albumId, sizePx)

    override suspend fun albumCoverFromPhone(albumId: Long): ByteArray? = phone.fetchAlbumCover(albumId)

    override suspend fun storeAlbumCover(albumId: Long, bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@withContext false
        coverFiles.write(albumId, bitmap)
        true
    }

    override suspend fun reportStatus() {
        statusPublisher.publishNow()
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface WearDownloadEdgesModule {
    @Binds
    fun bindEdges(edges: WearDownloadEdgesImpl): WearDownloadEdges
}

package de.kleinabersmart.earloft.cast

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarDuration
import androidx.media3.cast.Cast
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.PlayerTransferState
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.repository.PhoneCastServer
import de.kleinabersmart.earloft.core.playback.QueuePersistence
import de.kleinabersmart.earloft.core.playback.QueueReserve
import de.kleinabersmart.earloft.core.playback.SessionPlayerFactory
import de.kleinabersmart.earloft.core.playback.SmartShuffler
import de.kleinabersmart.earloft.core.playback.SpokenItemRebuilder
import de.kleinabersmart.earloft.core.playback.oldestPlayed
import de.kleinabersmart.earloft.core.playback.playOrderOf
import de.kleinabersmart.earloft.core.playback.playOrderWindow
import de.kleinabersmart.earloft.core.playback.queueWindow
import de.kleinabersmart.earloft.core.playback.restoreOrder
import de.kleinabersmart.earloft.core.playback.songId
import de.kleinabersmart.earloft.core.playback.switchShuffle
import de.kleinabersmart.earloft.core.ui.snackbar.SnackbarMessage
import de.kleinabersmart.earloft.core.ui.snackbar.Snackbars
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Chromecast (Default Media Receiver): [CastPlayer] switches between the local ExoPlayer and the receiver by itself
 * when connecting. The receiver loads directly from the server; songs, books and episodes that exist only on the phone
 * are served by the phone itself ([PhoneMediaServer], only on Wi-Fi and in formats the receiver knows; otherwise they are
 * skipped). Otherwise the receiver plays books and episodes from Audiobookshelf or from the feed. ReplayGain and gapless aren't available there.
 *
 * The queue goes to the receiver as a single message, and cast messages may be at most
 * 64 KB – one entry needs about 700 bytes (two URLs with credentials plus metadata).
 * The receiver silently discards larger messages (seen on the device: 620 titles). Its status also carries
 * the whole queue every time (about 820 bytes per title); beyond roughly 75 titles none get through anymore.
 * That's why the receiver holds at most [MAX_REMOTE_QUEUE] titles; the rest sits in [reserve] and is appended in small chunks
 * ([REFILL_CHUNK]) as soon as fewer than [REFILL_BELOW] titles follow and the receiver has reported the previous queue
 * ([refillIfNeeded]); in exchange, the longest-played titles move from the receiver into the [reserve]
 * ([makeRoom]). When switching back to the phone, the whole queue is reassembled.
 *
 * Every queue change carries the sequence number the receiver last reported, and the receiver rejects one that is out of date
 * ("Invalid Request"). So there is only one change on its way at a time, seeks wait meanwhile, and a chunk or a removal counts only
 * once the receiver has reported it ([confirmInsertion], [confirmRemoval]); an unreported one is tried again. Until 2026-12-15 a
 * rejected chunk stopped the refills for good (the receiver ran out after its 50 titles), and a rejected removal put the same titles
 * into the reserve twice.
 *
 * If the receiver can't load the titles (for example because it can't reach the server or rejects its
 * certificate), its queue stays empty and the player shows nothing anymore ([RemoteQueueWatch], when
 * connecting as well as for every new queue during the session). If the songs also exist on another server,
 * the queue is sent once more from there ([watchRemoteLoad]); otherwise the session ends and the original
 * queue returns to the phone paused. A receiver without a queue would otherwise reject everything else as well
 * ("Invalid Request"), and a book started afterwards would go nowhere.
 *
 * Some receivers break off every Ogg file shortly before its end. If one does whose model isn't known for it, servers transcode Ogg for
 * the rest of the session (and in later ones with that model, [OggBreakOffModels]), and the receiver's titles go out once more with the new addresses, from the next one on ([resendWithoutOgg]).
 *
 * A song the server converts can't be jumped in freely: if the receiver breaks it off for that, its titles go out once more as well,
 * starting with this song at the position it was to play from ([reloadBrokenOff]).
 *
 * If a session was running when the process last ended, the player rejoins it on start ([CastRejoin]) and takes over
 * the receiver's state. The [reserve] is stored with every change ([CastRejoin.keepReserve]) and comes back once the rejoined
 * receiver has reported its window ([restoreRejoinedReserve]); until 2026-12-15 it was lost, and a queue of 450 titles ended
 * after the receiver's 50.
 *
 * The receiver knows no shuffle either: with shuffle on it gets the titles already in the phone's playback order (when connecting,
 * [playOrderWindow]) or shuffled (a queue started while casting). Switching shuffle while casting music ([switchRemoteShuffle],
 * `music_improvements.md` B3) puts the titles still to come in a new order: the receiver's titles after the current one leave it in
 * one removal, then they come back with the reserve in the new order ([finishSwitch]); the current title plays on.
 */
@OptIn(UnstableApi::class)
@Singleton
internal class CastSessionPlayerFactory @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val cache: CastMediaCache,
    @param:ApplicationScope private val scope: CoroutineScope,
    private val snackbars: Snackbars,
    private val spokenItems: SpokenItemRebuilder,
    private val rejoin: CastRejoin,
    private val phone: PhoneMediaServer,
    private val queuePersistence: QueuePersistence,
    private val smartShuffler: SmartShuffler,
) : SessionPlayerFactory {

    private var sessionListener: SessionManagerListener<CastSession>? = null
    private var castPlayer: Player? = null
    private val handOver = HandOver()
    private val reserve = QueueReserve<MediaItem>(keyOf = { it.mediaId }, onChanged = { scheduleReserveSave() })

    /** Saves the [reserve] for a rejoin after a restart ([CastRejoin.keepReserve]); posted, so one burst of changes writes once. */
    private val mainHandler = Handler(Looper.getMainLooper())
    private val saveReserve = Runnable { rejoin.keepReserve(savedReserve()) }

    /** The reserve from before the restart, until the rejoined receiver has reported its window ([restoreRejoinedReserve]). */
    private var rejoinedReserve: RejoinedReserve? = null

    /** Counts every new queue; a refill that stems from an older one is discarded. */
    private var generation = 0
    private var refilling = false

    /**
     * Media IDs of the queue last sent to the receiver, until it reports it. Until then the player shows an empty
     * (or briefly still the old) timeline; a refill based on that would take every chunk for the last one, append the whole reserve
     * at once, and the receiver discarded the chunks mid-load (seen on the device, 2026-11-18: 1401 titles, after
     * connecting it stayed at 50).
     */
    private var awaitedQueue: Set<String>? = null

    /**
     * The titles [makeRoom] or [endRoundsIfNeeded] is currently removing from the receiver, until it reports that, and after
     * [REMOVAL_TIMEOUT_MS] until the next removal replaces it. The receiver rejects a queue change whose sequence number is out of
     * date ("Invalid Request": seen on the device, 2026-12-15, a skip sent while the refill's insert was unconfirmed), so a
     * removal counts only once reported.
     */
    private var removing: Removal? = null

    /**
     * The chunk [refillIfNeeded] has sent to the receiver, until it reports it. After [INSERTION_TIMEOUT_MS] without a report it
     * goes again ([Insertion.timedOut]); until then a late report still counts.
     */
    private var inserting: Insertion? = null

    /** A chunk that went out twice and was reported once: if the receiver took both, the second copy leaves it again. */
    private var resentChunk: ResentChunk? = null
    private val resentWatchOver = Runnable { resentChunk = null }

    /** The receiver still holds titles from before [CastMediaCache.avoidOgg]; they go out again after the next one it breaks off. */
    private var oggSent = false

    /** The last [reloadBrokenOff]; if the receiver breaks the song off once more, the original follows. */
    private var reloaded: Reload? = null

    /** The receiver's titles on their way to it again ([resendWithoutOgg], [reloadBrokenOff]), until it has loaded them. */
    private var resending: Resend? = null
    private val resendTimeout = Runnable { endResend() }
    private val breakOffWatch = BreakOffWatch(onBrokenOff = ::onBrokenOff, onStatus = ::confirmResend)

    private var sessionPlayer: DeferredRemotePlayPlayer? = null
    private var refillHandler: Handler? = null
    private val removalTimeout = Runnable { removalTimedOut() }
    private val insertionTimeout = Runnable { insertionTimedOut() }

    /** Shuffle was switched while casting and the receiver's titles still wait for their new order ([applyShuffleSwitch]). */
    private var switchPending = false

    /** The shuffle before the switch that is pending; switched back before it went out, nothing happens. */
    private var switchFrom: Boolean? = null

    /** The reorder on its way: the receiver is removing the titles after the current one ([Reorder]). */
    private var reordering: Reorder? = null
    private val retrySwitch = Runnable { castPlayer?.let(::applyShuffleSwitch) }

    /** Seeks held through a reorder wait for the first chunk of the new order; at the latest then they run. */
    private val releaseAfterReorder = Runnable { if (!changePending()) sessionPlayer?.releaseSeeks() }

    /** `elapsedRealtime` of the last switch to a rejoined session ([justRejoined]); `null` if none since [create]. */
    @Volatile private var rejoinedAt: Long? = null

    /** Starts the [watchRemoteLoad] check for a queue set during the session. */
    private var watchQueue: (PlayerTransferState) -> Unit = {}

    /** Ends that check: the receiver has taken the queue. */
    private var stopQueueWatch: () -> Unit = {}

    /** Whether any player of this process has played on the phone; the rejoin listens to this, not to one player (review6 X16). */
    private val playedOnPhone = PlayedOnPhone()

    /** Follows the current player for [playedOnPhone]; [release] ends it. */
    private var followPlaying: Job? = null

    /** The service's listener for changes only among the held-back titles ([setHeldBackListener]). */
    private var heldBackListener: (() -> Unit)? = null

    /** Every handler that posts for the current player; [release] empties them. */
    private val handlers = mutableListOf<Handler>()

    private fun handlerFor(player: Player): Handler = Handler(player.applicationLooper).also(handlers::add)

    override fun create(context: Context, localPlayer: ExoPlayer): Player {
        val remotePlayer = RemoteCastPlayer.Builder(context)
            .setMediaItemConverter(CastMediaItemConverter(cache))
            .build()
        val player = CastPlayer.Builder(context)
            .setLocalPlayer(localPlayer)
            .setRemotePlayer(remotePlayer)
            .setTransferCallback(
                CastTransferCallback(cache, handOver, reserve, spokenItems::playable, ::showSkipped, ::awaitQueue) { phonePlaying ->
                    rejoinedAt = SystemClock.elapsedRealtime()
                    // Someone pressed play while the app was still looking for the receiver: that applies to the receiver now.
                    if (phonePlaying) sessionPlayer?.playOnceSwitched()
                    // Rejoined: the phone's player is empty after the restart; the music shuffle state is in the stored state.
                    scope.launch {
                        val shuffle = queuePersistence.savedShuffle()
                        withContext(Dispatchers.Main) {
                            handOver.phoneShuffle = shuffle
                            sessionPlayer?.reportShuffleChanged()
                        }
                    }
                },
            )
            .build()
        castPlayer = player
        prepareOnSessionStart(player)
        watchRemoteLoad(player)
        keepQueueFilled(player)
        rememberRemoteState(player)
        followPlaying = playedOnPhone.follow(scope + Dispatchers.Main, player)
        scope.launch(Dispatchers.Main) { rejoin.select(phonePlaying = playedOnPhone.changes) }
        return DeferredRemotePlayPlayer(
            player,
            onRemoteQueue = { state -> watchQueue(state) },
            onClearedToEnd = ::clearPending,
            onClearedBefore = {
                dropTimedOutRemoval()
                reserve.clearBefore()
            },
            remoteShuffle = { handOver.phoneShuffle?.takeIf { isRemoteMusic(player) } },
        )
            .also { sessionPlayer = it }
    }

    override suspend fun playableSongIds(player: Player, songIds: Collection<Long>): Set<Long> {
        if (player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE) return songIds.toSet()
        cache.prepare(songIds)
        val castable = songIds.filterTo(HashSet(), cache::isCastable)
        showSkipped(skipped = songIds.size - castable.size, total = songIds.size)
        return castable
    }

    override suspend fun playableNow(songIds: Collection<Long>): Set<Long> {
        val player = castPlayer ?: return songIds.toSet()
        if (player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE) return songIds.toSet()
        cache.prepare(songIds)
        return songIds.filterTo(HashSet(), cache::isCastable)
    }

    override fun canPlaySpoken(items: List<MediaItem>, startIndex: Int): Boolean {
        val player = castPlayer ?: return true
        if (player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE) return true
        val start = items.getOrNull(startIndex) ?: return true
        if (cache.isCastable(start)) return true
        Log.i(TAG, "${start.mediaId} can't be cast, keeping what is loaded")
        showSkipped(skipped = 1, total = 1)
        return false
    }

    override fun maxQueueSize(player: Player): Int =
        if (player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) MAX_REMOTE_QUEUE else Int.MAX_VALUE

    override fun removeMissing(isMissing: (MediaItem) -> Boolean, removeFromPlayer: () -> Unit) {
        // The window before the removal: the rotation of the reserve counts the removed titles in it too.
        val window = castPlayer?.let { player -> List(player.mediaItemCount, player::getMediaItemAt) }.orEmpty()
        sessionPlayer?.withoutClearing(removeFromPlayer) ?: removeFromPlayer()
        dropTimedOutRemoval()
        reserve.removeIf(window, isMissing)
        heldBackListener?.invoke()
    }

    override fun justRejoined(): Boolean {
        val at = rejoinedAt ?: return false
        return SystemClock.elapsedRealtime() - at < REJOINED_QUEUE_MS
    }

    override fun onQueueReplaced(before: List<MediaItem>, after: List<MediaItem>) {
        generation++
        cancelSwitch()
        endRemoval()
        endInsertion()
        endResentWatch()
        dropResend()
        // Held back from the queue before the restart, which this one replaces: restored, they would follow the new titles.
        rejoinedReserve = null
        reserve.reset(before, after)
    }

    override fun takeStartShuffle(player: Player): Boolean {
        val requested = handOver.requestedShuffle
        handOver.requestedShuffle = null
        if (player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE) return player.shuffleModeEnabled
        return requested ?: handOver.phoneShuffle ?: false
    }

    /**
     * Only asked for: until 2026-12-18 it was the phone's shuffle right away, and a start the receiver refused (a song only on the
     * phone) left the queue that stayed with the wrong one; back on the phone it came shuffled with shuffle off (C3 again).
     */
    override fun setRemoteShuffle(shuffle: Boolean) {
        if (castPlayer?.deviceInfo?.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) handOver.requestedShuffle = shuffle
    }

    override fun endRemoteShuffle() {
        if (castPlayer?.deviceInfo?.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE || handOver.phoneShuffle != true) return
        handOver.phoneShuffle = false
        cancelSwitch()
        // The queue is saved from the receiver as it changes, but without shuffle (the phone's stays): a restart would shuffle it.
        queuePersistence.saveShuffle(false, scope)
        sessionPlayer?.reportShuffleChanged()
    }

    override fun onRemoteMusicQueue(listOrder: List<MediaItem>, shuffle: Boolean) {
        handOver.phoneShuffle = shuffle
        handOver.startedOrder = listOrder.takeIf { shuffle }
        sessionPlayer?.reportShuffleChanged()
    }

    /**
     * Shuffle shows switched at once (app, watch, notification) and is saved; the receiver's queue follows as soon as no other change
     * is on its way ([applyShuffleSwitch]). Android Auto can't switch it while casting: the session offers the command only with a player
     * that has shuffle.
     */
    override fun switchRemoteShuffle(): Boolean {
        val player = castPlayer ?: return false
        if (!isRemoteMusic(player)) return false
        val from = handOver.phoneShuffle == true
        val on = !from
        if (switchPending && switchFrom == on) {
            // Switched back before the receiver got the new order.
            switchPending = false
            switchFrom = null
        } else if (!switchPending) {
            switchPending = true
            switchFrom = from
        }
        handOver.phoneShuffle = on
        queuePersistence.saveShuffle(on, scope)
        sessionPlayer?.reportShuffleChanged()
        Log.i(TAG, "Shuffle ${if (on) "on" else "off"} while casting")
        applyShuffleSwitch(player)
        return true
    }

    private fun isRemoteMusic(player: Player): Boolean =
        player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE && player.currentMediaItem?.songId != null

    /**
     * Main thread. Puts the receiver's titles in the order of the pending switch, once nothing else is on its way: no refill, removal or
     * chunk, no seek of the last [SEEK_SETTLE_MS] (the removal would carry an outdated sequence number), and not in the last
     * [SWITCH_END_MARGIN_MS] of a playing title: if the receiver moved on to a title being removed, it would stop. Tried again from the
     * timeline, the next title and the refill; a removal the receiver doesn't report goes out again ([nextRun]).
     */
    private fun applyShuffleSwitch(player: Player) {
        refillHandler?.removeCallbacks(retrySwitch)
        val reorder = reordering
        val resend = reorder?.removal?.timedOut == true
        if (!switchPending && !resend) return
        if (!isRemoteMusic(player)) {
            cancelSwitch()
            return
        }
        if (refilling || changePending() || rejoinedReserve != null || !hasReportedQueue(player)) return
        if (reorder != null && !resend) return
        val sinceSeek = SystemClock.elapsedRealtime() - (sessionPlayer?.lastSeekAtMs ?: 0L)
        if (sinceSeek < SEEK_SETTLE_MS) {
            refillHandler?.postDelayed(retrySwitch, SEEK_SETTLE_MS - sinceSeek)
            return
        }
        val duration = player.duration
        if (player.isPlaying && duration != C.TIME_UNSET && duration - player.currentPosition < SWITCH_END_MARGIN_MS) return
        if (reorder != null) nextRun(player, reorder) else startReorder(player)
    }

    /**
     * Main thread. All the receiver's titles but the current one leave it, those before it and then those after it (one contiguous run
     * per message, [nextRun]); [finishSwitch] puts them back in the new order. As on the phone, switching affects the whole queue: on,
     * all other titles play in a new shuffled order; off, the list continues after the current title.
     */
    private fun startReorder(player: Player) {
        val on = handOver.phoneShuffle == true
        val from = switchFrom ?: !on
        switchPending = false
        switchFrom = null
        if (on == from) return
        val count = player.mediaItemCount
        val index = player.currentMediaItemIndex
        val window = List(count, player::getMediaItemAt)
        // The queue in list order: as handed over with shuffle, or as reordered by an earlier switch.
        val shuffledFrom = handOver.listOrder().takeIf { from || handOver.switchedOrder != null }
        val (listOrder, listIndex) = queueAsOnPhone(window, index, reserve, shuffledFrom) { it.mediaId }
        val timeline = player.currentTimeline
        val timelineWindow = Timeline.Window()
        val uids = List(count) { timeline.getWindow(it, timelineWindow).uid }
        val others = LinkedHashMap<Any, MediaItem>()
        window.indices.filter { it != index }.forEach { others[uids[it]] = window[it] }
        val runs = listOf(uids.subList(0, index), uids.subList(index + 1, count)).filter { it.isNotEmpty() }
        val reorder = Reorder(on, listOrder, listIndex, others, ArrayDeque(runs))
        reordering = reorder
        nextRun(player, reorder)
    }

    /**
     * Main thread. The next run of [reorder] leaves the receiver (only its titles still there: also when the receiver didn't report a
     * removal, at most [MAX_REORDER_ATTEMPTS] times); once all have left, the switch finishes. If the receiver doesn't take one, the
     * titles still on it keep their place and only those that left are reordered.
     */
    private fun nextRun(player: Player, reorder: Reorder) {
        val timeline = player.currentTimeline
        while (true) {
            val run = reorder.runs.firstOrNull() ?: break
            val present = run.filter { timeline.getIndexOfPeriod(it) != C.INDEX_UNSET }
            if (present.isEmpty()) {
                reorder.runs.removeFirst()
                reorder.attempts = 0
                continue
            }
            val indices = present.map(timeline::getIndexOfPeriod).sorted()
            val contiguous = indices.last() - indices.first() + 1 == indices.size
            if (reorder.attempts >= MAX_REORDER_ATTEMPTS || !contiguous) {
                Log.w(TAG, "Receiver didn't take the reorder for shuffle, ${present.size} titles keep their place")
                val gone = reorder.items.filterKeys { timeline.getIndexOfPeriod(it) == C.INDEX_UNSET }.values.toList()
                finishSwitch(player, reorder, gone)
                return
            }
            reorder.attempts++
            val removal = Removal(present, played = emptyList())
            reorder.removal = removal
            startRemoval(removal)
            player.removeMediaItems(indices.first(), indices.last() + 1)
            return
        }
        finishSwitch(player, reorder, reorder.items.values.toList())
    }

    /**
     * Main thread. The titles of [reorder] have left the receiver ([others]): together with the reserve they go around the current title
     * in the new order ([switchShuffle]), and the refill brings those after it back. With shuffle on, smart shuffle orders them as on
     * the phone. Seeks held meanwhile wait for the first chunk: a skip would find no next title on the receiver before it.
     */
    private fun finishSwitch(player: Player, reorder: Reorder, others: List<MediaItem>) {
        reordering = null
        val current = player.currentMediaItem
        if (current == null) {
            sessionPlayer?.releaseSeeks()
            return
        }
        val listOrder = reorder.listOrder
        val listIndex = reorder.listIndex.takeIf { listOrder.getOrNull(it)?.mediaId == current.mediaId }
            ?: listOrder.indexOfFirst { it.mediaId == current.mediaId }
        val snapshot = reserve.snapshot()
        val switch = switchShuffle(
            current = current,
            others = snapshot.before + others + snapshot.after,
            on = reorder.on,
            listOrder = listOrder,
            currentListIndex = listIndex,
            keyOf = { it.mediaId },
            order = smartShuffler::order,
        )
        reserve.reset(switch.before, switch.upcoming)
        handOver.switchedOrder = listOrder
        Log.i(TAG, "Shuffle switched: ${switch.upcoming.size} titles follow in the new order, ${switch.before.size} before")
        heldBackListener?.invoke()
        if (removing == null && reserve.remaining > 0) {
            refillHandler?.removeCallbacks(releaseAfterReorder)
            refillHandler?.postDelayed(releaseAfterReorder, SEEK_SETTLE_MS + INSERTION_TIMEOUT_MS)
        } else if (removing == null) {
            sessionPlayer?.releaseSeeks()
        }
        refillIfNeeded(player)
    }

    /** Main thread. A new queue, a mix, a device change or the end drops a pending switch; a reorder on its way no longer counts. */
    private fun cancelSwitch() {
        switchPending = false
        switchFrom = null
        reordering = null
        refillHandler?.removeCallbacks(retrySwitch)
        refillHandler?.removeCallbacks(releaseAfterReorder)
    }

    /**
     * The service has ended and released the player: without this the singleton would keep the released cast and ExoPlayer (with the
     * service as context) and its session listener, and a session started from the system output switcher would run on the dead
     * player (review4 T13).
     */
    override fun release() {
        sessionListener?.let(Cast.getSingletonInstance(appContext)::removeSessionManagerListener)
        sessionListener = null
        followPlaying?.cancel()
        followPlaying = null
        heldBackListener = null
        handlers.forEach { it.removeCallbacksAndMessages(null) }
        handlers.clear()
        refillHandler = null
        castPlayer = null
        sessionPlayer = null
        watchQueue = {}
        stopQueueWatch = {}
        breakOffWatch.stop()
        resending = null
        oggSent = false
        reloaded = null
        generation++
        switchPending = false
        switchFrom = null
        reordering = null
        refilling = false
        rejoinedAt = null
        awaitedQueue = null
        removing = null
        inserting = null
        reserve.clear()
        // The session may go on without this player: what is stored stays for a rejoin.
        mainHandler.removeCallbacks(saveReserve)
        rejoinedReserve = null
        handOver.state = null
        handOver.rescue = null
        handOver.lastRemote = null
        handOver.phoneShuffle = null
        handOver.requestedShuffle = null
        handOver.restoredOrder = null
        handOver.startedOrder = null
        handOver.switchedOrder = null
    }

    /** Main thread. */
    private fun scheduleReserveSave() {
        mainHandler.removeCallbacks(saveReserve)
        mainHandler.post(saveReserve)
    }

    /**
     * Main thread. What [CastRejoin.keepReserve] stores: the [reserve] and with shuffle the list order, by media ID; `null` if there is
     * nothing or it isn't music (a book's files come back from the book itself).
     */
    private fun savedReserve(): SavedReserve? {
        val snapshot = reserve.snapshot()
        val listOrder = handOver.listOrder().takeIf { handOver.phoneShuffle == true || handOver.switchedOrder != null }
        if (snapshot.before.isEmpty() && snapshot.after.isEmpty() && listOrder == null) return null
        if (snapshot.before.any { it.songId == null } || snapshot.after.any { it.songId == null }) return null
        return SavedReserve(
            snapshot.mapNotNull { it.mediaId },
            listOrder?.takeIf { items -> items.all { it.songId != null } }?.map { it.mediaId },
        )
    }

    /** Main thread. The session is the one from before the restart ([CastRejoin.isOurs]); [saved] was held back then. */
    private fun awaitRejoinedReserve(saved: SavedReserve) {
        val pending = RejoinedReserve(saved)
        rejoinedReserve = pending
        scope.launch {
            val items = queuePersistence.songItems((saved.reserve.before + saved.reserve.after).toSet())
            withContext(Dispatchers.Main) {
                pending.items = items
                castPlayer?.let(::restoreRejoinedReserve)
            }
        }
        mainHandler.postDelayed({
            if (rejoinedReserve !== pending) return@postDelayed
            Log.i(TAG, "Rejoined receiver didn't report or describe its queue, dropping the held-back titles")
            rejoinedReserve = null
            // Titles added while waiting go to the receiver now.
            castPlayer?.let(::refillIfNeeded)
        }, REJOINED_RESERVE_MS)
    }

    /**
     * Main thread. Once the rejoined receiver has reported its window and the held-back titles are loaded, they are the [reserve] again:
     * the receiver gets them in chunks as before ([refillIfNeeded]), and the whole queue is saved again (held-back listener). Only for
     * music: if the receiver plays something else by now, they are dropped.
     */
    private fun restoreRejoinedReserve(player: Player) {
        val pending = rejoinedReserve ?: return
        val items = pending.items ?: return
        if (player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE || !hasReportedQueue(player)) return
        val window = List(player.mediaItemCount, player::getMediaItemAt)
        // A title the receiver has listed but not yet described is empty in Media3's timeline (`MediaItem.EMPTY`, it only takes titles
        // from the status messages): not known yet rather than no music. Seen after a crash while another sender kept the receiver
        // busy, 2026-12-15; the reserve was dropped then. [REJOINED_RESERVE_MS] still ends the wait.
        if (window.any { it.mediaId.isEmpty() }) {
            if (!pending.waitLogged) Log.i(TAG, "Rejoined receiver hasn't described all its titles yet, waiting")
            pending.waitLogged = true
            return
        }
        rejoinedReserve = null
        if (window.any { it.songId == null }) {
            Log.i(TAG, "Rejoined receiver plays no music queue, dropping the held-back titles")
            return
        }
        val restored = pending.saved.reserve.mapNotNull(items::get)
        // Titles added, a mix or a cleared queue while waiting (up to [REJOINED_RESERVE_MS]) stay.
        reserve.restoreUnder(restored)
        handOver.restoredOrder = pending.saved.listOrder?.map { MediaItem.Builder().setMediaId(it).build() }
        Log.i(TAG, "Rejoined with ${restored.before.size} titles before and ${restored.after.size} after the receiver's window")
        heldBackListener?.invoke()
        refillIfNeeded(player)
    }

    /** Also while a rejoin waits for titles held back after the window: added ones belong behind them. */
    override fun hasPendingItems(): Boolean = reserve.remaining > 0 || rejoinedReserve?.saved?.reserve?.after?.isNotEmpty() == true

    override fun fullQueue(): List<MediaItem>? {
        val player = castPlayer ?: return null
        if (reserve.isEmpty() || player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE) return null
        val window = List(player.mediaItemCount, player::getMediaItemAt)
        return reserve.complete(window, C.INDEX_UNSET).first
    }

    override fun remoteQueue(): Pair<List<MediaItem>, Int>? {
        val player = castPlayer ?: return null
        if (player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE || player.mediaItemCount == 0) return null
        // Until the reserve is back, the receiver's window alone would replace the whole queue saved before the restart.
        if (rejoinedReserve != null) return null
        val window = List(player.mediaItemCount, player::getMediaItemAt)
        // Handed over with shuffle, or reordered by a switch: the receiver's order isn't the list's.
        val shuffledFrom = handOver.listOrder().takeIf { handOver.phoneShuffle == true || handOver.switchedOrder != null }
        return queueAsOnPhone(window, player.currentMediaItemIndex, reserve, shuffledFrom) { it.mediaId }
    }

    override fun setHeldBackListener(listener: (() -> Unit)?) {
        heldBackListener = listener
    }

    override fun appendPending(items: List<MediaItem>) {
        reserve.append(items)
        heldBackListener?.invoke()
        // If the receiver had no room left (endless mix at the last title), nothing would come until the next transition otherwise.
        castPlayer?.let(::refillIfNeeded)
    }

    /**
     * Everything after the current title has been removed (mix): whatever hasn't reached the receiver yet is dropped too, otherwise it
     * would come before the new titles (review D8). A refill in progress belongs to the old queue.
     */
    private fun clearPending() {
        generation++
        cancelSwitch()
        endInsertion()
        endResentWatch()
        reserve.clearAfter()
    }

    private fun keepQueueFilled(player: Player) {
        refillHandler = handlerFor(player)
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                applyShuffleSwitch(player)
                endRoundsIfNeeded(player)
                refillIfNeeded(player)
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = refillIfNeeded(player)

            override fun onRepeatModeChanged(repeatMode: Int) {
                endRoundsIfNeeded(player)
                refillIfNeeded(player)
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                confirmRemoval(timeline)
                confirmInsertion(timeline)
                removeResentCopy(player)
                restoreRejoinedReserve(player)
                applyShuffleSwitch(player)
                endRoundsIfNeeded(player)
                refillIfNeeded(player)
            }

            override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) {
                // Unreported changes count as not done: an unreported chunk is still in the reserve, unreported removed titles
                // in the receiver's last state.
                cancelSwitch()
                endRemoval()
                endInsertion()
                endResentWatch()
                dropResend()
                // Off the receiver before it reported its window: the held-back titles belong to that session, not to the next one.
                if (deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE) rejoinedReserve = null
                restoreRejoinedReserve(player)
                endRoundsIfNeeded(player)
                refillIfNeeded(player)
            }
        })
    }

    /**
     * Main thread. Whether a removal, a chunk or the whole window is on its way to the receiver; then no other queue change may
     * follow yet.
     */
    private fun changePending(): Boolean = removing?.timedOut == false || inserting?.timedOut == false || resending != null

    /** Main thread. The receiver ended a title of format [contentType] with a decoding error; it is about to start the next one. */
    private fun onBrokenOff(contentType: String?, itemId: Int?) {
        // Loaded again, the song broke off once more before it started: that load is over, and the original may follow.
        val failed = resending?.takeIf { it.reloads && it.isReported(itemId) }
        if (failed != null) resending = null
        if (!isOggBreakOff(contentType)) castPlayer?.let { reloadBrokenOff(it, contentType, itemId) } else onOggBrokenOff()
        if (failed != null && resending == null) goOnAfterResend()
    }

    /** Main thread. The receiver ended an Ogg file early. */
    private fun onOggBrokenOff() {
        if (cache.avoidOgg()) {
            Log.w(TAG, "Receiver broke off an Ogg file, servers transcode them from now on")
            oggSent = true
        }
        if (oggSent) castPlayer?.let(::resendWithoutOgg)
    }

    /**
     * Main thread. The receiver's titles go to it once more, now without Ogg from servers, starting with the one after the title it has
     * just broken off: between the two is the only moment at which loading interrupts nothing. The [reserve] stays as it is, its titles
     * get their new addresses with the refill. If another change is on its way, the next title breaks off too and it is tried again.
     */
    private fun resendWithoutOgg(player: Player) {
        if (!canResend(player)) return
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return
        val next = timeline.getNextWindowIndex(player.currentMediaItemIndex, player.repeatMode, false)
        if (next == C.INDEX_UNSET) return
        val nextUid = timeline.getWindow(next, Timeline.Window()).uid
        val songIds = List(player.mediaItemCount, player::getMediaItemAt).mapNotNull { it.songId }
        val expected = generation
        val resend = startResend()
        scope.launch {
            cache.prepare(songIds)
            withContext(Dispatchers.Main) {
                if (resending !== resend) return@withContext
                val items = List(player.mediaItemCount, player::getMediaItemAt)
                val start = player.currentTimeline.getIndexOfPeriod(nextUid)
                val valid = expected == generation && isRemoteMusic(player) && start != C.INDEX_UNSET && items.all { it.songId != null }
                if (!valid) {
                    endResend()
                    return@withContext
                }
                oggSent = false
                Log.i(TAG, "Sending ${items.size} titles again without Ogg, from ${start + 1} on")
                sendAgain(player, resend, items, start, 0)
            }
        }
    }

    /**
     * Main thread. The receiver broke off a converted song because it can't play from the position it was sent to ([retryAfterBreakOff]):
     * its titles go to it once more, starting there. Right away, while it still reports that position and whether it is paused; the next
     * status is already that of the next title.
     */
    private fun reloadBrokenOff(player: Player, contentType: String?, itemId: Int?) {
        if (!canResend(player)) return
        val items = List(player.mediaItemCount, player::getMediaItemAt)
        if (items.any { it.songId == null }) return
        cache.prepareBlocking(items.mapNotNull { it.songId })
        val index = player.currentMediaItemIndex
        val song = items[index]
        val songId = song.songId ?: return
        val fromStart = player.currentPosition < FROM_START_MS
        val positionMs = if (fromStart) 0 else player.currentPosition
        val now = SystemClock.elapsedRealtime()
        // Restarting a song works every time, so only right after the last attempt is it the same failure once more.
        val again = reloaded?.let { it.mediaId == song.mediaId && (!fromStart || now - it.atMs < RESTART_AGAIN_MS) } == true
        val retry = retryAfterBreakOff(cache.get(song), contentType, again, fromStart) ?: return
        reloaded = Reload(song.mediaId, now)
        Log.w(TAG, "Receiver broke off a converted song at $positionMs ms, loading it there again ($retry)")
        val resend = startResend(reloads = true)
        itemId?.let { resend.known += it }
        when (retry) {
            BreakOffRetry.CONVERTED -> sendAgain(player, resend, items, index, positionMs)
            BreakOffRetry.ORIGINAL -> cache.withOriginal(songId) { sendAgain(player, resend, items, index, positionMs) }
        }
    }

    /** Main thread. Whether the receiver's titles may go to it once more now: music, and nothing else is on its way. */
    private fun canResend(player: Player): Boolean =
        !refilling && !changePending() && reordering == null && rejoinedReserve == null && isRemoteMusic(player)

    /** Main thread. From now on no other change goes to the receiver until [endResend]. [reloads]: see [Resend]. */
    private fun startResend(reloads: Boolean = false): Resend {
        val resend = Resend(reloads)
        resending = resend
        refillHandler?.removeCallbacks(resendTimeout)
        sessionPlayer?.holdSeeks()
        refillHandler?.postDelayed(resendTimeout, RESEND_TIMEOUT_MS)
        return resend
    }

    /** Main thread. [items] replace the receiver's titles, starting with the one at [start]. */
    private fun sendAgain(player: Player, resend: Resend, items: List<MediaItem>, start: Int, positionMs: Long) {
        resend.first = items[start].mediaId
        resend.positionMs = positionMs
        resend.known += player.currentTimeline.remoteTitles().mapTo(HashSet()) { it.uid }
        // The receiver reports no titles for a moment; the watch would take that for a discarded queue.
        stopQueueWatch()
        player.setMediaItems(items, start, positionMs)
    }

    /**
     * Main thread. Whether the receiver has loaded the titles of [resending] (the first one under a new item ID); then it is over. If
     * that one was to start at a position, only once it has started: now and then a "Google Home" ignores the position while
     * it is moving on to the next title, and plays from the beginning (once in ten times, 2026-12-29). A seek then takes it there.
     */
    private fun confirmResend(title: ReceiverTitle) {
        val resend = resending ?: return
        if (resend.first != title.contentId || !resend.isReported(title.itemId)) return
        if (resend.positionMs > 0 && !title.started) return
        val missed = resend.positionMs - title.positionMs > MISSED_START_MS
        refillHandler?.post {
            if (resending !== resend) return@post
            if (missed) {
                Log.i(TAG, "Receiver started at ${title.positionMs} ms instead of ${resend.positionMs} ms, seeking there")
                sessionPlayer?.seekBeforeHeld(resend.positionMs)
            }
            endResend()
        }
    }

    /** Main thread. [resending] is over (reported, given up or unreported for too long). */
    private fun endResend() {
        if (resending == null) return
        resending = null
        goOnAfterResend()
    }

    /** Main thread. Held-back seeks and changes go out now. */
    private fun goOnAfterResend() {
        refillHandler?.removeCallbacks(resendTimeout)
        sessionPlayer?.releaseSeeks()
        val player = castPlayer ?: return
        applyShuffleSwitch(player)
        endRoundsIfNeeded(player)
        refillIfNeeded(player)
    }

    /** Main thread. A new queue or a device change: nothing has to go out again. */
    private fun dropResend() {
        oggSent = false
        reloaded = null
        if (resending == null) return
        resending = null
        refillHandler?.removeCallbacks(resendTimeout)
        sessionPlayer?.releaseSeeks()
    }

    /**
     * Main thread. Once the receiver reports the titles of [removing] gone, the played ones belong before the window in the reserve;
     * held-back seeks run now. Also late, after [removalTimedOut], until the next removal replaces it.
     */
    private fun confirmRemoval(timeline: Timeline) {
        val removal = removing ?: return
        if (removal.uids.any { timeline.getIndexOfPeriod(it) != C.INDEX_UNSET }) return
        reserve.keepBefore(removal.played)
        val reorder = reordering?.takeIf { it.removal === removal }
        val player = castPlayer
        if (reorder == null || player == null) {
            endRemoval()
            return
        }
        // Seeks stay held through the whole reorder ([finishSwitch] releases them).
        endRemoval(releaseSeeks = false)
        reorder.runs.removeFirstOrNull()
        reorder.attempts = 0
        // After a timeout seeks went out meanwhile: the next run waits for them ([applyShuffleSwitch]).
        if (removal.timedOut && reorder.runs.isNotEmpty()) applyShuffleSwitch(player) else nextRun(player, reorder)
    }

    /**
     * Main thread. The receiver hasn't reported the removal: it rejected it (sequence number out of date), or it is busy. Held-back
     * seeks run and the next refill tries again ([makeRoom] waits for those seeks); until then a late report still counts.
     */
    private fun removalTimedOut() {
        val removal = removing ?: return
        Log.w(TAG, "Receiver didn't report the removal of ${removal.uids.size} titles, trying again")
        removal.timedOut = true
        sessionPlayer?.releaseSeeks()
        // A reorder's run goes out again ([applyShuffleSwitch] waits for the seeks just released), the refill waits for it.
        if (reordering?.removal === removal) {
            refillHandler?.postDelayed(retrySwitch, SEEK_SETTLE_MS)
            return
        }
        castPlayer?.let(::refillIfNeeded)
    }

    /** Main thread. [removing] is over (reported, or superseded by a new queue, a device change or the user's own removal). */
    private fun endRemoval(releaseSeeks: Boolean = true) {
        val removal = removing ?: return
        removing = null
        refillHandler?.removeCallbacks(removalTimeout)
        if (!removal.timedOut && releaseSeeks) sessionPlayer?.releaseSeeks()
    }

    /**
     * Main thread. Titles before the current one left the receiver otherwise ("clear queue", missing songs): a removal that timed out
     * no longer waits for them, or it would put them before the window again.
     */
    private fun dropTimedOutRemoval() {
        if (removing?.timedOut == true) endRemoval()
    }

    /**
     * Main thread. Once the receiver reports the chunk of [inserting] (its titles under item IDs it didn't hold before), it
     * leaves the reserve; held-back seeks run now. Also late, after [insertionTimedOut], until the chunk is reported or superseded.
     */
    private fun confirmInsertion(timeline: Timeline) {
        val insertion = inserting ?: return
        val mediaIds = insertion.items.map { it.mediaId }
        val arrived = arrivedChunk(timeline.remoteTitles(), insertion.known, mediaIds)
        if (arrived.isEmpty()) return
        reserve.handedOver(insertion.items)
        heldBackListener?.invoke()
        endInsertion()
        if (insertion.resent) {
            // Sent twice: the receiver may have taken the first one as well and report its copy now or shortly.
            endResentWatch()
            resentChunk = ResentChunk(mediaIds, insertion.known + arrived)
            refillHandler?.postDelayed(resentWatchOver, RESENT_WATCH_MS)
        }
    }

    /**
     * Main thread. The receiver hasn't reported the chunk: it may have rejected it (sequence number out of date), or it is slow. It
     * is still in the reserve; held-back seeks run and the refill sends it again. A late report still counts ([confirmInsertion]),
     * and should both arrive, the second copy goes again ([removeResentCopy]; review10 R10-4).
     */
    private fun insertionTimedOut() {
        val insertion = inserting?.takeIf { !it.timedOut } ?: return
        Log.w(TAG, "Receiver didn't report ${insertion.items.size} added titles, sending them again")
        insertion.timedOut = true
        refillHandler?.removeCallbacks(releaseAfterReorder)
        sessionPlayer?.releaseSeeks()
        castPlayer?.let(::refillIfNeeded)
    }

    /** Main thread. [inserting] is over (reported, or superseded by a new queue, a mix or a device change). */
    private fun endInsertion() {
        if (inserting == null) return
        inserting = null
        refillHandler?.removeCallbacks(insertionTimeout)
        refillHandler?.removeCallbacks(releaseAfterReorder)
        sessionPlayer?.releaseSeeks()
    }

    /** Main thread. No second copy is expected any more (removed, superseded, or a new chunk follows). */
    private fun endResentWatch() {
        refillHandler?.removeCallbacks(resentWatchOver)
        resentChunk = null
    }

    /**
     * Main thread. The receiver took a chunk twice ([resentChunk]): the second copy leaves it, as a removal like any other (one
     * change at a time, not right after a seek). The reserve never held it twice, so nothing moves there.
     */
    private fun removeResentCopy(player: Player) {
        val resent = resentChunk ?: return
        if (changePending() || refilling || reordering != null) return
        if (player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE) return
        val timeline = player.currentTimeline
        val copy = resent.copyIn(timeline.remoteTitles()) ?: return
        if (player.currentMediaItemIndex in copy) return
        val sinceSeek = SystemClock.elapsedRealtime() - (sessionPlayer?.lastSeekAtMs ?: 0L)
        if (sinceSeek < SEEK_SETTLE_MS) {
            refillHandler?.postDelayed({ removeResentCopy(player) }, SEEK_SETTLE_MS - sinceSeek)
            return
        }
        Log.w(TAG, "Receiver took a chunk twice, removing the ${copy.count()} titles of the second copy")
        endResentWatch()
        val window = Timeline.Window()
        startRemoval(Removal(copy.map { timeline.getWindow(it, window).uid }, played = emptyList()))
        player.removeMediaItems(copy.first, copy.last + 1)
    }

    /**
     * If another app takes over the receiver, its queue is empty and switching back to the phone would bring nothing
     * back. That's why [HandOver.lastRemote] remembers the receiver's state on every event and every [SNAPSHOT_MS] while
     * it has something; the position is then at most that old. At the same time [CastRejoin] learns until when it will keep playing.
     */
    private fun rememberRemoteState(player: Player) {
        val handler = handlerFor(player)
        fun isRemote() = player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
        fun snapshot() {
            if (!isRemote() || player.mediaItemCount == 0) return
            handOver.lastRemote = PlayerTransferState.fromPlayer(player)
            rejoin.keepUntil(playingUntil(player))
        }
        val tick = object : Runnable {
            override fun run() {
                snapshot()
                if (isRemote()) handler.postDelayed(this, SNAPSHOT_MS)
            }
        }
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = snapshot()

            override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) {
                handler.removeCallbacks(tick)
                if (isRemote()) handler.postDelayed(tick, SNAPSHOT_MS)
            }
        })
    }

    /** Main thread. [items] has just been sent to the receiver as a new queue. */
    private fun awaitQueue(items: List<MediaItem>) {
        awaitedQueue = items.mapTo(HashSet()) { it.mediaId }.takeIf { it.isNotEmpty() }
    }

    /** Main thread. Whether the receiver has reported the most recently sent queue ([awaitedQueue]). */
    private fun hasReportedQueue(player: Player): Boolean {
        if (player.currentTimeline.isEmpty) return false
        val awaited = awaitedQueue ?: return true
        if ((0 until player.mediaItemCount).none { player.getMediaItemAt(it).mediaId in awaited }) return false
        awaitedQueue = null
        return true
    }

    /**
     * Main thread. Appends the next chunk of the [reserve] as soon as the receiver is about to run out of titles. With "repeat all"
     * the next round follows the last title ([QueueReserve.nextRound]); otherwise the receiver would repeat only what it still holds.
     */
    private fun refillIfNeeded(player: Player) {
        if (refilling || changePending() || player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE) return
        // The reorder's titles come back with the reserve once they have left the receiver ([finishSwitch]).
        if (reordering != null) return
        // Titles added while a rejoin waits for the held-back ones follow those ([QueueReserve.restoreUnder]), not the receiver's window.
        if (rejoinedReserve != null) return
        val repeatAll = player.repeatMode == Player.REPEAT_MODE_ALL
        if (reserve.remaining == 0 && !(repeatAll && reserve.hasBefore)) return
        if (!hasReportedQueue(player) || itemsAhead(player) >= REFILL_BELOW) return
        if (reserve.remaining == 0 && !reserve.nextRound()) return
        refilling = true
        val expected = generation
        val songIds = reserve.peek(REFILL_CHUNK).mapNotNull { it.songId }
        scope.launch {
            try {
                // The converter has to return synchronously; that's why the addresses are resolved beforehand.
                cache.prepare(songIds)
                withContext(Dispatchers.Main) {
                    refilling = false
                    val stillValid = expected == generation && player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
                    if (!stillValid || changePending() || !hasReportedQueue(player)) return@withContext
                    // Only once the receiver has reported the removal is there room; then it continues via [onTimelineChanged].
                    if (!makeRoom(player)) return@withContext
                    val room = MAX_REMOTE_QUEUE - player.mediaItemCount
                    val next = reserve.peek(minOf(REFILL_CHUNK, room))
                    if (next.isEmpty()) return@withContext
                    // The chunk stays in the reserve until the receiver reports it ([confirmInsertion]); until then [itemsAhead]
                    // doesn't count it, and seeks wait: one sent meanwhile carried an outdated sequence number and was rejected.
                    // A chunk that timed out is normally still the reserve's front: then the same titles go out a second time.
                    val unreported = inserting?.items.orEmpty().map { it.mediaId }
                    val resent = unreported.isNotEmpty() && next.map { it.mediaId }.take(unreported.size) == unreported.take(next.size)
                    refillHandler?.removeCallbacks(insertionTimeout)
                    if (!resent) endResentWatch()
                    inserting = Insertion(next, player.currentTimeline.remoteTitles().mapTo(HashSet()) { it.uid }, resent)
                    sessionPlayer?.holdSeeks()
                    refillHandler?.postDelayed(insertionTimeout, INSERTION_TIMEOUT_MS)
                    player.addMediaItems(next)
                }
            } finally {
                // Also after a failure: otherwise no cast session of this process would refill again (review2 J77).
                withContext(NonCancellable + Dispatchers.Main) {
                    refilling = false
                    // A switch that waited for this refill, if it sent nothing (otherwise its report starts the switch).
                    applyShuffleSwitch(player)
                }
            }
        }
    }

    /**
     * Main thread. The receiver includes all titles of its queue in every status (about 820 bytes per title, measured
     * 2026-11-18); beyond roughly 75 titles the status no longer fits in one message and the app hears nothing from the receiver anymore.
     * That's why the queue there stays at most [MAX_REMOTE_QUEUE]: to make room for a chunk ([REFILL_CHUNK]), the
     * longest-played titles move from the receiver into the [reserve] (before the window) and come back when switching to the phone,
     * once the receiver has reported them gone ([confirmRemoval]). One contiguous run per message and round: a second message before
     * the first is reported carried an outdated sequence number.
     *
     * Neither a removal nor the chunk goes out while a seek may still be unconfirmed (see [DeferredRemotePlayPlayer.holdSeeks]): it
     * would carry an outdated sequence number too. Until 2026-12-15 only a removal waited, and a chunk sent again right after the
     * seeks held for it went out was rejected once more (review_gemini G4).
     */
    private fun makeRoom(player: Player): Boolean {
        if (changePending()) return false
        val sinceSeek = SystemClock.elapsedRealtime() - (sessionPlayer?.lastSeekAtMs ?: 0L)
        if (sinceSeek < SEEK_SETTLE_MS) {
            refillHandler?.postDelayed({ refillIfNeeded(player) }, SEEK_SETTLE_MS - sinceSeek)
            return false
        }
        val excess = player.mediaItemCount + REFILL_CHUNK - MAX_REMOTE_QUEUE
        if (excess <= 0) return true
        val timeline = player.currentTimeline
        val shuffle = player.shuffleModeEnabled
        val drop = oldestPlayed(player.currentMediaItemIndex, excess) { index ->
            timeline.getPreviousWindowIndex(index, Player.REPEAT_MODE_OFF, shuffle)
        }
        if (drop.isEmpty()) return true
        // The oldest run first, so the reserve keeps them in playing order; the next round removes what is still in excess.
        val run = drop.ranges().first()
        val window = Timeline.Window()
        startRemoval(Removal(run.map { timeline.getWindow(it, window).uid }, run.map(player::getMediaItemAt)))
        player.removeMediaItems(run.first, run.last + 1)
        return false
    }

    /** Main thread. [removal] is about to go to the receiver; it replaces one that timed out. */
    private fun startRemoval(removal: Removal) {
        refillHandler?.removeCallbacks(removalTimeout)
        removing = removal
        sessionPlayer?.holdSeeks()
        refillHandler?.postDelayed(removalTimeout, REMOVAL_TIMEOUT_MS)
    }

    /**
     * Main thread. "Repeat all" is off again after the [reserve] went round ([QueueReserve.nextRound]): the reserve goes back to list
     * order, and whatever of the receiver's titles lies on the other side of the list's end from the current one leaves the receiver
     * ([QueueReserve.endRounds]). Otherwise the receiver played the next round's beginning beyond the end, or, already in the next
     * round, stopped before the list's end (review G41 part 2). Waits for a running removal, refill or seek like [makeRoom].
     */
    private fun endRoundsIfNeeded(player: Player) {
        if (player.repeatMode == Player.REPEAT_MODE_ALL || !reserve.isRotated) return
        if (player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE) return
        if (changePending() || refilling || reordering != null || !hasReportedQueue(player)) return
        val sinceSeek = SystemClock.elapsedRealtime() - (sessionPlayer?.lastSeekAtMs ?: 0L)
        if (sinceSeek < SEEK_SETTLE_MS) {
            refillHandler?.postDelayed({ endRoundsIfNeeded(player) }, SEEK_SETTLE_MS - sinceSeek)
            return
        }
        val timeline = player.currentTimeline
        val leaving = reserve.endRounds(List(player.mediaItemCount, player::getMediaItemAt), player.currentMediaItemIndex)
        Log.i(TAG, "Repeat all ended: ${leaving.count()} titles across the list's end leave the receiver")
        heldBackListener?.invoke()
        if (leaving.isEmpty()) return
        val window = Timeline.Window()
        // The reserve has already been arranged without them.
        startRemoval(Removal(leaving.map { timeline.getWindow(it, window).uid }, played = emptyList()))
        player.removeMediaItems(leaving.first, leaving.last + 1)
    }

    /** How many titles still follow the current one (in playback order), counted up to [REFILL_BELOW]. */
    private fun itemsAhead(player: Player): Int {
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return 0
        var index = player.currentMediaItemIndex
        var count = 0
        while (count < REFILL_BELOW) {
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
            if (index == C.INDEX_UNSET) break
            count++
        }
        return count
    }

    /**
     * When connecting, [CastPlayer] hands over the queue immediately and synchronously. Between "connecting"
     * and "connected" the receiver starts its app (usually over a second) – enough time to
     * resolve the addresses.
     */
    private fun prepareOnSessionStart(player: Player) {
        val cast = Cast.getSingletonInstance(appContext)
        sessionListener?.let(cast::removeSessionManagerListener)
        val listener = object : SessionManagerListener<CastSession> {
            override fun onSessionStarting(session: CastSession) {
                handOver.resuming = rejoin.isRejoining(session)
                handOver.checkRejoin = handOver.resuming
                handOver.rejected = false
                // Before resolving: addresses served by the phone are valid only in this session.
                phone.newSession(session.castDevice?.inetAddress)
                prepareQueue(session)
            }

            override fun onSessionResuming(session: CastSession, sessionId: String) {
                phone.resumeSession(session.castDevice?.inetAddress)
                prepareQueue(session)
            }

            override fun onSessionStarted(session: CastSession, sessionId: String) {
                // Not `resuming`: that resets `transferState`, and depending on the listener order it may already run earlier
                // (in RemoteCastPlayer's `onSessionStarted`).
                val checkRejoin = handOver.checkRejoin
                handOver.checkRejoin = false
                if (checkRejoin && !rejoin.isOurs(sessionId)) {
                    // No longer the previous session: if nothing was running on the receiver, selecting launched the app there
                    // and it gets stopped again; otherwise it belongs to another app and keeps running.
                    val launched = session.applicationConnectionResult?.wasLaunched == true
                    Log.i(TAG, "Session $sessionId is not the previous one (newly launched: $launched), leaving again")
                    handOver.rejected = true
                    // A play from the phone was meant for the previous session, not for this one.
                    sessionPlayer?.cancelPlayOnceSwitched()
                    cast.endCurrentSession(launched)
                    return
                }
                rejoin.remember(session, sessionId)
                breakOffWatch.follow(session.remoteMediaClient)
                if (checkRejoin) rejoin.takeReserve()?.let(::awaitRejoinedReserve)
            }

            override fun onSessionStartFailed(session: CastSession, error: Int) {
                phone.stop()
                rejoin.failed()
                handOver.resuming = false
                handOver.checkRejoin = false
            }

            override fun onSessionEnding(session: CastSession) = rejoin.forget()
            override fun onSessionEnded(session: CastSession, error: Int) {
                breakOffWatch.stop()
                rejoin.failed()
                rejoin.forget()
                phone.stop()
            }
            override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
                breakOffWatch.follow(session.remoteMediaClient)
                val sessionId = session.sessionId ?: return
                rejoin.remember(session, sessionId)
            }

            override fun onSessionResumeFailed(session: CastSession, error: Int) = Unit
            override fun onSessionSuspended(session: CastSession, reason: Int) = Unit

            private fun prepareQueue(session: CastSession) {
                cache.startSession(session.castDevice?.modelName)
                val songIds = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).songId }
                // In parallel: the songs must not wait for a token renewal of an unreachable OpenID server, or the receiver
                // would ask for them first and they were resolved blocking on the main thread (review2 J79).
                scope.launch { cache.prepareServerKeys() }
                scope.launch { cache.prepare(songIds) }
            }
        }
        cast.addSessionManagerListener(listener)
        sessionListener = listener
        // The service was created again while a session went on: no start of it is reported.
        breakOffWatch.follow(cast.currentCastSession?.remoteMediaClient)
    }

    /**
     * If the receiver has discarded a queue sent to it when connecting or during the session
     * ([RemoteQueueWatch], deadline [QUEUE_WATCH_MS]), it probably can't reach the server of the current song. The server
     * then stays excluded for the session ([CastMediaCache.exclude]), and the queue goes out once more with the
     * songs that also exist on another server (`retryElsewhere`; on the device: Jellyfin via public address
     * unreachable, the same song from Emby on the LAN). If nothing is left, the session ends and the queue returns
     * to the phone paused. Until 2026-11-04, "still empty after 8 s" applied when connecting; but books from Audiobookshelf
     * take about 9 s on the receiver, and connecting failed because of that.
     */
    private fun watchRemoteLoad(player: Player) {
        val handler = handlerFor(player)
        val queueWatch = RemoteQueueWatch()
        fun isRemote() = player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
        fun itemIds() = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        /** [behindVpn]: the receiver failed on the phone's files because a VPN takes its address into the tunnel. */
        fun rescue(handedOver: PlayerTransferState, behindVpn: Boolean = false) {
            Log.i(TAG, "Receiver discarded the queue, ending the session")
            queueWatch.stop()
            handOver.rescue = handedOver
            if (behindVpn) {
                showVpnHint(R.string.cast_vpn_blocks_phone_back)
            } else {
                snackbars.show(appContext.getString(R.string.cast_load_failed), SnackbarDuration.Long)
            }
            Cast.getSingletonInstance(appContext).endCurrentSession(true)
        }
        lateinit var watch: (PlayerTransferState) -> Unit

        fun retryElsewhere(handedOver: PlayerTransferState, failedSource: String, behindVpn: Boolean) {
            val expected = ++generation
            scope.launch {
                cache.prepare(handedOver.mediaItems.mapNotNull { it.songId })
                withContext(Dispatchers.Main) {
                    if (expected != generation || !isRemote() || handOver.state !== handedOver) return@withContext
                    if (handedOver.mediaItems.none(cache::isCastable)) {
                        rescue(handedOver, behindVpn)
                        return@withContext
                    }
                    Log.i(TAG, "Receiver cannot reach $failedSource, sending the queue from another server")
                    // First the cause; the count of skipped titles that follows waits behind it.
                    if (behindVpn) showVpnHint(R.string.cast_vpn_blocks_phone_skipped)
                    reserve.clear()
                    val retry = castableState(handedOver, cache, reserve, ::showSkipped)
                    awaitQueue(retry.mediaItems)
                    retry.setToPlayer(player)
                    watch(handedOver)
                }
            }
        }

        fun onLoadFailed() {
            val handedOver = handOver.state ?: return
            queueWatch.stop()
            val failed = handedOver.mediaItems.getOrNull(handedOver.currentMediaItemIndex)?.let(cache::get)
            val failedSource = failed?.sourceId
            // Only when the receiver loads from the phone (its own files and relayed streams): a server the receiver can't
            // reach has nothing to do with the phone's VPN.
            val behindVpn = failed?.viaPhone == true && phone.receiverBehindVpn()
            if (failedSource != null && cache.exclude(failedSource)) {
                retryElsewhere(handedOver, failedSource, behindVpn)
            } else {
                rescue(handedOver, behindVpn)
            }
        }
        stopQueueWatch = queueWatch::stop
        val timeout = Runnable { if (queueWatch.onTimeout(player.mediaItemCount) && isRemote()) onLoadFailed() }
        watch = { state ->
            handler.removeCallbacks(timeout)
            queueWatch.start(state.mediaItems.map { it.mediaId })
            // The state before sending (when connecting: empty) already counts.
            queueWatch.onItems(itemIds())
            handler.postDelayed(timeout, QUEUE_WATCH_MS)
        }
        watchQueue = { state ->
            awaitQueue(state.mediaItems)
            // Whatever didn't fit into the message is in the reserve (just newly set); everything goes back to the phone.
            val whole = if (reserve.isEmpty()) {
                state
            } else {
                val (all, index) = reserve.complete(state.mediaItems, state.currentMediaItemIndex)
                state.buildUpon().setMediaItems(all).setCurrentMediaItemIndex(index).build()
            }
            handOver.state = sentWithOrder(whole, handOver.startedOrder)
            handOver.startedOrder = null
            handOver.restoredOrder = null
            handOver.switchedOrder = null
            // The list order for the rejoin is the new queue's now.
            scheduleReserveSave()
            handOver.state?.let { watch(it) }
        }
        player.addListener(object : Player.Listener {
            override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) {
                handler.removeCallbacks(timeout)
                queueWatch.stop()
                val handedOver = handOver.state
                if (isRemote() && handedOver != null) watch(handedOver)
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (!queueWatch.isWatching || !isRemote()) return
                if (queueWatch.onItems(itemIds())) {
                    handler.removeCallbacks(timeout)
                    onLoadFailed()
                }
            }
        })
    }

    /** Stays until dismissed: the user has to act in the VPN app (review2 9.8). */
    private fun showVpnHint(@StringRes text: Int) {
        snackbars.show(SnackbarMessage(appContext.getString(text), duration = SnackbarDuration.Indefinite, keep = true))
    }

    /** Main thread. */
    private fun showSkipped(skipped: Int, total: Int) {
        if (skipped <= 0) return
        val text = if (skipped == total) {
            appContext.resources.getQuantityString(R.plurals.cast_nothing_castable, total)
        } else {
            appContext.resources.getQuantityString(R.plurals.cast_skipped_local, skipped, skipped)
        }
        snackbars.show(text, SnackbarDuration.Long)
    }

    companion object {
        const val MAX_REMOTE_QUEUE = 50
        private const val REFILL_BELOW = 15
        private const val REFILL_CHUNK = 25
        private const val QUEUE_WATCH_MS = 20_000L

        /** For this long after switching to a rejoined session its receiver may still have to report its titles. */
        private const val REJOINED_QUEUE_MS = 10_000L

        /** For this long after a rejoin the held-back titles wait for the receiver to report its window. */
        private const val REJOINED_RESERVE_MS = 30_000L

        /** For this long after a seek it may still be unconfirmed by the receiver. */
        private const val SEEK_SETTLE_MS = 2_000L

        /** At the latest then, held-back seeks run, even without a report from the receiver. */
        private const val REMOVAL_TIMEOUT_MS = 3_000L

        /** Without a report of a chunk by then, it goes again (the receiver reports one within half a second, measured 2026-12-15). */
        private const val INSERTION_TIMEOUT_MS = 5_000L

        /** At the latest then, seeks and queue changes run again after the receiver's titles went out once more. */
        private const val RESEND_TIMEOUT_MS = 8_000L

        /** A song that starts this much before where it was to start hasn't taken the position. */
        private const val MISSED_START_MS = 3_000L

        /** A song broken off before this position was restarted. */
        private const val FROM_START_MS = 1_000L

        /** A restarted song broken off again within this time doesn't play converted. */
        private const val RESTART_AGAIN_MS = 10_000L

        /** For this long after a chunk sent twice was reported, a second copy of it may still show up. */
        private const val RESENT_WATCH_MS = 30_000L

        /** A shuffle switch waits for the next title if the current one ends this soon. */
        private const val SWITCH_END_MARGIN_MS = 5_000L

        /** How often the reorder's removal goes out before the titles keep their order. */
        private const val MAX_REORDER_ATTEMPTS = 3
        private const val SNAPSHOT_MS = 5_000L
        private const val TAG = "CastSession"
    }
}

/**
 * The whole queue while casting as the phone gets it back on switching to it ([CastTransferCallback]): the receiver's [window]
 * with the held-back titles of [reserve] around it (in list order again after "repeat all" rotated it), and with [shuffledFrom]
 * (the queue handed over with shuffle on) in that list order, since the receiver got it shuffled. Returns the list and the index of
 * [windowIndex] in it.
 */
internal fun <T> queueAsOnPhone(
    window: List<T>,
    windowIndex: Int,
    reserve: QueueReserve<T>,
    shuffledFrom: List<T>?,
    keyOf: (T) -> Any?,
): Pair<List<T>, Int> {
    val (all, index) = reserve.complete(window, windowIndex)
    return if (shuffledFrom != null) restoreOrder(all, index, shuffledFrom, keyOf) else all to index
}

/**
 * What goes to the receiver from state [state]: only songs it can load (addresses prepared in [cache]), at most
 * [CastSessionPlayerFactory.MAX_REMOTE_QUEUE] around the current one; the rest goes into the [reserve]. The receiver knows
 * no shuffle: with shuffle the titles go in [playOrder], the phone's playback order (indices into the queue, [playOrderOf]), from the
 * current one on, and those played before it into the reserve before the window ([playOrderWindow], `music_improvements.md` B3);
 * without one the current song goes first and the others follow in random order ([queueWindow], review E11).
 * Reports skipped songs via [onSkipped].
 */
@OptIn(UnstableApi::class)
private fun castableState(
    state: PlayerTransferState,
    cache: CastMediaCache,
    reserve: QueueReserve<MediaItem>,
    onSkipped: (skipped: Int, total: Int) -> Unit,
    playOrder: List<Int>? = null,
): PlayerTransferState {
    val items = state.mediaItems
    val castable = items.indices.filter { cache.isCastable(items[it]) }
    val shuffle = state.shuffleModeEnabled
    if (castable.size == items.size && items.size <= CastSessionPlayerFactory.MAX_REMOTE_QUEUE && !shuffle) return state
    onSkipped(items.size - castable.size, items.size)
    if (castable.isEmpty()) {
        return state.buildUpon().setMediaItems(emptyList()).setCurrentMediaItemIndex(C.INDEX_UNSET).build()
    }
    val current = state.currentMediaItemIndex
    val startInCastable = castable.indexOfFirst { it >= current }.takeIf { it >= 0 } ?: 0
    val inPlayOrder = playOrder?.takeIf { shuffle && it.size == items.size }?.let { order ->
        playOrderWindow(order, current, CastSessionPlayerFactory.MAX_REMOTE_QUEUE) { cache.isCastable(items[it]) }
    }
    val window = inPlayOrder?.takeIf { it.items.isNotEmpty() }
        ?: queueWindow(castable, startInCastable, CastSessionPlayerFactory.MAX_REMOTE_QUEUE, shuffle)
    reserve.reset(window.before.map(items::get), window.after.map(items::get))
    return state.buildUpon()
        .setMediaItems(window.items.map(items::get))
        .setCurrentMediaItemIndex(window.startIndex)
        .apply { if (window.items[window.startIndex] != current) setCurrentPosition(0) }
        .build()
}

/** This state's queue in the list order of [original] ([restoreOrder]). */
@OptIn(UnstableApi::class)
private fun PlayerTransferState.inOrderOf(original: List<MediaItem>): PlayerTransferState {
    val (items, index) = restoreOrder(mediaItems, currentMediaItemIndex, original) { it.mediaId }
    return buildUpon().setMediaItems(items).setCurrentMediaItemIndex(index).build()
}

/**
 * What [HandOver.state] keeps of a queue set while casting: [sent] (with the held-back titles) as it is, but if it was started with
 * shuffle ([startedOrder], its list order) in that order with shuffle on, as at the handover, since the receiver got it shuffled (C3).
 * A [startedOrder] with other titles belongs to a start that never went out.
 */
@OptIn(UnstableApi::class)
internal fun sentWithOrder(sent: PlayerTransferState, startedOrder: List<MediaItem>?): PlayerTransferState {
    val order = startedOrder?.takeIf { sameTitles(it, sent.mediaItems) } ?: return sent
    return sent.inOrderOf(order).buildUpon().setShuffleModeEnabled(true).build()
}

/** Whether [a] and [b] hold the same titles (by media ID), in any order. */
private fun sameTitles(a: List<MediaItem>, b: List<MediaItem>): Boolean =
    a.size == b.size && a.map { it.mediaId }.sorted() == b.map { it.mediaId }.sorted()

/** Ascending indices as contiguous ranges. */
private fun List<Int>.ranges(): List<IntRange> {
    val ranges = mutableListOf<IntRange>()
    for (index in this) {
        val last = ranges.lastOrNull()
        if (last != null && last.last + 1 == index) ranges[ranges.lastIndex] = last.first..index else ranges += index..index
    }
    return ranges
}

/**
 * Until when (wall clock) [player] will probably play its queue: the rest of the current title and all following ones
 * at the current speed; one day with repeat. `null` if it isn't playing or the duration is unknown.
 */
private fun playingUntil(player: Player): Long? {
    if (!player.isPlaying || player.duration == C.TIME_UNSET) return null
    val now = System.currentTimeMillis()
    if (player.repeatMode != Player.REPEAT_MODE_OFF) return now + 24 * 60 * 60_000L
    val timeline = player.currentTimeline
    val window = Timeline.Window()
    var remainingMs = (player.duration - player.currentPosition).coerceAtLeast(0)
    for (index in player.currentMediaItemIndex + 1 until timeline.windowCount) {
        val durationMs = timeline.getWindow(index, window).durationMs
        if (durationMs != C.TIME_UNSET) remainingMs += durationMs
    }
    return now + (remainingMs / player.playbackParameters.speed).toLong()
}

/**
 * [state]: what was last sent to the receiver (only if not empty). [rescue]: after a failed
 * load – the queue is restored from this when switching back to the phone. [lastRemote]: the receiver's last
 * state with a queue, in case another app takes it over. [resuming]: the app rejoins after a
 * restart ([CastRejoin]) – the receiver then keeps its state. [checkRejoin]: when the session starts, check
 * whether it's the previous one; unlike [resuming] this doesn't reset `transferState`. [rejected]: that turned out to be a
 * different session; the phone keeps its state. [phoneShuffle]: shuffle on the phone at handover; the cast player
 * has none and returns "off", so this value applies again when switching back; a music queue started while casting sets it
 * ([SessionPlayerFactory.onRemoteMusicQueue]). [restoredOrder]: after a rejoin the queue's list order from before the restart (only
 * media IDs, see [SavedReserve]), as long as no new queue sets [state]. [startedOrder]: the list order of a music queue just started
 * with shuffle while casting, until the player reports it as sent and it becomes [state]. [requestedShuffle]: the shuffle the app's
 * music start on its way asked for ([SessionPlayerFactory.setRemoteShuffle]), until the session takes it for that start.
 * [switchedOrder]: the queue's list order since shuffle was switched while casting; the receiver's order is no longer the list's, also
 * with shuffle off now, until a new queue.
 */
@OptIn(UnstableApi::class)
private class HandOver {
    @Volatile var phoneShuffle: Boolean? = null
    @Volatile var requestedShuffle: Boolean? = null
    @Volatile var startedOrder: List<MediaItem>? = null
    @Volatile var resuming = false
    @Volatile var checkRejoin = false
    @Volatile var rejected = false
    @Volatile var state: PlayerTransferState? = null
    @Volatile var rescue: PlayerTransferState? = null
    @Volatile var lastRemote: PlayerTransferState? = null
    @Volatile var restoredOrder: List<MediaItem>? = null
    @Volatile var switchedOrder: List<MediaItem>? = null

    /** The queue's list order: after a shuffle switch the one it saw, else the one handed over, or after a rejoin the one from before. */
    fun listOrder(): List<MediaItem>? = switchedOrder ?: state?.mediaItems ?: restoredOrder
}

/**
 * [saved]: held back from the receiver before the restart; [items]: their queue items, once loaded; [waitLogged]: waiting for the
 * receiver to describe all its titles has been logged.
 */
private class RejoinedReserve(val saved: SavedReserve) {
    var items: Map<String, MediaItem>? = null
    var waitLogged = false
}

/**
 * Titles leaving the receiver: [uids] are their receiver item IDs, [played] what goes before the window once they are reported gone.
 * [timedOut]: unreported for too long; seeks run again and the next removal replaces it.
 */
private class Removal(val uids: List<Any>, val played: List<MediaItem>) {
    var timedOut = false
}

/**
 * A chunk sent to the receiver while it held the item IDs [known]; reported once one of [items] shows up under a new one.
 * [timedOut]: unreported for too long; seeks run again and the refill sends the chunk again, a late report still counts.
 * [resent]: sent again after such a timeout, so the receiver may end up with the titles twice ([ResentChunk]).
 */
private class Insertion(val items: List<MediaItem>, val known: Set<Any>, val resent: Boolean = false) {
    var timedOut = false
}

/**
 * The receiver's titles going to it once more; [first]: media ID of the one it starts with, once out, [known]: its item IDs before,
 * [positionMs]: where that one starts. [reloads]: it goes on with the song it had ([CastSessionPlayerFactory.reloadBrokenOff]).
 */
private class Resend(val reloads: Boolean) {
    var first: String? = null
    var known: Set<Any> = emptySet()
    var positionMs = 0L

    /** Whether [itemId] is one of the titles sent again: under an ID the receiver didn't hold before. */
    fun isReported(itemId: Int?): Boolean = first != null && itemId != null && itemId !in known
}

/** The song [mediaId] went to the receiver again at [atMs] (`elapsedRealtime`) because it had broken it off. */
private class Reload(val mediaId: String, val atMs: Long)

/** The receiver's queue as it reported it. */
private fun Timeline.remoteTitles(): List<RemoteTitle> {
    val window = Timeline.Window()
    return List(windowCount) { index -> getWindow(index, window).let { RemoteTitle(it.uid, it.mediaItem.mediaId) } }
}

/**
 * A shuffle switch while casting: shuffle turned [on] or off, [listOrder] the queue in list order with the current title at [listIndex]
 * when it started, [items] the receiver's other titles by item ID, leaving it in [runs] (before and after the current one), the first
 * with [removal]; [attempts]: how often the first run went out.
 */
private class Reorder(
    val on: Boolean,
    val listOrder: List<MediaItem>,
    val listIndex: Int,
    val items: Map<Any, MediaItem>,
    val runs: ArrayDeque<List<Any>>,
) {
    var removal: Removal? = null
    var attempts = 0
}

/**
 * What goes back from the receiver to the phone: [rebuild] rebuilds entries without an address on the phone (books and episodes after
 * an app restart, see [SpokenItemRebuilder]); whatever still has none after that is dropped, as with
 * `TransferCallback.DEFAULT` (foreign session).
 */
@OptIn(UnstableApi::class)
internal fun PlayerTransferState.playableOnPhone(rebuild: (List<MediaItem>) -> List<MediaItem>): PlayerTransferState {
    val items = rebuild(mediaItems)
    val playable = items.indices.filter { items[it].localConfiguration?.uri.let { uri -> uri != null && uri != Uri.EMPTY } }
    if (playable.size == items.size) return buildUpon().setMediaItems(items).build()
    val current = currentMediaItemIndex
    val index = when {
        playable.isEmpty() -> C.INDEX_UNSET
        else -> playable.indexOfFirst { it >= current }.takeIf { it >= 0 } ?: (playable.size - 1)
    }
    return buildUpon()
        .setMediaItems(playable.map(items::get))
        .setCurrentMediaItemIndex(index)
        .apply { if (current !in playable) setCurrentPosition(0) }
        .build()
}

/** Hands only songs with a server source to the receiver; everything the phone can play goes back to the phone. */
@OptIn(UnstableApi::class)
private class CastTransferCallback(
    private val cache: CastMediaCache,
    private val handOver: HandOver,
    private val reserve: QueueReserve<MediaItem>,
    private val rebuild: (List<MediaItem>) -> List<MediaItem>,
    private val onSkipped: (skipped: Int, total: Int) -> Unit,
    /** What goes to the receiver as the queue (window without reserve). */
    private val onSent: (List<MediaItem>) -> Unit,
    /**
     * The app has rejoined a running session ([HandOver.resuming]); sets [HandOver.phoneShuffle] afterwards. The parameter: whether
     * the phone was playing at that moment.
     */
    private val onRejoined: (phonePlaying: Boolean) -> Unit,
) : CastPlayer.TransferCallback {

    override fun transferState(sourcePlayer: Player, targetPlayer: Player) {
        if (targetPlayer !is RemoteCastPlayer && handOver.rejected) {
            // The local player was only paused during the switch and still has its queue.
            handOver.rejected = false
            handOver.resuming = false
            return
        }
        if (targetPlayer !is RemoteCastPlayer) {
            val rescue = handOver.rescue
            val lastRemote = handOver.lastRemote
            val listOrder = handOver.listOrder()
            handOver.state = null
            handOver.rescue = null
            handOver.lastRemote = null
            handOver.restoredOrder = null
            handOver.startedOrder = null
            // Reordered by a shuffle switch: the receiver's order isn't the list's, also with shuffle off.
            val reordered = handOver.switchedOrder != null
            handOver.switchedOrder = null
            val remaining = reserve.takeUnless { it.isEmpty() }
            val source = PlayerTransferState.fromPlayer(sourcePlayer)
            // Empty because another app has taken over the receiver: the last state returns to the phone paused.
            val takenOver = source.mediaItems.isEmpty() && lastRemote != null
            val state = if (takenOver) lastRemote.buildUpon().setPlayWhenReady(false).build() else source
            val back = if (rescue != null) {
                rescue.buildUpon().setPlayWhenReady(false).build()
            } else if (remaining != null) {
                val (all, index) = remaining.complete(state.mediaItems, state.currentMediaItemIndex)
                state.buildUpon().setMediaItems(all).setCurrentMediaItemIndex(index).build()
            } else {
                state
            }
            // Music only: a book or episode started while casting plays without shuffle.
            val shuffle = handOver.phoneShuffle
            handOver.phoneShuffle = null
            val music = back.mediaItems.getOrNull(back.currentMediaItemIndex)?.songId != null
            // With shuffle the receiver got a shuffled list ([castableState]); the phone gets its list order back.
            val ordered = if ((shuffle == true || reordered) && music && listOrder != null) back.inOrderOf(listOrder) else back
            val withShuffle = if (shuffle != null && music) ordered.buildUpon().setShuffleModeEnabled(shuffle).build() else ordered
            withShuffle.playableOnPhone(rebuild).setToPlayer(targetPlayer)
            reserve.clear()
            return
        }
        val state = PlayerTransferState.fromPlayer(sourcePlayer)
        handOver.rescue = null
        handOver.lastRemote = null
        handOver.restoredOrder = null
        handOver.startedOrder = null
        handOver.switchedOrder = null
        reserve.clear()
        // Rejoined: the receiver keeps playing what it has. The phone's queue (empty after the restart
        // or an older state) would otherwise replace or pause it.
        if (handOver.resuming || handOver.rejected) {
            handOver.phoneShuffle = null
            if (handOver.resuming) onRejoined(state.playWhenReady && !handOver.rejected)
            handOver.resuming = false
            handOver.state = null
            onSent(emptyList())
            return
        }
        handOver.phoneShuffle = state.shuffleModeEnabled
        handOver.state = state.takeIf { it.mediaItems.isNotEmpty() }
        cache.prepareBlocking(state.mediaItems.mapNotNull { it.songId })
        // With shuffle the receiver continues in the phone's order (smart shuffle included), not in a new random one.
        val playOrder = if (state.shuffleModeEnabled) playOrderOf(sourcePlayer.currentTimeline) else null
        val sent = castableState(state, cache, reserve, onSkipped, playOrder)
        onSent(sent.mediaItems)
        sent.setToPlayer(targetPlayer)
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface CastModule {
    @Binds
    fun bindSessionPlayerFactory(factory: CastSessionPlayerFactory): SessionPlayerFactory

    @Binds
    fun bindPhoneCastServer(server: PhoneMediaServer): PhoneCastServer
}

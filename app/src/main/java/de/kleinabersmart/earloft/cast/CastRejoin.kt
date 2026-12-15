package de.kleinabersmart.earloft.cast

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.playback.QueueReserve
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.media3.common.Player
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * After a restart, rejoins the app to a cast session that was still running when the process ended. The Cast library
 * can't do that: with the system output switcher, Play services end the session when the process dies, but the receiver
 * keeps playing (seen on the device, 2026-11-13).
 *
 * For this, [remember] stores device and session while casting, and [keepUntil] until when the receiver will probably
 * still be playing its queue; a regular end ([forget]) clears both. When the player starts,
 * [select] looks for the device (at most [DISCOVERY_MS], see [findNowOrInForeground]), but only up to that point in time, and selects it only if the
 * remembered session is still running there ([CastReceiverStatus]): selecting launches our app on the receiver and displaces
 * another one that may be running there by now; detaching afterwards would end the receiver too. [CastSessionPlayerFactory] still
 * checks with [isOurs] after connecting whether it is the remembered session, and detaches otherwise (one it started itself
 * is ended in the process).
 *
 * The receiver only holds a window of a long queue; [keepReserve] stores the titles held back from it, so a rejoined session gets
 * them back ([takeReserve]) instead of ending after the window (2026-12-15).
 */
@Singleton
internal class CastRejoin @Inject constructor(@param:ApplicationContext private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private var attempted = false
    private var writtenUntil = 0L

    /** The session open when the process last ended, while [select] is looking for it or the app is rejoining. */
    var pending: Saved? = null
        private set

    /** What [Saved.reserve] held once [isOurs] confirmed the rejoined session, until [takeReserve]. */
    private var rejoinedReserve: SavedReserve? = null

    /** Read before anything of this process can write it ([keepReserve]): a new queue on the phone would clear it. */
    private val reserveAtStart: String? = prefs.getString(KEY_RESERVE, null)

    fun remember(session: CastSession, sessionId: String) {
        val deviceId = session.castDevice?.deviceId ?: return
        writtenUntil = System.currentTimeMillis() + IDLE_GRACE_MS
        prefs.edit { putString(KEY_DEVICE, deviceId).putString(KEY_SESSION, sessionId).putLong(KEY_UNTIL, writtenUntil) }
    }

    /**
     * Main thread. The receiver will probably play until [playingUntilMs] (wall clock; `null`: paused or without
     * a queue). After that, rejoining is still worthwhile for [IDLE_GRACE_MS], then it shuts down by itself.
     */
    fun keepUntil(playingUntilMs: Long?) {
        if (!prefs.contains(KEY_SESSION)) return
        val until = (playingUntilMs ?: System.currentTimeMillis()) + IDLE_GRACE_MS
        // Write at most about once per minute; the value barely shifts during playback.
        if (kotlin.math.abs(until - writtenUntil) < WRITE_STEP_MS) return
        writtenUntil = until
        prefs.edit { putLong(KEY_UNTIL, until) }
    }

    fun forget() = prefs.edit { clear() }

    /**
     * Main thread. The titles held back from the receiver right now (`null`: none). Written right away (the process may end any time);
     * [forget] clears them with the session.
     */
    fun keepReserve(reserve: SavedReserve?) {
        prefs.edit {
            if (reserve == null) remove(KEY_RESERVE) else putString(KEY_RESERVE, reserve.encode())
        }
    }

    /** Main thread. Whether [sessionId] is the remembered session; ends the attempt. */
    fun isOurs(sessionId: String): Boolean {
        val saved = pending ?: return false
        pending = null
        val ours = saved.sessionId == sessionId
        rejoinedReserve = saved.reserve.takeIf { ours }
        return ours
    }

    /** Main thread. The titles held back from the receiver when the process ended, once the session is confirmed ([isOurs]); once. */
    fun takeReserve(): SavedReserve? = rejoinedReserve.also { rejoinedReserve = null }

    /**
     * Main thread. Whether the [session] currently starting is the rejoin (between [select] and the result). If someone
     * picks a different device themselves in the meantime, the attempt is over.
     */
    fun isRejoining(session: CastSession): Boolean {
        val saved = pending ?: return false
        if (session.castDevice?.deviceId == saved.deviceId) return true
        pending = null
        return false
    }

    /**
     * Main thread. Once per process: looks for the remembered device and selects it if the remembered session is still running there.
     * [phonePlaying]: whether the phone plays itself; waiting for the app to be opened ends with that ([awaitOpened]).
     */
    suspend fun select(phonePlaying: Flow<Boolean> = flowOf(false)) {
        if (attempted) return
        attempted = true
        val deviceId = prefs.getString(KEY_DEVICE, null) ?: return
        val sessionId = prefs.getString(KEY_SESSION, null) ?: return
        val reserve = reserveAtStart?.let(SavedReserve::decode)
        if (System.currentTimeMillis() > prefs.getLong(KEY_UNTIL, 0)) {
            Log.i(TAG, "Last session is probably over, not rejoining")
            forget()
            return
        }
        val castContext = awaitCastContext() ?: return
        val selector = castContext.mergedSelector ?: return
        val router = MediaRouter.getInstance(context)
        // If a session is already running or someone has picked a device themselves, leave it at that.
        fun busy() = castContext.sessionManager.currentCastSession != null || router.selectedRoute.matchesSelector(selector)
        fun isSaved(route: MediaRouter.RouteInfo) = CastDevice.getFromBundle(route.extras)?.deviceId == deviceId &&
            route.isEnabled && route.matchesSelector(selector)
        fun expired() = System.currentTimeMillis() > prefs.getLong(KEY_UNTIL, 0)
        if (busy()) return
        val lifecycle = ProcessLifecycleOwner.get().lifecycle
        var gaveUp = false
        val route = findNowOrInForeground(
            inForeground = { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
            awaitForeground = {
                Log.i(TAG, "Device of the last session not found in the background, looking again once the app is opened")
                val opened = awaitOpened(
                    opened = lifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.STARTED) },
                    phonePlaying = phonePlaying,
                    timeoutMs = prefs.getLong(KEY_UNTIL, 0) - System.currentTimeMillis(),
                )
                if (!opened) gaveUp = true
            },
        ) {
            if (gaveUp || busy() || expired()) null else router.routes.firstOrNull(::isSaved) ?: discover(router, selector, ::isSaved)
        }
        // A session started in the meantime remembers itself; clearing now would forget it.
        if (busy()) return
        val over = expired()
        forget()
        if (route == null) {
            Log.i(
                TAG,
                when {
                    over -> "Last session is probably over, not rejoining"
                    gaveUp -> "The phone plays itself, not rejoining"
                    else -> "Device of the last session not found"
                },
            )
            return
        }
        val running = CastDevice.getFromBundle(route.extras)?.let { CastReceiverStatus.sessionIds(it) }
        if (running == null || sessionId !in running) {
            Log.i(TAG, "The last session no longer runs on ${route.name} (${running ?: "status unknown"}), not rejoining")
            return
        }
        if (busy()) return
        Log.i(TAG, "Rejoining ${route.name}")
        val selected = Saved(deviceId, sessionId, reserve)
        pending = selected
        router.selectRoute(route)
        // If selecting doesn't result in a session (route rejected without feedback), the attempt ends here;
        // otherwise it would take any later, user-chosen session for the rejoin.
        delay(JOIN_MS)
        if (pending === selected) pending = null
    }

    private suspend fun discover(
        router: MediaRouter,
        selector: MediaRouteSelector,
        isSaved: (MediaRouter.RouteInfo) -> Boolean,
    ): MediaRouter.RouteInfo? {
        val found = CompletableDeferred<MediaRouter.RouteInfo>()
        val callback = object : MediaRouter.Callback() {
            override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = check(route)
            override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = check(route)
            fun check(route: MediaRouter.RouteInfo) {
                if (isSaved(route)) found.complete(route)
            }
        }
        router.addCallback(selector, callback, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
        return try {
            withTimeoutOrNull(DISCOVERY_MS) { found.await() }
        } finally {
            router.removeCallback(callback)
        }
    }

    /** Main thread. The attempt failed (connecting failed) or the session has ended. */
    fun failed() {
        pending = null
    }

    private suspend fun awaitCastContext(): CastContext? {
        repeat(CONTEXT_TRIES) {
            CastContext.getSharedInstance()?.let { return it }
            delay(CONTEXT_POLL_MS)
        }
        return null
    }

    /** [reserve]: the titles held back from the receiver ([keepReserve]). */
    data class Saved(val deviceId: String, val sessionId: String, val reserve: SavedReserve? = null)

    private companion object {
        const val PREFS = "cast_rejoin"
        const val KEY_DEVICE = "device"
        const val KEY_SESSION = "session"
        const val KEY_UNTIL = "until"
        const val KEY_RESERVE = "reserve"
        const val DISCOVERY_MS = 15_000L
        const val JOIN_MS = 30_000L

        /** Roughly how long a receiver stays in the app without playback before it shuts down. */
        const val IDLE_GRACE_MS = 10 * 60_000L
        const val WRITE_STEP_MS = 60_000L
        const val CONTEXT_TRIES = 20
        const val CONTEXT_POLL_MS = 250L
        const val TAG = "CastRejoin"
    }
}

/**
 * [find] once; if that started while the app was in the background and found nothing, once more as soon as it is opened. Route
 * discovery found nothing within 15 s for an app restarted in the background (sticky playback service, no activity), but did
 * within 2 s in the foreground (seen on the device, 2026-11-28). Forgetting the session then would have lost the rejoin for good.
 * Whether it was in the background counts from the start: opened only during the last seconds of the search, it may not have had
 * enough time in the foreground.
 */
/**
 * Waits until the app is [opened]; `false` if the phone starts playing itself first, or [timeoutMs] pass (the remembered session is
 * then probably over). Hours may pass before the app is opened: by then the user may be listening on the phone, and rejoining
 * would take that over (review5 8.16 C2).
 */
internal suspend fun awaitOpened(opened: Flow<Boolean>, phonePlaying: Flow<Boolean>, timeoutMs: Long): Boolean =
    withTimeoutOrNull(timeoutMs.coerceAtLeast(0)) {
        merge(opened.filter { it }.map { true }, phonePlaying.filter { it }.map { false }).first()
    } ?: false

/**
 * Whether the phone has played by itself since the process started, across every player the service creates (review6 X16). The
 * rejoin waits once per process ([CastRejoin.select]) and may wait longer than the service and its player live: Android ends an idle
 * background service while the process lives on, and "Play" on the headset then starts a new service with a new player. A play there
 * must still end that wait; listening only to the first, released player would rejoin the receiver once the app is opened.
 */
internal class PlayedOnPhone {
    private val played = MutableStateFlow(false)

    /** `true` once a followed player has played; never falls back. */
    val changes: Flow<Boolean> get() = played

    /** On the player's thread. Follows [player] until it plays; cancel the returned job when the player is released. */
    fun follow(scope: CoroutineScope, player: Player): Job = scope.launch {
        player.isPlayingChanges().first { it }
        played.value = true
    }
}

/** Main thread: [Player.isPlaying] now and on every change. */
internal fun Player.isPlayingChanges(): Flow<Boolean> = callbackFlow {
    val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            trySend(isPlaying)
        }
    }
    trySend(isPlaying)
    addListener(listener)
    awaitClose { removeListener(listener) }
}

internal suspend fun <T : Any> findNowOrInForeground(
    inForeground: () -> Boolean,
    awaitForeground: suspend () -> Unit,
    find: suspend () -> T?,
): T? {
    val startedInForeground = inForeground()
    find()?.let { return it }
    if (startedInForeground) return null
    awaitForeground()
    return find()
}

/**
 * The titles held back from the cast receiver ([QueueReserve]) by media ID, and with shuffle the queue's list order ([listOrder]):
 * the receiver got it shuffled, and the phone gets the list order back (`restoreOrder`).
 */
internal data class SavedReserve(val reserve: QueueReserve.Snapshot<String>, val listOrder: List<String>? = null) {

    fun encode(): String = JSONObject().apply {
        put(BEFORE, JSONArray(reserve.before))
        put(AFTER, JSONArray(reserve.after))
        if (reserve.rotated) {
            put(LIST_START, reserve.listStart as? String ?: JSONObject.NULL)
            put(ROTATED_BY, reserve.rotatedBy)
        }
        listOrder?.let { put(LIST_ORDER, JSONArray(it)) }
    }.toString()

    companion object {
        private const val BEFORE = "before"
        private const val AFTER = "after"
        private const val LIST_START = "listStart"
        private const val ROTATED_BY = "rotatedBy"
        private const val LIST_ORDER = "listOrder"

        /** `null` if [text] isn't one ([encode]). */
        fun decode(text: String): SavedReserve? = try {
            val json = JSONObject(text)
            val rotated = json.has(ROTATED_BY)
            SavedReserve(
                QueueReserve.Snapshot(
                    before = json.getJSONArray(BEFORE).strings(),
                    after = json.getJSONArray(AFTER).strings(),
                    listStart = if (rotated && !json.isNull(LIST_START)) json.getString(LIST_START) else null,
                    rotated = rotated,
                    rotatedBy = if (rotated) json.getInt(ROTATED_BY) else 0,
                ),
                listOrder = json.optJSONArray(LIST_ORDER)?.strings(),
            )
        } catch (e: JSONException) {
            Log.w("CastRejoin", "Saved reserve unreadable", e)
            null
        }

        private fun JSONArray.strings(): List<String> = List(length(), ::getString)
    }
}

package de.kleinabersmart.earloft.automotive.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Base64
import android.util.Log
import dagger.hilt.android.AndroidEntryPoint
import de.kleinabersmart.earloft.core.data.podcast.PodcastRepository
import de.kleinabersmart.earloft.core.data.repository.ServerRepository
import de.kleinabersmart.earloft.core.data.sync.LibraryRefresher
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Debug builds only: sets up a server or a subscription in the car app before it has screens of its own (concept 18.6, stage 1).
 * Only the shell may send it (permission `DUMP`). The password comes base64-encoded, so the shell doesn't mangle special characters:
 *
 * `adb shell am broadcast -a de.kleinabersmart.earloft.debug.ADD_SERVER -p de.kleinabersmart.earloft.debug
 *   --es type SUBSONIC --es name Navidrome --es url https://… --es user … --es password_b64 …`
 *
 * `adb shell am broadcast -a de.kleinabersmart.earloft.debug.SUBSCRIBE -p de.kleinabersmart.earloft.debug --es url https://…/feed.xml`
 */
@AndroidEntryPoint
class SeedReceiver : BroadcastReceiver() {

    @Inject lateinit var servers: ServerRepository

    @Inject lateinit var podcasts: PodcastRepository

    @Inject lateinit var libraryRefresher: LibraryRefresher

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    ACTION_ADD_SERVER -> addServer(intent)
                    ACTION_SUBSCRIBE -> intent.getStringExtra("url")?.let { url ->
                        Log.i(TAG, "Subscribe $url: ${podcasts.subscribe(url)}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Seeding failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun addServer(intent: Intent) {
        val type = SourceType.valueOf(intent.getStringExtra("type") ?: SourceType.SUBSONIC.name)
        val url = intent.getStringExtra("url") ?: return
        val password = intent.getStringExtra("password_b64")?.let { String(Base64.decode(it, Base64.DEFAULT)) }.orEmpty()
        val result = servers.addServer(
            type = type,
            name = intent.getStringExtra("name") ?: type.name,
            url = url,
            username = intent.getStringExtra("user").orEmpty(),
            password = password,
        )
        Log.i(TAG, "Add server $url: $result")
        libraryRefresher.refreshNow()
    }

    private companion object {
        const val TAG = "AutomotiveSeed"
        const val ACTION_ADD_SERVER = "de.kleinabersmart.earloft.debug.ADD_SERVER"
        const val ACTION_SUBSCRIBE = "de.kleinabersmart.earloft.debug.SUBSCRIBE"
    }
}

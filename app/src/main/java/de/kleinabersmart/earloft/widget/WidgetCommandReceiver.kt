package de.kleinabersmart.earloft.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import dagger.hilt.android.AndroidEntryPoint
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.playback.PlaybackConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Playback buttons of the widget, controlling the running service via the [PlaybackConnection].
 *
 * Not a Glance `actionRunCallback`: the buttons sit in a native row (`AndroidRemoteViews`), and Glance numbers the views of each
 * child there from the start again, so all buttons got the same view id and with it the same PendingIntent; the last button's
 * command won ("10 s back" skipped 30 s forward). Here each command has a data URI of its own, so each gets its own PendingIntent.
 */
@AndroidEntryPoint
class WidgetCommandReceiver : BroadcastReceiver() {

    @Inject lateinit var connection: PlaybackConnection

    @Inject @ApplicationScope lateinit var scope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        val command = intent.data?.lastPathSegment ?: return
        val pending = goAsync()
        scope.launch {
            try {
                when (command) {
                    PAUSE -> connection.pause()
                    NEXT -> connection.next()
                    PREVIOUS -> connection.previous()
                    SKIP_BACK -> connection.skipBack()
                    SKIP_FORWARD -> connection.skipForward()
                    RESUME_MUSIC -> connection.resumeMusic()
                    RESUME_BOOK -> intent.getLongExtra(EXTRA_BOOK_ID, -1).takeIf { it >= 0 }?.let { connection.playBook(it) }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val RESUME_MUSIC = "resume_music"
        const val RESUME_BOOK = "resume_book"
        const val PAUSE = "pause"
        const val NEXT = "next"
        const val PREVIOUS = "previous"
        const val SKIP_BACK = "skip_back"
        const val SKIP_FORWARD = "skip_forward"
        private const val EXTRA_BOOK_ID = "de.kleinabersmart.earloft.BOOK_ID"

        /** [command] for this receiver; the book's id is part of the URI too, so resuming two books are two PendingIntents. */
        fun intent(context: Context, command: String, bookId: Long? = null): Intent {
            val query = if (bookId != null) "?book=$bookId" else ""
            return Intent(context, WidgetCommandReceiver::class.java)
                .setData("earloft://widget/command/$command$query".toUri())
                .apply { if (bookId != null) putExtra(EXTRA_BOOK_ID, bookId) }
        }
    }
}

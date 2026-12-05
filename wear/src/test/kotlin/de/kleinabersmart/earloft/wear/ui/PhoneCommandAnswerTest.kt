package de.kleinabersmart.earloft.wear.ui

import de.kleinabersmart.earloft.core.playback.MixStart
import de.kleinabersmart.earloft.core.wearsync.Reply
import de.kleinabersmart.earloft.core.wearsync.WEAR_REMOTE_PROTOCOL
import de.kleinabersmart.earloft.core.wearsync.WearCodec
import de.kleinabersmart.earloft.core.wearsync.WearRemoteAction
import de.kleinabersmart.earloft.core.wearsync.WearRemoteCommand
import de.kleinabersmart.earloft.core.wearsync.WearRemoteCommandResult
import de.kleinabersmart.earloft.core.wearsync.WearRemoteOutcome
import de.kleinabersmart.earloft.core.wearsync.WearRemoteStateDto
import de.kleinabersmart.earloft.wear.R
import de.kleinabersmart.earloft.wear.sync.CommandAnswer
import de.kleinabersmart.earloft.wear.sync.commandAnswerOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The watch confirms a bookmark or a mix on the phone only after the phone's answer (review6 9.19 R14). */
class PhoneCommandAnswerTest {

    private fun answered(outcome: WearRemoteOutcome, count: Int = 0) =
        CommandAnswer.Answered(WearRemoteCommandResult("r", outcome, count))

    @Test
    fun `a bookmark counts as saved on the phone only when the phone stored it`() {
        assertEquals(BookmarkOutcome.ON_PHONE, bookmarkOutcomeOf(answered(WearRemoteOutcome.DONE)))
        // The phone plays no book any more, or it has no timeline for it.
        assertEquals(BookmarkOutcome.FAILED, bookmarkOutcomeOf(answered(WearRemoteOutcome.NOT_STARTED)))
        assertEquals(BookmarkOutcome.FAILED, bookmarkOutcomeOf(answered(WearRemoteOutcome.FAILED)))
        assertEquals(BookmarkOutcome.FAILED, bookmarkOutcomeOf(CommandAnswer.NotSent))
        assertEquals(BookmarkOutcome.NO_ANSWER, bookmarkOutcomeOf(CommandAnswer.NoAnswer))
    }

    @Test
    fun `a bookmark stored on the watch doesn't claim to be on the phone`() {
        assertEquals(R.string.player_bookmark_added, bookmarkToast(BookmarkOutcome.ON_PHONE))
        assertEquals(R.string.player_bookmark_saved, bookmarkToast(BookmarkOutcome.SAVED))
        assertEquals(R.string.remote_no_answer, bookmarkToast(BookmarkOutcome.NO_ANSWER))
    }

    @Test
    fun `the mix on the phone is reported as the phone built it`() {
        assertEquals(MixStart.Queued(12), phoneMixStartOf(answered(WearRemoteOutcome.DONE, 12)))
        assertEquals(MixStart.Empty, phoneMixStartOf(answered(WearRemoteOutcome.EMPTY)))
        assertEquals(MixStart.Failed, phoneMixStartOf(answered(WearRemoteOutcome.FAILED)))
        assertEquals(MixStart.NotStarted, phoneMixStartOf(answered(WearRemoteOutcome.NOT_STARTED)))
        assertEquals(MixStart.Failed, phoneMixStartOf(CommandAnswer.NotSent))
        assertNull(phoneMixStartOf(CommandAnswer.NoAnswer))
    }

    @Test
    fun `a command that never left the watch counts as not sent, not as unanswered`() {
        val result = WearRemoteCommandResult("r", WearRemoteOutcome.DONE)

        assertEquals(CommandAnswer.NotSent, commandAnswerOf(Reply.NotSent) { result })
        assertEquals(CommandAnswer.NoAnswer, commandAnswerOf(Reply.NoReply) { result })
        assertEquals(CommandAnswer.Answered(result), commandAnswerOf(Reply.Received(ByteArray(0))) { result })
        assertEquals(CommandAnswer.NoAnswer, commandAnswerOf(Reply.Received(ByteArray(0))) { null })
    }

    @Test
    fun `a phone that does not answer yet gets commands sent only, and the watch confirms them as before`() {
        // A phone from before the answers reports no protocol version (review7 O11).
        val old = WearCodec.decode<WearRemoteStateDto>("""{"hasMedia":true,"bookmarksSupported":true}""".encodeToByteArray())
        assertFalse(answersCommands(old))
        assertFalse(answersCommands(null))
        assertTrue(answersCommands(WearRemoteStateDto(hasMedia = true, protocolVersion = WEAR_REMOTE_PROTOCOL)))

        assertEquals(BookmarkOutcome.ON_PHONE, bookmarkOutcomeOf(CommandAnswer.SentOnly))
        assertEquals(MixStart.Queued(0), phoneMixStartOf(CommandAnswer.SentOnly))
    }

    @Test
    fun `a command without a request id reads as before`() {
        // What an older watch sends; the phone then answers nothing.
        val old = WearCodec.decode<WearRemoteCommand>(WearCodec.encode(WearRemoteCommand(WearRemoteAction.START_MIX)))
        assertNull(old.requestId)
        val asked = WearRemoteCommand(WearRemoteAction.ADD_BOOKMARK, requestId = "r")
        assertEquals(asked, WearCodec.decode<WearRemoteCommand>(WearCodec.encode(asked)))
    }
}

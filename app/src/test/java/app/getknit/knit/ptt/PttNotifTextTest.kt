package app.getknit.knit.ptt

import app.getknit.knit.R
import org.junit.Assert.assertEquals
import org.junit.Test

/** The armed notification's text for each link state: a press lost to a full connection table must ask for another one. */
class PttNotifTextTest {
    @Test
    fun `each state says what the user can do next`() {
        val said = PttLinkState.entries.associateWith(PttService::notifText)
        val waiting = R.string.ptt_notif_waiting
        assertEquals(
            mapOf(
                PttLinkState.IDLE to waiting,
                PttLinkState.DIALING to waiting,
                PttLinkState.WAITING to waiting,
                PttLinkState.NO_SLOT to R.string.ptt_notif_no_slot,
                PttLinkState.SLOT_FREED to R.string.ptt_notif_slot_freed,
                PttLinkState.CONNECTED to R.string.ptt_notif_connected,
                PttLinkState.NEEDS_PAIRING to R.string.ptt_notif_needs_pairing,
                PttLinkState.FAILED to R.string.ptt_notif_failed,
            ),
            said,
        )
    }
}

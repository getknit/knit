package app.getknit.knit.mesh

import app.getknit.knit.mesh.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ResendStamp]: the session-set contract §6, revisions 68, 80 and 147. */
class ResendStampTest {
    private val written = 1_000_000L

    /**
     * Toward a set peer a re-send carries the written time in `ot` whatever its age, a second after the write too: the
     * seal draws the frame's own stamp, and only a seal that goes outside the set takes the clock.
     */
    @Test
    fun aSetPeersReSendCarriesTheWrittenTimeWhateverItsAge() {
        assertEquals(ResendStamp(written + 1_000L, written), ResendStamp.of(written, written + 1_000L, inSet = true))
        val late = written + 72 * 3_600_000L
        assertEquals(ResendStamp(late, written), ResendStamp.of(written, late, inSet = true))
    }

    @Test
    fun aClassicalPeersCopyKeepsTheWrittenTimeAndCarriesNone() {
        val late = written + 72 * 3_600_000L
        assertEquals(ResendStamp(written, null), ResendStamp.of(written, late, inSet = false))
    }

    /** Revisions 80, 82, 86 and 87: lateness counts, `ot` alone doesn't. */
    @Test
    fun aReSendAlwaysCountsAndAFirstSendOnlyPastTheSkew() {
        val skew = Protocol.MAX_FUTURE_SKEW_MS
        assertTrue(ResendStamp.counts(written, written + 3_000L, firstSend = false))
        assertFalse("a first send that waited a few seconds", ResendStamp.counts(written, written + 3_000L, firstSend = true))
        assertFalse("at the skew exactly", ResendStamp.counts(written, written + skew, firstSend = true))
        assertTrue("past the skew", ResendStamp.counts(written, written + skew + 1, firstSend = true))
        assertFalse("at the skew the other way", ResendStamp.counts(written, written - skew, firstSend = true))
        assertTrue("past the skew the other way", ResendStamp.counts(written, written - skew - 1, firstSend = true))
    }
}

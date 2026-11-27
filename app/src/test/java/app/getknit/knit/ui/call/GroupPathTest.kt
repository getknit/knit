package app.getknit.knit.ui.call

import org.junit.Assert.assertEquals
import org.junit.Test

/** [groupPath]: a group session's way to its members, as a group frame goes (radios alone, one relay hop). */
class GroupPathTest {
    @Test
    fun theBestRadioWayToAnyMemberIsTheSessions() {
        assertEquals(TalkPath.WIFI_AWARE, groupPath(listOf(TalkPath.BLUETOOTH, TalkPath.WIFI_AWARE, TalkPath.FLOODED)))
        assertEquals(TalkPath.FLOODED, groupPath(listOf(TalkPath.NONE, TalkPath.FLOODED)))
    }

    @Test
    fun aMemberReachedOnlyByARelayOrADirectLinkIsNoWayForAGroupFrame() {
        // The 1:1 card's "Through the relay · cast" on a group burst (2026-11-25): a group frame is never cast.
        assertEquals(TalkPath.NONE, groupPath(listOf(TalkPath.SPOOL, TalkPath.CAST_UNSEEN, TalkPath.DIRECT_LINK)))
        assertEquals(TalkPath.NONE, groupPath(emptyList()))
    }

    @Test
    fun aFadingBluetoothLinkReadsAsBluetoothWithNoRelayBesideIt() {
        assertEquals(TalkPath.BLUETOOTH, groupPath(listOf(TalkPath.FADING, TalkPath.SPOOL)))
    }
}

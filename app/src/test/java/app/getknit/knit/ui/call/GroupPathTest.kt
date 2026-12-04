package app.getknit.knit.ui.call

import app.getknit.knit.call.TalkLink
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
    fun aMemberReachedOnlyByARelayOrADirectLinkIsNoWayForAGroupFrameThatIsNotCast() {
        // The 1:1 card's "Through the relay · cast" on a group burst (2026-11-25): without group casts a group frame is
        // never cast.
        assertEquals(TalkPath.NONE, groupPath(listOf(TalkPath.SPOOL, TalkPath.CAST_UNSEEN, TalkPath.DIRECT_LINK)))
        assertEquals(TalkPath.NONE, groupPath(emptyList()))
    }

    @Test
    fun aFadingBluetoothLinkReadsAsBluetoothWithNoRelayBesideIt() {
        assertEquals(TalkPath.BLUETOOTH, groupPath(listOf(TalkPath.FADING, TalkPath.SPOOL)))
    }

    @Test
    fun whereTheGroupCastsAMemberNoRadioReachesGoesThroughTheRelay() {
        // ADR 2026-12.f92p: heard in the call, the relay carries it; not heard yet, the cast goes to nobody we know of.
        assertEquals(TalkPath.SPOOL, groupPath(listOf(TalkPath.NONE, TalkPath.DIRECT_LINK), casts = true, heard = listOf(false, true)))
        assertEquals(TalkPath.CAST_UNSEEN, groupPath(listOf(TalkPath.SPOOL), casts = true, heard = listOf(false)))
        // A radio way is still the session's best.
        assertEquals(TalkPath.BLUETOOTH, groupPath(listOf(TalkPath.NONE, TalkPath.BLUETOOTH), casts = true, heard = listOf(true, true)))
    }

    @Test
    fun aGroupLinkIsTheRelayOnlyWhereTheGroupCasts() {
        assertEquals(TalkLink.SPOOL, groupLink(TalkLink.NONE, casts = true))
        assertEquals(TalkLink.SPOOL, groupLink(TalkLink.DIRECT_LINK, casts = true))
        assertEquals(TalkLink.NONE, groupLink(TalkLink.SPOOL, casts = false))
        assertEquals(TalkLink.NONE, groupLink(TalkLink.DIRECT_LINK, casts = false))
        assertEquals(TalkLink.DIRECT, groupLink(TalkLink.DIRECT, casts = true))
        assertEquals(TalkLink.MESH, groupLink(TalkLink.MESH, casts = false))
    }
}

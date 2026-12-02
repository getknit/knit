package app.getknit.knit.mesh.bluetooth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What Bluetooth audio does to the presence scan (#362): A2DP streaming bans every hunt and floors the scan; call audio
 * does both only while nobody is lost, and never floors a phone with no link. [OwnDrops] is the "lost" a call adds.
 */
class BtAudioPolicyTest {
    @Test
    fun streamingBansEveryHuntAndFloorsWhateverHolds() {
        assertTrue(BtAudioPolicy.bansHunt(BtAudioState.Streaming, lostWanted = true))
        assertTrue(BtAudioPolicy.bansHunt(BtAudioState.Streaming, lostWanted = false))
        assertTrue(BtAudioPolicy.floors(BtAudioState.Streaming, links = 2, lostWanted = true))
        assertTrue("A2DP's floor predates #362 and is kept", BtAudioPolicy.floors(BtAudioState.Streaming, links = 0, lostWanted = false))
    }

    @Test
    fun aCallKeepsTheHuntForALostPeer() {
        assertFalse("the SCO phone may be the dialer of the pair", BtAudioPolicy.bansHunt(BtAudioState.Call, lostWanted = true))
        assertTrue("the in-use hunt with nobody lost goes", BtAudioPolicy.bansHunt(BtAudioState.Call, lostWanted = false))
    }

    @Test
    fun aCallFloorsOnlyWithALinkAndNobodyLost() {
        assertTrue(BtAudioPolicy.floors(BtAudioState.Call, links = 2, lostWanted = false))
        assertFalse(BtAudioPolicy.floors(BtAudioState.Call, links = 2, lostWanted = true))
        assertFalse("zero links never floor", BtAudioPolicy.floors(BtAudioState.Call, links = 0, lostWanted = false))
    }

    @Test
    fun noAudioBansAndFloorsNothing() {
        listOf(BtAudioState.Idle, BtAudioState.Connected).forEach { audio ->
            assertFalse(BtAudioPolicy.bansHunt(audio, lostWanted = false))
            assertFalse(BtAudioPolicy.floors(audio, links = 3, lostWanted = false))
        }
    }

    @Test
    fun aChangeRelaxesOnlyTowardsAStateThatFloorsOrBansLess() {
        assertTrue("contended stays true, yet a call floors less", BtAudioPolicy.relaxes(BtAudioState.Streaming, BtAudioState.Call))
        assertTrue(BtAudioPolicy.relaxes(BtAudioState.Streaming, BtAudioState.Connected))
        assertTrue(BtAudioPolicy.relaxes(BtAudioState.Call, BtAudioState.Idle))
        assertTrue(BtAudioPolicy.relaxes(BtAudioState.Call, BtAudioState.Connected))
        assertFalse(BtAudioPolicy.relaxes(BtAudioState.Call, BtAudioState.Streaming))
        assertFalse(BtAudioPolicy.relaxes(BtAudioState.Idle, BtAudioState.Call))
        assertFalse(BtAudioPolicy.relaxes(BtAudioState.Connected, BtAudioState.Streaming))
        assertFalse("neither floors", BtAudioPolicy.relaxes(BtAudioState.Connected, BtAudioState.Idle))
        assertFalse(BtAudioPolicy.relaxes(BtAudioState.Idle, BtAudioState.Connected))
    }

    @Test
    fun aSettleCutShortLeavesTheBaselineWhereItWas() {
        val music = AudioBaseline()
        assertEquals("the first state is the baseline", null, music.judge(BtAudioState.Streaming))
        // A walkie starts during music: A2DP suspends, and SCO opens inside the settle that started.
        assertEquals(true, music.judge(BtAudioState.Connected)) // its settle is cancelled: never handled
        assertEquals("the net move Streaming → Call relaxes", true, music.judge(BtAudioState.Call))
        music.handled(BtAudioState.Call)
        assertEquals(false, music.judge(BtAudioState.Streaming))

        val call = AudioBaseline()
        call.judge(BtAudioState.Call)
        assertEquals(true, call.judge(BtAudioState.Idle)) // cancelled
        assertEquals("the net move Call → Streaming tightens", false, call.judge(BtAudioState.Streaming))
    }

    @Test
    fun aTighteningChangeMovesTheBaselineAtOnce() {
        val b = AudioBaseline()
        b.judge(BtAudioState.Idle)
        assertEquals(false, b.judge(BtAudioState.Call))
        b.handled(BtAudioState.Call) // nothing to wait for: handled as it lands
        assertEquals(true, b.judge(BtAudioState.Connected))
    }

    @Test
    fun theLogLabelNamesTheStateNotTheProfile() {
        assertEquals("streaming", BtAudioPolicy.label(BtAudioState.Streaming))
        assertEquals("call", BtAudioPolicy.label(BtAudioState.Call))
    }

    @Test
    fun anOwnDropIsHeldUntilItsPeerLinksOrTheHoldEnds() {
        val drops = OwnDrops()
        assertFalse(drops.held(now = 0, holdMs = HOLD))
        drops.onDrop("b", now = 1_000)
        assertTrue(drops.held(now = 1_000 + HOLD - 1, holdMs = HOLD))
        assertFalse("past the hold, forgotten", drops.held(now = 1_000 + HOLD, holdMs = HOLD))
        drops.onDrop("b", now = 5_000)
        drops.onLinkUp("b")
        assertFalse("linked again", drops.held(now = 5_001, holdMs = HOLD))
        drops.onDrop("c", now = 6_000)
        drops.clear()
        assertFalse(drops.held(now = 6_001, holdMs = HOLD))
    }

    private companion object {
        const val HOLD = 180_000L
    }
}

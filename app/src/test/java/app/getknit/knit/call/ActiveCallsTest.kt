package app.getknit.knit.call

import app.getknit.knit.mesh.protocol.CallPayload
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the call surfaces draw and drive where the group walkie is wired: the 1:1 call or the group session. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActiveCallsTest {
    private fun call(
        startedAt: Long,
        phase: CallPhase = CallPhase.Ended,
    ) = CallState(id = "c1", peerId = "bob", outgoing = true, phase = phase, startedAt = startedAt)

    private fun session(
        joinedAt: Long,
        endedAt: Long? = null,
    ) = GroupCallState(id = "s1", groupId = "g1", members = listOf("bob"), joinedAt = joinedAt, endedAt = endedAt)

    @Test
    fun theOneThatBeganLastIsDrawn() {
        assertNull(ActiveCalls.pick(null, null))
        assertEquals("c1", ActiveCalls.pick(call(startedAt = 5), null)?.id)
        assertEquals("s1", ActiveCalls.pick(call(startedAt = 5), session(joinedAt = 9))?.id)
        // A call placed after the session was left is the one drawn.
        assertEquals("c1", ActiveCalls.pick(call(startedAt = 9), session(joinedAt = 5, endedAt = 7))?.id)
    }

    @Test
    fun aSessionIsDrawnAsAConnectedWalkieOnItsGroupAndAsEndedOnceLeft() {
        val live = session(joinedAt = 3).asCallState()
        assertEquals(CallPhase.Connected, live.phase)
        assertEquals("g1", live.group)
        assertEquals("g1", live.peerId)
        assertTrue(live.walkie && live.outgoing)
        assertEquals(3L, live.connectedAt)
        val left = session(joinedAt = 3, endedAt = 8).asCallState()
        assertEquals(CallPhase.Ended, left.phase)
        assertEquals(CallPayload.REASON_USER, left.reason)
    }

    // A manager that places walkie calls and is not told of the session (the two are never wired so; the drawn call's
    // routing is what is under test), the session's manager, and the view over both.
    private fun TestScope.active(): Triple<ActiveCalls, GroupCallManager, CallManager> {
        val manager =
            CallManager(
                signals = CallSignals { _, _ -> true },
                turn = TurnSource.None,
                media = CallMedia.None,
                scope = backgroundScope,
                selfId = { "me" },
                clock = { testScheduler.currentTime },
                walkie =
                    object : CallWalkie {
                        override val enabled = true

                        override suspend fun capable(peerId: String) = true

                        override suspend fun liveLikely(peerId: String) = false
                    },
            )
        val groups = GroupCallManager(enabled = true, busyElsewhere = { false }, clock = { testScheduler.currentTime })
        return Triple(ActiveCalls(manager, groups, backgroundScope), groups, manager)
    }

    @Test
    fun hangingUpAndMutingActOnTheSessionDrawn() =
        runTest {
            val (active, groups) = active()
            groups.join("s1", "g1", listOf("bob"))
            runCurrent()
            // Drawn under the join's own id (ADR 2026-11.ry36), which a glare switch keeps.
            assertEquals(groups.state.value?.callId, active.state.value?.id)
            assertEquals("g1", active.state.value?.group)
            active.setMuted(true)
            runCurrent()
            assertEquals(true, groups.state.value?.muted)
            assertEquals(true, active.state.value?.muted)
            active.hangUp()
            runCurrent()
            assertNull(groups.state.value)
            assertEquals(CallPhase.Ended, active.state.value?.phase)
        }

    @Test
    fun aCallDrawnOverALiveSessionIsTheOneHungUpAndMuted() =
        runTest {
            val (active, groups, manager) = active()
            groups.join("s1", "g1", listOf("bob"))
            runCurrent()
            advanceTimeBy(10)
            assertNull(manager.start("bob", CallKind.WALKIE))
            runCurrent()
            val callId = manager.state.value?.id
            assertEquals(callId, active.state.value?.id)
            active.setMuted(true)
            runCurrent()
            assertEquals(true, manager.state.value?.muted)
            assertFalse(groups.state.value!!.muted)
            active.hangUp()
            runCurrent()
            assertEquals(CallPhase.Ended, manager.state.value?.phase)
            // The session the screen was not showing is still joined.
            assertEquals("s1", groups.state.value?.id)
        }
}

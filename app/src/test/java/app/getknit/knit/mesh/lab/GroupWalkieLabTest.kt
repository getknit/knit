package app.getknit.knit.mesh.lab

import app.getknit.knit.call.CallPhase
import app.getknit.knit.call.GroupJoin
import app.getknit.knit.mesh.protocol.CallPayload
import app.getknit.knit.mesh.protocol.FrameId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The group walkie beside the 1:1 call layer between real stacks (ADR 2026-11.ry36): a phone in a group session is busy
 * to a 1:1 call, and leaving frees it. Phase 1's pairwise fan-out is gone; the group frame's own scenarios are
 * `GroupTalkLabTest`'s.
 */
@RunWith(RobolectricTestRunner::class)
class GroupWalkieLabTest {
    private lateinit var lab: MeshLab

    @get:Rule
    val chaos = LabChaos.rule()

    @Before
    fun setUp() {
        lab = MeshLab()
    }

    @After
    fun tearDown() {
        lab.close()
    }

    /** [a] and [b] trade a DM each: a confirmed session, and each other's accepted contact. */
    private suspend fun trade(
        a: LabNode,
        b: LabNode,
        carriers: List<LabNode>,
    ) {
        assertTrue(a.sendDm(b, "${a.name} opens"))
        lab.assertConverged(listOf(a, b), atLeast = 1, carriers = carriers) { it.dmWith(if (it === a) b else a) }
        assertTrue(b.sendDm(a, "${b.name} answers"))
        lab.assertConverged(listOf(a, b), atLeast = 2, carriers = carriers) { it.dmWith(if (it === a) b else a) }
    }

    @Test
    fun aPhoneInAGroupSessionAnswersACallBusyWithoutAlerting() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val carol = lab.node("carol").apply { setDisplayName("Carol") }
            lab.linkAll(alice to bob, bob to carol)
            lab.awaitAcquainted(alice, bob, carol)
            trade(alice, bob, carriers = listOf(carol))
            assertEquals(GroupJoin.JOINED, alice.groupCalls.join(FrameId.new(), GROUP, listOf(carol.nodeId)))

            assertEquals(null, bob.calls.start(alice.nodeId))
            lab.await(1) {
                if (bob.calls.state.value
                        ?.phase == CallPhase.Ended
                ) {
                    1
                } else {
                    0
                }
            }
            assertEquals(
                CallPayload.REASON_BUSY,
                bob.calls.state.value
                    ?.reason,
            )
            assertEquals(null, alice.calls.state.value)
            // Leaving frees the phone.
            assertTrue(alice.groupCalls.leave())
            assertEquals(null, alice.calls.start(bob.nodeId))
            alice.calls.hangUp()
            lab.assertConverged(listOf(alice, bob), atLeast = 2, carriers = listOf(carol)) { it.dmWith(if (it === alice) bob else alice) }
        }

    private companion object {
        const val GROUP = "group-1"
    }
}

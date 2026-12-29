package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.spool.FakeSpool
import app.getknit.knit.mesh.spool.ScopeSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A group leave over a relay that is slow to answer: the leave goes into the group's scope before the tombstone purges
 * its root, waits for the relay no longer than [ScopeSync.GROUP_LEAVE_PUSH_MS], and is never split by its caller going
 * away mid-leave.
 */
@RunWith(RobolectricTestRunner::class)
class GroupLeaveLabTest {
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

    /**
     * The two-island shape of `InternetPlaneLabTest`: Alice and Bob linked, Carol only on the relay. Carol's relay holds the
     * answers to her pushes, and the coroutine leaving the group is cancelled at once. Pass: Carol's group is left and its
     * scope gone within the bound, Alice learns of the departure, and the group converges once the relay answers.
     */
    @Test
    fun aLeaveCancelledMidwayOverASlowRelayIsWholeAndStillCrossesIt() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob, carol) = lab.threeOnOneRelay(spool)
            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, "founded together"))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }
            lab.unlink(alice, carol)
            lab.unlink(bob, carol)
            lab.awaitGroupScope(alice, groupId, bob, carol)
            lab.awaitGroupScope(carol, groupId, alice, bob)

            // Only the group scope's answers are held: a round mid-push elsewhere ends as ever.
            spool.holdPushReplies(carol.name, checkNotNull(carol.scopeStatus(groupId)).scopeHex)
            val ownLeave = ":${FrameType.GROUP_LEAVE}:${carol.nodeId.take(LABEL_CHARS)}→"
            val leaving = launch(Dispatchers.Default) { carol.leaveGroup(groupId) }
            // Cancelled once the leave is under way: its frame is custodied, its push waiting on the relay.
            lab.await(1) { carol.custodyFrames().count { ownLeave in it } }
            assertTrue("the leave was still running", carol.group(groupId)?.left != true)
            leaving.cancel()
            assertTrue(
                "carol's leave was split or unbounded",
                lab.tryAwait(1, timeoutMs = ScopeSync.GROUP_LEAVE_PUSH_MS + LEAVE_MARGIN_MS) {
                    if (carol.group(groupId)?.left == true && carol.scopeStatus(groupId) == null) 1 else 0
                },
            )
            assertNull("the root went with the leave", carol.scopeStatus(groupId))
            assertTrue(
                "alice never learned of the departure",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    if (alice.groupShape(groupId)?.departed == setOf(carol.nodeId)) 1 else 0
                },
            )

            spool.releasePushReplies(carol.name)
            assertTrue(bob.sendGroup(groupId, "after carol left"))
            lab.linkAll(alice to carol, bob to carol)
            lab.assertConverged(listOf(alice, bob), atLeast = 2, carriers = listOf(carol), timeoutMs = MeshLab.SPOOL_AWAIT_MS) { groupId }
        }

    /**
     * The two-island shape again, with Carol's worker busy when she leaves: a round already pushing into her DM scope with
     * Alice, whose answer the relay holds past [ScopeSync.GROUP_LEAVE_PUSH_MS]. The leave's push queues behind that round, the
     * leave returns at its bound and the tombstone drops the group's scope; the push still lands once the round ends. Pass:
     * Alice learns of the departure with no radio between them, then the group converges.
     */
    @Test
    fun aLeaveQueuedBehindABusyRoundStillReachesTheRelay() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob, carol) = lab.threeOnOneRelay(spool)
            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, "founded together"))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }
            lab.unlink(alice, carol)
            lab.unlink(bob, carol)
            lab.awaitGroupScope(alice, groupId, bob, carol)
            lab.awaitGroupScope(carol, groupId, alice, bob)
            val dm = checkNotNull(carol.dmScopeStatus(alice)).scopeHex
            val group = checkNotNull(carol.scopeStatus(groupId)).scopeHex

            // Carol's round stalls on a push into her DM scope, the relay holding its answer.
            spool.holdPushReplies(carol.name, dm)
            val before = spool.pushAttempts[dm] ?: 0
            assertTrue(carol.sendDm(alice, "a round to hold"))
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if ((spool.pushAttempts[dm] ?: 0) > before) 1 else 0 }

            val groupPushes = spool.pushAttempts[group] ?: 0
            carol.leaveGroup(groupId)
            assertTrue("carol is left", carol.group(groupId)?.left == true)
            assertEquals("the leave was queued, not landed, when it returned", groupPushes, spool.pushAttempts[group] ?: 0)
            spool.releasePushReplies(carol.name)
            assertTrue(
                "alice never learned of the departure",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    if (alice.groupShape(groupId)?.departed == setOf(carol.nodeId)) 1 else 0
                },
            )
            assertTrue(bob.sendGroup(groupId, "after carol left"))
            lab.linkAll(alice to carol, bob to carol)
            lab.assertConverged(listOf(alice, bob), atLeast = 2, carriers = listOf(carol), timeoutMs = MeshLab.SPOOL_AWAIT_MS) { groupId }
        }

    private companion object {
        // The leave's own work past the push bound: signing, custody and the tombstone's transaction.
        const val LEAVE_MARGIN_MS = 5_000L

        // How much of a sender id `LabNode.custodyFrames` names.
        const val LABEL_CHARS = 6
    }
}

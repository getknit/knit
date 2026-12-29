package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.MeshManager
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions
import app.getknit.knit.mesh.protocol.FrameType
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
 * The check between the clear receipt and a sealed one holds on error, and what it holds survives a restart (the
 * session-set contract §8, revision 177): once the check reads again, each ✓✓ goes by the path its author reads as.
 */
@RunWith(RobolectricTestRunner::class)
class ReceiptCheckFaultLabTest {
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
     * Alice's set store fails its check while Carol (a classical pair) and Bob (a set pair) each write her, and her pins of
     * both read no sealed receipt, so each ✓✓ meets the check and is held. Alice restarts under the fault and holds both
     * still; the fault clears and her 60 s pass sends Carol's by the classical path, which for Carol is the sealed tick.
     * Bob's stays held, as the set's rule, and goes under his live session once a sealed one can go.
     *
     * Oracle: neither ✓✓ goes while the check fails, both survive the restart, both arrive after it, and both threads
     * converge.
     */
    @Test
    fun ticksHeldOnAFailedCheckSurviveARestartAndGoByTheirAuthorsPath() =
        runBlocking {
            val (alice, bob, carol) = threeInTheirPairs()
            alice.answerWithCleartextReceipts(carol)
            alice.answerWithCleartextReceipts(bob)
            alice.failSetReads = true
            assertTrue(carol.sendDm(alice, FAULT))
            assertTrue(bob.sendDm(alice, FAULT))
            lab.await(1) { alice.count(carol, FAULT) }
            lab.await(1) { alice.count(bob, FAULT) }
            val fromCarol = carol.ownMessageId(carol.dmWith(alice), FAULT)
            val fromBob = bob.ownMessageId(bob.dmWith(alice), FAULT)
            lab.await(1) { if (fromCarol in alice.held(carol) && fromBob in alice.held(bob)) 1 else 0 }
            alice.tick()
            carol.transport.awaitInboundDrained()
            bob.transport.awaitInboundDrained()
            assertTrue("no ✓✓ to carol under the fault", FAULT in carol.missingAcks(carol.dmWith(alice), listOf(alice, carol)))
            assertTrue("no ✓✓ to bob under the fault", FAULT in bob.missingAcks(bob.dmWith(alice), listOf(alice, bob)))

            awaitWrittenOnFault(alice, fromCarol, fromBob)
            lab.unlink(alice, bob)
            lab.unlink(alice, carol)
            alice.restart()
            // The start's first acceptance pass takes and holds again what waits on consent: read after it.
            lab.await(1) { if (alice.metrics.keys().acceptancePasses > 0) 1 else 0 }
            assertTrue("carol's held through the restart", fromCarol in alice.held(carol))
            assertTrue("bob's held through the restart", fromBob in alice.held(bob))
            lab.linkAll(alice to bob, alice to carol)

            // Carol reads a sealed ✓✓ again (her own re-served profile would say so too, at a time chaos picks): Alice seals her
            // DMs, so Carol drops a clear answer from her, and the classical path is the sealed tick. Before the fault
            // clears, so no pass between reads her pin as it was.
            alice.answerWithCleartextReceipts(carol, cleartext = false)
            alice.failSetReads = false
            val carolTicked =
                lab.tryAwait(1) {
                    alice.tick()
                    if (carol.missingAcks(carol.dmWith(alice), listOf(alice, carol)).isEmpty()) 1 else 0
                }
            assertTrue(
                "carol's ✓✓ never went by the classical path: alice holds ${alice.held(carol)}, rows " +
                    "${alice.db.heldReceiptDao().readable()}, set read ${alice.setRead(carol)}, alice's receipts in custody " +
                    "${alice.custodySignedBytes(FrameType.RECEIPT).size}, frames to carol ${alice.custodyIdsTo(carol).size}, carol lacks " +
                    "${carol.missingAcks(carol.dmWith(alice), listOf(alice, carol))}\n${lab.report(listOf(alice, carol))}",
                carolTicked,
            )

            alice.answerWithCleartextReceipts(bob, cleartext = false)
            assertTrue(
                "bob's ✓✓ never went once his session took it\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) {
                    // A first delivery's ✓✓ toward a kept peer goes at the heal (or its entry, or a start), not the 60 s pass.
                    alice.heal()
                    bob.tick()
                    if (bob.missingAcks(bob.dmWith(alice), listOf(alice, bob)).isEmpty()) 1 else 0
                },
            )
            assertEquals("nothing left held toward bob", emptySet<String>(), alice.held(bob))
            lab.assertConverged(listOf(alice, bob), atLeast = 3, conversation = dmThreadOf(alice, bob))
            lab.assertConverged(listOf(alice, carol), atLeast = 3, conversation = dmThreadOf(alice, carol))
        }

    /** Alice (post-quantum, her set check faultable), Bob in the set with her, Carol a classical pair: acquainted, written. */
    private suspend fun threeInTheirPairs(): Triple<LabNode, LabNode, LabNode> {
        val alice = lab.pqNode("alice", limits = PQ_LIMITS.copy(setReadFaults = true)).apply { setDisplayName("Alice") }
        val bob = lab.pqNode("bob").apply { setDisplayName("Bob") }
        val carol = lab.node("carol", board = false).apply { setDisplayName("Carol") }
        lab.linkAll(alice to bob, alice to carol)
        lab.awaitAcquainted(alice, bob, carol)
        lab.befriend(alice, bob, carol)
        lab.awaitPinned(alice, bob, bob.publishedVersion())
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        assertTrue(alice.sendDm(bob, "alice to bob"))
        assertTrue(bob.sendDm(alice, "bob to alice"))
        assertTrue(alice.sendDm(carol, "alice to carol"))
        assertTrue(carol.sendDm(alice, "carol to alice"))
        lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
        lab.assertConverged(listOf(alice, carol), atLeast = 2, conversation = dmThreadOf(alice, carol))
        assertTrue("bob and alice in the set", alice.sessionSetWith(bob) != null)
        assertTrue("carol and alice classical", alice.sessionSetWith(carol) == null)
        return Triple(alice, bob, carol)
    }

    /**
     * The holds are written off the hold's path; a restart is a process death, so this waits for the write the scenario
     * means to test across: each id's row, marked as held on the fault.
     */
    private suspend fun awaitWrittenOnFault(
        alice: LabNode,
        vararg ids: String,
    ) = assertTrue(
        "the holds were never written with their marks",
        lab.tryAwait(1) {
            val rows =
                alice.db
                    .heldReceiptDao()
                    .readable()
                    .associate { it.messageId to it.onFault }
            if (ids.all { rows[it] == true }) 1 else 0
        },
    )

    /** This node's set-store check of [peer], as the release reads it: the failure message's aid. */
    private suspend fun LabNode.setRead(peer: LabNode): Result<Boolean> {
        val ratchet =
            MeshManager::class.java
                .getDeclaredField("ratchet")
                .apply { isAccessible = true }
                .get(manager) as RatchetSessions
        return runCatching { ratchet.sealsInSet(peer.nodeId) }
    }

    /** Every ✓✓ this node holds toward [peer], of both kinds. */
    private fun LabNode.held(peer: LabNode): Set<String> = manager.withheldTicksFor(peer.nodeId) + manager.heldTicksFor(peer.nodeId)

    private companion object {
        const val FAULT = "while the check fails"
    }
}

package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.spool.FakeSpool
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
 * The 24–48 h band between real stacks: a frame past mesh custody's 24 h TTL that the relay still lists for its scope's
 * 48 h (docs/SPOOL_PROTOCOL.md §9.6, ADR 062). Custody refuses such a frame as dead on arrival everywhere, so the accounted
 * set is all that keeps a node from pulling it on every round, and, across a restart, from pulling and re-flooding the
 * whole band (ADR 2026-11.p76f). The band is reached by `LabClock.advance` past a day; [FakeSpool] keeps no clock, so
 * nothing expires at the relay meanwhile, and `manager.refreshRelays()` is the poke that makes a worker look after the
 * jump.
 */
@RunWith(RobolectricTestRunner::class)
class SpoolBandLabTest {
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

    /** A clock jump moves no round by itself; the next timed round must notice it (see [LabLimits.spoolTickMs]). */
    private val rounds = LabLimits().calendarRounds()

    private fun LabNode.dmThreadWith(other: LabNode): (LabNode) -> String = { if (it === this) dmWith(other) else it.dmWith(this) }

    /**
     * A DM that crossed the relay and then aged out of both custodies still sits at the relay for its second day. Bob
     * accounts the whole band once (ADR 2026-11.jkmw: the frames he pulls back, and the one custody kept since it came as
     * a live event on this connection), and a restart then pulls none of what his ledger kept. Before #366's fix the band
     * never settled: the pulled frames' expired rows read as held, and the live-event one was never asked about again;
     * and a restart whose scope table an event derived first never read the ledger at all.
     */
    @Test
    fun aRestartDoesNotPullBackWhatTheRelayAlreadyGaveIt() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.node("alice", rounds, spool = spool).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", rounds, spool = spool).apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            assertTrue(alice.sendDm(bob, "hello"))
            lab.await(1) { bob.decrypted(bob.dmWith(alice)).size }
            lab.awaitDmScope(alice, bob)
            lab.unlink(alice, bob)
            assertTrue(alice.sendDm(bob, "over the relay"))
            lab.await(2, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { bob.decrypted(bob.dmWith(alice)).size }
            // Bob's ✓✓ home before the jump: an owed tick ages out at 24 h (`AckSync.OWED_TTL_MS`), and the jump is 25.
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                if (alice.missingAcks(alice.dmWith(bob), listOf(alice, bob)).isEmpty()) 1 else 0
            }

            // The band: every blob the relay holds for the pair's scope, all of it sent before the jump and so past custody's
            // 24 h after it.
            val band = spool.pushedTo(scopeOf(bob, alice)).toSet()
            assertTrue("the relay holds the conversation", band.isNotEmpty())

            lab.clock.advance(BAND_AGE_MS)
            // Both ends account the band: the relay's pull log is one log for every node, so Alice's own pass over it must be
            // done before the restart, or her pulls would read as Bob's.
            listOf(alice to bob, bob to alice).forEach { (node, peer) ->
                node.manager.refreshRelays()
                assertTrue(
                    "${node.name} never settled the band of ${band.size}: ${bandRow(node, peer)} ${node.metrics.spool()}",
                    lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (bandSettled(node, peer, band)) 1 else 0 },
                )
            }
            // What Bob's ledger kept: the band, but for a copy his router dropped as a duplicate (the link's copy of the
            // first DM came before the relay's), which stays in memory only and costs one re-pull after a restart
            // (ADR 2026-11.p76f).
            val kept = bob.accountedRows()
            val dropped = bob.metrics.frames().framesDeduped
            assertTrue("the ledger kept some of the band", kept.isNotEmpty())
            assertTrue("the ledger kept the band (${kept.size} of ${band.size}, $dropped dropped)", (band - kept).size <= dropped)
            // The pull log is written under the spool's lock, by both nodes' pumps.
            val pulledBefore = synchronized(spool) { spool.pulled.size }

            bob.restart()
            bob.manager.refreshRelays()
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (bandSettled(bob, alice, band)) 1 else 0 }
            // Alice has settled, so a band blob pulled now is Bob's.
            val again = synchronized(spool) { spool.pulled.drop(pulledBefore) }.filter { it in kept }
            assertEquals("the restart pulled back what the ledger kept", emptyList<String>(), again)
            // A restart starts the counters again, so a duplicate now is a DM this process re-delivered.
            assertTrue(
                "nor re-delivered more than what stayed in memory",
                bob.drops(DropReason.RATCHET_DUPLICATE) <= (band - kept).size,
            )

            lab.link(alice, bob)
            lab.assertConverged(listOf(alice, bob), atLeast = 2, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { alice.dmThreadWith(bob)(it) }
        }

    /** The blob ids [this] node's accounted ledger holds now, every spool and scope. */
    private suspend fun LabNode.accountedRows(): Set<String> =
        db
            .spoolAccountedDao()
            .live(lab.clock.now())
            .mapTo(HashSet()) { it.blobIdHex }

    /** [node]'s scopes with [peer], as the debug bridge reads them: the failure message's evidence. */
    private fun bandRow(
        node: LabNode,
        peer: LabNode,
    ): List<String> =
        node.manager
            .spoolStatus()
            .flatMap { it.scopes }
            .filter { it.label == peer.nodeId }
            .map { "${it.label} conv=${it.converged} local=${it.localCount} spool=${it.spoolCount} acc=${it.accountedCount}" }

    /** [node]'s DM scope with [peer], as its relay status names it. */
    private fun scopeOf(
        node: LabNode,
        peer: LabNode,
    ): String =
        node.manager
            .spoolStatus()
            .flatMap { it.scopes }
            .single { it.label == peer.nodeId }
            .scopeHex

    /**
     * Whether [node]'s scope with [peer] has accounted the whole [band] and reads converged. The count is what makes it a
     * fact about the band: `converged` alone still holds the last round's answer until the first round after the jump
     * runs, and every band blob is past custody's 24 h, so each one is accounted once its round is done. That round has
     * written them to the ledger before the next one can read converged.
     */
    private fun bandSettled(
        node: LabNode,
        peer: LabNode,
        band: Set<String>,
    ): Boolean =
        node.manager
            .spoolStatus()
            .flatMap { it.scopes }
            .filter { it.label == peer.nodeId }
            .let { scopes -> scopes.isNotEmpty() && scopes.all { it.converged } && scopes.any { it.accountedCount >= band.size } }

    private companion object {
        /** A frame's age in the band: past mesh custody's 24 h TTL, inside a DM scope's 48 h. */
        const val BAND_AGE_MS = 25 * 60 * 60_000L
    }
}

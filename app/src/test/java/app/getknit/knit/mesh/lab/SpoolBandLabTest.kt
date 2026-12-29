package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.SeenSet
import app.getknit.knit.mesh.spool.FakeSpool
import app.getknit.knit.mesh.spool.ScopeSync
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
     * and a restart whose scope table an event derived first never read the ledger at all. Bob accepts before the relay
     * (the session-set contract §11, revision 139).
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
            bob.accept(bob.dmWith(alice))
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
                    "${node.name} never settled the band of ${band.size}: ${bandRow(node, peer.nodeId)} ${node.metrics.spool()}",
                    lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (bandSettled(node, peer.nodeId, band)) 1 else 0 },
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
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (bandSettled(bob, alice.nodeId, band)) 1 else 0 }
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

    /**
     * #367: a group frame that met no seed is one the ledger must not keep. Carol writes to the group under a new chain
     * while Bob is off the relay and on no radio. A day later Bob comes back to a relay slow to answer his DM scope with
     * Carol, where her seed waits, and pulls her frame from the group scope in the band: custody refuses it as dead on
     * arrival, it fails `GROUP_RATCHET_NO_KEY`, and `InboundPipeline.mayOpenLater` keeps its accounted id off disk (ADR
     * 2026-11.p76f). Bob restarts and Carol's seed lands over a radio. No custody anywhere holds the frame by then, so
     * only the spool's re-pull can open it, and a row written for it would have lost the message for good.
     */
    @Test
    fun aGroupFramePulledAheadOfItsSeedOpensOnTheRestartsRePull() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob, carol) = lab.threeOnOneRelay(spool, rounds)
            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, "founded"))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }
            lab.unlink(alice, bob)
            lab.unlink(alice, carol)
            lab.unlink(bob, carol)
            listOf(alice, bob, carol).forEach { lab.awaitGroupScope(it, groupId) }
            lab.awaitDmScope(bob, carol)
            val groupScope = checkNotNull(bob.scopeStatus(groupId)).scopeHex
            val seedScope = checkNotNull(bob.dmScopeStatus(carol)).scopeHex

            // Bob off every path while Carol mints her chain: her seed to him rides only her custody and their DM scope.
            lab.leaveRelay(bob)
            val groupBefore = spool.pushedTo(groupScope).toSet()
            assertTrue(carol.sendGroup(groupId, "ahead of my seed"))
            val newInGroup = { spool.pushedTo(groupScope).toSet() - groupBefore }
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (newInGroup().isNotEmpty()) 1 else 0 }
            // Carol's frames to the group, each sealed under the chain her seed carries.
            val carols = newInGroup()

            // The band, taken before the jump: what a node republishes after it is fresh, and custody keeps it.
            val band = spool.pushedTo(groupScope).toSet()
            // A day on, every custody copy is gone: Carol's, and Alice's of the frame and of the seed she carried. Alice and
            // Carol settle the band first: each pulls back what she pushed before the jump, and her router relays a copy
            // it admits onto whatever radio she has, so Carol's own pass must be over before Bob links to her.
            lab.clock.advance(BAND_AGE_MS)
            listOf(alice, carol).forEach { node ->
                node.manager.refreshRelays()
                assertTrue(
                    "${node.name} never settled the group's band of ${band.size}: ${bandRow(node, groupId)} ${node.metrics.spool()}",
                    lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (bandSettled(node, groupId, band)) 1 else 0 },
                )
            }
            // The relay holds Bob's SUB of the pair scope (Carol's was answered long ago), so his group scope is pulled
            // first, and Carol's outbox re-sending the seed when Bob reappears cannot race it.
            spool.holdSubscriptions(seedScope)
            lab.rejoinRelay(bob)
            assertTrue(
                "bob never settled the group's band of ${band.size}: ${bandRow(bob, groupId)} ${bob.metrics.spool()}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (bandSettled(bob, groupId, band)) 1 else 0 },
            )
            assertTrue("bob never met Carol's frame keyless", bob.drops(DropReason.GROUP_RATCHET_NO_KEY) > 0)
            assertFalse("bob read Carol's frame with no seed", bob.reads(groupId, "ahead of my seed"))
            val kept = bob.accountedRows()
            assertTrue("the ledger kept the rest of the band", (band - carols).any { it in kept })
            assertEquals("the ledger kept a frame that may open later", emptySet<String>(), carols intersect kept)

            // A restart off the relay, then the seed: Carol's outbox re-sends it when Bob appears on her radio, and with the
            // frame in no custody, nothing opens it yet.
            lab.leaveRelay(bob)
            spool.releaseSubscriptions(seedScope)
            bob.restart()
            lab.link(bob, carol)
            assertTrue(
                "carol's seed never reached bob",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (bob.holdsGroupChainFrom(groupId, carol)) 1 else 0 },
            )
            bob.transport.awaitInboundDrained()
            assertFalse("bob read Carol's frame from a copy other than the spool's", bob.reads(groupId, "ahead of my seed"))

            lab.rejoinRelay(bob)
            assertTrue(
                "the restart's re-pull never opened Carol's frame",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (bob.reads(groupId, "ahead of my seed")) 1 else 0 },
            )

            lab.linkAll(alice to bob, alice to carol)
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 2, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { groupId }
        }

    /**
     * #367 with #301's squat: a fork that read Alice's DM id floods junk under it to Bob over a radio before his spool
     * pulls the real DM, in the band. The router marks the id on the junk and dedups the spool's copy, so
     * `MeshRouter.handleInbound` answers false. Custody refuses both copies as a day old and no message answers the id, so
     * the spool's copy is held back for one more pull past the router's window (spec C-9.6-5) rather than settled, and
     * that pull opens it. The rest of the band is accounted as before.
     */
    @Test
    fun aDmIdSquattedAheadOfTheSpoolPullOpensOnTheRetryPastTheWindow() =
        runBlocking {
            val spool = FakeSpool()
            // Board-less in the boards sweep: the scenario's subject is the relay as the real DM's only way in. With a board
            // each, Alice's DM rides the shared air to Bob's board whenever her relay has not yet heard Bob live (no LoRa
            // cover), and he opens it before the squat (GitLab job 15953).
            val alice = lab.node("alice", rounds, spool = spool, board = false).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", rounds, spool = spool, board = false).apply { setDisplayName("Bob") }
            val mallory = lab.node("mallory").apply { setDisplayName("Mallory") }
            lab.meetOnTheRelay(alice, bob)
            val scope = checkNotNull(bob.dmScopeStatus(alice)).scopeHex

            lab.leaveRelay(bob)
            val sentAt = lab.clock.now()
            assertTrue(alice.sendDm(bob, "the real one"))
            val real = alice.decrypted(alice.dmWith(bob)).single { it.second == "the real one" }.first
            // The real DM's own blob, named by opening what the scope holds: other frames of Alice's may land beside it.
            val realBlobs: suspend () -> Set<String> = { alice.dmScopeFrameIds(bob, spool).filterValues { it == real }.keys }
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (realBlobs().isNotEmpty()) 1 else 0 }
            val realBlob = realBlobs()

            // The band, taken before the jump: what a node republishes after it is fresh, and custody keeps it.
            val band = spool.pushedTo(scope).toSet()
            lab.clock.advance(BAND_AGE_MS)
            // The fork stamps its junk with the real DM's time, so custody refuses it too and only the router's mark holds.
            val fork = LabSybil(seed = 3_670, name = "Squatter")
            lab.link(mallory, bob)
            mallory.flood(fork.profile(lab.clock.now()))
            mallory.flood(fork.dm(to = bob.nodeId, sentAt = sentAt, id = real))
            bob.transport.awaitInboundDrained()
            lab.unlink(mallory, bob)
            val deduped = bob.metrics.frames().framesDeduped

            lab.rejoinRelay(bob)
            // The real DM's own hold-back, never the metric: another id the same rounds meet can move that.
            val heldBack = lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { heldBackCount(real, alice.nodeId) }
            assertTrue("bob never held the real DM back: ${bandRow(bob, alice.nodeId)} ${bob.metrics.spool()}", heldBack)
            assertTrue("the router let the real DM past the squat", bob.metrics.frames().framesDeduped > deduped)
            assertFalse("bob read the real DM past the squat", bob.holdsOpened(bob.dmWith(alice), real))
            val kept = bob.accountedRows()
            assertEquals("the ledger kept a copy the router dropped", emptySet<String>(), realBlob intersect kept)

            // Past the router's window and a round, the held-back copy is pulled again, admitted, and opens.
            lab.clock.advance(SeenSet.DEFAULT_TTL_MS + ScopeSync.TICK_INTERVAL_MS + 1_000L)
            val settled = lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (bandSettled(bob, alice.nodeId, band)) 1 else 0 }
            assertTrue("bob never settled the band of ${band.size}: ${bandRow(bob, alice.nodeId)} ${bob.metrics.spool()}", settled)
            assertTrue("the retry never opened the real DM", bob.holdsOpened(bob.dmWith(alice), real))
            assertTrue("the ledger kept the rest of the band", (band - realBlob).any { it in bob.accountedRows() })
            assertEquals("one hold-back of the real DM", 1, heldBackCount(real, alice.nodeId))

            lab.link(alice, bob)
            lab.assertConverged(listOf(alice, bob), atLeast = 3, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { alice.dmThreadWith(bob)(it) }
        }

    /** Whether [this] node holds an opened message reading [body] in [conversationId]. */
    private suspend fun LabNode.reads(
        conversationId: String,
        body: String,
    ): Boolean = decrypted(conversationId).any { it.second == body }

    /** Whether [this] node holds the message [id] opened in [conversationId]. */
    private suspend fun LabNode.holdsOpened(
        conversationId: String,
        id: String,
    ): Boolean = decrypted(conversationId).any { it.first == id }

    /** The blob ids [this] node's accounted ledger holds now, every spool and scope. */
    private suspend fun LabNode.accountedRows(): Set<String> =
        db
            .spoolAccountedDao()
            .live(lab.clock.now())
            .mapTo(HashSet()) { it.blobIdHex }

    /** [node]'s scopes labelled [label] (a DM peer's id, a group's), as the debug bridge reads them: the failure message's evidence. */
    private fun bandRow(
        node: LabNode,
        label: String,
    ): List<String> =
        node.manager
            .spoolStatus()
            .flatMap { it.scopes }
            .filter { it.label == label }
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
     * Whether [node]'s scope labelled [label] (a DM peer's id, a group's) has accounted the whole [band] and reads
     * converged. The count is what makes it a fact about the band: `converged` alone still holds the last round's answer
     * until the first round after the jump runs, and every band blob is past custody's 24 h, so each one is accounted once
     * its round is done. That round has written them to the ledger, as far as each may be written, before the next one
     * can read converged. [band] is taken before the jump: a frame published after it is fresh, custody keeps it, and it
     * is never accounted.
     */
    private fun bandSettled(
        node: LabNode,
        label: String,
        band: Set<String>,
    ): Boolean =
        node.manager
            .spoolStatus()
            .flatMap { it.scopes }
            .filter { it.label == label }
            .let { scopes -> scopes.isNotEmpty() && scopes.all { it.converged } && scopes.any { it.accountedCount >= band.size } }

    private companion object {
        /** A frame's age in the band: past mesh custody's 24 h TTL, inside a DM scope's 48 h. */
        const val BAND_AGE_MS = 25 * 60 * 60_000L
    }
}

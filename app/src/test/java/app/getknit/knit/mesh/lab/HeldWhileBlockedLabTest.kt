package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.crypto.ratchet.set.SendRules
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.WireCodec
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A blocked peer receives nothing held (the session-set contract §8, revision 177).
 */
@RunWith(RobolectricTestRunner::class)
class HeldWhileBlockedLabTest {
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

    /** A blocked peer receives nothing held ([app.getknit.knit.mesh.MeshManager.flushHeldReactions]). */
    @Test
    fun aBlockedPeerReceivesNothingHeldOne() =
        runBlocking {
            val alice = lab.pqNode("alice").apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob").apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            assertTrue(alice.sendDm(bob, "react to this"))
            assertTrue(bob.sendDm(alice, "bob answers"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
            val target = alice.ownMessageId(alice.dmWith(bob), "react to this")

            val (emoji, skips, before) = heldOnceBlocked(alice, bob, target)

            bob.heal()
            bob.tick()
            alice.tick()
            bob.tick()
            assertTrue("still held ($skips attempt(s) skipped)", bob.manager.holdsReactionFor(alice.nodeId))
            assertEquals("alice received nothing held ($skips attempt(s) skipped)", before, alice.reactions(target))

            bob.unblock(alice)
            assertTrue(
                "the held reaction never reached alice: bob holds it: " +
                    "${bob.manager.holdsReactionFor(alice.nodeId)}\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) {
                    alice.tick()
                    bob.tick()
                    if (alice.reactions(target) == setOf(bob.nodeId to emoji)) 1 else 0
                },
            )
            assertTrue(bob.sendDm(alice, NEXT))
            lab.await(1) {
                bob.tick()
                alice.count(bob, NEXT)
            }
            lab.assertConverged(listOf(alice, bob), atLeast = 4, conversation = dmThreadOf(alice, bob))
            assertEquals("alice's row", setOf(bob.nodeId to emoji), alice.reactions(target))
        }

    /** A blocked peer receives nothing held ([app.getknit.knit.mesh.InboundPipeline.checkSeenCopy]). */
    @Test
    fun aBlockedPeerReceivesNothingHeldTwo() =
        runBlocking {
            val alice = lab.pqNode("alice").apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob").apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            assertTrue(alice.sendDm(bob, "alice opens"))
            assertTrue(bob.sendDm(alice, "bob answers"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))

            // Bob's chat frames never reach Alice from here: her next DM stays unacked on her side.
            bob.transport.lossy(alice.transport) { wire ->
                WireCodec.decodeEnvelope(wire.signed)?.let { it.senderId == bob.nodeId && it.type == FrameType.CHAT } == true
            }
            assertTrue(alice.sendDm(bob, HELD))
            lab.await(1) { bob.count(alice, HELD) }
            bob.block(alice)

            assertNull("alice's declaration went out", alice.resetSession(bob))
            val declared = checkNotNull(alice.sessionSetWith(bob)?.set?.declared) { "alice declared nothing" }
            val heldId = alice.ownMessageId(alice.dmWith(bob), HELD)
            val reAnswers = bob.reAnswerFrames()
            alice.manager.resealRecentDmsTo(bob.nodeId)
            // Both: the declaration alone can carry the session, so the re-sealed copy's own fresh step is awaited too
            // ([app.getknit.knit.mesh.InboundPipeline.lastFreshAnswerId], set after its commit).
            assertTrue(
                "bob never took alice's declared session and her re-sealed copy\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) {
                    alice.tick()
                    val took = bob.sessionSetWith(alice)?.set?.session(declared) != null
                    if (took && bob.lastFreshAnswerId() == heldId) 1 else 0
                },
            )
            bob.transport.awaitInboundDrained()
            assertTrue("nothing owed", bob.reAnswersOwedTo(alice).isEmpty())
            assertTrue("nothing owed on disk", bob.persistedReAnswersOwedTo(alice)?.contains(heldId) != true)
            assertEquals("no answer frame", reAnswers, bob.reAnswerFrames())

            bob.unblock(alice)
            bob.transport.lossy(alice.transport)
            assertTrue(alice.sendDm(bob, "alice after"))
            lab.await(1) {
                alice.tick()
                bob.count(alice, "alice after")
            }
            lab.assertConverged(listOf(alice, bob), atLeast = 4, conversation = dmThreadOf(alice, bob))
        }

    /** A blocked peer receives nothing held ([app.getknit.knit.mesh.InboundPipeline.runOwedReseal]). */
    @Test
    fun aBlockedPeerReceivesNothingHeldThree() =
        runBlocking {
            val alice = lab.pqNode("alice").apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob").apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            assertTrue(alice.sendDm(bob, "alice opens"))
            assertTrue(bob.sendDm(alice, "bob answers"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))

            // Bob's chat frames to Alice are lost, and kept: his DM stays unacked, and every seal of it is seen.
            bob.transport.lossy(alice.transport) { wire ->
                WireCodec.decodeEnvelope(wire.signed)?.let { it.senderId == bob.nodeId && it.type == FrameType.CHAT } == true
            }
            assertTrue(alice.sendDm(bob, HELD))
            lab.await(1) { bob.count(alice, HELD) }
            assertTrue(bob.sendDm(alice, BOB_UNACKED))
            val unacked = bob.ownMessageId(bob.dmWith(alice), BOB_UNACKED)
            val seals = {
                bob.transport.lost
                    .filter { it.idIs(unacked) }
                    .map { it.signed.toList() }
                    .toSet()
                    .size
            }
            lab.await(1) { seals() }
            bob.block(alice)

            assertNull("alice's declaration went out", alice.resetSession(bob))
            val declared = checkNotNull(alice.sessionSetWith(bob)?.set?.declared) { "alice declared nothing" }
            alice.manager.resealRecentDmsTo(bob.nodeId)
            assertTrue(
                "bob never took alice's declared session\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) {
                    alice.tick()
                    if (bob.sessionSetWith(alice)?.set?.session(declared) != null) 1 else 0
                },
            )
            repeat(2) { bob.tick() }
            assertEquals("bob's DM sealed once", 1, seals())

            bob.unblock(alice)
            assertTrue(
                "bob's unacked DM never sealed again\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) { if (seals() >= 2) 1 else 0 },
            )
            bob.transport.lossy(alice.transport)
            assertTrue(alice.sendDm(bob, "alice after"))
            lab.await(1) {
                alice.tick()
                bob.tick()
                alice.count(bob, BOB_UNACKED) + bob.count(alice, "alice after") - 1
            }
            lab.assertConverged(listOf(alice, bob), atLeast = 5, conversation = dmThreadOf(alice, bob))
        }

    /** A blocked peer receives nothing held ([app.getknit.knit.mesh.InboundPipeline.runOwedReseal], the session-set contract §8). */
    @Test
    fun aBlockedPeerReceivesNothingHeldFour() =
        runBlocking {
            val (alice, bob) = aPairInTheSet()

            loseBobsChat(alice, bob)
            assertTrue(alice.sendDm(bob, HELD))
            lab.await(1) { bob.count(alice, HELD) }
            assertTrue(bob.sendDm(alice, BOB_UNACKED))
            val unacked = bob.ownMessageId(bob.dmWith(alice), BOB_UNACKED)
            val sealed = { sealsOf(bob, unacked) }
            lab.await(1) { sealed().size }
            bob.block(alice)

            assertNull("alice's declaration went out", alice.resetSession(bob))
            val declared = checkNotNull(alice.sessionSetWith(bob)?.set?.declared) { "alice declared nothing" }
            alice.manager.resealRecentDmsTo(bob.nodeId)
            assertTrue(
                "bob never took alice's declared session\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) {
                    alice.tick()
                    if (bob.sessionSetWith(alice)?.set?.session(declared) != null) 1 else 0
                },
            )

            // Only the DM's first seal stays lost after the restart: any new seal of it reaches Alice.
            repeat(2) { bob.tick() }
            val first = sealed()
            assertEquals("bob's DM sealed once", 1, first.size)
            val firstSig = firstSealSig(bob, unacked)
            lab.unlink(alice, bob)
            bob.restart()
            lab.link(alice, bob) {
                bob.transport.lossy(alice.transport) { wire -> wire.idIs(unacked) && wire.signed.toList() in first }
            }
            repeat(2) { bob.tick() }
            assertNothingNewSealed(alice, bob, unacked, firstSig)
            bob.unblock(alice)
            val openedUnder = awaitOpenedUnder(alice, bob, unacked, declared)
            assertEquals("bob's DM opened under alice's declared session", declared, SessionId.ofRootTag(openedUnder))
            bob.transport.lossy(alice.transport)
            assertTrue(alice.sendDm(bob, "alice after"))
            lab.await(1) {
                alice.tick()
                bob.tick()
                alice.count(bob, BOB_UNACKED) + bob.count(alice, "alice after") - 1
            }
            lab.assertConverged(listOf(alice, bob), atLeast = 5, conversation = dmThreadOf(alice, bob))
        }

    /** Alice and Bob in the set, linked, a DM each way and converged. */
    private suspend fun aPairInTheSet(): Pair<LabNode, LabNode> {
        val alice = lab.pqNode("alice").apply { setDisplayName("Alice") }
        val bob = lab.pqNode("bob").apply { setDisplayName("Bob") }
        lab.link(alice, bob)
        lab.awaitAcquainted(alice, bob)
        lab.befriend(alice, bob)
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        lab.awaitPinned(alice, bob, bob.publishedVersion())
        assertTrue(alice.sendDm(bob, "alice opens"))
        assertTrue(bob.sendDm(alice, "bob answers"))
        lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
        return alice to bob
    }

    /** Alice, her inbound drained, holds no copy of Bob's DM [unacked], and Bob's custody still holds its first seal, [firstSig]. */
    private suspend fun assertNothingNewSealed(
        alice: LabNode,
        bob: LabNode,
        unacked: String,
        firstSig: ByteArray,
    ) {
        alice.transport.awaitInboundDrained()
        assertEquals("bob's DM reached alice", 0, alice.count(bob, BOB_UNACKED))
        assertTrue("bob's custody holds the first seal", bob.custodySig(unacked)?.contentEquals(firstSig) == true)
    }

    /**
     * Waits until Bob's DM [unacked] is read in Alice's thread with her [declared] session live, and its open noted
     * ([LabNode.openedUnderTag], written after the open's commit, so the row can be read before it). The root tag it opened
     * under.
     */
    private suspend fun awaitOpenedUnder(
        alice: LabNode,
        bob: LabNode,
        unacked: String,
        declared: SessionId,
    ): Long {
        val reached =
            lab.tryAwait(1) {
                bob.tick()
                val live =
                    alice
                        .sessionSetWith(bob)
                        ?.set
                        ?.session(declared)
                        ?.state == SessionState.LIVE
                if (live && alice.count(bob, BOB_UNACKED) == 1 && alice.openedUnderTag(unacked) != null) 1 else 0
            }
        if (!reached) {
            fail(
                "bob's DM never reached alice sealed again under her declared session: ${alice.sessionSetWith(bob)?.set}, " +
                    "rows ${alice.count(bob, BOB_UNACKED)}, tag ${alice.openedUnderTag(unacked)}, opens noted " +
                    "${alice.openedUnderTagCount()} of ${alice.openedUnderTagCap()}\n${lab.report(listOf(alice, bob))}",
            )
        }
        return checkNotNull(alice.openedUnderTag(unacked))
    }

    /** The signature of the first lost seal of [node]'s DM [id], read before a restart builds a new, empty transport. */
    private fun firstSealSig(
        node: LabNode,
        id: String,
    ): ByteArray =
        node.transport.lost
            .first { it.idIs(id) }
            .sig

    /** Every distinct seal of [node]'s DM [id] its transport lost ([LabTransport.lost]). */
    private fun sealsOf(
        node: LabNode,
        id: String,
    ): Set<List<Byte>> =
        node.transport.lost
            .filter { it.idIs(id) }
            .map { it.signed.toList() }
            .toSet()

    /** Bob's chat frames to Alice are lost from here, and kept in his transport's [LabTransport.lost]. */
    private fun loseBobsChat(
        alice: LabNode,
        bob: LabNode,
    ) = bob.transport.lossy(alice.transport) { wire ->
        WireCodec.decodeEnvelope(wire.signed)?.let { it.senderId == bob.nodeId && it.type == FrameType.CHAT } == true
    }

    /** The held reaction, the attempts skipped, and the last row of Bob's reactions Alice saw before it. */
    private data class Premise(
        val emoji: String,
        val skips: Int,
        val before: Set<Pair<String, String>>,
    )

    /**
     * A blocked peer receives nothing held.
     * Each attempt holds a reaction to Alice's [target] with Bob's session live ([holdWithALiveSession]), runs
     * [LabNode.block], and reads the premise after it. An attempt whose reaction already went (a root move's flush can send
     * it once the session is live) must be seen landing at Alice: then it is skipped, logged as `MESHLAB-SKIP` and counted
     * in every assert message, its row becomes the baseline, and the next attempt starts once [LabNode.unblock]'s pass has
     * ended. One that never lands is held after all (read again: a flush's take-then-seal hides it for a moment), or else
     * a drop, which fails. Every attempt skipping fails.
     */
    private suspend fun heldOnceBlocked(
        alice: LabNode,
        bob: LabNode,
        target: String,
    ): Premise {
        var skips = 0
        var before = alice.reactions(target)
        for (emoji in REACTIONS) {
            holdWithALiveSession(alice, bob, target, emoji)
            // The premise is read once [LabNode.block]'s own acceptance pass has ended, never while its input is queued: a
            // [LabNode.unblock] written then would match the last pass's inputs and get no pass of its own.
            val passesBefore = bob.metrics.keys().acceptancePasses
            bob.block(alice)
            lab.await(1) { if (bob.metrics.keys().acceptancePasses > passesBefore) 1 else 0 }
            if (bob.manager.holdsReactionFor(alice.nodeId)) return Premise(emoji, skips, before)
            val arrived = suspend { alice.reactions(target) == setOf(bob.nodeId to emoji) }
            val settled =
                lab.tryAwait(1) {
                    alice.tick()
                    bob.tick()
                    if (arrived() || bob.manager.holdsReactionFor(alice.nodeId)) 1 else 0
                }
            check(settled) {
                "reaction $emoji neither reached alice nor stayed held: ${alice.reactions(target)}\n${lab.report(listOf(alice, bob))}"
            }
            if (!arrived()) return Premise(emoji, skips, before)
            skips++
            before = alice.reactions(target)
            println("MESHLAB-SKIP ${HeldWhileBlockedLabTest::class.simpleName}: reaction $emoji already went ($skips)")
            val passes = bob.metrics.keys().acceptancePasses
            bob.unblock(alice)
            lab.await(1) { if (bob.metrics.keys().acceptancePasses > passes) 1 else 0 }
        }
        error("every attempt's reaction already went: $skips skipped\n${lab.report(listOf(alice, bob))}")
    }

    /**
     * Apart, Bob declares a loss and reacts with [emoji] to Alice's [target], which is held: no session Alice holds yet.
     * Together again, Alice hears the declaration and writes under it, which makes Bob's session live; each re-offer ticks
     * both nodes. The flush the declaration's own root move runs ([app.getknit.knit.mesh.MeshMetrics.onHeldRootPass]) is
     * awaited before the reaction.
     */
    private suspend fun holdWithALiveSession(
        alice: LabNode,
        bob: LabNode,
        target: String,
        emoji: String,
    ) {
        lab.unlink(alice, bob)
        val rootPasses = { bob.metrics.keys().heldRootPasses }
        val passes = rootPasses()
        assertEquals(null, bob.resetSession(alice))
        val declared = checkNotNull(bob.sessionSetWith(alice)?.set?.declared) { "bob declared nothing" }
        assertTrue("bob's root move never flushed", lab.tryAwait(1) { if (rootPasses() > passes) 1 else 0 })
        bob.react(bob.dmWith(alice), target, emoji)
        assertTrue("held: no session Alice holds yet", bob.manager.holdsReactionFor(alice.nodeId))

        lab.link(alice, bob)
        assertTrue(
            "alice never heard bob's declaration: ${alice.sessionSetWith(bob)?.set}",
            lab.tryAwait(1) { if (alice.holds(bob, declared)) 1 else 0 },
        )
        val text = "after the declaration $emoji"
        assertTrue(alice.sendDm(bob, text))
        assertTrue(
            "bob never read alice's DM\n${lab.report(listOf(alice, bob))}",
            lab.tryAwait(1) {
                alice.tick()
                bob.count(alice, text)
            },
        )
        assertTrue(
            "bob's declared session never went live: ${bob.sessionSetWith(alice)?.set}",
            lab.tryAwait(1) { if (bob.sessionSetWith(alice)?.set?.let(SendRules::firstLive) != null) 1 else 0 },
        )
    }

    /** Whether this node holds [peer]'s session [id], re-offering custody each try so a dropped declaration goes again. */
    private suspend fun LabNode.holds(
        peer: LabNode,
        id: SessionId,
    ): Boolean {
        peer.tick()
        tick()
        return sessionSetWith(peer)
            ?.set
            ?.sessions
            .orEmpty()
            .any { it.id == id }
    }

    private companion object {
        const val HELD = "alice's held dm"
        const val BOB_UNACKED = "bob's unacked dm"
        const val NEXT = "bob's next dm"

        /** The reactions the premise's attempts use in turn ([heldOnceBlocked]). */
        val REACTIONS = listOf("👍", "❤️", "😂")
    }
}

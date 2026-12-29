package app.getknit.knit.mesh.lab

import app.getknit.knit.data.message.Conversations
import app.getknit.knit.mesh.DmReceiptPath
import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.crypto.ratchet.set.SendRules
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.WireCodec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList

/**
 * An act that brings a peer into the keep set sends at once what waited on its consent (the session-set contract §8,
 * revision 173), as the peer's next keys would: here a DM left pending goes at [LabNode.unblock], with nothing heard
 * from the peer.
 *
 * Alice and Bob are in the set; apart, Alice restores from a backup, so her state loss toward Bob is owed with nothing
 * declared and any seal toward him needs a flagged start, the declaration's mint (revision 175 moved the premise here: a
 * standing's declared session now stays the send candidate whatever the peer's prekeys do). In `blockedNodeIds`, Bob
 * gives no consent, and the DM waits (revision 169); a request's ✓✓ waits the same way.
 */
@RunWith(RobolectricTestRunner::class)
class KeepSetEntryFlushLabTest {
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
     * At [LabNode.unblock], with the pair still apart: the DM that waited goes then, flagged on a new declaration, with
     * no keys or profile of Bob's. On a clean link Bob reads it and the pair converges.
     */
    @Test
    fun aDmThatWaitedOnConsentGoesAtOnce() =
        runBlocking {
            val (alice, bob) = inTheSet()
            restoredWithBobBlocked(alice, bob)
            assertTrue(alice.sendDm(bob, TEXT))
            assertTrue("the DM waits", alice.ownRow(bob, TEXT).pendingKey)
            val prekey = alice.pinned(bob.nodeId)?.prekeyId
            alice.unblock(bob)
            val went = lab.tryAwait(1, FLUSH_MS) { if (alice.ownRow(bob, TEXT).pendingKey) 0 else 1 }
            assertTrue("bob is back in the keep set", alice.manager.pqKeepSet().keeps(bob.nodeId))
            assertTrue("the DM that waited went\n${lab.report(listOf(alice, bob))}", went)
            assertEquals("no keys of bob's arrived", prekey, alice.pinned(bob.nodeId)?.prekeyId)
            val now = checkNotNull(alice.sessionSetWith(bob)).set
            assertTrue("flagged", checkNotNull(now.session(checkNotNull(now.declared))).flagged)
            lab.link(alice, bob)
            lab.await(1) { bob.count(alice, TEXT) }
            converged(alice, bob)
        }

    /**
     * A first delivery from a set peer outside the keep set, whose ✓✓ would need a mint: the ✓✓ goes in no form, sealed or
     * clear, until the user accepts the request (revisions 169 and 173). At the accept, with the pair still apart, it
     * goes sealed on a new flagged declaration; on a link Bob holds Alice's ✓✓ and the pair converges.
     */
    @Test
    fun aTickTowardARequestWaitsInEveryFormUntilTheAccept() =
        runBlocking {
            val (alice, bob) = aRequestRestored()
            requestWithItsTickHeld(alice, bob)
            val flushed = alice.heldFlushes()
            val before = alice.custodyIdsTo(bob)

            alice.accept(bob.nodeId)
            val apart = goesDeclaredWhileApart(alice, bob, before, flushed)
            tickedAndConverged(alice, bob, apart)
        }

    /**
     * The same request, accepted while Alice's mesh is stopped (paused, so the hold in memory survives): the first pass
     * after the start sends what waits toward every peer in the keep set, read from state, so the ✓✓ goes then.
     */
    @Test
    fun aTickTowardARequestGoesAtTheStartAfterAnAcceptWhileStopped() =
        runBlocking {
            val (alice, bob) = aRequestRestored()
            requestWithItsTickHeld(alice, bob)
            val flushed = alice.heldFlushes()
            val before = alice.custodyIdsTo(bob)

            alice.pauseMesh()
            alice.accept(bob.nodeId)
            alice.resumeMesh()
            val apart = goesDeclaredWhileApart(alice, bob, before, flushed)
            tickedAndConverged(alice, bob, apart)
        }

    /** The same DM, with [LabNode.unblock] while Alice's mesh is stopped: it goes at the start, apart. */
    @Test
    fun aDmThatWaitedOnConsentGoesAtTheStartWhenTheListMovedWhileStopped() =
        runBlocking {
            val (alice, bob) = inTheSet()
            restoredWithBobBlocked(alice, bob)
            assertTrue(alice.sendDm(bob, TEXT))
            assertTrue("the DM waits", alice.ownRow(bob, TEXT).pendingKey)

            alice.pauseMesh()
            alice.unblock(bob)
            alice.resumeMesh()
            val went = lab.tryAwait(1, FLUSH_MS) { if (alice.ownRow(bob, TEXT).pendingKey) 0 else 1 }
            assertTrue("the DM that waited went at the start\n${lab.report(listOf(alice, bob))}", went)
            lab.link(alice, bob)
            lab.await(1) { bob.count(alice, TEXT) }
            converged(alice, bob)
        }

    /** The same DM, with [LabNode.unblock] while Alice's phone is down (a cold launch after): it goes at the start, apart. */
    @Test
    fun aDmThatWaitedOnConsentGoesAtAColdStartWhenTheListMovedWhileDown() =
        runBlocking {
            val (alice, bob) = inTheSet()
            restoredWithBobBlocked(alice, bob)
            assertTrue(alice.sendDm(bob, TEXT))
            assertTrue("the DM waits", alice.ownRow(bob, TEXT).pendingKey)

            alice.restart { unblock(bob) }
            val went = lab.tryAwait(1, FLUSH_MS) { if (alice.ownRow(bob, TEXT).pendingKey) 0 else 1 }
            assertTrue("the DM that waited went at the cold start\n${lab.report(listOf(alice, bob))}", went)
            lab.link(alice, bob)
            lab.await(1) { bob.count(alice, TEXT) }
            converged(alice, bob)
        }

    /**
     * The user replies to the request instead (§6: the reply puts Bob in the keep set, and revision 170 makes it consent at
     * its own seal): the ✓✓ and the reaction held toward Bob go too (revision 174). The ✓✓ goes at once while apart. The
     * reaction is an answer, which goes only under a session Bob holds, so it waits for Bob's answer to make Alice's
     * declared session live, and goes at that confirmation or the 60 s pass, never at a heal.
     */
    @Test
    fun aTickAndAReactionHeldTowardARequestGoWhenTheUserReplies() =
        runBlocking {
            val (alice, bob) = aRequestRestored()
            val id = requestWithItsTickHeld(alice, bob)
            val flushed = alice.heldFlushes()
            alice.react(alice.dmWith(bob), id, THUMBS)
            assertTrue("the reaction is held", alice.manager.holdsReactionFor(bob.nodeId))
            val before = alice.custodyIdsTo(bob)

            assertTrue(alice.sendDm(bob, "alice replies"))
            val reply = alice.ownMessageId(alice.dmWith(bob), "alice replies")
            tickedFromWhatWentApart(alice, bob, goesDeclaredWhileApart(alice, bob, before, flushed, except = setOf(reply)))
            lab.link(alice, bob)
            lab.await(1) { bob.count(alice, "alice replies") }
            assertTrue(
                "bob's answer never made alice's declaration live",
                lab.tryAwait(1) { if (alice.sessionSetWith(bob)?.set?.let(SendRules::firstLive) != null) 1 else 0 },
            )
            // At the confirmation, or the 60 s pass: never a heal.
            val reacted =
                lab.tryAwait(1) {
                    alice.tick()
                    if (bob.reactions(id) == setOf(alice.nodeId to THUMBS)) 1 else 0
                }
            assertTrue(
                "the held reaction never reached bob: alice holds it: ${alice.manager.holdsReactionFor(bob.nodeId)}\n" +
                    lab.report(listOf(alice, bob)),
                reacted,
            )
            tickedAndConverged(alice, bob)
        }

    /**
     * A reaction held toward a request, then the accept: the reaction is an answer, so it waits for a session Bob holds.
     * Once Bob's answer makes Alice's declaration live it goes at the confirmation or the 60 s pass (the supervisor's
     * ruling on revision 174), not at the next heal.
     */
    @Test
    fun aReactionHeldTowardARequestGoesOnceTheSessionIsLive() =
        runBlocking {
            val (alice, bob) = aRequestRestored()
            val id = requestWithItsTickHeld(alice, bob)
            val flushed = alice.heldFlushes()
            alice.react(alice.dmWith(bob), id, THUMBS)
            assertTrue("the reaction is held", alice.manager.holdsReactionFor(bob.nodeId))
            val before = alice.custodyIdsTo(bob)

            alice.accept(bob.nodeId)
            tickedFromWhatWentApart(alice, bob, goesDeclaredWhileApart(alice, bob, before, flushed))
            lab.link(alice, bob)
            assertTrue(bob.sendDm(alice, "bob after the accept"))
            lab.await(1) { alice.count(bob, "bob after the accept") }
            assertTrue(
                "bob's answer never made alice's declaration live",
                lab.tryAwait(1) { if (alice.sessionSetWith(bob)?.set?.let(SendRules::firstLive) != null) 1 else 0 },
            )
            // The 60 s pass, never a heal.
            val reacted =
                lab.tryAwait(1) {
                    alice.tick()
                    if (bob.reactions(id) == setOf(alice.nodeId to THUMBS)) 1 else 0
                }
            assertTrue(
                "the held reaction never reached bob: alice holds it: ${alice.manager.holdsReactionFor(bob.nodeId)}\n" +
                    lab.report(listOf(alice, bob)),
                reacted,
            )
            tickedAndConverged(alice, bob)
        }

    /**
     * Bob writes Alice, a request now, over a link that drops every chat and receipt frame of hers and records what she
     * sends him. Her ✓✓ goes in no form: no cleartext receipt and no sealed frame, and it is held. Returns Bob's DM's id.
     */
    private suspend fun requestWithItsTickHeld(
        alice: LabNode,
        bob: LabNode,
    ): String {
        // What Alice already holds (her earlier frames, her declaration) is re-served at the link-up: only a new frame counts.
        val already = alice.custodyIds()
        val sent = CopyOnWriteArrayList<String>()
        lab.link(alice, bob) {
            alice.transport.lossy(bob.transport) { wire ->
                val env = WireCodec.decodeEnvelope(wire.signed)?.takeIf { it.senderId == alice.nodeId }
                val dropped = env?.type == FrameType.CHAT || env?.type == FrameType.RECEIPT
                if (dropped && env.id !in already) sent.add(env.type)
                dropped
            }
        }
        assertTrue(bob.sendDm(alice, BOB_WRITES))
        lab.await(1) { alice.count(bob, BOB_WRITES) }
        val id = bob.ownMessageId(bob.dmWith(alice), BOB_WRITES)
        assertTrue("a request", alice.isRequest(bob))
        // The ✓✓'s decision: held for Bob's consent. Then nothing of it went, in either form.
        lab.await(1) { if (id in alice.manager.withheldTicksFor(bob.nodeId)) 1 else 0 }
        assertFalse("a cleartext ✓✓ went toward a set peer outside the keep set: $sent", FrameType.RECEIPT in sent)
        assertTrue("nothing sealed went toward the request: $sent", FrameType.CHAT !in sent)
        lab.unlink(alice, bob)
        return id
    }

    /**
     * Apart: the held ✓✓ went, sealed, under a flagged declaration of Alice's: her restore's, owed until the act. The sign is
     * Alice's held-flush counter ([heldFlushes]) past [flushed], its value once the request's ✓✓ was held: it moves only
     * once the act's tick is sealed and handed to custody. Neither an empty hold nor a new frame says that. The hold is
     * detached before the seal (and given back on a decline), and the act mints its declaration's own frame (a ctl 1, or
     * the accept's sealed profile, ctl 8) before it flushes the ✓✓, so both held while the seal was still running: Alice
     * then sealed the tick after the link came up, and a gate keyed to her frames at that moment ate it (crypto-owner #27's
     * trace). Returns Alice's frames to Bob in custody then, the tick's among them: the proof is [tickedFromWhatWentApart],
     * Bob holding the ✓✓ from those frames alone. [before] and [except] (the reply's own DM) are what was there already.
     */
    private suspend fun goesDeclaredWhileApart(
        alice: LabNode,
        bob: LabNode,
        before: Set<String>,
        flushed: Long,
        except: Set<String> = emptySet(),
    ): Set<String> {
        // The tick's own seal, still unlinked: the counter, never the hold or a frame count (KDoc).
        val went =
            lab.tryAwait(1, FLUSH_MS) {
                val newFrame = (alice.custodyIdsTo(bob) - before - except).isNotEmpty()
                if (newFrame && alice.heldFlushes() > flushed) 1 else 0
            }
        assertTrue(
            "the held ✓✓ was never sealed apart: held ${alice.manager.withheldTicksFor(bob.nodeId)}, flushes " +
                "${alice.heldFlushes()} (was $flushed)\n${lab.report(listOf(alice, bob))}",
            went,
        )
        assertTrue("still held: ${alice.manager.withheldTicksFor(bob.nodeId)}", alice.manager.withheldTicksFor(bob.nodeId).isEmpty())
        val set = checkNotNull(alice.sessionSetWith(bob)).set
        val declared = checkNotNull(set.declared) { "alice declared nothing" }
        // Its frame declares, or one ahead of it did: the restore's owed declaration, minted at the act.
        assertTrue("flagged: $set", checkNotNull(set.session(declared)).flagged)
        return alice.custodyIdsTo(bob)
    }

    /**
     * The ✓✓ went in a frame Alice minted apart: on a link that loses every chat and receipt frame of hers not in [apart],
     * Bob holds her ✓✓ for his DM. A ✓✓ that a declining seal gave back to the hold, sent later in a new frame (Bob's
     * answers, a 60 s pass, the link-up), never reaches him here. The link then goes; what it ate is in custody, re-served at
     * the next link-up.
     */
    private suspend fun tickedFromWhatWentApart(
        alice: LabNode,
        bob: LabNode,
        apart: Set<String>,
    ) {
        lab.link(alice, bob) {
            alice.transport.lossy(bob.transport) { wire ->
                val env = WireCodec.decodeEnvelope(wire.signed)?.takeIf { it.senderId == alice.nodeId }
                (env?.type == FrameType.CHAT || env?.type == FrameType.RECEIPT) && env.id !in apart
            }
        }
        val ticked = lab.tryAwait(1) { if (BOB_WRITES in bob.missingAcks(bob.dmWith(alice), listOf(alice, bob))) 0 else 1 }
        assertTrue(
            "bob never held alice's ✓✓ from her frames minted apart; minted since: ${alice.custodyIdsTo(bob) - apart}\n" +
                lab.report(listOf(alice, bob)),
            ticked,
        )
        lab.unlink(alice, bob)
    }

    /**
     * On a clean link Bob holds Alice's ✓✓ for his DM, and the pair converges. With [apart], Bob first holds it from Alice's
     * frames minted apart alone ([tickedFromWhatWentApart]).
     */
    private suspend fun tickedAndConverged(
        alice: LabNode,
        bob: LabNode,
        apart: Set<String>? = null,
    ) {
        if (apart != null) tickedFromWhatWentApart(alice, bob, apart)
        lab.link(alice, bob)
        val ticked = lab.tryAwait(1) { if (BOB_WRITES in bob.missingAcks(bob.dmWith(alice), listOf(alice, bob))) 0 else 1 }
        assertTrue("bob never held alice's ✓✓\n${lab.report(listOf(alice, bob))}", ticked)
        assertEquals("no cleartext answer reached bob", 0L, bob.drops(DropReason.CLEARTEXT_ANSWER_FROM_SEALING_PEER))
        converged(alice, bob)
    }

    /** Alice and Bob met, befriended, and each wrote once, both in the set. */
    private suspend fun inTheSet(): Pair<LabNode, LabNode> {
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
        lab.awaitTickedBothWays(alice, bob)
        assertTrue("in the set", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)
        return alice to bob
    }

    /**
     * Revision 175 moved this class's premise. Before it, a standing declaration whose session the peer's new prekeys left
     * behind made every seal toward Bob a mint, which consent held; since 175 the declared session stays the candidate and
     * such a seal goes under it. A seal toward a set peer now needs a mint only while a state loss is owed with nothing
     * declared, as after a restore. Apart, Alice restores from a backup taken after [LabNode.block] (on the restored
     * files): her DM thread with him puts him among the peers the restore wiped, so her state loss toward him is
     * owed, and its declaration waits for his consent.
     */
    private suspend fun restoredWithBobBlocked(
        alice: LabNode,
        bob: LabNode,
    ) {
        lab.unlink(alice, bob)
        alice.restoreFromBackup { block(bob) }
        assertFalse("outside alice's keep set", alice.manager.pqKeepSet().keeps(bob.nodeId))
        // The acceptance pass reads `blockedNodeIds` first, so [LabNode.unblock] is then a diff of its own.
        lab.await(1) { if (alice.metrics.keys().acceptancePasses > 0) 1 else 0 }
    }

    /**
     * The same premise for a request (revision 175 moved it as for [restoredWithBobBlocked]). Alice and Bob meet and Bob
     * writes; Alice neither accepts nor writes back, so Bob is a request outside her keep set, and both are in the set. Apart,
     * Alice restores: Bob's thread puts him among the peers the restore wiped, so her state loss toward him is owed and its
     * declaration waits for his consent. Bob declares on demand, so his next frames carry an init she can add (a heard loss,
     * which her owed state loss survives) and she reads him; her ✓✓ then needs that mint.
     */
    private suspend fun aRequestRestored(): Pair<LabNode, LabNode> {
        val alice = lab.pqNode("alice").apply { setDisplayName("Alice") }
        val bob = lab.pqNode("bob").apply { setDisplayName("Bob") }
        lab.link(alice, bob)
        lab.awaitAcquainted(alice, bob)
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        lab.awaitPinned(alice, bob, bob.publishedVersion())
        assertTrue(bob.sendDm(alice, "bob opens"))
        lab.await(1) { alice.count(bob, "bob opens") }
        assertTrue("a request", alice.isRequest(bob))
        assertTrue("in the set", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)
        lab.unlink(alice, bob)
        alice.restoreFromBackup()
        assertFalse("outside alice's keep set", alice.manager.pqKeepSet().keeps(bob.nodeId))
        assertNull("bob's declaration went out", bob.resetSession(alice))
        return alice to bob
    }

    /** Bob answers and Alice reads it; then the oracle over the room (Alice's removal dropped the old DM thread on her side). */
    private suspend fun converged(
        alice: LabNode,
        bob: LabNode,
    ) {
        assertTrue(bob.sendDm(alice, "bob after"))
        lab.await(1) { alice.count(bob, "bob after") }
        assertTrue(alice.sendRoom("after"))
        lab.assertConverged(listOf(alice, bob), atLeast = 1) { Conversations.NEARBY }
        // Revision 174: toward a set peer no ✓✓ went as the cleartext receipt, in any exit; read off Bob's custody, which
        // carries whatever Alice originated, and hers.
        for (node in listOf(alice, bob)) {
            assertEquals("a cleartext receipt in ${node.name}'s custody", 0, node.custodySignedBytes(FrameType.RECEIPT).size)
        }
    }

    /**
     * The DM ✓✓ this node sealed from a hold and handed to custody ([DmReceiptPath.HELD_FLUSH]): a consent-held ✓✓'s flush
     * at the act counts here once its tick is originated, never at the hold's detach.
     */
    private fun LabNode.heldFlushes(): Long = metrics.receipts().receiptsDmSealedBy[DmReceiptPath.HELD_FLUSH] ?: 0L

    /** This node's own row in its DM thread with [peer] whose body is [text]. */
    private suspend fun LabNode.ownRow(
        peer: LabNode,
        text: String,
    ) = ownMessageId(dmWith(peer), text).let { id ->
        messages.observeNewestMessages(dmWith(peer), MeshLab.WINDOW).first().single { it.id == id }
    }

    private companion object {
        const val TEXT = "to bob"
        const val BOB_WRITES = "bob writes"
        const val THUMBS = "\uD83D\uDC4D"

        /** How long [LabNode.unblock]'s flush may take; nothing else would send the DM while the pair is apart. */
        const val FLUSH_MS = 10_000L
    }
}

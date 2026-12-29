package app.getknit.knit.mesh.lab

import app.getknit.knit.data.message.Conversations
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The DM the user is sending counts as consent at its own seal (the session-set contract §6, revisions 169 and 170).
 * Android seals a DM before it stores the row, and the keep set's "wrote a DM to" half reads stored rows, so toward a peer
 * outside the keep set a start the core would flag (a declaration's mint, revision 169) would wait for the peer's next
 * keys. The DM goes at once, flagged, and the peer adds its init; toward a peer in `blockedNodeIds` it gets no consent
 * from itself.
 *
 * Each case: Alice and Bob in the set; apart, Alice declares and Bob leaves her keep set; Bob's prekeys move on and Alice
 * pins them over a link that loses every chat frame of hers. Since revision 175 her declared session stays the candidate,
 * so only a declaration owed (the 48 h retry) makes the DM's seal a mint.
 */
@RunWith(RobolectricTestRunner::class)
class UserDmConsentLabTest {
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

    /** A removed contact with a declaration owed (the 48 h retry): Alice's DM goes at once and mints it. */
    @Test
    fun aDmToARemovedContactWithADeclarationOwedGoesAtOnce() =
        runBlocking {
            val (alice, bob) = inTheSet()
            val first = standingWithMovedPrekeys(alice, bob, leave = { alice.removeContact(bob) })
            // lab-lint: allow clock-jump-over-48h — the 48 h retry falling due is the subject, and no heal or restart follows
            lab.clock.advance(PAST_THE_RETRY_MS)
            goesAtOnceAndConverges(alice, bob, first)
        }

    /**
     * A removed contact, the declaration standing after Bob's prekeys moved on: since revision 175 the declared session is
     * still the only candidate, so Alice's DM goes at once under it, flagged with its init, and nothing is minted. On a clean
     * link Bob adds that declaration and reads the DM, and the pair converges.
     */
    @Test
    fun aDmToARemovedContactWithItsDeclarationStandingGoesUnderIt() =
        runBlocking {
            val (alice, bob) = inTheSet()
            val first = standingWithMovedPrekeys(alice, bob, leave = { alice.removeContact(bob) })
            val declaredBefore = alice.metrics.keys().dmLossesDeclared
            assertTrue(alice.sendDm(bob, TEXT))
            assertFalse("the user's DM waited", alice.ownRow(bob, TEXT).pendingKey)
            assertEquals("under the standing declaration", first, alice.sessionSetWith(bob)?.set?.declared)
            assertEquals("nothing declared", declaredBefore, alice.metrics.keys().dmLossesDeclared)

            lab.link(alice, bob)
            val added = lab.tryAwait(1) { if (bob.sessionSetWith(alice)?.set?.session(first) != null) 1 else 0 }
            assertTrue("bob never added alice's declaration\n${lab.report(listOf(alice, bob))}", added)
            lab.await(1) { bob.count(alice, TEXT) }
            converged(alice, bob)
        }

    /** A request Alice hasn't accepted (Bob wrote after she removed him), a declaration owed: her reply goes at once. */
    @Test
    fun aReplyToAnUnacceptedRequestWithADeclarationOwedGoesAtOnce() =
        runBlocking {
            val (alice, bob) = inTheSet()
            val first = standingWithMovedPrekeys(alice, bob, leave = { alice.removeContact(bob) })
            // lab-lint: allow clock-jump-over-48h — the 48 h retry falling due is the subject, and no heal or restart follows
            lab.clock.advance(PAST_THE_RETRY_MS)
            // Bob writes once the retry is due, so his DM is no older than the frames the oracle's custody compares.
            lab.link(alice, bob) { alice.transport.lossy(bob.transport) { isChatFrom(alice, it) } }
            assertTrue(bob.sendDm(alice, "bob writes"))
            lab.await(1) { alice.count(bob, "bob writes") }
            lab.unlink(alice, bob)
            assertTrue("a request", alice.isRequest(bob))
            assertEquals("nothing minted toward a request", first, alice.sessionSetWith(bob)?.set?.declared)
            goesAtOnceAndConverges(alice, bob, first)
        }

    /**
     * A removed contact, then [LabNode.block]: her DM gets no consent from itself, so it mints nothing. Since revision
     * 175 her standing declaration is still its candidate, so it goes under it at once, as any seal toward a peer in
     * `blockedNodeIds` under a held session does: consent gates a mint, not a seal. After [LabNode.unblock], her next
     * DM goes too, and every DM converges. That a DM toward a peer in `blockedNodeIds` whose seal needs a mint waits is
     * [KeepSetEntryFlushLabTest]'s DM cases' premise. Every DM is
     * checked both ways; the oracle then compares custody and profiles with no room post. A receipt lost at the session cap
     * is a separate open item and is not judged here.
     */
    @Test
    fun aDmOutsideTheKeepSetGoesUnderTheHeldSessionAndMintsNothing() =
        runBlocking {
            val (alice, bob) = inTheSet()
            val first = standingWithMovedPrekeys(alice, bob, leave = { alice.removeContact(bob) })
            alice.block(bob)
            val declaredBefore = alice.metrics.keys().dmLossesDeclared
            assertTrue(alice.sendDm(bob, TEXT))
            assertFalse("the DM went under the standing declaration", alice.ownRow(bob, TEXT).pendingKey)
            assertEquals("nothing minted", first, alice.sessionSetWith(bob)?.set?.declared)
            assertEquals("nothing declared", declaredBefore, alice.metrics.keys().dmLossesDeclared)

            alice.unblock(bob)
            assertTrue(alice.sendDm(bob, "afterwards"))
            assertFalse("the user's DM waited", alice.ownRow(bob, "afterwards").pendingKey)
            lab.link(alice, bob)
            bob.rotatePrekeysNow()
            lab.await(1) { bob.count(alice, TEXT) }
            lab.await(1) { bob.count(alice, "afterwards") }
            assertTrue(bob.sendDm(alice, "bob after"))
            lab.await(1) { alice.count(bob, "bob after") }
            lab.assertConverged(listOf(alice, bob), atLeast = 0) { Conversations.NEARBY }
            // Revision 174: no ✓✓ went as the cleartext receipt, in either custody.
            for (node in listOf(alice, bob)) {
                assertEquals("a cleartext receipt in ${node.name}'s custody", 0, node.custodySignedBytes(FrameType.RECEIPT).size)
            }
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
     * Apart, Alice declares and Bob leaves her keep set ([leave]); Bob's prekeys move on and Alice pins them over a link
     * that loses every chat frame of hers, so Bob hears nothing of hers and her declared session no longer names his
     * prekeys. Returns her declared session, standing.
     */
    private suspend fun standingWithMovedPrekeys(
        alice: LabNode,
        bob: LabNode,
        leave: suspend () -> Unit,
    ): SessionId {
        lab.unlink(alice, bob)
        assertNull("alice's declaration went out", alice.resetSession(bob))
        val first = checkNotNull(alice.sessionSetWith(bob)?.set?.declared) { "alice declared nothing" }
        leave()
        assertFalse("outside alice's keep set", alice.manager.pqKeepSet().keeps(bob.nodeId))
        val before = checkNotNull(alice.pinned(bob.nodeId)?.prekeyId)
        bob.rotatePrekeysNow()
        // Armed before the link-up's own sends, so the digest exchange can't hand Bob her frames either.
        lab.link(alice, bob) { alice.transport.lossy(bob.transport) { isChatFrom(alice, it) } }
        lab.await(1) { if ((alice.pinned(bob.nodeId)?.prekeyId ?: 0) > before) 1 else 0 }
        lab.unlink(alice, bob)
        assertEquals("nothing toward bob minted while he was outside the keep set", first, alice.sessionSetWith(bob)?.set?.declared)
        return first
    }

    /**
     * Alice writes Bob: the DM seals at once (not parked), on a new declaration of hers, flagged, in place of [first]. On a
     * clean link Bob adds it and reads the DM, and the pair converges with his answer.
     */
    private suspend fun goesAtOnceAndConverges(
        alice: LabNode,
        bob: LabNode,
        first: SessionId,
    ) {
        assertTrue(alice.sendDm(bob, TEXT))
        assertFalse("the user's DM waited", alice.ownRow(bob, TEXT).pendingKey)
        val record = checkNotNull(alice.sessionSetWith(bob))
        val declared = checkNotNull(record.set.declared) { "alice declared nothing" }
        assertNotEquals("the DM declared anew", first, declared)
        assertTrue("flagged", checkNotNull(record.set.session(declared)).flagged)
        assertNull("nothing left owed", record.set.owedDeclaration)

        lab.link(alice, bob)
        val added = lab.tryAwait(1) { if (bob.sessionSetWith(alice)?.set?.session(declared) != null) 1 else 0 }
        assertTrue("bob never added alice's declaration\n${lab.report(listOf(alice, bob))}", added)
        lab.await(1) { bob.count(alice, TEXT) }
        converged(alice, bob)
    }

    /**
     * Bob answers and Alice reads it; then the oracle, over the room: Alice's removal dropped the thread's older messages on
     * her phone only, so the DM thread legitimately differs (`BlockAndRequestLabTest`'s removal case).
     */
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

    private fun isChatFrom(
        node: LabNode,
        wire: WireEnvelope,
    ): Boolean = WireCodec.decodeEnvelope(wire.signed)?.let { it.type == FrameType.CHAT && it.senderId == node.nodeId } == true

    /** This node's own row in its DM thread with [peer] whose body is [text]. */
    private suspend fun LabNode.ownRow(
        peer: LabNode,
        text: String,
    ) = ownMessageId(dmWith(peer), text).let { id ->
        messages.observeNewestMessages(dmWith(peer), MeshLab.WINDOW).first().single { it.id == id }
    }

    private companion object {
        const val TEXT = "to bob"

        /** Past the standing declaration's 48 h retry (§6), by an hour. */
        const val PAST_THE_RETRY_MS = 49 * 60 * 60_000L
    }
}

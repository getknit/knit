package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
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
 * A reaction toward a peer in the session set (the knit-pair contract `session-set` §8, revisions 147 to 149): its seal
 * draws the stamp, and our own row takes that draw in the seal's unit, so the reactor's row and the frame keep one clock
 * and every later change stamps after it.
 */
@RunWith(RobolectricTestRunner::class)
class SetReactionLabTest {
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
     * Bob declares a loss while the pair is apart, so his reaction to Alice's DM has no session she holds to answer under
     * and is held. When they meet again Alice writes under his declared session, which confirms it; Bob's heal flushes the
     * held reaction as his current state, and Bob then changes it twice inside one second.
     *
     * Oracle: Alice receives the flushed reaction, both sides end on Bob's last reaction and nothing else, and the pair
     * converges.
     */
    @Test
    fun aHeldReactionFlushedTowardASetPeerAndChangedTwiceInOneSecondEndsTheSameOnBoth() =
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
            assertTrue("in the set", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)
            val target = alice.ownMessageId(alice.dmWith(bob), "react to this")

            // Apart, Bob declares; his reaction has no session Alice holds to answer under, so it is held.
            lab.unlink(alice, bob)
            assertEquals(null, bob.resetSession(alice))
            val declared = checkNotNull(bob.sessionSetWith(alice)?.set?.declared) { "bob declared nothing" }
            bob.react(bob.dmWith(alice), target, THUMBS)
            assertTrue("held: no session Alice holds yet", bob.manager.holdsReactionFor(alice.nodeId))

            // Together again: Alice hears the declaration and writes under the session it started, which confirms it for
            // Bob; his heal then flushes the hold as Bob's current state.
            lab.link(alice, bob)
            assertTrue(
                "alice never heard bob's declaration: ${alice.sessionSetWith(bob)?.set}",
                lab.tryAwait(1) { if (alice.holds(bob, declared)) 1 else 0 },
            )
            assertTrue(alice.sendDm(bob, "after the declaration"))
            assertTrue(
                "bob never read alice's DM: bob's set ${bob.sessionSetWith(alice)?.set}\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) {
                    reoffer(alice, bob)
                    bob.count(alice, "after the declaration")
                },
            )
            // The heal flushes what is held: confirming the declared session moves no root, so no root move flushes it.
            bob.heal()
            assertFalse("the heal flushed the hold", bob.manager.holdsReactionFor(alice.nodeId))
            val flushed = setOf(bob.nodeId to THUMBS)
            assertTrue(
                "the held reaction never reached alice: ${alice.reactions(target)}, bob still holds it: " +
                    "${bob.manager.holdsReactionFor(alice.nodeId)}, bob's set ${bob.sessionSetWith(alice)?.set}, alice's set " +
                    "${alice.sessionSetWith(bob)?.set}\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) {
                    reoffer(alice, bob)
                    if (bob.manager.holdsReactionFor(alice.nodeId)) bob.heal()
                    if (alice.reactions(target) == flushed) 1 else 0
                },
            )

            // Two changes inside one second: the stamps still order, so the last one wins on both sides.
            bob.react(bob.dmWith(alice), target, HEART)
            bob.react(bob.dmWith(alice), target, LAUGH)
            val last = setOf(bob.nodeId to LAUGH)
            assertTrue(
                "the reactions never converged: alice ${alice.reactions(target)}, bob ${bob.reactions(target)}\n" +
                    lab.report(listOf(alice, bob)),
                lab.tryAwait(1) {
                    reoffer(alice, bob)
                    if (alice.reactions(target) == last && bob.reactions(target) == last) 1 else 0
                },
            )
            lab.assertConverged(listOf(alice, bob), atLeast = 3, conversation = dmThreadOf(alice, bob))
            assertEquals("bob's row", last, bob.reactions(target))
            assertEquals("alice's row", last, alice.reactions(target))
        }

    /** Each node's custody re-offer to the other, as its 60 s pass does: a frame chaos dropped on the link goes again. */
    private suspend fun reoffer(vararg nodes: LabNode) = nodes.forEach { it.tick() }

    /** Whether this node holds [peer]'s session [id], re-offering custody each try so a dropped declaration goes again. */
    private suspend fun LabNode.holds(
        peer: LabNode,
        id: SessionId,
    ): Boolean {
        reoffer(peer, this)
        return sessionSetWith(peer)
            ?.set
            ?.sessions
            .orEmpty()
            .any { it.id == id }
    }

    private companion object {
        const val THUMBS = "👍"
        const val HEART = "❤️"
        const val LAUGH = "😂"
    }
}

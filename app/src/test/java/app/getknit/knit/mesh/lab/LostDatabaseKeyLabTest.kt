package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.PqAskPlanner
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList
import app.getknit.knit.mesh.crypto.ratchet.set.DropReason as SetDropReason

/**
 * A lost database key applies option (d)'s answered record (the session-set contract §3, revisions 176 and 183). Alice and
 * Bob are in the set; Alice declares, and Bob answers under her declaration. Bob then loses his database key: `knit.db`
 * goes, Alice's pin and his acceptance of her with it (it stood on the DMs he wrote), and `identity.key` stays with the
 * record of what he answered. He pins her again by first use at her profile, and a copy of her declaration that her
 * custody serves again reaches him.
 *
 * Oracle: the re-served declaration adds nothing at Bob (its id joins his dropped list as answered, with a state loss
 * owed, revision 183); Bob's next seal mints that loss's declaration, a new session; every frame of his opens at Alice (no
 * undecryptable frame of his there); and the pair converges on what both can hold since the loss. Without the marks the
 * copy re-added Alice's declared session at Bob, with none of its history, and Bob's frames under it failed at Alice until
 * her heuristic declared (the set soak, seed 372).
 *
 * The loss takes Bob's history of the thread, which nothing brings back. Alice deletes her copies of it, as a user can,
 * so the oracle compares the thread both phones can hold.
 *
 * Her other frames for him (✓✓s under sessions the loss took, which he can't read) reach him only once he holds her
 * `pqkeys`. The order where they reach the stranger first, and FSR §7's count sends a classical reset her lock refuses,
 * is `LostDatabaseKeyOrderLabTest`'s.
 */
@RunWith(RobolectricTestRunner::class)
class LostDatabaseKeyLabTest {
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

    /** Bob accepts Alice again before her declaration's copy reaches him. */
    @Test
    fun aReServedAnsweredInitAddsNothingAfterTheReAccept() = runBlocking { lostKeyThenReServe(acceptFirst = true) }

    /** Her declaration's copy reaches Bob while she is a stranger he pinned by first use, before any accept. */
    @Test
    fun aReServedAnsweredInitAddsNothingAtAFirstUsePinBeforeAnyAccept() = runBlocking { lostKeyThenReServe(acceptFirst = false) }

    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    private suspend fun lostKeyThenReServe(acceptFirst: Boolean) {
        val alice = lab.pqNode("alice")
        val bob = lab.pqNode("bob")
        val declarations = CopyOnWriteArrayList<WireEnvelope>()
        lab.link(
            alice,
            bob,
        ) { alice.transport.lossy(bob.transport) { env -> false.also { if (env.isReRootFrom(alice)) declarations += env } } }
        lab.awaitAcquainted(alice, bob)
        // Alice accepts Bob in her settings; Bob's acceptance of her stands on the DMs he writes, which the loss takes.
        acceptAndAwait(alice, bob)
        lab.awaitPinned(alice, bob, bob.publishedVersion())
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        assertTrue(bob.sendDm(alice, "hi"))
        lab.await(1) { alice.count(bob, "hi") }
        assertTrue(alice.sendDm(bob, "hello"))
        lab.await(1) { bob.count(alice, "hello") }
        lab.awaitTickedBothWays(alice, bob)
        assertNotNull("alice is in the set with bob", alice.sessionSetWith(bob))

        // Alice declares; Bob adds her declaration and answers under it.
        assertEquals("alice's declaration went", null, alice.resetSession(bob))
        lab.await(1) { declarations.size }
        val declaration = declarations.first()
        val alias = SessionId.ofEphemeral(checkNotNull(declaration.header()?.init?.eph) { "the declaration carries its init" })
        val declarationId = checkNotNull(declaration.envelopeId())
        lab.await(1) { if (bob.holds(alice, alias)) 1 else 0 }
        assertTrue(bob.sendDm(alice, "answered"))
        lab.await(1) { alice.count(bob, "answered") }
        lab.awaitTickedBothWays(alice, bob)
        assertTrue(
            "bob's answered record holds alice's declaration",
            bob.identity.answeredInits(bob.now()).any { it.peerId == alice.nodeId && SessionId.of(it.alias) == alias },
        )
        val history = alice.decrypted(alice.dmWith(bob)).map { it.first }

        // Apart, Bob loses his database key. Alice clears the history it took from Bob.
        lab.unlink(alice, bob)
        bob.loseDatabaseKey()
        history.forEach { alice.deleteLocally(it) }
        assertNull("the loss took bob's set", bob.sessionSetWith(alice))
        assertFalse("and his pin of alice", bob.knows(alice))

        val unreadable = unreadableAt(alice)
        if (acceptFirst) {
            // They meet: Bob pins Alice by first use at her profile, and accepts her. Her frames to him are lost on this link.
            lab.link(alice, bob) { alice.transport.lossy(bob.transport) { it.isDmFrom(alice) } }
            awaitFirstUse(alice, bob)
            acceptAndAwait(bob, alice, readyToward = alice.publishedVersion())
            lab.unlink(alice, bob)
        }

        // They meet (again): the link-up's digest exchange serves him her declaration from her custody, alone of her frames.
        // Its id joins Bob's dropped list as answered: nothing is added.
        lab.link(alice, bob) { alice.transport.lossy(bob.transport) { it.isDmFrom(alice) && !it.idIs(declarationId) } }
        if (!acceptFirst) awaitFirstUse(alice, bob)
        assertTrue(
            "the re-served declaration never dropped as answered at bob: ${bob.sessionSetWith(alice)?.set}",
            lab.tryAwait(1) { if (bob.dropsAsAnswered(alice, alias)) 1 else 0 },
        )
        val entered = checkNotNull(bob.sessionSetWith(alice)).set
        assertTrue("it added nothing: ${entered.sessions}", entered.sessions.none { it.alias == alias })
        assertTrue("a state loss, owed (revision 183)", entered.owesStateLoss)
        if (!acceptFirst) {
            assertFalse("still a stranger", bob.manager.pqKeepSet().keeps(alice.nodeId))
            acceptAndAwait(bob, alice, readyToward = alice.publishedVersion())
        }
        // Apart and back: the rest of what her custody holds for him, which he can't read, and which his heuristic counts.
        lab.unlink(alice, bob)
        lab.link(alice, bob)

        // Bob's next seal starts a new session, and every frame of his opens at Alice.
        for (text in BOBS) {
            assertTrue(bob.sendDm(alice, text))
            assertTrue(
                "alice never read \"$text\": ${state(alice, bob)}",
                lab.tryAwait(1) { alice.count(bob, text) },
            )
        }
        val after = checkNotNull(bob.sessionSetWith(alice)).set
        assertTrue("bob holds a session he started: ${after.sessions}", after.sessions.any { it.ours })
        assertFalse("and never alice's declaration again: ${after.sessions}", bob.holds(alice, alias))
        assertTrue(alice.sendDm(bob, "welcome back"))
        assertTrue("bob never read alice's DM: ${state(alice, bob)}", lab.tryAwait(1) { bob.count(alice, "welcome back") })
        // What Alice sealed under her declaration, which Bob dropped as answered, he can't read: his heuristic declares
        // (§10), and the runs a loss arms ✓✓ what it cost. Each minute on, both phones' 60 s pass, within a bound.
        assertTrue(
            "the ticks never settled: ${state(alice, bob)}",
            ticksSettle(alice, bob),
        )
        lab.assertConverged(listOf(alice, bob), atLeast = BOBS.size + 1, conversation = dmThreadOf(alice, bob))
        assertEquals("no frame of bob's failed at alice", unreadable, unreadableAt(alice))
        assertFalse("nor did alice's declaration come back to bob", bob.holds(alice, alias))
    }

    /** Up to [HEAL_MINUTES] lab minutes, each a minute on and both phones' pass: true once each DM between them is ticked. */
    private suspend fun ticksSettle(
        alice: LabNode,
        bob: LabNode,
    ): Boolean =
        (0..HEAL_MINUTES).any { minute ->
            if (minute > 0) {
                lab.clock.advance(MINUTE_MS)
                alice.tick()
                bob.tick()
            }
            // lab-lint: allow dropped-await-result — each minute's wait is one leg of the horizon, its result the caller's assert
            lab.tryAwait(1, timeoutMs = PER_MINUTE_WAIT_MS) {
                val missing =
                    alice.missingAcks(alice.dmWith(bob), listOf(alice, bob)) + bob.missingAcks(bob.dmWith(alice), listOf(alice, bob))
                if (missing.isEmpty()) 1 else 0
            }
        }

    /**
     * [node] accepts [peer] in its settings, and waits until its keep set holds it; with [readyToward], also until it
     * holds [peer]'s `pqkeys` at that version, which it asks for once [peer] is kept, so its next seal starts a v4 session.
     */
    private suspend fun acceptAndAwait(
        node: LabNode,
        peer: LabNode,
        readyToward: Long? = null,
    ) {
        node.accept(peer.nodeId)
        assertTrue(
            "${node.name}'s keep set never took ${peer.name}",
            lab.tryAwait(1) { if (node.manager.pqKeepSet().keeps(peer.nodeId)) 1 else 0 },
        )
        val version = readyToward ?: return
        // The want's first sight, then its ask past the grace, as `PqKeysLabTest` asks; asked again past each grace, as a
        // want can miss one pass under chaos (`LostDatabaseKeyOrderLabTest`'s `acceptAndAwait`). A pin that lands first ends
        // it, never failing as "never wanted".
        if (lab.awaitWantOrPinned(node, peer, version)) return
        repeat(PIN_ASKS) {
            if (node.pqKeysOf(peer.nodeId)?.version == version) return
            node.reoffer()
            lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
            node.reoffer()
            // lab-lint: allow dropped-await-result — one ask's wait; the pin is asserted after the last
            lab.tryAwait(1, timeoutMs = PER_MINUTE_WAIT_MS) { if (node.pqKeysOf(peer.nodeId)?.version == version) 1 else 0 }
        }
        assertTrue(
            "${node.name} never pinned ${peer.name}'s pqkeys at $version (holds ${node.pqKeysOf(peer.nodeId)}); " +
                "its asks ${node.pqAsksTo(peer)}; its neighbours ${node.transport.neighbors.value}",
            lab.tryAwait(1) { if (node.pqKeysOf(peer.nodeId)?.version == version) 1 else 0 },
        )
    }

    /** Waits until [bob] holds [alice]'s profile again, pinned by first use, and checks she is a stranger to him. */
    private suspend fun awaitFirstUse(
        alice: LabNode,
        bob: LabNode,
    ) {
        // Not `awaitAcquainted`: custody can't agree while her frames are lost.
        assertTrue("bob never pinned alice by first use", lab.tryAwait(1) { if (bob.knows(alice)) 1 else 0 })
        assertFalse("a stranger until he accepts her", bob.manager.pqKeepSet().keeps(alice.nodeId))
    }

    /** Both sets and both drops, for a failure's message. */
    private suspend fun state(
        alice: LabNode,
        bob: LabNode,
    ): String =
        "bob's set ${bob.sessionSetWith(alice)?.set}, unreadable ${unreadableAt(bob)}; " +
            "alice's set ${alice.sessionSetWith(bob)?.set}, unreadable ${unreadableAt(alice)}"

    /** Whether this node holds [peer]'s session whose init's alias is [alias]. */
    private suspend fun LabNode.holds(
        peer: LabNode,
        alias: SessionId,
    ): Boolean =
        sessionSetWith(peer)
            ?.set
            ?.sessions
            .orEmpty()
            .any { it.alias == alias }

    /** Whether this node's dropped list toward [peer] names [alias] as answered before a wipe. */
    private suspend fun LabNode.dropsAsAnswered(
        peer: LabNode,
        alias: SessionId,
    ): Boolean =
        sessionSetWith(peer)
            ?.set
            ?.dropped
            .orEmpty()
            .any { it.names(alias) && it.reason == SetDropReason.ANSWERED }

    /**
     * The ratchet frames [node] couldn't open, for a missing or diverged session or its lock's refusal: what a frame of Bob's
     * failing at Alice would add.
     */
    private fun unreadableAt(node: LabNode): Long =
        listOf(
            DropReason.RATCHET_AEAD_FAIL,
            DropReason.RATCHET_EPOCH_GONE,
            DropReason.RATCHET_NO_SESSION,
            DropReason.RATCHET_DOWNGRADE_REFUSED,
        ).sumOf { node.drops(it) }

    private companion object {
        /** Bob's DMs after the loss: his first starts a session, and each opens at Alice. */
        val BOBS = listOf("after the loss", "still here", "and here")

        const val MINUTE_MS = 60_000L

        /** Past a second pass's 11 min and a minute: the horizon the ticks get. */
        const val HEAL_MINUTES = 15

        /** Real time each lab minute's wait gets. */
        const val PER_MINUTE_WAIT_MS = 5_000L

        /** How many asks past the grace the `pqkeys` pin gets. */
        const val PIN_ASKS = 6
    }
}

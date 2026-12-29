package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.PqAskPlanner
import app.getknit.knit.mesh.crypto.ratchet.set.Kind
import app.getknit.knit.mesh.crypto.ratchet.set.Session
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import app.getknit.knit.mesh.crypto.ratchet.set.DropReason as SetDropReason

/**
 * A lost database key's state loss when the peer's custody serves its pre-loss frames first (the session-set contract §3,
 * revision 183). Alice and Bob are in the set; Alice declares, and Bob answers under her declaration. Bob loses his
 * database key, and her frames with no init (✓✓s, a DM under the sessions the loss took) reach him first, a stranger he
 * pinned again by first use, outside the set and not locked toward her: FSR §7's count sends a classical reset, which her
 * lock refuses. Her answered inits reach him next and enter him with the lost key's state loss, owed: his refused reset
 * never stands in for it. He accepts her, pins her `pqkeys`, and the state loss's declaration goes as v4. Then each side
 * writes as the case says.
 *
 * Under revision 176 alone this order left Alice's DMs dark: she sealed under her declaration, which Bob had dropped as
 * answered, and the refused reset's stamp held his heuristic behind its 6 h floor until she wrote again.
 *
 * Oracle: nothing is minted before the accept, then exactly one declaration; every DM opens within 30 minutes of lab time
 * with nobody writing again; the pair converges. Each case pins which way Bob's declaration id falls against Alice's: a
 * pair that draws the other order is set aside, and a fresh pair tries again. With Bob's the larger, each case also pins
 * whether Alice has heard his declaration when she writes ([Heard]).
 */
@RunWith(RobolectricTestRunner::class)
class LostDatabaseKeyOrderLabTest {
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

    /** Who writes after Bob's loss. */
    private enum class Shape(
        val bobs: List<String>,
        val alices: List<String>,
    ) {
        BOTH(listOf("b1", "b2", "b3"), listOf("a1", "a2", "a3")),
        ONLY_ALICE(emptyList(), listOf("a1", "a2", "a3")),
        ONE_DM(emptyList(), listOf("a1")),
    }

    /**
     * With Bob's declaration id the larger, whether Alice has heard it when she writes decides which session her DMs go
     * under: Bob's, or her own declaration (which Bob dropped as answered) and then again once she hears his loss. Those
     * cases pin each order; with Bob's the smaller, she writes after hearing it.
     */
    private enum class Heard { BEFORE_ALICE_WRITES, AFTER_ALICE_WRITES }

    @Test
    fun bothWriteWhenBobsDeclarationIdIsTheSmaller() = runBlocking { attempts(Shape.BOTH, bobsSmaller = true, Heard.BEFORE_ALICE_WRITES) }

    @Test
    fun bothWriteWhenBobsDeclarationIdIsTheLargerAndAliceHasHeardIt() =
        runBlocking { attempts(Shape.BOTH, bobsSmaller = false, Heard.BEFORE_ALICE_WRITES) }

    @Test
    fun bothWriteWhenBobsDeclarationIdIsTheLargerAndAliceWritesFirst() =
        runBlocking { attempts(Shape.BOTH, bobsSmaller = false, Heard.AFTER_ALICE_WRITES) }

    @Test
    fun onlyAliceWritesWhenBobsDeclarationIdIsTheSmaller() =
        runBlocking { attempts(Shape.ONLY_ALICE, bobsSmaller = true, Heard.BEFORE_ALICE_WRITES) }

    @Test
    fun onlyAliceWritesWhenBobsDeclarationIdIsTheLargerAndAliceHasHeardIt() =
        runBlocking { attempts(Shape.ONLY_ALICE, bobsSmaller = false, Heard.BEFORE_ALICE_WRITES) }

    @Test
    fun onlyAliceWritesWhenBobsDeclarationIdIsTheLargerAndAliceWritesFirst() =
        runBlocking { attempts(Shape.ONLY_ALICE, bobsSmaller = false, Heard.AFTER_ALICE_WRITES) }

    @Test
    fun aliceSendsOneDmWhenBobsDeclarationIdIsTheSmaller() =
        runBlocking { attempts(Shape.ONE_DM, bobsSmaller = true, Heard.BEFORE_ALICE_WRITES) }

    @Test
    fun aliceSendsOneDmWhenBobsDeclarationIdIsTheLargerAndAliceHasHeardIt() =
        runBlocking { attempts(Shape.ONE_DM, bobsSmaller = false, Heard.BEFORE_ALICE_WRITES) }

    @Test
    fun aliceSendsOneDmWhenBobsDeclarationIdIsTheLargerAndAliceWritesFirst() =
        runBlocking { attempts(Shape.ONE_DM, bobsSmaller = false, Heard.AFTER_ALICE_WRITES) }

    private suspend fun attempts(
        shape: Shape,
        bobsSmaller: Boolean,
        heard: Heard,
    ) {
        repeat(ATTEMPTS) { attempt ->
            if (lostKeyFirstUse(shape, bobsSmaller, heard, attempt)) return
        }
        fail("no pair in $ATTEMPTS drew bob's declaration id ${if (bobsSmaller) "smaller" else "larger"} than alice's")
    }

    /** One pair through the order; false when Bob's declaration drew the other order, and the pair is set aside. */
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    private suspend fun lostKeyFirstUse(
        shape: Shape,
        bobsSmaller: Boolean,
        heard: Heard,
        attempt: Int,
    ): Boolean {
        val alice = lab.pqNode("alice$attempt")
        val bob = lab.pqNode("bob$attempt")
        lab.link(alice, bob)
        lab.awaitAcquainted(alice, bob)
        // Alice accepts Bob in her settings; Bob's acceptance of her stands on the DMs he writes, which the loss takes.
        acceptAndAwait(alice, bob, readyToward = null)
        lab.awaitPinned(alice, bob, bob.publishedVersion())
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        assertTrue(bob.sendDm(alice, "hi"))
        lab.await(1) { alice.count(bob, "hi") }
        assertTrue(alice.sendDm(bob, "hello"))
        lab.await(1) { bob.count(alice, "hello") }
        lab.awaitTickedBothWays(alice, bob)
        assertEquals("alice's declaration went", null, alice.resetSession(bob))
        val declaration = awaitOwnDeclaration(alice, bob, "alice")
        val declared = declaration.id
        val alias = checkNotNull(declaration.alias) { "alice's declaration carries its init's alias" }
        lab.await(1) { if (bob.sessionSetWith(alice)?.set?.session(declared) != null) 1 else 0 }
        assertTrue(bob.sendDm(alice, "answered"))
        lab.await(1) { alice.count(bob, "answered") }
        lab.awaitTickedBothWays(alice, bob)
        val history = alice.decrypted(alice.dmWith(bob)).map { it.first }

        // Apart, Bob loses his database key. Alice clears the history it took from Bob.
        lab.unlink(alice, bob)
        bob.loseDatabaseKey()
        history.forEach { alice.deleteLocally(it) }

        // They meet: only her frames with no init reach him, and FSR §7's count sends a reset her lock refuses.
        lab.link(alice, bob) { alice.transport.lossy(bob.transport) { it.isDmFrom(alice) && it.header()?.init != null } }
        assertTrue("bob never pinned alice by first use", lab.tryAwait(1) { if (bob.knows(alice)) 1 else 0 })
        assertTrue(
            "alice's lock never refused bob's classical reset: ${state(alice, bob)}",
            lab.tryAwait(1) { if (alice.drops(DropReason.RATCHET_DOWNGRADE_REFUSED) > 0) 1 else 0 },
        )

        // Apart and back: her answered inits enter him, with the lost key's state loss owed and nothing minted.
        lab.unlink(alice, bob)
        lab.link(alice, bob)
        assertTrue(
            "alice's declaration never dropped as answered at bob: ${state(alice, bob)}",
            lab.tryAwait(1) { if (bob.dropsAsAnswered(alice, alias)) 1 else 0 },
        )
        val entered = checkNotNull(bob.sessionSetWith(alice)).set
        assertTrue("the state loss is owed: $entered", entered.owesStateLoss)
        assertFalse("a stranger until he accepts her", bob.manager.pqKeepSet().keeps(alice.nodeId))
        assertEquals("nothing minted before the accept: $entered", 0, entered.sessions.count { it.ours && it.flagged })

        // Writing first: every flagged frame of Bob's (his declaration, and his DMs while it is unconfirmed) is lost on the
        // link until Alice has written; a re-link's digest exchange then serves her what his custody holds and she lacks.
        if (heard == Heard.AFTER_ALICE_WRITES) bob.transport.lossy(alice.transport) { it.isReRootFrom(bob) }
        acceptAndAwait(bob, alice, readyToward = alice.publishedVersion())
        val bobs = awaitOwnDeclaration(bob, alice, "bob").id
        if ((bobs < declared) != bobsSmaller) {
            // Set aside, and out of the lab: a pair left running piles up over the attempts.
            lab.unlink(alice, bob)
            lab.retire(alice)
            lab.retire(bob)
            return false
        }

        writeInOrder(alice, bob, shape, heard, bobs)
        assertTrue(
            "not every DM opened within $OPEN_MINUTES lab minutes: ${state(alice, bob)}",
            opensWithin(alice, bob, shape),
        )
        val after = checkNotNull(bob.sessionSetWith(alice)).set
        assertEquals(
            "exactly one declaration, the one minted at the accept: ${after.sessions}",
            listOf(bobs),
            after.sessions.filter { it.ours && it.flagged }.map { it.id },
        )
        assertTrue("the ticks never settled: ${state(alice, bob)}", ticksSettle(alice, bob))
        lab.assertConverged(listOf(alice, bob), atLeast = shape.bobs.size + shape.alices.size, conversation = dmThreadOf(alice, bob))
        return true
    }

    /**
     * Bob writes, then Alice, in [heard]'s order: once she holds Bob's declaration [bobs], or before it, his flagged frames
     * (lost on the link so far) then served by a re-link's digest exchange, which reads his custody as it stands, so no
     * frame a send lost after the lift was read escapes it.
     */
    private suspend fun writeInOrder(
        alice: LabNode,
        bob: LabNode,
        shape: Shape,
        heard: Heard,
        bobs: SessionId,
    ) {
        for (text in shape.bobs) assertTrue(bob.sendDm(alice, text))
        when (heard) {
            Heard.BEFORE_ALICE_WRITES -> {
                assertTrue(
                    "alice never heard bob's declaration: ${state(alice, bob)}",
                    lab.tryAwait(1) { if (alice.sessionSetWith(bob)?.set?.session(bobs) != null) 1 else 0 },
                )
            }

            Heard.AFTER_ALICE_WRITES -> {
                assertTrue("alice holds bob's declaration before she writes", alice.sessionSetWith(bob)?.set?.session(bobs) == null)
            }
        }
        for (text in shape.alices) assertTrue(alice.sendDm(bob, text))
        if (heard == Heard.AFTER_ALICE_WRITES) {
            bob.transport.lossy(alice.transport)
            lab.unlink(alice, bob)
            lab.link(alice, bob)
        }
    }

    /** [node]'s own flagged post-quantum session toward [peer], once its pass mints it: its declaration. */
    private suspend fun awaitOwnDeclaration(
        node: LabNode,
        peer: LabNode,
        name: String,
    ): Session {
        var found: Session? = null
        val minted =
            lab.tryAwait(1) {
                node.tick()
                found =
                    node
                        .sessionSetWith(peer)
                        ?.set
                        ?.sessions
                        ?.firstOrNull { it.ours && it.flagged && it.kind == Kind.POST_QUANTUM }
                if (found != null) 1 else 0
            }
        assertTrue("$name never declared: ${state(node, peer)}", minted)
        return checkNotNull(found)
    }

    /**
     * Up to [OPEN_MINUTES] lab minutes, a minute at a time with both phones' pass: true once every DM of [shape] has opened
     * at its reader.
     */
    private suspend fun opensWithin(
        alice: LabNode,
        bob: LabNode,
        shape: Shape,
    ): Boolean =
        (0..OPEN_MINUTES).any { minute ->
            if (minute > 0) {
                lab.clock.advance(MINUTE_MS)
                alice.tick()
                bob.tick()
            }
            // lab-lint: allow dropped-await-result — each minute's wait is one leg of the horizon, its result the caller's assert
            lab.tryAwait(1, timeoutMs = PER_MINUTE_WAIT_MS) {
                val opened = shape.bobs.all { alice.count(bob, it) > 0 } && shape.alices.all { bob.count(alice, it) > 0 }
                if (opened) 1 else 0
            }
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
     * holds [peer]'s `pqkeys` at that version, asking again past each grace, as it asks only once [peer] is kept.
     */
    private suspend fun acceptAndAwait(
        node: LabNode,
        peer: LabNode,
        readyToward: Long?,
    ) {
        node.accept(peer.nodeId)
        assertTrue(
            "${node.name}'s keep set never took ${peer.name}",
            lab.tryAwait(1) { if (node.manager.pqKeepSet().keeps(peer.nodeId)) 1 else 0 },
        )
        val version = readyToward ?: return
        if (lab.awaitWantOrPinned(node, peer, version)) return
        repeat(PIN_ASKS) {
            if (node.pqKeysOf(peer.nodeId)?.version == version) return
            node.reoffer()
            lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
            node.reoffer()
            // lab-lint: allow dropped-await-result — one ask's wait; the pin is asserted after the last
            lab.tryAwait(1, timeoutMs = PER_MINUTE_WAIT_MS) { if (node.pqKeysOf(peer.nodeId)?.version == version) 1 else 0 }
        }
        lab.awaitPinned(node, peer, version)
    }

    /** Whether this node's dropped list toward [peer] names [id] as answered before a wipe. */
    private suspend fun LabNode.dropsAsAnswered(
        peer: LabNode,
        id: SessionId,
    ): Boolean =
        sessionSetWith(peer)
            ?.set
            ?.dropped
            .orEmpty()
            .any { it.names(id) && it.reason == SetDropReason.ANSWERED }

    /** Both sets, for a failure's message. */
    private suspend fun state(
        a: LabNode,
        b: LabNode,
    ): String = "${a.name}'s set ${a.sessionSetWith(b)?.set}; ${b.name}'s set ${b.sessionSetWith(a)?.set}"

    private companion object {
        /** Each draw is a fair coin: 24 attempts run out once in about 16 million cases. */
        const val ATTEMPTS = 24
        const val MINUTE_MS = 60_000L

        /** The acceptance's bound: every DM within 30 minutes of lab time. */
        const val OPEN_MINUTES = 30

        /** Past a second pass's 11 min and a minute: the horizon the ticks get. */
        const val HEAL_MINUTES = 15

        /** Real time each lab minute's wait gets. */
        const val PER_MINUTE_WAIT_MS = 5_000L

        /** How many asks past the grace the `pqkeys` pin gets. */
        const val PIN_ASKS = 6
    }
}

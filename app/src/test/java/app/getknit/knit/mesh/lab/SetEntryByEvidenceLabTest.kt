package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.PqAskPlanner
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.FrameId
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
import kotlin.random.Random

/**
 * Entry by durable evidence (the session-set contract §1, revisions 57, 58 and 60): a peer §1 admits with no set rows yet
 * — its ML-DSA key pinned here, or its §7 row holding a v4 root it started — enters the set at its first signed frame that
 * carries an init of any kind, or at its first signed v1 DM dated at or after the pin, in that frame's own unit and before
 * §3 judges it. So no classical init from such a peer meets FSR §7: the lock runs only in the core, and its declaration is
 * the core's (§6), minted once this phone is ready. A pinned stranger's classical init still adds and opens, and its v1 DM
 * still opens (pqxdh revision 10).
 *
 * Each case runs in both id orders. A peer whose `pqkeys` never reached the other side stays on FSR §7 toward it, so its
 * DM carries a classical init; a locked peer this phone isn't ready toward is made with [LabNode.evictPqKeysOf].
 */
@RunWith(RobolectricTestRunner::class)
class SetEntryByEvidenceLabTest {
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
     * A locked peer's classical init (§1, revision 57; §3's lock; §6). Alice pins and keeps Bob, and isn't ready toward him;
     * Bob, holding no `pqkeys` of hers, writes her on FSR §7, a classical init. Alice enters the set at that frame: the
     * core refuses the init, counts it once and owes the lock's declaration, and FSR §7 owes nothing. A custody re-serve of
     * the frame adds nothing. Once Bob's fresh `pqkeys` reach her, exactly one declaration goes; Bob hears the loss and
     * seals his DM again under its id, which opens.
     *
     * Oracle: Alice in the set right after the refusal, the declaration owed there, `pqDowngradeRefused` up by one through
     * the re-serve; one `dmLossesDeclared`; Bob's DM delivered once; the pair converges.
     */
    @Test
    fun aLockedPeersClassicalInitEntersAtItsFrameAndTheCoreDeclaresOnce() = runBlocking { lockedPeersClassicalInit(aliceSmaller = true) }

    /** [aLockedPeersClassicalInitEntersAtItsFrameAndTheCoreDeclaresOnce] with Alice the larger id. */
    @Test
    fun aLockedPeersClassicalInitEntersAtItsFrameAndTheCoreDeclaresOnceLargerFirst() =
        runBlocking { lockedPeersClassicalInit(aliceSmaller = false) }

    private suspend fun lockedPeersClassicalInit(aliceSmaller: Boolean) {
        val (alice, bob) = lockedButNotReady(aliceSmaller)
        val refused = alice.metrics.keys().pqDowngradeRefused
        val declared = alice.metrics.keys().dmLossesDeclared

        assertTrue(bob.sendDm(alice, BOBS_DM))
        lab.await(1) { (alice.metrics.keys().pqDowngradeRefused - refused).toInt() }
        withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }
        val entered =
            checkNotNull(alice.sessionSetWith(bob)) { "alice never entered the set at bob's classical init: ${alice.rowLine(bob)}" }
        assertNotNull("the core owes the lock's declaration: ${entered.set}", entered.set.owedDeclaration)
        assertEquals("counted once", refused + 1, alice.metrics.keys().pqDowngradeRefused)
        assertEquals("nothing minted while not ready", declared, alice.metrics.keys().dmLossesDeclared)

        bob.reServe(dmIdOf(bob, alice, BOBS_DM))
        withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }
        val after = checkNotNull(alice.sessionSetWith(bob))
        assertEquals("a re-serve adds nothing", entered.set.sessions.map { it.id }, after.set.sessions.map { it.id })
        assertEquals("a re-serve counts nothing", refused + 1, alice.metrics.keys().pqDowngradeRefused)

        becomeReadyToward(alice, bob)
        assertTrue(
            "bob's DM never came back under its id: ${alice.rowLine(bob)}",
            lab.tryAwait(1) { alice.count(bob, BOBS_DM) },
        )
        assertEquals("one declaration", declared + 1, alice.metrics.keys().dmLossesDeclared)
        bob.transport.lossy(alice.transport)
        assertTrue(alice.sendDm(bob, "alice after the declaration"))
        assertTrue(bob.sendDm(alice, "bob after the declaration"))
        lab.assertConverged(listOf(alice, bob), atLeast = 3, conversation = dmThreadOf(alice, bob))
        assertEquals("still one declaration", declared + 1, alice.metrics.keys().dmLossesDeclared)
    }

    /**
     * The lock's v1 half (§4, revision 60; §1, revision 57). Alice pins and keeps Bob and isn't ready toward him; Bob sends
     * her a signed v1 DM dated now, after her pin. It is dropped, counted once, and enters Bob: the core owes the lock's
     * declaration, keyed by the frame id. A second copy counts and declares nothing more. Once Alice is ready, exactly one
     * declaration goes.
     *
     * Oracle: Alice in the set with the declaration owed; `pqDowngradeRefused` up by one over two copies; one
     * `dmLossesDeclared`; a DM each way converges.
     */
    @Test
    fun aLockedPeersV1DmAfterThePinEntersAndDeclaresOnce() = runBlocking { lockedPeersV1DmAfterThePin(aliceSmaller = true) }

    /** [aLockedPeersV1DmAfterThePinEntersAndDeclaresOnce] with Alice the larger id. */
    @Test
    fun aLockedPeersV1DmAfterThePinEntersAndDeclaresOnceLargerFirst() = runBlocking { lockedPeersV1DmAfterThePin(aliceSmaller = false) }

    private suspend fun lockedPeersV1DmAfterThePin(aliceSmaller: Boolean) {
        val (alice, bob) = lockedButNotReady(aliceSmaller)
        val refused = alice.metrics.keys().pqDowngradeRefused
        val declared = alice.metrics.keys().dmLossesDeclared

        val v1 = v1DmTo(alice, from = bob, sentAt = bob.now())
        bob.floodSigned(v1)
        lab.await(1) { (alice.metrics.keys().pqDowngradeRefused - refused).toInt() }
        withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }
        val entered = checkNotNull(alice.sessionSetWith(bob)) { "alice never entered the set at bob's v1 DM" }
        assertNotNull("the core owes the lock's declaration: ${entered.set}", entered.set.owedDeclaration)

        bob.floodSigned(v1)
        withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }
        assertEquals("one frame, counted once", refused + 1, alice.metrics.keys().pqDowngradeRefused)
        assertEquals("nothing minted while not ready", declared, alice.metrics.keys().dmLossesDeclared)

        becomeReadyToward(alice, bob)
        assertTrue("no declaration at readiness", lab.tryAwait(1) { (alice.metrics.keys().dmLossesDeclared - declared).toInt() })
        bob.transport.lossy(alice.transport)
        assertTrue(alice.sendDm(bob, "alice after the v1 DM"))
        assertTrue(bob.sendDm(alice, "bob after the v1 DM"))
        // No custody leg: Bob signs and floods the v1 DM himself and custodies none of it, so the stores differ by
        // construction (MaliciousForkLabTest's note).
        lab.assertConverged(listOf(alice, bob), atLeast = 2, custody = false, conversation = dmThreadOf(alice, bob))
        assertEquals("one declaration", declared + 1, alice.metrics.keys().dmLossesDeclared)
    }

    /**
     * The pin-time bound (§4, revision 60): a locked peer's signed v1 DM dated before the pin, less the skew allowance, is
     * dropped and counted, and declares nothing and enters nothing.
     *
     * Oracle: Alice has no set rows for Bob and owes nothing after it; no declaration; once ready, a DM each way converges.
     */
    @Test
    fun aV1DmDatedBeforeThePinEntersNothing() = runBlocking { v1DmBeforeThePin(aliceSmaller = true) }

    /** [aV1DmDatedBeforeThePinEntersNothing] with Alice the larger id. */
    @Test
    fun aV1DmDatedBeforeThePinEntersNothingLargerFirst() = runBlocking { v1DmBeforeThePin(aliceSmaller = false) }

    private suspend fun v1DmBeforeThePin(aliceSmaller: Boolean) {
        val (alice, bob) = lockedButNotReady(aliceSmaller)
        val refused = alice.metrics.keys().pqDowngradeRefused
        val declared = alice.metrics.keys().dmLossesDeclared
        val pinnedAt = checkNotNull(alice.manager.pqKeys.pin(bob.nodeId)).pinnedAt

        bob.floodSigned(v1DmTo(alice, from = bob, sentAt = pinnedAt - Protocol.MAX_FUTURE_SKEW_MS - PQ_SLACK_MS))
        lab.await(1) { (alice.metrics.keys().pqDowngradeRefused - refused).toInt() }
        withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }
        assertNull("a v1 DM dated before the pin enters nothing", alice.sessionSetWith(bob))
        assertEquals("declares nothing", declared, alice.metrics.keys().dmLossesDeclared)

        becomeReadyToward(alice, bob)
        bob.transport.lossy(alice.transport)
        assertTrue(alice.sendDm(bob, "alice once ready"))
        // Bob answers under Alice's session: a DM of his sealed before her init reached him would carry his own classical
        // init, which her lock refuses and declares on.
        assertTrue("alice's DM never reached bob", lab.tryAwait(1) { bob.count(alice, "alice once ready") })
        assertTrue(bob.sendDm(alice, "bob once she is"))
        // No custody leg: Bob signs and floods the v1 DM himself and custodies none of it, so the stores differ by
        // construction (MaliciousForkLabTest's note).
        lab.assertConverged(listOf(alice, bob), atLeast = 2, custody = false, conversation = dmThreadOf(alice, bob))
        assertEquals("no declaration from the v1 DM", declared, alice.metrics.keys().dmLossesDeclared)
    }

    /**
     * A pinned stranger's classical init (§1, revision 57; pqxdh revision 10). Alice pinned Bob's key from his flood and
     * doesn't keep him; Bob, holding no `pqkeys` of hers, writes her a classical init. Alice enters the set at that frame,
     * the init adds a session, and the DM opens and is delivered. Once she accepts him, the pair converges.
     *
     * Oracle: Alice in the set holding Bob's session, with no FSR §7 row written, his DM delivered once; after the accept a DM
     * each way converges.
     */
    @Test
    fun aPinnedStrangersClassicalInitEntersAndOpens() = runBlocking { pinnedStrangersClassicalInit(aliceSmaller = true) }

    /** [aPinnedStrangersClassicalInitEntersAndOpens] with Alice the larger id. */
    @Test
    fun aPinnedStrangersClassicalInitEntersAndOpensLargerFirst() = runBlocking { pinnedStrangersClassicalInit(aliceSmaller = false) }

    private suspend fun pinnedStrangersClassicalInit(aliceSmaller: Boolean) {
        val (alice, bob) = pairOf(aliceSmaller)
        lab.link(alice, bob) { alice.transport.lossy(bob.transport) { it.isPqKeys() } }
        lab.awaitAcquainted(alice, bob)
        lab.awaitPinned(alice, bob, bob.publishedVersion())
        assertFalse("bob is a stranger to alice", alice.manager.pqKeepSet().keeps(bob.nodeId))
        assertFalse("bob holds no pin of alice", bob.pqPinned(alice.nodeId))

        assertTrue(bob.sendDm(alice, BOBS_DM))
        assertTrue("a pinned stranger's DM opens", lab.tryAwait(1) { alice.count(bob, BOBS_DM) })
        val entered =
            checkNotNull(alice.sessionSetWith(bob)) { "alice never entered the set at bob's classical init: ${alice.rowLine(bob)}" }
        assertTrue("the init added bob's session: ${entered.set}", entered.set.sessions.any { !it.ours })
        assertNull("the init met no FSR §7 row", alice.db.ratchetDao().session(bob.nodeId))

        lab.befriend(alice, bob)
        assertTrue(alice.sendDm(bob, "alice after the accept"))
        assertTrue(bob.sendDm(alice, "bob after the accept"))
        lab.assertConverged(listOf(alice, bob), atLeast = 3, conversation = dmThreadOf(alice, bob))
        assertEquals("delivered once", 1, alice.count(bob, BOBS_DM))
    }

    /**
     * Two linked nodes in the given id order: Alice pins and keeps Bob and isn't ready toward him (his frame evicted, his
     * `pqkeys` withheld from her since); Alice's `pqkeys` never reach Bob, so he stays on FSR §7 toward her. Alice has sealed
     * nothing toward Bob, so she holds no set rows for him.
     */
    private suspend fun lockedButNotReady(aliceSmaller: Boolean): Pair<LabNode, LabNode> {
        val (alice, bob) = pairOf(aliceSmaller)
        lab.link(alice, bob) { alice.transport.lossy(bob.transport) { it.isPqKeys() } }
        lab.awaitAcquainted(alice, bob)
        lab.befriend(alice, bob)
        lab.awaitPinned(alice, bob, bob.publishedVersion())
        alice.evictPqKeysOf(bob)
        bob.transport.lossy(alice.transport) { it.isPqKeys() }
        assertFalse("bob holds no pin of alice", bob.pqPinned(alice.nodeId))
        assertNull("alice holds no set rows for bob yet", alice.sessionSetWith(bob))
        return alice to bob
    }

    /** Alice and Bob, post-quantum nodes, Alice the smaller id when [aliceSmaller]. */
    private suspend fun pairOf(aliceSmaller: Boolean): Pair<LabNode, LabNode> {
        val (smaller, larger) = bySize(lab.pqNode("alice", limits = PQ_LAB_CLOCK), lab.pqNode("bob", limits = PQ_LAB_CLOCK))
        return if (aliceSmaller) smaller to larger else larger to smaller
    }

    /** [node]'s ask for [peer]'s `pqkeys` past the grace, until [node] pins them again: it becomes ready toward [peer]. */
    private suspend fun becomeReadyToward(
        node: LabNode,
        peer: LabNode,
    ) {
        peer.transport.lossy(node.transport)
        node.reoffer()
        lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
        node.reoffer()
        lab.awaitPinned(node, peer, peer.publishedVersion())
        node.tick()
    }

    /** The id of [author]'s DM to [peer] whose body is [body]. */
    private suspend fun dmIdOf(
        author: LabNode,
        peer: LabNode,
        body: String,
    ): String =
        author.messages
            .observeNewestMessages(author.dmWith(peer), MeshLab.WINDOW)
            .first()
            .single { it.body == body }
            .id

    /** A classical v1 DM to [to] that [from] signs itself at [sentAt], noise inside: what no current build sends a locked peer. */
    private fun v1DmTo(
        to: LabNode,
        from: LabNode,
        sentAt: Long,
    ): RelayEnvelope =
        RelayEnvelope(
            type = FrameType.CHAT,
            id = FrameId.new(),
            senderId = from.nodeId,
            sentAt = sentAt,
            recipientId = to.nodeId,
            payload = WireCodec.encodePayload(ChatContent(enc = LabSybil.sealedNoise(Random(sentAt)))),
        )

    private companion object {
        const val BOBS_DM = "bob on his classical session"
    }
}

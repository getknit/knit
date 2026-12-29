package app.getknit.knit.mesh.lab

import app.getknit.knit.data.message.Conversations
import app.getknit.knit.mesh.DmReAckLedger
import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.PqAskPlanner
import app.getknit.knit.mesh.SeenSet
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions
import app.getknit.knit.mesh.crypto.ratchet.set.Kind
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.spool.FakeSpool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** A walkie chunk's size in the send-path case: any bytes, since nothing is sealed. */
private const val TALK_BYTES = 32

/**
 * The DM session's post-quantum root between real stacks, where two inits meet (ADR 2026-11.d97g; the pqxdh contract §8
 * and §9, revisions 1, 10, 11, 13 and 17): the kind rule in a crossing, re-roots crossing each other with the classical
 * root's frames still in flight, our own classical reset losing by kind, and a stranger entering the keep set. Each
 * scenario pins one rule two engines see only one half of (`RatchetEnginePqTest`, `RatchetSessionsPqTest`), and ends in the
 * oracle, whose session leg reads one root and era on both sides. [PqReRootLabTest] holds the re-root's own timing and
 * retention cases.
 *
 * Every node here has no board: a compact DM or tick on the air would race the signed frames each case orders. A pair that
 * starts classical boots with post-quantum off and is switched on by a restart ([goPostQuantum]), as a phone is by the
 * update; one that stays not ready toward its peer never receives the peer's `pqkeys` (a lossy pipe), so its seals stay
 * classical while the peer's lock binds it. The asks' grace and the reset floors run on the lab clock and move with a jump
 * and a poke ([LabNode.reoffer]); the open path's floors run on the wall clock and are never moved.
 */

@RunWith(RobolectricTestRunner::class)
@Suppress("LargeClass") // the post-quantum session's pair scenarios, one order each; the set's send-path case beside them
class PqSessionLabTest {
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

    // --- the session set's send path: a frame that can't carry an init (contract §5, revisions 49 to 52) ---

    /**
     * Revisions 49 to 52: a frame that can't carry an init goes only under a live session, and with none it is dropped, never
     * held. Alice and Bob, both post-quantum and pinned to each other, are in the session set on one live session. Alice
     * declares a loss on demand while her pipe to Bob is held: her flagged post-quantum session stands, pending, and every
     * other session is receive-only. Her walkie chunk (unsigned on the radio, so it can't carry the init) finds no live
     * session: nothing is sealed and nothing is kept. Bob's DM, sealed under the session he still holds, opens at Alice, and
     * her ✓✓ for it, a signed frame that can carry an init, rides the declared session flagged instead of the retired one.
     * Released, Bob reads the declaration as a loss and answers under the declared session, which confirms it.
     *
     * Oracle: the walkie chunk seals nothing (Alice's session keys unchanged); while her declaration stands she holds no
     * receipt and every DM-form frame she queued for Bob is flagged, her ✓✓ among them; Bob applies the loss, Alice's
     * declaration confirms, and the pair converges with every ✓✓ in, none from a hold.
     */
    @Test
    @Suppress("LongMethod") // one order, its steps in sequence
    fun aWalkieChunkWithNoLiveSessionIsDroppedAndASignedTickRidesTheDeclaration() =
        runBlocking {
            val (alice, bob) = bySize(lab.pqNode("alice"), lab.pqNode("bob"))
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            assertTrue(alice.sendDm(bob, "alice opens"))
            assertTrue(bob.sendDm(alice, "bob answers"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
            assertTrue("alice is in the set with bob", alice.sessionSetWith(bob) != null)

            // 1. Alice's declaration, held off Bob: her flagged session stands, pending, the only send candidate.
            alice.transport.hold(bob.transport)
            assertEquals(null, alice.manager.forceRatchetReset(bob.nodeId))
            val declaredId = checkNotNull(alice.sessionSetWith(bob)?.set?.declared) { "alice's declaration never stood" }
            assertEquals(
                SessionState.PENDING,
                alice
                    .sessionSetWith(bob)
                    ?.set
                    ?.session(declaredId)
                    ?.state,
            )

            // 2. Her walkie chunk finds no live session: nothing is sealed, so no session's chain moves.
            val keys = checkNotNull(alice.sessionSetWith(bob)).keys
            assertEquals("the walkie chunk is not sealed", null, alice.manager.sendCallTalk(bob.nodeId, ByteArray(TALK_BYTES)))
            assertEquals("nothing sealed or stepped", keys, checkNotNull(alice.sessionSetWith(bob)).keys)

            // 3. Bob's DM opens at Alice; her signed ✓✓ rides the declared session, flagged, and nothing is held.
            val held = alice.metrics.receipts().receiptsHeld
            assertTrue(bob.sendDm(alice, "bob while alice stands"))
            lab.await(1) { alice.count(bob, "bob while alice stands") }
            withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }
            assertEquals("no receipt held for later: ${alice.heldTickReasons()}", held, alice.metrics.receipts().receiptsHeld)
            val queued = alice.transport.held(bob.transport).filter { it.isDmFrom(alice) }
            assertTrue("alice queued her declaration", queued.any { it.isReRootFrom(alice) })
            assertTrue("and her ✓✓ beside it", queued.size >= 2)
            assertTrue("every frame for bob flagged: ${queued.map { it.initKind() }}", queued.all { it.isFlaggedFrom(alice) })

            // 4. Released: Bob hears the loss and answers under the declared session, which confirms it.
            alice.transport.release(bob.transport)
            assertTrue(
                "alice's declaration never confirmed: ${alice.sessionSetWith(bob)?.set?.declared}\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) {
                    val set = alice.sessionSetWith(bob)?.set
                    if (set?.declared == null && set?.session(declaredId)?.state == SessionState.LIVE) 1 else 0
                },
            )
            assertTrue("bob applied the loss", bob.metrics.keys().dmLossesHeard >= 1)
            lab.assertConverged(listOf(alice, bob), atLeast = 3, conversation = dmThreadOf(alice, bob))
        }

    // --- answering a sealed-again DM (the session-set contract §4, revision 66) ---

    /** A set pair on one link, both post-quantum and pinned to each other, a DM each way read and ticked. */
    private suspend fun setPair(): Pair<LabNode, LabNode> {
        val (alice, bob) = bySize(lab.pqNode("alice"), lab.pqNode("bob"))
        lab.link(alice, bob)
        lab.awaitAcquainted(alice, bob)
        lab.befriend(alice, bob)
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        lab.awaitPinned(alice, bob, bob.publishedVersion())
        assertTrue(alice.sendDm(bob, "alice opens"))
        assertTrue(bob.sendDm(alice, "bob answers"))
        lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
        assertTrue("in the set", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)
        return alice to bob
    }

    /**
     * Revision 66 §4: Bob's ✓✓ for Alice's DM is lost (dropped on the link and gone from his custody), and the routers'
     * window lapses. Bob then declares a loss; Alice hears it and seals the unacked DM again, and Bob, who holds the DM,
     * finds the copy a fresh seal and answers it: one ✓✓ under the session the loss brought, so every ✓✓ arrives.
     *
     * Oracle: no ✓✓ for the DM on Alice before the loss; afterwards the pair converges with every ✓✓, the DM one row on Bob.
     */
    @Test
    fun aLostTickIsAnsweredAgainWhenTheDmIsSealedAgain() =
        runBlocking {
            val (alice, bob) = setPair()
            bob.transport.lossy(alice.transport) { it.isDmFrom(bob) }
            assertTrue(alice.sendDm(bob, "its tick is lost"))
            val dmId = alice.ownMessageId(alice.dmWith(bob), "its tick is lost")
            lab.await(1) { bob.count(alice, "its tick is lost") }
            withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
            settleAnswers(bob, alice)
            val ticks = bob.ctlsFromTo(bob, alice)
            bob.forgetCustody { it in ticks }
            bob.transport.lossy(alice.transport)
            lab.clock.advance(SeenSet.DEFAULT_TTL_MS + PQ_SLACK_MS)
            assertFalse("no ✓✓ before the loss", bob.nodeId in alice.receiptPlanes(dmId))

            assertEquals(null, bob.manager.forceRatchetReset(alice.nodeId))
            assertTrue(
                "the ✓✓ never came again\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) { if (bob.nodeId in alice.receiptPlanes(dmId)) 1 else 0 },
            )
            // No custody leg: Bob's lost ✓✓ was taken from his custody on purpose, so the stores differ by construction.
            lab.assertConverged(listOf(alice, bob), atLeast = 3, custody = false, conversation = dmThreadOf(alice, bob))
            assertEquals("one row on bob", 1, bob.count(alice, "its tick is lost"))
        }

    /**
     * Option (b) against a sealed-again copy's old `sentAt` (crypto review, step 3a). The pair is classical (S0) and both
     * go post-quantum. B's S0 DM m reaches A, and A's ✓✓ for it is lost. A declares (D, flagged). B, not having heard D,
     * writes and starts an unflagged v4 init I. B then hears D, adopts it and seals m again under D; that copy is the first
     * frame A opens under D, so it confirms D, and A already holds m's row (the sealed-again path). Only then does
     * custody bring A the frames carrying I.
     *
     * I's `at` is after D and before anything B wrote knowing D, so option (b) must add it RECEIVE_ONLY. The finding: a
     * sealed-again copy that kept m's old `sentAt` was taken by `LossRules.answerStamp` as the smallest `sentAt` answered
     * under D, so I's `at` no longer predated it and I was added LIVE. Revision 68's re-send stamp settles it: every re-seal
     * travels on a fresh stamp, whatever its age, so m's copy (and any other B seals again under D) carries B's clock at the
     * re-seal and its written time rides inside.
     *
     * The ✓✓ lost in step 1 carried U, A's unflagged v4 init from before D. The re-offer brings it to B once D is heard and
     * confirmed; added live, U could rank first by id at B alone and split the pair for good (§13's S2). Revision 84's (e′)
     * adds it RECEIVE_ONLY: its `at` is older than D's, a heard loss B still holds.
     *
     * Oracle: I added RECEIVE_ONLY on A; U added RECEIVE_ONLY on B; the pair converges, custody included.
     */
    @Test
    fun aPeersInitStartedBeforeItHeardOurDeclarationStaysReceiveOnlyAfterASealedAgainCopyConfirms() =
        runBlocking {
            val (a, b) = staleInitAfterAConfirmedDeclaration()
            lab.assertConverged(listOf(a, b), atLeast = WINDOW_DMS - 1, conversation = dmThreadOf(a, b))
        }

    /**
     * The (b) case's seven phases on the radio, [spool] given to both nodes with each off its relay throughout: the smaller
     * node A declares D, the larger B hears it, A's pre-declaration init U reaches B last and is added RECEIVE_ONLY there.
     * Returns (A, B).
     */
    private suspend fun staleInitAfterAConfirmedDeclaration(
        spool: FakeSpool? = null,
        suffix: String = "",
    ): Pair<LabNode, LabNode> {
        val pair = classicalPairApartThenPq(lossyToSmaller = false, lossyToLarger = false, spool = spool, suffix = suffix)
        val (a, b) = pair.smaller to pair.larger
        heldLinkUntilPinned(a, b, smallerPins = true, largerPins = true)
        val mText = "s0 in flight from the larger"
        val mId = b.ownMessageId(b.dmWith(a), mText)
        val mSentAt = b.messages.find(mId)?.sentAt
        val aOwn = pair.inFlight.filterValues { it == "s0 in flight from the smaller" }.keys

        // 1. m reaches A; A's ✓✓ for it is lost on the way, and A's own S0 DM stays parked.
        deliverLosingTheTick(a, b, mId, mText, aOwn)
        lab.clock.advance(STAMP_STEP_MS)

        // 2. A declares D.
        assertEquals(null, a.resetSession(b))
        assertTrue("A in the set with D standing", a.sessionSetWith(b)?.set?.declared != null)
        lab.clock.advance(STAMP_STEP_MS)

        // 3. B, unaware of D, writes and starts an unflagged v4 init I.
        assertTrue(b.sendDm(a, "b writes before hearing d"))
        assertTrue("B in the set", b.sessionSetWith(a) != null)
        val carriesI = { w: WireEnvelope -> w.isDmFrom(b) && w.initKind() == Init.PQ && !w.isFlaggedFrom(b) }
        assertTrue("B's write carries an unflagged v4 init", b.transport.held(a.transport).any(carriesI))
        lab.clock.advance(STAMP_STEP_MS)

        // 4 and 5. B hears D and seals m again; that copy confirms D on A, I's frames held back.
        confirmTheDeclarationWithoutI(a, b, mId, aOwn, carriesI)

        // 6. Custody brings I to A after the confirmation.
        b.transport.release(a.transport)
        a.transport.release(b.transport)
        withContext(Dispatchers.Default) { listOf(a, b).forEach { it.transport.awaitInboundDrained() } }
        assertPeerPqReceiveOnly(a, b, mSentAt)

        // 7. The re-offer: A's custody serves the lost ✓✓ for m, which carries U, A's unflagged v4 init from before D. B
        // holds D as a heard loss whose `at` is newer than U's, so (e′) adds U receive-only (revision 84).
        a.reoffer()
        b.reoffer()
        withContext(Dispatchers.Default) { listOf(a, b).forEach { it.transport.awaitInboundDrained() } }
        assertOwnPreDeclarationInitReceiveOnlyAtPeer(a, b)
        return a to b
    }

    /**
     * Revision 82's second export slot with (e′) (crypto review): after the (b) case's order, with U's id below D's, A
     * declares again and the pair meets only over the relay. A's slot is D, the session both sides sent under, which B
     * pulls, never U, A's own init B never sent under. Ids are random, so the order is drawn again on fresh nodes until U's
     * falls below D's.
     *
     * Oracle: B adds A's new declaration within one relay round; the pair converges.
     */
    @Test
    fun aDeclarationAfterAStaleInitWasAddedReceiveOnlyReachesThePeerOverTheRelay() =
        runBlocking {
            declarationOverTheRelayAfterAStaleInit(byA = true)
        }

    /**
     * The mirror: B, which holds U receive-only, declares. B's slot is D, the session both sides sent under, never U, which
     * B added on a frame that opened but never sealed under, and which A doesn't export.
     *
     * Oracle: A adds B's declaration within one relay round; the pair converges.
     */
    @Test
    fun aDeclarationByThePeerHoldingAStaleInitReachesItsPeerOverTheRelay() =
        runBlocking { declarationOverTheRelayAfterAStaleInit(byA = false) }

    /**
     * The (b) case's order over fresh pairs until U's id falls below D's, then the pair on the relay alone, and A (or B when
     * not [byA]) declares; the other side must add the declaration within one relay round.
     */
    private suspend fun declarationOverTheRelayAfterAStaleInit(byA: Boolean) {
        val spool = FakeSpool()
        repeat(ID_ORDER_ATTEMPTS) { attempt ->
            val (a, b) = staleInitAfterAConfirmedDeclaration(spool, suffix = "$attempt")
            val ours = checkNotNull(a.sessionSetWith(b)).set.sessions.filter { it.ours && it.kind == Kind.POST_QUANTUM }
            val u = ours.single { !it.flagged }
            val d = ours.single { it.flagged }
            lab.unlink(a, b)
            if (u.id >= d.id) return@repeat
            lab.rejoinRelay(a)
            lab.rejoinRelay(b)
            lab.awaitDmScope(a, b)
            lab.awaitDmScope(b, a)

            val (declarer, hearer) = if (byA) a to b else b to a
            assertEquals(null, declarer.resetSession(hearer))
            val declared = checkNotNull(declarer.sessionSetWith(hearer)?.set?.declared) { "${declarer.name} declared nothing" }
            // One relay round each way: the declarer pushes, the other pulls.
            declarer.manager.refreshRelays()
            hearer.manager.refreshRelays()
            assertTrue(
                "${hearer.name} never added the declaration over the relay\n${lab.report(listOf(a, b))}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    declarer.manager.refreshRelays()
                    hearer.manager.refreshRelays()
                    if (hearer.sessionSetWith(declarer)?.set?.session(declared) != null) 1 else 0
                },
            )
            lab.assertConverged(listOf(a, b), atLeast = WINDOW_DMS - 1, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(a, b))
            return
        }
        fail("U's id never fell below D's in $ID_ORDER_ATTEMPTS draws")
    }

    /** Releases [b]'s DM [mId] to [a] with [a]'s ✓✓ for it lost on the way, and [a]'s own S0 DMs [aOwn] parked. */
    private suspend fun deliverLosingTheTick(
        a: LabNode,
        b: LabNode,
        mId: String,
        mText: String,
        aOwn: Set<String>,
    ) {
        a.transport.lossy(b.transport) { it.isDmFrom(a) && !it.isFlaggedFrom(a) && it.envelopeId() !in aOwn }
        b.transport.releaseWhere(a.transport) { it.idIs(mId) }
        lab.await(1) { a.count(b, mText) }
        withContext(Dispatchers.Default) { a.transport.awaitInboundDrained() }
        // The lost ✓✓ by name: A's ctl to B for m, lost on the way.
        lab.await(1) {
            val ticks = a.ctlsFromTo(a, b)
            if (ticks.isNotEmpty() && a.transport.lost.any { it.envelopeId() in ticks }) 1 else 0
        }
    }

    /**
     * [b] hears [a]'s declaration ([a]'s own S0 DMs [aOwn] still parked, so [b] answers nothing else under it first) and
     * seals [mId] again; then [a] gets everything but the frames [carriesI] names, and the sealed-again copy confirms the
     * declaration. [a]'s answers go from here on (the lost ✓✓ was the first phase's), the sealed-again copies' among them.
     */
    private suspend fun confirmTheDeclarationWithoutI(
        a: LabNode,
        b: LabNode,
        mId: String,
        aOwn: Set<String>,
        carriesI: (WireEnvelope) -> Boolean,
    ) {
        a.transport.releaseWhere(b.transport) { it.envelopeId() !in aOwn }
        withContext(Dispatchers.Default) { b.transport.awaitInboundDrained() }
        lab.await(1) { if (b.transport.held(a.transport).any { it.idIs(mId) && !carriesI(it) && it.header() != null }) 1 else 0 }
        a.transport.lossy(b.transport)
        b.transport.releaseWhere(a.transport) { !carriesI(it) }
        withContext(Dispatchers.Default) { a.transport.awaitInboundDrained() }
        assertTrue(
            "D never confirmed on A: ${a.sessionSetWith(b)?.set}",
            lab.tryAwait(1) { if (a.sessionSetWith(b)?.set?.declared == null) 1 else 0 },
        )
    }

    /** Every post-quantum session [b] started that [a] holds was added RECEIVE_ONLY (option (b)), once one has landed. */
    private suspend fun assertPeerPqReceiveOnly(
        a: LabNode,
        b: LabNode,
        mSentAt: Long?,
    ) {
        val theirsOnA = suspend { checkNotNull(a.sessionSetWith(b)).set.sessions.filter { !it.ours && it.kind == Kind.POST_QUANTUM } }
        // By name, not by a drain: custody may bring I's frames a beat after the pipes went quiet.
        assertTrue("I was added on A", lab.tryAwait(1) { if (theirsOnA().isNotEmpty()) 1 else 0 })
        val theirsPq = theirsOnA()
        val answered = a.sessionSetWith(b)?.set?.declaredSentAt
        assertTrue(
            "I added RECEIVE_ONLY on A (option (b)'s stamp $answered, m sent at $mSentAt): $theirsPq",
            theirsPq.all { it.state == SessionState.RECEIVE_ONLY },
        )
    }

    /** [a]'s unflagged post-quantum init U lands on [b] and is added RECEIVE_ONLY there ((e′), revision 84). */
    private suspend fun assertOwnPreDeclarationInitReceiveOnlyAtPeer(
        a: LabNode,
        b: LabNode,
    ) {
        val u = checkNotNull(a.sessionSetWith(b)).set.sessions.firstOrNull { it.ours && it.kind == Kind.POST_QUANTUM && !it.flagged }
        assertTrue("A holds U, its pre-declaration init", u != null)
        val uOnB = suspend { checkNotNull(b.sessionSetWith(a)).set.session(checkNotNull(u).id) }
        assertTrue("U landed on B\n${lab.report(listOf(a, b))}", lab.tryAwait(1) { if (uOnB() != null) 1 else 0 })
        assertEquals("U added RECEIVE_ONLY on B", SessionState.RECEIVE_ONLY, uOnB()?.state)
    }

    /**
     * Revisions 66 and 69 §4, with stored copies on the air: Carol re-airs every stored copy of Alice's DMs to Bob without
     * pause while Alice seals again the one DM whose ✓✓ Bob lost. Each stored copy is an exact copy to Bob's ratchet and
     * draws its ✓✓ once in Bob's send session; the fresh seal among them is still checked and answered, within the
     * minutes the pacing gives (one frame of up to 12 ids per peer per minute).
     *
     * Oracle: Alice holds Bob's ✓✓ for the DM within those minutes of lab clock; the pair converges.
     */
    @Test
    fun aSealedAgainDmAmongStoredCopiesOnTheAirIsAnsweredWithinItsPacedMinutes() =
        runBlocking {
            val (alice, bob) = setPair()
            val carol = lab.pqNode("carol")
            lab.link(alice, carol)
            lab.link(carol, bob)
            lab.awaitAcquainted(alice, bob, carol)
            repeat(AIRED_FEW) { assertTrue(alice.sendDm(bob, "stored $it")) }
            lab.assertConverged(
                listOf(alice, bob),
                atLeast = AIRED_FEW + 2,
                carriers = listOf(carol),
                custody = false,
                conversation = dmThreadOf(alice, bob),
            )

            bob.transport.lossy(alice.transport) { it.isDmFrom(bob) }
            bob.transport.lossy(carol.transport) { it.isDmFrom(bob) }
            // Carol's relays of Alice's DMs are lost on her pipe to Bob from here through the oracle: a relay still in its
            // jitter would land after the snapshot and draw an exact-copy ✓✓. Bob gets the DM from Alice directly, and the
            // copies Carol re-airs from custody go out as her own (hops 0).
            carol.transport.lossy(bob.transport) { it.isDmFrom(alice) && it.hops > 0 }
            assertTrue(alice.sendDm(bob, "its tick is lost"))
            val dmId = alice.ownMessageId(alice.dmWith(bob), "its tick is lost")
            lab.await(1) { bob.count(alice, "its tick is lost") }
            withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
            settleAnswers(bob, alice, carol)
            val ticks = bob.ctlsFromTo(bob, alice)
            bob.forgetCustody { it in ticks }
            bob.transport.lossy(alice.transport)
            bob.transport.lossy(carol.transport)
            lab.clock.advance(SeenSet.DEFAULT_TTL_MS + PQ_SLACK_MS)
            assertFalse("no ✓✓ before the loss", bob.nodeId in alice.receiptPlanes(dmId))

            // The lost DM's exact copy stays off every path, so its ✓✓ can come only from Alice's fresh seal: gone from
            // Carol's custody, and Alice's re-serve of the old bytes lost on her pipe (the fresh seal shares the id, so
            // the old copy is known by its bytes).
            val oldBytes = alice.custodiedTo(bob).filter { it.idIs(dmId) }.map { it.signed }
            carol.forgetCustody { it == dmId }
            alice.transport.lossy(bob.transport) { w -> oldBytes.any { it.contentEquals(w.signed) } }
            alice.transport.lossy(carol.transport) { w -> oldBytes.any { it.contentEquals(w.signed) } }
            assertEquals(null, bob.manager.forceRatchetReset(alice.nodeId))
            val stored = carol.custodiedTo(bob).filter { it.isDmFrom(alice) && !it.idIs(dmId) }
            assertTrue("carol re-airs her stored copies at hops 0", stored.all { it.hops == 0 })
            var answered = false
            var minutes = 0
            while (!answered && minutes++ <= PACED_MINUTES) {
                airSlices(carol, bob, stored)
                answered = lab.tryAwait(1, timeoutMs = AIR_MINUTE_WAIT_MS) {
                    if (bob.nodeId in alice.receiptPlanes(dmId) || dmId in bob.reAnswersOwedTo(alice)) 1 else 0
                } && bob.nodeId in alice.receiptPlanes(dmId)
                // Owed to the minute's end: the clock moves as soon as it is, not on the wall's time.
                if (!answered) {
                    lab.clock.advance(RE_ANSWER_MINUTE_MS)
                    bob.reoffer()
                }
            }
            assertTrue("the ✓✓ came within the paced minutes\n${lab.report(listOf(alice, bob, carol))}", answered)
            assertEquals("and from the fresh seal", dmId, bob.lastFreshAnswerId())
            alice.transport.lossy(bob.transport)
            alice.transport.lossy(carol.transport)
            carol.transport.lossy(bob.transport)
            // No custody leg: Bob's lost ✓✓ was taken from his custody on purpose.
            lab.assertConverged(
                listOf(alice, bob),
                atLeast = AIRED_FEW + 3,
                carriers = listOf(carol),
                custody = false,
                conversation = dmThreadOf(alice, bob),
            )
        }

    /**
     * Revisions 69 and 72 §4: an exact copy of a held DM draws its ✓✓ again only once Bob's own ✓✓ for it is no longer
     * live (8hn6's floor), then at most once per id per Bob's send session, however often and from whom it comes, paced
     * at one frame of up to 12 ids per peer per minute. Bob holds [AIRED_DMS] of Alice's DMs; Carol, who carried them,
     * airs every stored signed copy to Bob in slices the seen-copy queue holds whole: once inside the floor, then each
     * minute past it until every id is answered, then for [AIRED_AGAIN_MINUTES] more minutes.
     *
     * Oracle: no copy dropped for a full queue; inside the floor Bob originates no ✓✓; past it one per stored DM, in
     * [answerFrames] frames, and none more on the later airings; Carol carries no more of them than that; Bob's
     * undelivered DM to Dave, which Carol carries, survives in her custody; the pair converges.
     */
    @Test
    @Suppress("LongMethod") // four nodes' setup, then the airing and its oracles in sequence
    fun storedCopiesAiredEveryMinuteDrawOneTickEachPerSendSession() =
        runBlocking {
            val (alice, bob) = bySize(lab.pqNode("alice"), lab.pqNode("bob"))
            val carol = lab.pqNode("carol")
            val dave = lab.pqNode("dave")
            lab.link(alice, bob)
            lab.link(alice, carol)
            lab.link(carol, bob)
            lab.link(bob, dave)
            lab.link(carol, dave) // the four acquaint one hop apart, not through Bob's relay
            lab.awaitAcquainted(alice, bob, carol, dave)
            lab.befriend(alice, bob)
            lab.befriend(bob, dave)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            lab.unlink(bob, dave)
            lab.unlink(carol, dave)
            assertTrue(bob.sendDm(dave, "for dave, undelivered"))
            val daveDm = bob.ownMessageId(bob.dmWith(dave), "for dave, undelivered")
            lab.await(1) { if (daveDm in carol.custodyIds()) 1 else 0 }

            repeat(AIRED_DMS) { assertTrue(alice.sendDm(bob, "aired $it")) }
            lab.assertConverged(
                listOf(alice, bob),
                atLeast = AIRED_DMS,
                carriers = listOf(carol),
                timeoutMs = AIRED_DMS_AWAIT_MS,
                custody = false,
                conversation = dmThreadOf(alice, bob),
            )
            assertTrue(bob.sessionSetWith(alice) != null)

            // Bob→Alice ✓✓-direction frames only: ctl frames (no row on Bob's side, no reset flag) addressed to Alice.
            suspend fun bobsFramesToAlice(n: LabNode) = n.ctlsFromTo(bob, alice).size
            val atBob = bobsFramesToAlice(bob)
            // Carol holds every one of Bob's first-delivery ✓✓ frames before either baseline is read.
            lab.await(atBob) { bobsFramesToAlice(carol) }
            val atCarol = bobsFramesToAlice(carol)
            val session =
                bob
                    .sessionSetWith(alice)
                    ?.set
                    ?.sessions
                    ?.map { it.id }
            // Revision 72: inside 8hn6's floor Bob's own ✓✓ for each is live in his custody, so the copies draw nothing.
            airStoredCopies(carol, from = alice, to = bob, minutes = 1)
            assertEquals("while bob's ✓✓s are live, the copies draw none", atBob, bobsFramesToAlice(bob))
            // Past the floor each draws its ✓✓ once in Bob's send session, paced.
            lab.clock.advance(DmReAckLedger.FLOOR_MS)
            airStoredCopies(carol, from = alice, to = bob, minutes = AIRED_MINUTES)
            awaitReAnswersSent(bob, alice)
            assertEquals(
                "bob's send session held through the airing",
                session,
                bob
                    .sessionSetWith(alice)
                    ?.set
                    ?.sessions
                    ?.map { it.id },
            )
            val answers = bobsFramesToAlice(bob) - atBob
            assertTrue("one ✓✓ per stored dm, paced: $answers frames", answers in answerFrames(AIRED_DMS))
            assertTrue("carol carries no more of bob's than that", bobsFramesToAlice(carol) - atCarol <= answers)
            val afterOnce = bobsFramesToAlice(bob)
            airStoredCopies(carol, from = alice, to = bob, minutes = AIRED_AGAIN_MINUTES)
            assertEquals("later airings in the same send session draw nothing", afterOnce, bobsFramesToAlice(bob))
            assertTrue("bob's dm to dave survives in carol's custody", daveDm in carol.custodyIds())
            lab.assertConverged(
                listOf(alice, bob),
                atLeast = AIRED_DMS,
                carriers = listOf(carol),
                timeoutMs = AIRED_DMS_AWAIT_MS,
                custody = false,
                conversation = dmThreadOf(alice, bob),
            )
        }

    /**
     * The ✓✓ frames [ids] exact copies draw at revision 69's pace: the first id at once, then up to 12 a frame each
     * minute's end.
     */
    private fun answerFrames(ids: Int): IntRange =
        (ids + RE_ANSWER_IDS - 1) / RE_ANSWER_IDS..1 + (ids - 1 + RE_ANSWER_IDS - 1) / RE_ANSWER_IDS

    /**
     * [carrier] airs every stored signed copy [from] sent [to], once a minute for [minutes] minutes, in slices the seen-copy
     * queue holds whole ([airSlices]); the clock moves only once every copy aired was checked.
     */
    private suspend fun airStoredCopies(
        carrier: LabNode,
        from: LabNode,
        to: LabNode,
        minutes: Int,
    ) {
        repeat(minutes) {
            airSlices(carrier, to, carrier.custodiedTo(to).filter { wire -> wire.isDmFrom(from) })
            lab.clock.advance(60_000L)
            to.reoffer()
        }
        withContext(Dispatchers.Default) { listOf(to, carrier).forEach { node -> node.transport.awaitInboundDrained() } }
    }

    /**
     * [carrier] floods [copies] to [to] at most [SEEN_COPY_SLICE] at a time, each slice drained and every copy it queued
     * checked by [to]'s seen-copy worker before the next; none may be dropped for a full queue.
     */
    private suspend fun airSlices(
        carrier: LabNode,
        to: LabNode,
        copies: List<WireEnvelope>,
    ) {
        for (slice in copies.chunked(SEEN_COPY_SLICE)) {
            slice.forEach { wire -> carrier.flood(wire) }
            withContext(Dispatchers.Default) { to.transport.awaitInboundDrained() }
            // Progress-based: a slow runner's worker may take long, so fail only once `checked` stops moving.
            var lastChecked = -1L
            while (true) {
                val done =
                    lab.tryAwait(1, timeoutMs = SLICE_STALL_MS) {
                        val counts = to.metrics.seenCopyCounts()
                        if (counts.checked + counts.dropped >= counts.queued) 1 else 0
                    }
                if (done) break
                val checked = to.metrics.seenCopyCounts().checked
                assertTrue("${to.name}'s seen-copy worker stalled at $checked", checked != lastChecked)
                lastChecked = checked
            }
            assertEquals("no seen copy dropped for a full queue", 0L, to.metrics.seenCopyCounts().dropped)
        }
    }

    /** Lets [by]'s paced minutes pass until it owes [to] no sealed-again ✓✓. */
    private suspend fun awaitReAnswersSent(
        by: LabNode,
        to: LabNode,
    ) {
        var minutes = 0
        while (by.reAnswersOwedTo(to).isNotEmpty() && minutes++ <= AIRED_MINUTES) {
            lab.clock.advance(60_000L)
            by.reoffer()
        }
        assertTrue("${by.name} still owes ${by.reAnswersOwedTo(to).size} ✓✓s", by.reAnswersOwedTo(to).isEmpty())
    }

    /**
     * Revision 76: Alice started the pair and reinstalls, keeping her identity, her pins and her contacts, so she holds no
     * set record and no §7 row toward Bob while §1 admits him at her seal. Bob, unaware, writes on under his session:
     * no init, so each frame fails NO_SESSION at Alice. Her FSR §7 heuristic counts three, and its reset enters Bob in
     * her set as a declaration (ready and kept, it is minted at once; else it is owed and the 60 s pass mints it). Bob
     * hears the loss and seals his DMs again.
     *
     * Oracle: Alice in the set toward Bob with her declaration made, every one of Bob's DMs one row on Alice, converged.
     */
    @Test
    fun aReinstalledInitiatorDeclaresToItsAdmittedPeerAndThePairConverges() =
        runBlocking {
            val (alice, bob) = setPair()
            // Bob's pre-reinstall tail: a DM Alice read, still in Bob's custody (a sealed ✓✓ purges nothing).
            assertTrue(bob.sendDm(alice, "before alice's reinstall"))
            lab.await(1) { alice.count(bob, "before alice's reinstall") }
            lab.unlink(alice, bob)
            alice.restart { forgetRatchetWith(bob) }
            assertNull("alice holds no set record", alice.sessionSetWith(bob))
            assertNull("and no §7 row", alice.ratchetRow(bob))
            repeat(REINSTALL_DMS) { assertTrue(bob.sendDm(alice, "after alice's reinstall $it")) }
            // Alice's distinct flagged v4 starts toward Bob over the run, by the init's ephemeral.
            val starts = ConcurrentHashMap.newKeySet<String>()
            lab.link(alice, bob) {
                alice.transport.lossy(bob.transport) { w ->
                    if (w.isFlaggedFrom(alice) && w.initKind() == Init.PQ) {
                        w
                            .header()
                            ?.init
                            ?.eph
                            ?.let { starts += Base64.getEncoder().encodeToString(it) }
                    }
                    false
                }
            }
            lab.awaitAcquainted(alice, bob)
            assertTrue(
                "alice never declared toward bob\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) {
                    alice.reoffer()
                    if (alice
                            .sessionSetWith(bob)
                            ?.set
                            ?.sessions
                            ?.any { it.ours && it.flagged } == true
                    ) {
                        1
                    } else {
                        0
                    }
                },
            )
            lab.assertConverged(listOf(alice, bob), atLeast = REINSTALL_DMS, conversation = dmThreadOf(alice, bob))
            repeat(REINSTALL_DMS) { assertEquals("one row", 1, alice.count(bob, "after alice's reinstall $it")) }
            // Past the 6 h floor, with Bob's tail re-served from his custody: still one start from Alice.
            lab.clock.advance(RatchetSessions.RESET_MIN_INTERVAL_MS + PQ_SLACK_MS)
            alice.reoffer()
            bob.reoffer()
            awaitNothingCrosses(alice, bob)
            assertEquals("exactly one flagged start from alice over the run", 1, starts.size)
        }

    /**
     * A pinned stranger's unreadable DMs set off nothing: Wren holds Sam's `pqkeys` but never accepted him. Wren's state
     * toward Sam is lost, and Sam writes three DMs under the session Wren no longer holds; each is signed and fails to
     * open at Wren.
     *
     * Oracle: Wren originates no reset and no declaration toward Sam; the pair converges on what they share.
     */
    @Test
    fun aPinnedStrangersUnreadableDmsDrawNoResetAndNoDeclaration() =
        runBlocking {
            val (wren, sam) = bySize(lab.pqNode("wren"), lab.pqNode("sam"))
            lab.link(wren, sam)
            lab.awaitAcquainted(wren, sam)
            lab.awaitPinned(wren, sam, sam.publishedVersion())
            assertTrue(sam.sendDm(wren, "a stranger opens"))
            lab.await(1) { wren.count(sam, "a stranger opens") }
            assertTrue("wren holds the stranger's pqkeys", wren.pqKeysOf(sam.nodeId) != null)
            lab.unlink(wren, sam)
            wren.restart { forgetRatchetWith(sam) }
            repeat(STRANGER_DMS) { assertTrue(sam.sendDm(wren, "unreadable $it")) }

            val resets = ConcurrentHashMap.newKeySet<String>()
            lab.link(wren, sam) {
                wren.transport.lossy(sam.transport) { w ->
                    val reset = w.isFlaggedFrom(wren) || w.isResetFrom(wren, Init.CLASSICAL) || w.isResetFrom(wren, Init.PQ)
                    if (reset) w.envelopeId()?.let(resets::add)
                    false
                }
            }
            lab.awaitAcquainted(wren, sam)
            withContext(Dispatchers.Default) { listOf(wren, sam).forEach { it.transport.awaitInboundDrained() } }
            wren.reoffer()
            awaitNothingCrosses(wren, sam)
            assertEquals("no reset or declaration from wren", emptySet<String>(), resets.toSet())
            lab.assertConverged(listOf(wren, sam), atLeast = 0) { Conversations.NEARBY }
        }

    /**
     * Re-answers stay paced while our send session moves: Bob holds [PACED_DMS] of Alice's DMs
     * whose ✓✓s left his custody. Each minute Alice declares a loss (moving the session Bob's ✓✓s go under) and Carol
     * re-airs every stored exact copy to Bob.
     *
     * Oracle: any two of Bob's re-answer frames to Alice are at least the pacer's minute apart on his clock; the pair
     * converges.
     */
    @Test
    fun reAnswersStayPacedWhileOurSendSessionMoves() =
        runBlocking {
            val (alice, bob) = setPair()
            val carol = lab.pqNode("carol")
            lab.link(alice, carol)
            lab.link(carol, bob)
            lab.awaitAcquainted(alice, bob, carol)
            repeat(PACED_DMS) { assertTrue(alice.sendDm(bob, "paced $it")) }
            lab.assertConverged(
                listOf(alice, bob),
                atLeast = PACED_DMS + 2,
                carriers = listOf(carol),
                custody = false,
                conversation = dmThreadOf(alice, bob),
            )
            settleAnswers(bob, alice, carol)
            val ticks = bob.ctlsFromTo(bob, alice)
            bob.forgetCustody { it in ticks }
            lab.clock.advance(DmReAckLedger.FLOOR_MS + PQ_SLACK_MS)
            val stored = carol.custodiedTo(bob).filter { it.isDmFrom(alice) }
            repeat(PACED_MINUTES_MOVING) {
                alice.resetSession(bob)
                airSlices(carol, bob, stored)
                lab.clock.advance(RE_ANSWER_MINUTE_MS)
                bob.reoffer()
            }
            lab.awaitTicksOverPacedMinutes(alice, bob)
            // The pace itself: any two re-answer frames to Alice at least the pacer's minute apart on Bob's clock.
            val times = bob.reAnswerTimesTo(alice)
            times.zipWithNext().forEach { (earlier, later) ->
                assertTrue("re-answer frames ${later - earlier} ms apart: $times", later - earlier >= RE_ANSWER_PACE_MS)
            }
            lab.assertConverged(
                listOf(alice, bob),
                atLeast = PACED_DMS + 2,
                carriers = listOf(carol),
                custody = false,
                conversation = dmThreadOf(alice, bob),
            )
        }

    /**
     * Settles everything [bob] might still answer [alice] with before a scenario snapshots his ✓✓s and takes them from his
     * custody (round-3 diagnosis): every node's inbox drained, his seen-copy worker idle, his exact-copy answers stable, and
     * nothing owed or held for her (a minute of lab clock at a time while something is). Without it a flood duplicate
     * checked after the snapshot legitimately draws a ✓✓ the scenario then miscounts.
     */
    private suspend fun settleAnswers(
        bob: LabNode,
        alice: LabNode,
        vararg carriers: LabNode,
    ) {
        suspend fun drain() =
            withContext(Dispatchers.Default) { (listOf(bob, alice) + carriers).forEach { it.transport.awaitInboundDrained() } }
        var minutes = 0
        while (true) {
            drain()
            lab.await(1) {
                val counts = bob.metrics.seenCopyCounts()
                if (counts.checked + counts.dropped >= counts.queued) 1 else 0
            }
            var last = -1
            while (bob.exactAnswers() != last) {
                last = bob.exactAnswers()
                drain()
            }
            val idle = bob.reAnswersOwedTo(alice).isEmpty() && bob.manager.heldTicksFor(alice.nodeId).isEmpty()
            if (idle) return
            assertTrue("${bob.name} never settled its answers to ${alice.name}", minutes++ < TICK_SETTLE_MINUTES)
            lab.clock.advance(RE_ANSWER_MINUTE_MS)
            bob.reoffer()
        }
    }

    /**
     * Waits until nothing new crosses between [nodes] after a re-offer: digests answered and inboxes drained, again and
     * again while either moved anything (as `MeshLab.awaitAcquainted`'s quiet wait does), so a "nothing sent" check isn't
     * read before the reply to the re-offer's digest lands.
     */
    private suspend fun awaitNothingCrosses(vararg nodes: LabNode) {
        val handed = { nodes.sumOf { it.transport.framesReceived + it.transport.digestsReceived } }
        withContext(Dispatchers.Default) {
            do {
                val before = handed()
                nodes.forEach { it.transport.awaitDigestsAnswered() }
                nodes.forEach { it.transport.awaitInboundDrained() }
            } while (handed() != before)
        }
    }

    /** A reinstall that keeps identity, pins and contacts: every ratchet row this node held toward [peer] goes. */
    private suspend fun LabNode.forgetRatchetWith(peer: LabNode) {
        val dao = db.ratchetDao()
        dao.deleteSession(peer.nodeId)
        dao.deleteLocalEpochsFor(peer.nodeId)
        dao.deleteRecvEpochsFor(peer.nodeId)
        dao.deleteSkippedKeysFor(peer.nodeId)
        dao.deleteSetSessionsFor(peer.nodeId)
        dao.deleteSetDroppedFor(peer.nodeId)
        dao.deleteSetLocalEpochsFor(peer.nodeId)
        dao.deleteSetPeer(peer.nodeId)
    }

    /**
     * Revision 72 §4 with two carriers: Alice reaches Bob only through Carol and Dave, so every DM lands twice. The second
     * copy is exact while Bob's own ✓✓ is live in his custody, so it draws nothing and records nothing: Bob's answered
     * record, capped below the DMs' count, never fills. Then one ✓✓ is lost on the air and leaves Bob's custody; Carol
     * re-serves that DM's exact copy, which now draws its ✓✓ again.
     *
     * Oracle: ✓✓ frames from Bob stay at most one per DM while the receipts are live; the lost one comes back; converged.
     */
    @Test
    @Suppress("LongMethod") // the two-carrier setup, the loss and the fresh-pipe airing in sequence
    fun twoCarriersDrawOneTickPerDmAndALostTickComesBackOnTheExactCopy() =
        runBlocking {
            val (alice, bob) = bySize(lab.pqNode("alice"), lab.pqNode("bob"))
            val carol = lab.pqNode("carol")
            val dave = lab.pqNode("dave")
            // The pair meets by radio to pin each other's keys (carriers keep no stranger's `pqkeys`), then only the two
            // carriers join them.
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            lab.unlink(alice, bob)
            lab.linkAll(alice to carol, alice to dave, carol to bob, dave to bob)
            lab.awaitAcquainted(alice, bob, carol, dave)
            bob.capAnsweredCopies(TWO_CARRIER_CAP)
            val setupFrames = bob.custodiedTo(alice).count { it.isDmFrom(bob) }
            val introsBefore = bob.metrics.keys().introsAnswered
            repeat(TWO_CARRIER_DMS) { assertTrue(alice.sendDm(bob, "twice $it")) }
            lab.assertConverged(
                listOf(alice, bob),
                atLeast = TWO_CARRIER_DMS,
                carriers = listOf(carol, dave),
                conversation = dmThreadOf(alice, bob),
            )
            assertTrue(bob.sessionSetWith(alice) != null)

            suspend fun bobsTicks() = bob.custodiedTo(alice).count { it.isDmFrom(bob) } - setupFrames

            // Bob's other DM-form frames to Alice are IntroSync's init answers (`sendIntro(…, ANSWER)`, sent when he first
            // opens her v4 init), by design; counted apart.
            fun intros() = (bob.metrics.keys().introsAnswered - introsBefore).toInt()
            assertEquals("no exact copy answered while bob's ✓✓s are live", 0, bob.exactAnswers())
            assertTrue("at most one ✓✓ frame per dm while live: ${bobsTicks()}", bobsTicks() <= TWO_CARRIER_DMS + intros())

            // One ✓✓ lost on the air both ways, and gone from Bob's custody.
            val before = bob.ctlsFromTo(bob, alice)
            listOf(carol, dave).forEach { bob.transport.lossy(it.transport) { wire -> wire.isDmFrom(bob) } }
            // Only Carol's copy of this DM reaches Bob before the loss: Dave's pipe to Bob is held, and only the DM's copy stays
            // parked, so no second carrier's write can land after the ✓✓ leaves custody.
            dave.transport.hold(bob.transport)
            assertTrue(alice.sendDm(bob, "its tick is lost"))
            val lostId = alice.ownMessageId(alice.dmWith(bob), "its tick is lost")
            lab.await(1) { bob.count(alice, "its tick is lost") }
            dave.transport.releaseWhere(bob.transport) { !it.idIs(lostId) }
            withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
            lab.await(1) { if ((bob.ctlsFromTo(bob, alice) - before).isNotEmpty()) 1 else 0 }
            lab.await(1) {
                val counts = bob.metrics.seenCopyCounts()
                if (counts.checked + counts.dropped >= counts.queued) 1 else 0
            }
            settleAnswers(bob, alice, carol, dave)
            val lostTicks = bob.ctlsFromTo(bob, alice) - before
            bob.forgetCustody { it in lostTicks }
            listOf(carol, dave).forEach { bob.transport.lossy(it.transport) }
            assertFalse("no ✓✓ yet", bob.nodeId in alice.receiptPlanes(lostId))

            // Carol re-serves the DM's exact copy: with Bob's ✓✓ gone from his custody, it draws the ✓✓ again. Over a fresh
            // pipe: the one that carried the DM remembers it (`LinkCrossings`' write-once memo) and would skip the airing.
            val copy = alice.custodiedTo(bob).filter { it.idIs(lostId) }
            assertTrue("alice holds the dm's signed copy", copy.isNotEmpty())
            lab.unlink(carol, bob)
            lab.link(carol, bob)
            lab.awaitAcquainted(carol, bob)
            airSlices(carol, bob, copy)
            assertTrue(
                "the lost ✓✓ never came back\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) { if (bob.nodeId in alice.receiptPlanes(lostId)) 1 else 0 },
            )
            assertTrue("still one ✓✓ frame per dm: ${bobsTicks()}", bobsTicks() <= TWO_CARRIER_DMS + 1 + intros())
            dave.transport.release(bob.transport)
            // No custody leg: Bob's lost ✓✓ was taken from his custody on purpose.
            lab.assertConverged(
                listOf(alice, bob),
                atLeast = TWO_CARRIER_DMS + 1,
                carriers = listOf(carol, dave),
                custody = false,
                conversation = dmThreadOf(alice, bob),
            )
        }

    /**
     * Revision 72 §4: an owed re-answer follows its message in memory. Bob's ✓✓s for two of Alice's DMs are lost; Bob
     * declares a loss and Alice seals both again: the first's ✓✓ goes at once, the second's is owed to the minute's end.
     * Bob deletes the thread inside that minute.
     *
     * Oracle: once the minute passes Bob sends no ✓✓ for the deleted thread, owes nothing in memory, and his persisted
     * list is `[]`.
     */
    @Test
    fun aDeletedThreadsOwedReAnswersNeverGo() =
        runBlocking {
            val (alice, bob) = setPair()
            bob.transport.lossy(alice.transport) { it.isDmFrom(bob) }
            assertTrue(alice.sendDm(bob, "first, its tick lost"))
            assertTrue(alice.sendDm(bob, "second, its tick lost"))
            lab.await(1) { minOf(bob.count(alice, "first, its tick lost"), bob.count(alice, "second, its tick lost")) }
            withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
            settleAnswers(bob, alice)
            val ticks = bob.ctlsFromTo(bob, alice)
            bob.forgetCustody { it in ticks }
            bob.transport.lossy(alice.transport)
            lab.clock.advance(SeenSet.DEFAULT_TTL_MS + PQ_SLACK_MS)
            // Bob declares; Alice hears it and seals both again: the first ✓✓ goes at once, the second is owed.
            assertEquals(null, bob.manager.forceRatchetReset(alice.nodeId))
            assertTrue(
                "bob never owed a re-answer",
                lab.tryAwait(1) { if (bob.reAnswersOwedTo(alice).isNotEmpty()) 1 else 0 },
            )
            withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }

            bob.messages.deleteByConversation(alice.nodeId)
            assertTrue("forgotten in memory at the delete", bob.reAnswersOwedTo(alice).isEmpty())
            assertEquals("and on disk", "[]", bob.persistedReAnswersOwedTo(alice))
            val sentBefore = bob.reAnswerFrames()
            lab.clock.advance(RE_ANSWER_MINUTE_MS)
            bob.reoffer()
            withContext(Dispatchers.Default) { listOf(alice, bob).forEach { it.transport.awaitInboundDrained() } }
            assertEquals("no re-answer went for the deleted thread", sentBefore, bob.reAnswerFrames())
            lab.assertConverged(listOf(alice, bob), atLeast = 0) { Conversations.NEARBY }
        }

    /**
     * Round-4 (crypto review): the scenario that separates the second slot's rules. A spool-only classical pair resets
     * classically (its previous root migrates confirmed, within its 48 h), then goes post-quantum, enters the set, and makes
     * a v4 start that doesn't cross: the larger reads the smaller's init before it writes. The smaller's pending session has
     * to be in its export's second slot beside the classical primary and the previous root, or the larger's direction stays
     * dark over the relay.
     *
     * Oracle: both directions land, every ✓✓ in, and the pair converges.
     */
    @Test
    fun aSpoolOnlyPairsNonCrossingV4StartAfterAClassicalResetConvergesBothWays() =
        runBlocking {
            val spool = FakeSpool()
            val (smaller, larger) = bySize(lab.node("alice", spool = spool, board = false), lab.node("bob", spool = spool, board = false))
            awaitRelayConnected(smaller)
            awaitRelayConnected(larger)
            smaller.importCard(larger.mintCard())
            larger.importCard(smaller.mintCard())
            awaitConfirmedOverTheRelay(smaller, larger, spool)
            lab.clock.advance(Protocol.MAX_FUTURE_SKEW_MS + PQ_SLACK_MS)
            assertEquals(null, smaller.resetSession(larger))
            // The larger adopts the classical reset and answers it: the old root migrates as the previous one.
            // The larger may hold it floored (the replacement floor): past the floor, its re-open adopts it.
            lab.clock.advance(RatchetSessions.REPLACEMENT_MIN_INTERVAL_MS + PQ_SLACK_MS)
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                larger.reopenFlooredResets()
                if (larger.rootTagFor(smaller) == smaller.rootTagFor(larger)) 1 else 0
            }
            assertTrue(larger.sendDm(smaller, "after the classical reset"))
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { smaller.count(larger, "after the classical reset") }

            lab.goPostQuantum(smaller, larger)
            lab.awaitPinned(larger, smaller, smaller.publishedVersion(), timeoutMs = MeshLab.SPOOL_AWAIT_MS)
            lab.awaitPinned(smaller, larger, larger.publishedVersion(), timeoutMs = MeshLab.SPOOL_AWAIT_MS)
            assertTrue(smaller.sendDm(larger, "from the smaller first"))
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { larger.count(smaller, "from the smaller first") }
            assertTrue(larger.sendDm(smaller, "the larger answers after"))
            assertTrue(
                "the larger's direction never landed over the relay\n${lab.report(listOf(smaller, larger))}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { smaller.count(larger, "the larger answers after") },
            )
            lab.awaitTicksOverPacedMinutes(smaller, larger)
            lab.assertConverged(
                listOf(smaller, larger),
                atLeast = 3,
                timeoutMs = MeshLab.SPOOL_AWAIT_MS,
                conversation = dmThreadOf(smaller, larger),
            )
        }

    // --- a pair that meets only over a relay (#392) ---

    /**
     * #392's control: two post-quantum phones that never share a radio meet by swapping contact cards (ADR 042), each pins
     * the other's `pqkeys` over the pair and DM scopes, and both write their first DM at once. A card carries the prekey, so
     * the first intro seals before any `pqkeys` arrive and the first root is classical (the post-quantum first root is
     * [twoCardHoldersWhoPinnedByRadioWriteAtOnceOverARelayOnTheirFirstPostQuantumRoot]'s). It re-roots: the smaller at its
     * pin, once the session is new (relay-reroot rule 2), the larger at its first seal. Whether the two still cross is the
     * draw's, and the run prints which root came first and whether both re-rooted (`RELAY-REROOT`), for the sweep to tally.
     *
     * Oracle: one post-quantum root, and both first DMs read on both sides.
     */
    @Test
    fun twoCardHoldersWritingAtOnceOverARelayMeetOnOnePostQuantumRoot() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.pqNode("alice", spool)
            val bob = lab.pqNode("bob", spool)
            lab.awaitPublished(alice)
            lab.awaitPublished(bob)
            awaitRelayConnected(alice)
            awaitRelayConnected(bob)
            alice.importCard(bob.mintCard())
            bob.importCard(alice.mintCard())
            awaitConfirmedOverTheRelay(alice, bob, spool)
            // Read before the pins: the smaller's at-once re-root (rule 2) may follow its pin at once.
            val firstRootPq = alice.rootIsPq(bob) && bob.rootIsPq(alice)
            val firstRoots = "first roots: ${alice.rowLine(bob)} / ${bob.rowLine(alice)}"
            lab.awaitPinned(bob, alice, alice.publishedVersion(), timeoutMs = MeshLab.SPOOL_AWAIT_MS)
            lab.awaitPinned(alice, bob, bob.publishedVersion(), timeoutMs = MeshLab.SPOOL_AWAIT_MS)

            // A classical root's responder re-roots only past the initiator's stamp plus the skew (revision 11).
            lab.clock.advance(Protocol.MAX_FUTURE_SKEW_MS + PQ_SLACK_MS)
            assertTrue(alice.sendDm(bob, "found through a link"))
            assertTrue(bob.sendDm(alice, "added back"))
            try {
                lab.awaitOneRoot(alice, bob, timeoutMs = MeshLab.SPOOL_AWAIT_MS)
                lab.assertConverged(
                    listOf(alice, bob),
                    atLeast = 2,
                    timeoutMs = MeshLab.SPOOL_AWAIT_MS,
                    conversation = dmThreadOf(alice, bob),
                )
            } catch (e: AssertionError) {
                throw AssertionError("${e.message}\n$firstRoots", e)
            }
            val crossed = listOf(alice.ratchetRow(bob), bob.ratchetRow(alice)).all { (it?.lastResetSentAt ?: 0L) > 0L }
            println("RELAY-REROOT firstRoot=${if (firstRootPq) "pq" else "classical"} crossed=$crossed")
        }

    /**
     * #392's control in the other first-root order, which cards alone never give on Android (a card carries the prekey, so
     * the first intro seals before any `pqkeys` arrive): the pair meets by radio just long enough to pin each other's
     * `pqkeys`, with no session and no DM, then is relay-only. The cards' intros then open the session on a post-quantum
     * root, and both first DMs go out on it: nothing re-roots, so nothing can cross.
     *
     * Oracle: one post-quantum root, no re-root on either side, and both first DMs read on both sides.
     */
    @Test
    fun twoCardHoldersWhoPinnedByRadioWriteAtOnceOverARelayOnTheirFirstPostQuantumRoot() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.pqNode("alice", spool)
            val bob = lab.pqNode("bob", spool)
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            lab.unlink(alice, bob)
            alice.importCard(bob.mintCard())
            bob.importCard(alice.mintCard())
            awaitConfirmedOverTheRelay(alice, bob, spool)
            assertTrue(
                "the first root is post-quantum: ${alice.rowLine(bob)} / ${bob.rowLine(alice)}",
                alice.rootIsPq(bob) && bob.rootIsPq(alice),
            )

            assertTrue(alice.sendDm(bob, "found through a link"))
            assertTrue(bob.sendDm(alice, "added back"))
            lab.awaitOneRoot(alice, bob, timeoutMs = MeshLab.SPOOL_AWAIT_MS)
            lab.assertConverged(
                listOf(alice, bob),
                atLeast = 2,
                timeoutMs = MeshLab.SPOOL_AWAIT_MS,
                conversation = dmThreadOf(alice, bob),
            )
            assertEquals(
                "nothing re-rooted",
                listOf(0L, 0L),
                listOf(alice.ratchetRow(bob)?.lastResetSentAt, bob.ratchetRow(alice)?.lastResetSentAt),
            )
        }

    /**
     * #392's crossing, forced, read in the session set: a classical pair that met over the relay alone goes post-quantum,
     * and each side's frames carrying a post-quantum init are kept back from the relay ([LabCustodyGate.conceal]) until
     * both have written. Neither re-roots: a set build never sends ctl 14 to a peer its next seal would enter (§13 B), so
     * the relay-reroot contract's crossing of two ctl 14s is gone (a premise of §9's deletion). Each side enters the set at
     * its first seal and starts an unflagged v4 session; the two inits cross over the relay, the smaller's landing first
     * here, and §5's order brings both onto one post-quantum session.
     *
     * Oracle: no re-root from either side; both in the set at their seals; both first DMs one row on each side; the pair
     * on post-quantum sessions both ways and converged.
     */
    @Test
    fun relayOnlyPairsCrossingV4InitsSmallersFirstMeetWithNoReRoot() = runBlocking { forcedCrossing(smallerFirst = true) }

    /**
     * [relayOnlyPairsCrossingV4InitsSmallersFirstMeetWithNoReRoot] in the other order: only the smaller's
     * frames are kept back, so the larger's v4 init and first DM reach the smaller first; then the smaller's land.
     */
    @Test
    fun relayOnlyPairsCrossingV4InitsLargersFirstMeetWithNoReRoot() = runBlocking { forcedCrossing(smallerFirst = false) }

    private suspend fun forcedCrossing(smallerFirst: Boolean) {
        val spool = FakeSpool()
        val (smaller, larger) = bySize(lab.node("alice", spool = spool, board = false), lab.node("bob", spool = spool, board = false))
        awaitRelayConnected(smaller)
        awaitRelayConnected(larger)
        smaller.importCard(larger.mintCard())
        larger.importCard(smaller.mintCard())
        awaitConfirmedOverTheRelay(smaller, larger, spool)
        lab.clock.advance(Protocol.MAX_FUTURE_SKEW_MS + PQ_SLACK_MS)
        // Every frame either side seals with a post-quantum init is stored and kept off the relay.
        smaller.custodyGate.conceal { it.carriesPqInit(smaller, larger) }
        if (smallerFirst) larger.custodyGate.conceal { it.carriesPqInit(larger, smaller) }
        lab.goPostQuantum(smaller, larger)
        lab.awaitPinned(larger, smaller, smaller.publishedVersion(), timeoutMs = MeshLab.SPOOL_AWAIT_MS)
        lab.awaitPinned(smaller, larger, larger.publishedVersion(), timeoutMs = MeshLab.SPOOL_AWAIT_MS)

        // Both write; each enters the set at its seal with a v4 init, and neither sends ctl 14 (§13 B).
        assertTrue(larger.sendDm(smaller, "added back"))
        assertTrue(smaller.sendDm(larger, "found through a link"))
        assertTrue("both in the set at their seals", smaller.sessionSetWith(larger) != null && larger.sessionSetWith(smaller) != null)
        val reRoots =
            smaller.custodiedTo(larger).count { it.isReRootFrom(smaller) } + larger.custodiedTo(smaller).count { it.isReRootFrom(larger) }
        assertEquals("no re-root from either side", 0, reRoots)

        if (smallerFirst) {
            reveal(smaller)
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { larger.count(smaller, "found through a link") }
            reveal(larger)
        } else {
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { smaller.count(larger, "added back") }
            reveal(smaller)
        }

        lab.assertConverged(
            listOf(smaller, larger),
            atLeast = 2,
            timeoutMs = MeshLab.SPOOL_AWAIT_MS,
            conversation = dmThreadOf(smaller, larger),
        )
        for (text in listOf("added back", "found through a link")) {
            assertEquals("$text is one row on each side", listOf(1, 1), listOf(smaller.count(larger, text), larger.count(smaller, text)))
        }
        assertTrue("post-quantum both ways", smaller.rootIsPq(larger) && larger.rootIsPq(smaller))
    }

    private fun reveal(node: LabNode) {
        node.custodyGate.reveal()
        node.manager.refreshRelays()
    }

    /** Waits until both sides of a pair that met over the relay alone have confirmed their DM session ([confirmedOnce]). */
    private suspend fun awaitConfirmedOverTheRelay(
        a: LabNode,
        b: LabNode,
        spool: FakeSpool,
    ) {
        val confirmed =
            lab.tryAwait(2, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                listOf(a.ratchetRow(b), b.ratchetRow(a)).count { it.confirmedOnce() }
            }
        // Built after the wait, so it shows the state the wait gave up on.
        if (!confirmed) {
            throw AssertionError(
                "the sessions never confirmed\n  ${a.rowLine(b)}\n  ${b.rowLine(a)}\n${relayLines(a, b)}\n" +
                    "${custodyLines(a to b, b to a)}\n${spoolLines(spool)}\n${lab.report(listOf(a, b))}",
            )
        }
    }

    /**
     * Whether this side's classical root confirmed: it still holds it confirmed, or it holds its own pending post-quantum
     * init over that root with `lastUnreadableResetAt` at 0, the row shape the deleted `CTL_PQ_ROOT` re-root left (the
     * session-set contract §9, revision 186). Any reset stamps it, so no build makes that shape now and the clause is inert;
     * one over our own unanswered classical first contact gives the same row shape otherwise.
     */
    private fun RatchetEngine.SessionState?.confirmedOnce(): Boolean {
        if (this == null) return false
        val overClassical = rootIsPq && prevRoot != null && !prevRootIsPq
        val ownPqReRoot = weAreInitiator && lastResetSentAt > 0L && lastUnreadableResetAt == 0L
        return confirmed || (overClassical && ownPqReRoot)
    }

    /** What each node holds in custody for its peer, as (frame type, the DM's init kind). */
    private suspend fun custodyLines(vararg pairs: Pair<LabNode, LabNode>): String =
        pairs
            .map { (from, to) ->
                val frames = from.custodiedTo(to).map { "${WireCodec.decodeEnvelope(it.signed)?.type}/${it.initKind()}" }
                "  ${from.name} custody to ${to.name}: $frames"
            }.joinToString("\n")

    /** What the relay took, as blob counts by scope, and every scope a connection subscribed to (hex prefixes). */
    private fun spoolLines(spool: FakeSpool): String {
        val pushed = synchronized(spool.pushedInto) { spool.pushedInto.groupingBy { it.first.take(SCOPE_LABEL_CHARS) }.eachCount() }
        val subscribed = spool.subscribedScopes.map { it.take(SCOPE_LABEL_CHARS) }.sorted()
        return "  relay pushes by scope: $pushed\n  relay subscriptions: $subscribed"
    }

    /** Waits until [node] holds a connected relay (a completed hello), so what it does next has a relay to go to. */
    private suspend fun awaitRelayConnected(node: LabNode) {
        val up = lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (node.manager.spoolStatus().any { it.connected }) 1 else 0 }
        if (!up) throw AssertionError("${node.name} never connected to its relay\n${relayLines(node)}")
    }

    /** Each node's relays as its status reads them: connected, error, and each scope's label, kind and convergence. */
    private fun relayLines(vararg nodes: LabNode): String =
        nodes.joinToString("\n") { n ->
            "  ${n.name} relays: " +
                n.manager.spoolStatus().joinToString { st ->
                    "${st.url} connected=${st.connected} err=${st.lastError} scopes=" +
                        st.scopes.joinToString { "${it.label.take(SCOPE_LABEL_CHARS)}${if (it.pair) "(pair)" else ""}:${it.converged}" }
                }
        }

    /** A DM-form chat from [from] to [to] whose ratchet header carries a post-quantum init: a frame of a pending v4 root. */
    private fun RelayEnvelope.carriesPqInit(
        from: LabNode,
        to: LabNode,
    ): Boolean =
        type == FrameType.CHAT && group == null && senderId == from.nodeId && recipientId == to.nodeId &&
            WireCodec
                .decodePayload<ChatContent>(payload)
                ?.enc
                ?.r
                ?.init
                ?.pq != null

    // --- 2. crossing re-roots with S0's frames in flight ---

    /**
     * Revision 11's crossing, read in the session set: a classical pair (S0) both of whose sides go post-quantum, each
     * with a DM sealed on S0 while apart still in flight. Neither re-roots at once: a set build never sends ctl 14 to a
     * peer its next seal would enter (§13 B). Each enters the session set at its next seal (contract §1) and starts an
     * unflagged v4 session, and the two v4 inits cross: each side adds the other's, and §5's order brings both onto the
     * same post-quantum session. Here the smaller's frames reach the larger first, and S0's in-flight frames land last in
     * each batch, after the crossing.
     *
     * Oracle: no re-root from the smaller; the larger in the set at its seal with an unflagged v4 init; every S0 and
     * unacked DM of the window is one row on its recipient, duplicates stay bounded, and the pair converges on one
     * post-quantum session.
     */
    @Test
    fun crossingReRootsWithS0InFlightTheWinnersReRootLandingFirst() = runBlocking { crossingReRoots(smallerFirst = true) }

    /**
     * [crossingReRootsWithS0InFlightTheWinnersReRootLandingFirst] in the other order: the larger's re-root reaches the
     * smaller first (it **wins** against it, the anchor set, then the larger **loses by id** to the smaller's), and S0's
     * frames ride each batch where custody put them, ahead of the re-roots.
     */
    @Test
    fun crossingReRootsWithS0InFlightTheLosersReRootLandingFirst() = runBlocking { crossingReRoots(smallerFirst = false) }

    private suspend fun crossingReRoots(smallerFirst: Boolean) {
        val pair = classicalPairApartThenPq(lossyToSmaller = false, lossyToLarger = false)
        val (smaller, larger) = pair.smaller to pair.larger
        heldLinkUntilPinned(smaller, larger, smallerPins = true, largerPins = true)
        // No at-once re-root from the smaller: no build sends ctl 14 now (§9 deletes the re-root, revision 186).
        withContext(Dispatchers.Default) { smaller.transport.awaitInboundDrained() }
        assertFalse("no re-root from the smaller", smaller.transport.held(larger.transport).any { it.isReRootFrom(smaller) })
        // The larger enters the session set at its seal (it pinned the smaller's key, contract §1) and starts a v4 session:
        // a plain start, unflagged, since no declaration of its stands (§5's upgrade; §9 deletes the re-root for the set).
        assertTrue(larger.sendDm(smaller, "the larger's first post-quantum dm"))
        assertTrue("the larger entered the set at its seal", larger.sessionSetWith(smaller) != null)
        assertTrue(
            "the larger's dm rides an unflagged v4 init",
            larger.transport.held(smaller.transport).any { it.isDmFrom(larger) && it.initKind() == Init.PQ && !it.isFlaggedFrom(larger) },
        )
        assertTrue(smaller.sendDm(larger, "the smaller's first post-quantum dm"))

        val s0 = pair.inFlight.values.toSet()
        if (smallerFirst) {
            // S0's frames last in each batch, after the crossing.
            smaller.transport.release(larger.transport, keepHolding = true) { b -> b.sortedBy { if (it.isS0Frame()) 1 else 0 } }
            larger.transport.release(smaller.transport) { b -> b.sortedBy { if (it.isS0Frame()) 1 else 0 } }
            smaller.transport.release(larger.transport)
        } else {
            larger.transport.release(smaller.transport, keepHolding = true)
            smaller.transport.release(larger.transport)
            larger.transport.release(smaller.transport)
        }

        lab.assertConverged(listOf(smaller, larger), atLeast = WINDOW_DMS, conversation = dmThreadOf(smaller, larger))
        assertEveryDmOnce(smaller, larger)
        assertDuplicatesBounded(smaller, larger)
        assertTrue("one post-quantum root", smaller.rootIsPq(larger) && larger.rootIsPq(smaller))
        assertTrue("s0's frames were in flight: $s0", s0.isNotEmpty())
    }

    /**
     * Revision 10's race, read in the session set: the smaller (we) never receives the larger's `pqkeys`, so it is not ready
     * and its forced reset is classical (FSR §7's: it holds no pin of the larger's, so it is outside the set). The larger
     * pinned ours: it enters the session set at its next seal (contract §1) and starts an unflagged v4 session. The two
     * cross with S0's frames in flight. Our side enters the set on the larger's v4 init; the larger's lock refuses our
     * classical reset (counted) and declares in the core (§6), and the pair meets on one post-quantum session.
     *
     * Oracle: the larger in the set at its seal with an unflagged v4 init; every S0 and unacked DM of the window is one row
     * on its recipient, duplicates stay bounded, the larger counts our classical reset as a refusal, and both sides seal
     * on a post-quantum session.
     */
    @Test
    fun ourClassicalResetLosesByKindToTheLockedPeersReRootWithS0InFlight() =
        runBlocking {
            val pair = classicalPairApartThenPq(lossyToSmaller = true, lossyToLarger = false)
            val (we, peer) = pair.smaller to pair.larger
            heldLinkUntilPinned(we, peer, smallerPins = false, largerPins = true)
            assertEquals("not ready toward the peer", null, we.pqKeysOf(peer.nodeId))

            assertEquals(null, we.resetSession(peer))
            assertTrue("our reset is classical", we.transport.held(peer.transport).any { it.isResetFrom(we, Init.CLASSICAL) })
            // The peer enters the session set at its seal (it pinned our key) and starts a v4 session, unflagged.
            assertTrue(peer.sendDm(we, "the peer's first post-quantum dm"))
            assertTrue("the peer entered the set at its seal", peer.sessionSetWith(we) != null)
            assertTrue(
                "the peer's dm rides an unflagged v4 init",
                peer.transport.held(we.transport).any { it.isDmFrom(peer) && it.initKind() == Init.PQ && !it.isFlaggedFrom(peer) },
            )
            val refusedBefore = peer.metrics.keys().pqDowngradeRefused

            peer.transport.release(we.transport, keepHolding = true)
            assertTrue(
                "we never entered the set on the peer's v4 init",
                lab.tryAwait(1) { if (we.sessionSetWith(peer) != null) 1 else 0 },
            )
            we.transport.release(peer.transport)
            peer.transport.release(we.transport)
            // Our ✓✓s sealed under our classical reset are refused by the peer's lock; it re-seals the DMs they answered,
            // and each re-seal opens fresh here and draws its ✓✓ again: the first at once, the rest at the minute's end
            // (revision 66 §4's one frame per peer per minute), so the scenario lets the minutes pass.
            lab.awaitTicksOverPacedMinutes(we, peer)

            lab.assertConverged(listOf(we, peer), atLeast = WINDOW_DMS - 1, conversation = dmThreadOf(we, peer))
            assertEveryDmOnce(we, peer)
            assertDuplicatesBounded(we, peer)
            assertTrue("the peer's lock refused our classical reset", peer.metrics.keys().pqDowngradeRefused > refusedBefore)
            assertTrue("one post-quantum session both ways", we.rootIsPq(peer) && peer.rootIsPq(we))
        }

    /**
     * Revisions 10 and 11's race, read in the session set. Neither side is ready, and both force a classical reset. The
     * larger's (P's) reaches the smaller (W) first, which **keeps** its own over it (same kind, the smaller id) on FSR §7 with
     * the larger's init as its anchor. Then P becomes ready (it asks for and pins W's `pqkeys`) and enters the session set at
     * its next seal (contract §1): its own pending classical reset migrates as its declaration (revision 47), and the start
     * the upgrade makes while it stands is flagged, so P's declared session is a flagged v4 one, pending. That init reaches W,
     * which enters the set on it and hears a loss: P's v4 session live, W's own standing ended, W's classical reset still
     * pending. W's classical reset reaches P afterwards: P's lock refuses it (§3, counted per frame) and records it under the
     * standing, minting no second declaration.
     *
     * Oracle: P's declared session the flagged v4, pending; W's heard loss with P's session live and W's classical pending;
     * P's refusal recorded and counted, one declaration only; the pair on one live v4 session of the same id; every S0 and
     * unacked DM of the window one row on its recipient, duplicates bounded; every ✓✓ in. W's ✓✓ sealed under its own
     * pending classical reset is refused by P's lock; P's re-seal of the DM it answered reaches W as a copy, which draws
     * the ✓✓ again under the v4 session (revision 65 §4).
     */
    @Test
    @Suppress("LongMethod") // one order, its five phases in sequence
    fun aClassicalCrossingThenThePeersSealEntersTheSetAndItsV4DeclarationIsHeard() =
        runBlocking {
            val pair = classicalPairApartThenPq(lossyToSmaller = true, lossyToLarger = true)
            val (we, peer) = pair.smaller to pair.larger
            heldLinkUntilPinned(we, peer, smallerPins = false, largerPins = false)

            // 1. FSR §7: both reset classically; ours keeps over the larger's, anchored.
            assertEquals(null, we.resetSession(peer))
            assertEquals(null, peer.resetSession(we))
            val ours = checkNotNull(we.rootTagFor(peer))
            assertTrue(peer.transport.held(we.transport).any { it.isResetFrom(peer, Init.CLASSICAL) })
            peer.transport.releaseWhere(we.transport) { true }
            assertTrue(
                "we never anchored the peer's classical reset",
                lab.tryAwait(1) { if (we.ratchetRow(peer)?.peerInitEphPub != null) 1 else 0 },
            )
            assertEquals("our classical reset keeps over a same-kind init from the larger id", ours, we.rootTagFor(peer))

            // 2. The peer becomes ready toward us and enters the set at its seal: its declared session the flagged v4.
            we.transport.lossy(peer.transport)
            peer.reoffer() // the want's first sight: the grace runs from it
            lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
            peer.reoffer()
            passKeysUntil(we, peer) { peer.pqKeysOf(we.nodeId) != null }
            assertTrue(peer.sendDm(we, "the peer's first post-quantum dm"))
            assertTrue("its dm rides the flagged v4 init", peer.transport.held(we.transport).any { it.isReRootFrom(peer) })
            val declared = peerDeclaredV4(peer, we)
            val declaredBefore = peer.metrics.keys().dmLossesDeclared
            val refusedBefore = peer.metrics.keys().pqDowngradeRefused

            // 3. We enter the set on the peer's v4 init and hear its loss.
            peer.transport.release(we.transport, keepHolding = true)
            assertHeardTheLoss(we, peer, declared)

            // 4. Our classical reset reaches the peer: its lock refuses it, under its standing, and declares nothing more.
            we.transport.release(peer.transport)
            peer.transport.release(we.transport)
            assertRefusedUnderTheStanding(peer, we, refusedBefore)
            assertEquals("no second declaration", declaredBefore, peer.metrics.keys().dmLossesDeclared)

            // 5. One live v4 session of the same id both ways, every DM once, duplicates bounded, every ✓✓ in, the re-answers
            // paced one frame a minute.
            awaitOneLiveV4(we, peer)
            awaitWindowLanded(we, peer)
            lab.awaitTicksOverPacedMinutes(we, peer)
            assertEveryDmOnce(we, peer)
            assertDuplicatesBounded(we, peer)
            lab.assertConverged(listOf(we, peer), atLeast = WINDOW_DMS - 1, conversation = dmThreadOf(we, peer))
        }

    /** The peer's standing declaration toward [we]: its own flagged v4 session, pending. Its id. */
    private suspend fun peerDeclaredV4(
        peer: LabNode,
        we: LabNode,
    ): SessionId {
        val set = checkNotNull(peer.sessionSetWith(we)) { "the peer never entered the set at its seal" }.set
        val declared = checkNotNull(set.declared?.let(set::session)) { "no declaration stands on the peer" }
        assertTrue("the peer's declared session: its own flagged v4", declared.ours && declared.flagged)
        assertEquals(Kind.POST_QUANTUM, declared.kind)
        assertEquals(SessionState.PENDING, declared.state)
        return declared.id
    }

    /** [we] entered the set on the peer's declaration and heard it as a loss: that session live, our standing ended. */
    private suspend fun assertHeardTheLoss(
        we: LabNode,
        peer: LabNode,
        declared: SessionId,
    ) {
        val heard =
            lab.tryAwait(1) {
                if (we
                        .sessionSetWith(peer)
                        ?.set
                        ?.session(declared)
                        ?.state == SessionState.LIVE
                ) {
                    1
                } else {
                    0
                }
            }
        assertTrue("we never heard the peer's loss: ${we.sessionSetWith(peer)?.set?.sessions?.map { it.id to it.state }}", heard)
        val ourSet = checkNotNull(we.sessionSetWith(peer)).set
        assertTrue("a heard loss", we.metrics.keys().dmLossesHeard >= 1)
        assertNull("our standing ended with it", ourSet.declared)
        val pending = ourSet.sessions.filter { it.ours && it.state == SessionState.PENDING }.map { it.kind }
        assertTrue("our classical reset still pending: $pending", Kind.CLASSICAL in pending)
    }

    /** The [peer]'s lock refused [we]'s classical init, counted and recorded by its init. */
    private suspend fun assertRefusedUnderTheStanding(
        peer: LabNode,
        we: LabNode,
        refusedBefore: Long,
    ) {
        val counted = lab.tryAwait(1) { if (peer.metrics.keys().pqDowngradeRefused > refusedBefore) 1 else 0 }
        assertTrue("the peer's lock never refused our classical reset", counted)
        val recorded =
            lab.tryAwait(1) {
                if (peer
                        .sessionSetWith(we)
                        ?.set
                        ?.lockRefusedIds
                        .orEmpty()
                        .isNotEmpty()
                ) {
                    1
                } else {
                    0
                }
            }
        assertTrue("the refusal recorded by its init", recorded)
    }

    /** [n]'s live post-quantum sessions toward [p], by id. */
    private suspend fun liveV4(
        n: LabNode,
        p: LabNode,
    ): List<SessionId> =
        n
            .sessionSetWith(p)
            ?.set
            ?.sessions
            .orEmpty()
            .filter { it.state == SessionState.LIVE && it.kind == Kind.POST_QUANTUM }
            .map { it.id }

    /** Both sides hold exactly one live post-quantum session, the same one. */
    private suspend fun awaitOneLiveV4(
        a: LabNode,
        b: LabNode,
    ) {
        val one = lab.tryAwait(1) { if (liveV4(a, b).size == 1 && liveV4(a, b) == liveV4(b, a)) 1 else 0 }
        assertTrue("the pair never met on one live v4 session: ${liveV4(a, b)} / ${liveV4(b, a)}", one)
    }

    /** Every DM of the window landed on both sides. */
    private suspend fun awaitWindowLanded(
        a: LabNode,
        b: LabNode,
    ) {
        val landed = lab.tryAwait(1) { if (minOf(a.decrypted(a.dmWith(b)).size, b.decrypted(b.dmWith(a)).size) >= WINDOW_DMS - 1) 1 else 0 }
        assertTrue("the window's DMs never landed", landed)
    }

    // --- 9. a downgrade refused while not ready, owed until the keys come ---

    /**
     * The owed downgrade reset (the pqxdh contract §8, revisions 1 and 8; the stage 3 crypto review). Bob holds Alice locked
     * (her ML-DSA key pinned, she a contact), but her `pqkeys` frame is gone from him (evicted; the pin and its version floor
     * stay), so he is not ready toward her. Alice, never ready toward Bob (his `pqkeys` never reach her), sends one classical
     * DM and then stays silent. Bob refuses it and, not ready, owes the reset and asks for her keys. Once her frame reaches
     * him (his ask past the grace, her answer re-pinned at the floor), `afterPqPin` retries the owed reset at once, whichever
     * id is smaller, with no further copy of the DM. It is v4: Alice adopts it over her own classical init by kind and
     * re-seals her unacked window.
     *
     * Oracle: no reset while Bob is not ready; then exactly one v4 reset from Bob (distinct frame ids, custody re-serves
     * included); Alice's DM is one row on Bob; the pair converges on Bob's post-quantum root.
     */
    @Test
    fun aDowngradeRefusedWhileNotReadyDrawsOneResetOnceTheKeysComeTheSenderSmaller() =
        runBlocking { owedDowngradeReset(senderSmaller = true) }

    /** [aDowngradeRefusedWhileNotReadyDrawsOneResetOnceTheKeysComeTheSenderSmaller] with Alice the larger id. */
    @Test
    fun aDowngradeRefusedWhileNotReadyDrawsOneResetOnceTheKeysComeTheSenderLarger() =
        runBlocking { owedDowngradeReset(senderSmaller = false) }

    private suspend fun owedDowngradeReset(senderSmaller: Boolean) {
        val (smaller, larger) = bySize(lab.pqNode("alice"), lab.pqNode("bob"))
        val (alice, bob) = if (senderSmaller) smaller to larger else larger to smaller
        // Every v4 reset Bob hands Alice's pipe, by frame id; his `pqkeys` are lost on it, so Alice is never ready.
        val resets = ConcurrentHashMap.newKeySet<String>()
        val bobToAlice = { w: WireEnvelope ->
            if (w.isResetFrom(bob, Init.PQ)) WireCodec.decodeEnvelope(w.signed)?.id?.let(resets::add)
            w.isPqKeys()
        }
        lab.link(alice, bob) { bob.transport.lossy(alice.transport, bobToAlice) }
        lab.awaitAcquainted(alice, bob)
        lab.befriend(alice, bob)
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        bob.evictPqKeysOf(alice)
        assertTrue("bob holds alice locked", bob.pqPinned(alice.nodeId) && bob.manager.pqKeepSet().keeps(alice.nodeId))
        assertEquals("and not ready toward her", null, bob.pqKeysOf(alice.nodeId))

        val refused = bob.metrics.keys().pqDowngradeRefused
        assertTrue(alice.sendDm(bob, "the one classical dm"))
        lab.await(1) { (bob.metrics.keys().pqDowngradeRefused - refused).toInt() }
        withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
        assertEquals("no reset while not ready", emptySet<String>(), resets.toSet())
        assertEquals(0, bob.count(alice, "the one classical dm"))

        // Alice's `pqkeys` reach Bob: his want's first sight, the grace, then his ask, which she answers.
        bob.reoffer()
        lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
        bob.reoffer()
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        assertTrue(
            "alice's dm never came back to bob: ${resets.size} resets, ${bob.rowLine(alice)} / ${alice.rowLine(bob)}",
            lab.tryAwait(1) { bob.count(alice, "the one classical dm") },
        )

        lab.assertConverged(listOf(alice, bob), atLeast = 1, conversation = dmThreadOf(alice, bob))
        assertEquals("alice's dm is one row on bob", 1, bob.count(alice, "the one classical dm"))
        assertEquals("exactly one v4 reset from bob", 1, resets.size)
        assertTrue("bob's root", bob.rootIsPq(alice) && bob.ratchetRow(alice)?.weAreInitiator == true)
    }

    // --- shared setup and reads ---

    /** A classical pair gone post-quantum ([classicalPairApartThenPq]): its two sides by id, and S0's in-flight DMs. */
    private class GoingPq(
        val smaller: LabNode,
        val larger: LabNode,
        val inFlight: Map<String, String>,
    )

    /**
     * Alice and Bob, contacts with post-quantum off, on a confirmed classical root S0 (a DM each way), with the clock past
     * the responder's skew wait; then apart, each seals one more DM on S0 (custodied, in flight), and both go post-quantum
     * ([goPostQuantum]). [lossyToSmaller] / [lossyToLarger]: the other side's `pqkeys` never reach that side once linked.
     * Not linked on return.
     */
    private suspend fun classicalPairApartThenPq(
        lossyToSmaller: Boolean,
        lossyToLarger: Boolean,
        // A relay both nodes dial, each taken off it at once, so everything here crosses the radio.
        spool: FakeSpool? = null,
        // Appended to the nodes' names, for a case that builds more than one pair.
        suffix: String = "",
    ): GoingPq {
        val (smaller, larger) =
            bySize(lab.node("alice$suffix", board = false, spool = spool), lab.node("bob$suffix", board = false, spool = spool))
        if (spool != null) {
            lab.leaveRelay(smaller)
            lab.leaveRelay(larger)
        }
        lab.link(smaller, larger)
        lab.awaitAcquainted(smaller, larger)
        lab.befriend(smaller, larger)
        assertTrue(smaller.sendDm(larger, "s0 opens"))
        lab.await(1) { larger.count(smaller, "s0 opens") }
        assertTrue(larger.sendDm(smaller, "s0 answers"))
        lab.await(1) { smaller.count(larger, "s0 answers") }
        lab.unlink(smaller, larger)
        // Past the classical root's stamp plus the skew, so the responder may re-root too (revision 11).
        lab.clock.advance(Protocol.MAX_FUTURE_SKEW_MS + PQ_SLACK_MS)
        assertTrue(smaller.sendDm(larger, "s0 in flight from the smaller"))
        assertTrue(larger.sendDm(smaller, "s0 in flight from the larger"))
        val inFlight =
            mapOf(
                smaller.ownMessageId(smaller.dmWith(larger), "s0 in flight from the smaller") to "s0 in flight from the smaller",
                larger.ownMessageId(larger.dmWith(smaller), "s0 in flight from the larger") to "s0 in flight from the larger",
            )
        lab.goPostQuantum(smaller, larger)
        lossy[smaller.nodeId] = lossyToSmaller
        lossy[larger.nodeId] = lossyToLarger
        s0Ids += inFlight.keys
        return GoingPq(smaller, larger, inFlight)
    }

    private val lossy = HashMap<String, Boolean>()
    private val s0Ids = HashSet<String>()

    /**
     * Links [smaller] and [larger] with every frame held both ways, and passes everything but DM frames (profiles,
     * `pqkeys`, asks) until each side that [smallerPins] / [largerPins] says pins the other's `pqkeys`: S0's custody
     * re-serves and every root the pins set off stay parked. A side [classicalPairApartThenPq] made lossy loses the other's
     * `pqkeys` on the way.
     */
    private suspend fun heldLinkUntilPinned(
        smaller: LabNode,
        larger: LabNode,
        smallerPins: Boolean,
        largerPins: Boolean,
    ) {
        lab.link(smaller, larger) {
            smaller.transport.hold(larger.transport)
            larger.transport.hold(smaller.transport)
            if (lossy[larger.nodeId] == true) smaller.transport.lossy(larger.transport) { it.isPqKeys() }
            if (lossy[smaller.nodeId] == true) larger.transport.lossy(smaller.transport) { it.isPqKeys() }
        }
        // Each side's post-quantum profile (`pqv`) too: a want is first seen only once it is pinned.
        passKeysUntil(smaller, larger) {
            smaller.pinned(larger.nodeId)?.pqv != null && larger.pinned(smaller.nodeId)?.pqv != null &&
                (!smallerPins || smaller.pqKeysOf(larger.nodeId) != null) && (!largerPins || larger.pqKeysOf(smaller.nodeId) != null)
        }
        // The link-up's custody serve of S0's in-flight frames, parked both ways.
        lab.await(1) { if (smaller.transport.held(larger.transport).any { it.isS0Frame() }) 1 else 0 }
        lab.await(1) { if (larger.transport.held(smaller.transport).any { it.isS0Frame() }) 1 else 0 }
        withContext(Dispatchers.Default) { listOf(smaller, larger).forEach { it.transport.awaitInboundDrained() } }
    }

    /** Lets every non-DM frame through both ways, again and again, until [done]. */
    private suspend fun passKeysUntil(
        a: LabNode,
        b: LabNode,
        done: suspend () -> Boolean,
    ) {
        val ok =
            lab.tryAwait(1) {
                a.transport.releaseWhere(b.transport) { !it.isDm() }
                b.transport.releaseWhere(a.transport) { !it.isDm() }
                if (done()) 1 else 0
            }
        assertTrue(
            "the pins never landed: ${a.name} holds ${a.pqKeysOf(b.nodeId)?.version}, ${b.name} holds ${b.pqKeysOf(a.nodeId)?.version}",
            ok,
        )
    }

    /** No DM is two rows on either side (a re-seal keeps its id, so a second row is a second delivery), S0's included. */
    private suspend fun assertEveryDmOnce(
        a: LabNode,
        b: LabNode,
    ) {
        for (n in listOf(a, b)) {
            val bodies = n.decrypted(dmThreadOf(a, b)(n)).map { it.second }
            val twice = bodies.groupingBy { it }.eachCount().filterValues { it > 1 }
            assertTrue("${n.name} holds rows twice: $twice", twice.isEmpty())
        }
        for (text in S0_IN_FLIGHT) {
            val rows = listOf(a, b).map { n -> n.decrypted(dmThreadOf(a, b)(n)).count { it.second == text } }
            assertEquals("$text is one row on each side", listOf(1, 1), rows)
        }
    }

    /** RATCHET_DUPLICATE stays within the window's copies: each DM of it at most re-sealed and re-served once more. */
    private fun assertDuplicatesBounded(
        a: LabNode,
        b: LabNode,
    ) {
        for (n in listOf(a, b)) {
            val dupes = n.drops(DropReason.RATCHET_DUPLICATE)
            assertTrue("${n.name} dropped $dupes duplicates", dupes <= DUPLICATE_BOUND)
        }
    }

    private fun WireEnvelope.isS0Frame(): Boolean = WireCodec.decodeEnvelope(signed)?.id in s0Ids

    private companion object {
        /**
         * The DMs whose stored copies are aired: inside the lab's newest-messages window (`MeshLab.WINDOW`) and a carrier's
         * per-sender custody cap. Revision 66's replay bound is the ratchet's DUPLICATE, so the count needs no more; the
         * forged-copy memo's overflow is `InboundPipelineTest`'s.
         */
        const val AIRED_DMS = 13

        /** Past the minute of revision 66's one sealed-again ✓✓ frame per peer. */
        const val RE_ANSWER_MINUTE_MS = 61_000L

        /**
         * The stored DMs aired while one is sealed again; the minutes their ✓✓s may take at one frame of up to 12 ids a
         * minute (revision 69), one more for the fresh seal; and how long each minute's airing waits for the ✓✓.
         */
        const val AIRED_FEW = 20
        const val PACED_MINUTES = (AIRED_FEW + 1) / 12 + 2
        const val AIR_MINUTE_WAIT_MS = 5_000L

        /** The seen-copy queue's size (`MeshManager.SEEN_COPY_QUEUE`): the most copies a scenario airs before a check. */
        const val SEEN_COPY_SLICE = 13

        /** How long [airSlices] waits for the seen-copy worker to move before it calls it stalled. */
        const val SLICE_STALL_MS = 30_000L

        /** The two-carrier case's answered-record cap, and its DMs: more than the cap. */
        const val TWO_CARRIER_CAP = 3
        const val TWO_CARRIER_DMS = 6

        /** The pacer's minute (`InboundPipeline.RE_ANSWER_MS`): the least gap between two re-answer frames to one peer. */
        const val RE_ANSWER_PACE_MS = 60_000L

        /** How many paced minutes [settleAnswers] may let pass before it calls Bob unsettled. */
        const val TICK_SETTLE_MINUTES = 4

        /** The pinned stranger's unreadable DMs, past the heuristic's three. */
        const val STRANGER_DMS = 3

        /** The paced case's held DMs, and the minutes its sessions move. */
        const val PACED_DMS = 50
        const val PACED_MINUTES_MOVING = 4

        /** Bob's DMs after Alice's reinstall: past the heuristic's three distinct frames. */
        const val REINSTALL_DMS = 4

        /** A step of the lab clock between two stamps a scenario orders. */
        const val STAMP_STEP_MS = 1_000L

        /** How long the aired DMs may take to land and tick in the lab. */
        const val AIRED_DMS_AWAIT_MS = 5 * 60_000L

        /** Revision 69: the ids one re-answer frame carries. */
        const val RE_ANSWER_IDS = 12

        /** How many minutes the stored copies are aired: enough for every id at 12 a minute, and two more. */
        const val AIRED_MINUTES = AIRED_DMS / RE_ANSWER_IDS + 3

        /** The minutes of airing after every id was answered once. */
        const val AIRED_AGAIN_MINUTES = 3

        /** The DMs every crossing scenario's window holds: S0's two, the two in flight, and the post-quantum ones. */
        const val WINDOW_DMS = 6

        /** Fresh pairs drawn until U's id falls below D's: each draw is even odds, so 12 miss once in 4,096. */
        const val ID_ORDER_ATTEMPTS = 12

        /** Each DM of the window re-sealed and re-served once more, on both sides. */
        const val DUPLICATE_BOUND = 2L * WINDOW_DMS

        /** How much of a scope's label (a peer or group id) a failure line prints. */
        const val SCOPE_LABEL_CHARS = 8

        val S0_IN_FLIGHT = listOf("s0 in flight from the smaller", "s0 in flight from the larger")
    }
}

package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.InboundPipeline
import app.getknit.knit.mesh.PqAskPlanner
import app.getknit.knit.mesh.SeenSet
import app.getknit.knit.mesh.crypto.pq.PqOwedResets
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
import org.robolectric.shadows.ShadowLog
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The owed downgrade reset (ADR 2026-11.d97g; the pqxdh contract §8, revisions 28 to 30; the stage 3 crypto and security
 * reviews): a reset we owe a locked peer, deferred and later sent. Two cases pin what our `pqkeys` pin of the peer must do
 * (`MeshManager.afterPqPin`, `InboundPipeline.retryOwedDowngrades`) when a restore's own reset waits for the same pin, and
 * when the peer kept writing for more than a day before it. The rest pin F4's owed reset (revision 28): a peer that lost its
 * state and its pin of us writes classical follow-ups under a reset the air lost, and our reset is owed on reading them, in
 * either root role; inside our 6 h floor it waits for the 60 s tick past it (revision 29). Beside them, revision 30's lone
 * flagged reset over our confirmed init (at once, or inside qerd's minute and then on the tick), a classical reset crossing
 * our v4 init in both stamp orders, a relay replaying the genuine frames at every stage, and a blocked locked peer.
 * `PqSessionLabTest` holds the plain owed reset; `MaliciousForkLabTest` the blocked peer's refused v1 DM and the group-only
 * budget.
 *
 * A locked peer we are not ready toward is made with [LabNode.evictPqKeysOf] (the pool's eviction: the pin and its floor
 * stay, the frame goes), and the keys come back through our own ask past its grace. A peer that lost its state is
 * restored from a backup older than its pin ([restoreFromBackupBeforePinning]). The owed reset's timers run on the
 * pipeline's downgrade clock, the wall clock unless a node boots with [LabLimits.downgradeOnLabClock], which every case
 * from F4's on does, so a jump and a tick ([LabNode.reoffer]) move them. No board on any node.
 */
@RunWith(RobolectricTestRunner::class)
@Suppress("LargeClass") // the owed reset's whole set over one wiped-pair fixture ([wipedPair]); splitting would scatter it
class PqOwedResetLabTest {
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
     * `afterPqPin`'s order (the crypto review): the owed reset before the restore's. Bob, the larger id, pinned Alice's
     * `pqkeys` but does not keep her yet, and her frame is gone from him; she writes him classically and he opens it. He is
     * restored from a backup: his restore reset waits for his readiness toward her (her profile carries `CAP_PQ`). Alice
     * forces a classical reset, which Bob, still not keeping her, takes: he holds a confirmed classical session as its
     * responder. Then he accepts her (she is locked) and she forces another classical reset, which he refuses: a v4 reset is
     * owed. At his pin of her keys, the owed reset goes first and is v4; the restore's reset then has nothing to do. In the
     * other order the restore's marker (a flagged frame under the classical session) would go first and start his 6 h floor,
     * holding the owed reset for six hours.
     *
     * Oracle: Bob puts no reset on Alice's pipe before the pin; the first one after it is v4; the pair converges on Bob's
     * post-quantum root with Alice's DM delivered.
     */
    @Test
    fun theOwedResetGoesBeforeTheRestoresResetAtThePin() =
        runBlocking {
            val (alice, bob) = bySize(lab.pqNode("alice"), lab.pqNode("bob"))
            // Every reset-flagged DM Bob hands Alice's pipe, first sight in order, by its init's kind; his `pqkeys` are
            // lost on it, so Alice is never ready toward him.
            val seen = ConcurrentHashMap.newKeySet<String>()
            val bobsResets = CopyOnWriteArrayList<Init?>()
            val bobToAlice = { w: WireEnvelope ->
                val id = WireCodec.decodeEnvelope(w.signed)?.id
                val reset = w.isDmFrom(bob) && (w.header()?.flags ?: 0) and RatchetHeader.FLAG_RESET != 0
                if (reset && id != null && seen.add(id)) bobsResets += w.initKind()
                w.isPqKeys()
            }
            lab.link(alice, bob) { bob.transport.lossy(alice.transport, bobToAlice) }
            lab.awaitAcquainted(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            bob.evictPqKeysOf(alice)
            assertTrue(alice.sendDm(bob, "before the restore"))
            lab.await(1) { bob.count(alice, "before the restore") }

            bob.restoreFromBackup()
            lab.link(alice, bob) { bob.transport.lossy(alice.transport, bobToAlice) }
            lab.awaitAcquainted(alice, bob)
            assertEquals("alice's classical reset went", null, alice.resetSession(bob))
            assertTrue(
                "bob never took alice's classical root after the restore: ${bob.rowLine(alice)}",
                lab.tryAwait(1) { if (bob.ratchetRow(alice)?.let { it.confirmed && !it.rootIsPq } == true) 1 else 0 },
            )

            // Bob's contact-acceptance pass for this accept (`MeshManager.onAcceptanceMoved`, which `befriend`'s re-arm wait
            // does not cover) releases his held restore reset if he is ready by then. It must run now, while he is not: left
            // racing, it lands after his pin and sends the restore's marker ahead of `afterPqPin`'s owed retry, flooring the
            // owed reset 6 h (chaos seeds 1018 and 1010, the whole class at --seed 1010).
            lab.await(1) {
                bob.metrics
                    .keys()
                    .acceptancePasses
                    .toInt()
            }
            val passes = bob.metrics.keys().acceptancePasses
            lab.befriend(alice, bob)
            lab.await(1) { if (bob.metrics.keys().acceptancePasses > passes) 1 else 0 }
            assertTrue("bob holds alice locked", bob.pqPinned(alice.nodeId) && bob.manager.pqKeepSet().keeps(alice.nodeId))
            // Bob's ✓✓ for her DM lands before Alice's second reset: sealed on the root that reset drains, it would reach her
            // after it and fail to open there (`AEAD_FAIL`, chaos seeds 1001, 1035, 1070, 1105, 1140), and nothing ticks it again.
            assertTrue(
                "bob's tick never reached alice: ${alice.missingAcks(alice.dmWith(bob), listOf(alice, bob))}",
                lab.tryAwait(1) { if (alice.missingAcks(alice.dmWith(bob), listOf(alice, bob)).isEmpty()) 1 else 0 },
            )
            lab.clock.advance(MINUTE_MS + PQ_SLACK_MS) // past alice's own reset floor
            val refused = bob.metrics.keys().pqDowngradeRefused
            assertEquals("alice's second classical reset went", null, alice.resetSession(bob))
            lab.await(1) { (bob.metrics.keys().pqDowngradeRefused - refused).toInt() }
            withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
            assertEquals("no reset from bob before his pin", emptyList<Init?>(), bobsResets.toList())

            becomeReadyToward(bob, alice)
            assertTrue(
                "bob put no v4 reset on the wire at his pin (a restore marker first would floor it 6 h): ${bob.rowLine(alice)}",
                lab.tryAwait(1) { bobsResets.size },
            )
            assertEquals("bob's first reset after the pin is v4", Init.PQ, bobsResets.first())

            lab.assertConverged(listOf(alice, bob), atLeast = 1, conversation = dmThreadOf(alice, bob))
            assertTrue("bob's root", bob.rootIsPq(alice) && bob.ratchetRow(alice)?.weAreInitiator == true)
        }

    /**
     * The owed reset of a peer that wrote for more than a day (the crypto review's Blocking finding). Alice holds Bob locked
     * but is not ready toward him (his frame evicted, his `pqkeys` withheld from her since); Bob, not ready toward her,
     * writes her a classical DM every [WRITE_STEP_MS] of lab time for [WRITE_SPAN_MS], each refused, then stops. At
     * [PIN_AT_MS] after his first DM Alice pins his keys: the reset she owes him goes, and he re-seals his unacked window.
     *
     * Oracle: every DM Bob wrote in the 24 h before Alice's pin is delivered to her, each once, and ticked; the pair meets
     * on one post-quantum root. Not `assertConverged`: Bob's older DMs are outside the reset's 24 h re-seal by the
     * contract, so the two message sets differ by design.
     *
     * lab-lint: allow missing-oracle — the message leg cannot pass by the contract's 24 h re-seal; the other legs are below.
     */
    @Test
    fun aLockedPeerWritingForMoreThanADayIsOwedItsLastDayAtThePin() =
        runBlocking {
            val (alice, bob) = bySize(lab.pqNode("alice"), lab.pqNode("bob"))
            lab.link(alice, bob) { alice.transport.lossy(bob.transport) { it.isPqKeys() } }
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            alice.evictPqKeysOf(bob)
            // Withheld from here on: Alice gets no frame of Bob's keys until she asks for them at the end.
            bob.transport.lossy(alice.transport) { it.isPqKeys() }

            val start = lab.clock.now()
            val written = ArrayList<Pair<Long, String>>()
            var at = 0L
            while (at <= WRITE_SPAN_MS) {
                if (at > 0) lab.clock.advance(WRITE_STEP_MS)
                val text = "bob at ${at / HOUR_MS} h"
                val refused = alice.metrics.keys().pqDowngradeRefused
                assertTrue(bob.sendDm(alice, text))
                lab.await(1) { (alice.metrics.keys().pqDowngradeRefused - refused).toInt() }
                written += lab.clock.now() to text
                at += WRITE_STEP_MS
            }
            withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }

            lab.clock.advance(start + PIN_AT_MS - lab.clock.now())
            bob.transport.lossy(alice.transport)
            becomeReadyToward(alice, bob)
            val pinnedAt = lab.clock.now()
            val lastDay = written.filter { (sentAt, _) -> sentAt >= pinnedAt - DAY_MS }.map { it.second }
            assertTrue("bob wrote nothing in the last day: $written", lastDay.isNotEmpty())
            for (text in lastDay) {
                assertTrue(
                    "$text, written in the day before alice's pin, never reached her: ${alice.rowLine(bob)}",
                    lab.tryAwait(1) { alice.count(bob, text) },
                )
            }

            // The oracle's other legs: one root on both sides, every DM of the last day one row and ticked.
            lab.awaitOneRoot(alice, bob)
            for (text in lastDay) assertEquals("$text is one row on alice", 1, alice.count(bob, text))
            assertTrue(
                "bob's last-day dms never ticked: ${bob.missingAcks(bob.dmWith(alice), listOf(alice, bob))}",
                lab.tryAwait(1) { if (bob.missingAcks(bob.dmWith(alice), listOf(alice, bob)).keys.none { it in lastDay }) 1 else 0 },
            )
        }

    // --- F4's owed reset on a remnant, and a lone flagged reset (revisions 28 to 30) ---

    /**
     * Revision 28, Bob the initiator of the pair's post-quantum root ([wipedPair]): Alice lost her state and her pin of
     * Bob, and is not ready toward him, while Bob holds her locked. Bob writes her once on the root she lost. Her flagged
     * classical reset is lost on the air (every copy, custody's included), and she writes him twice, unflagged, under it.
     * Bob reads those follow-ups read-only (F4) and, his session post-quantum and confirmed and the remnant newer than it,
     * makes his own v4 reset owed, uncounted, and sends it; Alice adopts it over her pending classical reset by kind, and
     * the asks and re-seals each side runs bring both ways back.
     *
     * The lab clock moves a minute before Alice's reset, so Bob's reset is past qerd's decline minute (Alice answered his
     * init on the wall clock); its gates run on the lab clock ([LabLimits.downgradeOnLabClock]).
     *
     * Oracle: Bob reads Alice's follow-ups; exactly one v4 reset from Bob (distinct frame ids); `pqDowngradeRefused` never
     * moves; Bob's DM reaches Alice with the clock a minute on, far inside his 6 h floor; the pair converges on Bob's new
     * post-quantum root, ✓✓ included.
     */
    @Test
    fun aRemnantNewerThanTheRootMakesOneResetOwedBobInitiator() = runBlocking { owedResetOnARemnant(Opening.BOB_DM) }

    /** [aRemnantNewerThanTheRootMakesOneResetOwedBobInitiator] with Bob the responder of the root Alice lost. */
    @Test
    fun aRemnantNewerThanTheRootMakesOneResetOwedBobResponder() = runBlocking { owedResetOnARemnant(Opening.ALICE_DM) }

    private suspend fun owedResetOnARemnant(opening: Opening) {
        val pair = wipedPair(opening)
        val (alice, bob) = pair.alice to pair.bob
        val refused = bob.metrics.keys().pqDowngradeRefused
        assertTrue(bob.sendDm(alice, BOBS_DM))
        lab.clock.advance(MINUTE_MS + PQ_SLACK_MS)
        val since = lab.clock.now()

        sendLostResetAndFollowUps(pair, FOLLOW_UPS)
        assertTrue(
            "bob never sent the reset the remnant owes: ${bob.rowLine(alice)}\n${lab.report(listOf(alice, bob))}",
            lab.tryAwait(1) { pair.bobsResets.size },
        )
        assertTrue(
            "bob's dm never reached alice: ${alice.rowLine(bob)} / ${bob.rowLine(alice)}",
            lab.tryAwait(1) { alice.count(bob, BOBS_DM) },
        )
        assertTrue("well inside bob's 6 h floor", lab.clock.now() - since < RESET_FLOOR_MS)

        pair.forgetDropped()
        lab.assertConverged(listOf(alice, bob), atLeast = 2 + 1 + FOLLOW_UPS.size, conversation = dmThreadOf(alice, bob))
        assertEquals("exactly one v4 reset from bob: ${pair.bobsResets}", 1, pair.bobsResets.size)
        assertEquals("the remnant read is never a refusal", refused, bob.metrics.keys().pqDowngradeRefused)
        assertTrue("bob's new root", bob.rootIsPq(alice) && bob.ratchetRow(alice)?.weAreInitiator == true)
    }

    /**
     * Revision 30, the flagged reset alone: Bob initiated the pair's confirmed post-quantum root, and Alice lost her state
     * and her pin of him ([wipedPair]). Her flagged classical reset reaches him, and she writes nothing after it, so there
     * is no follow-up for F4 to read. Bob refuses it (counted): his own init is confirmed, so it no longer settles the
     * refusal (revision 11's gate holds only while unconfirmed), and the live-evidence check passes it. Past qerd's
     * minute, his v4 reset goes at once; Alice adopts it over her own pending classical reset by kind.
     *
     * Oracle: one refusal counted; exactly one v4 reset from Bob; Bob's DM, sealed on the root Alice lost, reaches her; the
     * pair converges on Bob's new root.
     */
    @Test
    fun aLoneFlaggedResetOverAConfirmedRootDrawsOneReset() = runBlocking { loneFlaggedReset(insideQerdsMinute = false) }

    /**
     * [aLoneFlaggedResetOverAConfirmedRootDrawsOneReset] inside qerd's minute: Alice's reset reaches Bob under a minute
     * after she answered his init (both on the wall clock), so his reset is declined ("the peer adopted our init under a
     * minute ago") and stays owed. The 60 s tick before the decline's backoff ends sends nothing; past it, the tick's retry
     * runs the gates again and seals it.
     *
     * Oracle: no reset from Bob at the refusal nor at the early tick; exactly one after the minute; then as above.
     */
    @Test
    fun aLoneFlaggedResetDeclinedInsideQerdsMinuteIsRetriedByTheTick() = runBlocking { loneFlaggedReset(insideQerdsMinute = true) }

    private suspend fun loneFlaggedReset(insideQerdsMinute: Boolean) {
        val pair = wipedPair(Opening.BOB_DM, loseAlicesResets = false)
        val (alice, bob) = pair.alice to pair.bob
        assertTrue(bob.sendDm(alice, BOBS_DM))
        if (!insideQerdsMinute) lab.clock.advance(MINUTE_MS + PQ_SLACK_MS)
        val refused = bob.metrics.keys().pqDowngradeRefused

        assertEquals("alice's classical reset went", null, alice.resetSession(bob))
        lab.await(1) { (bob.metrics.keys().pqDowngradeRefused - refused).toInt() }
        // The count moves inside the refusal's handling: Bob finishes it (its reset gates) before the case reads them.
        withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
        if (insideQerdsMinute) {
            assertEquals("declined inside qerd's minute: ${bob.rowLine(alice)}", emptySet<String>(), pair.bobsResets.toSet())
            // qerd's decline moves no counter: the entry still owed is what names it (`pqDowngradeResetDeclined` counts the
            // group-only budget's declines alone).
            assertTrue("the declined reset is still owed:\n${downgradeLines()}", bob.owesDowngradeReset(alice))
            bob.reoffer() // the tick: the decline's backoff has not run out
            assertEquals("the tick inside the backoff sends nothing", emptySet<String>(), pair.bobsResets.toSet())
            lab.clock.advance(PqOwedResets.FIRST_RETRY_MS + PQ_SLACK_MS)
            bob.reoffer()
        }
        assertTrue(
            "bob never sealed his reset: ${bob.rowLine(alice)}\n${lab.report(listOf(alice, bob))}",
            lab.tryAwait(1) { pair.bobsResets.size },
        )
        assertTrue(
            "bob's dm never reached alice: ${alice.rowLine(bob)} / ${bob.rowLine(alice)}",
            lab.tryAwait(1) { alice.count(bob, BOBS_DM) },
        )

        lab.assertConverged(listOf(alice, bob), atLeast = 3, conversation = dmThreadOf(alice, bob))
        assertEquals("exactly one v4 reset from bob: ${pair.bobsResets}", 1, pair.bobsResets.size)
        assertEquals("one refusal, counted once", refused + 1, bob.metrics.keys().pqDowngradeRefused)
        assertTrue("bob's new root", bob.rootIsPq(alice) && bob.ratchetRow(alice)?.weAreInitiator == true)
    }

    /**
     * Revision 29, the owed reset inside our 6 h floor: Bob opened the pair's root with a reset of his own (v4, on demand),
     * which starts his 6 h undecryptable floor. Alice then loses her state ([wipedPair]), her flagged reset is lost, and
     * her follow-up reaches Bob inside the floor: the reset the remnant owes is deferred to the floor's end, not dropped.
     * A 60 s tick a minute short of that end sends nothing; the tick past it retries the owed reset, re-runs the remnant's
     * gate, and sends it.
     *
     * Oracle: Bob reads the follow-up; no reset from him inside the floor, tick included; exactly one past it; the pair
     * converges on Bob's new root.
     */
    @Test
    fun aRemnantInsideOurSixHourFloorIsRetriedByTheTickPastIt() =
        runBlocking {
            val pair = wipedPair(Opening.BOB_RESET)
            val (alice, bob) = pair.alice to pair.bob
            val floorEnds = checkNotNull(bob.ratchetRow(alice)).lastUnreadableResetAt + RESET_FLOOR_MS
            assertTrue(bob.sendDm(alice, BOBS_DM))

            sendLostResetAndFollowUps(pair, FOLLOW_UPS.take(1))
            // The row lands before its remnant's owed-reset step runs: Bob finishes the frame before the case reads it.
            withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
            assertEquals("owed inside the floor: ${bob.rowLine(alice)}", emptySet<String>(), pair.bobsResets.toSet())
            lab.clock.advance(floorEnds - lab.clock.now() - MINUTE_MS)
            bob.reoffer()
            assertEquals("the tick a minute short of the floor's end sends nothing", emptySet<String>(), pair.bobsResets.toSet())
            lab.clock.advance(MINUTE_MS + PQ_SLACK_MS)
            bob.reoffer()
            assertTrue(
                "the tick past the floor never sent the owed reset: ${bob.rowLine(alice)}\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) { pair.bobsResets.size },
            )
            assertTrue(
                "bob's dm never reached alice: ${alice.rowLine(bob)} / ${bob.rowLine(alice)}",
                lab.tryAwait(1) { alice.count(bob, BOBS_DM) },
            )

            pair.forgetDropped()
            lab.assertConverged(listOf(alice, bob), atLeast = 3, conversation = dmThreadOf(alice, bob))
            assertEquals("exactly one v4 reset from bob: ${pair.bobsResets}", 1, pair.bobsResets.size)
        }

    /**
     * Revision 30's crossing: Alice is not ready toward Bob (his `pqkeys` never reach her), Bob holds her locked, and they
     * hold no session. With both pipes held, Bob opens with a v4 init and then Alice forces a classical reset, stamped after
     * his init. Bob's reaches Alice first: she adopts it over her own pending classical reset by kind and answers (her
     * tick, the reset's ask). Her answers reach Bob ahead of her reset, so he confirms first; the crossing reset then lands
     * on his confirmed init, which no longer settles it (revision 30), and is newer than it and within the skew: a counted
     * refusal, live evidence, and the one v4 reset the contract accepts as the crossing's cost. It is declined inside qerd's
     * minute and goes on the tick past it ([tickThroughDeclines]), or a step later when a forced retry at a pin of Alice's
     * keys declined it again meanwhile; never only at the 6 h floor's end. Then the clock runs past the 6 h floor and the
     * tick runs again, and nothing more goes.
     *
     * The replacement floor is shortened to [SHORT_FLOOR_MS] on both nodes: it runs on the wall clock, and Alice re-opens a
     * reset of Bob's she floored by her own poll ([LabNode.reopenFlooredResets]), after the seal and again after the 6 h tick.
     *
     * Oracle: Bob counts the refusal; his reset is sealed on a decline tick (a quarter of an hour at most), never only past
     * 6 h; exactly one reset from Bob over the run; the pair converges on a root of Bob's.
     */
    @Test
    fun aClassicalResetStampedAfterOurV4InitLandingAfterItConfirmsBuysAtMostOneReset() = runBlocking { crossingReset(resetFirst = false) }

    /**
     * [aClassicalResetStampedAfterOurV4InitLandingAfterItConfirmsBuysAtMostOneReset] with Alice's reset stamped **before**
     * Bob's init: on his confirmed init it is a stale init, which changes nothing — the lock's refusal sits past the
     * engine's staleness check (revision 1) — so it is dropped uncounted and buys nothing.
     *
     * Oracle: no refusal counted, no reset from Bob over the run, and the pair converges on Bob's root.
     */
    @Test
    fun aClassicalResetStampedBeforeOurV4InitLandingAfterItConfirmsIsStale() = runBlocking { crossingReset(resetFirst = true) }

    private suspend fun crossingReset(resetFirst: Boolean) {
        val limits = PQ_LAB_CLOCK.copy(resetFloorMs = SHORT_FLOOR_MS)
        val alice = lab.pqNode("alice", limits = limits)
        val bob = lab.pqNode("bob", limits = limits)
        val bobsResets = ConcurrentHashMap.newKeySet<String>()
        val bobToAlice = { w: WireEnvelope ->
            if (w.isResetFrom(bob, Init.PQ)) w.envelopeId()?.let(bobsResets::add)
            w.isPqKeys()
        }
        lab.link(alice, bob) { bob.transport.lossy(alice.transport, bobToAlice) }
        lab.awaitAcquainted(alice, bob)
        lab.befriend(alice, bob)
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        assertEquals("no session yet", null, bob.ratchetRow(alice))

        alice.transport.hold(bob.transport)
        bob.transport.hold(alice.transport)
        if (resetFirst) assertEquals("alice's classical reset went", null, alice.resetSession(bob))
        assertTrue(bob.sendDm(alice, "bob opens"))
        if (!resetFirst) assertEquals("alice's classical reset went", null, alice.resetSession(bob))
        val reset = checkNotNull(alice.transport.held(bob.transport).firstOrNull { it.isResetFrom(alice, Init.CLASSICAL) })
        val opener = checkNotNull(bob.transport.held(alice.transport).firstOrNull { it.initKind() == Init.PQ })
        val stamps = listOf(reset, opener).map { checkNotNull(it.header()?.init).at }
        assertEquals("alice's reset stamped ${if (resetFirst) "before" else "after"} bob's init", resetFirst, stamps[0] < stamps[1])
        val refused = bob.metrics.keys().pqDowngradeRefused

        bob.transport.release(alice.transport)
        lab.await(1) { alice.count(bob, "bob opens") }
        // At least one answer of Alice's under Bob's root parks behind her reset (her tick, the reset's ask).
        lab.await(1) { minOf(1, alice.transport.held(bob.transport).count { it.isDmFrom(alice) && it.initKind() != Init.CLASSICAL }) }
        alice.transport.release(bob.transport) { batch -> batch.sortedBy { if (it.isResetFrom(alice, Init.CLASSICAL)) 1 else 0 } }
        withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
        if (resetFirst) {
            assertEquals("a stale reset counts nothing", refused, bob.metrics.keys().pqDowngradeRefused)
        } else {
            lab.await(1) { (bob.metrics.keys().pqDowngradeRefused - refused).toInt() }
        }

        if (resetFirst) {
            // Past qerd's minute: nothing is owed, so the tick has nothing to retry.
            lab.clock.advance(MINUTE_MS + PQ_SLACK_MS)
            bob.reoffer()
        } else {
            val tick = tickThroughDeclines(alice, bob, bobsResets)
            // A forced retry at a pin of Alice's keys (`afterPqPin`, launched) that lands inside qerd's minute declines once
            // more and doubles the backoff, so the minute's tick may find the frame not due; past the next step it goes.
            if (tick > 1) System.err.println("MESHLAB-NOTE crossing reset sealed on decline tick $tick\n${downgradeLines()}")
        }
        // Bob's reset, if any, is adopted only once Alice's replacement floor (wall clock) lets her re-open it.
        awaitOneRootReopening(alice, bob)
        // Past the 6 h floor too: whatever is still owed would go now.
        lab.clock.advance(RESET_FLOOR_MS + PQ_SLACK_MS)
        bob.reoffer()
        awaitOneRootReopening(alice, bob)
        withContext(Dispatchers.Default) { listOf(alice, bob).forEach { it.transport.awaitInboundDrained() } }

        lab.assertConverged(listOf(alice, bob), atLeast = 1, conversation = dmThreadOf(alice, bob))
        assertEquals("one reset from bob over the run, none for a stale one: $bobsResets", if (resetFirst) 0 else 1, bobsResets.size)
        assertTrue("bob's root", bob.rootIsPq(alice) && bob.ratchetRow(alice)?.weAreInitiator == true)
    }

    /**
     * Ticks [bob] past each step of the decline backoff ([PqOwedResets.declineRetryAt]: 60 s, then doubling) until [resets]
     * holds his reset, and returns the tick that sealed it (1: past qerd's minute). At most [DECLINE_TICKS] steps, a quarter
     * of an hour in all, far short of the 6 h floor: a reset only the floor's end lets out fails here, named with the
     * downgrade lines. Each tick runs the retry inline ([LabNode.reoffer]); the short wait after it covers a concurrent run
     * that held the frame's turn and sealed it.
     */
    private suspend fun tickThroughDeclines(
        alice: LabNode,
        bob: LabNode,
        resets: Set<String>,
    ): Int {
        for (tick in 1..DECLINE_TICKS) {
            lab.clock.advance(PqOwedResets.declineRetryAt(0L, tick) + PQ_SLACK_MS)
            bob.reoffer()
            if (lab.tryAwait(1, TICK_SEAL_WAIT_MS) { resets.size }) return tick
        }
        fail(
            "bob's owed reset never went within $DECLINE_TICKS decline steps: ${bob.rowLine(alice)} / ${alice.rowLine(bob)}, " +
                "owed=${bob.owesDowngradeReset(alice)}\n${downgradeLines()}\n${lab.report(listOf(alice, bob))}",
        )
        error("unreachable")
    }

    /** The downgrade lines every node logged so far (the gates, their declines, the resets requested), for a failure. */
    private fun downgradeLines(): String =
        ShadowLog
            .getLogs()
            .filter { it.tag == "MeshManager" }
            .map { it.msg }
            .filter { m -> DOWNGRADE_MARKS.any { it in m } }
            .joinToString("\n") { "    $it" }

    /**
     * Revision 28's replay (the stage 3 security review's shape): Carl, a plain relay linked to Bob alone, re-serves Alice's
     * genuine classical frames — her follow-ups and the flagged reset the air lost — at every stage: while Bob's owed reset
     * is still parked on its way to Alice, after Alice has adopted it, after Bob restarts (his in-memory once-per-ephemeral
     * and once-per-6 h marks gone), and 6 h after that. Each re-serve lands past Bob's seen window, so his router hands it
     * on. Alice's reset was sealed ten minutes before her follow-ups, past the skew.
     *
     * What holds each: a follow-up Bob already read is re-acked by the exists-gate, never opened again; the lost reset meets
     * Bob's own unconfirmed v4 init while it is parked (settled), is a settled frame after it, and after the restart is
     * pre-era evidence against Bob's new root (settled, though counted again). A third follow-up, lost toward Bob on the
     * air, reaches him first through Carl after the restart: read read-only (the race remnant by kind), and its remnant
     * older than Bob's new root, so it owes nothing.
     *
     * The accepted cost (ADR 2026-11.d97g; the contract's revision 30): an old signed frame re-served past the 48 h
     * stranded tail after a restart reads as live evidence again and can buy one reset per 6 h. This case stays under
     * 48 h, so after the restart it asserts that bound, never zero.
     *
     * Oracle: one reset from Bob before his restart, none between Alice adopting it and the restart, and at most one in any
     * 6 h of lab clock after it; the withheld follow-up is read; the pair converges.
     */
    @Test
    fun reServedFollowUpsAndALostResetBuyNoSecondReset() =
        runBlocking {
            val pair = wipedPair(Opening.BOB_DM)
            val (alice, bob) = pair.alice to pair.bob
            val carl = lab.node("carl", board = false)
            lab.link(carl, bob)
            lab.awaitAcquainted(carl, bob)
            val resetsAt = ConcurrentHashMap<String, Long>()
            pair.onBobsReset = { id -> resetsAt.putIfAbsent(id, lab.clock.now()) }

            assertEquals("alice's classical reset went", null, alice.resetSession(bob))
            lab.await(1) { pair.dropped.size }
            lab.clock.advance(PAST_SKEW_MS) // past qerd's minute, the skew and Bob's seen window
            bob.transport.hold(alice.transport)
            sendLostResetAndFollowUps(pair, FOLLOW_UPS, resetFirst = false)
            lab.await(1) { bob.transport.held(alice.transport).count { it.isResetFrom(bob, Init.PQ) } }
            // A third follow-up, named by its id once sent: parked, then lost at the release, it and every later copy of it
            // toward Bob, until Carl brings it.
            alice.transport.hold(bob.transport)
            assertTrue(alice.sendDm(bob, WITHHELD))
            val withheldId = alice.ownMessageId(alice.dmWith(bob), WITHHELD)
            pair.withheld += withheldId
            alice.transport.release(bob.transport) { held -> held.filterNot { it.idIs(withheldId) } }

            // While Bob's reset is parked on its way.
            reServe(carl, bob, pair, withheld = false)
            assertEquals("no second reset while the first is on its way: $resetsAt", 1, resetsAt.size)

            bob.transport.release(alice.transport)
            awaitOneRootReopening(alice, bob)
            reServe(carl, bob, pair, withheld = false)
            bob.reoffer()
            assertEquals("none after alice adopted it: $resetsAt", 1, resetsAt.size)
            assertEquals("the withheld follow-up never reached bob", 0, bob.count(alice, WITHHELD))
            val restartedAt = lab.clock.now()

            // Carl first, alone: the withheld follow-up reaches Bob through him only, and Alice's custody (which holds it)
            // agrees with Bob's once it has.
            bob.restart()
            lab.link(carl, bob)
            lab.awaitAcquainted(carl, bob)
            reServe(carl, bob, pair, withheld = true)
            assertTrue("bob never read the withheld follow-up", lab.tryAwait(1) { bob.count(alice, WITHHELD) })
            lab.link(alice, bob) {
                bob.transport.lossy(alice.transport, pair.bobToAlice)
                alice.transport.lossy(bob.transport, pair.aliceToBob)
            }
            // Not Carl: what he flooded himself crossed his pipe to Bob, whose memo keeps Bob's serve of it from crossing
            // back, so Carl's store never agrees, and nothing here reads it.
            lab.awaitAcquainted(alice, bob)
            bob.reoffer()
            lab.clock.advance(RESET_FLOOR_MS + PQ_SLACK_MS)
            reServe(carl, bob, pair, withheld = true)
            bob.reoffer()
            withContext(Dispatchers.Default) { listOf(alice, bob).forEach { it.transport.awaitInboundDrained() } }

            val after = resetsAt.values.filter { it >= restartedAt }.sorted()
            assertTrue("two resets inside 6 h after the restart: $after", after.zipWithNext().all { (x, y) -> y - x >= RESET_FLOOR_MS })
            lab.unlink(carl, bob)
            lab.assertConverged(listOf(alice, bob), atLeast = 2 + FOLLOW_UPS.size + 1, conversation = dmThreadOf(alice, bob))
        }

    /**
     * Carl floods Alice's captured classical frames to Bob past Bob's seen window, the [withheld] follow-up among them only
     * when asked, and Bob finishes each.
     */
    private suspend fun reServe(
        carl: LabNode,
        bob: LabNode,
        pair: WipedPair,
        withheld: Boolean,
    ) {
        // lab-lint: allow clock-jump-over-48h — ten minutes a re-serve, two of them and the ten-minute skew jump before
        // Bob's restart: half an hour of lab clock in all, far under the sweep's 48 h.
        lab.clock.advance(SeenSet.DEFAULT_TTL_MS + PQ_SLACK_MS)
        val frames =
            pair.captured
                .filterKeys { withheld || it !in pair.withheld }
                .values
                .toList()
        assertTrue("nothing of alice's was captured", frames.isNotEmpty())
        frames.forEach { carl.flood(it) }
        withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
    }

    /**
     * Revision 33's strand case, which revision 32's root tag broke: the owed reset outlives a root that moved to the peer's
     * own older v4 reset, delivered late. Alice and Bob are locked to each other on a confirmed post-quantum root Bob opened
     * with a reset of his own, so his 6 h floor runs. Apart from Bob, Alice seals a v4 reset, H, which only Carol, a plain
     * carrier, takes into custody. Then Alice wipes ([restoreFromBackupBeforePinning]) and, still apart, seals a classical
     * reset, R, and two unflagged follow-ups. Linked to Bob again, her custody serves them: R is lost on the air, and
     * Bob reads the follow-ups read-only (F4), so his own v4 reset is owed, deferred to his floor's end. Then Carol links to
     * Bob with H held on her pipe, and H is released: Bob adopts it, so his root moves to H, which Alice can no longer
     * read. Bob writes on it. Under revision 32 the owed entry settled there by its tag and Bob's direction stayed dark;
     * under revision 33's clock rule R is still newer than H's root (H's own stamp, Bob its responder), so the tick past
     * Bob's floor seals his v4 reset, Alice adopts it over R by kind, and Bob's DMs reach her.
     *
     * Oracle: Bob reads both follow-ups; no reset from Bob while his floor runs, before H or after it; exactly one v4 reset
     * from Bob over the run, sealed on the tick past the floor while his root is H's; `pqDowngradeRefused` never moves;
     * Bob's DM on the root Alice lost and his DM on H both reach Alice with neither node restarted after her wipe; the pair
     * converges on Bob's new root, ✓✓ included.
     */
    @Test
    fun aV4ResetFromBeforeTheWipeDeliveredLateKeepsTheRemnantsResetOwed() =
        runBlocking {
            val late = sealHThenWipe()
            val (alice, bob) = late.pair.alice to late.pair.bob
            assertTrue(bob.sendDm(alice, BOBS_DM))
            deliverHLate(late)
            assertTrue(bob.sendDm(alice, BOBS_DM_ON_H))
            lab.unlink(late.carol, bob)
            withContext(Dispatchers.Default) { listOf(alice, bob).forEach { it.transport.awaitInboundDrained() } }
            assertEquals("owed inside bob's floor, after h: ${bob.rowLine(alice)}", emptySet<String>(), late.pair.bobsResets.toSet())

            lab.clock.advance(late.floorEnds - lab.clock.now() + PQ_SLACK_MS)
            bob.reoffer()
            assertTrue(
                "the tick past bob's floor never sent the reset the remnant owes over h's root: ${bob.rowLine(alice)}\n" +
                    lab.report(listOf(alice, bob)),
                lab.tryAwait(1) { late.pair.bobsResets.size },
            )
            for (text in listOf(BOBS_DM, BOBS_DM_ON_H)) {
                assertTrue(
                    "\"$text\" never reached alice: ${alice.rowLine(bob)} / ${bob.rowLine(alice)}",
                    lab.tryAwait(1) { alice.count(bob, text) },
                )
            }

            lab.assertConverged(listOf(alice, bob), atLeast = 2 + 2 + FOLLOW_UPS.size, conversation = dmThreadOf(alice, bob))
            assertEquals("exactly one v4 reset from bob: ${late.pair.bobsResets}", 1, late.pair.bobsResets.size)
            assertEquals("the remnant read is never a refusal", late.refused, bob.metrics.keys().pqDowngradeRefused)
            assertTrue("bob's new root", bob.rootIsPq(alice) && bob.ratchetRow(alice)?.weAreInitiator == true)
        }

    /**
     * [aV4ResetFromBeforeTheWipeDeliveredLateKeepsTheRemnantsResetOwed]'s cast once Alice has wiped: [pair] (Alice and Bob,
     * re-linked through [WipedPair]'s pipes), [carol] holding H ([h]) in custody and linked to nobody, the end of Bob's 6 h
     * floor ([floorEnds]), and Bob's `pqDowngradeRefused` before R's follow-ups reached him ([refused]).
     */
    private class LateReset(
        val pair: WipedPair,
        val carol: LabNode,
        val h: String,
        val floorEnds: Long,
        val refused: Long,
    )

    /**
     * The setup up to H's late delivery: Bob opens the pair's root with a reset of his own (his floor runs), Alice seals H
     * with Bob apart (Carol alone takes it), wipes, and seals R and two follow-ups apart; linked to Bob again, her custody
     * serves them, R is lost on the air, and Bob reads the follow-ups read-only, which owes his reset inside his floor.
     */
    private suspend fun sealHThenWipe(): LateReset {
        val alice = lab.pqNode("alice", limits = PQ_LAB_CLOCK)
        val bob = lab.pqNode("bob", limits = PQ_LAB_CLOCK)
        val carol = lab.node("carol", board = false)
        lab.linkAll(alice to bob, alice to carol, carol to bob)
        lab.awaitAcquainted(alice, bob, carol)
        lab.befriend(alice, bob)
        lab.awaitPinned(alice, bob, bob.publishedVersion())
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        val openingReset = openRoot(alice, bob, Opening.BOB_RESET)
        lab.awaitOneRoot(alice, bob)
        lab.awaitTickedBothWays(alice, bob)
        val floorEnds = checkNotNull(bob.ratchetRow(alice)).lastUnreadableResetAt + RESET_FLOOR_MS

        // H: Alice's v4 reset, sealed with Bob apart, held by Carol alone. A minute on, so Alice's own floor (from R, below)
        // outlasts Bob's, and her heuristic never answers Bob's frames on H with a classical reset of its own.
        lab.unlink(alice, bob)
        lab.unlink(carol, bob)
        lab.clock.advance(MINUTE_MS + PQ_SLACK_MS)
        val beforeH = alice.custodyIdsTo(bob)
        assertEquals("alice's v4 reset went", null, alice.resetSession(bob))
        val h = (alice.custodyIdsTo(bob) - beforeH).single()
        lab.await(1) { if (h in carol.custodyIds()) 1 else 0 }

        alice.restoreFromBackupBeforePinning(bob)
        // Bob's opening reset is a ctl with no row in Alice's restored thread: re-served, it would re-establish the root she
        // lost ([wipedPair]). Gone from every custody, as past its day; hers went with the restore.
        listOf(bob, carol).forEach { n -> n.forgetCustody { it in openingReset } }

        // R and its follow-ups, sealed with Alice apart, so her custody serves them at the link-up.
        assertEquals("alice's classical reset went", null, alice.resetSession(bob))
        FOLLOW_UPS.forEach { assertTrue(alice.sendDm(bob, it)) }
        val pair = WipedPair(alice, bob, loseResets = true)
        val refused = bob.metrics.keys().pqDowngradeRefused
        lab.link(alice, bob) {
            bob.transport.lossy(alice.transport, pair.bobToAlice)
            alice.transport.lossy(bob.transport, pair.aliceToBob)
        }
        for (text in FOLLOW_UPS) {
            assertTrue(
                "bob never read \"$text\" read-only: ${bob.rowLine(alice)}\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) { bob.count(alice, text) },
            )
        }
        lab.await(1) { pair.dropped.size }
        pair.forgetDropped()
        lab.awaitAcquainted(alice, bob)
        assertEquals("not ready toward bob", null, alice.pqKeysOf(bob.nodeId))
        assertEquals("owed inside bob's floor, before h: ${bob.rowLine(alice)}", emptySet<String>(), pair.bobsResets.toSet())
        return LateReset(pair, carol, h, floorEnds, refused)
    }

    /**
     * H, held on Carol's pipe to Bob once she links to him (Bob has read the follow-ups by then), then released: Bob adopts
     * it as its responder. Returns once Bob holds H's root and has handled what Carol delivered.
     */
    private suspend fun deliverHLate(late: LateReset) {
        val (alice, bob, carol) = Triple(late.pair.alice, late.pair.bob, late.carol)
        lab.link(carol, bob) { carol.transport.hold(bob.transport) }
        lab.await(1) { carol.transport.held(bob.transport).count { it.idIs(late.h) } }
        val held = carol.transport.held(bob.transport).first { it.idIs(late.h) }
        assertTrue("h is alice's v4 reset", held.isResetFrom(alice, Init.PQ))
        val hAt = checkNotNull(held.header()?.init).at
        carol.transport.release(bob.transport)
        assertTrue(
            "bob never adopted h: ${bob.rowLine(alice)}",
            lab.tryAwait(1) { if (bob.answersRootStampedAt(alice, hAt)) 1 else 0 },
        )
        withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
    }

    /** Whether this node holds a post-quantum root with [peer] as its responder, the peer's init stamped [at]. */
    private suspend fun LabNode.answersRootStampedAt(
        peer: LabNode,
        at: Long,
    ): Boolean {
        val row = ratchetRow(peer) ?: return false
        return row.rootIsPq && !row.weAreInitiator && row.establishedAt == at
    }

    /**
     * A locked peer blocked after the post-quantum session: Bob blocks Alice once their root stands, and then Alice loses
     * her state ([wipedPair]) and writes him a classical follow-up under her lost reset. The block list drops it before
     * any open: never delivered, never read as F4's remnant (the read is the lock's, and a blocked peer is out of the keep
     * set), so no reset is owed — not at once, not on a tick past qerd's minute or the 6 h floor.
     *
     * Oracle: no row of Alice's follow-up on Bob; no reset frame from Bob toward her and no reset stamped; Bob and Carol,
     * the honest pair, converge.
     */
    @Test
    fun aBlockedLockedPeersFollowUpIsNeitherReadNorOwedAReset() =
        runBlocking {
            val pair = wipedPair(Opening.BOB_DM, blockFirst = true)
            val (alice, bob) = pair.alice to pair.bob
            val carol = lab.pqNode("carol")
            lab.link(carol, bob)
            lab.awaitAcquainted(carol, bob)
            lab.befriend(carol, bob)
            val resetAt = bob.ratchetRow(alice)?.lastResetSentAt

            sendLostResetAndFollowUps(pair, FOLLOW_UPS.take(1), awaitRead = false)
            withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
            for (wait in listOf(MINUTE_MS, RESET_FLOOR_MS)) {
                lab.clock.advance(wait + PQ_SLACK_MS)
                bob.reoffer()
            }
            withContext(Dispatchers.Default) { listOf(alice, bob).forEach { it.transport.awaitInboundDrained() } }

            assertEquals("a blocked peer's follow-up is never delivered", 0, bob.count(alice, FOLLOW_UPS.first()))
            assertEquals("no reset frame to a blocked peer", emptySet<String>(), pair.bobsResets.toSet())
            assertEquals("no reset stamped toward her", resetAt, bob.ratchetRow(alice)?.lastResetSentAt)
            assertTrue(carol.sendDm(bob, "carol writes bob"))
            lab.assertConverged(listOf(bob, carol), atLeast = 1, conversation = dmThreadOf(bob, carol))
        }

    /**
     * Alice's flagged classical reset (lost toward Bob by [wipedPair]'s pipe unless the pair keeps her resets) and then
     * [texts] as DMs, unflagged follow-ups under it; with [awaitRead], waits for Bob to read each. With [resetFirst] false
     * the reset has already gone.
     */
    private suspend fun sendLostResetAndFollowUps(
        pair: WipedPair,
        texts: List<String>,
        resetFirst: Boolean = true,
        awaitRead: Boolean = true,
    ) {
        val (alice, bob) = pair.alice to pair.bob
        if (resetFirst) {
            assertEquals("alice's classical reset went", null, alice.resetSession(bob))
            lab.await(1) { pair.dropped.size }
        }
        texts.forEach { assertTrue(alice.sendDm(bob, it)) }
        if (!awaitRead) return
        for (text in texts) {
            assertTrue(
                "bob never read \"$text\" read-only: ${bob.rowLine(alice)}\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1) { bob.count(alice, text) },
            )
        }
    }

    /** Waits for [a] and [b] to meet on one post-quantum root, re-opening any reset [a]'s floor held as it goes. */
    private suspend fun awaitOneRootReopening(
        a: LabNode,
        b: LabNode,
    ) {
        val ok =
            lab.tryAwait(1) {
                a.reopenFlooredResets()
                val ra = a.ratchetRow(b)
                val rb = b.ratchetRow(a)
                val one =
                    ra != null && rb != null && ra.rootIsPq && rb.rootIsPq && ra.confirmed && rb.confirmed &&
                        RatchetCrypto.rootTag(ra.root) == RatchetCrypto.rootTag(rb.root)
                if (one) 1 else 0
            }
        assertTrue("${a.name} and ${b.name} never met on one post-quantum root: ${a.rowLine(b)} / ${b.rowLine(a)}", ok)
    }

    /** Who opened [wipedPair]'s root: Bob or Alice with a DM, or Bob with a reset of his own (which starts his 6 h floor). */
    private enum class Opening { BOB_DM, ALICE_DM, BOB_RESET }

    /**
     * A pair that lost one side's state: Alice and Bob, contacts on one confirmed post-quantum root that [opening] made,
     * every ✓✓ landed; with [blockFirst], Bob then blocks Alice. Then Alice restores from a backup older than her pin of Bob
     * ([restoreFromBackupBeforePinning]) and they re-link. On the re-link Bob's `pqkeys` are lost toward Alice, so she
     * stays not ready, and Alice's are lost toward Bob, so he keeps the frame he pinned before her restore and no pin of
     * his runs during a case ([WipedPair]); with [loseAlicesResets] every flagged DM of Alice's is lost toward Bob, by
     * content, so custody's re-serves are lost too ([WipedPair.dropped] names them). Every node's downgrade gates run on the
     * lab clock.
     */
    private suspend fun wipedPair(
        opening: Opening,
        loseAlicesResets: Boolean = true,
        blockFirst: Boolean = false,
    ): WipedPair {
        val alice = lab.pqNode("alice", limits = PQ_LAB_CLOCK)
        val bob = lab.pqNode("bob", limits = PQ_LAB_CLOCK)
        lab.link(alice, bob)
        lab.awaitAcquainted(alice, bob)
        lab.befriend(alice, bob)
        lab.awaitPinned(alice, bob, bob.publishedVersion())
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        val openingReset = openRoot(alice, bob, opening)
        lab.awaitOneRoot(alice, bob)
        assertEquals("bob's role", opening != Opening.ALICE_DM, bob.ratchetRow(alice)?.weAreInitiator)
        lab.awaitTickedBothWays(alice, bob)
        if (blockFirst) {
            bob.block(alice)
            lab.await(1) { if (bob.manager.pqKeepSet().keeps(alice.nodeId)) 0 else 1 }
        }

        if (openingReset.isNotEmpty()) {
            // Bob's opening reset is a ctl, with no row in Alice's restored thread to dedupe it against: re-served from his
            // custody after the restore, it would re-establish the root she lost, and she would write on that rather than
            // under a reset of her own. Gone from custody here, as past its day; her own copy goes with her restore.
            lab.unlink(alice, bob)
            bob.forgetCustody { it in openingReset }
        }
        val heldBeforeRestore = bob.pqKeysOf(alice.nodeId)?.version
        alice.restoreFromBackupBeforePinning(bob)
        val pair = WipedPair(alice, bob, loseAlicesResets)
        lab.link(alice, bob) {
            bob.transport.lossy(alice.transport, pair.bobToAlice)
            alice.transport.lossy(bob.transport, pair.aliceToBob)
        }
        if (blockFirst) {
            // Bob takes no custody of a blocked sender's frames, so the stores never agree: the link-up pass is the wait.
            withContext(Dispatchers.Default) { listOf(alice, bob).forEach { it.transport.awaitNeighborsHandled() } }
        } else {
            lab.awaitAcquainted(alice, bob)
        }
        assertFalse("alice holds no pin of bob", alice.pqPinned(bob.nodeId))
        assertEquals("and is not ready toward him", null, alice.pqKeysOf(bob.nodeId))
        assertTrue("bob holds alice's key pinned", bob.pqPinned(alice.nodeId))
        assertEquals("and her pqkeys from before the restore, never re-pinned", heldBeforeRestore, bob.pqKeysOf(alice.nodeId)?.version)
        assertEquals("bob keeps alice unless he blocked her", !blockFirst, bob.manager.pqKeepSet().keeps(alice.nodeId))
        assertEquals("alice's ratchet came back empty", null, alice.ratchetRow(bob))
        assertEquals("nothing flagged of alice's went with the restore", emptySet<String>(), pair.flaggedSent.toSet())
        return pair
    }

    /**
     * Opens Alice and Bob's post-quantum root as [opening] says and has the other side answer: a DM each way. Returns the
     * ids of the reset Bob opened with, if he did (in his custody).
     */
    private suspend fun openRoot(
        alice: LabNode,
        bob: LabNode,
        opening: Opening,
    ): Set<String> {
        val openingReset = HashSet<String>()
        when (opening) {
            Opening.BOB_DM -> {
                assertTrue(bob.sendDm(alice, "bob opens"))
                lab.await(1) { alice.count(bob, "bob opens") }
            }

            Opening.ALICE_DM -> {
                assertTrue(alice.sendDm(bob, "alice opens"))
                lab.await(1) { bob.count(alice, "alice opens") }
            }

            Opening.BOB_RESET -> {
                val before = bob.custodyIdsTo(alice)
                assertEquals("bob's reset went", null, bob.resetSession(alice))
                openingReset += bob.custodyIdsTo(alice) - before
                lab.await(1) { if (alice.ratchetRow(bob) != null) 1 else 0 }
            }
        }
        val answerer = if (opening == Opening.ALICE_DM) bob else alice
        val opener = if (answerer === bob) alice else bob
        assertTrue(answerer.sendDm(opener, "the root answers"))
        lab.await(1) { opener.count(answerer, "the root answers") }
        if (opening == Opening.BOB_RESET) {
            assertTrue(bob.sendDm(alice, "bob opens"))
            lab.await(1) { alice.count(bob, "bob opens") }
        }
        return openingReset
    }

    /**
     * [wipedPair]'s two sides and their pipes' predicates: Bob's v4 resets toward Alice by frame id ([bobsResets], each
     * handed to [onBobsReset] too), his `pqkeys` lost; with [loseResets], every flagged DM of Alice's toward Bob lost and
     * named ([dropped]). Every classical DM of Alice's toward Bob, lost or not, is kept by id in [captured], for a relay to
     * re-serve.
     *
     * Alice's `pqkeys` are lost toward Bob too, her flood and her answers to his asks: her restore mints a new KEM prekey
     * and floods it at the link-up, which no acquaintance wait covers, and Bob's pin of it launches `afterPqPin`, whose
     * forced retry of the owed reset ([InboundPipeline.retryOwedDowngrades]) can hold the owed frame's turn while a tick
     * the case makes runs, reading the clock from before the case's jump (chaos seed 1032: the tick past the 6 h floor
     * found the frame in flight and sent nothing; on a phone the next 60 s tick would). Bob seals to the KEM prekey of
     * hers he pinned before the restore, which she still holds.
     */
    private inner class WipedPair(
        val alice: LabNode,
        val bob: LabNode,
        loseResets: Boolean,
    ) {
        val bobsResets: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val dropped: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val captured = ConcurrentHashMap<String, WireEnvelope>()

        /** Every flagged DM of Alice's toward Bob, lost or not. */
        val flaggedSent: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /** Ids of Alice's frames lost toward Bob, every copy of each (a case names them once sent). */
        val withheld: MutableSet<String> = ConcurrentHashMap.newKeySet()

        @Volatile
        var onBobsReset: (String) -> Unit = {}

        val bobToAlice = { w: WireEnvelope ->
            if (w.isResetFrom(bob, Init.PQ)) {
                w.envelopeId()?.let {
                    bobsResets += it
                    onBobsReset(it)
                }
            }
            w.isPqKeys()
        }
        val aliceToBob = { w: WireEnvelope ->
            val id = w.envelopeId()
            val classical = w.isDmFrom(alice) && w.initKind() == Init.CLASSICAL
            val flagged = w.isFlaggedFrom(alice)
            if (id != null) {
                if (classical) captured.putIfAbsent(id, w)
                if (flagged) flaggedSent += id
                if (loseResets && flagged) dropped += id
            }
            (loseResets && flagged) || id in withheld || w.isPqKeysFrom(alice)
        }

        /** Drops what was lost toward Bob from Alice's custody too: lost for good, so the custody leg can agree. */
        suspend fun forgetDropped() = alice.forgetCustody { it in dropped }
    }

    /** [node]'s ask for [peer]'s `pqkeys` past the grace (its first sight, the grace, the ask), until [node] pins them. */
    private suspend fun becomeReadyToward(
        node: LabNode,
        peer: LabNode,
    ) {
        node.reoffer()
        lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
        node.reoffer()
        lab.awaitPinned(node, peer, peer.publishedVersion())
    }

    private companion object {
        const val MINUTE_MS = 60_000L
        const val HOUR_MS = 60 * MINUTE_MS
        const val DAY_MS = 24 * HOUR_MS

        /** Our own 6 h undecryptable floor ([RatchetSessions.RESET_MIN_INTERVAL_MS]). */
        const val RESET_FLOOR_MS = RatchetSessions.RESET_MIN_INTERVAL_MS

        /** The decline steps [tickThroughDeclines] ticks through (60 s doubling: a quarter of an hour in all). */
        const val DECLINE_TICKS = 4

        /** How long after a tick a concurrent run may still seal the reset it held the turn for. */
        const val TICK_SEAL_WAIT_MS = 2_000L

        /** What [downgradeLines] keeps of the manager's log. */
        val DOWNGRADE_MARKS = listOf("downgrade gate", "post-quantum reset", "ratchet session reset", "refused a", "remnant")

        /** The replacement floor, shortened: it runs on the wall clock, which a lab jump never moves. */
        const val SHORT_FLOOR_MS = 1_000L

        /** Twice the skew and a second: past qerd's minute, the skew and the seen window ([SeenSet.DEFAULT_TTL_MS]). */
        const val PAST_SKEW_MS = 2 * Protocol.MAX_FUTURE_SKEW_MS + PQ_SLACK_MS

        /** Bob's DM on the root Alice lost. */
        const val BOBS_DM = "bob after the wipe"

        /** Bob's DM on the root of Alice's own v4 reset from before her wipe, which she cannot read. */
        const val BOBS_DM_ON_H = "bob on alice's old reset"

        /** A third follow-up, lost toward Bob on the air until a relay brings it. */
        const val WITHHELD = "alice's withheld follow-up"

        /** Alice's unflagged follow-ups under her lost reset. */
        val FOLLOW_UPS = listOf("alice's first follow-up", "alice's second follow-up")

        /** Bob writes every five hours for 25 h, then stops; Alice pins at 30 h: past a day of writing, under the 48 h bound. */
        const val WRITE_STEP_MS = 5 * HOUR_MS
        const val WRITE_SPAN_MS = 25 * HOUR_MS
        const val PIN_AT_MS = 30 * HOUR_MS
    }
}

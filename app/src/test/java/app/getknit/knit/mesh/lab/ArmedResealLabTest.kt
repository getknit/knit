package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.PqAskPlanner
import app.getknit.knit.mesh.ResealRuns
import app.getknit.knit.mesh.ResendQuota
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.coroutines.CoroutineName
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
import org.robolectric.shadows.ShadowLog
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The session-set contract §6, revision 167: a phone can lose its sessions with nothing to mark the loss. These cases make
 * that loss synthetically ([forgetSessionsWith]): the ratchet rows go, identity, pins and contacts stay, and nothing marks
 * it (§6's unmarked loss), so the phone's next DM starts a plain session the contact adds live beside the old one. A real
 * Android lost database key deletes pins and contacts too and marks a state loss (revisions 176 and 183): that is
 * `LostDatabaseKeyLabTest`'s and `LostDatabaseKeyOrderLabTest`'s. A DM the contact wrote under the old session while the
 * phone was away is then read only by the run the live add arms a minute on.
 *
 * Each case has the pair quiet for 49 h first (the acceptance's quiet, revision 170), so no older frame of the contact's is
 * still carried: three unreadable ones would make the phone declare by FSR §7's count, which re-seals the DM by a loss's run
 * and hides the strand (the trace of revision 170: Alice declared on the contact's ✓✓s from before the loss). With the new
 * session's id the smaller, the contact's sends move to it, and its one fresh DM then goes unread without the arm.
 *
 * With the id the larger, the contact's sends stay on the old session: its ✓✓ for the phone's DM and its other frames under it
 * bring the phone's count to three, which declares and re-seals the DM by a loss's run, with or without the arm. Those cases
 * are the acceptance's order all the same, and pin that the arm costs that heal nothing.
 *
 * A classical pair is the third shape: no `pqkeys` crossed while it talked, so neither is in the set. Once they cross, the
 * contact's next DM carries its v4 start, which reaches the phone first, so the contact sees only its own start confirmed,
 * whatever the ids, and its DM from before the loss is the phone's one unreadable frame.
 *
 * The id order is the roots' to draw, so a pair that draws the other order is set aside and a fresh pair tries again.
 * The same loss over the relay alone, both orders, is `RelayUnmarkedLossLabTest`'s.
 *
 * Revision 171 (§6 and §8) adds a case on the run itself, on real batches ([app.getknit.knit.mesh.ResealRuns]) and the real
 * core: a seal inside a re-seal run is an input, and the run its step fires waits for no pass. Only a run's first batch seals
 * while the run holds the peer on Android (each later batch goes at a later pass, from `sealHeldBatches`), so the case drives
 * the step into the first batch: the link's loss hook sees each copy on the run's own coroutine, lets the step's request in
 * at the first copy and moves the calendar past its due time, and the batch's next seal (the second copy's, barring another
 * seal of Alice's toward the contact in that moment) fires it while the run holds the peer.
 *
 * A restore toward a contact newer than the backup, the other Android case, doesn't reach this state in the lab: the restored
 * phone holds no pin of the contact, its first seal toward it is a classical init, and the contact's lock refuses it and
 * declares, which re-seals the DM anyway.
 */
@RunWith(RobolectricTestRunner::class)
class ArmedResealLabTest {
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

    /** Oracle: the phone writes first after its unmarked loss, its new id the smaller; the contact's fresh DM reaches it. */
    @Test
    fun aPhoneWritingFirstWithTheSmallerIdGetsThePeersFreshDm() = writingFirst(NewIdOrder.SMALLER, aliceStarted = true)

    /** As above, its new id the larger (healed by FSR §7's count on Android's engine, with or without the arm). */
    @Test
    fun aPhoneWritingFirstWithTheLargerIdGetsThePeersFreshDm() = writingFirst(NewIdOrder.LARGER, aliceStarted = true)

    /** As above, the smaller id, the contact having started the pair. */
    @Test
    fun aPhoneWritingFirstWithTheSmallerIdGetsTheFreshDmOfAPeerThatStarted() = writingFirst(NewIdOrder.SMALLER, aliceStarted = false)

    /** As above, the larger id, the contact having started the pair. */
    @Test
    fun aPhoneWritingFirstWithTheLargerIdGetsTheFreshDmOfAPeerThatStarted() = writingFirst(NewIdOrder.LARGER, aliceStarted = false)

    /**
     * Oracle: a pair whose root is classical (both builds post-quantum, no `pqkeys` crossing while they talk, the phone
     * having started it) has the contact's fresh DM, written under that root, reach the phone within five minutes of the
     * link, though the contact's own v4 start reaches the phone first and only the contact sees a start of its own confirmed.
     */
    @Test
    fun aClassicalPairWhoseContactsStartArrivesFirstGetsThePeersFreshDm() = runBlocking { classicalPair(aliceStarted = true) }

    /** As above, the contact having started the pair. */
    @Test
    fun aClassicalPairWhoseContactsStartArrivesFirstGetsTheFreshDmOfAPeerThatStarted() = runBlocking { classicalPair(aliceStarted = false) }

    /**
     * Oracle (revision 171, §6 and §8): a run is underway toward the contact with more than one batch owed. A deferred loss's
     * run that falls due at a seal inside the run's first batch, and at a later run an armed run that does, each runs once
     * as soon as the run underway ends, in the same pass and so before the next one. The loss's run flushes the seeds and
     * stamps its own minute; the armed run stamps none and flushes because it has a DM to seal. Each run's copies are the
     * newest batch, admitted by the quota hold, and the batch after it stays owed. Then the pair converges.
     */
    @Test
    fun runsFallenDueAtASealInsideTheFirstBatchFollowTheRunUnderwayInTheSamePass() = runBlocking { followOns() }

    private fun writingFirst(
        order: NewIdOrder,
        aliceStarted: Boolean,
    ) = runBlocking {
        val draws = ArrayList<String>()
        repeat(ATTEMPTS) { attempt ->
            draws += overTheRadio(order, aliceStarted, attempt) ?: return@runBlocking
        }
        fail("no pair in $ATTEMPTS drew a new session id ${order.name.lowercase()} than the old one: ${draws.joinToString("; ")}")
    }

    /**
     * One pair over the radio: it talks (whoever [aliceStarted] says began), goes quiet 49 h, Bob writes one fresh DM, and
     * Alice loses her ratchet rows with no mark and writes first, her init unflagged. Then the link, and five minutes. Null
     * once the pair ran; when her new id fell the other way than [order], the draw (her new session against Bob's LIVE ones
     * before the loss), and the pair is retired.
     *
     * The order is read by identity already: her one `ours` session, read off her own set before any link, so no frame of
     * Bob's can have moved it (the relay case's "Bob's new LIVE session" misread a declaration Bob heard first).
     */
    private suspend fun overTheRadio(
        order: NewIdOrder,
        aliceStarted: Boolean,
        attempt: Int,
    ): String? {
        val alice = lab.pqNode("alice$attempt").apply { setDisplayName("Alice") }
        val bob = lab.pqNode("bob$attempt").apply { setDisplayName("Bob") }
        lab.meetAndPin(alice, bob)
        val (first, second) = if (aliceStarted) alice to bob else bob to alice
        assertTrue(first.sendDm(second, "open"))
        lab.await(1) { second.count(first, "open") }
        assertTrue(second.sendDm(first, "reply"))
        lab.await(1) { first.count(second, "reply") }
        lab.awaitTickedBothWays(alice, bob)
        lab.unlink(alice, bob)
        val old = bob.liveSessionsWith(alice)

        // lab-lint: allow clock-jump-over-48h — the acceptance's quiet is the subject: no frame of Bob's from before it is carried
        lab.clock.advance(QUIET_MS)
        assertTrue(bob.sendDm(alice, FRESH))
        lab.clock.advance(MINUTE_MS)
        alice.restart { forgetSessionsWith(bob) }
        assertNull("alice holds no set record", alice.sessionSetWith(bob))
        assertTrue(alice.sendDm(bob, "first"))
        val ours =
            alice
                .sessionSetWith(bob)
                ?.set
                ?.sessions
                .orEmpty()
                .filter { it.ours }
                .map { it.id }
        assertEquals("alice started one session: ${alice.sessionSetWith(bob)?.set}", 1, ours.size)
        assertNull("nothing marks the loss", alice.sessionSetWith(bob)?.set?.declared)
        if ((ours.single() < old.min()) != (order == NewIdOrder.SMALLER)) {
            lab.retire(alice)
            lab.retire(bob)
            return "attempt $attempt: alice's new ${ours.single()} against bob's LIVE before the loss $old"
        }

        lab.link(alice, bob)
        // lab-lint: allow dropped-await-result — each minute's wait is one leg of the horizon, its result the oracle's below
        val read =
            lab.readWithin(
                alice,
                bob,
                HORIZON_MINUTES,
            ) { lab.tryAwait(1, timeoutMs = PER_MINUTE_WAIT_MS) { alice.count(bob, FRESH) } }
        assertTrue(
            "alice never read bob's fresh DM within $HORIZON_MINUTES minutes of the link: hers " +
                "${alice.decrypted(alice.dmWith(bob)).map { it.second }}, bob's set ${bob.sessionSetWith(alice)?.set}, " +
                "alice's ${alice.sessionSetWith(bob)?.set}",
            read,
        )
        assertTrue(bob.sendDm(alice, "welcome back"))
        assertTrue(alice.sendDm(bob, "thanks"))
        lab.assertConverged(listOf(alice, bob), atLeast = 6, conversation = dmThreadOf(alice, bob))
        return null
    }

    /**
     * The classical pair: Alice loses her state and doesn't write, Bob writes. Every `pqkeys` frame is lost on air while they
     * talk (whoever [aliceStarted] says began), so the root is classical and neither is in the set. They go quiet 49 h, Bob
     * writes one fresh DM under the classical root, and a minute later Alice loses her ratchet rows with no mark. Then the
     * link, with nothing lost: the `pqkeys` cross, and Bob writes next, so his v4 start (his §7 row migrating, §10) reaches
     * Alice first. Alice sends only what her engine answers. She opens his start, so his fresh DM is the only frame of his
     * she can't read: no count of three, nobody declares, and only the run his confirmed start arms re-seals it.
     */
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    private suspend fun classicalPair(aliceStarted: Boolean) {
        val alice = lab.pqNode("alice").apply { setDisplayName("Alice") }
        val bob = lab.pqNode("bob").apply { setDisplayName("Bob") }
        lab.link(alice, bob) {
            alice.transport.lossy(bob.transport) { it.isPqKeys() }
            bob.transport.lossy(alice.transport) { it.isPqKeys() }
        }
        lab.awaitAcquainted(alice, bob)
        lab.befriend(alice, bob)
        val (first, second) = if (aliceStarted) alice to bob else bob to alice
        assertTrue(first.sendDm(second, "open"))
        lab.await(1) { second.count(first, "open") }
        assertTrue(second.sendDm(first, "reply"))
        lab.await(1) { first.count(second, "reply") }
        lab.awaitTickedBothWays(alice, bob)
        assertTrue(
            "a classical root: ${alice.rowLine(bob)} / ${bob.rowLine(alice)}",
            alice.ratchetRow(bob) != null && bob.ratchetRow(alice) != null && !alice.rootIsPq(bob) && !bob.rootIsPq(alice),
        )
        assertNull("bob isn't in the set", bob.sessionSetWith(alice))
        assertNull("alice isn't in the set", alice.sessionSetWith(bob))
        lab.unlink(alice, bob)

        // lab-lint: allow clock-jump-over-48h — the acceptance's quiet is the subject: no frame of Bob's from before it is carried
        lab.clock.advance(QUIET_MS)
        assertTrue(bob.sendDm(alice, FRESH))
        lab.clock.advance(MINUTE_MS)
        alice.restart { forgetSessionsWith(bob) }
        assertNull("alice holds no row: ${alice.rowLine(bob)}", alice.ratchetRow(bob))

        // The link comes back with nothing lost on it.
        lab.link(alice, bob) {
            alice.transport.lossy(bob.transport)
            bob.transport.lossy(alice.transport)
        }
        val linkedAt = lab.clock.now()
        // Each asks for the other's keys once its want's grace is past (PqAskPlanner.GRACE_MS), and that minute counts
        // against the five.
        alice.reoffer()
        bob.reoffer()
        lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
        alice.reoffer()
        bob.reoffer()
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        lab.awaitPinned(alice, bob, bob.publishedVersion())
        assertTrue(bob.sendDm(alice, "next"))
        lab.await(1) { alice.count(bob, "next") }
        val bobs = bob.sessionSetWith(alice)?.set
        assertTrue("bob started his v4 session: $bobs", bobs?.sessions.orEmpty().any { it.ours })
        assertNull("nothing marks the loss", alice.sessionSetWith(bob)?.set?.declared)

        val left = HORIZON_MINUTES - ((lab.clock.now() - linkedAt + MINUTE_MS - 1) / MINUTE_MS).toInt()
        // lab-lint: allow dropped-await-result — each minute's wait is one leg of the horizon, its result the oracle's below
        val read = lab.readWithin(alice, bob, left) { lab.tryAwait(1, timeoutMs = PER_MINUTE_WAIT_MS) { alice.count(bob, FRESH) } }
        assertTrue(
            "alice never read bob's fresh DM within $HORIZON_MINUTES minutes of the link: hers " +
                "${alice.decrypted(alice.dmWith(bob)).map { it.second }}, bob's set ${bob.sessionSetWith(alice)?.set}, " +
                "alice's ${alice.sessionSetWith(bob)?.set}",
            read,
        )
        assertTrue(bob.sendDm(alice, "welcome back"))
        assertTrue(alice.sendDm(bob, "thanks"))
        lab.assertConverged(listOf(alice, bob), atLeast = 6, conversation = dmThreadOf(alice, bob))
    }

    /**
     * One run underway on Alice, the test's own pass driving it ([UNDERWAY]), as the link's loss hook ([copyHook]) sees its
     * copies on the run's coroutine. [atFirstCopy] runs at the first, while the run holds the peer: it lets in the input whose
     * step makes the request and moves the calendar past its due time. [firedBy] is read at the second, once that copy's seal
     * has stepped: it shows the request fell due by then, while the run held the peer, not which seal stepped it (the
     * second copy's, or another seal of Alice's toward Bob after the calendar moved). At the batch's last copy the hook waits
     * until a run was refused off [UNDERWAY] (the seal effects' collector, [LabNode.onRatchetSection]), so the old code's
     * missing follow-on is red whatever the collector's pace.
     */
    private class Underway(
        val since: Long,
        // Where the log stood when the pass was set up: a failure prints what came after.
        val logFrom: Int = ShadowLog.getLogs().size,
        val atFirstCopy: suspend Underway.() -> Unit,
        val firedBy: suspend Underway.() -> Boolean,
    ) {
        // Each distinct copy's id, in order: the run underway's batch, then the follow-on's.
        val copies = CopyOnWriteArrayList<String>()
        val seen: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val problems = CopyOnWriteArrayList<String>()
        val refused = AtomicBoolean(false)

        @Volatile var fired = false

        @Volatile var stamp: Long? = null

        @Volatile var generation = 0L
    }

    /**
     * The revision 171 order. Alice writes [OWED] DMs to Bob while they are apart; on the link every copy of them is lost
     * ([copyHook]), so no ✓✓ comes back, no batch after a run's first is released, and each run seals the same newest batch.
     * Then a deferred loss's run falls due inside a run's first batch ([aDeferredLossRunInsideTheFirstBatch]), then an armed
     * run does ([anArmedRunInsideTheFirstBatch]), and once the link carries everything the pair heals and converges.
     */
    private suspend fun followOns() {
        val alice = lab.pqNode("alice", limits = ONE_PASS).apply { setDisplayName("Alice") }
        val bob = lab.pqNode("bob", limits = ONE_PASS).apply { setDisplayName("Bob") }
        lab.meetAndPin(alice, bob)
        assertTrue(alice.sendDm(bob, "open"))
        lab.await(1) { bob.count(alice, "open") }
        assertTrue(bob.sendDm(alice, "reply"))
        lab.await(1) { alice.count(bob, "reply") }
        lab.awaitTickedBothWays(alice, bob)
        assertTrue("in the set", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)
        lab.unlink(alice, bob)

        repeat(OWED) { assertTrue(alice.sendDm(bob, "$AWAY$it")) }
        val unacked = alice.messages.unackedDmsTo(bob.nodeId, alice.nodeId, Long.MIN_VALUE).filter { it.body.startsWith(AWAY) }
        assertEquals("alice owes bob every DM she wrote apart", OWED, unacked.size)
        // What each run seals: its first batch, the newest. The rest is the next batch, which only a ✓✓ releases.
        val newest = unacked.sortedByDescending { it.sentAt }.take(ResealRuns.BATCH).mapTo(HashSet()) { it.id }
        val pair = Scene(alice, bob, newest)
        pair.hook = copyHook(alice, unacked.mapTo(HashSet()) { it.id }) { pair.underway }
        lab.link(alice, bob) { alice.transport.lossy(bob.transport, pair.hook) }
        lab.awaitPinned(alice, bob, bob.publishedVersion())

        aDeferredLossRunInsideTheFirstBatch(pair)
        anArmedRunInsideTheFirstBatch(pair)

        // Everything goes through again, and the pair heals what Bob lost.
        alice.transport.lossy(bob.transport)
        alice.transport.release(bob.transport)
        lab.unlink(alice, bob)
        lab.link(alice, bob)
        val healedAt =
            (1..HEAL_ROUNDS).firstOrNull {
                lab.clock.advance(HEAL_STEP_MS)
                alice.tick()
                bob.tick()
                // lab-lint: allow dropped-await-result — each round's wait is one leg of the heal, its result the oracle's below
                lab.tryAwait(OWED, timeoutMs = PER_MINUTE_WAIT_MS) { bob.decrypted(bob.dmWith(alice)).count { it.second.startsWith(AWAY) } }
            }
        assertTrue(
            "bob never read alice's DMs from while they were apart: ${bob.decrypted(bob.dmWith(alice)).map { it.second }}",
            healedAt != null,
        )
        // How many heal rounds the pair needed, for the chaos report's reader (round 1 is the first pass past the link).
        System.err.println("MESHLAB-HEAL-ROUNDS $healedAt")
        assertTrue(bob.sendDm(alice, "welcome back"))
        assertTrue(alice.sendDm(bob, "thanks"))
        lab.assertConverged(listOf(alice, bob), atLeast = OWED + 5, conversation = dmThreadOf(alice, bob))
    }

    /** The revision 171 case's pair, the newest batch Alice owes Bob, and the run underway the link's hook reports to. */
    private class Scene(
        val alice: LabNode,
        val bob: LabNode,
        val newest: Set<String>,
    ) {
        lateinit var hook: (WireEnvelope) -> Boolean

        @Volatile var underway: Underway? = null
    }

    /**
     * 1. Bob declares twice: the first loss's run goes at once and stamps the minute, the second's is deferred to its end. Bob
     * declares a third time with his side of the link held. Past the minute, Alice's pass runs the deferred run; at its first
     * copy the third declaration is let in and deferred in turn, the calendar moves past its minute, and it falls due by the
     * second copy's seal, while the run holds the peer. Its run follows with its own flush and its own stamp.
     */
    private suspend fun aDeferredLossRunInsideTheFirstBatch(pair: Scene) {
        val (alice, bob) = pair.alice to pair.bob
        lossRunAtOnce(alice, bob)
        deferredLoss(alice, bob)
        bob.transport.hold(alice.transport)
        assertNull("bob's third declaration went out", bob.resetSession(alice))
        val third = bob.newestDeclarationTo(alice)
        assertTrue(
            "bob's third declaration is held",
            lab.tryAwait(1) { if (bob.transport.held(alice.transport).any { it.isFlaggedFrom(bob) }) 1 else 0 },
        )
        lab.clock.advance(MINUTE_MS + PQ_SLACK_MS)
        assertTrue("the second loss's run is still deferred: ${alice.sessionSetWith(bob)?.set}", alice.lossRunDeferred(bob))
        val run =
            Underway(
                since = lab.clock.now(),
                atFirstCopy = {
                    noteRunUnderway(alice, bob)
                    // lab-lint: allow release-then-hold — the next hold of this pipe is on a fresh link after Bob's restart
                    bob.transport.release(alice.transport)
                    val deferred =
                        lab.tryAwait(1) {
                            val set = alice.sessionSetWith(bob)?.set
                            if (set?.session(third) != null && set.resealDeferred) 1 else 0
                        }
                    if (!deferred) {
                        problems +=
                            "the third loss, heard while the run sealed, was never deferred: ${alice.sessionSetWith(bob)?.set}"
                    }
                    // Alice's answer to it is sealed before the calendar moves, so the batch's next seal is the one that steps.
                    answered(alice, bob)
                    pastTheDueTime(alice)
                },
                firedBy = {
                    val record = alice.sessionSetWith(bob)
                    record != null && record.resealGeneration > generation && record.set.resealDueAt == null &&
                        (record.set.resealAt ?: Long.MIN_VALUE) > checkNotNull(stamp)
                },
            )
        val runsBefore = runAPass(pair, run)
        // The failure text is built only on a failure: it reads the whole log and the lab report.
        if (run.stamp == null) fail("the pass sealed no copy of the run underway: ${whatHappened(pair, run, runsBefore)}")
        val after = checkNotNull(alice.sessionSetWith(bob))
        assertTrue(
            "the loss's run stamped its own minute, by the second copy's seal: ${after.set}",
            (after.set.resealAt ?: Long.MIN_VALUE) >= checkNotNull(run.stamp) + MINUTE_MS,
        )
        assertFollowedInTheSamePass("the third loss's run", pair, run, runsBefore)
    }

    /**
     * 2. Bob declares twice more (one run at once, one deferred), then loses his ratchet rows with nothing to mark it and
     * writes first, held. Alice's pass runs the deferred run; at its first copy Bob's plain start is let in and added live,
     * which arms a run a minute on; the calendar moves past it, and it falls due by the second copy's seal, while the run holds
     * the peer. Its run follows, stamps no minute, and flushes: it has a DM to seal.
     */
    private suspend fun anArmedRunInsideTheFirstBatch(pair: Scene) {
        val (alice, bob) = pair.alice to pair.bob
        lab.clock.advance(MINUTE_MS + PQ_SLACK_MS)
        lossRunAtOnce(alice, bob)
        deferredLoss(alice, bob)
        lab.unlink(alice, bob)
        // The unmarked loss: Bob's next DM starts a plain session, which Alice adds live.
        bob.restart { forgetSessionsWith(alice) }
        lab.link(alice, bob) {
            alice.transport.lossy(bob.transport, pair.hook)
            alice.transport.hold(bob.transport)
            bob.transport.hold(alice.transport)
        }
        alice.awaitLinksActedOn()
        assertTrue(bob.sendDm(alice, FIRST))
        val ours =
            bob
                .sessionSetWith(alice)
                ?.set
                ?.sessions
                .orEmpty()
                .filter { it.ours }
        val plain = checkNotNull(ours.singleOrNull()?.id) { "bob started no session: $ours" }
        val firstId = bob.ownMessageId(bob.dmWith(alice), FIRST)
        assertTrue(
            "bob's plain start is held",
            lab.tryAwait(1) { if (bob.transport.held(alice.transport).any { it.idIs(firstId) }) 1 else 0 },
        )
        lab.clock.advance(MINUTE_MS + PQ_SLACK_MS)
        assertTrue("the loss's run is still deferred: ${alice.sessionSetWith(bob)?.set}", alice.lossRunDeferred(bob))
        val run =
            Underway(
                since = lab.clock.now(),
                atFirstCopy = {
                    noteRunUnderway(alice, bob)
                    bob.transport.release(alice.transport)
                    val armed =
                        lab.tryAwait(1) {
                            val set = alice.sessionSetWith(bob)?.set
                            val live = set?.session(plain)?.state == SessionState.LIVE
                            if (live && set.resealDueAt != null && !set.resealDeferred) 1 else 0
                        }
                    if (!armed) problems += "bob's plain start, heard while the run sealed, armed no run: ${alice.sessionSetWith(bob)?.set}"
                    // What his frames drew from Alice (her answer, her ✓✓) is sealed before the calendar moves.
                    alice.transport.awaitInboundDrained()
                    pastTheDueTime(alice)
                },
                firedBy = {
                    val record = alice.sessionSetWith(bob)
                    record != null && record.resealGeneration > generation && record.set.resealDueAt == null &&
                        record.set.resealAt == stamp
                },
            )
        val runsBefore = runAPass(pair, run)
        // The failure text is built only on a failure: it reads the whole log and the lab report.
        if (run.stamp == null) fail("the pass sealed no copy of the run underway: ${whatHappened(pair, run, runsBefore)}")
        assertEquals("the armed run stamped no minute", run.stamp, checkNotNull(alice.sessionSetWith(bob)).set.resealAt)
        assertFollowedInTheSamePass("the armed run", pair, run, runsBefore)
    }

    /**
     * The loss hook on Alice's side of the link: every frame carrying one of her [owed] DMs is lost. A copy sealed since the
     * run [underway] began (its own stamp, never an original's) is handed to that run's bookkeeping first, on the run's own
     * coroutine, before the copy's frame would have gone.
     */
    private fun copyHook(
        alice: LabNode,
        owed: Set<String>,
        underway: () -> Underway?,
    ): (WireEnvelope) -> Boolean =
        { wire ->
            val env = WireCodec.decodeEnvelope(wire.signed)
            val copy = env != null && env.type == FrameType.CHAT && env.senderId == alice.nodeId && env.id in owed
            if (env != null && copy) underway()?.takeIf { env.sentAt >= it.since }?.let { onCopy(it, env.id, wire) }
            copy
        }

    // One copy of the run underway or its follow-on, by its signature: the first lets the input in, the second reads whether
    // its seal fired the run, and the batch's last waits for the refusal. Never thrown: what went wrong is a problem.
    private fun onCopy(
        run: Underway,
        id: String,
        wire: WireEnvelope,
    ) {
        if (!run.seen.add("$id/${wire.sig.contentHashCode()}")) return
        run.copies += id
        val step: (suspend () -> Unit)? =
            when (run.copies.size) {
                1 -> {
                    { run.atFirstCopy(run) }
                }

                2 -> {
                    { run.fired = run.firedBy(run) }
                }

                ResealRuns.BATCH -> {
                    { if (!lab.tryAwait(1) { if (run.refused.get()) 1 else 0 }) run.problems += "no run was refused off the run underway" }
                }

                else -> {
                    null
                }
            }
        // The hook is the run's own coroutine, waiting on the lab's awaits while the step's input lands, as a slow seal
        // would be.
        step?.let { runBlocking { runCatching { it() }.onFailure { e -> run.problems += "${e.javaClass.simpleName}: ${e.message}" } } }
    }

    /** At the run underway's first copy: its stamp and the generation it runs, for the second copy's read. */
    private suspend fun Underway.noteRunUnderway(
        alice: LabNode,
        bob: LabNode,
    ) {
        val record = checkNotNull(alice.sessionSetWith(bob)) { "alice left the set" }
        stamp = record.set.resealAt
        generation = record.resealGeneration
    }

    /**
     * Moves the calendar past the request's due time, the run underway still holding the peer, and from then on notes a run
     * refused off [UNDERWAY]: a critical section that answered null on another coroutine (the collector's begin, refused).
     * Residual: any other section that answers null off [UNDERWAY] in that window counts as the refusal too, since the
     * refusal itself leaves no trace to key on; the hook may then let the run end before the collector reaches the peer.
     */
    private fun Underway.pastTheDueTime(alice: LabNode) {
        lab.clock.advance(MINUTE_MS + PQ_SLACK_MS)
        alice.onRatchetSection = { result, context ->
            if (result == null && context[CoroutineName]?.name != UNDERWAY) refused.set(true)
        }
    }

    /** Alice's pass, the run it starts reported to the hook as [run] ([UNDERWAY] on its coroutine). Alice's runs toward Bob before it. */
    private suspend fun runAPass(
        pair: Scene,
        run: Underway,
    ): Int {
        val before = runsTo(pair.bob)
        pair.underway = run
        try {
            withContext(CoroutineName(UNDERWAY)) { pair.alice.tick() }
        } finally {
            pair.underway = null
            pair.alice.onRatchetSection = null
        }
        return before
    }

    /**
     * Revision 171's checks on one pass: the request [what] made inside the run underway's first batch ran once, as soon as
     * that run ended, in the same pass; nothing is left owed or due; no run skipped its seed flush; each run sealed the same
     * newest batch ([Scene.newest]) under the quota hold, which holds nothing back and stays within its bound, the batch after
     * it still owed.
     */
    private suspend fun assertFollowedInTheSamePass(
        what: String,
        pair: Scene,
        run: Underway,
        runsBefore: Int,
    ) {
        val (alice, bob) = pair.alice to pair.bob
        val newest = pair.newest
        if (run.problems.isNotEmpty()) fail("$what: ${run.problems}: ${whatHappened(pair, run, runsBefore)}")
        assertTrue("$what fell due by the second copy's seal, while the run held the peer", run.fired)
        assertEquals("$what followed the run underway in the same pass, once", runsBefore + 2, runsTo(bob))
        val record = checkNotNull(alice.sessionSetWith(bob))
        assertFalse("$what: nothing is left owed", record.resealOwed)
        assertNull("$what: nothing is left due", record.set.resealDueAt)
        assertEquals("$what: every run flushed the seeds (each had a DM to seal)", 0, unflushedTo(bob))
        assertEquals("$what: two batches sealed: ${run.copies.size} copies", 2 * ResealRuns.BATCH, run.copies.size)
        assertEquals("$what: the run underway sealed the newest batch", newest, run.copies.take(ResealRuns.BATCH).toSet())
        assertEquals("$what: so did its follow-on", newest, run.copies.drop(ResealRuns.BATCH).toSet())
        assertTrue(
            "$what: the quota hold held nothing back",
            alice.db
                .messageDao()
                .resendWaits()
                .isEmpty(),
        )
        val live = alice.messages.liveResentCopies(lab.clock.now()).size
        assertTrue("$what: $live live re-sent copies, over the quota hold's ${ResendQuota.LIMIT}", live <= ResendQuota.LIMIT)
    }

    /** For a failure: the pass's runs and copies, Alice's set, the set's log lines since the pass was set up, the lab report. */
    private suspend fun whatHappened(
        pair: Scene,
        run: Underway,
        runsBefore: Int,
    ): String {
        val lines =
            ShadowLog
                .getLogs()
                .drop(run.logFrom)
                .filter { "session set" in it.msg || "re-seal" in it.msg }
                .takeLast(LOG_LINES)
                .joinToString("\n") { "  ${it.tag}: ${it.msg}" }
        val record = pair.alice.sessionSetWith(pair.bob)
        return "runs ${runsTo(pair.bob) - runsBefore}, copies ${run.copies.size}, owed ${record?.resealOwed}, " +
            "alice's set ${record?.set}\n$lines\n${lab.report(listOf(pair.alice, pair.bob))}"
    }

    /** Bob declares, and Alice's run for that loss goes at once and ends; fails when it doesn't. */
    private suspend fun lossRunAtOnce(
        alice: LabNode,
        bob: LabNode,
    ) {
        val before = runsTo(bob)
        assertNull("bob's declaration went out", bob.resetSession(alice))
        assertTrue(
            "alice's run for bob's declaration never went at once: ${alice.sessionSetWith(bob)?.set}",
            lab.tryAwait(1) { if (runsTo(bob) > before && alice.sessionSetWith(bob)?.resealOwed == false) 1 else 0 },
        )
        answered(alice, bob)
    }

    /** Bob declares again inside the minute Alice's last loss run stamped: her run for it is deferred. */
    private suspend fun deferredLoss(
        alice: LabNode,
        bob: LabNode,
    ) {
        assertNull("bob's declaration went out", bob.resetSession(alice))
        val declared = bob.newestDeclarationTo(alice)
        assertTrue(
            "alice's run for bob's declaration inside the minute was never deferred: ${alice.sessionSetWith(bob)?.set}",
            lab.tryAwait(1) { if (alice.sessionSetWith(bob)?.set?.session(declared) != null && alice.lossRunDeferred(bob)) 1 else 0 },
        )
        answered(alice, bob)
    }

    /**
     * Waits until Alice's answer to Bob's declaration confirmed it on Bob's side, and both routers are done with what they
     * were handed. Then Alice has sealed everything the declaration drew from her (her answer, its step included), so no
     * later seal of hers but the run's own can step her set; and Bob's next declaration is a fresh one, never the
     * standing one sent again.
     */
    private suspend fun answered(
        alice: LabNode,
        bob: LabNode,
    ) {
        assertTrue(
            "alice's answer never confirmed bob's declaration: ${bob.sessionSetWith(alice)?.set}",
            lab.tryAwait(1) { if (bob.sessionSetWith(alice)?.set?.declared == null) 1 else 0 },
        )
        alice.transport.awaitInboundDrained()
        bob.transport.awaitInboundDrained()
    }

    /**
     * This node's newest declaration toward [peer]: its newest flagged start. Read off the sessions, never `declared`, which
     * the peer's answer may already have cleared by the time the reset returns.
     */
    private suspend fun LabNode.newestDeclarationTo(peer: LabNode): SessionId {
        val ours =
            sessionSetWith(peer)
                ?.set
                ?.sessions
                .orEmpty()
                .filter { it.ours && it.flagged }
        return checkNotNull(ours.maxByOrNull { it.addedAt }?.id) { "$name declared nothing: ${sessionSetWith(peer)?.set}" }
    }

    private suspend fun LabNode.lossRunDeferred(peer: LabNode): Boolean = sessionSetWith(peer)?.set?.resealDeferred == true

    /** How many re-seal runs this lab's nodes began toward [peer] (`InboundPipeline.runSetResealOnce`'s line). */
    private fun runsTo(peer: LabNode): Int = ShadowLog.getLogs().count { it.msg.startsWith("$RUN_LINE${peer.nodeId} ") }

    /** How many armed runs toward [peer] went without the seed flush, having no DM to seal. */
    private fun unflushedTo(peer: LabNode): Int = ShadowLog.getLogs().count { "$NO_FLUSH_LINE${peer.nodeId} $NO_FLUSH_TAIL" in it.msg }

    private companion object {
        const val FRESH = "while you were away"

        /** The revision 171 case's DMs from while the pair was apart: one batch and some, so a second is owed. */
        const val OWED = ResealRuns.BATCH + 10
        const val AWAY = "apart "
        const val FIRST = "after my unmarked loss"

        /** The coroutine name of the run underway: what the hook tells it from the seal effects' collector by. */
        const val UNDERWAY = "run underway"

        // InboundPipeline's lines for a run's start and for an armed run that skips the seed flush.
        const val RUN_LINE = "session set: re-sealing our unacked DMs to "
        const val NO_FLUSH_LINE = "session set: the armed re-seal to "
        const val NO_FLUSH_TAIL = "had no DM to seal"

        /** Post-quantum nodes whose periodic pass is a day apart: every pass in the revision 171 case is the test's own. */
        val ONE_PASS = PQ_LIMITS.copy(reofferIntervalMs = PQ_DAY_MS)

        /** Past a second pass's 11 min and a minute: each heal round's step. */
        const val HEAL_STEP_MS = 12 * 60_000L
        const val HEAL_ROUNDS = 8

        /** How many of the set's log lines a failure prints. */
        const val LOG_LINES = 120

        /** The radio cases' attempts: a pair holding two LIVE sessions draws "smaller" about one time in three. */
        const val ATTEMPTS = 24
        const val MINUTE_MS = 60_000L

        /** The acceptance's quiet: past custody's 24 h, the spool's 48 h and §7's 48 h age window. */
        const val QUIET_MS = 49L * 60 * 60_000L

        /** The acceptance's bound: the fresh DM within five minutes of the link (an armed run falls due a minute on). */
        const val HORIZON_MINUTES = 5

        /** Real time each lab minute's wait gets. */
        const val PER_MINUTE_WAIT_MS = 15_000L
    }
}

/** Which way the phone's new session id falls against the contact's send session. */
internal enum class NewIdOrder { SMALLER, LARGER }

/**
 * Up to [minutes] lab minutes, each a minute on and both nodes' pass at once (where an armed run falls due), each
 * minute's real-time wait [poll]'s. True once [poll] reads the DM.
 */
internal suspend fun MeshLab.readWithin(
    alice: LabNode,
    bob: LabNode,
    minutes: Int,
    poll: suspend () -> Boolean,
): Boolean =
    (0..minutes).any { minute ->
        if (minute > 0) {
            clock.advance(UNMARKED_MINUTE_MS)
            bob.tick()
            alice.tick()
        }
        poll()
    }

/** Links the pair, and waits until each accepts and pins the other. */
internal suspend fun MeshLab.meetAndPin(
    alice: LabNode,
    bob: LabNode,
) {
    link(alice, bob)
    awaitAcquainted(alice, bob)
    befriend(alice, bob)
    awaitPinnedAsking(bob, alice, alice.publishedVersion())
    awaitPinnedAsking(alice, bob, bob.publishedVersion())
}

/**
 * Waits until [node] holds [peer]'s `pqkeys` at [version]. The link's flood usually pins it; when that copy was dropped (it
 * can land before the sender's key, `NO_SENDER_KEY`), [node] asks for it past the grace, and again past each grace up to
 * [MEET_PIN_ASKS] times, as `LostDatabaseKeyLabTest`'s `acceptAndAwait` does. The pin is asserted after the last.
 */
internal suspend fun MeshLab.awaitPinnedAsking(
    node: LabNode,
    peer: LabNode,
    version: Long,
) {
    val pinned: suspend () -> Int = { if (node.pqKeysOf(peer.nodeId)?.version == version) 1 else 0 }
    // A short first wait: the flood usually pins at once, and a miss goes to the asks.
    if (tryAwait(1, timeoutMs = MEET_PIN_ASK_WAIT_MS, have = pinned)) return
    if (awaitWantOrPinned(node, peer, version)) return
    repeat(MEET_PIN_ASKS) {
        if (pinned() == 1) return
        node.reoffer()
        clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
        node.reoffer()
        // lab-lint: allow dropped-await-result — one ask's wait; the pin is asserted after the last
        tryAwait(1, timeoutMs = MEET_PIN_ASK_WAIT_MS, have = pinned)
    }
    assertTrue(
        "${node.name} never pinned ${peer.name}'s pqkeys at $version (holds ${node.pqKeysOf(peer.nodeId)}); " +
            "its asks ${node.pqAsksTo(peer)}; its neighbours ${node.transport.neighbors.value}\n${report(listOf(node, peer))}",
        tryAwait(1, have = pinned),
    )
}

/**
 * The synthetic unmarked loss (§6): every ratchet row this node held toward [peer] goes, and identity, pins and contacts
 * stay. Not an Android lost database key, which deletes those too and marks a state loss (revisions 176 and 183).
 */
internal suspend fun LabNode.forgetSessionsWith(peer: LabNode) {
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

/** The sessions this node holds LIVE toward [peer]. */
internal suspend fun LabNode.liveSessionsWith(peer: LabNode): List<SessionId> =
    sessionSetWith(peer)
        ?.set
        ?.sessions
        .orEmpty()
        .filter { it.state == SessionState.LIVE }
        .map { it.id }

/** One lab minute, the unmarked-loss cases' step. */
internal const val UNMARKED_MINUTE_MS = 60_000L

/**
 * [awaitWant], except that a pin landing first ends the wait too (the want goes once the keys are held, so a plain
 * [awaitWant] would fail a late flood's pin as "never wanted"). True when [node] holds [peer]'s `pqkeys` at [version].
 */
internal suspend fun MeshLab.awaitWantOrPinned(
    node: LabNode,
    peer: LabNode,
    version: Long,
): Boolean {
    val pinned: suspend () -> Boolean = { node.pqKeysOf(peer.nodeId)?.version == version }
    val seen = tryAwait(1) { if (pinned() || node.pqWantsNow().any { it.n == peer.nodeId && it.v == version }) 1 else 0 }
    if (pinned()) return true
    // The want seen above is the evidence: polling for it again could miss it, since a pin landing in between clears it.
    assertTrue(
        "${node.name} never wanted ${peer.name}'s pqkeys at $version: ${node.pqWantsNow()}; " +
            "holds ${node.pqKeysOf(peer.nodeId)}, keeps ${node.manager.pqKeepSet().keeps(peer.nodeId)}",
        seen,
    )
    return false
}

/** How many times [awaitPinnedAsking] asks again past the grace. */
private const val MEET_PIN_ASKS = 6

/** Real time each of [awaitPinnedAsking]'s asks gets. */
private const val MEET_PIN_ASK_WAIT_MS = 15_000L

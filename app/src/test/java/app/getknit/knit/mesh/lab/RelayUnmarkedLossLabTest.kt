package app.getknit.knit.mesh.lab

import app.getknit.knit.data.ratchet.SessionSetLocalEpochEntity
import app.getknit.knit.mesh.InboundPipeline
import app.getknit.knit.mesh.MeshManager
import app.getknit.knit.mesh.MeshRouter
import app.getknit.knit.mesh.ResetReseal
import app.getknit.knit.mesh.SeenSet
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.crypto.MessageContentV2
import app.getknit.knit.mesh.crypto.MessageCrypto
import app.getknit.knit.mesh.crypto.PublicKeyBundle
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.set.PeerSessions
import app.getknit.knit.mesh.crypto.ratchet.set.Session
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.spool.FakeSpool
import app.getknit.knit.mesh.spool.ScopeSync
import app.getknit.knit.mesh.spool.hex
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.After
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

/**
 * `ArmedResealLabTest`'s unmarked loss (the session-set contract §6, revision 167) over the relay alone: the phone loses its
 * sessions toward a contact with nothing to mark it, the contact writes while it is away, and the phone's plain init crosses
 * once by radio with the contact's DM kept off that link. The id order is pinned both ways, a fresh pair per attempt until
 * one draws it (the radio cases' technique):
 *
 * - the phone's new session id the smaller: the contact's sends move to it, nothing marks the loss, and the DM is read by the
 *   run the live add arms;
 * - the contact's old session id the smaller: §5 has the contact keep sealing under the old session, which the phone no
 *   longer holds, so the phone's set heuristic declares (§13's undeclared loss), and every chat of the contact's opens.
 */
@RunWith(RobolectricTestRunner::class)
class RelayUnmarkedLossLabTest {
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
     * Oracle: over the relay alone, the phone's init crossing once by radio with the contact's DM kept off that link, its new
     * session id the smaller of the contact's two: nothing marks the loss, and the DM the contact wrote while the phone was
     * away is read; then a fresh DM each way converges.
     */
    @Test
    fun overTheRelayALossNothingMarksStillLetsThePeersFreshDmBeRead() = runBlocking { relayAttempts(NewIdOrder.SMALLER) }

    /**
     * Oracle: as above, the contact's old session id the smaller. The contact keeps sealing under its old session (§5), which
     * the phone no longer holds, so the phone's set heuristic declares (§13's undeclared loss: "It can be slow"); then every
     * chat of the contact's, the DM from while the phone was away and those after it, opens at the phone (that DM by a
     * re-seal after the declaration), and the pair converges.
     */
    @Test
    fun overTheRelayWithTheOldSessionSmallerTheHeuristicDeclaresAndEveryChatOpens() = runBlocking { relayAttempts(NewIdOrder.LARGER) }

    /**
     * Oracle (the chaos case): the larger order's loss. Bob's ✓✓ for Alice's "back" goes under his old session, which Alice
     * lost, so she refuses it, and her set heuristic declares. The run is green once Alice holds Bob's ✓✓ for "back" filed
     * under her declared session, by whichever §4 route got there first: the re-answer to G2's fresh seal of "back" (§6,
     * revision 64; §4, revisions 65, 66 and 68), or the re-answer an exact copy of the original draws once Bob's answer
     * session is the declared one (§4, revision 69). The route is printed once per run (`Re-answer route: …`) so a sweep can
     * count them; premises 3 and 4 (G2's copy in the relay, Bob's fresh-seal test reached by it) hold on a G2 run. Then the
     * pair meets again and every chat opens at both, the clock moving.
     */
    @Test
    fun aDmReSealedOverTheRelayAfterTheDeclarationDrawsItsTickAgain() =
        runBlocking {
            relayAttempts(NewIdOrder.LARGER) { spool, alice, bob, drawn -> ReAnswerFlow(lab, spool, alice, bob, drawn).chaos() }
        }

    /**
     * Oracle (C1): as the chaos case, with the relay holding every copy of Alice's original "back" (a lab control on her
     * pushes, from her return to the relay), so no exact copy reaches Bob and §4's revision-69 route stays shut. G2's fresh
     * seal is pushed into the relay, reaches Bob's sealed-again test as FRESH (the aid's note), and the ✓✓ it draws reaches
     * Alice under the declared session. The held originals go only after that.
     */
    @Test
    fun withTheOriginalsHeldBackTheReSealedDmDrawsItsTick() =
        runBlocking {
            relayAttempts(
                NewIdOrder.LARGER,
                beforeBack = { spool, alice, _ -> spool.holdPushes(alice.name) },
            ) { spool, alice, bob, drawn ->
                val flow = ReAnswerFlow(lab, spool, alice, bob, drawn)
                flow.withPump { flow.releaseAllButOriginals() }.c1()
            }
        }

    /**
     * Oracle (the seen-copy queue; the session-set contract §4, "every route reaches the test"): as C1, with every copy of
     * "back" held at the relay. G2's first fresh seal of it reaches Bob from the relay inside his router's dedup window, so
     * it goes to the seen-copy worker's queue, and that queue is full: more than its bound of duplicate DM-form copies
     * wait ahead of it (a lab control holds the worker, a queue nobody drains standing in for his). Later copies stay held,
     * so that copy is the only one that can reach the test. It must still reach Bob's sealed-again test (the aid's FRESH
     * note), and the ✓✓ it draws must reach Alice.
     */
    @Test
    fun aReSealMetByAFullSeenCopyQueueStillReachesTheTest() =
        runBlocking {
            relayAttempts(
                NewIdOrder.LARGER,
                beforeBack = { spool, alice, _ -> spool.holdPushes(alice.name) },
            ) { spool, alice, bob, drawn ->
                val flow = ReAnswerFlow(lab, spool, alice, bob, drawn)
                flow.withPump { flow.releaseAllButCopies() }.fullQueue()
            }
        }

    /**
     * Oracle (the seen-copy queue's drain; §4): as the case above, and the queue stays full past Bob's dedup window (the
     * stand-in kept in place for the quiet minutes). The held copy is released by the queue's drain, never by a schedule,
     * so it is not pulled again while the queue stays full; once it drains, one pull per blob takes it to the test (a FRESH
     * note), the ✓✓ arrives, and the pair converges. (A retry met untested again, `ScopeSync`'s hold-again, is
     * `ScopeSyncTest`'s: with the drain gate, nothing here pulls the copy while the queue is full.)
     */
    @Test
    fun aReSealHeldWhileTheSeenCopyQueueStaysFullIsNotPulledAgainUntilItDrainsThenTested() =
        runBlocking {
            relayAttempts(
                NewIdOrder.LARGER,
                beforeBack = { spool, alice, _ -> spool.holdPushes(alice.name) },
            ) { spool, alice, bob, drawn ->
                val flow = ReAnswerFlow(lab, spool, alice, bob, drawn)
                flow.withPump { flow.releaseAllButCopies() }.fullQueue(retryFull = true)
            }
        }

    /**
     * Oracle (a stranger's flood; §4): a sender outside the session set floods unsigned DM-form duplicates of a seen id at
     * Bob. The router's hook gives none a queue slot (`notSet` rises, and no stranger's copy is in the queue), and G2's
     * re-seal, then from the relay, reaches the sealed-again test (a FRESH note); the ✓✓ arrives and the pair converges.
     */
    @Test
    fun aStrangersFloodOfSeenCopiesTakesNoQueueSlotAndTheReSealIsTested() =
        runBlocking {
            relayAttempts(
                NewIdOrder.LARGER,
                beforeBack = { spool, alice, _ -> spool.holdPushes(alice.name) },
            ) { spool, alice, bob, drawn ->
                val flow = ReAnswerFlow(lab, spool, alice, bob, drawn)
                flow.withPump { flow.releaseAllButCopies() }.strangerFlood()
            }
        }

    /**
     * Oracle (a re-seal past the reader's own epoch sweep): G2's copies of Alice's unacked "back" (its batch and its second
     * pass) go into the relay while Bob is off it, sealed against an early epoch of his in her declared session D. The pair
     * then exchanges turns by radio under D, Bob's custody forgets "back", and his retention sweep retires every one of
     * his own epochs the copies name. Back on the relay, Bob still opens each captured seal FRESH (the aid's notes, per seal),
     * and the ✓✓ reaches Alice under D. Why they open: Bob derived Alice's sending epoch the copies ride
     * from her other frames in it, and a receive chain and its skipped keys live 48 h whatever his own epoch sweep retires.
     * The relay holds every copy of "back" from either side's tag until it is meant to go.
     *
     * lab-lint: allow missing-oracle — reaches assertConverged through ReAnswerFlow.end
     */
    @Test
    fun aReSealHeldPastTheReadersOwnEpochSweepStillOpensAndDrawsItsTick() = runBlocking { sweptReSeal(extra = 0) }

    /**
     * Oracle (three re-seals past the reader's own epoch sweep): as the case above with three of Alice's DMs unacked, Bob's
     * every ✓✓ for the two extra ones held at the relay until G2 has run, so G2 re-seals all three. Each copy opens FRESH
     * at Bob after his sweep, and all three ✓✓ reach Alice under D.
     *
     * lab-lint: allow missing-oracle — reaches assertConverged through ReAnswerFlow.end
     */
    @Test
    fun threeReSealsHeldPastTheReadersOwnEpochSweepStillOpenAndDrawTheirTicks() = runBlocking { sweptReSeal(extra = 2) }

    /**
     * Oracle (an init served late after a declaration, the clock stepped back; §13, revision 185): after the loss Alice
     * writes "back", minting her unflagged init P, whose copies the relay holds (a lab control). Her clock then steps back
     * past θ, and a radio link carries Bob's frames to her while dropping every copy of "back" toward him (custody's serve
     * included), so she declares D on what he seals under his lost session, stamped before P, and D is confirmed. P is then
     * served late by the relay: Bob adds it live, and with P's id the smaller (pinned, a fresh pair per attempt) his send
     * session moves to P. Alice keeps sealing under D, Bob never drops D, and the ✓✓ for G2's copy of "back" under D
     * reaches her.
     */
    @Test
    fun anInitServedLateAfterADeclarationWithTheClockSteppedBackLeavesTheDeclaredSessionHeld() =
        runBlocking {
            relayAttempts(NewIdOrder.LARGER, afterLoss = { spool, alice, bob, before -> MirrorFlow(lab, spool, alice, bob, before).run() })
        }

    /** The epoch-sweep cases on the larger order's pair, both sides' pushes held at the relay from Alice's return. */
    private suspend fun sweptReSeal(extra: Int) =
        relayAttempts(
            NewIdOrder.LARGER,
            beforeBack = { spool, alice, bob ->
                spool.holdPushes(alice.name)
                spool.holdPushes(bob.name)
            },
        ) { spool, alice, bob, drawn ->
            RetiredEpochFlow(lab, spool, alice, bob, drawn, ReAnswerFlow(lab, spool, alice, bob, drawn)).run(extra)
        }

    /**
     * The relay case for each id [order], a fresh pair per attempt until one draws it. [larger] is what the larger order
     * runs once drawn (the pair, Bob's LIVE sessions before the loss), the fresh DM's own case unless a case names another.
     */
    private suspend fun relayAttempts(
        order: NewIdOrder,
        // A relay control set up as Alice rejoins the relay, before "back" is sent (C1's hold on her pushes).
        beforeBack: (suspend (FakeSpool, LabNode, LabNode) -> Unit)? = null,
        // A case that takes the pair over from the loss on, before "back" (the late-init case): null sets the pair aside.
        afterLoss: (suspend (FakeSpool, LabNode, LabNode, List<SessionId>) -> Boolean?)? = null,
        larger: (suspend (FakeSpool, LabNode, LabNode, Drawn) -> Boolean)? = null,
    ) {
        // A store that ages frames out on the lab clock, as a real relay does: the quiet empties it of Bob's older frames.
        val spool = lab.agingSpool()
        repeat(RELAY_ATTEMPTS) { attempt ->
            if (overTheRelay(spool, attempt, order, beforeBack, afterLoss, larger)) return
        }
        fail("no pair in $RELAY_ATTEMPTS drew a new session id ${order.name.lowercase()} than the contact's old one")
    }

    /**
     * The relay case's pair; false when its new session drew the other id [order] than the contact's LIVE sessions from
     * before the loss (§5's candidates), and the pair is set aside off the relay and out of the lab.
     */
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    private suspend fun overTheRelay(
        spool: FakeSpool,
        attempt: Int,
        order: NewIdOrder,
        beforeBack: (suspend (FakeSpool, LabNode, LabNode) -> Unit)?,
        afterLoss: (suspend (FakeSpool, LabNode, LabNode, List<SessionId>) -> Boolean?)?,
        larger: (suspend (FakeSpool, LabNode, LabNode, Drawn) -> Boolean)?,
    ): Boolean {
        val alice = lab.pqNode("alice$attempt", spool).apply { setDisplayName("Alice") }
        val bob = lab.pqNode("bob$attempt", spool).apply { setDisplayName("Bob") }
        lab.meetAndPin(alice, bob)
        assertTrue(alice.sendDm(bob, "hello"))
        lab.await(1) { bob.count(alice, "hello") }
        assertTrue(bob.sendDm(alice, "hi"))
        lab.await(1) { alice.count(bob, "hi") }
        lab.awaitTickedBothWays(alice, bob)
        lab.unlink(alice, bob)
        lab.awaitDmScope(alice, bob)
        lab.awaitDmScope(bob, alice)
        val old = bob.liveSessionsWith(alice)
        // Every session Bob holds toward her before the loss, whatever its state: none of them is her plain init.
        val before =
            bob
                .sessionSetWith(alice)
                ?.set
                ?.sessions
                .orEmpty()
                .map { it.id }

        lab.leaveRelay(alice)
        // lab-lint: allow clock-jump-over-48h — the acceptance's quiet is the subject: no frame of Bob's from before it is carried
        lab.clock.advance(QUIET_MS)
        assertTrue(bob.sendDm(alice, FRESH))
        lab.clock.advance(UNMARKED_MINUTE_MS)
        // The unmarked loss: identity, pins and contacts stay, every ratchet row toward Bob goes, and nothing marks it.
        alice.restart { forgetSessionsWith(bob) }
        assertNull("alice holds no set record", alice.sessionSetWith(bob))
        lab.rejoinRelay(alice)
        beforeBack?.invoke(spool, alice, bob)
        if (afterLoss != null) {
            return afterLoss(spool, alice, bob, before) ?: run {
                lab.leaveRelay(alice)
                lab.leaveRelay(bob)
                lab.retire(alice)
                lab.retire(bob)
                false
            }
        }
        val fresh = bob.decrypted(bob.dmWith(alice)).first { it.second == FRESH }.first

        // Alice's plain init crosses once by radio, and Bob adds it live beside the old session. His DM's own copy stays off
        // that link: relay only. They know each other already (the loss kept contacts and pins).
        lab.link(alice, bob) { bob.transport.lossy(alice.transport) { it.idIs(fresh) } }
        assertTrue(alice.sendDm(bob, "back"))
        lab.await(1) { bob.count(alice, "back") }
        lab.unlink(alice, bob)
        // Alice's plain init, picked by what it is rather than by its state: the one unflagged session Bob added since the
        // loss, LIVE or not. A declaration of hers Bob heard before this read is flagged and moves his LIVE sessions to
        // RECEIVE_ONLY, so "Bob's new LIVE session" would read the declaration instead (the trace of seed 132819773).
        val added =
            bob
                .sessionSetWith(alice)
                ?.set
                ?.sessions
                .orEmpty()
                .filter { it.id !in before && !it.flagged }
                .map { it.id }
        assertTrue("bob added alice's one plain init: ${bob.sessionSetWith(alice)?.set}", added.size == 1)
        // The order is read against §5's candidates before the loss, Bob's LIVE sessions then ([old]): with an old one the
        // smaller he keeps sealing there, where she no longer holds the keys.
        if ((added.single() < old.min()) != (order == NewIdOrder.SMALLER)) {
            lab.leaveRelay(alice)
            lab.leaveRelay(bob)
            lab.retire(alice)
            lab.retire(bob)
            return false
        }
        if (order == NewIdOrder.LARGER) {
            return larger?.invoke(spool, alice, bob, Drawn(old, before, added.single())) ?: oldSessionSmaller(alice, bob, fresh)
        }
        val aliceSet = alice.sessionSetWith(bob)?.set
        if (aliceSet?.declared != null) fail("nothing marks the loss: ${unmarkedLossDiagnostics(lab, alice, bob, aliceSet, fresh, old)}")

        val poll: suspend () -> Boolean = {
            // lab-lint: allow dropped-await-result — each minute's wait is one leg of the horizon, its result the oracle's below
            lab.tryAwait(1, timeoutMs = PER_MINUTE_WAIT_MS) {
                alice.manager.refreshRelays()
                bob.manager.refreshRelays()
                alice.count(bob, FRESH)
            }
        }
        // The re-seal can meet the original's copy in one pull, whose open still holds the id in the router's dedup window:
        // the spool plane then holds the re-seal back for one later pull past that window (C-9.6-5), so the wait goes on past
        // it once (the trace of revision 170).
        val read =
            lab.readWithin(alice, bob, HORIZON_MINUTES, poll = poll) ||
                run {
                    lab.clock.advance(HELD_BACK_RETRY_MS)
                    lab.readWithin(alice, bob, HORIZON_MINUTES, poll = poll)
                }
        assertTrue(
            "alice never read bob's DM from while she was away within the C-9.6-5 hold's bound (the dedup window and one heal " +
                "round), not 167's: hers ${alice.decrypted(alice.dmWith(bob)).map { it.second }}, " +
                "bob's set ${bob.sessionSetWith(alice)?.set}, alice's ${alice.sessionSetWith(bob)?.set}",
            read,
        )
        // They meet again with nothing held off the link, so every custody holds the same frames for the oracle.
        lab.link(alice, bob)
        assertTrue(bob.sendDm(alice, "welcome back"))
        assertTrue(alice.sendDm(bob, "on the relay"))
        lab.assertConverged(listOf(alice, bob), atLeast = 6, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(alice, bob))
        return true
    }

    /**
     * The relay case with Bob's old session id the smaller (§13's undeclared loss): Bob writes once more, Alice's set
     * heuristic declares on what he seals under the old session, and every chat of his opens at her, the DM [fresh] from
     * while she was away included. That DM went under the old session, whose keys she lost, so it opens only by a re-seal
     * after her declaration; a later chat can go straight under the declared session. Each chat's open time is printed, as
     * evidence for the order. Then the pair converges.
     */
    private suspend fun oldSessionSmaller(
        alice: LabNode,
        bob: LabNode,
        fresh: String,
    ): Boolean {
        val start = lab.clock.now()
        val declaredBefore = alice.lossDeclaredAt(bob)?.let { (it - start) / UNMARKED_MINUTE_MS }
        assertTrue(bob.sendDm(alice, STILL_HERE))
        val chats = listOf(FRESH, STILL_HERE)
        val openedAt = HashMap<String, Long>()
        var declaredAt: Long? = null
        val all =
            (0..OLD_SMALLER_MINUTES).any { minute ->
                if (minute > 0) {
                    lab.clock.advance(UNMARKED_MINUTE_MS)
                    bob.tick()
                    alice.tick()
                }
                // lab-lint: allow dropped-await-result — each minute's wait is one leg of the horizon, its result the oracle's below
                lab.tryAwait(1, timeoutMs = PER_MINUTE_WAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    if (chats.all { alice.count(bob, it) > 0 }) 1 else 0
                }
                val at = (lab.clock.now() - start) / UNMARKED_MINUTE_MS
                if (declaredAt == null && alice.lossDeclaredAt(bob) != null) declaredAt = declaredBefore ?: at
                chats.filter { it !in openedAt && alice.count(bob, it) > 0 }.forEach { openedAt[it] = at }
                openedAt.size == chats.size
            }
        val evidence =
            "fresh $fresh; alice declared at ${declaredAt?.let { "+${it}m" } ?: "never"}; " +
                "opened ${chats.map { "$it at ${openedAt[it]?.let { at -> "+${at}m" } ?: "never"}" }}"
        println("ArmedReseal id-order pin, old session smaller: $evidence")
        assertTrue(
            "not every chat of bob's opened at alice within $OLD_SMALLER_MINUTES minutes: $evidence; " +
                "bob's set ${bob.sessionSetWith(alice)?.set}, alice's ${alice.sessionSetWith(bob)?.set}",
            all,
        )
        assertTrue("alice's set heuristic declared: $evidence", alice.lossDeclaredAt(bob) != null)
        assertTrue(
            "alice's declaration is the set heuristic's: $evidence",
            ShadowLog.getLogs().any { it.msg == "$OWED_LINE${bob.nodeId} is owed (UNDECRYPTABLE)" },
        )
        assertFalse(
            "alice's declaration is not FSR §7's count at entry: $evidence",
            ShadowLog.getLogs().any { "$COUNT_AT_ENTRY_LINE${bob.nodeId} on FSR §7's count at entry" in it.msg },
        )
        lab.link(alice, bob)
        assertTrue(bob.sendDm(alice, "welcome back"))
        assertTrue(alice.sendDm(bob, "on the relay"))
        lab.assertConverged(listOf(alice, bob), atLeast = 7, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(alice, bob))
        return true
    }

    /** When this node last declared a loss toward [peer] in the set, or null. */
    private suspend fun LabNode.lossDeclaredAt(peer: LabNode): Long? = sessionSetWith(peer)?.set?.lossDeclaredAt
}

private const val FRESH = "while you were away"
private const val BACK = "back"
private const val STILL_HERE = "still here"

/** `InboundPipeline`'s line when the set owes a declaration, the cause in parentheses after the peer. */
private const val OWED_LINE = "session set: a declaration to "

/** `RatchetSessions`' line when FSR §7's count at a peer's entry owes the declaration, the peer after it. */
private const val COUNT_AT_ENTRY_LINE = "owed a declaration to "

/** The relay cases' attempts: each id draw is a fair coin, so 24 run out once in about 16 million. */
private const val RELAY_ATTEMPTS = 24

/** The old-session-smaller case's horizon: the set heuristic's three frames, its declaration and the re-seal. */
private const val OLD_SMALLER_MINUTES = 60

/** The acceptance's quiet: past custody's 24 h, the spool's 48 h and §7's 48 h age window. */
private const val QUIET_MS = 49L * 60 * 60_000L

/** The acceptance's bound: the fresh DM within five minutes of the link (an armed run falls due a minute on). */
private const val HORIZON_MINUTES = 5

/** Past the router's dedup window and a spool round: when a held-back re-seal is pulled again (C-9.6-5). */
private const val HELD_BACK_RETRY_MS = SeenSet.DEFAULT_TTL_MS + 2 * UNMARKED_MINUTE_MS

/** A minute's step past the minute: the pacer's, the burst bound's and every other one-minute rule's end. */
private const val PAST_THE_MINUTE_MS = UNMARKED_MINUTE_MS + 1_000L

/**
 * The re-answer case's bound on each step after the declaration: past the re-answer pacer's minute and the burst
 * bound's, dmgw's second pass and C-9.6-5's hold-back (the dedup window and a round), with room to spare.
 */
private const val RE_ANSWER_MINUTES = 15

/** The set's undecryptable verdicts for a frame under a session Alice lost: before her declaration, and after it. */
private val REFUSALS = listOf("RATCHET_EPOCH_GONE", "RATCHET_AEAD_FAIL")

/** Real time each lab minute's wait gets. */
private const val PER_MINUTE_WAIT_MS = 15_000L

/**
 * What a failed "nothing marks the loss" check reads, to place it (the relay case): the frames of Bob's that FSR §7's count
 * at [alice] took (its in-memory ids, and the ids its log line named, since a reset or an open clears the ids), each read
 * back from custody: its type, the session it rides (an init's alias, or the epoch Bob sealed it under, against the
 * sessions [old] he held before the loss), whether it is the DM [fresh]; then the set [aliceSet] the check read, Bob's
 * set, the reset lines naming Bob, and [lab]'s report (drops by reason, the links' sent lists). Placing a catch: Bob
 * sealing under an old id after adding Alice's smaller session live, under it before adding her init (relayed late), or
 * a ✓ / ✓✓ re-sent under the old session.
 */
@Suppress("LongParameterList") // the check's own reads, one argument each
private suspend fun unmarkedLossDiagnostics(
    lab: MeshLab,
    alice: LabNode,
    bob: LabNode,
    aliceSet: PeerSessions?,
    fresh: String,
    old: List<SessionId>,
): String {
    val logs = ShadowLog.getLogs()
    val countedLogged =
        logs
            .map { it.msg }
            .filter { it.startsWith("reset gate: ") && " from ${bob.nodeId} counted" in it }
            .map { it.removePrefix("reset gate: ").substringBefore(" from ") }
    val counted = (alice.undecryptableIdsFrom(bob) + countedLogged).distinct()
    val epochs = bob.db.ratchetDao().setLocalEpochsNewestFirst(alice.nodeId)
    val frames = counted.map { describeCounted(alice, bob, it, epochs, fresh, old) }.joinToString("\n")
    val resetLines =
        logs
            .filter {
                bob.nodeId in it.msg &&
                    (it.msg.contains("reset", ignoreCase = true) || it.msg.contains("declar", ignoreCase = true))
            }.takeLast(DIAGNOSTIC_LOG_LINES)
            .joinToString("\n") { "${it.tag}: ${it.msg}" }
    return "FSR §7's counted frames of bob's at alice:\n$frames\nalice's set (as checked) $aliceSet; " +
        "bob's set ${bob.sessionSetWith(alice)?.set}; reset lines naming bob:\n$resetLines\n${lab.report(listOf(alice, bob))}"
}

/**
 * One frame FSR §7's count took at [alice], read back from either custody: its type, the session it rides (an init's
 * alias, or the session of the epoch Bob sealed it under, old or new against [old]), and whether it is the DM [fresh].
 */
@Suppress("LongParameterList") // the frame and what places it
private suspend fun describeCounted(
    alice: LabNode,
    bob: LabNode,
    id: String,
    epochs: List<SessionSetLocalEpochEntity>,
    fresh: String,
    old: List<SessionId>,
): String {
    val env = bob.custodied(id) ?: alice.custodied(id)
    val type = env?.let { WireCodec.decodeEnvelope(it.signed)?.type } ?: "not in custody"
    val header = env?.header()
    val init = header?.init
    val session =
        when {
            header == null -> {
                "no ratchet header"
            }

            init != null -> {
                "init ${SessionId.ofEphemeral(init.eph)}"
            }

            else -> {
                epochs
                    .firstOrNull { it.pub.contentEquals(header.ek) }
                    ?.let { SessionId.of(it.sessionId) }
                    ?.let { sid -> "${if (sid in old) "old" else "new"} session $sid epoch se=${header.se}" }
                    ?: "an epoch bob no longer holds (se=${header.se} pe=${header.pe})"
            }
        }
    return "  $id: $type, $session${if (id == fresh) ", the fresh DM" else ""}"
}

/** How many reset and declaration lines [unmarkedLossDiagnostics] prints. */
private const val DIAGNOSTIC_LOG_LINES = 120

/**
 * Every relay blob that opens to [author]'s copy of DM [id] (`aDmReSealedOverTheRelayAfterTheDeclarationDrawsItsTickAgain`'s
 * diagnosis), by blob id: the scope it went into, the clock at the first [scan] that saw it, whether its header carries an
 * init, the session it rides, and the DM scopes both sides derived at that scan. Set against each other, they check the
 * session-set contract §11's list: a copy belongs in a scope of one of the author's sessions that the peer also derives.
 */
private class RelayCopies(
    private val spool: FakeSpool,
    private val author: LabNode,
    private val peer: LabNode,
    private val id: String,
) {
    private val seen = LinkedHashMap<String, String>()

    /** Opens every blob in the scopes either side derives with the other, and the pair scope, and notes each new copy. */
    suspend fun scan() {
        val authorScopes = author.dmScopeKeysWith(peer)
        val peerScopes = peer.dmScopeKeysWith(author)
        val (pairScope, openPair) = author.pairScopeOpener(peer)
        val openers =
            (authorScopes + peerScopes).associate { (scopeId, keys) ->
                hex(scopeId) to { blob: ByteArray ->
                    runCatching { ScopeCrypto.open(keys, scopeId, blob) }.getOrNull()?.let { WireCodec.decodeEnvelope(it.signed) }
                }
            } + (pairScope to openPair)
        val epochs = author.db.ratchetDao().setLocalEpochsNewestFirst(peer.nodeId)
        val scopes = "${author.name}'s scopes ${authorScopes.map { hex(it.first) }}, ${peer.name}'s ${peerScopes.map { hex(it.first) }}"
        for ((scopeHex, open) in openers) {
            spool
                .pushedTo(scopeHex)
                .filter { it !in seen }
                .mapNotNull { blobId ->
                    spool.pushedData[blobId]
                        ?.let(open)
                        ?.takeIf(::isTheCopy)
                        ?.let { blobId to it }
                }.forEach { (blobId, env) -> seen[blobId] = "scope $scopeHex at ${author.now()} ${rides(env, epochs)}; $scopes" }
        }
    }

    private fun isTheCopy(env: RelayEnvelope): Boolean = env.id == id && env.senderId == author.nodeId

    /** Whether [env]'s header carries an init, and the session it rides: the init's, or the one of the author's [epochs] it names. */
    fun rides(
        env: RelayEnvelope,
        epochs: List<SessionSetLocalEpochEntity>,
    ): String {
        val r = WireCodec.decodeChecked<ChatContent>(env.payload)?.enc?.r ?: return "no ratchet header sentAt=${env.sentAt}"
        val init = r.init
        val session =
            if (init != null) {
                "init ${SessionId.ofEphemeral(init.eph)}"
            } else {
                epochs.firstOrNull { it.pub.contentEquals(r.ek) }?.let { "session ${SessionId.of(it.sessionId)} se=${r.se} n=${r.n}" }
                    ?: "an epoch ${author.name} no longer holds (se=${r.se} n=${r.n})"
            }
        return "init=${init != null} $session sentAt=${env.sentAt}"
    }

    /** One line per copy seen, or a line saying none was. */
    fun listing(): String =
        if (seen.isEmpty()) "  no relay blob opened to $id" else seen.entries.joinToString("\n") { "  blob ${it.key}: ${it.value}" }
}

/** The DM scopes this node derives with [peer] from the roots it exports: each scope id and its seal keys. */
private suspend fun LabNode.dmScopeKeysWith(peer: LabNode): List<Pair<ByteArray, ScopeCrypto.SealKeys>> =
    dmExportRoots(peer).map { root ->
        ScopeCrypto.dmScopeId(root, nodeId, peer.nodeId) to ScopeCrypto.dmSealKeys(root, nodeId, peer.nodeId)
    }

/** The manager's private pipeline, for the sealed-again aid ([InboundPipeline.sealedAgainNotes]). */
private val reAnswerPipelineField: java.lang.reflect.Field =
    MeshManager::class.java.getDeclaredField("pipeline").apply { isAccessible = true }

private fun LabNode.pipeline(): InboundPipeline = reAnswerPipelineField.get(manager) as InboundPipeline

/** Bob's C-9.6-5 hold-backs on the spool plane: a copy pulled but held back leaves no sealed-again note. */
private fun heldBack(node: LabNode): Long =
    node.metrics
        .snapshot()
        .spool.spoolResealHeldBack

/** The sealed-again aid's counters at one moment: steps taken, signatures verified, and the seen-copy queue's counts. */

private data class AidCounts(
    val steps: Int,
    val verifies: Int,
    val queued: Long,
    val checked: Long,
    val dropped: Long,
) {
    companion object {
        fun of(node: LabNode): AidCounts {
            val pipe = node.pipeline()
            val copies = node.metrics.seenCopyCounts()
            return AidCounts(pipe.sealedAgainSteps, pipe.copyVerifies, copies.queued, copies.checked, copies.dropped)
        }
    }
}

/** What the sealed-again aid recorded at [node] for [back], and every note, beside its counters [before] and now. */
private fun aidReport(
    node: LabNode,
    back: String,
    before: AidCounts,
): String {
    val notes = node.pipeline().sealedAgainNotes.let { synchronized(it) { it.toList() } }
    return "sealed-again notes for $back ${notes.filter { it.frameId == back }}, all notes $notes; " +
        "counters before $before, after ${AidCounts.of(node)}"
}

/** Bob's set toward Alice as his own record holds it: her declaration, his loss stamps and burst minute, his re-seal marks. */
private suspend fun bobSide(
    alice: LabNode,
    bob: LabNode,
): String {
    val set = bob.sessionSetWith(alice)?.set
    return "declared ${set?.declared}, lossDeclaredAt ${set?.lossDeclaredAt}, resealAt ${set?.resealAt}, " +
        "resealDueAt ${set?.resealDueAt}, flagged ${set?.sessions?.filter { it.flagged }?.map { "${it.id}:${it.state}" }}, " +
        "marks ${bob.settings.resealMarks()}, set $set"
}

/**
 * What the relay case's order pin drew, for a case run on the larger order: Bob's LIVE sessions toward Alice before the loss
 * ([old], §5's candidates), every session he held toward her then ([before]), and Alice's one plain init he added ([added]).
 */
private data class Drawn(
    val old: List<SessionId>,
    val before: List<SessionId>,
    val added: SessionId,
) {
    /** Where session [id] came from, against the draw. */
    fun placeOf(id: SessionId): String =
        when (id) {
            added -> "alice's plain init"
            in old -> "live before the loss"
            in before -> "held before the loss"
            else -> "added since the loss"
        }
}

/** The lab node's private ratchet facade, for its read-only readiness answers ([readiness]). */
private val ratchetSessionsField: java.lang.reflect.Field =
    LabNode::class.java.getDeclaredField("ratchetSessions").apply { isAccessible = true }

/**
 * Whether [alice] could mint a declaration she owes [bob] (the session-set contract §1, §6 and revision 183): her pin of
 * Bob's `pqkeys` (its version and lock) beside what Bob published, her wants and the asks her radio carried to him (the
 * lab records asks without a time), whether Bob is in her keep set, her raw readiness, whether the 60 s pass would mint
 * now (`declarationDue`: owed, ready and kept), and the debt itself.
 */
private suspend fun readiness(
    alice: LabNode,
    bob: LabNode,
): String {
    val ratchet = ratchetSessionsField.get(alice) as app.getknit.knit.mesh.crypto.ratchet.RatchetSessions
    val keepSet = alice.manager.pqKeepSet()
    val set = alice.sessionSetWith(bob)?.set
    return "pin v${alice.pqKeysOf(bob.nodeId)?.version} locked ${alice.pqPinned(bob.nodeId)}, " +
        "bob published v${bob.publishedPqKeys()?.version}, pqv ${alice.pinned(bob.nodeId)?.pqv}, " +
        "wants ${alice.pqWantsNow().filter { it.n == bob.nodeId }}, radio asks to bob ${alice.pqAsksTo(bob)}, " +
        "kept ${keepSet.keeps(bob.nodeId)} direct ${keepSet.direct(bob.nodeId)}, ready ${ratchet.readyToward(bob.nodeId)}, " +
        "declarationDue ${ratchet.declarationDue(bob.nodeId)}, owed ${set?.owedDeclaration}, declared ${set?.declared}, " +
        "lossDeclaredAt ${set?.lossDeclaredAt}, clock ${alice.now()}; mint lines ${mintLines(bob)}"
}

/** The last lines `InboundPipeline` logged about minting a declaration to [bob]: declared, waits (with the reason), or failed. */
private fun mintLines(bob: LabNode): List<String> =
    ShadowLog
        .getLogs()
        .map { it.msg }
        .filter { msg ->
            "declaration to ${bob.nodeId}" in msg || "declared a loss to ${bob.nodeId}" in msg ||
                "requesting ratchet session reset with ${bob.nodeId}" in msg
        }.takeLast(MINT_LINES)

/** How many of [mintLines]' lines the readiness line prints. */
private const val MINT_LINES = 8

/** The case's seven chats: whether both sides hold the same set and every one of them. */
private suspend fun chatsAgree(
    alice: LabNode,
    bob: LabNode,
): Boolean {
    val atAlice = alice.decrypted(alice.dmWith(bob)).map { it.second }.toSet()
    val atBob = bob.decrypted(bob.dmWith(alice)).map { it.second }.toSet()
    return atAlice == atBob && atAlice.size >= CHATS
}

/** How many chats the re-answer case ends with: hello, hi, the fresh DM, back, still here, welcome back, on the relay. */
private const val CHATS = 7

/**
 * Each chat either side holds, by author: at whom it is missing, its id, the session its custody copy rides, every relay
 * copy of it ([RelayCopies]), and the drop lines naming its id. What a missing DM is placed by: never re-sealed, re-sealed
 * under a session the reader can't open, or re-sealed and never delivered.
 */
private suspend fun chatStates(
    spool: FakeSpool,
    alice: LabNode,
    bob: LabNode,
): String {
    val atAlice = alice.decrypted(alice.dmWith(bob))
    val atBob = bob.decrypted(bob.dmWith(alice))
    val logs = ShadowLog.getLogs().map { it.msg }
    val lines = ArrayList<String>()
    for ((id, body) in (atAlice + atBob).distinctBy { it.first }) {
        val author = if (alice.messages.senderOf(id) == alice.nodeId || bob.messages.senderOf(id) == alice.nodeId) alice else bob
        val reader = if (author === alice) bob else alice
        val missing =
            listOfNotNull(
                alice.name.takeIf { atAlice.none { held -> held.first == id } },
                bob.name.takeIf { atBob.none { held -> held.first == id } },
            )
        val copies = RelayCopies(spool, author, reader, id).also { it.scan() }
        val epochs = author.db.ratchetDao().setLocalEpochsNewestFirst(reader.nodeId)
        val custody =
            (author.custodied(id) ?: reader.custodied(id))
                ?.let { WireCodec.decodeEnvelope(it.signed) }
                ?.let { copies.rides(it, epochs) } ?: "not in custody"
        lines +=
            "  \"$body\" $id by ${author.name}: missing at $missing; custody copy $custody; drops " +
            "${logs.filter { "drop v2 chat $id " in it }}\n${copies.listing()}"
    }
    return lines.joinToString("\n")
}

/**
 * The re-answer route's steps for one drawn pair of the relay case's larger order (the session-set contract §4, revisions 65,
 * 66, 68 and 69; §6's G2, revision 64), the pair apart on the radios from the start. Every wait moves the clock past each
 * minute and ticks both sides ([withinMinutes]), running [pump] at each poll: C1's relay control, nothing for the chaos case.
 */
@Suppress("TooManyFunctions") // one route's steps and the reads that judge them
private class ReAnswerFlow(
    private val lab: MeshLab,
    private val spool: FakeSpool,
    private val alice: LabNode,
    private val bob: LabNode,
    private val drawn: Drawn,
) {
    private var pump: suspend () -> Unit = {}
    lateinit var back: String
        private set
    lateinit var first: ByteArray
        private set
    private var receiptId: String? = null
    private var start = 0L
    private var wallStart = 0L
    private var ranBefore = false
    val minutes = LinkedHashMap<String, String>()

    /** Runs [pump] at every poll of every wait. */
    fun withPump(pump: suspend () -> Unit): ReAnswerFlow = also { it.pump = pump }

    /**
     * The chaos case: green once Alice holds Bob's ✓✓ for "back" under her declared session, by either §4 route. The route is
     * printed (`Re-answer route: …`); on a G2 run, premises 3 and 4 hold too. Then every chat opens at both, and they converge.
     */
    suspend fun chaos(): Boolean {
        begin()
        ranBefore = refusedOrRanBefore()
        declared()
        println("Re-answer over the relay, readiness at premise 3: ${readiness(alice, bob)}")
        val sights = RelayCopies(spool, alice, bob, back)
        val before = AidCounts.of(bob)
        val held =
            withinMinutes(OLD_SMALLER_MINUTES) {
                sights.scan()
                tickUnderDeclared()
            } != null
        mark("acked")
        assertTrue("alice never held bob's ✓✓ for $back under her declared session: ${diagnosis(sights, before)}", held)
        val route = route()
        println("Re-answer route: $route")
        println(
            "Re-answer over the relay: back $back, bob's first ✓✓ $receiptId, ran before the case $ranBefore; ledger " +
                "${ledgerEntry()}; last exact ${bob.lastExactAnswer()}; minutes $minutes",
        )
        if (route.contains(G2_FRESH)) {
            sights.scan()
            val reSeal = reSealPushed()
            assertTrue("a G2 run with no G2 copy of $back in the relay (premise 3): ${diagnosis(sights, before)}", reSeal != null)
            assertTrue(
                "a G2 run whose fresh seal of $back Bob never tested (premise 4): ${diagnosis(sights, before)}",
                bob.lastFreshAnswerId() == back,
            )
        }
        end()
        return true
    }

    /**
     * C1: with every copy of the original "back" held at the relay, G2's fresh seal is pushed (premise 3), Bob's sealed-again
     * test takes it as FRESH (premise 4, the aid's note), and the ✓✓ it draws reaches Alice under the declared session, by
     * that route alone. The held originals are released only then.
     */
    suspend fun c1(): Boolean {
        begin()
        refusedOrRanBefore()
        declared()
        val sights = RelayCopies(spool, alice, bob, back)
        val before = AidCounts.of(bob)
        val pushed =
            withinMinutes(OLD_SMALLER_MINUTES) {
                sights.scan()
                reSealPushed() != null
            } != null
        mark("pushed")
        assertTrue("C1: alice's G2 copy of $back never went into the relay: ${diagnosis(sights, before)}", pushed)
        val tested = withinMinutes(RE_ANSWER_MINUTES) { freshNote() != null } != null
        mark("tested")
        assertTrue("C1: bob's sealed-again test never took a copy of $back as FRESH: ${diagnosis(sights, before)}", tested)
        val acked = withinMinutes(RE_ANSWER_MINUTES) { tickUnderDeclared() } != null
        mark("acked")
        assertTrue("C1: bob's ✓✓ for $back never reached alice under her declared session: ${diagnosis(sights, before)}", acked)
        val route = route()
        println("Re-answer C1: route $route, notes ${notesForBack()}, minutes $minutes")
        assertTrue("C1: the route was $route, not G2's fresh seal alone: ${diagnosis(sights, before)}", route == G2_FRESH)
        spool.releasePushes(alice.name)
        end()
        return true
    }

    /**
     * The seen-copy queue case: G2's first copy of "back" meets Bob's full seen-copy queue inside his router's window, and
     * must still reach his sealed-again test and draw the ✓✓. Every other copy of "back" stays held ([releaseAllButCopies]).
     */
    @Suppress("LongMethod") // one route, its premises in sequence
    suspend fun fullQueue(retryFull: Boolean = false): Boolean {
        begin()
        refusedOrRanBefore()
        declared()
        var seal: ByteArray? = null
        val g2 =
            withinMinutes(RE_ANSWER_MINUTES) {
                seal = firstReSeal()
                seal != null
            } != null
        mark("g2 held")
        assertTrue("G2's copy of $back never reached the relay's hold: ${heldCounts()}", g2)
        // The lab's hold on Bob's seen-copy worker: a queue of the same bound that nobody drains stands in for his, and more
        // than its bound of duplicate DM-form copies (Alice's original "back", which Bob holds in custody) go through his
        // router ahead of G2's.
        val queueField = MeshManager::class.java.getDeclaredField("seenCopies").apply { isAccessible = true }
        val own = queueField.get(bob.manager)
        queueField.set(bob.manager, Channel<Any>(SEEN_COPY_BOUND))
        val depthField = MeshManager::class.java.getDeclaredField("seenCopyDepth").apply { isAccessible = true }
        val depth = depthField.get(bob.manager) as java.util.concurrent.atomic.AtomicInteger
        val router =
            MeshManager::class.java
                .getDeclaredField("router")
                .apply { isAccessible = true }
                .get(bob.manager) as MeshRouter
        val dupWire = checkNotNull(bob.custodied(back)) { "bob's custody holds no copy of $back" }
        val dupEnv = checkNotNull(WireCodec.decodeEnvelope(dupWire.signed))
        val before = bob.metrics.seenCopyCounts().dropped
        repeat(FLOOD) { router.handleInbound(dupWire, dupEnv, ScopeSync.SPOOL_SOURCE_PREFIX + "flood") }
        val flooded = bob.metrics.seenCopyCounts().dropped - before
        mark("queue full")
        // G2's first copy goes into the relay: inside Bob's window, it meets the full queue.
        val first = checkNotNull(seal)
        val openers = openers()
        // Met means both: a drop past the flood's, and Bob's spool plane holding a copy back. A drop alone could be a DM-form
        // duplicate from the last pump, with G2's copy still to come into an emptied queue.
        val heldBefore = heldBack(bob)
        spool.releasePushes(alice.name) { scopeHex, data -> openers[scopeHex]?.invoke(data)?.second?.contentEquals(first) == true }
        val met =
            lab.tryAwait(1, timeoutMs = PER_MINUTE_WAIT_MS) {
                if (bob.metrics.seenCopyCounts().dropped > before + flooded && heldBack(bob) > heldBefore) 1 else 0
            }
        mark("met the full queue")
        val g2Blobs = blobsOf(first)
        var pullsAtHold = g2Blobs.sumOf { spool.pullsBy(bob.name, it) }
        if (retryFull) {
            // The queue stays full past the dedup window (the stand-in still full): the held copy is released by the queue's
            // drain, never by a schedule, so it is not pulled again at all. The baseline is read a couple of minutes into
            // the quiet, well before the copy's due time, so a first pull still in flight isn't counted as a retry.
            // lab-lint: allow dropped-await-result — nothing is awaited: the minutes pass, and the pull count is the oracle below
            withinMinutes(BASELINE_MINUTES, perMinuteMs = QUIET_MINUTE_MS) { false }
            pullsAtHold = g2Blobs.sumOf { spool.pullsBy(bob.name, it) }
            // lab-lint: allow dropped-await-result — nothing is awaited: the minutes pass, and the pull count is the oracle below
            withinMinutes(RE_ANSWER_MINUTES - BASELINE_MINUTES, perMinuteMs = QUIET_MINUTE_MS) { false }
            val pullsWhileFull = g2Blobs.sumOf { spool.pullsBy(bob.name, it) }
            mark("no re-pull while full")
            assertTrue(
                "G2's copy was pulled again while the queue stayed full ($pullsAtHold, then $pullsWhileFull): ${diagnosis(
                    RelayCopies(spool, alice, bob, back),
                    AidCounts.of(bob),
                )}",
                pullsWhileFull == pullsAtHold,
            )
        }
        // The stand-in drains: Bob's own queue back, its depth read afresh (the lab's hold ends).
        queueField.set(bob.manager, own)
        depth.set(0)
        println(
            "Seen-copy queue: flood of $FLOOD dropped $flooded; G2's copy met the full queue $met; counts " +
                "${bob.metrics.seenCopyCounts().let { "queued ${it.queued} checked ${it.checked} dropped ${it.dropped}" }}",
        )
        // The first copy may be admitted (its id past Bob's window since the quiet), so one fewer may queue.
        assertTrue("the flood never filled the queue (dropped $flooded of $FLOOD)", flooded >= FLOOD - SEEN_COPY_BOUND - 1)
        assertTrue("G2's copy never met the full queue: ${diagnosis(RelayCopies(spool, alice, bob, back), AidCounts.of(bob))}", met)
        if (!retryFull) {
            // Straight to the held copy's due time (the dedup window and a round), as the relay case's C-9.6-5 wait does: the
            // minutes before it hold nothing to wait for.
            lab.clock.advance(HELD_BACK_RETRY_MS)
            alice.manager.refreshRelays()
            bob.manager.refreshRelays()
        }
        val tested = withinMinutes(RE_ANSWER_MINUTES) { freshNote() != null } != null
        mark("tested")
        assertTrue(
            "G2's copy of $back never reached bob's sealed-again test after meeting the full queue (§4: every route reaches the " +
                "test): ${diagnosis(RelayCopies(spool, alice, bob, back), AidCounts.of(bob))}",
            tested,
        )
        val acked = withinMinutes(RE_ANSWER_MINUTES) { tickUnderDeclared() } != null
        mark("acked")
        assertTrue("bob's ✓✓ for $back never reached alice: ${diagnosis(RelayCopies(spool, alice, bob, back), AidCounts.of(bob))}", acked)
        if (retryFull) {
            val pullsAfter = g2Blobs.sumOf { spool.pullsBy(bob.name, it) }
            assertTrue(
                "after the drain, more than one pull per blob ($pullsAtHold, then $pullsAfter)",
                pullsAfter - pullsAtHold <= g2Blobs.size,
            )
        }
        println("Seen-copy queue: route ${route()}, notes ${notesForBack()}, minutes $minutes")
        spool.releasePushes(alice.name)
        end()
        return true
    }

    /**
     * The stranger-flood case: a sender outside the set floods duplicates of "back"'s id at Bob's router (unsigned, under the
     * stranger's own id). None takes a queue slot (`notSet` rises, and none of the stranger's is in the stand-in), and G2's
     * re-seal, released after, is tested and draws the ✓✓.
     */
    @Suppress("LongMethod") // one route, its premises in sequence
    suspend fun strangerFlood(): Boolean {
        begin()
        refusedOrRanBefore()
        declared()
        var seal: ByteArray? = null
        val g2 =
            withinMinutes(RE_ANSWER_MINUTES) {
                seal = firstReSeal()
                seal != null
            } != null
        assertTrue("G2's copy of $back never reached the relay's hold: ${heldCounts()}", g2)
        // A stand-in queue nobody drains, so that any copy the hook queues shows as taken (and past its bound, dropped).
        val queueField = MeshManager::class.java.getDeclaredField("seenCopies").apply { isAccessible = true }
        val own = queueField.get(bob.manager)
        val standIn = Channel<Any>(SEEN_COPY_BOUND)
        queueField.set(bob.manager, standIn)
        val router =
            MeshManager::class.java
                .getDeclaredField("router")
                .apply { isAccessible = true }
                .get(bob.manager) as MeshRouter
        val original = checkNotNull(WireCodec.decodeEnvelope(checkNotNull(bob.custodied(back)).signed))
        val stranger = "stranger" + bob.nodeId.drop(STRANGER_PREFIX)
        val forged =
            RelayEnvelope(original.type, original.id, stranger, original.sentAt, original.recipientId, original.group, original.payload)
        val forgedWire = WireEnvelope(relay = true, sig = ByteArray(SIG_BYTES), signed = WireCodec.encodeEnvelope(forged))
        val before = bob.metrics.seenCopyCounts()
        repeat(FLOOD) { router.handleInbound(forgedWire, forged, "radio-$stranger") }
        val after = bob.metrics.seenCopyCounts()
        queueField.set(bob.manager, own)
        mark("stranger flood")
        // What the stand-in took in the window, judged by sender: a real duplicate of Alice's may land there, a stranger's
        // copy never may.
        val senders = generateSequence { standIn.tryReceive().getOrNull() }.map { seenCopyEnv.get(it) as RelayEnvelope }.toList()
        println(
            "Stranger flood: notSet ${before.notSet} -> ${after.notSet}, queued ${before.queued} -> ${after.queued}, " +
                "dropped ${before.dropped} -> ${after.dropped}, the stand-in held ${senders.size}",
        )
        assertTrue(
            "the stranger's copies were not refused at the hook: $before -> ${after.notSet}",
            after.notSet - before.notSet >= FLOOD - 1,
        )
        assertTrue(
            "the stranger's flood took queue slots: ${senders.count { it.senderId == stranger }} of ${senders.size}",
            senders.none { it.senderId == stranger },
        )
        // G2's re-seal now comes from the relay, and is tested.
        val first = checkNotNull(seal)
        val openers = openers()
        spool.releasePushes(alice.name) { scopeHex, data -> openers[scopeHex]?.invoke(data)?.second?.contentEquals(first) == true }
        val tested = withinMinutes(RE_ANSWER_MINUTES) { freshNote() != null } != null
        mark("tested")
        assertTrue(
            "G2's copy of $back never reached bob's test after the stranger's flood: ${diagnosis(
                RelayCopies(spool, alice, bob, back),
                AidCounts.of(bob),
            )}",
            tested,
        )
        val acked = withinMinutes(RE_ANSWER_MINUTES) { tickUnderDeclared() } != null
        mark("acked")
        assertTrue("bob's ✓✓ for $back never reached alice: ${diagnosis(RelayCopies(spool, alice, bob, back), AidCounts.of(bob))}", acked)
        println("Stranger flood: route ${route()}, minutes $minutes")
        spool.releasePushes(alice.name)
        end()
        return true
    }

    /** The relay blobs that open to [signed] (one seal's copies in each scope), by blob id hex. */
    private suspend fun blobsOf(signed: ByteArray): List<String> {
        val openers = openers()
        return spool.pushedData.entries
            .filter { (blobId, data) ->
                openers.entries.any { (scopeHex, open) ->
                    blobId in spool.pushedTo(scopeHex) && open(data)?.second?.contentEquals(signed) == true
                }
            }.map { it.key }
    }

    /** Releases every push of Alice's the relay holds except any copy of "back", original or re-seal. */
    suspend fun releaseAllButCopies() {
        if (!::first.isInitialized) return
        val openers = openers()
        spool.releasePushes(alice.name) { scopeHex, data ->
            openers[scopeHex]?.invoke(data)?.let { (env, _) -> env.id == back && env.senderId == alice.nodeId } == false
        }
    }

    /** The signed bytes of the first re-seal of "back" the relay holds for Alice (other bytes than custody's first), or null. */
    private suspend fun firstReSeal(): ByteArray? {
        val openers = openers()
        return spool.heldPushesOf(alice.name).firstNotNullOfOrNull { (scopeHex, data) ->
            openers[scopeHex]?.invoke(data)?.let { (env, signed) ->
                signed?.takeIf { env.id == back && env.senderId == alice.nodeId && !it.contentEquals(first) }
            }
        }
    }

    /** Releases every push of Alice's the relay holds except a copy of the original "back" (custody's first bytes). */
    suspend fun releaseAllButOriginals() {
        if (!::first.isInitialized) return
        val openers = openers()
        val declaredAt = alice.lossDeclared() ?: Long.MAX_VALUE
        // Only a push some opener identifies, and not an original, goes: one in a scope no opener knows stays held (counted
        // in the diagnosis), so an original can't slip out through a scope the openers miss.
        spool.releasePushes(alice.name) { scopeHex, data -> openers[scopeHex]?.invoke(data)?.let { isOriginal(it, declaredAt) } == false }
    }

    /** Alice's pushes the relay holds now: originals of "back", and those in a scope no opener identifies. */
    private suspend fun heldCounts(): String {
        val openers = openers()
        val declaredAt = alice.lossDeclared() ?: Long.MAX_VALUE
        val held = spool.heldPushesOf(alice.name)
        val opened = held.map { (scopeHex, data) -> openers[scopeHex]?.invoke(data) }
        val unknown = held.filterIndexed { i, _ -> opened[i] == null }.map { it.first }.distinct()
        return "held ${held.size}: originals ${opened.count { it != null && isOriginal(it, declaredAt) }}, " +
            "unidentified ${opened.count { it == null }} in scopes $unknown"
    }

    /**
     * Whether an opened copy is Alice's original "back": the id, her signature, and custody's first bytes; for the pair
     * scope, whose opener gives no bytes, a stamp before her declaration (a re-seal takes a fresh one).
     */
    private fun isOriginal(
        opened: Pair<RelayEnvelope, ByteArray?>,
        declaredAt: Long,
    ): Boolean {
        val (env, signed) = opened
        if (env.id != back || env.senderId != alice.nodeId) return false
        return signed?.contentEquals(first) ?: (env.sentAt < declaredAt)
    }

    suspend fun begin() {
        assertFalse(
            "the pair is apart on the radios",
            alice.transport.neighbors.value
                .any { it.nodeId == bob.nodeId },
        )
        back = alice.ownMessageId(alice.dmWith(bob), BACK)
        first = checkNotNull(alice.custodied(back)) { "alice's custody holds no copy of $back" }.signed
        // The sealed-again aid records at Bob for these cases alone (off in every build and every other case).
        bob.pipeline().recordSealedAgain = true
        start = lab.clock.now()
        wallStart = System.nanoTime()
    }

    /**
     * Premise 1: Bob's first ✓✓ for "back" went under his old session and Alice refused it. True when the ledger already
     * files his ✓✓ under Alice's declared session: the route ran before the case could read it, which the chaos case
     * accepts. Anything else fails here, a §5 fault (her plain init, the larger id, while old is LIVE) among them.
     */
    suspend fun refusedOrRanBefore(): Boolean {
        val (id, tag) = checkNotNull(bob.dmReceiptOf(alice, back)) { "bob filed no ✓✓ for $back" }
        receiptId = id
        val sealedUnder = bobSession(tag)
        if (sealedUnder?.id in drawn.old) {
            val refused = withinMinutes(OLD_SMALLER_MINUTES) { refusedAtAlice(id) } != null
            mark("refused")
            assertTrue("alice never refused bob's ✓✓ $id under the session she lost\n${lab.report(listOf(alice, bob))}", refused)
            return false
        }
        val where = sealedUnder?.let { "${it.id} (${it.state}, flagged ${it.flagged}, ${drawn.placeOf(it.id)})" } ?: "no session he holds"
        assertTrue(
            "bob's ✓✓ $id went under $where, not one of his old ${drawn.old}; alice declared at ${alice.lossDeclared()}, " +
                "alice holds his receipt ${alice.receiptPlanes(back).containsKey(bob.nodeId)}\n${lab.report(listOf(alice, bob))}",
            isDeclared(sealedUnder),
        )
        return true
    }

    /** Premise 2: Alice's set heuristic declares, and the declaration is minted (or minted and confirmed). */
    suspend fun declared() {
        assertTrue(bob.sendDm(alice, STILL_HERE))
        val owed = "$OWED_LINE${bob.nodeId} is owed (UNDECRYPTABLE)"
        val minted =
            withinMinutes(OLD_SMALLER_MINUTES) {
                ShadowLog.getLogs().any { it.msg == owed } &&
                    alice
                        .sessionSetWith(
                            bob,
                        )?.set
                        ?.let { it.owedDeclaration == null && (it.declared != null || it.declaredSentAt != null) } ==
                    true
            } != null
        mark("declared")
        assertTrue(
            "alice's set heuristic never declared, or its declaration was never minted: readiness ${readiness(alice, bob)}, " +
                "her set ${alice.sessionSetWith(bob)?.set}\n${lab.report(listOf(alice, bob))}",
            minted,
        )
    }

    suspend fun end(atLeast: Int = CHATS) {
        // They meet again with nothing held off the link, so every custody holds the same frames for the oracle.
        lab.link(alice, bob)
        assertTrue(bob.sendDm(alice, "welcome back"))
        assertTrue(alice.sendDm(bob, "on the relay"))
        // Bob's re-seals of his DMs from while Alice was away can be paced (the burst minute, dmgw's second pass past the
        // dedup window, C-9.6-5's hold-back), so the chats are awaited with the clock moving and both sides ticking, over the
        // larger case's horizon. A DM still missing at its end fails here with its state, never hidden by the oracle's wait.
        val agreed = withinMinutes(OLD_SMALLER_MINUTES) { chatsAgree(alice, bob) } != null
        assertTrue(
            "not every chat opened at both within $OLD_SMALLER_MINUTES minutes:\n${chatStates(spool, alice, bob)}" +
                "\n${lab.report(listOf(alice, bob))}",
            agreed,
        )
        lab.assertConverged(
            listOf(alice, bob),
            atLeast = atLeast,
            timeoutMs = MeshLab.SPOOL_AWAIT_MS,
            conversation = dmThreadOf(alice, bob),
        )
    }

    /**
     * Whether Alice opened the ✓✓ for "back" Bob's ledger files under her declared session: she holds his receipt for "back",
     * his newest ✓✓ for it (the ledger's receipt id) is filed under that session, and her pipeline's note of that very frame's
     * open (`openedUnderTags`, capped) names the same root tag.
     */
    private suspend fun tickUnderDeclared(): Boolean {
        if (!alice.receiptPlanes(back).containsKey(bob.nodeId)) return false
        val (id, tag) = bob.dmReceiptOf(alice, back) ?: return false
        return isDeclared(bobSession(tag)) && alice.openedUnderTag(id) == tag
    }

    /** Bob's 8hn6 ledger entry for "back" (`DmReAckLedger.Entry`): the receipt id, its root tag, when it was sealed, its step. */
    private fun ledgerEntry(): String {
        val field = InboundPipeline::class.java.getDeclaredField("dmReAcks").apply { isAccessible = true }
        val ledger = field.get(bob.pipeline()) as app.getknit.knit.mesh.DmReAckLedger
        return ledger.entry(alice.nodeId, back)?.let {
            "receipt ${it.receiptId} tag ${it.rootTag} sealedAt ${it.sealedAt} step ${it.step}; alice opened it under " +
                "${alice.openedUnderTag(it.receiptId)}"
        } ?: "none"
    }

    /** The root tag of Alice's declared session as Bob holds it (flagged, added since the loss), or null. */
    private suspend fun declaredTag(): Long? =
        bob
            .sessionSetWith(alice)
            ?.set
            ?.sessions
            .orEmpty()
            .firstOrNull { it.flagged && it.id !in drawn.before }
            ?.rootTag

    /** Alice's declared session as Bob holds it: flagged, added since the loss, and Alice's declaration stamped. */
    private suspend fun isDeclared(session: Session?): Boolean =
        session != null && session.flagged && session.id !in drawn.before && alice.lossDeclared() != null

    private suspend fun bobSession(rootTag: Long): Session? =
        bob
            .sessionSetWith(alice)
            ?.set
            ?.sessions
            .orEmpty()
            .firstOrNull { it.rootTag == rootTag }

    /**
     * Which §4 route answered "back" under the declared session:
     * - [G2_FRESH] when the aid noted Bob's sealed-again test stepping a copy of it as FRESH; on a run whose route ran before
     *   the case (the aid not yet recording), Bob's `lastFreshAnswerId` stands in;
     * - [EXACT_COPY] when an exact copy drew the answer in the declared session's era (`exactAnswerCauses`, its era equal to
     *   that session's root tag);
     * - both joined when both did;
     * - [OTHER] when neither did. The likely third route, unconfirmed: a ✓✓ for "back" sealed straight under the declared
     *   session by Bob's own re-ack paths, a held or contested first-delivery ✓✓ flushed once that session was live, or a
     *   re-hold when the root moved under a just-recorded ✓✓ (`reHoldIfRootMoved`). The run line prints the ledger's entry
     *   (its `sealedAt` and session) and the last exact answer, to place one.
     */
    private suspend fun route(): String {
        val fresh = freshNote() != null || bob.lastFreshAnswerId() == back
        val tag = declaredTag()
        val exact = tag != null && bob.exactAnswerCauses().any { it.first == back && it.third == tag }
        return listOfNotNull(EXACT_COPY.takeIf { exact }, G2_FRESH.takeIf { fresh }).joinToString("+").ifEmpty { OTHER }
    }

    /** The aid's notes for "back" at Bob, oldest first. */
    private fun notesForBack(): List<InboundPipeline.SealedAgainNote> =
        bob
            .pipeline()
            .sealedAgainNotes
            .let { synchronized(it) { it.toList() } }
            .filter { it.frameId == back }

    /** The aid's first FRESH note for "back", or null. */
    private fun freshNote(): InboundPipeline.SealedAgainNote? = notesForBack().firstOrNull { it.outcome == FRESH_OUTCOME }

    /** Whether Alice dropped frame [id] in the set as undecryptable: no session she holds opens it. */
    private fun refusedAtAlice(id: String): Boolean =
        ShadowLog.getLogs().any { log ->
            log.msg.startsWith("drop v2 chat $id (session set): ") && REFUSALS.any { "): $it " in log.msg }
        }

    /**
     * The (scope hex, blob id) of Alice's re-seal of "back" in any DM scope she shares with Bob: her signed copy under the id,
     * other bytes than custody's first, stamped at or after her declaration. Null while the relay holds none.
     */
    private suspend fun reSealPushed(): Pair<String, String>? {
        val since = alice.lossDeclared() ?: return null
        return alice.dmScopeKeysWith(bob).firstNotNullOfOrNull { (scopeId, keys) ->
            spool
                .pushedTo(hex(scopeId))
                .firstOrNull { blobId ->
                    val unsealed = spool.pushedData[blobId]?.let { runCatching { ScopeCrypto.open(keys, scopeId, it) }.getOrNull() }
                    val env = unsealed?.let { WireCodec.decodeEnvelope(it.signed) }
                    env != null && env.id == back && env.senderId == alice.nodeId && env.sentAt >= since &&
                        !unsealed.signed.contentEquals(first)
                }?.let { hex(scopeId) to it }
        }
    }

    /** An opener per DM scope either side derives with the other, and the pair scope: what [releaseAllButOriginals] reads. */
    private suspend fun openers(): Map<String, (ByteArray) -> Pair<RelayEnvelope, ByteArray?>?> {
        val (pairScope, openPair) = alice.pairScopeOpener(bob)
        val dm =
            (alice.dmScopeKeysWith(bob) + bob.dmScopeKeysWith(alice)).associate { (scopeId, keys) ->
                hex(scopeId) to { blob: ByteArray ->
                    runCatching { ScopeCrypto.open(keys, scopeId, blob) }
                        .getOrNull()
                        ?.let { unsealed -> WireCodec.decodeEnvelope(unsealed.signed)?.let { it to unsealed.signed } }
                }
            }
        return dm + (pairScope to { blob: ByteArray -> openPair(blob)?.let { it to null } })
    }

    private suspend fun diagnosis(
        sights: RelayCopies,
        before: AidCounts,
    ): String =
        "minutes $minutes; readiness ${readiness(alice, bob)}; alice holds bob's ✓✓ for $back ${alice.receiptPlanes(back)}; " +
            "bob's ledger ${bob.dmReceiptOf(alice, back)}; route so far ${route()}; exact answers ${bob.exactAnswers()} " +
            "(last ${bob.lastExactAnswer()}), re-answers at ${bob.reAnswerTimesTo(alice)}, owed ${bob.reAnswersOwedTo(alice)}; " +
            "${aidReport(bob, back, before)}; alice's marks ${alice.settings.resealMarks()}, held pushes " +
            "${heldCounts()}; her set ${alice.sessionSetWith(bob)?.set}; bob's side: ${bobSide(alice, bob)}, " +
            "held back at bob ${heldBack(bob)}\n${sights.listing()}\n${lab.report(listOf(alice, bob))}"

    /** Each step's lab minute and the wall time since the case began. */
    fun mark(step: String) {
        minutes[step] = "+${(lab.clock.now() - start) / UNMARKED_MINUTE_MS}m/${(System.nanoTime() - wallStart) / NANOS_PER_MS}ms"
    }

    /**
     * The first lab minute, up to [bound], at which [met] holds: each minute's wait polls the relays and runs [pump], and each
     * minute after the first moves the clock past the minute and ticks both sides. Null when it never held.
     */
    suspend fun withinMinutes(
        bound: Int,
        perMinuteMs: Long = PER_MINUTE_WAIT_MS,
        met: suspend () -> Boolean,
    ): Int? =
        (0..bound).firstOrNull { minute ->
            if (minute > 0) {
                lab.clock.advance(PAST_THE_MINUTE_MS)
                bob.tick()
                alice.tick()
            }
            // lab-lint: allow dropped-await-result — the wait is the predicate: its result picks the minute, and every caller asserts that
            lab.tryAwait(1, timeoutMs = perMinuteMs) {
                pump()
                alice.manager.refreshRelays()
                bob.manager.refreshRelays()
                if (met()) 1 else 0
            }
        }

    private suspend fun LabNode.lossDeclared(): Long? = sessionSetWith(if (this === alice) bob else alice)?.set?.lossDeclaredAt
}

/** [ReAnswerFlow]'s route names, one per run line. */
private const val G2_FRESH = "g2-fresh"
private const val EXACT_COPY = "exact-copy"
private const val OTHER = "other"

/** `MeshManager.SEEN_COPY_QUEUE` (private to its companion): the seen-copy queue's bound. */
private const val SEEN_COPY_BOUND = 64

/** The quiet minutes before the drain case reads its pull baseline: past a first pull in flight, well before the due time. */
private const val BASELINE_MINUTES = 2

/** `MeshManager.SeenCopy.env`: a queued copy's envelope, for judging what the stand-in queue took. */
private val seenCopyEnv: java.lang.reflect.Field =
    Class.forName("app.getknit.knit.mesh.MeshManager\$SeenCopy").getDeclaredField("env").apply { isAccessible = true }

/** The real time a lab minute of a wait for something that must not happen gets. */
private const val QUIET_MINUTE_MS = 1_000L

/** How many characters of Bob's id the stranger's made-up id keeps, after its own prefix. */
private const val STRANGER_PREFIX = 8

/** A signature's length, for the stranger's unsigned copies. */
private const val SIG_BYTES = 64

/** The seen-copy case's duplicate copies through Bob's router: past the queue's bound, with room. */
private const val FLOOD = SEEN_COPY_BOUND + 16

/** Nanoseconds per millisecond, for [ReAnswerFlow]'s wall times. */
private const val NANOS_PER_MS = 1_000_000L

/** The aid's outcome for a copy the ratchet stepped as a fresh seal. */
private const val FRESH_OUTCOME = "FRESH"

/**
 * The epoch-sweep cases' steps for one drawn pair of the relay case's larger order, on [flow]'s premises and waits. Alice's
 * unacked DMs ("back", and the extra ones sent by the relay at the start) are re-sealed by G2 under her declared session D.
 * The relay holds every copy of them from either side's tag, originals for good, re-seals until G2 has run ([release]);
 * Bob's own uploads of them never go, so none comes home to him as an exact copy. G2's copies go into the relay while Bob is
 * off it, before the pair exchanges [TURNS] turns by radio under D (the radio losing every copy of the held ids), Bob's
 * custody forgets the DMs, and his retention sweep retires every one of his own epochs the copies name. The copies still
 * open: Bob derived Alice's sending epoch they ride from her other frames in it, and its receive chain and skipped keys live
 * 48 h (`RatchetRepository.RECV_EPOCH_TTL_MS`, `SKIPPED_TTL_MS`), whatever his own epoch sweep retires. The aid's notes
 * are kept for the held ids alone ([CaseNotes]).
 */
@Suppress("TooManyFunctions") // one route's steps and the reads that judge them
private class RetiredEpochFlow(
    private val lab: MeshLab,
    private val spool: FakeSpool,
    private val alice: LabNode,
    private val bob: LabNode,
    private val drawn: Drawn,
    private val flow: ReAnswerFlow,
) {
    private var holdIds: Set<String> = emptySet()
    private val firsts = HashMap<String, ByteArray>()
    private var holdReSeals = true
    private val copies = LinkedHashSet<HeldCopy>()

    // The three-DM case: Bob's ✓✓ for the extra DMs, held at the relay until G2 has run, known by what they ack.
    private var extras: List<String> = emptyList()
    private var holdBobsTicks = false
    private var ticksHeld = 0

    /** The case, with [extra] DMs beside "back". */
    @Suppress("LongMethod") // one route, its premises in sequence
    suspend fun run(extra: Int): Boolean {
        flow.withPump { release() }
        flow.begin()
        val back = flow.back
        firsts[back] = flow.first
        holdIds = setOf(back)
        CaseNotes.install(bob) { holdIds }
        if (extra > 0) sendExtras(extra)
        holdIds = (listOf(back) + extras).toSet()
        flow.refusedOrRanBefore()
        flow.declared()
        // G2's batch: a re-seal of every id, held at the relay.
        val batch = flow.withinMinutes(OLD_SMALLER_MINUTES) { heldReSeals().map { it.id }.toSet().containsAll(holdIds) } != null
        flow.mark("batch held")
        assertTrue("G2's batch of $holdIds never reached the relay's hold: ${heldReSeals()}; ${diagnosis()}", batch)
        copies += heldReSeals()
        // Its second pass, past the dedup window and still apart on the radios: a second re-seal of every id, held too.
        // Counted by distinct seal, not by copy: the batch's one seal sits in two DM scopes, which alone would count as two.
        lab.clock.advance(ResetReseal.SECOND_PASS_MS + PAST_THE_MINUTE_MS)
        alice.tick()
        bob.tick()
        val second =
            flow.withinMinutes(RE_ANSWER_MINUTES) {
                holdIds.all { id ->
                    heldReSeals()
                        .filter { it.id == id }
                        .map { it.key }
                        .toSet()
                        .size >= 2
                }
            } != null
        flow.mark("second pass held")
        assertTrue("the second pass of $holdIds never reached the relay's hold: ${heldReSeals()}; ${diagnosis()}", second)
        copies += heldReSeals()
        // G2 has run: Bob's held ✓✓ for the extras may go, and G2's copies go into the relay with Bob off it, before the turns.
        holdBobsTicks = false
        lab.leaveRelay(bob)
        holdReSeals = false
        val released = flow.withinMinutes(RE_ANSWER_MINUTES) { heldReSeals().isEmpty() } != null
        flow.mark("g2 released")
        assertTrue("G2's copies never left the relay's hold: ${heldReSeals()}; ${diagnosis()}", released)
        sweepPastThem()
        val countsBefore = bob.metrics.seenCopyCounts()
        val stepsBefore = bob.pipeline().sealedAgainSteps
        lab.rejoinRelay(bob)
        // Per seal: a seal opens FRESH at most once (its message key is consumed), so with no re-seal in the relay but the
        // captured ones, as many FRESH notes per id as captured seals means each captured seal opened. A copy the seen-copy
        // queue refused is held back and pulled again by design, so the node's `dropped` count is printed, not judged.
        val captured = copies.groupBy { it.id }.mapValues { (_, c) -> c.map { it.key }.toSet() }
        val opened = flow.withinMinutes(RE_ANSWER_MINUTES) { captured.all { (id, seals) -> freshNotes(id) >= seals.size } } != null
        flow.mark("opened")
        val inRelay = captured.keys.associateWith { reSealKeysInRelay(it) }
        println(
            "Swept re-seal: the aid's outcomes per id ${outcomes()}; seals captured ${captured.mapValues { it.value.size }}, in the " +
                "relay ${inRelay.mapValues { it.value.size }}; seen copies before ${counts(countsBefore)}, after " +
                "${counts(bob.metrics.seenCopyCounts())}; sealed-again steps before $stepsBefore, after ${bob.pipeline().sealedAgainSteps}",
        )
        assertTrue("a re-seal of $holdIds is in the relay beside the captured ones: ${diagnosis()}", inRelay == captured)
        assertTrue("not every captured G2 seal of $holdIds opened FRESH at bob: ${diagnosis()}", opened)
        val acked = flow.withinMinutes(RE_ANSWER_MINUTES) { holdIds.all { tickUnderD(it) } } != null
        flow.mark("acked")
        assertTrue("not every ✓✓ of $holdIds reached alice under her declared session: ${diagnosis()}", acked)
        println("Swept re-seal: minutes ${flow.minutes}")
        flow.end(atLeast = CHATS + extra + 2 * TURNS)
        return true
    }

    /**
     * The three-DM case's extra DMs, by the relay alone (a radio link would carry G2's copies to Bob at once): their first
     * copies go out once, and every ✓✓ of Bob's for them is held at the relay until G2 has run.
     */
    private suspend fun sendExtras(extra: Int) {
        holdBobsTicks = true
        val bodies = (2..extra + 1).map { "$BACK $it" }
        bodies.forEach { assertTrue(alice.sendDm(bob, it)) }
        extras = bodies.map { alice.ownMessageId(alice.dmWith(bob), it) }
        extras.forEach { firsts[it] = checkNotNull(alice.custodied(it)) { "alice's custody holds no copy of $it" }.signed }
        val held = flow.withinMinutes(RE_ANSWER_MINUTES) { bodies.all { bob.count(alice, it) > 0 } } != null
        flow.mark("extras held at bob")
        assertTrue("bob never got the extra DMs by the relay: ${diagnosis()}", held)
    }

    /**
     * Turns by radio under D, enough for Bob to mint past his per-session cap of epochs, the radio losing every copy of the
     * held ids from Alice; Bob's custody forgets them first; then Bob's retention sweep. None of
     * his own epochs a G2 copy names is left after it.
     */
    private suspend fun sweepPastThem() {
        // Bob's custody alone: Alice's own frames stay hers, as a phone's always do (the radio already loses her copies).
        bob.forgetCustody { it in holdIds }
        val epochsAtG2 = bobEpochsOfD()
        lab.link(alice, bob) { alice.transport.lossy(bob.transport) { WireCodec.decodeEnvelope(it.signed)?.id in holdIds } }
        repeat(TURNS) { i ->
            assertTrue(alice.sendDm(bob, "turn $i"))
            lab.await(1) { bob.count(alice, "turn $i") }
            assertTrue(bob.sendDm(alice, "reply $i"))
            lab.await(1) { alice.count(bob, "reply $i") }
        }
        lab.unlink(alice, bob)
        val epochsAfterTurns = bobEpochsOfD()
        (ratchetSessionsField.get(bob) as app.getknit.knit.mesh.crypto.ratchet.RatchetSessions).sweep(bob.now())
        val epochsSwept = bobEpochsOfD()
        val named = copies.map { it.pe }.toSet()
        flow.mark("swept")
        println(
            "Swept re-seal: ids $holdIds; bob's epochs of D at G2 $epochsAtG2, after $TURNS turns $epochsAfterTurns, after the " +
                "sweep $epochsSwept; G2's copies $copies",
        )
        assertTrue(
            "bob still holds an epoch of his own a G2 copy names: named $named, held $epochsSwept; ${diagnosis()}",
            named.isNotEmpty() && named.none { it in epochsSwept },
        )
    }

    /**
     * Whether Alice holds Bob's ✓✓ for [id] under her declared session: his receipt for it, his ledger's newest ✓✓ for it
     * filed under D's root tag, and her pipeline's note of that very frame's open naming the same tag.
     */
    private suspend fun tickUnderD(id: String): Boolean {
        if (!alice.receiptPlanes(id).containsKey(bob.nodeId)) return false
        val (receipt, tag) = bob.dmReceiptOf(alice, id) ?: return false
        return tag == declaredTag() && alice.openedUnderTag(receipt) == tag
    }

    /**
     * Releases every push of either side the relay holds that the case lets go. While Bob's ✓✓ for the extras are held, a
     * push of his the openers can't read yet (a scope whose root isn't exported yet) waits until it can be read.
     */
    suspend fun release() {
        if (holdIds.isEmpty()) return
        val openers = openers(alice, bob)
        spool.releasePushes(alice.name) { scopeHex, data ->
            openers[scopeHex]?.invoke(data)?.let { (env, signed) -> !heldOfAlice(env, signed) } == true
        }
        // Bob's are judged first (a ✓✓'s content takes a peek, which suspends), then exactly those blobs go: one pushed since
        // waits for the next poll's judgement.
        var ticks = 0
        val go =
            spool
                .heldPushesOf(bob.name)
                .filter { (scopeHex, data) ->
                    val opened = openers[scopeHex]?.invoke(data)
                    val held =
                        when {
                            opened == null -> holdBobsTicks
                            opened.first.id in holdIds -> true
                            else -> holdBobsTicks && acksAnExtra(opened.first).also { if (it) ticks++ }
                        }
                    !held
                }.map { it.second }
        spool.releasePushes(bob.name) { _, data -> go.any { it === data } }
        ticksHeld = ticks
    }

    /**
     * Whether Bob's frame [env] is a ✓✓ acking one of the extra DMs: opened as Alice would open it (a peek of her ratchet,
     * committing nothing), its acked ids read from its content. Known by what it is, not by when Bob's ledger files it: the
     * ledger is written after the tick is originated (`InboundPipeline`'s `originateTick`, then `dmReAcks.record`), so a
     * push can reach the relay first. A frame Alice can't open goes: Bob's ✓✓ is an answer sealed inside the session the
     * extra came under and carries no init of his, so a refusal of it comes from state that only moves forward (a dropped
     * session, a retired epoch), and an answer Alice can't open now never opens later.
     */
    private suspend fun acksAnExtra(env: RelayEnvelope): Boolean {
        if (env.senderId != bob.nodeId || env.recipientId != alice.nodeId) return false
        val enc = WireCodec.decodeChecked<ChatContent>(env.payload)?.enc ?: return false
        val header = enc.r ?: return false
        val ik =
            alice.peers
                .find(bob.nodeId)
                ?.pubKey
                ?.let { PublicKeyBundle.decode(it) }
                ?.dhPublicKey() ?: return false
        val aad = MessageCrypto.header(env.id, env.senderId, env.sentAt, alice.nodeId)
        val nonce = enc.nonce.takeIf { enc.v == EncEnvelope.VERSION_RATCHET }
        val ratchet = ratchetSessionsField.get(alice) as app.getknit.knit.mesh.crypto.ratchet.RatchetSessions
        val opened =
            ratchet.peekOpen(alice.nodeId, bob.nodeId, ik, header, nonce, enc.ct, aad, alice.now(), env.sentAt)
                as? RatchetEngine.OpenOutcome.Opened ?: return false
        val content =
            if (enc.v == EncEnvelope.VERSION_DM_V3) MessageContentV2.decode(opened.plaintext) else MessageContent.decode(opened.plaintext)
        val acked = listOfNotNull(content?.ack) + content?.acks.orEmpty()
        return acked.any { it in extras }
    }

    /**
     * Alice's copy of a held id stays held: an original (or a pair-scope copy, its opener giving no bytes) for good, a re-seal
     * until G2 has run.
     */
    private fun heldOfAlice(
        env: RelayEnvelope,
        signed: ByteArray?,
    ): Boolean {
        if (env.id !in holdIds || env.senderId != alice.nodeId) return false
        return signed == null || signed.contentEquals(firsts[env.id]) || holdReSeals
    }

    /** One held re-seal of a held id: its id, its scope, the header's epochs (`pe` is Bob's epoch it is sealed against), its bytes' hex. */
    private data class HeldCopy(
        val id: String,
        val scope: String,
        val se: Int,
        val pe: Int,
        val n: Int,
        val key: String,
    ) {
        override fun toString(): String = "$id se=$se pe=$pe n=$n in $scope"
    }

    /** Alice's re-seals of the held ids that the relay holds now: other bytes than custody's first, in a DM scope. */
    private suspend fun heldReSeals(): List<HeldCopy> {
        val openers = openers(alice, bob)
        return spool
            .heldPushesOf(alice.name)
            .mapNotNull { (scopeHex, data) ->
                val (env, signed) = openers[scopeHex]?.invoke(data) ?: return@mapNotNull null
                if (env.senderId != alice.nodeId || !isReSeal(env.id, signed)) return@mapNotNull null
                val r = WireCodec.decodeChecked<ChatContent>(env.payload)?.enc?.r ?: return@mapNotNull null
                HeldCopy(env.id, scopeHex, r.se, r.pe, r.n, hex(checkNotNull(signed)))
            }.distinct()
    }

    /** Whether [signed] is a re-seal of held id [id]: bytes, other than custody's first. */
    private fun isReSeal(
        id: String,
        signed: ByteArray?,
    ): Boolean {
        val first = firsts[id] ?: return false
        return signed != null && !signed.contentEquals(first)
    }

    /** Every re-seal of held id [id] Alice put in the relay, stored or still held, by its bytes' hex. */
    private suspend fun reSealKeysInRelay(id: String): Set<String> {
        val openers = openers(alice, bob)
        val stored =
            openers.flatMap { (scopeHex, open) -> spool.pushedTo(scopeHex).mapNotNull { blob -> spool.pushedData[blob]?.let(open) } }
        val held = spool.heldPushesOf(alice.name).mapNotNull { (scopeHex, data) -> openers[scopeHex]?.invoke(data) }
        return (stored + held)
            .filter { (env, signed) -> env.id == id && env.senderId == alice.nodeId && isReSeal(id, signed) }
            .mapNotNull { (_, signed) -> signed?.let(::hex) }
            .toSet()
    }

    /** D as Bob holds it: flagged, added since the loss. */
    private suspend fun bobsD(): Session? =
        bob
            .sessionSetWith(alice)
            ?.set
            ?.sessions
            .orEmpty()
            .firstOrNull { it.flagged && it.id !in drawn.before }

    private suspend fun declaredTag(): Long? = bobsD()?.rootTag

    /** Bob's own epochs of D, newest first. */
    private suspend fun bobEpochsOfD(): List<Int> {
        val d = bobsD()?.id ?: return emptyList()
        return bob.db
            .ratchetDao()
            .setLocalEpochsNewestFirst(alice.nodeId)
            .filter { SessionId.of(it.sessionId) == d }
            .map { it.epoch }
    }

    /** The aid's notes for [id] at Bob, oldest first. */
    private fun notesFor(id: String): List<InboundPipeline.SealedAgainNote> =
        bob
            .pipeline()
            .sealedAgainNotes
            .let { synchronized(it) { it.toList() } }
            .filter { it.frameId == id }

    /** The aid's notes for [id] whose copy the ratchet stepped as a fresh seal. */
    private fun freshNotes(id: String): Int = notesFor(id).count { it.outcome == FRESH_OUTCOME && it.peek == OPENED_PEEK }

    /** The aid's outcomes per held id: path, outcome and peek of each note. */
    private fun outcomes(): Map<String, List<String>> =
        holdIds.associateWith { id -> notesFor(id).map { "${it.path} ${it.outcome} ${it.peek}" } }

    private fun counts(c: app.getknit.knit.mesh.MeshMetrics.SeenCopyCounts): String =
        "queued ${c.queued} checked ${c.checked} dropped ${c.dropped} notSet ${c.notSet}"

    private suspend fun diagnosis(): String =
        "minutes ${flow.minutes}; receipts ${holdIds.associateWith { alice.receiptPlanes(it) }}; ledger " +
            "${holdIds.associateWith { bob.dmReceiptOf(alice, it) }}, D's tag ${declaredTag()}; notes ${outcomes()}; " +
            "held ${heldReSeals()}; G2's copies $copies; bob's ✓✓ held for the extras at the last poll $ticksHeld; seen copies " +
            "${counts(bob.metrics.seenCopyCounts())}; bob's epochs of D ${bobEpochsOfD()}; alice's set " +
            "${alice.sessionSetWith(bob)?.set}; bob's side: ${bobSide(alice, bob)}\n${lab.report(listOf(alice, bob))}"
}

/**
 * The sealed-again aid's notes kept for one case's ids alone: installed in place of Bob's pipeline's list (a lab aid, read
 * by nothing that decides), so the aid's cap holds only the case's copies and a burst of other held DMs' copies can't push
 * them out between two polls.
 */
private class CaseNotes(
    private val ids: () -> Set<String>,
) : ArrayList<InboundPipeline.SealedAgainNote>() {
    override fun add(element: InboundPipeline.SealedAgainNote): Boolean = element.frameId in ids() && super.add(element)

    companion object {
        private val field: java.lang.reflect.Field =
            InboundPipeline::class.java.getDeclaredField("sealedAgainNotes").apply { isAccessible = true }

        /** Puts a list keeping only [ids]' notes in place of [node]'s pipeline's. */
        fun install(
            node: LabNode,
            ids: () -> Set<String>,
        ) = field.set(node.pipeline(), java.util.Collections.synchronizedList(CaseNotes(ids)))
    }
}

/** The epoch-sweep cases' turns by radio under the declared session: past Bob's per-session cap of 16 epochs, with room. */
private const val TURNS = 20

/** The aid's peek for a copy that opened. */
private const val OPENED_PEEK = "OPENED"

/**
 * The late-init case's steps (see its test): Alice's late plain init P beside her confirmed declaration D at Bob, her clock
 * stepped back between them. Every wait moves the clock past each minute, ticks both sides and runs the relay control,
 * which holds Alice's copies of "back" (her original under P, G2's re-seals under D) until each is meant to go.
 */
@Suppress("TooManyFunctions") // one route's steps and the reads that judge them
private class MirrorFlow(
    private val lab: MeshLab,
    private val spool: FakeSpool,
    private val alice: LabNode,
    private val bob: LabNode,
    private val before: List<SessionId>,
) {
    private lateinit var back: String
    private lateinit var first: ByteArray
    private var holdOriginals = true
    private var holdReSeals = true
    private val steps = LinkedHashMap<String, Long>()
    private var start = 0L

    /** The case; null when P's id drew the larger of the two, and the pair is set aside. */
    suspend fun run(): Boolean? {
        spool.holdPushes(alice.name)
        bob.pipeline().recordSealedAgain = true
        start = lab.clock.now()
        assertTrue(alice.sendDm(bob, BACK))
        back = alice.ownMessageId(alice.dmWith(bob), BACK)
        first = checkNotNull(alice.custodied(back)) { "alice's custody holds no copy of $back" }.signed
        CaseNotes.install(bob) { setOf(back) }
        val p =
            checkNotNull(aliceSessions().singleOrNull { it.ours && !it.flagged }) { "alice minted no one plain init: ${aliceSessions()}" }
        val d = declare(p)
        if (p.id > d.id) return null
        lateInit(p, d)
        sealsUnderD(p, d)
        println(
            "Late init: P ${p.id} at ${p.initAt}, D ${d.id} at ${d.initAt}; bob's sessions " +
                "${bobSessions().map { "${it.id}:${it.state}" }}; ledger ${bob.dmReceiptOf(alice, back)}; the aid's outcomes for " +
                "$back ${notes().map { "${it.path} ${it.outcome} ${it.peek}" }}; steps $steps",
        )
        end()
        return true
    }

    /**
     * Alice's clock steps back past θ (`StampSource.STEP_BACK_MS`), and a radio link carries Bob's frames to her while losing
     * every copy of "back" toward him (custody's serve included): Bob writes twice more under his old session, so with the
     * fresh DM three ids she can't open, and she declares D, stamped before P. Returns D once it is confirmed; the link is
     * down again.
     */
    private suspend fun declare(p: Session): Session {
        lab.clock.skew(alice.name, -CLOCK_STEP_BACK_MS)
        lab.link(alice, bob) { alice.transport.lossy(bob.transport) { it.idIs(back) } }
        assertTrue(bob.sendDm(alice, STILL_HERE))
        assertTrue(bob.sendDm(alice, ONCE_MORE))
        var d: Session? = null
        val minted =
            withinMinutes(OLD_SMALLER_MINUTES) {
                d = aliceSessions().firstOrNull { it.ours && it.flagged }
                d != null
            } != null
        mark("declared")
        assertTrue("alice never minted her declaration: ${diagnosis(p, d)}", minted)
        val declared = checkNotNull(d)
        assertTrue(
            "the clock step didn't put D's stamp before P's: ${diagnosis(p, declared)}",
            (declared.initAt ?: Long.MAX_VALUE) < (p.initAt ?: Long.MIN_VALUE),
        )
        val confirmed =
            withinMinutes(OLD_SMALLER_MINUTES) { aliceSet()?.let { it.declared == null && it.declaredSentAt != null } == true } != null
        mark("confirmed")
        lab.unlink(alice, bob)
        assertTrue("alice's declaration was never confirmed: ${diagnosis(p, declared)}", confirmed && bobHolds(declared.id))
        assertFalse("bob added P before it was served late: ${diagnosis(p, declared)}", bobHolds(p.id))
        return declared
    }

    /** P served late: Alice's original copies of "back" go, G2's re-seals under D stay held; Bob adds P live and moves to it. */
    private suspend fun lateInit(
        p: Session,
        d: Session,
    ) {
        // G2's re-seal of "back" under D held first, so a deferred G2 can't find "back" already acked by the ✓✓ under P.
        val g2Held = withinMinutes(RE_ANSWER_MINUTES) { heldReSealOfBack() } != null
        mark("g2 held")
        assertTrue("G2's re-seal of $back under D never reached the relay's hold: ${diagnosis(p, d)}", g2Held)
        holdOriginals = false
        val live = withinMinutes(RE_ANSWER_MINUTES) { bobSession(p.id)?.state == SessionState.LIVE } != null
        mark("p live at bob")
        assertTrue("bob never added P live, (e′) or another rule took it: ${diagnosis(p, d)}", live && bobHolds(d.id))
        val pTag = checkNotNull(bobSession(p.id)).rootTag
        val movedToP =
            withinMinutes(RE_ANSWER_MINUTES) {
                alice.receiptPlanes(back).containsKey(bob.nodeId) && bob.dmReceiptOf(alice, back)?.second == pTag
            } != null
        mark("bob's tick under p")
        assertTrue("bob's ✓✓ for $back never went under P (his send session): ${diagnosis(p, d)}", movedToP && bobHolds(d.id))
    }

    /** Alice keeps sealing under D: G2's held re-seals go and a new DM goes under D; Bob answers both and never drops D. */
    private suspend fun sealsUnderD(
        p: Session,
        d: Session,
    ) {
        val receiptBefore = bob.dmReceiptOf(alice, back)?.first
        holdReSeals = false
        spool.releasePushes(alice.name)
        assertTrue(alice.sendDm(bob, AFTER_P))
        val afterP = alice.ownMessageId(alice.dmWith(bob), AFTER_P)
        assertTrue("alice's DM after P didn't go under D: ${diagnosis(p, d)}", sealedUnder(afterP) == d.id)
        val answered = withinMinutes(OLD_SMALLER_MINUTES) { bob.count(alice, AFTER_P) > 0 && reAnswered(receiptBefore) } != null
        mark("answered")
        assertTrue("G2's copy under D, its ✓✓, or the DM after P never arrived: ${diagnosis(p, d)}", answered)
        assertTrue("bob dropped D: ${diagnosis(p, d)}", bobHolds(d.id) && droppedLines(d).isEmpty())
    }

    /** Bob's test took G2's copy of "back" as FRESH, and Alice opened the newer ✓✓ it drew (other than [receiptBefore]). */
    private fun reAnswered(receiptBefore: String?): Boolean {
        val receipt = bob.dmReceiptOf(alice, back)?.first ?: return false
        return notes().any { it.outcome == FRESH_OUTCOME } && receipt != receiptBefore && alice.openedUnderTag(receipt) != null
    }

    /** Whether the relay holds a re-seal of "back" of Alice's: her signed copy under the id, other bytes than custody's first. */
    private suspend fun heldReSealOfBack(): Boolean {
        val openers = openers(alice, bob)
        return spool.heldPushesOf(alice.name).any { (scopeHex, data) ->
            openers[scopeHex]?.invoke(data)?.let { (env, signed) ->
                env.id == back && env.senderId == alice.nodeId && signed != null && !signed.contentEquals(first)
            } == true
        }
    }

    /** Releases Alice's held pushes the relay control lets go: anything identified that is not a copy of "back" still held. */
    private suspend fun pump() {
        val openers = openers(alice, bob)
        spool.releasePushes(alice.name) { scopeHex, data ->
            openers[scopeHex]?.invoke(data)?.let { (env, signed) -> !held(env, signed) } ==
                true
        }
    }

    /** Whether Alice's copy stays held: her original of "back" while originals are, a re-seal of it while re-seals are. */
    private fun held(
        env: RelayEnvelope,
        signed: ByteArray?,
    ): Boolean {
        if (env.id != back || env.senderId != alice.nodeId) return false
        val original = signed?.contentEquals(first) ?: true
        return if (original) holdOriginals else holdReSeals
    }

    /**
     * The case's end: the whole oracle but the one-session agreement (`assertConverged(sessions = false)`). The session-set
     * contract §13's clock-step split (revisions 5 and 147) is its end state, Alice sealing under D and Bob under P, so
     * their active sessions differ. In that check's place: every chat opens at both, none is missing, and each side's send
     * session (read from the header of its last DM) is held by the other (property 2). Both send sessions are printed.
     */
    private suspend fun end() {
        lab.link(alice, bob)
        assertTrue(bob.sendDm(alice, WELCOME_BACK))
        assertTrue(alice.sendDm(bob, ON_THE_RELAY))
        val agreed = withinMinutes(OLD_SMALLER_MINUTES) { chatsAgree(alice, bob) && missing().isEmpty() } != null
        assertTrue(
            "not every chat opened at both (missing ${missing()}):\n${chatStates(spool, alice, bob)}\n${lab.report(listOf(alice, bob))}",
            agreed,
        )
        lab.assertConverged(
            listOf(alice, bob),
            atLeast = MIRROR_CHATS.size,
            timeoutMs = MeshLab.SPOOL_AWAIT_MS,
            sessions = false,
            conversation = dmThreadOf(alice, bob),
        )
        val alicesSend = sealedUnder(alice, bob, alice.ownMessageId(alice.dmWith(bob), ON_THE_RELAY))
        val bobsSend = sealedUnder(bob, alice, bob.ownMessageId(bob.dmWith(alice), WELCOME_BACK))
        val held = "alice's ${aliceSessions().map { "${it.id}:${it.state}" }}, bob's ${bobSessions().map { "${it.id}:${it.state}" }}"
        println("Late init, the clock-step split: alice sends under $alicesSend, bob under $bobsSend; held $held")
        assertTrue("alice's send session $alicesSend is not held by bob: $held", alicesSend != null && bobHolds(alicesSend))
        assertTrue(
            "bob's send session $bobsSend is not held by alice: $held",
            bobsSend != null && aliceSessions().any { it.id == bobsSend },
        )
    }

    /** The case's chats either side doesn't hold, by body. */
    private suspend fun missing(): Map<String, List<String>> =
        listOf(alice to bob, bob to alice)
            .associate { (node, peer) ->
                val held = node.decrypted(node.dmWith(peer)).map { it.second }.toSet()
                node.name to MIRROR_CHATS.filter { it !in held }
            }.filterValues { it.isNotEmpty() }

    private suspend fun aliceSet(): PeerSessions? = alice.sessionSetWith(bob)?.set

    private suspend fun aliceSessions(): List<Session> = aliceSet()?.sessions.orEmpty()

    private suspend fun bobSessions(): List<Session> =
        bob
            .sessionSetWith(alice)
            ?.set
            ?.sessions
            .orEmpty()

    private suspend fun bobSession(id: SessionId): Session? = bobSessions().firstOrNull { it.id == id }

    private suspend fun bobHolds(id: SessionId): Boolean = bobSession(id) != null

    /** The session Alice's custody copy of [id] rides, read from its header against her own epochs. */
    private suspend fun sealedUnder(id: String): SessionId? = sealedUnder(alice, bob, id)

    /** The session [author]'s custody copy of its DM [id] to [peer] rides, read from its header against its own epochs. */
    private suspend fun sealedUnder(
        author: LabNode,
        peer: LabNode,
        id: String,
    ): SessionId? {
        val env = author.custodied(id)?.let { WireCodec.decodeEnvelope(it.signed) } ?: return null
        val r = WireCodec.decodeChecked<ChatContent>(env.payload)?.enc?.r ?: return null
        return author.db
            .ratchetDao()
            .setLocalEpochsNewestFirst(peer.nodeId)
            .firstOrNull { it.pub.contentEquals(r.ek) }
            ?.let { SessionId.of(it.sessionId) }
    }

    private fun notes(): List<InboundPipeline.SealedAgainNote> =
        bob
            .pipeline()
            .sealedAgainNotes
            .let { synchronized(it) { it.toList() } }
            .filter { it.frameId == back }

    private fun droppedLines(d: Session): List<String> =
        ShadowLog.getLogs().map { it.msg }.filter { "dropped session" in it && alice.nodeId in it && d.id.toString().take(SHORT_ID) in it }

    private suspend fun diagnosis(
        p: Session,
        d: Session?,
    ): String =
        "steps $steps; P ${p.id} at ${p.initAt}, D ${d?.id} at ${d?.initAt}; alice's set ${aliceSet()}; bob's sessions " +
            "${bobSessions().map { "${it.id}:${it.state}:${it.flagged}:${it.id in before}" }}; ledger ${bob.dmReceiptOf(alice, back)}; " +
            "receipts ${alice.receiptPlanes(back)}; the aid's outcomes ${notes().map { "${it.path} ${it.outcome} ${it.peek}" }}; " +
            "held ${spool.heldPushesOf(alice.name).size}\n${lab.report(listOf(alice, bob))}"

    private fun mark(step: String) {
        steps[step] = (lab.clock.now() - start) / UNMARKED_MINUTE_MS
    }

    private suspend fun withinMinutes(
        bound: Int,
        met: suspend () -> Boolean,
    ): Int? =
        (0..bound).firstOrNull { minute ->
            if (minute > 0) {
                lab.clock.advance(PAST_THE_MINUTE_MS)
                bob.tick()
                alice.tick()
            }
            // lab-lint: allow dropped-await-result — the wait is the predicate: its result picks the minute, and every caller asserts that
            lab.tryAwait(1, timeoutMs = PER_MINUTE_WAIT_MS) {
                pump()
                alice.manager.refreshRelays()
                bob.manager.refreshRelays()
                if (met()) 1 else 0
            }
        }
}

/** An opener per DM scope either side derives with the other, and the pair scope (whose opener gives no bytes). */
private suspend fun openers(
    alice: LabNode,
    bob: LabNode,
): Map<String, (ByteArray) -> Pair<RelayEnvelope, ByteArray?>?> {
    val (pairScope, openPair) = alice.pairScopeOpener(bob)
    val dm =
        (alice.dmScopeKeysWith(bob) + bob.dmScopeKeysWith(alice)).associate { (scopeId, keys) ->
            hex(scopeId) to { blob: ByteArray ->
                runCatching { ScopeCrypto.open(keys, scopeId, blob) }
                    .getOrNull()
                    ?.let { unsealed -> WireCodec.decodeEnvelope(unsealed.signed)?.let { it to unsealed.signed } }
            }
        }
    return dm + (pairScope to { blob: ByteArray -> openPair(blob)?.let { it to null } })
}

/** The late-init case's step back of Alice's clock: past θ (`StampSource.STEP_BACK_MS`, 10 s), well inside any floor. */
private const val CLOCK_STEP_BACK_MS = 120_000L

/** The late-init case's third DM of Bob's under his lost session, and Alice's DM under D after P. */
private const val ONCE_MORE = "once more"
private const val AFTER_P = "after p"

/** The late-init case's end: a DM each way over the link, and every chat it must hold at both. */
private const val WELCOME_BACK = "welcome back"
private const val ON_THE_RELAY = "on the relay"
private val MIRROR_CHATS = listOf("hello", "hi", FRESH, BACK, STILL_HERE, ONCE_MORE, AFTER_P, WELCOME_BACK, ON_THE_RELAY)

/** How many characters of a session id a log line prints. */
private const val SHORT_ID = 8

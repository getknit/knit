package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.HeldReseals
import app.getknit.knit.mesh.ResealRuns
import app.getknit.knit.mesh.ResetReseal
import app.getknit.knit.mesh.SeenSet
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

/**
 * A re-seal both live passes missed, held for the link (#434, ADR 2026-10.dmgw's 2026-12-29 amendment; `HeldReseals`).
 * Every custody keeps the first bytes under a frame id, so a contact who missed the reset's re-seal and its second pass 11
 * min on is served only the original, sealed under the session its loss took. The sender keeps each re-seal byte for
 * byte and sends it point to point the next time that contact links to it. The set pair's own case is
 * `ResealCopyCountLabTest.aReSealBothPassesOfWhichMissedThePeerReachesItOnTheRadio`; these are the rest of the design
 * pass's list: the classical pair release builds run, a pair linked at neither pass, a restart between the passes and the
 * link, a link that stays up, a carrier's original beside the held copy, the peer's loss count, the block and deletes, a
 * copy past custody's day, and a sender whose clock runs ahead.
 *
 * Every node is built without a board: a compact LoRa DM is sealed to the identity, not the session, and would carry the
 * DM past the radios' loss.
 */
@RunWith(RobolectricTestRunner::class)
class HeldResealLabTest {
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

    /** A pair that met over a link and exchanged a DM each way, still linked: a set pair, or a [classical] one. */
    private suspend fun talkingPair(classical: Boolean): Pair<LabNode, LabNode> {
        val alice = newNode("alice", classical)
        val bob = newNode("bob", classical)
        lab.link(alice, bob)
        lab.awaitAcquainted(alice, bob)
        if (!classical) {
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
        }
        assertTrue(alice.sendDm(bob, "hello"))
        lab.await(1) { bob.count(alice, "hello") }
        assertTrue(bob.sendDm(alice, "hi"))
        lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
        return alice to bob
    }

    private suspend fun newNode(
        name: String,
        classical: Boolean,
    ): LabNode = (if (classical) lab.node(name, board = false) else lab.pqNode(name)).apply { setDisplayName(name) }

    /** [node] restored from a backup of itself, its restore finished. */
    private suspend fun restore(node: LabNode) {
        node.restoreFromBackup()
        lab.await(1) { if (node.settings.restorePending.first()) 0 else 1 }
    }

    /** The held re-seals [alice] keeps for [bob], by DM id, each with its seal order. */
    private suspend fun heldSeals(
        alice: LabNode,
        bob: LabNode,
    ): Map<String, Long> = alice.manager.heldResealsTo(bob.nodeId).associate { it.messageId to it.sealSeq }

    /**
     * Alice writes [texts] while away from Bob, who restores, so every copy sealed before is one he can no longer open. Bob's
     * loss then reaches Alice over the link [hears] makes (Bob's own, or a carrier's), which loses on the air every copy of
     * those DMs toward Bob ([hears] arms that loss with the frames `isOurs` names before the link lists), and Alice's re-seal
     * of them goes, then its second pass 11 min on: both lost. Answers the DMs' ids. [heard] says Alice has taken Bob's loss.
     */
    private suspend fun missBothPasses(
        alice: LabNode,
        bob: LabNode,
        texts: List<String>,
        hears: suspend (isOurs: (WireEnvelope) -> Boolean) -> Unit,
        heard: suspend () -> Boolean,
        // How long each step may take: a batch of 50 seals is slow under the chaos sweep's stalls.
        waitMs: Long = MeshLab.AWAIT_MS,
    ): List<String> {
        texts.forEach { assertTrue(alice.sendDm(bob, it)) }
        val ids = texts.map { alice.ownMessageId(alice.dmWith(bob), it) }
        restore(bob)
        hears { w -> WireCodec.decodeEnvelope(w.signed)?.id in ids }
        assertTrue(
            "alice never took bob's loss",
            lab.tryAwait(1, timeoutMs = waitMs) {
                bob.tick()
                if (heard()) 1 else 0
            },
        )
        // The reset's re-seal, held for the link: one copy of each DM it sealed, a set run's newest batch at most.
        val sealed = minOf(ids.size, ResealRuns.BATCH)
        assertTrue(
            "alice's re-seal never went: held ${heldSeals(alice, bob)}",
            lab.tryAwait(1, timeoutMs = waitMs) { if (heldSeals(alice, bob).keys.count { it in ids } >= sealed) 1 else 0 },
        )
        val first = heldSeals(alice, bob).filterKeys { it in ids }
        // lab-lint: allow clock-jump-over-48h — one 11 min step, the second pass's due time
        lab.clock.advance(ResetReseal.SECOND_PASS_MS)
        assertTrue(
            "the second pass never went: held ${heldSeals(alice, bob)}, first $first",
            lab.tryAwait(1, timeoutMs = waitMs) {
                alice.tick()
                val now = heldSeals(alice, bob)
                if (first.all { (id, seq) -> (now[id] ?: 0L) > seq }) 1 else 0
            },
        )
        texts.forEach { assertEquals("bob read none of it", 0, bob.count(alice, it)) }
        return ids
    }

    /** [missBothPasses] on a direct link between [alice] and [bob], lossy for the DMs' copies, linked at the end. */
    private suspend fun missBothPassesLinked(
        alice: LabNode,
        bob: LabNode,
        texts: List<String>,
        classical: Boolean,
        waitMs: Long = MeshLab.AWAIT_MS,
    ): List<String> {
        lab.unlink(alice, bob)
        val rootBefore = alice.rootTagFor(bob)
        val heardBefore = alice.metrics.keys().dmLossesHeard
        return missBothPasses(
            alice,
            bob,
            texts,
            hears = { isOurs -> lab.link(alice, bob) { alice.transport.lossy(bob.transport, isOurs) } },
            heard = { if (classical) alice.rootTagFor(bob) != rootBefore else alice.metrics.keys().dmLossesHeard > heardBefore },
            waitMs = waitMs,
        )
    }

    /** Clears Alice's loss toward Bob and takes the link down, then brings it back once the routers' window has passed. */
    private suspend fun relinkPastTheWindow(
        alice: LabNode,
        bob: LabNode,
    ) {
        alice.transport.lossy(bob.transport)
        lab.unlink(alice, bob)
        // lab-lint: allow clock-jump-over-48h — one 10 min step, the routers' dedup window
        lab.clock.advance(SeenSet.DEFAULT_TTL_MS)
        lab.link(alice, bob)
    }

    /** Waits until [bob] holds every one of Alice's DMs [texts], both ticking. */
    private suspend fun awaitRead(
        alice: LabNode,
        bob: LabNode,
        texts: List<String>,
        waitMs: Long = MeshLab.AWAIT_MS,
    ) {
        assertTrue(
            "bob never read ${texts.filter { bob.count(alice, it) == 0 }}: held " +
                "${alice.manager.heldResealsTo(bob.nodeId).map { "${it.sealSeq}@${it.rootTag}/${it.attempts}" }}, " +
                "sent ${alice.metrics.seals().heldResealsSent}, drops at bob ${bob.metrics.frames().dropsByReason}, " +
                "alice's waits ${alice.db.messageDao().resendWaits().map { "${it.kind}:${it.ids.split(',').size}" }}, " +
                "run going ${alice.manager.resealRunGoing(bob.nodeId)}, alice's set ${alice.sessionSetWith(bob)?.set}, " +
                "bob's set ${bob.sessionSetWith(alice)?.set}\n" +
                ShadowLog
                    .getLogs()
                    .filter { "re-seal" in it.msg || "session set" in it.msg || "held" in it.msg }
                    .takeLast(LOG_LINES)
                    .joinToString("\n") { "  ${it.tag}: ${it.msg}" },
            lab.tryAwait(texts.size, timeoutMs = waitMs) {
                alice.tick()
                bob.tick()
                texts.count { bob.count(alice, it) > 0 }
            },
        )
    }

    /** Release builds' case: the classical twin of the set pair's (scenario 2). */
    @Test
    fun aClassicalReSealBothPassesMissedReachesThePeerAtItsNextLink() =
        runBlocking {
            val (alice, bob) = talkingPair(classical = true)
            missBothPassesLinked(alice, bob, listOf("u"), classical = true)
            relinkPastTheWindow(alice, bob)
            awaitRead(alice, bob, listOf("u"))
            lab.assertConverged(listOf(alice, bob), atLeast = 3, conversation = dmThreadOf(alice, bob))
        }

    /**
     * Alice and Bob linked at neither pass (scenario 3): Carol sits between them, holding u's original, and every copy of u
     * she hands Bob is lost, the original her custody serves and Alice's re-seals she relays alike. Alice and Bob then link.
     */
    @Test
    fun aReSealSentWhileNeitherPhoneWasLinkedReachesThePeerAtTheLink() =
        runBlocking { behindACarrier(classical = false, restartAlice = false) }

    /** Scenario 4: as [aReSealSentWhileNeitherPhoneWasLinkedReachesThePeerAtTheLink], a classical pair, and Alice's process
     * dies and comes back between the second pass and the link, with no relay: the held copy is read back from disk. */
    @Test
    fun aHeldReSealOutlivesItsSendersRestartWithNoRelay() = runBlocking { behindACarrier(classical = true, restartAlice = true) }

    private suspend fun behindACarrier(
        classical: Boolean,
        restartAlice: Boolean,
    ) {
        val (alice, bob) = talkingPair(classical)
        val carol = newNode("carol", classical = true)
        lab.unlink(alice, bob)
        lab.link(alice, carol)
        lab.awaitAcquainted(alice, carol)
        val rootBefore = alice.rootTagFor(bob)
        val heardBefore = alice.metrics.keys().dmLossesHeard
        missBothPasses(
            alice,
            bob,
            listOf("u"),
            hears = { isOurs ->
                // Carol holds u's original before Bob's loss reaches anyone: her custody keeps those bytes under the id.
                lab.await(1) { if (carol.custodyIds().any { it == alice.ownMessageId(alice.dmWith(bob), "u") }) 1 else 0 }
                lab.link(carol, bob) { carol.transport.lossy(bob.transport, isOurs) }
            },
            heard = { if (classical) alice.rootTagFor(bob) != rootBefore else alice.metrics.keys().dmLossesHeard > heardBefore },
        )
        lab.unlink(carol, bob)
        lab.unlink(alice, carol)
        if (restartAlice) alice.restart()
        assertEquals("u is still held", 1, heldSeals(alice, bob).size)
        // lab-lint: allow clock-jump-over-48h — one 10 min step, the routers' dedup window
        lab.clock.advance(SeenSet.DEFAULT_TTL_MS)
        lab.link(alice, bob)
        awaitRead(alice, bob, listOf("u"))
        lab.assertConverged(listOf(alice, bob), atLeast = 3, conversation = dmThreadOf(alice, bob))
    }

    /**
     * A link that stays up (Bluetooth's) and loses the held copy as it loses both passes (scenario 5). The loss clears; inside
     * the back-off nothing more goes, and past it the copy lands. The lab's loss leaves the link's crossing memo unmarked,
     * so this proves the back-off alone; that its first step outlasts the memo's window is `HeldResealsTest`'s.
     */
    @Test
    fun aLinkThatStaysUpGetsTheLostCopyAgainPastTheBackOff() =
        runBlocking {
            val (alice, bob) = talkingPair(classical = false)
            missBothPassesLinked(alice, bob, listOf("u"), classical = false)
            alice.transport.lossy(bob.transport)
            val sent = alice.metrics.seals().heldResealsSent
            assertTrue("the second pass's copy went on the link it was sealed beside", sent > 0)
            // The tick runs its held pass before it returns: a copy due now would have gone.
            alice.tick()
            assertEquals("nothing goes again inside the back-off", sent, alice.metrics.seals().heldResealsSent)
            assertEquals(0, bob.count(alice, "u"))
            // lab-lint: allow clock-jump-over-48h — one 11 min step, the first back-off
            lab.clock.advance(HeldReseals.backoffMs(1))
            awaitRead(alice, bob, listOf("u"))
            lab.assertConverged(listOf(alice, bob), atLeast = 3, conversation = dmThreadOf(alice, bob))
        }

    /**
     * Bob, restarted, links to Carol, who serves u's original, and to Alice, who sends the held copy (scenario 6). The order
     * is pinned so the original fails first: Alice's pipe to Bob is held until Bob has dropped the original. He still reads
     * u: a failed original leaves the id unmarked (`SeenSet.reopen`'s guard), so the held copy behind it is tried.
     */
    @Test
    fun aRestartedPeerOpensTheHeldCopyBesideACarriersOriginal() =
        runBlocking {
            val (alice, bob) = talkingPair(classical = false)
            val carol = newNode("carol", classical = true)
            lab.unlink(alice, bob)
            lab.link(alice, carol)
            lab.awaitAcquainted(alice, carol)
            val heardBefore = alice.metrics.keys().dmLossesHeard
            missBothPasses(
                alice,
                bob,
                listOf("u"),
                hears = { isOurs ->
                    lab.await(1) { if (carol.custodyIds().any { it == alice.ownMessageId(alice.dmWith(bob), "u") }) 1 else 0 }
                    lab.link(carol, bob) { carol.transport.lossy(bob.transport, isOurs) }
                },
                heard = { alice.metrics.keys().dmLossesHeard > heardBefore },
            )
            carol.transport.lossy(bob.transport)
            lab.unlink(carol, bob)
            bob.restart()
            // lab-lint: allow clock-jump-over-48h — one 10 min step, the routers' dedup window
            lab.clock.advance(SeenSet.DEFAULT_TTL_MS)
            // Alice's link first, its pipe held so nothing of hers reaches Bob; then Carol's, whose custody serves the original.
            lab.link(alice, bob) { alice.transport.hold(bob.transport) }
            val droppedBefore = bob.metrics.frames().framesDropped
            lab.link(carol, bob)
            assertTrue(
                "bob never dropped u's original from carol: drops ${bob.metrics.frames().dropsByReason}",
                lab.tryAwait(1) { if (bob.metrics.frames().framesDropped > droppedBefore) 1 else 0 },
            )
            assertEquals(0, bob.count(alice, "u"))
            alice.transport.release(bob.transport)
            awaitRead(alice, bob, listOf("u"))
            lab.assertConverged(listOf(alice, bob), atLeast = 3, conversation = dmThreadOf(alice, bob))
        }

    /**
     * Bob loses his state twice, the second time before he links again (scenario 8, and with more than a batch of unacked
     * DMs, scenario 7): the run for his first loss went under a session his second loss takes, and Alice holds its copies.
     * At the link-up they go before she has heard the second loss, beside custody's originals; once she hears it, that
     * session is receive-only at her side and its copies go (the design pass's A1). Then the calendar runs past the 6 h
     * floor, and Alice, as a carrier, re-serves one frame of the first era she sent Bob that has no row at his side (a ✓✓
     * or another sealed ctl), so something undecryptable reaches him past the floor and the count is free to move. Bob may
     * declare once there: that is what the pair costs without the hold too (the control run of 2026-12-29, held sends off:
     * six ids already listed at Bob before the re-serve, one declaration), custody's originals and other first-era frames
     * met at the link-up filling his list while his floor was closed. Then, the link up and ticks running, a second floor
     * passes, with another first-era frame re-served when Alice still carries one: over both floors Bob declares at most
     * one extra loss, so the hold never makes the declaration repeat, and Alice holds nothing under a session she can't
     * send on. What this can't show is A1 itself (a set copy leaves once its session is receive-only): the run for the
     * heard loss re-seals every copy under the new session, and those newer seals replace the old rows before any check
     * here can see one. A1 is proven by `HeldResealsTest` and `RatchetSessionsSetTest` (`sendableRootTags`) instead.
     */
    private suspend fun twoLossesBeforeTheLink(count: Int) {
        val (alice, bob) = talkingPair(classical = false)
        // The first era's frames Alice custodies toward Bob that write no row at his side: what a carrier re-serves past
        // the floor, which Bob, his state lost, can't open and no exists-gate stops.
        val firstEra = alice.custodyIdsTo(bob).filter { bob.row(it) == null }
        val texts = (1..count).map { "u$it" }
        // A run of more than a batch seals 50 at a time, each with its hold: give the chaos sweep's stalls the room.
        val waitMs = if (count > ResealRuns.BATCH) MeshLab.SPOOL_AWAIT_MS else MeshLab.AWAIT_MS
        missBothPassesLinked(alice, bob, texts, classical = false, waitMs = waitMs)
        val heldUnderFirst = heldSeals(alice, bob).size
        assertTrue("a batch held: $heldUnderFirst", heldUnderFirst in 1..ResealRuns.BATCH)
        alice.transport.lossy(bob.transport)
        lab.unlink(alice, bob)
        val heardBefore = alice.metrics.keys().dmLossesHeard
        restore(bob)
        // lab-lint: allow clock-jump-over-48h — one 10 min step, the routers' dedup window
        lab.clock.advance(SeenSet.DEFAULT_TTL_MS)
        lab.link(alice, bob)
        assertTrue(
            "alice never heard bob's second loss",
            lab.tryAwait(1, timeoutMs = waitMs) {
                bob.tick()
                if (alice.metrics.keys().dmLossesHeard > heardBefore) 1 else 0
            },
        )
        // The first loss's session can't be sent on at Alice's any more, so nothing under it stays held.
        val sendable =
            alice
                .sessionSetWith(bob)
                ?.set
                ?.sessions
                .orEmpty()
        println(
            "alice's sessions toward bob after the second loss: $sendable; held ${alice.manager.heldResealsTo(
                bob.nodeId,
            ).map { it.rootTag }}",
        )
        awaitRead(alice, bob, texts, waitMs)
        lab.assertConverged(listOf(alice, bob), atLeast = 2 + count, timeoutMs = waitMs, conversation = dmThreadOf(alice, bob))
        // Two floors, each ended by a first-era frame re-served past it: the first may cost the one declaration the pair costs
        // without the hold too; the second, the link up and ticks running throughout, guards against the hold repeating it.
        val reServed = HashSet<String>()
        val heardBeforeFloors = alice.metrics.keys().dmLossesHeard
        val first = pastAFloor(alice, bob, firstEra, reServed, count, waitMs)
        if (first > 0) {
            assertTrue(
                "alice never heard bob's declaration past the first floor",
                lab.tryAwait(1, timeoutMs = waitMs) {
                    bob.tick()
                    alice.tick()
                    if (alice.metrics.keys().dmLossesHeard > heardBeforeFloors) 1 else 0
                },
            )
            lab.assertConverged(listOf(alice, bob), atLeast = 2 + count, timeoutMs = waitMs, conversation = dmThreadOf(alice, bob))
        }
        val second = pastAFloor(alice, bob, firstEra, reServed, count, waitMs)
        // Over both floors: one extra declaration at most. A floor alone admits one per step, so only the sum can fail.
        assertTrue("bob declared $first then $second past the two floors (at most one in all)", first + second <= 1)
        assertHeldOnlyUnderSendable(alice, bob)
    }

    /**
     * Steps the calendar past one 6 h floor, then has Alice re-serve one first-era frame she still carries to Bob, not yet
     * re-served, waits for it to reach his open, ticks both and checks convergence. Answers how many losses Bob declared over
     * it. When Alice carries none any more, nothing undecryptable is re-served and the step is the ticks alone.
     */
    private suspend fun pastAFloor(
        alice: LabNode,
        bob: LabNode,
        firstEra: List<String>,
        reServed: MutableSet<String>,
        count: Int,
        waitMs: Long,
    ): Long {
        val declared = bob.metrics.keys().dmLossesDeclared
        // lab-lint: allow clock-jump-over-48h — 6 h and a minute, past the heuristic's floor
        lab.clock.advance(SIX_HOURS_MS + MINUTE_MS)
        val stale = firstEra.firstOrNull { it !in reServed && alice.custodied(it) != null }
        if (reServed.isEmpty()) assertTrue("alice holds no first-era frame to bob to re-serve: $firstEra", stale != null)
        println(
            "before the re-serve: bob's undecryptable ${bob.sessionSetWith(alice)?.set?.undecryptable}, alice's held " +
                "${alice.manager.heldResealsTo(bob.nodeId).size}, held sent ${alice.metrics.seals().heldResealsSent}, re-serving $stale",
        )
        if (stale != null) {
            reServed += stale
            val droppedBefore = bob.metrics.frames().framesDropped
            alice.reServe(stale)
            assertTrue(
                "the re-served first-era frame $stale never reached bob's open: drops ${bob.metrics.frames().dropsByReason}",
                lab.tryAwait(1) { if (bob.metrics.frames().framesDropped > droppedBefore) 1 else 0 },
            )
        }
        repeat(TICKS_PAST_FLOOR) {
            alice.tick()
            bob.tick()
        }
        lab.assertConverged(listOf(alice, bob), atLeast = 2 + count, timeoutMs = waitMs, conversation = dmThreadOf(alice, bob))
        val after = bob.metrics.keys().dmLossesDeclared
        println("bob declared $declared before the floor, $after past it")
        return after - declared
    }

    /** Every copy [alice] holds for [bob] is under a session she can still send on: a live one, or her own pending one. */
    private suspend fun assertHeldOnlyUnderSendable(
        alice: LabNode,
        bob: LabNode,
    ) {
        alice.tick()
        val record = checkNotNull(alice.sessionSetWith(bob)) { "alice holds no set record for bob" }
        val sendable =
            record.set.sessions
                .filter { it.state == SessionState.LIVE || (it.ours && it.state == SessionState.PENDING) }
                .mapNotNull { session -> record.keys[session.id]?.let { RatchetCrypto.rootTag(it.root) } ?: session.rootTag }
                .toSet()
        val held = alice.manager.heldResealsTo(bob.nodeId)
        assertTrue(
            "alice holds copies under a session she can't send on: ${held.map { it.rootTag }}, sendable $sendable",
            held.all { it.rootTag == null || it.rootTag in sendable },
        )
    }

    /**
     * Scenario 8: a few unacked DMs, two losses before the link: one extra declaration at most. A1 is not proven here (a
     * run's re-seals replace the old rows before the lab can see them): `HeldResealsTest` and `RatchetSessionsSetTest` do.
     */
    @Test
    fun twoLossesBeforeARelinkCostAtMostOneExtraDeclaration() = runBlocking { twoLossesBeforeTheLink(count = 3) }

    /**
     * Scenario 7: more than a batch of unacked DMs, so each run goes in more than one batch, the next released by a ✓✓. At
     * most one extra declaration: it is what the pair costs without the hold too (the control run of 2026-12-29), so this
     * guards against the hold making it repeat, not against the first one. (Fifty-one distinct ids stay under the quota
     * hold's bound, so it admits every batch and holds none back.) A1 is not proven here (a run's re-seals replace the old
     * rows before the lab can see them): `HeldResealsTest` and `RatchetSessionsSetTest` do.
     */
    @Test
    fun moreThanABatchOfUnackedDmsCostsAtMostOneExtraDeclaration() = runBlocking { twoLossesBeforeTheLink(count = ResealRuns.BATCH + 1) }

    /**
     * A classical peer blocked after the seal (scenario 9): nothing is sent at the link-up, and its copies are gone. Unblocked,
     * the DM reaches it the way any classical peer's does, through the reset its own heuristic or a person's tap sends.
     */
    @Test
    fun aBlockedClassicalPeerIsSentNothing() =
        runBlocking {
            val (alice, bob) = talkingPair(classical = true)
            missBothPassesLinked(alice, bob, listOf("u"), classical = true)
            alice.block(bob)
            val sent = alice.metrics.seals().heldResealsSent
            relinkPastTheWindow(alice, bob)
            alice.tick()
            assertEquals("nothing sent to a blocked peer", sent, alice.metrics.seals().heldResealsSent)
            assertTrue("its copies are gone", alice.manager.heldResealsTo(bob.nodeId).isEmpty())
            assertEquals(0, bob.count(alice, "u"))
            alice.unblock(bob)
            assertEquals("bob's reset went", null, bob.resetSession(alice))
            awaitRead(alice, bob, listOf("u"))
            lab.assertConverged(listOf(alice, bob), atLeast = 3, conversation = dmThreadOf(alice, bob))
        }

    /** Scenario 9's deletes: a DM Alice deleted after its re-seal is never sent, its sibling still is. */
    @Test
    fun aDeletedDmsHeldCopyIsNeverSent() =
        runBlocking {
            val (alice, bob) = talkingPair(classical = true)
            val (gone, kept) = missBothPassesLinked(alice, bob, listOf("gone", "kept"), classical = true)
            alice.deleteLocally(gone)
            assertEquals("the deleted DM's copy went with it", setOf(kept), heldSeals(alice, bob).keys)
            relinkPastTheWindow(alice, bob)
            awaitRead(alice, bob, listOf("kept"))
            assertEquals(0, bob.count(alice, "gone"))
            lab.assertConverged(listOf(alice, bob), atLeast = 3, conversation = dmThreadOf(alice, bob))
        }

    /**
     * And a deleted thread: none of its copies is sent. Both delete it, and the next DMs carry on.
     *
     * Bob's delete waits until custody has settled between the two (`awaitCustodyParity`, then his inbound drained). Alice's
     * first DM, "hello", is a classical first contact: it carries her init, unflagged, and Bob's prekey private outlives his
     * restore (`identity.key`), so a copy of that original opens at Bob again even though his ratchet rows are gone. A
     * classical peer's deletes leave no record (the session-set contract §4, revision 82: a later copy of a deleted id
     * files as it does today), so an original her custody served across the relink after his delete re-filed "hello" in
     * his emptied thread (seed 3012 and its neighbours, about one run in 100; a copy arriving on her link, hop 0, never a
     * re-seal or a held copy, and the same with the hold switched off). Once his custody holds it the digests agree, and
     * no peer serves it again.
     */
    @Test
    fun aDeletedThreadsHeldCopiesAreNeverSent() =
        runBlocking {
            val (alice, bob) = talkingPair(classical = true)
            missBothPassesLinked(alice, bob, listOf("u"), classical = true)
            alice.messages.deleteByConversation(alice.dmWith(bob))
            assertTrue("the thread's copies went with it", alice.manager.heldResealsTo(bob.nodeId).isEmpty())
            val sent = alice.metrics.seals().heldResealsSent
            relinkPastTheWindow(alice, bob)
            alice.tick()
            assertEquals("nothing sent", sent, alice.metrics.seals().heldResealsSent)
            assertEquals(0, bob.count(alice, "u"))
            // After custody has settled: the last original of "hello" Alice owes him has arrived and been judged.
            lab.awaitCustodyParity(alice, bob)
            withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
            bob.messages.deleteByConversation(bob.dmWith(alice))
            assertTrue(alice.sendDm(bob, "again"))
            assertTrue(bob.sendDm(alice, "again too"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
        }

    /**
     * A classical copy older than custody's day (scenario 10): u written, its re-seal's passes missed, and some 30 h on Bob
     * links again. The held copy keeps the written stamp and lives 48 h past it, so it goes and Bob reads u. Every copy of
     * u that crossed to Bob had its hop spent (`ttl = hops`), so no router hands it on: read off the wire itself, never
     * off a relay that may still be in its jitter.
     */
    @Test
    fun aCopyOlderThanCustodysDayIsDeliveredWithItsHopSpent() =
        runBlocking {
            val (alice, bob) = talkingPair(classical = true)
            val (u) = missBothPassesLinked(alice, bob, listOf("u"), classical = true)
            alice.transport.lossy(bob.transport)
            lab.unlink(alice, bob)
            // lab-lint: allow clock-jump-over-48h — 30 h, past custody's day and inside the held copy's 48 h
            lab.clock.advance(PAST_CUSTODYS_DAY_MS)
            alice.sweepExpired()
            bob.sweepExpired()
            // A tap, not a loss: every copy of u Alice writes toward Bob, as it goes on the link.
            val copies = java.util.concurrent.CopyOnWriteArrayList<WireEnvelope>()
            lab.link(alice, bob) {
                alice.transport.lossy(bob.transport) { w ->
                    if (WireCodec.decodeEnvelope(w.signed)?.id == u) copies += w
                    false
                }
            }
            awaitRead(alice, bob, listOf("u"))
            assertTrue("no copy of u crossed to bob", copies.isNotEmpty())
            assertTrue(
                "a copy of u went with a hop left: ${copies.map { "ttl=${it.ttl} hops=${it.hops} relay=${it.relay}" }}",
                copies.all { it.relay && it.hops >= it.ttl },
            )
            lab.assertConverged(listOf(alice, bob), atLeast = 3, custodyAcross = listOf(alice, bob), conversation = dmThreadOf(alice, bob))
        }

    /**
     * A classical pair with Alice's clock hours ahead (scenario 11). A classical peer's only guard against a stale copy is
     * ADR 026's era gate: a frame counts toward its heuristic when its `sentAt` is no older than the session it initiated
     * less the skew. Alice writes three DMs, all younger than her clock's lead; Bob restores, and Alice's re-seal of them,
     * held under the root of that restore's reset, misses both passes. Bob restores again while away, so his new root is
     * his own and his era starts on his clock. At the link-up her held copies, and custody's originals of the same ids,
     * reach him before she hears his second reset, and their stamps pass his era gate.
     *
     * Oracle 1, he counts them: read off the heuristic's own line (`InboundPipeline`'s "reset gate: <id> from <sender>
     * counted toward the unreadable heuristic", logged for each frame past the era gate as it enters the count), never off
     * the count itself, which a reset of his or any frame that opens clears at once, so a look at it races. Or, failing a
     * line, his list holding them, or his own heuristic reset below, which only three counted ids can fire.
     *
     * Then her root moves to his, the copies under the old one go, her re-seal under the new one reaches him, and two 6 h
     * floors pass with the link up and ticks running. Oracle 2: Bob sends at most one reset of his own over them (the
     * accepted cost, ADR 2026-10.dmgw's 2026-12-29 amendment). How the count is his heuristic's alone: every reset this
     * phone seals stamps its 6 h floor (`RatchetSessions.reRootSession` and `markReset` write `lastUnreadableResetAt`, the
     * restore's included), so none of his can fire before the pair has converged; the resets are counted from there, once
     * Alice's answer has confirmed his restore's reset, after which no re-send of that reset (`REMARK_OWN`, the anchor's)
     * has a pending init to go under, and the scenario sends no on-demand one. A second heuristic reset would need three
     * newly counted ids after the first, which nothing here serves. Oracle 3: nothing stays held under a root Alice no
     * longer holds; and the pair converges.
     */
    @Test
    fun copiesFromAClockAheadAreCountedYetCostAtMostOneExtraReset() =
        runBlocking {
            val (alice, bob) = talkingPair(classical = true)
            // Ahead from here: the link goes down before the DMs are written, so no crossing memo spans the skew.
            lab.clock.skew("alice", CLOCK_AHEAD_MS)
            val texts = listOf("u1", "u2", "u3")
            val ids = missBothPassesLinked(alice, bob, texts, classical = true)
            alice.transport.lossy(bob.transport)
            lab.unlink(alice, bob)
            val rootBefore = alice.rootTagFor(bob)
            restore(bob)
            // lab-lint: allow clock-jump-over-48h — one 10 min step, the routers' dedup window
            lab.clock.advance(SeenSet.DEFAULT_TTL_MS)
            lab.link(alice, bob)
            val listed = HashSet<String>()
            assertTrue(
                "alice never adopted bob's second reset",
                lab.tryAwait(1) {
                    bob.tick()
                    listed += bob.undecryptableIdsFrom(alice).filter { it in ids }
                    if (alice.rootTagFor(bob) != rootBefore) 1 else 0
                },
            )
            awaitRead(alice, bob, texts)
            lab.assertConverged(listOf(alice, bob), atLeast = 2 + texts.size, custody = false, conversation = dmThreadOf(alice, bob))
            val counted = ids.filterTo(HashSet()) { countedAt(alice, it) } + listed
            val resetsBefore = resetsTo(alice)
            repeat(2) {
                // lab-lint: allow clock-jump-over-48h — 6 h and a minute, past the heuristic's floor, twice
                lab.clock.advance(SIX_HOURS_MS + MINUTE_MS)
                repeat(TICKS_PAST_FLOOR) {
                    alice.tick()
                    bob.tick()
                }
            }
            val extra = resetsTo(alice) - resetsBefore
            println("clock ahead: bob counted ${counted.size} of the ${ids.size} DMs' ids; $extra reset(s) of his own over two floors")
            assertTrue("bob counted none of the DMs' ids and reset on none", counted.isNotEmpty() || extra > 0)
            assertTrue("bob sent $extra resets of his own over two floors (at most one)", extra <= 1)
            val root = alice.rootTagFor(bob)
            assertTrue(
                "nothing held under a root alice no longer holds: ${alice.manager.heldResealsTo(bob.nodeId).map { it.rootTag }}",
                alice.manager.heldResealsTo(bob.nodeId).all { it.rootTag == null || it.rootTag == root },
            )
            // Custody isn't compared: Alice's own frames carry her clock, hours past Bob's five-minute future window, so his
            // custody turns them away (`PeerUpdateLabTest`'s slow clock, the other way round); messages, ticks and sessions are.
            lab.assertConverged(listOf(alice, bob), atLeast = 2 + texts.size, custody = false, conversation = dmThreadOf(alice, bob))
        }

    /**
     * A classical copy under a root that moved, with nothing to replace it (the session rule's own case). u's re-seal is held
     * under the root of Bob's first restore and misses both passes; some 30 h pass, so u is past the classical re-seal's 24 h
     * window though inside the hold's 48 h; Bob loses his state again and Alice adopts his new root. Nothing seals u again,
     * so only the session rule (`HeldReseals.sessionMoved`) can end the copy: oracle, the row goes, and no held copy goes
     * out after it, the link up and the back-off run out. u never reaches Bob; Alice deletes it and the rest converges.
     */
    @Test
    fun aClassicalCopyUnderAMovedRootLeavesWhenNothingReplacesIt() =
        runBlocking {
            val (alice, bob) = talkingPair(classical = true)
            val (u) = missBothPassesLinked(alice, bob, listOf("u"), classical = true)
            alice.transport.lossy(bob.transport)
            lab.unlink(alice, bob)
            // lab-lint: allow clock-jump-over-48h — 30 h, past the classical re-seal's day and inside the held copy's 48 h
            lab.clock.advance(PAST_CUSTODYS_DAY_MS)
            assertEquals("u is still held", setOf(u), heldSeals(alice, bob).keys)
            val rootBefore = alice.rootTagFor(bob)
            restore(bob)
            lab.link(alice, bob)
            assertTrue(
                "alice never adopted bob's second reset",
                lab.tryAwait(1) {
                    bob.tick()
                    if (alice.rootTagFor(bob) != rootBefore) 1 else 0
                },
            )
            assertTrue(
                "the copy under the root alice left is still held: ${alice.manager.heldResealsTo(bob.nodeId).map { it.rootTag }}",
                lab.tryAwait(1) {
                    alice.tick()
                    if (alice.manager.heldResealsTo(bob.nodeId).isEmpty()) 1 else 0
                },
            )
            val sent = alice.metrics.seals().heldResealsSent
            // lab-lint: allow clock-jump-over-48h — 3 h, the longest back-off: any copy still held would be due
            lab.clock.advance(HeldReseals.MAX_BACKOFF_MS)
            repeat(TICKS_PAST_FLOOR) { alice.tick() }
            assertEquals("a held copy went after the row left", sent, alice.metrics.seals().heldResealsSent)
            assertEquals(0, bob.count(alice, "u"))
            alice.deleteLocally(u)
            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
        }

    /** Whether a heuristic counted [frameId] from [from]: its own line, logged as the frame enters the count. */
    private fun countedAt(
        from: LabNode,
        frameId: String,
    ): Boolean = ShadowLog.getLogs().any { it.msg == "reset gate: $frameId from ${from.nodeId} counted toward the unreadable heuristic" }

    /** The resets sealed toward [to] so far, by their log line (`InboundPipeline.sendSessionResetTyped`): its peer's alone. */
    private fun resetsTo(to: LabNode): Int =
        ShadowLog.getLogs().count { it.msg.startsWith("requesting ratchet session reset with ${to.nodeId}") }

    private companion object {
        const val MINUTE_MS = 60_000L
        const val SIX_HOURS_MS = 6 * 60 * MINUTE_MS

        /** Ticks run past the 6 h floor, each one a 60 s pass on both sides. */
        const val TICKS_PAST_FLOOR = 3

        /** Past custody's 24 h day, inside the held copy's 48 h. */
        const val PAST_CUSTODYS_DAY_MS = 30 * 60 * MINUTE_MS

        /** Alice's clock ahead of everyone's, as an unsynced phone's runs. */
        const val CLOCK_AHEAD_MS = 3 * 60 * MINUTE_MS

        /** Log lines a failure names. */
        const val LOG_LINES = 80
    }
}

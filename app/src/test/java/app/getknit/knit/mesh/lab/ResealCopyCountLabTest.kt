package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.ResetReseal
import app.getknit.knit.mesh.SeenSet
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.spool.FakeSpool
import app.getknit.knit.mesh.spool.SpoolCopies
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
 * A DM still unacked across two heard losses inside an earlier loss's refund floor (the session-set contract §6 and §11),
 * with the relay the only path and no clock step. The first of the two losses' runs seals the DM under a session the peer
 * then loses again; the copy count (`SpoolCopies`) spends the DM's pushes on its original and that run, each into every scope,
 * and the second loss, inside the 6 h refund floor an earlier loss stamped, refunds nothing. Oracle: the DM reaches the
 * restored peer.
 */
@RunWith(RobolectricTestRunner::class)
class ResealCopyCountLabTest {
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

    /** A set pair that met over a link, exchanged a DM each way, and now shares only the relay. */
    private suspend fun relayOnlyPair(spool: FakeSpool): Pair<LabNode, LabNode> {
        val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
        val bob = lab.pqNode("bob", spool).apply { setDisplayName("Bob") }
        lab.link(alice, bob)
        lab.awaitAcquainted(alice, bob)
        lab.befriend(alice, bob)
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        lab.awaitPinned(alice, bob, bob.publishedVersion())
        assertTrue(alice.sendDm(bob, "hello"))
        assertTrue(bob.sendDm(alice, "hi"))
        lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
        lab.unlink(alice, bob)
        lab.awaitDmScope(alice, bob)
        lab.awaitDmScope(bob, alice)
        return alice to bob
    }

    /** [node] restored from a backup of itself, its restore finished. */
    private suspend fun restore(node: LabNode) {
        node.restoreFromBackup()
        lab.await(1) { if (node.settings.restorePending.first()) 0 else 1 }
    }

    /** Waits until [alice] has heard [losses] losses from [bob] over the relay, both pulling and ticking. */
    private suspend fun awaitHeard(
        alice: LabNode,
        bob: LabNode,
        losses: Long,
    ) {
        assertTrue(
            "alice never heard loss $losses from bob: her set ${alice.sessionSetWith(bob)?.set}, bob's ${bob.sessionSetWith(alice)?.set}",
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                bob.tick()
                bob.manager.refreshRelays()
                alice.manager.refreshRelays()
                if (alice.metrics.keys().dmLossesHeard >= losses) 1 else 0
            },
        )
    }

    /** How many blobs [spool] took under [dmId]'s envelope id into each DM scope [alice] shares with [bob], by scope. */
    private suspend fun copiesOf(
        spool: FakeSpool,
        alice: LabNode,
        bob: LabNode,
        dmId: String,
    ): Map<String, Int> =
        alice.dmScopeFrameIdsBySession(bob, spool).mapKeys { it.key.take(SCOPE_HEX) }.mapValues { (_, ids) ->
            ids.values.count { it == dmId }
        }

    /** Waits until every DM scope [alice] shares with [bob] holds [each] blobs under [dmId], her rounds ticking. */
    private suspend fun awaitCopies(
        spool: FakeSpool,
        alice: LabNode,
        bob: LabNode,
        dmId: String,
        each: Int,
    ) {
        assertTrue(
            "u's copies never reached $each a scope: ${copiesOf(spool, alice, bob, dmId)}",
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                alice.tick()
                alice.manager.refreshRelays()
                val copies = copiesOf(spool, alice, bob, dmId)
                if (copies.isNotEmpty() && copies.values.all { it >= each }) 1 else 0
            },
        )
    }

    /**
     * Bob restores once on the relay (loss 0), and Alice's run for it starts the 6 h refund floor. Alice then writes u while
     * Bob is off the relay. Bob restores again and declares (loss 1); Alice hears it and re-seals u under his
     * declared session, but her pushes are held back at the relay until Bob has left again, so he never reads that copy. Bob
     * restores a third time (loss 2), [gap] later, and comes back. Alice re-seals u under his new session.
     *
     * Oracle: u reaches Bob, and the pair converges on the relay. Inside the floor custody isn't compared: Alice's older
     * profile frames are entries the run didn't re-seal, so they gain no place in Bob's new scope (revision 198, the churn
     * bound), and Bob, restored, reads only that scope; his custody lacks them though it holds her newest profile. Past the
     * floor the refund's place goes to every entry, and custody converges too, but for Bob's own superseded profile frames (#434).
     */
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    private suspend fun twoLosses(gap: Long) {
        val spool = FakeSpool()
        val (alice, bob) = relayOnlyPair(spool)
        // Loss 0: Bob restores on the relay and Alice hears it. Her run takes the refund and starts its 6 h floor.
        restore(bob)
        awaitHeard(alice, bob, 1)
        lab.leaveRelay(bob)
        assertTrue(alice.sendDm(bob, "u"))
        val u = alice.ownMessageId(alice.dmWith(bob), "u")
        awaitCopies(spool, alice, bob, u, 1)

        // Loss 1: Bob restores again and declares over the relay; Alice's answer and her re-seal wait at the relay.
        restore(bob)
        alice.holdRelayPushes()
        lab.rejoinRelay(bob)
        awaitHeard(alice, bob, 2)
        lab.leaveRelay(bob)
        alice.releaseRelayPushes()
        // The run's own copy of u, into every scope Alice holds for Bob: with the original, every push u had.
        awaitCopies(spool, alice, bob, u, 2)
        val afterFirst = copiesOf(spool, alice, bob, u)

        // lab-lint: allow clock-jump-over-48h — at most 6 h, the refund floor
        if (gap > 0) lab.clock.advance(gap)
        // Loss 2: Bob restores a third time, from a backup without u, and comes back.
        restore(bob)
        lab.rejoinRelay(bob)
        awaitHeard(alice, bob, 3)

        val reached =
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                alice.tick()
                alice.manager.refreshRelays()
                bob.manager.refreshRelays()
                bob.count(alice, "u")
            }
        // What the oracle below can't say: where u's copies went.
        println(
            "u reached bob: $reached; u's blobs by scope after loss 1 $afterFirst, now ${copiesOf(spool, alice, bob, u)}; " +
                "alice's set ${alice.sessionSetWith(bob)?.set}, bob's ${bob.sessionSetWith(alice)?.set}",
        )
        lab.assertConverged(
            listOf(alice, bob),
            atLeast = 3,
            timeoutMs = MeshLab.SPOOL_AWAIT_MS,
            custody = false,
            conversation = dmThreadOf(alice, bob),
        )
        if (gap > 0) assertCustodyAgreesBut(alice, bob)
    }

    /**
     * Custody agrees across [alice] and [bob], every id but [bob]'s own superseded profile frames: a restored peer's
     * superseded profile frame may stay unplaced; #434.
     */
    private suspend fun assertCustodyAgreesBut(
        alice: LabNode,
        bob: LabNode,
    ) {
        val own = "profile-${bob.nodeId}-"

        suspend fun held(): List<Set<String>> {
            val sets = listOf(alice.custodyIds(), bob.custodyIds())
            val newest = sets.flatten().filter { it.startsWith(own) }.maxByOrNull { it.removePrefix(own).toLongOrNull() ?: 0L }
            return sets.map { ids -> ids.filterTo(HashSet()) { !it.startsWith(own) || it == newest } }
        }
        val agreed = lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (held().distinct().size == 1) 1 else 0 }
        assertTrue("custody did not converge across alice and bob: ${held()}\n${lab.report(listOf(alice, bob))}", agreed)
    }

    /** Loss 2 at once: inside loss 0's 6 h refund floor, as loss 1 is. Red at `2fc750656`. */
    @Test
    fun aDmUnackedAcrossTwoLossesInsideTheRefundFloorReachesThePeer() = runBlocking { twoLosses(gap = 0) }

    /** The control: loss 2 once loss 0's refund floor has ended, so its run refunds u's pushes and frees the new scope's place. */
    @Test
    fun aDmUnackedAcrossTwoLossesPastTheRefundFloorReachesThePeer() = runBlocking { twoLosses(gap = SpoolCopies.REFUND_FLOOR_MS) }

    /**
     * The custody-carried entry (revision 199): u is written while Bob is off the relay and is more than custody's 24 h old
     * before the two losses, so custody no longer holds its original. Bob restores (loss 0), and Alice's run, past any
     * earlier floor, takes the refund and starts the 6 h floor; Bob restores twice more inside it (losses 1 and 2), Alice's
     * pushes held back until he has left after loss 1, as in [twoLosses]. The place loss 2's run owes goes to u's entry by
     * its id, whichever copy carries it (revision 199), and the earlier runs spent u's 8 pushes, so its re-seal needs the
     * push past them too, which its recorded signature gives it however it is carried (revision 200).
     *
     * Oracle: u reaches Bob, and the pair converges on the relay.
     */
    @Test
    fun aDmOlderThanCustodysDayBeforeTwoLossesInsideTheRefundFloorReachesThePeer() = runBlocking { oldDm(restart = false) }

    /**
     * As [aDmOlderThanCustodysDayBeforeTwoLossesInsideTheRefundFloorReachesThePeer], custody's copy of u's original long
     * expired, and Alice's process dies and comes back as soon as she has heard loss 2 (revision 201): her held re-seals go
     * with the process, and what follows reads the floor debt from the database, the owed session and the signatures
     * recorded before the death, and records whatever the start pass seals again under that session.
     */
    @Test
    fun aDmOlderThanCustodysDayReachesThePeerAcrossARestartInsideTheRefundFloor() = runBlocking { oldDm(restart = true) }

    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    private suspend fun oldDm(restart: Boolean) {
        run {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            lab.leaveRelay(bob)
            assertTrue(alice.sendDm(bob, "u"))
            val u = alice.ownMessageId(alice.dmWith(bob), "u")
            awaitCopies(spool, alice, bob, u, 1)
            // lab-lint: allow clock-jump-over-48h — 25 h, past custody's day and inside the spool's 48 h
            lab.clock.advance(CUSTODY_DAY_PAST_MS)

            // Loss 0: the refunded run, its re-seal held back until Bob has left again.
            restore(bob)
            alice.holdRelayPushes()
            lab.rejoinRelay(bob)
            awaitHeard(alice, bob, 1)
            lab.leaveRelay(bob)
            alice.releaseRelayPushes()
            awaitCopies(spool, alice, bob, u, 1)

            // Loss 1, inside loss 0's floor, the same way.
            restore(bob)
            alice.holdRelayPushes()
            lab.rejoinRelay(bob)
            awaitHeard(alice, bob, 2)
            lab.leaveRelay(bob)
            alice.releaseRelayPushes()
            awaitCopies(spool, alice, bob, u, 2)
            val afterFirst = copiesOf(spool, alice, bob, u)

            // Loss 2, inside the same floor: Bob restores and comes back.
            restore(bob)
            lab.rejoinRelay(bob)
            awaitHeard(alice, bob, 3)
            if (restart) alice.restart()

            val reached =
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.tick()
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    bob.count(alice, "u")
                }
            println(
                "old u reached bob: $reached; u's blobs by scope after loss 1 $afterFirst, now ${copiesOf(spool, alice, bob, u)}; " +
                    "alice's set ${alice.sessionSetWith(bob)?.set}, bob's ${bob.sessionSetWith(alice)?.set}",
            )
            // Custody isn't compared: see [twoLosses].
            lab.assertConverged(
                listOf(alice, bob),
                atLeast = 3,
                timeoutMs = MeshLab.SPOOL_AWAIT_MS,
                custody = false,
                conversation = dmThreadOf(alice, bob),
            )
        }
    }

    /**
     * The radio half, no relay at all (#434): Bob restores while away and his declaration reaches Alice over a link on
     * which every copy of u she sends him is lost, the run's re-seal and its second pass 11 min on both, and every send of
     * her held copy between. The link then clears and drops, the routers' dedup window passes, and Bob links again, as a
     * phone whose Bluetooth was off across both passes does. Custody keeps the first bytes under an id, so all it serves Bob
     * is u's original, sealed under the session his restore lost; the re-seal Alice held for the link (`HeldReseals`) goes
     * at the link-up. Oracle: u reaches Bob. Red without the hold.
     */
    @Test
    fun aReSealBothPassesOfWhichMissedThePeerReachesItOnTheRadio() =
        runBlocking {
            val alice = lab.pqNode("alice").apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob").apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            assertTrue(alice.sendDm(bob, "hello"))
            assertTrue(bob.sendDm(alice, "hi"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
            lab.unlink(alice, bob)
            assertTrue(alice.sendDm(bob, "u"))
            val u = alice.ownMessageId(alice.dmWith(bob), "u")
            restore(bob)

            // Every copy of u from Alice to Bob is lost on the air until the second pass has gone.
            val isU = { w: app.getknit.knit.mesh.protocol.WireEnvelope -> WireCodec.decodeEnvelope(w.signed)?.id == u }
            val lostU = { alice.transport.lost.count(isU) }
            lab.link(alice, bob)
            alice.transport.lossy(bob.transport, isU)
            awaitHeardOnTheRadio(alice, bob)
            assertTrue("the run's re-seal never went out", lab.tryAwait(1) { if (lostU() >= 1) 1 else 0 })
            val beforePass = lostU()
            // lab-lint: allow clock-jump-over-48h — one 11 min step, the second pass's due time
            lab.clock.advance(ResetReseal.SECOND_PASS_MS)
            assertTrue(
                "the second pass never went out",
                lab.tryAwait(1) {
                    alice.tick()
                    if (lostU() > beforePass) 1 else 0
                },
            )
            assertEquals("bob has not read u", 0, bob.count(alice, "u"))
            // The link clears and goes; Bob comes back once the routers' dedup window has passed.
            alice.transport.lossy(bob.transport)
            lab.unlink(alice, bob)
            // lab-lint: allow clock-jump-over-48h — one 10 min step, the routers' dedup window
            lab.clock.advance(SeenSet.DEFAULT_TTL_MS)
            lab.link(alice, bob)

            val reached =
                lab.tryAwait(1) {
                    alice.tick()
                    bob.tick()
                    bob.count(alice, "u")
                }
            println(
                "radio: u reached bob: $reached; copies of u lost on the air ${lostU()}; " +
                    "held sent ${alice.metrics.seals().heldResealsSent}; drops at bob ${bob.metrics.frames().dropsByReason}",
            )
            lab.assertConverged(listOf(alice, bob), atLeast = 3, conversation = dmThreadOf(alice, bob))
        }

    /**
     * Revisions 205 to 207 (iOS's `aFifthFloorRunGrantsNothingAndTheDmWaitsForTheFloorsEnd`): Bob restores six times, 70
     * min apart, always off the relay, and after each a radio link opens for one send: Bob's own chat goes, everything else
     * is lost, so Alice hears the loss and Bob receives nothing. Loss 1 refunds; losses 2 to 6 fall inside its floor. Each
     * of the first four floored runs counts one of u's four floor grants, whether its session's scope was new to u or already
     * an ordinary place (revision 208), and each that finds the entry at the cap takes a push past it. The fifth is past the
     * four: no place, no push, its cause left pending. At the floor's end Alice's 60 s pass takes the cause as a refund, with
     * no re-seal run and no second seal.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun aFifthFloorRunGrantsNothingAndTheDmWaitsForTheFloorsEnd() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            lab.leaveRelay(bob)
            assertTrue(alice.sendDm(bob, "u"))
            val u = alice.ownMessageId(alice.dmWith(bob), "u")
            awaitCopies(spool, alice, bob, u, 1)
            var previous: SpoolCopies.EntryView? = null
            // The floored losses whose recorded re-seal found the entry at the cap, each taking its push past it, and the
            // places the entry held once loss 1's copies had settled.
            var pastCap = 0
            var placesAfterLoss1: Int? = null
            for (loss in 1..LOSSES) {
                // lab-lint: allow clock-jump-over-48h — 70 min, six of them inside one 6 h floor
                if (loss > 1) lab.clock.advance(REINSTALL_GAP_MS)
                // A restore loses Bob's state toward Alice and owes her a declaration, as a reinstall does.
                // The DM scopes Alice holds toward Bob before this loss: the loss's new session's scope is the one after it.
                val scopesBefore = alice.dmScopeFrameIdsBySession(bob, spool).keys
                restore(bob)
                lab.link(alice, bob) {
                    alice.transport.lossy(bob.transport) { true }
                    bob.transport.lossy(alice.transport) { w -> !w.isDmFrom(bob) }
                }
                assertTrue(bob.sendDm(alice, "after reinstall $loss"))
                assertTrue(
                    "alice never heard loss $loss: ${alice.sessionSetWith(bob)?.set}",
                    lab.tryAwait(1) { if (alice.metrics.keys().dmLossesHeard >= loss) 1 else 0 },
                )
                lab.unlink(alice, bob)
                // Every copy of u Alice may push has been pushed or refused before the next loss.
                val now =
                    awaitQuiet(alice, bob, "f:$u") {
                        alice.dmScopeFrameIdsBySession(bob, spool).keys.any { it !in scopesBefore }
                    }
                if (loss >= 2) pastCap += floorRulesHold(loss, checkNotNull(previous), now)
                if (loss == 1) placesAfterLoss1 = now.places.size
                previous = now
            }
            val count = alice.manager.spoolCopyCountOf("f:$u").single()
            assertTrue("some floored loss found the entry at the cap: $count", pastCap > 0)
            assertEquals("four floor grants, so no fifth: $count", SpoolCopies.MAX_FLOOR_GRANTS, count.floorPlaces.size)
            assertEquals("one push past the count per floored loss at the cap: $count", pastCap, count.floorPushes.size)
            assertTrue("every push past the count is a granted scope's: $count", count.floorPlaces.containsAll(count.floorPushes))
            assertEquals("pushes at the cap plus those: $count", SpoolCopies.MAX_PUSHES + pastCap, count.pushes)
            // Places: the ordinary places at the cap (at most four) plus the floor places that went past it.
            assertTrue("every floor push took its place: $count", count.places.containsAll(count.floorPushes))
            assertTrue(
                "places past the cap are floor places: $count",
                count.places.size <= maxOf(checkNotNull(placesAfterLoss1), SpoolCopies.MAX_PLACES) + pastCap,
            )
            assertTrue("the fifth floored run's cause is pending", alice.sessionSetWith(bob)?.set?.pendingRefund != null)
            assertEquals("u hasn't reached bob", 0, bob.count(alice, "u"))
            // The counts above are the floor's last: from here, only the floor's-end refund lets a copy of u reach Bob.
            val runsBefore = runsTo(bob)
            val secondPassesBefore = secondPassesTo(bob)
            // Loss 6's run owes a reset second pass a few minutes on (ADR 2026-10.dmgw), and the step to it may also cross loss
            // 1's floor end (loss 6 lands 350 min after loss 1).
            // lab-lint: allow clock-jump-over-48h — minutes, to loss 6's second pass
            lab.clock.advance(ResetReseal.SECOND_PASS_MS + FLOOR_SLACK_MS)
            assertTrue(
                "loss 6's second pass never went",
                lab.tryAwait(1) {
                    alice.tick()
                    if (secondPassesTo(bob) >= secondPassesBefore + 1) 1 else 0
                },
            )
            // Past the floor whichever early run stamped it, if the cause still waits: loss 1's refund may wait for the new
            // session's scope to reach Alice's table and land a pass later. Loss 6's second pass took no push meanwhile.
            if (alice.sessionSetWith(bob)?.set?.pendingRefund != null) {
                val drained = alice.manager.spoolCopyCountOf("f:$u").single()
                assertEquals("pushes unchanged by the drain: $drained", SpoolCopies.MAX_PUSHES + pastCap, drained.pushes)
                assertEquals("floored pushes unchanged by the drain: $drained", pastCap, drained.floorPushes.size)
                // lab-lint: allow clock-jump-over-48h — 6 h, past the refund floor
                lab.clock.advance(SpoolCopies.REFUND_FLOOR_MS + FLOOR_SLACK_MS)
            }
            // Alice's 60 s pass takes the cause as a refund: the scenario's tick, or the node's own timed round if that one holds
            // the claim when the tick comes, so it waits for the settle rather than read the cause once.
            val taken =
                lab.tryAwait(1) {
                    alice.tick()
                    if (alice.sessionSetWith(bob)?.set?.pendingRefund == null) 1 else 0
                }
            assertTrue("the cause was never taken: ${alice.sessionSetWith(bob)?.set}", taken)
            // No second seal of u past the floor's counts: no re-seal run went, and the one second pass was loss 6's own (a run
            // at the floor's end would arm a new pass, not due for minutes).
            assertEquals("no re-seal run at the floor's end", runsBefore, runsTo(bob))
            assertEquals("loss 6's second pass alone", secondPassesBefore + 1, secondPassesTo(bob))
            // Delivery past the cap under stale re-seals is a follow-up; #434.
        }

    /**
     * What the counting rules imply for floored loss [loss], from the entry [before] it to [now], and how many pushes past the
     * count it took (0 or 1). Each of the first [SpoolCopies.MAX_FLOOR_GRANTS] floored runs counts exactly one grant, whether
     * its session's scope was new to the entry or already an ordinary place (revision 208), and the capped run, the last
     * loss, finds the four taken and is granted nothing, neither a place nor a push. A loss's recorded re-seal takes at most
     * one push past the count (revision 204), only once the entry is at the cap, and only in the scope its own grant just
     * reached, so the pushes past the count never outnumber the grants; past the cap, every push is a floor push. Whether a
     * loss's copy found the entry at the cap depends on the order its copies push in, so each loss is checked against what
     * the rules allow, not a fixed outcome; but a loss granted while the entry was already at the cap takes the push past it.
     */
    private fun floorRulesHold(
        loss: Int,
        before: SpoolCopies.EntryView,
        now: SpoolCopies.EntryView,
    ): Int {
        val grew = now.floorPushes.size - before.floorPushes.size
        assertTrue("loss $loss took at most one push past the count: before $before, now $now", grew in 0..1)
        assertTrue("floor pushes are kept: before $before, now $now", now.floorPushes.containsAll(before.floorPushes))
        assertTrue("floor grants are kept: before $before, now $now", now.floorPlaces.containsAll(before.floorPlaces))
        if (grew == 1) assertTrue("only at the cap: $now", now.pushes > SpoolCopies.MAX_PUSHES)
        val granted = now.floorPlaces - before.floorPlaces
        assertTrue(
            "a push past the count only in this loss's granted scope: before $before, now $now",
            granted.containsAll(now.floorPushes - before.floorPushes),
        )
        if (loss < LOSSES) {
            // Losses 2 to 5: the first four floored runs, each one grant, new scope or ordinary place alike.
            assertEquals("floored loss $loss counts one grant: before $before, now $now", 1, granted.size)
        } else {
            assertEquals("the four grants were taken before the capped run: $before", SpoolCopies.MAX_FLOOR_GRANTS, before.floorPlaces.size)
            assertEquals("the capped run is granted nothing: $now", before.floorPlaces, now.floorPlaces)
            assertEquals("the capped run takes no push past the count: $now", 0, grew)
        }
        if (granted.isNotEmpty() && before.pushes >= SpoolCopies.MAX_PUSHES) {
            assertEquals("loss $loss was granted at the cap: before $before, now $now", 1, grew)
        }
        if (now.pushes >= SpoolCopies.MAX_PUSHES) {
            assertEquals("past the cap, only floor pushes: $now", SpoolCopies.MAX_PUSHES + now.floorPushes.size, now.pushes)
        }
        return grew
    }

    /**
     * Waits until Alice has nothing left to push of [countKey] toward the relay, and answers its count: no re-seal run toward
     * [bob] in flight, her 60 s pass run (so a second pass fallen due goes), and a round forced over every scope
     * ([MeshManager.refreshRelays]) has run to its end with the workers idle and left the count as the previous such round
     * did. It can't read early: idle holds only once a round that started after the forcing mark finished with nothing marked
     * since, and that round offers every held copy to every scope; a copy still pushable would have moved the count.
     */
    private suspend fun awaitQuiet(
        alice: LabNode,
        bob: LabNode,
        countKey: String,
        // The loss's new session's scope is in Alice's table: a derivation still pending could add its copies after.
        tableHasLoss: suspend () -> Boolean,
    ): SpoolCopies.EntryView {
        var last: SpoolCopies.EntryView? = null
        var quiet: SpoolCopies.EntryView? = null
        assertTrue(
            "alice never went quiet: ${alice.manager.spoolCopyCountOf(countKey)}",
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                if (alice.resealInFlight(bob) || !tableHasLoss()) return@tryAwait 0
                // Alice's 60 s pass too: a reset second pass fallen due goes, so its copies are among those the round offers.
                alice.tick()
                alice.manager.refreshRelays()
                // The forced round runs to its end before the count is read; a round still running reads as not settled.
                if (!lab.tryAwait(1) { if (alice.manager.spoolRelaysIdle()) 1 else 0 }) return@tryAwait 0
                val now = alice.manager.spoolCopyCountOf(countKey).singleOrNull()
                val settled = now != null && now == last && alice.manager.spoolRelaysIdle() && !alice.resealInFlight(bob)
                last = now
                if (settled) quiet = now
                if (settled) 1 else 0
            },
        )
        return checkNotNull(quiet)
    }

    /** Alice's §6 re-seal runs toward [peer] so far, by their log line (`InboundPipeline.runSetResealOnce`). */
    private fun runsTo(peer: LabNode): Int = ShadowLog.getLogs().count { it.msg.startsWith("$RUN_LINE${peer.nodeId} ") }

    /** Alice's reset second passes toward [peer] so far, by their log line (`MeshManager.resealSecondPass`), logged even for 0 rows. */
    private fun secondPassesTo(peer: LabNode): Int = ShadowLog.getLogs().count { it.msg.startsWith("$SECOND_PASS_LINE${peer.nodeId}:") }

    /** Waits until [alice] has heard a loss from [bob] on their link. */
    private suspend fun awaitHeardOnTheRadio(
        alice: LabNode,
        bob: LabNode,
    ) {
        assertTrue(
            "alice never heard bob's loss: her set ${alice.sessionSetWith(bob)?.set}",
            lab.tryAwait(1) {
                bob.tick()
                if (alice.metrics.keys().dmLossesHeard >= 1) 1 else 0
            },
        )
    }

    private companion object {
        /** Bob's reinstalls in [aFifthFloorRunGrantsNothingAndTheDmWaitsForTheFloorsEnd]: one refund, four grants, one capped. */
        const val LOSSES = 6

        /** Between reinstalls: past the 60 min replacement floor, six inside one 6 h refund floor. */
        const val REINSTALL_GAP_MS = 70 * 60_000L

        /** Past the floor's end. */
        const val FLOOR_SLACK_MS = 2 * 60_000L

        /** The start of a re-seal run's log line, its peer's id next. */
        const val RUN_LINE = "session set: re-sealing our unacked DMs to "

        /** The start of a reset second pass's log line, its peer's id next. */
        const val SECOND_PASS_LINE = "reset re-seal second pass to "

        /** A scope id's hex prefix, for a failure message. */
        const val SCOPE_HEX = 8

        /** Past custody's 24 h life for u's original, and well inside the spool's 48 h for its copies. */
        const val CUSTODY_DAY_PAST_MS = 25 * 60 * 60_000L
    }
}

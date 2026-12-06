package app.getknit.knit.mesh.lab

import app.getknit.knit.data.PeerPqRepository
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.PartialBlobs
import app.getknit.knit.mesh.Peer
import app.getknit.knit.mesh.PqAskPlanner
import app.getknit.knit.mesh.PqSenderFloor
import app.getknit.knit.mesh.PqStrangerBucket
import app.getknit.knit.mesh.crypto.pq.PqReadiness
import app.getknit.knit.mesh.protocol.KeyReqContent
import app.getknit.knit.mesh.protocol.PqWant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What a modified client or an unproven link can make a `pqkeys` holder do (ADR 2026-11.d97g; the pqxdh contract §4
 * and §5, revisions 8, 10 and 12; the security reviews' bounds): one frame a fork sends per case, and what the mesh must
 * not do with it. [PqKeysLabTest] is the honest paths. A fork's identities are [LabSybil]s flooded by a plain node, which
 * custodies none of what it floods, so the honest stores are each oracle's custody leg (`custodyAcross`).
 */
@RunWith(RobolectricTestRunner::class)
class PqKeysForkLabTest {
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
     * Revision 12: a holder keeps an asker only when the link proved the asker's id. Kim, whom Alice keeps, asks her over a
     * proven lab link for Pat's frame and gets it. Ivy, whom she does not keep, gets only Alice's own frame until Alice
     * accepts her; her next ask then gets Pat's too (an ask is never forwarded: Ivy's own `keyreq` is what reaches Alice).
     * Last, with Kim gone, a fork on an unproven link that claims Kim's id asks for both: one frame per ask, Alice's own.
     * The `proven` here comes from the lab pipe through the router's dispatch, which `KeyExchangePqTest` never crosses.
     */
    @Test
    fun aHolderKeepsAnAskerOnlyOverALinkThatProvedItsId() =
        runBlocking {
            val pat = lab.pqNode("pat")
            val alice = lab.pqNode("alice")
            val kim = lab.pqNode("kim")
            val ivy = lab.pqNode("ivy")
            lab.link(pat, alice)
            lab.awaitAcquainted(pat, alice)
            lab.awaitPinned(alice, pat, pat.publishedVersion())
            // Alice's own first flood went to Pat alone: Kim and Ivy ask her for it too.
            lab.awaitFlooded(alice)
            // Pat's flood is past: Kim and Ivy can have his frame only by asking Alice.
            // Alice's relay of Pat's flood reads its targets in its jitter: a copy that names Kim or Ivy is lost.
            lab.link(alice, kim) { alice.transport.lossy(kim.transport) { it.relay && it.isPqKeysFrom(pat) } }
            lab.link(alice, ivy) { alice.transport.lossy(ivy.transport) { it.relay && it.isPqKeysFrom(pat) } }
            lab.awaitAcquainted(pat, alice, kim, ivy)
            lab.befriend(alice, kim)
            kim.accept(pat.nodeId)
            ivy.accept(pat.nodeId)
            ivy.accept(alice.nodeId)
            lab.awaitWant(kim, pat, pat.publishedVersion())
            lab.awaitWant(ivy, pat, pat.publishedVersion())
            val patFrame = checkNotNull(pat.publishedPqKeysId())
            val aliceFrame = checkNotNull(alice.publishedPqKeysId())

            kim.reoffer()
            ivy.reoffer()
            lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
            kim.reoffer()
            ivy.reoffer()
            lab.awaitPinned(kim, pat, pat.publishedVersion())
            lab.awaitPinned(ivy, alice, alice.publishedVersion())
            withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }
            // Each also wants Alice's own frame (her flood went out before they linked): she answers that to anyone.
            assertEquals(
                "a kept asker on a proven link gets the third author's frame",
                setOf(aliceFrame, patFrame),
                alice.pqKeysSentTo(kim, relay = false).toSet(),
            )
            assertEquals(
                "an asker outside the keep set gets the holder's own alone",
                listOf(aliceFrame),
                alice.pqKeysSentTo(ivy, relay = false),
            )
            assertNull(ivy.pqKeysOf(pat.nodeId))

            lab.befriend(alice, ivy)
            lab.clock.advance(PqAskPlanner.FIRST_COOLDOWN_MS + PQ_SLACK_MS)
            ivy.reoffer()
            lab.awaitPinned(ivy, pat, pat.publishedVersion())
            assertEquals("kept now, ivy gets pat's frame", listOf(aliceFrame, patFrame), alice.pqKeysSentTo(ivy, relay = false))

            claimedIdGetsOnlyTheHoldersOwnFrame(alice, kim, pat)

            lab.link(alice, kim)
            lab.awaitAcquainted(pat, alice, kim, ivy)
            assertEquals("the honest pair's custody agrees", alice.custodyFingerprint(), kim.custodyFingerprint())
            lab.assertConverged(listOf(pat, alice, kim, ivy), atLeast = 0) { Conversations.NEARBY }
        }

    /**
     * A fork floods `pqkeys` frames under one pinned identity, each with a bad `idk.sig` at one fixed version: the first
     * reaches the ML-DSA verify and is refused, the rest stop at the stranger floor (`PQKEYS_SENDER_FLOOR`) until the
     * hour has passed. A contact's frame stays pinned, and the contact is never floored: its next rotation pins at once.
     */
    @Test
    fun aForksBadSignaturesBuyOneVerifyAnHourAndAContactStaysPinned() =
        runBlocking {
            val alice = lab.pqNode("alice")
            val pat = lab.pqNode("pat")
            val fork = lab.node("fork", board = false)
            lab.linkAll(alice to pat, alice to fork)
            lab.awaitAcquainted(alice, pat, fork)
            lab.befriend(alice, pat)
            lab.awaitPinned(alice, pat, pat.publishedVersion())
            val sybil = LabSybil(seed = 41, name = "sybil")
            fork.flood(sybil.profile(alice.now()))
            assertTrue("alice never pinned the sybil", lab.tryAwait(1) { if (alice.pinned(sybil.nodeId) != null) 1 else 0 })

            val version = alice.now()
            repeat(FORGED) { fork.flood(sybil.pqKeys(version, badIdkSig = true)) }
            lab.await(FORGED) { (alice.drops(DropReason.PQKEYS_IDK_SIG_INVALID) + alice.drops(DropReason.PQKEYS_SENDER_FLOOR)).toInt() }
            assertEquals("one verify", 1L, alice.drops(DropReason.PQKEYS_IDK_SIG_INVALID))
            assertEquals("the rest floored", FORGED - 1L, alice.drops(DropReason.PQKEYS_SENDER_FLOOR))

            lab.clock.advance(PqSenderFloor.FLOOR_MS + PQ_SLACK_MS)
            fork.flood(sybil.pqKeys(version, badIdkSig = true))
            lab.await(2) { alice.drops(DropReason.PQKEYS_IDK_SIG_INVALID).toInt() }
            assertFalse("a bad frame pins nothing", alice.pqPinned(sybil.nodeId))
            assertEquals(pat.publishedVersion(), alice.pqKeysOf(pat.nodeId)?.version)

            pat.rotatePrekeysNow()
            lab.awaitPinned(alice, pat, pat.publishedVersion())
            // The fork floods frames it never custodies itself: the honest stores are the custody oracle.
            lab.assertConverged(listOf(alice, pat, fork), atLeast = 0, custodyAcross = listOf(alice, pat)) { Conversations.NEARBY }
        }

    /** Step 4 (revisions 1 and 8): a frame dated past the skew window and one older than 28 days are refused, nothing stored. */
    @Test
    fun aFarFutureAndAMonthOldFrameAreRefusedAndNothingIsStored() =
        runBlocking {
            val alice = lab.pqNode("alice")
            val fork = lab.node("fork", board = false)
            lab.link(alice, fork)
            lab.awaitAcquainted(alice, fork)
            val sybil = LabSybil(seed = 42, name = "sybil")
            fork.flood(sybil.profile(alice.now()))
            assertTrue("alice never pinned the sybil", lab.tryAwait(1) { if (alice.pinned(sybil.nodeId) != null) 1 else 0 })

            val now = alice.now()
            fork.flood(sybil.pqKeys(version = now + FUTURE_MS, sentAt = now))
            fork.flood(sybil.pqKeys(version = now - PqReadiness.PQ_PREKEY_MAX_AGE_MS - PQ_DAY_MS, sentAt = now))
            lab.await(1) { alice.drops(DropReason.PQKEYS_FUTURE).toInt() }
            lab.await(1) { alice.drops(DropReason.PQKEYS_AGED).toInt() }
            assertNull(alice.pqKeysOf(sybil.nodeId))
            assertFalse(alice.pqPinned(sybil.nodeId))
            lab.assertConverged(listOf(alice, fork), atLeast = 0, custodyAcross = listOf(alice)) { Conversations.NEARBY }
        }

    /** The pqxdh contract §5: a reader takes at most 32 wants from one `keyreq`, so a want past the 32nd is never answered. */
    @Test
    fun aKeyRequestsWantsPastThe32ndAreNeverRead() =
        runBlocking {
            val alice = lab.pqNode("alice")
            val fork = lab.node("fork", board = false)
            // Alice's flood crosses this link at the link-up; her answer under the same id and signature still crosses after it
            // (`FrameKey`'s own key for a point-to-point `pqkeys`).
            lab.link(alice, fork)
            lab.awaitAcquainted(alice, fork)
            val sybil = LabSybil(seed = 43, name = "sybil")
            fork.flood(sybil.profile(alice.now()))
            assertTrue("alice never pinned the sybil", lab.tryAwait(1) { if (alice.pinned(sybil.nodeId) != null) 1 else 0 })
            val own = PqWant(alice.nodeId, alice.publishedVersion())
            val filler = (0 until OVERSIZED_ASK).map { PqWant(LabSybil(seed = 1_000 + it, name = "x$it").nodeId, 0L) }

            fork.transport.send(sybil.keyRequest(filler.take(KeyReqContent.MAX_PQ_WANTS) + own, alice.now()), Peer(alice.nodeId))
            withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }
            assertEquals("the 33rd want is never read", emptyList<String>(), alice.pqKeysSentTo(fork, relay = false))

            fork.transport.send(sybil.keyRequest(filler.take(KeyReqContent.MAX_PQ_WANTS - 1) + own, alice.now()), Peer(alice.nodeId))
            val answered = lab.tryAwait(1) { alice.pqKeysSentTo(fork, relay = false).size }
            assertTrue(
                "alice never answered the 32nd want: served=${alice.metrics.keys().keysServed} " +
                    "stored=${alice.manager.storedPqKeys(alice.nodeId)?.version} own=${own.v}",
                answered,
            )
            assertEquals(listOf(alice.publishedPqKeysId()), alice.pqKeysSentTo(fork, relay = false))
            lab.assertConverged(listOf(alice, fork), atLeast = 0, custodyAcross = listOf(alice)) { Conversations.NEARBY }
        }

    /**
     * A crowd of fresh identities, each with a valid frame, against the two bounds a stranger's `pqkeys` frame meets: the
     * verify budget all strangers share (the pqxdh contract §4, "What a verify costs", revision 42) and the stranger
     * pool's byte cap (§5, revision 39). The oracle, in order:
     *
     * 1. **The bucket bounds a swarm.** [SWARM] strangers' frames inside one refill window: the bucket ([PqStrangerBucket])
     *    pins its [PqStrangerBucket.CAPACITY], plus at most one per [PqStrangerBucket.REFILL_MS] the swarm took on the lab
     *    clock, and refuses the rest as `PQKEYS_SENDER_FLOOR`. The calendar runs at a tenth of the wall's rate through the
     *    swarm, and any refill the swarm's span on the lab clock allows is allowed for.
     * 2. **A refusal costs the sender nothing later.** The refused and the rest of the crowd, flooded in batches of at most
     *    the capacity with the calendar advanced to refill the bucket before each, all pin and none is refused: a refused
     *    frame reached no verify, so it started no sender's hour ([PqSenderFloor]).
     * 3. **The pool stays under its cap, and a contact's pin survives.** Past the byte cap the strangers' frames are evicted
     *    oldest stored first (the swarm's, stored a refill before any batch), every pin kept; the contact's frame stays.
     *
     * Pat, the contact, pins before the swarm, so his pin never waits on the bucket: his frame takes a token only if it
     * lands before `befriend` makes him a contact, from a bucket still full (no stranger's frame precedes his), and the
     * advance before the swarm gives that token back.
     */
    @Test
    fun aCrowdOfSybilFramesStaysUnderThePoolCapAndAContactsPinSurvives() =
        runBlocking {
            val alice = lab.pqNode("alice")
            val pat = lab.pqNode("pat")
            val fork = lab.node("fork", board = false)
            lab.link(alice, pat)
            lab.awaitAcquainted(alice, pat)
            lab.befriend(alice, pat)
            lab.awaitPinned(alice, pat, pat.publishedVersion())
            lab.unlink(alice, pat)
            lab.link(alice, fork)
            lab.awaitAcquainted(alice, fork)

            val sybils = (0 until CROWD).map { LabSybil(seed = 2_000 + it, name = "s$it") }
            val at = alice.now()
            sybils.forEach { fork.flood(it.profile(at)) }
            lab.await(CROWD) { sybils.count { alice.pinned(it.nodeId) != null } }
            val pins = { alice.metrics.keys().pqKeysPinned }
            val refusals = { alice.drops(DropReason.PQKEYS_SENDER_FLOOR) }

            // 1. A full bucket, then more strangers' frames than it holds, inside one refill window.
            lab.clock.advance(PqStrangerBucket.CAPACITY * PqStrangerBucket.REFILL_MS)
            val swarm = sybils.take(SWARM)
            val pinsBefore = pins()
            val refusalsBefore = refusals()
            lab.clock.pace(0)
            val took =
                try {
                    val from = alice.now()
                    swarm.forEach { fork.flood(it.pqKeys(from)) }
                    lab.await(SWARM) { (pins() - pinsBefore + refusals() - refusalsBefore).toInt() }
                    alice.now() - from
                } finally {
                    lab.clock.endPace()
                }
            val pinned = pins() - pinsBefore
            assertTrue(
                "a full bucket pins ${PqStrangerBucket.CAPACITY} of $SWARM, and one more a refill at most: pinned $pinned, " +
                    "refused ${refusals() - refusalsBefore}, in $took ms of the lab clock",
                pinned in PqStrangerBucket.CAPACITY..PqStrangerBucket.CAPACITY + took / PqStrangerBucket.REFILL_MS,
            )

            // 2. The refused and the rest of the crowd, a bucket's worth at a time, each batch behind a refill.
            val swarmPinned = swarm.filter { alice.pqPinned(it.nodeId) }.toSet()
            val refusedBySwarm = refusals()
            (swarm - swarmPinned + sybils.drop(SWARM)).chunked(PqStrangerBucket.CAPACITY).forEach { batch ->
                lab.clock.advance(batch.size * PqStrangerBucket.REFILL_MS)
                val before = pins()
                val version = alice.now()
                batch.forEach { fork.flood(it.pqKeys(version)) }
                lab.await((before + batch.size).toInt()) { pins().toInt() }
            }
            assertEquals("a refilled bucket refuses no batch", refusedBySwarm, refusals())
            // The pin is counted before the pool's bound runs on that frame: the bound is done once the frame is handled.
            withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }

            // 3. The pool's cap, oldest stored first, and the contact.
            assertTrue("the pool passed its cap: ${alice.pqPoolBytes()}", alice.pqPoolBytes() <= PeerPqRepository.POOL_MAX_BYTES)
            val evicted = sybils.filter { alice.pqKeysOf(it.nodeId) == null }
            assertTrue("the crowd never reached the cap", evicted.isNotEmpty())
            assertTrue(
                "evicted oldest stored first, the swarm's: ${evicted.map { sybils.indexOf(it) }}",
                swarmPinned.containsAll(evicted),
            )
            assertTrue("an evicted stranger keeps its pin", sybils.all { alice.pqPinned(it.nodeId) })
            assertEquals("the contact's frame survives", pat.publishedVersion(), alice.pqKeysOf(pat.nodeId)?.version)
            lab.assertConverged(listOf(alice, fork), atLeast = 0, custodyAcross = listOf(alice)) { Conversations.NEARBY }
        }

    /**
     * A bare radio end under [claimedId], linked to [holder] over a link that proved nobody's id (a HELLO from a build
     * before the link proof, or a forger's): no stack behind it, only what a scenario sends through it.
     */
    private fun claimLink(
        holder: LabNode,
        claimedId: String,
    ): LabTransport {
        val dir =
            kotlin.io.path
                .createTempDirectory("claim")
                .toFile()
        val end =
            LabTransport(claimedId, java.io.File(dir, "rx"), PartialBlobs(java.io.File(dir, "partials"), now = holder.now), null, null)
        end.clock = holder.now
        holder.transport.connect(end, proven = false)
        return end
    }

    /**
     * With [kept] gone, a fork on an unproven link claims its id and asks [holder] for [third]'s frame and the holder's
     * own: the HELLO id is a claim (#232), so the holder keeps nobody on it and answers its own frame alone, once.
     */
    private suspend fun claimedIdGetsOnlyTheHoldersOwnFrame(
        holder: LabNode,
        kept: LabNode,
        third: LabNode,
    ) {
        lab.unlink(holder, kept)
        val sybil = LabSybil(seed = 44, name = "sybil")
        val claim = claimLink(holder, kept.nodeId)
        claim.send(sybil.profile(holder.now()), null)
        assertTrue("${holder.name} never pinned the sybil", lab.tryAwait(1) { if (holder.pinned(sybil.nodeId) != null) 1 else 0 })
        val before = holder.pqKeysSentTo(kept, relay = false).size
        val wants = listOf(PqWant(third.nodeId, third.publishedVersion()), PqWant(holder.nodeId, holder.publishedVersion()))
        claim.send(sybil.keyRequest(wants, holder.now()), Peer(holder.nodeId))
        lab.await(before + 1) { holder.pqKeysSentTo(kept, relay = false).size }
        withContext(Dispatchers.Default) { holder.transport.awaitInboundDrained() }
        assertEquals(
            "one frame per ask, the holder's own",
            listOf(holder.publishedPqKeysId()),
            holder.pqKeysSentTo(kept, relay = false).drop(before),
        )
        // lab-lint: allow direct-disconnect — the claimed link is no LabNode's: there is no lab.unlink for it.
        holder.transport.disconnect(claim)
        holder.transport.awaitNeighborsObserved()
        withContext(Dispatchers.Default) { holder.transport.awaitInboundDrained() }
    }

    private companion object {
        const val FUTURE_MS = 10 * 60_000L
        const val FORGED = 4
        const val OVERSIZED_ASK = 40

        // Past `PeerPqRepository.POOL_MAX_BYTES` at ~9.3 kB a frame (the cap is not a lab knob: the manager builds the repository).
        const val CROWD = 120

        // More strangers' frames at once than the bucket holds (it is not a lab knob either: the pipeline builds it).
        const val SWARM = PqStrangerBucket.CAPACITY + 8
    }
}

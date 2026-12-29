package app.getknit.knit.mesh.lab

import app.getknit.knit.data.message.Conversations
import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.PqAskPlanner
import app.getknit.knit.mesh.crypto.pq.PqReadiness
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.PqWant
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.spool.FakeSpool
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
 * How a `pqkeys` frame reaches a peer across real stacks (ADR 2026-11.d97g; the pqxdh contract §4 and §5, revisions 3 to
 * 10). `pqkeys` is never custodial: it travels as one flood at a publish (or at the first link-up after an unlinked one),
 * as a point-to-point answer to a `keyreq`'s `pq` want, and over the spool as one persisted wrapper. Each scenario pins
 * what one of those paths may and may not do between nodes, which `KeyExchangePqTest` and `InboundPipelineTest` see one
 * half of each.
 *
 * Every node here boots with [LabLimits.postQuantum] (but the plain relays and the "build without it" members) and with
 * no board, so no LoRa copy races the radio paths a scenario counts; `pqkeys` never rides a board anyway. The asks' grace
 * and cooldowns and the stranger floor run on the lab clock, so a scenario moves them with a jump and a poke
 * ([LabNode.reoffer]), never by sitting them out.
 */
@RunWith(RobolectricTestRunner::class)
class PqKeysLabTest {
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
     * Revision 9: Alice mints and publishes with nothing linked, so her frame is recorded with its flood owed. A restart
     * between the record and the link keeps the record and the flag and publishes nothing new. At the first link-up she
     * floods it once, the same frame under the recorded id; Bob pins her keys at the published version and the flag
     * clears. Bob's own unlinked publish goes the same way. Then a DM each way, the first sealed toward a ready peer.
     */
    @Test
    fun aPublishWithNothingLinkedFloodsOnceAtTheFirstLinkUpAcrossARestart() =
        runBlocking {
            val alice = lab.pqNode("alice")
            lab.awaitPublished(alice)
            val version = checkNotNull(alice.publishedPqKeys()).version
            val id = checkNotNull(alice.publishedPqKeysId())
            assertTrue("a publish with nothing linked owes its flood", alice.pqFloodOwed())

            alice.restart()
            assertEquals("a restart publishes nothing new", version, alice.publishedPqKeys()?.version)
            assertEquals("the record keeps its id across the restart", id, alice.publishedPqKeysId())
            assertTrue("the owed flood survives the restart", alice.pqFloodOwed())

            val bob = lab.pqNode("bob")
            lab.awaitPublished(bob)
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.awaitPinned(bob, alice, version)
            lab.awaitPinned(alice, bob, checkNotNull(bob.publishedPqKeys()).version)
            assertTrue("alice's flood flag never cleared", lab.tryAwait(1) { if (alice.pqFloodOwed()) 0 else 1 })
            assertFalse(bob.pqFloodOwed())

            assertEquals("one flood of the recorded frame, under its id", listOf(id), alice.pqKeysSentTo(bob, relay = true))
            assertEquals("no answer beside the flood", emptyList<String>(), alice.pqKeysSentTo(bob, relay = false))
            // The counter moves after the pin's write returns: each side has handled what it was handed first.
            withContext(Dispatchers.Default) { listOf(alice, bob).forEach { it.transport.awaitInboundDrained() } }
            assertEquals("one pin each way", 1L to 1L, alice.metrics.keys().pqKeysPinned to bob.metrics.keys().pqKeysPinned)

            assertTrue(alice.sendDm(bob, "hello"))
            lab.await(1) { bob.decrypted(bob.dmWith(alice)).size }
            assertTrue(bob.sendDm(alice, "hi"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2) { it.dmWith(if (it === alice) bob else alice) }
        }

    /**
     * Revision 43: a release build defaults post-quantum off, and a phone that ran a debug build first takes it over an
     * identity that has published its `pqkeys`. Alice publishes, then restarts as that release build ([LabNode.postQuantum]
     * off), and only then meets Carol. She stays on (§2): she pins Carol's `pqkeys`, which a build with post-quantum off
     * never does, and their first session stands on a post-quantum root, with a DM each way. An existing session would
     * prove nothing here: a confirmed post-quantum root carries on under a switch that is off.
     */
    @Test
    fun aBuildDefaultingOffStaysOnOverAPublishedIdentity() =
        runBlocking {
            val alice = lab.pqNode("alice")
            lab.awaitPublished(alice)
            val version = checkNotNull(alice.publishedPqKeys()).version

            alice.postQuantum = false
            alice.restart()
            val carol = lab.pqNode("carol")
            lab.awaitPublished(carol)
            lab.link(alice, carol)
            lab.awaitAcquainted(alice, carol)
            lab.befriend(alice, carol)
            lab.awaitPinned(carol, alice, version)
            lab.awaitPinned(alice, carol, checkNotNull(carol.publishedPqKeys()).version)
            assertTrue(alice.sendDm(carol, "from the release build"))
            lab.await(1) { carol.count(alice, "from the release build") }
            assertTrue(carol.sendDm(alice, "to the release build"))
            lab.await(1) { alice.count(carol, "to the release build") }
            lab.awaitOneRoot(alice, carol)
            lab.assertConverged(listOf(alice, carol), atLeast = 2) { it.dmWith(if (it === alice) carol else alice) }
        }

    /**
     * Revisions 1 and 6: Bob misses Alice's rotation. Alice, Bob and Carol are contacts beside Ray, a plain relay with
     * post-quantum off. Bob is cut, Alice rotates, and her new flood reaches Carol and Ray: Carol pins it, Ray keeps
     * nothing. Bob comes back through Ray alone and learns the new `pqv` from Alice's custodied profile. He wants her
     * frame, but past the grace he asks nobody: Ray carries no `CAP_PQ`. Linked to Alice (whose answers to him are lost),
     * he asks her alone twice, Carol's link-up in between waiving nothing; only then is Carol asked, who keeps him and
     * answers once. Nothing more is asked or answered after the pin.
     *
     * Alice's second ask doubles the cooldown to 60 s, so Carol is asked at the first re-offer a cooldown later, at most
     * [PqAskPlanner.WIDEN_FANOUT] asks wide: a third ask of Alice may go beside hers.
     */
    @Test
    fun aMissedRotationIsAskedOfTheAuthorTwiceThenOfAPqNeighbourNeverOfOneWithoutTheBit() =
        runBlocking {
            val cast = rotationCast()
            val (alice, bob, carol) = cast
            val ray = cast[3]
            val v2 = rotateWhileBobIsCut(alice, bob, carol, ray)

            // Ray's relay of the v2 flood reads its targets 0–150 ms after it landed, so it may name Bob: the air loses it.
            lab.link(bob, ray) { ray.transport.lossy(bob.transport) { it.relay && it.isPqKeysFrom(alice) } }
            lab.awaitAcquainted(bob, ray)
            lab.awaitWant(bob, alice, v2)
            bob.reoffer() // the want's first sight, if no pass has read it yet
            lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
            bob.reoffer()
            withContext(Dispatchers.Default) { ray.transport.awaitInboundDrained() }
            assertEquals("a neighbour without CAP_PQ is never asked", emptyList<PqWant>(), bob.pqAsksTo(ray))

            askAliceAloneTwice(alice, bob, carol, ray)
            withContext(Dispatchers.Default) { listOf(alice, bob, carol, ray).forEach { it.transport.awaitInboundDrained() } }
            assertTrue(
                "bob pinned v2 before carol was asked: ${copiesTo(bob, alice, listOf(alice, carol, ray))}",
                bob.pqKeysOf(alice.nodeId)?.version != v2,
            )
            lab.clock.advance(2 * PqAskPlanner.FIRST_COOLDOWN_MS + PQ_SLACK_MS)
            bob.reoffer()
            lab.awaitPinned(bob, alice, v2)
            val asks =
                bob.transport.keyAsks
                    .filter { ask -> ask.pq.any { it.n == alice.nodeId } }
                    .map { it.to }
            assertEquals("alice twice, then carol: $asks", listOf(alice.nodeId, alice.nodeId), asks.take(2))
            assertEquals("carol asked once, in the third round: $asks", listOf(carol.nodeId), asks.drop(2).filter { it != alice.nodeId })
            assertEquals("carol answers once", 1, carol.pqKeysSentTo(bob, relay = false).size)

            val asked = bob.transport.keyAsks.size
            lab.clock.advance(PqAskPlanner.MAX_COOLDOWN_MS + PQ_SLACK_MS)
            bob.reoffer()
            withContext(Dispatchers.Default) { listOf(alice, carol, ray).forEach { it.transport.awaitInboundDrained() } }
            assertEquals("a pinned want is asked no more", asked, bob.transport.keyAsks.size)
            assertEquals("and answered no more", 1, carol.pqKeysSentTo(bob, relay = false).size)
            assertTrue(bob.pqAsksTo(ray).isEmpty())

            alice.transport.lossy(bob.transport)
            lab.assertConverged(listOf(alice, bob), atLeast = 2, carriers = listOf(carol, ray)) {
                it.dmWith(if (it === alice) bob else alice)
            }
        }

    /** Which of [from] handed [to] a copy of [author]'s current `pqkeys` frame, flood or answer: a diagnosis. */
    private fun copiesTo(
        to: LabNode,
        author: LabNode,
        from: List<LabNode>,
    ): Map<String, List<String>> {
        val id = author.publishedPqKeysId()
        return from.associate { n ->
            n.name to
                (n.pqKeysSentTo(to, relay = true).map { "flood $it" } + n.pqKeysSentTo(to, relay = false).map { "answer $it" })
                    .filter { it.endsWith(" $id") }
        }
    }

    /** Alice, Bob and Carol, contacts all, each holding the others' first frames and a DM each way between Alice and Bob; Ray. */
    private suspend fun rotationCast(): List<LabNode> {
        val alice = lab.pqNode("alice")
        val bob = lab.pqNode("bob")
        val carol = lab.pqNode("carol")
        val ray = lab.node("ray", board = false)
        lab.linkAll(alice to bob, bob to carol, alice to carol)
        lab.awaitAcquainted(alice, bob, carol)
        // Ray off one corner of the triangle would wait out the relays the corners suppress (each hears a frame twice):
        // linked after, he takes every profile from Alice's custody at the link-up.
        lab.link(alice, ray)
        lab.awaitAcquainted(alice, bob, carol, ray)
        lab.befriend(alice, bob)
        // Carol keeps Alice too: a stranger's second frame inside the hour stops at the floor (`PQKEYS_SENDER_FLOOR`).
        lab.befriend(alice, carol)
        lab.befriend(bob, carol)
        val v1 = alice.publishedVersion()
        lab.awaitPinned(bob, alice, v1)
        lab.awaitPinned(carol, alice, v1)
        assertTrue(alice.sendDm(bob, "before the rotation"))
        lab.await(1) { bob.decrypted(bob.dmWith(alice)).size }
        assertTrue(bob.sendDm(alice, "noted"))
        lab.await(2) { alice.decrypted(alice.dmWith(bob)).size }
        return listOf(alice, bob, carol, ray)
    }

    /** Cuts Bob, rotates Alice's prekeys and waits for Carol's pin of the new frame; returns its version. */
    private suspend fun rotateWhileBobIsCut(
        alice: LabNode,
        bob: LabNode,
        carol: LabNode,
        ray: LabNode,
    ): Long {
        val v1 = alice.publishedVersion()
        lab.unlink(alice, bob)
        lab.unlink(bob, carol)
        alice.rotatePrekeysNow()
        assertTrue("alice never published her rotation", lab.tryAwait(1) { if (alice.publishedVersion() > v1) 1 else 0 })
        val v2 = alice.publishedVersion()
        lab.awaitPinned(carol, alice, v2)
        assertNull("a build with post-quantum off keeps no pqkeys", ray.pqKeysOf(alice.nodeId))
        return v2
    }

    /**
     * Links Bob to Alice (her answers to him lost) and then to Carol, and runs his asks: one at Alice's link-up, none at
     * Carol's, a second of Alice's a cooldown on. Carol is asked from that tick on.
     */
    private suspend fun askAliceAloneTwice(
        alice: LabNode,
        bob: LabNode,
        carol: LabNode,
        ray: LabNode,
    ) {
        val asksOfAlice = { bob.pqAsksTo(alice).count { it.n == alice.nodeId } }
        // Alice's answers to Bob are the air's to lose from the link's first frame (her flood is long gone).
        lab.link(alice, bob) { alice.transport.lossy(bob.transport) { !it.relay && it.isPqKeysFrom(alice) } }
        lab.awaitAcquainted(alice, bob, ray)
        assertTrue("bob never asked alice at the link-up", lab.tryAwait(1) { asksOfAlice() })
        assertEquals("one ask at the link-up: ${bob.transport.keyAsks}", 1, asksOfAlice())
        // Carol's relay of the v2 flood is scheduled after her pin and fires 0–150 ms later in real time (later under load),
        // naming whoever is linked then: the air loses it, as for Ray. Her answers to Bob's asks (relay=false) still cross.
        lab.link(bob, carol) { carol.transport.lossy(bob.transport) { it.relay && it.isPqKeysFrom(alice) } }
        lab.awaitAcquainted(alice, bob, carol, ray)
        assertEquals("carol's link-up asks nothing of alice: ${bob.transport.keyAsks}", 1, asksOfAlice())
        assertEquals(
            "a CAP_PQ neighbour's link-up waives nothing while the author stands alone: ${bob.transport.keyAsks}",
            0,
            bob.pqAsksTo(carol).count { it.n == alice.nodeId },
        )
        lab.clock.advance(PqAskPlanner.FIRST_COOLDOWN_MS + PQ_SLACK_MS)
        bob.reoffer()
        val again = lab.tryAwait(2) { asksOfAlice() }
        assertTrue(
            "bob never asked alice again: ${bob.transport.keyAsks}; holds ${bob.pqKeysOf(alice.nodeId)}; wants ${bob.pqWantsNow()}",
            again,
        )
    }

    /**
     * Bob hears Alice's flood before he holds her profile, so his pipeline drops it unread and remembers its id. Later he
     * keeps her, and her answer to his ask reuses the flood's id: `pqWants` reopens it at the router
     * (`InboundPipeline.reopenPqKeysFor`), so the answer is not taken for a duplicate, and it pins within the grace and one
     * round.
     */
    @Test
    fun anAnswerUnderAFloodIdDroppedUnreadIsReopenedAndPins() =
        runBlocking {
            val alice = lab.pqNode("alice")
            val bob = lab.pqNode("bob")
            val ray = lab.node("ray", board = false)
            lab.link(ray, bob)
            lab.awaitAcquainted(ray, bob)

            ray.transport.hold(bob.transport)
            lab.link(alice, ray)
            lab.awaitAcquainted(alice, ray)
            val id = checkNotNull(alice.publishedPqKeysId())
            assertTrue(
                "ray never relayed alice's flood toward bob",
                lab.tryAwait(1) { ray.transport.held(bob.transport).count { it.isPqKeysFrom(alice) } },
            )
            // The flood alone: her profile (and everything else) is lost here, and the re-link's digest brings the profile.
            // The pipe keeps parking: a relay of her profile still in its jitter would otherwise cross after the release.
            ray.transport.release(bob.transport, keepHolding = true) { batch -> batch.filter { it.isPqKeysFrom(alice) } }
            withContext(Dispatchers.Default) { bob.transport.awaitInboundDrained() }
            assertFalse("bob holds alice's profile before her flood", bob.knows(alice))
            assertNull(bob.pqKeysOf(alice.nodeId))

            lab.unlink(ray, bob)
            lab.link(ray, bob)
            lab.awaitAcquainted(alice, ray, bob)
            bob.accept(alice.nodeId)
            lab.awaitWant(bob, alice, checkNotNull(alice.publishedPqKeys()).version)
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, ray, bob)
            assertNull("no ask inside the grace", bob.pqKeysOf(alice.nodeId))

            lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
            bob.reoffer()
            lab.awaitPinned(bob, alice, checkNotNull(alice.publishedPqKeys()).version)
            assertEquals("the answer reused the flood's id", listOf(id), alice.pqKeysSentTo(bob, relay = false))

            // Bob is ready toward alice, so his first DM is the post-quantum init; she answers it.
            assertTrue(bob.sendDm(alice, "hello"))
            lab.await(1) { alice.decrypted(alice.dmWith(bob)).size }
            assertTrue(alice.sendDm(bob, "hi"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2, carriers = listOf(ray)) { it.dmWith(if (it === alice) bob else alice) }
        }

    /**
     * The blobs review's cell: Bob learns Alice's classical profile only after her `pqkeys` flood has crossed to him, so
     * he dropped it unread (`NO_SENDER_KEY`, noted for a reopen). The link stays up throughout: Ray, who keeps Bob and
     * pinned Alice's flood, relays it ahead of her profile. Bob keeps Alice, and his ask of Ray is answered and pins
     * within one grace of learning her profile — not after the link's 10-minute crossing window, though Ray's answer is
     * the very frame that already crossed that link.
     */
    @Test
    fun aFloodThatBeatTheProfileOverALiveLinkIsAskedForAndPinsWithinAGrace() =
        runBlocking {
            val alice = lab.pqNode("alice")
            val ray = lab.pqNode("ray")
            val bob = lab.pqNode("bob")
            lab.link(ray, bob)
            lab.awaitAcquainted(ray, bob)
            lab.befriend(ray, bob)
            bob.accept(alice.nodeId)
            ray.transport.hold(bob.transport)
            lab.link(alice, ray)
            lab.awaitAcquainted(alice, ray)
            lab.awaitPinned(ray, alice, alice.publishedVersion())
            assertTrue(
                "ray never relayed alice's flood toward bob",
                lab.tryAwait(1) { ray.transport.held(bob.transport).count { it.isPqKeysFrom(alice) } },
            )
            val drops = bob.drops(DropReason.NO_SENDER_KEY)
            // The flood first, everything else (her profile among it) kept parked behind it, then all of it: nothing lost.
            ray.transport.release(bob.transport, keepHolding = true) { batch ->
                batch.filter { it.isPqKeysFrom(alice) } +
                    batch.filterNot { it.isPqKeysFrom(alice) }
            }
            ray.transport.release(bob.transport)
            assertTrue("bob never dropped the flood unread", lab.tryAwait(1) { if (bob.drops(DropReason.NO_SENDER_KEY) > drops) 1 else 0 })
            lab.awaitAcquainted(alice, ray, bob)
            lab.awaitWant(bob, alice, alice.publishedVersion())

            bob.reoffer()
            lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
            bob.reoffer()
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            assertEquals("ray answered once, under the flood's id", listOf(alice.publishedPqKeysId()), ray.pqKeysSentTo(bob, relay = false))
            lab.assertConverged(listOf(alice, ray, bob), atLeast = 0) { Conversations.NEARBY }
        }

    /**
     * The ask's fan-out (the pqxdh contract §5): with the author out of reach and three `CAP_PQ` neighbours none of which
     * holds the frame, Bob asks one of them first and at most [PqAskPlanner.WIDEN_FANOUT] in each cooldown after, never
     * the whole clique at once.
     */
    @Test
    fun anUnanswerableWantAsksOneNeighbourThenAtMostTheFanOutPerCooldown() =
        runBlocking {
            val alice = lab.pqNode("alice")
            val bob = lab.pqNode("bob")
            val near = listOf(lab.pqNode("nora"), lab.pqNode("ned"), lab.pqNode("nell"))
            lab.linkAll(*near.map { bob to it }.toTypedArray())
            lab.awaitAcquainted(bob, *near.toTypedArray())
            // Alice's flood is lost on her one link, so no neighbour of Bob's holds her frame; her profile still reaches him.
            lab.link(alice, near[0]) { alice.transport.lossy(near[0].transport) { it.isPqKeysFrom(alice) } }
            lab.awaitAcquainted(alice, bob, *near.toTypedArray())
            bob.accept(alice.nodeId)
            lab.awaitWant(bob, alice, alice.publishedVersion())
            bob.reoffer()

            val rounds = ArrayList<Int>()
            val cooldowns = listOf(PqAskPlanner.GRACE_MS, PqAskPlanner.FIRST_COOLDOWN_MS, 2 * PqAskPlanner.FIRST_COOLDOWN_MS)
            for (wait in cooldowns) {
                val before = bob.transport.keyAsks.count { ask -> ask.pq.any { it.n == alice.nodeId } }
                lab.clock.advance(wait + PQ_SLACK_MS)
                bob.reoffer()
                withContext(Dispatchers.Default) { near.forEach { it.transport.awaitInboundDrained() } }
                rounds += bob.transport.keyAsks.count { ask -> ask.pq.any { it.n == alice.nodeId } } - before
            }
            assertEquals(
                "one ask first, then the fan-out each cooldown: $rounds",
                listOf(1, PqAskPlanner.WIDEN_FANOUT, PqAskPlanner.WIDEN_FANOUT),
                rounds,
            )
            assertNull(bob.pqKeysOf(alice.nodeId))
            alice.transport.lossy(near[0].transport)
            lab.assertConverged(listOf(alice, bob, *near.toTypedArray()), atLeast = 0) { Conversations.NEARBY }
        }

    /**
     * Revisions 4 and 10: strangers get the flood alone. Sam, whom Alice never accepted, keeps Alice and Pat and asks
     * Alice for both (Pat is not his neighbour; Alice carries the bit and holds Pat's frame). Alice answers for her own
     * id alone, never Pat's, so a stranger can't read her keep set back. She pinned Sam's flood like anyone's, and never
     * wants his frame.
     */
    @Test
    fun aStrangerIsAnsweredOnlyForTheHoldersOwnIdAndNeverAskedOf() =
        runBlocking {
            val pat = lab.pqNode("pat")
            val alice = lab.pqNode("alice")
            val sam = lab.pqNode("sam")
            lab.link(pat, alice)
            lab.awaitAcquainted(pat, alice)
            lab.awaitPinned(alice, pat, pat.publishedVersion())
            // Alice's own first flood went to Pat alone, so Sam asks her for it.
            lab.awaitFlooded(alice)
            // Alice's relay of Pat's flood reads its targets in its jitter, so it may still name Sam: the air loses that copy.
            lab.link(alice, sam) { alice.transport.lossy(sam.transport) { it.relay && it.isPqKeysFrom(pat) } }
            lab.awaitAcquainted(pat, alice, sam)
            lab.awaitPinned(alice, sam, sam.publishedVersion())

            sam.accept(alice.nodeId)
            sam.accept(pat.nodeId)
            lab.awaitWant(sam, alice, alice.publishedVersion())
            lab.awaitWant(sam, pat, pat.publishedVersion())
            sam.reoffer()
            lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
            sam.reoffer()
            lab.awaitPinned(sam, alice, alice.publishedVersion())
            assertTrue("sam never asked alice for pat", sam.pqAsksTo(alice).any { it.n == pat.nodeId })
            withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }

            assertEquals(
                "alice answers a stranger for her own id alone",
                listOf(alice.publishedPqKeysId()),
                alice.pqKeysSentTo(sam, relay = false),
            )
            assertNull("sam never got pat's frame", sam.pqKeysOf(pat.nodeId))
            assertTrue("alice pinned the stranger from his flood", alice.pqKeysOf(sam.nodeId) != null)
            assertTrue("alice never wants a stranger's frame", alice.pqWantsNow().none { it.n == sam.nodeId })
            assertTrue("alice never asked anyone for sam's", alice.transport.keyAsks.none { ask -> ask.pq.any { it.n == sam.nodeId } })
            lab.assertConverged(listOf(pat, alice, sam), atLeast = 0) { Conversations.NEARBY }
        }

    /**
     * Revisions 3, 5 and 10: a pair joined only through the relay. Alice and Bob meet by radio with every `pqkeys` frame
     * lost, so the spool is the only path. Alice's round pushes her one persisted wrapper into their DM scope; Bob pins
     * it, and never floods it on to Carol, his radio neighbour. Dan, a member of another of Alice's scopes whose build has
     * post-quantum off, gets no `pqkeys` blob. The pair then settles on its post-quantum session (a DM each way), which
     * moves its DM scope. A day later Alice re-wraps once, into the scope the pair is on, never pulls her old wrapper back,
     * and both members' scopes converge.
     */
    @Test
    fun aSpoolOnlyPairTakesTheWrapperWhichIsReWrappedOnceADayAndNeverReflooded() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.pqNode("alice", spool = spool, limits = PQ_LIMITS.calendarRounds())
            val bob = lab.pqNode("bob", spool = spool, limits = PQ_LIMITS.calendarRounds())
            val dan = lab.node("dan", LabLimits().calendarRounds(), spool = spool, board = false)
            val carol = lab.pqNode("carol")
            meetWithoutPqKeys(alice, bob)
            meetWithoutPqKeys(alice, dan)
            assertEquals(
                "the radio carried no pqkeys",
                emptyList<String>(),
                alice.pqKeysSentTo(bob, relay = true) + bob.pqKeysSentTo(alice, relay = true),
            )
            lab.link(bob, carol)
            lab.awaitAcquainted(bob, carol)

            lab.awaitPinned(bob, alice, alice.publishedVersion(), timeoutMs = MeshLab.SPOOL_AWAIT_MS)
            lab.awaitPinned(alice, bob, bob.publishedVersion(), timeoutMs = MeshLab.SPOOL_AWAIT_MS)
            val firstId = awaitWrapperIn(alice, bob, spool)

            // A set pair's wrapper goes into every scope of the pair (the session-set contract §11), so it sits in each of
            // them: Alice's own pulls of every one of its blobs are counted, now and again before the oracle.
            suspend fun firstBlobs() = alice.dmScopeFrameIds(bob, spool).filterValues { it == firstId }.keys
            val pullsBefore = firstBlobs().associateWith { spool.pullsBy(alice.name, it) }
            // The session set moves the pair's DM scope when it enters at the next seal (its exported root), so settle the
            // pair on its post-quantum session first, a DM each way over the relay: the first wrapper stays in the scope
            // it went to, and the day's re-wrap goes into the one the pair is on then (a wrapper is the pair's current
            // scope's, which the peer reads; it never follows into a later one).
            val firstScope = alice.dmScopeFrameIds(bob, spool)
            assertTrue(alice.sendDm(bob, "settle from alice"))
            assertTrue(bob.sendDm(alice, "settle from bob"))
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { bob.count(alice, "settle from alice") }
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { alice.count(bob, "settle from bob") }
            assertTrue("the pair in the set", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)
            lab.awaitDmScope(alice, bob)
            lab.awaitDmScope(bob, alice)
            // Both ✓✓s pushed before the day jump: `ScopeSync` builds its pushes from the frames live at the clock, so a ✓✓
            // still waiting for its push when the day passes would age out unpushed. Minutes, not a day, may pass for it.
            lab.awaitTicksOverPacedMinutes(alice, bob)

            val wrappers = setOf(firstId, reWrapADayOn(alice, bob, spool, firstScope))
            // Every copy of the first wrapper, those listed then and any listed since (counted from none): never pulled back.
            for (blob in pullsBefore.keys + firstBlobs()) {
                assertEquals("alice never pulled her old wrapper back from $blob", pullsBefore[blob] ?: 0, spool.pullsBy(alice.name, blob))
            }
            assertTrue("dan's scope never got a pqkeys blob", alice.dmScopeFrameIds(dan, spool).values.none { it in wrappers })
            assertTrue(
                "bob flooded a spool wrapper on his radio",
                bob.transport.sent.none { line -> wrappers.any { " ${FrameType.PQKEYS} $it " in line } },
            )
            assertNull("carol never got alice's frame", carol.pqKeysOf(alice.nodeId))
            assertNull("dan keeps no pqkeys", dan.pqKeysOf(alice.nodeId))

            // The radio again before the oracle: the relay carries no third party's DM-form frames. A day on, every profile
            // in custody is past its TTL: a heal re-stamps each, and the re-links' digests carry them.
            listOf(alice, bob, carol, dan).forEach { it.heal() }
            lab.unlink(bob, carol)
            lab.linkAll(alice to bob, bob to carol, alice to dan)
            reofferUntilCustodyMatches(alice, bob, carol, dan)
            lab.awaitAcquainted(alice, bob, carol, dan)
            // A ✓✓ lost on the way comes back as in the field: on a paced re-answer, or past 8hn6's floor.
            lab.awaitTicksOverPacedMinutes(alice, bob)
            lab.awaitTicksOverPacedMinutes(alice, dan)
            lab.assertConverged(listOf(alice, bob), atLeast = 2, carriers = listOf(carol, dan), conversation = dmOf(alice, bob))
            lab.assertConverged(listOf(alice, dan), atLeast = 2, carriers = listOf(bob, carol), conversation = dmOf(alice, dan))
        }

    /**
     * Round-4 (crypto review): a relay-only pair whose v4 starts don't cross. Bob reads Alice's init-carrying DM before he
     * writes his own, so he seals everything under Alice's pending v4 session; it reaches her only if she pulls that
     * session's scope, which the export's second slot carries whatever her primary.
     *
     * Oracle: both directions land, every ✓✓ in, and the pair converges.
     */
    @Test
    fun aRelayOnlyPairWhoseV4StartsDoNotCrossConvergesBothWays() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.pqNode("alice", spool = spool, limits = PQ_LIMITS.calendarRounds())
            val bob = lab.pqNode("bob", spool = spool, limits = PQ_LIMITS.calendarRounds())
            meetWithoutPqKeys(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion(), timeoutMs = MeshLab.SPOOL_AWAIT_MS)
            lab.awaitPinned(alice, bob, bob.publishedVersion(), timeoutMs = MeshLab.SPOOL_AWAIT_MS)

            // Alice's init reaches Bob before he writes: his start never crosses hers.
            assertTrue(alice.sendDm(bob, "from alice first"))
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { bob.count(alice, "from alice first") }
            assertTrue(bob.sendDm(alice, "bob answers after"))
            assertTrue(
                "bob's direction never landed over the relay\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { alice.count(bob, "bob answers after") },
            )
            lab.awaitTicksOverPacedMinutes(alice, bob)
            lab.assertConverged(listOf(alice, bob), atLeast = 2, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmOf(alice, bob))
        }

    /** Waits until [author]'s spool wrapper is in the DM scope it shares with [peer]; returns the wrapper's frame id. */
    private suspend fun awaitWrapperIn(
        author: LabNode,
        peer: LabNode,
        spool: FakeSpool,
    ): String {
        val id = checkNotNull(author.pqSpoolWrapper()?.signed?.let { WireCodec.decodeEnvelope(it)?.id })
        val ok = lab.tryAwait(1, MeshLab.SPOOL_AWAIT_MS) { if (id in author.dmScopeFrameIds(peer, spool).values) 1 else 0 }
        assertTrue("${author.name}'s wrapper $id never went into the scope with ${peer.name}", ok)
        return id
    }

    /**
     * A day on, past half the DM scope's 48 h retention: [author] re-wraps once, the new wrapper goes into the scope beside
     * the old, and both members' scopes converge. Returns the new wrapper's id.
     */
    private suspend fun reWrapADayOn(
        author: LabNode,
        peer: LabNode,
        spool: FakeSpool,
        // The pair's scope before it settled, listed then: the first wrapper's.
        earlier: Map<String, String> = emptyMap(),
    ): String {
        val first = checkNotNull(author.pqSpoolWrapper())
        lab.clock.advance(PQ_DAY_MS + PQ_SLACK_MS)
        assertTrue(
            "${author.name} never re-wrapped past half the scope's retention",
            lab.tryAwait(1, MeshLab.SPOOL_AWAIT_MS) { if (author.pqSpoolWrapper()?.sentAt != first.sentAt) 1 else 0 },
        )
        val secondId = awaitWrapperIn(author, peer, spool)
        lab.awaitDmScope(author, peer)
        lab.awaitDmScope(peer, author)
        val firstId = WireCodec.decodeEnvelope(first.signed)?.id
        val wrappers = (earlier.values + author.dmScopeFrameIds(peer, spool).values).filter { it == firstId || it == secondId }
        assertEquals("one re-wrap in a day: two wrappers in the pair's scopes", 2, wrappers.toSet().size)
        assertEquals("and no third since", secondId, author.pqSpoolWrapper()?.signed?.let { WireCodec.decodeEnvelope(it)?.id })
        return secondId
    }

    /** The DM thread of [a] and [b], named from either side, for [MeshLab.assertConverged]. */
    private fun dmOf(
        a: LabNode,
        b: LabNode,
    ): (LabNode) -> String = { it.dmWith(if (it === a) b else a) }

    /**
     * Revisions 10 and 12, the blobs review's case: Xena keeps Yuri and Rex; Rex keeps neither. Xena's frame for Yuri
     * ages past 28 days, so her DM to him waits on `pendingKey` while she wants his newer frame. Rex holds it (Xena's link
     * lost Yuri's flood) but Xena is a stranger to him: he answers her for his own id, never Yuri's. Yuri's next publish
     * floods through to her, pins and flushes the DM. Then Kim, who keeps Xena and holds Yuri's newest frame, answers her
     * want within one grace.
     *
     * Rev 12's "an unproven link counts as a stranger" is [aHolderKeepsAnAskerOnlyOverALinkThatProvedItsId]'s.
     */
    @Test
    fun aStrangerHolderAnswersOnlyItsOwnIdAndAKeptHolderAnswersAnAgedWant() =
        runBlocking {
            val xena = lab.pqNode("xena")
            val rex = lab.pqNode("rex")
            val yuri = lab.pqNode("yuri")
            val v1 = meetYuriAndAskRex(xena, rex, yuri)

            // Past the 28-day age: Xena's frames for Yuri and Rex are too old to be ready.
            // lab-lint: allow clock-jump-over-48h — no node holds a DM session yet, so the heal inside `rotatePrekeysNow` reaps
            // nothing; custody and the seen sets age by the one lab clock on every node alike, and Yuri's heals re-stamp his
            // profile, so every row the oracle's custody leg compares is minted after the jump or expired everywhere.
            lab.clock.advance(PqReadiness.PQ_PREKEY_MAX_AGE_MS + PQ_DAY_MS)
            rex.transport.lossy(xena.transport) { it.relay && (it.isPqKeysFrom(rex) || it.isPqKeysFrom(yuri)) }
            assertTrue(xena.sendDm(yuri, "after a month"))
            val dm = xena.ownMessageId(xena.dmWith(yuri), "after a month")
            assertEquals("a DM to a locked peer we are not ready toward waits", true, xena.row(dm)?.pendingKey)
            rexAnswersAStrangerNothingForYuri(xena, rex, yuri)
            assertEquals(v1, xena.pqKeysOf(yuri.nodeId)?.version)
            assertEquals("still waiting", true, xena.row(dm)?.pendingKey)

            // Yuri's next publish floods through to her: she pins, and the DM is sealed and sent.
            rex.transport.lossy(xena.transport) { it.relay && it.isPqKeysFrom(rex) }
            yuri.rotatePrekeysNow()
            lab.awaitPinned(xena, yuri, yuri.publishedVersion())
            lab.await(1) { yuri.decrypted(yuri.dmWith(xena)).size }
            // The flush re-seals and sends before it clears the row's flag: the flag is its own event.
            assertTrue("xena's DM never left pendingKey", lab.tryAwait(1) { if (xena.row(dm)?.pendingKey == false) 1 else 0 })

            val kim = lab.pqNode("kim")
            kimAnswersXenasWant(xena, rex, yuri, kim)
            kim.transport.lossy(xena.transport)
            lab.assertConverged(listOf(xena, yuri), atLeast = 1, carriers = listOf(rex, kim)) {
                it.dmWith(if (it === xena) yuri else xena)
            }
        }

    /**
     * Xena meets Rex (his flood to her lost) and Yuri (his first flood over a link of their own, then cut), keeps both, and
     * asks Rex for his own frame, which he answers though she is a stranger to him. Returns Yuri's first version.
     */
    private suspend fun meetYuriAndAskRex(
        xena: LabNode,
        rex: LabNode,
        yuri: LabNode,
    ): Long {
        // Rex's own flood toward Xena is lost, so she asks him for it.
        lab.link(xena, rex) { rex.transport.lossy(xena.transport) { it.relay && it.isPqKeysFrom(rex) } }
        lab.awaitAcquainted(xena, rex)
        // Rex's first flood went to Xena alone (and was lost), never to Yuri, who links next.
        lab.awaitFlooded(rex)
        // Xena takes Yuri's first flood over a link of their own, behind his profile push: relayed by Rex, it would beat
        // his profile to her and drop unread. The link goes once she holds it.
        lab.linkAll(rex to yuri, xena to yuri)
        lab.awaitAcquainted(xena, rex, yuri)
        val v1 = yuri.publishedVersion()
        lab.awaitPinned(xena, yuri, v1)
        lab.unlink(xena, yuri)
        xena.accept(yuri.nodeId)
        xena.accept(rex.nodeId)
        lab.awaitWant(xena, rex, rex.publishedVersion())
        xena.reoffer()
        lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
        xena.reoffer()
        lab.awaitPinned(xena, rex, rex.publishedVersion())
        assertEquals(
            "rex answers a stranger for his own id",
            listOf(rex.publishedPqKeysId()),
            rex.pqKeysSentTo(xena, relay = false),
        )
        return v1
    }

    /** Yuri publishes again (its flood lost to Xena); Rex pins it, and Xena's ask of Rex for it is answered with nothing. */
    private suspend fun rexAnswersAStrangerNothingForYuri(
        xena: LabNode,
        rex: LabNode,
        yuri: LabNode,
    ) {
        yuri.rotatePrekeysNow()
        val v2 = yuri.publishedVersion()
        lab.awaitPinned(rex, yuri, v2)
        lab.awaitWant(xena, yuri, v2)
        val askedBefore = xena.pqAsksTo(rex).size
        val answeredBefore = rex.pqKeysSentTo(xena, relay = false).size
        xena.reoffer()
        lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
        xena.reoffer()
        assertTrue(
            "xena never asked rex for yuri",
            lab.tryAwait(1) { xena.pqAsksTo(rex).drop(askedBefore).count { it.n == yuri.nodeId } },
        )
        withContext(Dispatchers.Default) { rex.transport.awaitInboundDrained() }
        assertEquals("rex answers a stranger nothing for yuri", answeredBefore, rex.pqKeysSentTo(xena, relay = false).size)
    }

    /**
     * Kim keeps Xena and holds Yuri's newest frame; Rex is out of Xena's reach and the flood is lost to her. Her want is
     * answered by Kim within one grace.
     */
    private suspend fun kimAnswersXenasWant(
        xena: LabNode,
        rex: LabNode,
        yuri: LabNode,
        kim: LabNode,
    ) {
        rex.transport.lossy(xena.transport)
        lab.unlink(xena, rex)
        // Kim's first flood goes to Xena alone, and is pinned there, before Kim meets Yuri: otherwise Xena would want and
        // ask for Kim's own frame too, and "Kim answers once" would count that answer.
        lab.link(xena, kim) { kim.transport.lossy(xena.transport) { it.relay && it.isPqKeysFrom(yuri) } }
        lab.awaitAcquainted(xena, kim)
        lab.awaitFlooded(kim)
        lab.awaitPinned(xena, kim, kim.publishedVersion())
        lab.link(kim, yuri)
        lab.awaitAcquainted(xena, kim, yuri)
        lab.befriend(kim, xena)
        yuri.rotatePrekeysNow()
        val v4 = yuri.publishedVersion()
        lab.awaitPinned(kim, yuri, v4)
        lab.awaitWant(xena, yuri, v4)
        xena.reoffer()
        lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
        xena.reoffer()
        lab.awaitPinned(xena, yuri, v4)
        assertEquals("kim answers once", 1, kim.pqKeysSentTo(xena, relay = false).size)
    }

    /**
     * A radio meeting with every `pqkeys` frame lost either way, then the DM scope over [MeshLab]'s relay: a DM each way,
     * the link gone, both scopes converged ([MeshLab.meetOnTheRelay]'s first half).
     */
    private suspend fun meetWithoutPqKeys(
        a: LabNode,
        b: LabNode,
    ) {
        lab.link(a, b) {
            a.transport.lossy(b.transport) { it.isPqKeys() }
            b.transport.lossy(a.transport) { it.isPqKeys() }
        }
        lab.awaitAcquainted(a, b)
        assertTrue(a.sendDm(b, "hello"))
        lab.await(1) { b.decrypted(b.dmWith(a)).size }
        assertTrue(b.sendDm(a, "hi"))
        lab.assertConverged(listOf(a, b), atLeast = 2) { it.dmWith(if (it === a) b else a) }
        lab.unlink(a, b)
        lab.awaitDmScope(a, b)
        lab.awaitDmScope(b, a)
    }
}

/** The forced re-offer rounds `aSpoolOnlyPair…` runs for custody parity after its day-on relink. */
private const val CUSTODY_REOFFER_ROUNDS = 6

/**
 * A day-on relink's custody needs the product's 60 s re-offer, longer than `awaitAcquainted`'s parity wait (seed 1017,
 * predating step 3a): forced re-offers on all [nodes], each drained, until custody matches or the rounds run out.
 */
private suspend fun reofferUntilCustodyMatches(vararg nodes: LabNode) {
    var rounds = 0
    while (nodes.map { it.custodyFingerprint() }.distinct().size != 1 && rounds++ < CUSTODY_REOFFER_ROUNDS) {
        nodes.forEach { it.reoffer() }
        withContext(Dispatchers.Default) {
            nodes.forEach { it.transport.awaitDigestsAnswered() }
            nodes.forEach { it.transport.awaitInboundDrained() }
        }
    }
}

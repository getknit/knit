package app.getknit.knit.mesh.lab

import app.getknit.knit.data.scopeanchor.DmScopeAnchorEntity
import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.InboundPipeline
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.set.Kind
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.spool.FakeSpool
import app.getknit.knit.mesh.spool.PublicSpools
import app.getknit.knit.mesh.spool.hex
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A re-sealed DM's way onto a relay across a process death, a pause and a relay that is down (spec C-4.4-19, the
 * relay-reroot contract §3, revisions 4 to 7). The hold that carries a re-seal to the spool is in memory; a persisted mark
 * per message id stands in for it across a process death, and the first start of a process re-seals each marked DM still
 * unacked once, and never the same mark twice. Bob stays off the relays until the end, so no ack clears a mark and what
 * is judged is the mark and the push alone.
 */
@RunWith(RobolectricTestRunner::class)
class ResealOverRelayLabTest {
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

    /** Whether this session row is our own post-quantum init the peer has not confirmed yet. */
    private fun RatchetEngine.SessionState?.ownPendingPqInit(): Boolean =
        this?.let { it.weAreInitiator && it.rootIsPq && !it.confirmed } == true

    /** How many frames this node refused as a downgrade so far. */
    private fun LabNode.downgradesRefused(): Long = metrics.frames().dropsByReason[DropReason.RATCHET_DOWNGRADE_REFUSED] ?: 0L

    private suspend fun LabNode.anchorFor(peer: LabNode): DmScopeAnchorEntity? =
        db.dmScopeAnchorDao().all().firstOrNull {
            it.peerId ==
                peer.nodeId
        }

    /** The frames with [id] that went into [anchor]'s scope, in push order, opened with the anchor's own keys. */
    private fun FakeSpool.framesWithId(
        id: String,
        anchor: DmScopeAnchorEntity,
    ): List<RelayEnvelope> =
        pushedTo(hex(anchor.scopeId)).mapNotNull { blobId ->
            val blob = pushedData[blobId] ?: return@mapNotNull null
            runCatching { ScopeCrypto.open(ScopeCrypto.SealKeys(anchor.sealKey, anchor.nonceKey), anchor.scopeId, blob) }
                .getOrNull()
                ?.let { WireCodec.decodeEnvelope(it.signed) }
                ?.takeIf { it.id == id }
        }

    /** Alice and Bob, boards off, met on [spool] and then parted on the radios; returns them and Alice's anchor for Bob. */
    private suspend fun relayOnlyPair(spool: FakeSpool): Triple<LabNode, LabNode, DmScopeAnchorEntity> {
        val alice = lab.node("alice", spool = spool, board = false).apply { setDisplayName("Alice") }
        val bob = lab.node("bob", spool = spool, board = false).apply { setDisplayName("Bob") }
        lab.meetOnTheRelay(alice, bob)
        val live = checkNotNull(alice.dmScopeStatus(bob)) { "alice holds no DM scope with bob" }.scopeHex
        assertTrue(
            "alice's keeper never wrote bob's anchor at $live",
            lab.tryAwait(1) { if (alice.anchorFor(bob)?.scopeId?.let { hex(it) } == live) 1 else 0 },
        )
        return Triple(alice, bob, checkNotNull(alice.anchorFor(bob)))
    }

    /**
     * Bob off the relay; Alice back on it with the DM scope's SUB held at the relay, so her rounds cannot push into it: a
     * relay up but not yet taking. She writes a DM and re-seals it there. Returns the DM's id.
     */
    private suspend fun reSealWhileTheScopeWaits(
        spool: FakeSpool,
        alice: LabNode,
        bob: LabNode,
        scope: String,
    ): String {
        lab.leaveRelay(bob)
        lab.leaveRelay(alice)
        spool.holdSubscriptions(scope)
        lab.rejoinRelay(alice)
        assertTrue(alice.sendDm(bob, "into the quiet"))
        val dmId = alice.ownMessageId(alice.dmWith(bob), "into the quiet")
        alice.manager.resealRecentDmsTo(bob.nodeId)
        assertEquals("marked as the hold took it", setOf(dmId), alice.settings.resealMarks())
        return dmId
    }

    /** Bob back on the relay, reading the DM there: the ordinary end of every case. */
    private suspend fun bobReadsIt(
        alice: LabNode,
        bob: LabNode,
    ) {
        lab.rejoinRelay(bob)
        lab.assertConverged(listOf(alice, bob), atLeast = 1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
            it.dmWith(if (it === alice) bob else alice)
        }
        assertTrue(bob.decrypted(bob.dmWith(alice)).any { it.second == "into the quiet" })
    }

    /**
     * Alice's process dies between a re-seal and its push. The next start re-seals it once (new bytes, the same id), the
     * relay takes it once it answers, which clears the mark, and a second restart re-seals nothing. Pass: the scope holds
     * exactly the original and the start's re-seal under the id, no mark is left, and Bob reads the DM.
     */
    @Test
    fun aReSealWhoseProcessDiedBeforeItsPushIsReSealedOnceAtStartAndNotAgain() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob, anchor) = relayOnlyPair(spool)
            val dmId = reSealWhileTheScopeWaits(spool, alice, bob, hex(anchor.scopeId))

            alice.restart()
            assertTrue(
                "the start never re-sealed the mark: restarted=${alice.settings.resealRestarted()}",
                lab.tryAwait(1) { if (dmId in alice.settings.resealRestarted()) 1 else 0 },
            )
            spool.releaseSubscriptions(hex(anchor.scopeId))
            alice.manager.refreshRelays()
            assertTrue(
                "the start's re-seal never reached the scope: ${spool.framesWithId(dmId, anchor).size} frame(s) under the id",
                lab.tryAwait(2, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { spool.framesWithId(dmId, anchor).size },
            )
            assertTrue(
                "the mark outlived the push: ${alice.settings.resealMarks()}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (alice.settings.resealMarks().isEmpty()) 1 else 0 },
            )

            alice.restart()
            assertTrue(
                "alice never reconnected after the second restart",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (alice.manager.spoolStatus().any { it.connected }) 1 else 0 },
            )
            assertEquals("the original and one re-seal, and nothing more", 2, spool.framesWithId(dmId, anchor).size)
            assertEquals(emptySet<String>(), alice.settings.resealMarks())
            bobReadsIt(alice, bob)
            assertEquals("still nothing more once bob read it", 2, spool.framesWithId(dmId, anchor).size)
        }

    /**
     * B1: a pause and resume is no restart. A mark left while the relays are off, and then one whose re-seal the hold
     * still carries, each meet three pauses: none re-seals. Pass: no start pass ever ran, the one re-seal reaches the
     * relay once it answers, and Bob reads the DM.
     */
    @Test
    fun aPauseAndResumeReSealsNothing() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob, anchor) = relayOnlyPair(spool)
            val dmId = reSealWhileTheScopeWaits(spool, alice, bob, hex(anchor.scopeId))

            lab.leaveRelay(alice)
            repeat(3) { pauseAndResume(alice) }
            assertEquals("relays off: no start pass", emptySet<String>(), alice.settings.resealRestarted())
            assertEquals(setOf(dmId), alice.settings.resealMarks())

            lab.rejoinRelay(alice)
            repeat(3) { pauseAndResume(alice) }
            assertEquals("relays on, the re-seal still held: no start pass", emptySet<String>(), alice.settings.resealRestarted())
            spool.releaseSubscriptions(hex(anchor.scopeId))
            assertTrue(
                "the held re-seal never reached the scope",
                lab.tryAwait(2, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { spool.framesWithId(dmId, anchor).size },
            )
            assertTrue(
                "the mark outlived the push: ${alice.settings.resealMarks()}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (alice.settings.resealMarks().isEmpty()) 1 else 0 },
            )
            assertEquals("the original and the one re-seal", 2, spool.framesWithId(dmId, anchor).size)
            bobReadsIt(alice, bob)
        }

    /** A pause and resume of [node], waiting until the resumed start has run its re-seal pass (empty or not). */
    private suspend fun pauseAndResume(node: LabNode) {
        val passes = node.metrics.spool().spoolResealStartPasses
        node.pauseMesh()
        node.resumeMesh()
        lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (node.metrics.spool().spoolResealStartPasses > passes) 1 else 0 }
    }

    /**
     * Two relays in the DM's placement (homes, ADR 2026-10.8kfx), one of them not answering the scope's SUB: the other
     * takes the re-seal, and the mark stays, through a restart, until the second takes it too. Pass: the mark survives
     * the restart, clears once public-3 took the re-seal, and Bob reads the DM. Bob accepts before the relay (the
     * session-set contract §11, revision 139).
     */
    @Test
    fun aMarkWaitsForEveryRelayOfThePlacement() =
        runBlocking {
            val relays = LabPublicRelays(1, 2, 3)
            val alice = lab.node("alice", publicRelays = relays, home = LabPublicRelays.host(2)).apply { setDisplayName("Alice") }
            val bob = lab.node("bob", publicRelays = relays, home = LabPublicRelays.host(3)).apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            assertTrue(alice.sendDm(bob, "hello"))
            lab.await(1) { bob.decrypted(bob.dmWith(alice)).size }
            bob.accept(bob.dmWith(alice))
            // Its ✓✓ in hand before the unlink: else the reset's re-seal below takes "hello" too, and marks it.
            val helloId = alice.ownMessageId(alice.dmWith(bob), "hello")
            lab.await(1) { if (bob.nodeId in alice.receiptPlanes(helloId)) 1 else 0 }
            val both = setOf(PublicSpools.urlOf(LabPublicRelays.host(2)), PublicSpools.urlOf(LabPublicRelays.host(3)))
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                if (alice.scopeConfig(bob.nodeId)?.spools?.toSet() == both) 1 else 0
            }
            lab.unlink(alice, bob)
            lab.awaitDmScope(alice, bob)
            val scope = checkNotNull(alice.dmScopeStatus(bob)).scopeHex
            lab.leaveRelay(bob)
            lab.leaveRelay(alice)
            relays.at(3).holdSubscriptions(scope)
            lab.rejoinRelay(alice)
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                if (alice.manager
                        .spoolStatus()
                        .mapTo(HashSet()) { it.url }
                        .containsAll(both)
                ) {
                    1
                } else {
                    0
                }
            }

            assertTrue(alice.sendDm(bob, "into the quiet"))
            val dmId = alice.ownMessageId(alice.dmWith(bob), "into the quiet")
            alice.manager.resealRecentDmsTo(bob.nodeId)
            // The original and its re-seal: public-2's blobs that open to the DM's id, never the scope's other frames.
            assertTrue(
                "public-2 never took the re-seal",
                lab.tryAwait(2, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.dmScopeFrameIds(bob, relays.at(2)).values.count { it == dmId }
                },
            )
            assertEquals("one relay of two took it", setOf(dmId), alice.settings.resealMarks())

            alice.restart()
            assertEquals("the mark survives the restart", setOf(dmId), alice.settings.resealMarks())
            relays.at(3).releaseSubscriptions(scope)
            alice.manager.refreshRelays()
            assertTrue(
                "the mark outlived public-3 taking the re-seal: ${alice.settings.resealMarks()}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (alice.settings.resealMarks().isEmpty()) 1 else 0 },
            )
            lab.rejoinRelay(bob)
            lab.assertConverged(listOf(alice, bob), atLeast = 2, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                it.dmWith(if (it === alice) bob else alice)
            }
            assertTrue(bob.decrypted(bob.dmWith(alice)).any { it.second == "into the quiet" })
        }

    /**
     * N-blobs (a): the relay never takes the push, a start re-seals X, and a reset re-seals X again in the same process.
     * The reset's re-seal is owed a start re-seal of its own, so the next restart re-seals X once more rather than clearing
     * its mark, and X reaches Bob once the relay heals. Pass: the second start re-sealed X, and Bob reads it.
     */
    @Test
    fun aResetReSealAfterTheStartReSealIsOwedItsOwnStartReSeal() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob, anchor) = relayOnlyPair(spool)
            val scope = hex(anchor.scopeId)
            val dmId = reSealWhileTheScopeWaits(spool, alice, bob, scope)

            alice.restart()
            assertTrue(
                "the first start never re-sealed X",
                lab.tryAwait(1) { if (dmId in alice.settings.resealRestarted()) 1 else 0 },
            )
            alice.manager.resealRecentDmsTo(bob.nodeId)
            assertEquals("the reset's re-seal is owed its own start re-seal", emptySet<String>(), alice.settings.resealRestarted())

            alice.restart()
            assertTrue(
                "the second start cleared X's mark instead of re-sealing it: marks ${alice.settings.resealMarks()}",
                lab.tryAwait(1) { if (dmId in alice.settings.resealRestarted()) 1 else 0 },
            )
            spool.releaseSubscriptions(scope)
            assertTrue(
                "X never reached the scope after the heal",
                lab.tryAwait(2, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { spool.framesWithId(dmId, anchor).size },
            )
            bobReadsIt(alice, bob)
        }

    /**
     * C-9.6-5's sender condition: Bob's custody holds another sender's frame under the id of Alice's DM (heard by radio from
     * a third node), and Alice's re-seal reaches Bob over the relay alone. It is held back only for the sender custody holds
     * under the id, so it settles accounted, as before. A restart's fresh pull then opens the DM, as an accounted copy the
     * router dropped is pulled once more by the next process. Pass: no hold-back, Bob reads the DM after the restart, and
     * the threads converge (custody aside: Bob's keeps the other sender's frame under the id for its day).
     */
    @Test
    fun aReSealUnderAnIdCustodyHoldsFromAnotherSenderIsAccounted() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob, anchor) = relayOnlyPair(spool)
            val mallory = lab.node("mallory", board = false).apply { setDisplayName("Mallory") }
            lab.leaveRelay(bob)
            val sentAt = lab.clock.now()
            assertTrue(alice.sendDm(bob, "the real one"))
            val real = alice.ownMessageId(alice.dmWith(bob), "the real one")
            val other = LabSybil(seed = 3_671, name = "Other")
            lab.link(mallory, bob)
            mallory.flood(other.profile(lab.clock.now()))
            mallory.flood(other.dm(to = bob.nodeId, sentAt = sentAt, id = real))
            bob.transport.awaitInboundDrained()
            lab.unlink(mallory, bob)
            assertTrue("bob's custody never kept the other sender's frame", real in bob.custodyIds())

            alice.manager.resealRecentDmsTo(bob.nodeId)
            assertTrue(
                "the original and the re-seal never both reached the scope",
                lab.tryAwait(2, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { spool.framesWithId(real, anchor).size },
            )
            lab.rejoinRelay(bob)
            val scope = hex(anchor.scopeId)
            assertTrue(
                "bob's scope never converged: ${bob.metrics.spool()}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    if (bob.manager
                            .spoolStatus()
                            .flatMap { it.scopes }
                            .any { it.scopeHex == scope && it.converged }
                    ) {
                        1
                    } else {
                        0
                    }
                },
            )
            assertEquals("the real DM never held back", 0, heldBackCount(real, alice.nodeId))
            assertEquals("not read past the other frame", 0, bob.count(alice, "the real one"))

            bob.restart()
            bob.manager.refreshRelays()
            assertTrue(
                "the restart's pull never opened the DM",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { bob.count(alice, "the real one") },
            )
            assertEquals(0, heldBackCount(real, alice.nodeId))
            lab.assertConverged(listOf(alice, bob), atLeast = 1, timeoutMs = MeshLab.SPOOL_AWAIT_MS, custody = false) {
                it.dmWith(if (it === alice) bob else alice)
            }
        }

    /**
     * Case (a)'s steps 1 to 3: Alice pins Bob's profile and hears nothing more of him, so she is not ready toward him; Bob
     * pins Alice's `pqkeys` and opens with his own unconfirmed post-quantum init, which stays at the relay ([holdRelayPushes]).
     * Alice's DM-form frames to Bob stay concealed in her custody on return.
     */
    private suspend fun bobOnHisOwnInitWhileAliceIsClassical(
        alice: LabNode,
        bob: LabNode,
    ) {
        lab.awaitPublished(alice)
        lab.awaitPublished(bob)
        // 1. Each side's intro stays in its custody, and so does Alice's profile: Bob's profile (prekey k) reaches Alice,
        // who keeps her `pqkeys` live for him and Bob pins them, while Bob, holding no profile of hers that says she takes
        // them, pushes none of his own.
        alice.custodyGate.conceal {
            it.senderId == alice.nodeId && (it.type == FrameType.PROFILE || (it.type == FrameType.CHAT && it.recipientId == bob.nodeId))
        }
        bob.custodyGate.conceal { it.type == FrameType.CHAT && it.senderId == bob.nodeId && it.recipientId == alice.nodeId }
        bob.importCard(alice.mintCard())
        alice.importCard(bob.mintCard())
        lab.awaitPinned(bob, alice, alice.publishedVersion(), timeoutMs = MeshLab.SPOOL_AWAIT_MS)
        assertNull("alice holds none of bob's pqkeys: not ready toward him", alice.pqKeysOf(bob.nodeId))
        // From here Bob reaches Alice with nothing until his release.
        bob.holdRelayPushes()
        bob.custodyGate.reveal()

        // 2. Alice's profile goes to Bob now (her DM-form frames stay concealed), so he can seal to her: he opens with his
        // own unconfirmed post-quantum init, which stays at the relay.
        alice.custodyGate.reveal()
        alice.custodyGate.conceal { it.type == FrameType.CHAT && it.senderId == alice.nodeId && it.recipientId == bob.nodeId }
        alice.manager.refreshRelays()
        assertTrue(
            "bob never pinned alice's profile: ${bob.pinned(alice.nodeId)?.let { it.capabilities to it.pqv }}",
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (bob.pinned(alice.nodeId)?.pqv != null) 1 else 0 },
        )
        assertTrue(bob.sendDm(alice, "from bob"))
        assertTrue(
            "bob never held his own unconfirmed post-quantum init: ${bob.rowLine(alice)}",
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (bob.ratchetRow(alice).ownPendingPqInit()) 1 else 0 },
        )
    }

    /**
     * C-9.6-5 end to end, in the session set's order (the knit-pair contract `session-set` §6, §11 and revision 58). Alice
     * pins Bob's profile and then hears nothing more of him: no `pqkeys`, so she stays not ready and seals her first contact
     * classically. Bob pins Alice's `pqkeys` and opens with his own unconfirmed post-quantum init, which enters him into the
     * set at that seal (§1) and which Alice does not get yet. Her classical first contact meets Bob's lock: refused, its id
     * reopened at his router (revision 58), and one counted refusal declares at once (§6): Bob's flagged post-quantum
     * session, minted in a frame of its own. Released, Bob's init enters Alice into the set and his declaration reaches
     * her as a loss: she re-seals her unacked DMs under the declared session, and her hold carries the re-seal to the relay
     * (relay-reroot rule 3), which keeps it from Bob until her pushes go. Bob pulls the re-seal and opens it on arrival: no
     * hold-back, no window to wait out, and the open confirms his declaration. Rule 3 by session (the hold tagged with the
     * declared session's scope) is stage 3's; until then the case reads the hold only by the re-seal's arrival.
     *
     * Bob's release is in two steps: first only his DM's blob in the pair scope, which carries his first init, then the
     * rest, his declaration among it.
     *
     * Oracle: Bob refused the DM and declared once (`dmLossesDeclared`), standing on his own flagged session; Alice heard
     * the loss (`dmLossesHeard`) with the declared session as her send session; nothing opened while the relay held her
     * pushes; Bob opened the re-seal on arrival with no hold-back of the real DM, once, his declaration confirmed; Alice got his
     * ✓✓; the two converged.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun aDowngradeRefusedDmIsReSealedUnderTheDeclarationAndOpensOnArrival() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.pqNode("alice", spool)
            val bob = lab.pqNode("bob", spool)
            bobOnHisOwnInitWhileAliceIsClassical(alice, bob)
            assertTrue("bob entered the set at his own seal", bob.sessionSetWith(alice) != null)

            // 3. Alice's classical first contact: her intro and her DM.
            val refused = bob.downgradesRefused()
            assertTrue(alice.sendDm(bob, "classical first"))
            val dmId = alice.ownMessageId(alice.dmWith(bob), "classical first")
            alice.custodyGate.reveal()
            alice.manager.refreshRelays()

            // 4. Refused by Bob's lock, with no row, and declared at once: his own flagged session, standing.
            assertTrue(
                "bob never refused alice's classical DM: bob ${bob.rowLine(alice)}, alice ${alice.rowLine(bob)}, bob holds it " +
                    "${dmId in bob.custodyIds()}\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    if (dmId in bob.custodyIds() && bob.downgradesRefused() > refused) 1 else 0
                },
            )
            assertEquals("refused, not opened", 0, bob.count(alice, "classical first"))
            assertTrue(
                "bob never minted his declaration: ${bob.sessionSetWith(alice)?.set?.owedDeclaration}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (bob.sessionSetWith(alice)?.set?.declared != null) 1 else 0 },
            )
            val bobsSet = checkNotNull(bob.sessionSetWith(alice)).set
            val declaredId = checkNotNull(bobsSet.declared)
            val declared = checkNotNull(bobsSet.session(declaredId))
            assertTrue("his own flagged post-quantum session", declared.ours && declared.flagged && declared.kind == Kind.POST_QUANTUM)
            assertEquals("pending while its init rides", SessionState.PENDING, declared.state)
            assertEquals("one declaration", 1L, bob.metrics.keys().dmLossesDeclared)

            // 5. Bob's first init reaches Alice alone: she enters the set with his session.
            val bobsDm = bob.ownMessageId(bob.dmWith(alice), "from bob")
            val (pairScope, openPair) = bob.pairScopeOpener(alice)
            val bobsBlob = { scopeHex: String, data: ByteArray -> scopeHex == pairScope && openPair(data)?.id == bobsDm }
            assertTrue(
                "bob never pushed his DM into the pair scope: ${spool.heldPushesOf(bob.name).map { it.first }}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    if (spool.heldPushesOf(bob.name).any { (scopeHex, data) -> bobsBlob(scopeHex, data) }) 1 else 0
                },
            )
            spool.releasePushes(bob.name, bobsBlob)
            assertTrue(
                "alice never entered the set with bob: ${alice.rowLine(bob)}\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (alice.sessionSetWith(bob) != null) 1 else 0 },
            )

            // 6. The rest of Bob's pushes, his declaration among them, while Alice's own pushes wait at the relay: she hears
            // the loss and re-seals under the declared session, and her hold keeps the re-seal until a relay takes it.
            alice.holdRelayPushes()
            bob.releaseRelayPushes()
            assertTrue(
                "alice never heard bob's loss: ${alice.sessionSetWith(bob)?.set?.sessions?.map { it.id to it.state }}\n" +
                    lab.report(listOf(alice, bob)),
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    if (alice
                            .sessionSetWith(bob)
                            ?.set
                            ?.session(declaredId)
                            ?.state == SessionState.LIVE
                    ) {
                        1
                    } else {
                        0
                    }
                },
            )
            assertTrue("alice applied it as a loss", alice.metrics.keys().dmLossesHeard >= 1)
            // Rule 3: the re-seal waits in Alice's hold for the relay, which keeps her pushes from Bob. Which scope it rides is
            // stage 3's (tagged by session); it is read here only by its arrival once her pushes go.
            assertEquals("not opened while the relay holds her pushes", 0, bob.count(alice, "classical first"))

            // 7. Released, the re-seal opens on arrival: its id was reopened when the lock refused it.
            alice.releaseRelayPushes()
            assertTrue(
                "the re-seal never opened\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    bob.count(alice, "classical first")
                },
            )
            assertEquals("opened on arrival, never held back", 0, heldBackCount(dmId, alice.nodeId))
            assertTrue(
                "bob's declaration never confirmed: ${bob.sessionSetWith(alice)?.set?.declared}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    val set = bob.sessionSetWith(alice)?.set
                    if (set?.declared == null && set?.session(declaredId)?.state == SessionState.LIVE) 1 else 0
                },
            )
            assertTrue(
                "alice never got bob's tick",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (bob.nodeId in alice.receiptPlanes(dmId)) 1 else 0 },
            )
            lab.assertConverged(listOf(alice, bob), atLeast = 2, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(alice, bob))
            assertEquals("one row on bob", 1, bob.count(alice, "classical first"))
            assertEquals("one declaration in all", 1L, bob.metrics.keys().dmLossesDeclared)
        }

    /**
     * The session set's re-send travels (the knit-pair contract `session-set` §6, revisions 68, 80 and 81). A set pair that
     * meets only on the relay. Alice's DM never leaves her custody for the relay (held back there), and then the pair is
     * quiet for 49 h: the DM is still unacked, and every carrier's window for it has passed. Bob then declares a loss; his
     * declaration reaches Alice through the scope of the root it replaced, which stays exported while its init rides
     * (revision 82); Alice hears it over the spool and seals the DM again.
     * The copy goes on a fresh stamp with its written time inside, so the relay carries it, and it is the only copy custody
     * holds anywhere.
     *
     * Oracle: Bob holds the DM once, filed at the time Alice wrote it and carried on the re-send's stamp, never taken for an
     * exact copy; the re-send is custody's copy on both; Alice holds his ✓✓; the pair converges.
     *
     * Bob declares before Alice's custody lets the DM go: the order is stated outright, never left to the reveal and the
     * declaration racing.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun aSetPairsDmUnackedPastTheRelaysWindowArrivesOnItsReSealAtItsWrittenTime() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob", spool).apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            assertTrue(alice.sendDm(bob, "alice opens"))
            assertTrue(bob.sendDm(alice, "bob answers"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
            assertTrue("in the set", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)
            // The DMs Bob held before the quiet: an exact copy of one, its ✓✓ aged out by then, may draw its ✓✓ again.
            val ackedBefore = setOf(alice.ownMessageId(alice.dmWith(bob), "alice opens"))
            lab.unlink(alice, bob)
            lab.awaitDmScope(alice, bob)
            lab.awaitDmScope(bob, alice)

            // Alice's DM stays in her custody and off the relay.
            val text = "while the relay held it back"
            alice.custodyGate.conceal { it.recipientId == bob.nodeId && it.senderId == alice.nodeId && it.type == FrameType.CHAT }
            assertTrue(alice.sendDm(bob, text))
            val dmId = alice.ownMessageId(alice.dmWith(bob), text)
            val writtenAt = checkNotNull(alice.messages.find(dmId)).sentAt

            // Forty-nine quiet hours: nothing crosses either way, and the DM stays unacked past every carrier's window.
            lab.clock.advance(QUIET_MS)
            assertEquals("unacked past 48 h", 0, bob.count(alice, text))
            assertTrue("aged out of alice's custody", dmId !in alice.custodyIds())
            val exactBefore = bob.exactAnswers()
            val declaringFrom = lab.clock.now()
            assertEquals(null, bob.resetSession(alice))
            val declaredBy = lab.clock.now()
            val declared =
                checkNotNull(bob.sessionSetWith(alice)).let { record ->
                    record.set.declared?.let { id -> record.keys[id]?.root?.let(RatchetCrypto::rootTag) }
                }
            // No sweep: a jump of the lab clock never wakes the 10-minute prune, so Alice's expired row is still in her table
            // when the re-send is stored over it (#400).
            alice.custodyGate.reveal()
            assertTrue(
                "alice never heard bob's loss: ${alice.sessionSetWith(bob)?.set}\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    if (alice.metrics.keys().dmLossesHeard >= 1) 1 else 0
                },
            )
            assertTrue(
                "bob never got the DM: bob ${bob.sessionSetWith(alice)?.set}\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    bob.count(alice, text)
                },
            )
            val row = checkNotNull(bob.messages.find(dmId))
            assertEquals("filed at the time alice wrote it", writtenAt, row.sentAt)
            assertTrue(
                "carried on the re-send's own stamp: ${row.frameSentAt}, written $writtenAt, opened under " +
                    "${bob.openedUnderTag(dmId)}, alice's set ${alice.sessionSetWith(bob)?.set}, exact copies " +
                    "${bob.exactAnswerCauses()}, concealed ${alice.custodyGate.concealed}\n${lab.report(listOf(alice, bob))}",
                checkNotNull(row.frameSentAt) >= writtenAt + QUIET_MS,
            )
            assertTrue(
                "alice never got bob's ✓✓",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    if (bob.nodeId in alice.receiptPlanes(dmId)) 1 else 0
                },
            )
            // Revisions 69 and 72 §4 with 8hn6: this DM's copies are never taken for exact ones. Another DM's exact copy counts
            // only as one Bob acked before the quiet, its ✓✓ aged out of the ledger by then (AGED_OUT).
            // The window by the counter, so the notes' cap can't shift it.
            val delta = bob.exactAnswers() - exactBefore
            assertTrue("the window fits the notes kept: $delta", delta <= InboundPipeline.EXACT_ANSWER_NOTES)
            val counted = bob.exactAnswerCauses().takeLast(delta)
            val sessions =
                bob.sessionSetWith(alice)?.let { record ->
                    record.set.sessions.map { s ->
                        "${record.keys[s.id]?.root?.let(RatchetCrypto::rootTag)}:${s.state}:${if (s.ours) "ours" else "peer's"}"
                    }
                }
            val why =
                "counted $counted, re-sealed by ${bob.metrics.snapshot().receipts.receiptsReSealedBy}, last fresh answer " +
                    "${bob.lastFreshAnswerId()}, last exact copy ${bob.lastExactAnswer()}, declared $declared between " +
                    "$declaringFrom and $declaredBy, bob's sessions $sessions, first copy opened under ${bob.openedUnderTag(dmId)}, " +
                    "held ✓✓ ${bob.heldTickReasons()}, exact-copy reads ${bob.exactCopyReads()}"
            assertTrue("never taken for an exact copy of one already held: $why", counted.none { it.first == dmId })
            // Another DM's exact copy counts only for one Bob acked before the quiet, and at most once per id per era of ours,
            // whatever let it through (revision 69 §4 with 8hn6: a later era's late copy draws its ✓✓ again).
            assertTrue("only a DM acked before the quiet: $why", counted.all { it.first in ackedBefore })
            assertTrue(
                "at most once per id per era: $why",
                counted
                    .groupingBy { it.first to it.third }
                    .eachCount()
                    .values
                    .all { it <= 1 },
            )
            assertTrue(
                "the re-send is custody's copy on both: alice ${dmId in alice.custodyIds()}, bob ${dmId in bob.custodyIds()}",
                dmId in alice.custodyIds() && dmId in bob.custodyIds(),
            )
            lab.assertConverged(listOf(alice, bob), atLeast = 3, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(alice, bob))
            assertEquals("one row on bob", 1, bob.count(alice, text))
        }

    private companion object {
        /** How long the pair is quiet with the DM unacked: past the spool's 48 h, custody's 24 h and §7's 48 h age window. */
        const val QUIET_MS = 49L * 60 * 60_000L
    }
}

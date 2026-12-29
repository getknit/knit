package app.getknit.knit.mesh.lab

import app.getknit.knit.data.scopeanchor.DmScopeAnchorEntity
import app.getknit.knit.mesh.PqAskPlanner
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.crypto.ratchet.set.SendRules
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.spool.FakeSpool
import app.getknit.knit.mesh.spool.hex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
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
 * A set peer's restore toward a contact the relay is the only path to, where a declaration is minted by an ordinary seal
 * rather than by a reset of its own (the session-set contract §6 and §11, revisions 153 and 154). The restore's dgj2 anchor
 * takes each declaration by its frame id, whichever frame carried it. [RestoreOverRelayLabTest] holds the restore's own
 * declaration and the 60 s pass's retry.
 */
@RunWith(RobolectricTestRunner::class)
class SetRestoreAnchorLabTest {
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
     * §6's retry minted by a DM: Bob is off the relay after Alice's restore, and a minute past the 48 h mark, before her
     * 60 s pass runs, Alice writes to him. That DM's seal makes the retry owed and starts it, flagged, so the DM is the
     * retry's declaration, and the anchor takes it by its id. Bob, back on the relay with the restore's copies gone to the
     * spool's 48 h, reads it from the anchor, adds the declared session and the pair converges.
     *
     * Oracle: Alice's frames in the anchor, sent since the restore, are declarations only, one frame each, the restore's and the
     * retry's among them, and the DM there only as the retry; Bob holds the retry's declared session; a fresh DM each way
     * converges.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun aRetryMintedByADmReachesAContactOffTheRelayThroughTheAnchor() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob", spool).apply { setDisplayName("Bob") }
            // As RestoreOverRelayLabTest's set case meets them: linked, acquainted and befriended, then each pins the other.
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            assertTrue(alice.sendDm(bob, "hello"))
            assertTrue(bob.sendDm(alice, "hi"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
            assertTrue("in the set", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)
            lab.unlink(alice, bob)
            lab.awaitDmScope(alice, bob)
            lab.awaitDmScope(bob, alice)
            assertTrue("alice's keeper wrote no anchor for bob", lab.tryAwait(1) { if (alice.anchorFor(bob) != null) 1 else 0 })
            val row = checkNotNull(alice.anchorFor(bob))
            // Bob leaves the relay before the count: no copy of an earlier frame of Alice's that he carries lands in the
            // anchor after it.
            lab.leaveRelay(bob)
            val before = spool.framesFrom(alice, row).size
            // The thread's frames from before the restore, by id.
            val earlier =
                alice.messages
                    .observeNewestMessages(alice.dmWith(bob), MeshLab.WINDOW)
                    .first()
                    .map { it.id }
                    .toSet()

            val restoredAt = alice.now()
            alice.restoreFromBackup()
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            checkNotNull(alice.sessionSetWith(bob)?.set?.declared) { "alice's restore declared nothing: ${alice.sessionSetWith(bob)?.set}" }
            assertTrue(
                "the restore declaration never reached the anchor",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    // The 60 s pass mints a declaration the restore owed while not yet ready toward Bob.
                    alice.tick()
                    alice.manager.refreshRelays()
                    spool.framesFrom(alice, row).drop(before).count(::isFlaggedReset)
                },
            )
            // Read once it went: the declaration standing now is the one the anchor holds.
            val restored = checkNotNull(alice.sessionSetWith(bob))
            val declared = checkNotNull(restored.set.declared)
            val init = checkNotNull(restored.keys[declared]?.initEphPub)
            assertTrue(
                "the standing declaration is not the one in the anchor: ${spool.framesFrom(alice, row).drop(before).map(::describeFrame)}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    spool.framesFrom(alice, row).drop(before).count { isFlaggedReset(it) && initOf(it)?.contentEquals(init) == true }
                },
            )
            // What the spool holds from the restore: past its 48 h by the time Bob is back, all of it is gone.
            val restoreEra = spool.pushedInto.toList()

            // A minute past the 48 h mark, and no minute pass run since: the DM's own seal owes and mints the retry.
            // lab-lint: allow clock-jump-over-48h — the retry at 48 h is the subject; Alice holds no receive epoch of Bob's
            lab.clock.advance(RETRY_MS + MINUTE_MS)
            val body = "a minute past two days"
            assertTrue(alice.sendDm(bob, body))
            val dmId =
                alice.messages
                    .observeNewestMessages(alice.dmWith(bob), MeshLab.WINDOW)
                    .first()
                    .single { it.body == body }
                    .id
            val retry = checkNotNull(alice.sessionSetWith(bob))
            val standing = checkNotNull(retry.set.declared)
            val retryInit = checkNotNull(retry.keys[standing]?.initEphPub)
            assertFalse("the DM minted no new declaration: ${retry.set}", retryInit.contentEquals(init))
            val reached =
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    // The minute pass a phone runs, then a derivation: the table's anchor moves to the retry's init.
                    alice.tick()
                    alice.manager.refreshRelays()
                    spool.framesFrom(alice, row).count { isFlaggedReset(it) && initOf(it)?.contentEquals(retryInit) == true }
                }
            val inAnchor = spool.framesFrom(alice, row).drop(before).map(::describeFrame)
            assertTrue("the retry's declaration never reached the anchor (the DM is $dmId): $inAnchor", reached)
            // Since the restore, past the thread's frames from before it (a re-push of those is the live scope's, not the
            // anchor rule's) and any frame Alice sent before it: declarations alone, one frame each, the restore's and the DM
            // among them. §6 may have declared again in between (an old frame of Bob's the restored phone can't open is a
            // loss), and each of those rides too. A backup carries no custody, so a frame sent before the restore isn't one
            // the restored phone pushed.
            val since = spool.framesFrom(alice, row).drop(before).filter { it.id !in earlier && it.sentAt >= restoredAt }
            val described = since.map(::describeFrame)
            assertTrue("only declarations: $described", since.all(::isFlaggedReset))
            val inits = since.map { checkNotNull(initOf(it)).toList() }
            assertEquals("one frame per declaration: $described", inits.distinct().size, since.map { it.id }.distinct().size)
            // The DM is the retry's own frame when its seal minted it, as it does with no other declaration since the
            // restore (RatchetSessionsSetTest pins that); under the lab's timing another may have, and then the DM, an
            // ordinary frame under it, stays out.
            val dmInAnchor = since.filter { it.id == dmId }
            assertTrue("the DM rode only as the retry: $described", dmInAnchor.all { initOf(it)?.contentEquals(retryInit) == true })
            assertTrue("the restore's declaration is another", since.any { it.id != dmId && initOf(it)?.contentEquals(init) == true })

            restoreEra.forEach { (scope, blob) -> spool.expire(scope, blob) }
            // The heal basket on the new calendar, as a phone's 15 min one: it republishes the profile the restore's copies
            // carried, which the spool's 48 h took with them.
            alice.heal()
            lab.rejoinRelay(bob)
            assertTrue(
                "bob never added the DM's declared session: alice's set ${alice.sessionSetWith(bob)?.set}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    val held =
                        bob
                            .sessionSetWith(alice)
                            ?.set
                            ?.sessions
                            .orEmpty()
                            .any { it.id == standing }
                    if (held) 1 else 0
                },
            )
            assertTrue(bob.sendDm(alice, "welcome back"))
            assertTrue(alice.sendDm(bob, "back on the relay"))
            lab.assertConverged(
                listOf(alice, bob),
                atLeast = 5,
                timeoutMs = MeshLab.SPOOL_AWAIT_MS,
                conversation = dmThreadOf(alice, bob),
            )
        }

    /**
     * The session-set contract §11, revision 158: each anchor row follows its phone's first live session in §5's order, with
     * the relay off, as a default install runs. The hello and hi cross, so each side starts a session; a side whose own
     * start, the smaller id, is confirmed after it added the peer's moves its first live session with the scopes unchanged.
     * With no relay the scope table holds no scope, so the keeper hears that move only as an anchor move; it once heard it
     * only through the table's unit moves and left the row on the peer's session until the next heal.
     *
     * The crossing is pinned: both links are held while the hello and hi are sealed, so each side starts its own session
     * before it reads the other's. Each side's row is read only once it holds both sessions live, its own start confirmed,
     * so the first live session has made its last move and the row can't pass on the peer's session before it.
     *
     * Oracle: with no heal run, each row names the scope of its phone's first live session with the other.
     */
    @Test
    fun theAnchorRowsFollowTheFirstLiveSessionWithTheRelayOff() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob", spool).apply { setDisplayName("Bob") }
            lab.leaveRelay(alice)
            lab.leaveRelay(bob)
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            alice.transport.hold(bob.transport)
            bob.transport.hold(alice.transport)
            assertTrue(alice.sendDm(bob, "hello"))
            assertTrue(bob.sendDm(alice, "hi"))
            alice.transport.release(bob.transport)
            bob.transport.release(alice.transport)
            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
            for ((node, peer) in listOf(alice to bob, bob to alice)) {
                val bothLive = lab.tryAwait(1) { if (node.holdsBothLive(peer)) 1 else 0 }
                assertTrue("${node.name} never held both sessions live: ${node.sessionSetWith(peer)?.set}", bothLive)
                val follows = lab.tryAwait(1) { if (node.anchorNamesFirstLive(peer)) 1 else 0 }
                assertTrue(
                    "${node.name}'s anchor row never named its first live session: " +
                        "${node.sessionSetWith(peer)?.set}, row ${node.anchorFor(peer)?.scopeId?.let { hex(it).take(8) }}",
                    follows,
                )
            }
        }

    /** Whether this node holds two live sessions with [peer], its own start among them, confirmed. */
    private suspend fun LabNode.holdsBothLive(peer: LabNode): Boolean {
        val live =
            sessionSetWith(peer)
                ?.set
                ?.sessions
                ?.filter { it.state == SessionState.LIVE }
                .orEmpty()
        return live.size >= 2 && live.any { it.ours } && live.any { !it.ours }
    }

    /** Whether this node's anchor row for [peer] names the scope of its first live session in §5's order. */
    private suspend fun LabNode.anchorNamesFirstLive(peer: LabNode): Boolean {
        val record = sessionSetWith(peer) ?: return false
        val first = SendRules.firstLive(record.set) ?: return false
        val root = record.keys[first.id]?.root ?: return false
        val scope = ScopeCrypto.dmScopeId(RatchetCrypto.exportRoot(root), nodeId, peer.nodeId)
        return anchorFor(peer)?.scopeId?.contentEquals(scope) == true
    }

    /**
     * Revision 162, model seed 53's shape: Alice keeps her identity, pins and contacts but holds no session with Bob and no
     * anchor row (the state a first contact or a lost database key leaves; the setup stands in for it), and declares to him.
     * Bob adopts her declaration. Alice is then restored, over the relay alone, from a backup taken before she read his
     * answer: it holds her declaration standing and the row her pass wrote for it, which names a session Bob holds. The
     * restore's declaration rides that row's scope.
     *
     * Oracle: Bob adds the restore's declaration, and a DM each way converges.
     */
    @Test
    fun aRestoreFromABackupTakenWhileAReinstallsDeclarationStoodReachesTheContact() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            alice.restart { forgetRatchetWith(bob) }
            assertNull("alice holds no set record", alice.sessionSetWith(bob))
            assertNull("and no anchor row", alice.anchorFor(bob))
            assertEquals("alice's declaration", null, alice.resetSession(bob))
            val declared =
                checkNotNull(alice.sessionSetWith(bob)?.set?.declared) { "alice declared nothing: ${alice.sessionSetWith(bob)?.set}" }
            // The keeper's pass, as the 15 min heal runs it, then the backup: before Bob has read her declaration, so before
            // she can read his answer.
            alice.manager.reconcileScopeAnchors()
            checkNotNull(alice.anchorFor(bob)) { "alice's pass wrote no anchor row for her declaration" }
            val backup = alice.snapshotBackup()
            // A declaration from no session crosses a relay alone only through the pair scope, which Bob, holding a live session,
            // doesn't read (the contract's relay-only loss gap), so the pair meets once by radio for him to adopt it.
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            assertTrue(
                "bob never adopted alice's declaration: his set ${bob.sessionSetWith(alice)?.set}",
                lab.tryAwait(1) { if (bob.holdsSession(alice, declared)) 1 else 0 },
            )
            lab.unlink(alice, bob)
            lab.awaitDmScope(bob, alice)
            alice.restoreFromSnapshot(backup)
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            assertTrue(
                "bob never added the restore's declaration: his set ${bob.sessionSetWith(alice)?.set}, " +
                    "alice's ${alice.sessionSetWith(bob)?.set}, her row ${alice.anchorFor(bob)}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.tick()
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    val restored = restoreDeclarationOf(alice, bob)
                    if (restored != null && bob.holdsSession(alice, restored)) 1 else 0
                },
            )
            assertTrue(bob.sendDm(alice, "welcome back"))
            assertTrue(alice.sendDm(bob, "back on the relay"))
            lab.assertConverged(listOf(alice, bob), atLeast = 4, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(alice, bob))
        }

    /**
     * A restored phone's first frame from a locked peer is a classical init (the session-set contract §1, revision 57; §10's
     * state loss, revision 47; §3's lock, revisions 27 and 28). Bob, holding no `pqkeys` of Alice's, writes her on FSR §7;
     * none of Alice's frames reach him, so his session stays his own unconfirmed init and every frame of his carries it.
     * Alice then pins and keeps Bob, and is restored from a backup with Bob's `pqkeys` frame gone, so her restore's
     * declaration waits for her readiness. Bob's next DM, the first frame Alice judges after the restore, enters Bob at
     * that frame carrying the restore's state loss, and the lock's refusal is covered by it. Once Alice is ready, one
     * declaration goes, not two; Bob hears it and seals his DMs again.
     *
     * Oracle: Alice in the set right after the refusal, with the state loss owed and her restore's reset held; exactly one
     * `dmLossesDeclared` past it, and the hold's wait ended there (revision 187: it ends only at the peer's `pqkeys`); both
     * of Bob's DMs delivered; a DM each way converges.
     */
    @Test
    fun aRestoredPhonesFirstFrameFromALockedPeerIsAClassicalInit() = runBlocking { restoredThenClassicalInit(aliceSmaller = true) }

    /** [aRestoredPhonesFirstFrameFromALockedPeerIsAClassicalInit] with Alice the larger id. */
    @Test
    fun aRestoredPhonesFirstFrameFromALockedPeerIsAClassicalInitLargerFirst() =
        runBlocking { restoredThenClassicalInit(aliceSmaller = false) }

    private suspend fun restoredThenClassicalInit(aliceSmaller: Boolean) {
        val (smaller, larger) = bySize(lab.pqNode("alice", limits = PQ_LAB_CLOCK), lab.pqNode("bob", limits = PQ_LAB_CLOCK))
        val (alice, bob) = if (aliceSmaller) smaller to larger else larger to smaller
        // Nothing of Alice's reaches Bob, and his `pqkeys` reach her only while she asks for them below.
        val aliceToBob = { w: WireEnvelope -> w.isPqKeys() || w.isDmFrom(alice) }
        lab.link(alice, bob) {
            alice.transport.lossy(bob.transport, aliceToBob)
            bob.transport.lossy(alice.transport) { it.isPqKeys() }
        }
        lab.awaitAcquainted(alice, bob)
        assertTrue(bob.sendDm(alice, BEFORE))
        assertTrue("bob's first DM never reached alice", lab.tryAwait(1) { alice.count(bob, BEFORE) })
        lab.befriend(alice, bob)
        becomeReadyToward(alice, bob)
        bob.transport.lossy(alice.transport) { it.isPqKeys() }
        assertTrue("alice holds bob locked", alice.pqPinned(bob.nodeId) && alice.manager.pqKeepSet().keeps(bob.nodeId))
        assertFalse("bob holds no pin of alice", bob.pqPinned(alice.nodeId))
        assertTrue("bob's session is his own unconfirmed init", bob.ratchetRow(alice)?.let { it.weAreInitiator && !it.confirmed } == true)

        // Bob's first DM is gone from his custody, so the first frame Alice judges after the restore is the next one.
        bob.forgetCustody { true }
        lab.unlink(alice, bob)
        alice.restoreFromBackup { db.peerPqDao().deleteKeys(listOf(bob.nodeId)) }
        lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
        assertNull("the restore holds no set rows for bob yet", alice.sessionSetWith(bob))
        lab.link(alice, bob) {
            alice.transport.lossy(bob.transport, aliceToBob)
            bob.transport.lossy(alice.transport) { it.isPqKeys() }
        }
        lab.awaitAcquainted(alice, bob)
        val refused = alice.metrics.keys().pqDowngradeRefused
        val declared = alice.metrics.keys().dmLossesDeclared

        assertTrue(bob.sendDm(alice, AFTER))
        lab.await(1) { (alice.metrics.keys().pqDowngradeRefused - refused).toInt() }
        withContext(Dispatchers.Default) { alice.transport.awaitInboundDrained() }
        val entered =
            checkNotNull(alice.sessionSetWith(bob)) { "alice never entered the set at bob's classical init: ${alice.rowLine(bob)}" }
        assertTrue("the entry carries the restore's state loss: ${entered.set}", entered.set.owesStateLoss)
        assertEquals("nothing minted while not ready", declared, alice.metrics.keys().dmLossesDeclared)
        assertTrue("the restore holds its reset for readiness", bob.nodeId in alice.manager.restoreResetsAwaitingPq)

        alice.transport.lossy(bob.transport) { it.isPqKeys() }
        becomeReadyToward(alice, bob)
        for (body in listOf(BEFORE, AFTER)) {
            assertTrue("$body never came back to alice: ${alice.rowLine(bob)}", lab.tryAwait(1) { alice.count(bob, body) })
        }
        assertEquals("one declaration, not two", declared + 1, alice.metrics.keys().dmLossesDeclared)
        // The session-set contract's revision 187: with the re-ask gone, the hold's wait ends only here, at the peer's
        // `pqkeys`, its declaration minted in the set.
        assertFalse("the restore hold's wait never ended", bob.nodeId in alice.manager.restoreResetsAwaitingPq)
        assertTrue(alice.sendDm(bob, "alice after her restore"))
        assertTrue(bob.sendDm(alice, "bob after it"))
        lab.assertConverged(listOf(alice, bob), atLeast = 4, conversation = dmThreadOf(alice, bob))
        assertEquals("still one declaration", declared + 1, alice.metrics.keys().dmLossesDeclared)
    }

    /** [node]'s ask for [peer]'s `pqkeys` past the grace, until [node] pins them: it becomes ready toward [peer]. */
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

    /**
     * No session and no row toward [peer], with identity, pins and contacts kept: every ratchet row toward [peer] goes, and the
     * anchor row with it.
     */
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
        db.dmScopeAnchorDao().delete(peer.nodeId)
    }

    private suspend fun LabNode.holdsSession(
        peer: LabNode,
        id: SessionId,
    ): Boolean =
        sessionSetWith(peer)
            ?.set
            ?.sessions
            .orEmpty()
            .any { it.id == id }

    /**
     * The restored [alice]'s declaration toward [bob]: the standing one, or her flagged session Bob already answered. A backup
     * carries no session, so any she holds is the restore's.
     */
    private suspend fun restoreDeclarationOf(
        alice: LabNode,
        bob: LabNode,
    ): SessionId? {
        val set = alice.sessionSetWith(bob)?.set ?: return null
        return set.declared ?: set.sessions.lastOrNull { it.ours && it.flagged && it.state == SessionState.LIVE }?.id
    }

    private suspend fun LabNode.anchorFor(peer: LabNode): DmScopeAnchorEntity? =
        db.dmScopeAnchorDao().all().firstOrNull { it.peerId == peer.nodeId }

    /** The frames [from] put into [anchor]'s scope, in push order, opened with the anchor's own keys. */
    private fun FakeSpool.framesFrom(
        from: LabNode,
        anchor: DmScopeAnchorEntity,
    ): List<RelayEnvelope> =
        pushedTo(hex(anchor.scopeId)).mapNotNull { id ->
            val blob = pushedData[id] ?: return@mapNotNull null
            val sealed =
                runCatching {
                    ScopeCrypto.open(ScopeCrypto.SealKeys(anchor.sealKey, anchor.nonceKey), anchor.scopeId, blob)
                }.getOrNull()
            sealed?.let { WireCodec.decodeEnvelope(it.signed) }?.takeIf { it.senderId == from.nodeId }
        }

    /** The init ephemeral [env]'s ratchet header carries, or null. */
    private fun initOf(env: RelayEnvelope): ByteArray? =
        WireCodec
            .decodePayload<ChatContent>(env.payload)
            ?.enc
            ?.r
            ?.init
            ?.eph

    /** Whether [env] is a flagged reset (a `chat` whose ratchet header sets `FLAG_RESET` and carries an init). */
    private fun isFlaggedReset(env: RelayEnvelope): Boolean {
        val r = WireCodec.decodePayload<ChatContent>(env.payload)?.enc?.r ?: return false
        return env.type == FrameType.CHAT && r.init != null && r.flags and RatchetHeader.FLAG_RESET != 0
    }

    /** [env] for a failure message: its id and type, and its ratchet header's flags and whether it carries an init. */
    private fun describeFrame(env: RelayEnvelope): String {
        val r = WireCodec.decodePayload<ChatContent>(env.payload)?.enc?.r
        return "${env.id} ${env.type} flags=${r?.flags} init=${r?.init != null}"
    }

    private companion object {
        const val BEFORE = "bob before alice's restore"
        const val AFTER = "bob after alice's restore"

        const val MINUTE_MS = 60_000L

        /** §6's retry, 48 h after the declaration. */
        const val RETRY_MS = 48L * 60 * MINUTE_MS
    }
}

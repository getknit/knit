package app.getknit.knit.mesh.lab

import androidx.room3.executeSQL
import androidx.room3.withWriteTransaction
import app.getknit.knit.data.crypto.IdentityKeyStore
import app.getknit.knit.data.scopeanchor.DmScopeAnchorEntity
import app.getknit.knit.mesh.DropReason
import app.getknit.knit.mesh.MeshManager
import app.getknit.knit.mesh.MeshRouter
import app.getknit.knit.mesh.PqAskPlanner
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
import app.getknit.knit.mesh.spool.DmScopeAnchors
import app.getknit.knit.mesh.spool.FakeSpool
import app.getknit.knit.mesh.spool.hex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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
 * A restore toward a contact the relay is the only path to (#324, ADR 2026-11.dgj2, spec C-3.1-6). A restore holds no
 * session, so its resets replace no root and C-3.1-4 alone left them on the radios, while the contact, still confirmed on
 * the old session, kept reading the old DM scope. The backup carries that scope as the contact's **anchor**; armed by the
 * restore, it takes the one pending reset (C-3.1-5) until the contact answers, re-sent while it waits, for at most
 * [DmScopeAnchors.ARM_WINDOW_MS]. Every node here runs without a board, and the pair parts its radios after meeting, so
 * what is judged is what the relay alone carried. [RestoreLabTest] holds the radio cases.
 */
@RunWith(RobolectricTestRunner::class)
@Suppress("LargeClass") // the relay-alone restore cases, one scenario each
class RestoreOverRelayLabTest {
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

    /** Alice and Bob, boards off, met on [spool] and then parted on the radios: the relay is their only path. */
    private suspend fun relayOnlyPair(spool: FakeSpool): Pair<LabNode, LabNode> {
        val alice = lab.node("alice", spool = spool, board = false).apply { setDisplayName("Alice") }
        val bob = lab.node("bob", spool = spool, board = false).apply { setDisplayName("Bob") }
        lab.meetOnTheRelay(alice, bob)
        return alice to bob
    }

    private suspend fun LabNode.anchorFor(peer: LabNode): DmScopeAnchorEntity? =
        db.dmScopeAnchorDao().all().firstOrNull {
            it.peerId ==
                peer.nodeId
        }

    /**
     * The frames [from] put into [anchor]'s scope, in push order, opened with the anchor's own keys. The spool cannot tell
     * pushers apart, and the peer still pushes into the scope it reads, so a count of [from]'s alone is the oracle.
     */
    private fun FakeSpool.framesFrom(
        from: LabNode,
        anchor: DmScopeAnchorEntity,
    ): List<RelayEnvelope> =
        pushedTo(hex(anchor.scopeId)).mapNotNull { id ->
            val blob = pushedData[id] ?: return@mapNotNull null
            val sealed =
                runCatching {
                    ScopeCrypto.open(
                        ScopeCrypto.SealKeys(anchor.sealKey, anchor.nonceKey),
                        anchor.scopeId,
                        blob,
                    )
                }.getOrNull()
            sealed?.let { WireCodec.decodeEnvelope(it.signed) }?.takeIf { it.senderId == from.nodeId }
        }

    /** Whether this node holds [peer]'s session [id] in its set. */
    private suspend fun LabNode.holds(
        peer: LabNode,
        id: SessionId,
    ): Boolean =
        sessionSetWith(peer)
            ?.set
            ?.sessions
            .orEmpty()
            .any { it.id == id }

    /** [env] for a failure message: its id and type, and its ratchet header's flags, init and the init's hex prefix. */
    private fun describeFrame(env: RelayEnvelope): String {
        val r = WireCodec.decodePayload<ChatContent>(env.payload)?.enc?.r
        val eph = r?.init?.eph?.let { hex(it).take(INIT_HEX_PREFIX) }
        return "${env.id} ${env.type} flags=${r?.flags} init=${r?.init != null} eph=$eph"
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

    private fun LabNode.listsScope(scopeHex: String): Boolean = manager.spoolStatus().flatMap { it.scopes }.any { it.scopeHex == scopeHex }

    /**
     * Waits until [node]'s keeper holds [peer]'s anchor at a scope [node] lists. A set peer holds a scope per session, so
     * which of them backs the anchor is the keeper's to say, not the caller's.
     */
    private suspend fun awaitListedAnchor(
        node: LabNode,
        peer: LabNode,
    ) {
        val listed = suspend { node.anchorFor(peer)?.scopeId?.let { node.listsScope(hex(it)) } == true }
        val kept = lab.tryAwait(1) { if (listed()) 1 else 0 }
        val at = node.anchorFor(peer)?.scopeId?.let { hex(it) }
        assertTrue("${node.name}'s keeper never wrote ${peer.name}'s anchor at a listed scope: $at", kept)
    }

    /** Waits until [node]'s keeper holds [peer]'s anchor at the pair's live DM scope (the backup's), and returns its hex. */
    private suspend fun awaitAnchor(
        node: LabNode,
        peer: LabNode,
    ): String {
        val live = checkNotNull(node.dmScopeStatus(peer)) { "${node.name} holds no DM scope with ${peer.name}" }.scopeHex
        assertTrue(
            "${node.name}'s keeper never wrote ${peer.name}'s anchor at $live: ${node.anchorFor(peer)?.scopeId?.let { hex(it) }}",
            lab.tryAwait(1) { if (node.anchorFor(peer)?.scopeId?.let { hex(it) } == live) 1 else 0 },
        )
        return live
    }

    /**
     * The restored [alice]'s reset answered over the relay alone: she confirms, both sides list one new DM scope, the
     * [anchor] leaves her table and its row moves to the new scope, unarmed, and a fresh DM each way lands over the relay.
     * [atLeast] is what the thread holds once both fresh DMs are in.
     *
     * [withheld] says Alice holds a flagged reset of hers that is no longer the pending one (a superseded reset), which
     * C-3.1-5 keeps out of every DM scope: her side of the new scope then never converges, so only Bob's is awaited, and
     * the radios re-link after the relay delivered both DMs, for the oracle's custody leg alone (as
     * `ResetOverRelayLabTest`'s second-reset case does).
     */
    private suspend fun assertAnsweredOverTheRelay(
        alice: LabNode,
        bob: LabNode,
        anchor: String,
        atLeast: Int,
        withheld: Boolean = false,
    ) {
        assertTrue(
            "alice never confirmed over the relay (alice on ${alice.session(bob)?.rootHash}, bob on ${bob.session(alice)?.rootHash})",
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (alice.session(bob)?.confirmed == true) 1 else 0 },
        )
        if (!withheld) lab.awaitDmScope(alice, bob, notScope = anchor)
        lab.awaitDmScope(bob, alice, notScope = anchor)
        val scope = checkNotNull(bob.dmScopeStatus(alice)).scopeHex
        assertEquals("both sides on one scope", scope, alice.dmScopeStatus(bob)?.scopeHex)
        assertTrue(
            "the anchor stayed on alice's table after the answer",
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (alice.listsScope(anchor)) 0 else 1 },
        )
        // One local keeper pass, not a spool round: the default wait.
        val moved = lab.tryAwait(1) { alice.anchorFor(bob)?.let { if (hex(it.scopeId) == scope && it.armedUntil == 0L) 1 else 0 } ?: 0 }
        // Read after the wait, so the message says what the keeper ended on and which of its deletes could have fired:
        // `keep` (our pending reset), `!in targets`, or `deleteUnarmed` (the arming against now).
        val row = alice.anchorFor(bob)
        assertTrue(
            "the keeper never moved the anchor to $scope: row ${row?.let { hex(it.scopeId) }} armedUntil=${row?.armedUntil} " +
                "now=${alice.now()}, own pending reset=${alice.holdsOwnPendingResetTo(bob)}, target=${alice.keepsAnchorFor(bob)}, " +
                "session ${alice.session(bob)?.let { "confirmed=${it.confirmed} initiator=${it.weAreInitiator} root=${it.rootHash}" }}",
            moved,
        )
        assertTrue(alice.sendDm(bob, "back on the relay"))
        assertTrue(bob.sendDm(alice, "welcome back"))
        lab.await(atLeast, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
            minOf(alice.decrypted(alice.dmWith(bob)).size, bob.decrypted(bob.dmWith(alice)).size)
        }
        if (withheld) lab.link(alice, bob)
        lab.assertConverged(listOf(alice, bob), atLeast = atLeast, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
            it.dmWith(if (it === alice) bob else alice)
        }
    }

    /**
     * #324: Alice restores while the relay is the only path to Bob. Her restore reset replaces no root, so before the
     * anchor it went out on the radios alone, and Bob, still confirmed on the old session, kept reading the old scope and
     * never heard it. Her backup carried that scope as Bob's anchor: armed, it takes exactly the reset (C-3.1-5), Bob pulls
     * and adopts it and answers into the new scope. Pass: a fresh DM each way lands over the relay, the anchor scope
     * leaves the table, and the spool took exactly one blob into the anchor from the restore onwards, none after the
     * answer. (A DM Bob sent while she was away is the next case's, parked.)
     */
    @Test
    fun aRestoredNodeReachesAContactItMeetsOnlyOnTheRelay() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            val anchor = awaitAnchor(alice, bob)
            val row = checkNotNull(alice.anchorFor(bob))

            lab.leaveRelay(alice)
            alice.restoreFromBackup()
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            assertTrue("armed by the restore", checkNotNull(alice.anchorFor(bob)).armedUntil > alice.now())
            val beforeReset = spool.framesFrom(alice, row).size
            lab.rejoinRelay(alice)

            assertAnsweredOverTheRelay(alice, bob, anchor, atLeast = 4)
            val ours = spool.framesFrom(alice, row).drop(beforeReset)
            assertTrue("only a flagged reset of alice's went into the anchor: ${ours.map(::describeFrame)}", ours.all(::isFlaggedReset))
            assertEquals("exactly the reset went into the anchor, nothing after the answer", 1, ours.size)
        }

    /**
     * #324's other half, #325: a DM Bob sent while Alice was away, sealed under the session her restore wiped. Bob adopts
     * her reset over the anchor and re-seals it under the new root, same id (`resealRecentDmsTo`). Every custody keeps the
     * first bytes it stored under an id (`ForwardSync.onSeen`, ADR 2026-10.dmgw), Bob's own included, so the re-seal rides
     * the relay as a held re-seal instead (`ScopeSync.onReseal`, spec C-4.4-19): pushed into the pair's new DM scope, where
     * Alice pulls and opens it. Pass: the DM is readable on Alice's side, over the relay alone.
     */
    @Test
    fun aDmSentWhileARestoredRelayOnlyContactWasAwayReachesItOnTheReseal() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            val anchor = awaitAnchor(alice, bob)
            lab.leaveRelay(alice)
            assertTrue(bob.sendDm(alice, "while you were away"))
            alice.restoreFromBackup()
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            lab.rejoinRelay(alice)
            assertAnsweredOverTheRelay(alice, bob, anchor, atLeast = 5)
            assertTrue(
                "the re-seal never opened on alice's side: ${alice.decrypted(alice.dmWith(bob)).map { it.second }}",
                alice.decrypted(alice.dmWith(bob)).any { it.second == "while you were away" },
            )
        }

    /**
     * Design-pass R2 under round-1 finding S1: the backup is older than Bob's prekey retention (current plus four), and
     * Bob keeps signing profiles that each pin a prekey five ids on — what a peer minting ids to make us flood resets
     * would send. Alice's restore reset, sealed against the prekey the backup pinned, is one Bob can only refuse. His
     * profiles reach her through the anchor's drain, and each would owe a re-root: none goes inside the hour since her
     * last reset (each counted `RESTORE_RESET_REFUSED`), then exactly one, against the newest pin, which the anchor
     * carries. Pass: the pair converges over the relay alone on that one root.
     */
    @Test
    fun aRestoredNodeReachesAContactWhosePrekeyRotatedPastItsBackup() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            val anchor = awaitAnchor(alice, bob)
            lab.leaveRelay(alice)
            val pinned = checkNotNull(alice.session(bob)?.peerPrekeyId)
            alice.restoreFromBackup()
            // The restore's own reset first: `finishRestore` runs on the boot's seeding coroutine, after this returns.
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            assertEquals("the backup's pin", pinned, alice.session(bob)?.peerPrekeyId)
            val restoreEra = checkNotNull(alice.session(bob)).establishedAt
            repeat(PREKEY_PROFILES) { profile ->
                repeat(IdentityKeyStore.SPK_KEEP) { bob.identity.rotatePrekey(bob.now()) }
                bob.setStatus("rotated ${profile + 1}")
            }
            val newest = pinned + PREKEY_PROFILES * IdentityKeyStore.SPK_KEEP

            lab.rejoinRelay(alice)
            assertTrue(
                "bob's newest prekey never reached alice through the anchor: still ${alice.session(bob)?.peerPrekeyId}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (alice.session(bob)?.peerPrekeyId == newest) 1 else 0 },
            )
            assertEquals("no re-root inside the hour", restoreEra, alice.session(bob)?.establishedAt)
            assertTrue(
                "the held re-roots were counted: ${alice.session(bob)?.let {
                    "pk=${it.peerPrekeyId} confirmed=${it.confirmed} last=${it.lastResetSentAt} era=${it.establishedAt}"
                }} now=${alice.now()} armed=${alice.anchorFor(bob)?.armedUntil} drops=${alice.metrics.frames().dropsByReason}",
                lab.tryAwait(1) { if ((alice.metrics.frames().dropsByReason[DropReason.RESTORE_RESET_REFUSED] ?: 0L) > 0L) 1 else 0 },
            )

            lab.clock.advance(RatchetSessions.RESTORE_REROOT_FLOOR_MS)
            assertTrue(
                "the heal basket never re-rooted past the floor",
                lab.tryAwait(1) {
                    alice.heal()
                    if (alice.session(bob)?.establishedAt != restoreEra) 1 else 0
                },
            )
            val reRooted = alice.session(bob)?.establishedAt
            alice.heal()
            assertEquals("one re-root, not one per profile", reRooted, alice.session(bob)?.establishedAt)
            // The restore's own reset, on the prekey Bob left, is no longer the pending one: it stays out of every scope.
            assertAnsweredOverTheRelay(alice, bob, anchor, atLeast = 4, withheld = true)
        }

    /**
     * Round-1 finding C1: Bob rotated twice since the backup, which he still keeps (current plus four). Alice's restore
     * reset, against the pinned prekey, is one he opens, so his newer profile owes nothing: a second root then would land
     * inside the floor his adoption of the first starts. Alice is on the relay as she restores, so her reset is in the
     * anchor before his profile drains. Pass: the pair converges over the relay on the restore's own root, and Bob never
     * floored a reset of hers.
     */
    @Test
    fun aRestoredNodeReachesAContactWhosePrekeyRotatedWithinRetention() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            val anchor = awaitAnchor(alice, bob)
            lab.leaveRelay(alice)
            repeat(ROTATIONS_KEPT) {
                bob.identity.rotatePrekey(bob.now())
                bob.setStatus("rotated ${it + 1}")
            }
            alice.relayLeft = false // back on the relay from the restore's own boot
            alice.restoreFromBackup()
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            val restoreEra = checkNotNull(alice.session(bob)).establishedAt

            assertAnsweredOverTheRelay(alice, bob, anchor, atLeast = 4)
            assertEquals("on the restore's own root", restoreEra, alice.session(bob)?.establishedAt)
            assertEquals(
                "bob floored no reset of alice's",
                0L,
                bob.metrics.frames().dropsByReason[DropReason.RATCHET_RESET_FLOORED] ?: 0L,
            )
        }

    /**
     * Design-pass R1: a second reset over the restore's, inside the window, re-roots and puts the restore's root (which
     * Bob never derived) in its slot. The anchor follows the pending reset whatever the slot holds, so it carries the
     * second, and only it: the first is no longer pending (C-3.1-5). Alice is off the relay for both.
     */
    @Test
    fun aSecondResetAfterARestoreIsCarriedByTheAnchor() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            val anchor = awaitAnchor(alice, bob)
            lab.leaveRelay(alice)
            alice.restoreFromBackup()
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            val restoreRoot = checkNotNull(alice.session(bob)).rootHash
            lab.clock.advance(RatchetSessions.RESET_REPLACEMENT_MIN_INTERVAL_MS)
            assertEquals("the second reset went out", null, alice.resetSession(bob))
            val newRoot = checkNotNull(alice.session(bob)).rootHash
            assertNotEquals("the second re-rooted", restoreRoot, newRoot)
            val row = checkNotNull(alice.anchorFor(bob))
            val before = spool.framesFrom(alice, row).size
            lab.rejoinRelay(alice)

            assertTrue(
                "bob never adopted the second reset: bob on ${bob.session(alice)?.rootHash}, alice on $newRoot",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (bob.session(alice)?.rootHash == newRoot) 1 else 0 },
            )
            assertAnsweredOverTheRelay(alice, bob, anchor, atLeast = 4, withheld = true)
            val ours = spool.framesFrom(alice, row).drop(before)
            assertEquals("the second reset alone went into the anchor: ${ours.map { it.id }}", 1, ours.size)
            assertTrue(isFlaggedReset(ours.single()))
        }

    /**
     * Design-pass R3: a removed contact's anchor goes at once and does not come back on a restart (the keeper writes only
     * for the peers a restore resets, and the removal deleted the thread that made Bob one). A later restore pushes nothing
     * into Bob's old scope. Its subject is the anchor's absence, which the oracle cannot see: Alice's side of the thread is
     * gone by the removal, so the pair has no common thread left to converge.
     *
     * lab-lint: allow missing-oracle — the removal deletes Alice's thread, so there is no shared conversation to converge
     */
    @Test
    fun aRemovedContactKeepsNoAnchorAndARestorePushesNothingIntoItsScope() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            val anchor = awaitAnchor(alice, bob)
            alice.removeContact(bob)
            assertNull("dropped with the contact", alice.anchorFor(bob))
            alice.restart()
            alice.heal() // its basket runs a full reconcile: the restart's pass is now observed, not assumed
            assertNull("no row after a restart", alice.anchorFor(bob))
            lab.leaveRelay(bob)
            val before = spool.pushedTo(anchor).size

            alice.restoreFromBackup()
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            assertNull("no row after a restart and a restore", alice.anchorFor(bob))
            assertFalse(
                "a push went into the removed contact's scope",
                lab.tryAwait(1, timeoutMs = NOTHING_MORE_MS) { spool.pushedTo(anchor).size - before },
            )
            assertFalse("the old scope is not on alice's table", alice.listsScope(anchor))
        }

    /**
     * Design-pass R5: a restore file is hostile input. A row of the wrong lengths and an arming far past any window do no
     * harm: the restore disarms every row and arms Bob's for the window alone, the closing reconcile drops the malformed
     * row, and the pair converges as in the plain case.
     */
    @Test
    fun aRestoreFileWithMalformedOrOverArmedAnchorsDoesNoHarm() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            val anchor = awaitAnchor(alice, bob)
            lab.leaveRelay(alice)
            val anchors = alice.db.dmScopeAnchorDao()
            alice.restoreFromBackup {
                anchors.put(
                    DmScopeAnchorEntity("0".repeat(MALFORMED_PEER_LENGTH), ByteArray(3), ByteArray(5), ByteArray(32), Long.MAX_VALUE, 1L),
                )
                anchors.arm(bob.nodeId, Long.MAX_VALUE)
            }
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            val armed = checkNotNull(alice.anchorFor(bob)).armedUntil
            assertTrue("armed for the window at most: $armed", armed in (alice.now() + 1)..(alice.now() + DmScopeAnchors.ARM_WINDOW_MS))
            assertTrue(
                "the malformed row outlived the restore's reconcile",
                lab.tryAwait(1) { if (anchors.all().any { it.peerId != bob.nodeId }) 0 else 1 },
            )
            lab.rejoinRelay(alice)
            assertAnsweredOverTheRelay(alice, bob, anchor, atLeast = 4)
        }

    /**
     * A stale anchor: the pair reset after the backup, so the file carries a scope of an era they left. The restore pushes
     * at most its reset there (C-3.1-5 holds for any anchor) and nothing breaks. Bob still drains that scope for the
     * replaced root's 48 h, so here it can even carry the reset; past that it reaches nobody and the radios, as before the
     * anchor, bring the pair back.
     */
    @Test
    fun aStaleAnchorPushesNothingButTheResetAndThePairStillConverges() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            val staleScope = awaitAnchor(alice, bob)
            val stale = checkNotNull(alice.anchorFor(bob))
            assertEquals("bob's reset went out", null, bob.resetSession(alice))
            assertTrue(
                "alice never adopted bob's reset over the relay",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    if (alice.session(bob)?.rootHash == bob.session(alice)?.rootHash && bob.session(alice)?.confirmed == true) 1 else 0
                },
            )
            lab.awaitDmScope(alice, bob, notScope = staleScope)
            awaitAnchor(alice, bob)
            // The backup predates Bob's reset by hours, as a real one does. With no gap, Bob's flagged reset, re-served to
            // the restored Alice inside the same second, wins her race, and rule C's freshness half (a frame sealed more than
            // the skew bound past the winning init, ADR 2026-10.4mjm) cannot tell his answer to her reset from it.
            lab.clock.advance(STALE_ERA_GAP_MS)
            lab.leaveRelay(alice)
            val before = spool.pushedTo(staleScope).size

            alice.restoreFromBackup { db.dmScopeAnchorDao().put(stale) } // the older backup's row
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            lab.rejoinRelay(alice)
            lab.link(alice, bob)
            lab.assertConverged(listOf(alice, bob), atLeast = 2, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                it.dmWith(if (it === alice) bob else alice)
            }
            assertTrue("only the reset went into the stale scope", spool.pushedTo(staleScope).size - before <= 1)
        }

    /**
     * ADR 2026-11.dgj2's re-send: Bob is off the relay for three days after the restore, past our custody's day and the
     * spool's two (modelled by expiring every blob the spool holds for the pair). Without a re-send nothing would put the
     * reset back where he reads. The heal basket re-sends it under the same init once its last copy is a day old, and Bob,
     * back on the relay, adopts it. The jump is past the 48 h lint bound on purpose: that is the outage under test, and
     * Alice holds no receive epoch of Bob's for the sweep to reap (her restore wiped them, and Bob has not answered).
     */
    @Test
    fun aRestoreResetReachesAContactOffTheRelayForThreeDays() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            val anchor = awaitAnchor(alice, bob)
            val row = checkNotNull(alice.anchorFor(bob))
            // Alice's flagged resets in the anchor, counted from before the restore: meeting on the relay already pushed
            // into that scope, so its size alone says nothing about the reset.
            val resetsBefore = spool.framesFrom(alice, row).count(::isFlaggedReset)
            lab.leaveRelay(bob)
            alice.restoreFromBackup()
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            var firstSent = checkNotNull(alice.session(bob)).lastResetSentAt
            assertTrue(
                "the restore reset never reached the anchor",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    spool.framesFrom(alice, row).count(::isFlaggedReset) - resetsBefore
                },
            )
            val pendingInit = checkNotNull(alice.session(bob)).establishedAt
            // Everything Alice pushes for Bob is at the spool before the calendar moves (her live scope converged; the
            // anchor never does on her side, as she refills it with nothing but the reset), so the TTL below takes all of it: a
            // frame pushed only after the jump would carry a stamp Bob's carry gate refuses as three days old, and his side
            // of that scope would never converge here, while a real spool holds it for its own two days.
            assertTrue(
                "alice's scopes for bob never settled at the spool",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    val mine =
                        alice.manager
                            .spoolStatus()
                            .flatMap { it.scopes }
                            .filter { it.label == bob.nodeId && !it.pair && !it.retiring }
                    if (mine.isNotEmpty() && mine.all { it.converged }) 1 else 0
                },
            )

            // The first re-send, at the floor: inside the reset's epoch, so its marker sits at a later place in the chain than
            // the reset, and the anchor takes it by its init all the same (revision 153 keeps the classical rule).
            lab.clock.advance(DmScopeAnchors.RESEND_FLOOR_MS)
            val atFloor = spool.framesFrom(alice, row).count(::isFlaggedReset)
            assertTrue(
                "never re-sent at the floor",
                lab.tryAwait(1) {
                    alice.heal()
                    if (checkNotNull(alice.session(bob)).lastResetSentAt > firstSent) 1 else 0
                },
            )
            firstSent = checkNotNull(alice.session(bob)).lastResetSentAt
            assertTrue(
                "the 20 h marker never reached the anchor",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { spool.framesFrom(alice, row).count(::isFlaggedReset) - atFloor },
            )

            // lab-lint: allow clock-jump-over-48h — the three-day outage is the subject; Alice holds no receive epoch to reap
            lab.clock.advance(THREE_DAYS_MS - DmScopeAnchors.RESEND_FLOOR_MS)
            // The spool's own 48 h TTL, which this one does not keep: everything pushed before the jump is gone.
            spool.pushedInto.toList().forEach { (scope, blob) -> spool.expire(scope, blob) }
            val before = spool.framesFrom(alice, row).count(::isFlaggedReset)
            // A basket already under way when the clock jumped judged the old calendar and counts as this heal: heal again.
            assertTrue(
                "never re-sent from the heal basket",
                lab.tryAwait(1) {
                    alice.heal()
                    if (checkNotNull(alice.session(bob)).lastResetSentAt > firstSent) 1 else 0
                },
            )
            val resent = checkNotNull(alice.session(bob))
            assertEquals("under the same init, no new root", pendingInit, resent.establishedAt)
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { spool.framesFrom(alice, row).count(::isFlaggedReset) - before }

            lab.rejoinRelay(bob)
            assertAnsweredOverTheRelay(alice, bob, anchor, atLeast = 4)
        }

    /**
     * The session-set contract §11, revisions 152 to 154: the same three-day outage toward a contact in the session set.
     * Alice's restore mints a set declaration (§6), not a §7 reset; the armed anchor carries it as it carries a §7 restore
     * reset. Nothing sends it again: 30 h on the anchor holds no second frame of it. A declaration §6 mints meanwhile (Bob's
     * old frames there are unreadable to the restored phone and count toward its heuristic, revision 156) rides once, under
     * its own init. §6's 48 h retry mints a fresh declaration under a new init, and the anchor takes that one too, once, by
     * its own frame id. Before revision 152 the
     * anchor took nothing of a set peer's and the declaration's own scopes were ones Bob never reads, so he stayed dark.
     *
     * Oracle: the declaration reaches the anchor; at 30 h every flagged frame of Alice's since is a new declaration's, one
     * frame each; at 50 h the retry's (or a later declaration's) is; every declaration rides as one frame; at three days,
     * the restore-era blobs gone to the spool's 48 h, Bob back on the relay adds the current declaration, and a fresh DM
     * each way converges.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun aSetPeersRestoreDeclarationReachesAContactOffTheRelayForThreeDays() =
        runBlocking {
            val spool = FakeSpool()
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
            assertTrue("in the set", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)
            lab.unlink(alice, bob)
            lab.awaitDmScope(alice, bob)
            lab.awaitDmScope(bob, alice)
            // A set pair holds a scope per session; the anchor is whichever one the keeper took, so it is read, not matched.
            assertTrue("alice's keeper wrote no anchor for bob", lab.tryAwait(1) { if (alice.anchorFor(bob) != null) 1 else 0 })
            val row = checkNotNull(alice.anchorFor(bob))
            val flaggedBefore = spool.framesFrom(alice, row).count(::isFlaggedReset)

            lab.leaveRelay(bob)
            alice.restoreFromBackup()
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            checkNotNull(alice.sessionSetWith(bob)?.set?.declared) { "alice's restore declared nothing: ${alice.sessionSetWith(bob)?.set}" }
            val reached =
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    spool.framesFrom(alice, row).count(::isFlaggedReset) - flaggedBefore
                }
            if (!reached) fail("the restore declaration never reached the anchor: ${anchorDiagnosis(spool, alice, bob, row)}")
            val record = checkNotNull(alice.sessionSetWith(bob))
            val declared = checkNotNull(record.set.declared)
            val init = checkNotNull(record.keys[declared]?.initEphPub)
            // What the spool holds from the restore: three days on, past its 48 h, all of it is gone.
            val restoreEra = spool.pushedInto.toList()

            // Revision 154: no re-send. 30 h on, inside §6's 48 h, heals and minute passes put no second frame of the restore's
            // declaration into the anchor. A declaration §6's heuristic minted meanwhile rides once, under its own init.
            lab.clock.advance(THIRTY_HOURS_MS)
            val before = spool.framesFrom(alice, row).count(::isFlaggedReset)
            alice.heal()
            alice.tick()
            val more =
                lab.tryAwait(1, timeoutMs = NOTHING_MORE_MS) {
                    alice.manager.refreshRelays()
                    spool.framesFrom(alice, row).count(::isFlaggedReset) - before
                }
            val late = spool.framesFrom(alice, row).filter(::isFlaggedReset).drop(before)
            assertTrue(
                "the restore's declaration went into the anchor again at 30 h: ${late.map(::describeFrame)} (got $more)",
                late.none { initOf(it)?.contentEquals(init) == true },
            )
            assertEquals(
                "one frame per new declaration at 30 h: ${late.map(::describeFrame)}",
                late.mapNotNull { initOf(it)?.toList() }.distinct().size,
                late.map { it.id }.distinct().size,
            )

            // §6's retry: 50 h on, the minute pass has minted a fresh declaration under a new init, and the anchor holds it.
            // lab-lint: allow clock-jump-over-48h — the outage past §6's 48 h retry is the subject; Alice holds no receive epoch
            lab.clock.advance(TWENTY_HOURS_MS)
            assertTrue(
                "§6's retry never declared again: alice's set ${alice.sessionSetWith(bob)?.set}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.tick()
                    if (alice
                            .sessionSetWith(bob)
                            ?.set
                            ?.declared
                            ?.let { it != declared } == true
                    ) {
                        1
                    } else {
                        0
                    }
                },
            )
            val retry = checkNotNull(alice.sessionSetWith(bob))
            val standing = checkNotNull(retry.set.declared)
            val retryInit = checkNotNull(retry.keys[standing]?.initEphPub)
            assertFalse("the retry's init is new", retryInit.contentEquals(init))
            assertTrue(
                "the retry's declaration never reached the anchor",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    spool.framesFrom(alice, row).count { isFlaggedReset(it) && initOf(it)?.contentEquals(retryInit) == true }
                },
            )
            // Each declaration rides the anchor as one frame of its own: the restore's, the retry's and any other, never a
            // second frame of one.
            val flagged = spool.framesFrom(alice, row).filter(::isFlaggedReset).drop(flaggedBefore)
            for (eph in flagged.mapNotNull { initOf(it)?.toList() }.distinct() + listOf(init.toList(), retryInit.toList())) {
                val ids = flagged.filter { initOf(it)?.toList() == eph }.map { it.id }.distinct()
                assertEquals("one frame per declaration: ${flagged.map(::describeFrame)}", 1, ids.size)
            }

            // lab-lint: allow clock-jump-over-48h — the three-day outage is the subject, as in the §7 case above
            lab.clock.advance(THREE_DAYS_MS - THIRTY_HOURS_MS - TWENTY_HOURS_MS)
            // The spool's own 48 h TTL, which this one does not keep: what the restore pushed is gone, the retry's is not.
            restoreEra.forEach { (scope, blob) -> spool.expire(scope, blob) }
            // The heal basket on the new calendar, as a phone's 15 min one: it republishes the profile the restore's copies
            // carried, which the spool's 48 h took with them.
            alice.heal()
            // The declaration standing now: the retry, or one a later loss of §6's minted since (an old frame of Bob's the
            // restored phone can't open counts as one). The anchor holds whichever it is.
            val current = checkNotNull(alice.sessionSetWith(bob))
            val currentId = checkNotNull(current.set.declared)
            val currentInit = checkNotNull(current.keys[currentId]?.initEphPub)
            assertTrue(
                "the current declaration $currentId never reached the anchor (the retry was $standing)",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    spool.framesFrom(alice, row).count { isFlaggedReset(it) && initOf(it)?.contentEquals(currentInit) == true }
                },
            )

            lab.rejoinRelay(bob)
            assertTrue(
                "bob never added the current declaration: alice's set ${alice.sessionSetWith(bob)?.set}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    if (bob.holds(alice, currentId)) 1 else 0
                },
            )
            assertTrue(bob.sendDm(alice, "welcome back"))
            assertTrue(alice.sendDm(bob, "back on the relay"))
            lab.assertConverged(
                listOf(alice, bob),
                atLeast = 4,
                timeoutMs = MeshLab.SPOOL_AWAIT_MS,
                conversation = dmThreadOf(alice, bob),
            )
        }

    /**
     * Alice and a post-quantum peer per name: each pair in turn meets on the radio, pins the other's keys and trades a DM,
     * then every pair parts and holds its DM scope on [spool].
     */
    private suspend fun aliceWithPeersOnTheRelay(
        spool: FakeSpool,
        vararg names: String,
    ): Pair<LabNode, List<LabNode>> {
        val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
        val others = names.map { name -> lab.pqNode(name, spool).apply { setDisplayName(name) } }
        // Each has its keys published before it meets anyone, as `PqKeysLabTest`'s do: a record that lands after the links
        // waits on a flood that chaos may drop.
        (others + alice).forEach { lab.awaitPublished(it) }
        // One peer at a time, each met, befriended and pinned both ways before the next link comes up: the scenario is
        // about the restore's anchors, not about how Alice's first meetings interleave.
        for (peer in others) {
            lab.link(alice, peer)
            lab.awaitAcquainted(alice, peer)
            lab.befriend(alice, peer)
            // Alice's one flood went at her first link-up, so a later peer asks her for her keys: a pass sees the want, the
            // ask's grace passes, and the next pass asks (`PqKeysLabTest` meets the ask the same way).
            peer.reoffer()
            // lab-lint: allow clock-jump-over-48h — a minute per peer; with the capped case's 25 h the total stays under 48 h
            lab.clock.advance(PqAskPlanner.GRACE_MS + PQ_SLACK_MS)
            peer.reoffer()
            lab.awaitPinned(peer, alice, checkNotNull(alice.publishedPqKeys()).version, timeoutMs = MeshLab.SPOOL_AWAIT_MS)
            lab.awaitPinned(alice, peer, checkNotNull(peer.publishedPqKeys()).version, timeoutMs = MeshLab.SPOOL_AWAIT_MS)
            assertTrue(alice.sendDm(peer, "hello ${peer.name}"))
            assertTrue(peer.sendDm(alice, "hi alice"))
            lab.assertConverged(listOf(alice, peer), atLeast = 2, conversation = dmThreadOf(alice, peer))
        }
        for (peer in others) lab.unlink(alice, peer)
        for (peer in others) {
            lab.awaitDmScope(alice, peer)
            lab.awaitDmScope(peer, alice)
        }
        return alice to others
    }

    /**
     * The session-set contract §11, revisions 152 and 153, on a capped relay: Alice holds three set peers and a group, the
     * relay's `sub` records carry one scope more than she has peers, and she restores while all three are off the relay. A
     * day on (past an epoch's 24 h, so her next seal opens a new epoch, its chain's first) she writes each two DMs under the
     * declaration still standing. Each restore anchor heads its peer's unit (revision 152), and takes Alice's declaration,
     * never a DM she seals under it (revisions 153 and 154).
     *
     * Oracle: every anchor is on Alice's table and holds her flagged declaration; none of the DMs is in an anchor; back on
     * the relay, each peer adds the declared session; each peer reads the group post and each pair on its thread.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun aRestoreBehindACappedRelayKeepsEveryAnchorWithItsDeclaration() =
        runBlocking {
            val peers = 3
            val spool = FakeSpool(maxScopes = peers + 1)
            val (alice, others) = aliceWithPeersOnTheRelay(spool, "bob", "carol", "dave")
            // The group, founded and written over the relay alone.
            val groupId = alice.createGroup(*others.toTypedArray())
            assertTrue(alice.sendGroup(groupId, "the four of us"))
            // The co-members meet only through the group here, so no pair of them is compared: each reads the post.
            lab.await(others.size, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                others.count { peer -> peer.decrypted(groupId).any { it.second == "the four of us" } }
            }
            // Each anchor at a scope on Alice's table, not one the keeper wrote before the scopes it backs settled.
            others.forEach { awaitListedAnchor(alice, it) }
            val rows = others.associateWith { checkNotNull(alice.anchorFor(it)) }
            val before = rows.mapValues { (_, row) -> spool.framesFrom(alice, row).size }

            others.forEach { lab.leaveRelay(it) }
            alice.restoreFromBackup()
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            for ((peer, row) in rows) {
                val listed = lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (alice.listsScope(hex(row.scopeId))) 1 else 0 }
                if (!listed) fail("${peer.name}'s anchor is not on alice's table: ${anchorDiagnosis(spool, alice, peer, row)}")
                assertTrue(
                    "the declaration to ${peer.name} never reached its anchor",
                    lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                        alice.manager.refreshRelays()
                        spool.framesFrom(alice, row).drop(checkNotNull(before[peer])).count(::isFlaggedReset)
                    },
                )
            }
            val declared = others.associateWith { checkNotNull(alice.sessionSetWith(it)?.set?.declared) }
            // The frames the ratchet recorded as each peer's declaration: all its anchor may take (revision 153). Read again at
            // every step and poll from here: past §6's 6 h floor an undecryptable old frame can mint a later declaration,
            // whose own frame (a ctl 1, or the DM whose seal started it) replaces the recorded id and rides the anchor once
            // (revision 156).
            val recorded = others.associateWith { mutableSetOf<String>() }

            suspend fun noteRecorded() {
                val roots = alice.manager.restoredDmRoots().associateBy { it.peerId }
                for (peer in others) checkNotNull(recorded[peer]) += roots[peer.nodeId]?.anchorFrameIds.orEmpty()
            }
            noteRecorded()
            // A day on: the declaration's epoch has aged, so the first DM under it is its new chain's first (`n = 0`), the
            // second the next. The header tells neither from a declaration; the anchor's ids do.
            lab.clock.advance(AGED_EPOCH_MS)
            alice.heal()
            noteRecorded()
            val dms =
                others.associateWith { peer ->
                    listOf("a day on to ${peer.name}", "and again to ${peer.name}").map { body ->
                        assertTrue(alice.sendDm(peer, body))
                        noteRecorded()
                        alice.messages
                            .observeNewestMessages(alice.dmWith(peer), MeshLab.WINDOW)
                            .first()
                            .single { it.body == body }
                            .id
                    }
                }

            others.forEach { lab.rejoinRelay(it) }
            for (peer in others) {
                assertTrue(
                    "${peer.name} never added alice's declared session",
                    lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                        alice.manager.refreshRelays()
                        peer.manager.refreshRelays()
                        noteRecorded()
                        if (peer.holds(alice, checkNotNull(declared[peer]))) 1 else 0
                    },
                )
            }
            noteRecorded()
            // Revision 153: the DMs Alice sealed under the standing declaration (the same flagged init, at any place in a chain)
            // stay out of every anchor, by now judged by many a round. The declaration itself is in each (asserted above). A DM
            // whose seal started a later declaration is that declaration's frame, recorded as such, and rides the anchor.
            val written = dms.values.flatten().toSet()
            for ((peer, row) in rows) {
                assertAnchorTookOnlyDeclarations(spool, alice, peer, row, checkNotNull(before[peer]), checkNotNull(recorded[peer]), written)
            }
            // Alice's custody holds every thread of hers and the group's, which no one peer holds: only threads are compared.
            for (peer in others) {
                lab.assertConverged(
                    listOf(alice, peer),
                    atLeast = 4,
                    timeoutMs = MeshLab.SPOOL_AWAIT_MS,
                    custody = false,
                    conversation = dmThreadOf(alice, peer),
                )
            }
            // The co-members meet only through the group here, so no pair of them is compared: each reads the post.
            lab.await(others.size, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                others.count { peer -> peer.decrypted(groupId).any { it.second == "the four of us" } }
            }
        }

    /**
     * Revisions 153, 154 and 156 for one anchor [row] of [peer]'s: since the restore ([before] frames in), every flagged frame
     * of [alice]'s there is a declaration the ratchet recorded ([ids]), each rides it as one frame of its own, and no DM she
     * [wrote] is there unless its seal started a declaration (then its id is recorded).
     */
    @Suppress("LongParameterList") // the anchor, its peer, and the three sets it is judged against
    private fun assertAnchorTookOnlyDeclarations(
        spool: FakeSpool,
        alice: LabNode,
        peer: LabNode,
        row: DmScopeAnchorEntity,
        before: Int,
        ids: Set<String>,
        wrote: Set<String>,
    ) {
        val inAnchor = spool.framesFrom(alice, row).filter { it.id in wrote && it.id !in ids }
        assertTrue("${peer.name}'s anchor carried alice's DMs: ${inAnchor.map(::describeFrame)}", inAnchor.isEmpty())
        val flagged = spool.framesFrom(alice, row).drop(before).filter(::isFlaggedReset)
        val stray = flagged.filter { it.id !in ids }
        assertTrue(
            "${peer.name}'s anchor took a flagged frame no declaration recorded ($ids): ${stray.map(::describeFrame)}",
            stray.isEmpty(),
        )
        for (eph in flagged.mapNotNull { initOf(it)?.toList() }.distinct()) {
            val one = flagged.filter { initOf(it)?.toList() == eph }.map { it.id }.distinct()
            assertEquals("one frame per declaration in ${peer.name}'s anchor: ${flagged.map(::describeFrame)}", 1, one.size)
        }
    }

    /**
     * The negative control: thirty days with no answer and the anchor's window is over. The scope leaves Alice's table and
     * the heal basket re-sends nothing. Its subject is what the restored side stops doing, with Bob still away, so there is
     * no pair to converge.
     *
     * lab-lint: allow missing-oracle — the window's end is the subject; Bob never comes back, so no pair converges
     */
    @Test
    fun anAnchorUnansweredForItsWholeWindowLeavesTheTableAndIsNoLongerReSent() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            val anchor = awaitAnchor(alice, bob)
            lab.leaveRelay(bob)
            alice.restoreFromBackup()
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            assertTrue(
                "the anchor never joined alice's table",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (alice.listsScope(anchor)) 1 else 0 },
            )

            // lab-lint: allow clock-jump-over-48h — the window's end is the subject; Bob never answers
            lab.clock.advance(DmScopeAnchors.ARM_WINDOW_MS + 1)
            val sentBefore = checkNotNull(alice.session(bob)).lastResetSentAt
            alice.heal() // waits out a basket under way at the jump, so its own runs on the new calendar
            assertEquals("no re-send past the window", sentBefore, alice.session(bob)?.lastResetSentAt)
            assertTrue(
                "the anchor stayed on alice's table past its window",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    // The window's end is the calendar's, which only the 60 s poll would notice: ask for a derivation now.
                    alice.manager.refreshRelays()
                    if (alice.listsScope(anchor)) 0 else 1
                },
            )
            assertNotNull("still unanswered", alice.session(bob)?.takeIf { !it.confirmed })
        }

    /**
     * The window case's guard against a step under a running heal basket: the basket's one reading
     * (`restoreResendCause`'s `now`) is taken before the clock steps past the anchor's 30 days, and everything else reads
     * after it. Judged at that reading the restore's reset is fresh, so nothing is owed; judged at the stepped clock the
     * window is over, so nothing is owed either. The copy is 20 h old on the stepped clock
     * ([DmScopeAnchors.RESEND_FLOOR_MS]), which is what a due time read off the clock instead of the reading would
     * have sent past the window. The positive control: a reading inside the window once the copy is 20 h old owes the
     * marker, so the nulls are the window's and the floor's, not a missing anchor or a held reset. Direct calls, so no
     * race decides it; the positive control and the reading judged after the step are what fail if the due time is read
     * off the clock again. Then, end to end, a heal basket on the stepped clock re-sends nothing past the window: a check
     * of the window itself, not of the one reading, since a basket wholly on the stepped clock reads the same value at
     * both places. That is counted by the re-send's own line, not the session's `lastResetSentAt`: the set's 48 h
     * standing retry mints an owed declaration on the stepped clock and moves that stamp too, with no window to keep.
     *
     * lab-lint: allow missing-oracle — the window's end is the subject; Bob never answers, so no pair converges
     */
    @Test
    fun aHealBasketUnderWayWhenTheClockStepsPastTheWindowOwesNothing() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            val anchor = awaitAnchor(alice, bob)
            lab.leaveRelay(bob)
            alice.restoreFromBackup()
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            assertTrue(
                "the anchor never joined alice's table",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (alice.listsScope(anchor)) 1 else 0 },
            )
            lab.await(1) { if ((alice.session(bob)?.lastResetSentAt ?: 0L) > 0L) 1 else 0 }
            val sentBefore = checkNotNull(alice.session(bob)).lastResetSentAt
            val reading = lab.clock.now()
            assertEquals(
                "the positive control: a reading inside the window, the copy 20 h old",
                RatchetSessions.ResetCause.RESEND_OWN,
                alice.manager.restoreResendCause(bob.nodeId, sentBefore + DmScopeAnchors.RESEND_FLOOR_MS),
            )
            assertNull("owed at the reading before the step", alice.manager.restoreResendCause(bob.nodeId, reading))

            // lab-lint: allow clock-jump-over-48h — the window's end is the subject; Bob never answers
            lab.clock.advance(DmScopeAnchors.ARM_WINDOW_MS + 1)
            assertTrue(
                "the copy is not due on the stepped clock, so the case guards nothing",
                lab.clock.now() - sentBefore >= DmScopeAnchors.RESEND_FLOOR_MS,
            )
            assertNull("owed at the reading before the step, judged after it", alice.manager.restoreResendCause(bob.nodeId, reading))
            assertNull("owed at the stepped clock", alice.manager.restoreResendCause(bob.nodeId, lab.clock.now()))
            val reSentBefore = restoreReSendsTo(bob)
            alice.heal() // waits out a basket under way at the step, so its own runs on the stepped clock
            assertEquals("a re-send past the window", reSentBefore, restoreReSendsTo(bob))
        }

    /**
     * The prekey trigger's guard against a clock step, as the heal basket's above: Bob's pinned prekey moves past the
     * restore reset's retention ([RatchetSessions.PEER_PREKEYS_KEPT] ids), so a re-root is owed, and the reset's init
     * (`establishedAt`) is inside [RatchetSessions.RESTORE_REROOT_FLOOR_MS] at the reading. Judged at that reading the
     * re-root is floored; judged at a clock stepped past the anchor's 30 days, nothing is owed. A floor read off the
     * stepped clock instead of the reading would have let the re-root go past the window. Direct calls, so no race decides
     * it, and no restore reset is re-sent: counted by the re-send's own line, since the set's 48 h standing retry moves
     * `lastResetSentAt` on the stepped clock with an owed declaration of its own.
     *
     * The pin is forged in Alice's `peers` row, so the restore's backfill must not undo it: a copy of Bob's profile it
     * re-pulls is not stale for the prekey at an equal `prekeyProfileAt`, and wrote the old `prekeyId` back under chaos
     * seeds 1007, 1008 and 1018 (the call then answered `NOT_OWED`). So the case forges `prekeyProfileAt` past any
     * version Bob mints in the case beside the id, in one write. The profile's own read and write share a transaction, so
     * a copy handled before the forge is overwritten by it and every copy after it is stale for the prekey: no wait for
     * the backfill is needed, and none is made (Bob's `profilePublishedAt` runs ahead of every profile Alice holds here).
     *
     * lab-lint: allow missing-oracle — the window's end is the subject; Bob never answers, so no pair converges
     */
    @Test
    fun aPrekeyReRootJudgedBeforeAClockStepPastTheWindowStaysFloored() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            val anchor = awaitAnchor(alice, bob)
            lab.leaveRelay(bob)
            alice.restoreFromBackup()
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            assertTrue(
                "the anchor never joined alice's table",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (alice.listsScope(anchor)) 1 else 0 },
            )
            lab.await(1) { if ((alice.session(bob)?.lastResetSentAt ?: 0L) > 0L) 1 else 0 }
            val forgedAt = lab.clock.now() + 2 * DmScopeAnchors.ARM_WINDOW_MS
            alice.db.withWriteTransaction {
                executeSQL(
                    "UPDATE peers SET prekeyId = prekeyId + ${RatchetSessions.PEER_PREKEYS_KEPT}, prekeyProfileAt = $forgedAt " +
                        "WHERE nodeId = '${bob.nodeId}'",
                )
            }
            val reading = lab.clock.now()
            val reSentBefore = restoreReSendsTo(bob)
            val before = alice.manager.restoreReRootFor(bob.nodeId, reading)
            assertEquals(
                "the re-root at the reading before the step: ${pinAndInit(alice, bob)}",
                RatchetSessions.RestoreReRoot.FLOORED,
                before,
            )

            // lab-lint: allow clock-jump-over-48h — the window's end is the subject; Bob never answers
            lab.clock.advance(DmScopeAnchors.ARM_WINDOW_MS + 1)
            val judged = alice.manager.restoreReRootFor(bob.nodeId, reading)
            assertEquals(
                "the re-root at the reading before the step, judged after it: ${pinAndInit(alice, bob)}",
                RatchetSessions.RestoreReRoot.FLOORED,
                judged,
            )
            assertNull("owed at the stepped clock", alice.manager.restoreReRootFor(bob.nodeId, lab.clock.now()))
            assertEquals("a restore reset re-sent past the window", reSentBefore, restoreReSendsTo(bob))
        }

    /**
     * Oracle (a restore declaration minted after the restore's table cue): as the set peer's three-day case, with Bob's
     * `pqkeys` frame withheld from the restored file (his pin stays), so at `finishRestore` this phone isn't ready toward
     * him: his reset is held for his keys, nothing is declared, and the restore's one table cue (after
     * `restorePending` clears) derives the anchor with no declaration of ours to carry. Then Bob's `pqkeys` frame arrives
     * (the frame Alice held before, through her router): its pin sends the held reset (`sendTakenRestoreReset`), whose seal
     * enters Bob into the set and mints the owed declaration, the cue long past. Pinned: the hold, the anchor listed, the
     * pin and the mint. Oracle: the declaration's frame is in the anchor well inside one 60 s table poll
     * ([REACH_BELOW_POLL_MS]), so it took a derivation cued by the mint, not the poll; the anchor's frame ids in the adopted
     * table, at the mint and at the end, show which.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun aRestoreDeclarationMintedAfterTheRestoresTableCueStillReachesTheAnchor() =
        runBlocking {
            val spool = FakeSpool()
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
            assertTrue("in the set", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)
            lab.unlink(alice, bob)
            lab.awaitDmScope(alice, bob)
            lab.awaitDmScope(bob, alice)
            assertTrue("alice's keeper wrote no anchor for bob", lab.tryAwait(1) { if (alice.anchorFor(bob) != null) 1 else 0 })
            val row = checkNotNull(alice.anchorFor(bob))
            val flaggedBefore = spool.framesFrom(alice, row).count(::isFlaggedReset)
            val keys = checkNotNull(alice.pqKeysOf(bob.nodeId)) { "alice holds no pqkeys of bob's" }
            val pqFrame = WireEnvelope(relay = true, sig = keys.sig, signed = keys.signed)
            val pqEnv = checkNotNull(WireCodec.decodeEnvelope(keys.signed)) { "bob's pqkeys frame doesn't decode" }

            lab.leaveRelay(bob)
            withdrawPqKeys(spool, row, bob)
            // The restored file without Bob's `pqkeys` frame (his pin stays): not ready toward him at `finishRestore`.
            val bootAt = System.nanoTime()
            alice.restoreFromBackup(inFile = { db.peerPqDao().deleteKeys(listOf(bob.nodeId)) })
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            // The hold: `finishRestore` held Bob's reset for his keys, and nothing is declared. A record may already stand: Bob's
            // earlier frames re-pulled from the relay can enter him (FSR §7's count at entry, revision 77); the held reset's
            // seal enters him otherwise, at the pin below.
            val waits = "session reset to ${bob.nodeId} waits for its post-quantum keys"
            assertTrue("finishRestore never held bob's reset for his keys", ShadowLog.getLogs().any { it.msg == waits })
            val beforePin = alice.sessionSetWith(bob)
            if (beforePin?.set?.declared != null) {
                fail(
                    "alice declared before bob's keys came back: ${beforePin.set.declared}; alice holds bob's pqkeys " +
                        "${alice.pqKeysOf(bob.nodeId)}, bob's pqkeys frames in the anchor ${spool.pqKeysIn(row, bob)}",
                )
            }
            // The cue: the restore's derivation lists the anchor, with nothing of ours to carry yet.
            val listed = lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (alice.listsScope(hex(row.scopeId))) 1 else 0 }
            if (!listed) fail("the restore's derivation never listed the anchor: ${anchorDiagnosis(spool, alice, bob, row)}")
            // The pin: Bob's `pqkeys` frame reaches Alice's router, and its pin sends the held reset, which enters and mints.
            val router = ROUTER.get(alice.manager) as MeshRouter
            val moves = ViewMoves.of(alice, bob)
            router.handleInbound(pqFrame, pqEnv, bob.nodeId)
            val minted =
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    if (alice.sessionSetWith(bob)?.set?.declared != null) 1 else 0
                }
            val mintedAt = System.nanoTime()
            val idsAtMint = anchorTableIds(alice, row)
            if (!minted) fail("bob's pin never minted the held declaration: ${anchorDiagnosis(spool, alice, bob, row)}")
            assertBeforeTheBootPoll(bootAt, mintedAt)
            val reached =
                lab.tryAwait(1, timeoutMs = REACH_BELOW_POLL_MS) {
                    spool.framesFrom(alice, row).count(::isFlaggedReset) - flaggedBefore
                }
            val tookMs = (System.nanoTime() - mintedAt) / NANOS_PER_MS
            val idsNow = anchorTableIds(alice, row)
            val moved = moves.stop()
            val frame = (anchorRatchetField.get(alice) as RatchetSessions).ownPendingDeclarations().firstOrNull { it.peerId == bob.nodeId }
            println(
                "Late restore declaration: a record before the pin ${beforePin != null}; frame ${frame?.frameId}; in the anchor " +
                    "$reached after ${tookMs}ms; view moves $moved; the anchor's frame " +
                    "ids in the adopted table at the mint $idsAtMint, now $idsNow",
            )
            if (!reached) {
                fail(
                    "the late restore declaration wasn't in the anchor within ${REACH_BELOW_POLL_MS}ms of its mint (frame " +
                        "${frame?.frameId}, table ids at the mint $idsAtMint, now $idsNow): ${anchorDiagnosis(spool, alice, bob, row)}",
                )
            }
        }

    /**
     * Oracle (a restore declaration that is the only new thing at Alice): as the late-mint case, and before Bob's `pqkeys`
     * come back Alice writes him a DM. Its seal enters Bob into the set (an entry at a seal: his ML-DSA pin is held), with
     * the restore's state loss owed and nothing minted, since Alice isn't ready toward him. So a set record stands before
     * the declaration, and the mint at Bob's pin (`afterPqPin` → `sendTakenRestoreReset`) adds only the declared session.
     * Pinned: the hold, the anchor listed, the record standing with the loss owed, the pin and the mint. Oracle: the
     * declaration's frame is in the anchor within [REACH_BELOW_POLL_MS] of the mint, well inside one 60 s table poll; the
     * anchor's frame ids in the adopted table, at the mint and at the end, show the derivation that carried it.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun aRestoreDeclarationMintedBesideAStandingRecordStillReachesTheAnchor() =
        runBlocking {
            val spool = FakeSpool()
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
            assertTrue("alice's keeper wrote no anchor for bob", lab.tryAwait(1) { if (alice.anchorFor(bob) != null) 1 else 0 })
            val row = checkNotNull(alice.anchorFor(bob))
            val flaggedBefore = spool.framesFrom(alice, row).count(::isFlaggedReset)
            val keys = checkNotNull(alice.pqKeysOf(bob.nodeId)) { "alice holds no pqkeys of bob's" }
            val pqFrame = WireEnvelope(relay = true, sig = keys.sig, signed = keys.signed)
            val pqEnv = checkNotNull(WireCodec.decodeEnvelope(keys.signed)) { "bob's pqkeys frame doesn't decode" }

            lab.leaveRelay(bob)
            withdrawPqKeys(spool, row, bob)
            val bootAt = System.nanoTime()
            alice.restoreFromBackup(inFile = { db.peerPqDao().deleteKeys(listOf(bob.nodeId)) })
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            val waits = "session reset to ${bob.nodeId} waits for its post-quantum keys"
            assertTrue("finishRestore never held bob's reset for his keys", ShadowLog.getLogs().any { it.msg == waits })
            val listed = lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (alice.listsScope(hex(row.scopeId))) 1 else 0 }
            if (!listed) fail("the restore's derivation never listed the anchor: ${anchorDiagnosis(spool, alice, bob, row)}")
            // The record: Alice writes, and the seal enters Bob with the restore's loss owed and nothing declared.
            val recordBeforeDm = alice.sessionSetWith(bob) != null
            assertTrue("alice's DM after the restore was refused", alice.sendDm(bob, "after the restore"))
            val standing =
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    val set = alice.sessionSetWith(bob)?.set
                    if (set != null && set.owesStateLoss && set.declared == null) 1 else 0
                }
            if (!standing) fail("alice's DM never entered bob with the loss owed: ${anchorDiagnosis(spool, alice, bob, row)}")
            val idsWithRecord = anchorTableIds(alice, row)
            // The pin: Bob's `pqkeys` frame reaches Alice's router, and its pin sends the held reset, which mints.
            val router = ROUTER.get(alice.manager) as MeshRouter
            val moves = ViewMoves.of(alice, bob)
            router.handleInbound(pqFrame, pqEnv, bob.nodeId)
            val minted =
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    if (alice.sessionSetWith(bob)?.set?.declared != null) 1 else 0
                }
            val mintedAt = System.nanoTime()
            val idsAtMint = anchorTableIds(alice, row)
            if (!minted) fail("bob's pin never minted the owed declaration: ${anchorDiagnosis(spool, alice, bob, row)}")
            assertBeforeTheBootPoll(bootAt, mintedAt)
            val reached =
                lab.tryAwait(1, timeoutMs = REACH_BELOW_POLL_MS) {
                    spool.framesFrom(alice, row).count(::isFlaggedReset) - flaggedBefore
                }
            val tookMs = (System.nanoTime() - mintedAt) / NANOS_PER_MS
            val idsNow = anchorTableIds(alice, row)
            val moved = moves.stop()
            val frame = (anchorRatchetField.get(alice) as RatchetSessions).ownPendingDeclarations().firstOrNull { it.peerId == bob.nodeId }
            println(
                "Standing record: a record before the DM $recordBeforeDm; frame ${frame?.frameId}; in the anchor $reached after " +
                    "${tookMs}ms; view moves $moved; the anchor's frame ids in the " +
                    "adopted table with the record $idsWithRecord, at the mint $idsAtMint, now $idsNow",
            )
            if (!reached) {
                fail(
                    "the declaration beside a standing record wasn't in the anchor within ${REACH_BELOW_POLL_MS}ms of its mint " +
                        "(frame ${frame?.frameId}, table ids at the mint $idsAtMint, now $idsNow): " +
                        anchorDiagnosis(spool, alice, bob, row),
                )
            }
        }

    /**
     * Oracle (a restore's held reset across a restart, the peer with no armed anchor; the session-set contract §6, a restore
     * declares a loss): Bob's `pqkeys` frame is withheld from Alice's restored file, and so is her anchor row for him (a
     * backup taken before the keeper wrote one), so nothing but the restore's own hold for his keys can send his reset.
     * Alice restarts between the restore and Bob's keys: the hold, in memory, is gone with the process, and the start
     * rebuilds it from the restore's mark. Then Bob's `pqkeys` frame reaches Alice, its pin sends the held reset, and the
     * declaration is minted; linked again, Bob adds the declared session.
     */
    @Test
    fun aRestoreResetHeldForKeysOutlivesARestartWithNoAnchor() = runBlocking { heldAcrossARestart(anchored = false) }

    /** As the case above with Alice's anchor row for Bob carried as ever: his pin's re-root sends it too. A guard. */
    @Test
    fun aRestoreResetHeldForKeysOutlivesARestartBesideAnArmedAnchor() = runBlocking { heldAcrossARestart(anchored = true) }

    /** [aRestoreResetHeldForKeysOutlivesARestartWithNoAnchor] with or without the anchor row in the restored file. */
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    private suspend fun heldAcrossARestart(anchored: Boolean) {
        val spool = FakeSpool()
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
        assertTrue("alice's keeper wrote no anchor for bob", lab.tryAwait(1) { if (alice.anchorFor(bob) != null) 1 else 0 })
        val row = checkNotNull(alice.anchorFor(bob))
        val keys = checkNotNull(alice.pqKeysOf(bob.nodeId)) { "alice holds no pqkeys of bob's" }
        val pqFrame = WireEnvelope(relay = true, sig = keys.sig, signed = keys.signed)
        val pqEnv = checkNotNull(WireCodec.decodeEnvelope(keys.signed)) { "bob's pqkeys frame doesn't decode" }
        val bobsBefore =
            bob
                .sessionSetWith(alice)
                ?.set
                ?.sessions
                .orEmpty()
                .map { it.id }
                .toSet()

        lab.leaveRelay(bob)
        withdrawPqKeys(spool, row, bob)
        alice.restoreFromBackup(
            inFile = {
                db.peerPqDao().deleteKeys(listOf(bob.nodeId))
                if (!anchored) db.dmScopeAnchorDao().delete(bob.nodeId)
            },
        )
        lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
        val waits = "session reset to ${bob.nodeId} waits for its post-quantum keys"
        assertTrue("finishRestore never held bob's reset for his keys", ShadowLog.getLogs().any { it.msg == waits })
        assertEquals("alice's anchor for bob is armed", anchored, alice.anchorFor(bob)?.let { it.armedUntil > alice.now() } == true)
        // The restart: the in-memory hold goes with the process.
        alice.restart()
        assertNull("alice declared before bob's keys came back", alice.sessionSetWith(bob)?.set?.declared)
        // The pin: Bob's `pqkeys` frame reaches Alice's router.
        val router = ROUTER.get(alice.manager) as MeshRouter
        router.handleInbound(pqFrame, pqEnv, bob.nodeId)
        val minted =
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                if (alice.sessionSetWith(bob)?.set?.declared != null) 1 else 0
            }
        if (!minted) {
            val lines = ShadowLog.getLogs().map { it.msg }.filter { bob.nodeId in it && ("reset" in it || "declar" in it) }
            fail(
                "bob's pin after the restart never minted the restore's declaration: alice's set ${alice.sessionSetWith(bob)?.set}; " +
                    "log ${lines.takeLast(DIAG_LINES)}",
            )
        }
        val declared = checkNotNull(alice.sessionSetWith(bob)?.set?.declared)
        // It reaches Bob: linked again, he adds the declared session.
        lab.link(alice, bob)
        val added =
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                if (bob
                        .sessionSetWith(alice)
                        ?.set
                        ?.sessions
                        .orEmpty()
                        .any { it.id == declared }
                ) {
                    1
                } else {
                    0
                }
            }
        if (!added) fail("bob never added alice's declared session $declared: bob's set ${bob.sessionSetWith(alice)?.set}")
        assertSentOnce(alice, bob, bobsBefore)
    }

    /**
     * Nothing sent twice toward [bob] after a restart: exactly one declaration of [alice]'s reached him (the flagged
     * sessions he added from her since the restore, beside [bobsBefore]), at most one reset was sealed to him, and no
     * restore re-root was refused since the restart.
     */
    private suspend fun assertSentOnce(
        alice: LabNode,
        bob: LabNode,
        bobsBefore: Set<SessionId>,
    ) {
        // Exactly one declaration, whichever frame carried it: the flagged sessions Bob added from Alice since the restore.
        val declarations =
            bob
                .sessionSetWith(alice)
                ?.set
                ?.sessions
                .orEmpty()
                .filter { it.flagged && !it.ours && it.id !in bobsBefore }
        assertEquals("declarations bob added from alice since the restore: $declarations", 1, declarations.size)
        // Nothing sent twice: at most one reset sealed to Bob since the restore (the held one or the pin's re-root, never both), and
        // no restore re-root refused since the restart (the counters start again at each boot).
        assertTrue("more than one reset sealed to bob since the restore: ${resetsSealedTo(bob)}", resetsSealedTo(bob) <= 1)
        assertEquals("restore re-roots refused since the restart", 0L, alice.drops(DropReason.RESTORE_RESET_REFUSED))
    }

    /**
     * Oracle (a restore declaration minted beside a record that already exports a root): as the late-mint case, with Bob on
     * the relay and his pushes held there (a lab control), so his `pqkeys` stay off it. After the restore, while Alice
     * isn't ready toward him, Bob makes his own declaration toward her: only that frame is let through, into the anchor's
     * scope. Alice pulls it and enters Bob with his flagged session, so her record exports his root before her own
     * declaration. Then Bob's `pqkeys` reach her and her declaration is minted beside his session. The mint still reports
     * a ROOTS move, which re-derives the table: a minted session joins the exported ones (`ScopeView.sameRoots` compares
     * every exported session), so a declaration's mint is never a move of the anchor alone. Pinned: the hold, the crossing
     * entered (his session held at Alice), the pin and the mint, and the moves reported. Oracle: the declaration's frame
     * is in the anchor within [REACH_BELOW_POLL_MS] of the mint.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun aRestoreDeclarationBesideTheContactsCrossingDeclarationStillReachesTheAnchor() =
        runBlocking {
            val spool = FakeSpool()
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
            assertTrue("alice's keeper wrote no anchor for bob", lab.tryAwait(1) { if (alice.anchorFor(bob) != null) 1 else 0 })
            val row = checkNotNull(alice.anchorFor(bob))
            val flaggedBefore = spool.framesFrom(alice, row).count(::isFlaggedReset)
            val keys = checkNotNull(alice.pqKeysOf(bob.nodeId)) { "alice holds no pqkeys of bob's" }
            val pqFrame = WireEnvelope(relay = true, sig = keys.sig, signed = keys.signed)
            val pqEnv = checkNotNull(WireCodec.decodeEnvelope(keys.signed)) { "bob's pqkeys frame doesn't decode" }

            // Bob stays on the relay, his pushes held from here on; his `pqkeys` already there are taken out.
            spool.holdPushes(bob.name)
            withdrawPqKeys(spool, row, bob)
            val bootAt = System.nanoTime()
            alice.restoreFromBackup(inFile = { db.peerPqDao().deleteKeys(listOf(bob.nodeId)) })
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            val waits = "session reset to ${bob.nodeId} waits for its post-quantum keys"
            assertTrue("finishRestore never held bob's reset for his keys", ShadowLog.getLogs().any { it.msg == waits })
            // The crossing: Bob's own declaration, the one push of his let into the anchor; Alice enters him on it.
            assertNull("bob's declaration toward alice was declined", bob.resetSession(alice))
            val crossed =
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    releaseFlaggedResets(spool, row, bob)
                    alice.manager.refreshRelays()
                    val set = alice.sessionSetWith(bob)?.set
                    // Owing the restore's state loss means nothing is declared yet (`PeerSessions.owesStateLoss`).
                    if (set?.owesStateLoss == true && set.sessions.any { !it.ours }) 1 else 0
                }
            if (!crossed) fail("bob's declaration never entered him at alice: ${anchorDiagnosis(spool, alice, bob, row)}")
            val idsWithRecord = anchorTableIds(alice, row)
            // The pin: Bob's `pqkeys` reach Alice's router, and its pin sends her held reset, which mints.
            val router = ROUTER.get(alice.manager) as MeshRouter
            val moves = ViewMoves.of(alice, bob)
            router.handleInbound(pqFrame, pqEnv, bob.nodeId)
            val minted =
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    if (alice.sessionSetWith(bob)?.set?.declared != null) 1 else 0
                }
            val mintedAt = System.nanoTime()
            if (!minted) fail("bob's pin never minted alice's declaration: ${anchorDiagnosis(spool, alice, bob, row)}")
            assertBeforeTheBootPoll(bootAt, mintedAt)
            val idsAtMint = anchorTableIds(alice, row)
            val reached =
                lab.tryAwait(1, timeoutMs = REACH_BELOW_POLL_MS) {
                    spool.framesFrom(alice, row).count(::isFlaggedReset) - flaggedBefore
                }
            val tookMs = (System.nanoTime() - mintedAt) / NANOS_PER_MS
            val idsNow = anchorTableIds(alice, row)
            val moved = moves.stop()
            println(
                "Beside a crossing: in the anchor $reached after ${tookMs}ms; view moves $moved; the anchor's frame ids in the adopted " +
                    "table with the record $idsWithRecord, at the mint $idsAtMint, now $idsNow",
            )
            if ("ROOTS" !in moved) fail("the mint reported no ROOTS move ($moved): ${anchorDiagnosis(spool, alice, bob, row)}")
            if (!reached) {
                fail(
                    "the declaration whose arrival moved only the anchor wasn't in it within ${REACH_BELOW_POLL_MS}ms of its mint " +
                        "(table ids at the mint $idsAtMint, now $idsNow): ${anchorDiagnosis(spool, alice, bob, row)}",
                )
            }
        }

    /** Releases [from]'s held pushes that open in [anchor]'s scope as flagged resets: the crossing declaration alone. */
    private fun releaseFlaggedResets(
        spool: FakeSpool,
        anchor: DmScopeAnchorEntity,
        from: LabNode,
    ) {
        val keys = ScopeCrypto.SealKeys(anchor.sealKey, anchor.nonceKey)
        spool.releasePushes(from.name) { scopeHex, data ->
            scopeHex == hex(anchor.scopeId) &&
                runCatching { ScopeCrypto.open(keys, anchor.scopeId, data) }
                    .getOrNull()
                    ?.let { WireCodec.decodeEnvelope(it.signed) }
                    ?.let { it.senderId == from.nodeId && isFlaggedReset(it) } == true
        }
    }

    /**
     * Oracle (a held restore reset past its pin, across a restart, then an accept; §6): Bob only ever wrote to Alice (a
     * message request she never accepted). His `pqkeys` are withheld from her restored file, so `finishRestore` holds his
     * reset; his `pqkeys` then arrive, and the hold stays (`restoreResetMayGo`: neither kept nor a co-member) with Alice
     * now ready toward him. Alice restarts. Then she accepts him: the release sends the held reset, which enters him and
     * mints the restore's declaration.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun aRestoreResetHeldPastItsPinOutlivesARestartAndGoesAtTheAccept() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob", spool).apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            assertTrue(bob.sendDm(alice, "a request"))
            lab.await(1) { alice.count(bob, "a request") }
            assertTrue("bob entered alice's set", lab.tryAwait(1) { if (alice.sessionSetWith(bob) != null) 1 else 0 })
            val bobsBefore = flaggedSessionIds(bob, alice)
            lab.unlink(alice, bob)
            restoreWithKeysWithheld(alice, bob)
            deliverPqKeys(alice, bob)
            assertTrue("alice never pinned bob's pqkeys", lab.tryAwait(1) { if (alice.pqKeysOf(bob.nodeId) != null) 1 else 0 })
            val entered = lab.tryAwait(1, timeoutMs = NOTHING_MORE_MS) { if (alice.sessionSetWith(bob) != null) 1 else 0 }
            assertFalse("the pin sent the reset to a peer neither kept nor a co-member", entered)
            alice.restart()
            // The accept after the restarted manager's first acceptance pass, so it is an accept that pass sees move (the
            // release), not a value already in its first snapshot (the case below covers that order).
            lab.await(1) { if (alice.metrics.keys().acceptancePasses > 0) 1 else 0 }
            alice.accept(bob.nodeId)
            // Well inside the 60 s pass, so the release made it, not the retry entry's round.
            val minted = declaredWithin(alice, bob, ACCEPT_RELEASE_MS)
            if (!minted) fail("the accept after the restart never sent the held reset: ${restartDiagnosis(alice, bob)}")
            // At most one: the accept also releases the ✓✓ held toward Bob (revision 177), whose seal can carry the
            // declaration first; the held reset then declines as already gone.
            assertTrue("more than one reset sealed to bob since the restore: ${resetsSealedTo(bob)}", resetsSealedTo(bob) <= 1)
            convergeAfter(alice, bob, atLeast = 3)
            // Exactly one declaration, whichever frame carried it: the flagged sessions Bob added from Alice since the restore.
            val declarations = flaggedSessionIds(bob, alice) - bobsBefore
            assertEquals("declarations bob added from alice since the restore: $declarations", 1, declarations.size)
        }

    /**
     * Oracle (an accept made while the mesh was stopped releases a held restore reset at the start; §6, an accept is a
     * trigger): as the case above, and Alice accepts Bob while her mesh is down, so the restarted manager's first
     * acceptance snapshot already holds him and no pass sees the accept move. That first snapshot releases the held
     * reset: it enters him and mints the declaration well inside the 60 s pass a retry entry would wait for.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun aRestoreResetHeldPastItsPinGoesAtAStartWhoseFirstSnapshotHoldsTheAccept() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob", spool).apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            assertTrue(bob.sendDm(alice, "a request"))
            lab.await(1) { alice.count(bob, "a request") }
            assertTrue("bob entered alice's set", lab.tryAwait(1) { if (alice.sessionSetWith(bob) != null) 1 else 0 })
            val bobsBefore = flaggedSessionIds(bob, alice)
            lab.unlink(alice, bob)
            restoreWithKeysWithheld(alice, bob)
            deliverPqKeys(alice, bob)
            assertTrue("alice never pinned bob's pqkeys", lab.tryAwait(1) { if (alice.pqKeysOf(bob.nodeId) != null) 1 else 0 })
            val entered = lab.tryAwait(1, timeoutMs = NOTHING_MORE_MS) { if (alice.sessionSetWith(bob) != null) 1 else 0 }
            assertFalse("the pin sent the reset to a peer neither kept nor a co-member", entered)
            // The accept while the mesh is down: the first snapshot after the boot already holds it.
            alice.restart { accept(bob.nodeId) }
            val minted = declaredWithin(alice, bob, ACCEPT_RELEASE_MS)
            if (!minted) fail("the start's first acceptance snapshot never released the held reset: ${restartDiagnosis(alice, bob)}")
            assertTrue("more than one reset sealed to bob since the restore: ${resetsSealedTo(bob)}", resetsSealedTo(bob) <= 1)
            convergeAfter(alice, bob, atLeast = 3)
            val declarations = flaggedSessionIds(bob, alice) - bobsBefore
            assertEquals("declarations bob added from alice since the restore: $declarations", 1, declarations.size)
        }

    /**
     * After a restart: each of [held] has its hold rebuilt with a retry entry, and the restarted manager's first acceptance
     * pass has run, so its start release has had its chance to keep them held too.
     */
    private suspend fun rebuiltAndFirstPassRun(
        alice: LabNode,
        held: List<LabNode>,
    ) {
        for (other in held) {
            assertNotNull("${other.name}'s hold wasn't rebuilt with a retry", alice.manager.restoreResetRetryAt(other.nodeId))
        }
        lab.await(1) { if (alice.metrics.keys().acceptancePasses > 0) 1 else 0 }
    }

    /**
     * Oracle (the start's order holds every init it mints; §7, only age or the cap drops a session): as the accept-while-down
     * case, with Bob linked by radio the moment Alice boots, so whatever the first acceptance snapshot sends him (its intro
     * toward a settled requester, then the released restore reset) reaches him at once and in send order. Every session
     * Bob then holds from Alice must be one Alice still holds: an init she minted after the restore and lost without a
     * declared loss would leave Bob sealing where she can't open.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun theStartsFirstSnapshotKeepsEveryInitItMintsTowardAnAcceptedRequester() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob", spool).apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            assertTrue(bob.sendDm(alice, "a request"))
            lab.await(1) { alice.count(bob, "a request") }
            assertTrue("bob entered alice's set", lab.tryAwait(1) { if (alice.sessionSetWith(bob) != null) 1 else 0 })
            lab.unlink(alice, bob)
            // Read after the cut, which drains inbound, so a frame that crossed before it can't count as new.
            val bobsBefore =
                bob
                    .sessionSetWith(alice)
                    ?.set
                    ?.sessions
                    .orEmpty()
                    .map { it.id }
                    .toSet()
            restoreWithKeysWithheld(alice, bob)
            deliverPqKeys(alice, bob)
            assertTrue("alice never pinned bob's pqkeys", lab.tryAwait(1) { if (alice.pqKeysOf(bob.nodeId) != null) 1 else 0 })
            alice.restart { accept(bob.nodeId) }
            lab.link(alice, bob)
            val minted = declaredWithin(alice, bob, ACCEPT_RELEASE_MS)
            if (!minted) fail("the start's first acceptance snapshot never released the held reset: ${restartDiagnosis(alice, bob)}")
            // Bob adds what reached him; give the frames a moment past the mint.
            val settled = lab.tryAwait(1, timeoutMs = NOTHING_MORE_MS) { if (orphansAt(bob, alice, bobsBefore).isNotEmpty()) 1 else 0 }
            val orphans = orphansAt(bob, alice, bobsBefore)
            if (settled || orphans.isNotEmpty()) {
                fail(
                    "bob holds sessions from alice that she no longer holds: $orphans; alice's set ${alice.sessionSetWith(bob)?.set}; " +
                        "bob's ${bob.sessionSetWith(alice)?.set}",
                )
            }
            convergeAfter(alice, bob, atLeast = 3)
        }

    /** The sessions [holder] added from [author] since [before] that [author] doesn't hold. */
    private suspend fun orphansAt(
        holder: LabNode,
        author: LabNode,
        before: Set<SessionId>,
    ): List<SessionId> {
        // The holder first, then the author: any session the holder holds was minted before the author's read, so a mint
        // landing between the two reads can't read as an orphan.
        val held =
            holder
                .sessionSetWith(author)
                ?.set
                ?.sessions
                .orEmpty()
        val authors =
            author
                .sessionSetWith(holder)
                ?.set
                ?.sessions
                .orEmpty()
                .map { it.id }
                .toSet()
        return held.filter { !it.ours && it.id !in before && it.id !in authors }.map { it.id }
    }

    /** The ids of the flagged sessions [holder] holds from [peer] (its own, which can start flagged too, left out). */
    private suspend fun flaggedSessionIds(
        holder: LabNode,
        peer: LabNode,
    ) = holder
        .sessionSetWith(peer)
        ?.set
        ?.sessions
        .orEmpty()
        .filter { it.flagged && !it.ours }
        .map { it.id }
        .toSet()

    /**
     * Oracle (a co-member's held restore reset across a restart; §6, ADR 010): Bob is in a group Alice made, and
     * `alice.block(bob)` stands. His `pqkeys` are withheld from her restored file, so `finishRestore` holds his reset.
     * Alice restarts and his `pqkeys` arrive: a blocked peer receives nothing held. The steps are in the test body. A
     * guard of the pre-restart behaviour only, not proof of the rebuilt hold.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun aCoMembersHeldRestoreResetOutlivesARestartAsBefore() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob", spool).apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            alice.createGroup(bob)
            assertTrue("bob entered alice's set", enteredWithin(alice, bob))
            alice.block(bob)
            lab.unlink(alice, bob)
            restoreWithKeysWithheld(alice, bob)
            alice.restart()
            deliverPqKeys(alice, bob)
            val entered = enteredWithin(alice, bob)
            if (!entered) fail("the co-member's held reset never went at its pin: ${restartDiagnosis(alice, bob)}")
            assertNull("a blocked peer receives nothing held: a declaration toward bob", alice.sessionSetWith(bob)?.set?.declared)
            assertEquals("a blocked peer receives nothing held: a reset sealed to bob", 0, resetsSealedTo(bob))
            alice.unblock(bob)
            val minted = declaredWithin(alice, bob)
            if (!minted) fail("the restore's declaration never minted: ${restartDiagnosis(alice, bob)}")
            convergeAfter(alice, bob, atLeast = 2)
        }

    /**
     * Oracle (no new recipient across a restart; §6): Alice's wiped set holds Carol (a contact), Bob (a co-member, with
     * `alice.block(bob)` standing), Dave (a message request she never accepted) and Eve (a contact, in no group, with
     * `alice.block(eve)` standing). Every
     * one's `pqkeys` is withheld from her restored file. Dave's and Eve's arrive before the restart, so their holds stay
     * past their pins (`restoreResetMayGo` lets neither go) and the rebuilt holds carry a retry entry; a periodic pass then
     * runs it. No reset is sealed to Dave or Eve, neither is entered (the take never ran) and nothing is declared toward
     * either; none to Bob either (a blocked peer receives nothing held); Carol's goes, and the
     * pair converges.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun aRestartSendsTheRestoresResetsToNoOneTheRestoreWouldNot() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob", spool).apply { setDisplayName("Bob") }
            val carol = lab.pqNode("carol", spool).apply { setDisplayName("Carol") }
            val dave = lab.pqNode("dave", spool).apply { setDisplayName("Dave") }
            val eve = lab.pqNode("eve", spool).apply { setDisplayName("Eve") }
            fourKindsOfWipedPeer(alice, contact = carol, coMember = bob, request = dave, blockedContact = eve)
            restoreWithKeysWithheld(alice, bob, carol, dave, eve)
            // Dave's and Eve's keys before the restart: their holds stay past the pin, ready, so the rebuilt ones get a retry.
            for (other in listOf(dave, eve)) {
                deliverPqKeys(alice, other)
                val pinned = lab.tryAwait(1) { if (alice.pqKeysOf(other.nodeId) != null) 1 else 0 }
                assertTrue("alice never pinned ${other.name}'s pqkeys", pinned)
            }
            for (other in listOf(dave, eve)) {
                val entered = lab.tryAwait(1, timeoutMs = NOTHING_MORE_MS) { if (alice.sessionSetWith(other) != null) 1 else 0 }
                assertFalse("${other.name}'s pin before the restart entered it", entered)
            }
            assertEquals("a reset sealed to the request before the restart", 0, resetsSealedTo(dave))
            assertEquals("a blocked peer receives nothing held: a reset sealed to eve before the restart", 0, resetsSealedTo(eve))
            alice.restart()
            rebuiltAndFirstPassRun(alice, listOf(dave, eve))
            // The periodic pass that runs a rebuilt hold's retry: its gates must keep Dave's and Eve's.
            alice.manager.pqRetryTick()
            for (other in listOf(bob, carol)) deliverPqKeys(alice, other)
            val carolsWent = declaredWithin(alice, carol)
            if (!carolsWent) fail("the contact's restore declaration never went: ${restartDiagnosis(alice, carol)}")
            alice.manager.pqRetryTick()
            for (other in listOf(dave, eve)) {
                assertEquals("a reset sealed to ${other.name} after the restart", 0, resetsSealedTo(other))
                assertNull("${other.name} entered alice's set: the take ran", alice.sessionSetWith(other))
            }
            assertTrue("bob's pin never ran", enteredWithin(alice, bob))
            assertEquals("a blocked peer receives nothing held: a reset sealed to bob", 0, resetsSealedTo(bob))
            assertNull("a blocked peer receives nothing held: a declaration toward bob", alice.sessionSetWith(bob)?.set?.declared)
            assertEquals("restore re-roots refused since the restart", 0L, alice.drops(DropReason.RESTORE_RESET_REFUSED))
            lab.link(alice, carol)
            assertTrue(alice.sendDm(carol, "after the restore"))
            assertTrue(carol.sendDm(alice, "welcome back"))
            lab.assertConverged(
                listOf(alice, carol),
                atLeast = 4,
                timeoutMs = MeshLab.SPOOL_AWAIT_MS,
                conversation = dmThreadOf(alice, carol),
            )
        }

    /**
     * Sets up [alice]'s four kinds of wiped peer for the no-new-recipient case, every one entered in her set and the radio
     * parted: a [contact], a [coMember] and a [blockedContact] (each with `alice.block(...)` standing), and a [request] she
     * never accepted.
     */
    private suspend fun fourKindsOfWipedPeer(
        alice: LabNode,
        contact: LabNode,
        coMember: LabNode,
        request: LabNode,
        blockedContact: LabNode,
    ) {
        val all = listOf(coMember, contact, request, blockedContact)
        for (other in all) {
            lab.link(alice, other)
            lab.awaitAcquainted(alice, other)
        }
        lab.befriend(alice, contact)
        lab.befriend(alice, blockedContact)
        assertTrue(alice.sendDm(blockedContact, "hello"))
        lab.await(1) { blockedContact.count(alice, "hello") }
        assertTrue(alice.sendDm(contact, "hello"))
        assertTrue(contact.sendDm(alice, "hi"))
        lab.await(1) { alice.count(contact, "hi") }
        alice.createGroup(coMember)
        assertTrue(request.sendDm(alice, "a request"))
        lab.await(1) { alice.count(request, "a request") }
        for (other in all) assertTrue("${other.name} entered alice's set", enteredWithin(alice, other))
        alice.block(coMember)
        alice.block(blockedContact)
        for (other in all) lab.unlink(alice, other)
    }

    /** [a] and [b] meet again by radio, write once each, and their DM thread converges with at least [atLeast] chats. */
    private suspend fun convergeAfter(
        a: LabNode,
        b: LabNode,
        atLeast: Int,
    ) {
        lab.link(a, b)
        assertTrue(a.sendDm(b, "after the restart"))
        assertTrue(b.sendDm(a, "welcome back"))
        lab.assertConverged(listOf(a, b), atLeast = atLeast, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(a, b))
    }

    /** Whether [node] holds a set record for [peer] within the relay bound. */
    private suspend fun enteredWithin(
        node: LabNode,
        peer: LabNode,
    ): Boolean = lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (node.sessionSetWith(peer) != null) 1 else 0 }

    /** Whether [node]'s set toward [peer] holds a declaration of its own within the relay bound ([hasDeclared]). */
    private suspend fun declaredWithin(
        node: LabNode,
        peer: LabNode,
        timeoutMs: Long = MeshLab.SPOOL_AWAIT_MS,
    ): Boolean = lab.tryAwait(1, timeoutMs = timeoutMs) { if (hasDeclared(node, peer)) 1 else 0 }

    /**
     * Whether [node] declared a loss toward [peer] since its restore: a declared session standing, or one already confirmed
     * (a flagged session of its own; a restore leaves no set rows, so any such is the restore's or a later declaration).
     */
    private suspend fun hasDeclared(
        node: LabNode,
        peer: LabNode,
    ): Boolean {
        val set = node.sessionSetWith(peer)?.set ?: return false
        return set.declared != null || set.sessions.any { it.ours && it.flagged }
    }

    /**
     * Oracle (a restore's classical reset is not sent again past a restart; §6): Bob carries no `CAP_PQ` in Alice's restored
     * file (his capability bit, his `pqkeys` and his pin left out), so `finishRestore` sends him the classical §7 reset at
     * once, and holds nothing. His profile then shows `CAP_PQ` again at Alice; she restarts before any seal between them,
     * and his `pqkeys` arrive. The restore's reset already went, so the rebuilt hold leaves him out: no reset toward him
     * beyond the count before the restart. Then the pair meets and converges, with at most one declaration of hers at Bob.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun aRestoresClassicalResetToAPeerThatShowsPqLaterIsNotSentAgainAfterARestart() =
        runBlocking {
            val spool = FakeSpool()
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
            val bobsBefore =
                bob
                    .sessionSetWith(alice)
                    ?.set
                    ?.sessions
                    .orEmpty()
                    .map { it.id }
                    .toSet()
            val withoutPq = Protocol.CAP_PQ.inv()
            alice.restoreFromBackup(
                inFile = {
                    db.peerPqDao().deleteKeys(listOf(bob.nodeId))
                    db.peerPqDao().deletePins(listOf(bob.nodeId))
                    db.withWriteTransaction {
                        executeSQL("UPDATE peers SET capabilities = capabilities & $withoutPq WHERE nodeId = '${bob.nodeId}'")
                    }
                },
            )
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            val sent = lab.tryAwait(1) { resetsSealedTo(bob) }
            if (!sent) fail("finishRestore never sent bob the classical reset: ${restartDiagnosis(alice, bob)}")
            assertNull("bob entered alice's set at the classical reset", alice.sessionSetWith(bob))
            val resetsBefore = resetsSealedTo(bob)
            // His profile shows `CAP_PQ` again at Alice; she restarts before any seal between them; his `pqkeys` arrive.
            alice.db.withWriteTransaction {
                executeSQL("UPDATE peers SET capabilities = capabilities | ${Protocol.CAP_PQ} WHERE nodeId = '${bob.nodeId}'")
            }
            alice.restart()
            assertFalse("the rebuild held bob's reset again", bob.nodeId in alice.manager.restoreResetsAwaitingPq)
            deliverPqKeys(alice, bob)
            assertTrue("alice never pinned bob's pqkeys", lab.tryAwait(1) { if (alice.pqKeysOf(bob.nodeId) != null) 1 else 0 })
            alice.manager.pqRetryTick()
            val again = lab.tryAwait(1, timeoutMs = RESEND_QUIET_MS) { if (resetsSealedTo(bob) > resetsBefore) 1 else 0 }
            assertFalse("the restore's reset went to bob again after the restart: ${restartDiagnosis(alice, bob)}", again)
            convergeAfter(alice, bob, atLeast = 4)
            // At most one declaration of Alice's reached Bob since the restore. One can come by Bob's own way: his lock
            // refused her classical init, and the reset he owes her for it enters him at Alice, whose mark then owes it.
            val declarations =
                bob
                    .sessionSetWith(alice)
                    ?.set
                    ?.sessions
                    .orEmpty()
                    .filter { it.flagged && !it.ours && it.id !in bobsBefore }
            assertTrue("more than one declaration of alice's reached bob: $declarations", declarations.size <= 1)
        }

    /** Restores [node] from its backup with [withheld]'s `pqkeys` frames left out of the file, and waits for the finish. */
    private suspend fun restoreWithKeysWithheld(
        node: LabNode,
        vararg withheld: LabNode,
    ) {
        node.restoreFromBackup(inFile = { db.peerPqDao().deleteKeys(withheld.map { it.nodeId }) })
        lab.await(1) { if (node.settings.restorePending.first()) 0 else 1 }
        for (peer in withheld) {
            val waits = "session reset to ${peer.nodeId} waits for its post-quantum keys"
            assertTrue("finishRestore never held ${peer.name}'s reset for its keys", ShadowLog.getLogs().any { it.msg == waits })
        }
    }

    /** [from]'s own published `pqkeys` frame, delivered to [to]'s router with the pair apart. */
    private suspend fun deliverPqKeys(
        to: LabNode,
        from: LabNode,
    ) {
        val published = checkNotNull(from.publishedPqKeys()) { "${from.name} published no pqkeys" }
        val env = checkNotNull(WireCodec.decodeEnvelope(published.signed)) { "${from.name}'s pqkeys frame doesn't decode" }
        val wire = WireEnvelope(relay = true, sig = published.sig, signed = published.signed)
        (ROUTER.get(to.manager) as MeshRouter).handleInbound(wire, env, from.nodeId)
    }

    /** How many resets the log says were sealed to [peer] (`InboundPipeline.sendSessionResetTyped`'s line), by anyone. */
    private fun resetsSealedTo(peer: LabNode): Int =
        ShadowLog.getLogs().count { it.msg.startsWith("requesting ratchet session reset with ${peer.nodeId}") }

    /** [node]'s pin for [peer] and its pending session's init, for a re-root assert's failure. */
    private suspend fun pinAndInit(
        node: LabNode,
        peer: LabNode,
    ): String {
        val row = node.peer(peer)
        val state = (anchorRatchetField.get(node) as RatchetSessions).sessionFor(peer.nodeId)
        return "pin prekeyId=${row?.prekeyId} prekeyProfileAt=${row?.prekeyProfileAt} updatedAt=${row?.updatedAt}, " +
            "pending initPkid=${state?.initPkid} establishedAt=${state?.establishedAt}"
    }

    /**
     * How many times the log says a restore reset was re-sent to [peer]: `MeshManager`'s line for the heal basket's marker
     * or re-root and for the prekey trigger's re-root. The set's owed declarations log their own line, so this counts
     * none of them.
     */
    private fun restoreReSendsTo(peer: LabNode): Int =
        ShadowLog.getLogs().count { it.msg.startsWith("$RESTORE_RESEND_LINE${peer.nodeId} ") }

    /** What places a restart case's failure: [node]'s set toward [peer], and the reset and restore lines naming it. */
    private suspend fun restartDiagnosis(
        node: LabNode,
        peer: LabNode,
    ): String {
        val lines = ShadowLog.getLogs().map { it.msg }.filter { peer.nodeId in it && ("reset" in it || "declar" in it || "restore" in it) }
        return "${node.name}'s set ${node.sessionSetWith(peer)?.set}; pqkeys ${node.pqKeysOf(peer.nodeId)}; " +
            "log ${lines.takeLast(DIAG_LINES)}"
    }

    /**
     * Takes [from]'s own `pqkeys` frames out of [anchor]'s scope at the relay (as the spool's 48 h would), so the frame the
     * case delivers is the only pin: a restored phone lists its armed anchor on its own (revision 156) and pins a
     * `pqkeys` it pulls there, whatever its source. None may remain.
     */
    private fun withdrawPqKeys(
        spool: FakeSpool,
        anchor: DmScopeAnchorEntity,
        from: LabNode,
    ) {
        val blobs = spool.pqKeysBlobsIn(anchor, from)
        println("Pinned restore: ${from.name}'s pqkeys frames in the anchor before the restore ${blobs.size}")
        blobs.forEach { spool.expire(hex(anchor.scopeId), it) }
        assertEquals("${from.name}'s pqkeys frames still in the anchor", 0, spool.pqKeysIn(anchor, from))
    }

    /**
     * The restored node's spool plane polls its table every 60 s from its boot ([bootAt]): the mint must land early enough
     * that no poll falls inside the reach bound, or a missing cue would read as reached.
     */
    private fun assertBeforeTheBootPoll(
        bootAt: Long,
        mintedAt: Long,
    ) {
        val bootToMint = (mintedAt - bootAt) / NANOS_PER_MS
        assertTrue(
            "boot to mint took ${bootToMint}ms: the boot's first 60 s poll could fall inside the reach bound",
            bootToMint + REACH_BELOW_POLL_MS < TABLE_POLL_MS - POLL_MARGIN_MS,
        )
    }

    private companion object {
        /** How many prekey-moving profiles Bob signs, each five ids on (round-1 finding S1). */
        const val PREKEY_PROFILES = 50

        /** Rotations Bob still keeps the prekey from (fewer than `IdentityKeyStore.SPK_KEEP`). */
        const val ROTATIONS_KEPT = 2
        const val THREE_DAYS_MS = 3L * 24 * 60 * 60_000L

        // Past a sending epoch's 24 h age: the next seal opens a new epoch.
        const val AGED_EPOCH_MS = 25L * 60 * 60_000L
        const val THIRTY_HOURS_MS = 30L * 60 * 60_000L
        const val TWENTY_HOURS_MS = 20L * 60 * 60_000L
        const val INIT_HEX_PREFIX = 8
        const val NOTHING_MORE_MS = 5_000L

        // MeshManager's line for a restore reset re-sent (resendRestoreResets, sendPrekeyReset), before the peer's id.
        const val RESTORE_RESEND_LINE = "re-sending the restore reset to "
        const val NANOS_PER_MS = 1_000_000L

        /** The manager's private router, for a frame of Bob's delivered to Alice with the pair apart. */
        val ROUTER: java.lang.reflect.Field = MeshManager::class.java.getDeclaredField("router").apply { isAccessible = true }

        /** The late-mint case's bound on the declaration reaching the anchor: well inside one 60 s table poll. */
        const val REACH_BELOW_POLL_MS = 30_000L

        /** The request cases' bound on the mint after the accept: well inside the 60 s pass a retry entry would wait for. */
        const val ACCEPT_RELEASE_MS = 20_000L

        /** How long the classical case watches for a second restore reset: past the pin's take and the settle wait, with room. */
        const val RESEND_QUIET_MS = 15_000L

        /** How many log lines a restart case's failure prints. */
        const val DIAG_LINES = 12

        /** `ScopeSync`'s `RECONCILE_INTERVAL_MS` (private to its companion): its real-time table poll. */
        const val TABLE_POLL_MS = 60_000L

        /** Slack below the poll for the boot-to-mint check. */
        const val POLL_MARGIN_MS = 5_000L
        const val MALFORMED_PEER_LENGTH = 16

        /** How long before the restore the pair's last reset was: well past `Protocol.MAX_FUTURE_SKEW_MS`. */
        const val STALE_ERA_GAP_MS = 60 * 60_000L
    }
}

/** The lab node's private ratchet facade, for its pending declarations ([anchorDiagnosis]). */
private val anchorRatchetField: java.lang.reflect.Field =
    LabNode::class.java.getDeclaredField("ratchetSessions").apply { isAccessible = true }

/**
 * What places a restore declaration that didn't reach [row], read after the wait: Alice's set (its declared session and
 * its owed declaration), her pending declarations with their frame ids, the anchor row now against [row], whether her
 * custody holds each pending declaration's frame, every flagged frame of hers in each anchor row's scope, her pushes by
 * scope, and the log lines naming the reset to Bob, the declaration and the table derivation.
 */
private suspend fun anchorDiagnosis(
    spool: FakeSpool,
    alice: LabNode,
    bob: LabNode,
    row: DmScopeAnchorEntity,
): String {
    val set = alice.sessionSetWith(bob)?.set
    val ratchet = anchorRatchetField.get(alice) as RatchetSessions
    val pending = ratchet.ownPendingDeclarations().filter { it.peerId == bob.nodeId }
    val rows =
        alice.db
            .dmScopeAnchorDao()
            .all()
            .filter { it.peerId == bob.nodeId }
    val flagged =
        rows.associate { anchor ->
            hex(anchor.scopeId).take(SCOPE_HEX) to
                spool
                    .pushedTo(hex(anchor.scopeId))
                    .mapNotNull { id -> spool.pushedData[id] }
                    .mapNotNull { blob ->
                        runCatching { ScopeCrypto.open(ScopeCrypto.SealKeys(anchor.sealKey, anchor.nonceKey), anchor.scopeId, blob) }
                            .getOrNull()
                            ?.let { WireCodec.decodeEnvelope(it.signed) }
                    }.filter { env ->
                        val r = WireCodec.decodePayload<ChatContent>(env.payload)?.enc?.r
                        env.senderId == alice.nodeId && r?.init != null && r.flags and RatchetHeader.FLAG_RESET != 0
                    }.map { it.id }
        }
    val pushes =
        spool.pushedInto
            .toList()
            .groupingBy { it.first.take(SCOPE_HEX) }
            .eachCount()
    val held = spool.heldPushesOf(alice.name).groupingBy { it.first.take(SCOPE_HEX) }.eachCount()
    val lines =
        ShadowLog.getLogs().map { it.msg }.filter { msg ->
            "no session reset to ${bob.nodeId}" in msg || "declared a loss to ${bob.nodeId}" in msg || "scope table derivation" in msg
        }
    val workers =
        alice.manager.spoolStatus().map { w ->
            "${w.url} connected ${w.connected} lastError ${w.lastError} dialFailures ${w.dialFailures} scopes " +
                w.scopes.map { it.scopeHex.take(SCOPE_HEX) }
        }
    return "alice's set: declared ${set?.declared}, owed ${set?.owedDeclaration}, state lost ${set?.stateLost}; pending " +
        "${pending.map { "frame ${it.frameId}, custodied ${it.frameId?.let { id -> alice.custodied(id) != null }}" }}; anchor " +
        "rows now ${rows.map { "${hex(it.scopeId).take(SCOPE_HEX)} armed ${it.armedUntil}" }} against " +
        "${hex(row.scopeId).take(SCOPE_HEX)}; " +
        "flagged frames of alice's per anchor scope $flagged; alice's pushes by scope $pushes, held $held; log lines $lines; " +
        "alice's anchor for ${bob.name} ${rows.firstOrNull()?.let { "${hex(it.scopeId).take(SCOPE_HEX)} armed ${it.armedUntil}" }}; " +
        "alice's relay workers $workers"
}

/** How many hex characters of a scope id the diagnosis prints. */
private const val SCOPE_HEX = 12

/** The manager's private spool plane and its adopted scope table, for [anchorTableIds]. */
private val scopeSyncField: java.lang.reflect.Field =
    MeshManager::class.java.getDeclaredField("scopeSync").apply { isAccessible = true }
private val scopesField: java.lang.reflect.Field =
    app.getknit.knit.mesh.spool.ScopeSync::class.java.getDeclaredField("scopes").apply { isAccessible = true }

/**
 * The frame ids [anchor]'s scope takes in [node]'s adopted scope table now (`Scope.anchorFrameIds`): what the last
 * derivation gave it. Null when the table holds no such scope.
 */
private fun anchorTableIds(
    node: LabNode,
    anchor: DmScopeAnchorEntity,
): Set<String>? {
    val sync = scopeSyncField.get(node.manager) ?: return null

    @Suppress("UNCHECKED_CAST")
    val scopes = scopesField.get(sync) as List<app.getknit.knit.mesh.spool.Scope>
    return scopes.firstOrNull { it.id.contentEquals(anchor.scopeId) }?.anchorFrameIds
}

/** How many `pqkeys` frames of [from]'s the spool holds live in [anchor]'s scope, opened with the anchor's own keys. */
private fun FakeSpool.pqKeysIn(
    anchor: DmScopeAnchorEntity,
    from: LabNode,
): Int = pqKeysBlobsIn(anchor, from).size

/** The blob ids of [from]'s `pqkeys` frames live in [anchor]'s scope (not aged out). */
private fun FakeSpool.pqKeysBlobsIn(
    anchor: DmScopeAnchorEntity,
    from: LabNode,
): List<String> =
    liveIds(hex(anchor.scopeId)).filter { id ->
        val blob = pushedData[id] ?: return@filter false
        val env =
            runCatching { ScopeCrypto.open(ScopeCrypto.SealKeys(anchor.sealKey, anchor.nonceKey), anchor.scopeId, blob) }
                .getOrNull()
                ?.let { WireCodec.decodeEnvelope(it.signed) }
        env?.senderId == from.nodeId && env.type == FrameType.PQKEYS
    }

/**
 * The scope-view moves [node]'s ratchet reports for [peer] while it runs: ROOTS (`rootChanges`, which re-derives the
 * scope table) and ANCHOR (`anchorMoves`, which only the anchor keeper hears), in order. Subscribed before the step it
 * watches.
 */
private class ViewMoves private constructor(
    private val scope: CoroutineScope,
) {
    private val seen = java.util.Collections.synchronizedList(mutableListOf<String>())

    /** Stops listening; the moves seen, in order. */
    fun stop(): List<String> {
        scope.cancel()
        return synchronized(seen) { seen.toList() }
    }

    companion object {
        fun of(
            node: LabNode,
            peer: LabNode,
        ): ViewMoves {
            val ratchet = anchorRatchetField.get(node) as RatchetSessions
            val moves = ViewMoves(CoroutineScope(SupervisorJob() + Dispatchers.Default))
            val undispatched = CoroutineStart.UNDISPATCHED
            moves.scope.launch(start = undispatched) { ratchet.rootChanges.collect { if (it == peer.nodeId) moves.seen += "ROOTS" } }
            moves.scope.launch(start = undispatched) { ratchet.anchorMoves.collect { if (it == peer.nodeId) moves.seen += "ANCHOR" } }
            return moves
        }
    }
}

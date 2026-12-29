package app.getknit.knit.mesh.lab

import androidx.room3.executeSQL
import androidx.room3.withWriteTransaction
import app.getknit.knit.data.scopeanchor.DmScopeAnchorEntity
import app.getknit.knit.mesh.crypto.pq.PqReadiness
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.spool.FakeSpool
import app.getknit.knit.mesh.spool.hex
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

/**
 * A set peer's restore over a relay alone when the backup's copy of the contact's `pqkeys` is past
 * [PqReadiness.PQ_PREKEY_MAX_AGE_MS]: the restored phone isn't ready toward the contact, so it can't declare (§6) until a
 * current `pqkeys` reaches it. The contact still holds a live root with the restored phone's old session, so the scope it
 * reads and writes is that session's, the restore's anchor.
 *
 * Revision 156: the restore's anchor is on Alice's table from the restore itself, so she reads the contact's current
 * `pqkeys`, which the contact re-posts into its live DM scopes, from it.
 *
 * Oracle: the restored phone becomes ready and declares, the contact adds the declaration, and a DM each way converges.
 */
@RunWith(RobolectricTestRunner::class)
class StalePqRestoreLabTest {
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

    /** The contact stays on the relay throughout. */
    @Test
    fun aRestoreWithAStaleCopyOfTheContactsKeysSettlesWithTheContactOnline() = runBlocking { staleRestore(awayMs = 0L) }

    /** The contact is off the relay for three days after the restore, then back. */
    @Test
    fun aRestoreWithAStaleCopyOfTheContactsKeysSettlesAfterThreeDaysAway() = runBlocking { staleRestore(awayMs = THREE_DAYS_MS) }

    /** The contact is off the relay for three days before the restore, then back after it. */
    @Test
    fun aRestoreWithAStaleCopyOfTheContactsKeysSettlesWhenTheContactLeftBeforeIt() =
        runBlocking { staleRestore(awayMs = THREE_DAYS_MS, awayBefore = true) }

    /**
     * The contact's own declaration reaches the restored phone, which then declares too (the session-set contract §6 and §11,
     * revisions 158 and 161): Alice is off the relay while Bob declares, then restores with a stale copy of his keys. With
     * new scopes open, which comes first isn't pinned: she can read his `pqkeys` from his scopes before or after his
     * declaration, and her own declaration can cross the one his next seal mints once her restore's fresh prekey leaves his
     * declared session no longer a candidate (§6, "an init it starts meanwhile"). So this case keeps what holds in every
     * order: she declares, her anchor row is never disarmed while her standing holds, and the pair converges. The order
     * with every check is the frozen case below.
     */
    @Test
    fun theRestoresAnchorStaysArmedWhenTheContactsDeclarationArrivesFirst() = runBlocking { contactDeclaresFirst(frozen = false) }

    /**
     * As above, with the relay taking no new scope from before Bob declares: the anchor is the only scope the two share, so
     * Alice adds his declaration while her state loss is still owed, her row stays as stored, her declaration reaches Bob
     * only through the anchor, and his answer disarms the row. The relay takes new scopes again once it has, and the pair
     * converges.
     */
    @Test
    fun theRestoresAnchorCarriesItsDeclarationWhenTheRelayTakesNoNewScope() = runBlocking { contactDeclaresFirst(frozen = true) }

    /**
     * Both phones declare unseen by the other while the relay takes no new scope (the session-set contract §6, crossing
     * declarations, and §11): Alice is off the relay while Bob declares, then restores with a current copy of his keys, so
     * she is ready and declares before she reads his. She reads his through the anchor, the one scope the two share, and
     * the relay then takes new scopes again: the pair converges with a DM each way.
     */
    @Test
    fun crossingDeclarationsSettleWhenTheRelayTakesNoNewScope() =
        runBlocking {
            val spool = FakeSpool()
            val (alice, bob) = relayOnlyPair(spool)
            assertTrue("alice's keeper wrote no anchor for bob", lab.tryAwait(1) { if (alice.anchorFor(bob) != null) 1 else 0 })
            lab.leaveRelay(alice)
            spool.freezeScopes()
            assertEquals("bob's declaration", null, bob.resetSession(alice))
            val bobsDeclaration =
                checkNotNull(bob.sessionSetWith(alice)?.set?.declared) { "bob declared nothing: ${bob.sessionSetWith(alice)?.set}" }
            // What either custody held before the restore, and when it ran: a custody failure names each odd frame against them.
            val heldBefore = alice.custodyIds() + bob.custodyIds()
            val restoredAt = alice.now()
            alice.restoreFromBackup()
            lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
            // Ready toward Bob, she declares off the relay, before any frame of his since can reach her.
            assertTrue(
                "alice never declared off the relay: her set ${alice.sessionSetWith(bob)?.set}",
                lab.tryAwait(1) {
                    alice.tick()
                    if (alice.sessionSetWith(bob)?.set?.declared != null) 1 else 0
                },
            )
            assertTrue(
                "the declarations didn't cross: alice already holds bob's",
                alice
                    .sessionSetWith(bob)
                    ?.set
                    ?.sessions
                    .orEmpty()
                    .none { it.id == bobsDeclaration },
            )
            lab.rejoinRelay(alice)
            // Through the anchor, the one scope both read, she adds his as a heard loss, which ends her standing (§6). Hers then
            // needn't reach him: what she sends next goes under his session, which he holds.
            assertTrue(
                "alice never added bob's declaration: her set ${alice.sessionSetWith(bob)?.set}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    if (alice
                            .sessionSetWith(bob)
                            ?.set
                            ?.sessions
                            .orEmpty()
                            .any { it.id == bobsDeclaration }
                    ) {
                        1
                    } else {
                        0
                    }
                },
            )
            reopenScopes(spool, alice, bob)
            assertTrue(bob.sendDm(alice, "welcome back"))
            assertTrue(alice.sendDm(bob, "back on the relay"))
            assertConvergedNamingOddFrames(alice, bob, heldBefore, restoredAt)
        }

    /**
     * [MeshLab.assertConverged] for the pair, with custody compared by id both ways short of one set: Alice's own frames to
     * Bob, stamped before her restore, that only Bob carries. A peer's own frames go back to it through the relay at most once
     * per relay and frame, into the unit's anchor scope of the time (§11), so the restored Alice may never get those back;
     * they were for Bob, and he holds them. A set stamp is never below the clock, so a frame sealed after the restore,
     * an old id re-sealed included, is never excused. Every other id must agree, and a failure names each odd frame
     * ([custodyOddOnes]). The built-in custody leg is off only because this check replaces it; its cap check still runs.
     */
    private suspend fun assertConvergedNamingOddFrames(
        alice: LabNode,
        bob: LabNode,
        heldBefore: Set<String>,
        restoredAt: Long,
    ) {
        lab.assertConverged(
            listOf(alice, bob),
            atLeast = 4,
            timeoutMs = MeshLab.SPOOL_AWAIT_MS,
            custody = false,
            conversation = dmThreadOf(alice, bob),
        )
        val sender = alice.nodeId.take(SENDER_CHARS)
        val recipient = bob.nodeId.take(SENDER_CHARS)

        // `id:type:sender→recipient@sentAt#sigs` ([LabNode.custodyFrames]): Bob's row for an id only he holds.
        fun ownToBobBeforeRestore(row: String): Boolean {
            val rest = row.split(':', limit = 3)[2]
            val stamp = rest.substringAfter('@').substringBefore('#').toLongOrNull()
            return rest.substringBefore('→') == sender &&
                rest.substringAfter('→').substringBefore('@') == recipient &&
                stamp != null &&
                stamp < restoredAt
        }
        val agreed =
            lab.tryAwait(1, MeshLab.SPOOL_AWAIT_MS) {
                val held = alice.custodyIds()
                val carried = bob.custodyIds()
                val bobOnly = bob.custodyFrames().filter { it.substringBefore(':') in carried - held }
                if ((held - carried).isEmpty() && bobOnly.all(::ownToBobBeforeRestore)) 1 else 0
            }
        assertTrue(
            "custody did not converge across [alice, bob], short only of alice's own frames to bob from before her restore:\n" +
                custodyOddOnes(listOf(alice, bob), heldBefore, restoredAt),
            agreed,
        )
    }

    /**
     * Each frame one of [nodes]' custody holds and another lacks: its id, type, sender and stamp, and whether it was sealed
     * before the restore ([heldBefore]: in either custody then; or stamped before [restoredAt]).
     */
    private suspend fun custodyOddOnes(
        nodes: List<LabNode>,
        heldBefore: Set<String>,
        restoredAt: Long,
    ): String {
        val names = nodes.associate { it.nodeId.take(SENDER_CHARS) to it.name }
        val ids = nodes.associateWith { it.custodyIds() }
        val rows = nodes.associateWith { it.custodyFrames() }
        return nodes.joinToString("\n") { n ->
            val others = nodes.filter { it !== n }.flatMap { ids.getValue(it) }.toSet()
            val odd =
                rows.getValue(n).mapNotNull { row ->
                    // `id:type:sender→recipient@sentAt#sigs` ([LabNode.custodyFrames]).
                    val (id, type, rest) = row.split(':', limit = 3)
                    if (id in others) return@mapNotNull null
                    val sender = rest.substringBefore('→')
                    val stamp = rest.substringAfter('@').substringBefore('#').toLongOrNull()
                    val before = id in heldBefore || (stamp != null && stamp < restoredAt)
                    "    $id type=$type sender=${names[sender] ?: sender} stamp=$stamp " +
                        "sealedBeforeRestore=$before (in custody then=${id in heldBefore}, restore at $restoredAt)"
                }
            "  only ${n.name} holds:" + if (odd.isEmpty()) " nothing" else "\n" + odd.joinToString("\n")
        }
    }

    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    private suspend fun contactDeclaresFirst(frozen: Boolean) {
        val spool = FakeSpool()
        val (alice, bob) = relayOnlyPair(spool)
        assertTrue("alice's keeper wrote no anchor for bob", lab.tryAwait(1) { if (alice.anchorFor(bob) != null) 1 else 0 })
        val before = checkNotNull(alice.anchorFor(bob))
        lab.leaveRelay(alice)
        if (frozen) freezeWithBobsKeysInTheAnchor(spool, bob, before)
        // What the relay holds from before Bob's declaration, his `pqkeys` copies among it, is gone by Alice's return, so she
        // can't be ready toward him before she adds his declaration: her state loss is still owed then (in the frozen case).
        val earlier = spool.pushedInto.toList()
        assertEquals("bob's declaration", null, bob.resetSession(alice))
        val bobsDeclaration =
            checkNotNull(bob.sessionSetWith(alice)?.set?.declared) { "bob declared nothing: ${bob.sessionSetWith(alice)?.set}" }
        val stale = alice.now() - PqReadiness.PQ_PREKEY_MAX_AGE_MS - DAY_MS
        alice.restoreFromBackup {
            db.withWriteTransaction {
                executeSQL("UPDATE peer_pq_keys SET version = $stale WHERE nodeId = '${bob.nodeId}'")
                executeSQL("UPDATE peer_pq_pins SET versionFloor = $stale WHERE nodeId = '${bob.nodeId}'")
            }
        }
        lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
        val row = checkNotNull(alice.anchorFor(bob)) { "the restore kept no anchor for bob" }
        assertTrue("the restore armed no anchor for bob", row.armedUntil > 0L)
        val flaggedAtRestore = spool.flaggedInitsFrom(alice, row).size
        val disarmedEarly = mutableListOf<String>()

        suspend fun checkArm() = noteDisarmedEarly(alice, bob, disarmedEarly)
        earlier.forEach { (scope, blob) -> spool.expire(scope, blob) }
        if (frozen) expireAllButBobsDeclaration(spool, bob, row, since = earlier.size)
        lab.rejoinRelay(alice)
        assertTrue(
            "alice never added bob's declaration: her set ${alice.sessionSetWith(bob)?.set}",
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                alice.manager.refreshRelays()
                bob.manager.refreshRelays()
                checkArm()
                if (alice
                        .sessionSetWith(bob)
                        ?.set
                        ?.sessions
                        .orEmpty()
                        .any { it.id == bobsDeclaration }
                ) {
                    1
                } else {
                    0
                }
            },
        )
        if (frozen) assertOwedWithTheRowAsStored(alice, bob, row)
        // A day on, Bob's next `pqkeys` copy goes up (re-signed once the last is 24 h old), and Alice becomes ready.
        lab.clock.advance(DAY_MS + HOUR_MS)
        bob.heal()
        alice.heal()
        val declaredOk =
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                alice.tick()
                bob.tick()
                alice.manager.refreshRelays()
                bob.manager.refreshRelays()
                checkArm()
                // Open, a declaration of Bob's can cross hers and end its standing (§6): she declared all the same.
                val declared = if (frozen) declarationOf(alice, bob) != null else mintedADeclaration(alice, bob)
                if (declared) 1 else 0
            }
        assertTrue("alice never declared to bob: her set ${alice.sessionSetWith(bob)?.set}", declaredOk)
        if (!frozen) return openOrderEnds(alice, bob, disarmedEarly) { checkArm() }
        // Her declaration's init leaves her keys once Bob answers, so the anchor is read for any flagged frame of hers since
        // the restore: she minted nothing else toward him.
        assertTrue(
            "alice's declaration never reached the anchor",
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                alice.manager.refreshRelays()
                spool.flaggedInitsFrom(alice, row).size - flaggedAtRestore
            },
        )
        awaitDeclarationAdded(alice, bob)
        checkArm()
        assertTrue(
            "bob's answer never disarmed the row: ${alice.anchorFor(bob)}",
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                alice.manager.refreshRelays()
                bob.manager.refreshRelays()
                checkArm()
                if ((alice.anchorFor(bob)?.armedUntil ?: 1L) == 0L) 1 else 0
            },
        )
        assertTrue("the anchor disarmed before alice's declaration was answered: $disarmedEarly", disarmedEarly.isEmpty())
        reopenScopes(spool, alice, bob)
        assertTrue(bob.sendDm(alice, "welcome back"))
        assertTrue(alice.sendDm(bob, "back on the relay"))
        lab.assertConverged(listOf(alice, bob), atLeast = 4, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(alice, bob))
    }

    /**
     * The frozen case's start: the relay takes no new scope, and Bob's `pqkeys` wrapper is in the anchor before the relay is
     * read for expiry. His heal round puts it into each live DM scope of his, the anchor among them, whenever the listing lacks
     * it: one in flight as the relay is read would outlive the expiry and make Alice ready before she reads his declaration.
     * Expired with the rest, its bytes are then refused again.
     */
    private suspend fun freezeWithBobsKeysInTheAnchor(
        spool: FakeSpool,
        bob: LabNode,
        anchor: DmScopeAnchorEntity,
    ) {
        spool.freezeScopes()
        assertTrue(
            "bob's pqkeys never reached the anchor",
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                bob.manager.refreshRelays()
                spool.framesIn(anchor).count { (_, env) -> env.senderId == bob.nodeId && env.type == FrameType.PQKEYS }
            },
        )
    }

    /**
     * Expires whatever landed on the relay since its first [since] pushes but Bob's declaration in [anchor]: the scope the
     * relay already holds is the only one Alice reads before she adds his session.
     */
    private fun expireAllButBobsDeclaration(
        spool: FakeSpool,
        bob: LabNode,
        anchor: DmScopeAnchorEntity,
        since: Int,
    ) {
        val declaration =
            spool
                .framesIn(anchor)
                .filter { (_, env) -> isFlaggedInitFrom(env, bob) }
                .map { it.first }
                .toSet()
        spool.pushedInto
            .toList()
            .drop(since)
            .filter { (_, blob) -> blob !in declaration }
            .forEach { (scope, blob) -> spool.expire(scope, blob) }
    }

    /**
     * Revision 161 in the frozen order: Alice added Bob's session while her state loss is still owed, and her armed row stays
     * as stored through the keeper's pass.
     */
    private suspend fun assertOwedWithTheRowAsStored(
        alice: LabNode,
        bob: LabNode,
        row: DmScopeAnchorEntity,
    ) {
        val owed = checkNotNull(alice.sessionSetWith(bob)).set
        assertTrue("alice's state loss is still owed: $owed", owed.owesStateLoss)
        alice.manager.reconcileScopeAnchors()
        val kept = checkNotNull(alice.anchorFor(bob)) { "the row was pruned" }
        assertTrue("the row stays as stored", kept.scopeId.contentEquals(row.scopeId) && kept.armedUntil == row.armedUntil)
    }

    /**
     * The open case's end, what holds in every order once Alice has declared: her row was never disarmed while her standing
     * held, and the pair converges with a DM each way.
     */
    private suspend fun openOrderEnds(
        alice: LabNode,
        bob: LabNode,
        disarmedEarly: List<String>,
        checkArm: suspend () -> Unit,
    ) {
        assertTrue("the anchor disarmed before alice's declaration was answered: $disarmedEarly", disarmedEarly.isEmpty())
        assertTrue(bob.sendDm(alice, "welcome back"))
        assertTrue(alice.sendDm(bob, "back on the relay"))
        lab.assertConverged(listOf(alice, bob), atLeast = 4, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(alice, bob))
        checkArm()
        assertTrue("the anchor disarmed before alice's declaration was answered: $disarmedEarly", disarmedEarly.isEmpty())
    }

    /**
     * The relay takes new scopes again. Each phone parks a scope the relay refused `quota` for up to an hour on its own clock
     * (ScopeSync's refusal park), so the clock goes past the longest park and both derive again.
     */
    private fun reopenScopes(
        spool: FakeSpool,
        alice: LabNode,
        bob: LabNode,
    ) {
        spool.scopeQuota = null
        lab.clock.advance(HOUR_MS + MINUTE_MS)
        alice.manager.refreshRelays()
        bob.manager.refreshRelays()
    }

    /** Each blob put into [anchor]'s scope with the frame it carries, opened with the anchor's own keys. */
    private fun FakeSpool.framesIn(anchor: DmScopeAnchorEntity): List<Pair<String, RelayEnvelope>> =
        pushedTo(hex(anchor.scopeId)).mapNotNull { id ->
            val blob = pushedData[id] ?: return@mapNotNull null
            runCatching { ScopeCrypto.open(ScopeCrypto.SealKeys(anchor.sealKey, anchor.nonceKey), anchor.scopeId, blob) }
                .getOrNull()
                ?.let { WireCodec.decodeEnvelope(it.signed) }
                ?.let { id to it }
        }

    /** The init ephemeral of [env] when it is a flagged `chat` of [from]'s that carries an init. */
    private fun flaggedInitOf(
        env: RelayEnvelope,
        from: LabNode,
    ): ByteArray? {
        if (env.senderId != from.nodeId || env.type != FrameType.CHAT) return null
        val r = WireCodec.decodePayload<ChatContent>(env.payload)?.enc?.r ?: return null
        return r.init?.eph?.takeIf { r.flags and RatchetHeader.FLAG_RESET != 0 }
    }

    private fun isFlaggedInitFrom(
        env: RelayEnvelope,
        from: LabNode,
    ): Boolean = flaggedInitOf(env, from) != null

    /** The init ephemeral of each flagged frame [from] put into [anchor]'s scope. */
    private fun FakeSpool.flaggedInitsFrom(
        from: LabNode,
        anchor: DmScopeAnchorEntity,
    ): List<ByteArray> = framesIn(anchor).mapNotNull { (_, env) -> flaggedInitOf(env, from) }

    /**
     * Whether [alice] has minted a declaration toward [bob] since her restore: her own flagged session, standing, answered or
     * ended by a heard loss of his (§6), all of which leave it in her set.
     */
    private suspend fun mintedADeclaration(
        alice: LabNode,
        bob: LabNode,
    ): Boolean =
        alice
            .sessionSetWith(bob)
            ?.set
            ?.sessions
            .orEmpty()
            .any { it.ours && it.flagged }

    /** Notes in [into] a disarmed row of [alice]'s toward [bob] while her standing holds: disarmed only once it was answered. */
    private suspend fun noteDisarmedEarly(
        alice: LabNode,
        bob: LabNode,
        into: MutableList<String>,
    ) {
        val armed = (alice.anchorFor(bob)?.armedUntil ?: 0L) > 0L
        val set = alice.sessionSetWith(bob)?.set
        if (!armed && set?.standing != false) into += "disarmed with alice's set $set"
    }

    private suspend fun LabNode.anchorFor(peer: LabNode): DmScopeAnchorEntity? =
        db.dmScopeAnchorDao().all().firstOrNull { it.peerId == peer.nodeId }

    private suspend fun staleRestore(
        awayMs: Long,
        awayBefore: Boolean = false,
    ) {
        val (alice, bob) = relayOnlyPair()

        if (awayMs > 0) lab.leaveRelay(bob)
        if (awayBefore) {
            // lab-lint: allow clock-jump-over-48h — the three-day absence is the subject; Bob's last keys age out of the spool
            lab.clock.advance(awayMs)
        }
        // The backup's copy of Bob's keys, as one taken more than 28 days ago would hold it: an older frame of Bob's, whose
        // version is also the pin's floor (the highest version accepted), so the frame Bob holds now is a newer one, as his
        // weekly rotation makes it.
        val stale = alice.now() - PqReadiness.PQ_PREKEY_MAX_AGE_MS - DAY_MS
        alice.restoreFromBackup {
            db.withWriteTransaction {
                executeSQL("UPDATE peer_pq_keys SET version = $stale WHERE nodeId = '${bob.nodeId}'")
                executeSQL("UPDATE peer_pq_pins SET versionFloor = $stale WHERE nodeId = '${bob.nodeId}'")
            }
        }
        lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
        if (awayBefore) {
            alice.heal()
            lab.rejoinRelay(bob)
        } else if (awayMs > 0) {
            // lab-lint: allow clock-jump-over-48h — the three-day absence is the subject; Alice holds no receive epoch of Bob's
            lab.clock.advance(awayMs)
            alice.heal()
            lab.rejoinRelay(bob)
        }
        val declaredOk =
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                alice.tick()
                bob.tick()
                alice.manager.refreshRelays()
                bob.manager.refreshRelays()
                if (declarationOf(alice, bob) != null) 1 else 0
            }
        assertTrue(
            "alice never declared to bob: her set ${alice.sessionSetWith(bob)?.set}",
            declaredOk,
        )
        awaitDeclarationAdded(alice, bob)
        assertTrue(bob.sendDm(alice, "welcome back"))
        assertTrue(alice.sendDm(bob, "back on the relay"))
        lab.assertConverged(listOf(alice, bob), atLeast = 4, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(alice, bob))
    }

    /** Bob adds Alice's standing declaration, from whatever scope it reaches him by. */
    private suspend fun awaitDeclarationAdded(
        alice: LabNode,
        bob: LabNode,
    ) {
        val declared = checkNotNull(declarationOf(alice, bob))
        assertTrue(
            "bob never added alice's declaration: his set ${bob.sessionSetWith(alice)?.set}",
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                alice.manager.refreshRelays()
                bob.manager.refreshRelays()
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
            },
        )
    }

    /**
     * Alice's declaration toward Bob: the standing one, or the one Bob already answered, which ends the standing (her own
     * flagged session, live once answered). Online, Bob can answer between two reads.
     */
    private suspend fun declarationOf(
        alice: LabNode,
        bob: LabNode,
    ): SessionId? {
        val set = alice.sessionSetWith(bob)?.set ?: return null
        return set.declared ?: set.sessions.lastOrNull { it.ours && it.flagged && it.state == SessionState.LIVE }?.id
    }

    /** A set pair that met over a link, exchanged a DM each way, and now shares only the relay. */
    private suspend fun relayOnlyPair(spool: FakeSpool = FakeSpool()): Pair<LabNode, LabNode> {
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

    private companion object {
        const val MINUTE_MS = 60_000L
        const val HOUR_MS = 60 * MINUTE_MS
        const val DAY_MS = 24 * HOUR_MS
        const val THREE_DAYS_MS = 3 * DAY_MS

        /** How much of a node id [LabNode.custodyFrames] prints for a sender. */
        const val SENDER_CHARS = 6
    }
}

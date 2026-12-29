package app.getknit.knit.mesh.lab

import app.getknit.knit.data.scopeanchor.DmScopeAnchorEntity
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.crypto.ratchet.set.SendRules
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.spool.FakeSpool
import app.getknit.knit.mesh.spool.SpoolCopies
import app.getknit.knit.mesh.spool.hex
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The session-set contract §11, revisions 152 and 154, against the copy count's places ([SpoolCopies.MAX_PLACES], four per
 * frame per relay): a restored set phone declares into each set scope it holds toward the peer and into the carried
 * anchor. With the peer away for a week, §6's 48 h retry declares again and again; nothing the peer sends ages a session,
 * so the set fills to its cap of four, and the declaration's set scopes alone take every place. The anchor is the only
 * scope the peer still reads.
 */
@RunWith(RobolectricTestRunner::class)
class RestoreAnchorPlacesLabTest {
    private lateinit var lab: MeshLab

    @get:Rule
    val chaos = LabChaos.rule()

    @Before
    fun setUp() {
        // The chaos rule repeats a scenario inside one instance: a run's trace starts empty, not with the earlier runs'.
        trace.clear()
        everScopes.clear()
        lab = MeshLab()
    }

    @After
    fun tearDown() {
        lab.close()
    }

    private suspend fun LabNode.anchorFor(peer: LabNode): DmScopeAnchorEntity? =
        db.dmScopeAnchorDao().all().firstOrNull {
            it.peerId ==
                peer.nodeId
        }

    // Diagnosis: a trace of the scope state at each step, and every scope Alice ever named, for a failure message.
    private val trace = mutableListOf<String>()
    private val everScopes = LinkedHashMap<String, Pair<String, ScopeCrypto.SealKeys>>()

    private fun h8(b: ByteArray?) = b?.let { hex(it).take(8) }

    @Suppress("LongMethod") // one diagnostic dump, its sections in the order the report reads them
    private suspend fun probe(
        label: String,
        spool: FakeSpool,
        alice: LabNode,
        bob: LabNode,
    ) {
        val lines = mutableListOf("== $label (alice now=${alice.now()}, pushes=${spool.pushedInto.size})")
        val aRec = alice.sessionSetWith(bob)
        val bRec = bob.sessionSetWith(alice)
        val scopeOf = { root: ByteArray -> hex(ScopeCrypto.dmScopeId(RatchetCrypto.exportRoot(root), alice.nodeId, bob.nodeId)) }
        val bobScopes =
            bRec
                ?.set
                ?.sessions
                .orEmpty()
                .mapNotNull { s -> bRec?.keys?.get(s.id)?.let { s.id to scopeOf(it.root) } }
                .toMap()
        val aliceScopes =
            aRec
                ?.set
                ?.sessions
                .orEmpty()
                .mapNotNull { s -> aRec?.keys?.get(s.id)?.let { s.id to scopeOf(it.root) } }
                .toMap()
        aRec?.set?.sessions.orEmpty().forEach { s ->
            aRec?.keys?.get(s.id)?.let { k ->
                val root = RatchetCrypto.exportRoot(k.root)
                val key = scopeOf(k.root)
                if (key !in everScopes) {
                    everScopes[key] = "alice-set ${h8(s.id.toByteArray())}" to ScopeCrypto.dmSealKeys(root, alice.nodeId, bob.nodeId)
                }
            }
        }
        // 1. Alice's sessions, their scopes, which are Bob's.
        lines +=
            "alice declared=${h8(aRec?.set?.declared?.toByteArray())} owed=${aRec?.set?.owedDeclaration} standing=${aRec?.set?.standing}"
        aRec?.set?.sessions.orEmpty().forEach { s ->
            val sc = aliceScopes[s.id]
            lines += "  alice ${h8(s.id.toByteArray())} ${s.kind}/${s.state} ours=${s.ours} flagged=${s.flagged} " +
                "init=${h8(aRec?.keys?.get(s.id)?.initEphPub)} scope=${sc?.take(8)} sharedWithBob=${sc in bobScopes.values}"
        }
        lines +=
            "  alice dropped: " +
            aRec
                ?.set
                ?.dropped
                .orEmpty()
                .joinToString { "${h8(it.id.toByteArray())}/${it.reason}@${it.droppedAt}" }
        val exported = alice.exportedRootsFor(bob)
        lines += "  alice exports: " +
            exported?.sessions.orEmpty().joinToString {
                hex(ScopeCrypto.dmScopeId(it.exportRoot, alice.nodeId, bob.nodeId)).take(8) + "/unit=${it.unitIndex}"
            } + " (export=${exported != null})"
        // 2. The anchor row.
        val row = alice.anchorFor(bob)
        val rowHex = row?.scopeId?.let { hex(it) }
        if (row != null && rowHex !in everScopes) everScopes[rowHex!!] = "anchor-row" to ScopeCrypto.SealKeys(row.sealKey, row.nonceKey)
        lines += "  anchor row=${rowHex?.take(8)} isAliceSession=${rowHex in aliceScopes.values} isBobSession=${rowHex in bobScopes.values}"
        // 3. restoredDmRoots and the table.
        alice.manager.restoredDmRoots().filter { it.peerId == bob.nodeId }.forEach { r ->
            val live = r.pairwiseRoot?.let { hex(ScopeCrypto.dmScopeId(it, alice.nodeId, bob.nodeId)) }
            lines += "  restored: anchorId=${h8(r.anchorId)} live=${live?.take(8)} resetInit=${h8(r.resetInit)} ids=${r.anchorFrameIds}"
        }
        val table = alice.manager.spoolStatus().flatMap { it.scopes }
        lines +=
            "  alice table: " + table.joinToString { "${it.scopeHex.take(8)}/ret=${it.retiring}/l=${it.localCount}/s=${it.spoolCount}" }
        lines +=
            "  bob table: " +
            bob.manager
                .spoolStatus()
                .flatMap { it.scopes }
                .joinToString { "${it.scopeHex.take(8)}/ret=${it.retiring}" }
        // 4. Bob's sessions, and what he dropped.
        lines += "bob declared=${h8(bRec?.set?.declared?.toByteArray())}"
        lines +=
            "  bob dropped: " +
            bRec
                ?.set
                ?.dropped
                .orEmpty()
                .joinToString { "${h8(it.id.toByteArray())}/${it.reason}@${it.droppedAt}" }
        bRec?.set?.sessions.orEmpty().forEach { s ->
            val sc = bobScopes[s.id]
            lines += "  bob ${h8(s.id.toByteArray())} ${s.kind}/${s.state} ours=${s.ours} scope=${sc?.take(8)} " +
                "aliceHolds=${aRec?.set?.sessions.orEmpty().any { it.id == s.id }} " +
                "aliceDropped=${aRec?.set?.dropped.orEmpty().any { it.id == s.id }}"
        }
        trace += lines
    }

    // Every PROFILE frame by Alice at the relay, per scope Alice ever named, with its push order.
    private fun profilesAtRelay(
        spool: FakeSpool,
        alice: LabNode,
        type: String = FrameType.PROFILE,
    ): String {
        val order = synchronized(spool.pushedInto) { spool.pushedInto.toList() }
        return everScopes.entries.joinToString("\n") { (scopeHex, named) ->
            val (label, keys) = named
            val id = hex2(scopeHex)
            val frames =
                order.withIndex().filter { it.value.first == scopeHex }.mapNotNull { (i, p) ->
                    spool.pushedData[p.second]
                        ?.let { data ->
                            runCatching { ScopeCrypto.open(keys, id, data) }.getOrNull()?.let { WireCodec.decodeEnvelope(it.signed) }
                        }?.takeIf { it.type == type && it.senderId == alice.nodeId }
                        ?.let { "#$i ${it.id.takeLast(13)}" }
                }
            "  ${scopeHex.take(8)} [$label]: $frames"
        }
    }

    private fun hex2(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // The frames [from] put into [anchor]'s scope, in push order, opened with the anchor's own keys.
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

    // The init ephemeral of [env] when it is a flagged reset, or null.
    private fun flaggedInitOf(env: RelayEnvelope): ByteArray? {
        val r = WireCodec.decodePayload<ChatContent>(env.payload)?.enc?.r ?: return null
        val flagged = env.type == FrameType.CHAT && r.flags and RatchetHeader.FLAG_RESET != 0
        return r.init?.eph?.takeIf { flagged }
    }

    /** What [aWeekAway] leaves: the relay, the pair, Alice's anchor row, each declaration's line, and the standing one. */
    private class AWeekAway(
        val spool: FakeSpool,
        val alice: LabNode,
        val bob: LabNode,
        val row: DmScopeAnchorEntity,
        val seen: List<String>,
        val declared: SessionId,
    )

    /**
     * A week away. Alice restores while Bob is off the relay, and every 49 h §6's retry declares again under a new init; the
     * set fills to its cap of four. After each declaration the anchor holds a flagged frame under its init.
     */
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    private suspend fun aWeekAway(): AWeekAway {
        val spool = lab.agingSpool()
        val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
        val bob = lab.pqNode("bob", spool).apply { setDisplayName("Bob") }
        // Keys published before the pair meets, as `PqKeysLabTest`'s are: a record after the link reissues the profile.
        lab.awaitPublished(alice)
        lab.awaitPublished(bob)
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
        // Revision 158: the anchor row names the scope of Alice's §5 send session with Bob, the first live one by id. The
        // hello and hi cross, so each side starts a session and the keeper rewrites the row once the crossing settles. A
        // backup taken in between carries the row of the session neither side sends under, which Bob ages out while away
        // (§7): §13's limit for a backup older than the pair's last session change, not this scenario's subject. Wait for
        // the settled row; a keeper that never writes it missed a change, and the trace says so.
        val settled =
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                if (anchorNamesSendSession(alice, bob)) 1 else 0
            }
        if (!settled) probe("the anchor never named the send session", spool, alice, bob)
        assertTrue("alice's anchor row never named her send session's scope\n${trace.joinToString("\n")}", settled)
        val row = checkNotNull(alice.anchorFor(bob))

        probe("bob leaves, the backup's row (bob now=${bob.now()})", spool, alice, bob)
        lab.leaveRelay(bob)
        alice.restoreFromBackup()
        probe("restored", spool, alice, bob)
        lab.await(1) { if (alice.settings.restorePending.first()) 0 else 1 }
        val seen = mutableListOf<String>()
        var declared = checkNotNull(alice.sessionSetWith(bob)?.set?.declared) { "alice's restore declared nothing" }
        repeat(RETRIES + 1) { round ->
            if (round > 0) {
                // lab-lint: allow clock-jump-over-48h — the week away is the subject; Alice holds no receive epoch of Bob's
                lab.clock.advance(RETRY_STEP_MS)
                val before = declared
                val retried =
                    lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                        alice.tick()
                        if (alice
                                .sessionSetWith(bob)
                                ?.set
                                ?.declared
                                ?.let { it != before } == true
                        ) {
                            1
                        } else {
                            0
                        }
                    }
                assertTrue("§6's retry $round never declared again: ${alice.sessionSetWith(bob)?.set}", retried)
                declared = checkNotNull(alice.sessionSetWith(bob)?.set?.declared)
                probe("step $round after the retry, before heal", spool, alice, bob)
                // The 15 min heal a phone runs: among the rest, it re-stamps her profile once it is 12 h old.
                alice.heal()
            }
            val record = checkNotNull(alice.sessionSetWith(bob))
            val eph = checkNotNull(record.keys[declared]?.initEphPub)
            val held = record.set.sessions.size
            seen += "declaration $round: ${hex(eph).take(8)} with $held session(s) held"
            val ok =
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    spool.framesFrom(alice, row).count { flaggedInitOf(it)?.contentEquals(eph) == true }
                }
            val roots = alice.manager.restoredDmRoots().filter { it.peerId == bob.nodeId }
            val anchorSays = roots.map { "init=${it.resetInit?.let { r -> hex(r).take(8) }} ids=${it.anchorFrameIds}" }
            if (!ok) probe("declaration $round missing at the anchor", spool, alice, bob)
            assertTrue(
                "declaration $round never reached the anchor\n${seen.joinToString("\n")}\nanchor holds: " +
                    spool.framesFrom(alice, row).mapNotNull(::flaggedInitOf).map { hex(it).take(8) } + "\nanchor scope: $anchorSays" +
                    "\n${whereTheFrameStands(spool, alice, row, roots.flatMap { it.anchorFrameIds.orEmpty() })}" +
                    "\ntrace\n${trace.joinToString("\n")}",
                ok,
            )
            probe("step $round after anchor post", spool, alice, bob)
        }

        return AWeekAway(spool, alice, bob, row, seen, declared)
    }

    /**
     * Revision 155: with the set at its cap, every declaration of a week away still reaches the anchor; and a relay that then
     * keeps dropping the anchor's copies and asking again gets at most [SpoolCopies.MAX_PUSHES] pushes of each, all of them
     * declarations on the anchor's id list. The relay then stops dropping, and the delay ends with the next 48 h retry: Bob,
     * back on the relay, adopts that declaration from the anchor.
     *
     * Oracle: the push bound and the id list; Bob holds the next retry's declaration; a DM each way converges.
     */
    @Test
    fun everyDeclarationOfAWeekAwayReachesTheAnchorAndADroppingRelayGetsBoundedPushes() =
        runBlocking {
            val away = aWeekAway()
            val (alice, bob) = away.alice to away.bob
            relayDroppingTheAnchor(away.spool, alice, bob, away.row)
            // lab-lint: allow clock-jump-over-48h — the next §6 retry ends the delay; Alice holds no receive epoch of Bob's
            lab.clock.advance(RETRY_STEP_MS)
            val before = away.declared
            assertTrue(
                "§6's next retry never declared again",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.tick()
                    if (alice
                            .sessionSetWith(bob)
                            ?.set
                            ?.declared
                            ?.let { it != before } == true
                    ) {
                        1
                    } else {
                        0
                    }
                },
            )
            val next = checkNotNull(alice.sessionSetWith(bob)?.set?.declared)
            probe("final retry, before heal", away.spool, alice, bob)
            alice.heal()
            probe("final retry, after heal", away.spool, alice, bob)
            adopted(away.spool, alice, bob, next, away.seen)
        }

    /**
     * The same week away, the relay honest: Bob, back on the relay, pulls the standing declaration from the anchor and adds
     * it, and after the heal a phone runs (which republishes Alice's profile once its copy aged out) the pair converges.
     *
     * Oracle: Bob holds the standing declaration; a DM each way converges, profiles included.
     */
    @Test
    fun aContactAwayAWeekAdoptsTheStandingDeclarationFromTheAnchor() =
        runBlocking {
            val away = aWeekAway()
            val (alice, bob) = away.alice to away.bob
            alice.heal()
            adopted(away.spool, alice, bob, away.declared, away.seen)
        }

    /**
     * Revision 163. Alice, restored, writes Bob a DM while her set is at its cap of four, 47 h after her last declaration, and
     * it takes its four places; 2 h later §6's retry drops her oldest session and declares a fifth. The relay ages out what
     * it held 48 h, so the anchor holds that declaration alone: Bob, back inside the DM's day, adopts it, the one session of
     * hers he can read, and answers. Alice's declaration confirms, and its re-seal run frees one place for that session's
     * scope, where the DM's re-sealed copy goes.
     *
     * Oracle: Bob reads the DM over the relay.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its failure dumps beside it
    fun aDmWrittenAtTheCapReachesTheContactWhoAdoptsTheNextDeclaration() =
        runBlocking {
            val away = aWeekAway()
            val (spool, alice, bob) = Triple(away.spool, away.alice, away.bob)
            // lab-lint: allow clock-jump-over-48h — inside §6's 48 h retry
            lab.clock.advance(DM_AT_MS)
            // Alice's table is derived from two reads (`ScopeRegistry.scopes`: the set's roots, then the restore's). A
            // declaration that commits between them leaves that derivation holding the dropped session's scope beside the new
            // one, until the commit's own event derives again. A DM sealed inside that gap spends a place on the dropped
            // session and is refused the newest as a fifth. On a phone the gap is milliseconds and revision 163's freed place
            // covers it; this scenario counts places, so it writes once the table holds exactly the sessions Alice exports.
            assertTrue(
                "alice's table never settled on the sessions she exports\n${trace.joinToString("\n")}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    if (tableMatchesExports(alice, bob)) 1 else 0
                },
            )
            val before = spool.pushedInto.size
            assertTrue(alice.sendDm(bob, "while you were away"))
            probe("dm written", spool, alice, bob)
            val held = alice.dmExportRoots(bob).map { hex(ScopeCrypto.dmScopeId(it, alice.nodeId, bob.nodeId)) }
            assertTrue("alice holds ${held.size} sessions, not four", held.size == SpoolCopies.MAX_PLACES)
            // The DM itself in every one of her four scopes: its four places are spent before the retry.
            val dmId = alice.ownMessageId(alice.dmWith(bob), "while you were away")
            val reached =
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    if (newChatsOf(spool, alice, before, held)[dmId]?.size == held.size) 1 else 0
                }
            if (!reached) probe("the dm short of four", spool, alice, bob)
            assertTrue(
                "the dm never reached all four of alice's scopes: held=${held.map { it.take(8) }} " +
                    "reached=${newChatsOf(spool, alice, before, held)[dmId].orEmpty().map { it.take(8) }}\n" +
                    "${whereTheFrameStands(spool, alice, null, listOf(dmId))}\n${trace.joinToString("\n")}",
                reached,
            )
            lab.clock.advance(RETRY_STEP_MS - DM_AT_MS)
            val was = alice.sessionSetWith(bob)?.set?.declared
            assertTrue(
                "§6's retry never declared again",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.tick()
                    val now = alice.sessionSetWith(bob)?.set?.declared
                    if (now != null && now != was) 1 else 0
                },
            )
            val next = checkNotNull(alice.sessionSetWith(bob)?.set?.declared)
            probe("retried", spool, alice, bob)
            lab.rejoinRelay(bob)
            assertTrue(
                "bob never added the retry's declaration\n${trace.joinToString("\n")}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    val sessions =
                        bob
                            .sessionSetWith(alice)
                            ?.set
                            ?.sessions
                            .orEmpty()
                    if (sessions.any { it.id == next }) 1 else 0
                },
            )
            assertTrue(bob.sendDm(alice, "answer"))
            val read =
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    bob.count(alice, "while you were away")
                }
            probe("end", spool, alice, bob)
            assertTrue(
                "bob never read the dm over the relay\n${trace.joinToString("\n")}\nalice's chats at the relay by scope:\n" +
                    profilesAtRelay(spool, alice, FrameType.CHAT),
                read,
            )
        }

    // Alice's chat frames pushed since push [from] into [scopes], by frame id: the scopes each went into.
    private fun newChatsOf(
        spool: FakeSpool,
        alice: LabNode,
        from: Int,
        scopes: List<String>,
    ): Map<String, Set<String>> {
        val order = synchronized(spool.pushedInto) { spool.pushedInto.drop(from) }
        val found = HashMap<String, MutableSet<String>>()
        order
            .filter { (scopeHex, _) -> scopeHex in scopes }
            .forEach { (scopeHex, blob) ->
                val env = openAt(spool, scopeHex, blob)
                if (env?.type == FrameType.CHAT && env.senderId == alice.nodeId) found.getOrPut(env.id) { HashSet() } += scopeHex
            }
        return found
    }

    // The frame [blob] in [scopeHex] at the relay, opened with the keys of a scope Alice named, or null.
    private fun openAt(
        spool: FakeSpool,
        scopeHex: String,
        blob: String,
    ): RelayEnvelope? {
        val keys = everScopes[scopeHex]?.second ?: return null
        val data = spool.pushedData[blob] ?: return null
        return runCatching { ScopeCrypto.open(keys, hex2(scopeHex), data) }.getOrNull()?.let { WireCodec.decodeEnvelope(it.signed) }
    }

    /** Bob, back on the relay, adds [declared] from the anchor, and a DM each way converges. */
    @Suppress("LongMethod") // one end-to-end order, its failure dump beside it
    private suspend fun adopted(
        spool: FakeSpool,
        alice: LabNode,
        bob: LabNode,
        declared: SessionId,
        seen: List<String>,
    ) {
        lab.rejoinRelay(bob)
        val adds =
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
            }
        if (!adds) probe("bob never adopted", spool, alice, bob)
        assertTrue(
            "bob never added the standing declaration\n${seen.joinToString("\n")}\nbob's set: ${bobsSet(bob, alice)}" +
                "\n${whereTheFrameStands(spool, alice, null, listOfNotNull(declaredFrameId(alice, bob)))}" +
                "\ntrace\n${trace.joinToString("\n")}",
            adds,
        )
        probe("after bob's adoption", spool, alice, bob)
        assertTrue(bob.sendDm(alice, "a week on"))
        assertTrue(alice.sendDm(bob, "back on the relay"))
        try {
            lab.assertConverged(listOf(alice, bob), atLeast = 4, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(alice, bob))
        } catch (e: AssertionError) {
            probe("at the failure", spool, alice, bob)
            // Diagnosis: each side's custodied profiles, at its own clock.
            val profiles: suspend (LabNode) -> List<String> = { x -> x.custodyFrames().filter { ":${FrameType.PROFILE}:" in it } }
            val tables = { x: LabNode ->
                x.manager
                    .spoolStatus()
                    .flatMap { it.scopes }
                    .map { "${it.scopeHex.take(8)}/retiring=${it.retiring}" }
            }
            // Which of Alice's scopes the relay holds a profile of hers in, opened with each session's keys.
            val profileIn =
                alice.dmExportRoots(bob).map { root ->
                    val id = ScopeCrypto.dmScopeId(root, alice.nodeId, bob.nodeId)
                    val keys = ScopeCrypto.dmSealKeys(root, alice.nodeId, bob.nodeId)
                    val held =
                        spool
                            .pushedTo(hex(id))
                            .mapNotNull { blob ->
                                spool.pushedData[blob]?.let { data ->
                                    runCatching {
                                        ScopeCrypto.open(
                                            keys,
                                            id,
                                            data,
                                        )
                                    }.getOrNull()?.let { WireCodec.decodeEnvelope(it.signed) }
                                }
                            }.filter { it.type == FrameType.PROFILE }
                            .map { "${it.id.takeLast(13)} by ${it.senderId.take(6)}" }
                    "${hex(id).take(8)}: $held"
                }
            throw AssertionError(
                "${e.message}\nalice now=${alice.now()} profiles=${profiles(alice)}\nbob now=${bob.now()} profiles=${profiles(bob)}\n" +
                    "alice's table=${tables(alice)}\nbob's table=${tables(bob)}\nprofiles at the relay by alice's scope: $profileIn" +
                    "\ntrace\n${trace.joinToString(
                        "\n",
                    )}\nprofiles at relay (every scope alice named):\n${profilesAtRelay(spool, alice)}",
                e,
            )
        }
    }

    /**
     * The security ask on revision 155's place-free copy: a relay that keeps answering Alice's pushes into the anchor and
     * keeping nothing, and asking again (each reconnect lists the anchor without them). Her pushes into it stay bounded per
     * frame by [SpoolCopies.MAX_PUSHES], and nothing outside the anchor's id list goes in.
     */
    private suspend fun relayDroppingTheAnchor(
        spool: FakeSpool,
        alice: LabNode,
        bob: LabNode,
        row: DmScopeAnchorEntity,
    ) {
        val anchorHex = hex(row.scopeId)
        val ids =
            alice.manager
                .restoredDmRoots()
                .single { it.peerId == bob.nodeId }
                .anchorFrameIds
                .orEmpty()
        spool.dropPushes(alice.name) { it == anchorHex }
        repeat(ASKS) { _ ->
            // What the anchor held of hers is gone, as a relay that sheds it would leave it: the next listing lacks it.
            spool.pushedInto
                .toList()
                .filter { (scope, _) -> scope == anchorHex }
                .forEach { (scope, blob) -> spool.expire(scope, blob) }
            val before = spool.dropped.size
            spool.dropSockets()
            // An ask Alice doesn't answer with a push is no failure: the bound below is the oracle, not each push.
            val _ =
                lab.tryAwait(1, timeoutMs = ASK_MS) {
                    alice.manager.refreshRelays()
                    if (spool.dropped.size > before) 1 else 0
                }
        }
        spool.stopDropping(alice.name)
        val keys = ScopeCrypto.SealKeys(row.sealKey, row.nonceKey)
        val frames =
            spool.dropped.toList().filter { it.first == anchorHex }.map { (_, blob) ->
                spool.droppedData[blob]?.let { data ->
                    runCatching { ScopeCrypto.open(keys, row.scopeId, data) }.getOrNull()?.let { WireCodec.decodeEnvelope(it.signed) }
                }
            }
        assertTrue("a dropped push into the anchor didn't open: $frames", frames.all { it != null })
        val opened = frames.filterNotNull()
        val stray = opened.filter { it.id !in ids }.map { "${it.type} ${it.id}" }
        assertTrue("the anchor took a frame outside its id list $ids: $stray", stray.isEmpty())
        val perFrame = opened.groupingBy { it.id }.eachCount()
        assertTrue(
            "pushes into the anchor past ${SpoolCopies.MAX_PUSHES} for one frame: $perFrame",
            perFrame.values.all { it <= SpoolCopies.MAX_PUSHES },
        )
    }

    // Whether [alice]'s live (non-retiring) table scopes are exactly the set scopes she exports toward [bob].
    private suspend fun tableMatchesExports(
        alice: LabNode,
        bob: LabNode,
    ): Boolean {
        val exports =
            alice
                .exportedRootsFor(bob)
                ?.sessions
                .orEmpty()
                .map { hex(ScopeCrypto.dmScopeId(it.exportRoot, alice.nodeId, bob.nodeId)) }
                .toSet()
        val live =
            alice.manager
                .spoolStatus()
                .flatMap { it.scopes }
                .filterNot { it.retiring }
                .map { it.scopeHex }
                .toSet()
        return exports.isNotEmpty() && live == exports
    }

    // Whether [alice]'s anchor row for [bob] names the scope of her §5 send session with him: the first live session in §5's
    // order (`SendRules.firstLive`), the one revision 158's keeper follows.
    private suspend fun anchorNamesSendSession(
        alice: LabNode,
        bob: LabNode,
    ): Boolean {
        val record = alice.sessionSetWith(bob) ?: return false
        val send = SendRules.firstLive(record.set) ?: return false
        val root = record.keys[send.id]?.root ?: return false
        val scope = ScopeCrypto.dmScopeId(RatchetCrypto.exportRoot(root), alice.nodeId, bob.nodeId)
        return alice.anchorFor(bob)?.scopeId?.contentEquals(scope) == true
    }

    // The frame id of [alice]'s standing declaration toward [bob], as her anchor's id list records it.
    private suspend fun declaredFrameId(
        alice: LabNode,
        bob: LabNode,
    ): String? =
        alice.manager
            .restoredDmRoots()
            .firstOrNull { it.peerId == bob.nodeId }
            ?.anchorFrameIds
            ?.lastOrNull()

    // Where frames [ids] (a declaration, a DM) stand, for a failure message: in Alice's custody, pushed to the relay and into
    // which scopes, refused there.
    private suspend fun whereTheFrameStands(
        spool: FakeSpool,
        alice: LabNode,
        row: DmScopeAnchorEntity?,
        ids: List<String>,
    ): String {
        val custody = alice.custodyFrames()
        val lines = mutableListOf("where the frame stands: ids=$ids")
        ids.forEach { id -> lines += "  alice's custody of $id: ${custody.filter { it.startsWith("$id:") }}" }
        val order = synchronized(spool.pushedInto) { spool.pushedInto.toList() }
        val into =
            order.withIndex().mapNotNull { (i, p) ->
                val (scopeHex, blob) = p
                openAt(spool, scopeHex, blob)?.takeIf { it.id in ids }?.let { "#$i ${scopeHex.take(8)}[${everScopes[scopeHex]?.first}]" }
            }
        lines += "  pushed into: $into"
        row?.let { r ->
            val anchorHex = hex(r.scopeId)
            lines += "  anchor ${anchorHex.take(8)}: live=${spool.liveIds(anchorHex).size} attempts=${spool.pushAttempts[anchorHex]}"
        }
        val refusals = synchronized(spool.pushRefusals) { spool.pushRefusals.toList() }
        lines +=
            "  relay refusals: " + refusals.joinToString { "${it.take(8)}/${it.substringAfter('/').take(8)}:${it.substringAfterLast(':')}" }
        val drops = synchronized(spool.dropped) { spool.dropped.toList() }
        lines += "  relay drops: " + drops.joinToString { (scopeHex, blob) -> "${scopeHex.take(8)}/${blob.take(8)}" }
        return lines.joinToString("\n")
    }

    // [x]'s set with [y], session by session, for a failure message.
    private suspend fun bobsSet(
        x: LabNode,
        y: LabNode,
    ): String =
        x
            .sessionSetWith(y)
            ?.set
            ?.let { set ->
                "declared=${set.declared?.let { hex(it.toByteArray()).take(8) }} " +
                    set.sessions.joinToString {
                        "${hex(
                            it.id.toByteArray(),
                        ).take(8)}:${it.kind}/${it.state}/ours=${it.ours}/aging=${it.agingSince}"
                    }
            }.toString()

    private companion object {
        // How often the relay drops the anchor's copy and asks again, and how long each ask waits for Alice's push.
        const val ASKS = 12
        const val ASK_MS = 10_000L

        // Past §6's 48 h retry.
        const val RETRY_STEP_MS = 49L * 60 * 60_000L

        // When the DM is written after the last declaration: inside §6's 48 h, so the retry comes inside its day.
        const val DM_AT_MS = 47L * 60 * 60_000L

        // Enough retries for the set to reach its cap of four sessions and one more: about a week.
        const val RETRIES = 4
    }
}

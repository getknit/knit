package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.spool.FakeSpool
import app.getknit.knit.mesh.spool.hex
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

/**
 * The session-set contract §13's one-scope strand: a relay whose store takes no new scope ([FakeSpool.freezeScopes]) leaves
 * a pair mid-change one scope. The change completes through the first session's scope; once that session drops (§7, 48 h
 * after a frame under the new one opened here), the store still holds its scope and refuses the new one, and the pair is dark
 * over the relay until a radio meeting. A known edge, pinned here.
 */
@RunWith(RobolectricTestRunner::class)
class RelayCapStrandLabTest {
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

    /** Alice and Bob met on the radio, wrote both ways and parted, each on [spool]; post-quantum ones are in the set. */
    private suspend fun partedPair(
        spool: FakeSpool,
        postQuantum: Boolean,
    ): Pair<LabNode, LabNode> {
        val alice =
            (if (postQuantum) lab.pqNode("alice", spool) else lab.node("alice", spool = spool, board = false)).apply {
                setDisplayName("Alice")
            }
        val bob =
            (if (postQuantum) lab.pqNode("bob", spool) else lab.node("bob", spool = spool, board = false)).apply {
                setDisplayName("Bob")
            }
        lab.link(alice, bob)
        lab.awaitAcquainted(alice, bob)
        lab.befriend(alice, bob)
        if (postQuantum) {
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
        }
        assertTrue(alice.sendDm(bob, "alice opens"))
        assertTrue(bob.sendDm(alice, "bob answers"))
        lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
        lab.unlink(alice, bob)
        lab.awaitDmScope(alice, bob)
        lab.awaitDmScope(bob, alice)
        return alice to bob
    }

    /** Whether [to] reads [body] from [from] within [timeoutMs], over the relay. */
    private suspend fun readsOverTheRelay(
        from: LabNode,
        to: LabNode,
        body: String,
        timeoutMs: Long = MeshLab.SPOOL_AWAIT_MS,
    ): Boolean =
        lab.tryAwait(1, timeoutMs = timeoutMs) {
            from.manager.refreshRelays()
            to.manager.refreshRelays()
            to.count(from, body)
        }

    /** [from] writes [body] and [to] reads it over the relay. */
    private suspend fun writesOver(
        from: LabNode,
        to: LabNode,
        body: String,
    ) {
        assertTrue(from.sendDm(to, body))
        assertTrue("${to.name} never read \"$body\"\n${lab.report(listOf(from, to))}", readsOverTheRelay(from, to, body))
    }

    /**
     * Both sides hold a session that ages (§7: a frame of the peer's with no init opened under another session after it), then
     * [QUIET_MS] of quiet passes; both wait until neither holds any session that was ageing.
     */
    private suspend fun quietUntilTheFirstSessionDrops(
        a: LabNode,
        b: LabNode,
    ) {
        val pair = listOf(a to b, b to a)
        // Every ✓✓ over the relay before the quiet: the jump is instant, so it would skip the pushes real time carries, and a
        // ✓✓ still in flight would pass custody's 24 h before the radio. The wait models the quiet's time running on. It comes
        // before the ageing ids are read: a frame sealed under the first session that opens after the read moves that session
        // back to live (§7), and the read would name a session the quiet no longer drops.
        val owed = suspend { pair.flatMap { (x, y) -> listOf(x.name to x.missingAcks(dmThreadOf(x, y)(x), listOf(x, y))) } }
        val ticked =
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                a.manager.refreshRelays()
                b.manager.refreshRelays()
                if (owed().all { it.second.isEmpty() }) 1 else 0
            }
        assertTrue("the ticks never crossed the relay before the quiet: ${owed()}", ticked)
        val ageing =
            lab.tryAwait(2, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                pair.count { (x, y) -> heldBy(x, y).any { it.agingSince != null } }
            }
        assertTrue("no session started to age on both sides\n${linesOf(a, b)}", ageing)
        // The sessions ageing now, by id: the quiet must drop them, whatever else comes or goes meanwhile.
        val ageingIds =
            pair.associate { (x, y) ->
                x.name to heldBy(x, y).filter { it.agingSince != null }.mapTo(HashSet()) { it.id }
            }
        // Diagnosis: each side's set when the ageing ids were read, and again just before the jump.
        val atRead = "${setDump(a, b)}\n${setDump(b, a)}"
        val atJump = "${setDump(a, b)}\n${setDump(b, a)}"
        lab.clock.advance(QUIET_MS)
        val dropped =
            lab.tryAwait(2, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                pair.count { (x, y) ->
                    x.reoffer()
                    heldBy(x, y).none { it.id in checkNotNull(ageingIds[x.name]) }
                }
            }
        assertTrue(
            "the first session never dropped\n${linesOf(a, b)}\nat the read (now ${a.now()}):\n$atRead\nat the jump:\n$atJump\nafter:\n" +
                "${setDump(a, b)}\n${setDump(b, a)}",
            dropped,
        )
    }

    // The sessions [x] holds with [y].
    private suspend fun heldBy(
        x: LabNode,
        y: LabNode,
    ) = x
        .sessionSetWith(y)
        ?.set
        ?.sessions
        .orEmpty()

    private suspend fun linesOf(
        a: LabNode,
        b: LabNode,
    ): String = "${a.name}: ${sessionsOf(a, b)}\n${b.name}: ${sessionsOf(b, a)}"

    private suspend fun sessionsOf(
        x: LabNode,
        y: LabNode,
    ): String = heldBy(x, y).joinToString { "${it.kind}/${it.state}/ours=${it.ours}/aging=${it.agingSince}" }

    /** §13: [from]'s next DM stays dark over the relay through several rounds; a radio meeting then converges the pair. */
    private suspend fun darkUntilTheRadio(
        spool: FakeSpool,
        from: LabNode,
        to: LabNode,
        atLeast: Int,
    ) {
        val tablesAtSend = "at the send: ${tableOf(from)}\n${tableOf(to)}"
        val pushesBefore = spool.pushedInto.size
        // The drop re-derives each table on the next coalesced pass (§11's allowance); the send waits for it, as the variant does.
        awaitTablesSettled(from, to)
        assertTrue(from.sendDm(to, "after the quiet"))
        val read = readsOverTheRelay(from, to, "after the quiet", timeoutMs = MeshLab.AWAIT_MS)
        if (read) {
            val store = "store holds ${spool.heldScopeCount} scope(s), cap ${spool.scopeQuota}"
            val pushedSince =
                spool.pushedInto
                    .toList()
                    .drop(pushesBefore)
                    .map { (scope, _) -> scope.take(8) }
            throw AssertionError(
                "${to.name} read it over the relay: the edge is gone\n$store\npushed since the send into: $pushedSince\n" +
                    "$tablesAtSend\nat the read: ${tableOf(from)}\n${tableOf(to)}\n${framesOf(from, to)}\n${framesOf(to, from)}",
            )
        }
        lab.link(from, to)
        try {
            lab.assertConverged(
                listOf(from, to),
                atLeast = atLeast,
                timeoutMs = MeshLab.SPOOL_AWAIT_MS,
                conversation = dmThreadOf(from, to),
            )
        } catch (e: AssertionError) {
            throw AssertionError("${e.message}\n${framesOf(from, to)}\n${framesOf(to, from)}", e)
        }
    }

    // Diagnosis: the scopes [x] lists at the relay, each with its label, what the relay and [x] hold, and whether it retires.
    private fun tableOf(x: LabNode): String =
        "${x.name}'s table: " +
            x.manager.spoolStatus().flatMap { it.scopes }.joinToString {
                "${it.scopeHex.take(
                    8,
                )}:${it.label.take(6)}/pair=${it.pair}/retiring=${it.retiring}/spool=${it.spoolCount}/local=${it.localCount}"
            }

    /**
     * Diagnosis: [x]'s own frames to [y] but profiles in its custody, oldest first, each with its ratchet header (sending key,
     * place in the chain, init, flags) and whether [y] holds it too; then the sessions [x] holds with [y], with ids.
     */
    private suspend fun framesOf(
        x: LabNode,
        y: LabNode,
    ): String {
        val theirs = y.custodyIdsFrom(x)
        val frames =
            x
                .custodiedTo(y)
                .mapNotNull { WireCodec.decodeEnvelope(it.signed) }
                .filter { it.senderId == x.nodeId && it.type != FrameType.PROFILE }
                .sortedBy { it.sentAt }
                .joinToString("\n    ") { env ->
                    val r = WireCodec.decodePayload<ChatContent>(env.payload)?.enc?.r
                    val ek = r?.ek?.let { hex(it).take(8) }
                    val eph = r?.init?.eph?.let { hex(it).take(8) }
                    "${env.id} ${env.type}@${env.sentAt} ek=$ek n=${r?.n} init=$eph flags=${r?.flags} at-${y.name}=${env.id in theirs}"
                }
        val sessions =
            heldBy(x, y).joinToString {
                "${hex(it.id.toByteArray()).take(8)}:${it.kind}/${it.state}/ours=${it.ours}/aging=${it.agingSince}"
            }
        return "${x.name}→${y.name} frames:\n    $frames\n  ${x.name}'s sessions: $sessions"
    }

    /**
     * At a declaration. The store takes no new scope; Alice declares a loss, Bob hears it through S's scope and writes under
     * D, Alice reads it, confirms D and writes back under it twice. Each then holds S ageing, drops it after the quiet, and
     * Alice's next DM is dark over the relay until the radio.
     */
    @Test
    fun aDeclarationBehindAFullStoreIsDarkOverTheRelayOnceTheFirstSessionDrops() =
        runBlocking {
            val spool = lab.agingSpool()
            val (alice, bob) = declaredBehindAFullStore(spool)
            quietUntilTheFirstSessionDrops(alice, bob)
            darkUntilTheRadio(spool, alice, bob, atLeast = 6)
        }

    /**
     * The declaration mode's drop, read at once: the dropped session's scope leaves both tables with the drop itself (the
     * ratchet reports the root change, `viewMoves`), not at the next derivation a relay refresh or a later event would run.
     *
     * Oracle: with no relay refresh after the drop, each table lists a DM scope for each session its side still holds and
     * no other; Alice's next DM goes into none of the dropped scopes; the radio then converges the pair.
     */
    @Test
    fun aDroppedSessionsScopeLeavesBothTablesAtTheDrop() =
        runBlocking {
            val spool = lab.agingSpool()
            val (alice, bob) = declaredBehindAFullStore(spool)
            val before = listOf(alice, bob).associateWith { dmScopesOf(it) }
            // Each scope's keys by hex while every session is held, to read what goes into a dropped one later.
            val keys =
                listOf(alice to bob, bob to alice)
                    .flatMap { (x, y) ->
                        x.dmExportRoots(y).map { root ->
                            val id = ScopeCrypto.dmScopeId(root, x.nodeId, y.nodeId)
                            hex(id) to (id to ScopeCrypto.dmSealKeys(root, x.nodeId, y.nodeId))
                        }
                    }.toMap()
            quietUntilTheFirstSessionDrops(alice, bob)
            // No refreshRelays(): only the drop's own report re-derives.
            awaitTablesSettled(alice, bob)
            val dropped = before.flatMap { (x, scopes) -> scopes - dmScopesOf(x) }.toSet()
            assertTrue("nothing left either table: $before", dropped.isNotEmpty())
            val pushes = spool.pushedInto.size
            assertTrue(alice.sendDm(bob, "after the quiet"))
            val read = readsOverTheRelay(alice, bob, "after the quiet", timeoutMs = MeshLab.AWAIT_MS)
            // Our `pqkeys` wrapper from a round already running at the drop may land (§11's one minute: the lab marks its count
            // when `status()` settles, before the worker adopts); a chat, a ✓✓ or a re-seal never does.
            val dark = droppedPushes(spool, pushes, dropped, keys).filterNot { ":${FrameType.PQKEYS} " in it }
            val tables = "${tableOf(alice)}\n${tableOf(bob)}"
            assertTrue("pushed into a dropped scope after the send: $dark\n$tables", dark.isEmpty())
            assertEquals("bob read it over the relay: the edge is gone\n$tables", false, read)
            val atLink = spool.pushedInto.size
            lab.link(alice, bob)
            lab.assertConverged(listOf(alice, bob), atLeast = 6, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(alice, bob))
            val radio = droppedPushes(spool, atLink, dropped, keys).filterNot { ":${FrameType.PQKEYS} " in it }
            assertTrue("pushed into a dropped scope once the radio met: $radio\n${tableOf(alice)}\n${tableOf(bob)}", radio.isEmpty())
        }

    /**
     * A picture sent as a session drops, on a relay whose store takes new scopes: Alice writes Bob a DM with a picture at the
     * drop itself, before either table has re-derived. Once the table that drops the session is published, nothing more
     * goes into the dropped session's scope, neither the frame nor a chunk; the live scope holds the picture.
     *
     * Oracle: no `push` and no `aput` into a dropped scope after both tables settle; a chunk of the picture in a scope Alice
     * still lists; Bob reads it over the relay and the pair converges.
     */
    @Test
    fun aPictureSentAsASessionDropsGoesIntoTheLiveScopeAlone() =
        runBlocking {
            val spool = lab.agingSpool()
            val (alice, bob) = declaredBehindAFullStore(spool, full = false)
            val before = listOf(alice, bob).associateWith { dmScopesOf(it) }
            quietUntilTheFirstSessionDrops(alice, bob)
            val atDrop = "${setDump(alice, bob)}\n${setDump(bob, alice)}"
            val picture = Random(57).nextBytes(PICTURE_BYTES)
            assertTrue(alice.sendImage(picture, "a picture at the drop", to = bob))
            awaitTablesSettled(alice, bob)
            val pushMark = spool.pushedInto.size
            val aputMark = spool.aputsInto.size
            val dropped = before.flatMap { (x, scopes) -> scopes - dmScopesOf(x) }.toSet()
            assertTrue("nothing left either table: $before", dropped.isNotEmpty())
            val hash = checkNotNull(alice.attachmentHash(alice.dmWith(bob), alice.ownMessageId(alice.dmWith(bob), "a picture at the drop")))
            assertTrue(
                "bob never got the picture over the relay\n${tableOf(alice)}\n${tableOf(bob)}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    if (bob.holdsBlob(hash)) 1 else 0
                },
            )
            val pushes =
                spool.pushedInto
                    .toList()
                    .drop(pushMark)
                    .filter { it.first in dropped }
                    .map { it.first.take(8) }
            val chunks =
                spool.aputsInto
                    .toList()
                    .drop(aputMark)
                    .filter { it.first in dropped }
                    .map { it.first.take(8) }
            assertTrue("pushed into a dropped scope once the table dropped it: $pushes", pushes.isEmpty())
            assertTrue("a chunk went into a dropped scope once the table dropped it: $chunks", chunks.isEmpty())
            val live = dmScopesOf(alice)
            assertTrue("no chunk of it in a live scope: ${spool.aputsInto}", spool.aputsInto.any { it.first in live })
            try {
                lab.assertConverged(
                    listOf(alice, bob),
                    atLeast = 6,
                    timeoutMs = MeshLab.SPOOL_AWAIT_MS,
                    conversation = dmThreadOf(alice, bob),
                )
            } catch (e: AssertionError) {
                throw AssertionError("${e.message}\nat the drop:\n$atDrop\nat the end:\n${setDump(alice, bob)}\n${setDump(bob, alice)}", e)
            }
        }

    /**
     * The declaration mode's start: the store takes no new scope; Alice declares a loss, Bob hears it through S's scope and
     * writes under D, Alice reads it, confirms D and writes back under it twice.
     */
    private suspend fun declaredBehindAFullStore(
        spool: FakeSpool,
        // False keeps the store open: the declared session's scope is made at the relay as any is.
        full: Boolean = true,
    ): Pair<LabNode, LabNode> {
        val (alice, bob) = partedPair(spool, postQuantum = true)
        if (full) spool.freezeScopes()
        assertEquals(null, alice.resetSession(bob))
        writesOver(bob, alice, "bob after the loss")
        // Until D confirms, every frame of Alice's under it carries the init, and §7 ages S only on an init-less one: the
        // DM she writes once it has confirmed is the one that starts S ageing on Bob's side.
        assertTrue(
            "alice never confirmed her declaration\n${lab.report(listOf(alice, bob))}",
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) { if (alice.sessionSetWith(bob)?.set?.declared == null) 1 else 0 },
        )
        writesOver(alice, bob, "alice after the loss")
        writesOver(alice, bob, "alice once it confirmed")
        return alice to bob
    }

    // What the relay took into a scope of [dropped] since its [from]th push: the scope's hex prefix and the frame, opened
    // with [keys] where the scope's are known.
    private fun droppedPushes(
        spool: FakeSpool,
        from: Int,
        dropped: Set<String>,
        keys: Map<String, Pair<ByteArray, ScopeCrypto.SealKeys>>,
    ): List<String> =
        spool.pushedInto
            .toList()
            .drop(from)
            .filter { it.first in dropped }
            .map { (scope, blob) ->
                val frame =
                    keys[scope]?.let { (id, sealKeys) ->
                        spool.pushedData[blob]?.let { data ->
                            runCatching { ScopeCrypto.open(sealKeys, id, data) }.getOrNull()?.let { WireCodec.decodeEnvelope(it.signed) }
                        }
                    }
                "${scope.take(8)}:${frame?.let { "${it.type} ${it.id} from ${it.senderId.take(6)} at ${it.sentAt}" }}"
            }

    /**
     * Waits, with no relay refresh, until each side lists exactly the DM scopes of the sessions it still holds with the other:
     * the same scopes, not just as many, so a table that still lists a dropped scope while missing a new one isn't settled.
     */
    private suspend fun awaitTablesSettled(
        a: LabNode,
        b: LabNode,
    ) {
        val settled =
            lab.tryAwait(2, timeoutMs = MeshLab.AWAIT_MS) {
                listOf(a to b, b to a).count { (x, y) -> dmScopesOf(x) == heldScopesOf(x, y) }
            }
        assertTrue("a dropped session's scope stayed listed\n${tableOf(a)}\n${tableOf(b)}", settled)
    }

    // The DM scopes of the sessions [x] holds with [y], by hex: what a settled table lists.
    private suspend fun heldScopesOf(
        x: LabNode,
        y: LabNode,
    ): Set<String> = x.dmExportRoots(y).mapTo(HashSet()) { hex(ScopeCrypto.dmScopeId(it, x.nodeId, y.nodeId)) }

    // Diagnosis: [x]'s set with [y], session by session (id, kind, state, ours, flagged, added, last activity, ageing), the
    // declaration and the dropped list.
    private suspend fun setDump(
        x: LabNode,
        y: LabNode,
    ): String {
        val set = x.sessionSetWith(y)?.set ?: return "${x.name}: no set"
        val sessions =
            set.sessions.joinToString("\n    ") {
                "${hex(it.id.toByteArray()).take(8)} ${it.kind}/${it.state} ours=${it.ours} flagged=${it.flagged} " +
                    "added=${it.addedAt} active=${it.lastActivityAt} aging=${it.agingSince} heardLoss=${it.heardLoss}"
            }
        val dropped = set.dropped.joinToString { "${hex(it.id.toByteArray()).take(8)}/${it.reason}@${it.droppedAt}" }
        return "${x.name}: declared=${set.declared?.let { hex(it.toByteArray()).take(8) }} lossAt=${set.lossDeclaredAt}" +
            " owed=${set.owedDeclaration}\n    $sessions\n  dropped: $dropped"
    }

    // The non-pair DM scopes [x] lists, by hex.
    private fun dmScopesOf(x: LabNode): Set<String> =
        x.manager
            .spoolStatus()
            .flatMap { it.scopes }
            .filter { !it.pair }
            .mapTo(HashSet()) { it.scopeHex }

    /**
     * At a non-crossing start. The store takes no new scope; the classical pair goes post-quantum apart, Alice writes first
     * under her new session, Bob reads it, and each writes once more under it. Each then holds the classical session ageing,
     * drops it after the quiet, and Alice's next DM is dark over the relay until the radio.
     */
    @Test
    fun aStartBehindAFullStoreIsDarkOverTheRelayOnceTheFirstSessionDrops() =
        runBlocking {
            val spool = lab.agingSpool()
            val (alice, bob) = partedPair(spool, postQuantum = false)
            spool.freezeScopes()
            lab.goPostQuantum(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion(), timeoutMs = MeshLab.SPOOL_AWAIT_MS)
            lab.awaitPinned(alice, bob, bob.publishedVersion(), timeoutMs = MeshLab.SPOOL_AWAIT_MS)
            writesOver(alice, bob, "alice starts")
            writesOver(bob, alice, "bob under the start")
            writesOver(alice, bob, "alice under the start")
            quietUntilTheFirstSessionDrops(alice, bob)
            darkUntilTheRadio(spool, alice, bob, atLeast = 6)
        }

    private companion object {
        // A picture of a few chunks, so a run can be cut partway.
        const val PICTURE_BYTES = 100_000

        // Past §7's 48 h drop after the frame under the new session opened.
        const val QUIET_MS = 49L * 60 * 60_000L
    }
}

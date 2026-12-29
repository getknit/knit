package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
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

/**
 * A set pair holding three sessions on one relay (the session-set contract §11): a crossing by radio leaves two, and a
 * declaration over the relay adds the third. Each side pushes every frame of its own into every scope it holds with the
 * peer, the original beside its re-seal, and a frame in three scopes is pulled once.
 */
@RunWith(RobolectricTestRunner::class)
class SessionFanOutLabTest {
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

    /** One blob of [author]'s in one of the pair's scopes: the scope, the blob id, and the frame inside. */
    private class Placed(
        val scopeHex: String,
        val blobId: String,
        val id: String,
        val type: String,
        val init: Boolean,
    )

    /** Every blob [spool] took into the scopes [author] holds with [peer] that opens to a frame [author] wrote. */
    private suspend fun ownBlobs(
        author: LabNode,
        peer: LabNode,
        spool: FakeSpool,
    ): List<Placed> =
        author.dmExportRoots(peer).flatMap { root ->
            val scopeId = ScopeCrypto.dmScopeId(root, author.nodeId, peer.nodeId)
            val keys = ScopeCrypto.dmSealKeys(root, author.nodeId, peer.nodeId)
            spool.pushedTo(hex(scopeId)).toSet().mapNotNull { blobId ->
                val data = spool.pushedData[blobId] ?: return@mapNotNull null
                val opened = runCatching { ScopeCrypto.open(keys, scopeId, data) }.getOrNull() ?: return@mapNotNull null
                val wire = WireEnvelope(sig = opened.sig, signed = opened.signed)
                val env = WireCodec.decodeEnvelope(opened.signed) ?: return@mapNotNull null
                if (env.senderId != author.nodeId) return@mapNotNull null
                Placed(hex(scopeId), blobId, env.id, env.type, wire.initKind() != null)
            }
        }

    /** The frame [author] sealed into one of the scopes it holds with [peer], from the relay's copy [data], or null. */
    private fun openedFrom(
        author: LabNode,
        peer: LabNode,
        roots: List<ByteArray>,
        data: ByteArray,
    ): RelayEnvelope? =
        roots.firstNotNullOfOrNull { root ->
            val scopeId = ScopeCrypto.dmScopeId(root, author.nodeId, peer.nodeId)
            runCatching { ScopeCrypto.open(ScopeCrypto.dmSealKeys(root, author.nodeId, peer.nodeId), scopeId, data) }
                .getOrNull()
                ?.let { WireCodec.decodeEnvelope(it.signed) }
        }

    /** How many blobs of [author]'s frame [id] each scope it holds with [peer] has, by scope hex prefix. */
    private suspend fun besideOf(
        author: LabNode,
        peer: LabNode,
        spool: FakeSpool,
        id: String,
    ): Map<String, Int> =
        ownBlobs(author, peer, spool)
            .filter { it.id == id }
            .groupingBy { it.scopeHex.take(8) }
            .eachCount()

    /** The frame ids of [author]'s in each scope it holds with [peer], by scope. */
    private suspend fun idsByScope(
        author: LabNode,
        peer: LabNode,
        spool: FakeSpool,
    ): Map<String, Set<String>> {
        val scopes = author.dmExportRoots(peer).map { hex(ScopeCrypto.dmScopeId(it, author.nodeId, peer.nodeId)) }
        val blobs = ownBlobs(author, peer, spool).groupBy({ it.scopeHex }, { it.id })
        return scopes.associateWith { blobs[it].orEmpty().toSet() }
    }

    /** Waits until [author] holds [sessions] sessions with [peer] and every scope of them carries the same frames of its own. */
    private suspend fun awaitFannedOut(
        author: LabNode,
        peer: LabNode,
        spool: FakeSpool,
        sessions: Int,
    ) {
        val even =
            lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                author.manager.refreshRelays()
                val byScope = idsByScope(author, peer, spool)
                if (byScope.size >= sessions && byScope.values.toSet().size == 1 && byScope.values.first().isNotEmpty()) 1 else 0
            }
        assertTrue(
            "${author.name}'s frames never reached every scope: ${idsByScope(author, peer, spool).mapValues { it.value.size }}",
            even,
        )
    }

    /**
     * Alice and Bob cross by radio, part, and Alice declares a loss over the relay while a DM of hers is unacked, so it is
     * re-sealed under the declaration. Bob hears the loss and both write again.
     *
     * Oracle: each holds three sessions with the other, and every scope of them carries every frame of its own (Alice's DMs,
     * her declaration's init, her profile and her `pqkeys`; Bob's DMs and ✓✓); Alice's unacked DM sits in a scope beside its
     * re-seal; Bob pulls a frame of Alice's written after the third session at most once, not once a scope; the pair
     * converges.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun everyOwnFrameGoesIntoEveryScopeOfAPairHoldingThreeSessions() =
        runBlocking {
            val spool = FakeSpool()
            val alice = lab.pqNode("alice", spool).apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob", spool).apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())

            // A crossing by radio: both write first while neither hears the other.
            alice.transport.hold(bob.transport)
            bob.transport.hold(alice.transport)
            assertTrue(alice.sendDm(bob, "alice opens"))
            assertTrue(bob.sendDm(alice, "bob opens"))
            alice.transport.release(bob.transport)
            bob.transport.release(alice.transport)
            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
            lab.unlink(alice, bob)
            lab.awaitDmScope(alice, bob)
            lab.awaitDmScope(bob, alice)

            // A DM of Alice's that reaches the relay while Bob is off it: unacked when she declares, and in its scope before
            // the declaration re-seals it, so the relay holds the original beside its re-seal.
            lab.leaveRelay(bob)
            assertTrue(alice.sendDm(bob, "unacked at the loss"))
            val unackedId = alice.ownMessageId(alice.dmWith(bob), "unacked at the loss")
            assertTrue(
                "alice's DM never reached its scope",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    ownBlobs(alice, bob, spool).count { it.id == unackedId }
                },
            )
            assertEquals(null, alice.resetSession(bob))
            // Bob's ✓✓ for it stays at the relay until Alice's declaration has confirmed, so the DM is unacked then and the
            // confirmation's re-seal run seals it again. Everything else of his goes as it comes: his DMs, his profile.
            bob.holdRelayPushes()
            lab.rejoinRelay(bob)
            val bobsDms = HashSet<String>()
            val releaseAllButReceipts =
                suspend {
                    val roots = bob.dmExportRoots(alice)
                    spool.releasePushes(bob.name) { _, data ->
                        val env = openedFrom(bob, alice, roots, data)
                        env != null && (env.type != FrameType.CHAT || env.id in bobsDms)
                    }
                }
            assertTrue(
                "bob never heard alice's loss\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    releaseAllButReceipts()
                    if (bob.metrics.keys().dmLossesHeard >= 1) 1 else 0
                },
            )
            assertTrue(bob.sendDm(alice, "bob after the loss"))
            bobsDms += bob.ownMessageId(bob.dmWith(alice), "bob after the loss")
            assertTrue(
                "alice never confirmed her declaration\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    bob.manager.refreshRelays()
                    releaseAllButReceipts()
                    alice.manager.refreshRelays()
                    if (alice.count(bob, "bob after the loss") == 1 && alice.sessionSetWith(bob)?.set?.declared == null) 1 else 0
                },
            )
            // The confirmation's re-seal reaches the relay beside the original before Bob's ✓✓ is let go.
            assertTrue(
                "alice's unacked DM was never sealed again beside its original: ${besideOf(alice, bob, spool, unackedId)}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    if (besideOf(alice, bob, spool, unackedId).values.any { it >= 2 }) 1 else 0
                },
            )
            bob.releaseRelayPushes()
            assertTrue("alice holds three sessions with bob", checkNotNull(alice.sessionSetWith(bob)).set.sessions.size >= 3)
            assertTrue("bob holds three sessions with alice", checkNotNull(bob.sessionSetWith(alice)).set.sessions.size >= 3)

            // A frame of Alice's written now goes into all three scopes; Bob pulls it once.
            assertTrue(alice.sendDm(bob, "alice in three scopes"))
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                alice.manager.refreshRelays()
                bob.manager.refreshRelays()
                bob.count(alice, "alice in three scopes")
            }
            awaitFannedOut(alice, bob, spool, sessions = 3)
            awaitFannedOut(bob, alice, spool, sessions = 3)

            val aliceBlobs = ownBlobs(alice, bob, spool)
            // Under a standing declaration every DM carries the declaration's init (revision 41): a DM is a chat, init or not.
            val kinds = aliceBlobs.mapTo(HashSet()) { it.type } + aliceBlobs.filter { it.init }.map { "init" }
            for (kind in listOf(FrameType.CHAT, "init", FrameType.PROFILE, FrameType.PQKEYS)) {
                assertTrue("no $kind of alice's in her scopes: $kinds", kind in kinds)
            }
            assertTrue(
                "alice's unacked DM never sat beside its re-seal: " +
                    aliceBlobs.filter { it.id == unackedId }.map { "${it.scopeHex.take(8)}/${it.blobId.take(8)}" } +
                    " of ${aliceBlobs.size} blobs in ${aliceBlobs.mapTo(HashSet()) { it.scopeHex }.size} scope(s)",
                aliceBlobs
                    .filter { it.id == unackedId }
                    .groupBy { it.scopeHex }
                    .values
                    .any { it.size >= 2 },
            )
            val threeScoped = alice.ownMessageId(alice.dmWith(bob), "alice in three scopes")
            val blobs = aliceBlobs.filter { it.id == threeScoped }
            assertEquals("in each of the three scopes", 3, blobs.mapTo(HashSet()) { it.scopeHex }.size)
            // Once at most, not once a scope: on the relay with all three subscribed, Bob is handed it by the live event and
            // pulls none; a pull is his only when an event missed, and then one.
            val pulls = blobs.sumOf { spool.pullsBy(bob.name, it.blobId) }
            assertTrue("bob pulled it $pulls times, once a scope", pulls <= 1)

            lab.assertConverged(listOf(alice, bob), atLeast = 5, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(alice, bob))
        }
}

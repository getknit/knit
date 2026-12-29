package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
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
 * A set pair that meets only on a relay whose `sub` records carry at most two entries (the session-set contract §11 under a
 * cap; revisions 110, 116 and 118). Alice declares a loss while Bob, whose pushes the relay keeps back, hasn't heard it.
 */
@RunWith(RobolectricTestRunner::class)
class CappedRelayDeclarationLabTest {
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

    /** Alice and Bob, a set pair that met on the radio and then parted, each on [spool]. */
    private suspend fun setPairOnTheRelay(spool: FakeSpool): Pair<LabNode, LabNode> {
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
        lab.unlink(alice, bob)
        lab.awaitDmScope(alice, bob)
        lab.awaitDmScope(bob, alice)
        return alice to bob
    }

    /** The scope a pair's export [root] derives, hex. */
    private fun scopeHex(
        root: ByteArray,
        a: LabNode,
        b: LabNode,
    ): String = hex(ScopeCrypto.dmScopeId(root, a.nodeId, b.nodeId))

    /** The envelope id [data] opens to in the pair's scope of [root], or null when those keys don't open it. */
    private fun idIn(
        root: ByteArray,
        a: LabNode,
        b: LabNode,
        data: ByteArray,
    ): String? = envelopeIn(root, a, b, data)?.id

    /** The envelope [data] opens to in the pair's scope of [root], or null when those keys don't open it. */
    private fun envelopeIn(
        root: ByteArray,
        a: LabNode,
        b: LabNode,
        data: ByteArray,
    ): RelayEnvelope? =
        runCatching {
            ScopeCrypto.open(
                ScopeCrypto.dmSealKeys(root, a.nodeId, b.nodeId),
                ScopeCrypto.dmScopeId(root, a.nodeId, b.nodeId),
                data,
            )
        }.getOrNull()
            ?.let { WireCodec.decodeEnvelope(it.signed) }

    /** The blobs of [scopeHex] that open, under [root]'s keys, to a flagged frame of [author]'s: its declaration. */
    private fun FakeSpool.declarationsIn(
        scopeHex: String,
        root: ByteArray,
        a: LabNode,
        b: LabNode,
        author: LabNode,
    ): List<String> {
        val id = ScopeCrypto.dmScopeId(root, a.nodeId, b.nodeId)
        val keys = ScopeCrypto.dmSealKeys(root, a.nodeId, b.nodeId)
        return pushedTo(scopeHex).filter { blob ->
            val data = pushedData[blob] ?: return@filter false
            val opened = runCatching { ScopeCrypto.open(keys, id, data) }.getOrNull() ?: return@filter false
            WireEnvelope(sig = opened.sig, signed = opened.signed).isFlaggedFrom(author)
        }
    }

    /**
     * Alice declares D over S, the session both sent under, while the relay keeps Bob's pushes back: Bob's ✓✓ for her last DM,
     * pushed into S's scope, among them (sealed under S unless the start-up race let Bob answer under a session of his own).
     * Bob hears D from S's scope, the one he holds, and writes under D. The relay lets that DM's copy in D's scope through
     * first, so Alice confirms D; then the rest, and the ✓✓ opens late at Alice.
     *
     * Oracle: the declaration reached Bob through S's scope; Alice confirmed D from Bob's DM in D's scope alone; once the
     * S-era frames follow, the ✓✓ among them opens late at Alice as a first verdict under the session Bob sealed it under
     * (S, unless the start-up race had Bob answer under his own first), its last open past the open order before; the pair
     * converges.
     */
    @Test
    @Suppress("LongMethod") // one end-to-end order, its steps in sequence
    fun aDeclarationOverACappedRelayReachesThePeerThroughTheSharedScope() =
        runBlocking {
            val spool = FakeSpool(maxScopes = 2)
            val (alice, bob) = setPairOnTheRelay(spool)
            // S: Alice's unit anchor, the session she last heard Bob under, which Bob holds.
            val s = checkNotNull(alice.unitAnchorRoot(bob)) { "alice exports no anchor for bob" }
            val sHex = scopeHex(s, alice, bob)

            // Bob's pushes are kept back; Alice's next DM reaches him, and his ✓✓ for it waits at the relay.
            bob.holdRelayPushes()
            assertTrue(alice.sendDm(bob, "before the loss"))
            lab.await(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                bob.manager.refreshRelays()
                bob.count(alice, "before the loss")
            }
            // Bob's ✓✓ for it, named from his own receipt ledger (read now: a later re-answer overwrites the entry), once the
            // relay keeps it back. It is sealed under whichever session Bob answered under, not always S, so it is looked for
            // under every session he exports. The S-era frames are what he pushed into S's scope plus that ✓✓; every copy of
            // them waits to the end.
            val dmId = bob.decrypted(bob.dmWith(alice)).first { it.second == "before the loss" }.first
            var receipt: Pair<String, Long>? = null
            assertTrue(
                "bob's ✓✓ never reached the relay",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    receipt = bob.dmReceiptOf(alice, dmId)
                    val id = receipt?.first
                    val roots = bob.dmExportRoots(alice)
                    val held =
                        spool.heldPushesOf(bob.name).mapNotNull { (_, data) ->
                            roots.firstNotNullOfOrNull { r -> idIn(r, alice, bob, data) }
                        }
                    if (id != null && id in held) 1 else 0
                },
            )
            val (receiptId, receiptTag) = checkNotNull(receipt)
            val sEra = spool.heldPushesOf(bob.name).mapNotNullTo(HashSet()) { (_, data) -> idIn(s, alice, bob, data) } + receiptId
            val sealedUnder = SessionId.ofRootTag(receiptTag).toString()

            val before = bob.dmExportRoots(alice)
            // Alice declares D; Bob hears it from S's scope.
            assertEquals(null, alice.resetSession(bob))
            assertTrue(
                "bob never heard alice's loss\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    if (bob.metrics.keys().dmLossesHeard >= 1) 1 else 0
                },
            )
            // The declaration sits in S's scope, one Bob held before it: the only kind of scope it could reach him through,
            // since D's own is derived from the declaration. A live event or a pull, either way from there.
            assertTrue(
                "the declaration is in S's scope",
                lab.tryAwait(
                    1,
                    timeoutMs = MeshLab.SPOOL_AWAIT_MS,
                ) { if (spool.declarationsIn(sHex, s, alice, bob, alice).isNotEmpty()) 1 else 0 },
            )
            assertTrue("bob held S before", before.any { it.contentEquals(s) })

            // Bob writes under D; his pushes but the S-era ones go through, and Alice confirms D.
            assertTrue(bob.sendDm(alice, "after the loss"))
            // D: the session Bob added from the declaration, the one his export didn't hold before.
            val d =
                checkNotNull(bob.dmExportRoots(alice).firstOrNull { root -> before.none { it.contentEquals(root) } }) {
                    "bob added no session"
                }
            val dHex = scopeHex(d, alice, bob)
            // Everything but the S-era frames: those are fanned into D's scope too, and wait to the end.
            val notSEra = { scopeHex: String, data: ByteArray ->
                val id = if (scopeHex == dHex) idIn(d, alice, bob, data) else idIn(s, alice, bob, data)
                id != null && id !in sEra
            }
            assertTrue(
                "alice never confirmed her declaration\n${lab.report(listOf(alice, bob))}",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    spool.releasePushes(bob.name, notSEra)
                    alice.manager.refreshRelays()
                    bob.manager.refreshRelays()
                    if (alice.count(bob, "after the loss") == 1 && alice.sessionSetWith(bob)?.set?.declared == null) 1 else 0
                },
            )

            // Whatever else Bob wrote under D since goes too, and is taken; then the S-era frames, last.
            spool.releasePushes(bob.name, notSEra)
            // Alice's open order before the S-era frames go, read once what the frames released so far opened has settled:
            // the same across two polls with a pull between them.
            var settled: Long? = null
            assertTrue(
                "alice's open order never settled",
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    val now = alice.openSeqWith(bob)
                    val steady = now != null && now == settled
                    settled = now
                    if (steady) 1 else 0
                },
            )
            val seqBefore = checkNotNull(settled) { "alice opened nothing from bob" }
            // The S-era frames, released last: the ✓✓ opens late at Alice, a first verdict under the session it was sealed under.
            bob.releaseRelayPushes()
            assertTrue("every held push went out", spool.heldPushesOf(bob.name).isEmpty())
            var last: Long? = null
            val opened =
                lab.tryAwait(1, timeoutMs = MeshLab.SPOOL_AWAIT_MS) {
                    alice.manager.refreshRelays()
                    last = alice.lastOpenSeqOfSession(bob, sealedUnder)
                    if ((last ?: -1) > seqBefore) 1 else 0
                }
            assertTrue("the late ✓✓ never opened as a first verdict: $last, open order before it $seqBefore", opened)
            lab.assertConverged(listOf(alice, bob), atLeast = 4, timeoutMs = MeshLab.SPOOL_AWAIT_MS, conversation = dmThreadOf(alice, bob))
        }
}

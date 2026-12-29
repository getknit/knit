package app.getknit.knit.mesh.lab

import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.WireCodec
import app.getknit.knit.mesh.protocol.WireEnvelope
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
 * A declaration is minted only on a frame id that has never gone out (the session-set contract §6, revision 168): a
 * re-send keeps its DM's id, and every carrier keeps the first copy it stored under an id, so an init minted on a re-send
 * could reach nobody. A re-send whose start would be flagged mints the declaration first, in a ctl-1 frame of its own.
 */
@RunWith(RobolectricTestRunner::class)
class ResendDeclarationLabTest {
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
     * Alice's declaration stands while Bob is away, and her DM goes out under it. Bob's prekeys move on and Alice pins them
     * over a link that carries none of her chat frames. She re-seals the DM: since revision 175 her declared session stays
     * the only candidate, so the re-send rides it and nothing is minted (before, its start was flagged and declared anew in a
     * frame of its own, revision 168).
     *
     * Oracle: among the frames the link ate, the DM's re-send carries her standing declaration's init. Once the link is clean
     * and custody re-serves, Bob adds that declaration before Alice writes anything new, and the pair converges with a DM
     * each way.
     */
    @Test
    fun aReSendAfterThePeersPrekeysMoveRidesTheStandingDeclaration() =
        runBlocking {
            val alice = lab.pqNode("alice").apply { setDisplayName("Alice") }
            val bob = lab.pqNode("bob").apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)
            lab.awaitPinned(bob, alice, alice.publishedVersion())
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            assertTrue(alice.sendDm(bob, "alice opens"))
            assertTrue(bob.sendDm(alice, "bob answers"))
            lab.assertConverged(listOf(alice, bob), atLeast = 2, conversation = dmThreadOf(alice, bob))
            assertTrue("in the set", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)

            // Apart: Alice declares, and her DM goes out under the declaration.
            lab.unlink(alice, bob)
            assertNull("alice's declaration went out", alice.resetSession(bob))
            val first = checkNotNull(alice.sessionSetWith(bob)?.set?.declared) { "alice declared nothing" }
            assertTrue(alice.sendDm(bob, "while apart"))
            val dmId = alice.ownMessageId(alice.dmWith(bob), "while apart")

            // Bob's prekeys move on; Alice pins them over a link that loses every chat frame of hers.
            val before = checkNotNull(alice.pinned(bob.nodeId)?.prekeyId)
            bob.rotatePrekeysNow()
            // Armed before the link-up's own sends, so the digest exchange can't hand Bob her frames either.
            lab.link(alice, bob) {
                alice.transport.lossy(bob.transport) { wire ->
                    WireCodec.decodeEnvelope(wire.signed)?.let { it.type == FrameType.CHAT && it.senderId == alice.nodeId } == true
                }
            }
            lab.awaitPinned(alice, bob, bob.publishedVersion())
            lab.await(1) { if ((alice.pinned(bob.nodeId)?.prekeyId ?: 0) > before) 1 else 0 }

            // The DM's first copy, sealed apart under the same id and init, is served through the filter at the link-up: it is
            // among the lost before the re-seal, and a later re-serve of it has the same bytes.
            lab.await(1) { if (alice.transport.lost.any { it.idIs(dmId) }) 1 else 0 }
            val firstCopies =
                alice.transport.lost
                    .filter { it.idIs(dmId) }
                    .map { it.signed }
            val lostBefore = alice.transport.lost.size
            alice.manager.resealRecentDmsTo(bob.nodeId)
            val declared = checkNotNull(alice.sessionSetWith(bob)?.set?.declared) { "alice's declaration ended" }
            assertEquals("the re-send rides the standing declaration", first, declared)
            val declaredInit =
                checkNotNull(
                    alice
                        .sessionSetWith(bob)
                        ?.keys
                        ?.get(declared)
                        ?.initEphPub,
                ) { "no init for $declared" }
            reSentUnder(alice, dmId, declaredInit, firstCopies, lostBefore)

            // A clean link: custody re-serves. Bob adds the standing declaration from whichever of its frames arrives.
            alice.transport.lossy(bob.transport)
            lab.unlink(alice, bob)
            lab.link(alice, bob)
            val added = lab.tryAwait(1) { if (bob.sessionSetWith(alice)?.set?.session(declared) != null) 1 else 0 }
            assertTrue("bob never added alice's new declaration\n${lab.report(listOf(alice, bob))}", added)

            assertTrue(bob.sendDm(alice, "bob after"))
            assertTrue(alice.sendDm(bob, "alice after"))
            lab.assertConverged(listOf(alice, bob), atLeast = 5, conversation = dmThreadOf(alice, bob))
        }

    /**
     * What the link ate from [alice] after the re-seal, by id: the floods land on the pipe after the re-seal returns. The DM's
     * first copy ([firstCopies], same id and init) is already among the lost, so only a new seal of [dmId] lost since
     * [lostBefore] counts, and it carries the standing declaration's init, [declaredInit].
     */
    private suspend fun reSentUnder(
        alice: LabNode,
        dmId: String,
        declaredInit: ByteArray,
        firstCopies: List<ByteArray>,
        lostBefore: Int,
    ) {
        val carriesIt = { wire: WireEnvelope ->
            val init = wire.header()?.init
            wire.isReRootFrom(alice) && init != null && init.eph.contentEquals(declaredInit)
        }
        val isResent = { wire: WireEnvelope -> wire.idIs(dmId) && firstCopies.none { it.contentEquals(wire.signed) } }
        val lostSince = { alice.transport.lost.drop(lostBefore) }
        val resent = lab.tryAwait(1) { if (lostSince().any { carriesIt(it) && isResent(it) }) 1 else 0 }
        assertTrue(
            "alice's re-send of $dmId didn't carry her standing declaration; after the re-seal the link ate " +
                lostSince().map { "${WireCodec.decodeEnvelope(it.signed)?.id}${if (carriesIt(it)) "*" else ""}" },
            resent,
        )
    }
}

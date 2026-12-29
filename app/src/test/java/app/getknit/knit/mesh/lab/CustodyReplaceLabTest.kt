package app.getknit.knit.mesh.lab

import app.getknit.knit.data.forward.ForwardEntity
import app.getknit.knit.data.forward.ForwardRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A carrier's copy of a DM meets the DM's re-send under the same id (the knit-pair contract `session-set` §6, revision 95,
 * knit-next #400). A set re-send travels on a fresh `sentAt`, and custody keeps the first copy it holds under an id, so
 * copies of one id carry different stamps at different nodes; §6 claims that converges after one extra re-serve. Only a
 * live row holds an id: an expired row the sweep has not reached is replaced in the same write.
 *
 * Alice and Bob are a set pair; Carol carries Alice's DM to Bob while Bob is out of reach, and Bob reaches it only
 * through Carol at the end, so what Carol keeps is what he gets. A lab clock jump never wakes the 10-minute prune, so
 * every expired row here is still in its table.
 */
@RunWith(RobolectricTestRunner::class)
class CustodyReplaceLabTest {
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

    /** The three nodes and the id of the DM Carol carries for Bob. */
    private data class Carried(
        val alice: LabNode,
        val bob: LabNode,
        val carol: LabNode,
        val dmId: String,
    )

    /** The live custody row under [id] on this node, or null: what `ForwardStore.has` reads (#400). */
    private suspend fun LabNode.liveRow(id: String): ForwardEntity? = db.forwardDao().liveRow(id, now())

    /** Frames this node handed [to] under [id], each line "#seq <receiver> <type> <id> …" one delivered write. */
    private fun LabNode.copiesTo(
        to: LabNode,
        id: String,
    ): Int =
        transport.sent.count { line ->
            val cols = line.split(' ')
            cols.getOrNull(3) == id && to.nodeId.startsWith(cols[1])
        }

    /**
     * Alice and Bob meet, enter the session set and part; Carol stays linked to Alice alone. Alice then writes Bob a DM,
     * which Carol custodies and Bob never gets.
     */
    private suspend fun carolCarriesAlicesDm(): Carried {
        val alice = lab.pqNode("alice").apply { setDisplayName("Alice") }
        val bob = lab.pqNode("bob").apply { setDisplayName("Bob") }
        val carol = lab.pqNode("carol").apply { setDisplayName("Carol") }
        lab.link(alice, bob)
        lab.link(alice, carol)
        lab.awaitAcquainted(alice, bob, carol)
        lab.befriend(alice, bob)
        lab.awaitPinned(bob, alice, alice.publishedVersion())
        lab.awaitPinned(alice, bob, bob.publishedVersion())
        assertTrue(alice.sendDm(bob, "alice opens"))
        assertTrue(bob.sendDm(alice, "bob answers"))
        lab.assertConverged(listOf(alice, bob), atLeast = 2, carriers = listOf(carol), conversation = dmThreadOf(alice, bob))
        assertTrue("in the set", alice.sessionSetWith(bob) != null && bob.sessionSetWith(alice) != null)
        lab.unlink(alice, bob)

        assertTrue(alice.sendDm(bob, TEXT))
        val dmId = alice.ownMessageId(alice.dmWith(bob), TEXT)
        assertTrue(
            "carol never custodied alice's dm\n${lab.report(listOf(alice, carol))}",
            lab.tryAwait(1) { if (carol.liveRow(dmId) != null) 1 else 0 },
        )
        return Carried(alice, bob, carol, dmId)
    }

    /**
     * Leg 1: Carol's copy is past its expiry and unswept when Alice's re-send reaches her. She stores it in place of the
     * expired row: the id is held again, on the re-send's own stamp and expiry, the same bytes as Alice's own copy. Bob
     * then meets Carol alone and the three converge.
     */
    @Test
    fun anExpiredUnsweptCarrierRowIsReplacedByTheReSend() =
        runBlocking {
            val carried = carolCarriesAlicesDm()
            val (alice, bob, carol) = carried
            val dmId = carried.dmId
            val old = checkNotNull(carol.liveRow(dmId))

            lab.clock.advance(old.expiresAt - lab.clock.now() + MINUTE_MS)
            assertTrue("the expired row is still in carol's table", carol.db.forwardDao().exists(dmId))
            assertFalse("and not held", carol.db.forwardDao().isLive(dmId, carol.now()))
            assertEquals(0, bob.count(alice, TEXT))

            alice.manager.resealRecentDmsTo(bob.nodeId)
            assertTrue(
                "carol never stored the re-send over her expired row: row ${carol.liveRow(dmId)}, alice handed her " +
                    "${alice.copiesTo(carol, dmId)} copies\n${lab.report(listOf(alice, carol))}",
                lab.tryAwait(1) { if ((carol.liveRow(dmId)?.sentAt ?: 0L) > old.sentAt) 1 else 0 },
            )
            val row = checkNotNull(carol.liveRow(dmId))
            assertTrue("held: has(id, now)", carol.db.forwardDao().isLive(dmId, carol.now()) && dmId in carol.custodyIds())
            assertEquals("the re-send's frame-global expiry", row.sentAt + ForwardRepository.DEFAULT_TTL_MS, row.expiresAt)
            assertTrue("a later expiry than the copy it replaced", row.expiresAt > old.expiresAt)
            assertArrayEquals("alice's own copy, byte for byte", alice.custodySig(dmId), carol.custodySig(dmId))
            // The row above is written inside the re-send's delivery, ahead of its relay's scheduling. Until that schedule
            // replaces it, the relay still pending under the id is the first copy's, which went out to nobody but may fire
            // as late as Bob's link: Bob would take the expired bytes, which custody refuses on arrival, and his router
            // would then drop Carol's live copy as seen. A day's jump inside a 150 ms jitter window is the lab's alone.
            withContext(Dispatchers.Default) { carol.transport.awaitInboundDrained() }

            lab.link(bob, carol)
            lab.assertConverged(listOf(alice, bob), atLeast = 3, carriers = listOf(carol), conversation = dmThreadOf(alice, bob))
            assertEquals("one row on bob", 1, bob.count(alice, TEXT))
        }

    /**
     * Leg 2: the re-send reaches Carol five minutes before her copy expires, so she keeps her copy (keep-first), and so
     * does Alice's own store. The re-send's second pass falls due 11 min after it went out, past both copies' expiry, and
     * is the one extra re-serve §6 counts on: past 11 min after the expiry Carol holds the later copy, Alice's own, and Bob,
     * meeting Carol alone, converges with both.
     */
    @Test
    fun aReSendKeptOutByALiveCopyConvergesAfterOneReServe() =
        runBlocking {
            val carried = carolCarriesAlicesDm()
            val (alice, bob, carol) = carried
            val dmId = carried.dmId
            val old = checkNotNull(carol.liveRow(dmId))

            lab.clock.advance(old.expiresAt - lab.clock.now() - BEFORE_EXPIRY_MS)
            val handed = alice.copiesTo(carol, dmId)
            alice.manager.resealRecentDmsTo(bob.nodeId)
            assertTrue(
                "alice's re-send never reached carol\n${lab.report(listOf(alice, carol))}",
                lab.tryAwait(1) { if (alice.copiesTo(carol, dmId) > handed) 1 else 0 },
            )
            withContext(Dispatchers.Default) { carol.transport.awaitInboundDrained() }
            assertEquals("keep-first: carol's live copy stays", old.sentAt, carol.liveRow(dmId)?.sentAt)

            // Past 11 min after the old copy's expiry, then the 60 s pass the jump never wakes: the re-send's second pass.
            lab.clock.advance(old.expiresAt - lab.clock.now() + RESERVE_MS)
            alice.reoffer()
            carol.reoffer()
            assertTrue(
                "carol never took the later copy after the old one expired: row ${carol.liveRow(dmId)}, alice holds " +
                    "${alice.liveRow(dmId)}, passes pending ${alice.manager.secondPassesPending(bob.nodeId)}\n" +
                    lab.report(listOf(alice, carol)),
                lab.tryAwait(1) { if ((carol.liveRow(dmId)?.sentAt ?: 0L) > old.sentAt) 1 else 0 },
            )
            assertArrayEquals("alice's own copy, byte for byte", alice.custodySig(dmId), carol.custodySig(dmId))

            lab.link(bob, carol)
            lab.assertConverged(listOf(alice, bob), atLeast = 3, carriers = listOf(carol), conversation = dmThreadOf(alice, bob))
            assertEquals("one row on bob", 1, bob.count(alice, TEXT))
        }

    private companion object {
        const val TEXT = "carried while bob was away"
        const val MINUTE_MS = 60_000L

        /** How long before Carol's copy expires the re-send reaches her: inside §6's 1 to 9 minutes. */
        const val BEFORE_EXPIRY_MS = 5 * MINUTE_MS

        /** Past the expiry by more than §6's "about 11 minutes" of mismatch (the second pass's `SECOND_PASS_MS`). */
        const val RESERVE_MS = 12 * MINUTE_MS
    }
}

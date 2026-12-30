package app.getknit.knit.mesh

import app.getknit.knit.data.message.HeldResealEntity
import app.getknit.knit.data.message.HeldResealSize
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [HeldReseals]: the re-seals kept for the link (#434, ADR 2026-10.dmgw's 2026-12-29 amendment). */
class HeldResealsTest {
    /** `held_reseals`' semantics in memory: one row per (peer, id), removals and marks by the seal they name. */
    private class MemoryStore : HeldReseals.Store {
        val rows = LinkedHashMap<Pair<String, String>, HeldResealEntity>()

        override suspend fun find(
            peerId: String,
            messageId: String,
        ): HeldResealEntity? = rows[peerId to messageId]

        override suspend fun put(row: HeldResealEntity) {
            rows[row.peerId to row.messageId] = row
        }

        override suspend fun rowsOf(peerId: String): List<HeldResealEntity> =
            rows.values.filter { it.peerId == peerId }.sortedBy { it.sealSeq }

        override suspend fun peers(): Set<String> = rows.values.mapTo(HashSet()) { it.peerId }

        override suspend fun sizes(): List<HeldResealSize> =
            rows.values.groupBy { it.peerId }.map { (peer, held) ->
                HeldResealSize(peer, held.size, held.sumOf { (it.sig.size + it.signed.size).toLong() })
            }

        override suspend fun maxSeq(): Long? = rows.values.maxOfOrNull { it.sealSeq }

        override suspend fun remove(
            peerId: String,
            messageId: String,
            sealSeq: Long,
        ) {
            if (rows[peerId to messageId]?.sealSeq == sealSeq) rows.remove(peerId to messageId)
        }

        override suspend fun removePeer(peerId: String) {
            rows.keys.removeAll { it.first == peerId }
        }

        override suspend fun markSent(
            peerId: String,
            messageId: String,
            sealSeq: Long,
            at: Long,
        ) {
            val row = rows[peerId to messageId]?.takeIf { it.sealSeq == sealSeq } ?: return
            rows[peerId to messageId] = row.copy(lastSentAt = at, attempts = row.attempts + 1)
        }
    }

    /** The facts a look reads, each settable, and a switch that makes every read throw. */
    private class Facts : HeldReseals.Facts {
        var blocked = emptySet<String>()
        var acked = emptySet<String>()
        var gone = emptySet<String>()
        var session: HeldReseals.Session = HeldReseals.Session.Classical(ROOT)
        var failing = false

        // One read alone failing: the session read, or the ack read.
        var sessionFails = false
        var ackedFails = false

        override suspend fun blocked(): Set<String> = if (failing) error("unreadable") else blocked

        override suspend fun acked(
            peerId: String,
            ids: Collection<String>,
        ): Set<String> = if (failing || ackedFails) error("unreadable") else ids.filterTo(HashSet()) { it in acked }

        override suspend fun present(
            peerId: String,
            ids: Collection<String>,
        ): Set<String> = if (failing) error("unreadable") else ids.filterTo(HashSet()) { it !in gone }

        override suspend fun session(peerId: String): HeldReseals.Session = if (failing || sessionFails) error("unreadable") else session
    }

    private val store = MemoryStore()
    private val facts = Facts()

    private fun row(
        id: String,
        seq: Long,
        peer: String = BOB,
        sentAt: Long = T0,
        rootTag: Long? = ROOT,
        bytes: Int = 10,
    ) = HeldResealEntity(
        peerId = peer,
        messageId = id,
        rootTag = rootTag,
        envelopeSentAt = sentAt,
        sealSeq = seq,
        heldAt = T0,
        lastSentAt = null,
        attempts = 0,
        sig = ByteArray(0),
        signed = ByteArray(bytes),
    )

    private suspend fun HeldReseals.dueNow(
        now: Long,
        linkUpAt: Long? = null,
        peer: String = BOB,
    ): List<String> = look(peer, now, linked = true, linkUpAt = linkUpAt, facts = facts).map { it.messageId }

    @Test
    fun aNewCopyIsDueAtTheNextLookAndTheFloodIsNoAttempt() =
        runTest {
            val held = HeldReseals(store)
            assertTrue(held.hold(row("m1", 1).copy(lastSentAt = T0, attempts = 3)))
            assertEquals(
                "held with no send recorded",
                null,
                store.rows.values
                    .single()
                    .lastSentAt,
            )
            assertEquals(
                0,
                store.rows.values
                    .single()
                    .attempts,
            )
            assertEquals(listOf("m1"), held.dueNow(T0))
        }

    @Test
    fun onlyANewerSealReplacesTheRow() =
        runTest {
            val held = HeldReseals(store)
            assertTrue(held.hold(row("m1", seq = 5)))
            held.markSent(store.rowsOf(BOB), T0)
            // An older seal of the same id, finishing late (a tick against an inbound reset): never replaces.
            assertFalse(held.hold(row("m1", seq = 4)))
            assertEquals(
                5L,
                store.rows.values
                    .single()
                    .sealSeq,
            )
            assertEquals(
                "the kept row keeps its send",
                1,
                store.rows.values
                    .single()
                    .attempts,
            )
            // A newer seal replaces it, and its back-off starts again.
            assertTrue(held.hold(row("m1", seq = 6)))
            assertEquals(
                6L,
                store.rows.values
                    .single()
                    .sealSeq,
            )
            assertEquals(
                0,
                store.rows.values
                    .single()
                    .attempts,
            )
            // A set peer's copy travels on its seal's stamp: a later stamp wins whatever the order says, an earlier one never.
            assertTrue(held.hold(row("m1", seq = 2, sentAt = T0 + 1)))
            assertFalse(held.hold(row("m1", seq = 9, sentAt = T0)))
            assertEquals(
                2L,
                store.rows.values
                    .single()
                    .sealSeq,
            )
        }

    /**
     * The crypto review's seal-order case: a classical peer's copies all carry the written time, so a tick's copy under the
     * root a reset just ended can carry the later seal order. Judged by the peer's current session, it never displaces the
     * reset's copy under the root that holds, and the reset's copy displaces it whatever the order.
     */
    @Test
    fun aCopyWhoseSessionMovedNeverDisplacesOneWhoseSessionHolds() =
        runTest {
            val held = HeldReseals(store)
            val current = HeldReseals.Session.Classical(ROOT + 1)
            assertTrue(held.hold(row("m1", seq = 1, rootTag = ROOT + 1), current))
            assertFalse("the dead root's later seal loses", held.hold(row("m1", seq = 2, rootTag = ROOT), current))
            assertEquals(
                ROOT + 1,
                store.rows.values
                    .single()
                    .rootTag,
            )
            // The other way: the dead root's copy landed first; the live root's earlier seal displaces it.
            store.rows.clear()
            assertTrue(held.hold(row("m2", seq = 4, rootTag = ROOT), current))
            assertTrue("the live root's earlier seal wins", held.hold(row("m2", seq = 3, rootTag = ROOT + 1), current))
            assertEquals(
                ROOT + 1,
                store.rows.values
                    .single()
                    .rootTag,
            )
        }

    /** A peer that left the set: its set copy's later stamp loses to its classical copy under the root that holds. */
    @Test
    fun aSetCopyOfAPeerThatLeftTheSetNeverDisplacesItsClassicalCopy() =
        runTest {
            val held = HeldReseals(store)
            val classical = HeldReseals.Session.Classical(ROOT)
            assertTrue(held.hold(row("m1", seq = 1, rootTag = ROOT, sentAt = T0), classical))
            assertFalse(held.hold(row("m1", seq = 2, rootTag = 9, sentAt = T0 + 60_000), classical))
            assertEquals(
                ROOT,
                store.rows.values
                    .single()
                    .rootTag,
            )
            // Inside the set the same two copies go the other way: the session that can be sent on wins.
            assertTrue(held.hold(row("m1", seq = 3, rootTag = 9, sentAt = T0 + 60_000), HeldReseals.Session.InSet(setOf(9L))))
            assertEquals(
                9L,
                store.rows.values
                    .single()
                    .rootTag,
            )
        }

    /** A session that couldn't be read, or two copies alike under it, fall back to the stamp and the seal order. */
    @Test
    fun anUnreadSessionOrTwoCopiesAlikeFallBackToTheOrder() =
        runTest {
            val held = HeldReseals(store)
            assertTrue(held.hold(row("m1", seq = 1, rootTag = ROOT + 1)))
            assertTrue("unread: the later seal wins", held.hold(row("m1", seq = 2, rootTag = ROOT), session = null))
            val moved = HeldReseals.Session.Classical(ROOT + 2)
            assertFalse("both moved: the earlier seal loses", held.hold(row("m1", seq = 1, rootTag = ROOT + 1), moved))
            assertEquals(
                2L,
                store.rows.values
                    .single()
                    .sealSeq,
            )
        }

    @Test
    fun primingTheSealOrderReadsTheStoreOnce() =
        runTest {
            store.put(row("m1", seq = 7))
            val held = HeldReseals(store)
            held.primeSeq()
            store.put(row("m2", seq = 99))
            assertEquals("the start read at the prime, not at the draw", 8L, held.nextSeq())
        }

    @Test
    fun theSealOrderStartsPastWhatIsHeldAndOnlyRises() =
        runTest {
            store.put(row("m1", seq = 41))
            val held = HeldReseals(store)
            val first = held.nextSeq()
            assertEquals(42L, first)
            assertEquals(43L, held.nextSeq())
        }

    @Test
    fun aSentCopyWaitsTheBackOffDoublingFromTheSecondPassToThreeHours() {
        assertEquals(ResetReseal.SECOND_PASS_MS, HeldReseals.backoffMs(1))
        assertEquals(2 * ResetReseal.SECOND_PASS_MS, HeldReseals.backoffMs(2))
        assertEquals(4 * ResetReseal.SECOND_PASS_MS, HeldReseals.backoffMs(3))
        assertEquals(HeldReseals.MAX_BACKOFF_MS, HeldReseals.backoffMs(6))
        assertEquals(HeldReseals.MAX_BACKOFF_MS, HeldReseals.backoffMs(Int.MAX_VALUE))
        val sent = row("m1", 1).copy(lastSentAt = T0, attempts = 1)
        assertFalse(HeldReseals.isDue(sent, T0 + ResetReseal.SECOND_PASS_MS - 1, linkUpAt = null))
        assertTrue(HeldReseals.isDue(sent, T0 + ResetReseal.SECOND_PASS_MS, linkUpAt = null))
    }

    @Test
    fun aLinkUpMakesASentCopyDueOnlyPastTheDedupWindow() {
        val sent = row("m1", 1).copy(lastSentAt = T0, attempts = 4)
        // A link that came up after the send, but inside the window: the far router or the crossing memo drops it.
        assertFalse(HeldReseals.isDue(sent, T0 + SeenSet.DEFAULT_TTL_MS - 1, linkUpAt = T0 + 1))
        assertTrue(HeldReseals.isDue(sent, T0 + SeenSet.DEFAULT_TTL_MS, linkUpAt = T0 + 1))
        // The link the send went on, still up: only the back-off.
        assertFalse(HeldReseals.isDue(sent, T0 + SeenSet.DEFAULT_TTL_MS, linkUpAt = T0))
        assertFalse(HeldReseals.isDue(sent, T0 + SeenSet.DEFAULT_TTL_MS, linkUpAt = T0 - 1))
    }

    @Test
    fun aLookSendsOnlyWhileLinkedOldestSealFirstAndAtMostABatch() =
        runTest {
            val held = HeldReseals(store, batch = 2)
            held.hold(row("m3", 3))
            held.hold(row("m1", 1))
            held.hold(row("m2", 2))
            assertTrue("nothing goes unlinked", held.look(BOB, T0, linked = false, linkUpAt = null, facts = facts).isEmpty())
            val first = held.look(BOB, T0, linked = true, linkUpAt = null, facts = facts)
            assertEquals(listOf("m1", "m2"), first.map { it.messageId })
            held.markSent(first, T0)
            assertEquals(listOf("m3"), held.dueNow(T0))
        }

    @Test
    fun anAckedDeletedOrExpiredCopyGoes() =
        runTest {
            val held = HeldReseals(store)
            held.hold(row("acked", 1))
            held.hold(row("deleted", 2))
            held.hold(row("old", 3, sentAt = T0 - HeldReseals.TTL_MS))
            held.hold(row("kept", 4, sentAt = T0 - HeldReseals.TTL_MS + 1))
            facts.acked = setOf("acked")
            facts.gone = setOf("deleted")
            assertEquals(listOf("kept"), held.dueNow(T0))
            assertEquals(listOf("kept"), store.rows.values.map { it.messageId })
        }

    @Test
    fun theExpiryReadsTheEnvelopesStampNeverTheRowsWrite() =
        runTest {
            val held = HeldReseals(store)
            // Written now, sealed on a stamp 48 h old: gone.
            held.hold(row("m1", 1, sentAt = T0).copy(heldAt = T0 + HeldReseals.TTL_MS))
            assertTrue(held.dueNow(T0 + HeldReseals.TTL_MS).isEmpty())
            assertTrue(store.rows.isEmpty())
        }

    @Test
    fun aClassicalCopyGoesOnceTheRootMovesAndAMissingTagKeepsIt() =
        runTest {
            val held = HeldReseals(store)
            held.hold(row("old-root", 1, rootTag = ROOT))
            held.hold(row("no-tag", 2, rootTag = null))
            facts.session = HeldReseals.Session.Classical(ROOT + 1)
            assertEquals(listOf("no-tag"), held.dueNow(T0))
            // No root to judge by: the copy keeps until its ack or expiry.
            held.hold(row("unjudged", 3, rootTag = ROOT))
            facts.session = HeldReseals.Session.Classical(null)
            assertEquals(listOf("no-tag", "unjudged"), held.dueNow(T0))
        }

    @Test
    fun aSetCopyKeepsOnlyWhileItsSessionCanBeSentOn() =
        runTest {
            val held = HeldReseals(store)
            held.hold(row("live", 1, rootTag = 7))
            held.hold(row("receive-only", 2, rootTag = 8))
            // The caller's set lists live and our own pending sessions, never a receive-only one.
            facts.session = HeldReseals.Session.InSet(sendable = setOf(7L, 9L))
            assertEquals(listOf("live"), held.dueNow(T0))
            assertEquals(listOf("live"), store.rows.values.map { it.messageId })
        }

    @Test
    fun aSetPeerOutOfTheSetOrTheKeepSetTakesEveryCopy() =
        runTest {
            val held = HeldReseals(store)
            held.hold(row("m1", 1, rootTag = 7))
            facts.session = HeldReseals.Session.InSet(sendable = setOf(7L), gone = true)
            assertTrue(held.dueNow(T0).isEmpty())
            assertTrue(store.rows.isEmpty())
        }

    @Test
    fun aBlockedPeerOfEitherKindIsSentNothingAndLosesItsCopies() =
        runTest {
            val held = HeldReseals(store)
            held.hold(row("m1", 1))
            held.hold(row("c1", 2, peer = CAROL))
            facts.blocked = setOf(BOB)
            assertTrue(held.dueNow(T0).isEmpty())
            assertTrue("the sweep drops it too", held.look(CAROL, T0, linked = false, linkUpAt = null, facts = facts).isEmpty())
            assertEquals(listOf("c1"), store.rows.values.map { it.messageId })
        }

    @Test
    fun aFailedReadKeepsEveryRowAndSendsNothing() =
        runTest {
            val held = HeldReseals(store)
            held.hold(row("m1", 1))
            facts.acked = setOf("m1")
            facts.failing = true
            assertTrue(held.dueNow(T0).isEmpty())
            assertEquals(1, store.rows.size)
            facts.failing = false
            assertTrue(held.dueNow(T0).isEmpty())
            assertTrue("dropped once the read succeeds", store.rows.isEmpty())
        }

    @Test
    fun aRemovalOrAMarkNeverTouchesANewerSealWrittenSince() =
        runTest {
            val held = HeldReseals(store)
            held.hold(row("m1", 1))
            val judged = held.look(BOB, T0, linked = true, linkUpAt = null, facts = facts)
            // A newer seal lands between the look and its mark.
            held.hold(row("m1", 2))
            held.markSent(judged, T0)
            assertEquals(
                "the newer seal is still unsent",
                null,
                store.rows.values
                    .single()
                    .lastSentAt,
            )
            // The store's own removal and mark by seal run against the real table in `HeldResealsStoreTest`.
        }

    @Test
    fun aFailedSessionReadAloneKeepsTheRowsAndSendsNothing() =
        runTest {
            val held = HeldReseals(store)
            held.hold(row("m1", 1))
            facts.acked = setOf("m1")
            facts.sessionFails = true
            assertTrue(held.dueNow(T0).isEmpty())
            assertEquals("kept, though its DM is ticked", 1, store.rows.size)
        }

    @Test
    fun aFailedAckReadAloneKeepsTheRowsAndSendsNothing() =
        runTest {
            val held = HeldReseals(store)
            held.hold(row("m1", 1))
            facts.session = HeldReseals.Session.Classical(ROOT + 1)
            facts.ackedFails = true
            assertTrue(held.dueNow(T0).isEmpty())
            assertEquals("kept, though its root moved", 1, store.rows.size)
        }

    /** The back-off's first step outlasts the routers' dedup window and the link's crossing memo, which last as long. */
    @Test
    fun theFirstBackOffOutlastsTheDedupWindow() {
        assertTrue(HeldReseals.backoffMs(1) > SeenSet.DEFAULT_TTL_MS)
    }

    @Test
    fun thePerPeerBoundDropsTheOldestSealOfThatPeer() =
        runTest {
            val held = HeldReseals(store, perPeer = 2)
            held.hold(row("m1", 1))
            held.hold(row("m2", 2))
            held.hold(row("c1", 3, peer = CAROL))
            held.hold(row("m3", 4))
            assertEquals(listOf("m2", "m3"), store.rowsOf(BOB).map { it.messageId })
            assertEquals(listOf("c1"), store.rowsOf(CAROL).map { it.messageId })
        }

    @Test
    fun theOverallBoundsTakeTheLargestHoldersOldestSealFirst() =
        runTest {
            val byCount = HeldReseals(store, overall = 3)
            byCount.hold(row("c1", 1, peer = CAROL))
            byCount.hold(row("m1", 2))
            byCount.hold(row("m2", 3))
            byCount.hold(row("c2", 4, peer = CAROL))
            // Each write past three takes one seal from a peer holding the most, its oldest: Carol's first (c1) goes at the
            // fourth write, and her later writes never take Bob's last seal.
            byCount.hold(row("c3", 5, peer = CAROL))
            assertEquals(3, store.rows.size)
            assertTrue("carol never fills bob's share", store.rowsOf(BOB).isNotEmpty())
            assertFalse("the oldest seal of the largest went first", store.rows.values.any { it.messageId == "c1" })

            store.rows.clear()
            val byBytes = HeldReseals(store, maxBytes = 100)
            byBytes.hold(row("m1", 1, bytes = 20))
            byBytes.hold(row("c1", 2, peer = CAROL, bytes = 50))
            byBytes.hold(row("c2", 3, peer = CAROL, bytes = 40))
            // 110 bytes: Carol holds the most bytes and loses her oldest.
            assertEquals(listOf("m1", "c2"), store.rows.values.map { it.messageId })
        }

    private companion object {
        const val BOB = "bob"
        const val CAROL = "carol"
        const val ROOT = 77L
        const val T0 = 1_000_000_000L
    }
}

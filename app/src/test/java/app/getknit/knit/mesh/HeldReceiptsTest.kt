package app.getknit.knit.mesh

import app.getknit.knit.data.ratchet.HeldReceiptEntity
import app.getknit.knit.data.ratchet.HeldReceiptStore
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.protocol.ReactionPayload
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HeldReceipts]: every DM ✓✓ held toward its author, one store for a first delivery's and an answer, persisted and bounded
 * against a fork's identities (the session-set contract §8, revision 177), and [HeldReactions]' own budget.
 */
class HeldReceiptsTest {
    private var now = 1_000L

    private fun receipts(
        store: HeldReceiptStore? = null,
        maxPerAuthor: Int = HeldReceipts.MAX_PER_AUTHOR,
        maxOutsideAuthors: Int = HeldReceipts.MAX_OUTSIDE_AUTHORS,
        maxTotal: Int = HeldReceipts.MAX_TOTAL,
    ) = HeldReceipts(store, { now++ }, maxPerAuthor, maxOutsideAuthors, maxTotal)

    /** A store in memory, which can be made to fail. */
    private class MemoryStore : HeldReceiptStore {
        val rows = LinkedHashMap<Pair<String, String>, HeldReceiptEntity>()
        var fails = false

        override suspend fun load(): List<HeldReceiptEntity> {
            check(!fails) { "the store can't be read" }
            return rows.values.sortedWith(compareBy({ it.heldAt }, { it.messageId }, { it.peerId }))
        }

        override suspend fun replace(
            peerId: String,
            rows: () -> List<HeldReceiptEntity>,
        ) {
            check(!fails) { "the store can't be written" }
            this.rows.keys.removeAll { it.first == peerId }
            rows().forEach { this.rows[it.peerId to it.messageId] = it }
        }
    }

    @Test
    fun anAuthorKeepsItsNewestIdsAlone() {
        val held = receipts(maxPerAuthor = 2)
        held.hold("a", listOf("1", "2", "3"), firstDelivery = false)
        assertEquals(setOf("2", "3"), held.ids("a", firstDelivery = false))
        assertEquals(2, held.size())
    }

    @Test
    fun theTwoKindsAreTakenApartAndAFirstDeliverysMarkStays() {
        val held = receipts()
        held.hold("a", listOf("first"), firstDelivery = true)
        held.hold("a", listOf("answer"), firstDelivery = false)
        // The same id held again as an answer keeps the first delivery's mark (both ports, revision 177).
        held.hold("a", listOf("first"), firstDelivery = false)
        assertEquals(listOf("answer"), held.take("a", firstDelivery = false).map { it.id })
        assertEquals(setOf("first"), held.ids("a", firstDelivery = true))
        assertEquals(listOf("first"), held.take("a", firstDelivery = true).map { it.id })
        assertFalse(held.holds("a", firstDelivery = true))
        assertEquals(0, held.size())
    }

    @Test
    fun aRestoreKeepsTheStampAndTheMarks() {
        val held = receipts()
        held.hold("a", listOf("1"), firstDelivery = true)
        val taken = held.take("a", firstDelivery = true)
        held.restore(taken.map { it.copy(onFault = true) })
        val back = held.take("a", firstDelivery = true).single()
        assertEquals(taken.single().heldAt, back.heldAt)
        assertTrue(back.onFault)
    }

    @Test
    fun takingSomeIdsLeavesTheRestHeld() {
        val held = receipts()
        held.hold("a", listOf("consent", "fault"), firstDelivery = true)
        assertEquals(listOf("fault"), held.takeIds("a", listOf("fault", "absent"), firstDelivery = true).map { it.id })
        assertEquals(setOf("consent"), held.ids("a", firstDelivery = true))
    }

    @Test
    fun aDroppedRequestTakesBothKinds() {
        val held = receipts()
        held.hold("a", listOf("1"), firstDelivery = true)
        held.hold("a", listOf("2"), firstDelivery = false)
        held.hold("b", listOf("3"), firstDelivery = false)
        held.drop(listOf("a"))
        assertEquals(listOf("b"), held.authors())
        assertEquals(1, held.size())
    }

    /** A fault noted before its hold is taken by the hold; one noted on an id held marks it; a clear returns the marked ids. */
    @Test
    fun aFaultMarkIsTheIdsOwn() {
        val held = receipts()
        held.markOnFault("a", listOf("noted"))
        held.hold("a", listOf("noted", "consent"), firstDelivery = true)
        held.hold("b", listOf("held"), firstDelivery = false)
        held.markOnFault("b", listOf("held"))
        assertEquals(listOf("a", "b"), held.faultAuthors())
        assertEquals(listOf("noted"), held.clearFault("a"))
        assertEquals(listOf("b"), held.faultAuthors())
        assertEquals(setOf("noted", "consent"), held.ids("a", firstDelivery = true))
    }

    /**
     * The mark is the id's own: 100 ids noted on a fault keep their 64 newest, each still marked.
     */
    @Test
    fun noBoundDropsAMarkWhileItsIdStays() {
        val held = receipts()
        val ids = (1..100).map { "id$it" }
        held.markOnFault("a", ids)
        held.hold("a", ids, firstDelivery = true)
        val cleared = held.clearFault("a")
        assertEquals(HeldReceipts.MAX_PER_AUTHOR, cleared.size)
        assertEquals(held.ids("a", firstDelivery = true), cleared.toSet())
    }

    /** The classical release in one step: the marked first deliveries detached still marked, the other marks cleared. */
    @Test
    fun theFaultReleaseTakesMarkedFirstDeliveriesAndClearsTheRest() {
        val held = receipts()
        held.markOnFault("a", listOf("first", "answer"))
        held.hold("a", listOf("first", "consent"), firstDelivery = true)
        held.hold("a", listOf("answer"), firstDelivery = false)
        val taken = held.takeFaultFirstDeliveries("a")
        assertEquals(listOf("first" to true), taken.map { it.id to it.onFault })
        assertEquals(setOf("consent"), held.ids("a", firstDelivery = true))
        assertEquals(setOf("answer"), held.ids("a", firstDelivery = false))
        assertEquals("no mark left", emptyList<String>(), held.faultAuthors())
    }

    @Test
    fun pastTheOutsideBudgetTheAuthorHeldLongestGoesAndAKeptOneNever() {
        val held = receipts(maxOutsideAuthors = 2)
        held.hold("kept", listOf("k"), firstDelivery = true)
        held.hold("s1", listOf("a"), firstDelivery = false)
        assertTrue("more authors than the budget", held.hold("s2", listOf("b"), firstDelivery = true))
        assertEquals("a kept author takes nothing from it", emptyList<HeldReceipts.Held>(), held.trimAll(setOf("s1", "s2")))
        held.hold("s3", listOf("c"), firstDelivery = false)
        assertEquals(listOf("s1"), held.trimAll(setOf("s1", "s2", "s3")).map { it.author })
        assertEquals(listOf("kept", "s2", "s3"), held.authors())
    }

    /** Kept authors whose holds leave stop counting toward the room for outside ones: past the budget, a trim is due. */
    @Test
    fun aTrimIsDueOnceOutsideAuthorsPassTheBudgetAfterKeptOnesLeave() {
        val held = receipts(maxOutsideAuthors = 2)
        listOf("k1", "k2", "s1", "s2").forEach { held.hold(it, listOf("$it-1"), firstDelivery = false) }
        held.trimAll(setOf("s1", "s2"))
        held.drop(listOf("k1", "k2"))
        held.hold("s3", listOf("s3-1"), firstDelivery = false)
        assertTrue("three outside authors against a budget of two", held.overBound())
    }

    /** A kept author that left the keep set since the last trim counts as outside at once. */
    @Test
    fun anAuthorNoLongerKeptCountsAsOutside() {
        val held = receipts(maxOutsideAuthors = 1)
        listOf("k", "s").forEach { held.hold(it, listOf("$it-1"), firstDelivery = false) }
        held.trimAll(setOf("s"))
        assertFalse(held.overBound())
        held.noLongerKept(listOf("k"))
        assertTrue(held.overBound())
    }

    /** An author whose last id is released leaves the store: no author held, and no bound past even at a budget of none. */
    @Test
    fun releasingAnAuthorsLastIdLeavesNoAuthor() {
        val held = receipts(maxOutsideAuthors = 0)
        held.hold("a", listOf("1"), firstDelivery = false)
        held.release("a", listOf("1"))
        assertEquals(emptyList<String>(), held.authors())
        assertFalse(held.overBound())
    }

    /** An id taken for a flush and held again takes a new stamp, so the bounds order it as the newest. */
    @Test
    fun anIdHeldAgainAfterATakeTakesANewStamp() {
        val held = receipts()
        held.hold("a", listOf("1"), firstDelivery = false)
        val first = held.take("a", firstDelivery = false).single().heldAt
        held.hold("a", listOf("1"), firstDelivery = false)
        val again = held.take("a", firstDelivery = false).single().heldAt
        assertTrue("a new stamp: $first, then $again", again > first)
    }

    /** An author first held while a trim reads the keep set was never read, so that trim counts it as outside. */
    @Test
    fun anAuthorHeldDuringTheReadCountsAsOutside() {
        val held = receipts(maxOutsideAuthors = 1)
        held.hold("s", listOf("s-1"), firstDelivery = false)
        val moves = held.keepSetMark()
        val read = held.authors()
        held.hold("late", listOf("late-1"), firstDelivery = false)
        held.trim(read, outside = setOf("s"), moves)
        assertTrue("two outside authors against a budget of one", held.overBound())
    }

    /** A keep set that moves during a trim's read promotes no one: the author it took out still counts as outside. */
    @Test
    fun aKeepSetThatMovesDuringTheReadPromotesNoOne() {
        val held = receipts(maxOutsideAuthors = 1)
        listOf("k", "s").forEach { held.hold(it, listOf("$it-1"), firstDelivery = false) }
        val moves = held.keepSetMark()
        val read = held.authors()
        held.noLongerKept(listOf("k"))
        held.trim(read, outside = setOf("s"), moves)
        assertTrue("two outside authors against a budget of one", held.overBound())
        assertTrue("the next pass trims again", held.keepSetUnread())
    }

    /**
     * A trim that can't read the keep set promotes no one: only the authors the last read kept stay kept, so a read that
     * succeeds later finds the strangers held meanwhile counted as outside, and the 60 s pass trims once more.
     */
    @Test
    fun anUnreadableTrimPromotesNoOne() {
        val held = receipts(maxOutsideAuthors = 1)
        listOf("k", "s1").forEach { held.hold(it, listOf("$it-1"), firstDelivery = false) }
        held.trimAll(setOf("s1"))
        assertFalse(held.overBound())
        listOf("s2", "s3").forEach { held.hold(it, listOf("$it-1"), firstDelivery = false) }
        held.trimAll(null)
        assertTrue("three outside authors against a budget of one", held.overBound())
        assertTrue("the next pass trims again", held.keepSetUnread())
        assertEquals("the total alone applied", listOf("k", "s1", "s2", "s3"), held.authors())

        assertEquals(listOf("s1", "s2"), held.trimAll(setOf("s1", "s2", "s3")).map { it.author })
        assertFalse(held.keepSetUnread())
        assertFalse(held.overBound())
    }

    @Test
    fun pastTheTotalOutsideAuthorsGiveWayBeforeAKeptOne() {
        val held = receipts(maxTotal = 4)
        held.hold("kept", listOf("k1", "k2", "k3"), firstDelivery = false)
        held.hold("s", listOf("s1", "s2"), firstDelivery = false)
        val evicted = held.trimAll(setOf("s"))
        assertEquals("the outside author's oldest, though the kept one holds more", listOf("s" to "s1"), evicted.map { it.author to it.id })
        assertEquals(4, held.size())
    }

    @Test
    fun pastTheTotalWithTheKeepSetUnreadableTheLargestHolderGivesWay() {
        val held = receipts(maxTotal = 4)
        held.hold("kept", listOf("k1", "k2", "k3"), firstDelivery = false)
        held.hold("s", listOf("s1", "s2"), firstDelivery = false)
        val evicted = held.trimAll(null)
        assertEquals("the largest holder's oldest, whoever it is", listOf("kept" to "k1"), evicted.map { it.author to it.id })
        assertEquals(4, held.size())
    }

    @Test
    fun aTieOnCountTakesFromTheHolderWhoseNewestIsNewest() {
        val held = receipts(maxTotal = 3)
        held.hold("a", listOf("a1", "a2"), firstDelivery = false)
        held.hold("b", listOf("b1", "b2"), firstDelivery = false)
        assertEquals(listOf("b" to "b1"), held.trimAll(null).map { it.author to it.id })
    }

    @Test
    fun heldIdsSurviveARestartWithTheirMarksAndStamps() =
        runTest {
            val store = MemoryStore()
            val first = receipts(store)
            assertTrue(first.load())
            first.hold("a", listOf("answer"), firstDelivery = false)
            first.markOnFault("a", listOf("fault"))
            first.hold("a", listOf("fault"), firstDelivery = true)
            assertTrue(first.persist().isEmpty())

            val again = receipts(store)
            assertTrue(again.load())
            assertEquals(setOf("answer"), again.ids("a", firstDelivery = false))
            assertEquals(setOf("fault"), again.ids("a", firstDelivery = true))
            assertEquals(listOf("fault"), again.clearFault("a"))
            assertEquals(
                store.rows.values.associate { it.messageId to it.heldAt },
                (again.take("a", firstDelivery = false) + again.take("a", firstDelivery = true)).associate { it.id to it.heldAt },
            )
        }

    /** A store that can't be read is never overwritten with less: nothing is written until it can be, then both merge. */
    @Test
    fun aStoreThatCantBeReadIsNotOverwritten() =
        runTest {
            val store = MemoryStore()
            store.rows["a" to "old"] = HeldReceiptEntity("a", "old", firstDelivery = true, onFault = false, heldAt = 1L)
            store.fails = true
            val held = receipts(store)
            assertTrue(runCatching { held.load() }.isFailure)
            held.hold("a", listOf("new"), firstDelivery = false)
            assertEquals("owed", 1, held.persist().size)
            assertEquals(
                setOf("old"),
                store.rows.keys
                    .map { it.second }
                    .toSet(),
            )

            store.fails = false
            assertTrue(held.persist().isEmpty())
            assertEquals(
                setOf("old", "new"),
                store.rows.keys
                    .map { it.second }
                    .toSet(),
            )
            assertEquals(setOf("old"), held.ids("a", firstDelivery = true))
        }

    /** A write that fails stays owed, and the next one lands every change since. */
    @Test
    fun aFailedWriteIsRetried() =
        runTest {
            val store = MemoryStore()
            val held = receipts(store)
            held.load()
            held.hold("a", listOf("1"), firstDelivery = false)
            store.fails = true
            assertEquals(1, held.persist().size)
            store.fails = false
            held.release("a", listOf("1"))
            held.hold("a", listOf("2"), firstDelivery = false)
            assertTrue(held.persist().isEmpty())
            assertEquals(
                setOf("2"),
                store.rows.keys
                    .map { it.second }
                    .toSet(),
            )
        }

    @Test
    fun heldReactionsKeepTheirOwnOutsideBudget() {
        val reactions = HeldReactions(maxOutsidePeers = 2)

        fun react(message: String) = MessageContent(body = "", ctl = MessageContent.CTL_REACTION, rp = ReactionPayload(message, "👍"))
        reactions.hold("kept", react("m0"), 1L)
        reactions.hold("s1", react("m1"), 2L)
        assertTrue("more peers than the budget", reactions.hold("s2", react("m2"), 3L))
        assertEquals("a kept peer takes nothing from it", emptyList<String>(), reactions.trim(setOf("s1", "s2")))
        reactions.hold("s3", react("m3"), 4L)
        assertEquals(listOf("s1"), reactions.trim(setOf("s1", "s2", "s3")))
        assertEquals(listOf("kept", "s2", "s3"), reactions.peers())
    }

    // A trim whose read covers every author held now, with no keep-set move during it; [outside] null: unreadable.
    private fun HeldReceipts.trimAll(outside: Set<String>?): List<HeldReceipts.Held> = trim(authors(), outside, keepSetMark())
}

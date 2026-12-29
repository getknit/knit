package app.getknit.knit.mesh.spool

import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.frameIdOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [SpoolCopies]: places, pushes, the free re-push, refunds and their floor (the session-set contract §11). */
@Suppress("LargeClass") // the count and its floor debt's rules (revisions 196 to 206) share one fixture
class SpoolCopiesTest {
    private val relay = "relay-1"
    private val other = "relay-2"
    private val bob = "bbbbbbbbbbbbbbbbbbbbbbbbbe"
    private val key = "f:dm-1"
    private val until = 100 * 60 * 60_000L
    private val hour = 60 * 60_000L

    private fun SpoolCopies.push(
        scope: String,
        blob: String,
        spool: String = relay,
    ): Boolean {
        if (!mayPush(spool, key, scope, blob)) return false
        onPushed(spool, key, bob, scope, blob, until)
        return true
    }

    @Test
    fun `a frame takes at most four scopes on a relay, across its signatures`() {
        val copies = SpoolCopies()
        (1..4).forEach { assertTrue(copies.push("s$it", "b$it")) }
        assertFalse(copies.push("s5", "b5"))
        assertEquals(setOf("s1", "s2", "s3", "s4"), copies.places(relay, key))
        // A re-seal (a new signature, so a new blob) into a counted scope spends a push, not a place.
        assertTrue(copies.push("s1", "b1-reseal"))
        assertEquals(5, copies.pushes(relay, key))
    }

    @Test
    fun `a counted blob's re-push is free only while the upload memo knows it`() {
        // An id the relay worker's memo evicted spends a push when it goes again, so re-pushes stay bounded.
        val copies = SpoolCopies()
        copies.push("s1", "b1")
        assertTrue("known: free", copies.mayPush(relay, key, "s1", "b1"))
        repeat(SpoolCopies.MAX_PUSHES - 1) {
            assertTrue(copies.mayPush(relay, key, "s1", "b1", free = false))
            copies.onPushed(relay, key, bob, "s1", "b1", until, spend = true)
        }
        assertEquals(SpoolCopies.MAX_PUSHES, copies.pushes(relay, key))
        assertFalse("pushes spent: not again", copies.mayPush(relay, key, "s1", "b1", free = false))
        assertTrue("while still free if known", copies.mayPush(relay, key, "s1", "b1"))
    }

    @Test
    fun `a place-free copy goes past the four places and still spends its push`() {
        // Revision 155: a declaration's copy into its restore anchor.
        val copies = SpoolCopies()
        (1..4).forEach { copies.push("s$it", "b$it") }
        assertFalse(copies.mayPush(relay, key, "anchor", "ba"))
        assertTrue(copies.mayPush(relay, key, "anchor", "ba", placeFree = true))
        copies.onPushed(relay, key, bob, "anchor", "ba", until, placeFree = true)
        assertEquals(setOf("s1", "s2", "s3", "s4"), copies.places(relay, key))
        assertEquals(5, copies.pushes(relay, key))
        assertTrue("its re-push is free", copies.mayPush(relay, key, "anchor", "ba", placeFree = true))
    }

    @Test
    fun `each relay counts on its own`() {
        val copies = SpoolCopies()
        (1..4).forEach { copies.push("s$it", "b$it") }
        assertTrue(copies.push("s5", "b5", spool = other))
    }

    @Test
    fun `a refused push spends nothing`() {
        val copies = SpoolCopies()
        (1..3).forEach { copies.push("s$it", "b$it") }
        // Asked but never answered ok: no [onPushed], so the fourth scope stays open.
        assertTrue(copies.mayPush(relay, key, "s4", "b4"))
        assertTrue(copies.mayPush(relay, key, "s5", "b5"))
        assertEquals(3, copies.pushes(relay, key))
        assertEquals(3, copies.places(relay, key).size)
    }

    @Test
    fun `a re-push of a counted blob is free, even past both caps`() {
        val copies = SpoolCopies()
        (1..4).forEach { copies.push("s$it", "b$it") }
        (1..4).forEach { copies.push("s$it", "b$it-2") }
        assertEquals(8, copies.pushes(relay, key))
        assertFalse(copies.mayPush(relay, key, "s1", "b1-3"))
        assertTrue(copies.mayPush(relay, key, "s2", "b2"))
    }

    @Test
    fun `at most eight pushes per frame on a relay`() {
        val copies = SpoolCopies()
        (1..4).forEach { copies.push("s$it", "b$it") }
        (1..4).forEach { assertTrue(copies.push("s$it", "b$it-x")) }
        assertFalse(copies.push("s1", "b1-y"))
        assertEquals(8, copies.pushes(relay, key))
    }

    @Test
    fun `a listing spends a place but no push, and a full set leaves the scope uncounted`() {
        val copies = SpoolCopies()
        assertTrue(copies.onListed(relay, key, bob, "s1", "b1", until))
        assertEquals(0, copies.pushes(relay, key))
        (2..4).forEach { copies.push("s$it", "b$it") }
        assertFalse(copies.onListed(relay, key, bob, "s5", "b5", until))
        // A second listing of a counted blob changes nothing.
        assertTrue(copies.onListed(relay, key, bob, "s1", "b1", until))
        assertEquals(setOf("s1", "s2", "s3", "s4"), copies.places(relay, key))
    }

    @Test
    fun `a frame of the scope's peer takes one place per relay`() {
        val copies = SpoolCopies()
        assertTrue(copies.mayPush(relay, key, "anchor", "p1", peerFrame = true))
        copies.onPushed(relay, key, bob, "anchor", "p1", until)
        assertFalse(copies.mayPush(relay, key, "next", "p2", peerFrame = true))
        assertTrue(copies.mayPush(relay, key, "anchor", "p1", peerFrame = true))
    }

    @Test
    fun `a re-seal run refunds the peer's pushes, once per six hours`() {
        val copies = SpoolCopies()
        (1..4).forEach { copies.push("s$it", "b$it") }
        (1..4).forEach { copies.push("s$it", "b$it-x") }
        assertTrue(copies.refund(bob, now = 10 * hour))
        assertEquals(0, copies.pushes(relay, key))
        assertTrue(copies.push("s1", "b1-run"))
        // Inside the floor: no second refund.
        (2..4).forEach { copies.push("s$it", "b$it-run") }
        (1..4).forEach { copies.push("s$it", "b$it-run2") }
        assertFalse(copies.refund(bob, now = 10 * hour + 6 * hour - 1))
        assertEquals(8, copies.pushes(relay, key))
        // At the floor's end, the next run refunds again.
        assertTrue(copies.refund(bob, now = 16 * hour))
        assertEquals(0, copies.pushes(relay, key))
        // Places are never refunded.
        assertFalse(copies.push("s5", "b5"))
    }

    @Test
    fun `a heard loss frees one place, for the new session's scope only`() {
        val copies = SpoolCopies()
        (1..4).forEach { copies.push("s$it", "b$it") }
        assertTrue(copies.refund(bob, now = hour, lossSessionTag = 5L))
        assertEquals(5L, copies.owedPlace(bob))
        copies.grantPlace(bob, "new")
        assertEquals("granted once", null, copies.owedPlace(bob))
        assertFalse(copies.mayPush(relay, key, "elsewhere", "e1"))
        assertTrue(copies.push("new", "n1"))
        assertEquals(5, copies.places(relay, key).size)
        // Spent once: the next scope has no place.
        assertFalse(copies.push("later", "l1"))
    }

    // A refund stamped by a clock since stepped back (§11, under revision 164): its floor has ended once 6 h have passed since
    // the stamp, or once the stamp lies more than MAX_FUTURE_SKEW_MS ahead of this phone's clock. One test decides both a new
    // refund and the owed place's end.
    private val skew = app.getknit.knit.mesh.protocol.Protocol.MAX_FUTURE_SKEW_MS

    @Test
    fun `a refund stamped past the skew bound ahead has ended its floor and its owed place`() {
        val copies = SpoolCopies()
        (1..4).forEach { copies.push("s$it", "b$it") }
        val stamp = 100 * hour
        assertTrue(copies.refund(bob, now = stamp, lossSessionTag = 5L))
        val now = stamp - skew - 1
        copies.expire(now)
        assertEquals("the owed place is gone", null, copies.owedPlace(bob))
        assertTrue("a new refund is taken", copies.refund(bob, now = now, lossSessionTag = 6L))
        assertEquals(6L, copies.owedPlace(bob))
    }

    @Test
    fun `a refund stamped inside the skew bound ahead still holds its floor and its owed place`() {
        val copies = SpoolCopies()
        (1..4).forEach { copies.push("s$it", "b$it") }
        (1..4).forEach { copies.push("s$it", "b$it-x") }
        val stamp = 100 * hour
        assertTrue(copies.refund(bob, now = stamp, lossSessionTag = 5L))
        (1..4).forEach { copies.push("s$it", "b$it-r") }
        val now = stamp - skew
        copies.expire(now)
        assertEquals("the owed place stays", 5L, copies.owedPlace(bob))
        assertFalse("no new refund", copies.refund(bob, now = now, lossSessionTag = 6L))
        assertEquals(5L, copies.owedPlace(bob))
        assertEquals(4, copies.pushes(relay, key))
    }

    @Test
    fun `the count and the refund floor survive a restart`() =
        runTest {
            val ledger = MemoryCopyLedger()
            val first = SpoolCopies(ledger)
            first.load(0L)
            (1..4).forEach { first.push("s$it", "b$it") }
            first.refund(bob, now = hour)
            first.flush()
            val second = SpoolCopies(ledger)
            second.load(2 * hour)
            assertFalse(second.push("s5", "b5"))
            assertTrue(second.mayPush(relay, key, "s1", "b1"))
            assertFalse(second.refund(bob, now = 2 * hour))
        }

    @Test
    fun `an entry ends with its last copy's life`() {
        val copies = SpoolCopies()
        (1..4).forEach { copies.push("s$it", "b$it") }
        copies.expire(until)
        assertTrue(copies.push("s5", "b5"))
    }

    @Test
    fun `no-recipient frames count per peer, everything else per frame`() {
        val dm = dmFrame(frameIdOf("d"), bob, "c", 0L, byteArrayOf(1)).envelope
        val profile = RelayEnvelope(type = FrameType.PROFILE, id = frameIdOf("p"), senderId = bob, payload = byteArrayOf(1))
        assertTrue(SpoolCopies.key(profile, "x") != SpoolCopies.key(profile, "y"))
        assertEquals(SpoolCopies.key(dm, "x"), SpoolCopies.key(dm, "y"))
    }

    @Test
    fun `an owed place survives a restart and ends with its floor`() =
        runTest {
            val ledger = MemoryCopyLedger()
            val first = SpoolCopies(ledger)
            first.load(0L)
            first.push("s1", "b1")
            first.refund(bob, now = hour, lossSessionTag = 9L)
            first.flush()
            val second = SpoolCopies(ledger)
            second.load(2 * hour)
            assertEquals(9L, second.owedPlace(bob))
            second.expire(hour + 6 * hour)
            assertEquals(null, second.owedPlace(bob))
            second.flush()
            assertTrue("the lapsed floor's row is deleted", bob !in ledger.refunds)
        }

    @Test
    fun `at the overall bound with every peer under its share, the largest peer loses an entry`() {
        val copies = SpoolCopies(maxEntries = 64)
        // A share is 8: p0 holds 8, p1 to p8 hold 7 each, 64 in all.
        repeat(8) { copies.onPushed(relay, "f:p0-$it", "p0", "s", "b$it", until + it) }
        (1..8).forEach { p -> repeat(7) { copies.onPushed(relay, "f:p$p-$it", "p$p", "s", "b$it", until + it) } }
        copies.onPushed(relay, "f:p9-0", "p9", "s", "b0", until)
        assertEquals("the largest peer lost one", 7, copies.entriesOf("p0"))
        assertEquals("p0's soonest-ending went", 0, copies.pushes(relay, "f:p0-0"))
        (1..8).forEach { assertEquals("p$it kept every one", 7, copies.entriesOf("p$it")) }
        assertEquals(1, copies.entriesOf("p9"))
    }

    @Test
    fun `one peer writing past the bound never evicts another peer's counts`() {
        val copies = SpoolCopies(maxEntries = 64)
        val carol = "ccccccccccccccccccccccccce"
        repeat(4) { copies.onPushed(relay, "f:carol-$it", carol, "c1", "cb$it", until) }
        repeat(500) { copies.onPushed(relay, "f:bob-$it", bob, "s1", "b$it", until + it) }
        assertEquals("carol keeps every entry", 4, copies.entriesOf(carol))
        assertEquals("bob keeps his share", 64 / 8, copies.entriesOf(bob))
        assertEquals("bob's newest stay", 1, copies.pushes(relay, "f:bob-499"))
    }

    @Test
    fun `a refund lapses past two days, ahead of the clock past the skew, or once its loss's session is gone`() =
        runTest {
            val day = 24 * hour
            val held: suspend () -> Set<Long>? = { setOf(1L, 2L) }
            val skew = app.getknit.knit.mesh.protocol.Protocol.MAX_FUTURE_SKEW_MS
            assertFalse(SpoolCopies.lapsed(10 * day, recordedAt = 8 * day, lossSessionTag = 2L, held = held))
            assertTrue("over 48 h", SpoolCopies.lapsed(10 * day, recordedAt = 8 * day - 1, lossSessionTag = null, held = held))
            assertFalse("inside the skew", SpoolCopies.lapsed(10 * day, recordedAt = 10 * day + skew, lossSessionTag = null, held = held))
            assertTrue(
                "ahead past the skew",
                SpoolCopies.lapsed(10 * day, recordedAt = 10 * day + skew + 1, lossSessionTag = null, held = held),
            )
            assertTrue("its session gone", SpoolCopies.lapsed(10 * day, recordedAt = 10 * day, lossSessionTag = 9L, held = held))
            assertFalse("a failed read lapses nothing", SpoolCopies.lapsed(10 * day, 10 * day, 9L) { error("unread") })
        }

    // Revisions 196 to 199: a §6 run inside the peer's refund floor. Two DMs to Bob, each at four places on the relay; the
    // last refund (a loss naming session 1) stamped the floor at [hour], and a run for a loss naming session 2 begins inside it.
    private val dm1 = dmFrame(frameIdOf("dm-1"), "aaaaaaaaaaaaaaaaaaaaaaaaae", bob, 0L, byteArrayOf(1)).envelope
    private val dm2 = dmFrame(frameIdOf("dm-2"), "aaaaaaaaaaaaaaaaaaaaaaaaae", bob, 0L, byteArrayOf(2)).envelope
    private val key1 = SpoolCopies.key(dm1, bob)
    private val key2 = SpoolCopies.key(dm2, bob)

    private fun setScope(
        tag: Long,
        fill: Byte,
    ) = Scope(
        id = ByteArray(ScopeCrypto.SCOPE_ID_BYTES) { fill },
        keys = ScopeCrypto.dmSealKeys(ByteArray(32) { fill }, "aaaaaaaaaaaaaaaaaaaaaaaaae", bob),
        bounds = ScopeRegistry.DEFAULT_BOUNDS,
        peerId = bob,
        set = true,
        sessionTag = tag,
    )

    private val session1 = setScope(1L, 1)
    private val session2 = setScope(2L, 2)

    /** [countKey] at four places, with [resealed] re-seals into each beside its original: 4 or 8 pushes. */
    private fun SpoolCopies.fill(
        countKey: String,
        resealed: Boolean,
    ) {
        // Ends inside a copy's reach of the clock these cases read ([SpoolCopies.ENTRY_LIFE_BOUND_MS]), so [expire] keeps it.
        val life = 40 * hour
        (1..4).forEach { onPushed(relay, countKey, bob, "s$it", "$countKey-o$it", life) }
        if (resealed) (1..4).forEach { onPushed(relay, countKey, bob, "s$it", "$countKey-r$it", life) }
    }

    /** The floor: a loss naming session 1 refunds at [hour]. */
    private fun SpoolCopies.floor() = assertTrue(refund(bob, now = hour, lossSessionTag = 1L))

    /** The signature hex a re-seal of [countKey] under session 2 carries in these cases. */
    private fun sigOf(countKey: String) = "5e" + countKey.hashCode().toUInt().toString(16)

    /** A run inside the [floor] naming session 2 that re-seals [keys] under it, each under [sigOf], judged against [table]. */
    private suspend fun SpoolCopies.runInsideTheFloor(
        table: List<Scope>,
        vararg keys: String,
    ) {
        assertEquals(
            SpoolCopies.RunOutcome.FINAL,
            judgeRun(bob, lossSessionTag = 2L, recordedAt = 2 * hour, now = 2 * hour, table = table) { setOf(1L, 2L) },
        )
        recordReseals(bob, keys.map { SpoolCopies.Record(it, sigOf(it), 2L) }, now = 2 * hour)
        grantOwedAndFlush(table)
    }

    @Test
    fun `a run inside the floor grants its session's place only to the DMs re-sealed under it`() =
        runTest {
            val copies = SpoolCopies()
            copies.floor()
            copies.fill(key1, resealed = false)
            copies.fill(key2, resealed = false)
            copies.runInsideTheFloor(listOf(session2), key1)
            assertEquals("its debt names the run's session", 2L, copies.debtTag(bob))
            assertEquals("the refund and its floor are unchanged", 1L, copies.owedPlace(bob))
            // Whichever copy carries the run's re-seal, the hold's or custody's (its recorded signature), it takes the place;
            // the original, which custody serves into every scope, can't take it first while the floor runs.
            assertFalse("an original", copies.mayPush(relay, key1, session2.idHex, "k1-orig", sigHex = "0riginal"))
            assertFalse("nor a listing of one", copies.onListed(relay, key1, bob, session2.idHex, "k1-orig", until))
            assertTrue(copies.mayPush(relay, key1, session2.idHex, "k1-custody", sigHex = sigOf(key1)))
            assertFalse("a DM the run didn't re-seal gains no place", copies.mayPush(relay, key2, session2.idHex, "k2-custody"))
            assertEquals("no refund: the pushes stand", 4, copies.pushes(relay, key2))
        }

    @Test
    fun `every other entry keeps the place the last refund owes, and the run's DMs keep theirs`() =
        runTest {
            val copies = SpoolCopies()
            copies.floor()
            copies.fill(key1, resealed = false)
            copies.fill(key2, resealed = false)
            copies.runInsideTheFloor(listOf(session2), key1)
            // Session 1's scope reaches the table now: the refund's place goes to every entry but the one the debt holds.
            copies.grantOwed(listOf(session1, session2))
            assertTrue("the other entry takes the refund's place", copies.mayPush(relay, key2, session1.idHex, "k2-s1"))
            assertFalse("and no more", copies.mayPush(relay, key2, session2.idHex, "k2-s2"))
            assertTrue(
                "the re-sealed DM keeps the newer session's",
                copies.mayPush(relay, key1, session2.idHex, "k1-s2", sigHex = sigOf(key1)),
            )
            assertFalse(copies.mayPush(relay, key1, session1.idHex, "k1-s1"))
        }

    @Test
    fun `a run that names no session opens no debt`() =
        runTest {
            val copies = SpoolCopies()
            copies.fill(key1, resealed = false)
            assertTrue(copies.refund(bob, now = hour))
            assertEquals(
                SpoolCopies.RunOutcome.FINAL,
                copies.judgeRun(bob, lossSessionTag = null, recordedAt = 2 * hour, now = 2 * hour, table = listOf(session2)) { setOf(2L) },
            )
            copies.recordReseals(bob, listOf(SpoolCopies.Record(key1, sigOf(key1), 2L)), now = 2 * hour)
            copies.grantOwed(listOf(session2))
            assertEquals(null, copies.debtTag(bob))
            assertFalse(copies.mayPush(relay, key1, session2.idHex, "k1-s2"))
        }

    @Test
    fun `only a re-seal recorded under the owed session takes one push past eight, once`() =
        runTest {
            val copies = SpoolCopies()
            copies.floor()
            copies.fill(key1, resealed = true)
            copies.runInsideTheFloor(listOf(session1, session2), key1)
            // A seal under another session (or a v1 fallback, which names none) is never recorded, whatever path sealed it.
            copies.recordReseals(bob, listOf(SpoolCopies.Record(key1, "5e01d", 1L)), now = 2 * hour)
            val count = ScopeCopyCount(copies, relay, clock = { 2 * hour }, ttlOf = { until })
            assertEquals(8, copies.pushes(relay, key1))
            assertFalse("an original", count.counts(session2, "k1-orig", dm1))
            assertFalse("a copy sealed under another session", count.counts(session2, "k1-old", dm1, sigHex = "5e01d"))
            assertFalse("not into another scope", count.counts(session1, "k1-r", dm1, sigHex = sigOf(key1)))
            assertTrue(count.counts(session2, "k1-r", dm1, sigHex = sigOf(key1)))
            count.pushed(session2, "k1-r", dm1)
            assertEquals("pushes read 9", 9, copies.pushes(relay, key1))
            assertEquals(5, copies.places(relay, key1).size)
            assertFalse("once per entry", count.counts(session2, "k1-r2", dm1, sigHex = sigOf(key1)))
            assertTrue("its own re-push stays free", count.counts(session2, "k1-r", dm1, sigHex = sigOf(key1)))
        }

    @Test
    fun `a later re-seal under the owed session is recorded whatever path sealed it, and the debt caps its DMs`() =
        runTest {
            // Revision 201: a quota-held batch, a second pass or the start pass after a restart seals later than the run.
            val copies = SpoolCopies()
            copies.floor()
            copies.fill(key1, resealed = true)
            copies.runInsideTheFloor(listOf(session2))
            val count = ScopeCopyCount(copies, relay, clock = { 3 * hour }, ttlOf = { until })
            assertFalse("not recorded yet", count.counts(session2, "k1-late", dm1, sigHex = "5e1a7e"))
            copies.recordReseals(bob, listOf(SpoolCopies.Record(key1, "5e1a7e", 2L)), now = 3 * hour)
            copies.grantOwed(listOf(session2))
            assertTrue(count.counts(session2, "k1-late", dm1, sigHex = "5e1a7e"))
            copies.recordReseals(bob, (1..SpoolCopies.MAX_DEBT_IDS).map { SpoolCopies.Record("f:other-$it", "5e$it", 2L) }, 3 * hour)
            // Revision 208: the cap refuses a new DM and evicts none, so the one recorded first keeps its push.
            assertTrue("nothing recorded is evicted at the cap", count.counts(session2, "k1-late", dm1, sigHex = "5e1a7e"))
            assertFalse("the 100th new DM was refused", "f:other-${SpoolCopies.MAX_DEBT_IDS}" in copies.debtRecords(bob))
        }

    @Test
    fun `a later floored run owing the same session keeps the debt's records, and another session's replaces them`() =
        runTest {
            val copies = SpoolCopies()
            copies.floor()
            copies.fill(key1, resealed = false)
            copies.runInsideTheFloor(listOf(session2), key1)
            val again =
                copies.judgeRun(bob, lossSessionTag = 2L, recordedAt = 3 * hour, now = 3 * hour, table = listOf(session2)) {
                    setOf(1L, 2L)
                }
            assertEquals(SpoolCopies.RunOutcome.FINAL, again)
            assertTrue("kept", copies.mayPush(relay, key1, session2.idHex, "k1-r", sigHex = sigOf(key1)))
            val session3 = setScope(3L, 3)
            copies.judgeRun(bob, lossSessionTag = 3L, recordedAt = 3 * hour, now = 3 * hour, table = listOf(session2, session3)) {
                setOf(1L, 2L, 3L)
            }
            assertEquals(3L, copies.debtTag(bob))
            assertFalse(
                "another session's debt replaced the records",
                copies.mayPush(relay, key1, session3.idHex, "k1-r3", sigHex = sigOf(key1)),
            )
        }

    @Test
    fun `the record caps distinct DMs, keeps each one's newest four signatures, and refuses a new DM past 100`() =
        runTest {
            val ledger = MemoryCopyLedger()
            val copies = SpoolCopies(ledger)
            copies.load(0L)
            copies.floor()
            copies.runInsideTheFloor(listOf(session2))
            // A backlog of 50, re-sealed by the run and again by its second pass: 50 DMs, two signatures each.
            val backlog = 1..50
            copies.recordReseals(bob, backlog.map { SpoolCopies.Record("f:dm-$it", "5ea$it", 2L) }, now = 2 * hour)
            copies.recordReseals(bob, backlog.map { SpoolCopies.Record("f:dm-$it", "5eb$it", 2L) }, now = 2 * hour)
            assertEquals("every DM recorded, one slot each", backlog.map { "f:dm-$it" }.toSet(), copies.debtRecords(bob).keys)
            assertEquals(setOf("5ea7", "5eb7"), copies.debtRecords(bob).getValue("f:dm-7"))
            // A 5th signature for one DM evicts its oldest.
            (3..5).forEach { copies.recordReseals(bob, listOf(SpoolCopies.Record("f:dm-1", "5e$it-1", 2L)), now = 2 * hour) }
            assertEquals(listOf("5eb1", "5e3-1", "5e4-1", "5e5-1"), copies.debtRecords(bob).getValue("f:dm-1").toList())
            // Fill to 100 distinct DMs, then the 101st is refused and none is evicted (revision 208), so the first 100 keep
            // their place and push and a DM past the cap doesn't qualify (revision 206).
            copies.recordReseals(bob, (51..100).map { SpoolCopies.Record("f:dm-$it", "5e$it", 2L) }, now = 2 * hour)
            assertEquals(SpoolCopies.MAX_DEBT_IDS, copies.debtRecords(bob).size)
            val full = copies.debtRecords(bob)
            copies.recordReseals(bob, listOf(SpoolCopies.Record("f:dm-101", "5e101", 2L)), now = 2 * hour)
            assertEquals("the 101st is refused, nothing evicted", full, copies.debtRecords(bob))
            // A DM already recorded still takes a new signature at the cap, its newest four kept.
            copies.recordReseals(bob, listOf(SpoolCopies.Record("f:dm-2", "5ec2", 2L)), now = 2 * hour)
            val records = copies.debtRecords(bob)
            assertEquals(SpoolCopies.MAX_DEBT_IDS, records.size)
            assertFalse("f:dm-101" in records)
            assertEquals(setOf("5ea2", "5eb2", "5ec2"), records.getValue("f:dm-2"))
            // And the store keeps exactly that across a restart.
            copies.flush()
            val second = SpoolCopies(ledger)
            second.load(3 * hour)
            assertEquals(records, second.debtRecords(bob))
        }

    @Test
    fun `custody's copy of a recorded re-seal takes the push past eight by its signature, and an original can't`() =
        runTest {
            // A DM past custody's day, whose 8 pushes an earlier run spent, its re-seal carried by custody.
            val copies = SpoolCopies()
            copies.floor()
            copies.fill(key1, resealed = true)
            copies.runInsideTheFloor(listOf(session2), key1)
            val count = ScopeCopyCount(copies, relay, clock = { 2 * hour }, ttlOf = { until })
            assertFalse("an original's signature was never recorded", count.counts(session2, "k1-orig", dm1, sigHex = "0riginal"))
            assertFalse("no signature, not held: nothing", count.counts(session2, "k1-c", dm1))
            assertTrue(count.counts(session2, "k1-c", dm1, sigHex = sigOf(key1)))
            count.pushed(session2, "k1-c", dm1)
            assertEquals(9, copies.pushes(relay, key1))
            assertFalse("once per entry", count.counts(session2, "k1-c2", dm1, sigHex = sigOf(key1)))
        }

    @Test
    fun `the push past eight lapses with the floor, and the place stays`() =
        runTest {
            val copies = SpoolCopies()
            copies.floor()
            copies.fill(key1, resealed = true)
            copies.fill(key2, resealed = false)
            copies.runInsideTheFloor(listOf(session2), key1, key2)
            val count = ScopeCopyCount(copies, relay, clock = { 7 * hour }, ttlOf = { until })
            // The floor stamped at [hour] ends at 7 h.
            copies.expire(7 * hour)
            assertEquals(null, copies.debtTag(bob))
            assertFalse("the push past eight has lapsed", count.counts(session2, "k1-r", dm1, sigHex = sigOf(key1)))
            assertTrue("the place lasts the entry's life, for any copy now", count.counts(session2, "k2-r", dm2))
        }

    @Test
    fun `a floor debt survives a restart and ends with its floor`() =
        runTest {
            val ledger = MemoryCopyLedger()
            val first = SpoolCopies(ledger)
            first.load(0L)
            first.floor()
            first.fill(key1, resealed = true)
            first.runInsideTheFloor(listOf(session1), key1)
            first.flush()
            val second = SpoolCopies(ledger)
            second.load(3 * hour)
            assertEquals(2L, second.debtTag(bob))
            second.grantOwed(listOf(session2))
            assertTrue("the recorded signature survives", second.mayPush(relay, key1, session2.idHex, "k1-c", sigHex = sigOf(key1)))
            second.expire(7 * hour)
            second.flush()
            assertTrue("the ended debt's row is deleted", bob !in ledger.debts)
        }

    @Test
    fun `a refund floor ends at its stamp plus the floor, and a peer never refunded has none`() {
        // Revision 207's floor's-end gate.
        val copies = SpoolCopies()
        assertTrue("never refunded", copies.refundFloorEnded(bob, now = 0L))
        copies.floor()
        assertFalse("a millisecond short", copies.refundFloorEnded(bob, now = hour + SpoolCopies.REFUND_FLOOR_MS - 1))
        assertTrue("at the floor", copies.refundFloorEnded(bob, now = hour + SpoolCopies.REFUND_FLOOR_MS))
    }

    /** [countKey] at [places] scopes, an original and a re-seal into each: 2 × [places] pushes. */
    private fun SpoolCopies.fillAt(
        countKey: String,
        places: Int,
    ) {
        val life = 40 * hour
        (1..places).forEach { onPushed(relay, countKey, bob, "s$it", "$countKey-o$it", life) }
        (1..places).forEach { onPushed(relay, countKey, bob, "s$it", "$countKey-r$it", life) }
    }

    @Test
    fun `a recorded re-seal takes the push past eight into the owed scope an unrecorded copy took as an ordinary place`() =
        runTest {
            // Revision 203: three places and six pushes, so the owed session's scope is an ordinary free place. Two unrecorded
            // copies (an older re-seal under a session the peer lost, say) take it before the run is judged; the debt's grant
            // then needs no place but still counts one of the floor's four (revision 208), and the recorded re-seal reaches the
            // owed scope at eight pushes.
            val copies = SpoolCopies()
            copies.floor()
            copies.fillAt(key1, places = 3)
            assertEquals(6, copies.pushes(relay, key1))
            val count = ScopeCopyCount(copies, relay, clock = { 2 * hour }, ttlOf = { until })
            listOf("k1-old1", "k1-old2").forEach {
                assertTrue(count.counts(session2, it, dm1, sigHex = "01d$it"))
                count.pushed(session2, it, dm1)
            }
            assertEquals(8, copies.pushes(relay, key1))
            assertTrue(session2.idHex in copies.places(relay, key1))
            copies.runInsideTheFloor(listOf(session2), key1)
            assertFalse("an original", count.counts(session2, "k1-orig", dm1, sigHex = "0riginal"))
            assertFalse("an unrecorded copy", count.counts(session2, "k1-old3", dm1, sigHex = "01d3"))
            assertFalse("not into another counted scope", count.counts(setScope(2L, 9), "k1-x", dm1, sigHex = sigOf(key1)))
            assertTrue("the recorded re-seal", count.counts(session2, "k1-r", dm1, sigHex = sigOf(key1)))
            count.pushed(session2, "k1-r", dm1)
            assertEquals("pushes read 9", 9, copies.pushes(relay, key1))
            assertEquals("no extra place", 4, copies.places(relay, key1).size)
            assertEquals("the grant counted", setOf(session2.idHex), copies.countOf(key1).single().floorPlaces)
            assertFalse("once per entry", count.counts(session2, "k1-r2", dm1, sigHex = sigOf(key1)))
        }

    @Test
    fun `a newer floored debt for another session takes its own push past the cap, once per owed session`() =
        runTest {
            // Revision 204: the S2 debt's recorded re-seal spent the push past 8 in S2's scope, an ordinary place an unrecorded
            // copy took first; a later floored run owing S3, the session the peer now reads, must still reach S3's scope.
            val ledger = MemoryCopyLedger()
            val copies = SpoolCopies(ledger)
            copies.load(0L)
            copies.floor()
            copies.fillAt(key1, places = 3)
            val count = ScopeCopyCount(copies, relay, clock = { 2 * hour }, ttlOf = { until })
            listOf("k1-old1", "k1-old2").forEach {
                assertTrue(count.counts(session2, it, dm1, sigHex = "01d$it"))
                count.pushed(session2, it, dm1)
            }
            copies.runInsideTheFloor(listOf(session2), key1)
            assertTrue("S2's recorded re-seal", count.counts(session2, "k1-r2", dm1, sigHex = sigOf(key1)))
            count.pushed(session2, "k1-r2", dm1)
            assertEquals(9, copies.pushes(relay, key1))
            // A floored run owing S3 replaces the debt; its re-seal is recorded and S3's scope granted as the entry's bonus.
            val session3 = setScope(3L, 3)
            copies.judgeRun(bob, lossSessionTag = 3L, recordedAt = 3 * hour, now = 3 * hour, table = listOf(session2, session3)) {
                setOf(1L, 2L, 3L)
            }
            copies.recordReseals(bob, listOf(SpoolCopies.Record(key1, "5e3", 3L)), now = 3 * hour)
            copies.grantOwed(listOf(session2, session3))
            assertFalse("an original", count.counts(session3, "k1-orig", dm1, sigHex = "0riginal"))
            assertTrue("S3's recorded re-seal", count.counts(session3, "k1-r3", dm1, sigHex = "5e3"))
            count.pushed(session3, "k1-r3", dm1)
            assertEquals("pushes read 10", 10, copies.pushes(relay, key1))
            assertEquals(5, copies.places(relay, key1).size)
            assertFalse("once per owed session", count.counts(session3, "k1-r3b", dm1, sigHex = "5e3"))
            // Which scopes spent theirs survives a restart.
            copies.flush()
            val second = SpoolCopies(ledger)
            second.load(3 * hour)
            val again = ScopeCopyCount(second, relay, clock = { 3 * hour }, ttlOf = { until })
            assertFalse("still spent after a restart", again.counts(session3, "k1-r3c", dm1, sigHex = "5e3"))
            assertTrue("its own re-push stays free", again.counts(session3, "k1-r3", dm1, sigHex = "5e3"))
        }

    @Test
    fun `past four floored losses the fifth owed session gets nothing, its cause stays pending, and the floor's end refunds`() =
        runTest {
            // Revision 205: one place and one push past the cap per owed session, until the entry has four of each this floor.
            val copies = SpoolCopies()
            copies.floor()
            copies.fillAt(key1, places = 4)
            assertEquals(8, copies.pushes(relay, key1))
            val count = ScopeCopyCount(copies, relay, clock = { 2 * hour }, ttlOf = { until })
            val sessions = (2..6).map { setScope(it.toLong(), it.toByte()) }
            for ((i, session) in sessions.withIndex()) {
                val tag = session.sessionTag!!
                val now = 2 * hour + i * 10 * 60_000L
                val outcome = copies.judgeRun(bob, lossSessionTag = tag, recordedAt = now, now = now, table = sessions) { (1L..6L).toSet() }
                // Revision 206: a capped floored run's cause stays pending, so the floor's end refunds it.
                val capped = i >= SpoolCopies.MAX_FLOOR_GRANTS
                assertEquals("run $tag", if (capped) SpoolCopies.RunOutcome.PENDING else SpoolCopies.RunOutcome.FINAL, outcome)
                copies.recordReseals(bob, listOf(SpoolCopies.Record(key1, "5e$tag", tag)), now = now)
                copies.grantOwed(sessions)
                assertEquals(tag, copies.debtTag(bob))
                if (i < SpoolCopies.MAX_FLOOR_GRANTS) {
                    assertTrue("owed session $tag", count.counts(session, "k1-r$tag", dm1, sigHex = "5e$tag"))
                    count.pushed(session, "k1-r$tag", dm1)
                } else {
                    assertFalse("the fifth owed session", count.counts(session, "k1-r$tag", dm1, sigHex = "5e$tag"))
                }
            }
            assertEquals("pushes within a floor: 8 + 4", 12, copies.pushes(relay, key1))
            assertEquals("places: 4 + 4", 8, copies.places(relay, key1).size)
            // The floor ends at 7 h; the pending cause, judged again, refunds and starts the next floor with its grants cleared.
            assertEquals(
                SpoolCopies.RunOutcome.REFUNDED,
                copies.judgeRun(bob, lossSessionTag = 6L, recordedAt = 6 * hour, now = 8 * hour, table = sessions) { (1L..6L).toSet() },
            )
            assertEquals(0, copies.pushes(relay, key1))
        }

    @Test
    fun `a floored run counts toward the four whether its scope was new to the entry or an ordinary place`() =
        runTest {
            // Revision 208: key1 holds sessions 2 to 5's scopes as ordinary places, an original in each. Four floored runs owing
            // them each count one of the floor's four grants though none needs a place, and the fifth, owing session 6, is past
            // them: no place, and its cause stays pending for the floor's end (revision 206).
            val copies = SpoolCopies()
            copies.floor()
            val sessions = (2..6).map { setScope(it.toLong(), it.toByte()) }
            sessions.take(SpoolCopies.MAX_PLACES).forEach {
                copies.onPushed(relay, key1, bob, it.idHex, "k1-o${it.sessionTag}", 40 * hour)
            }
            for ((i, session) in sessions.withIndex()) {
                val tag = session.sessionTag!!
                val now = 2 * hour + i * 10 * 60_000L
                val outcome = copies.judgeRun(bob, lossSessionTag = tag, recordedAt = now, now = now, table = sessions) { (1L..6L).toSet() }
                val capped = i >= SpoolCopies.MAX_FLOOR_GRANTS
                assertEquals("run $tag", if (capped) SpoolCopies.RunOutcome.PENDING else SpoolCopies.RunOutcome.FINAL, outcome)
                copies.recordReseals(bob, listOf(SpoolCopies.Record(key1, "5e$tag", tag)), now = now)
                copies.grantOwed(sessions)
            }
            val view = copies.countOf(key1).single()
            assertEquals("each floored run counted one", sessions.take(4).map { it.idHex }.toSet(), view.floorPlaces)
            val count = ScopeCopyCount(copies, relay, clock = { 3 * hour }, ttlOf = { until })
            assertFalse("the fifth owed session gains no place", count.counts(sessions[4], "k1-r6", dm1, sigHex = "5e6"))
        }

    @Test
    fun `past four floored runs no push past the count, even into the owed scope held as an ordinary place`() =
        runTest {
            // Revision 208: four floored runs (sessions 2 to 5) grant key1 their scopes while it holds two places. Unrecorded
            // copies then take session 6's scope as an ordinary place and bring the entry to 8 pushes. The fifth floored run,
            // owing session 6, grants nothing, so its recorded re-seal is refused at the count.
            val copies = SpoolCopies()
            copies.floor()
            copies.fillAt(key1, places = 2)
            val sessions = (2..6).map { setScope(it.toLong(), it.toByte()) }
            val count = ScopeCopyCount(copies, relay, clock = { 3 * hour }, ttlOf = { until })
            for ((i, session) in sessions.withIndex()) {
                val tag = session.sessionTag!!
                val now = 2 * hour + i * 10 * 60_000L
                if (tag == 6L) {
                    (1..4).forEach {
                        assertTrue(count.counts(session, "k1-old$it", dm1, sigHex = "01d$it"))
                        count.pushed(session, "k1-old$it", dm1)
                    }
                    assertEquals(8, copies.pushes(relay, key1))
                }
                val outcome = copies.judgeRun(bob, lossSessionTag = tag, recordedAt = now, now = now, table = sessions) { (1L..6L).toSet() }
                val capped = i >= SpoolCopies.MAX_FLOOR_GRANTS
                assertEquals("run $tag", if (capped) SpoolCopies.RunOutcome.PENDING else SpoolCopies.RunOutcome.FINAL, outcome)
                copies.recordReseals(bob, listOf(SpoolCopies.Record(key1, "5e$tag", tag)), now = now)
                copies.grantOwed(sessions)
            }
            assertFalse("the fifth floored run's re-seal", count.counts(sessions[4], "k1-r6", dm1, sigHex = "5e6"))
            assertEquals(8, copies.pushes(relay, key1))
            assertTrue(
                copies
                    .countOf(key1)
                    .single()
                    .floorPushes
                    .isEmpty(),
            )
        }

    @Test
    fun `a refund's grant reaches a recorded entry no floor grant has reached yet`() =
        runTest {
            // Revision 208: the floored run's debt for session 2 records key1, but session 2's scope isn't in the table yet, and
            // session 1's, the refund's owed place, arrives first: key1 takes it as any entry does.
            val copies = SpoolCopies()
            copies.floor()
            copies.fill(key1, resealed = false)
            val elsewhere = setScope(9L, 9)
            assertEquals(
                SpoolCopies.RunOutcome.FINAL,
                copies.judgeRun(bob, lossSessionTag = 2L, recordedAt = 2 * hour, now = 2 * hour, table = listOf(elsewhere)) {
                    setOf(1L, 2L, 9L)
                },
            )
            copies.recordReseals(bob, listOf(SpoolCopies.Record(key1, sigOf(key1), 2L)), now = 2 * hour)
            copies.grantOwed(listOf(elsewhere, session1))
            assertTrue("the recorded entry takes the refund's place", copies.mayPush(relay, key1, session1.idHex, "k1-s1"))
            // Session 2's scope arrives: the floor grant replaces the unspent refund place (revision 165), kept for the re-seal.
            copies.grantOwed(listOf(elsewhere, session1, session2))
            assertFalse("an original", copies.mayPush(relay, key1, session2.idHex, "k1-orig", sigHex = "0riginal"))
            assertTrue(copies.mayPush(relay, key1, session2.idHex, "k1-r", sigHex = sigOf(key1)))
        }

    @Test
    fun `no push past twelve, even when a push admitted below eight was counted past it`() =
        runTest {
            // Revision 208's hard bound: two pushes admitted at 7 are both counted, so the second lands at 9 outside the floor's
            // grants and unmarked. The floor's four pushes past the count would then read 13; the entry stops at 12.
            val copies = SpoolCopies()
            copies.floor()
            copies.fillAt(key1, places = 3)
            copies.onPushed(relay, key1, bob, "s1", "$key1-r1b", 40 * hour)
            assertEquals(7, copies.pushes(relay, key1))
            assertTrue(copies.mayPush(relay, key1, "s4", "k1-race-a"))
            assertTrue(copies.mayPush(relay, key1, "s1", "k1-race-b"))
            copies.onPushed(relay, key1, bob, "s4", "k1-race-a", 40 * hour)
            copies.onPushed(relay, key1, bob, "s1", "k1-race-b", 40 * hour)
            assertEquals(9, copies.pushes(relay, key1))
            assertTrue(
                "the overshoot is no floor push",
                copies
                    .countOf(key1)
                    .single()
                    .floorPushes
                    .isEmpty(),
            )
            val sessions = (2..5).map { setScope(it.toLong(), it.toByte()) }
            val count = ScopeCopyCount(copies, relay, clock = { 3 * hour }, ttlOf = { until })
            val admitted =
                sessions.withIndex().map { (i, session) ->
                    val tag = session.sessionTag!!
                    val now = 2 * hour + i * 10 * 60_000L
                    copies.judgeRun(bob, lossSessionTag = tag, recordedAt = now, now = now, table = sessions) { (1L..6L).toSet() }
                    copies.recordReseals(bob, listOf(SpoolCopies.Record(key1, "5e$tag", tag)), now = now)
                    copies.grantOwed(sessions)
                    count.counts(session, "k1-r$tag", dm1, sigHex = "5e$tag").also { if (it) count.pushed(session, "k1-r$tag", dm1) }
                }
            assertEquals("three floor pushes reach 12, the fourth is refused", listOf(true, true, true, false), admitted)
            assertEquals(SpoolCopies.MAX_PUSHES + SpoolCopies.MAX_FLOOR_GRANTS, copies.pushes(relay, key1))
            assertFalse("nothing more at 12", copies.mayPush(relay, key1, "s1", "k1-more", free = false))
            assertTrue("a counted blob's free re-push spends nothing, so it stays free", copies.mayPush(relay, key1, "s1", "k1-race-b"))
        }

    @Test
    fun `two floor pushes admitted together at eleven count to twelve, not thirteen`() =
        runTest {
            // The hard bound is checked at admission, so the count saturates where it counts too: two recorded re-seals into
            // two floor-granted scopes, both admitted at 11, would otherwise be counted to 13.
            val copies = SpoolCopies()
            copies.floor()
            copies.fillAt(key1, places = 3)
            copies.onPushed(relay, key1, bob, "s1", "$key1-r1b", 40 * hour)
            // A push admitted below 8 but counted after another took the 8th: 9, outside the floor's grants.
            assertTrue(copies.mayPush(relay, key1, "s4", "k1-race-a"))
            assertTrue(copies.mayPush(relay, key1, "s1", "k1-race-b"))
            copies.onPushed(relay, key1, bob, "s4", "k1-race-a", 40 * hour)
            copies.onPushed(relay, key1, bob, "s1", "k1-race-b", 40 * hour)
            val sessions = (2..5).map { setScope(it.toLong(), it.toByte()) }
            val count = ScopeCopyCount(copies, relay, clock = { 3 * hour }, ttlOf = { until })

            suspend fun floored(i: Int) {
                val tag = sessions[i].sessionTag!!
                val now = 2 * hour + i * 10 * 60_000L
                copies.judgeRun(bob, lossSessionTag = tag, recordedAt = now, now = now, table = sessions) { (1L..6L).toSet() }
                copies.recordReseals(bob, listOf(SpoolCopies.Record(key1, "5e$tag", tag)), now = now)
                copies.grantOwed(sessions)
            }
            // Sessions 2 and 3 take their floor pushes: 11, with two of the floor's four grants left.
            for (i in 0..1) {
                floored(i)
                val tag = sessions[i].sessionTag!!
                assertTrue(count.counts(sessions[i], "k1-r$tag", dm1, sigHex = "5e$tag"))
                count.pushed(sessions[i], "k1-r$tag", dm1)
            }
            assertEquals(11, copies.pushes(relay, key1))
            // Session 4's re-seal is admitted at 11; session 5's floored run then grants its scope, and its re-seal is admitted
            // at 11 too, before either is counted.
            floored(2)
            assertTrue(count.counts(sessions[2], "k1-r4", dm1, sigHex = "5e4"))
            floored(3)
            assertTrue(count.counts(sessions[3], "k1-r5", dm1, sigHex = "5e5"))
            count.pushed(sessions[2], "k1-r4", dm1)
            count.pushed(sessions[3], "k1-r5", dm1)
            assertEquals(SpoolCopies.MAX_PUSHES + SpoolCopies.MAX_FLOOR_GRANTS, copies.pushes(relay, key1))
        }

    @Test
    fun `a refund's grant leaves alone a bonus a floor grant set in the same floor`() =
        runTest {
            // Revision 206: the floor debt for S2 grants key1 S2's scope as its bonus; a newer floored run (S3) replaces the debt
            // before S3's scope exists, and then session 1's scope, the refund's owed place, reaches the table.
            val copies = SpoolCopies()
            copies.floor()
            copies.fill(key1, resealed = false)
            copies.runInsideTheFloor(listOf(session2), key1)
            copies.judgeRun(bob, lossSessionTag = 3L, recordedAt = 3 * hour, now = 3 * hour, table = listOf(session2)) { setOf(1L, 2L, 3L) }
            assertEquals(3L, copies.debtTag(bob))
            copies.grantOwed(listOf(session1, session2))
            assertTrue("the floor grant's bonus stands", copies.mayPush(relay, key1, session2.idHex, "k1-s2"))
            assertFalse("the refund's grant took no second place", copies.mayPush(relay, key1, session1.idHex, "k1-s1"))
        }

    @Test
    fun `the kept place holds back only a floor grant's bonus, never a refund-granted place, a profile's or pqkeys' included`() =
        runTest {
            // Revision 206's conformance with 202: a refund owing session 1 grants its scope to every entry; a floored run then
            // names session 1 too, so the debt's granted scope is the refund's. That place is the refund's, so nothing is held.
            val copies = SpoolCopies()
            assertTrue(copies.refund(bob, now = hour, lossSessionTag = 1L))
            copies.fillAt(key1, places = 3)
            val profile = "f:profile-1:$bob"
            (1..3).forEach { copies.onPushed(relay, profile, bob, "s$it", "p$it", 40 * hour) }
            copies.grantOwed(listOf(session1))
            assertEquals(
                SpoolCopies.RunOutcome.FINAL,
                copies.judgeRun(bob, lossSessionTag = 1L, recordedAt = 2 * hour, now = 2 * hour, table = listOf(session1)) { setOf(1L) },
            )
            copies.recordReseals(bob, listOf(SpoolCopies.Record(key1, sigOf(key1), 1L)), now = 2 * hour)
            copies.grantOwedAndFlush(listOf(session1))
            assertEquals(1L, copies.debtTag(bob))
            assertTrue(
                "a DM's original takes the refund's place",
                copies.mayPush(relay, key1, session1.idHex, "k1-orig", sigHex = "0riginal"),
            )
            assertTrue("a listing of it counts", copies.onListed(relay, key1, bob, session1.idHex, "k1-orig", until))
            assertTrue("the profile is never held back", copies.mayPush(relay, profile, session1.idHex, "p-s1"))
            assertTrue(copies.onListed(relay, profile, bob, session1.idHex, "p-s1", until))
        }

    @Test
    fun `with four places the owed scope is the debt's bonus, and the recorded re-seal takes the push past eight there`() =
        runTest {
            // Revision 203's control: four places and eight pushes, so the owed scope is the entry's unspent bonus, which the
            // debt keeps for a recorded copy.
            val copies = SpoolCopies()
            copies.floor()
            copies.fillAt(key1, places = 3)
            copies.onPushed(relay, key1, bob, "s4", "$key1-o4", 40 * hour)
            copies.onPushed(relay, key1, bob, "s4", "$key1-r4", 40 * hour)
            assertEquals(8, copies.pushes(relay, key1))
            copies.runInsideTheFloor(listOf(session2), key1)
            val count = ScopeCopyCount(copies, relay, clock = { 2 * hour }, ttlOf = { until })
            assertFalse("an original", count.counts(session2, "k1-orig", dm1, sigHex = "0riginal"))
            assertTrue("the recorded re-seal", count.counts(session2, "k1-r", dm1, sigHex = sigOf(key1)))
            count.pushed(session2, "k1-r", dm1)
            assertEquals(9, copies.pushes(relay, key1))
            assertEquals(5, copies.places(relay, key1).size)
            assertFalse("once per entry", count.counts(session2, "k1-r2", dm1, sigHex = sigOf(key1)))
        }
}

/** A [SpoolCopyLedger] in memory: one shared by two [SpoolCopies] stands in for one phone across a restart. */
class MemoryCopyLedger : SpoolCopyLedger {
    val rows = LinkedHashMap<Pair<String, String>, SpoolCopyLedger.Row>()
    val refunds = HashMap<String, SpoolCopyLedger.Refund>()
    val debts = HashMap<String, SpoolCopyLedger.Debt>()

    override suspend fun load(now: Long): SpoolCopyLedger.Stored =
        SpoolCopyLedger.Stored(rows.values.filter { it.expiresAt > now }, refunds.toMap(), debts.toMap())

    override suspend fun write(changes: SpoolCopyLedger.Changes) {
        changes.deletes.forEach { rows.remove(it) }
        changes.rows.forEach { rows[it.spoolKey to it.countKey] = it }
        changes.refundDeletes.forEach { refunds.remove(it) }
        refunds.putAll(changes.refunds)
        changes.debtDeletes.forEach { debts.remove(it) }
        debts.putAll(changes.debts)
    }
}

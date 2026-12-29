package app.getknit.knit.mesh.spool

import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.RatchetInit
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ScopeCopyCount]: one relay's copy count as a heal round asks it of a scope (the session-set contract §11). */
class ScopeCopyCountTest {
    private val alice = "aaaaaaaaaaaaaaaaaaaaaaaaae"
    private val bob = "bbbbbbbbbbbbbbbbbbbbbbbbbe"
    private val init = ByteArray(32) { 5 }
    private val relay = "relay-1"

    // The phone's wall clock as the count reads it: ahead of every stamp unless a case steps it.
    private var wall = Long.MAX_VALUE / 2

    private fun scope(
        n: Int,
        set: Boolean,
        restoreAnchor: Boolean = false,
        ids: Set<String>? = null,
        tag: Long? = null,
    ): Scope {
        val root = ByteArray(32) { n.toByte() }
        return Scope(
            id = ScopeCrypto.dmScopeId(root, alice, bob),
            keys = ScopeCrypto.dmSealKeys(root, alice, bob),
            bounds = ScopeRegistry.DEFAULT_BOUNDS,
            retiring = restoreAnchor,
            peerId = bob,
            resetInit = init.takeIf { restoreAnchor },
            set = set,
            rank = RelayRank(bob, n - 1, 0L).takeIf { set },
            restoreAnchor = restoreAnchor,
            anchorFrameIds = ids,
            sessionTag = tag,
        )
    }

    /**
     * A restored set phone toward a peer away for days: §6's retries fill its set to the cap of four sessions, each with a
     * scope, and the declaration goes into all four and into the carried anchor, the one scope the peer still reads.
     */
    @Test
    fun `a declaration into four set scopes still reaches the restore's anchor`() {
        val declaration =
            dmFrame(
                "decl",
                from = alice,
                to = bob,
                header = RatchetHeader(1, ByteArray(32) { 7 }, 0, 0, RatchetInit(init, 1, 9L), RatchetHeader.FLAG_RESET),
            ).envelope
        val copies = SpoolCopies()
        val count = ScopeCopyCount(copies, relay, { wall }) { it.bounds.ttlMs }
        val sets = (1..4).map { scope(it, set = true) }
        val anchor = scope(9, set = false, restoreAnchor = true, ids = setOf(declaration.id))
        sets.forEachIndexed { i, s ->
            assertTrue("set scope ${i + 1} takes it", count.counts(s, "b$i", declaration))
            count.pushed(s, "b$i", declaration)
        }
        // Revision 155: the anchor's copy of a declaration spends no place, so a full set of four leaves it its way in.
        assertTrue("the anchor takes it too", count.counts(anchor, "b-anchor", declaration))
        count.pushed(anchor, "b-anchor", declaration)
        val key = SpoolCopies.key(declaration, bob)
        assertEquals("its push counts", 5, copies.pushes(relay, key))
        assertEquals("its place doesn't", sets.map { it.idHex }.toSet(), copies.places(relay, key))
        assertFalse("a fifth set scope stays held aside", count.counts(scope(5, set = true), "b5", declaration))
    }

    /** Revision 155 exempts the declaration alone: any other frame of ours into the anchor spends a place like any copy. */
    @Test
    fun `only a declaration's anchor copy is exempt from the places`() {
        val dm = dmFrame("dm", from = alice, to = bob).envelope
        val count = ScopeCopyCount(SpoolCopies(), relay, { wall }) { it.bounds.ttlMs }
        (1..4).forEach { n ->
            val s = scope(n, set = true)
            count.pushed(s, "b$n", dm)
        }
        assertFalse("an anchor not naming it", count.counts(scope(9, set = false, restoreAnchor = true, ids = setOf("decl")), "b-a", dm))
        assertFalse("a classical anchor", count.counts(scope(8, set = false, restoreAnchor = true), "b-c", dm))
    }

    /** An anchor whose declaration recorded no frame (an empty list, the ratchet's id still unknown) exempts nothing. */
    @Test
    fun `an anchor with an empty id list exempts no copy from the places`() {
        val declaration =
            dmFrame(
                "decl",
                from = alice,
                to = bob,
                header = RatchetHeader(1, ByteArray(32) { 7 }, 0, 0, RatchetInit(init, 1, 9L), RatchetHeader.FLAG_RESET),
            ).envelope
        val count = ScopeCopyCount(SpoolCopies(), relay, { wall }) { it.bounds.ttlMs }
        (1..4).forEach { n -> count.pushed(scope(n, set = true), "b$n", declaration) }
        val anchor = scope(9, set = false, restoreAnchor = true, ids = emptySet())
        assertFalse(count.counts(anchor, "b-anchor", declaration))
    }

    // Revision 166: the pair scope (spec §3.5) is one fixed scope per peer, so a copy into it spends no place. It still spends
    // a push. The entry below already holds four set scopes.
    private fun pairScope(): Scope {
        val secret = ByteArray(32) { 42 }
        return Scope(
            id = ScopeCrypto.pairScopeId(secret, alice, bob),
            keys = ScopeCrypto.pairSealKeys(secret, alice, bob),
            bounds = ScopeRegistry.DEFAULT_BOUNDS,
            peerId = bob,
            pair = true,
        )
    }

    private fun fourSets() = (1..4).map { scope(it, set = true) }

    @Test
    fun `a frame at four places still goes into the pair scope, spending a push and no place`() {
        val dm = dmFrame("dm", from = alice, to = bob).envelope
        val copies = SpoolCopies()
        val count = ScopeCopyCount(copies, relay, { wall }) { it.bounds.ttlMs }
        fourSets().forEachIndexed { i, s -> count.pushed(s, "b$i", dm) }
        val key = SpoolCopies.key(dm, bob)
        assertTrue("the pair scope takes it", count.counts(pairScope(), "b-pair", dm))
        count.pushed(pairScope(), "b-pair", dm)
        assertEquals("its push counts", 5, copies.pushes(relay, key))
        assertEquals("its place doesn't", fourSets().map { it.idHex }.toSet(), copies.places(relay, key))
        assertFalse("any other new scope stays refused", count.counts(scope(5, set = true), "b5", dm))
    }

    @Test
    fun `the profile and the pqkeys wrapper at four places still go into the pair scope`() {
        val profile = profileFrame("profile-a-1", from = alice).envelope
        val pqkeys = pqKeysFrame("pq-1", from = alice).envelope
        val copies = SpoolCopies()
        val count = ScopeCopyCount(copies, relay, { wall }) { it.bounds.ttlMs }
        fourSets().forEachIndexed { i, s ->
            count.pushed(s, "p$i", profile)
            count.pushed(s, "k$i", pqkeys)
        }
        for ((env, blob) in listOf(profile to "p-pair", pqkeys to "k-pair")) {
            val key = SpoolCopies.key(env, bob)
            assertTrue(env.type, count.counts(pairScope(), blob, env))
            count.pushed(pairScope(), blob, env)
            assertEquals(env.type, 5, copies.pushes(relay, key))
            assertEquals(env.type, fourSets().map { it.idHex }.toSet(), copies.places(relay, key))
            assertFalse(env.type, count.counts(scope(5, set = true), "$blob-5", env))
        }
    }

    @Test
    fun `an attachment at four places still goes into the pair scope, spending no place`() {
        val ref = ScopeAttachments.Ref("hash-1", "image/jpeg", 1_000L)
        val copies = SpoolCopies()
        val count = ScopeCopyCount(copies, relay, { wall }) { it.bounds.ttlMs }
        fourSets().forEachIndexed { i, s -> count.attachmentTaken(s, ref, "a$i", listed = false) }
        val key = SpoolCopies.attachmentKey(bob, ref.aHash)
        assertTrue("the pair scope takes it", count.attachmentMayPush(pairScope(), ref.aHash, "a-pair"))
        count.attachmentTaken(pairScope(), ref, "a-pair", listed = false)
        assertEquals("no push spent", 0, copies.pushes(relay, key))
        assertEquals("no place spent", fourSets().map { it.idHex }.toSet(), copies.places(relay, key))
        assertFalse("any other new scope stays refused", count.attachmentMayPush(scope(5, set = true), ref.aHash, "a5"))
    }

    @Test
    fun `a copy a listing finds in the pair scope is counted without a place`() {
        val dm = dmFrame("dm", from = alice, to = bob).envelope
        val ref = ScopeAttachments.Ref("hash-1", "image/jpeg", 1_000L)
        val copies = SpoolCopies()
        val count = ScopeCopyCount(copies, relay, { wall }) { it.bounds.ttlMs }
        fourSets().forEachIndexed { i, s ->
            count.pushed(s, "b$i", dm)
            count.attachmentTaken(s, ref, "a$i", listed = false)
        }
        val key = SpoolCopies.key(dm, bob)
        assertTrue("the frame's copy is counted", count.listed(pairScope(), "b-pair", dm))
        assertEquals("a listing spends no push", 4, copies.pushes(relay, key))
        assertEquals(fourSets().map { it.idHex }.toSet(), copies.places(relay, key))
        assertFalse("a listing in another new scope isn't", count.listed(scope(5, set = true), "b5", dm))
        val aKey = SpoolCopies.attachmentKey(bob, ref.aHash)
        count.attachmentTaken(pairScope(), ref, "a-pair", listed = true)
        assertEquals("the attachment's either", fourSets().map { it.idHex }.toSet(), copies.places(relay, aKey))
        assertFalse(count.attachmentMayPush(scope(5, set = true), ref.aHash, "a5"))
    }

    @Test
    fun `at eight pushes a frame's copy into the pair scope is refused`() {
        val dm = dmFrame("dm", from = alice, to = bob).envelope
        val copies = SpoolCopies()
        val count = ScopeCopyCount(copies, relay, { wall }) { it.bounds.ttlMs }
        val sets = fourSets()
        sets.forEachIndexed { i, s -> count.pushed(s, "b$i", dm) }
        // Four re-seals (new signatures) into the counted scopes spend the rest of the pushes.
        sets.forEachIndexed { i, s -> count.pushed(s, "r$i", dm) }
        assertEquals(SpoolCopies.MAX_PUSHES, copies.pushes(relay, SpoolCopies.key(dm, bob)))
        assertFalse(count.counts(pairScope(), "b-pair", dm))
    }

    // Revision 163: our own confirmed declaration's re-seal run, refunding with the declared session's root tag. The set held
    // four scopes, each took the frame; the declared session (tag 5) is the one the peer adopted and the only one it reads.
    private val declaredTag = 5L
    private val hour = 60 * 60_000L

    private fun fullSet() = (1..4).map { scope(it, set = true, tag = it.toLong()) }

    private fun declared() = scope(5, set = true, tag = declaredTag)

    private suspend fun SpoolCopies.confirmed(
        at: Long,
        table: List<Scope>,
    ) = refundRun(bob, at, declaredTag, table)

    @Test
    fun `our confirmed declaration frees one place, for the declared session's scope only`() =
        runTest {
            val dm = dmFrame("dm", from = alice, to = bob).envelope
            val copies = SpoolCopies()
            val count = ScopeCopyCount(copies, relay, { wall }) { it.bounds.ttlMs }
            fullSet().forEachIndexed { i, s -> count.pushed(s, "b$i", dm) }
            assertFalse("full: the declared scope is a fifth", count.counts(declared(), "r5", dm))
            assertTrue(copies.confirmed(at = hour, table = fullSet() + declared()))
            assertTrue("the re-seal into the declared scope", count.counts(declared(), "r5", dm))
            count.pushed(declared(), "r5", dm)
            assertFalse("any other new scope", count.counts(scope(6, set = true, tag = 6L), "r6", dm))
        }

    @Test
    fun `the freed place serves every own frame toward the peer`() =
        runTest {
            val profile = profileFrame("profile-a-1", from = alice).envelope
            val pqkeys = pqKeysFrame("pq-1", from = alice).envelope
            val ref = ScopeAttachments.Ref("hash-1", "image/jpeg", 1_000L)
            val copies = SpoolCopies()
            val count = ScopeCopyCount(copies, relay, { wall }) { it.bounds.ttlMs }
            fullSet().forEachIndexed { i, s ->
                count.pushed(s, "p$i", profile)
                count.pushed(s, "k$i", pqkeys)
                count.attachmentTaken(s, ref, "a$i", listed = false)
            }
            assertFalse(count.counts(declared(), "p5", profile))
            assertFalse(count.counts(declared(), "k5", pqkeys))
            assertFalse(count.attachmentMayPush(declared(), ref.aHash, "a5"))
            assertTrue(copies.confirmed(at = hour, table = fullSet() + declared()))
            assertTrue("the profile", count.counts(declared(), "p5", profile))
            assertTrue("the pqkeys wrapper", count.counts(declared(), "k5", pqkeys))
            assertTrue("the attachment", count.attachmentMayPush(declared(), ref.aHash, "a5"))
            val other = scope(6, set = true, tag = 6L)
            assertFalse(count.counts(other, "p6", profile))
            assertFalse(count.attachmentMayPush(other, ref.aHash, "a6"))
        }

    @Test
    fun `inside the floor nothing is freed, whichever cause took the last refund`() =
        runTest {
            val dm = dmFrame("dm", from = alice, to = bob).envelope
            // A heard loss (revision 120) took the refund first; our declaration confirms an hour later.
            val afterLoss = SpoolCopies()
            val count = ScopeCopyCount(afterLoss, relay, { wall }) { it.bounds.ttlMs }
            fullSet().forEachIndexed { i, s -> count.pushed(s, "b$i", dm) }
            assertTrue(afterLoss.refundRun(bob, hour, lossSessionTag = 9L, table = fullSet()))
            assertFalse("inside the floor", afterLoss.confirmed(at = 2 * hour, table = fullSet() + declared()))
            assertFalse(count.counts(declared(), "r5", dm))
            // Our declaration took it first; a second confirmation inside the floor frees nothing more.
            val afterOurs = SpoolCopies()
            val ours = ScopeCopyCount(afterOurs, relay, { wall }) { it.bounds.ttlMs }
            fullSet().forEachIndexed { i, s -> ours.pushed(s, "b$i", dm) }
            assertTrue(afterOurs.confirmed(at = hour, table = fullSet() + declared()))
            ours.pushed(declared(), "r5", dm)
            val next = scope(7, set = true, tag = 7L)
            assertFalse(afterOurs.refundRun(bob, 2 * hour, lossSessionTag = 7L, table = fullSet() + declared() + next))
            assertFalse("no second place inside the floor", ours.counts(next, "r7", dm))
        }

    @Test
    fun `a confirmation's refund lapses once the declared session is no longer held`() =
        runTest {
            val dm = dmFrame("dm", from = alice, to = bob).envelope
            val copies = SpoolCopies()
            val count = ScopeCopyCount(copies, relay, { wall }) { it.bounds.ttlMs }
            fullSet().forEachIndexed { i, s -> count.pushed(s, "b$i", dm) }
            val outcome =
                copies.judgeRun(bob, declaredTag, recordedAt = hour, now = hour, table = fullSet() + declared()) { setOf(1L, 2L, 3L, 4L) }
            assertEquals(SpoolCopies.RunOutcome.FINAL, outcome)
            assertFalse(count.counts(declared(), "r5", dm))
        }

    // Revision 164: a count ends 48 h after its newest counted copy's `sentAt`. A re-seal of the frame (the same id, a new
    // signature) just before that edge counts on the same entry; one just after starts a fresh one.
    @Test
    fun `a re-seal just before the count's end counts on the same entry, one just after starts afresh`() {
        val ttl = ScopeRegistry.DEFAULT_BOUNDS.ttlMs
        val dm = dmFrame("dm", from = alice, to = bob, sentAt = 0L).envelope
        val reseal = dmFrame("dm", from = alice, to = bob, sentAt = 0L, body = byteArrayOf(9)).envelope
        val key = SpoolCopies.key(dm, bob)
        val before = SpoolCopies()
        val counted = ScopeCopyCount(before, relay, { wall }) { it.bounds.ttlMs }
        fullSet().forEachIndexed { i, s -> counted.pushed(s, "b$i", dm) }
        before.expire(ttl - 1)
        assertFalse("before the edge: still four of four", counted.counts(declared(), "r5", reseal))
        assertTrue("into a counted scope", counted.counts(fullSet().first(), "r1", reseal))
        counted.pushed(fullSet().first(), "r1", reseal)
        assertEquals("the same entry", 5, before.pushes(relay, key))
        val after = SpoolCopies()
        val fresh = ScopeCopyCount(after, relay, { wall }) { it.bounds.ttlMs }
        fullSet().forEachIndexed { i, s -> fresh.pushed(s, "b$i", dm) }
        after.expire(ttl)
        assertTrue("past the edge: a fresh count", fresh.counts(declared(), "r5", reseal))
        fresh.pushed(declared(), "r5", reseal)
        assertEquals(1, after.pushes(relay, key))
        assertEquals(setOf(declared().idHex), after.places(relay, key))
    }

    // Revision 164, stepped back twice: each step back past a count's life gives one fresh count, never one per derivation.
    // A frame sealed before the step and pushed again after it keeps its `sentAt`, so without the clamp the fresh count's end
    // would lie as far ahead of the clock as the old one's did.
    @Test
    fun `a clock stepped back twice gives one fresh count per step, not one per expire`() {
        val day = 24 * hour
        val dm = dmFrame("dm", from = alice, to = bob, sentAt = 10 * day).envelope
        val reseal = dmFrame("dm", from = alice, to = bob, sentAt = 10 * day, body = byteArrayOf(9)).envelope
        val copies = SpoolCopies()
        val count = ScopeCopyCount(copies, relay, { wall }) { it.bounds.ttlMs }
        val key = SpoolCopies.key(dm, bob)

        // A table derivation at [at]: the count's clock and its expiry read the same time.
        fun deriveAt(at: Long) {
            wall = at
            copies.expire(at)
        }
        deriveAt(10 * day)
        fullSet().forEachIndexed { i, s -> count.pushed(s, "b$i", dm) }
        // The first step back: one fresh count, filled at once.
        deriveAt(3 * day)
        val second = (5..8).map { scope(it, set = true, tag = it.toLong()) }
        second.forEachIndexed { i, s ->
            assertTrue("step 1, scope ${i + 1}", count.counts(s, "r$i", reseal))
            count.pushed(s, "r$i", reseal)
        }
        // Later derivations on the stepped-back clock keep that count.
        deriveAt(3 * day + hour)
        deriveAt(3 * day + 2 * hour)
        assertEquals(second.map { it.idHex }.toSet(), copies.places(relay, key))
        assertFalse("no fifth place on the same step", count.counts(scope(9, set = true), "r9", reseal))
        // The second step back: one more fresh count.
        deriveAt(day)
        assertTrue("step 2", count.counts(scope(9, set = true), "r9", reseal))
        count.pushed(scope(9, set = true), "r9", reseal)
        deriveAt(day + hour)
        assertEquals(setOf(scope(9, set = true).idHex), copies.places(relay, key))
    }

    // §11 under revision 164 (the supervisor's ruling): a count starts at the copy's `sentAt` when that lies at most
    // MAX_FUTURE_SKEW_MS ahead of the clock, and at now otherwise. A frame accepted inside the skew is pushable until its own
    // `sentAt` plus the TTL, so its count lasts that long too.
    @Test
    fun `a peer frame stamped just inside the skew bound keeps its count for as long as it can be pushed`() {
        val ttl = ScopeRegistry.DEFAULT_BOUNDS.ttlMs
        val t0 = 10 * 24 * hour
        wall = t0
        val sentAt = t0 + Protocol.MAX_FUTURE_SKEW_MS
        val peerDm = dmFrame("peer-dm", from = bob, to = alice, sentAt = sentAt).envelope
        val copies = SpoolCopies()
        val count = ScopeCopyCount(copies, relay, { wall }) { it.bounds.ttlMs }
        val anchor = scope(1, set = true)
        count.pushed(anchor, "p1", peerDm)
        val key = SpoolCopies.key(peerDm, bob)
        wall = sentAt + ttl - 1
        copies.expire(wall)
        assertEquals("still pushable, still counted", setOf(anchor.idHex), copies.places(relay, key))
        wall = sentAt + ttl
        copies.expire(wall)
        assertEquals("ended with its push life", emptySet<String>(), copies.places(relay, key))
    }

    // A guard: it passes on the plain clamp as well, and goes red only on the rejected reading that clamps to now plus the
    // skew bound, whose end lands on the life bound so the next correction drops it again (no other mutant tried reddens it).
    @Test
    fun `after a big step back a frame stamped far ahead keeps its one fresh count through a one-second correction`() {
        val day = 24 * hour
        val reseal = dmFrame("dm", from = alice, to = bob, sentAt = 10 * day, body = byteArrayOf(9)).envelope
        val copies = SpoolCopies()
        val count = ScopeCopyCount(copies, relay, { wall }) { it.bounds.ttlMs }
        wall = 3 * day
        copies.expire(wall)
        fullSet().forEachIndexed { i, s -> count.pushed(s, "r$i", reseal) }
        wall = 3 * day - 1_000L
        copies.expire(wall)
        assertEquals(fullSet().map { it.idHex }.toSet(), copies.places(relay, SpoolCopies.key(reseal, bob)))
        assertFalse("no fresh count", count.counts(declared(), "r5", reseal))
    }

    // Revision 164: a count stamped further ahead of this phone's clock than any copy's life can reach gives no age. After the
    // clock steps back a week, an entry counted before the step ends, and a re-seal takes fresh places.
    @Test
    fun `after the clock steps back past a count's life, the count ends and a re-seal takes fresh places`() {
        val day = 24 * hour
        val dm = dmFrame("dm", from = alice, to = bob, sentAt = 10 * day).envelope
        val reseal = dmFrame("dm", from = alice, to = bob, sentAt = 10 * day, body = byteArrayOf(9)).envelope
        val copies = SpoolCopies()
        val count = ScopeCopyCount(copies, relay, { wall }) { it.bounds.ttlMs }
        fullSet().forEachIndexed { i, s -> count.pushed(s, "b$i", dm) }
        // Inside the skew bound: the count stands.
        copies.expire(10 * day - Protocol.MAX_FUTURE_SKEW_MS)
        assertFalse("a small step back keeps the count", count.counts(declared(), "r5", reseal))
        // A week back.
        copies.expire(3 * day)
        assertTrue("past the bound: a fresh count", count.counts(declared(), "r5", reseal))
        count.pushed(declared(), "r5", reseal)
        assertEquals(setOf(declared().idHex), copies.places(relay, SpoolCopies.key(dm, bob)))
    }

    // `startOf`'s edges. A stamp exactly MAX_FUTURE_SKEW_MS ahead is inside the skew: its count starts at its `sentAt`, so its
    // end lies exactly ENTRY_LIFE_BOUND_MS ahead of the clock that counted it, on the bound and not past it. The derivation at
    // count time keeps it, and it ends with the frame's own push life.
    @Test
    fun `a copy stamped exactly the skew bound ahead survives the derivation at count time and ends at its sentAt plus the TTL`() {
        val ttl = ScopeRegistry.DEFAULT_BOUNDS.ttlMs
        val t0 = 10 * 24 * hour
        wall = t0
        val sentAt = t0 + Protocol.MAX_FUTURE_SKEW_MS
        val dm = dmFrame("dm", from = alice, to = bob, sentAt = sentAt).envelope
        val copies = SpoolCopies()
        val count = ScopeCopyCount(copies, relay, { wall }) { it.bounds.ttlMs }
        val key = SpoolCopies.key(dm, bob)
        val places = fullSet().map { it.idHex }.toSet()
        fullSet().forEachIndexed { i, s -> count.pushed(s, "b$i", dm) }
        copies.expire(t0)
        assertEquals("kept by the derivation at count time", places, copies.places(relay, key))
        assertFalse("no fresh count", count.counts(declared(), "b5", dm))
        wall = sentAt + ttl - 1
        copies.expire(wall)
        assertEquals("still counted a millisecond before its sentAt plus the TTL", places, copies.places(relay, key))
        wall = sentAt + ttl
        copies.expire(wall)
        assertEquals("ended at its sentAt plus the TTL", emptySet<String>(), copies.places(relay, key))
    }

    // A stamp one millisecond past the skew bound counts from now: its end is now plus the TTL, inside the life bound, so a
    // later derivation keeps the same count instead of dropping it and starting a fresh one.
    @Test
    fun `a copy stamped a millisecond past the skew bound ends at now plus the TTL, and a later derivation keeps its count`() {
        val ttl = ScopeRegistry.DEFAULT_BOUNDS.ttlMs
        val t0 = 10 * 24 * hour
        wall = t0
        val dm = dmFrame("dm", from = alice, to = bob, sentAt = t0 + Protocol.MAX_FUTURE_SKEW_MS + 1).envelope
        val copies = SpoolCopies()
        val count = ScopeCopyCount(copies, relay, { wall }) { it.bounds.ttlMs }
        val key = SpoolCopies.key(dm, bob)
        val places = fullSet().map { it.idHex }.toSet()
        fullSet().forEachIndexed { i, s -> count.pushed(s, "b$i", dm) }
        copies.expire(t0)
        assertEquals("kept by the derivation at count time", places, copies.places(relay, key))
        wall = t0 + hour
        copies.expire(wall)
        assertEquals("a second derivation keeps the same places", places, copies.places(relay, key))
        assertEquals("and the same pushes", 4, copies.pushes(relay, key))
        assertFalse("no fresh count", count.counts(declared(), "b5", dm))
        wall = t0 + ttl - 1
        copies.expire(wall)
        assertEquals("still counted a millisecond before now plus the TTL", places, copies.places(relay, key))
        wall = t0 + ttl
        copies.expire(wall)
        assertEquals("ended at now plus the TTL", emptySet<String>(), copies.places(relay, key))
    }
}

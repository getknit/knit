package app.getknit.knit.data.crypto

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Option (d)'s answered-init record in `identity.key` (the session-set contract §3, revision 5; the supervisor's three
 * conditions): its bounds (8 a peer, 256 in all, 48 h, judged by this phone's clock), a release build's file left as it
 * was, and a round trip through the store's own write and load.
 */
@RunWith(AndroidJUnit4::class)
class IdentityKeyStoreAnsweredTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = File(context.filesDir, IdentityKeyStore.FILE_NAME)
    private val cipher = FakeKeystoreCipher()
    private val secret =
        KeystoreSecret(context, IdentityKeyStore.KEYSTORE_ALIAS, IdentityKeyStore.FILE_NAME, cipher = cipher, sleep = {})

    /** The plaintext a fresh store loads from the file: what `identity.key` holds, unsealed. */
    private fun plaintext(): ByteArray {
        var seen: ByteArray? = null
        cipher.alterScript += { plain -> plain.copyOf().also { seen = it } }
        store().answeredInits(NOW)
        return checkNotNull(seen) { "the store never opened the file" }
    }

    private fun ByteArray.holdsKey(name: String) = String(this, Charsets.ISO_8859_1).contains(name)

    private fun store() = IdentityKeyStore(secret, sleep = {}, pqOn = { true })

    @After
    fun tearDown() {
        file.delete()
    }

    private fun alias(n: Int) = ByteArray(16) { n.toByte() }

    private fun answer(
        peer: String,
        n: Int,
        at: Long,
    ) = AnsweredInit(peer, alias(n), at)

    /** A release build answers nothing in the set: the record stays null and `identity.key` keeps its bytes. */
    @Test
    fun withNothingAnsweredTheFileIsWhatItWas() {
        val store = store()
        store.rotatePrekeyIfDue(NOW)
        val before = file.readBytes()
        store.recordAnsweredInits(emptyList(), NOW)
        assertArrayEquals("no write", before, file.readBytes())
        assertTrue(store.answeredInits(NOW).isEmpty())
        assertTrue(store().answeredInits(NOW).isEmpty())
        // The field is null and defaults aren't encoded, so the file carries no `answered` key at all.
        assertFalse("no answered key in the file", plaintext().holdsKey("answered"))
        store.recordAnsweredInits(listOf(answer("peer", 1, NOW)), NOW)
        assertTrue("one answer writes the key", plaintext().holdsKey("answered"))
    }

    /**
     * The session-set contract §8 (revisions 63 and 65): an entry stamped ahead of this phone's clock (a step back since its
     * answer) is read, and ages out only once the clock has passed it by the TTL.
     */
    @Test
    fun anAnswerStampedAheadOfTheClockIsReadUntilTheClockPassesItByTheTtl() {
        val store = store()
        store.recordAnsweredInits(listOf(answer("peer", 2, NOW + HOUR)), NOW + HOUR)
        val read = store().answeredInits(NOW)
        assertEquals("read with the clock behind its stamp", 1, read.size)
        assertArrayEquals(alias(2), read.single().alias)
        assertTrue(
            "gone once the clock passed it by the TTL",
            store().answeredInits(NOW + HOUR + IdentityKeyStore.ANSWERED_TTL_MS).isEmpty(),
        )
    }

    /** §8 (revisions 63 and 65): a later answer written after a step back keeps the earlier entry stamped ahead. */
    @Test
    fun aLaterAnswerWrittenAfterAStepBackKeepsTheEarlierEntry() {
        val store = store()
        store.recordAnsweredInits(listOf(answer("peer", 1, NOW + HOUR)), NOW + HOUR)
        store.recordAnsweredInits(listOf(answer("peer", 2, NOW)), NOW)
        assertEquals("both kept, in write order", listOf(NOW + HOUR, NOW), store().answeredInits(NOW).map { it.at })
    }

    /** One write, then a fresh store over the same file reads it back. */
    @Test
    fun aRecordRoundTripsThroughTheFile() {
        val store = store()
        store.recordAnsweredInits(listOf(answer("peer", 1, NOW - 10), answer("other", 2, NOW - 5)), NOW)
        val loaded = store().answeredInits(NOW)
        assertEquals(listOf("peer", "other"), loaded.map { it.peerId })
        assertArrayEquals(alias(1), loaded.first().alias)
        assertEquals(NOW - 10, loaded.first().at)
    }

    /** 8 a peer, the oldest out; one entry per alias, its newest stamp kept. */
    @Test
    fun eightAPeerTheOldestOut() {
        val store = store()
        store.recordAnsweredInits((1..10).map { answer("peer", it, NOW - 100 + it) }, NOW)
        store.recordAnsweredInits(listOf(answer("peer", 10, NOW)), NOW)
        val held = store().answeredInits(NOW)
        assertEquals(8, held.size)
        assertEquals("the two oldest went", (3..10).toList(), held.map { it.alias[0].toInt() })
        assertEquals("one entry per alias, the newest stamp", NOW, held.last().at)
    }

    /** 48 h by this phone's clock: pruned on the next write and never read past it; a stamp ahead of the clock is kept. */
    @Test
    fun fortyEightHoursPrunedOnWriteAndIgnoredOnRead() {
        val store = store()
        store.recordAnsweredInits(listOf(answer("peer", 1, NOW)), NOW)
        assertTrue("ignored on read", store.answeredInits(NOW + IdentityKeyStore.ANSWERED_TTL_MS).isEmpty())
        assertEquals(1, store.answeredInits(NOW + IdentityKeyStore.ANSWERED_TTL_MS - 1).size)
        store.recordAnsweredInits(
            listOf(answer("other", 2, NOW + IdentityKeyStore.ANSWERED_TTL_MS)),
            NOW + IdentityKeyStore.ANSWERED_TTL_MS,
        )
        assertEquals("pruned on write", listOf("other"), store().answeredInits(NOW + IdentityKeyStore.ANSWERED_TTL_MS).map { it.peerId })

        // §8 (revisions 63 and 65): a stamp ahead of the clock, however far, is kept and read; the caps bound the record.
        val later = NOW + IdentityKeyStore.ANSWERED_TTL_MS
        val skew = app.getknit.knit.mesh.protocol.Protocol.MAX_FUTURE_SKEW_MS
        store.recordAnsweredInits(listOf(answer("ahead", 3, later + skew + 1), answer("near", 4, later + skew)), later)
        assertEquals("in write order (revision 184)", listOf("other", "ahead", "near"), store().answeredInits(later).map { it.peerId })
        // A clock stepped back past every stamp still reads them all.
        assertEquals(3, store().answeredInits(later - skew - 1).size)
    }

    /** The bound across peers: a flood of identities keeps the newest [IdentityKeyStore.ANSWERED_MAX] and no more. */
    @Test
    fun aFloodOfPeersIsBoundedAcrossThem() {
        val store = store()
        val flood = (1..IdentityKeyStore.ANSWERED_MAX + 40).map { answer("sybil-$it", it % 100, NOW - 1_000 + it) }
        store.recordAnsweredInits(flood, NOW)
        val held = store().answeredInits(NOW)
        assertEquals(IdentityKeyStore.ANSWERED_MAX, held.size)
        assertEquals("the oldest went", "sybil-41", held.first().peerId)
    }

    /**
     * The session-set contract §8, revision 184: an entry stamped ahead ranks as if stamped now for the caps. Eight of a
     * peer's entries stamped 30 days ahead, then a real answer now: the real one is kept and the first-written entry ahead
     * goes.
     */
    @Test
    fun revision184ARealAnswerOutranksAPeersEntriesStampedAhead() {
        val store = store()
        store.recordAnsweredInits((1..IdentityKeyStore.ANSWERED_PER_PEER).map { answer("peer", it, NOW + MONTH) }, NOW)
        store.recordAnsweredInits(listOf(answer("peer", REAL, NOW)), NOW)
        val held = store().answeredInits(NOW).map { it.alias[0].toInt() }
        assertEquals(IdentityKeyStore.ANSWERED_PER_PEER, held.size)
        assertTrue("the real answer is kept: $held", REAL in held)
        assertFalse("the first-written entry ahead went: $held", 1 in held)
    }

    /** Revision 184 across peers: at the total cap, a real answer outranks entries stamped ahead, the first written out. */
    @Test
    fun revision184ARealAnswerOutranksEntriesStampedAheadAtTheTotalCap() {
        val store = store()
        store.recordAnsweredInits((1..IdentityKeyStore.ANSWERED_MAX).map { answer("ahead-$it", 1, NOW + MONTH) }, NOW)
        store.recordAnsweredInits(listOf(answer("real", REAL, NOW)), NOW)
        val held = store().answeredInits(NOW).map { it.peerId }
        assertEquals(IdentityKeyStore.ANSWERED_MAX, held.size)
        assertTrue("the real answer is kept", "real" in held)
        assertFalse("the first-written entry ahead went", "ahead-1" in held)
    }

    /** Revision 184's tiebreak: of entries that rank alike, the one written last is kept. */
    @Test
    fun revision184OfEntriesThatRankAlikeTheOneWrittenLastIsKept() {
        val store = store()
        (1..IdentityKeyStore.ANSWERED_PER_PEER + 1).forEach { store.recordAnsweredInits(listOf(answer("peer", it, NOW)), NOW) }
        val held = store().answeredInits(NOW).map { it.alias[0].toInt() }
        assertEquals("the first written went, the last written stayed", (2..IdentityKeyStore.ANSWERED_PER_PEER + 1).toList(), held.sorted())
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val HOUR = 60 * 60_000L
        const val MONTH = 30 * 24 * HOUR

        /** The alias byte of the real answer the cases above write after the entries stamped ahead. */
        const val REAL = 99
    }
}

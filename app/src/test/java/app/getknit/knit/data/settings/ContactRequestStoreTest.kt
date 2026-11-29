package app.getknit.knit.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import app.getknit.knit.data.settings.ContactRequestBook.Recorded
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The requests to add someone back and their dismissals (ADR 2026-11.sc3w): the pure book, then the DataStore over it. */
class ContactRequestStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun TestScope.dataStore(): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "settings.preferences_pb") }

    private fun init(seed: Int): ByteArray = ByteArray(32) { (it + seed).toByte() }

    @Test
    fun aMarkedIntroRaisesOneRequestPerSenderAndItsResendChangesNothing() {
        val (raised, first) = ContactRequestBook().record("alice", init(1), now = 10L)
        assertEquals(Recorded.RAISED, first)
        val (again, second) = raised.record("alice", init(1), now = 20L)
        assertEquals(Recorded.SAME, second)
        assertSame("a re-send writes nothing", raised, again)
        assertEquals(listOf(10L), again.requests.map { it.firstSeenAt })
    }

    @Test
    fun aNewInitReplacesTheStandingRequestSilentlyAndKeepsItsFirstSeenTime() {
        val (book, _) = ContactRequestBook().record("alice", init(1), now = 10L)
        val (replaced, outcome) = book.record("alice", init(2), now = 30L)
        assertEquals(Recorded.REPLACED, outcome)
        val only = replaced.requests.single()
        assertEquals("a re-minted init does not make the request newer", 10L, only.firstSeenAt)
        assertArrayEquals(init(2), only.initEph)
    }

    /** The security review's flood: identities re-minting inits are evicted ahead of an honest request, however old. */
    @Test
    fun identitiesReMintingInitsCannotPushOutAnOlderHonestRequest() {
        var book = ContactRequestBook().record("honest", init(0), now = 1L).first
        repeat(ContactRequestBook.MAX_REQUESTS - 1) { i -> book = book.record("sybil$i", init(1 + i), now = 10L + i).first }
        repeat(ContactRequestBook.MAX_REQUESTS - 1) { i -> book = book.record("sybil$i", init(100 + i), now = 1_000L + i).first }
        book = book.record("sybil-new", init(500), now = 2_000L).first

        assertEquals(ContactRequestBook.MAX_REQUESTS, book.requests.size)
        assertTrue("the honest request still stands", book.requests.any { it.nodeId == "honest" })
        assertTrue("the oldest re-minting identity went", book.requests.none { it.nodeId == "sybil0" })
    }

    @Test
    fun aDismissedInitNeverRaisesAgainButANewOneDoes() {
        val (book, _) = ContactRequestBook().record("alice", init(1), now = 10L)
        val dismissed = book.dismiss("alice", now = 11L)
        assertTrue(dismissed.requests.isEmpty())
        val (same, sameOutcome) = dismissed.record("alice", init(1), now = 12L)
        assertEquals(Recorded.DISMISSED, sameOutcome)
        assertSame(dismissed, same)
        val (fresh, freshOutcome) = dismissed.record("alice", init(2), now = 13L)
        assertEquals("a reinstall's or a reset's new init asks again", Recorded.RAISED, freshOutcome)
        assertEquals(listOf("alice"), fresh.requests.map { it.nodeId })
    }

    @Test
    fun clearForgetsWithoutRememberingADismissal() {
        val (book, _) = ContactRequestBook().record("alice", init(1), now = 10L)
        val cleared = book.clear(listOf("alice"))
        assertTrue(cleared.requests.isEmpty())
        assertTrue(cleared.dismissed.isEmpty())
        assertEquals("an accepted sender's next intro may stand again", Recorded.RAISED, cleared.record("alice", init(1), 20L).second)
    }

    @Test
    fun theCapsDropTheOldest() {
        var book = ContactRequestBook()
        repeat(ContactRequestBook.MAX_REQUESTS + 1) { i -> book = book.record("n$i", init(i), now = i.toLong()).first }
        assertEquals(ContactRequestBook.MAX_REQUESTS, book.requests.size)
        assertTrue("the oldest first seen went", book.requests.none { it.nodeId == "n0" })

        repeat(ContactRequestBook.MAX_DISMISSED + 1) { i -> book = book.record("d$i", init(100 + i), now = 1_000L + i).first }
        repeat(ContactRequestBook.MAX_DISMISSED + 1) { i -> book = book.dismiss("d$i", now = 2_000L + i) }
        assertEquals(ContactRequestBook.MAX_DISMISSED, book.dismissed.size)
        assertEquals("the oldest dismissal is forgotten", Recorded.RAISED, book.record("d0", init(100), now = 3_000L).second)
    }

    @Test
    fun theStoreRoundTripsTheBookAndReadsGarbageAsEmpty() =
        runTest {
            val data = dataStore()
            val store = ContactRequestStore(data)
            assertEquals(Recorded.RAISED, store.record("alice", init(1), now = 10L))
            assertEquals(Recorded.SAME, store.record("alice", init(1), now = 11L))
            assertEquals(Recorded.RAISED, store.record("bob", init(2), now = 12L))
            assertEquals(listOf("alice", "bob"), store.standing.first().map { it.nodeId })

            store.dismiss("alice", now = 13L)
            assertEquals(Recorded.DISMISSED, ContactRequestStore(data).record("alice", init(1), now = 14L))
            store.clear(listOf("bob"))
            assertTrue(store.standing.first().isEmpty())

            // What the cap's eviction reads must survive the store's decode and re-encode: a replaced init's flag and the
            // first-seen time it kept, read back through a fresh store.
            assertEquals(Recorded.RAISED, store.record("dave", init(4), now = 20L))
            assertEquals(Recorded.REPLACED, store.record("dave", init(5), now = 30L))
            val dave = ContactRequestStore(data).standing.first().single { it.nodeId == "dave" }
            assertTrue("the replaced flag survives the store", dave.replaced)
            assertEquals(20L, dave.firstSeenAt)
            assertArrayEquals(init(5), dave.initEph)

            data.edit { it[ContactRequestStore.KEY] = "{not json" }
            assertTrue("a value that fails to parse reads as an empty book", store.standing.first().isEmpty())
            assertEquals(Recorded.RAISED, store.record("carol", init(3), now = 15L))
        }
}

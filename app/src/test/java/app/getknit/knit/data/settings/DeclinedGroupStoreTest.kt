package app.getknit.knit.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The group requests the user deleted (#386): the pure book, then the DataStore over it. */
class DeclinedGroupStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun TestScope.dataStore(): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "settings.preferences_pb") }

    @Test
    fun aRepeatedDeclineTakesTheNewTime() {
        val book = DeclinedGroupBook().decline("g-1", now = 10L).decline("g-1", now = 20L)
        assertEquals(mapOf("g-1" to 20L), book.declinedAt)
    }

    @Test
    fun liftForgetsOneGroupAndAnUnknownOneChangesNothing() {
        val book = DeclinedGroupBook().decline("g-1", now = 10L).decline("g-2", now = 11L)
        assertEquals(setOf("g-2"), book.lift("g-1").declinedAt.keys)
        assertSame("nothing to write", book, book.lift("g-3"))
    }

    @Test
    fun aLiftOfAnOlderDeclineLeavesANewerOneStanding() {
        val book = DeclinedGroupBook().decline("g-1", now = 10L).decline("g-1", now = 20L)
        assertSame(book, book.lift("g-1", at = 10L))
        assertTrue(book.lift("g-1", at = 20L).declinedAt.isEmpty())
    }

    @Test
    fun pastTheCapTheOldestDeclineIsForgotten() {
        var book = DeclinedGroupBook()
        repeat(DeclinedGroupBook.MAX_DECLINED) { i -> book = book.decline("g-$i", now = 100L + i) }
        // Declined again, so no longer the oldest, though it was the first in.
        book = book.decline("g-0", now = 1_000L)
        book = book.decline("g-new", now = 1_001L)

        assertEquals(DeclinedGroupBook.MAX_DECLINED, book.declinedAt.size)
        assertFalse("the oldest went", "g-1" in book.declinedAt)
        assertTrue(book.declinedAt.keys.containsAll(listOf("g-0", "g-new")))
    }

    @Test
    fun theStoreKeepsADeclineAcrossInstancesAndReadsGarbageAsEmpty() =
        runTest {
            val data = dataStore()
            val store = DeclinedGroupStore(data)
            store.decline("g-1", now = 10L)
            store.decline("g-2", now = 11L)
            assertEquals(mapOf("g-1" to 10L, "g-2" to 11L), DeclinedGroupStore(data).declinedAt.first())

            store.lift("g-1")
            assertEquals(mapOf("g-2" to 11L), DeclinedGroupStore(data).declinedAt.first())

            data.edit { it[DeclinedGroupStore.KEY] = "{not json" }
            assertTrue("a value that fails to parse reads as an empty book", store.declinedAt.first().isEmpty())
            store.decline("g-3", now = 12L)
            assertEquals(mapOf("g-3" to 12L), store.declinedAt.first())
        }
}

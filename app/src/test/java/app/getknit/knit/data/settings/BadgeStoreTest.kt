package app.getknit.knit.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import app.getknit.knit.badge.BadgeAskState
import app.getknit.knit.badge.HeldBadge
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The supporter badge's holder side, as the settings keep it (docs/SUPPORTER_BADGE.md §5, ADR 2026-10.r99s). */
class BadgeStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun TestScope.dataStore(): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "settings.preferences_pb") }

    /** Bytes of every value, so an encoding that is not byte-safe shows. */
    private val first = HeldBadge(wrapper = ByteArray(256) { it.toByte() }, r = ByteArray(16) { (0xF0 + it).toByte() })
    private val second = HeldBadge(wrapper = byteArrayOf(1, 2, 3), r = ByteArray(16))

    @Test
    fun aFreshPhoneHoldsNothingAndShowsNothing() =
        runTest {
            val store = BadgeStore(dataStore())
            assertFalse(store.show.first())
            assertEquals(emptyList<HeldBadge>(), store.held.first())
            assertEquals(BadgeAskState(), store.askState.first())
            assertEquals(0L, store.sealedVersion.first())
            assertNull(store.publishedFingerprint.first())
        }

    @Test
    fun whatIsWrittenReadsBack() =
        runTest {
            val store = BadgeStore(dataStore())
            store.setShow(true)
            store.putHeld(listOf(first, second), BadgeAskState(notBefore = 5_000L, failures = 2))
            store.putSealed(version = 7L, fingerprint = "abc")

            assertTrue(store.show.first())
            assertEquals(listOf(first, second), store.held.first())
            assertEquals(BadgeAskState(notBefore = 5_000L, failures = 2), store.askState.first())
            assertEquals(7L, store.sealedVersion.first())
            assertEquals("abc", store.publishedFingerprint.first())
        }

    @Test
    fun anAskStateWrittenAloneLeavesTheBadges() =
        runTest {
            val store = BadgeStore(dataStore())
            store.putHeld(listOf(first), BadgeAskState())

            store.putAskState(BadgeAskState(notBefore = 9_000L, failures = 1))

            assertEquals(listOf(first), store.held.first())
            assertEquals(BadgeAskState(notBefore = 9_000L, failures = 1), store.askState.first())
        }

    @Test
    fun losingTheLastBadgeRemovesItsKeyAndKeepsTheAskState() =
        runTest {
            val data = dataStore()
            val store = BadgeStore(data)
            store.putHeld(listOf(first), BadgeAskState())

            store.putHeld(emptyList(), BadgeAskState(notBefore = 3_000L))

            assertFalse(BadgeStore.HELD in data.data.first())
            assertEquals(emptyList<HeldBadge>(), store.held.first())
            assertEquals(BadgeAskState(notBefore = 3_000L), store.askState.first())
        }

    @Test
    fun aValueThatDoesNotParseReadsAsAbsent() =
        runTest {
            val data = dataStore()
            val store = BadgeStore(data)
            val unreadable = listOf("", "not json", "{}", """[{"w":"AQID"}]""", """[{"w":"***","r":"AA=="}]""")
            unreadable.forEach { text ->
                data.edit { it[BadgeStore.HELD] = text }
                assertEquals("held as '$text'", emptyList<HeldBadge>(), store.held.first())
            }
            listOf("", "not json", "[]", """{"nb":"soon"}""").forEach { text ->
                data.edit { it[BadgeStore.STATE] = text }
                assertEquals("state as '$text'", BadgeAskState(), store.askState.first())
            }
        }

    @Test
    fun aFieldALaterBuildAddedIsIgnored() =
        runTest {
            val data = dataStore()
            val store = BadgeStore(data)
            data.edit {
                it[BadgeStore.HELD] = """[{"w":"AQID","r":"AAAAAAAAAAAAAAAAAAAAAA==","tier":"gold"}]"""
                it[BadgeStore.STATE] = """{"nb":4000,"f":3,"why":"later"}"""
            }
            assertEquals(listOf(second), store.held.first())
            assertEquals(BadgeAskState(notBefore = 4_000L, failures = 3), store.askState.first())
        }

    /** The badges and the ask state stay on the phone that drew them; the choice and the versions ride a backup. */
    @Test
    fun onlyTheHeldBadgesAndTheAskStateStayOutOfABackup() {
        fun transient(key: Preferences.Key<*>) = SettingsKeys.TRANSIENT_PREFIXES.any { key.name.startsWith(it) }
        assertTrue(transient(BadgeStore.HELD))
        assertTrue(transient(BadgeStore.STATE))
        listOf(BadgeStore.SHOW, BadgeStore.SEALED_VERSION, BadgeStore.PUBLISHED).forEach {
            assertFalse("${it.name} rides a backup", transient(it))
        }
    }
}

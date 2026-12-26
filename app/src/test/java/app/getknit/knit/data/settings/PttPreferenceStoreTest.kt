package app.getknit.knit.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.getknit.knit.ptt.PttDeviceRef
import app.getknit.knit.ptt.PttMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** GitHub #71: the PTT button's record round-trips, reads unknown values as absent, and never rides a backup. */
class PttPreferenceStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val counter = AtomicInteger()

    private fun TestScope.newDataStore() =
        File(tmp.root, "settings-${counter.incrementAndGet()}.preferences_pb").let { file ->
            PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        }

    @Test
    fun nothingIsPairedOrPinnedByDefaultAndTheModeIsHold() =
        runTest {
            val store = PttPreferenceStore(newDataStore())
            assertNull(store.device.first())
            assertNull(store.target.first())
            assertEquals(PttMode.HOLD, store.mode.first())
        }

    @Test
    fun theDeviceAndTargetRoundTripAndClear() =
        runTest {
            val store = PttPreferenceStore(newDataStore())
            val device = PttDeviceRef("F4:84:4C:41:19:D9", addressType = 0, profile = "hm10")
            store.setDevice(device)
            store.setTarget(PttTarget("group-abc", PttTargetKind.GROUP))
            store.setMode(PttMode.TOGGLE)
            assertEquals(device, store.device.first())
            assertEquals(PttTarget("group-abc", PttTargetKind.GROUP), store.target.first())
            assertEquals(PttMode.TOGGLE, store.mode.first())
            store.setDevice(device.copy(addressType = null))
            assertNull(store.device.first()?.addressType)
            store.clear()
            assertNull(store.device.first())
            assertNull(store.target.first())
            assertEquals(PttMode.HOLD, store.mode.first())
        }

    @Test
    fun unpinningClearsOnlyThePinItNames() =
        runTest {
            val store = PttPreferenceStore(newDataStore())
            val old = PttTarget("peer-a", PttTargetKind.DM)
            val new = PttTarget("group-b", PttTargetKind.GROUP)
            store.setDevice(DEVICE)
            store.setTarget(new)
            store.unpin(old)
            assertEquals("a pin set since stays", new, store.target.first())
            store.unpin(PttTarget(new.id, PttTargetKind.DM))
            assertEquals("the kind counts too", new, store.target.first())
            store.unpin(new)
            assertNull(store.target.first())
        }

    /** A chat or a mode tapped just before "Forget" may be written after it: it must not wait there for the next button. */
    @Test
    fun aChoiceThatLandsAfterTheButtonWasForgottenIsNotKept() =
        runTest {
            val store = PttPreferenceStore(newDataStore())
            store.setDevice(DEVICE)
            store.clear()
            store.setTarget(PttTarget("peer-a", PttTargetKind.DM))
            store.setMode(PttMode.TOGGLE)
            store.setDevice(DEVICE)
            assertNull(store.target.first())
            assertEquals(PttMode.HOLD, store.mode.first())
        }

    @Test
    fun aTargetKindThisBuildDoesNotKnowReadsAsNoTarget() =
        runTest {
            val data = newDataStore()
            val store = PttPreferenceStore(data)
            store.setDevice(DEVICE)
            store.setTarget(PttTarget("room", PttTargetKind.DM))
            data.edit { it[stringPreferencesKey("ptt_target_kind")] = "ROOM" }
            assertNull(store.target.first())
        }

    @Test
    fun everyKeyIsTransientSoNoBackupCarriesIt() {
        val keys =
            listOf(
                PttPreferenceStore.KEY_ADDRESS,
                PttPreferenceStore.KEY_ADDRESS_TYPE,
                PttPreferenceStore.KEY_PROFILE,
                PttPreferenceStore.KEY_TARGET_ID,
                PttPreferenceStore.KEY_TARGET_KIND,
                PttPreferenceStore.KEY_MODE,
            )
        for (key in keys) {
            assertTrue(key.name, SettingsKeys.TRANSIENT_PREFIXES.any { key.name.startsWith(it) })
        }
    }

    private companion object {
        val DEVICE = PttDeviceRef("F4:84:4C:41:19:D9", addressType = 0, profile = "hm10")
    }
}

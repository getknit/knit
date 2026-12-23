@file:OptIn(ExperimentalCoroutinesApi::class) // UnconfinedTestDispatcher / setMain are experimental kotlinx APIs

package app.getknit.knit.ui.preset

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import app.getknit.knit.data.settings.Preset
import app.getknit.knit.data.settings.PresetChange
import app.getknit.knit.data.settings.PresetStore
import app.getknit.knit.data.settings.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The switch of starting point behind its confirmation: what the dialog offers, and that only its two buttons write, once.
 * Over the real [PresetStore], whose own arithmetic is `PresetStoreTest`'s.
 */
class StartingPointViewModelTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** The settings DataStore, counting the edits asked of it. */
    private class Counted(
        private val inner: DataStore<Preferences>,
    ) : DataStore<Preferences> by inner {
        var edits = 0

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            edits++
            return inner.updateData(transform)
        }
    }

    private inner class Rig(
        scope: TestScope,
    ) {
        val data = Counted(PreferenceDataStoreFactory.create(scope = scope.backgroundScope) { File(tmp.root, "settings.preferences_pb") })
        val presets = PresetStore(data)
        val settings = SettingsStore(data)
        val vm = StartingPointViewModel(presets, spoolConsented = flowOf(false))

        suspend fun ask(target: Preset): SwitchPreview {
            vm.ask(target)
            return vm.asking.filterNotNull().first()
        }

        /** On the Everyday preset, with typing indicators turned off by hand; the edits so far are not counted. */
        suspend fun customisedEveryday() {
            presets.apply(Preset.EVERYDAY, resetOverrides = true)
            settings.setTypingIndicatorsEnabled(false)
            data.edits = 0
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun List<PresetChange>.switches() = map { it.switch }

    @Test
    fun keepMyChangesIsOfferedOnlyWithChangesToKeep() =
        runTest {
            val rig = Rig(this)
            rig.presets.apply(Preset.EVERYDAY, resetOverrides = true)
            assertNull("nothing of their own to keep", rig.ask(Preset.BATTERY).keep)
            rig.vm.dismiss()

            rig.customisedEveryday()
            val preview = rig.ask(Preset.BATTERY)
            assertEquals(Preset.BATTERY, preview.target)
            assertTrue("a reset turns typing back on", PresetChange.Switch.TYPING_INDICATORS in preview.reset.switches())
            assertNotNull(preview.keep)
            assertFalse("keeping leaves it off", PresetChange.Switch.TYPING_INDICATORS in preview.keep!!.switches())
            assertEquals("asking writes nothing", 0, rig.data.edits)
        }

    @Test
    fun aDismissedSwitchWritesNothingEvenIfConfirmedLate() =
        runTest {
            val rig = Rig(this)
            rig.customisedEveryday()
            rig.ask(Preset.BATTERY)
            rig.vm.dismiss()
            assertNull(rig.vm.asking.value)
            rig.vm.confirm(resetOverrides = true)
            assertEquals(0, rig.data.edits)
            assertEquals(Preset.EVERYDAY, rig.presets.preset.first())
        }

    @Test
    fun aSecondTapOnTheButtonsDoesNotSwitchAgain() =
        runTest {
            val rig = Rig(this)
            rig.customisedEveryday()
            rig.ask(Preset.BATTERY)
            rig.vm.confirm(resetOverrides = false)
            assertNull("the dialog is gone at once", rig.vm.asking.value)
            rig.vm.confirm(resetOverrides = true)
            assertEquals(1, rig.data.edits)

            assertEquals(Preset.BATTERY, rig.presets.preset.first { it != Preset.EVERYDAY })
            assertFalse("their own value was kept", rig.settings.typingIndicatorsEnabled.first())
        }

    @Test
    fun switchForgetsTheirOwnValues() =
        runTest {
            val rig = Rig(this)
            rig.customisedEveryday()
            rig.ask(Preset.BATTERY)
            rig.vm.confirm(resetOverrides = true)
            assertEquals(StartingPoint(Preset.BATTERY, customised = false), rig.vm.current.first { it.preset == Preset.BATTERY })
            assertTrue(rig.settings.typingIndicatorsEnabled.first())
        }
}

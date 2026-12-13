@file:OptIn(ExperimentalCoroutinesApi::class) // UnconfinedTestDispatcher / setMain / advanceUntilIdle are experimental kotlinx APIs

package app.getknit.knit.ui.settings

import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.ui.theme.Appearance
import app.getknit.knit.ui.theme.ChatPattern
import app.getknit.knit.ui.theme.ChatTextSize
import app.getknit.knit.ui.theme.ColorPalette
import app.getknit.knit.ui.theme.ThemeMode
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** Settings › Appearance (GitHub #17): every choice mirrors the store and writes straight through. */
class AppearanceViewModelTest {
    private val settings = mockk<SettingsStore>(relaxed = true)
    private val appearanceFlow = MutableStateFlow(Appearance.Default)
    private val themeModeFlow = MutableStateFlow(ThemeMode.System)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        every { settings.appearance } returns appearanceFlow
        every { settings.themeMode } returns themeModeFlow
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun theAppearanceMirrorsTheStore() =
        runTest {
            val vm = AppearanceViewModel(settings)
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.appearance.collect {} }
            advanceUntilIdle()
            assertEquals(Appearance.Default, vm.appearance.value)
            val chosen = Appearance(ColorPalette.Teal, pureBlack = true, textSize = ChatTextSize.Small, pattern = ChatPattern.Grid)
            appearanceFlow.value = chosen
            advanceUntilIdle()
            assertEquals(chosen, vm.appearance.value)
        }

    @Test
    fun themeModeMirrorsTheStoreAndPersistsOnSelect() =
        runTest {
            val vm = AppearanceViewModel(settings)
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.themeMode.collect {} }
            advanceUntilIdle()
            assertEquals(ThemeMode.System, vm.themeMode.value)
            themeModeFlow.value = ThemeMode.Dark
            advanceUntilIdle()
            assertEquals(ThemeMode.Dark, vm.themeMode.value)

            vm.setThemeMode(ThemeMode.Light)
            advanceUntilIdle()
            coVerify { settings.setThemeMode(ThemeMode.Light) }
        }

    @Test
    fun everyChoiceWritesStraightThrough() =
        runTest {
            val vm = AppearanceViewModel(settings)
            vm.setPalette(ColorPalette.Violet)
            vm.setPureBlack(true)
            vm.setTextSize(ChatTextSize.Larger)
            vm.setPattern(ChatPattern.Stitch)
            advanceUntilIdle()
            coVerify { settings.setColorPalette(ColorPalette.Violet) }
            coVerify { settings.setPureBlack(true) }
            coVerify { settings.setChatTextSize(ChatTextSize.Larger) }
            coVerify { settings.setChatPattern(ChatPattern.Stitch) }
        }
}

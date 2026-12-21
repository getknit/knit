package app.getknit.knit.ui.stickers

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.getknit.knit.data.sticker.StickerPackRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/** Settings › Chats › Sticker packs (ADR 2026-12.xhy9): a confirmed Remove outlives the screen that asked for it. */
@OptIn(ExperimentalCoroutinesApi::class)
class StickerPacksViewModelTest {
    private val main = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun aRemovalConfirmedJustBeforeBackStillRuns() =
        runTest(main) {
            val packs =
                mockk<StickerPackRepository> {
                    every { observePacks() } returns flowOf(emptyList())
                    coEvery { remove(any()) } returns true
                }
            val store = ViewModelStore()
            val factory = viewModelFactory { initializer { StickerPacksViewModel(packs, appScope = this@runTest) } }
            val viewModel = ViewModelProvider(store, factory)[StickerPacksViewModel::class.java]

            viewModel.remove("com.example/garden")
            // Back at once: the screen's view model is cleared before the removal has had a turn to run.
            store.clear()
            advanceUntilIdle()

            coVerify(exactly = 1) { packs.remove("com.example/garden") }
        }
}

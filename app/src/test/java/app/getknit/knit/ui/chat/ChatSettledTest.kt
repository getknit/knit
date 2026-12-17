package app.getknit.knit.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** When a chat that has just come up starts taking taps (#418). */
@RunWith(AndroidJUnit4::class)
class ChatSettledTest {
    @Suppress("DEPRECATION") // junit4.v2 rules swap in StandardTestDispatcher — a test-semantics migration, see roadmap.md
    @get:Rule
    val compose = createComposeRule()

    private var draftBack by mutableStateOf(false)
    private var settled = false

    private fun setContent() {
        compose.mainClock.autoAdvance = false
        compose.setContent { settled = rememberChatSettled(draftBack) }
    }

    /** Moves the clock on, and lets the composition see what was written meanwhile. */
    private fun advance(ms: Long) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
    }

    @Test
    fun aDoubleTapsSecondTapComesBeforeIt() {
        draftBack = true
        setContent()

        advance(SLOW_DOUBLE_TAP_MS)
        assertFalse(settled)

        advance(SLOW_DOUBLE_TAP_MS)
        assertTrue(settled)
    }

    /** A slow phone: the round button turns from Attach into Send when the draft lands, however late that is. */
    @Test
    fun theWaitStartsWhenTheDraftIsBack() {
        setContent()
        advance(5_000)
        assertFalse(settled)

        draftBack = true
        advance(SLOW_DOUBLE_TAP_MS)
        assertFalse(settled)

        advance(SLOW_DOUBLE_TAP_MS)
        assertTrue(settled)
    }

    private companion object {
        /** The pause at which a double tap on Start chat still sent the draft on an emulator. */
        const val SLOW_DOUBLE_TAP_MS = 400L
    }
}

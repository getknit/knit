package app.getknit.knit.ptt

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.getknit.knit.data.settings.PttPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** GitHub #71: the armed session drives a note from its press to its exits, on its own clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class PttSessionTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private class Link : PttButtonLink {
        val sent = Channel<PttButtonEvent>(Channel.UNLIMITED)
        override val events = sent.receiveAsFlow()
        override val state = MutableStateFlow(PttLinkState.CONNECTED)
        override val battery = MutableStateFlow<Int?>(null)

        override fun arm(device: PttDeviceRef) = Unit

        override fun disarm() = Unit
    }

    private class Notes : PttNotes {
        val did = mutableListOf<String>()
        var stop: PttStop? = null
        var watching = false

        override suspend fun targetValid() = true

        override suspend fun start() = true.also { did += "start" }

        override suspend fun send() = PttNoteResult.SENT.also { did += "send" }

        override suspend fun cancel() {
            did += "cancel"
        }

        override fun mustStop() = stop

        override suspend fun watch() {
            watching = true
            try {
                awaitCancellation()
            } finally {
                watching = false
            }
        }
    }

    private val link = Link()
    private val notes = Notes()
    private val cues = mutableListOf<PttCue>()

    private suspend fun TestScope.armed(): PttSession {
        val store = PttPreferenceStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "s.preferences_pb") })
        store.setDevice(PttDeviceRef("00:11:22:33:44:55", addressType = 0, profile = "hm10"))
        val session =
            PttSession(
                link = link,
                store = store,
                cues = { cues.add(it) },
                walkie = null,
                notes = notes,
                callHoldsMic = { false },
                scope = backgroundScope,
                dispatcher = StandardTestDispatcher(testScheduler),
                clock = { testScheduler.currentTime },
            )
        assertTrue(session.arm())
        runCurrent()
        return session
    }

    private fun TestScope.press() {
        link.sent.trySend(PttButtonEvent.Down(testScheduler.currentTime))
        runCurrent()
    }

    private fun TestScope.release() {
        link.sent.trySend(PttButtonEvent.Up(testScheduler.currentTime))
        runCurrent()
    }

    @Test
    fun aHeldPressRecordsAndItsReleaseSends() =
        runTest {
            val session = armed()
            press()
            assertTrue(session.capturing)
            advanceTimeBy(3_000)
            release()
            assertEquals(listOf("start", "send"), notes.did)
            assertEquals(listOf(PttCue.START, PttCue.SENT), cues)
        }

    @Test
    fun aNoteThatCanNoLongerGoIsCancelledWhileStillHeldAndTheNextPressRecords() =
        runTest {
            val session = armed()
            press()
            notes.stop = PttStop.TARGET_INVALID
            advanceTimeBy(1_001)
            assertEquals(listOf("start", "cancel"), notes.did)
            assertEquals(listOf(PttCue.START, PttCue.CANCELLED), cues)
            assertFalse(session.capturing)
            release()

            notes.stop = null
            advanceTimeBy(5_000)
            press()
            release()
            assertEquals(listOf("start", "cancel", "start", "send"), notes.did)
        }

    @Test
    fun thePinIsWatchedOnlyWhileArmedAndDisarmingCancelsANote() =
        runTest {
            val session = armed()
            assertTrue(notes.watching)
            press()
            session.disarm()
            runCurrent()
            assertEquals(listOf("start", "cancel"), notes.did)
            assertFalse(notes.watching)
            assertFalse(session.armed.value)
        }
}

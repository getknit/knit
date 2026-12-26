package app.getknit.knit.ptt

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.getknit.knit.data.settings.PttPreferenceStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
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

        var closed = 0

        override fun disarm() {
            closed++
        }
    }

    private class Notes : PttNotes {
        val did = mutableListOf<String>()
        var stop: PttStop? = null
        var watching = false

        override suspend fun targetValid() = true

        /** Held by a test that needs a press to keep the session's lock while something else queues behind it. */
        var opening: CompletableDeferred<Unit>? = null

        override suspend fun start(): Boolean {
            opening?.await()
            did += "start"
            return true
        }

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

    private lateinit var store: PttPreferenceStore

    private suspend fun TestScope.armed(): PttSession {
        store = PttPreferenceStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "s.preferences_pb") })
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

    /** Changed on the settings screen while armed: the note being held keeps its mode, and the next press takes the new one. */
    @Test
    fun aModeChangedWhileArmedAppliesToTheNextPress() =
        runTest {
            val session = armed()
            press()
            store.setMode(PttMode.TOGGLE)
            runCurrent()
            advanceTimeBy(3_000)
            release()
            assertEquals("a held note still ends on its release", listOf("start", "send"), notes.did)

            advanceTimeBy(5_000)
            press()
            release()
            assertTrue("a toggled one outlives it", session.capturing)
        }

    /** An arming that waited its turn reads the button then, not as it was asked: forgotten meanwhile, there is none. */
    @Test
    fun aButtonForgottenWhileAnArmingWaitedIsNotArmed() =
        runTest {
            val session = armed()
            val opening = CompletableDeferred<Unit>()
            notes.opening = opening
            press() // holds the session until the microphone opens
            val off = async { session.disarm() }
            runCurrent()
            val on = async { session.arm() }
            runCurrent()
            assertFalse("both still wait", off.isCompleted || on.isCompleted)

            store.clear()
            opening.complete(Unit)
            assertFalse(on.await())
            assertFalse(session.armed.value)
        }

    /** Forgotten under the armed session (an arming that read the button just before, the debug bridge): it ends itself. */
    @Test
    fun aButtonForgottenOrReplacedWhileArmedIsDisarmed() =
        runTest {
            val session = armed()
            press()
            store.clear()
            runCurrent()
            assertFalse(session.armed.value)
            assertFalse(session.capturing)
            assertEquals(1, link.closed)
            assertEquals(listOf("start", "cancel"), notes.did)

            store.setDevice(PttDeviceRef("00:11:22:33:44:55", addressType = 0, profile = "hm10"))
            assertTrue(session.arm())
            store.setDevice(PttDeviceRef("66:77:88:99:AA:BB", addressType = 0, profile = "hm10"))
            runCurrent()
            assertFalse("armed for the button before", session.armed.value)
        }

    /** Off and on again quickly: the first service's end lands after the second one's arming. */
    @Test
    fun aServiceGoingAwayEndsOnlyTheArmingItHeld() =
        runTest {
            val session = armed()
            val first = session.armings
            session.disarm()
            assertTrue(session.arm())
            session.serviceStopping(first)
            assertTrue(session.armed.value)
            session.serviceStopping(session.armings)
            assertFalse(session.armed.value)
        }
}

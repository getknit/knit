package app.getknit.knit.ptt

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.data.BlobRepository
import app.getknit.knit.data.VoiceAudio
import app.getknit.knit.data.adts
import app.getknit.knit.data.settings.PttPreferenceStore
import app.getknit.knit.data.settings.PttTarget
import app.getknit.knit.data.settings.PttTargetKind
import app.getknit.knit.mesh.MeshController
import app.getknit.knit.mesh.protocol.GroupInfo
import app.getknit.knit.ui.voice.VoiceRecorder
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** GitHub #71: a note from the button reaches the pinned conversation and no other, and always lets the microphone go. */
@OptIn(ExperimentalCoroutinesApi::class)
class PttNoteSenderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** What the gate answers for each pin; one not listed is gone. */
    private val allowed = mutableMapOf<PttTarget, PttPin>(DM to PttPin.Dm(DM.id), GROUP to PttPin.Group(INFO))
    private val changes = MutableSharedFlow<Unit>()
    private val gate =
        mockk<PttPinGate> {
            coEvery { check(any()) } answers { allowed[firstArg()] ?: PttPin.Gone }
            every { changes(any()) } returns changes.onStart { emit(Unit) }
        }

    private var micOpen = false
    private var heldMs = 2_000L
    private var heard: ByteArray? = adts(frames = 40)
    private var lost = false
    private var chatRecords = false
    private val recorder =
        mockk<VoiceRecorder> {
            coEvery { start() } answers { true.also { micOpen = true } }
            coEvery { stop() } answers { heard.also { micOpen = false } }
            every { cancel() } answers { micOpen = false }
            every { elapsedMs() } answers { heldMs }
            every { lost() } answers { lost }
            every { mustWait() } answers { chatRecords }
        }

    private val stored = AttachmentStore.Ingested("hash", VoiceAudio.MIME)
    private val attachments =
        mockk<AttachmentStore> {
            coEvery { ingestVoice(any()) } returns AttachmentStore.IngestResult.Success(stored, flagged = false)
        }
    private val blobs = mockk<BlobRepository>(relaxed = true)
    private val mesh =
        mockk<MeshController> {
            coEvery { sendChat(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns true
        }

    private var awakeHeld = false
    private val awake =
        object : PttAwake {
            override fun hold() {
                awakeHeld = true
            }

            override fun release() {
                awakeHeld = false
            }
        }

    private lateinit var store: PttPreferenceStore

    private suspend fun TestScope.sender(pin: PttTarget? = DM): PttNoteSender {
        store = PttPreferenceStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "s.preferences_pb") })
        store.setDevice(PttDeviceRef("00:11:22:33:44:55", addressType = 0, profile = "hm10"))
        store.setTarget(pin)
        return PttNoteSender(store, gate, recorder, lazyOf(attachments), lazyOf(blobs), lazyOf(mesh), awake)
    }

    private suspend fun PttNoteSender.record() {
        assertTrue(targetValid())
        assertTrue(start())
        assertTrue(micOpen && awakeHeld)
    }

    private fun assertLetGo() {
        assertFalse("microphone open", micOpen)
        assertFalse("wake lock held", awakeHeld)
    }

    private fun assertNothingSent() =
        coVerify(exactly = 0) { mesh.sendChat(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }

    @Test
    fun aNoteGoesToThePinnedDm() =
        runTest {
            val notes = sender(DM)
            notes.record()
            assertEquals(PttNoteResult.SENT, notes.send())
            coVerify(exactly = 1) { mesh.sendChat("", stored, recipientId = DM.id, group = null) }
            assertLetGo()
        }

    @Test
    fun aNoteGoesToThePinnedGroup() =
        runTest {
            val notes = sender(GROUP)
            notes.record()
            assertEquals(PttNoteResult.SENT, notes.send())
            coVerify(exactly = 1) { mesh.sendChat("", stored, recipientId = null, group = INFO) }
            assertLetGo()
        }

    @Test
    fun nothingRecordsWithNoPinOrOneThatIsGoneAndAGonePinIsForgotten() =
        runTest {
            assertFalse(sender(pin = null).targetValid())
            store.setTarget(DM)
            allowed -= DM
            val notes = PttNoteSender(store, gate, recorder, lazyOf(attachments), lazyOf(blobs), lazyOf(mesh), awake)
            assertFalse(notes.targetValid())
            assertFalse(notes.start())
            assertNull(store.target.first())
            // Unblocked later: the pin must not come back by itself.
            allowed[DM] = PttPin.Dm(DM.id)
            assertFalse(notes.targetValid())
            assertFalse(micOpen)
        }

    @Test
    fun aPinThatCannotBeCheckedRefusesAndIsKept() =
        runTest {
            val notes = sender()
            allowed[DM] = PttPin.Unknown
            assertFalse(notes.targetValid())
            assertEquals(DM, store.target.first())
        }

    @Test
    fun nothingRecordsWhileAChatDoes() =
        runTest {
            val notes = sender()
            chatRecords = true
            assertFalse(notes.targetValid())
            assertFalse(notes.start())
            assertFalse(micOpen)
        }

    @Test
    fun aBlockThatLandsWhileTheNoteIsStoredStopsItAndDropsTheBytes() =
        runTest {
            val notes = sender()
            notes.record()
            coEvery { attachments.ingestVoice(any()) } answers {
                allowed -= DM
                AttachmentStore.IngestResult.Success(stored, flagged = false)
            }
            assertEquals(PttNoteResult.FAILED, notes.send())
            assertNothingSent()
            coVerify { blobs.deleteIfUnreferenced(stored.hash) }
            assertNull(store.target.first())
            assertLetGo()
        }

    @Test
    fun aPinMovedOrClearedMidNoteSendsToNeither() =
        runTest {
            for (moved in listOf(GROUP, null)) {
                val notes = if (::store.isInitialized) again() else sender()
                store.setTarget(DM)
                notes.record()
                store.setTarget(moved)
                assertEquals(PttNoteResult.FAILED, notes.send())
                assertEquals("the new pin stays", moved, store.target.first())
            }
            assertNothingSent()
        }

    private fun again() = PttNoteSender(store, gate, recorder, lazyOf(attachments), lazyOf(blobs), lazyOf(mesh), awake)

    /** The security review's case: a throw ended the session, which still read armed, with the microphone open. */
    @Test
    fun aThrowAnywhereInTheSendIsAFailureThatLetsTheMicrophoneGo() =
        runTest {
            val notes = sender()
            val boom = IllegalStateException("seal")
            coEvery { mesh.sendChat(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } throws boom
            notes.record()
            assertEquals(PttNoteResult.FAILED, notes.send())
            coVerify { blobs.deleteIfUnreferenced(stored.hash) }
            assertLetGo()

            coEvery { attachments.ingestVoice(any()) } throws boom
            notes.record()
            assertEquals(PttNoteResult.FAILED, notes.send())
            assertLetGo()

            coEvery { recorder.stop() } throws boom
            notes.record()
            assertEquals(PttNoteResult.FAILED, notes.send())
            assertLetGo()
        }

    @Test
    fun aFumbledPressIsTooShortByTheClockOrByTheBytes() =
        runTest {
            val notes = sender()
            heldMs = VoiceRecorder.MIN_DURATION_MS - 1L
            notes.record()
            assertEquals(PttNoteResult.TOO_SHORT, notes.send())
            assertLetGo()

            heldMs = 2_000
            heard = adts(frames = 2)
            notes.record()
            assertEquals(PttNoteResult.TOO_SHORT, notes.send())
            assertNothingSent()
            coVerify(exactly = 0) { attachments.ingestVoice(any()) }
            assertLetGo()
        }

    @Test
    fun aMicrophoneThatWillNotOpenOrAThrowFromItHoldsNothing() =
        runTest {
            val notes = sender()
            coEvery { recorder.start() } returns false
            assertTrue(notes.targetValid())
            assertFalse(notes.start())
            assertLetGo()
            assertNull(notes.mustStop())

            coEvery { recorder.start() } throws IllegalStateException("microphone")
            assertTrue(notes.targetValid())
            assertFalse(notes.start())
            assertLetGo()

            coEvery { gate.check(any()) } throws IllegalStateException("storage")
            assertFalse(notes.targetValid())
            assertFalse("nothing was allowed", notes.start())
        }

    @Test
    fun cancellingLetsTheMicrophoneGoAndSendsNothing() =
        runTest {
            val notes = sender()
            notes.record()
            notes.cancel()
            assertLetGo()
            assertEquals("nothing is left to send", PttNoteResult.FAILED, notes.send())
            assertNothingSent()
        }

    @Test
    fun aNoteWhoseConversationOrMicrophoneWentMustStop() =
        runTest {
            val notes = sender()
            backgroundScope.launch { notes.watch() }
            runCurrent()
            assertNull("no note is recording", notes.mustStop())
            notes.record()
            assertNull(notes.mustStop())

            lost = true
            assertEquals(PttStop.CHAT_RECORDING, notes.mustStop())
            lost = false
            assertNull(notes.mustStop())

            allowed -= DM
            changes.emit(Unit) // the user blocked them
            store.target.first { it == null }
            runCurrent()
            assertEquals(PttStop.TARGET_INVALID, notes.mustStop())
            notes.cancel()
            assertNull(notes.mustStop())
        }

    private companion object {
        val DM = PttTarget("peer", PttTargetKind.DM)
        val GROUP = PttTarget("group-x", PttTargetKind.GROUP)
        val INFO = GroupInfo(id = "group-x", name = null, members = listOf("me", "peer"), createdBy = "me")
    }
}

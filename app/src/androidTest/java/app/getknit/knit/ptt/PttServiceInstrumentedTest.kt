package app.getknit.knit.ptt

import android.app.Notification
import android.app.NotificationManager
import android.media.AudioManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.getknit.knit.R
import app.getknit.knit.data.VoiceAudio
import app.getknit.knit.data.message.MessageDao
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.settings.PttPreferenceStore
import app.getknit.knit.data.settings.PttTarget
import app.getknit.knit.data.settings.PttTargetKind
import app.getknit.knit.debug.ptt.BridgedPttButtonLink
import app.getknit.knit.demo.DemoSeeder
import app.getknit.knit.di.PTT_WIRED
import app.getknit.knit.ui.SeededUiTest
import app.getknit.knit.ui.voice.VoiceRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The armed push-to-talk button on the platform (GitHub #71): the real [PttService] in its foreground state, the real start
 * cue, the real microphone and the app's own graph behind them. The JVM tests have the controller's and the session's rules
 * over fakes; these have what the fakes stand in for. No button is needed: presses come in through [BridgedPttButtonLink],
 * behind the real link, which waits all the while for a button that isn't there.
 *
 * *Not covered:* a press with Knit in the background. Android gives an app under instrumentation the background
 * microphone it may refuse a real one, so a pass here would prove nothing; that stays a trial over adb.
 *
 *     ./gradlew :app:pixel7api33DebugAndroidTest -PseedDemo=true \
 *         -Pandroid.testInstrumentationRunnerArguments.class=app.getknit.knit.ptt.PttServiceInstrumentedTest
 */
@RunWith(AndroidJUnit4::class)
class PttServiceInstrumentedTest : SeededUiTest() {
    @get:Rule
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(*pttPermissions())

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store by lazy { pttKoin().get<PttPreferenceStore>() }
    private val session by lazy { pttKoin().get<PttSession>() }

    /** Recordings the audio service lists before the first press, another app's included. */
    private var idle = 0

    private var notesBefore = emptySet<String>()

    @Before
    fun openKnitWithAButtonAndAChat() {
        check(PTT_WIRED) { "The androidTest APK must be built with the PTT button (-PpttButton=true, debug's default)." }
        letCuesBeHeard(context)
        launch() // arming is for a Knit on screen, and the pinned chat is one the seed writes
        runBlocking {
            store.setDevice(ABSENT_BUTTON)
            store.setTarget(PttTarget(DemoSeeder.SAM, PttTargetKind.DM))
        }
        idle = recordings()
        notesBefore = voiceNotes().map { it.id }.toSet()
    }

    @Test
    fun aHeldPressLeavesAVoiceNoteOfItsLengthInThePinnedChat() {
        arm()
        val pressed = SystemClock.elapsedRealtime()
        press()
        Thread.sleep(HOLD_MS) // the note's length, not a wait
        button("up")
        val heldMs = SystemClock.elapsedRealtime() - pressed

        await("the note in the chat") { newNotes().isNotEmpty() }
        val note = newNotes().single()
        // Loose below, since an emulator's audio clock runs behind the wall's; the press includes the start cue, so the
        // note can't be longer than it by more than the encoder's last frames.
        assertTrue("${note.voiceDurationMs} ms noted in a $heldMs ms press", note.voiceDurationMs!! in HOLD_MS / 2..heldMs + TAIL_MS)
        awaitMicrophoneFree()
        assertTrue("the button stays armed for the next note", session.armed.value)
    }

    @Test
    fun disarmingFromTheNotificationMidNoteFreesTheMicrophoneAndSendsNothing() {
        arm()
        press()
        val disarm = armedNotification()!!.actions.single()
        assertEquals(context.getString(R.string.ptt_notif_disarm), disarm.title.toString())
        Thread.sleep(HOLD_MS) // long enough to have been a note, had it been let go
        disarm.actionIntent.send()

        await("the button off") { !session.armed.value }
        assertNothingSent()
        await("the service and its notification gone") { !serviceRunning() && armedNotification() == null }
    }

    @Test
    fun forgettingTheButtonMidNoteFreesTheMicrophoneAndSendsNothing() {
        arm()
        press()
        Thread.sleep(HOLD_MS)
        runBlocking { store.clear() }

        await("the button off") { !session.armed.value }
        assertNothingSent()
        await("the service gone") { !serviceRunning() }
    }

    @Test
    fun aChatsRecorderTakesTheMicrophoneAndTheButtonsNoteIsDropped() {
        arm()
        press()
        Thread.sleep(HOLD_MS)
        val chat = VoiceRecorder(context)
        assertTrue("the chat's recorder opened", onMain { chat.start() })

        await("the button's recording ended") { !session.capturing }
        await("the chat's recording alone") { recordings() == idle + 1 }
        Thread.sleep(HOLD_MS)
        val bytes = onMain { chat.stop() }
        assertNotNull("the chat's recording came back", bytes)
        assertNotNull("the chat's recording is a voice note", VoiceAudio.durationMs(bytes!!))
        assertTrue("the button stays armed", session.armed.value)
        assertNothingSent()
    }

    /**
     * Off and on over and over, each arming on the heels of its disarm: as the settings screen's switch does it, which takes
     * no tap to arm until the button is off. The service that held the last arming is still ending then. One that stops
     * under a new start is a crash, which fails the run; one that ends an arming not its own leaves the button off.
     *
     * Every other time the main thread is held across both, so the new start is with Android before the service has heard of
     * the disarm; the rest of the time either may come first.
     */
    @Test
    fun switchingOffAndOnQuicklyEndsArmedAndRecording() {
        arm()
        repeat(TOGGLES) { n ->
            val offAndOn = {
                runBlocking { session.disarm() }
                assertEquals(PttArmStart.STARTED, PttService.arm(context))
            }
            if (n % 2 == 0) InstrumentationRegistry.getInstrumentation().runOnMainSync(offAndOn) else offAndOn()
            await("armed again") { session.armed.value }
        }

        // The last service's end can still be on its way, so armed has to stay so.
        awaitStays("armed, with its service in the foreground") {
            session.armed.value && serviceRunning() && armedNotification() != null
        }
        press()
        Thread.sleep(HOLD_MS)
        button("up")
        await("the note in the chat") { newNotes().isNotEmpty() }
    }

    @Test
    fun theLockScreenIsToldTheButtonIsArmedAndNeverForWhichChat() {
        arm()
        val shown = armedNotification()!!
        assertTrue("a foreground service's notification", shown.flags and Notification.FLAG_FOREGROUND_SERVICE != 0)
        assertEquals(Notification.VISIBILITY_PRIVATE, shown.visibility)

        val public = shown.publicVersion
        assertNotNull("a version for the lock screen", public)
        assertEquals(context.getString(R.string.ptt_notif_armed), public.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        listOf(Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT, Notification.EXTRA_BIG_TEXT).forEach {
            assertNull("$it on the lock screen", public.extras.getCharSequence(it))
        }
        assertNull("no button to press on the lock screen", public.actions)
    }

    private fun arm() {
        assertEquals(PttArmStart.STARTED, PttService.arm(context))
        await("armed, with its notification up") { session.armed.value && armedNotification() != null }
    }

    /** Holds the button down until the microphone is open, which is after the start cue has played out. */
    private fun press() {
        button("down")
        // The audio service lists the recording before the session has heard that it opened.
        await("the microphone open for the press (a start cue that did not play refuses it: PttCue in the log)") {
            recordings() > idle && session.capturing
        }
    }

    private fun button(op: String) = assertTrue("$op queued", BridgedPttButtonLink.current!!.inject(op))

    /**
     * That no note went out, once nothing can still be on its way: a disarm joins the session's own lock, under which every
     * note is sent or dropped.
     */
    private fun assertNothingSent() {
        awaitMicrophoneFree()
        runBlocking { session.disarm() }
        assertFalse("a note still open", session.capturing)
        assertEquals("notes in the chat", emptyList<MessageEntity>(), newNotes())
    }

    private fun awaitMicrophoneFree() = await("the microphone free") { recordings() == idle }

    private fun recordings(): Int = context.getSystemService(AudioManager::class.java).activeRecordingConfigurations.size

    private fun newNotes(): List<MessageEntity> = voiceNotes().filter { it.id !in notesBefore }

    private fun voiceNotes(): List<MessageEntity> =
        runBlocking { pttKoin().get<MessageDao>().newestIn(DemoSeeder.SAM, NEWEST) }.filter { it.voiceDurationMs != null }

    private fun armedNotification(): Notification? =
        context
            .getSystemService(NotificationManager::class.java)
            .activeNotifications
            .map { it.notification }
            .singleOrNull { it.channelId == CHANNEL }

    private fun serviceRunning(): Boolean = pttServiceRunning(context)

    private fun <T> onMain(block: suspend () -> T): T = runBlocking { withContext(Dispatchers.Main.immediate) { block() } }

    private fun await(
        what: String,
        condition: () -> Boolean,
    ) {
        val until = SystemClock.elapsedRealtime() + AWAIT_MS
        while (!condition()) {
            assertTrue(
                "$what: not in $AWAIT_MS ms (armed ${session.armed.value}, capturing ${session.capturing}, " +
                    "${recordings()} recording(s) against $idle)",
                SystemClock.elapsedRealtime() < until,
            )
            Thread.sleep(POLL_MS)
        }
    }

    /** Waits until [condition] has held for [STAYS_MS] without a break. */
    private fun awaitStays(
        what: String,
        condition: () -> Boolean,
    ) {
        var since = SystemClock.elapsedRealtime()
        await("$what for $STAYS_MS ms") {
            val now = SystemClock.elapsedRealtime()
            if (!condition()) since = now
            now - since >= STAYS_MS
        }
    }

    private companion object {
        /** `PttService.CHANNEL`, which is a stored name: a phone keeps the user's settings for it. */
        const val CHANNEL = "ptt_armed"

        /** A press well past `VoiceRecorder.MIN_DURATION_MS`, so what it recorded would have been sent. */
        const val HOLD_MS = 2_000L
        const val TAIL_MS = 500L
        const val TOGGLES = 6
        const val NEWEST = 20
        const val STAYS_MS = 3_000L
        const val AWAIT_MS = 30_000L
        const val POLL_MS = 50L
    }
}

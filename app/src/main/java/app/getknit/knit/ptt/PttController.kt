package app.getknit.knit.ptt

/*
 * What a hardware push-to-talk button's press does (GitHub #71). Pure: every effect goes through [PttActions], and every
 * time is `elapsedRealtime` handed in, so the JVM tests drive each exit the platform can take.
 */

/** How a press resolves, and how the hold it opened is meant to end. */
enum class PttMode {
    /** Down opens, up sends: a real hold. */
    HOLD,

    /** For buttons whose press arrives as a click: a down opens, the next down sends. Off by default, shorter cap. */
    TOGGLE,
}

/** What the user hears and feels. Played on a stream media volume does not mute, with a vibration. */
enum class PttCue {
    /** The microphone is about to open. */
    START,

    /** The note or burst went out. */
    SENT,

    /** Sent at the cap, with the button still held. */
    CAPPED,

    /** Too short to have said anything: nothing sent. */
    TOO_SHORT,

    /** The link to the button dropped mid-hold: what was said went out, but it was not the user's release. */
    LINK_LOST,

    /** The capture was dropped: nothing went out. */
    CANCELLED,

    /** Nothing to talk to: no walkie session, and no valid conversation armed. Or a live call holds the microphone. */
    NOTHING,

    /** The microphone would not open, or the note could not be sent. */
    FAILED,

    /** The button linked and the next press will be heard. */
    CONNECTED,

    /** Disarmed by a limit (the budget, the arming expiry): the user must re-arm from Knit. */
    DISARMED,
}

/** How a note that stopped recording came out. */
enum class PttNoteResult { SENT, TOO_SHORT, FAILED }

/** Why a capture ended without the user's release, beyond the button's own events. */
enum class PttStop {
    /** Disarmed from the notification or the settings screen: cancel. */
    DISARMED,

    /** The armed service is going away (a system stop, the Task Manager): cancel. */
    SERVICE_STOPPED,

    /** The pinned conversation stopped being one a note may go to (blocked, removed, left, signed out): cancel. */
    TARGET_INVALID,

    /** The chat's own voice recorder wants the microphone: cancel. */
    CHAT_RECORDING,

    /** RECORD_AUDIO was revoked: cancel. */
    MIC_REVOKED,

    /** A live Knit call, or a phone call, is starting or ringing: what was said goes out. */
    CALL_STARTING,

    /** A walkie session connected while a note was recording: the note goes out, the next press talks. */
    WALKIE_CONNECTED,
}

/** Why the button disarmed itself: the settings screen says it until the next arming. */
enum class PttDisarm {
    /** Armed and not pressed for too long. */
    EXPIRED,

    /** One capture after another ran to its cap: a button held down by something, or stuck. */
    CAPPED,

    /** Far more presses than a person makes. */
    STORM,
}

/** The effects a press can have. Implemented over WalkieTalk, the note recorder, the cue player and the stores. */
interface PttActions {
    /** Whether a walkie or group-walkie session is connected now (`TalkSession.serving`). */
    fun walkieServing(): Boolean

    /** Whether a live (non-walkie) Knit call, or a phone call, holds the microphone. */
    fun callHoldsMic(): Boolean

    /** Whether the pinned conversation may get a note now: an accepted, unblocked DM or a group this phone is in. */
    suspend fun targetValid(): Boolean

    /** Plays [cue] with its vibration; false when neither could be played, and then nothing records. */
    fun cue(cue: PttCue): Boolean

    suspend fun walkiePress(): Boolean

    suspend fun walkieRelease()

    suspend fun walkieCancel()

    /** Opens the note recorder; false when the microphone would not open. */
    suspend fun noteStart(): Boolean

    /** Stops the recorder and, unless too short, sends the note to the pinned conversation (re-checked at the send). */
    suspend fun noteSend(): PttNoteResult

    suspend fun noteCancel()

    /** Disarms on a limit: clears the armed state and updates the notification. */
    fun disarm(why: PttDisarm)

    fun log(line: String)
}

private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 60 * MINUTE_MS
private const val NOTE_WINDOW_MS = 10 * MINUTE_MS
private const val ARM_EXPIRY_MS = 12 * HOUR_MS
private const val OPEN_BUDGET_MS = 5 * MINUTE_MS

/** The limits a press runs under. Every number here is a bound the security review asked for (plan §Security). */
data class PttLimits(
    /** A note recorded with the button held stops and sends here. */
    val noteCapMs: Long = 120_000L,
    /** A toggle-mode capture (walkie or note) stops and sends here. */
    val toggleCapMs: Long = 60_000L,
    /** The least time between one note's end and the next note's start. */
    val minGapMs: Long = 2_000L,
    /**
     * At most this many notes start in [windowMs]; one more is refused with a cue, and the button stays armed. A pilot
     * talking every 20 s stays under it; a stuck or hostile button is held to it (and its custody cost with it).
     */
    val maxNotesPerWindow: Int = 30,
    val windowMs: Long = NOTE_WINDOW_MS,
    /** At most this many presses in [stormWindowMs], whatever they came to; one more disarms: no hand presses so fast. */
    val maxPressesPerStorm: Int = 30,
    val stormWindowMs: Long = 60_000L,
    /** Armed this long with no press, the arming lapses. Longer than a long cross-country flight's quiet stretch. */
    val armExpiryMs: Long = ARM_EXPIRY_MS,
    /**
     * At most this much open microphone, walkie bursts and notes together, in [windowMs]; a press past it is refused with
     * a cue and the button stays armed. The per-press caps alone let a cloned button hold 29 s, release and press again.
     */
    val maxOpenMsPerWindow: Long = OPEN_BUDGET_MS,
    /** A walkie burst's own cap (`WalkiePolicy.MAX_BURST_MS`): a held burst that reaches it counts as run to its cap. */
    val walkieCapMs: Long = 30_000L,
    /** A capture that ends this close to its cap counts as run to it. */
    val nearCapMs: Long = 2_000L,
    /** This many captures in a row run to their cap disarm: a hand rarely does it, a stuck or cloned button always does. */
    val maxCappedRun: Int = 3,
)

/**
 * One button's presses, read in order from one coroutine ([on], [stop], [tick]; never concurrently).
 *
 * A down resolves one target: a connected walkie session talks ([PttActions.walkiePress]); else a valid pinned
 * conversation gets a note; else a [PttCue.NOTHING]. A live call holding the microphone takes nothing. Nothing records
 * unless the start cue played. A down never starts or joins a call (ADR 2026-11.ry36).
 */
class PttController(
    private val actions: PttActions,
    private val mode: () -> PttMode = { PttMode.HOLD },
    private val limits: PttLimits = PttLimits(),
) {
    private sealed interface Capture {
        val since: Long
        val toggled: Boolean

        data class Walkie(
            override val since: Long,
            override val toggled: Boolean,
        ) : Capture

        data class Note(
            override val since: Long,
            override val toggled: Boolean,
        ) : Capture
    }

    private var capture: Capture? = null
    private var lastNoteEnd: Long? = null
    private val noteStarts = ArrayDeque<Long>()
    private val presses = ArrayDeque<Long>()
    private var lastPress: Long? = null
    private var armedAt: Long? = null
    private var active = false

    // Each capture's open span (start to end), for the open-microphone budget; and how many in a row ran to their cap.
    private val spans = ArrayDeque<LongArray>()
    private var cappedRun = 0

    /** Whether a capture is open now: a burst or a note recording. */
    val capturing: Boolean get() = capture != null

    /** The arming started at [now]: the expiry counts from here until the first press. */
    fun armed(now: Long) {
        active = true
        armedAt = now
        lastPress = null
        presses.clear()
        noteStarts.clear()
        lastNoteEnd = null
        spans.clear()
        cappedRun = 0
    }

    suspend fun on(event: PttButtonEvent) {
        when (event) {
            is PttButtonEvent.Down -> down(event.atMs)
            is PttButtonEvent.Up -> up(event.atMs)
            is PttButtonEvent.LinkUp -> actions.cue(PttCue.CONNECTED)
            is PttButtonEvent.LinkLost -> lost(event.atMs)
            is PttButtonEvent.Other -> actions.log("ptt: other ${event.code}")
        }
    }

    /** An exit that is not the button's: [PttStop] says whether what was said goes out or is dropped. */
    suspend fun stop(
        why: PttStop,
        now: Long,
    ) {
        if (why == PttStop.DISARMED || why == PttStop.SERVICE_STOPPED) active = false
        val open = capture ?: return
        when (why) {
            PttStop.CALL_STARTING -> finish(open, PttCue.SENT, now)
            PttStop.WALKIE_CONNECTED -> if (open is Capture.Note) finish(open, PttCue.SENT, now)
            else -> cancel(open, now)
        }
        actions.log("ptt: stop $why")
    }

    /** Called about once a second while armed: the caps and the arming expiry. */
    suspend fun tick(now: Long) {
        val open = capture
        if (open is Capture.Walkie && !actions.walkieServing()) {
            // The session ended under the burst: nothing is open, so the expiry may count again.
            capture = null
            span(open, now)
            return
        }
        if (open != null) {
            val cap =
                when {
                    open.toggled -> limits.toggleCapMs

                    open is Capture.Note -> limits.noteCapMs

                    // A held burst is capped by the walkie itself (WalkiePolicy.MAX_BURST_MS).
                    else -> null
                }
            if (cap != null && now - open.since >= cap) finish(open, PttCue.CAPPED, now)
            return
        }
        if (!active) return
        val since = lastPress ?: armedAt ?: return
        if (now - since >= limits.armExpiryMs) trip(PttDisarm.EXPIRED)
    }

    private suspend fun down(now: Long) {
        if (!active) {
            actions.log("ptt: down while disarmed")
            return
        }
        lastPress = now
        if (storm(now)) return
        val open = capture
        if (open != null) {
            // A held capture ignores a repeated down; a toggled one ends on it.
            if (open.toggled) finish(open, PttCue.SENT, now)
            return
        }
        val toggled = mode() == PttMode.TOGGLE
        if (!actions.callHoldsMic() && overOpenBudget(now)) return
        when {
            actions.callHoldsMic() -> actions.cue(PttCue.NOTHING)
            actions.walkieServing() -> startWalkie(now, toggled)
            actions.targetValid() -> startNote(now, toggled)
            else -> actions.cue(PttCue.NOTHING)
        }
    }

    private suspend fun up(now: Long) {
        val open = capture ?: return
        if (open.toggled) return
        finish(open, PttCue.SENT, now)
    }

    private suspend fun lost(now: Long) {
        val open = capture ?: return
        finish(open, PttCue.LINK_LOST, now)
    }

    private suspend fun startWalkie(
        now: Long,
        toggled: Boolean,
    ) {
        if (!actions.cue(PttCue.START)) {
            actions.log("ptt: no cue, not talking")
            return
        }
        if (actions.walkiePress()) {
            capture = Capture.Walkie(now, toggled)
        } else {
            actions.cue(PttCue.FAILED)
        }
    }

    private suspend fun startNote(
        now: Long,
        toggled: Boolean,
    ) {
        if (overBudget(now)) return
        if (!actions.cue(PttCue.START)) {
            actions.log("ptt: no cue, not recording")
            return
        }
        if (actions.noteStart()) {
            noteStarts.addLast(now)
            capture = Capture.Note(now, toggled)
        } else {
            actions.cue(PttCue.FAILED)
        }
    }

    // Ends [open] and sends what was said; [how] is the cue when it went out.
    private suspend fun finish(
        open: Capture,
        how: PttCue,
        now: Long,
    ) {
        capture = null
        span(open, now)
        if (ranToCap(open, now)) cappedRun++ else cappedRun = 0
        when (open) {
            is Capture.Walkie -> {
                actions.walkieRelease()
                // The walkie plays its own end tone; a lost link is ours to tell.
                if (how == PttCue.LINK_LOST) actions.cue(how)
            }

            is Capture.Note -> {
                val result = actions.noteSend()
                lastNoteEnd = now
                actions.cue(
                    when (result) {
                        PttNoteResult.SENT -> how
                        PttNoteResult.TOO_SHORT -> PttCue.TOO_SHORT
                        PttNoteResult.FAILED -> PttCue.FAILED
                    },
                )
            }
        }
        if (cappedRun >= limits.maxCappedRun) trip(PttDisarm.CAPPED)
    }

    private suspend fun cancel(
        open: Capture,
        now: Long,
    ) {
        capture = null
        span(open, now)
        when (open) {
            is Capture.Walkie -> actions.walkieCancel()
            is Capture.Note -> actions.noteCancel()
        }
        actions.cue(PttCue.CANCELLED)
    }

    // A capture's open span, from its press to [now], for the open-microphone budget: a cancel counts as long as it held.
    private fun span(
        open: Capture,
        now: Long,
    ) {
        spans.addLast(longArrayOf(open.since, now))
    }

    private fun ranToCap(
        open: Capture,
        now: Long,
    ): Boolean {
        val cap =
            when {
                open.toggled -> limits.toggleCapMs
                open is Capture.Note -> limits.noteCapMs
                else -> limits.walkieCapMs
            }
        return now - open.since >= cap - limits.nearCapMs
    }

    // Open microphone within the window, walkie and notes together. Past the budget the press is refused, never a disarm.
    private fun overOpenBudget(now: Long): Boolean {
        val from = now - limits.windowMs
        while (spans.isNotEmpty() && spans.first()[1] <= from) spans.removeFirst()
        val open = spans.sumOf { minOf(it[1], now) - maxOf(it[0], from) }
        if (open < limits.maxOpenMsPerWindow) return false
        actions.cue(PttCue.NOTHING)
        actions.log("ptt: open-microphone budget spent for this window")
        return true
    }

    // A press storm, whatever the presses came to, disarms: a stuck or hostile button runs into it and stops.
    private suspend fun storm(now: Long): Boolean {
        presses.addLast(now)
        while (presses.isNotEmpty() && now - presses.first() >= limits.stormWindowMs) presses.removeFirst()
        if (presses.size <= limits.maxPressesPerStorm) return false
        capture?.let { cancel(it, now) }
        trip(PttDisarm.STORM)
        return true
    }

    // The send budget for notes: a gap after the last one, and a count per window. Past either, this note is refused
    // with a cue and the button stays armed: disarming mid-flight would need the phone out and Knit on screen to re-arm.
    private fun overBudget(now: Long): Boolean {
        while (noteStarts.isNotEmpty() && now - noteStarts.first() >= limits.windowMs) noteStarts.removeFirst()
        if (noteStarts.size >= limits.maxNotesPerWindow) {
            actions.cue(PttCue.NOTHING)
            actions.log("ptt: note budget spent for this window")
            return true
        }
        val end = lastNoteEnd
        if (end != null && now - end < limits.minGapMs) {
            actions.cue(PttCue.NOTHING)
            actions.log("ptt: inside the gap after the last note")
            return true
        }
        return false
    }

    private fun trip(why: PttDisarm) {
        actions.log("ptt: disarmed, $why")
        active = false
        armedAt = null
        actions.cue(PttCue.DISARMED)
        actions.disarm(why)
    }
}

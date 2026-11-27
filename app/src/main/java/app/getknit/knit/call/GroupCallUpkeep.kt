package app.getknit.knit.call

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * What the group walkie does on the app scope (ADR 2026-11.ry36, debug builds only), beside the call surfaces:
 * - each session this phone leaves gets its LEAVE beacon ([sendLeave]), unless the leaver sent it itself before leaving
 *   the group ([GroupCallLeft.sendLeave]), and, where the call ended here, its line in the group's thread ([saveRecord],
 *   docs/VOICE_CALLS.md C-3.15-10);
 * - while a call is offered or joined, [GroupCallManager.tick] runs every [TICK_MS], so an offer ends, a quiet member
 *   drops out of the session and glare looks again when no beacon comes.
 *
 * A failure of either costs that one LEAVE or that one line, never the next. `GroupCallUpkeepTest` runs it on the JVM.
 */
class GroupCallUpkeep(
    private val calls: GroupCallManager,
    private val sendLeave: suspend (groupId: String, sid: String, kid: Int) -> Boolean,
    private val saveRecord: suspend (GroupCallLeft) -> Unit,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
) {
    /** Starts both; to be called once, before any session can be left, since [GroupCallManager.left] keeps no history. */
    fun start(): Job =
        scope.launch {
            launch { calls.left.collect(::settle) }
            combine(calls.offers, calls.state) { offers, session -> offers.isNotEmpty() || session != null }
                .distinctUntilChanged()
                .collectLatest { live ->
                    while (live) {
                        delay(TICK_MS)
                        calls.tick()
                    }
                }
        }

    // One session left: its LEAVE, then its record.
    private suspend fun settle(left: GroupCallLeft) {
        if (left.sendLeave) {
            attempt("LEAVE for ${left.sid}") {
                if (!sendLeave(left.groupId, left.sid, left.kid)) log("group walkie: no LEAVE for ${left.sid} went out")
            }
        }
        if (left.record) attempt("record of ${left.callId}") { saveRecord(left) }
    }

    private suspend fun attempt(
        what: String,
        block: suspend () -> Unit,
    ) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            log("group walkie: $what failed (${e.javaClass.simpleName})")
        }
    }

    companion object {
        /** How often time is let pass for the offers and the session while either is live. */
        const val TICK_MS = 5_000L
    }
}

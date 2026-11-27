package app.getknit.knit.call

import app.getknit.knit.mesh.protocol.CallPayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * The call the surfaces draw (the system's call, the call service, the call bar, the call screen and its notification's
 * actions), where this build runs the group walkie (the group mesh call's Phase 1, debug builds only): [calls]' 1:1 call,
 * or [groups]' session drawn as a connected walkie call on its group ([CallState.group], [asCallState]) — whichever
 * began last, since the phone holds one at a time. A session left is drawn ended until the next call begins, as a
 * call's end is.
 *
 * Hanging up or muting acts on what [state] shows; answering and declining are only ever a 1:1 call's, since a group
 * session never rings.
 */
class ActiveCalls(
    private val calls: CallManager,
    private val groups: GroupCallManager,
    scope: CoroutineScope,
) : CallControl {
    override val state: StateFlow<CallState?> =
        combine(calls.state, groups.latest, ::pick).stateIn(scope, SharingStarted.Eagerly, pick(calls.state.value, groups.latest.value))

    // Whether the group session is what the surfaces show, and live.
    private fun inGroup(): Boolean = groups.state.value != null && state.value?.group != null

    override suspend fun answer(id: String): Boolean = calls.answer(id)

    override suspend fun decline(
        id: String,
        reason: Int,
    ) = calls.decline(id, reason)

    override suspend fun hangUp() {
        if (inGroup()) groups.leave() else calls.hangUp()
    }

    override suspend fun setMuted(muted: Boolean) {
        if (inGroup()) groups.setMuted(muted) else calls.setMuted(muted)
    }

    companion object {
        /** The call to draw: the group session when it began after [call] did, else [call]. Pure (`ActiveCallsTest`). */
        fun pick(
            call: CallState?,
            group: GroupCallState?,
        ): CallState? = if (group != null && (call == null || group.joinedAt >= call.startedAt)) group.asCallState() else call
    }
}

/**
 * A group walkie session as the call surfaces draw a call: placed by this phone, connected from the join and ended once
 * left (by the user's hand, [CallPayload.REASON_USER]), a walkie, and named by its group ([CallState.peerId] is the
 * group's id, the conversation a surface opens).
 */
fun GroupCallState.asCallState(): CallState =
    CallState(
        // This join's own id, kept across a glare switch (ADR 2026-11.ry36): the surfaces see one call throughout.
        id = callId,
        peerId = groupId,
        outgoing = true,
        phase = if (endedAt == null) CallPhase.Connected else CallPhase.Ended,
        startedAt = joinedAt,
        connectedAt = joinedAt,
        muted = muted,
        reason = endedAt?.let { CallPayload.REASON_USER },
        walkie = true,
        group = groupId,
    )

package app.getknit.knit.ptt

import android.util.Log
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.group.toGroupInfo
import app.getknit.knit.data.message.ConversationKind
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.settings.PttTarget
import app.getknit.knit.data.settings.PttTargetKind
import app.getknit.knit.mesh.protocol.GroupInfo
import app.getknit.knit.ui.OfferedConversations
import app.getknit.knit.ui.ShortcutWatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Whether a pinned conversation may get a note from the button, and how to address one that may. */
sealed interface PttPin {
    /** A DM with [peerId]. */
    data class Dm(
        val peerId: String,
    ) : PttPin

    /** A group this phone is in, as its row reads now. */
    data class Group(
        val info: GroupInfo,
    ) : PttPin

    /** Not a conversation the chat list offers, or not one a note may ever go to: refuse, and forget the pin. */
    data object Gone : PttPin

    /** The question could not be answered (storage slow or refusing): refuse, and keep the pin. */
    data object Unknown : PttPin
}

/**
 * Whether the button's pinned conversation is one a note may go to (GitHub #71, ADR 2026-12.9f2t): a DM the chat list
 * offers, so accepted and unblocked, or a group it offers that this phone is still in. [OfferedConversations] is asked
 * itself rather than `ConversationGate`, which lets a thread open when the check fails: a button records and sends with
 * nobody looking, so here a check that fails refuses.
 */
internal class PttPinGate(
    offered: Lazy<OfferedConversations>,
    groups: Lazy<GroupRepository>,
    private val me: suspend () -> String,
    // Off the session's thread: the chat list's rows are read and labelled for one answer.
    private val work: CoroutineDispatcher = Dispatchers.Default,
) {
    private val offered by offered
    private val groups by groups

    suspend fun check(target: PttTarget): PttPin =
        try {
            withTimeoutOrNull(CHECK_MS) { withContext(work) { read(target) } } ?: PttPin.Unknown
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            Log.w(TAG, "pin check failed: ${e.javaClass.simpleName}")
            PttPin.Unknown
        }

    /** Emits once at the start, then whenever [target] may have stopped being offered: a block, a group left. */
    fun changes(target: PttTarget): Flow<Unit> = offered.changes(ShortcutWatch.of(listOf(target.id)))

    private suspend fun read(target: PttTarget): PttPin {
        // The id must be the kind the pin says it is: a room's id sent to as a DM would be a message to nobody.
        val kind =
            when (target.kind) {
                PttTargetKind.DM -> ConversationKind.DM
                PttTargetKind.GROUP -> ConversationKind.GROUP
            }
        if (Conversations.kindFor(target.id) != kind || !offered.isOffered(target.id)) return PttPin.Gone
        return when (target.kind) {
            PttTargetKind.DM -> PttPin.Dm(target.id)
            PttTargetKind.GROUP -> groups.find(target.id)?.let { joined(it) } ?: PttPin.Gone
        }
    }

    private suspend fun joined(row: GroupEntity): PttPin? {
        val info = row.takeIf { !it.left }?.toGroupInfo() ?: return null
        return PttPin.Group(info).takeIf { me() in info.members }
    }

    private companion object {
        const val TAG = "PttPinGate"

        /** A press waits this long at most for the answer: past it nobody is still holding the button for a tone. */
        const val CHECK_MS = 3_000L
    }
}

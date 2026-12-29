package app.getknit.knit.mesh

import android.util.Log
import app.getknit.knit.data.GroupRepository
import app.getknit.knit.data.MessageRepository
import app.getknit.knit.data.PeerRepository
import app.getknit.knit.data.message.BlockedFrame
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.settings.InboundSettings
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.ReactionContent
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * `blocked_frames`' writers (ADR 2026-09.bts9's 2026-12-18 amendment, the session-set contract §4, revision 180): what
 * a block hides stays hidden. Two doors write it, [recordAtGate] and [recordBeforeUnblock], both through [entryFor];
 * both fail closed (`SettingsStore.unblock`). Read on the delivery path alone (`InboundPipeline`), never by custody,
 * relay or a digest (ADR 2026-09.bts9).
 */
class BlockedFrames(
    private val messages: MessageRepository,
    private val groups: GroupRepository,
    private val peers: PeerRepository,
    private val settings: InboundSettings,
    private val selfId: suspend () -> String,
    // The store [recordBeforeUnblock] walks; null where it never runs (the pipeline's gate).
    private val custody: ForwardStore? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * Records [env] in [owner]'s bucket (its sender, or the creator of the group it posts to); [authenticated] when
     * only its sender could have made it (signed, or sealed with the pair's keys). True when `blocked_frames` holds it,
     * or never would; false when the write failed. Never throws.
     */
    suspend fun recordAtGate(
        env: RelayEnvelope,
        authenticated: Boolean,
        me: String,
        owner: String = env.senderId,
    ): Boolean =
        runCatchingUnlessCancelled {
            entryFor(env, authenticated, me, owner)?.let { messages.recordBlocked(listOf(it)) }
            true
        }.getOrElse {
            Log.w(TAG, "blocked_frames write failed: ${it.javaClass.simpleName}")
            false
        }

    /**
     * What a block hides stays hidden: run by `SettingsStore.unblock` before [nodeId] leaves `blockedNodeIds`
     * ([InboundSettings.blockedSince], [entryFor], [MessageRepository.recordBlocked]). Does nothing for a [nodeId]
     * outside `blockedNodeIds`. Off the main thread: custody's index first (no bytes), then only the candidates' bytes,
     * in chunks. Throws when it fails, and `SettingsStore.unblock` then changes nothing.
     */
    suspend fun recordBeforeUnblock(nodeId: String): Unit =
        withContext(Dispatchers.IO) {
            // Outside `blockedNodeIds`: nothing to record, so this never fails.
            if (nodeId !in settings.blockedNodeIds.first()) return@withContext
            val store = checkNotNull(custody) { "no custody to walk" }
            val me = selfId()
            val since = settings.blockedSince(nodeId) ?: Long.MIN_VALUE
            val now = clock()
            val candidates =
                store.liveIndex(now).filter { frame ->
                    frame.receivedAt >= since &&
                        (
                            (frame.senderId == nodeId && (frame.type == FrameType.CHAT || frame.type == FrameType.REACTION)) ||
                                (frame.type == FrameType.CHAT && frame.groupId?.let { groups.find(it) == null } == true)
                        )
                }
            // Oldest first by `receivedAt`: this phone's receive order, never the sender's clock.
            val entries =
                candidates.sortedBy { it.receivedAt }.map { it.id }.chunked(SWEEP_CHUNK).flatMap { ids ->
                    val loaded = store.liveFramesByIds(ids, now).associateBy { it.envelope.id }
                    ids.mapNotNull { id -> loaded[id] }.mapNotNull { frame ->
                        val env = frame.envelope
                        val signed = frame.sig.isNotEmpty()
                        when {
                            env.senderId == nodeId -> entryFor(env, signed, me, nodeId)
                            createdByAndNotHeld(env, nodeId) -> entryFor(env, signed, me, nodeId)
                            else -> null
                        }
                    }
                }
            // `pendingOf`: [nodeId]'s own bucket alone.
            messages.recordBlocked(entries, pendingOf = setOf(bucketOf(nodeId)))
            if (entries.isNotEmpty()) Log.i(TAG, "recordBeforeUnblock: ${entries.size} frame(s)")
        }

    /**
     * What `blocked_frames` keeps of [env], counted against [owner]'s bucket, or null when it keeps nothing:
     * [authenticated] frames only, never a room post, nor an id that already holds that sender's row or sits in the
     * deleted record ([reactsInAThread]).
     */
    internal suspend fun entryFor(
        env: RelayEnvelope,
        authenticated: Boolean,
        me: String,
        owner: String,
    ): BlockedFrame? {
        if (!authenticated || env.senderId == me) return null
        val group = env.group
        val isGroup =
            when {
                env.type == FrameType.CHAT && group != null -> {
                    val local = groups.find(group.id)
                    val ours = if (local != null) !local.left else me in group.members
                    if (!ours) return null
                    true
                }

                env.type == FrameType.CHAT && env.recipientId == me -> {
                    false
                }

                env.type == FrameType.REACTION && reactsInAThread(env) -> {
                    false
                }

                else -> {
                    return null
                }
            }
        if (messages.senderOf(env.id) == env.senderId || messages.isDeleted(env.senderId, env.id)) return null
        return BlockedFrame(env.senderId, env.id, bucketOf(owner), isGroup, foreign = env.senderId != owner)
    }

    /** The bucket [nodeId] counts against: its device tag's when `blockedDeviceTags` names it. */
    private suspend fun bucketOf(nodeId: String): String {
        val tag = peers.find(nodeId)?.deviceTag
        return if (tag != null && tag in settings.blockedDeviceTags.first()) TAG_BUCKET + tag else nodeId
    }

    /**
     * A cleartext reaction this phone may come to show in a one-to-one or group thread: its target held there, or not held
     * yet. A reaction to a room post held here is never kept.
     */
    private suspend fun reactsInAThread(env: RelayEnvelope): Boolean {
        val target = WireCodec.decodeChecked<ReactionContent>(env.payload)?.messageId ?: return false
        val conversation = messages.conversationOf(target) ?: return true
        return !Conversations.isPublicRoom(conversation)
    }

    /** A group chat frame from someone else in a group [creator] made that this phone does not hold. */
    private suspend fun createdByAndNotHeld(
        env: RelayEnvelope,
        creator: String,
    ): Boolean {
        val group = env.group ?: return false
        return env.type == FrameType.CHAT && group.createdBy == creator && groups.find(group.id) == null
    }

    private companion object {
        const val TAG = "BlockedFrames"

        /** A device tag's bucket name: apart from every node id, which is hex. */
        const val TAG_BUCKET = "t:"

        /** Frames whose bytes one read of the sweep loads. */
        const val SWEEP_CHUNK = 200
    }
}

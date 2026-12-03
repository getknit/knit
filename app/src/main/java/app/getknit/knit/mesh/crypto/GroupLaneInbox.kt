package app.getknit.knit.mesh.crypto

/**
 * The receiver's memory of group call lane invites (ADR 2026-12.fc65, the design pass's R1), per sender: the last invite it
 * took, so a recording or an older copy never moves a member back to a lane the host has since replaced, and one invite it
 * could not open yet because the sender's key had not arrived, held to be tried again when it does.
 *
 *  - **Taken:** an invite is taken from a sender only with a `sentAt` (the sender's clock, signed) newer than the last one
 *    taken from it in the same session. A new session starts over. The invite's own seal binds its session, so an older
 *    session's invite never opens under a newer session's key either way.
 *  - **Held:** one per sender, the newest by `sentAt`; whoever reads it takes it out ([release]). The mesh holds only an
 *    invite whose kid the call layer does not know yet and drops it once it is older than `GroupCallManager.FRESH_MS`,
 *    since an invite is re-sent on every beacon round.
 *
 * In memory: a restart loses both, as it loses the call session and its keys. Bounded by [maxSenders] each, the oldest
 * entry going first; the mesh hands only frames from current, accepted members of a group this phone holds. Thread-safe.
 */
class GroupLaneInbox(
    private val maxSenders: Int = MAX_SENDERS,
) {
    /** One invite frame held unopened: its id, stamp, group, the kid it names and its payload as received. */
    class Held(
        val frameId: String,
        val sentAt: Long,
        val groupId: String,
        val kid: Int,
        val payload: ByteArray,
    ) {
        override fun toString(): String = "GroupLaneInbox.Held(kid=${Integer.toHexString(kid)})"
    }

    private class Taken(
        val sid: String,
        val sentAt: Long,
    )

    private val held = bounded<Held>()
    private val taken = bounded<Taken>()

    /** Whether an invite from [senderId] in session [sid] stamped [sentAt] is newer than the last one taken there. */
    @Synchronized
    fun admits(
        senderId: String,
        sid: String,
        sentAt: Long,
    ): Boolean {
        val last = taken[senderId] ?: return true
        return last.sid != sid || sentAt > last.sentAt
    }

    /** Records an invite from [senderId] in session [sid] stamped [sentAt] as taken, and drops a held one no newer. */
    @Synchronized
    fun take(
        senderId: String,
        sid: String,
        sentAt: Long,
    ) {
        taken.remove(senderId)
        taken[senderId] = Taken(sid, sentAt)
        if ((held[senderId]?.sentAt ?: Long.MAX_VALUE) <= sentAt) held.remove(senderId)
    }

    /** Holds [invite] from [senderId], unless one held from it is as new or newer. */
    @Synchronized
    fun hold(
        senderId: String,
        invite: Held,
    ) {
        val before = held[senderId]
        if (before != null && before.sentAt >= invite.sentAt) return
        held.remove(senderId)
        held[senderId] = invite
    }

    /** The invite held from [senderId], taken out, or null. */
    @Synchronized
    fun release(senderId: String): Held? = held.remove(senderId)

    /** How many invites are held (tests). */
    @Synchronized
    fun heldCount(): Int = held.size

    private fun <V> bounded(): LinkedHashMap<String, V> =
        object : LinkedHashMap<String, V>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?): Boolean = size > maxSenders
        }

    companion object {
        /** More senders than any group call has members. */
        const val MAX_SENDERS = 64
    }
}

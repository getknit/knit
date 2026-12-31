package app.getknit.knit.mesh

/**
 * Whether a group frame meets a group request the user deleted (#386, `InboundSettings.declinedGroups`), and whether it
 * lifts that decline. Pure: the reads it needs are handed in, and each runs only for a declined id, cheapest first.
 *
 * Only a post lifts ([Post], `InboundPipeline.handleChat`'s chat frame): never a seed, root gossip, a rename or a quiet
 * merge, which a member's app sends with no act of its user's. A post lifts when all three hold:
 *
 * - its sender is someone else whose own DM the user accepted ([Reads.contact], what `Conversations.isAccepted`'s group
 *   clause reads);
 * - it is stamped after the decline on the sender's clock ([Post.sentAt], already clamped by `clampFuture`);
 * - it first arrived here after the decline on ours ([Reads.arrivedAt], custody's `receivedAt`, stamped once before the
 *   frame is dispatched and never rewritten by a re-serve; a frame custody does not hold is arriving at [Reads.now]).
 *
 * The stamp alone is not enough: custody re-serves a post for 24 h and the start and heal replay our own custody's
 * undelivered group frames, so a contact whose clock runs ahead would undo the decline on every replay of a post we read
 * before it (the crypto design pass, 2026-12-30). The arrival alone is not enough either: a post written before the
 * decline can reach us after it. Costs, accepted: a contact whose clock runs slow brings the group back only once their
 * clock passes the decline; and a post custody does not hold arrives now, so one custody never held (point-to-point,
 * refused in its write) or evicted, arriving again after the decline, counts as arriving then: a fast-clocked contact's
 * post written before the decline can bring the group back once that way.
 *
 * The verdict is local presentation: no custody, relay or carry decision reads it, and nothing is sent.
 */
object DeclineGate {
    enum class Verdict {
        /** The group was not declined: the frame takes the ordinary path. */
        NOT_DECLINED,

        /** Declined, and this frame does not lift it: a group with no row stays unmade (a held row is never refused). */
        REFUSE,

        /** Declined, and this post lifts it: reconcile as ever, then lift the decline read here (compare-and-remove). */
        LIFT,
    }

    /** A chat post that may lift a decline: its frame id, sender and clamped stamp. */
    class Post(
        val id: String,
        val senderId: String,
        val sentAt: Long,
    )

    /** What the verdict may read, each only for a declined id. */
    class Reads(
        val me: String,
        val now: () -> Long,
        val arrivedAt: suspend (frameId: String) -> Long?,
        val contact: suspend (senderId: String) -> Boolean,
    )

    /** The verdict for a frame of a group declined at [declinedAt] (null: not declined), [post] when it is one. */
    suspend fun verdict(
        declinedAt: Long?,
        post: Post?,
        reads: Reads,
    ): Verdict =
        when {
            declinedAt == null -> Verdict.NOT_DECLINED
            post != null && lifts(declinedAt, post, reads) -> Verdict.LIFT
            else -> Verdict.REFUSE
        }

    private suspend fun lifts(
        declinedAt: Long,
        post: Post,
        reads: Reads,
    ): Boolean {
        if (post.senderId == reads.me || post.sentAt <= declinedAt) return false
        val arrived = reads.arrivedAt(post.id) ?: reads.now()
        return arrived > declinedAt && reads.contact(post.senderId)
    }
}

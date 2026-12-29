package app.getknit.knit.mesh.spool

/**
 * A DM thread's head on this phone's clock (the session-set contract §11, revisions 108 and 117): the newest `sentAt` of
 * our own messages in it ([ownSentAt], our clock wrote it), and the newest `arrivedAt` of the peer's ([peerArrivedAt], our
 * clock at arrival). Never a peer's stamp.
 */
class ThreadHead(
    val peerId: String,
    val ownSentAt: Long?,
    val peerArrivedAt: Long?,
)

/**
 * The activity a set peer's relay unit is ranked by ([RelayRank.activityAt]; the session-set contract §11, revisions 108
 * and 117). Pure: it reads the thread heads and the acceptance answer it is handed and keeps nothing.
 *
 * The rule: our own message's `sentAt` when it heads the thread, else the peer message's `arrivedAt` here. Only our own
 * messages and accepted threads count: a peer's message in a thread we haven't accepted (a message request) moves
 * nothing, so a stranger can't lead the order by writing. Every stamp is this phone's, so a peer's clock set ahead can't
 * pin it either.
 */
object ThreadActivity {
    /** Each peer's activity from [heads], or none: a peer with no counted message is absent. [accepted] answers per peer. */
    fun of(
        heads: Collection<ThreadHead>,
        accepted: (String) -> Boolean,
    ): Map<String, Long> =
        heads
            .mapNotNull { head ->
                val theirs = head.peerArrivedAt?.takeIf { accepted(head.peerId) }
                listOfNotNull(head.ownSentAt, theirs).maxOrNull()?.let { head.peerId to it }
            }.toMap()

    /** Units in the order the session-set contract §11 gives them (revision 108): newest activity first, ties by id. */
    val PEER_ORDER: Comparator<Pair<String, Long?>> =
        compareByDescending<Pair<String, Long?>> { it.second ?: Long.MIN_VALUE }.thenBy { it.first }
}

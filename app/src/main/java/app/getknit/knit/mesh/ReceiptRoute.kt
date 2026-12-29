package app.getknit.knit.mesh

/**
 * Where a DM's ✓✓ goes when its seal didn't (the session-set contract §6, revision 174): the legacy cleartext receipt is
 * only for an author who can't read a sealed one. A session-set peer always can, and drops a cleartext answer from a
 * sealing peer, so toward one the ✓✓ is held, never sent in the clear: an answer for a session the peer holds,
 * a first delivery's (no answer, so it may carry an init) for the peer's entry into the keep set. FSR §7's pairs keep
 * the cleartext fallback.
 */
internal enum class ReceiptRoute {
    CLEAR,
    HOLD_DECLINED,
    HOLD_WITHHELD,
    ;

    companion object {
        /** The route for a ✓✓ sealed as an [answer] or not, toward an author [inSet] says is a set peer. */
        fun of(
            answer: Boolean,
            inSet: Boolean,
        ): ReceiptRoute =
            when {
                !inSet -> CLEAR
                answer -> HOLD_DECLINED
                else -> HOLD_WITHHELD
            }

        /**
         * Whether the author is a set peer, from the set store's [read]: one that failed reads as in the set, so the ✓✓ is
         * held rather than sent in the clear (the security review of revision 174), as `resealAndFlood` reads an unreadable
         * standing (revision 95).
         */
        fun inSet(read: Result<Boolean>): Boolean = read.getOrDefault(true)
    }
}

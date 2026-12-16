package app.getknit.knit.mesh.bluetooth

/**
 * One listener's accept loop, from its open to its death (ADR 2026-12.7fay). Blocking: the wiring gives it a thread,
 * and [PsmRotation] launches exactly one per listener.
 *
 *  - A throw from [accept] is tried once more: Java's accept also throws on one bad client descriptor, with the listener
 *    still good. A second in a row ends the loop, and [ended] hears it whatever ended it. A closed or dead server throws
 *    both times at once.
 *  - `parked` is read after [accept] returns, never before it blocks: a client that connects while the plane is stopped is
 *    handed to [refuse] on this thread, unread and unanswered.
 */
internal class AcceptLoop<S : Any, C : Any>(
    private val accept: (S) -> C,
    private val refuse: (HeldListener<S>, C) -> Unit,
    private val serve: (C) -> Unit,
    private val ended: (HeldListener<S>) -> Unit,
) {
    fun run(listener: HeldListener<S>) {
        var throws = 0
        try {
            while (throws < MAX_THROWS) {
                val client = runCatching { accept(listener.server) }.getOrNull()
                if (client == null) {
                    throws++
                } else {
                    throws = 0
                    if (listener.parked) refuse(listener, client) else serve(client)
                }
            }
        } finally {
            ended(listener)
        }
    }

    private companion object {
        const val MAX_THROWS = 2
    }
}

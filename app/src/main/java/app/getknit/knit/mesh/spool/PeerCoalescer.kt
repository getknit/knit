package app.getknit.knit.mesh.spool

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Peers offered faster than they can be handled, merged into one pending set and one drain job: whatever piles up while
 * the job waits for [lock] (a derivation holding it, say) is taken whole when it gets the lock, and [drain] runs once for
 * the batch. A second job is launched only after the first took its batch, so however many offers arrive meanwhile, at
 * most one job waits. What `ScopeSync.onUnitMoved` uses, since an accepted contact alternating sessions emits a unit move
 * per frame (the session-set contract §11; the security review), and `ScopeSync.onScopeTableChanged`, whose every event is
 * one key. A job cancelled before it took its batch (a stop, a pause) clears its mark as it completes, so the next offer
 * launches again and the batch is still pending for it.
 */
internal class PeerCoalescer(
    private val lock: Mutex,
    private val drain: suspend (Set<String>) -> Unit,
) {
    private val pending = LinkedHashSet<String>()
    private val queued = AtomicBoolean(false)
    private val launched = AtomicInteger()

    /** Adds [peerId] to the pending set, and launches the drain on [host] unless one is already waiting. */
    fun offer(
        peerId: String,
        host: CoroutineScope,
    ) {
        synchronized(pending) { pending += peerId }
        if (!queued.compareAndSet(false, true)) return
        launched.incrementAndGet()
        val took = AtomicBoolean(false)
        host
            .launch {
                lock.withLock {
                    // Cleared under the lock, before the take: an offer from here on starts the next job, which waits its turn.
                    queued.set(false)
                    took.set(true)
                    val batch = synchronized(pending) { pending.toSet().also { pending.clear() } }
                    if (batch.isNotEmpty()) drain(batch)
                }
            }.invokeOnCompletion {
                // A job cancelled before it took its batch (a stop, a pause) must not leave the next offer thinking one waits:
                // the batch stays pending for it.
                if (!took.get()) queued.set(false)
            }
    }

    /** How many peers wait, and how many drain jobs were ever launched: for the tests. */
    fun pendingCount(): Int = synchronized(pending) { pending.size }

    fun launches(): Int = launched.get()
}

package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.data.crypto.AnsweredInit
import app.getknit.knit.data.crypto.IdentityKeyStore
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Coalesces option (d)'s writes (the session-set contract §3): every v4 init answered in the set joins the record in
 * `identity.key`, and each write rewrites and re-encrypts that whole file. Since revision 46 a stranger's fresh v4 init
 * that opens enters the set, so a hostile peer could otherwise force one rewrite per init. Answers wait here, in
 * memory, and go out in one write at most once per [delayMs] (the first answer after a write starts the window).
 *
 * A crash inside the window loses only the answers still pending, never the file: [write] is the store's one atomic
 * rewrite (`AtomicFileWrite`). A lost answer costs what §13 already accepts for an init answered after a backup's
 * snapshot: a restore may add that init again. The pending list is bounded as the record is
 * ([IdentityKeyStore.boundAnswered]), so a flood between two writes can't grow it.
 *
 * Every touch of the stored record ([write], [forgetStored]) runs under one monitor, the batch taken inside it: a forget
 * that lands while a flush is writing waits for that write and then removes what it wrote, and one that lands first has
 * already taken its peer out of the pending list the flush reads. Without it a flush's batch, taken before the forget and
 * written after, put a forgotten peer back (the 2b reviews). A forget's stored half runs on [scope], never on its
 * caller's thread: the caller may be a tap on the main thread, and the store's rewrite is a Keystore seal.
 */
class AnsweredInitWriter(
    private val scope: CoroutineScope,
    private val write: (List<AnsweredInit>, Long) -> Unit,
    // Drops the stored record's entries of every peer the predicate names (`IdentityKeyStore.forgetAnsweredWhere`).
    private val forgetStored: ((String) -> Boolean) -> Unit = {},
    private val clock: () -> Long,
    private val delayMs: Long = COALESCE_MS,
    private val log: (String) -> Unit = {},
    // Whether the peer is in `blockedNodeIds` now: an init opens ahead of `InboundPipeline`'s `blockedNodeIds` read,
    // and its answer must not write the peer back into the record [forget] took it out of.
    private val blocked: suspend (String) -> Boolean = { false },
) {
    private val pending = ArrayList<AnsweredInit>()
    private var job: Job? = null

    // Serializes the stored record's writes and forgets (see the class KDoc).
    private val storeLock = Any()

    /** [peerId]'s init [alias] was answered in the set now: it joins the next write, unless [blocked]. */
    suspend fun record(
        peerId: String,
        alias: SessionId,
    ) {
        if (blocked(peerId)) return
        synchronized(this) {
            pending += AnsweredInit(peerId, alias.toByteArray(), clock())
            if (pending.size > IdentityKeyStore.ANSWERED_MAX) {
                val kept = IdentityKeyStore.boundAnswered(pending, clock())
                pending.clear()
                pending += kept
            }
            if (job == null) {
                job =
                    scope.launch {
                        delay(delayMs)
                        flush()
                    }
            }
        }
    }

    /**
     * Writes everything pending now, in one rewrite; the window's end calls it, and so do the mesh's stop and a backup's
     * snapshot. Runs the write on its caller's thread: never call it on the main thread. A write that throws is logged
     * and its
     * answers dropped: the record is best-effort (§13), and a retry loop over a failing Keystore would only rewrite more.
     */
    fun flush() {
        synchronized(storeLock) {
            val batch =
                synchronized(this) {
                    job = null
                    pending.toList().also { pending.clear() }
                }
            if (batch.isEmpty()) return
            runCatching { write(batch, clock()) }.onFailure { log("answered-init record not written: ${it.javaClass.simpleName}") }
        }
    }

    /**
     * [BlockListWatch] took [peerId], the contact was removed or its request declined: its answers leave the pending
     * list at once,
     * on the caller's thread, and the stored record on [scope], after any write in progress. Cheap for the caller: safe
     * on the main thread. A failing write is logged, as [flush]'s. The returned job is the stored half (tests join it).
     */
    fun forget(peerId: String): Job = forgetWhere { it == peerId }

    /** [forget] for each of [peerIds], in one rewrite at most (a retention sweep's discarded request threads). */
    fun forgetAll(peerIds: Set<String>): Job = forgetWhere { it in peerIds }

    /**
     * Keeps only [peerIds]' answers, pending and stored (a restore: the record's other peers were not wiped, so their
     * entries have nothing left to cover). As [forget], the stored half on [scope].
     */
    fun keepOnly(peerIds: Set<String>): Job = forgetWhere { it !in peerIds }

    private fun forgetWhere(drop: (String) -> Boolean): Job {
        synchronized(this) { pending.removeAll { drop(it.peerId) } }
        return scope.launch {
            synchronized(storeLock) {
                runCatching { forgetStored(drop) }.onFailure { log("answered-init record not cleared: ${it.javaClass.simpleName}") }
            }
        }
    }

    /** Answers waiting for the next write (tests). */
    internal fun pendingCount(): Int = synchronized(this) { pending.size }

    companion object {
        /** At most one rewrite of `identity.key` per 30 s for the record, whatever the init rate. */
        const val COALESCE_MS = 30_000L
    }
}

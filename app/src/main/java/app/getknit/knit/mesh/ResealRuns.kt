package app.getknit.knit.mesh

import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.mesh.protocol.Protocol

/**
 * The session set's re-seal runs, one per peer (the session-set contract §6, "How a re-seal runs", revisions 68 and 71):
 * a run seals the newest [batchSize] DMs to the peer still unacked that it has not sealed yet, and its next batch goes at
 * the first pass after a ✓✓ arrives for any DM of the batch before it. The run ends when nothing is left. A peer that never
 * acks gets one batch per run, and a new run replaces one still going. Only a ✓✓ releases a batch: a DM deleted meanwhile
 * leaves the unacked set, so it leaves the run, and releases nothing.
 *
 * A batch is handed out ([peek]) before it goes and recorded ([commit]) once quota admits it ([ResendQuota], revisions 86
 * and 87): a run whose next batch waits for room stays owed ([owed]) and is tried again at each pass. Ids that never went
 * (a seal that failed, a second pass that didn't fit) are the hold's durable waits, not the run's (revisions 90 to 92). A sealed ✓✓ noted
 * here ([noteTick]) releases as the database's tick does, so deleting the ✓✓'d DMs never stalls a run (D8).
 *
 * In memory, as the contract allows: after a restart the run begins again when the core asks for it, and the peer drops the
 * copies it already holds. Pure: the caller reads the unacked rows and the ✓✓s and seals what it is handed. Every method
 * holds this object's monitor, so a run the inbound path begins and one the 60 s pass releases never interleave; each
 * batch names the run it came from ([generation]), and a run replaced since releases nothing.
 */
internal class ResealRuns(
    private val batchSize: Int = BATCH,
) {
    /** One unacked DM of ours as a run judges it: its id and when it was written. */
    class Candidate(
        val id: String,
        val writtenAt: Long,
    )

    /**
     * A run's last batch, awaiting a ✓✓ for any of its [ids]. [ticked]: a sealed ✓✓ for one of them was noted here
     * ([noteTick]), whether or not its row is still present.
     */
    class Awaiting(
        val peer: String,
        val generation: Long,
        val ids: Set<String>,
        val ticked: Boolean = false,
    )

    /** A run whose next batch is owed: its first, or one a ✓✓ released, still waiting for room ([ResendQuota]). */
    class Owed(
        val peer: String,
        val generation: Long,
    )

    private class Run(
        val generation: Long,
        // A classical reset that took the set's route only because the peer's standing couldn't be read (revision 95).
        var fellBack: Boolean = false,
    ) {
        val sealed = HashSet<String>()
        var last: Set<String> = emptySet()
        var owed = true
        var ticked = false
    }

    private val runs = HashMap<String, Run>()
    private var generations = 0L

    /**
     * Starts a run toward [peer], replacing any run still going, its first batch owed. Its generation. [fellBack]: a
     * classical reset that took this route only because the peer's standing couldn't be read ([takeFellBack]).
     */
    @Synchronized
    fun start(
        peer: String,
        fellBack: Boolean = false,
    ): Long {
        val run = Run(++generations, fellBack)
        runs[peer] = run
        return run.generation
    }

    /** Every run whose next batch is owed, for the pass to seal what quota admits ([ResendQuota]). */
    @Synchronized
    fun owed(): List<Owed> = runs.filterValues { it.owed }.map { (peer, run) -> Owed(peer, run.generation) }

    /**
     * The next batch [peer]'s run [generation] owes: the newest [batchSize] of [unacked] it has not sealed, oldest first,
     * committing nothing. Null when the run was replaced or ended, or owes nothing; empty when none is left.
     */
    @Synchronized
    fun peek(
        peer: String,
        generation: Long,
        unacked: List<Candidate>,
    ): List<String>? {
        val run = runs[peer]?.takeIf { it.generation == generation && it.owed } ?: return null
        return unacked
            .asSequence()
            .filter { it.id !in run.sealed }
            .sortedWith(compareByDescending<Candidate> { it.writtenAt }.thenByDescending { it.id })
            .take(batchSize)
            .toList()
            .asReversed()
            .map { it.id }
    }

    /**
     * Records [batch] as [peer]'s run [generation]'s next one, sealed now: its last batch, awaiting a ✓✓. An empty batch
     * ends the run. False when the run was replaced or ended since [peek].
     */
    @Synchronized
    fun commit(
        peer: String,
        generation: Long,
        batch: List<String>,
    ): Boolean {
        val run = runs[peer]?.takeIf { it.generation == generation && it.owed } ?: return false
        if (batch.isEmpty()) {
            runs.remove(peer, run)
            return true
        }
        run.sealed += batch
        run.last = batch.toSet()
        run.owed = false
        run.ticked = false
        return true
    }

    /** Every run's last batch awaiting a ✓✓, for the pass to ask which drew one. */
    @Synchronized
    fun awaiting(): List<Awaiting> =
        runs.filterValues { !it.owed }.map { (peer, run) -> Awaiting(peer, run.generation, run.last, run.ticked) }

    /** A ✓✓ arrived for a DM of [peer]'s run [generation]'s last batch: its next batch is owed. */
    @Synchronized
    fun markOwed(
        peer: String,
        generation: Long,
    ) {
        runs[peer]?.takeIf { it.generation == generation }?.owed = true
    }

    /**
     * A sealed ✓✓ from [peer] for our DM [id] (D8): noted in memory, so a last batch whose ✓✓'d DMs were deleted since
     * still releases the next.
     */
    @Synchronized
    fun noteTick(
        peer: String,
        id: String,
    ) {
        val run = runs[peer] ?: return
        if (!run.owed && id in run.last) run.ticked = true
    }

    /**
     * Starts a run toward [peer] over [unacked] and hands out its first batch, committed at once (no quota): [start],
     * [peek] and [commit] together. An empty batch keeps no run.
     */
    @Synchronized
    fun begin(
        peer: String,
        unacked: List<Candidate>,
    ): List<String> {
        val generation = start(peer)
        val batch = peek(peer, generation, unacked).orEmpty()
        commit(peer, generation, batch)
        return batch
    }

    /**
     * The next batch of [peer]'s run [generation], a ✓✓ having arrived for a DM of its last one, committed at once: empty,
     * and the run ends, when none is left; empty too when the run was replaced or ended since [awaiting] named it.
     */
    @Synchronized
    fun release(
        peer: String,
        generation: Long,
        unacked: List<Candidate>,
    ): List<String> {
        if (runs[peer]?.generation != generation) return emptyList()
        markOwed(peer, generation)
        val batch = peek(peer, generation, unacked) ?: return emptyList()
        commit(peer, generation, batch)
        return batch
    }

    /** [ids] went to [peer] by another path (a straggler's wait): [peer]'s run, if one goes, never seals them again. */
    @Synchronized
    fun noteSealed(
        peer: String,
        ids: Collection<String>,
    ) {
        runs[peer]?.sealed?.addAll(ids)
    }

    /**
     * Whether [peer]'s run fell back from a classical reset ([start]), cleared as it answers: whoever ends that run for a
     * peer read out of the set runs FSR §7's re-seal, once.
     */
    @Synchronized
    fun takeFellBack(peer: String): Boolean {
        val run = runs[peer] ?: return false
        return run.fellBack.also { run.fellBack = false }
    }

    /** Ends [peer]'s run (`BlockListWatch`): nothing more is sealed for it. */
    @Synchronized
    fun end(peer: String) {
        runs.remove(peer)
    }

    /** Whether a run toward [peer] is going (the tests' read). */
    @Synchronized
    fun running(peer: String): Boolean = peer in runs

    companion object {
        /** DMs per batch (revision 68). */
        const val BATCH = 50

        /**
         * Whether a DM's latest copy, stamped [frameSentAt], may still be served by a carrier at [now] (revision 69): within
         * custody's DM TTL plus the skew. dmgw's second pass carries only such ids; an older one crosses only this phone's
         * own sends, so no carrier's seen window can be holding it. So the pass never covered a copy custody refused behind
         * an expired row of its id that no sweep had reached yet; that gap is closed in custody itself, where only a live
         * row holds an id (the contract's §6, revision 95, knit-next #400), and no pass needs to cover it.
         */
        fun servable(
            frameSentAt: Long,
            now: Long,
        ): Boolean = frameSentAt + ForwardRepository.DEFAULT_TTL_MS + Protocol.MAX_FUTURE_SKEW_MS > now
    }
}

/**
 * The second passes owed to re-seals (ADR 2026-10.dmgw, #171; the session-set contract §6, revision 75): each re-seal's ids,
 * sealed once more when the routers' dedup window has run out. A classical reset's pass ([Pass.replaces]) replaces that
 * peer's earlier classical one, as FSR §7 always has. Each batch of a set run has its own pass, due after its own batch, and
 * a later batch never replaces a pending one. A pass is taken out before it runs, so it runs once and never re-arms. In
 * memory, as before.
 */
internal class SecondPasses {
    /** One re-seal's second pass. */
    class Pass(
        val peer: String,
        val dueAt: Long,
        ids: Set<String>,
        // The first pass's window: FSR §7's 24 h, or none for the session set's (revision 64).
        val windowMs: Long,
        // A classical reset's pass, which the peer's next classical one replaces.
        val replaces: Boolean,
    ) {
        /** The ids the pass seals again; [forgetIds] takes ones a retry sealed first out of it in place. */
        val ids: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet(ids))

        /** Ids the first pass could not seal (no key yet): owed the second try whatever their stamp says. */
        val unsealed: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

        /** Its stored row (a set pass, revision 95), 0 while it has none. */
        @Volatile var seq: Long = 0
    }

    private val passes = ArrayList<Pass>()

    /** Records [pass]; a replacing one drops the peer's earlier replacing passes. */
    @Synchronized
    fun add(pass: Pass) {
        if (pass.replaces) passes.removeAll { it.peer == pass.peer && it.replaces }
        passes += pass
    }

    /** The passes due at [now], taken out. */
    @Synchronized
    fun takeDue(now: Long): List<Pass> {
        val due = passes.filter { now >= it.dueAt }
        passes.removeAll(due.toSet())
        return due
    }

    /**
     * Takes [ids] out of every pass pending toward [peer]: a retry sealed them first, and their second pass is the one it
     * owes (revision 93), so no earlier pass seals them a third time.
     */
    @Synchronized
    fun forgetIds(
        peer: String,
        ids: Collection<String>,
    ): List<Pass> {
        if (ids.isEmpty()) return emptyList()
        val gone = ids.toSet()
        // In place: a first pass still sealing holds its pass and writes its unsealed ids to it afterwards. The passes
        // changed, for their stored rows to follow.
        return passes.filter { pass -> pass.peer == peer && pass.ids.any { it in gone } }.onEach { pass ->
            pass.ids.removeAll(gone)
            pass.unsealed.removeAll(gone)
        }
    }

    /** Takes out every pass pending toward [peer] (its peer is gone, in `blockedNodeIds` or removed), and returns them. */
    @Synchronized
    fun dropPeer(peer: String): List<Pass> {
        val gone = passes.filter { it.peer == peer }
        passes.removeAll(gone.toSet())
        return gone
    }

    /** Puts back passes read from the store after a restart (revision 95), each once by its row. */
    @Synchronized
    fun restore(stored: List<Pass>) {
        val held = passes.mapTo(HashSet()) { it.seq }
        passes += stored.filter { it.seq !in held }
    }

    /** The passes still pending toward [peer] (the tests' read). */
    @Synchronized
    fun pendingFor(peer: String): List<Pass> = passes.filter { it.peer == peer }
}

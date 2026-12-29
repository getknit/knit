package app.getknit.knit.mesh.spool

import app.getknit.knit.mesh.CarriedFrame
import app.getknit.knit.mesh.runCatchingUnlessCancelled
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [ResealHold]'s bookkeeping with its persisted restart marks ([ResealMarks]; spec C-4.4-19, the relay-reroot contract §3,
 * revisions 4 to 8): every write to the marks under one lock with the hold change it follows (a put and its add, a drop and
 * its remove), so a round's remove never lands before the add it answers; and the once-per-process start pass. Owned by
 * [ScopeSync], which holds no mark of its own.
 */
internal class ResealBook(
    private val hold: ResealHold,
    private val marks: ResealMarks,
    private val log: (String) -> Unit,
) {
    private val lock = Mutex()

    // Ids whose re-seal every relay of its placement has now taken, to unmark at the next [flush]. Guarded by itself.
    private val fullyPushed = LinkedHashSet<String>()

    // The once-per-process start pass ([takeStart]): taken by the first start, and the ids it handed out and [hold] has not
    // yet held, which it then records as re-sealed at start.
    private val startPassTaken = AtomicBoolean(false)
    private val startPassIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Holds [frames], [peerId]'s pass, and marks what it held, in one write: a held id the start pass handed out (consumed)
     * is recorded as re-sealed at start, every other held id is owed its own start re-seal again, and a start-pass id this
     * pass could not hold loses its mark. Returns the ids held.
     */
    suspend fun hold(
        peerId: String,
        frames: List<Resealed>,
        ttlMs: Long,
        now: Long,
    ): List<String> {
        val ids = frames.map { it.frame.envelope.id }
        val held =
            runCatchingUnlessCancelled {
                lock.withLock {
                    val held =
                        frames
                            .filter {
                                (it.scopeHex != null || it.sessionTag != null) &&
                                    hold.put(peerId, it.frame, it.scopeHex, ttlMs, now, it.sessionTag)
                            }.map { it.frame.envelope.id }
                    marks.add(held.filter { hold.owesPush(it) })
                    val (started, other) = held.partition { startPassIds.remove(it) }
                    marks.addRestarted(started)
                    marks.removeRestarted(other)
                    marks.remove((ids - held.toSet()).filter { startPassIds.remove(it) })
                    held
                }
            }.getOrElse { e ->
                log("re-seal marks write failed: ${e.javaClass.simpleName}")
                ids.filter(hold::holds)
            }
        flush()
        return held
    }

    /** The ids marked for a re-seal at start, for the tests and the debug bridge. */
    suspend fun marked(): Set<String> = runCatchingUnlessCancelled { marks.load() }.getOrDefault(emptySet())

    /** Whether this is the process's first start pass: true once, for the caller that then runs [takeStart]. */
    fun claimStartPass(): Boolean = startPassTaken.compareAndSet(false, true)

    /**
     * The start pass's ids: the marked ids this process does not hold and no earlier start has re-sealed. They are recorded
     * as re-sealed at start only once [hold] holds their re-seal, so a pass cut short records nothing; a mark an earlier
     * start already re-sealed is cleared instead.
     */
    suspend fun takeStart(): Set<String> =
        runCatchingUnlessCancelled {
            lock.withLock {
                val marked = marks.load()
                val done = marks.restarted()
                marks.remove(marked.filter { it in done })
                marks.removeRestarted(done - marked)
                val due = marked.filterTo(LinkedHashSet()) { it !in done && !hold.holds(it) }
                startPassIds += due
                due
            }
        }.getOrElse {
            log("re-seal marks unreadable: ${it.javaClass.simpleName}")
            emptySet()
        }

    /** Unmarks [ids]; they leave the start pass too. */
    suspend fun unmark(ids: Collection<String>) {
        if (ids.isEmpty()) return
        startPassIds.removeAll(ids.toSet())
        runCatchingUnlessCancelled { lock.withLock { marks.remove(ids) } }
            .onFailure { log("re-seal marks write failed: ${it.javaClass.simpleName}") }
    }

    /** Ends the start pass: every id it handed out that [hold] never held leaves it and loses its mark. */
    suspend fun endStartPass() {
        runCatchingUnlessCancelled {
            lock.withLock {
                val left = startPassIds.toList()
                startPassIds.removeAll(left.toSet())
                marks.remove(left)
            }
        }.onFailure { log("re-seal marks write failed: ${it.javaClass.simpleName}") }
    }

    /** [at] took [frame], our held re-seal to [peerId]: once the places that took it cover [owed], its mark is owed no more. */
    fun pushed(
        peerId: String,
        frame: CarriedFrame,
        at: ResealHold.MarkPlace,
        owed: Set<ResealHold.MarkPlace>,
    ) {
        if (hold.markPushed(peerId, frame, at, owed)) synchronized(fullyPushed) { fullyPushed += frame.envelope.id }
    }

    /**
     * Unmarks the ids no longer owed a restart re-seal: taken at every place they are owed at, or gone from the hold. One
     * that a newer re-seal holds again, unpushed, stays marked. With [owedOf] (a held peer's places now), an entry whose
     * remaining places were parked or spent since its last push is settled first ([ResealHold.resettle]). One write, after
     * a round or a hand-off.
     */
    suspend fun flush(owedOf: ((String) -> Set<ResealHold.MarkPlace>)? = null) {
        if (owedOf != null) {
            val settled = hold.peers().flatMap { hold.resettle(it, owedOf(it)) }
            synchronized(fullyPushed) { fullyPushed += settled }
        }
        runCatchingUnlessCancelled {
            lock.withLock {
                val candidates = synchronized(fullyPushed) { fullyPushed.toList().also { fullyPushed.clear() } } + hold.drainDropped()
                marks.remove(candidates.distinct().filterNot { hold.owesPush(it) })
            }
        }.onFailure { log("re-seal marks write failed: ${it.javaClass.simpleName}") }
    }
}

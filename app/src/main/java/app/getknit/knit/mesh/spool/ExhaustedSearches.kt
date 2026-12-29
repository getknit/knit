package app.getknit.knit.mesh.spool

import app.getknit.knit.mesh.crypto.scope.SpoolPow
import java.util.concurrent.ConcurrentHashMap

/**
 * The stamp searches that ran their whole budget and found nothing, per (scope, UTC day): the fewest bits at which one
 * came up empty. A search depends only on (scope, day, bits), never on the relay asking, so one set serves every relay's
 * worker: an ask at those bits or more for that (scope, day) is answered "none" without mining, and one at fewer bits mines.
 * A search a worker stopped is not a failure and is never recorded. In memory only: a restart may search once more. An entry
 * goes once its day's stamp could no longer be reused ([SpoolPow.reusable]).
 */
internal class ExhaustedSearches {
    private data class Key(
        val scopeHex: String,
        val day: Long,
    )

    private val fewest = ConcurrentHashMap<Key, Int>()

    /** Whether a search for [scopeHex] on [day] at [bits] would only repeat one that came up empty. */
    fun exhausted(
        scopeHex: String,
        day: Long,
        bits: Int,
    ): Boolean = fewest[Key(scopeHex, day)]?.let { bits >= it } == true

    /** A full search for [scopeHex] on [day] at [bits] came up empty; entries whose day has passed go, as of [now]. */
    fun record(
        scopeHex: String,
        day: Long,
        bits: Int,
        now: Long,
    ) {
        fewest.merge(Key(scopeHex, day), bits, ::minOf)
        fewest.keys.removeIf { !SpoolPow.reusable(it.day, now) }
    }

    /** How many (scope, day) pairs are held. */
    fun size(): Int = fewest.size
}

/**
 * The stamps found, per (scope, UTC day): a counter and the leading-zero bits its hash actually meets, which may be
 * more than were asked. A search is deterministic, so an ask at those bits or fewer for that (scope, day) is answered
 * with the same counter, on any relay, without mining; one at more bits searches. In memory only, and an entry goes
 * once its day's stamp could no longer be reused ([SpoolPow.reusable]).
 */
internal class FoundStamps {
    private data class Key(
        val scopeHex: String,
        val day: Long,
    )

    private class Found(
        val n: Long,
        val meets: Int,
    )

    private val found = ConcurrentHashMap<Key, Found>()

    /** The counter found for [scopeHex] on [day] whose hash meets [bits], or null when none is held. */
    fun answer(
        scopeHex: String,
        day: Long,
        bits: Int,
    ): Long? = found[Key(scopeHex, day)]?.takeIf { it.meets >= bits }?.n

    /** [n] was found for [scopeHex] on [day], its hash meeting [meets] bits; the one meeting more is kept, as of [now]. */
    fun record(
        scopeHex: String,
        day: Long,
        n: Long,
        meets: Int,
        now: Long,
    ) {
        found.merge(Key(scopeHex, day), Found(n, meets)) { old, new -> if (new.meets > old.meets) new else old }
        found.keys.removeIf { !SpoolPow.reusable(it.day, now) }
    }

    /** How many (scope, day) pairs are held. */
    fun size(): Int = found.size
}

/**
 * Stamp searches for every relay's worker: a counter already found for that (scope, day) whose hash meets the bits
 * asked is answered from [found]; otherwise [miner] runs one, unless [exhausted] says a full search for that (scope, day) at
 * those bits or fewer came up empty. What is found, and a search that comes up empty, are remembered; one stopped is not.
 */
class StampSearches internal constructor(
    internal val miner: StampMiner,
    private val exhausted: ExhaustedSearches = ExhaustedSearches(),
    private val found: FoundStamps = FoundStamps(),
) {
    /** The counter for [scope]'s stamp on [day] at [bits], or null when none was found, the search stopped, or none would be. */
    internal fun search(
        scope: Scope,
        day: Long,
        bits: Int,
        now: Long,
        alive: () -> Boolean,
        log: (String) -> Unit,
    ): Long? {
        found.answer(scope.idHex, day, bits)?.let { return it }
        if (exhausted.exhausted(scope.idHex, day, bits)) return null
        val started = System.nanoTime()
        val mined = miner(scope.id, day, bits, alive)
        val tookMs = (System.nanoTime() - started) / NS_PER_MS
        val outcome =
            when (mined) {
                Mined.Exhausted -> ", none found"
                Mined.Stopped -> ", stopped"
                is Mined.Found -> ""
            }
        log("mined a $bits-bit stamp in $tookMs ms$outcome")
        if (mined == Mined.Exhausted) exhausted.record(scope.idHex, day, bits, now)
        if (mined is Mined.Found) {
            val meets = SpoolPow.leadingZeroBits(SpoolPow.digest(scope.id, day, mined.n))
            found.record(scope.idHex, day, mined.n, meets, now)
        }
        return (mined as? Mined.Found)?.n
    }

    private companion object {
        const val NS_PER_MS = 1_000_000L
    }
}

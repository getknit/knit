package app.getknit.knit.mesh.crypto.ratchet

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * [RatchetSoakTest]'s session-set mode (knit-pair order `session-set`, stage 4, item 4): the same seeded delivery
 * pathology, run on the real engine through [RatchetSessions] over real Room, two phones that both run the set. A class of
 * its own because Room needs Robolectric, which the classical soak doesn't. Each run ([SetSoakRun]) adds and confirms
 * sessions, races on half the seeds, declares on demand (crossing on half), hears losses, re-seals (revision 167's armed
 * runs among them), sleeps two days, and on half the seeds wipes one phone in one of Android's three ways: a lost
 * database key and a restore of a backup older than the contact (unmarked, where 167 does its work), and a restore that
 * knew the peer (marked).
 *
 * The contract's properties ("Stage 1: the model"), on the real engine:
 *  1. a copy sealed under a session its recipient held at the seal and has held since, with no wipe, opens on its first
 *     offer; one past an epoch lost in a wipe is property 5's (revision 5), one past an epoch retention took fails, apart;
 *  2. once the pair has talked after the last loss, each side's send session is held by the other;
 *  3. both choose the same one;
 *  4. neither holds more than the cap, nor one session twice, nor adds a session again that it dropped since its wipe;
 *  5. every DM a copy of which reached its recipient in the set opens there, the lost-outbox edge counted apart, and
 *     every DM a phone owed the wiped one, unacknowledged at the wipe or at its first re-seal run after it, reaches it.
 * Also: every copy opens at most once, to exactly the DM that was sealed.
 *
 * Two paths it doesn't reach, and counts at 0 in its report: revision 168's declaration ahead of a re-send, which revision
 * 175 removes; and rule 4's replay of custody's refused frames on an added session, which the mesh-lab scenarios cover.
 *
 * Every key comes from [SeededRandomness], so a seed replays exactly, session ids included (revision 172). Seeds:
 * [DEFAULT_SEEDS] by default, as iOS's soak runs 12; `KNIT_SOAK_SET_SEEDS` (a count) and `KNIT_SOAK_SET_FIRST_SEED`,
 * or `KNIT_SOAK_SET_ONLY` (a comma list), for the long run, through `heavy.sh` and `--rerun` like `SessionSetModelTest`'s
 * `KNIT_SET_SEEDS`; `KNIT_SOAK_SET_REPEAT` runs each seed more than once ([repeats]). Each run writes its report, and a
 * trace per failing seed, under `build/ratchet-set-soak/`.
 */
@RunWith(AndroidJUnit4::class)
class RatchetSoakSetTest {
    /** The seeds' summed tally, their failures, the seeds that failed, and each seed's event digest. */
    private class Sweep {
        val totals = SetSoakRun.Tally()
        val failures = mutableListOf<String>()
        val failedSeeds = mutableListOf<Int>()
        val digests = HashMap<Int, String>()
    }

    @Test
    fun theSessionSetHoldsItsPropertiesUnderLossReServesDeclarationsWipesAndAGap() {
        val seeds = seeds()
        val sweep = Sweep()
        val out = File("build/ratchet-set-soak").apply { mkdirs() }
        val started = System.currentTimeMillis()
        warmTheJdkGenerator()
        val restore = SeededRandomness.install()
        try {
            assertTrue("the seeded randomness doesn't reach the keys", seedingReachesTheKeys())
            for (seed in seeds.flatMap { seed -> List(repeats()) { seed } }) {
                onItsOwnThread { runBlocking { runSeed(seed, sweep, out, this) } }
            }
        } finally {
            // A draw off the seeds' threads since the last check (a close, a collector's end) would be one no seed reaches.
            val late = SeededRandomness.foreignDraws
            if (late > 0) sweep.failures += "after the seeds: $late draw(s) off a seed's thread"
            restore()
        }
        val report = report(seeds, sweep, System.currentTimeMillis() - started)
        File(out, "report-${seeds.first()}-${seeds.size}x${repeats()}.txt").writeText(report)
        println(report.lines().take(3).joinToString("\n"))
        val failed = sweep.failedSeeds
        val first = sweep.failures.take(5).joinToString("\n")
        assertTrue("${failed.size} of ${seeds.size} seeds failed: $failed\n$first", sweep.failures.isEmpty())
        val totals = sweep.totals
        if (seeds.size >= DEFAULT_SEEDS) {
            // Each kind of change the oracle judges happened somewhere, or the harness tested nothing of it.
            assertTrue("$totals", totals.adds > 2 * seeds.size && totals.confirms > 0 && totals.drops > 0)
            assertTrue("$totals", totals.declarations > 0 && totals.lossesHeard > 0 && totals.reseals > 0 && totals.armed > 0)
            assertTrue("a re-sealed copy opened, and a phone wiped: $totals", totals.resealedOpened > 0 && totals.wipes > 0)
        }
    }

    /**
     * Makes the JDK build its own default generators before [SeededRandomness.install] (unit-test review): the one
     * `JCAUtil.getDefSecureRandom` latches for a cipher initialised without a random, and `UUID.randomUUID`'s. Built while
     * the seeded provider was first, either would hold the seeded stream for the rest of the fork.
     */
    private fun warmTheJdkGenerator() {
        Cipher.getInstance("AES/GCM/NoPadding").init(Cipher.ENCRYPT_MODE, SecretKeySpec(ByteArray(16), "AES"))
        UUID.randomUUID()
    }

    /**
     * Runs [block] on a thread of its own, started after [SeededRandomness.install], and waits: Tink builds that thread's
     * generator on its first draw, from the seeded provider ([SeededRandomness]). What it throws is rethrown here.
     */
    private fun onItsOwnThread(block: () -> Unit) {
        var thrown: Throwable? = null
        thread(name = "set-soak") { runCatching(block).onFailure { thrown = it } }.join()
        thrown?.let { throw it }
    }

    /** One seeded run into [sweep]; a failing one leaves its trace in [out]. */
    private suspend fun runSeed(
        seed: Int,
        sweep: Sweep,
        out: File,
        scope: CoroutineScope,
    ) {
        SeededRandomness.reseed(seed)
        val run = SetSoakRun(seed, scope)
        try {
            run.run()
            run.settle()
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception, // a throw is the seed's failure, reported with the rest
        ) {
            run.failures += "seed $seed: threw ${e.javaClass.simpleName}: ${e.message}"
        } finally {
            run.close()
        }
        // Every key came off the seed's own thread: a draw elsewhere would come from a generator no seed reaches.
        if (SeededRandomness.foreignDraws > 0) run.failures += "seed $seed: ${SeededRandomness.foreignDraws} draw(s) off the seed's thread"
        // Revision 172: a seed replays exactly, its session ids included.
        val digest = run.events.joinToString("\n").sha256()
        val first = sweep.digests.putIfAbsent(seed, digest)
        if (first != null && first != digest) run.failures += "seed $seed: a repeat didn't replay"
        sweep.totals.add(run.tally)
        // `KNIT_SOAK_SET_TRACE_ALL=1` keeps a passing seed's trace too, to read what a seed reached.
        if (run.failures.isEmpty() &&
            System.getenv("KNIT_SOAK_SET_TRACE_ALL") == "1"
        ) {
            File(out, "trace-$seed-pass.txt").writeText(run.events.joinToString("\n"))
        }
        if (run.failures.isEmpty()) return
        sweep.failedSeeds += seed
        sweep.failures += run.failures
        val trace = File(out, "trace-$seed-${sweep.failedSeeds.count { it == seed }}.txt")
        trace.writeText((run.failures + "" + run.events).joinToString("\n"))
    }

    /** The run's report: its seeds and time, the failed seeds, the totals, each failure class with its seeds, every failure. */
    private fun report(
        seeds: List<Int>,
        sweep: Sweep,
        ms: Long,
    ): String =
        buildString {
            appendLine("seeds ${seeds.first()}..${seeds.last()} (${seeds.size}), $ms ms")
            appendLine("failed seeds (${sweep.failedSeeds.size}): ${sweep.failedSeeds}")
            appendLine("totals: ${sweep.totals}")
            // Each failure's class, the text before its first colon after the step, with the seeds that show it.
            sweep.failures.groupBy(::classOf).forEach { (label, lines) ->
                val seedsOf = lines.map { it.removePrefix("seed ").substringBefore(" ") }.distinct()
                appendLine("class \"$label\": ${lines.size} in seeds $seedsOf")
            }
            sweep.failures.forEach { appendLine(it) }
        }

    private fun classOf(failure: String): String =
        failure
            .substringAfter(": ")
            .substringBefore(": ")
            .substringBefore(" m")
            .substringBefore(" d")

    /**
     * Two draws from one seed, each on a fresh thread, give the same X25519 key (Tink's) and the same ML-KEM seed (the
     * JCA's), with no draw off the thread.
     */
    private fun seedingReachesTheKeys(): Boolean {
        fun draw(): List<Byte> {
            var drawn = emptyList<Byte>()
            onItsOwnThread {
                SeededRandomness.reseed(0)
                drawn = RatchetCrypto.generateKeyPair().pub.toList() + PqCrypto.mlKemNewSeed().toList()
                check(SeededRandomness.foreignDraws == 0)
            }
            return drawn
        }
        return draw() == draw()
    }

    private fun String.sha256(): String = MessageDigest.getInstance("SHA-256").digest(toByteArray()).joinToString("") { "%02x".format(it) }

    private fun seeds(): List<Int> {
        System.getenv("KNIT_SOAK_SET_ONLY")?.takeIf { it.isNotBlank() }?.let { only ->
            return only.split(',').map { it.trim().toInt() }
        }
        val count = System.getenv("KNIT_SOAK_SET_SEEDS")?.toInt() ?: DEFAULT_SEEDS
        val first = System.getenv("KNIT_SOAK_SET_FIRST_SEED")?.toInt() ?: 1
        return (first until first + count).toList()
    }

    /**
     * Each seed's runs: `KNIT_SOAK_SET_REPEAT` runs each seed that many times, and every repeat must replay the first
     * exactly ([SeededRandomness] seeds every key, so every session id, revision 172).
     */
    private fun repeats(): Int = System.getenv("KNIT_SOAK_SET_REPEAT")?.toInt() ?: 1

    private companion object {
        const val DEFAULT_SEEDS = 12
    }
}

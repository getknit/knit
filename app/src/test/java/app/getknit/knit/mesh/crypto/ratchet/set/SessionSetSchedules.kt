package app.getknit.knit.mesh.crypto.ratchet.set

import kotlin.math.ceil
import kotlin.random.Random

/** The seeded scheduler and the shrinker of stage 1's model. */
internal object SessionSetSchedules {
    /** A seed's world: how it starts, which paths it has, whether the peer is kept, all drawn from the seed. */
    fun configFor(
        seed: Long,
        policy: SessionSetPolicy,
        actions: Int,
    ): ModelConfig {
        val r = Random(seed xor CONFIG_SALT)
        val start =
            when (r.nextInt(100)) {
                in 0..34 -> StartKind.FRESH
                in 35..59 -> StartKind.CARDS
                in 60..84 -> StartKind.MIGRATED
                else -> StartKind.MIXED
            }
        val paths = r.nextInt(4)
        return ModelConfig(
            start = start,
            radio = paths != 0,
            relay = paths != 1,
            keepSet = r.nextInt(5) != 0,
            policy = policy,
            actions = actions,
            // Revision 70: prekeys rotate at the port's period, and the scheduler's own rotations stand down.
            prekeyPeriodMs = SessionSetWorld.PREKEY_PERIOD_MS,
        )
    }

    @Suppress("CyclomaticComplexMethod") // one weighted draw over every action kind
    fun generate(
        seed: Long,
        cfg: ModelConfig,
    ): List<Act> {
        val r = Random(seed)
        return List(cfg.actions) {
            val sub = r.nextLong()
            val side = r.nextInt(2)
            when (r.nextInt(100)) {
                in 0..21 -> Act.Write(side, sub)
                in 22..45 -> Act.Elapse(elapse(r), sub)
                in 46..53 -> Act.Early(r.nextInt(64), sub)
                in 54..69 -> if (cfg.relay) Act.Pull(side, sub) else Act.Elapse(elapse(r), sub)
                in 70..72 -> if (cfg.wipes && r.nextDouble() < cfg.wipeRate) Act.Wipe(side, wipeKind(r), sub) else Act.Write(side, sub)
                in 73..75 -> if (cfg.clockSteps) Act.Skew(side, skew(r), sub) else Act.Write(side, sub)
                in 76..78 -> if (cfg.rotations) Act.Rotate(side, sub) else Act.Write(side, sub)
                in 79..82 -> Act.Pin(side, sub)
                in 83..84 -> Act.Reset(side, sub)
                else -> Act.Write(side, sub)
            }
        }
    }

    private fun elapse(r: Random): Long =
        when (r.nextInt(100)) {
            in 0..49 -> r.nextLong(Ms.SEC, 10 * Ms.MIN)
            in 50..79 -> r.nextLong(10 * Ms.MIN, 6 * Ms.HOUR)
            in 80..94 -> r.nextLong(6 * Ms.HOUR, 30 * Ms.HOUR)
            else -> r.nextLong(48 * Ms.HOUR, 80 * Ms.HOUR)
        }

    private fun skew(r: Random): Long {
        val size =
            when (r.nextInt(3)) {
                0 -> r.nextLong(Ms.MIN, Ms.HOUR)
                1 -> r.nextLong(Ms.HOUR, Ms.DAY)
                else -> r.nextLong(Ms.DAY, 3 * Ms.DAY)
            }
        return if (r.nextBoolean()) size else -size
    }

    private fun wipeKind(r: Random): WipeKind =
        when (r.nextInt(10)) {
            in 0..3 -> WipeKind.RESTORE
            in 4..6 -> WipeKind.REINSTALL
            else -> WipeKind.RESTART
        }

    /** ddmin over the actions: the shortest list that still fails [property] (each action keeps its own seed). */
    fun shrink(
        seed: Long,
        cfg: ModelConfig,
        actions: List<Act>,
        property: String,
    ): List<Act> {
        fun fails(list: List<Act>) = SessionSetWorld(seed, cfg).run(list).failures.any { it.property == property }
        var cur = actions
        var n = 2
        while (cur.size >= 2) {
            val chunk = ceil(cur.size / n.toDouble()).toInt()
            var reduced = false
            for (i in 0 until n) {
                val candidate = cur.take(i * chunk) + cur.drop((i + 1) * chunk)
                if (candidate.size < cur.size && fails(candidate)) {
                    cur = candidate
                    n = maxOf(n - 1, 2)
                    reduced = true
                    break
                }
            }
            if (!reduced) {
                if (n >= cur.size) break
                n = minOf(cur.size, n * 2)
            }
        }
        return cur
    }

    @Suppress("CyclomaticComplexMethod") // one line per action kind
    fun describe(actions: List<Act>): String =
        actions.joinToString("\n") { act ->
            val who = { side: Int -> "ab"[side].toString() }
            when (act) {
                is Act.Write -> "write ${who(act.side)}"
                is Act.Elapse -> "elapse ${fmt(act.ms)}"
                is Act.Early -> "early #${act.k}"
                is Act.Pull -> "pull ${who(act.side)}"
                is Act.Wipe -> "wipe ${who(act.side)} ${act.kind}"
                is Act.Skew -> "skew ${who(act.side)} ${if (act.ms >= 0) "+" else "-"}${fmt(kotlin.math.abs(act.ms))}"
                is Act.Rotate -> "rotate ${who(act.side)}"
                is Act.Pin -> "pin ${who(act.side)}"
                is Act.Reset -> "reset ${who(act.side)}"
                is Act.Fetch -> "fetch ${who(act.side)} ← ${who(act.from)} ${act.sel}#${act.nth}${if (act.relay) " relay" else ""}"
                is Act.Check -> "check ${act.label}"
                is Act.FlushRecent -> "flush recent to ${who(act.side)}"
            } + "  [sub ${act.sub}]"
        }

    private fun fmt(ms: Long): String =
        when {
            ms >= Ms.HOUR -> "%.1fh".format(ms / Ms.HOUR.toDouble())
            ms >= Ms.MIN -> "%.1fm".format(ms / Ms.MIN.toDouble())
            else -> "${ms / Ms.SEC}s"
        }

    private const val CONFIG_SALT = 0x5e55_1015_e7L
}

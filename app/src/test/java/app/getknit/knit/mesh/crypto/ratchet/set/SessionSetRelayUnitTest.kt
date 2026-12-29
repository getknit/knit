package app.getknit.knit.mesh.crypto.ratchet.set

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The relay unit's intersection (session-set contract §11, revision 104), over iOS's sixteen hand sequences
 * (`SessionSetRelayUnitTests+Hand.swift`) and one more, [ABANDONED_START]: after every event and every delivery, the two
 * phones' units share a session whenever the two phones still hold one in common. A step with nothing held in common is
 * counted apart, as unreachable.
 *
 * The sequences run in [SessionSetNamedSchedules]' scripted mode: no radio, no relay, no settling. Each delivery is one
 * [Act.Fetch], frames go oldest first, and a lost frame is one never fetched. The check is a moment's: whether the units
 * meet, not whether a frame crosses. Each sequence runs once, and every rule in [RelayUnits.ALL] is read at each check.
 */
class SessionSetRelayUnitTest {
    @Test
    fun `main's rule comes apart only on the pinned sequences`() = assertPinned("revision 118", MAIN_PINNED)

    @Test
    fun `revision 104's units meet on every hand sequence but the open cases`() = assertPinned("revision 104", OPEN_CASES)

    /** [rule]'s disjoint steps on each sequence are [pinned]'s, 0 where it names none. Report-only counts, pinned. */
    private fun assertPinned(
        rule: String,
        pinned: Map<String, Int>,
    ) {
        for ((name, script) in SEQUENCES) {
            val tally = script.tally(rule)
            assertTrue("$name: no check ran", tally.checks > 0)
            assertEquals("$rule, $name: $tally", pinned[name] ?: 0, tally.disjoint)
        }
    }

    @Test
    fun `the single-slot control comes apart, so the check can fail`() {
        val control = RelayUnits.ALL.last().first
        val disjoint = SEQUENCES.sumOf { (_, script) -> script.tally(control).disjoint }
        assertTrue("the control's units never came apart: the check proves nothing", disjoint > 0)
        // A reading with both units non-empty and apart: the check compares the two phones, not one phone with itself.
        val twoSided = SEQUENCES.sumOf { (_, script) -> script.tally(control).disjointTwoSided }
        assertTrue("no disjoint reading had a unit on each side", twoSided > 0)
    }

    @Test
    fun `every sequence runs as scripted`() {
        for ((name, script) in SEQUENCES) {
            assertTrue("$name: ${script.world.failures}", script.world.failures.isEmpty())
        }
        println(report())
    }

    /** One rule's reading over one sequence. */
    class Tally {
        var checks = 0
        var disjoint = 0
        var unreachable = 0

        /** Disjoint readings with a non-empty unit on each phone. */
        var disjointTwoSided = 0
        var first: String? = null

        override fun toString(): String = "$disjoint/$checks disjoint, $unreachable unreachable${first?.let { " (first: $it)" }.orEmpty()}"
    }

    /**
     * One hand sequence's world, driven one action at a time ([SessionSetWorld.perform]). [probe] reads every rule's units
     * now; [run] performs an event, probes, then delivers what is in flight one frame at a time, probing after each.
     */
    private class Script(
        cfg: ModelConfig,
    ) {
        val world = SessionSetWorld(seed = 1, cfg = cfg).apply { begin() }
        private val tallies = RelayUnits.ALL.associate { it.first to Tally() }
        private val done = HashSet<Int>()
        private var index = 0
        private var sub = 1L

        fun tally(rule: String): Tally = tallies.getValue(rule)

        fun perform(act: Act) = world.perform(index++, act)

        fun write(side: Int) = perform(Act.Write(side, sub++))

        fun pin(side: Int) = perform(Act.Pin(side, sub++))

        fun declare(side: Int) = perform(Act.Reset(side, sub++))

        fun hour() = perform(Act.Elapse(Ms.HOUR, sub++))

        /** Frames sealed and neither fetched nor lost, oldest first; one past every re-serve window is gone. */
        fun inFlight(from: Int? = null): List<Frame> =
            (world.sealed(0) + world.sealed(1))
                .filter { it.fid !in done && (from == null || it.from == from) && world.t - it.sealedAt <= SessionSetWorld.SPOOL_TTL_MS }
                .sortedBy { it.fid }

        fun lose(f: Frame) {
            done += f.fid
        }

        fun deliver(f: Frame) {
            done += f.fid
            val nth = world.sealed(f.from).indexOf(f)
            perform(Act.Fetch(f.to, f.from, Sel.ANY, nth, relay = false, sub = sub++))
        }

        /** Delivers everything in flight with no probe: a sequence's setup. */
        fun flush() {
            var count = 0
            while (count++ < MAX_DELIVERIES) deliver(inFlight().firstOrNull() ?: return)
        }

        fun probe(label: String) {
            val moment = RelayUnits.Moment(world)
            for ((name, rule) in RelayUnits.ALL) {
                val verdict = moment.verdict(rule) ?: continue
                val tally = tallies.getValue(name)
                tally.checks++
                when (verdict) {
                    RelayUnits.Verdict.MEET -> {}

                    RelayUnits.Verdict.UNREACHABLE -> {
                        tally.unreachable++
                    }

                    RelayUnits.Verdict.DISJOINT -> {
                        tally.disjoint++
                        if (moment.unit(0, rule).isNotEmpty() && moment.unit(1, rule).isNotEmpty()) tally.disjointTwoSided++
                        if (tally.first == null) {
                            tally.first =
                                "$label: A ${RelayUnits.show(RelayUnits.unit(world, 0, rule))} B " +
                                "${RelayUnits.show(RelayUnits.unit(world, 1, rule))}, A holds " +
                                "${RelayUnits.show(RelayUnits.held(world, 0))}, B holds ${RelayUnits.show(RelayUnits.held(world, 1))}"
                        }
                    }
                }
            }
        }

        fun stepwise(label: String) {
            var count = 0
            while (count < MAX_DELIVERIES) {
                deliver(inFlight().firstOrNull() ?: return)
                count++
                probe("$label d$count")
            }
        }

        fun run(
            label: String,
            vararg events: () -> Unit,
        ) {
            for (event in events) {
                event()
                probe(label)
                stepwise(label)
            }
        }

        fun dmEachWay(rounds: Int = 2) = repeat(rounds) { run("dm each way", { write(A) }, { write(B) }) }

        fun quiet(hours: Int) = repeat(hours) { run("quiet", ::hour) }

        /** Lose everything [from] has in flight, an hour passes, then probe: an hour of [from]'s answers lost. */
        fun lostHour(from: Int) {
            inFlight(from).forEach(::lose)
            hour()
            probe("quiet")
        }
    }

    private companion object {
        const val A = 0
        const val B = 1
        const val MAX_DELIVERIES = 4000
        const val LOST_HOURS = 49

        /**
         * Crypto's v7 case: the anchor question still open between the ports, pinned at its count rather than asserted 0.
         * Its one step is B's declaration: B's unit is {S, D_B} while A's is {P_A}, though both still hold P_A.
         */
        const val ANCHOR_CASE = "crypto's v7 case"

        /**
         * An own start that was never answered, then a declaration: the declaration turns the start receive-only, so
         * `ownStart` no longer excludes it and it anchors this phone's unit, though the peer never held it. Whether §11
         * excludes it is open with the supervisor; pinned at its count.
         */
        const val ABANDONED_START = "an unanswered own start lost, the peer's start answered, then a declaration"

        /** The sequences still open between the ports, pinned at revision 104's disjoint steps. */
        val OPEN_CASES = mapOf(ANCHOR_CASE to 1, ABANDONED_START to 1)

        /**
         * Main's rule, revisions 116 to 118, pinned at its disjoint steps: one on each crossing, three on each declaration
         * whose answers are lost 49 h, and one on crypto's v7 case. Report-only, as measured.
         */
        val MAIN_PINNED =
            mapOf(
                "crossing, A's ids smaller=true" to 1,
                "crossing, A's ids smaller=false" to 1,
                "declaration by A, answer lost $LOST_HOURS h" to 3,
                "declaration by B, answer lost $LOST_HOURS h" to 3,
                ANCHOR_CASE to 1,
            )

        private val scripted =
            ModelConfig(radio = false, relay = false, wipes = false, clockSteps = false, rotations = false, autoPins = false)

        /** A classical pair outside the set: each wrote once, and the other opened it. */
        fun classical(idOrder: IdOrder? = null): Script =
            Script(scripted.copy(start = StartKind.CARDS, idOrder = idOrder)).apply {
                write(A)
                flush()
                write(B)
                flush()
            }

        /** A pair in the set holding one confirmed session, which A started and B answered. */
        fun established(): Script =
            Script(scripted.copy(start = StartKind.FRESH)).apply {
                write(A)
                flush()
                write(B)
                flush()
            }

        /** A non-crossing start from a classical pair by A or B, then [quietHours] of silence. */
        fun start(
            byA: Boolean,
            quietHours: Int,
        ): Script =
            classical().apply {
                val upgrader = if (byA) A else B
                run("start", { pin(A) }, { pin(B) }, { write(upgrader) })
                run("answer", { write(1 - upgrader) })
                dmEachWay()
                quiet(quietHours)
                dmEachWay()
            }

        /** Crossing starts: both write before either delivery lands, A's ids the smaller or the larger. */
        fun crossing(aSmaller: Boolean): Script =
            classical(if (aSmaller) IdOrder.A_SMALLER else IdOrder.B_SMALLER).apply {
                pin(A)
                pin(B)
                write(A)
                probe("write A")
                write(B)
                probe("write B")
                stepwise("crossing")
                dmEachWay()
                quiet(LOST_HOURS)
                dmEachWay()
            }

        /** A declaration, answered at once or with its answers lost for 49 h. */
        fun declaration(
            by: Int,
            answerLost: Boolean,
        ): Script =
            established().apply {
                run("declare", { declare(by) })
                if (answerLost) {
                    repeat(LOST_HOURS) { lostHour(1 - by) }
                } else {
                    run("answer", { write(1 - by) })
                    dmEachWay()
                    quiet(LOST_HOURS)
                }
                dmEachWay()
            }

        /** A §10 migration with a previous root: a classical reset before entry. */
        fun migration(): Script =
            classical().apply {
                run("classical reset", { declare(A) })
                run("answer", { write(B) })
                run("enter", { pin(A) }, { pin(B) })
                dmEachWay()
                quiet(LOST_HOURS)
                dmEachWay()
            }

        /** A confirmed start, then [absenceHours] of silence, or, with [writerHours], A writing hourly while B stays quiet. */
        fun afterConfirm(
            absenceHours: Int,
            writerHours: Int,
        ): Script =
            classical().apply {
                run("start", { pin(A) }, { pin(B) }, { write(A) }, { write(B) })
                quiet(absenceHours)
                repeat(writerHours) { run("writer", ::hour, { write(A) }) }
                dmEachWay()
            }

        /** A's start with B's answers lost for 49 h, B silent or having written once: A drops the old session first. */
        fun asymmetricDrop(silent: Boolean): Script =
            classical().apply {
                pin(A)
                pin(B)
                run("start", { write(A) })
                if (!silent) {
                    write(B)
                    probe("write B")
                }
                repeat(LOST_HOURS) { lostHour(B) }
                dmEachWay()
            }

        /**
         * Crypto's v7 case: A moves to a new session and drops the old one S at 48 h; a late re-served S frame stops B's
         * clock on S, so B keeps it; then B declares, so B's unit holds S and its declaration while A's holds A's session.
         */
        fun anchorCase(): Script =
            classical().apply {
                // A's DM under S whose every copy is lost now, re-served late.
                write(A)
                val late = inFlight(A).last()
                lose(late)
                run("start", { pin(A) }, { pin(B) }, { write(A) })
                run("answer", { write(B) })
                dmEachWay(rounds = 1)
                quiet(40)
                deliver(late)
                probe("late S re-serve")
                quiet(10)
                run("declare", { declare(B) })
                quiet(1)
            }

        /** A in the set loses its own start's every copy, answers B's start, then declares. */
        fun abandonedStart(): Script =
            Script(scripted.copy(start = StartKind.FRESH)).apply {
                write(A)
                probe("write A, lost")
                inFlight(A).forEach(::lose)
                run("B starts", { write(B) })
                dmEachWay()
                run("declare", { declare(A) })
                dmEachWay()
            }

        val SEQUENCES: List<Pair<String, Script>> by lazy {
            buildList {
                for (byA in listOf(true, false)) {
                    for (hours in listOf(0, LOST_HOURS)) {
                        add("non-crossing start by ${if (byA) "A" else "B"}, $hours h quiet" to start(byA, hours))
                    }
                }
                for (aSmaller in listOf(true, false)) add("crossing, A's ids smaller=$aSmaller" to crossing(aSmaller))
                for (by in listOf(A, B)) {
                    val name = "AB"[by]
                    add("declaration by $name, answered" to declaration(by, answerLost = false))
                    add("declaration by $name, answer lost $LOST_HOURS h" to declaration(by, answerLost = true))
                }
                add("§10 migration with a previous root" to migration())
                add("confirm, then a 60 h absence" to afterConfirm(absenceHours = 60, writerHours = 0))
                add("quiet confirmer through $LOST_HOURS h" to afterConfirm(absenceHours = 0, writerHours = LOST_HOURS))
                for (silent in listOf(true, false)) {
                    add("start by A, B's answers lost $LOST_HOURS h (silent=$silent)" to asymmetricDrop(silent))
                }
                add(ANCHOR_CASE to anchorCase())
                add(ABANDONED_START to abandonedStart())
            }
        }

        fun report(): String =
            buildString {
                appendLine("RELAYUNIT hand sequences (disjoint/checks, unreachable)")
                for ((name, script) in SEQUENCES) {
                    appendLine("$name: " + RelayUnits.ALL.joinToString(" | ") { (rule, _) -> "$rule ${script.tally(rule)}" })
                }
            }
    }
}

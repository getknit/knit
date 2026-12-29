package app.getknit.knit.mesh.crypto.ratchet.set

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stage 1's model of the session-set contract (knit-pair `session-set`, ADR 2026-12.p57z): two phones over the pure
 * [SessionSet] core, a seeded scheduler that reorders and drops copies over radio and a relay, wipes either side three
 * ways, steps either clock, rotates prekeys, starts from §7 rows and the mixed window, and the contract's five
 * properties — P1 at every delivery, P4 after every action, P2, P3 and P5 once the pair has settled.
 *
 * The world lives in [SessionSetWorld]; the scheduler and the shrinker in [SessionSetSchedules]; the scripted orders in
 * [SessionSetNamedSchedules]. A failing seed is reported with its shortest reproducing schedule.
 *
 * Sizes come from the environment so the counted run (10,000 seeds of 300 actions, through heavy.sh, `--rerun`) and a
 * CI run share one test: `KNIT_SET_SEEDS` (default 300), `KNIT_SET_ACTIONS` (300), `KNIT_SET_FIRST_SEED` (1). The
 * policy is the core's one behaviour, [SessionSetPolicy]'s defaults: the options rows retired with the core's switches
 * (revision 22). Each run writes its report under `build/session-set-model/`.
 */
class SessionSetModelTest {
    @Test
    fun everyNamedScheduleHoldsEveryProperty() {
        val policy = SessionSetPolicy()
        val logs = StringBuilder()
        val status = StringBuilder()
        val failed =
            SessionSetNamedSchedules.all().withIndex().mapNotNull { (i, s) ->
                val world =
                    SessionSetWorld(
                        seed = s.name.hashCode().toLong(),
                        cfg = s.cfg.copy(policy = policy, ekRows = ekRows()),
                        verbose = true,
                    ).run(s.actions)
                val properties = world.failures.map { it.property }.distinct()
                status.appendLine("  #$i ${if (properties.isEmpty()) "holds" else "FAILS ${properties.joinToString(",")}"}: ${s.name}")
                world.failures.takeIf { it.isNotEmpty() }?.let {
                    logs.appendLine("--- ${s.name}").appendLine(world.log.joinToString("\n"))
                    "${s.name}:\n  " + it.joinToString("\n  ")
                }
            }
        report(
            "named-$OPTIONS_LABEL${if (ekRows()) "-ek" else ""}.txt",
            "status by schedule:\n$status\n" + failed.joinToString("\n\n").ifEmpty { "all named schedules hold" } + "\n\n" + logs,
        )
        assertTrue(failed.joinToString("\n\n"), failed.isEmpty())
    }

    @Test
    fun seededRunsHoldEveryProperty() {
        val policy = SessionSetPolicy()
        val sweep = sweep(policy, firstSeed(), seeds(), actions())
        report("seeded-$OPTIONS_LABEL${if (ekRows()) "-ek" else ""}${worldLabel()}-${firstSeed()}x${seeds()}.txt", sweep.render())
        // The guard holds for the fixed seed set only; a counted run (other sizes or switches) is read against gate 1's table.
        if (!fixedSeedSet()) return
        val off = sweep.offBaseline()
        assertTrue("off the recorded baseline: $off\n\n${sweep.render()}", off.isEmpty())
    }

    /**
     * Whether this run is the fixed seed set the baseline was recorded for: no `KNIT_SET_*` switch set but the shrinker's,
     * which changes only the report. Read from the environment as a whole, so a switch added later can't slip past.
     */
    private fun fixedSeedSet(): Boolean = System.getenv().keys.none { it.startsWith("KNIT_SET_") && it !in REPORT_ONLY_SWITCHES }

    private class Sweep(
        val seeds: Int,
        val actions: Int,
    ) {
        val failingSeeds = LinkedHashMap<Long, List<Failure>>()
        val byProperty = LinkedHashMap<String, Int>()
        val byFamily = sortedMapOf<String, Int>()

        /** Each family's failing seeds, so a class can be traced to its runs. */
        val familySeeds = HashMap<String, MutableList<Long>>()
        val splitLengths = ArrayList<Long>()
        val splitsOpenAtSettle = ArrayList<Long>()
        var splitsHealedInSettle = 0
        val p5Causes = sortedMapOf<String, Int>()
        val p5CausesRelay = sortedMapOf<String, Int>()
        val byPropertyRelay = LinkedHashMap<String, Int>()

        // P5 is counted as written (revision 65): the openable count, its DMs. Revision 68: DMs delivered only thanks to a
        // traveling re-send, in the relay-only reinstall class apart, and the failing seeds in which a carrier refused a copy
        // for its sender's stamp, by property. Revision 70: the §13 clock edge's seeds, P5 DMs and SETTLE seeds, apart.
        var p5Dms = 0
        var p5DmsRelay = 0

        // Revision 159: DMs never opened, delivered or not, by class, and P5's DMs only the restore anchor delivered.
        var neverOpened = 0
        var neverOpenedRelay = 0
        var p5AnchorOnly = 0
        var p5AnchorOnlyRelay = 0
        var onlyByTravelRelay = 0
        val carrierAgedFailing = sortedMapOf<String, Int>()
        var carrierAgedSeeds = 0
        var clockEdgeSeeds = 0
        var clockEdgeRelay = 0
        var neverDeliveredRelay = 0
        var edgeASeeds = 0
        var s2Seeds = 0
        var floorHeldAheadSeeds = 0
        var splitsOpenAtEnd = 0
        val otherSeeds = ArrayList<Long>()
        val stats = ModelStats()
        val shrunk = ArrayList<String>()
        var longestDroppedList = 0

        /** Each property's failing seeds, the relay-only reinstall class's under `relay:` + the property. */
        val seedsByProperty = sortedMapOf<String, java.util.SortedSet<Long>>()

        /** Every class tag a failing seed carried, and the failing seeds that carried none, apart from the relay-only class. */
        val classTags = sortedSetOf<String>()
        var unclassified = 0
        var unclassifiedRelay = 0

        /**
         * Every way the run differs from the recorded baseline, in both directions: each property's failing seeds ([BASELINE_SEEDS],
         * compared as sets, so a fix elsewhere can't hide a new failure at an equal count) and counts ([BASELINE],
         * [BASELINE_RELAY]), the P5 DMs lost ([BASELINE_P5_DMS]), those only the restore anchor delivered
         * ([BASELINE_P5_ANCHOR_ONLY]), the DMs never opened, each P5 cause in either class ([BASELINE_P5_CAUSES],
         * [BASELINE_P5_CAUSES_RELAY]), and the seeds no class explains; a new property, and a class tag never seen before
         * ([KNOWN_CLASSES]). Empty when none did. A figure below its baseline is a finding too, marked for a re-record: a
         * model that moves must be read and recorded, whichever way it moved.
         *
         * The class check is weak on its own: a tag records a condition seen during the run, not the failure's cause, and
         * most failing seeds carry the common ones, so a new cause inside a seed that already fails passes it. The seed
         * lists, the lost-DM counts and the P5 causes are what catch those.
         */
        fun offBaseline(): List<String> = seedFindings() + p5Findings() + classFindings()

        /** One figure against its baseline: a rise, or a fall to re-record. */
        private fun MutableList<String>.figure(
            what: String,
            n: Int,
            base: Int,
        ) {
            if (n > base) add("$what: $n, baseline $base")
            if (n < base) add("$what: $n, below its baseline $base (re-record it)")
        }

        /** [offBaseline]'s per-property counts and seed lists. */
        private fun seedFindings(): List<String> =
            buildList {
                for (key in seedsByProperty.keys + BASELINE_SEEDS.keys) {
                    val seeds = seedsByProperty[key].orEmpty()
                    val base = BASELINE_SEEDS[key].orEmpty()
                    val fresh = seeds - base
                    val gone = base - seeds
                    if (fresh.isNotEmpty()) add("$key: seeds $fresh fail it, none did at the baseline")
                    if (gone.isNotEmpty()) add("$key: seeds $gone no longer fail it (re-record the baseline)")
                }
                for (p in PROPERTIES) {
                    figure("$p failing seeds", byProperty[p] ?: 0, BASELINE[p] ?: 0)
                    figure("$p failing seeds (relay-only reinstall class)", byPropertyRelay[p] ?: 0, BASELINE_RELAY[p] ?: 0)
                }
                (byProperty.keys + byPropertyRelay.keys - PROPERTIES.toSet()).forEach { add("a new property: $it") }
            }

        /** [offBaseline]'s lost DMs and their causes. */
        private fun p5Findings(): List<String> =
            buildList {
                figure("P5 DMs lost", p5Dms, BASELINE_P5_DMS)
                figure("P5 DMs only the restore anchor delivered", p5AnchorOnly, BASELINE_P5_ANCHOR_ONLY)
                figure(
                    "P5 DMs only the restore anchor delivered (relay-only reinstall class)",
                    p5AnchorOnlyRelay,
                    BASELINE_P5_ANCHOR_ONLY_RELAY,
                )
                figure("DMs never opened", neverOpened, BASELINE_NEVER_OPENED)
                figure("DMs never opened (relay-only reinstall class)", neverOpenedRelay, BASELINE_NEVER_OPENED_RELAY)
                for (cause in p5Causes.keys + BASELINE_P5_CAUSES.keys) {
                    figure("P5 cause \"$cause\"", p5Causes[cause] ?: 0, BASELINE_P5_CAUSES[cause] ?: 0)
                }
                for (cause in p5CausesRelay.keys + BASELINE_P5_CAUSES_RELAY.keys) {
                    figure(
                        "P5 cause (relay-only reinstall class) \"$cause\"",
                        p5CausesRelay[cause] ?: 0,
                        BASELINE_P5_CAUSES_RELAY[cause] ?: 0,
                    )
                }
            }

        /** [offBaseline]'s class tags and the seeds no class explains. */
        private fun classFindings(): List<String> =
            buildList {
                (classTags - KNOWN_CLASSES).forEach { add("a new class: $it") }
                figure("unclassified seeds", unclassified, BASELINE_UNCLASSIFIED)
                figure("unclassified relay-only reinstall seeds", unclassifiedRelay, BASELINE_UNCLASSIFIED_RELAY)
            }

        fun render(): String =
            buildString {
                appendProperties()
                appendDeferredReseals()
                appendResealsAndCarriers()
                appendFamiliesAndSplits()
                appendFrameCounts()
                appendUnits()
                failingSeeds.entries.take(MAX_LISTED).forEach { (seed, f) -> appendLine("seed $seed: ${f.first()}") }
                shrunk.forEach { appendLine(it) }
            }

        /** [render]: the failing seeds by property, P5 and the never-delivered DMs, and the edges counted apart. */
        private fun StringBuilder.appendProperties() {
            appendLine("seeds=$seeds actions=$actions failing=${failingSeeds.size}")
            appendLine("by property: $byProperty (relay-only reinstall class: $byPropertyRelay)")
            appendLine(
                "P5 (revision 65, counted as written): openable P5=${byProperty["P5"] ?: 0} (relay-only class " +
                    "${byPropertyRelay["P5"] ?: 0}, DMs $p5Dms) | never delivered beside it (revision 78): DMs " +
                    "${stats.dmsNeverDelivered - neverDeliveredRelay} (relay-only class $neverDeliveredRelay)",
            )
            appendLine(
                "P5 DMs (all $p5Dms): outside the relay-only class ${p5Dms - p5DmsRelay}, in it $p5DmsRelay | of them only the " +
                    "restore anchor delivered, under a session the restorer lost (revision 159, counted, never excused): " +
                    "$p5AnchorOnly (relay-only class $p5AnchorOnlyRelay) | DMs never opened, delivered or not: $neverOpened " +
                    "(relay-only class $neverOpenedRelay)",
            )
            appendLine(
                "P1, §13's edge A apart (revision 78): frames=${stats.p1EdgeA} in seeds=$edgeASeeds | FSR §7's count giving " +
                    "OweUnreadable (revision 77)=${stats.oweUnreadable}",
            )
            appendLine(
                "§13's S2 apart (revision 84): unflagged inits older than a held heard loss added live=${stats.s2AddedLive} " +
                    "in seeds=$s2Seeds | added receive-only by (e′)=${stats.ePrimeReceiveOnly}",
            )
        }

        /** [render]: the 6 h floor a stamp ahead held, and the deferred re-seals. */
        private fun StringBuilder.appendDeferredReseals() =
            with(stats) {
                fun minutes(ms: Long) = "%.2fmin".format(ms / Ms.MIN.toDouble())
                appendLine(
                    "6 h floor held by a stamp ahead of the clock by 5 min or less (revision 67; one further ahead ends " +
                        "it): $floorHeldAhead events in $floorHeldAheadSeeds seeds | " +
                        "deferred re-seals=$deferredReseals mean hold=${minutes(deferredHoldMs / maxOf(1, deferredReseals))} " +
                        "max=${minutes(maxDeferredHoldMs)}, held over 1 h=$deferredOver1h " +
                        "(mean ${minutes(deferredOver1hMs / maxOf(1, deferredOver1h))}), dropped by a wipe=$deferredLostToWipe, " +
                        "still deferred once settled=$deferredOpenAtEnd",
                )
            }

        /** [render]: the re-seal runs, the carriers and the stamp's counted costs. */
        private fun StringBuilder.appendResealsAndCarriers() =
            with(stats) {
                fun mean(
                    n: Int,
                    of: Int,
                ) = "%.2f".format(n / maxOf(1, of).toDouble())
                appendLine(
                    "re-seal runs (revision 68: batches of $RESEAL_BATCH gated on a ✓✓): runs=$resealRuns (nothing unacked: " +
                        "$resealRunsEmpty) batches=$resealBatches DMs=$reseals | DMs per batch mean=${mean(reseals, resealBatches)} " +
                        "max=$maxResealBatch | batches per run mean=${mean(resealBatches, resealRuns)} (per run with a DM " +
                        "${mean(resealBatches, resealRuns - resealRunsEmpty)}) max=$maxBatchesPerRun | DMs per run " +
                        "mean=${mean(reseals, resealRuns)} max=$maxResealRun | runs ended=$resealRunsEnded " +
                        "replaced=$resealRunsReplaced wiped=$resealRunsWiped " +
                        "open once settled=$resealRunsOpenAtEnd restarted=$resealRunsRestarted, closed with DMs left " +
                        "unsealed=$resealRunsGated | second passes (revision 69: latest copy inside 24 h + 5 min)=" +
                        "$secondPasses DMs=$secondPassDms mean=${mean(secondPassDms, secondPasses)}, ids the filter left out=" +
                        "$secondPassSkipped, pending passes dropped=$secondPassDropped | exact copies re-answered " +
                        "(revision 69)=$exactReanswers, refused as already answered under that session=$exactReanswersRefused",
                )
                appendLine(
                    "carriers (revisions 68 and 70: custody 24 h from sentAt and 5 min ahead at most; the spool's pusher 48 h " +
                        "by its own clock, the spool 48 h from arrival): custody copies refused as past 24 h=$custodyAged, " +
                        "as more than 5 min ahead=$custodyFuture, pushes refused=$spoolRefused (seeds with a refusal=" +
                        "$carrierAgedSeeds, of them " +
                        "failing: $carrierAgedFailing), of them re-seals the DM's original time would have passed=$agedByFreshStamp " +
                        "| first arrivals only the fresh stamp carried: custody=$traveledCustody spool=$traveledSpool | DMs " +
                        "delivered only thanks to traveling re-sends=$dmsOnlyByTravel (relay-only class $onlyByTravelRelay)",
                )
                appendLine(
                    "§13's clock edge (revisions 70 and 74, counted apart): P5 DMs excused=$p5ClockEdge (a fresh stamp's " +
                        "refusal among them=$p5ClockEdgeFresh), SETTLE excused=$settleClockEdge, seeds with either=" +
                        "$clockEdgeSeeds (relay-only class $clockEdgeRelay) | prekey rotations=$prekeyRotations",
                )
                appendLine(
                    "composite, not excused (revision 74): P5 DMs whose radio copies custody refused for the stamp and whose " +
                        "posting was never pulled while live=$p5StampThenNetwork",
                )
                appendLine(
                    "the fresh stamp's cost (revision 70): P5 DMs with a re-seal a carrier refused though the DM's original " +
                        "time would have passed=$p5FreshStamp",
                )
            }

        /** [render]: the failing families, the P5 causes and the splits. */
        private fun StringBuilder.appendFamiliesAndSplits() {
            appendLine("by family:")
            byFamily.forEach { (k, v) -> appendLine("  $v  $k  seeds ${familySeeds[k].orEmpty()}") }
            appendLine("failing seeds by property: $seedsByProperty")
            appendLine("failing seeds with no re-add after a wipe: $otherSeeds")
            appendLine("P5 failures (DMs) by cause, outside the relay-only reinstall class:")
            p5Causes.forEach { (cause, n) -> appendLine("  $n  $cause") }
            appendLine("P5 failures (DMs) by cause, relay-only reinstall class:")
            p5CausesRelay.forEach { (cause, n) -> appendLine("  $n  $cause") }
            val sorted = splitLengths.sorted()

            fun hours(q: Double): String =
                if (sorted.isEmpty()) {
                    "-"
                } else {
                    "%.1fh".format(sorted[((sorted.size - 1) * q).toInt()] / Ms.HOUR.toDouble())
                }
            appendLine(
                "splits (send sessions differ): ended=${sorted.size} median=${hours(0.5)} p90=${hours(0.9)} p99=${hours(0.99)} " +
                    "max=${hours(1.0)} | open when settling began=${splitsOpenAtSettle.size} (healed while settling=" +
                    "$splitsHealedInSettle, still open once settled=$splitsOpenAtEnd)",
            )
        }

        /**
         * [render]: stage 3a's relay unit (§11), report only until the anchor is ruled: per rule, readings at every action,
         * delivery, core step and tick with both phones holding a session; those whose units shared none though the phones
         * held one in common, and those with none in common; each by its stretch's cause ([RelayUnitObserver]).
         */
        private fun StringBuilder.appendUnits() =
            stats.units.forEach { (rule, u) ->
                appendLine(
                    "relay unit $rule (report only): checks=${u.checks} disjoint=${u.disjoint} in ${u.disjointStretches} " +
                        "stretches ${u.disjointBy} (loose tags ${u.disjointByLoose}; anchors in add-order disagreement " +
                        "${u.disjointAddOrder}) | unreachable=${u.unreachable} in " +
                        "${u.unreachableStretches} stretches ${u.unreachableBy}",
                )
            }

        /** [render]: the frames, the trials, the set's counts and the scheduler. */
        private fun StringBuilder.appendFrameCounts() =
            with(stats) {
                appendLine(
                    "frames sealed=$framesSealed delivered=$framesDelivered trial frames=$trialFrames " +
                        "aead mean=${"%.3f".format(aeadAttempts / maxOf(1, trialFrames).toDouble())} max=$maxAeadAttempts " +
                        "dh mean=${"%.3f".format(dhAttempts / maxOf(1, trialFrames).toDouble())} max=$maxDhAttempts",
                )
                appendLine(
                    "adds=$adds drops=$drops declared=$lossesDeclared (false=$lossesDeclaredFalse) heard=$lossesHeard " +
                        "reseal runs=$resealRuns resealed DMs=$reseals max set=$maxSetSize p5 known edge=$p5KnownEdge " +
                        "p1 stale-base exempt=$p1StaleBaseExempt " +
                        "p5 re-seal undelivered=$p5ResealUndelivered p5 section-11 strands=$p5Strand11 " +
                        "longest dropped list=$longestDroppedList",
                )
                appendLine(schedulerLine(this))
            }
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod") // one pass per seed that also classifies and shrinks its failure
    private fun sweep(
        policy: SessionSetPolicy,
        first: Long,
        seeds: Int,
        actions: Int,
        shrinkLimit: Int = MAX_SHRUNK,
        shrinkReadd: Boolean = System.getenv("KNIT_SET_SHRINK_READD") == "1",
        ek: Boolean = ekRows(),
    ): Sweep {
        val out = Sweep(seeds, actions)
        for (seed in first until first + seeds) {
            val cfg =
                SessionSetSchedules.configFor(seed, policy, actions).copy(
                    ekRows = ek,
                    noLateConfirm = System.getenv("KNIT_SET_NO_LATE_CONFIRM") == "1",
                    anchorRead = System.getenv("KNIT_SET_NO_ANCHOR_READ") != "1",
                    seedRow = System.getenv("KNIT_SET_NO_SEED_ROW") != "1",
                    longSettle = System.getenv("KNIT_SET_LONG_SETTLE") == "1",
                    declarerReseal = System.getenv("KNIT_SET_DECLARER_RESEAL") == "1",
                    wipeRate = System.getenv("KNIT_SET_WIPE_RATE")?.toDouble() ?: 1.0,
                    carriersOnTrueTime = System.getenv("KNIT_SET_CARRIER_TRUE_TIME") == "1",
                    wipes = System.getenv("KNIT_SET_NO_WIPE") != "1",
                    clockSteps = System.getenv("KNIT_SET_NO_SKEW") != "1",
                    relay = System.getenv("KNIT_SET_RADIO_ONLY") != "1",
                    radio =
                        true.takeIf { System.getenv("KNIT_SET_RADIO_ONLY") == "1" }
                            ?: SessionSetSchedules.configFor(seed, policy, actions).radio,
                )
            val acts = SessionSetSchedules.generate(seed, cfg)
            val units = RelayUnitObserver()
            val world = SessionSetWorld(seed, cfg, observer = units).run(acts)
            units.finish(world)
            out.stats.merge(world.stats)
            units.into(out.stats)
            out.longestDroppedList = maxOf(out.longestDroppedList, world.longestDroppedList)
            out.splitLengths += world.splitLengths
            out.splitsOpenAtSettle += world.splitsOpenAtSettle
            out.splitsHealedInSettle += world.splitsHealedInSettle
            val relayReinstall = !cfg.radio && "wipe-reinstall" in world.tags
            world.p5Causes.forEach { cause -> (if (relayReinstall) out.p5CausesRelay else out.p5Causes).merge(cause, 1, Int::plus) }
            if (world.splitOpenAtEnd) out.splitsOpenAtEnd++
            if (world.stats.floorHeldAhead > 0) out.floorHeldAheadSeeds++
            out.p5Dms += world.failures.count { it.property == "P5" }
            if (relayReinstall) {
                out.p5DmsRelay += world.failures.count { it.property == "P5" }
                out.neverOpenedRelay += world.stats.dmsNeverOpened
                out.p5AnchorOnlyRelay += world.stats.p5AnchorOnly
            } else {
                out.neverOpened += world.stats.dmsNeverOpened
                out.p5AnchorOnly += world.stats.p5AnchorOnly
            }
            if (relayReinstall) out.onlyByTravelRelay += world.stats.dmsOnlyByTravel
            if (relayReinstall) out.neverDeliveredRelay += world.stats.dmsNeverDelivered
            if ("p1-edge-a" in world.tags) out.edgeASeeds++
            if ("class:s2-pre-loss-init-added-live" in world.tags) out.s2Seeds++
            if ("p5-clock-edge" in world.tags || "settle-clock-edge" in world.tags) {
                if (relayReinstall) out.clockEdgeRelay++ else out.clockEdgeSeeds++
            }
            if ("carrier-refused-stamp" in world.tags) {
                out.carrierAgedSeeds++
                world.failures
                    .map { it.property }
                    .distinct()
                    .forEach { out.carrierAgedFailing.merge((if (relayReinstall) "relay:" else "") + it, 1, Int::plus) }
            }
            if (world.failures.isEmpty()) continue
            out.failingSeeds[seed] = world.failures
            val classes = world.tags.filter { tag -> tag.startsWith("class:") || tag == "readd-after-wipe" }
            out.classTags += classes
            if (classes.isEmpty()) {
                if (relayReinstall) out.unclassifiedRelay++ else out.unclassified++
            }
            val family =
                (if (relayReinstall) "known: relay-only reinstall + " else "") +
                    classes.joinToString(",").ifEmpty { "unclassified: " + world.tags.joinToString(",") }
            val familyKey =
                family + " / " +
                    world.failures
                        .map { it.property }
                        .distinct()
                        .sorted()
                        .joinToString(",")
            out.byFamily.merge(familyKey, 1, Int::plus)
            out.familySeeds.getOrPut(familyKey) { ArrayList() } += seed
            world.failures
                .map { it.property }
                .distinct()
                .forEach { out.seedsByProperty.getOrPut((if (relayReinstall) "relay:" else "") + it) { sortedSetOf() } += seed }
            if ("readd-after-wipe" !in world.tags) out.otherSeeds += seed
            world.failures
                .map { it.property }
                .distinct()
                .forEach { (if (relayReinstall) out.byPropertyRelay else out.byProperty).merge(it, 1, Int::plus) }
            val shrinkable = !relayReinstall && ("readd-after-wipe" !in world.tags || shrinkReadd)
            if (out.shrunk.size < shrinkLimit && shrinkable) {
                val property = world.failures.first().property
                val min = SessionSetSchedules.shrink(seed, cfg, acts, property)
                val replay = SessionSetWorld(seed, cfg, verbose = true).run(min)
                val again = replay.failures.first { it.property == property }
                out.shrunk += "--- seed $seed (${cfg.start}, radio=${cfg.radio}, relay=${cfg.relay}, keepSet=${cfg.keepSet}), " +
                    "$property in ${min.size} actions: $again\n" + SessionSetSchedules.describe(min) + "\n" + replay.log.joinToString("\n")
            }
        }
        return out
    }

    private fun ekRows() = System.getenv("KNIT_SET_EK") != "0"

    /** The world switches that change a run, in its report's name, so runs never overwrite one another. */
    private fun worldLabel(): String =
        listOfNotNull(
            System.getenv("KNIT_SET_WIPE_RATE")?.let { "-wipes$it" },
            "-nowipe".takeIf { System.getenv("KNIT_SET_NO_WIPE") == "1" },
            "-noskew".takeIf { System.getenv("KNIT_SET_NO_SKEW") == "1" },
            "-callerg2".takeIf { System.getenv("KNIT_SET_DECLARER_RESEAL") == "1" },
            "-long".takeIf { System.getenv("KNIT_SET_LONG_SETTLE") == "1" },
            "-carriertrue".takeIf { System.getenv("KNIT_SET_CARRIER_TRUE_TIME") == "1" },
            "-nolateconfirm".takeIf { System.getenv("KNIT_SET_NO_LATE_CONFIRM") == "1" },
            "-radioonly".takeIf { System.getenv("KNIT_SET_RADIO_ONLY") == "1" },
            "-noanchorread".takeIf { System.getenv("KNIT_SET_NO_ANCHOR_READ") == "1" },
            "-noseedrow".takeIf { System.getenv("KNIT_SET_NO_SEED_ROW") == "1" },
        ).joinToString("")

    private fun seeds() = System.getenv("KNIT_SET_SEEDS")?.toInt() ?: DEFAULT_SEEDS

    private fun actions() = System.getenv("KNIT_SET_ACTIONS")?.toInt() ?: DEFAULT_ACTIONS

    private fun firstSeed() = System.getenv("KNIT_SET_FIRST_SEED")?.toLong() ?: 1L

    private fun report(
        name: String,
        text: String,
    ) {
        val dir = File("build/session-set-model").apply { mkdirs() }
        File(dir, name).writeText(text + "\n")
        println(text)
    }

    private companion object {
        /** The report name's policy part, kept from the options rows so reports stay `seeded-abdw-retry-ek-…`. */
        const val OPTIONS_LABEL = "abdw-retry"
        const val DEFAULT_SEEDS = 300
        const val DEFAULT_ACTIONS = 300
        const val MAX_LISTED = 20
        val MAX_SHRUNK = System.getenv("KNIT_SET_SHRINK")?.toInt() ?: 3
        const val RESEAL_BATCH = SessionSetWorld.RESEAL_BATCH

        val PROPERTIES = listOf("P1", "P2", "P3", "P4", "P5")

        /** The switches that change only the report, never the world: the shrinker's. */
        val REPORT_ONLY_SWITCHES = setOf("KNIT_SET_SHRINK", "KNIT_SET_SHRINK_READD")

        /*
         * The baseline for the fixed seed set (seeds 1..300, 300 actions, the default world), recorded from this test's
         * 300-seed report, to be re-recorded at the session-set build handoff's SHA. It stands for gate 1's residual
         * (knit-pair `orders/session-set/gate1.md`, "The runs", 10,000 seeds), the relay-only reinstall class apart. The run
         * is deterministic, so the seed lists are exact. `class:reinstall-both-sides` (both sides reinstalled, the sender
         * losing the DM from its outbox) is counted in it, never excused, and so is `class:anchor-only-delivery`.
         *
         * Against 74450b639's record, the model moved with crypto-reviewer's two model rounds (the anchor's read and row,
         * revisions 155 to 162, read as production's): the restore reads the anchor row as of the backup, never older than
         * the phone's last reinstall; any confirmed write disarms; a reinstall of either kind drops the row, its arm and the
         * restore mark; an arm stepped past production's window plus a day's slack is dropped (`DmScopeAnchors.armed`, a
         * named schedule); and §10's entry carries a restore's loss as `RatchetSessions.stateLostAt` does (none once our own
         * initiator row is confirmed; the mark's 30 days or the arm otherwise).
         * - **Newly failing:** relay-only P3 68 (`class:late-confirm-after-loss`, a re-add after a wipe); relay-only P5 126
         *   (the relay-only reinstall class: a restore five hours after a reinstall holds no row, as the reinstalled database
         *   wrote none, and its DMs reach the peer only through the anchor under a session it lost:
         *   `class:anchor-only-delivery`); P5 261 (`class:anchor-only-delivery` and `class:carrier-refused-stamp`).
         * - **No longer failing:** P2 172; P5 44 and 289; relay-only P2 and P3 31, 94 and 294; relay-only P5 260.
         * - **Still failing, moved within the relay-only class:** 118, 245 and 270 fail as they did at 74450b639: a restore
         *   just after a reinstall reads that phone's post-reinstall row (none), so nothing anchors it. The first model
         *   round's backup carried the pre-reinstall row and passed them, mixing two eras; the clamp undid that. 205,
         *   relay-only P5 in that round, passes again for the same reason.
         *
         * Against the first round's record, the clamp alone moves 118, 245, 270, 126 and 205 (the arm guard, the pinned
         * reinstall's clear and the entry's state loss move no seed; the entry's moves 2 DMs never opened). 118, the one
         * relay-only seed no class explained, carries `class:reinstall-then-restore` (report-only): a phone reinstalls (iOS's
         * wcex) and later restores (Android's backup), a cross-platform composite neither platform can produce, as do 126,
         * 245 and 270 and most failing seeds with a restore. It moved no failure or DM count. P5's DMs went
         * from 26 to 37: 12 to 8 outside the relay-only class, 14 to 29 in it. A move either way fails the run until it is
         * read and re-recorded: a rise, a new failing seed, a seed no longer failing, a new or vanished cause, a new
         * property, a new class or a change in the seeds no class explains.
         *
         * Re-recorded at revision 175 (a standing starts no init but one that replaces it; the on-demand reset still mints).
         * P5's DMs lost 37 to 30, all in the relay-only class (29 to 22; 8 outside, unchanged); DMs never opened outside it
         * 315 to 313. Every seed that moved is in the relay-only class, and each is schedule drift: its shrunk schedule
         * fails, or holds, the same on the core before 175 (crypto-owner #25's probe).
         * - **Newly failing:** relay-only P3 148, 182, 197 and 245; relay-only P5 286.
         * - **No longer failing:** relay-only P3 68; relay-only P5 245.
         * - **Causes (relay-only class):** "re-sealed under a session the peer dropped by age or the cap" goes (3 + 17 to 0),
         *   since a standing's declared session is the send session and §7 no longer drops it; "a re-seal reached the peer
         *   and did not open" alone 7, and with a compound wipe 8, come in its place; "never re-sealed" 1 to 0; "unrouted +
         *   §11 strand" 8 to 7. DMs only the restore anchor delivered there 6 to 12, never opened there 949 to 916.
         *
         * Re-recorded at revision 175's on-demand fold (the user's reset within a minute of the standing declaration's mint
         * folds into it, one ctl-1 frame under the declared session; while a declaration is owed it folds into the debt).
         * P5's DMs lost 30 to 31, outside the relay-only class (8 to 9); nothing else moves, never-opened counts included.
         * - **Newly failing:** P5 34. Its shrunk schedule (17 actions) is 810's shape followed by a compound wipe: b's
         *   on-demand reset in its restore's own step folds into the restore's declaration, where it minted before; a's DM 13
         *   is re-sealed under that declaration; a, the sender, then reinstalls with DM 13 unacked, and its copies reach b by
         *   relay 32 h later, after b retired that session. No fold rule misfires: the schedule moved into the compound-wipe
         *   family, and the same shrunk schedule holds where the reset mints (crypto-owner #25's probe).
         * - **Cause:** "re-sealed, never routed to the peer + a carrier refused a re-seal for its sender's stamp" 3 to 4.
         *
         * Re-recorded at revision 178 (§8: a standing declaration's stamp more than the skew bound ahead restarts the 48 h
         * retry from the corrected clock, and the model's wake reads that wait, [LossRules.retryDue]). Two seeds move,
         * both in the relay-only class, both to fewer losses; no P5 DM, cause or class moves.
         * - **No longer failing:** relay-only P3 197. a's clock steps back 32 h at 337.86 h with its declaration standing; the
         *   retry now goes 48 h after the step (385.86 h), where it went 80 h after (417.89 h), and the pair converges.
         *   With the core's rule alone and the wake unchanged, the model ran the restarted retry only at the next incidental
         *   event (b's reinstall, 416.81 h) and 197 still failed: the port's 60 s pass runs it on time, so the wake moved too.
         * - **DMs never opened (relay-only class):** 916 to 914, seed 245. b's clock steps back 41 h at 399.54 h just after a
         *   retry; the next one now goes at 447.54 h, where before none went before b's on-demand reset at 456.50 h. 245
         *   fails P2 and P3 as before.
         */
        val BASELINE = mapOf("P3" to 3, "P5" to 7)
        val BASELINE_RELAY = mapOf("P2" to 12, "P3" to 14, "P5" to 4)
        val KNOWN_CLASSES =
            setOf(
                "class:carrier-refused-stamp",
                "class:flagged-added-receive-only",
                "class:frame-under-age-dropped",
                "class:late-confirm-after-loss",
                "class:reinstall-both-sides",
                "class:stale-base-after-readd",
                "class:stale-declaration-after-wipe",
                "class:anchor-only-delivery",
                // A phone that reinstalls (iOS's wcex) and later restores (Android's backup): a cross-platform composite
                // neither platform can produce, so a seed carrying it is never filed as a production strand on that alone.
                "class:reinstall-then-restore",
                "readd-after-wipe",
            )
        const val BASELINE_UNCLASSIFIED = 0
        const val BASELINE_UNCLASSIFIED_RELAY = 0
        val BASELINE_SEEDS: Map<String, Set<Long>> =
            mapOf(
                "P3" to setOf(64L, 131L, 169L),
                "P5" to setOf(28L, 34L, 42L, 135L, 194L, 238L, 261L),
                "relay:P2" to setOf(29L, 118L, 124L, 182L, 199L, 207L, 213L, 221L, 237L, 245L, 270L, 284L),
                "relay:P3" to setOf(29L, 110L, 118L, 124L, 148L, 182L, 199L, 207L, 213L, 221L, 237L, 245L, 270L, 284L),
                "relay:P5" to setOf(126L, 188L, 262L, 286L),
            )
        const val BASELINE_P5_DMS = 31

        /** Revision 159: P5's DMs only the restore anchor delivered, under a session the restorer lost, outside the class and in it. */
        const val BASELINE_P5_ANCHOR_ONLY = 1
        const val BASELINE_P5_ANCHOR_ONLY_RELAY = 12

        /** Revision 159: every DM never opened, delivered or not, outside the relay-only reinstall class and in it. */
        const val BASELINE_NEVER_OPENED = 313
        const val BASELINE_NEVER_OPENED_RELAY = 914

        // Per lost DM outside the relay-only reinstall class.
        private const val REACHED = "a re-seal reached the peer and did not open"
        private const val STAYED = "sender stayed on a session the peer lost (its declaration not yet heard)"
        private const val UNROUTED = "re-sealed, never routed to the peer"
        private const val REFUSED = "a carrier refused a re-seal for its sender's stamp"
        private const val STRAND = "a section-11 strand (posted to scopes the recipient never subscribed to)"
        private const val STEPPED = "a clock stepped back between the DM and its last re-seal"
        private const val COMPOUND = "re-sealed under a session the peer lost in a second wipe (compound wipe)"
        val BASELINE_P5_CAUSES: Map<String, Int> =
            mapOf(
                "$REACHED + $STAYED" to 1,
                "$REACHED + $STAYED + $REFUSED" to 2,
                "$REACHED + $STAYED + $STEPPED + $REFUSED" to 1,
                "$UNROUTED + $REFUSED" to 4,
                "$UNROUTED + $STRAND" to 1,
            )

        /** Per lost DM in the relay-only reinstall class. */
        val BASELINE_P5_CAUSES_RELAY: Map<String, Int> =
            mapOf(
                REACHED to 7,
                "$REACHED + $COMPOUND" to 8,
                "$UNROUTED + $STRAND" to 7,
            )
    }
}

/** Revision 18's question: the scheduler as it ran, and Q-b's DMs that never reached the peer (outside P5). */
private fun schedulerLine(s: ModelStats): String {
    val gaps = s.wipeGaps.sorted()
    val gapAt = { q: Double -> if (gaps.isEmpty()) "-" else "%.1fh".format(gaps[((gaps.size - 1) * q).toInt()] / Ms.HOUR.toDouble()) }
    val pct = { n: Int, of: Int -> "%.1f%%".format(100.0 * n / maxOf(1, of)) }
    val runs = maxOf(1, s.runs)
    return "scheduler: runs=${s.runs} model hours/run mean=${"%.0f".format(s.runMs / runs / Ms.HOUR.toDouble())} " +
        "(actions ${"%.0f".format(s.actionsMs / runs / Ms.HOUR.toDouble())}) | state-loss wipes=${s.wipes} " +
        "(${"%.2f".format(s.wipes / runs.toDouble())}/run) own-phone gap median=${gapAt(0.5)} p10=${gapAt(0.1)} " +
        "p90=${gapAt(0.9)} | within 6h/24h of own previous ${pct(s.wipesWithin6hOwn, s.wipes)}/" +
        "${pct(s.wipesWithin24hOwn, s.wipes)}, of peer's ${pct(s.wipesWithin6hPeer, s.wipes)}/" +
        "${pct(s.wipesWithin24hPeer, s.wipes)}, either ${pct(s.wipesWithin6hEither, s.wipes)}/" +
        "${pct(s.wipesWithin24hEither, s.wipes)} | frames never reached ${pct(s.framesNeverReached, s.framesSealed)} | " +
        "DMs sealed=${s.dmsSealed} never delivered=${s.dmsNeverDelivered} (no seal the peer could open: " +
        "${s.dmsNeverDeliveredUnopenable})"
}

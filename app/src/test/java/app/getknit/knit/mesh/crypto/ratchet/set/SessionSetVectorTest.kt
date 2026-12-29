package app.getknit.knit.mesh.crypto.ratchet.set

import app.getknit.knit.mesh.protocol.VectorFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * `vectors/session-set-v1.json` (the session-set contract's "The trace vectors"): every named schedule and 50 seeded
 * runs of the model, as each phone's [SessionSet] saw them — every committed core input in its input form and, after
 * each, the set (each session's id, kind, state and whether it is ours), the dropped ids, the send session and trial
 * order for that phone's context, and the effects. `kats` pins both id derivations.
 *
 * Another port replays each trace's steps through its own core and must reproduce every expectation. Written only with
 * `KNIT_WRITE_VECTORS=1`; otherwise the file is compared byte for byte with a regeneration, so the model and the file
 * can't drift apart. Each step is one line ([render]): pretty-printed, the traces would be twice the size, and a step is
 * the unit a diff of a regeneration is read in.
 */
class SessionSetVectorTest {
    @Test
    fun theFileMatchesARegeneration() {
        assumeFalse("KNIT_WRITE_VECTORS=1 rewrites the file instead", VectorFiles.writing)
        assertEquals(render(build()), VectorFiles.text(FILE))
    }

    /** §10: our own unconfirmed post-quantum init always migrates with the KEM prekey it names; no trace may say otherwise. */
    @Test
    fun everyOwnPendingPostQuantumMigrateRowNamesItsKemPrekey() {
        val bad = ArrayList<String>()
        var matched = 0
        for (trace in build().getValue("traces").jsonArray) {
            val name = trace.jsonObject.getValue("name").toString()
            for (step in trace.jsonObject.getValue("steps").jsonArray) {
                val rows =
                    step.jsonObject["migrate"]
                        ?.jsonObject
                        ?.get("rows")
                        ?.jsonArray ?: continue
                for (row in rows.map { it.jsonObject }) {
                    val ownPendingPq =
                        row["kind"].toString() == "\"POST_QUANTUM\"" &&
                            row["ours"].toString() == "true" &&
                            row["pending"].toString() == "true"
                    val kem = row["prekeys"]?.jsonObject?.get("kem")?.toString()
                    if (ownPendingPq) matched++
                    if (ownPendingPq && (kem == null || kem == "null")) bad += name
                }
            }
        }
        assertTrue("no own pending post-quantum migrate row in the traces", matched > 0)
        assertEquals("own pending post-quantum rows without a KEM prekey", emptyList<String>(), bad)
    }

    @Test
    fun write() {
        assumeTrue(VectorFiles.writing)
        VectorFiles.writeText(FILE, render(build()))
    }

    private fun build(): JsonObject {
        val policy = SessionSetPolicy()
        return buildJsonObject {
            put("format", "session-set-v1")
            put(
                "description",
                "Traces of the pure SessionSet core (knit-pair session-set contract, stage 1, revision 17). Each trace is one " +
                    "phone's committed core inputs, in order, each with the state, send session, trial order and effects that " +
                    "must follow.",
            )
            put("notes", notesJson())
            put("policy", policyJson(policy))
            putJsonObject("kats") {
                putJsonArray("sessionId") {
                    for (seed in KAT_EPHEMERALS) {
                        val eph = ByteArray(32) { (it * 7 + seed).toByte() }
                        add(
                            buildJsonObject {
                                put("eph", eph.hex())
                                put("id", SessionId.ofEphemeral(eph).toString())
                            },
                        )
                    }
                }
                putJsonArray("sessionIdRoot") {
                    for (tag in KAT_ROOT_TAGS) {
                        add(
                            buildJsonObject {
                                put("rootTag", tagHex(tag))
                                put("id", SessionId.ofRootTag(tag).toString())
                            },
                        )
                    }
                }
            }
            // Every world runs with the relay-unit observer attached: it only reads, so the file is the same with or without it.
            putJsonArray("traces") {
                for (s in SessionSetNamedSchedules.all()) {
                    val rec = JsonRecorder(s.name, policy)
                    SessionSetWorld(s.name.hashCode().toLong(), s.cfg.copy(policy = policy), rec, observer = RelayUnitObserver())
                        .run(s.actions)
                    rec.traces().forEach { add(it) }
                }
                scriptedTraces(policy).forEach { add(it) }
                for (seed in 1L..SEEDED_TRACES) {
                    val cfg = SessionSetSchedules.configFor(seed, policy, SEEDED_ACTIONS)
                    val rec = JsonRecorder("seed $seed", policy)
                    SessionSetWorld(seed, cfg, rec, observer = RelayUnitObserver()).run(SessionSetSchedules.generate(seed, cfg))
                    rec.traces().forEach { add(it) }
                }
            }
        }
    }

    /**
     * Core-only traces for steps no model run pins exactly, fed straight to [SessionSet] on one phone. Revision 26: our
     * minted declaration has ended on a heard loss, so the floor is closed and nothing stands or is owed; the peer's flagged
     * classical init is refused and held by the floor alone (not recorded, re-sealed once), the same init on a new frame
     * after the floor declares, and a late copy after that declaration is a no-op.
     */
    private fun scriptedTraces(policy: SessionSetPolicy): List<JsonObject> {
        val classical = Fx.init(Fx.sid(4), at = 3 * Fx.MIN, now = Fx.H, flagged = true, kind = Kind.CLASSICAL, locked = true)
        val events =
            listOf(
                Fx.init(Fx.sid(1), at = 0, now = 0, locked = true),
                Fx.start(Fx.sid(2), at = Fx.MIN, flagged = true),
                Fx.init(Fx.sid(3), at = 2 * Fx.MIN, now = 2 * Fx.MIN, flagged = true, locked = true),
                classical,
                classical.copy(now = 6 * Fx.H + 2 * Fx.MIN),
                classical.copy(now = 7 * Fx.H),
            )
        val rec = JsonRecorder("revision 26: a floor-held lock refusal declares on the init's next frame after the floor", policy)
        var set = PeerSessions()
        events.forEachIndexed { i, event ->
            val step = SessionSet.step(set, event, Fx.CTX, policy)
            val facts =
                if (event is SessionEvent.InitArrived) {
                    InitFacts(i + 1, derivable = true, peerPinned = true, answeredBefore = false)
                } else {
                    null
                }
            rec.record(0, event, set, step, Fx.CTX, SessionSet.sendSession(step.set, Fx.CTX, policy), facts)
            set = step.set
        }
        return rec.traces() + noInitTrace(policy) + answeredEntryTrace(policy) + migratedResetRetryTrace(policy)
    }

    /**
     * Revisions 41 and 53: this phone's own unconfirmed reset, with the root it replaced still draining and no state loss,
     * migrates while unanswered as the declared session (flagged, standing), its `at` the row's `establishedAt`. The 48 h
     * retry then fires from that `at`, not a millisecond before.
     */
    private fun migratedResetRetryTrace(policy: SessionSetPolicy): List<JsonObject> {
        val established = Fx.H
        val enteredAt = Fx.H + Fx.MIN
        val rows =
            listOf(
                MigratedSession(
                    rootTag = Fx.tag(Fx.sid(1)),
                    kind = Kind.POST_QUANTUM,
                    ours = true,
                    pending = true,
                    at = established,
                    expiresAt = null,
                    prekeys = Fx.PREKEYS,
                    flagged = true,
                ),
                MigratedSession(
                    rootTag = Fx.tag(Fx.sid(2)),
                    kind = Kind.CLASSICAL,
                    ours = false,
                    pending = false,
                    at = null,
                    expiresAt = established + 47 * Fx.H,
                ),
            )
        val rec = JsonRecorder("revision 53: our own migrated reset over a draining root retries 48 h after its establishedAt", policy)
        // The reset stamp sits half an hour before the row's `at` (and is not 0, which reads as none), so the trace pins
        // "from `at`" alone: §6 times the retry from the declared session's `initAt`, never from the last reset sent.
        val resetSentAt = established - 30 * Fx.MIN
        var set = SessionSet.migrate(rows, enteredAt, policy, stateLost = false, lastResetSentAt = resetSentAt)
        rec.entered(0, rows, set, enteredAt, stateLost = false, lastResetSentAt = resetSentAt)
        val events =
            listOf(
                SessionEvent.Tick(established + policy.standingRetryMs - 1),
                SessionEvent.Tick(established + policy.standingRetryMs),
            )
        events.forEach { event ->
            val step = SessionSet.step(set, event, Fx.CTX, policy)
            rec.record(0, event, set, step, Fx.CTX, SessionSet.sendSession(step.set, Fx.CTX, policy), null)
            set = step.set
        }
        return rec.traces()
    }

    /**
     * Revision 48: a restored phone with no row toward the peer enters the set on a re-served init it answered before the
     * wipe. Entry carries the state loss; the answered record drops the init's alias ([DropReason.ANSWERED]); the frame,
     * which opened only on a scratch state, then names a dropped session: nothing is added and nothing counts.
     */
    private fun answeredEntryTrace(policy: SessionSetPolicy): List<JsonObject> {
        val alias = Fx.alias(Fx.sid(1))
        val rec = JsonRecorder("revision 48: a re-served answered init enters a restored phone, which adds nothing", policy)
        var set = SessionSet.migrate(emptyList(), now = Fx.H, policy = policy, stateLost = true)
        rec.entered(0, emptyList(), set, Fx.H, stateLost = true, lastResetSentAt = null)
        val events =
            listOf(
                SessionEvent.RestoredAnswered(listOf(alias), Fx.H),
                SessionEvent.Undecryptable(1, listOf(TrialOutcome.NO_SESSION), alias, Fx.H),
            )
        events.forEach { event ->
            val step = SessionSet.step(set, event, Fx.CTX, policy)
            rec.record(0, event, set, step, Fx.CTX, SessionSet.sendSession(step.set, Fx.CTX, policy), null)
            set = step.set
        }
        return rec.traces()
    }

    /**
     * Revision 49: our own pending post-quantum session is the send session. A frame that can't carry an init waits while
     * no session is live, then goes under the peer's live classical session once it arrives; never under the pending one.
     */
    private fun noInitTrace(policy: SessionSetPolicy): List<JsonObject> {
        val events =
            listOf(
                Fx.start(Fx.sid(1), at = 0),
                Fx.init(Fx.sid(2), at = Fx.MIN, now = Fx.MIN, kind = Kind.CLASSICAL),
            )
        val rec = JsonRecorder("revision 49: a frame that can't carry an init never goes under our own pending session", policy)
        var set = PeerSessions()
        events.forEachIndexed { i, event ->
            val step = SessionSet.step(set, event, Fx.CTX, policy)
            val facts =
                (event as? SessionEvent.InitArrived)?.let {
                    InitFacts(i + 1, derivable = true, peerPinned = true, answeredBefore = false)
                }
            rec.record(0, event, set, step, Fx.CTX, SessionSet.sendSession(step.set, Fx.CTX, policy), facts)
            set = step.set
        }
        return rec.traces()
    }

    /** One trace per phone; a wipe starts the phone's steps over from an empty set, marked by a `wiped` step. */
    private class JsonRecorder(
        val name: String,
        val policy: SessionSetPolicy,
    ) : TraceRecorder {
        private val steps = listOf(ArrayList<JsonElement>(), ArrayList<JsonElement>())

        override fun record(
            phone: Int,
            event: SessionEvent,
            before: PeerSessions,
            step: SessionStep,
            ctx: SendContext,
            send: SendChoice,
            facts: InitFacts?,
        ) {
            steps[phone] +=
                buildJsonObject {
                    put("event", eventJson(event, facts))
                    put("ctx", ctxJson(ctx))
                    val trial = SessionSet.trialOrder(step.set, ctx, policy)
                    val noInit = SessionSet.sendSession(step.set, ctx, policy, carriesInit = false)
                    put("expect", expectJson(step.set, effectsJson(event, before, step), send, noInit, trial))
                }
        }

        override fun stateLoss(
            phone: Int,
            kind: String,
            now: Long,
        ) {
            steps[phone] +=
                buildJsonObject {
                    putJsonObject("stateLoss") {
                        put("kind", kind)
                        put("now", now)
                    }
                }
        }

        override fun entered(
            phone: Int,
            rows: List<MigratedSession>,
            set: PeerSessions,
            now: Long,
            stateLost: Boolean,
            lastResetSentAt: Long?,
        ) {
            steps[phone] +=
                buildJsonObject {
                    putJsonObject("migrate") {
                        put("now", now)
                        put("stateLost", stateLost)
                        put("lastUnreadableResetAt", null as Long?)
                        put("lastResetSentAt", lastResetSentAt)
                        putJsonArray("rows") { rows.forEach { add(rowJson(it)) } }
                    }
                    put(
                        "expect",
                        buildJsonObject {
                            put("sessions", sessionsJson(set))
                            putJsonArray("dropped") { set.dropped.forEach { add(JsonPrimitive(it.id.toString())) } }
                            putJsonArray("effects") { if (set.owesStateLoss) add(stateLossOwed()) }
                        },
                    )
                }
        }

        fun traces(): List<JsonObject> =
            steps.mapIndexedNotNull { i, list ->
                if (list.isEmpty()) {
                    null
                } else {
                    buildJsonObject {
                        put("name", name)
                        put("phone", "ab"[i].toString())
                        put("steps", JsonArray(list))
                    }
                }
            }
    }

    private companion object {
        const val FILE = "session-set-v1.json"
        const val SEEDED_TRACES = 50L
        const val SEEDED_ACTIONS = 40
        val compact = Json
        val KAT_EPHEMERALS = listOf(1, 2, 3)
        val KAT_ROOT_TAGS = listOf(0L, -1L, 0x0123456789abcdefL)

        /**
         * The file's text: the document pretty-printed down to each trace, and each step of a trace compact on its own
         * line. Any JSON reader parses it as it would the pretty form.
         */
        fun render(doc: JsonObject): String =
            buildString {
                append("{\n")
                doc.entries.forEachIndexed { i, (key, value) ->
                    append("  ").append(compact.encodeToString(JsonElement.serializer(), JsonPrimitive(key))).append(": ")
                    if (key == "traces") appendTraces(value.jsonArray) else append(compact.encodeToString(JsonElement.serializer(), value))
                    append(if (i < doc.size - 1) ",\n" else "\n")
                }
                append("}\n")
            }

        private fun StringBuilder.appendTraces(traces: JsonArray) {
            append("[\n")
            traces.forEachIndexed { i, element ->
                val trace = element.jsonObject
                append("    {")
                trace.entries.filter { it.key != "steps" }.forEach { (key, value) ->
                    append(compact.encodeToString(JsonElement.serializer(), JsonPrimitive(key))).append(": ")
                    append(compact.encodeToString(JsonElement.serializer(), value)).append(", ")
                }
                append("\"steps\": [\n")
                val steps = trace.getValue("steps").jsonArray
                steps.forEachIndexed { j, step ->
                    append("      ").append(compact.encodeToString(JsonElement.serializer(), step))
                    append(if (j < steps.size - 1) ",\n" else "\n")
                }
                append("    ]}")
                append(if (i < traces.size - 1) ",\n" else "\n")
            }
            append("  ]")
        }

        /** What revision 17's replay needs said about the steps (the README's row says the same). */
        fun notesJson(): JsonObject =
            buildJsonObject {
                put(
                    "effects",
                    "Compared as a set within a step. Reseal (the 48 h re-seal) comes with SeedFlush, except the run a session " +
                        "becoming live armed (revision 167), a Reseal alone. DeclareLoss is an " +
                        "owed declaration; cause STATE_LOSS marks the state loss a Wiped step or a migrate with stateLost leaves " +
                        "owed. LossDeclared marks a flagged Started that became the declared session.",
                )
                put(
                    "tick",
                    "A Tick is left out only when it changed nothing, effects or state. One can change state the trace doesn't " +
                        "serialize (section 8's retry restart, revision 178, writes retryAt), so a step can repeat the expect of " +
                        "the step before; a replay must apply every Tick.",
                )
                put(
                    "stateLoss",
                    "A stateLoss step (restore, reinstall, onDemand) is the input that names a state loss; restore and reinstall " +
                        "precede the core's Wiped step when the phone is in the set; onDemand precedes, possibly by several steps, " +
                        "the flagged Started that mints its declaration, if one is minted before the run ends. An onDemand step can " +
                        "instead fold, with no Started for it (revision 175 as amended): within a minute of the standing " +
                        "declaration's mint, a Sealed step under the declared session follows; while a declaration is owed, nothing.",
                )
                put(
                    "send",
                    "expect.send is section 5's decision on the set as it stands after the step; a declaration's mint is its own " +
                        "Started step.",
                )
                put(
                    "sendNoInit",
                    "expect.sendNoInit is the same decision for a frame that can't carry an init (an unsigned tick, a walkie " +
                        "chunk; revision 49): the first live session in section 5's order, never this phone's own pending session " +
                        "and none while its declaration stands (revision 51), else \"notSent\" (revision 52: the frame is dropped, " +
                        "never held). Never \"wait\", and it never starts.",
                )
                put(
                    "oweUnreadable",
                    "OweUnreadable (revision 77) is the port's FSR section 7 count of three toward a peer section 1 admits with no " +
                        "set rows: the peer has just entered (its migrate step precedes it), and the core owes the heuristic's " +
                        "declaration under the member heuristic's guards, stamping the 6 h floor.",
                )
                put(
                    "initArrived",
                    "Only a derivable, signed init from a pinned peer reaches the core as InitArrived (the model parks frames " +
                        "until the peer is pinned), so derivable and peerPinned are always true here; an init whose prekeys are " +
                        "gone arrives as an Undecryptable naming it.",
                )
            }

        fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

        fun tagHex(tag: Long): String = "%016x".format(tag)

        fun policyJson(p: SessionSetPolicy): JsonObject =
            buildJsonObject {
                put("cap", p.cap)
                put("ageMs", p.ageMs)
                put("droppedMax", p.droppedMax)
                put("lateMs", p.lateMs)
                put("undecryptableThreshold", p.undecryptableThreshold)
                put("undecryptableTracked", p.undecryptableTracked)
                put("undecryptableFloorMs", p.undecryptableFloorMs)
                put("lockDedupMs", p.lockDedupMs)
                put("resealMinIntervalMs", p.resealMinIntervalMs)
                put("standingRetryMs", p.standingRetryMs)
                put("lockListMax", p.lockListMax)
            }

        fun ctxJson(c: SendContext): JsonObject =
            buildJsonObject {
                put("peerSpk", c.peerSpk)
                put("peerKem", c.peerKem)
                put("readyPq", c.readyPq)
            }

        fun rowJson(r: MigratedSession): JsonObject =
            buildJsonObject {
                put("rootTag", tagHex(r.rootTag))
                put("kind", r.kind.name)
                put("ours", r.ours)
                put("pending", r.pending)
                put("flagged", r.flagged)
                put("at", r.at)
                put("expiresAt", r.expiresAt)
                // Revision 53: our own unconfirmed init keeps the prekeys it names; §5's candidate test reads them.
                r.prekeys?.let { k ->
                    putJsonObject("prekeys") {
                        put("spk", k.spk)
                        put("kem", k.kem)
                    }
                }
            }

        fun sessionsJson(set: PeerSessions): JsonArray =
            buildJsonArray {
                set.sessions.sortedBy { it.id }.forEach { s ->
                    add(
                        buildJsonObject {
                            put("id", s.id.toString())
                            put("alias", s.alias?.toString())
                            put("kind", s.kind.name)
                            put("state", s.state.name)
                            put("ours", s.ours)
                        },
                    )
                }
            }

        /** The step's effects, each compared as a member of a set: the core's own, plus what revision 17 names. */
        fun effectsJson(
            event: SessionEvent,
            before: PeerSessions,
            step: SessionStep,
        ): List<JsonObject> =
            buildList {
                for (e in step.effects) {
                    add(effectJson(e))
                    // The core's Reseal is §6's 48 h re-seal and its seed flush, together; an ArmedReseal has none (revision 167).
                    if (e == SessionEffect.Reseal) add(buildJsonObject { put("type", "SeedFlush") })
                }
                // A state loss owes a declaration until its flagged start is minted (revision 11).
                if (event is SessionEvent.Wiped && step.set.owesStateLoss) add(stateLossOwed())
                // A flagged start that became the declared session: the loss is declared.
                if (event is SessionEvent.Started && step.set.declared == event.id && before.declared != event.id) {
                    add(
                        buildJsonObject {
                            put("type", "LossDeclared")
                            put("id", event.id.toString())
                        },
                    )
                }
            }

        fun stateLossOwed(): JsonObject =
            buildJsonObject {
                put("type", "DeclareLoss")
                put("cause", "STATE_LOSS")
            }

        fun choiceJson(choice: SendChoice): JsonPrimitive =
            when (choice) {
                is SendChoice.Seal -> JsonPrimitive(choice.id.toString())
                SendChoice.Start -> JsonPrimitive("start")
                SendChoice.Wait -> JsonPrimitive("wait")
                SendChoice.NotSent -> JsonPrimitive("notSent")
            }

        fun expectJson(
            set: PeerSessions,
            effects: List<JsonObject>,
            send: SendChoice,
            sendNoInit: SendChoice,
            trial: List<SessionId>,
        ): JsonObject =
            buildJsonObject {
                put("sessions", sessionsJson(set))
                putJsonArray("dropped") { set.dropped.forEach { add(JsonPrimitive(it.id.toString())) } }
                put("send", choiceJson(send))
                put("sendNoInit", choiceJson(sendNoInit))
                putJsonArray("trial") { trial.forEach { add(JsonPrimitive(it.toString())) } }
                putJsonArray("effects") { effects.forEach { add(it) } }
            }

        fun effectJson(e: SessionEffect): JsonObject =
            buildJsonObject {
                // Revision 167's armed run is a re-seal with no seed flush: a `Reseal` alone.
                put("type", if (e == SessionEffect.ArmedReseal) "Reseal" else e::class.simpleName)
                when (e) {
                    is SessionEffect.Added -> {
                        put("id", e.id.toString())
                        put("state", e.state.name)
                    }

                    is SessionEffect.Dropped -> {
                        put("id", e.id.toString())
                        put("reason", e.reason.name)
                    }

                    is SessionEffect.Confirmed -> {
                        put("id", e.id.toString())
                    }

                    is SessionEffect.Refused -> {
                        put("id", e.id.toString())
                        put("reason", e.reason.name)
                    }

                    is SessionEffect.LossHeard -> {
                        put("id", e.id.toString())
                    }

                    is SessionEffect.DeclareLoss -> {
                        put("cause", e.cause.name)
                    }

                    is SessionEffect.Replay -> {
                        put("id", e.id.toString())
                    }

                    SessionEffect.Reseal, SessionEffect.ArmedReseal -> {}
                }
            }

        @Suppress("LongMethod") // one branch per event kind, each its fields
        fun eventJson(
            e: SessionEvent,
            facts: InitFacts?,
        ): JsonObject =
            buildJsonObject {
                put("type", e::class.simpleName)
                when (e) {
                    is SessionEvent.InitArrived -> {
                        put("alias", e.alias.toString())
                        put("frameId", facts?.frameId)
                        put("derivable", facts?.derivable)
                        put("peerPinned", facts?.peerPinned)
                        put("answeredBefore", facts?.answeredBefore)
                        put("kind", e.kind.name)
                        put("flagged", e.flagged)
                        put("at", e.at)
                        put("signed", e.signed)
                        put("peerLocked", e.peerLocked)
                        put("rootTag", tagHex(e.rootTag))
                        put("now", e.now)
                    }

                    is SessionEvent.FrameOpened -> {
                        put("id", e.id.toString())
                        put("fresh", e.fresh)
                        put("carriedInit", e.carriedInit)
                        put("sentAt", e.sentAt)
                        put("now", e.now)
                    }

                    is SessionEvent.Sealed -> {
                        put("id", e.id.toString())
                        put("now", e.now)
                    }

                    is SessionEvent.Undecryptable -> {
                        put("frameId", e.frameId)
                        putJsonArray("outcomes") { e.outcomes.forEach { add(JsonPrimitive(it.name)) } }
                        put("names", e.names?.toString())
                        put("now", e.now)
                    }

                    is SessionEvent.DowngradeRefused -> {
                        put("frameId", e.frameId)
                        put("now", e.now)
                        put("id", e.id?.toString())
                        put("flagged", e.flagged)
                    }

                    is SessionEvent.Started -> {
                        put("alias", e.alias.toString())
                        put("rootTag", tagHex(e.rootTag))
                        put("kind", e.kind.name)
                        put("flagged", e.flagged)
                        putJsonObject("prekeys") {
                            put("spk", e.prekeys.spk)
                            put("kem", e.prekeys.kem)
                        }
                        put("at", e.at)
                        put("now", e.at)
                    }

                    is SessionEvent.RestoredAnswered -> {
                        putJsonArray("ids") { e.ids.forEach { add(JsonPrimitive(it.toString())) } }
                        put("now", e.now)
                    }

                    is SessionEvent.Wiped -> {
                        put("now", e.now)
                    }

                    is SessionEvent.Restarted -> {
                        put("now", e.now)
                    }

                    is SessionEvent.Tick -> {
                        put("now", e.now)
                    }

                    is SessionEvent.OweUnreadable -> {
                        put("now", e.now)
                    }
                }
            }
    }
}

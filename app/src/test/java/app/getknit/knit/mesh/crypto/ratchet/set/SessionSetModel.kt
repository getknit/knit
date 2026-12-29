package app.getknit.knit.mesh.crypto.ratchet.set

/*
 * The world of stage 1's model (paired change `session-set`, contract "Stage 1: the model"): two phones, A and B, whose
 * every session decision is the pure [SessionSet] core's, over a symbolic crypto layer faithful to what the ladder can
 * tell apart: per-session epoch numbering and keys, the receiver's chains keyed by (session, epoch number) with a cursor
 * (an index below it reads as consumed, whatever epoch key sealed it), stored skipped keys, local epoch keys per
 * session, prekeys that rotate, and a fresh derivation that needs the base private key the header names.
 *
 * Delivery is two paths. Radio is custody: each frame is offered to its recipient in up to three copies inside 24 h,
 * and a recipient never takes one it already holds (its own custody, 24 h; its seen set, lost on a restart). The relay
 * is the spool: a frame posted to scopes (contract §11) for 48 h, pulled once per (scope, frame) by a subscriber whose
 * ledger a wipe loses. A frame held in the recipient's own custody is never re-offered to it (the design pass's B7).
 * Carriers read a frame's `sentAt` as the port's do (revisions 68 and 70). A radio copy later than a live link's is custody's
 * re-serve: custody refuses a frame past its `sentAt` plus 24 h, or more than 5 min ahead of its clock, and the recipient's
 * own custody reads its own clock. The spool's pusher, the sender here, refuses a frame past its `sentAt` plus 48 h by its
 * own clock, and the spool keeps a posting 48 h from its arrival, never reading `sentAt`. A re-seal travels on a fresh
 * `sentAt`, and the DM's original time rides inside ([Content.Dm.sentAt]).
 *
 * The scheduler is a list of state-independent actions, each drawing from its own seed, so a failing run shrinks by
 * deleting actions and replays exactly ([SessionSetShrinker]).
 */

internal object Ms {
    const val SEC = 1_000L
    const val MIN = 60 * SEC
    const val HOUR = 60 * MIN
    const val DAY = 24 * HOUR
}

/**
 * How a phone loses its state. [REINSTALL] is iOS's wcex reinstall: the database and the pins go, the identity stays in the
 * Keychain, and §10 marks a state loss for it at entry. Android has no reinstall that keeps the identity (a plain one
 * mints a new `DeviceTag`); its only same-identity analogue is a lost database key (`DatabaseKey.getOrCreate`'s `Lost`
 * arm). [REINSTALL_PINNED] is scripts' only (revision 76's order): a reinstall that keeps
 * its pins and prekeys in the Keychain, so §1 still admits the peer, with no set rows and no state loss told to the core.
 */
internal enum class WipeKind { RESTORE, REINSTALL, RESTART, REINSTALL_PINNED }

/** How a run starts: both in the set and ready, both card holders outside it, both from a §7 row, or one of each. */
internal enum class StartKind { FRESH, CARDS, MIGRATED, MIXED, ONE_SIDED }

/** Scripted runs force which side's sessions sort first, so a schedule can run with the ids each way (revision 3). */
internal enum class IdOrder { A_SMALLER, B_SMALLER }

internal data class ModelConfig(
    val start: StartKind = StartKind.FRESH,
    val radio: Boolean = true,
    val relay: Boolean = true,
    val wipes: Boolean = true,
    val clockSteps: Boolean = true,
    val rotations: Boolean = true,
    /** False: each is a pinned stranger to the other (the lock binds only the keep set). */
    val keepSet: Boolean = true,
    val policy: SessionSetPolicy = SessionSetPolicy(),
    val actions: Int = 300,
    /** Scripted starts pin what [StartKind.MIGRATED] / [StartKind.MIXED] otherwise draw: the era's kind, ... */
    val migratedPq: Boolean? = null,
    /** ... whether a previous root drains on both sides, ... */
    val migratedPrev: Boolean? = null,
    /** ... whether the current root is confirmed, and who started it, ... */
    val migratedConfirmed: Boolean? = null,
    val migratedStarter: Int? = null,
    /** ... and a side whose flagged init of an older era (one the other side adopted and left) is still in flight. */
    val migratedOldResetFrom: Int? = null,
    /** [migratedOldResetFrom]'s older era is a pqxdh one: its flagged init is v4, so the lock doesn't refuse it. */
    val migratedOldPq: Boolean = false,
    /** False for scripts: no pqkeys pin is scheduled by the start itself. */
    val autoPins: Boolean = true,
    /** Scripts with neither path: settling delivers every frame of the last 24 h directly, as custody would. */
    val settleDirect: Boolean = false,
    val idOrder: IdOrder? = null,
    /**
     * Receive rows keyed by the peer's epoch key as well as its number (crypto-reviewer's stage-1 finding): a frame whose
     * epoch number matches a row but whose key does not is a new epoch, derived fresh, never read as consumed.
     */
    val ekRows: Boolean = true,
    /**
     * Emulates a candidate rule (class R2) at the caller: a frame the peer sealed before the `at` of a loss we hold from it
     * confirms nothing, so a pending session of ours the peer retired with that loss can't come back live.
     */
    val noLateConfirm: Boolean = false,
    /** The restore anchor's read from the restore (revisions 156 and 159); off only to measure what it moves. */
    val anchorRead: Boolean = true,
    /** Revision 162's write of a row when none is stored; off only to measure what it moves (A = 158 + 161). */
    val seedRow: Boolean = true,
    /** Settle twice as long (about 110 h): tells "dark until a window ends" from "never converges". */
    val longSettle: Boolean = false,
    /** Emulates iOS's G2 at the caller: when our own declaration is confirmed, we re-seal our unacked DMs too. */
    val declarerReseal: Boolean = false,
    /** Scales how often the seeded scheduler wipes a phone (1.0: about three wipes per phone in 300 actions). */
    val wipeRate: Double = 1.0,
    /**
     * Revision 70: prekeys rotate every this long on the phone's clock, as the port's `IdentityKeyStore.rotatePrekeyIfDue`
     * does, and the seeded scheduler's own rotations stand down. Null (scripts): only an [Act.Rotate] or a restore rotates.
     */
    val prekeyPeriodMs: Long? = null,
    /**
     * A control for revision 68's carriers: they age a frame by the true time of its seal instead of its `sentAt` (the
     * sender's clock), and a DM's original time by its first seal's. It tells what a sender's clock behind costs apart from
     * the traveling re-send and the batches.
     */
    val carriersOnTrueTime: Boolean = false,
)

internal sealed interface Act {
    val sub: Long

    data class Write(
        val side: Int,
        override val sub: Long,
    ) : Act

    data class Elapse(
        val ms: Long,
        override val sub: Long,
    ) : Act

    data class Early(
        val k: Int,
        override val sub: Long,
    ) : Act

    data class Pull(
        val side: Int,
        override val sub: Long,
    ) : Act

    data class Wipe(
        val side: Int,
        val kind: WipeKind,
        override val sub: Long,
    ) : Act

    data class Skew(
        val side: Int,
        val ms: Long,
        override val sub: Long,
    ) : Act

    data class Rotate(
        val side: Int,
        override val sub: Long,
    ) : Act

    data class Pin(
        val side: Int,
        override val sub: Long,
    ) : Act

    /** An on-demand reset: a declared loss with no state lost (§6). */
    data class Reset(
        val side: Int,
        override val sub: Long,
    ) : Act

    /**
     * Scripted only: deliver to [side] the [nth] frame (0-based) that [from] sealed matching [sel], by radio, or over the
     * relay if [side] subscribes to a scope it was posted in.
     */
    data class Fetch(
        val side: Int,
        val from: Int,
        val sel: Sel,
        val nth: Int = 0,
        val relay: Boolean = false,
        override val sub: Long = 0,
    ) : Act

    /** Scripted only: deliver to [side] every frame sealed for it since the latest wipe of either phone, in seal order. */
    data class FlushRecent(
        val side: Int,
        override val sub: Long = 0,
    ) : Act

    /** Scripted only: a settle step that delivers nothing, so a script can read the state mid-way. */
    data class Check(
        val label: String,
        val assertion: (SessionSetWorld) -> String?,
        override val sub: Long = 0,
    ) : Act
}

/** Which frames an [Act.Fetch] counts. */
internal enum class Sel { ANY, INIT, FLAGGED, UNFLAGGED_INIT, NO_INIT, DM, ACK, RESET, LAST }

internal interface TraceRecorder {
    /** A committed core input; [before] is the set it applied to, and [facts] an arriving init's own fields. */
    fun record(
        phone: Int,
        event: SessionEvent,
        before: PeerSessions,
        step: SessionStep,
        ctx: SendContext,
        send: SendChoice,
        facts: InitFacts?,
    )

    /** This phone lost its state (revision 17): [kind] is `restore`, `reinstall` or `onDemand`. */
    fun stateLoss(
        phone: Int,
        kind: String,
        now: Long,
    )

    fun entered(
        phone: Int,
        rows: List<MigratedSession>,
        set: PeerSessions,
        now: Long,
        stateLost: Boolean,
        lastResetSentAt: Long?,
    )
}

/**
 * A reader of a run ([SessionSetWorld]'s `observer`), called at each [WorldPoint]. It reads the world and its phones and
 * changes nothing: it draws nothing from the run's stream, records nothing, and keeps whatever it tallies in its own
 * state, keyed by values, never by a world object, so a run with an observer is the run without one.
 */
internal fun interface WorldObserver {
    fun observe(
        world: SessionSetWorld,
        point: WorldPoint,
    )
}

/** Where a run stands when its [WorldObserver] is called. */
internal sealed interface WorldPoint {
    /** An action ran ([SessionSetWorld.perform]), with every change it set off. */
    class Acted(
        val act: Act,
    ) : WorldPoint

    /** [frame] reached its recipient, and every open, add and replay it set off is done. */
    class Delivered(
        val frame: Frame,
    ) : WorldPoint

    /** Phone [side]'s core committed [event], outside a tick. */
    class Stepped(
        val side: Int,
        val event: SessionEvent,
    ) : WorldPoint

    /** Both phones ticked at the same instant. */
    data object Ticked : WorldPoint
}

/**
 * What an arriving init's trace step names beyond the core's input (revision 17): its frame, whether its prekeys were
 * held (an init that isn't derivable never reaches the core: it is an [SessionEvent.Undecryptable]), whether the peer's
 * identity is pinned, and whether this phone answered the init before (the (d) record).
 */
internal data class InitFacts(
    val frameId: Int,
    val derivable: Boolean,
    val peerPinned: Boolean,
    val answeredBefore: Boolean,
)

/** A session's shared identity: what both phones derive the same root from. Compared by reference. */
internal class Root(
    val eph: ByteArray,
    val tag: Long,
    val starter: Int,
    val kind: Kind,
    /** The init's `at`: the starter's clock when it minted the init. */
    val at: Long,
) {
    /** The session's id (revision 5, G1): root-derived, the same on both sides. */
    val id: SessionId = SessionId.ofRootTag(tag)

    /** The ephemeral's hash: the alias an init is matched by first. */
    val alias: SessionId = SessionId.ofEphemeral(eph)

    override fun toString(): String = "${id.toString().take(8)}${if (kind == Kind.POST_QUANTUM) "q" else "c"}"
}

internal class InitInfo(
    val root: Root,
    val flagged: Boolean,
    val at: Long,
    val spk: Int,
    val kem: Int?,
)

internal sealed interface Content {
    /**
     * A DM. [sentAt] is its original send time (the sender's clock when it was written), sealed inside the content
     * (revision 68's one sealed field): every re-seal carries it, while the frame's own `sentAt` is the re-seal's.
     */
    data class Dm(
        val msg: Int,
        val sentAt: Long,
    ) : Content

    data class Ack(
        val msg: Int,
    ) : Content

    /** `CTL_SESSION_RESET`, the content of a declared loss (§6). */
    data object Reset : Content
}

internal class Frame(
    val fid: Int,
    val from: Int,
    val to: Int,
    val root: Root,
    val init: InitInfo?,
    val se: Int,
    val ek: Int,
    val pe: Int,
    val peKey: Int,
    val n: Int,
    val signed: Boolean,
    val content: Content,
    val sealedAt: Long,
    /**
     * The sender's clock at this seal: the envelope's `sentAt`, a re-seal's own (revision 68: a re-send travels on a fresh
     * stamp). Every carrier ages the frame by it, and the core reads it ([SessionEvent.FrameOpened.sentAt]).
     */
    val sentClock: Long,
    /**
     * Whether the sender had opened, under this session, a frame its peer sealed after the peer's last wipe: only a frame
     * sealed without that knowledge may rest on an epoch the receiver lost (P1's exemption).
     */
    val senderSawPostWipe: Boolean = false,
    /** Radio copies the scheduler gave it (P5's scheduler-loss exemption reads it). */
    var radioCopies: Int = 0,
) {
    /**
     * Whether the receiver could have opened it when it was sealed (contract revision 16): it held the frame's session and
     * epoch, or the frame carries an init its held prekeys open. Only a re-seal that would have opened lets the network's
     * non-delivery excuse a DM.
     */
    var wouldOpenAtSeal = false

    /**
     * Whether the receiver could have opened it at any moment while a copy was live (revision 20): at the seal, or at any
     * change of the receiver's state inside the relay posting's 48 h. Non-delivery excuses a DM only through such a re-seal.
     */
    var wouldOpenWhileLive = false

    /**
     * A DM re-seal from a pass run without a loss (an overtaken, stale or lock-refused flagged init's): property 5 counts
     * it as covering its DM only if it could have opened ([wouldOpenWhileLive], revision 63).
     */
    var resealWithoutLoss = false

    /** The first frame its sender sealed carrying its init: the one that minted it, a declaration's own (revision 154). */
    var mintsInit = false

    /** The relay scopes it was posted to (§11), and whether the receiver subscribed to one of them when it was sealed. */
    var scopes: List<String> = emptyList()
    var subscribedAtSeal = false

    /** Whether the spool took its postings: a frame already past `sentAt` plus the spool's TTL is refused (dead on arrival). */
    var posted = false

    /**
     * A carrier refused it for its sender's stamp (revision 70): custody's copies past `sentAt` plus 24 h or more than 5 min
     * ahead, or a push past `sentAt` plus 48 h. [stampRefusedCopies] counts the radio copies custody refused.
     */
    var carrierAged = false
    var stampRefusedCopies = 0

    /** A carrier refused it though the DM's original time would have passed: the clock stepped since the DM. */
    var agedByFreshStamp = false

    /** Its `sentAt` is the DM's original time (revision 80: a classical frame, or a first send inside the skew bound). */
    var keptOriginal = false

    /**
     * Its first arrival came through a carrier that ages it (custody's re-serve or the spool) after the DM's original time
     * plus that carrier's TTL: only revision 68's fresh stamp carried it.
     */
    var traveled = false

    override fun toString(): String =
        "f$fid ${"ab"[from]}→${"ab"[to]} $root se=$se n=$n pe=$pe${if (init != null) " init" + (if (init.flagged) "!" else "") else ""} $content"
}

internal enum class Opened { OPENED, CONSUMED, AEAD_FAIL, EPOCH_GONE }

/** One phone's crypto for one session it holds. */
internal class SymSession(
    val root: Root,
    val weStarted: Boolean,
) {
    var sendSe = 0
    var sendEk = 0
    var sendN = 0
    var sendPe = 0
    var sendPeKey = 0
    var peerBaseSe = 0
    var peerBaseKey = 0

    /** The latest true-time seal of a peer frame opened under this session. */
    var lastPeerFrameSealedAt = Long.MIN_VALUE

    /** Our epoch keys under this session, by number (per-session local epochs, contract §10's schema). */
    val local = HashMap<Int, Int>()

    /** The peer's epochs we derived, keyed (number, key); read by number alone unless [ModelConfig.ekRows]. */
    val chains = HashMap<Pair<Int, Int>, Chain>()

    class Chain(
        val ek: Int,
        var next: Int,
    ) {
        /** Skipped indices still held, each with the epoch key whose chain they came from. */
        val skipped = HashSet<Int>()
    }
}

internal class Posting(
    val frame: Frame,
    val postedAt: Long,
)

internal class Copy(
    val frame: Frame,
    val due: Long,
    val seq: Int,
)

internal class Failure(
    val property: String,
    val detail: String,
    val atAction: Int,
) {
    override fun toString(): String = "$property at action $atAction: $detail"
}

/**
 * One relay-unit rule's tally over a run or a sweep ([RelayUnitObserver]): readings with both phones holding a session,
 * those whose units shared none while the phones held one in common, those with none in common, the stretches of each,
 * and each count by its stretch's cause (tight tags; disjoint readings also under the loose ones).
 */
internal class UnitTally {
    var checks = 0L
    var disjoint = 0L
    var unreachable = 0L
    var disjointStretches = 0
    var unreachableStretches = 0

    /** Disjoint readings whose anchors differ while each phone holds both, whatever their stretch's cause. */
    var disjointAddOrder = 0L
    val disjointBy = sortedMapOf<String, Int>()
    val disjointByLoose = sortedMapOf<String, Int>()
    val unreachableBy = sortedMapOf<String, Int>()

    fun merge(o: UnitTally) {
        checks += o.checks
        disjoint += o.disjoint
        unreachable += o.unreachable
        disjointStretches += o.disjointStretches
        unreachableStretches += o.unreachableStretches
        disjointAddOrder += o.disjointAddOrder
        o.disjointBy.forEach { (k, v) -> disjointBy.merge(k, v, Int::plus) }
        o.disjointByLoose.forEach { (k, v) -> disjointByLoose.merge(k, v, Int::plus) }
        o.unreachableBy.forEach { (k, v) -> unreachableBy.merge(k, v, Int::plus) }
    }
}

internal class ModelStats {
    var framesSealed = 0
    var framesDelivered = 0
    var trialFrames = 0
    var aeadAttempts = 0L
    var maxAeadAttempts = 0
    var dhAttempts = 0L
    var maxDhAttempts = 0
    var adds = 0
    var drops = 0
    var lossesDeclared = 0
    var lossesDeclaredFalse = 0
    var lossesHeard = 0

    /** DMs sealed again, across every batch of every run. */
    var reseals = 0

    // Revision 68's runs (§6, "How a re-seal runs"): each re-seal the core asks for starts one, replacing one still going.
    // A batch seals the run's newest 50 unacked DMs it hasn't sealed yet; the next goes at the first pass after a ✓✓ for
    // any DM of the last. Batches count the non-empty ones; a run's DMs are every batch's.
    var resealRuns = 0

    /** Runs that found nothing unacked: they end at once, with no batch. */
    var resealRunsEmpty = 0
    var resealBatches = 0
    var maxResealBatch = 0
    var maxBatchesPerRun = 0
    var maxResealRun = 0
    var resealRunsEnded = 0
    var resealRunsReplaced = 0
    var resealRunsWiped = 0
    var resealRunsOpenAtEnd = 0
    var resealRunsRestarted = 0

    /** Runs that closed (replaced, wiped or still open once settled) with DMs left unsealed: the ✓✓ gate held them. */
    var resealRunsGated = 0

    // dmgw's second pass (revision 69): a batch's ids whose latest copy's `sentAt` was inside custody's 24 h plus 5 min,
    // sealed once more 11 min later if still unacked. Passes that sealed something, the DMs they sealed, the ids the
    // filter left out at the batch, and pending passes a new run, a restart or a wipe dropped.
    var secondPasses = 0
    var secondPassDms = 0
    var secondPassSkipped = 0
    var secondPassDropped = 0

    /** Revision 69's exact copy: a DUPLICATE of an opened DM that drew its ✓✓ again, once per (id, send session). */
    var exactReanswers = 0
    var exactReanswersRefused = 0

    // Revision 68's and 70's carriers: radio copies custody refused as past `sentAt` plus 24 h (a radio copy falls due inside
    // 24 h of its seal, so each is a sender's clock behind) or as more than 5 min ahead, and pushes the spool's pusher refused.
    // Traveled: first arrivals only the fresh stamp carried (the DM's original time was past the carrier's TTL), and DMs
    // that opened only so.
    var custodyAged = 0
    var custodyFuture = 0
    var spoolRefused = 0

    // Revision 70's §13 edge, counted apart: P5 DMs whose every copy that could have opened was refused by a carrier for its
    // sender's stamp with no live path carrying one (and of them, those a fresh stamp cost), and SETTLE failures of a
    // relay-only pair whose last drain's frames every carrier refused so. Prekey rotations at the port's period.
    var p5ClockEdge = 0
    var p5ClockEdgeFresh = 0

    /** P5 failures outside the edge with a re-seal a carrier refused though the DM's original time would have passed. */
    var p5FreshStamp = 0

    /** P5 failures outside it whose radio copies custody refused for the stamp and whose posting was never pulled. */
    var p5StampThenNetwork = 0

    // Revision 78: P1 frames under a session its sealer added as a vacuous heard loss from a declaration the peer had left
    // (§13's edge A), reported apart. Revision 77: FSR §7's counts of three that gave the core OweUnreadable.
    var p1EdgeA = 0
    var oweUnreadable = 0

    // Revision 84: §13's S2, an unflagged init older than a held heard loss from its sender added live (the class, kept
    // apart and 0 under (e′)), and the adds (e′) made receive-only.
    var s2AddedLive = 0
    var ePrimeReceiveOnly = 0
    var settleClockEdge = 0
    var prekeyRotations = 0

    /** Of those, re-seal copies the DM's original time would have kept alive (the clock stepped back since the DM). */
    var agedByFreshStamp = 0
    var traveledCustody = 0
    var traveledSpool = 0
    var dmsOnlyByTravel = 0
    var maxSetSize = 0
    var p5KnownEdge = 0
    var p5ResealUndelivered = 0
    var p5Strand11 = 0
    var p1StaleBaseExempt = 0

    // Revision 63's counts: the 6 h floor held by a stamp ahead of the clock ([SessionSet.floorHeldAhead], before each
    // applied event; a count seam for one rerun, which reads 0 once the core reads such a stamp as ended, revision 65 §8),
    // and how long the burst bound held each deferred re-seal (true time, from the deferral to the
    // re-seal), with those a wipe dropped and those still deferred once the run settled.
    var floorHeldAhead = 0
    var deferredReseals = 0
    var deferredHoldMs = 0L
    var maxDeferredHoldMs = 0L
    var deferredOver1h = 0
    var deferredOver1hMs = 0L
    var deferredLostToWipe = 0
    var deferredOpenAtEnd = 0

    // The scheduler as it ran (revision 18's question): run length, wipe spacing, delivery.
    var runs = 0
    var runMs = 0L
    var actionsMs = 0L
    var wipes = 0
    val wipeGaps = ArrayList<Long>()
    var wipesWithin6hOwn = 0
    var wipesWithin24hOwn = 0
    var wipesWithin6hPeer = 0
    var wipesWithin24hPeer = 0
    var wipesWithin6hEither = 0
    var wipesWithin24hEither = 0
    var framesNeverReached = 0

    // Revision 18's Q-b: DMs no copy of which ever reached the peer, outside P5, and those with no seal it could open.
    var dmsSealed = 0
    var dmsNeverDelivered = 0
    var dmsNeverDeliveredUnopenable = 0

    // Revision 159: every DM never opened, delivered or not, and P5's DMs whose every delivered copy only the restore
    // anchor carried, under a session the restorer had lost (counted apart, never excused).
    var dmsNeverOpened = 0
    var p5AnchorOnly = 0

    // Stage 3a's relay unit (§11), report only until the anchor is ruled ([RelayUnitObserver]): one tally per rule, by name.
    val units = LinkedHashMap<String, UnitTally>()

    fun merge(o: ModelStats) {
        mergeFramesAndLosses(o)
        mergeReseals(o)
        mergeCarriersAndEdges(o)
        mergeScheduler(o)
        mergeUnits(o)
    }

    /** [merge]: the relay unit's tallies. */
    private fun mergeUnits(o: ModelStats) {
        o.units.forEach { (name, tally) -> units.getOrPut(name) { UnitTally() }.merge(tally) }
    }

    /** [merge]: the frames, trials, adds and losses. */
    private fun mergeFramesAndLosses(o: ModelStats) {
        framesSealed += o.framesSealed
        framesDelivered += o.framesDelivered
        trialFrames += o.trialFrames
        aeadAttempts += o.aeadAttempts
        maxAeadAttempts = maxOf(maxAeadAttempts, o.maxAeadAttempts)
        dhAttempts += o.dhAttempts
        maxDhAttempts = maxOf(maxDhAttempts, o.maxDhAttempts)
        adds += o.adds
        drops += o.drops
        lossesDeclared += o.lossesDeclared
        lossesDeclaredFalse += o.lossesDeclaredFalse
        lossesHeard += o.lossesHeard
    }

    /** [merge]: the re-seal runs, their second passes and the re-answers. */
    private fun mergeReseals(o: ModelStats) {
        reseals += o.reseals
        resealRuns += o.resealRuns
        resealRunsEmpty += o.resealRunsEmpty
        resealBatches += o.resealBatches
        maxResealBatch = maxOf(maxResealBatch, o.maxResealBatch)
        maxBatchesPerRun = maxOf(maxBatchesPerRun, o.maxBatchesPerRun)
        maxResealRun = maxOf(maxResealRun, o.maxResealRun)
        resealRunsEnded += o.resealRunsEnded
        resealRunsReplaced += o.resealRunsReplaced
        resealRunsWiped += o.resealRunsWiped
        resealRunsOpenAtEnd += o.resealRunsOpenAtEnd
        resealRunsRestarted += o.resealRunsRestarted
        resealRunsGated += o.resealRunsGated
        secondPasses += o.secondPasses
        secondPassDms += o.secondPassDms
        secondPassSkipped += o.secondPassSkipped
        secondPassDropped += o.secondPassDropped
        exactReanswers += o.exactReanswers
        exactReanswersRefused += o.exactReanswersRefused
    }

    /** [merge]: the carriers, the counted-apart edges and the P5 causes. */
    private fun mergeCarriersAndEdges(o: ModelStats) {
        custodyAged += o.custodyAged
        custodyFuture += o.custodyFuture
        spoolRefused += o.spoolRefused
        p5ClockEdge += o.p5ClockEdge
        p5ClockEdgeFresh += o.p5ClockEdgeFresh
        p5FreshStamp += o.p5FreshStamp
        p5StampThenNetwork += o.p5StampThenNetwork
        p1EdgeA += o.p1EdgeA
        oweUnreadable += o.oweUnreadable
        s2AddedLive += o.s2AddedLive
        ePrimeReceiveOnly += o.ePrimeReceiveOnly
        settleClockEdge += o.settleClockEdge
        prekeyRotations += o.prekeyRotations
        agedByFreshStamp += o.agedByFreshStamp
        traveledCustody += o.traveledCustody
        traveledSpool += o.traveledSpool
        dmsOnlyByTravel += o.dmsOnlyByTravel
        maxSetSize = maxOf(maxSetSize, o.maxSetSize)
        p5KnownEdge += o.p5KnownEdge
        p5ResealUndelivered += o.p5ResealUndelivered
        p5Strand11 += o.p5Strand11
    }

    /** [merge]: the scheduler, the wipes, the never-delivered DMs and the deferred re-seals. */
    private fun mergeScheduler(o: ModelStats) {
        runs += o.runs
        runMs += o.runMs
        actionsMs += o.actionsMs
        wipes += o.wipes
        wipeGaps += o.wipeGaps
        wipesWithin6hOwn += o.wipesWithin6hOwn
        wipesWithin24hOwn += o.wipesWithin24hOwn
        wipesWithin6hPeer += o.wipesWithin6hPeer
        wipesWithin24hPeer += o.wipesWithin24hPeer
        wipesWithin6hEither += o.wipesWithin6hEither
        wipesWithin24hEither += o.wipesWithin24hEither
        framesNeverReached += o.framesNeverReached
        dmsSealed += o.dmsSealed
        dmsNeverDelivered += o.dmsNeverDelivered
        dmsNeverDeliveredUnopenable += o.dmsNeverDeliveredUnopenable
        dmsNeverOpened += o.dmsNeverOpened
        p5AnchorOnly += o.p5AnchorOnly
        p1StaleBaseExempt += o.p1StaleBaseExempt
        floorHeldAhead += o.floorHeldAhead
        deferredReseals += o.deferredReseals
        deferredHoldMs += o.deferredHoldMs
        maxDeferredHoldMs = maxOf(maxDeferredHoldMs, o.maxDeferredHoldMs)
        deferredOver1h += o.deferredOver1h
        deferredOver1hMs += o.deferredOver1hMs
        deferredLostToWipe += o.deferredLostToWipe
        deferredOpenAtEnd += o.deferredOpenAtEnd
    }
}

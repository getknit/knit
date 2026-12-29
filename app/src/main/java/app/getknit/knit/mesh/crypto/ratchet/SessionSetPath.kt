package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.mesh.crypto.ratchet.set.DropReason
import app.getknit.knit.mesh.crypto.ratchet.set.Kind
import app.getknit.knit.mesh.crypto.ratchet.set.LockRules
import app.getknit.knit.mesh.crypto.ratchet.set.MigratedSession
import app.getknit.knit.mesh.crypto.ratchet.set.PeerSessions
import app.getknit.knit.mesh.crypto.ratchet.set.Prekeys
import app.getknit.knit.mesh.crypto.ratchet.set.RefusalReason
import app.getknit.knit.mesh.crypto.ratchet.set.SendChoice
import app.getknit.knit.mesh.crypto.ratchet.set.SendContext
import app.getknit.knit.mesh.crypto.ratchet.set.SendRules
import app.getknit.knit.mesh.crypto.ratchet.set.Session
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.ratchet.set.SessionSet
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import app.getknit.knit.mesh.crypto.ratchet.set.SessionStep
import app.getknit.knit.mesh.crypto.ratchet.set.TrialOutcome
import app.getknit.knit.mesh.crypto.ratchet.set.TrialVerdict
import app.getknit.knit.mesh.crypto.ratchet.set.isResealRun
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.RatchetHeader
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest

/**
 * The key state of one set session as the engine reads it ([RatchetEngine.openSession]): [keys] under the role and kind
 * the core's [session] holds, with no previous root (each session is its own active root, contract §4).
 */
internal fun stateOf(
    peerId: String,
    session: Session,
    keys: SessionKeys,
): RatchetEngine.SessionState =
    RatchetEngine.SessionState(
        peerId = peerId,
        confirmed = keys.confirmed,
        weAreInitiator = session.ours,
        root = keys.root,
        establishedAt = session.initAt ?: 0L,
        initEphPub = keys.initEphPub,
        initPkid = keys.initPkid,
        peerInitEphPub = keys.peerInitEphPub,
        peerBasePub = keys.peerBasePub,
        peerBaseEpoch = keys.peerBaseEpoch,
        sendEpoch = keys.sendEpoch,
        sendEpochPub = keys.sendEpochPub,
        sendChainKey = keys.sendChainKey,
        sendCount = keys.sendCount,
        sendEpochStartedAt = keys.sendEpochStartedAt,
        sendEpochBaseEpoch = keys.sendEpochBaseEpoch,
        sendEpochExport = keys.sendEpochExport,
        highestPeAcked = keys.highestPeAcked,
        rootIsPq = session.kind == Kind.POST_QUANTUM,
        initKpkid = keys.initKpkid,
        initKct = keys.initKct,
    )

/** [stateOf]'s inverse: the key fields of [state], which an open or a migration produced. */
internal fun keysOf(state: RatchetEngine.SessionState): SessionKeys =
    SessionKeys(
        root = state.root,
        confirmed = state.confirmed,
        initEphPub = state.initEphPub,
        initPkid = state.initPkid,
        initKpkid = state.initKpkid,
        initKct = state.initKct,
        peerInitEphPub = state.peerInitEphPub,
        peerBasePub = state.peerBasePub,
        peerBaseEpoch = state.peerBaseEpoch,
        sendEpoch = state.sendEpoch,
        sendEpochPub = state.sendEpochPub,
        sendChainKey = state.sendChainKey,
        sendCount = state.sendCount,
        sendEpochStartedAt = state.sendEpochStartedAt,
        sendEpochBaseEpoch = state.sendEpochBaseEpoch,
        sendEpochExport = state.sendEpochExport,
        highestPeAcked = state.highestPeAcked,
    )

/**
 * The core keys a frame by a `Long` (`SessionEvent.Undecryptable.frameId`, `DowngradeRefused.frameId`); the mesh by a
 * string id. The first eight bytes of its SHA-256, so the key is the same across a restart and on every path that
 * reaches the core with the same id: the core's heuristic and lock records persist (revision 31).
 */
internal fun frameKey(frameId: String): Long =
    ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(frameId.toByteArray(Charsets.UTF_8)), 0, Long.SIZE_BYTES).long

/** [SessionId.ofEphemeral] of [eph], or null when it is not an X25519 public key's 32 bytes (a bad header). */
internal fun aliasOf(eph: ByteArray?): SessionId? = eph?.takeIf { it.size == SessionId.EPHEMERAL_SIZE }?.let(SessionId::ofEphemeral)

/**
 * §10's entry, pure: the §7 row becomes the set (knit-pair contract `session-set` §10, revisions 2, 5, 11, 24 and 34).
 * The root is a session, live when confirmed or the peer's, pending when it is our unconfirmed init (with the prekeys it
 * names, so §5 can judge its candidacy); a previous root that still drains is a receive-only session dropped at its
 * expiry. Each takes §2's root-derived id and the alias of the ephemeral its row still holds: ours while our init rides,
 * the peer's only while we hold the root as its responder. A race winner's `peerInitEphPub` is the loser's init, never
 * the root's, so it names nothing here: an alias that names another session would make that init's re-serves "held".
 */
internal object SessionSetEntry {
    /**
     * The migrated record, the ids §10 copies the classical local epochs into (each its own copy, revision 34), and the
     * receive row that takes its fingerprint from `peerBasePub` (revision 24); every other migrated row keeps
     * [RatchetEngine.ANY_EK].
     */
    class Entry(
        val record: SessionSetRecord,
        val migratedIds: List<SessionId>,
        val stamp: FingerprintStamp?,
    )

    /** The `ratchet_recv_epochs` row at [epoch] under [rootTag] whose fingerprint becomes [fingerprint] at entry. */
    class FingerprintStamp(
        val rootTag: Long,
        val epoch: Int,
        val fingerprint: ByteArray,
    )

    /**
     * Builds the entry from [state] (null: no §7 row, so the set starts empty) at [now]. [stateLost]: this phone lost its
     * state toward the peer outside the set (a restore whose reset waits, or a lost database key), which starts §6's
     * standing (revision 4). The 6 h floor carries from the newer of the row's two reset stamps (revision 11).
     * [ownResetDeclares] false (a lost key's state loss, revision 183): our own unconfirmed classical session migrates
     * plain, never as the declared one, so the state loss stays owed and is minted as v4.
     */
    fun of(
        state: RatchetEngine.SessionState?,
        now: Long,
        stateLost: Boolean,
        ownResetDeclares: Boolean = true,
    ): Entry {
        if (state == null) {
            return Entry(SessionSetRecord(SessionSet.migrate(emptyList(), now, stateLost = stateLost), emptyMap(), now), emptyList(), null)
        }
        val currentTag = RatchetCrypto.rootTag(state.root)
        val pending = state.weAreInitiator && !state.confirmed
        val rows =
            mutableListOf(
                MigratedSession(
                    rootTag = currentTag,
                    kind = if (state.rootIsPq) Kind.POST_QUANTUM else Kind.CLASSICAL,
                    ours = state.weAreInitiator,
                    pending = pending,
                    at = state.establishedAt,
                    expiresAt = null,
                    prekeys = if (pending) Prekeys(state.initPkid, state.initKpkid) else null,
                    alias = aliasOf(if (state.weAreInitiator) state.initEphPub else state.peerInitEphPub),
                    // Revisions 41 and 47: our own unconfirmed init migrates as the declared session, standing, when the
                    // row marks it a reset — a previous root drains behind it, or the restore hold marks a state loss (a
                    // restored phone's first init is its declaration, with no previous root). A plain first contact never.
                    // Under a lost key's state loss (revision 183) a classical one never: the peer's lock refused it.
                    flagged = (RatchetSessions.pendingResetInit(state) != null || stateLost) && (ownResetDeclares || state.rootIsPq),
                ),
            )
        val prevRoot = state.prevRoot?.takeIf { state.prevRootExpiresAt > now }
        if (prevRoot != null) {
            rows +=
                MigratedSession(
                    rootTag = RatchetCrypto.rootTag(prevRoot),
                    kind = if (state.prevRootIsPq) Kind.POST_QUANTUM else Kind.CLASSICAL,
                    ours = state.prevRootWeAreInitiator,
                    pending = false,
                    at = null,
                    expiresAt = state.prevRootExpiresAt,
                )
        }
        val set =
            SessionSet.migrate(
                rows,
                now,
                stateLost = stateLost,
                lastUnreadableResetAt = state.lastUnreadableResetAt.takeIf { it > 0L },
                lastResetSentAt = state.lastResetSentAt.takeIf { it > 0L },
            )
        val keys =
            set.sessions.associate { s ->
                s.id to if (s.rootTag == currentTag) keysOf(state) else SessionKeys(root = checkNotNull(prevRoot), confirmed = true)
            }
        val stamp =
            state.peerBasePub
                ?.takeIf { state.peerBaseEpoch >= 1 && set.sessions.any { s -> s.rootTag == currentTag } }
                ?.let { FingerprintStamp(currentTag, state.peerBaseEpoch, it.copyOf()) }
        return Entry(SessionSetRecord(set, keys, enteredAt = now), set.sessions.map { it.id }, stamp)
    }
}

/** One set trial's answer (contract §4): the frame opened under one session, or every trial failed. */
internal sealed interface SetAttempt {
    val outcome: RatchetEngine.OpenOutcome

    /**
     * Opened under [sessionId]. [step] is the core's after the frame (an add's step folded in before the open's, §3 then
     * §4), [keys] every held session's key state after it, naming exactly the step's sessions. [supersededBy]: the
     * header's `pe` when this open may stamp §2's supersession ([SessionSetStore.markSetLocalEpochsSuperseded]): `pe ≥ 1`
     * on a frame whose `ek` is the era of the row it opened on (a fresh derivation, or an exact fingerprint), never a
     * migrated row's unknown one.
     */
    class Opened(
        override val outcome: RatchetEngine.OpenOutcome.Opened,
        val sessionId: SessionId,
        val step: SessionStep,
        val keys: Map<SessionId, SessionKeys>,
        val supersededBy: Int?,
        val addedPq: Boolean,
    ) : SetAttempt

    /**
     * Nothing opened it. [failure] is the core event this failure feeds, null where none counts here (an unsigned frame,
     * a bad header); only a commit applies it ([RatchetSessions.commitSetFailure]).
     */
    class Failed(
        override val outcome: RatchetEngine.OpenOutcome.Failed,
        val failure: SessionEvent?,
        /**
         * Revision 48: at entry, the frame's v4 init is one (d) treats as dropped (answered before a wipe), it derives with
         * the surviving prekeys, and its frame passed its AEAD on a scratch state never written. It counts as opened for
         * entry: the peer enters (carrying the state loss when one is marked); (d) still adds nothing and the frame isn't
         * delivered.
         */
        val answeredEntry: Boolean = false,
    ) : SetAttempt
}

/**
 * §3's gate and §4's trial for one frame of a set peer (knit-pair contract `session-set`, ADR 2026-12.p57z), reading the
 * store and writing nothing: the facade runs it lock-free for the peek and again under the lock for the commit, and only
 * the commit applies [SetAttempt]'s step. Each held session is opened on its own ([RatchetEngine.openSession]) with the
 * receive rows whose fingerprint is the header's `ek` or the sentinel, exact first (§4, revision 34).
 */
internal class SetOpener(
    private val engine: RatchetEngine,
    private val store: RatchetStore,
    private val setStore: SessionSetStore,
    private val dhIdentityPriv: () -> ByteArray,
) {
    /** One frame's inputs beside the record: what [RatchetSessions] already holds for the classical open. */
    class Frame(
        val selfNodeId: String,
        val peerId: String,
        val peerIkPub: ByteArray,
        val header: RatchetEngine.FrameHeader,
        val nonce: ByteArray?,
        val ct: ByteArray,
        val aad: ByteArray,
        val now: Long,
        val sentAt: Long?,
        val frameId: String?,
        val signed: Boolean,
        val peerLocked: Boolean,
        val ctx: SendContext,
        val spkPrivFor: (Int) -> ByteArray?,
        val kemSecret: ByteArray?,
    )

    @Suppress("ReturnCount") // §3's matching ladder: held by alias, held or dropped by root id, or a new init
    suspend fun attempt(
        record: SessionSetRecord,
        stamp: SessionSetEntry.FingerprintStamp?,
        f: Frame,
        // §10's entry is pending on this frame: an answered init may then count as opened ([answeredForEntry]).
        entering: Boolean = false,
    ): SetAttempt {
        val set = record.set
        val init = f.header.init ?: return trialAll(record, stamp, f)
        val alias = aliasOf(init.eph) ?: return SetAttempt.Failed(RatchetEngine.OpenOutcome.Failed.BAD_HEADER, null)
        val flagged = f.header.flags and RatchetHeader.FLAG_RESET != 0
        set.named(alias)?.let { return openNamed(record, stamp, f, it.id) }
        if (set.isDropped(alias)) {
            val answered = set.dropped.firstOrNull { it.names(alias) }?.reason == DropReason.ANSWERED
            if (entering && answered && answeredForEntry(f, init)) {
                return failed(f, RatchetEngine.OpenOutcome.Failed.NO_SESSION, alias).let {
                    SetAttempt.Failed(it.outcome, it.failure, answeredEntry = true)
                }
            }
            return failed(f, RatchetEngine.OpenOutcome.Failed.NO_SESSION, alias)
        }
        val kind = if (init.pq != null) Kind.POST_QUANTUM else Kind.CLASSICAL
        // Matching before the lock (§3, revision 45): only an init that names neither a held nor a dropped session, by
        // alias or by root id, meets the lock, which the core's `InitArrived` applies to adding.
        return addOrRefuse(record, stamp, f, init, alias, kind, flagged)
    }

    /**
     * §3 for an init whose alias names nothing: derive its root, open under the held or dropped session its root id
     * names, else ask the core to add it — or refuse it unsigned, or locked (a classical init from a locked peer, keyed by
     * its root-derived id, revision 45) — and open the frame under the new session. The add commits only with the frame
     * that opened under it (§10, revision 24). Deriving first costs one key agreement per refused init, which revision 45
     * accepts so a migrated previous root with no alias keeps opening its peer's re-served classical frames.
     *
     * An init we can't derive for want of a key (our prekey for its `pkid`, or its KEM prekey, gone) is `EPOCH_GONE`, named
     * by its alias. One whose key agreement throws (a low-order ephemeral) counts nothing, rejected like `BAD_HEADER`
     * (revision 43): it is malformed, not evidence of a missing session.
     */
    @Suppress("LongParameterList", "ReturnCount") // the attempt's own inputs; each refusal is its own early return
    private suspend fun addOrRefuse(
        record: SessionSetRecord,
        stamp: SessionSetEntry.FingerprintStamp?,
        f: Frame,
        init: RatchetEngine.InitPayload,
        alias: SessionId,
        kind: Kind,
        flagged: Boolean,
    ): SetAttempt {
        val set = record.set
        val spkPriv = f.spkPrivFor(init.pkid)
        if (spkPriv == null ||
            (init.pq != null && f.kemSecret == null)
        ) {
            return failed(f, RatchetEngine.OpenOutcome.Failed.EPOCH_GONE, alias)
        }
        val root =
            try {
                engine.rootOf(init, dhIdentityPriv(), f.peerIkPub, spkPriv, f.kemSecret)
            } catch (_: GeneralSecurityException) {
                null
            } ?: return SetAttempt.Failed(RatchetEngine.OpenOutcome.Failed.BAD_HEADER, null)
        val rootTag = RatchetCrypto.rootTag(root)
        val id = SessionId.ofRootTag(rootTag)
        if (set.session(id) != null) return openNamed(record, stamp, f, id)
        if (set.isDropped(id)) return failed(f, RatchetEngine.OpenOutcome.Failed.NO_SESSION, id)
        val arrived = SessionEvent.InitArrived(alias, kind, flagged, init.at, f.signed, f.peerLocked, rootTag, f.now)
        val added = SessionSet.step(set, arrived, f.ctx)
        val state = added.effects.filterIsInstance<SessionEffect.Added>().firstOrNull { it.id == id }
        if (state == null) {
            // Refused (unsigned or locked): the frame opens under nothing; a refusal with effects commits on its own.
            val locked = added.effects.any { it is SessionEffect.Refused && it.reason == RefusalReason.LOCK }
            val outcome = if (locked) RatchetEngine.OpenOutcome.Failed.DOWNGRADE_REFUSED else RatchetEngine.OpenOutcome.Failed.NO_SESSION
            return SetAttempt.Failed(outcome, arrived.takeIf { f.signed && locked })
        }
        val fresh =
            RatchetEngine.SessionState(
                peerId = f.peerId,
                confirmed = true,
                weAreInitiator = false,
                root = root,
                establishedAt = init.at,
                peerInitEphPub = init.eph.copyOf(),
                rootIsPq = init.pq != null,
            )
        val opened = openUnder(f, id, fresh, stamp = null)
        if (opened !is RatchetEngine.OpenOutcome.Opened) {
            // Underived or broken: nothing is added (an add commits with the frame that opened under it, §10 rev 24).
            return failed(f, opened as RatchetEngine.OpenOutcome.Failed, alias)
        }
        val keys = record.keys + (id to keysOf(opened.delta.session))
        return finish(record.copyWith(added.set, keys), f, id, opened, priorEffects = added.effects, addedPq = init.pq != null)
    }

    /**
     * Revision 48: whether an answered init's frame would open — derived with the surviving prekeys and opened on a
     * scratch responder state that nothing writes ([openUnder] reads only). A throwing key agreement, a missing prekey or
     * a failed AEAD is no.
     */
    private suspend fun answeredForEntry(
        f: Frame,
        init: RatchetEngine.InitPayload,
    ): Boolean {
        if (init.pq == null) return false
        val spkPriv = f.spkPrivFor(init.pkid) ?: return false
        val root =
            try {
                engine.rootOf(init, dhIdentityPriv(), f.peerIkPub, spkPriv, f.kemSecret)
            } catch (_: GeneralSecurityException) {
                null
            } ?: return false
        val scratch =
            RatchetEngine.SessionState(
                peerId = f.peerId,
                confirmed = true,
                weAreInitiator = false,
                root = root,
                establishedAt = init.at,
                peerInitEphPub = init.eph.copyOf(),
                rootIsPq = true,
            )
        return openUnder(f, SessionId.ofRootTag(RatchetCrypto.rootTag(root)), scratch, stamp = null) is RatchetEngine.OpenOutcome.Opened
    }

    /** §4: a frame with no init, tried against each held session in [SessionSet.trialOrder], at most the cap. */
    private suspend fun trialAll(
        record: SessionSetRecord,
        stamp: SessionSetEntry.FingerprintStamp?,
        f: Frame,
    ): SetAttempt {
        val outcomes = mutableListOf<RatchetEngine.OpenOutcome.Failed>()
        val held = SessionSet.trialOrder(record.set, f.ctx).mapNotNull { id -> record.set.session(id)?.let { it to record.keys[id] } }
        for ((session, keys) in held) {
            keys ?: continue
            when (val o = openUnder(f, session.id, stateOf(f.peerId, session, keys), stamp)) {
                is RatchetEngine.OpenOutcome.Opened -> return finish(record, f, session.id, o, priorEffects = emptyList(), addedPq = false)
                is RatchetEngine.OpenOutcome.Failed -> outcomes += o
            }
        }
        val trials = outcomes.map(::trialOutcome).ifEmpty { listOf(TrialOutcome.NO_SESSION) }
        val verdict = verdictOf(SessionSet.combine(trials), outcomes)
        val event = SessionEvent.Undecryptable(frameKey(f.frameId.orEmpty()), trials, names = null, now = f.now)
        return SetAttempt.Failed(verdict, event.takeIf { f.signed && f.frameId != null })
    }

    /** §4: a frame whose init names held session [id] opens under it alone. */
    private suspend fun openNamed(
        record: SessionSetRecord,
        stamp: SessionSetEntry.FingerprintStamp?,
        f: Frame,
        id: SessionId,
    ): SetAttempt {
        val session = checkNotNull(record.set.session(id))
        val keys = record.keys[id] ?: return failed(f, RatchetEngine.OpenOutcome.Failed.NO_SESSION, id)
        return when (val o = openUnder(f, id, stateOf(f.peerId, session, keys), stamp)) {
            is RatchetEngine.OpenOutcome.Opened -> finish(record, f, id, o, priorEffects = emptyList(), addedPq = false)
            is RatchetEngine.OpenOutcome.Failed -> failed(f, o, id)
        }
    }

    /** A frame naming [names] that opened under nothing: §4's per-session outcome of the one session it names. */
    private fun failed(
        f: Frame,
        outcome: RatchetEngine.OpenOutcome.Failed,
        names: SessionId,
    ): SetAttempt.Failed {
        val event = SessionEvent.Undecryptable(frameKey(f.frameId.orEmpty()), listOf(trialOutcome(outcome)), names, f.now)
        val counts = f.signed && f.frameId != null && outcome != RatchetEngine.OpenOutcome.Failed.BAD_HEADER
        return SetAttempt.Failed(outcome, event.takeIf { counts })
    }

    /**
     * One session's ladder: its fingerprint-matched rows, our epoch for `pe` (the session's own local epochs, §2, then the
     * peer's classical ones in `ratchet_local_epochs`: a root FSR §7 held and evicted can come back as a set session with
     * none copied, and the peer's frames sealed against its §7-era epochs must still open), the prekey for `pe = 0`. A set
     * session's own epochs never shadow a classical one: [SetSealer] numbers each session's first epoch past every classical
     * epoch held for the peer.
     */
    private suspend fun openUnder(
        f: Frame,
        id: SessionId,
        state: RatchetEngine.SessionState,
        stamp: SessionSetEntry.FingerprintStamp?,
    ): RatchetEngine.OpenOutcome {
        val h = f.header
        val tag = RatchetCrypto.rootTag(state.root)
        val rows = stamped(setStore.recvEpochsMatching(f.peerId, h.se, tag, h.ek), stamp, tag, h)
        val skipped = setStore.skippedKeysMatching(f.peerId, h.se, h.n, tag, h.ek)
        val ownBase = if (h.pe >= 1) setStore.setLocalEpochPriv(f.peerId, id, h.pe) ?: store.localEpochPriv(f.peerId, h.pe) else null
        val ctx =
            RatchetEngine.OpenContext(
                selfNodeId = f.selfNodeId,
                peerId = f.peerId,
                session = state,
                recvEpochs = rows,
                skippedMsgKeys = skipped,
                ownBasePriv = ownBase,
                ownIkPriv = dhIdentityPriv(),
                peerIkPub = f.peerIkPub,
                spkPrivForInit = h.init?.let { f.spkPrivFor(it.pkid) },
            )
        return engine.openSession(ctx, h, f.nonce, f.ct, f.aad, f.now)
    }

    /**
     * §10's fingerprint stamp before it is written (revision 24): at entry the receive row at `peerBaseEpoch` under the
     * current root is `peerBasePub`'s, so a frame under another `ek` meets it as absent, and one under that `ek` meets it
     * as exact, rewritten under it.
     */
    private fun stamped(
        rows: List<RatchetEngine.RecvEpoch>,
        stamp: SessionSetEntry.FingerprintStamp?,
        tag: Long,
        h: RatchetEngine.FrameHeader,
    ): List<RatchetEngine.RecvEpoch> {
        if (stamp == null || stamp.rootTag != tag || stamp.epoch != h.se) return rows
        return rows.mapNotNull { row ->
            when {
                row.ekFingerprint.isNotEmpty() -> row
                stamp.fingerprint.contentEquals(h.ek) -> row.copy(ekFingerprint = stamp.fingerprint)
                else -> null
            }
        }
    }

    private fun finish(
        record: SessionSetRecord,
        f: Frame,
        id: SessionId,
        opened: RatchetEngine.OpenOutcome.Opened,
        priorEffects: List<SessionEffect>,
        addedPq: Boolean,
    ): SetAttempt.Opened {
        val delta = opened.delta
        val h = f.header
        // pz9g within the session (§4): only a fresh derivation on which the peer sealed against our epoch confirms.
        val confirms = delta.fresh && h.pe >= 1 && delta.session.confirmed
        val step =
            SessionSet.step(
                record.set,
                SessionEvent.FrameOpened(id, confirms, h.init != null, f.sentAt, f.now),
                f.ctx,
                // Revision 167: a run the frame's own init step fired covers what this open confirms (one port step).
                afterRun = priorEffects.any { it.isResealRun },
            )
        val keys = (record.keys + (id to keysOf(delta.session))).filterKeys { held -> step.set.session(held) != null }
        val exact = delta.fresh || delta.openedFingerprint.contentEquals(h.ek)
        return SetAttempt.Opened(
            outcome = opened,
            sessionId = id,
            step = SessionStep(step.set, priorEffects + step.effects),
            keys = keys,
            supersededBy = h.pe.takeIf { it >= 1 && exact },
            addedPq = addedPq,
        )
    }

    private fun SessionSetRecord.copyWith(
        set: PeerSessions,
        keys: Map<SessionId, SessionKeys>,
    ) = SessionSetRecord(set, keys.filterKeys { held -> set.session(held) != null }, enteredAt, resealGeneration)

    companion object {
        /** §4's combined verdict (revision 2) as the engine failure the caller counts and logs. */
        fun verdictOf(
            verdict: TrialVerdict,
            outcomes: List<RatchetEngine.OpenOutcome.Failed>,
        ): RatchetEngine.OpenOutcome.Failed =
            when (verdict) {
                TrialVerdict.DUPLICATE -> {
                    RatchetEngine.OpenOutcome.Failed.DUPLICATE
                }

                TrialVerdict.BAD_HEADER -> {
                    RatchetEngine.OpenOutcome.Failed.BAD_HEADER
                }

                TrialVerdict.UNDECRYPTABLE -> {
                    outcomes.firstOrNull() ?: RatchetEngine.OpenOutcome.Failed.NO_SESSION
                }

                TrialVerdict.MIXED -> {
                    outcomes.firstOrNull { it != RatchetEngine.OpenOutcome.Failed.BAD_HEADER } ?: RatchetEngine.OpenOutcome.Failed.AEAD_FAIL
                }
            }

        /** An engine failure as §4's per-session outcome. */
        fun trialOutcome(outcome: RatchetEngine.OpenOutcome.Failed): TrialOutcome =
            when (outcome) {
                RatchetEngine.OpenOutcome.Failed.NO_SESSION -> TrialOutcome.NO_SESSION
                RatchetEngine.OpenOutcome.Failed.EPOCH_GONE -> TrialOutcome.EPOCH_GONE
                RatchetEngine.OpenOutcome.Failed.DUPLICATE -> TrialOutcome.CONSUMED
                RatchetEngine.OpenOutcome.Failed.BAD_HEADER -> TrialOutcome.BAD_HEADER
                else -> TrialOutcome.AEAD_FAIL
            }
    }
}

/**
 * §5's seal toward a set peer (knit-pair contract `session-set` §5 and §6; ADR 2026-12.p57z; stage 2, step 3): the core's
 * send decision ([SessionSet.sendSession]) made the seal path. Pure over the record, as [SetOpener] is: the facade runs it
 * under its lock and persists what it returns ([Outcome.record], with [Outcome.Sealed.newEpochs] in the same
 * [SessionSetStore.storeSet]), so a session, its first epoch and the seal's chain step commit together or not at all.
 *
 * Every seal first steps a `Tick` at its instant (§8's D4: a time-driven rule fires at the first input at or after its
 * time), so the choice reads the set as of now: an aged session gone, a retry's owed declaration made. Then:
 *
 * - [SendChoice.Seal]: the frame goes under that session's own key state ([stateOf]), its own send chain and its own
 *   local epochs, and a `Sealed` step touches its age clock (§7). Every frame under our own declared session carries
 *   `FLAG_RESET` while its init rides, from entry on (revision 41), so a follow-up that arrives first can't add it as a
 *   plain init.
 * - [SendChoice.Start]: a v4 init, never a classical one (§1), fed back as `Started` (flagged while a declaration stands or
 *   is owed, which makes it that declaration), and the frame sealed under it. Only toward a peer this phone is ready
 *   toward, consent folded in ([Request.kem], revision 46). A re-send's flagged start is [Outcome.DeclareFirst] instead
 *   (revision 168): a declaration is minted only on a frame id that has never gone out.
 * - [SendChoice.Wait]: nothing; the caller holds an init-carrying frame. [SendChoice.NotSent]: nothing, and the caller
 *   holds nothing either (revision 52). *
 * A set database from before step 3a, whose seals step 2's bridge made on the classical row (so its session keys' send
 * chains lag the row's), is not reconciled here: no installed build ever held v48, and such a database is wiped.
 */
internal class SetSealer(
    private val engine: RatchetEngine,
    private val dhIdentityPriv: () -> ByteArray,
    private val log: (String) -> Unit,
) {
    /**
     * One seal's inputs. [kem] is the peer's KEM prekey while this phone is ready toward it, else null, and [ctx] reads that
     * readiness raw. [consented]: the peer is in the keep set (or not pinned, so nothing binds it), or the frame is the DM
     * the user is sending, toward a peer outside `blockedNodeIds` (revision 170: Android seals that DM before its row
     * exists, so the keep
     * set can't count it yet). Consent folds into readiness for a declaration (revisions 46 and 169): toward a peer outside
     * the keep set no declaration is minted — not [declaration], and not a start the core would flag after the seal's Tick
     * ([withheldByConsent]), which [seal] reads as not ready — while an unflagged start goes as before. [carriesInit]
     * false: a frame that can't carry an init (a confirmed-only frame, an unsigned tick, a walkie chunk; §5, revision 49).
     * [declaration]: our own flagged start, the mint of an owed declaration or an on-demand one, never a seal under a held
     * session. [layout] is the plaintext for a version, or null where the caller has none (a compact v3 layout with no
     * named one can't go v4).
     */
    class Request(
        val peerId: String,
        val peerIkPub: ByteArray,
        val peerSpk: RatchetEngine.PeerPrekey?,
        val kem: RatchetEngine.PeerKemPrekey?,
        val ctx: SendContext,
        val aad: ByteArray,
        /** The step's clock (§8: the core's `now` stays the clock), and the engine's for its epoch rotation. */
        val now: Long,
        /**
         * The seal's stamp (§8, revision 147): its frame's `sentAt`, which [aad] was built from, and the `at` of any init it
         * mints. Drawn by the caller from the peer's stamp source under the lock; it may lead [now] by up to θ.
         */
        val stamp: Long,
        val carriesInit: Boolean,
        val scheme: Int,
        val layout: (Int) -> ByteArray?,
        val declaration: Boolean = false,
        val consented: Boolean = true,
        /**
         * The highest classical local epoch held for the peer (`ratchet_local_epochs`, frozen once the peer entered): a
         * session's first epoch is numbered past it, so a set epoch never shadows a §7-era key the open path still falls
         * back to (seed 9083's trace: a root re-added in the set minting epoch 1 again).
         */
        val epochFloor: Int = 0,
        /**
         * A re-send (revision 168, §6): a re-seal, a re-seal's second pass, or a marked id at start, whose frame id has gone
         * out before. Its start never mints a declaration: [seal] answers [Outcome.DeclareFirst] instead.
         */
        val resend: Boolean = false,
    )

    /** What the seal made of the record: always the [record] to persist and every committed step's [effects], in order. */
    sealed interface Outcome {
        val record: SessionSetRecord
        val effects: List<SessionEffect>

        /**
         * Sealed under [sessionId] at [version]. [newEpochs] are the session's fresh local epochs (an init's first one, a
         * seal's epoch advance), for the same `storeSet`. [minted]: the seal started that session (the initiator's
         * `pqRoots`, §12); [declared]: the start was our declaration, flagged (`dmLossesDeclared`); [lockDebtMinted]: that
         * declaration is the mint of the lock's own debt ([LockRules.mintsLockDebt]), the one a group-only token pays for.
         */
        class Sealed(
            override val record: SessionSetRecord,
            override val effects: List<SessionEffect>,
            val newEpochs: Map<SessionId, List<RatchetEngine.LocalEpoch>>,
            val sealed: RatchetEngine.SealResult,
            val version: Int,
            val sessionId: SessionId,
            val minted: Boolean,
            val declared: Boolean,
            val lockDebtMinted: Boolean = false,
        ) : Outcome

        /**
         * §1: nothing to seal under and nothing may start (not ready, no prekey); an init-carrying frame waits. [byConsent]:
         * it would have started had the peer consented (revisions 169 and 173), so its caller holds it for the peer's entry
         * into the keep set and never sends it in another form (a ✓✓ never as the cleartext receipt).
         */
        class Waits(
            override val record: SessionSetRecord,
            override val effects: List<SessionEffect>,
            val byConsent: Boolean = false,
        ) : Outcome

        /** Revision 52: a frame that can't carry an init found no live session. Not sent, and nothing holds it. */
        class NotSent(
            override val record: SessionSetRecord,
            override val effects: List<SessionEffect>,
        ) : Outcome

        /**
         * Revision 168 (§6): a [Request.resend] whose start the core would flag ([SessionSet.declaresFirst]). Nothing sealed
         * or minted; [record] is the seal's Tick, to persist. The caller mints the declaration in a ctl-1 frame of its own
         * under a fresh id, then seals the re-send again, under the declared session. A DM's first send still mints.
         */
        class DeclareFirst(
            override val record: SessionSetRecord,
            override val effects: List<SessionEffect>,
        ) : Outcome

        /** A key X25519 or the KEM refused, or no layout for the version the session seals: nothing sealed or minted. */
        class CannotSeal(
            override val record: SessionSetRecord,
            override val effects: List<SessionEffect>,
        ) : Outcome
    }

    fun seal(
        record: SessionSetRecord,
        r: Request,
    ): Outcome {
        val tick = SessionSet.step(record.set, SessionEvent.Tick(r.now), r.ctx)
        val swept = record.after(tick.set, tick.effects)
        if (r.declaration) return start(swept, r, tick.effects)
        // Consent folds into readiness for a declaration (revisions 46 and 169), read after the Tick: the Tick itself can make
        // one owed (the 48 h retry). Read on the raw context; [Outcome.DeclareFirst]'s own check below keeps the folded one.
        val withheld = withheldByConsent(swept.set, r.ctx, r.carriesInit, r.consented)
        val ctx = if (withheld) r.ctx.copy(readyPq = false) else r.ctx
        return when (val choice = SessionSet.sendSession(swept.set, ctx, carriesInit = r.carriesInit)) {
            is SendChoice.Seal -> {
                under(swept, choice.id, r, tick.effects, Mint.NONE)
            }

            SendChoice.Start -> {
                if (r.resend && SessionSet.declaresFirst(swept.set, ctx, r.carriesInit)) {
                    log("re-send to ${r.peerId} would start a declaration: declaring first in a frame of its own (§6)")
                    Outcome.DeclareFirst(swept, tick.effects)
                } else {
                    start(swept, r, tick.effects)
                }
            }

            SendChoice.Wait -> {
                // Withheld by consent alone: with the raw context the core would have started (revision 173's hold).
                val byConsent = withheld && SessionSet.sendSession(swept.set, r.ctx, carriesInit = r.carriesInit) == SendChoice.Start
                Outcome.Waits(swept, tick.effects, byConsent)
            }

            SendChoice.NotSent -> {
                Outcome.NotSent(swept, tick.effects)
            }
        }
    }

    companion object {
        /**
         * Revision 169 (§6): whether consent withholds this seal's start, read on [set] as the seal's Tick left it and on the
         * raw [ctx]. A start the core would flag is a declaration's mint whatever flags it, so toward a peer not [consented]
         * this phone counts as not ready whenever its next start would be flagged: a declaration owed that may be minted
         * ([LockRules.owesMint]: not a lock's debt the group-only budget holds back, revisions 189 and 190), a
         * state loss's, or the upgrade replacing our standing classical declaration (revision 175 as amended: the
         * classical declared session then takes the seal, nothing minted). Since revision 175 a standing starts nothing
         * else, so no other start is flagged. An unflagged start is never withheld. The one test [seal] reads; a reader
         * that asks whether a seal would go reads it too.
         */
        fun withheldByConsent(
            set: PeerSessions,
            ctx: SendContext,
            carriesInit: Boolean,
            consented: Boolean,
        ): Boolean =
            !consented &&
                (LockRules.owesMint(set, ctx) || set.owesStateLoss || SendRules.upgradeReplacesDeclaration(set, ctx, carriesInit))
    }

    /**
     * What [start] minted for [under]: nothing, or a session with its first epoch (flagged when our declaration), and
     * whether that declaration minted the lock's own debt ([LockRules.mintsLockDebt]).
     */
    private class Mint(
        val epoch: RatchetEngine.LocalEpoch?,
        val declared: Boolean,
        val lockDebt: Boolean = false,
    ) {
        companion object {
            val NONE = Mint(epoch = null, declared = false)
        }
    }

    /**
     * §5's start (§1: only ever v4): mints the init, steps `Started` (the core flags it while a declaration stands or is
     * owed, §6, revision 30), and seals the frame under it. Nothing is minted when the frame behind it couldn't go v4.
     */
    @Suppress("ReturnCount") // each reason a start can't run is its own early return
    private fun start(
        swept: SessionSetRecord,
        r: Request,
        prior: List<SessionEffect>,
    ): Outcome {
        val spk = r.peerSpk ?: return Outcome.Waits(swept, prior)
        val kem = r.kem ?: return Outcome.Waits(swept, prior)
        if (r.declaration && !r.consented) return Outcome.Waits(swept, prior)
        if (r.layout(EncEnvelope.VERSION_DM_PQ) == null) {
            log("no init to ${r.peerId}: the frame has no named layout for v4")
            return Outcome.CannotSeal(swept, prior)
        }
        val ownIk = dhIdentityPriv()
        val init =
            try {
                engine.initiate(r.peerId, ownIk, r.peerIkPub, spk, r.stamp, kem, afterEpoch = r.epochFloor)
            } catch (e: GeneralSecurityException) {
                log("no init to ${r.peerId}: ${e.javaClass.simpleName}")
                return Outcome.CannotSeal(swept, prior)
            }
        val alias = aliasOf(init.session.initEphPub) ?: return Outcome.CannotSeal(swept, prior)
        val started =
            SessionEvent.Started(
                alias = alias,
                kind = Kind.POST_QUANTUM,
                flagged = r.declaration,
                prekeys = Prekeys(spk.id, kem.id),
                at = r.stamp,
                rootTag = RatchetCrypto.rootTag(init.session.root),
            )
        val step = SessionSet.step(swept.set, started, r.ctx)
        val session = step.set.session(started.id) ?: return Outcome.CannotSeal(swept, prior)
        val minted =
            SessionSetRecord(
                step.set,
                (swept.keys + (started.id to keysOf(init.session))).filterKeys { step.set.session(it) != null },
                swept.enteredAt,
                swept.resealGeneration,
            ).after(step.set, step.effects)
        // Read on the set as the Tick left it, before `Started` clears the debt it mints.
        val lockDebt = session.flagged && LockRules.mintsLockDebt(swept.set, r.ctx)
        val sealed = under(minted, started.id, r, prior + step.effects, Mint(init.epoch, session.flagged, lockDebt))
        // A frame that then couldn't seal mints nothing: the session with its init would ride no frame.
        return if (sealed is Outcome.Sealed) sealed else Outcome.CannotSeal(swept, prior)
    }

    /** The seal under held session [id], its `Sealed` step, and the session's fresh epochs. */
    @Suppress("ReturnCount") // each refusal is its own early return
    private fun under(
        rec: SessionSetRecord,
        id: SessionId,
        r: Request,
        prior: List<SessionEffect>,
        mint: Mint,
    ): Outcome {
        val session = rec.set.session(id) ?: return Outcome.CannotSeal(rec, prior)
        val keys = rec.keys[id] ?: return Outcome.CannotSeal(rec, prior)
        // A session with no send epoch yet (one the peer started) numbers its first past every classical epoch held.
        val state =
            stateOf(r.peerId, session, keys).let {
                if (it.sendChainKey ==
                    null
                ) {
                    it.copy(sendEpoch = maxOf(it.sendEpoch, r.epochFloor))
                } else {
                    it
                }
            }
        val version = if (RatchetEngine.sealsV4(state)) EncEnvelope.VERSION_DM_PQ else r.scheme
        val bytes = r.layout(version)
        if (bytes == null) {
            log("no seal to ${r.peerId}: its send session seals v4 and the caller gave no named layout")
            return Outcome.CannotSeal(rec, prior)
        }
        // Revision 41 (§6): every frame under our own declared session carries the flag while its init rides.
        val flags = if (rec.set.declared == id && session.ours && session.state == SessionState.PENDING) RatchetHeader.FLAG_RESET else 0
        val sealed =
            try {
                engine.seal(
                    state,
                    bytes,
                    r.aad,
                    engine.prekeyBase(state, r.peerSpk),
                    r.now,
                    v3 = version == EncEnvelope.VERSION_DM_V3,
                    flags = flags,
                )
            } catch (e: GeneralSecurityException) {
                log("no seal to ${r.peerId}: ${e.javaClass.simpleName}")
                null
            } ?: return Outcome.CannotSeal(rec, prior)
        val touch = SessionSet.step(rec.set, SessionEvent.Sealed(id, r.now), r.ctx)
        val keysAfter = (rec.keys + (id to keysOf(sealed.session))).filterKeys { touch.set.session(it) != null }
        val next = SessionSetRecord(touch.set, keysAfter, rec.enteredAt, rec.resealGeneration).after(touch.set, touch.effects)
        return Outcome.Sealed(
            record = next,
            effects = prior + touch.effects,
            newEpochs = mapOf(id to listOfNotNull(mint.epoch, sealed.newLocalEpoch)),
            sealed = sealed,
            version = version,
            sessionId = id,
            minted = mint.epoch != null,
            declared = mint.declared,
            lockDebtMinted = mint.lockDebt,
        )
    }
}

/**
 * This record after a step to [set] with [effects]: the keys of the sessions [set] still holds, and the re-seal generation
 * bumped when the step asked for a re-seal (revision 43, persisted with the step that asked).
 */
internal fun SessionSetRecord.after(
    set: PeerSessions,
    effects: List<SessionEffect>,
): SessionSetRecord =
    SessionSetRecord(
        set,
        keys.filterKeys { set.session(it) != null },
        enteredAt,
        if (effects.any { it.isResealRun }) resealGeneration + 1 else resealGeneration,
    )

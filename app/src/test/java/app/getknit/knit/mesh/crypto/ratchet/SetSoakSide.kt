package app.getknit.knit.mesh.crypto.ratchet

import androidx.room3.Room
import androidx.room3.withWriteTransaction
import androidx.test.core.app.ApplicationProvider
import app.getknit.knit.data.KnitDatabase
import app.getknit.knit.data.ratchet.RatchetRepository
import app.getknit.knit.mesh.SeenSet
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.protocol.EncEnvelope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

/**
 * One phone of the session set's real-engine soak ([RatchetSoakSetTest]): an identity, its signed prekey and its KEM
 * seed, which every wipe keeps (`IdentityKeyStore` outlives the database), and the session layer, [RatchetSessions] over
 * a real Room database (in memory, as `RatchetSessionsSetTest` builds its sides), its peer pinned, post-quantum on and
 * ready, so it enters the set at its first seal or open (the session-set contract §1). Its pipeline work (`InboundPipeline`'s
 * open, failure and effect paths, `MeshManager`'s re-seal and declaration) is the soak's own, as thin as that wiring.
 *
 * Its in-memory state is the process's: [restart] keeps the database and loses the facade's maps and the router's seen
 * set; [loseDatabase] loses both, as a lost database key or a restore does.
 */
internal class SetSoakSide(
    val name: String,
    val nodeId: String,
    private val clock: () -> Long,
    private val scope: CoroutineScope,
    // The seed's one thread (`RatchetSoakSetTest`): Room runs its queries there too, so every key Tink draws comes off
    // the seeded generator that thread built ([SeededRandomness]).
    private val queries: CoroutineContext,
) {
    val ik = RatchetCrypto.generateKeyPair()
    val spk = RatchetCrypto.generateKeyPair()

    /**
     * This phone's KEM prekeys by id (`IdentityKeyStore`, which every wipe keeps): the current one and the [KEM_KEPT]
     * before it, as the port keeps them; [rotateKem] mints the next and prunes past the window.
     */
    private val kemSeeds = linkedMapOf(1 to PqCrypto.mlKemNewSeed())
    var kemId = 1
        private set

    /** Every public KEM prekey this phone ever published, by id: what a peer pinned stays readable to it. */
    private val kemPublics = hashMapOf(1 to PqCrypto.mlKemPublicKey(checkNotNull(kemSeeds[1])))

    fun kemPublic(id: Int): ByteArray = checkNotNull(kemPublics[id])

    /** The peer's KEM prekey this phone pinned last (its `pqkeys`), which its starts encapsulate to. */
    var pinnedPeerKem = 1

    /** Mints this phone's next KEM prekey, and prunes every one past the kept window. */
    fun rotateKem() {
        kemId++
        val seed = PqCrypto.mlKemNewSeed()
        kemSeeds[kemId] = seed
        kemPublics[kemId] = PqCrypto.mlKemPublicKey(seed)
        kemSeeds.keys.removeAll { it < kemId - KEM_KEPT }
    }

    lateinit var peer: SetSoakSide

    /**
     * Whether this phone has the peer pinned: its DH key (`peers`) and its post-quantum keys (`PeerPq*`), which a lost
     * database or a restore older than the contact takes, and trust on first use gives back as soon as the peer's profile
     * and `pqkeys` arrive, with no user step. Unpinned, nothing of the peer's opens (crypto review, round 3).
     */
    var pinsPeer = true

    /**
     * Whether the user accepted the peer: the keep set (`pqKept`), and so the lock, consent to a declaration, and this
     * soak's sends. A later event than the pin: between the two the peer is a pinned stranger, whose frames open and enter
     * the set unlocked, and toward which nothing is sent and no reset goes.
     */
    var acceptsPeer = true

    /** Whether frames of the peer reach the open: it is pinned. */
    val knowsPeer: Boolean get() = pinsPeer

    /**
     * Option (d)'s record (§3): the aliases of the peer's inits this phone answered in the set, and when, as
     * `AnsweredInitWriter` keeps them in `identity.key`, which a lost database leaves and a backup carries.
     */
    val answered = ArrayList<Pair<SessionId, Long>>()

    var db: KnitDatabase = newDatabase()
        private set
    var store = RatchetRepository(db.ratchetDao(), clock)
        private set

    /** The write transaction outer, as `di/MeshModule` wires it, over whichever database this phone holds now. */
    private val transactor =
        object : SessionTransactor {
            override suspend fun <T> transact(block: suspend () -> T): T = db.withWriteTransaction { block() }
        }

    var sessions: RatchetSessions = facade()
        private set

    /** The router's seen set and reopen guards (`MeshRouter`'s [SeenSet]), in memory. */
    var seen = SeenSet(clock = clock)
        private set

    /** What every seal's step fired ([RatchetSessions.setEffects]), as `applySealedSetEffects` collects it. */
    private val fired = ArrayList<RatchetSessions.SetEffects>()
    private var collector: Job = collect()

    private fun newDatabase(): KnitDatabase =
        Room
            .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), KnitDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCoroutineContext(queries)
            .build()

    private fun facade() =
        RatchetSessions(
            store = store,
            transact = transactor,
            dhIdentityPriv = { ik.priv },
            spkPrivFor = { if (it == 1) spk.priv else null },
            kemSeedFor = { kemSeeds[it]?.copyOf() },
            pqPeer = { _ ->
                if (pinsPeer) {
                    RatchetSessions.PqPeer(locked = true, kem = RatchetEngine.PeerKemPrekey(pinnedPeerKem, peer.kemPublic(pinnedPeerKem)))
                } else {
                    RatchetSessions.PqPeer.CLASSICAL
                }
            },
            pqKept = { acceptsPeer },
            peerSpkId = { 1 },
            pqOn = { true },
            stampClock = clock,
            exportsSet = { it },
            onAnswered = { _, alias -> answered += alias to clock() },
        )

    private fun collect(): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) { sessions.setEffects.collect { fired += it } }

    /** The sending effects the seals since the last take fired, oldest first. */
    fun takeFired(): List<SessionEffect> = fired.flatMap { it.effects }.also { fired.clear() }

    /** A process restart: the database kept, the facade's in-memory maps, the router's seen set and the collector lost. */
    fun restart() {
        collector.cancel()
        fired.clear()
        sessions = facade()
        seen = SeenSet(clock = clock)
        collector = collect()
    }

    /** Every ratchet and set row gone with the database; the identity, the prekeys and the KEM seed kept. */
    fun loseDatabase() {
        db.close()
        db = newDatabase()
        store = RatchetRepository(db.ratchetDao(), clock)
        restart()
    }

    fun close() {
        collector.cancel()
        db.close()
    }

    private fun prekey() = RatchetEngine.PeerPrekey(id = 1, pub = peer.spk.pub)

    /**
     * Seals DM [id] with [body] as `MeshManager.resealAndFlood` does: a first send, or a re-send ([resend]) that hands in a
     * declaration frame of its own (revision 168), which [onDeclared] floods under [declarationId]. Null when it didn't
     * seal: the set waits, or a re-send's declaration couldn't be minted.
     */
    suspend fun seal(
        id: String,
        body: String,
        now: Long,
        resend: Boolean,
        declarationId: String,
        onDeclared: (EncEnvelope, Long) -> Unit,
    ): RatchetSessions.TaggedSeal? {
        val declareFirst =
            if (resend) {
                RatchetSessions.DeclarationFrame(
                    aad = RatchetSessions.SealAad(now, declarationId) { aadOf(declarationId, it) },
                    plaintext = RESET_PLAINTEXT,
                    flood = { envelope, sentAt -> onDeclared(envelope, sentAt) },
                )
            } else {
                null
            }
        return sessions.sealDmTagged(
            peerId = peer.nodeId,
            peerIkPub = peer.ik.pub,
            peerSpk = prekey(),
            plaintext = body.toByteArray(),
            aad = RatchetSessions.SealAad(now) { aadOf(id, it) },
            now = now,
            declareFirst = declareFirst,
        )
    }

    /** A reset of [cause] as `InboundPipeline.sendSessionResetTyped` seals it, in frame [id]: a declaration toward a set peer. */
    suspend fun reset(
        id: String,
        now: Long,
        cause: RatchetSessions.ResetCause,
    ): RatchetSessions.ResetSeal =
        sessions.sealResetDm(
            peer.nodeId,
            peer.ik.pub,
            prekey(),
            RESET_PLAINTEXT,
            RatchetSessions.SealAad(now, id) { aadOf(id, it) },
            now,
            cause,
        )

    /** What an open answered: the plaintext when it committed, the engine's failure when it didn't, and the core's effects. */
    class Opening(
        val plaintext: ByteArray? = null,
        val failure: RatchetEngine.OpenOutcome.Failed? = null,
        val effects: List<SessionEffect> = emptyList(),
        val anchoredInitEph: ByteArray? = null,
        /** The peek opened and the commit under the lock didn't (`missed` in `InboundPipeline`). */
        val missed: Boolean = false,
        /** Which path judged a failure: the set's member path, revision 48's answered entry, or FSR §7's count. */
        val path: String = "",
    )

    /**
     * The peer's frame [id] stamped [sentAt], as `InboundPipeline` opens a signed v2 chat: the peek, then the commit under
     * the lock; on a failure, a member's `onSetFailure` (`commitSetFailure`), else revision 48's answered entry, else FSR §7's
     * count of three, whose revision 77 entry owes the core's declaration (`onRatchetFailure`).
     */
    @Suppress("ReturnCount") // one return per path the pipeline takes, as InboundPipeline's own
    suspend fun open(
        envelope: EncEnvelope,
        id: String,
        sentAt: Long,
        now: Long,
    ): Opening {
        val r = checkNotNull(envelope.r)
        val nonce = envelope.nonce.takeIf { envelope.v == EncEnvelope.VERSION_RATCHET }
        val aad = aadOf(id, sentAt)
        val peek = sessions.peekOpen(nodeId, peer.nodeId, peer.ik.pub, r, nonce, envelope.ct, aad, now, frameSentAt = sentAt)
        if (peek is RatchetEngine.OpenOutcome.Opened) {
            var under: RatchetSessions.OpenedUnder? = null
            val committed =
                sessions.commitOpen(nodeId, peer.nodeId, peer.ik.pub, r, nonce, envelope.ct, aad, now, sentAt) { under = it }
            if (!committed) return Opening(missed = true)
            return Opening(
                plaintext = peek.plaintext,
                effects = under?.set?.effects.orEmpty(),
                anchoredInitEph = under?.anchoredInitEph,
            )
        }
        val failure = peek as RatchetEngine.OpenOutcome.Failed
        if (sessions.isInSet(peer.nodeId)) {
            val effects = sessions.commitSetFailure(nodeId, peer.nodeId, peer.ik.pub, r, nonce, envelope.ct, aad, now, sentAt, id, true)
            return Opening(failure = failure, effects = effects.orEmpty(), path = "member")
        }
        if (r.init?.pq != null) {
            sessions.commitAnsweredEntry(nodeId, peer.nodeId, peer.ik.pub, r, nonce, envelope.ct, aad, now, sentAt, id)?.let {
                return Opening(failure = failure, effects = it, path = "answered entry")
            }
        }
        if (failure !in TRIGGERING || !sessions.noteUndecryptable(peer.nodeId, id, now)) return Opening(failure = failure, path = "fsr7")
        val owed = sessions.oweUnreadableOnEntry(peer.nodeId, now)
        return Opening(failure = failure, effects = owed.orEmpty(), path = if (owed != null) "fsr7 count, entry" else "fsr7 count")
    }

    /**
     * Whether this phone's lock-free peek ([RatchetSessions.peekOpen]) opens the peer's frame [id] stamped [sentAt] now:
     * nothing committed, no step, no randomness (crypto review B2). The soak runs on one thread, so no commit runs between.
     */
    suspend fun peeks(
        envelope: EncEnvelope,
        id: String,
        sentAt: Long,
        now: Long,
    ): Boolean {
        val r = envelope.r ?: return false
        val nonce = envelope.nonce.takeIf { envelope.v == EncEnvelope.VERSION_RATCHET }
        return sessions.peekOpen(nodeId, peer.nodeId, peer.ik.pub, r, nonce, envelope.ct, aadOf(id, sentAt), now, frameSentAt = sentAt) is
            RatchetEngine.OpenOutcome.Opened
    }

    /** The peer's set record on this phone, or null outside the set. */
    suspend fun record() = store.loadSet(peer.nodeId)

    /** The root tags of the sessions this phone holds toward the peer; empty outside the set. */
    suspend fun held(): Set<Long> = sessions.heldRootTags(peer.nodeId).orEmpty()

    companion object {
        /** KEM prekeys kept besides the current one (the contract's port rule: the current one plus four). */
        const val KEM_KEPT = 4

        /** `InboundPipeline.RESET_TRIGGERING_DROPS`' failures (a stale re-root aside, which no set frame is). */
        val TRIGGERING =
            setOf(
                RatchetEngine.OpenOutcome.Failed.NO_SESSION,
                RatchetEngine.OpenOutcome.Failed.EPOCH_GONE,
                RatchetEngine.OpenOutcome.Failed.AEAD_FAIL,
            )

        /** A declaration's frame: a `CTL_SESSION_RESET` with no other field, as `MeshManager.declarationFrame` builds it. */
        val RESET_PLAINTEXT: ByteArray = MessageContent(body = "", ctl = MessageContent.CTL_SESSION_RESET).encode()

        /** A frame's AAD: its id and its stamp, so a copy opens only under the stamp it was sealed on (`MessageCrypto.header`). */
        fun aadOf(
            id: String,
            sentAt: Long,
        ): ByteArray = "$id|$sentAt".toByteArray()
    }
}

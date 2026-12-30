package app.getknit.knit.mesh.crypto.ratchet

import androidx.room3.Room
import androidx.room3.withWriteTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.KnitDatabase
import app.getknit.knit.data.crypto.AnsweredInit
import app.getknit.knit.data.crypto.IdentityKeyStore
import app.getknit.knit.data.ratchet.RatchetRepository
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.pq.PqResetBudget
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine.OpenOutcome
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions.ResetSeal
import app.getknit.knit.mesh.crypto.ratchet.set.DropReason
import app.getknit.knit.mesh.crypto.ratchet.set.DroppedId
import app.getknit.knit.mesh.crypto.ratchet.set.Kind
import app.getknit.knit.mesh.crypto.ratchet.set.LossCause
import app.getknit.knit.mesh.crypto.ratchet.set.PeerSessions
import app.getknit.knit.mesh.crypto.ratchet.set.Prekeys
import app.getknit.knit.mesh.crypto.ratchet.set.ResealRefund
import app.getknit.knit.mesh.crypto.ratchet.set.SendContext
import app.getknit.knit.mesh.crypto.ratchet.set.Session
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.ratchet.set.SessionSet
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import app.getknit.knit.mesh.crypto.scope.ScopeCrypto
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.RatchetInit
import app.getknit.knit.mesh.spool.Scope
import app.getknit.knit.mesh.spool.ScopeRegistry
import app.getknit.knit.mesh.spool.SpoolCopies
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The open path on the session set (knit-pair contract `session-set` §1, §3, §4, §6 and §10; ADR 2026-12.p57z; stage 2,
 * step 2): §10's entry at the v4 init that opened, gated by consent and atomic with that frame; §4's trial across held
 * sessions with the epoch-key fingerprint; the core's steps applied on commit only; §2's supersession stamp; the skipped
 * key consumed under its stored fingerprint; the readers of the classical row; and `forget`. Two real session services
 * over Room's SQL, as `RatchetSessionsPqTest`. Side `a` stays on FSR §7 unless a v4 init reaches it.
 */
@RunWith(AndroidJUnit4::class)
@Suppress("LargeClass") // one facade's open path on the set over one shared two-Side harness, as RatchetSessionsPqTest
class RatchetSessionsSetTest {
    private val sides = mutableListOf<Side>()

    private inner class Side(
        val nodeId: String,
    ) {
        val ik = RatchetCrypto.generateKeyPair()
        val spk = RatchetCrypto.generateKeyPair()

        /** This phone's next signed prekey (id 2), for a peer that has moved on to it. */
        val spk2 = RatchetCrypto.generateKeyPair()
        val kemSeed = PqCrypto.mlKemNewSeed()
        val db: KnitDatabase =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), KnitDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val store = RatchetRepository(db.ratchetDao(), clock = { T })

        var locked = false
        var ready = false

        /** Whether the peer is in our keep set: the lock binds to it, and so does §10's entry (consent). */
        var kept = true

        /** Whether the peer is kept only through a roster, so a lock's declaration to it draws on [groupOnlyBudget]. */
        var groupOnly = false

        /** pqxdh revision 16's group-only budget, one a window here (the session-set contract's revisions 189 and 190). */
        val groupOnlyBudget = PqResetBudget(perHour = 1)

        var stateLost = false

        /** Option (d)'s record: the aliases of the peer's inits this phone answered before a wipe. */
        var answered: List<SessionId> = emptyList()

        /** Option (d)'s writer calls ([RatchetSessions]' `onAnswered`): (peer, alias), in order. */
        val answeredLog = mutableListOf<Pair<String, SessionId>>()

        /** Option (d)'s record as `identity.key` keeps it, which a lost database key leaves: [answeredLog], stamped. */
        val answeredRecord = mutableListOf<AnsweredInit>()

        /** The time of the open in progress: what an answer it makes is stamped with in [answeredRecord]. */
        private var openingAt = T

        /** How often the facade asked for a KEM seed or a signed-prekey private: the key work a frame cost. */
        var keyAsks = 0

        /**
         * The user's accept: whether `exportsQuiet` lets a never-sealed session of the peer export (sc3w), and whether
         * `exportsSet` lets a set peer's scopes export (revision 113).
         */
        var accepted = true
        var pqRoots = 0

        /** This phone's own post-quantum switch, for §1's seal-side entry. */
        var pqOn = false

        /** This phone's clock as a seal's stamp reads it (§8): the time each seal helper is asked at. */
        var clock = T

        /** §12's counters, in the order the facade counted them. */
        val counted = mutableListOf<RatchetSessions.SetCounter>()
        lateinit var peer: Side

        /** The set step of the last committed open ([RatchetSessions.OpenedUnder.set]), or null for a classical one. */
        var lastStep: RatchetSessions.SetStep? = null

        /** What the last committed [open] reported ([RatchetSessions.OpenedUnder]). */
        var lastOpened: RatchetSessions.OpenedUnder? = null

        /**
         * Runs once each unit's transaction has committed, before the facade's own after-commit work (a test parks a unit
         * there, outside the mutex, to let another run in between).
         */
        var afterCommit: suspend () -> Unit = {}

        /** Whether each unit's transaction throws at its end, after its block ran: everything it wrote rolls back. */
        var failCommit = false

        /** The write transaction outer, as `di/MeshModule` wires it: a commit that throws rolls everything back. */
        val transactor =
            object : SessionTransactor {
                override suspend fun <T> transact(block: suspend () -> T): T =
                    db
                        .withWriteTransaction { block().also { check(!failCommit) { "commit failed" } } }
                        .also { afterCommit() }
            }

        var sessions = facade()
            private set

        /** This side's facade over its store, as a process builds it; [sessions] is the first, a restart's is another. */
        fun facade() =
            RatchetSessions(
                store = store,
                transact = transactor,
                dhIdentityPriv = { ik.priv },
                spkPrivFor = {
                    keyAsks++
                    when (it) {
                        1 -> spk.priv
                        2 -> spk2.priv
                        else -> null
                    }
                },
                kemSeedFor = {
                    keyAsks++
                    if (it == 1) kemSeed.copyOf() else null
                },
                pqPeer = { _ ->
                    RatchetSessions.PqPeer(
                        locked = locked || ready,
                        kem = if (ready) RatchetEngine.PeerKemPrekey(1, PqCrypto.mlKemPublicKey(peer.kemSeed)) else null,
                    )
                },
                onPqRoot = { pqRoots++ },
                pqKept = { kept },
                peerSpkId = { 1 },
                stateLostToward = { stateLost },
                answeredBeforeWipe = { answered },
                onAnswered = { peerId, alias ->
                    answeredLog += peerId to alias
                    answeredRecord += AnsweredInit(peerId, alias.toByteArray(), openingAt)
                },
                exportsQuiet = { ids -> if (accepted) ids else emptySet() },
                exportsSet = { ids -> if (accepted) ids else emptySet() },
                pqOn = { pqOn },
                onSetCounted = { counted += it },
                stampClock = { clock },
                groupOnlyBudget = groupOnlyBudget,
                drawsOnGroupBudget = { groupOnly },
            )

        /** The same store before the session set (an older build): FSR §7 for every peer, the pqxdh rules included. */
        val classical =
            RatchetSessions(
                store = store,
                dhIdentityPriv = { ik.priv },
                spkPrivFor = { if (it == 1) spk.priv else null },
                kemSeedFor = { if (it == 1) kemSeed.copyOf() else null },
                pqPeer = { _ ->
                    RatchetSessions.PqPeer(
                        locked = locked || ready,
                        kem = if (ready) RatchetEngine.PeerKemPrekey(1, PqCrypto.mlKemPublicKey(peer.kemSeed)) else null,
                    )
                },
                pqKept = { kept },
                setStore = null,
            )

        fun prekey() = RatchetEngine.PeerPrekey(id = 1, pub = peer.spk.pub)

        suspend fun seal(
            text: String,
            now: Long = T,
        ): EncEnvelope {
            clock = now
            return checkNotNull(sessions.sealDm(peer.nodeId, peer.ik.pub, prekey(), text.toByteArray(), AAD, now))
        }

        suspend fun peek(
            env: EncEnvelope,
            now: Long = T,
            signed: Boolean = true,
            via: RatchetSessions = sessions,
        ): OpenOutcome {
            val r = checkNotNull(env.r)
            openingAt = now
            return via.peekOpen(nodeId, peer.nodeId, peer.ik.pub, r, nonceOf(env), env.ct, AAD, now, signed = signed)
        }

        suspend fun open(
            env: EncEnvelope,
            now: Long = T,
            via: RatchetSessions = sessions,
        ): OpenOutcome {
            val outcome = peek(env, now, via = via)
            if (outcome is OpenOutcome.Opened) {
                assertTrue(
                    via.commitOpen(nodeId, peer.nodeId, peer.ik.pub, checkNotNull(env.r), nonceOf(env), env.ct, AAD, now) {
                        lastStep = it.set
                        lastOpened = it
                    },
                )
            }
            return outcome
        }

        suspend fun fail(
            env: EncEnvelope,
            frameId: String,
            now: Long = T,
        ): List<SessionEffect>? {
            openingAt = now
            return sessions.commitSetFailure(
                nodeId,
                peer.nodeId,
                peer.ik.pub,
                checkNotNull(env.r),
                nonceOf(env),
                env.ct,
                AAD,
                now,
                null,
                frameId,
                true,
            )
        }

        /** The pipeline's mint of an owed declaration at [now]: a ctl-1 reset of [RatchetSessions.ResetCause.OWED_DECLARATION]. */
        suspend fun mintOwed(now: Long): ResetSeal {
            clock = now
            return sessions.sealResetDm(
                peer.nodeId,
                peer.ik.pub,
                prekey(),
                "declaration".toByteArray(),
                AAD,
                now,
                RatchetSessions.ResetCause.OWED_DECLARATION,
            )
        }

        /**
         * [env] as the pipeline takes it ([RatchetSessions.peekOpen], then the commit or, on a failure, the set's failure
         * path with revision 48's answered entry): what the peek said.
         */
        suspend fun deliver(
            env: EncEnvelope,
            frameId: String,
            now: Long,
        ): OpenOutcome = open(env, now).also { if (it is OpenOutcome.Failed) fail(env, frameId, now) }

        /**
         * A lost database key at [lostAt] (revision 176): `DatabaseKey`'s wipe deletes `knit.db`, every row here with it, and
         * keeps the keys and [answeredRecord] (`identity.key`); the next start's facade then writes the loss's marks, as
         * `MeshManager.markLostKeyIfPending` does.
         */
        suspend fun loseDatabaseKey(lostAt: Long) {
            db.clearAllTables()
            sessions = facade()
            sessions.markAnsweredBeforeLoss(LostDatabaseKey.marks(answeredRecord, lostAt), lostAt)
        }

        suspend fun record() = store.loadSet(peer.nodeId)

        suspend fun reset(now: Long): EncEnvelope {
            clock = now
            val sealed =
                sessions.sealResetDm(
                    peer.nodeId,
                    peer.ik.pub,
                    prekey(),
                    "reset".toByteArray(),
                    AAD,
                    now,
                    RatchetSessions.ResetCause.UNREADABLE,
                )
            return (sealed as ResetSeal.Sealed).envelope
        }
    }

    private fun nonceOf(env: EncEnvelope): ByteArray? = env.nonce.takeIf { env.v == EncEnvelope.VERSION_RATCHET }

    private fun pair(): Pair<Side, Side> {
        val a = Side("aaaaaaaa")
        val b = Side("bbbbbbbb")
        a.peer = b
        b.peer = a
        sides += a
        sides += b
        return a to b
    }

    @After
    fun tearDown() = sides.forEach { it.db.close() }

    private fun text(outcome: OpenOutcome): String = String((outcome as OpenOutcome.Opened).plaintext)

    /**
     * A classical pair (§7) with two epochs each, then four frames of [a]'s third epoch sealed against [b]'s second, of
     * which [b] reads the third before anything else: the old era's tail, with sentinel skipped keys for the first two.
     */
    private suspend fun classicalPairWithATail(
        a: Side,
        b: Side,
    ): List<EncEnvelope> {
        assertEquals("hello", text(b.open(a.seal("hello"))))
        assertEquals("hi", text(a.open(b.seal("hi"))))
        assertEquals("x", text(b.open(a.seal("x"))))
        assertEquals("y", text(a.open(b.seal("y"))))
        val tail = (1..4).map { a.seal("L$it") }
        assertTrue(tail.all { env -> env.r?.let { it.pe == 2 && it.se == 3 } == true })
        assertEquals("L3", text(b.open(tail[2])))
        return tail
    }

    /**
     * §10, revision 24: the v4 init that makes §1 hold commits the entry with its own open. The peek writes nothing; the
     * commit migrates the §7 row (a receive-only session now, since the flagged init is a heard loss, §6), copies the
     * classical local epochs, and carries the core's effects to the caller: the add, the replay, the loss and the re-seal.
     */
    @Test
    fun entryCommitsWithTheV4InitThatOpened() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            val oldRoot = checkNotNull(b.store.session(a.nodeId)).root
            a.ready = true
            val reset = a.reset(T + TEN_MINUTES)
            assertNotNull("a v4 reset", reset.r?.init?.pq)

            assertTrue(b.peek(reset, T + TEN_MINUTES) is OpenOutcome.Opened)
            assertNull("a peek enters nothing", b.record())
            assertEquals("reset", text(b.open(reset, T + TEN_MINUTES)))

            val set = checkNotNull(b.record()).set
            assertEquals(2, set.sessions.size)
            val migrated = set.sessions.single { it.migrated }
            val added = set.sessions.single { !it.migrated }
            assertEquals(SessionId.ofRootTag(RatchetCrypto.rootTag(oldRoot)), migrated.id)
            assertEquals("retired by the heard loss", SessionState.RECEIVE_ONLY, migrated.state)
            assertEquals(SessionState.LIVE, added.state)
            assertEquals(1, b.pqRoots)
            val effects = checkNotNull(b.lastStep).effects
            assertTrue(effects.any { it is SessionEffect.Added && it.id == added.id })
            assertTrue(effects.contains(SessionEffect.Replay(added.id)))
            assertTrue(effects.contains(SessionEffect.LossHeard(added.id)))
            assertTrue(effects.contains(SessionEffect.Reseal))
            // §10: our two classical epochs, copied into the migrated session alone.
            val copied = b.sessions.debugSetLocalEpochs(a.nodeId)
            assertEquals(listOf(2, 1), copied.map { it.epoch })
            assertTrue(copied.all { it.sessionId == migrated.id && it.supersededAt == null })
            // The bridge: the classical row is the send session's view now, the new root as its responder.
            val view = checkNotNull(b.sessions.sessionFor(a.nodeId))
            assertFalse(view.root.contentEquals(oldRoot))
            assertEquals(RatchetCrypto.rootTag(view.root), b.sessions.rootTagFor(a.nodeId))
            assertTrue(b.sessions.isInSet(a.nodeId))
        }

    /** §10, revision 24: a v4 init that fails its AEAD leaves the §7 row exactly as it was, and no set rows. */
    @Test
    fun aV4InitThatFailsToOpenLeavesTheClassicalRow() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            val before = checkNotNull(b.store.session(a.nodeId))
            a.ready = true
            val reset = a.reset(T + TEN_MINUTES)
            val broken =
                EncEnvelope(reset.v, reset.nonce, reset.ct.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }, reset.keys, reset.r)
            assertTrue(b.peek(broken, T + TEN_MINUTES) is OpenOutcome.Failed)
            assertFalse(
                b.sessions.commitOpen(b.nodeId, a.nodeId, a.ik.pub, checkNotNull(broken.r), null, broken.ct, AAD, T + TEN_MINUTES) {},
            )
            assertNull("its failure is §7's", b.fail(broken, "broken", T + TEN_MINUTES))
            assertNull(b.record())
            val after = checkNotNull(b.store.session(a.nodeId))
            assertArrayEquals(before.root, after.root)
            assertEquals(before.peerBaseEpoch, after.peerBaseEpoch)
            assertNull("no prevRoot planted", after.prevRoot)
            assertTrue(b.sessions.debugSetLocalEpochs(a.nodeId).isEmpty())
        }

    /**
     * Revision 46: entry doesn't wait for consent. A v4 init from a peer outside the keep set (a stranger, or a peer in
     * `blockedNodeIds`) that opens enters it, and consent gates what this phone sends: its never-sealed session exports
     * no scope.
     */
    @Test
    fun aV4InitFromOutsideTheKeepSetEntersAndExportsNothing() =
        runTest {
            val (a, b) = pair()
            b.kept = false
            b.accepted = false
            a.ready = true
            val first = a.seal("hello")
            assertNotNull(first.r?.init?.pq)
            assertEquals("hello", text(b.open(first)))
            assertTrue(b.sessions.isInSet(a.nodeId))
            assertTrue("never sealed toward it: quiet", b.sessions.exportedRoots().none { it.peerId == a.nodeId })
            b.accepted = true
            assertTrue("the accept lets it export", b.sessions.exportedRoots().any { it.peerId == a.nodeId })
        }

    /**
     * §3, the security review: a fresh v4 init on an unsigned frame (a tick or a talk chunk) adds nothing, toward a peer
     * entering and toward a member alike, and enters nothing.
     */
    @Test
    fun anUnsignedFramesFreshInitAddsAndEntersNothing() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            val first = a.seal("hello")
            assertTrue(b.peek(first, signed = false) is OpenOutcome.Failed)
            assertFalse(
                b.sessions.commitOpen(b.nodeId, a.nodeId, a.ik.pub, checkNotNull(first.r), null, first.ct, AAD, T, signed = false) {},
            )
            assertNull("an unsigned init enters nothing", b.record())

            assertEquals("hello", text(b.open(first)))
            val before = checkNotNull(b.record())
            assertEquals("ok", text(a.open(b.seal("ok", T + 1), T + 1)))
            val fresh = a.reset(T + TEN_MINUTES)
            assertTrue(b.peek(fresh, T + TEN_MINUTES, signed = false) is OpenOutcome.Failed)
            assertFalse(
                b.sessions.commitOpen(
                    b.nodeId,
                    a.nodeId,
                    a.ik.pub,
                    checkNotNull(fresh.r),
                    null,
                    fresh.ct,
                    AAD,
                    T + TEN_MINUTES,
                    signed = false,
                ) {},
            )
            assertEquals(
                "a member adds nothing either",
                before.set.sessions.map { it.id },
                checkNotNull(b.record()).set.sessions.map { it.id },
            )
        }

    /**
     * §3, revision 45: matching comes before the lock. A locked pair whose §7 row holds a v4 root with the peer's classical
     * root still draining enters on a later frame of the v4 init; the peer's re-served classical first contact, whose
     * migrated session has no alias, matches its root id and opens: no refusal, no declaration owed.
     */
    @Test
    fun aDrainingClassicalRootStillOpensForALockedPeer() =
        runTest {
            val (a, b) = pair()
            val f0 = a.seal("f0")
            val f1 = a.seal("f1")
            assertNotNull("a classical first contact", f1.r?.init)
            assertEquals("f0", text(b.open(f0, via = b.classical)))
            assertEquals("hi", text(a.open(b.seal("hi").also { assertNull(b.record()) })))
            a.ready = true
            val reset = a.reset(T + TEN_MINUTES)
            val r2 = a.seal("r2", T + TEN_MINUTES)
            assertNotNull("still carrying the v4 init", r2.r?.init?.pq)
            assertEquals("reset", text(b.open(reset, T + TEN_MINUTES, via = b.classical)))
            val row = checkNotNull(b.store.session(a.nodeId))
            assertTrue("a v4 root with the classical one draining", row.rootIsPq && row.prevRoot != null && !row.prevRootIsPq)

            b.locked = true
            assertEquals("r2", text(b.open(r2, T + TWENTY_MINUTES)))
            assertTrue(b.sessions.isInSet(a.nodeId))
            assertEquals("f1", text(b.open(f1, T + THIRTY_MINUTES)))
            val set = checkNotNull(b.record()).set
            assertEquals(set.sessions.single { it.expiresAt != null }.id, checkNotNull(b.lastStep).sessionId)
            assertNull(set.owedDeclaration)
            assertTrue(checkNotNull(b.sessions.debugSet(a.nodeId)).contains("owed=-"))
        }

    /**
     * Revision 43 and D4: a re-seal the core asks for is persisted with its step and cleared once a run finished; one a
     * kill interrupted runs at the next start. While a run holds it the timer pass leaves it; a failed run backs off, so
     * the timer never re-runs it every 60 s past the core's burst bound (the crypto review).
     */
    @Test
    fun aResealIsPersistedWithItsStepAndBacksOffWhenARunFails() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            a.ready = true
            b.open(a.reset(T + TEN_MINUTES), T + TEN_MINUTES)
            assertTrue(checkNotNull(b.lastStep).effects.contains(SessionEffect.Reseal))
            assertTrue("owed until it ran", checkNotNull(b.record()).resealOwed)

            // A restart: a new facade over the same store, nothing in flight.
            val restarted =
                RatchetSessions(store = b.store, dhIdentityPriv = { b.ik.priv }, spkPrivFor = { null }, peerSpkId = { 1 })
            val start = T + TWENTY_MINUTES
            assertTrue(checkNotNull(restarted.stepSetTimers(start, restarted = true)[a.nodeId]).contains(SessionEffect.Reseal))
            val generation = checkNotNull(restarted.beginResealRun(a.nodeId)?.generation)
            assertNull("one run at a time", restarted.beginResealRun(a.nodeId)?.generation)
            assertTrue("in flight: the tick leaves it", restarted.stepSetTimers(start + MINUTE, false)[a.nodeId].orEmpty().isEmpty())
            val retryMs = RatchetSessions.RESEAL_RETRY_MS
            val fail1 = start + MINUTE
            restarted.endReseal(a.nodeId, generation, ok = false, now = fail1)

            suspend fun due(at: Long) = SessionEffect.Reseal in restarted.stepSetTimers(at, false)[a.nodeId].orEmpty()

            assertFalse("backing off", due(fail1 + retryMs - 1))
            assertTrue("past the first back-off", due(fail1 + retryMs))
            // A second failure at the first retry doubles the wait.
            val fail2 = fail1 + retryMs
            restarted.endReseal(a.nodeId, checkNotNull(restarted.beginResealRun(a.nodeId)?.generation), ok = false, now = fail2)
            assertFalse("doubled: not at one retry", due(fail2 + retryMs))
            assertTrue("doubled: at two", due(fail2 + 2 * retryMs))
            // Failures past the shift's own bound: the wait caps at the maximum, with no overflow.
            var at = fail2 + 2 * retryMs
            repeat(RatchetSessions.RESEAL_RETRY_SHIFT_MAX + 3) {
                restarted.endReseal(a.nodeId, checkNotNull(restarted.beginResealRun(a.nodeId)?.generation), ok = false, now = at)
                at += RatchetSessions.RESEAL_RETRY_MAX_MS
                assertTrue("never longer than the cap", due(at))
            }
            val last = at
            restarted.endReseal(a.nodeId, checkNotNull(restarted.beginResealRun(a.nodeId)?.generation), ok = false, now = last)
            assertFalse("capped: not before the maximum", due(last + RatchetSessions.RESEAL_RETRY_MAX_MS - 1))
            assertTrue("capped: at the maximum", due(last + RatchetSessions.RESEAL_RETRY_MAX_MS))

            val again = checkNotNull(restarted.beginResealRun(a.nodeId)?.generation)
            restarted.endReseal(a.nodeId, again, ok = true, now = last + RatchetSessions.RESEAL_RETRY_MAX_MS)
            assertFalse(checkNotNull(b.record()).resealOwed)
            assertTrue(restarted.stepSetTimers(last + 2 * RatchetSessions.RESEAL_RETRY_MAX_MS, false)[a.nodeId].orEmpty().isEmpty())
        }

    /**
     * Revision 173 (the crypto review): an accept's or `BlockListWatch`'s owed re-seal asks for a run that respects a
     * failed
     * run's back-off, read as the run is marked, so a run the minute pass failed just before isn't re-run inside it. A run
     * the core fires fresh still starts at once, and past the back-off the owed run goes.
     */
    @Test
    fun anOwedResealAskedAtAnEntryRespectsAFailedRunsBackOff() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            a.ready = true
            b.open(a.reset(T + TEN_MINUTES), T + TEN_MINUTES)
            assertTrue("owed", checkNotNull(b.record()).resealOwed)
            val start = T + TWENTY_MINUTES
            val failed = checkNotNull(b.sessions.beginResealRun(a.nodeId)).generation
            b.sessions.endReseal(a.nodeId, failed, ok = false, now = start)

            val retryMs = RatchetSessions.RESEAL_RETRY_MS
            assertNull("inside the back-off", b.sessions.beginResealRun(a.nodeId, respectBackOffAt = start + retryMs - 1))
            assertTrue(
                "nothing left in flight: the pass sees it due",
                SessionEffect.Reseal in b.sessions.stepSetTimers(start + retryMs, false)[a.nodeId].orEmpty(),
            )
            val past = checkNotNull(b.sessions.beginResealRun(a.nodeId, respectBackOffAt = start + retryMs)) { "past the back-off" }
            assertEquals("the same owed generation", failed, past.generation)
            b.sessions.endReseal(a.nodeId, past.generation, ok = true, now = start + retryMs)
            assertFalse(checkNotNull(b.record()).resealOwed)
        }

    /**
     * The crypto review (a): a set commit whose row write throws rolls back whole under the real transaction (the
     * transaction outer, as production wires it): no set rows, the classical row as it was, and nothing in flight. The
     * frame's re-delivery then enters and asks for its re-seal once. And (b): a run clears the owed mark only at the
     * generation it began at, so a step that asked again during the run keeps its ask owed for a kill to survive.
     */
    @Test
    fun aRolledBackCommitLeavesNothingAndARunClearsOnlyItsOwnGeneration() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            val before = checkNotNull(b.store.session(a.nodeId))
            a.ready = true
            val reset = a.reset(T + TEN_MINUTES)
            assertTrue(b.peek(reset, T + TEN_MINUTES) is OpenOutcome.Opened)
            val thrown =
                runCatching {
                    b.sessions.commitOpen(b.nodeId, a.nodeId, a.ik.pub, checkNotNull(reset.r), null, reset.ct, AAD, T + TEN_MINUTES) {
                        error("the row write failed")
                    }
                }
            assertTrue(thrown.isFailure)
            assertNull("rolled back: no set rows", b.record())
            val after = checkNotNull(b.store.session(a.nodeId))
            assertArrayEquals("the classical row as it was", before.root, after.root)
            assertEquals(before.peerBaseEpoch, after.peerBaseEpoch)
            assertTrue("nothing owed, nothing in flight", b.sessions.stepSetTimers(T + TWENTY_MINUTES, false).isEmpty())

            assertEquals("reset", text(b.open(reset, T + TWENTY_MINUTES)))
            assertEquals("the re-delivery asks once", 1, checkNotNull(b.lastStep).effects.count { it == SessionEffect.Reseal })
            assertTrue(checkNotNull(b.record()).resealOwed)

            val generation = checkNotNull(b.sessions.beginResealRun(a.nodeId)?.generation)
            val record = checkNotNull(b.record())
            b.store.storeSet(a.nodeId, SessionSetRecord(record.set, record.keys, record.enteredAt, record.resealGeneration + 1))
            assertTrue("the run reports the newer ask", b.sessions.endReseal(a.nodeId, generation, ok = true, now = T + TWENTY_MINUTES))
            assertTrue("the newer ask stays owed", checkNotNull(b.record()).resealOwed)

            // Revision 167 (§6): the end reports an ask made during the run only when the run finished, and only then.
            val failed = checkNotNull(b.sessions.beginResealRun(a.nodeId)?.generation)
            val owed = checkNotNull(b.record())
            b.store.storeSet(a.nodeId, SessionSetRecord(owed.set, owed.keys, owed.enteredAt, owed.resealGeneration + 1))
            assertFalse("a failed run reports none", b.sessions.endReseal(a.nodeId, failed, ok = false, now = T + TWENTY_MINUTES))
            val last = checkNotNull(b.sessions.beginResealRun(a.nodeId)?.generation)
            assertFalse("nothing asked during the run", b.sessions.endReseal(a.nodeId, last, ok = true, now = T + TWENTY_MINUTES))
            assertFalse("nothing owed", checkNotNull(b.record()).resealOwed)
        }

    /**
     * Revision 47 and §6's sender rule: a restored phone's own first init, with no previous root, migrates as the state
     * loss's declared session, and every frame it then seals under that session while the init rides carries
     * `FLAG_RESET`, not only the first. The peer reads it as a loss whichever copy lands first: the session is added
     * live, never receive-only behind a plain copy.
     */
    @Test
    fun aDeclaredSessionsFramesAllCarryTheFlag() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.stateLost = true
            assertNull(
                "before entry: a plain first contact on §7",
                b
                    .seal("first")
                    .r
                    ?.flags
                    ?.takeIf { it != 0 },
            )
            b.open(a.seal("from a"))
            val set = checkNotNull(b.record()).set
            assertEquals("the restored init is the declaration", set.sessions.single { it.ours }.id, set.declared)
            assertFalse(set.owesStateLoss)
            val follow = b.seal("second", T + 1)
            val again = b.seal("third", T + 2)
            assertNotNull(follow.r?.init)
            assertEquals(RatchetHeader.FLAG_RESET, checkNotNull(follow.r).flags and RatchetHeader.FLAG_RESET)
            assertEquals(RatchetHeader.FLAG_RESET, checkNotNull(again.r).flags and RatchetHeader.FLAG_RESET)

            // a, which never saw b's first frame, reads the follow-up as b's loss: added live.
            assertEquals("second", text(a.open(follow, T + 3)))
            val bsOnA = checkNotNull(a.record()).set.sessions.single { !it.ours }
            assertEquals(SessionState.LIVE, bsOnA.state)
            assertTrue(checkNotNull(a.lastStep).effects.contains(SessionEffect.LossHeard(bsOnA.id)))
        }

    /**
     * Revision 48: a restored phone meets a re-served v4 init it answered before the wipe ((d) drops it). Its frame passes
     * its AEAD on a scratch state, so the peer enters carrying the marked state loss; nothing is added, nothing delivered,
     * and the scratch wrote nothing. A copy whose AEAD fails on the scratch state enters nothing.
     */
    @Test
    fun anAnsweredInitThatPassesItsAeadEntersWithTheStateLoss() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            val reServed = a.seal("before the wipe")
            val alias = SessionId.ofEphemeral(checkNotNull(reServed.r?.init).eph)
            b.answered = listOf(alias)
            b.stateLost = true

            val broken =
                EncEnvelope(
                    reServed.v,
                    reServed.nonce,
                    reServed.ct.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() },
                    reServed.keys,
                    reServed.r,
                )
            assertTrue(b.peek(broken) is OpenOutcome.Failed)
            assertNull("a failed AEAD enters nothing", b.fail(broken, "broken"))
            assertNull(b.record())

            assertTrue("not delivered", b.peek(reServed) is OpenOutcome.Failed)
            assertFalse(b.sessions.commitOpen(b.nodeId, a.nodeId, a.ik.pub, checkNotNull(reServed.r), null, reServed.ct, AAD, T) {})
            assertNotNull("entered", b.fail(reServed, "re-served"))
            val set = checkNotNull(b.record()).set
            assertTrue("the marked state loss", set.stateLost)
            assertTrue("(d) adds nothing", set.sessions.isEmpty())
            assertEquals(DropReason.ANSWERED, set.dropped.single { it.names(alias) }.reason)
            assertTrue("the scratch wrote nothing", b.store.recvEpochs(a.nodeId, checkNotNull(reServed.r).se).isEmpty())
        }

    /**
     * The handoff condition (revision 31): a restored non-contact co-member's state loss survives a restart. The restore
     * marks every peer it reset; after a restart (the in-memory hold gone) the peer's first v4 init still enters with
     * `stateLost`, and the mark goes. With our own unconfirmed init on the row it migrates as the declared session
     * (revision 47); with none, the core owes the declaration.
     */
    @Test
    fun aRestoreMarkSurvivesARestart() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.sessions.markRestored(listOf(a.nodeId), T)
            // A restart: the in-memory hold (and any armed anchor) is gone; only the mark is left.
            b.stateLost = false
            b.open(a.seal("hello"))
            val set = checkNotNull(b.record()).set
            assertTrue(set.stateLost)
            assertTrue("no own init: the declaration is owed", set.owesStateLoss)
            assertFalse("the mark went with the entry", b.store.restoredMark(a.nodeId, T))

            val (c, d) = pair()
            c.ready = true
            d.ready = true
            val own = d.seal("our first init since the restore")
            assertNotNull(own.r?.init)
            d.sessions.markRestored(listOf(c.nodeId), T)
            d.open(c.seal("hello"))
            val declared = checkNotNull(d.record()).set
            assertEquals("revision 47: our own init is the declaration", declared.sessions.single { it.ours }.id, declared.declared)
            assertFalse(declared.owesStateLoss)
        }

    /**
     * The crypto review: after a restore, a re-served classical init from before the wipe that §7 adopted (a responder row,
     * confirmed at adoption) is no answer to our restore reset, so the peer's v4 init still enters with `stateLost`.
     */
    @Test
    fun aResponderRowAdoptedAfterARestoreKeepsTheStateLoss() =
        runTest {
            val (a, b) = pair()
            b.sessions.markRestored(listOf(a.nodeId), T)
            assertEquals("pre-wipe", text(b.open(a.seal("pre-wipe"))))
            val row = checkNotNull(b.store.session(a.nodeId))
            assertTrue("a responder row, confirmed at adoption", row.confirmed && !row.weAreInitiator)
            a.ready = true
            b.open(a.reset(T + TEN_MINUTES), T + TEN_MINUTES)
            assertTrue("still the restore's state loss", checkNotNull(b.record()).set.stateLost)
        }

    /**
     * The security review and the race the crypto review found: a signed v4 init that fails its AEAD, from a pinned peer
     * outside the set with no answered-init record, costs no key work in the entry check (no KEM seed, no prekey private
     * asked) and enters nothing; and for a member the entry check reports nothing and steps nothing, leaving its failure to
     * the member path.
     */
    @Test
    fun theAnsweredEntryCheckReturnsBeforeAnyKeyWork() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            val first = a.seal("hello")
            val broken =
                EncEnvelope(first.v, first.nonce, first.ct.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }, first.keys, first.r)
            val before = b.keyAsks
            val r = checkNotNull(broken.r)
            assertNull(b.sessions.commitAnsweredEntry(b.nodeId, a.nodeId, a.ik.pub, r, null, broken.ct, AAD, T, null, "broken"))
            assertEquals("no key work", before, b.keyAsks)
            assertNull(b.record())

            b.open(first)
            val member = checkNotNull(b.record())
            assertNull(b.sessions.commitAnsweredEntry(b.nodeId, a.nodeId, a.ik.pub, r, null, broken.ct, AAD, T, null, "broken"))
            assertEquals("a member's failure is the member path's", member, b.record())
        }

    /**
     * Option (d)'s record (§3): a peer's v4 init answered in the set is handed to the writer once its commit is done: the
     * init that enters, and one that adds a session. Never a frame of a session already held, never our own init, and
     * never a classical init or a peer outside the set.
     */
    @Test
    fun theAnsweredRecordTakesOnlyThePeersV4InitsAnsweredInTheSet() =
        runTest {
            val (a, b) = pair()
            assertEquals("classical", text(b.open(a.seal("classical"))))
            assertTrue("outside the set: nothing", b.answeredLog.isEmpty())
            assertEquals("hi", text(a.open(b.seal("hi"))))
            a.ready = true
            val reset = a.reset(T + TEN_MINUTES)
            val follow = a.seal("follow-up", T + TEN_MINUTES)
            b.open(reset, T + TEN_MINUTES)
            val alias = SessionId.ofEphemeral(checkNotNull(reset.r?.init).eph)
            assertEquals("the entering init", listOf(a.nodeId to alias), b.answeredLog)
            b.open(follow, T + TWENTY_MINUTES)
            assertEquals("a held session's frame answers nothing new", 1, b.answeredLog.size)
            // Our own init, opened in the set: c and d cross v4 inits, so each enters on the other's, then c opens d's next
            // frame. c records d's init alone, never its own, whichever of the two sessions d's frame rides.
            val (c, d) = pair()
            c.ready = true
            d.ready = true
            val fromC = c.seal("c first")
            val fromD = d.seal("d first")
            assertEquals("d first", text(c.open(fromD)))
            assertEquals("c first", text(d.open(fromC)))
            assertEquals("d again", text(c.open(d.seal("d again", T + TEN_MINUTES), T + TEN_MINUTES)))
            assertNotNull("c is in the set with d", c.record())
            val own = SessionId.ofEphemeral(checkNotNull(fromC.r?.init).eph)
            val theirs = SessionId.ofEphemeral(checkNotNull(fromD.r?.init).eph)
            assertEquals("c records d's init only", listOf(d.nodeId to theirs), c.answeredLog)
            assertTrue("c never records its own init", c.answeredLog.none { it.second == own })
        }

    /**
     * The restore's record reaches the entry through the restore mark (`ratchet_set_restored.answered`): a pre-wipe init
     * the restored file names is dropped as answered and enters its peer (revision 48); one answered after the backup's
     * snapshot is absent, so it is added again (§13's known edge).
     */
    @Test
    fun theRestoredRecordDropsItsInitsAndAnInitAfterTheSnapshotIsReAdded() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            val preWipe = a.seal("answered before the snapshot")
            val alias = SessionId.ofEphemeral(checkNotNull(preWipe.r?.init).eph)
            b.sessions.markRestored(listOf(a.nodeId), T, mapOf(a.nodeId to listOf(alias)))
            assertTrue(b.peek(preWipe) is OpenOutcome.Failed)
            assertNotNull("entered on the answered init", b.fail(preWipe, "pre-wipe"))
            val set = checkNotNull(b.record()).set
            assertTrue(set.stateLost)
            assertTrue("nothing added", set.sessions.isEmpty())
            assertEquals(DropReason.ANSWERED, set.dropped.single { it.names(alias) }.reason)

            val (c, d) = pair()
            c.ready = true
            val afterSnapshot = c.seal("answered after the snapshot")
            d.sessions.markRestored(listOf(c.nodeId), T, emptyMap())
            assertEquals("re-added: §13's edge", "answered after the snapshot", text(d.open(afterSnapshot)))
            assertEquals(1, checkNotNull(d.record()).set.sessions.size)
        }

    /**
     * Revisions 37, 48 and 53 without a state loss: our restore reset was answered (a confirmed initiator row) before the
     * peer's first v4 init, so no state loss is marked. The re-served answered init still counts as opened for entry
     * (revision 48, read literally): the peer enters with (d)'s ids applied, no state loss, nothing added and nothing
     * delivered, and the mark goes. A later fresh init then opens as usual.
     */
    @Test
    fun anAnsweredInitEntersWithoutAStateLossWhenOurRestoreResetWasAnswered() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            val preWipe = a.seal("answered before the snapshot")
            val alias = SessionId.ofEphemeral(checkNotNull(preWipe.r?.init).eph)
            a.db.ratchetDao().deleteSession(b.nodeId)
            val fresh = a.seal("a fresh init")
            assertFalse(alias == SessionId.ofEphemeral(checkNotNull(fresh.r?.init).eph))
            // Our restore reset, answered: a confirmed initiator row toward a.
            b.store.upsertSession(
                RatchetEngine.SessionState(
                    peerId = a.nodeId,
                    confirmed = true,
                    weAreInitiator = true,
                    root = RatchetCrypto.generateKeyPair().pub,
                    establishedAt = T,
                ),
            )
            b.sessions.markRestored(listOf(a.nodeId), T, mapOf(a.nodeId to listOf(alias)))

            assertTrue("not delivered", b.peek(preWipe, T + 1) is OpenOutcome.Failed)
            val r = checkNotNull(preWipe.r)
            assertNotNull(
                "entered on it",
                b.sessions.commitAnsweredEntry(b.nodeId, a.nodeId, a.ik.pub, r, null, preWipe.ct, AAD, T + 1, null, "pre"),
            )
            val set = checkNotNull(b.record()).set
            assertFalse("no state loss was marked", set.stateLost)
            assertEquals(DropReason.ANSWERED, set.dropped.single { it.names(alias) }.reason)
            assertTrue("nothing added from the answered init", set.sessions.none { it.alias == alias })
            assertFalse("the mark went", b.store.restoredMark(a.nodeId, T + 1))

            assertEquals("a fresh init", text(b.open(fresh, T + 2)))
        }

    /**
     * Revision 176, the re-accept: Bob answers Alice's declaration, loses his database key, re-pins her and accepts her
     * again. A re-served copy of the answered declaration then adds nothing: it enters Bob on the answered init (revision
     * 48) with a state loss (revision 183), owed. Bob's next seal mints its declaration as a new session, and every frame
     * of his opens at Alice.
     */
    @Test
    fun revision176AReAcceptedPeersReServedAnsweredInitAddsNothingAndEveryFrameOpens() = runTest { lostKeyThenReServe(acceptFirst = true) }

    /**
     * Revision 176, first use: as above, but the re-served copy reaches Bob while Alice is a stranger he pinned again by
     * first use, before any accept. It adds nothing all the same, and once he accepts her, his next seal mints the state
     * loss's declaration, which opens at Alice.
     */
    @Test
    fun revision176AFirstUsePinsReServedAnsweredInitAddsNothingBeforeAnyAccept() = runTest { lostKeyThenReServe(acceptFirst = false) }

    /**
     * Revision 176's cutoff on the facade: an init answered more than 48 h before the lost key isn't marked, while one
     * answered within the 48 h is, with the lost key's state loss (revision 183).
     */
    @Test
    fun revision176AnInitAnsweredMoreThan48hBeforeTheLossIsNotMarked() =
        runTest {
            val (a, b) = pair()
            for (side in listOf(a, b)) {
                side.ready = true
                side.pqOn = true
            }
            val early = a.seal("hello")
            assertEquals("hello", text(b.open(early)))
            val earlyAlias = SessionId.ofEphemeral(checkNotNull(early.r?.init).eph)
            assertEquals("hi", text(a.open(b.seal("hi", T + MINUTE), T + MINUTE)))
            val lateAt = T + ANSWERED_TTL - HOUR
            val declaration = (a.declare(lateAt, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed).envelope
            assertTrue("b answers the later init", b.open(declaration, lateAt) is OpenOutcome.Opened)
            val lateAlias = SessionId.ofEphemeral(checkNotNull(declaration.r?.init).eph)
            assertEquals("both answered", listOf(earlyAlias, lateAlias), b.answeredRecord.map { SessionId.of(it.alias) })
            val lostAt = T + ANSWERED_TTL + HOUR

            b.loseDatabaseKey(lostAt)
            assertEquals("only the init answered within 48 h", listOf(lateAlias), b.store.restoredAnswered(a.nodeId, lostAt))
            assertFalse(earlyAlias == lateAlias)
            assertTrue("a state loss (revision 183)", b.store.restoredMark(a.nodeId, lostAt))
            assertTrue("of the lost key's kind", b.store.lostKeyMark(a.nodeId, lostAt))
        }

    /**
     * Alice and Bob in the set; Alice declares and Bob answers under her declaration; Bob loses his database key and is
     * outside the keep set until he accepts her, which [acceptFirst] has come before the re-served copy of her declaration.
     */
    private suspend fun lostKeyThenReServe(acceptFirst: Boolean) {
        val (alice, bob) = pair()
        for (side in listOf(alice, bob)) {
            side.ready = true
            side.pqOn = true
        }
        assertEquals("hello", text(bob.open(alice.seal("hello"))))
        assertEquals("hi", text(alice.open(bob.seal("hi", T + MINUTE), T + MINUTE)))
        val declaration = (alice.declare(T + TEN_MINUTES, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed).envelope
        assertTrue("bob adds alice's declaration", bob.open(declaration, T + TEN_MINUTES) is OpenOutcome.Opened)
        val declared = SessionId.ofEphemeral(checkNotNull(declaration.r?.init).eph)
        assertTrue("bob's record holds his answer", bob.answeredRecord.any { SessionId.of(it.alias) == declared })
        for ((i, body) in listOf("answered", "and on").withIndex()) {
            val at = T + TEN_MINUTES + (i + 1) * MINUTE
            assertEquals(body, text(alice.open(bob.seal(body, at), at)))
        }
        assertTrue(
            "alice holds her declaration, answered",
            checkNotNull(alice.record()).set.sessions.any { it.alias == declared },
        )

        val lostAt = T + TWENTY_MINUTES
        bob.loseDatabaseKey(lostAt)
        assertNull("the loss took bob's set", bob.record())
        // Pinned again by first use at her profile, a stranger until he accepts her.
        bob.kept = acceptFirst
        val reServed = bob.deliver(declaration, "declaration", lostAt + MINUTE)
        assertTrue("the re-served answered init isn't delivered again: $reServed", reServed is OpenOutcome.Failed)
        val entered = checkNotNull(bob.record()) { "the answered init entered bob" }.set
        assertTrue("it added nothing: ${entered.sessions}", entered.sessions.none { it.alias == declared })
        assertEquals(DropReason.ANSWERED, entered.dropped.single { it.names(declared) }.reason)
        assertTrue("a state loss (revision 183)", entered.stateLost)
        assertTrue("owed, nothing minted yet: no reset after the wipe", entered.owesStateLoss)

        bob.kept = true
        var at = lostAt + 2 * MINUTE
        val next = bob.seal("after the loss", at)
        val init = checkNotNull(next.r?.init) { "bob's next seal starts a session" }
        assertNotEquals("a new one", declared, SessionId.ofEphemeral(init.eph))
        assertTrue("the state loss's declaration, flagged", (checkNotNull(next.r).flags and RatchetHeader.FLAG_RESET) != 0)
        for (body in listOf("after the loss", "still here", "and here")) {
            val env = if (body == "after the loss") next else bob.seal(body, at)
            assertEquals("bob's frame opens at alice", body, text(alice.open(env, at)))
            at += MINUTE
        }
        assertTrue("a re-served copy again adds nothing", bob.deliver(declaration, "declaration", at) is OpenOutcome.Failed)
        assertTrue(checkNotNull(bob.record()).set.sessions.none { it.alias == declared })
        assertEquals("bob's frame after it opens at alice", "last", text(alice.open(bob.seal("last", at + MINUTE), at + MINUTE)))
        assertEquals("one declaration", 1, checkNotNull(bob.record()).set.sessions.count { it.ours && it.flagged })
    }

    /**
     * Revision 183: after a lost key, frames of the peer's reach this phone before any accept. The state loss is owed from
     * the entry, nothing is minted while the peer is outside the keep set, and once it is accepted exactly one
     * declaration goes, which the peer opens.
     */
    @Test
    fun revision183ALostKeysStateLossIsMintedOnlyAfterTheAcceptAndOnce() =
        runTest {
            val lost = lostKeyAfterAnsweringADeclaration()
            val (alice, bob) = lost.alice to lost.bob
            var at = lost.lostAt + MINUTE
            bob.kept = false
            bob.deliver(lost.declaration, "declaration", at)
            for (body in listOf("while you were away", "and again")) {
                at += MINUTE
                bob.deliver(alice.seal(body, at), body, at)
            }
            val owed = checkNotNull(bob.record()).set
            assertTrue("owed from the entry", owed.owesStateLoss)
            assertEquals("nothing due before the accept", emptyList<String>(), bob.sessions.declarationsDue())
            assertEquals("nothing minted", 0, owed.sessions.count { it.ours })

            bob.kept = true
            assertEquals("due once accepted", listOf(alice.nodeId), bob.sessions.declarationsDue())
            at += MINUTE
            val minted = bob.declare(at, RatchetSessions.ResetCause.OWED_DECLARATION) as ResetSeal.Sealed
            assertEquals("nothing due after it", emptyList<String>(), bob.sessions.declarationsDue())
            alice.open(minted.envelope, at)
            at += MINUTE
            assertEquals("bob's DM opens at alice", "back", text(alice.open(bob.seal("back", at), at)))
            assertEquals("exactly one declaration", 1, checkNotNull(bob.record()).set.sessions.count { it.ours && it.flagged })
        }

    /** Revision 183 (§10, §13): a lost key whose record names no init of the peer's marks no state loss toward it. */
    @Test
    fun revision183APeerTheRecordDoesNotNameGetsNoStateLoss() =
        runTest {
            val (a, b) = pair()
            for (side in listOf(a, b)) {
                side.ready = true
                side.pqOn = true
            }
            b.loseDatabaseKey(T)
            assertFalse("no mark", b.store.restoredMark(a.nodeId, T))
            assertEquals("hello", text(b.open(a.seal("hello", T + MINUTE), T + MINUTE)))
            assertFalse("no state loss", checkNotNull(b.record()).set.stateLost)
        }

    /** Revision 183 (§3, revision 181): an owed lost-key state loss outlives a loss the peer declares meanwhile. */
    @Test
    fun revision183AnOwedStateLossOutlivesAHeardLoss() =
        runTest {
            val lost = lostKeyAfterAnsweringADeclaration()
            val (alice, bob) = lost.alice to lost.bob
            var at = lost.lostAt + MINUTE
            bob.kept = false
            bob.deliver(lost.declaration, "declaration", at)
            assertTrue(checkNotNull(bob.record()).set.owesStateLoss)
            at += TEN_MINUTES
            val again = (alice.declare(at, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed).envelope
            assertTrue("bob hears alice's new loss", bob.open(again, at) is OpenOutcome.Opened)
            val set = checkNotNull(bob.record()).set
            assertTrue("the heard loss added", set.sessions.any { it.heardLoss })
            assertTrue("the state loss stays owed", set.owesStateLoss)
        }

    /**
     * Revision 183's exception: a classical session this phone started after the loss, which the peer confirmed (a
     * confirmed initiator §7 row), leaves no state loss at entry, and the entry clears the lost key's mark.
     */
    @Test
    fun revision183AConfirmedClassicalSessionStartedSinceTheLossLeavesNoStateLoss() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            val preWipe = a.seal("answered before the loss")
            val alias = SessionId.ofEphemeral(checkNotNull(preWipe.r?.init).eph)
            b.store.upsertSession(
                RatchetEngine.SessionState(
                    peerId = a.nodeId,
                    confirmed = true,
                    weAreInitiator = true,
                    root = RatchetCrypto.generateKeyPair().pub,
                    establishedAt = T,
                ),
            )
            b.sessions.markAnsweredBeforeLoss(mapOf(a.nodeId to listOf(alias)), T)
            assertTrue("the lost key's mark", b.store.lostKeyMark(a.nodeId, T))

            val r = checkNotNull(preWipe.r)
            assertNotNull(
                "entered on the answered init",
                b.sessions.commitAnsweredEntry(b.nodeId, a.nodeId, a.ik.pub, r, null, preWipe.ct, AAD, T + 1, null, "pre"),
            )
            assertFalse("no state loss", checkNotNull(b.record()).set.stateLost)
            assertFalse("the mark went", b.store.lostKeyMark(a.nodeId, T + 1))
        }

    /**
     * Revision 183: under a lost key's state loss, this phone's own pending classical reset (sent after the loss, before
     * the peer was kept, and refused by its lock) migrates plain at entry: nothing declared, the state loss owed.
     */
    @Test
    fun revision183OurPendingClassicalResetNeverBecomesTheDeclaredSession() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            val preWipe = a.seal("answered before the loss")
            val alias = SessionId.ofEphemeral(checkNotNull(preWipe.r?.init).eph)
            val reset =
                RatchetEngine.SessionState(
                    peerId = a.nodeId,
                    confirmed = false,
                    weAreInitiator = true,
                    root = RatchetCrypto.generateKeyPair().pub,
                    establishedAt = T,
                    initEphPub = RatchetCrypto.generateKeyPair().pub,
                    initPkid = 1,
                    lastResetSentAt = T,
                )
            b.store.upsertSession(reset)
            b.sessions.markAnsweredBeforeLoss(mapOf(a.nodeId to listOf(alias)), T)

            val r = checkNotNull(preWipe.r)
            assertNotNull(
                "entered on the answered init",
                b.sessions.commitAnsweredEntry(b.nodeId, a.nodeId, a.ik.pub, r, null, preWipe.ct, AAD, T + 1, null, "pre"),
            )
            val set = checkNotNull(b.record()).set
            assertNull("nothing declared", set.declared)
            assertTrue("the state loss is owed", set.owesStateLoss)
            val classical = set.sessions.single { it.ours && it.kind == Kind.CLASSICAL }
            assertFalse("our classical reset migrated unflagged", classical.flagged)
        }

    /** What [lostKeyAfterAnsweringADeclaration] leaves: the pair, Alice's answered declaration, and the loss's time. */
    private class LostKey(
        val alice: Side,
        val bob: Side,
        val declaration: EncEnvelope,
        val lostAt: Long,
    )

    /** Alice and Bob in the set; Alice declares and Bob answers under it; then Bob loses his database key. */
    private suspend fun lostKeyAfterAnsweringADeclaration(): LostKey {
        val (alice, bob) = pair()
        for (side in listOf(alice, bob)) {
            side.ready = true
            side.pqOn = true
        }
        assertEquals("hello", text(bob.open(alice.seal("hello"))))
        assertEquals("hi", text(alice.open(bob.seal("hi", T + MINUTE), T + MINUTE)))
        val declaration = (alice.declare(T + TEN_MINUTES, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed).envelope
        assertTrue(bob.open(declaration, T + TEN_MINUTES) is OpenOutcome.Opened)
        assertEquals("answered", text(alice.open(bob.seal("answered", T + TEN_MINUTES + MINUTE), T + TEN_MINUTES + MINUTE)))
        bob.loseDatabaseKey(T + TWENTY_MINUTES)
        return LostKey(alice, bob, declaration, T + TWENTY_MINUTES)
    }

    /**
     * Option (d) records the inits answered in the set of either kind (§3, the crypto review): a classical init a set peer
     * adds is recorded, and after a restore and re-entry its re-serve is dropped as answered.
     */
    @Test
    fun aClassicalInitAnsweredInTheSetIsRecordedAndDroppedAfterARestore() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.open(a.seal("v4 first"))
            a.db.ratchetDao().deleteSession(b.nodeId)
            a.ready = false
            val classical = a.seal("classical")
            assertNull(classical.r?.init?.pq)
            assertEquals("classical", text(b.open(classical, T + 1)))
            val alias = SessionId.ofEphemeral(checkNotNull(classical.r?.init).eph)
            assertTrue("recorded", b.answeredLog.any { it.second == alias })

            // The restore: b's ratchet state goes, the mark carries the record; a's fresh v4 init re-enters.
            b.store.deletePeer(a.nodeId)
            b.sessions.markRestored(listOf(a.nodeId), T + 2, mapOf(a.nodeId to b.answeredLog.map { it.second }))
            a.db.ratchetDao().deleteSession(b.nodeId)
            a.ready = true
            b.open(a.seal("v4 again", T + 3), T + 3)
            assertEquals(
                DropReason.ANSWERED,
                checkNotNull(b.record())
                    .set.dropped
                    .single { it.names(alias) }
                    .reason,
            )
            val before = checkNotNull(b.record()).set.sessions.map { it.id }
            assertTrue("its re-serve is dropped", b.peek(classical, T + 4) is OpenOutcome.Failed)
            assertEquals(before, checkNotNull(b.record()).set.sessions.map { it.id })
        }

    /** Revision 43: an init whose key agreement throws (a low-order ephemeral) counts nothing, rejected like a bad header. */
    @Test
    fun aThrowingKeyAgreementCountsNothing() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.open(a.seal("hello"))
            val good = a.reset(T + TEN_MINUTES)
            val r = checkNotNull(good.r)
            val init = checkNotNull(r.init)
            val lowOrder =
                EncEnvelope(
                    good.v,
                    good.nonce,
                    good.ct,
                    good.keys,
                    RatchetHeader(r.se, r.ek, r.pe, r.n, RatchetInit(ByteArray(32), init.pkid, init.at, init.pq), r.flags),
                )
            assertEquals(OpenOutcome.Failed.BAD_HEADER, b.peek(lowOrder, T + TEN_MINUTES))
            assertNull("nothing stepped", b.fail(lowOrder, "low", T + TEN_MINUTES))
            assertTrue(checkNotNull(b.record()).set.undecryptable.isEmpty())
        }

    /**
     * §4 with the fingerprint (revision 34) and §2's supersession: after entry the old era's tail still opens under the
     * migrated session. A sentinel skipped key opens its frame, is deleted under the stored row's fingerprint (never the
     * frame's `ek`) and stamps nothing; a frame on the stamped `peerBaseEpoch` row is an exact match and stamps every
     * epoch of that session minted before the one it was sealed against; a duplicate opens nothing and moves no stamp.
     */
    @Test
    fun theOldEraOpensUnderTheMigratedSessionAndStampsOnlyInEra() =
        runTest {
            val (a, b) = pair()
            val tail = classicalPairWithATail(a, b)
            a.ready = true
            b.open(a.reset(T + TEN_MINUTES), T + TEN_MINUTES)
            val migrated =
                checkNotNull(b.record())
                    .set.sessions
                    .single { it.migrated }
                    .id

            assertEquals("L1", text(b.open(tail[0], T + TWENTY_MINUTES)))
            assertEquals(migrated, checkNotNull(b.lastStep).sessionId)
            assertTrue("a sentinel key stamps nothing", b.sessions.debugSetLocalEpochs(a.nodeId).all { it.supersededAt == null })
            assertEquals("its key went with the open", OpenOutcome.Failed.DUPLICATE, b.peek(tail[0], T + TWENTY_MINUTES))

            assertEquals("L4", text(b.open(tail[3], T + THIRTY_MINUTES)))
            val epochs = b.sessions.debugSetLocalEpochs(a.nodeId).associateBy { it.epoch }
            assertEquals("minted before epoch 2", T + THIRTY_MINUTES, epochs.getValue(1).supersededAt)
            assertNull(epochs.getValue(2).supersededAt)

            assertEquals(OpenOutcome.Failed.DUPLICATE, b.peek(tail[3], T + FORTY_MINUTES))
            assertEquals(
                T + THIRTY_MINUTES,
                b.sessions
                    .debugSetLocalEpochs(a.nodeId)
                    .single { it.epoch == 1 }
                    .supersededAt,
            )
        }

    /**
     * Crossing v4 first contacts (§3, §4, §5): each side enters with its own pending init migrated and adds the other's
     * live, seals under the other's (live before pending), and each side's pending session is confirmed by the other's
     * fresh open under it, found by the trial across held sessions. The step is applied on commit only.
     */
    @Test
    fun crossingInitsAddAndConfirmAcrossTheTrial() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            val fromA = a.seal("from a")
            val fromB = b.seal("from b")
            assertEquals("from a", text(b.open(fromA)))
            assertEquals("from b", text(a.open(fromB)))
            val bSet = checkNotNull(b.record()).set
            assertEquals(SessionState.PENDING, bSet.sessions.single { it.ours }.state)
            assertEquals(SessionState.LIVE, bSet.sessions.single { !it.ours }.state)

            // b seals under a's session; a's trial tries its send session (b's) first, then its own pending one.
            val reply = b.seal("reply", T + 1)
            assertNull("under a's root as its responder: no init", reply.r?.init)
            val before = checkNotNull(a.record())
            assertTrue(a.peek(reply, T + 1) is OpenOutcome.Opened)
            assertEquals("a peek steps nothing", before, a.record())
            assertEquals("reply", text(a.open(reply, T + 1)))
            val ours = checkNotNull(a.record()).set.sessions.single { it.ours }
            assertEquals(SessionState.LIVE, ours.state)
            assertTrue(checkNotNull(a.lastStep).effects.contains(SessionEffect.Confirmed(ours.id)))
            assertEquals(ours.id, checkNotNull(a.lastStep).sessionId)

            // Both ids agree across the pair (§2): the same two sessions on both sides.
            assertEquals(
                checkNotNull(a.record())
                    .set.sessions
                    .map { it.id }
                    .toSet(),
                checkNotNull(b.record())
                    .set.sessions
                    .map { it.id }
                    .toSet(),
            )
        }

    /**
     * §3's lock and §6 on a set peer: a classical init from a locked peer opens nothing and adds nothing. The peek steps
     * nothing; the failure's commit declares (owed in the core until the caller mints it) and, the init being flagged, re-seals once. A
     * second copy is covered: no declaration and no re-seal again (revisions 17 and 26).
     */
    @Test
    fun aLockRefusalDeclaresOnceOnCommitOnly() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            a.ready = true
            b.open(a.reset(T + TEN_MINUTES), T + TEN_MINUTES)
            assertEquals("ok", text(a.open(b.seal("ok", T + TEN_MINUTES), T + TEN_MINUTES)))
            // a falls back to classical and resets; b has pinned a and keeps it: locked.
            a.ready = false
            b.locked = true
            val classical = a.reset(T + SEVEN_HOURS)
            assertNull(classical.r?.init?.pq)
            val before = checkNotNull(b.record())
            assertEquals(OpenOutcome.Failed.DOWNGRADE_REFUSED, b.peek(classical, T + SEVEN_HOURS))
            assertEquals(before, b.record())

            val effects = checkNotNull(b.fail(classical, "f1", T + SEVEN_HOURS))
            assertTrue(effects.contains(SessionEffect.DeclareLoss(LossCause.LOCK)))
            assertTrue(effects.contains(SessionEffect.Reseal))
            assertEquals(LossCause.LOCK, checkNotNull(b.record()).set.owedDeclaration)
            assertEquals("nothing added", before.set.sessions.map { it.id }, checkNotNull(b.record()).set.sessions.map { it.id })

            val again = checkNotNull(b.fail(classical, "f1-copy", T + SEVEN_HOURS + TEN_MINUTES))
            assertFalse(again.any { it is SessionEffect.DeclareLoss || it == SessionEffect.Reseal })
        }

    /**
     * The readers of the classical row read the set for a set peer (§10, revisions 35 and 36): the view is the send
     * session's, the era gates are off (no retired base), its scopes come from its sessions, and FSR §7's reset is declined for it.
     */
    @Test
    fun theReadersReadTheSet() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            a.ready = true
            b.open(a.reset(T + TEN_MINUTES), T + TEN_MINUTES)
            val record = checkNotNull(b.record())
            val live = record.set.sessions.single { it.state == SessionState.LIVE }
            val liveRoot = record.keys.getValue(live.id).root
            assertArrayEquals(liveRoot, checkNotNull(b.sessions.sessionFor(a.nodeId)).root)
            assertNull(b.sessions.retiredBase(a.nodeId, 1))
            val exported = b.sessions.exportedRoots().single { it.peerId == a.nodeId }
            assertEquals(
                "every held session exports, in add order",
                record.set.sessions.map { exportOf(record.keys.getValue(it.id).root) },
                exported.sessions.map { it.exportRoot.toList() },
            )
            assertNull("no drain slot", exported.prevPairwiseRoot)
            assertEquals(
                "the session a frame last opened under anchors the unit (revision 118)",
                exportOf(liveRoot),
                exported.sessions
                    .single { it.unitIndex == 0 }
                    .exportRoot
                    .toList(),
            )
            b.clock = T + SEVEN_HOURS
            val reset = b.sessions.sealResetDm(a.nodeId, a.ik.pub, b.prekey(), "r".toByteArray(), AAD, T + SEVEN_HOURS)
            assertTrue(reset is ResetSeal.Declined)
            assertTrue(b.debugSetLine()?.startsWith("sessions=[") == true)
        }

    private suspend fun Side.debugSetLine() = sessions.debugSet(peer.nodeId)

    /**
     * `forget` clears a set-only peer (no classical row): it must not depend on one. And with no row and nothing the
     * bridge can make one from, a seal toward a set peer never starts a classical session (§1): it waits.
     */
    @Test
    fun forgetClearsASetOnlyPeerAndASealNeverStartsClassical() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.open(a.seal("hello"))
            assertTrue(b.sessions.isInSet(a.nodeId))
            // Drop the bridge's row: the peer is in the set alone, and its one session is the peer's (a seal would use it).
            b.db.ratchetDao().deleteSession(a.nodeId)
            assertNull(b.store.session(a.nodeId))
            val record = checkNotNull(b.record())
            b.store.storeSet(a.nodeId, SessionSetRecord(record.set.copy(sessions = emptyList()), emptyMap(), record.enteredAt))
            assertNull(
                "nothing to seal under and no classical start",
                b.sessions.sealDm(a.nodeId, a.ik.pub, b.prekey(), "x".toByteArray(), AAD, T),
            )
            assertNull(b.store.session(a.nodeId))

            assertTrue(b.sessions.forget(a.nodeId))
            assertFalse(b.sessions.isInSet(a.nodeId))
            assertNull(b.record())
        }

    // --- step 3: the seal path reads the core (contract §5, §6, §10, §12) ---

    /** A plain sealDm toward the peer, or null when the core seals nothing. */
    private suspend fun Side.trySeal(
        text: String,
        now: Long = T,
        confirmedOnly: Boolean = false,
    ): EncEnvelope? {
        clock = now
        return sessions.sealDm(peer.nodeId, peer.ik.pub, prekey(), text.toByteArray(), AAD, now, confirmedOnly = confirmedOnly)
    }

    /** An answer ([RatchetSessions.sealAnswer]) toward the peer: a ✓✓'s seal. */
    private suspend fun Side.answer(now: Long = T): RatchetSessions.AnswerSeal {
        clock = now
        return sessions.sealAnswer(peer.nodeId, peer.ik.pub, prekey(), "tick".toByteArray(), AAD, now)
    }

    /** [RatchetSessions.sealResetDm] toward the peer for [cause], ctl 1's plaintext. */
    private suspend fun Side.declare(
        now: Long,
        cause: RatchetSessions.ResetCause,
    ): ResetSeal {
        clock = now
        return sessions.sealResetDm(peer.nodeId, peer.ik.pub, prekey(), "ctl1".toByteArray(), AAD, now, cause)
    }

    /**
     * §5: a set peer's seal goes under the core's send session, on that session's own chain, its fresh epoch minted into
     * the set's own local epochs (§2), never `ratchet_local_epochs`, and no classical row is written for it.
     */
    @Test
    fun aSetPeersSealGoesUnderTheSendSessionsOwnChainAndEpochs() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            assertEquals("hello", text(b.open(a.seal("hello"))))
            val live = checkNotNull(b.record()).set.sessions.single()
            assertEquals(SessionState.LIVE, live.state)

            val reply = b.seal("reply", T + 1)
            assertNull("under the peer's session: no init rides", reply.r?.init)
            assertEquals("reply", text(a.open(reply, T + 2)))
            val keys = checkNotNull(b.record()).keys.getValue(live.id)
            assertEquals("the session's own chain stepped", 1, keys.sendCount)
            val epochs = b.sessions.debugSetLocalEpochs(a.nodeId)
            assertEquals(
                "its fresh epoch in the set's table, for that session",
                listOf(live.id to keys.sendEpoch),
                epochs.map {
                    it.sessionId to
                        it.epoch
                },
            )
            assertNull("no classical row written", b.store.session(a.nodeId))
            assertTrue("no classical epoch either", b.store.debugLocalEpochs(a.nodeId).isEmpty())
            assertEquals("the view reads the set", RatchetCrypto.rootTag(keys.root), b.sessions.rootTagFor(a.nodeId))
        }

    /**
     * Seed 9083's trace: a set session's first epoch is numbered past every classical epoch held for the peer, so it never
     * shadows a §7-era key the open path falls back to (`ratchet_local_epochs`). The peer's session added at entry starts
     * with no send epoch; our first seal under it mints an epoch above the classical ones, and the peer's old tail, sealed
     * against a classical epoch, still opens.
     */
    @Test
    fun aSessionsFirstSetEpochIsNumberedPastEveryClassicalEpoch() =
        runTest {
            val (a, b) = pair()
            val tail = classicalPairWithATail(a, b)
            val classicalHighest = checkNotNull(b.store.highestLocalEpoch(a.nodeId))
            a.ready = true
            assertEquals("reset", text(b.open(a.reset(T + TEN_MINUTES), T + TEN_MINUTES)))
            val added = checkNotNull(b.record()).set.sessions.single { !it.migrated }

            val first = b.seal("under the added session", T + TWENTY_MINUTES)
            assertTrue("numbered past the classical epochs", checkNotNull(first.r).se > classicalHighest)
            assertEquals(
                added.id,
                b.sessions
                    .debugSetLocalEpochs(a.nodeId)
                    .first { it.epoch == checkNotNull(first.r).se }
                    .sessionId,
            )
            assertEquals("the old tail still opens", "L4", text(b.open(tail[3], T + TWENTY_MINUTES)))
        }

    /**
     * The crossing v4 starts of a relay-only pair (round-3 diagnosis): our own v4 PENDING (its init gone out), the peer's v4
     * LIVE, and the classical session LIVE. Stored for [b] toward [a]; the tags of our pending and the peer's v4.
     */
    private suspend fun crossingRecord(
        a: Side,
        b: Side,
        // Our pending session's prekeys: a send candidate when they are the pinned ones (and [b] is ready).
        ourPrekeys: Prekeys? = null,
    ): Pair<Long, Long> {
        fun session(
            fill: Int,
            kind: Kind,
            ours: Boolean,
            state: SessionState,
            activeAt: Long,
        ) = Session(
            id = SessionId.of(ByteArray(SessionId.SIZE) { fill.toByte() }),
            kind = kind,
            ours = ours,
            state = state,
            flagged = false,
            initAt = T,
            arrivedAt = T,
            addedAt = T,
            lastActivityAt = activeAt,
            agingSince = null,
            prekeys = null,
            rootTag = null,
            migrated = false,
        )
        val classical = session(1, Kind.CLASSICAL, false, SessionState.LIVE, T + 1)
        val peers = session(2, Kind.POST_QUANTUM, false, SessionState.LIVE, T + 5)
        val ours = session(3, Kind.POST_QUANTUM, true, SessionState.PENDING, T + 4).copy(prekeys = ourPrekeys)

        fun root(s: Session) = ByteArray(32) { i -> (s.id.toByteArray()[0] * 7 + i).toByte() }
        val keys =
            mapOf(
                classical.id to SessionKeys(root = root(classical), confirmed = true),
                peers.id to SessionKeys(root = root(peers), confirmed = true),
                ours.id to SessionKeys(root = root(ours), confirmed = false, initEphPub = ByteArray(32) { 9 }),
            )
        b.store.storeSet(a.nodeId, SessionSetRecord(PeerSessions(sessions = listOf(classical, peers, ours)), keys, enteredAt = T))
        return RatchetCrypto.rootTag(root(ours)) to RatchetCrypto.rootTag(root(peers))
    }

    /** One session for [storeSessions]: its fill byte names it; [initOut] gives our pending session its init's ephemeral. */
    private class Spec(
        val fill: Int,
        val kind: Kind,
        val ours: Boolean,
        val state: SessionState,
        val activeAt: Long,
        val confirmed: Boolean,
        val initOut: Boolean = false,
        val flagged: Boolean = false,
        val expiresAt: Long? = null,
        val lastPeerSentAt: Long? = null,
        val sendEpoch: Int = 0,
        val migrated: Boolean = false,
        val prekeys: Prekeys? = null,
    )

    /** Stores [specs] as [b]'s record toward [a] ([declared] names the standing declaration); each session's root, by fill. */
    private suspend fun storeSessions(
        a: Side,
        b: Side,
        vararg specs: Spec,
        declared: Int? = null,
    ): Map<Int, ByteArray> {
        val roots = specs.associate { it.fill to ByteArray(32) { i -> (it.fill * 11 + i).toByte() } }
        val sessions =
            specs.map {
                Session(
                    id = SessionId.of(ByteArray(SessionId.SIZE) { _ -> it.fill.toByte() }),
                    kind = it.kind,
                    ours = it.ours,
                    state = it.state,
                    flagged = it.flagged,
                    initAt = T,
                    arrivedAt = T,
                    addedAt = T,
                    lastActivityAt = it.activeAt,
                    agingSince = null,
                    prekeys = it.prekeys,
                    rootTag = null,
                    migrated = it.migrated,
                    expiresAt = it.expiresAt,
                    lastPeerSentAt = it.lastPeerSentAt,
                )
            }
        val keys =
            sessions.zip(specs).associate { (session, spec) ->
                session.id to
                    SessionKeys(
                        root = roots.getValue(spec.fill),
                        confirmed = spec.confirmed,
                        initEphPub = if (spec.initOut) ByteArray(32) { 9 } else null,
                        sendEpoch = spec.sendEpoch,
                    )
            }
        val declaredId = declared?.let { fill -> sessions.single { it.id == SessionId.of(ByteArray(SessionId.SIZE) { fill.toByte() }) }.id }
        b.store.storeSet(a.nodeId, SessionSetRecord(PeerSessions(sessions = sessions, declared = declaredId), keys, enteredAt = T))
        return roots
    }

    private fun exportOf(root: ByteArray) = RatchetCrypto.exportRoot(root).toList()

    /** [b]'s export toward [a], or null when nothing exports. */
    private suspend fun exportFor(
        a: Side,
        b: Side,
    ) = b.sessions.exportedRoots().singleOrNull { it.peerId == a.nodeId }

    /** Each exported scope's unit mark, by the fill of the [storeSessions] root it derives from. */
    private fun RatchetSessions.ExportedRoots.marks(roots: Map<Int, ByteArray>): Map<Int, Int?> =
        roots.mapValues { (_, root) -> sessions.single { it.exportRoot.toList() == exportOf(root) }.unitIndex }

    /**
     * The session-set contract §11 (revision 100): every held session with keys exports its own scope, in add order and
     * in any state, with its place in the unit; nothing drains through a second slot. The per-peer root is the unit anchor's.
     */
    @Test
    fun everyHeldSessionExportsItsOwnScopeInAddOrder() =
        runTest {
            val (a, b) = pair()
            val roots =
                storeSessions(
                    a,
                    b,
                    Spec(1, Kind.CLASSICAL, ours = true, state = SessionState.LIVE, activeAt = T + 5, confirmed = true),
                    Spec(2, Kind.CLASSICAL, ours = false, state = SessionState.RECEIVE_ONLY, activeAt = T + 3, confirmed = true),
                    Spec(
                        3,
                        Kind.POST_QUANTUM,
                        ours = true,
                        state = SessionState.PENDING,
                        activeAt = T + 4,
                        confirmed = false,
                        initOut = true,
                    ),
                )
            val exported = checkNotNull(exportFor(a, b))
            assertEquals(listOf(1, 2, 3).map { exportOf(roots.getValue(it)) }, exported.sessions.map { it.exportRoot.toList() })
            assertEquals(listOf(1, 2, 3).map { RatchetCrypto.rootTag(roots.getValue(it)) }, exported.sessions.map { it.rootTag })
            assertEquals(
                "the anchor only: our pending start names no prekeys, so it isn't sent under",
                mapOf(1 to 0, 2 to null, 3 to null),
                exported.marks(roots),
            )
            assertEquals("the per-peer root is the anchor's", exportOf(roots.getValue(1)), exported.pairwiseRoot.toList())
            assertNull(exported.prevPairwiseRoot)
            assertEquals(0L, exported.prevRootExpiresAt)
            assertTrue(exported.confirmed)
            assertNull(exported.pendingResetInit)
        }

    /** The unit marks in the crossing state: the anchor first in add order, then the send session (§5: post-quantum, live). */
    @Test
    fun theUnitMarksInTheCrossingState() =
        runTest {
            val (a, b) = pair()
            crossingRecord(a, b)
            val record = checkNotNull(b.record())
            val exported = checkNotNull(exportFor(a, b))
            assertEquals(listOf(0, 1, null), exported.sessions.map { it.unitIndex })
            assertEquals(
                "the anchor is the classical session added first",
                exportOf(
                    record.keys
                        .getValue(
                            record.set.sessions
                                .first()
                                .id,
                        ).root,
                ),
                exported.pairwiseRoot.toList(),
            )
        }

    /** A v4 start over a classical pair: the migrated session anchors the unit, and our pending start is its send session. */
    @Test
    fun theUnitMarksThroughAStartOverAClassicalPair() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            b.pqOn = true
            b.locked = true
            b.ready = true
            assertNotNull(
                "the start's init",
                b
                    .seal("upgrade", T + TEN_MINUTES)
                    .r
                    ?.init
                    ?.pq,
            )
            val record = checkNotNull(b.record())
            val migrated = record.set.sessions.single { it.migrated }
            val started = record.set.sessions.single { it.ours && it.state == SessionState.PENDING }
            val exported = checkNotNull(exportFor(a, b))
            val marks = exported.sessions.associate { it.rootTag to it.unitIndex }
            assertEquals(0, marks[RatchetCrypto.rootTag(record.keys.getValue(migrated.id).root)])
            assertEquals(1, marks[RatchetCrypto.rootTag(record.keys.getValue(started.id).root)])
            assertTrue("the migrated session is confirmed", exported.confirmed)
        }

    /**
     * The session-set contract §11, revision 158: the restore anchor follows the first live session in §5's order, not the
     * unit anchor. The peer's upgrade over a classical pair leaves two live sessions; a frame under the upgrade makes it the
     * unit's anchor, then a late frame of the classical era moves the unit back, and the restore anchor stays on the
     * post-quantum session, the first live one.
     */
    @Test
    fun theRestoreAnchorStaysOnTheFirstLiveSessionWhenALateFrameMovesTheUnitBack() =
        runTest {
            val (a, b) = pair()
            val tail = classicalPairWithATail(a, b)
            a.pqOn = true
            a.locked = true
            a.ready = true
            val upgrade = a.seal("upgrade", T + TEN_MINUTES)
            assertNotNull("the start's init", upgrade.r?.init?.pq)
            assertEquals("upgrade", text(b.open(upgrade, T + TEN_MINUTES)))
            assertEquals("more", text(b.open(a.seal("more", T + TEN_MINUTES), T + TEN_MINUTES)))
            val record = checkNotNull(b.record())
            val upgraded = record.set.sessions.single { it.kind == Kind.POST_QUANTUM }
            val classical = record.set.sessions.single { it.migrated }
            assertEquals(listOf(SessionState.LIVE, SessionState.LIVE), listOf(upgraded.state, classical.state))
            val upgradedRoot = exportOf(record.keys.getValue(upgraded.id).root)
            val classicalRoot = exportOf(record.keys.getValue(classical.id).root)
            val before = checkNotNull(exportFor(a, b))
            assertEquals("the unit's anchor: the frame under the upgrade", upgradedRoot, before.pairwiseRoot.toList())
            assertEquals(upgradedRoot, before.restoreAnchorRoot?.toList())

            assertEquals("L1", text(b.open(tail[0], T + TEN_MINUTES)))

            val after = checkNotNull(exportFor(a, b))
            assertEquals("the late frame moved the unit back", classicalRoot, after.pairwiseRoot.toList())
            assertEquals("the restore anchor stays on the first live session", upgradedRoot, after.restoreAnchorRoot?.toList())
        }

    /** Revision 158: with a live classical session and our own pending upgrade, the restore anchor is the classical one. */
    @Test
    fun theRestoreAnchorIsTheLiveClassicalSessionBesideOurPendingUpgrade() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            b.pqOn = true
            b.locked = true
            b.ready = true
            assertNotNull(
                "the start's init",
                b
                    .seal("upgrade", T + TEN_MINUTES)
                    .r
                    ?.init
                    ?.pq,
            )
            val record = checkNotNull(b.record())
            val migrated = record.set.sessions.single { it.migrated }
            assertEquals(SessionState.LIVE, migrated.state)
            assertEquals(
                exportOf(record.keys.getValue(migrated.id).root),
                checkNotNull(exportFor(a, b)).restoreAnchorRoot?.toList(),
            )
        }

    /**
     * Revision 158 with §11's arm: a restored phone owes its state loss, and the peer's flagged init enters the set before
     * ours is minted. The peer's session is confirmed at adoption, yet the restore anchor is null, so the armed row stays.
     */
    @Test
    fun theRestoreAnchorIsNoneWhileAStateLossIsOwedAfterThePeersDeclarationEnters() =
        runTest {
            val (a, b) = pair()
            b.stateLost = true
            b.pqOn = true
            a.pqOn = true
            a.locked = true
            a.ready = true
            val declaration = a.reset(T)
            assertNotNull("a v4 init", declaration.r?.init?.pq)
            assertTrue(b.open(declaration, T) is OpenOutcome.Opened)
            val record = checkNotNull(b.record())
            assertTrue("a state loss owed: ${record.set}", record.set.owesStateLoss)
            assertTrue("the peer's session is confirmed at adoption", record.keys.values.any { it.confirmed })
            val exported = checkNotNull(exportFor(a, b))
            assertTrue(exported.confirmed)
            assertNull(exported.restoreAnchorRoot)
        }

    /**
     * Revision 158: a move of the first live session alone, with every scope, the unit and its anchor unchanged, is reported
     * as an anchor move, which the dgj2 keeper takes unfiltered and rewrites its row on, not as a unit move, whose reader
     * asks a scope table that holds no scope with the relays off. Two live classical sessions, the second the unit's anchor,
     * and our own pending post-quantum start the send session; the first classical one leaves the live state.
     */
    @Test
    fun aMoveOfTheFirstLiveSessionAloneIsReportedAsAnAnchorMove() =
        runTest {
            val (a, b) = pair()
            b.ready = true
            val ours =
                Spec(
                    3,
                    Kind.POST_QUANTUM,
                    ours = true,
                    state = SessionState.PENDING,
                    activeAt = T + 3,
                    confirmed = false,
                    initOut = true,
                    prekeys = Prekeys(1, 1),
                )

            fun specs(firstState: SessionState) =
                arrayOf(
                    Spec(1, Kind.CLASSICAL, ours = false, state = firstState, activeAt = T + 1, confirmed = true),
                    Spec(2, Kind.CLASSICAL, ours = false, state = SessionState.LIVE, activeAt = T + 2, confirmed = true),
                    ours,
                )
            val roots = storeSessions(a, b, *specs(SessionState.LIVE))
            val anchorSeq = { record: SessionSetRecord ->
                record.set.copy(
                    openSeq = 1,
                    sessions =
                        record.set.sessions.map {
                            if (it.id.toByteArray()[0] ==
                                2.toByte()
                            ) {
                                it.copy(lastOpenSeq = 1)
                            } else {
                                it
                            }
                        },
                )
            }
            val first = checkNotNull(b.record()).let { SessionSetRecord(anchorSeq(it), it.keys, it.enteredAt) }
            b.store.storeSet(a.nodeId, first)
            val exportedBefore = checkNotNull(exportFor(a, b))
            storeSessions(a, b, *specs(SessionState.RECEIVE_ONLY))
            val second = checkNotNull(b.record()).let { SessionSetRecord(anchorSeq(it), it.keys, it.enteredAt) }
            b.store.storeSet(a.nodeId, second)
            val exportedAfter = checkNotNull(exportFor(a, b))
            assertEquals("the unit's anchor stays", exportedBefore.pairwiseRoot.toList(), exportedAfter.pairwiseRoot.toList())
            assertEquals("the unit stays", exportedBefore.marks(roots), exportedAfter.marks(roots))
            assertEquals(exportOf(roots.getValue(1)), exportedBefore.restoreAnchorRoot?.toList())
            assertEquals(exportOf(roots.getValue(2)), exportedAfter.restoreAnchorRoot?.toList())

            assertEquals(RatchetSessions.ViewMoveKind.ANCHOR, b.sessions.debugSetViewMove(a.nodeId, first, second))
        }

    /**
     * Revision 158's fallback: with no session live and no standing, the restore anchor is the unit's anchor, which a first
     * open moves (revision 118). Two receive-only sessions, frames opening under each in turn: each move is a unit move, and
     * none reaches the anchor keeper, which hears this state at the heal.
     */
    @Test
    fun aFallbackAnchorMovedByAnOpenIsAUnitMoveAlone() =
        runTest {
            val (a, b) = pair()
            val roots =
                storeSessions(
                    a,
                    b,
                    Spec(1, Kind.POST_QUANTUM, ours = false, state = SessionState.RECEIVE_ONLY, activeAt = T + 1, confirmed = true),
                    Spec(2, Kind.POST_QUANTUM, ours = true, state = SessionState.RECEIVE_ONLY, activeAt = T + 2, confirmed = true),
                )
            val stored = checkNotNull(b.record())
            val openedLast = { fill: Int, seq: Long ->
                SessionSetRecord(
                    stored.set.copy(
                        openSeq = seq,
                        sessions =
                            stored.set.sessions.map {
                                if (it.id.toByteArray()[0] == fill.toByte()) it.copy(lastOpenSeq = seq) else it.copy(lastOpenSeq = seq - 1)
                            },
                    ),
                    stored.keys,
                    stored.enteredAt,
                )
            }
            val underFirst = openedLast(1, 2)
            val underSecond = openedLast(2, 3)
            val thenFirst = openedLast(1, 4)
            b.store.storeSet(a.nodeId, underFirst)
            assertEquals("the fallback: the unit's anchor", exportOf(roots.getValue(1)), exportFor(a, b)?.restoreAnchorRoot?.toList())
            b.store.storeSet(a.nodeId, underSecond)
            assertEquals("it moved with the open", exportOf(roots.getValue(2)), exportFor(a, b)?.restoreAnchorRoot?.toList())

            assertEquals(RatchetSessions.ViewMoveKind.UNIT, b.sessions.debugSetViewMove(a.nodeId, underFirst, underSecond))
            assertEquals(RatchetSessions.ViewMoveKind.UNIT, b.sessions.debugSetViewMove(a.nodeId, underSecond, thenFirst))
        }

    /**
     * Revision 158's fallback entered once: a standing that ends with no session live moves the restore anchor from none (the
     * stored row stays, revision 161) to the unit's anchor. One event, so the keeper hears it as an anchor move.
     */
    @Test
    fun aStandingThatEndsWithNoneLiveIsAnAnchorMove() =
        runTest {
            val (a, b) = pair()
            storeSessions(
                a,
                b,
                Spec(1, Kind.POST_QUANTUM, ours = false, state = SessionState.RECEIVE_ONLY, activeAt = T + 1, confirmed = true),
            )
            val stored = checkNotNull(b.record())
            val standing = SessionSetRecord(stored.set.copy(stateLost = true), stored.keys, stored.enteredAt)
            val ended = SessionSetRecord(stored.set.copy(stateLost = false), stored.keys, stored.enteredAt)
            b.store.storeSet(a.nodeId, standing)
            assertNull("the standing: no restore anchor", exportFor(a, b)?.restoreAnchorRoot)
            b.store.storeSet(a.nodeId, ended)
            assertNotNull("ended: the fallback", exportFor(a, b)?.restoreAnchorRoot)

            assertEquals(RatchetSessions.ViewMoveKind.ANCHOR, b.sessions.debugSetViewMove(a.nodeId, standing, ended))
        }

    /**
     * Revision 158: while our declaration stands the restore anchor is null, so the stored row stays; with no session live
     * and nothing declared it is the unit anchor's.
     */
    @Test
    fun theRestoreAnchorIsNoneWhileOurDeclarationStandsAndTheUnitsWithNoLiveSession() =
        runTest {
            val (a, b) = pair()
            storeSessions(
                a,
                b,
                Spec(
                    1,
                    Kind.POST_QUANTUM,
                    ours = true,
                    state = SessionState.PENDING,
                    activeAt = T + 2,
                    confirmed = false,
                    initOut = true,
                    flagged = true,
                ),
                Spec(2, Kind.CLASSICAL, ours = false, state = SessionState.RECEIVE_ONLY, activeAt = T + 1, confirmed = true),
                declared = 1,
            )
            val standing = checkNotNull(exportFor(a, b))
            assertTrue(standing.confirmed)
            assertNull("the stored row stays", standing.restoreAnchorRoot)

            val roots =
                storeSessions(
                    a,
                    b,
                    Spec(2, Kind.CLASSICAL, ours = false, state = SessionState.RECEIVE_ONLY, activeAt = T + 1, confirmed = true),
                )
            val quiet = checkNotNull(exportFor(a, b))
            assertEquals("no live session: the unit anchor", exportOf(roots.getValue(2)), quiet.restoreAnchorRoot?.toList())
            assertEquals(quiet.pairwiseRoot.toList(), quiet.restoreAnchorRoot?.toList())
        }

    /**
     * With only our own pending start held, the export carries its scope but isn't `confirmed`, so the per-peer readers
     * leave it out; the peer's answer confirms it, and the move is reported.
     */
    @Test
    fun ourPendingStartAloneExportsUnconfirmedAndItsConfirmIsReported() =
        runTest {
            val (a, b) = pair()
            b.pqOn = true
            b.locked = true
            b.ready = true
            val first = checkNotNull(b.trySeal("first"))
            val pending = checkNotNull(exportFor(a, b))
            assertFalse("our pending start alone", pending.confirmed)
            assertEquals(listOf<Int?>(0), pending.sessions.map { it.unitIndex })
            assertEquals("first", text(a.open(first, T + 1)))
            val reported = mutableListOf<String>()
            val watching =
                backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
                    b.sessions.rootChanges.collect {
                        reported +=
                            it
                    }
                }
            assertEquals("back", text(b.open(a.seal("back", T + 2), T + 3)))
            assertTrue("the confirm is reported", a.nodeId in reported)
            assertTrue(checkNotNull(exportFor(a, b)).confirmed)
            watching.cancel()
        }

    /** Our declaration adds its session, so the export moves and [RatchetSessions.rootChanges] reports it. */
    @Test
    fun aDeclarationMovesTheExportAndIsReported() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            val before = checkNotNull(exportFor(a, b))
            val reported = mutableListOf<String>()
            val watching =
                backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { b.sessions.rootChanges.collect { reported += it } }
            assertTrue(b.declare(T + 1, RatchetSessions.ResetCause.ON_DEMAND) is ResetSeal.Sealed)
            assertTrue("the declaration is reported", a.nodeId in reported)
            val after = checkNotNull(exportFor(a, b))
            assertEquals(before.sessions.size + 1, after.sessions.size)
            assertNull(after.pendingResetInit)
            watching.cancel()
        }

    /**
     * Revision 118: a late frame under an older session moves the anchor back to it. Only the unit moved, so it is reported
     * on [RatchetSessions.unitMoves], not [RatchetSessions.rootChanges], and the first live session stayed, so not on
     * [RatchetSessions.anchorMoves] either (revision 158): a frame never reaches the anchor keeper.
     */
    @Test
    fun aUnitOnlyMoveIsReportedApartFromRootChanges() =
        runTest {
            val (a, b) = pair()
            val tail = classicalPairWithATail(a, b)
            a.pqOn = true
            a.locked = true
            a.ready = true
            assertEquals("up", text(b.open(a.seal("up", T + TEN_MINUTES), T + TEN_MINUTES)))
            val before = checkNotNull(exportFor(a, b))
            val roots = mutableListOf<String>()
            val moves = mutableListOf<String>()
            val anchors = mutableListOf<String>()
            val watching =
                backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
                    launch { b.sessions.rootChanges.collect { roots += it } }
                    launch { b.sessions.unitMoves.collect { moves += it } }
                    launch { b.sessions.anchorMoves.collect { anchors += it } }
                }
            assertEquals("L4", text(b.open(tail[3], T + TWENTY_MINUTES)))
            val after = checkNotNull(exportFor(a, b))
            assertEquals("the same scopes", before.sessions.map { it.exportRoot.toList() }, after.sessions.map { it.exportRoot.toList() })
            assertNotEquals("the unit moved", before.sessions.map { it.unitIndex }, after.sessions.map { it.unitIndex })
            assertTrue("reported as a unit move", a.nodeId in moves)
            assertFalse("not as a root change", a.nodeId in roots)
            assertEquals("the restore anchor stayed", before.restoreAnchorRoot?.toList(), after.restoreAnchorRoot?.toList())
            assertFalse("not as an anchor move", a.nodeId in anchors)
            watching.cancel()
        }

    /**
     * Revision 127: a heard loss's refund waits in the record, with the new session's tag, until the caller settles it. A run
     * that starts reads it and leaves it; one that starts again before it is settled (a restart, a kill before the hand-off)
     * sees it again; settling clears it. While a run is in flight none starts.
     */
    @Test
    fun aRefundSurvivesTheRunsStartUntilItIsSettled() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            a.ready = true
            b.open(a.reset(T + TEN_MINUTES), T + TEN_MINUTES)
            val record = checkNotNull(b.record())
            val lost = record.set.sessions.single { it.heardLoss }
            val tag = RatchetCrypto.rootTag(record.keys.getValue(lost.id).root)
            val first = checkNotNull(b.sessions.beginResealRun(a.nodeId))
            // Revision 207: the run's judge reads the cause, which stays stored until a final outcome settles it.
            val read = b.sessions.pendingRefundOf(a.nodeId)
            assertEquals("the judge reads it, with the loss's tag", ResealRefund(tag, T + TEN_MINUTES), read)
            assertEquals(lost.rootTag, read?.lossSessionTag)
            assertEquals("still pending until settled", read, checkNotNull(b.record()).set.pendingRefund)
            assertNull("one run at a time", b.sessions.beginResealRun(a.nodeId))
            b.sessions.endReseal(a.nodeId, first.generation, ok = false, now = T + TEN_MINUTES + 1)
            val again = checkNotNull(b.sessions.beginResealRun(a.nodeId))
            assertEquals("an unsettled refund is read again", read, b.sessions.pendingRefundOf(a.nodeId))
            b.sessions.settleResealRefund(a.nodeId, checkNotNull(read))
            assertNull(checkNotNull(b.record()).set.pendingRefund)
            b.sessions.endReseal(a.nodeId, again.generation, ok = false, now = T + TEN_MINUTES + 2)
            assertNull("settled: a later judge reads none", b.sessions.pendingRefundOf(a.nodeId))
        }

    /** Revision 127: settling a refund that a newer one has replaced meanwhile clears nothing; the newer one stays. */
    @Test
    fun settlingAStaleRefundKeepsTheNewerOne() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            a.ready = true
            b.open(a.reset(T + TEN_MINUTES), T + TEN_MINUTES)
            checkNotNull(b.sessions.beginResealRun(a.nodeId))
            val stale = checkNotNull(b.sessions.pendingRefundOf(a.nodeId))
            // A later loss's refund recorded while the run went, as its step would leave it.
            val newer = ResealRefund(checkNotNull(stale.lossSessionTag) xor 1L, stale.recordedAt + 1)
            val now = checkNotNull(b.record())
            b.store.storeSet(a.nodeId, SessionSetRecord(now.set.copy(pendingRefund = newer), now.keys, now.enteredAt, now.resealGeneration))
            b.sessions.settleResealRefund(a.nodeId, stale)
            assertEquals(newer, checkNotNull(b.record()).set.pendingRefund)
        }

    /** A run's start whose transaction throws leaves the peer out of the in-flight set, so the next start isn't held off. */
    @Test
    fun aRunStartThatThrowsLeavesThePeerFree() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            a.ready = true
            b.open(a.reset(T + TEN_MINUTES), T + TEN_MINUTES)
            var failCommit = true
            val failing =
                object : SessionTransactor {
                    override suspend fun <T> transact(block: suspend () -> T): T =
                        b.db.withWriteTransaction {
                            block().also { if (failCommit) error("commit failed") }
                        }
                }
            val sessions = RatchetSessions(store = b.store, dhIdentityPriv = { b.ik.priv }, spkPrivFor = { null }, transact = failing)
            assertTrue(runCatching { sessions.beginResealRun(a.nodeId) }.exceptionOrNull() is IllegalStateException)
            failCommit = false
            assertNotNull("not held in flight", sessions.beginResealRun(a.nodeId))
        }

    /**
     * The crypto review on revision 171: a finished run leaves the in-flight set inside the critical section that reads the
     * owed generation. A step that asks again just after that section commits, before the run's end returns, finds the peer
     * free and its own run starts, rather than waiting a minute for the pass while the end has already answered that nothing
     * was asked.
     */
    @Test
    fun anAskRightAfterARunsEndCommitsFindsThePeerFree() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            a.ready = true
            b.open(a.reset(T + TEN_MINUTES), T + TEN_MINUTES)
            // Runs once, right after the next critical section commits and before its caller goes on.
            var afterCommit: (suspend () -> Unit)? = null
            val hooked =
                object : SessionTransactor {
                    override suspend fun <T> transact(block: suspend () -> T): T =
                        b.db.withWriteTransaction { block() }.also {
                            afterCommit?.let { hook ->
                                afterCommit = null
                                hook()
                            }
                        }
                }
            val sessions = RatchetSessions(store = b.store, dhIdentityPriv = { b.ik.priv }, spkPrivFor = { null }, transact = hooked)
            val run = checkNotNull(sessions.beginResealRun(a.nodeId))
            var late: RatchetSessions.ResealRun? = null
            afterCommit = {
                // A step asks again right after the end's commit: the owed generation moves on, and its run begins.
                val owed = checkNotNull(b.record())
                b.store.storeSet(a.nodeId, SessionSetRecord(owed.set, owed.keys, owed.enteredAt, owed.resealGeneration + 1))
                late = sessions.beginResealRun(a.nodeId)
            }
            val askedAgain = sessions.endReseal(a.nodeId, run.generation, ok = true, now = T + TWENTY_MINUTES)
            assertFalse("nothing asked before the end read", askedAgain)
            assertNotNull("the later ask's run began: the peer was free", late)
        }

    /**
     * Revisions 127 and 163: our own declaration, once the peer's answer confirms it, leaves a refund naming the declared
     * session, the tag its exported scope carries and one [RatchetSessions.heldRootTags] lists; the run that starts reads
     * it, and once settled no later run sees it.
     */
    @Test
    fun ourConfirmedDeclarationRefundsOnceNamingTheDeclaredSession() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            val declared = b.declare(T + 1, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed
            assertNull("nothing pending before the confirm", checkNotNull(b.record()).set.pendingRefund)
            a.open(declared.envelope, T + 2)
            b.open(a.seal("back", T + 3), T + 4)
            assertTrue("confirmed", checkNotNull(b.lastStep).effects.any { it is SessionEffect.Confirmed })
            val tag = declaredTagOf(b)
            assertEquals(ResealRefund(lossSessionTag = tag, recordedAt = T + 4), checkNotNull(b.record()).set.pendingRefund)
            assertTrue("a held session", tag in checkNotNull(b.sessions.heldRootTags(a.nodeId)))
            assertTrue("an exported scope's tag", tag in checkNotNull(exportFor(a, b)).sessions.map { it.rootTag })
            val run = checkNotNull(b.sessions.beginResealRun(a.nodeId))
            val read = checkNotNull(b.sessions.pendingRefundOf(a.nodeId))
            assertEquals(ResealRefund(lossSessionTag = tag, recordedAt = T + 4), read)
            b.sessions.settleResealRefund(a.nodeId, read)
            b.sessions.endReseal(a.nodeId, run.generation, ok = false, now = T + 5)
            assertNull("exactly once", b.sessions.pendingRefundOf(a.nodeId))
        }

    /** The root tag of the session [side] declared that its peer's answer confirmed: ours, and the newest of ours. */
    private suspend fun declaredTagOf(side: Side): Long {
        val record = checkNotNull(side.record())
        val ours =
            record.set.sessions
                .filter { it.ours }
                .maxBy { it.addedAt }
        assertEquals(SessionState.LIVE, ours.state)
        return RatchetCrypto.rootTag(record.keys.getValue(ours.id).root)
    }

    /**
     * Revision 133: a second declaration confirmed while the first one's run goes leaves a refund of its own (its own record
     * time and, revision 163, its own session), which the first run's settle doesn't clear.
     */
    @Test
    fun aSecondDeclarationConfirmedMidRunSurvivesTheFirstsSettle() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            val first = b.declare(T + 1, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed
            a.open(first.envelope, T + 2)
            b.open(a.seal("back", T + 3), T + 4)
            checkNotNull(b.sessions.beginResealRun(a.nodeId))
            val firstRefund = checkNotNull(b.sessions.pendingRefundOf(a.nodeId))
            val second = b.declare(T + TEN_MINUTES, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed
            a.open(second.envelope, T + TEN_MINUTES + 1)
            b.open(a.seal("again", T + TEN_MINUTES + 2), T + TEN_MINUTES + 3)
            val secondRefund = ResealRefund(lossSessionTag = declaredTagOf(b), recordedAt = T + TEN_MINUTES + 3)
            assertNotEquals("each names its own session", firstRefund.lossSessionTag, secondRefund.lossSessionTag)
            assertEquals(secondRefund, checkNotNull(b.record()).set.pendingRefund)
            b.sessions.settleResealRefund(a.nodeId, firstRefund)
            assertEquals("the second declaration's refund survives", secondRefund, checkNotNull(b.record()).set.pendingRefund)
        }

    /**
     * Revisions 120 and 163 share one floor. One contact gives this side both causes: our declaration is confirmed, then the
     * contact's own declaration is heard as a loss. Each refund names its own session, and taken in either order through the spool
     * plane's [SpoolCopies.judgeRun] for that one peer, the first refunds and frees a place for its session's scope alone, the
     * second inside 6 h is final with nothing freed, and past the floor the second refunds for its own session's scope.
     */
    @Test
    fun aDeclarationsRefundAndAHeardLossShareOneFloor() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            val declared = b.declare(T + 1, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed
            a.open(declared.envelope, T + 2)
            b.open(a.seal("back", T + 3), T + 4)
            val declaration = checkNotNull(checkNotNull(b.record()).set.pendingRefund)
            assertEquals("the declared session", declaredTagOf(b), declaration.lossSessionTag)
            // The contact's own state loss, declared in the set, heard here as a loss.
            val theirs = a.declare(T + TEN_MINUTES, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed
            b.open(theirs.envelope, T + TEN_MINUTES)
            val loss = checkNotNull(checkNotNull(b.record()).set.pendingRefund)
            assertNotEquals("the loss is its own refund", declaration, loss)
            val declaredTag = checkNotNull(declaration.lossSessionTag)
            val lossTag = checkNotNull(loss.lossSessionTag)
            assertNotEquals(declaredTag, lossTag)
            val held: suspend () -> Set<Long>? = { setOf(declaredTag, lossTag) }
            val peer = a.nodeId

            fun scopeOf(tag: Long): Scope {
                val root = ByteArray(32) { (tag + it).toByte() }
                return Scope(
                    id = ScopeCrypto.dmScopeId(root, b.nodeId, peer),
                    keys = ScopeCrypto.dmSealKeys(root, b.nodeId, peer),
                    bounds = ScopeRegistry.DEFAULT_BOUNDS,
                    peerId = peer,
                    set = true,
                    sessionTag = tag,
                )
            }
            val table = listOf(scopeOf(declaredTag), scopeOf(lossTag))
            val relay = "relay-1"
            val key = "f:dm-1"
            for ((first, second) in listOf(declaration to loss, loss to declaration)) {
                val copies = SpoolCopies()
                (1..4).forEach { copies.onPushed(relay, key, peer, "full-$it", "b$it", Long.MAX_VALUE / 2) }
                val firstScope = table.single { it.sessionTag == first.lossSessionTag }.idHex
                val secondScope = table.single { it.sessionTag == second.lossSessionTag }.idHex
                val at = maxOf(first.recordedAt, second.recordedAt)
                assertEquals(
                    SpoolCopies.RunOutcome.REFUNDED,
                    copies.judgeRun(peer, first.lossSessionTag, first.recordedAt, at, table, held),
                )
                assertTrue("the first cause's scope", copies.mayPush(relay, key, firstScope, "r1"))
                assertFalse(copies.mayPush(relay, key, secondScope, "r2"))
                val inside = at + SpoolCopies.REFUND_FLOOR_MS - 1
                assertEquals(
                    "inside the floor",
                    SpoolCopies.RunOutcome.FINAL,
                    copies.judgeRun(peer, second.lossSessionTag, second.recordedAt, inside, table, held),
                )
                assertFalse("no place for the second inside it", copies.mayPush(relay, key, secondScope, "r2"))
                val past = at + SpoolCopies.REFUND_FLOOR_MS
                assertEquals(
                    "past it",
                    SpoolCopies.RunOutcome.REFUNDED,
                    copies.judgeRun(peer, second.lossSessionTag, past, past, table, held),
                )
                assertTrue("the second cause's scope", copies.mayPush(relay, key, secondScope, "r2"))
            }
        }

    /** Revision 127: a seal's step before the run starts leaves the refund pending for that run. */
    @Test
    fun aSealBeforeTheRunKeepsTheRefundForIt() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            a.ready = true
            b.open(a.reset(T + TEN_MINUTES), T + TEN_MINUTES)
            val pending = checkNotNull(checkNotNull(b.record()).set.pendingRefund)
            b.seal("after the loss", T + TWENTY_MINUTES)
            assertEquals(pending, checkNotNull(b.record()).set.pendingRefund)
            assertEquals(pending, b.sessions.pendingRefundOf(a.nodeId))
        }

    /** A session that leaves the set on a tick (here a migrated root past its expiry) leaves the export, reported at once. */
    @Test
    fun aDropLeavesTheExportAndIsReported() =
        runTest {
            val (a, b) = pair()
            val roots =
                storeSessions(
                    a,
                    b,
                    Spec(1, Kind.POST_QUANTUM, ours = false, state = SessionState.LIVE, activeAt = T + 5, confirmed = true),
                    Spec(
                        2,
                        Kind.CLASSICAL,
                        ours = false,
                        state = SessionState.RECEIVE_ONLY,
                        activeAt = T + 3,
                        confirmed = true,
                        expiresAt = T + TEN_MINUTES,
                    ),
                )
            assertEquals(2, checkNotNull(exportFor(a, b)).sessions.size)
            val reported = mutableListOf<String>()
            val watching =
                backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
                    b.sessions.rootChanges.collect {
                        reported +=
                            it
                    }
                }
            b.sessions.stepSetTimers(T + TEN_MINUTES + 1, restarted = false)
            assertEquals(listOf(exportOf(roots.getValue(1))), checkNotNull(exportFor(a, b)).sessions.map { it.exportRoot.toList() })
            assertTrue("the tick reported the move", a.nodeId in reported)
            watching.cancel()
        }

    /**
     * Every entry point that steps a set peer's record on an event reports the view move its sweep makes, as a tick does
     * ([aDropLeavesTheExportAndIsReported]): here a migrated root past its expiry, dropped by the first event that steps the
     * set. One row per entry point; a new one belongs here.
     */
    @Test
    fun everyEventThatStepsTheSetReportsTheDropItsSweepMakes() =
        runTest {
            val entryPoints: List<Pair<String, suspend (Side, Side, Long) -> Unit>> =
                listOf(
                    "the 60 s tick" to { _, b, at -> b.sessions.stepSetTimers(at, restarted = false) },
                    "a downgrade refusal" to { a, b, at -> b.sessions.enterOnV1Dm(a.nodeId, "refused-frame", at, refused = true) },
                    "an undecryptable frame" to { a, b, at ->
                        a.clock = at
                        val env = a.seal("unreadable", at)
                        val ct = env.ct.copyOf().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() }
                        val bad = EncEnvelope(env.v, env.nonce, ct, env.keys, env.r, env.g)
                        assertNotNull("the frame was stepped", b.fail(bad, "unreadable-frame", at))
                    },
                )
            for ((name, enter) in entryPoints) {
                val (a, b) = pair()
                a.ready = true
                b.ready = true
                val roots =
                    storeSessions(
                        a,
                        b,
                        Spec(1, Kind.POST_QUANTUM, ours = false, state = SessionState.LIVE, activeAt = T + 5, confirmed = true),
                        Spec(
                            2,
                            Kind.CLASSICAL,
                            ours = false,
                            state = SessionState.RECEIVE_ONLY,
                            activeAt = T + 3,
                            confirmed = true,
                            expiresAt = T + TEN_MINUTES,
                        ),
                    )
                val reported = mutableListOf<String>()
                val watching =
                    backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { b.sessions.rootChanges.collect { reported += it } }
                enter(a, b, T + TEN_MINUTES + 1)
                assertEquals(
                    "$name dropped the expired root",
                    listOf(exportOf(roots.getValue(1))),
                    checkNotNull(exportFor(a, b)).sessions.map { it.exportRoot.toList() },
                )
                assertTrue("$name reported the move", a.nodeId in reported)
                watching.cancel()
            }
        }

    /**
     * §10: an entry moves the peer's export from its §7 row to the set's view, and the migration leaves out what has ended
     * (here the row's drain root, past its expiry). An entry at a seal that itself moves nothing (an answer, under the
     * migrated live session) still reports the move, as every entry path does.
     */
    @Test
    fun anEntryAtASealReportsTheMoveItsMigrationMakes() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            val row = checkNotNull(b.store.session(a.nodeId))
            b.store.upsertSession(row.copy(prevRoot = RatchetCrypto.generateKeyPair().pub, prevRootExpiresAt = T + TEN_MINUTES))
            b.ready = true
            b.pqOn = true
            val reported = mutableListOf<String>()
            val watching =
                backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { b.sessions.rootChanges.collect { reported += it } }
            b.answer(T + TEN_MINUTES + 1)
            assertTrue("the answer entered the peer", b.sessions.isInSet(a.nodeId))
            assertTrue("the entry reported the move", a.nodeId in reported)
            watching.cancel()
        }

    /** Revision 113: a set peer's scopes export only once the user accepts the peer, whatever this phone has sent it. */
    @Test
    fun aSetPeerExportsOnlyOnceAccepted() =
        runTest {
            val (a, b) = pair()
            b.accepted = false
            a.ready = true
            assertEquals("hello", text(b.open(a.seal("hello"))))
            assertTrue(b.sessions.isInSet(a.nodeId))
            assertTrue(b.answer(T + 1) is RatchetSessions.AnswerSeal.Sealed)
            assertNull("not accepted", exportFor(a, b))
            b.accepted = true
            assertNotNull("the accept lets it export", exportFor(a, b))
        }

    /**
     * A set peer with no view session (here our own pending start, whose init names no prekeys, so §5 has no candidate)
     * exports nothing until the accept: the gate reads acceptance alone, never the view.
     */
    @Test
    fun aSetPeerWithNoViewSessionExportsNothingUntilAccepted() =
        runTest {
            val (a, b) = pair()
            b.accepted = false
            storeSessions(
                a,
                b,
                Spec(3, Kind.POST_QUANTUM, ours = true, state = SessionState.PENDING, activeAt = T, confirmed = false, initOut = true),
            )
            assertNull(exportFor(a, b))
            b.accepted = true
            assertNotNull(exportFor(a, b))
        }

    /** A failing read of the export gate exports no set peer. */
    @Test
    fun aFailingExportGateExportsNoSetPeer() =
        runTest {
            val (a, b) = pair()
            storeSessions(a, b, Spec(1, Kind.POST_QUANTUM, ours = false, state = SessionState.LIVE, activeAt = T, confirmed = true))
            val failing =
                RatchetSessions(
                    store = b.store,
                    dhIdentityPriv = { b.ik.priv },
                    spkPrivFor = { null },
                    exportsSet = { error("unreadable") },
                )
            assertTrue(failing.exportedRoots().none { it.peerId == a.nodeId })
        }

    /** [RatchetSessions.heldRootTags]: every held session's root tag for a set peer, null for a peer outside the set. */
    @Test
    fun heldRootTagsNamesEverySessionOfASetPeer() =
        runTest {
            val (a, b) = pair()
            val (pendingTag, peersTag) = crossingRecord(a, b)
            val record = checkNotNull(b.record())
            val tags = checkNotNull(b.sessions.heldRootTags(a.nodeId))
            assertEquals(
                record.set.sessions
                    .map { RatchetCrypto.rootTag(record.keys.getValue(it.id).root) }
                    .toSet(),
                tags,
            )
            assertTrue(pendingTag in tags && peersTag in tags)
            assertNull("a peer outside the set", b.sessions.heldRootTags("cccccccc"))
        }

    /**
     * [RatchetSessions.sendableRootTags] (#434): a live session's tag and our own pending one's, never a receive-only
     * session's nor a pending one that isn't ours, which [RatchetSessions.heldRootTags] lists too; null for a peer outside
     * the set.
     */
    @Test
    fun sendableRootTagsNamesOnlyTheSessionsThisSideCanSendOn() =
        runTest {
            val (a, b) = pair()
            val roots =
                storeSessions(
                    a,
                    b,
                    Spec(1, Kind.CLASSICAL, ours = false, state = SessionState.LIVE, activeAt = T, confirmed = true),
                    Spec(2, Kind.CLASSICAL, ours = false, state = SessionState.RECEIVE_ONLY, activeAt = T, confirmed = true),
                    Spec(3, Kind.CLASSICAL, ours = true, state = SessionState.PENDING, activeAt = T, confirmed = false, initOut = true),
                    // A PENDING row that isn't ours: never a send session at our side, whatever state a stored row names.
                    Spec(4, Kind.CLASSICAL, ours = false, state = SessionState.PENDING, activeAt = T, confirmed = false),
                )
            val tag = { fill: Int -> RatchetCrypto.rootTag(roots.getValue(fill)) }
            assertEquals(setOf(tag(1), tag(3)), b.sessions.sendableRootTags(a.nodeId))
            assertEquals("held lists every session", setOf(tag(1), tag(2), tag(3), tag(4)), b.sessions.heldRootTags(a.nodeId))
            assertNull("a peer outside the set", b.sessions.sendableRootTags("cccccccc"))
        }

    /** Revision 95: a standing that can't be read reads as in the set: no set store, or a failed read, is WAITS. */
    @Test
    fun anUnreadableStandingReadsAsWaits() =
        runTest {
            val (a, b) = pair()
            assertEquals("no set store", RatchetSessions.ResendReadiness.WAITS, b.classical.resendReadiness(a.nodeId, T))
            val failing = io.mockk.spyk(b.store)
            io.mockk.coEvery { failing.loadSet(any()) } throws IllegalStateException("unreadable")
            val sessions = RatchetSessions(store = failing, dhIdentityPriv = { b.ik.priv }, spkPrivFor = { null })
            assertEquals("a failed read", RatchetSessions.ResendReadiness.WAITS, sessions.resendReadiness(a.nodeId, T))
        }

    /**
     * Revision 92's "able to go", read as the seal reads it: the set stepped to now first. A peer's only session, a migrated
     * previous root, still takes a seal before its expiry; past it the session has left the set and, not ready, the seal
     * would wait.
     */
    @Test
    fun resendReadinessReadsTheSetAsTheSealDoesAtNow() =
        runTest {
            val (a, b) = pair()
            storeSessions(
                a,
                b,
                Spec(1, Kind.POST_QUANTUM, ours = false, state = SessionState.LIVE, activeAt = T, confirmed = true, expiresAt = T + 10),
            )
            assertEquals(RatchetSessions.ResendReadiness.GOES, b.sessions.resendReadiness(a.nodeId, T))
            assertEquals(RatchetSessions.ResendReadiness.WAITS, b.sessions.resendReadiness(a.nodeId, T + 10))
        }

    /**
     * The security review: a stranger we haven't accepted, holding a peer-started confirmed session we never sealed on
     * and a pending session of ours, gets no export.
     */
    @Test
    fun anUnacceptedStrangerWithOurPendingSessionGetsNoExport() =
        runTest {
            val (a, b) = pair()
            b.kept = false
            b.accepted = false
            storeSessions(
                a,
                b,
                Spec(1, Kind.POST_QUANTUM, ours = false, state = SessionState.LIVE, activeAt = T + 5, confirmed = true),
                Spec(3, Kind.POST_QUANTUM, ours = true, state = SessionState.PENDING, activeAt = T + 4, confirmed = false, initOut = true),
            )
            assertTrue("no export for the stranger", b.sessions.exportedRoots().none { it.peerId == a.nodeId })
        }

    /**
     * Revision 79 §4's answer era, case one: our own PENDING session counts as current. In the upgrade state the view is
     * the peer's LIVE session, not our pending one, so a `lastTag` naming our pending comes back as it is, where the view's
     * root alone would not.
     */
    @Test
    fun theAnswerEraKeepsATagNamingOurOwnPendingSession() =
        runTest {
            val (a, b) = pair()
            b.ready = true
            val (pendingTag, _) = crossingRecord(a, b, ourPrekeys = Prekeys(spk = 1, kem = 1))
            assertNotEquals("the view is not our pending session", b.sessions.rootTagFor(a.nodeId), pendingTag)
            assertEquals(pendingTag, b.sessions.answerEra(a.nodeId, pendingTag))
        }

    /**
     * Revision 79 §4's answer era between two live sessions: the session our last ✓✓ went under, still LIVE but not the
     * first live one, doesn't count; the era is the first live session's, the one an answer goes under.
     */
    @Test
    fun theAnswerEraFollowsTheSendSessionBetweenTwoLiveSessions() =
        runTest {
            val (a, b) = pair()
            val roots =
                storeSessions(
                    a,
                    b,
                    Spec(1, Kind.POST_QUANTUM, ours = false, state = SessionState.LIVE, activeAt = T + 1, confirmed = true),
                    Spec(2, Kind.POST_QUANTUM, ours = false, state = SessionState.LIVE, activeAt = T + 2, confirmed = true),
                )
            // §5's order between two live post-quantum sessions is the smaller id: fill 1, whatever their activity.
            val first = RatchetCrypto.rootTag(roots.getValue(1))
            val other = RatchetCrypto.rootTag(roots.getValue(2))
            assertEquals("the setup: the send session is the first live one", first, b.sessions.rootTagFor(a.nodeId))
            assertEquals("the first live session's, not the other live one", first, b.sessions.answerEra(a.nodeId, other))
        }

    /**
     * Revision 79 §4's answer era, cases two and three: a `lastTag` naming a RECEIVE_ONLY session, or no session held, or
     * none, gives the session an answer-form ✓✓ seals under now, the first live one.
     */
    @Test
    fun theAnswerEraFallsToTheFirstLiveSessionFromARetiredSessionAndFromOneNotHeld() =
        runTest {
            val (a, b) = pair()

            fun session(
                fill: Int,
                state: SessionState,
                activeAt: Long,
            ) = Session(
                id = SessionId.of(ByteArray(SessionId.SIZE) { fill.toByte() }),
                kind = Kind.POST_QUANTUM,
                ours = false,
                state = state,
                flagged = false,
                initAt = T,
                arrivedAt = T,
                addedAt = T,
                lastActivityAt = activeAt,
                agingSince = null,
                prekeys = null,
                rootTag = null,
                migrated = false,
            )
            val live = session(1, SessionState.LIVE, T + 1)
            val retired = session(2, SessionState.RECEIVE_ONLY, T + 5)
            val keys =
                listOf(live, retired).associate {
                    it.id to SessionKeys(root = ByteArray(32) { i -> (it.id.toByteArray()[0] + i).toByte() }, confirmed = true)
                }
            b.store.storeSet(a.nodeId, SessionSetRecord(PeerSessions(sessions = listOf(live, retired)), keys, enteredAt = T))
            val liveTag = RatchetCrypto.rootTag(keys.getValue(live.id).root)
            val retiredTag = RatchetCrypto.rootTag(keys.getValue(retired.id).root)
            assertEquals("a retired session gives the live one", liveTag, b.sessions.answerEra(a.nodeId, retiredTag))
            assertEquals("a tag naming nothing held gives the live one", liveTag, b.sessions.answerEra(a.nodeId, liveTag xor 1L))
            assertEquals("no tag: the live one", liveTag, b.sessions.answerEra(a.nodeId, null))
        }

    /**
     * Revision 79 §4 mid-upgrade: our PENDING post-quantum session, a candidate (its prekeys are the pinned ones), is the
     * view, while the peer's LIVE classical session is the one an answer-form ✓✓ seals under. A `lastTag` naming the live
     * session is the era, not the view; one naming our pending session stays. A ✓✓ under either is still where it goes.
     */
    @Test
    fun theAnswerEraBesideOurPendingCandidateIsTheLiveSessionAnAnswerGoesUnder() =
        runTest {
            val (a, b) = pair()
            b.ready = true
            val roots =
                storeSessions(
                    a,
                    b,
                    Spec(1, Kind.CLASSICAL, ours = false, state = SessionState.LIVE, activeAt = T + 1, confirmed = true),
                    Spec(
                        3,
                        Kind.POST_QUANTUM,
                        ours = true,
                        state = SessionState.PENDING,
                        activeAt = T + 4,
                        confirmed = false,
                        initOut = true,
                        prekeys = Prekeys(spk = 1, kem = 1),
                    ),
                )
            val live = RatchetCrypto.rootTag(roots.getValue(1))
            val pending = RatchetCrypto.rootTag(roots.getValue(3))
            assertEquals("the setup: the view is our pending session", pending, b.sessions.rootTagFor(a.nodeId))
            assertEquals("the live session an answer goes under", live, b.sessions.answerEra(a.nodeId, live))
            assertEquals("no tag: the live session, never the view", live, b.sessions.answerEra(a.nodeId, null))
            assertEquals("our own pending session stays", pending, b.sessions.answerEra(a.nodeId, pending))
            assertTrue("an answer-form ✓✓ under the live session is current", b.sessions.answerSealCurrent(a.nodeId, live))
            assertTrue("a ✓✓ that rode our pending init is current", b.sessions.answerSealCurrent(a.nodeId, pending))
            assertFalse("a tag naming nothing held is not", b.sessions.answerSealCurrent(a.nodeId, live xor 1L))
        }

    /**
     * Revision 79 §4: with no live session there is no answer era, and nothing falls back to the view: only our own pending
     * session, named by `lastTag`, is one.
     */
    @Test
    fun theAnswerEraIsNoneWithNoLiveSession() =
        runTest {
            val (a, b) = pair()
            b.ready = true
            val roots =
                storeSessions(
                    a,
                    b,
                    Spec(2, Kind.POST_QUANTUM, ours = false, state = SessionState.RECEIVE_ONLY, activeAt = T + 1, confirmed = true),
                    Spec(
                        3,
                        Kind.POST_QUANTUM,
                        ours = true,
                        state = SessionState.PENDING,
                        activeAt = T + 4,
                        confirmed = false,
                        initOut = true,
                        prekeys = Prekeys(spk = 1, kem = 1),
                    ),
                )
            val retired = RatchetCrypto.rootTag(roots.getValue(2))
            assertNotNull("the setup: a view is held", b.sessions.rootTagFor(a.nodeId))
            assertNull("no tag: no era", b.sessions.answerEra(a.nodeId, null))
            assertNull("a retired session: no era", b.sessions.answerEra(a.nodeId, retired))
            assertEquals(RatchetCrypto.rootTag(roots.getValue(3)), b.sessions.answerEra(a.nodeId, RatchetCrypto.rootTag(roots.getValue(3))))
            assertFalse("a ✓✓ under the retired session is not current", b.sessions.answerSealCurrent(a.nodeId, retired))
        }

    /**
     * §4 and §5 during our own standing: a DM the peer sealed under the session our declaration retired still opens, but its
     * ✓✓ has nothing to go under. The answer is declined and nothing is sealed or stepped, and there is no answer era, so the
     * caller records no entry for it.
     */
    @Test
    fun aDmUnderTheRetiredSessionDrawsNoAnswerWhileOurDeclarationStands() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            val retired = checkNotNull(b.sessions.rootTagFor(a.nodeId))
            assertTrue(b.declare(T + 1, RatchetSessions.ResetCause.ON_DEMAND) is ResetSeal.Sealed)
            assertEquals("late", text(b.open(a.seal("late", T + 2), T + 3)))
            val before = checkNotNull(b.record())
            assertEquals(RatchetSessions.AnswerSeal.Declined, b.answer(T + 4))
            assertEquals("nothing sealed or stepped", before.keys, checkNotNull(b.record()).keys)
            assertNull("no era to record under", b.sessions.answerEra(a.nodeId, retired))
            assertFalse("a ✓✓ under the retired session is not current", b.sessions.answerSealCurrent(a.nodeId, retired))
        }

    /**
     * Revision 143 §5: our own PENDING session whose init names a prekey the peer has since replaced is no longer a send
     * candidate, so a `lastTag` naming it is not the answer era: the first live session is.
     */
    @Test
    fun aPendingSessionUnderASupersededPrekeyIsNotTheAnswerEra() =
        runTest {
            val (a, b) = pair()
            b.ready = true
            val roots =
                storeSessions(
                    a,
                    b,
                    Spec(1, Kind.CLASSICAL, ours = false, state = SessionState.LIVE, activeAt = T + 1, confirmed = true),
                    Spec(
                        3,
                        Kind.POST_QUANTUM,
                        ours = true,
                        state = SessionState.PENDING,
                        activeAt = T + 4,
                        confirmed = false,
                        initOut = true,
                        // The pinned signed prekey is 1: this init names one the peer replaced.
                        prekeys = Prekeys(spk = 9, kem = 1),
                    ),
                )
            val live = RatchetCrypto.rootTag(roots.getValue(1))
            val pending = RatchetCrypto.rootTag(roots.getValue(3))
            assertEquals("the setup: the view is the live session", live, b.sessions.rootTagFor(a.nodeId))
            assertEquals("the first live session", live, b.sessions.answerEra(a.nodeId, pending))
            assertFalse("a ✓✓ under it is not current", b.sessions.answerSealCurrent(a.nodeId, pending))
        }

    /** [b]'s record toward [a] with its burst re-seal deferred since [stampedAt]: due once [stampedAt]'s minute has ended. */
    private suspend fun deferReseal(
        a: Side,
        b: Side,
        stampedAt: Long,
    ) {
        val record = checkNotNull(b.record())
        val set = record.set.copy(resealAt = stampedAt, resealDueAt = stampedAt + MINUTE)
        b.store.storeSet(a.nodeId, SessionSetRecord(set, record.keys, record.enteredAt, record.resealGeneration))
    }

    /** What [b]'s seals fired for the caller ([RatchetSessions.setEffects]), from now on. */
    private fun TestScope.firedBy(b: Side): MutableList<RatchetSessions.SetEffects> {
        val fired = java.util.Collections.synchronizedList(mutableListOf<RatchetSessions.SetEffects>())
        backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { b.sessions.setEffects.collect { fired += it } }
        return fired
    }

    /**
     * Revision 143 §8: a fresh re-seal owes no back-off. After a failed run backs off, a seal fires a new run whose emission
     * nobody collects (lost); the next minute pass starts it at once, inside the failed run's back-off.
     */
    @Test
    fun aLostEmissionOfAFreshReSealRunsAtTheNextPassWhateverTheBackOff() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            val first = T + 10 + MINUTE
            deferReseal(a, b, stampedAt = T + 10)
            assertTrue(SessionEffect.Reseal in b.sessions.stepSetTimers(first, restarted = false)[a.nodeId].orEmpty())
            val failed = checkNotNull(b.sessions.beginResealRun(a.nodeId))
            b.sessions.endReseal(a.nodeId, failed.generation, ok = false, now = first)
            assertFalse(
                "the setup: the failed run backs off",
                SessionEffect.Reseal in b.sessions.stepSetTimers(first + 1, restarted = false)[a.nodeId].orEmpty(),
            )
            // Due again inside the back-off; the send's run is fired, and no collector takes it.
            val again = first + 2_000L
            deferReseal(a, b, stampedAt = again - MINUTE)
            assertNotNull(b.trySeal("on the due minute", again))
            assertTrue(
                "the next pass runs it at once",
                SessionEffect.Reseal in b.sessions.stepSetTimers(again + 1, restarted = false)[a.nodeId].orEmpty(),
            )
        }

    /**
     * Revision 143 §8 on the open path: failed runs leave a long back-off and a retry is in flight when the peer's answer
     * confirms our declaration, which fires a fresh re-seal on that open; the retry then fails too. The fresh debt runs at
     * the next pass, never behind the doubled back-off.
     */
    @Test
    fun aFreshReSealAnOpenFiresDuringAFailingRetryRunsAtTheNextPass() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            val first = T + 10 + MINUTE
            deferReseal(a, b, stampedAt = T + 10)
            assertTrue(SessionEffect.Reseal in b.sessions.stepSetTimers(first, restarted = false)[a.nodeId].orEmpty())
            repeat(3) {
                val failed = checkNotNull(b.sessions.beginResealRun(a.nodeId))
                b.sessions.endReseal(a.nodeId, failed.generation, ok = false, now = first)
            }
            val declared = b.declare(first + 1, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed
            a.open(declared.envelope, first + 2)
            val retry = checkNotNull(b.sessions.beginResealRun(a.nodeId)) { "the retry runs" }
            // Past the minute the pass stamped: the answer confirms our declaration and fires its re-seal at once, on the open.
            val confirmedAt = first + 2 * MINUTE
            b.open(a.seal("back", confirmedAt - 1), confirmedAt)
            assertTrue("the setup: the open fired a fresh re-seal", checkNotNull(b.lastStep).effects.contains(SessionEffect.Reseal))
            b.sessions.endReseal(a.nodeId, retry.generation, ok = false, now = confirmedAt)
            assertTrue(
                "the fresh debt runs at the next pass",
                SessionEffect.Reseal in b.sessions.stepSetTimers(confirmedAt + 1, restarted = false)[a.nodeId].orEmpty(),
            )
        }

    /**
     * Rule 4 by session (§11, revisions 97 and 138): only an open that adds a session replays. A later frame carrying the
     * same init names the held session and anchors nothing; one whose init names a dropped session doesn't open at all.
     * Neither can start a replay, so a replayed frame (which always carries the init being replayed) never does. The dropped
     * arm checks the refusal alone: a dropped init never reaches a commit that could report an anchor.
     */
    @Test
    fun aFrameUnderAHeldOrDroppedInitAnchorsNoReplay() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            val first = a.seal("first")
            val second = a.seal("second", T + 1)
            val third = a.seal("third", T + 2)
            assertArrayEquals("the setup: one init rides all three", checkNotNull(first.r).init?.eph, checkNotNull(third.r).init?.eph)
            assertEquals("first", text(b.open(first, T + 3)))
            assertNotNull("the setup: the add replays", checkNotNull(b.lastOpened).anchoredInitEph)

            assertEquals("second", text(b.open(second, T + 4)))
            assertNull("under the held session: nothing anchored", checkNotNull(b.lastOpened).anchoredInitEph)
            assertFalse(checkNotNull(b.lastStep).effects.any { it is SessionEffect.Replay })

            // The session dropped (its age ran out): a frame carrying its init opens under nothing and anchors nothing.
            val record = checkNotNull(b.record())
            val held = record.set.sessions.single()
            val dropped = PeerSessions(sessions = emptyList(), dropped = listOf(DroppedId(held.id, T + 5, DropReason.AGE, held.alias)))
            b.store.storeSet(a.nodeId, SessionSetRecord(dropped, emptyMap(), record.enteredAt))
            b.lastOpened = null
            // A dropped init fails as NO_SESSION (`SetOpener`'s dropped-alias arm), never re-added.
            assertEquals("refused as dropped", OpenOutcome.Failed.NO_SESSION, b.open(third, T + 6))
            assertNull("nothing committed, nothing anchored", b.lastOpened)
        }

    /**
     * The crypto review (1f056dc6, 24e52c1f): a back-off is keyed by the owed generation its run failed at, and only a
     * committed bump voids it. A step that fires a fresh re-seal and then rolls back leaves the generation, so a failed
     * run's back-off holds, and a retry in flight that then fails doubles it.
     */
    @Test
    fun aFreshReSealWhoseStepRollsBackLeavesTheBackOff() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            // Transactions are numbered; from [failFrom] on, each commit throws (and rolls back).
            var calls = 0
            var failFrom = Int.MAX_VALUE
            val failing =
                object : SessionTransactor {
                    override suspend fun <T> transact(block: suspend () -> T): T =
                        b.db.withWriteTransaction { block().also { if (calls++ >= failFrom) error("commit failed") } }
                }
            val sessions = RatchetSessions(store = b.store, dhIdentityPriv = { b.ik.priv }, spkPrivFor = { null }, transact = failing)
            val first = T + 10 + MINUTE
            deferReseal(a, b, stampedAt = T + 10)
            assertTrue(SessionEffect.Reseal in sessions.stepSetTimers(first, restarted = false)[a.nodeId].orEmpty())
            val failed = checkNotNull(sessions.beginResealRun(a.nodeId))
            sessions.endReseal(a.nodeId, failed.generation, ok = false, now = first)
            val retry = checkNotNull(sessions.beginResealRun(a.nodeId)) { "a retry in flight" }
            // A fresh re-seal fires on the pass, and its transaction rolls back.
            val again = first + 2 * MINUTE
            deferReseal(a, b, stampedAt = again - MINUTE)
            // The pass reads its peers in one transaction and steps each in its own: only the step's rolls back.
            failFrom = calls + 1
            assertTrue("the setup: the step rolled back", runCatching { sessions.stepSetTimers(again, restarted = false) }.isFailure)
            failFrom = Int.MAX_VALUE
            assertTrue("the setup: the step's deferral rolled back with it", checkNotNull(b.record()).set.resealDeferred)
            // The deferral rolled back with the step; taken off here so the next pass's own Tick fires nothing fresh.
            val rolledBack = checkNotNull(b.record())
            b.store.storeSet(
                a.nodeId,
                SessionSetRecord(
                    rolledBack.set.copy(resealDueAt = null),
                    rolledBack.keys,
                    rolledBack.enteredAt,
                    rolledBack.resealGeneration,
                ),
            )
            sessions.endReseal(a.nodeId, retry.generation, ok = false, now = again)
            assertFalse(
                "the retry's failure backs off: no fresh debt was committed",
                SessionEffect.Reseal in sessions.stepSetTimers(again + 1, restarted = false)[a.nodeId].orEmpty(),
            )
        }

    /**
     * The crypto review (24e52c1f): a facade call nested in a caller's write transaction that then rolls back. The step's
     * fresh re-seal committed only inside it, so its generation rolls back with the outer transaction, and the failed run's
     * back-off holds: a retry in flight that then fails doubles it.
     */
    @Test
    fun aFreshReSealInsideAnOuterTransactionThatRollsBackLeavesTheBackOff() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            val first = T + 10 + MINUTE
            deferReseal(a, b, stampedAt = T + 10)
            assertTrue(SessionEffect.Reseal in b.sessions.stepSetTimers(first, restarted = false)[a.nodeId].orEmpty())
            val failed = checkNotNull(b.sessions.beginResealRun(a.nodeId))
            b.sessions.endReseal(a.nodeId, failed.generation, ok = false, now = first)
            val retry = checkNotNull(b.sessions.beginResealRun(a.nodeId)) { "a retry in flight" }
            val again = first + 2 * MINUTE
            deferReseal(a, b, stampedAt = again - MINUTE)
            val outer =
                runCatching {
                    b.db.withWriteTransaction {
                        assertTrue(SessionEffect.Reseal in b.sessions.stepSetTimers(again, restarted = false)[a.nodeId].orEmpty())
                        error("the caller's transaction rolled back")
                    }
                }
            assertTrue("the setup: the outer transaction rolled back", outer.exceptionOrNull() is IllegalStateException)
            val rolledBack = checkNotNull(b.record())
            assertTrue("the setup: the step rolled back with it", rolledBack.set.resealDeferred)
            // Taken off here so the next pass's own Tick fires nothing fresh.
            b.store.storeSet(
                a.nodeId,
                SessionSetRecord(
                    rolledBack.set.copy(resealDueAt = null),
                    rolledBack.keys,
                    rolledBack.enteredAt,
                    rolledBack.resealGeneration,
                ),
            )
            b.sessions.endReseal(a.nodeId, retry.generation, ok = false, now = again)
            assertFalse(
                "the retry's failure backs off: no fresh debt was committed",
                SessionEffect.Reseal in b.sessions.stepSetTimers(again + 1, restarted = false)[a.nodeId].orEmpty(),
            )
        }

    /**
     * The crypto review (24e52c1f): a step whose transaction committed, and whose caller is then cancelled, still bumped the
     * generation on disk, which voids the failed run's back-off: the next pass runs the fresh debt at once.
     */
    @Test
    fun aFreshReSealWhoseCallerIsCancelledAfterTheCommitStillVoidsTheBackOff() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            // Transactions are numbered; from [cancelFrom] on, each commits and then its caller is cancelled.
            var calls = 0
            var cancelFrom = Int.MAX_VALUE
            val cancelling =
                object : SessionTransactor {
                    override suspend fun <T> transact(block: suspend () -> T): T =
                        b.db.withWriteTransaction { block() }.also {
                            if (calls++ >= cancelFrom) throw CancellationException("cancelled after the commit")
                        }
                }
            val sessions = RatchetSessions(store = b.store, dhIdentityPriv = { b.ik.priv }, spkPrivFor = { null }, transact = cancelling)
            val first = T + 10 + MINUTE
            deferReseal(a, b, stampedAt = T + 10)
            assertTrue(SessionEffect.Reseal in sessions.stepSetTimers(first, restarted = false)[a.nodeId].orEmpty())
            val failed = checkNotNull(sessions.beginResealRun(a.nodeId))
            sessions.endReseal(a.nodeId, failed.generation, ok = false, now = first)
            // Due again inside the back-off: the pass reads its peers, then steps, commits and is cancelled.
            val again = first + 2_000L
            deferReseal(a, b, stampedAt = again - MINUTE)
            cancelFrom = calls + 1
            assertTrue(
                "the setup: cancelled after the commit",
                runCatching { sessions.stepSetTimers(again, restarted = false) }.exceptionOrNull() is CancellationException,
            )
            cancelFrom = Int.MAX_VALUE
            assertFalse("the setup: the step committed", checkNotNull(b.record()).set.resealDeferred)
            assertTrue(
                "the fresh debt runs at the next pass, inside the old back-off",
                SessionEffect.Reseal in sessions.stepSetTimers(again + 1, restarted = false)[a.nodeId].orEmpty(),
            )
        }

    /** The crypto review on revision 142: a seal whose own transaction rolls back hands the caller nothing, its debt gone. */
    @Test
    fun aSealWhoseTransactionRollsBackFiresNothing() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            deferReseal(a, b, stampedAt = T + 10)
            val failing =
                object : SessionTransactor {
                    override suspend fun <T> transact(block: suspend () -> T): T =
                        b.db.withWriteTransaction { block().also { error("commit failed") } }
                }
            val sessions = RatchetSessions(store = b.store, dhIdentityPriv = { b.ik.priv }, spkPrivFor = { null }, transact = failing)
            val fired = java.util.Collections.synchronizedList(mutableListOf<RatchetSessions.SetEffects>())
            backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { sessions.setEffects.collect { fired += it } }
            val sealed = runCatching { sessions.sealAnswer(a.nodeId, a.ik.pub, b.prekey(), "tick".toByteArray(), AAD, T + 10 + MINUTE) }
            assertTrue("the setup: the commit threw", sealed.exceptionOrNull() is IllegalStateException)
            assertTrue("nothing fired: $fired", fired.isEmpty())
            assertTrue("rolled back: still deferred", checkNotNull(b.record()).set.resealDeferred)
        }

    /**
     * Revision 143's confirmation: a seal's effects the buffer is full for are counted, not lost unseen. A collector stuck on
     * its first item, then [BUFFERED] more fired: the next is the one dropped.
     */
    @Test
    fun aSealsEffectsTheBufferIsFullForAreCounted() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { b.sessions.setEffects.collect { awaitCancellation() } }
            var at = T + 10
            repeat(BUFFERED + 2) {
                deferReseal(a, b, stampedAt = at)
                at += MINUTE
                assertNotNull(b.trySeal("on the due minute", at))
            }
            assertEquals("one dropped", 1, b.counted.count { it == RatchetSessions.SetCounter.SET_EFFECTS_DROPPED })
        }

    /**
     * Revisions 142 and 143 §8: a send that falls on the minute a deferred re-seal is due releases it in its own step and
     * hands it to the caller ([RatchetSessions.setEffects]), persisted as owed, the minute stamped at the send.
     */
    @Test
    fun aSendAtTheDueMinuteFiresTheDeferredResealForTheCaller() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            deferReseal(a, b, stampedAt = T + 10)
            val generation = checkNotNull(b.record()).resealGeneration
            val fired = firedBy(b)
            val due = T + 10 + MINUTE
            assertNotNull(b.trySeal("on the due minute", due))
            assertEquals(listOf(a.nodeId to listOf<SessionEffect>(SessionEffect.Reseal)), fired.map { it.peerId to it.effects })
            val set = checkNotNull(b.record())
            assertEquals("owed", generation + 1, set.resealGeneration)
            assertEquals("the minute stamped at the send", due, set.set.resealAt)
            assertFalse(set.set.resealDeferred)
        }

    /** Revisions 142 and 143 §8: the reset button on the due minute fires the deferred re-seal for the caller too. */
    @Test
    fun theResetButtonAtTheDueMinuteFiresTheDeferredResealForTheCaller() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            deferReseal(a, b, stampedAt = T + 10)
            val fired = firedBy(b)
            assertTrue(b.declare(T + 10 + MINUTE, RatchetSessions.ResetCause.ON_DEMAND) is ResetSeal.Sealed)
            assertTrue("the re-seal fired", fired.any { it.peerId == a.nodeId && SessionEffect.Reseal in it.effects })
        }

    /**
     * Revisions 142 and 143 §8 with §6's 48 h retry: an answer's seal whose Tick runs the retry hands the owed declaration to
     * the caller, though the answer itself is declined while our declaration stands.
     */
    @Test
    fun anAnswerSealFiresTheFortyEightHourRetryForTheCaller() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            assertTrue(b.declare(T + 1, RatchetSessions.ResetCause.ON_DEMAND) is ResetSeal.Sealed)
            val fired = firedBy(b)
            assertEquals(RatchetSessions.AnswerSeal.Declined, b.answer(T + 1 + FORTY_NINE_HOURS))
            assertTrue(
                "the retry fired: ${fired.map { it.effects }}",
                fired.any { it.peerId == a.nodeId && SessionEffect.DeclareLoss(LossCause.RETRY) in it.effects },
            )
            assertEquals(LossCause.RETRY, checkNotNull(b.record()).set.owedDeclaration)
        }

    /**
     * Revisions 76 and 77 §1: the peer that started the pair reinstalled, holds no set record and no §7 row, and has
     * re-pinned the other side, so §1 admits it at its seal. FSR §7's count of three enters it and steps the core's one
     * input that owes the heuristic's declaration, the 6 h floor stamped; outside the keep set it stays owed, and the 60 s
     * pass mints it once the peer is kept. A member, or a second count, owes nothing more.
     */
    @Test
    fun theCountAtEntryOwesTheDeclarationInTheCore() =
        runTest {
            val (a, b) = pair()
            b.pqOn = true
            b.locked = true
            b.ready = true
            b.kept = false
            assertNull("no row, no record", b.store.session(a.nodeId))
            val now = T + TEN_MINUTES
            val effects = checkNotNull(b.sessions.oweUnreadableOnEntry(a.nodeId, now), { "admitted, not a member" })
            assertEquals(listOf<SessionEffect>(SessionEffect.DeclareLoss(LossCause.UNDECRYPTABLE)), effects)
            val set = checkNotNull(b.record(), { "the count entered the peer" }).set
            assertEquals("owed in the core", LossCause.UNDECRYPTABLE, set.owedDeclaration)
            assertEquals("the 6 h floor stamped", now, set.lossDeclaredAt)
            assertNull("a member's count is the core's own", b.sessions.oweUnreadableOnEntry(a.nodeId, now + 1))
            assertTrue("not walked while unkept", b.sessions.declarationsDue().isEmpty())
            b.kept = true
            assertEquals("the 60 s pass mints it", listOf(a.nodeId), b.sessions.declarationsDue())
        }

    /** Revision 77: a peer §1 doesn't admit (post-quantum off) takes FSR §7's reset, never the set's owe. */
    @Test
    fun theCountAtEntryOwesNothingTowardAPeerNotAdmitted() =
        runTest {
            val (a, b) = pair()
            assertNull(b.sessions.oweUnreadableOnEntry(a.nodeId, T + TEN_MINUTES))
            assertNull("nothing entered", b.record())
        }

    /**
     * The security review on step 3a: a seal sc3w's quiet gate holds back sends nothing, so it enters nothing. A ✓✓ toward a
     * pinned stranger we hold only as a never-sealed responder is quiet, and leaves no set record and the §7 row as it was.
     */
    @Test
    fun aQuietSealEntersNothing() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(a.seal("hello"))))
            val row = checkNotNull(b.store.session(a.nodeId))
            b.pqOn = true
            b.locked = true
            val quiet =
                b.sessions.sealCtl(
                    false,
                    a.nodeId,
                    a.ik.pub,
                    b.prekey(),
                    "tick".toByteArray(),
                    AAD,
                    T + 1,
                    EncEnvelope.VERSION_RATCHET,
                ) { false }
            assertEquals(RatchetSessions.AnswerSeal.Quiet, quiet)
            assertNull("no set record", b.record())
            assertEquals("the §7 row untouched", row.sendEpoch, checkNotNull(b.store.session(a.nodeId)).sendEpoch)
            assertTrue(b.counted.isEmpty())
        }

    /**
     * Revision 65: the minute pass alone runs §6's 48 h retry. A standing declaration, then 48 h with no frame in or out,
     * only [RatchetSessions.stepSetTimers] each minute: the retry is owed at the first pass 48 h after the declaration's
     * start, and not before.
     */
    @Test
    fun theMinutePassAloneRunsTheFortyEightHourRetry() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            val declaredAt = T + 1
            assertTrue(b.declare(declaredAt, RatchetSessions.ResetCause.ON_DEMAND) is ResetSeal.Sealed)
            val due = declaredAt + 48 * HOUR
            var at = declaredAt + MINUTE
            var retriedAt: Long? = null
            while (at <= due + MINUTE && retriedAt == null) {
                val effects = b.sessions.stepSetTimers(at, restarted = false)[a.nodeId].orEmpty()
                if (SessionEffect.DeclareLoss(LossCause.RETRY) in effects) retriedAt = at
                at += MINUTE
            }
            val first = checkNotNull(retriedAt) { "the minute pass never ran the retry" }
            assertTrue("not before 48 h: $first", first >= due)
            assertTrue("at the first pass past it: $first", first < due + MINUTE)
            assertEquals(LossCause.RETRY, checkNotNull(b.record()).set.owedDeclaration)
        }

    /**
     * The crypto review on step 3a (revision 46): consent folds into readiness after the seal's Tick, which can itself make
     * a declaration owed (the 48 h retry). Toward a pinned peer outside the keep set, a DM that comes due with the retry
     * seals under the standing declared session and starts nothing: no new flagged init, the retry left owed.
     */
    @Test
    fun aRetryOwedAtTheSealsTickMintsNothingOutsideTheKeepSet() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            val declared = (b.declare(T + 1, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed).envelope
            val declaredCount = b.counted.count { it == RatchetSessions.SetCounter.LOSS_DECLARED }

            b.kept = false
            val late = b.seal("late", T + 1 + FORTY_NINE_HOURS)
            assertArrayEquals("under the declared session's own init", checkNotNull(declared.r).init?.eph, checkNotNull(late.r).init?.eph)
            val set = checkNotNull(b.record()).set
            assertEquals("the retry stays owed", LossCause.RETRY, set.owedDeclaration)
            assertEquals("no new session of ours", 1, set.sessions.count { it.ours })
            assertEquals("nothing minted", declaredCount, b.counted.count { it == RatchetSessions.SetCounter.LOSS_DECLARED })
        }

    /**
     * §1 and §5 with revision 42: toward a peer whose ML-DSA key is pinned, with post-quantum on, a seal enters the set even
     * with no §7 row. Not ready, it waits (never a classical start); ready, it starts a v4 session (`pqRoots`,
     * `dmSessionsAdded`), unflagged, and its next frame rides the same init.
     */
    @Test
    fun aSealEntersAPinnedPeerAndStartsOnlyAV4SessionOnceReady() =
        runTest {
            val (a, b) = pair()
            b.pqOn = true
            b.locked = true
            assertNull("not ready: the seal waits", b.trySeal("waits"))
            val entered = checkNotNull(b.record()) { "the seal entered the peer" }
            assertTrue("with nothing to seal under", entered.set.sessions.isEmpty())
            assertNull("never a classical start", b.store.session(a.nodeId))

            b.ready = true
            val first = checkNotNull(b.trySeal("first", T + 1))
            assertNotNull("a v4 init", first.r?.init?.pq)
            assertEquals("a plain start: no flag", 0, checkNotNull(first.r).flags)
            val started = checkNotNull(b.record()).set.sessions.single()
            assertTrue(started.ours && started.state == SessionState.PENDING)
            assertEquals(1, b.pqRoots)
            assertEquals(listOf(RatchetSessions.SetCounter.SESSION_ADDED), b.counted)
            val second = checkNotNull(b.trySeal("second", T + 2))
            assertArrayEquals("the same init rides", checkNotNull(first.r).init?.eph, checkNotNull(second.r).init?.eph)
            assertEquals("first", text(a.open(first, T + 3)))
            assertEquals("second", text(a.open(second, T + 4)))
        }

    /**
     * Revisions 49, 52 and 65 §5: a frame that can't carry an init (a confirmed-only frame, a live-link tick that may go
     * unsigned, an answer) goes only under a live
     * session. Toward a peer that holds only our pending session it is not sent: nothing sealed, nothing persisted; the
     * tick says [RatchetSessions.AnswerSeal.NotSent], and an answer [RatchetSessions.AnswerSeal.Declined], which its
     * caller holds. Once the peer's answer confirms our session, all of them go under it, the held answer included.
     */
    @Test
    fun aFrameThatCantCarryAnInitIsNotSentWithoutALiveSession() =
        runTest {
            val (a, b) = pair()
            b.pqOn = true
            b.locked = true
            b.ready = true
            val first = checkNotNull(b.trySeal("first"))
            val before = checkNotNull(b.record())
            assertNull("confirmed-only: not sent", b.trySeal("config", T + 1, confirmedOnly = true))
            assertEquals("an answer is held, never dropped (revision 65 §5)", RatchetSessions.AnswerSeal.Declined, b.answer(T + 1))
            val liveLinkTick =
                b.sessions.sealCtl(
                    false,
                    a.nodeId,
                    a.ik.pub,
                    b.prekey(),
                    "tick".toByteArray(),
                    AAD,
                    T + 1,
                    EncEnvelope.VERSION_RATCHET,
                    carriesInit = false,
                )
            assertEquals("a tick that may go unsigned: not sent", RatchetSessions.AnswerSeal.NotSent, liveLinkTick)
            assertEquals("nothing sealed or stepped", before.keys, checkNotNull(b.record()).keys)

            assertEquals("first", text(a.open(first, T + 2)))
            assertEquals("back", text(b.open(a.seal("back", T + 3), T + 4)))
            assertNotNull("confirmed: it goes", b.trySeal("config", T + 5, confirmedOnly = true))
            assertTrue(b.answer(T + 6) is RatchetSessions.AnswerSeal.Sealed)
        }

    /**
     * §10's entry at a seal (revision 42) over a confirmed §7 row: the migrated session takes the row's send chain, the seal
     * continues it (the peer, still on §7, opens it), and the row keeps no chain, so the two can never both advance it.
     * Ready, the next seal upgrades (revision 1).
     */
    @Test
    fun aSealEntersOverAClassicalRowAndTakesItsChain() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            val row = checkNotNull(b.store.session(a.nodeId))
            val classicalEpochs = b.store.debugLocalEpochs(a.nodeId)
            b.pqOn = true
            b.locked = true

            val next = b.seal("after entry", T + TEN_MINUTES)
            assertNull("under the migrated classical session", next.r?.init)
            assertEquals("after entry", text(a.open(next, T + TEN_MINUTES)))
            val migrated = checkNotNull(b.record()).set.sessions.single()
            assertTrue(migrated.migrated && migrated.state == SessionState.LIVE)
            val keys = checkNotNull(b.record()).keys.getValue(migrated.id)
            assertTrue(
                "the chain continued from the row's position, never reusing an index",
                keys.sendEpoch > row.sendEpoch || (keys.sendEpoch == row.sendEpoch && keys.sendCount == row.sendCount + 1),
            )
            assertNull("the row keeps no chain", checkNotNull(b.store.session(a.nodeId)).sendChainKey)
            assertEquals("no classical epoch minted", classicalEpochs, b.store.debugLocalEpochs(a.nodeId))

            b.ready = true
            val upgrade = b.seal("upgrade", T + TWENTY_MINUTES)
            assertNotNull("the upgrade: a v4 init", upgrade.r?.init?.pq)
            assertEquals("upgrade", text(a.open(upgrade, T + TWENTY_MINUTES)))
        }

    /**
     * §6, revision 30: the lock's declaration is owed, then minted in a frame of its own once this phone is ready — never
     * toward a pinned peer outside the keep set (revision 46: consent folds into readiness), whose debt stays. The mint is
     * our flagged v4 start, standing; every later frame under it carries the flag (revision 41); the peer applies it as a
     * loss. Nothing is minted twice.
     */
    @Test
    fun anOwedDeclarationIsMintedOnceReadyAndNeverOutsideTheKeepSet() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            a.ready = true
            b.open(a.reset(T + TEN_MINUTES), T + TEN_MINUTES)
            a.ready = false
            b.locked = true
            checkNotNull(b.fail(a.reset(T + SEVEN_HOURS), "f1", T + SEVEN_HOURS))
            assertEquals(LossCause.LOCK, checkNotNull(b.record()).set.owedDeclaration)

            b.kept = false
            b.ready = true
            assertTrue("outside the keep set: not walked", b.sessions.declarationsDue().isEmpty())
            assertTrue(b.declare(T + SEVEN_HOURS + 1, RatchetSessions.ResetCause.OWED_DECLARATION) is ResetSeal.Declined)
            assertEquals("still owed", LossCause.LOCK, checkNotNull(b.record()).set.owedDeclaration)

            b.kept = true
            assertEquals(listOf(a.nodeId), b.sessions.declarationsDue())
            val minted = b.declare(T + SEVEN_HOURS + 2, RatchetSessions.ResetCause.OWED_DECLARATION) as ResetSeal.Sealed
            val header = checkNotNull(minted.envelope.r)
            assertNotNull("a v4 init", header.init?.pq)
            assertEquals(RatchetHeader.FLAG_RESET, header.flags and RatchetHeader.FLAG_RESET)
            val set = checkNotNull(b.record()).set
            assertNull("no debt left", set.owedDeclaration)
            val declared = checkNotNull(set.declared?.let(set::session))
            assertTrue(declared.ours && declared.flagged && declared.state == SessionState.PENDING)
            assertTrue(RatchetSessions.SetCounter.LOSS_DECLARED in b.counted)
            assertTrue("nothing owed any more", b.sessions.declarationsDue().isEmpty())
            assertTrue(b.declare(T + SEVEN_HOURS + 3, RatchetSessions.ResetCause.OWED_DECLARATION) is ResetSeal.Declined)

            val follow = b.seal("follow", T + SEVEN_HOURS + 4)
            assertEquals("its follow-up flagged too", RatchetHeader.FLAG_RESET, checkNotNull(follow.r).flags and RatchetHeader.FLAG_RESET)
            assertEquals("ctl1", text(a.open(minted.envelope, T + SEVEN_HOURS + 5)))
            assertTrue("a heard the loss", checkNotNull(a.lastStep).effects.any { it is SessionEffect.LossHeard })
        }

    /**
     * §6: an on-demand reset toward a set peer is our own flagged start, at once when ready (revision 37); any other FSR §7
     * cause declines with nothing owed; a heard loss's peer seals every seed and DM under the send session the core reads.
     */
    @Test
    fun anOnDemandResetIsOurFlaggedStartAndASeedSealsUnderTheSendSession() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            assertTrue(b.declare(T + 1, RatchetSessions.ResetCause.UNREADABLE) is ResetSeal.Declined)
            val seed =
                b.sessions.sealCtl(false, a.nodeId, a.ik.pub, b.prekey(), "seed".toByteArray(), AAD, T + 2, EncEnvelope.VERSION_RATCHET)
            assertEquals(
                "a seed under the send session",
                b.sessions.rootTagFor(a.nodeId),
                (seed as RatchetSessions.AnswerSeal.Sealed).rootTag,
            )
            val onDemand = b.declare(T + 3, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed
            assertEquals(RatchetHeader.FLAG_RESET, checkNotNull(onDemand.envelope.r).flags and RatchetHeader.FLAG_RESET)
            val set = checkNotNull(b.record()).set
            assertNotNull("it stands", set.declared)
            assertEquals(
                "the peer's session is receive-only while it stands",
                1,
                set.sessions.count { it.state == SessionState.RECEIVE_ONLY },
            )
            val exported = b.sessions.exportedRoots().single { it.peerId == a.nodeId }
            val declaredScope =
                exported.sessions.single {
                    it.exportRoot.toList() ==
                        RatchetCrypto.exportRoot(checkNotNull(b.record()).keys.getValue(checkNotNull(set.declared)).root).toList()
                }
            assertEquals("our declared session is in the unit while it stands", 1, declaredScope.unitIndex)
            assertNull("a set scope has no reset init", exported.pendingResetInit)
        }

    /** A seal toward the peer and the stamp it went out on ([RatchetSessions.TaggedSeal.sentAt]). */
    private suspend fun Side.sealStamped(
        text: String,
        now: Long,
    ): RatchetSessions.TaggedSeal {
        clock = now
        return checkNotNull(sessions.sealDmTagged(peer.nodeId, peer.ik.pub, prekey(), text.toByteArray(), AAD, now))
    }

    /** [Side.open] with the frame's own `sentAt`, as the pipeline passes `env.sentAt`: option (b) reads it. */
    private suspend fun Side.openAt(
        env: EncEnvelope,
        now: Long,
        sentAt: Long,
    ) {
        val r = checkNotNull(env.r)
        val peeked = sessions.peekOpen(nodeId, peer.nodeId, peer.ik.pub, r, nonceOf(env), env.ct, AAD, now, sentAt)
        assertTrue("opens", peeked is OpenOutcome.Opened)
        assertTrue(sessions.commitOpen(nodeId, peer.nodeId, peer.ik.pub, r, nonceOf(env), env.ct, AAD, now, sentAt) { lastStep = it.set })
    }

    /** Both sides' first set sessions, exchanged and confirmed. */
    private suspend fun converged(): Pair<Side, Side> {
        val (a, b) = pair()
        a.ready = true
        b.ready = true
        a.pqOn = true
        b.pqOn = true
        a.sealStamped("hello", T).let { b.openAt(it.envelope, T, it.sentAt) }
        b.sealStamped("back", T + 1).let { a.openAt(it.envelope, T + 1, it.sentAt) }
        return a to b
    }

    /** Two exchanges each way at [at], every frame opened on its own stamp, then whether both send under one session. */
    private suspend fun settled(
        a: Side,
        b: Side,
        at: Long,
    ): Boolean {
        repeat(2) { i ->
            a.sealStamped("a$i", at).let { b.openAt(it.envelope, at, it.sentAt) }
            b.sealStamped("b$i", at).let { a.openAt(it.envelope, at, it.sentAt) }
        }
        return a.sessions.rootTagFor(b.nodeId) == b.sessions.rootTagFor(a.nodeId)
    }

    /**
     * Revision 147, §8: the tie. Both declarations read one millisecond; A answers B's declaration either after declaring
     * itself (iOS's seed 38) or before. A's seals draw one stamp each, so A's answer and A's init never carry one `sentAt`,
     * and both orders converge whichever declared id is smaller. Runs until both id orders have been seen in each order.
     */
    @Test
    fun crossingDeclarationsInOneMillisecondConvergeInBothOrders() =
        runTest {
            for (answerFirst in listOf(false, true)) {
                val seen = HashSet<Boolean>()
                var runs = 0
                while (seen.size < 2) {
                    check(runs++ < TIE_RUNS_MAX) { "both id orders not seen in $TIE_RUNS_MAX runs" }
                    val (a, b) = converged()
                    val tie = T + HOUR
                    val bobs = b.declare(tie, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed
                    var alices = if (answerFirst) null else a.declare(tie, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed
                    a.openAt(bobs.envelope, tie, bobs.sentAt)
                    val answer = a.sealStamped("answer", tie)
                    b.openAt(answer.envelope, tie, answer.sentAt)
                    if (alices == null) alices = a.declare(tie, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed
                    assertNotEquals("A's answer and A's init carry two stamps", alices.sentAt, answer.sentAt)
                    assertEquals("A's seals in lock order", answerFirst, answer.sentAt < alices.sentAt)
                    b.openAt(alices.envelope, tie, alices.sentAt)
                    val bobId =
                        checkNotNull(b.record())
                            .set.sessions
                            .first { it.ours && it.flagged }
                            .id
                    val aliceId =
                        checkNotNull(a.record())
                            .set.sessions
                            .first { it.ours && it.flagged }
                            .id
                    seen += bobId < aliceId
                    assertTrue("converged (answer first: $answerFirst, B's id smaller: ${bobId < aliceId})", settled(a, b, tie))
                }
            }
        }

    /**
     * Revisions 147 and 148, §8: a seal whose caller read its `now` before a declaration and took the lock after it (a slow
     * attachment seal against a concurrent declaration mint) still goes out on a stamp past the declaration's: the draw
     * reads the clock itself under the lock, never the caller's `now`.
     */
    @Test
    fun aSealAskedUnderAnEarlierClockStillStampsAfterTheDeclaration() =
        runTest {
            val (a, b) = converged()
            assertNotNull("in the set", a.record())
            val at = T + HOUR
            val declared = a.declare(at, RatchetSessions.ResetCause.ON_DEMAND) as ResetSeal.Sealed
            // Asked under a `now` read before the declaration, past θ behind its clock: the draw reads the clock itself under
            // the lock (revision 148), so it follows the declaration's; a draw on the caller's `now` would read a step back.
            val stale = at - StampSource.STEP_BACK_MS - 1
            val delayed = checkNotNull(a.sessions.sealDmTagged(b.nodeId, b.ik.pub, a.prekey(), "slow".toByteArray(), AAD, stale))
            assertTrue("past the declaration's stamp", delayed.sentAt > declared.sentAt)
            b.openAt(declared.envelope, at, declared.sentAt)
            b.openAt(delayed.envelope, at, delayed.sentAt)
            assertTrue("converged", settled(a, b, at))
        }

    /**
     * Revision 148, §8 "It persists": a clock an hour fast, corrected while the app wasn't running. The source keeps
     * nothing in memory: each draw reads the mark its peer's record persisted, the fast reading with it, so the first draw
     * after the correction reads as a step back and every draw stays within θ of the clock.
     */
    @Test
    fun aClockCorrectedBackAnHourWhileNotRunningDrawsWithinTheta() =
        runTest {
            val (a, b) = converged()
            val fast = T + 2 * HOUR
            repeat(3) { a.sealStamped("fast $it", fast).let { s -> b.openAt(s.envelope, fast, s.sentAt) } }
            assertEquals("the fast reading persisted", fast, checkNotNull(a.store.stampMark(b.nodeId)).lastClock)
            // The process restarts with the clock corrected: a fresh facade over the same store draws from the persisted mark.
            val corrected = T + HOUR
            val restarted = a.facade()
            for (clock in listOf(corrected, corrected, corrected + 1_000L, corrected + 2_000L)) {
                a.clock = clock
                val stamp =
                    checkNotNull(restarted.sealDmTagged(b.nodeId, b.ik.pub, a.prekey(), "after".toByteArray(), AAD, clock)).sentAt
                assertTrue("$stamp leads $clock by more than θ", stamp - clock <= StampSource.STEP_BACK_MS)
            }
        }

    /** Revision 148, §8: a peer's stamps never feed our source, however far ahead they read. */
    @Test
    fun aPeersStampsLeaveOurDrawsUnmoved() =
        runTest {
            val (a, b) = converged()
            val at = T + HOUR
            val before = b.store.stampMark(a.nodeId)
            for (sentAt in listOf(at + 5 * MINUTE - 1_000L, Long.MAX_VALUE)) {
                a.sealStamped("ahead", at).let { b.openAt(it.envelope, at, sentAt) }
            }
            assertEquals("unmoved by what we opened", before, b.store.stampMark(a.nodeId))
            assertEquals(StampSource.draw(before, at), b.sealStamped("ours", at).sentAt)
        }

    /** Revision 148, §8: the mark moves only when the drawing unit commits; a unit that fails leaves the source unmoved. */
    @Test
    fun aFailedSendUnitLeavesTheSourceUnmoved() =
        runTest {
            val (a, b) = converged()
            val at = T + HOUR
            val before = a.store.stampMark(b.nodeId)
            val failed =
                runCatching {
                    a.transactor.transact {
                        a.sealStamped("rolled back", at + 3_000L)
                        error("the unit fails after the seal")
                    }
                }
            assertTrue(failed.isFailure)
            assertEquals("unmoved", before, a.store.stampMark(b.nodeId))
            assertEquals(StampSource.draw(before, at), a.sealStamped("next", at).sentAt)
        }

    /**
     * The session-set contract §11, revisions 153 and 154: while our declaration stands it is a pending declaration the
     * restore's anchor carries, under the declared session's init and with its own frame id; once the peer answers (the
     * declaration confirms) it is no longer listed.
     */
    @Test
    fun aStandingDeclarationIsListedWithItsFrameIdUntilItConfirms() =
        runTest {
            val (a, b) = converged()
            val at = T + HOUR
            a.clock = at
            val declared = a.reset(at, RatchetSessions.ResetCause.ON_DEMAND, "decl") as ResetSeal.Sealed
            val id = checkNotNull(checkNotNull(a.record()).set.declared)
            val init = checkNotNull(checkNotNull(a.record()).keys.getValue(id).initEphPub)
            val pending = a.sessions.ownPendingDeclarations().single()
            assertEquals(b.nodeId, pending.peerId)
            assertArrayEquals("the declared session's init", init, pending.initEphPub)
            assertEquals("the declaration's own frame", "decl", pending.frameId)

            // Bob adds the declaration and writes under it; Alice opens that, and her declaration is answered.
            b.openAt(declared.envelope, at, declared.sentAt)
            b.sealStamped("answer", at + HOUR).let { a.openAt(it.envelope, at + HOUR, it.sentAt) }
            assertTrue("none stands once answered", a.sessions.ownPendingDeclarations().isEmpty())
        }

    /**
     * Revision 154: nothing re-sends a declaration toward a set peer. A [RatchetSessions.ResetCause.RESEND_OWN] while ours
     * stands is declined, seals nothing and leaves the declaration's frame id as it was.
     */
    @Test
    fun aResendOwnTowardASetPeerIsDeclinedAndKeepsTheDeclarationsFrame() =
        runTest {
            val (a, _) = converged()
            val at = T + HOUR
            a.clock = at
            val declared = a.reset(at, RatchetSessions.ResetCause.ON_DEMAND, "decl") as ResetSeal.Sealed
            val init = checkNotNull(declared.envelope.r?.init).eph
            a.clock = at + 20 * HOUR
            val again = a.reset(at + 20 * HOUR, RatchetSessions.ResetCause.RESEND_OWN, "re1")
            assertTrue("declined: $again", again is ResetSeal.Declined)
            val pending = a.sessions.ownPendingDeclarations().single()
            assertEquals("still the declaration's own frame", "decl", pending.frameId)
            assertArrayEquals("still its init", init, pending.initEphPub)
        }

    /**
     * Revisions 153 and 154: the anchor takes each declaration by its own frame id. The id survives a restart (a fresh
     * facade over the same store); §6's retry, owed 48 h on and minted by the 60 s pass on that facade, is listed under
     * its new init with its own id; and once that one confirms, none is listed.
     */
    @Test
    fun theDeclarationsFrameIdSurvivesARestartAndTheRetryIsListedWithItsOwn() =
        runTest {
            val (a, b) = converged()
            val at = T + HOUR
            a.clock = at
            val first = a.reset(at, RatchetSessions.ResetCause.ON_DEMAND, "decl") as ResetSeal.Sealed
            val firstInit = checkNotNull(first.envelope.r?.init).eph
            val restarted = a.facade()
            assertEquals("a restart keeps it", "decl", restarted.ownPendingDeclarations().single().frameId)

            // §6's retry, on the restarted facade: owed at the minute pass 48 h on, then minted by the 60 s pass.
            var now = at + 48 * HOUR
            while (restarted.declarationsDue().isEmpty()) {
                now += MINUTE
                assertTrue("the retry came due", now <= at + 49 * HOUR)
                restarted.stepSetTimers(now, restarted = false)
            }
            assertEquals(LossCause.RETRY, checkNotNull(a.record()).set.owedDeclaration)
            a.clock = now
            val retry =
                restarted.sealResetDm(
                    b.nodeId,
                    b.ik.pub,
                    a.prekey(),
                    "ctl1".toByteArray(),
                    RatchetSessions.SealAad(now, "retry") { AAD },
                    now,
                    RatchetSessions.ResetCause.OWED_DECLARATION,
                ) as ResetSeal.Sealed
            val retryInit = checkNotNull(retry.envelope.r?.init).eph
            assertFalse("a new init", retryInit.contentEquals(firstInit))
            val pending = restarted.ownPendingDeclarations().single()
            assertEquals("the retry's own frame", "retry", pending.frameId)
            assertArrayEquals("under the retry's init", retryInit, pending.initEphPub)
            assertEquals(
                "another restart reads it back",
                "retry",
                a
                    .facade()
                    .ownPendingDeclarations()
                    .single()
                    .frameId,
            )

            b.openAt(retry.envelope, now, retry.sentAt)
            b.sealStamped("answer", now + HOUR).let { a.openAt(it.envelope, now + HOUR, it.sentAt) }
            assertTrue("none once confirmed", a.facade().ownPendingDeclarations().isEmpty())
        }

    /**
     * Revisions 153 and 154: §6's retry owed at 48 h and minted by a DM's own seal, before the 60 s pass, is listed with
     * that DM's frame id under its new init, so a restore's anchor takes the DM that carries it.
     */
    @Test
    fun aRetryMintedByADmIsListedWithTheDmsFrameId() =
        runTest {
            val (a, _) = converged()
            val at = T + HOUR
            a.clock = at
            val first = a.reset(at, RatchetSessions.ResetCause.ON_DEMAND, "decl") as ResetSeal.Sealed
            var now = at + 48 * HOUR
            while (checkNotNull(a.record()).set.owedDeclaration == null) {
                now += MINUTE
                assertTrue("the retry came due", now <= at + 49 * HOUR)
                a.sessions.stepSetTimers(now, restarted = false)
            }
            a.clock = now
            val dm =
                checkNotNull(
                    a.sessions.sealDmTagged(
                        a.peer.nodeId,
                        a.peer.ik.pub,
                        a.prekey(),
                        "late".toByteArray(),
                        RatchetSessions.SealAad(now, "dm1") { AAD },
                        now,
                    ),
                )
            val init = checkNotNull(dm.envelope.r?.init).eph
            assertFalse("a new init", init.contentEquals(checkNotNull(first.envelope.r?.init).eph))
            assertTrue("flagged", checkNotNull(dm.envelope.r).flags and RatchetHeader.FLAG_RESET != 0)
            val pending = a.sessions.ownPendingDeclarations().single()
            assertEquals("the DM's own frame", "dm1", pending.frameId)
            assertArrayEquals("under the DM's init", init, pending.initEphPub)
        }

    /**
     * §6 and revision 154: past one 49 h clock step, the minute passes that follow mint exactly one retry declaration, each
     * with its own frame id, however many passes run; four such steps give four. While a retry is owed and not yet minted,
     * the standing declaration stays listed with its own id.
     */
    @Test
    fun eachFortyNineHourStepMintsExactlyOneRetry() =
        runTest {
            val (a, _) = converged()
            var now = T + HOUR
            a.clock = now
            a.reset(now, RatchetSessions.ResetCause.ON_DEMAND, "decl") as ResetSeal.Sealed
            val minted = mutableListOf<SessionId>()
            repeat(4) { step ->
                now += 49 * HOUR
                val before = minted.size
                repeat(10) { pass ->
                    a.clock = now
                    a.sessions.stepSetTimers(now, restarted = false)
                    if (a.sessions.declarationsDue().isNotEmpty()) {
                        // Owed and not yet minted: the standing declaration is still listed, so its anchor stays on the table.
                        val standing = if (step == 0) "decl" else "retry-${step - 1}-0"
                        assertEquals(
                            "listed while the retry is owed",
                            standing,
                            a.sessions
                                .ownPendingDeclarations()
                                .single()
                                .frameId,
                        )
                    }
                    // The 60 s pass's mint, as `InboundPipeline.stepSetTimers` runs it for each peer due.
                    a.sessions.declarationsDue().forEach { _ ->
                        val sealed = a.reset(now, RatchetSessions.ResetCause.OWED_DECLARATION, "retry-$step-$pass")
                        if (sealed is ResetSeal.Sealed) minted += checkNotNull(checkNotNull(a.record()).set.declared)
                    }
                    now += MINUTE
                }
                assertEquals("one retry in step $step: $minted", before + 1, minted.size)
                assertEquals(
                    "its own frame",
                    "retry-$step-0",
                    a.sessions
                        .ownPendingDeclarations()
                        .single()
                        .frameId,
                )
            }
        }

    /** The ctl-1 frames a re-send's own declaration flooded ([RatchetSessions.DeclarationFrame.flood]): envelope and stamp. */
    private class Flooded {
        val frames = mutableListOf<Pair<EncEnvelope, Long>>()
    }

    /**
     * A re-send of frame [frameId] toward the peer at [now] (revision 168): its seal hands [declarationId]'s frame for a
     * declaration of its own, whose flood lands in [flooded]. [prekey] is the peer's prekey as pinned now.
     */
    @Suppress("LongParameterList") // the re-send's frame, its declaration's and the pin
    private suspend fun Side.resend(
        text: String,
        now: Long,
        frameId: String,
        declarationId: String,
        flooded: Flooded,
        prekey: RatchetEngine.PeerPrekey = prekey(),
    ): RatchetSessions.TaggedSeal? {
        clock = now
        return sessions.sealDmTagged(
            peer.nodeId,
            peer.ik.pub,
            prekey,
            text.toByteArray(),
            RatchetSessions.SealAad(now, frameId) { AAD },
            now,
            declareFirst =
                RatchetSessions.DeclarationFrame(RatchetSessions.SealAad(now, declarationId) { AAD }, "ctl1".toByteArray()) { env, at ->
                    flooded.frames += env to at
                },
        )
    }

    /** A first send of frame [frameId] at [now]: no declaration frame handed in. */
    private suspend fun Side.firstSend(
        text: String,
        now: Long,
        frameId: String,
    ): RatchetSessions.TaggedSeal {
        clock = now
        return checkNotNull(
            sessions.sealDmTagged(
                peer.nodeId,
                peer.ik.pub,
                prekey(),
                text.toByteArray(),
                RatchetSessions.SealAad(now, frameId) { AAD },
                now,
            ),
        )
    }

    /** One frame of the peer's at [now] that no session here opens (its last byte flipped), committed as failed under [frameId]. */
    private suspend fun Side.failsToOpen(
        now: Long,
        frameId: String,
    ) {
        val env = peer.sealStamped("lost $frameId", now).envelope
        val ct = env.ct.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        checkNotNull(
            sessions.commitSetFailure(
                nodeId,
                peer.nodeId,
                peer.ik.pub,
                checkNotNull(env.r),
                nonceOf(env),
                ct,
                AAD,
                now,
                null,
                frameId,
                true,
            ),
        )
    }

    /**
     * The capped restore case's order (seeds 1087 and 2196): [a]'s declaration D1 stands, her DM `dm1` goes out under it and
     * [b] reads both; then, past the 6 h floor, two of [b]'s frames fail at [a], his answer confirms D1, and a third fails,
     * so the heuristic owes a new declaration in the same pass as the confirmation's re-seal. Returns that instant.
     */
    private suspend fun confirmedThenOwed(
        a: Side,
        b: Side,
    ): Long {
        val at = T + HOUR
        a.clock = at
        val d1 = a.reset(at, RatchetSessions.ResetCause.ON_DEMAND, "decl") as ResetSeal.Sealed
        val dm = a.firstSend("dm", at, "dm1")
        b.openAt(d1.envelope, at, d1.sentAt)
        b.openAt(dm.envelope, at, dm.sentAt)
        val later = at + SEVEN_HOURS
        a.failsToOpen(later, "u1")
        a.failsToOpen(later, "u2")
        b.sealStamped("answer", later).let { a.openAt(it.envelope, later, it.sentAt) }
        assertNull("D1 confirmed", checkNotNull(a.record()).set.declared)
        a.failsToOpen(later, "u3")
        assertEquals("a new declaration owed", LossCause.UNDECRYPTABLE, checkNotNull(a.record()).set.owedDeclaration)
        return later
    }

    /**
     * Revision 168 (§6): a re-send whose start would be flagged — here a declaration owed after its DM's first copy
     * confirmed the last one — mints that declaration first in a ctl-1 frame of its own, under a fresh id, and seals the
     * re-send under it. The ctl-1 carries the new init with the flag; the anchor records its id, never the DM's; the peer
     * adds the declaration from that frame alone and then opens the re-sent copy under it.
     */
    @Test
    fun aReSendWhoseStartWouldDeclareMintsTheDeclarationInAFrameOfItsOwnFirst() =
        runTest {
            val (a, b) = converged()
            val now = confirmedThenOwed(a, b) + 1
            val flooded = Flooded()
            val resent = checkNotNull(a.resend("dm", now, "dm1", "x1", flooded))

            val (declaration, stamp) = flooded.frames.single()
            val init = checkNotNull(declaration.r?.init) { "the declaration carries the new init" }
            assertNotNull("a v4 init", init.pq)
            assertEquals("flagged", RatchetHeader.FLAG_RESET, checkNotNull(declaration.r).flags and RatchetHeader.FLAG_RESET)
            assertArrayEquals("the re-send rides the same init", init.eph, checkNotNull(resent.envelope.r?.init).eph)
            assertTrue("a later stamp than the declaration's", resent.sentAt > stamp)
            val set = checkNotNull(a.record()).set
            assertNull("the debt is paid", set.owedDeclaration)
            val declared = checkNotNull(set.declared)
            val pending = a.sessions.ownPendingDeclarations().single()
            assertEquals("the anchor takes the declaration's own frame", "x1", pending.frameId)
            assertArrayEquals(init.eph, pending.initEphPub)

            b.openAt(declaration, now, stamp)
            assertNotNull("b added the declaration from its own frame", checkNotNull(b.record()).set.session(declared))
            assertTrue("b heard the loss", checkNotNull(b.lastStep).effects.any { it is SessionEffect.LossHeard })
            b.openAt(resent.envelope, now, resent.sentAt)
        }

    /**
     * Revision 168, the field order: the peer's ✓✓ for the DM's first copy drops the re-send from the hold, so the re-sealed
     * copy never reaches it. The declaration's own frame does: the peer adds it, its next frame confirms it, and the pair
     * sends under one session with nothing more from [a].
     */
    @Test
    fun aReSendDroppedOnThePeersTickStillDeliversTheDeclaration() =
        runTest {
            val (a, b) = converged()
            val now = confirmedThenOwed(a, b) + 1
            val flooded = Flooded()
            checkNotNull(a.resend("dm", now, "dm1", "x1", flooded))
            // The re-sealed copy is lost; only the declaration's frame reaches b.
            val (declaration, stamp) = flooded.frames.single()
            val declared = checkNotNull(checkNotNull(a.record()).set.declared)
            b.openAt(declaration, now, stamp)
            assertNotNull("b holds a's new declaration", checkNotNull(b.record()).set.session(declared))
            b.sealStamped("after", now + MINUTE).let { a.openAt(it.envelope, now + MINUTE, it.sentAt) }
            assertNull("a's declaration is answered", checkNotNull(a.record()).set.declared)
            assertEquals("one session", a.sessions.rootTagFor(b.nodeId), b.sessions.rootTagFor(a.nodeId))
        }

    /**
     * Revision 175 (§6), replacing revision 168's third case: a declaration stands, the peer's prekeys move on, and the next
     * seal is a re-send. The declared session stays the only candidate whatever the peer's prekeys are, so the re-send seals
     * under it, flagged with its init, and no declaration frame goes beside it: nothing is minted.
     */
    @Test
    fun aReSendAfterThePeersPrekeysMoveRidesTheStandingDeclaration() =
        runTest {
            val (a, b) = converged()
            val at = T + HOUR
            a.clock = at
            val d1 = a.reset(at, RatchetSessions.ResetCause.ON_DEMAND, "decl") as ResetSeal.Sealed
            val declared = checkNotNull(checkNotNull(a.record()).set.declared)
            a.firstSend("dm", at, "dm1")
            val moved = RatchetEngine.PeerPrekey(id = 2, pub = b.spk2.pub)
            val flooded = Flooded()
            val resent = checkNotNull(a.resend("dm", at + HOUR, "dm1", "x1", flooded, prekey = moved))

            assertTrue("no declaration frame of its own", flooded.frames.isEmpty())
            val header = checkNotNull(resent.envelope.r)
            assertArrayEquals("under the standing declaration", checkNotNull(d1.envelope.r?.init).eph, checkNotNull(header.init).eph)
            assertEquals("flagged", RatchetHeader.FLAG_RESET, header.flags and RatchetHeader.FLAG_RESET)
            assertEquals("the declaration stands", declared, checkNotNull(a.record()).set.declared)
            assertEquals("declared once", 1, a.counted.count { it == RatchetSessions.SetCounter.LOSS_DECLARED })
            b.openAt(resent.envelope, at + HOUR, resent.sentAt)
            assertNotNull("b added it", checkNotNull(b.record()).set.session(declared))
        }

    /**
     * Revision 168's bounds: a DM's first send still mints an owed declaration on its own frame, with no ctl-1 beside it;
     * and an unflagged start on a re-send (our own first-contact init, whose prekey the peer has left) stands, with no ctl-1.
     */
    @Test
    fun aFirstSendStillMintsAndAnUnflaggedStartOnAReSendStands() =
        runTest {
            val (a, b) = converged()
            val now = confirmedThenOwed(a, b) + 1
            val first = a.firstSend("fresh", now, "dm2")
            assertNotNull("the first send carries the init", first.envelope.r?.init)
            assertEquals("flagged", RatchetHeader.FLAG_RESET, checkNotNull(first.envelope.r).flags and RatchetHeader.FLAG_RESET)
            assertEquals(
                "minted on the DM's own frame",
                "dm2",
                a.sessions
                    .ownPendingDeclarations()
                    .single()
                    .frameId,
            )

            val (c, d) = pair()
            c.ready = true
            d.ready = true
            c.pqOn = true
            d.pqOn = true
            c.sealStamped("hello", T)
            val flooded = Flooded()
            val resent = checkNotNull(c.resend("hello", T + HOUR, "hello1", "x1", flooded, RatchetEngine.PeerPrekey(2, d.spk2.pub)))
            assertTrue("no ctl-1 for an unflagged start", flooded.frames.isEmpty())
            val header = checkNotNull(resent.envelope.r)
            assertEquals("a new init under the new prekey", 2, checkNotNull(header.init).pkid)
            assertEquals("not flagged", 0, header.flags and RatchetHeader.FLAG_RESET)
            assertNull("nothing declared", checkNotNull(c.record()).set.declared)
        }

    /**
     * Revision 169 (§6), the gate, on revision 175's premise: a seal needs a mint only while nothing is a candidate, as while
     * a state loss is owed with nothing declared yet ([owedStateLossOutside]). Toward a pinned peer outside the keep set, a
     * ✓✓ then waits, with nothing minted.
     */
    @Test
    fun aTickOutsideTheKeepSetWaitsWhenItsStartWouldBeFlagged() =
        runTest {
            val (a, _) = converged()
            val owed = owedStateLossOutside(a)
            assertEquals("waits", RatchetSessions.AnswerSeal.CannotSeal, a.tick(owed.at + HOUR))
            owed.assertNothingMinted(a)
        }

    /** Revision 169 (§6): the same, then the user accepts the peer. The ✓✓ goes, and its own frame declares. */
    @Test
    fun aTickThatWaitedOutsideTheKeepSetGoesDeclaredOnceThePeerIsKept() =
        runTest {
            val (a, b) = converged()
            val owed = owedStateLossOutside(a)
            assertEquals(RatchetSessions.AnswerSeal.CannotSeal, a.tick(owed.at + HOUR))
            owed.assertNothingMinted(a)

            a.kept = true
            val tick = a.tick(owed.at + HOUR + MINUTE) as RatchetSessions.AnswerSeal.Sealed
            owed.assertDeclaredBy(a, b, tick.env, tick.sentAt, owed.at + HOUR + MINUTE)
        }

    /**
     * Revisions 169 and 170 (§6): the same, then the user writes the peer a DM. It counts as consent at its own seal, so it
     * goes at once, flagged, where a seal with no such consent waits.
     */
    @Test
    fun aUsersDmOutsideTheKeepSetGoesAtOnceFlagged() =
        runTest {
            val (a, b) = converged()
            val owed = owedStateLossOutside(a)
            val now = owed.at + HOUR
            assertNull("no consent of its own: it waits", a.userDm("dm", now, a.prekey(), userConsents = false))
            owed.assertNothingMinted(a)

            val dm = checkNotNull(a.userDm("dm", now, a.prekey(), userConsents = true)) { "the user's DM waited" }
            owed.assertDeclaredBy(a, b, dm.envelope, dm.sentAt, now)
        }

    /**
     * Revision 170 (§6), on revision 175: a declaration owed (the 48 h retry falls due at the seal's Tick) while the standing
     * one is still held. Consent withholds only the mint: a ✓✓, and a DM with no consent of its own, go under the standing
     * declaration with nothing minted and the debt kept. The user's DM goes at once and mints it, flagged.
     */
    @Test
    fun aUsersDmWithADeclarationOwedOutsideTheKeepSetGoesAtOnceFlagged() =
        runTest {
            val (a, b) = converged()
            val standing = standingThenMoved(a)
            val now = standing.at + FORTY_NINE_HOURS
            val tick = a.tick(now, standing.moved) as RatchetSessions.AnswerSeal.Sealed
            standing.assertUnderIt("a ✓✓ goes under the standing declaration", tick.env)
            assertEquals("still owed", LossCause.RETRY, checkNotNull(a.record()).set.owedDeclaration)
            val dm0 = checkNotNull(a.userDm("dm0", now, standing.moved, userConsents = false)) { "a DM with no consent waited" }
            standing.assertUnderIt("so does a DM with no consent of its own", dm0.envelope)
            standing.assertNothingMinted(a)

            val dm = checkNotNull(a.userDm("dm", now, standing.moved, userConsents = true)) { "the user's DM waited" }
            standing.assertDeclaredBy(a, b, dm.envelope, dm.sentAt, now)
            assertNull("the debt is paid", checkNotNull(a.record()).set.owedDeclaration)
        }

    /**
     * Revision 169 (§6): a classical declared session stands toward a pinned peer outside the keep set (our §7 reset,
     * migrated as the declared session, revision 41). The upgrade would be a flagged start, so a ✓✓ goes under the
     * classical declared session instead: no v4 init, nothing declared.
     */
    @Test
    fun aTickUnderAClassicalDeclarationOutsideTheKeepSetGoesUnderIt() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            val reset = b.reset(T + TEN_MINUTES)
            val resetInit = checkNotNull(reset.r?.init)
            assertNull("a classical reset", resetInit.pq)
            b.pqOn = true
            b.locked = true
            b.ready = true
            b.kept = false

            val tick = b.tick(T + TWENTY_MINUTES) as RatchetSessions.AnswerSeal.Sealed
            val header = checkNotNull(tick.env.r)
            assertNull("no v4 init", header.init?.pq)
            assertArrayEquals("under the classical declaration's own init", resetInit.eph, checkNotNull(header.init).eph)
            assertEquals("it carries the flag", RatchetHeader.FLAG_RESET, header.flags and RatchetHeader.FLAG_RESET)
            val set = checkNotNull(b.record()).set
            val declared = checkNotNull(set.session(checkNotNull(set.declared)))
            assertEquals(Kind.CLASSICAL, declared.kind)
            assertTrue("no post-quantum session", set.sessions.none { it.kind == Kind.POST_QUANTUM })
            assertEquals("nothing declared", 0, b.counted.count { it == RatchetSessions.SetCounter.LOSS_DECLARED })
            assertEquals("nothing minted", 0, b.pqRoots)
            assertEquals("tick", text(a.open(tick.env, T + TWENTY_MINUTES)))
        }

    /** [owedStateLossOutside]'s state: when, and the counts before. */
    private inner class OwedLoss(
        val at: Long,
        val declaredCount: Int,
        val pqRoots: Int,
    ) {
        suspend fun assertNothingMinted(a: Side) {
            val set = checkNotNull(a.record()).set
            assertTrue("the state loss is still owed", set.owesStateLoss)
            assertTrue("no session of ours", set.sessions.none { it.ours })
            assertEquals("nothing declared", declaredCount, a.counted.count { it == RatchetSessions.SetCounter.LOSS_DECLARED })
            assertEquals("nothing minted", pqRoots, a.pqRoots)
        }

        /** [env], sealed at [now] on [sentAt], carries [a]'s flagged declaration, the state loss's, and [b] adds it. */
        suspend fun assertDeclaredBy(
            a: Side,
            b: Side,
            env: EncEnvelope,
            sentAt: Long,
            now: Long,
        ) {
            val header = checkNotNull(env.r)
            assertNotNull("a v4 init", checkNotNull(header.init) { "no init" }.pq)
            assertEquals("flagged", RatchetHeader.FLAG_RESET, header.flags and RatchetHeader.FLAG_RESET)
            val declared = checkNotNull(checkNotNull(a.record()).set.declared) { "nothing declared" }
            assertEquals("declared once", declaredCount + 1, a.counted.count { it == RatchetSessions.SetCounter.LOSS_DECLARED })
            b.openAt(env, now, sentAt)
            assertNotNull("the peer added it", checkNotNull(b.record()).set.session(declared))
        }
    }

    /**
     * Revision 175: a seal toward a set peer needs a mint only while nothing is a candidate. [a]'s set steps through the core's
     * `Wiped` at [T] plus an hour, the state a restore leaves (its state loss owed, nothing declared yet, §6 revision 4), and
     * the peer leaves her keep set.
     */
    private suspend fun owedStateLossOutside(a: Side): OwedLoss {
        val at = T + HOUR
        a.clock = at
        val stored = checkNotNull(a.record())
        val ctx = SendContext(peerSpk = 1, peerKem = 1, readyPq = true)
        val wiped = SessionSet.step(stored.set, SessionEvent.Wiped(at), ctx).set
        a.store.storeSet(a.peer.nodeId, SessionSetRecord(wiped, emptyMap(), stored.enteredAt))
        a.kept = false
        return OwedLoss(at, a.counted.count { it == RatchetSessions.SetCounter.LOSS_DECLARED }, a.pqRoots)
    }

    /**
     * [standingThenMoved]'s state: [a]'s standing declaration and the reset that sealed it ([envelope]), the peer's moved
     * prekey, and the counts before.
     */
    private inner class StandingMoved(
        val at: Long,
        val declared: SessionId,
        val envelope: EncEnvelope,
        val moved: RatchetEngine.PeerPrekey,
        val ours: Set<SessionId>,
        val declaredCount: Int,
        val pqRoots: Int,
    ) {
        suspend fun assertNothingMinted(a: Side) {
            val set = checkNotNull(a.record()).set
            assertEquals("the declaration stands", declared, set.declared)
            assertTrue("no new session of ours", ours.containsAll(set.sessions.filter { it.ours }.map { it.id }))
            assertEquals("nothing declared", declaredCount, a.counted.count { it == RatchetSessions.SetCounter.LOSS_DECLARED })
            assertEquals("nothing minted", pqRoots, a.pqRoots)
        }

        /** [env] went under the standing declaration: it carries the init its reset sealed, the same ephemeral. */
        fun assertUnderIt(
            message: String,
            env: EncEnvelope,
        ) {
            val standingEph = checkNotNull(envelope.r?.init) { "the standing reset carried no init" }.eph
            assertArrayEquals(message, standingEph, checkNotNull(env.r?.init) { "$message: no init" }.eph)
        }

        /** [env], sealed at [now] on [sentAt], carries [a]'s new flagged declaration under the moved prekey, and [b] adds it. */
        suspend fun assertDeclaredBy(
            a: Side,
            b: Side,
            env: EncEnvelope,
            sentAt: Long,
            now: Long,
        ) {
            val header = checkNotNull(env.r)
            val init = checkNotNull(header.init) { "no init" }
            assertNotNull("a v4 init", init.pq)
            assertEquals("under the moved prekey", moved.id, init.pkid)
            assertEquals("flagged", RatchetHeader.FLAG_RESET, header.flags and RatchetHeader.FLAG_RESET)
            val newDeclared = checkNotNull(checkNotNull(a.record()).set.declared)
            assertNotEquals("a new declaration", declared, newDeclared)
            assertEquals("declared once", declaredCount + 1, a.counted.count { it == RatchetSessions.SetCounter.LOSS_DECLARED })
            b.openAt(env, now, sentAt)
            assertNotNull("the peer added it", checkNotNull(b.record()).set.session(newDeclared))
        }
    }

    /**
     * [a]'s on-demand declaration at [T] plus an hour, standing; then the peer leaves her keep set and its signed prekey
     * moves on (id 2), so the declared session no longer names the peer's current prekeys.
     */
    private suspend fun standingThenMoved(a: Side): StandingMoved {
        val at = T + HOUR
        a.clock = at
        val reset = a.reset(at, RatchetSessions.ResetCause.ON_DEMAND, "decl") as ResetSeal.Sealed
        val set = checkNotNull(a.record()).set
        a.kept = false
        return StandingMoved(
            at = at,
            declared = checkNotNull(set.declared),
            envelope = reset.envelope,
            moved = RatchetEngine.PeerPrekey(id = 2, pub = a.peer.spk2.pub),
            ours = set.sessions.filter { it.ours }.mapTo(HashSet()) { it.id },
            declaredCount = a.counted.count { it == RatchetSessions.SetCounter.LOSS_DECLARED },
            pqRoots = a.pqRoots,
        )
    }

    /** A ✓✓'s seal toward the peer at [now]: a control frame that may carry an init, read against the keep set as it stands. */
    private suspend fun Side.tick(
        now: Long,
        prekey: RatchetEngine.PeerPrekey = prekey(),
    ): RatchetSessions.AnswerSeal {
        clock = now
        return sessions.sealCtl(
            false,
            peer.nodeId,
            peer.ik.pub,
            prekey,
            "tick".toByteArray(),
            RatchetSessions.SealAad(now) { AAD },
            now,
            EncEnvelope.VERSION_RATCHET,
        )
    }

    /** A first send of a DM at [now] toward [prekey], [userConsents] as `MeshManager.sendChat` passes it. */
    private suspend fun Side.userDm(
        text: String,
        now: Long,
        prekey: RatchetEngine.PeerPrekey,
        userConsents: Boolean,
    ): RatchetSessions.TaggedSeal? {
        clock = now
        return sessions.sealDmTagged(
            peer.nodeId,
            peer.ik.pub,
            prekey,
            text.toByteArray(),
            RatchetSessions.SealAad(now, "dm-$now") { AAD },
            now,
            userConsents = userConsents,
        )
    }

    /** [RatchetSessions.sealResetDm] toward the peer at [now] for [cause], flooded as frame [frameId]. */
    private suspend fun Side.reset(
        now: Long,
        cause: RatchetSessions.ResetCause,
        frameId: String,
    ): ResetSeal =
        sessions.sealResetDm(
            peer.nodeId,
            peer.ik.pub,
            prekey(),
            "ctl1".toByteArray(),
            RatchetSessions.SealAad(now, frameId) { AAD },
            now,
            cause,
        )

    /**
     * §1, revision 57: entry by durable evidence, the second half. B's §7 row holds a v4 root A started (B answered it on
     * FSR §7), and A isn't pinned here. A, no longer ready, resets classically: B enters at that signed frame, before §3, so
     * the classical init adds a session in the core and opens. On FSR §7 it met the kind rule and was refused.
     */
    @Test
    fun aClassicalInitFromAPeerWhoseV4RootWeAnsweredEntersByEvidence() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            val first = a.seal("hello")
            assertNotNull(first.r?.init?.pq)
            assertEquals("hello", text(b.open(first, via = b.classical)))
            assertEquals("hi", text(a.open(b.seal("hi"))))
            assertNull("b answered on FSR §7", b.record())
            val row = checkNotNull(b.store.session(a.nodeId))
            assertTrue("a v4 root a started", row.rootIsPq && !row.weAreInitiator)

            a.ready = false
            val classical = a.reset(T + TEN_MINUTES)
            assertNull(classical.r?.init?.pq)
            assertEquals("reset", text(b.open(classical, T + TEN_MINUTES)))
            val set = checkNotNull(b.record()) { "b never entered at a's classical init" }.set
            assertEquals("the v4 root migrated, the classical init added", 2, set.sessions.size)
        }

    /**
     * Revisions 57 and 58: an unsigned frame never enters, and from a peer §1 admits with no set rows it opens on FSR §7
     * only under the roots held. A pinned stranger's unsigned classical reset would replace B's root on FSR §7; it opens
     * nothing and moves nothing.
     */
    @Test
    fun anAdmittedPeersUnsignedInitOpensOnlyUnderTheRootsHeld() =
        runTest {
            val (a, b) = pair()
            b.locked = true
            b.kept = false
            assertEquals("hello", text(b.open(a.seal("hello"), via = b.classical)))
            assertEquals("hi", text(a.open(b.seal("hi"))))
            assertNull(b.record())
            val before = checkNotNull(b.store.session(a.nodeId))

            val reset = a.reset(T + TEN_MINUTES)
            assertEquals(OpenOutcome.Failed.NO_SESSION, b.peek(reset, T + TEN_MINUTES, signed = false))
            assertFalse(
                b.sessions.commitOpen(
                    b.nodeId,
                    a.nodeId,
                    a.ik.pub,
                    checkNotNull(reset.r),
                    nonceOf(reset),
                    reset.ct,
                    AAD,
                    T + TEN_MINUTES,
                    signed = false,
                ) {
                },
            )
            assertNull("an unsigned frame enters nothing", b.record())
            val after = checkNotNull(b.store.session(a.nodeId))
            assertEquals("no root replaced", RatchetCrypto.rootTag(before.root), RatchetCrypto.rootTag(after.root))
        }

    /**
     * Revision 60 and ruling 3: a signed frame whose entry fails opens only under the roots held. A re-served copy of the
     * init B already answered on FSR §7 is a duplicate on the migrated record: nothing enters, nothing is stepped, and the
     * §7 row is as it was.
     */
    @Test
    fun aSignedDuplicateFromAnAdmittedPeerEntersNothing() =
        runTest {
            val (a, b) = pair()
            b.locked = true
            b.kept = false
            val hello = a.seal("hello")
            assertEquals("hello", text(b.open(hello, via = b.classical)))
            val before = checkNotNull(b.store.session(a.nodeId))

            assertEquals(OpenOutcome.Failed.DUPLICATE, b.peek(hello, T + TEN_MINUTES))
            assertNull("a duplicate commits nothing", b.fail(hello, "hello-copy", T + TEN_MINUTES))
            assertNull("and enters nothing", b.record())
            val after = checkNotNull(b.store.session(a.nodeId))
            assertEquals(RatchetCrypto.rootTag(before.root), RatchetCrypto.rootTag(after.root))
        }

    /** Revision 58: for a classical pair (nothing pinned, no v4 root) FSR §7's unsigned path is as it was: a reset replaces. */
    @Test
    fun aClassicalPairsUnsignedPathIsUnchanged() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(a.seal("hello"))))
            assertEquals("hi", text(a.open(b.seal("hi"))))
            assertNull(b.record())
            val before = checkNotNull(b.store.session(a.nodeId))

            val reset = a.reset(T + TEN_MINUTES)
            assertTrue(b.peek(reset, T + TEN_MINUTES, signed = false) is OpenOutcome.Opened)
            assertTrue(
                b.sessions.commitOpen(
                    b.nodeId,
                    a.nodeId,
                    a.ik.pub,
                    checkNotNull(reset.r),
                    nonceOf(reset),
                    reset.ct,
                    AAD,
                    T + TEN_MINUTES,
                    signed = false,
                ) {
                },
            )
            assertNull(b.record())
            val after = checkNotNull(b.store.session(a.nodeId))
            assertNotEquals("the reset replaced the root", RatchetCrypto.rootTag(before.root), RatchetCrypto.rootTag(after.root))
        }

    /**
     * §1, revision 57, with §3's lock: a locked peer's signed classical reset enters it at that frame, and the core steps the
     * refusal there — the lock's declaration owed, the refusal keyed by the init's root id.
     */
    @Test
    fun aLockedPeersClassicalInitEntersWithTheRefusalStepped() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(a.seal("hello"), via = b.classical)))
            assertEquals("hi", text(a.open(b.seal("hi"))))
            // b pins a and keeps it only now: its row stays FSR §7's.
            b.locked = true
            assertNull(b.record())

            val reset = a.reset(T + TEN_MINUTES)
            assertEquals(OpenOutcome.Failed.DOWNGRADE_REFUSED, b.peek(reset, T + TEN_MINUTES))
            assertNull("a peek enters nothing", b.record())
            val effects = checkNotNull(b.fail(reset, "r1", T + TEN_MINUTES)) { "the refusal entered nothing" }
            assertTrue(effects.contains(SessionEffect.DeclareLoss(LossCause.LOCK)))
            val set = checkNotNull(b.record()).set
            assertEquals(LossCause.LOCK, set.owedDeclaration)
            assertEquals("the refusal is recorded by the init's root id", 1, set.lockRefusedIds.size)
        }

    /**
     * The session-set contract's revisions 189 and 190: a lock refusal at entry from a peer kept only through a roster, with
     * the group-only budget already empty, is recorded all the same — the lock's declaration owed with its 6 h floor stamp,
     * the refusal on file — and draws no token: the step never reads the budget.
     */
    @Test
    fun aLockRefusalAtEntryIsRecordedWhateverTheBudget() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(a.seal("hello"), via = b.classical)))
            assertEquals("hi", text(a.open(b.seal("hi"))))
            // b pins a and keeps it only through a roster now: its row stays FSR §7's.
            b.locked = true
            b.groupOnly = true
            assertTrue(b.groupOnlyBudget.take(T))

            val reset = a.reset(T + TEN_MINUTES)
            val effects = checkNotNull(b.fail(reset, "r1", T + TEN_MINUTES)) { "the refusal entered nothing" }
            assertTrue(effects.contains(SessionEffect.DeclareLoss(LossCause.LOCK)))
            val set = checkNotNull(b.record()) { "the entry didn't commit" }.set
            assertEquals(LossCause.LOCK, set.owedDeclaration)
            assertEquals("the 6 h floor stamped at the step", T + TEN_MINUTES, set.lossDeclaredAt)
            assertEquals("the refusal recorded", 1, set.lockRefusedIds.size)
        }

    /**
     * Revision 189: a group-only peer's lock refusal while this phone isn't ready toward it leaves the budget untouched; the
     * token is drawn only at the mint, once the unit that minted committed.
     */
    @Test
    fun aGroupOnlyLockRefusalWhileNotReadyDrawsNoToken() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(a.seal("hello"), via = b.classical)))
            assertEquals("hi", text(a.open(b.seal("hi"))))
            b.locked = true
            b.groupOnly = true

            val reset = a.reset(T + TEN_MINUTES)
            checkNotNull(b.fail(reset, "r1", T + TEN_MINUTES)) { "the refusal entered nothing" }
            assertEquals(LossCause.LOCK, checkNotNull(b.record()).set.owedDeclaration)
            assertTrue("no token drawn at the step", b.groupOnlyBudget.available(T + TEN_MINUTES))
            assertTrue("nothing due while not ready", b.sessions.declarationsDue().isEmpty())

            b.ready = true
            b.pqOn = true
            b.clock = T + TWENTY_MINUTES
            assertEquals("due once ready", listOf(a.nodeId), b.sessions.declarationsDue())
            assertTrue("minted", b.mintOwed(T + TWENTY_MINUTES) is ResetSeal.Sealed)
            val set = checkNotNull(b.record()).set
            assertNull("the debt is minted", set.owedDeclaration)
            assertNotNull("and stands", set.declared)
            assertFalse("the mint took the token", b.groupOnlyBudget.available(T + TWENTY_MINUTES))
        }

    /**
     * Revisions 189 and 190: with the group-only budget empty, a lock's debt toward a group-only peer mints nothing — the
     * ctl-1 mint declines as `BUDGET_SPENT` and the 60 s pass doesn't walk it — but no DM waits on it: the DM goes out
     * unflagged, as it would with no debt, and the debt stays owed. Once a token is free, the next seal carries the
     * declaration.
     */
    @Test
    fun aDmToAGroupOnlyPeerWithTheBudgetSpentGoesUnflaggedAndTheDeclarationFollows() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(a.seal("hello"), via = b.classical)))
            assertEquals("hi", text(a.open(b.seal("hi"))))
            b.locked = true
            b.groupOnly = true
            checkNotNull(b.fail(a.reset(T + TEN_MINUTES), "r1", T + TEN_MINUTES))
            assertEquals(LossCause.LOCK, checkNotNull(b.record()).set.owedDeclaration)
            b.ready = true
            b.pqOn = true
            assertTrue(b.groupOnlyBudget.take(T + TEN_MINUTES))

            b.clock = T + TWENTY_MINUTES
            assertTrue("not walked while the budget is empty", b.sessions.declarationsDue().isEmpty())
            val declined = b.mintOwed(T + TWENTY_MINUTES) as ResetSeal.Declined
            assertEquals(RatchetSessions.DeclineKind.BUDGET_SPENT, declined.kind)
            val dm = b.seal("still goes", T + TWENTY_MINUTES)
            assertEquals("unflagged", 0, checkNotNull(dm.r).flags and RatchetHeader.FLAG_RESET)
            val waiting = checkNotNull(b.record()).set
            assertEquals("the debt stays owed", LossCause.LOCK, waiting.owedDeclaration)
            assertNull("nothing declared", waiting.declared)

            val freed = T + TEN_MINUTES + HOUR
            b.clock = freed
            assertEquals("walked again once a token is free", listOf(a.nodeId), b.sessions.declarationsDue())
            val next = b.seal("and now the declaration", freed)
            assertEquals(
                "the next seal carries the declaration",
                RatchetHeader.FLAG_RESET,
                checkNotNull(next.r).flags and RatchetHeader.FLAG_RESET,
            )
            val declared = checkNotNull(b.record()).set
            assertNull(declared.owedDeclaration)
            assertNotNull(declared.declared)
            assertFalse("the token is taken", b.groupOnlyBudget.available(freed))
        }

    /**
     * The group-only budget's last token, raced (the review of revision 189's build): two units, each sealing toward a
     * group-only peer that owes the lock's declaration, with one token left. The first unit is parked just after it
     * commits, outside the mutex; the second runs in between. The token is reserved inside the first unit's mint, so the
     * second sees none left: one declaration goes, the other stays owed. The second peer is the first's record stored under
     * another id, as a second group-only peer's would be.
     */
    @Test
    fun twoUnitsRacingTheLastGroupOnlyTokenMintOnce() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(a.seal("hello"), via = b.classical)))
            assertEquals("hi", text(a.open(b.seal("hi"))))
            b.locked = true
            b.groupOnly = true
            checkNotNull(b.fail(a.reset(T + TEN_MINUTES), "r1", T + TEN_MINUTES))
            val owed = checkNotNull(b.record())
            assertEquals(LossCause.LOCK, owed.set.owedDeclaration)
            b.store.storeSet(OTHER_PEER, owed)
            b.ready = true
            b.pqOn = true
            b.clock = T + TWENTY_MINUTES

            val parked = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            b.afterCommit = {
                if (!parked.isCompleted && b.record()?.set?.owedDeclaration == null) {
                    parked.complete(Unit)
                    release.await()
                }
            }
            val first = async { b.seal("toward a", T + TWENTY_MINUTES) }
            parked.await()
            b.afterCommit = {}
            val second =
                checkNotNull(
                    b.sessions.sealDm(OTHER_PEER, a.ik.pub, b.prekey(), "toward the other".toByteArray(), AAD, T + TWENTY_MINUTES),
                )
            release.complete(Unit)
            val sealed = first.await()

            val flags = listOf(sealed, second).map { checkNotNull(it.r).flags and RatchetHeader.FLAG_RESET }
            assertEquals("one declaration, for the one token", listOf(RatchetHeader.FLAG_RESET, 0), flags)
            assertEquals("the other debt stays owed", LossCause.LOCK, checkNotNull(b.store.loadSet(OTHER_PEER)).set.owedDeclaration)
            assertFalse("the token is taken", b.groupOnlyBudget.available(T + TWENTY_MINUTES))
            assertTrue("one token, no more", b.groupOnlyBudget.available(T + TWENTY_MINUTES + HOUR))
        }

    /**
     * The review of revision 189's build: a token is drawn only by a seal that mints the lock's debt itself, under a free
     * token. A standing state loss's mint is flagged by the standing, whatever the budget holds, so one that also covers a
     * lock's debt, with the budget empty, spends nothing: the window frees on time.
     */
    @Test
    fun aStandingMintCoveringALockDebtWithTheBudgetEmptySpendsNothing() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(a.seal("hello"), via = b.classical)))
            assertEquals("hi", text(a.open(b.seal("hi"))))
            b.locked = true
            b.groupOnly = true
            checkNotNull(b.fail(a.reset(T + TEN_MINUTES), "r1", T + TEN_MINUTES))
            val owed = checkNotNull(b.record())
            assertEquals(LossCause.LOCK, owed.set.owedDeclaration)
            b.store.storeSet(a.nodeId, SessionSetRecord(owed.set.copy(stateLost = true), owed.keys, owed.enteredAt, owed.resealGeneration))
            assertTrue("a state loss's standing", checkNotNull(b.record()).set.owesStateLoss)
            assertTrue(b.groupOnlyBudget.take(T + TEN_MINUTES))
            b.ready = true
            b.pqOn = true

            val dm = b.seal("after the loss", T + TWENTY_MINUTES)
            assertEquals("the standing's mint is flagged", RatchetHeader.FLAG_RESET, checkNotNull(dm.r).flags and RatchetHeader.FLAG_RESET)
            assertNull("and covers the lock's debt", checkNotNull(b.record()).set.owedDeclaration)
            assertTrue("it spent nothing: the window frees on time", b.groupOnlyBudget.available(T + TEN_MINUTES + HOUR))
        }

    /**
     * The session-set contract's revision 192: every owed declaration, of any cause, is walked oldest first by its floor
     * stamp, then by peer id, and a debt with no stamp (a state loss not yet stamped) first. Five peers' records, stored
     * by hand from one entry: an unstamped state loss, a heuristic and a retry debt sharing a stamp, and two lock debts,
     * their ids in another order than their stamps.
     */
    @Test
    fun owedDeclarationsAreWalkedOldestFirstWhateverTheirCause() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(a.seal("hello"), via = b.classical)))
            assertEquals("hi", text(a.open(b.seal("hi"))))
            b.locked = true
            checkNotNull(b.fail(a.reset(T + TEN_MINUTES), "r1", T + TEN_MINUTES))
            val base = checkNotNull(b.record())

            fun owing(set: PeerSessions) = SessionSetRecord(set, base.keys, base.enteredAt, base.resealGeneration)
            b.store.storeSet(a.nodeId, owing(SessionSet.dropLockDebt(base.set)))
            val owes =
                mapOf(
                    "p1" to base.set.copy(owedDeclaration = LossCause.LOCK, lossDeclaredAt = T + THIRTY_MINUTES),
                    "p2" to base.set.copy(owedDeclaration = LossCause.UNDECRYPTABLE, lossDeclaredAt = T + TEN_MINUTES),
                    "p3" to base.set.copy(owedDeclaration = null, lossDeclaredAt = null, stateLost = true),
                    "p4" to base.set.copy(owedDeclaration = LossCause.RETRY, lossDeclaredAt = T + TEN_MINUTES),
                    "p0" to base.set.copy(owedDeclaration = LossCause.LOCK, lossDeclaredAt = T + TWENTY_MINUTES),
                )
            owes.forEach { (peerId, set) -> b.store.storeSet(peerId, owing(set)) }
            assertTrue("an unstamped state loss", checkNotNull(b.store.loadSet("p3")).set.owesStateLoss)
            b.ready = true
            b.pqOn = true
            b.clock = T + FORTY_MINUTES

            assertEquals(listOf("p3", "p2", "p4", "p0", "p1"), b.sessions.declarationsDue())
        }

    /**
     * Revision 190: a lock's owed declaration toward a peer that has left the keep set is dropped by the 60 s pass; its 6 h
     * floor stamp stays.
     */
    @Test
    fun aLockDebtIsDroppedWhenThePeerLeavesTheKeepSet() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(a.seal("hello"), via = b.classical)))
            assertEquals("hi", text(a.open(b.seal("hi"))))
            b.locked = true
            checkNotNull(b.fail(a.reset(T + TEN_MINUTES), "r1", T + TEN_MINUTES))
            assertTrue("kept: nothing dropped", b.sessions.dropLockDebtsOutsideKeepSet().isEmpty())

            b.kept = false
            assertEquals(listOf(a.nodeId), b.sessions.dropLockDebtsOutsideKeepSet())
            val set = checkNotNull(b.record()).set
            assertNull("the debt is dropped", set.owedDeclaration)
            assertEquals("the floor stamp stays", T + TEN_MINUTES, set.lossDeclaredAt)
        }

    /**
     * The security review's invariant behind a race by id alone (the session-set contract's revision 187): no FSR §7 row
     * outside the set ever holds our own v4 root, because our v4 seal always enters the peer into the set first. Toward a
     * peer we are ready toward (so post-quantum is on), a DM and a reset each leave the peer in the set and the §7 row
     * without a v4 root of ours, from no row and from a confirmed classical pair.
     */
    @Test
    fun ourV4SealAlwaysEntersTheSet() =
        runTest {
            suspend fun assertNoOwnV4RootOutsideTheSet(side: Side) {
                val row = side.store.session(side.peer.nodeId)
                assertFalse("a §7 row holds our own v4 root", row != null && row.rootIsPq && row.weAreInitiator)
            }
            val (_, b) = pair()
            b.ready = true
            b.pqOn = true
            val first = b.seal("first contact")
            assertNotNull("a v4 init", checkNotNull(first.r).init?.pq)
            assertNotNull("in the set", b.record())
            assertNoOwnV4RootOutsideTheSet(b)

            val (c, d) = pair()
            assertEquals("hello", text(d.open(c.seal("hello"), via = d.classical)))
            assertEquals("hi", text(c.open(d.seal("hi"), via = c.classical)))
            d.ready = true
            d.pqOn = true
            val reset = d.reset(T + TEN_MINUTES)
            assertNotNull("a v4 init", checkNotNull(reset.r).init?.pq)
            assertNotNull("in the set", d.record())
            assertNoOwnV4RootOutsideTheSet(d)
        }

    // --- the local notice's signal: our own declarations ([RatchetSessions.declaredLosses]) ---

    /** Every [RatchetSessions.declaredLosses] [side]'s current facade emits from now on: subscribed before the act. */
    private fun TestScope.declaredBy(side: Side): MutableList<RatchetSessions.DeclaredLoss> {
        val seen = java.util.Collections.synchronizedList(mutableListOf<RatchetSessions.DeclaredLoss>())
        backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { side.sessions.declaredLosses.collect { seen += it } }
        return seen
    }

    /** [seen]'s one declaration: toward [side]'s peer, the declared session [side]'s record now names, at [at]. */
    private suspend fun assertOneDeclared(
        seen: List<RatchetSessions.DeclaredLoss>,
        side: Side,
        cause: RatchetSessions.DeclaredCause,
        at: Long,
    ) {
        val loss = seen.toList().single()
        assertEquals(cause, loss.cause)
        assertEquals(side.peer.nodeId, loss.peerId)
        assertEquals("the declared session", checkNotNull(side.record()).set.declared, loss.sessionId)
        assertEquals("the seal's own clock", at, loss.at)
    }

    /**
     * The user's on-demand reset mints a declaration: one event, [RatchetSessions.DeclaredCause.REQUESTED]. A second press
     * under a minute later folds into that standing (revision 175 as amended): it mints nothing, so nothing more is emitted.
     * Neither side's plain first contact emits anything.
     */
    @Test
    fun anOnDemandResetEmitsOneRequestedDeclarationAndItsFoldNone() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            val byA = declaredBy(a)
            val byB = declaredBy(b)
            b.open(a.seal("hello"))
            assertEquals("hi", text(a.open(b.seal("hi", T + 1), T + 1)))
            assertTrue("a first contact declares nothing: ${byA.toList()} ${byB.toList()}", byA.isEmpty() && byB.isEmpty())

            assertTrue(b.declare(T + 3, RatchetSessions.ResetCause.ON_DEMAND) is ResetSeal.Sealed)
            assertOneDeclared(byB, b, RatchetSessions.DeclaredCause.REQUESTED, T + 3)
            assertTrue(
                "the fold: one frame under the standing",
                b.declare(T + 3 + 10_000, RatchetSessions.ResetCause.ON_DEMAND) is ResetSeal.Sealed,
            )
            assertEquals("the fold minted nothing", 1, byB.size)
            assertTrue(byA.isEmpty())
        }

    /**
     * FSR §7's heuristic reset toward a peer §1 admits enters it at the seal and mints there (revision 57); the entered
     * record owes nothing, so the reset's own cause names it: [RatchetSessions.DeclaredCause.UNDECRYPTABLE], never
     * REQUESTED.
     */
    @Test
    fun anUnreadableResetThatEntersAtTheSealEmitsUndecryptable() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            a.ready = true
            a.pqOn = true
            assertNull("the setup: not in the set yet", a.record())
            val byA = declaredBy(a)
            assertNotNull(
                "a v4 init",
                a
                    .reset(T + TEN_MINUTES)
                    .r
                    ?.init
                    ?.pq,
            )
            assertNotNull("entered at the seal", a.record())
            assertOneDeclared(byA, a, RatchetSessions.DeclaredCause.UNDECRYPTABLE, T + TEN_MINUTES)
        }

    /** §3's lock owes a declaration (revision 26); its mint once ready emits [RatchetSessions.DeclaredCause.LOCK], once. */
    @Test
    fun theLocksOwedDeclarationEmitsLockWhenMinted() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            a.ready = true
            b.open(a.reset(T + TEN_MINUTES), T + TEN_MINUTES)
            a.ready = false
            b.locked = true
            checkNotNull(b.fail(a.reset(T + SEVEN_HOURS), "f1", T + SEVEN_HOURS))
            assertEquals("the setup", LossCause.LOCK, checkNotNull(b.record()).set.owedDeclaration)
            val byB = declaredBy(b)
            b.ready = true
            assertTrue(b.declare(T + SEVEN_HOURS + 1, RatchetSessions.ResetCause.OWED_DECLARATION) is ResetSeal.Sealed)
            assertOneDeclared(byB, b, RatchetSessions.DeclaredCause.LOCK, T + SEVEN_HOURS + 1)
        }

    /** A lost database key's owed state loss (revision 183), minted once the peer is kept: [RatchetSessions.DeclaredCause.STATE_LOSS]. */
    @Test
    fun aLostKeysStateLossEmitsStateLossWhenMinted() =
        runTest {
            val lost = lostKeyAfterAnsweringADeclaration()
            val bob = lost.bob
            val byBob = declaredBy(bob)
            val at = lost.lostAt + MINUTE
            bob.deliver(lost.declaration, "declaration", at)
            assertTrue("the setup: owed", checkNotNull(bob.record()).set.owesStateLoss)
            assertTrue("owed, not minted yet", byBob.isEmpty())
            assertTrue(bob.declare(at + MINUTE, RatchetSessions.ResetCause.OWED_DECLARATION) is ResetSeal.Sealed)
            assertOneDeclared(byBob, bob, RatchetSessions.DeclaredCause.STATE_LOSS, at + MINUTE)
        }

    /**
     * §6's 48 h retry made owed by a DM's own seal Tick (no 60 s pass between) and minted by that DM: the cause comes from the
     * seal's own [SessionEffect.DeclareLoss], [RatchetSessions.DeclaredCause.RETRY].
     */
    @Test
    fun aRetryOwedAtADmsOwnTickEmitsRetry() =
        runTest {
            val (a, _) = converged()
            val at = T + HOUR
            a.clock = at
            assertTrue(a.reset(at, RatchetSessions.ResetCause.ON_DEMAND, "decl") is ResetSeal.Sealed)
            val byA = declaredBy(a)
            val late = at + 49 * HOUR
            assertTrue("flagged", checkNotNull(a.seal("late", late).r).flags and RatchetHeader.FLAG_RESET != 0)
            assertOneDeclared(byA, a, RatchetSessions.DeclaredCause.RETRY, late)
        }

    /**
     * Revision 175 as amended: our classical §7 reset, migrated as the declared session, is replaced by the v4 upgrade at
     * the first seal that can carry an init once we're ready toward a kept peer. A flagged start nothing owed:
     * [RatchetSessions.DeclaredCause.UPGRADE].
     */
    @Test
    fun theUpgradeReplacingAClassicalDeclarationEmitsUpgrade() =
        runTest {
            val (a, b) = pair()
            classicalPairWithATail(a, b)
            assertNull(
                "a classical reset",
                b
                    .reset(T + TEN_MINUTES)
                    .r
                    ?.init
                    ?.pq,
            )
            b.pqOn = true
            b.locked = true
            b.ready = true
            val byB = declaredBy(b)
            val upgrade = b.seal("upgrade", T + TWENTY_MINUTES)
            assertNotNull("a v4 init", upgrade.r?.init?.pq)
            assertEquals(RatchetHeader.FLAG_RESET, checkNotNull(upgrade.r).flags and RatchetHeader.FLAG_RESET)
            assertOneDeclared(byB, b, RatchetSessions.DeclaredCause.UPGRADE, T + TWENTY_MINUTES)
        }

    /** A declaration whose unit's transaction rolls back was never minted: nothing is emitted, and the retry then emits one. */
    @Test
    fun aDeclarationWhoseTransactionRollsBackEmitsNothing() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            b.ready = true
            b.open(a.seal("hello"))
            val byB = declaredBy(b)
            b.failCommit = true
            val failed = runCatching { b.declare(T + 3, RatchetSessions.ResetCause.ON_DEMAND) }
            assertTrue("the setup: the commit threw", failed.exceptionOrNull() is IllegalStateException)
            assertNull("rolled back: nothing declared", checkNotNull(b.record()).set.declared)
            assertTrue("nothing emitted: ${byB.toList()}", byB.isEmpty())

            b.failCommit = false
            assertTrue(b.declare(T + 4, RatchetSessions.ResetCause.ON_DEMAND) is ResetSeal.Sealed)
            assertOneDeclared(byB, b, RatchetSessions.DeclaredCause.REQUESTED, T + 4)
        }

    private companion object {
        const val T = 1_700_000_000_000L

        /** A second group-only peer's id, for a record stored under it. */
        const val OTHER_PEER = "cccccccc"
        const val TEN_MINUTES = 10 * 60_000L
        const val TWENTY_MINUTES = 2 * TEN_MINUTES
        const val THIRTY_MINUTES = 3 * TEN_MINUTES
        const val FORTY_MINUTES = 4 * TEN_MINUTES
        const val SEVEN_HOURS = 7 * 60 * 60_000L
        const val FORTY_NINE_HOURS = 49 * 60 * 60_000L

        /** [RatchetSessions.setEffects]' buffer: what a stuck collector leaves room for before a drop. */
        const val BUFFERED = 64
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val ANSWERED_TTL = IdentityKeyStore.ANSWERED_TTL_MS

        /** The most runs [crossingDeclarationsInOneMillisecondConvergeInBothOrders] takes to see both declared-id orders. */
        const val TIE_RUNS_MAX = 64
        val AAD = "id|sender|1700000000000|thread".toByteArray()
    }
}

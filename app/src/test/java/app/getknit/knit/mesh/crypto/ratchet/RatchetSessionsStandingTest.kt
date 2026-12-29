package app.getknit.knit.mesh.crypto.ratchet

import androidx.room3.Room
import androidx.room3.withWriteTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.KnitDatabase
import app.getknit.knit.data.ratchet.RatchetRepository
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine.OpenOutcome
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions.ResetCause
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions.ResetSeal
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions.SetCounter
import app.getknit.knit.mesh.crypto.ratchet.set.Kind
import app.getknit.knit.mesh.crypto.ratchet.set.LossCause
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEffect
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.RatchetHeader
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
 * While this phone's declaration stands, it starts no init but one that replaces it (the session-set contract §5 and §6,
 * revision 175 as amended). A prekey move mints nothing; the declared session stays the only candidate. Only the 48 h retry,
 * the heuristic's declaration after the 6 h floor, the user's on-demand reset from a minute after the mint, and the upgrade
 * of a classical declaration toward a peer in the keep set replace it. Within that minute the user's reset folds into the
 * standing declaration, one ctl-1 frame under it, and while a declaration is owed it folds into the debt. A stored
 * standing whose declared session isn't held, which only a build before 175 can leave, declares again at once.
 *
 * Two real session services over Room's SQL, as `ResendConsentTest`, with prekeys that rotate: each side holds its signed
 * and KEM prekeys by id (a KEM prekey can be dropped, as past its kept window), and pins the peer's when told to, which is
 * what each seal reads in the lock. Frames travel only when a case hands them over, so a case orders, delays and loses them.
 */
@RunWith(AndroidJUnit4::class)
@Suppress("LargeClass") // the standing's cases over one two-phone rig ([Side]); splitting would copy the rig
class RatchetSessionsStandingTest {
    private val sides = mutableListOf<Side>()
    private val databases = mutableListOf<KnitDatabase>()

    /** One sealed frame: its id, envelope and stamp, as a carrier holds it. */
    private class Frame(
        val id: String,
        val env: EncEnvelope,
        val sentAt: Long,
    )

    private inner class Side(
        val nodeId: String,
    ) {
        val ik = RatchetCrypto.generateKeyPair()
        private val spks = hashMapOf(1 to RatchetCrypto.generateKeyPair())
        private val kemSeeds = hashMapOf(1 to PqCrypto.mlKemNewSeed())
        private val kemPublics = hashMapOf(1 to PqCrypto.mlKemPublicKey(checkNotNull(kemSeeds[1])))

        /** This phone's current signed and KEM prekey ids. */
        var spkId = 1
            private set
        var kemId = 1
            private set

        /** The peer's prekeys as this phone pinned them: what every seal reads under the lock. */
        var pinnedSpk = 1
        var pinnedKem = 1

        /** Whether the peer's row names a whole signed prekey under the lock; false, the caller's copy stands. */
        var pinReadable = true

        /** Post-quantum on, and ready toward the peer (its KEM prekey pinned and verified). */
        var pqOn = true
        var ready = true
        var kept = true
        var clock = T
        val counted = mutableListOf<SetCounter>()
        var pqRoots = 0
        val logs = mutableListOf<String>()
        lateinit var peer: Side

        private var db = newDatabase()
        var store = RatchetRepository(db.ratchetDao(), clock = { clock })
            private set
        var sessions = facade()
            private set

        /** The plaintexts this phone opened from the peer, in order. */
        val read = mutableListOf<String>()

        private fun newDatabase(): KnitDatabase =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), KnitDatabase::class.java)
                .allowMainThreadQueries()
                .build()
                .also { databases += it }

        private fun facade(): RatchetSessions {
            val transactor =
                object : SessionTransactor {
                    override suspend fun <T> transact(block: suspend () -> T): T = db.withWriteTransaction { block() }
                }
            return RatchetSessions(
                store = store,
                transact = transactor,
                log = { logs += it },
                dhIdentityPriv = { ik.priv },
                spkPrivFor = { spks[it]?.priv },
                kemSeedFor = { kemSeeds[it]?.copyOf() },
                pqPeer = { _ ->
                    if (ready) {
                        RatchetSessions.PqPeer(locked = true, kem = RatchetEngine.PeerKemPrekey(pinnedKem, peer.kemPublic(pinnedKem)))
                    } else {
                        RatchetSessions.PqPeer.CLASSICAL
                    }
                },
                onPqRoot = { pqRoots++ },
                pqKept = { kept },
                peerSpkId = { pinnedSpk },
                pinnedPrekey = { if (pinReadable) prekey() else null },
                pqOn = { pqOn },
                exportsSet = { it },
                onSetCounted = { counted += it },
                stampClock = { clock },
            )
        }

        fun spkPub(id: Int): ByteArray = checkNotNull(spks[id]).pub

        fun kemPublic(id: Int): ByteArray = checkNotNull(kemPublics[id])

        /** A rotation: this phone's next signed and KEM prekeys, the old ones kept. */
        fun rotate() {
            spks[++spkId] = RatchetCrypto.generateKeyPair()
            val seed = PqCrypto.mlKemNewSeed()
            kemSeeds[++kemId] = seed
            kemPublics[kemId] = PqCrypto.mlKemPublicKey(seed)
        }

        /** KEM prekey [id] dropped, as past the kept window or by a wipe of `IdentityKeyStore`'s KEM half. */
        fun dropKem(id: Int) {
            kemSeeds.remove(id)
        }

        /** This phone pins the peer's prekeys as they are now (its profile and `pqkeys`). */
        fun pin() {
            pinnedSpk = peer.spkId
            pinnedKem = peer.kemId
        }

        /** Every ratchet and set row gone with the database; the identity and the prekeys kept (a restore). */
        fun loseDatabase() {
            db = newDatabase()
            store = RatchetRepository(db.ratchetDao(), clock = { clock })
            sessions = facade()
        }

        fun prekey() = RatchetEngine.PeerPrekey(id = pinnedSpk, pub = peer.spkPub(pinnedSpk))

        suspend fun record() = store.loadSet(peer.nodeId)

        suspend fun declared(): SessionId? = record()?.set?.declared

        fun declarations(): Int = counted.count { it == SetCounter.LOSS_DECLARED }

        /** A first send of DM [text] at [now], as `MeshManager.sendChat` seals it; null when the set waits. */
        suspend fun send(
            text: String,
            now: Long,
            id: String = "dm-$nodeId-$text",
        ): Frame? {
            clock = now
            val sealed =
                sessions.sealDmTagged(peer.nodeId, peer.ik.pub, prekey(), text.toByteArray(), RatchetSessions.SealAad(now, id) { AAD }, now)
            return sealed?.let { Frame(id, it.envelope, it.sentAt) }
        }

        /** A first send of DM [text] at [now] whose caller read the peer's signed prekey as [stale], before the lock. */
        suspend fun sendReading(
            text: String,
            now: Long,
            stale: RatchetEngine.PeerPrekey,
        ): Frame? {
            clock = now
            val id = "dm-$nodeId-$text"
            val sealed =
                sessions.sealDmTagged(peer.nodeId, peer.ik.pub, stale, text.toByteArray(), RatchetSessions.SealAad(now, id) { AAD }, now)
            return sealed?.let { Frame(id, it.envelope, it.sentAt) }
        }

        /** A re-send of DM [text] (its id kept) at [now], with a declaration frame of its own handed in (revision 168). */
        suspend fun resend(
            text: String,
            now: Long,
            flooded: MutableList<Frame>,
            id: String = "dm-$nodeId-$text",
        ): Frame? {
            clock = now
            val declarationId = "x-$nodeId-$now"
            val sealed =
                sessions.sealDmTagged(
                    peer.nodeId,
                    peer.ik.pub,
                    prekey(),
                    text.toByteArray(),
                    RatchetSessions.SealAad(now, id) { AAD },
                    now,
                    declareFirst =
                        RatchetSessions.DeclarationFrame(RatchetSessions.SealAad(now, declarationId) { AAD }, CTL1) { env, at ->
                            flooded += Frame(declarationId, env, at)
                        },
                )
            return sealed?.let { Frame(id, it.envelope, it.sentAt) }
        }

        /** A reset of [cause] in frame [id], as `InboundPipeline.sendSessionResetTyped` seals it. */
        suspend fun reset(
            now: Long,
            cause: ResetCause,
            id: String,
        ): ResetSeal {
            clock = now
            return sessions.sealResetDm(peer.nodeId, peer.ik.pub, prekey(), CTL1, RatchetSessions.SealAad(now, id) { AAD }, now, cause)
        }

        /** [reset] that must seal: its frame. */
        suspend fun declare(
            now: Long,
            cause: ResetCause,
            id: String,
        ): Frame {
            val sealed = reset(now, cause, id)
            assertTrue("$nodeId's $cause declaration sealed: $sealed", sealed is ResetSeal.Sealed)
            return Frame(id, (sealed as ResetSeal.Sealed).envelope, sealed.sentAt)
        }

        /**
         * The peer's [frame] at [now], as `InboundPipeline` opens a signed v2 chat: the peek, then the commit under the lock; a
         * failure goes to the member path (`commitSetFailure`), which counts the heuristic. The plaintext, or null.
         */
        suspend fun open(
            frame: Frame,
            now: Long,
        ): String? {
            clock = now
            val r = checkNotNull(frame.env.r)
            val nonce = frame.env.nonce.takeIf { frame.env.v == EncEnvelope.VERSION_RATCHET }
            val peek = sessions.peekOpen(nodeId, peer.nodeId, peer.ik.pub, r, nonce, frame.env.ct, AAD, now, frame.sentAt)
            if (peek is OpenOutcome.Opened) {
                assertTrue(sessions.commitOpen(nodeId, peer.nodeId, peer.ik.pub, r, nonce, frame.env.ct, AAD, now, frame.sentAt) {})
                return String(peek.plaintext).also { read += it }
            }
            if (sessions.isInSet(peer.nodeId)) {
                sessions.commitSetFailure(nodeId, peer.nodeId, peer.ik.pub, r, nonce, frame.env.ct, AAD, now, frame.sentAt, frame.id, true)
            }
            return null
        }
    }

    @After
    fun tearDown() = databases.forEach { it.close() }

    private fun pair(): Pair<Side, Side> {
        val a = Side("aaaaaaaa")
        val b = Side("bbbbbbbb")
        a.peer = b
        b.peer = a
        sides += a
        sides += b
        return a to b
    }

    /** Both in the set on [a]'s first session, confirmed: [a] writes at [T], [b] answers. */
    private suspend fun converged(): Pair<Side, Side> {
        val (a, b) = pair()
        assertEquals("hello", b.open(checkNotNull(a.send("hello", T)), T))
        assertEquals("back", a.open(checkNotNull(b.send("back", T + 1)), T + 1))
        return a to b
    }

    /**
     * Each side writes the other twice, alternating from [first] at [now], every frame opened on arrival; then both send
     * under one session.
     */
    private suspend fun talk(
        first: Side,
        now: Long,
        tag: String,
    ) {
        var from = first
        repeat(4) { i ->
            val at = now + i * MINUTE
            val frame = checkNotNull(from.send("$tag$i", at)) { "${from.nodeId} sealed nothing" }
            assertEquals("${from.peer.nodeId} opens $tag$i", "$tag$i", from.peer.open(frame, at))
            from = from.peer
        }
        assertEquals(
            "one send session",
            first.sessions.rootTagFor(first.peer.nodeId),
            first.peer.sessions.rootTagFor(first.nodeId),
        )
    }

    /**
     * iOS's seed 7: [a] declares, [b]'s prekeys move and [a] pins them, [a] writes, and [b] declares across. Under revision
     * 175 [a]'s DM goes under her standing declaration, flagged with its init, and nothing is minted, so the shape
     * converges whichever of the two declared ids is smaller and whether the DM's frame arrives late or never. Each order
     * is forced by drawing fresh keys until the ids fall that way ([ID_RUNS_MAX] draws at most, as
     * `RatchetSessionsSetTest`'s crossing tie).
     */
    private fun prekeyMoveDuringAStanding(
        declarationSortsFirst: Boolean,
        dmLate: Boolean,
    ) = runTest {
        repeat(ID_RUNS_MAX) { _ ->
            val (a, b) = converged()
            val at = T + HOUR
            val d1 = a.declare(at, ResetCause.ON_DEMAND, "d1")
            val declared = checkNotNull(a.declared())
            b.rotate()
            a.pin()

            val dm = checkNotNull(a.send("m2", at + MINUTE)) { "the DM waited" }
            assertEquals("the declaration still stands", declared, a.declared())
            assertEquals("nothing more declared", 1, a.declarations())
            val header = checkNotNull(dm.env.r)
            assertArrayEquals("the DM rides the standing declaration", checkNotNull(d1.env.r?.init).eph, checkNotNull(header.init).eph)
            assertEquals("flagged while it stands", RatchetHeader.FLAG_RESET, header.flags and RatchetHeader.FLAG_RESET)

            val e1 = b.declare(at + 2 * MINUTE, ResetCause.ON_DEMAND, "e1")
            val crossing = checkNotNull(b.declared())
            if ((declared < crossing) != declarationSortsFirst) return@repeat

            assertEquals("ctl1", b.open(d1, at + 3 * MINUTE))
            assertEquals("ctl1", a.open(e1, at + 3 * MINUTE))
            talk(b, at + 4 * MINUTE, "t")
            if (dmLate) {
                assertEquals("m2", b.open(dm, at + HOUR))
                talk(a, at + HOUR + MINUTE, "u")
            }
            assertEquals("one declaration from the standing", 1, a.declarations())
            return@runTest
        }
        throw AssertionError("no draw in $ID_RUNS_MAX put the declared ids that way")
    }

    /** Revision 175, seed 7's shape: the standing declaration's id sorts first, and the DM's frame is lost. */
    @Test
    fun aPrekeyMoveMintsNothingWhenTheDeclarationSortsFirstAndTheDmIsLost() =
        prekeyMoveDuringAStanding(declarationSortsFirst = true, dmLate = false)

    /** Revision 175, seed 7's shape: the standing declaration's id sorts first, and the DM's frame arrives late. */
    @Test
    fun aPrekeyMoveMintsNothingWhenTheDeclarationSortsFirstAndTheDmIsLate() =
        prekeyMoveDuringAStanding(declarationSortsFirst = true, dmLate = true)

    /** Revision 175, seed 7's shape: the crossing declaration's id sorts first, and the DM's frame is lost. */
    @Test
    fun aPrekeyMoveMintsNothingWhenTheCrossingSortsFirstAndTheDmIsLost() =
        prekeyMoveDuringAStanding(declarationSortsFirst = false, dmLate = false)

    /** Revision 175, seed 7's shape: the crossing declaration's id sorts first, and the DM's frame arrives late. */
    @Test
    fun aPrekeyMoveMintsNothingWhenTheCrossingSortsFirstAndTheDmIsLate() =
        prekeyMoveDuringAStanding(declarationSortsFirst = false, dmLate = true)

    /**
     * Revision 169, kept by 175 as amended (§6): toward a peer outside the keep set, a standing whose declared session is
     * classical (our §7 reset, migrated as the declared session, revision 41) takes the seal. The upgrade would be a mint,
     * which needs consent.
     */
    @Test
    fun aClassicalDeclaredSessionOutsideTheKeepSetTakesTheSealAndStartsNoUpgrade() =
        runTest {
            val (a, b) = pair()
            listOf(a, b).forEach {
                it.pqOn = false
                it.ready = false
            }
            assertEquals("hello", b.open(checkNotNull(a.send("hello", T)), T))
            assertEquals("hi", a.open(checkNotNull(b.send("hi", T + 1)), T + 1))
            val reset = b.reset(T + TEN_MINUTES, ResetCause.UNREADABLE, "r") as ResetSeal.Sealed
            val resetInit = checkNotNull(reset.envelope.r?.init)
            assertNull("a classical reset", resetInit.pq)
            b.pqOn = true
            b.ready = true
            b.kept = false

            val dm = checkNotNull(b.send("dm", T + 2 * TEN_MINUTES)) { "the DM waited" }
            val header = checkNotNull(dm.env.r)
            assertNull("no v4 init", header.init?.pq)
            assertArrayEquals("under the classical declaration's own init", resetInit.eph, checkNotNull(header.init).eph)
            assertEquals("it carries the flag", RatchetHeader.FLAG_RESET, header.flags and RatchetHeader.FLAG_RESET)
            val set = checkNotNull(b.record()).set
            assertEquals(Kind.CLASSICAL, checkNotNull(set.session(checkNotNull(set.declared))).kind)
            assertTrue("no post-quantum session", set.sessions.none { it.kind == Kind.POST_QUANTUM })
            assertEquals("nothing declared", 0, b.declarations())
            assertEquals("nothing minted", 0, b.pqRoots)
            assertEquals("dm", a.open(dm, T + 2 * TEN_MINUTES))
        }

    /**
     * Revision 175 as amended (§6), Android's model seed 52: [b], not ready toward [a], declares on a classical session (in
     * the model after a reinstall; here a §7 reset before either phone is ready), and [a] then pins [b]'s post-quantum
     * keys, so its lock refuses that declaration. Once [b] is ready, toward a peer in its keep set, its seal enters the set
     * with the classical declaration standing (revision 41), and the upgrade replaces it: a flagged v4 init that [a] opens,
     * and the pair converges on the post-quantum session. A post-quantum session outranks every classical one in §5's
     * order, so this holds whichever way the ids sort: each order is forced by redrawing keys, as
     * [prekeyMoveDuringAStanding] does.
     */
    private fun classicalDeclarationTowardALockedPeer(classicalSortsFirst: Boolean) =
        runTest {
            repeat(ID_RUNS_MAX) { _ ->
                val (a, b) = pair()
                listOf(a, b).forEach { side ->
                    side.pqOn = false
                    side.ready = false
                }
                assertEquals("hello", b.open(checkNotNull(a.send("hello", T)), T))
                assertEquals("hi", a.open(checkNotNull(b.send("hi", T + 1)), T + 1))
                val reset = b.reset(T + TEN_MINUTES, ResetCause.UNREADABLE, "r") as ResetSeal.Sealed
                assertNull(
                    "a classical declaration",
                    reset.envelope.r
                        ?.init
                        ?.pq,
                )
                a.pqOn = true
                a.ready = true
                assertNull("a's lock refuses it", a.open(Frame("r", reset.envelope, reset.sentAt), T + TEN_MINUTES + 1))

                b.pqOn = true
                b.ready = true
                val at = T + 2 * TEN_MINUTES
                val dm = checkNotNull(b.send("dm", at)) { "the DM waited" }
                val header = checkNotNull(dm.env.r)
                assertNotNull("the upgrade replaces the classical declaration", header.init?.pq)
                assertEquals("flagged", RatchetHeader.FLAG_RESET, header.flags and RatchetHeader.FLAG_RESET)
                val set = checkNotNull(b.record()).set
                val upgrade = checkNotNull(set.declared)
                assertEquals(Kind.POST_QUANTUM, checkNotNull(set.session(upgrade)).kind)
                val classical = set.sessions.single { session -> session.ours && session.kind == Kind.CLASSICAL && session.flagged }.id
                if ((classical < upgrade) != classicalSortsFirst) return@repeat

                assertEquals("a opens it", "dm", a.open(dm, at + MINUTE))
                talk(a, at + 2 * MINUTE, "t")
                val after = checkNotNull(b.record()).set
                assertEquals("the upgrade confirmed", SessionState.LIVE, after.session(upgrade)?.state)
                assertTrue("the classical one no longer sends", after.session(classical)?.state != SessionState.LIVE)
                return@runTest
            }
            throw AssertionError("no draw in $ID_RUNS_MAX put the declared ids that way")
        }

    /** Revision 175 as amended, seed 52's shape: the classical declaration's id sorts first. */
    @Test
    fun theUpgradeReplacesAClassicalDeclarationTowardALockedPeerWhenTheClassicalSortsFirst() =
        classicalDeclarationTowardALockedPeer(classicalSortsFirst = true)

    /** Revision 175 as amended, seed 52's shape: the upgrade's id sorts first. */
    @Test
    fun theUpgradeReplacesAClassicalDeclarationTowardALockedPeerWhenTheUpgradeSortsFirst() =
        classicalDeclarationTowardALockedPeer(classicalSortsFirst = false)

    /**
     * Revision 175 (§6): the 48 h retry still replaces the standing declaration. A user's reset while it is owed folds
     * into it ([anOnDemandResetWithADeclarationOwedFoldsIntoTheDebt]), so the owed one is minted in its own frame.
     */
    @Test
    fun theRetryStillReplacesTheStandingDeclaration() =
        runTest {
            val (a, _) = converged()
            val at = T + HOUR
            a.declare(at, ResetCause.ON_DEMAND, "d1")
            val declared = checkNotNull(a.declared())
            val due = at + FORTY_NINE_HOURS
            a.sessions.stepSetTimers(due, restarted = false)
            assertNotNull("the retry is owed", checkNotNull(a.record()).set.owedDeclaration)
            assertTrue(a.sessions.declarationDue(a.peer.nodeId))
            a.declare(due, ResetCause.OWED_DECLARATION, "d2")
            assertNotEquals("the retry replaced it", declared, a.declared())
            assertEquals(2, a.declarations())
        }

    /**
     * Revision 179 (§6): toward a peer outside the keep set the user's reset is declined with nothing standing, whatever
     * the peer's pins ([locked]: with its ML-DSA key pinned or not). Nothing is minted, nothing goes, nothing waits, and the
     * trace names it. Once the user keeps the peer, nothing goes until the user resets again.
     */
    private fun declinedOutsideTheKeepSetWithNothingStanding(locked: Boolean) =
        runTest {
            val (a, b) = converged()
            a.kept = false
            a.ready = locked
            val roots = a.pqRoots
            val declined = a.reset(T + HOUR, ResetCause.ON_DEMAND, "d1")
            assertDeclinedOutsideTheKeepSet(a, declined, declarations = 0)
            assertEquals("nothing minted", roots, a.pqRoots)
            assertNull("nothing declared", a.declared())

            a.kept = true
            a.ready = true
            a.sessions.stepSetTimers(T + HOUR + MINUTE, restarted = false)
            assertFalse("nothing waits", a.sessions.declarationDue(b.nodeId))
            assertNull("nothing owed", checkNotNull(a.record()).set.owedDeclaration)
            assertEquals("nothing went", 0, a.declarations())
            a.declare(T + HOUR + 2 * MINUTE, ResetCause.ON_DEMAND, "d2")
            assertEquals("the user's new reset declares", 1, a.declarations())
        }

    @Test
    fun anOnDemandResetOutsideTheKeepSetWithNothingStandingIsDeclined() = declinedOutsideTheKeepSetWithNothingStanding(locked = true)

    @Test
    fun anOnDemandResetOutsideTheKeepSetIsDeclinedWithNoPostQuantumPin() = declinedOutsideTheKeepSetWithNothingStanding(locked = false)

    /**
     * Revision 179 (§6): toward a peer outside the keep set whose first seal this reset would be (post-quantum on, its
     * ML-DSA key pinned, so the seal would enter it), the reset is declined and the peer isn't entered.
     */
    @Test
    fun anOnDemandResetOutsideTheKeepSetAsTheFirstSealEntersNothing() =
        runTest {
            val (a, _) = pair()
            a.kept = false
            val declined = a.reset(T, ResetCause.ON_DEMAND, "d1")
            assertDeclinedOutsideTheKeepSet(a, declined, declarations = 0)
            assertFalse("nothing entered", a.sessions.isInSet(a.peer.nodeId))
            assertTrue("no entry named", a.logs.none { "entered the session set" in it })
        }

    /** Revision 179 (§6): within a standing's first minute, toward a peer outside the keep set, the reset folds nothing. */
    @Test
    fun anOnDemandResetOutsideTheKeepSetWithinTheMinuteIsDeclined() =
        runTest {
            val (a, _) = converged()
            val at = T + HOUR
            a.declare(at, ResetCause.ON_DEMAND, "d1")
            val declared = checkNotNull(a.declared())
            a.kept = false
            val declined = a.reset(at + 30 * SECOND, ResetCause.ON_DEMAND, "d2")
            assertDeclinedOutsideTheKeepSet(a, declined, declarations = 1)
            assertEquals("the declaration stands", declared, a.declared())
            assertTrue("no fold", a.logs.none { "folds into" in it })
        }

    /** Revision 179 (§6): with a classical declaration standing, toward a peer outside the keep set, the reset is declined. */
    @Test
    fun anOnDemandResetOutsideTheKeepSetOverAClassicalDeclarationIsDeclined() =
        runTest {
            val (a, b) = pair()
            listOf(a, b).forEach {
                it.pqOn = false
                it.ready = false
            }
            assertEquals("hello", b.open(checkNotNull(a.send("hello", T)), T))
            assertEquals("hi", a.open(checkNotNull(b.send("hi", T + 1)), T + 1))
            b.reset(T + TEN_MINUTES, ResetCause.UNREADABLE, "r") as ResetSeal.Sealed
            b.pqOn = true
            b.ready = true
            b.kept = false
            assertNotNull("the classical declaration stands once entered", b.send("dm", T + TEN_MINUTES + 10 * SECOND))
            val declared = checkNotNull(b.declared())
            val declined = b.reset(T + TEN_MINUTES + 20 * SECOND, ResetCause.ON_DEMAND, "d1")
            assertDeclinedOutsideTheKeepSet(b, declined, declarations = 0)
            assertEquals("the classical declaration stands", declared, b.declared())
            assertEquals("nothing minted", 0, b.pqRoots)
        }

    /**
     * Revision 179 (§6): toward a kept set peer whose signed prekey isn't pinned here, the user's reset is declined, within a
     * standing's first minute too: nothing can seal it, and nothing waits.
     */
    @Test
    fun anOnDemandResetWithNoSignedPrekeyPinnedIsDeclined() =
        runTest {
            val (a, _) = converged()
            val at = T + HOUR
            a.declare(at, ResetCause.ON_DEMAND, "d1")
            a.pinReadable = false
            for ((now, id) in listOf(at + 30 * SECOND to "d2", at + HOUR to "d3")) {
                a.clock = now
                val declined =
                    a.sessions.sealResetDm(
                        a.peer.nodeId,
                        a.peer.ik.pub,
                        null,
                        CTL1,
                        RatchetSessions.SealAad(now, id) { AAD },
                        now,
                    )
                assertTrue("declined: $declined", declined is ResetSeal.Declined)
                val why = declined as ResetSeal.Declined
                assertTrue("179's reason: ${why.reason} (${why.kind})", "revision 179" in why.reason)
                assertNull("nothing owed", a.record()?.set?.owedDeclaration)
                assertFalse("nothing waits", a.sessions.declarationDue(a.peer.nodeId))
            }
            assertEquals("nothing more declared", 1, a.declarations())
            assertTrue("named in the trace", a.logs.any { "no signed prekey pinned" in it })
        }

    /**
     * Revision 38, as revision 179 reads it (§6): toward a kept peer whose signed prekey is pinned and that this phone isn't
     * ready toward, the reset declines as one the caller holds ([RatchetSessions.DeclineKind.NOT_READY]); the core gets
     * nothing, and nothing is owed.
     */
    @Test
    fun anOnDemandResetTowardAKeptPeerNotReadyIsLeftToTheCallersHold() =
        runTest {
            val (a, _) = converged()
            a.ready = false
            val held = a.reset(T + HOUR, ResetCause.ON_DEMAND, "d1")
            assertTrue("declined: $held", held is ResetSeal.Declined)
            assertEquals(RatchetSessions.DeclineKind.NOT_READY, (held as ResetSeal.Declined).kind)
            assertNull("nothing owed", checkNotNull(a.record()).set.owedDeclaration)
            assertEquals(0, a.declarations())
        }

    /**
     * Revision 179 (§6): what drops a held on-demand reset. The peer's loss mark moves on a loss declared toward it (minted,
     * or owed by the 48 h retry) and on one heard from it, and never on an ordinary DM.
     */
    @Test
    fun theLossMarkMovesOnADeclarationTheRetryAndAHeardLossOnly() =
        runTest {
            val (a, b) = converged()
            val start = a.sessions.lossMark(b.nodeId)
            assertNotNull(a.send("plain", T + MINUTE))
            assertEquals("a DM moves nothing", start, a.sessions.lossMark(b.nodeId))
            val at = T + HOUR
            val d1 = a.declare(at, ResetCause.ON_DEMAND, "d1")
            val minted = a.sessions.lossMark(b.nodeId)
            assertTrue("a mint moves it", minted > start)
            a.sessions.stepSetTimers(at + FORTY_NINE_HOURS, restarted = false)
            assertTrue("the retry owed moves it", a.sessions.lossMark(b.nodeId) > minted)

            val heardBefore = b.sessions.lossMark(a.nodeId)
            assertEquals("ctl1", b.open(d1, at + MINUTE))
            assertTrue("a heard loss moves it", b.sessions.lossMark(a.nodeId) > heardBefore)
        }

    /**
     * Android's set soak, seed 810 (revision 175 as amended): [a] restores and declares; the user's on-demand reset in the
     * same step folds into that declaration, one ctl-1 frame under it; [b] declares across; [b] hears the restore's
     * declaration, then drops its KEM prekey, the one a second declaration would have named. [a] hears [b]'s and pins his
     * new prekeys. Minting the second declaration split the pair when the restore's id sorted first: it retired the
     * restore's session at [a] while [b] kept it. Folded, the pair converges on one session whichever id sorts first, and
     * the folded frame, arriving late, changes nothing. Each order is forced by redrawing keys.
     */
    private fun restoreThenResetInTheSameStep(restoreSortsFirst: Boolean) =
        runTest {
            repeat(ID_RUNS_MAX) { _ ->
                val (a, b) = converged()
                val at = T + HOUR
                a.loseDatabase()
                a.sessions.markRestored(listOf(b.nodeId), at)
                val r1 = a.declare(at, ResetCause.AFTER_WIPE, "r1")
                val restored = checkNotNull(a.declared()) { "the restore declared nothing" }
                val second = a.reset(at, ResetCause.ON_DEMAND, "d2")
                assertFoldedUnder(a, second, r1, restored)
                val e1 = b.declare(at + MINUTE, ResetCause.ON_DEMAND, "e1")
                val crossing = checkNotNull(b.declared())
                if ((restored < crossing) != restoreSortsFirst) return@repeat

                assertEquals("ctl1", b.open(r1, at + 2 * MINUTE))
                b.rotate()
                b.dropKem(1)
                assertEquals("ctl1", a.open(e1, at + 3 * MINUTE))
                a.pin()
                talk(b, at + 4 * MINUTE, "t")
                b.open(second.frame("d2"), at + HOUR)
                talk(a, at + HOUR + MINUTE, "u")
                assertEquals("one declaration from the standing", 1, a.declarations())
                return@runTest
            }
            throw AssertionError("no draw in $ID_RUNS_MAX put the declared ids that way")
        }

    /** Seed 810's shape: the restore's declared id sorts first. */
    @Test
    fun aResetInTheRestoresStepConvergesWhenTheRestoreSortsFirst() = restoreThenResetInTheSameStep(restoreSortsFirst = true)

    /** Seed 810's shape: the crossing declared id sorts first. */
    @Test
    fun aResetInTheRestoresStepConvergesWhenTheCrossingSortsFirst() = restoreThenResetInTheSameStep(restoreSortsFirst = false)

    /**
     * Revision 175 as amended (§6): an on-demand reset 59 s after the standing declaration's mint folds into it. It mints
     * nothing, seals one ctl-1 frame under the declared session in its own fresh frame id, and the trace names it. That
     * frame alone tells [b] of the loss.
     */
    @Test
    fun anOnDemandResetWithinTheMinuteFoldsIntoTheStandingDeclaration() =
        runTest {
            val (a, b) = converged()
            val at = T + HOUR
            val d1 = a.declare(at, ResetCause.ON_DEMAND, "d1")
            val declared = checkNotNull(a.declared())
            val roots = a.pqRoots

            val folded = a.reset(at + 59 * SECOND, ResetCause.ON_DEMAND, "d2")
            assertFoldedUnder(a, folded, d1, declared)
            assertEquals("nothing minted", roots, a.pqRoots)
            assertEquals("its frame alone tells b of the loss", "ctl1", b.open(folded.frame("d2"), at + 2 * MINUTE))
            assertEquals("ok", a.open(checkNotNull(b.send("ok", at + 3 * MINUTE)), at + 3 * MINUTE))
            assertNull("answered", a.declared())
        }

    /** Revision 175 as amended (§6): an on-demand reset a minute after the standing declaration's mint mints a fresh one. */
    @Test
    fun anOnDemandResetFromTheMinuteOnMintsAFreshDeclaration() =
        runTest {
            val (a, b) = converged()
            val at = T + HOUR
            val d1 = a.declare(at, ResetCause.ON_DEMAND, "d1")
            assertMintsAnew(a, b, d1, at + MINUTE)
        }

    /** Revision 175 as amended (§6): a clock stepped back 30 s during the minute reads as within it, and the reset folds. */
    @Test
    fun aClockSteppedBackHalfAMinuteDuringTheMinuteFolds() =
        runTest {
            val (a, b) = converged()
            val at = T + HOUR
            val d1 = a.declare(at, ResetCause.ON_DEMAND, "d1")
            val declared = checkNotNull(a.declared())
            val folded = a.reset(at + 10 * SECOND - 30 * SECOND, ResetCause.ON_DEMAND, "d2")
            assertFoldedUnder(a, folded, d1, declared)
            assertEquals("ctl1", b.open(folded.frame("d2"), at + MINUTE))
        }

    /**
     * Revision 175 as amended (§6): a clock stepped back 6 min, past the skew bound (`LossRules.AHEAD_SKEW_MS`, 5 min), has
     * ended the minute, as §8 reads a stamp ahead, and the reset mints.
     */
    @Test
    fun aClockSteppedBackSixMinutesMints() =
        runTest {
            val (a, b) = converged()
            val at = T + HOUR
            val d1 = a.declare(at, ResetCause.ON_DEMAND, "d1")
            assertMintsAnew(a, b, d1, at + 10 * SECOND - 6 * MINUTE)
        }

    /**
     * Revision 178 (§8): a declaration stands and this phone's clock steps back 6 min, past the skew bound. The 60 s pass
     * restarts the 48 h wait from the corrected clock and persists it: nothing falls due at the step, nor just before 48 h
     * on, and the retry is owed 48 h after the step. The declared session's stamp stays as minted.
     */
    @Test
    fun aClockSteppedBackSixMinutesRestartsTheRetrysWait() =
        runTest {
            val (a, _) = converged()
            val at = T + HOUR
            a.declare(at, ResetCause.ON_DEMAND, "d1")
            val declared = checkNotNull(a.declared())
            val initAt = checkNotNull(a.record()?.set?.session(declared)).initAt
            val step = at + 10 * SECOND - 6 * MINUTE
            a.sessions.stepSetTimers(step, restarted = false)
            assertNull("nothing owed at the step", checkNotNull(a.record()).set.owedDeclaration)
            assertEquals("the wait restarts at the step, persisted", step, checkNotNull(a.record()).set.retryAt)
            assertEquals("the stamp as minted", initAt, checkNotNull(a.record()?.set?.session(declared)).initAt)

            a.sessions.stepSetTimers(step + FORTY_EIGHT_HOURS - 1, restarted = false)
            assertNull("nothing owed just before", checkNotNull(a.record()).set.owedDeclaration)
            assertFalse(a.sessions.declarationDue(a.peer.nodeId))
            a.sessions.stepSetTimers(step + FORTY_EIGHT_HOURS, restarted = false)
            assertEquals("the retry is owed 48 h after the step", LossCause.RETRY, checkNotNull(a.record()).set.owedDeclaration)
            assertTrue(a.sessions.declarationDue(a.peer.nodeId))
            a.declare(step + FORTY_EIGHT_HOURS, ResetCause.OWED_DECLARATION, "d2")
            assertNotEquals("the retry replaced it", declared, a.declared())
            assertNull("the mint clears the stamp", checkNotNull(a.record()).set.retryAt)
        }

    /**
     * Revision 178 as amended (§8): a step back of 72 h, longer than the 48 h wait. Nothing is owed 48 h after the step, nor
     * until this phone's clock has passed the declared stamp; then the 6 h floor, stamped with the declaration, holds the
     * retry 6 h more. The one retry that goes is newer than the declaration the peer holds, so the peer hears it as a loss.
     */
    @Test
    fun aClockSteppedBackThreeDaysRetriesOnceThePeerHearsAsALoss() =
        runTest {
            val (a, b) = converged()
            val at = T + HOUR
            val d1 = a.declare(at, ResetCause.ON_DEMAND, "d1")
            assertEquals("ctl1", b.open(d1, at + MINUTE))
            val heard = b.counted.count { it == SetCounter.LOSS_HEARD }
            val declared = checkNotNull(a.declared())
            val initAt =
                checkNotNull(
                    a
                        .record()
                        ?.set
                        ?.session(declared)
                        ?.initAt,
                )
            val step = at + 10 * SECOND - 72 * HOUR
            a.sessions.stepSetTimers(step, restarted = false)
            a.sessions.stepSetTimers(step + FORTY_EIGHT_HOURS, restarted = false)
            assertNull("nothing owed 48 h after the step", checkNotNull(a.record()).set.owedDeclaration)
            a.sessions.stepSetTimers(initAt, restarted = false)
            assertNull("nothing owed at the declared stamp", checkNotNull(a.record()).set.owedDeclaration)
            a.sessions.stepSetTimers(initAt + 6 * HOUR - 1, restarted = false)
            assertNull("the 6 h floor holds it", checkNotNull(a.record()).set.owedDeclaration)
            a.sessions.stepSetTimers(initAt + 6 * HOUR, restarted = false)
            assertEquals("one retry, past the stamp and the floor", LossCause.RETRY, checkNotNull(a.record()).set.owedDeclaration)
            val d2 = a.declare(initAt + 6 * HOUR, ResetCause.OWED_DECLARATION, "d2")
            assertEquals(2, a.declarations())
            assertTrue("newer than the declaration b holds", d2.sentAt > d1.sentAt)
            // b's clock never stepped: it opens d2 at the true time, 72 h past a's.
            assertEquals("ctl1", b.open(d2, initAt + 78 * HOUR + MINUTE))
            assertEquals("b hears it as a loss", heard + 1, b.counted.count { it == SetCounter.LOSS_HEARD })
        }

    /** Revision 178 (§8): a 30 s step back, inside the skew bound, leaves the wait as it was: 48 h from the mint. */
    @Test
    fun aClockSteppedBackHalfAMinuteKeepsTheRetrysWait() =
        runTest {
            val (a, _) = converged()
            val at = T + HOUR
            a.declare(at, ResetCause.ON_DEMAND, "d1")
            val initAt =
                checkNotNull(
                    a
                        .record()
                        ?.set
                        ?.session(checkNotNull(a.declared()))
                        ?.initAt,
                )
            a.sessions.stepSetTimers(at + 10 * SECOND - 30 * SECOND, restarted = false)
            assertNull("no restart", checkNotNull(a.record()).set.retryAt)
            a.sessions.stepSetTimers(initAt + FORTY_EIGHT_HOURS - 1, restarted = false)
            assertNull("nothing owed just before", checkNotNull(a.record()).set.owedDeclaration)
            a.sessions.stepSetTimers(initAt + FORTY_EIGHT_HOURS, restarted = false)
            assertEquals(LossCause.RETRY, checkNotNull(a.record()).set.owedDeclaration)
        }

    /**
     * Revision 175 as amended (§6): an on-demand reset while a declaration is owed (the 48 h retry, fallen due) folds into
     * the debt and sends nothing, and the trace names it. The owed declaration is minted in its own frame and replaces the
     * standing one.
     */
    @Test
    fun anOnDemandResetWithADeclarationOwedFoldsIntoTheDebt() =
        runTest {
            val (a, _) = converged()
            val at = T + HOUR
            a.declare(at, ResetCause.ON_DEMAND, "d1")
            val declared = checkNotNull(a.declared())
            val due = at + FORTY_NINE_HOURS
            a.sessions.stepSetTimers(due, restarted = false)
            assertNotNull("the retry is owed", checkNotNull(a.record()).set.owedDeclaration)

            val reset = a.reset(due, ResetCause.ON_DEMAND, "d2")
            assertTrue("sends nothing: $reset", reset is ResetSeal.Declined)
            assertEquals("nothing minted", 1, a.declarations())
            assertEquals("the declaration still stands", declared, a.declared())
            assertTrue("named in the trace", a.logs.any { "folds into the owed declaration" in it })
            assertTrue("still owed", a.sessions.declarationDue(a.peer.nodeId))
            a.declare(due + MINUTE, ResetCause.OWED_DECLARATION, "d3")
            assertNotEquals("the retry replaced it", declared, a.declared())
            assertEquals(2, a.declarations())
        }

    /**
     * Revision 175 as amended (§6): a fold comes before the readiness check. [a], no longer ready toward [b], folds a reset
     * made within the minute into its standing declaration: the ctl-1 frame goes under the declared session, nothing
     * minted. Only a mint waits for readiness (revision 38).
     */
    @Test
    fun aFoldNeedsNoReadiness() =
        runTest {
            val (a, b) = converged()
            val at = T + HOUR
            val d1 = a.declare(at, ResetCause.ON_DEMAND, "d1")
            val declared = checkNotNull(a.declared())
            a.ready = false
            val folded = a.reset(at + 30 * SECOND, ResetCause.ON_DEMAND, "d2")
            assertFoldedUnder(a, folded, d1, declared)
            assertEquals("ctl1", b.open(folded.frame("d2"), at + MINUTE))
        }

    /**
     * Revision 175's cost (§6), not red first: [a]'s declaration stands and [b] drops the KEM prekey it named before anything
     * of [a]'s arrives, with no crossing. Three frames of distinct ids, the declaration's own ctl-1 frame and two DMs, go
     * under it and [b] can't open them: it counts three and declares, which ends [a]'s standing as a heard loss, and [a]'s
     * re-seal under [b]'s declaration delivers every DM.
     */
    @Test
    fun withThreeFramesThePeerDeclaresAndEveryDmArrives() =
        runTest {
            val (a, b) = converged()
            val at = T + HOUR
            val d1 = a.declare(at, ResetCause.ON_DEMAND, "d1")
            b.rotate()
            b.dropKem(1)
            a.pin()
            val dms = listOf("m1", "m2").mapIndexed { i, text -> checkNotNull(a.send(text, at + (i + 1) * MINUTE)) { text } }

            val arrive = at + HOUR
            assertNull(b.open(d1, arrive))
            assertNull("m1 can't open", b.open(dms[0], arrive))
            assertNull("two frames declare nothing", checkNotNull(b.record()).set.owedDeclaration)
            assertNull("m2 can't open", b.open(dms[1], arrive))
            assertNotNull("the third frame declares", checkNotNull(b.record()).set.owedDeclaration)
            val answer = checkNotNull(b.send("b1", arrive + MINUTE)) { "b's declaration waited" }
            assertEquals("b1", a.open(answer, arrive + MINUTE))
            assertNull("a's standing ended as a heard loss", a.declared())

            val flooded = mutableListOf<Frame>()
            listOf("m1", "m2").forEachIndexed { i, text ->
                val resent = checkNotNull(a.resend(text, arrive + (2 + i) * MINUTE, flooded)) { "$text's re-seal" }
                assertEquals(text, b.open(resent, arrive + (2 + i) * MINUTE))
            }
            assertTrue("no declaration ahead of the re-seal", flooded.isEmpty())
            talk(b, arrive + 10 * MINUTE, "t")
        }

    /**
     * Revision 175's cost, not red first: the same with fewer frames, the declaration's and one DM's. [b] counts two and
     * can't declare, so the 48 h retry replaces [a]'s declaration under [b]'s new prekeys, and the DM's re-send under it
     * arrives.
     */
    @Test
    fun withFewerFramesTheRetryDeliversThem() =
        runTest {
            val (a, b) = converged()
            val at = T + HOUR
            val d1 = a.declare(at, ResetCause.ON_DEMAND, "d1")
            b.rotate()
            b.dropKem(1)
            a.pin()
            val dm = checkNotNull(a.send("m1", at + MINUTE))
            assertNull(b.open(d1, at + HOUR))
            assertNull(b.open(dm, at + HOUR))
            assertNull("two frames declare nothing", checkNotNull(b.record()).set.owedDeclaration)

            val due = at + FORTY_NINE_HOURS
            val effects = a.sessions.stepSetTimers(due, restarted = false)
            assertTrue("the retry", effects[b.nodeId].orEmpty().any { it is SessionEffect.DeclareLoss })
            val flooded = mutableListOf<Frame>()
            val resent = checkNotNull(a.resend("m1", due, flooded)) { "the re-send waited" }
            val retry = flooded.single()
            assertEquals("ctl1", b.open(retry, due))
            assertEquals("m1", b.open(resent, due))
            talk(b, due + MINUTE, "t")
        }

    /**
     * Revision 175 as amended (§6): a stored standing whose declared session isn't held (only a build before 175 can leave
     * one) re-declares at once, as the 48 h retry does. The next seal makes exactly one fresh declaration, the
     * peer opens it, and nothing more is minted.
     */
    @Test
    fun aStoredStandingWithoutItsDeclaredSessionDeclaresOnceAtTheNextSeal() =
        runTest {
            val (a, b) = converged()
            val at = T + HOUR
            a.declare(at, ResetCause.ON_DEMAND, "d1")
            val old = checkNotNull(a.declared())
            val stored = checkNotNull(a.record())
            val broken =
                SessionSetRecord(
                    stored.set.copy(sessions = stored.set.sessions.filter { it.id != old }),
                    stored.keys.filterKeys { it != old },
                    stored.enteredAt,
                    stored.resealGeneration,
                )
            a.store.storeSet(b.nodeId, broken)
            val before = a.declarations()

            val dm = checkNotNull(a.send("m1", at + HOUR)) { "the DM waited" }
            val header = checkNotNull(dm.env.r)
            assertNotNull("a fresh v4 init", header.init?.pq)
            assertEquals("flagged", RatchetHeader.FLAG_RESET, header.flags and RatchetHeader.FLAG_RESET)
            val fresh = checkNotNull(a.declared())
            assertNotEquals(old, fresh)
            assertEquals("exactly one fresh declaration", before + 1, a.declarations())
            checkNotNull(a.send("m2", at + HOUR + MINUTE))
            assertEquals("and no more", before + 1, a.declarations())
            assertEquals(fresh, a.declared())
            assertEquals("m1", b.open(dm, at + 2 * HOUR))
        }

    /**
     * §5: a seal reads the peer's signed prekey as pinned under the lock. Outside a standing, [a]'s pending init names
     * [b]'s new prekeys; a seal whose caller read [b]'s row before that pin (`STALE-SPK`) seals under it and mints
     * nothing, where it minted on (old signed prekey, new KEM prekey).
     */
    @Test
    fun aSealReadsThePeersSignedPrekeyAsPinnedUnderTheLock() =
        runTest {
            val (a, b) = pair()
            checkNotNull(a.send("hello", T))
            b.rotate()
            a.pin()
            val second = checkNotNull(a.send("again", T + MINUTE))
            val roots = a.pqRoots
            val third = checkNotNull(a.sendReading("third", T + 2 * MINUTE, RatchetEngine.PeerPrekey(1, b.spkPub(1))))
            assertArrayEquals(
                "under the pending init on the pin",
                checkNotNull(second.env.r?.init).eph,
                checkNotNull(third.env.r?.init).eph,
            )
            assertEquals("nothing minted", roots, a.pqRoots)
            assertNull("nothing declared", a.declared())
            assertTrue("named", a.logs.any { "STALE-SPK" in it })
            assertEquals("third", b.open(third, T + 3 * MINUTE))
        }

    /**
     * §5: with no candidate, the init a seal mints is keyed on the peer's signed prekey as pinned under the lock. [b]
     * rotates and [a] pins before [a]'s first seal; a caller that read [b]'s row before that pin (`STALE-SPK`) still gets
     * an init naming the pinned signed prekey, beside the pinned KEM prekey, and [b] opens it under that pair.
     */
    @Test
    fun aMintedInitNamesThePeersSignedPrekeyAsPinnedUnderTheLock() =
        runTest {
            val (a, b) = pair()
            b.rotate()
            a.pin()
            val roots = a.pqRoots
            val first = checkNotNull(a.sendReading("first", T, RatchetEngine.PeerPrekey(1, b.spkPub(1))))
            val init = checkNotNull(first.env.r?.init) { "a minted init" }
            assertEquals("one init minted", roots + 1, a.pqRoots)
            assertEquals("the pinned signed prekey", b.spkId, init.pkid)
            assertEquals("the pinned KEM prekey", b.kemId, checkNotNull(init.pq).kpkid)
            assertTrue("named", a.logs.any { "STALE-SPK" in it })
            assertEquals("first", b.open(first, T + MINUTE))
        }

    /**
     * §5's fallback: a pin read under the lock that names no whole signed prekey (no id, or a pub that won't decode) leaves
     * the caller's copy standing. [a]'s init then names the caller's signed prekey, nothing is logged as stale, and [b],
     * which keeps its older prekeys, opens it.
     */
    @Test
    fun withNoReadablePinTheCallersSignedPrekeyStands() =
        runTest {
            val (a, b) = pair()
            b.rotate()
            a.pin()
            a.pinReadable = false
            val first = checkNotNull(a.sendReading("first", T, RatchetEngine.PeerPrekey(1, b.spkPub(1))))
            assertEquals("the caller's signed prekey", 1, checkNotNull(first.env.r?.init).pkid)
            assertTrue("nothing named stale", a.logs.none { "STALE-SPK" in it })
            assertEquals("first", b.open(first, T + MINUTE))
        }

    /**
     * Revision 175 as amended (§6): a fold's frame is a seal like any other. With a classical declared session under a minute
     * old, toward a peer in the keep set that [b] is ready toward, that seal starts the upgrade, which replaces the classical
     * session for its own reason. The upgrade goes once: one post-quantum init, which the next DM rides, and no second.
     */
    @Test
    fun aFoldOverAClassicalDeclarationStartsTheUpgradeOnce() =
        runTest {
            val (a, b) = pair()
            listOf(a, b).forEach {
                it.pqOn = false
                it.ready = false
            }
            assertEquals("hello", b.open(checkNotNull(a.send("hello", T)), T))
            assertEquals("hi", a.open(checkNotNull(b.send("hi", T + 1)), T + 1))
            val at = T + TEN_MINUTES
            val reset = b.reset(at, ResetCause.UNREADABLE, "r") as ResetSeal.Sealed
            assertNull(
                "a classical declaration",
                reset.envelope.r
                    ?.init
                    ?.pq,
            )
            listOf(a, b).forEach {
                it.pqOn = true
                it.ready = true
            }

            val folded = b.reset(at + 30 * SECOND, ResetCause.ON_DEMAND, "d2")
            assertTrue("one ctl-1 frame sealed, as a re-root: $folded", folded is ResetSeal.Sealed && folded.reRooted)
            assertTrue("named as the upgrade", b.logs.any { "the fold's seal started the upgrade (§5), which replaces" in it })
            assertTrue("not named as a fold under it", b.logs.none { "folds into the standing declaration" in it })
            val upgrade =
                checkNotNull(
                    folded
                        .frame("d2")
                        .env.r
                        ?.init,
                ) { "the fold's frame carries an init" }
            assertNotNull("the upgrade started", upgrade.pq)
            assertEquals("flagged", RatchetHeader.FLAG_RESET, checkNotNull(folded.frame("d2").env.r).flags and RatchetHeader.FLAG_RESET)
            assertEquals("one post-quantum init", 1, b.pqRoots)
            val declared = checkNotNull(b.declared())
            assertEquals(Kind.POST_QUANTUM, checkNotNull(b.record()).set.session(declared)?.kind)

            val dm = checkNotNull(b.send("dm", at + MINUTE)) { "the DM waited" }
            assertArrayEquals("the DM rides the upgrade", upgrade.eph, checkNotNull(dm.env.r?.init).eph)
            assertEquals("no second post-quantum init", 1, b.pqRoots)
            assertEquals(declared, b.declared())
            assertEquals("ctl1", a.open(folded.frame("d2"), at + 2 * MINUTE))
            assertEquals("dm", a.open(dm, at + 2 * MINUTE))
        }

    /**
     * [folded], an on-demand reset of [side]'s during its standing on [declared] (whose frame is [declaration]): one frame
     * sealed under that declaration, carrying its init flagged, nothing more declared, and the trace names it.
     */
    private suspend fun assertFoldedUnder(
        side: Side,
        folded: ResetSeal,
        declaration: Frame,
        declared: SessionId,
    ) {
        assertTrue("one ctl-1 frame sealed: $folded", folded is ResetSeal.Sealed)
        val sealed = folded as ResetSeal.Sealed
        assertFalse("no new root", sealed.reRooted)
        val header = checkNotNull(sealed.envelope.r)
        assertArrayEquals("under the standing declaration", checkNotNull(declaration.env.r?.init).eph, checkNotNull(header.init).eph)
        assertEquals("flagged", RatchetHeader.FLAG_RESET, header.flags and RatchetHeader.FLAG_RESET)
        assertEquals("the declaration stands", declared, side.declared())
        assertEquals("nothing more declared", 1, side.declarations())
        assertTrue("named in the trace", side.logs.any { "folds into the standing declaration" in it })
    }

    /**
     * [a]'s on-demand reset at [now] past the fold's minute after [declaration]: a fresh declaration, flagged on its own
     * init, which replaces the declared session, and [b] opens it.
     */
    private suspend fun assertMintsAnew(
        a: Side,
        b: Side,
        declaration: Frame,
        now: Long,
    ) {
        val declared = checkNotNull(a.declared())
        val minted = a.reset(now, ResetCause.ON_DEMAND, "d2")
        assertTrue("a fresh declaration: $minted", minted is ResetSeal.Sealed && minted.reRooted)
        val header = checkNotNull((minted as ResetSeal.Sealed).envelope.r)
        assertFalse(
            "on a new init",
            checkNotNull(declaration.env.r?.init).eph.contentEquals(checkNotNull(header.init).eph),
        )
        assertEquals("flagged", RatchetHeader.FLAG_RESET, header.flags and RatchetHeader.FLAG_RESET)
        val fresh = checkNotNull(a.declared())
        assertNotEquals("it replaced the declared session", declared, fresh)
        assertEquals(SessionState.RECEIVE_ONLY, checkNotNull(a.record()).set.session(declared)?.state)
        assertEquals(2, a.declarations())
        assertTrue("no fold named", a.logs.none { "folds into" in it })
        assertEquals("ctl1", b.open(minted.frame("d2"), maxOf(now, T + 2 * HOUR)))
    }

    /**
     * [declined], an on-demand reset of [side]'s toward a peer outside the keep set (revision 179): declined with its own
     * reason, nothing more declared than [declarations], nothing owed, nothing waits, and the trace names it.
     */
    private suspend fun assertDeclinedOutsideTheKeepSet(
        side: Side,
        declined: ResetSeal,
        declarations: Int,
    ) {
        assertTrue("declined: $declined", declined is ResetSeal.Declined)
        val why = declined as ResetSeal.Declined
        assertTrue("179's reason: ${why.reason} (${why.kind})", "outside the keep set" in why.reason)
        assertEquals("nothing more declared", declarations, side.declarations())
        assertNull("nothing owed", side.record()?.set?.owedDeclaration)
        assertFalse("nothing waits", side.sessions.declarationDue(side.peer.nodeId))
        assertTrue("named in the trace", side.logs.any { "declined: outside the keep set" in it })
    }

    /** A sealed reset's frame, under [id]. */
    private fun ResetSeal.frame(id: String): Frame = (this as ResetSeal.Sealed).let { Frame(id, it.envelope, it.sentAt) }

    private companion object {
        const val SECOND = 1_000L
        const val T = 1_700_000_000_000L
        const val MINUTE = 60_000L
        const val TEN_MINUTES = 10 * MINUTE
        const val HOUR = 60 * MINUTE
        const val FORTY_EIGHT_HOURS = 48 * HOUR
        const val FORTY_NINE_HOURS = 49 * HOUR

        /** The most draws [prekeyMoveDuringAStanding] takes to see the declared ids fall one way. */
        const val ID_RUNS_MAX = 64
        val AAD = "id|sender|1700000000000|thread".toByteArray()
        val CTL1 = "ctl1".toByteArray()
    }
}

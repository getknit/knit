package app.getknit.knit.mesh.crypto.ratchet

import androidx.room3.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.KnitDatabase
import app.getknit.knit.data.ratchet.RatchetRepository
import app.getknit.knit.mesh.crypto.MessageContent
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine.OpenOutcome
import app.getknit.knit.mesh.crypto.ratchet.RatchetSessions.ResetSeal
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.Protocol
import app.getknit.knit.mesh.protocol.RatchetHeader
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The post-quantum half of `RatchetSessions` (the pqxdh contract §6–§9): the seal picks the envelope version from the row
 * under its lock, the lock refuses a new classical init, resets and markers go v4 under a post-quantum init, the re-root
 * is booked apart from our own undecryptable floor, and the counters. Two real session services over Room's SQL, as
 * `RatchetSessionsSealTest`.
 */
@RunWith(AndroidJUnit4::class)
@Suppress("LargeClass") // one facade's post-quantum contract over one shared two-Side harness: the contract grows it by design
class RatchetSessionsPqTest {
    private val sides = mutableListOf<Side>()

    private inner class Side(
        val nodeId: String,
    ) {
        val ik = RatchetCrypto.generateKeyPair()
        val spk = RatchetCrypto.generateKeyPair()
        val kemSeed = PqCrypto.mlKemNewSeed()
        val db: KnitDatabase =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), KnitDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val store = RatchetRepository(db.ratchetDao(), clock = { T })

        /** Our pin of the peer, and whether we are ready toward it: what `pqPeer` answers under the lock. */
        var locked = false
        var ready = false

        /** The id of the peer's KEM prekey we hold pinned while ready: moving it supersedes an init made under the old one. */
        var kemId = 1

        /** Whether the peer is in our keep set, which the lock binds to (revision 10); a pin outside it isn't locked. */
        var kept = true
        var pqRoots = 0

        /** Whether our KEM prekey 1 is still held: false models its rotation out of the five kept. */
        var kemHeld = true

        /** The ids our one X25519 prekey answers to: a second id models a rotation the peer pinned while we keep the old. */
        var spkIds = setOf(1)
        val logged = mutableListOf<String>()
        lateinit var peer: Side

        val sessions =
            RatchetSessions(
                store = store,
                dhIdentityPriv = { ik.priv },
                spkPrivFor = { if (it in spkIds) spk.priv else null },
                log = { logged += it },
                kemSeedFor = { if (it == 1 && kemHeld) kemSeed.copyOf() else null },
                pqPeer = { _ ->
                    RatchetSessions.PqPeer(
                        locked = locked || ready,
                        kem = if (ready) RatchetEngine.PeerKemPrekey(kemId, PqCrypto.mlKemPublicKey(peer.kemSeed)) else null,
                    )
                },
                onPqRoot = { pqRoots++ },
                pqKept = { kept },
            )

        fun prekey() = RatchetEngine.PeerPrekey(id = 1, pub = peer.spk.pub)

        suspend fun seal(
            text: String,
            now: Long = T,
            scheme: Int = EncEnvelope.VERSION_RATCHET,
            named: (() -> ByteArray)? = null,
        ): EncEnvelope? = sessions.sealDm(peer.nodeId, peer.ik.pub, prekey(), text.toByteArray(), AAD, now, scheme, named = named)

        suspend fun open(
            env: EncEnvelope,
            now: Long = T,
        ): OpenOutcome {
            val r = checkNotNull(env.r)
            val nonce = env.nonce.takeIf { env.v == EncEnvelope.VERSION_RATCHET }
            val outcome = sessions.peekOpen(nodeId, peer.nodeId, peer.ik.pub, r, nonce, env.ct, AAD, now)
            if (outcome is OpenOutcome.Opened) {
                assertTrue(sessions.commitOpen(nodeId, peer.nodeId, peer.ik.pub, r, nonce, env.ct, AAD, now) {})
            }
            return outcome
        }
    }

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
     * Contract §6, revision 1: the caller hands its classical layout and the named one, and the seal picks v4 from the row
     * under its lock — never the compact form while our post-quantum init is unconfirmed — and the classical form again
     * once the peer answers. Both sides count `pqRoots`, the initiator at the seal that minted it.
     */
    @Test
    fun theSealPicksTheVersionFromTheRow() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            val first = checkNotNull(a.seal("COMPACT", scheme = EncEnvelope.VERSION_DM_V3, named = { "NAMED".toByteArray() }))
            assertEquals(EncEnvelope.VERSION_DM_PQ, first.v)
            assertEquals("nonce written empty", 0, first.nonce.size)
            assertTrue("keys written empty", first.keys.isEmpty())
            assertNotNull(first.r?.init?.pq)
            assertEquals(1, a.pqRoots)
            assertEquals("the named layout rode", "NAMED", text(b.open(first)))
            assertEquals(1, b.pqRoots)

            // A compact plaintext with no named layout never seals v4: nothing persisted.
            val before = checkNotNull(a.store.session(b.nodeId)).sendCount
            assertNull(a.seal("COMPACT", scheme = EncEnvelope.VERSION_DM_V3))
            assertEquals(before, checkNotNull(a.store.session(b.nodeId)).sendCount)

            assertEquals("hi", text(a.open(checkNotNull(b.seal("hi")))))
            val after = checkNotNull(a.seal("COMPACT", scheme = EncEnvelope.VERSION_DM_V3, named = { "NAMED".toByteArray() }))
            assertEquals("confirmed: the caller's form again", EncEnvelope.VERSION_DM_V3, after.v)
            assertNull(after.r?.init)
            assertEquals(1, a.pqRoots)
        }

    /**
     * The lock (contract §8, revision 1): toward a locked peer we are not ready toward no classical init is minted (the DM
     * waits while we ask), and no classical reset either; a classical session we already hold keeps sealing.
     */
    @Test
    fun aLockedPeerGetsNoNewClassicalInit() =
        runTest {
            val (a, b) = pair()
            a.locked = true
            assertNull(a.seal("hello"))
            assertNull("nothing persisted", a.store.session(b.nodeId))
            val reset =
                a.sessions.sealResetDm(b.nodeId, b.ik.pub, a.prekey(), "reset".toByteArray(), AAD, T, RatchetSessions.ResetCause.ON_DEMAND)
            assertTrue(reset is ResetSeal.Declined)
            assertNull(a.store.session(b.nodeId))

            // A classical session held before the pin keeps sealing until a re-root goes out.
            a.locked = false
            assertEquals("hello", text(b.open(checkNotNull(a.seal("hello")))))
            assertEquals("hi", text(a.open(checkNotNull(b.seal("hi")))))
            a.locked = true
            val held = checkNotNull(a.seal("still classical"))
            assertEquals(EncEnvelope.VERSION_RATCHET, held.v)
            assertEquals("still classical", text(b.open(held)))
        }

    /**
     * Contract §7, revision 1: a reset toward a ready peer is v4 with `FLAG_RESET` bound, a marker under a post-quantum init
     * is v4 too, and a pending classical init of ours toward a ready peer is re-rooted, never marked. Every reset but the
     * re-root writes `lastUnreadableResetAt` beside `lastResetSentAt`.
     */
    @Test
    fun resetsAndMarkersGoV4UnderAPostQuantumInit() =
        runTest {
            val (a, b) = pair()
            // A pending classical init, then the peer becomes ready: re-rooted, not marked.
            assertNotNull(a.seal("hello"))
            a.ready = true
            val reRooted =
                a.sessions.sealResetDm(
                    b.nodeId,
                    b.ik.pub,
                    a.prekey(),
                    "reset".toByteArray(),
                    AAD,
                    T + 1,
                    RatchetSessions.ResetCause.ON_DEMAND,
                )
            reRooted as ResetSeal.Sealed
            assertTrue("a classical pending init toward a ready peer is re-rooted", reRooted.reRooted)
            assertEquals(EncEnvelope.VERSION_DM_PQ, reRooted.envelope.v)
            assertEquals(RatchetHeader.FLAG_RESET, checkNotNull(reRooted.envelope.r).flags)
            val row = checkNotNull(a.store.session(b.nodeId))
            assertEquals(T + 1, row.lastResetSentAt)
            assertEquals(T + 1, row.lastUnreadableResetAt)
            assertEquals("reset", text(b.open(reRooted.envelope, T + 1)))

            // A fresh pair: our own pending v4 first contact is marked, the marker v4 with its flag bound.
            val (c, d) = pair()
            c.ready = true
            assertNotNull(c.seal("hello"))
            val marker =
                c.sessions.sealResetDm(
                    d.nodeId,
                    d.ik.pub,
                    c.prekey(),
                    "mark".toByteArray(),
                    AAD,
                    T + 1,
                    RatchetSessions.ResetCause.ON_DEMAND,
                )
            marker as ResetSeal.Sealed
            assertFalse(marker.reRooted)
            assertEquals(EncEnvelope.VERSION_DM_PQ, marker.envelope.v)
            assertEquals(RatchetHeader.FLAG_RESET, checkNotNull(marker.envelope.r).flags)
            assertEquals("mark", text(d.open(marker.envelope, T + 1)))
        }

    /**
     * The re-root (contract §9): over a classical session toward a ready peer, a v4 init with `FLAG_RESET`; it stamps
     * `lastResetSentAt` and never `lastUnreadableResetAt`, so the heuristic's 6 h floor stays open; it is owed only once
     * per classical root, and never toward a peer we are not ready toward.
     */
    @Test
    fun aReRootNeverStartsOurOwnUndecryptableFloor() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(checkNotNull(a.seal("hello")))))
            assertEquals("hi", text(a.open(checkNotNull(b.seal("hi")))))
            val notReady = a.sessions.sealPqReRoot(b.nodeId, b.ik.pub, a.prekey(), "pq".toByteArray(), AAD, T + 1)
            assertTrue(notReady is ResetSeal.Declined)

            a.ready = true
            val t = T + 2 * 60_000L
            val sealed = a.sessions.sealPqReRoot(b.nodeId, b.ik.pub, a.prekey(), "pq".toByteArray(), AAD, t)
            sealed as ResetSeal.Sealed
            assertEquals(EncEnvelope.VERSION_DM_PQ, sealed.envelope.v)
            assertEquals(RatchetHeader.FLAG_RESET, checkNotNull(sealed.envelope.r).flags)
            val row = checkNotNull(a.store.session(b.nodeId))
            assertEquals(t, row.lastResetSentAt)
            assertEquals("the re-root starts no undecryptable floor", 0L, row.lastUnreadableResetAt)
            assertTrue(row.rootIsPq)
            assertFalse("the old root drains", row.prevRootIsPq)
            assertTrue(a.sessions.downgradeResetDue(b.nodeId, t))
            listOf("x", "y", "z").forEach { a.sessions.noteUndecryptable(b.nodeId, it, t) }
            assertTrue("three distinct failures still reach a reset", a.sessions.noteUndecryptable(b.nodeId, "w", t))

            assertEquals("pq", text(b.open(sealed.envelope, t)))
            assertTrue(checkNotNull(b.store.session(a.nodeId)).rootIsPq)
            val again = a.sessions.sealPqReRoot(b.nodeId, b.ik.pub, a.prekey(), "pq".toByteArray(), AAD, t + 1)
            assertTrue("a post-quantum root is never re-rooted again", again is ResetSeal.Declined)
        }

    /**
     * The next-seal re-root (contract §9): the seal re-roots first and seals its frame on the new session, in one critical
     * section; the peer opens the re-root and then the frame, which carries the same init.
     */
    @Test
    fun theNextSealReRootsFirstAndSealsOnTheNewSession() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(checkNotNull(a.seal("hello")))))
            assertEquals("hi", text(a.open(checkNotNull(b.seal("hi")))))
            a.ready = true
            val t = T + 2 * 60_000L
            val flooded = mutableListOf<EncEnvelope>()
            val frame = RatchetSessions.PqReRootFrame(AAD, "re-root".toByteArray()) { env, _ -> flooded += env }
            val tagged =
                checkNotNull(
                    a.sessions.sealDmTagged(
                        b.nodeId,
                        b.ik.pub,
                        a.prekey(),
                        "COMPACT".toByteArray(),
                        AAD,
                        t,
                        EncEnvelope.VERSION_DM_V3,
                        named = { "next".toByteArray() },
                        pqReRoot = frame,
                    ),
                )
            val reRoot = checkNotNull(tagged.reRoot)
            assertEquals("handed to the flood before the seal returned", listOf(reRoot), flooded)
            assertEquals(EncEnvelope.VERSION_DM_PQ, reRoot.v)
            assertEquals(EncEnvelope.VERSION_DM_PQ, tagged.envelope.v)
            assertArrayEquals(checkNotNull(reRoot.r?.init).eph, checkNotNull(tagged.envelope.r?.init).eph)
            assertEquals(0, checkNotNull(tagged.envelope.r).flags)
            assertEquals("re-root", text(b.open(reRoot, t)))
            assertEquals("next", text(b.open(tagged.envelope, t)))

            // Its root is post-quantum now: the next seal re-roots nothing.
            val plain = checkNotNull(a.sessions.sealDmTagged(b.nodeId, b.ik.pub, a.prekey(), "x".toByteArray(), AAD, t, pqReRoot = frame))
            assertNull(plain.reRoot)
        }

    /**
     * The kind rule's re-seal (contract §8, revision 1): Alice's classical first contact crosses Bob's post-quantum one;
     * Alice adopts Bob's whatever the ids, and her commit hands the caller the stamp from which to re-seal her DMs.
     */
    @Test
    fun adoptingAPostQuantumInitOverOurClassicalOneHandsTheReSealStamp() =
        runTest {
            val (a, b) = pair()
            b.ready = true
            assertNotNull(a.seal("alice classical", T))
            val fromB = checkNotNull(b.seal("bob pq", T + 5))
            val r = checkNotNull(fromB.r)
            assertTrue(a.sessions.peekOpen(a.nodeId, b.nodeId, b.ik.pub, r, null, fromB.ct, AAD, T + 10) is OpenOutcome.Opened)
            var stamp: Long? = null
            assertTrue(
                a.sessions.commitOpen(a.nodeId, b.nodeId, b.ik.pub, r, null, fromB.ct, AAD, T + 10) { stamp = it.abandonedOwnInitAt },
            )
            assertEquals("the whole window (revision 17)", 0L, stamp)
            assertEquals(1, a.pqRoots)
        }

    /**
     * Contract §7, revision 1, for a restore's re-sends: `REMARK_OWN` and `RESEND_OWN` mark our pending reset while it is
     * classical and the peer not ready (as before), and re-root it v4 once we are ready toward the peer — never a classical
     * marker its lock may refuse — past our pending reset's floor (revision 37's rule 2; inside it they decline, which
     * [aRestoresReMarkOrReSendWaitsOutOurPendingClassicalResetsFloor] pins).
     */
    @Test
    fun aRestoresMarkerReRootsOnceThePeerIsReady() =
        runTest {
            for (cause in listOf(RatchetSessions.ResetCause.REMARK_OWN, RatchetSessions.ResetCause.RESEND_OWN)) {
                val (a, b) = pair()
                val first =
                    a.sessions.sealResetDm(
                        b.nodeId,
                        b.ik.pub,
                        a.prekey(),
                        "reset".toByteArray(),
                        AAD,
                        T,
                        RatchetSessions.ResetCause.AFTER_WIPE,
                    )
                assertEquals(EncEnvelope.VERSION_RATCHET, (first as ResetSeal.Sealed).envelope.v)
                val marked = a.sessions.sealResetDm(b.nodeId, b.ik.pub, a.prekey(), "mark".toByteArray(), AAD, T + 1, cause)
                marked as ResetSeal.Sealed
                assertFalse("$cause: not ready, a classical marker", marked.reRooted)
                assertEquals(EncEnvelope.VERSION_RATCHET, marked.envelope.v)

                a.ready = true
                // Past the floor the marker restarted at T + 1.
                val t2 = T + 1 + RatchetSessions.RESET_REPLACEMENT_MIN_INTERVAL_MS
                val reRooted = a.sessions.sealResetDm(b.nodeId, b.ik.pub, a.prekey(), "pq".toByteArray(), AAD, t2, cause)
                reRooted as ResetSeal.Sealed
                assertTrue("$cause: ready, re-rooted", reRooted.reRooted)
                assertEquals(EncEnvelope.VERSION_DM_PQ, reRooted.envelope.v)
                assertEquals(RatchetHeader.FLAG_RESET, checkNotNull(reRooted.envelope.r).flags)
                assertEquals("pq", text(b.open(reRooted.envelope, t2)))

                val again = a.sessions.sealResetDm(b.nodeId, b.ik.pub, a.prekey(), "again".toByteArray(), AAD, t2 + 1, cause)
                again as ResetSeal.Sealed
                assertFalse("$cause: a post-quantum pending reset is marked again", again.reRooted)
                assertEquals(EncEnvelope.VERSION_DM_PQ, again.envelope.v)
            }
        }

    /**
     * The restore trigger's KEM half (contract §8, revision 1, `PEER_PREKEYS_KEPT`): a pending restore reset is owed a
     * re-root when it is classical toward a ready peer, or when its `kpkid` is the kept count or more behind the pinned one.
     */
    @Test
    fun aRestoreResetIsOwedOnAKemPrekeyPastTheKeptCount() {
        val kept = RatchetSessions.PEER_PREKEYS_KEPT
        val pending =
            RatchetEngine.SessionState(
                peerId = "b",
                confirmed = false,
                weAreInitiator = true,
                root = ByteArray(32),
                establishedAt = T,
                initEphPub = ByteArray(32),
                initPkid = 3,
                lastResetSentAt = T,
            )
        val v4 = pending.copy(initKpkid = 3, initKct = ByteArray(PqCrypto.MLKEM_CT_BYTES))
        assertFalse("classical, not ready: nothing new", RatchetSessions.restoreResetOwed(pending, pinnedPkid = 3))
        assertTrue("classical toward a ready peer", RatchetSessions.restoreResetOwed(pending, pinnedPkid = 3, readyKemId = 3))
        assertFalse("v4 on the pinned kpkid", RatchetSessions.restoreResetOwed(v4, pinnedPkid = 3, readyKemId = 3))
        assertFalse("rotated, still kept", RatchetSessions.restoreResetOwed(v4, pinnedPkid = 3, readyKemId = 3 + kept - 1))
        assertTrue("rotated past retention", RatchetSessions.restoreResetOwed(v4, pinnedPkid = 3, readyKemId = 3 + kept))
        assertFalse("not ready: the KEM half says nothing", RatchetSessions.restoreResetOwed(v4, pinnedPkid = 3))
        assertFalse("confirmed", RatchetSessions.restoreResetOwed(v4.copy(confirmed = true), pinnedPkid = 3, readyKemId = 3 + kept))
        assertEquals(
            RatchetSessions.RestoreReRoot.SEND,
            RatchetSessions.restoreReRoot(v4, 3, T + RatchetSessions.RESTORE_REROOT_FLOOR_MS, 0, readyKemId = 3 + kept),
        )
    }

    /**
     * The stage 3 crypto review: a re-root never lands inside the floor over our own reset still unanswered — it would drop
     * the root that reset's answer and the peer's re-seal ride under. Past the floor it goes.
     */
    @Test
    fun aReRootWaitsOutTheFloorOverOurOwnPendingReset() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(checkNotNull(a.seal("hello")))))
            assertEquals("hi", text(a.open(checkNotNull(b.seal("hi")))))
            val t = T + 10 * 60_000L
            val reset =
                a.sessions.sealResetDm(b.nodeId, b.ik.pub, a.prekey(), "reset".toByteArray(), AAD, t, RatchetSessions.ResetCause.ON_DEMAND)
            assertTrue((reset as ResetSeal.Sealed).reRooted)
            assertEquals(EncEnvelope.VERSION_RATCHET, reset.envelope.v)

            a.ready = true
            val inside = a.sessions.sealPqReRoot(b.nodeId, b.ik.pub, a.prekey(), "pq".toByteArray(), AAD, t + 1)
            assertTrue("inside the floor", inside is ResetSeal.Declined)
            val past =
                a.sessions.sealPqReRoot(
                    b.nodeId,
                    b.ik.pub,
                    a.prekey(),
                    "pq".toByteArray(),
                    AAD,
                    t + RatchetSessions.RESET_REPLACEMENT_MIN_INTERVAL_MS,
                )
            assertEquals(EncEnvelope.VERSION_DM_PQ, (past as ResetSeal.Sealed).envelope.v)
        }

    /** [a]'s reset of [cause] toward its peer at [now]. */
    private suspend fun reset(
        a: Side,
        now: Long,
        cause: RatchetSessions.ResetCause = RatchetSessions.ResetCause.UNREADABLE,
    ): ResetSeal = a.sessions.sealResetDm(a.peer.nodeId, a.peer.ik.pub, a.prekey(), "reset".toByteArray(), AAD, now, cause)

    /**
     * The pqxdh contract §7, revision 37, rule 2: over our own pending classical reset still inside the reset floor, a reset
     * of any cause toward a peer we have since become ready toward is declined until the floor passes, and then re-roots
     * v4. The reset here started from no session, so no previous root is held: the re-root's own floor check
     * ([RatchetSessions.pendingResetInit]) never saw it, and before the fix the "classical while ready" rule re-rooted at
     * once, inside the peer's floor.
     */
    @Test
    fun aResetOverOurPendingClassicalResetWaitsOutItsFloorTowardAReadyPeer() =
        runTest {
            val floor = RatchetSessions.RESET_REPLACEMENT_MIN_INTERVAL_MS
            for (cause in listOf(RatchetSessions.ResetCause.UNREADABLE, RatchetSessions.ResetCause.AFTER_WIPE)) {
                val (a, _) = pair()
                val first = reset(a, T)
                assertEquals(EncEnvelope.VERSION_RATCHET, (first as ResetSeal.Sealed).envelope.v)
                a.ready = true
                assertTrue("$cause inside the floor", reset(a, T + 1, cause) is ResetSeal.Declined)
                val past = reset(a, T + floor, cause)
                past as ResetSeal.Sealed
                assertTrue("$cause past the floor re-roots", past.reRooted)
                assertEquals(EncEnvelope.VERSION_DM_PQ, past.envelope.v)
            }

            val (c, d) = pair()
            assertTrue(reset(c, T) is ResetSeal.Sealed)
            c.ready = true
            val inside = c.sessions.sealPqReRoot(d.nodeId, d.ik.pub, c.prekey(), "pq".toByteArray(), AAD, T + 1)
            assertTrue("a re-root inside the floor: $inside", inside is ResetSeal.Declined)
            val past = c.sessions.sealPqReRoot(d.nodeId, d.ik.pub, c.prekey(), "pq".toByteArray(), AAD, T + floor)
            assertEquals(EncEnvelope.VERSION_DM_PQ, (past as ResetSeal.Sealed).envelope.v)
        }

    /**
     * The pqxdh contract §7, revision 37, rule 2, for a restore's re-mark and re-send (`REMARK_OWN`, `RESEND_OWN`): over our
     * own pending classical reset still inside the reset floor toward a peer we have since become ready toward, each
     * declines, and past the floor re-roots v4. Before the fix both re-rooted at once, inside the peer's floor.
     */
    @Test
    fun aRestoresReMarkOrReSendWaitsOutOurPendingClassicalResetsFloor() =
        runTest {
            val floor = RatchetSessions.RESET_REPLACEMENT_MIN_INTERVAL_MS
            for (cause in listOf(RatchetSessions.ResetCause.REMARK_OWN, RatchetSessions.ResetCause.RESEND_OWN)) {
                val (a, _) = pair()
                assertEquals(EncEnvelope.VERSION_RATCHET, (reset(a, T) as ResetSeal.Sealed).envelope.v)
                a.ready = true
                val inside = reset(a, T + 1, cause)
                assertTrue("$cause inside the floor: $inside", inside is ResetSeal.Declined)
                assertEquals(RatchetSessions.DeclineKind.FLOORED, (inside as ResetSeal.Declined).kind)
                val past = reset(a, T + floor, cause)
                past as ResetSeal.Sealed
                assertTrue("$cause past the floor re-roots", past.reRooted)
                assertEquals(EncEnvelope.VERSION_DM_PQ, past.envelope.v)
            }
        }

    /**
     * Rule 1 stays first (the pqxdh contract §7, revision 37): our own pending v4 reset whose KEM prekey the peer has since
     * superseded is re-rooted at once, inside the floor, since a marker under it may be a frame the peer can no longer
     * decapsulate. The same reset under the still-pinned prekey is declined inside the floor.
     */
    @Test
    fun aSupersededKemPrekeyReRootsOurPendingResetInsideTheFloor() =
        runTest {
            val (a, _) = pair()
            a.ready = true
            val first = reset(a, T)
            assertEquals(EncEnvelope.VERSION_DM_PQ, (first as ResetSeal.Sealed).envelope.v)
            assertTrue("same prekey, inside the floor", reset(a, T + 1) is ResetSeal.Declined)
            a.kemId = 2
            val again = reset(a, T + 2)
            again as ResetSeal.Sealed
            assertTrue("a superseded kpkid re-roots at once", again.reRooted)
            assertEquals(2, checkNotNull(checkNotNull(again.envelope.r).init?.pq).kpkid)
        }

    /**
     * The pqxdh contract §7, revision 42: a re-root takes the floor rule first. A restore's marked first contact (the
     * after-wipe marker over our own pending classical init: stamped past `establishedAt`, no previous root) whose `pkid`
     * the peer has since superseded, toward a peer we have since become ready toward: the re-root is declined FLOORED
     * inside the 60 s replacement floor, since the peer may have adopted the marked init, and past it re-roots, carrying
     * `CTL_SESSION_RESET` (§9's pending classical reset). Before the fix the floor check read [RatchetSessions.pendingResetInit],
     * which needs a previous root and an unmarked stamp, and the superseded prekey re-rooted at once, inside the floor.
     */
    @Test
    fun aReRootOverAMarkedFirstContactUnderASupersededPrekeyWaitsOutTheFloorThenAsks() =
        runTest {
            val floor = RatchetSessions.RESET_REPLACEMENT_MIN_INTERVAL_MS
            val (a, b) = pair()
            assertNotNull(a.seal("first contact"))
            val marked = reset(a, T + 1, RatchetSessions.ResetCause.AFTER_WIPE)
            marked as ResetSeal.Sealed
            assertFalse("not ready: a classical marker", marked.reRooted)
            val row = checkNotNull(a.store.session(b.nodeId))
            assertTrue("marked: stamped past its init", row.lastResetSentAt > row.establishedAt)
            assertNull("a first contact holds no previous root", row.prevRoot)

            a.ready = true
            b.spkIds = setOf(1, 2)
            val rotated = RatchetEngine.PeerPrekey(id = 2, pub = b.spk.pub)
            val inside = a.sessions.sealPqReRoot(b.nodeId, b.ik.pub, rotated, "pq".toByteArray(), AAD, T + 2)
            assertTrue("inside the floor: $inside", inside is ResetSeal.Declined)
            assertEquals(RatchetSessions.DeclineKind.FLOORED, (inside as ResetSeal.Declined).kind)

            val past = a.sessions.sealPqReRoot(b.nodeId, b.ik.pub, rotated, "pq".toByteArray(), AAD, T + 1 + floor)
            past as ResetSeal.Sealed
            assertTrue("past the floor: re-rooted", past.reRooted)
            assertEquals(EncEnvelope.VERSION_DM_PQ, past.envelope.v)
            assertEquals("under the peer's pinned prekey", 2, checkNotNull(past.envelope.r?.init).pkid)
            val opened = b.open(past.envelope, T + 1 + floor) as OpenOutcome.Opened
            assertEquals(
                "over the pending reset: the reset's ask",
                MessageContent.CTL_SESSION_RESET,
                MessageContent.decode(opened.plaintext)?.ctl,
            )
        }

    /**
     * The order's point (the pqxdh contract §7, revision 37): all three rules come before the after-wipe rule, so a restore's
     * mark is never sealed under a classical init toward a ready peer. Over our pending classical first contact it re-roots
     * v4; over our pending classical reset it waits out the floor (above), then re-roots.
     */
    @Test
    fun theAfterWipeMarkIsNeverSealedUnderAClassicalInitTowardAReadyPeer() =
        runTest {
            val (a, _) = pair()
            assertNotNull(a.seal("hello"))
            a.ready = true
            val sealed = reset(a, T + 1, RatchetSessions.ResetCause.AFTER_WIPE)
            sealed as ResetSeal.Sealed
            assertTrue("re-rooted, not marked", sealed.reRooted)
            assertEquals(EncEnvelope.VERSION_DM_PQ, sealed.envelope.v)
        }

    /**
     * The responder waits out the skew (the pqxdh contract §9, revision 11): holding a classical root the peer initiated,
     * whose `establishedAt` is the peer's clock, we re-root only once our clock passes it by `MAX_FUTURE_SKEW_MS`, else the
     * peer would read our init's `at` as stale and keep S0.
     */
    @Test
    fun theResponderReRootsOnlyPastThePeersStampAndTheSkew() =
        runTest {
            val (a, b) = pair()
            val stamp = T + 60 * 60_000L
            assertEquals("hello", text(b.open(checkNotNull(a.seal("hello", now = stamp)), stamp)))
            b.ready = true
            val early =
                b.sessions.sealPqReRoot(
                    a.nodeId,
                    a.ik.pub,
                    b.prekey(),
                    "pq".toByteArray(),
                    AAD,
                    stamp + Protocol.MAX_FUTURE_SKEW_MS,
                )
            assertTrue("inside the skew", early is ResetSeal.Declined)
            val late =
                b.sessions.sealPqReRoot(
                    a.nodeId,
                    a.ik.pub,
                    b.prekey(),
                    "pq".toByteArray(),
                    AAD,
                    stamp + Protocol.MAX_FUTURE_SKEW_MS + 1,
                )
            assertEquals(EncEnvelope.VERSION_DM_PQ, (late as ResetSeal.Sealed).envelope.v)
            assertEquals("pq", text(a.open(late.envelope, stamp + Protocol.MAX_FUTURE_SKEW_MS + 1)))
        }

    /**
     * The threshold-one reset's floor (contract §8): `downgradeResetDue` is shut for [RatchetSessions.RESET_MIN_INTERVAL_MS]
     * after a reset that starts it, and open at its edge.
     */
    @Test
    fun theDowngradeResetFloorEndsAtSixHours() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(checkNotNull(a.seal("hello")))))
            assertEquals("hi", text(a.open(checkNotNull(b.seal("hi")))))
            assertTrue(a.sessions.downgradeResetDue(b.nodeId, T))
            val t = T + 10 * 60_000L
            val reset =
                a.sessions.sealResetDm(b.nodeId, b.ik.pub, a.prekey(), "reset".toByteArray(), AAD, t, RatchetSessions.ResetCause.UNREADABLE)
            assertTrue(reset is ResetSeal.Sealed)
            assertFalse(a.sessions.downgradeResetDue(b.nodeId, t + RatchetSessions.RESET_MIN_INTERVAL_MS - 1))
            assertTrue(a.sessions.downgradeResetDue(b.nodeId, t + RatchetSessions.RESET_MIN_INTERVAL_MS))
        }

    /**
     * The anchored init keeps its X25519 base (the stage 3 rule shared with iOS): once Bob resolved Alice's v4 init, its
     * later `pe = 0` frames open after Bob's KEM prekey rotated out; a v4 init not anchored, with a `kpkid` we no longer
     * hold, still reads EPOCH_GONE — with no session, and over a session held.
     */
    @Test
    fun anAnchoredV4InitOutlivesItsKemPrekeyAndAnUnanchoredOneDoesNot() =
        runTest {
            val (a, b) = pair()
            a.ready = true
            assertEquals("first", text(b.open(checkNotNull(a.seal("first")))))
            b.kemHeld = false
            val later = checkNotNull(a.seal("later"))
            assertNotNull(later.r?.init?.pq)
            assertEquals(0, checkNotNull(later.r).pe)
            assertEquals("anchored: the X25519 base alone", "later", text(b.open(later)))

            val (c, d) = pair()
            c.ready = true
            d.kemHeld = false
            assertTrue("no session", d.open(checkNotNull(c.seal("x"))) is OpenOutcome.Failed && d.store.session(c.nodeId) == null)
            assertEquals(OpenOutcome.Failed.EPOCH_GONE, d.open(checkNotNull(c.seal("y"))))

            // Over a session held: Fiona's own classical first contact, unanswered, and Eve's v4 re-root of it crossing in.
            val (e, f) = pair()
            assertEquals("hello", text(e.open(checkNotNull(f.seal("hello")))))
            e.ready = true
            f.kemHeld = false
            val t = T + 10 * 60_000L
            val reRoot = e.sessions.sealPqReRoot(f.nodeId, f.ik.pub, e.prekey(), "pq".toByteArray(), AAD, t)
            assertNotNull(f.store.session(e.nodeId))
            assertEquals("over a session held", OpenOutcome.Failed.EPOCH_GONE, f.open((reRoot as ResetSeal.Sealed).envelope, t))
        }

    /**
     * The PqKeysLab finding (seed 666697182): a re-root of a live session must leave the old era readable while it drains.
     * Bob's reply, sealed on S0 against Alice's epoch 1 before her re-root reached him, used to fail AEAD for good — the
     * re-root restarted her numbering at 1, re-minting the very key it was based on, and purged her receive chains. Her
     * epochs now number on past the old era's and her receive state stays, so it opens under the draining root; and the
     * new era still works both ways.
     */
    @Test
    fun aFrameSealedOnTheOldRootBeforeTheReRootLandsStillOpens() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(checkNotNull(a.seal("hello")))))
            // Alice holds no receive chain for Bob's epoch yet, so the frame needs her epoch 1 key itself.
            val inFlight = checkNotNull(b.seal("in flight"))
            assertEquals(1, checkNotNull(inFlight.r).pe)
            val oldEpoch = checkNotNull(a.store.session(b.nodeId)).sendEpoch

            a.ready = true
            val t = T + 10 * 60_000L
            val reRoot = a.sessions.sealPqReRoot(b.nodeId, b.ik.pub, a.prekey(), "pq".toByteArray(), AAD, t)
            reRoot as ResetSeal.Sealed
            assertTrue("numbered past the old era", checkNotNull(a.store.session(b.nodeId)).sendEpoch > oldEpoch)
            assertEquals("the old era's frame still opens", "in flight", text(a.open(inFlight, t)))

            assertEquals("pq", text(b.open(reRoot.envelope, t)))
            assertEquals("answer", text(a.open(checkNotNull(b.seal("answer", now = t)), t)))
            assertTrue(checkNotNull(a.store.session(b.nodeId)).confirmed)
            assertEquals("after", text(b.open(checkNotNull(a.seal("after", now = t)), t)))
        }

    /**
     * The stage 3 crypto review's drained case: Alice holds root A at epoch 2, then sends a classical reset B the peer never
     * answers, and past the floor re-roots post-quantum. The slot keeps A (j67x), so the re-root numbers past every epoch
     * she holds — not only B's — and Bob's frame on A, sealed against A's epoch 2, still opens.
     */
    @Test
    fun aReRootOverOurDrainedResetNeverReMintsTheDrainedRootsEpoch() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(checkNotNull(a.seal("hello")))))
            assertEquals("hi", text(a.open(checkNotNull(b.seal("hi")))))
            assertEquals("again", text(b.open(checkNotNull(a.seal("again")))))
            assertEquals(2, checkNotNull(a.store.session(b.nodeId)).sendEpoch)
            val onA = checkNotNull(b.seal("on A against epoch 2"))
            assertEquals(2, checkNotNull(onA.r).pe)

            val t = T + 10 * 60_000L
            val reset =
                a.sessions.sealResetDm(b.nodeId, b.ik.pub, a.prekey(), "reset".toByteArray(), AAD, t, RatchetSessions.ResetCause.ON_DEMAND)
            assertTrue((reset as ResetSeal.Sealed).reRooted)
            a.ready = true
            val reRoot =
                a.sessions.sealPqReRoot(
                    b.nodeId,
                    b.ik.pub,
                    a.prekey(),
                    "pq".toByteArray(),
                    AAD,
                    t + RatchetSessions.RESET_REPLACEMENT_MIN_INTERVAL_MS,
                )
            assertTrue(reRoot is ResetSeal.Sealed)
            assertTrue("past epoch 2", checkNotNull(a.store.session(b.nodeId)).sendEpoch > 2)
            assertEquals("on A against epoch 2", text(a.open(onA, t + RatchetSessions.RESET_REPLACEMENT_MIN_INTERVAL_MS)))
        }

    /**
     * The stage 3 lab (F1): a classical reset toward a peer whose profile carries `CAP_PQ` takes the re-root's bookkeeping.
     * Such a peer may be locked against us and refuse the reset as a downgrade, and then it keeps sealing on the root we
     * replaced, against our old epoch 1. The reset used to restart at 1 — re-minting that very key — and purge our receive
     * chains, so every such frame failed AEAD (`se=2 pe=1`). It now numbers past every epoch we hold and keeps the old era
     * readable. A classical peer keeps ADR 027's restart at 1.
     */
    @Test
    fun aResetTowardAPostQuantumPeerKeepsTheOldEraReadable() =
        runTest {
            val t = T + 10 * 60_000L
            val (a, b) = pair()
            assertEquals("hello", text(b.open(checkNotNull(a.seal("hello")))))
            assertEquals("hi", text(a.open(checkNotNull(b.seal("hi")))))
            val inFlight = checkNotNull(b.seal("in flight"))
            assertEquals(1, checkNotNull(inFlight.r).pe)
            val reset =
                a.sessions.sealResetDm(
                    b.nodeId,
                    b.ik.pub,
                    a.prekey(),
                    "reset".toByteArray(),
                    AAD,
                    t,
                    RatchetSessions.ResetCause.UNREADABLE,
                    pqCapable = true,
                )
            assertTrue((reset as ResetSeal.Sealed).reRooted)
            assertTrue("numbered past the old era", checkNotNull(a.store.session(b.nodeId)).sendEpoch > 1)
            assertEquals("the refused peer's frame on the old root still opens", "in flight", text(a.open(inFlight, t)))

            val (c, d) = pair()
            assertEquals("hello", text(d.open(checkNotNull(c.seal("hello")))))
            assertEquals("hi", text(c.open(checkNotNull(d.seal("hi")))))
            val classical =
                c.sessions.sealResetDm(d.nodeId, d.ik.pub, c.prekey(), "reset".toByteArray(), AAD, t, RatchetSessions.ResetCause.UNREADABLE)
            assertTrue((classical as ResetSeal.Sealed).reRooted)
            assertEquals("a classical peer's reset restarts at 1 (ADR 027)", 1, checkNotNull(c.store.session(d.nodeId)).sendEpoch)
        }

    /**
     * The pqxdh contract §9, F1: the era-keeping reset reads the raw pin, not the keep-set-bound lock. A pinned peer we don't
     * keep, whose profile carries no `CAP_PQ`, may still have locked us and refuse the classical reset; it then keeps
     * sealing on the root we replaced. The reset numbers past the epochs we hold and keeps our receive state, so its frame
     * on the old root still opens. Before the fix the unkept pin read as unlocked, and the reset restarted at 1 and purged.
     */
    @Test
    fun aResetTowardAPinnedPeerWeDontKeepKeepsTheOldEraReadable() =
        runTest {
            val t = T + 10 * 60_000L
            val (a, b) = pair()
            assertEquals("hello", text(b.open(checkNotNull(a.seal("hello")))))
            assertEquals("hi", text(a.open(checkNotNull(b.seal("hi")))))
            val inFlight = checkNotNull(b.seal("in flight"))
            assertEquals(1, checkNotNull(inFlight.r).pe)
            // Pinned, not ready toward, and outside the keep set: not locked, so the classical reset may go.
            a.locked = true
            a.kept = false
            val reset =
                a.sessions.sealResetDm(
                    b.nodeId,
                    b.ik.pub,
                    a.prekey(),
                    "reset".toByteArray(),
                    AAD,
                    t,
                    RatchetSessions.ResetCause.UNREADABLE,
                    pqCapable = false,
                )
            assertTrue((reset as ResetSeal.Sealed).reRooted)
            assertTrue("numbered past the old era", checkNotNull(a.store.session(b.nodeId)).sendEpoch > 1)
            assertEquals("the peer's frame on the old root still opens", "in flight", text(a.open(inFlight, t)))
        }

    /**
     * The stage 3 crypto review: `MeshManager.afterPqPin` sends the owed v4 downgrade reset before a restore's reset, which
     * then declines — the v4 reset already did its job — rather than marking first and flooring the owed one for 6 h.
     */
    @Test
    fun aRestoresResetDeclinesAfterTheOwedPostQuantumReset() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(checkNotNull(a.seal("hello")))))
            assertEquals("hi", text(a.open(checkNotNull(b.seal("hi")))))
            a.ready = true
            val t = T + 10 * 60_000L
            val owed =
                a.sessions.sealResetDm(b.nodeId, b.ik.pub, a.prekey(), "reset".toByteArray(), AAD, t, RatchetSessions.ResetCause.UNREADABLE)
            assertTrue((owed as ResetSeal.Sealed).reRooted)
            assertTrue(checkNotNull(a.store.session(b.nodeId)).rootIsPq)
            val restore =
                a.sessions.sealResetDm(
                    b.nodeId,
                    b.ik.pub,
                    a.prekey(),
                    "restore".toByteArray(),
                    AAD,
                    t + 1,
                    RatchetSessions.ResetCause.AFTER_WIPE,
                )
            assertEquals("a reset already went since the restore", (restore as ResetSeal.Declined).reason)
        }

    /**
     * F2 (revision 26): only an abandoned **classical** init of ours re-sends the ticks that rode it. Both sides re-root at
     * once and cross; Bob (the larger id) loses his own v4 re-root to Alice's. The crossing still re-seals his window, but
     * names no abandoned root: Alice reads his losing v4 init's frames through the v4 remnant read.
     */
    @Test
    fun aLostCrossingOverOurOwnV4ReRootNamesNoAbandonedRoot() =
        runTest {
            val (a, b) = pair()
            assertEquals("hello", text(b.open(checkNotNull(a.seal("hello")))))
            assertEquals("hi", text(a.open(checkNotNull(b.seal("hi")))))
            a.ready = true
            b.ready = true
            val t = T + 10 * 60_000L
            val ours = b.sessions.sealPqReRoot(a.nodeId, a.ik.pub, b.prekey(), "b".toByteArray(), AAD, t)
            assertTrue(ours is ResetSeal.Sealed)
            val theirs = a.sessions.sealPqReRoot(b.nodeId, b.ik.pub, a.prekey(), "a".toByteArray(), AAD, t) as ResetSeal.Sealed
            val env = theirs.envelope
            var under: RatchetSessions.OpenedUnder? = null
            assertTrue(
                b.sessions.commitOpen(b.nodeId, a.nodeId, a.ik.pub, checkNotNull(env.r), null, env.ct, AAD, t + 1) { under = it },
            )
            val opened = checkNotNull(under)
            assertNotNull("the crossing re-seals the window", opened.abandonedOwnInitAt)
            assertNull("but a v4 init of ours names no root to re-ack", opened.abandonedOwnRootTag)
        }

    /**
     * The pqxdh contract §8 (A): a re-root over our own pending classical reset carries the reset's ask (`CTL_SESSION_RESET`)
     * and re-seals our window; over our own pending classical first contact it carries `CTL_PQ_ROOT` and re-seals; over a
     * confirmed session it does neither.
     */
    @Test
    fun aReRootOverOurPendingClassicalInitAsksAndReSeals() =
        runTest {
            val pq = MessageContent(body = "", ctl = MessageContent.CTL_PQ_ROOT).encode()
            val t = T + 10 * 60_000L

            val (a, b) = pair()
            assertTrue(
                a.sessions.sealResetDm(b.nodeId, b.ik.pub, a.prekey(), "reset".toByteArray(), AAD, T, RatchetSessions.ResetCause.ON_DEMAND)
                    is ResetSeal.Sealed,
            )
            a.ready = true
            val resetTag = a.sessions.rootTagFor(b.nodeId)
            val overReset = a.sessions.sealPqReRoot(b.nodeId, b.ik.pub, a.prekey(), pq, AAD, t) as ResetSeal.Sealed
            assertTrue(overReset.reSealsWindow)
            assertEquals("names the init it abandoned", resetTag, overReset.abandonedRootTag)
            val asked = b.open(overReset.envelope, t) as OpenOutcome.Opened
            assertEquals(MessageContent.CTL_SESSION_RESET, MessageContent.decode(asked.plaintext)?.ctl)

            val (c, d) = pair()
            assertNotNull(c.seal("first contact"))
            c.ready = true
            val overFirst = c.sessions.sealPqReRoot(d.nodeId, d.ik.pub, c.prekey(), pq, AAD, t) as ResetSeal.Sealed
            assertTrue(overFirst.reSealsWindow)
            val rooted = d.open(overFirst.envelope, t) as OpenOutcome.Opened
            assertEquals(MessageContent.CTL_PQ_ROOT, MessageContent.decode(rooted.plaintext)?.ctl)

            val (e, f) = pair()
            assertEquals("hello", text(f.open(checkNotNull(e.seal("hello")))))
            assertEquals("hi", text(e.open(checkNotNull(f.seal("hi")))))
            e.ready = true
            val overConfirmed = e.sessions.sealPqReRoot(f.nodeId, f.ik.pub, e.prekey(), pq, AAD, t) as ResetSeal.Sealed
            assertFalse(overConfirmed.reSealsWindow)
            assertNull(overConfirmed.abandonedRootTag)
            val plain = f.open(overConfirmed.envelope, t) as OpenOutcome.Opened
            assertEquals(MessageContent.CTL_PQ_ROOT, MessageContent.decode(plain.plaintext)?.ctl)
        }

    private companion object {
        const val T = 1_700_000_000_000L
        val AAD = "id|sender|1700000000000|thread".toByteArray()
    }
}

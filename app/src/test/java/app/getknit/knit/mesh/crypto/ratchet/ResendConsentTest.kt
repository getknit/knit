package app.getknit.knit.mesh.crypto.ratchet

import androidx.room3.Room
import androidx.room3.withWriteTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.KnitDatabase
import app.getknit.knit.data.ratchet.RatchetRepository
import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine.OpenOutcome
import app.getknit.knit.mesh.crypto.ratchet.set.SendContext
import app.getknit.knit.mesh.crypto.ratchet.set.SessionEvent
import app.getknit.knit.mesh.crypto.ratchet.set.SessionSet
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.RatchetHeader
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A re-send toward a set peer outside the keep set whose start would be flagged (the session-set contract §6, revisions 46
 * and 168): the declaration can't be minted without consent, so the re-send waits unsealed and nothing is minted, sealed or
 * flooded. Once the peer is back in the keep set, the next re-send declares in a frame of its own and the pair settles on
 * it. Since revision 175 a standing's declared session stays the send candidate, so the start is flagged only while a
 * declaration is owed with nothing to seal under: here a state loss's, as a restore leaves it.
 *
 * Covered on the facade, not in `mesh/lab`: no re-send reaches this seal toward a peer outside the keep set there. A peer
 * we have an unacked DM to is accepted (we authored in its thread), so only `blockedNodeIds` takes it out of the keep
 * set, and every re-send's rows skip such a peer (`unackedToReseal`, `stillOwedAtStart`) and every run, pass and wait
 * toward one ends on `resendReadiness` GONE before a batch seals. What remains is `blockedNodeIds` moving between that
 * read and the seal's own read of the keep set, which this pins.
 *
 * Two real session services over Room's SQL, as `RatchetSessionsSetTest`, with its harness cut down to this case.
 */
@RunWith(AndroidJUnit4::class)
class ResendConsentTest {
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

        /** Whether the peer is in our keep set: `blockedNodeIds`, or a request we never accepted, takes it out. */
        var kept = true
        var clock = T
        val logs = mutableListOf<String>()
        lateinit var peer: Side

        val transactor =
            object : SessionTransactor {
                override suspend fun <T> transact(block: suspend () -> T): T = db.withWriteTransaction { block() }
            }

        // Both phones post-quantum and ready toward each other, so each pin is locked and binds to the keep set.
        val sessions =
            RatchetSessions(
                store = store,
                transact = transactor,
                log = { logs += it },
                dhIdentityPriv = { ik.priv },
                spkPrivFor = {
                    when (it) {
                        1 -> spk.priv
                        2 -> spk2.priv
                        else -> null
                    }
                },
                kemSeedFor = { if (it == 1) kemSeed.copyOf() else null },
                pqPeer = { _ ->
                    RatchetSessions.PqPeer(locked = true, kem = RatchetEngine.PeerKemPrekey(1, PqCrypto.mlKemPublicKey(peer.kemSeed)))
                },
                pqKept = { kept },
                peerSpkId = { 1 },
                exportsSet = { it },
                pqOn = { true },
                stampClock = { clock },
            )

        fun prekey() = RatchetEngine.PeerPrekey(id = 1, pub = peer.spk.pub)

        suspend fun record() = store.loadSet(peer.nodeId)

        /** A first send of frame [frameId] at [now]: no declaration frame handed in. */
        suspend fun send(
            text: String,
            now: Long,
            frameId: String = "f-$text",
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

        /**
         * A re-send of frame [frameId] at [now] (revision 168): its seal hands [declarationId]'s frame for a declaration of
         * its own, whose flood lands in [flooded]. [prekey] is the peer's prekey as pinned now.
         */
        @Suppress("LongParameterList") // the re-send's frame, its declaration's and the pin
        suspend fun resend(
            text: String,
            now: Long,
            frameId: String,
            declarationId: String,
            flooded: MutableList<Pair<EncEnvelope, Long>>,
            prekey: RatchetEngine.PeerPrekey,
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
                        flooded += env to at
                    },
            )
        }

        /** A frame of the peer's, opened and committed on its own stamp. */
        suspend fun openAt(
            env: EncEnvelope,
            now: Long,
            sentAt: Long,
        ) {
            val r = checkNotNull(env.r)
            val nonce = env.nonce.takeIf { env.v == EncEnvelope.VERSION_RATCHET }
            val peeked = sessions.peekOpen(nodeId, peer.nodeId, peer.ik.pub, r, nonce, env.ct, AAD, now, sentAt)
            assertTrue("opens", peeked is OpenOutcome.Opened)
            assertTrue(sessions.commitOpen(nodeId, peer.nodeId, peer.ik.pub, r, nonce, env.ct, AAD, now, sentAt) {})
        }
    }

    @After
    fun tearDown() = sides.forEach { it.db.close() }

    /** Both sides' first set sessions, exchanged and confirmed. */
    private suspend fun converged(): Pair<Side, Side> {
        val a = Side("aaaaaaaa")
        val b = Side("bbbbbbbb")
        a.peer = b
        b.peer = a
        sides += a
        sides += b
        a.send("hello", T).let { b.openAt(it.envelope, T, it.sentAt) }
        b.send("back", T + 1).let { a.openAt(it.envelope, T + 1, it.sentAt) }
        return a to b
    }

    /**
     * Revision 168 with revision 46's consent, on revision 175's premise: [a]'s DM went out, then her set lost its state (the
     * core's `Wiped`, as a restore leaves it: a state loss owed, nothing declared yet) and the peer left her keep set. Her
     * re-send's start would be the state loss's declaration, so revision 169's consent fold withholds it before `DeclareFirst`
     * (`SetSealer.withheldByConsent`): the re-send waits unsealed and never reaches the declaration's own frame. Nothing is
     * minted, declared, sealed or flooded. Back in the keep set, the next re-send declares in a frame of its own, the peer
     * adds it and opens the re-send, and the pair sends under one session.
     */
    @Test
    fun aReSendTowardAPeerOutsideTheKeepSetWaitsWithNothingMinted() =
        runTest {
            val (a, b) = converged()
            val at = T + HOUR
            a.clock = at
            a.send("dm", at, "dm1")
            val stored = checkNotNull(a.record())
            val wiped = SessionSet.step(stored.set, SessionEvent.Wiped(at), SendContext(peerSpk = 1, peerKem = 1, readyPq = true)).set
            a.store.storeSet(b.nodeId, SessionSetRecord(wiped, emptyMap(), stored.enteredAt))
            assertTrue("a state loss owed", checkNotNull(a.record()).set.owesStateLoss)

            // Out of the keep set: consent withholds the re-send's flagged start before DeclareFirst, so it waits.
            a.kept = false
            a.logs.clear()
            val flooded = mutableListOf<Pair<EncEnvelope, Long>>()
            val waited = a.resend("dm", at + HOUR, "dm1", "x1", flooded, prekey = a.prekey())
            assertNull("the re-send waits unsealed", waited)
            assertTrue("no declaration frame flooded", flooded.isEmpty())
            // Part of the oracle: these two log lines are what tells consent's withhold apart from DeclareFirst here. With
            // the fold off the re-send reaches DeclareFirst, whose mint consent then refuses, and nothing else differs: the
            // facade's seal answers null either way, floods nothing and mints nothing. "declaring first in a frame of its own"
            // is `SetSealer.seal`'s log, "declared a loss" `RatchetSessions`' log of a seal that declared; the kept half below
            // asserts the first one positively, so rewording it turns this case red rather than blind.
            assertTrue(
                "the seal never reached the declaration's own frame: ${a.logs}",
                a.logs.none { it.contains("declaring first in a frame of its own") || it.contains("declared a loss") },
            )
            val after = checkNotNull(a.record()).set
            assertTrue("still owed, nothing declared", after.owesStateLoss)
            assertTrue("no session minted", after.sessions.isEmpty())
            assertTrue("no anchor for a declaration of the re-send's", a.sessions.ownPendingDeclarations().none { it.frameId == "x1" })

            // Back in the keep set: the next re-send declares in a frame of its own, and the pair settles on it.
            a.kept = true
            a.logs.clear()
            val resent = checkNotNull(a.resend("dm", at + HOUR + MINUTE, "dm1", "x2", flooded, prekey = a.prekey()))
            assertTrue("declared first: ${a.logs}", a.logs.any { it.contains("declaring first in a frame of its own") })
            val (declaration, stamp) = flooded.single()
            val init = checkNotNull(declaration.r?.init) { "the declaration carries the new init" }
            assertNotNull("a v4 init", init.pq)
            assertEquals("flagged", RatchetHeader.FLAG_RESET, checkNotNull(declaration.r).flags and RatchetHeader.FLAG_RESET)
            assertArrayEquals("the re-send rides it", init.eph, checkNotNull(resent.envelope.r?.init).eph)
            val declaredNow = checkNotNull(checkNotNull(a.record()).set.declared)
            val now = at + HOUR + MINUTE
            b.openAt(declaration, now, stamp)
            assertNotNull("b added the new declaration", checkNotNull(b.store.loadSet(a.nodeId)).set.session(declaredNow))
            b.openAt(resent.envelope, now, resent.sentAt)
            b.send("after", now + MINUTE).let { a.openAt(it.envelope, now + MINUTE, it.sentAt) }
            assertNull("a's declaration is answered", checkNotNull(a.record()).set.declared)
            assertEquals("one session", a.sessions.rootTagFor(b.nodeId), b.sessions.rootTagFor(a.nodeId))
        }

    private companion object {
        const val T = 1_700_000_000_000L
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        val AAD = "id|sender|1700000000000|thread".toByteArray()
    }
}

package app.getknit.knit.mesh.crypto.ratchet

import app.getknit.knit.mesh.crypto.pq.PqCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine.OpenOutcome
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The post-quantum half of the epoch-ratchet state machine (crypto scheme v4, ADR 2026-11.d97g, the pqxdh contract §6 and
 * §8), driven through a two-party harness like `RatchetEngineTest`'s, whose sides also hold KEM prekeys and decapsulate as
 * `RatchetSessions.contextFor` does: one secret per open, a missing `kpkid` read as a missing prekey. Covers the v4
 * establish and confirm through the encapsulation seam, the bad headers, the races and the v4 remnant read, and the
 * held-roots-only read of an admitted peer's init (the session-set contract §1, revisions 58 and 60). The lock and the kind
 * rule went with §9 (revision 57).
 */
class RatchetEnginePqTest {
    private val engine = RatchetEngine()

    private class Frame(
        val header: RatchetEngine.FrameHeader,
        val nonce: ByteArray?,
        val ct: ByteArray,
    )

    private inner class Side(
        val nodeId: String,
    ) {
        val ik = RatchetCrypto.generateKeyPair()
        val spk = RatchetCrypto.generateKeyPair()
        val spkId = 1

        /** KEM prekeys by `kpkid`, as `IdentityKeyStore` keeps them: seeds. */
        val kemSeeds = mutableMapOf(1 to PqCrypto.mlKemNewSeed())
        var kemId = 1

        /** Whether this side reads the peer's inits under the roots held only (`OpenContext.heldRootsOnly`, set-contract rev 58). */
        var heldRootsOnly = false

        var session: RatchetEngine.SessionState? = null
        val localEpochs = mutableMapOf<Int, RatchetEngine.LocalEpoch>()
        val recvEpochs = mutableMapOf<Pair<Int, Long>, RatchetEngine.RecvEpoch>()
        val skipped = mutableMapOf<Triple<Int, Int, Long>, RatchetEngine.SkippedKey>()
        lateinit var peer: Side
        var lastDelta: RatchetEngine.OpenDelta? = null

        fun kemPrekey() = RatchetEngine.PeerKemPrekey(peer.kemId, PqCrypto.mlKemPublicKey(peer.kemSeeds.getValue(peer.kemId)))

        fun initiate(
            now: Long,
            pq: Boolean = true,
        ) {
            val initiation =
                engine.initiate(
                    peer.nodeId,
                    ik.priv,
                    peer.ik.pub,
                    RatchetEngine.PeerPrekey(peer.spkId, peer.spk.pub),
                    now,
                    if (pq) kemPrekey() else null,
                )
            session = initiation.session
            localEpochs[initiation.epoch.epoch] = initiation.epoch
        }

        /** A reset or re-root of ours, as `RatchetSessions.reRoot` mints it: the old root draining, our numbering restarted. */
        fun reRoot(
            now: Long,
            pq: Boolean = true,
        ): Frame {
            val old = session
            initiate(now, pq)
            session =
                checkNotNull(session).copy(
                    prevRoot = old?.root,
                    prevRootWeAreInitiator = old?.weAreInitiator ?: false,
                    prevRootIsPq = old?.rootIsPq ?: false,
                    prevRootExpiresAt = if (old != null) now + RatchetEngine.PREV_ROOT_TTL_MS else 0L,
                    lastResetSentAt = now,
                )
            recvEpochs.clear()
            skipped.clear()
            return seal("re-root", now, flags = FLAG_RESET)
        }

        fun seal(
            plain: String,
            now: Long,
            flags: Int = 0,
        ): Frame {
            val result = checkNotNull(engine.seal(checkNotNull(session), plain.toByteArray(), AAD, peer.spk.pub, now, flags = flags))
            session = result.session
            result.newLocalEpoch?.let { localEpochs[it.epoch] = it }
            return Frame(result.header, result.nonce, result.ct)
        }

        fun open(
            frame: Frame,
            now: Long,
            resetRequested: Boolean = frame.header.flags and FLAG_RESET != 0,
            sealedSinceLostRace: Boolean = false,
        ): OpenOutcome {
            val init = frame.header.init
            val kemSecret = init?.pq?.let { pq -> kemSeeds[pq.kpkid]?.let { PqCrypto.mlKemDecapsulate(it, pq.kct) } }
            val ctx =
                RatchetEngine.OpenContext(
                    selfNodeId = nodeId,
                    peerId = peer.nodeId,
                    session = session,
                    recvEpochs = recvEpochs.values.filter { it.epoch == frame.header.se },
                    skippedMsgKeys = skipped.values.filter { it.epoch == frame.header.se && it.idx == frame.header.n },
                    ownBasePriv = localEpochs[frame.header.pe]?.priv,
                    ownIkPriv = ik.priv,
                    peerIkPub = peer.ik.pub,
                    spkPrivForInit = init?.takeIf { it.pq == null || kemSecret != null }?.let { spk.priv },
                    kemSecretForInit = kemSecret,
                    heldRootsOnly = heldRootsOnly,
                    resetRequested = resetRequested,
                    sealedSinceLostRace = sealedSinceLostRace,
                )
            val outcome = engine.open(ctx, frame.header, frame.nonce, frame.ct, AAD, now)
            if (outcome is OpenOutcome.Opened) apply(outcome.delta, frame.header)
            return outcome
        }

        private fun apply(
            delta: RatchetEngine.OpenDelta,
            header: RatchetEngine.FrameHeader,
        ) {
            lastDelta = delta
            if (delta.purgePeerRecvState) {
                recvEpochs.keys.removeAll { it.second != delta.keepRecvTag }
                skipped.keys.removeAll { it.third != delta.keepRecvTag }
            }
            session = delta.session
            delta.recvEpoch?.let { recvEpochs[it.epoch to it.rootTag] = it }
            delta.skippedInserts.forEach { skipped[Triple(it.epoch, it.idx, it.rootTag)] = it }
            delta.consumedSkippedTag?.let { skipped.remove(Triple(header.se, header.n, it)) }
        }
    }

    private fun pair(
        firstId: String = "aaaaaaaa",
        secondId: String = "bbbbbbbb",
    ): Pair<Side, Side> {
        val a = Side(firstId)
        val b = Side(secondId)
        a.peer = b
        b.peer = a
        return a to b
    }

    private fun text(outcome: OpenOutcome): String = String((outcome as OpenOutcome.Opened).plaintext)

    /** A confirmed classical session, Alice the initiator: the state every pair is in before it re-roots. */
    private fun classicalPair(): Pair<Side, Side> {
        val (a, b) = pair()
        a.initiate(T, pq = false)
        assertEquals("hello", text(b.open(a.seal("hello", T), T)))
        assertEquals("hi", text(a.open(b.seal("hi", T), T)))
        assertTrue(checkNotNull(a.session).confirmed)
        return a to b
    }

    /**
     * Contract §6: a v4 init's frames bind the 140-byte header and derive their nonce until the session confirms, and the
     * confirmed session's frames are classical again, under the post-quantum root. The responder's open records the root as
     * post-quantum and counts it ([RatchetEngine.OpenDelta.adoptedPqRoot]); the answer confirms the initiator and drops the
     * init's KEM half from the row.
     */
    @Test
    fun aV4InitEstablishesAndConfirmsThroughTheEncapsulationSeam() {
        val (a, b) = pair()
        a.initiate(T)
        val sa = checkNotNull(a.session)
        assertTrue(sa.rootIsPq)
        assertEquals(1, sa.initKpkid)
        assertEquals(PqCrypto.MLKEM_CT_BYTES, checkNotNull(sa.initKct).size)
        assertTrue(RatchetEngine.sealsV4(sa))

        val first = a.seal("hello", T)
        assertNull("v4 derives its nonce", first.nonce)
        assertNotNull("v4 carries the init's KEM half", first.header.init?.pq)
        assertEquals("hello", text(b.open(first, T)))
        assertTrue("the responder holds a post-quantum root", checkNotNull(b.session).rootIsPq)
        assertTrue("and counts it", checkNotNull(b.lastDelta).adoptedPqRoot)
        assertArrayEquals(sa.root, checkNotNull(b.session).root)

        // A second frame of the same init is an anchored re-serve, never a second establish.
        assertEquals("again", text(b.open(a.seal("again", T), T)))
        assertFalse("an init already resolved is never counted again", checkNotNull(b.lastDelta).adoptedPqRoot)

        val answer = b.seal("hi", T)
        assertNull("the responder's frames carry no init", answer.header.init)
        assertEquals("hi", text(a.open(answer, T)))
        val confirmed = checkNotNull(a.session)
        assertTrue(confirmed.confirmed)
        assertTrue(confirmed.rootIsPq)
        assertNull("the init's KEM half goes with its ephemeral", confirmed.initKct)
        assertNull(confirmed.initKpkid)
        assertFalse(RatchetEngine.sealsV4(confirmed))

        val after = a.seal("classical form now", T, flags = 0)
        assertNull("confirmed: no init rides", after.header.init)
        assertNotNull("and the v2 form carries its nonce again", after.nonce)
        assertEquals("classical form now", text(b.open(after, T)))
    }

    /** An unknown `kpkid` takes the missing-prekey path (contract §6), exactly as an unknown `pkid`: EPOCH_GONE, no session. */
    @Test
    fun anUnknownKpkidIsAMissingPrekey() {
        val (a, b) = pair()
        b.kemSeeds[2] = PqCrypto.mlKemNewSeed()
        b.kemId = 2
        a.initiate(T)
        val frame = a.seal("hello", T)
        b.kemSeeds.remove(2)
        assertSame(OpenOutcome.Failed.EPOCH_GONE, b.open(frame, T))
        assertNull(b.session)
    }

    /**
     * The bad headers (contract §6, revision 7), refused before any key work: a `kpkid` below 1, a `kct` that isn't 1,568
     * bytes, and a KEM half beside a carried nonce (a v2 frame carrying `pq`).
     */
    @Test
    fun aMalformedKemHalfIsABadHeader() {
        val (a, b) = pair()
        a.initiate(T)
        val frame = a.seal("hello", T)
        val init = checkNotNull(frame.header.init)
        val pq = checkNotNull(init.pq)

        fun withPq(
            kpkid: Int,
            kct: ByteArray,
        ) = Frame(
            RatchetEngine.FrameHeader(
                frame.header.se,
                frame.header.ek,
                frame.header.pe,
                frame.header.n,
                RatchetEngine.InitPayload(init.eph, init.pkid, init.at, RatchetEngine.PqInitPayload(kpkid, kct)),
                frame.header.flags,
            ),
            frame.nonce,
            frame.ct,
        )
        assertSame(OpenOutcome.Failed.BAD_HEADER, b.open(withPq(0, pq.kct), T))
        assertSame(OpenOutcome.Failed.BAD_HEADER, b.open(withPq(1, pq.kct.copyOf(PqCrypto.MLKEM_CT_BYTES - 1)), T))
        assertSame(OpenOutcome.Failed.BAD_HEADER, b.open(Frame(frame.header, ByteArray(12), frame.ct), T))
        assertNull("nothing established", b.session)
        assertEquals("the frame itself still opens", "hello", text(b.open(frame, T)))
    }

    /** A tampered `kct` decapsulates to another secret (implicit rejection) and fails the AEAD like any AEAD_FAIL (§6). */
    @Test
    fun aTamperedKctFailsTheAead() {
        val (a, b) = pair()
        a.initiate(T)
        val frame = a.seal("hello", T)
        val init = checkNotNull(frame.header.init)
        val kct = checkNotNull(init.pq).kct.copyOf().also { it[100] = (it[100] + 1).toByte() }
        val tampered =
            Frame(
                RatchetEngine.FrameHeader(
                    frame.header.se,
                    frame.header.ek,
                    frame.header.pe,
                    frame.header.n,
                    RatchetEngine.InitPayload(init.eph, init.pkid, init.at, RatchetEngine.PqInitPayload(1, kct)),
                ),
                null,
                frame.ct,
            )
        assertSame(OpenOutcome.Failed.AEAD_FAIL, b.open(tampered, T))
        assertNull(b.session)
    }

    /** Between two post-quantum inits the smaller id wins, as ever (contract §8); rule C stands, and no re-seal is owed. */
    @Test
    fun twoPostQuantumInitsRaceByTheSmallerId() {
        val (a, b) = pair()
        a.initiate(T)
        b.initiate(T)
        val fromA = a.seal("from alice", T)
        val fromB = b.seal("from bob", T)
        assertEquals("from alice", text(b.open(fromA, T + 1)))
        val sb = checkNotNull(b.session)
        assertFalse("bob, the larger id, adopts", sb.weAreInitiator)
        assertTrue(sb.rootIsPq)
        assertTrue(sb.prevRootIsPq)
        assertEquals("rule C keeps his own init", T, sb.prevRootOwnInitAt)
        assertNull(checkNotNull(b.lastDelta).abandonedOwnInitAt)
        assertEquals("from bob", text(a.open(fromB, T + 1)))
        assertTrue(checkNotNull(a.session).weAreInitiator)
    }

    /**
     * The v4 remnant read (contract §8, revision 1): two re-roots of one classical session cross. Bob, the larger id,
     * adopts Alice's and answers; the answer confirms Alice before Bob's own re-root and the message he sealed behind it
     * arrive. Alice never resolved Bob's init, so his message is a race remnant, read by decapsulating its `kct`.
     */
    @Test
    fun aMessageOnTheLargerIdsOwnReRootSurvivesACrossingThroughTheRemnantRead() {
        val (a, b) = classicalPair()
        val t = T + 10 * 60_000L
        val reRootA = a.reRoot(t)
        val reRootB = b.reRoot(t + 1_000)
        val messageB = b.seal("sealed on bob's own re-root", t + 1_000)
        val laterB = b.seal("a second on bob's own re-root", t + 1_500)

        assertEquals("re-root", text(b.open(reRootA, t + 2_000)))
        assertFalse("bob adopted alice's", checkNotNull(b.session).weAreInitiator)
        assertEquals("ack", text(a.open(b.seal("ack", t + 3_000), t + 3_000)))
        val sa = checkNotNull(a.session)
        assertTrue(sa.confirmed)
        assertTrue(sa.rootIsPq)

        assertEquals("sealed on bob's own re-root", text(a.open(messageB, t + 4_000)))
        val after = checkNotNull(a.session)
        assertArrayEquals("read-only: nothing moved", sa.root, after.root)
        assertTrue(after.confirmed)
        assertNull("and nothing anchored", after.peerInitEphPub)
        assertNotNull(reRootB.header.init?.pq)
        assertEquals("a second on bob's own re-root", text(a.open(laterB, t + 6_000)))
        assertArrayEquals("read-only still", sa.root, checkNotNull(a.session).root)
    }

    /**
     * The crossing re-seal (the pqxdh contract §8, revision 11): Alice's at-once re-root and Bob's next-seal re-root of one
     * classical session cross. Each race — Bob's lost, Alice's won — drops S0 from the slot, so an S0 DM in flight on
     * either side opens nowhere; both opens hand the caller the whole re-seal window (0), and the re-sealed copies land.
     */
    @Test
    fun crossingReRootsHandBackTheirLastDayAndTheReSealsLand() {
        val (a, b) = classicalPair()
        val t = T + 10 * 60_000L
        val s0FromA = a.seal("s0 from alice", t)
        val s0FromB = b.seal("s0 from bob", t)
        val reRootA = a.reRoot(t + 1_000)
        val reRootB = b.reRoot(t + 1_000)

        assertEquals("re-root", text(b.open(reRootA, t + 2_000)))
        assertFalse("bob lost the race", checkNotNull(b.session).weAreInitiator)
        assertEquals("lost over his own re-root: re-seal the window", 0L, checkNotNull(b.lastDelta).abandonedOwnInitAt)
        assertEquals("re-root", text(a.open(reRootB, t + 2_000)))
        assertTrue("alice kept hers", checkNotNull(a.session).weAreInitiator)
        assertEquals("won over her own re-root: re-seal the window too", 0L, checkNotNull(a.lastDelta).abandonedOwnInitAt)

        assertFalse("S0 left both slots", b.open(s0FromA, t + 3_000) is OpenOutcome.Opened)
        assertFalse(a.open(s0FromB, t + 3_000) is OpenOutcome.Opened)
        assertEquals("s0 from alice", text(b.open(a.seal("s0 from alice", t + 4_000), t + 4_000)))
        assertEquals("s0 from bob", text(a.open(b.seal("s0 from bob", t + 4_000), t + 4_000)))
    }

    /**
     * The lose branch re-seals whatever the previous-root slot holds (the pqxdh contract §8, revision 37): Bob's own
     * pending re-root has outlived its 48 h drain, so its slot is expired, and no peer init is anchored. Alice's crossing
     * re-root wins by id; Bob's open still hands back the whole window, which the caller re-seals under the adopted root,
     * and a DM so re-sealed lands at Alice.
     */
    @Test
    fun aLossOverOurOwnPendingReRootPastItsDrainStillReSealsTheWindow() {
        val (a, b) = classicalPair()
        val t = T + 10 * 60_000L
        b.reRoot(t)
        val late = t + RatchetEngine.PREV_ROOT_TTL_MS + 60_000L
        val reRootA = a.reRoot(late)
        assertEquals("re-root", text(b.open(reRootA, late + 1_000)))
        assertFalse("bob lost the race", checkNotNull(b.session).weAreInitiator)
        assertEquals("the whole window, the slot expired", 0L, checkNotNull(b.lastDelta).abandonedOwnInitAt)
        assertEquals("re-sealed", text(a.open(b.seal("re-sealed", late + 2_000), late + 2_000)))
    }

    /**
     * The pqxdh contract §8, revision 40: a same-kind race lost over our own **marked** first contact (a restore's
     * after-wipe marker under a pending classical init: `lastResetSentAt` past `establishedAt`, no previous root) re-seals
     * the window, as §9's pending classical reset. Before it, only a re-root or reset stamped at its own init counted.
     */
    @Test
    fun aSameKindLossOverOurOwnMarkedFirstContactReSealsTheWindow() {
        val (a, b) = pair()
        val t = T + 10 * 60_000L
        b.initiate(t, pq = false)
        b.session = checkNotNull(b.session).copy(lastResetSentAt = t + 1)
        a.initiate(t + 2, pq = false)
        assertEquals("hello", text(b.open(a.seal("hello", t + 2), t + 3)))
        assertFalse("bob lost the race by id", checkNotNull(b.session).weAreInitiator)
        assertEquals("the whole window", 0L, checkNotNull(b.lastDelta).abandonedOwnInitAt)
    }

    /**
     * The crossing re-seal fires once (the stage 3 crypto follow-up): after a keep-branch race, Alice's slot holds Bob's
     * root, not S0, and the anchor is set, so a second distinct crossing init hands back no re-seal.
     */
    @Test
    fun aSecondCrossingInitAfterAKeepBranchRaceHandsBackNoReSeal() {
        val (a, b) = classicalPair()
        val t = T + 10 * 60_000L
        a.reRoot(t)
        val first = b.reRoot(t + 1_000)
        val second = b.reRoot(t + 2_000)
        assertEquals("re-root", text(a.open(first, t + 3_000)))
        assertEquals(0L, checkNotNull(a.lastDelta).abandonedOwnInitAt)
        assertEquals("re-root", text(a.open(second, t + 4_000)))
        assertNull("no second re-seal", checkNotNull(a.lastDelta).abandonedOwnInitAt)
    }

    /**
     * The session set's held roots only (contract §1, revisions 58 and 60): an admitted peer's init that reaches FSR §7
     * unsigned, or with its entry failed, never replaces the root. Bob's classical reset reads `NO_SESSION` for Alice, and
     * her session is as it was; the same frame read without the flag replaces it, as a classical pair's unsigned path does.
     */
    @Test
    fun aHeldRootsOnlyInitNeverReplacesTheRoot() {
        val (a, b) = classicalPair()
        val t = T + 10 * 60_000L
        val reset = b.reRoot(t, pq = false)
        val before = checkNotNull(a.session)
        a.heldRootsOnly = true
        assertEquals(OpenOutcome.Failed.NO_SESSION, a.open(reset, t))
        assertArrayEquals("the root stands", before.root, checkNotNull(a.session).root)

        a.heldRootsOnly = false
        assertEquals("re-root", text(a.open(reset, t)))
        assertFalse("a classical pair's reset replaces", before.root.contentEquals(checkNotNull(a.session).root))
    }

    /** Held roots only, with no session held: an init establishes nothing and reads `NO_SESSION`, whatever prekey it names. */
    @Test
    fun aHeldRootsOnlyInitEstablishesNothing() {
        val (a, b) = pair()
        a.initiate(T, pq = false)
        b.heldRootsOnly = true
        assertEquals(OpenOutcome.Failed.NO_SESSION, b.open(a.seal("hello", T), T))
        assertNull(b.session)
    }

    /**
     * Held roots only, in a race: Bob's own unconfirmed reset stands against Alice's crossing classical reset, which races
     * nothing, and the root Bob replaced still drains.
     */
    @Test
    fun aHeldRootsOnlyInitRacesNothing() {
        val (a, b) = classicalPair()
        val t = T + 10 * 60_000L
        val bobs = checkNotNull(b.session)
        b.reRoot(t, pq = false)
        val crossing = a.reRoot(t + 1_000, pq = false)
        b.heldRootsOnly = true
        assertEquals(OpenOutcome.Failed.NO_SESSION, b.open(crossing, t + 2_000))
        assertTrue("bob's own init stands", checkNotNull(b.session).weAreInitiator)
        assertFalse(checkNotNull(b.session).confirmed)
        assertArrayEquals("the previous root still drains", bobs.root, checkNotNull(b.session).prevRoot)
    }

    private companion object {
        const val T = 1_700_000_000_000L
        const val FLAG_RESET = 0x1
        val AAD = "id|sender|1700000000000|thread".toByteArray()
    }
}

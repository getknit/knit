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
 * establish and confirm through the encapsulation seam, the bad headers, the lock, the kind rule in a race and the v4
 * remnant read.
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

        /** Whether this side holds the peer's post-quantum pin (`OpenContext.peerLocked`). */
        var locked = false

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
                    peerLocked = locked,
                    resetRequested = resetRequested,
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

    /**
     * The lock (contract §8): a classical init from a peer whose post-quantum key is pinned never establishes a session,
     * never replaces a post-quantum root, and never races ours — DOWNGRADE_REFUSED, nothing changed — while a classical
     * session we already answered keeps opening, anchored frames included.
     */
    @Test
    fun aClassicalInitNeverEstablishesOrReplacesAPostQuantumRootFromALockedPeer() {
        // Establish.
        val (a, b) = pair()
        b.locked = true
        a.initiate(T, pq = false)
        assertSame(OpenOutcome.Failed.DOWNGRADE_REFUSED, b.open(a.seal("classical", T), T))
        assertNull(b.session)

        // Replace: Bob holds a post-quantum root with Alice; her classical reset never replaces it.
        a.session = null
        a.initiate(T)
        assertEquals("pq", text(b.open(a.seal("pq", T), T)))
        val held = checkNotNull(b.session)
        val reset = a.reRoot(T + 2 * 60_000L, pq = false)
        assertSame(OpenOutcome.Failed.DOWNGRADE_REFUSED, b.open(reset, T + 2 * 60_000L))
        assertArrayEquals("the post-quantum root stands", held.root, checkNotNull(b.session).root)

        // Race: both hold an unanswered init of their own; Alice's classical one never races Bob's post-quantum one. Her
        // unflagged frame is read read-only (F4, revisions 22 and 25): delivered, never adopted, the root and slot untouched.
        val (c, d) = pair()
        d.locked = true
        c.initiate(T, pq = false)
        d.initiate(T)
        val dRoot = checkNotNull(d.session).root
        assertEquals("crossing", text(d.open(c.seal("crossing", T), T)))
        assertArrayEquals(dRoot, checkNotNull(d.session).root)
        assertNull("no slot taken by the read-only root", d.session?.prevRoot)
    }

    /**
     * The verdict order (the stage 3 crypto review): a late race loser's classical frame Alice already read as a remnant,
     * re-served after she pinned Bob, is her own delivered history — DUPLICATE, never a downgrade that buys a reset.
     */
    @Test
    fun aRemnantAlreadyReadReServedAfterThePinIsADuplicate() {
        val (a, b) = pair()
        a.initiate(T, pq = false)
        b.initiate(T + 5, pq = false)
        val late = b.seal("bob's own first contact", T + 5)
        assertEquals("from alice", text(b.open(a.seal("from alice", T), T + 10)))
        assertEquals("answer", text(a.open(b.seal("answer", T + 20), T + 20)))
        assertTrue(checkNotNull(a.session).confirmed)
        assertEquals("bob's own first contact", text(a.open(late, T + 30)))

        a.locked = true
        assertSame(OpenOutcome.Failed.DUPLICATE, a.open(late, T + 40))
    }

    /**
     * The lock's replace site alone (contract §8): over a *classical* root — which revision 10's "never over a post-quantum
     * root" does not reach — a locked peer's classical reset is refused and the root stands.
     */
    @Test
    fun aLockedPeersClassicalResetNeverReplacesAClassicalRoot() {
        val (a, b) = classicalPair()
        b.locked = true
        val held = checkNotNull(b.session)
        assertFalse(held.rootIsPq)
        assertSame(OpenOutcome.Failed.DOWNGRADE_REFUSED, b.open(a.reRoot(T + 2 * 60_000L, pq = false), T + 2 * 60_000L))
        assertArrayEquals(held.root, checkNotNull(b.session).root)
    }

    /**
     * The anchor carve-out (contract §8): a classical init the locked side already answered — Alice unconfirmed, so her
     * frames still carry it — keeps opening after the pin, through the idempotence anchor.
     */
    @Test
    fun anAnsweredClassicalInitStillOpensThroughTheAnchorUnderTheLock() {
        val (a, b) = pair()
        a.initiate(T, pq = false)
        assertEquals("hello", text(b.open(a.seal("hello", T), T)))
        b.locked = true
        val anchored = a.seal("anchored", T + 1)
        assertNotNull("the frame still carries Alice's init", anchored.header.init)
        assertEquals("anchored", text(b.open(anchored, T + 1)))
    }

    /** The lock sits past the anchor (contract §8): a classical session the locked side already answered still opens. */
    @Test
    fun aClassicalSessionAlreadyAnsweredStillOpensUnderTheLock() {
        val (a, b) = classicalPair()
        b.locked = true
        assertEquals("still readable", "after the pin", text(b.open(a.seal("after the pin", T + 1), T + 1)))
        assertEquals("both ways", "back", text(a.open(b.seal("back", T + 1), T + 1)))
        assertFalse(checkNotNull(b.session).rootIsPq)
    }

    /**
     * The kind rule (contract §8): a post-quantum init beats a classical one whatever the ids. Alice holds the smaller id
     * and a classical init, Bob a post-quantum one: both end on Bob's root. Alice adopts it, gives up rule C on her
     * classical init (moving back to it would be a downgrade), counts the root and owes the re-seal of her whole unacked
     * window ([RatchetEngine.OpenDelta.abandonedOwnInitAt] = 0, revision 17); Bob keeps his own and reads Alice's frame
     * read-only.
     */
    @Test
    fun aPostQuantumInitWinsARaceWhateverTheIds() {
        val (a, b) = pair()
        a.initiate(T, pq = false)
        b.initiate(T + 5)
        val fromA = a.seal("alice classical", T)
        val fromB = b.seal("bob pq", T + 5)

        assertEquals("bob pq", text(a.open(fromB, T + 10)))
        val sa = checkNotNull(a.session)
        assertFalse(sa.weAreInitiator)
        assertTrue(sa.rootIsPq)
        assertFalse(sa.prevRootIsPq)
        assertNull("rule C is off for a race lost by kind", sa.prevRootOwnInitAt)
        val delta = checkNotNull(a.lastDelta)
        assertTrue(delta.adoptedPqRoot)
        assertEquals("the whole window, never from her init's stamp (revision 17)", 0L, delta.abandonedOwnInitAt)

        assertEquals("bob keeps his own and reads hers read-only", "alice classical", text(b.open(fromA, T + 10)))
        val sb = checkNotNull(b.session)
        assertTrue(sb.weAreInitiator)
        assertTrue(sb.rootIsPq)
        assertFalse(sb.prevRootIsPq)
        assertArrayEquals(sa.root, sb.root)

        // Alice answers under Bob's root and Bob confirms.
        assertEquals("answer", text(b.open(a.seal("answer", T + 20), T + 20)))
        assertTrue(checkNotNull(b.session).confirmed)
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
        // Bob's own flagged re-root, arriving last, is the crossing's other half: rule C (ADR 2026-10.4mjm) settles that
        // one, as for two classical resets; `SessionLabTest` owes the pair's convergence (stage 4).
        assertNotNull(reRootB.header.init?.pq)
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
     * The lose branch re-seals whatever the anchor (the stage 3 crypto follow-up): our classical reset keeps a classical
     * crossing init (the window re-sealed into our classical root, the anchor set), then the peer re-roots v4 and we lose
     * by kind. The open hands back the whole window again (the re-seal itself is `RatchetSessions`' caller's), and both
     * sides now share the adopted root.
     */
    @Test
    fun aKindLossAfterAKeepBranchRaceReSealsTheWindowAgain() {
        val (a, b) = classicalPair()
        val t = T + 10 * 60_000L
        a.seal("before the reset", t)
        a.reRoot(t + 1_000, pq = false)
        val classical = b.reRoot(t + 2_000, pq = false)
        assertEquals("re-root", text(a.open(classical, t + 3_000)))
        assertTrue("alice kept hers by id", checkNotNull(a.session).weAreInitiator)
        assertEquals(0L, checkNotNull(a.lastDelta).abandonedOwnInitAt)

        val pq = b.reRoot(t + 4_000)
        assertEquals("re-root", text(a.open(pq, t + 5_000)))
        assertFalse("lost by kind", checkNotNull(a.session).weAreInitiator)
        assertEquals("the window again, whatever the anchor", 0L, checkNotNull(a.lastDelta).abandonedOwnInitAt)
        assertEquals(
            "both sides now share the adopted root",
            "before the reset",
            text(
                b.open(
                    a.seal("before the reset", t + 6_000),
                    t + 6_000,
                ),
            ),
        )
        assertTrue(checkNotNull(b.session).rootIsPq)
    }

    /**
     * The remnant guard reads the kind first, then the ids (the rule shared with iOS): Bob, the larger id, wins by kind
     * with his v4 init over Alice's classical one. Alice's answer reaches him first, so he confirms; her classical opener
     * then opens read-only under her losing root — never adopted, nothing recorded, no refusal — though her id is smaller.
     */
    @Test
    fun aClassicalOpenerThatLostByKindIsReadAsARemnantWhateverTheIds() {
        val (a, b) = pair()
        b.initiate(T)
        a.initiate(T + 5, pq = false)
        val fromB = b.seal("bob pq", T)
        val opener = a.seal("alice's opener", T + 5)

        assertEquals("bob pq", text(a.open(fromB, T + 10)))
        assertFalse("alice adopted by kind", checkNotNull(a.session).weAreInitiator)
        assertEquals("answer", text(b.open(a.seal("answer", T + 20), T + 20)))
        val held = checkNotNull(b.session)
        assertTrue(held.confirmed)
        assertNull("bob never resolved her init", held.peerInitEphPub)

        assertEquals("alice's opener", text(b.open(opener, T + 30)))
        val after = checkNotNull(b.session)
        assertArrayEquals("read-only", held.root, after.root)
        assertNull("nothing anchored", after.peerInitEphPub)
        assertFalse(checkNotNull(b.lastDelta).adoptedPqRoot)
    }

    private companion object {
        const val T = 1_700_000_000_000L
        const val FLAG_RESET = 0x1
        val AAD = "id|sender|1700000000000|thread".toByteArray()
    }
}

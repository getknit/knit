package app.getknit.knit.data

import app.getknit.knit.data.ratchet.RatchetRecvEpochEntity
import app.getknit.knit.data.ratchet.RatchetRepository
import app.getknit.knit.data.ratchet.RatchetSkippedKeyEntity
import app.getknit.knit.data.ratchet.SessionSetLocalEpochEntity
import app.getknit.knit.mesh.crypto.ratchet.RatchetCrypto
import app.getknit.knit.mesh.crypto.ratchet.RatchetEngine
import app.getknit.knit.mesh.crypto.ratchet.SessionKeys
import app.getknit.knit.mesh.crypto.ratchet.SessionSetRecord
import app.getknit.knit.mesh.crypto.ratchet.StampMark
import app.getknit.knit.mesh.crypto.ratchet.set.DropReason
import app.getknit.knit.mesh.crypto.ratchet.set.DroppedId
import app.getknit.knit.mesh.crypto.ratchet.set.FrameStamp
import app.getknit.knit.mesh.crypto.ratchet.set.IdStamp
import app.getknit.knit.mesh.crypto.ratchet.set.Kind
import app.getknit.knit.mesh.crypto.ratchet.set.LossCause
import app.getknit.knit.mesh.crypto.ratchet.set.PeerSessions
import app.getknit.knit.mesh.crypto.ratchet.set.Prekeys
import app.getknit.knit.mesh.crypto.ratchet.set.ResealRefund
import app.getknit.knit.mesh.crypto.ratchet.set.Session
import app.getknit.knit.mesh.crypto.ratchet.set.SessionId
import app.getknit.knit.mesh.crypto.ratchet.set.SessionState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * [RatchetRepository] as the session set's store ([app.getknit.knit.mesh.crypto.ratchet.SessionSetStore], ADR
 * 2026-12.p57z, contract §10) over the real Room SQL: a peer's record survives a store and a load whole (revision 31),
 * a session that leaves takes its state with it, the dropped list keeps the order its entries joined (revision 30),
 * and §2's retention (revisions 21 and 23) ages a set session's epochs from their supersession while classical rows
 * keep their rule.
 */
@Suppress("LargeClass") // the set store over real SQL, one case per stored rule
class SessionSetRepositoryTest : RoomDbTest() {
    private val repo by lazy { RatchetRepository(db.ratchetDao(), clock = { NOW }) }

    @Test
    fun aRecordWithEveryFieldSetSurvivesStoreThenLoadUnchanged() =
        runTest {
            val record = fullRecord()
            // A field the core gains fails here until the fixture sets it, and then the round trip until it persists.
            assertEveryFieldSet(record.set, PeerSessions.EMPTY)
            // `openUncounted` is set and cleared inside one frame's commit, so it is never stored (revision 123).
            assertEveryFieldSet(record.set.sessions[0], bareSession(SID_B), unstored = setOf("openUncounted"))
            assertEveryFieldSet(record.keys.getValue(SID_A), SessionKeys(root = ByteArray(32), confirmed = false))

            repo.storeSet(PEER, record)

            assertEquals(record, repo.loadSet(PEER))
            assertEquals(listOf(PEER), repo.setPeerIds())
        }

    /**
     * A pending refund row with no record time (`pendingRefundAt` null) reads its row's `updatedAt` as the time, and the
     * time then persists through a store and a load.
     */
    @Test
    fun aPendingRefundWithNoRecordTimeReadsTheRowsUpdatedAt() =
        runTest {
            repo.storeSet(PEER, fullRecord())
            val row = checkNotNull(db.ratchetDao().setPeer(PEER))
            db.ratchetDao().upsertSetPeer(row.copy(pendingRefund = true, pendingRefundTag = 42L, pendingRefundAt = null, updatedAt = 77L))
            val loaded = checkNotNull(repo.loadSet(PEER))
            assertEquals(ResealRefund(lossSessionTag = 42L, recordedAt = 77L), loaded.set.pendingRefund)
            repo.storeSet(PEER, loaded)
            assertEquals(loaded, repo.loadSet(PEER))
        }

    /**
     * Revision 167: the re-seal's due time lives in the column the deferral flag held, so the schema doesn't move. 0 reads as
     * no due time, and a row written before it, holding 1 for "a loss's re-seal waits for its minute", reads as that run,
     * due a minute after its stamp; an armed run's due time round-trips as itself.
     */
    @Test
    fun theReSealsDueTimeReadsTheOldDeferralFlagAsTheLossesRun() =
        runTest {
            repo.storeSet(PEER, fullRecord())
            val row = checkNotNull(db.ratchetDao().setPeer(PEER))
            db.ratchetDao().upsertSetPeer(row.copy(resealAt = 500L, resealDueAt = 1L))
            val legacy = checkNotNull(repo.loadSet(PEER)).set
            assertEquals(500L + 60_000L, legacy.resealDueAt)
            assertTrue("the loss's deferred run", legacy.resealDeferred)
            db.ratchetDao().upsertSetPeer(row.copy(resealAt = 500L, resealDueAt = 0L))
            assertNull(checkNotNull(repo.loadSet(PEER)).set.resealDueAt)
            val armed =
                checkNotNull(repo.loadSet(PEER)).let {
                    SessionSetRecord(it.set.copy(resealDueAt = 9_000L), it.keys, it.enteredAt, it.resealGeneration)
                }
            repo.storeSet(PEER, armed)
            assertEquals(9_000L, checkNotNull(repo.loadSet(PEER)).set.resealDueAt)
            assertFalse(checkNotNull(repo.loadSet(PEER)).set.resealDeferred)
        }

    /**
     * Revision 68 §4: the owed sealed-again ✓✓ ids are kept beside the record, never in it, so storing the record again
     * leaves them as they are; a peer outside the set keeps none.
     */
    @Test
    fun owedReAnswersOutliveARecordStoredAgain() =
        runTest {
            repo.storeReAnswersOwed(PEER, listOf("not-in-set"))
            assertTrue("a peer outside the set keeps none", repo.reAnswersOwed().isEmpty())
            val record = fullRecord()
            repo.storeSet(PEER, record)
            repo.storeReAnswersOwed(PEER, listOf("dm-1", "dm-2"))
            repo.storeSet(PEER, record)
            assertEquals(mapOf(PEER to listOf("dm-1", "dm-2")), repo.reAnswersOwed())
            assertEquals("the record is unchanged", record, repo.loadSet(PEER))
            repo.storeReAnswersOwed(PEER, emptyList())
            assertTrue(repo.reAnswersOwed().isEmpty())
        }

    /**
     * Revision 147 §8: the stamp source's mark is kept beside the record, so storing the record again leaves it as it is;
     * a peer outside the set keeps none, and the mark goes with the record.
     */
    @Test
    fun theStampMarkOutlivesARecordStoredAgainAndGoesWithThePeer() =
        runTest {
            repo.storeStampMark(PEER, StampMark(NOW + 1, NOW))
            assertNull("a peer outside the set keeps none", repo.stampMark(PEER))
            val record = fullRecord()
            repo.storeSet(PEER, record)
            assertNull("a new record has none until a seal draws", repo.stampMark(PEER))
            repo.storeStampMark(PEER, StampMark(NOW + 1, NOW))
            repo.storeSet(PEER, record)
            assertEquals(StampMark(NOW + 1, NOW), repo.stampMark(PEER))
            assertEquals("the record is unchanged", record, repo.loadSet(PEER))
            repo.deletePeer(PEER)
            assertNull(repo.stampMark(PEER))
        }

    /**
     * The session-set contract §11, revisions 153 and 154: the declaration's own frame id survives the record stored again
     * and a reload of the store; the next declaration's replaces it, and it goes with the peer.
     */
    @Test
    fun theDeclarationFrameIdOutlivesARecordStoredAgainAndAReload() =
        runTest {
            val record = fullRecord()
            repo.storeSet(PEER, record)
            assertNull("none before a declaration", repo.declarationFrame(PEER, SID_A))
            repo.storeDeclarationFrame(PEER, SID_A, "f1")
            repo.storeSet(PEER, record)
            assertEquals("f1", repo.declarationFrame(PEER, SID_A))
            val reloaded = RatchetRepository(db.ratchetDao(), clock = { NOW })
            assertEquals("a restart reads it back", "f1", reloaded.declarationFrame(PEER, SID_A))
            assertNull("none for another session", repo.declarationFrame(PEER, SID_B))
            repo.storeDeclarationFrame(PEER, SID_B, "g1")
            assertEquals("the next declaration's replaces it", "g1", repo.declarationFrame(PEER, SID_B))
            assertNull(repo.declarationFrame(PEER, SID_A))
            repo.deletePeer(PEER)
            assertNull(repo.declarationFrame(PEER, SID_B))
        }

    @Test
    fun aPeerOutsideTheSetHasNoRecord() =
        runTest {
            assertNull(repo.loadSet(PEER))
            assertTrue(repo.setPeerIds().isEmpty())
        }

    @Test
    fun theKeysMustNameExactlyTheHeldSessions() =
        runTest {
            val set = PeerSessions(sessions = listOf(bareSession(SID_A), bareSession(SID_B)))
            val refused = runCatching { repo.storeSet(PEER, SessionSetRecord(set, mapOf(SID_A to keys(1)), NOW)) }
            assertTrue(refused.exceptionOrNull() is IllegalArgumentException)
            assertNull("nothing is written", repo.loadSet(PEER))
        }

    /**
     * Revision 34: a session that leaves the set takes everything it owns, its keys, its local epochs, and its root's
     * receive chains and skipped keys under every fingerprint; only its id stays, in the dropped list. The tag comes
     * from the stored root, never `Session.rootTag`, which is null here.
     */
    @Test
    fun aSessionThatLeavesTakesEverythingItOwns() =
        runTest {
            val a = bareSession(SID_A)
            val b = bareSession(SID_B)
            repo.storeSet(PEER, record(listOf(a, b)))
            repo.insertSetLocalEpoch(PEER, SID_A, epoch(1, NOW))
            repo.insertSetLocalEpoch(PEER, SID_B, epoch(1, NOW))
            listOf(tagOf(SID_A), tagOf(SID_B)).forEach { tag -> openOnce(tag) }
            openOnce(tagOf(SID_B), ek = EK_NEW) // a second era's rows under B's root

            val dropped = DroppedId(SID_B, NOW, DropReason.CAP)
            repo.storeSet(PEER, record(listOf(a), dropped = listOf(dropped)))

            val loaded = checkNotNull(repo.loadSet(PEER))
            assertEquals(listOf(SID_A), loaded.set.sessions.map { it.id })
            assertEquals(listOf(dropped), loaded.set.dropped)
            assertNotNull(repo.setLocalEpochPriv(PEER, SID_A, 1))
            assertNull(repo.setLocalEpochPriv(PEER, SID_B, 1))
            assertEquals(listOf(tagOf(SID_A)), repo.recvEpochs(PEER, 1).map { it.rootTag })
            assertEquals(listOf(tagOf(SID_A)), repo.skippedKeys(PEER, 1, 0).map { it.rootTag })
        }

    /** The crypto-reviewer's lock-order note: a session and the epochs minted with it commit in one write. */
    @Test
    fun aStoreCarriesTheEpochsMintedWithItsSessionsAndRefusesAnEpochOfNone() =
        runTest {
            repo.storeSet(PEER, record(listOf(bareSession(SID_A))), mapOf(SID_A to listOf(epoch(1, NOW), epoch(2, NOW))))
            assertNotNull(repo.setLocalEpochPriv(PEER, SID_A, 2))

            val unheld = runCatching { repo.insertSetLocalEpoch(PEER, SID_B, epoch(1, NOW)) }
            assertTrue(unheld.exceptionOrNull() is IllegalArgumentException)
            val stray = runCatching { repo.storeSet(PEER, record(listOf(bareSession(SID_A))), mapOf(SID_B to listOf(epoch(1, NOW)))) }
            assertTrue(stray.exceptionOrNull() is IllegalArgumentException)
            assertNull(repo.setLocalEpochPriv(PEER, SID_B, 1))
        }

    /** §10's copy ranks the copied epochs by their classical mint time, whatever order they come in (revision 34). */
    @Test
    fun aBulkCopyRanksEpochsByTheirMintTime() =
        runTest {
            holdSession(SID_A)
            repo.insertSetLocalEpochs(PEER, SID_A, listOf(epoch(3, NOW - DAY), epoch(16, NOW - 3 * DAY), epoch(2, NOW - 2 * DAY)))
            repo.insertSetLocalEpoch(PEER, SID_A, epoch(4, NOW)) // a fresh mint after the copy

            assertEquals(listOf(4, 3, 2, 16), repo.debugSetLocalEpochs(PEER).map { it.epoch })
        }

    /** security-reviewer: neither type prints a key byte. */
    @Test
    fun theKeyTypesPrintNoKeyMaterial() {
        val fill = 0x5a.toByte()
        val keys =
            SessionKeys(
                root = ByteArray(32) { fill },
                confirmed = true,
                initEphPub = ByteArray(32) { fill },
                initKct = ByteArray(32) { fill },
                peerInitEphPub = ByteArray(32) { fill },
                peerBasePub = ByteArray(32) { fill },
                sendEpochPub = ByteArray(32) { fill },
                sendChainKey = ByteArray(32) { fill },
                sendEpochExport = ByteArray(32) { fill },
            )
        val record = SessionSetRecord(PeerSessions(sessions = listOf(bareSession(SID_C))), mapOf(SID_C to keys), NOW)
        for (text in listOf(keys.toString(), record.toString())) {
            for (form in listOf("5a5a", "5A5A", "90, 90", "90,90", "WlpaWl")) {
                assertTrue("\"$text\" carries $form", form !in text)
            }
        }
    }

    /** Revision 30: the cap evicts the first entry to join, so the list's order survives a reload whatever the clock. */
    @Test
    fun theDroppedListKeepsTheOrderItsEntriesJoinedNotTheirClock() =
        runTest {
            val first = DroppedId(SID_B, NOW, DropReason.AGE)
            val second = DroppedId(SID_C, NOW - DAY, DropReason.CAP) // our clock stepped back between the two drops
            val third = DroppedId(SID_D, NOW - 2 * DAY, DropReason.EXPIRED)
            repo.storeSet(PEER, record(listOf(bareSession(SID_A)), dropped = listOf(first, second, third)))
            assertEquals(listOf(first, second, third), checkNotNull(repo.loadSet(PEER)).set.dropped)

            // What `LeaveRules.remember` hands back once the cap evicts: the first out, the newest last.
            val fourth = DroppedId(SID_E, NOW - 3 * DAY, DropReason.AGE)
            repo.storeSet(PEER, record(listOf(bareSession(SID_A)), dropped = listOf(second, third, fourth)))
            assertEquals(listOf(second, third, fourth), checkNotNull(repo.loadSet(PEER)).set.dropped)
        }

    @Test
    fun theNewestThreeOfASessionSurviveTheirSupersessionAndTheHardTtl() =
        runTest {
            holdSession(SID_A)
            (1..4).forEach { repo.insertSetLocalEpoch(PEER, SID_A, epoch(it, NOW - 40 * DAY)) }
            repo.markSetLocalEpochsSuperseded(PEER, SID_A, sealedAgainst = 4, now = NOW - 10 * DAY)

            repo.sweep(NOW)

            assertNull("outside the newest three, superseded and past the hard TTL", repo.setLocalEpochPriv(PEER, SID_A, 1))
            (2..4).forEach { assertNotNull("one of the newest three: $it", repo.setLocalEpochPriv(PEER, SID_A, it)) }
        }

    /** §2, revision 21: 48 h from the supersession, not from the mint (iOS's seed 196 under the mint rule). */
    @Test
    fun anOlderEpochRetires48HoursAfterItsSupersessionNotItsMint() =
        runTest {
            holdSession(SID_A)
            // Minted ten days ago, after which the pair was quiet: the classical rule would retire 1 and 2 at once.
            (1..5).forEach { repo.insertSetLocalEpoch(PEER, SID_A, epoch(it, NOW - 10 * DAY)) }
            // The peer's first frame sealed against epoch 2 opens now: only epoch 1 is superseded.
            repo.markSetLocalEpochsSuperseded(PEER, SID_A, sealedAgainst = 2, now = NOW)

            repo.sweep(NOW + 47 * HOUR)
            assertNotNull("47 h after its supersession", repo.setLocalEpochPriv(PEER, SID_A, 1))

            repo.sweep(NOW + 48 * HOUR)
            assertNull("48 h after its supersession", repo.setLocalEpochPriv(PEER, SID_A, 1))
            assertNotNull("never superseded, ten days from its mint", repo.setLocalEpochPriv(PEER, SID_A, 2))
        }

    /** §2, revision 23: the 30-day hard TTL runs from the mint, outside the newest three, superseded or not. */
    @Test
    fun theHardTtlRunsFromTheMint() =
        runTest {
            holdSession(SID_A)
            repo.insertSetLocalEpoch(PEER, SID_A, epoch(1, NOW - 30 * DAY))
            repo.insertSetLocalEpoch(PEER, SID_A, epoch(2, NOW - 30 * DAY + 1))
            (3..5).forEach { repo.insertSetLocalEpoch(PEER, SID_A, epoch(it, NOW)) }

            repo.sweep(NOW)

            assertNull(repo.setLocalEpochPriv(PEER, SID_A, 1))
            assertNotNull("a millisecond short of 30 days", repo.setLocalEpochPriv(PEER, SID_A, 2))
        }

    /** §2, revision 21: the cap of 16 is per session, so a peer with two sessions may hold more than 16 in all. */
    @Test
    fun theCapOf16AppliesPerSession() =
        runTest {
            holdSession(SID_A, SID_B)
            (1..20).forEach { repo.insertSetLocalEpoch(PEER, SID_A, epoch(it, NOW)) }
            (1..10).forEach { repo.insertSetLocalEpoch(PEER, SID_B, epoch(it, NOW)) }

            repo.sweep(NOW)

            (1..4).forEach { assertNull("past A's cap: $it", repo.setLocalEpochPriv(PEER, SID_A, it)) }
            (5..20).forEach { assertNotNull("within A's cap: $it", repo.setLocalEpochPriv(PEER, SID_A, it)) }
            (1..10).forEach { assertNotNull("B is under its own cap: $it", repo.setLocalEpochPriv(PEER, SID_B, it)) }
        }

    /**
     * The supersession follows this phone's mint order, never the epoch number or the clock, and the first stamp stands.
     * A §10 entry may copy a dead era's high-numbered epochs into a session (contract §10), and a clock stepped back
     * mints a newer epoch with an older `createdAt`.
     */
    @Test
    fun supersessionFollowsTheMintOrderAndTheFirstStampStands() =
        runTest {
            holdSession(SID_A, SID_B)
            repo.insertSetLocalEpoch(PEER, SID_A, epoch(15, NOW))
            repo.insertSetLocalEpoch(PEER, SID_A, epoch(16, NOW))
            repo.insertSetLocalEpoch(PEER, SID_A, epoch(1, NOW - DAY)) // the clock stepped back
            repo.insertSetLocalEpoch(PEER, SID_A, epoch(2, NOW - DAY))
            repo.insertSetLocalEpoch(PEER, SID_B, epoch(1, NOW - 2 * DAY))

            repo.markSetLocalEpochsSuperseded(PEER, SID_A, sealedAgainst = 2, now = NOW)
            repo.markSetLocalEpochsSuperseded(PEER, SID_A, sealedAgainst = 2, now = NOW + HOUR)
            repo.markSetLocalEpochsSuperseded(PEER, SID_A, sealedAgainst = 9, now = NOW + HOUR) // not held: stamps nothing

            val stamps = repo.debugSetLocalEpochs(PEER).associate { (it.sessionId to it.epoch) to it.supersededAt }
            assertEquals(NOW, stamps[SID_A to 15])
            assertEquals(NOW, stamps[SID_A to 16])
            assertEquals(NOW, stamps[SID_A to 1])
            assertNull("the epoch the frame was sealed against", stamps[SID_A to 2])
            assertNull("another session's epochs", stamps[SID_B to 1])
        }

    /** ADR 027: a re-minted number's live key wins, as the newest mint, with no supersession stamp. */
    @Test
    fun reMintingANumberReplacesItsKeyAsTheNewestMint() =
        runTest {
            holdSession(SID_A)
            (1..3).forEach { repo.insertSetLocalEpoch(PEER, SID_A, epoch(it, NOW)) }
            repo.markSetLocalEpochsSuperseded(PEER, SID_A, sealedAgainst = 3, now = NOW)
            repo.insertSetLocalEpoch(PEER, SID_A, RatchetEngine.LocalEpoch(1, ByteArray(32) { 9 }, ByteArray(32), NOW))

            assertArrayEquals(ByteArray(32) { 9 }, repo.setLocalEpochPriv(PEER, SID_A, 1))
            val newest = repo.debugSetLocalEpochs(PEER).first()
            assertEquals(1, newest.epoch)
            assertNull(newest.supersededAt)
        }

    @Test
    fun theEpochsOfASessionNoLongerHeldGoOnTheSweep() =
        runTest {
            holdSession(SID_A, SID_B)
            repo.insertSetLocalEpoch(PEER, SID_A, epoch(1, NOW))
            repo.insertSetLocalEpoch(PEER, SID_B, epoch(1, NOW))
            // Rows the store would refuse to write today: a session row gone without its epochs, a peer with no record.
            db.ratchetDao().deleteSetSession(PEER, SID_B.toByteArray())
            db.ratchetDao().insertSetLocalEpoch(
                SessionSetLocalEpochEntity("stranger", SID_C.toByteArray(), 1, ByteArray(32), ByteArray(32), NOW, 1, null),
            )

            repo.sweep(NOW)

            assertNotNull(repo.setLocalEpochPriv(PEER, SID_A, 1))
            assertNull(repo.setLocalEpochPriv(PEER, SID_B, 1))
            assertNull(repo.setLocalEpochPriv("stranger", SID_C, 1))
        }

    /** Classical pairs keep today's rule (#397): acked past and 48 h from the mint, per peer; the set's never touches it. */
    @Test
    fun classicalRowsKeepTheirRuleBesideASetSession() =
        runTest {
            repo.upsertSession(classical("classical", sendEpoch = 6, highestPeAcked = 6))
            (1..6).forEach {
                repo.commitSend(classical("classical", 6, 6), RatchetEngine.LocalEpoch(it, ByteArray(32), ByteArray(32), NOW - 3 * DAY))
            }
            holdSession(SID_A)
            (1..6).forEach { repo.insertSetLocalEpoch(PEER, SID_A, epoch(it, NOW - 3 * DAY)) }

            repo.sweep(NOW)

            (1..3).forEach { assertNull("classical, acked and 48 h from its mint: $it", repo.localEpochPriv("classical", it)) }
            (4..6).forEach { assertNotNull(repo.localEpochPriv("classical", it)) }
            (1..6).forEach { assertNotNull("set, never superseded: $it", repo.setLocalEpochPriv(PEER, SID_A, it)) }
        }

    /**
     * §4, revision 34: the fingerprint is part of the key. A responder that derived the same root again restarts its
     * numbering, and the new era's rows sit beside the old era's: neither replaces the other, a lookup reads the exact
     * fingerprint and the sentinel (exact first), and consuming a key takes only that era's.
     */
    @Test
    fun twoErasRowsForOneNumberUnderOneRootCoexist() =
        runTest {
            val tag = tagOf(SID_A)
            openOnce(tag, ek = EK_OLD, next = 7)
            openOnce(tag, ek = EK_NEW, next = 1)

            assertEquals(
                listOf(7, 1),
                repo.recvEpochsMatching(PEER, 1, tag, EK_OLD).map { it.next } +
                    repo.recvEpochsMatching(PEER, 1, tag, EK_NEW).map { it.next },
            )
            assertEquals(2, repo.skippedKeys(PEER, 1, 0).size)
            assertTrue("another era's rows count as absent", repo.recvEpochsMatching(PEER, 1, tag, ByteArray(32) { 3 }).isEmpty())

            consume(tag, ek = EK_NEW)
            assertArrayEquals(EK_OLD, repo.skippedKeysMatching(PEER, 1, 0, tag, EK_OLD).single().ekFingerprint)
            assertTrue(repo.skippedKeysMatching(PEER, 1, 0, tag, EK_NEW).isEmpty())
        }

    /** The classical engine writes and consumes the sentinel, which every lookup also reads (revisions 24 and 34). */
    @Test
    fun aClassicalRowCarriesTheSentinelWhichMatchesAnyKeyAfterTheExactOne() =
        runTest {
            val tag = tagOf(SID_A)
            openOnce(tag, next = 4)
            assertArrayEquals(RatchetEngine.ANY_EK, repo.recvEpochs(PEER, 1).single().ekFingerprint)
            assertEquals(listOf(4), repo.recvEpochsMatching(PEER, 1, tag, EK_NEW).map { it.next })

            openOnce(tag, ek = EK_NEW, next = 9)
            assertEquals("the exact match first", listOf(9, 4), repo.recvEpochsMatching(PEER, 1, tag, EK_NEW).map { it.next })

            consume(tag, ek = RatchetEngine.ANY_EK)
            assertArrayEquals(EK_NEW, repo.skippedKeys(PEER, 1, 0).single().ekFingerprint)
        }

    /** §10's stamp (revision 24) re-keys the one row from the sentinel; a row already under that key wins. */
    @Test
    fun theEntryStampReKeysOneRowFromTheSentinel() =
        runTest {
            openOnce(tagOf(SID_A), epoch = 5, next = 2)
            openOnce(tagOf(SID_B), epoch = 5, next = 3)
            repo.stampRecvFingerprint(PEER, rootTag = tagOf(SID_A), epoch = 5, fingerprint = EK_OLD)

            val rows = repo.recvEpochs(PEER, 5).associateBy { it.rootTag }
            assertArrayEquals(EK_OLD, rows.getValue(tagOf(SID_A)).ekFingerprint)
            assertArrayEquals("another root's row keeps the sentinel", RatchetEngine.ANY_EK, rows.getValue(tagOf(SID_B)).ekFingerprint)
            assertArrayEquals(
                "the skipped key keeps the sentinel",
                RatchetEngine.ANY_EK,
                repo.skippedKeys(PEER, 5, 0).first().ekFingerprint,
            )

            openOnce(tagOf(SID_B), epoch = 5, ek = EK_OLD, next = 8)
            repo.stampRecvFingerprint(PEER, rootTag = tagOf(SID_B), epoch = 5, fingerprint = EK_OLD)
            assertEquals(listOf(8, 3), repo.recvEpochsMatching(PEER, 5, tagOf(SID_B), EK_OLD).map { it.next })
        }

    /** Revisions 33 and 35: at most 600 skipped keys per root as stored, the oldest out first. */
    @Test
    fun aSessionKeepsAtMost600SkippedKeysTheOldestOutFirst() =
        runTest {
            val tag = tagOf(SID_A)
            skip(tag, 1..600, at = NOW - 1)
            assertEquals("an honest session's 600 all stay", 600, db.ratchetDao().countSkippedKeysOf(PEER, tag))
            skip(tag, 601..650, at = NOW)

            assertEquals(600, db.ratchetDao().countSkippedKeysOf(PEER, tag))
            assertTrue(repo.skippedKeys(PEER, 1, 50).isEmpty())
            assertEquals(1, repo.skippedKeys(PEER, 1, 51).size)
            assertEquals(1, repo.skippedKeys(PEER, 1, 650).size)
        }

    /** Four full honest sessions stay whole; a fifth root's keys push out the peer's oldest. */
    @Test
    fun aPeerKeepsFourFullSessionsAndThenLosesItsOldestKeys() =
        runTest {
            val tags = listOf(SID_A, SID_B, SID_C, SID_D).map { tagOf(it) }
            tags.forEachIndexed { i, tag -> skip(tag, 1..600, at = NOW - (4 - i) * 1_000L) } // each root's keys older than the next's
            assertEquals(2_400, db.ratchetDao().countSkippedKeysOf(PEER))

            skip(tagOf(SID_E), 1..10, at = NOW)

            assertEquals(2_400, db.ratchetDao().countSkippedKeysOf(PEER))
            assertEquals("the oldest root's keys went", 590, db.ratchetDao().countSkippedKeysOf(PEER, tags[0]))
            assertEquals(600, db.ratchetDao().countSkippedKeysOf(PEER, tags[3]))
        }

    /** At most 1,024 receive chains per root, the least recently used out first. */
    @Test
    fun aSessionKeepsAtMost1024ReceiveChainsTheLeastUsedOutFirst() =
        runTest {
            val tag = tagOf(SID_A)
            (1..1_024).forEach {
                db.ratchetDao().upsertRecvEpoch(RatchetRecvEpochEntity(PEER, it, tag, ByteArray(32), 0, lastUsedAt = NOW - 2_000 + it))
            }
            openOnce(tag, epoch = 2_000)

            assertEquals(1_024, db.ratchetDao().countRecvEpochsOf(PEER, tag))
            assertTrue("the least recently used went", repo.recvEpochs(PEER, 1).isEmpty())
            assertEquals(1, repo.recvEpochs(PEER, 2).size)
        }

    /** At the sweep, past 4,000 across the table, the largest peers are levelled down first. */
    @Test
    fun theTableBoundTakesFromTheLargestPeerFirst() =
        runTest {
            rawSkip("flood", 3_000)
            rawSkip("honest", 1_500)
            repo.sweep(NOW)
            assertEquals(2_500, db.ratchetDao().countSkippedKeysOf("flood"))
            assertEquals(1_500, db.ratchetDao().countSkippedKeysOf("honest"))

            db.ratchetDao().deleteSkippedKeysFor("flood")
            db.ratchetDao().deleteSkippedKeysFor("honest")
            rawSkip("x", 2_200)
            rawSkip("y", 2_200)
            rawSkip("z", 100)
            repo.sweep(NOW)
            assertEquals(1_950, db.ratchetDao().countSkippedKeysOf("x"))
            assertEquals(1_950, db.ratchetDao().countSkippedKeysOf("y"))
            assertEquals(100, db.ratchetDao().countSkippedKeysOf("z"))
        }

    @Test
    fun deletePeerDropsTheWholeRecord() =
        runTest {
            repo.storeSet(PEER, fullRecord())
            repo.insertSetLocalEpoch(PEER, SID_A, epoch(1, NOW))

            repo.deletePeer(PEER)

            assertNull(repo.loadSet(PEER))
            assertNull(repo.setLocalEpochPriv(PEER, SID_A, 1))
            assertTrue(db.ratchetDao().setDropped(PEER).isEmpty())
        }

    /**
     * Revisions 176 and 183's store: a lost database key's mark keeps its answered ids as a restore's does, and marks a state
     * loss of the lost key's kind; it never replaces a mark already held (a restore's keeps its kind and its record), and
     * a peer with no ids gets no mark. The restore's own mark, written after, replaces it.
     */
    @Test
    fun aLostKeysMarkKeepsItsAnsweredIdsWithAStateLossOfItsKindAndNeverReplacesAMark() =
        runTest {
            repo.markAnswered(mapOf(PEER to listOf(SID_A, SID_B), OTHER to emptyList()), NOW)
            assertEquals(listOf(SID_A, SID_B), repo.restoredAnswered(PEER, NOW))
            assertTrue("a state loss", repo.restoredMark(PEER, NOW))
            assertTrue("of the lost key's kind", repo.lostKeyMark(PEER, NOW))
            assertNull("no ids, no mark", db.ratchetDao().setRestored(OTHER, 0L))

            repo.markRestored(listOf(OTHER), NOW, mapOf(OTHER to listOf(SID_C)))
            repo.markAnswered(mapOf(OTHER to listOf(SID_D)), NOW + HOUR)
            assertTrue("the restore's state loss stays", repo.restoredMark(OTHER, NOW + HOUR))
            assertFalse("of the restore's kind", repo.lostKeyMark(OTHER, NOW + HOUR))
            assertEquals("and its record", listOf(SID_C), repo.restoredAnswered(OTHER, NOW + HOUR))

            repo.markRestored(listOf(PEER), NOW + HOUR, mapOf(PEER to listOf(SID_C)))
            assertTrue("a restore's mark replaces a lost key's", repo.restoredMark(PEER, NOW + HOUR))
            assertFalse(repo.lostKeyMark(PEER, NOW + HOUR))
            assertEquals(listOf(SID_C), repo.restoredAnswered(PEER, NOW + HOUR))
        }

    /**
     * The restore holds' read at start (the session-set contract §6, across a restart): the peers holding a restore's own
     * mark younger than the 30-day TTL, never a lost key's mark, and none once its mark is past the TTL.
     */
    @Test
    fun theRestoreMarkedPeersAreTheRestoresOwnLiveMarksAlone() =
        runTest {
            repo.markRestored(listOf(PEER), NOW)
            repo.markAnswered(mapOf(OTHER to listOf(SID_A)), NOW)
            assertEquals("the restore's mark alone", setOf(PEER), repo.restoreMarkedPeers(NOW).toSet())
            assertEquals("still live at the TTL", setOf(PEER), repo.restoreMarkedPeers(NOW + 30 * DAY).toSet())
            assertEquals("gone a moment past it", emptySet<String>(), repo.restoreMarkedPeers(NOW + 30 * DAY + 1).toSet())
            // A restore's mark replaces a lost key's, and a re-mark restamps: it lists from its own time.
            repo.markRestored(listOf(OTHER), NOW)
            assertEquals("a restore's mark over a lost key's lists", setOf(PEER, OTHER), repo.restoreMarkedPeers(NOW).toSet())
            repo.markRestored(listOf(PEER), NOW + 20 * DAY)
            assertEquals("a re-mark lists from its own time", setOf(PEER), repo.restoreMarkedPeers(NOW + 40 * DAY).toSet())
        }

    private suspend fun holdSession(vararg ids: SessionId) = repo.storeSet(PEER, record(ids.map { bareSession(it) }))

    /** An open that plants one receive chain and one skipped key (index 0) under [tag] and [ek]. */
    private suspend fun openOnce(
        tag: Long,
        epoch: Int = 1,
        ek: ByteArray = RatchetEngine.ANY_EK,
        next: Int = 1,
    ) = repo.applyOpen(
        peerId = PEER,
        delta =
            RatchetEngine.OpenDelta(
                session = classical(PEER, 1, 0),
                recvEpoch = RatchetEngine.RecvEpoch(epoch, tag, ByteArray(32), next = next, lastUsedAt = NOW, ekFingerprint = ek),
                skippedInserts = listOf(RatchetEngine.SkippedKey(epoch, tag, 0, ByteArray(32), NOW, ekFingerprint = ek)),
            ),
        headerSe = epoch,
        headerN = 1,
    )

    /** An open that consumes the skipped key at `(1, 0)` under [tag] and [ek]. */
    private suspend fun consume(
        tag: Long,
        ek: ByteArray,
    ) = repo.applyOpen(
        peerId = PEER,
        delta =
            RatchetEngine.OpenDelta(
                session = classical(PEER, 1, 0),
                recvEpoch = null,
                consumedSkippedTag = tag,
                consumedSkippedFingerprint = ek,
            ),
        headerSe = 1,
        headerN = 0,
    )

    /** One open storing skipped keys of epoch 1 at [indices] under [tag], all minted at [at]. */
    private suspend fun skip(
        tag: Long,
        indices: IntRange,
        at: Long,
    ) = repo.applyOpen(
        peerId = PEER,
        delta =
            RatchetEngine.OpenDelta(
                session = classical(PEER, 1, 0),
                recvEpoch = null,
                skippedInserts = indices.map { RatchetEngine.SkippedKey(1, tag, it, ByteArray(32), at + it) },
            ),
        headerSe = 1,
        headerN = 0,
    )

    /** [n] skipped keys for [peerId] written straight to the table, past the bounds as stored. */
    private suspend fun rawSkip(
        peerId: String,
        n: Int,
    ) = db.ratchetDao().insertSkippedKeys(
        (0 until n).map {
            RatchetSkippedKeyEntity(
                peerId,
                epoch = 1 + it / 200,
                idx = it % 200,
                rootTag = 1L,
                msgKey = ByteArray(32),
                createdAt =
                    NOW + it,
            )
        },
    )

    private fun record(
        sessions: List<Session>,
        dropped: List<DroppedId> = emptyList(),
    ) = SessionSetRecord(
        set = PeerSessions(sessions = sessions, dropped = dropped),
        keys = sessions.associate { it.id to SessionKeys(root = rootOf(it.id), confirmed = false) },
        enteredAt = NOW,
    )

    private fun fullRecord(): SessionSetRecord {
        // The other shapes: a classical prekey (no KEM) and a previous root with no `at`, alias or prekeys.
        val classicalPending = bareSession(SID_B).copy(kind = Kind.CLASSICAL, state = SessionState.PENDING, prekeys = Prekeys(3, null))
        val set = fullSet(listOf(fullSession(), classicalPending, bareSession(SID_C)))
        return SessionSetRecord(set, mapOf(SID_A to fullKeys(), SID_B to keys(2), SID_C to keys(3)), enteredAt = NOW - 1000)
    }

    private fun fullSession() =
        Session(
            id = SID_A,
            kind = Kind.POST_QUANTUM,
            ours = true,
            state = SessionState.RECEIVE_ONLY,
            flagged = true,
            initAt = NOW - 9,
            arrivedAt = NOW - 8,
            addedAt = NOW - 7,
            lastActivityAt = NOW - 6,
            agingSince = NOW - 5,
            prekeys = Prekeys(spk = 11, kem = 12),
            rootTag = TAG_A,
            migrated = true,
            expiresAt = NOW + 4,
            lastPeerSentAt = NOW - 3,
            heardLoss = true,
            alias = SID_E,
            lastOpenSeq = 7L,
        )

    private fun fullSet(sessions: List<Session>) =
        PeerSessions(
            sessions = sessions,
            dropped =
                listOf(
                    DroppedId(SID_D, NOW - 1, DropReason.AGE, alias = SID_F),
                    DroppedId(SID_F, NOW - 3, DropReason.CAP),
                    DroppedId(SID_G, NOW - 2, DropReason.EXPIRED),
                    DroppedId(SID_H, NOW - 4, DropReason.ANSWERED, alias = SID_H),
                ),
            undecryptable = listOf(5L, 3L, 9L),
            lossDeclaredAt = NOW - 100,
            declared = SID_A,
            lockRefusals = listOf(FrameStamp(77L, NOW - 20), FrameStamp(-4L, NOW - 21)),
            lockRefusedIds = listOf(IdStamp(SID_D, NOW - 30)),
            lockResealedIds = listOf(IdStamp(SID_G, NOW - 31), IdStamp(SID_F, NOW - 32)),
            resealAt = NOW - 40,
            resealDueAt = NOW - 40 + 60_000,
            declaredSentAt = NOW - 50,
            stateLost = true,
            retryAt = NOW - 60,
            owedDeclaration = LossCause.RETRY,
            openSeq = 9L,
            pendingRefund = ResealRefund(lossSessionTag = 42L, recordedAt = NOW - 70),
        )

    private fun fullKeys() =
        SessionKeys(
            root = ByteArray(32) { 1 },
            confirmed = true,
            initEphPub = ByteArray(32) { 2 },
            initPkid = 3,
            initKpkid = 4,
            initKct = ByteArray(1568) { 5 },
            peerInitEphPub = ByteArray(32) { 6 },
            peerBasePub = ByteArray(32) { 7 },
            peerBaseEpoch = 8,
            sendEpoch = 9,
            sendEpochPub = ByteArray(32) { 10 },
            sendChainKey = ByteArray(32) { 11 },
            sendCount = 12,
            sendEpochStartedAt = NOW - 13,
            sendEpochBaseEpoch = 14,
            sendEpochExport = ByteArray(32) { 15 },
            highestPeAcked = 16,
        )

    private fun bareSession(id: SessionId) =
        Session(
            id = id,
            kind = Kind.CLASSICAL,
            ours = false,
            state = SessionState.LIVE,
            flagged = false,
            initAt = null,
            arrivedAt = NOW,
            addedAt = NOW,
            lastActivityAt = NOW,
            agingSince = null,
            prekeys = null,
            rootTag = null,
            migrated = false,
        )

    private fun keys(fill: Int) = SessionKeys(root = ByteArray(32) { fill.toByte() }, confirmed = false)

    private fun epoch(
        n: Int,
        createdAt: Long,
    ) = RatchetEngine.LocalEpoch(epoch = n, priv = ByteArray(32) { n.toByte() }, pub = ByteArray(32), createdAt = createdAt)

    private fun classical(
        peerId: String,
        sendEpoch: Int,
        highestPeAcked: Int,
    ) = RatchetEngine.SessionState(
        peerId = peerId,
        confirmed = true,
        weAreInitiator = true,
        root = ByteArray(32) { 1 },
        establishedAt = NOW,
        sendEpoch = sendEpoch,
        highestPeAcked = highestPeAcked,
    )

    /**
     * Every instance field of [set] differs from [unset]'s: the fixture leaves no field at a default. [unstored] names the
     * fields the store never keeps, left at their default.
     */
    private fun assertEveryFieldSet(
        set: Any,
        unset: Any,
        unstored: Set<String> = emptySet(),
    ) {
        set.javaClass.declaredFields.filter { !Modifier.isStatic(it.modifiers) && it.name !in unstored }.forEach { f ->
            f.isAccessible = true
            val a = f.get(set)
            val b = f.get(unset)
            val same = if (a is ByteArray && b is ByteArray) a.contentEquals(b) else a == b
            assertNotEquals("${set.javaClass.simpleName}.${f.name} is left at its default", true, same)
        }
    }

    private companion object {
        const val PEER = "peer0000"
        const val OTHER = "peer1111"
        const val NOW = 1_800_000_000_000L
        const val HOUR = 60 * 60_000L
        const val DAY = 24 * HOUR
        const val TAG_A = 0x0102030405060708L

        fun sid(b: Int): SessionId = SessionId.of(ByteArray(SessionId.SIZE) { b.toByte() })

        /** A distinct root per session, so each owns its own tag's rows. */
        fun rootOf(id: SessionId): ByteArray = id.toByteArray() + id.toByteArray()

        fun tagOf(id: SessionId): Long = RatchetCrypto.rootTag(rootOf(id))

        val EK_OLD = ByteArray(32) { 0x11 }
        val EK_NEW = ByteArray(32) { 0x22 }

        val SID_A = sid(0xa1)
        val SID_B = sid(0xb2)
        val SID_C = sid(0x03)
        val SID_D = sid(0xd4)
        val SID_E = sid(0x05)
        val SID_F = sid(0xf6)
        val SID_G = sid(0x07)
        val SID_H = sid(0x88)
    }
}

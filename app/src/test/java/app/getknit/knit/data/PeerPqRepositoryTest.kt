package app.getknit.knit.data

import app.getknit.knit.data.peer.PeerEntity
import app.getknit.knit.data.peer.PqWantRow
import app.getknit.knit.data.settings.InboundSettings
import app.getknit.knit.identity.IdentitySource
import app.getknit.knit.mesh.protocol.Protocol
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PeerPqRepository] over a real in-memory database (ADR 2026-11.d97g): the pin is written once and never replaced, the
 * frame only climbs, both tables keep their own bounds — the pins' cap never takes a kept peer's, the pool never a kept
 * peer's frame — and `PeerRepository.sweepCap` evicting a stranger's `peers` row leaves its pin, so first-pin never
 * reopens for a forger.
 */
class PeerPqRepositoryTest : RoomDbTest() {
    private val idk = ByteArray(2_592) { 1 }
    private val otherIdk = ByteArray(2_592) { 2 }

    private suspend fun PeerPqRepository.storeFrame(
        nodeId: String,
        version: Long,
        idkPub: ByteArray = idk,
        kemId: Int = 1,
        bytes: Int = 9_000,
        now: Long = version,
    ): PeerPqRepository.Stored = this.store(nodeId, idkPub, version, kemId, ByteArray(1_568), ByteArray(bytes), ByteArray(64), now)

    @Test
    fun theFirstFramePinsALaterOneReplacesThePrekeyAndAnotherKeyIsRefused() =
        runTest {
            val repo = PeerPqRepository(db)

            assertEquals(PeerPqRepository.Stored.FIRST_PIN, repo.storeFrame("alice", version = 100, now = 5))
            assertEquals(PeerPqRepository.Stored.UPDATED, repo.storeFrame("alice", version = 200, kemId = 2, now = 6))
            assertEquals(PeerPqRepository.Stored.STALE, repo.storeFrame("alice", version = 200, kemId = 3))
            assertEquals(PeerPqRepository.Stored.PIN_REFUSED, repo.storeFrame("alice", version = 300, idkPub = otherIdk))

            val pin = checkNotNull(repo.pin("alice"))
            assertArrayEquals(PeerPqRepository.idkHash(idk), pin.idkHash)
            assertEquals("pinnedAt is the first pin's clock", 5L, pin.pinnedAt)
            assertEquals(200L, repo.keys("alice")?.version)
            assertEquals(2, repo.keys("alice")?.kemId)
            assertTrue(repo.locked("alice"))
            assertTrue(repo.anyPinned())
        }

    @Test
    fun thePinCapEvictsTheOldestPinsOutsideTheKeepSetWithTheirFramesAndNeverAKeptOne() =
        runTest {
            val repo = PeerPqRepository(db, maxPins = 2)
            repo.storeFrame("kept-old", version = 1, now = 1)
            repo.storeFrame("stranger-old", version = 2, now = 2)
            repo.storeFrame("stranger-new", version = 3, now = 3)
            repo.storeFrame("kept-new", version = 4, now = 4)
            val kept = setOf("kept-old", "kept-new")

            val evicted = repo.boundPins { it in kept }

            assertEquals(setOf("stranger-old", "stranger-new"), evicted.mapTo(HashSet()) { it.nodeId })
            assertNull(repo.pin("stranger-old"))
            assertNull("the frame goes with its pin", repo.keys("stranger-old"))
            assertNotNull(repo.pin("kept-old"))
            // A third kept peer puts the table over the cap of 2 with nothing to evict: it stays over.
            repo.storeFrame("kept-third", version = 5, now = 5)
            assertTrue(repo.boundPins { it in kept + "kept-third" }.isEmpty())
            assertNotNull(repo.pin("kept-third"))
        }

    @Test
    fun thePoolCapsTheFramesOutsideTheKeepSetOldestFirstAndKeepsTheirPins() =
        runTest {
            val repo = PeerPqRepository(db, poolMaxBytes = 20_000)
            repo.storeFrame("kept", version = 1, now = 1)
            repo.storeFrame("s1", version = 2, now = 2)
            repo.storeFrame("s2", version = 3, now = 3)
            repo.storeFrame("s3", version = 4, now = 4)

            val evicted = repo.boundPool { it == "kept" }

            assertEquals("three 9 kB strangers over a 20 kB pool: the oldest goes", listOf("s1"), evicted.map { it.nodeId })
            assertNull(repo.keys("s1"))
            assertNotNull("the lock stays", repo.pin("s1"))
            assertNotNull(repo.keys("kept"))
            assertNotNull(repo.keys("s3"))
        }

    @Test
    fun theVersionFloorOutlivesAnEvictedFrameSoAnOlderOneCannotRollThePrekeyBack() =
        runTest {
            val repo = PeerPqRepository(db, poolMaxBytes = 0)
            repo.storeFrame("s", version = 100)
            repo.storeFrame("s", version = 200, kemId = 2)
            assertEquals(listOf("s"), repo.boundPool { false }.map { it.nodeId })
            assertNull(repo.keys("s"))

            assertEquals(PeerPqRepository.Stored.STALE, repo.storeFrame("s", version = 150))
            assertNull("nothing rolled back", repo.keys("s"))
            assertEquals(200L, repo.pin("s")?.versionFloor)
            // The evicted frame itself, re-served: it re-pins (the floor's own version, no frame held).
            assertEquals(PeerPqRepository.Stored.UPDATED, repo.storeFrame("s", version = 200, kemId = 2))
            assertEquals(2, repo.keys("s")?.kemId)
            assertEquals(
                "held again: the same version is stale",
                PeerPqRepository.Stored.STALE,
                repo.storeFrame("s", version = 200, kemId = 2),
            )
            assertEquals(PeerPqRepository.Stored.UPDATED, repo.storeFrame("s", version = 300, kemId = 3))
            assertEquals(300L, repo.pin("s")?.versionFloor)
        }

    @Test
    fun thePinCapEvictsPinsWhosePeerRowIsGoneFirst() =
        runTest {
            db.peerDao().upsert(PeerEntity("old-with-row", updatedAt = 1))
            val repo = PeerPqRepository(db, maxPins = 1)
            repo.storeFrame("old-with-row", version = 1, now = 1)
            repo.storeFrame("new-swept", version = 2, now = 2)

            assertEquals("the flood sweepCap already swept goes first", listOf("new-swept"), repo.boundPins { false }.map { it.nodeId })
            assertNotNull(repo.pin("old-with-row"))
        }

    @Test
    fun thePoolScansOnlyOnceItsRunningTotalPassesTheCap() =
        runTest {
            val repo = PeerPqRepository(db, poolMaxBytes = 20_000)
            var scans = 0
            val kept: suspend (String) -> Boolean = {
                scans++
                false
            }
            repo.storeFrame("s1", version = 1, now = 1)
            assertTrue(repo.boundPoolIfOver(9_064, kept).isEmpty())
            val firstScan = scans
            assertTrue("the first call scans: the total is unknown", firstScan > 0)
            repo.storeFrame("s2", version = 2, now = 2)
            assertTrue(repo.boundPoolIfOver(9_064, kept).isEmpty())
            assertEquals("under the cap: no scan", firstScan, scans)
            repo.storeFrame("s3", version = 3, now = 3)
            assertEquals(listOf("s1"), repo.boundPoolIfOver(9_064, kept).map { it.nodeId })
            assertTrue("over it: one scan", scans > firstScan)
        }

    @Test
    fun evictingAStrangersPeerRowLeavesItsPostQuantumPin() =
        runTest {
            val profile = mockk<InboundSettings>(relaxed = true)
            val identity = mockk<IdentitySource>(relaxed = true)
            coEvery { identity.nodeId() } returns "me"
            val peers = PeerRepository(db.peerDao(), profile, identity, maxPeers = 0)
            peers.upsert(PeerEntity("stranger", pubKey = "k", updatedAt = 1))
            val repo = PeerPqRepository(db)
            repo.storeFrame("stranger", version = 1)

            assertEquals(listOf("stranger"), peers.sweepCap(emptySet()))

            assertNull(peers.find("stranger"))
            assertNotNull("first-pin never reopens for a forger", repo.pin("stranger"))
            assertNotNull(repo.keys("stranger"))
        }

    @Test
    fun theWantRowsArePeersWhoseProfileCarriesTheBitWithTheVersionHeld() =
        runTest {
            val peers = db.peerDao()
            peers.upsert(PeerEntity("pq-held", capabilities = Protocol.CAP_PQ or Protocol.CAP_RATCHET, pqv = 50))
            peers.upsert(PeerEntity("pq-none", capabilities = Protocol.CAP_PQ, pqv = 60))
            peers.upsert(PeerEntity("classical", capabilities = Protocol.CAP_RATCHET))
            val repo = PeerPqRepository(db)
            repo.storeFrame("pq-held", version = 40)

            val rows = repo.wantRows().sortedBy { it.nodeId }

            assertEquals(listOf(PqWantRow("pq-held", 50, 40), PqWantRow("pq-none", 60, null)), rows)
        }

    /**
     * The stage 3 security review: a pinned peer whose row a full-row writer clobbered back to a profile without `CAP_PQ`
     * is still a want row, since the send-side lock reads the pin and would park its DMs with no ask behind them.
     */
    @Test
    fun aPinnedPeerIsAWantRowEvenWhenItsRowLostTheBit() =
        runTest {
            val peers = db.peerDao()
            peers.upsert(PeerEntity("clobbered", capabilities = Protocol.CAP_RATCHET))
            peers.upsert(PeerEntity("classical", capabilities = Protocol.CAP_RATCHET))
            val repo = PeerPqRepository(db, poolMaxBytes = 0)
            repo.storeFrame("clobbered", version = 40)
            repo.boundPool { false }

            assertEquals(listOf(PqWantRow("clobbered", null, null)), repo.wantRows())
        }
}

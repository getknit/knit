package app.getknit.knit.data

import androidx.room3.withWriteTransaction
import app.getknit.knit.data.group.GroupEntity
import app.getknit.knit.data.message.BlockedFrame
import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.data.peer.PeerEntity
import app.getknit.knit.data.settings.InboundSettings
import app.getknit.knit.mesh.BlockedFrames
import app.getknit.knit.mesh.CarriedFrame
import app.getknit.knit.mesh.ForwardStore
import app.getknit.knit.mesh.IndexedFrame
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.GroupInfo
import app.getknit.knit.mesh.protocol.RelayEnvelope
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `blocked_frames` (ADR 2026-09.bts9's 2026-12-18 amendment, the session-set contract §4, revision 180) over the real
 * SQL: how it matches, its bound and the order it gives way in, and what `BlockedFrames.recordBeforeUnblock` records.
 */
class BlockedFrameRecordTest : RoomDbTest() {
    /** A store fault: while set, every write unit of the repository throws before it writes anything. */
    private var failWrites = false

    private fun repo(
        perEntry: Int = MessageRepository.BLOCKED_KEPT_PER_ENTRY,
        total: Int = MessageRepository.BLOCKED_KEPT_TOTAL,
    ) = MessageRepository(
        db.messageDao(),
        writeTransaction = { block ->
            check(!failWrites) { "a store fault" }
            db.withWriteTransaction { block() }
        },
        blockedPerEntry = perEntry,
        blockedTotal = total,
    )

    private suspend fun MessageRepository.kept(): List<String> = blockedFrames().map { it.frameId }

    @Test
    fun theBoundIsTwoThousandFortyEightAnEntryAndSixteenThousandThreeHundredEightyFourInAll() {
        assertEquals(2_048, MessageRepository.BLOCKED_KEPT_PER_ENTRY)
        assertEquals(16_384, MessageRepository.BLOCKED_KEPT_TOTAL)
    }

    @Test
    fun itMatchesBySenderAndIdNeverTheIdAlone() =
        runTest {
            val repo = repo()
            repo.recordBlocked(listOf(BlockedFrame(PEER, "f1", PEER, group = false)))
            assertTrue(repo.isBlockRecorded(PEER, "f1"))
            assertFalse("another sender under the same id gets nothing from it", repo.isBlockRecorded(OTHER, "f1"))
            assertFalse(repo.heldByBlockRecord(OTHER, "f1"))
            assertTrue(repo.heldByBlockRecord(PEER, "f1"))
        }

    /** Within an entry, group posts give way first, then the rest, each oldest first. */
    @Test
    fun anEntryPastItsBoundForgetsGroupPostsFirstThenTheOldest() =
        runTest {
            val repo = repo(perEntry = 3)
            repo.recordBlocked(listOf(BlockedFrame(PEER, "dm-1", PEER, group = false)))
            repo.recordBlocked(listOf(BlockedFrame(PEER, "post-1", PEER, group = true)))
            repo.recordBlocked(listOf(BlockedFrame(PEER, "dm-2", PEER, group = false)))
            repo.recordBlocked(listOf(BlockedFrame(PEER, "dm-3", PEER, group = false)))
            assertEquals("the group post went first", listOf("dm-1", "dm-2", "dm-3"), repo.kept())

            repo.recordBlocked(listOf(BlockedFrame(PEER, "dm-4", PEER, group = false)))
            assertEquals("then the oldest", listOf("dm-2", "dm-3", "dm-4"), repo.kept())
        }

    /**
     * The pending record (revision 180's ruling (a)): a write that fails keeps its entry in memory, read as recorded by
     * every check, and the next write lands it.
     */
    @Test
    fun aFailedWriteStaysPendingAndReadsAsRecordedUntilTheNextWriteLandsIt() =
        runTest {
            val repo = repo()
            failWrites = true
            assertTrue(runCatching { repo.recordBlocked(listOf(BlockedFrame(PEER, "failed", PEER, group = false))) }.isFailure)
            assertTrue("pending reads as recorded", repo.isBlockRecorded(PEER, "failed"))
            assertTrue(repo.heldByBlockRecord(PEER, "failed"))
            assertTrue("nothing landed", repo.blockedFrames().isEmpty())

            failWrites = false
            repo.recordBlocked(listOf(BlockedFrame(PEER, "next", PEER, group = false)))
            assertEquals(setOf("failed", "next"), repo.kept().toSet())
        }

    /** The 60 s pass writes what is pending; a pass that fails keeps it pending. */
    @Test
    fun theFrequentPassWritesWhatIsPending() =
        runTest {
            val repo = repo()
            failWrites = true
            assertTrue(runCatching { repo.recordBlocked(listOf(BlockedFrame(PEER, "failed", PEER, group = false))) }.isFailure)
            assertTrue(runCatching { repo.writePendingBlocked() }.isFailure)
            assertTrue(repo.isBlockRecorded(PEER, "failed"))
            failWrites = false
            assertEquals(1, repo.writePendingBlocked())
            assertEquals(listOf("failed"), repo.kept())
            assertEquals("nothing left pending", 0, repo.writePendingBlocked())
        }

    /** What a block hides stays hidden (`BlockedFrames.recordBeforeUnblock`, revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenOne() =
        runTest {
            val repo = repo()
            val groups = mockk<GroupRepository>()
            coEvery { groups.find(any()) } returns null
            val peers = mockk<PeerRepository>()
            coEvery { peers.find(any()) } returns null
            val record = BlockedFrames(repo, groups, peers, BlockedPeer(), selfId = { ME }, custody = custodyOf(), clock = { 1L })
            failWrites = true
            assertTrue(runCatching { repo.recordBlocked(listOf(BlockedFrame(PEER, "point-to-point", PEER, group = false))) }.isFailure)
            assertTrue(runCatching { record.recordBeforeUnblock(PEER) }.isFailure)

            failWrites = false
            record.recordBeforeUnblock(PEER)
            assertEquals(listOf("point-to-point"), repo.kept())
            assertTrue("its later copy is held", repo.heldByBlockRecord(PEER, "point-to-point"))
        }

    /** What a block hides stays hidden (`BlockedFrames.recordBeforeUnblock`, revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenTwo() =
        runTest {
            val repo = repo()
            val groups = mockk<GroupRepository>()
            coEvery { groups.find(any()) } returns null
            val peers = mockk<PeerRepository>()
            coEvery { peers.find(any()) } returns null
            val record = BlockedFrames(repo, groups, peers, BlockedPeer(), selfId = { ME }, custody = custodyOf(), clock = { 1L })
            failWrites = true
            assertTrue(runCatching { repo.recordBlocked(listOf(BlockedFrame(OTHER, "theirs", OTHER, group = false))) }.isFailure)

            record.recordBeforeUnblock(PEER)
            record.recordBeforeUnblock("not-listed")
            assertTrue("the other bucket's entry stays", repo.isBlockRecorded(OTHER, "theirs"))
        }

    /**
     * The pending entries give way as the record does (revision 180): past the bound, entries from someone other than the
     * bucket's owner give way first, even when the owner's bucket is the largest.
     */
    @Test
    fun pendingEntriesGiveWayOthersFirst() =
        runTest {
            val repo = repo()
            failWrites = true
            val own = (1..199).map { BlockedFrame(PEER, "own-$it", PEER, group = false) }
            assertTrue(runCatching { repo.recordBlocked(own) }.isFailure)
            for (bucket in 1..3) {
                val others = (1..110).map { BlockedFrame(OTHER, "x-$bucket-$it", "b-$bucket", group = true, foreign = true) }
                assertTrue(runCatching { repo.recordBlocked(others) }.isFailure)
            }
            assertTrue("every one of the owner's own entries stays", own.all { repo.isBlockRecorded(PEER, it.frameId) })
        }

    /** What a block hides stays hidden (`BlockedFrames.recordBeforeUnblock`, revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenThree() =
        runTest {
            val repo = repo(perEntry = 3)
            val groups = mockk<GroupRepository>()
            coEvery { groups.find(any()) } returns null
            val peers = mockk<PeerRepository>()
            coEvery { peers.find(any()) } returns null
            // Handed back newest taken first, as a store ordered by another clock might.
            val custody = custodyOf(*(5 downTo 1).map { frame("t-$it", PEER, recipient = ME, receivedAt = it.toLong()) }.toTypedArray())
            val record = BlockedFrames(repo, groups, peers, BlockedPeer(), selfId = { ME }, custody = custody, clock = { 1L })

            record.recordBeforeUnblock(PEER)

            assertEquals(listOf("t-3", "t-4", "t-5"), repo.kept())
        }

    /** A sighting raises an entry's sequence: an id still being sent again outlives one that is not. */
    @Test
    fun aSightingKeepsAnIdFromGivingWay() =
        runTest {
            val repo = repo(perEntry = 2)
            repo.recordBlocked(listOf(BlockedFrame(PEER, "old", PEER, group = false)))
            repo.recordBlocked(listOf(BlockedFrame(PEER, "mid", PEER, group = false)))
            assertTrue(repo.heldByBlockRecord(PEER, "old"))

            repo.recordBlocked(listOf(BlockedFrame(PEER, "new", PEER, group = false)))
            assertEquals(listOf("old", "new"), repo.kept())
        }

    /**
     * Past the total, entries from someone other than their bucket's owner give way first, in any bucket (revision 180): an
     * owner's full bucket, whose name wins a tie, keeps every entry.
     */
    @Test
    fun pastTheTotalOthersEntriesGoFirstAndAnOwnersOwnBucketKeepsEveryEntry() =
        runTest {
            val repo = repo(perEntry = 10, total = 95)
            // The owner's bucket is as full as the largest, and its name sorts first: a tie would pick it.
            repo.recordBlocked((1..10).map { BlockedFrame(PEER, "own-$it", OWNER_BUCKET, group = it % 2 == 0) })
            for (creator in 1..9) {
                repo.recordBlocked(
                    (1..10).map { BlockedFrame(OTHER, "x-$creator-$it", "b-$creator", group = true, foreign = true) },
                )
            }

            val owners =
                repo
                    .blockedFrames()
                    .filter { it.bucket == OWNER_BUCKET }
                    .map { it.frameId }
                    .toSet()
            assertEquals((1..10).map { "own-$it" }.toSet(), owners)
            assertEquals(95, repo.blockedFrames().size)
        }

    /** Past the total the largest bucket gives way, whoever wrote last. */
    @Test
    fun pastTheTotalTheLargestBucketGivesWay() =
        runTest {
            val repo = repo(perEntry = 10, total = 4)
            repo.recordBlocked((1..3).map { BlockedFrame(PEER, "big-$it", PEER, group = false) })
            repo.recordBlocked(listOf(BlockedFrame(OTHER, "small-1", OTHER, group = false)))
            repo.recordBlocked(listOf(BlockedFrame(OTHER, "small-2", OTHER, group = false)))

            assertEquals(listOf("big-2", "big-3", "small-1", "small-2"), repo.kept())
        }

    /** What a block hides stays hidden (`BlockedFrames.recordBeforeUnblock`, revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenFour() =
        runTest {
            val repo = repo()
            db.messageDao().upsert(
                MessageEntity(id = "shown", senderId = PEER, recipientId = ME, conversationId = PEER, body = "", sentAt = 1L),
            )
            val held = GroupInfo(id = "g-held", members = listOf(ME, PEER, OTHER), createdBy = OTHER)
            val theirs = GroupInfo(id = "g-theirs", members = listOf(ME, PEER, OTHER), createdBy = PEER)
            val groups = mockk<GroupRepository>()
            coEvery { groups.find(any()) } answers { if (firstArg<String>() == held.id) groupRow(held.id) else null }
            val peers = mockk<PeerRepository>()
            coEvery { peers.find(any()) } answers { PeerEntity(nodeId = firstArg(), pubKey = "", updatedAt = 1L) }
            val custody =
                custodyOf(
                    frame("dm", PEER, recipient = ME),
                    frame("shown", PEER, recipient = ME),
                    frame("to-other", PEER, recipient = OTHER),
                    frame("room", PEER),
                    frame("post", PEER, group = held),
                    frame("in-theirs", OTHER, group = theirs),
                    frame("other-dm", OTHER, recipient = ME),
                )
            val record = BlockedFrames(repo, groups, peers, BlockedPeer(), selfId = { ME }, custody = custody, clock = { 1L })

            record.recordBeforeUnblock(PEER)

            assertEquals(
                setOf(
                    BlockedFrame(PEER, "dm", PEER, group = false),
                    BlockedFrame(PEER, "post", PEER, group = true),
                    BlockedFrame(OTHER, "in-theirs", PEER, group = true, foreign = true),
                ),
                repo.blockedFrames().map { it.asFrame() }.toSet(),
            )
        }

    /** What a block hides stays hidden (`BlockedFrames.recordBeforeUnblock`, revision 180). */
    @Test
    fun whatABlockHidesStaysHiddenFive() =
        runTest {
            val repo = repo()
            val groups = mockk<GroupRepository>()
            coEvery { groups.find(any()) } returns null
            val peers = mockk<PeerRepository>()
            coEvery { peers.find(any()) } returns null
            val custody =
                custodyOf(frame("before", PEER, recipient = ME, receivedAt = 99L), frame("during", PEER, recipient = ME, receivedAt = 100L))
            val record = BlockedFrames(repo, groups, peers, BlockedPeer(since = 100L), selfId = { ME }, custody = custody, clock = { 1L })

            record.recordBeforeUnblock(PEER)

            assertEquals(listOf("during"), repo.kept())
        }

    /** Past the bound, entries from someone other than the bucket's owner give way first (revision 180). */
    @Test
    fun othersEntriesGiveWayBeforeAnOwnersOwn() =
        runTest {
            val repo = repo()
            repo.recordBlocked(listOf(BlockedFrame(PEER, "own-post", PEER, group = true)))
            repo.recordBlocked((1..2_100).map { BlockedFrame(OTHER, "x-$it", PEER, group = true, foreign = true) })

            assertTrue("the owner's own post stays", repo.isBlockRecorded(PEER, "own-post"))
            assertEquals(MessageRepository.BLOCKED_KEPT_PER_ENTRY, repo.blockedFrames().size)
        }

    private fun app.getknit.knit.data.message.BlockedFrameEntity.asFrame() =
        BlockedFrame(peerId, frameId, bucket, group = kind != 0, foreign = kind == 2)

    /** Custody holding [frames], each received at its own [Held.receivedAt], read as the sweep reads it: index, then bytes. */
    private fun custodyOf(vararg frames: Held): ForwardStore {
        val custody = mockk<ForwardStore>()
        coEvery { custody.liveIndex(any()) } returns
            frames.map {
                val env = it.frame.envelope
                IndexedFrame(env.id, env.type, env.senderId, env.recipientId, env.group?.id, env.sentAt, it.receivedAt, cost = 1)
            }
        coEvery { custody.liveFramesByIds(any(), any()) } answers {
            val ids = firstArg<Collection<String>>().toSet()
            frames.map { held -> held.frame }.filter { frame -> frame.envelope.id in ids }
        }
        return custody
    }

    private class Held(
        val frame: CarriedFrame,
        val receivedAt: Long,
    )

    private fun frame(
        id: String,
        sender: String,
        recipient: String? = null,
        group: GroupInfo? = null,
        receivedAt: Long = 1L,
    ) = Held(carried(id, sender, recipient, group), receivedAt)

    private fun carried(
        id: String,
        sender: String,
        recipient: String?,
        group: GroupInfo?,
    ) = CarriedFrame(
        RelayEnvelope(
            type = FrameType.CHAT,
            id = id,
            senderId = sender,
            sentAt = 1L,
            recipientId = recipient,
            group = group,
            payload = ByteArray(0),
        ),
        sig = byteArrayOf(1),
        signed = byteArrayOf(1),
    )

    private fun groupRow(id: String) =
        GroupEntity(
            groupId = id,
            name = "",
            members = "",
            createdBy = OTHER,
            createdAt = 1L,
        )

    /** [PEER] in `blockedNodeIds`, with [since] as its `blockedSince` (null: none kept). */
    private class BlockedPeer(
        private val since: Long? = null,
    ) : InboundSettings {
        override suspend fun blockedSince(nodeId: String): Long? = since

        override val blockedNodeIds = MutableStateFlow(setOf(PEER))
        override val blockedDeviceTags = MutableStateFlow(emptySet<String>())
        override val contentFilteringEnabled = MutableStateFlow(true)
        override val ownAvatarHash = MutableStateFlow<String?>(null)
        override val displayName = MutableStateFlow("")
        override val bluetoothDownloadLimitBytes = MutableStateFlow<Long?>(null)
        override val acceptedConversations = MutableStateFlow(emptySet<String>())
        override val typingIndicatorsEnabled = MutableStateFlow(true)

        override suspend fun block(
            nodeId: String,
            deviceTag: String?,
        ) = Unit
    }

    private companion object {
        const val ME = "me"
        const val PEER = "peer"
        const val OTHER = "other"
        const val OWNER_BUCKET = "a-owner"
    }
}

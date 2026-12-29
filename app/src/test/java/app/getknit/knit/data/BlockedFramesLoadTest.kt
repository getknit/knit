package app.getknit.knit.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.getknit.knit.data.forward.ForwardRepository
import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.settings.SettingsStore
import app.getknit.knit.mesh.BlockedFrames
import app.getknit.knit.mesh.CarriedFrame
import app.getknit.knit.mesh.ForwardStore
import app.getknit.knit.mesh.IndexedFrame
import app.getknit.knit.mesh.StoreDigest
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.GroupInfo
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * What a block hides stays hidden (`BlockedFrames.recordBeforeUnblock`, `SettingsStore.unblock`, revision 180), over a
 * full custody store, off the caller's thread and within a time budget ([BOUND_MS]).
 */
class BlockedFramesLoadTest : RoomDbTest() {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun whatABlockHidesStaysHiddenOne() =
        runTest {
            var now = START
            val custody = CountingCustody(ForwardRepository(db.forwardDao(), StoreDigest(), db))
            val messages = MessageRepository(db.messageDao())
            val groups = mockk<GroupRepository>()
            coEvery { groups.find(any()) } returns null
            val peers = mockk<PeerRepository>()
            coEvery { peers.find(any()) } returns null
            lateinit var record: BlockedFrames
            val file = File(tmp.root, "settings.preferences_pb")
            val settings =
                SettingsStore(
                    PreferenceDataStoreFactory.create(scope = backgroundScope) { file },
                    beforeUnblock = { record.recordBeforeUnblock(it) },
                    clock = { now },
                )
            record = BlockedFrames(messages, groups, peers, settings, selfId = { ME }, custody = custody, clock = { now })

            // Half of everything is taken in before `blockedSince`, half after it.
            val before = fill(custody, now, half = 0)
            now += STEP_MS
            settings.block(BLOCKED, deviceTag = null)
            now += STEP_MS
            val after = fill(custody, now, half = 1)
            now += STEP_MS
            assertEquals("custody is full", FRAMES, custody.liveIndex(now).size)
            assertTrue("each frame near the byte cap", (before + after).all { it.signed.size in MIN_SIGNED..MAX_SIGNED })
            custody.reset()

            val caller = Thread.currentThread()
            val started = System.nanoTime()
            val landed = settings.unblock(BLOCKED)
            val elapsedMs = (System.nanoTime() - started) / NANOS_PER_MS
            println("BlockedFramesLoadTest: recordBeforeUnblock over $FRAMES frames took $elapsedMs ms")

            assertTrue("it lands", landed)
            assertFalse(BLOCKED in settings.blockedNodeIds.first())
            val expected = after.filter { it.envelope.senderId == BLOCKED }.map { it.envelope.id }.toSet()
            val recorded = messages.blockedFrames()
            assertEquals("BLOCKED's frames since blockedSince, and nothing else", expected, recorded.map { it.frameId }.toSet())
            assertTrue("no other sender has an entry", recorded.all { it.peerId == BLOCKED && it.bucket == BLOCKED })

            assertEquals("the index is read once", 1, custody.indexReads.get())
            assertEquals("custody is never read whole", 0, custody.wholeReads.get())
            assertTrue("bytes read in chunks of $CHUNK ids at most: ${custody.chunkIds}", custody.chunkIds.all { it <= CHUNK })
            assertTrue("more than one chunk: ${custody.chunkIds}", custody.chunkIds.size > 1)
            val largestRead = custody.largestReadBytes.get()
            assertTrue("each read loads at most one chunk's bytes: $largestRead", largestRead <= CHUNK * MAX_SIGNED.toLong())
            assertTrue("read off the caller's thread: ${custody.threads}", custody.threads.none { it == caller })
            assertTrue("within the bound: $elapsedMs ms", elapsedMs < BOUND_MS)
        }

    /**
     * [FRAMES] / 2 frames taken in at [at]: [BLOCKED]'s DMs to this phone, and each other sender's DMs and posts to two
     * groups this phone doesn't hold, which [BLOCKED] didn't make. [half] keeps the two calls' ids apart.
     */
    private suspend fun fill(
        custody: ForwardStore,
        at: Long,
        half: Int,
    ): List<CarriedFrame> {
        val frames = mutableListOf<CarriedFrame>()
        repeat(PER_SENDER / 2) { frames += frame("$BLOCKED-$half-$it", BLOCKED, at, group = null) }
        for (sender in OTHERS) {
            repeat(PER_SENDER / 4) { frames += frame("$sender-dm-$half-$it", sender, at, group = null) }
            repeat(PER_SENDER / 8) { frames += frame("$sender-g1-$half-$it", sender, at, GROUP_ONE) }
            repeat(PER_SENDER / 8) { frames += frame("$sender-g2-$half-$it", sender, at, GROUP_TWO) }
        }
        for (frame in frames) assertTrue(custody.store(frame, ForwardStore.ORIGIN_RELAY, at, source = null))
        return frames
    }

    private fun frame(
        id: String,
        sender: String,
        at: Long,
        group: GroupInfo?,
    ): CarriedFrame {
        val env =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = sender,
                sentAt = at,
                recipientId = if (group == null) ME else null,
                group = group,
                payload = ByteArray(PAYLOAD_BYTES) { (it + id.hashCode()).toByte() },
            )
        return CarriedFrame(env, sig = ByteArray(SIG_BYTES) { 1 }, signed = WireCodec.encodeEnvelope(env))
    }

    /** [real] custody, counting what each read loads and on which thread. */
    private class CountingCustody(
        private val real: ForwardStore,
    ) : ForwardStore by real {
        val indexReads = AtomicInteger()
        val wholeReads = AtomicInteger()
        val chunkIds = CopyOnWriteArrayList<Int>()
        val largestReadBytes = AtomicLong()
        val threads = CopyOnWriteArrayList<Thread>()

        fun reset() {
            indexReads.set(0)
            wholeReads.set(0)
            chunkIds.clear()
            largestReadBytes.set(0)
            threads.clear()
        }

        override suspend fun liveIndex(now: Long): List<IndexedFrame> {
            indexReads.incrementAndGet()
            threads += Thread.currentThread()
            return real.liveIndex(now)
        }

        override suspend fun liveFrames(now: Long): List<CarriedFrame> {
            wholeReads.incrementAndGet()
            return real.liveFrames(now)
        }

        override suspend fun liveFramesByIds(
            ids: Collection<String>,
            now: Long,
        ): List<CarriedFrame> {
            threads += Thread.currentThread()
            chunkIds += ids.size
            val loaded = real.liveFramesByIds(ids, now)
            largestReadBytes.accumulateAndGet(loaded.sumOf { it.signed.size.toLong() + it.sig.size }, ::maxOf)
            return loaded
        }
    }

    private companion object {
        const val ME = "me"
        const val BLOCKED = "listed"
        const val CAROL = "carol"
        val OTHERS = listOf("other-1", "other-2", "other-3", "other-4")

        val GROUP_ONE = group(listOf(ME, CAROL) + OTHERS)
        val GROUP_TWO = group(listOf(ME, CAROL, "dave") + OTHERS)

        /** A full store: the default row cap, two hundred a sender (the default per-sender quota) from five senders. */
        const val FRAMES = ForwardRepository.DEFAULT_MAX_ROWS
        const val PER_SENDER = ForwardRepository.DEFAULT_MAX_PER_SENDER

        /** Near custody's byte cap ([ForwardRepository.DEFAULT_MAX_SIGNED_BYTES], 60 KiB) once encoded. */
        const val PAYLOAD_BYTES = 59_500
        const val SIG_BYTES = 64
        const val MIN_SIGNED = 59_500
        const val MAX_SIGNED = ForwardRepository.DEFAULT_MAX_SIGNED_BYTES

        /** The sweep's chunk (`BlockedFrames.SWEEP_CHUNK`). */
        const val CHUNK = 200

        /**
         * A budget, not a contract: `SettingsStore.unblock` runs with no timeout of its own (off the main thread). The
         * five-second input window a person waits through on `BlockedUsersScreen` before Android calls an app
         * unresponsive; the structural asserts carry the claims.
         */
        const val BOUND_MS = 5_000L

        const val START = 1_800_000_000_000L
        const val STEP_MS = 1_000L
        const val NANOS_PER_MS = 1_000_000L

        fun group(members: List<String>) = GroupInfo(id = Conversations.groupIdFor(members), members = members, createdBy = CAROL)
    }
}

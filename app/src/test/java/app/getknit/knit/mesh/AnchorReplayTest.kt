package app.getknit.knit.mesh

import app.getknit.knit.mesh.protocol.ChatContent
import app.getknit.knit.mesh.protocol.EncEnvelope
import app.getknit.knit.mesh.protocol.FrameType
import app.getknit.knit.mesh.protocol.RatchetHeader
import app.getknit.knit.mesh.protocol.RatchetInit
import app.getknit.knit.mesh.protocol.RelayEnvelope
import app.getknit.knit.mesh.protocol.WireCodec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * [AnchorReplay], the relay-reroot contract's rule 4: the backlog a newly anchored init carried, read from custody by the
 * pair, filtered by the init, oldest first, rowless only, one frame's failure never ending the walk, and the spool's
 * re-pull run whatever the walk did.
 */
class AnchorReplayTest {
    private val eph = ByteArray(32) { 7 }
    private val other = ByteArray(32) { 9 }

    private fun frame(
        id: String,
        sentAt: Long,
        init: ByteArray? = eph,
        from: String = PEER,
        to: String = ME,
    ): CarriedFrame {
        val header = RatchetHeader(se = 1, ek = ByteArray(32), pe = 0, n = 0, init = init?.let { RatchetInit(it, pkid = 1, at = 1L) })
        val enc = EncEnvelope(v = EncEnvelope.VERSION_RATCHET, nonce = ByteArray(12), ct = ByteArray(16), keys = emptyList(), r = header)
        val env =
            RelayEnvelope(
                type = FrameType.CHAT,
                id = id,
                senderId = from,
                sentAt = sentAt,
                recipientId = to,
                payload = WireCodec.encodePayload(ChatContent(enc = enc)),
            )
        return CarriedFrame(env, ByteArray(64), WireCodec.encodeEnvelope(env))
    }

    private class Custody(
        private val frames: List<CarriedFrame>,
        private val failRead: Boolean = false,
    ) : ForwardStore {
        override suspend fun store(
            frame: CarriedFrame,
            origin: Int,
            now: Long,
            source: String?,
        ) = true

        override suspend fun liveFrames(now: Long): List<CarriedFrame> = if (failRead) throw IOException("lab: read failed") else frames

        override suspend fun liveIds(now: Long) = frames.map { it.envelope.id }

        override suspend fun attachmentsNeedingFetch(now: Long) = emptyMap<String, String>()

        override suspend fun recipientOf(id: String): String? = null

        override suspend fun has(
            id: String,
            now: Long,
        ) = false

        override suspend fun remove(id: String) = Unit

        override suspend fun sweepExpired(now: Long) = 0
    }

    @Test
    fun theBacklogIsThePairsRowlessFramesOnTheInitOldestFirst() =
        runTest {
            val delivered = mutableListOf<String>()
            val repulled = mutableListOf<String>()
            val custody =
                Custody(
                    listOf(
                        frame("later", 3L),
                        frame("adopting", 1L),
                        frame("earlier", 2L),
                        frame("has-a-row", 2L),
                        frame("another-init", 2L, init = other),
                        frame("no-init", 2L, init = null),
                        frame("another-sender", 2L, from = "carol"),
                        frame("to-someone-else", 2L, to = "dave"),
                    ),
                )
            AnchorReplay(
                custody,
                rowExists = { id, _ -> id == "has-a-row" },
                deliver = { delivered += it.envelope.id },
                repull = { repulled += it },
            ).replay(PEER, ME, eph, except = "adopting", now = 10L)
            assertEquals(listOf("earlier", "later"), delivered)
            assertEquals(listOf(PEER), repulled)
        }

    /** One frame's delivery throws: the walk goes on past it, and the spool's re-pull still runs. */
    @Test
    fun oneFailingFrameNeitherEndsTheWalkNorSkipsTheRePull() =
        runTest {
            val delivered = mutableListOf<String>()
            val repulled = mutableListOf<String>()
            val custody = Custody(listOf(frame("first", 1L), frame("throws", 2L), frame("third", 3L)))
            AnchorReplay(
                custody,
                rowExists = { id, _ -> if (id == "first") throw IOException("lab: row read failed") else false },
                deliver = { if (it.envelope.id == "throws") error("lab: delivery failed") else delivered += it.envelope.id },
                repull = { repulled += it },
            ).replay(PEER, ME, eph, except = "", now = 10L)
            assertEquals(listOf("third"), delivered)
            assertEquals(listOf(PEER), repulled)
        }

    /** A custody read that fails replays nothing, and the re-pull still runs. */
    @Test
    fun aFailedCustodyReadStillRunsTheRePull() =
        runTest {
            val repulled = mutableListOf<String>()
            val failed =
                runCatching {
                    AnchorReplay(
                        Custody(emptyList(), failRead = true),
                        rowExists = { _, _ -> false },
                        deliver = {},
                        repull = { repulled += it },
                    ).replay(PEER, ME, eph, except = "", now = 10L)
                }
            assertTrue("the read's failure surfaces to the caller's catch", failed.isFailure)
            assertEquals(listOf(PEER), repulled)
        }

    private companion object {
        const val PEER = "bbbbbbbb"
        const val ME = "aaaaaaaa"
    }
}

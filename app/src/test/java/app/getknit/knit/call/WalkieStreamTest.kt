package app.getknit.knit.call

import app.getknit.knit.call.TalkQueue.Step
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A walkie burst streamed (docs/VOICE_CALLS.md §3.11): the Opus packets, the chunk's bytes, the receiver's order. */
class WalkieStreamTest {
    // ---- OpusPackets ----

    @Test
    fun aPacketsTocSaysHowLongItPlays() {
        // SILK wideband 20 ms (config 9), one frame: what the encoder makes at 16 kHz.
        assertEquals(20_000L, OpusPackets.durationUs(packet(config = 9)))
        // SILK 60 ms, two frames.
        assertEquals(120_000L, OpusPackets.durationUs(packet(config = 3, code = 1)))
        // CELT 2.5 ms, code 3 with four frames.
        assertEquals(10_000L, OpusPackets.durationUs(byteArrayOf(((16 shl 3) or 3).toByte(), 4)))
        // Hybrid 10 ms.
        assertEquals(10_000L, OpusPackets.durationUs(packet(config = 12)))
        assertEquals(0L, OpusPackets.durationUs(ByteArray(0)))
    }

    @Test
    fun packetsJoinBehindTheirLengthsAndSplitBack() {
        val packets = listOf(packet(size = 17, fill = 1), packet(size = 1, fill = 2), packet(size = 255, fill = 3))
        val joined = OpusPackets.join(packets + packet(size = 256) + ByteArray(0))
        // A packet past a byte's length, and an empty one, are not a speech rate's: dropped at the join.
        assertEquals(17 + 1 + 255 + 3, joined.size)
        assertEquals(packets.map { it.toList() }, OpusPackets.split(joined).map { it.toList() })
        // A length that runs off the end stops the split.
        assertEquals(1, OpusPackets.split(joined.copyOf(19)).size)
    }

    @Test
    fun aPaddedPacketIsTheSizeAskedForAndHoldsTheSameFrame() {
        val packet = ByteArray(10) { (it + 1).toByte() }.also { it[0] = (9 shl 3).toByte() }
        for (size in 10..255) {
            val padded = OpusPackets.pad(packet, size)
            assertEquals(size, padded.size)
            assertEquals("$size B", 20_000L, OpusPackets.durationUs(padded))
            assertEquals("$size B", packet.toList(), unpadded(padded).toList())
        }
    }

    @Test
    fun aVariableEncodersChunkIsTheSizeOfAConstantOnes() {
        val constant = List(24) { packet(size = 20) }
        assertEquals("under constant bitrate nothing is repacked", constant, OpusPackets.level(constant))
        // The spread Android 11's encoder makes of a tone (#355), and the smallest packets with one near the limit.
        val spread = List(24) { packet(size = 10 + it % 14, fill = it.toByte()) }
        val lopsided = List(23) { packet(size = 2, fill = it.toByte()) } + packet(size = 250)
        for (packets in listOf(spread, lopsided)) {
            val level = OpusPackets.level(packets)
            assertEquals(24 * 21, OpusPackets.join(level).size)
            assertEquals(packets.map { it.toList() }, level.map { unpadded(it).toList() })
        }
        assertEquals("a burst's short last chunk", 6 * 21, OpusPackets.join(OpusPackets.level(spread.take(6))).size)
    }

    @Test
    fun aChunkOverTheConstantSizeGoesUpToTheNextStep() {
        assertEquals(24 * 25, OpusPackets.join(OpusPackets.level(List(23) { packet(size = 20) } + packet(size = 21))).size)
        assertEquals(24 * 25, OpusPackets.join(OpusPackets.level(List(24) { packet(size = 24) })).size)
        assertEquals(24 * 4, OpusPackets.overrun(OpusPackets.join(OpusPackets.level(List(24) { packet(size = 21) }))))
        assertEquals(0, OpusPackets.overrun(OpusPackets.join(OpusPackets.level(List(24) { packet(size = 20) }))))
        assertEquals("a cancelled burst's empty end", 0, OpusPackets.overrun(ByteArray(0)))
        assertEquals(24 * 29, OpusPackets.join(OpusPackets.level(List(24) { packet(size = 25) })).size)
    }

    // ---- TalkChunker ----

    @Test
    fun theChunkerSendsEveryChunkAtTheConstantSize() {
        val chunker = TalkChunker(chunkMs = 480)
        val out = List(96) { packet(size = 8 + it % 20, fill = it.toByte()) }.mapNotNull(chunker::add)
        assertEquals(List(4) { 24 * 21 }, out.map { it.size })
    }

    @Test
    fun aChunkGoesOutOnceItHoldsTheChunkLengthAndTheRestGoesLast() {
        val chunker = TalkChunker(chunkMs = 480)
        val packets = List(30) { packet(size = 20, fill = it.toByte()) }
        val out = packets.mapNotNull(chunker::add)
        // 20 ms packets: one chunk per 24.
        assertEquals(1, out.size)
        assertEquals(packets.take(24).map { it.toList() }, OpusPackets.split(out[0]).map { it.toList() })
        assertEquals(6, OpusPackets.split(chunker.flush()).size)
        assertEquals(600L, chunker.totalMs)
        assertEquals(0, chunker.flush().size)
    }

    // ---- TalkWire ----

    @Test
    fun aChunkRoundTripsThroughItsBytesWithItsTag() {
        val audio = OpusPackets.join(List(3) { packet(size = 20) })
        val bytes = TalkWire.encode(0xBEEF, TalkChunk(b = 300, q = 7, a = audio, e = true))
        // flags, tag, b (two varint bytes), q: six bytes ahead of the audio.
        assertEquals(6 + audio.size, bytes.size)
        val (tag, chunk) = TalkWire.decode(bytes)!!
        assertEquals(0xBEEF, tag)
        assertEquals(300, chunk.b)
        assertEquals(7, chunk.q)
        assertTrue(chunk.e)
        assertArrayEquals(audio, chunk.a)
        assertFalse(TalkWire.decode(TalkWire.encode(1, TalkChunk(0, 0, ByteArray(0))))!!.second.e)
        assertNull(TalkWire.decode(byteArrayOf(0, 1)))
        assertNull(TalkWire.decode(byteArrayOf(0, 1, 2, 0x80.toByte())))
    }

    @Test
    fun aCallsTagIsTheSameOnBothPhones() {
        // String.hashCode is specified, so the tag is a pure function of the call id: 16 bits of it.
        assertEquals("xbz1U6CpKTX-JPcI__p7eA".hashCode() and 0xFFFF, TalkWire.tagOf("xbz1U6CpKTX-JPcI__p7eA"))
    }

    // ---- TalkLink ----

    @Test
    fun aPeersLinkIsDirectThroughTheMeshOrNone() {
        assertEquals(TalkLink.DIRECT, TalkLink.of("p", neighbours = setOf("p", "r"), radioPath = true))
        assertEquals(TalkLink.MESH, TalkLink.of("p", neighbours = setOf("r"), radioPath = true))
        // Linked to others, with no fresh sign the peer is behind them: nothing this phone can see.
        assertEquals(TalkLink.NONE, TalkLink.of("p", neighbours = setOf("r"), radioPath = false))
    }

    /** §2.7: a relay that would cast to the peer is its link only where the radios have none, as `sendCallTalk` sends. */
    @Test
    fun aRelayIsThePeersLinkOnlyWhereTheRadiosHaveNone() {
        assertEquals(TalkLink.SPOOL, TalkLink.of("p", neighbours = emptySet(), radioPath = false, cast = true))
        assertEquals(TalkLink.SPOOL, TalkLink.of("p", neighbours = setOf("r"), radioPath = false, cast = true))
        assertEquals(TalkLink.DIRECT, TalkLink.of("p", neighbours = setOf("p"), radioPath = true, cast = true))
        assertEquals(TalkLink.MESH, TalkLink.of("p", neighbours = setOf("r"), radioPath = true, cast = true))
        assertEquals(TalkLink.NONE, TalkLink.of("p", neighbours = emptySet(), radioPath = false, cast = false))
    }

    /**
     * ADR 2026-10.a5yj: the contact's direct link takes the chunk as a neighbour does, after a radio link to the peer and
     * ahead of a path through other phones or a relay, as `sendCallTalk` sends.
     */
    @Test
    fun aDirectLinkIsThePeersLinkAfterARadioLinkAndAheadOfTheMeshAndARelay() {
        assertEquals(TalkLink.DIRECT_LINK, TalkLink.of("p", neighbours = emptySet(), radioPath = false, directLink = true))
        assertEquals(TalkLink.DIRECT_LINK, TalkLink.of("p", neighbours = setOf("r"), radioPath = true, cast = true, directLink = true))
        assertEquals(TalkLink.DIRECT, TalkLink.of("p", neighbours = setOf("p"), radioPath = true, cast = true, directLink = true))
    }

    // ---- TalkWire reports (C-3.11-10) ----

    @Test
    fun aReportRoundTripsAndIsNeverReadAsAChunk() {
        val bytes = TalkWire.encodeReport(0xBEEF, TalkReport(b = 300, radio = 4, relay = 9))
        val (tag, report) = TalkWire.decodeReport(bytes)!!
        assertEquals(0xBEEF, tag)
        assertEquals(300, report.b)
        assertEquals(4, report.radio)
        assertEquals(9, report.relay)
        // The chunk decoder refuses it, so a report never opens a burst in the player.
        assertNull(TalkWire.decode(bytes))
        // And a chunk is never read as a report, its last one included.
        assertNull(TalkWire.decodeReport(TalkWire.encode(1, TalkChunk(b = 0, q = 0, a = byteArrayOf(1), e = true))))
        // Trailing bytes or a cut varint are not one.
        assertNull(TalkWire.decodeReport(bytes + 0))
        assertNull(TalkWire.decodeReport(bytes.copyOf(bytes.size - 1) + 0x80.toByte()))
    }

    // ---- TalkQueue ----

    @Test
    fun aBurstPlaysInOrderOnceTwoChunksAreInEvenIfTheyCameReversed() {
        val queue = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000)
        assertEquals(Step.Idle, queue.poll(0))
        assertTrue(queue.offer(chunk(q = 1), at = 10))
        // One chunk is not enough to start on: wait out the prebuffer.
        assertEquals(Step.Wait(400), queue.poll(10))
        assertTrue(queue.offer(chunk(q = 0), at = 20))
        assertPlay(queue.poll(20), q = 0, first = true, last = false)
        assertPlay(queue.poll(20), q = 1, first = false, last = false)
        assertTrue(queue.offer(chunk(q = 2, end = true), at = 300))
        assertPlay(queue.poll(300), q = 2, first = false, last = true)
        assertEquals(Step.Idle, queue.poll(300))
    }

    @Test
    fun aLoneFirstChunkStartsWhenThePrebufferRunsOut() {
        val queue = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000)
        queue.offer(chunk(q = 0), at = 0)
        assertEquals(Step.Wait(1), queue.poll(399))
        assertPlay(queue.poll(400), q = 0, first = true, last = false)
        // A burst's last chunk alone starts it at once.
        val short = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000)
        short.offer(chunk(q = 0, end = true), at = 0)
        assertPlay(short.poll(0), q = 0, first = true, last = true)
    }

    @Test
    fun aMissingChunkIsWaitedForThenSkipped() {
        val queue = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000)
        queue.offer(chunk(q = 0), at = 0)
        queue.offer(chunk(q = 2), at = 0)
        assertPlay(queue.poll(0), q = 0, first = true, last = false)
        assertEquals(Step.Wait(500), queue.poll(100))
        // It shows up inside the gap: played in its place.
        queue.offer(chunk(q = 1), at = 200)
        assertPlay(queue.poll(200), q = 1, first = false, last = false)
        assertPlay(queue.poll(200), q = 2, first = false, last = false)
        // q 3 never comes; q 4 does.
        queue.offer(chunk(q = 4, end = true), at = 300)
        assertEquals(Step.Wait(500), queue.poll(300))
        assertPlay(queue.poll(800), q = 4, first = false, last = true)
        assertEquals(1, queue.skipped)
        // Too late: its burst is over.
        assertFalse(queue.offer(chunk(q = 3), at = 900))
    }

    @Test
    fun aBurstWhoseLastChunkIsLostClosesAfterTheSilence() {
        val queue = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000)
        queue.offer(chunk(q = 0), at = 0)
        queue.offer(chunk(q = 1), at = 0)
        assertPlay(queue.poll(0), q = 0, first = true, last = false)
        assertPlay(queue.poll(0), q = 1, first = false, last = false)
        assertEquals(Step.Wait(4_000), queue.poll(0))
        val closing = queue.poll(4_000) as Step.Play
        assertTrue(closing.last)
        assertTrue(closing.cutShort)
        assertEquals(0, closing.audio.size)
        assertEquals(Step.Idle, queue.poll(4_000))
        // The chunks lost after the last that came are none the queue skipped: it counts the burst cut short instead.
        assertEquals(0, queue.skipped)
        assertEquals(1, queue.cutShort)
    }

    @Test
    fun aBurstThatEndsOnItsLastChunkIsNotCutShort() {
        val queue = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000)
        queue.offer(chunk(q = 0), at = 0)
        queue.offer(chunk(q = 1, end = true), at = 0)
        assertPlay(queue.poll(0), q = 0, first = true, last = false)
        val last = queue.poll(0) as Step.Play
        assertTrue(last.last)
        assertFalse(last.cutShort)
        assertEquals(0, queue.cutShort)
    }

    @Test
    fun burstsPlayInTheOrderTheyWereSpokenAndADuplicateIsRefused() {
        val queue = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000)
        queue.offer(chunk(b = 1, q = 0), at = 0)
        queue.offer(chunk(b = 1, q = 1, end = true), at = 0)
        queue.offer(chunk(b = 0, q = 0, end = true), at = 0)
        assertFalse(queue.offer(chunk(b = 0, q = 0, end = true), at = 0))
        assertPlay(queue.poll(0), b = 0, q = 0, first = true, last = true)
        assertPlay(queue.poll(0), b = 1, q = 0, first = true, last = false)
        assertPlay(queue.poll(0), b = 1, q = 1, first = false, last = true)
        assertFalse(queue.offer(chunk(b = 0, q = 1), at = 0))
    }

    private fun assertPlay(
        step: Step,
        q: Int,
        first: Boolean,
        last: Boolean,
        b: Int = 0,
    ) {
        assertTrue("$step is not a play", step is Step.Play)
        step as Step.Play
        assertEquals(b, step.burst)
        assertArrayEquals(audio(b, q), step.audio)
        assertEquals(first, step.first)
        assertEquals(last, step.last)
    }

    // ---- TalkQueue's lag limit (a group session's) ----

    @Test
    fun aGroupBurstWaitingPastTheLagLimitIsDroppedWhileTheOneAheadPlaysOn() {
        val queue = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000, maxLagMs = 8_000)
        val played = mutableListOf<Int>()

        fun drain(now: Long) {
            while (true) {
                val step = queue.poll(now) as? Step.Play ?: return
                played += step.burst
            }
        }
        // Bob's burst streams in real time, 480 ms of speech per chunk; Carol's first chunk lands behind it.
        for (q in 0 until 20) {
            val at = q * 480L
            queue.offer(TalkChunk(b = 0, q = q, a = speech(), e = q == 19), at)
            if (q == 1) queue.offer(TalkChunk(b = 1, q = 0, a = speech()), at = 500)
            drain(at)
        }
        // Carol's burst waited past the limit and went; Bob's played whole, never past it.
        assertEquals(1, queue.dropped)
        assertEquals(0, queue.cutShort)
        assertEquals(20, played.count { it == 0 })
        assertFalse(played.contains(1))
        assertFalse(queue.offer(TalkChunk(b = 1, q = 1, a = speech()), at = 9_700))
    }

    @Test
    fun aGroupBurstThatTricklesPastTheLagLimitIsCutAndItsStragglersRefused() {
        val queue = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000, maxLagMs = 8_000)
        queue.offer(TalkChunk(b = 0, q = 0, a = speech()), at = 0)
        assertTrue(queue.poll(400) is Step.Play)
        // A chunk of 480 ms every 3 s: the burst falls 2.5 s further behind with each.
        for (q in 1..3) {
            queue.offer(TalkChunk(b = 0, q = q, a = speech()), at = q * 3_000L)
            assertTrue(queue.poll(q * 3_000L) is Step.Play)
        }
        // 1.92 s of it has played: at 9.92 s it is exactly at the limit and still plays.
        queue.offer(TalkChunk(b = 0, q = 4, a = speech()), at = 9_920)
        val atLimit = queue.poll(9_920) as Step.Play
        assertFalse(atLimit.cutShort)
        // 2.4 s played: a millisecond past the limit at 10.401 s, so it closes as cut short.
        queue.offer(TalkChunk(b = 0, q = 5, a = speech()), at = 10_401)
        val cut = queue.poll(10_401) as Step.Play
        assertTrue(cut.last && cut.cutShort && cut.audio.isEmpty())
        assertEquals(1, queue.dropped)
        assertEquals(1, queue.cutShort)
        assertFalse(queue.offer(TalkChunk(b = 0, q = 6, a = speech()), at = 13_000))
    }

    /**
     * The field test of 2026-12-01: Carol spoke while this phone held its talk button for 12 s. Her burst waited in the
     * queue and, once the button was up, was more than 8 s behind its arrival, so only its last half second played. The
     * held time is not lag: after the release it plays whole.
     */
    @Test
    fun aGroupBurstThatCameWhileTheButtonWasHeldPlaysWholeAfterTheRelease() {
        val held = HeldTime()
        val queue = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000, maxLagMs = 8_000, held = held)
        held.hold(true, at = 0)
        // Playback waits while held: her ten chunks queue unpolled.
        for (q in 0 until 10) queue.offer(TalkChunk(b = 0, q = q, a = speech(), e = q == 9), at = 1_000 + q * 480L)
        held.hold(false, at = 12_000)
        val played = mutableListOf<Step.Play>()
        while (true) played += queue.poll(12_000) as? Step.Play ?: break
        assertEquals(10, played.size)
        assertTrue(played.last().last && !played.last().cutShort)
        assertEquals(0, queue.dropped)
        // Without the held time the same burst is 11 s behind, and goes.
        val unheld = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000, maxLagMs = 8_000)
        for (q in 0 until 10) unheld.offer(TalkChunk(b = 0, q = q, a = speech(), e = q == 9), at = 1_000 + q * 480L)
        unheld.poll(12_000)
        assertEquals(1, unheld.dropped)
    }

    /** A burst playing when the button went down resumes after it, not cut; lag outside the hold still counts. */
    @Test
    fun aHeldBurstResumesAfterTheReleaseAndLagOutsideTheHoldStillCounts() {
        val held = HeldTime()
        val queue = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000, maxLagMs = 8_000, held = held)
        queue.offer(TalkChunk(b = 0, q = 0, a = speech()), at = 0)
        queue.offer(TalkChunk(b = 0, q = 1, a = speech()), at = 480)
        assertTrue(queue.poll(480) is Step.Play)
        held.hold(true, at = 600)
        for (q in 2..5) queue.offer(TalkChunk(b = 0, q = q, a = speech(), e = q == 5), at = q * 480L)
        held.hold(false, at = 15_000)
        val rest = mutableListOf<Step.Play>()
        while (true) rest += queue.poll(15_000) as? Step.Play ?: break
        // Chunks 1 to 5, the last closing it.
        assertEquals(5, rest.size)
        assertFalse(rest.any { it.cutShort })

        // Bob's burst comes at 16 s, after the hold: first asked for 8.001 s later, it is past the limit and goes.
        queue.offer(TalkChunk(b = 1, q = 0, a = speech()), at = 16_000)
        assertNull(queue.poll(24_001) as? Step.Play)
        assertEquals(1, queue.dropped)
    }

    /**
     * The security review of 2026-12-01: while this phone talks nothing ages out of the queue, so a member's own client
     * numbering a chunk under every `q` must not pile audio up. A burst takes no chunk past [TalkQueue.MAX_CHUNKS], the
     * queue holds at most [TalkQueue.MAX_QUEUED_BYTES], and the held credit is one press at most.
     */
    @Test
    fun whatWaitsStaysBoundedWhateverTheSenderNumbers() {
        val queue = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000)
        assertFalse(queue.offer(TalkChunk(b = 0, q = TalkQueue.MAX_CHUNKS, a = ByteArray(1)), at = 10))
        assertFalse(queue.offer(TalkChunk(b = 0, q = -1, a = ByteArray(1)), at = 10))
        // Eight bursts, as many as the queue keeps, each a thousand-byte chunk under every q a burst may carry: more than
        // the byte bound, so the oldest burst goes and what is left plays within it.
        val last = TalkQueue.MAX_CHUNKS - 1
        for (b in 0 until 8) {
            for (q in 0..last) queue.offer(TalkChunk(b = b, q = q, a = ByteArray(1_000), e = q == last), at = 20)
        }
        assertTrue(8L * TalkQueue.MAX_CHUNKS * 1_000 > TalkQueue.MAX_QUEUED_BYTES)
        assertEquals(1, queue.dropped)
        var waiting = 0L
        while (true) {
            when (val step = queue.poll(1_000_000)) {
                is Step.Play -> waiting += step.audio.size
                else -> break
            }
        }
        assertTrue("$waiting bytes waiting", waiting <= TalkQueue.MAX_QUEUED_BYTES)
        assertEquals(7L * TalkQueue.MAX_CHUNKS * 1_000, waiting)
    }

    /** One chunk past [TalkQueue.MAX_CHUNK_BYTES] is refused before it can push anyone else's waiting burst out. */
    @Test
    fun anOversizedChunkIsRefusedAndEvictsNobody() {
        val queue = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000)
        // Filled to its byte bound, so a check made after the eviction would push the oldest burst out first.
        var queued = 0L
        var b = 0
        while (queued + 1_000 <= TalkQueue.MAX_QUEUED_BYTES) {
            for (q in 0 until TalkQueue.MAX_CHUNKS) {
                if (queued + 1_000 > TalkQueue.MAX_QUEUED_BYTES) break
                assertTrue(queue.offer(TalkChunk(b = b, q = q, a = ByteArray(1_000)), at = 0))
                queued += 1_000
            }
            b++
        }
        assertFalse(queue.offer(TalkChunk(b = b - 1, q = TalkQueue.MAX_CHUNKS - 1, a = ByteArray(TalkQueue.MAX_CHUNK_BYTES + 1)), at = 0))
        assertEquals(0, queue.dropped)
    }

    @Test
    fun theHeldCreditIsOnePressAtMost() {
        val held = HeldTime()
        val queue = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000, maxLagMs = 8_000, held = held)
        held.hold(true, at = 0)
        queue.offer(TalkChunk(b = 0, q = 0, a = speech()), at = 0)
        // Held for 30 s and 8 s more: at the limit, still there.
        held.hold(false, at = 60_000)
        assertNull(queue.poll(WalkiePolicy.MAX_BURST_MS + 8_000) as? TalkQueue.Step.Wait)
        assertEquals(0, queue.dropped)
        // A press and 8 s past it, though the button was held longer: dropped.
        val later = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000, maxLagMs = 8_000, held = held)
        later.offer(TalkChunk(b = 0, q = 0, a = speech()), at = 0)
        later.poll(WalkiePolicy.MAX_BURST_MS + 8_001)
        assertEquals(1, later.dropped)
    }

    @Test
    fun heldTimeCountsOnlyTheSpansInsideTheWindowAndTheOpenOneToItsEnd() {
        val held = HeldTime()
        held.hold(true, at = 1_000)
        held.hold(true, at = 1_500) // a second press while down changes nothing
        held.hold(false, at = 3_000)
        held.hold(false, at = 3_500) // nor a second release
        held.hold(true, at = 5_000)
        assertEquals(2_000L, held.between(0, 4_000))
        assertEquals(1_000L, held.between(2_000, 4_000))
        assertEquals(2_000L + 1_000L, held.between(0, 6_000))
        assertEquals(0L, held.between(3_000, 5_000))
    }

    @Test
    fun aOneToOneBurstHasNoLagLimit() {
        val queue = TalkQueue(prebufferMs = 400, gapMs = 500, endMs = 4_000)
        queue.offer(TalkChunk(b = 0, q = 0, a = speech()), at = 0)
        queue.poll(400)
        for (q in 1..4) {
            queue.offer(TalkChunk(b = 0, q = q, a = speech()), at = q * 3_000L)
            val step = queue.poll(q * 3_000L) as Step.Play
            assertFalse(step.cutShort)
        }
        assertEquals(0, queue.dropped)
    }

    // 480 ms of speech: 24 SILK wideband 20 ms packets, one chunk's worth.
    private fun speech() = OpusPackets.join(List(24) { packet() })

    private fun chunk(
        b: Int = 0,
        q: Int,
        end: Boolean = false,
    ) = TalkChunk(b = b, q = q, a = audio(b, q), e = end)

    // A chunk's audio, distinct per (burst, chunk), so a play names which one it was.
    private fun audio(
        b: Int,
        q: Int,
    ) = OpusPackets.join(listOf(packet(size = 4, fill = (b * 16 + q).toByte())))

    /** The one-frame packet inside [packet], read as RFC 6716 §3.2.5 says: a code 3 count byte, padding length, padding. */
    private fun unpadded(packet: ByteArray): ByteArray {
        if (packet[0].toInt() and 3 == 0) return packet
        assertEquals("code 3", 3, packet[0].toInt() and 3)
        val count = packet[1].toInt() and 0xFF
        assertEquals("one frame, constant size", 1, count and 0xBF)
        val padded = count and 0x40 != 0
        val padding = if (padded) packet[2].toInt() and 0xFF else 0
        assertTrue("a one-byte padding length", padding < 255)
        assertTrue("zeros", packet.takeLast(padding).all { it == 0.toByte() })
        val frame = packet.copyOfRange(if (padded) 3 else 2, packet.size - padding)
        return byteArrayOf((packet[0].toInt() and 0xFC).toByte()) + frame
    }

    /** An Opus packet of [size] bytes whose TOC says [config] and frame-count [code]; the rest is [fill]. */
    private fun packet(
        config: Int = 9,
        code: Int = 0,
        size: Int = 20,
        fill: Byte = 0,
    ) = ByteArray(size) { fill }.also { it[0] = ((config shl 3) or code).toByte() }
}

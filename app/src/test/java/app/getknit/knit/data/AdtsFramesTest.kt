package app.getknit.knit.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The edges of [AdtsFrames]' header walk that `VoiceAudioTest` does not reach through a duration. */
class AdtsFramesTest {
    @Test
    fun everyDefinedRateIndexReadsAndTheReservedOnesAreRefused() {
        // ISO/IEC 14496-3, table 1.18.
        val rates = listOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
        rates.forEachIndexed { index, rate ->
            assertEquals("index $index", rate, AdtsFrames.of(adts(frames = 1, sampleRateIndex = index))?.sampleRate)
        }
        (rates.size..15).forEach { index -> assertNull("index $index", AdtsFrames.of(adts(frames = 1, sampleRateIndex = index))) }
    }

    @Test
    fun aFrameThatEndsExactlyAtTheLimitIsIn() {
        // At 8 kHz a frame plays exactly 128 ms, so no rounding hides which side of the limit it falls on.
        val stream = adts(frames = 5, sampleRateIndex = RATE_8K)
        assertNull(AdtsFrames.of(stream, withinMs = 127))
        assertEquals(1L, AdtsFrames.of(stream, withinMs = 128)?.count)
        assertEquals(2L, AdtsFrames.of(stream, withinMs = 383)?.count)
        val three = AdtsFrames.of(stream, withinMs = 384)
        assertEquals(3L, three?.count)
        assertEquals(384L, three?.durationMs)
        assertEquals(3 * 64, three?.length)
    }

    @Test
    fun theLengthCoversWholeFramesOnly() {
        val two = adts(frames = 2)
        val cutAnywhere = 1 until 64
        cutAnywhere.forEach { extra ->
            val cut = AdtsFrames.of(two + adts(frames = 1).copyOf(extra))
            assertEquals("$extra bytes of a third frame", 2L to two.size, cut?.let { it.count to it.length })
        }
        val junk = AdtsFrames.of(two + ByteArray(64))
        assertEquals("bytes that are no frame", 2L to two.size, junk?.let { it.count to it.length })
        assertNull("not one whole frame", AdtsFrames.of(two.copyOf(63)))
    }

    private companion object {
        const val RATE_8K = 11
    }
}

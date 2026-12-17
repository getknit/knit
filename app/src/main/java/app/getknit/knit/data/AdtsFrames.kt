package app.getknit.knit.data

/**
 * What the frame headers of an ADTS stream say about it: [count] whole frames in its first [length] bytes, at
 * [sampleRate]. Every header states its own frame's length, so reading them needs no decoder and no Android.
 */
@Suppress("MagicNumber") // ADTS header bit offsets and masks are format constants.
internal class AdtsFrames private constructor(
    val count: Long,
    val length: Int,
    val sampleRate: Int,
) {
    val durationMs: Long get() = playingMs(count, sampleRate)

    companion object {
        /** Samples one AAC-LC frame decodes to — fixed by the format, and what makes [durationMs] arithmetic. */
        private const val SAMPLES_PER_FRAME = 1024

        /** An ADTS header is 7 bytes, or 9 when the (optional) CRC is present; the length field covers both. */
        private const val HEADER_BYTES = 7

        /** MPEG-4 sample-rate table, indexed by an ADTS header's 4-bit `sampling_frequency_index`. */
        private val SAMPLE_RATES =
            intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

        private fun playingMs(
            frames: Long,
            sampleRate: Int,
        ): Long = frames * SAMPLES_PER_FRAME * 1000L / sampleRate

        /**
         * Walks the headers of [bytes] from the start, over the frames that play within [withinMs]. Null when there is no
         * such frame, or [bytes] is not ADTS. A partial last frame is not counted.
         *
         * Suppressed for multiple jumps deliberately: a bad syncword and a bad frame length are distinct malformed-input
         * cases, and folding them into one condition would hide which check actually stopped the walk.
         */
        @Suppress("LoopWithTooManyJumpStatements")
        fun of(
            bytes: ByteArray,
            withinMs: Long = Long.MAX_VALUE,
        ): AdtsFrames? {
            var offset = 0
            var frames = 0L
            var sampleRate = 0
            while (offset + HEADER_BYTES <= bytes.size) {
                // Syncword: 12 set bits. Anything else means we are not looking at a frame boundary.
                val b0 = bytes[offset].toInt() and 0xFF
                val b1 = bytes[offset + 1].toInt() and 0xFF
                if (b0 != 0xFF || (b1 and 0xF0) != 0xF0) break
                if (sampleRate == 0) {
                    val index = (bytes[offset + 2].toInt() and 0x3C) shr 2
                    sampleRate = SAMPLE_RATES.getOrNull(index) ?: return null
                }
                // aac_frame_length is 13 bits straddling bytes 3, 4 and 5, and counts the header itself.
                val length =
                    ((bytes[offset + 3].toInt() and 0x03) shl 11) or
                        ((bytes[offset + 4].toInt() and 0xFF) shl 3) or
                        ((bytes[offset + 5].toInt() and 0xFF) shr 5)
                if (length < HEADER_BYTES || offset + length > bytes.size) break
                if (playingMs(frames + 1, sampleRate) > withinMs) break
                frames++
                offset += length
            }
            if (frames == 0L || sampleRate == 0) return null
            return AdtsFrames(frames, length = offset, sampleRate)
        }
    }
}

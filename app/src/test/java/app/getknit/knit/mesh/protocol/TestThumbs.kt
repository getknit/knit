package app.getknit.knit.mesh.protocol

/**
 * ThumbHashes the wire tests carry (ADR 2026-11.sv25): the upstream reference's own answers for `ThumbHashTest`'s
 * pictures, so each is one `ThumbHash.encode` writes and `ThumbHash.isWellFormed` keeps.
 */
object TestThumbs {
    /** The reference's opaque landscape (100 × 75): 21 B. */
    val LANDSCAPE: Thumb = Thumb(unhex("df070a359a8087877078888888788778808008f878"))

    /** The reference's alpha sticker (100 × 100): 25 B, the most a hash ever takes. */
    val LARGEST: Thumb = Thumb(unhex("696d82150235cc0479864655a801898a088807788778808b77"))

    private fun unhex(text: String): ByteArray = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}

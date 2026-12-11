package app.getknit.knit.ui.image

import android.util.Log
import app.getknit.knit.data.PEER_MAX_DECLARED_PIXELS
import app.getknit.knit.data.declaredSize
import app.getknit.knit.data.declaresTooMany
import coil3.ImageLoader
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.fetch.SourceFetchResult
import coil3.request.Options

/**
 * The bound #399 put on the receive-side screen, applied in Coil's loader (#401). This factory is registered ahead
 * of every decoder ([knitImageComponents]), and Coil asks factories in order, so it reads each picture's header
 * before any decoder runs. That holds for every source: a blob, a link card's picture, a pack sticker and a video's
 * inline poster bytes.
 *
 * A header within [PEER_MAX_DECLARED_PIXELS] gets null, and Coil's own decoder runs as before. A header past the cap,
 * or one that will not read, gets a [Decoder] that throws [PastBoundPicture]. The request then fails, and the
 * surface shows its error state.
 *
 * The cap is a memory bound, not a judgment of content, so the content-filter setting does not lift it. An
 * interlaced PNG or a progressive JPEG makes the decoder hold the whole picture whatever the sample size. A picture
 * at the cap still decodes to tens of megabytes, while one past it cost a receiver up to half a gigabyte.
 *
 * Every picture Knit makes fits under the cap. Photos are at most 1280 px on the long side, pass-through included,
 * animations at most 512 px, and a pack's stickers 512². No honest sender's picture is refused.
 *
 * An unreadable header is refused because, from API 28 on, `BitmapFactory` and `ImageDecoder` share the platform's
 * codecs. A header the bounds pass cannot size is one no decoder here would draw.
 *
 * The check holds only for bytes that reach a decoder. A fetcher that decodes for itself and returns an
 * `ImageFetchResult` skips every decoder, and `ImageRequest.decoderFactory` is placed ahead of this one. So no fetcher
 * of ours decodes, and no request sets a decoder.
 */
internal class PeerBoundDecoder private constructor(
    private val size: Pair<Int, Int>?,
) : Decoder {
    override suspend fun decode(): DecodeResult = throw PastBoundPicture(size)

    /** The factory [knitImageComponents] registers first. */
    class Factory : Decoder.Factory {
        override fun create(
            result: SourceFetchResult,
            options: Options,
            imageLoader: ImageLoader,
        ): Decoder? {
            // `peek()` reads ahead without consuming, so the decoder that runs next still sees the whole picture.
            val header =
                result.source
                    .source()
                    .peek()
                    .inputStream()
            val size = declaredSize(header)
            if (size != null && !declaresTooMany(size.first, size.second, PEER_MAX_DECLARED_PIXELS)) return null
            Log.w(TAG, "picture refused before decode: declares ${size?.let { "${it.first} × ${it.second}" } ?: "no readable size"}")
            return PeerBoundDecoder(size)
        }
    }

    private companion object {
        const val TAG = "PeerBoundDecoder"
    }
}

/** A picture [PeerBoundDecoder] refused: its header declares [size], or nothing readable when null. */
internal class PastBoundPicture(
    val size: Pair<Int, Int>?,
) : IllegalStateException("picture past the peer bound: ${size?.let { "${it.first} × ${it.second}" } ?: "unreadable header"}")

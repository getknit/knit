package app.getknit.knit.ui.image

import app.getknit.knit.data.sticker.StickerPackDao
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import okio.Buffer

/**
 * Coil model for a sticker of a pack another app handed Knit (ADR 2026-12.xhy9): sticker [stickerId] of the pack kept
 * under [packKey], of type [mime]. Resolved by [PackStickerFetcher] from the pack's own rows, and keyed on the pair.
 */
data class PackStickerImage(
    val packKey: String,
    val stickerId: String,
    val mime: String,
)

/**
 * Loads a [PackStickerImage]'s bytes from the encrypted database into an in-memory source, as [BlobFetcher] does a
 * blob's. The loader takes no URI of any kind (see `KnitApplication`): the bytes are the ones the import checked and
 * kept, never the provider the caller named. `fetch()` runs on Coil's IO dispatcher, so the database read is safe here.
 */
class PackStickerFetcher(
    private val packs: StickerPackDao,
    private val data: PackStickerImage,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val bytes = packs.bytes(data.packKey, data.stickerId) ?: return null
        return SourceFetchResult(
            source = ImageSource(source = Buffer().apply { write(bytes) }, fileSystem = options.fileSystem),
            mimeType = data.mime,
            dataSource = DataSource.MEMORY,
        )
    }

    class Factory(
        private val packs: StickerPackDao,
    ) : Fetcher.Factory<PackStickerImage> {
        override fun create(
            data: PackStickerImage,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher = PackStickerFetcher(packs, data, options)
    }
}

/**
 * Memory-cache key for a [PackStickerImage]: the pack and the sticker, kept apart from the blob hashes. A pack's update
 * may change a sticker's bytes under the same id; the cache then shows the old picture until the process ends, which
 * costs a stale thumbnail and never a wrong send (a send reads the rows).
 */
class PackStickerKeyer : Keyer<PackStickerImage> {
    override fun key(
        data: PackStickerImage,
        options: Options,
    ): String = "pack:${data.packKey}/${data.stickerId}"
}

package app.getknit.knit.ui.image

import app.getknit.knit.data.blob.BlobDao
import app.getknit.knit.data.peer.PeerLocalPhotoDao
import app.getknit.knit.mesh.crypto.AttachmentCrypto
import app.getknit.knit.mesh.crypto.b64d
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import okio.Buffer

/**
 * Coil [Fetcher] that loads a [BlobImage]'s bytes from the encrypted `blobs` table and exposes them as
 * an **in-memory** [ImageSource]. The bytes are never written to disk: the buffer-backed source keeps
 * decoding in RAM and Coil's disk cache is disabled (see `KnitApplication`), so decrypted images don't
 * leak to storage. `fetch()` runs on Coil's IO fetch dispatcher, so the suspending DB read is safe here.
 *
 * A plaintext hash `blobs` does not hold is looked up in [localPhotos], the photos the user gave peers on this phone
 * (ADR 2026-12.zffz): their bytes are kept out of `blobs` so the mesh never serves them, and a face names either by one
 * SHA-256 hash, so every avatar draws a local photo without knowing it is one.
 */
class BlobFetcher(
    private val blobs: BlobDao,
    private val localPhotos: PeerLocalPhotoDao?,
    private val data: BlobImage,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val raw = blobs.bytes(data.hash) ?: localFace() ?: return null
        // Encrypted attachment: the stored bytes are ciphertext; decrypt in memory before decoding.
        val bytes =
            if (data.key != null) {
                AttachmentCrypto.open(raw, b64d(data.key)) ?: return null
            } else {
                raw
            }
        return SourceFetchResult(
            source =
                ImageSource(
                    source = Buffer().apply { write(bytes) },
                    fileSystem = options.fileSystem,
                ),
            mimeType = data.mime,
            dataSource = DataSource.MEMORY,
        )
    }

    // A local photo is plaintext, so an encrypted attachment's hash never falls through to one.
    private suspend fun localFace(): ByteArray? = if (data.key == null) localPhotos?.bytes(data.hash) else null

    class Factory(
        private val blobs: BlobDao,
        private val localPhotos: PeerLocalPhotoDao? = null,
    ) : Fetcher.Factory<BlobImage> {
        override fun create(
            data: BlobImage,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher = BlobFetcher(blobs, localPhotos, data, options)
    }
}

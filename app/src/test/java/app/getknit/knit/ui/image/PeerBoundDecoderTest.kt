package app.getknit.knit.ui.image

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.getknit.knit.data.LinkCardStore
import app.getknit.knit.data.RoomDbTest
import app.getknit.knit.data.blankPng
import app.getknit.knit.data.blob.BlobEntity
import app.getknit.knit.data.peer.PeerLocalPhotoDao
import app.getknit.knit.data.sticker.StickerPackEntity
import app.getknit.knit.data.sticker.StickerPackItemEntity
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.request.allowHardware
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.FileSystem
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/**
 * [PeerBoundDecoder] (#401): a picture whose header declares more than 2048² pixels is refused before any decoder
 * runs, from each of the loader's four sources (a blob, a card's picture, a pack sticker, inline bytes), while every
 * picture Knit sends still draws. Native graphics, so the platform's own codecs read the headers, as on a phone.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PeerBoundDecoderTest : RoomDbTest() {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private val cards = mockk<LinkCardStore>()

    private val loader by lazy {
        ImageLoader
            .Builder(context)
            .diskCache(null)
            .memoryCache(null)
            .components { knitImageComponents(db.blobDao(), cards, db.stickerPackDao(), db.peerLocalPhotoDao()) }
            .build()
    }

    @Test
    fun aHeaderPastTheCapIsRefusedBeforeAnyDecode() {
        for (png in listOf(blankPng(2049, 2048, interlaced = true), blankPng(PAST_THIN_W, PAST_THIN_H))) {
            val decoder = checkNotNull(create(png)) { "${png.size} bytes passed" }
            val thrown = runCatching { runBlocking { decoder.decode() } }.exceptionOrNull()
            assertTrue("$thrown", thrown is PastBoundPicture)
        }
    }

    @Test
    fun aHeaderThatWillNotReadIsRefused() {
        assertNotNull(create(ByteArray(64) { it.toByte() }))
    }

    @Test
    fun whatKnitSendsPassesToTheNextDecoder() {
        assertNull(create(blankPng(2048, 2048, interlaced = true)))
        assertNull(create(photoJpeg()))
    }

    @Test
    fun inlineBytesPastTheCapFailTheRequest() =
        runBlocking {
            val refused = load(blankPng(2049, 2048, interlaced = true))
            assertTrue("$refused", refused is ErrorResult && refused.throwable is PastBoundPicture)
            assertTrue(load(blankPng(2048, 2048, interlaced = true)) is SuccessResult)
        }

    @Test
    fun aBlobPastTheCapFailsTheRequest() =
        runBlocking {
            db.blobDao().insert(BlobEntity(PAST, "image/png", blankPng(2049, 2048, interlaced = true)))
            db.blobDao().insert(BlobEntity(AT_CAP, "image/png", blankPng(2048, 2048, interlaced = true)))
            val refused = load(BlobImage(PAST, "image/png"))
            assertTrue("$refused", refused is ErrorResult && refused.throwable is PastBoundPicture)
            val drawn = load(BlobImage(AT_CAP, "image/png"))
            assertTrue("$drawn", drawn is SuccessResult)
        }

    // ADR 2026-12.zffz: a face names the user's own photo for a peer by the same hash as a blob, kept out of `blobs`.
    @Test
    fun aLocalPhotoDrawsByItsHashButNeverForAnEncryptedAttachment() =
        runBlocking {
            db.peerLocalPhotoDao().upsert("peer", LOCAL, photoJpeg(), 0L)
            val drawn = load(BlobImage(LOCAL))
            assertTrue("$drawn", drawn is SuccessResult)
            // An encrypted attachment's hash names ciphertext in `blobs`: a missing one is never looked up in the local
            // table. Asked of the fetcher itself, since a decrypt that fails would hide a lookup behind the same null.
            val localPhotos = mockk<PeerLocalPhotoDao>()
            val keyed = BlobImage(LOCAL, key = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
            assertNull(BlobFetcher(db.blobDao(), localPhotos, keyed, Options(context)).fetch())
            coVerify(exactly = 0) { localPhotos.bytes(any()) }
        }

    @Test
    fun aCardPicturePastTheCapFailsTheRequest() =
        runBlocking {
            coEvery { cards.imageBytes(PAST, null) } returns (blankPng(2049, 2048, interlaced = true) to "image/png")
            coEvery { cards.imageBytes(AT_CAP, null) } returns (blankPng(2048, 2048, interlaced = true) to "image/png")
            val refused = load(LinkCardImage(PAST))
            assertTrue("$refused", refused is ErrorResult && refused.throwable is PastBoundPicture)
            val drawn = load(LinkCardImage(AT_CAP))
            assertTrue("$drawn", drawn is SuccessResult)
        }

    @Test
    fun aPackStickerPastTheCapFailsTheRequest() =
        runBlocking {
            val packs = db.stickerPackDao()
            packs.putPack(StickerPackEntity(PACK, "caller", "cert", "Caller", "pack", 1, "Pack", "Publisher", 0L, 0L))
            packs.insertItems(
                listOf(
                    StickerPackItemEntity(PACK, PAST, 0, "", "image/png", false, blankPng(2049, 2048, interlaced = true)),
                    StickerPackItemEntity(PACK, AT_CAP, 1, "", "image/png", false, blankPng(2048, 2048, interlaced = true)),
                ),
            )
            val refused = load(PackStickerImage(PACK, PAST, "image/png"))
            assertTrue("$refused", refused is ErrorResult && refused.throwable is PastBoundPicture)
            val drawn = load(PackStickerImage(PACK, AT_CAP, "image/png"))
            assertTrue("$drawn", drawn is SuccessResult)
        }

    private fun create(bytes: ByteArray) =
        PeerBoundDecoder.Factory().create(
            SourceFetchResult(
                source = ImageSource(Buffer().write(bytes), FileSystem.SYSTEM),
                mimeType = null,
                dataSource = DataSource.MEMORY,
            ),
            Options(context),
            loader,
        )

    private suspend fun load(model: Any): ImageResult =
        loader.execute(
            ImageRequest
                .Builder(context)
                .data(model)
                .size(SCREEN)
                .allowHardware(false)
                .build(),
        )

    // A 1280 × 960 JPEG, the largest photo Knit sends.
    private fun photoJpeg(): ByteArray {
        val bitmap = Bitmap.createBitmap(PHOTO, PHOTO * 3 / 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }
}

private const val PAST_THIN_W = 1279
private const val PAST_THIN_H = 200_000
private const val PHOTO = 1280
private const val SCREEN = 512
private const val PAST = "past"
private const val AT_CAP = "at-cap"
private const val PACK = "pack-key"
private const val LOCAL = "local-photo"

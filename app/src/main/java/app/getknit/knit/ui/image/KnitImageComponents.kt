package app.getknit.knit.ui.image

import app.getknit.knit.data.LinkCardStore
import app.getknit.knit.data.blob.BlobDao
import app.getknit.knit.data.peer.PeerLocalPhotoDao
import app.getknit.knit.data.sticker.StickerPackDao
import coil3.ComponentRegistry
import coil3.gif.AnimatedImageDecoder

/**
 * The app-wide Coil loader's components (`KnitApplication.newImageLoader`).
 *
 * Images come only from the encrypted database:
 * - blobs, through [BlobFetcher] and [BlobKeyer], and the photos the user gave peers on this phone, which it finds by the
 *   same hash (ADR 2026-12.zffz);
 * - the picture inside a link-preview card, from the card store, through [LinkCardFetcher] and [LinkCardKeyer];
 * - a sticker of a pack another app handed Knit, from the pack's own rows, through [PackStickerFetcher] and
 *   [PackStickerKeyer] (ADR 2026-12.xhy9);
 * - a video's inline poster, as plain bytes through Coil's own `ByteArrayFetcher`.
 *
 * There is deliberately no network fetcher, so nothing in the app can load a URL.
 *
 * [PeerBoundDecoder] comes first among the decoders, so every picture's header passes the peer cap before any decoder
 * runs (#401). The animated decoder keeps GIFs and WebPs animating.
 */
internal fun ComponentRegistry.Builder.knitImageComponents(
    blobs: BlobDao,
    linkCards: LinkCardStore,
    packs: StickerPackDao,
    localPhotos: PeerLocalPhotoDao? = null,
): ComponentRegistry.Builder =
    apply {
        add(BlobKeyer())
        add(BlobFetcher.Factory(blobs, localPhotos))
        add(LinkCardKeyer())
        add(LinkCardFetcher.Factory(linkCards))
        add(PackStickerKeyer())
        add(PackStickerFetcher.Factory(packs))
        add(PeerBoundDecoder.Factory())
        add(AnimatedImageDecoder.Factory())
    }

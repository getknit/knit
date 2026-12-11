package app.getknit.knit.moderation

import android.graphics.Bitmap
import android.util.Log
import app.getknit.knit.data.blob.BlobVerdictDao
import app.getknit.knit.data.blob.BlobVerdictEntity
import app.getknit.knit.data.declaresPastPeerBound
import app.getknit.knit.data.decodeBoundedFromBytes
import app.getknit.knit.data.video.VideoAttachment
import app.getknit.knit.data.video.VideoFrames
import app.getknit.knit.mesh.protocol.LinkPreviewBlob
import kotlinx.coroutines.flow.Flow
import java.util.Locale

/**
 * On-device attachment-moderation service: screens images against [imageModerator] and caches the NSFW verdict
 * by content hash in [verdicts]. Extracted from `BlobRepository` so the data layer no longer invokes the
 * classifier (`docs/ARCHITECTURE_REVIEW.md` #16). Screening always runs; the content-filtering setting only
 * gates receive-side *hiding* (the chat blur and the avatar-adoption decision), not the scan.
 *
 * The name predates link-preview cards. A card ([LinkPreviewBlob]) is an attachment whose bytes are a container
 * rather than a picture, so [screenAttachment] opens it and screens what is inside — its picture against
 * [imageModerator], its title and description against [textModeration], the way the message body is — into
 * **one** verdict under the blob's hash. One verdict because the UI has one question ("hide this
 * attachment?") and one place to ask it; a card whose text or picture trips either classifier hides whole.
 *
 * The send side screens to gate a confirm/block ([isImageExplicit], cached nowhere); the receive side caches
 * the verdict for a stored blob ([screenImage] / [screenAttachment]) so each received attachment is scanned at
 * most once. For an E2E attachment the stored bytes are ciphertext, so the caller decrypts first and passes
 * the plaintext under the ciphertext hash (see `InboundPipeline.screenHeldAttachment`).
 */
class ImageScreeningService(
    private val imageModerator: ImageModerator,
    private val verdicts: BlobVerdictDao,
    private val textModeration: ScopedTextModerator,
) {
    /** Hashes flagged as explicit by on-device screening; the chat UI blurs these attachments. */
    fun observeFlaggedHashes(): Flow<List<String>> = verdicts.observeFlaggedHashes()

    /**
     * Send-side screen: true if the image in [bytes] is classified explicit. Run for a picture bound for the
     * Nearby room (which blocks a flagged one) and for an avatar or group photo being set, never for a DM or a
     * group (ADR 2026-10.9rh6), and **not** gated by the content-filtering setting, which only governs
     * receive-side hiding. [bytes] are the exact bytes that
     * will be stored and transmitted, decoded here at the same [SCREEN_MAX_DIM] bound the receive-side
     * screen uses — so the sender and recipient classify byte-identical input and reach the same verdict
     * (the screen reflects what is actually sent, not the sharper, full-resolution pre-JPEG source
     * bitmap). Fail-open (returns false) when the bytes can't be decoded; no verdict
     * is cached here (the receive side caches by the stored/ciphertext hash, see [screenImage]).
     */
    suspend fun isImageExplicit(bytes: ByteArray): Boolean {
        val bitmap = decodeBoundedFromBytes(bytes, SCREEN_MAX_DIM) ?: return false
        val verdict = imageModerator.classify(bitmap)
        Log.d(
            TAG,
            "outgoing image score=${verdict.score} flagged=${verdict.flagged} " +
                "size=${bitmap.width}x${bitmap.height}",
        )
        return verdict.flagged
    }

    /**
     * Receive-side screening for any held plaintext attachment, routed by what **our own row** says it is:
     * a link-preview card is opened and screened as a card ([screenLinkPreview]); everything else is screened
     * as an image ([screenImage]) — which is also what an attachment with no row at all gets, on the safe side.
     * [isRoom] selects the text classifier for a card: the Nearby room's, or the one DMs and groups use.
     */
    suspend fun screenAttachment(
        hash: String,
        bytes: ByteArray,
        mime: String?,
        isRoom: Boolean,
    ) {
        when {
            mime == LinkPreviewBlob.MIME -> screenLinkPreview(hash, bytes, isRoom)
            mime?.startsWith(VIDEO_PREFIX) == true -> screenVideo(hash, bytes)
            else -> screenImage(hash, bytes)
        }
    }

    /**
     * Send-side screen for a short video bound for the Nearby room (ADR 2026-10.hmfe): its [poster] and
     * [VIDEO_SAMPLES] frames spread across [bytes], each through the image classifier; explicit if any one is. Like
     * [isImageExplicit], fail-open on frames that do not decode, and nothing cached.
     */
    suspend fun isVideoExplicit(
        bytes: ByteArray,
        poster: ByteArray,
    ): Boolean {
        if (poster.isNotEmpty() && isImageExplicit(poster)) return true
        val frames = videoFrameVerdicts(bytes)
        val flagged = frames.any { it.flagged }
        Log.d(TAG, "outgoing video frames=${frames.size} flagged=$flagged scores=${frames.scores()}")
        return flagged
    }

    /**
     * Receive-side screen for a held video, cached under [hash] like [screenImage]: [VIDEO_SAMPLES] frames, flagged
     * if any one is. Bytes with no frame to read go to [screenImage] instead: the MIME is the sender's claim, and a
     * picture labelled a video must still meet the image screen. A clip longer than any Knit sends
     * ([VideoAttachment.MAX_SCREENED_DURATION_MS]) is flagged unscreened: its frames would cost what its sender chose.
     */
    suspend fun screenVideo(
        hash: String,
        bytes: ByteArray,
    ) {
        if (verdicts.find(hash) != null) return
        val durationMs = VideoFrames.meta(bytes)?.durationMs
        if (durationMs != null && durationMs > VideoAttachment.MAX_SCREENED_DURATION_MS) {
            Log.d(TAG, "incoming video hash=$hash duration=$durationMs longer than Knit sends: flagged unscreened")
            verdicts.upsert(BlobVerdictEntity(hash, flagged = true, score = 0f))
            return
        }
        val frames = videoFrameVerdicts(bytes)
        // No video in them: screened as the picture they may be, so a mislabel can only pick a screen, not skip one.
        if (frames.isEmpty()) return screenImage(hash, bytes)
        val flagged = frames.any { it.flagged }
        Log.d(TAG, "incoming video hash=$hash frames=${frames.size} flagged=$flagged scores=${frames.scores()}")
        verdicts.upsert(BlobVerdictEntity(hash, flagged, frames.maxOf { it.score }))
    }

    /**
     * [VIDEO_SAMPLES] frames spread across [bytes], each through the image classifier, in clip order; empty when no
     * frame decodes. What [isVideoExplicit] and [screenVideo] judge by, and what `VideoScreeningInstrumentedTest`
     * reads each frame's score from.
     */
    suspend fun videoFrameVerdicts(bytes: ByteArray): List<ImageVerdict> {
        val frames = VideoFrames.sample(bytes, VIDEO_SAMPLES, SCREEN_MAX_DIM)
        return try {
            frames.map { imageModerator.classify(it) }
        } finally {
            frames.forEach(Bitmap::recycle)
        }
    }

    /**
     * Receive-side screen for a video's inline poster (ADR 2026-10.hmfe), the picture its bubble shows before the
     * bytes land: true when explicit. Nothing cached here: the caller marks the row that shows it, so the verdict goes
     * with the message, and the poster's verdict never stands in for the frames [screenVideo] judges later.
     */
    suspend fun isPosterExplicit(poster: ByteArray): Boolean {
        if (declaresPastPeerBound(poster)) return true.also { Log.d(TAG, "incoming poster past the peer bound: flagged unread") }
        val bitmap = decodeBoundedFromBytes(poster, SCREEN_MAX_DIM) ?: return false
        val verdict = imageModerator.classify(bitmap)
        Log.d(TAG, "incoming poster score=${verdict.score} flagged=${verdict.flagged}")
        return verdict.flagged
    }

    /** Each frame's score, in clip order, for the log: a near miss under the threshold shows there. */
    private fun List<ImageVerdict>.scores(): String = joinToString(",") { "%.3f".format(Locale.ROOT, it.score) }

    /**
     * Receive-side screening for a stored blob: when no verdict is cached yet for [hash], decode [bytes]
     * (first frame for a GIF), classify, and cache the verdict under [hash]. Always runs (not gated by
     * the content-filtering setting): the cached verdict drives the avatar-adoption decision and the
     * chat's reactive blur/collapse, the latter gated at display time by the setting so toggling it flips
     * already-received content without re-scanning. Idempotent per hash, so the same image arriving via
     * multiple messages/hops is scanned once. No-op when the bytes can't be decoded. For a plaintext
     * image (avatar / broadcast attachment) [bytes] are the stored blob's bytes; for an E2E attachment
     * the caller decrypts the ciphertext blob first and passes the plaintext while still keying by the
     * ciphertext [hash] (see `InboundPipeline.screenHeldAttachment`).
     *
     * A picture whose header declares more than any Knit sends ([declaresPastPeerBound]) is not decoded and is
     * flagged unread (#399): the screen will not hold the memory its decode costs, and a picture it skipped would
     * still render, unscreened, where one that does not decode renders nothing.
     */
    suspend fun screenImage(
        hash: String,
        bytes: ByteArray,
    ) {
        if (verdicts.find(hash) != null) return
        if (declaresPastPeerBound(bytes)) {
            Log.d(TAG, "incoming image hash=$hash past the peer bound: flagged unread")
            verdicts.upsert(BlobVerdictEntity(hash, flagged = true, score = UNREAD_SCORE))
            return
        }
        val bitmap = decodeBoundedFromBytes(bytes, SCREEN_MAX_DIM) ?: return
        val verdict = imageModerator.classify(bitmap)
        Log.d(
            TAG,
            "incoming image hash=$hash score=${verdict.score} flagged=${verdict.flagged} " +
                "size=${bitmap.width}x${bitmap.height}",
        )
        verdicts.upsert(BlobVerdictEntity(hash, verdict.flagged, verdict.score))
    }

    /**
     * A card's receive-side screen: its picture (if any) through the image classifier and its title and
     * description through the text classifier for this scope, folded into one verdict under [hash]. A container
     * that does not decode gets no verdict, like an image that does not decode — it renders nothing anyway.
     * Idempotent per hash, like [screenImage].
     */
    private suspend fun screenLinkPreview(
        hash: String,
        bytes: ByteArray,
        isRoom: Boolean,
    ) {
        if (verdicts.find(hash) != null) return
        val card = LinkPreviewBlob.decodeOrNull(bytes) ?: return
        val unread = card.image?.let(::declaresPastPeerBound) == true
        val picture =
            card.image
                ?.takeUnless { unread }
                ?.let { decodeBoundedFromBytes(it, SCREEN_MAX_DIM) }
                ?.let { imageModerator.classify(it) }
        val text = textModeration.classify(card.moderationText(), isRoom)
        val flagged = unread || picture?.flagged == true || text.flagged
        Log.d(TAG, "incoming card hash=$hash picture=${picture?.flagged} text=${text.flagged} flagged=$flagged")
        verdicts.upsert(BlobVerdictEntity(hash, flagged, if (unread) UNREAD_SCORE else maxOf(picture?.score ?: 0f, text.score)))
    }

    /** Whether [hash] has a cached verdict marking it explicit (used to refuse adopting a flagged avatar). */
    suspend fun isImageFlagged(hash: String): Boolean = verdicts.find(hash)?.flagged == true

    companion object {
        private const val TAG = "ImageModeration"

        private const val VIDEO_PREFIX = "video/"

        /** Frames a video is screened by: one every five seconds or so of a 61 s clip. */
        const val VIDEO_SAMPLES = 12

        // Screening downsamples to the model's input anyway; bound the decode so a peer-supplied image
        // can't OOM before classification.
        private const val SCREEN_MAX_DIM = 512

        /** The score a picture flagged unread is cached with: no classifier ran, so it is the most a verdict says. */
        private const val UNREAD_SCORE = 1f
    }
}

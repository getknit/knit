package app.getknit.knit.data.sticker

import app.getknit.knit.data.AttachmentStore
import app.getknit.knit.data.sticker.StickerPackContract.Reason
import app.getknit.knit.data.sticker.StickerPackContract.Refusal
import app.getknit.knit.data.sticker.StickerPackContract.Request
import app.getknit.knit.data.sticker.StickerPackContract.Result
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The app a request came from, as Android names it: its [packageName] (`Activity.getCallingPackage`), never a claim in
 * the request, and its [label] for Settings. [certSha256] is the SHA-256 of the certificate it is signed with now (of
 * every signer, sorted and joined, when it has several): the pin a pack it stores takes. [lineage] is every certificate
 * it has proven it was signed with, its rotation history (the search `PackageManager.hasSigningCertificate` makes); a
 * pack it already holds may be replaced only when that pack's pin is among them.
 */
data class StickerPackCaller(
    val packageName: String,
    val certSha256: String,
    val label: String,
    val lineage: Set<String>,
)

/** What reading one sticker from the caller gave. */
sealed interface StickerSourceRead {
    class Bytes(
        val bytes: ByteArray,
    ) : StickerSourceRead

    /** More than the bound allowed. */
    data object TooLarge : StickerSourceRead

    /** No grant, no such item, or the provider threw. */
    data object Unreadable : StickerSourceRead
}

/** Reads one sticker from the URI a request named, at most [max] bytes. */
fun interface StickerSourceReader {
    suspend fun read(
        uri: String,
        max: Int,
    ): StickerSourceRead
}

/**
 * The sticker-pack import (`docs/STICKER_PACKS.md`, ADR 2026-12.xhy9) in two steps, either side of the person's consent.
 *
 * [before] needs nothing read from the caller: a pack held under the caller's key whose pin is not in the caller's
 * signing lineage refuses, one held at the same or a later version is [Result.Unchanged] at once, and anything else
 * asks. [import] runs only after the person agreed: each sticker is read, bounded in size and time (each read by the
 * [reader], all of them by [deadlineMs]), and put through Knit's sticker door ([door], `AttachmentStore.stickerBytes`),
 * and the pack is kept as those bytes — so every send passes them through unchanged — or not at all: one sticker that
 * is not a sticker refuses the whole pack, so what Knit keeps is what the caller showed. The same check [before] made
 * runs again inside the store's write ([StickerPackStore.replace]), against the row that write replaces. A stored pack
 * takes the caller's current certificate as its pin, so a key the caller has rotated away from cannot update it later.
 */
class StickerPackImporter(
    private val store: StickerPackStore,
    private val reader: StickerSourceReader,
    private val door: (ByteArray) -> AttachmentStore.StickerBytes?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val work: CoroutineDispatcher = Dispatchers.Default,
    private val deadlineMs: Long = StickerPackContract.IMPORT_DEADLINE_MS,
) {
    /** What to do before anything is read. */
    sealed interface Before {
        /** Ask the person; [update] when this replaces a pack already held. */
        data class Ask(
            val update: Boolean,
        ) : Before

        data class Done(
            val outcome: Outcome,
        ) : Before
    }

    /** How a request ended: [result], with the [refusal] that refused it. */
    data class Outcome(
        val result: Result,
        val refusal: Refusal? = null,
    ) {
        companion object {
            fun refused(
                reason: Reason,
                index: Int? = null,
            ) = Outcome(Result.Refused, Refusal(reason, index))
        }
    }

    suspend fun before(
        request: Request,
        caller: StickerPackCaller,
    ): Before {
        val held = store.held(StickerPackContract.packKey(caller.packageName, request.packId))
        return verdict(held, request, caller)?.let { Before.Done(it) } ?: Before.Ask(update = held != null)
    }

    suspend fun import(
        request: Request,
        caller: StickerPackCaller,
    ): Outcome {
        val key = StickerPackContract.packKey(caller.packageName, request.packId)
        var reaching = 0
        val read =
            withTimeoutOrNull(deadlineMs) { readEach(request, key) { reaching = it } }
                ?: return Outcome.refused(Reason.Unreadable, reaching)
        val items =
            when (read) {
                is Read.Kept -> read.items
                is Read.Refused -> return read.outcome
            }
        val now = clock()
        val pack =
            StickerPackEntity(
                packKey = key,
                callerPackage = caller.packageName,
                callerCertSha256 = caller.certSha256,
                callerLabel = caller.label,
                packId = request.packId,
                version = request.version,
                title = request.title,
                publisher = request.publisher,
                addedAt = now,
                updatedAt = now,
            )
        // Not cancellable once begun: a Back that lands mid-write must not leave a pack kept and a caller told otherwise.
        val replaced = withContext(NonCancellable) { store.replace(pack, items) { held -> verdict(held, request, caller) } }
        return when (replaced) {
            is Replaced.Stored -> Outcome(if (replaced.previous == null) Result.Added else Result.Updated)
            is Replaced.Vetoed -> replaced.outcome
            Replaced.Full -> Outcome.refused(Reason.StorageFull)
        }
    }

    /** How a request ends because of the pack [held] under its key, or null when it may go on to replace it. */
    private fun verdict(
        held: StickerPackEntity?,
        request: Request,
        caller: StickerPackCaller,
    ): Outcome? =
        when {
            held == null -> null
            held.callerCertSha256 !in caller.lineage -> Outcome.refused(Reason.SignerChanged)
            held.version >= request.version -> Outcome(Result.Unchanged)
            else -> null
        }

    private sealed interface Read {
        class Kept(
            val items: List<StickerPackItemEntity>,
        ) : Read

        class Refused(
            val outcome: Outcome,
        ) : Read
    }

    /** Each sticker read and put through the door, in order; [at] hears which one is being read. */
    @Suppress("ReturnCount") // one refusal per sticker rule
    private suspend fun readEach(
        request: Request,
        key: String,
        at: (Int) -> Unit,
    ): Read {
        val items = ArrayList<StickerPackItemEntity>(request.stickers.size)
        for ((i, sticker) in request.stickers.withIndex()) {
            at(i)
            val raw =
                when (val read = reader.read(sticker.uri, StickerPackContract.MAX_STICKER_BYTES)) {
                    is StickerSourceRead.Bytes -> read.bytes
                    StickerSourceRead.TooLarge -> return Read.Refused(Outcome.refused(Reason.TooLarge, i))
                    StickerSourceRead.Unreadable -> return Read.Refused(Outcome.refused(Reason.Unreadable, i))
                }
            // The door decodes another app's bytes in Knit's own process, the one the mesh runs in. Whatever a codec
            // throws on them, an OutOfMemoryError included, is that sticker refused, never the process taken down.
            val kept =
                withContext(work) { runCatching { door(raw) }.getOrNull() }
                    ?: return Read.Refused(Outcome.refused(Reason.InvalidSticker, i))
            if (kept.bytes.size > StickerPackContract.MAX_STICKER_BYTES) return Read.Refused(Outcome.refused(Reason.TooLarge, i))
            items +=
                StickerPackItemEntity(
                    packKey = key,
                    stickerId = sticker.id,
                    ord = i,
                    label = sticker.label,
                    mime = kept.mime,
                    animated = kept.animated,
                    bytes = kept.bytes,
                )
        }
        return Read.Kept(items)
    }
}

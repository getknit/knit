package app.getknit.knit.data.sticker

import app.getknit.knit.TextLimits

/**
 * The sticker-pack import's contract with other apps (`docs/STICKER_PACKS.md`, ADR 2026-12.xhy9): the action, the
 * extras a request carries, the result Knit hands back, and the bounds. Public by design: any app may offer Knit a pack,
 * and Knit's own code names no app that does.
 *
 * Pure Kotlin, no Android, so [parse] is JVM-tested in `StickerPackContractTest`.
 */
object StickerPackContract {
    const val ACTION = "app.getknit.knit.action.ADD_STICKER_PACK"

    /**
     * The contract this Knit speaks. A request carries the number it was written to; a later contract only adds to an
     * earlier one and says so with a higher number. Knit takes any contract up to this one, answers one above it
     * [Reason.Unsupported], and hands this number back in every result ([EXTRA_CONTRACT]), so a caller learns what it may
     * ask for.
     */
    const val VERSION = 1

    private const val EXTRA = "app.getknit.knit.extra."
    const val EXTRA_CONTRACT = EXTRA + "CONTRACT"
    const val EXTRA_PACK_ID = EXTRA + "PACK_ID"
    const val EXTRA_PACK_VERSION = EXTRA + "PACK_VERSION"
    const val EXTRA_PACK_TITLE = EXTRA + "PACK_TITLE"
    const val EXTRA_PACK_PUBLISHER = EXTRA + "PACK_PUBLISHER"
    const val EXTRA_STICKER_IDS = EXTRA + "STICKER_IDS"
    const val EXTRA_STICKER_LABELS = EXTRA + "STICKER_LABELS"
    const val EXTRA_RESULT = EXTRA + "RESULT"
    const val EXTRA_REASON = EXTRA + "REASON"
    const val EXTRA_INDEX = EXTRA + "INDEX"

    const val MAX_STICKERS = 120
    const val MAX_ID = 64
    const val MAX_TITLE = 48
    const val MAX_PUBLISHER = 48
    const val MAX_LABEL = 64

    /** The most one sticker may be, read from the caller or kept after Knit's sticker door. */
    const val MAX_STICKER_BYTES = 256 * 1024

    /** How long one sticker's read may take, and all of a pack's together, before the pack is [Reason.Unreadable]. */
    const val READ_TIMEOUT_MS = 10_000L
    const val IMPORT_DEADLINE_MS = 60_000L

    /** The most packs Knit keeps, and the most bytes all of them may take together. */
    const val MAX_PACKS = 50
    const val MAX_TOTAL_BYTES = 32L * 1024 * 1024

    private val ID = Regex("[a-z0-9._-]{1,$MAX_ID}")

    /** What the caller hears back, as `EXTRA_RESULT`. */
    enum class Result(
        val wire: String,
        val ok: Boolean,
    ) {
        Added("added", true),
        Updated("updated", true),
        Unchanged("unchanged", true),
        Declined("declined", false),
        Refused("refused", false),
    }

    /** Why a request was refused, as `EXTRA_REASON`. */
    enum class Reason(
        val wire: String,
    ) {
        NotReady("not_ready"),
        NoCaller("no_caller"),
        BadRequest("bad_request"),

        /** A contract above [VERSION]: the caller may ask again with one this Knit speaks. */
        Unsupported("unsupported_contract"),
        TooMany("too_many"),
        TooLarge("too_large"),

        /** A sticker that would not read: no grant, a provider that threw, or one past the read's time bounds. */
        Unreadable("unreadable"),

        /** A sticker that read but is not a sticker. */
        InvalidSticker("invalid_sticker"),
        SignerChanged("signer_changed"),
        StorageFull("storage_full"),
    }

    /** A refusal, with the sticker it is about when there is one ([index], counted from 0 in the caller's order). */
    data class Refusal(
        val reason: Reason,
        val index: Int? = null,
    )

    /** One sticker of a request: its [id], its [label] and the [uri] it is read from, as the caller wrote them. */
    data class RequestedSticker(
        val id: String,
        val label: String,
        val uri: String,
    )

    /** A request whose shape holds. Nothing in it has been read from the caller's provider yet. */
    data class Request(
        val packId: String,
        val version: Int,
        val title: String,
        val publisher: String,
        val stickers: List<RequestedSticker>,
    )

    /** Either a [Request] or the [Refusal] its shape earned. */
    sealed interface Parsed {
        data class Ok(
            val request: Request,
        ) : Parsed

        data class Refused(
            val refusal: Refusal,
        ) : Parsed
    }

    /**
     * A request's shape, checked before anything is read or shown: the contract number, the pack's id, version, title
     * and publisher, and one id, label and URI per sticker. [uris] are the `ClipData` items' URIs as strings (null for an
     * item with none); [admits] is whether Knit may read one at all (`StickerPackImportActivity.parse`: `OutsideUris`,
     * so never a `file://` URI or one on Knit's own provider, and only one on a provider the caller's own package owns).
     *
     * The title, publisher and labels are another app's words, so each goes through [TextLimits.cleanReceived] (control
     * and direction-override characters out, one line). One that is blank, or over its bound before cleaning, refuses
     * rather than being cut: what Knit keeps is what the caller showed.
     */
    @Suppress("CyclomaticComplexMethod", "ReturnCount", "LongParameterList") // one check per rule, in the doc's order
    fun parse(
        contract: Int?,
        packId: String?,
        version: Int?,
        title: String?,
        publisher: String?,
        ids: List<String?>?,
        labels: List<String?>?,
        uris: List<String?>,
        admits: (String) -> Boolean,
    ): Parsed {
        fun bad(reason: Reason = Reason.BadRequest) = Parsed.Refused(Refusal(reason))
        if (contract == null || contract < 1) return bad()
        if (contract > VERSION) return bad(Reason.Unsupported)
        if (packId == null || !ID.matches(packId)) return bad()
        if (version == null || version < 1) return bad()
        val cleanTitle = text(title, MAX_TITLE) ?: return bad()
        val cleanPublisher = text(publisher, MAX_PUBLISHER) ?: return bad()
        if (uris.isEmpty()) return bad()
        if (uris.size > MAX_STICKERS) return bad(Reason.TooMany)
        if (ids == null || labels == null) return bad()
        if (ids.size != uris.size || labels.size != uris.size) return bad()
        val seen = HashSet<String>()
        val stickers =
            uris.mapIndexed { i, uri ->
                val id = ids[i]
                if (id == null || !ID.matches(id) || !seen.add(id)) return bad()
                val label = text(labels[i], MAX_LABEL) ?: return bad()
                if (uri == null || !admits(uri)) return bad()
                RequestedSticker(id = id, label = label, uri = uri)
            }
        return Parsed.Ok(Request(packId, version, cleanTitle, cleanPublisher, stickers))
    }

    /** [value] cleaned to one line, or null when it is missing, over [limit] as written, or blank once cleaned. */
    private fun text(
        value: String?,
        limit: Int,
    ): String? {
        if (value == null || value.length > limit) return null
        return TextLimits.cleanReceived(value, limit).takeIf { it.isNotBlank() }
    }

    /** The key a caller's pack is kept under: its package as Android named it, then the pack's own id. */
    fun packKey(
        callerPackage: String,
        packId: String,
    ): String = "$callerPackage/$packId"
}

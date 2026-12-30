package app.getknit.knit.ui.chat

import app.getknit.knit.mesh.protocol.BodyStyle
import app.getknit.knit.mesh.protocol.StyleSpan

/** A link at most this long is drawn as it was written; a longer one is shortened by [shortenLinks]. */
internal const val MAX_WHOLE_LINK = 60

/** How much of a shortened link is drawn before its ellipsis, unless its host alone is longer. */
internal const val SHORT_LINK_LENGTH = 40

private const val HTTPS = "https://"
private const val HTTP = "http://"

// The left-to-right mark keeps the ellipsis at the link's end in a right-to-left message, where a bare one is drawn before
// the host, as if the host's front had been cut.
private const val ELLIPSIS = "…\u200E"

/**
 * The text a bubble draws for a message, with its long links shortened ([shortenLinks]), and where each offset in the
 * written body falls in it. The written body stays what a tap, Copy and every other surface read.
 */
internal class ShownBody(
    val text: String,
    private val cuts: List<Cut>,
) {
    /** [from, to) of the written body is drawn as [with]. */
    internal data class Cut(
        val from: Int,
        val to: Int,
        val with: String = "",
    )

    /** Where a span starting at [offset] of the written body starts in [text]; inside a cut, before what replaced it. */
    fun start(offset: Int): Int = map(offset) { 0 }

    /** Where a span ending at [offset] of the written body ends in [text]; inside a cut, after what replaced it. */
    fun end(offset: Int): Int = map(offset) { it.with.length }

    private inline fun map(
        offset: Int,
        inside: (Cut) -> Int,
    ): Int {
        var shift = 0
        for (cut in cuts) {
            if (offset <= cut.from) break
            if (offset < cut.to) return cut.from + shift + inside(cut)
            shift += cut.with.length - (cut.to - cut.from)
        }
        return offset + shift
    }
}

/**
 * [body] as a bubble draws it: each of its [links] longer than [MAX_WHOLE_LINK] loses its `https://` and ends in an
 * ellipsis after [SHORT_LINK_LENGTH] characters, so a tracking link under a narrow picture takes a few lines, not a
 * screenful. The words drawn must still name the place a tap opens (GitLab #385), so:
 * - the host is always whole, however long, or `www.google.com.evil.example` could be cut to read as Google;
 * - a link whose host does not start with a letter or a digit is drawn as it was written: a browser skips the extra
 *   slashes of `https:///evil.example`, so the host it opens is not where [linkCuts] would look for it;
 * - `http://` stays, since it says the link is not a secure one;
 * - `https://` stays where it is what tells the link from the words it runs into (`google.com/https://evil.example`),
 *   so it goes only at the start of the body or after a plain space, tab or line break;
 * - `https://` stays too where the words after it could be reordered on screen: when the host starts with a digit, or
 *   when what is drawn is not all ASCII. The scheme's letters are what hold those left to right in a
 *   right-to-left message.
 *
 * A link any monospace span of [styles] touches is code, and is drawn as it was written.
 */
internal fun shortenLinks(
    body: String,
    links: List<UrlSpan>,
    styles: List<StyleSpan>,
): ShownBody {
    val code = styles.filter { it.style == BodyStyle.MONOSPACE }
    val cuts =
        links
            .filter { it.end - it.start > MAX_WHOLE_LINK && code.none { c -> c.start < it.end && it.start < c.end } }
            .flatMap { linkCuts(body, it) }
    if (cuts.isEmpty()) return ShownBody(body, emptyList())
    val text =
        buildString {
            var at = 0
            for (cut in cuts) {
                append(body, at, cut.from).append(cut.with)
                at = cut.to
            }
            append(body, at, body.length)
        }
    return ShownBody(text, cuts)
}

/** What [shortenLinks] cuts from one long [link] of [body]: nothing when it is all host, or its host is not where it looks. */
private fun linkCuts(
    body: String,
    link: UrlSpan,
): List<ShownBody.Cut> {
    val raw = body.substring(link.start, link.end)
    val secure = raw.startsWith(HTTPS, ignoreCase = true)
    val hostStart =
        when {
            secure -> HTTPS.length
            raw.startsWith(HTTP, ignoreCase = true) -> HTTP.length
            else -> 0
        }
    val hostEnd = raw.indexOfAny(AUTHORITY_ENDS, hostStart)
    if (hostEnd < 0 || !(raw[hostStart].isAsciiLetter() || raw[hostStart] in '0'..'9')) return emptyList()

    val dropsScheme =
        secure &&
            (link.start == 0 || body[link.start - 1] in PLAIN_BREAKS) &&
            raw[hostStart].isAsciiLetter() &&
            raw.substring(hostStart, keptTo(raw, hostStart, hostEnd)).all { it.code < ASCII_END }
    val shownFrom = if (dropsScheme) hostStart else 0
    val shownTo = keptTo(raw, shownFrom, hostEnd)
    return buildList {
        if (dropsScheme) add(ShownBody.Cut(link.start, link.start + hostStart))
        if (shownTo < raw.length) add(ShownBody.Cut(link.start + shownTo, link.end, ELLIPSIS))
    }
}

/** Where the drawn part of [raw] ends when it starts at [from]: past the host and what closes it, never mid-surrogate. */
private fun keptTo(
    raw: String,
    from: Int,
    hostEnd: Int,
): Int {
    val to = maxOf(from + SHORT_LINK_LENGTH, hostEnd + 1).coerceAtMost(raw.length)
    return if (to < raw.length && raw[to].isLowSurrogate() && raw[to - 1].isHighSurrogate()) to - 1 else to
}

private const val ASCII_END = 0x80

// Only breaks a reader sees: a hair space is whitespace too, and a bracket can be part of an address.
private const val PLAIN_BREAKS = " \t\n\r"

private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'

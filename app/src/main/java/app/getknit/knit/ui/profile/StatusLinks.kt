package app.getknit.knit.ui.profile

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import app.getknit.knit.ui.chat.UrlSpan
import app.getknit.knit.ui.chat.findUrls

private const val HTTPS = "https://"

/** The printable ASCII range a status link's authority must stay in. */
private const val FIRST_PRINTABLE = '!'
private const val LAST_PRINTABLE = '~'

/**
 * The links a peer's profile status draws as tappable: only those written out with `https://`. A status is a
 * peer's own words, shown on a screen people read to decide whom to trust, so a tap there opens only a secure
 * scheme: `http://`, a bare `www.` (which the chat resolves to https) and every other scheme stay plain text.
 *
 * A link whose authority (between the scheme and the first `/`, `?` or `#`) holds `@`, `\` or anything outside
 * printable ASCII stays plain too, because there the host a reader takes in is not the one the browser opens:
 * `https://getknit.app@evil.example` goes to evil.example, and a lookalike or right-to-left letter can make a
 * host read as another. A link also ends at any Unicode space or invisible separator, which the URL pattern's
 * `\s` alone lets through. Spans and trimming are otherwise [findUrls]'s; [UrlSpan.url] carries the scheme
 * lowercased, since an intent filter matches it case-sensitively and `HTTPS://…` would otherwise reach no browser.
 */
fun statusLinks(status: String): List<UrlSpan> {
    // Each separator is one UTF-16 unit, so the spaced copy keeps every index of the original.
    val spaced = String(CharArray(status.length) { i -> if (endsLink(status[i])) ' ' else status[i] })
    return findUrls(spaced).mapNotNull { span ->
        if (!status.regionMatches(span.start, HTTPS, 0, HTTPS.length, ignoreCase = true)) return@mapNotNull null
        val rest = span.url.substring(HTTPS.length)
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.any { it == '@' || it == '\\' || it !in FIRST_PRINTABLE..LAST_PRINTABLE }) return@mapNotNull null
        span.copy(url = HTTPS + rest)
    }
}

/** A Unicode space (`\p{Z}`) or an invisible separator; Java's `\s` stops only at ASCII whitespace. */
private fun endsLink(c: Char): Boolean = c.category in SEPARATORS || c == '\u200B' || c == '\u2060' || c == '\uFEFF'

private val SEPARATORS = setOf(CharCategory.SPACE_SEPARATOR, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR)

/** [status] with each of its [statusLinks] drawn in [linkStyle]; a tap hands the link's url to [onLinkClick]. */
fun annotateStatus(
    status: String,
    linkStyle: SpanStyle,
    onLinkClick: (String) -> Unit,
): AnnotatedString =
    buildAnnotatedString {
        append(status)
        val styles = TextLinkStyles(style = linkStyle)
        for (span in statusLinks(status)) {
            addLink(LinkAnnotation.Url(span.url, styles) { onLinkClick(span.url) }, span.start, span.end)
        }
    }

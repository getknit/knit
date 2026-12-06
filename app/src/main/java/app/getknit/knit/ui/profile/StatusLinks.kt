package app.getknit.knit.ui.profile

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import app.getknit.knit.ui.chat.UrlSpan
import app.getknit.knit.ui.chat.findUrls

private const val HTTPS = "https://"

/**
 * The links a peer's profile status draws as tappable: only those written out with `https://`. A status is a
 * peer's own words, shown on a screen people read to decide whom to trust, so a tap there opens only a secure
 * scheme: `http://`, a bare `www.` (which the chat resolves to https) and every other scheme stay plain text.
 *
 * Spans, trimming, where a link ends and which authorities stay plain (user-info, a backslash, a host outside
 * printable ASCII) are [findUrls]'s, the chat's own rule. [UrlSpan.url] carries the scheme lowercased, since an
 * intent filter matches it case-sensitively and `HTTPS://…` would otherwise reach no browser.
 */
fun statusLinks(status: String): List<UrlSpan> =
    findUrls(status).mapNotNull { span ->
        if (!status.regionMatches(span.start, HTTPS, 0, HTTPS.length, ignoreCase = true)) return@mapNotNull null
        span.copy(url = HTTPS + span.url.substring(HTTPS.length))
    }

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

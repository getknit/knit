package app.getknit.knit.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import app.getknit.knit.mesh.protocol.BodyStyle
import app.getknit.knit.mesh.protocol.Mention
import app.getknit.knit.mesh.protocol.StyleSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Bidi

/**
 * A bubble draws a long link shortened: the host always whole (GitLab #385), the full link still what a tap opens, and
 * every mention and style after it still on its own words.
 */
class ShownBodyTest {
    private val mention = SpanStyle(color = Color.Red, fontWeight = FontWeight.SemiBold)
    private val link = SpanStyle(color = Color.Blue, textDecoration = TextDecoration.Underline)

    private fun shown(
        body: String,
        styles: List<StyleSpan> = emptyList(),
    ) = shortenLinks(body, findUrls(body), styles).text

    private fun annotated(
        body: String,
        mentions: List<Mention> = emptyList(),
        styles: List<StyleSpan> = emptyList(),
    ) = annotateMessageBody(body, mentions, mention, link, styles = styles)

    private fun AnnotatedString.links() = getLinkAnnotations(0, length).sortedBy { it.start }

    @Test
    fun aLongLinkLosesItsSchemeAndItsTail() {
        assertEquals("www.google.com/maps/@/data=!4m2!21m1!1s%$CUT", shown(MAPS))
    }

    @Test
    fun aLinkIsShortenedOnlyPastTheLimit() {
        val whole = "https://a.example/".padEnd(MAX_WHOLE_LINK, 'x')
        assertEquals(whole, shown(whole))
        assertEquals("a.example/".padEnd(SHORT_LINK_LENGTH, 'x') + "$CUT", shown(whole + "x"))
    }

    @Test
    fun theHostIsWholeHoweverLong() {
        val host = "www.google.com." + "sign-in.".repeat(8) + "evil.example"
        assertEquals("$host/$CUT", shown("https://$host/account?next=home"))
        assertEquals("a link that is all host is left alone", "https://$host", shown("https://$host"))
        assertEquals("$host:8443?$CUT", shown("https://$host:8443?next=home"))
    }

    @Test
    fun anInsecureLinkSaysSo() {
        assertEquals("http://a.example/".padEnd(SHORT_LINK_LENGTH, 'x') + "$CUT", shown("http://a.example/" + "x".repeat(80)))
    }

    @Test
    fun aBareWwwLinkKeepsItsHost() {
        val out = shown("www.a.b/://c/" + "x".repeat(80))
        assertEquals("www.a.b/://c/".padEnd(SHORT_LINK_LENGTH, 'x') + "$CUT", out)
    }

    // In a right-to-left message a host of digits can be drawn after the path ("google.com/1.2.3.4"), and so can any
    // host whose path turns right-to-left. The scheme's letters in front hold the host first.
    @Test
    fun theSchemeStaysWhereTheHostCouldBeDrawnAfterThePath() {
        assertTrue(shown("https://1.2.3.4/google.com/" + "x".repeat(80)).startsWith("https://1.2.3.4/google.com/"))
        assertTrue(shown("https://evil.example/\u05D0/google.com/" + "x".repeat(80)).startsWith("https://evil.example/\u05D0/"))
    }

    @Test
    fun aCutNeverSplitsASurrogatePair() {
        // The scheme stays (the path is not ASCII), so the fortieth character is the emoji's first half.
        val head = "https://a.example/".padEnd(SHORT_LINK_LENGTH - 1, 'x')
        assertEquals("$head$CUT", shown(head + "🎉" + "x".repeat(80)))
    }

    @Test
    fun aLinkInCodeIsDrawnAsWritten() {
        val body = "run $MAPS now"
        assertEquals(body, shown(body, listOf(StyleSpan(0, body.length, BodyStyle.MONOSPACE))))
        assertFalse(shown(body, listOf(StyleSpan(0, 3, BodyStyle.MONOSPACE))) == body)
    }

    @Test
    fun aTapOnAShortenedLinkOpensAllOfIt() {
        val out = annotated("see $MAPS, ok")
        val only = out.links().single()
        assertEquals(MAPS, (only.item as LinkAnnotation.Url).url)
        assertEquals("www.google.com/maps/@/data=!4m2!21m1!1s%$CUT", out.text.substring(only.start, only.end))
        assertTrue(out.text.endsWith("$CUT, ok"))
    }

    @Test
    fun mentionsAndStylesStayOnTheirWordsPastTwoShortenedLinks() {
        val body = "@Coral $MAPS and $MAPS for @Coral tonight"
        val at = body.indexOf("tonight")
        val out =
            annotated(body, listOf(Mention("n2", "Coral")), listOf(StyleSpan(at, at + "tonight".length, BodyStyle.BOLD)))

        fun words(weight: FontWeight) = out.spanStyles.filter { it.item.fontWeight == weight }.map { out.text.substring(it.start, it.end) }
        assertEquals(listOf("@Coral", "@Coral"), words(FontWeight.SemiBold))
        assertEquals(listOf("tonight"), words(FontWeight.Bold))
        assertEquals(2, out.links().size)
    }

    @Test
    fun aStyleThatEndsInsideACutStillLeavesWholeLinkPieces() {
        // Struck from before the link to a place in its hidden tail: the link is drawn as one struck piece, ellipsis too.
        val out = annotated("old $MAPS", styles = listOf(StyleSpan(0, 4 + MAPS.length - 5, BodyStyle.STRIKETHROUGH)))
        assertEquals(listOf(4 to out.length), out.links().map { it.start to it.end })

        // Struck only inside the scheme, which is not drawn: nothing is struck, and no empty span is left behind.
        val scheme = annotated("old $MAPS", styles = listOf(StyleSpan(4, 9, BodyStyle.STRIKETHROUGH)))
        assertTrue(scheme.spanStyles.isEmpty())
        assertEquals(
            TextDecoration.Underline,
            scheme
                .links()
                .single()
                .item
                .let { it as LinkAnnotation.Url }
                .styles
                ?.style
                ?.textDecoration,
        )
    }

    // A browser skips the extra slashes, so the host it opens is what follows them, never the empty one before them.
    @Test
    fun aHostHiddenBehindExtraSlashesIsNeverCut() {
        val rest = "accounts.google.com.login-secure-session.evil.example/" + "x".repeat(80)
        for (slashes in listOf("///", "////", "//?/", "//.")) {
            for (scheme in listOf("https:", "http:")) {
                val body = scheme + slashes + rest
                assertEquals(listOf(body), findUrls(body).map { it.url })
                assertEquals(body, shown(body))
            }
        }
    }

    // Without its scheme a link that runs on from other words would read as their path.
    @Test
    fun theSchemeStaysWhereTheLinkRunsOnFromOtherWords() {
        val url = "https://evil.example/" + "x".repeat(80)
        for (before in listOf("google.com/", "google.com/(", "google.com/\u200A", "google.com/\u200B", "google.com\u00A0")) {
            assertTrue(before, shown(before + url).startsWith(before + "https://evil.example/"))
        }
        for (before in listOf("see ", "see:\n", "\t")) {
            assertTrue(before, shown(before + url).startsWith(before + "evil.example/"))
        }
    }

    // The bidi algorithm Android's text layout runs: the ellipsis takes the link's direction, not the paragraph's.
    @Test
    fun theEllipsisStaysAtTheLinksEndInARightToLeftMessage() {
        val out = shown("\u05E9\u05DC\u05D5\u05DD $MAPS \u05E9\u05DC\u05D5\u05DD")
        val bidi = Bidi(out, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
        assertFalse("the message must read right to left for this to prove anything", bidi.baseIsLeftToRight())
        val levels = (out.indexOf("www.")..out.indexOf('…')).map { bidi.getLevelAt(it) }
        assertEquals("the whole link and its ellipsis are one left-to-right run", setOf(2), levels.toSet())
    }

    private companion object {
        // What replaces a link's tail: the ellipsis, and the left-to-right mark that holds it there.
        const val CUT = "…\u200E"
        const val MAPS =
            "https://www.google.com/maps/@/data=!4m2!21m1!1s%2Fg%2F11_2rf_519?devloc=0&hl=en-US&ram_mb=7573&aos=24&cs=0"
    }
}

package app.getknit.knit.ui.profile

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusLinksTest {
    @Test
    fun anHttpsLinkIsFoundWithItsDisplayRange() {
        val status = "Trail map: https://example.org/trail."
        val span = statusLinks(status).single()
        assertEquals("https://example.org/trail", span.url)
        assertEquals("https://example.org/trail", status.substring(span.start, span.end))
    }

    @Test
    fun httpAndBareWwwLinksStayPlain() {
        assertTrue(statusLinks("old site http://example.org and www.example.org").isEmpty())
    }

    @Test
    fun noSchemeButHttpsEverStartsALink() {
        // findUrls never matches these, so this guards against its pattern widening, not statusLinks' own filter.
        val status = "javascript:alert(1) intent://x#Intent;end knit://c/abc file:///sdcard/a tel:123 mailto:a@b.c"
        assertTrue(statusLinks(status).isEmpty())
    }

    @Test
    fun anHttpsLinkInsideAnotherSchemeLinksOnlyTheHttpsPart() {
        val status = "intent:https://x.example#Intent;end"
        val span = statusLinks(status).single()
        assertEquals("https://x.example#Intent;end", span.url)
        assertEquals("intent:".length, span.start)
    }

    @Test
    fun onlyTheHttpsLinksOfAMixedStatusAreKept() {
        assertEquals(
            listOf("https://b.example"),
            statusLinks("http://a.example https://b.example www.c.example").map { it.url },
        )
    }

    @Test
    fun anUppercaseSchemeOpensLowercased() {
        val status = "HTTPS://Example.org/Path"
        val span = statusLinks(status).single()
        assertEquals("https://Example.org/Path", span.url)
        // The text keeps the scheme as the peer wrote it.
        assertEquals(status, status.substring(span.start, span.end))
    }

    @Test
    fun aLinkWhoseHostIsNotTheOneItReadsAsStaysPlain() {
        // Userinfo before '@' reads as the host but is not; a backslash is a path separator to the browser.
        assertTrue(statusLinks("https://getknit.app@evil.example/").isEmpty())
        assertTrue(statusLinks("https://evil.example\\@getknit.app").isEmpty())
        // With no '@' at all: the browser reads the backslash as '/', so this opens evil.example.
        assertTrue(statusLinks("https://evil.example\\.getknit.app").isEmpty())
        // A lookalike host (Cyrillic a) and a right-to-left letter in the host.
        assertTrue(statusLinks("https://p\u0430ypal.com").isEmpty())
        assertTrue(statusLinks("https://a\u05D0.example").isEmpty())
    }

    @Test
    fun anAtOrNonAsciiLetterAfterTheHostKeepsTheLink() {
        assertEquals(
            listOf("https://a.example/@ana", "https://b.example/caf\u00E9"),
            statusLinks("https://a.example/@ana https://b.example/caf\u00E9").map { it.url },
        )
    }

    @Test
    fun aLinkEndsAtAUnicodeSpaceOrInvisibleSeparator() {
        for (sep in listOf('\u3000', '\u00A0', '\u2002', '\u200B', '\u2060', '\uFEFF')) {
            val status = "https://a.example${sep}official site"
            val span = statusLinks(status).single()
            assertEquals("https://a.example", span.url)
            assertEquals("https://a.example", status.substring(span.start, span.end))
            // In the path, where the authority check cannot catch a run-on: only the separator pass ends it.
            assertEquals("https://a.example/x", statusLinks("https://a.example/x${sep}official site").single().url)
        }
    }

    @Test
    fun trailingPunctuationBeforeAUnicodeSpaceIsTrimmed() {
        assertEquals("https://a.example", statusLinks("see https://a.example.\u3000ok").single().url)
    }

    @Test
    fun theAnnotatedStatusLinksOnlyTheHttpsSpanAndHandsItsUrlToTheClick() {
        val status = "see http://a.example or https://b.example"
        val opened = mutableListOf<String>()
        val text = annotateStatus(status, SpanStyle()) { opened += it }

        assertEquals(status, text.text)
        val link = text.getLinkAnnotations(0, status.length).single()
        assertEquals("https://b.example", status.substring(link.start, link.end))
        val url = link.item as LinkAnnotation.Url
        assertEquals("https://b.example", url.url)
        url.linkInteractionListener!!.onClick(url)
        assertEquals(listOf("https://b.example"), opened)
    }

    @Test
    fun aStatusWithNoLinkCarriesNoAnnotation() {
        val text = annotateStatus("Hiking this weekend", SpanStyle()) {}
        assertTrue(text.getLinkAnnotations(0, text.length).isEmpty())
    }
}

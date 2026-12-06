package app.getknit.knit.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The MeshCore room's quoted reply (ADR 2026-11.gsqu's 2026-12-05 amendment), pinned on the JVM. */
class MeshcoreQuotesTest {
    @Test
    fun meshcoreOnesFormParses() {
        assertEquals(
            MeshcoreQuotes.Parsed(name = "Alice", quote = "Heading to", cut = true, words = "Nice!"),
            MeshcoreQuotes.parse("@[Alice]\n>Heading to..\nNice!"),
        )
        assertEquals(
            "a start of ten or fewer goes uncut",
            MeshcoreQuotes.Parsed(name = "Bob", quote = "On my way", cut = false, words = "see you"),
            MeshcoreQuotes.parse("@[Bob]\n>On my way\nsee you"),
        )
    }

    @Test
    fun mcWebuisFormAndTheSpacedFormParse() {
        assertEquals(
            MeshcoreQuotes.Parsed(name = "daniel5120", quote = "Are we still on for tonight?", cut = false, words = "Yes, 8pm works."),
            MeshcoreQuotes.parse("@[daniel5120] >Are we still on for tonight?\nYes, 8pm works."),
        )
        assertEquals(
            "mc-webui's byte cut",
            MeshcoreQuotes.Parsed(name = "daniel5120", quote = "Are we still on for", cut = true, words = "Yes"),
            MeshcoreQuotes.parse("@[daniel5120] >Are we still on for ...\nYes"),
        )
        assertEquals(
            MeshcoreQuotes.Parsed(name = "User", quote = "Quoted text", cut = false, words = "reply"),
            MeshcoreQuotes.parse("@[User] > Quoted text\nreply"),
        )
        assertEquals("a cut in one character", "Quoted", MeshcoreQuotes.parse("@[User] > Quoted…\nreply")?.quote)
    }

    @Test
    fun aQuoteOfSeveralLinesKeepsThemAndTheWordsKeepTheirs() {
        assertEquals(
            MeshcoreQuotes.Parsed(name = "Ann", quote = "first line\nsecond", cut = false, words = "one\ntwo"),
            MeshcoreQuotes.parse("@[Ann] >first line\n>second\none\ntwo"),
        )
        assertEquals(
            "CRLF line breaks",
            MeshcoreQuotes.Parsed(name = "Ann", quote = "Hello", cut = false, words = "hi"),
            MeshcoreQuotes.parse("@[Ann]\r\n>Hello\r\nhi"),
        )
    }

    @Test
    fun aQuoteOfAReplyLosesOneMark() {
        assertEquals(
            MeshcoreQuotes.Parsed(name = "Ann", quote = ">Pine cone", cut = true, words = "How many?"),
            MeshcoreQuotes.parse("@[Ann]\n>>Pine cone..\nHow many?"),
        )
    }

    @Test
    fun anythingElseStaysAPost() {
        assertNull("a reply with no quote", MeshcoreQuotes.parse("@[Alice] Nice!"))
        assertNull("no token", MeshcoreQuotes.parse(">Heading to..\nNice!"))
        assertNull("MeshCore Hardened's form", MeshcoreQuotes.parse("> Alice: Heading to the trailhead\nNice!"))
        assertNull("a token later in the post", MeshcoreQuotes.parse("hi @[Alice]\n>Heading to..\nNice!"))
        assertNull("a quote mark mid-post", MeshcoreQuotes.parse("@[Alice] well\n>Heading to..\nNice!"))
        assertNull("a quote with no words", MeshcoreQuotes.parse("@[Alice]\n>Heading to.."))
        assertNull("a quote and a blank line", MeshcoreQuotes.parse("@[Alice]\n>Heading to..\n   "))
        assertNull("an empty quote", MeshcoreQuotes.parse("@[Alice]\n>\nNice!"))
        assertNull("only a cut mark", MeshcoreQuotes.parse("@[Alice]\n>..\nNice!"))
        assertNull("words on the quote's own line", MeshcoreQuotes.parse("@[User] > Quoted text and a reply"))
        assertNull("two line breaks before the quote", MeshcoreQuotes.parse("@[Alice]\n\n>Heading\nNice!"))
        assertNull("an empty name", MeshcoreQuotes.parse("@[]\n>Heading\nNice!"))
        assertNull("a name no board can hold", MeshcoreQuotes.parse("@[${"n".repeat(32)}]\n>Heading\nNice!"))
        assertNull("an unclosed token", MeshcoreQuotes.parse("@[Alice\n>Heading\nNice!"))
    }

    @Test
    fun aReactionIsNeverAQuote() {
        for (reaction in listOf("@[Alpha]👍\nb45pc4ek", "👍@[Alpha]\nb45pc4ek", "@[Alpha]❤️\nB45PC4EK")) {
            assertNull(reaction, MeshcoreQuotes.parse(reaction))
        }
    }

    @Test
    fun aStrangersNameAndQuoteAreCleanedForTheCard() {
        // Security design pass, B2: a bidi control would turn the card's "(unverified)" mark around.
        assertEquals("Bob", MeshcoreQuotes.parse("@[Bob‮]\n>Hello\nhi")?.shownName)
        assertEquals("Bob", MeshcoreQuotes.parse("@[⁦Bob]\n>Hello\nhi")?.shownName)
        assertEquals("Hello there", MeshcoreQuotes.parse("@[Bob]\n>Hello‮ there\nhi")?.shownQuote)
        assertEquals("a cut reads as cut", "Heading to…", MeshcoreQuotes.parse("@[Alice]\n>Heading to..\nNice!")?.shownQuote)
        assertEquals("one line", "first line second", MeshcoreQuotes.parse("@[Ann] >first line\n>second\nok")?.shownQuote)
        assertEquals(120, MeshcoreQuotes.parse("@[Ann] >${"q".repeat(300)}\nok")?.shownQuote?.length)
        assertNull("a name of only invisible characters", MeshcoreQuotes.parse("@[​]\n>Hello\nhi"))
        assertNull("a name of only bidi controls", MeshcoreQuotes.parse("@[‮⁦]\n>Hello\nhi"))
        assertNull("a quote of only bidi controls", MeshcoreQuotes.parse("@[Bob]\n>‮⁦\nhi"))
    }

    @Test
    fun theTextAQuoteIsMatchedAgainstSkipsOneLeadingToken() {
        assertEquals("Pine cones", MeshcoreQuotes.shownText("@[Bob]\nPine cones"))
        assertEquals("Pine cones", MeshcoreQuotes.shownText("@[Bob] Pine cones"))
        assertEquals("@[Ann] two", MeshcoreQuotes.shownText("@[Bob] @[Ann] two"))
        assertEquals("plain", MeshcoreQuotes.shownText("plain"))
    }

    @Test
    fun aCardQuotesAReplyPastTheNameItAddressed() {
        assertEquals("try the download on Apple app store", MeshcoreQuotes.snippetText("@[Pacheco] try the download on Apple app store"))
        assertEquals("plain", MeshcoreQuotes.snippetText("plain"))
        assertEquals("a token that is all the post holds stays", "@[Bob]", MeshcoreQuotes.snippetText("@[Bob]"))
    }

    @Test
    fun aQuotePlacesOnTheOnePostItFits() {
        val posts =
            listOf(
                heard("a", "Alice", "Heading to the trailhead now"),
                heard("b", "Bob", "Heading to the store"),
                heard("c", "Alice", "Back later"),
            )
        assertEquals("a", place("@[Alice]\n>Heading to..\nNice!", posts))
        assertEquals("by NameKey", "a", place("@[ALICE]\n>Heading to..\nNice!", posts))
        assertEquals("an uncut quote is the whole text", "c", place("@[Alice]\n>Back later\nok", posts))
        assertNull("an uncut quote that is only a start", place("@[Alice]\n>Heading to\nok", posts))
        assertNull("no post of that author", place("@[Carol]\n>Heading to..\nok", posts))
        assertNull("no post that starts so", place("@[Alice]\n>Going to..\nok", posts))
    }

    @Test
    fun twoPostsThatFitPlaceNeither() {
        val posts = listOf(heard("a", "Alice", "Heading to the trailhead"), heard("n", "alice", "Heading to the bar"))
        assertNull("a namesake's post makes it ambiguous", place("@[Alice]\n>Heading to..\nNice!", posts))
    }

    @Test
    fun aShortCutPlacesNothing() {
        val posts = listOf(heard("a", "Alice", "Heading to the trailhead"))
        assertNull(place("@[Alice]\n>He..\nok", posts))
        assertEquals("a", place("@[Alice]\n>Hea..\nok", posts))
    }

    @Test
    fun ourOwnPostPlacesOnlyWhenTheReplyIsAddressedToUs() {
        val posts = listOf(MeshcoreQuotes.Candidate("o", name = null, ours = true, text = "Heading to the trailhead"))
        assertEquals("o", place("@[Knit 1a2b]\n>Heading to..\nNice!", posts, addressedToUs = true))
        assertNull(place("@[Knit 1a2b]\n>Heading to..\nNice!", posts, addressedToUs = false))
    }

    @Test
    fun aQuoteOfAReplyFitsItsWords() {
        val posts = listOf(heard("r", "Bob", "@[Ann] Pine cones everywhere"))
        assertEquals("MeshCore One quotes past the name it addressed", "r", place("@[Bob]\n>Pine cones..\nHow many?", posts))
    }

    private fun heard(
        id: String,
        name: String,
        text: String,
    ) = MeshcoreQuotes.Candidate(id, name = name, ours = false, text = text)

    private fun place(
        body: String,
        candidates: List<MeshcoreQuotes.Candidate>,
        addressedToUs: Boolean = false,
    ): String? = MeshcoreQuotes.place(MeshcoreQuotes.parse(body)!!, candidates, addressedToUs)
}

package app.getknit.knit.ui.chat

import app.getknit.knit.data.message.MessageEntity
import app.getknit.knit.mesh.protocol.LinkCard
import app.getknit.knit.mesh.protocol.LinkPreviewBlob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The receiver's guard on a link card ([linkCardFor]): a sender cannot put one page's card on another page's link. */
class LinkCardMatchTest {
    private val card = card("https://example.org/a")
    private val cards = mapOf(HASH to card, OTHER_HASH to card("https://example.org/b"))

    private fun card(url: String) = LinkCard(url = url, host = "example.org", title = "A page", description = null, hasImage = false)

    private fun message(
        body: String,
        hash: String? = HASH,
        mime: String? = LinkPreviewBlob.MIME,
    ) = MessageEntity(id = "m1", senderId = "bob", body = body, sentAt = 0L, attachmentHash = hash, attachmentMime = mime)

    @Test
    fun aCardIsShownOnABodyThatHoldsItsLink() {
        assertEquals(card, linkCardFor(message("look: https://example.org/a"), cards))
        assertEquals("not only the first link", card, linkCardFor(message("https://example.org/b and https://example.org/a"), cards))
        assertEquals("as normalized", card, linkCardFor(message("http://EXAMPLE.org/a#part"), cards))
    }

    @Test
    fun aCardForAPageTheBodyDoesNotLinkIsDropped() {
        listOf("https://example.org/b", "https://example.org/ab", "https://example.org.evil.test/a", "no link at all", "").forEach { body ->
            assertNull(body, linkCardFor(message(body), cards))
        }
    }

    @Test
    fun aMessageWithNoDecodedCardShowsNone() {
        val body = "https://example.org/a"
        assertNull("not decoded, or not here yet", linkCardFor(message(body, hash = "f".repeat(64)), cards))
        assertNull(linkCardFor(message(body, hash = null), cards))
        assertNull("another kind of attachment", linkCardFor(message(body, mime = "image/jpeg"), cards))
    }

    private companion object {
        val HASH = "a".repeat(64)
        val OTHER_HASH = "b".repeat(64)
    }
}

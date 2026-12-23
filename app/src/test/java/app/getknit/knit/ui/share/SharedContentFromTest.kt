package app.getknit.knit.ui.share

import android.content.Intent
import app.getknit.knit.LaunchRequest
import app.getknit.knit.mesh.crypto.ContactCard
import app.getknit.knit.mesh.spool.RelayInvite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What another app's share becomes in Knit ([sharedContentFrom]). Any app can send one with anything in it, so each case
 * is a request as `LaunchRequest.read` hands it over; `LaunchRequestTest` has the read itself.
 */
class SharedContentFromTest {
    private fun send(
        text: String? = null,
        stream: String? = null,
        type: String? = null,
    ) = LaunchRequest(action = Intent.ACTION_SEND, text = text, stream = stream, type = type)

    @Test
    fun aTextShareIsADraftWordForWord() {
        assertEquals(SharedContent(text = " hello\n", imageUri = null), sharedContentFrom(send(text = " hello\n", type = "text/plain")))
        val link = "read this: https://example.org/c#section"
        assertEquals("an ordinary link is a message", SharedContent(text = link, imageUri = null), sharedContentFrom(send(text = link)))
    }

    @Test
    fun aPictureOrAVideoRidesTheImageFieldWithTheTypeItWasSharedAs() {
        listOf("image/png", "image/*", "video/mp4").forEach { type ->
            assertEquals(
                type,
                SharedContent(text = "look", imageUri = STREAM, fileUri = null, imageType = type),
                sharedContentFrom(send(text = "look", stream = STREAM, type = type)),
            )
        }
    }

    /** With no type to go by it is a file, which fewer threads take: never the other way round. */
    @Test
    fun anythingElseRidesTheFileField() {
        listOf("application/pdf", "audio/aac", "text/plain", "*/*", "x-image/png", "", null).forEach { type ->
            assertEquals(
                "$type",
                SharedContent(text = "look", imageUri = null, fileUri = STREAM, imageType = null),
                sharedContentFrom(send(text = "look", stream = STREAM, type = type)),
            )
        }
    }

    @Test
    fun anImageTypeWithNoStreamNamesNoPicture() {
        assertEquals(SharedContent(text = "look", imageUri = null), sharedContentFrom(send(text = "look", type = "image/png")))
    }

    /** The sender may name Knit's own files. The refusal is [OutsideUris]', in the chat, so the URI must reach it unchanged. */
    @Test
    fun aStreamIsCarriedAsTheSenderWroteIt() {
        listOf("file:///data/data/app.getknit.knit/files/x", "content://app.getknit.knit.fileprovider/x", "not a uri").forEach { stream ->
            assertEquals(stream, sharedContentFrom(send(stream = stream, type = "image/png"))?.imageUri)
            assertEquals(stream, sharedContentFrom(send(stream = stream, type = "application/pdf"))?.fileUri)
        }
    }

    @Test
    fun aSharedContactLinkOrRelayInviteIsNoDraft() {
        val card = ContactCard.url("A".repeat(260))
        val invite = RelayInvite.url(RelayInvite.mint("wss://home.example.org/spool/v1"))
        listOf(card, "Add me: $card", invite, "Join my relay: $invite").forEach { text ->
            assertNull(text, sharedContentFrom(send(text = text, type = "text/plain")))
        }
    }

    @Test
    fun onlyASendSharesAnything() {
        listOf(null, Intent.ACTION_MAIN, Intent.ACTION_VIEW, Intent.ACTION_SEND_MULTIPLE).forEach { action ->
            assertNull("$action", sharedContentFrom(LaunchRequest(action = action, text = "hello", stream = STREAM, type = "image/png")))
        }
        assertNull(sharedContentFrom(LaunchRequest.PLAIN))
    }

    @Test
    fun aShareWithNothingInItOpensNoPicker() {
        // Through the inbox, as the activity stages it: the picker opens on what is pending there.
        val inbox = ShareInbox()
        listOf(send(), send(text = "  "), send(type = "image/png")).forEach { request ->
            sharedContentFrom(request)?.let(inbox::offer)
            assertNull("$request", inbox.pending.value)
        }
    }

    private companion object {
        const val STREAM = "content://com.example.files/1"
    }
}

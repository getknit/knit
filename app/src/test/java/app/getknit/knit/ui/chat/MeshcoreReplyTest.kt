package app.getknit.knit.ui.chat

import app.getknit.knit.mesh.protocol.ReplyRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Whom a reply in the MeshCore room is addressed to ([meshcoreReplyPrefix]); the token's own rules are `MeshcoreMentionsTest`'s. */
class MeshcoreReplyTest {
    private fun row(
        id: String,
        mine: Boolean = false,
        origin: MeshOrigin? = null,
    ) = ChatRow(
        id = id,
        body = "hello",
        mine = mine,
        senderName = "as drawn",
        senderNodeId = "node",
        avatarHash = null,
        sentAt = 0L,
        received = false,
        origin = origin,
    )

    private fun heardAs(
        name: String?,
        meshcore: Boolean = true,
    ) = MeshOrigin(
        nodeLabel = name ?: "unnamed",
        name = name,
        peerId = null,
        hops = null,
        snrDeci = null,
        viaMqtt = false,
        meshcore = meshcore,
    )

    /** The author a quote carries is a snapshot of what the screen drew, so the prefix must not be taken from it. */
    private fun quoting(id: String) = ReplyRef(messageId = id, authorId = "node", author = "as quoted", snippet = "hello")

    private val rows =
        listOf(
            row("ana", origin = heardAs("Ana")),
            row("bob", origin = heardAs("Bob")),
            row("ours", mine = true),
            row("unnamed", origin = heardAs(null)),
            row("meshtastic", origin = heardAs("Carl", meshcore = false)),
            row("knit"),
        )

    @Test
    fun aHeardPostIsAddressedByTheNameItCameUnder() {
        assertEquals("@[Bob] ", meshcoreReplyPrefix(quoting("bob"), rows, ownName = "Knit a0a1"))
    }

    @Test
    fun ourOwnPostIsAddressedByTheBoardsNameNow() {
        assertEquals("@[Knit a0a1] ", meshcoreReplyPrefix(quoting("ours"), rows, ownName = "Knit a0a1"))
        assertNull("the board is away", meshcoreReplyPrefix(quoting("ours"), rows, ownName = null))
    }

    @Test
    fun aReplyWithNoNameToUseGoesAsAPlainPost() {
        assertNull("no reply", meshcoreReplyPrefix(null, rows, ownName = "Knit a0a1"))
        listOf("no longer loaded", "unnamed", "meshtastic", "knit").forEach { id ->
            assertNull(id, meshcoreReplyPrefix(quoting(id), rows, ownName = "Knit a0a1"))
        }
    }
}

package app.getknit.knit.ui.chat

import app.getknit.knit.mesh.ArrivingFile
import app.getknit.knit.mesh.protocol.Album
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a tap on an album's "+N" tile does (ADR 2026-12.tpnz), over every state its pictures can be in: it reaches the
 * downloads no tile can, and never opens a picture the content filter hides.
 */
class AlbumMoreTapTest {
    private fun picture(
        index: Int,
        ready: Boolean = false,
        flagged: Boolean = false,
        awaitsTap: Boolean = false,
    ) = ChatRow(
        id = "p$index",
        body = "",
        mine = false,
        senderName = "Ada",
        senderNodeId = "node-ada",
        avatarHash = null,
        sentAt = index.toLong(),
        received = true,
        attachmentHash = "h$index",
        attachmentMime = "image/jpeg",
        attachmentReady = ready,
        attachmentFlagged = flagged,
        attachmentAwaitsTap = awaitsTap,
        album = Album.of(1, index, 6),
    )

    @Test
    fun aHiddenFourthPictureIsRevealedBeforeItOpensAndThenOpensAlone() {
        val rows = List(3) { picture(it) } + picture(3, ready = true, flagged = true) + List(2) { picture(it + 4) }

        assertEquals(AlbumMoreTap.Reveal("h3"), albumMoreTap(rows, from = 3))
        val open = albumMoreTap(rows, from = 3, revealed = setOf("h3")) as AlbumMoreTap.Open
        assertEquals("h3", open.start.attachmentHash)
        assertEquals(listOf("h3"), open.pages.map { it.attachmentHash })
    }

    @Test
    fun theFourthTilesOwnDownloadIsReachedThroughTheScrim() {
        val rows = List(3) { picture(it, ready = true) } + picture(3, awaitsTap = true) + List(2) { picture(it + 4, ready = true) }

        assertEquals(AlbumMoreTap.Download(listOf("h3")), albumMoreTap(rows, from = 3))
    }

    @Test
    fun aPictureWhoseBytesAreArrivingIsNotAskedForAgain() {
        val rows = List(6) { picture(it, awaitsTap = it >= 3) }
        val arriving = mapOf("h4" to ArrivingFile("h4", bytes = 1, total = 10))

        assertEquals(AlbumMoreTap.Download(listOf("h3", "h5")), albumMoreTap(rows, from = 3, arrivals = arriving))
    }

    @Test
    fun withNothingHeldOrWaitingItDoesNothing() {
        assertEquals(AlbumMoreTap.None, albumMoreTap(List(6) { picture(it) }, from = 3))
    }

    @Test
    fun withOnlyEarlierPicturesHeldItOpensTheFirstOfThem() {
        val rows = List(6) { picture(it, ready = it == 1) }

        val open = albumMoreTap(rows, from = 3) as AlbumMoreTap.Open
        assertEquals("h1", open.start.attachmentHash)
        assertEquals(listOf("h1"), open.pages.map { it.attachmentHash })
    }

    @Test
    fun everyOpeningsPagesHoldItsStartAndNothingHidden() {
        val states = listOf(false to false, true to false, true to true)
        // Every assignment of (held, hidden) to six pictures, revealed or not.
        for (mask in 0 until 729) {
            var m = mask
            val rows =
                List(6) { i ->
                    val (ready, flagged) = states[m % 3]
                    m /= 3
                    picture(i, ready = ready, flagged = flagged)
                }
            for (revealed in listOf(emptySet(), setOf("h3"))) {
                val tap = albumMoreTap(rows, from = 3, revealed = revealed)
                if (tap !is AlbumMoreTap.Open) continue
                assertTrue("$mask: pages hold the start", tap.pages.any { it.attachmentHash == tap.start.attachmentHash })
                val hiddenShown = tap.pages.filter { it.attachmentFlagged && it.attachmentHash !in revealed }
                assertTrue("$mask: a hidden picture among the pages: $hiddenShown", hiddenShown.isEmpty())
            }
        }
    }
}

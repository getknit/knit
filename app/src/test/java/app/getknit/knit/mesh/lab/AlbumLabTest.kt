package app.getknit.knit.mesh.lab

import app.getknit.knit.data.message.Conversations
import app.getknit.knit.data.message.album
import app.getknit.knit.mesh.protocol.Album
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

/**
 * Photo albums between real stacks (ADR 2026-12.tpnz): each picture is its own message carrying its album place (sealed
 * in a DM or group, in the clear in the room), so every node ends with the same rows, the same bytes and the same places.
 * The oracle's message check reads each row's place beside its words, so a node that dropped a tag fails it.
 */
@RunWith(RobolectricTestRunner::class)
class AlbumLabTest {
    private lateinit var lab: MeshLab

    @get:Rule
    val chaos = LabChaos.rule()

    @Before
    fun setUp() {
        lab = MeshLab()
    }

    @After
    fun tearDown() {
        lab.close()
    }

    /** A DM album: three pictures, the caption on the last, the same three places and bytes on both phones. */
    @Test
    fun aDmAlbumArrivesWithEveryPictureInItsPlace() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)
            lab.befriend(alice, bob)

            sendAlbum(alice, count = 3, caption = "the beach", to = bob)

            lab.assertConverged(listOf(alice, bob), atLeast = 3) { it.dmWith(if (it === alice) bob else alice) }
            assertPlaces(bob, bob.dmWith(alice), count = 3, caption = "the beach")
        }

    /** A group album reaches every member in its places. */
    @Test
    fun aGroupAlbumConvergesOnEveryMember() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            val carol = lab.node("carol").apply { setDisplayName("Carol") }
            lab.linkAll(alice to bob, bob to carol, alice to carol)
            lab.awaitAcquainted(alice, bob, carol)
            lab.befriend(alice, bob, carol)
            val groupId = alice.createGroup(bob, carol)
            assertTrue(alice.sendGroup(groupId, "founded"))
            lab.assertConverged(listOf(alice, bob, carol), atLeast = 1) { groupId }

            sendAlbum(alice, count = 4, caption = "", groupId = groupId)

            lab.assertConverged(listOf(alice, bob, carol), atLeast = 5) { groupId }
            listOf(bob, carol).forEach { assertPlaces(it, groupId, count = 4, caption = "") }
        }

    /** A room album: the tag rides the signed cleartext post, and every node reads the same places. */
    @Test
    fun aRoomAlbumCarriesItsPlacesInTheClear() =
        runBlocking {
            val alice = lab.node("alice").apply { setDisplayName("Alice") }
            val bob = lab.node("bob").apply { setDisplayName("Bob") }
            lab.link(alice, bob)
            lab.awaitAcquainted(alice, bob)

            sendAlbum(alice, count = 2, caption = "look")

            lab.assertConverged(listOf(alice, bob), atLeast = 2) { ROOM }
            assertPlaces(bob, ROOM, count = 2, caption = "look")
        }

    /** Sends [count] different pictures as one album, in order, the caption on the last, as the composer's album send does. */
    private suspend fun sendAlbum(
        from: LabNode,
        count: Int,
        caption: String,
        to: LabNode? = null,
        groupId: String? = null,
    ) {
        val id = Random(count).nextInt()
        for (index in 0 until count) {
            val picture = from.pickImage(Random(index + 7 * count).nextBytes(2_048))
            val text = if (index == count - 1) caption else ""
            assertTrue(from.sendPicked(picture, text, to, groupId, album = Album.of(id, index, count)))
        }
    }

    /** [node]'s rows in [conversationId] hold one album of [count] pictures, each place once, the caption on the last. */
    private suspend fun assertPlaces(
        node: LabNode,
        conversationId: String,
        count: Int,
        caption: String,
    ) {
        val rows =
            node.messages
                .observeNewestMessages(conversationId, MeshLab.WINDOW)
                .first()
                .filter { it.album() != null }
        assertEquals("${node.name}: one row per picture", count, rows.size)
        assertEquals("${node.name}: one album", 1, rows.mapNotNull { it.album()?.id }.toSet().size)
        assertEquals("${node.name}: each place once", (0 until count).toList(), rows.mapNotNull { it.album()?.index }.sorted())
        assertEquals("${node.name}: the caption rides the last", caption, rows.single { it.album()?.index == count - 1 }.body)
    }

    private companion object {
        const val ROOM = Conversations.NEARBY
    }
}

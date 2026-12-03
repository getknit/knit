package app.getknit.knit.data.sticker

import app.getknit.knit.data.RoomDbTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The packs' real SQL (ADR 2026-12.xhy9): a replace swaps a pack whole after its check passes against the row it
 * replaces, the quota holds, a remove takes the stickers.
 */
class StickerPackRepositoryTest : RoomDbTest() {
    private val repo by lazy { StickerPackRepository(db) }

    /** A replace whose check lets anything through, as most cases here want. */
    private suspend fun store(
        pack: StickerPackEntity,
        items: List<StickerPackItemEntity>,
    ): Boolean = repo.replace(pack, items) { null } is Replaced.Stored

    private fun pack(
        key: String,
        addedAt: Long = 1,
        version: Int = 1,
    ) = StickerPackEntity(
        packKey = key,
        callerPackage = key.substringBefore('/'),
        callerCertSha256 = "aa",
        callerLabel = "Example",
        packId = key.substringAfter('/'),
        version = version,
        title = "Pack $key",
        publisher = "Example Studio",
        addedAt = addedAt,
        updatedAt = addedAt,
    )

    private fun item(
        key: String,
        id: String,
        ord: Int,
        size: Int = 8,
    ) = StickerPackItemEntity(key, id, ord, "Sticker $id", "image/webp", animated = false, bytes = ByteArray(size) { ord.toByte() })

    @Test
    fun aStoredPackReadsBackInOrderWithItsBytesAndAReplaceSwapsItWhole() =
        runTest {
            assertTrue(store(pack("a/one"), listOf(item("a/one", "y", 1), item("a/one", "x", 0))))

            val held = repo.observePacks().first().single()
            assertEquals(listOf("x", "y"), held.stickers.map { it.stickerId })
            assertArrayEquals(ByteArray(8) { 1 }, repo.bytes("a/one", "y"))

            assertTrue(store(pack("a/one", version = 2), listOf(item("a/one", "z", 0))))
            val updated = repo.observePacks().first().single()
            assertEquals(2, updated.version)
            assertEquals(listOf("z"), updated.stickers.map { it.stickerId })
            assertNull("the old stickers went with the old version", repo.bytes("a/one", "y"))
        }

    @Test
    fun packsListInTheOrderAddedAndARemoveTakesTheStickersWithIt() =
        runTest {
            store(pack("b/two", addedAt = 2), listOf(item("b/two", "s", 0)))
            store(pack("a/one", addedAt = 1), listOf(item("a/one", "s", 0)))
            assertEquals(listOf("a/one", "b/two"), repo.observePacks().first().map { it.packKey })

            assertTrue(repo.remove("a/one"))
            assertFalse(repo.remove("a/one"))
            assertEquals(listOf("b/two"), repo.observePacks().first().map { it.packKey })
            assertNull(repo.bytes("a/one", "s"))
            assertEquals(0, db.stickerPackDao().storedBytesExcept("b/two"))
        }

    @Test
    fun theByteQuotaCountsEveryOtherPackButNotTheOneBeingReplaced() =
        runTest {
            val half = (StickerPackContract.MAX_TOTAL_BYTES / 2).toInt()
            assertTrue(store(pack("a/one"), listOf(item("a/one", "s", 0, size = half))))
            // Replacing a pack with itself never counts its old bytes against it.
            assertTrue(store(pack("a/one", version = 2), listOf(item("a/one", "s", 0, size = half))))
            assertTrue(store(pack("b/two"), listOf(item("b/two", "s", 0, size = half))))

            assertFalse(store(pack("c/three"), listOf(item("c/three", "s", 0, size = 1))))
            assertNull("a refused pack stores nothing", repo.held("c/three"))
        }

    @Test
    fun theCheckSeesTheRowTheWriteReplacesAndAVetoStoresNothing() =
        runTest {
            assertTrue(store(pack("a/one", addedAt = 5, version = 3), listOf(item("a/one", "x", 0))))
            val seen = mutableListOf<Int?>()
            val refusal = StickerPackImporter.Outcome(StickerPackContract.Result.Unchanged)

            val vetoed =
                repo.replace(pack("a/one", addedAt = 9, version = 2), listOf(item("a/one", "y", 0))) { held ->
                    refusal.also {
                        seen +=
                            held?.version
                    }
                }

            assertEquals(Replaced.Vetoed(refusal), vetoed)
            assertEquals(listOf<Int?>(3), seen)
            assertEquals(3, repo.held("a/one")?.version)
            assertArrayEquals("the held stickers stay", ByteArray(8) { 0 }, repo.bytes("a/one", "x"))
            assertNull(repo.bytes("a/one", "y"))
        }

    @Test
    fun anUpdateKeepsWhenThePackWasFirstAddedAndSaysWhatItReplaced() =
        runTest {
            assertEquals(Replaced.Stored(null), repo.replace(pack("a/one", addedAt = 5), listOf(item("a/one", "x", 0))) { null })

            val updated = repo.replace(pack("a/one", addedAt = 9, version = 2), listOf(item("a/one", "x", 0))) { null }

            assertEquals(1, (updated as Replaced.Stored).previous?.version)
            assertEquals(5L, repo.held("a/one")?.addedAt)
            assertEquals(9L, repo.held("a/one")?.updatedAt)
        }

    @Test
    fun theFiftiethPackIsTheLastAndAnUpdateOfOneHeldStillFits() =
        runTest {
            repeat(StickerPackContract.MAX_PACKS) { n -> assertTrue(store(pack("a/p$n"), listOf(item("a/p$n", "s", 0)))) }

            assertFalse("one past the most", store(pack("a/extra"), listOf(item("a/extra", "s", 0))))
            assertTrue("an update counts its own pack out", store(pack("a/p0", version = 2), listOf(item("a/p0", "s", 0))))
        }
}

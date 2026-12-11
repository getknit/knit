package app.getknit.knit.ui.chat

import androidx.compose.ui.unit.dp
import app.getknit.knit.mesh.protocol.Album
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The grid an album takes (ADR 2026-12.tpnz): shaped by its count, inside the media slot, its tiles never overlapping. */
class AlbumLayoutTest {
    @Test
    fun twoSitSideBySideAsSquares() {
        val grid = albumGrid(2, width = 202.dp, gap = 2.dp)
        assertEquals(listOf(0, 1), grid.tiles.map { it.index })
        assertEquals(listOf(0.dp, 102.dp), grid.tiles.map { it.x })
        assertTrue(grid.tiles.all { it.width == 100.dp && it.height == 100.dp && it.y == 0.dp })
        assertEquals(100.dp, grid.height)
        assertEquals(0, grid.more)
    }

    @Test
    fun threeAreOneTallBesideTwoStacked() {
        val grid = albumGrid(3, width = 202.dp, gap = 2.dp)
        val (tall, top, bottom) = grid.tiles
        assertEquals(202.dp, tall.height)
        assertEquals(102.dp, top.x)
        assertEquals(0.dp, top.y)
        assertEquals(102.dp, bottom.y)
        assertEquals(202.dp, grid.height)
    }

    /** Four and up are two by two; past four the last tile says how many it leaves out, by the album's own count. */
    @Test
    fun fourAndUpAreTwoByTwoAndCountWhatTheyLeaveOut() {
        for (count in 4..Album.MAX_PICK) {
            val grid = albumGrid(count, width = 202.dp, gap = 2.dp)
            assertEquals(listOf(0, 1, 2, 3), grid.tiles.map { it.index })
            assertEquals(count - 4, grid.more)
            assertEquals(202.dp, grid.height)
        }
    }

    /** Every tile sits inside the grid, and no two overlap, for every count a pick can send. */
    @Test
    fun noTileLeavesTheGridOrOverlapsAnother() {
        for (count in 2..Album.MAX_PICK) {
            val grid = albumGrid(count)
            assertEquals(MEDIA_WIDTH, grid.width)
            for (t in grid.tiles) {
                assertTrue(t.x >= 0.dp && t.y >= 0.dp && t.x + t.width <= grid.width && t.y + t.height <= grid.height)
            }
            for (a in grid.tiles) {
                for (b in grid.tiles) {
                    if (a == b) continue
                    val apart = a.x + a.width <= b.x || b.x + b.width <= a.x || a.y + a.height <= b.y || b.y + b.height <= a.y
                    assertTrue("count $count: tiles ${a.index} and ${b.index} overlap", apart)
                }
            }
        }
    }
}

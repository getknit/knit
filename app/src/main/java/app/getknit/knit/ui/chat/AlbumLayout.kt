package app.getknit.knit.ui.chat

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The gutter between an album's tiles. */
internal val ALBUM_GAP = 2.dp

/** The most tiles an album's grid draws; past it, the last tile says how many more there are. */
internal const val ALBUM_MAX_TILES = 4

/** One tile of an album's grid: where it sits in the grid, in dp from its top-left, and which picture (by index) it draws. */
internal data class AlbumTile(
    val index: Int,
    val x: Dp,
    val y: Dp,
    val width: Dp,
    val height: Dp,
)

/** An album's grid: its tiles, its whole size, and how many pictures past the last tile it leaves out (the "+N"). */
internal data class AlbumGridLayout(
    val tiles: List<AlbumTile>,
    val width: Dp,
    val height: Dp,
    val more: Int,
)

/**
 * The grid an album of [count] pictures takes in [width] (ADR 2026-12.tpnz), by the album's own count, never by how many of
 * its pictures have arrived, so it does not reshape as they land. Every tile is cropped to its cell, the one exception to
 * ADR 2026-12.k5bq's whole picture: the viewer still opens each whole.
 *
 * - 2: side by side, square.
 * - 3: one tall on the left, two stacked on the right.
 * - 4 and more: two by two; past four, the fourth says how many more ([AlbumGridLayout.more]).
 *
 * A count under 2 (never an album) is drawn as one square tile.
 */
internal fun albumGrid(
    count: Int,
    width: Dp = MEDIA_WIDTH,
    gap: Dp = ALBUM_GAP,
): AlbumGridLayout {
    val half = (width - gap) / 2
    val tall = half * 2 + gap
    return when (count) {
        0, 1 -> {
            AlbumGridLayout(listOf(AlbumTile(0, 0.dp, 0.dp, width, width)), width, width, more = 0)
        }

        2 -> {
            AlbumGridLayout(
                listOf(AlbumTile(0, 0.dp, 0.dp, half, half), AlbumTile(1, half + gap, 0.dp, half, half)),
                width,
                half,
                more = 0,
            )
        }

        THREE -> {
            AlbumGridLayout(
                listOf(
                    AlbumTile(0, 0.dp, 0.dp, half, tall),
                    AlbumTile(1, half + gap, 0.dp, half, half),
                    AlbumTile(2, half + gap, half + gap, half, half),
                ),
                width,
                tall,
                more = 0,
            )
        }

        else -> {
            // Two by two: the even tiles on the left, the first two on top.
            val tiles =
                List(ALBUM_MAX_TILES) { i ->
                    val x = if (i % 2 == 0) 0.dp else half + gap
                    val y = if (i < 2) 0.dp else half + gap
                    AlbumTile(i, x, y, half, half)
                }
            AlbumGridLayout(tiles, width, tall, more = (count - ALBUM_MAX_TILES).coerceAtLeast(0))
        }
    }
}

private const val THREE = 3

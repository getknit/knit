package app.getknit.knit.ui.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.getknit.knit.ui.theme.ChatPattern

/**
 * The faint pattern behind a chat's messages (GitHub #17). One tile is drawn once into a bitmap and repeated by a
 * shader, so a long thread scrolls over it for the cost of one rect. It is tinted from the theme (`onSurface` at the
 * [strength]'s alpha), so it follows the palette, light or dark and pure black, and it never moves: nothing for
 * "Remove animations" to gate.
 *
 * [PatternStrength.Chat]'s alpha is the legibility bound: text drawn straight on the chat background (day separators,
 * notices, a sticker's sender) must keep its contrast over the darkest pixel of the pattern, which `ChatPatternTest`
 * checks for every palette and mode. [PatternStrength.Picker] draws the same pattern for its choice tile, where nothing
 * is read over it, centred in the tile.
 */
@Composable
fun Modifier.chatPattern(
    pattern: ChatPattern,
    strength: PatternStrength = PatternStrength.Chat,
): Modifier {
    if (pattern == ChatPattern.None) return this
    val background = MaterialTheme.colorScheme.background
    val ink = MaterialTheme.colorScheme.onSurface.copy(alpha = strength.alpha(dark = isDarkBackground(background)))
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val tile = remember(pattern, ink, density, direction, strength) { patternTile(pattern, ink, density, direction, strength) }
    val brush = remember(tile) { ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated)) }
    if (strength == PatternStrength.Chat) return drawBehind { drawRect(brush) }
    // A tile corner on the middle, so a small picture shows the pattern evenly rather than cut at one edge.
    return drawBehind {
        val dx = size.width / 2 % tile.width
        val dy = size.height / 2 % tile.height
        translate(dx, dy) { drawRect(brush, topLeft = Offset(-dx, -dy), size = size) }
    }
}

/**
 * How strongly a pattern is drawn. [Chat] is the texture behind a thread, faint enough for text drawn straight on it.
 * [Picker] is its choice tile in Settings › Theme and colors, about the size of a fingertip: tighter repeats, heavier
 * lines and ink strong enough to tell the patterns apart at a glance.
 */
@Suppress("MagicNumber") // each strength's look, tuned by eye on light, dark and pure black
enum class PatternStrength(
    internal val tile: Dp,
    internal val weight: Float,
    private val lightAlpha: Float,
    private val darkAlpha: Float,
) {
    Chat(tile = 32.dp, weight = 1f, lightAlpha = 0.06f, darkAlpha = 0.08f),
    Picker(tile = 24.dp, weight = 1.2f, lightAlpha = 0.45f, darkAlpha = 0.55f),
    ;

    /** The ink's alpha over a dark or a light background. Dark surfaces need a little more to be seen at all. */
    internal fun alpha(dark: Boolean): Float = if (dark) darkAlpha else lightAlpha
}

/** Whether [background] is a dark theme's, judged by the colour the pattern is drawn on rather than the mode flag. */
internal fun isDarkBackground(background: Color): Boolean = background.luminance() < DARK_LUMINANCE

/** One tile of [pattern], the [strength]'s tile square, drawn in [ink] on transparency. */
internal fun patternTile(
    pattern: ChatPattern,
    ink: Color,
    density: Density,
    direction: LayoutDirection,
    strength: PatternStrength = PatternStrength.Chat,
): ImageBitmap {
    val side = with(density) { strength.tile.toPx() }.toInt().coerceAtLeast(1)
    val bitmap = ImageBitmap(side, side)
    CanvasDrawScope().draw(density, direction, Canvas(bitmap), Size(side.toFloat(), side.toFloat())) {
        drawTile(pattern, ink, strength.weight)
    }
    return bitmap
}

@Suppress("MagicNumber") // fractions of the tile: where each row, wave and stitch sits
private fun DrawScope.drawTile(
    pattern: ChatPattern,
    ink: Color,
    weight: Float,
) {
    val s = size.width
    val stroke = Stroke(width = 1.5.dp.toPx() * weight, cap = StrokeCap.Round)
    when (pattern) {
        // Never drawn: chatPattern returns before it builds a tile.
        ChatPattern.None -> {}

        // A dot at each corner (shared with the neighbours) and one in the middle: a staggered grid.
        ChatPattern.Dots -> {
            val r = 1.6.dp.toPx() * weight
            listOf(Offset(0f, 0f), Offset(s, 0f), Offset(0f, s), Offset(s, s), Offset(s / 2, s / 2)).forEach {
                drawCircle(ink, r, it)
            }
        }

        // Knit stitches: two rows of small "V"s, the second offset by half a stitch, as in stocking stitch.
        ChatPattern.Stitch -> {
            val w = s / 4
            listOf(s * 0.25f to 0f, s * 0.75f to w).forEach { (y, shift) ->
                var x = -w + shift
                while (x < s + w) {
                    val path =
                        Path().apply {
                            moveTo(x, y - w * 0.45f)
                            lineTo(x + w / 2, y + w * 0.45f)
                            lineTo(x + w, y - w * 0.45f)
                        }
                    drawPath(path, ink, style = stroke)
                    x += 2 * w
                }
            }
        }

        // Two soft waves per tile, each spanning the tile's width so they join their neighbours seamlessly.
        ChatPattern.Waves -> {
            val amp = s / 10
            listOf(s * 0.25f, s * 0.75f).forEach { y ->
                val path =
                    Path().apply {
                        moveTo(0f, y)
                        quadraticTo(s * 0.25f, y - amp, s * 0.5f, y)
                        quadraticTo(s * 0.75f, y + amp, s, y)
                    }
                drawPath(path, ink, style = stroke)
            }
        }

        // A hairline grid: the tile's top and start edges, which repeat into squares.
        ChatPattern.Grid -> {
            val hair = 1.dp.toPx() * weight
            drawLine(ink, Offset(0f, hair / 2), Offset(s, hair / 2), hair)
            drawLine(ink, Offset(hair / 2, 0f), Offset(hair / 2, s), hair)
        }
    }
}

/** Below this background luminance the theme is dark (Material's dark surfaces sit near 0.01, light near 0.95). */
private const val DARK_LUMINANCE = 0.5f

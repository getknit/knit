package app.getknit.knit.edit

import kotlin.math.roundToInt

/**
 * Where a photo pixel lands in the edited picture and back: the [ImageEdit.crop] is cut out, then turned
 * [ImageEdit.quarterTurns] clockwise. Pure, so a gesture's mapping from the screen to the photo is tested on the JVM; the
 * renderer builds the same mapping as an `android.graphics.Matrix` ([EditRender.sourceToOutput]).
 */
object EditGeometry {
    /** The edited picture's width for [crop] turned [turns] quarters: the crop's height after an odd number. */
    fun outputWidth(
        crop: EditRect,
        turns: Int,
    ): Int = (if (turns % 2 == 0) crop.width else crop.height).roundToInt().coerceAtLeast(1)

    fun outputHeight(
        crop: EditRect,
        turns: Int,
    ): Int = (if (turns % 2 == 0) crop.height else crop.width).roundToInt().coerceAtLeast(1)

    /** The photo pixel ([x], [y]) in the edited picture's pixels. */
    fun toOutput(
        x: Float,
        y: Float,
        crop: EditRect,
        turns: Int,
    ): EditPoint {
        val cx = x - crop.left
        val cy = y - crop.top
        return when (turns % TURNS) {
            ONE_TURN -> EditPoint(crop.height - cy, cx)
            HALF_TURN -> EditPoint(crop.width - cx, crop.height - cy)
            THREE_TURNS -> EditPoint(cy, crop.width - cx)
            else -> EditPoint(cx, cy)
        }
    }

    /** The edited picture's pixel ([u], [v]) in the photo's pixels: [toOutput]'s inverse. */
    fun toSource(
        u: Float,
        v: Float,
        crop: EditRect,
        turns: Int,
    ): EditPoint {
        val (cx, cy) =
            when (turns % TURNS) {
                ONE_TURN -> v to crop.height - u
                HALF_TURN -> crop.width - u to crop.height - v
                THREE_TURNS -> crop.width - v to u
                else -> u to v
            }
        return EditPoint(cx + crop.left, cy + crop.top)
    }

    /** The photo rectangle that the edited picture's rectangle with corners ([u0], [v0]) and ([u1], [v1]) shows. */
    fun rectToSource(
        u0: Float,
        v0: Float,
        u1: Float,
        v1: Float,
        crop: EditRect,
        turns: Int,
    ): EditRect {
        val a = toSource(u0, v0, crop, turns)
        val b = toSource(u1, v1, crop, turns)
        return EditRect.spanning(a.x, a.y, b.x, b.y)
    }

    /** [rect], in the photo's pixels, as the edited picture shows it. */
    fun rectToOutput(
        rect: EditRect,
        crop: EditRect,
        turns: Int,
    ): EditRect {
        val a = toOutput(rect.left, rect.top, crop, turns)
        val b = toOutput(rect.right, rect.bottom, crop, turns)
        return EditRect.spanning(a.x, a.y, b.x, b.y)
    }

    private const val TURNS = 4
    private const val ONE_TURN = 1
    private const val HALF_TURN = 2
    private const val THREE_TURNS = 3
}

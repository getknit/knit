package app.getknit.knit.edit

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** A point in the photo's pixels. */
data class EditPoint(
    val x: Float,
    val y: Float,
)

/** A rectangle in the photo's pixels, [left] ≤ [right] and [top] ≤ [bottom]. */
data class EditRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    companion object {
        /** The rectangle two corners span, in either order. */
        fun spanning(
            x0: Float,
            y0: Float,
            x1: Float,
            y1: Float,
        ): EditRect = EditRect(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1))
    }
}

/** Something drawn over the photo, in its pixels: what the editor adds, in the order it was added. */
sealed interface Mark {
    /** A marker line through [points], [width] photo pixels wide. One point is a dot. */
    data class Stroke(
        val points: List<EditPoint>,
        val color: Int,
        val width: Float,
    ) : Mark

    /**
     * An opaque box in one [color]: what it covers is gone from the photo that is sent, never blurred or pixelated, which
     * can be undone (ADR 2026-10.whkk's reasoning).
     */
    data class Box(
        val rect: EditRect,
        val color: Int,
    ) : Mark

    /**
     * An emoji or a line of text centred on ([x], [y]), [size] photo pixels tall as a font size, turned [rotation] degrees
     * clockwise. [widthPerSize] and [heightPerSize] are its measured extent over [size], taken when it was made, so a
     * touch can find it without measuring text again.
     */
    data class Label(
        val text: String,
        val kind: Kind,
        val x: Float,
        val y: Float,
        val size: Float,
        val rotation: Float,
        val color: Int,
        val widthPerSize: Float,
        val heightPerSize: Float,
    ) : Mark {
        enum class Kind { Emoji, Text }

        val halfWidth: Float get() = size * widthPerSize / 2
        val halfHeight: Float get() = size * heightPerSize / 2

        /** Whether ([px], [py]) falls on the label, or within [slop] of its edge, turned as it is drawn. */
        fun contains(
            px: Float,
            py: Float,
            slop: Float,
        ): Boolean {
            val radians = Math.toRadians(-rotation.toDouble())
            val dx = px - x
            val dy = py - y
            val lx = dx * cos(radians) - dy * sin(radians)
            val ly = dx * sin(radians) + dy * cos(radians)
            return abs(lx) <= halfWidth + slop && abs(ly) <= halfHeight + slop
        }
    }
}

/**
 * One photo's edit: the [marks] drawn over it, then the [crop] (in the photo's pixels), then [quarterTurns] clockwise.
 * Immutable: every change answers a new edit, which [EditHistory] keeps for undo and redo. The photo's own pixels are never
 * part of it, so an edit cannot reveal anything the photo it opened on did not show.
 */
data class ImageEdit(
    val width: Int,
    val height: Int,
    val marks: List<Mark> = emptyList(),
    val crop: EditRect = EditRect(0f, 0f, width.toFloat(), height.toFloat()),
    val quarterTurns: Int = 0,
) {
    /** The whole photo, uncropped. */
    val whole: EditRect get() = EditRect(0f, 0f, width.toFloat(), height.toFloat())

    /** Whether the edit changes the photo at all: with nothing changed, the photo staged stays as it is. */
    val changed: Boolean get() = marks.isNotEmpty() || crop != whole || quarterTurns != 0

    /** The edited picture's width and height in pixels: the crop's, swapped by an odd number of quarter turns. */
    val outputWidth: Int get() = EditGeometry.outputWidth(crop, quarterTurns)
    val outputHeight: Int get() = EditGeometry.outputHeight(crop, quarterTurns)

    fun withMark(mark: Mark): ImageEdit = copy(marks = marks + mark)

    fun replacingMark(
        index: Int,
        mark: Mark,
    ): ImageEdit = if (index in marks.indices) copy(marks = marks.toMutableList().also { it[index] = mark }) else this

    fun removingMark(index: Int): ImageEdit = if (index in marks.indices) copy(marks = marks.filterIndexed { i, _ -> i != index }) else this

    /**
     * Cropped to [rect], cut to the photo and snapped to whole pixels; a rectangle smaller than [MIN_CROP] on a side
     * is grown about its centre, as far as the photo allows, so a crop never leaves nothing to send.
     */
    fun croppedTo(rect: EditRect): ImageEdit {
        val inside =
            EditRect(
                rect.left.coerceIn(0f, width.toFloat()),
                rect.top.coerceIn(0f, height.toFloat()),
                rect.right.coerceIn(0f, width.toFloat()),
                rect.bottom.coerceIn(0f, height.toFloat()),
            )
        val minSide = min(MIN_CROP.toFloat(), min(width, height).toFloat())
        val w = max(inside.width, minSide)
        val h = max(inside.height, minSide)
        val cx = (inside.left + inside.right) / 2
        val cy = (inside.top + inside.bottom) / 2
        val left = (cx - w / 2).coerceIn(0f, width - w).roundToInt()
        val top = (cy - h / 2).coerceIn(0f, height - h).roundToInt()
        val right = (left + w.roundToInt()).coerceAtMost(width)
        val bottom = (top + h.roundToInt()).coerceAtMost(height)
        return copy(crop = EditRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat()))
    }

    /** Turned a quarter clockwise. */
    fun rotated(): ImageEdit = copy(quarterTurns = (quarterTurns + 1) % TURNS)

    /** The index of the topmost label at ([x], [y]) in the photo's pixels, within [slop], or null. */
    fun labelAt(
        x: Float,
        y: Float,
        slop: Float,
    ): Int? = marks.indices.reversed().firstOrNull { i -> (marks[i] as? Mark.Label)?.contains(x, y, slop) == true }

    companion object {
        /** The smallest side a crop may have, in pixels: smaller is a sliver nobody meant to send. */
        const val MIN_CROP = 16

        private const val TURNS = 4
    }
}

/**
 * The edits made so far, for undo and redo: every state from the photo as opened to the latest, and which one is shown.
 * A change made after an undo drops the states it undid. At most [MAX_STATES] are kept; past that the oldest go, so the
 * photo as opened is then out of undo's reach, though Cancel still leaves it as it was.
 */
data class EditHistory(
    val states: List<ImageEdit>,
    val index: Int = states.lastIndex,
) {
    val current: ImageEdit get() = states[index]
    val canUndo: Boolean get() = index > 0
    val canRedo: Boolean get() = index < states.lastIndex

    /** [next] shown, with the states undone before it gone; this history when [next] changes nothing. */
    fun push(next: ImageEdit): EditHistory {
        if (next == current) return this
        val kept = states.subList(0, index + 1) + next
        val trimmed = if (kept.size > MAX_STATES) kept.drop(kept.size - MAX_STATES) else kept
        return EditHistory(trimmed)
    }

    fun undo(): EditHistory = if (canUndo) copy(index = index - 1) else this

    fun redo(): EditHistory = if (canRedo) copy(index = index + 1) else this

    companion object {
        const val MAX_STATES = 100

        /** A history holding only the photo as opened, [width] × [height]. */
        fun of(
            width: Int,
            height: Int,
        ): EditHistory = EditHistory(listOf(ImageEdit(width, height)))
    }
}

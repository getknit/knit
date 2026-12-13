package app.getknit.knit.edit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation

/**
 * Draws an [ImageEdit] over its photo, on an `android.graphics.Canvas`. The editor's screen and the exported picture both
 * draw through [draw], so the screen shows what will be sent: the same marker paths, the same box fills, and emoji and
 * text through the same font path.
 */
object EditRender {
    /** The matrix taking the photo's pixels to the edited picture's: [crop] cut out, then [turns] quarters clockwise. */
    fun sourceToOutput(
        crop: EditRect,
        turns: Int,
    ): Matrix =
        Matrix().apply {
            postTranslate(-crop.left, -crop.top)
            // The same corners EditGeometry.toOutput maps: turned about the origin, then moved back into view.
            when (turns % TURNS) {
                ONE_TURN -> {
                    postRotate(QUARTER)
                    postTranslate(crop.height, 0f)
                }

                HALF_TURN -> {
                    postRotate(HALF)
                    postTranslate(crop.width, crop.height)
                }

                THREE_TURNS -> {
                    postRotate(THREE_QUARTERS)
                    postTranslate(0f, crop.width)
                }
            }
        }

    /**
     * Draws [photo] and [edit]'s marks, cut to [crop] and turned [turns] quarters, into [canvas] at the edited picture's
     * pixels, clipped to it. [crop] and [turns] default to the edit's own; the crop tool draws the whole photo.
     */
    fun draw(
        canvas: Canvas,
        photo: Bitmap,
        edit: ImageEdit,
        crop: EditRect = edit.crop,
        turns: Int = edit.quarterTurns,
    ) {
        canvas.withClip(0f, 0f, EditGeometry.outputWidth(crop, turns).toFloat(), EditGeometry.outputHeight(crop, turns).toFloat()) {
            concat(sourceToOutput(crop, turns))
            drawBitmap(photo, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
            for (mark in edit.marks) drawMark(this, mark)
        }
    }

    /**
     * The edited picture: [photo] with [edit] applied, on a new software bitmap; [photo] itself is not touched. An opaque
     * photo stays opaque, so it is sent as the JPEG it came as.
     */
    fun export(
        photo: Bitmap,
        edit: ImageEdit,
    ): Bitmap {
        require(photo.width == edit.width && photo.height == edit.height) {
            "a ${edit.width} x ${edit.height} edit on a ${photo.width} x ${photo.height} photo"
        }
        val out = createBitmap(edit.outputWidth, edit.outputHeight)
        out.setHasAlpha(photo.hasAlpha())
        draw(Canvas(out), photo, edit)
        return out
    }

    /**
     * [text]'s width and height over its font size, for [Mark.Label.widthPerSize] and [Mark.Label.heightPerSize]: measured
     * with the paint [draw] uses, so a touch lands on the label as drawn.
     */
    fun measure(
        text: String,
        kind: Mark.Label.Kind,
    ): Pair<Float, Float> {
        val paint = labelPaint(kind, MEASURE_SIZE)
        val metrics = paint.fontMetrics
        return paint.measureText(text) / MEASURE_SIZE to (metrics.descent - metrics.ascent) / MEASURE_SIZE
    }

    fun drawMark(
        canvas: Canvas,
        mark: Mark,
    ) {
        when (mark) {
            is Mark.Stroke -> drawStroke(canvas, mark)
            is Mark.Box -> canvas.drawRect(mark.rect.left, mark.rect.top, mark.rect.right, mark.rect.bottom, fill(mark.color))
            is Mark.Label -> drawLabel(canvas, mark)
        }
    }

    private fun drawStroke(
        canvas: Canvas,
        stroke: Mark.Stroke,
    ) {
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = stroke.color
                style = Paint.Style.STROKE
                strokeWidth = stroke.width
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
        val first = stroke.points.firstOrNull() ?: return
        if (stroke.points.size == 1) {
            canvas.drawPoint(first.x, first.y, paint)
            return
        }
        val path = Path().apply { moveTo(first.x, first.y) }
        // Through the midpoints, each sample a control point: a finger's samples drawn as a smooth line, not a polygon.
        for (i in 1 until stroke.points.lastIndex) {
            val p = stroke.points[i]
            val next = stroke.points[i + 1]
            path.quadTo(p.x, p.y, (p.x + next.x) / 2, (p.y + next.y) / 2)
        }
        val last = stroke.points.last()
        path.lineTo(last.x, last.y)
        canvas.drawPath(path, paint)
    }

    private fun drawLabel(
        canvas: Canvas,
        label: Mark.Label,
    ) {
        val paint = labelPaint(label.kind, label.size)
        val metrics = paint.fontMetrics
        val baseline = -(metrics.ascent + metrics.descent) / 2
        canvas.withTranslation(label.x, label.y) {
            rotate(label.rotation)
            if (label.kind == Mark.Label.Kind.Text) {
                // An outline in the opposite shade keeps the text readable over a photo of its own colour.
                val outline =
                    Paint(paint).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = label.size * OUTLINE_PER_SIZE
                        strokeJoin = Paint.Join.ROUND
                        color = if (isLight(label.color)) Color.BLACK else Color.WHITE
                    }
                drawText(label.text, 0f, baseline, outline)
                paint.color = label.color
            }
            drawText(label.text, 0f, baseline, paint)
        }
    }

    private fun labelPaint(
        kind: Mark.Label.Kind,
        size: Float,
    ): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            textAlign = Paint.Align.CENTER
            // A colour emoji keeps its own colours; only the paint's alpha would reach it, and it is opaque.
            color = Color.BLACK
            isFakeBoldText = kind == Mark.Label.Kind.Text
        }

    private fun fill(color: Int): Paint = Paint().apply { this.color = color }

    /** Whether [color] is light enough that a dark outline sets it off. */
    private fun isLight(color: Int): Boolean =
        LUMA_RED * Color.red(color) + LUMA_GREEN * Color.green(color) + LUMA_BLUE * Color.blue(color) > LIGHT_LUMA

    private const val TURNS = 4
    private const val QUARTER = 90f
    private const val HALF = 180f
    private const val THREE_QUARTERS = 270f
    private const val ONE_TURN = 1
    private const val HALF_TURN = 2
    private const val THREE_TURNS = 3
    private const val MEASURE_SIZE = 100f
    private const val OUTLINE_PER_SIZE = 0.12f
    private const val LUMA_RED = 0.299f
    private const val LUMA_GREEN = 0.587f
    private const val LUMA_BLUE = 0.114f
    private const val LIGHT_LUMA = 140f
}

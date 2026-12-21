package app.getknit.knit.ui.edit

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.Rotate90DegreesCw
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Square
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import androidx.core.view.WindowCompat
import app.getknit.knit.R
import app.getknit.knit.edit.EditGeometry
import app.getknit.knit.edit.EditPoint
import app.getknit.knit.edit.EditRect
import app.getknit.knit.edit.EditRender
import app.getknit.knit.edit.ImageEdit
import app.getknit.knit.edit.Mark
import app.getknit.knit.ui.chat.EmojiPickerSheet
import app.getknit.knit.ui.preview.KnitPreview
import app.getknit.knit.ui.redact.ViewTransform
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What a one-finger gesture on the photo does. */
enum class EditTool { Move, Draw, Box, Crop }

/**
 * A staged photo in the editor (GitHub #25), in place of the chat as the Cover faces review is. What the screen shows is
 * what will be sent: the photo and every mark are drawn by [EditRender.draw], the renderer the sent photo is made with.
 *
 * Every change is reported as one step through [onChange], a step [onUndo] takes back: a marker line or a box when the
 * finger lifts, an emoji or a line of text when it is placed, a label's move, resize or turn when the gesture ends, a crop
 * when it is applied, a turn at once. Two fingers zoom the photo, or resize and turn the label chosen. Leaving with
 * changes asks first; Back is the same as [onCancel]'s button.
 */
@Composable
@Suppress("LongParameterList", "LongMethod") // the photo, its edit, and every way the person changes or leaves it
fun PhotoEditorScreenContent(
    photo: Bitmap,
    edit: ImageEdit,
    canUndo: Boolean,
    canRedo: Boolean,
    onChange: ((ImageEdit) -> ImageEdit) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSaveCopy: () -> Unit,
    onDone: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    savingCopy: Boolean = false,
    initialTool: EditTool = EditTool.Move,
    initialLabel: Int? = null,
) {
    // Saved, as the open dialogs and the text typed in them are: the activity is recreated on a turn of the phone.
    var tool by rememberSaveable { mutableStateOf(initialTool) }
    var color by rememberSaveable { mutableIntStateOf(PALETTE.first().argb) }
    var width by rememberSaveable { mutableStateOf(StrokeWidth.Medium) }
    var selected by rememberSaveable { mutableStateOf(initialLabel) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var typing by rememberSaveable { mutableStateOf(false) }
    var discarding by rememberSaveable { mutableStateOf(false) }
    // Where the next label goes and how big, in the photo's pixels: the middle of what the screen shows, kept by the
    // canvas after each composition and read only when a label is placed.
    val placement = remember { PlacementHolder(Placement.middleOf(edit)) }
    // A label goes where the canvas last said, or the photo's middle should that ever not be a place.
    val placeLabel = { placement.value.takeIf { it.isFinite() } ?: Placement.middleOf(edit) }

    val leave = {
        if (edit.changed) discarding = true else onCancel()
    }
    // Always on: while Done makes the edit, Back is taken and ignored. Off, it fell through to the chat, which left and
    // cancelled the edit with the staged photo.
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { if (!busy) leave() }
    PhotoEditorBarIcons()
    // A label undone or removed is no longer the one chosen.
    val chosen = selected?.takeIf { (edit.marks.getOrNull(it) as? Mark.Label) != null }

    Column(modifier = modifier.fillMaxSize().background(Color.Black).testTag("screen_photo_editor")) {
        TopBar(
            canUndo = canUndo && !busy,
            canRedo = canRedo && !busy,
            busy = busy,
            savingCopy = savingCopy,
            onCancel = leave,
            onUndo = onUndo,
            onRedo = onRedo,
            onSaveCopy = onSaveCopy,
            onDone = onDone,
            modifier = Modifier.windowInsetsPadding(BAR_INSETS.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            EditCanvas(
                photo = photo,
                edit = edit,
                tool = if (busy) EditTool.Move else tool,
                editable = !busy,
                color = color,
                strokeDp = width.widthDp,
                chosenLabel = chosen,
                onSelect = { selected = it },
                onChange = onChange,
                placement = placement,
                onCropApplied = { tool = EditTool.Move },
            )
        }
        Tools(
            tool = tool,
            color = color,
            width = width,
            labelChosen = chosen != null,
            enabled = !busy,
            onTool = {
                tool = it
                selected = null
            },
            onEmoji = { picking = true },
            onText = { typing = true },
            onRotate = { onChange { it.rotated() } },
            onColor = { argb ->
                color = argb
                // A chosen text label takes the colour too, as one step.
                chosen?.let { index ->
                    val label = edit.marks[index] as Mark.Label
                    if (label.kind == Mark.Label.Kind.Text) onChange { it.replacingMark(index, label.copy(color = argb)) }
                }
            },
            onWidth = { width = it },
            onDeleteLabel = {
                chosen?.let { index -> onChange { it.removingMark(index) } }
                selected = null
            },
            modifier = Modifier.windowInsetsPadding(BAR_INSETS.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
        )
    }

    if (picking) {
        EmojiPickerSheet(
            paneTitle = stringResource(R.string.edit_tool_emoji),
            onPick = { emoji ->
                picking = false
                val next = edit.marks.size
                onChange { it.withMark(newLabel(emoji, Mark.Label.Kind.Emoji, placeLabel(), android.graphics.Color.BLACK)) }
                selected = next
                tool = EditTool.Move
            },
            onDismiss = { picking = false },
        )
    }
    if (typing) {
        TextDialog(
            onDone = { text ->
                typing = false
                val next = edit.marks.size
                onChange {
                    it.withMark(
                        newLabel(
                            text,
                            Mark.Label.Kind.Text,
                            placeLabel().let { at ->
                                at.copy(size = at.size / 2)
                            },
                            color,
                        ),
                    )
                }
                selected = next
                tool = EditTool.Move
            },
            onDismiss = { typing = false },
        )
    }
    // Asked only while there is something to lose: a saved answer the edit no longer needs is not drawn.
    if (discarding && edit.changed) {
        DiscardDialog(
            onDiscard = {
                discarding = false
                onCancel()
            },
            onKeep = { discarding = false },
        )
    }
}

/**
 * The editor's bars are black whatever the theme, so the system bars' icons are drawn light while it shows, and put back
 * as they were when it goes. The navigation bar's contrast scrim is off meanwhile: on 3-button navigation it is light in
 * a light theme, and light buttons on it could not be seen. Nothing outside an activity (a preview).
 */
@Composable
private fun PhotoEditorBarIcons() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = view.context.activity()?.window ?: return@DisposableEffect onDispose {}
        val bars = WindowCompat.getInsetsController(window, view)
        val status = bars.isAppearanceLightStatusBars
        val navigation = bars.isAppearanceLightNavigationBars
        val contrast = window.isNavigationBarContrastEnforced
        bars.isAppearanceLightStatusBars = false
        bars.isAppearanceLightNavigationBars = false
        window.isNavigationBarContrastEnforced = false
        onDispose {
            bars.isAppearanceLightStatusBars = status
            bars.isAppearanceLightNavigationBars = navigation
            window.isNavigationBarContrastEnforced = contrast
        }
    }
}

private tailrec fun Context.activity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.activity()
        else -> null
    }

/**
 * What the bars keep clear of: the system bars and a cutout, never the keyboard. A dialog's keyboard (the Text dialog's,
 * the emoji search's) is a window over the editor: padded for it, the bars took the photo's room, down to 0 px in
 * landscape, and the view's fit and zoom were thrown away.
 */
private val BAR_INSETS: WindowInsets
    @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)

/** Where a new label goes, in the photo's pixels, how big as a font size, and turned so it stands upright on screen. */
data class Placement(
    val x: Float,
    val y: Float,
    val size: Float,
    val rotation: Float,
) {
    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && size.isFinite() && size > 0f && rotation.isFinite()

    companion object {
        /** The middle of [edit]'s photo, a fifth of its short side tall: where a label goes before the canvas says. */
        fun middleOf(edit: ImageEdit): Placement =
            Placement(edit.width / 2f, edit.height / 2f, min(edit.width, edit.height) / LABEL_SHARE, 0f)

        /**
         * The middle of a view [viewWidth] × [viewHeight] showing the picture through [t], [frame] turned [turns] times,
         * a fifth of its short side tall, upright on screen. Null for a view with no room: a canvas squeezed to 0 px
         * fits the picture at a scale of 0, and every point it maps is NaN.
         */
        fun inView(
            viewWidth: Float,
            viewHeight: Float,
            t: ViewTransform,
            frame: EditRect,
            turns: Int,
        ): Placement? {
            if (!(viewWidth > 0f && viewHeight > 0f && t.scale > 0f)) return null
            val at = EditGeometry.toSource(t.toPhotoX(viewWidth / 2), t.toPhotoY(viewHeight / 2), frame, turns)
            return Placement(at.x, at.y, min(viewWidth, viewHeight) / LABEL_SHARE / t.scale, -QUARTER * turns).takeIf { it.isFinite() }
        }
    }
}

/** The latest [Placement], written by the canvas once a composition lands and read when a label is placed. */
class PlacementHolder(
    var value: Placement,
)

private fun newLabel(
    text: String,
    kind: Mark.Label.Kind,
    at: Placement,
    color: Int,
): Mark.Label {
    val (w, h) = EditRender.measure(text, kind)
    return Mark.Label(text, kind, at.x, at.y, at.size, at.rotation, color, w, h)
}

/** The marker's widths, as screen dp at the zoom the line is drawn at. */
enum class StrokeWidth(
    val widthDp: Float,
    val label: Int,
) {
    Thin(THIN_DP, R.string.edit_width_thin),
    Medium(MEDIUM_DP, R.string.edit_width_medium),
    Thick(THICK_DP, R.string.edit_width_thick),
}

private const val THIN_DP = 3f
private const val MEDIUM_DP = 7f
private const val THICK_DP = 14f

/** A colour the marker, a box or text can take, and its spoken name. */
class PaletteColor(
    val argb: Int,
    val name: Int,
)

private val PALETTE =
    listOf(
        PaletteColor(0xFFFFFFFF.toInt(), R.string.edit_color_white),
        PaletteColor(0xFF000000.toInt(), R.string.edit_color_black),
        PaletteColor(0xFFE53935.toInt(), R.string.edit_color_red),
        PaletteColor(0xFFFDD835.toInt(), R.string.edit_color_yellow),
        PaletteColor(0xFF43A047.toInt(), R.string.edit_color_green),
        PaletteColor(0xFF1E88E5.toInt(), R.string.edit_color_blue),
    )

@Composable
@Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList") // one gesture loop, told apart by the tool
private fun EditCanvas(
    photo: Bitmap,
    edit: ImageEdit,
    tool: EditTool,
    editable: Boolean,
    color: Int,
    strokeDp: Float,
    chosenLabel: Int?,
    onSelect: (Int?) -> Unit,
    onChange: ((ImageEdit) -> ImageEdit) -> Unit,
    placement: PlacementHolder,
    onCropApplied: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewWidth = constraints.maxWidth.toFloat()
        val viewHeight = constraints.maxHeight.toFloat()
        val density = LocalDensity.current
        val cropping = tool == EditTool.Crop
        // The crop tool shows the whole photo, turned as the edit turns it, with the crop drawn over it.
        val frame = if (cropping) edit.whole else edit.crop
        val turns = edit.quarterTurns
        val outW = EditGeometry.outputWidth(frame, turns)
        val outH = EditGeometry.outputHeight(frame, turns)
        val fit = remember(outW, outH, viewWidth, viewHeight) { ViewTransform.fit(outW, outH, viewWidth, viewHeight) }
        var transform by remember(fit) { mutableStateOf(fit) }
        // What a gesture is making, drawn live and handed to onChange as one step when the finger lifts.
        var live by remember { mutableStateOf<ImageEdit?>(null) }
        // The crop not yet applied, kept through a turn of the phone. An undo or a redo makes a new one, and the gesture
        // loop below outlives it: the loop reads and writes whichever is current through [draft].
        val cropDraftState =
            rememberSaveable(cropping, edit.crop, turns, stateSaver = EditRectSaver) {
                mutableStateOf(EditGeometry.rectToOutput(edit.crop, edit.whole, turns))
            }
        var cropDraft by cropDraftState
        val draft by rememberUpdatedState(cropDraftState)
        val current by rememberUpdatedState(edit)
        val chosen by rememberUpdatedState(chosenLabel)
        val change by rememberUpdatedState(onChange)
        val slop = with(density) { TOUCH_SLOP.toPx() }
        val strokePx = with(density) { strokeDp.dp.toPx() }
        val photoLabel = stringResource(R.string.edit_photo)

        val t = transform
        // Where the next label goes: the middle of the view, a fifth of its short side tall, upright on screen. A view
        // with no room leaves the last place as it was.
        SideEffect {
            Placement.inView(viewWidth, viewHeight, t, frame, turns)?.let { placement.value = it }
        }

        Canvas(
            modifier =
                Modifier
                    .fillMaxSize()
                    .testTag("edit_photo")
                    .semantics { contentDescription = photoLabel }
                    .pointerInput(fit, tool, editable, color, strokePx, frame, turns) {
                        if (!editable) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val start = down.position
                            val toSource = { p: Offset ->
                                val tr = transform
                                EditGeometry.toSource(tr.toPhotoX(p.x), tr.toPhotoY(p.y), frame, turns)
                            }
                            val base = current
                            val startSource = toSource(start)
                            // A label under the finger, in the move tool: the one the gesture moves.
                            val grabbed =
                                if (tool == EditTool.Move) base.labelAt(startSource.x, startSource.y, slop / transform.scale) else null
                            if (grabbed != null) onSelect(grabbed)
                            val cropHandle = if (cropping) cropHandleAt(draft.value, start, transform, slop) else null
                            val cropStart = draft.value
                            val points = mutableListOf(startSource)
                            var pinched = false
                            var dragging = false
                            var labelEdit: Mark.Label? = null
                            do {
                                val event = awaitPointerEvent()
                                if (event.changes.count { it.pressed } > 1) pinched = true
                                val target = grabbed ?: chosen
                                if (pinched) {
                                    val centroid = event.calculateCentroid()
                                    val label = target?.let { (labelEdit ?: base.marks.getOrNull(it)) as? Mark.Label }
                                    if (tool == EditTool.Move && target != null && label != null) {
                                        // Two fingers on a chosen label resize and turn it.
                                        val turned =
                                            label.copy(
                                                size =
                                                    (label.size * event.calculateZoom()).coerceIn(
                                                        MIN_LABEL_PX,
                                                        max(base.width, base.height).toFloat(),
                                                    ),
                                                rotation = label.rotation + event.calculateRotation(),
                                            )
                                        labelEdit = turned
                                        live = base.replacingMark(target, turned)
                                    } else if (centroid != Offset.Unspecified) {
                                        live = null
                                        val pan = event.calculatePan()
                                        transform =
                                            transform
                                                .zoomedAround(
                                                    centroid.x,
                                                    centroid.y,
                                                    event.calculateZoom(),
                                                    fit.scale,
                                                    fit.scale * ViewTransform.MAX_ZOOM,
                                                ).panned(pan.x, pan.y)
                                                .clamped(outW, outH, viewWidth, viewHeight)
                                    }
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                } else {
                                    val moved = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!dragging && (moved.position - start).getDistance() > viewConfiguration.touchSlop) dragging = true
                                    val here = toSource(moved.position)
                                    when (tool) {
                                        EditTool.Draw -> {
                                            if (moved.positionChanged()) points += here
                                            live = base.withMark(Mark.Stroke(points.toList(), color, strokePx / transform.scale))
                                        }

                                        EditTool.Box -> {
                                            if (dragging) {
                                                live =
                                                    base.withMark(
                                                        Mark.Box(EditRect.spanning(startSource.x, startSource.y, here.x, here.y), color),
                                                    )
                                            }
                                        }

                                        EditTool.Move -> {
                                            val label = grabbed?.let { base.marks[it] as? Mark.Label }
                                            if (dragging && grabbed != null && label != null) {
                                                val dragged =
                                                    label.copy(
                                                        x = label.x + here.x - startSource.x,
                                                        y =
                                                            label.y + here.y - startSource.y,
                                                    )
                                                labelEdit = dragged
                                                live = base.replacingMark(grabbed, dragged)
                                            } else if (dragging) {
                                                // One finger off any label pans the zoomed photo.
                                                val pan = moved.position - moved.previousPosition
                                                transform = transform.panned(pan.x, pan.y).clamped(outW, outH, viewWidth, viewHeight)
                                            }
                                        }

                                        EditTool.Crop -> {
                                            if (dragging && cropHandle != null) {
                                                val tr = transform
                                                draft.value =
                                                    dragCrop(
                                                        cropStart,
                                                        cropHandle,
                                                        (moved.position.x - start.x) / tr.scale,
                                                        (moved.position.y - start.y) / tr.scale,
                                                        outW.toFloat(),
                                                        outH.toFloat(),
                                                    )
                                            }
                                        }
                                    }
                                    moved.consume()
                                }
                            } while (event.changes.any { it.pressed })

                            val made = live
                            live = null
                            val label = labelEdit
                            val target = grabbed ?: chosen
                            when {
                                label != null && target != null -> {
                                    change { it.replacingMark(target, label) }
                                }

                                // A pinch only zoomed the view.
                                pinched -> {}

                                tool == EditTool.Draw && made != null -> {
                                    change { it.withMark(made.marks.last()) }
                                }

                                tool == EditTool.Box && made != null -> {
                                    val box = made.marks.last() as Mark.Box
                                    if (box.rect.width >= 1f && box.rect.height >= 1f) change { it.withMark(box) }
                                }

                                tool == EditTool.Move && !dragging && grabbed == null -> {
                                    onSelect(null)
                                }
                            }
                        }
                    },
        ) {
            val shown = live ?: edit
            val tr = transform
            drawIntoCanvas { canvas ->
                canvas.nativeCanvas.withTranslation(tr.offsetX, tr.offsetY) {
                    scale(tr.scale, tr.scale)
                    EditRender.draw(this, photo, shown, frame, turns)
                }
            }
            // The chosen label's outline, turned with it.
            val label = chosenLabel?.let { shown.marks.getOrNull(it) as? Mark.Label }
            if (label != null && !cropping) {
                val centre = EditGeometry.toOutput(label.x, label.y, frame, turns)
                val cx = tr.toViewX(centre.x)
                val cy = tr.toViewY(centre.y)
                val hw = label.halfWidth * tr.scale + OUTLINE_PAD
                val hh = label.halfHeight * tr.scale + OUTLINE_PAD
                rotate(label.rotation + QUARTER * turns, Offset(cx, cy)) {
                    val dashes = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
                    drawRect(Color.Black, Offset(cx - hw, cy - hh), Size(2 * hw, 2 * hh), style = Stroke(3.dp.toPx()))
                    drawRect(Color.White, Offset(cx - hw, cy - hh), Size(2 * hw, 2 * hh), style = Stroke(2.dp.toPx(), pathEffect = dashes))
                }
            }
            if (cropping) {
                val r = cropDraft
                val left = tr.toViewX(r.left)
                val top = tr.toViewY(r.top)
                val right = tr.toViewX(r.right)
                val bottom = tr.toViewY(r.bottom)
                val shade = Color.Black.copy(alpha = CROP_SHADE_ALPHA)
                drawRect(shade, Offset(0f, 0f), Size(size.width, top))
                drawRect(shade, Offset(0f, bottom), Size(size.width, size.height - bottom))
                drawRect(shade, Offset(0f, top), Size(left, bottom - top))
                drawRect(shade, Offset(right, top), Size(size.width - right, bottom - top))
                drawRect(Color.White, Offset(left, top), Size(right - left, bottom - top), style = Stroke(2.dp.toPx()))
                val handle = 10.dp.toPx()
                for ((hx, hy) in listOf(left to top, right to top, left to bottom, right to bottom)) {
                    drawRect(Color.White, Offset(hx - handle / 2, hy - handle / 2), Size(handle, handle))
                }
            }
        }

        // One node per label, for TalkBack and tests: choosing it, and deleting it as an action.
        val emojiLabel = R.string.edit_label_emoji
        val textLabel = R.string.edit_label_text
        val deleteLabel = stringResource(R.string.edit_delete_label)
        val minTarget = with(density) { MIN_TARGET.toPx() }
        edit.marks.forEachIndexed { index, mark ->
            if (mark !is Mark.Label || cropping) return@forEachIndexed
            val description = stringResource(if (mark.kind == Mark.Label.Kind.Emoji) emojiLabel else textLabel, mark.text)
            val centre = EditGeometry.toOutput(mark.x, mark.y, frame, turns)
            val size = max(2 * max(mark.halfWidth, mark.halfHeight) * t.scale, minTarget)
            Box(
                Modifier
                    // Absolute: the canvas draws from the left whatever the layout direction, and its labels with it.
                    // From the left in either direction: BoxWithConstraints puts a child at its start, the right in RTL.
                    .align(AbsoluteAlignment.TopLeft)
                    .absoluteOffset {
                        IntOffset((t.toViewX(centre.x) - size / 2).roundToInt(), (t.toViewY(centre.y) - size / 2).roundToInt())
                    }.size(with(density) { size.toDp() })
                    .testTag("edit_label_$index")
                    .semantics {
                        contentDescription = description
                        role = Role.Button
                        selected = index == chosenLabel
                        if (editable) {
                            onClick {
                                onSelect(index)
                                true
                            }
                            customActions =
                                listOf(
                                    CustomAccessibilityAction(deleteLabel) {
                                        onChange { it.removingMark(index) }
                                        onSelect(null)
                                        true
                                    },
                                )
                        }
                    },
            )
        }

        if (cropping) {
            CropControls(
                onReset = { cropDraft = EditRect(0f, 0f, outW.toFloat(), outH.toFloat()) },
                onApply = {
                    val r = cropDraft
                    onChange { it.croppedTo(EditGeometry.rectToSource(r.left, r.top, r.right, r.bottom, it.whole, it.quarterTurns)) }
                    onCropApplied()
                },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

/** Which part of the crop a drag moves: a corner, or the whole rectangle. */
private enum class CropHandle { TopLeft, TopRight, BottomLeft, BottomRight, Inside }

/** The handle under the view point [at], within [slop] of a corner, or the inside; null outside the crop. */
private fun cropHandleAt(
    crop: EditRect,
    at: Offset,
    t: ViewTransform,
    slop: Float,
): CropHandle? {
    val left = t.toViewX(crop.left)
    val top = t.toViewY(crop.top)
    val right = t.toViewX(crop.right)
    val bottom = t.toViewY(crop.bottom)
    val near = { x: Float, y: Float -> abs(at.x - x) <= slop && abs(at.y - y) <= slop }
    return when {
        near(left, top) -> CropHandle.TopLeft
        near(right, top) -> CropHandle.TopRight
        near(left, bottom) -> CropHandle.BottomLeft
        near(right, bottom) -> CropHandle.BottomRight
        at.x in left..right && at.y in top..bottom -> CropHandle.Inside
        else -> null
    }
}

/**
 * [start] dragged by ([dx], [dy]) at [handle], in the picture's pixels: a corner moves on its own, never past the
 * opposite one less [ImageEdit.MIN_CROP], and the inside moves the whole rectangle; either way it stays in the picture.
 */
@Suppress("LongParameterList")
private fun dragCrop(
    start: EditRect,
    handle: CropHandle,
    dx: Float,
    dy: Float,
    width: Float,
    height: Float,
): EditRect {
    val minSide = min(ImageEdit.MIN_CROP.toFloat(), min(width, height))
    return when (handle) {
        CropHandle.Inside -> {
            val x = (start.left + dx).coerceIn(0f, width - start.width)
            val y = (start.top + dy).coerceIn(0f, height - start.height)
            EditRect(x, y, x + start.width, y + start.height)
        }

        CropHandle.TopLeft -> {
            start.copy(
                left = (start.left + dx).coerceIn(0f, start.right - minSide),
                top =
                    (start.top + dy).coerceIn(
                        0f,
                        start.bottom - minSide,
                    ),
            )
        }

        CropHandle.TopRight -> {
            start.copy(
                right = (start.right + dx).coerceIn(start.left + minSide, width),
                top =
                    (start.top + dy).coerceIn(
                        0f,
                        start.bottom - minSide,
                    ),
            )
        }

        CropHandle.BottomLeft -> {
            start.copy(
                left = (start.left + dx).coerceIn(0f, start.right - minSide),
                bottom =
                    (start.bottom + dy).coerceIn(start.top + minSide, height),
            )
        }

        CropHandle.BottomRight -> {
            start.copy(
                right = (start.right + dx).coerceIn(start.left + minSide, width),
                bottom =
                    (start.bottom + dy).coerceIn(start.top + minSide, height),
            )
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun TopBar(
    canUndo: Boolean,
    canRedo: Boolean,
    busy: Boolean,
    savingCopy: Boolean,
    onCancel: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSaveCopy: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BarButton(Icons.Filled.Close, R.string.action_cancel, "edit_cancel", enabled = !busy, onClick = onCancel)
        Box(Modifier.weight(1f))
        BarButton(Icons.AutoMirrored.Filled.Undo, R.string.action_undo, "edit_undo", enabled = canUndo, onClick = onUndo)
        BarButton(Icons.AutoMirrored.Filled.Redo, R.string.edit_redo, "edit_redo", enabled = canRedo, onClick = onRedo)
        // Spins while the copy is written, and takes no second tap meanwhile.
        BarButton(
            Icons.Filled.SaveAlt,
            R.string.edit_save_copy,
            "edit_save_copy",
            enabled = !busy && !savingCopy,
            working = savingCopy,
            onClick = onSaveCopy,
        )
        val doneLabel = stringResource(R.string.action_done)
        FilledIconButton(
            onClick = onDone,
            enabled = !busy,
            modifier =
                Modifier
                    .padding(start = 8.dp)
                    .size(48.dp)
                    .testTag("edit_done")
                    .then(if (busy) Modifier.semantics { contentDescription = doneLabel } else Modifier),
        ) {
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp, color = LocalContentColor.current)
            } else {
                Icon(Icons.Filled.Check, contentDescription = doneLabel)
            }
        }
    }
}

/** An icon button on the black bars; while [working], a spinner in the icon's place, the button keeping its name. */
@Composable
@Suppress("LongParameterList")
private fun BarButton(
    icon: ImageVector,
    label: Int,
    tag: String,
    enabled: Boolean,
    working: Boolean = false,
    onClick: () -> Unit,
) {
    val name = stringResource(label)
    IconButton(
        onClick = onClick,
        enabled = enabled,
        colors =
            IconButtonDefaults.iconButtonColors(
                contentColor = Color.White,
                disabledContentColor = Color.White.copy(alpha = DISABLED_ALPHA),
            ),
        modifier =
            Modifier
                .size(48.dp)
                .testTag(tag)
                .then(if (working) Modifier.semantics { contentDescription = name } else Modifier),
    ) {
        if (working) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp, color = Color.White)
        } else {
            Icon(icon, contentDescription = name)
        }
    }
}

@Composable
@Suppress("LongParameterList", "LongMethod")
private fun Tools(
    tool: EditTool,
    color: Int,
    width: StrokeWidth,
    labelChosen: Boolean,
    enabled: Boolean,
    onTool: (EditTool) -> Unit,
    onEmoji: () -> Unit,
    onText: () -> Unit,
    onRotate: () -> Unit,
    onColor: (Int) -> Unit,
    onWidth: (StrokeWidth) -> Unit,
    onDeleteLabel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth().background(Color.Black).padding(vertical = 4.dp)) {
        if (tool == EditTool.Draw || tool == EditTool.Box || labelChosen) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(Modifier.selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
                    for (swatch in PALETTE) {
                        val name = stringResource(swatch.name)
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .selectable(
                                        selected = swatch.argb == color,
                                        enabled = enabled,
                                        role = Role.RadioButton,
                                    ) { onColor(swatch.argb) }
                                    .semantics { contentDescription = name }
                                    .testTag("edit_color_${PALETTE.indexOf(swatch)}"),
                        ) {
                            Box(
                                Modifier
                                    .size(if (swatch.argb == color) 32.dp else 26.dp)
                                    .background(Color(swatch.argb), CircleShape)
                                    .border(2.dp, if (swatch.argb == color) Color.White else Color.Gray, CircleShape),
                            )
                        }
                    }
                }
                if (labelChosen) {
                    BarButton(
                        Icons.Filled.Delete,
                        R.string.edit_delete_label,
                        "edit_delete_label",
                        enabled = enabled,
                        onClick = onDeleteLabel,
                    )
                }
            }
        }
        if (tool == EditTool.Draw) {
            // The marker's widths on a row of their own: beside the six colours they ran off a phone's width. The one
            // chosen is ringed, not only lighter.
            Row(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (w in StrokeWidth.entries) {
                    val name = stringResource(w.label)
                    val chosen = w == width
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .selectable(selected = chosen, enabled = enabled, role = Role.RadioButton) { onWidth(w) }
                                .semantics { contentDescription = name }
                                .testTag("edit_width_${w.name}"),
                    ) {
                        if (chosen) Box(Modifier.size(WIDTH_RING).border(2.dp, Color.White, CircleShape))
                        Box(
                            Modifier
                                .size((w.widthDp + 4).dp)
                                .background(if (chosen) Color.White else Color.Gray, CircleShape),
                        )
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            ToolButton(Icons.Filled.Draw, R.string.edit_tool_draw, "edit_tool_draw", tool == EditTool.Draw, enabled) {
                onTool(if (tool == EditTool.Draw) EditTool.Move else EditTool.Draw)
            }
            BarButton(Icons.Outlined.EmojiEmotions, R.string.edit_tool_emoji, "edit_tool_emoji", enabled = enabled, onClick = onEmoji)
            BarButton(Icons.Filled.TextFields, R.string.edit_tool_text, "edit_tool_text", enabled = enabled, onClick = onText)
            ToolButton(Icons.Filled.Square, R.string.edit_tool_box, "edit_tool_box", tool == EditTool.Box, enabled) {
                onTool(if (tool == EditTool.Box) EditTool.Move else EditTool.Box)
            }
            ToolButton(Icons.Filled.Crop, R.string.edit_tool_crop, "edit_tool_crop", tool == EditTool.Crop, enabled) {
                onTool(if (tool == EditTool.Crop) EditTool.Move else EditTool.Crop)
            }
            BarButton(
                Icons.Filled.Rotate90DegreesCw,
                R.string.edit_rotate,
                "edit_rotate",
                enabled = enabled && tool != EditTool.Crop,
                onClick = onRotate,
            )
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun ToolButton(
    icon: ImageVector,
    label: Int,
    tag: String,
    on: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    IconToggleButton(
        checked = on,
        onCheckedChange = { onToggle() },
        enabled = enabled,
        colors =
            IconButtonDefaults.iconToggleButtonColors(
                contentColor = Color.White,
                checkedContentColor = Color.Black,
                checkedContainerColor = Color.White,
                disabledContentColor = Color.White.copy(alpha = DISABLED_ALPHA),
            ),
        modifier = Modifier.size(48.dp).testTag(tag),
    ) {
        Icon(icon, contentDescription = stringResource(label))
    }
}

@Composable
private fun CropControls(
    onReset: () -> Unit,
    onApply: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().background(Color.Black.copy(alpha = CROP_SHADE_ALPHA)).padding(8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        TextButton(onClick = onReset, modifier = Modifier.testTag("edit_crop_reset")) {
            Text(stringResource(R.string.edit_crop_reset), color = Color.White)
        }
        TextButton(onClick = onApply, modifier = Modifier.testTag("edit_crop_apply")) {
            Text(stringResource(R.string.edit_crop_apply), color = Color.White)
        }
    }
}

/**
 * One line of text to place. It takes the keyboard at once, and the keyboard's Done adds the line as Add does: at a large
 * font on a small phone the keyboard covers the buttons. With nothing typed, Done only closes the keyboard.
 */
@Composable
private fun TextDialog(
    onDone: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val line = text.replace('\n', ' ').trim()
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit_text_title)) },
        text = {
            // Asked in the dialog's own composition, once the field is in it: asked outside, it came before the field.
            LaunchedEffect(Unit) { focus.requestFocus() }
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(MAX_TEXT) },
                singleLine = true,
                label = { Text(stringResource(R.string.edit_text_field)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions =
                    KeyboardActions(onDone = { if (line.isEmpty()) defaultKeyboardAction(ImeAction.Done) else onDone(line) }),
                modifier = Modifier.focusRequester(focus).testTag("edit_text_field"),
            )
        },
        confirmButton = {
            TextButton(onClick = { onDone(line) }, enabled = line.isNotEmpty(), modifier = Modifier.testTag("edit_text_add")) {
                Text(stringResource(R.string.edit_text_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/** Asked before leaving an edit with changes. */
@Composable
private fun DiscardDialog(
    onDiscard: () -> Unit,
    onKeep: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onKeep,
        title = { Text(stringResource(R.string.edit_discard_title)) },
        confirmButton = {
            TextButton(onClick = onDiscard, modifier = Modifier.testTag("edit_discard")) { Text(stringResource(R.string.edit_discard)) }
        },
        dismissButton = {
            TextButton(onClick = onKeep) { Text(stringResource(R.string.edit_keep_editing)) }
        },
    )
}

/** How far outside a label or a crop corner a touch still lands on it: a finger's width. */
private val TOUCH_SLOP = 16.dp

/** The smallest a label's accessibility node gets: Material's touch target. */
private val MIN_TARGET = 48.dp

private const val QUARTER = 90f

/** A new label is this share of the short side shown: a fifth. */
private const val LABEL_SHARE = 5f
private const val MIN_LABEL_PX = 8f
private const val OUTLINE_PAD = 6f
private const val CROP_SHADE_ALPHA = 0.6f
private const val DISABLED_ALPHA = 0.38f

/** The ring round the marker width chosen. */
private val WIDTH_RING = 34.dp

/** An [EditRect] as its four sides, for a crop not yet applied to outlive a turn of the phone. */
private val EditRectSaver =
    listSaver<EditRect, Float>(
        save = { listOf(it.left, it.top, it.right, it.bottom) },
        restore = { EditRect(it[0], it[1], it[2], it[3]) },
    )

/** The longest line of text a label takes. */
private const val MAX_TEXT = 80

@Preview(name = "Marked up", widthDp = 411, heightDp = 891)
@Composable
fun PhotoEditorPreview() =
    KnitPreview {
        val photo = previewPhoto()
        val (w, h) = EditRender.measure("Meet here", Mark.Label.Kind.Text)
        val edit =
            ImageEdit(photo.width, photo.height)
                .withMark(Mark.Stroke(PREVIEW_LINE, 0xFFE53935.toInt(), 10f))
                .withMark(Mark.Box(EditRect(620f, 120f, 820f, 220f), 0xFF000000.toInt()))
                .withMark(Mark.Label("Meet here", Mark.Label.Kind.Text, 300f, 560f, 64f, -6f, 0xFFFDD835.toInt(), w, h))
        PhotoEditorScreenContent(photo, edit, canUndo = true, canRedo = false, {}, {}, {}, {}, {}, {}, initialTool = EditTool.Draw)
    }

@Preview(name = "Label chosen", widthDp = 411, heightDp = 891)
@Composable
fun PhotoEditorLabelChosenPreview() =
    KnitPreview {
        val photo = previewPhoto()
        val (w, h) = EditRender.measure("Meet here", Mark.Label.Kind.Text)
        val edit =
            ImageEdit(photo.width, photo.height)
                .withMark(Mark.Label("Meet here", Mark.Label.Kind.Text, 480f, 360f, 64f, -6f, 0xFFFDD835.toInt(), w, h))
        PhotoEditorScreenContent(photo, edit, canUndo = true, canRedo = false, {}, {}, {}, {}, {}, {}, initialLabel = 0)
    }

@Preview(name = "Text", showBackground = true)
@Composable
fun PhotoEditorTextDialogPreview() =
    KnitPreview {
        TextDialog(onDone = {}, onDismiss = {})
    }

@Preview(name = "Discard", showBackground = true)
@Composable
fun PhotoEditorDiscardDialogPreview() =
    KnitPreview {
        DiscardDialog(onDiscard = {}, onKeep = {})
    }

@Preview(name = "Cropping", widthDp = 411, heightDp = 891)
@Composable
fun PhotoEditorCropPreview() =
    KnitPreview {
        val photo = previewPhoto()
        val edit = ImageEdit(photo.width, photo.height).croppedTo(EditRect(120f, 80f, 760f, 620f)).rotated()
        PhotoEditorScreenContent(photo, edit, canUndo = true, canRedo = true, {}, {}, {}, {}, {}, {}, initialTool = EditTool.Crop)
    }

@Preview(name = "Saving", widthDp = 411, heightDp = 891)
@Composable
fun PhotoEditorBusyPreview() =
    KnitPreview {
        val photo = previewPhoto()
        PhotoEditorScreenContent(photo, ImageEdit(photo.width, photo.height).rotated(), canUndo = true, canRedo = false, {
        }, {}, {}, {}, {}, {}, busy = true)
    }

/** A drawn landscape rather than a photograph: no real picture ships in the sample data. */
@Composable
private fun previewPhoto(): Bitmap =
    remember {
        createBitmap(PREVIEW_WIDTH, PREVIEW_HEIGHT).apply {
            val canvas = android.graphics.Canvas(this)
            val paint = android.graphics.Paint()
            paint.shader =
                android.graphics.LinearGradient(
                    0f,
                    0f,
                    0f,
                    PREVIEW_HEIGHT.toFloat(),
                    Color(0xFF7FB2E5).toArgb(),
                    Color(0xFFD9C9A3).toArgb(),
                    android.graphics.Shader.TileMode.CLAMP,
                )
            canvas.drawRect(0f, 0f, PREVIEW_WIDTH.toFloat(), PREVIEW_HEIGHT.toFloat(), paint)
            paint.shader = null
            paint.color = Color(0xFF4E6B3A).toArgb()
            canvas.drawRect(0f, PREVIEW_HEIGHT * 0.65f, PREVIEW_WIDTH.toFloat(), PREVIEW_HEIGHT.toFloat(), paint)
            paint.color = Color(0xFF8D6E63).toArgb()
            canvas.drawRect(380f, 300f, 560f, 470f, paint)
        }
    }

private const val PREVIEW_WIDTH = 960
private const val PREVIEW_HEIGHT = 720
private val PREVIEW_LINE = listOf(EditPoint(380f, 260f), EditPoint(470f, 200f), EditPoint(560f, 260f), EditPoint(600f, 330f))

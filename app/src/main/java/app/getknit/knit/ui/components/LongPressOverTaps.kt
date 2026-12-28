package app.getknit.knit.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * Hears a long press that lands on something tappable inside this element which has no long press of its own: a link in
 * a [androidx.compose.material3.Text], a button, a `clickable`. Each takes the press for itself, so the long press of
 * whatever holds it (a chat bubble's menu) never hears it. A tap still goes to the tappable thing; once the long press
 * has fired, lifting the finger taps nothing.
 *
 * A press nothing inside took is left alone, for the holder's own `combinedClickable`, and so is one something around
 * this element took first (a list stopped mid-fling). So never put this over a child
 * that has an `onLongClick`: both would fire.
 */
fun Modifier.longPressOverTaps(onLongPress: () -> Unit): Modifier = this then LongPressOverTapsElement(onLongPress)

private data class LongPressOverTapsElement(
    val onLongPress: () -> Unit,
) : ModifierNodeElement<LongPressOverTapsNode>() {
    override fun create() = LongPressOverTapsNode(onLongPress)

    override fun update(node: LongPressOverTapsNode) {
        node.onLongPress = onLongPress
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "longPressOverTaps"
    }
}

private class LongPressOverTapsNode(
    var onLongPress: () -> Unit,
) : DelegatingNode(),
    CompositionLocalConsumerModifierNode {
    init {
        delegate(
            SuspendingPointerInputModifierNode {
                awaitEachGesture {
                    // The initial pass runs from the outside in: a press consumed by now went to something around this
                    // element, a list catching its own fling or the chat's `noTapsUntil`, and is not for the menu.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (down.isConsumed) return@awaitEachGesture
                    // The main pass of the same press reaches the children first: still unconsumed, it is nobody's inside.
                    if (awaitPointerEvent(PointerEventPass.Main).changes.none { it.isConsumed }) return@awaitEachGesture
                    val ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { awaitPressEnd() }
                    if (ended != null) return@awaitEachGesture
                    onLongPress()
                    currentValueOf(LocalHapticFeedback).performHapticFeedback(HapticFeedbackType.LongPress)
                    consumeUntilUp()
                }
            },
        )
    }
}

/** Returns once the press is over: lifted, slid off this element, or taken by a scroll or a swipe. */
private suspend fun AwaitPointerEventScope.awaitPressEnd() {
    // The final pass of the down itself, which the child consumed.
    awaitPointerEvent(PointerEventPass.Final)
    do {
        val event = awaitPointerEvent(PointerEventPass.Final)
        val over = event.changes.any { !it.pressed || it.isConsumed || it.isOutOfBounds(size, extendedTouchPadding) }
    } while (!over)
}

/** Takes the rest of the gesture ahead of the children, so the child under the finger drops its tap. */
private suspend fun AwaitPointerEventScope.consumeUntilUp() {
    do {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        event.changes.forEach { it.consume() }
    } while (event.changes.any { it.pressed })
}

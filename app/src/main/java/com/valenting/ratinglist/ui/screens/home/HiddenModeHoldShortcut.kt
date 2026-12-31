package com.valenting.ratinglist.ui.screens.home

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/** Deliberately has no clickable semantics, indication, or persistent state. */
internal fun Modifier.hiddenModeHoldShortcut(onEnable: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        if (currentEvent.changes.size != 1) return@awaitEachGesture
        val timeout = hiddenModeHoldDurationMillis(viewConfiguration.longPressTimeoutMillis)
            ?: return@awaitEachGesture
        down.consume()

        // One deadline for the entire press, including when no move events arrive.
        // A release or cancellation before that deadline must not activate the mode.
        val endedEarly = withTimeoutOrNull<Unit>(timeout) {
            while (true) {
                val change = awaitPointerEvent().changes.singleOrNull()
                if (change == null || change.id != down.id || change.isConsumed ||
                    (change.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                    change.position.x < 0f || change.position.x >= size.width ||
                    change.position.y < 0f || change.position.y >= size.height) {
                    break
                }
                if (!change.pressed) {
                    change.consume()
                    break
                }
                if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) break
            }
        }
        if (endedEarly != null) return@awaitEachGesture

        onEnable()
        // The visible eye is not part of this pointer's original hit-test chain.
        // If this recognizer is still attached, consume the rest of the gesture.
        do {
            val event = awaitPointerEvent()
            event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}

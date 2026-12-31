package com.valenting.ratinglist.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import com.valenting.ratinglist.R

/** Copy only the requested destination, never the surrounding text or user profile. */
@Composable
internal fun rememberLinkCopier(): (String) -> Boolean {
    val context = LocalContext.current
    val label = stringResource(R.string.action_copy_link)
    val copied = stringResource(R.string.link_copied)
    val failed = stringResource(R.string.link_copy_failed)
    return { value ->
        val success = try {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            if (clipboard == null) false else {
                clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
                true
            }
        } catch (_: RuntimeException) { false }
        Toast.makeText(context, if (success) copied else failed, Toast.LENGTH_SHORT).show()
        success
    }
}

/**
 * Observe a link press before the native clickable sees the events. Do not claim
 * its ordinary tap, or a drag that belongs to a parent scroll/swipe. Only a
 * completed hold claims the gesture, consuming its release in the Initial pass
 * so the native link/button cannot also open. The key cancels stale content.
 */
@Composable
internal fun Modifier.copyLinkOnHold(
    identity: String,
    linkAt: (Offset) -> String?,
    onCopy: (String) -> Boolean,
): Modifier {
    val target by rememberUpdatedState(linkAt)
    val copy by rememberUpdatedState(onCopy)
    return pointerInput(identity) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            if (currentEvent.changes.size != 1) return@awaitEachGesture
            val value = target(down.position) ?: return@awaitEachGesture
            val timeout = viewConfiguration.longPressTimeoutMillis
            val completedByEvent = withTimeoutOrNull(timeout) {
                var reachedDeadline = false
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()
                    if (change == null || change.id != down.id || change.isConsumed ||
                        (change.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                        change.position.x < 0f || change.position.x >= size.width ||
                        change.position.y < 0f || change.position.y >= size.height) break
                    if (change.uptimeMillis - down.uptimeMillis >= timeout) {
                        // A queued event can reach the deadline before the timer callback.
                        // Claim it here, before the native clickable sees a late release.
                        if (target(down.position) == value) {
                            change.consume()
                            reachedDeadline = true
                        }
                        break
                    }
                    if (!change.pressed) break
                    if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) break
                }
                reachedDeadline
            }
            if (completedByEvent == false || target(down.position) != value) return@awaitEachGesture
            copy(value)
            // Exactly one copy per press. If the event that reached the deadline
            // was already the release, do not consume the next fresh gesture.
            while (currentEvent.changes.any { it.pressed }) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            }
        }
    }
}

/** Preserve the ordinary dialog button style and its native click semantics. */
@Composable
internal fun Modifier.copyableDialogLink(value: String): Modifier {
    val copy = rememberLinkCopier()
    val label = stringResource(R.string.action_copy_link)
    return copyLinkOnHold(value, { value }, copy).semantics {
        onLongClick(label) { copy(value) }
    }
}

package com.valenting.ratinglist.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** Layout-only registry of input and focus-transfer control bounds. A tap inside
 * these regions must not trigger the form's generic tap-away dismissal.
 */
class TextInputRegions {
    internal var root: LayoutCoordinates? = null
    private val inputs = mutableMapOf<String, LayoutCoordinates>()

    internal fun put(id: String, coordinates: LayoutCoordinates) { inputs[id] = coordinates }
    internal fun remove(id: String) { inputs.remove(id) }
    internal fun contains(position: Offset): Boolean {
        val coordinates = root?.takeIf { it.isAttached } ?: return true
        val point = coordinates.localToRoot(position)
        return inputs.values.any { it.isAttached && it.boundsInRoot().contains(point) }
    }
}

@Composable
fun Modifier.focusPreservingRegion(regions: TextInputRegions, id: String): Modifier {
    DisposableEffect(regions, id) { onDispose { regions.remove(id) } }
    return onGloballyPositioned { regions.put(id, it) }
}

@Composable
fun Modifier.textInputRegion(regions: TextInputRegions, id: String): Modifier =
    focusPreservingRegion(regions, id)

/** Observes completed taps even if a child handles the click. Does not consume events,
 * intercept scrolling/dragging, or dismiss the keyboard when switching between text inputs
 * or using an explicitly registered focus-transfer control.
 * Use at the root of each form (including dialog forms).
 */
fun Modifier.clearTextFocusOnOutsideTap(
    regions: TextInputRegions, enabled: Boolean = true, onDismiss: (() -> Unit)? = null,
): Modifier = composed {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val active = rememberUpdatedState(enabled)
    val defaultDismiss: () -> Unit = {
        focus.clearFocus()
        keyboard?.hide()
    }
    val dismiss = rememberUpdatedState(onDismiss ?: defaultDismiss)
    onGloballyPositioned { regions.root = it }.pointerInput(regions) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val outside = !regions.contains(down.position)
            var tap = true
            do {
                val event = awaitPointerEvent(PointerEventPass.Final)
                val pointer = event.changes.firstOrNull { it.id == down.id }
                if (pointer == null || event.changes.any { it.id != down.id && it.pressed } ||
                    (pointer.position - down.position).getDistance() > viewConfiguration.touchSlop) tap = false
                if (pointer == null || !pointer.pressed) {
                    if (tap && pointer != null && outside && active.value) dismiss.value()
                    break
                }
            } while (true)
        }
    }
}

/** Android normally consumes Back in the IME before the screen's BackHandler.
 * Observe a visible-to-hidden transition to clear retained text focus as well.
 * Do not clear focus merely because the keyboard has not appeared yet (e.g.
 * initial autofocus, a hardware keyboard or a newly added input).
 */
@Composable
fun ClearFocusOnKeyboardDismiss(enabled: Boolean = true, focusSessionKey: Any? = null) {
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val focus = LocalFocusManager.current
    val active = rememberUpdatedState(enabled)
    // Restart observation when a deliberate focus transfer or dialog temporarily
    // disables it. Do not carry a previous input session's visibility into the new one.
    LaunchedEffect(ime, density, focus, enabled, focusSessionKey) {
        if (!enabled) return@LaunchedEffect
        var wasVisible = false
        snapshotFlow { ime.getBottom(density) > 0 }.collectLatest { visible ->
            val dismissed = wasVisible && !visible
            wasVisible = visible
            if (dismissed) {
                // Some IMEs briefly report zero insets while switching input sessions.
                // A fresh visible event cancels this check; a real Back dismissal
                // stays hidden and clears focus after the short settling period.
                delay(250)
                if (active.value && ime.getBottom(density) == 0) focus.clearFocus()
            }
        }
    }
}

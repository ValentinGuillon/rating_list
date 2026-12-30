package com.valenting.ratinglist.ui.screens.card

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.images.ImageDownloads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** One contextual menu for every displayed stored image. Callers explicitly
 * forward their original click/double-click actions; the viewer owns its own
 * multi-touch gesture recognizer instead. */
@Composable
internal fun ImageDownloadBox(hash: String, draftId: String?, modifier: Modifier = Modifier,
    enabled: Boolean = true, onClick: (() -> Unit)? = null, onDoubleClick: (() -> Unit)? = null,
    customGestures: (@Composable ((Offset?) -> Unit) -> Modifier)? = null,
    content: @Composable BoxScope.() -> Unit) {
    val store = currentImageStore()
    // Bind permission callbacks and in-flight work to the exact image; a live
    // refresh must never retarget an outstanding download to another hash.
    key(store, hash, draftId) {
        val context = LocalContext.current
        val resources = LocalResources.current
        val scope = rememberCoroutineScope()
        var expanded by remember(enabled) { mutableStateOf(false) }
        var menuPosition by remember(enabled) { mutableStateOf<Offset?>(null) }
        var pressPosition by remember(enabled) { mutableStateOf<Offset?>(null) }
        var busy by remember { mutableStateOf(false) }
        val label = stringResource(R.string.action_download_image)
        fun notify(message: Int) = Toast.makeText(context, resources.getString(message), Toast.LENGTH_SHORT).show()
        fun save() {
            if (busy) return
            busy = true
            scope.launch {
                try {
                    ImageDownloads.save(context.applicationContext, store, hash, draftId)
                    notify(R.string.image_downloaded)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { notify(R.string.image_download_failed) }
                finally { busy = false }
            }
        }
        val legacy = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
        val permission = if (legacy && enabled) rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted && enabled) save() else notify(R.string.image_download_permission_denied)
        } else null
        val hold: (Offset?) -> Unit = { position ->
            if (enabled && !busy) {
                menuPosition = position
                expanded = true
            }
        }
        // Observe the touch without consuming anything. combinedClickable still
        // owns ordinary taps, long presses, double taps, semantics and cancellation.
        // Clear the position on release/cancel so a later accessibility action
        // without a pointer uses the center rather than a stale touch coordinate.
        val trackPress = if (enabled && customGestures == null) Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                pressPosition = Offset(down.position.x.coerceIn(0f, size.width.toFloat()),
                    down.position.y.coerceIn(0f, size.height.toFloat()))
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                    } while (event.changes.any { it.pressed })
                } finally { pressPosition = null }
            }
        } else Modifier
        val gestures = when {
            customGestures != null -> customGestures(hold)
            enabled || onClick != null -> trackPress.combinedClickable(interactionSource = null, indication = null,
                onClick = onClick ?: {}, onDoubleClick = onDoubleClick,
                onLongClickLabel = label, onLongClick = if (enabled) ({ hold(pressPosition) }) else null)
            else -> Modifier
        }
        Box(modifier.then(gestures), contentAlignment = Alignment.Center) {
            content()
            if (enabled) {
                // DropdownMenu positions itself relative to its parent layout.
                // A tiny, non-interactive anchor at the held point retains the
                // standard menu's edge avoidance, focus and Back handling.
                val position = menuPosition
                Box(Modifier.align(if (position == null) Alignment.Center else AbsoluteAlignment.TopLeft)
                    .absoluteOffset { position?.let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) } ?: IntOffset.Zero }
                    .size(1.dp).then(if (expanded) Modifier.testTag("downloadMenuAnchor") else Modifier)) {
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        DropdownMenuItem(text = { Text(label) }, modifier = Modifier.testTag("downloadImage"), onClick = {
                            expanded = false
                            if (legacy && ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                                permission?.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            } else save()
                        })
                    }
                }
            }
        }
    }
}

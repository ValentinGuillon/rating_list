package com.valenting.ratinglist.ui.screens.card

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.images.AndroidImageStorage
import com.valenting.ratinglist.data.images.AnimatedImageDecoder
import com.valenting.ratinglist.data.images.ImageBlobStore
import com.valenting.ratinglist.domain.ImageValues
import com.valenting.ratinglist.domain.MultipleEntryDraft
import com.valenting.ratinglist.ui.components.*
import com.valenting.ratinglist.ui.theme.RatingListTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.abs

private val imageDecodePermits = Semaphore(2)
internal val LocalImageStore = compositionLocalOf<ImageBlobStore?> { null }

@Composable
internal fun currentImageStore(): ImageBlobStore {
    val context = LocalContext.current.applicationContext
    return LocalImageStore.current ?: remember(context) { AndroidImageStorage.get(context) }
}

/** Bounded asynchronous decoding. Original files remain untouched. Static
 * thumbnails never create animation decoders; main images opt in explicitly. */
private data class DecodedStoredImage(val bitmap: Bitmap? = null, val animation: Drawable? = null,
    val staticGif: Boolean = false)

@Composable
internal fun StoredImage(hash: String, modifier: Modifier = Modifier, draftId: String? = null,
    maximum: Int = 512, description: String = stringResource(R.string.entry_image),
    animated: Boolean = false, playing: Boolean = true, downloadEnabled: Boolean = true,
    onClick: (() -> Unit)? = null, onDoubleClick: (() -> Unit)? = null) {
    val store = currentImageStore()
    key(store, hash, draftId, maximum, animated) {
        val decoded by produceState<Pair<Boolean, DecodedStoredImage?>>(false to null) {
            val image = withContext(Dispatchers.IO) {
                try {
                    imageDecodePermits.withPermit {
                        store.find(hash, draftId)?.let { file ->
                            val animation = if (animated) {
                                try { AnimatedImageDecoder.decode(file, maximum) }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { null }
                            } else null
                            if (animation != null) DecodedStoredImage(animation = animation)
                            else {
                                val bitmap = AndroidImageStorage.decode(file, maximum)
                                DecodedStoredImage(bitmap = bitmap, staticGif = bitmap != null && AndroidImageStorage.isGif(file))
                            }
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            }
            value = true to image
        }
        val animation = decoded.second?.animation
        val bitmap = decoded.second?.bitmap
        ImageDownloadBox(hash, draftId, modifier, enabled = downloadEnabled && (animation != null || bitmap != null),
            onClick = onClick, onDoubleClick = onDoubleClick) {
            when {
                animation != null -> AnimatedStoredImage(animation, description, playing, Modifier.fillMaxSize())
                bitmap != null -> {
                    Image(bitmap.asImageBitmap(), description, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    if (decoded.second?.staticGif == true) Text("GIF",
                        Modifier.align(Alignment.TopStart).testTag("gifBadge")
                            .background(Color.Black.copy(alpha = 0.72f), MaterialTheme.shapes.small)
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        color = Color.White, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                }
                decoded.first -> Text(stringResource(R.string.image_unavailable), style = MaterialTheme.typography.bodySmall,
                    color = RatingListTokens.colors.muted)
            }
        }
    }
}

@Composable
internal fun ImagePreview(hashes: List<String>, modifier: Modifier = Modifier, draftId: String? = null,
    onClick: (() -> Unit)? = null) {
    if (hashes.isEmpty()) return
    Box(modifier.width(144.dp).height(112.dp), contentAlignment = Alignment.Center) {
        StoredImage(hashes.first(), Modifier.fillMaxSize(), draftId, description = stringResource(R.string.image_position, 1, hashes.size),
            onClick = onClick)
        if (hashes.size > 1) Surface(Modifier.align(Alignment.BottomEnd).testTag("additionalImages"),
            color = Color.Black.copy(alpha = 0.72f), contentColor = Color.White, shape = MaterialTheme.shapes.small) {
            Text("+${hashes.size - 1}", Modifier.padding(horizontal = 6.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** A field panel shows the first image and up to three further thumbnails. The
 * gallery is opened at the actual tapped index, never just index zero. */
@Composable
internal fun ImageDetailPanel(hashes: List<String>, enabled: Boolean, onOpen: (Int) -> Unit, onQuickEdit: (() -> Unit)?,
    playAnimation: Boolean = true) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StoredImage(hashes.first(), Modifier.weight(1f).height(224.dp)
            .testTag("detailImage-0"), maximum = 1024,
            description = stringResource(R.string.image_position, 1, hashes.size), animated = true, playing = playAnimation,
            downloadEnabled = enabled, onClick = if (enabled) ({ onOpen(0) }) else null,
            onDoubleClick = onQuickEdit?.takeIf { enabled })
        if (hashes.size > 1) Column(verticalArrangement = Arrangement.spacedBy(5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            for (index in 1 until minOf(hashes.size, 4)) StoredImage(hashes[index], Modifier.size(52.dp)
                .testTag("detailImage-$index"), description = stringResource(R.string.image_position, index + 1, hashes.size),
                downloadEnabled = enabled, onClick = if (enabled) ({ onOpen(index) }) else null,
                onDoubleClick = onQuickEdit?.takeIf { enabled })
            if (hashes.size > 4) TextButton(onClick = { onOpen(4) }, enabled = enabled, modifier = Modifier.width(56.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = RatingListTokens.colors.text)) {
                Text("…", style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

/** The editor has the same staged order/delete semantics as the other multi-entry
 * fields, but controls are vertical to preserve useful thumbnail width. */
@Composable
internal fun ImageFieldEditor(fieldId: String, fieldName: String, hashes: List<String>, draftId: String,
    enabled: Boolean, onBusy: (Boolean) -> Unit, onChange: (List<String>) -> Unit, onReorderScroll: (Int) -> Unit = {}) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val store = currentImageStore()
    val scope = rememberCoroutineScope()
    val imageListState = rememberLazyListState()
    fun move(index: Int, direction: Int) {
        val layout = imageListState.layoutInfo
        val row = layout.visibleItemsInfo.firstOrNull { it.key == hashes[index] }
        val plan = if (row != null && row.size > 0 && layout.viewportSize.height > 0)
            planUniformEntryMove(hashes.size, row.size, layout.mainAxisItemSpacing, layout.viewportSize.height,
                imageListState.firstVisibleItemIndex, imageListState.firstVisibleItemScrollOffset, direction)
        else null
        onChange(MultipleEntryDraft.move(hashes, index, direction))
        if (plan != null) {
            imageListState.requestScrollToItem(plan.firstIndex, plan.firstOffset)
            onReorderScroll(plan.remainingMovement)
        }
    }
    val currentHashes by rememberUpdatedState(hashes)
    val currentChange by rememberUpdatedState(onChange)
    val currentBusy by rememberUpdatedState(onBusy)
    var viewing by rememberSaveable { mutableStateOf<Int?>(null) }
    var removing by rememberSaveable { mutableStateOf<Int?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        picking = false
        if (uris.isNotEmpty()) {
            currentBusy(true)
            scope.launch {
                try {
                    val selected = withContext(Dispatchers.IO) {
                        uris.mapNotNull { uri ->
                            try { requireNotNull(context.contentResolver.openInputStream(uri)).use { store.stage(draftId, it) } }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { null }
                        }
                    }
                    val addition = ImageValues.append(currentHashes, selected)
                    currentChange(addition.hashes)
                    if (addition.duplicates > 0) Toast.makeText(context,
                        resources.getString(R.string.image_duplicates, addition.added, addition.duplicates), Toast.LENGTH_LONG).show()
                    if (selected.size != uris.size) Toast.makeText(context,
                        resources.getString(R.string.image_selection_failed, uris.size - selected.size), Toast.LENGTH_LONG).show()
                } finally { currentBusy(false) }
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (hashes.isNotEmpty()) RatingListLazyColumn(Modifier.fillMaxWidth().heightIn(max = 540.dp).testTag("imageEntries-$fieldId"),
            state = imageListState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(hashes, key = { _, hash -> hash }) { index, hash ->
                Row(Modifier.fillMaxWidth().testTag("imageEntry-$fieldId-$index"),
                    horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    RatingListCard(Modifier.weight(1f).height(156.dp), onClick = if (enabled) ({ viewing = index }) else null) {
                        StoredImage(hash, Modifier.fillMaxSize().testTag("editorImage-$fieldId-$index"), draftId,
                            description = stringResource(R.string.image_position, index + 1, hashes.size),
                            downloadEnabled = enabled, onClick = if (enabled) ({ viewing = index }) else null)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ImageAction(R.drawable.ic_sort_up, R.string.entry_move_up, "imageUp-$fieldId-$index", enabled && index > 0) {
                            move(index, -1)
                        }
                        ImageAction(R.drawable.ic_sort_down, R.string.entry_move_down, "imageDown-$fieldId-$index", enabled && index < hashes.lastIndex) {
                            move(index, 1)
                        }
                        ImageAction(R.drawable.ic_close, R.string.entry_remove, "imageRemove-$fieldId-$index", enabled) { removing = index }
                    }
                }
            }
        }
        RatingListButton(stringResource(R.string.action_add_image), {
            picking = true
            try { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            catch (_: Exception) { picking = false; Toast.makeText(context, resources.getString(R.string.image_picker_failed), Toast.LENGTH_LONG).show() }
        }, Modifier.fillMaxWidth().testTag("addImage-$fieldId"), enabled = enabled && !picking)
    }
    removing?.takeIf { it in hashes.indices }?.let { index ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text(stringResource(R.string.image_remove_title)) },
            text = { StoredImage(hashes[index], Modifier.fillMaxWidth().height(160.dp).testTag("removeImagePreview"), draftId) },
            confirmButton = { RatingListDialogButton({ removing = null; onChange(MultipleEntryDraft.remove(hashes, index)) },
                Modifier.testTag("confirmRemoveImage")) { Text(stringResource(R.string.action_confirm)) } },
            dismissButton = { RatingListDialogButton({ removing = null }) { Text(stringResource(R.string.action_cancel)) } })
    }
    viewing?.takeIf { it in hashes.indices }?.let { index ->
        ImageGallery(fieldName, hashes, index, draftId) { viewing = null }
    }
}

@Composable
private fun ImageAction(@DrawableRes icon: Int, @StringRes label: Int, tag: String, enabled: Boolean, action: () -> Unit) {
    RatingListSquareButton(action, Modifier.testTag(tag), enabled) { Icon(painterResource(icon), stringResource(label)) }
}

/** Full-screen viewer: one main image, ordered thumbnails underneath. A
 * single-finger swipe changes image at fit scale; pinch/pan never swipes cards. */
@Composable
internal fun ImageGallery(title: String, hashes: List<String>, initialIndex: Int, draftId: String? = null, onClose: () -> Unit) {
    var index by rememberSaveable(hashes, initialIndex) { mutableIntStateOf(initialIndex) }
    val selected = index.coerceIn(hashes.indices)
    var zoom by remember(selected) { mutableFloatStateOf(1f) }
    var pan by remember(selected) { mutableStateOf(Offset.Zero) }
    val boundary = remember(selected) { SwipeBoundaryFeedback() }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = RatingListTokens.colors.background, contentColor = RatingListTokens.colors.text) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .testTag("imageGalleryContent")) {
                ScreenTopBar(title, onClose)
                val zoomDescription = stringResource(R.string.image_gallery_zoom, (zoom * 100).toInt())
                val downloadLabel = stringResource(R.string.action_download_image)
                ImageDownloadBox(hashes[selected], draftId,
                    Modifier.weight(1f).fillMaxWidth().padding(vertical = 12.dp).clipToBounds().testTag("imageGalleryMain")
                        .semantics { stateDescription = zoomDescription },
                    customGestures = { hold ->
                        val currentHold by rememberUpdatedState(hold)
                        Modifier.semantics { onLongClick(label = downloadLabel) { currentHold(null); true } }
                    .pointerInput(hashes[selected], selected, hashes.size) {
                        val swipeDistance = 48.dp.toPx()
                        val taps = GalleryDoubleTap(viewConfiguration.doubleTapMinTimeMillis,
                            viewConfiguration.doubleTapTimeoutMillis, viewConfiguration.longPressTimeoutMillis,
                            swipeDistance)
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var displacement = Offset.Zero
                            var transformed = false
                            var tapEligible = true
                            var upTime = down.uptimeMillis
                            var held = false
                            do {
                                val event = if (tapEligible) {
                                    val remaining = viewConfiguration.longPressTimeoutMillis - (upTime - down.uptimeMillis)
                                    if (remaining > 0) withTimeoutOrNull(remaining) { awaitPointerEvent() } else null
                                } else awaitPointerEvent()
                                if (event == null) {
                                    taps.cancel()
                                    held = true
                                    currentHold(down.position)
                                    // A held gesture must never turn into a tap, pan or swipe.
                                    do {
                                        val release = awaitPointerEvent()
                                        release.changes.forEach { it.consume() }
                                    } while (release.changes.any { it.pressed })
                                    break
                                }
                                val primary = event.changes.firstOrNull { it.id == down.id }
                                if (event.changes.size != 1 || primary == null || primary.isConsumed ||
                                    (primary.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                    tapEligible = false
                                }
                                if (primary != null) upTime = primary.uptimeMillis
                                if (event.changes.count { it.pressed } > 1 || zoom > 1f || transformed) {
                                    transformed = true
                                    val nextZoom = (zoom * event.calculateZoom()).coerceIn(1f, 6f)
                                    val nextPan = pan + event.calculatePan()
                                    zoom = nextZoom
                                    val maxX = size.width * (zoom - 1f) / 2f
                                    val maxY = size.height * (zoom - 1f) / 2f
                                    pan = Offset(nextPan.x.coerceIn(-maxX, maxX), nextPan.y.coerceIn(-maxY, maxY))
                                    event.changes.forEach { it.consume() }
                                } else {
                                    val change = event.changes.first()
                                    displacement += change.position - change.previousPosition
                                    if (abs(displacement.x) > viewConfiguration.touchSlop) change.consume()
                                }
                            } while (event.changes.any { it.pressed })
                            if (held) return@awaitEachGesture
                            if (tapEligible && upTime - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) {
                                taps.cancel()
                                currentHold(down.position)
                                return@awaitEachGesture
                            }
                            if (tapEligible && taps.tap(down.uptimeMillis, upTime, down.position.x, down.position.y)) {
                                if (zoom > 1f) {
                                    zoom = 1f
                                    pan = Offset.Zero
                                } else {
                                    zoom = 2f
                                    // Keep the tapped point stable while magnifying, within
                                    // the same translation bounds as the pinch gesture.
                                    val maxX = size.width / 2f
                                    val maxY = size.height / 2f
                                    pan = Offset((maxX - down.position.x).coerceIn(-maxX, maxX),
                                        (maxY - down.position.y).coerceIn(-maxY, maxY))
                                }
                                boundary.clear()
                            } else if (!tapEligible) {
                                taps.cancel()
                            }
                            if (!transformed && abs(displacement.x) >= swipeDistance && abs(displacement.x) >= abs(displacement.y) * 0.75f) {
                                val forward = displacement.x < 0
                                val next = selected + if (forward) 1 else -1
                                if (next in hashes.indices) { boundary.clear(); index = next }
                                else boundary.show(forward)
                            }
                        }
                    } }) {
                    StoredImage(hashes[selected], Modifier.fillMaxSize().graphicsLayer {
                        scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y
                    }, draftId, maximum = 3072, description = stringResource(R.string.image_position, selected + 1, hashes.size),
                        animated = true, downloadEnabled = false)
                    SwipeBoundaryFade(boundary)
                }
                Text(stringResource(R.string.image_position, selected + 1, hashes.size), Modifier.align(Alignment.CenterHorizontally),
                    style = MaterialTheme.typography.bodySmall)
                if (hashes.size > 1) BoxWithConstraints(Modifier.fillMaxWidth().padding(10.dp)) {
                    val thumbnailSize = 76.dp
                    val spacing = 8.dp
                    val viewportWidth = constraints.maxWidth
                    val position = with(LocalDensity.current) {
                        galleryThumbnailPosition(selected, hashes.size, thumbnailSize.roundToPx(), spacing.roundToPx(), viewportWidth)
                    }
                    val thumbnails = rememberLazyListState(position.firstIndex, position.firstOffset)
                    // Follow actual selection changes, not manual strip scrolling or
                    // zoom/pan updates. Start at the correct position on first open.
                    LaunchedEffect(selected, viewportWidth, position) {
                        if (thumbnails.firstVisibleItemIndex != position.firstIndex ||
                            thumbnails.firstVisibleItemScrollOffset != position.firstOffset) {
                            thumbnails.animateScrollToItem(position.firstIndex, position.firstOffset)
                        }
                    }
                    LazyRow(Modifier.fillMaxWidth().testTag("imageGalleryThumbnails"), state = thumbnails,
                        horizontalArrangement = Arrangement.spacedBy(spacing)) {
                        itemsIndexed(hashes, key = { _, hash -> hash }) { i, hash ->
                            // Bare image thumbnails, not padded/card-shaped buttons. Keep a
                            // small selection marker and accessible selection semantics.
                            val isSelected = i == selected
                            ImageDownloadBox(hash, draftId, Modifier.width(thumbnailSize).testTag("galleryImage-$i")
                                .semantics { this.selected = isSelected }, onClick = { index = i }) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    StoredImage(hash, Modifier.size(thumbnailSize), draftId, maximum = 256,
                                        description = stringResource(R.string.image_position, i + 1, hashes.size), downloadEnabled = false)
                                    Spacer(Modifier.height(3.dp))
                                    Box(Modifier.fillMaxWidth().height(2.dp).background(
                                        if (isSelected) RatingListTokens.colors.highlightBorder else Color.Transparent))
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.navigationBarsPadding())
            }
        }
    }
}

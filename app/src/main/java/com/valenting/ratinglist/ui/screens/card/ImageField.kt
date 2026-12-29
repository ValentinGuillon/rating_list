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
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
    animated: Boolean = false, playing: Boolean = true) {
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
        Box(modifier, contentAlignment = Alignment.Center) {
            val animation = decoded.second?.animation
            val bitmap = decoded.second?.bitmap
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
internal fun ImagePreview(hashes: List<String>, modifier: Modifier = Modifier, draftId: String? = null) {
    if (hashes.isEmpty()) return
    Box(modifier.width(144.dp).height(112.dp), contentAlignment = Alignment.Center) {
        StoredImage(hashes.first(), Modifier.fillMaxSize(), draftId, description = stringResource(R.string.image_position, 1, hashes.size))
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
    fun Modifier.open(index: Int): Modifier = combinedClickable(enabled = enabled, interactionSource = null, indication = null,
        onClick = { onOpen(index) }, onDoubleClick = onQuickEdit, onLongClick = {})
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StoredImage(hashes.first(), Modifier.weight(1f).height(224.dp)
            .open(0).testTag("detailImage-0"), maximum = 1024,
            description = stringResource(R.string.image_position, 1, hashes.size), animated = true, playing = playAnimation)
        if (hashes.size > 1) Column(verticalArrangement = Arrangement.spacedBy(5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            for (index in 1 until minOf(hashes.size, 4)) StoredImage(hashes[index], Modifier.size(52.dp).open(index)
                .testTag("detailImage-$index"), description = stringResource(R.string.image_position, index + 1, hashes.size))
            if (hashes.size > 4) TextButton(onClick = { onOpen(4) }, enabled = enabled, modifier = Modifier.width(56.dp)) {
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
                        StoredImage(hash, Modifier.fillMaxSize(), draftId, description = stringResource(R.string.image_position, index + 1, hashes.size))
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
                Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 12.dp).clipToBounds().testTag("imageGalleryMain")
                    .pointerInput(selected, hashes.size) {
                        val swipeDistance = 48.dp.toPx()
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var displacement = Offset.Zero
                            var transformed = false
                            do {
                                val event = awaitPointerEvent()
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
                            if (!transformed && abs(displacement.x) >= swipeDistance && abs(displacement.x) >= abs(displacement.y) * 0.75f) {
                                val forward = displacement.x < 0
                                val next = selected + if (forward) 1 else -1
                                if (next in hashes.indices) { boundary.clear(); index = next }
                                else boundary.show(forward)
                            }
                        }
                    }, contentAlignment = Alignment.Center) {
                    StoredImage(hashes[selected], Modifier.fillMaxSize().graphicsLayer {
                        scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y
                    }, draftId, maximum = 3072, description = stringResource(R.string.image_position, selected + 1, hashes.size),
                        animated = true)
                    SwipeBoundaryFade(boundary)
                }
                Text(stringResource(R.string.image_position, selected + 1, hashes.size), Modifier.align(Alignment.CenterHorizontally),
                    style = MaterialTheme.typography.bodySmall)
                if (hashes.size > 1) LazyRow(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(hashes, key = { _, hash -> hash }) { i, hash ->
                        RatingListCard(Modifier.size(76.dp).testTag("galleryImage-$i"), onClick = { index = i }, highlighted = i == selected) {
                            StoredImage(hash, Modifier.fillMaxSize(), draftId, maximum = 256,
                                description = stringResource(R.string.image_position, i + 1, hashes.size))
                        }
                    }
                }
                Spacer(Modifier.navigationBarsPadding())
            }
        }
    }
}

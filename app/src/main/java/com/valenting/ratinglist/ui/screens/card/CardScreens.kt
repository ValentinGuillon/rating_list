package com.valenting.ratinglist.ui.screens.card

import android.content.res.Resources
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.selectable
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import com.valenting.ratinglist.ui.components.RatingListLazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.sync.SyncDraftChanged
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.domain.*
import com.valenting.ratinglist.ui.components.*
import com.valenting.ratinglist.ui.theme.RatingListTokens
import com.valenting.ratinglist.ui.localization.LocalUse24HourClock
import com.valenting.ratinglist.ui.screens.template.labelResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Year
import java.time.Month
import java.time.LocalDateTime
import java.time.format.TextStyle

private val CheckedFieldsSaver = listSaver<List<String>, String>(save = { it }, restore = { it.toList() })

private val CardDraftSaver = listSaver<Map<String, String>, String>(
    save = { map -> map.entries.flatMap { listOf(it.key, it.value) } },
    restore = { entries -> entries.chunked(2).associate { it[0] to it[1] } },
)

/** Choice IDs are resolved through the current ordered options; other values use their typed display format. */
@Composable
fun cardValueDisplay(field: FieldEntity, raw: String, options: List<ChoiceOptionEntity>, multiline: Boolean = false): String {
    val resources = LocalResources.current
    val locale = resources.configuration.locales[0]
    return formatCardValue(field, raw, options, resources, locale, multiline, LocalUse24HourClock.current,
        stringResource(R.string.date_component_day), stringResource(R.string.period_present))
}

internal fun formatCardValue(field: FieldEntity, raw: String, options: List<ChoiceOptionEntity>,
    resources: Resources, locale: java.util.Locale, multiline: Boolean = false, use24HourClock: Boolean = true, dayLabel: String = "Day",
    presentLabel: String = "Present"): String {
    if (raw.isBlank()) return ""
    return when (FieldType.valueOf(field.type)) {
        FieldType.CHOICE -> options.firstOrNull { it.id == raw && it.fieldId == field.id }?.label.orEmpty()
        FieldType.TAGS -> TagValues.decode(raw).joinToString(if (multiline) "\n" else ", ")
        FieldType.IMAGES -> resources.getString(R.string.image_value_count, ImageValues.decode(raw).size)
        FieldType.NUMBER -> MultipleEntryDraft.filledRows(FieldType.NUMBER, raw).joinToString(if (multiline) "\n" else "; ")
        FieldType.MONTH_YEAR -> (CardValueDraft.parse(FieldType.MONTH_YEAR, raw) as FieldValue.MonthYear).let {
            "${monthLabel(it.month, locale)} ${it.year}"
        }
        FieldType.YEARS -> CollectionRules.decodeYears(raw).joinToString(if (multiline) "\n" else ", ")
        FieldType.DATE, FieldType.DATES -> MultipleEntryDraft.filledRows(FieldType.DATE, raw).map { DateDisplay.format(PartialDate.decode(it), locale, use24HourClock, dayLabel) }.joinToString(if (multiline) "\n" else "; ")
        FieldType.PERIOD, FieldType.PERIODS -> MultipleEntryDraft.filledRows(FieldType.PERIOD, raw).map { periodLabel(PartialPeriod.decode(it), locale, use24HourClock, dayLabel, presentLabel) }.joinToString(if (multiline) "\n" else "; ")
        FieldType.DURATION -> MultipleEntryDraft.filledRows(FieldType.DURATION, raw).map { standaloneDurationLabel(StandaloneDuration.decode(it), resources) }.joinToString(if (multiline) "\n" else "; ")
        FieldType.YEAR_PERIOD -> raw.replace(":", "–")
        else -> raw
    }
}

@Composable
private fun monthLabel(month: Int): String = monthLabel(month, LocalResources.current.configuration.locales[0])

private fun monthLabel(month: Int, locale: java.util.Locale): String =
    Month.of(month).getDisplayName(TextStyle.FULL, locale).replaceFirstChar { it.titlecase(locale) }

private data class DetailPage(val snapshot: CollectionSnapshot, val card: CardEntity, val reminderFields: Set<String>?)

@Composable
fun CardViewScreen(snapshot: CollectionSnapshot, card: CardEntity, onBack: () -> Unit,
    onEdit: () -> Unit, onDelete: suspend () -> Unit, onDeleted: () -> Unit,
    clock: () -> LocalDateTime = { LocalDateTime.now() }, onSwipe: ((Boolean) -> Unit)? = null,
    onQuickEdit: ((String) -> Unit)? = null, navigationForward: Boolean = true,
    canSwipeBackward: Boolean = true, canSwipeForward: Boolean = true,
    reminderFieldsByCard: Map<String, Set<String>>? = null, activeReminderActivations: Set<String> = emptySet(),
    onSaveReminder: (suspend (String, PartialDate, DateEntryMetadata, DateReminder?) -> Unit)? = null,
    confirmationStamp: String? = null, protectDraft: (() -> AutoCloseable)? = null) {
    val fields = remember(snapshot) { snapshot.activeFields() }
    val values = remember(snapshot, card.id) { snapshot.cardDraft(card.id) }
    val colors = RatingListTokens.colors
    val scope = rememberCoroutineScope()
    var confirmDelete by rememberSaveable(card.id) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var reminderFieldId by rememberSaveable(card.id) { mutableStateOf<String?>(null) }
    var reminderEntryId by rememberSaveable(card.id) { mutableStateOf<String?>(null) }
    var openedStamp by rememberSaveable(card.id) { mutableStateOf<String?>(null) }
    var staleError by remember { mutableStateOf(false) }
    val staleConfirmation = (confirmDelete || reminderFieldId != null) && openedStamp != confirmationStamp
    DisposableEffect(reminderFieldId != null && !staleConfirmation) {
        val lease = if (reminderFieldId != null && !staleConfirmation) protectDraft?.invoke() else null
        onDispose { lease?.close() }
    }
    fun closeReminder() { reminderFieldId = null; reminderEntryId = null }
    val transition = updateTransition(DetailPage(snapshot, card, reminderFieldsByCard?.let { it[card.id].orEmpty() }), label = "cardDetailPage")
    // Same-card refreshes (including quick edits) reuse the page and its scroll state.
    val switching = transition.currentState.card.id != card.id || transition.isRunning
    val swipe = rememberUpdatedState(onSwipe)
    val swipeAvailable = rememberUpdatedState(canSwipeBackward to canSwipeForward)
    val quickEdit = rememberUpdatedState(onQuickEdit)
    BackHandler(enabled = busy) { }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        ScreenTopBar(onBack = onBack, backEnabled = !busy, actionWidth = 100.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                RatingListSquareButton(onClick = { openedStamp = confirmationStamp; confirmDelete = true },
                    modifier = Modifier.testTag("deleteCard"), enabled = !busy) {
                    Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.action_delete_card))
                }
                RatingListSquareButton(onClick = onEdit,
                    modifier = Modifier.testTag("editCard"), enabled = !busy) {
                    Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.action_edit_card))
                }
            }
        }
        transition.AnimatedContent(
            modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
            transitionSpec = {
                slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { if (navigationForward) it else -it } togetherWith
                    slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { if (navigationForward) -it else it }
            },
            contentKey = { it.card.id },
        ) { page ->
            val interactive = page.card.id == card.id && !busy && !confirmDelete && !switching
            val boundary = remember(page.card.id) { SwipeBoundaryFeedback() }
            val swipeModifier = if (interactive && onSwipe != null) Modifier.cardDetailSwipe(page.card.id) { forward ->
                val available = if (forward) swipeAvailable.value.second else swipeAvailable.value.first
                if (available) { boundary.clear(); swipe.value?.invoke(forward) }
                else boundary.show(forward)
            } else Modifier
            Box(Modifier.fillMaxSize().testTag("detailPage-${page.card.id}")) {
                CardDetailFields(page.snapshot, page.card.id, clock, swipeModifier,
                    onQuickEdit = if (interactive && onQuickEdit != null) { field -> quickEdit.value?.invoke(field) } else null,
                    galleryEnabled = interactive, reminderFields = page.reminderFields, activeReminderActivations = activeReminderActivations,
                    onReminder = if (interactive && onSaveReminder != null) { field, occurrence ->
                        openedStamp = confirmationStamp; reminderFieldId = field; reminderEntryId = occurrence
                    } else null)
                SwipeBoundaryFade(boundary)
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
    if (confirmDelete && !staleConfirmation) AlertDialog(onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.action_delete_permanently)) },
        text = {
            val primary = fields.single { it.isPrimary }
            val label = cardValueDisplay(primary, values[primary.id].orEmpty(), snapshot.choiceOptions).ifBlank { "-" }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.delete_card_message, label))
                if (primary.type == FieldType.IMAGES.name) ImagePreview(ImageValues.decode(values[primary.id].orEmpty()))
            }
        },
        confirmButton = { RatingListDialogButton(onClick = {
            confirmDelete = false; busy = true
            scope.launch {
                try { onDelete(); onDeleted() }
                catch (e: CancellationException) { throw e }
                catch (_: BrowseActionChanged) { staleError = true }
                catch (_: Exception) { error = true }
                finally { busy = false }
            }
        }) { Text(stringResource(R.string.action_delete_permanently), color = colors.duplicate) } },
        dismissButton = { RatingListDialogButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) } })
    val selectedField = fields.firstOrNull { it.id == reminderFieldId }
    val selectedRow = snapshot.values.firstOrNull { it.cardId == card.id && it.fieldId == reminderFieldId }
    val selectedEntries = selectedRow?.dateEntryMetadata?.let(DateEntryMetadataCodec::decode).orEmpty()
    val selectedIndex = selectedEntries.indexOfFirst { it.id == reminderEntryId }
    val selectedDate = if (selectedIndex >= 0) PartialDate.decodeList(selectedRow?.textValue.orEmpty()).getOrNull(selectedIndex) else null
    if (selectedField != null && selectedDate != null && onSaveReminder != null && !staleConfirmation) {
        val entry = selectedEntries[selectedIndex]
        key(card.id, selectedField.id, entry.id, selectedDate, entry.reminder) {
            ReminderEditor(selectedDate, entry.reminder, onClose = { closeReminder() }, onConfirm = { next ->
                if (!busy) {
                    closeReminder()
                    busy = true
                    scope.launch {
                        try { onSaveReminder(selectedField.id, selectedDate, entry, next) }
                        catch (e: CancellationException) { throw e }
                        catch (_: BrowseActionChanged) { staleError = true }
                        catch (_: Exception) { error = true }
                        finally { busy = false }
                    }
                }
            })
        }
    }
    if (busy) CardSavingDialog()
    if (error) CardSaveError { error = false }
    if (staleError || staleConfirmation || (reminderFieldId != null && selectedDate == null)) StaleBrowseActionDialog {
        confirmDelete = false; closeReminder(); staleError = false
    }
}


@Composable
private fun CardDetailFields(snapshot: CollectionSnapshot, cardId: String, clock: () -> LocalDateTime,
    swipeModifier: Modifier, onQuickEdit: ((String) -> Unit)?, galleryEnabled: Boolean,
    reminderFields: Set<String>?, activeReminderActivations: Set<String>, onReminder: ((String, String) -> Unit)?) {
    val fields = remember(snapshot) { snapshot.activeFields() }
    val values = remember(snapshot, cardId) { snapshot.cardDraft(cardId) }
    val viewClock = remember(snapshot, cardId) { clock() }
    val sortTarget = snapshot.sortTargetId()
    // Initial position only: same-card edits and recomposition retain the user's scroll.
    // Normal collection browsing keeps its existing top-of-card behavior.
    val firstReminder = fields.indexOfFirst { reminderFields?.contains(it.id) == true }.coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = firstReminder)
    var galleryField by rememberSaveable(cardId) { mutableStateOf<String?>(null) }
    var galleryIndex by rememberSaveable(cardId) { mutableIntStateOf(0) }
    var galleryStamp by rememberSaveable(cardId) { mutableStateOf<String?>(null) }
    val colors = RatingListTokens.colors
    RatingListLazyColumn(Modifier.fillMaxSize().then(swipeModifier).testTag("cardViewFields"),
        state = listState, contentPadding = PaddingValues(vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
        items(fields, key = { it.id }) { field ->
            val display = cardValueDisplay(field, values[field.id].orEmpty(), snapshot.choiceOptions, multiline = true)
            val quickEdit = rememberUpdatedState(onQuickEdit)
            val quickLabel = stringResource(R.string.action_quick_edit_field)
            val imageHashes = if (field.type == FieldType.IMAGES.name) ImageValues.decode(values[field.id].orEmpty()) else emptyList()
            val hasDateRows = field.type in listOf(FieldType.DATE.name, FieldType.DATES.name) && display.isNotBlank()
            val quickTap = if (onQuickEdit != null) Modifier.pointerInput(field.id) {
                // A hold is deliberately a no-op, not the first tap of a double-tap.
                detectTapGestures(onLongPress = {}, onDoubleTap = { quickEdit.value?.invoke(field.id) })
            } else Modifier
            val quickModifier = (if (imageHashes.isEmpty() && !hasDateRows) quickTap else Modifier).then(if (onQuickEdit != null) Modifier.semantics {
                customActions = listOf(CustomAccessibilityAction(quickLabel) { quickEdit.value?.invoke(field.id); true })
            } else Modifier)
            Column(Modifier.fillMaxWidth().then(quickModifier).testTag("cardViewField-${field.id}"),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(field.name, style = MaterialTheme.typography.bodyMedium, color = colors.text,
                    textAlign = TextAlign.Center, modifier = Modifier.then(if (imageHashes.isNotEmpty() || hasDateRows) quickTap else Modifier).testTag("cardViewLabel-${field.id}"))
                val highlighted = reminderFields?.contains(field.id) ?: (field.id == sortTarget)
                val highlightLabel = stringResource(if (reminderFields == null) R.string.current_sort_field else R.string.reminder_highlighted_field)
                RatingListCard(Modifier.fillMaxWidth().testTag("cardViewValue-${field.id}")
                    .then(if (highlighted) Modifier.semantics { stateDescription = highlightLabel } else Modifier),
                    detail = true, highlighted = highlighted) {
                    val type = FieldType.valueOf(field.type)
                    if (imageHashes.isNotEmpty()) {
                        ImageDetailPanel(imageHashes, galleryEnabled, onOpen = { index ->
                            galleryIndex = index; galleryStamp = galleryIdentity(imageHashes); galleryField = field.id
                        },
                            onQuickEdit = onQuickEdit?.let { edit -> { edit(field.id) } },
                            playAnimation = galleryEnabled && galleryField == null)
                    } else if (type in listOf(FieldType.DATE, FieldType.DATES) && display.isNotBlank()) {
                        val dates = PartialDate.decodeList(values[field.id].orEmpty())
                        val entries = snapshot.values.firstOrNull { it.cardId == cardId && it.fieldId == field.id }
                            ?.dateEntryMetadata?.let { DateEntryMetadataCodec.forDates(dates, it) }
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            dates.forEachIndexed { index, date ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    val entry = entries?.get(index)
                                    val status = entry.reminderIndicator(date, activeReminderActivations)
                                    // Keep the date's quick-edit touch region separate from its bell.
                                    Box(Modifier.weight(1f).heightIn(min = 48.dp).then(quickTap), contentAlignment = Alignment.Center) {
                                        Text(cardValueDisplay(field, date.encode(), snapshot.choiceOptions),
                                            Modifier.fillMaxWidth().testTag("dateViewEntry-$cardId-${field.id}-$index"),
                                            style = MaterialTheme.typography.titleLarge, color = colors.text, textAlign = TextAlign.Center)
                                    }
                                    val description = stringResource(status.label)
                                    RatingListSquareButton(onClick = { if (entry != null) onReminder?.invoke(field.id, entry.id) },
                                        modifier = Modifier.testTag("dateReminderIndicator-$cardId-${field.id}-$index")
                                            .semantics { contentDescription = description },
                                        enabled = entry != null && onReminder != null) {
                                        Icon(painterResource(status.icon), contentDescription = null, modifier = Modifier.size(24.dp))
                                    }
                                }
                            }
                        }
                    } else if (type in listOf(FieldType.PERIOD, FieldType.PERIODS) && display.isNotBlank()) {
                        val periods = remember(values[field.id]) { PartialPeriod.decodeList(values[field.id].orEmpty()) }
                        val locale = LocalResources.current.configuration.locales[0]
                        val use24HourClock = LocalUse24HourClock.current
                        val dayLabel = stringResource(R.string.date_component_day)
                        val presentLabel = stringResource(R.string.period_present)
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            periods.forEachIndexed { index, period ->
                                val duration = remember(period, viewClock) { period.durationAt(viewClock) }
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(periodLabel(period, locale, use24HourClock, dayLabel, presentLabel),
                                        Modifier.fillMaxWidth().testTag("periodViewEntry-${field.id}-$index"),
                                        style = MaterialTheme.typography.titleLarge, color = colors.text, textAlign = TextAlign.Center)
                                    Text(durationRangeLabel(duration), Modifier.fillMaxWidth().testTag("periodViewDuration-${field.id}-$index"),
                                        style = MaterialTheme.typography.bodyMedium, color = colors.text, textAlign = TextAlign.Center)
                                }
                            }
                        }
                    } else if (type in listOf(FieldType.TEXT, FieldType.LONG_TEXT) && display.isNotBlank()) {
                        LinkedCardText(display, enabled = galleryEnabled,
                            modifier = Modifier.fillMaxWidth().testTag("cardViewText-${field.id}"))
                    } else Text(display.ifBlank { if (field.isPrimary) "-" else "—" }, modifier = Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.titleLarge, color = colors.text, textAlign = TextAlign.Center)
                }
            }
        }
    }
    val gallery = fields.firstOrNull { it.id == galleryField && it.type == FieldType.IMAGES.name }
    val hashes = remember(gallery, values) { gallery?.let { ImageValues.decode(values[it.id].orEmpty()) }.orEmpty() }
    val identity = remember(hashes) { galleryIdentity(hashes) }
    val galleryCurrent = gallery != null && galleryIndex in hashes.indices && galleryStamp == identity
    LaunchedEffect(galleryField, galleryCurrent) {
        if (galleryField != null && !galleryCurrent) { galleryField = null; galleryStamp = null }
    }
    if (gallery != null && galleryCurrent && galleryEnabled)
        ImageGallery(gallery.name, hashes, galleryIndex) { galleryField = null; galleryStamp = null }
}

private fun galleryIdentity(hashes: List<String>): String = java.security.MessageDigest.getInstance("SHA-256")
    .digest(hashes.joinToString(",").toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

@Composable
fun CardEditorScreen(snapshot: CollectionSnapshot, cardId: String?, onBack: () -> Unit,
    onSave: suspend (Map<String, FieldValue?>) -> String?, onSaved: (String?) -> Unit,
    onDelete: suspend () -> Unit, quickFieldId: String? = null, imageDraftId: String? = null,
    initialFocusReady: Boolean = true) {
    val localDraftId = rememberSaveable { CollectionRules.newId() }
    val imageDraft = imageDraftId ?: localDraftId
    val imageStore = currentImageStore()
    val allFields = remember(snapshot) { snapshot.activeFields() }
    val quickField = allFields.firstOrNull { it.id == quickFieldId }
    val fields = if (quickField == null) allFields else listOf(quickField)
    val primary = allFields.single { it.isPrimary }
    val quick = quickField != null && cardId != null
    val quickChoice = quick && quickField?.type == FieldType.CHOICE.name
    val initial = remember(snapshot, cardId) { snapshot.cardDraft(cardId) }
    var draft by rememberSaveable(stateSaver = CardDraftSaver) { mutableStateOf(initial) }
    val initialMetadata = remember(snapshot, cardId) {
        allFields.filter { it.type == FieldType.DATE.name || it.type == FieldType.DATES.name }.associate { field ->
            val dates = PartialDate.decodeList(initial[field.id].orEmpty())
            val stored = snapshot.values.firstOrNull { it.cardId == cardId && it.fieldId == field.id }?.dateEntryMetadata
            field.id to (stored ?: DateEntryMetadataCodec.encode(dates.mapIndexed { index, _ -> DateEntryMetadata(java.util.UUID.nameUUIDFromBytes("$cardId/${field.id}/$index".toByteArray()).toString()) }))
        }
    }
    var dateMetadata by rememberSaveable(stateSaver = CardDraftSaver) { mutableStateOf(initialMetadata) }
    fun metadata(id: String) = DateEntryMetadataCodec.decode(dateMetadata[id].orEmpty())
    fun changeMetadata(id: String, entries: List<DateEntryMetadata>) {
        dateMetadata = dateMetadata + (id to DateEntryMetadataCodec.encode(entries))
    }
    fun metadataChanged(id: String) = dateMetadata[id] != initialMetadata[id]
    // Raw "" is shared by an absent Number field and a newly opened blank row.
    // Track the latter as UI-only state; neither is persisted as a field value.
    var singleEmptyNumberRows by rememberSaveable(stateSaver = CheckedFieldsSaver) { mutableStateOf<List<String>>(emptyList()) }
    var pendingNumberFocus by remember { mutableStateOf<String?>(null) }
    var focusedId by remember { mutableStateOf<String?>(null) }
    var focusedInputKey by remember { mutableStateOf<String?>(null) }
    var checkedFields by rememberSaveable(stateSaver = CheckedFieldsSaver) { mutableStateOf<List<String>>(emptyList()) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var discardDialog by rememberSaveable { mutableStateOf(false) }
    var saveChangesDialog by rememberSaveable { mutableStateOf(false) }
    var emptyCardDialog by rememberSaveable { mutableStateOf(false) }
    var selectorId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectorMode by rememberSaveable { mutableStateOf("") }
    var pendingMonthYear by rememberSaveable { mutableStateOf<Int?>(null) }
    var pendingEntryIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    // A null result can be a successful card deletion. Track the commit
    // explicitly, and retain its result across Activity recreation.
    var committed by rememberSaveable { mutableStateOf(false) }
    var committedId by rememberSaveable { mutableStateOf<String?>(null) }
    var leavingManually by remember { mutableStateOf(false) }
    fun isLeaving() = leavingManually || committed
    val leaving = isLeaving()
    var error by remember { mutableStateOf(false) }
    var staleDraft by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val editorListState = rememberLazyListState()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val regions = remember { TextInputRegions() }
    val primaryRequester = remember { FocusRequester() }
    val colors = RatingListTokens.colors
    val choices = remember(snapshot) { snapshot.choiceOptions.groupBy { it.fieldId } }
    val primaryType = FieldType.valueOf(primary.type)
    val primaryRaw = draft[primary.id].orEmpty()
    val primaryValue = runCatching { CardValueDraft.parse(primaryType, primaryRaw) }.getOrNull()
    val duplicateCount = remember(snapshot, cardId, primaryValue) { snapshot.newPrimaryDuplicateCount(cardId, primaryValue) }
    val newDuplicate = duplicateCount > 0
    val invalidFields = fields.filterNot { field ->
        CardValueDraft.valid(FieldType.valueOf(field.type), draft[field.id].orEmpty(), choices[field.id].orEmpty().map { it.id }.toSet())
    }.map { it.id }.toSet()
    val archivedValues = remember(snapshot, cardId) {
        val stored = snapshot.values.filter { it.cardId == cardId }.associateBy { it.fieldId }
        snapshot.fields.filter { it.archived }.sortedBy { it.position }.mapNotNull { field ->
            stored[field.id]?.let { field to it.rawValue(FieldType.valueOf(field.type)) }
        }
    }
    val hasVisibleValues = allFields.any { MultipleEntryDraft.hasContent(FieldType.valueOf(it.type), draft[it.id].orEmpty()) }
    val showFeedback = !busy && !leaving && !discardDialog && !saveChangesDialog && !emptyCardDialog
    val visibleInvalid = invalidFields.filter { it in checkedFields && focusedId != it }.toSet()
    val hasInvalid = invalidFields.isNotEmpty()
    val hasUncheckedError = invalidFields.any { it !in visibleInvalid }
    val quickChanged = quick && !hasInvalid && fields.any {
        val type = FieldType.valueOf(it.type)
        metadataChanged(it.id) || CardValueDraft.parse(type, draft[it.id].orEmpty()) != CardValueDraft.parse(type, initial[it.id].orEmpty())
    }
    val confirmEnabled = !busy && !leaving && (if (quick) quickChanged else if (cardId == null) hasVisibleValues && !hasInvalid
        else !hasInvalid || hasUncheckedError)
    val canRequestInitialFocus = initialFocusReady && !busy && !leaving && selectorId == null &&
        !discardDialog && !saveChangesDialog && !emptyCardDialog
    fun onInputFocus(fieldId: String, inputKey: String, focused: Boolean) {
        if (focused) {
            // A manual focus before the transition ends also consumes the one-time
            // initial request; never steal focus from an input the user chose.
            requested = true
            focusedId = fieldId; focusedInputKey = inputKey
        }
        else if (focusedInputKey == inputKey) {
            focusedId = null; focusedInputKey = null
            if (fieldId !in checkedFields) checkedFields = checkedFields + fieldId
        }
    }
    fun dismissInput() { requested = true; focus.clearFocus(); keyboard?.hide() }
    fun change(id: String, value: String) { draft = draft + (id to value) }
    fun numberRows(id: String): List<String> = MultipleEntryDraft.numberEditorRows(
        draft[id].orEmpty(), id in singleEmptyNumberRows)
    fun changeNumberRows(id: String, rows: List<String>) {
        singleEmptyNumberRows = (singleEmptyNumberRows - id).let {
            if (rows.singleOrNull() == "") it + id else it
        }
        change(id, MultipleEntryDraft.join(FieldType.NUMBER, rows))
    }
    fun exit() { runCatching { imageStore.discard(imageDraft) }; leavingManually = true; dismissInput(); onBack() }
    fun cancel() {
        if (busy || isLeaving()) return
        val changed = if (invalidFields.isNotEmpty()) draft != initial || dateMetadata != initialMetadata else {
            fields.any {
                val type = FieldType.valueOf(it.type)
                metadataChanged(it.id) || CardValueDraft.parse(type, draft[it.id].orEmpty()) != CardValueDraft.parse(type, initial[it.id].orEmpty())
            }
        }
        if (changed) { discardDialog = true; dismissInput() } else exit()
    }
    fun confirm(confirmed: Boolean = false) {
        if (busy || isLeaving()) return
        if (invalidFields.isNotEmpty()) {
            checkedFields = fields.map { it.id }; dismissInput(); return
        }
        val changes = fields.mapNotNull { field ->
            val type = FieldType.valueOf(field.type)
            val value = CardValueDraft.parse(type, draft[field.id].orEmpty())
            val before = CardValueDraft.parse(type, initial[field.id].orEmpty())
            val payload = if (value is FieldValue.Dates) value.copy(entryMetadata = metadata(field.id)) else value
            if (cardId == null) { if (payload == null) null else field.id to payload }
            else if (value == before && !metadataChanged(field.id)) null else field.id to payload
        }.toMap()
        if (!hasVisibleValues) {
            if (cardId == null) return
            if (!confirmed) { emptyCardDialog = true; dismissInput(); return }
            // Keeping an archive-only card is allowed, but a truly empty card must be deleted.
            if (archivedValues.isEmpty()) return
        }
        if (cardId != null && changes.isEmpty()) { exit(); return }
        if (!confirmed && ((cardId != null && !quick) || newDuplicate)) {
            saveChangesDialog = true; dismissInput(); return
        }
        busy = true; dismissInput()
        error = false
        scope.launch(Dispatchers.Main.immediate) {
            try {
                committedId = onSave(changes)
                committed = true
                runCatching { imageStore.discard(imageDraft) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { Log.e(EDITOR_LOG_TAG, "Card database save failed", e); staleDraft = e is SyncDraftChanged; error = true }
            finally { busy = false }
        }
    }
    fun deleteEmptiedCard() {
        if (busy || isLeaving() || cardId == null) return
        emptyCardDialog = false
        busy = true; dismissInput()
        error = false
        scope.launch(Dispatchers.Main.immediate) {
            try {
                onDelete()
                committedId = null
                committed = true
                runCatching { imageStore.discard(imageDraft) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { Log.e(EDITOR_LOG_TAG, "Card database deletion failed", e); staleDraft = e is SyncDraftChanged; error = true }
            finally { busy = false }
        }
    }
    fun select(id: String, mode: String) {
        dismissInput(); pendingMonthYear = null
        pendingEntryIndex = if (mode.startsWith("periodEntry:") || mode.startsWith("dateEntry:") || mode.startsWith("durationEntry:"))
            mode.substringAfter(':').substringBefore(':').toIntOrNull() else null
        selectorMode = mode
        selectorId = id
    }
    ClearFocusOnKeyboardDismiss(enabled = !busy && !leaving && selectorId == null && !discardDialog && !saveChangesDialog && !emptyCardDialog, focusSessionKey = focusedInputKey)
    BackHandler(enabled = !discardDialog && !saveChangesDialog && !emptyCardDialog) {
        if (!busy && !leaving) {
            if (ime.getBottom(density) > 0) dismissInput() else cancel()
        }
    }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .imePadding().clearTextFocusOnOutsideTap(regions, !busy && !leaving && selectorId == null && !saveChangesDialog && !emptyCardDialog,
            onDismiss = ::dismissInput)) {
        ScreenTopBar(title = if (quick) quickField?.name.orEmpty() else "", onBack = ::cancel, backEnabled = !busy && !leaving)
        if (quickChoice && quickField != null) {
            val entries = listOf("" to "-") + choices[quickField.id].orEmpty().sortedBy { it.position }.map { it.id to it.label }
            RatingListLazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("quickChoiceOptions"),
                contentPadding = PaddingValues(22.dp, 16.dp)) {
                items(entries, key = { it.first }) { entry ->
                    ChoiceRow(entry.second, draft[quickField.id].orEmpty() == entry.first, !busy && !leaving,
                        Modifier.testTag("valueChoice-${entry.first}")) { change(quickField.id, entry.first) }
                }
                if (showFeedback && quickField.isPrimary && newDuplicate) item {
                    Text(stringResource(R.string.card_name_duplicate), color = colors.duplicateWarning,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        } else RatingListLazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("cardEditorFields"),
            state = editorListState, contentPadding = PaddingValues(22.dp, 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)) {
            items(fields, key = { it.id }) { field ->
                val type = FieldType.valueOf(field.type)
                val raw = draft[field.id].orEmpty()
                val fieldError = showFeedback && field.id in visibleInvalid
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(field.name, style = MaterialTheme.typography.titleMedium, color = colors.text)
                    when (type) {
                        FieldType.TEXT, FieldType.LONG_TEXT -> {
                            val inputModifier = Modifier.fillMaxWidth()
                                .then(if (field.isPrimary || quick) Modifier.focusRequester(primaryRequester) else Modifier)
                                .onFocusChanged { state -> onInputFocus(field.id, field.id, state.isFocused) }
                                .textInputRegion(regions, field.id).testTag("cardInput-${field.id}")
                            val inputColors = OutlinedTextFieldDefaults.colors(focusedContainerColor = colors.input,
                                unfocusedContainerColor = colors.input, errorContainerColor = colors.input,
                                focusedBorderColor = if (showFeedback && field.isPrimary && newDuplicate) colors.duplicateWarning else colors.border,
                                unfocusedBorderColor = if (showFeedback && field.isPrimary && newDuplicate) colors.duplicateWarning else colors.border,
                                errorBorderColor = colors.duplicate,
                                cursorColor = colors.text, errorCursorColor = colors.duplicate)
                            val placeholder: @Composable () -> Unit = {
                                Text(field.name, color = colors.muted, fontStyle = FontStyle.Italic)
                            }
                            val singleLine = type != FieldType.LONG_TEXT
                            EndOnFocusOutlinedTextField(raw, { change(field.id, it) }, inputModifier,
                                enabled = !busy && !leaving, singleLine = singleLine,
                                minLines = if (singleLine) 1 else 4, maxLines = if (singleLine) 1 else 12,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                                placeholder = placeholder, isError = fieldError, shape = MaterialTheme.shapes.medium,
                                colors = inputColors)
                            if ((field.isPrimary && cardId == null) || quick) LaunchedEffect(canRequestInitialFocus) {
                                if (!canRequestInitialFocus || requested) return@LaunchedEffect
                                // Allow the newly placed input to receive focus after navigation.
                                // Like the template field handoff, retry only on a bounded
                                // number of frames and verify the actual focus callback.
                                repeat(8) {
                                    withFrameNanos { }
                                    if (requested) return@LaunchedEffect
                                    primaryRequester.requestFocus()
                                    if (focusedInputKey == field.id) {
                                        if (ime.getBottom(density) == 0) keyboard?.show()
                                        return@LaunchedEffect
                                    }
                                }
                                // Do not reopen the keyboard on later recomposition or resume
                                // if the platform ultimately declines the initial request.
                                requested = true
                            }
                        }
                        FieldType.IMAGES -> ImageFieldEditor(field.id, field.name, ImageValues.decode(raw), imageDraft,
                            !busy && !leaving, onBusy = { busy = it }, onChange = { change(field.id, ImageValues.encode(it)) },
                            onReorderScroll = { editorListState.followFieldEntry(field.id, it) })
                        FieldType.TAGS -> TagFieldEditor(field.id, TagValues.decode(raw), !busy && !leaving,
                            onSelect = { select(field.id, it) }, onChange = { change(field.id, TagValues.encode(it)) },
                            onReorderScroll = { editorListState.followFieldEntry(field.id, it) })
                        FieldType.YEAR, FieldType.MONTH_YEAR, FieldType.CHOICE -> {
                            val display = cardValueDisplay(field, raw, choices[field.id].orEmpty())
                            SelectorValue(if (type == FieldType.CHOICE) display.ifBlank { "-" } else display,
                                enabled = !busy && !leaving, onChoose = { select(field.id, "single") },
                                onClear = if (type != FieldType.CHOICE && raw.isNotEmpty()) ({ change(field.id, "") }) else null)
                        }
                        FieldType.YEARS -> {
                            val years = CollectionRules.decodeYears(raw)
                            years.forEach { year ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(year.toString(), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                    RatingListDialogButton(onClick = { change(field.id, CollectionRules.encodeYears(years - year)) }, enabled = !busy) {
                                        Text(stringResource(R.string.action_remove_year))
                                    }
                                }
                            }
                            RatingListButton(stringResource(R.string.action_add_year), { select(field.id, "add") }, Modifier.fillMaxWidth(), enabled = !busy)
                        }
                        FieldType.DATE, FieldType.DATES, FieldType.PERIOD, FieldType.PERIODS, FieldType.DURATION -> {
                            val rows = MultipleEntryDraft.filledRows(type, raw)
                            val mode = when (type) {
                                FieldType.DATE, FieldType.DATES -> "dateEntry"
                                FieldType.PERIOD, FieldType.PERIODS -> "periodEntry"
                                else -> "durationEntry"
                            }
                            MultipleEntryListEditor(field.id, rows, type, enabled = !busy && !leaving,
                                onStructureChange = { next -> dismissInput(); change(field.id, MultipleEntryDraft.join(type, next)) },
                                onAdd = { select(field.id, "$mode:${rows.size}") },
                                onRemove = { select(field.id, "entryRemove:$it") },
                                onReorderScroll = { editorListState.followFieldEntry(field.id, it) },
                                onMove = { index, direction ->
                                    if (type == FieldType.DATE || type == FieldType.DATES) {
                                        val next = metadata(field.id).toMutableList()
                                        java.util.Collections.swap(next, index, index + direction)
                                        changeMetadata(field.id, next)
                                    }
                                }) { index, entry, modifier ->
                                val display = cardValueDisplay(field, entry, choices[field.id].orEmpty())
                                RatingListButton(display, { select(field.id, "$mode:$index") },
                                    modifier.testTag("entrySelect-${field.id}-$index"), enabled = !busy && !leaving,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp))
                            }
                        }
                        FieldType.NUMBER -> {
                            val rows = numberRows(field.id)
                            val enabled = !busy && !leaving
                            MultipleEntryListEditor(field.id, rows, type, enabled = enabled,
                                onStructureChange = { next -> dismissInput(); changeNumberRows(field.id, next) },
                                onAdd = {
                                    val next = MultipleEntryDraft.appendBlank(rows)
                                    changeNumberRows(field.id, next)
                                    pendingNumberFocus = "${field.id}:${next.lastIndex}"
                                },
                                onRemove = { select(field.id, "entryRemove:$it") },
                                addEnabled = enabled && rows.none { it.isBlank() },
                                addModifier = Modifier.focusPreservingRegion(regions, "numberAdd-${field.id}"),
                                onReorderScroll = { editorListState.followFieldEntry(field.id, it) }) { index, entry, modifier ->
                                val inputKey = "${field.id}:$index"
                                val requester = remember { FocusRequester() }
                                val entryError = fieldError && !CardValueDraft.valid(type, entry)
                                CompactTextInput(entry, { next ->
                                    if ('\n' !in next && '\r' !in next)
                                        changeNumberRows(field.id, MultipleEntryDraft.replace(rows, index, next))
                                }, modifier.focusRequester(requester)
                                    .onFocusChanged { state -> onInputFocus(field.id, inputKey, state.isFocused) }
                                    .textInputRegion(regions, inputKey)
                                    .testTag(if (index == 0) "cardInput-${field.id}" else "cardInput-${field.id}-$index"),
                                    enabled = enabled, hint = stringResource(R.string.entry_number),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, autoCorrectEnabled = false),
                                    errorMessage = if (entryError) stringResource(R.string.number_invalid) else null,
                                    duplicateWarning = showFeedback && field.isPrimary && newDuplicate)
                                if (pendingNumberFocus == inputKey) LaunchedEffect(inputKey) {
                                    withFrameNanos { }
                                    requester.requestFocus()
                                    pendingNumberFocus = null
                                }
                            }
                        }
                        FieldType.YEAR_PERIOD -> {
                            val (first, latest) = CardValueDraft.periodParts(raw)
                            Text(stringResource(R.string.first_year), style = MaterialTheme.typography.bodySmall)
                            SelectorValue(first?.toString().orEmpty(), !busy, { select(field.id, "first") }, null)
                            Text(stringResource(R.string.latest_year), style = MaterialTheme.typography.bodySmall)
                            SelectorValue(latest?.toString().orEmpty(), !busy, { select(field.id, "latest") }, null)
                            if (raw.isNotEmpty()) RatingListDialogButton(onClick = { change(field.id, "") }, enabled = !busy) { Text(stringResource(R.string.action_clear_value)) }
                            if (raw.isNotEmpty() && field.id in invalidFields && showFeedback) Text(stringResource(R.string.year_period_invalid), color = colors.duplicate)
                        }
                    }
                    if (showFeedback && field.isPrimary && newDuplicate) Text(stringResource(R.string.card_name_duplicate),
                        color = colors.duplicateWarning, style = MaterialTheme.typography.bodySmall)
                    if (fieldError) Text(stringResource(when {
                        type == FieldType.NUMBER -> R.string.number_invalid
                        type == FieldType.PERIOD || type == FieldType.PERIODS -> R.string.period_invalid
                        type == FieldType.YEAR_PERIOD -> R.string.year_period_invalid
                        else -> R.string.card_value_invalid
                    }), color = colors.duplicate, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (showFeedback && visibleInvalid.isNotEmpty()) Text(stringResource(R.string.card_value_invalid), modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 6.dp), color = colors.duplicate,
            style = MaterialTheme.typography.bodySmall)
        ScreenBottomBar {
            // Cancel and Confirm own their focus dismissal, preventing validation flashes on exit.
            RatingListButton(stringResource(R.string.action_cancel), ::cancel,
                Modifier.weight(1f).focusPreservingRegion(regions, "cardCancel"), enabled = !busy && !leaving)
            RatingListButton(stringResource(R.string.action_confirm), { confirm() },
                Modifier.weight(1f).focusPreservingRegion(regions, "cardConfirm").testTag(if (quickChoice) "confirmQuickChoice" else "confirmCard"),
                primary = true, enabled = confirmEnabled)
        }
    }
    val selecting = fields.firstOrNull { it.id == selectorId }
    if (selecting != null && !busy && !leaving) {
        val raw = draft[selecting.id].orEmpty()
        val type = FieldType.valueOf(selecting.type)
        val close = { selectorId = null; pendingMonthYear = null; pendingEntryIndex = null }
        if (selectorMode.startsWith("entryRemove:") && MultipleEntryDraft.supports(type)) {
            val rows = if (type == FieldType.NUMBER) numberRows(selecting.id) else MultipleEntryDraft.filledRows(type, raw)
            val index = selectorMode.substringAfter(':').toIntOrNull()?.takeIf { it in rows.indices }
            if (index != null) AlertDialog(onDismissRequest = close,
                title = { Text(stringResource(R.string.entry_remove)) },
                text = { Text(stringResource(R.string.entry_remove_message, index + 1, selecting.name)) },
                confirmButton = { RatingListDialogButton(onClick = {
                    val next = MultipleEntryDraft.remove(rows, index)
                    if (type == FieldType.NUMBER) changeNumberRows(selecting.id, next)
                    else {
                        if (type == FieldType.DATE || type == FieldType.DATES) {
                            val entries = metadata(selecting.id)
                            changeMetadata(selecting.id, entries.filterIndexed { i, _ -> i != index })
                        }
                        change(selecting.id, MultipleEntryDraft.join(type, next))
                    }
                    close()
                }, modifier = Modifier.testTag("confirmRemoveEntry")) { Text(stringResource(R.string.entry_remove), color = colors.duplicate) } },
                dismissButton = { RatingListDialogButton(onClick = close, modifier = Modifier.testTag("cancelRemoveEntry")) { Text(stringResource(R.string.action_cancel)) } })
        } else when (type) {
            FieldType.DATE, FieldType.DATES -> {
                val rows = MultipleEntryDraft.filledRows(type, raw)
                val index = pendingEntryIndex?.takeIf { it in 0..rows.size }
                if (index != null) {
                    val existing = rows.getOrNull(index)?.let(PartialDate::decode)
                    val entries = metadata(selecting.id)
                    DateEntryDialog(selecting.name, existing, selecting.id, index, onClose = close, onConfirm = { next ->
                        val changed = entries.toMutableList()
                        if (index < changed.size) {
                            if (next == null) changed.removeAt(index)
                        } else if (next != null) changed.add(DateEntryMetadata())
                        // Reminder settings are edited only in Card View. Retain the occurrence;
                        // the repository recalculates its latest saved configuration on commit.
                        changeMetadata(selecting.id, changed)
                        change(selecting.id, MultipleEntryDraft.join(type,
                            MultipleEntryDraft.commitSelection(rows, index, next?.encode())))
                        if (selecting.id !in checkedFields) checkedFields = checkedFields + selecting.id
                        close()
                    })
                }
            }
            FieldType.PERIOD, FieldType.PERIODS -> {
                val rows = MultipleEntryDraft.filledRows(type, raw)
                val index = pendingEntryIndex?.takeIf { it in 0..rows.size }
                if (index != null) {
                    val existing = rows.getOrNull(index)?.let(PartialPeriod::decode)
                    PeriodEntryDialog(selecting.name, existing, selecting.id, index, onClose = close, onConfirm = { next ->
                        change(selecting.id, MultipleEntryDraft.join(type,
                            MultipleEntryDraft.commitSelection(rows, index, next?.encode())))
                        if (selecting.id !in checkedFields) checkedFields = checkedFields + selecting.id
                        close()
                    })
                }
            }
            FieldType.DURATION -> {
                val rows = MultipleEntryDraft.filledRows(type, raw)
                val index = pendingEntryIndex?.takeIf { it in 0..rows.size }
                if (index != null) {
                    val existing = rows.getOrNull(index)?.let(StandaloneDuration::decode)
                    DurationEntryDialog(selecting.name, existing, selecting.id, index, onClose = close, onConfirm = { next ->
                        change(selecting.id, MultipleEntryDraft.join(type,
                            MultipleEntryDraft.commitSelection(rows, index, next?.encode())))
                        if (selecting.id !in checkedFields) checkedFields = checkedFields + selecting.id
                        close()
                    })
                }
            }
            FieldType.MONTH_YEAR -> {
                val existing = CardValueDraft.parse(type, raw) as? FieldValue.MonthYear
                val pending = pendingMonthYear
                if (selectorMode == "month" && pending != null) {
                    val months = (1..12).map { it.toString() to monthLabel(it) }
                    ChoiceDialog(stringResource(R.string.select_month_year, pending), months,
                        existing?.takeIf { it.year == pending }?.month?.toString().orEmpty(), onClose = close,
                        onSelect = { month -> change(selecting.id, CollectionRules.encodeMonthYear(pending, month.toInt())); close() })
                } else {
                    YearSelectorDialog(title = selecting.name, selected = existing?.year, minYear = 1, maxYear = 9999,
                        excluded = emptySet(), onClose = close, onSelect = { year ->
                            pendingMonthYear = year; selectorMode = "month"
                        })
                }
            }
            FieldType.YEAR, FieldType.YEARS, FieldType.YEAR_PERIOD -> {
                val (first, latest) = CardValueDraft.periodParts(raw)
                val used = if (type == FieldType.YEARS) CollectionRules.decodeYears(raw) else emptyList()
                val selected = when (selectorMode) { "first" -> first; "latest" -> latest; "add" -> used.lastOrNull(); else -> raw.toIntOrNull() }
                YearSelectorDialog(title = selecting.name, selected = selected,
                    minYear = if (selectorMode == "latest") first ?: 1 else 1,
                    maxYear = if (selectorMode == "first") latest ?: 9999 else 9999,
                    excluded = used.toSet(), onClose = close, onSelect = { year ->
                        change(selecting.id, when (type) {
                            FieldType.YEARS -> CollectionRules.encodeYears(used + year)
                            FieldType.YEAR_PERIOD -> if (selectorMode == "first") CardValueDraft.period(year, latest) else CardValueDraft.period(first, year)
                            else -> year.toString()
                        })
                        if (selecting.id !in checkedFields) checkedFields = checkedFields + selecting.id
                        close()
                    })
            }
            FieldType.TAGS -> {
                val labels = TagValues.decode(raw)
                val mode = selectorMode
                val index = mode.substringAfter(':', "").toIntOrNull()?.takeIf { it in labels.indices }
                if (mode.startsWith("tagRemove:") && index != null) {
                    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.tag_remove)) },
                        text = { Text(stringResource(R.string.tag_remove_message, labels[index])) },
                        confirmButton = { RatingListDialogButton(onClick = {
                            change(selecting.id, TagValues.encode(labels.filterIndexed { i, _ -> i != index })); close()
                        }, modifier = Modifier.testTag("confirmRemoveTag")) { Text(stringResource(R.string.tag_remove), color = colors.duplicate) } },
                        dismissButton = { RatingListDialogButton(onClick = close, modifier = Modifier.testTag("cancelRemoveTag")) { Text(stringResource(R.string.action_cancel)) } })
                } else {
                    val editIndex = index?.takeIf { mode.startsWith("tagEdit:") }
                    val vocabulary = remember(snapshot, selecting.id) { snapshot.tagVocabulary(selecting.id) }
                    val excluded = labels.filterIndexed { i, _ -> i != editIndex }.map(TagValues::key).toSet()
                    TagEntryDialog(selecting.name, editIndex?.let { labels[it] }.orEmpty(),
                        vocabulary, excluded, editing = editIndex != null, onClose = close, onSelect = { label ->
                            val next = if (editIndex == null) labels + label
                            else labels.mapIndexed { i, previous -> if (i == editIndex) label else previous }
                            change(selecting.id, TagValues.encode(next)); close()
                        })
                }
            }
            FieldType.CHOICE -> {
                val entries = listOf("" to "-") + choices[selecting.id].orEmpty().sortedBy { it.position }.map { it.id to it.label }
                ChoiceDialog(selecting.name, entries, raw, onClose = close, onSelect = { change(selecting.id, it); close() })
            }
            else -> Unit
        }
    }
    if (discardDialog) AlertDialog(onDismissRequest = { discardDialog = false }, title = { Text(stringResource(R.string.discard_title)) },
        text = { Text(stringResource(R.string.discard_message)) }, confirmButton = {
            RatingListDialogButton(onClick = { discardDialog = false; exit() }) { Text(stringResource(R.string.action_discard)) }
        }, dismissButton = { RatingListDialogButton(onClick = { discardDialog = false }) { Text(stringResource(R.string.action_keep_editing)) } })
    if (saveChangesDialog) AlertDialog(onDismissRequest = { saveChangesDialog = false },
        title = { Text(stringResource(if (cardId != null) R.string.confirm_card_changes_title else R.string.duplicate_card_title),
            color = if (newDuplicate) colors.duplicateWarning else colors.text) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (cardId != null) Text(stringResource(R.string.confirm_card_changes_message))
            if (newDuplicate) {
                Text(stringResource(R.string.card_name_duplicate), color = colors.duplicateWarning)
                if (primaryType == FieldType.IMAGES) ImagePreview(ImageValues.decode(primaryRaw), draftId = imageDraft)
                else Text(cardValueDisplay(primary, primaryRaw, snapshot.choiceOptions), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.duplicate_card_count, duplicateCount))
            }
        } }, confirmButton = { RatingListDialogButton(onClick = { saveChangesDialog = false; confirm(confirmed = true) },
            modifier = Modifier.testTag("confirmCardChanges")) {
            Text(stringResource(if (cardId == null) R.string.action_create_anyway else R.string.action_confirm))
        } }, dismissButton = { RatingListDialogButton(onClick = { saveChangesDialog = false },
            modifier = Modifier.testTag("cancelCardChanges")) { Text(stringResource(R.string.action_keep_editing)) } })
    if (emptyCardDialog) AlertDialog(onDismissRequest = { emptyCardDialog = false },
        title = { Text(stringResource(if (archivedValues.isEmpty()) R.string.empty_card_delete_title else R.string.empty_card_archived_title)) },
        text = {
            RatingListLazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text(stringResource(if (archivedValues.isEmpty()) R.string.empty_card_delete_message else R.string.empty_card_archived_message)) }
                items(archivedValues, key = { it.first.id }) { (field, raw) ->
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(stringResource(R.string.duplicate_field_item, field.position + 1, field.name,
                            stringResource(FieldType.valueOf(field.type).labelResource())), color = colors.archive,
                            style = MaterialTheme.typography.titleSmall)
                        if (field.type == FieldType.IMAGES.name) ImagePreview(ImageValues.decode(raw))
                        else Text(cardValueDisplay(field, raw, snapshot.choiceOptions, multiline = true), color = colors.text)
                    }
                }
            }
        },
        confirmButton = {
            if (archivedValues.isNotEmpty()) RatingListDialogButton(onClick = {
                emptyCardDialog = false; confirm(confirmed = true)
            }, modifier = Modifier.testTag("keepArchivedCard")) { Text(stringResource(R.string.action_confirm)) }
            RatingListDialogButton(onClick = ::deleteEmptiedCard, modifier = Modifier.testTag("deleteEmptiedCard")) {
                Text(stringResource(R.string.action_delete_card), color = colors.duplicate)
            }
        },
        dismissButton = { RatingListDialogButton(onClick = { emptyCardDialog = false }, modifier = Modifier.testTag("cancelEmptyCard")) {
            Text(stringResource(R.string.action_keep_editing))
        } })
    if (busy && !leaving) CardSavingDialog()
    SavedEditorNavigation(committed, committedId, onSaved, onBack)
    if (error) CardSaveError(staleDraft = staleDraft) { error = false }
}

@Composable
private fun SelectorValue(display: String, enabled: Boolean, onChoose: () -> Unit, onClear: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RatingListButton(if (display.isBlank()) stringResource(R.string.action_select_value) else display, onChoose, Modifier.weight(1f), enabled = enabled)
        if (onClear != null) RatingListDialogButton(onClick = onClear, enabled = enabled) { Text(stringResource(R.string.action_clear_value)) }
    }
}

@Composable
internal fun ChoiceDialog(title: String, entries: List<Pair<String, String>>, selected: String?,
    onClose: () -> Unit, onSelect: (String) -> Unit, disabled: Set<String> = emptySet(),
    initialVisibleKey: String? = null, confirmSelected: Boolean = false) {
    val selectedAvailable = selected != null && selected !in disabled && entries.any { it.first == selected }
    val initialIndex = entries.indexOfFirst { it.first == initialVisibleKey }.coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    AlertDialog(onDismissRequest = onClose, title = { Text(title) }, text = {
        RatingListLazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("valueChoices"), state = list) {
            items(entries, key = { it.first }) { entry ->
                ChoiceRow(entry.second, selected == entry.first, entry.first !in disabled, Modifier.testTag("valueChoice-${entry.first}")) { onSelect(entry.first) }
            }
        }
    }, confirmButton = {
        if (confirmSelected) {
            RatingListDialogButton(onClick = { if (selectedAvailable) onSelect(selected) },
                enabled = selectedAvailable, modifier = Modifier.testTag("confirmValueChoice")) {
                Text(stringResource(R.string.action_confirm))
            }
        } else {
            RatingListDialogButton(onClick = onClose, modifier = Modifier.testTag("cancelValueChoice")) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    }, dismissButton = {
        if (confirmSelected) {
            RatingListDialogButton(onClick = onClose, modifier = Modifier.testTag("cancelValueChoice")) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    })
}

@Composable
internal fun ChoiceRow(label: String, selected: Boolean, enabled: Boolean, modifier: Modifier = Modifier, onSelect: () -> Unit) {
    val colors = RatingListTokens.colors
    Row(modifier.fillMaxWidth().selectable(selected = selected, enabled = enabled, role = Role.RadioButton,
        onClick = onSelect).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null, enabled = enabled,
            colors = RadioButtonDefaults.colors(selectedColor = colors.dialogAction, unselectedColor = colors.muted))
        Text(label, Modifier.padding(start = 12.dp).weight(1f), color = if (enabled) colors.text else colors.muted)
    }
}

@Composable
internal fun YearSelectorDialog(title: String, selected: Int?, minYear: Int, maxYear: Int, excluded: Set<Int>,
    onClose: () -> Unit, onSelect: (Int) -> Unit) {
    val initialYear = (selected ?: Year.now().value).coerceIn(minYear, maxYear)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = maxYear - initialYear)
    AlertDialog(onDismissRequest = onClose, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RatingListLazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp), state = list) {
                items(maxYear - minYear + 1, key = { maxYear - it }) { index ->
                    val year = maxYear - index
                    ChoiceRow(year.toString(), selected == year && year !in excluded, year !in excluded, Modifier.testTag("yearChoice-$year")) { onSelect(year) }
                }
            }
        }
    }, confirmButton = { RatingListDialogButton(onClick = onClose, modifier = Modifier.testTag("cancelYearSelector")) { Text(stringResource(R.string.action_cancel)) } })
}

@Composable
private fun CardSavingDialog() = AlertDialog(onDismissRequest = {}, title = { Text(stringResource(R.string.saving)) },
    text = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }, confirmButton = {})

@Composable
private fun CardSaveError(staleDraft: Boolean = false, onClose: () -> Unit) = AlertDialog(onDismissRequest = onClose,
    title = { Text(stringResource(if (staleDraft) R.string.sync_stale_draft_title else R.string.save_error_title)) },
    text = { Text(stringResource(if (staleDraft) R.string.sync_stale_draft_message else R.string.save_error_message)) },
    confirmButton = { RatingListDialogButton(onClick = onClose) { Text(stringResource(R.string.action_close)) } })

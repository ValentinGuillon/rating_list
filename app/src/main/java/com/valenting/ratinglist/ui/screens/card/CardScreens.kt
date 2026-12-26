package com.valenting.ratinglist.ui.screens.card

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.domain.*
import com.valenting.ratinglist.ui.components.*
import com.valenting.ratinglist.ui.theme.RatingListTokens
import com.valenting.ratinglist.ui.localization.LocalUse24HourClock
import com.valenting.ratinglist.ui.screens.template.labelResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Year
import java.time.Month
import java.time.YearMonth
import java.time.format.TextStyle

private val CheckedFieldsSaver = listSaver<List<String>, String>(save = { it }, restore = { it.toList() })

private val CardDraftSaver = listSaver<Map<String, String>, String>(
    save = { map -> map.entries.flatMap { listOf(it.key, it.value) } },
    restore = { entries -> entries.chunked(2).associate { it[0] to it[1] } },
)

/** Choice IDs are resolved through the current ordered options; other values use their typed display format. */
@Composable
fun cardValueDisplay(field: FieldEntity, raw: String, options: List<ChoiceOptionEntity>, multiline: Boolean = false): String {
    val locale = LocalResources.current.configuration.locales[0]
    return formatCardValue(field, raw, options, locale, multiline, LocalUse24HourClock.current,
        stringResource(R.string.date_component_day))
}

internal fun formatCardValue(field: FieldEntity, raw: String, options: List<ChoiceOptionEntity>,
    locale: java.util.Locale, multiline: Boolean = false, use24HourClock: Boolean = true, dayLabel: String = "Day"): String {
    if (raw.isBlank()) return ""
    return when (FieldType.valueOf(field.type)) {
        FieldType.CHOICE -> options.firstOrNull { it.id == raw && it.fieldId == field.id }?.label.orEmpty()
        FieldType.TAGS -> TagValues.decode(raw).joinToString(if (multiline) "\n" else ", ")
        FieldType.NUMBER -> MultipleEntryDraft.filledRows(FieldType.NUMBER, raw).joinToString(if (multiline) "\n" else "; ")
        FieldType.MONTH_YEAR -> (CardValueDraft.parse(FieldType.MONTH_YEAR, raw) as FieldValue.MonthYear).let {
            "${monthLabel(it.month, locale)} ${it.year}"
        }
        FieldType.YEARS -> CollectionRules.decodeYears(raw).joinToString(if (multiline) "\n" else ", ")
        FieldType.DATE, FieldType.DATES -> MultipleEntryDraft.filledRows(FieldType.DATE, raw).map { DateDisplay.format(PartialDate.decode(it), locale, use24HourClock, dayLabel) }.joinToString(if (multiline) "\n" else "; ")
        FieldType.PERIOD, FieldType.PERIODS -> MultipleEntryDraft.filledRows(FieldType.PERIOD, raw).map { partialPeriodLabel(PartialPeriod.decode(it), locale) }.joinToString(if (multiline) "\n" else "; ")
        FieldType.YEAR_PERIOD -> raw.replace(":", "–")
        else -> raw
    }
}

@Composable
private fun monthLabel(month: Int): String = monthLabel(month, LocalResources.current.configuration.locales[0])

private fun monthLabel(month: Int, locale: java.util.Locale): String =
    Month.of(month).getDisplayName(TextStyle.FULL, locale).replaceFirstChar { it.titlecase(locale) }

@Composable
private fun partialDateLabel(date: PartialDate): String = partialDateLabel(date, LocalResources.current.configuration.locales[0])

private fun partialDateLabel(date: PartialDate, locale: java.util.Locale): String {
    val month = date.month ?: return date.year.toString()
    val label = monthLabel(month, locale)
    val day = date.day ?: return "$label ${date.year}"
    return if (locale.language == "fr") "$day $label ${date.year}" else "$label $day, ${date.year}"
}

@Composable
private fun partialPeriodLabel(period: PartialPeriod): String = partialPeriodLabel(period, LocalResources.current.configuration.locales[0])

private fun partialPeriodLabel(period: PartialPeriod, locale: java.util.Locale): String =
    "${partialDateLabel(period.first, locale)} – ${partialDateLabel(period.latest, locale)}"

@Composable
fun CardViewScreen(snapshot: CollectionSnapshot, card: CardEntity, onBack: () -> Unit,
    onEdit: () -> Unit, onDelete: suspend () -> Unit, onDeleted: () -> Unit) {
    val fields = remember(snapshot) { snapshot.activeFields() }
    val values = remember(snapshot, card.id) { snapshot.cardDraft(card.id) }
    val colors = RatingListTokens.colors
    val scope = rememberCoroutineScope()
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    BackHandler(enabled = busy) { }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        ScreenTopBar(onBack = onBack, backEnabled = !busy, actionWidth = 100.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                RatingListSquareButton(onClick = { confirmDelete = true },
                    modifier = Modifier.testTag("deleteCard"), enabled = !busy) {
                    Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.action_delete_card))
                }
                RatingListSquareButton(onClick = onEdit,
                    modifier = Modifier.testTag("editCard"), enabled = !busy) {
                    Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.action_edit_card))
                }
            }
        }
        RatingListLazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("cardViewFields"), contentPadding = PaddingValues(22.dp, 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
            items(fields, key = { it.id }) { field ->
                val display = cardValueDisplay(field, values[field.id].orEmpty(), snapshot.choiceOptions, multiline = true)
                Column(Modifier.fillMaxWidth().testTag("cardViewField-${field.id}"),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(field.name, style = MaterialTheme.typography.bodyMedium, color = colors.text,
                        textAlign = TextAlign.Center, modifier = Modifier.testTag("cardViewLabel-${field.id}"))
                    RatingListCard(Modifier.fillMaxWidth().testTag("cardViewValue-${field.id}"), detail = true) {
                        Text(display.ifBlank { if (field.isPrimary) "-" else "—" }, modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleLarge,
                            color = colors.text, textAlign = TextAlign.Center)
                    }
                }
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.action_delete_permanently)) },
        text = {
            val primary = fields.single { it.isPrimary }
            val label = cardValueDisplay(primary, values[primary.id].orEmpty(), snapshot.choiceOptions).ifBlank { "-" }
            Text(stringResource(R.string.delete_card_message, label))
        },
        confirmButton = { RatingListDialogButton(onClick = {
            confirmDelete = false; busy = true
            scope.launch {
                try { onDelete(); onDeleted() }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = true }
                finally { busy = false }
            }
        }) { Text(stringResource(R.string.action_delete_permanently), color = colors.duplicate) } },
        dismissButton = { RatingListDialogButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) } })
    if (busy) CardSavingDialog()
    if (error) CardSaveError { error = false }
}

@Composable
fun CardEditorScreen(snapshot: CollectionSnapshot, cardId: String?, onBack: () -> Unit,
    onSave: suspend (Map<String, FieldValue?>) -> String?, onSaved: (String?) -> Unit,
    onDelete: suspend () -> Unit) {
    val fields = remember(snapshot) { snapshot.activeFields() }
    val primary = fields.single { it.isPrimary }
    val initial = remember(snapshot, cardId) { snapshot.cardDraft(cardId) }
    var draft by rememberSaveable(stateSaver = CardDraftSaver) { mutableStateOf(initial) }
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
    var pendingDateMonth by rememberSaveable { mutableStateOf<Int?>(null) }
    var periodEndpoint by rememberSaveable { mutableStateOf("") }
    var pendingPeriodStart by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingEntryIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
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
    val hasVisibleValues = fields.any { MultipleEntryDraft.hasContent(FieldType.valueOf(it.type), draft[it.id].orEmpty()) }
    val showFeedback = !busy && !leaving && !discardDialog && !saveChangesDialog && !emptyCardDialog
    val visibleInvalid = invalidFields.filter { it in checkedFields && focusedId != it }.toSet()
    val hasInvalid = invalidFields.isNotEmpty()
    val hasUncheckedError = invalidFields.any { it !in visibleInvalid }
    val confirmEnabled = !busy && !leaving && (cardId != null || hasVisibleValues) && (!hasInvalid || hasUncheckedError)
    fun onInputFocus(fieldId: String, inputKey: String, focused: Boolean) {
        if (focused) { focusedId = fieldId; focusedInputKey = inputKey }
        else if (focusedInputKey == inputKey) {
            focusedId = null; focusedInputKey = null
            if (fieldId !in checkedFields) checkedFields = checkedFields + fieldId
        }
    }
    fun dismissInput() { focus.clearFocus(); keyboard?.hide() }
    fun change(id: String, value: String) { draft = draft + (id to value) }
    fun exit() { leaving = true; dismissInput(); onBack() }
    fun cancel() {
        if (busy || leaving) return
        val changed = if (invalidFields.isNotEmpty()) draft != initial else {
            fields.any {
                val type = FieldType.valueOf(it.type)
                CardValueDraft.parse(type, draft[it.id].orEmpty()) != CardValueDraft.parse(type, initial[it.id].orEmpty())
            }
        }
        if (changed) { discardDialog = true; dismissInput() } else exit()
    }
    fun confirm(confirmed: Boolean = false) {
        if (busy || leaving) return
        if (invalidFields.isNotEmpty()) {
            checkedFields = fields.map { it.id }; dismissInput(); return
        }
        val changes = fields.mapNotNull { field ->
            val type = FieldType.valueOf(field.type)
            val value = CardValueDraft.parse(type, draft[field.id].orEmpty())
            val before = CardValueDraft.parse(type, initial[field.id].orEmpty())
            if (cardId == null) { if (value == null) null else field.id to value }
            else if (value == before) null else field.id to value
        }.toMap()
        if (!hasVisibleValues) {
            if (cardId == null) return
            if (!confirmed) { emptyCardDialog = true; dismissInput(); return }
            // Keeping an archive-only card is allowed, but a truly empty card must be deleted.
            if (archivedValues.isEmpty()) return
        }
        if (cardId != null && changes.isEmpty()) { exit(); return }
        if (!confirmed && (cardId != null || newDuplicate)) {
            saveChangesDialog = true; dismissInput(); return
        }
        busy = true; dismissInput()
        scope.launch {
            try { val id = onSave(changes); leaving = true; onSaved(id) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    fun deleteEmptiedCard() {
        if (busy || leaving || cardId == null) return
        emptyCardDialog = false
        busy = true; dismissInput()
        scope.launch {
            try { onDelete(); leaving = true; onSaved(null) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    fun select(id: String, mode: String) {
        dismissInput(); pendingMonthYear = null; pendingDateMonth = null; pendingPeriodStart = null
        pendingEntryIndex = if (mode.startsWith("periodEntry:") || mode.startsWith("dateEntry:"))
            mode.substringAfter(':').substringBefore(':').toIntOrNull() else null
        periodEndpoint = if (mode.startsWith("periodEntry:")) "multiFirst" else ""
        selectorMode = if (mode.startsWith("periodEntry:")) "dateYear" else mode
        selectorId = id
    }
    ClearFocusOnKeyboardDismiss(enabled = !busy && !leaving && selectorId == null && !discardDialog && !saveChangesDialog && !emptyCardDialog, focusSessionKey = focusedInputKey)
    BackHandler(enabled = !discardDialog && !saveChangesDialog && !emptyCardDialog) {
        if (!busy && !leaving) {
            if (ime.getBottom(density) > 0) dismissInput() else cancel()
        }
    }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .imePadding().clearTextFocusOnOutsideTap(regions, !busy && !leaving && selectorId == null && !saveChangesDialog && !emptyCardDialog)) {
        ScreenTopBar(onBack = ::cancel, backEnabled = !busy && !leaving)
        RatingListLazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("cardEditorFields"), contentPadding = PaddingValues(22.dp, 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)) {
            items(fields, key = { it.id }) { field ->
                val type = FieldType.valueOf(field.type)
                val raw = draft[field.id].orEmpty()
                val fieldError = showFeedback && field.id in visibleInvalid
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(field.name, style = MaterialTheme.typography.titleMedium, color = colors.text)
                    when (type) {
                        FieldType.TEXT, FieldType.LONG_TEXT -> {
                            val placeholder = field.name
                            OutlinedTextField(raw, { change(field.id, it) }, Modifier.fillMaxWidth()
                                .then(if (field.isPrimary) Modifier.focusRequester(primaryRequester) else Modifier)
                                .onFocusChanged { state -> onInputFocus(field.id, field.id, state.isFocused) }.textInputRegion(regions, field.id).testTag("cardInput-${field.id}"),
                                enabled = !busy && !leaving, singleLine = type != FieldType.LONG_TEXT,
                                minLines = if (type == FieldType.LONG_TEXT) 4 else 1,
                                maxLines = if (type == FieldType.LONG_TEXT) 12 else 1,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                                placeholder = { Text(placeholder, color = colors.muted, fontStyle = FontStyle.Italic) },
                                isError = fieldError, shape = MaterialTheme.shapes.medium,
                                colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = colors.input,
                                    unfocusedContainerColor = colors.input, errorContainerColor = colors.input,
                                    focusedBorderColor = if (showFeedback && field.isPrimary && newDuplicate) colors.duplicateWarning else colors.border,
                                    unfocusedBorderColor = if (showFeedback && field.isPrimary && newDuplicate) colors.duplicateWarning else colors.border,
                                    errorBorderColor = colors.duplicate,
                                    cursorColor = colors.text, errorCursorColor = colors.duplicate))
                            if (field.isPrimary && cardId == null) LaunchedEffect(Unit) {
                                if (!requested) { withFrameNanos { }; primaryRequester.requestFocus(); requested = true }
                            }
                        }
                        FieldType.TAGS -> TagFieldEditor(field.id, TagValues.decode(raw), !busy && !leaving,
                            onSelect = { select(field.id, it) }, onChange = { change(field.id, TagValues.encode(it)) })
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
                        FieldType.NUMBER, FieldType.DATE, FieldType.DATES, FieldType.PERIOD, FieldType.PERIODS -> {
                            val rows = MultipleEntryDraft.rows(type, raw)
                            MultipleEntryEditor(field.id, rows, type, enabled = !busy && !leaving,
                                onStructureChange = { next -> dismissInput(); change(field.id, MultipleEntryDraft.join(type, next)) },
                                onRemove = { select(field.id, "entryRemove:$it") }) { index, entry, modifier ->
                                if (type == FieldType.NUMBER) {
                                    OutlinedTextField(entry, { next ->
                                        if ('\n' !in next && '\r' !in next)
                                            change(field.id, MultipleEntryDraft.join(type, MultipleEntryDraft.replace(rows, index, next)))
                                    }, modifier.then(if (field.isPrimary && index == 0) Modifier.focusRequester(primaryRequester) else Modifier)
                                        .onFocusChanged { state -> onInputFocus(field.id, "${field.id}:$index", state.isFocused) }.textInputRegion(regions, "${field.id}:$index")
                                        .testTag(if (index == 0) "cardInput-${field.id}" else "cardInput-${field.id}-$index"),
                                        enabled = !busy && !leaving, singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, autoCorrectEnabled = false),
                                        placeholder = { Text(stringResource(R.string.entry_number), color = colors.muted) },
                                        isError = fieldError && !CardValueDraft.valid(type, entry), shape = MaterialTheme.shapes.medium,
                                        colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = colors.input,
                                            unfocusedContainerColor = colors.input, errorContainerColor = colors.input,
                                            focusedBorderColor = if (showFeedback && field.isPrimary && newDuplicate) colors.duplicateWarning else colors.border,
                                            unfocusedBorderColor = if (showFeedback && field.isPrimary && newDuplicate) colors.duplicateWarning else colors.border,
                                            errorBorderColor = colors.duplicate, cursorColor = colors.text, errorCursorColor = colors.duplicate))
                                    if (field.isPrimary && cardId == null && index == 0) LaunchedEffect(Unit) {
                                        if (!requested) { withFrameNanos { }; primaryRequester.requestFocus(); requested = true }
                                    }
                                } else if (type == FieldType.DATE || type == FieldType.DATES) {
                                    val display = cardValueDisplay(field, entry, choices[field.id].orEmpty())
                                        .ifBlank { stringResource(R.string.action_select_value) }
                                    RatingListButton(display, { select(field.id, "dateEntry:$index") },
                                        modifier.testTag("entrySelect-${field.id}-$index"), enabled = !busy && !leaving,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp))
                                } else {
                                    val display = if (entry.isBlank()) stringResource(R.string.action_select_value)
                                    else partialPeriodLabel(PartialPeriod.decode(entry))
                                    RatingListButton(display, { select(field.id, "periodEntry:$index") },
                                        modifier.testTag("entrySelect-${field.id}-$index"), enabled = !busy && !leaving,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp))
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
                Modifier.weight(1f).focusPreservingRegion(regions, "cardConfirm").testTag("confirmCard"), primary = true, enabled = confirmEnabled)
        }
    }
    val selecting = fields.firstOrNull { it.id == selectorId }
    if (selecting != null && !busy && !leaving) {
        val raw = draft[selecting.id].orEmpty()
        val type = FieldType.valueOf(selecting.type)
        val close = { selectorId = null; pendingMonthYear = null; pendingDateMonth = null; pendingPeriodStart = null; periodEndpoint = ""; pendingEntryIndex = null }
        if (selectorMode.startsWith("entryRemove:") && MultipleEntryDraft.supports(type)) {
            val rows = MultipleEntryDraft.rows(type, raw)
            val index = selectorMode.substringAfter(':').toIntOrNull()?.takeIf { it in rows.indices }
            if (index != null) AlertDialog(onDismissRequest = close,
                title = { Text(stringResource(R.string.entry_remove)) },
                text = { Text(stringResource(R.string.entry_remove_message, index + 1, selecting.name)) },
                confirmButton = { RatingListDialogButton(onClick = {
                    change(selecting.id, MultipleEntryDraft.join(type, MultipleEntryDraft.remove(rows, index))); close()
                }, modifier = Modifier.testTag("confirmRemoveEntry")) { Text(stringResource(R.string.entry_remove), color = colors.duplicate) } },
                dismissButton = { RatingListDialogButton(onClick = close, modifier = Modifier.testTag("cancelRemoveEntry")) { Text(stringResource(R.string.action_cancel)) } })
        } else when (type) {
            FieldType.DATE, FieldType.DATES -> {
                val rows = MultipleEntryDraft.rows(type, raw)
                val index = pendingEntryIndex?.takeIf { it in rows.indices }
                if (index != null) {
                    val existing = rows[index].takeIf { it.isNotBlank() }?.let(PartialDate::decode)
                    DateEntryDialog(selecting.name, existing, selecting.id, index, onClose = close, onConfirm = { next ->
                        change(selecting.id, MultipleEntryDraft.join(type,
                            MultipleEntryDraft.replace(rows, index, next?.encode().orEmpty())))
                        if (selecting.id !in checkedFields) checkedFields = checkedFields + selecting.id
                        close()
                    })
                }
            }
            FieldType.PERIOD, FieldType.PERIODS -> {
                val rows = MultipleEntryDraft.rows(type, raw)
                val index = pendingEntryIndex?.takeIf { it in rows.indices }
                val entry = index?.let { rows[it] }.orEmpty()
                val previousPeriod = if (entry.isNotBlank()) PartialPeriod.decode(entry) else null
                val multiStart = pendingPeriodStart?.let(PartialDate::decode)
                val existing = when {
                    periodEndpoint == "multiLatest" -> previousPeriod?.latest?.takeIf { multiStart != null && PartialPeriod.canEnd(multiStart, it) } ?: multiStart
                    else -> previousPeriod?.first
                }
                val endpointTitle = when (periodEndpoint) {
                    "multiFirst" -> stringResource(R.string.first_date)
                    "multiLatest" -> stringResource(R.string.latest_date)
                    else -> selecting.name
                }
                val year = pendingMonthYear
                val month = pendingDateMonth
                // Repeated entries are allowed. Period endpoint validation is unchanged.
                fun allowed(date: PartialDate): Boolean {
                    if (periodEndpoint == "multiLatest") {
                        val start = multiStart ?: return false
                        return PartialPeriod.canEnd(start, date)
                    }
                    return true
                }
                fun finish(date: PartialDate) {
                    if (index == null || !allowed(date)) return
                    if (periodEndpoint == "multiFirst") {
                        pendingPeriodStart = date.encode()
                        periodEndpoint = "multiLatest"
                        pendingMonthYear = null; pendingDateMonth = null; selectorMode = "dateYear"
                        return
                    }
                    val start = multiStart ?: return
                    val replacement = PartialPeriod(start, date).encode()
                    change(selecting.id, MultipleEntryDraft.join(type, MultipleEntryDraft.replace(rows, index, replacement)))
                    if (selecting.id !in checkedFields) checkedFields = checkedFields + selecting.id
                    close()
                }
                when {
                    selectorMode == "dateDay" && year != null && month != null -> {
                        val entries = listOf("none" to stringResource(R.string.date_month_only)) +
                            (1..YearMonth.of(year, month).lengthOfMonth()).map { it.toString() to it.toString() }
                        val disabled = entries.mapNotNull { (id, _) ->
                            if (!allowed(PartialDate(year, month, id.toIntOrNull()))) id else null
                        }.toSet()
                        ChoiceDialog(stringResource(R.string.select_day, partialDateLabel(PartialDate(year, month))), entries,
                            existing?.takeIf { it.year == year.toBigInteger() && it.month == month }?.let { it.day?.toString() ?: "none" }.orEmpty(),
                            onClose = close, onSelect = { finish(PartialDate(year, month, it.toIntOrNull())) }, disabled = disabled)
                    }
                    selectorMode == "dateMonth" && year != null -> {
                        val entries = listOf("none" to stringResource(R.string.date_year_only)) +
                            (1..12).map { it.toString() to monthLabel(it) }
                        val disabled = entries.mapNotNull { (id, _) ->
                            if (id == "none") { if (!allowed(PartialDate(year))) id else null }
                            else if (periodEndpoint == "multiLatest" && multiStart != null &&
                                !PartialPeriod.canEnd(multiStart, PartialDate(year, id.toInt()))) id else null
                        }.toSet()
                        ChoiceDialog(stringResource(R.string.select_month_year, year), entries,
                            existing?.takeIf { it.year == year.toBigInteger() }?.let { it.month?.toString() ?: "none" }.orEmpty(),
                            onClose = close, onSelect = {
                                if (it == "none") finish(PartialDate(year))
                                else { pendingDateMonth = it.toInt(); selectorMode = "dateDay" }
                            }, disabled = disabled)
                    }
                    else -> YearSelectorDialog(title = endpointTitle,
                        selected = existing?.year?.toInt() ?: Year.now().value,
                        minYear = if (periodEndpoint == "multiLatest") multiStart?.year?.toInt() ?: 1 else 1,
                        maxYear = 9999, excluded = emptySet(), onClose = close, onSelect = {
                            pendingMonthYear = it; selectorMode = "dateMonth"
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
                Text(cardValueDisplay(primary, primaryRaw, snapshot.choiceOptions), style = MaterialTheme.typography.titleSmall)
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
                        Text(cardValueDisplay(field, raw, snapshot.choiceOptions, multiline = true), color = colors.text)
                    }
                }
            }
        },
        confirmButton = {
            RatingListDialogButton(onClick = ::deleteEmptiedCard, modifier = Modifier.testTag("deleteEmptiedCard")) {
                Text(stringResource(R.string.action_delete_card), color = colors.duplicate)
            }
            if (archivedValues.isNotEmpty()) RatingListDialogButton(onClick = {
                emptyCardDialog = false; confirm(confirmed = true)
            }, modifier = Modifier.testTag("keepArchivedCard")) { Text(stringResource(R.string.action_confirm)) }
        },
        dismissButton = { RatingListDialogButton(onClick = { emptyCardDialog = false }, modifier = Modifier.testTag("cancelEmptyCard")) {
            Text(stringResource(R.string.action_keep_editing))
        } })
    if (busy && !leaving) CardSavingDialog()
    if (error) CardSaveError { error = false }
}

@Composable
private fun SelectorValue(display: String, enabled: Boolean, onChoose: () -> Unit, onClear: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RatingListButton(if (display.isBlank()) stringResource(R.string.action_select_value) else display, onChoose, Modifier.weight(1f), enabled = enabled)
        if (onClear != null) RatingListDialogButton(onClick = onClear, enabled = enabled) { Text(stringResource(R.string.action_clear_value)) }
    }
}

@Composable
internal fun ChoiceDialog(title: String, entries: List<Pair<String, String>>, selected: String,
    onClose: () -> Unit, onSelect: (String) -> Unit, disabled: Set<String> = emptySet(),
    initialVisibleKey: String? = null, confirmSelected: Boolean = false) {
    val selectedAvailable = selected !in disabled && entries.any { it.first == selected }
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
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = onClose, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RatingListButton("+10", { scope.launch { list.scrollToItem((list.firstVisibleItemIndex - 10).coerceAtLeast(0)) } }, Modifier.weight(1f))
                RatingListButton("−10", { scope.launch { list.scrollToItem((list.firstVisibleItemIndex + 10).coerceAtMost(maxYear - minYear)) } }, Modifier.weight(1f))
            }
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
private fun CardSaveError(onClose: () -> Unit) = AlertDialog(onDismissRequest = onClose,
    title = { Text(stringResource(R.string.save_error_title)) }, text = { Text(stringResource(R.string.save_error_message)) },
    confirmButton = { RatingListDialogButton(onClick = onClose) { Text(stringResource(R.string.action_close)) } })

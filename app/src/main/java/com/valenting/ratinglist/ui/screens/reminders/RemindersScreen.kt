package com.valenting.ratinglist.ui.screens.reminders

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.reminders.*
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.ImageValues
import com.valenting.ratinglist.ui.components.*
import com.valenting.ratinglist.ui.screens.card.cardValueDisplay
import com.valenting.ratinglist.ui.screens.card.reminderTimeLabel
import com.valenting.ratinglist.ui.screens.collection.CardPreviewContent
import com.valenting.ratinglist.ui.screens.collection.previewValue
import com.valenting.ratinglist.ui.theme.RatingListTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime

/** Home shows all configured reminders in two tabs; a notification opens its
 * persisted batch, independently of collection filters and sorting. */
@Composable
internal fun RemindersScreen(runtime: ReminderRuntime, batchId: String?, onBack: () -> Unit,
    onOpenCard: (String, String, Map<String, String>, Map<String, Set<String>>) -> Unit,
    includeHidden: Boolean = false) {
    var inactive by rememberSaveable(batchId) { mutableStateOf(false) }
    val changed by runtime.changes.collectAsState()
    var localRefresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var activationFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val result by produceState<Result<ReminderView>?>(null, runtime, batchId, changed, localRefresh) {
        value = try { Result.success(runtime.view(batchId)) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }
    val view = result?.getOrNull()
    val colors = RatingListTokens.colors
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        ScreenTopBar(stringResource(R.string.reminders_title), onBack)
        if (batchId == null) SegmentedControl(stringResource(R.string.reminder_upcoming), stringResource(R.string.reminder_inactive),
            inactive, { inactive = it }, Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            firstModifier = Modifier.testTag("remindersUpcoming"), secondModifier = Modifier.testTag("remindersInactive"))
        if (view == null) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                if (result == null) CircularProgressIndicator() else Text(stringResource(R.string.database_read_error))
            }
        } else {
            val available = view.entries.filter { includeHidden || !it.row.snapshot.collection.hidden }
            val visible = available.filter { batchId != null || (it.reason != null) == inactive }
                .sortedWith(compareBy<ReminderDisplay> { it.time ?: Long.MAX_VALUE }
                    .thenBy { it.row.snapshot.collection.creationOrder }.thenBy { it.row.card.id }.thenBy { it.row.field.position })
            // LinkedHashMap retains the displayed card order even across collections.
            val session = visible.filterNot { it.row.snapshot.collection.archived }
                .associate { it.row.card.id to it.row.snapshot.collection.id }
            val fieldsByCard = visible.filter { it.row.card.id in session }
                .groupBy { it.row.card.id }.mapValues { (_, rows) -> rows.map { it.row.field.id }.toSet() }
            val groups = visible.groupBy { it.time }.entries.toList()
            val pendingActivation = available.any { it.reason == ReminderInactiveReason.NEEDS_ACTIVATION }
            val missingPermission = available.any { it.reason == ReminderInactiveReason.PERMISSIONS }
            if (batchId == null && (pendingActivation || missingPermission)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (pendingActivation) RatingListButton(stringResource(R.string.reminder_activate), {
                        busy = true
                        scope.launch {
                            try { runtime.activate() }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { activationFailed = true; localRefresh++ }
                            finally { busy = false }
                        }
                    }, Modifier.fillMaxWidth(), enabled = !busy)
                    if (missingPermission) RatingListButton(stringResource(R.string.reminder_permissions), runtime::offerAccess, Modifier.fillMaxWidth())
                }
            }
            if (visible.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(if (batchId != null) R.string.reminder_batch_empty else if (inactive) R.string.reminder_no_inactive else R.string.reminder_no_upcoming), color = colors.muted)
            } else RatingListLazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                groups.forEach { (time, entries) ->
                    if (time != null) item(key = "time-$time") {
                        Text(reminderTimeLabel(Instant.ofEpochMilli(time)), style = MaterialTheme.typography.titleMedium,
                            color = colors.text, modifier = Modifier.padding(vertical = 4.dp))
                    }
                    val cards = entries.groupBy { it.row.card.id }.values.toList()
                    items(cards, key = { "${time ?: "inactive"}-${it.first().row.card.id}" }) { cardEntries ->
                        val row = cardEntries.first().row
                        val archived = row.snapshot.collection.archived
                        ReminderCard(cardEntries, if (archived) null else {
                            { onOpenCard(row.snapshot.collection.id, row.card.id, session,
                                fieldsByCard + (row.card.id to cardEntries.map { it.row.field.id }.toSet())) }
                        })
                    }
                }
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
    if (activationFailed) androidx.compose.material3.AlertDialog(onDismissRequest = { activationFailed = false },
        title = { Text(stringResource(R.string.reminders_title)) }, text = { Text(stringResource(R.string.reminder_activation_failed)) },
        confirmButton = { RatingListDialogButton({ activationFailed = false }) { Text(stringResource(R.string.action_close)) } })
}

@Composable
private fun ReminderCard(entries: List<ReminderDisplay>, onClick: (() -> Unit)?) {
    val row = entries.first().row
    val snapshot = row.snapshot
    val card = row.card
    val values = remember(snapshot, card.id) { snapshot.cardDraft(card.id) }
    val primary = snapshot.primaryField()
    val secondary = snapshot.activeFields().firstOrNull { it.id == snapshot.collection.secondaryFieldId }
    val now = remember(snapshot) { LocalDateTime.now() }
    val primaryRaw = values[primary.id].orEmpty()
    val secondaryRaw = secondary?.let { values[it.id] }.orEmpty()
    val colors = RatingListTokens.colors
    RatingListCard(Modifier.fillMaxWidth().testTag("reminderCard-${card.id}"), onClick = onClick, muted = onClick == null) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(snapshot.collection.name, style = MaterialTheme.typography.bodySmall, color = colors.muted)
            CardPreviewContent(card.id, previewValue(primary, primaryRaw, snapshot.choiceOptions, now).ifBlank { "-" },
                secondary?.let { previewValue(it, secondaryRaw, snapshot.choiceOptions, now) }.orEmpty(), "",
                secondaryIsNotepad = secondary?.type == FieldType.LONG_TEXT.name, muted = onClick == null,
                primaryImages = if (primary.type == FieldType.IMAGES.name) ImageValues.decode(primaryRaw) else emptyList(),
                secondaryImages = if (secondary?.type == FieldType.IMAGES.name) ImageValues.decode(secondaryRaw) else emptyList())
            entries.forEach { display ->
                val r = display.row
                Text("${r.field.name}: ${cardValueDisplay(r.field, r.date.encode(), snapshot.choiceOptions)}",
                    style = MaterialTheme.typography.bodyMedium)
                display.reason?.let { reason ->
                    Text(stringResource(when (reason) {
                        ReminderInactiveReason.DISABLED -> R.string.reminder_disabled
                        ReminderInactiveReason.ARCHIVED -> R.string.reminder_archived
                        ReminderInactiveReason.NEEDS_ACTIVATION -> R.string.reminder_awaiting_activation
                        ReminderInactiveReason.PERMISSIONS -> R.string.reminder_permissions_missing
                        ReminderInactiveReason.INVALID_DATE -> R.string.reminder_invalid_date
                        ReminderInactiveReason.COMPLETED_OR_PAST -> R.string.reminder_no_future
                        ReminderInactiveReason.SCHEDULING_FAILED -> R.string.reminder_scheduling_failed
                    }), color = colors.muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

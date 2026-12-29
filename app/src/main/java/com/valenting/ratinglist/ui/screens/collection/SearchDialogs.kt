package com.valenting.ratinglist.ui.screens.collection

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.domain.*
import com.valenting.ratinglist.ui.components.*
import com.valenting.ratinglist.ui.localization.LocalUse24HourClock
import com.valenting.ratinglist.ui.screens.card.*
import com.valenting.ratinglist.ui.screens.template.labelResource
import com.valenting.ratinglist.ui.theme.RatingListTokens
import java.time.LocalDateTime

@Composable
internal fun fieldSearchLabel(field: FieldEntity, fields: List<FieldEntity>): String =
    if (fields.count { it.nameKey == field.nameKey } > 1)
        stringResource(R.string.duplicate_field_item, field.position + 1, field.name, stringResource(FieldType.valueOf(field.type).labelResource()))
    else field.name

@Composable
private fun dateLabel(value: PartialDate): String = DateDisplay.format(value,
    LocalResources.current.configuration.locales[0], LocalUse24HourClock.current, stringResource(R.string.date_component_day))

@Composable
private fun durationLabel(value: StandaloneDuration): String = standaloneDurationLabel(value, LocalResources.current)

@Composable
private fun dateSearchSummary(search: DateSearch): String {
    val locale = LocalResources.current.configuration.locales[0]
    val clock = LocalUse24HourClock.current
    val parts = mutableListOf<String>()
    DateComponent.entries.forEach { part -> search.components[part.ordinal]?.let {
        parts.add(stringResource(part.labelResource()) + ": " + part.valueLabel(it, locale, clock))
    } }
    search.lower?.let { parts.add(stringResource(R.string.search_from) + ": " + dateLabel(it)) }
    search.upper?.let { parts.add(stringResource(R.string.search_to) + ": " + dateLabel(it)) }
    return parts.joinToString("; ")
}

@Composable
private fun durationSearchSummary(s: DurationSearch): String = if (s.exact) s.lower?.let { durationLabel(it) }.orEmpty()
    else listOfNotNull(s.lower?.let { stringResource(R.string.search_from) + ": " + durationLabel(it) },
        s.upper?.let { stringResource(R.string.search_to) + ": " + durationLabel(it) }).joinToString("; ")

@Composable
internal fun searchSummary(criterion: SearchCriterion?, snapshot: CollectionSnapshot): String {
    if (criterion == null || !criterion.active) return stringResource(R.string.action_select_value)
    return when (criterion) {
        is SearchCriterion.Images -> stringResource(if (criterion.populated) R.string.image_search_present else R.string.image_search_absent)
        is SearchCriterion.Text -> criterion.text
        is SearchCriterion.Number -> with(criterion.range) {
            if (lower != null && upper != null && lower.compareMagnitude(upper) == 0) lower.toPlainString()
            else listOfNotNull(lower?.let { stringResource(R.string.search_from) + ": " + it.toPlainString() },
                upper?.let { stringResource(R.string.search_to) + ": " + it.toPlainString() }).joinToString("; ")
        }
        is SearchCriterion.Date -> dateSearchSummary(criterion.search)
        is SearchCriterion.Duration -> durationSearchSummary(criterion.search)
        is SearchCriterion.Period -> with(criterion.search) {
            val parts = mutableListOf<String>()
            query?.let { parts.add(stringResource(relation.label()) + ": " + periodLabel(it,
                LocalResources.current.configuration.locales[0], LocalUse24HourClock.current,
                stringResource(R.string.date_component_day), stringResource(R.string.period_present))) }
            if (start.active) parts.add(stringResource(R.string.period_start) + ": " + dateSearchSummary(start))
            if (end.active) parts.add(stringResource(R.string.period_end) + ": " + dateSearchSummary(end))
            if (presentOnly) parts.add(stringResource(R.string.period_present))
            if (duration.active) parts.add(stringResource(R.string.search_duration) + ": " + durationSearchSummary(duration))
            parts.joinToString("; ")
        }
        is SearchCriterion.Choices -> snapshot.choiceOptions.filter { it.id in criterion.ids }.sortedBy { it.position }.joinToString(", ") { it.label }
        is SearchCriterion.Tags -> stringResource(if (criterion.all) R.string.tag_filter_all_short else R.string.tag_filter_any_short) + ": " + criterion.keys.sortedBy(::browseTextKey).joinToString(", ")
    }
}

@Composable
internal fun SearchSelectRow(label: String, value: String, filled: Boolean, tag: String,
    onSelect: () -> Unit, onClear: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        RatingListButton(if (label.isBlank()) value else if (value.isBlank()) label else "$label\n$value", onSelect,
            Modifier.weight(1f).testTag(tag), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp), maxLines = 3)
        RatingListSquareButton(onClear, Modifier.testTag("clear-$tag"), enabled = filled) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.action_clear_value))
        }
    }
}

/** A bounded scrollable dialog with fixed actions, shared by staged search forms. */
@Composable
private fun SearchForm(title: String, onClose: () -> Unit, onConfirm: () -> Unit,
    valid: Boolean = true, tag: String = "searchForm", showConfirm: Boolean = true,
    content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    AlertDialog(onDismissRequest = onClose, title = { Text(title) }, text = {
        Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).testTag(tag)
            .scrollDirectionHints(scroll).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
            if (!valid) Text(stringResource(R.string.search_invalid), color = RatingListTokens.colors.duplicate)
        }
    }, confirmButton = {
        if (showConfirm) RatingListDialogButton(onConfirm, Modifier.testTag("confirm-$tag"), enabled = valid) {
            Text(stringResource(R.string.action_confirm))
        }
    }, dismissButton = {
        RatingListDialogButton(onClose, Modifier.testTag("cancel-$tag")) { Text(stringResource(R.string.action_cancel)) }
    })
}

@Composable
internal fun AdvancedSearchDialog(snapshot: CollectionSnapshot, initial: Map<String, SearchCriterion>,
    onClose: () -> Unit, onConfirm: (Map<String, SearchCriterion>) -> Unit) {
    var token by rememberSaveable(snapshot.collection.id) { mutableStateOf(SearchCodec.encode(initial)) }
    // Blank intermediate text is stored in the visible input only until it becomes active.
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val criteria = remember(token) { SearchCodec.decode(token) }
    val fields = snapshot.activeFields()
    fun apply(id: String, value: SearchCriterion?) {
        token = SearchCodec.encode(if (value?.active == true) criteria + (id to value) else criteria - id)
    }
    val field = fields.firstOrNull { it.id == editing }
    if (field != null) {
        FieldSearchDialog(snapshot, field, criteria[field.id], onClose = { editing = null }, onConfirm = { value ->
            apply(field.id, value); editing = null
        })
        return
    }
    SearchForm(stringResource(R.string.search_advanced), onClose, { onConfirm(criteria) }, tag = "advancedSearch") {
        for (f in fields) {
            val criterion = criteria[f.id]
            val type = FieldType.valueOf(f.type)
            val label = fieldSearchLabel(f, fields)
            if (type == FieldType.TEXT || type == FieldType.LONG_TEXT) {
                // Preserve intermediate spaces while editing a multiword query.
                var text by rememberSaveable(f.id, editing) { mutableStateOf((criterion as? SearchCriterion.Text)?.text.orEmpty()) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    CompactSearchInput(text, { text = it; apply(f.id, SearchCriterion.Text(it)) },
                        Modifier.weight(1f).testTag("advancedText-${f.id}"), label = label)
                    RatingListSquareButton({ text = ""; apply(f.id, null) },
                        Modifier.testTag("clear-advancedText-${f.id}"), enabled = text.isNotEmpty()) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.search_clear))
                    }
                }
            } else {
                val summary = if (criterion?.active == true) searchSummary(criterion, snapshot) else ""
                SearchSelectRow(label, summary, criterion != null,
                    "advancedField-${f.id}", { editing = f.id }, { apply(f.id, null) })
            }
        }
    }
}

@Composable
internal fun FieldSearchDialog(snapshot: CollectionSnapshot, field: FieldEntity, initial: SearchCriterion?,
    onClose: () -> Unit, onConfirm: (SearchCriterion?) -> Unit) {
    val title = fieldSearchLabel(field, snapshot.activeFields())
    when (FieldType.valueOf(field.type)) {
        FieldType.NUMBER -> NumberSearchDialog(title, (initial as? SearchCriterion.Number)?.range ?: NumberSearch(), onClose) { onConfirm(SearchCriterion.Number(it)) }
        FieldType.DATE -> DateSearchDialog(title, (initial as? SearchCriterion.Date)?.search ?: DateSearch(), onClose) { onConfirm(SearchCriterion.Date(it)) }
        FieldType.PERIOD -> PeriodSearchDialog(title, (initial as? SearchCriterion.Period)?.search ?: PeriodSearch(), onClose) { onConfirm(SearchCriterion.Period(it)) }
        FieldType.DURATION -> DurationSearchDialog(title, (initial as? SearchCriterion.Duration)?.search ?: DurationSearch(), onClose) { onConfirm(SearchCriterion.Duration(it)) }
        FieldType.CHOICE, FieldType.TAGS -> LabelsSearchDialog(snapshot, field, initial, title, onClose, onConfirm)
        FieldType.IMAGES -> {
            var selected by rememberSaveable { mutableStateOf((initial as? SearchCriterion.Images)?.populated) }
            SearchForm(title, onClose, { onConfirm(selected?.let { SearchCriterion.Images(it) }) }, tag = "imageSearch") {
                for (value in listOf<Boolean?>(null, true, false)) {
                    val label = when (value) {
                        true -> R.string.image_search_present
                        false -> R.string.image_search_absent
                        null -> R.string.image_search_any
                    }
                    ChoiceRow(stringResource(label), selected == value, true) { selected = value }
                }
            }
        }
        else -> error("Expected a structured search field")
    }
}

@Composable
private fun SearchModeRow(exact: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (value in listOf(true, false)) Row(Modifier.weight(1f).heightIn(min = 48.dp)
            .selectable(exact == value, role = Role.RadioButton, onClick = { onChange(value) })
            .testTag(if (value) "searchExact" else "searchRange"), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(exact == value, onClick = null)
            Text(stringResource(if (value) R.string.search_exact else R.string.search_range))
        }
    }
}

@Composable
private fun NumberSearchDialog(title: String, initial: NumberSearch, onClose: () -> Unit, onConfirm: (NumberSearch) -> Unit) {
    var exact by rememberSaveable { mutableStateOf(!initial.active || initial.lower != null && initial.upper != null && initial.lower.compareMagnitude(initial.upper) == 0) }
    var lower by rememberSaveable { mutableStateOf(initial.lower?.toPlainString().orEmpty()) }
    var upper by rememberSaveable { mutableStateOf(initial.upper?.toPlainString().orEmpty()) }
    val candidate = runCatching {
        val lo = lower.takeIf { it.isNotBlank() }?.let(NumberValues::parseEntry)
        NumberSearch(lo, if (exact) lo else upper.takeIf { it.isNotBlank() }?.let(NumberValues::parseEntry))
    }.getOrNull()
    SearchForm(title, onClose, { candidate?.let(onConfirm) }, candidate != null, "numberSearch") {
        SearchModeRow(exact) { exact = it }
        CompactSearchInput(lower, { lower = it }, Modifier.fillMaxWidth().testTag("numberSearchLower"),
            label = stringResource(if (exact) R.string.search_exact else R.string.search_from))
        if (!exact) CompactSearchInput(upper, { upper = it }, Modifier.fillMaxWidth().testTag("numberSearchUpper"),
            label = stringResource(R.string.search_to))
    }
}

@Composable
private fun LabelsSearchDialog(snapshot: CollectionSnapshot, field: FieldEntity, initial: SearchCriterion?, title: String,
    onClose: () -> Unit, onConfirm: (SearchCriterion) -> Unit) {
    val isTags = field.type == FieldType.TAGS.name
    val labels = if (isTags) snapshot.tagVocabulary(field.id).map { TagValues.key(it) to it }
        else snapshot.choiceOptions.filter { it.fieldId == field.id }.sortedBy { it.position }.map { it.id to it.label }
    var selected by rememberSaveable { mutableStateOf(ArrayList(when (initial) {
        is SearchCriterion.Choices -> initial.ids.toList()
        is SearchCriterion.Tags -> initial.keys.toList()
        else -> emptyList()
    })) }
    var all by rememberSaveable { mutableStateOf((initial as? SearchCriterion.Tags)?.all ?: false) }
    var query by rememberSaveable { mutableStateOf("") }
    val colors = RatingListTokens.colors
    AlertDialog(onDismissRequest = onClose, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (isTags) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (mode in listOf(false, true)) Row(Modifier.weight(1f).heightIn(min = 48.dp)
                        .selectable(all == mode, role = Role.RadioButton, onClick = { all = mode })
                        .testTag(if (mode) "tagFilterAll" else "tagFilterAny"), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(all == mode, onClick = null)
                        Text(stringResource(if (mode) R.string.tag_filter_all_short else R.string.tag_filter_any_short))
                    }
                }
                Text(stringResource(if (all) R.string.tag_filter_all_instructions else R.string.tag_filter_instructions), style = MaterialTheme.typography.bodySmall)
            }
            CompactSearchInput(query, { query = it }, Modifier.fillMaxWidth().testTag("labelSearch"),
                hint = stringResource(R.string.search_hint))
            RatingListLazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 260.dp).testTag(if (isTags) "tagFilterOptions" else "choiceSearchOptions")) {
                val visible = if (isTags && query.isNotBlank()) {
                    val suggested = TagValues.suggestions(query, labels.map { it.second })
                    suggested.map { TagValues.key(it) to it }
                } else labels.filter { browseTextKey(query.trim()) in browseTextKey(it.second) }
                items(visible, key = { it.first }) { (id, label) ->
                    val checked = id in selected
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox,
                        onValueChange = { value -> selected = ArrayList(if (value) selected + id else selected - id) })
                        .testTag(if (isTags) "tagFilterOption-$id" else "choiceSearchOption-$id"), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = colors.dialogAction))
                        Text(label, Modifier.weight(1f).padding(horizontal = 8.dp), color = colors.text)
                    }
                }
            }
        }
    }, confirmButton = { RatingListDialogButton({ onConfirm(if (isTags) SearchCriterion.Tags(selected.toSet(), all) else SearchCriterion.Choices(selected.toSet())) },
        Modifier.testTag(if (isTags) "applyTagFilter" else "applyChoiceSearch")) { Text(stringResource(R.string.action_confirm)) } },
        dismissButton = { RatingListDialogButton(onClose) { Text(stringResource(R.string.action_cancel)) } })
}

@Composable
private fun DateSearchDialog(title: String, initial: DateSearch, onClose: () -> Unit, onConfirm: (DateSearch) -> Unit) {
    var components by rememberSaveable { mutableStateOf(ArrayList(initial.components.map { it?.toString().orEmpty() })) }
    var low by rememberSaveable { mutableStateOf(initial.lower?.encode().orEmpty()) }
    var high by rememberSaveable { mutableStateOf(initial.upper?.encode().orEmpty()) }
    var selecting by rememberSaveable { mutableStateOf<String?>(null) }
    val lower = low.takeIf(String::isNotEmpty)?.let(PartialDate::decode)
    val upper = high.takeIf(String::isNotEmpty)?.let(PartialDate::decode)
    val candidate = runCatching { DateSearch(components.map { it.takeIf(String::isNotEmpty)?.toBigInteger() }, lower, upper) }.getOrNull()
    val component = DateComponent.entries.firstOrNull { it.name == selecting }
    if (component != null) {
        val saved = components[component.ordinal].takeIf(String::isNotEmpty)?.let { PartialDate.startingAt(component, it.toBigInteger()) }
        DateComponentDialog(saved, component, { LocalDateTime.now() }, onClose = { selecting = null }, onSelect = { value ->
            components = ArrayList(components.toMutableList().apply { set(component.ordinal, value.toString()) }); selecting = null
        }); return
    }
    if (selecting == "lower" || selecting == "upper") {
        val isLower = selecting == "lower"
        DateEntryDialog(stringResource(if (isLower) R.string.search_from else R.string.search_to), if (isLower) lower else upper,
            "search-date", if (isLower) 0 else 1, autoAdvance = false, onClose = { selecting = null }, onConfirm = { date ->
                if (isLower) low = date?.encode().orEmpty() else high = date?.encode().orEmpty(); selecting = null
            }); return
    }
    val locale = LocalResources.current.configuration.locales[0]
    val clock = LocalUse24HourClock.current
    SearchForm(title, onClose, { candidate?.let(onConfirm) }, candidate != null, "dateSearch") {
        Text(stringResource(R.string.search_date_components), style = MaterialTheme.typography.titleSmall)
        for (part in DateComponent.entries) {
            val value = components[part.ordinal].takeIf(String::isNotEmpty)?.toBigInteger()
            SearchSelectRow(stringResource(part.labelResource()), value?.let { part.valueLabel(it, locale, clock) } ?: "-", value != null,
                "dateSearch-${part.name}", { selecting = part.name }, { components = ArrayList(components.toMutableList().apply { set(part.ordinal, "") }) })
        }
        Text(stringResource(R.string.search_range), style = MaterialTheme.typography.titleSmall)
        SearchSelectRow(stringResource(R.string.search_from), lower?.let { dateLabel(it) } ?: "-", lower != null, "dateSearchLower", { selecting = "lower" }, { low = "" })
        SearchSelectRow(stringResource(R.string.search_to), upper?.let { dateLabel(it) } ?: "-", upper != null, "dateSearchUpper", { selecting = "upper" }, { high = "" })
    }
}

@Composable
private fun DurationSearchDialog(title: String, initial: DurationSearch, onClose: () -> Unit, onConfirm: (DurationSearch) -> Unit) {
    var exact by rememberSaveable { mutableStateOf(initial.exact || !initial.active) }
    var low by rememberSaveable { mutableStateOf(initial.lower?.encode().orEmpty()) }
    var high by rememberSaveable { mutableStateOf(initial.upper?.encode().orEmpty()) }
    var selecting by rememberSaveable { mutableStateOf<String?>(null) }
    val lower = low.takeIf(String::isNotEmpty)?.let(StandaloneDuration::decode)
    val upper = high.takeIf(String::isNotEmpty)?.let(StandaloneDuration::decode)
    val candidate = runCatching { if (exact) DurationSearch(lower, exact = lower != null) else DurationSearch(lower, upper) }.getOrNull()
    if (selecting != null) {
        val isLower = selecting == "lower"
        DurationEntryDialog(stringResource(if (exact) R.string.search_exact else if (isLower) R.string.search_from else R.string.search_to),
            if (isLower) lower else upper, "search-duration", if (isLower) 0 else 1, onClose = { selecting = null }, onConfirm = {
                if (isLower) low = it?.encode().orEmpty() else high = it?.encode().orEmpty(); selecting = null
            }); return
    }
    SearchForm(title, onClose, { candidate?.let(onConfirm) }, candidate != null, "durationSearch") {
        SearchModeRow(exact) { exact = it }
        SearchSelectRow(stringResource(if (exact) R.string.search_exact else R.string.search_from), lower?.let { durationLabel(it) } ?: "-", lower != null, "durationSearchLower", { selecting = "lower" }, { low = "" })
        if (!exact) SearchSelectRow(stringResource(R.string.search_to), upper?.let { durationLabel(it) } ?: "-", upper != null, "durationSearchUpper", { selecting = "upper" }, { high = "" })
    }
}

private fun PeriodRelation.label(): Int = when (this) {
    PeriodRelation.INSIDE -> R.string.period_search_inside
    PeriodRelation.CONTAINS -> R.string.period_search_contains
    PeriodRelation.OVERLAPS -> R.string.period_search_overlaps
    PeriodRelation.STARTS_WITHIN -> R.string.period_search_starts
    PeriodRelation.ENDS_WITHIN -> R.string.period_search_ends
}

@Composable
private fun PeriodSearchDialog(title: String, initial: PeriodSearch, onClose: () -> Unit, onConfirm: (PeriodSearch) -> Unit) {
    var token by rememberSaveable { mutableStateOf(SearchCodec.encodeCriterion(SearchCriterion.Period(initial))) }
    var selecting by rememberSaveable { mutableStateOf<String?>(null) }
    val s = (SearchCodec.decodeCriterion(token) as SearchCriterion.Period).search
    fun update(next: PeriodSearch) { token = SearchCodec.encodeCriterion(SearchCriterion.Period(next)); selecting = null }
    when (selecting) {
        "query" -> { PeriodEntryDialog(stringResource(R.string.period_search_interval), s.query, "search-period", 0,
            autoAdvance = false, onClose = { selecting = null }, onConfirm = { update(s.copy(query = it)) }); return }
        "start", "end" -> {
            val start = selecting == "start"
            DateSearchDialog(stringResource(if (start) R.string.period_start else R.string.period_end), if (start) s.start else s.end,
                onClose = { selecting = null }, onConfirm = { update(if (start) s.copy(start = it) else s.copy(end = it)) }); return
        }
        "duration" -> { DurationSearchDialog(stringResource(R.string.search_duration), s.duration, { selecting = null }) { update(s.copy(duration = it)) }; return }
    }
    SearchForm(title, onClose, { onConfirm(s) }, tag = "periodSearch") {
        val value = s.query?.let { periodLabel(it, LocalResources.current.configuration.locales[0], LocalUse24HourClock.current,
            stringResource(R.string.date_component_day), stringResource(R.string.period_present)) } ?: "-"
        SearchSelectRow(stringResource(R.string.period_search_interval), value, s.query != null, "periodSearchInterval", { selecting = "query" }, { update(s.copy(query = null)) })
        if (s.query != null) {
            Text(stringResource(R.string.period_search_relationship), style = MaterialTheme.typography.titleSmall)
            for (relation in PeriodRelation.entries) SearchRadio(stringResource(relation.label()), s.relation == relation, "periodRelation-${relation.name}") { update(s.copy(relation = relation)) }
        }
        SearchSelectRow(stringResource(R.string.period_start), dateSearchSummary(s.start).ifEmpty { "-" }, s.start.active, "periodSearchStart", { selecting = "start" }, { update(s.copy(start = DateSearch())) })
        SearchSelectRow(stringResource(R.string.period_end), dateSearchSummary(s.end).ifEmpty { "-" }, s.end.active, "periodSearchEnd", { selecting = "end" }, { update(s.copy(end = DateSearch())) })
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(s.presentOnly, role = Role.Checkbox, onValueChange = { update(s.copy(presentOnly = it)) })
            .testTag("periodSearchPresent"), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(s.presentOnly, onCheckedChange = null); Text(stringResource(R.string.period_search_present_only))
        }
        SearchSelectRow(stringResource(R.string.search_duration), durationSearchSummary(s.duration).ifEmpty { "-" }, s.duration.active, "periodSearchDuration", { selecting = "duration" }, { update(s.copy(duration = DurationSearch())) })
    }
}

@Composable
internal fun SearchRadio(label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, onClick = onClick).testTag(tag),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = RatingListTokens.colors.dialogAction))
        Text(label, Modifier.weight(1f).padding(horizontal = 8.dp))
    }
}

@Composable
internal fun SortStrategyDialog(type: FieldType, initial: SortOptions, onClose: () -> Unit, onConfirm: (SortOptions) -> Unit) {
    var token by rememberSaveable { mutableStateOf(initial.encode()) }
    val options = SortOptions.decode(type, token)
    val multipleGroups = type == FieldType.PERIOD
    SearchForm(stringResource(R.string.sort_strategy), onClose, { onConfirm(options) },
        tag = "sortStrategy", showConfirm = multipleGroups) {
        if (type == FieldType.PERIOD) {
            Text(stringResource(R.string.sort_compare_by), style = MaterialTheme.typography.titleSmall)
            for (axis in PeriodAxis.entries) SearchRadio(stringResource(when (axis) {
                PeriodAxis.START -> R.string.period_start; PeriodAxis.END -> R.string.period_end; PeriodAxis.DURATION -> R.string.search_duration
            }), options.axis == axis, "sortAxis-${axis.name}") { token = options.copy(axis = axis).encode() }
            HorizontalDivider()
        }
        for (entry in SortOptions.entries(type)) {
            val chronological = type == FieldType.DATE || type == FieldType.PERIOD && options.axis != PeriodAxis.DURATION
            val duration = type == FieldType.DURATION || type == FieldType.PERIOD && options.axis == PeriodAxis.DURATION
            val label = when (entry) {
                EntryOrder.FIRST -> R.string.sort_first
                EntryOrder.LAST -> R.string.sort_last
                EntryOrder.ALPHABETICAL -> R.string.sort_alphabetical
                EntryOrder.FUTURE -> R.string.sort_future
                EntryOrder.PAST -> R.string.sort_past
                EntryOrder.MINIMUM -> if (chronological) R.string.sort_earliest else if (duration) R.string.sort_shortest else R.string.sort_lowest
                EntryOrder.MAXIMUM -> if (chronological) R.string.sort_latest else if (duration) R.string.sort_longest else R.string.sort_highest
            }
            SearchRadio(stringResource(label), options.entry == entry, "sortEntry-${entry.name}") {
                val next = options.copy(entry = entry)
                if (multipleGroups) token = next.encode() else onConfirm(next)
            }
        }
    }
}

package com.valenting.ratinglist.data.backup

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.CollectionRules as Rules
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import com.valenting.ratinglist.domain.PartialDate
import com.valenting.ratinglist.domain.StandaloneDuration
import com.valenting.ratinglist.domain.PartialPeriod
import com.valenting.ratinglist.domain.TagValues
import com.valenting.ratinglist.domain.NumberValues
import java.util.UUID
import com.valenting.ratinglist.domain.ADDED_SORT
import com.valenting.ratinglist.domain.SortOptions
import com.valenting.ratinglist.domain.SearchCodec

/** Portable representation, independent of the Room schema version. */
data class ProfileBackup(val preferences: AppPreferences, val collections: List<CollectionSnapshot>,
    val metadata: ProfileBackupMetadata? = null) {
    val hasEditedContent: Boolean get() = metadata?.let { it.contentHash != ProfileContent.fingerprint(collections) } ?: false
    val configuredReminderCount: Int get() = collections.sumOf { s -> s.values.sumOf { row ->
        row.dateEntryMetadata?.let { DateEntryMetadataCodec.decode(it).count { e -> e.reminder != null } } ?: 0
    } }
    val enabledReminderCount: Int get() = collections.sumOf { s -> s.values.sumOf { row ->
        row.dateEntryMetadata?.let { DateEntryMetadataCodec.decode(it).count { e -> e.reminder?.enabled == true } } ?: 0
    } }
    val cardCount: Int get() = collections.sumOf { it.cards.size }
    val archivedCount: Int get() = collections.count { it.collection.archived }
    val imageHashes: Set<String> get() = collections.flatMap { snapshot ->
        val imageFields = snapshot.fields.filter { it.type == FieldType.IMAGES.name }.map { it.id }.toSet()
        snapshot.values.filter { it.fieldId in imageFields }.flatMap { com.valenting.ratinglist.domain.ImageValues.decode(requireNotNull(it.textValue)) }
    }.toSet()
}

object ProfileBackupValidation {
    private fun validId(id: String) = require(UUID.fromString(id).toString() == id) { "Invalid ID" }
    private fun name(name: String, key: String) {
        require(Rules.name(name) == name && Rules.nameKey(name) == key) { "Invalid name" }
    }
    private fun <T> unique(values: List<T>) = require(values.size == values.toSet().size) { "Duplicate entry" }

    fun validate(profile: ProfileBackup) {
        require(!profile.preferences.readFailed)
        val all = profile.collections
        unique(all.map { it.collection.id })
        unique(all.map { it.collection.creationOrder })
        unique(all.flatMap { it.fields }.map { it.id })
        unique(all.flatMap { it.cards }.map { it.id })
        unique(all.flatMap { it.choiceOptions }.map { it.id })
        unique(all.flatMap { it.values }.flatMap { row -> row.dateEntryMetadata?.let(DateEntryMetadataCodec::decode).orEmpty() }.map { it.id })
        all.forEach(::validateCollection)
    }

    private fun validateCollection(s: CollectionSnapshot) {
        val c = s.collection
        validId(c.id); name(c.name, c.nameKey)
        require(c.creationOrder > 0 && c.creationOrder < Long.MAX_VALUE)
        val fields = s.fields.associateBy { it.id }
        val cards = s.cards.associateBy { it.id }
        val options = s.choiceOptions.associateBy { it.id }
        val scales = s.choiceOptions.groupBy { it.fieldId }
        val primary = s.fields.singleOrNull { it.isPrimary } ?: error("Missing or duplicate primary field")
        require(!primary.archived && primary.sortable && FieldType.valueOf(primary.type) in FieldType.selectable)
        require(primary.position == 0 && s.fields.none { !it.isPrimary && it.position == 0 })
        s.fields.forEach { f ->
            validId(f.id); name(f.name, f.nameKey)
            require(f.collectionId == c.id && f.position >= 0)
            val type = FieldType.valueOf(f.type)
            require(type in FieldType.selectable)
            val scale = scales[f.id].orEmpty()
            require((type == FieldType.CHOICE) == scale.isNotEmpty())
            unique(scale.map { it.labelKey }); require(scale.map { it.position }.sorted() == scale.indices.toList())
        }
        s.cards.forEach { k ->
            validId(k.id); require(k.collectionId == c.id)
        }
        s.choiceOptions.forEach { o ->
            validId(o.id); name(o.label, o.labelKey); require(o.label != "-")
            require(fields[o.fieldId]?.type == FieldType.CHOICE.name && o.position >= 0)
        }
        val sort = c.sortFieldId?.takeUnless { it == ADDED_SORT }?.let { requireNotNull(fields[it]).also { f -> require(!f.archived && f.sortable) } }
        val sortType = if (c.sortFieldId == ADDED_SORT) FieldType.TEXT else FieldType.valueOf((sort ?: primary).type)
        require(SortOptions.token(sortType, SortOptions.decode(sortType, c.sortStrategy)) == c.sortStrategy)
        c.searchCriteria?.let { token ->
            require(c.sortChoiceId == null && c.sortTagKeys == null)
            val criteria = SearchCodec.decode(token)
            require(s.sanitizedSearch(criteria) == criteria) { "Invalid search references" }
        }
        c.secondaryFieldId?.let { requireNotNull(fields[it]).also { f -> require(!f.archived && !f.isPrimary) } }
        c.sortChoiceId?.let { require(sort?.type == FieldType.CHOICE.name && options[it]?.fieldId == sort.id) }
        require(s.values.map { it.cardId }.toSet() == cards.keys) { "Every card must contain at least one value" }
        unique(s.values.map { it.cardId to it.fieldId })
        s.values.forEach { v ->
            val f = requireNotNull(fields[v.fieldId])
            require(v.collectionId == c.id && cards.containsKey(v.cardId))
            // Reject mixed columns and invalid payloads rather than silently dropping data.
            val empty = FieldValueEntity(v.cardId, v.fieldId, c.id)
            val expected = when (FieldType.valueOf(f.type)) {
                FieldType.TEXT, FieldType.LONG_TEXT -> {
                    val text = requireNotNull(v.textValue)
                    require(text.isNotBlank())
                    if (f.type == FieldType.TEXT.name) require('\n' !in text && '\r' !in text)
                    empty.copy(textValue = text)
                }
                FieldType.NUMBER -> {
                    val n = requireNotNull(v.numberValue)
                    require(NumberValues.decode(n).isNotEmpty())
                    empty.copy(numberValue = n)
                }
                FieldType.YEAR -> empty.copy(firstYear = Rules.year(requireNotNull(v.firstYear)))
                FieldType.MONTH_YEAR -> {
                    val m = requireNotNull(v.textValue)
                    require(m.matches(Regex("[0-9]{4}-[0-9]{2}")))
                    require(Rules.encodeMonthYear(m.substringBefore('-').toInt(), m.substringAfter('-').toInt()) == m)
                    empty.copy(textValue = m)
                }
                FieldType.YEARS -> {
                    val years = requireNotNull(v.textValue)
                    require(Rules.decodeYears(years).isNotEmpty()); empty.copy(textValue = years)
                }
                FieldType.DATE, FieldType.DATES -> {
                    val raw = requireNotNull(v.textValue)
                    val dates = PartialDate.decodeList(raw)
                    require(dates.isNotEmpty())
                    val metadata = DateEntryMetadataCodec.forDates(dates, v.dateEntryMetadata)
                    require(metadata.none { it.activation != null }) { "Device activation is not portable" }
                    empty.copy(textValue = raw, dateEntryMetadata = v.dateEntryMetadata)
                }
                FieldType.PERIOD, FieldType.PERIODS -> {
                    val raw = requireNotNull(v.textValue)
                    require(PartialPeriod.decodeList(raw).isNotEmpty()); empty.copy(textValue = raw)
                }
                FieldType.DURATION -> {
                    val raw = requireNotNull(v.textValue)
                    require(StandaloneDuration.decodeList(raw).isNotEmpty()); empty.copy(textValue = raw)
                }
                FieldType.YEAR_PERIOD -> {
                    val first = Rules.year(requireNotNull(v.firstYear)); val latest = Rules.year(requireNotNull(v.latestYear))
                    require(latest >= first); empty.copy(firstYear = first, latestYear = latest)
                }
                FieldType.IMAGES -> {
                    val raw = requireNotNull(v.textValue)
                    require(com.valenting.ratinglist.domain.ImageValues.decode(raw).isNotEmpty())
                    empty.copy(textValue = raw)
                }
                FieldType.TAGS -> {
                    val raw = requireNotNull(v.textValue)
                    require(TagValues.decode(raw).isNotEmpty())
                    empty.copy(textValue = raw)
                }
                FieldType.CHOICE -> {
                    val option = requireNotNull(options[v.choiceOptionId]); require(option.fieldId == f.id)
                    empty.copy(choiceOptionId = option.id)
                }
            }
            require(expected == v) { "Invalid typed value" }
        }
        val tagsByField = s.values.filter { fields.getValue(it.fieldId).type == FieldType.TAGS.name }
            .groupBy { it.fieldId }.mapValues { (_, rows) -> rows.flatMap { TagValues.decode(requireNotNull(it.textValue)) } }
        if (c.sortTagKeys != null) {
            require(c.sortFieldId != null && fields[c.sortFieldId]?.type == FieldType.TAGS.name)
            val known = tagsByField[c.sortFieldId].orEmpty().map(TagValues::key).toSet()
            require(known.containsAll(TagValues.filterKeys(c.sortTagKeys))) { "Unknown tag filter" }
        }
    }
}

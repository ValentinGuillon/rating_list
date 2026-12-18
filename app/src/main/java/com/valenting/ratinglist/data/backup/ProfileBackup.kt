package com.valenting.ratinglist.data.backup

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.CollectionRules as Rules
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.ItemStatus
import com.valenting.ratinglist.domain.PartialDate
import com.valenting.ratinglist.domain.PartialPeriod
import java.math.BigDecimal
import java.util.UUID

/** Portable representation, independent of the Room schema version. */
data class ProfileBackup(val preferences: AppPreferences, val collections: List<CollectionSnapshot>) {
    val cardCount: Int get() = collections.sumOf { it.cards.size }
    val archivedCount: Int get() = collections.count { it.collection.archived }
}

/** Upgrade validated old payloads in memory before any database replacement. */
fun ProfileBackup.withUnifiedDates(): ProfileBackup = copy(collections = collections.map { snapshot ->
    val types = snapshot.fields.associate { it.id to FieldType.valueOf(it.type) }
    snapshot.copy(fields = snapshot.fields.map { f ->
        val type = when (types.getValue(f.id)) {
            FieldType.YEAR, FieldType.MONTH_YEAR -> FieldType.DATE
            FieldType.YEARS, FieldType.DATES -> FieldType.DATE
            FieldType.YEAR_PERIOD, FieldType.PERIODS -> FieldType.PERIOD
            else -> types.getValue(f.id)
        }
        f.copy(type = type.name)
    }, values = snapshot.values.map { v ->
        when (types[v.fieldId]) {
            FieldType.YEAR -> v.copy(textValue = requireNotNull(v.firstYear).toString(), firstYear = null)
            FieldType.YEAR_PERIOD -> v.copy(textValue = "${requireNotNull(v.firstYear)}:${requireNotNull(v.latestYear)}", firstYear = null, latestYear = null)
            else -> v
        }
    })
})

object ProfileBackupValidation {
    private fun validId(id: String) = require(UUID.fromString(id).toString() == id) { "Invalid ID" }
    private fun name(name: String, key: String) {
        require(Rules.name(name) == name && Rules.nameKey(name) == key) { "Invalid name" }
    }
    private fun <T> unique(values: List<T>) = require(values.size == values.toSet().size) { "Duplicate entry" }

    fun validate(profile: ProfileBackup) {
        require(!profile.preferences.readFailed)
        val all = profile.collections
        unique(all.map { it.collection.id }); unique(all.map { it.collection.nameKey })
        unique(all.map { it.collection.creationOrder })
        unique(all.flatMap { it.fields }.map { it.id })
        unique(all.flatMap { it.cards }.map { it.id })
        unique(all.flatMap { it.ratingOptions }.map { it.id })
        all.forEach(::validateCollection)
    }

    private fun validateCollection(s: CollectionSnapshot) {
        val c = s.collection
        validId(c.id); name(c.name, c.nameKey)
        require(c.creationOrder > 0 && c.creationOrder < Long.MAX_VALUE)
        val fields = s.fields.associateBy { it.id }
        val cards = s.cards.associateBy { it.id }
        val options = s.ratingOptions.associateBy { it.id }
        val scales = s.ratingOptions.groupBy { it.fieldId }
        val primary = s.fields.singleOrNull { it.isPrimary } ?: error("Missing or duplicate primary field")
        require(!primary.archived && primary.sortable && primary.type == FieldType.TEXT.name)
        // Pre-increment-08 profiles may retain a historically reordered primary field.
        unique(s.fields.map { it.nameKey })
        unique(s.cards.map { it.nameKey })
        s.fields.forEach { f ->
            validId(f.id); name(f.name, f.nameKey)
            require(f.collectionId == c.id && f.position >= 0)
            val type = FieldType.valueOf(f.type)
            val scale = scales[f.id].orEmpty()
            require((type == FieldType.RATING) == scale.isNotEmpty())
            unique(scale.map { it.labelKey }); unique(scale.map { it.position })
        }
        s.cards.forEach { k ->
            validId(k.id); name(k.name, k.nameKey); require(k.collectionId == c.id)
        }
        s.ratingOptions.forEach { o ->
            validId(o.id); name(o.label, o.labelKey)
            require(fields[o.fieldId]?.type == FieldType.RATING.name && o.position >= 0)
        }
        val sort = c.sortFieldId?.let { requireNotNull(fields[it]).also { f -> require(!f.archived && f.sortable) } }
        c.secondaryFieldId?.let { requireNotNull(fields[it]).also { f -> require(!f.archived && !f.isPrimary) } }
        c.sortStatus?.let { require(sort?.type == FieldType.STATUS.name); ItemStatus.valueOf(it) }
        unique(s.values.map { it.cardId to it.fieldId })
        s.values.forEach { v ->
            val f = requireNotNull(fields[v.fieldId])
            require(v.collectionId == c.id && cards.containsKey(v.cardId) && !f.isPrimary)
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
                    val decimal = BigDecimal(n)
                    // Avoid pathological exponents that would inflate when displayed.
                    require(kotlin.math.abs(decimal.scale().toLong()) <= 100_000 && decimal.precision() <= 100_000)
                    require(Rules.number(decimal) == n)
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
                    require(PartialDate.decodeList(raw).isNotEmpty()); empty.copy(textValue = raw)
                }
                FieldType.PERIOD, FieldType.PERIODS -> {
                    val raw = requireNotNull(v.textValue)
                    require(PartialPeriod.decodeList(raw).isNotEmpty()); empty.copy(textValue = raw)
                }
                FieldType.YEAR_PERIOD -> {
                    val first = Rules.year(requireNotNull(v.firstYear)); val latest = Rules.year(requireNotNull(v.latestYear))
                    require(latest >= first); empty.copy(firstYear = first, latestYear = latest)
                }
                FieldType.RATING -> {
                    val option = requireNotNull(options[v.ratingOptionId]); require(option.fieldId == f.id)
                    empty.copy(ratingOptionId = option.id)
                }
                FieldType.STATUS -> empty.copy(statusValue = ItemStatus.valueOf(requireNotNull(v.statusValue)).name)
            }
            require(expected == v) { "Invalid typed value" }
        }
    }
}

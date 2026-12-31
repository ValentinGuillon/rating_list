package com.valenting.ratinglist.domain

/** Raw editable strings can hold incomplete input. Only parsed values reach Room. */
object CardValueDraft {
    fun parse(type: FieldType, raw: String): FieldValue? {
        if (raw.isBlank()) return null
        return when (type) {
            FieldType.TEXT -> FieldValue.Text(raw.also { require('\n' !in it && '\r' !in it) })
            FieldType.LONG_TEXT -> FieldValue.Text(raw)
            FieldType.NUMBER -> MultipleEntryDraft.filledRows(type, raw).map(NumberValues::parseEntry)
                .takeIf { it.isNotEmpty() }?.let { FieldValue.Numbers(it) }
            FieldType.DATE -> MultipleEntryDraft.filledRows(type, raw).map(PartialDate::decode)
                .takeIf { it.isNotEmpty() }?.let { FieldValue.Dates(it) }
            FieldType.PERIOD -> MultipleEntryDraft.filledRows(type, raw).map(PartialPeriod::decode)
                .takeIf { it.isNotEmpty() }?.let { FieldValue.Periods(it) }
            FieldType.DURATION -> MultipleEntryDraft.filledRows(type, raw).map(StandaloneDuration::decode)
                .takeIf { it.isNotEmpty() }?.let { FieldValue.Durations(it) }
            FieldType.CHOICE -> FieldValue.Choice(raw)
            FieldType.TAGS -> FieldValue.Tags(TagValues.decode(raw))
            FieldType.IMAGES -> FieldValue.Images(ImageValues.decode(raw))
        }
    }

    fun valid(type: FieldType, raw: String, allowedChoices: Set<String> = emptySet()): Boolean = try {
        val value = parse(type, raw)
        value !is FieldValue.Choice || value.optionId in allowedChoices
    } catch (_: IllegalArgumentException) { false }
}

/** Duplicate comparison, not storage normalization: even multiline values may be primary.
 * Whitespace-only input is absence. Number identity retains canonical fraction
 * representation; decimal scale is normalized, and list order is ignored. */
fun primaryEqualityKey(value: FieldValue?): Any? = when (value) {
    is FieldValue.Text -> value.value.trim().takeIf { it.isNotBlank() }?.let {
        java.text.Normalizer.normalize(it.lowercase(java.util.Locale.ROOT), java.text.Normalizer.Form.NFC)
    }
    is FieldValue.Numbers -> value.values.map { it.encoded }.sorted().takeIf { it.isNotEmpty() }
    is FieldValue.Dates -> value.values.sorted().takeIf { it.isNotEmpty() }?.let { FieldValue.Dates(it) }
    is FieldValue.Periods -> value.values.sorted().takeIf { it.isNotEmpty() }?.let { FieldValue.Periods(it) }
    is FieldValue.Durations -> value.values.map(StandaloneDuration::encode).sorted().takeIf { it.isNotEmpty() }
    is FieldValue.Tags -> value.values.map(TagValues::key).toSet().takeIf { it.isNotEmpty() }
    is FieldValue.Images -> value.hashes.toSet().takeIf { it.isNotEmpty() }
    else -> value
}

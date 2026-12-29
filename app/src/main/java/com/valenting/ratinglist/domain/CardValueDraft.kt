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
            FieldType.YEAR -> FieldValue.Year(CollectionRules.year(raw.toInt()))
            FieldType.MONTH_YEAR -> {
                require(raw.matches(Regex("[0-9]{4}-[0-9]{2}")))
                val year = raw.substringBefore('-').toInt()
                val month = raw.substringAfter('-').toInt()
                require(CollectionRules.encodeMonthYear(year, month) == raw)
                FieldValue.MonthYear(year, month)
            }
            FieldType.YEARS -> FieldValue.Years(CollectionRules.decodeYears(raw))
            FieldType.DATE, FieldType.DATES -> MultipleEntryDraft.filledRows(type, raw).map(PartialDate::decode)
                .takeIf { it.isNotEmpty() }?.let { FieldValue.Dates(it) }
            FieldType.PERIOD, FieldType.PERIODS -> MultipleEntryDraft.filledRows(type, raw).map(PartialPeriod::decode)
                .takeIf { it.isNotEmpty() }?.let { FieldValue.Periods(it) }
            FieldType.DURATION -> MultipleEntryDraft.filledRows(type, raw).map(StandaloneDuration::decode)
                .takeIf { it.isNotEmpty() }?.let { FieldValue.Durations(it) }
            FieldType.YEAR_PERIOD -> {
                val parts = raw.split(':')
                require(parts.size == 2)
                val first = CollectionRules.year(parts[0].toInt())
                val latest = CollectionRules.year(parts[1].toInt())
                require(latest >= first)
                FieldValue.YearPeriod(first, latest)
            }
            FieldType.CHOICE -> FieldValue.Choice(raw)
            FieldType.TAGS -> FieldValue.Tags(TagValues.decode(raw))
            FieldType.IMAGES -> FieldValue.Images(ImageValues.decode(raw))
        }
    }

    fun defaultValue(type: FieldType, currentYear: Int): String = when (type) {
        FieldType.YEAR_PERIOD -> CollectionRules.year(currentYear).let { period(it, it) }
        else -> ""
    }

    fun period(first: Int?, latest: Int?): String = if (first == null && latest == null) "" else "${first ?: ""}:${latest ?: ""}"
    fun periodParts(raw: String): Pair<Int?, Int?> = raw.substringBefore(':').toIntOrNull() to raw.substringAfter(':', "").toIntOrNull()
    // A single period draft may have a missing endpoint or temporarily reversed endpoints.
    fun partialPeriod(first: PartialDate?, latest: PartialDate?): String =
        if (first == null && latest == null) "" else "${first?.encode().orEmpty()}:${latest?.encode().orEmpty()}"
    fun partialPeriodParts(raw: String): Pair<PartialDate?, PartialDate?> =
        raw.substringBefore(':').takeIf { it.isNotEmpty() }?.let(PartialDate::decode) to
            raw.substringAfter(':', "").takeIf { it.isNotEmpty() }?.let(PartialDate::decode)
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
    is FieldValue.Years -> value.values.distinct().sorted().takeIf { it.isNotEmpty() }?.let { FieldValue.Years(it) }
    is FieldValue.Date -> FieldValue.Dates(listOf(value.value))
    is FieldValue.Dates -> value.values.sorted().takeIf { it.isNotEmpty() }?.let { FieldValue.Dates(it) }
    is FieldValue.Period -> FieldValue.Periods(listOf(value.value))
    is FieldValue.Periods -> value.values.sorted().takeIf { it.isNotEmpty() }?.let { FieldValue.Periods(it) }
    is FieldValue.Durations -> value.values.map(StandaloneDuration::encode).sorted().takeIf { it.isNotEmpty() }
    is FieldValue.Tags -> value.values.map(TagValues::key).toSet().takeIf { it.isNotEmpty() }
    is FieldValue.Images -> value.hashes.toSet().takeIf { it.isNotEmpty() }
    else -> value
}

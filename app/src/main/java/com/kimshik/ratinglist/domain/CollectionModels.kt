package com.kimshik.ratinglist.domain

import java.math.BigDecimal
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

// Persist enum names, never ordinals. Renaming a constant requires migration.
enum class FieldType { TEXT, LONG_TEXT, NUMBER, YEAR, YEAR_PERIOD, RATING, STATUS }
enum class ItemStatus { CANCELED, COMPLETED, ONGOING }

object CollectionRules {
    val defaultRatings = listOf("S", "A+", "A", "A-", "B+", "B", "B-", "C+", "C", "C-", "D+", "D", "D-", "E+", "E", "E-")

    fun newId(): String = UUID.randomUUID().toString()
    fun name(value: String): String = Normalizer.normalize(value.trim(), Normalizer.Form.NFC).also {
        require(it.isNotBlank() && '\n' !in it && '\r' !in it) { "Invalid name" }
    }
    fun nameKey(value: String): String = Normalizer.normalize(name(value).lowercase(Locale.ROOT), Normalizer.Form.NFC)
    fun number(value: BigDecimal): String = value.stripTrailingZeros().toString()
    fun year(value: Int): Int = value.also { require(it in 1..9999) { "Invalid year" } }
}

data class FieldDraft(
    val name: String,
    val type: FieldType,
    val sortable: Boolean = true,
    val isPrimary: Boolean = false,
    val ratingLabels: List<String> = if (type == FieldType.RATING) CollectionRules.defaultRatings else emptyList(),
)

sealed interface FieldValue {
    data class Text(val value: String) : FieldValue
    data class Number(val value: BigDecimal) : FieldValue
    data class Year(val value: Int) : FieldValue
    data class YearPeriod(val first: Int, val latest: Int) : FieldValue
    data class Rating(val optionId: String) : FieldValue
    data class Status(val value: ItemStatus) : FieldValue
}

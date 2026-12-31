package com.valenting.ratinglist.domain

import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test

class CardBrowsingTest {
    private fun card(name: String, value: FieldValue?) = BrowsableCard(name, name, value)
    private fun order(cards: List<BrowsableCard>, reverse: Boolean = false, query: String = "",
        choices: Map<String, Int> = emptyMap(), status: String? = null) =
        CardBrowsing.ordered(cards.filter { card ->
            SearchCriterion.Text(query).matches(card.primaryValue, now) &&
                SearchCriterion.Choices(status?.let(::setOf).orEmpty()).matches(card.value, now)
        }, reverse, choices).map { it.primary }

    private val now = java.time.LocalDateTime.of(2026, 1, 1, 0, 0)

    @Test fun searchIgnoresCaseAndAccentsAndOnlyMatchesPrimary() {
        val cards = listOf(card("Été", FieldValue.Text("winter")), card("Hiver", FieldValue.Text("été")),
            card("été indien", FieldValue.Text("summer")))
        assertEquals(listOf("Été", "été indien"), order(cards, query = " ETE ", reverse = true))
        assertEquals(emptyList<String>(), order(cards, query = "winter"))
        assertEquals(3, order(cards, query = "  ").size)
    }

    @Test fun normalizationMatchesOriginalForAsciiAndUnicode() {
        val inputs = listOf("", "HELLO 123!", "Été", "E\u0301te\u0301", "İstanbul", "Straße", "東京",
            "🎬", "Ångström", "\u0301", "  A/B\nC  ", "Œuvre", "ΜΑΪΟΣ")
        inputs.forEach { input ->
            val expected = java.text.Normalizer.normalize(input.lowercase(java.util.Locale.ROOT), java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "")
            assertEquals(expected, browseTextKey(input))
        }
    }

    @Test fun numericSortIsPreciseAndMissingValuesAreLast() {
        val cards = listOf(card("Zulu", FieldValue.Numbers(BigDecimal("2.0000000000000000001"))),
            card("Bravo", FieldValue.Numbers(BigDecimal("2"))), card("Alpha", FieldValue.Numbers(BigDecimal("2.00"))),
            card("Missing", null), card("Ten", FieldValue.Numbers(BigDecimal("10"))), card("Negative", FieldValue.Numbers(BigDecimal("-1.5"))))
        assertEquals(listOf("Negative", "Alpha", "Bravo", "Zulu", "Ten", "Missing"), order(cards))
        assertEquals(listOf("Ten", "Zulu", "Alpha", "Bravo", "Negative", "Missing"), order(cards, true))
    }

    @Test fun dateAndPeriodStartStrategiesUseEarliestEntryWithPrimaryTiebreaker() {
        val years = listOf(card("Zulu", FieldValue.Dates(PartialDate.decodeList("2004,2001"))), card("Alpha", FieldValue.Dates(PartialDate.decodeList("2025,2001"))),
            card("Later", FieldValue.Dates(PartialDate.decodeList("2002"))), card("Empty", null))
        assertEquals(listOf("Alpha", "Zulu", "Later", "Empty"), order(years))
        assertEquals(listOf("Later", "Alpha", "Zulu", "Empty"), order(years, true))
        val periods = listOf(card("Zulu", FieldValue.Periods(PartialPeriod.decodeList("2001:2004"))), card("Alpha", FieldValue.Periods(PartialPeriod.decodeList("2001:2025"))),
            card("Later", FieldValue.Periods(PartialPeriod.decodeList("2002:2002"))), card("Empty", null))
        assertEquals(order(years), order(periods))
        assertEquals(order(years, true), order(periods, true))
        val singles = listOf(card("B", FieldValue.Dates(listOf(PartialDate(2020)))), card("A", FieldValue.Dates(listOf(PartialDate(2020)))), card("C", FieldValue.Dates(listOf(PartialDate(2019)))))
        assertEquals(listOf("C", "A", "B"), order(singles))
    }

    @Test fun monthYearUsesYearThenMonthThenPrimary() {
        val cards = listOf(card("Early", FieldValue.Dates(listOf(PartialDate(2023, 12)))), card("Zulu", FieldValue.Dates(listOf(PartialDate(2024, 1)))),
            card("Alpha", FieldValue.Dates(listOf(PartialDate(2024, 1)))), card("Late", FieldValue.Dates(listOf(PartialDate(2024, 2)))), card("None", null))
        assertEquals(listOf("Early", "Alpha", "Zulu", "Late", "None"), order(cards))
        assertEquals(listOf("Late", "Alpha", "Zulu", "Early", "None"), order(cards, true))
    }

    @Test fun choicesUseDefinedPositionsNotLabels() {
        val rating = listOf(card("Best", FieldValue.Choice("x")), card("Worst", FieldValue.Choice("y")),
            card("Missing", null), card("Also best", FieldValue.Choice("x")))
        val ranks = mapOf("x" to 0, "y" to 1)
        assertEquals(listOf("Also best", "Best", "Worst", "Missing"), order(rating, choices = ranks))
        assertEquals(listOf("Worst", "Also best", "Best", "Missing"), order(rating, true, choices = ranks))
        assertEquals(listOf("Worst", "Also best", "Best", "Missing"), order(rating, choices = mapOf("y" to 0, "x" to 1)))
    }

    @Test fun textAndPrimarySortAreAlphabeticalAndTieBreakersStayAscending() {
        val cards = listOf(card("Zulu", FieldValue.Text("éclair")), card("Alpha", FieldValue.Text("ECLAIR")),
            card("Bravo", FieldValue.Text("Apple")), card("None", FieldValue.Text("  ")))
        assertEquals(listOf("Bravo", "Alpha", "Zulu", "None"), order(cards))
        assertEquals(listOf("Alpha", "Zulu", "Bravo", "None"), order(cards, true))
        val primary = cards.map { it.copy(value = FieldValue.Text(it.primary)) }
        assertEquals(listOf("Alpha", "Bravo", "None", "Zulu"), order(primary))
        assertEquals(listOf("Zulu", "None", "Bravo", "Alpha"), order(primary, true))
    }

    @Test fun choiceFiltersCombineWithSearchAndExcludeMissingValues() {
        val cards = listOf(card("Zulu", FieldValue.Choice("ONGOING")),
            card("Été", FieldValue.Choice("ONGOING")), card("Alpha", FieldValue.Choice("COMPLETED")),
            card("Bravo", FieldValue.Choice("CANCELED")), card("None", null))
        assertEquals(listOf("Été", "Zulu"), order(cards, choices = mapOf("COMPLETED" to 0, "ONGOING" to 1, "CANCELED" to 2), status = "ONGOING"))
        assertEquals(listOf("Été", "Zulu"), order(cards, reverse = true, choices = mapOf("COMPLETED" to 0, "ONGOING" to 1, "CANCELED" to 2), status = "ONGOING"))
        assertEquals(listOf("Été"), order(cards, query = "ETE", choices = mapOf("COMPLETED" to 0, "ONGOING" to 1, "CANCELED" to 2), status = "ONGOING"))
        assertEquals(listOf("Alpha"), order(cards, choices = mapOf("COMPLETED" to 0, "ONGOING" to 1, "CANCELED" to 2), status = "COMPLETED"))
        assertEquals(listOf("Bravo"), order(cards, choices = mapOf("COMPLETED" to 0, "ONGOING" to 1, "CANCELED" to 2), status = "CANCELED"))
        assertEquals(emptyList<String>(), order(cards, query = "None", choices = mapOf("COMPLETED" to 0, "ONGOING" to 1, "CANCELED" to 2), status = "ONGOING"))
        assertEquals(5, order(cards.map { it.copy(value = FieldValue.Text(it.primary)) }).size)
        assertEquals(listOf("Missing"), order(listOf(card("Missing", null))))
        assertEquals(listOf("Unknown rating"), order(listOf(card("Unknown rating", FieldValue.Choice("x")))))
    }

    @Test fun missingSortValuesUseDefaultPrimaryOrderAndStillRespectSearch() {
        val cards = listOf(card("Zulu", null), card("Éclair", null), card("Bravo", FieldValue.Numbers(BigDecimal.ONE)),
            card("Alpha", null), card("", null), card("Zero", FieldValue.Numbers(BigDecimal.ZERO)))
        assertEquals(listOf("Zero", "Bravo", "Alpha", "Éclair", "Zulu", ""), order(cards))
        assertEquals(listOf("Bravo", "Zero", "Alpha", "Éclair", "Zulu", ""), order(cards, true))
        assertEquals(listOf("Éclair"), order(cards, query = "ECLAIR"))
    }

    @Test fun primarySortKeepsEmptyValuesLastInBothDirections() {
        val cards = listOf(BrowsableCard("c", "Zulu", FieldValue.Text("Zulu")),
            BrowsableCard("b", "", FieldValue.Text("")), BrowsableCard("a", "Alpha", FieldValue.Text("Alpha")),
            BrowsableCard("d", "", null), BrowsableCard("e", "Alpha", FieldValue.Text("Alpha")))
        assertEquals(listOf("a", "e", "c", "b", "d"), CardBrowsing.ordered(cards, false).map { it.id })
        assertEquals(listOf("c", "a", "e", "b", "d"), CardBrowsing.ordered(cards, true).map { it.id })

        assertEquals(listOf("a", "e"), CardBrowsing.ordered(cards.filter { SearchCriterion.Text("alpha").matches(it.primaryValue, now) }, false).map { it.id })
        val equal = listOf(BrowsableCard("b", "", FieldValue.Text("same")), BrowsableCard("a", "", FieldValue.Text("same")))
        assertEquals(listOf("a", "b"), CardBrowsing.ordered(equal, false).map { it.id })
    }
}

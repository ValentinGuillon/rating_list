package com.valenting.ratinglist.domain

import com.valenting.ratinglist.data.local.*
import java.math.BigInteger
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import org.junit.Assert.*
import org.junit.Test

class RelativeDateSortingTest {
    private val now = LocalDateTime.of(2026, 12, 28, 12, 30, 45)
    private fun distance(raw: String, clock: LocalDateTime = now, future: Boolean = true): BigInteger? =
        RelativeDateSorting.distance(PartialDate.decode(raw), clock, future)
    private fun seconds(a: LocalDateTime, b: LocalDateTime) = ChronoUnit.SECONDS.between(a, b).toBigInteger()
    private fun dates(vararg raw: String) = FieldValue.Dates(raw.map(PartialDate::decode))

    @Test fun allTwentyOneContiguousPrecisionsIncludeTheirCurrentCivilSecond() {
        val parts = PartialDate.now(now).components
        for (first in 0..5) for (last in first..5) {
            val raw = "@$first/" + parts.slice(first..last).joinToString("/")
            // Some year-bearing calendar-only tokens have a more compact canonical encoding.
            val date = if (first == 0 && last <= 2) PartialDate(now.year,
                now.monthValue.takeIf { last >= 1 }, now.dayOfMonth.takeIf { last >= 2 }) else PartialDate.decode(raw)
            for (future in listOf(true, false)) assertEquals(BigInteger.ZERO, RelativeDateSorting.distance(date, now, future))
        }
    }

    @Test fun fixedDatesUseEntirePrecisionIntervalAndDoNotRecur() {
        assertEquals(BigInteger.ZERO, distance("2026"))
        assertEquals(BigInteger.ZERO, distance("2026-12", future = false))
        assertEquals(BigInteger.ZERO, distance("2026-12-28", future = false))
        assertEquals(seconds(now, LocalDateTime.of(2027, 1, 1, 0, 0)), distance("2027"))
        assertNull(distance("2027", future = false))
        assertEquals(seconds(LocalDateTime.of(2025, 12, 31, 23, 59, 59), now), distance("2025", future = false))
        assertNull(distance("2025"))
        assertEquals(BigInteger.ONE, distance("2026-12-27", LocalDateTime.of(2026, 12, 28, 0, 0), false))
        assertEquals(BigInteger.ONE, distance("@0/2026/12/28/12/30/46"))
        assertEquals(BigInteger.ONE, distance("@0/2026/12/28/12/30/44", future = false))
    }

    @Test fun recurringCalendarDatesSkipImpossibleOccurrencesAcrossGregorianCenturies() {
        val clock = LocalDateTime.of(2097, 3, 1, 0, 0)
        assertEquals(seconds(clock, LocalDateTime.of(2104, 2, 29, 0, 0)), distance("@1/2/29", clock))
        assertEquals(seconds(LocalDateTime.of(2096, 2, 29, 23, 59, 59), clock), distance("@1/2/29", clock, false))
        val april = LocalDateTime.of(2026, 4, 15, 8, 0)
        assertEquals(seconds(april, LocalDateTime.of(2026, 5, 31, 0, 0)), distance("@2/31", april))
        assertEquals(seconds(LocalDateTime.of(2026, 3, 31, 23, 59, 59), april), distance("@2/31", april, false))
        assertEquals(seconds(now, LocalDateTime.of(2027, 1, 1, 0, 0)), distance("@1/1"))
        assertEquals(seconds(LocalDateTime.of(2026, 1, 31, 23, 59, 59), now), distance("@1/1", future = false))
        assertEquals(BigInteger.ZERO, distance("@1/2/29", LocalDateTime.of(2000, 2, 29, 23, 59, 59)))
    }

    @Test fun recurringTimesUseTheirImmediateMissingCoarserComponent() {
        assertEquals(35055.toBigInteger(), distance("@3/22/15"))
        assertEquals(51286.toBigInteger(), distance("@3/22/15", future = false))
        assertEquals(15.toBigInteger(), distance("@4/31"))
        assertEquals(3526.toBigInteger(), distance("@4/31", future = false))
        assertEquals(15.toBigInteger(), distance("@5/0"))
        assertEquals(45.toBigInteger(), distance("@5/0", future = false))
        val midnight = LocalDateTime.of(2026, 12, 31, 23, 59, 59)
        assertEquals(BigInteger.ONE, distance("@3/0", midnight))
        assertEquals(BigInteger.ONE, distance("@3/23", midnight.plusSeconds(1), false))
        assertEquals(BigInteger.ZERO, distance("@4/30", future = false))
    }

    @Test fun arbitraryYearsStayExactAndCrossAstronomicalYearZero() {
        val huge = "1" + "0".repeat(150)
        assertTrue(requireNotNull(distance("@0/$huge")) > Long.MAX_VALUE.toBigInteger())
        assertNull(distance("@0/$huge", future = false))
        assertTrue(requireNotNull(distance("@0/-$huge", future = false)) > Long.MAX_VALUE.toBigInteger())
        assertNull(distance("@0/-$huge"))
        val crossing = LocalDateTime.of(1, 1, 1, 0, 0)
        assertEquals(BigInteger.ONE, distance("@0/0/12/31/23/59/59", crossing, false))
        assertEquals(BigInteger.ONE, distance("1", crossing.minusSeconds(1)))
    }

    @Test fun closestEntryIsIndependentOfReverseAndPrecisionGroups() {
        val rows = listOf(
            BrowsableCard("near", "C", dates("2027", "@5/46", "2030")),
            BrowsableCard("medium", "A", dates("@4/31", "2028")),
            BrowsableCard("far", "B", dates("2027")),
            BrowsableCard("wrong", "Z", dates("2020")),
            BrowsableCard("empty", "Y", null))
        val future = SortOptions(EntryOrder.FUTURE)
        val past = SortOptions(EntryOrder.PAST)
        fun order(options: SortOptions, descending: Boolean) = CardBrowsing.ordered(rows, "", descending, options = options, now = now).map { it.id }
        assertEquals(listOf("near", "medium", "far", "empty", "wrong"), order(future, true))
        assertEquals(listOf("far", "medium", "near", "empty", "wrong"), order(future, false))
        assertEquals(listOf("near", "medium", "wrong", "far", "empty"), order(past, true))
        assertEquals(listOf("wrong", "medium", "near", "far", "empty"), order(past, false))
        assertEquals(dates("2027", "@5/46", "2030"), rows.first().value)
    }

    @Test fun relativeEligibilityControlsMutingCountAndRandomButNotSearchOrNavigation() {
        val fields = listOf(FieldEntity("title", "c", "Title", "title", "TEXT", 0, true, true),
            FieldEntity("date", "c", "Date", "date", "DATE", 1, true))
        val cards = listOf("future", "past", "ongoing", "missing").map { CardEntity(it, "c") }
        val values = cards.map { FieldValueEntity(it.id, "title", "c", textValue = it.id) } + listOf(
            FieldValueEntity("future", "date", "c", textValue = "2027,2028"),
            FieldValueEntity("past", "date", "c", textValue = "2025"),
            FieldValueEntity("ongoing", "date", "c", textValue = "2026"))
        val snapshot = CollectionSnapshot(CollectionEntity("c", "C", "c"), fields, cards, values, emptyList())
        for (descending in listOf(true, false)) for (entry in listOf(EntryOrder.FUTURE, EntryOrder.PAST)) {
            val qualifying = if (entry == EntryOrder.FUTURE) "future" else "past"
            val other = if (qualifying == "future") "past" else "future"
            val options = SortOptions(entry)
            val result = snapshot.advancedBrowse("date", descending, options, emptyMap(), now)
            assertEquals(setOf(qualifying, "ongoing"), result.filledIds)
            assertEquals(setOf(qualifying, "ongoing"), result.randomCandidates.map { it.id }.toSet())
            assertEquals(cards.map { it.id }.toSet(), result.cards.map { it.id }.toSet())
            assertEquals(result.filledIds, result.cards.take(2).map { it.id }.toSet())
            val filtered = snapshot.advancedBrowse("date", descending, options, mapOf("title" to SearchCriterion.Text(other)), now)
            assertEquals(listOf(other), filtered.cards.map { it.id })
            assertTrue(filtered.randomCandidates.isEmpty())
            assertEquals(result.filledIds, filtered.filledIds)
        }
        assertEquals(values, snapshot.values)
    }

    @Test fun onlyDateAcceptsRelativeSortTokensAndOrdinaryDefaultsAreUnchanged() {
        for (entry in listOf(EntryOrder.FUTURE, EntryOrder.PAST)) {
            val options = SortOptions(entry)
            assertEquals(options, SortOptions.decode(FieldType.DATE, options.encode()))
            assertEquals(options.encode(), SortOptions.token(FieldType.DATE, options))
            for (type in FieldType.selectable.filterNot { it == FieldType.DATE })
                assertThrows(IllegalArgumentException::class.java) { SortOptions.decode(type, options.encode()) }
            assertThrows(IllegalArgumentException::class.java) { SortOptions.decode(FieldType.DATE, options.copy(axis = PeriodAxis.END).encode()) }
        }
        assertEquals(SortOptions(EntryOrder.MINIMUM), SortOptions.decode(FieldType.DATE, "DEFAULT"))
        assertEquals(6, SortOptions.entries(FieldType.DATE).size)
        assertEquals(4, SortOptions.entries(FieldType.PERIOD).size)
    }
}

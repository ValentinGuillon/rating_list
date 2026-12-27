package com.valenting.ratinglist.domain

import java.math.BigInteger
import org.junit.Assert.*
import org.junit.Test

class StandaloneDurationTest {
    private fun duration(raw: String) = StandaloneDuration.decode(raw)
    private fun value(raw: String) = CardValueDraft.parse(FieldType.DURATION, raw)

    @Test fun allIndependentComponentSubsetsAndExplicitZerosRoundTrip() {
        for (mask in 1 until 64) {
            val input = List(6) { index -> if (mask and (1 shl index) != 0) "${index * 27}" else "" }
            val parsed = requireNotNull(StandaloneDuration.fromDraft(input))
            assertEquals(input.joinToString(":"), parsed.encode())
            assertEquals(parsed, duration(parsed.encode()))
            assertEquals(parsed, StandaloneDuration.fromDraft(input.map { if (it.isEmpty()) it else "000$it" }))
        }
        assertNull(StandaloneDuration.fromDraft(List(6) { "" }))
        assertNull(value(""))
        assertNotEquals(duration(":::::0"), duration(":::0::"))
        assertEquals(BigInteger.ZERO, duration(":::0:0:").comparisonSeconds)
        assertTrue(MultipleEntryDraft.hasContent(FieldType.DURATION, ":::::0"))
    }

    @Test fun strictStoredEncodingRejectsInvalidAmountsAndEmptyEntries() {
        for (raw in listOf(":::::", "1", "1::::", "1::::::", "-1:::::", "+1:::::", "01:::::",
            "1.5:::::", "1/2:::::", "1E+3:::::", " 1:::::", "1::::: ", "\u0661:::::", "1\n:::::")) {
            assertThrows(IllegalArgumentException::class.java) { duration(raw) }
            assertFalse(CardValueDraft.valid(FieldType.DURATION, raw))
        }
        for (raw in listOf(",:::::0", ":::::0,", ":::::0,,:::::1", ":::::0,:::::")) {
            assertThrows(IllegalArgumentException::class.java) { StandaloneDuration.decodeList(raw) }
        }
        assertThrows(IllegalArgumentException::class.java) { StandaloneDuration(hours = (-1).toBigInteger()) }
        assertFalse(StandaloneDuration.validInput("1".repeat(StandaloneDuration.MAX_DIGITS + 1)))
        assertFalse(StandaloneDuration.validInput("1.5"))
        assertFalse(StandaloneDuration.validInput("-2"))
    }

    @Test fun normalizationUsesAllUnitsAndIsExplicitIdempotentAndExact() {
        val examples = listOf(
            ":::::90" to "::::1:30", "::::135:" to ":::2:15:", ":::25::" to "::1:1::",
            ":27::::" to "2:3::::", ":::1:125:" to ":::3:5:", ":::1:0:" to ":::1::",
            ":::0:0:" to ":::::0", ":25:400:49:90:" to "3:2:6:10:11:42",
            "::400:::" to "1:1:4:7:41:42", "::402:::" to "1:1:6:7:41:42",
            "::31:::" to ":1::13:30:54", "::365:::" to ":11:30:4:39:54",
            "::366:::" to "1:::18:10:48", "::1461:::" to "4::::43:12",
            "::146097:::" to "400:::::", "::292194:::" to "800:::::",
            "0:12:0:24:60:60" to "1::1:1:1:"
        )
        for ((raw, expected) in examples) {
            val original = duration(raw)
            val normalized = requireNotNull(original.normalizedOrNull())
            assertEquals(expected, normalized.encode())
            assertEquals(original.comparisonSeconds, normalized.comparisonSeconds)
            assertEquals(normalized, normalized.normalizedOrNull())
            assertEquals(raw, original.encode())
        }
        for (n in listOf(0, 1, 23, 24, 59, 60, 61, 99, 12345)) for (m in listOf(0, 11, 12, 59, 60, 365)) {
            val d = StandaloneDuration(months = m.toBigInteger(), days = n.toBigInteger(), hours = n.toBigInteger(),
                minutes = m.toBigInteger(), seconds = n.toBigInteger())
            val normalized = requireNotNull(d.normalizedOrNull())
            assertEquals(d.comparisonSeconds, normalized.comparisonSeconds)
            assertEquals(normalized, normalized.normalizedOrNull())
            assertTrue(normalized.months == null || normalized.months < 12.toBigInteger())
            assertTrue(normalized.days == null || normalized.days < 31.toBigInteger())
            assertTrue(normalized.hours == null || normalized.hours < 24.toBigInteger())
            assertTrue(normalized.minutes == null || normalized.minutes < 60.toBigInteger())
            assertTrue(normalized.seconds == null || normalized.seconds < 60.toBigInteger())
        }
    }

    @Test fun normalizationIsExactAtMonthAndYearBoundaries() {
        val examples = listOf(
            "::30:10:29:5" to "::30:10:29:5",
            "::30:10:29:6" to ":1::::",
            "::30:10:29:7" to ":1::::1",
            "::365:5:49:11" to ":11:30:10:29:5",
            "::365:5:49:12" to "1:::::",
            "::365:5:49:13" to "1:::::1"
        )
        for ((raw, expected) in examples) {
            val original = duration(raw)
            val normalized = requireNotNull(original.normalizedOrNull())
            assertEquals(expected, normalized.encode())
            assertEquals(original.comparisonSeconds, normalized.comparisonSeconds)
            assertEquals(normalized, normalized.normalizedOrNull())
        }
    }

    @Test fun comparisonUsesExactGregorianAverageWithoutNormalizingRepresentation() {
        assertEquals(31556952.toBigInteger(), duration("1:::::").comparisonSeconds)
        assertEquals(2629746.toBigInteger(), duration(":1::::").comparisonSeconds)
        assertEquals(duration("1:::::").comparisonSeconds, duration(":12::::").comparisonSeconds)
        assertEquals(duration("::1:::").comparisonSeconds, duration(":::24::").comparisonSeconds)
        assertEquals(duration("::::90:").comparisonSeconds, duration(":::1:30:").comparisonSeconds)
        assertTrue(duration("::30:::").comparisonSeconds < duration(":1::::").comparisonSeconds)
        assertTrue(duration(":1::::").comparisonSeconds < duration("::31:::").comparisonSeconds)
        val big = BigInteger.TEN.pow(1000)
        val duration = StandaloneDuration(years = big, months = big, seconds = big)
        assertEquals(duration, StandaloneDuration.decode(duration.encode()))
        assertEquals(big * 34186699.toBigInteger(), duration.comparisonSeconds)
        assertEquals(duration.comparisonSeconds, duration.normalizedOrNull()?.comparisonSeconds)
    }

    @Test fun digitGuardDoesNotDiscardDataDuringNormalization() {
        val n = "9".repeat(StandaloneDuration.MAX_DIGITS).toBigInteger()
        val original = StandaloneDuration(years = n, months = 12.toBigInteger())
        assertNull(original.normalizedOrNull())
        assertEquals(n, original.years)
        assertEquals(12.toBigInteger(), original.months)
    }

    @Test fun identityPreservesUnitsZerosAndMultiplicityButNotEntryOrder() {
        for ((a,b) in listOf("::::90:" to ":::1:30:", "1:::::" to ":12::::", "::1:::" to ":::24::",
            ":::1::" to ":::1:0:", ":::::0" to ":::0::")) {
            assertEquals(duration(a).comparisonSeconds, duration(b).comparisonSeconds)
            assertNotEquals(primaryEqualityKey(value(a)), primaryEqualityKey(value(b)))
        }
        val a = "::::90:,:::::0,::::90:"
        val b = ":::::0,::::90:,::::90:"
        assertEquals(primaryEqualityKey(value(a)), primaryEqualityKey(value(b)))
        assertNotEquals(value(a), value(b))
        assertNotEquals(primaryEqualityKey(value(a)), primaryEqualityKey(value("::::90:,:::::0")))
        assertEquals(a, StandaloneDuration.encodeList((value(",::::90:,,:::::0,::::90:,") as FieldValue.Durations).values))
        assertNull(primaryEqualityKey(FieldValue.Durations(emptyList())))
    }

    @Test fun defaultSortUsesFirstDurationAndMissingLastBothWays() {
        fun card(id: String, raw: String) = BrowsableCard(id, id, value(raw))
        val cards = listOf(card("year", "1:::::"), card("a", "::::90:,999:::::"), card("b", ":::1:30:"),
            card("month", ":1::::"), card("thirty", "::30:::"), card("zero", ":::::0"), card("missing", ""))
        assertTrue(FieldType.DURATION.defaultSortDescending())
        assertEquals(6, CardBrowsing.filledCount(cards))
        assertEquals(listOf("year", "month", "thirty", "a", "b", "zero", "missing"),
            CardBrowsing.ordered(cards, "", true).map { it.id })
        assertEquals(listOf("zero", "a", "b", "thirty", "month", "year", "missing"),
            CardBrowsing.ordered(cards, "", false).map { it.id })
    }
}

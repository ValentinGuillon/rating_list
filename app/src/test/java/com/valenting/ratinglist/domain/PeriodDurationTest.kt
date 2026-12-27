package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

class PeriodDurationTest {
    private val clock = LocalDateTime.of(2026, 12, 27, 8, 21, 30)
    private fun duration(raw: String) = requireNotNull(PartialPeriod.decode(raw).durationAt(clock))
    private fun days(n: Int) = DurationParts(days = n.toBigInteger())
    private val oneYear = DurationParts(years = BigInteger.ONE)
    private fun daySeconds(n: Int) = n.toBigInteger() * 86400.toBigInteger()
    private fun expect(raw: String, min: DurationParts, max: DurationParts = min,
        minSeconds: BigInteger? = null, maxSeconds: BigInteger? = minSeconds) {
        val range = duration(raw)
        assertEquals(raw, min, range.minimum)
        assertEquals(raw, max, range.maximum)
        if (minSeconds != null) assertEquals(raw, minSeconds, range.minimumSeconds)
        if (maxSeconds != null) assertEquals(raw, maxSeconds, range.maximumSeconds)
    }

    @Test fun allContiguousEndpointSpansRequireTheSameCoarsestComponent() {
        val sample = listOf(2024, 1, 1, 0, 0, 0)
        val spans = (0..5).flatMap { first -> (first..5).map { last ->
            val p = sample.mapIndexed { i, value -> value.takeIf { i in first..last } }
            PartialDate(p[0], p[1], p[2], p[3], p[4], p[5])
        } }
        assertEquals(21, spans.size)
        var valid = 0
        for (a in spans) for (b in spans) {
            val same = a.firstComponent == b.firstComponent
            assertEquals(same, PartialPeriod.canEnd(a, b))
            if (same) {
                val period = PartialPeriod(a, b)
                assertEquals(period, PartialPeriod.decode(period.encode()))
                assertEquals(BigInteger.ZERO, period.durationAt(clock)!!.minimumSeconds)
                valid++
            }
        }
        assertEquals(91, valid)
    }

    @Test fun anchoredPeriodsUseMinimaAndCompleteClampedCalendarUnits() {
        expect("2024:2025", oneYear, minSeconds = daySeconds(366))
        expect("2025:2026", oneYear, minSeconds = daySeconds(365))
        expect("2024-03:2025", DurationParts(months = 10), minSeconds = daySeconds(306))
        expect("2024-03:2025-06", DurationParts(years = BigInteger.ONE, months = 3))
        expect("2025-01-01:2025-02-15", DurationParts(months = 1, days = 14.toBigInteger()))
        expect("2025-01-31:2025-02-28", DurationParts(months = 1), minSeconds = daySeconds(28))
        expect("2025-01-31:2025-03-01", DurationParts(months = 1, days = BigInteger.ONE))
        expect("2024-02-29:2025-02-28", oneYear, minSeconds = daySeconds(365))
        expect("2024:2024-01-01", DurationParts(), minSeconds = BigInteger.ZERO)
        expect("@0/2024/1/1/8/15/30:@0/2024/1/1/10/45/45", DurationParts(hours = 2, minutes = 30, seconds = 15))
        assertFalse(PartialPeriod.canEnd(PartialDate(2024, 12, 31), PartialDate(2024)))
        assertFalse(PartialPeriod.canEnd(PartialDate(2024, 2, 1), PartialDate(2024)))
    }

    @Test fun missingCalendarContextUsesFinestPrecisionWithoutRedundantUnits() {
        expect("@1/1:@1/2", DurationParts(months = 1), minSeconds = daySeconds(31))
        expect("@1/2:@1/3", DurationParts(months = 1), minSeconds = daySeconds(28), maxSeconds = daySeconds(29))
        expect("@1/11:@1/2", DurationParts(months = 3), minSeconds = daySeconds(92))
        expect("@1/2/1:@1/3", days(28), days(29), daySeconds(28), daySeconds(29))
        expect("@1/2:@1/3/1", days(28), days(29))
        expect("@1/2/28:@1/3/1", days(1), days(2))
        expect("@1/2/29:@1/3/1", days(1))
        expect("@1/12/31:@1/1/1", days(1))
        expect("@2/25:@2/5", days(8), days(11), daySeconds(8), daySeconds(11))
        expect("@2/31:@2/1", days(1))
        expect("@2/31/23:@2/31/0", DurationParts(days = 30.toBigInteger(), hours = 1))
        expect("@1/2/29:@1/2/28", days(365))
        expect("@1/3/1:@1/2/29", days(365))
        assertFalse(CardValueDraft.valid(FieldType.PERIOD, "@1/2/29/23:@1/2/29/0"))
    }

    @Test fun clockOnlyPeriodsWrapExactlyOneCycleAndEqualEndpointsAreZero() {
        expect("@3/23/0:@3/2/0", DurationParts(hours = 3), minSeconds = 10800.toBigInteger())
        expect("@4/50:@4/10", DurationParts(minutes = 20), minSeconds = 1200.toBigInteger())
        expect("@5/59:@5/0", DurationParts(seconds = 1), minSeconds = BigInteger.ONE)
        expect("@3/8/15/30:@3/10/45/45", DurationParts(hours = 2, minutes = 30, seconds = 15))
        expect("@3/15/30:@3/15/30/0", DurationParts(), minSeconds = BigInteger.ZERO)
        expect("@4/0:@4/0", DurationParts())
        expect("@2/1/23/30:@2/2", DurationParts(minutes = 30))
    }

    @Test fun calendarShapeOptimizationMatchesTheComplete400YearCycle() {
        val monthCases = listOf("@1/2/1:@1/3", "@1/2/28:@1/3/1", "@1/2/29:@1/3/1",
            "@1/12/31:@1/3/1", "@1/3/1:@1/2/29", "@1/2/29:@1/2/28", "@1/11:@1/2",
            "@1/2/29/23:@1/2/29/0", "@1/1/31/23/59:@1/1/31/23/58")
        val dayCases = listOf("@2/25:@2/5", "@2/31:@2/1", "@2/31/23:@2/31/0", "@2/29/23:@2/29/0", "@2/1/23/59:@2/2/0/1")
        for (raw in monthCases + dayCases) {
            val (a, b) = raw.split(':').map(PartialDate::decode)
            val wrap = a.compareForSort(b, false) > 0
            val values = mutableSetOf<Long>()
            fun at(date: PartialDate, context: LocalDate): LocalDateTime = LocalDateTime.of(context.year,
                date.month ?: context.monthValue, date.day ?: 1, date.hour ?: 0, date.minute ?: 0, date.second ?: 0)
            for (year in 1600 until 2000) for (month in if (a.month == null) 1..12 else 1..1) {
                val context = LocalDate.of(year, month, 1)
                val endContext = if (!wrap) context else if (a.month != null) context.plusYears(1) else context.plusMonths(1)
                val elapsed = runCatching { ChronoUnit.SECONDS.between(at(a, context), at(b, endContext)) }.getOrNull()
                if (elapsed != null) values += elapsed
            }
            val result = periodDuration(a, b)
            assertEquals(raw, values.isNotEmpty(), result != null)
            assertEquals(raw, values.minOrNull()?.toBigInteger(), result?.minimumSeconds)
            assertEquals(raw, values.maxOrNull()?.toBigInteger(), result?.maximumSeconds)
        }
    }

    @Test fun bigIntegerGregorianIndexMatchesJavaAcrossNegativeYearsAndLeapCenturies() {
        val zero = LocalDate.of(0, 1, 1).toEpochDay()
        for (year in -800..800 step 7) for (month in 1..12) {
            val date = LocalDate.of(year, month, 1)
            for (day in listOf(1, date.lengthOfMonth())) {
                assertEquals((date.withDayOfMonth(day).toEpochDay() - zero).toBigInteger(),
                    gregorianDayIndex(year.toBigInteger(), month, day))
            }
        }
        val huge = BigInteger.TEN.pow(80)
        for (year in listOf(huge, -huge, BigInteger.ZERO, (-401).toBigInteger())) {
            assertEquals(146097.toBigInteger(), gregorianDayIndex(year + 400.toBigInteger(), 1, 1) - gregorianDayIndex(year, 1, 1))
        }
        val period = PartialPeriod(PartialDate(-huge), PartialDate(huge))
        val result = period.durationAt(clock)!!
        assertEquals(huge * 2.toBigInteger(), result.minimum.years)
        assertEquals(result.minimum, result.maximum)
        assertEquals((huge * 2.toBigInteger() / 400.toBigInteger()) * 146097.toBigInteger() * 86400.toBigInteger(), result.minimumSeconds)
        expect("@0/0:1", oneYear, minSeconds = daySeconds(366))
        expect("@0/0/12/31/23/59/59:@0/1/1/1/0/0/0", DurationParts(seconds = 1), minSeconds = BigInteger.ONE)
    }

    @Test fun presentUsesOneInjectedClockAndNeverChangesStoredIdentity() {
        val period = PartialPeriod.decode("@0/2026/12/27/8/0/0:PRESENT")
        val fixed = PartialPeriod(period.first, PartialDate.now(clock))
        val a = period.durationAt(clock)!!
        val b = period.durationAt(clock.plusSeconds(5))!!
        assertEquals(DurationParts(minutes = 21, seconds = 30), a.minimum)
        assertEquals(5.toBigInteger(), b.minimumSeconds - a.minimumSeconds)
        assertEquals(a, fixed.durationAt(clock.plusDays(2)))
        assertNull(period.durationAt(clock.minusDays(1)))
        assertEquals(period, PartialPeriod.decode(period.encode()))
        assertNotEquals(primaryEqualityKey(FieldValue.Period(period)), primaryEqualityKey(FieldValue.Period(fixed)))
        val list = listOf(period, fixed, period)
        assertEquals(primaryEqualityKey(FieldValue.Periods(list)), primaryEqualityKey(FieldValue.Periods(list.reversed())))
        assertNotEquals(primaryEqualityKey(FieldValue.Periods(list)), primaryEqualityKey(FieldValue.Periods(list.dropLast(1))))
        assertEquals(list, PartialPeriod.decodeList(PartialPeriod.encodeList(list)))
        assertFalse(PartialPeriod.canEnd(PartialDate(month = 2), PartialDate(2024)))
        assertFalse(CardValueDraft.valid(FieldType.PERIOD, "@3/12:PRESENT"))
    }

    @Test fun periodSortingUsesExtendedStartGroupsAndStablePrimaryTies() {
        fun card(id: String, raw: String) = BrowsableCard(id, id, CardValueDraft.parse(FieldType.PERIOD, raw))
        val cards = listOf(card("BC", "@0/0:1"), card("AD", "2024:PRESENT"), card("Jan", "@1/1:@1/2"),
            card("Dec", "@1/12:@1/1"), card("Day", "@2/25:@2/5"), card("Early", "@3/1:@3/2"),
            card("Late", "@3/23:@3/2"), card("Minute", "@4/50:@4/10"), card("Second", "@5/59:@5/0"), card("Missing", ""))
        assertEquals(cards.map { it.id }, CardBrowsing.ordered(cards.reversed(), "", false).map { it.id })
        assertEquals(listOf("AD", "BC", "Dec", "Jan", "Day", "Late", "Early", "Minute", "Second", "Missing"),
            CardBrowsing.ordered(cards, "", true).map { it.id })
        assertEquals(9, CardBrowsing.filledCount(cards))
    }

    @Test fun stagedEndpointsRepairWithoutErasingContentAndNowRespectsPrecision() {
        val end = PeriodEnd.Fixed(PartialDate(day = 5, hour = 2))
        val draft = PeriodEntryDraft(PartialDate(2024, 3), end)
        assertFalse(draft.valid)
        assertEquals(end, draft.end)
        assertTrue(draft.canSelectEnd(DateComponent.MONTH))
        assertFalse(draft.canSelectEnd(DateComponent.YEAR))
        assertFalse(draft.canSelectEnd(DateComponent.DAY))
        val month = draft.copy(end = PeriodEnd.Fixed(draft.fixedEnd!!.withComponent(DateComponent.MONTH, 6)!!))
        assertTrue(month.canSelectEnd(DateComponent.YEAR))
        val repaired = month.copy(end = PeriodEnd.Fixed(month.fixedEnd!!.withComponent(DateComponent.YEAR, 2025)!!))
        assertTrue(repaired.canConfirm(clock, null))
        assertEquals(PartialDate(2025, 6, 5, 2), repaired.fixedEnd)
        val finer = repaired.copy(start = PartialDate(month = 3))
        assertFalse(finer.valid)
        assertFalse(finer.canSelectEnd(DateComponent.YEAR))
        assertTrue(finer.fixedEnd!!.canClear(DateComponent.YEAR))
        assertEquals(PartialDate(month = 12, day = 27, hour = 8, minute = 21, second = 30), finer.capturedEnd(clock))
        val noEnd = PeriodEntryDraft(PartialDate(hour = 8, minute = 30), null)
        assertEquals(listOf(DateComponent.HOUR), DateComponent.entries.filter(noEnd::canSelectEnd))
        assertEquals(PartialDate(hour = 8, minute = 21, second = 30), noEnd.capturedEnd(clock))
        assertFalse(noEnd.canUsePresent(clock))
        assertFalse(noEnd.canConfirm(clock, null))
        val empty = PeriodEntryDraft(null, null)
        assertTrue(empty.canConfirm(clock, null))
        assertNull(empty.toPeriod())
        val future = PeriodEntryDraft(PartialDate(2027), PeriodEnd.Present)
        assertFalse(future.canConfirm(clock, null))
        assertTrue(future.canConfirm(clock, future.toPeriod()))
        assertFalse(future.copy(start = PartialDate(month = 1)).valid)
    }

    @Test fun automaticProgressionStopsAtTheFirstAlreadyFilledFinerComponent() {
        val existing = PartialDate(month = 3, day = 5, hour = 12)
        assertNull(nextEmptyDateComponent(existing, DateComponent.MONTH))
        assertNull(nextEmptyDateComponent(existing, DateComponent.DAY))
        assertEquals(DateComponent.MINUTE, nextEmptyDateComponent(existing, DateComponent.HOUR))
        val extended = existing.withComponent(DateComponent.YEAR, 2024)!!
        assertNull(nextEmptyDateComponent(extended, DateComponent.YEAR))
        assertEquals(DateComponent.MONTH, nextEmptyDateComponent(PartialDate(2024), DateComponent.YEAR))
        assertNull(nextEmptyDateComponent(PartialDate(second = 5), DateComponent.SECOND))
    }
}

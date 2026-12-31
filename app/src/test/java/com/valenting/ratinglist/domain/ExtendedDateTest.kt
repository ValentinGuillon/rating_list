package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.util.Locale

class ExtendedDateTest {
    @Test fun allContiguousSpansRoundTripAndAllGapsAreRejected() {
        val sample = listOf(2024, 2, 29, 15, 30, 45)
        var accepted = 0
        for (mask in 0 until 64) {
            val values = sample.mapIndexed { i, value -> value.takeIf { mask and (1 shl i) != 0 } }
            val first = values.indexOfFirst { it != null }
            val last = values.indexOfLast { it != null }
            val valid = first >= 0 && (first..last).all { values[it] != null }
            val result = runCatching { PartialDate(values[0], values[1], values[2], values[3], values[4], values[5]) }
            assertEquals(valid, result.isSuccess)
            if (valid) {
                accepted++
                val date = result.getOrThrow()
                assertEquals(values.map { it?.toBigInteger() }, date.components)
                assertEquals(date, PartialDate.decode(date.encode()))
                assertEquals(DateComponent.entries[first], date.firstComponent)
                assertEquals(DateComponent.entries[last], date.lastComponent)
                for (component in DateComponent.entries) {
                    assertEquals(component.ordinal in (first - 1)..(last + 1), date.canSelect(component))
                    assertEquals(component.ordinal == first || component.ordinal == last, date.canClear(component))
                }
            }
        }
        assertEquals(21, accepted)
    }

    @Test fun boundaryEditingNeverDropsOtherComponentsOrInvalidatesCalendar() {
        val leap = PartialDate(month = 2, day = 29)
        assertTrue(leap.allows(DateComponent.YEAR, 2024))
        assertFalse(leap.allows(DateComponent.YEAR, 2023))
        assertFalse(leap.allows(DateComponent.MONTH, 2 + 11))
        val full = leap.withComponent(DateComponent.YEAR, 2024)!!
        assertFalse(full.canClear(DateComponent.MONTH))
        assertTrue(runCatching { full.withComponent(DateComponent.MONTH, null) }.isFailure)
        assertEquals(leap, full.withComponent(DateComponent.YEAR, null))
        assertTrue(full.canSelect(DateComponent.HOUR))
        assertFalse(full.canSelect(DateComponent.MINUTE))
        val timed = full.withComponent(DateComponent.HOUR, 0)!!
        assertTrue(timed.canSelect(DateComponent.MINUTE))
        assertFalse(timed.canClear(DateComponent.DAY))
        assertFalse(PartialDate(day = 31).allows(DateComponent.MONTH, 4))
        assertTrue(PartialDate(day = 31).allows(DateComponent.MONTH, 12))
        assertNull(PartialDate(second = 0).withComponent(DateComponent.SECOND, null))
        for (raw in listOf("@1/2/30", "@2/32", "@3/24", "@4/60", "@5/60", "@0/2023/2/29/0", "@0/2024", "@3/03", "@6/1", "@2/1/1/1/1/1", "@1//2")) {
            assertFalse(CardValueDraft.valid(FieldType.DATE, raw))
        }
        val raw = "@3/0/0,@1/2/29,@5/0,@3/0/0"
        assertEquals(raw, PartialDate.encodeList(PartialDate.decodeList(raw)))
        assertTrue(CardValueDraft.valid(FieldType.PERIOD, "@1/2/29:@1/3/1"))
        assertTrue(CardValueDraft.valid(FieldType.PERIOD, "2024:@0/2024/2/29/15"))
    }

    @Test fun sortingKeepsCoarsestGroupsInOrderAndReversesOnlyChronology() {
        fun card(id: String, raw: String) = BrowsableCard(id, id, CardValueDraft.parse(FieldType.DATE, raw))
        val cards = listOf(card("yearOld", "2000"), card("yearNew", "2025"),
            card("jan", "@1/1/15"), card("dec", "@1/12"), card("day", "@2/31"),
            card("midnight", "@3/0/0"), card("noon", "@3/12/0"),
            card("minute", "@4/59"), card("second", "@5/0"), card("missing", ""))
        assertEquals(listOf("yearOld", "yearNew", "jan", "dec", "day", "midnight", "noon", "minute", "second", "missing"),
            CardBrowsing.ordered(cards, false).map { it.id })
        assertEquals(listOf("yearNew", "yearOld", "dec", "jan", "day", "noon", "midnight", "minute", "second", "missing"),
            CardBrowsing.ordered(cards, true).map { it.id })
        val tie = cards.map { it.copy(value = FieldValue.Text("same"), primaryValue = it.value) }
        assertEquals(listOf("yearNew", "yearOld", "dec", "jan", "day", "noon", "midnight", "minute", "second", "missing"),
            CardBrowsing.ordered(tie, false, primaryType = FieldType.DATE).map { it.id })
        // Missing finer components compare as legal minima, not as stored values.
        val year = PartialDate(2024)
        val exact = PartialDate(2024, 1, 1, 0, 0, 0)
        assertEquals(0, year.compareForSort(exact, false))
        assertTrue(primaryEqualityKey(FieldValue.Dates(listOf(year))) != primaryEqualityKey(FieldValue.Dates(listOf(exact))))
        assertEquals(primaryEqualityKey(FieldValue.Dates(listOf(year, exact))), primaryEqualityKey(FieldValue.Dates(listOf(exact, year))))
        assertEquals(PartialDate(2000), PartialDate.decodeList("@1/1,2000,@3/0").minOrNull())
    }

    @Test fun formattingNeverInventsPrecisionAndHandlesMidnightAndNoon() {
        fun display(raw: String, clock: Boolean = true, locale: Locale = Locale.ENGLISH, dayLabel: String = "Day") =
            DateDisplay.format(PartialDate.decode(raw), locale, clock, dayLabel)
        assertEquals("December 24", display("@1/12/24"))
        assertEquals("24 Décembre", display("@1/12/24", locale = Locale.FRENCH, dayLabel = "Jour"))
        assertEquals("Day 15", display("@2/15"))
        assertEquals("Jour 15", display("@2/15", locale = Locale.FRENCH, dayLabel = "Jour"))
        assertEquals("15:30", display("@3/15/30"))
        assertEquals("3:30 PM", display("@3/15/30", false))
        assertEquals("12:00 AM", display("@3/0/0", false))
        assertEquals("12:00 PM", display("@3/12/0", false))
        assertEquals("00 h", display("@3/0"))
        assertEquals("12 AM", display("@3/0", false))
        assertEquals("0 min 5 s", display("@4/0/5"))
        assertEquals("0 s", display("@5/0"))
        assertEquals("December 24, 2026, 15:30:45", display("@0/2026/12/24/15/30/45"))
        assertEquals("December 24, 2026, 3:30:45 PM", display("@0/2026/12/24/15/30/45", false))
        assertEquals("24 Décembre 2026, 15:30:45", display("@0/2026/12/24/15/30/45", locale = Locale.FRENCH, dayLabel = "Jour"))
        assertEquals("Day 15, 08 h", display("@2/15/8"))
        assertEquals("December 24, 15:30", display("@1/12/24/15/30"))
        val clock = LocalDateTime.of(2026, 12, 24, 15, 30, 45, 999999999)
        assertEquals("@0/2026/12/24/15/30/45", PartialDate.now(clock).encode())
    }

    @Test fun arbitraryYearsUseTraditionalEraLabelsWithoutAVisibleYearZero() {
        fun year(raw: String, bc: Boolean) = requireNotNull(CalendarYear.parseMagnitude(raw, bc))
        val veryLarge = "12345678901234567890123456789012345678901234567890"
        assertEquals(2017.toBigInteger(), year("2017", false))
        assertEquals(1.toBigInteger(), year("1", false))
        assertEquals(0.toBigInteger(), year("1", true))
        assertEquals((-1).toBigInteger(), year("2", true))
        assertEquals(veryLarge.toBigInteger(), year(veryLarge, false))
        assertEquals(veryLarge.toBigInteger(), CalendarYear.magnitude(year(veryLarge, true)))
        assertEquals(2.toBigInteger(), year("0002", false))
        for (invalid in listOf("", "0", "000", "-2", "+2", "1.5", "1,000", "2/3", " 2")) {
            assertNull(CalendarYear.parseMagnitude(invalid, false))
            assertNull(CalendarYear.parseMagnitude(invalid, true))
        }
        val dates = listOf(PartialDate(year(veryLarge, true), 1, 3), PartialDate(year("2", true)),
            PartialDate(year("1", true)), PartialDate(1), PartialDate(year(veryLarge, false), 2))
        val encoded = PartialDate.encodeList(dates)
        assertEquals(dates, PartialDate.decodeList(encoded))
        assertEquals(dates, dates.reversed().sorted())
        val browsable = dates.mapIndexed { i, date -> BrowsableCard(i.toString(), i.toString(), FieldValue.Dates(listOf(date))) }
        assertEquals(browsable, CardBrowsing.ordered(browsable.reversed(), false))
        assertEquals(browsable.reversed(), CardBrowsing.ordered(browsable, true))
        assertEquals("2 BC", DateDisplay.year(year("2", true), Locale.ENGLISH))
        assertEquals("1 BC", DateDisplay.year(year("1", true), Locale.ENGLISH))
        assertEquals("1", DateDisplay.year(year("1", false), Locale.ENGLISH))
        assertEquals("65,000,000 BC", DateDisplay.year(year("65000000", true), Locale.ENGLISH))
        assertEquals("500 av. J.-C.", DateDisplay.year(year("500", true), Locale.FRENCH))
        assertEquals("1,000,000", DateDisplay.year(year("1000000", false), Locale.ENGLISH))
        assertEquals(veryLarge, DateDisplay.year(year(veryLarge, false), Locale.ENGLISH).replace(",", ""))
        assertEquals("February 29, 1 BC", DateDisplay.format(PartialDate(0, 2, 29), Locale.ENGLISH, true, "Day"))
        assertEquals("@0/0", PartialDate(0).encode())
        assertEquals("@0/-1/2/3/4/5/6", PartialDate(-1, 2, 3, 4, 5, 6).encode())
        for (invalid in listOf("@0/-0", "@0/+1", "@0/-01", "@0/0000", "@0/1", "@0/2024/2", "@1/-2", "@0/10000/4294967297", "@0/-1/2/29")) {
            assertFalse(CardValueDraft.valid(FieldType.DATE, invalid))
        }
    }

    @Test fun leapYearsAndPeriodValidationDoNotNarrowArbitraryYears() {
        val leap = PartialDate(month = 2, day = 29)
        assertTrue(leap.allows(DateComponent.YEAR, 0))
        assertTrue(leap.allows(DateComponent.YEAR, -400))
        assertFalse(leap.allows(DateComponent.YEAR, -100))
        val hugeLeap = "1000000000000000000000000000000000000000000000000000000000".toBigInteger()
        assertTrue(leap.allows(DateComponent.YEAR, hugeLeap))
        assertFalse(leap.allows(DateComponent.YEAR, hugeLeap + 100.toBigInteger()))
        assertTrue(leap.allows(DateComponent.YEAR, -hugeLeap))
        assertFalse(leap.allows(DateComponent.YEAR, -hugeLeap + 100.toBigInteger()))
        assertEquals(leap, leap.withComponent(DateComponent.YEAR, hugeLeap)!!.withComponent(DateComponent.YEAR, null))
        assertTrue(PartialDate(hugeLeap, 2, 29).canSelect(DateComponent.HOUR))
        assertTrue(PartialPeriod.canEnd(PartialDate(0), PartialDate(1)))
        assertTrue(PartialPeriod.canEnd(PartialDate(1), PartialDate(hugeLeap)))
        assertTrue(CardValueDraft.valid(FieldType.PERIOD, "@0/0:1"))
        assertTrue(CardValueDraft.valid(FieldType.PERIOD, "1:9999"))
        assertFalse(runCatching { PartialDate.startingAt(DateComponent.MONTH, "4294967297".toBigInteger()) }.isSuccess)
    }


    @Test fun pickerDefaultsSelectOnlyYearAndPreserveExistingValues() {
        val clock = LocalDateTime.of(2026, 12, 24, 21, 48, 55)
        val expected = listOf(2026.toBigInteger(), null, null, null, null, null)
        val saved = PartialDate(1999, 3, 10, 4, 17, 26)
        for (component in DateComponent.entries) {
            assertEquals(expected[component.ordinal], datePickerStartValue(null, component, clock))
            assertEquals(saved[component], datePickerStartValue(saved, component, clock))
        }
        val leap = PartialDate(month = 2, day = 29)
        assertEquals(2024.toBigInteger(), datePickerStartValue(leap, DateComponent.YEAR, clock))
        assertEquals("@1/2/29", leap.encode())
    }

    @Test fun pickerDefaultsKeepNonYearComponentsEmptyAndChooseNearestLegalYear() {
        val clock = LocalDateTime.of(2025, 1, 31, 23, 59, 59)
        val february = PartialDate(2025, 2)
        assertNull(datePickerStartValue(february, DateComponent.DAY, clock))
        assertEquals("2025-02", february.encode())
        val day31 = PartialDate(day = 31)
        assertNull(datePickerStartValue(day31, DateComponent.MONTH, clock.withMonth(2).withDayOfMonth(28)))
        assertEquals("@2/31", day31.encode())
        val leap = PartialDate(month = 2, day = 29)
        assertEquals(2096.toBigInteger(), datePickerStartValue(leap, DateComponent.YEAR, clock.withYear(2100)))
        assertEquals(2104.toBigInteger(), datePickerStartValue(leap, DateComponent.YEAR, clock.withYear(2101)))
    }

}

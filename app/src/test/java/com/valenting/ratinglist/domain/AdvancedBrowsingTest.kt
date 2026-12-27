package com.valenting.ratinglist.domain

import com.valenting.ratinglist.data.local.*
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class AdvancedBrowsingTest {
    private val now = LocalDateTime.of(2026, 12, 27, 8, 0)
    private fun date(raw: String) = PartialDate.decode(raw)
    private fun period(raw: String) = PartialPeriod.decode(raw)
    private fun number(raw: String) = NumberValues.parseEntry(raw)
    private fun duration(raw: String) = StandaloneDuration.decode(raw)
    private fun dates(vararg raw: String) = FieldValue.Dates(raw.map(::date))
    private fun periods(vararg raw: String) = FieldValue.Periods(raw.map(::period))
    private fun numbers(vararg raw: String) = FieldValue.Numbers(raw.map(::number))

    @Test fun exactNumberSearchUsesMagnitudeWithoutChangingRepresentationSorting() {
        val criterion = SearchCriterion.Number(NumberSearch(number("0.5"), number("0.5")))
        for (raw in listOf("0.5", "1/2", "2/4", "3/6")) assertTrue(criterion.matches(numbers(raw), now))
        assertFalse(criterion.matches(numbers("1/3", "3/4"), now))
        assertTrue(criterion.matches(numbers("3", "1/2"), now))
        assertFalse(criterion.matches(null, now))
        assertTrue(number("2/4") < number("1/2"))
        assertTrue(number("1/2") < number("0.5"))
        assertTrue(SearchCriterion.Number(NumberSearch(lower = number("1/3"))).matches(numbers("3/6"), now))
        assertThrows(IllegalArgumentException::class.java) { NumberSearch(number("1"), number("1/2")) }
    }

    @Test fun rangeAndIndependentDateComponentsMustMatchOneActualEntry() {
        val range = DateSearch(lower = date("1990"), upper = date("2010"))
        assertTrue(range.matches(date("2010-12-31")))
        assertTrue(range.matches(date("1990")))
        assertFalse(range.matches(date("2011")))
        assertFalse(range.matches(date("@1/12/25")))
        val search = DateSearch(listOf(null, 12.toBigInteger(), 25.toBigInteger(), null, null, null))
        val criterion = SearchCriterion.Date(search)
        assertTrue(criterion.matches(dates("2010-12-25", "2020"), now))
        assertFalse(criterion.matches(dates("2010-12-24", "2011-01-25"), now))
        assertFalse(criterion.matches(dates("2010"), now))
        assertTrue(search.matches(date("@1/12/25")))
        assertTrue(DateSearch(lower = date("@1/11"), upper = date("@1/2")).matches(date("@1/1")))
        assertFalse(DateSearch(lower = date("@1/11"), upper = date("@1/2")).matches(date("@1/6")))
        assertFalse(DateSearch(lower = date("2010-06")).matches(date("2010")))
    }

    @Test fun allFivePeriodRelationshipsIncludeBoundariesButDoNotConfuseStartAndEnd() {
        val query = period("2010:2020")
        val cases = listOf(
            "2012:2018" to setOf(PeriodRelation.INSIDE, PeriodRelation.OVERLAPS, PeriodRelation.STARTS_WITHIN, PeriodRelation.ENDS_WITHIN),
            "2005:2025" to setOf(PeriodRelation.CONTAINS, PeriodRelation.OVERLAPS),
            "2005:2015" to setOf(PeriodRelation.OVERLAPS, PeriodRelation.ENDS_WITHIN),
            "2015:2025" to setOf(PeriodRelation.OVERLAPS, PeriodRelation.STARTS_WITHIN),
            "2010:2020" to PeriodRelation.entries.toSet(), "1990:2000" to emptySet(),
            "2020:2021" to setOf(PeriodRelation.OVERLAPS, PeriodRelation.STARTS_WITHIN))
        for ((raw, expected) in cases) for (relation in PeriodRelation.entries)
            assertEquals("$raw $relation", relation in expected, PeriodSearch(query, relation).matches(period(raw), now))
        assertFalse(PeriodSearch(query).matches(period("@1/1:@1/2"), now))
        assertTrue(PeriodSearch(period("2020:2026"), PeriodRelation.STARTS_WITHIN).matches(period("2024:PRESENT"), now))
    }

    @Test fun wrappedPeriodsCompareSharedCyclesAndKeepEndpointsTogether() {
        val query = period("@3/23/0:@3/2/0")
        assertTrue(PeriodSearch(query, PeriodRelation.INSIDE).matches(period("@3/0/30:@3/1/30"), now))
        assertTrue(PeriodSearch(query, PeriodRelation.STARTS_WITHIN).matches(period("@3/1:@3/3"), now))
        assertFalse(PeriodSearch(query, PeriodRelation.STARTS_WITHIN).matches(period("@3/22:@3/1"), now))
        assertTrue(PeriodSearch(query, PeriodRelation.ENDS_WITHIN).matches(period("@3/22:@3/1"), now))
        assertTrue(PeriodSearch(period("@1/12:@1/3"), PeriodRelation.INSIDE).matches(period("@1/2/29:@1/3"), now))
        assertTrue(PeriodSearch(period("@2/30:@2/2"), PeriodRelation.OVERLAPS).matches(period("@2/31:@2/1"), now))
        val sameEntry = SearchCriterion.Period(PeriodSearch(period("2010:2020"), PeriodRelation.STARTS_WITHIN,
            end = DateSearch(components = listOf(2025.toBigInteger(), null, null, null, null, null))))
        assertFalse(sameEntry.matches(periods("2012:2018", "2000:2025"), now))
        assertTrue(sameEntry.matches(periods("2012:2025", "2000:2025"), now))
    }

    @Test fun periodDurationSearchDistinguishesCalendarUnitsFromElapsedRanges() {
        val month = DurationSearch(duration(":1::::"), exact = true)
        for (raw in listOf("@1/1:@1/2", "@1/2:@1/3", "@1/4:@1/5")) assertTrue(month.matches(period(raw), now))
        val atLeast30 = DurationSearch(lower = duration("::30:::"))
        assertFalse(atLeast30.matches(period("@1/2:@1/3"), now))
        assertTrue(atLeast30.matches(period("@1/1:@1/2"), now))
        assertTrue(atLeast30.matches(period("@1/4:@1/5"), now))
        val feb = period("@1/2/1:@1/3")
        assertTrue(DurationSearch(duration("::28:::"), exact = true).matches(feb, now))
        assertTrue(DurationSearch(duration("::29:::"), exact = true).matches(feb, now))
        val between = duration("::28:12::")
        assertFalse(DurationSearch(between, between).matches(feb, now))
        assertTrue(DurationSearch(lower = duration(":::2::"), exact = true).matches(duration("::::120:").comparisonSeconds))
    }

    @Test fun searchCodecIsCanonicalAndPreservesUnicodeAndAllTypedCriteria() {
        val criteria = mapOf(
            "text" to SearchCriterion.Text("Café\n日本語 . | ,"),
            "number" to SearchCriterion.Number(NumberSearch(number("2/4"), number("1"))),
            "date" to SearchCriterion.Date(DateSearch(listOf(null,12.toBigInteger(),null,null,30.toBigInteger(),null),date("1990"),date("2010"))),
            "period" to SearchCriterion.Period(PeriodSearch(period("2010:2020"),PeriodRelation.STARTS_WITHIN, presentOnly=true, duration=DurationSearch(lower=duration("::30:::")))),
            "duration" to SearchCriterion.Duration(DurationSearch(duration(":::2::"),exact=true)),
            "choice" to SearchCriterion.Choices(setOf("a","c")),
            "tags" to SearchCriterion.Tags(setOf("Café", "a.b|c", "Com", "com"),true))
        val token = SearchCodec.encode(criteria)
        assertEquals(criteria, SearchCodec.decode(token))
        assertEquals(token, SearchCodec.encode(criteria.toList().reversed().toMap()))
        assertEquals("", SearchCodec.encode(mapOf("x" to SearchCriterion.Text("  "))))
        assertTrue(runCatching { SearchCodec.decode(token + ".") }.isFailure)
        assertTrue(runCatching { SearchCodec.decode("invalid!") }.isFailure)
        assertEquals(emptyMap<String,SearchCriterion>(), SearchCodec.decode(""))
    }

    @Test fun sortingStrategiesAreIndependentOfDirectionAndCreationOrder() {
        val rows = listOf(BrowsableCard("a","A",numbers("12","3","25"),creationOrder=2),
            BrowsableCard("b","B",numbers("8","30","2"),creationOrder=1),
            BrowsableCard("c","C",numbers("15","20","10"),creationOrder=3),
            BrowsableCard("empty","Empty",null,creationOrder=4))
        val expected = mapOf(EntryOrder.FIRST to listOf("c","a","b"),EntryOrder.LAST to listOf("a","c","b"),
            EntryOrder.MINIMUM to listOf("c","a","b"), EntryOrder.MAXIMUM to listOf("b","a","c"))
        for ((strategy, order) in expected) for (descending in listOf(false,true)) {
            assertEquals((if (descending) order else order.reversed()) + "empty",
                CardBrowsing.ordered(rows,"",descending,options=SortOptions(strategy)).map { it.id })
        }
        assertEquals(listOf("b","a","c","empty"),CardBrowsing.ordered(rows,"",false,added=true).map { it.id })
        assertEquals(listOf("empty","c","a","b"),CardBrowsing.ordered(rows,"",true,added=true).map { it.id })
        val periodRows = listOf(BrowsableCard("a","A",periods("@1/2/1:@1/3")),BrowsableCard("b","B",periods("@2/1:@2/29")),BrowsableCard("c","C",periods("@2/1:@2/31")))
        assertEquals(listOf("c","a","b"),CardBrowsing.ordered(periodRows,"",true,options=SortOptions(EntryOrder.FIRST,PeriodAxis.DURATION),now=now).map { it.id })
    }

    @Test fun multiFieldCriteriaAndRandomEligibilityAreSeparateFromSorting() {
        val fields = listOf(FieldEntity("title","c","Title","title","TEXT",0,true,true),
            FieldEntity("tags","c","Tags","tags","TAGS",1,false),FieldEntity("choice","c","Choice","choice","CHOICE",2,true),
            FieldEntity("date","c","Date","date","DATE",3,true))
        val cards = listOf(CardEntity("a","c",2),CardEntity("b","c",1),CardEntity("c","c",3))
        val values = listOf(FieldValueEntity("a","title","c",textValue="Café"), FieldValueEntity("b","title","c",textValue="Cafe"),FieldValueEntity("c","title","c",textValue="Cafe"),
            FieldValueEntity("a","tags","c",textValue="Comedy\nAdventure"),FieldValueEntity("b","tags","c",textValue="Comedy"),FieldValueEntity("c","tags","c",textValue="Drama"),
            FieldValueEntity("a","choice","c",choiceOptionId="s"), FieldValueEntity("b","choice","c",choiceOptionId="b"),FieldValueEntity("c","choice","c",choiceOptionId="a"),
            FieldValueEntity("a","date","c",textValue="2020"))
        val options = listOf(ChoiceOptionEntity("s","choice","S","s",0),ChoiceOptionEntity("a","choice","A","a",1),ChoiceOptionEntity("b","choice","B","b",2))
        val snapshot = CollectionSnapshot(CollectionEntity("c","C","c"),fields,cards,values,options)
        val criteria = mapOf("title" to SearchCriterion.Text("cafe"),"tags" to SearchCriterion.Tags(setOf("Comedy")),"choice" to SearchCriterion.Choices(setOf("s","b")))
        val result = snapshot.advancedBrowse("date",true,SortOptions.initial(FieldType.DATE),criteria,now)
        assertEquals(listOf("a","b"),result.cards.map { it.id })
        assertEquals(listOf("a"),result.randomCandidates.map { it.id })
        val added = snapshot.advancedBrowse(ADDED_SORT,false,SortOptions.initial(FieldType.TEXT),criteria,now)
        assertEquals(listOf("b","a"),added.cards.map { it.id })
        assertEquals(added.cards,added.randomCandidates)
        assertEquals(criteria,searchAfterSortChange(criteria,"title","date","choice"))
        assertTrue(searchAfterSortChange(mapOf("title" to criteria.getValue("title")),"title","date","choice").isEmpty())
        assertEquals(mapOf("tags" to criteria.getValue("tags")),searchAfterSortChange(mapOf("tags" to criteria.getValue("tags")),"title","date","choice"))
        assertEquals(mapOf("choice" to SearchCriterion.Choices(setOf("s"))),snapshot.sanitizedSearch(mapOf("choice" to SearchCriterion.Choices(setOf("s","missing")),"unknown" to SearchCriterion.Text("x"))))
        assertTrue(snapshot.advancedBrowse("date",false,SortOptions.initial(FieldType.DATE),mapOf("choice" to SearchCriterion.Choices(setOf("b"))),now).randomCandidates.isEmpty())
    }
    @Test fun unknownAddedOrderIsMissingInBothDirectionsAndOnlyForAdded() {
        val field = FieldEntity("title", "c", "Title", "title", "TEXT", 0, true, true)
        val cards = listOf(CardEntity("old-a", "c"), CardEntity("new-b", "c", 2),
            CardEntity("old-b", "c"), CardEntity("new-a", "c", 1))
        val names = mapOf("old-a" to "Alpha", "old-b" to "Beta", "new-a" to "Zulu", "new-b" to "Gamma")
        val snapshot = CollectionSnapshot(CollectionEntity("c", "C", "c"), listOf(field), cards,
            cards.map { FieldValueEntity(it.id, field.id, "c", textValue = names.getValue(it.id)) }, emptyList())
        for (reverse in listOf(false, true)) {
            val result = snapshot.advancedBrowse(ADDED_SORT, reverse, SortOptions.initial(FieldType.TEXT), emptyMap(), now)
            val known = if (reverse) listOf("new-b", "new-a") else listOf("new-a", "new-b")
            assertEquals(known + listOf("old-a", "old-b"), result.cards.map { it.id })
            assertEquals(known, result.randomCandidates.map { it.id })
            assertEquals(known.toSet(), result.filledIds)
            val unknownOnly = snapshot.advancedBrowse(ADDED_SORT, reverse, SortOptions.initial(FieldType.TEXT),
                mapOf(field.id to SearchCriterion.Text("Alpha")), now)
            assertEquals(listOf("old-a"), unknownOnly.cards.map { it.id })
            assertTrue(unknownOnly.randomCandidates.isEmpty())
            val byTitle = snapshot.advancedBrowse(field.id, reverse, SortOptions.initial(FieldType.TEXT), emptyMap(), now)
            assertEquals(cards.map { it.id }.toSet(), byTitle.filledIds)
            assertEquals(4, byTitle.randomCandidates.size)
        }
    }

}

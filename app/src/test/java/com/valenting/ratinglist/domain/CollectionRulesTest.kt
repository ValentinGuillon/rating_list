package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class CollectionRulesTest {
    @Test fun normalizedNames() {
        assertEquals("anime", CollectionRules.nameKey("  ANIME  "))
        assertEquals(CollectionRules.nameKey("Été"), CollectionRules.nameKey("E\u0301TE\u0301"))
        assertNotEquals(CollectionRules.nameKey("café"), CollectionRules.nameKey("cafe"))
        assertThrows(IllegalArgumentException::class.java) { CollectionRules.name("   ") }
    }
    @Test fun exactDecimalAndDefaultRatings() {
        val number = BigDecimal("12345678901234567890.12345000")
        assertEquals(0, number.compareTo(BigDecimal(CollectionRules.number(number))))
        assertEquals(16, CollectionRules.defaultRatings.size)
        assertEquals("S", CollectionRules.defaultRatings.first())
        assertEquals("E-", CollectionRules.defaultRatings.last())
    }
    @Test fun independentYearsAreValidatedAndStoredCanonically() {
        val unordered = listOf(2010, 2001, 2004, 2001)
        assertEquals(listOf(2001, 2004, 2010), CollectionRules.years(unordered))
        assertEquals("2001,2004,2010", CollectionRules.encodeYears(unordered))
        assertEquals(listOf(2001, 2004, 2010), CollectionRules.decodeYears("2001,2004,2010"))
        assertEquals("", CollectionRules.encodeYears(emptyList()))
        assertTrue(CollectionRules.decodeYears("").isEmpty())
        assertEquals(listOf(1, 9999), CollectionRules.years(listOf(9999, 1)))
        assertThrows(IllegalArgumentException::class.java) { CollectionRules.encodeYears(listOf(0)) }
        assertThrows(IllegalArgumentException::class.java) { CollectionRules.encodeYears(listOf(10000)) }
        assertThrows(IllegalArgumentException::class.java) { CollectionRules.decodeYears("2010,2001") }
        assertThrows(IllegalArgumentException::class.java) { CollectionRules.decodeYears("2001,2001") }
        assertThrows(IllegalArgumentException::class.java) { CollectionRules.decodeYears("2001,oops") }
    }

}

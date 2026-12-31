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


}

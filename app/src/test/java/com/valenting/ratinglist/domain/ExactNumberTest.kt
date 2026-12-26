package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.math.BigInteger

class ExactNumberTest {
    @Test fun fractionsAndDecimalsRoundTripWithoutReducingFractionLabels() {
        val raw = "1/3\n2/4\n-3/4\n7/2\n0/9\n0,5\n2/4"
        val value = CardValueDraft.parse(FieldType.NUMBER, raw) as FieldValue.Numbers
        val encoded = "1/3,2/4,-3/4,7/2,0/9,0.5,2/4"
        assertEquals(encoded, NumberValues.encode(value.values))
        assertEquals(value.values, NumberValues.decode(encoded))
        assertEquals(listOf("1/3", "2/4", "-3/4", "7/2", "0/9", "0.5", "2/4"), value.values.map { it.toPlainString() })
        assertEquals("-2/4", NumberValues.parseEntry(" +02 / -004 ").encoded)
        assertEquals("2/4", NumberValues.parseEntry("-2/-4").encoded)
        assertEquals("0/3", NumberValues.parseEntry("-0/3").encoded)
        assertEquals("1E+3", NumberValues.parseEntry("1000").encoded)
    }

    @Test fun rejectsIncompleteFractionsZeroDenominatorsAndNoncanonicalStorage() {
        for (invalid in listOf("1/0", "1/-0", "0/0", "1/", "/2", "/", "1/2/3", "1.5/2", "1/2.5", "NaN", "2 / x", "1\n/2")) {
            assertFalse(CardValueDraft.valid(FieldType.NUMBER, invalid))
        }
        for (invalid in listOf("1/0", "1/-2", "01/2", "1/02", "1 / 2", "+1/2", "-0/2", "1/2,", "1,,2/4", "1.5/2")) {
            assertThrows(IllegalArgumentException::class.java) { NumberValues.decode(invalid) }
        }
    }

    @Test fun duplicateIdentityIsMathematicalButDraftEqualityPreservesRepresentation() {
        fun value(raw: String) = CardValueDraft.parse(FieldType.NUMBER, raw)
        val a = value("2/4\n1/3\n0.5")
        val b = value("1/2\n3/9\n0.50")
        val c = value("1/3\n0.5\n1/2")
        assertNotEquals(a, b)
        assertNotEquals(a, c)
        assertEquals(primaryEqualityKey(a), primaryEqualityKey(b))
        assertEquals(primaryEqualityKey(a), primaryEqualityKey(c))
        assertNotEquals(primaryEqualityKey(a), primaryEqualityKey(value("1/2\n1/3")))
        assertEquals(primaryEqualityKey(value("0/999")), primaryEqualityKey(value("0")))
        assertEquals(primaryEqualityKey(value("-5/2")), primaryEqualityKey(value("-2.5")))
        assertEquals(primaryEqualityKey(value("1000")), primaryEqualityKey(value("1000/1")))
        assertNotEquals(primaryEqualityKey(value("1/3")), primaryEqualityKey(value("0.3333333333333333333333333333")))
    }

    @Test fun sortsFractionsAndDecimalsWithoutRoundingAndMissingValuesRemainLast() {
        val rows = listOf(
            "above" to "0.3333333333333333333333333334",
            "negative" to "-3/4",
            "half" to "1/2\n-99",
            "quarter" to "1/4",
            "third" to "1/3",
            "below" to "0.3333333333333333333333333333",
            "missing" to "",
            "decimal" to "0.4",
            "zero" to "0/2",
            "equivalent" to "2/4",
        ).map { (id, raw) -> BrowsableCard(id, id, CardValueDraft.parse(FieldType.NUMBER, raw)) }
        val ascending = listOf("negative", "zero", "quarter", "below", "third", "above", "decimal", "equivalent", "half", "missing")
        val descending = listOf("equivalent", "half", "decimal", "above", "third", "below", "quarter", "zero", "negative", "missing")
        assertEquals(ascending, CardBrowsing.ordered(rows, "", false).map { it.id })
        assertEquals(descending, CardBrowsing.ordered(rows, "", true).map { it.id })
        assertEquals(9, CardBrowsing.filledCount(rows))
    }

    @Test fun veryLargeFractionsCompareExactlyAndDecimalRoundTripDoesNotExpandStorage() {
        val huge = BigInteger.TEN.pow(120)
        val a = ExactNumber.fraction(huge, huge.add(BigInteger.ONE))
        val b = ExactNumber.fraction(huge.add(BigInteger.ONE), huge.add(BigInteger.TWO))
        val one = ExactNumber.decimal(BigDecimal.ONE)
        assertTrue(a < b)
        assertTrue(b < one)
        assertEquals(listOf(a, b, one), NumberValues.decode(NumberValues.encode(listOf(a, b, one))))
        val largeDecimal = NumberValues.decode("1E+100000").single()
        assertEquals(largeDecimal, NumberValues.parseEntry(largeDecimal.toPlainString()))
    }
}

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

    @Test fun duplicateIdentityPreservesCanonicalRepresentationAndMultiplicity() {
        fun value(raw: String) = CardValueDraft.parse(FieldType.NUMBER, raw)
        fun identity(raw: String) = primaryEqualityKey(value(raw))
        val original = value("2/4\n1/3\n0.5")
        val reordered = value("1/3\n0.50\n2/4")
        assertNotEquals(original, reordered)
        assertEquals(primaryEqualityKey(original), primaryEqualityKey(reordered))
        assertNotEquals(primaryEqualityKey(original), identity("1/2\n3/9\n0.50"))
        assertNotEquals(primaryEqualityKey(original), identity("1/3\n0.5\n2/4\n2/4"))
        val halves = listOf("0.5", "1/2", "2/4")
        assertEquals(halves.size, halves.map(::identity).toSet().size)
        assertEquals(identity("0.5"), identity("0.50"))
        assertEquals(identity("2/4"), identity("-02/-04"))
        assertNotEquals(identity("0/999"), identity("0"))
        assertNotEquals(identity("-5/2"), identity("-2.5"))
        assertNotEquals(identity("1000"), identity("1000/1"))
        assertNotEquals(identity("1/3"), identity("0.3333333333333333333333333333"))
    }

    @Test fun equalMagnitudesSortByUnreducedDenominatorThenDecimal() {
        fun checkOrder(labels: List<String>) {
            val expected = labels.map(NumberValues::parseEntry)
            assertEquals(expected, expected.reversed().sorted())
            for (i in expected.indices) for (j in expected.indices) {
                val comparison = expected[i].compareTo(expected[j]).compareTo(0)
                assertEquals(i.compareTo(j), comparison)
                assertEquals(i == j, expected[i] == expected[j])
            }
        }
        checkOrder(listOf("4/8", "2/4", "1/2", "0.5"))
        checkOrder(listOf("-4/8", "-2/4", "-1/2", "-0.5"))
        checkOrder(listOf("0/100", "0/2", "0/1", "0"))
        checkOrder(listOf("-1", "1/4", "0.4", "2/4", "1/2", "0.5", "3/4", "1", "3/2"))
        checkOrder(listOf("${BigInteger.TEN.pow(120)}/${BigInteger.TWO * BigInteger.TEN.pow(120)}", "1/2", "0.5"))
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
            "halfDecimal" to "0.5",
        ).map { (id, raw) -> BrowsableCard(id, id, CardValueDraft.parse(FieldType.NUMBER, raw)) }
        val ascending = listOf("negative", "zero", "quarter", "below", "third", "above", "decimal", "equivalent", "half", "halfDecimal", "missing")
        val descending = listOf("halfDecimal", "half", "equivalent", "decimal", "above", "third", "below", "quarter", "zero", "negative", "missing")
        assertEquals(ascending, CardBrowsing.ordered(rows, "", false).map { it.id })
        assertEquals(descending, CardBrowsing.ordered(rows, "", true).map { it.id })
        assertEquals(10, CardBrowsing.filledCount(rows))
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

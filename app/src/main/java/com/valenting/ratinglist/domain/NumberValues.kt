package com.valenting.ratinglist.domain

import java.math.BigDecimal
import java.math.BigInteger

/** An exact number with a retained storage/display representation. Fractions are
 * reduced only for numerical comparison, never for identity. Equal numerical
 * values sort by representation: larger denominators first, then decimals. */
class ExactNumber private constructor(
    private val decimal: BigDecimal?,
    private val fraction: Pair<BigInteger, BigInteger>?,
) : Comparable<ExactNumber> {
    val encoded: String = decimal?.toString() ?: requireNotNull(fraction).let { "${it.first}/${it.second}" }

    private val rationalKey: Pair<BigInteger, BigInteger> by lazy {
        val (numerator, denominator) = fraction ?: requireNotNull(decimal).let { value ->
            val scale = value.scale()
            if (scale >= 0) value.unscaledValue() to BigInteger.TEN.pow(scale)
            else value.unscaledValue().multiply(BigInteger.TEN.pow(-scale)) to BigInteger.ONE
        }
        val divisor = numerator.gcd(denominator)
        numerator.divide(divisor) to denominator.divide(divisor)
    }

    fun compareMagnitude(other: ExactNumber): Int {
        if (decimal != null && other.decimal != null) return decimal.compareTo(other.decimal)
        val (a, b) = rationalKey
        val (c, d) = other.rationalKey
        return if (b == d) a.compareTo(c) else a.multiply(d).compareTo(c.multiply(b))
    }

    override fun compareTo(other: ExactNumber): Int {
        val numerical = compareMagnitude(other)
        if (numerical != 0) return numerical
        // The unreduced denominator is significant when exact magnitudes tie.
        val left = fraction?.second
        val right = other.fraction?.second
        return when {
            left == null && right == null -> 0
            left == null -> 1
            right == null -> -1
            else -> right.compareTo(left)
        }
    }

    fun toPlainString(): String = decimal?.toPlainString() ?: encoded
    override fun toString(): String = toPlainString()
    // Draft equality preserves representations as well as list order. In particular,
    // changing 1/2 into 2/4 or 0.5 is a meaningful presentation change.
    override fun equals(other: Any?): Boolean = other is ExactNumber && encoded == other.encoded
    override fun hashCode(): Int = encoded.hashCode()

    companion object {
        fun decimal(value: BigDecimal): ExactNumber {
            require(kotlin.math.abs(value.scale().toLong()) <= 100_000 && value.precision() <= 200_001)
            val normalized = value.stripTrailingZeros()
            require(kotlin.math.abs(normalized.scale().toLong()) <= 100_000 && normalized.precision() <= 100_000)
            return ExactNumber(normalized, null)
        }

        fun fraction(numerator: BigInteger, denominator: BigInteger): ExactNumber {
            require(denominator.signum() != 0) { "Zero denominator" }
            require(numerator.abs().toString().length <= 100_000 && denominator.abs().toString().length <= 100_000)
            val parts = if (denominator.signum() < 0) numerator.negate() to denominator.negate()
                else numerator to denominator
            return ExactNumber(null, parts)
        }
    }
}

/** Ordered exact decimals and fractions. Storage uses canonical tokens separated
 * by commas; editor rows are separate strings so a decimal comma is not a list separator. */
object NumberValues {
    private val decimalInput = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)")
    private val fractionInput = Regex("([+-]?[0-9]+)[ \\t]*/[ \\t]*([+-]?[0-9]+)")

    fun parseEntry(raw: String): ExactNumber {
        val text = raw.trim()
        require(text.length <= 200_005) { "Number is too long" }
        fractionInput.matchEntire(text)?.let { match ->
            val numerator = match.groupValues[1]
            val denominator = match.groupValues[2]
            require(numerator.trimStart('+', '-').length <= 100_000 && denominator.trimStart('+', '-').length <= 100_000)
            return ExactNumber.fraction(BigInteger(numerator), BigInteger(denominator))
        }
        val decimal = text.replace(',', '.')
        require(decimalInput.matches(decimal)) { "Invalid number" }
        return ExactNumber.decimal(BigDecimal(decimal))
    }

    fun encode(values: List<ExactNumber>): String = values.joinToString(",") { it.encoded }

    fun decode(raw: String): List<ExactNumber> {
        if (raw.isEmpty()) return emptyList()
        return raw.split(',').map { token ->
            val value = if ('/' in token) parseEntry(token) else ExactNumber.decimal(BigDecimal(token))
            require(value.encoded == token) { "Noncanonical number" }
            value
        }
    }
}

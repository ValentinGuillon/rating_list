package com.valenting.ratinglist.domain

import java.math.BigInteger

/** An unanchored duration preserves independently entered units, including explicit zeros.
 * Comparison and voluntary normalization use the same exact average Gregorian units. */
data class StandaloneDuration(
    val years: BigInteger? = null, val months: BigInteger? = null, val days: BigInteger? = null,
    val hours: BigInteger? = null, val minutes: BigInteger? = null, val seconds: BigInteger? = null,
) {
    val quantities: List<BigInteger?> get() = listOf(years, months, days, hours, minutes, seconds)

    init {
        require(quantities.any { it != null }) { "Empty duration" }
        require(quantities.filterNotNull().all { it.signum() >= 0 && it.toString().length <= MAX_DIGITS }) {
            "Invalid duration quantity"
        }
    }

    // 365.2425 days/year and exactly one twelfth of that per month.
    val comparisonSeconds: BigInteger get() = quantities.zip(SECONDS_PER_UNIT).fold(BigInteger.ZERO) { total, (amount, multiplier) ->
        total + (amount ?: BigInteger.ZERO) * multiplier
    }

    fun encode(): String = quantities.joinToString(":") { it?.toString().orEmpty() }

    /** Null means an otherwise valid normalization exceeds the practical digit guard. */
    fun normalizedOrNull(): StandaloneDuration? {
        // Decompose the exact comparison magnitude from largest to smallest unit.
        // Average Gregorian months/years are integral seconds, so no rounding is needed.
        var remaining = comparisonSeconds
        val parts = SECONDS_PER_UNIT.map { multiplier ->
            val (whole, remainder) = remaining.divideAndRemainder(multiplier)
            remaining = remainder
            whole
        }
        if (parts.any { it.toString().length > MAX_DIGITS }) return null
        if (parts.all { it.signum() == 0 }) return StandaloneDuration(seconds = BigInteger.ZERO)
        return fromQuantities(parts.map { it.takeIf { amount -> amount.signum() != 0 } })
    }

    companion object {
        const val MAX_DIGITS = 100_000
        private val SECONDS_PER_UNIT = listOf(31556952, 2629746, 86400, 3600, 60, 1).map(Int::toBigInteger)

        fun validInput(raw: String): Boolean = raw.isEmpty() ||
            (raw.length <= MAX_DIGITS && raw.all { it in '0'..'9' })

        private fun fromQuantities(values: List<BigInteger?>): StandaloneDuration {
            require(values.size == 6)
            return StandaloneDuration(values[0], values[1], values[2], values[3], values[4], values[5])
        }

        /** Editor input permits leading zeros, but absence and explicit zero differ. */
        fun fromDraft(values: List<String>): StandaloneDuration? {
            require(values.size == 6 && values.all(::validInput)) { "Invalid duration input" }
            if (values.all(String::isEmpty)) return null
            return fromQuantities(values.map { it.takeIf(String::isNotEmpty)?.toBigInteger() })
        }

        fun decode(raw: String): StandaloneDuration {
            val value = requireNotNull(fromDraft(raw.split(':'))) { "Empty duration" }
            require(value.encode() == raw) { "Noncanonical duration" }
            return value
        }

        fun encodeList(values: List<StandaloneDuration>): String = values.joinToString(",", transform = StandaloneDuration::encode)
        fun decodeList(raw: String): List<StandaloneDuration> = if (raw.isEmpty()) emptyList() else raw.split(',').map(::decode)
    }
}

package com.valenting.ratinglist.ui.screens.card

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.valenting.ratinglist.R
import com.valenting.ratinglist.domain.DateDisplay
import com.valenting.ratinglist.domain.StandaloneDuration
import com.valenting.ratinglist.domain.DurationParts
import com.valenting.ratinglist.domain.PartialPeriod
import com.valenting.ratinglist.domain.PeriodDurationRange
import com.valenting.ratinglist.domain.PeriodEnd
import java.math.BigInteger
import java.util.Locale

internal fun periodLabel(period: PartialPeriod, locale: Locale, use24HourClock: Boolean,
    dayLabel: String, presentLabel: String): String {
    val start = DateDisplay.format(period.first, locale, use24HourClock, dayLabel)
    val end = when (val endpoint = period.end) {
        is PeriodEnd.Fixed -> DateDisplay.format(endpoint.date, locale, use24HourClock, dayLabel)
        PeriodEnd.Present -> presentLabel
    }
    return "$start – $end"
}

private val unitResources = listOf(R.plurals.duration_years, R.plurals.duration_months, R.plurals.duration_days,
    R.plurals.duration_hours, R.plurals.duration_minutes, R.plurals.duration_seconds)

private fun formatDurationUnit(resources: Resources, index: Int, quantity: BigInteger, label: String = quantity.toString()): String {
    // Never narrow a huge year/day count to Int. Only its plural category is needed.
    val count = if (quantity <= Int.MAX_VALUE.toBigInteger()) quantity.toInt() else 2
    return resources.getQuantityString(unitResources[index], count, label)
}

@Composable
private fun durationUnit(index: Int, quantity: BigInteger, label: String = quantity.toString()): String =
    formatDurationUnit(LocalResources.current, index, quantity, label)

internal fun standaloneDurationLabel(value: StandaloneDuration, resources: Resources): String =
    value.quantities.mapIndexedNotNull { index, quantity ->
        quantity?.let { formatDurationUnit(resources, index, it) }
    }.joinToString(", ")

@Composable
private fun durationLabel(parts: DurationParts): String {
    val labels = mutableListOf<String>()
    for ((index, quantity) in parts.quantities.withIndex()) {
        if (quantity.signum() != 0) labels += durationUnit(index, quantity)
    }
    return if (labels.isEmpty()) durationUnit(5, BigInteger.ZERO) else labels.joinToString(", ")
}

@Composable
internal fun durationRangeLabel(range: PeriodDurationRange?): String {
    if (range == null) return stringResource(R.string.period_duration_unavailable)
    val low = range.minimum
    val high = range.maximum
    if (low == high) return durationLabel(low)
    val a = low.quantities
    val b = high.quantities
    // Compact the usual single-unit range: "28 to 29 days", not two repeated labels.
    val populated = a.indices.filter { a[it].signum() != 0 || b[it].signum() != 0 }
    if (populated.size == 1) {
        val index = populated.single()
        val label = stringResource(R.string.duration_range, a[index].toString(), b[index].toString())
        return durationUnit(index, b[index], label)
    }
    return stringResource(R.string.duration_range, durationLabel(low), durationLabel(high))
}

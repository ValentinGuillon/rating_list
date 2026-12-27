package com.valenting.ratinglist.domain

import java.time.LocalDateTime

/** A dynamic end is distinct from a missing draft endpoint and from a captured Now. */
sealed interface PeriodEnd {
    data class Fixed(val date: PartialDate) : PeriodEnd
    data object Present : PeriodEnd

    fun encode(): String = when (this) {
        is Fixed -> date.encode()
        Present -> "PRESENT"
    }

    companion object {
        fun decode(raw: String): PeriodEnd = if (raw == "PRESENT") Present else Fixed(PartialDate.decode(raw))
    }
}

/** Stable identity is independent of the current time or the calculated duration. */
data class PartialPeriod(val first: PartialDate, val end: PeriodEnd) : Comparable<PartialPeriod> {
    constructor(first: PartialDate, latest: PartialDate) : this(first, PeriodEnd.Fixed(latest))

    init {
        require(when (end) {
            is PeriodEnd.Fixed -> canEnd(first, end.date)
            PeriodEnd.Present -> first.year != null
        }) { "Incompatible period endpoints" }
    }

    override fun compareTo(other: PartialPeriod): Int = first.compareTo(other.first).takeIf { it != 0 }
        ?: when (val endpoint = end) {
            is PeriodEnd.Fixed -> when (val otherEnd = other.end) {
                is PeriodEnd.Fixed -> endpoint.date.compareTo(otherEnd.date)
                PeriodEnd.Present -> -1
            }
            PeriodEnd.Present -> if (other.end == PeriodEnd.Present) 0 else 1
        }

    fun encode(): String = "${first.encode()}:${end.encode()}"
    fun durationAt(now: LocalDateTime): PeriodDurationRange? = when (end) {
        is PeriodEnd.Fixed -> periodDuration(first, end.date)
        PeriodEnd.Present -> periodDuration(first, PartialDate.now(now))
    }

    companion object {
        fun canEnd(first: PartialDate, latest: PartialDate): Boolean = compatiblePeriod(first, latest)

        fun decode(raw: String): PartialPeriod {
            val parts = raw.split(':')
            require(parts.size == 2) { "Expected two endpoints" }
            return PartialPeriod(PartialDate.decode(parts[0]), PeriodEnd.decode(parts[1]))
                .also { require(it.encode() == raw) { "Noncanonical period" } }
        }
        fun encodeList(values: List<PartialPeriod>): String = values.joinToString(",") { it.encode() }
        fun decodeList(raw: String): List<PartialPeriod> {
            if (raw.isEmpty()) return emptyList()
            return raw.split(',').map(::decode).also { require(encodeList(it) == raw) }
        }
    }
}

/** Cross-endpoint incompatibility is permitted while editing, but never persisted. */
internal data class PeriodEntryDraft(val start: PartialDate?, val end: PeriodEnd?) {
    val fixedEnd: PartialDate? get() = (end as? PeriodEnd.Fixed)?.date
    val empty: Boolean get() = start == null && end == null
    val valid: Boolean get() = if (empty) true else start != null && when (end) {
        is PeriodEnd.Fixed -> PartialPeriod.canEnd(start, end.date)
        PeriodEnd.Present -> start.year != null
        null -> false
    }

    fun canSelectEnd(component: DateComponent): Boolean {
        val required = start?.firstComponent ?: return false
        if (end == PeriodEnd.Present) return false
        val date = fixedEnd ?: return component == required
        return when {
            // Repair a missing coarse component one adjacent step at a time.
            date.firstComponent.ordinal > required.ordinal -> component.ordinal == date.firstComponent.ordinal - 1
            // Explicitly clear surplus coarse components using the boundary X controls.
            date.firstComponent.ordinal < required.ordinal -> false
            else -> component.ordinal >= required.ordinal && date.canSelect(component)
        }
    }

    fun canUsePresent(now: LocalDateTime): Boolean = start?.let {
        it.year != null && it.compareForSort(PartialDate.now(now), false) <= 0
    } == true

    fun canConfirm(now: LocalDateTime, original: PartialPeriod?): Boolean = valid &&
        (end != PeriodEnd.Present || canUsePresent(now) ||
            (original?.first == start && original?.end == end))

    fun toPeriod(): PartialPeriod? = if (empty) null else PartialPeriod(requireNotNull(start), requireNotNull(end))

    fun capturedEnd(now: LocalDateTime): PartialDate? {
        val first = start?.firstComponent ?: return null
        var date = PartialDate.now(now)
        for (component in DateComponent.entries.take(first.ordinal)) {
            date = requireNotNull(date.withComponent(component, null))
        }
        return date
    }
}

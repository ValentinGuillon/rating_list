package com.valenting.ratinglist.domain

/** Positional draft rows may be empty; persistence never contains empty rows.
 * Identical values remain separate entries, and all mutations are by row index. */
object MultipleEntryDraft {
    fun supports(type: FieldType): Boolean = type in listOf(FieldType.NUMBER,
        FieldType.DATE, FieldType.DATES, FieldType.PERIOD, FieldType.PERIODS, FieldType.DURATION)

    private fun separator(type: FieldType): Char {
        require(supports(type))
        return if (type == FieldType.NUMBER) '\n' else ','
    }

    fun rows(type: FieldType, raw: String): List<String> = raw.split(separator(type))
    fun join(type: FieldType, rows: List<String>): String = rows.joinToString(separator(type).toString())
    fun filledRows(type: FieldType, raw: String): List<String> = rows(type, raw).filter { it.isNotBlank() }
    fun hasContent(type: FieldType, raw: String): Boolean =
        if (supports(type)) filledRows(type, raw).isNotEmpty() else raw.isNotBlank()

    fun insertBelow(rows: List<String>, index: Int): List<String> {
        require(index in rows.indices && rows[index].isNotBlank())
        return rows.toMutableList().apply { add(index + 1, "") }
    }
    fun remove(rows: List<String>, index: Int): List<String> {
        require(index in rows.indices)
        return rows.filterIndexed { i, _ -> i != index }.ifEmpty { listOf("") }
    }
    fun move(rows: List<String>, index: Int, delta: Int): List<String> {
        require(index in rows.indices && delta in listOf(-1, 1) && index + delta in rows.indices)
        return rows.toMutableList().apply { add(index + delta, removeAt(index)) }
    }
    fun replace(rows: List<String>, index: Int, value: String): List<String> {
        require(index in rows.indices)
        return rows.mapIndexed { i, previous -> if (i == index) value else previous }
    }
}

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

    /** Empty raw text represents either no rows or one explicitly opened blank
     * number input. That distinction belongs only to the editor draft. */
    fun numberEditorRows(raw: String, hasSingleEmptyRow: Boolean): List<String> =
        if (raw.isEmpty() && !hasSingleEmptyRow) emptyList() else rows(FieldType.NUMBER, raw)

    fun appendBlank(rows: List<String>): List<String> {
        require(rows.none { it.isBlank() })
        return rows + ""
    }
    fun remove(rows: List<String>, index: Int): List<String> {
        require(index in rows.indices)
        return rows.filterIndexed { i, _ -> i != index }
    }
    fun move(rows: List<String>, index: Int, delta: Int): List<String> {
        require(index in rows.indices && delta in listOf(-1, 1) && index + delta in rows.indices)
        return rows.toMutableList().apply { add(index + delta, removeAt(index)) }
    }
    /** Commit a staged Date/Period/Duration selection without storing placeholders.
     * The index at the end appends; null clears an existing row or adds nothing. */
    fun commitSelection(rows: List<String>, index: Int, value: String?): List<String> {
        require(index in 0..rows.size && rows.none { it.isBlank() })
        require(value == null || value.isNotBlank())
        return when {
            index == rows.size -> if (value == null) rows else rows + value
            value == null -> rows.filterIndexed { i, _ -> i != index }
            else -> replace(rows, index, value)
        }
    }

    fun replace(rows: List<String>, index: Int, value: String): List<String> {
        require(index in rows.indices)
        return rows.mapIndexed { i, previous -> if (i == index) value else previous }
    }
}

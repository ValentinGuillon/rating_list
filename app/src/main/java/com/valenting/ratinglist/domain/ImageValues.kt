package com.valenting.ratinglist.domain

/** An ordered field of distinct content-addressed image files. No URI or filename
 * supplied by a document provider ever enters Room or a backup path. */
object ImageValues {
    private val digest = Regex("[0-9a-f]{64}")
    fun validHash(hash: String): Boolean = digest.matches(hash)
    fun encode(hashes: List<String>): String {
        require(hashes.all(::validHash) && hashes.distinct().size == hashes.size) { "Invalid image references" }
        return hashes.joinToString(",")
    }
    fun decode(raw: String): List<String> = if (raw.isEmpty()) emptyList() else raw.split(',').also {
        require(encode(it) == raw)
    }
    data class Addition(val hashes: List<String>, val added: Int, val duplicates: Int)
    fun append(existing: List<String>, selected: List<String>): Addition {
        encode(existing)
        require(selected.all(::validHash))
        val result = (existing + selected).distinct()
        val added = result.size - existing.size
        return Addition(result, added, selected.size - added)
    }
}

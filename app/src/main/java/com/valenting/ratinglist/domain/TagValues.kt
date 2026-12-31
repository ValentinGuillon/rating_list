package com.valenting.ratinglist.domain

/** Ordered, single-line labels. Newlines delimit entries, never occur in a label.
 * Identity is case-sensitive after trimming and NFC normalization; discovery is not. */
object TagValues {
    fun key(label: String): String = CollectionRules.name(label)

    fun encode(labels: List<String>): String {
        val clean = labels.map(::key)
        require(clean.distinct().size == clean.size) { "Duplicate tag" }
        return clean.joinToString("\n")
    }

    fun decode(raw: String): List<String> {
        if (raw.isEmpty()) return emptyList()
        val labels = raw.split('\n')
        require(encode(labels) == raw) { "Invalid tag list" }
        return labels
    }

    fun vocabulary(labels: Iterable<String>): List<String> = labels.distinctBy(::key)
        .sortedWith(compareBy(::browseTextKey, ::key))

    /** Exact spelling, case/accent-insensitive whole match, prefix, then substring. */
    fun suggestions(query: String, vocabulary: List<String>, excluded: Set<String> = emptySet()): List<String> {
        val needle = browseTextKey(query.trim())
        val exact = runCatching { key(query) }.getOrNull()
        return vocabulary(vocabulary).filter { key(it) !in excluded && needle in browseTextKey(it) }
            .sortedWith(compareBy<String>({ when {
                key(it) == exact -> 0
                browseTextKey(it) == needle -> 1
                browseTextKey(it).startsWith(needle) -> 2
                else -> 3
            } }, ::browseTextKey, ::key))
    }

    fun matches(labels: List<String>, selected: Set<String>, requireAll: Boolean): Boolean {
        if (selected.isEmpty()) return true
        val present = labels.map(::key).toSet()
        return if (requireAll) present.containsAll(selected) else selected.any { it in present }
    }
}

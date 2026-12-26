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

    // A leading newline cannot occur in a valid label. Explicit mode markers also
    // prevent the former case-folded development filter keys from being revived.
    private const val ANY_PREFIX = "\nANY\n"
    private const val ALL_PREFIX = "\nALL\n"

    fun filterToken(keys: Set<String>, requireAll: Boolean = false): String? {
        val canonical = keys.map(::key).distinct().sorted().joinToString("\n")
        return canonical.takeIf { it.isNotEmpty() }?.let { (if (requireAll) ALL_PREFIX else ANY_PREFIX) + it }
    }

    fun isCurrentFilterToken(token: String?): Boolean =
        token == null || token.startsWith(ANY_PREFIX) || token.startsWith(ALL_PREFIX)

    fun filterRequiresAll(token: String?): Boolean = token?.startsWith(ALL_PREFIX) == true

    fun filterKeys(token: String?): Set<String> {
        if (token == null) return emptySet()
        require(isCurrentFilterToken(token)) { "Invalid tag filter" }
        val prefix = if (filterRequiresAll(token)) ALL_PREFIX else ANY_PREFIX
        val keys = decode(token.removePrefix(prefix)).toSet()
        require(keys.isNotEmpty() && filterToken(keys, filterRequiresAll(token)) == token) { "Invalid tag filter" }
        return keys
    }

    fun matches(labels: List<String>, selected: Set<String>, requireAll: Boolean): Boolean {
        if (selected.isEmpty()) return true
        val present = labels.map(::key).toSet()
        return if (requireAll) present.containsAll(selected) else selected.any { it in present }
    }
}

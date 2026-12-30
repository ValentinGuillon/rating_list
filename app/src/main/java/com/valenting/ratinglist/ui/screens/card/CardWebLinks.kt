package com.valenting.ratinglist.ui.screens.card

import java.net.IDN
import java.net.URI
import java.util.Locale

/** Half-open UTF-16 offsets into the original saved/displayed value. The value itself is never rewritten. */
internal data class CardWebLink(val start: Int, val end: Int, val url: String)

private val webCandidate = Regex(
    """(?<![\p{L}\p{N}_@./:%+#?=&-])(?:https?://|www\.)[^\s\p{Z}\p{Cc}<>"\u201c\u201d\u2018\u2019]+""",
    RegexOption.IGNORE_CASE,
)

/** Recognize explicit HTTP(S) addresses and www. addresses only, not email or arbitrary schemes. */
internal fun cardWebLinks(value: String): List<CardWebLink> = webCandidate.findAll(value).mapNotNull { match ->
    val candidate = trimLinkEnding(match.value)
    val url = webDestination(candidate) ?: return@mapNotNull null
    CardWebLink(match.range.first, match.range.first + candidate.length, url)
}.toList()

private fun trimLinkEnding(candidate: String): String {
    // Keep balanced parentheses/brackets in paths and IPv6 hosts; remove surrounding prose punctuation.
    val openings = "([{"
    val closings = ")]}"
    val balance = IntArray(openings.length)
    for (char in candidate) {
        val open = openings.indexOf(char)
        val close = closings.indexOf(char)
        if (open >= 0) balance[open]++
        if (close >= 0) balance[close]--
    }
    var end = candidate.length
    while (end > 0) {
        val char = candidate[end - 1]
        val close = closings.indexOf(char)
        when {
            char in ".,;:!?'\u2026" -> end--
            close >= 0 && balance[close] < 0 -> { balance[close]++; end-- }
            else -> break
        }
    }
    return candidate.substring(0, end)
}

private fun webDestination(candidate: String): String? {
    val normalized = when {
        candidate.startsWith("www.", ignoreCase = true) -> "https://$candidate"
        candidate.startsWith("https://", ignoreCase = true) -> "https://" + candidate.substring(8)
        candidate.startsWith("http://", ignoreCase = true) -> "http://" + candidate.substring(7)
        else -> return null
    }
    return try {
        var uri = URI(normalized)
        val authority = uri.rawAuthority ?: return null
        // Do not turn misleading user-info addresses into clickable links.
        if ('@' in authority) return null
        if (uri.host == null) {
            // java.net.URI does not expose a host for Unicode domain names; convert just the host.
            val host = authority.substringBeforeLast(':', authority)
            if (host.none { it.code > 127 }) return null
            val ascii = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT)
            val start = normalized.indexOf("://") + 3
            uri = URI(normalized.replaceRange(start, start + host.length, ascii))
        }
        uri = uri.parseServerAuthority()
        if (uri.host.isNullOrEmpty() || uri.port > 65535) null else uri.toASCIIString()
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: java.net.URISyntaxException) {
        null
    }
}

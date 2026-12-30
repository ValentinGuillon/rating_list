package com.valenting.ratinglist.ui.screens.card

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CardWebLinksTest {
    private fun assertLinks(value: String, vararg expected: Pair<String, String>) {
        val links = cardWebLinks(value)
        assertEquals(expected.toList(), links.map { value.substring(it.start, it.end) to it.url })
        assertTrue(links.zipWithNext().all { (left, right) -> left.end <= right.start })
    }

    @Test fun explicitHttpAndWwwLinksPreserveDisplayedText() {
        assertLinks("Read HTTP://example.com/a?x=1&y=two#part or www.example.org.",
            "HTTP://example.com/a?x=1&y=two#part" to "http://example.com/a?x=1&y=two#part",
            "www.example.org" to "https://www.example.org")
    }

    @Test fun multipleLinesAndRepeatedLinksKeepExactOffsets() {
        val value = "First line\nhttps://example.com\nSecond line: https://example.com\nLast line"
        val links = cardWebLinks(value)
        val url = "https://example.com"
        assertEquals(listOf(CardWebLink(value.indexOf(url), value.indexOf(url) + url.length, url),
            CardWebLink(value.lastIndexOf(url), value.lastIndexOf(url) + url.length, url)), links)
    }

    @Test fun surroundingPunctuationIsNotPartOfLinkButBalancedPathIs() {
        assertLinks("(https://example.com/Film_(2026)), \"https://example.org/a%20b\"; 'www.example.net'…",
            "https://example.com/Film_(2026)" to "https://example.com/Film_(2026)",
            "https://example.org/a%20b" to "https://example.org/a%20b",
            "www.example.net" to "https://www.example.net")
        assertLinks("[http://[::1]:8080/path].", "http://[::1]:8080/path" to "http://[::1]:8080/path")
    }

    @Test fun unsupportedOrMalformedAddressesRemainOrdinaryText() {
        assertLinks("hello example.com user@www.example.org ftp://www.example.com " +
            "javascript:https://example.com https:// https://user@example.com " +
            "https://example.com:99999 https://example.com/%ZZ nothttps://example.com")
    }

    @Test fun unicodeDomainAndPathAreOpenedWithoutChangingDisplay() {
        assertLinks("Voir https://exémple.fr/café.",
            "https://exémple.fr/café" to "https://xn--exmple-cva.fr/caf%C3%A9")
    }

    @Test fun offsetsUseUtf16AndEmptyValuesHaveNoLinks() {
        val value = "\uD83C\uDFAC https://example.com/film"
        val link = cardWebLinks(value).single()
        assertEquals(3, link.start)
        assertEquals(value.length, link.end)
        assertLinks("")
        assertLinks("A regular description.\nAnother line.")
    }
}

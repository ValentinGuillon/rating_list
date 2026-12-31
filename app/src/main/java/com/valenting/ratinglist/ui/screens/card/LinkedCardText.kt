package com.valenting.ratinglist.ui.screens.card

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import com.valenting.ratinglist.R
import com.valenting.ratinglist.ui.components.copyLinkOnHold
import com.valenting.ratinglist.ui.components.rememberLinkCopier
import com.valenting.ratinglist.ui.theme.RatingListTokens

/** Resolve only glyphs on the touched visual line, not a cursor offset in surrounding whitespace. */
internal fun linkAtPosition(layout: TextLayoutResult, links: List<CardWebLink>, position: Offset): String? {
    if (position.x < 0f || position.x >= layout.size.width ||
        position.y < 0f || position.y >= layout.size.height) return null
    val line = layout.getLineForVerticalPosition(position.y)
    val start = layout.getLineStart(line)
    val end = layout.getLineEnd(line, visibleEnd = true)
    // The nearest cursor can be on either side of the touched glyph (including
    // the exclusive end of a link). Check the actual glyph bounds, and fall
    // back to the touched line for bidirectional runs and clustered characters.
    val offset = layout.getOffsetForPosition(position)
    for (link in links) {
        val first = maxOf(start, link.start)
        val last = minOf(end, link.end)
        if (first >= last) continue
        for (index in intArrayOf(offset, offset - 1)) {
            if (index in first until last && layout.getBoundingBox(index).contains(position)) return link.url
        }
        for (index in first until last) {
            if (index != offset && index != offset - 1 && layout.getBoundingBox(index).contains(position)) return link.url
        }
    }
    return null
}

/** Native link taps and hold-to-copy; the enclosing field owns Quick Edit elsewhere. */
@Composable
internal fun LinkedCardText(value: String, enabled: Boolean, modifier: Modifier = Modifier) {
    val links = remember(value) { cardWebLinks(value) }
    val colors = RatingListTokens.colors
    if (links.isEmpty()) {
        Text(value, modifier = modifier, style = MaterialTheme.typography.titleLarge,
            color = colors.text, textAlign = TextAlign.Center)
        return
    }
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val unavailable = stringResource(R.string.card_link_open_failed)
    val active = rememberUpdatedState(enabled)
    val annotated = remember(value, links, enabled, colors.archive, uriHandler, context, unavailable) {
        val style = SpanStyle(color = colors.archive, textDecoration = TextDecoration.Underline)
        buildAnnotatedString {
            append(value)
            for (link in links) {
                if (enabled) {
                    addLink(LinkAnnotation.Url(link.url, TextLinkStyles(style = style)) {
                        if (active.value) {
                            try {
                                uriHandler.openUri(link.url)
                            } catch (_: IllegalArgumentException) {
                                Toast.makeText(context, unavailable, Toast.LENGTH_SHORT).show()
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, unavailable, Toast.LENGTH_SHORT).show()
                            } catch (_: SecurityException) {
                                Toast.makeText(context, unavailable, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }, link.start, link.end)
                } else {
                    // Preserve the appearance during a card transition without exposing stale link actions.
                    addStyle(style, link.start, link.end)
                }
            }
        }
    }
    val layout = remember(value) { mutableStateOf<TextLayoutResult?>(null) }
    val copy = rememberLinkCopier()
    val copyLabel = stringResource(R.string.action_copy_link)
    val linkGestures = if (enabled) Modifier.copyLinkOnHold(value, { position ->
        layout.value?.takeIf { active.value && it.layoutInput.text.text == value }
            ?.let { linkAtPosition(it, links, position) }
    }, copy).semantics {
        customActions = links.map { link ->
            CustomAccessibilityAction("$copyLabel: ${value.substring(link.start, link.end)}") {
                active.value && copy(link.url)
            }
        }
    } else Modifier
    Text(annotated, modifier = modifier.then(linkGestures), style = MaterialTheme.typography.titleLarge,
        color = colors.text, textAlign = TextAlign.Center, onTextLayout = { layout.value = it })
}

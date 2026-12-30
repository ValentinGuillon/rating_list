package com.valenting.ratinglist.ui.screens.card

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import com.valenting.ratinglist.R
import com.valenting.ratinglist.ui.theme.RatingListTokens

/** Native link hit targets consume link taps; the enclosing field still owns Quick Edit elsewhere. */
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
    Text(annotated, modifier = modifier, style = MaterialTheme.typography.titleLarge,
        color = colors.text, textAlign = TextAlign.Center)
}

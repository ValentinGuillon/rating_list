package com.valenting.ratinglist.ui.development

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.valenting.ratinglist.ui.components.scrollDirectionHints
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.RatingListCard
import com.valenting.ratinglist.ui.theme.RatingListTheme
import com.valenting.ratinglist.ui.theme.RatingListTokens

/** Temporary diagnostic screen, not the final Home screen or stored collection data. */
@Composable
fun ThemePreviewScreen(darkTheme: Boolean, onToggleTheme: () -> Unit) {
    val colors = RatingListTokens.colors
    var primarySelected by rememberSaveable { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    Scaffold(containerColor = colors.background) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .scrollDirectionHints(scrollState)
                .verticalScroll(scrollState)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.dev_theme_preview),
                style = MaterialTheme.typography.titleLarge,
                color = colors.text,
            )
            Text(stringResource(R.string.dev_preview_notice), color = colors.muted)
            RatingListButton(
                label = stringResource(if (darkTheme) R.string.light_mode else R.string.dark_mode),
                onClick = onToggleTheme,
                modifier = Modifier.fillMaxWidth(),
            )
            Surface(color = colors.bar, shape = MaterialTheme.shapes.medium) {
                Text(
                    text = stringResource(R.string.dev_navigation_bar),
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    textAlign = TextAlign.Center,
                    color = colors.text,
                )
            }
            RatingListCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(stringResource(R.string.dev_collection), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.dev_card_count), color = colors.text)
                }
            }
            RatingListCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.dev_card_name), modifier = Modifier.weight(1f))
                    Surface(color = colors.primary, contentColor = colors.onPrimary, shape = MaterialTheme.shapes.small) {
                        Text("S", modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                    }
                }
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = colors.input,
                contentColor = colors.text,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, colors.border),
            ) {
                Text(stringResource(R.string.dev_input_surface), modifier = Modifier.padding(16.dp))
            }
            Text(stringResource(R.string.dev_duplicate), color = colors.duplicate)
            Text(stringResource(R.string.dev_archive), color = colors.archive)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RatingListButton(
                    label = stringResource(R.string.dev_standard),
                    onClick = { primarySelected = false },
                    modifier = Modifier.weight(1f),
                )
                RatingListButton(
                    label = stringResource(R.string.dev_primary),
                    onClick = { primarySelected = true },
                    modifier = Modifier.weight(1f),
                    primary = true,
                )
            }
            Text(
                stringResource(if (primarySelected) R.string.dev_primary_selected else R.string.dev_standard_selected),
                color = colors.muted,
            )
        }
    }
}

@Preview(showBackground = true, name = "Light palette")
@Composable
private fun LightPalettePreview() {
    RatingListTheme(darkTheme = false) { ThemePreviewScreen(false) {} }
}

@Preview(showBackground = true, name = "Dark palette")
@Composable
private fun DarkPalettePreview() {
    RatingListTheme(darkTheme = true) { ThemePreviewScreen(true) {} }
}

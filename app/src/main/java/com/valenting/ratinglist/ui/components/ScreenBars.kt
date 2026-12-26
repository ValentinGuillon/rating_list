package com.valenting.ratinglist.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.ui.theme.RatingListTokens

@Composable
fun ScreenTopBar(title: String = "", onBack: () -> Unit, backEnabled: Boolean = true,
                 actionWidth: Dp = 48.dp, action: @Composable (() -> Unit)? = null) {
    val colors = RatingListTokens.colors
    Surface(color = colors.bar, contentColor = colors.text) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(64.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, enabled = backEnabled, modifier = Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.action_back))
            }
            Text(title, modifier = Modifier.weight(1f).padding(horizontal = 4.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box(Modifier.width(actionWidth).height(48.dp), contentAlignment = Alignment.Center) { action?.invoke() }
        }
    }
}

@Composable
fun ScreenBottomBar(content: @Composable RowScope.() -> Unit) {
    val colors = RatingListTokens.colors
    Surface(color = colors.bar, contentColor = colors.text) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 22.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            content = content)
    }
}


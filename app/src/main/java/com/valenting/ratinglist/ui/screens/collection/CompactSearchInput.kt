package com.valenting.ratinglist.ui.screens.collection

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.valenting.ratinglist.ui.components.CompactTextInput

/** Keep the search-specific API while sharing the compact input layout. */
@Composable
internal fun CompactSearchInput(value: String, onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier, label: String? = null, hint: String? = null,
    enabled: Boolean = true, trailing: (@Composable () -> Unit)? = null) {
    CompactTextInput(value, onValueChange, modifier, label, hint, enabled, trailing)
}

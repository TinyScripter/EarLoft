package de.kleinabersmart.earloft.ui.components

import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextOverflow

/** First row of a menu: what it is about, not tappable, with a line below. */
@Composable
fun MenuTitle(title: String) {
    DropdownMenuItem(
        text = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        onClick = {},
        enabled = false,
        colors = MenuDefaults.itemColors(disabledTextColor = MaterialTheme.colorScheme.primary),
    )
    HorizontalDivider()
}

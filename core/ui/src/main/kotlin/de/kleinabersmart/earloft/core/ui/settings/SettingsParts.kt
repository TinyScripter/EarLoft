package de.kleinabersmart.earloft.core.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.model.MobileStreamQuality
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.ui.R
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import de.kleinabersmart.earloft.core.ui.components.LocalPageMaxWidth
import de.kleinabersmart.earloft.core.ui.components.pageBarHeight

/** Frame of a settings subpage: title bar with Back, below it the scrollable list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsPage(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    Column(modifier.fillMaxSize().readableWidth(LocalPageMaxWidth.current)) {
        TopAppBar(
            title = { Text(title) },
            navigationIcon = { BackButton(onBack) },
            expandedHeight = pageBarHeight(),
        )
        LazyColumn(Modifier.navigationBarsPadding(), state = listState, contentPadding = PaddingValues(bottom = 16.dp), content = content)
    }
}

/** The whole row toggles (larger touch target, one element for screen readers). [summary] `null`: only the title. */
@Composable
fun SwitchRow(
    title: String,
    summary: String?,
    icon: Int,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = summary?.let { { Text(it) } },
        leadingContent = { Icon(painterResource(icon), contentDescription = null) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        colors = if (enabled) {
            ListItemDefaults.colors()
        } else {
            ListItemDefaults.colors(
                headlineColor = MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA),
                supportingColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = DISABLED_ALPHA),
                leadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = DISABLED_ALPHA),
            )
        },
        modifier = Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
    )
}

const val DISABLED_ALPHA = 0.38f

/** Name of an area as in the settings overview. */
fun areaTitle(area: SpokenMode): Int = when (area) {
    SpokenMode.MUSIC -> R.string.settings_music
    SpokenMode.PODCASTS -> R.string.settings_podcasts
    SpokenMode.BOOKS -> R.string.settings_audiobooks
}

/** Where an area's content comes from (General → Areas). */
fun areaSummary(area: SpokenMode): Int = when (area) {
    SpokenMode.MUSIC -> R.string.settings_area_music_summary
    SpokenMode.PODCASTS -> R.string.settings_area_podcasts_summary
    SpokenMode.BOOKS -> R.string.settings_area_books_summary
}

/** Icon of an area as in the settings overview. */
fun areaIcon(area: SpokenMode): Int = when (area) {
    SpokenMode.MUSIC -> DesignR.drawable.ic_music_note
    SpokenMode.PODCASTS -> DesignR.drawable.ic_playlist_play
    SpokenMode.BOOKS -> DesignR.drawable.ic_book
}

/** Name of a quality for streams over mobile data (concept 7.4), on the phone's and the car's settings. */
fun streamQualityLabel(quality: MobileStreamQuality): Int = when (quality) {
    MobileStreamQuality.ORIGINAL -> R.string.stream_quality_original
    MobileStreamQuality.OPUS_192 -> R.string.stream_quality_opus_192
    MobileStreamQuality.OPUS_128 -> R.string.stream_quality_opus_128
}

/** Row that opens a selection dialog or similar; [value] is the current value. */
@Composable
fun ClickRow(title: String, value: String, icon: Int, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(value) },
        leadingContent = { Icon(painterResource(icon), contentDescription = null) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

package de.kleinabersmart.earloft.wear.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import androidx.wear.compose.ui.tooling.preview.WearPreviewDevices
import de.kleinabersmart.earloft.wear.R
import de.kleinabersmart.earloft.core.playback.R as PlaybackR

/**
 * The player's second page, a swipe to the left (Wear concept 11.1): what the first one doesn't offer, named. That is "Start mix" and
 * the small buttons that have no room below play/pause on a small watch ([buttons]). Without any of it there is no second page
 * ([hasSecondPage]).
 */
@Composable
internal fun PlayerExtrasPage(buttons: List<SmallButton>, sleepTimerMinutes: Int?, mixAvailable: Boolean, onMix: () -> Unit) {
    val columnState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    ScreenScaffold(scrollState = columnState) { contentPadding ->
        TransformingLazyColumn(
            state = columnState,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = contentPadding,
        ) {
            line(transformationSpec, header = true) { stringResource(R.string.player_more) }
            if (mixAvailable) extra(transformationSpec, R.drawable.ic_auto_awesome, PlaybackR.string.action_start_mix, onMix)
            buttons.forEach { button ->
                if (button.toggle) {
                    item {
                        SwitchButton(
                            checked = button.active,
                            onCheckedChange = { button.onClick() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                                .transformedHeight(this, transformationSpec),
                            transformation = SurfaceTransformation(transformationSpec),
                            icon = { Icon(painterResource(button.iconRes), contentDescription = null) },
                            label = { Text(stringResource(button.descriptionRes), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                } else {
                    extra(
                        transformationSpec,
                        button.iconRes,
                        button.descriptionRes,
                        button.onClick,
                        secondary = sleepTimerMinutes?.takeIf { button.sleepTimer }?.let { R.string.sleep_timer_badge to it },
                    )
                }
            }
        }
    }
}

private fun TransformingLazyColumnScope.extra(
    transformationSpec: TransformationSpec,
    iconRes: Int,
    labelRes: Int,
    onClick: () -> Unit,
    secondary: Pair<Int, Int>? = null,
) = item {
    Button(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
            .transformedHeight(this, transformationSpec),
        transformation = SurfaceTransformation(transformationSpec),
        colors = ButtonDefaults.filledTonalButtonColors(),
        icon = { Icon(painterResource(iconRes), contentDescription = null) },
        label = { Text(stringResource(labelRes), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        secondaryLabel = secondary?.let { (res, value) ->
            { Text(stringResource(res, value), maxLines = 1, style = MaterialTheme.typography.labelSmall) }
        },
    )
}

@WearPreviewDevices
@Composable
private fun PlayerExtrasPreview() {
    MaterialTheme {
        PlayerExtrasPage(
            buttons = listOf(SmallButton(R.drawable.ic_repeat, R.string.player_repeat_all, onClick = {}, active = true)),
            sleepTimerMinutes = 13,
            mixAvailable = true,
            onMix = {},
        )
    }
}

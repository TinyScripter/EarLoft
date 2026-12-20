package de.kleinabersmart.earloft.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import de.kleinabersmart.earloft.core.designsystem.theme.LocalDarkTheme

/**
 * Wide logo with wordmark, matching the app's theme. Chosen via [LocalDarkTheme] instead of `drawable-night`:
 * the in-app setting may differ from the system. On holidays ([LocalHoliday]) it wears the holiday's variant.
 */
@Composable
fun AppLogo(modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Fit) {
    Image(
        painter = painterResource(logoRes(LocalHoliday.current, LocalDarkTheme.current)),
        contentDescription = stringResource(R.string.app_name),
        contentScale = contentScale,
        modifier = modifier,
    )
}

@Composable
private fun AllLogosSample() {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(12.dp),
    ) {
        (listOf(null) + Holiday.entries).forEach { holiday ->
            CompositionLocalProvider(LocalHoliday provides holiday) {
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    AppLogo(Modifier.height(72.dp))
                    AppLogo(Modifier.height(40.dp))
                }
            }
        }
    }
}

@Preview(widthDp = 460, heightDp = 1000)
@Composable
private fun AppLogoDarkPreview() {
    EarLoftTheme(darkTheme = true) { AllLogosSample() }
}

@Preview(widthDp = 460, heightDp = 1000)
@Composable
private fun AppLogoLightPreview() {
    EarLoftTheme(darkTheme = false) { AllLogosSample() }
}

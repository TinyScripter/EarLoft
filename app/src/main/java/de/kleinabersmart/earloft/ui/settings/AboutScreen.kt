package de.kleinabersmart.earloft.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import de.kleinabersmart.earloft.ui.components.PlayfulAppLogo
import de.kleinabersmart.earloft.ui.components.shareText
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.designsystem.theme.EarLoftTheme
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.components.BackButton
import de.kleinabersmart.earloft.core.ui.components.readableWidth

/**
 * Info page about the app with links to the help pages, the project and the issue tracker, plus "Rate app" (only for
 * installs from Google Play; GitHub builds keep the issue tracker as their way to give feedback) and "Share app"
 * (always, with the Play Store link). Showing the setup wizard again sits here too, as it is rarely needed.
 */
@Composable
fun AboutScreen(
    onBack: () -> Unit,
    onOpenLicenses: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onOpenSetup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val versionName = remember(context) { context.versionName() }
    val fromPlayStore = remember(context) { context.installerPackage() == PLAY_STORE_PACKAGE }
    val playStoreUrl = stringResource(R.string.about_play_store_url)
    val shareText = stringResource(R.string.about_share_text, playStoreUrl)
    AboutContent(
        versionName = versionName,
        onBack = onBack,
        onRate = if (fromPlayStore) {
            { context.openPlayStoreListing(playStoreUrl) }
        } else {
            null
        },
        onShare = { context.shareText(APP_NAME, shareText) },
        onOpenLicenses = onOpenLicenses,
        onOpenPrivacy = onOpenPrivacy,
        onOpenSetup = onOpenSetup,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AboutContent(
    versionName: String?,
    onBack: () -> Unit,
    onRate: (() -> Unit)?,
    onShare: () -> Unit,
    onOpenLicenses: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onOpenSetup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().readableWidth()) {
        TopAppBar(
            title = { Text(stringResource(R.string.about_title)) },
            navigationIcon = { BackButton(onBack) },
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            PlayfulAppLogo(
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
                    .padding(vertical = 16.dp),
            )
            if (versionName != null) {
                Text(
                    stringResource(R.string.about_version, versionName),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                stringResource(R.string.about_text),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            // Help first: most users look for how to use the app, not for the source code.
            LinkBlock(R.string.about_help, R.string.about_help_url)
            LinkBlock(R.string.about_more_info, R.string.about_repository_url)
            LinkBlock(R.string.about_feedback, R.string.about_issues_url)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (onRate != null) IconTextButton(DesignR.drawable.ic_star, R.string.about_rate, onRate)
                IconTextButton(DesignR.drawable.ic_share, R.string.about_share, onShare)
                IconTextButton(DesignR.drawable.ic_restart, R.string.settings_setup_again, onOpenSetup)
            }
            // Documents to read rather than actions: plain text links below the two buttons.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                TextButton(onClick = onOpenLicenses) { Text(stringResource(R.string.settings_licenses)) }
                TextButton(onClick = onOpenPrivacy) { Text(stringResource(R.string.privacy_title)) }
            }
        }
    }
}

/** Tonal button with a leading icon, for the app's own actions (rate, share). */
@Composable
private fun IconTextButton(@DrawableRes iconRes: Int, @StringRes labelRes: Int, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
        Icon(painterResource(iconRes), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(stringResource(labelRes))
    }
}

/** Explanatory text with a clickable link below it. */
@Composable
private fun LinkBlock(@StringRes labelRes: Int, @StringRes urlRes: Int) {
    val url = stringResource(urlRes)
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(labelRes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Text(
            text = buildAnnotatedString {
                withLink(
                    LinkAnnotation.Url(
                        url,
                        TextLinkStyles(
                            SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline),
                        ),
                    ),
                ) { append(url) }
            },
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
    }
}

private fun Context.versionName(): String? =
    runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()

/** Package that installed this app (`null` for adb and unknown sources). */
private fun Context.installerPackage(): String? = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        packageManager.getInstallSourceInfo(packageName).installingPackageName
    } else {
        @Suppress("DEPRECATION")
        packageManager.getInstallerPackageName(packageName)
    }
}.getOrNull()

/** The app's Play Store page: in the Play Store app, otherwise (no Play Store) in the browser. */
private fun Context.openPlayStoreListing(webUrl: String) {
    val market = Intent(Intent.ACTION_VIEW, "market://details?id=$RELEASE_APPLICATION_ID".toUri()).setPackage(PLAY_STORE_PACKAGE)
    try {
        startActivity(market)
    } catch (_: ActivityNotFoundException) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, webUrl.toUri()))
        } catch (_: ActivityNotFoundException) {
            // Neither Play Store nor browser: nothing to open.
        }
    }
}

private const val APP_NAME = "EarLoft"
private const val PLAY_STORE_PACKAGE = "com.android.vending"

/** The listing belongs to the release app; debug builds (`.debug`) have no page of their own. */
private const val RELEASE_APPLICATION_ID = "de.kleinabersmart.earloft"

@Preview(showBackground = true)
@Composable
private fun AboutContentPreview() {
    EarLoftTheme {
        AboutContent(versionName = "1.0", onBack = {}, onRate = {}, onShare = {}, onOpenLicenses = {}, onOpenPrivacy = {}, onOpenSetup = {})
    }
}

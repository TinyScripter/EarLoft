package de.kleinabersmart.earloft.ui.settings

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import de.kleinabersmart.earloft.core.ui.permission.rememberLocalNetworkRequester
import de.kleinabersmart.earloft.core.ui.settings.SettingsPage
import de.kleinabersmart.earloft.core.ui.spoken.OpenIdRedirects
import de.kleinabersmart.earloft.core.ui.spoken.rememberOpenIdBrowser
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR

/** Settings → Sync between devices → "Pair car" (concept 18.4a). */
@Composable
fun PairCarScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** The car's code opened as link: asked before sending. */
    link: String? = null,
    viewModel: PairCarViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val browserUrl by viewModel.browser.collectAsStateWithLifecycle()
    LaunchedEffect(link) { link?.let(viewModel::offer) }
    // The car's own Audiobookshelf login (OpenID): the browser returns the redirect itself (Auth Tab) or via OpenIdRedirects.
    val browser = rememberOpenIdBrowser(viewModel::onBrowserResult)
    LaunchedEffect(viewModel) {
        OpenIdRedirects.received.collect { if (OpenIdRedirects.take(it)) viewModel.onBrowserResult(it) }
    }
    LaunchedEffect(browserUrl) {
        val address = browserUrl ?: return@LaunchedEffect
        viewModel.browserOpened()
        browser.open(address)
    }
    val signIn = rememberLocalNetworkRequester { viewModel.signIn(browser.redirectUri) }
    val context = LocalContext.current
    // The scanner of Google Play services: its own activity, no camera permission for the app.
    val scan: () -> Unit = {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(context, options).startScan()
            .addOnSuccessListener { viewModel.onScanned(it.rawValue) }
            .addOnFailureListener { e ->
                // Closed by the user: nothing to say.
                if ((e as? MlKitException)?.errorCode != MlKitException.CODE_SCANNER_CANCELLED) {
                    Log.w("PairCar", "Code scanner failed", e)
                    viewModel.scannerUnavailable()
                }
            }
    }

    SettingsPage(stringResource(UiR.string.pairing_phone_title), onBack, modifier) {
        item(key = "content") {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    stringResource(UiR.string.pairing_phone_intro, stringResource(UiR.string.pairing_car_title)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val busy = state is PairCarState.Sending || state is PairCarState.Waiting || state is PairCarState.SignIn
                Button(onClick = scan, enabled = !busy) {
                    Icon(painterResource(DesignR.drawable.ic_qr_code_scanner), contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(UiR.string.pairing_phone_scan))
                }
                when (val current = state) {
                    PairCarState.Idle -> Unit
                    is PairCarState.Confirm -> {
                        Text(stringResource(UiR.string.pairing_phone_confirm, current.carName), style = MaterialTheme.typography.bodyLarge)
                        Button(onClick = viewModel::confirm) { Text(stringResource(UiR.string.pairing_phone_send)) }
                    }
                    PairCarState.Sending -> Progress(stringResource(UiR.string.pairing_phone_sending))
                    is PairCarState.SignIn -> {
                        Text(stringResource(UiR.string.pairing_phone_signin, current.serverName), style = MaterialTheme.typography.bodyLarge)
                        if (current.failed) {
                            Text(
                                stringResource(UiR.string.pairing_phone_signin_failed),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(onClick = signIn, enabled = !current.busy) { Text(stringResource(UiR.string.pairing_phone_signin_button)) }
                            TextButton(onClick = viewModel::skipSignIn, enabled = !current.busy) {
                                Text(stringResource(UiR.string.pairing_phone_signin_skip))
                            }
                        }
                    }
                    is PairCarState.Waiting -> Progress(stringResource(UiR.string.pairing_phone_waiting, current.carName))
                    is PairCarState.Done -> Text(
                        stringResource(UiR.string.pairing_phone_done, current.carName),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    is PairCarState.Failed -> Text(
                        stringResource(errorText(current.error)),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun Progress(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        CircularProgressIndicator(Modifier.size(24.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

private fun errorText(error: PairCarError): Int = when (error) {
    PairCarError.NOT_A_CODE -> UiR.string.pairing_phone_not_a_code
    PairCarError.SCANNER_UNAVAILABLE -> UiR.string.pairing_phone_scanner_unavailable
    PairCarError.DRIVE_OFF -> UiR.string.pairing_phone_drive_off
    PairCarError.OTHER_ACCOUNT -> UiR.string.pairing_phone_other_account
    PairCarError.DRIVE_UNREACHABLE -> UiR.string.pairing_phone_unreachable
    PairCarError.NOT_PICKED_UP -> UiR.string.pairing_phone_timeout
}

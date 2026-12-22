package de.kleinabersmart.earloft.automotive.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import de.kleinabersmart.earloft.core.data.pairing.PairingImport
import de.kleinabersmart.earloft.core.ui.settings.SettingsPage
import de.kleinabersmart.earloft.core.ui.R as UiR

/** Car → Settings → "Pair with phone" (concept 18.4a). */
@Composable
fun CarPairingScreen(
    onBack: () -> Unit,
    onOpenDeviceSync: () -> Unit,
    viewModel: CarPairingViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val runs by viewModel.runs.collectAsStateWithLifecycle()
    // Only while the page is shown: not behind the car's media app or its screen for driving, where the activity lives on. Back
    // on screen, or back from the device sync page with Drive on, it starts again.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(runs, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.run() } }

    SettingsPage(stringResource(UiR.string.pairing_car_title), onBack) {
        item(key = "content") {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (val current = state) {
                    CarPairingState.Checking, CarPairingState.Importing -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(32.dp))
                        if (current == CarPairingState.Importing) Text(stringResource(UiR.string.pairing_car_importing), style = MaterialTheme.typography.bodyLarge)
                    }
                    CarPairingState.DriveOff -> {
                        Text(stringResource(UiR.string.pairing_car_drive_off), style = MaterialTheme.typography.bodyLarge)
                        Button(onClick = onOpenDeviceSync) { Text(stringResource(UiR.string.device_sync_drive_enable)) }
                    }
                    is CarPairingState.ShowingCode -> CodeContent(current)
                    is CarPairingState.Done -> {
                        DoneContent(current.result)
                        Button(onClick = onBack) { Text(stringResource(android.R.string.ok)) }
                    }
                    CarPairingState.Failed -> {
                        Text(stringResource(UiR.string.pairing_car_failed), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
                        Button(onClick = viewModel::restart) { Text(stringResource(UiR.string.pairing_car_again)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CodeContent(state: CarPairingState.ShowingCode) {
    Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
        QrCode(state.uri, Modifier.size(320.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // The way to the phone's page, in the phone's own words.
            val path = listOf(
                UiR.string.settings_title, UiR.string.settings_general, UiR.string.settings_device_sync, UiR.string.pairing_phone_title,
            ).map { stringResource(it) }.joinToString(" → ")
            Text(stringResource(UiR.string.pairing_car_instructions, path), style = MaterialTheme.typography.bodyLarge)
            state.account?.let {
                Text(stringResource(UiR.string.pairing_car_account, it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (state.offline) {
                Text(stringResource(UiR.string.pairing_car_offline), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun DoneContent(result: PairingImport) {
    Text(
        stringResource(UiR.string.pairing_done_title, result.phoneName.ifEmpty { "EarLoft" }),
        style = MaterialTheme.typography.titleLarge,
    )
    val counts = result.counts
    Text(
        listOf(
            stringResource(UiR.string.pairing_count_music, counts.musicServers),
            stringResource(UiR.string.pairing_count_books, counts.audiobookServers),
            stringResource(UiR.string.pairing_count_podcasts, counts.podcasts),
        ).joinToString("\n"),
        style = MaterialTheme.typography.bodyLarge,
    )
    if (result.loginsNeeded > 0) {
        Text(
            pluralStringResource(UiR.plurals.pairing_logins_needed, result.loginsNeeded, result.loginsNeeded),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/** Dark modules on white with a quiet zone, whatever the theme: scanners expect that. */
@Composable
private fun QrCode(text: String, modifier: Modifier = Modifier) {
    val matrix: BitMatrix = remember(text) {
        QRCodeWriter().encode(
            text, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M),
        )
    }
    Canvas(modifier.background(Color.White)) {
        val cell = size.minDimension / matrix.width
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
            }
        }
    }
}

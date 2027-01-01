package de.kleinabersmart.earloft.wear.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import androidx.wear.compose.ui.tooling.preview.WearPreviewDevices
import androidx.wear.compose.ui.tooling.preview.WearPreviewFontScales
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.wear.R
import de.kleinabersmart.earloft.wear.sync.PhoneStatus

/** Where an entry of the start screen or of the phone's page ([PhoneScreen]) leads. */
enum class StartTarget { MUSIC, PODCASTS, BOOKS, STORAGE, PHONE, PHONE_MUSIC, PHONE_PODCASTS, PHONE_BOOKS }

/**
 * Start screen (Wear concept 11, 14, 17): the watch itself with playback, music, podcasts and books (each only if some of it is on
 * the watch) and storage, at the end one entry that leads to the phone ([PhoneScreen]). Both used to stand on this screen, one list
 * below the other with the same names (U1). Without a phone and without content it explains the setup instead (phone missing, app
 * missing).
 */
@Composable
fun StartScreen(
    onNowPlayingClick: () -> Unit,
    onClick: (StartTarget) -> Unit,
    viewModel: StartViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val permissionsToAsk by viewModel.permissionsToAsk.collectAsStateWithLifecycle()
    val homeNetworkWaiting by viewModel.homeNetworkWaiting.collectAsStateWithLifecycle()
    // Whether a phone is connected is not reported by the API as an event; permissions may have changed in the settings.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    // Asked only here, once the phone has set up the watch, not on the very first start (W3). Whatever waited for the home network
    // starts on return from the system dialog (MainActivity.onResume).
    val permissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    PermissionExplainDialog(
        permissions = permissionsToAsk,
        onAllow = {
            val asked = permissionsToAsk
            viewModel.markExplained(asked)
            permissionRequest.launch(asked.toTypedArray())
        },
        onLater = { viewModel.markExplained(permissionsToAsk) },
    )
    StartContent(
        state = state,
        homeNetworkWaiting = homeNetworkWaiting,
        onAllowHomeNetwork = rememberHomeNetworkRequest(onGranted = {}),
        onNowPlayingClick = onNowPlayingClick,
        onClick = onClick,
        onOpenOnPhone = viewModel::openStoreOnPhone,
        onRetry = viewModel::refresh,
        onConfirmRemoval = viewModel::confirmRemoval,
    )
}

@Composable
private fun StartContent(
    state: StartUiState,
    homeNetworkWaiting: Boolean,
    onAllowHomeNetwork: () -> Unit,
    onNowPlayingClick: () -> Unit,
    onClick: (StartTarget) -> Unit,
    onOpenOnPhone: (nodeId: String) -> Unit,
    onRetry: () -> Unit,
    onConfirmRemoval: () -> Unit,
) {
    val columnState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    // Deletes all downloads, episodes and books without an undo: asked first like "Remove everything" in the storage screen (review6 X83).
    var confirmRemoval by remember { mutableStateOf(false) }
    AlertDialog(
        visible = confirmRemoval,
        onDismissRequest = { confirmRemoval = false },
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(onClick = {
                confirmRemoval = false
                onConfirmRemoval()
            })
        },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = { confirmRemoval = false }) },
        title = { Text(stringResource(R.string.removal_held_delete)) },
        text = { Text(stringResource(R.string.removal_held_confirm)) },
    )
    ScreenScaffold(scrollState = columnState) { contentPadding ->
        TransformingLazyColumn(
            state = columnState,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = contentPadding,
        ) {
            if (state.hasContent || state.phoneConnected) {
                header(R.string.start_section_watch, transformationSpec)
                if (state.removalHeld) {
                    message(R.string.removal_held_text, transformationSpec)
                    action(R.string.removal_held_delete, transformationSpec, onClick = { confirmRemoval = true })
                }
                if (homeNetworkWaiting) {
                    message(R.string.start_home_network_waiting, transformationSpec)
                    action(R.string.storage_allow_network, transformationSpec, onClick = onAllowHomeNetwork)
                }
                action(
                    R.string.start_current_playback,
                    transformationSpec,
                    secondary = state.nowPlaying,
                    iconRes = R.drawable.ic_play,
                    highlighted = state.nowPlaying != null,
                    onClick = onNowPlayingClick,
                )
                areas(state.hasMusic, state.hasEpisodes, state.hasBooks, transformationSpec) { mode ->
                    onClick(
                        when (mode) {
                            SpokenMode.MUSIC -> StartTarget.MUSIC
                            SpokenMode.PODCASTS -> StartTarget.PODCASTS
                            SpokenMode.BOOKS -> StartTarget.BOOKS
                        },
                    )
                }
                if (!state.hasContent) message(R.string.list_empty_watch, transformationSpec)
                // With nothing on the watch yet the phone is the way on, so it comes first then.
                if (!state.hasContent) phoneEntry(state, transformationSpec) { onClick(StartTarget.PHONE) }
                action(
                    R.string.storage_title,
                    transformationSpec,
                    iconRes = R.drawable.ic_download,
                    onClick = { onClick(StartTarget.STORAGE) },
                )
                if (state.hasContent) phoneEntry(state, transformationSpec) { onClick(StartTarget.PHONE) }
            } else {
                setup(state, transformationSpec, onOpenOnPhone, onRetry)
            }
        }
    }
}

/** One entry per kind of content, with its symbol; only those that are [music], [podcasts] or [books]. */
private fun TransformingLazyColumnScope.areas(
    music: Boolean,
    podcasts: Boolean,
    books: Boolean,
    transformationSpec: TransformationSpec,
    onClick: (SpokenMode) -> Unit,
) {
    if (music) action(R.string.list_music, transformationSpec, iconRes = R.drawable.ic_music_note, onClick = { onClick(SpokenMode.MUSIC) })
    if (podcasts) action(R.string.list_podcasts, transformationSpec, iconRes = R.drawable.ic_podcasts, onClick = { onClick(SpokenMode.PODCASTS) })
    if (books) action(R.string.list_books, transformationSpec, iconRes = R.drawable.ic_book, onClick = { onClick(SpokenMode.BOOKS) })
}

/** Leads to the phone's page; below its name what the phone plays. Without a phone it stays and says so, the page explains more. */
private fun TransformingLazyColumnScope.phoneEntry(state: StartUiState, transformationSpec: TransformationSpec, onClick: () -> Unit) = action(
    R.string.start_section_phone,
    transformationSpec,
    secondary = state.phoneNowPlaying?.takeIf { state.phoneConnected },
    secondaryRes = R.string.start_phone_unreachable.takeIf { state.phone == PhoneStatus.NotConnected },
    iconRes = R.drawable.ic_phone,
    highlighted = !state.hasContent && state.phoneConnected,
    onClick = onClick,
)

/**
 * The phone as a remote control (Wear concept 15, 17): what it plays, its music, podcasts and books; from there you can also choose
 * what goes onto the watch. Without a phone it says what is missing.
 */
@Composable
fun PhoneScreen(onNowPlayingClick: () -> Unit, onClick: (StartTarget) -> Unit, viewModel: StartViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    PhoneContent(state, onNowPlayingClick, onClick, onOpenOnPhone = viewModel::openStoreOnPhone, onRetry = viewModel::refresh)
}

@Composable
private fun PhoneContent(
    state: StartUiState,
    onNowPlayingClick: () -> Unit,
    onClick: (StartTarget) -> Unit,
    onOpenOnPhone: (nodeId: String) -> Unit,
    onRetry: () -> Unit,
) {
    val columnState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    ScreenScaffold(scrollState = columnState) { contentPadding ->
        TransformingLazyColumn(
            state = columnState,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = contentPadding,
        ) {
            when {
                state.phoneConnected -> {
                    header(R.string.start_section_phone, transformationSpec)
                    action(
                        R.string.start_current_playback,
                        transformationSpec,
                        secondary = state.phoneNowPlaying,
                        iconRes = R.drawable.ic_play,
                        highlighted = state.phoneNowPlaying != null,
                        onClick = onNowPlayingClick,
                    )
                    // Only the sections enabled on the phone (Appearance and sections).
                    areas(
                        music = SpokenMode.MUSIC in state.areas,
                        podcasts = SpokenMode.PODCASTS in state.areas,
                        books = SpokenMode.BOOKS in state.areas,
                        transformationSpec = transformationSpec,
                    ) { mode ->
                        onClick(
                            when (mode) {
                                SpokenMode.MUSIC -> StartTarget.PHONE_MUSIC
                                SpokenMode.PODCASTS -> StartTarget.PHONE_PODCASTS
                                SpokenMode.BOOKS -> StartTarget.PHONE_BOOKS
                            },
                        )
                    }
                }
                state.phone == PhoneStatus.NotConnected -> {
                    header(R.string.remote_unreachable, transformationSpec)
                    message(R.string.phone_unreachable_text, transformationSpec)
                    action(R.string.setup_retry, transformationSpec, onClick = onRetry)
                }
                // Still looking for it, or the app is missing there.
                else -> setup(state, transformationSpec, onOpenOnPhone, onRetry)
            }
        }
    }
}

private fun TransformingLazyColumnScope.setup(
    state: StartUiState,
    transformationSpec: TransformationSpec,
    onOpenOnPhone: (String) -> Unit,
    onRetry: () -> Unit,
) {
    when (val phone = state.phone) {
        PhoneStatus.Checking -> item {
            CircularProgressIndicator(Modifier.transformedHeight(this, transformationSpec))
        }
        PhoneStatus.NotConnected -> {
            header(R.string.setup_no_phone_title, transformationSpec)
            message(R.string.setup_no_phone_text, transformationSpec)
            action(R.string.setup_retry, transformationSpec, onClick = onRetry)
        }
        is PhoneStatus.AppMissing -> {
            header(R.string.setup_app_missing_title, transformationSpec)
            message(R.string.setup_app_missing_text, transformationSpec)
            when (state.openOnPhone) {
                OpenOnPhoneResult.OPENED -> message(R.string.setup_opened_on_phone, transformationSpec)
                OpenOnPhoneResult.FAILED -> message(R.string.setup_open_failed, transformationSpec)
                null -> Unit
            }
            action(R.string.setup_install_on_phone, transformationSpec) { onOpenOnPhone(phone.nodeId) }
        }
        // With a phone the start screen shows the menu, not the setup.
        is PhoneStatus.Connected -> Unit
    }
}

internal fun TransformingLazyColumnScope.header(textRes: Int, transformationSpec: TransformationSpec) = item {
    PageHeader(stringResource(textRes), transformationSpec, maxLines = Int.MAX_VALUE)
}

internal fun TransformingLazyColumnScope.message(textRes: Int, transformationSpec: TransformationSpec) = item {
    ListText(stringResource(textRes), transformationSpec)
}

/**
 * An entry of a menu. [highlighted]: in the accent color, for the one entry that matters most; the others are calmer.
 * [secondary] or [secondaryRes] below the name. [muted]: nothing there yet; it still takes a tap, which then says why (U4).
 */
internal fun TransformingLazyColumnScope.action(
    textRes: Int,
    transformationSpec: TransformationSpec,
    secondary: String? = null,
    @StringRes secondaryRes: Int? = null,
    @DrawableRes iconRes: Int? = null,
    highlighted: Boolean = false,
    muted: Boolean = false,
    onClick: () -> Unit,
) = item {
    val secondaryText = secondary ?: secondaryRes?.let { stringResource(it) }
    Button(
        onClick = onClick,
        // As first or last item the list keeps the Material distance to the round edge (otherwise the last button was cut off).
        modifier = Modifier
            .fillMaxWidth()
            .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
            .transformedHeight(this, transformationSpec),
        transformation = SurfaceTransformation(transformationSpec),
        colors = when {
            muted -> mutedButtonColors()
            highlighted -> ButtonDefaults.buttonColors()
            else -> ButtonDefaults.filledTonalButtonColors()
        },
        icon = iconRes?.let { { Icon(painterResource(it), contentDescription = null) } },
        label = { Text(stringResource(textRes), textAlign = TextAlign.Start) },
        // A title may be cut off, a reason not.
        secondaryLabel = secondaryText?.let { { Text(it, maxLines = if (secondary != null) 1 else 2, overflow = TextOverflow.Ellipsis) } },
    )
}

@Composable
private fun StartPreview(state: StartUiState, homeNetworkWaiting: Boolean = false) {
    MaterialTheme {
        StartContent(
            state = state,
            homeNetworkWaiting = homeNetworkWaiting,
            onAllowHomeNetwork = {},
            onNowPlayingClick = {},
            onClick = {},
            onOpenOnPhone = {},
            onRetry = {},
            onConfirmRemoval = {},
        )
    }
}

@WearPreviewDevices
@WearPreviewFontScales
@Composable
private fun StartAppMissingPreview() = StartPreview(StartUiState(phone = PhoneStatus.AppMissing("phone")))

@WearPreviewDevices
@Composable
private fun StartPhoneConnectedPreview() = StartPreview(
    StartUiState(phone = PhoneStatus.Connected("phone"), phoneNowPlaying = "Moonlight"),
)

@Composable
private fun PhonePreview(state: StartUiState) {
    MaterialTheme { PhoneContent(state, onNowPlayingClick = {}, onClick = {}, onOpenOnPhone = {}, onRetry = {}) }
}

@WearPreviewDevices
@WearPreviewFontScales
@Composable
private fun PhoneConnectedPreview() = PhonePreview(StartUiState(phone = PhoneStatus.Connected("phone"), phoneNowPlaying = "Moonlight"))

@WearPreviewDevices
@WearPreviewFontScales
@Composable
private fun PhoneUnreachablePreview() = PhonePreview(StartUiState(phone = PhoneStatus.NotConnected, hasMusic = true))

@WearPreviewDevices
@WearPreviewFontScales
@Composable
private fun StartRemovalHeldPreview() = StartPreview(
    StartUiState(phone = PhoneStatus.Connected("phone"), hasMusic = true, removalHeld = true),
)

@WearPreviewDevices
@WearPreviewFontScales
@Composable
private fun StartSelectionsPreview() = StartPreview(
    StartUiState(
        phone = PhoneStatus.Connected("phone"),
        hasMusic = true,
    ),
)

@WearPreviewDevices
@WearPreviewFontScales
@Composable
private fun StartHomeNetworkWaitingPreview() = StartPreview(
    StartUiState(phone = PhoneStatus.Connected("phone"), hasMusic = true),
    homeNetworkWaiting = true,
)

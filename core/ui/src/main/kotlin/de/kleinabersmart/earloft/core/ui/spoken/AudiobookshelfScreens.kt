package de.kleinabersmart.earloft.core.ui.spoken

import de.kleinabersmart.earloft.core.ui.components.minTouchSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.text.KeyboardActions
import de.kleinabersmart.earloft.core.ui.components.RemoveServerButton
import de.kleinabersmart.earloft.core.ui.components.PasswordField
import de.kleinabersmart.earloft.core.ui.components.rememberDiscardGuard
import de.kleinabersmart.earloft.core.ui.components.readableWidth
import de.kleinabersmart.earloft.core.ui.components.LocalPageMaxWidth
import de.kleinabersmart.earloft.core.ui.components.pageBarHeight
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import de.kleinabersmart.earloft.core.ui.components.BackButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.core.ui.R
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkBlockedHint
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkError
import de.kleinabersmart.earloft.core.ui.permission.rememberHomeNetworkError
import de.kleinabersmart.earloft.core.ui.permission.rememberHomeNetworkRequester
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsAuthApi
import de.kleinabersmart.earloft.core.ui.components.startOrHint
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import de.kleinabersmart.earloft.core.ui.permission.HomeNetworkRequestHint
import de.kleinabersmart.earloft.core.ui.settings.AddressExample
import de.kleinabersmart.earloft.core.ui.settings.ErrorWithDetails

/** The app's own redirect for browsers without Auth Tab; must be registered in Audiobookshelf (concept 12.11). */
private const val OWN_REDIRECT_URI = "earloft://oauth"

/**
 * The browser that opens the OpenID login, if it supports Auth Tab (Chrome 137+): it passes the redirect to
 * `audiobookshelf://oauth` directly to EarLoft, without an intent filter that would interfere with the official app. `null`: the
 * default browser can't do that, [OWN_REDIRECT_URI] remains.
 */
fun authTabBrowser(context: Context): String? =
    CustomTabsClient.getPackageName(context, null)?.takeIf { CustomTabsClient.isAuthTabSupported(context, it) }

/**
 * Opens the identity provider's page of an OpenID sign-in (concept 12.11). Start the sign-in with [redirectUri]: with Auth Tab
 * ([authTab]) the browser returns the redirect itself (`onResult` of [rememberOpenIdBrowser], `null` if closed); otherwise it
 * arrives via [OpenIdRedirects] and must be collected there.
 */
class OpenIdBrowser internal constructor(val authTab: String?, private val openPage: (Uri) -> Unit) {
    val redirectUri: String get() = if (authTab != null) AbsAuthApi.DEFAULT_REDIRECT_URI else OWN_REDIRECT_URI

    fun open(address: String) = openPage(address.toUri())
}

@Composable
fun rememberOpenIdBrowser(onResult: (String?) -> Unit): OpenIdBrowser {
    val context = LocalContext.current
    val authTab = remember { authTabBrowser(context) }
    val currentOnResult by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(AuthTabIntent.AuthenticateUserResultContract()) { result ->
        currentOnResult(result.resultUri?.takeIf { result.resultCode == AuthTabIntent.RESULT_OK }?.toString())
    }
    return remember(authTab, launcher, context) {
        OpenIdBrowser(authTab) { address ->
            if (authTab != null) {
                AuthTabIntent.Builder().build()
                    .apply { intent.setPackage(authTab) }
                    .launch(launcher, address, AbsAuthApi.DEFAULT_REDIRECT_URI.substringBefore(':'))
            } else {
                // The redirect arrives via OpenIdRedirectActivity. Without any browser a hint instead of a crash (review2 J57).
                startOrHint(context) { CustomTabsIntent.Builder().build().launchUrl(context, address) }
            }
        }
    }
}

/**
 * Form for connecting to an Audiobookshelf server via API key or OpenID ([serverId] `null`) or for editing
 * an existing one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudiobookshelfFormScreen(
    serverId: String?,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    /** `false` where no browser can show the identity provider (a car): OpenID is only named, the API key is the way in. */
    openIdAvailable: Boolean = true,
    viewModel: AudiobookshelfViewModel = hiltViewModel(),
) {
    val connectState by viewModel.connect.collectAsStateWithLifecycle()
    val loginOptions by viewModel.loginOptions.collectAsStateWithLifecycle()
    val browserUrl by viewModel.browser.collectAsStateWithLifecycle()
    val removing by viewModel.removing.collectAsStateWithLifecycle()
    val browser = rememberOpenIdBrowser(viewModel::onBrowserResult)
    // This form opened the browser; survives the end of the process like the form itself (review3 Q28).
    var signInStarted by rememberSaveable { mutableStateOf(false) }
    // Redirects of a browser without Auth Tab: only this form takes them (review2 J9).
    LaunchedEffect(viewModel) { viewModel.collectRedirects { signInStarted } }
    LaunchedEffect(browserUrl) {
        val address = browserUrl ?: return@LaunchedEffect
        viewModel.browserOpened()
        signInStarted = true
        browser.open(address)
    }
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var key by viewModel::keyInput
    // When editing: empty = the stored key or the stored OpenID login is kept.
    var hasStoredKey by rememberSaveable { mutableStateOf(false) }
    var usesOpenId by rememberSaveable { mutableStateOf(false) }
    // HTTP only after explicit confirmation (concept 10), as in the music server form.
    var allowHttp by rememberSaveable { mutableStateOf(false) }
    // Editing: the fields are empty until the server is read; a bar shows that, as in the music server form.
    var loaded by rememberSaveable { mutableStateOf(serverId == null) }
    // The values when the form was ready; anything typed since is asked about before leaving.
    var initial by rememberSaveable { mutableStateOf<List<String>?>(if (serverId == null) listOf("", "", "", "false") else null) }
    val fields = listOf(name, url, key, allowHttp.toString())
    val close = rememberDiscardGuard(
        dirty = initial != null && fields != initial && connectState != ConnectState.Connected,
        onClose = onDone,
    )
    val isHttp = url.trim().startsWith("http://", ignoreCase = true)
    LaunchedEffect(serverId) {
        if (serverId == null) return@LaunchedEffect
        val server = viewModel.editable(serverId)
        if (server == null) {
            onDone()
        } else if (name.isEmpty() && url.isEmpty()) {
            name = server.name
            url = server.baseUrl
            hasStoredKey = server.hasKey
            usesOpenId = server.openId
            // A server already set up via HTTP was confirmed.
            allowHttp = server.baseUrl.startsWith("http://", ignoreCase = true)
            initial = listOf(name, url, key, allowHttp.toString())
        }
        loaded = true
    }
    // Typing clears the last error, as in the music server form; a rotation (new composition, same fields) doesn't (review H41).
    LaunchedEffect(fields) { viewModel.onFieldsChanged(fields) }
    LaunchedEffect(connectState) { if (connectState == ConnectState.Connected) onDone() }
    LaunchedEffect(url) { viewModel.onUrlChanged(url) }

    // As narrow as the music server form on wide windows.
    Column(modifier.fillMaxSize().readableWidth(LocalPageMaxWidth.current).imePadding()) {
        TopAppBar(
            title = { Text(stringResource(if (serverId == null) R.string.spoken_abs_add else R.string.spoken_abs_edit)) },
            navigationIcon = { BackButton(close) },
            expandedHeight = pageBarHeight(),
        )
        // While removing, the form is gone: neither "Save" nor a second "Remove" may run against the half-removed server.
        if (!loaded || removing) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        val canConnect = url.isNotBlank() && (key.isNotBlank() || hasStoredKey) && (!isHttp || allowHttp) &&
            connectState != ConnectState.Connecting
        // From Android 17 the app reaches servers on the home network only with this permission (as in the music form).
        val askAndConnect = rememberHomeNetworkRequester { viewModel.connect(serverId, name, it, key) }
        val connect = { askAndConnect(url) }
        Column(
            Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp),
        ) {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text(stringResource(R.string.spoken_abs_url)) },
                supportingText = { AddressExample(stringResource(R.string.spoken_abs_url_hint), "http://192.168.0.10:13378") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            PasswordField(
                value = key,
                onValueChange = { key = it },
                label = stringResource(R.string.spoken_abs_key),
                imeAction = ImeAction.Next,
                supportingText = {
                    Text(
                        stringResource(
                            when {
                                hasStoredKey && usesOpenId -> R.string.spoken_abs_openid_keep
                                hasStoredKey -> R.string.spoken_abs_key_keep
                                else -> R.string.spoken_abs_key_summary
                            },
                        ),
                    )
                },
                contentType = null,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            // As in the music form, last and optional: if it stays empty, the server is named after the host of its address.
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.add_server_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                // Enter on the last field connects, like the button.
                keyboardActions = KeyboardActions(onDone = { if (canConnect) connect() }),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            // Below the key instead of below the address: the hint appears as soon as "http://" is typed and would otherwise push
            // the following fields away.
            if (isHttp) {
                Text(
                    stringResource(R.string.spoken_abs_http_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp),
                )
                // The whole row toggles; the checkbox itself carries no click and no name of its own.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    // At least 48 dp tall, like every other row to tap.
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = minTouchSize())
                        .toggleable(value = allowHttp, role = Role.Checkbox, onValueChange = { allowHttp = it }),
                ) {
                    Checkbox(checked = allowHttp, onCheckedChange = null)
                    Text(stringResource(R.string.add_server_allow_http), modifier = Modifier.padding(start = 8.dp))
                }
            }
            HomeNetworkRequestHint(url, Modifier.padding(top = 8.dp))
            (connectState as? ConnectState.Failed)?.let {
                // A timeout on the home network without the permission says so, as in the music server form (review5 P4).
                when (rememberHomeNetworkError(it, it.unreachable, url)) {
                    HomeNetworkError.BLOCKED -> HomeNetworkBlockedHint(Modifier.padding(top = 8.dp))
                    HomeNetworkError.GRANTED_SINCE -> Unit
                    HomeNetworkError.NONE -> ErrorWithDetails(
                        if (it.arg != null) stringResource(it.message, it.arg) else stringResource(it.message),
                        it.details,
                        Modifier.padding(top = 8.dp),
                    )
                }
            }
            Button(
                onClick = connect,
                enabled = canConnect,
                modifier = Modifier.padding(top = 16.dp),
            ) {
                Text(
                    stringResource(
                        when {
                            connectState == ConnectState.Connecting -> R.string.spoken_abs_connecting
                            serverId == null -> R.string.spoken_abs_connect
                            else -> R.string.spoken_abs_save
                        },
                    ),
                )
            }
            // Only if the server offers OpenID at this address (`/status`).
            if (!openIdAvailable && loginOptions?.openId == true) {
                Text(
                    stringResource(R.string.spoken_abs_openid_no_browser),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            loginOptions?.takeIf { it.openId && openIdAvailable }?.let { options ->
                val askAndSignIn = rememberHomeNetworkRequester { viewModel.startOpenId(serverId, name, it, browser.redirectUri) }
                OutlinedButton(
                    onClick = { askAndSignIn(url) },
                    enabled = (!isHttp || allowHttp) && connectState != ConnectState.Connecting,
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    Text(stringResource(R.string.spoken_abs_openid))
                }
                if (browser.authTab == null) {
                    Text(
                        stringResource(R.string.spoken_abs_openid_no_auth_tab, OWN_REDIRECT_URI),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            // Removing sits here, at the end of the form, as for music servers (no longer in the list next to the switch).
            if (serverId != null) {
                RemoveServerButton(
                    title = stringResource(R.string.spoken_abs_remove),
                    text = stringResource(R.string.spoken_abs_remove_message, name),
                    onRemove = { viewModel.remove(serverId, onRemoved = onDone) },
                    modifier = Modifier.padding(top = 24.dp),
                )
            }
        }
    }
}

package de.kleinabersmart.earloft.core.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.kleinabersmart.earloft.core.ui.R
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization

/**
 * A password or key field of a form: hidden, with [showToggle] the eye at its end shows the text. [onDone] runs on the keyboard's
 * action instead of its default (moving on with [ImeAction.Next], closing with [ImeAction.Done]).
 */
@Composable
fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    imeAction: ImeAction,
    modifier: Modifier = Modifier,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    showToggle: Boolean = true,
    onDone: (() -> Unit)? = null,
    /** What password managers fill in and offer to save; `null` for keys and tokens, which are no password of an account. */
    contentType: ContentType? = ContentType.Password,
) {
    var visible by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        supportingText = supportingText,
        isError = isError,
        singleLine = true,
        visualTransformation = passwordTransformation(visible),
        trailingIcon = if (showToggle) {
            { PasswordVisibilityToggle(visible) { visible = !visible } }
        } else {
            null
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = imeAction),
        keyboardActions = if (onDone != null) KeyboardActions(onDone = { onDone() }) else KeyboardActions.Default,
        modifier = if (contentType != null) modifier.semantics { this.contentType = contentType } else modifier,
    )
}

/** The user name of a form: filled in by password managers, and never corrected or capitalized by the keyboard. */
@Composable
fun UsernameField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isError: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        label = { Text(label) },
        isError = isError,
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = keyboardType,
            imeAction = ImeAction.Next,
        ),
        modifier = modifier.semantics { contentType = ContentType.Username },
    )
}

/**
 * Hidden or shown text of [PasswordField]. The transformation is deprecated in favor of `SecureTextField`, which however hands the
 * plain password to accessibility services (Material3 1.5.0: the node text read "wrongpass" instead of bullets).
 */
@Suppress("DEPRECATION")
private fun passwordTransformation(visible: Boolean): VisualTransformation =
    if (visible) VisualTransformation.None else PasswordVisualTransformation()

/** The eye at the end of a password field. */
@Composable
private fun PasswordVisibilityToggle(visible: Boolean, onToggle: () -> Unit) {
    IconButton(onClick = onToggle) {
        Icon(
            painterResource(if (visible) DesignR.drawable.ic_visibility_off else DesignR.drawable.ic_visibility),
            contentDescription = stringResource(if (visible) R.string.form_hide_password else R.string.form_show_password),
        )
    }
}

/**
 * A tap on the tab that is already selected takes it back to its start page and would drop a half-filled form on it without
 * asking (review5 P43). An open form with unsaved input registers here; the navigation bar then asks it first ([intercept]),
 * and the form calls [resetTab] once the user has chosen to discard.
 */
class TabResetGuard(private val resetTab: () -> Unit = {}) {

    private val askers = mutableListOf<() -> Unit>()

    /** [ask] shows the form's discard question; until [unregister] a tap on the current tab goes there. */
    fun register(ask: () -> Unit) {
        askers += ask
    }

    fun unregister(ask: () -> Unit) {
        askers -= ask
    }

    /** Tap on the current tab: `true` if a form took it over to ask first, the tab then stays as it is for now. */
    fun intercept(): Boolean {
        val ask = askers.lastOrNull() ?: return false
        ask()
        return true
    }

    /** The user discarded the form after [intercept]: the tab goes back to its start page after all. */
    fun proceed() = resetTab()
}

val LocalTabResetGuard = staticCompositionLocalOf { TabResetGuard() }

/**
 * Leaving a form with unsaved input ([dirty]): Back, the back gesture, a tap on the current tab and the returned function ask
 * first whether to discard it; without changes they close right away ([onClose]). Discarding after the tab tap takes the tab
 * to its start page, as the tap would have done.
 */
@Composable
fun rememberDiscardGuard(dirty: Boolean, onClose: () -> Unit): () -> Unit {
    var asking by rememberSaveable { mutableStateOf(false) }
    var askedByTab by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = dirty) { asking = true }
    val tabGuard = LocalTabResetGuard.current
    DisposableEffect(tabGuard, dirty) {
        val ask = {
            askedByTab = true
            asking = true
        }
        if (dirty) tabGuard.register(ask)
        onDispose { tabGuard.unregister(ask) }
    }
    if (asking) {
        val dismiss = {
            asking = false
            askedByTab = false
        }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.form_discard_title)) },
            confirmButton = {
                DestructiveTextButton(onClick = {
                    val toStart = askedByTab
                    dismiss()
                    if (toStart) tabGuard.proceed() else onClose()
                }) { Text(stringResource(R.string.form_discard)) }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.form_keep_editing)) } },
        )
    }
    return { if (dirty) asking = true else onClose() }
}

/** "+ Add …" as a row of a list (servers in the settings and in the setup wizard). */
@Composable
fun AddRow(label: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label, color = MaterialTheme.colorScheme.primary) },
        leadingContent = { Icon(painterResource(DesignR.drawable.ic_add), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/** "Remove server" at the end of a server's edit form, in red; asks first ([title], [text]). */
@Composable
fun RemoveServerButton(title: String, text: String, onRemove: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    var asking by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(
        onClick = { asking = true },
        enabled = enabled,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        border = if (enabled) BorderStroke(1.dp, MaterialTheme.colorScheme.error) else ButtonDefaults.outlinedButtonBorder(enabled = false),
        modifier = modifier,
    ) {
        Icon(painterResource(DesignR.drawable.ic_delete), contentDescription = null)
        Text(stringResource(R.string.server_remove), modifier = Modifier.padding(start = 8.dp))
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(title) },
            text = { Text(text) },
            confirmButton = {
                DestructiveTextButton(onClick = {
                    asking = false
                    onRemove()
                }) { Text(stringResource(R.string.action_remove)) }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

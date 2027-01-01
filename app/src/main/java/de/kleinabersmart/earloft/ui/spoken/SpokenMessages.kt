package de.kleinabersmart.earloft.ui.spoken

import androidx.compose.material3.SnackbarDuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import androidx.navigation3.runtime.NavKey
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.model.SpokenMode
import de.kleinabersmart.earloft.core.ui.snackbar.LocalSnackbars
import de.kleinabersmart.earloft.navigation.SettingsTopicRoute
import de.kleinabersmart.earloft.ui.components.LocalOpenSetting
import de.kleinabersmart.earloft.ui.settings.SettingsTopic

/** Shows a message of the podcast and book pages; one about a setting carries a button that opens it ([settingOf]). */
@Composable
fun rememberShowMessage(): (Int) -> Unit {
    val snackbars = LocalSnackbars.current
    val resources = LocalResources.current
    val openSetting = LocalOpenSetting.current
    return remember(snackbars, resources, openSetting) {
        { text ->
            val setting = settingOf(text)
            if (setting == null || openSetting == null) {
                snackbars.show(resources.getString(text), SnackbarDuration.Long)
            } else {
                snackbars.show(
                    resources.getString(text),
                    SnackbarDuration.Long,
                    actionLabel = resources.getString(R.string.action_change),
                    onAction = { openSetting(setting.first, setting.second) },
                )
            }
        }
    }
}

/** Page and row of the setting the message [text] is about. */
internal fun settingOf(text: Int): Pair<NavKey, String>? = when (text) {
    R.string.podcast_download_waiting_wifi -> SettingsTopicRoute(SpokenMode.PODCASTS, SettingsTopic.DOWNLOADS) to "podcast-mobile"
    R.string.book_download_waiting_wifi -> SettingsTopicRoute(SpokenMode.BOOKS, SettingsTopic.DOWNLOADS) to "book-mobile"
    else -> null
}

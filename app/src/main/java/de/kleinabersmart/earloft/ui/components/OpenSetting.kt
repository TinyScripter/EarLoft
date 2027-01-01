package de.kleinabersmart.earloft.ui.components

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation3.runtime.NavKey

/**
 * Opens a page of the settings from elsewhere in the app, at the row with the given key (`null`: at its top). For hints that name a
 * setting, so that nobody has to look for it. `null` in previews.
 */
val LocalOpenSetting = staticCompositionLocalOf<((page: NavKey, row: String?) -> Unit)?> { null }

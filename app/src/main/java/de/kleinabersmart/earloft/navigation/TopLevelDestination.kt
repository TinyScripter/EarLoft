package de.kleinabersmart.earloft.navigation

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.navigation3.runtime.NavKey
import de.kleinabersmart.earloft.R
import kotlinx.serialization.Serializable

@Serializable
data object HomeRoute : NavKey

@Serializable
data object LibraryRoute : NavKey

@Serializable
data object DownloadsRoute : NavKey

/**
 * Bottom bar destinations; each has its own back stack. Icons from Material Symbols: [icon] outlined, [selectedIcon] filled for
 * the chosen destination.
 */
enum class TopLevelDestination(
    val route: NavKey,
    @param:DrawableRes val icon: Int,
    @param:DrawableRes val selectedIcon: Int,
    @param:StringRes val label: Int,
) {
    HOME(HomeRoute, R.drawable.ic_nav_home, R.drawable.ic_nav_home_selected, R.string.nav_home),
    LIBRARY(LibraryRoute, R.drawable.ic_nav_library, R.drawable.ic_nav_library_selected, R.string.nav_library),
    SETTINGS(SettingsRoute, R.drawable.ic_nav_settings, R.drawable.ic_nav_settings_selected, R.string.nav_settings),
}

val TOP_LEVEL_ROUTES: Set<NavKey> = TopLevelDestination.entries.map { it.route }.toSet()

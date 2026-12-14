package de.kleinabersmart.earloft.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSerializable
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.runtime.serialization.NavKeySerializer
import androidx.savedstate.compose.serialization.serializers.MutableStateSerializer

/** Navigation state that survives configuration changes and process death. */
@Composable
fun rememberNavigationState(
    startRoute: NavKey,
    topLevelRoutes: Set<NavKey>,
): NavigationState {
    val topLevelRoute = rememberSerializable(
        startRoute,
        topLevelRoutes,
        serializer = MutableStateSerializer(NavKeySerializer()),
    ) {
        mutableStateOf(startRoute)
    }
    val backStacks = topLevelRoutes.associateWith { key -> rememberNavBackStack(key) }

    return remember(startRoute, topLevelRoutes) {
        NavigationState(
            startRoute = startRoute,
            topLevelRoute = topLevelRoute,
            backStacks = backStacks,
        )
    }
}

/**
 * Holds one back stack per bottom bar destination. Modified exclusively via [Navigator].
 *
 * "Exit through home" pattern: the Home stack is always included, on top of it at most
 * the stack of the currently selected destination.
 */
class NavigationState(
    val startRoute: NavKey,
    topLevelRoute: MutableState<NavKey>,
    val backStacks: Map<NavKey, NavBackStack<NavKey>>,
) {
    var topLevelRoute: NavKey by topLevelRoute

    @Composable
    fun toDecoratedEntries(
        entryProvider: (NavKey) -> NavEntry<NavKey>,
    ): List<NavEntry<NavKey>> {
        // Separate decorators per stack so UI state and ViewModels are kept per tab.
        val decoratedEntries = backStacks.mapValues { (tab, stack) ->
            rememberDecoratedNavEntries(
                backStack = stack,
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(),
                    rememberRoundedCornerNavEntryDecorator(),
                ),
                entryProvider = { key -> entryProvider(key).inTab(key, tab) },
            )
        }
        return topLevelRoutesInUse().flatMap { decoratedEntries[it].orEmpty() }
    }

    private fun topLevelRoutesInUse(): List<NavKey> =
        if (topLevelRoute == startRoute) listOf(startRoute) else listOf(startRoute, topLevelRoute)
}

/**
 * [this] entry with a content key unique across tabs. The Home stack and the selected tab are shown together, and a page
 * without an instance ID (player, queue, a settings page, a form) can lie in both. With the same content key, `NavDisplay`
 * would give both one slot, and the page in one tab would take over or lose the state of the other (review J69).
 * The same key tells the cover tiles of different pages apart ([LocalCoverPage]).
 */
internal fun NavEntry<NavKey>.inTab(key: NavKey, tab: NavKey): NavEntry<NavKey> {
    val entry = this
    val contentKey = tabContentKey(tab, entry.contentKey)
    val page = coverPageId(contentKey)
    return NavEntry(key, contentKey = contentKey, metadata = entry.metadata) {
        CompositionLocalProvider(LocalCoverPage provides page) { entry.Content() }
    }
}

internal fun tabContentKey(tab: NavKey, contentKey: Any): String = "$tab/$contentKey"

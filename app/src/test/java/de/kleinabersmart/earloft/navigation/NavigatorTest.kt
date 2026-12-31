package de.kleinabersmart.earloft.navigation

import de.kleinabersmart.earloft.core.model.SpokenMode
import androidx.compose.runtime.mutableStateOf
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NavigatorTest {

    private data object AlbumDetail : NavKey

    private lateinit var state: NavigationState
    private lateinit var navigator: Navigator

    @Before
    fun setUp() {
        state = NavigationState(
            startRoute = HomeRoute,
            topLevelRoute = mutableStateOf(HomeRoute),
            backStacks = TOP_LEVEL_ROUTES.associateWith { NavBackStack(it) },
        )
        navigator = Navigator(state)
    }

    @Test
    fun `a notification during the wizard opens its page over the wizard instead of dropping it`() {
        navigator.showSetup()

        navigator.navigate(HomeRoute)
        navigator.navigate(AlbumDetail)

        assertEquals(listOf(HomeRoute, SetupRoute(SetupPage.entries.first()), AlbumDetail), state.backStacks.getValue(HomeRoute).toList())
        navigator.goBack()
        assertTrue(navigator.inSetup)
    }

    @Test
    fun `a half filled server form stays below a page opened over its tab`() {
        navigator.navigate(SettingsRoute)
        navigator.navigate(AddServerRoute)
        navigator.navigate(HomeRoute)

        navigator.navigate(SettingsRoute)
        navigator.navigate(AppearanceSettingsRoute)

        assertEquals(listOf(SettingsRoute, AddServerRoute, AppearanceSettingsRoute), state.backStacks.getValue(SettingsRoute).toList())
    }

    @Test
    fun `selecting a tab switches the top level route`() {
        navigator.navigate(LibraryRoute)

        assertEquals(LibraryRoute, state.topLevelRoute)
    }

    @Test
    fun `sub routes are pushed onto the current tab only`() {
        navigator.navigate(LibraryRoute)
        navigator.navigate(AlbumDetail)

        assertEquals(listOf(LibraryRoute, AlbumDetail), state.backStacks.getValue(LibraryRoute).toList())
        assertEquals(listOf(HomeRoute), state.backStacks.getValue(HomeRoute).toList())
    }

    @Test
    fun `back pops within a tab, then returns to home`() {
        navigator.navigate(LibraryRoute)
        navigator.navigate(AlbumDetail)

        navigator.goBack()
        assertEquals(LibraryRoute, state.topLevelRoute)
        assertEquals(listOf(LibraryRoute), state.backStacks.getValue(LibraryRoute).toList())

        navigator.goBack()
        assertEquals(HomeRoute, state.topLevelRoute)
    }

    @Test
    fun `back from a page acts only while that page is on top`() {
        navigator.navigate(SettingsRoute)
        navigator.navigate(AboutRoute)
        navigator.navigate(LicensesRoute)

        // Double tap on the back button of "Licenses": the second tap hits the page while it fades out.
        navigator.goBack(LicensesRoute)
        navigator.goBack(LicensesRoute)

        assertEquals(listOf(SettingsRoute, AboutRoute), state.backStacks.getValue(SettingsRoute).toList())
        assertEquals(SettingsRoute, state.topLevelRoute)
    }

    @Test
    fun `the same page in two tabs gets two content keys`() {
        assertNotEquals(tabContentKey(HomeRoute, NowPlayingRoute), tabContentKey(LibraryRoute, NowPlayingRoute))
        assertEquals(tabContentKey(HomeRoute, NowPlayingRoute), tabContentKey(HomeRoute, NowPlayingRoute))
    }

    @Test
    fun `programmatic tab navigation shows its root`() {
        navigator.navigate(LibraryRoute)
        navigator.navigate(AlbumDetail)
        navigator.navigate(SettingsRoute)
        navigator.navigate(LibraryRoute)

        assertEquals(listOf(LibraryRoute), state.backStacks.getValue(LibraryRoute).toList())
    }

    @Test
    fun `a tab keeps its page when switching away and back`() {
        navigator.selectTab(LibraryRoute)
        navigator.navigate(AlbumDetail)
        navigator.selectTab(SettingsRoute)
        val scroll = navigator.selectTab(LibraryRoute)

        assertEquals(listOf(LibraryRoute, AlbumDetail), state.backStacks.getValue(LibraryRoute).toList())
        assertEquals(AlbumDetail, navigator.currentRoute)
        assertFalse(scroll)
    }

    @Test
    fun `tapping the selected tab returns to its root, then asks to scroll up`() {
        navigator.selectTab(LibraryRoute)
        navigator.navigate(AlbumDetail)

        assertFalse(navigator.selectTab(LibraryRoute))
        assertEquals(listOf(LibraryRoute), state.backStacks.getValue(LibraryRoute).toList())

        assertTrue(navigator.selectTab(LibraryRoute))
        assertEquals(listOf(LibraryRoute), state.backStacks.getValue(LibraryRoute).toList())
    }

    @Test
    fun `replacing the top swaps the page but never the tab root`() {
        navigator.navigate(LibraryRoute)
        navigator.navigate(AlbumDetail)
        val podcast = PodcastRoute("feed")

        navigator.replaceTop(podcast)
        assertEquals(listOf(LibraryRoute, podcast), state.backStacks.getValue(LibraryRoute).toList())

        navigator.goBack()
        navigator.replaceTop(podcast)
        assertEquals(listOf(LibraryRoute, podcast), state.backStacks.getValue(LibraryRoute).toList())
    }

    @Test
    fun `showing a feed goes back to its page when it lies directly below`() {
        val podcast = PodcastRoute("feed")
        val episode = BookRoute(7)
        navigator.navigate(LibraryRoute)
        navigator.navigate(podcast)
        navigator.navigate(episode)

        navigator.showFeed("feed")
        assertEquals(listOf(LibraryRoute, podcast), state.backStacks.getValue(LibraryRoute).toList())

        navigator.navigate(episode)
        navigator.showFeed("other")
        assertEquals(PodcastRoute("other").feedId, (navigator.currentRoute as PodcastRoute).feedId)
        assertEquals(4, state.backStacks.getValue(LibraryRoute).size)
    }

    @Test
    fun `current route is the top of the selected tab`() {
        assertEquals(HomeRoute, navigator.currentRoute)

        navigator.navigate(LibraryRoute)
        navigator.navigate(NowPlayingRoute)
        assertEquals(NowPlayingRoute, navigator.currentRoute)
        assertTrue(navigator.currentRoute.isFullScreenPlayer)

        navigator.goBack()
        assertEquals(LibraryRoute, navigator.currentRoute)
    }

    @Test
    fun `showNowPlaying opens the player on top of the current tab`() {
        navigator.navigate(LibraryRoute)
        navigator.navigate(AlbumDetail)

        navigator.showNowPlaying()

        assertEquals(listOf(LibraryRoute, AlbumDetail, NowPlayingRoute), state.backStacks.getValue(LibraryRoute).toList())
        assertEquals(NowPlayingRoute, navigator.currentRoute)
    }

    @Test
    fun `showNowPlaying does not stack the player twice`() {
        navigator.showNowPlaying()
        navigator.showNowPlaying()

        assertEquals(listOf(HomeRoute, NowPlayingRoute), state.backStacks.getValue(HomeRoute).toList())
    }

    @Test
    fun `showNowPlaying closes the queue above the player`() {
        navigator.navigate(NowPlayingRoute)
        navigator.navigate(QueueRoute(overPlayer = true))

        navigator.showNowPlaying()

        assertEquals(listOf(HomeRoute, NowPlayingRoute), state.backStacks.getValue(HomeRoute).toList())
        assertEquals(NowPlayingRoute, navigator.currentRoute)
    }

    @Test
    fun `the queue is full screen only above the player`() {
        assertTrue(QueueRoute(overPlayer = true).isFullScreenPlayer)
        assertFalse(QueueRoute(overPlayer = false).isFullScreenPlayer)
    }

    @Test
    fun `opening the same story twice doesn't stack it, another area's does`() {
        navigator.navigate(YearRecapRoute(SpokenMode.MUSIC, 2026))
        navigator.navigate(YearRecapRoute(SpokenMode.MUSIC, 2026))
        assertEquals(2, state.backStacks.getValue(HomeRoute).size)

        navigator.navigate(YearRecapRoute(SpokenMode.BOOKS, 2026))
        assertEquals(3, state.backStacks.getValue(HomeRoute).size)
    }

    @Test
    fun `back from the player returns to where the user was`() {
        navigator.navigate(LibraryRoute)
        navigator.showNowPlaying()

        navigator.goBack()

        assertEquals(LibraryRoute, navigator.currentRoute)
    }

    @Test
    fun `ending a subscription from the menu closes only its settings`() {
        // Long press on the subscription in the library → settings → unsubscribe.
        navigator.navigate(LibraryRoute)
        navigator.navigate(PodcastSettingsRoute("a"))

        navigator.closeFeed("a")

        assertEquals(listOf<NavKey>(LibraryRoute), state.backStacks.getValue(LibraryRoute).toList())
        assertEquals(LibraryRoute, state.topLevelRoute)
    }

    @Test
    fun `ending a subscription closes all its pages in every tab and keeps others`() {
        val other = PodcastRoute("b")
        navigator.navigate(PodcastRoute("a"))
        navigator.navigate(LibraryRoute)
        navigator.navigate(other)
        navigator.navigate(PodcastRoute("a"))
        navigator.navigate(PodcastInfoRoute("a"))
        navigator.navigate(PodcastSettingsRoute("a"))

        navigator.closeFeed("a")

        assertEquals(listOf(LibraryRoute, other), state.backStacks.getValue(LibraryRoute).toList())
        assertEquals(listOf<NavKey>(HomeRoute), state.backStacks.getValue(HomeRoute).toList())
    }

    @Test
    fun `the same album opened twice gets distinct routes`() {
        assertNotEquals(AlbumRoute(albumId = 5), AlbumRoute(albumId = 5))
    }

    @Test
    fun `setup opens once on its first page`() {
        navigator.showSetup()
        navigator.showSetup()

        assertEquals(listOf(HomeRoute, SetupRoute(SetupPage.WELCOME)), state.backStacks.getValue(HomeRoute).toList())
        assertTrue(navigator.inSetup)
        assertTrue(navigator.onFirstSetupPage)
    }

    @Test
    fun `setup pages and forms above them still count as setup`() {
        navigator.showSetup()
        navigator.navigate(SetupRoute(SetupPage.NOTIFICATIONS))
        assertFalse(navigator.onFirstSetupPage)

        navigator.navigate(AddServerRoute)

        assertTrue(navigator.inSetup)
        assertFalse(navigator.onFirstSetupPage)
    }

    @Test
    fun `returning to setup closes the forms above the wizard page`() {
        navigator.showSetup()
        navigator.navigate(SetupRoute(SetupPage.PODCASTS))
        navigator.navigate(AddPodcastRoute())
        navigator.navigate(PodcastRoute("trial"))

        navigator.returnToSetup()

        assertEquals(SetupRoute(SetupPage.PODCASTS), navigator.currentRoute)
    }

    @Test
    fun `in the wizard a new subscription goes back to it, an existing one asked for opens on top`() {
        navigator.showSetup()
        navigator.navigate(SetupRoute(SetupPage.PODCASTS))
        navigator.navigate(AddPodcastRoute())

        navigator.showAddedFeed("old", existing = true)
        assertEquals("old", (navigator.currentRoute as PodcastRoute).feedId)
        navigator.goBack()
        assertTrue(navigator.currentRoute is AddPodcastRoute)

        navigator.showAddedFeed("new", existing = false)
        assertEquals(SetupRoute(SetupPage.PODCASTS), navigator.currentRoute)
    }

    @Test
    fun `outside the wizard an added or existing subscription takes the place of the add page`() {
        navigator.navigate(AddPodcastRoute())

        navigator.showAddedFeed("old", existing = true)

        val stack = state.backStacks.getValue(HomeRoute).toList()
        assertEquals(2, stack.size)
        assertEquals("old", (stack.last() as PodcastRoute).feedId)
    }

    @Test
    fun `returning to setup outside the wizard changes nothing`() {
        navigator.navigate(AlbumDetail)

        navigator.returnToSetup()

        assertEquals(AlbumDetail, navigator.currentRoute)
    }

    @Test
    fun `closing setup removes it with everything above and keeps what was below`() {
        navigator.navigate(SettingsRoute)
        navigator.navigate(AppearanceSettingsRoute)
        navigator.showSetup()
        navigator.navigate(SetupRoute(SetupPage.NOTIFICATIONS))
        navigator.navigate(AddServerRoute)

        navigator.closeSetup()

        assertEquals(listOf(SettingsRoute, AppearanceSettingsRoute), state.backStacks.getValue(SettingsRoute).toList())
        assertFalse(navigator.inSetup)
    }

    @Test
    fun `switching the area sends home and library back to their start pages, settings keep theirs`() {
        navigator.navigate(LibraryRoute)
        navigator.navigate(AlbumDetail)
        navigator.navigate(HomeRoute)
        navigator.navigate(AlbumDetail)
        navigator.navigate(SettingsRoute)
        navigator.navigate(AlbumDetail)
        navigator.navigate(HomeRoute)
        navigator.navigate(AlbumDetail)

        navigator.closeAreaPages()

        assertEquals(HomeRoute, state.topLevelRoute)
        assertEquals(listOf(HomeRoute), state.backStacks.getValue(HomeRoute).toList())
        assertEquals(listOf(LibraryRoute), state.backStacks.getValue(LibraryRoute).toList())
        assertEquals(listOf(SettingsRoute, AlbumDetail), state.backStacks.getValue(SettingsRoute).toList())
    }

    @Test
    fun `the page on top is not opened a second time`() {
        navigator.navigate(AlbumDetail)
        navigator.navigate(AlbumDetail)
        val artist = ArtistRoute(artistId = 7)
        navigator.navigate(artist)
        navigator.navigate(ArtistRoute(artistId = 7))

        assertEquals(listOf(HomeRoute, AlbumDetail, artist), state.backStacks.getValue(HomeRoute).toList())
    }

    @Test
    fun `another artist or the same one further down still opens`() {
        navigator.navigate(ArtistRoute(artistId = 7))
        navigator.navigate(ArtistRoute(artistId = 8))
        navigator.navigate(ArtistRoute(artistId = 7))

        assertEquals(4, state.backStacks.getValue(HomeRoute).size)
    }

    @Test
    fun `closing the full screen player also closes the queue over it`() {
        navigator.navigate(AlbumDetail)
        navigator.navigate(NowPlayingRoute)
        navigator.navigate(QueueRoute(overPlayer = true))

        navigator.closeFullScreenPlayer()

        assertEquals(listOf(HomeRoute, AlbumDetail), state.backStacks.getValue(HomeRoute).toList())
    }

    @Test
    fun `the queue opened from home stays when closing the player`() {
        navigator.navigate(QueueRoute(overPlayer = false))

        navigator.closeFullScreenPlayer()

        assertEquals(listOf(HomeRoute, QueueRoute(overPlayer = false)), state.backStacks.getValue(HomeRoute).toList())
    }
}

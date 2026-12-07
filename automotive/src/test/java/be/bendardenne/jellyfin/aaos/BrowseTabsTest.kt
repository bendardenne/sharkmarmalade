package be.bendardenne.jellyfin.aaos

import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.FAVOURITES
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.LATEST_ALBUMS
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.PLAYLISTS
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.RANDOM_ALBUMS
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowseTabsTest {
    private val defaults = listOf(LATEST_ALBUMS, RANDOM_ALBUMS, FAVOURITES, PLAYLISTS)

    @Test
    fun keepsTheChosenOrder() {
        assertEquals(
            listOf(PLAYLISTS, LATEST_ALBUMS, FAVOURITES, RANDOM_ALBUMS),
            BrowseTabs.resolve(listOf("playlists", "latest", "favourites", "random"))
        )
    }

    @Test
    fun skipsNoneAndUnknownValues() {
        assertEquals(
            listOf(FAVOURITES, PLAYLISTS),
            BrowseTabs.resolve(listOf("none", "favourites", "no_such_tab", "playlists"))
        )
    }

    @Test
    fun showsATabChosenTwiceOnce() {
        assertEquals(
            listOf(RANDOM_ALBUMS, LATEST_ALBUMS),
            BrowseTabs.resolve(listOf("random", "latest", "random", null))
        )
    }

    @Test
    fun fallsBackToTheDefaultsWhenNothingIsChosen() {
        assertEquals(defaults, BrowseTabs.resolve(listOf("none", "none", "none", "none")))
        assertEquals(defaults, BrowseTabs.resolve(listOf(null, null, null, null)))
    }
}

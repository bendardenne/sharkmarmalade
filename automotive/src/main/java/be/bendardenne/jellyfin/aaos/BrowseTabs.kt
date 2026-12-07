package be.bendardenne.jellyfin.aaos

import android.content.Context
import androidx.preference.PreferenceManager
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.ALBUMS_AZ
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.ARTISTS_AZ
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.FAVOURITES
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.GENRES
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.LATEST_ALBUMS
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.PLAYLISTS
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.RANDOM_ALBUMS
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.RECENTLY_PLAYED
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.PREF_TABS

/** The root tabs chosen in Settings → Browse tabs. */
object BrowseTabs {

    // Keys are the values of @array/tabViewValues.
    private val TABS = mapOf(
        "latest" to LATEST_ALBUMS,
        "random" to RANDOM_ALBUMS,
        "favourites" to FAVOURITES,
        "playlists" to PLAYLISTS,
        "genres" to GENRES,
        "artists_az" to ARTISTS_AZ,
        "albums_az" to ALBUMS_AZ,
        "recently_played" to RECENTLY_PLAYED,
    )

    // Same as the defaults in preferences.xml.
    private val DEFAULTS = listOf("latest", "random", "favourites", "playlists")

    val ALL_IDS: Collection<String> = TABS.values

    fun selected(context: Context): List<String> {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return resolve(PREF_TABS.mapIndexed { i, key -> prefs.getString(key, DEFAULTS[i]) })
    }

    /** Skips None, unknown and repeated tabs; falls back to the defaults if none are left. */
    fun resolve(values: List<String?>): List<String> {
        fun ids(values: List<String?>) = values.mapNotNull { TABS[it] }.distinct()
        return ids(values).ifEmpty { ids(DEFAULTS) }
    }
}

package be.bendardenne.jellyfin.aaos

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.HeartRating
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import androidx.preference.PreferenceManager
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.DIRECT_STREAM
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.EXPAND
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.PLAY
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.PREF_ALBUM_BEHAVIOUR
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.PREF_BITRATE

/**
 * Server-agnostic factory of [MediaItem]s. Server-specific trees map their own models onto
 * the parameters of these builders.
 */
@OptIn(UnstableApi::class)
class MediaItemFactory(private val context: Context) {

    companion object {
        const val ROOT_ID = "ROOT_ID"
        const val LATEST_ALBUMS = "LATEST_ALBUMS_ID"
        const val RANDOM_ALBUMS = "RANDOM_ALBUMS_ID"
        const val FAVOURITES = "FAVOURITES_ID"
        const val PLAYLISTS = "PLAYLISTS_ID"
        const val PARENT_KEY = "PARENT_KEY"

        // Play/Shuffle row ids: prefix + album or playlist id.
        const val PLAY_ALL_PREFIX = "PLAY_ALL:"
        const val SHUFFLE_ALL_PREFIX = "SHUFFLE_ALL:"

        // Track row ids in albums and playlists: IN:<index>:<list id length>:<list id><track id>.
        const val IN_LIST_PREFIX = "IN:"

        fun parseInList(id: String): InList? {
            if (!id.startsWith(IN_LIST_PREFIX)) return null
            val (index, parentLength, ids) = id.removePrefix(IN_LIST_PREFIX).split(":", limit = 3)
                .takeIf { it.size == 3 } ?: return null
            val position = index.toIntOrNull()?.takeIf { it >= 0 } ?: return null
            val length = parentLength.toIntOrNull()?.takeIf { it in 0..ids.length } ?: return null
            return InList(ids.take(length), position, ids.drop(length))
        }

        fun parsePlayAll(id: String): PlayAll? = when {
            id.startsWith(PLAY_ALL_PREFIX) -> PlayAll(id.removePrefix(PLAY_ALL_PREFIX), false)
            id.startsWith(SHUFFLE_ALL_PREFIX) -> PlayAll(id.removePrefix(SHUFFLE_ALL_PREFIX), true)
            else -> null
        }
    }

    /** A Play/Shuffle row of an album or playlist. */
    data class PlayAll(val parentId: String, val shuffle: Boolean) {
        val mediaId get() = (if (shuffle) SHUFFLE_ALL_PREFIX else PLAY_ALL_PREFIX) + parentId
    }

    /** A track row in an album or playlist. */
    data class InList(val parentId: String, val index: Int, val trackId: String) {
        val mediaId get() = "$IN_LIST_PREFIX$index:${parentId.length}:$parentId$trackId"
    }

    fun playAllRow(playAll: PlayAll): MediaItem {
        val shuffle = playAll.shuffle
        val icon = if (shuffle) "shuffle_all" else "play_all"
        val metadata = MediaMetadata.Builder()
            .setTitle(context.getString(if (shuffle) R.string.shuffle_all else R.string.play_all))
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setArtworkUri("android.resource://be.bendardenne.jellyfin.aaos/drawable/$icon".toUri())
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()

        return MediaItem.Builder()
            .setMediaId(playAll.mediaId)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun albumBehaviourIsExpand(): Boolean = PreferenceManager
        .getDefaultSharedPreferences(context)
        .getString(PREF_ALBUM_BEHAVIOUR, PLAY) == EXPAND

    /** The bitrate chosen in the preferences, or null for direct streaming. */
    fun preferredBitrate(): Int? {
        val preference = PreferenceManager
            .getDefaultSharedPreferences(context)
            .getString(PREF_BITRATE, DIRECT_STREAM)!!

        return if (preference == DIRECT_STREAM) null else preference.toInt()
    }

    fun rootNode(): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle("Root")
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            .build()

        return MediaItem.Builder()
            .setMediaId(ROOT_ID)
            .setMediaMetadata(metadata)
            .build()
    }

    fun latestAlbums(): MediaItem {
        return albumCategory(LATEST_ALBUMS, "Latest", "schedule")
    }

    fun randomAlbums(): MediaItem {
        return albumCategory(RANDOM_ALBUMS, "Random", "casino")
    }

    private fun albumCategory(id: String, label: String, icon: String): MediaItem {
        val extras = Bundle()
        extras.putInt(
            MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
        )
        extras.putInt(
            MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
        )

        val metadata = MediaMetadata.Builder()
            .setTitle(label)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setArtworkUri("android.resource://be.bendardenne.jellyfin.aaos/drawable/$icon".toUri())
            .setExtras(extras)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS)
            .build()

        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(metadata)
            .build()
    }

    fun favourites(): MediaItem {
        val extras = Bundle()
        extras.putInt(
            MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
        )

        val metadata = MediaMetadata.Builder()
            .setTitle("Favourites")
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setArtworkUri("android.resource://be.bendardenne.jellyfin.aaos/drawable/star_filled".toUri())
            .setExtras(extras)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            .build()

        return MediaItem.Builder()
            .setMediaId(FAVOURITES)
            .setMediaMetadata(metadata)
            .build()
    }

    fun playlists(): MediaItem {
        val extras = Bundle()
        extras.putInt(
            MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
        )
        extras.putInt(
            MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
        )

        val metadata = MediaMetadata.Builder()
            .setTitle("Playlists")
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setArtworkUri("android.resource://be.bendardenne.jellyfin.aaos/drawable/playlists".toUri())
            .setExtras(extras)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
            .build()

        return MediaItem.Builder()
            .setMediaId(PLAYLISTS)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun groupExtras(group: String?): Bundle {
        val extras = Bundle()
        if (group != null) {
            extras.putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, group)
        }
        return extras
    }

    fun artist(
        id: String,
        name: String?,
        artworkUri: Uri?,
        albumArtist: String? = null,
        group: String? = null
    ): MediaItem {
        val extras = groupExtras(group)
        extras.putInt(
            MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
        )
        extras.putInt(
            MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
        )

        val metadata = MediaMetadata.Builder()
            .setTitle(name)
            .setAlbumArtist(albumArtist)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setArtworkUri(artworkUri)
            .setMediaType(MediaMetadata.MEDIA_TYPE_ARTIST)
            .setExtras(extras)
            .build()

        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(metadata)
            .build()
    }

    fun album(
        id: String,
        title: String?,
        albumArtist: String?,
        artworkUri: Uri?,
        group: String? = null
    ): MediaItem {
        val preferenceIsExpand = albumBehaviourIsExpand()

        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setAlbumArtist(albumArtist)
            .setIsBrowsable(preferenceIsExpand)
            .setIsPlayable(!preferenceIsExpand)
            .setArtworkUri(artworkUri)
            .setMediaType(MediaMetadata.MEDIA_TYPE_ALBUM)
            .setExtras(groupExtras(group))
            .build()

        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(metadata)
            .build()
    }

    fun playlist(
        id: String,
        title: String?,
        artworkUri: Uri?,
        group: String? = null
    ): MediaItem {
        val preferenceIsExpand = albumBehaviourIsExpand()

        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setIsBrowsable(preferenceIsExpand)
            .setIsPlayable(!preferenceIsExpand)
            .setArtworkUri(artworkUri)
            .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
            .setExtras(groupExtras(group))
            .build()

        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(metadata)
            .build()
    }

    fun track(
        id: String,
        title: String?,
        albumArtist: String?,
        artworkUri: Uri?,
        streamUri: Uri,
        isFavourite: Boolean,
        durationMs: Long?,
        albumTitle: String? = null,
        group: String? = null,
        parent: String? = null
    ): MediaItem {
        val extras = groupExtras(group)
        if (parent != null) {
            extras.putString(PARENT_KEY, parent)
        }

        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setAlbumTitle(albumTitle)
            .setAlbumArtist(albumArtist)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setArtworkUri(artworkUri)
            .setUserRating(HeartRating(isFavourite))
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setDurationMs(durationMs)
            .setExtras(extras)
            .build()

        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(metadata)
            .setUri(streamUri)
            .build()
    }
}

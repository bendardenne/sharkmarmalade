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
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.universalAudioApi
import org.jellyfin.sdk.api.operations.ImageApi
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType

@OptIn(UnstableApi::class)
class MediaItemFactory(
    private val context: Context,
    private val jellyfinApi: ApiClient,
    private val artSize: Int
) {

    companion object {
        const val ROOT_ID = "ROOT_ID"
        const val LATEST_ALBUMS = "LATEST_ALBUMS_ID"
        const val RANDOM_ALBUMS = "RANDOM_ALBUMS_ID"
        const val FAVOURITES = "FAVOURITES_ID"
        const val PLAYLISTS = "PLAYLISTS_ID"
        const val PARENT_KEY = "PARENT_KEY"

        /**
         * URL to stream a track, honouring the bitrate preference. Also used to download tracks.
         */
        fun audioStreamUrl(context: Context, jellyfinApi: ApiClient, id: UUID): String {
            val preferenceBitrate = PreferenceManager
                .getDefaultSharedPreferences(context)
                .getString(PREF_BITRATE, DIRECT_STREAM)!!

            val bitrate =
                if (preferenceBitrate == DIRECT_STREAM) null else preferenceBitrate.toInt()

            // Nice-to-have: it would be nice to force transcoding when the codec is not supported
            //  (eg ALAC).
            //  This would require that we know the codec upfront. we currently don't have access to
            //  it because our BaseItemDtos are mostly fetched via getItemChildren, which queries the
            //  /Items endpoint, which does not include the codec (mediaSources/mediaStreams) in its
            //  response.

            // When a file is not in this list of containers, it will always be transcoded.
            // This list are containers that I tested.
            val allowedContainers = listOf("flac", "mp3", "m4a", "aac", "ogg")
            return jellyfinApi.universalAudioApi.getUniversalAudioStreamUrl(
                id,
                container = allowedContainers,
                audioBitRate = bitrate,
                maxStreamingBitrate = bitrate,
                transcodingContainer = "mp3",
                audioCodec = "mp3",
            )
        }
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
        return albumCategory(LATEST_ALBUMS, context.getString(R.string.latest), "schedule")
    }

    fun randomAlbums(): MediaItem {
        return albumCategory(RANDOM_ALBUMS, context.getString(R.string.random), "casino")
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
            .setTitle(context.getString(R.string.favourites))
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

        val metadata = MediaMetadata.Builder()
            .setTitle(context.getString(R.string.playlists))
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

    private fun forArtist(item: BaseItemDto, group: String? = null): MediaItem {
        val extras = Bundle()
        if (group != null) {
            extras.putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, group)
        }

        extras.putInt(
            MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
        )
        extras.putInt(
            MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
        )

        val metadata = MediaMetadata.Builder()
            .setTitle(item.name)
            .setAlbumArtist(item.albumArtist)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setArtworkUri(artUri(item.id))
            .setMediaType(MediaMetadata.MEDIA_TYPE_ARTIST)
            .setExtras(extras)
            .build()

        return MediaItem.Builder()
            .setMediaId(item.id.toString())
            .setMediaMetadata(metadata)
            .build()
    }

    private fun forAlbum(item: BaseItemDto, group: String? = null): MediaItem {
        val extras = Bundle()
        if (group != null) {
            extras.putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, group)
        }

        val preferenceIsExpand = PreferenceManager
            .getDefaultSharedPreferences(context)
            .getString(PREF_ALBUM_BEHAVIOUR, PLAY) == EXPAND

        val metadata = MediaMetadata.Builder()
            .setTitle(item.name)
            .setAlbumArtist(item.albumArtist)
            .setIsBrowsable(preferenceIsExpand)
            .setIsPlayable(!preferenceIsExpand)
            .setArtworkUri(artUri(item.id))
            .setMediaType(MediaMetadata.MEDIA_TYPE_ALBUM)
            .setExtras(extras)
            .build()

        return MediaItem.Builder()
            .setMediaId(item.id.toString())
            .setMediaMetadata(metadata)
            .build()
    }

    private fun forPlaylist(item: BaseItemDto, group: String? = null): MediaItem {
        val extras = Bundle()
        if (group != null) {
            extras.putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, group)
        }

        val metadata = MediaMetadata.Builder()
            .setTitle(item.name)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setArtworkUri(artUri(item.id))
            .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
            .setExtras(extras)
            .build()

        return MediaItem.Builder()
            .setMediaId(item.id.toString())
            .setMediaMetadata(metadata)
            .build()
    }

    private fun forTrack(
        item: BaseItemDto,
        group: String? = null,
        parent: String? = null
    ): MediaItem {
        // Use the album ID for album art, if present.
        // This way, all tracks in an album have the same URI, which saves some downloads.
        // It probably makes sense most of the time, unless someone uses different images for
        // tracks within the same album, which seems weird.
        val artUrl = artUri(item.albumId ?: item.id)

        val audioStream = audioStreamUrl(context, jellyfinApi, item.id)

        val extras = Bundle()
        if (group != null) {
            extras.putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, group)
        }

        if (parent != null) {
            extras.putString(PARENT_KEY, parent)
        }

        val metadata = MediaMetadata.Builder()
            .setTitle(item.name)
            .setAlbumArtist(item.albumArtist)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setArtworkUri(artUrl)
            .setUserRating(HeartRating(item.userData?.isFavorite == true))
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setDurationMs(item.runTimeTicks?.div(10_000))
            .setExtras(extras)
            .build()

        return MediaItem.Builder()
            .setMediaId(item.id.toString())
            .setMediaMetadata(metadata)
            .setUri(audioStream)
            // Stable key, so downloaded tracks are found regardless of token or bitrate in the URL.
            // Must match the key used by OfflineLibrary.
            .setCustomCacheKey(item.id.toString())
            .build()
    }

    private fun artUri(id: UUID): Uri {
        val artUrl = ImageApi(jellyfinApi).getItemImageUrl(
            id,
            ImageType.PRIMARY,
            quality = 90,
            maxWidth = artSize,
            maxHeight = artSize,
        )
        val localUrl = AlbumArtContentProvider.mapUri(artUrl.toUri())
        return localUrl
    }


    fun create(
        baseItemDto: BaseItemDto,
        group: String? = null,
        parent: String? = null
    ): MediaItem {
        return when (baseItemDto.type) {
            BaseItemKind.MUSIC_ARTIST -> forArtist(baseItemDto, group)
            BaseItemKind.MUSIC_ALBUM -> forAlbum(baseItemDto, group)
            BaseItemKind.PLAYLIST -> forPlaylist(baseItemDto, group)
            BaseItemKind.AUDIO -> forTrack(baseItemDto, group, parent)
            else -> throw UnsupportedOperationException("Can't create mediaItem for ${baseItemDto.type}")
        }
    }
}
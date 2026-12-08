package be.bendardenne.jellyfin.aaos.api

import android.content.Context
import android.util.Log
import androidx.media3.common.HeartRating
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata.MEDIA_TYPE_ARTIST
import androidx.media3.common.MediaMetadata.MEDIA_TYPE_GENRE
import androidx.media3.common.MediaMetadata.MEDIA_TYPE_PLAYLIST
import androidx.media3.common.Rating
import be.bendardenne.jellyfin.aaos.BrowseTabs
import be.bendardenne.jellyfin.aaos.JellyfinAccountManager
import be.bendardenne.jellyfin.aaos.MediaItemFactory
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.ALBUMS_AZ
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.ALBUMS_AZ_PREFIX
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.ARTISTS_AZ
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.ARTISTS_AZ_PREFIX
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.FAVOURITES
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.GENRES
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.GENRE_DECADE_PREFIX
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.GENRE_DECADE_SHUFFLE_PREFIX
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.GENRE_SHUFFLE_PREFIX
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.LATEST_ALBUMS
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.PLAYLISTS
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.RANDOM_ALBUMS
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.RECENTLY_PLAYED
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.ROOT_ID
import be.bendardenne.jellyfin.aaos.R
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.LOG_MARKER
import be.bendardenne.jellyfin.aaos.auth
import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.artistApi
import org.jellyfin.sdk.api.client.extensions.get
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.client.extensions.sessionApi
import org.jellyfin.sdk.api.client.extensions.userDataApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemDtoQueryResult
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ItemFilter
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.PlaybackOrder
import org.jellyfin.sdk.model.api.PlaybackStartInfo
import org.jellyfin.sdk.model.api.PlaybackStopInfo
import org.jellyfin.sdk.model.api.RepeatMode
import org.jellyfin.sdk.model.api.SortOrder
import org.jellyfin.sdk.model.serializer.toUUID

class JellyfinTree(
    private val context: Context,
    private val accountManager: JellyfinAccountManager,
    jellyfin: Jellyfin,
    artSize: Int = 512,
    private val maxItemsPerPage: Int = 120
) : MediaTree {

    val jellyfinApi: ApiClient = jellyfin.createApi()
    private val itemFactory = MediaItemFactory(context)
    private val mapper = JellyfinItemMapper(itemFactory, jellyfinApi, artSize)

    private companion object {
        const val SHUFFLE_TRACKS = 200
        const val RECENT_TRACKS_SCANNED = 200
    }

    private val mediaItems: Cache<String, MediaItem> = CacheBuilder.newBuilder()
        .maximumSize(1000)
        .build()

    override fun onLogin() {
        jellyfinApi.auth(accountManager)
    }

    override suspend fun getItem(id: String): MediaItem = withContext(Dispatchers.IO) {
        if (mediaItems.getIfPresent(id) == null) {
            // Cache miss
            val newItem = when (id) {
                ROOT_ID -> itemFactory.rootNode()
                LATEST_ALBUMS -> itemFactory.latestAlbums()
                RANDOM_ALBUMS -> itemFactory.randomAlbums()
                FAVOURITES -> itemFactory.favourites()
                PLAYLISTS -> itemFactory.playlists()
                GENRES -> itemFactory.genres()
                ARTISTS_AZ -> itemFactory.artistsAz()
                ALBUMS_AZ -> itemFactory.albumsAz()
                RECENTLY_PLAYED -> itemFactory.recentlyPlayed()
                else -> {
                    if (id.startsWith(ARTISTS_AZ_PREFIX) || id.startsWith(ALBUMS_AZ_PREFIX)) {
                        itemFactory.letterFolder(id)
                    } else if (id.startsWith(GENRE_SHUFFLE_PREFIX) ||
                        id.startsWith(GENRE_DECADE_SHUFFLE_PREFIX)
                    ) {
                        itemFactory.shuffle(id)
                    } else if (id.startsWith(GENRE_DECADE_PREFIX)) {
                        val (_, decade) = parseGenreDecadeId(GENRE_DECADE_PREFIX, id)
                        itemFactory.genreDecade(id, decade)
                    } else {
                        val response = jellyfinApi.libraryApi.getItem(id.toUUID())
                        mapper.create(response.content)
                    }
                }
            }

            mediaItems.put(id, newItem)
        }

        mediaItems.getIfPresent(id)!!
    }

    override suspend fun getChildren(id: String): List<MediaItem> = withContext(Dispatchers.IO) {
        when (id) {
            ROOT_ID -> BrowseTabs.selected(context).map { getItem(it) }

            LATEST_ALBUMS -> getLatestAlbums()
            RANDOM_ALBUMS -> getRandomAlbums()
            FAVOURITES -> getFavourite()
            PLAYLISTS -> getPlaylists()
            GENRES -> getGenres()
            ARTISTS_AZ -> getLetters(ARTISTS_AZ_PREFIX)
            ALBUMS_AZ -> getLetters(ALBUMS_AZ_PREFIX)
            RECENTLY_PLAYED -> getRecentlyPlayedAlbums()
            else -> when {
                id.startsWith(ARTISTS_AZ_PREFIX) ->
                    getArtistsByLetter(id.removePrefix(ARTISTS_AZ_PREFIX))

                id.startsWith(ALBUMS_AZ_PREFIX) ->
                    getAlbumsByLetter(id.removePrefix(ALBUMS_AZ_PREFIX))

                id.startsWith(GENRE_SHUFFLE_PREFIX) ->
                    getGenreShuffleTracks(id.removePrefix(GENRE_SHUFFLE_PREFIX))

                id.startsWith(GENRE_DECADE_PREFIX) -> getGenreDecadeChildren(id)
                id.startsWith(GENRE_DECADE_SHUFFLE_PREFIX) -> getGenreDecadeShuffleTracks(id)

                else -> getItemChildren(id)
            }
        }
    }

    private fun cache(
        dto: BaseItemDto,
        group: String? = null,
        parent: String? = null
    ): MediaItem {
        val item = mapper.create(dto, group, parent)
        mediaItems.put(item.mediaId, item)
        return item
    }

    private suspend fun getLatestAlbums(): List<MediaItem> {
        val response = jellyfinApi.libraryApi.getLatestMedia(
            includeItemTypes = listOf(BaseItemKind.MUSIC_ALBUM),
            limit = maxItemsPerPage
        )

        return response.content.map { cache(it) }
    }

    private suspend fun getRandomAlbums(): List<MediaItem> {
        val response = jellyfinApi.libraryApi.getItems(
            includeItemTypes = listOf(BaseItemKind.MUSIC_ALBUM),
            recursive = true,
            sortBy = listOf(ItemSortBy.RANDOM),
            limit = maxItemsPerPage
        )

        return response.content.items.map { cache(it) }
    }

    private suspend fun getGenres(): List<MediaItem> {
        // Not wrapped by the SDK; /Genres misses some music genres.
        val response = jellyfinApi.get<BaseItemDtoQueryResult>(
            "/MusicGenres",
            queryParameters = mapOf(
                "includeItemTypes" to listOf(BaseItemKind.AUDIO),
                "sortBy" to listOf(ItemSortBy.SORT_NAME),
                "enableImages" to false
            )
        )

        return response.content.items.map { cache(it) }
    }

    private suspend fun getGenreChildren(id: String): List<MediaItem> {
        val albums = jellyfinApi.libraryApi.getItems(
            includeItemTypes = listOf(BaseItemKind.MUSIC_ALBUM),
            recursive = true,
            genreIds = listOf(id.toUUID()),
            sortBy = listOf(ItemSortBy.SORT_NAME)
        ).content.items

        val decades = genreDecades(albums.map { it.productionYear })
        val albumGroup = if (decades.isEmpty()) null else context.getString(R.string.albums)

        return listOf(getItem(GENRE_SHUFFLE_PREFIX + id)) +
                decades.map { getItem(genreDecadeId(GENRE_DECADE_PREFIX, id, it)) } +
                albums.map { cache(it, albumGroup) }
    }

    private suspend fun getGenreDecadeChildren(id: String): List<MediaItem> {
        val (genreId, decade) = parseGenreDecadeId(GENRE_DECADE_PREFIX, id)
        val response = jellyfinApi.libraryApi.getItems(
            includeItemTypes = listOf(BaseItemKind.MUSIC_ALBUM),
            recursive = true,
            genreIds = listOf(genreId.toUUID()),
            years = (decade..decade + 9).toList(),
            sortBy = listOf(ItemSortBy.PRODUCTION_YEAR, ItemSortBy.SORT_NAME)
        )

        return listOf(getItem(genreDecadeId(GENRE_DECADE_SHUFFLE_PREFIX, genreId, decade))) +
                response.content.items.map { cache(it) }
    }

    private suspend fun getGenreDecadeShuffleTracks(id: String): List<MediaItem> {
        val (genreId, decade) = parseGenreDecadeId(GENRE_DECADE_SHUFFLE_PREFIX, id)
        val response = jellyfinApi.libraryApi.getItems(
            includeItemTypes = listOf(BaseItemKind.AUDIO),
            recursive = true,
            genreIds = listOf(genreId.toUUID()),
            years = (decade..decade + 9).toList(),
            sortBy = listOf(ItemSortBy.RANDOM),
            limit = SHUFFLE_TRACKS
        )

        return response.content.items.map { cache(it) }
    }

    private suspend fun getGenreShuffleTracks(genreId: String): List<MediaItem> {
        val response = jellyfinApi.libraryApi.getItems(
            includeItemTypes = listOf(BaseItemKind.AUDIO),
            recursive = true,
            genreIds = listOf(genreId.toUUID()),
            sortBy = listOf(ItemSortBy.RANDOM),
            limit = SHUFFLE_TRACKS
        )

        return response.content.items.map { cache(it) }
    }

    private suspend fun getLetters(prefix: String): List<MediaItem> = coroutineScope {
        AZ_LETTERS.map { letter ->
            async {
                val count = nameFilters(letter).sumOf {
                    if (prefix == ARTISTS_AZ_PREFIX) albumArtists(it, countOnly = true).totalRecordCount
                    else albums(it, countOnly = true).totalRecordCount
                }
                letter.takeIf { count > 0 }
            }
        }.awaitAll().filterNotNull().map { getItem(prefix + it) }
    }

    private suspend fun getArtistsByLetter(letter: String): List<MediaItem> =
        nameFilters(letter).flatMap { albumArtists(it, countOnly = false).items }.map { cache(it) }

    private suspend fun getAlbumsByLetter(letter: String): List<MediaItem> =
        nameFilters(letter).flatMap { albums(it, countOnly = false).items }.map { cache(it) }

    private suspend fun albumArtists(filter: NameFilter, countOnly: Boolean) =
        jellyfinApi.artistApi.getAlbumArtists(
            nameStartsWith = filter.startsWith,
            nameLessThan = filter.lessThan,
            nameStartsWithOrGreater = filter.startsWithOrGreater,
            sortBy = if (countOnly) null else listOf(ItemSortBy.SORT_NAME),
            limit = if (countOnly) 1 else null,
            enableImages = if (countOnly) false else null,
            enableTotalRecordCount = countOnly
        ).content

    private suspend fun albums(filter: NameFilter, countOnly: Boolean) =
        jellyfinApi.libraryApi.getItems(
            includeItemTypes = listOf(BaseItemKind.MUSIC_ALBUM),
            recursive = true,
            nameStartsWith = filter.startsWith,
            nameLessThan = filter.lessThan,
            nameStartsWithOrGreater = filter.startsWithOrGreater,
            sortBy = if (countOnly) null else listOf(ItemSortBy.SORT_NAME),
            limit = if (countOnly) 1 else null,
            enableImages = if (countOnly) false else null,
            enableTotalRecordCount = countOnly
        ).content

    private suspend fun getRecentlyPlayedAlbums(): List<MediaItem> {
        // Play dates are on tracks, not albums.
        val tracks = jellyfinApi.libraryApi.getItems(
            includeItemTypes = listOf(BaseItemKind.AUDIO),
            recursive = true,
            filters = listOf(ItemFilter.IS_PLAYED),
            sortBy = listOf(ItemSortBy.DATE_PLAYED),
            sortOrder = listOf(SortOrder.DESCENDING),
            limit = RECENT_TRACKS_SCANNED,
            enableImages = false
        ).content.items

        val albumIds = tracks.mapNotNull { it.albumId }.distinct().take(maxItemsPerPage)
        if (albumIds.isEmpty()) {
            return emptyList()
        }

        val albums = jellyfinApi.libraryApi.getItems(ids = albumIds).content.items
            .associateBy { it.id }
        return albumIds.mapNotNull { albums[it] }.map { cache(it) }
    }

    private suspend fun getPlaylists(): List<MediaItem> {
        val response = jellyfinApi.libraryApi.getItems(
            includeItemTypes = listOf(BaseItemKind.PLAYLIST),
            recursive = true,
            sortOrder = listOf(SortOrder.DESCENDING),
            sortBy = listOf(ItemSortBy.DATE_CREATED),
            limit = maxItemsPerPage
        )

        return response.content.items.map { cache(it) }
    }

    private suspend fun getItemChildren(id: String): List<MediaItem> {
        if (getItem(id).mediaMetadata.mediaType == MEDIA_TYPE_ARTIST) {
            return getArtistAlbums(id)
        }

        if (getItem(id).mediaMetadata.mediaType == MEDIA_TYPE_GENRE) {
            return getGenreChildren(id)
        }

        var sortBy = listOf(
            ItemSortBy.PARENT_INDEX_NUMBER,
            ItemSortBy.INDEX_NUMBER,
            ItemSortBy.SORT_NAME
        )

        // For playlists, we should respect the default order (user's track order)
        if (getItem(id).mediaMetadata.mediaType == MEDIA_TYPE_PLAYLIST) {
            sortBy = listOf(ItemSortBy.DEFAULT)
        }

        val response = jellyfinApi.libraryApi.getItems(
            sortBy = sortBy,
            parentId = id.toUUID()
        )

        return response.content.items.map { cache(it, parent = id) }
    }

    private suspend fun getArtistAlbums(id: String): List<MediaItem> {
        val response = jellyfinApi.libraryApi.getItems(
            sortBy = listOf(
                ItemSortBy.PARENT_INDEX_NUMBER,
                ItemSortBy.INDEX_NUMBER,
                ItemSortBy.SORT_NAME
            ),
            recursive = true,
            includeItemTypes = listOf(BaseItemKind.MUSIC_ALBUM),
            albumArtistIds = listOf(id.toUUID()),
        )

        return response.content.items.map { cache(it) }
    }

    private suspend fun getFavourite(): List<MediaItem> {
        val response = jellyfinApi.libraryApi.getItems(
            recursive = true,
            filters = listOf(ItemFilter.IS_FAVORITE),
            includeItemTypes = listOf(
                BaseItemKind.AUDIO,
                BaseItemKind.MUSIC_ALBUM,
                BaseItemKind.MUSIC_ARTIST
            )
        )

        return response.content.items.map { cache(it, groupForItem(it), parent = FAVOURITES) }
    }

    private fun groupForItem(dto: BaseItemDto): String = (
            if (dto.type == BaseItemKind.MUSIC_ALBUM)
                context.getString(R.string.albums)
            else if (dto.type == BaseItemKind.MUSIC_ARTIST)
                context.getString(R.string.artists)
            else
                context.getString(R.string.tracks)
            )

    override suspend fun search(query: String): List<MediaItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<MediaItem>()

        var response = jellyfinApi.artistApi.getAlbumArtists(
            searchTerm = query,
            limit = 10,
        )

        items.addAll(response.content.items.map { cache(it, context.getString(R.string.artists)) })

        response = jellyfinApi.libraryApi.getItems(
            recursive = true,
            searchTerm = query,
            includeItemTypes = listOf(BaseItemKind.MUSIC_ALBUM),
            limit = 10
        )

        items.addAll(response.content.items.map { cache(it, context.getString(R.string.albums)) })

        response = jellyfinApi.libraryApi.getItems(
            recursive = true,
            searchTerm = query,
            includeItemTypes = listOf(BaseItemKind.PLAYLIST),
            limit = 10
        )

        items.addAll(response.content.items.map {
            cache(
                it,
                context.getString(R.string.playlists)
            )
        })

        response = jellyfinApi.libraryApi.getItems(
            recursive = true,
            searchTerm = query,
            includeItemTypes = listOf(BaseItemKind.AUDIO),
            limit = 20
        )

        items.addAll(response.content.items.map { cache(it, context.getString(R.string.tracks)) })

        items
    }

    override suspend fun setRating(mediaId: String, rating: Rating): Unit = withContext(Dispatchers.IO) {
        try {
            val id = mediaId.toUUID()
            if (rating == HeartRating(true)) {
                Log.i(LOG_MARKER, "Jellyfin: Marking as favorite")
                jellyfinApi.userDataApi.markFavoriteItem(id)
            } else {
                Log.i(LOG_MARKER, "Jellyfin: Unmarking as favorite")
                jellyfinApi.userDataApi.unmarkFavoriteItem(id)
            }
        } catch (e: Exception) {
            Log.e(LOG_MARKER, "Error setting rating in Jellyfin", e)
        }
    }

    override suspend fun reportPlaybackStart(mediaItem: MediaItem): Unit = withContext(Dispatchers.IO) {
        try {
            jellyfinApi.sessionApi.reportPlaybackStart(
                PlaybackStartInfo(
                    itemId = mediaItem.mediaId.toUUID(),
                    isPaused = false,
                    isMuted = false,
                    playMethod = PlayMethod.DIRECT_PLAY, // Not accurate
                    repeatMode = RepeatMode.REPEAT_NONE, // Not accurate
                    playbackOrder = PlaybackOrder.DEFAULT, // Not accurate
                    canSeek = true,
                )
            )
        } catch (e: Exception) {
            Log.e(LOG_MARKER, "Error reporting playback start to Jellyfin", e)
        }
    }

    override suspend fun reportPlaybackStopped(mediaItem: MediaItem, positionMs: Long): Unit = withContext(Dispatchers.IO) {
        try {
            jellyfinApi.sessionApi.reportPlaybackStopped(
                PlaybackStopInfo(
                    itemId = mediaItem.mediaId.toUUID(),
                    positionTicks = 10000 * positionMs,
                    failed = false
                )
            )
        } catch (e: Exception) {
            Log.e(LOG_MARKER, "Error reporting playback stopped to Jellyfin", e)
        }
    }

    /**
     * Clears the cached MediaItems.
     */
    override fun evictCache() {
        mediaItems.invalidateAll()
    }
}

internal data class NameFilter(
    val startsWith: String? = null,
    val lessThan: String? = null,
    val startsWithOrGreater: String? = null
)

// Sort names are lower case; "{" comes after "z".
internal fun nameFilters(letter: String): List<NameFilter> =
    if (letter == "#") listOf(NameFilter(lessThan = "a"), NameFilter(startsWithOrGreater = "{"))
    else listOf(NameFilter(startsWith = letter.lowercase()))

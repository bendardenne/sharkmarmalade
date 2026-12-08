package be.bendardenne.jellyfin.aaos.api

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.HeartRating
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Rating
import androidx.media3.common.util.UnstableApi
import be.bendardenne.jellyfin.aaos.AlbumArtContentProvider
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
import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import dev.zt64.subsonic.api.model.Album
import dev.zt64.subsonic.api.model.AlbumListType
import dev.zt64.subsonic.api.model.Artist
import dev.zt64.subsonic.api.model.Playlist
import dev.zt64.subsonic.api.model.Song
import dev.zt64.subsonic.client.SubsonicClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.ExperimentalTime

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalTime::class)
class SubsonicTree(
    private val context: Context,
    private val accountManager: JellyfinAccountManager,
    private val artSize: Int = 512
) : MediaTree {

    private companion object {
        // Followed by the genre name: Subsonic genres have no ID.
        const val GENRE_PREFIX = "GENRE:"
        const val SHUFFLE_TRACKS = 200
    }

    private val itemFactory = MediaItemFactory(context)

    private val mediaItems: Cache<String, MediaItem> = CacheBuilder.newBuilder()
        .maximumSize(1000)
        .build()

    private val serverUrl: String
        get() = accountManager.server ?: ""

    private val username: String
        get() = accountManager.username ?: ""

    private val tokenOrPassword: String
        get() = accountManager.token ?: ""

    private val apiDelegate = lazy {
        createSubsonicApi(serverUrl, username, tokenOrPassword)
    }
    private val api: SubsonicClient by apiDelegate

    fun close() {
        if (apiDelegate.isInitialized()) {
            api.close()
        }
    }

    override fun onLogin() {
        evictCache()
    }

    override fun evictCache() {
        mediaItems.invalidateAll()
        lastGenreAlbums = null
        artistLetters = null
        albumLetters = null
    }

    override suspend fun getItem(id: String): MediaItem {
        val cached = mediaItems.getIfPresent(id)
        if (cached != null) return cached

        val item = when (id) {
            ROOT_ID -> itemFactory.rootNode()
            LATEST_ALBUMS -> itemFactory.latestAlbums()
            RANDOM_ALBUMS -> itemFactory.randomAlbums()
            FAVOURITES -> itemFactory.favourites()
            PLAYLISTS -> itemFactory.playlists()
            GENRES -> itemFactory.genres()
            ARTISTS_AZ -> itemFactory.artistsAz()
            ALBUMS_AZ -> itemFactory.albumsAz()
            RECENTLY_PLAYED -> itemFactory.recentlyPlayed()
            else -> when {
                id.startsWith(ARTISTS_AZ_PREFIX) || id.startsWith(ALBUMS_AZ_PREFIX) ->
                    itemFactory.letterFolder(id)

                id.startsWith(GENRE_PREFIX) -> itemFactory.genre(id, id.removePrefix(GENRE_PREFIX))
                id.startsWith(GENRE_SHUFFLE_PREFIX) -> itemFactory.shuffle(id)
                id.startsWith(GENRE_DECADE_SHUFFLE_PREFIX) -> itemFactory.shuffle(id)
                id.startsWith(GENRE_DECADE_PREFIX) ->
                    itemFactory.genreDecade(id, parseGenreDecadeId(GENRE_DECADE_PREFIX, id).second)

                else -> fetchItemFromSubsonic(id)
            }
        }

        if (item != null) {
            mediaItems.put(id, item)
            return item
        }

        return itemFactory.rootNode()
    }

    override suspend fun getChildren(id: String): List<MediaItem> {
        return when (id) {
            ROOT_ID -> BrowseTabs.selected(context).map { getItem(it) }
            LATEST_ALBUMS -> getLatestAlbums()
            RANDOM_ALBUMS -> getRandomAlbums()
            FAVOURITES -> getFavourites()
            PLAYLISTS -> getPlaylists()
            GENRES -> getGenres()
            ARTISTS_AZ -> getLetters(ARTISTS_AZ_PREFIX) { loadArtistLetters() }
            ALBUMS_AZ -> getLetters(ALBUMS_AZ_PREFIX) { loadAlbumLetters() }
            RECENTLY_PLAYED -> getRecentlyPlayedAlbums()
            else -> when {
                id.startsWith(ARTISTS_AZ_PREFIX) ->
                    getLetter(id.removePrefix(ARTISTS_AZ_PREFIX)) { artistLetters ?: loadArtistLetters() }

                id.startsWith(ALBUMS_AZ_PREFIX) ->
                    getLetter(id.removePrefix(ALBUMS_AZ_PREFIX)) { albumLetters ?: loadAlbumLetters() }

                id.startsWith(GENRE_PREFIX) -> getGenreChildren(id.removePrefix(GENRE_PREFIX))
                id.startsWith(GENRE_SHUFFLE_PREFIX) ->
                    getGenreShuffleTracks(id.removePrefix(GENRE_SHUFFLE_PREFIX + GENRE_PREFIX))

                id.startsWith(GENRE_DECADE_PREFIX) -> getGenreDecadeChildren(id)
                id.startsWith(GENRE_DECADE_SHUFFLE_PREFIX) -> getGenreDecadeShuffleTracks(id)

                else -> getItemChildren(id)
            }
        }
    }

    private suspend fun getLatestAlbums(): List<MediaItem> {
        return try {
            val albums = api.getAlbumsID3(AlbumListType.Newest, size = 120)
            albums.map {
                val item = createAlbumItem(it)
                mediaItems.put(item.mediaId, item)
                item
            }
        } catch (e: Exception) {
            try {
                val albums = api.getAlbums(AlbumListType.Newest, size = 120)
                albums.map {
                    val item = createAlbumItem(it)
                    mediaItems.put(item.mediaId, item)
                    item
                }
            } catch (e2: Exception) {
                Log.e(LOG_MARKER, "Failed to get latest albums", e2)
                emptyList()
            }
        }
    }

    private suspend fun getRandomAlbums(): List<MediaItem> {
        return try {
            val albums = api.getAlbumsID3(AlbumListType.Random, size = 120)
            albums.map {
                val item = createAlbumItem(it)
                mediaItems.put(item.mediaId, item)
                item
            }
        } catch (e: Exception) {
            try {
                val albums = api.getAlbums(AlbumListType.Random, size = 120)
                albums.map {
                    val item = createAlbumItem(it)
                    mediaItems.put(item.mediaId, item)
                    item
                }
            } catch (e2: Exception) {
                Log.e(LOG_MARKER, "Failed to get random albums", e2)
                emptyList()
            }
        }
    }

    private suspend fun getGenres(): List<MediaItem> = withContext(Dispatchers.IO) {
        try {
            val genres = api.getGenres()
            // All 0 when the server leaves the counts out.
            genres.filter { it.songCount > 0 }.ifEmpty { genres }
                .sortedBy { it.name.lowercase() }
                .map { getItem(GENRE_PREFIX + it.name) }
        } catch (e: Exception) {
            Log.e(LOG_MARKER, "Failed to get genres", e)
            emptyList()
        }
    }

    // Albums of the genre page opened last, reused by its decade pages.
    @Volatile
    private var lastGenreAlbums: Pair<String, List<Album>>? = null

    private suspend fun getGenreAlbums(genre: String, reuse: Boolean): List<Album> {
        lastGenreAlbums?.takeIf { reuse && it.first == genre }?.let { return it.second }
        return getAllAlbums(AlbumListType.ByGenre(genre)).sortedBy(::albumSortKey)
            .also { lastGenreAlbums = genre to it }
    }

    private suspend fun getGenreChildren(genre: String): List<MediaItem> =
        withContext(Dispatchers.IO) {
            try {
                val albums = getGenreAlbums(genre, reuse = false)
                val decades = genreDecades(albums.map { it.year })
                val albumGroup = if (decades.isEmpty()) null else context.getString(R.string.albums)
                val genreId = GENRE_PREFIX + genre

                listOf(getItem(GENRE_SHUFFLE_PREFIX + genreId)) +
                        decades.map { getItem(genreDecadeId(GENRE_DECADE_PREFIX, genreId, it)) } +
                        albums.map {
                            val item = createAlbumItem(it, albumGroup)
                            mediaItems.put(item.mediaId, item)
                            item
                        }
            } catch (e: Exception) {
                Log.e(LOG_MARKER, "Failed to get albums of genre $genre", e)
                emptyList()
            }
        }

    // getAlbumList2 can't filter by genre and year at once.
    private suspend fun getGenreDecadeChildren(id: String): List<MediaItem> =
        withContext(Dispatchers.IO) {
            try {
                val (genreId, decade) = parseGenreDecadeId(GENRE_DECADE_PREFIX, id)
                val albums = getGenreAlbums(genreId.removePrefix(GENRE_PREFIX), reuse = true)
                    .filter { album -> album.year?.let { it in decade..decade + 9 } == true }
                    .sortedBy { it.year }

                listOf(getItem(genreDecadeId(GENRE_DECADE_SHUFFLE_PREFIX, genreId, decade))) +
                        albums.map {
                            val item = createAlbumItem(it)
                            mediaItems.put(item.mediaId, item)
                            item
                        }
            } catch (e: Exception) {
                Log.e(LOG_MARKER, "Failed to get albums of $id", e)
                emptyList()
            }
        }

    private suspend fun getGenreDecadeShuffleTracks(id: String): List<MediaItem> =
        withContext(Dispatchers.IO) {
            try {
                val (genreId, decade) = parseGenreDecadeId(GENRE_DECADE_SHUFFLE_PREFIX, id)
                api.getRandomSongs(
                    size = SHUFFLE_TRACKS,
                    genre = genreId.removePrefix(GENRE_PREFIX),
                    fromYear = decade,
                    toYear = decade + 9
                ).map {
                    val item = createSongItem(it)
                    mediaItems.put(item.mediaId, item)
                    item
                }
            } catch (e: Exception) {
                Log.e(LOG_MARKER, "Failed to get random tracks of $id", e)
                emptyList()
            }
        }

    private suspend fun getGenreShuffleTracks(genre: String): List<MediaItem> =
        withContext(Dispatchers.IO) {
            try {
                api.getRandomSongs(size = SHUFFLE_TRACKS, genre = genre).map {
                    val item = createSongItem(it)
                    mediaItems.put(item.mediaId, item)
                    item
                }
            } catch (e: Exception) {
                Log.e(LOG_MARKER, "Failed to get random tracks of genre $genre", e)
                emptyList()
            }
        }

    // Loaded when Artists or Albums A–Z opens, reused by its letter pages.
    @Volatile
    private var artistLetters: Map<String, List<MediaItem>>? = null

    @Volatile
    private var albumLetters: Map<String, List<MediaItem>>? = null

    private suspend fun loadArtistLetters(): Map<String, List<MediaItem>> =
        api.getArtists().index
            .filter { it.artists.isNotEmpty() }
            .associate { index -> index.name to index.artists.map { createArtistItem(it) } }
            .also { artistLetters = it }

    private suspend fun loadAlbumLetters(): Map<String, List<MediaItem>> {
        val byLetter = getAllAlbums(AlbumListType.AlphabeticalByName)
            .groupBy { azLetter(albumSortKey(it)) }
        return AZ_LETTERS.filter { it in byLetter }
            .associateWith { letter ->
                byLetter.getValue(letter).sortedBy(::albumSortKey).map { createAlbumItem(it) }
            }
            .also { albumLetters = it }
    }

    private suspend fun getLetters(
        prefix: String,
        load: suspend () -> Map<String, List<MediaItem>>
    ): List<MediaItem> = withContext(Dispatchers.IO) {
        try {
            load().keys.map { getItem(prefix + it) }
        } catch (e: Exception) {
            Log.e(LOG_MARKER, "Failed to get the letters of $prefix", e)
            emptyList()
        }
    }

    private suspend fun getLetter(
        letter: String,
        letters: suspend () -> Map<String, List<MediaItem>>
    ): List<MediaItem> = withContext(Dispatchers.IO) {
        try {
            letters()[letter].orEmpty().onEach { mediaItems.put(it.mediaId, it) }
        } catch (e: Exception) {
            Log.e(LOG_MARKER, "Failed to get the items under $letter", e)
            emptyList()
        }
    }

    private suspend fun getAllAlbums(type: AlbumListType): List<Album> {
        val albums = mutableListOf<Album>()
        do {
            val page = api.getAlbumsID3(type, size = ALBUM_PAGE_SIZE, offset = albums.size)
            albums.addAll(page)
        } while (page.size == ALBUM_PAGE_SIZE && albums.size < MAX_ALBUMS)
        return albums
    }

    private suspend fun getRecentlyPlayedAlbums(): List<MediaItem> {
        return try {
            val albums = api.getAlbumsID3(AlbumListType.Recent, size = 120)
            albums.map {
                val item = createAlbumItem(it)
                mediaItems.put(item.mediaId, item)
                item
            }
        } catch (e: Exception) {
            try {
                val albums = api.getAlbums(AlbumListType.Recent, size = 120)
                albums.map {
                    val item = createAlbumItem(it)
                    mediaItems.put(item.mediaId, item)
                    item
                }
            } catch (e2: Exception) {
                Log.e(LOG_MARKER, "Failed to get recently played albums", e2)
                emptyList()
            }
        }
    }

    private suspend fun getFavourites(): List<MediaItem> {
        return try {
            val starred = api.getStarredID3()
            val items = mutableListOf<MediaItem>()

            starred.artists.forEach {
                val item = createArtistItem(it, context.getString(R.string.artists))
                mediaItems.put(item.mediaId, item)
                items.add(item)
            }

            starred.albums.forEach {
                val item = createAlbumItem(it, context.getString(R.string.albums))
                mediaItems.put(item.mediaId, item)
                items.add(item)
            }

            starred.songs.forEach {
                val item = createSongItem(it, context.getString(R.string.tracks), parent = FAVOURITES)
                mediaItems.put(item.mediaId, item)
                items.add(item)
            }

            items
        } catch (e: Exception) {
            Log.e(LOG_MARKER, "Failed to get favourites", e)
            emptyList()
        }
    }

    private suspend fun getPlaylists(): List<MediaItem> {
        return try {
            val playlists = api.getPlaylists()
            playlists.map {
                val item = createPlaylistItem(it)
                mediaItems.put(item.mediaId, item)
                item
            }
        } catch (e: Exception) {
            Log.e(LOG_MARKER, "Failed to get playlists", e)
            emptyList()
        }
    }

    private suspend fun getItemChildren(id: String): List<MediaItem> {
        val currentItem = getItem(id)

        if (currentItem.mediaMetadata.mediaType == MediaMetadata.MEDIA_TYPE_ARTIST) {
            return try {
                val artist = api.getArtist(id)
                val albums = artist.album
                albums.map {
                    val item = createAlbumItem(it)
                    mediaItems.put(item.mediaId, item)
                    item
                }
            } catch (e: Exception) {
                Log.e(LOG_MARKER, "Failed to get children of $id", e)
                emptyList()
            }
        }

        if (currentItem.mediaMetadata.mediaType == MediaMetadata.MEDIA_TYPE_ALBUM) {
            return try {
                val album = api.getAlbum(id)
                val songs = album.songs
                songs.map {
                    val item = createSongItem(it, parent = id)
                    mediaItems.put(item.mediaId, item)
                    item
                }
            } catch (e: Exception) {
                Log.e(LOG_MARKER, "Failed to get children of $id", e)
                emptyList()
            }
        }

        if (currentItem.mediaMetadata.mediaType == MediaMetadata.MEDIA_TYPE_PLAYLIST) {
            return try {
                val playlist = api.getPlaylist(id)
                val entries = playlist.songs
                entries.map {
                    val item = createSongItem(it, parent = id)
                    mediaItems.put(item.mediaId, item)
                    item
                }
            } catch (e: Exception) {
                Log.e(LOG_MARKER, "Failed to get children of $id", e)
                emptyList()
            }
        }

        return emptyList()
    }

    private suspend fun fetchItemFromSubsonic(id: String): MediaItem? {
        try {
            val song = api.getSong(id)
            return createSongItem(song)
        } catch (e: Exception) {
            Log.d(LOG_MARKER, "Lookup of $id failed", e)
        }

        try {
            val album = api.getAlbum(id)
            return createAlbumItem(album)
        } catch (e: Exception) {
            Log.d(LOG_MARKER, "Lookup of $id failed", e)
        }

        try {
            val artist = api.getArtist(id)
            return createArtistItem(artist)
        } catch (e: Exception) {
            Log.d(LOG_MARKER, "Lookup of $id failed", e)
        }

        try {
            val playlist = api.getPlaylist(id)
            return createPlaylistItem(playlist)
        } catch (e: Exception) {
            Log.d(LOG_MARKER, "Lookup of $id failed", e)
        }

        return null
    }

    override suspend fun search(query: String): List<MediaItem> {
        return try {
            val result = api.searchID3(
                query = query,
                artistCount = 10,
                albumCount = 10,
                songCount = 20
            )
            val items = mutableListOf<MediaItem>()

            result.artists.forEach {
                val item = createArtistItem(it, context.getString(R.string.artists))
                mediaItems.put(item.mediaId, item)
                items.add(item)
            }

            result.albums.forEach {
                val item = createAlbumItem(it, context.getString(R.string.albums))
                mediaItems.put(item.mediaId, item)
                items.add(item)
            }

            result.songs.forEach {
                val item = createSongItem(it, context.getString(R.string.tracks))
                mediaItems.put(item.mediaId, item)
                items.add(item)
            }

            items
        } catch (e: Exception) {
            Log.e(LOG_MARKER, "Search failed", e)
            emptyList()
        }
    }

    override suspend fun setRating(mediaId: String, rating: Rating) {
        val isFavorite = rating == HeartRating(true)
        Log.i(LOG_MARKER, "Subsonic: Setting rating $rating for $mediaId")
        try {
            if (isFavorite) {
                api.star(mediaId)
            } else {
                api.unstar(mediaId)
            }
        } catch (e: Exception) {
            Log.e(LOG_MARKER, "Rating failed for $mediaId", e)
        }
    }

    override suspend fun reportPlaybackStart(mediaItem: MediaItem) {
        try {
            Log.i(LOG_MARKER, "Subsonic: Playback start for ${mediaItem.mediaId}")
            api.scrobble(mediaItem.mediaId, submission = false)
        } catch (e: Exception) {
            Log.e(LOG_MARKER, "Playback start scrobble failed", e)
        }
    }

    override suspend fun reportPlaybackStopped(mediaItem: MediaItem, positionMs: Long) {
        try {
            Log.i(LOG_MARKER, "Subsonic: Playback stopped for ${mediaItem.mediaId}")
            api.scrobble(mediaItem.mediaId, submission = true)
        } catch (e: Exception) {
            Log.e(LOG_MARKER, "Playback stop scrobble failed", e)
        }
    }

    private fun createArtistItem(artist: Artist, group: String? = null): MediaItem {
        val artCover = artist.coverArtId ?: artist.artistImageUrl
        return itemFactory.artist(artist.id, artist.name, artCover?.let { getArtUri(it) }, group = group)
    }

    private fun createAlbumItem(album: Album, group: String? = null): MediaItem {
        return itemFactory.album(
            album.id,
            album.name,
            album.artistName,
            album.coverArtId?.let { getArtUri(it) },
            group
        )
    }

    private fun createPlaylistItem(playlist: Playlist, group: String? = null): MediaItem {
        return itemFactory.playlist(
            playlist.id,
            playlist.name,
            playlist.coverArtId?.let { getArtUri(it) },
            group
        )
    }

    private fun createSongItem(
        song: Song,
        group: String? = null,
        parent: String? = null
    ): MediaItem {
        val streamUrl = api.getStreamUrl(
            song.id,
            maxBitRate = itemFactory.preferredBitrate()?.takeIf { it > 0 } ?: 0
        )

        return itemFactory.track(
            id = song.id,
            title = song.title,
            albumArtist = song.artistName,
            artworkUri = getArtUri(song.coverArtId ?: song.albumId ?: song.id),
            streamUri = streamUrl.toUri(),
            isFavourite = song.starredAt != null,
            durationMs = song.duration?.inWholeMilliseconds?.takeIf { it > 0 },
            albumTitle = song.albumTitle,
            group = group,
            parent = parent
        )
    }

    private fun getArtUri(coverArtId: String): android.net.Uri {
        val remoteUrl = api.getCoverArtUrl(coverArtId, size = artSize.toString(), auth = true)
        val cacheKey = subsonicArtworkCacheKey(serverUrl, username, coverArtId, artSize)
        return AlbumArtContentProvider.mapUri(remoteUrl.toUri(), cacheKey)
    }
}

// getAlbumList2's maximum size.
private const val ALBUM_PAGE_SIZE = 500
// In case a server ignores the offset.
private const val MAX_ALBUMS = 50_000

private fun albumSortKey(album: Album): String =
    (album.sortName?.takeIf(String::isNotBlank) ?: album.name).lowercase()

internal fun subsonicArtworkCacheKey(
    serverUrl: String,
    username: String,
    coverArtId: String,
    size: Int
): String {
    // Length prefixes keep identities unambiguous even when values contain delimiters.
    return listOf("subsonic-cover-art", serverUrl, username, coverArtId, size.toString())
        .joinToString("") { "${it.length}:$it" }
}

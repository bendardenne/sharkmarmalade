package be.bendardenne.jellyfin.aaos.api

import androidx.media3.common.MediaItem
import be.bendardenne.jellyfin.aaos.voice.VoiceCandidate
import be.bendardenne.jellyfin.aaos.voice.VoiceFocus
import be.bendardenne.jellyfin.aaos.voice.VoiceRanker
import be.bendardenne.jellyfin.aaos.voice.VoiceSearchBackend
import dev.zt64.subsonic.api.model.Genre
import dev.zt64.subsonic.api.model.Playlist
import dev.zt64.subsonic.api.model.Song
import dev.zt64.subsonic.client.SubsonicClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** One per request: the playlist and genre lists are fetched once. Genres are identified by name. */
class SubsonicVoiceBackend(
    private val api: SubsonicClient,
    private val toItem: (song: Song, parent: String?) -> MediaItem,
) : VoiceSearchBackend {

    companion object {
        private const val SEARCH_LIMIT = 15
        private const val PARALLEL_ALBUMS = 4
    }

    private val listsLock = Mutex()
    private var playlists: List<Playlist>? = null
    private var genres: List<Genre>? = null

    override suspend fun search(term: String, kind: VoiceFocus): List<VoiceCandidate> =
        withContext(Dispatchers.IO) {
            when (kind) {
                VoiceFocus.PLAYLIST -> allPlaylists().filter { contains(it.name, term) }
                    .take(SEARCH_LIMIT)
                    .map { VoiceCandidate(it.id, VoiceFocus.PLAYLIST, it.name) }

                VoiceFocus.ARTIST -> api.searchID3(term, artistCount = SEARCH_LIMIT, albumCount = 0, songCount = 0)
                    .artists.map { VoiceCandidate(it.id, VoiceFocus.ARTIST, it.name, listOf(it.name)) }

                VoiceFocus.ALBUM -> api.searchID3(term, artistCount = 0, albumCount = SEARCH_LIMIT, songCount = 0)
                    .albums.map {
                        VoiceCandidate(it.id, VoiceFocus.ALBUM, it.name, listOfNotNull(it.artistName))
                    }

                VoiceFocus.TRACK -> api.searchID3(term, artistCount = 0, albumCount = 0, songCount = 2 * SEARCH_LIMIT)
                    .songs.map {
                        VoiceCandidate(
                            it.id, VoiceFocus.TRACK, it.title,
                            listOfNotNull(it.artistName, it.displayAlbumArtist).distinct(),
                            albumId = it.albumId,
                        )
                    }

                VoiceFocus.GENRE -> allGenres().filter { contains(it.name, term) }
                    .take(SEARCH_LIMIT)
                    .map { VoiceCandidate(it.name, VoiceFocus.GENRE, it.name) }

                VoiceFocus.ANY, VoiceFocus.FAVOURITES -> emptyList()
            }
        }

    // Subsonic can't search playlists or genres.
    private fun contains(name: String, term: String): Boolean {
        val t = VoiceRanker.normalize(term)
        return t.isNotEmpty() && VoiceRanker.normalize(name).contains(t)
    }

    private suspend fun allPlaylists(): List<Playlist> =
        listsLock.withLock { playlists ?: api.getPlaylists().also { playlists = it } }

    private suspend fun allGenres(): List<Genre> =
        listsLock.withLock { genres ?: api.getGenres().also { genres = it } }

    override suspend fun albumTracks(albumId: String): List<MediaItem> =
        withContext(Dispatchers.IO) { api.getAlbum(albumId).songs.map { toItem(it, albumId) } }

    override suspend fun playlistTracks(playlistId: String): List<MediaItem> =
        withContext(Dispatchers.IO) { api.getPlaylist(playlistId).songs.map { toItem(it, playlistId) } }

    // getRandomSongs can't filter by artist.
    override suspend fun artistTracks(artistId: String, limit: Int): List<MediaItem> =
        withContext(Dispatchers.IO) {
            val permits = Semaphore(PARALLEL_ALBUMS)
            api.getArtist(artistId).album
                .map { album -> async { permits.withPermit { api.getAlbum(album.id).songs } } }
                .awaitAll()
                .flatten()
                .shuffled()
                .take(limit)
                .map { toItem(it, null) }
        }

    override suspend fun genreTracks(genreId: String, limit: Int, decade: Int?): List<MediaItem> =
        randomSongs(limit, genre = genreId, decade = decade)

    override suspend fun decadeTracks(decade: Int, limit: Int): List<MediaItem> =
        randomSongs(limit, decade = decade)

    override suspend fun randomTracks(limit: Int): List<MediaItem> = randomSongs(limit)

    private suspend fun randomSongs(
        limit: Int,
        genre: String? = null,
        decade: Int? = null,
    ): List<MediaItem> = withContext(Dispatchers.IO) {
        api.getRandomSongs(limit, genre, decade, decade?.let { it + 9 }).map { toItem(it, null) }
    }
}

package be.bendardenne.jellyfin.aaos.api

import androidx.media3.common.MediaItem
import be.bendardenne.jellyfin.aaos.voice.VoiceCandidate
import be.bendardenne.jellyfin.aaos.voice.VoiceFocus
import be.bendardenne.jellyfin.aaos.voice.VoiceSearchBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.artistApi
import org.jellyfin.sdk.api.client.extensions.get
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemDtoQueryResult
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.serializer.toUUID

/** [toItem] maps and caches tracks; [children] is the tree's getChildren. */
class JellyfinVoiceBackend(
    private val api: ApiClient,
    private val toItem: (BaseItemDto) -> MediaItem,
    private val children: suspend (String) -> List<MediaItem>,
) : VoiceSearchBackend {

    companion object {
        private const val SEARCH_LIMIT = 15
        private const val GENRE_SEARCH_LIMIT = 100
    }

    override suspend fun search(term: String, kind: VoiceFocus): List<VoiceCandidate> =
        withContext(Dispatchers.IO) {
            when (kind) {
                VoiceFocus.PLAYLIST -> items(term, BaseItemKind.PLAYLIST)
                VoiceFocus.ARTIST -> artists(term)
                VoiceFocus.ALBUM -> items(term, BaseItemKind.MUSIC_ALBUM)
                VoiceFocus.TRACK -> items(term, BaseItemKind.AUDIO)
                VoiceFocus.GENRE -> genres(term)
                VoiceFocus.ANY, VoiceFocus.FAVOURITES -> emptyList()
            }
        }

    private suspend fun items(term: String, kind: BaseItemKind): List<VoiceCandidate> =
        api.libraryApi.getItems(
            recursive = true,
            searchTerm = term,
            includeItemTypes = listOf(kind),
            limit = if (kind == BaseItemKind.AUDIO) 2 * SEARCH_LIMIT else SEARCH_LIMIT,
            enableImages = false,
            enableUserData = false,
        ).content.items.mapNotNull { it.toCandidate() }

    private suspend fun artists(term: String): List<VoiceCandidate> =
        api.artistApi.getArtists(
            searchTerm = term, limit = SEARCH_LIMIT, enableImages = false, enableUserData = false,
        ).content.items.mapNotNull { it.toCandidate() }

    // Not in the SDK; /Genres misses music-only genres.
    private suspend fun genres(term: String): List<VoiceCandidate> =
        api.get<BaseItemDtoQueryResult>(
            "/MusicGenres",
            queryParameters = mapOf(
                "searchTerm" to term,
                "includeItemTypes" to listOf(BaseItemKind.AUDIO),
                "limit" to GENRE_SEARCH_LIMIT,
                "enableImages" to false,
            )
        ).content.items.mapNotNull { it.toCandidate() }

    private fun BaseItemDto.toCandidate(): VoiceCandidate? {
        val kind = when (type) {
            BaseItemKind.PLAYLIST -> VoiceFocus.PLAYLIST
            BaseItemKind.MUSIC_ARTIST -> VoiceFocus.ARTIST
            BaseItemKind.MUSIC_ALBUM -> VoiceFocus.ALBUM
            BaseItemKind.AUDIO -> VoiceFocus.TRACK
            BaseItemKind.MUSIC_GENRE -> VoiceFocus.GENRE
            else -> return null
        }
        val artistNames = (artists.orEmpty() + listOfNotNull(albumArtist)).distinct()
        return VoiceCandidate(
            id = id.toString(),
            kind = kind,
            name = name ?: return null,
            artists = if (kind == VoiceFocus.ARTIST) listOfNotNull(name) else artistNames,
            albumId = albumId?.toString(),
        )
    }

    override suspend fun albumTracks(albumId: String): List<MediaItem> = children(albumId)

    override suspend fun playlistTracks(playlistId: String): List<MediaItem> = children(playlistId)

    override suspend fun artistTracks(artistId: String, limit: Int): List<MediaItem> =
        queryTracks(limit, artistIds = listOf(artistId.toUUID()))

    override suspend fun genreTracks(genreId: String, limit: Int, decade: Int?): List<MediaItem> =
        queryTracks(limit, genreIds = listOf(genreId.toUUID()), years = decade?.let(::decadeYears))

    override suspend fun decadeTracks(decade: Int, limit: Int): List<MediaItem> =
        queryTracks(limit, years = decadeYears(decade))

    private fun decadeYears(decade: Int) = (decade..decade + 9).toList()

    override suspend fun randomTracks(limit: Int): List<MediaItem> = queryTracks(limit)

    private suspend fun queryTracks(
        limit: Int,
        artistIds: List<UUID>? = null,
        genreIds: List<UUID>? = null,
        years: List<Int>? = null,
    ): List<MediaItem> = withContext(Dispatchers.IO) {
        api.libraryApi.getItems(
            recursive = true,
            includeItemTypes = listOf(BaseItemKind.AUDIO),
            artistIds = artistIds,
            genreIds = genreIds,
            years = years,
            sortBy = listOf(ItemSortBy.RANDOM),
            limit = limit,
        ).content.items.map(toItem)
    }
}

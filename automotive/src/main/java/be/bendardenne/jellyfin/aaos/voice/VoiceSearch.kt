package be.bendardenne.jellyfin.aaos.voice

import android.provider.MediaStore
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.FAVOURITES
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.LOG_MARKER
import be.bendardenne.jellyfin.aaos.api.MediaTree

data class VoiceResult(
    val tracks: List<MediaItem>,
    /** C.INDEX_UNSET: the first track of the shuffle order. */
    val startIndex: Int,
    val shuffle: Boolean,
    val startPositionMs: Long = C.TIME_UNSET,
)

sealed interface VoiceOutcome {
    data class Play(val result: VoiceResult) : VoiceOutcome
    /** No particular item asked for ("play some music"). */
    data class Unspecified(val shuffle: Boolean) : VoiceOutcome
    data object NotFound : VoiceOutcome
}

/** Resolves a play-from-search request to a queue. */
class VoiceSearch(
    private val tree: MediaTree,
    private val appLabel: String?,
) {
    companion object {
        const val MAX_TRACKS = 500

        fun isSearchRequest(item: MediaItem): Boolean =
            item.mediaId.isEmpty() && item.requestMetadata.searchQuery != null
    }

    private val backend = tree.voiceSearchBackend()

    suspend fun resolve(item: MediaItem): VoiceOutcome {
        val readings = readings(item)
        Log.i(LOG_MARKER, "Voice query '${item.requestMetadata.searchQuery}' " +
                "extras=${item.requestMetadata.extras} -> $readings")
        val first = readings.first()
        if (first.name.isBlank() && !first.isDecadeOnly) return VoiceOutcome.Unspecified(first.shuffle)

        val planner = VoicePlanner(backend)
        val plan = if (first.focus == VoiceFocus.FAVOURITES) VoicePlan.Favourites(first.shuffle)
        else planner.findPlan(readings)
        planner.searchFailure?.let { Log.w(LOG_MARKER, "Voice search: a search failed", it) }
        if (plan == null) {
            // The item may be there: report the failure, not "not found".
            planner.searchFailure?.let { throw it }
            return VoiceOutcome.NotFound
        }
        Log.i(LOG_MARKER, "Voice plan: $plan")
        return toQueue(plan)?.let { VoiceOutcome.Play(it) } ?: VoiceOutcome.NotFound
    }

    suspend fun shuffleLibrary(): VoiceResult? = queue(backend.randomTracks(MAX_TRACKS), null, true)

    @Suppress("DEPRECATION") // EXTRA_MEDIA_PLAYLIST
    private fun readings(item: MediaItem): List<VoiceRequest> {
        val extras = item.requestMetadata.extras
        return VoiceQueryParser.readings(
            query = item.requestMetadata.searchQuery,
            focusExtra = extras?.getString(MediaStore.EXTRA_MEDIA_FOCUS),
            artistExtra = extras?.getString(MediaStore.EXTRA_MEDIA_ARTIST),
            albumExtra = extras?.getString(MediaStore.EXTRA_MEDIA_ALBUM),
            titleExtra = extras?.getString(MediaStore.EXTRA_MEDIA_TITLE),
            playlistExtra = extras?.getString(MediaStore.EXTRA_MEDIA_PLAYLIST),
            genreExtra = extras?.getString(MediaStore.EXTRA_MEDIA_GENRE),
            appLabel = appLabel,
        )
    }

    private suspend fun toQueue(plan: VoicePlan): VoiceResult? = when (plan) {
        is VoicePlan.Playlist -> queue(backend.playlistTracks(plan.id), null, plan.shuffle)
        is VoicePlan.Album -> queue(backend.albumTracks(plan.id), plan.startTrackId, plan.shuffle)
        is VoicePlan.Track -> {
            val album = plan.albumId?.let { backend.albumTracks(it) }.orEmpty()
            if (album.any { it.mediaId == plan.id }) queue(album, plan.id, plan.shuffle)
            else VoiceResult(listOf(tree.getItem(plan.id)), 0, plan.shuffle)
        }
        is VoicePlan.Favourites -> queue(tree.getChildren(FAVOURITES), null, plan.shuffle)
        is VoicePlan.Artist -> queue(backend.artistTracks(plan.id, MAX_TRACKS), null, true)
        is VoicePlan.Genre -> queue(backend.genreTracks(plan.id, MAX_TRACKS, plan.decade), null, true)
        is VoicePlan.Decade -> queue(backend.decadeTracks(plan.decade, MAX_TRACKS), null, true)
    }

    /** The playable [tracks], from [startId] if present (even when shuffling). */
    private fun queue(tracks: List<MediaItem>, startId: String?, shuffle: Boolean): VoiceResult? {
        val playable = tracks.filter { it.mediaMetadata.isPlayable == true }
        if (playable.isEmpty()) return null
        val index = playable.indexOfFirst { it.mediaId == startId }
        val start = if (index >= 0) index else if (shuffle) C.INDEX_UNSET else 0
        return VoiceResult(playable, start, shuffle)
    }
}

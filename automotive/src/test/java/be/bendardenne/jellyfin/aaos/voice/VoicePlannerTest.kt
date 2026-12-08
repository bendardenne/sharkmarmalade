package be.bendardenne.jellyfin.aaos.voice

import android.provider.MediaStore
import androidx.media3.common.MediaItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class VoicePlannerTest {

    // Searches like a server: literal, case-insensitive substring.
    private class FakeBackend(
        private val library: List<VoiceCandidate>,
        private val failing: Set<VoiceFocus> = emptySet(),
        private val searchDelayMs: Long = 0,
    ) : VoiceSearchBackend {
        val searches = mutableListOf<Pair<String, VoiceFocus>>()
        private val inFlight = AtomicInteger()
        val maxInFlight = AtomicInteger()

        override suspend fun search(term: String, kind: VoiceFocus): List<VoiceCandidate> {
            synchronized(searches) { searches += term to kind }
            val now = inFlight.incrementAndGet()
            maxInFlight.accumulateAndGet(now, ::maxOf)
            try {
                if (searchDelayMs > 0) delay(searchDelayMs)
                if (kind in failing) throw IOException("unreachable")
                return library.filter { it.kind == kind && it.name.lowercase().contains(term.lowercase()) }
            } finally {
                inFlight.decrementAndGet()
            }
        }

        override suspend fun albumTracks(albumId: String) = emptyList<MediaItem>()
        override suspend fun playlistTracks(playlistId: String) = emptyList<MediaItem>()
        override suspend fun artistTracks(artistId: String, limit: Int) = emptyList<MediaItem>()
        override suspend fun genreTracks(genreId: String, limit: Int, decade: Int?) = emptyList<MediaItem>()
        override suspend fun decadeTracks(decade: Int, limit: Int) = emptyList<MediaItem>()
        override suspend fun randomTracks(limit: Int) = emptyList<MediaItem>()
    }

    private fun plan(query: String, library: List<VoiceCandidate>): VoicePlan? = runBlocking {
        VoicePlanner(FakeBackend(library)).findPlan(VoiceQueryParser.readings(query))
    }

    private fun playlist(id: String, name: String) = VoiceCandidate(id, VoiceFocus.PLAYLIST, name)
    private fun album(id: String, name: String, artist: String = "Someone") =
        VoiceCandidate(id, VoiceFocus.ALBUM, name, listOf(artist))
    private fun track(id: String, name: String, albumId: String, artist: String = "Someone") =
        VoiceCandidate(id, VoiceFocus.TRACK, name, listOf(artist), albumId)
    private fun genre(name: String) = VoiceCandidate(name, VoiceFocus.GENRE, name)

    @Test
    fun byArtist_picksTheArtistsItem() {
        val library = listOf(
            track("t1", "Nevermore", "a1", artist = "Other Band"),
            track("t2", "Nevermore", "a2", artist = "Chrome Hearts"),
        )
        assertEquals(
            VoicePlan.Track("t2", "a2", false),
            plan("nevermore by chrome hearts", library),
        )
    }

    @Test
    fun punctuationMismatch_retriesWithLongestWord() {
        val library = listOf(playlist("p", "Hip-Hop Vibes"))
        assertEquals(VoicePlan.Playlist("p", true), plan("hip hop vibes on shuffle", library))
    }

    @Test
    fun noNameMatch_trustsTheServersResults() {
        val library = listOf(track("t", "Xyzzy", "al"))
        assertEquals(VoicePlan.Track("t", "al", false), plan("xyz", library))
    }

    @Test
    fun nothingFound_isNull() {
        assertNull(plan("nothing like this", listOf(album("al", "Echo"))))
    }

    @Test
    fun genreFocus_searchesGenres() {
        val r = VoiceQueryParser.readings("jazz", focusExtra = MediaStore.Audio.Genres.ENTRY_CONTENT_TYPE, genreExtra = "jazz")
        val plan = runBlocking { VoicePlanner(FakeBackend(listOf(genre("Jazz")))).findPlan(r) }
        assertEquals(VoicePlan.Genre("Jazz"), plan)
    }

    @Test
    fun decade_genreWithinTheDecade() {
        val library = listOf(genre("Rock"), genre("Jazz"))
        assertEquals(VoicePlan.Genre("Rock", 1990), plan("90s rock", library))
        assertEquals(VoicePlan.Genre("Rock", 1990), plan("rock from the 90s", library))
    }

    @Test
    fun decade_genreSpelledDifferently() {
        assertEquals(VoicePlan.Genre("Hip-Hop", 1990), plan("90s hip hop", listOf(genre("Hip-Hop"))))
    }

    @Test
    fun decade_wholeDecade() {
        assertEquals(VoicePlan.Decade(1980), plan("music from the 80s", emptyList()))
        assertEquals(VoicePlan.Decade(1980), plan("some 80s music", emptyList()))
    }

    @Test
    fun decade_exactNameBeatsTheDecade() {
        val library = listOf(genre("Rock"), playlist("p", "90s Rock"))
        assertEquals(VoicePlan.Playlist("p", false), plan("90s rock", library))
    }

    @Test
    fun decade_unknownGenreIsNotTheWholeDecade() {
        assertNull(plan("90s polka", listOf(genre("Rock"))))
    }

    @Test
    fun genresAreOnlySearchedWhenAskedFor() {
        val backend = FakeBackend(listOf(genre("Jazz")))
        val result = runBlocking { VoicePlanner(backend).findPlan(VoiceQueryParser.readings("jazz")) }
        assertNull(result)
        assertTrue(backend.searches.none { it.second == VoiceFocus.GENRE })
    }

    @Test
    fun aFailedSearchDoesNotFailTheRequest() {
        val backend = FakeBackend(listOf(album("al", "Echo")), failing = setOf(VoiceFocus.PLAYLIST))
        val planner = VoicePlanner(backend)
        val result = runBlocking { planner.findPlan(VoiceQueryParser.readings("echo")) }
        assertEquals(VoicePlan.Album("al", null, false), result)
        assertTrue(planner.searchFailure is IOException)
    }

    @Test
    fun allSearchesFailing_isNullWithTheFailure() {
        val backend = FakeBackend(emptyList(), failing = VoiceFocus.entries.toSet())
        val planner = VoicePlanner(backend)
        assertNull(runBlocking { planner.findPlan(VoiceQueryParser.readings("echo")) })
        assertTrue(planner.searchFailure is IOException)
    }

    @Test
    fun sharedSearchesRunOnce() {
        val backend = FakeBackend(emptyList())
        runBlocking { VoicePlanner(backend).findPlan(VoiceQueryParser.readings("nevermore by chrome hearts")) }
        assertEquals(backend.searches.size, backend.searches.toSet().size)
    }

    @Test
    fun searchesAreBounded() {
        val backend = FakeBackend(emptyList(), searchDelayMs = 20)
        val planner = VoicePlanner(backend)
        runBlocking { planner.findPlan(VoiceQueryParser.readings("stand by me by the band on shuffle")) }
        assertTrue(backend.searches.size > VoicePlanner.MAX_PARALLEL_SEARCHES)
        assertTrue(backend.maxInFlight.get() <= VoicePlanner.MAX_PARALLEL_SEARCHES)
        assertNull(planner.searchFailure)
    }
}

package be.bendardenne.jellyfin.aaos.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Searches the library for every reading of a voice request and picks a plan. One per request. */
class VoicePlanner(private val backend: VoiceSearchBackend) {

    companion object {
        const val MAX_PARALLEL_SEARCHES = 6
    }

    private val permits = Semaphore(MAX_PARALLEL_SEARCHES)

    /** The first search that failed, if any. */
    @Volatile
    var searchFailure: Exception? = null
        private set

    suspend fun findPlan(readings: List<VoiceRequest>): VoicePlan? = coroutineScope {
        val searches = mutableMapOf<Pair<String, VoiceFocus>, Deferred<List<VoiceCandidate>>>()
        fun cached(term: String, focus: VoiceFocus) = synchronized(searches) {
            searches.getOrPut(term to focus) { async { search(term, focus) } }
        }

        val (decadeReadings, named) = readings.partition { it.decade != null }

        val genres = decadeReadings.filter { !it.isDecadeOnly }.map { r -> async { bestGenre(r, ::cached) } }

        // An exact genre name wins ("play jazz").
        val exactGenre = readings.first()
            .takeIf { it.focus == VoiceFocus.ANY && it.artist == null && it.decade == null }
            ?.let { r ->
                async {
                    VoiceRanker.rank(r, cached(r.name, VoiceFocus.GENRE).await(), true)
                        ?.takeIf { it.score == VoiceRanker.EXACT }
                }
            }

        val rankedSearches = named.map { r -> async { VoiceRanker.rank(r, cached(r.name, r.focus).await(), true) } }
        exactGenre?.await()?.let { return@coroutineScope it.plan }
        val ranked = rankedSearches.awaitAll()
        val first = VoiceRanker.best(ranked)

        // Retry with the longest word ("hip hop" misses "Hip-Hop") where that could still win.
        val retried = named
            .filter { first == null || first.score < VoiceRanker.EXACT || VoiceRanker.coverage(it) > first.coverage }
            .mapNotNull { r ->
                val word = longestWord(r.name) ?: return@mapNotNull null
                async { VoiceRanker.rank(r, cached(word, r.focus).await(), true) }
            }.awaitAll()

        // A genre within the decade, else the whole decade.
        val decadePlan = VoiceRanker.best(genres.awaitAll())?.plan
            ?: decadeReadings.firstOrNull { it.isDecadeOnly }?.let { VoicePlan.Decade(it.decade!!) }

        VoiceRanker.preferExact(VoiceRanker.best(listOf(first) + retried), decadePlan)
            // No name match: trust the server's results.
            ?: named.firstNotNullOfOrNull { r ->
                VoiceRanker.rank(r, cached(r.name, r.focus).await(), requireMatch = false)?.plan
            }
    }

    /** The best genre match for [r], also trying its longest word. */
    private suspend fun bestGenre(
        r: VoiceRequest,
        cached: (String, VoiceFocus) -> Deferred<List<VoiceCandidate>>,
    ): RankedPlan? {
        val ranked = VoiceRanker.rank(r, cached(r.name, VoiceFocus.GENRE).await(), true)
        val word = longestWord(r.name)
        if (ranked?.score == VoiceRanker.EXACT || word == null) return ranked
        return VoiceRanker.best(listOf(ranked, VoiceRanker.rank(r, cached(word, VoiceFocus.GENRE).await(), true)))
    }

    private fun longestWord(name: String): String? {
        val normalized = VoiceRanker.normalize(name)
        val word = normalized.split(" ").filter { it.length > 2 }.maxByOrNull { it.length }
        return word?.takeIf { it != normalized }
    }

    private suspend fun search(term: String, focus: VoiceFocus): List<VoiceCandidate> =
        coroutineScope {
            val kinds = when (focus) {
                // Genres are searched separately.
                VoiceFocus.ANY -> listOf(VoiceFocus.PLAYLIST, VoiceFocus.ARTIST, VoiceFocus.ALBUM, VoiceFocus.TRACK)
                VoiceFocus.FAVOURITES -> emptyList()
                else -> listOf(focus)
            }
            kinds.map { kind -> async { tolerantSearch(term, kind) } }.awaitAll().flatten()
        }

    private suspend fun tolerantSearch(term: String, kind: VoiceFocus): List<VoiceCandidate> =
        try {
            permits.withPermit { backend.search(term, kind) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (searchFailure == null) searchFailure = e
            emptyList()
        }
}

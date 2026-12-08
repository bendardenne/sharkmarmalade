package be.bendardenne.jellyfin.aaos.voice

import java.text.Normalizer

/** A library item found for a voice request. */
data class VoiceCandidate(
    val id: String,
    val kind: VoiceFocus,
    val name: String,
    val artists: List<String> = emptyList(),
    val albumId: String? = null,
)

/** What to play for a voice request. */
sealed interface VoicePlan {
    val shuffle: Boolean

    data class Playlist(val id: String, override val shuffle: Boolean) : VoicePlan
    data class Album(val id: String, val startTrackId: String?, override val shuffle: Boolean) : VoicePlan
    data class Artist(val id: String) : VoicePlan { override val shuffle = true }
    data class Track(val id: String, val albumId: String?, override val shuffle: Boolean) : VoicePlan
    data class Genre(val id: String, val decade: Int? = null) : VoicePlan { override val shuffle = true }
    data class Decade(val decade: Int) : VoicePlan { override val shuffle = true }
    data class Favourites(override val shuffle: Boolean) : VoicePlan
}

/** [score]: [VoiceRanker.matchScore]; [coverage]: [VoiceRanker.coverage]. */
data class RankedPlan(val plan: VoicePlan, val score: Int, val coverage: Int)

/** Picks what to play among search results: best name match, then [PRIORITY]. */
object VoiceRanker {

    const val EXACT = 3

    private val MARKS = Regex("""\p{M}+""")
    private val NON_ALPHANUMERIC = Regex("""[^\p{L}\p{N}]+""")

    private val PRIORITY = listOf(
        VoiceFocus.PLAYLIST, VoiceFocus.ARTIST, VoiceFocus.ALBUM, VoiceFocus.TRACK, VoiceFocus.GENRE
    )

    fun rank(
        request: VoiceRequest,
        candidates: List<VoiceCandidate>,
        requireMatch: Boolean,
    ): RankedPlan? {
        var pool = candidates
        if (request.focus != VoiceFocus.ANY) pool = pool.filter { it.kind == request.focus }
        request.artist?.let { artist ->
            pool = pool.filter { c -> c.artists.any { matchScore(artist, it) > 0 } }
        }
        if (pool.isEmpty()) return null

        val scored = pool.map { it to matchScore(request.name, it.name) }
        val best = scored.maxOf { it.second }
        if (requireMatch && best == 0) return null
        val top = scored.filter { it.second == best }.map { it.first }
        val coverage = coverage(request)

        // An album and its same-named track: the album, from that track.
        val albums = top.filter { it.kind == VoiceFocus.ALBUM }
        val titleTrack = top.firstOrNull { t ->
            t.kind == VoiceFocus.TRACK && albums.any { it.id == t.albumId }
        }
        if (titleTrack != null) {
            val plan = VoicePlan.Album(titleTrack.albumId!!, titleTrack.id, request.shuffle)
            return RankedPlan(plan, best, coverage)
        }

        val chosen = top.minBy { PRIORITY.indexOf(it.kind) }
        val plan = when (chosen.kind) {
            VoiceFocus.PLAYLIST -> VoicePlan.Playlist(chosen.id, request.shuffle)
            VoiceFocus.ARTIST -> VoicePlan.Artist(chosen.id)
            VoiceFocus.ALBUM -> VoicePlan.Album(chosen.id, null, request.shuffle)
            VoiceFocus.TRACK -> VoicePlan.Track(chosen.id, chosen.albumId, request.shuffle)
            VoiceFocus.GENRE -> VoicePlan.Genre(chosen.id, request.decade)
            VoiceFocus.ANY, VoiceFocus.FAVOURITES -> return null
        }
        return RankedPlan(plan, best, coverage)
    }

    /** An exact name match, else the decade plan, else a partial name match. */
    fun preferExact(named: RankedPlan?, decade: VoicePlan?): VoicePlan? =
        named?.takeIf { it.score == EXACT }?.plan ?: decade ?: named?.plan

    /** How much of what was said a reading accounts for. */
    fun coverage(request: VoiceRequest): Int =
        normalize(request.name).length + (request.artist?.let { normalize(it).length } ?: 0)

    /** Best by score, then coverage; earlier readings win ties. */
    fun best(ranked: List<RankedPlan?>): RankedPlan? =
        ranked.filterNotNull().reduceOrNull { best, r ->
            if (r.score > best.score || (r.score == best.score && r.coverage > best.coverage)) r else best
        }

    /** On whole words: EXACT (ignoring spaces), 2 = starts with, 1 = contains, 0 = neither. */
    fun matchScore(query: String, name: String): Int {
        val q = normalize(query)
        val n = normalize(name)
        if (q.isEmpty() || n.isEmpty()) return 0
        return when {
            q == n || q.replace(" ", "") == n.replace(" ", "") -> EXACT
            n.startsWith("$q ") -> 2
            " $n ".contains(" $q ") -> 1
            else -> 0
        }
    }

    /** Lowercase, no accents or punctuation, "&" as "and", no leading "the". */
    fun normalize(s: String): String {
        val decomposed = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(MARKS, "")
        return decomposed
            .replace("&", " and ")
            .replace(NON_ALPHANUMERIC, " ")
            .trim()
            .removePrefix("the ")
            .trim()
    }
}

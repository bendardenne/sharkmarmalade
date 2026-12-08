package be.bendardenne.jellyfin.aaos.voice

import android.provider.MediaStore

/** What kind of library item a voice request asks for; ANY when it doesn't say. */
enum class VoiceFocus { ANY, PLAYLIST, ARTIST, ALBUM, TRACK, GENRE, FAVOURITES }

/** One reading of a voice request; a blank [name] means no particular item. */
data class VoiceRequest(
    val name: String,
    val focus: VoiceFocus = VoiceFocus.ANY,
    val artist: String? = null,
    val shuffle: Boolean = false,
    /** First year of the decade the request is limited to. */
    val decade: Int? = null,
) {
    val isDecadeOnly: Boolean get() = decade != null && name.isBlank()
}

/** Turns a spoken query and the MediaStore extras into [VoiceRequest]s. */
object VoiceQueryParser {

    // No bare trailing "shuffle": that's often a title ("Harlem Shuffle").
    private val SHUFFLE_PATTERNS = listOf(
        Regex("""\s+(?:on|in|with)\s+shuffle(?:\s+mode)?$"""),
        Regex("""\s+shuffled$"""),
        Regex("""^shuffle\s+(?:play\s+)?"""),
    )

    // Most specific first.
    private val FOCUS_PATTERNS: List<Pair<Regex, VoiceFocus>> = listOf(
        Regex("""^(?:(?:the|my)\s+)?playlist\s+(?:called\s+|named\s+)?(.+)$""") to VoiceFocus.PLAYLIST,
        Regex("""^(?:(?:the|my)\s+)?(.+?)\s+playlist$""") to VoiceFocus.PLAYLIST,
        Regex("""^(?:the\s+)?album\s+(?:called\s+|named\s+)?(.+)$""") to VoiceFocus.ALBUM,
        Regex("""^(?:the\s+)?(.+?)\s+album$""") to VoiceFocus.ALBUM,
        Regex("""^(?:the\s+)?(?:song|track)\s+(?:called\s+|named\s+)?(.+)$""") to VoiceFocus.TRACK,
        Regex("""^(?:the\s+)?(.+?)\s+(?:song|track)$""") to VoiceFocus.TRACK,
        Regex("""^(?:the\s+)?(?:artist|band)\s+(.+)$""") to VoiceFocus.ARTIST,
        Regex("""^(?:(?:some|all)\s+)?(?:music|songs|tracks)\s+(?:by|from)\s+(.+)$""") to VoiceFocus.ARTIST,
        Regex("""^(?:something|anything)\s+(?:by|from)\s+(.+)$""") to VoiceFocus.ARTIST,
        Regex("""^(?:some\s+)?(.+?)\s+(?:songs|tracks)$""") to VoiceFocus.ARTIST,
        Regex("""^(?:some\s+)?(.+?)\s+music$""") to VoiceFocus.ANY,
        Regex("""^some\s+(.+)$""") to VoiceFocus.ANY,
    )

    private val FAVOURITES = Regex(
        """^(?:my\s+)?(?:favou?rites?|liked|loved)(?:\s+(?:songs|tracks|music))?$"""
    )

    private val GENERIC = setOf(
        "music", "some music", "my music", "songs", "some songs", "my songs", "tracks", "some tracks",
        "my tracks", "something",
        "anything", "my library",
    )

    private val BY = Regex("""\s+by\s+""")

    private val DECADE_WORDS: Map<String, Int> = buildMap {
        val tens = listOf(
            "thirties" to 1930, "forties" to 1940, "fifties" to 1950, "sixties" to 1960,
            "seventies" to 1970, "eighties" to 1980, "nineties" to 1990,
        )
        for ((word, decade) in tens) {
            put(word, decade)
            put("nineteen $word", decade)
        }
        put("noughties", 2000)
        put("naughties", 2000)
        put("aughts", 2000)
        put("two thousands", 2000)
        put("twenty tens", 2010)
        put("twenty twenties", 2020)
    }

    // "1990s", "'90s", "90's"; the "s" is required ("1999" is a song).
    private val DECADE_DIGITS = Regex("""(?:(19|20)(\d)0|['’]?(\d)0)['’]?s""")

    private val DECADE = DECADE_DIGITS.pattern + "|" +
            DECADE_WORDS.keys.sortedByDescending { it.length }.joinToString("|") { it.replace(" ", "\\s+") }

    // "90s rock", "the 80s"
    private val DECADE_PREFIX = Regex("""^(?:(?:some|the)\s+)?(?<decade>$DECADE)(?:\s+(?<rest>.+))?$""")

    // "rock from the 90s", "music of the 80s"
    private val DECADE_SUFFIX = Regex("""^(?:(?<rest>.+?)\s+)?(?:from|of|in)\s+(?:the\s+)?(?<decade>$DECADE)$""")

    private val DECADE_FILLER_AROUND = listOf(
        Regex("""^(?:some|any)\s+"""),
        Regex("""\s+(?:music|songs|tracks|hits)$"""),
    )

    private val DECADE_FILLER = setOf(
        "", "music", "songs", "tracks", "hits", "something", "anything", "stuff",
    )

    /** The first year of a decade token ("90s": 1990), or null. */
    fun decadeOf(token: String): Int? {
        val t = token.trim().lowercase().replace(Regex("""\s+"""), " ")
        DECADE_WORDS[t]?.let { return it }
        val m = DECADE_DIGITS.matchEntire(t) ?: return null
        val (century, tens, shortTens) = m.destructured
        if (century.isNotEmpty()) return century.toInt() * 100 + tens.toInt() * 10
        // Two digits: 00s-20s are this century.
        val d = shortTens.toInt()
        return if (d <= 2) 2000 + d * 10 else 1900 + d * 10
    }

    /** The decade and the rest of [text] (a genre, or blank), or null without a decade. */
    fun splitDecade(text: String): Pair<Int, String>? {
        val m = DECADE_PREFIX.matchEntire(text) ?: DECADE_SUFFIX.matchEntire(text) ?: return null
        val decade = decadeOf(m.groups["decade"]!!.value) ?: return null
        var genre = m.groups["rest"]?.value?.trim().orEmpty()
        for (filler in DECADE_FILLER_AROUND) genre = filler.replace(genre, "").trim()
        if (genre in DECADE_FILLER) genre = ""
        return decade to genre
    }

    private fun decadeReading(text: String, focus: VoiceFocus, shuffle: Boolean): VoiceRequest? {
        if (focus != VoiceFocus.ANY && focus != VoiceFocus.GENRE) return null
        val (decade, genre) = splitDecade(text) ?: return null
        val genreFocus = if (genre.isEmpty()) VoiceFocus.ANY else VoiceFocus.GENRE
        return VoiceRequest(genre, genreFocus, shuffle = shuffle, decade = decade)
    }

    /** Every plausible reading of the request, most likely first; never empty. */
    fun readings(
        query: String?,
        focusExtra: String? = null,
        artistExtra: String? = null,
        albumExtra: String? = null,
        titleExtra: String? = null,
        playlistExtra: String? = null,
        genreExtra: String? = null,
        appLabel: String? = null,
    ): List<VoiceRequest> {
        var text = (query ?: "").trim().lowercase().replace(Regex("""\s+"""), " ")
        text = if (text == "play") "" else text.removePrefix("play ").trim()
        text = stripAppLabel(text, appLabel)

        // "on <app>" and "on shuffle" can come in either order.
        var stripped = text
        var shuffle = false
        do {
            val before = stripped
            for (pattern in SHUFFLE_PATTERNS) {
                if (pattern.containsMatchIn(stripped)) {
                    stripped = pattern.replace(stripped, "").trim()
                    shuffle = true
                }
            }
            stripped = stripAppLabel(stripped, appLabel)
        } while (stripped != before)

        if (stripped == "shuffle") {
            stripped = ""
            shuffle = true
        }
        if (stripped in GENERIC) stripped = ""

        val focus = parseFocus(focusExtra)
        val result = mutableListOf<VoiceRequest>()

        val decade = decadeReading(stripped, focus, shuffle)

        // A genre extra with a decade in the text ("90s rock") is the genre within the decade.
        structuredRequest(focus, artistExtra, albumExtra, titleExtra, playlistExtra, genreExtra)?.let {
            val d = if (it.focus == VoiceFocus.GENRE) decade?.decade else null
            result += it.copy(shuffle = shuffle, decade = d)
        }

        if (FAVOURITES.matches(stripped)) {
            result += VoiceRequest(stripped, VoiceFocus.FAVOURITES, shuffle = shuffle)
        }

        if (stripped.isEmpty() && result.isEmpty()) return listOf(VoiceRequest("", focus, shuffle = shuffle))

        if (decade != null) result += decade
        result += textReadings(stripped, focus, shuffle)
        // "shuffle" may be part of the title after all.
        if (shuffle && text != stripped) result += textReadings(text, focus, false)

        val distinct = result.filter { it.name.isNotBlank() || it.isDecadeOnly }.distinct()
        return distinct.ifEmpty { listOf(VoiceRequest("", focus, shuffle = shuffle)) }
    }

    private fun textReadings(text: String, focus: VoiceFocus, shuffle: Boolean): List<VoiceRequest> {
        val result = mutableListOf<VoiceRequest>()
        for ((pattern, patternFocus) in FOCUS_PATTERNS) {
            if (focus != VoiceFocus.ANY && patternFocus != VoiceFocus.ANY && focus != patternFocus) continue
            val match = pattern.matchEntire(text) ?: continue
            val name = match.groupValues[1].trim()
            if (name.isEmpty()) continue
            val requestFocus = if (patternFocus == VoiceFocus.ANY) focus else patternFocus
            val request = VoiceRequest(name, requestFocus, shuffle = shuffle)
            result += splitByArtist(request)
            result += request
            break
        }
        // Keywords can be part of the name ("swan song").
        val literal = VoiceRequest(text, focus, shuffle = shuffle)
        result += splitByArtist(literal)
        result += literal
        if (focus != VoiceFocus.ANY) result += literal.copy(focus = VoiceFocus.ANY)
        return result
    }

    /** "X by Y" readings, split at the first and the last " by ". */
    private fun splitByArtist(request: VoiceRequest): List<VoiceRequest> {
        if (request.focus != VoiceFocus.ANY && request.focus != VoiceFocus.ALBUM &&
            request.focus != VoiceFocus.TRACK
        ) return emptyList()
        if (request.artist != null) return emptyList()
        val matches = BY.findAll(request.name).toList()
        if (matches.isEmpty()) return emptyList()
        return listOf(matches.first(), matches.last()).distinct().mapNotNull { m ->
            val name = request.name.substring(0, m.range.first).trim()
            val artist = request.name.substring(m.range.last + 1).trim()
            if (name.isEmpty() || artist.isEmpty()) null
            else request.copy(name = name, artist = artist)
        }
    }

    // Spaces in the label are optional: speech recognition may space it differently.
    private fun stripAppLabel(text: String, label: String?): String {
        val chars = label?.lowercase()?.filter { !it.isWhitespace() }
        if (chars.isNullOrEmpty()) return text
        val pattern = chars.map { Regex.escape(it.toString()) }.joinToString("""\s*""")
        return Regex("""\s+(?:on|in|using|with|from)\s+$pattern$""").replace(text, "").trim()
    }

    private fun structuredRequest(
        focus: VoiceFocus,
        artist: String?,
        album: String?,
        title: String?,
        playlist: String?,
        genre: String?,
    ): VoiceRequest? {
        fun String?.v() = this?.trim()?.takeIf { it.isNotEmpty() }
        return when (focus) {
            VoiceFocus.PLAYLIST -> playlist.v()?.let { VoiceRequest(it, focus) }
            VoiceFocus.ALBUM -> album.v()?.let { VoiceRequest(it, focus, artist.v()) }
            VoiceFocus.TRACK -> title.v()?.let { VoiceRequest(it, focus, artist.v()) }
            VoiceFocus.ARTIST -> artist.v()?.let { VoiceRequest(it, focus) }
            VoiceFocus.GENRE -> genre.v()?.let { VoiceRequest(it, focus) }
            // No focus: the most specific extra given.
            VoiceFocus.ANY -> listOf(
                VoiceFocus.PLAYLIST, VoiceFocus.TRACK, VoiceFocus.ALBUM, VoiceFocus.ARTIST, VoiceFocus.GENRE
            ).firstNotNullOfOrNull { structuredRequest(it, artist, album, title, playlist, genre) }
            VoiceFocus.FAVOURITES -> null
        }
    }

    @Suppress("DEPRECATION") // Playlists
    private fun parseFocus(focus: String?): VoiceFocus = when (focus) {
        MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE -> VoiceFocus.ARTIST
        MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE -> VoiceFocus.ALBUM
        MediaStore.Audio.Media.ENTRY_CONTENT_TYPE -> VoiceFocus.TRACK
        MediaStore.Audio.Playlists.ENTRY_CONTENT_TYPE -> VoiceFocus.PLAYLIST
        MediaStore.Audio.Genres.ENTRY_CONTENT_TYPE -> VoiceFocus.GENRE
        else -> VoiceFocus.ANY
    }
}

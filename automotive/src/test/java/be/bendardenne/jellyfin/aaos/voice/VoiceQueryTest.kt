package be.bendardenne.jellyfin.aaos.voice

import android.provider.MediaStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun VoiceQueryParser.parse(
    query: String?,
    focusExtra: String? = null,
    artistExtra: String? = null,
    albumExtra: String? = null,
    titleExtra: String? = null,
    playlistExtra: String? = null,
    genreExtra: String? = null,
    appLabel: String? = null,
) = readings(query, focusExtra, artistExtra, albumExtra, titleExtra, playlistExtra, genreExtra, appLabel).first()

private fun choose(request: VoiceRequest, candidates: List<VoiceCandidate>, requireMatch: Boolean = false) =
    VoiceRanker.rank(request, candidates, requireMatch)?.plan

class VoiceQueryTest {

    private fun parse(query: String?, appLabel: String? = null) =
        VoiceQueryParser.parse(query, appLabel = appLabel)

    @Test
    fun shuffle_phrasings() {
        for (q in listOf("hip-hop vibes on shuffle", "shuffle hip-hop vibes", "hip-hop vibes shuffled")) {
            assertEquals(q, VoiceRequest("hip-hop vibes", shuffle = true), parse(q))
        }
    }

    @Test
    fun album_phrasings() {
        for (q in listOf("the album nevermore", "nevermore album")) {
            assertEquals(q, VoiceRequest("nevermore", VoiceFocus.ALBUM), parse(q))
        }
    }

    @Test
    fun noShuffleByDefault() {
        assertFalse(parse("hip-hop vibes").shuffle)
    }

    @Test
    fun playlist_theXPlaylist() {
        val r = parse("the hip-hop vibes playlist")
        assertEquals("hip-hop vibes", r.name)
        assertEquals(VoiceFocus.PLAYLIST, r.focus)
        assertFalse(r.shuffle)
    }

    @Test
    fun playlist_playlistX() {
        val r = parse("playlist hip-hop vibes")
        assertEquals("hip-hop vibes", r.name)
        assertEquals(VoiceFocus.PLAYLIST, r.focus)
    }

    @Test
    fun playlist_myPlaylistOnShuffle() {
        val r = parse("my road trip playlist on shuffle")
        assertEquals("road trip", r.name)
        assertEquals(VoiceFocus.PLAYLIST, r.focus)
        assertTrue(r.shuffle)
    }

    @Test
    fun artist_plainNameIsAny() {
        val r = parse("chrome hearts")
        assertEquals("chrome hearts", r.name)
        assertEquals(VoiceFocus.ANY, r.focus)
        assertNull(r.artist)
    }

    @Test
    fun track_theSongX() {
        val r = parse("the song nevermore")
        assertEquals("nevermore", r.name)
        assertEquals(VoiceFocus.TRACK, r.focus)
    }

    @Test
    fun nameByArtist() {
        val r = parse("nevermore by chrome hearts")
        assertEquals("nevermore", r.name)
        assertEquals("chrome hearts", r.artist)
        assertEquals(VoiceFocus.ANY, r.focus)
    }

    @Test
    fun albumByArtist_keepsFocus() {
        val r = parse("the album nevermore by chrome hearts")
        assertEquals("nevermore", r.name)
        assertEquals("chrome hearts", r.artist)
        assertEquals(VoiceFocus.ALBUM, r.focus)
    }

    @Test
    fun leadingPlayAndCaps() {
        assertEquals("nevermore", parse("Play Nevermore").name)
    }

    @Test
    fun appLabel_isStripped() {
        assertEquals("nevermore", parse("nevermore on shark marmalade", "Shark Marmalade").name)
    }

    @Test
    fun appLabel_thenShuffle() {
        val r = parse("hip-hop vibes on shuffle on shark marmalade", "Shark Marmalade")
        assertEquals("hip-hop vibes", r.name)
        assertTrue(r.shuffle)
    }

    @Test
    fun blankAndNullQueries() {
        assertEquals("", parse(null).name)
        assertEquals("", parse("").name)
        assertEquals("", parse("   ").name)
    }

    @Test
    fun extras_albumWinsOverQueryText() {
        val r = VoiceQueryParser.parse(
            "nevermore by chrome hearts",
            focusExtra = MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE,
            albumExtra = "Nevermore",
            artistExtra = "Chrome Hearts",
        )
        assertEquals("Nevermore", r.name)
        assertEquals(VoiceFocus.ALBUM, r.focus)
        assertEquals("Chrome Hearts", r.artist)
    }

    @Test
    @Suppress("DEPRECATION") // Playlists
    fun extras_playlist() {
        val r = VoiceQueryParser.parse(
            "whatever",
            focusExtra = MediaStore.Audio.Playlists.ENTRY_CONTENT_TYPE,
            playlistExtra = "Road Trip",
        )
        assertEquals("Road Trip", r.name)
        assertEquals(VoiceFocus.PLAYLIST, r.focus)
    }

    @Test
    fun extras_artist() {
        val r = VoiceQueryParser.parse(
            "whatever",
            focusExtra = MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE,
            artistExtra = "Chrome Hearts",
        )
        assertEquals("Chrome Hearts", r.name)
        assertEquals(VoiceFocus.ARTIST, r.focus)
        assertNull(r.artist)
    }

    @Test
    fun extras_noFocusButTitleIsTrack() {
        val r = VoiceQueryParser.parse("whatever", titleExtra = "Nevermore", artistExtra = "Chrome Hearts")
        assertEquals("Nevermore", r.name)
        assertEquals(VoiceFocus.TRACK, r.focus)
        assertEquals("Chrome Hearts", r.artist)
    }

    @Test
    fun extras_keepShuffleFromQueryText() {
        val r = VoiceQueryParser.parse(
            "nevermore on shuffle",
            focusExtra = MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE,
            albumExtra = "Nevermore",
        )
        assertEquals("Nevermore", r.name)
        assertEquals(VoiceFocus.ALBUM, r.focus)
        assertTrue(r.shuffle)
    }

    @Test
    fun extras_focusWithoutMatchingValueFallsBackToQueryParsing() {
        val r = VoiceQueryParser.parse(
            "the album nevermore",
            focusExtra = MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE,
        )
        assertEquals("nevermore", r.name)
        assertEquals(VoiceFocus.ALBUM, r.focus)
    }

    @Test
    fun extras_focusRestrictsQueryPatterns() {
        val r = VoiceQueryParser.parse(
            "road trip playlist",
            focusExtra = MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE,
        )
        assertEquals(VoiceFocus.ALBUM, r.focus)
        assertEquals("road trip playlist", r.name)
    }

    @Test
    fun normalize_punctuationAndCase() {
        assertEquals(VoiceRanker.normalize("hip hop vibes"), VoiceRanker.normalize("Hip-Hop Vibes"))
    }

    @Test
    fun normalize_leadingThe() {
        assertEquals(VoiceRanker.normalize("beatles"), VoiceRanker.normalize("The Beatles"))
    }

    @Test
    fun normalize_accents() {
        assertEquals(VoiceRanker.normalize("beyonce"), VoiceRanker.normalize("Beyoncé"))
    }

    @Test
    fun normalize_ampersand() {
        assertEquals(VoiceRanker.normalize("rock and roll"), VoiceRanker.normalize("Rock & Roll"))
    }

    @Test
    fun matchScore_levels() {
        assertEquals(3, VoiceRanker.matchScore("nevermore", "Nevermore"))
        assertEquals(2, VoiceRanker.matchScore("nevermore", "Nevermore (Deluxe)"))
        assertEquals(1, VoiceRanker.matchScore("nevermore", "Return to Nevermore"))
        assertEquals(0, VoiceRanker.matchScore("never", "Nevermore"))
        assertEquals(0, VoiceRanker.matchScore("me", "Shawn Mendes"))
        assertEquals(3, VoiceRanker.matchScore("acdc", "AC/DC"))
        assertEquals(0, VoiceRanker.matchScore("xyz", "Nevermore"))
    }

    @Test
    fun matchScore_emptyIsZero() {
        assertEquals(0, VoiceRanker.matchScore("", "Nevermore"))
        assertEquals(0, VoiceRanker.matchScore("nevermore", ""))
    }

    private fun req(
        name: String,
        focus: VoiceFocus = VoiceFocus.ANY,
        artist: String? = null,
        shuffle: Boolean = false,
    ) = VoiceRequest(name, focus, artist, shuffle)

    @Test
    fun ranker_albumAndTitleTrack_playsAlbumFromTrack() {
        val candidates = listOf(
            VoiceCandidate("t1", VoiceFocus.TRACK, "Nevermore", albumId = "a1"),
            VoiceCandidate("a1", VoiceFocus.ALBUM, "Nevermore"),
        )
        assertEquals(VoicePlan.Album("a1", "t1", false), choose(req("nevermore"), candidates))
    }

    @Test
    fun ranker_trackOnOtherAlbum_picksAlbumByPriority() {
        val candidates = listOf(
            VoiceCandidate("t1", VoiceFocus.TRACK, "Nevermore", albumId = "a2"),
            VoiceCandidate("a1", VoiceFocus.ALBUM, "Nevermore"),
        )
        assertEquals(VoicePlan.Album("a1", null, false), choose(req("nevermore"), candidates))
    }

    @Test
    fun ranker_exactBeatsPrefix() {
        val candidates = listOf(
            VoiceCandidate("t1", VoiceFocus.TRACK, "Hip Hop Vibes Intro"),
            VoiceCandidate("p1", VoiceFocus.PLAYLIST, "Hip-Hop Vibes"),
        )
        assertEquals(VoicePlan.Playlist("p1", false), choose(req("hip hop vibes"), candidates))
    }

    @Test
    fun ranker_betterMatchBeatsHigherPriorityKind() {
        val candidates = listOf(
            VoiceCandidate("p1", VoiceFocus.PLAYLIST, "Echo Chamber"),
            VoiceCandidate("t1", VoiceFocus.TRACK, "Echo", albumId = null),
        )
        assertEquals(VoicePlan.Track("t1", null, false), choose(req("echo"), candidates))
    }

    @Test
    fun ranker_exactTiePriority_playlistArtistAlbumTrack() {
        val track = VoiceCandidate("t", VoiceFocus.TRACK, "Echo")
        val album = VoiceCandidate("al", VoiceFocus.ALBUM, "Echo")
        val artist = VoiceCandidate("ar", VoiceFocus.ARTIST, "Echo")
        val playlist = VoiceCandidate("pl", VoiceFocus.PLAYLIST, "Echo")
        val r = req("echo")

        assertEquals(
            VoicePlan.Playlist("pl", false),
            choose(r, listOf(track, album, artist, playlist))
        )
        assertEquals(
            VoicePlan.Artist("ar"),
            choose(r, listOf(track, album, artist))
        )
        assertEquals(
            VoicePlan.Album("al", null, false),
            choose(r, listOf(track, album))
        )
        assertEquals(
            VoicePlan.Track("t", null, false),
            choose(r, listOf(track))
        )
    }

    @Test
    fun ranker_sameKindKeepsServerOrder() {
        val candidates = listOf(
            VoiceCandidate("a1", VoiceFocus.ALBUM, "Echo"),
            VoiceCandidate("a2", VoiceFocus.ALBUM, "Echo"),
        )
        assertEquals(VoicePlan.Album("a1", null, false), choose(req("echo"), candidates))
    }

    @Test
    fun ranker_artistPlanIsAlwaysShuffled() {
        val candidates = listOf(VoiceCandidate("ar1", VoiceFocus.ARTIST, "Chrome Hearts"))
        val plan = choose(req("chrome hearts", shuffle = false), candidates)
        assertEquals(VoicePlan.Artist("ar1"), plan)
        assertTrue(plan!!.shuffle)
    }

    @Test
    fun ranker_focusFiltersOtherKinds() {
        val candidates = listOf(
            VoiceCandidate("p1", VoiceFocus.PLAYLIST, "Nevermore"),
            VoiceCandidate("t1", VoiceFocus.TRACK, "Nevermore"),
            VoiceCandidate("a1", VoiceFocus.ALBUM, "Nevermore"),
        )
        assertEquals(
            VoicePlan.Album("a1", null, false),
            choose(req("nevermore", VoiceFocus.ALBUM), candidates)
        )
        assertNull(
            choose(
                req("nevermore", VoiceFocus.ARTIST),
                candidates
            )
        )
    }

    @Test
    fun ranker_artistFilter() {
        val candidates = listOf(
            VoiceCandidate("a-other", VoiceFocus.ALBUM, "Nevermore", artists = listOf("Someone Else")),
            VoiceCandidate("a-ch", VoiceFocus.ALBUM, "Nevermore", artists = listOf("Chrome Hearts")),
            VoiceCandidate("a-none", VoiceFocus.ALBUM, "Nevermore"),
        )
        assertEquals(
            VoicePlan.Album("a-ch", null, false),
            choose(req("nevermore", artist = "chrome hearts"), candidates)
        )
    }

    @Test
    fun ranker_artistFilterWithNoMatchingArtistReturnsNull() {
        val candidates = listOf(
            VoiceCandidate("a1", VoiceFocus.ALBUM, "Nevermore", artists = listOf("Someone Else")),
        )
        assertNull(choose(req("nevermore", artist = "chrome hearts"), candidates))
    }

    @Test
    fun ranker_emptyCandidatesIsNull() {
        assertNull(choose(req("nevermore"), emptyList()))
    }

    @Test
    fun ranker_requireMatchRejectsUnrelated() {
        val candidates = listOf(VoiceCandidate("t1", VoiceFocus.TRACK, "Something Else"))
        assertNull(choose(req("nevermore"), candidates, requireMatch = true))
    }

    @Test
    fun ranker_noRequireMatchTrustsFirstByPriority() {
        val candidates = listOf(
            VoiceCandidate("t1", VoiceFocus.TRACK, "Foo"),
            VoiceCandidate("a1", VoiceFocus.ALBUM, "Bar"),
        )
        assertEquals(
            VoicePlan.Album("a1", null, false),
            choose(req("zzz"), candidates, requireMatch = false)
        )
    }

    @Test
    fun ranker_shuffleFlagPropagates() {
        val playlist = VoiceCandidate("p1", VoiceFocus.PLAYLIST, "Mix")
        val album = VoiceCandidate("a1", VoiceFocus.ALBUM, "Mix")
        val track = VoiceCandidate("t1", VoiceFocus.TRACK, "Mix", albumId = "x")
        val r = req("mix", shuffle = true)

        assertEquals(VoicePlan.Playlist("p1", true), choose(r, listOf(playlist)))
        assertEquals(VoicePlan.Album("a1", null, true), choose(r, listOf(album)))
        assertEquals(VoicePlan.Track("t1", "x", true), choose(r, listOf(track)))
    }

    @Test
    fun ranker_albumFromTitleTrackPropagatesShuffle() {
        val candidates = listOf(
            VoiceCandidate("a1", VoiceFocus.ALBUM, "Nevermore"),
            VoiceCandidate("t1", VoiceFocus.TRACK, "Nevermore", albumId = "a1"),
        )
        assertEquals(
            VoicePlan.Album("a1", "t1", true),
            choose(req("nevermore", shuffle = true), candidates)
        )
    }

    @Test
    fun ranker_genreFocus() {
        val candidates = listOf(VoiceCandidate("g1", VoiceFocus.GENRE, "Hip Hop"))
        val plan = choose(req("hip hop", VoiceFocus.GENRE), candidates)
        assertEquals(VoicePlan.Genre("g1"), plan)
        assertTrue(plan!!.shuffle)
    }

    @Test
    fun byArtist_keepsUnsplitNameForTitlesWithBy() {
        val r = VoiceQueryParser.parse("stand by me")
        assertEquals("stand", r.name)
        assertEquals("me", r.artist)
        val all = VoiceQueryParser.readings("stand by me")
        assertTrue(all.contains(VoiceRequest("stand by me")))
    }

    @Test
    fun byArtist_splitsAtFirstAndLastBy() {
        val all = VoiceQueryParser.readings("stand by me by ben e king")
        assertTrue(all.contains(VoiceRequest("stand", artist = "me by ben e king")))
        assertTrue(all.contains(VoiceRequest("stand by me", artist = "ben e king")))
    }

    @Test
    fun keywordReadingsKeepTheLiteralText() {
        val swan = VoiceQueryParser.readings("swan song")
        assertEquals(VoiceRequest("swan", VoiceFocus.TRACK), swan.first())
        assertTrue(swan.contains(VoiceRequest("swan song")))
        assertTrue(VoiceQueryParser.readings("band of horses").contains(VoiceRequest("band of horses")))
    }

    @Test
    fun bareTrailingShuffleIsATitle() {
        val r = VoiceQueryParser.parse("harlem shuffle")
        assertEquals("harlem shuffle", r.name)
        assertFalse(r.shuffle)
    }

    @Test
    fun leadingShuffleAlsoKeepsTitleReading() {
        val all = VoiceQueryParser.readings("shuffle by bombay bicycle club")
        assertTrue(all.contains(VoiceRequest("shuffle", artist = "bombay bicycle club")))
    }

    @Test
    fun appLabel_spokenWithDifferentSpacing() {
        val r = VoiceQueryParser.parse("some music on sharkmarmalade", appLabel = "Shark Marmalade")
        assertEquals("", r.name)
    }

    @Test
    fun ranker_bestPrefersScoreThenCoverage() {
        val split = RankedPlan(VoicePlan.Track("t1", null, false), 3, 7)
        val whole = RankedPlan(VoicePlan.Track("t2", null, false), 3, 11)
        val partial = RankedPlan(VoicePlan.Track("t3", null, false), 2, 20)
        assertEquals(whole, VoiceRanker.best(listOf(split, null, whole, partial)))
        assertEquals(split, VoiceRanker.best(listOf(split, partial)))
    }

    @Test
    fun ranker_artistFilterIsWholeWord() {
        val candidates = listOf(VoiceCandidate("t1", VoiceFocus.TRACK, "Understand", listOf("Shawn Mendes")))
        assertNull(choose(VoiceRequest("stand", artist = "me"), candidates))
    }

    @Test
    fun genericRequestsAreBlank() {
        assertEquals("", VoiceQueryParser.parse("some music").name)
        val r = VoiceQueryParser.parse("shuffle my music")
        assertEquals("", r.name)
        assertTrue(r.shuffle)
        assertTrue(VoiceQueryParser.parse("shuffle").shuffle)
    }

    @Test
    fun appLabel_beforeShuffle() {
        val r = VoiceQueryParser.parse(
            "hip-hop vibes on shark marmalade on shuffle", appLabel = "Shark Marmalade"
        )
        assertEquals("hip-hop vibes", r.name)
        assertTrue(r.shuffle)
    }

    @Test
    fun favourites() {
        for (q in listOf("my favourites", "my favorites", "favourite songs", "my liked songs")) {
            assertEquals(q, VoiceFocus.FAVOURITES, VoiceQueryParser.parse(q).focus)
        }
        assertTrue(VoiceQueryParser.parse("my favourites on shuffle").shuffle)
    }

    @Test
    fun artistSongsPhrasings() {
        assertEquals(VoiceRequest("chrome hearts", VoiceFocus.ARTIST), parse("songs by chrome hearts"))
        assertEquals(VoiceRequest("chrome hearts", VoiceFocus.ARTIST), parse("the artist chrome hearts"))
        assertEquals(VoiceRequest("queen", VoiceFocus.ARTIST), VoiceQueryParser.parse("queen songs"))
        assertEquals(VoiceRequest("queen", VoiceFocus.ARTIST), VoiceQueryParser.parse("some queen music"))
        assertEquals(
            VoiceRequest("radiohead", VoiceFocus.ARTIST), VoiceQueryParser.parse("something by radiohead")
        )
        assertTrue(VoiceQueryParser.readings("love songs").contains(VoiceRequest("love songs")))
    }

    @Test
    fun barePlayIsBlank() {
        assertEquals("", VoiceQueryParser.parse("play").name)
        assertEquals("", VoiceQueryParser.parse("Play").name)
    }

    @Test
    fun coverageCountsNameAndArtist() {
        assertEquals(7, VoiceRanker.coverage(VoiceRequest("stand", artist = "me")))
        assertEquals(11, VoiceRanker.coverage(VoiceRequest("stand by me")))
    }
}

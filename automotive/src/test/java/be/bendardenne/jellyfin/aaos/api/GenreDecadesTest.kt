package be.bendardenne.jellyfin.aaos.api

import org.junit.Assert.assertEquals
import org.junit.Test

class GenreDecadesTest {
    @Test
    fun decadesAreDistinctAndOldestFirst() {
        assertEquals(listOf(1970, 1990, 2000), genreDecades(listOf(1994, 1971, 2003, 1999, 1979)))
    }

    @Test
    fun missingAndZeroYearsAreIgnored() {
        assertEquals(listOf(1980, 2010), genreDecades(listOf(null, 1985, 0, 2012)))
    }

    @Test
    fun noDecadesUnlessThereAreSeveral() {
        assertEquals(emptyList<Int>(), genreDecades(listOf(1991, 1995, 1999)))
        assertEquals(emptyList<Int>(), genreDecades(listOf(null, 0)))
        assertEquals(emptyList<Int>(), genreDecades(emptyList()))
    }

    @Test
    fun idRoundTrips() {
        val id = genreDecadeId("GENRE_DECADE:", "0123-abcd", 1990)
        assertEquals("GENRE_DECADE:0123-abcd:1990", id)
        assertEquals("0123-abcd" to 1990, parseGenreDecadeId("GENRE_DECADE:", id))
    }

    @Test
    fun genreIdsMayContainColons() {
        // Subsonic genre media IDs are "GENRE:" and the name, which may itself contain ":".
        val id = genreDecadeId("GENRE_DECADE:", "GENRE:Rock: Classic", 1970)
        assertEquals("GENRE:Rock: Classic" to 1970, parseGenreDecadeId("GENRE_DECADE:", id))
    }

    @Test(expected = NumberFormatException::class)
    fun malformedIdsAreRejected() {
        parseGenreDecadeId("GENRE_DECADE:", "GENRE_DECADE:genre:199x")
    }
}

package be.bendardenne.jellyfin.aaos.api

import org.junit.Assert.assertEquals
import org.junit.Test

class AzLettersTest {
    @Test
    fun jellyfinLetterMatchesSortNamesStartingWithIt() {
        assertEquals(listOf(NameFilter(startsWith = "b")), nameFilters("B"))
    }

    @Test
    fun jellyfinHashMatchesSortNamesNotStartingWithALetter() {
        // Before "a" (digits, punctuation, ...) or after "z" ("{" is the next character).
        assertEquals(
            listOf(NameFilter(lessThan = "a"), NameFilter(startsWithOrGreater = "{")),
            nameFilters("#")
        )
    }

    @Test
    fun subsonicLetterIsTheFirstLetterOfTheSortName() {
        assertEquals("B", azLetter("beatles"))
        assertEquals("B", azLetter("Beatles"))
        assertEquals("Z", azLetter("ZZ Top"))
    }

    @Test
    fun subsonicHashIsEverythingElse() {
        assertEquals("#", azLetter("10cc"))
        assertEquals("#", azLetter("(What's the Story)"))
        assertEquals("#", azLetter("Émilie"))
        assertEquals("#", azLetter(""))
        assertEquals("#", azLetter(null))
    }
}

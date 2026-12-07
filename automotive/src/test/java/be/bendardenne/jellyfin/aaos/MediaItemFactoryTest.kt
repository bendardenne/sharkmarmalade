package be.bendardenne.jellyfin.aaos

import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.parseInList
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.parsePlayAll
import be.bendardenne.jellyfin.aaos.MediaItemFactory.InList
import be.bendardenne.jellyfin.aaos.MediaItemFactory.PlayAll
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaItemFactoryTest {
    @Test
    fun playAllIdsRoundTrip() {
        assertEquals(PlayAll("album-1", false), parsePlayAll(PlayAll("album-1", false).mediaId))
        assertEquals(PlayAll("album-1", true), parsePlayAll(PlayAll("album-1", true).mediaId))
    }

    @Test
    fun playAllParentIdMayContainColons() {
        assertEquals(PlayAll("a:b:c", true), parsePlayAll("SHUFFLE_ALL:a:b:c"))
    }

    @Test
    fun otherIdsAreNotPlayAll() {
        assertNull(parsePlayAll("0b1f3c2e-track"))
        assertNull(parsePlayAll("FAVOURITES_ID"))
        assertNull(parsePlayAll(""))
    }

    @Test
    fun inListIdsRoundTrip() {
        val inList = InList("playlist-1", 7, "track-9")
        assertEquals("IN:7:10:playlist-1track-9", inList.mediaId)
        assertEquals(inList, parseInList(inList.mediaId))
    }

    @Test
    fun inListIdsMayContainColons() {
        for (inList in listOf(
            InList("album-1", 0, "a:b"),
            InList("a:b", 3, "track-1"),
            InList("a:b:", 3, ":c:d"),
            InList("", 1, "track"),
            InList("list", 1, ""),
        )) {
            assertEquals(inList, parseInList(inList.mediaId))
        }
    }

    @Test
    fun malformedInListIdsAreRejected() {
        assertNull(parseInList("IN:"))
        assertNull(parseInList("IN:album-1"))
        assertNull(parseInList("IN:3:5"))
        assertNull(parseInList("IN:x:7:album-1track"))
        assertNull(parseInList("IN:3::album-1track"))
        assertNull(parseInList("IN:3:50:album-1track"))
        assertNull(parseInList("IN:-1:1:at"))
        assertNull(parseInList("IN:1:-1:at"))
    }

    @Test
    fun plainAndPlayAllIdsAreNotInList() {
        assertNull(parseInList("track-9"))
        assertNull(parseInList("PLAY_ALL:album-1"))
        assertNull(parsePlayAll("IN:0:7:album-1track-9"))
    }
}

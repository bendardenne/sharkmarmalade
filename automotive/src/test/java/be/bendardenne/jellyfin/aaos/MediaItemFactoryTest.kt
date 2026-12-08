package be.bendardenne.jellyfin.aaos

import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.parsePlayAll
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
}

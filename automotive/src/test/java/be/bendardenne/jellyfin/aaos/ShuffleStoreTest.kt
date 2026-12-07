package be.bendardenne.jellyfin.aaos

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShuffleStoreTest {
    @Test
    fun validPermutationIsParsed() {
        assertArrayEquals(intArrayOf(2, 0, 1), ShuffleStore.parseOrder("2,0,1", 3))
    }

    @Test
    fun invalidOrdersAreRejected() {
        assertNull(ShuffleStore.parseOrder(null, 3))
        assertNull(ShuffleStore.parseOrder("", 3))
        assertNull(ShuffleStore.parseOrder("0,1", 3))
        assertNull(ShuffleStore.parseOrder("0,1,1", 3))
        assertNull(ShuffleStore.parseOrder("0,1,3", 3))
    }
}

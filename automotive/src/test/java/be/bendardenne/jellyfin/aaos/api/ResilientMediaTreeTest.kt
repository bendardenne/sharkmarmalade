package be.bendardenne.jellyfin.aaos.api

import androidx.media3.common.MediaItem
import androidx.media3.common.Rating
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test
import java.net.ConnectException

class ResilientMediaTreeTest {

    private class FakeTree : MediaTree {
        /** Results of the next calls, in order; the last one repeats. */
        var results: List<() -> List<MediaItem>> = listOf { emptyList() }
        var calls = 0

        private fun next(): List<MediaItem> = results[minOf(calls++, results.size - 1)]()

        override suspend fun getItem(id: String) = next().first()
        override suspend fun getChildren(id: String) = next()
        override suspend fun search(query: String) = next()
        override suspend fun setRating(mediaId: String, rating: Rating) {}
        override suspend fun reportPlaybackStart(mediaItem: MediaItem) {}
        override suspend fun reportPlaybackStopped(mediaItem: MediaItem, positionMs: Long) {}
        override fun evictCache() {}
        override fun onLogin() {}
    }

    private val unreachable: () -> List<MediaItem> = { throw ConnectException("unreachable") }
    private val items = listOf(MediaItem.Builder().setMediaId("album").build())
    private val online = MutableStateFlow(true)
    private val fake = FakeTree()
    private val tree = ResilientMediaTree(online, networkWaitMs = 200, retryDelayMs = 1) { fake }

    private fun assertFailsWith(type: Class<out Exception>, block: suspend () -> Unit) {
        try {
            runBlocking { block() }
            fail("Expected ${type.simpleName}")
        } catch (e: Exception) {
            assertEquals(type, e.javaClass)
        }
    }

    @Test
    fun retriesNetworkErrors() = runBlocking {
        fake.results = listOf(unreachable, unreachable, { items })
        assertEquals(items, tree.getChildren("album"))
        assertEquals(3, fake.calls)
    }

    @Test
    fun givesUpAfterThreeAttempts() {
        fake.results = listOf(unreachable)
        assertFailsWith(ConnectException::class.java) { tree.getChildren("album") }
        assertEquals(3, fake.calls)
    }

    @Test
    fun doesNotRetryOtherErrors() {
        fake.results = listOf({ throw IllegalStateException("HTTP 500") })
        assertFailsWith(IllegalStateException::class.java) { tree.getChildren("album") }
        assertEquals(1, fake.calls)
    }

    @Test
    fun fallsBackToTheLastLoadedList() = runBlocking {
        fake.results = listOf({ items }, unreachable)
        tree.getChildren("album")
        assertSame(items, tree.getChildren("album"))
    }

    @Test
    fun offlineServesTheLastLoadedListWithoutAsking() = runBlocking {
        fake.results = listOf({ items }, unreachable)
        tree.getChildren("album")
        online.value = false
        assertSame(items, tree.getChildren("album"))
        assertEquals(1, fake.calls)
    }

    @Test
    fun offlineWaitsForTheNetworkBeforeRetrying() = runBlocking {
        online.value = false
        fake.results = listOf(unreachable, { items })
        launch {
            delay(50)
            online.value = true
        }
        assertEquals(items, tree.getChildren("album"))
        assertEquals(2, fake.calls)
    }

    @Test
    fun offlineGivesUpWhenTheNetworkDoesNotComeBack() {
        online.value = false
        fake.results = listOf(unreachable, { items })
        assertFailsWith(ConnectException::class.java) { tree.getChildren("album") }
        assertEquals(1, fake.calls)
    }

    @Test
    fun evictCacheDropsTheLastLoadedLists() {
        fake.results = listOf({ items }, unreachable)
        runBlocking { tree.getChildren("album") }
        tree.evictCache()
        assertFailsWith(ConnectException::class.java) { tree.getChildren("album") }
    }

    @Test
    fun offlineServesTheLastLoadedItemWithoutAsking() = runBlocking {
        fake.results = listOf({ items }, unreachable)
        tree.getItem("album")
        online.value = false
        assertSame(items.first(), tree.getItem("album"))
        assertEquals(1, fake.calls)
    }

    @Test
    fun getItemFallsBackToTheLastLoadedItem() = runBlocking {
        fake.results = listOf({ items }, unreachable)
        tree.getItem("album")
        assertSame(items.first(), tree.getItem("album"))
    }

    @Test
    fun getItemRethrowsNetworkErrorsWithoutACachedItem() {
        fake.results = listOf(unreachable)
        assertFailsWith(ConnectException::class.java) { tree.getItem("album") }
        assertEquals(emptySet<String>(), tree.takeFailedIds())
    }

    @Test
    fun evictCacheDropsTheLastLoadedItems() {
        fake.results = listOf({ items }, unreachable)
        runBlocking { tree.getItem("album") }
        tree.evictCache()
        assertFailsWith(ConnectException::class.java) { tree.getItem("album") }
    }

    @Test
    fun emptyResultsAreNotKeptAsTheLastLoadedList() = runBlocking {
        fake.results = listOf({ items }, { emptyList() }, unreachable)
        tree.getChildren("album")
        assertEquals(emptyList<MediaItem>(), tree.getChildren("album"))
        assertSame(items, tree.getChildren("album"))
    }

    @Test
    fun failedListsAreReportedOnce() {
        fake.results = listOf(unreachable)
        assertFailsWith(ConnectException::class.java) { tree.getChildren("album") }
        assertEquals(setOf("album"), tree.takeFailedIds())
        assertEquals(emptySet<String>(), tree.takeFailedIds())
    }

    @Test
    fun listsServedFromTheFallbackAreNotFailed() = runBlocking {
        fake.results = listOf({ items }, unreachable)
        tree.getChildren("album")
        tree.getChildren("album")
        online.value = false
        tree.getChildren("album")
        assertEquals(emptySet<String>(), tree.takeFailedIds())
    }

    @Test
    fun aSuccessfulReloadClearsTheFailure() {
        fake.results = listOf(unreachable, unreachable, unreachable, { items })
        assertFailsWith(ConnectException::class.java) { tree.getChildren("album") }
        runBlocking { tree.getChildren("album") }
        assertEquals(emptySet<String>(), tree.takeFailedIds())
    }
}

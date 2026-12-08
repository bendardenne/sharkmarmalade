package be.bendardenne.jellyfin.aaos.api

import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Rating
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.LOG_MARKER
import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/** Retries and falls back to the last loaded list or item when [tree]'s server can't be reached. */
class ResilientMediaTree(
    private val online: StateFlow<Boolean>,
    private val networkWaitMs: Long = 15_000,
    private val retryDelayMs: Long = 2_000,
    private val tree: () -> MediaTree,
) : MediaTree {

    private companion object {
        const val MAX_ATTEMPTS = 3
    }

    private val lastChildren: Cache<String, List<MediaItem>> =
        CacheBuilder.newBuilder().maximumSize(100).build()

    private val lastItems: Cache<String, MediaItem> =
        CacheBuilder.newBuilder().maximumSize(100).build()

    private val failedIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Returns and clears the ids of lists that failed to load. */
    fun takeFailedIds(): Set<String> = failedIds.toSet().also { failedIds.removeAll(it) }

    override suspend fun getItem(id: String): MediaItem {
        if (!online.value) lastItems.getIfPresent(id)?.let { return it }
        return try {
            retrying { tree().getItem(id) }.also { lastItems.put(id, it) }
        } catch (e: Exception) {
            if (!isNetworkError(e)) throw e
            lastItems.getIfPresent(id)
                ?.also { Log.w(LOG_MARKER, "Server unreachable, using the last $id") }
                ?: throw e
        }
    }

    override suspend fun getChildren(id: String): List<MediaItem> {
        if (!online.value) lastChildren.getIfPresent(id)?.let { return it }
        return try {
            retrying { tree().getChildren(id) }.also {
                failedIds.remove(id)
                // Empty may be an error the tree swallowed.
                if (it.isNotEmpty()) lastChildren.put(id, it)
            }
        } catch (e: Exception) {
            if (!isNetworkError(e)) throw e
            lastChildren.getIfPresent(id)
                ?.also { Log.w(LOG_MARKER, "Server unreachable, showing the last $id") }
                ?: run {
                    failedIds.add(id)
                    throw e
                }
        }
    }

    private suspend fun <T> retrying(block: suspend () -> T): T {
        var attempt = 1
        while (true) {
            try {
                return block()
            } catch (e: Exception) {
                if (!isNetworkError(e) || attempt == MAX_ATTEMPTS) throw e
                Log.w(LOG_MARKER, "Server unreachable (attempt $attempt), retrying: ${e.message}")
                if (!online.value) {
                    withTimeoutOrNull(networkWaitMs) { online.first { it } } ?: throw e
                } else {
                    delay(attempt * retryDelayMs)
                }
                attempt++
            }
        }
    }

    override suspend fun search(query: String) = tree().search(query)

    override suspend fun setRating(mediaId: String, rating: Rating) =
        tree().setRating(mediaId, rating)

    override suspend fun reportPlaybackStart(mediaItem: MediaItem) =
        tree().reportPlaybackStart(mediaItem)

    override suspend fun reportPlaybackStopped(mediaItem: MediaItem, positionMs: Long) =
        tree().reportPlaybackStopped(mediaItem, positionMs)

    override fun evictCache() {
        tree().evictCache()
        lastChildren.invalidateAll()
        lastItems.invalidateAll()
        failedIds.clear()
    }

    override fun onLogin() = tree().onLogin()
}

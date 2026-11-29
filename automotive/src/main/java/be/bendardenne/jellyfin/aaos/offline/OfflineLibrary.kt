package be.bendardenne.jellyfin.aaos.offline

import android.content.Context
import android.content.SharedPreferences
import android.os.StatFs
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.preference.PreferenceManager
import be.bendardenne.jellyfin.aaos.JellyfinAccountManager
import be.bendardenne.jellyfin.aaos.MediaItemFactory
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.LOG_MARKER
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.DIRECT_STREAM
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.PREF_BITRATE
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.PREF_OFFLINE_ENABLED
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.PREF_OFFLINE_FAVOURITES_ONLY
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.PREF_OFFLINE_UNMETERED_ONLY
import be.bendardenne.jellyfin.aaos.auth
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.serializer.toUUID
import java.io.File
import java.util.UUID
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps a local copy of the Jellyfin music library, so tracks can be played from local storage
 * instead of being streamed.
 *
 * Downloads are stored in a media3 [SimpleCache], keyed by track ID. The player reads from this
 * cache through [playbackDataSourceFactory] and falls back to streaming for tracks which are not
 * (fully) downloaded yet.
 *
 * Must be created on the main thread: the [DownloadManager] is bound to the creating thread.
 */
@Singleton
@OptIn(UnstableApi::class)
class OfflineLibrary @Inject constructor(
    @param:ApplicationContext private val context: Context,
    jellyfin: Jellyfin,
    private val accountManager: JellyfinAccountManager,
) {

    companion object {
        private const val PAGE_SIZE = 500
        // Keeps the request URLs short when filtering by many albums/artists.
        private const val ID_CHUNK_SIZE = 50
        // Share of the storage which is never filled by downloads.
        private const val FREE_SPACE_RESERVE = 0.2
    }

    /** A track to download, with its estimated size in bytes. */
    private data class Track(val id: String, val size: Long)

    data class Status(val downloaded: Int, val total: Int, val bytes: Long)

    /** What a sync would download, see [preview]. */
    data class Preview(
        val tracks: Int,
        val totalTracks: Int,
        val bytes: Long,
        val freeBytes: Long
    )

    private val api = jellyfin.createApi()
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val syncMutex = Mutex()

    private val databaseProvider = StandaloneDatabaseProvider(context)
    // noBackupFilesDir: the downloads must not end up in Auto Backup.
    private val cache =
        SimpleCache(File(context.noBackupFilesDir, "offline"), NoOpCacheEvictor(), databaseProvider)

    // Headers are updated in place when credentials change, see refreshCredentials.
    private val httpDataSourceFactory = DefaultHttpDataSource.Factory()

    val downloadManager = DownloadManager(
        context,
        databaseProvider,
        cache,
        httpDataSourceFactory,
        // Each download task runs on its own thread.
        Executor { it.run() }
    ).also { it.requirements = requirements() }

    val isEnabled: Boolean
        get() = prefs.getBoolean(PREF_OFFLINE_ENABLED, false)

    private val favouritesOnly: Boolean
        // Must match the default in preferences.xml.
        get() = prefs.getBoolean(PREF_OFFLINE_FAVOURITES_ONLY, true)

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            PREF_OFFLINE_ENABLED -> if (isEnabled) requestSync() else removeAll()
            PREF_OFFLINE_UNMETERED_ONLY -> downloadManager.requirements = requirements()
            // Downloads which fall out of the new scope are removed by the sync.
            PREF_OFFLINE_FAVOURITES_ONLY -> if (isEnabled) requestSync()
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        refreshCredentials()
    }

    private fun requirements(): Requirements {
        val network = if (prefs.getBoolean(PREF_OFFLINE_UNMETERED_ONLY, false))
            Requirements.NETWORK_UNMETERED
        else
            Requirements.NETWORK

        return Requirements(network or Requirements.DEVICE_STORAGE_NOT_LOW)
    }

    /**
     * Applies the current account's credentials to downloads. Call after a (re-)login.
     */
    fun refreshCredentials() {
        if (accountManager.isAuthenticated) {
            httpDataSourceFactory.setDefaultRequestProperties(api.auth(accountManager))
        }
    }

    /**
     * Wraps the streaming [upstream] factory: data is read from the downloads when available,
     * and streamed otherwise. Streamed data is not written to the downloads.
     */
    fun playbackDataSourceFactory(upstream: DataSource.Factory): DataSource.Factory {
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheWriteDataSinkFactory(null)
    }

    /**
     * Synchronises the downloads with the library in the background, if offline mode is enabled.
     */
    fun requestSync() {
        scope.launch {
            try {
                sync()
            } catch (e: Exception) {
                Log.w(LOG_MARKER, "Offline library sync failed", e)
            }
        }
    }

    private suspend fun sync(): Unit = syncMutex.withLock {
        if (!isEnabled || !accountManager.isAuthenticated) {
            return
        }

        refreshCredentials()

        val trackIds = withContext(Dispatchers.IO) {
            selectTracks(fetchTracks()).mapTo(LinkedHashSet()) { it.id }
        }
        val downloads = withContext(Dispatchers.IO) { downloads() }

        val removed = downloads.keys - trackIds
        val missing = trackIds.filter {
            val state = downloads[it]?.state
            state == null || state == Download.STATE_FAILED || state == Download.STATE_REMOVING
        }

        Log.i(
            LOG_MARKER,
            "Offline sync: ${trackIds.size} tracks, ${missing.size} to download, ${removed.size} to remove"
        )

        removed.forEach(downloadManager::removeDownload)
        missing.forEach { id ->
            val url = MediaItemFactory.audioStreamUrl(context, api, id.toUUID())
            val request = DownloadRequest.Builder(id, url.toUri())
                // Must match the cache key of the MediaItems, see MediaItemFactory.
                .setCustomCacheKey(id)
                .build()
            downloadManager.addDownload(request)
        }

        // Downloads start paused until the DownloadService resumes them. Resume here as well, so
        // they also proceed (while the process lives) if the service cannot be started.
        downloadManager.resumeDownloads()
        startService()
    }

    /**
     * The number of bytes the downloads may occupy: what they occupy now plus the free space
     * beyond the reserve. Taking the current downloads into account keeps the result stable
     * while downloading, as they shrink the free space.
     */
    private fun downloadBudget(): Long {
        val stat = StatFs(context.noBackupFilesDir.path)
        val reserve = (stat.totalBytes * FREE_SPACE_RESERVE).toLong()
        return maxOf(0L, cache.cacheSpace + stat.availableBytes - reserve)
    }

    /**
     * Picks the tracks to keep downloaded: in order, as long as their estimated size fits in the
     * [downloadBudget]. The order is stable, so the same tracks are picked on every sync.
     */
    private fun selectTracks(tracks: Collection<Track>): List<Track> {
        var budget = downloadBudget()
        val selected = mutableListOf<Track>()
        for (track in tracks) {
            if (track.size <= budget) {
                budget -= track.size
                selected.add(track)
            }
        }
        return selected
    }

    /**
     * Determines what a sync would download with the current settings, without downloading.
     * Does not require offline mode to be enabled.
     */
    suspend fun preview(): Preview = withContext(Dispatchers.IO) {
        refreshCredentials()

        val tracks = fetchTracks()
        val selected = selectTracks(tracks)
        Preview(
            tracks = selected.size,
            totalTracks = tracks.size,
            bytes = selected.sumOf { it.size },
            freeBytes = StatFs(context.noBackupFilesDir.path).availableBytes
        )
    }

    /**
     * Fetches the tracks in scope: the whole library, or only the favourites, which are the
     * favourite tracks plus the tracks of favourite albums and artists (like the Favourites
     * section of the media tree). Favourite tracks come first.
     */
    private suspend fun fetchTracks(): Collection<Track> {
        val tracks = LinkedHashMap<String, Track>()

        fun add(items: List<BaseItemDto>) {
            items.forEach { tracks.putIfAbsent(it.id.toString(), toTrack(it)) }
        }

        if (!favouritesOnly) {
            add(fetchItems(BaseItemKind.AUDIO))
            return tracks.values
        }

        add(fetchItems(BaseItemKind.AUDIO, favourite = true))

        fetchItems(BaseItemKind.MUSIC_ALBUM, favourite = true).map { it.id }
            .chunked(ID_CHUNK_SIZE)
            .forEach { add(fetchItems(BaseItemKind.AUDIO, albumIds = it)) }

        fetchItems(BaseItemKind.MUSIC_ARTIST, favourite = true).map { it.id }
            .chunked(ID_CHUNK_SIZE)
            .forEach { add(fetchItems(BaseItemKind.AUDIO, artistIds = it)) }

        return tracks.values
    }

    private suspend fun fetchItems(
        type: BaseItemKind,
        favourite: Boolean? = null,
        albumIds: List<UUID>? = null,
        artistIds: List<UUID>? = null,
    ): List<BaseItemDto> {
        val items = mutableListOf<BaseItemDto>()
        var startIndex = 0

        do {
            val result = api.itemsApi.getItems(
                recursive = true,
                includeItemTypes = listOf(type),
                isFavorite = favourite,
                albumIds = albumIds,
                artistIds = artistIds,
                // Provides the file sizes, to fit the downloads in the available storage.
                fields = if (type == BaseItemKind.AUDIO) listOf(ItemFields.MEDIA_SOURCES) else null,
                startIndex = startIndex,
                limit = PAGE_SIZE,
                enableImages = false,
                enableUserData = false,
            ).content

            items.addAll(result.items)
            startIndex += result.items.size
        } while (result.items.isNotEmpty() && startIndex < result.totalRecordCount)

        return items
    }

    /**
     * Estimates the download size. When transcoding, the file is at most as large as the
     * maximum bitrate allows.
     */
    private fun toTrack(item: BaseItemDto): Track {
        val fileSize = item.mediaSources?.firstOrNull()?.size
        val maxBitrate = prefs.getString(PREF_BITRATE, DIRECT_STREAM)?.toLongOrNull()
        val seconds = (item.runTimeTicks ?: 0L) / 10_000_000L
        val transcodedSize = maxBitrate?.let { it / 8 * seconds }

        val size = when {
            fileSize == null -> transcodedSize ?: 0L
            transcodedSize != null && transcodedSize > 0 -> minOf(fileSize, transcodedSize)
            else -> fileSize
        }
        return Track(item.id.toString(), size)
    }

    private fun downloads(): Map<String, Download> {
        val downloads = mutableMapOf<String, Download>()
        downloadManager.downloadIndex.getDownloads().use { cursor ->
            while (cursor.moveToNext()) {
                downloads[cursor.download.request.id] = cursor.download
            }
        }
        return downloads
    }

    /**
     * Deletes all downloaded tracks.
     */
    fun removeAll() {
        Log.i(LOG_MARKER, "Removing all offline downloads")
        downloadManager.removeAllDownloads()
    }

    suspend fun status(): Status = withContext(Dispatchers.IO) {
        val downloads = downloads().values.filter { it.state != Download.STATE_REMOVING }
        Status(
            downloaded = downloads.count { it.state == Download.STATE_COMPLETED },
            total = downloads.size,
            bytes = cache.cacheSpace
        )
    }

    private fun startService() {
        try {
            DownloadService.startForeground(context, OfflineDownloadService::class.java)
        } catch (e: IllegalStateException) {
            // Android 12+ does not allow starting a foreground service from the background.
            // The queued downloads are persisted and will resume on the next sync.
            Log.w(LOG_MARKER, "Could not start download service", e)
        }
    }
}

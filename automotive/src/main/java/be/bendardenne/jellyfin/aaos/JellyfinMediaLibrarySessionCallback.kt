package be.bendardenne.jellyfin.aaos

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.concurrent.futures.SuspendToFutureAdapter
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.HeartRating
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Rating
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_INTENT_COMPAT
import androidx.media3.session.MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL_COMPAT
import androidx.media3.session.MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_USING_CAR_APP_LIBRARY_INTENT_COMPAT
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ConnectionResult
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.preference.PreferenceManager
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.PARENT_KEY
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.FAVOURITES
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.LATEST_ALBUMS
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.PLAYLISTS
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.RANDOM_ALBUMS
import be.bendardenne.jellyfin.aaos.MediaItemFactory.Companion.ROOT_ID
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.LOG_MARKER
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.PREF_ALBUM_BEHAVIOUR
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.PREF_BITRATE
import be.bendardenne.jellyfin.aaos.api.MediaTree
import be.bendardenne.jellyfin.aaos.api.MediaTreeFactory
import be.bendardenne.jellyfin.aaos.signin.SignInActivity
import be.bendardenne.jellyfin.aaos.voice.VoiceOutcome
import be.bendardenne.jellyfin.aaos.voice.VoiceResult
import be.bendardenne.jellyfin.aaos.voice.VoiceSearch
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.zt64.subsonic.api.model.SubsonicErrorCode
import dev.zt64.subsonic.api.model.SubsonicException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import kotlin.collections.listOf


@OptIn(UnstableApi::class)
class JellyfinMediaLibrarySessionCallback(
    private val service: JellyfinMusicService,
    private val accountManager: JellyfinAccountManager,
    private val mediaTreeFactory: MediaTreeFactory
) : MediaLibraryService.MediaLibrarySession.Callback {

    // Resolved on each access: the server type may change after login, so never cache the instance.
    private val mediaTree: MediaTree
        get() = mediaTreeFactory.getTree()

    companion object {
        const val LOGIN_COMMAND = "be.bendardenne.jellyfin.aaos.COMMAND.LOGIN"
        const val LOGOUT_COMMAND = "be.bendardenne.jellyfin.aaos.COMMAND.LOGOUT"
        const val REPEAT_COMMAND = "be.bendardenne.jellyfin.aaos.COMMAND.REPEAT"
        const val SHUFFLE_COMMAND = "be.bendardenne.jellyfin.aaos.COMMAND.SHUFFLE"

        /** A voice request from VoiceSearchActivity; args [ARG_QUERY] and [ARG_EXTRAS]. */
        const val PLAY_FROM_SEARCH_COMMAND = "be.bendardenne.jellyfin.aaos.COMMAND.PLAY_FROM_SEARCH"
        const val ARG_QUERY = "query"
        const val ARG_EXTRAS = "extras"

        const val PLAYLIST_IDS_PREF = "playlistIds"
        const val PLAYLIST_INDEX_PREF = "playlistIndex"
        const val PLAYLIST_TRACK_POSITION_MS_PREF = "playlistTrackPositionMs"
    }

    private val subscriptions:
            MutableMap<MediaLibraryService.MediaLibrarySession, MutableSet<String>> = mutableMapOf()

    // Listener must be kept in a field to prevent GC (weak referenced by SharedPref.)
    private val prefListener: SharedPreferences.OnSharedPreferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == PREF_ALBUM_BEHAVIOUR || key == PREF_BITRATE) {
                Log.i(LOG_MARKER, "Preferences invalidated")

                // Clear the item cache on any setting impacting the media items.
                mediaTree.evictCache()
                // And force Sessions to refetch the new items.
                subscriptions.forEach { session ->
                    subscriptions[session.key]!!.forEach { item ->
                        session.key.notifyChildrenChanged(item, Int.MAX_VALUE, null)
                    }
                }
            }
        }

    init {
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(service)
        sharedPreferences.registerOnSharedPreferenceChangeListener(prefListener)
    }

    /**
     * Drops all cached items and tells every subscribed/connected browser to refetch its views.
     * A new login may be against a different server, so nothing cached may survive.
     */
    private fun invalidateAll(session: MediaLibraryService.MediaLibrarySession) {
        mediaTree.evictCache()

        val ids = setOf(ROOT_ID, LATEST_ALBUMS, RANDOM_ALBUMS, FAVOURITES, PLAYLISTS) +
                subscriptions.values.flatten()
        ids.forEach { session.notifyChildrenChanged(it, Int.MAX_VALUE, null) }
    }

    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo
    ): ConnectionResult {
        Log.i(LOG_MARKER, "onConnect")
        val resultBuilder = ConnectionResult.AcceptedResultBuilder(session, controller)

        val sessionCommands = resultBuilder.build().availableSessionCommands
            .buildUpon()
            .add(SessionCommand(LOGIN_COMMAND, Bundle()))
            .add(SessionCommand(LOGOUT_COMMAND, Bundle()))
            .add(SessionCommand(REPEAT_COMMAND, Bundle()))
            .add(SessionCommand(SHUFFLE_COMMAND, Bundle()))
            .add(SessionCommand(PLAY_FROM_SEARCH_COMMAND, Bundle()))
            .build()

        resultBuilder.setAvailableSessionCommands(sessionCommands)
        return resultBuilder.build()
    }

    override fun onSubscribe(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<Void>> {
        Log.i(LOG_MARKER, "OnSubscribe $session - $parentId")
        subscriptions.computeIfAbsent(session) { mutableSetOf() }.add(parentId)
        return super.onSubscribe(session, browser, parentId, params)
    }

    override fun onUnsubscribe(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String
    ): ListenableFuture<LibraryResult<Void>> {
        Log.i(LOG_MARKER, "OnUnsubscribe $session - $parentId")
        subscriptions[session]?.remove(parentId)
        return super.onUnsubscribe(session, browser, parentId)
    }


    override fun onGetLibraryRoot(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<MediaItem>> {
        Log.i(LOG_MARKER, "onGetRoot")

        // Legacy browsers (e.g. Media Center) block the main thread until this future completes,
        // so it must not resume on Dispatchers.Main or it deadlocks.
        return SuspendToFutureAdapter.launchFuture(Dispatchers.IO) {
            LibraryResult.ofItem(
                mediaTree.getItem(ROOT_ID),
                params
            )
        }
    }

    override fun onGetChildren(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        Log.i(LOG_MARKER, "onGetChildren $parentId")
        if (!accountManager.isAuthenticated) {
            return Futures.immediateFuture(
                LibraryResult.ofError(
                    SessionError(
                        SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED,
                        service.getString(R.string.sign_in_to_your_jellyfin_server)
                    ),
                    MediaLibraryService.LibraryParams.Builder()
                        .setExtras(authenticationExtras()).build()
                )
            )
        }

        return SuspendToFutureAdapter.launchFuture {
            LibraryResult.ofItemList(mediaTree.getChildren(parentId), params)
        }
    }

    private fun authenticationExtras(): Bundle {
        return Bundle().also {
            it.putString(
                EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL_COMPAT,
                service.getString(R.string.sign_in_to_your_jellyfin_server)
            )

            val signInIntent = Intent(service, SignInActivity::class.java)

            val flags = if (Util.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
            it.putParcelable(
                EXTRAS_KEY_ERROR_RESOLUTION_ACTION_INTENT_COMPAT,
                PendingIntent.getActivity(service, 0, signInIntent, flags)
            )

            it.putParcelable(
                EXTRAS_KEY_ERROR_RESOLUTION_USING_CAR_APP_LIBRARY_INTENT_COMPAT,
                PendingIntent.getActivity(service, 0, signInIntent, flags)
            )
        }
    }

    override fun onGetItem(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        Log.i(LOG_MARKER, "onGetItem $mediaId")
        return SuspendToFutureAdapter.launchFuture {
            LibraryResult.ofItem(
                mediaTree.getItem(mediaId),
                null
            )
        }
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<List<MediaItem>> {
        Log.i(LOG_MARKER, "onAddMediaItems $mediaItems")
        return SuspendToFutureAdapter.launchFuture { resolveMediaItems(mediaItems) }
    }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        browser: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        Log.i(LOG_MARKER, "onSetMediaItems $mediaItems")
        mediaItems.singleOrNull()?.takeIf { VoiceSearch.isSearchRequest(it) }?.let {
            return SuspendToFutureAdapter.launchFuture {
                // Failing leaves the current queue alone.
                playFromVoice(mediaSession, it) ?: throw IllegalStateException("Resumed the current queue")
            }
        }
        return SuspendToFutureAdapter.launchFuture {
            if (isSingleItemWithParent(mediaItems)) {
                val singleItem = mediaItems[0]
                val resolvedItems = expandSingleItem(singleItem)

                val mediaItemsWithStartPosition = MediaSession.MediaItemsWithStartPosition(
                    resolvedItems,
                    resolvedItems.indexOfFirst { it.mediaId == singleItem.mediaId },
                    startPositionMs
                )
                savePlaylist(resolvedItems)
                return@launchFuture mediaItemsWithStartPosition
            }

            val resolvedItems = resolveMediaItems(mediaItems)
            val mediaItemsWithStartPosition = MediaSession.MediaItemsWithStartPosition(
                resolvedItems,
                startIndex,
                startPositionMs
            )
            savePlaylist(resolvedItems)
            mediaItemsWithStartPosition
        }
    }

    private fun voiceSearch(): VoiceSearch {
        val label = service.applicationInfo.loadLabel(service.packageManager).toString()
        return VoiceSearch(mediaTree, label)
    }

    /** Null if the current queue was resumed; on failure, sends a session error and throws. */
    private suspend fun playFromVoice(
        mediaSession: MediaSession,
        request: MediaItem,
    ): MediaSession.MediaItemsWithStartPosition? {
        val query = request.requestMetadata.searchQuery.orEmpty()
        fun signInError() = mediaSession.sendError(
            SessionError(
                SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED,
                service.getString(R.string.sign_in_to_your_jellyfin_server),
                authenticationExtras(),
            )
        )
        if (!accountManager.isAuthenticated) {
            signInError()
            throw IllegalStateException("Voice request while signed out")
        }

        val voiceSearch = voiceSearch()
        val result = try {
            when (val outcome = voiceSearch.resolve(request)) {
                is VoiceOutcome.Play -> outcome.result
                is VoiceOutcome.Unspecified -> {
                    val player = mediaSession.player
                    // An ended queue is also the saved one: shuffle the library instead.
                    val ended = player.playbackState == Player.STATE_ENDED
                    if (!outcome.shuffle && !ended && player.mediaItemCount > 0) {
                        Util.handlePlayButtonAction(player)
                        return null
                    }
                    defaultVoiceQueue(player, voiceSearch, outcome.shuffle || ended)
                }
                VoiceOutcome.NotFound -> null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(LOG_MARKER, "Voice search for '$query' failed", e)
            if (isAuthError(e)) {
                signInError()
            } else {
                mediaSession.sendError(
                    SessionError(SessionError.ERROR_IO, service.getString(R.string.voice_search_failed))
                )
            }
            throw e
        }

        if (result == null || result.tracks.isEmpty()) {
            val message = service.getString(R.string.voice_not_found, query)
            Log.w(LOG_MARKER, message)
            mediaSession.sendError(SessionError(SessionError.ERROR_BAD_VALUE, message))
            throw NoSuchElementException(message)
        }

        mediaSession.player.shuffleModeEnabled = result.shuffle
        mediaSession.setMediaButtonPreferences(CommandButtons.createButtons(mediaSession.player))
        savePlaylist(result.tracks)
        return MediaSession.MediaItemsWithStartPosition(
            result.tracks, result.startIndex, result.startPositionMs
        )
    }

    private fun isAuthError(e: Exception): Boolean = when (e) {
        is InvalidStatusException -> e.status == 401 || e.status == 403
        is SubsonicException -> e.code == SubsonicErrorCode.WRONG_USERNAME_OR_PASSWORD ||
                e.code == SubsonicErrorCode.UNAUTHORIZED
        else -> false
    }

    /** "Play some music" with no queue: the saved one, else shuffle the library. */
    private suspend fun defaultVoiceQueue(
        player: Player,
        voiceSearch: VoiceSearch,
        shuffle: Boolean,
    ): VoiceResult? {
        if (!shuffle) {
            val saved = try {
                savedQueue()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(LOG_MARKER, "Couldn't restore the saved queue", e)
                null
            }
            // Saved at the end of its last track: finished, so shuffle the library.
            val lastDurationMs = saved?.mediaItems?.lastOrNull()?.mediaMetadata?.durationMs
            val finished = saved != null && lastDurationMs != null &&
                    saved.startIndex >= saved.mediaItems.lastIndex && saved.startPositionMs >= lastDurationMs - 3_000
            // The saved index is only right if the whole queue is still there.
            if (saved != null && !finished && saved.mediaItems.isNotEmpty() &&
                saved.mediaItems.all { it.mediaMetadata.isPlayable == true }
            ) {
                return VoiceResult(
                    saved.mediaItems, saved.startIndex, player.shuffleModeEnabled, saved.startPositionMs
                )
            }
        }
        return voiceSearch.shuffleLibrary()
    }

    /**
     * Saves the playlist to shared preferences, so it can be restored in onPlaybackResumption.
     */
    private fun savePlaylist(resolvedItems: List<MediaItem>) {
        val playlistIDs = resolvedItems.joinToString(",") { it.mediaId }
        Log.d(LOG_MARKER, "Saving playlist $playlistIDs")

        PreferenceManager.getDefaultSharedPreferences(service).edit {
            putString(PLAYLIST_IDS_PREF, playlistIDs)
        }
    }

    private suspend fun isSingleItemWithParent(mediaItems: List<MediaItem>): Boolean {
        return mediaItems.size == 1 &&
                mediaTree.getItem(mediaItems[0].mediaId).mediaMetadata.extras?.containsKey(PARENT_KEY) == true
    }

    private suspend fun expandSingleItem(item: MediaItem): List<MediaItem> {
        // This could load a lot of tracks if the parent has many children.
        val parentId = mediaTree.getItem(item.mediaId).mediaMetadata.extras?.getString(PARENT_KEY)!!
        return resolveMediaItems(mediaTree.getChildren(parentId))
    }

    /**
     * Expands items to a list of playable items: collections are expanded to get to the playable
     * nodes.
     */
    private suspend fun resolveMediaItems(mediaItems: List<MediaItem>): List<MediaItem> {
        val playlist = mutableListOf<MediaItem>()

        mediaItems.forEach {
            // We need to call getItem to resolve the full item: the provided MediaItem only has an ID.
            val item = mediaTree.getItem(it.mediaId)
            // If the item is an album or playlist, get its children and add them to the playlist.
            // Albums and playlists are "immediately playable" items, that actually load their
            // children (tracks).
            if (item.mediaMetadata.mediaType == MediaMetadata.MEDIA_TYPE_ALBUM ||
                item.mediaMetadata.mediaType == MediaMetadata.MEDIA_TYPE_PLAYLIST
            ) {
                resolveMediaItems(mediaTree.getChildren(item.mediaId)).forEach(playlist::add)
            } else if (item.mediaMetadata.isPlayable == true) {
                playlist.add(item)
            } else {
                Log.e(LOG_MARKER, "Cannot add media ${item.mediaMetadata.title}")
            }
        }

        return playlist
    }

    override fun onSearch(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<Void>> {
        return SuspendToFutureAdapter.launchFuture {
            val results = mediaTree.search(query).size
            session.notifySearchResultChanged(browser, query, results, params)
            LibraryResult.ofVoid(params)
        }
    }

    override fun onGetSearchResult(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        return SuspendToFutureAdapter.launchFuture {
            val results = mediaTree.search(query)
            LibraryResult.ofItemList(results, params)
        }
    }

    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        isForPlayback: Boolean
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        return SuspendToFutureAdapter.launchFuture { savedQueue() }
    }

    private suspend fun savedQueue(): MediaSession.MediaItemsWithStartPosition = coroutineScope {
        val prefs = PreferenceManager.getDefaultSharedPreferences(service)

        val mediaItemsToRestore = prefs
            .getString(PLAYLIST_IDS_PREF, "")
            ?.split(",")
            ?.map { async { mediaTree.getItem(it) } }
            ?.awaitAll() ?: listOf()

        Log.d(LOG_MARKER, "Resuming playback with $mediaItemsToRestore")

        MediaSession.MediaItemsWithStartPosition(
            mediaItemsToRestore,
            prefs.getInt(PLAYLIST_INDEX_PREF, 0),
            prefs.getLong(PLAYLIST_TRACK_POSITION_MS_PREF, 0),
        )
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle
    ): ListenableFuture<SessionResult> {
        Log.i(LOG_MARKER, "CustomCommand: ${customCommand.customAction}")
        when (customCommand.customAction) {
            LOGIN_COMMAND -> {
                // Clear the cache before the service triggers the refresh.
                invalidateAll(session as MediaLibraryService.MediaLibrarySession)
                service.onLogin()
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }

            LOGOUT_COMMAND -> {
                service.onLogout()
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }

            REPEAT_COMMAND -> {
                val currentMode = session.player.repeatMode
                session.player.repeatMode = (currentMode + 1) % 3 // There are 3 repeat modes
                session.setMediaButtonPreferences(CommandButtons.createButtons(session.player))
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }

            SHUFFLE_COMMAND -> {
                session.player.shuffleModeEnabled = !session.player.shuffleModeEnabled
                session.setMediaButtonPreferences(CommandButtons.createButtons(session.player))
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }

            PLAY_FROM_SEARCH_COMMAND -> return playFromSearchCommand(session, args)
        }

        return super.onCustomCommand(session, controller, customCommand, args)
    }

    /** Replaces the queue and plays only if the request found something. */
    private fun playFromSearchCommand(
        session: MediaSession,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        val request = MediaItem.Builder()
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder()
                    .setSearchQuery(args.getString(ARG_QUERY).orEmpty())
                    .setExtras(args.getBundle(ARG_EXTRAS))
                    .build()
            )
            .build()
        return SuspendToFutureAdapter.launchFuture {
            try {
                val queue = playFromVoice(session, request)
                    ?: return@launchFuture SessionResult(SessionResult.RESULT_SUCCESS)
                val player = session.player
                // No index: the first track of the shuffle order, as media3 does.
                if (queue.startIndex == C.INDEX_UNSET) {
                    player.setMediaItems(queue.mediaItems, true)
                } else {
                    player.setMediaItems(queue.mediaItems, queue.startIndex, queue.startPositionMs)
                }
                player.prepare()
                player.play()
                SessionResult(SessionResult.RESULT_SUCCESS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SessionResult(SessionError.ERROR_UNKNOWN)
            }
        }
    }

    override fun onSetRating(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaId: String,
        rating: Rating
    ): ListenableFuture<SessionResult> {
        Log.i(LOG_MARKER, "onSetRating ${(rating as HeartRating).isHeart}")

        val item = session.player.currentMediaItem
        item?.let {
            val metadata = it.mediaMetadata.buildUpon().setUserRating(rating).build()
            val mediaItem = it.buildUpon().setMediaMetadata(metadata).build()
            session.player.replaceMediaItem(session.player.currentMediaItemIndex, mediaItem)
        }

        return SuspendToFutureAdapter.launchFuture {
            mediaTree.setRating(mediaId, rating)
            SessionResult(SessionResult.RESULT_SUCCESS)
        }
    }
}

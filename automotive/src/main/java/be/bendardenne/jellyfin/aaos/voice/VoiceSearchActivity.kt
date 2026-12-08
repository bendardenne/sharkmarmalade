package be.bendardenne.jellyfin.aaos.voice

import android.app.Activity
import android.app.SearchManager
import android.content.ComponentName
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import be.bendardenne.jellyfin.aaos.JellyfinMediaLibrarySessionCallback.Companion.ARG_EXTRAS
import be.bendardenne.jellyfin.aaos.JellyfinMediaLibrarySessionCallback.Companion.ARG_QUERY
import be.bendardenne.jellyfin.aaos.JellyfinMediaLibrarySessionCallback.Companion.PLAY_FROM_SEARCH_COMMAND
import be.bendardenne.jellyfin.aaos.JellyfinMusicService
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.LOG_MARKER

/** Forwards MEDIA_PLAY_FROM_SEARCH to the media session and closes. */
class VoiceSearchActivity : Activity() {

    companion object {
        private const val SAFETY_TIMEOUT_MS = 120_000L
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val query = intent?.getStringExtra(SearchManager.QUERY).orEmpty()
        val args = Bundle().apply {
            putString(ARG_QUERY, query)
            putBundle(ARG_EXTRAS, intent?.extras?.let { Bundle(it) } ?: Bundle())
        }
        Log.i(LOG_MARKER, "Voice intent: \"$query\"")

        // Application context: the controller outlives the activity.
        val app = applicationContext
        val mainExecutor = ContextCompat.getMainExecutor(app)
        val token = SessionToken(app, ComponentName(app, JellyfinMusicService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        future.addListener({
            val controller = try {
                future.get()
            } catch (e: Exception) {
                Log.e(LOG_MARKER, "Voice intent: couldn't reach the media session", e)
                return@addListener
            }
            val handler = Handler(Looper.getMainLooper())
            val release = Runnable { controller.release() }
            handler.postDelayed(release, SAFETY_TIMEOUT_MS)
            controller.sendCustomCommand(SessionCommand(PLAY_FROM_SEARCH_COMMAND, Bundle.EMPTY), args)
                .addListener({
                    handler.removeCallbacks(release)
                    controller.release()
                }, mainExecutor)
        }, mainExecutor)

        finish()
    }
}

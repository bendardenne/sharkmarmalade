package be.bendardenne.jellyfin.aaos

import android.content.Context
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.preference.PreferenceManager

/** Persists shuffle mode and order next to the saved queue. */
@OptIn(UnstableApi::class)
object ShuffleStore {
    const val ENABLED_PREF = "playlistShuffle"
    const val ORDER_PREF = "playlistShuffleOrder"

    fun save(context: Context, player: ExoPlayer) {
        if (player.mediaItemCount == 0) {
            PreferenceManager.getDefaultSharedPreferences(context).edit {
                remove(ENABLED_PREF)
                remove(ORDER_PREF)
            }
            return
        }
        val order = player.shuffleOrder
        val indices = generateSequence(order.firstIndex.takeIf { it != C.INDEX_UNSET }) {
            order.getNextIndex(it).takeIf { next -> next != C.INDEX_UNSET }
        }
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            putBoolean(ENABLED_PREF, player.shuffleModeEnabled)
            putString(ORDER_PREF, indices.joinToString(","))
        }
    }

    fun parseOrder(saved: String?, size: Int): IntArray? {
        val order = saved.orEmpty().split(",").mapNotNull { it.toIntOrNull() }
        return if (order.size == size && order.sorted() == (0 until size).toList()) order.toIntArray() else null
    }

    fun restoreWhenLoaded(
        context: Context,
        player: ExoPlayer,
        items: List<MediaItem>,
        onRestored: () -> Unit
    ) {
        val size = items.size
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val enabled = prefs.getBoolean(ENABLED_PREF, false)
        val order = parseOrder(prefs.getString(ORDER_PREF, ""), size) ?: return

        player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) return
                // One shot: only the next queue change can be the resumed queue.
                player.removeListener(this)
                if (player.mediaItemCount != size ||
                    player.getMediaItemAt(0).mediaId != items.first().mediaId ||
                    player.getMediaItemAt(size - 1).mediaId != items.last().mediaId
                ) return
                player.setShuffleOrder(DefaultShuffleOrder(order, System.nanoTime()))
                player.shuffleModeEnabled = enabled
                onRestored()
            }
        })
    }
}

package be.bendardenne.jellyfin.aaos.offline

import android.app.Notification
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.scheduler.Scheduler
import be.bendardenne.jellyfin.aaos.R
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Foreground service which downloads the tracks queued by [OfflineLibrary].
 */
@AndroidEntryPoint
@OptIn(UnstableApi::class)
class OfflineDownloadService : DownloadService(
    NOTIFICATION_ID,
    DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
    CHANNEL_ID,
    R.string.offline_notification_channel,
    0
) {

    companion object {
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "offline_downloads"
    }

    @Inject
    lateinit var offlineLibrary: OfflineLibrary

    private val notificationHelper by lazy { DownloadNotificationHelper(this, CHANNEL_ID) }

    override fun getDownloadManager(): DownloadManager = offlineLibrary.downloadManager

    // Without a scheduler, the service stays started while waiting for requirements (network).
    override fun getScheduler(): Scheduler? = null

    override fun getForegroundNotification(
        downloads: MutableList<Download>,
        @Requirements.RequirementFlags notMetRequirements: Int
    ): Notification {
        return notificationHelper.buildProgressNotification(
            this,
            R.drawable.app_logo,
            null,
            getString(R.string.offline_notification_message),
            downloads,
            notMetRequirements
        )
    }
}

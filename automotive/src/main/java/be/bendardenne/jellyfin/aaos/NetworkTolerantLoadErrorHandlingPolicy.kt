package be.bendardenne.jellyfin.aaos

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo

/** Keeps retrying while the server can't be reached; other errors fail as by default. */
@OptIn(UnstableApi::class)
class NetworkTolerantLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy() {

    private val maxRetries = 120

    override fun getRetryDelayMsFor(info: LoadErrorInfo): Long {
        val dataType = info.mediaLoadData.dataType
        // Unknown-length progressive streams report DATA_TYPE_MEDIA but get the live retry count.
        val defaultRetries = super.getMinimumLoadableRetryCount(
            if (dataType == C.DATA_TYPE_MEDIA) C.DATA_TYPE_MEDIA_PROGRESSIVE_LIVE else dataType
        )
        return when {
            isConnectionError(info.exception) -> if (info.errorCount <= maxRetries) 5_000 else C.TIME_UNSET
            info.errorCount > defaultRetries -> C.TIME_UNSET
            else -> super.getRetryDelayMsFor(info)
        }
    }

    // Must allow for the connection retries above.
    override fun getMinimumLoadableRetryCount(dataType: Int) = maxRetries

    private fun isConnectionError(error: Throwable) = generateSequence(error) { it.cause }.any {
        it is DataSourceException && it.reason in listOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        )
    }
}

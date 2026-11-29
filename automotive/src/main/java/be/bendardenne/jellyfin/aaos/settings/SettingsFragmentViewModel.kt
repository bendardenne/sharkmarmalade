package be.bendardenne.jellyfin.aaos.settings

import androidx.annotation.OptIn
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import be.bendardenne.jellyfin.aaos.JellyfinAccountManager
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.LOG_MARKER
import be.bendardenne.jellyfin.aaos.auth
import be.bendardenne.jellyfin.aaos.offline.OfflineLibrary
import com.google.common.base.Strings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.api.client.extensions.clientLogApi
import java.io.BufferedReader
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@HiltViewModel
@OptIn(UnstableApi::class)
class SettingsFragmentViewModel
@Inject constructor(private val accountManager: JellyfinAccountManager) : ViewModel() {

    @Inject
    lateinit var jellyfin: Jellyfin

    @Inject
    lateinit var offlineLibrary: OfflineLibrary

    val logUploadStatus = MutableLiveData<String>()

    val logoutStatus = MutableLiveData<Boolean>()

    val offlineStatus = MutableLiveData<OfflineLibrary.Status>()

    private val downloadListener = object : DownloadManager.Listener {
        override fun onDownloadChanged(
            downloadManager: DownloadManager,
            download: Download,
            finalException: Exception?
        ) = refreshOfflineStatus()

        override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) =
            refreshOfflineStatus()
    }

    fun observeOfflineStatus() {
        offlineLibrary.downloadManager.addListener(downloadListener)
        refreshOfflineStatus()
    }

    override fun onCleared() {
        offlineLibrary.downloadManager.removeListener(downloadListener)
    }

    private fun refreshOfflineStatus() {
        viewModelScope.launch {
            offlineStatus.postValue(offlineLibrary.status())
        }
    }

    fun syncOfflineLibrary() = offlineLibrary.requestSync()

    suspend fun previewOfflineLibrary() = offlineLibrary.preview()

    fun serverUrl(): String? = accountManager.server

    fun username(): String? = accountManager.username

    fun versionString(): CharSequence =
        "SharkMarmalade: ${jellyfin.clientInfo?.version}, Jellyfin API: ${Jellyfin.apiVersion}"

    fun sendLogs() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                logUploadStatus.postValue("Uploading...")

                val api = jellyfin.createApi()
                api.auth(accountManager)


                val process = try {
                    Runtime.getRuntime().exec("logcat -t 500 -s $LOG_MARKER").also {
                        it.waitFor(10, TimeUnit.SECONDS)
                    }
                } catch (e: Exception) {
                    logUploadStatus.postValue(e.message)
                    return@withContext
                }

                val stderr = process.errorStream.bufferedReader().use(BufferedReader::readText)
                if (!Strings.isNullOrEmpty(stderr)) {
                    logUploadStatus.postValue(stderr)
                    return@withContext
                }

                val content = process.inputStream.bufferedReader().use(BufferedReader::readText)
                val response = api.clientLogApi.logFile(content)

                logUploadStatus.postValue("Uploaded ${response.content.fileName}")
            }

        }
    }

    fun logout() {
        accountManager.deleteAccount()
        logoutStatus.postValue(true)
    }
}
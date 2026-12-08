package be.bendardenne.jellyfin.aaos

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.LOG_MARKER
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.buffer
import okio.sink
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit


/**
 * ContentProvider for album arts.
 */
class AlbumArtContentProvider : ContentProvider() {

    // A read timeout is what makes OkHttp check a pooled connection is still alive.
    private val client = OkHttpClient.Builder()
        .addInterceptor(UserAgentInterceptor)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .build()

    companion object {
        private val uriMap = ConcurrentHashMap<Uri, Uri>()
        private val inProgress = HashMap<Uri, CountDownLatch>()

        private val CACHED_FILE_NAME = Regex("[0-9a-f]{32}")

        private fun md5(input: String): String {
            val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { "%02x".format(it) }
        }

        /**
         * Generates a local FS URI for an album art. The original online URI is stored for later
         * retrieval.
         *
         * [cacheKey] identifies the artwork independently of changing authentication parameters.
         * The original [uri] is retained, and refreshed on each call, for authenticated downloads.
         */
        fun mapUri(uri: Uri, cacheKey: String = uri.toString()): Uri {
            if (uri == Uri.EMPTY) return Uri.EMPTY
            val path = md5(cacheKey)
            val contentUri = Uri.Builder()
                .scheme(ContentResolver.SCHEME_CONTENT)
                .authority("be.bendardenne.jellyfin.aaos")
                .path(path)
                .build()
            uriMap[contentUri] = uri
            return contentUri
        }
    }

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val context = this.context ?: return null
        // Exported provider: only serve names from mapUri(), so paths can't escape cacheDir.
        val name = uri.pathSegments.singleOrNull()
        if (name == null || !CACHED_FILE_NAME.matches(name)) {
            throw FileNotFoundException(uri.path)
        }
        val file = File(context.cacheDir, name)

        // Serve from disk even before mapUri() ran in this process (e.g. after a restart).
        if (file.exists() && file.length() > 0) {
            Log.d(LOG_MARKER, "Returning existing file for $uri: $file")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val remoteUri = uriMap[uri] ?: throw FileNotFoundException(uri.path)

        // Several threads may request the same image (typical when listing an album).
        // To avoid firing multiple downloads, the first thread makes the request, others will wait.
        val newDownload = CountDownLatch(1)
        val download = synchronized(inProgress) {
            if (file.exists() && file.length() > 0) {
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            inProgress.getOrPut(uri) { newDownload }
        }

        if (download !== newDownload) {
            // Never wait while holding the lock needed by the downloading thread's finally block.
            if (!download.await(15, TimeUnit.SECONDS)) {
                Log.w(LOG_MARKER, "Timed out waiting for artwork $uri")
                return null
            }
            if (file.exists() && file.length() > 0) {
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            Log.w(LOG_MARKER, "Artwork download did not produce a cached file for $uri")
            return null
        }

        try {
            fetch(remoteUri, file, context.cacheDir)
        } finally {
            synchronized(inProgress) {
                download.countDown()
                inProgress.remove(uri)
            }
        }

        if (file.exists() && file.length() > 0) {
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        return null
    }

    /** Downloads [remoteUri] into [file], retrying once if the connection fails. */
    private fun fetch(remoteUri: Uri, file: File, dir: File) {
        val request = Request.Builder()
            .url(remoteUri.toString())
            .build()

        for (attempt in 1..2) {
            var tmpFile: File? = null
            Log.d(LOG_MARKER, "Downloading $remoteUri ...")
            try {
                tmpFile = File.createTempFile("sharkmarmalade-albumart", ".png", dir)
                client.newCall(request).execute().use {
                    if (it.code != 200) {
                        Log.w(LOG_MARKER, "Failed to download $remoteUri: \n ${it.code} - ${it.body.string()}")
                        return
                    }

                    tmpFile.sink().buffer().use { sink ->
                        sink.writeAll(it.body.source())
                    }

                    if (!tmpFile.renameTo(file)) {
                        throw IOException("Failed to cache artwork at $file")
                    }
                    Log.d(LOG_MARKER, "Downloaded $remoteUri")
                    return
                }
            } catch (e: IOException) {
                Log.w(LOG_MARKER, "Download of $remoteUri failed (attempt $attempt)", e)
                if (attempt == 1) {
                    // Let OkHttp's 1 s ping flag a dead connection, then retry on a fresh one.
                    Thread.sleep(1000)
                    client.connectionPool.evictAll()
                }
            } catch (e: Exception) {
                Log.e(LOG_MARKER, "Failed to download $remoteUri", e)
                return
            } finally {
                tmpFile?.let {
                    if (it.exists() && !it.delete()) {
                        Log.w(LOG_MARKER, "Failed to remove temporary artwork file $it")
                    }
                }
            }
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?
    ) = 0

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0

    override fun getType(uri: Uri): String? = null
}

package be.bendardenne.jellyfin.aaos.api

import org.jellyfin.sdk.api.client.exception.InvalidContentException
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.exception.SecureConnectionException
import org.jellyfin.sdk.api.client.exception.TimeoutException
import java.io.IOException
import javax.net.ssl.SSLException

/** True if the server couldn't be reached, as opposed to HTTP, certificate or parsing errors. */
fun isNetworkError(e: Throwable): Boolean = when (e) {
    is InvalidStatusException, is InvalidContentException, is SecureConnectionException -> false
    is TimeoutException -> true
    is SSLException -> false
    is IOException -> true
    else -> e.cause?.let(::isNetworkError) ?: false
}

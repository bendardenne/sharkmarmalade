package be.bendardenne.jellyfin.aaos.api

import dev.zt64.subsonic.api.model.SubsonicErrorCode
import dev.zt64.subsonic.api.model.SubsonicException
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.serialization.SerializationException
import org.jellyfin.sdk.api.client.exception.ApiClientException
import org.jellyfin.sdk.api.client.exception.InvalidContentException
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.exception.SecureConnectionException
import org.jellyfin.sdk.api.client.exception.TimeoutException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class NetworkErrorsTest {
    @Test
    fun jellyfinConnectionFailuresAreNetworkErrors() {
        assertTrue(isNetworkError(TimeoutException("unknown host", UnknownHostException())))
        assertTrue(isNetworkError(TimeoutException("refused", ConnectException())))
        assertTrue(isNetworkError(ApiClientException("reset", IOException("connection reset"))))
    }

    @Test
    fun jellyfinServerAndCertificateErrorsAreNot() {
        assertFalse(isNetworkError(InvalidStatusException(500)))
        assertFalse(isNetworkError(InvalidContentException("bad json", SerializationException())))
        assertFalse(isNetworkError(SecureConnectionException("bad cert", SSLHandshakeException("x"))))
        assertFalse(isNetworkError(ApiClientException("other", IllegalStateException())))
    }

    @Test
    fun ktorConnectionFailuresAreNetworkErrors() {
        assertTrue(isNetworkError(UnknownHostException("music.example")))
        assertTrue(isNetworkError(ConnectException("refused")))
        assertTrue(isNetworkError(SocketTimeoutException("read timed out")))
        assertTrue(isNetworkError(ConnectTimeoutException("connect timed out", null)))
        assertTrue(isNetworkError(HttpRequestTimeoutException("https://music.example", 1000L, null)))
        assertTrue(isNetworkError(RuntimeException(ConnectException("wrapped"))))
    }

    @Test
    fun subsonicServerAndCertificateErrorsAreNot() {
        assertFalse(isNetworkError(SubsonicException("not found", SubsonicErrorCode.DATA_NOT_FOUND)))
        assertFalse(isNetworkError(SerializationException("bad json")))
        assertFalse(isNetworkError(IllegalStateException("HTTP 500")))
        assertFalse(isNetworkError(SSLHandshakeException("bad cert")))
    }
}

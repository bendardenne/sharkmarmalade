package be.bendardenne.jellyfin.aaos

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Tracks whether there is a network; calls [onReconnect] on main when it comes back. */
class Connectivity(context: Context, private val onReconnect: () -> Unit) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val _online = MutableStateFlow(
        cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    )
    val online: StateFlow<Boolean> = _online.asStateFlow()

    private var defaultNetwork: Network? = cm.activeNetwork

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            defaultNetwork = network
            if (!_online.value) {
                _online.value = true
                onReconnect()
            }
        }

        override fun onLost(network: Network) {
            // The old default network may be lost after the new one is available.
            if (network == defaultNetwork) {
                defaultNetwork = null
                _online.value = false
            }
        }
    }

    init {
        cm.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
    }

    fun release() = cm.unregisterNetworkCallback(callback)
}

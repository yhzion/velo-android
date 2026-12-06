package io.github.yhzion.velo.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.yhzion.velo.SystemCalls

/** Presence of the app's default route, with its transport when known. Only Absent means offline. */
internal enum class DefaultRoute { Unknown, Absent, Other, Wifi, Ethernet, Cellular }

internal fun defaultRoute(network: Network?, caps: NetworkCapabilities?): DefaultRoute = when {
    network == null -> DefaultRoute.Absent
    caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> DefaultRoute.Wifi
    caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> DefaultRoute.Ethernet
    caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> DefaultRoute.Cellular
    else -> DefaultRoute.Other // Includes a present network whose capabilities haven't arrived yet.
}

/** One registration for the controller's lifetime. Read and publish on main; binder calls run off main. */
internal class DefaultNetwork(context: Context, private val returned: () -> Unit) {
    var route by mutableStateOf(DefaultRoute.Unknown)
        private set
    val noNetwork get() = route == DefaultRoute.Absent
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var current: Network? = null
    private var revision = 0L
    private var closed = false

    private fun publish(network: Network?, next: DefaultRoute) {
        val wasAbsent = noNetwork
        current = network
        route = next
        if (wasAbsent && network != null) returned()
    }

    // Android may already have a replacement default before delivering its onAvailable. Don't publish
    // a transient loss, or let this asynchronous read overwrite a newer callback (including at startup).
    private fun readDefault() {
        val manager = cm ?: return
        val requested = revision
        SystemCalls.submit {
            val network = manager.activeNetwork
            val next = defaultRoute(network, network?.let(manager::getNetworkCapabilities))
            main.post { if (!closed && requested == revision) publish(network, next) }
        }
    }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (closed) return
            revision++
            if (current != network) publish(network, DefaultRoute.Other)
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (!closed && current == network) route = defaultRoute(network, capabilities)
        }

        override fun onLost(network: Network) {
            if (closed || (current != network && route != DefaultRoute.Unknown)) return
            revision++
            readDefault()
        }
    }

    init {
        SystemCalls.submit { cm?.registerDefaultNetworkCallback(callback, main) }
        readDefault() // There is no initial callback when the phone starts offline.
    }

    fun close() {
        closed = true
        SystemCalls.submit { cm?.unregisterNetworkCallback(callback) }
    }
}

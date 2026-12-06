package io.github.yhzion.velo

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.DefaultNetwork
import io.github.yhzion.velo.core.DefaultRoute
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.ConnectionPhase
import io.github.yhzion.velo.ui.connectionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
@Suppress("DEPRECATION") // Robolectric sets the default network through its NetworkInfo.
class DefaultNetworkTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val cm = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
    private val system = shadowOf(cm)
    private val main = shadowOf(Looper.getMainLooper())

    private fun active(type: Int): Network {
        system.setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, true))
        return checkNotNull(cm.activeNetwork)
    }

    private fun caps(transport: Int, vararg capabilities: Int) = ShadowNetworkCapabilities.newInstance().apply {
        shadowOf(this).addTransportType(transport)
        capabilities.forEach { shadowOf(this).addCapability(it) }
    }

    private fun finishSystemCalls() {
        val ran = CountDownLatch(1)
        SystemCalls.submit { ran.countDown() }
        assertTrue(ran.await(5, TimeUnit.SECONDS))
    }

    private fun flushSystem() {
        finishSystemCalls()
        main.idle()
    }

    @Test fun initialDefaultAndHandoverAreNotNetworkReturns() {
        val wifi = active(ConnectivityManager.TYPE_WIFI)
        val validated = caps(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        system.setNetworkCapabilities(wifi, validated)
        var wakes = 0
        val watcher = DefaultNetwork(context) { wakes++ }
        fun phase() = connectionPhase("error", false, watcher.noNetwork)
        try {
            assertEquals(DefaultRoute.Unknown, watcher.route)
            assertFalse(watcher.noNetwork)
            flushSystem()
            assertEquals(DefaultRoute.Wifi, watcher.route)
            assertEquals(ConnectionPhase.Failed, phase())
            val callback = system.networkCallbacks.single()
            val lan = active(ConnectivityManager.TYPE_ETHERNET)
            val localOnly = caps(NetworkCapabilities.TRANSPORT_ETHERNET)
            system.setNetworkCapabilities(lan, localOnly)
            callback.onLost(wifi) // Before onAvailable: Android already has the new default.
            flushSystem()
            assertEquals(DefaultRoute.Ethernet, watcher.route)
            assertEquals(ConnectionPhase.Failed, phase())
            callback.onAvailable(lan)
            callback.onCapabilitiesChanged(lan, localOnly)
            callback.onLost(wifi) // After onAvailable: this loss and capabilities belong to the old default.
            callback.onCapabilitiesChanged(wifi, validated)
            flushSystem()
            assertEquals(DefaultRoute.Ethernet, watcher.route)
            assertEquals(0, wakes)

            system.setActiveNetworkInfo(null)
            callback.onLost(lan)
            flushSystem()
            assertEquals(ConnectionPhase.NoNetwork, phase())
            assertEquals(0, wakes)
            val portal = active(ConnectivityManager.TYPE_WIFI)
            callback.onAvailable(portal) // Present even before capabilities.
            assertEquals(DefaultRoute.Other, watcher.route)
            assertEquals(ConnectionPhase.Failed, phase())
            callback.onCapabilitiesChanged(portal, caps(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL))
            assertEquals(ConnectionPhase.Failed, phase())
            callback.onAvailable(portal)
            callback.onCapabilitiesChanged(portal, validated)
            assertEquals(1, wakes)
        } finally {
            watcher.close()
            flushSystem()
        }
        assertTrue(system.networkCallbacks.isEmpty())
    }

    @Test fun aPendingLossReadCannotOverwriteTheReplacement() {
        val wifi = active(ConnectivityManager.TYPE_WIFI)
        var wakes = 0
        val watcher = DefaultNetwork(context) { wakes++ }
        try {
            flushSystem()
            val callback = system.networkCallbacks.single()
            system.setActiveNetworkInfo(null)
            callback.onLost(wifi)
            finishSystemCalls() // The null snapshot is now on main's queue, not applied yet.
            val lan = active(ConnectivityManager.TYPE_ETHERNET)
            callback.onAvailable(lan)
            callback.onCapabilitiesChanged(lan, caps(NetworkCapabilities.TRANSPORT_ETHERNET))
            main.idle()
            assertEquals(DefaultRoute.Ethernet, watcher.route)
            assertEquals(0, wakes)
        } finally {
            watcher.close()
            flushSystem()
        }
    }

    // The service delivers a loss while it still reports that network as the default, and stops describing
    // the network (null capabilities) before it stops reporting it: the read that follows the loss must not
    // rest on a network the system no longer describes, or a later return can never dial.
    @Test fun aLossThatStillNamesAnUndescribedNetworkReadsOffline() {
        val wifi = active(ConnectivityManager.TYPE_WIFI)
        system.setNetworkCapabilities(wifi, caps(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.NET_CAPABILITY_VALIDATED))
        var wakes = 0
        val watcher = DefaultNetwork(context) { wakes++ }
        try {
            flushSystem()
            assertEquals(DefaultRoute.Wifi, watcher.route)
            val callback = system.networkCallbacks.single()
            system.setNetworkCapabilities(wifi, null) // The teardown drops the description first.
            callback.onLost(wifi)
            flushSystem()
            assertEquals(DefaultRoute.Absent, watcher.route)
            assertTrue(watcher.noNetwork)
            assertEquals(0, wakes)
            val newWifi = ShadowNetwork.newInstance(101)
            callback.onAvailable(newWifi)
            assertEquals(DefaultRoute.Other, watcher.route)
            assertEquals(1, wakes)
            callback.onLost(wifi) // Late: this loss belongs to the old default.
            callback.onAvailable(newWifi)
            flushSystem()
            assertEquals(DefaultRoute.Other, watcher.route)
            assertFalse(watcher.noNetwork)
            assertEquals(1, wakes)
        } finally {
            watcher.close()
            flushSystem()
        }
        assertTrue(system.networkCallbacks.isEmpty())
    }

    @Test fun aLostButStillDescribedNetworkReadsOffline() {
        val wifi = active(ConnectivityManager.TYPE_WIFI)
        system.setNetworkCapabilities(wifi, caps(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.NET_CAPABILITY_VALIDATED))
        var wakes = 0
        val watcher = DefaultNetwork(context) { wakes++ }
        try {
            flushSystem()
            assertEquals(DefaultRoute.Wifi, watcher.route)
            val callback = system.networkCallbacks.single()
            callback.onLost(wifi) // Still named and described while the service clears its default.
            flushSystem()
            assertEquals(DefaultRoute.Absent, watcher.route)
            assertTrue(watcher.noNetwork)
            assertEquals(0, wakes)
            callback.onAvailable(ShadowNetwork.newInstance(101))
            assertEquals(1, wakes)
        } finally {
            watcher.close()
            flushSystem()
        }
    }

    @Test fun startingOfflineThenReturningDialsEachEligibleRemoteOnce() {
        system.setActiveNetworkInfo(null)
        val (app, first) = appWithOneRemote(context)
        try {
            flushSystem()
            assertTrue(app.defaultNetwork.noNetwork)
            fun add(name: String, status: String): HostConnection {
                app.addRemote(name, "https://$name.example.com")
                return checkNotNull(app.connectionOf(app.saved.last())).also { it.publish(UiState(status = status)) }
            }
            val failed = checkNotNull(app.connectionOf(first)).also { it.publish(UiState(status = "error")) }
            val retry = add("retry", "reconnecting")
            val healthy = add("live", "connected")
            val refused = add("refused", "error").also { it.onError("key_refused", "No key accepted", "") }
            val denied = add("denied", "error").also { it.onError("connect_failed", "the server refused the connection (HTTP 403)", "") }
            val stopped = add("stopped", "disconnected")
            val dialing = add("dialing", "connecting")
            val all = listOf(failed, retry, healthy, refused, denied, stopped, dialing)
            main.idle()
            all.forEach(::awaitFirstDial)
            val wifi = active(ConnectivityManager.TYPE_WIFI)
            val callbacks = system.networkCallbacks
            callbacks.forEach { it.onAvailable(wifi) }
            callbacks.forEach { it.onAvailable(wifi) }
            assertEquals(listOf(2L, 2L, 1L, 1L, 1L, 1L, 1L), all.map { it.dials })
            assertEquals("key_refused", refused.stoppedOn)
        } finally {
            app.destroy()
            flushSystem()
        }
    }
}

package io.github.yhzion.velo

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import io.github.yhzion.velo.core.VeloCore

/** The status of a remote that waits for the person's leave to reach the phone's local network (#716). */
const val LOCAL_NETWORK_STATUS = "local_network"

/** Whether an address stands on the phone's own local network. */
internal fun interface LocalNetworkRules {
    fun local(url: String): Boolean
}

/** [LocalNetworkRules] as the core decides it (`native/src/net/LocalNet.zig`, through libvelocore.so). */
internal object NativeLocalNetworkRules : LocalNetworkRules {
    override fun local(url: String): Boolean = VeloCore.localNetworkHost(url)
}

/** Whether the remote at an address waits for the person's leave before the app dials it (#716). */
fun interface LocalNetworkGate {
    /** The gate every remote passes: a test's connection, or an Android before 17. */
    companion object {
        val Never: LocalNetworkGate = LocalNetworkGate { false }
    }

    fun blocks(url: String): Boolean
}

/**
 * The leave Android 17 asks of an app before it reaches the phone's own local network (#716,
 * `ACCESS_LOCAL_NETWORK`). It is read each time a remote is dialed, so a leave given or taken
 * back in the settings is known at once. Before Android 17, and with the leave, no remote waits.
 * An address off the local network never waits: the loopback, a tailnet remote, the Internet.
 */
internal class LocalNetworkAccess(
    context: Context,
    private val rules: LocalNetworkRules,
    /** Whether the system gates the app's local traffic: Android 17 (API 37) and later. */
    private val gated: Boolean = Build.VERSION.SDK_INT >= 37,
) : LocalNetworkGate {
    private val app = context.applicationContext

    /** Whether the app may reach the phone's local network now. */
    val granted: Boolean
        get() = !gated || app.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    override fun blocks(url: String): Boolean = !granted && rules.local(url)

    companion object {
        /** `Manifest.permission.ACCESS_LOCAL_NETWORK`, as Android names it from 17 on. */
        const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}

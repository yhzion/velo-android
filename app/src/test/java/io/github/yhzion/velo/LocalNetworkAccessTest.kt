package io.github.yhzion.velo

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The leave Android 17 asks before an app reaches the phone's local network (#716). Only on Android 17, only without
 * the leave, and only for an address the rule says is local does a remote wait; a leave given in the settings is read
 * at the next dial.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LocalNetworkAccessTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val local = "http://192.168.1.20:8080"

    @Test fun beforeAndroid17NoRemoteWaits() {
        val access = LocalNetworkAccess(context, { true }, gated = false)
        assertTrue(access.granted)
        assertEquals(false, access.blocks(local))
    }

    @Test fun onAndroid17ALocalRemoteWaitsForTheLeaveAndNoOtherDoes() {
        val access = LocalNetworkAccess(context, { it == local }, gated = true)
        assertEquals(false, access.granted)
        assertTrue(access.blocks(local))
        // The loopback, a tailnet remote and the Internet are reached as before.
        assertEquals(false, access.blocks("http://127.0.0.1:47301"))
        assertEquals(false, access.blocks("https://studio.example.ts.net"))
        assertEquals(false, access.blocks("http://8.8.8.8"))
    }

    @Test fun withTheLeaveNoRemoteWaitsAndALeaveTakenBackIsRead() {
        val access = LocalNetworkAccess(context, { true }, gated = true)
        shadowOf(context as Application).grantPermissions(LocalNetworkAccess.PERMISSION)
        assertTrue(access.granted)
        assertEquals(false, access.blocks(local))
        shadowOf(context as Application).denyPermissions(LocalNetworkAccess.PERMISSION)
        assertEquals(false, access.granted)
        assertTrue(access.blocks(local))
    }
}

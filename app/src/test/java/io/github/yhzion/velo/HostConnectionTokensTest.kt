package io.github.yhzion.velo

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A connection's reconnect tokens (#632). A remote whose address names no port is tried on more than one, and each
 * server's token is kept apart: what the store kept is what a dial hands the core, and a token the core reports is
 * filed under the address that issued it. The core is [ShadowVeloCore], which keeps what `connect` was given.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class HostConnectionTokensTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val conns = mutableListOf<HostConnection>()

    @After fun clear() {
        ShadowVeloCore.lastTokens = null
        conns.forEach { it.destroy() }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun aDialHandsTheCoreTheTokensKeptForEachAddressAndATokenIsFiledByTheAddressThatIssuedIt() {
        val url = "https://studio.tailnet.example"
        val on7297 = "$url:7297"
        val store = HostStore(context.getSharedPreferences("fake-core", android.content.Context.MODE_PRIVATE))
        val conn = fakeConnection(context, UiState(server = "studio", status = "connecting"), url).also { conns += it }
        idle()

        // The remote kept no token: the core is given none.
        assertNull(ShadowVeloCore.lastTokens)

        // The server on 7297 issues one: it is kept under that address, and the address without a port keeps none.
        conn.onReconnectToken(on7297, "synthetic-7297")
        idle()
        assertEquals("synthetic-7297", store.token(url, on7297))
        assertNull(store.token(url))

        // The next dial hands the core that token under that address alone.
        conn.reconnect()
        idle()
        assertEquals(mapOf(on7297 to JsonPrimitive("synthetic-7297")), Json.parseToJsonElement(ShadowVeloCore.lastTokens!!).jsonObject)

        // The server at the address without a port issues one too: each is kept for its own address.
        conn.onReconnectToken(url, "synthetic-443")
        idle()
        conn.reconnect()
        idle()
        assertEquals(
            mapOf(on7297 to JsonPrimitive("synthetic-7297"), url to JsonPrimitive("synthetic-443")),
            Json.parseToJsonElement(ShadowVeloCore.lastTokens!!).jsonObject,
        )
    }
}

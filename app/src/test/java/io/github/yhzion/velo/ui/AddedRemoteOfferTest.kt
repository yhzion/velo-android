package io.github.yhzion.velo.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.PoolRecorder
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The offer of an added ssh remote's details (#922) is the app's, kept while the connection screen of that remote takes the
 * settings' place: Add Remote in Settings makes it, an address already saved or one that is no ssh login does not, and it is
 * gone when the settings close, when it is taken or when its remote is removed.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class, PoolRecorder::class], instrumentedPackages = [CorePackage])
class AddedRemoteOfferTest {
    @get:Rule val host = HostActivityRule()
    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var app: AppController

    @After fun stop() {
        ShadowVeloCore.onConnect = null
        if (::app.isInitialized) app.destroy()
    }

    private fun settingsHost(): AppSettingsHost {
        ShadowVeloCore.onConnect = { }
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        return AppSettingsHost(app, context)
    }

    @Test fun addingAnSshRemoteInSettingsOffersItAndOtherAddressesDoNot() {
        val settings = settingsHost()
        assertNull(settings.addRemote("Web", "https://web.example", SshRouteDraft()))
        assertNull(settings.addedOffer)

        assertNull(settings.addRemote("Lab", "ssh://me@lab.example", SshRouteDraft()))
        assertEquals("ssh://me@lab.example", settings.addedOffer)
        // The app keeps it: the same value is there for settings that are made again after the connection screen.
        assertEquals("ssh://me@lab.example", app.addedRemoteOffer)

        // An address already saved adds nothing and offers nothing new.
        assertEquals("Lab", settings.addRemote("Again", "ssh://me@lab.example", SshRouteDraft()))
        assertEquals("ssh://me@lab.example", settings.addedOffer)

        // The latest one is offered.
        assertNull(settings.addRemote("Edge", "ssh://me@edge.example", SshRouteDraft()))
        assertEquals("ssh://me@edge.example", settings.addedOffer)
    }

    @Test fun theOfferIsTakenOrGoesWithItsRemote() {
        val settings = settingsHost()
        settings.addRemote("Lab", "ssh://me@lab.example", SshRouteDraft())
        settings.clearAddedOffer()
        assertNull(settings.addedOffer)

        settings.addRemote("Lab2", "ssh://me@lab2.example", SshRouteDraft())
        val other = app.saved.first { it.url == "ssh://me@lab2.example" }
        // Another remote's removal leaves it.
        settings.addRemote("Edge", "ssh://me@edge.example", SshRouteDraft())
        app.removeRemote(other.id)
        assertEquals("ssh://me@edge.example", settings.addedOffer)
        app.removeRemote(app.saved.first { it.url == "ssh://me@edge.example" }.id)
        assertNull(settings.addedOffer)
    }
}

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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The offer of an added ssh remote's details (#922) is the app's, kept while the connection screen of that remote takes the
 * settings' place. It is of one remote, by its id, and of the opening of the settings that added it. Add Remote in Settings
 * makes it: every remote saved there replaces it (an ssh login with its own, any other address with none), an address already
 * saved leaves it, and it is gone when it is taken or when its remote is removed.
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

    private fun offerOf(url: String) = app.addedRemoteOffer?.let { offer -> app.saved.first { it.id == offer.remoteId }.url == url }

    @Test fun addingAnSshRemoteInSettingsOffersItByItsIdAndTheOpeningItWasAddedIn() {
        val settings = settingsHost()
        assertNull(settings.addRemote("Lab", "ssh://me@lab.example", SshRouteDraft(), opening = 7))
        val lab = app.saved.first { it.url == "ssh://me@lab.example" }
        assertEquals(lab.id, settings.addedOffer?.remoteId)
        assertEquals(7, settings.addedOffer?.opening)
        // The app keeps it: the same value is there for settings that are made again after the connection screen.
        assertSame(settings.addedOffer, app.addedRemoteOffer)

        // An address already saved adds nothing and leaves the offer as it is.
        assertEquals("Lab", settings.addRemote("Again", "ssh://me@lab.example", SshRouteDraft(), opening = 9))
        assertEquals(lab.id, settings.addedOffer?.remoteId)
        assertEquals(7, settings.addedOffer?.opening)

        // The latest one is offered.
        assertNull(settings.addRemote("Edge", "ssh://me@edge.example", SshRouteDraft(), opening = 9))
        assertEquals(true, offerOf("ssh://me@edge.example"))
        assertEquals(9, settings.addedOffer?.opening)
    }

    @Test fun aRemoteThatIsNoSshLoginAddedAfterAnSshOneTakesTheOldOfferAway() {
        val settings = settingsHost()
        assertNull(settings.addRemote("Web", "https://web.example", SshRouteDraft(), opening = 1))
        assertNull(settings.addedOffer)

        assertNull(settings.addRemote("Lab", "ssh://me@lab.example", SshRouteDraft(), opening = 1))
        assertNotNull(settings.addedOffer)
        // The offer was never taken: the next remote added is the one the connection screen is about, and Lab's details are not offered after it.
        assertNull(settings.addRemote("Other", "https://other.example", SshRouteDraft(), opening = 1))
        assertNull(settings.addedOffer)
    }

    @Test fun theOfferIsTakenOrGoesWithItsRemote() {
        val settings = settingsHost()
        settings.addRemote("Lab", "ssh://me@lab.example", SshRouteDraft(), opening = 1)
        settings.clearAddedOffer()
        assertNull(settings.addedOffer)

        settings.addRemote("Lab2", "ssh://me@lab2.example", SshRouteDraft(), opening = 1)
        val other = app.saved.first { it.url == "ssh://me@lab2.example" }
        // Another remote's removal leaves it.
        settings.addRemote("Edge", "ssh://me@edge.example", SshRouteDraft(), opening = 1)
        app.removeRemote(other.id)
        assertEquals(true, offerOf("ssh://me@edge.example"))
        app.removeRemote(app.saved.first { it.url == "ssh://me@edge.example" }.id)
        assertNull(settings.addedOffer)
    }

    @Test fun theOfferFollowsItsRemotesIdAndNotAnAddressAddedAgainAfterItWasRemoved() {
        val settings = settingsHost()
        settings.addRemote("Lab", "ssh://me@lab.example", SshRouteDraft(), opening = 1)
        val first = app.saved.first { it.url == "ssh://me@lab.example" }
        app.removeRemote(first.id)
        // Saved again from the start screen, not through Settings: the old offer is gone and does not find the new remote by its address.
        app.addRemote("Lab", "ssh://me@lab.example")
        assertNull(settings.addedOffer)
    }
}

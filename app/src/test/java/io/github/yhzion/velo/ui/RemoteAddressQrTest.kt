package io.github.yhzion.velo.ui

import android.app.Application
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Rex's App Store code and a pairing link are refused with a sentence that says where the address code is (#659).
 * What a code holds is the core's rule (`native/src/net/QrCode.zig`, tested by `zig build test`); [ShadowVeloCore]
 * answers it here from that rule's own rows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RemoteAddressQrTest {
    private val appStore = "https://apps.apple.com/kr/app/rex-by-superlogical/id6813649254"
    private val pairing = "rex://pair?a=rxAQEgNyZXgtcmVsYXktYS5leGFtcGxlLmNvbTo0NDM&n=studio&t=Xq3vR8pL2mN0aB7cD4eF"
    private val appStoreSentence =
        "This is Rex's App Store code. To add this computer, open `rex server tailscale pair` on it and scan that code."
    private val pairingSentence = "Velo cannot pair with this code yet. Use the address code from `rex server tailscale pair`."

    @Test fun theAppStoreCodeSaysWhereTheAddressCodeIs() {
        for (code in listOf(appStore, "https://itunes.apple.com/app/id6813649254")) {
            val scanned = RemoteAddressInput("old.example.net").scan(listOf(code))
            assertNull(code, scanned.acceptedUrl)
            assertEquals(code, appStoreSentence, scanned.problem)
            assertEquals("old.example.net", scanned.text)
        }
    }

    @Test fun aPairingLinkSaysVeloCannotPairWithIt() {
        val scanned = RemoteAddressInput().scan(listOf(pairing))
        assertNull(scanned.acceptedUrl)
        assertEquals(pairingSentence, scanned.problem)
    }

    @Test fun anAddressInTheSameFrameWinsOverBoth() {
        val scanned = RemoteAddressInput().scan(listOf("rex://pair?a=x&n=studio&t=y", "https://apps.apple.com/app/id6813649254", "https://studio.tailnet-1234.ts.net"))
        assertEquals("https://studio.tailnet-1234.ts.net", scanned.acceptedUrl)
        assertNull(scanned.problem)
    }

    @Test fun withoutAnAddressThePairingLinkWinsAndEitherWinsOverOtherText() {
        assertEquals(pairingSentence, RemoteAddressInput().scan(listOf(appStore, "rex://pair?a=x&n=studio&t=y")).problem)
        assertEquals(appStoreSentence, RemoteAddressInput().scan(listOf("Just some text", appStore)).problem)
    }

    @Test fun theFirstRunScreenSavesNothingForTheTwoRefusedCodes() {
        val saved = mutableListOf<String>()
        for (code in listOf(appStore, pairing)) {
            val field = scanAndSave(RemoteAddressInput(), listOf(code), saved::add)
            assertNull(code, field.acceptedUrl)
        }
        assertEquals(emptyList<String>(), saved)
        // The code of `rex server tailscale pair` is saved as today.
        val field = scanAndSave(RemoteAddressInput(), listOf("https://studio.tailnet-1234.ts.net"), saved::add)
        assertEquals(listOf("https://studio.tailnet-1234.ts.net"), saved)
        assertNull(field.problem)
    }
}

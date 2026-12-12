package io.github.yhzion.velo.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a scan leaves in Add Remote… (#922): a refusal's sentence stays under the address while the dialog is open, and the draft the
 * settings keep (H1) does not show it again when the dialog is closed and opened once more. A result that comes after the dialog was
 * closed, cleared, opened again or given another draft, even before it has left the composition, is not put in the draft.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class AddRemoteScanRefusalTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val refused = "Scan a QR code that holds an HTTPS address"
    private val address = "https://studio.tailnet-1234.ts.net"
    private val sock = listOf("/tmp/rex.sock")

    /** What the camera's scanner was given to report to, as the dialog last composed it. */
    private var report: ((List<String>) -> Unit)? = null
    private var shown by mutableStateOf<AddRemoteDraft?>(null)

    /** The camera's permission question, which the person answers yes to. */
    private val allowsTheCamera = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                dispatchResult(requestCode, true)
            }
        }
    }

    private fun show(draft: AddRemoteDraft) {
        shown = draft
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides allowsTheCamera) {
                VeloTheme(UiSize.Medium) {
                    val now = shown!!
                    if (now.open) AddRemoteDialog(add = { _, _, _ -> null }, onDismiss = { now.open = false }, saved = emptyList(), draft = now,
                        scanner = { _, onCodes -> SideEffect { report = onCodes } })
                }
            }
        }
    }

    /** The QR button, with a camera and, unless [asked], its permission: the scanner stands in the dialog until it reports. */
    private fun startScan(asked: Boolean = false) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        if (!asked) shadowOf(context).grantPermissions(Manifest.permission.CAMERA)
        report = null
        compose.onNodeWithTag("add-remote-scan-qr").performClick()
        compose.waitForIdle()
        assertNotNull("the scanner did not start", report)
    }

    private fun refusalShown() = compose.onAllNodesWithText(refused).fetchSemanticsNodes().isNotEmpty()

    @Test fun aRefusedScanIsNotShownAgainWhenTheDialogIsClosedWithNothingTypedAndOpenedOnceMore() {
        val draft = AddRemoteDraft()
        show(draft)
        compose.runOnIdle { draft.open = true }
        compose.waitForIdle()
        compose.runOnIdle { draft.typed = draft.typed.scan(listOf("/tmp/rex.sock")) }
        compose.waitForIdle()
        assertEquals(true, refusalShown())

        // Nothing was typed: Cancel closes at once, and the draft the settings keep forgets the refusal.
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(false, draft.open)
        compose.runOnIdle { draft.open = true }
        compose.waitForIdle()
        assertEquals(false, refusalShown())
        assertNull(draft.typed.problem)
    }

    @Test fun whatWasTypedBeyondTheOpeningIsKeptWhenTheDialogIsLeftAndAsksFirst() {
        val draft = AddRemoteDraft()
        show(draft)
        compose.runOnIdle { draft.open = true; draft.name = "Lab" }
        compose.waitForIdle()
        compose.runOnIdle { draft.typed = draft.typed.scan(listOf("/tmp/rex.sock")) }
        compose.waitForIdle()
        // Typed beyond the opening: Cancel asks, and the draft stays as it is until the question is answered.
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(true, draft.open)
        assertEquals("Lab", draft.name)
        assertEquals(true, refusalShown())
    }

    @Test fun aScanThatEndsWhileTheDialogIsOpenFillsTheAddressOrSaysWhyNot() {
        val draft = AddRemoteDraft()
        show(draft)
        compose.runOnIdle { draft.open = true }
        compose.waitForIdle()
        startScan()
        compose.runOnUiThread { report!!(listOf(address)) }
        compose.waitForIdle()
        assertEquals(address, draft.typed.text)
        assertNull(draft.typed.problem)

        startScan()
        compose.runOnUiThread { report!!(sock) }
        compose.waitForIdle()
        assertEquals(true, refusalShown())
    }

    @Test fun aScanThatEndsAfterTheDialogWasClosedWithNothingTypedIsNotKept() {
        val draft = AddRemoteDraft()
        show(draft)
        compose.runOnIdle { draft.open = true }
        compose.waitForIdle()
        startScan()
        val late = report!!

        // Cancel closes; the result arrives in the same frame, before the dialog has left the composition.
        compose.runOnUiThread {
            draft.open = false
            draft.closed()
            late(listOf(address))
        }
        compose.waitForIdle()
        assertEquals("", draft.typed.text)
        compose.runOnIdle { draft.open = true }
        compose.waitForIdle()
        assertEquals("", draft.typed.text)
        assertFalse(draft.dirty)
    }

    @Test fun aRefusalThatEndsAfterTheDialogWasClosedIsNotShownInTheNextOpening() {
        val draft = AddRemoteDraft()
        show(draft)
        compose.runOnIdle { draft.open = true }
        compose.waitForIdle()
        startScan()
        val late = report!!
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(false, draft.open)

        // Even after the dialog has left the composition a result of it that is still on its way is dropped.
        compose.runOnUiThread { late(sock) }
        compose.runOnIdle { draft.open = true }
        compose.waitForIdle()
        assertEquals(false, refusalShown())
        assertNull(draft.typed.problem)
    }

    @Test fun aScanThatEndsAfterDiscardingTheDraftIsNotKept() {
        val draft = AddRemoteDraft()
        show(draft)
        compose.runOnIdle { draft.open = true; draft.name = "Lab" }
        compose.waitForIdle()
        startScan()
        val late = report!!
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Discard").performClick()
        compose.waitForIdle()
        assertEquals(false, draft.open)

        compose.runOnUiThread { late(listOf(address)) }
        compose.waitForIdle()
        assertEquals("", draft.typed.text)
        assertEquals("", draft.name)
        assertFalse(draft.dirty)
    }

    @Test fun aScanOfAnEarlierOpeningDoesNotFillTheOpeningThatCameAfterIt() {
        val draft = AddRemoteDraft()
        show(draft)
        compose.runOnIdle { draft.open = true }
        compose.waitForIdle()
        startScan()
        val old = report!!
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        compose.runOnIdle { draft.open = true }
        compose.waitForIdle()

        // The new opening is composed and has its own scan; the old one's result is dropped, the new one's is kept.
        startScan()
        val now = report!!
        compose.runOnUiThread { old(listOf(address)) }
        compose.waitForIdle()
        assertEquals("", draft.typed.text)
        compose.runOnUiThread { now(listOf(address)) }
        compose.waitForIdle()
        assertEquals(address, draft.typed.text)
    }

    @Test fun aScanDoesNotFillAnotherDraftTheDialogIsGivenWhileItRuns() {
        val first = AddRemoteDraft()
        val second = AddRemoteDraft().apply { open = true }
        show(first)
        compose.runOnIdle { first.open = true }
        compose.waitForIdle()
        startScan()

        // The dialog now holds the second draft; what the scan started for the first is not its.
        compose.runOnUiThread { shown = second }
        compose.waitForIdle()
        val late = report!!
        compose.runOnUiThread { late(listOf(address)) }
        compose.waitForIdle()
        assertEquals("", second.typed.text)
        assertEquals("", first.typed.text)
    }

    @Test fun aTokenIsOnlyOfTheDraftAndTheMomentItWasTakenIn() {
        val draft = AddRemoteDraft()
        val taken = draft.scanToken
        assertTrue(draft.acceptsScan(taken))
        assertFalse(draft.acceptsScan(null))
        assertFalse(AddRemoteDraft().acceptsScan(taken))
        draft.open = true
        assertFalse(draft.acceptsScan(taken))
        val opened = draft.scanToken
        draft.closed()
        assertFalse(draft.acceptsScan(opened))
        val again = draft.scanToken
        draft.clear()
        assertFalse(draft.acceptsScan(again))
        assertSame(draft.scanToken, draft.scanToken)
    }

    @Test fun aScanStartedByTheCamerasPermissionAnswerEndsWithTheDialogToo() {
        val draft = AddRemoteDraft()
        show(draft)
        compose.runOnIdle { draft.open = true }
        compose.waitForIdle()
        startScan(asked = true)
        val late = report!!
        compose.runOnUiThread { late(listOf(address)) }
        compose.waitForIdle()
        assertEquals(address, draft.typed.text)

        compose.runOnIdle { draft.clear() }
        startScan(asked = true)
        val stale = report!!
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        compose.runOnUiThread { stale(listOf(address)) }
        compose.waitForIdle()
        assertEquals("", draft.typed.text)
    }
}

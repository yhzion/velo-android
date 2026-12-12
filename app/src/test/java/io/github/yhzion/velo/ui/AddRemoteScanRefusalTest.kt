package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a scan the core refuses leaves in Add Remote… (#922): its sentence stays under the address while the dialog is open, and the
 * draft the settings keep (H1) does not show it again when the dialog is closed and opened once more.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class AddRemoteScanRefusalTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val refused = "Scan a QR code that holds an HTTPS address"

    private fun show(draft: AddRemoteDraft) = compose.setContent {
        VeloTheme(UiSize.Medium) {
            if (draft.open) AddRemoteDialog(add = { _, _, _ -> null }, onDismiss = { draft.open = false }, saved = emptyList(), draft = draft)
        }
    }

    private fun shown() = compose.onAllNodesWithText(refused).fetchSemanticsNodes().isNotEmpty()

    @Test fun aRefusedScanIsNotShownAgainWhenTheDialogIsClosedWithNothingTypedAndOpenedOnceMore() {
        val draft = AddRemoteDraft()
        show(draft)
        compose.runOnIdle { draft.open = true }
        compose.waitForIdle()
        compose.runOnIdle { draft.typed = draft.typed.scan(listOf("/tmp/rex.sock")) }
        compose.waitForIdle()
        assertEquals(true, shown())

        // Nothing was typed: Cancel closes at once, and the draft the settings keep forgets the refusal.
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(false, draft.open)
        compose.runOnIdle { draft.open = true }
        compose.waitForIdle()
        assertEquals(false, shown())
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
        assertEquals(true, shown())
    }
}

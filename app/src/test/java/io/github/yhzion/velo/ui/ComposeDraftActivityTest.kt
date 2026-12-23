package io.github.yhzion.velo.ui

import android.content.Intent
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import io.github.yhzion.velo.ShadowEndPullNative
import io.github.yhzion.velo.fidelity.ComposerSend
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * An open Compose when Android makes the activity again (#1312), as it does for a new system font size: the draft, its
 * files and a file still being chosen or read are there in the new one, for the same pane.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w475dp-h751dp-420dpi", shadows = [ShadowVeloCore::class, ShadowEndPullNative::class],
    instrumentedPackages = [CorePackage])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposeDraftActivityTest : RecreatedWorkspace() {
    private fun openCompose(text: String) {
        compose.onNodeWithTag("rail-pane-menu").performClick()
        settle()
        compose.onNodeWithText("Compose…").performScrollTo().performClick()
        settle()
        compose.onNode(hasSetTextAction()).performTextInput(text)
    }

    private fun askForAFile(): Intent {
        compose.onNodeWithText("Attach…").performScrollTo().performClick()
        compose.onNodeWithText("File…").performClick()
        compose.waitForIdle()
        return asked()
    }

    @Test fun theDraftAndItsFileAreThereInTheNewActivityAndGoToTheSamePane() {
        provide(ByteArrayInputStream("notes".toByteArray()))
        openCompose("look at this")
        answer(askForAFile())
        waitFor("notes.txt")
        makeAgain()
        compose.onNode(hasSetTextAction() and hasText("look at this")).assertExists()
        compose.onNodeWithContentDescription("Attachment notes.txt").assertExists()
        // What is typed next goes on where the draft ended. That the field has the focus by itself shows only on a device.
        compose.onNode(hasSetTextAction()).performTextInput(", please")
        compose.onNodeWithText("Send").assertIsEnabled().performClick()
        compose.waitUntil(10_000) { ShadowVeloCore.composerSends.isNotEmpty() }
        assertEquals(ComposerSend("pane", "look at this, please", listOf("notes.txt"), submit = false), ShadowVeloCore.composerSends.single())
    }

    @Test fun aFileChosenAfterTheActivityWasMadeAgainIsAttached() {
        provide(ByteArrayInputStream("notes".toByteArray()))
        openCompose("look at this")
        val asked = askForAFile()
        makeAgain()
        compose.onNodeWithText("Send").assertIsNotEnabled()
        answer(asked)
        waitFor("notes.txt")
        compose.onNodeWithText("Send").assertIsEnabled()
    }

    @Test fun aFileReadWhileTheActivityIsMadeAgainIsAttached() {
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        provide(heldRead(entered, release))
        openCompose("look at this")
        answer(askForAFile())
        assertEquals(true, entered.await(10, TimeUnit.SECONDS))
        makeAgain()
        compose.onNodeWithText("Send").assertIsNotEnabled()
        release.countDown()
        waitFor("notes.txt")
        compose.onNodeWithText("Send").assertIsEnabled()
    }

    @Test fun aDraftWhosePaneWentMeanwhileCannotBeSentAndCanBeCopied() {
        openCompose("look at this")
        scenario.recreate()
        conn.publish(state("another"))
        settle()
        compose.onNodeWithText("Send").assertDoesNotExist()
        compose.onNodeWithText("Copy draft").assertExists()
        assertEquals(emptyList<ComposerSend>(), ShadowVeloCore.composerSends)
    }

    @Test fun aLaunchStillWaitsBehindTheDraftInTheNewActivity() {
        openCompose("look at this")
        makeAgain()
        launches.open("token")
        assertNull(launches.token)
        assertEquals("token", launches.pending)
    }

    @Test fun aDraftGoesWithTheWorkspaceThatShowedItWhileTheActivityStays() {
        openCompose("look at this")
        workspaceShown = false
        settle()
        assertNull(app.composing)
        workspaceShown = true
        settle()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test fun aClosedDraftDoesNotComeBack() {
        openCompose("look at this")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Discard").performClick()
        settle()
        assertNull(app.composing)
        makeAgain()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }
}

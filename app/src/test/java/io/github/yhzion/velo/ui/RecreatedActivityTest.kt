package io.github.yhzion.velo.ui

import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import io.github.yhzion.velo.ShadowEndPullNative
import io.github.yhzion.velo.fidelity.ComposerSend
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What else is open when Android makes the activity again (#1359): the pane Insert File… was chosen for, a Rex Blocks page
 * with what was typed and picked in it, and the list and the run of Upload to Shell Folder….
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w475dp-h751dp-420dpi", shadows = [ShadowVeloCore::class, ShadowEndPullNative::class],
    instrumentedPackages = [CorePackage])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecreatedActivityTest : RecreatedWorkspace() {
    @Before fun answers() {
        ShadowVeloCore.rexReply = { _, request -> if (request.contains("catalog")) """{"send":true,"receive":true}""" else """{"status":"saved"}""" }
        conn.publish(state("pane").copy(canUploadToShellFolder = true))
        settle()
    }

    @After fun reset() {
        ShadowVeloCore.resetRex()
        ShadowVeloCore.resetShellUploads()
    }

    private fun openPage(page: String) {
        palette("Rex Blocks…")
        waitFor(page)
        compose.onNodeWithText(page).performScrollTo().performClick()
        settle()
    }

    private fun openUpload(): Intent {
        palette("Upload to Shell Folder…")
        compose.onNodeWithText("Add Files…").performClick()
        compose.waitForIdle()
        return asked()
    }

    @Test fun aFilePickedForInsertFileGoesToThePaneItWasChosenFor() {
        provide(ByteArrayInputStream("notes".toByteArray()))
        palette("Insert File…")
        val asked = asked()
        makeAgain()
        answer(asked)
        compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); ShadowVeloCore.composerSends.isNotEmpty() }
        assertEquals(ComposerSend("pane", "", listOf("notes.txt"), submit = false), ShadowVeloCore.composerSends.single())
    }

    @Test fun aRexBlocksPageKeepsWhatWasTypedAndTakesTheFilePicked() {
        provide(ByteArrayInputStream("notes".toByteArray()))
        openPage("Send to Remote…")
        compose.onNode(hasSetTextAction()).performTextInput("/tmp")
        compose.onNodeWithText("Choose file…").performClick()
        compose.waitForIdle()
        val asked = asked()
        makeAgain()
        answer(asked)
        waitFor("notes.txt · 1 items")
        waitFor("Destination: /tmp/notes.txt")
    }

    @Test fun aFileReadForARexBlocksPageWhileTheActivityIsMadeAgainIsThere() {
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        provide(heldRead(entered, release))
        openPage("Send to Remote…")
        compose.onNodeWithText("Choose file…").performClick()
        compose.waitForIdle()
        answer(asked())
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        makeAgain()
        release.countDown()
        waitFor("notes.txt · 1 items")
    }

    @Test fun aReceivedArchiveIsSavedWhereThePickerSaysAndGoesWithThePage() {
        val saved = ByteArrayOutputStream()
        shadowOf(RuntimeEnvironment.getApplication().contentResolver).registerOutputStream(file, saved)
        provide(ByteArrayInputStream(ByteArray(0)))
        openPage("Save to This Device…")
        compose.onNode(hasSetTextAction()).performTextInput("/tmp/notes.txt")
        compose.onNodeWithText("Receive").performClick()
        waitFor("Choose where to save")
        assertEquals(1, archives())
        compose.onNodeWithText("Save as…").performClick()
        compose.waitForIdle()
        val asked = asked()
        makeAgain()
        assertEquals("the archive is still there to save", 1, archives())
        answer(asked)
        waitFor("Saved the archive.")
        assertEquals(0, archives())
    }

    @Test fun anArchiveNotSavedYetIsDeletedAsThePageCloses() {
        openPage("Save to This Device…")
        compose.onNode(hasSetTextAction()).performTextInput("/tmp/notes.txt")
        compose.onNodeWithText("Receive").performClick()
        waitFor("Choose where to save")
        makeAgain()
        compose.onNodeWithText("Back").performClick()
        settle()
        assertEquals(0, archives())
    }

    /** How many archives received wait in the app's cache. */
    private fun archives() = RuntimeEnvironment.getApplication().cacheDir.listFiles { file -> file.name.startsWith("rex-") }.orEmpty().size

    @Test fun aClosedRexBlocksPageDoesNotComeBack() {
        openPage("Send to Remote…")
        compose.onNodeWithText("Back").performClick()
        settle()
        makeAgain()
        // The list of pages was open, not the page that was left.
        compose.onNodeWithText("Choose file…").assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        settle()
        makeAgain()
        compose.onNodeWithText("Send to Remote…").assertDoesNotExist()
    }

    @Test fun theUploadListTakesTheFilesPickedMeanwhile() {
        provide(ByteArrayInputStream("notes".toByteArray()))
        val first = openUpload()
        answer(first)
        waitForRow("Waiting")
        compose.onNodeWithText("Add Files…").performClick()
        compose.waitForIdle()
        val asked = asked()
        makeAgain()
        waitForRow("Waiting")
        answer(asked)
        waitFor("Upload 2 items")
    }

    @Test fun aRunGoesOnWhileTheActivityIsMadeAgain() {
        provide(ByteArrayInputStream("notes".toByteArray()))
        val hold = CountDownLatch(1)
        ShadowVeloCore.shellUploadToken = 5L
        ShadowVeloCore.shellUploadHold = hold
        answer(openUpload())
        waitForRow("Waiting")
        compose.onNodeWithText("Upload 1 item").performClick()
        compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); ShadowVeloCore.shellUploads.isNotEmpty() }
        makeAgain()
        assertEquals(emptyList<Long>(), ShadowVeloCore.shellUploadCancels)
        compose.onNodeWithText("Cancel All").assertExists()
        hold.countDown()
        waitForRow("/tmp/notes.txt")
        assertEquals(listOf("notes.txt"), ShadowVeloCore.shellUploads)
    }

    @Test fun aLaunchStillWaitsBehindTheUploadInTheNewActivity() {
        openUpload()
        makeAgain()
        launches.open("token")
        assertNull(launches.token)
        assertEquals("token", launches.pending)
        compose.onNodeWithText("Close").performClick()
        settle()
        assertNull(app.shellUploading)
        assertEquals("token", launches.token)
    }

    @Test fun theUploadGoesWithTheWorkspaceThatShowedItWhileTheActivityStays() {
        openUpload()
        workspaceShown = false
        settle()
        assertNull(app.shellUploading)
    }

    private fun waitForRow(status: String) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodes(hasContentDescription("notes.txt, $status")).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
}

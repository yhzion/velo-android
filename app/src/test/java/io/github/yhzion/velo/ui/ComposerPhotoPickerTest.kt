package io.github.yhzion.velo.ui

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import java.io.InputStream
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivity
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.util.ReflectionHelpers

/**
 * The photo library of Compose (#1057): the system photo picker, and where a device has none the
 * document picker AndroidX falls back to. A picked photo is a row of its own while it is read, and
 * Send stays off until it is in or the failed attachment is removed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class ComposerPhotoPickerTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /** Android 11 without the photo-picker extension. Exercise the real AndroidX contract. */
    private class DocumentPhotoFallback : ActivityResultContracts.PickVisualMedia() {
        override fun createIntent(context: Context, input: PickVisualMediaRequest): Intent {
            val sdk = Build.VERSION.SDK_INT
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 30)
            try {
                return super.createIntent(context, input)
            } finally {
                ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
            }
        }
    }

    private val photo = Uri.parse("content://test.photos/document/photo")
    private val resolver get() = RuntimeEnvironment.getApplication().contentResolver

    @Before fun nameThePhoto() {
        ShadowContentResolver.registerProviderInternal("test.photos", NamedDocument("photo.png"))
    }

    private fun show(picker: ActivityResultContract<PickVisualMediaRequest, Uri?>) = compose.setContent {
        val state = UiState(status = "connected", server = "studio-mac", session = "session:dev", window = "build", focused = "block:build",
            windows = listOf(WindowInfo("build", layout = LayoutNode(block = "block:build"))))
        val conn = rememberFakeConnection(state)
        val target = remember(conn) { ComposerTarget(conn, "session:dev", "block:build", 1L, "studio-mac · build") }
        val layer = remember { OverlayLayer() }
        VeloTheme(UiSize.Medium) {
            OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                ComposerDialog(target, notificationPending = false, isCurrent = { true }, onClose = {}, photoPicker = picker)
            }
        }
    }

    /** A photo that reads nothing until [release] opens. */
    private fun heldPhoto(release: CountDownLatch, entered: CountDownLatch? = null, interrupted: CountDownLatch? = null) =
        shadowOf(resolver).registerInputStream(photo, object : InputStream() {
        val bytes = "photo".toByteArray()
        var at = 0
        override fun read(): Int {
            entered?.countDown()
            try {
                release.await(30, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                interrupted?.countDown()
                throw e
            }
            return if (at < bytes.size) bytes[at++].toInt() else -1
        }
    })

    /** Taps Attach… and Photo Library…, and answers the picker with [uri]. What the picker was asked is returned. */
    private fun pick(uri: Uri?): ShadowActivity.IntentForResult {
        compose.onNodeWithText("Attach…").performClick()
        compose.onNodeWithText("Photo Library…").performClick()
        var asked: ShadowActivity.IntentForResult? = null
        compose.runOnIdle {
            val activity = shadowOf(compose.activity)
            val started = activity.nextStartedActivityForResult
            activity.receiveResult(started.intent, if (uri != null) Activity.RESULT_OK else Activity.RESULT_CANCELED, Intent().setData(uri))
            asked = started
        }
        return asked!!
    }
    private fun loading() = compose.onAllNodesWithContentDescription("Loading", substring = true)

    @Test fun thePhotoLibraryIsTheSystemPhotoPickerAndACanceledPickLoadsNothing() {
        show(ActivityResultContracts.PickVisualMedia())
        compose.onNode(hasSetTextAction()).performTextInput("hello")
        assertEquals(MediaStore.ACTION_PICK_IMAGES, pick(uri = null).intent.action)
        loading().assertCountEquals(0)
        compose.onNodeWithText("Send").assertIsEnabled()
    }

    @Test fun theDocumentFallbackLoadsItsContentUriAndSendStaysOffUntilItIsIn() {
        val release = CountDownLatch(1)
        heldPhoto(release)
        show(DocumentPhotoFallback())
        compose.onNode(hasSetTextAction()).performTextInput("hello")
        compose.onNodeWithText("Send").assertIsEnabled()
        val asked = pick(photo)
        // The fallback is the document picker, for images.
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, asked.intent.action)
        assertEquals("image/*", asked.intent.type)
        // A picked photo is a row of its own from the first moment, and Send waits for it.
        compose.waitUntil(5_000) { loading().fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Send").assertIsNotEnabled()
        compose.onNodeWithText("Attach…").assertIsNotEnabled()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Loading photo.png…").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Send").assertIsNotEnabled()
        release.countDown()
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Attachment photo.png").fetchSemanticsNodes().isNotEmpty() }
        loading().assertCountEquals(0)
        compose.onNodeWithText("Send").assertIsEnabled()
        compose.onNodeWithText("Attach…").assertIsEnabled()
    }

    @Test fun aReadThatNeverReturnsEndsAtTheLimitAndSendIsHadBackOnceItIsRemoved() {
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        heldPhoto(release, entered, interrupted)
        show(DocumentPhotoFallback())
        compose.onNode(hasSetTextAction()).performTextInput("hello")
        pick(photo)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Loading photo.png…").fetchSemanticsNodes().isNotEmpty() }
        try {
            assertTrue("the provider started reading", entered.await(5, TimeUnit.SECONDS))
            compose.runOnIdle { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(READ_LIMIT_MS + 1)) }
            assertTrue("the provider worker was interrupted", interrupted.await(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
        }
        loading().assertCountEquals(0)
        compose.onNodeWithText("Could not read the file.").assertIsDisplayed()
        // The failed load keeps Send off until it is taken away.
        compose.onNodeWithText("Send").assertIsNotEnabled()
        pick(uri = null)
        compose.onNodeWithText("Could not read the file.").assertIsDisplayed()
        compose.onNodeWithText("Send").assertIsNotEnabled()
        compose.onNodeWithText("Attach…").assertIsEnabled().performClick()
        compose.onNodeWithText("Remove").performClick()
        compose.onNodeWithText("Send").assertIsEnabled()
        compose.onAllNodesWithContentDescription("Attachment photo.png").assertCountEquals(0)
    }
}

/** A provider that names its one document and says nothing of its size. */
internal class NamedDocument(private val name: String) : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "image/png"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
        MatrixCursor(projection!!).apply { addRow(projection.map { if (it == OpenableColumns.DISPLAY_NAME) name else null }.toTypedArray()) }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

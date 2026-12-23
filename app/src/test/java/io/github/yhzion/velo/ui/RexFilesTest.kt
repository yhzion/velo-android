package io.github.yhzion.velo.ui

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.VeloTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

/**
 * The documents of the Rex file transfer (#1244): which remote path one receive may name, what a
 * save writes and what it takes back when its provider dies or the save is interrupted, and what
 * the panels keep of a picker's answer, a replacement approval, or a receive whose screen went
 * away before its answer came.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RexFilesTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /** A documents provider: it names the one document a picker returns, says how many bytes a document
     * holds where a test gave its size, records what is deleted of it, and offers no output stream of
     * its own (a save's stream is registered on the resolver). */
    private class Docs(private val name: String) : ContentProvider() {
        val deleted = mutableListOf<Uri>()

        /** The size each document reports, where a test gave one. One it did not is not said. */
        val sizes = mutableMapOf<Uri, Long>()

        /** Where a test asks for it, the columns come in this provider's own order, whatever was asked for. */
        var ownOrder = false

        /** The thread this provider last answered a query on: a save's work is not the main thread's. */
        @Volatile
        var queriedOn: Thread? = null
        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val columns = if (ownOrder) arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE) else projection!!
            queriedOn = Thread.currentThread()
            return MatrixCursor(columns).apply {
                addRow(
                    columns.map<String, Any?> {
                        when (it) {
                            OpenableColumns.DISPLAY_NAME -> name
                            OpenableColumns.SIZE -> sizes[uri]
                            else -> null
                        }
                    }.toTypedArray()
                )
            }
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        /** A storage provider refuses a plain delete: a document goes only by its provider's own call. */
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            throw UnsupportedOperationException("a document is deleted by its provider's own call")

        /** That call, as `DocumentsContract.deleteDocument` makes it. */
        @Suppress("DEPRECATION")
        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            check(method == "android:deleteDocument") { method }
            deleted += extras?.getParcelable<Uri>("uri") ?: return null
            return Bundle().apply { putBoolean("result", true) }
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int = 0

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? =
            throw FileNotFoundException("no files of mine")
    }

    /** What the provider took of the archive, until [dieAfter] bytes, when its process dies. */
    private class ProviderOutput(private val dieAfter: Int = Int.MAX_VALUE) : OutputStream() {
        val taken = ByteArrayOutputStream()
        override fun write(b: Int) = write(byteArrayOf(b.toByte()))
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (taken.size() >= dieAfter) throw RuntimeException("the provider's process died")
            taken.write(b, off, len)
        }
    }

    /** A document that reads nothing until [release], then gives [bytes]. */
    private class Held(
        private val bytes: ByteArray,
        private val entered: CountDownLatch,
        private val release: CountDownLatch
    ) : InputStream() {
        private var at = 0
        override fun read(): Int {
            entered.countDown()
            release.await()
            return if (at < bytes.size) bytes[at++].toInt() and 0xff else -1
        }
    }

    /** A document whose provider dies at its first byte. */
    private object Dead : InputStream() {
        override fun read(): Int = throw IllegalStateException("the provider's process died")
    }

    private val context get() = RuntimeEnvironment.getApplication()
    private val resolver get() = context.contentResolver
    private val picked = Uri.parse("content://test.docs/notes.txt")
    private val saved = Uri.parse("content://test.docs/out")
    private val temps = mutableListOf<File>()
    private var active = true

    /** Whether the panels are composed: a test stops showing them as the workspace does. */
    private val shown = mutableStateOf(true)
    private lateinit var docs: Docs

    /** The colours the pages draw a field's text in: those of the overlay surface a dialog gives its content, read where the panels are composed. */
    private var onGlass = Color.Unspecified
    private var disabled = Color.Unspecified

    /** Where the text begins inside the field's pill, in px. */
    private var insetPx = 0

    @Before
    fun register() {
        docs = Docs("notes.txt")
        docs.attachInfo(context, android.content.pm.ProviderInfo().apply { authority = "test.docs" })
        ShadowContentResolver.registerProviderInternal("test.docs", docs)
    }

    @After
    fun reset() {
        ShadowVeloCore.resetRex()
        temps.forEach { it.delete() }
    }

    /** An archive of [size] bytes, as a receive would leave it in the cache. */
    private fun archive(size: Int = 70_000): File = File.createTempFile("rex-", ".tar").apply {
        temps += this
        outputStream().use { it.write(ByteArray(size) { (it % 251).toByte() }) }
    }

    /** The caption drawn above a field's input: its label, or the reason in the label's place. It is drawn text
     *  only, so tests find it by its tag. */
    private fun caption(tag: String) = compose.onNode(
        SemanticsMatcher("the caption of $tag") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("$tag-caption:") == true
        },
        useUnmergedTree = true,
    )

    /** Whether the caption above a field's input is drawn in the red, read from the caption's own box. */
    private fun redAboveInput(tag: String): Boolean {
        val image = caption(tag).captureToImage()
        val px = image.toPixelMap()
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val c = px[x, y]
            if (c.red - c.green > 0.15f) return true
        }
        return false
    }

    @Test
    fun aReceivePathWhoseStepsResolveSomewhereElseIsRefusedHoweverSafeItsNameIs() {
        for (path in listOf(
            "/dir/../file.txt", "/dir/./file.txt", "/a/./b/c", "/a/b/../c", "/..", "/./x", "~/a/../b", "~/./x",
            "/dir/*/file.txt", "/dir?\n/file.txt"
        )) {
            assertFalse(path, receivePath(path))
        }
        assertTrue(receivePath("/reports/2026.txt"))
        assertTrue(receivePath("~/.config/notes"))
    }

    @Test
    fun aSaveWritesTheWholeArchiveAndAsksNothingElseOfTheProvider() {
        val file = archive()
        val out = ProviderOutput()
        shadowOf(resolver).registerOutputStream(saved, out)
        var checks = 0
        saveArchive(resolver, saved, file) { checks++ }
        assertArrayEquals(file.readBytes(), out.taken.toByteArray())
        assertTrue("interruption is asked between chunks", checks >= 2)
        assertTrue(docs.deleted.isEmpty())
    }

    @Test
    fun aProviderThatDiesMidWriteHasItsPartialDocumentTakenBackAndTheErrorNamed() {
        val file = archive()
        val out = ProviderOutput(dieAfter = 10_000)
        shadowOf(resolver).registerOutputStream(saved, out)
        assertThrows(RuntimeException::class.java) { saveArchive(resolver, saved, file) {} }
        assertTrue("the write had begun", out.taken.size() > 0)
        assertEquals(listOf(saved), docs.deleted)
    }

    @Test
    fun anInterruptedSaveHasItsPartialDocumentTakenBackAndStaysInterrupted() {
        val file = archive()
        val out = ProviderOutput()
        shadowOf(resolver).registerOutputStream(saved, out)
        var checks = 0
        assertThrows(CancellationException::class.java) {
            saveArchive(resolver, saved, file) { if (++checks == 2) throw CancellationException("the panel went away") }
        }
        assertTrue("the write had begun", out.taken.size() > 0)
        assertEquals(listOf(saved), docs.deleted)
    }

    @Test
    fun aDocumentThatWasNeverOpenedKeepsWhateverItHeld() {
        val file = archive()
        assertThrows(IOException::class.java) { saveArchive(resolver, saved, file) {} }
        assertTrue(docs.deleted.isEmpty())
    }

    private fun open(catalog: String, safeFolder: Boolean = false, reply: String = """{"code":"ServerRefused"}""") {
        val state = UiState(
            status = "connected", session = "s", sessions = listOf(SessionInfo("s", "Project")),
            canUploadToShellFolder = safeFolder
        )
        ShadowVeloCore.rexReply = { _, request -> if (request.contains("catalog")) catalog else reply }
        compose.setContent {
            val conn = rememberFakeConnection(state)
            val audioContext = LocalContext.current.applicationContext
            VeloTheme {
                onGlass = VeloTheme.colors.overlay.onGlass
                disabled = VeloTheme.colors.overlay.disabled
                insetPx = with(LocalDensity.current) { VeloTheme.space.s18.roundToPx() }
                if (conn.connected && shown.value) {
                    val panel = remember(conn) { RexPanel(conn, "s", "Laptop") { active } }
                    val audio = remember(conn) { RexAudioRuns(conn, audioContext) }
                    RexBlocks(panel, audio, null, { SplitRoom(null, null) }, {}, {})
                }
            }
        }
        waitFor("Laptop · Project")
        // The list appears only after the catalog answer is read: wait for it so a test that replaces
        // rexReply next cannot refuse a catalog request still in flight.
        if ("\"send\":true" in catalog) waitFor("Send to Remote…")
        if ("\"receive\":true" in catalog) waitFor("Save to This Device…")
    }

    /** The input of the field whose parts the tag prefix [tag] names: switched off, so that it takes no input. */
    private fun fieldOff(tag: String) = compose.onNode(
        hasAnyAncestor(hasTestTag("$tag-field")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled),
        useUnmergedTree = true,
    )

    /** The words that are drawn, in the order a reader meets them from the top. */
    private fun words() =
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
            .map { it.config.getOrElse(SemanticsProperties.Text) { emptyList() }.joinToString() }

    /** That [note] is drawn before each of [later]: a page whose scope was replaced says so before anything else. */
    private fun assertSaidFirst(note: String, vararg later: String) {
        val order = words()
        fun place(text: String) = order.indexOfFirst { it.startsWith(text) }
        for (text in later) assertTrue(
            "'$note' before '$text', in $order",
            place(note) in 0 until place(text)
        )
    }

    /**
     * The colour of the strokes of the text typed in the field [tag], and of the box it is drawn on: of the
     * pixels over the text's own box, the stroke is the one farthest from the box's background. The rim of
     * the pill and the caret lie outside that box.
     */
    private fun inkOf(tag: String, typed: String): Pair<Color, Color> {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(typed, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val image = compose.onNodeWithTag("$tag-input", useUnmergedTree = true).captureToImage()
        val px = image.toPixelMap()
        val end = insetPx + layouts.single().size.width
        val counts = HashMap<Color, Int>()
        for (y in 0 until image.height) for (x in insetPx until end) counts.merge(px[x, y], 1, Int::plus)
        val background = counts.maxBy { it.value }.key
        var ink = background
        var farthest = -1f
        for (y in 0 until image.height) for (x in insetPx until end) {
            val c = px[x, y]
            val d = abs(c.red - background.red) + abs(c.green - background.green) + abs(c.blue - background.blue)
            if (d > farthest) {
                farthest = d
                ink = c
            }
        }
        return ink to background
    }

    /** Whether the strokes of the text typed in the field [tag] are [colour] as it stands over the pill's own background. */
    private fun drawnIn(tag: String, typed: String, colour: Color): Boolean {
        val (ink, background) = inkOf(tag, typed)
        return near(colour.compositeOver(background), ink)
    }

    /** Whether two colours are within a few hundredths of a channel of each other. */
    private fun near(a: Color, b: Color) =
        abs(a.red - b.red) < 0.04f && abs(a.green - b.green) < 0.04f && abs(a.blue - b.blue) < 0.04f

    private fun waitFor(text: String) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
    }

    private fun labelLayout(label: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
    }

    /** Opens the Send panel's document picker and answers it with the picked document, once [beforeResult] has run. */
    private fun answerPicker(beforeResult: () -> Unit = {}) {
        waitFor("Choose file…")
        compose.onNodeWithText("Choose file…").performScrollTo().performClick()
        compose.runOnIdle {
            val activity = shadowOf(compose.activity)
            val started = activity.nextStartedActivityForResult
            beforeResult()
            activity.receiveResult(started.intent, Activity.RESULT_OK, Intent().setData(picked))
        }
    }

    /** Opens one of the transfer panels once the menu lists it. */
    private fun openPanel(menu: String) {
        waitFor(menu)
        compose.onNodeWithText(menu).performScrollTo().performClick()
    }

    /** Picks the document into the Send panel and waits for it to be read as one item. */
    private fun pickFile(content: InputStream) {
        shadowOf(resolver).registerInputStream(picked, content)
        answerPicker()
        waitFor("notes.txt · 1 items")
    }

    @Test
    fun aSendToAServerThatCannotPromiseANewNameWaitsForApprovalForEachDestination() {
        open("""{"send":true}""")
        openPanel("Send to Remote…")
        pickFile("notes".byteInputStream())
        compose.onNode(hasSetTextAction()).performTextInput("/tmp")
        waitFor("Destination: /tmp/notes.txt")
        compose.onNodeWithText("Send").assertIsNotEnabled()
        waitFor("guarantee a new name")
        compose.onNodeWithText("Allow replacement…").performScrollTo().performClick()
        compose.onNodeWithText("Replace").assertIsEnabled()
        // A new destination is a new decision: the approval does not carry over.
        compose.onNode(hasSetTextAction()).performTextReplacement("/var")
        waitFor("Destination: /var/notes.txt")
        compose.onNodeWithText("Send").assertIsNotEnabled()
    }

    @Test
    fun aServerThatPromisesANewNameNeedsNoApprovalOfAReplacement() {
        open("""{"send":true}""", safeFolder = true)
        openPanel("Send to Remote…")
        pickFile("notes".byteInputStream())
        compose.onNode(hasSetTextAction()).performTextInput("/tmp")
        waitFor("Destination: /tmp/notes.txt")
        compose.onNodeWithText("Send").assertIsEnabled()
        compose.onNodeWithText("guarantee a new name", substring = true).assertDoesNotExist()
    }

    @Test
    fun aSentItemIsReportedInTheFolderTheServerConfirmedNotAsTyped() {
        open("""{"send":true}""", safeFolder = true, reply = """{"status":"saved","path":"/real/dir/notes.txt"}""")
        openPanel("Send to Remote…")
        pickFile("notes".byteInputStream())
        compose.onNode(hasSetTextAction()).performTextInput("/tmp/link")
        waitFor("Destination: /tmp/link/notes.txt")
        compose.onNodeWithText("Send").performClick()
        waitFor("Sent notes.txt to /real/dir.")
    }

    @Test
    fun aSentItemIsReportedInTheTypedFolderWhenTheAnswerNamesNoOther() {
        assertEquals("/tmp/link", sentFolder("""{"status":"ok"}""", "/tmp/link"))
        assertEquals("/tmp/link", sentFolder("not an answer", "/tmp/link"))
        assertEquals("/", sentFolder("""{"status":"saved","path":"/notes.txt"}""", "/tmp/link"))
        assertEquals("/tmp/link", sentFolder("""{"status":"saved","path":"notes.txt"}""", "/tmp/link"))
        assertEquals("/tmp/link", sentFolder("""{"status":"saved","path":""}""", "/tmp/link"))
    }

    @Test
    fun aSendWithAFolderAndNoItemSaysWhatIsMissing() {
        open("""{"send":true}""", safeFolder = true)
        openPanel("Send to Remote…")
        waitFor("Choose a file or folder, then enter the remote folder.")
        compose.onNodeWithText("Send").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("/tmp")
        waitFor("Choose a file or folder to send.")
        compose.onNodeWithText("Send").assertIsNotEnabled()
        pickFile("notes".byteInputStream())
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText("Choose a file or folder to send.")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isEmpty()
        }
        compose.onNodeWithText("Send").assertIsEnabled()
    }

    @Test
    @Config(qualifiers = "w876dp-h555dp-360dpi")
    fun theTwoChoicesOfASendSitSideBySideWhereBothNamesKeepOneLine() {
        open("""{"send":true}""")
        openPanel("Send to Remote…")
        val file = compose.onNodeWithText("Choose file…").getBoundsInRoot()
        val folder = compose.onNodeWithText("Choose folder…").getBoundsInRoot()
        assertEquals(file.top.value, folder.top.value, 1f)
        assertEquals((file.bottom - file.top).value, (folder.bottom - folder.top).value, 1f)
        assertTrue("the two choices do not touch", file.right < folder.left)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-420dpi")
    fun theTwoChoicesOfASendSitOneUnderTheOtherWhereBothNamesWouldNotFit() {
        open("""{"send":true}""")
        openPanel("Send to Remote…")
        val file = compose.onNodeWithText("Choose file…").getBoundsInRoot()
        val folder = compose.onNodeWithText("Choose folder…").getBoundsInRoot()
        assertTrue("one under the other", file.bottom <= folder.top)
        assertEquals(file.left.value, folder.left.value, 1f)
        assertEquals((file.right - file.left).value, (folder.right - folder.left).value, 1f)
    }

    @Test
    fun aSendWithAnItemAndNoFolderSaysWhatIsMissing() {
        open("""{"send":true}""", safeFolder = true)
        openPanel("Send to Remote…")
        pickFile("notes".byteInputStream())
        waitFor("Enter the remote folder to send to.")
        compose.onNodeWithText("Send").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("/tmp")
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText("Enter the remote folder to send to.")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isEmpty()
        }
        compose.onNodeWithText("Send").assertIsEnabled()
    }

    @Test
    fun aSendFolderThatIsNotAllowedSaysWhyOnceInPlaceOfItsLabel() {
        open("""{"send":true}""", safeFolder = true)
        openPanel("Send to Remote…")
        pickFile("notes".byteInputStream())
        val field = compose.onNode(hasSetTextAction())
        assertFalse("nothing is wrong with an empty folder", redAboveInput("send-folder"))
        field.performTextInput("/tmp/")
        compose.waitForIdle()
        // The field's own label says why, in the red, and nothing else on the page does. A screen reader hears it when it
        // appears, and with the field on coming back to it. No `error` value: TalkBack says one after every letter (#1260).
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Omit the trailing slash."))
        field.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        compose.onNodeWithTag("send-folder-caption:Omit the trailing slash.", useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        compose.onNodeWithTag("send-folder-caption:Remote folder", useUnmergedTree = true).assertDoesNotExist()
        assertTrue("the label is drawn in the red", redAboveInput("send-folder"))
        compose.onAllNodesWithText("Omit the trailing slash.").assertCountEquals(1)
        compose.onNodeWithText("Send").assertIsNotEnabled()
        field.performTextReplacement("/tmp")
        waitFor("Destination: /tmp/notes.txt")
        compose.onNodeWithText("Send").assertIsEnabled()
        field.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        // The label itself is the input's name: it is no text of its own to a screen reader, and announces nothing.
        compose.onNodeWithTag("send-folder-caption:Remote folder", useUnmergedTree = true)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion)).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
        assertFalse("the label is the label again", redAboveInput("send-folder"))
    }

    @Test
    fun aRefusedFolderOnAServerThatCannotPromiseANameIsNamedAndNotTheApproval() {
        open("""{"send":true}""")
        openPanel("Send to Remote…")
        pickFile("notes".byteInputStream())
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput("/tmp/")
        compose.waitForIdle()
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Omit the trailing slash."))
        compose.onNodeWithText("Send").assertIsNotEnabled()
        // The approval waits behind an allowed folder. Named here, it would point at a control this page does not show.
        compose.onAllNodesWithText("Allow replacement before you send.").assertCountEquals(0)
    }

    @Test
    fun aSendThatWaitsForApprovalNamesItAboveTheField() {
        open("""{"send":true}""")
        openPanel("Send to Remote…")
        pickFile("notes".byteInputStream())
        compose.onNode(hasSetTextAction()).performTextInput("/tmp")
        waitFor("Destination: /tmp/notes.txt")
        compose.onNodeWithText("Send").assertIsNotEnabled()
        waitFor("Allow replacement before you send.")
        assertTrue(
            "said above the field",
            compose.onNodeWithText("Allow replacement before you send.").getBoundsInRoot().bottom <=
                    compose.onNodeWithTag("send-folder-field", useUnmergedTree = true).getBoundsInRoot().top
        )
        compose.onNodeWithText("Allow replacement…").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText("Allow replacement before you send.")
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
        }
        compose.onNodeWithText("Replace").assertIsEnabled()
    }

    @Test
    @Config(qualifiers = "w393dp-h800dp-420dpi")
    fun theTwoChoicesKeepTheirNamesOnOneLineJustAboveAndBelowTheWidthTheyNeed() {
        val width = mutableIntStateOf(0)
        val needed = mutableIntStateOf(0)
        compose.setContent {
            VeloTheme {
                val density = LocalDensity.current
                val style = VeloTheme.type.body.copy(fontWeight = FontWeight.Medium)
                val measurer = rememberTextMeasurer()
                val widest = remember(measurer, style) {
                    listOf("Choose file…", "Choose folder…").maxOf { measurer.measure(it, style).size.width }
                }
                val pad = with(density) { VeloTheme.space.s20.roundToPx() }
                val gap = with(density) { VeloTheme.sizes.gap.roundToPx() }
                val need = widest * 2 + pad * 4 + gap
                SideEffect { needed.value = need }
                if (width.value > 0) Box(Modifier.width(with(density) { width.value.toDp() })) {
                    SendChoices(enabled = true, onFile = {}, onFolder = {}, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        compose.waitForIdle()
        assertTrue("the threshold was measured", needed.value > 0)
        for ((w, sideBySide) in listOf(needed.value - 1 to false, needed.value + 1 to true)) {
            compose.runOnIdle { width.value = w }
            compose.waitForIdle()
            val file = compose.onNodeWithText("Choose file…").getBoundsInRoot()
            val folder = compose.onNodeWithText("Choose folder…").getBoundsInRoot()
            if (sideBySide) {
                assertEquals(file.top.value, folder.top.value, 1f)
                assertTrue("the two choices do not touch", file.right < folder.left)
            } else {
                assertTrue("one under the other", file.bottom <= folder.top)
                assertEquals(file.left.value, folder.left.value, 1f)
            }
            for (label in listOf("Choose file…", "Choose folder…")) {
                val layout = labelLayout(label)
                assertEquals("$label at $w px", 1, layout.lineCount)
                assertFalse("$label is cut at $w px", layout.isLineEllipsized(0))
            }
        }
    }

    @Test
    fun aSendPickerThatCannotOpenIsNamedAndLeavesTheItemAndFolder() {
        open("""{"send":true}""", safeFolder = true)
        openPanel("Send to Remote…")
        pickFile("notes".byteInputStream())
        compose.onNode(hasSetTextAction()).performTextInput("/tmp")
        waitFor("Destination: /tmp/notes.txt")
        shadowOf(RuntimeEnvironment.getApplication()).checkActivities(true)
        compose.onNodeWithText("Choose folder…").performScrollTo().performClick()
        waitFor("No document picker is available.")
        compose.onNodeWithText("notes.txt · 1 items", substring = true).assertExists()
        compose.onNodeWithText("Send").assertIsEnabled()
        compose.onNodeWithText("Choose file…").performScrollTo().performClick()
        compose.waitForIdle()
        waitFor("No document picker is available.")
        compose.onNodeWithText("notes.txt · 1 items", substring = true).assertExists()
        compose.onNodeWithText("Send").assertIsEnabled()
    }

    @Test
    fun aReplacedScopeDropsTheSendItemAndApprovalAndItsFieldTakesNoTyping() {
        open("""{"send":true}""")
        openPanel("Send to Remote…")
        pickFile("notes".byteInputStream())
        compose.onNode(hasSetTextAction()).performTextInput("/tmp")
        waitFor("Destination: /tmp/notes.txt")
        compose.onNodeWithText("Allow replacement…").performScrollTo().performClick()
        waitFor("Replace")
        ShadowVeloCore.rexScope = 20L
        compose.onNodeWithText("Replace").performClick()
        waitFor("connection changed")
        // The page says so first, once, above its field: no message is left under it.
        val said = compose.onAllNodesWithText("The connection changed. Open Rex Blocks again.", substring = true)
        said.assertCountEquals(1)
        assertTrue(
            "said above the field",
            said[0].getBoundsInRoot().bottom <=
                    compose.onNodeWithTag("send-folder-field", useUnmergedTree = true).getBoundsInRoot().top
        )
        assertSaidFirst(rexFailure("TargetChanged"), "Back")
        assertEquals(
            0,
            compose.onAllNodesWithText("notes.txt", substring = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false).size
        )
        assertEquals(
            0,
            compose.onAllNodesWithText("Matching files will be replaced.")
                .fetchSemanticsNodes(atLeastOneRootRequired = false).size
        )
        compose.onNodeWithText("Send").assertIsNotEnabled()
        compose.onNodeWithText("Back").assertIsEnabled()
        // The folder is still there to read. Nothing more can be typed into it: it could not be sent.
        fieldOff("send-folder").assertExists()
        waitFor("connection changed")
    }

    @Test
    fun aScopeReplacedWhileTheAppIsAwayEndsTheSendOnReturnWithoutATap() {
        open("""{"send":true}""")
        openPanel("Send to Remote…")
        pickFile("notes".byteInputStream())
        compose.onNode(hasSetTextAction()).performTextInput("/tmp")
        waitFor("Destination: /tmp/notes.txt")
        // The person leaves the app with a file chosen and a folder typed, and the remote replaces its
        // blocks meanwhile.
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ShadowVeloCore.rexScope = 20L
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor("connection changed")
        // Back on the page, with no tap, it says so first: the item, its destination and the approval are
        // gone, and nothing can be chosen or typed.
        compose.onAllNodesWithText("notes.txt", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Choose file…").assertIsNotEnabled()
        compose.onNodeWithText("Choose folder…").assertIsNotEnabled()
        compose.onNodeWithText("Send").assertIsNotEnabled()
        fieldOff("send-folder").assertExists()
        val said = compose.onAllNodesWithText("The connection changed. Open Rex Blocks again.", substring = true)
        said.assertCountEquals(1)
        assertTrue(
            "said above the field",
            said[0].getBoundsInRoot().bottom <=
                    compose.onNodeWithTag("send-folder-field", useUnmergedTree = true).getBoundsInRoot().top
        )
    }

    @Test
    fun aReceiveWithNoPathSaysWhatIsMissing() {
        open("""{"receive":true}""")
        openPanel("Save to This Device…")
        waitFor("Enter the remote file or folder to receive.")
        compose.onNodeWithText("Receive").assertIsNotEnabled()
        // The limit is said on the page, in words that need no knowledge of archives.
        compose.onNodeWithText("Rex sends a .tar archive", substring = true)
            .assertTextContains("up to 256 items and 8 MiB in all", substring = true)
        compose.onNode(hasSetTextAction()).performTextInput("~/reports")
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText("Enter the remote file or folder to receive.")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isEmpty()
        }
        compose.onNodeWithText("Receive").assertIsEnabled()
    }

    @Test
    fun aReceivePathThatIsNotAllowedSaysItsTrueReasonOnceInPlaceOfItsLabel() {
        open("""{"receive":true}""")
        openPanel("Save to This Device…")
        val field = compose.onNode(hasSetTextAction())
        val cases = listOf(
            "/" to "Add the name of a file or folder after the slash.",
            "~" to "Add the name of a file or folder in your home.",
            "~/" to "Add the name of a file or folder in your home.",
            "/dir/../a" to "Remove the . or .. steps from the path.",
            "/reports/" to "Omit the trailing slash.",
            "/dir/*/file.txt" to "Remove * ? [ or \\ from the path.",
            "relative/file" to "Start with / or ~/.",
            "~user/notes" to "Start with / or ~/."
        )
        for ((path, reason) in cases) {
            field.performTextReplacement(path)
            compose.waitForIdle()
            field.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, reason))
            compose.onNodeWithTag("receive-path-caption:$reason", useUnmergedTree = true).assertExists()
            assertTrue(path, redAboveInput("receive-path"))
            compose.onAllNodesWithText(reason).assertCountEquals(1)
            compose.onNodeWithText("Receive").assertIsNotEnabled()
        }
        field.performTextReplacement("/tmp/notes.txt")
        compose.waitForIdle()
        field.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        assertFalse(redAboveInput("receive-path"))
    }

    @Test
    fun aSavePickerThatCannotOpenIsNamedAndKeepsTheArchivePending() {
        val release = CountDownLatch(1)
        startReceive(release)
        compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); archives() == 1 }
        release.countDown()
        waitFor("Choose where to save")
        shadowOf(RuntimeEnvironment.getApplication()).checkActivities(true)
        compose.onNodeWithText("Save as…").performClick()
        waitFor("No document picker is available.")
        compose.onNodeWithText("Save as…").assertIsEnabled()
        assertEquals("the archive stays pending for another try", 1, archives())
    }

    @Test
    fun aReplacedScopeDisablesSaveAsAndKeepsTheArchiveUntilThePanelGoes() {
        val release = CountDownLatch(1)
        startReceive(release)
        compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); archives() == 1 }
        release.countDown()
        waitFor("Choose where to save")
        ShadowVeloCore.rexScope = 20L
        compose.onNodeWithText("Save as…").performClick()
        waitFor("connection changed")
        // The page says so first, above its field, and the step before is no longer suggested.
        val said = compose.onAllNodesWithText("The connection changed. Open Rex Blocks again.", substring = true)
        said.assertCountEquals(1)
        assertTrue(
            "said first",
            said[0].getBoundsInRoot().bottom <=
                    compose.onNodeWithText("Rex sends a .tar archive", substring = true).getBoundsInRoot().top
        )
        compose.onAllNodesWithText("Choose where to save", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Save as…").assertIsNotEnabled()
        compose.onNodeWithText("Back").assertIsEnabled()
        assertEquals("the archive goes only when the panel does", 1, archives())
        assertSaidFirst(rexFailure("TargetChanged"), "Rex sends a .tar archive", "Save as…")
    }

    @Test
    fun aReceiveFieldOnAReplacedScopeTakesNoTypingAndKeepsItsReason() {
        open("""{"receive":true}""")
        openPanel("Save to This Device…")
        compose.onNode(hasSetTextAction()).performTextInput("~/notes.txt")
        ShadowVeloCore.rexScope = 20L
        compose.onNodeWithText("Receive").performClick()
        waitFor("connection changed")
        compose.waitForIdle()
        // The path is still there to read, its field takes nothing more, and the reason stays first.
        compose.onNodeWithText("~/notes.txt").assertExists()
        fieldOff("receive-path").assertExists()
        compose.onNodeWithText("Receive").assertIsNotEnabled()
        val said = compose.onAllNodesWithText("The connection changed. Open Rex Blocks again.", substring = true)
        said.assertCountEquals(1)
        assertTrue(
            "said above the field",
            said[0].getBoundsInRoot().bottom <=
                    compose.onNodeWithTag("receive-path-field", useUnmergedTree = true).getBoundsInRoot().top
        )
        assertSaidFirst(rexFailure("TargetChanged"), "Rex sends a .tar archive", "Receive")
    }

    @Test
    fun aLetterTypedIntoAReceiveFieldWhoseScopeWasReplacedFindsIt() {
        open("""{"receive":true}""")
        openPanel("Save to This Device…")
        compose.onNode(hasSetTextAction()).performTextInput("~/notes.txt")
        compose.onNodeWithText("Receive").assertIsEnabled()
        // The remote replaced its blocks, and nothing has redrawn the page. The next letter typed finds it.
        ShadowVeloCore.rexScope = 20L
        compose.onNode(hasSetTextAction()).performTextInput("x")
        waitFor("connection changed")
        compose.onNodeWithText("Receive").assertIsNotEnabled()
        fieldOff("receive-path").assertExists()
        assertTrue(ShadowVeloCore.rexRuns.none { "receive" in it.third })
    }

    @Test
    fun aMessageFromTheStepBeforeIsClearedWhenTheNextSaveStarts() {
        val release = CountDownLatch(1)
        startReceive(release)
        compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); archives() == 1 }
        context.cacheDir.listFiles { _, name -> name.startsWith("rex-") }!!.single()
            .writeBytes(ByteArray(70_000) { (it % 251).toByte() })
        release.countDown()
        waitFor("Choose where to save")
        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        shadowOf(resolver).registerOutputStream(saved, object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                entered.countDown()
                finish.await()
            }
        })
        try {
            answerSave()
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                entered.count == 0L
            }
            compose.waitForIdle()
            assertEquals(
                "the received message is gone while the save runs",
                0,
                compose.onAllNodesWithText("Choose where to save", substring = true)
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).size
            )
        } finally {
            finish.countDown()
        }
        waitFor("Saved the archive.")
    }

    @Test
    fun aPickThatEndsAfterItsSessionWentAwayNamesTheChangeAndKeepsNoItem() {
        open("""{"send":true}""")
        openPanel("Send to Remote…")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        shadowOf(resolver).registerInputStream(picked, Held("notes".toByteArray(), entered, release))
        answerPicker()
        try {
            assertTrue("the read began", entered.await(5, TimeUnit.SECONDS))
            active = false
            release.countDown()
            waitFor("connection changed")
            compose.runOnIdle { }
            assertEquals(
                0, compose.onAllNodesWithText("notes.txt", substring = true)
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).size
            )
        } finally {
            release.countDown()
        }
    }

    private fun archives() = context.cacheDir.listFiles { _, name -> name.startsWith("rex-") }?.size ?: 0

    @Test
    fun aReceiveStillUnderWayLeavesNoArchiveWhenItsPanelGoesAway() {
        open("""{"receive":true}""")
        val started = CountDownLatch(1)
        val hold = CountDownLatch(1)
        ShadowVeloCore.rexReply = { _, request ->
            if (request.contains("receive")) {
                started.countDown(); hold.await(); """{"status":"ok"}"""
            } else """{"code":"ServerRefused"}"""
        }
        openPanel("Save to This Device…")
        compose.onNode(hasSetTextAction()).performTextInput("~/notes.txt")
        compose.onNodeWithText("Receive").performClick()
        assertTrue("the receive reached its worker", started.await(5, TimeUnit.SECONDS))
        assertEquals(1, archives())
        try {
            compose.runOnUiThread { shown.value = false }
            compose.runOnIdle { }
            assertEquals(0, archives())
        } finally {
            hold.countDown()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** Opens the Receive panel and starts a receive whose worker answers once [release] is counted down. */
    private fun startReceive(release: CountDownLatch) {
        open("""{"receive":true}""")
        ShadowVeloCore.rexReply = { _, request ->
            if (request.contains("receive")) {
                release.await(); """{"status":"ok"}"""
            } else """{"code":"ServerRefused"}"""
        }
        openPanel("Save to This Device…")
        compose.onNode(hasSetTextAction()).performTextInput("~/notes.txt")
        compose.onNodeWithText("Receive").performClick()
    }

    /** Answers the Receive panel's document picker with the document to save to. */
    private fun answerSave(beforeResult: () -> Unit = {}) {
        compose.onNodeWithText("Save as…").performClick()
        compose.runOnIdle {
            val activity = shadowOf(compose.activity)
            val started = activity.nextStartedActivityForResult
            beforeResult()
            activity.receiveResult(started.intent, Activity.RESULT_OK, Intent().setData(saved))
        }
    }

    @Test
    fun aPickAnsweredAfterItsScopeWasReplacedNamesTheChangeAndIsNotRead() {
        open("""{"send":true}""")
        openPanel("Send to Remote…")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        shadowOf(resolver).registerInputStream(picked, Held("notes".toByteArray(), entered, release))
        // The scope is replaced while the picker is up: the session and its link are the same, and only the
        // native scope the panel was opened on is gone.
        answerPicker(beforeResult = { ShadowVeloCore.rexScope = 20L })
        try {
            waitFor("connection changed")
            compose.runOnIdle { }
            assertEquals(
                0,
                compose.onAllNodesWithText("notes.txt", substring = true)
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).size
            )
            assertFalse("the stale answer is not read", entered.await(300, TimeUnit.MILLISECONDS))
        } finally {
            release.countDown()
        }
    }

    @Test
    fun aReadThatEndsAfterItsScopeWasReplacedNamesTheChangeAndKeepsNoItem() {
        open("""{"send":true}""")
        openPanel("Send to Remote…")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        shadowOf(resolver).registerInputStream(picked, Held("notes".toByteArray(), entered, release))
        answerPicker()
        try {
            assertTrue("the read began", entered.await(5, TimeUnit.SECONDS))
            ShadowVeloCore.rexScope = 20L
            release.countDown()
            waitFor("connection changed")
            compose.runOnIdle { }
            assertEquals(
                0,
                compose.onAllNodesWithText("notes.txt", substring = true)
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).size
            )
        } finally {
            release.countDown()
        }
    }

    @Test
    fun aProviderThatDiesWhileAnItemIsReadIsNamedAndKeepsNoItem() {
        open("""{"send":true}""")
        openPanel("Send to Remote…")
        shadowOf(resolver).registerInputStream(picked, Dead)
        answerPicker()
        waitFor("document provider stopped")
        compose.onNodeWithText("Reading…").assertDoesNotExist()
        assertEquals(
            0,
            compose.onAllNodesWithText("notes.txt", substring = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false).size
        )
    }

    @Test
    fun aReplacedScopeAtTheSameSessionStartsNoReceiveAndNamesTheChange() {
        open("""{"receive":true}""")
        openPanel("Save to This Device…")
        compose.onNode(hasSetTextAction()).performTextInput("~/notes.txt")
        ShadowVeloCore.rexScope = 20L
        compose.onNodeWithText("Receive").performClick()
        waitFor("connection changed")
        compose.runOnIdle { }
        // The path is still there to read, and its field takes nothing more.
        compose.onNodeWithText("~/notes.txt").assertExists()
        fieldOff("receive-path").assertExists()
        compose.onNodeWithText("Receive").assertIsNotEnabled()
        assertTrue(ShadowVeloCore.rexRuns.none { "receive" in it.third })
        assertEquals(0, archives())
        assertSaidFirst(rexFailure("TargetChanged"), "Rex sends a .tar archive", "Receive")
    }

    @Test
    fun aSaveAnsweredAfterItsScopeWasReplacedNamesTheChangeAndWritesNothing() {
        val release = CountDownLatch(1)
        startReceive(release)
        context.cacheDir.listFiles { _, name -> name.startsWith("rex-") }!!.single().writeText("pending")
        release.countDown()
        waitFor("Choose where to save")
        val out = ProviderOutput()
        shadowOf(resolver).registerOutputStream(saved, out)
        // The picker made an empty document for this save.
        docs.sizes[saved] = 0L
        answerSave { ShadowVeloCore.rexScope = 20L }
        waitFor("connection changed")
        // The document is taken back off the main thread, so it is gone once that work has run.
        compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); docs.deleted == listOf(saved) }
        assertNotSame("the document is taken back off the main thread", Looper.getMainLooper().thread, docs.queriedOn)
        assertEquals(0, out.taken.size())
        assertEquals("the archive goes only when the panel does", 1, archives())
        assertEquals("the picker's empty document is taken back", listOf(saved), docs.deleted)
    }

    @Test
    fun aSaveAnsweredByTheSameScopeWritesTheWholeArchiveAndLeavesNoTempFile() {
        val release = CountDownLatch(1)
        startReceive(release)
        compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); archives() == 1 }
        val bytes = ByteArray(70_000) { (it % 251).toByte() }
        context.cacheDir.listFiles { _, name -> name.startsWith("rex-") }!!.single().writeBytes(bytes)
        release.countDown()
        waitFor("Choose where to save")
        val out = ProviderOutput()
        shadowOf(resolver).registerOutputStream(saved, out)
        answerSave()
        waitFor("Saved the archive.")
        assertEquals(0, archives())
        assertArrayEquals(bytes, out.taken.toByteArray())
        assertTrue(docs.deleted.isEmpty())
    }

    @Test
    fun anUnusedSaveChoiceTakesBackOnlyADocumentThatIsStillEmpty() {
        // A provider that does not say the size leaves it unknown: the document is left as it is.
        runBlocking { retractEmptyDocument(resolver, saved) }
        assertTrue(docs.deleted.isEmpty())
        docs.sizes[saved] = 70L
        runBlocking { retractEmptyDocument(resolver, saved) }
        assertTrue("a document that holds bytes is left", docs.deleted.isEmpty())
        docs.sizes[saved] = 0L
        runBlocking { retractEmptyDocument(resolver, saved) }
        assertEquals(listOf(saved), docs.deleted)
    }

    @Test
    fun anUnusedSaveChoiceReadsTheSizeWhereTheProviderPutsIt() {
        // A provider may answer with its own columns in its own order: here the name comes first.
        docs.ownOrder = true
        docs.sizes[saved] = 70L
        runBlocking { retractEmptyDocument(resolver, saved) }
        assertTrue("a document that holds bytes is left", docs.deleted.isEmpty())
        docs.sizes[saved] = 0L
        runBlocking { retractEmptyDocument(resolver, saved) }
        assertEquals(listOf(saved), docs.deleted)
    }

    @Test
    fun aListWhoseCatalogWasRefusedSaysAReplacedScopeFirstOnReturn() {
        open("not a catalog")
        waitFor("Velo couldn't finish")
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ShadowVeloCore.rexScope = 20L
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        // Back on the list, with no tap: the replaced scope is said, and the refusal is no longer drawn.
        waitFor("connection changed")
        compose.onAllNodesWithText("Velo couldn't finish", substring = true).assertCountEquals(0)
        assertSaidFirst(rexFailure("TargetChanged"), "Refresh")
        compose.onNodeWithText("Refresh").assertIsNotEnabled()
    }

    @Test
    fun aScopeReplacedWhileTheAppIsAwayEndsTheReceiveOnReturnWithoutATap() {
        open("""{"receive":true}""")
        openPanel("Save to This Device…")
        compose.onNode(hasSetTextAction()).performTextInput("~/notes.txt/")
        // A refused path is named in place of the label while the page can still act.
        compose.onNodeWithTag("receive-path-caption:Omit the trailing slash.", useUnmergedTree = true).assertExists()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ShadowVeloCore.rexScope = 20L
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        // Back on the page, with no tap: it says so first, the path is still there to read, its field takes
        // nothing more and, able to fix nothing, keeps its name instead of the reason.
        waitFor("connection changed")
        compose.onNodeWithText("Receive").assertIsNotEnabled()
        compose.onNodeWithTag("receive-path-caption:Remote file or folder", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithText("Omit the trailing slash.").assertCountEquals(0)
        compose.onNodeWithTag("receive-path-input", useUnmergedTree = true)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        fieldOff("receive-path").assertExists()
        assertSaidFirst(rexFailure("TargetChanged"), "Rex sends a .tar archive", "Back")
    }

    @Test
    fun aReceiveStillEndingOnAReplacedPageKeepsItsStopOn() {
        val release = CountDownLatch(1)
        open("""{"receive":true}""")
        ShadowVeloCore.rexReply =
            { _, request ->
                if (request.contains("receive")) {
                    release.await(); null
                } else """{"code":"ServerRefused"}"""
            }
        openPanel("Save to This Device…")
        compose.onNode(hasSetTextAction()).performTextInput("~/notes.txt")
        compose.onNodeWithText("Receive").performClick()
        try {
            waitFor("Stop")
            // The remote replaced its blocks under the receive: the watch stops it, and its worker is still ending.
            ShadowVeloCore.rexScope = 20L
            waitFor("connection changed")
            compose.onNodeWithText("Stop").assertIsEnabled()
            compose.onNodeWithText("Receive").assertDoesNotExist()
        } finally {
            release.countDown()
        }
        waitFor("Receive")
        compose.onNodeWithText("Receive").assertIsNotEnabled()
        assertEquals(0, archives())
    }

    @Test
    fun aSendStillEndingOnAReplacedPageSaysNothingOfTheItemItNoLongerHas() {
        val release = CountDownLatch(1)
        open("""{"send":true}""", safeFolder = true)
        ShadowVeloCore.rexReply =
            { _, request ->
                if (request.contains("\"action\":\"send\"")) {
                    release.await(); null
                } else """{"code":"ServerRefused"}"""
            }
        openPanel("Send to Remote…")
        pickFile("notes".byteInputStream())
        compose.onNode(hasSetTextAction()).performTextInput("/tmp")
        waitFor("Destination: /tmp/notes.txt")
        compose.onNodeWithText("Send").performClick()
        waitFor("Sending notes.txt to /tmp")
        try {
            // The remote replaced its blocks under the send: the watch stops it, and its worker is still ending.
            ShadowVeloCore.rexScope = 20L
            waitFor("connection changed")
            compose.waitForIdle()
            // The page says so first, and names no item: the one it had went with its scope.
            compose.onAllNodesWithText("Sending ", substring = true).assertCountEquals(0)
            compose.onAllNodesWithText("notes.txt", substring = true).assertCountEquals(0)
            compose.onAllNodesWithText(rexFailure("TargetChanged")).assertCountEquals(1)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun aFieldOnAReplacedScopeKeepsItsNameLosesItsFocusAndGreysWhatWasTyped() {
        open("""{"send":true}""", safeFolder = true)
        openPanel("Send to Remote…")
        pickFile("notes".byteInputStream())
        val field = compose.onAllNodes(hasSetTextAction())[0]
        field.performTextInput("/tmp/")
        // A refused folder is named in place of the label, and the field is on and focused.
        compose.onNodeWithTag("send-folder-caption:Omit the trailing slash.", useUnmergedTree = true).assertExists()
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Omit the trailing slash."))
        assertTrue(
            "typed in the field's own ink: ${inkOf("send-folder", "/tmp/")}",
            drawnIn("send-folder", "/tmp/", onGlass)
        )
        assertFalse(
            "nothing grey while the field is on: ${inkOf("send-folder", "/tmp/")}",
            drawnIn("send-folder", "/tmp/", disabled)
        )
        // Leaving and coming back alone takes the focus from nothing.
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onAllNodes(hasSetTextAction())[0].assertIsFocused()
        // The remote replaced its blocks while the app was away, and the person comes back to the page.
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ShadowVeloCore.rexScope = 20L
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor("connection changed")
        // The page says so first. Its field takes no fix it could not send: it keeps its name, holds no
        // reason and no focus, and what was typed is grey.
        compose.onNodeWithTag("send-folder-caption:Remote folder", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithText("Omit the trailing slash.").assertCountEquals(0)
        // The page came back with the app: the field is asked for again, so that nothing is asserted of a node that went.
        // A switched-off field takes no text action: its input is found by its tag and the text it holds.
        val back = compose.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("/tmp/")) and
                    hasAnyAncestor(hasTestTag("send-folder-field")),
            useUnmergedTree = true,
        )
        back.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("/tmp/")))
        back.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        back.assert(SemanticsMatcher("no longer focused") { it.config.getOrNull(SemanticsProperties.Focused) != true })
        assertTrue(
            "what was typed is grey: ${inkOf("send-folder", "/tmp/")}, disabled is $disabled",
            drawnIn("send-folder", "/tmp/", disabled)
        )
        assertFalse(
            "nothing in the field's own ink: ${inkOf("send-folder", "/tmp/")}, onGlass is $onGlass",
            drawnIn("send-folder", "/tmp/", onGlass)
        )
        compose.onNodeWithText("Send").assertIsNotEnabled()
        assertSaidFirst(rexFailure("TargetChanged"), "Back")
    }

    /** A page that can act still names a refused value in place of the field's label. On return from the background to a replaced scope it keeps the field's name: it can fix nothing. */
    private fun reasonGoesWithTheScope(menu: String, tag: String, label: String, typed: String, reason: String) {
        open("""{"browser":true,"listen":true}""")
        openPanel(menu)
        compose.onAllNodes(hasSetTextAction())[0].performTextInput(typed)
        compose.onNodeWithTag("$tag-caption:$reason", useUnmergedTree = true).assertExists()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ShadowVeloCore.rexScope = 20L
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        // Back on the page, with no tap: it says so first, the value is still there to read, and its field
        // takes nothing more and, able to fix nothing, keeps its name instead of the reason.
        waitFor("connection changed")
        compose.onNodeWithTag("$tag-caption:$label", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithText(reason).assertCountEquals(0)
        compose.onNodeWithTag("$tag-input", useUnmergedTree = true)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        assertSaidFirst(rexFailure("TargetChanged"), "Back")
    }

    @Test
    fun aRefusedStartingFolderIsNoLongerNamedOnAReplacedScope() {
        reasonGoesWithTheScope(
            "File Browser…", "browser-path", "Starting folder", "/tmp/", "Omit the trailing slash."
        )
    }

    @Test
    fun aRefusedPortIsNoLongerNamedOnAReplacedScope() {
        reasonGoesWithTheScope(
            "Reverse Forward…", "reverse-remote", "Remote port", "99999", "Enter a port from 1 to 65535."
        )
    }
}

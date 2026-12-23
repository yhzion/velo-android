package io.github.yhzion.velo.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.TerminalFont
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.TextLayoutResult
import io.github.yhzion.velo.FontSlot
import io.github.yhzion.velo.FontTooLarge
import io.github.yhzion.velo.MaxFontBytes
import io.github.yhzion.velo.TerminalFonts
import io.github.yhzion.velo.faceChoices
import io.github.yhzion.velo.importDigest
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.Executor
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w900dp-h894dp-420dpi")
class ImportedFontsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val fake = FakeSettingsHost(ApplicationProvider.getApplicationContext())
    private val store = TerminalFonts(fake.context)
    private val directory = File(fake.context.filesDir, "terminal-fonts")
    private val digest = "b".repeat(64)
    private val stored = File(directory, "$digest.font")
    private val imported = TerminalFont.JETBRAINS.copy(id = "import:$digest:Book", label = "Book")
    private val other = imported.copy(id = "import:$digest:Other", label = "Other")
    private var pushes = 0
    private val host = object : SettingsHost by fake {
        override val fontStore = store
        override fun pushFont() { pushes++ }
    }

    private var open by mutableStateOf(true)

    private fun show(size: UiSize = UiSize.Small, scale: Float = 1f, picker: SettingsHost = host, more: List<TerminalFont> = emptyList()) {
        fake.fonts = listOf(imported, other, TerminalFont.JETBRAINS) + more
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                VeloTheme(size) {
                    OverlayLayerBox(remember { OverlayLayer() }, Modifier.fillMaxSize()) {
                        if (open) TerminalFontSettings(picker, Modifier.width(361.dp))
                    }
                }
            }
        }
    }

    @Test fun deletingACollectionAfterConfirmationRepairsOnlyItsOwnSlotsAndPushesOnce() {
        directory.mkdirs()
        stored.writeText("collection")
        fake.settings.saveFont(other)
        fake.settings.saveFace(FontSlot.Bold, imported.faceChoices()[1])
        fake.settings.saveFace(FontSlot.Italic, other.faceChoices()[2])
        val keep = TerminalFont.IOSEVKA.faceChoices()[3]
        fake.settings.saveFace(FontSlot.BoldItalic, keep)
        show()
        val delete = compose.onNodeWithContentDescription("Delete Book")
        delete.assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("Delete imported font?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(stored.exists())
        assertEquals(0, pushes)
        delete.performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithTag("font-row-other").assertDoesNotExist()
        delete.assertDoesNotExist()
        assertFalse(stored.exists())
        assertEquals(TerminalFont.JETBRAINS, fake.settings.font)
        assertEquals(mapOf(FontSlot.BoldItalic to keep), fake.settings.styleFaces)
        assertEquals(1, pushes)
    }

    @Test fun leavingDuringDeletionStillRepairsTheSelectionAfterFileWorkFinishes() {
        directory.mkdirs()
        stored.writeText("collection")
        fake.settings.saveFont(imported)
        val pending = ArrayDeque<Runnable>()
        var pause = false
        show(picker = object : SettingsHost by host {
            override val io = Executor { if (pause) pending.addLast(it) else it.run() }.asCoroutineDispatcher()
        })
        compose.onNodeWithContentDescription("Delete Book").performClick()
        pause = true
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithTag("font-import-button").assertIsNotEnabled()
        assertTrue(stored.exists())
        compose.runOnIdle { open = false }
        compose.onNodeWithTag("font-picker-content").assertDoesNotExist()
        compose.runOnIdle {
            pause = false
            while (pending.isNotEmpty()) pending.removeFirst().run()
        }
        compose.waitForIdle()
        assertFalse(stored.exists())
        assertEquals(TerminalFont.JETBRAINS, fake.settings.font)
        assertEquals(1, pushes)
    }

    @Test fun anUnreadableFamilyReplacesTheSampleAndItsCaptionWithAPoliteError() {
        show()
        compose.onNodeWithTag("font-sample-text").assertIsDisplayed()
        compose.runOnIdle { fake.settings.saveFont(TerminalFont("missing", "Lost", true, assets = listOf("missing.ttf"))) }
        val error = compose.onNodeWithText("Velo couldn't load the preview of Lost.").assertIsDisplayed()
        assertEquals(LiveRegionMode.Polite, error.fetchSemanticsNode().config[SemanticsProperties.LiveRegion])
        compose.onNodeWithTag("font-sample-caption").assertDoesNotExist()
        compose.onNodeWithTag("font-sample-text").assertDoesNotExist()
    }

    @Test fun missingFilesReportFailureWithoutChangingTheSelection() {
        fake.settings.saveFont(imported)
        show()
        compose.onNodeWithContentDescription("Delete Book").performClick()
        compose.onNodeWithText("Delete").performClick()
        val error = compose.onNodeWithText("Velo couldn't delete Book.").assertIsDisplayed()
        assertEquals(LiveRegionMode.Polite, error.fetchSemanticsNode().config[SemanticsProperties.LiveRegion])
        assertEquals(imported, fake.settings.font)
        assertEquals(0, pushes)
    }

    @Test fun aDeletionThatFailsAgainIsSaidAgainWhereItIsSeen() {
        show(more = List(20) { TerminalFont.JETBRAINS.copy(id = "device:$it", label = "Device $it") })
        repeat(2) { time ->
            compose.onNodeWithTag("font-picker-content").performScrollToNode(hasTestTag("font-row-other"))
            compose.onNodeWithTag("font-import-button").assertIsNotDisplayed()
            compose.onNodeWithContentDescription("Delete Other").performClick()
            compose.onNodeWithText("Delete").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("Velo couldn't delete Other.").assertExists("time ${time + 1}").assertIsDisplayed()
        }
    }

    @Test fun smallRowsAndClearSearchAreFullTouchTargets() {
        show()
        val row = compose.onNodeWithTag("font-row-jetbrains-mono")
        row.assertHeightIsAtLeast(48.dp)
        compose.onNode(hasSetTextAction()).performTextInput("Book")
        row.assertDoesNotExist()
        compose.onNodeWithContentDescription("Clear search").assertHeightIsAtLeast(48.dp).performClick()
        row.assertIsDisplayed()
    }

    @Test fun theFilterFitsAtTwiceTheTextSize() {
        show(UiSize.Medium, 2f)
        for (label in listOf("Monospaced", "All fonts")) {
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(label, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            val layout = results.single()
            println("$label: ${layout.lineCount} lines, ${layout.size}, intrinsic ${layout.multiParagraph.maxIntrinsicWidth}")
            assertEquals(1, layout.lineCount)
            assertTrue(layout.multiParagraph.maxIntrinsicWidth <= layout.layoutInput.constraints.maxWidth)
            assertFalse(layout.isLineEllipsized(layout.lineCount - 1))
            assertTrue(layout.getLineEnd(layout.lineCount - 1) == label.length)
        }
    }

    @Test fun theStoreKeepsARealFontUntilDeletionAndNeverDeletesOutsideItsDirectory() {
        val input = File(fake.context.cacheDir, "font.ttf")
        fake.context.assets.open(TerminalFont.JETBRAINS.assets.first()).use { input.writeBytes(it.readBytes()) }
        val font = store.importFile(Uri.fromFile(input)).single()
        val file = File(directory, "${importDigest(font.id)}.font")
        assertTrue(file.isFile)
        assertEquals(font.id, store.find(font.id)?.id)
        val outside = File(fake.context.filesDir, "outside.font").apply { writeText("untouched") }
        for (id in listOf("import:../outside:Test", "device:Test", "import:$digest", "import:$digest:", "jetbrains")) {
            assertFalse(store.deleteImported(id))
        }
        assertEquals("untouched", outside.readText())
        assertTrue(runBlocking { host.deleteImportedFont(font) })
        assertFalse(file.exists())
        assertEquals(0, pushes)
    }

    @Test fun theNewFaceLimitDoesNotHideACollectionAlreadyInTheStore() {
        // A collection with 257 indices sharing one face. Its table offsets are relative to the file.
        val ttf = fake.context.assets.open(TerminalFont.JETBRAINS.assets.first()).use { it.readBytes() }
        val count = 257
        val start = 12 + 4 * count
        val data = ByteBuffer.allocate(start + ttf.size).putInt(0x74746366).putInt(0x00010000).putInt(count)
        repeat(count) { data.putInt(start) }
        data.put(ttf)
        repeat(data.getShort(start + 4).toInt()) {
            val offset = start + 12 + 16 * it + 8
            data.putInt(offset, data.getInt(offset) + start)
        }
        val input = File(fake.context.cacheDir, "many.ttc").apply { writeBytes(data.array()) }
        assertThrows(IllegalArgumentException::class.java) { store.importFile(Uri.fromFile(input)) }
        assertTrue(directory.listFiles()!!.isEmpty())
        stored.writeBytes(data.array())
        val id = "import:$digest:JetBrains Mono"
        assertEquals(count, store.find(id)?.faces?.size)
        assertTrue(store.available().any { it.id == id })
    }

    @Test fun oversizedDocumentsStopBeforeCopyOrAtTheFirstExcessByteWhenSizeIsUnknown() {
        val source = File(fake.context.cacheDir, "oversize")
        RandomAccessFile(source, "rw").use { it.setLength(MaxFontBytes + 20) }
        assertThrows(FontTooLarge::class.java) { store.importFile(Uri.fromFile(source)) }
        assertFalse(directory.exists())
        val unknown = Uri.parse("content://test/unknown")
        val stream = source.inputStream()
        shadowOf(fake.context.contentResolver).registerInputStream(unknown, stream)
        assertThrows(FontTooLarge::class.java) { store.importFile(unknown) }
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun styleSelectionLooksBeyondTheFirstFamily() {
        for (slot in FontSlot.entries) {
            val face = importedFace(listOf(TerminalFont.SYSTEM, imported), slot)
            assertEquals(imported, face.family)
            assertEquals(slot.style, face.style)
        }
    }
}

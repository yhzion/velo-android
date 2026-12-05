package io.github.yhzion.velo.ui

import android.app.Application
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.Status
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Remote and This Device icons (#318, SbIconPicker, SetDevice and SbDevicePicker boards): Change Icon… in a remote's
 * menu and in Settings › Remotes opens the icon dialog, Save changes the row's icon at once, Cancel keeps the old one;
 * This Device's screen has a Sidebar icon row whose Change opens the same dialog. The scenes are drawn as the boards
 * are, at Medium, so that their parts can be measured by tag against the spec table on `Main`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class RemoteIconTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val iconRules = FakeRemoteIconRules(parsed = FakeRemoteIconRules.DesignIcons.associate { it.id to it.id })

    /** SbIconPicker: the sidebar of build-server (its icon Server), its `…` menu's Change Icon… opened. */
    private var icons by mutableStateOf(mapOf("build-server" to "server", "nas" to ""))
    private val saved = mutableListOf<Pair<String, String>>()

    private fun host(name: String, icon: String = "") = SidebarHost(Remote("remote:$name", name, "https://$name.example.ts.net", icon),
        UiState(status = "connected", server = name, sessions = listOf(SessionInfo("session:$name", "main", listOf(TabInfo("t1", label = "zsh", active = true)))),
            session = "session:$name", window = "t1"),
        ActivityReadState(), active = name == "build-server", removed = false)

    private fun actions() = SidebarActions(
        toggleSidebar = {}, openSettings = {}, openPalette = {}, openDevice = {},
        selectRemote = {}, newSession = {}, renameRemote = {}, removeRemote = {}, remoteDetails = {}, addRemote = {},
        found = emptyList(), addFound = {},
        selectSession = { _, _ -> }, newTab = { _, _ -> }, renameSession = { _, _ -> }, closeSession = { _, _ -> },
        selectTab = { _, _ -> }, renameTab = { _, _ -> }, moveTab = { _, _, _ -> }, closeTab = { _, _ -> },
        toggleDock = {},
        changeRemoteIcon = { remote, icon ->
            saved += remote.id to icon
            icons = icons + (remote.label to icon)
        },
    )

    private var size by mutableStateOf(UiSize.Medium)
    private lateinit var view: View

    @Composable
    private fun Frame(content: @Composable () -> Unit) {
        view = LocalView.current
        val layer = remember { OverlayLayer() }
        CompositionLocalProvider(LocalRemoteIconRules provides iconRules, LocalRemoteTapRules provides FakeRemoteTapRules(),
            LocalReorderRules provides FakeReorderRules()) {
            VeloTheme(size) { OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black), content = content) }
        }
    }

    /** The SbIconPicker board: the sidebar 309 wide at 8 from the top, the rail's place beside it. */
    private fun showSidebar(device: DeviceRow = DeviceRow("velo-fold8", "Running", "Running", TailnetChip("Connected", Status.Ok))) {
        compose.setContent {
            Frame {
                Box(Modifier.offset(y = 8.dp).size(309.dp, 878.dp)) { Sidebar(device, icons.map { (name, icon) -> host(name, icon) }, Modifier.fillMaxSize(), actions()) }
            }
        }
        compose.waitForIdle()
    }

    private fun openIconDialog(name: String = "build-server") {
        compose.onNodeWithTag("remote-menu-$name").performClick()
        compose.onNodeWithText("Change Icon…").performClick()
        compose.waitForIdle()
    }

    private fun cell(id: String) = compose.onNodeWithTag("remote-icon-$id")

    @Test fun changeIconOpensTheDialogOnTheRemotesCurrentIcon() {
        showSidebar()
        openIconDialog()
        compose.onNodeWithTag("remote-icon-dialog-title", useUnmergedTree = true).assert(hasText("Icon for build-server"))
        for (icon in FakeRemoteIconRules.DesignIcons) {
            cell(icon.id).assert(hasText(icon.label, substring = false))
            if (icon.id == "server") cell(icon.id).assertIsSelected() else cell(icon.id).assertIsNotSelected()
        }
    }

    @Test fun saveChangesTheRowsIconAtOnce() {
        showSidebar()
        val before = rowIcon("build-server")
        openIconDialog()
        cell("globe").performClick()
        cell("globe").assertIsSelected()
        cell("server").assertIsNotSelected()
        compose.onNodeWithTag("remote-icon-dialog-confirm", useUnmergedTree = true).performClick()
        compose.waitForIdle()

        assertEquals(listOf("remote:build-server" to "globe"), saved)
        compose.onNodeWithTag("remote-icon-dialog").assertDoesNotExist()
        assertTrue("the row draws the new icon", !before.contentEquals(rowIcon("build-server")))
        assertTrue("the row asks the rules about its new value", "globe" to false in iconRules.asked)
    }

    @Test fun cancelKeepsTheOldIcon() {
        showSidebar()
        openIconDialog()
        cell("globe").performClick()
        compose.onNodeWithTag("remote-icon-dialog-cancel", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertEquals(emptyList<Pair<String, String>>(), saved)
        compose.onNodeWithTag("remote-icon-dialog").assertDoesNotExist()
        // Opened again, it starts on the saved icon, not the one picked before Cancel.
        openIconDialog()
        cell("server").assertIsSelected()
    }

    @Test fun aRemoteWithNoIconChosenDrawsWhatTheRulesMakeOfIt() {
        icons = mapOf("build-server" to "")
        showSidebar()
        assertTrue("" to false in iconRules.asked)
        openIconDialog()
        cell("laptop").assertIsSelected()
    }

    @Test fun thisDeviceRowDrawsItsChosenIcon() {
        var icon by mutableStateOf("phone")
        compose.setContent {
            Frame { Box(Modifier.size(309.dp, 878.dp)) { Sidebar(DeviceRow("velo-fold8", "Running", "Running", TailnetChip("Connected", Status.Ok), icon = icon),
                emptyList(), Modifier.fillMaxSize(), actions()) } }
        }
        compose.waitForIdle()
        val phone = iconPixels("this-device-icon")
        icon = "tablet"
        compose.waitForIdle()
        assertTrue("tablet" to true in iconRules.asked)
        assertTrue("the row draws the tablet, not the phone", !phone.contentEquals(iconPixels("this-device-icon")))
    }

    @Test fun everyIconOfTheSetHasADrawableOfItsOwn() {
        val drawables = FakeRemoteIconRules.DesignIcons.map { remoteIconDrawableOf(it.id) }
        assertEquals(12, drawables.toSet().size)
    }

    /** Large on a phone: a quarter of the dialog's row is narrower than a cell, so the cells narrow to it; the tiles stay apart, inside it. */
    @Test fun atLargeTheGridStaysInsideTheDialog() {
        size = UiSize.Large
        showSidebar()
        openIconDialog()
        val grid = bounds("remote-icon-grid")
        for (row in FakeRemoteIconRules.DesignIcons.chunked(4)) {
            val cells = row.map { bounds("remote-icon-${it.id}") }
            assertTrue("inside the grid: $cells in $grid", cells.first().left >= grid.left - 0.5.dp && cells.last().right <= grid.right + 0.5.dp)
            for ((a, b) in cells.zipWithNext()) assertTrue("cells do not overlap: $a $b", b.left >= a.right - 0.5.dp)
            val tiles = row.map { bounds("remote-icon-tile-${it.id}") }
            for ((a, b) in tiles.zipWithNext()) assertTrue("tiles apart: $a $b", b.left - a.right >= 8.dp)
            for (icon in row) {
                val tile = bounds("remote-icon-tile-${icon.id}")
                assertNear("tile stays square", tile.width, tile.height)
            }
        }
    }

    @Test fun theGridIsARadioGroupNamedIcon() {
        showSidebar()
        openIconDialog()
        compose.onNodeWithTag("remote-icon-grid", useUnmergedTree = true)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Icon")))
        for (icon in FakeRemoteIconRules.DesignIcons) {
            cell(icon.id).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }
        // Each cell is named by its label alone: the tile's icon says nothing.
        val words = cell("mini").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)?.map { it.text }
        assertEquals(listOf("Mini PC"), words)
    }

    // #330: the grid tells a screen reader its rows and columns, as the screen shows them.

    // Read as a screen reader gets them (AccessibilityNodeInfo), not the semantics given: Compose fills a selectable
    // group's items with a place of its own, which must not replace the grid's.
    private fun collection(): Pair<Int, Int> {
        val id = compose.onNodeWithTag("remote-icon-grid", useUnmergedTree = true).fetchSemanticsNode().id
        return compose.runOnIdle { Speech.node(view, id).collectionInfo.let { it.rowCount to it.columnCount } }
    }

    private fun place(id: String): List<Int> {
        val node = cell(id).fetchSemanticsNode().id
        return compose.runOnIdle { Speech.node(view, node).collectionItemInfo.let { listOf(it.rowIndex, it.rowSpan, it.columnIndex, it.columnSpan) } }
    }

    @Test fun theGridSaysThreeRowsOfFourColumns() {
        showSidebar()
        openIconDialog()
        assertEquals(3 to 4, collection())
        // Each cell says the place the core gave for it: Storage, the eighth, is row 2, column 4.
        assertEquals(listOf(1, 1, 3, 1), place("storage"))
        assertEquals(listOf(0, 1, 0, 1), place("laptop"))
        assertEquals(listOf(2, 1, 3, 1), place("globe"))
        for ((index, icon) in FakeRemoteIconRules.DesignIcons.withIndex()) {
            val want = FakeRemoteIconRules.DesignGrid.places[index]
            assertEquals("${icon.id} at its place", listOf(want.row, 1, want.column, 1), place(icon.id))
        }
        assertEquals("the grid asks the core for its places at the columns it draws", listOf(4), iconRules.gridAsked.distinct())
    }

    /** The places are the core's, not counted here: a grid that swaps Laptop and Desktop draws and says them swapped. */
    @Test fun theGridDrawsAndSaysThePlacesTheCoreGives() {
        val design = FakeRemoteIconRules.DesignGrid
        iconRules.grids = mapOf(4 to IconGrid(design.rows, design.places.toMutableList().also { it[0] = IconPlace(0, 1); it[1] = IconPlace(0, 0) }, design.columns))
        showSidebar()
        openIconDialog()
        assertEquals(listOf(0, 1, 1, 1), place("laptop"))
        assertEquals(listOf(0, 1, 0, 1), place("desktop"))
        assertTrue("Desktop drawn before Laptop", bounds("remote-icon-desktop").left < bounds("remote-icon-laptop").left)
    }

    /** Large on a 393 phone: the collection's columns are the ones the grid draws, its rows the rows it draws. */
    @Test fun atLargeTheCollectionFollowsTheDrawnGrid() {
        size = UiSize.Large
        showSidebar()
        openIconDialog()
        val tops = FakeRemoteIconRules.DesignIcons.map { bounds("remote-icon-${it.id}").top.value.roundToInt() }
        val drawnRows = tops.distinct().size
        val drawnColumns = tops.count { it == tops.first() }
        assertEquals(drawnRows to drawnColumns, collection())
        assertEquals(listOf(drawnColumns), iconRules.gridAsked.distinct())
    }

    /** SbIconPicker: the dialog's parts as the spec table gives them, at Medium. */
    @Test fun theDialogMeetsTheSpecTable() {
        showSidebar()
        openIconDialog()
        val dialog = bounds("remote-icon-dialog")
        assertNear("dialog width (393 less 8 each side)", 377.dp, dialog.width)
        val grid = bounds("remote-icon-grid")
        val cells = FakeRemoteIconRules.DesignIcons.map { bounds("remote-icon-${it.id}") }
        for (cell in cells) assertNear("cell width", 76.dp, cell.width)
        for (icon in FakeRemoteIconRules.DesignIcons) {
            val tile = bounds("remote-icon-tile-${icon.id}")
            assertNear("tile width", 52.dp, tile.width)
            assertNear("tile height", 52.dp, tile.height)
            val label = bounds("remote-icon-label-${icon.id}")
            assertNear("tile to label", 6.dp, label.top - tile.bottom)
        }
        // Four columns from edge to edge of the grid, rows 12 apart.
        assertNear("first column at the grid's start", grid.left, cells[0].left)
        assertNear("last column at the grid's end", grid.right, cells[3].right)
        assertNear("rows 12 apart", 12.dp, cells[4].top - cells[0].bottom)
        assertNear("grid inside the padding 20", 20.dp, grid.left - dialog.left)
        // The chosen tile in the accent, the others in the overlay's glass.
        assertEquals(Color(0xFF7FA6F5).toArgb(), tileColor("server"))
        assertEquals(Color(0xFF393D49).toArgb(), tileColor("laptop"))
    }

    /** SetDevice: This Device's screen, with the Sidebar icon row under Node name. */
    @Test fun thisDevicesScreenShowsTheSidebarIconRow() {
        lateinit var host: FakeSettingsHost
        compose.setContent {
            val context = LocalContext.current
            host = remember { FakeSettingsHost(context).apply { tailnetState = TailnetState.Running("velo-fold8", listOf("100.101.12.7")) } }
            Frame { Box(Modifier.width(393.dp)) { TailscaleScreen(host, onBack = {}) } }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("tailscale-icon-label", useUnmergedTree = true).assert(hasText("Sidebar icon"))
        compose.onNodeWithTag("tailscale-icon-value", useUnmergedTree = true).assert(hasText("Phone"))
        compose.onNodeWithTag("tailscale-icon-button").assert(hasText("Change"))
        assertTrue("This Device's icon is parsed as the device's", "phone" to true in iconRules.asked)

        val name = bounds("tailscale-name-row")
        val row = bounds("tailscale-icon-row")
        assertTrue("under Node name", row.top >= name.bottom)
        assertTrue("min height 60", row.height.value >= 60f - 0.5f)
        val glyph = bounds("tailscale-icon-glyph")
        assertNear("icon 20", 20.dp, glyph.width)
        assertNear("start 16", 16.dp, bounds("tailscale-icon-label").left - row.left)
        assertNear("icon to label 12", 12.dp, bounds("tailscale-icon-value").left - glyph.right)
        assertNear("end 8", 8.dp, row.right - bounds("tailscale-icon-button").right)

        // SbDevicePicker: Change opens the dialog for This Device on its icon; Save keeps the new one.
        compose.onNodeWithTag("tailscale-icon-button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("remote-icon-dialog-title", useUnmergedTree = true).assert(hasText("Icon for This Device"))
        cell("phone").assertIsSelected()
        cell("tablet").performClick()
        compose.onNodeWithTag("remote-icon-dialog-confirm", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertEquals("tablet", host.settings.deviceIcon)
        compose.onNodeWithTag("tailscale-icon-value", useUnmergedTree = true).assert(hasText("Tablet"))
        host.settings.saveDeviceIcon("phone")
    }

    /** Settings › Remotes: the saved row's menu has Change Icon… too, and the row draws the chosen icon. */
    @Test fun theSavedRowsMenuChangesTheIconToo() {
        lateinit var host: FakeSettingsHost
        var page by mutableStateOf(0)
        compose.setContent {
            val context = LocalContext.current
            host = remember { FakeSettingsHost(context).apply { saved = listOf(Remote("remote:nas", "nas", "https://nas.example.ts.net")) } }
            Frame { key(page) { SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Remotes)) } }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("saved-remote-icon-nas", useUnmergedTree = true).assertExists()
        val before = iconPixels("saved-remote-icon-nas")
        compose.onNodeWithTag("saved-remote-menu-nas").performClick()
        compose.onNodeWithTag("remote-menu-change-icon").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("remote-icon-dialog-title", useUnmergedTree = true).assert(hasText("Icon for nas"))
        cell("laptop").assertIsSelected()
        cell("storage").performClick()
        compose.onNodeWithTag("remote-icon-dialog-confirm", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertEquals("storage", host.saved.single().icon)
        // The fake's list is a plain field: the page is drawn afresh to read it.
        page++
        compose.waitForIdle()
        assertTrue("the row draws the new icon", !before.contentEquals(iconPixels("saved-remote-icon-nas")))
    }

    private fun rowIcon(name: String) = iconPixels("remote-row-icon-$name")

    private fun iconPixels(tag: String): IntArray {
        val map = compose.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().toPixelMap()
        return IntArray(map.width * map.height) { map[it % map.width, it / map.width].toArgb() }
    }

    private fun tileColor(id: String): Int {
        val map = compose.onNodeWithTag("remote-icon-tile-$id", useUnmergedTree = true).captureToImage().toPixelMap()
        // Inside the corner's curve and clear of the icon's strokes.
        return map[map.width / 2, (map.height * 0.08f).toInt().coerceAtLeast(2)].toArgb()
    }

    private fun bounds(tag: String) = compose.onNode(hasTestTag(tag), useUnmergedTree = true).getBoundsInRoot().let {
        DpRect(it.left, it.top, it.right, it.bottom)
    }

    private data class DpRect(val left: Dp, val top: Dp, val right: Dp, val bottom: Dp) {
        val width get() = right - left
        val height get() = bottom - top
    }

    private fun assertNear(what: String, want: Dp, got: Dp) =
        assertTrue("$what: want $want, got $got", abs(want.value - got.value) <= 0.75f)
}

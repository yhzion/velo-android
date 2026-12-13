package io.github.yhzion.velo.fidelity

import io.github.yhzion.velo.ui.FakeTypingFeelRules
import io.github.yhzion.velo.ui.LocalTypingFeelRules
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.performScrollTo
import io.github.yhzion.velo.ui.SettingsCategory
import io.github.yhzion.velo.ui.SettingsLevel
import io.github.yhzion.velo.ui.SilenceNote
import io.github.yhzion.velo.ui.TryHint
import org.robolectric.RuntimeEnvironment
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.ui.BoardKeyRules
import io.github.yhzion.velo.ui.LocalKeyLayoutRules
import io.github.yhzion.velo.ui.FakeRemoteIconRules
import io.github.yhzion.velo.ui.LocalRemoteIconRules
import io.github.yhzion.velo.ui.RailPosition
import io.github.yhzion.velo.ui.SettingsPanel
import io.github.yhzion.velo.ui.SettingsRoute
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * No direct child of a scrollable container becomes an unintended TalkBack focus stop (#336).
 *
 * TalkBack treats a direct child of a scrollable `ScrollView` as a top-level scroll item and makes
 * it accessibility-focusable whenever `hasNonActionableSpeakingChildren` returns true. That helper
 * falls back to inspecting invisible non-actionable children for `text` or `contentDescription`
 * without checking `isImportantForAccessibility`. A standalone `Text` hidden with only
 * `semantics { hideFromAccessibility() }` (not inside a focusable or merging control) keeps its
 * `text` on the `AccessibilityNodeInfo`, so TalkBack focuses the whole scrollable page wrapper
 * (`settings-detail` / `appearance-content`), places it last out of traversal order, and scrolls
 * the page to the bottom when moving forward from it.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class SettingsScrollFocusTest(private val width: ScanWidth) {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Before fun screenReaderOn() {
        width.apply()
        val manager = ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        shadowOf(manager).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun noSceneHasNonActionableHiddenTextThatMakesAScrollItemFocusable() {
        val names = FidelityScenes.keys.toList()
        var current by mutableStateOf(names.first())
        lateinit var view: View
        compose.setContent {
            CompositionLocalProvider(LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                view = LocalView.current
                Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                    key(current) { FidelityScenes.getValue(current)() }
                }
            }
        }
        val focusableScrollChildren = linkedSetOf<String>()
        val unownedSpeaking = linkedSetOf<String>()
        for (name in names) {
            current = name
            ScrollSweep(compose, view).sweep {
                focusableScrollChildren += scrollChildrenWithSpeakingDescendants(view).map { "$name: $it" }
                unownedSpeaking += unownedNonActionableSpeakingNodes(view).map { "$name: $it" }
            }
        }
        assertTrue(
            "Direct child of a ScrollView becomes a TalkBack focus stop at $width:\n" + focusableScrollChildren.joinToString("\n"),
            focusableScrollChildren.isEmpty(),
        )
        assertTrue(
            "Non-actionable node outside a focus stop still carries text/description at $width:\n" + unownedSpeaking.joinToString("\n"),
            unownedSpeaking.isEmpty(),
        )
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun openingAppearanceFollowsReadingOrder() {
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            val context = LocalContext.current
            val host = remember {
                FakeSettingsHost(context).apply {
                    settings.saveRailPosition(RailPosition.Dynamic)
                }
            }
            val layer = remember { OverlayLayer() }
            VeloTheme(UiSize.Medium) {
                CompositionLocalProvider(LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                    OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black).semantics { testTagsAsResourceId = true }) {
                        SettingsPanel(host, onClose = {}, start = SettingsRoute())
                    }
                }
            }
        }
        compose.waitForIdle()
        if (width == ScanWidth.Phone) {
            compose.onNodeWithTag("settings-nav-appearance").performClick()
            compose.waitForIdle()
        }
        val scrollNodes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNodes()
        assertTrue("Appearance has a vertical scroll container", scrollNodes.isNotEmpty())
        val detailScroll = scrollNodes.last()
        val axis = detailScroll.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)!!
        // Auxiliary regression guard: Robolectric has no TalkBack service to trigger auto-scroll, so this check alone would not fail for #336.
        assertEquals("Appearance opens scrolled to the top at $width", 0f, axis.value(), 0.01f)

        val badScrollChildren = compose.runOnIdle { scrollChildrenWithSpeakingDescendants(view) }
        assertTrue("No ScrollView child is a TalkBack focus stop at $width:\n${badScrollChildren.joinToString("\n")}", badScrollChildren.isEmpty())

        val order = compose.runOnIdle { readingOrder(view) }
        // Auxiliary regression guard: Compose already omits non-screenReaderFocusable wrappers from traversalBefore, so Robolectric alone would not fail here for #336.
        assertFalse("settings-detail is never in the reading order", "settings-detail" in order)
        assertFalse("appearance-content is never in the reading order", "appearance-content" in order)
        val expected = if (width == ScanWidth.Phone) {
            listOf(
                "settings-back",
                "settings-page-title",
                "settings-close",
                "appearance-interface-header",
                "appearance-size-label",
            )
        } else {
            listOf(
                "settings-page-title",
                "appearance-interface-header",
                "appearance-size-label",
            )
        }
        val start = order.indexOf(expected.first())
        assertTrue("Expected prefix $expected at $width in:\n${order.joinToString("\n")}",
            start >= 0 && order.subList(start, minOf(start + expected.size, order.size)) == expected)
        if (width == ScanWidth.Phone) {
            assertEquals("Back is the very first stop on phone", "settings-back", order.first())
        }
        assertHidden(view, mapOf("appearance-font-size-label" to "Font size", "appearance-font-size-value" to "13"))
        compose.onNodeWithTag("appearance-highlight-row").performClick()
        assertHidden(view, mapOf("appearance-highlight-value" to "Accent"))
        if (width == ScanWidth.Phone) repeat(2) { compose.onNodeWithTag("settings-back").performClick() }
        compose.onNodeWithTag("settings-nav-workspace").performClick()
        val workspaceOrder = compose.runOnIdle { readingOrder(view) }
        // Layout rows precede Minimized windows in reading order.
        val railLabel = workspaceOrder.indexOf("workspace-rail-position-label")
        val switchAction = workspaceOrder.indexOf("workspace-rail-switch-action-menu")
        val minimized = workspaceOrder.indexOf("workspace-minimized-menu")
        assertTrue("Rail position ($railLabel) -> Switch action ($switchAction) -> Minimized windows ($minimized) in $workspaceOrder",
            railLabel in 0 until switchAction && switchAction < minimized)
        assertHidden(view, mapOf("workspace-rail-switch-action-label" to "Switch action", "workspace-minimized-label" to "Minimized windows"))
    }

    // Keep the original all-scene scan at the board sizes. Also sweep Settings at the two actual Fold sizes,
    // checking the page before scrolling: an empty page or one left at its parent can pass a speech scan.
    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun theSettingsScenesOpenTheirOwnPagesWithoutExtraFocusStops() {
        foldSize()
        val titles = mapOf(
            "appearance" to "Appearance", "workspace" to "Workspace", "keyboard" to "Keyboard",
            "notif" to "Notifications", "remotes" to "Remotes", "about" to "About",
            "highlight" to "Highlight color", "cursor" to "Cursor", "font" to "Terminal font",
            "keybar" to "Key bar", "keyboard-one-row" to "Key bar", "macros" to "Macros",
            "keyfeel" to "Key feel & sounds", "tap-gestures" to "Tap gestures", "alert-types" to "Alert types",
            "alerts" to "Alert types", "remote-details" to "studio-mac", "tailscale" to "Tailscale",
            "tailscale-cant-connect" to "Tailscale", "ssh" to SettingsLevel.SshKey.title,
            "updates" to "Updates", "licenses" to "Open source licenses", "license" to "Ghostty (libghostty-vt)",
        )
        var scene by mutableStateOf("settings-home")
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                key(scene) { SettingsScenes.getValue(scene)() }
            }
        }
        for (name in SettingsScenes.keys) {
            scene = name
            val id = name.removePrefix("settings-")
            val title = when {
                id == "home" || id == "search" -> if (width == ScanWidth.Phone) "Settings" else "Appearance"
                id.startsWith("typing-") -> "Key feel & sounds"
                id.startsWith("rail-") -> "Workspace"
                id == "add-remote" -> "Remotes"
                else -> titles.getValue(id)
            }
            compose.onNodeWithTag("settings-page-title", true).assertTextEquals(title).assertIsDisplayed()
            when (id) {
                "search" -> compose.onNodeWithTag("settings-search-hit-cursor").assertHasClickAction().assertIsDisplayed()
                "remote-details" -> {
                    compose.awaitHostKeyRow()
                    compose.onNodeWithTag("remote-details-diagnostics-group", true).assertIsDisplayed()
                }
                "keyboard-one-row" -> segment("keyboard-layout-one-row").assertIsDisplayed().assertIsSelected()
                "alerts" -> compose.onNodeWithTag("alert-work-completed-sound-row").assertIsEnabled()
                "alert-types" -> compose.onNodeWithTag("alert-work-completed-sound-row").assertIsNotEnabled()
                "add-remote" -> compose.onNodeWithTag("add-remote-dialog", true).assertIsDisplayed()
            }
            if (id.startsWith("rail-")) checkRail(id)
            if (id.startsWith("typing-")) checkTyping(id)
            ScrollSweep(compose, view).sweep {
                val bad = scrollChildrenWithSpeakingDescendants(view) + unownedNonActionableSpeakingNodes(view)
                assertTrue("$name: $bad", bad.isEmpty())
            }
        }
    }

    private fun segment(tag: String) = compose.onNode(isSelectable() and hasAnyDescendant(hasTestTag(tag)), useUnmergedTree = true)

    private fun checkRail(id: String) {
        val side = if (id == "rail-right") "right" else "dynamic"
        segment("workspace-rail-position-$side-option").assertIsSelected()
        val menu = compose.onNodeWithTag("select-menu", true)
        if (id == "rail-right" || id == "rail-dynamic") {
            menu.assertDoesNotExist()
            if (id == "rail-dynamic") compose.onNodeWithTag("workspace-rail-switch-action-menu").assertTextEquals("Double tap rail")
            return
        }
        menu.assertIsDisplayed()
        val shake = compose.onNodeWithTag("select-menu-option-shake")
        if (id == "rail-no-sensor") {
            shake.assertIsNotEnabled()
            compose.onNodeWithTag("select-menu-option-long-press-sidebar").assertIsSelected().assertTextEquals("Hold sidebar button")
        } else {
            shake.assertIsEnabled()
            compose.onNodeWithTag("select-menu-option-double-tap-rail").assertIsSelected()
        }
    }

    private fun checkTyping(id: String) {
        val (note, hint) = when (id) {
            "typing-vibrate" -> SilenceNote.Vibrate to TryHint.Vibrate
            "typing-mute" -> SilenceNote.Muted to TryHint.Muted
            "typing-paused" -> SilenceNote.Paused to TryHint.Paused
            "typing-off" -> SilenceNote.None to TryHint.OnlyMove
            "typing-sound", "typing-sounds-off" -> SilenceNote.None to TryHint.Press
            else -> error(id)
        }
        val warning = compose.onNodeWithTag("keyboard-silence-note")
        if (note == SilenceNote.None) warning.assertDoesNotExist() else warning.assertTextEquals(checkNotNull(note.words))
        compose.onNodeWithTag("keyboard-try-hint", true).assertTextEquals(hint.words)
        val sounds = compose.onNodeWithTag("keyboard-key-sounds-row")
        val haptics = compose.onNodeWithTag("keyboard-haptics-row")
        if (id == "typing-off" || id == "typing-sounds-off") sounds.assertIsOff() else sounds.assertIsOn()
        if (id == "typing-off") haptics.assertIsOff() else haptics.assertIsOn()
    }

    private fun foldSize() = RuntimeEnvironment.setQualifiers(
        if (width == ScanWidth.Phone) "w393dp-h852dp-420dpi" else "w900dp-h760dp-420dpi",
    )

    @Test fun theLongestRailChoiceAndTheScrollingAppearanceTitleFitTheirPages() {
        foldSize()
        val cover = width == ScanWidth.Phone
        val name = if (cover) "settings-rail-no-sensor" else "settings-appearance"
        compose.setContent { SettingsScenes.getValue(name)() }
        fun bounds(tag: String) = compose.onNodeWithTag(tag, true).getUnclippedBoundsInRoot()
        if (cover) {
            val height = bounds("workspace-content").height.value
            assertTrue("Workspace: $height dp", height <= 700f)
            val label = bounds("workspace-rail-switch-action-label")
            val menu = bounds("workspace-rail-switch-action-menu")
            assertTrue("$label beside $menu", label.right <= menu.left && label.bottom > menu.top && menu.bottom > label.top)
        } else {
            val viewport = bounds("settings-detail").height
            val content = bounds("appearance-content").bottom - bounds("settings-page-title").top
            val margin = bounds("appearance-content").bottom - bounds("appearance-terminal-group").bottom
            assertEquals("Appearance bottom inset", 24f, margin.value, .5f)
            assertTrue("Appearance: $content in $viewport", content <= viewport * 1.1f)
        }
    }

    @Test fun smallNavigationRowsOpenTheirPageAndBackReturnsToTheParent() {
        foldSize()
        compose.setContent {
            val context = LocalContext.current
            val host = remember { FakeSettingsHost(context) }
            VeloTheme(UiSize.Small) {
                CompositionLocalProvider(LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides BoardKeyRules,
                    LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                    OverlayLayerBox(remember { OverlayLayer() }, Modifier.fillMaxSize()) { SettingsPanel(host, onClose = {}) }
                }
            }
        }
        fun open(tag: String) {
            val row = compose.onNodeWithTag(tag, true).performScrollTo().assertIsDisplayed().assertHasClickAction()
            val height = row.getUnclippedBoundsInRoot().height.value
            assertTrue("$tag is $height dp tall", height >= 48f)
            row.performClick()
        }
        fun page(title: String) = compose.onNodeWithTag("settings-page-title", true).assertTextEquals(title).assertIsDisplayed()
        val rows = mapOf(
            SettingsLevel.Highlight to "appearance-highlight", SettingsLevel.Font to "appearance-font",
            SettingsLevel.Cursor to "appearance-cursor", SettingsLevel.KeyBar to "keyboard-key-bar-nav",
            SettingsLevel.Macros to "keyboard-macros-nav", SettingsLevel.KeyFeel to "keyboard-key-feel-nav",
            SettingsLevel.TapGestures to "keyboard-tap-gestures-nav", SettingsLevel.AlertTypes to "notifications-alert-types-nav",
            SettingsLevel.Device to "remotes-tailscale", SettingsLevel.SshKey to "remotes-ssh-key",
            SettingsLevel.Updates to "about-updates", SettingsLevel.Licenses to "about-licenses",
        )
        for (category in SettingsCategory.entries) {
            open("settings-nav-${category.id}")
            page(category.title)
            for ((level, row) in rows.filterKeys { it.category == category }) {
                open("$row-row")
                page(level.title)
                val back = compose.onNodeWithTag("settings-back")
                if (width == ScanWidth.Unfolded) back.assertTextEquals(category.title)
                back.performClick()
                page(category.title)
            }
            if (width == ScanWidth.Phone) compose.onNodeWithTag("settings-back").performClick()
        }
    }

    private fun assertHidden(view: View, expectedHiddenLabels: Map<String, String>) {
        val capturedByTag = compose.taggedNodes().associateBy { it.tag }
        for ((tag, words) in expectedHiddenLabels) {
            assertEquals("$tag keeps its fidelity-capture text at $width", words, capturedByTag[tag]?.text)
            val id = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().id
            val info = compose.runOnIdle { view.accessibilityNodeProvider?.createAccessibilityNodeInfo(id) }
            assertTrue(
                "$tag exposes no AccessibilityNodeInfo text at $width, got text=${info?.text}, desc=${info?.contentDescription}",
                info == null || !hasAnySpokenField(info),
            )
        }
    }

    /** Matches TalkBack's check that stops recursion into focusable/clickable/screen-reader-focusable subtrees. */
    private fun isActionableOrFocusable(info: AccessibilityNodeInfo): Boolean =
        info.isScreenReaderFocusable || info.isFocusable || info.isClickable || info.isLongClickable || info.isCheckable

    private fun hasAnySpokenField(info: AccessibilityNodeInfo): Boolean =
        !info.text.isNullOrEmpty() || !info.contentDescription.isNullOrEmpty() || !info.stateDescription.isNullOrEmpty()

    /**
     * Replicates TalkBack's `AccessibilityNodeInfoUtils.hasNonActionableSpeakingChildren`:
     * first walks visible non-actionable children, then falls back to invisible non-actionable
     * children with non-empty text/contentDescription regardless of `isImportantForAccessibility`.
     */
    private fun nonActionableSpeakingDescendants(view: View, id: Int, path: String): List<String> {
        val provider = view.accessibilityNodeProvider ?: return emptyList()
        val info = provider.createAccessibilityNodeInfo(id) ?: return emptyList()
        val found = mutableListOf<String>()
        val children = (0 until info.childCount).mapNotNull { c ->
            Speech.childVirtualId(info, c)?.let { cid -> provider.createAccessibilityNodeInfo(cid)?.let { cid to it } }
        }
        for ((cid, child) in children) {
            if (!child.isVisibleToUser || isActionableOrFocusable(child)) continue
            val name = child.viewIdResourceName ?: "#$cid"
            if (hasAnySpokenField(child)) {
                found += "visible $path/$name (text=${child.text}, desc=${child.contentDescription})"
            } else {
                found += nonActionableSpeakingDescendants(view, cid, "$path/$name")
            }
        }
        if (found.isNotEmpty()) return found
        for ((cid, child) in children) {
            if (child.isVisibleToUser || isActionableOrFocusable(child)) continue
            val name = child.viewIdResourceName ?: "#$cid"
            if (hasAnySpokenField(child)) {
                found += "invisible $path/$name (text=${child.text}, desc=${child.contentDescription})"
            }
        }
        return found
    }

    /** Direct children of any scrollable container that TalkBack would treat as focusable top-level scroll items. */
    private fun scrollChildrenWithSpeakingDescendants(view: View): List<String> {
        val provider = view.accessibilityNodeProvider ?: return emptyList()
        val bad = mutableListOf<String>()
        fun walk(id: Int) {
            val info = provider.createAccessibilityNodeInfo(id) ?: return
            if (info.isScrollable) {
                for (c in 0 until info.childCount) {
                    val cid = Speech.childVirtualId(info, c) ?: continue
                    val child = provider.createAccessibilityNodeInfo(cid) ?: continue
                    if (child.isVisibleToUser && !isActionableOrFocusable(child)) {
                        val childName = child.viewIdResourceName ?: "#$cid"
                        val hits = nonActionableSpeakingDescendants(view, cid, childName)
                        if (hits.isNotEmpty()) {
                            bad += "${info.viewIdResourceName ?: info.className} -> $childName via ${hits.joinToString(", ")}"
                        }
                    }
                }
            }
            for (c in 0 until info.childCount) Speech.childVirtualId(info, c)?.let(::walk)
        }
        walk(AccessibilityNodeProvider.HOST_VIEW_ID)
        return bad
    }

    /** Any non-actionable node outside a focus stop that still exposes text/description/state on its AccessibilityNodeInfo. */
    private fun unownedNonActionableSpeakingNodes(view: View): List<String> {
        val provider = view.accessibilityNodeProvider ?: return emptyList()
        val found = mutableListOf<String>()
        fun walk(id: Int) {
            val info = provider.createAccessibilityNodeInfo(id) ?: return
            if (isActionableOrFocusable(info)) return
            if (hasAnySpokenField(info)) {
                found += "${info.viewIdResourceName ?: "#$id"} (vis=${info.isVisibleToUser}, imp=${info.isImportantForAccessibility}, text=${info.text}, desc=${info.contentDescription})"
            }
            for (c in 0 until info.childCount) Speech.childVirtualId(info, c)?.let(::walk)
        }
        walk(AccessibilityNodeProvider.HOST_VIEW_ID)
        return found
    }

    /** The tags of nodes in Compose's screen-reader traversal chain (`EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL`). */
    private fun readingOrder(view: View): List<String> {
        val provider = view.accessibilityNodeProvider ?: return emptyList()
        val before = mutableMapOf<Int, Int>()
        val tags = mutableMapOf<Int, String>()
        fun walk(id: Int) {
            val info = provider.createAccessibilityNodeInfo(id) ?: return
            tags[id] = info.viewIdResourceName ?: "#$id"
            info.extras.getInt(TraversalBefore, -1).takeIf { it >= 0 }?.let { before[id] = it }
            for (c in 0 until info.childCount) Speech.childVirtualId(info, c)?.let(::walk)
        }
        walk(AccessibilityNodeProvider.HOST_VIEW_ID)
        var node = (before.keys - before.values.toSet()).singleOrNull() ?: return emptyList()
        val order = mutableListOf(node)
        while (true) node = before[node]?.takeIf { it !in order }?.also(order::add) ?: break
        return order.map { tags[it] ?: "#$it" }
    }

    companion object {
        private const val TraversalBefore = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun widths() = ScanWidth.parameters()
    }
}

package io.github.yhzion.velo.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.OpenSourceLicenses
import io.github.yhzion.velo.findLicense
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.ui.theme.SettingsPanelSurface
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A notice in blocks, as the ones in the APK are. */
private const val NOTICE = """
    MIT License

    Copyright (c) 2024 Example Contributors

    Permission is hereby granted, free of charge, to any person obtaining a copy of this software.
    THE SOFTWARE IS PROVIDED "AS IS".
"""

/**
 * Open source licenses (#923): the list and a collection's page are searched by a project's name, version or license,
 * and the X clears the words; a row and a project's home page link keep a touch target at the smallest size; and the
 * frame of a license's text is a group's border (#917).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class LicenseSearchTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private fun SemanticsNode.tag() = config.getOrNull(SemanticsProperties.TestTag)
    private val row = SemanticsMatcher("a license row") { it.tag()?.startsWith("license-row-") == true }

    /** The license rows drawn, by their component's id. */
    private fun rows(): Set<String> = compose.onAllNodes(row).fetchSemanticsNodes().map { it.tag()!!.removePrefix("license-row-") }.toSet()

    /** The text field of the search tagged [tag]. */
    private fun search(tag: String) = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)

    private fun show(route: SettingsRoute) {
        compose.setContent {
            val context = LocalContext.current
            val fake = remember { FakeSettingsHost(context) }
            val session = rememberSettingsSession(route)
            SettingsShellFrame(fake, fake, FoldedWidth, session, start = route)
        }
        compose.waitForIdle()
    }

    @Test fun theListIsFoundByNameVersionAndLicenseAndTheXClearsTheWords() {
        show(SettingsRoute(SettingsCategory.About, SettingsLevel.Licenses))
        val every = OpenSourceLicenses.all.map { it.id }.toSet()
        assertEquals(every, rows())
        compose.onNodeWithTag("licenses-intro").assertExists()

        search("licenses-search").performTextInput("ghostty")
        assertEquals("by its name", setOf("ghostty"), rows())
        compose.onNodeWithTag("licenses-intro").assertDoesNotExist()

        compose.onNodeWithContentDescription("Clear search").performClick()
        assertEquals("the X clears the words", every, rows())
        compose.onNodeWithTag("licenses-intro").assertExists()

        search("licenses-search").performTextInput("Apache")
        assertEquals("by its license, whatever the case",
            OpenSourceLicenses.all.filter { it.license.contains("Apache", ignoreCase = true) }.map { it.id }.toSet(), rows())
        assertTrue(rows().containsAll(listOf("highway", "androidx", "go-modules")))
        assertFalse("ghostty" in rows())

        search("licenses-search").performTextReplacement("2.304")
        assertEquals("by its version", setOf("jetbrains-mono"), rows())

        search("licenses-search").performTextReplacement("zig mit")
        assertEquals("by its name and its license together", setOf("zig"), rows())

        search("licenses-search").performTextReplacement("   ")
        assertEquals("only spaces find every project", every, rows())

        search("licenses-search").performTextReplacement("nothing here")
        assertTrue(rows().isEmpty())
        compose.onNodeWithTag("licenses-none").assertTextEquals("No license matches \"nothing here\".")
    }

    @Test fun theGoModulesPageHasItsOwnSearch() {
        val modules = findLicense("go-modules")!!
        show(SettingsRoute(SettingsCategory.About, SettingsLevel.License, license = "go-modules"))
        assertEquals(modules.parts.map { it.id }.toSet(), rows())

        search("license-parts-search").performTextInput("Apache-2.0")
        assertEquals(modules.parts.filter { it.license.contains("Apache-2.0") }.map { it.id }.toSet(), rows())
        assertTrue("go:gvisor.dev/gvisor" in rows())

        search("license-parts-search").performTextReplacement("v0.58.0")
        assertEquals(setOf("go:golang.org/x/crypto"), rows())

        search("license-parts-search").performTextReplacement("nothing here")
        assertTrue(rows().isEmpty())
        compose.onNodeWithTag("license-parts-none").assertTextEquals("No license matches \"nothing here\".")
    }

    @Test fun theLicenseListSearchClearsAtEveryEdgeAtSmall() = checkClearEdges(UiSize.Small, "licenses-search")
    @Test fun theLicenseListSearchClearsAtEveryEdgeAtMedium() = checkClearEdges(UiSize.Medium, "licenses-search")
    @Test fun thePartsSearchClearsAtEveryEdgeAtSmall() = checkClearEdges(UiSize.Small, "license-parts-search")
    @Test fun thePartsSearchClearsAtEveryEdgeAtMedium() = checkClearEdges(UiSize.Medium, "license-parts-search")

    private fun checkClearEdges(size: UiSize, tag: String) {
        val manager = ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        shadowOf(manager).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        lateinit var view: View
        lateinit var focus: FocusManager
        compose.setContent {
            view = LocalView.current
            focus = LocalFocusManager.current
            VeloTheme(size) {
                if (tag == "licenses-search") {
                    Column(Modifier.verticalScroll(rememberScrollState())) { OpenSourceLicenseList(OpenSourceLicenses.all, {}) }
                } else {
                    val context = LocalContext.current
                    val fake = remember { FakeSettingsHost(context) }
                    LicenseDetail(findLicense("go-modules")!!, {}, Modifier.fillMaxWidth(), fake)
                }
            }
        }
        val input = search(tag)
        val field = input.fetchSemanticsNode().boundsInRoot
        val clear = compose.onNodeWithContentDescription("Clear search")
        clear.assertDoesNotExist()
        input.performTextInput("a")
        val box = clear.fetchSemanticsNode().boundsInRoot
        val density = compose.density.density
        assertTrue("$tag $size: clear is ${box.width / density} x ${box.height / density} dp",
            box.width >= 48 * density && box.height >= 48 * density)
        assertEquals(field, input.fetchSemanticsNode().boundsInRoot)
        assertEquals(box, field.intersect(box))
        assertEquals(if (size == UiSize.Small) 48f else 52f, field.height / density, 0.2f)

        // One pixel outside the X must still focus the input without clearing it (#940).
        compose.runOnIdle { focus.clearFocus() }
        input.assertIsNotFocused().performTouchInput { click(Offset(box.left - field.left - 1f, centerY)) }
        input.assertIsFocused().assertTextEquals("a").performTextInput("b")
        input.assertTextEquals("ab")
        for (edge in listOf(box.centerLeft, box.centerRight - Offset(1f, 0f), box.topCenter, box.bottomCenter - Offset(0f, 1f))) {
            input.performTouchInput { click(edge - field.topLeft) }
            input.assertIsFocused().assertTextEquals("")
            clear.assertDoesNotExist()
            input.performTextInput("ab")
            input.assertTextEquals("ab")
        }

        // A service finds a single button, separate from the editable field, and can clear the query too.
        compose.runOnIdle {
            val button = Speech.focusableNodes(view).single { "Clear search" in it.second }.first
            assertTrue(button.isVisibleToUser && button.isClickable && !button.isEditable)
            assertTrue(view.accessibilityNodeProvider.performAction(Speech.virtualId(button), AccessibilityNodeInfo.ACTION_CLICK, null))
        }
        input.assertTextEquals("")
        clear.assertDoesNotExist()
    }

    @Test fun aLicenseRowKeepsATouchTargetAtTheSmallestSize() {
        var density = 0f
        compose.setContent {
            density = LocalDensity.current.density
            VeloTheme(UiSize.Small) {
                // Scrolled, so that every row is given its height and not the none left at the screen's end.
                Column(Modifier.verticalScroll(rememberScrollState())) { OpenSourceLicenseList(OpenSourceLicenses.all, {}) }
            }
        }
        compose.waitForIdle()
        val drawn = compose.onAllNodes(row).fetchSemanticsNodes()
        assertEquals(OpenSourceLicenses.all.size, drawn.size)
        val shortest = drawn.minOf { it.size.height } / density
        assertTrue("the shortest license row is $shortest dp", shortest >= 48f)
    }

    @Test fun aProjectsHomePageLinkKeepsATouchTargetAtTheSmallestSize() {
        compose.setContent {
            val context = LocalContext.current
            val fake = remember { FakeSettingsHost(context) }
            VeloTheme(UiSize.Small) { LicenseDetail(findLicense("ghostty")!!, {}, Modifier.fillMaxWidth(), fake) }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("license-detail-project-link").assertHeightIsAtLeast(48.dp)
    }

    @Test fun theFrameOfALicenseTextIsTheGroupsEdge() {
        var edge by mutableStateOf(Color.Unspecified)
        var hairline by mutableStateOf(Color.Unspecified)
        compose.setContent {
            val context = LocalContext.current
            val fake = remember { FakeSettingsHost(context).apply { notices = mapOf("notices/third-party/native/ghostty-MIT.txt" to NOTICE) } }
            // On the settings sheet, whose groups have an edge of their own (#917); elsewhere the hairline is it.
            VeloTheme(UiSize.Medium) {
                SettingsPanelSurface(Modifier.fillMaxSize(), fullScreen = true) {
                    edge = VeloTheme.surface.groupEdge
                    hairline = VeloTheme.surface.divider
                    LicenseDetail(findLicense("ghostty")!!, {}, Modifier.fillMaxWidth(), fake)
                }
            }
        }
        compose.waitForIdle()
        val first = compose.onAllNodesWithTag("license-detail-text", useUnmergedTree = true)[0]
        val pixels = first.captureToImage().toPixelMap()
        // Half-way down the block's left side, where the frame's line runs straight.
        val onTheLine = pixels[0, pixels.height / 2]
        assertFalse("the sheet's group edge is a colour of its own, $edge and $hairline", near(edge, hairline))
        assertTrue("the frame's line is $onTheLine, the group's edge $edge", near(edge, onTheLine))
        assertFalse("the frame is not drawn in the hairline $hairline", near(hairline, onTheLine))
    }

    private fun near(one: Color, other: Color) =
        abs(one.red - other.red) < 0.03f && abs(one.green - other.green) < 0.03f && abs(one.blue - other.blue) < 0.03f
}

package io.github.yhzion.velo

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Looper
import android.provider.Settings.Global
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalMap
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.FakeGlobalTabRules
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges
import io.github.yhzion.velo.ui.AppearanceFadeMillis
import io.github.yhzion.velo.ui.AppearanceHoldMillis
import io.github.yhzion.velo.ui.FakeRemoteIconRules
import io.github.yhzion.velo.ui.LocalPageScroll
import io.github.yhzion.velo.ui.LocalSettingsSession
import io.github.yhzion.velo.ui.NativeRemoteIconRules
import io.github.yhzion.velo.ui.RecordingAppearancePictures
import io.github.yhzion.velo.ui.SplashSeen
import io.github.yhzion.velo.ui.searchInput
import io.github.yhzion.velo.ui.theme.LocalShownSetting
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloColors
import io.github.yhzion.velo.ui.theme.VeloPalettes
import io.github.yhzion.velo.ui.theme.rootColors
import io.github.yhzion.velo.updates.UpdateSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.util.ReflectionHelpers

/** Transparent bars look onto the current screen. The IME resize fill stays on app chrome. */
@RunWith(RobolectricTestRunner::class)
@Config(application = VeloApplication::class, qualifiers = "w393dp-h894dp-night-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class MainWindowAppearanceTest {
    // MainActivity owns the window. Let the rule drive its recompositions even when a previous
    // Robolectric test left the shared Compose dispatcher waiting for a callback.
    @get:Rule val compose = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<VeloApplication>()
    private val seen = SplashSeen.inProcess
    private lateinit var host: AppController
    /** What a switch would copy (#1116): a stand-in, as Robolectric has no screen to copy; only the tests that turn animations on reach it. */
    private val pictures = RecordingAppearancePictures()

    @Before fun startInLight() {
        UpdateSettings.setAutomatic(app, false)
        // Animations off: a switch is immediate (#1116), so the tests that switch on a live screen read its result at once.
        Global.putFloat(app.contentResolver, Global.ANIMATOR_DURATION_SCALE, 0f)
        host = AppController(app, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules(),
            appearancePictures = pictures)
        pictures.pictured = { host.appearanceFade.pictured.isNotEmpty() }
        assertTrue(host.saved.isEmpty())
        ReflectionHelpers.setField(app.controller, "value", host)
        app.controller.acquire(this)
        assertTrue(app.selectAppColorScheme(host.settings, AppColorScheme.Light))
    }

    @After fun release() {
        SplashSeen.inProcess = seen
        app.controller.release(this, forGood = true)
    }

    private fun MainActivity.checkWindow(lightBars: Boolean, dark: Boolean = false) {
        val root = findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        val fill = (if (dark) VeloPalettes.dark else VeloPalettes.light).chrome.surface.toArgb()
        assertEquals(fill, (root.background as ColorDrawable).color)
        assertEquals(fill, (window.decorView.background as ColorDrawable).color)
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        assertEquals(lightBars, bars.isAppearanceLightStatusBars)
        assertEquals(lightBars, bars.isAppearanceLightNavigationBars)
    }

    @Test fun coldLaunchPreparesBrightIconsForTheBrandedSplashBeforeComposition() {
        SplashSeen.inProcess = false
        val activity = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            activity.get().checkWindow(lightBars = false)
        } finally {
            activity.destroy()
        }
    }

    @Test fun startAndLaunchNoticeSwitchIconContrastWithoutChangingTheAppMode() {
        SplashSeen.inProcess = true
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        fun check(lightBars: Boolean, dark: Boolean = false) {
            compose.runOnIdle {
                assertEquals(if (dark) AppColorScheme.Dark else AppColorScheme.Light, app.appearance.scheme)
                activity.get().checkWindow(lightBars, dark)
            }
        }
        try {
            compose.onNodeWithTag("start-intro").assertExists()
            check(lightBars = false)
            // With no saved host the missing pane's notice covers Start on the chrome surface.
            activity.newIntent(Intent("io.github.yhzion.velo.OPEN_PANE_NOTIFICATION", Uri.parse("velo-pane://open/missing")))
            compose.onNodeWithText("The original pane is unavailable.").assertExists()
            check(lightBars = true)
            assertTrue(app.selectAppColorScheme(host.settings, AppColorScheme.Dark))
            check(lightBars = false, dark = true)
            assertTrue(app.selectAppColorScheme(host.settings, AppColorScheme.Light))
            check(lightBars = true)
            activity.get().onBackPressedDispatcher.onBackPressed()
            compose.onNodeWithTag("start-intro").assertExists()
            check(lightBars = false)
        } finally {
            activity.pause().stop().destroy()
        }
    }

    /** #1115: with Tint with theme on and a look in the appearance's slot, the window takes the tinted chrome; off, the standard one. */
    @Test fun tintWithThemeColorsTheWindowFromTheLookOfTheAppearancesSlot() {
        SplashSeen.inProcess = true
        val settings = host.settings
        assertTrue(settings.applyTerminalPalette(PaletteSlot.Light, terminalPresets.single { it.id == "linen" }))
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        fun fill() = compose.runOnIdle { (activity.get().window.decorView.background as ColorDrawable).color }
        val standard = VeloPalettes.light.chrome.surface.toArgb()
        val appearance = AppAppearance(AppColorScheme.Light, isDark = false)
        try {
            compose.onNodeWithTag("start-intro").assertExists()
            // Off, the look of the slot reaches the marks over the panes and nothing else.
            assertEquals(standard, fill())
            settings.saveTintWithTheme(true)
            val tinted = appearance.rootColors(settings).chrome.surface.toArgb()
            assertTrue("the tint changes the chrome: $tinted", tinted != standard)
            assertEquals(tinted, fill())
            // The other appearance's slot is not the one resolved now.
            assertTrue(settings.applyTerminalPalette(PaletteSlot.Dark, terminalPresets.single { it.id == "harbor" }))
            assertEquals(tinted, fill())
            settings.saveTintWithTheme(false)
            assertEquals(standard, fill())
            // A cold start with the tint on holds the tinted chrome before composition has idled (#1115).
            settings.saveTintWithTheme(true)
            val opened = Robolectric.buildActivity(MainActivity::class.java).create()
            try {
                assertEquals(tinted, compose.runOnIdle { (opened.get().window.decorView.background as ColorDrawable).color })
            } finally {
                opened.destroy()
            }
        } finally {
            activity.pause().stop().destroy()
        }
    }

    /** Draws one frame of the manual clock after the test's own changes, and lets the windows lay it out, as `schemeFold` does. */
    private fun frame() {
        val looper = shadowOf(Looper.getMainLooper())
        looper.idle()
        compose.mainClock.advanceTimeByFrame()
        looper.idleFor(java.time.Duration.ofMillis(16))
        compose.waitForIdle()
    }

    /**
     * #1116: with animations on, a switch keeps the window's fill, its bars and the core's palette as they were until the
     * window shows its picture of the old look. Then the core hears the new slot's look, once, and the window takes the new
     * appearance's fill under the picture.
     */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w393dp-h894dp-notnight-420dpi", shadows = [RemoteIcons::class])
    fun aSwitchKeepsWindowFillAndBarsUntilThePicturesAreUpThenTellsTheCore() {
        SplashSeen.inProcess = true
        val harbor = terminalPresets.single { it.id == "harbor" }
        assertTrue(host.settings.applyTerminalPalette(PaletteSlot.Light, terminalPresets.single { it.id == "paper" }))
        assertTrue(host.settings.applyTerminalPalette(PaletteSlot.Dark, harbor))
        host.addRemote("Workspace", "https://workspace.example.invalid")
        val core = ShadowVeloCore.starts.last()
        fun palettes() = ShadowVeloCore.commandsByCore[core].orEmpty().filter { "terminalPalette" in it }
        Global.putFloat(app.contentResolver, Global.ANIMATOR_DURATION_SCALE, 1f)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val main = activity.get()
            compose.onNodeWithTag("screen-workspace").assertExists()
            compose.runOnIdle { main.checkWindow(lightBars = true) }
            compose.mainClock.autoAdvance = false
            ShadowVeloCore.commandsByCore.clear()
            // What the window and the core had when the old look was copied.
            var atCopy: List<Any>? = null
            pictures.onCopy = {
                atCopy = listOf((main.window.decorView.background as ColorDrawable).color,
                    WindowCompat.getInsetsController(main.window, main.window.decorView).isAppearanceLightStatusBars, palettes())
            }
            assertTrue(app.selectAppColorScheme(host.settings, AppColorScheme.Dark))
            // The choice is the app's at once; the core is told nothing yet.
            assertTrue(app.appearance.isDark)
            assertEquals(emptyList<String>(), palettes())
            repeat(20) { if (palettes().isEmpty()) frame() }
            assertEquals("the Light window was copied before the core heard anything",
                listOf(VeloPalettes.light.chrome.surface.toArgb(), true, emptyList<String>()), atCopy)
            assertEquals(listOf("commit", "copy", "commit with pictures"), pictures.events)
            assertEquals("then the core hears the Dark slot's look once",
                listOf("""{"op":"setting","key":"terminalPalette","value":${harbor.wire()}}"""), palettes())
            frame()
            compose.runOnIdle { main.checkWindow(lightBars = false, dark = true) }
            compose.mainClock.advanceTimeBy(AppearanceFadeMillis + 100)
            assertFalse(host.appearanceFade.active)
            assertEquals("and only once", 1, palettes().size)
        } finally {
            compose.mainClock.autoAdvance = true
            activity.pause().stop().destroy()
            ShadowVeloCore.commandsByCore.clear()
        }
    }

    /** #1116: the Settings sheet, where the switch is tapped, and the screen's window under it are copied and let go together. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun theSettingsSheetAndTheMainWindowRegisterAndReleaseTogether() {
        SplashSeen.inProcess = true
        Global.putFloat(app.contentResolver, Global.ANIMATOR_DURATION_SCALE, 1f)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        val fade = host.appearanceFade
        try {
            val main = activity.get()
            compose.onNodeWithTag("start-intro").assertExists()
            compose.runOnIdle { assertEquals(listOf(main.window), fade.windows) }
            compose.onNodeWithTag("start-settings-link").performClick()
            compose.onNodeWithTag("settings-nav-workspace").assertExists()
            val sheet = latest()
            compose.runOnIdle { assertEquals(setOf(main.window, sheet), fade.windows.toSet()) }
            compose.mainClock.autoAdvance = false
            assertTrue(app.selectAppColorScheme(host.settings, AppColorScheme.Dark))
            repeat(20) { if (fade.pictured.size < 2) frame() }
            assertEquals("each window shows its own picture of the old look", setOf(main.window, sheet), fade.pictured.toSet())
            assertEquals("each was copied once", 2, pictures.copied.size)
            assertEquals(setOf(main.window, sheet), pictures.copied.toSet())
            compose.mainClock.advanceTimeBy(AppearanceHoldMillis + AppearanceFadeMillis)
            assertTrue("and both let it go at the end", fade.pictured.isEmpty())
            assertFalse(fade.active)
            compose.mainClock.autoAdvance = true
            compose.onNodeWithTag("settings-close").performClick()
            compose.onNodeWithTag("screen-settings").assertDoesNotExist()
            compose.runOnIdle { assertEquals("the closed sheet's window is gone from the switch", listOf(main.window), fade.windows) }
        } finally {
            compose.mainClock.autoAdvance = true
            activity.pause().stop().destroy()
        }
    }

    private fun MainActivity.checkOverlay(lightBars: Boolean, dark: Boolean = false): Window = compose.runOnIdle {
        checkWindow(lightBars, dark)
        val dialog = ShadowDialog.getLatestDialog()
        assertTrue(dialog.isShowing)
        val decor = dialog.window!!.decorView as ViewGroup
        val overlay = decor.descendants.filterIsInstance<DialogWindowProvider>().single().window
        assertSame(dialog.window, overlay)
        assertNotSame(window, overlay)
        val bars = WindowCompat.getInsetsController(overlay, decor)
        assertEquals("dialog status and navigation", listOf(lightBars, lightBars),
            listOf(bars.isAppearanceLightStatusBars, bars.isAppearanceLightNavigationBars))
        overlay
    }

    /**
     * Inspect this window alone, including alpha where the window underneath shows through. [bottomX] is where the
     * bottom edge is read, the middle unless given: a scrolling page's own content can pass under the middle.
     */
    private fun Window.checkEdges(
        top: Color, status: Boolean, bottom: Color = top, navigation: Boolean = status,
        left: Color? = null, right: Color? = null, bottomFill: Color? = null, bottomX: Int? = null,
    ) {
        compose.runOnIdle {
            val view = decorView
            assertTrue("window still attached", view.isAttachedToWindow)
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(image))
                assertEquals("top pixel", top.toArgb(), image.getPixel(view.width / 2, 0))
                assertEquals("bottom pixel", bottom.toArgb(), image.getPixel(bottomX ?: (view.width / 2), view.height - 1))
                if (left != null) assertEquals("left pixel", left.toArgb(), image.getPixel(0, view.height / 2))
                if (right != null) assertEquals("right pixel", right.toArgb(), image.getPixel(view.width - 1, view.height / 2))
                if (bottomFill != null) for (x in 1..3) {
                    assertEquals("inside bottom border at $x/4", bottomFill.toArgb(), image.getPixel(view.width * x / 4, view.height - 10))
                }
            } finally {
                image.recycle()
            }
            val bars = WindowCompat.getInsetsController(this, view)
            assertEquals("status and navigation", listOf(status, navigation),
                listOf(bars.isAppearanceLightStatusBars, bars.isAppearanceLightNavigationBars))
        }
    }

    private fun Window.checkFrame(color: Color, status: Boolean, navigation: Boolean = status) =
        checkEdges(color, status, color, navigation, left = color, right = color)

    private fun Window.insets(
        top: Int = 0, bottom: Int = 0, ime: Int = 0, left: Int = 0, right: Int = 0, cutoutLeft: Int = 0,
    ) {
        compose.runOnIdle {
            val root = (decorView as ViewGroup).descendants.filterIsInstance<DialogWindowProvider>().single()
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, top, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(left, 0, right, bottom))
                .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(cutoutLeft, 0, 0, 0))
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, ime))
                .setVisible(WindowInsetsCompat.Type.ime(), ime > 0)
                .build()
            // Changing the icon flags can request another dispatch from the window. Keep
            // supplying these insets until the next change, upstream of Compose's listener.
            val container = (root as ViewGroup).parent as ViewGroup
            ViewCompat.setOnApplyWindowInsetsListener(container) { _, _ -> insets }
            ViewCompat.dispatchApplyWindowInsets(container, insets)
        }
    }

    private fun latest() = compose.runOnIdle {
        ShadowDialog.getLatestDialog().also { assertTrue(it.isShowing) }.window!!
    }

    private fun schemeChoice(name: String) = compose.onNode(
        isSelectable() and hasContentDescription(name) and hasAnyAncestor(hasTestTag("appearance-color-scheme-options")),
        useUnmergedTree = true,
    )

    private fun withSchemeKeyboard(
        size: UiSize, fontScale: Float = 1f, tabToDark: Boolean = false, link: String = "interface/appearance/color-scheme",
        check: (ActivityController<MainActivity>, Window) -> Unit,
    ) {
        val originalScale = RuntimeEnvironment.getFontScale()
        if (originalScale != fontScale) RuntimeEnvironment.setFontScale(fontScale)
        host.settings.saveUiSize(size)
        SplashSeen.inProcess = true
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            activity.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("rex://settings/$link")))
            compose.onNodeWithTag("screen-settings").assertExists()
            val sheet = latest()
            InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
            compose.runOnIdle { sheet.decorView.requestFocusFromTouch() }
            if (tabToDark) {
                sheet.windowFocus(true)
                val dialog = ShadowDialog.getLatestDialog()
                val dark = schemeChoice("Dark")
                var tabs = 0
                while (!dark.fetchSemanticsNode().config[SemanticsProperties.Focused] && tabs++ < 22) {
                    dialog.send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB)
                    dialog.send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_TAB)
                }
                dark.assertIsFocused().assertIsNotSelected().assertIsDisplayed()
            } else schemeChoice("Light").performScrollTo().requestFocus().assertIsFocused().assertIsSelected()
            check(activity, sheet)
        } finally {
            activity.pause().stop().destroy()
            if (originalScale != fontScale) RuntimeEnvironment.setFontScale(originalScale)
        }
    }

    private fun checkSchemeLayout(row: Boolean) {
        val (auto, light, dark) = listOf("Auto", "Light", "Dark").map { schemeChoice(it).fetchSemanticsNode().boundsInRoot }
        if (row) {
            assertTrue(auto.right <= light.left && light.right <= dark.left)
            assertEquals(auto.top, dark.top)
        } else {
            assertTrue(auto.bottom <= light.top && light.bottom <= dark.top)
            assertEquals(auto.left, dark.left)
        }
    }

    private fun pickDarkWithEnter() {
        schemeChoice("Light").assertIsSelected()
        assertEquals(AppColorScheme.Light, host.settings.appColorScheme)
        val dark = schemeChoice("Dark").assertIsDisplayed().assertIsFocused().assertIsNotSelected()
        dark.performKeyInput { pressKey(Key.Enter) }
        dark.assertIsFocused().assertIsSelected()
        assertEquals(AppColorScheme.Dark, host.settings.appColorScheme)
    }

    // At 420 dpi a 48 dp navigation bar takes 126 px. Only the dialog insets change.
    private fun schemeInset(left: Boolean, wideRow: Boolean, insetRow: Boolean) = withSchemeKeyboard(UiSize.Large) { _, sheet ->
        val width = sheet.decorView.width
        checkSchemeLayout(wideRow)
        schemeChoice("Light").performKeyInput { pressKey(if (wideRow) Key.DirectionRight else Key.DirectionDown) }
        val dark = schemeChoice("Dark").assertIsFocused().assertIsNotSelected()
        fun bar() = sheet.insets(left = if (left) 126 else 0, right = if (left) 0 else 126)
        bar()
        checkSchemeLayout(insetRow)
        assertEquals(width, sheet.decorView.width)
        dark.assertIsFocused().assertIsNotSelected()
        sheet.insets()
        checkSchemeLayout(wideRow)
        assertEquals(width, sheet.decorView.width)
        pickDarkWithEnter()

        // A selected button also keeps focus. Move back one choice before removing the bar.
        bar()
        dark.assertIsSelected().assertIsFocused().performKeyInput { pressKey(if (insetRow) Key.DirectionLeft else Key.DirectionUp) }
        val light = schemeChoice("Light").assertIsFocused().assertIsNotSelected()
        sheet.insets()
        light.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        light.assertIsSelected().assertIsFocused()
        assertEquals(AppColorScheme.Light, host.settings.appColorScheme)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w640dp-h600dp-land-notnight-420dpi")
    fun schemeFocusSurvivesLeftNavigationBar() = schemeInset(left = true, wideRow = true, insetRow = false)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w640dp-h600dp-land-notnight-420dpi")
    fun schemeFocusSurvivesRightNavigationBar() = schemeInset(left = false, wideRow = true, insetRow = false)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w620dp-h600dp-land-notnight-420dpi")
    fun schemeFocusStaysInList() = schemeInset(left = false, wideRow = false, insetRow = false)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w690dp-h600dp-land-notnight-420dpi")
    fun schemeFocusStaysInRow() = schemeInset(left = false, wideRow = true, insetRow = true)

    // Inspect the dialog before sending Enter. A semantics scroll or a click here would
    // bring the target back on screen and mask a focused button below the viewport.
    private fun Window.checkDarkVisible() {
        val button = schemeChoice("Dark").assertIsFocused().assertIsNotSelected().fetchSemanticsNode()
        val text = compose.onNode(hasText("Dark") and hasAnyAncestor(hasTestTag("appearance-color-scheme-options")),
            useUnmergedTree = true).fetchSemanticsNode()
        for (node in listOf(button, text)) {
            val visible = node.boundsInWindow
            assertEquals("visible height of ${node.id}", node.size.height.toFloat(), visible.height, 1f)
            assertEquals("visible width of ${node.id}", node.size.width.toFloat(), visible.width, 1f)
        }
        compose.runOnIdle {
            val view = (decorView as ViewGroup).descendants.single { it.javaClass.name.endsWith(".AndroidComposeView") }
            val info = Speech.node(view, button.id)
            assertTrue(info.isVisibleToUser && info.isFocused && info.isCheckable && info.isClickable)
            assertEquals(listOf("Not selected", "Dark"), Speech.said(view, info))
            val image = Bitmap.createBitmap(decorView.width, decorView.height, Bitmap.Config.ARGB_8888)
            try {
                decorView.draw(Canvas(image))
                val label = text.boundsInWindow
                // The focus indication tints the glyphs. Count dark ink inside the text
                // rectangle, away from the ring and the space reserved for the check.
                val w = label.width.toInt()
                val h = label.height.toInt()
                val pixels = IntArray(w * h)
                image.getPixels(pixels, 0, w, label.left.toInt(), label.top.toInt(), w, h)
                assertTrue("Dark label pixels", pixels.count { Color(it).luminance() < .1f } > 100)
                val box = button.boundsInWindow
                // The 2 dp ring is only four pixels thick at 320 dpi.
                val ring = (2 * decorView.resources.displayMetrics.density).toInt()
                for (y in listOf(box.top.toInt() + 2, box.bottom.toInt() - ring)) {
                    assertEquals("focus ring", VeloPalettes.light.sheet.focus.toArgb(), image.getPixel(box.center.x.toInt(), y))
                }
            } finally {
                image.recycle()
            }
        }
    }

    private fun schemeViewport(font: Float, widthOnly: Boolean = false) = withSchemeKeyboard(UiSize.Large, font) { activity, sheet ->
        val dialog = ShadowDialog.getLatestDialog()
        val width = sheet.decorView.width
        val height = sheet.decorView.height
        val cfg = activity.get().resources.configuration
        val wide = cfg.screenWidthDp
        val high = cfg.screenHeightDp
        fun ids() = AppColorScheme.entries.map { schemeChoice(it.name).fetchSemanticsNode().id }
        val original = ids()
        schemeChoice("Light").performKeyInput { pressKey(Key.DirectionRight) }
        val dark = schemeChoice("Dark").assertIsFocused().assertIsDisplayed()
        for (step in listOf(-1, 0, 1, 0, -1)) {
            if (widthOnly) resize(activity, if (step == 0) wide else wide - 48, high, sheet)
            else sheet.insets(left = if (step < 0) 126 else 0, right = if (step > 0) 126 else 0)
            compose.waitForIdle()
            assertSame(sheet, latest())
            assertEquals(height, sheet.decorView.height)
            if (!widthOnly) assertEquals(width, sheet.decorView.width)
            assertEquals(original, ids())
            assertEquals(step == 0, schemeChoice("Light").fetchSemanticsNode().positionInRoot.y ==
                dark.fetchSemanticsNode().positionInRoot.y)
            sheet.checkDarkVisible()
        }
        // The same Dialog receives the press and release while still narrow. Only release commits.
        fun enter(action: Int) = compose.runOnIdle {
            assertTrue(dialog.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_ENTER)))
        }
        enter(KeyEvent.ACTION_DOWN)
        dark.assertIsFocused().assertIsNotSelected()
        assertEquals(AppColorScheme.Light, host.settings.appColorScheme)
        enter(KeyEvent.ACTION_UP)
        dark.assertIsFocused().assertIsSelected().assertIsDisplayed()
        assertEquals(AppColorScheme.Dark, host.settings.appColorScheme)
        assertEquals(original, ids())
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w360dp-h320dp-land-notnight-420dpi")
    fun schemeViewportWithSideBars() = schemeViewport(1f)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w393dp-h360dp-land-notnight-420dpi")
    fun schemeViewportAtLargeText() = schemeViewport(1.5f)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeViewportAtDoubleText() = schemeViewport(2f)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeViewportOnWidthChangeAlone() = schemeViewport(2f, widthOnly = true)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w764dp-h600dp-land-notnight-420dpi")
    fun schemeViewportWhenOnlyPartOfTheButtonFits() = schemeViewport(2f)

    private fun Window.windowFocus(active: Boolean) {
        compose.runOnIdle { Shadow.extract<ShadowViewRootImpl>(decorView.parent).callWindowFocusChanged(active) }
        compose.runOnIdle { assertEquals(active, decorView.hasWindowFocus()) }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeViewportWaitsWhileTheSshWindowOwnsInput() = withSchemeKeyboard(UiSize.Large, 2f) { _, sheet ->
        sheet.windowFocus(true)
        schemeChoice("Light").performKeyInput { pressKey(Key.DirectionRight) }
        val dark = schemeChoice("Dark").assertIsFocused().assertIsDisplayed()
        val header = compose.onNodeWithTag("appearance-interface-header", true)
        val before = header.fetchSemanticsNode().positionInRoot.y
        try {
            host.sshQuestions.handle(listOf(SshQuestion(1, "prompt", "ssh://user@example.invalid", "Over scheme")))
            compose.onNodeWithText("Over scheme").assertExists()
            val prompt = latest()
            assertNotSame(sheet, prompt)
            sheet.windowFocus(false)
            prompt.windowFocus(true)
            compose.runOnIdle { prompt.decorView.requestFocusFromTouch() }
            val field = compose.onNode(hasSetTextAction()).performTouchInput { click() }.assertIsFocused()
            prompt.insets(ime = 295)
            sheet.insets(left = 126)
            compose.mainClock.advanceTimeBy(1000)
            assertSame(prompt, latest())
            field.assertIsFocused()
            assertTrue(dark.assertIsFocused().fetchSemanticsNode().boundsInRoot.isEmpty)
            assertEquals(before, header.fetchSemanticsNode().positionInRoot.y)
            assertEquals(AppColorScheme.Light, host.settings.appColorScheme)
        } finally {
            host.sshQuestions.handle(emptyList())
        }
        compose.onNodeWithText("Over scheme").assertDoesNotExist()
        sheet.windowFocus(true)
        sheet.checkDarkVisible()
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeViewportRespectsManualScrollUntilReflow() = withSchemeKeyboard(UiSize.Large, 2f) { _, sheet ->
        sheet.windowFocus(true)
        schemeChoice("Light").performKeyInput { pressKey(Key.DirectionRight) }
        val dark = schemeChoice("Dark").assertIsFocused().assertIsDisplayed()
        dark.performMouseInput { moveTo(center); scroll(12f) }
        val away = dark.fetchSemanticsNode().positionInRoot
        sheet.insets()
        sheet.windowFocus(false)
        sheet.windowFocus(true)
        compose.mainClock.advanceTimeBy(3500)
        assertFalse(sheet.decorView.isInTouchMode)
        assertTrue(dark.assertIsFocused().fetchSemanticsNode().boundsInRoot.isEmpty)
        assertEquals(away, dark.fetchSemanticsNode().positionInRoot)
        sheet.insets(right = 126)
        sheet.checkDarkVisible()
        pickDarkWithEnter()
    }

    private val schemePage get() = compose.onNode(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and
            hasAnyDescendant(hasTestTag("appearance-color-scheme-options")), useUnmergedTree = true,
    )

    private fun schemeScroll() = schemePage.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun Dialog.send(action: Int, code: Int = KeyEvent.KEYCODE_ENTER, repeat: Int = 0) {
        compose.runOnIdle { dispatchKeyEvent(KeyEvent(0L, 0L, action, code, repeat)) }
        compose.waitForIdle()
    }

    private fun checkScheme(expected: AppColorScheme) {
        assertEquals(expected, host.settings.appColorScheme)
        assertEquals(expected, app.appearance.scheme)
        assertEquals(expected.name.lowercase(), app.getSharedPreferences("velo", Context.MODE_PRIVATE).getString("appColorScheme", null))
    }

    // Dispatch through the dialog. A test click or performScrollTo would itself reveal the button.
    private fun Dialog.checkHiddenKey(code: Int) {
        val dark = schemeChoice("Dark").assertIsFocused().assertIsNotSelected()
        val away = schemeScroll()
        compose.mainClock.advanceTimeBy(4000)
        assertEquals(away, schemeScroll(), 1f)
        assertTrue(dark.fetchSemanticsNode().boundsInWindow.isEmpty)
        checkScheme(AppColorScheme.Light)
        send(KeyEvent.ACTION_DOWN, code)
        checkScheme(AppColorScheme.Light)
        send(KeyEvent.ACTION_DOWN, code, repeat = 1)
        send(KeyEvent.ACTION_UP, code)
        checkScheme(AppColorScheme.Light)
        val shown = dark.assertIsDisplayed().assertIsFocused().fetchSemanticsNode()
        assertEquals(shown.size.height.toFloat(), shown.boundsInWindow.height, 1f)
        send(KeyEvent.ACTION_DOWN, code)
        checkScheme(AppColorScheme.Light)
        send(KeyEvent.ACTION_UP, code)
        dark.assertIsSelected().assertIsFocused()
        checkScheme(AppColorScheme.Dark)
    }

    private fun ActivityController<MainActivity>.jumpToInterface() {
        newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("rex://settings/interface")))
    }

    private fun checkInterfaceTop() {
        assertEquals(0f, schemeScroll(), 1f)
        compose.onNodeWithTag("appearance-interface-header", true).assertIsDisplayed()
        checkScheme(AppColorScheme.Light)
    }

    private fun jumpWhileAway(pause: Boolean) = withSchemeKeyboard(UiSize.Large, 2f, tabToDark = true) { activity, sheet ->
        val id = schemeChoice("Dark").fetchSemanticsNode().id
        sheet.windowFocus(false)
        if (pause) activity.pause()
        sheet.insets(left = 126)
        activity.jumpToInterface()
        if (pause) activity.resume()
        checkInterfaceTop()
        assertFalse(sheet.decorView.hasWindowFocus())
        sheet.windowFocus(true)
        compose.mainClock.advanceTimeBy(4000)
        assertSame(sheet, latest())
        assertEquals(id, schemeChoice("Dark").fetchSemanticsNode().id)
        checkInterfaceTop()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeJumpWhilePausedSupersedesReflow() = jumpWhileAway(pause = true)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeJumpWhileInactiveSupersedesReflow() = jumpWhileAway(pause = false)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeJumpBehindMenuSupersedesReflow() = withSchemeKeyboard(UiSize.Large, 2f) { activity, sheet ->
        sheet.windowFocus(true)
        val dialog = ShadowDialog.getLatestDialog()
        dialog.send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)
        dialog.send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT)
        schemeChoice("Dark").assertIsFocused().assertIsDisplayed()
        compose.onNodeWithTag("workspace-undo-close-menu").performScrollTo().performClick()
        val menu = compose.runOnIdle { ShadowDialog.getLatestDialog() as ComponentDialog }
        assertNotSame(sheet, menu.window)
        sheet.windowFocus(false)
        menu.window!!.windowFocus(true)
        sheet.insets(right = 126)
        assertTrue(schemeChoice("Dark").assertIsFocused().fetchSemanticsNode().boundsInWindow.isEmpty)
        activity.jumpToInterface()
        compose.onNodeWithTag("workspace-undo-close-off-option").assertExists()
        assertTrue(schemeScroll() > 0f)
        compose.runOnIdle { menu.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("workspace-undo-close-off-option").assertDoesNotExist()
        assertFalse(menu.isShowing)
        checkInterfaceTop()
        sheet.windowFocus(true)
        compose.mainClock.advanceTimeBy(4000)
        checkInterfaceTop()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeJumpThenEnter() = withSchemeKeyboard(UiSize.Large, 2f, tabToDark = true) { activity, _ ->
        activity.jumpToInterface()
        checkInterfaceTop()
        ShadowDialog.getLatestDialog().checkHiddenKey(KeyEvent.KEYCODE_ENTER)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeReturnThenJumpThenEnter() = withSchemeKeyboard(UiSize.Large, 2f, tabToDark = true) { activity, sheet ->
        sheet.windowFocus(false)
        activity.pause()
        sheet.insets(left = 126)
        activity.resume()
        sheet.windowFocus(true)
        sheet.checkDarkVisible()
        activity.jumpToInterface()
        checkInterfaceTop()
        ShadowDialog.getLatestDialog().checkHiddenKey(KeyEvent.KEYCODE_ENTER)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun wheelThenKey(size: UiSize, code: Int, leave: Boolean = false) =
        withSchemeKeyboard(size, if (size == UiSize.Large) 2f else 1f, tabToDark = true, link = "interface") { _, sheet ->
            schemePage.performMouseInput { moveTo(center); scroll(10f) }
            if (leave) {
                sheet.windowFocus(false)
                sheet.windowFocus(true)
            }
            ShadowDialog.getLatestDialog().checkHiddenKey(code)
        }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeWheelThenEnter() = wheelThenKey(UiSize.Large, KeyEvent.KEYCODE_ENTER)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeWheelThenSpace() = wheelThenKey(UiSize.Large, KeyEvent.KEYCODE_SPACE)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeWheelThenCenter() = wheelThenKey(UiSize.Large, KeyEvent.KEYCODE_DPAD_CENTER)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeWheelThenReturnThenEnter() = wheelThenKey(UiSize.Large, KeyEvent.KEYCODE_ENTER, leave = true)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w393dp-h360dp-land-notnight-420dpi")
    fun schemeWheelAtMediumSize() = wheelThenKey(UiSize.Medium, KeyEvent.KEYCODE_ENTER)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w360dp-h320dp-land-notnight-420dpi")
    fun schemeWheelAtSmallSize() = wheelThenKey(UiSize.Small, KeyEvent.KEYCODE_ENTER)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w360dp-h320dp-land-notnight-320dpi")
    fun schemeWheelThenNumpadEnter() = wheelThenKey(UiSize.Small, KeyEvent.KEYCODE_NUMPAD_ENTER)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeAccessibilityScrollThenEnter() = withSchemeKeyboard(UiSize.Large, 2f, tabToDark = true, link = "interface") { _, _ ->
        schemePage.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 1700f) }
        ShadowDialog.getLatestDialog().checkHiddenKey(KeyEvent.KEYCODE_ENTER)
        schemeChoice("Light").performSemanticsAction(SemanticsActions.OnClick)
        checkScheme(AppColorScheme.Light)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-320dpi")
    fun schemeDragThenSpace() = withSchemeKeyboard(UiSize.Large, 2f, tabToDark = true) { _, _ ->
        schemePage.performTouchInput { swipeUp() }
        ShadowDialog.getLatestDialog().checkHiddenKey(KeyEvent.KEYCODE_SPACE)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeScrollWhilePressedCancelsAndReleasesIndication() = withSchemeKeyboard(UiSize.Large, 2f, tabToDark = true) { _, sheet ->
        val dialog = ShadowDialog.getLatestDialog()
        fun pressed() = compose.runOnIdle {
            (sheet.decorView as ViewGroup).descendants.any {
                it.background is RippleDrawable && android.R.attr.state_pressed in it.background.state
            }
        }
        dialog.send(KeyEvent.ACTION_DOWN)
        assertTrue(pressed())
        schemePage.performMouseInput { moveTo(center); scroll(10f) }
        assertTrue(schemeChoice("Dark").fetchSemanticsNode().boundsInWindow.isEmpty)
        dialog.send(KeyEvent.ACTION_UP)
        checkScheme(AppColorScheme.Light)
        assertFalse(pressed())
        dialog.checkHiddenKey(KeyEvent.KEYCODE_ENTER)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-320dpi")
    fun schemePressCannotCrossWindows() = withSchemeKeyboard(UiSize.Large, 2f, tabToDark = true) { _, sheet ->
        val dialog = ShadowDialog.getLatestDialog()
        dialog.send(KeyEvent.ACTION_DOWN)
        sheet.windowFocus(false)
        sheet.insets(right = 96)
        sheet.windowFocus(true)
        schemeChoice("Dark").assertIsFocused().assertIsDisplayed()
        dialog.send(KeyEvent.ACTION_UP)
        checkScheme(AppColorScheme.Light)
        schemeChoice("Dark").performTouchInput { click() }
        checkScheme(AppColorScheme.Dark)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemePressCannotCrossAnotherJumpToTheSameRow() = withSchemeKeyboard(UiSize.Large, 2f, tabToDark = true) { activity, _ ->
        val dialog = ShadowDialog.getLatestDialog()
        dialog.send(KeyEvent.ACTION_DOWN)
        activity.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("rex://settings/interface/appearance/color-scheme")))
        schemeChoice("Dark").assertIsFocused().assertIsDisplayed()
        dialog.send(KeyEvent.ACTION_UP)
        checkScheme(AppColorScheme.Light)
        schemeChoice("Dark").performKeyInput { pressKey(Key.DirectionLeft) }
        schemeChoice("Light").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        pickDarkWithEnter()
    }

    // The second link leaves Dark focused without another focus event. Let both highlights
    // expire and do not send any more keys until after the independent layout change.
    private fun repeatSchemeLink(
        size: UiSize, font: Float, reflow: (ActivityController<MainActivity>, Window) -> Unit,
    ) = withSchemeKeyboard(size, font, tabToDark = true) { activity, sheet ->
        val dark = schemeChoice("Dark")
        val id = dark.fetchSemanticsNode().id
        compose.mainClock.advanceTimeBy(4200)
        activity.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("rex://settings/interface/appearance/color-scheme")))
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(4200)
        dark.assertIsFocused().assertIsDisplayed().assertIsNotSelected()
        checkScheme(AppColorScheme.Light)

        reflow(activity, sheet)
        sheet.checkAfterRepeat(id)
    }

    private fun Window.checkAfterRepeat(id: Int) {
        compose.waitForIdle()
        assertSame(this, latest())
        val dialog = ShadowDialog.getLatestDialog()
        val dark = schemeChoice("Dark")
        assertEquals(id, dark.fetchSemanticsNode().id)
        checkDarkVisible()
        dialog.send(KeyEvent.ACTION_DOWN)
        dark.assertIsFocused().assertIsNotSelected()
        checkScheme(AppColorScheme.Light)
        dialog.send(KeyEvent.ACTION_UP)
        dark.assertIsFocused().assertIsSelected()
        checkScheme(AppColorScheme.Dark)
    }

    private fun repeatSchemeLinkAcrossFold(width: Int) = repeatSchemeLink(UiSize.Medium, 1f) { activity, sheet ->
        val nav = compose.onNodeWithTag("settings-nav-column")
        if (width == 900) nav.assertDoesNotExist() else nav.assertIsDisplayed()
        activity.changeSchemeWidth(sheet, width)
        sheet.checkSchemeWidth(activity, width)
    }

    private fun ActivityController<MainActivity>.changeSchemeWidth(sheet: Window, width: Int) {
        compose.runOnUiThread {
            val orientation = if (width == 900) "land" else "port"
            val height = get().resources.configuration.screenHeightDp
            RuntimeEnvironment.setQualifiers("w${width}dp-h${height}dp-$orientation-notnight-420dpi")
            configurationChange()
            // Deliver the dialog resize too. Another Compose frame can already finish a pending reveal.
            Shadow.extract<ShadowViewRootImpl>(sheet.decorView.parent).callDispatchResized()
        }
    }

    private fun Window.checkSchemeWidth(activity: ActivityController<MainActivity>, width: Int) {
        val nav = compose.onNodeWithTag("settings-nav-column")
        compose.waitForIdle()
        if (width == 900) nav.assertIsDisplayed() else nav.assertDoesNotExist()
        assertEquals(activity.get().resources.displayMetrics.widthPixels, decorView.width)
    }

    // The session accepts the link before the row sees it. Stop on the first frame
    // with the new request on Dark itself. After a wheel scroll, wait until the
    // button has come back into view but the row is still moving.
    // 2× text keeps the shortened Interface page tall enough for the wheel scroll to move Dark out of view.
    @OptIn(ExperimentalComposeUiApi::class)
    private fun pendingSchemeLinkAcrossFold(width: Int, wheel: Boolean = false) =
        withSchemeKeyboard(UiSize.Medium, if (wheel) 2f else 1f, tabToDark = true) { activity, sheet ->
            val dark = schemeChoice("Dark")
            val id = dark.fetchSemanticsNode().id
            fun locals() = ReflectionHelpers.callInstanceMethod<CompositionLocalMap>(
                dark.fetchSemanticsNode().layoutInfo, "getCompositionLocalMap",
            )
            val session = checkNotNull(locals()[LocalSettingsSession])
            val first = session.shown
            val generation = session.generation
            val clock = compose.mainClock
            clock.advanceTimeBy(4200)
            assertEquals(null, first.tag)
            if (wheel) {
                schemePage.performMouseInput { moveTo(center); scroll(10f) }
                assertTrue(dark.fetchSemanticsNode().boundsInWindow.isEmpty)
            }
            val request = try {
                clock.autoAdvance = false
                activity.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("rex://settings/interface/appearance/color-scheme")))
                val looper = shadowOf(Looper.getMainLooper())
                fun frame() {
                    looper.idle()
                    clock.advanceTimeByFrame()
                    looper.idleFor(java.time.Duration.ofMillis(16))
                    compose.waitForIdle()
                }
                for (step in 1..18) {
                    frame()
                    if (session.shown === first || locals()[LocalShownSetting] !== session.shown) continue
                    val button = dark.fetchSemanticsNode()
                    if (!wheel || button.boundsInWindow.height == button.size.height.toFloat()) break
                }
                assertSame(session, locals()[LocalSettingsSession])
                assertEquals(generation + 1, session.generation)
                assertNotSame(first, session.shown)
                assertSame(session.shown, locals()[LocalShownSetting])
                assertEquals("appearance-color-scheme", session.shown.pendingTag)
                assertTrue(sheet.decorView.hasWindowFocus())
                val button = dark.assertIsFocused().assertIsNotSelected().fetchSemanticsNode()
                assertEquals(button.size.height.toFloat(), button.boundsInWindow.height, 1f)
                if (wheel) assertTrue(checkNotNull(locals()[LocalPageScroll]).state.isScrollInProgress)
                val pending = session.shown
                val pageWidth = schemePage.fetchSemanticsNode().size.width
                activity.changeSchemeWidth(sheet, width)
                // Observe the measured page before letting the request finish.
                compose.waitForIdle()
                assertEquals(activity.get().resources.displayMetrics.widthPixels, sheet.decorView.width)
                val resized = schemePage.fetchSemanticsNode().size.width
                assertTrue(if (width == 900) resized > pageWidth else resized < pageWidth)
                assertSame(session, locals()[LocalSettingsSession])
                assertSame(pending, session.shown)
                assertSame(pending, locals()[LocalShownSetting])
                assertEquals(id, dark.fetchSemanticsNode().id)
                if (wheel) assertTrue(checkNotNull(locals()[LocalPageScroll]).state.isScrollInProgress)
                assertEquals("appearance-color-scheme", pending.pendingTag)
                pending
            } finally {
                clock.autoAdvance = true
            }
            sheet.checkSchemeWidth(activity, width)
            assertSame(request, session.shown)
            assertEquals(null, request.pendingTag)
            sheet.checkAfterRepeat(id)
        }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w393dp-h894dp-port-notnight-420dpi")
    fun schemeUnfoldDuringRepeatLink() = pendingSchemeLinkAcrossFold(900)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w900dp-h894dp-land-notnight-420dpi")
    fun schemeFoldDuringRepeatLink() = pendingSchemeLinkAcrossFold(393)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w393dp-h612dp-port-notnight-420dpi")
    fun schemeUnfoldDuringRepeatScroll() = pendingSchemeLinkAcrossFold(900, wheel = true)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w900dp-h612dp-land-notnight-420dpi")
    fun schemeFoldDuringRepeatScroll() = pendingSchemeLinkAcrossFold(393, wheel = true)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w393dp-h894dp-port-notnight-420dpi")
    fun schemeRepeatLinkThenUnfold() = repeatSchemeLinkAcrossFold(900)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w900dp-h894dp-land-notnight-420dpi")
    fun schemeRepeatLinkThenFold() = repeatSchemeLinkAcrossFold(393)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeRepeatLinkThenInset() = repeatSchemeLink(UiSize.Large, 2f) { _, sheet ->
        sheet.insets(right = 126)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-420dpi")
    fun schemeRepeatLinkThenNarrow() = repeatSchemeLink(UiSize.Large, 2f) { activity, sheet ->
        resize(activity, 364, 393, sheet)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-320dpi")
    fun schemeRepeatLinkRespectsWheelUntilReflow() = repeatSchemeLink(UiSize.Large, 2f) { _, sheet ->
        schemePage.performMouseInput { moveTo(center); scroll(10f) }
        val away = schemeScroll()
        sheet.windowFocus(false)
        sheet.windowFocus(true)
        compose.mainClock.advanceTimeBy(4200)
        assertEquals(away, schemeScroll(), 1f)
        assertTrue(schemeChoice("Dark").assertIsFocused().fetchSemanticsNode().boundsInWindow.isEmpty)
        sheet.insets(left = 96)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w412dp-h393dp-land-notnight-320dpi")
    fun schemeReturnWithoutJumpRevealsAfterBothInsets() = withSchemeKeyboard(UiSize.Large, 2f, tabToDark = true) { _, sheet ->
        val dark = schemeChoice("Dark")
        for (left in listOf(true, false)) {
            sheet.insets()
            compose.onNodeWithTag("appearance-interface-header", true).performScrollTo()
            dark.performScrollTo()
            val before = schemeScroll()
            sheet.windowFocus(false)
            sheet.insets(left = if (left) 96 else 0, right = if (left) 0 else 96)
            assertTrue(dark.assertIsFocused().fetchSemanticsNode().boundsInWindow.isEmpty)
            assertEquals(before, schemeScroll(), 1f)
            sheet.windowFocus(true)
            val shown = dark.assertIsDisplayed().fetchSemanticsNode()
            assertEquals(shown.size.height.toFloat(), shown.boundsInWindow.height, 1f)
            checkScheme(AppColorScheme.Light)
        }
        pickDarkWithEnter()
    }

    private fun schemeFold(fontScale: Float) = withSchemeKeyboard(UiSize.Medium, fontScale) { activity, sheet ->
        val main = activity.get()
        val nav = compose.onNodeWithTag("settings-nav-column")
        nav.assertDoesNotExist()
        checkSchemeLayout(row = true)
        schemeChoice("Light").performKeyInput { pressKey(Key.DirectionRight) }
        val dark = schemeChoice("Dark").assertIsFocused().assertIsNotSelected()
        for (width in listOf(900, 393)) {
            // Let the dialog receive its resize separately. Forcing both roots to resize
            // together hides the temporary narrow layout as the navigation column appears.
            compose.runOnIdle {
                val orientation = if (width == 900) "land" else "port"
                RuntimeEnvironment.setQualifiers("w${width}dp-h894dp-$orientation-night-420dpi")
                activity.configurationChange()
            }
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(500)
            if (width == 900) nav.assertIsDisplayed() else nav.assertDoesNotExist()
            dark.assertIsFocused()
            if (width == 393) {
                // On the way back Robolectric can leave the dialog at 900 dp. Deliver
                // its resize only after Settings has already moved to a single column.
                compose.runOnIdle { Shadow.extract<ShadowViewRootImpl>(sheet.decorView.parent).callDispatchResized() }
            }
            assertSame(main, activity.get())
            assertSame(sheet, latest())
            assertEquals(width, main.resources.configuration.screenWidthDp)
            assertEquals(fontScale, main.resources.configuration.fontScale)
            assertEquals(main.resources.displayMetrics.widthPixels, sheet.decorView.width)
            assertFalse(sheet.decorView.isInTouchMode)
            dark.assertIsDisplayed().assertIsFocused()
            if (width == 900) pickDarkWithEnter() else dark.assertIsSelected()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun schemeFocusAcrossFold() = schemeFold(1f)
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun schemeFocusAcrossFoldAtLargeText() = schemeFold(1.5f)
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun schemeFocusAcrossFoldAtDoubleText() = schemeFold(2f)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w640dp-h600dp-land-notnight-420dpi")
    fun schemeReflowLeavesSearchMenuAndSshInputAlone() = withSchemeKeyboard(UiSize.Large) { _, sheet ->
        val search = compose.searchInput().requestFocus().assertIsFocused()
        sheet.insets(left = 126)
        checkSchemeLayout(row = false)
        search.assertIsFocused()
        val button = compose.onNodeWithTag("workspace-undo-close-menu").performScrollTo().requestFocus()
        button.assertIsFocused().performClick()
        val menu = latest()
        assertNotSame(sheet, menu)
        val option = compose.onNodeWithTag("workspace-undo-close-off-option").requestFocus().assertIsFocused()
        sheet.insets()
        option.assertIsFocused()
        button.assertIsFocused()
        try {
            host.sshQuestions.handle(listOf(SshQuestion(1, "prompt", "ssh://user@example.invalid", "Over menu")))
            compose.onNodeWithText("Over menu").assertExists()
            val prompt = latest()
            assertNotSame(menu, prompt)
            val field = compose.onNode(hasSetTextAction() and !hasAnyAncestor(hasTestTag("screen-settings")), true)
            field.performTouchInput { click() }.assertIsFocused()
            prompt.insets(ime = 295)
            sheet.insets(right = 126)
            field.assertIsFocused()
            assertSame(prompt, latest())
            option.assertIsFocused()
            button.assertIsFocused()
            assertEquals(AppColorScheme.Light, host.settings.appColorScheme)
        } finally {
            host.sshQuestions.handle(emptyList())
        }
    }

    private val navigationBars = listOf(Insets.of(126, 0, 0, 0), Insets.of(0, 0, 126, 0), Insets.of(0, 0, 0, 90))

    // Resize the real windows, not just the configuration used to choose a Settings layout.
    private fun resize(activity: ActivityController<MainActivity>, width: Int, height: Int, vararg dialogs: Window) {
        val main = activity.get()
        val windows = listOf(main.window) + dialogs
        compose.runOnIdle {
            val orientation = if (width > height) "land" else "port"
            RuntimeEnvironment.setQualifiers("w${width}dp-h${height}dp-$orientation-notnight-420dpi")
            activity.configurationChange()
            for (window in windows) Shadow.extract<ShadowViewRootImpl>(window.decorView.parent).callDispatchResized()
        }
        compose.runOnIdle {
            assertSame(main, activity.get())
            for (window in windows) {
                assertTrue(window.decorView.isAttachedToWindow)
                assertEquals(main.resources.displayMetrics.widthPixels, window.decorView.width)
                assertEquals(main.resources.displayMetrics.heightPixels, window.decorView.height)
            }
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w894dp-h393dp-land-notnight-420dpi")
    fun landscapeSettingsAndMenuFollowTheNavigationEdgeAcrossResize() {
        SplashSeen.inProcess = true
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        val light = VeloPalettes.light
        val panel = light.sheet.surface
        val scrim = light.scrim
        try {
            compose.onNodeWithTag("start-settings-link").performClick()
            compose.onNodeWithTag("settings-nav-workspace").performClick()
            val column = compose.onNodeWithTag("settings-nav-column")
            column.assertDoesNotExist()
            val sheet = latest()
            activity.get().window.checkFrame(VeloPalettes.dark.sidebar.surface, false)
            sheet.insets(top = 60, right = 126)
            sheet.checkEdges(scrim, false, light.sheet.raised, false, left = panel, right = scrim)
            compose.onNodeWithTag("workspace-undo-close-menu").performScrollTo().performClick()
            val menu = latest()
            assertNotSame(sheet, menu)
            menu.insets(top = 60, right = 126)
            menu.checkFrame(Color.Transparent, false)

            // The menu can receive the move before Settings. Its new left edge is still over the panel.
            menu.insets(left = 126)
            menu.checkFrame(Color.Transparent, false, navigation = true)
            sheet.insets(left = 126)
            sheet.checkEdges(panel, true, panel, false, left = scrim, right = panel)
            menu.checkFrame(Color.Transparent, true, navigation = false)
            sheet.insets(top = 60, bottom = 90)
            menu.checkFrame(Color.Transparent, false, navigation = true)
            menu.insets(bottom = 90)
            sheet.checkEdges(scrim, false, scrim, false, left = panel, right = panel)
            menu.checkFrame(Color.Transparent, false)

            // A cutout leaves the side clear but doesn't move the navigation bar there.
            sheet.insets(cutoutLeft = 90)
            menu.insets()
            sheet.checkEdges(panel, true, panel, true, left = scrim, right = panel)
            menu.checkFrame(Color.Transparent, true)
            sheet.insets(right = 126)
            sheet.checkEdges(panel, true, panel, false, left = panel, right = scrim)
            menu.checkFrame(Color.Transparent, true, navigation = false)

            resize(activity, 900, 640, sheet, menu)
            column.assertExists()
            for (bar in navigationBars + Insets.NONE) {
                for (window in listOf(sheet, menu)) window.insets(left = bar.left, right = bar.right, bottom = bar.bottom)
                sheet.checkFrame(scrim, false)
                menu.checkFrame(Color.Transparent, false)
            }
            resize(activity, 894, 393, sheet, menu)
            column.assertDoesNotExist()
            sheet.insets(left = 126)
            menu.insets(left = 126)
            menu.checkFrame(Color.Transparent, true, navigation = false)
            assertTrue(app.selectAppColorScheme(host.settings, AppColorScheme.Dark))
            menu.checkFrame(Color.Transparent, false)
            assertTrue(app.selectAppColorScheme(host.settings, AppColorScheme.Light))
            menu.checkFrame(Color.Transparent, true, navigation = false)
            assertSame(menu, latest())
            dismissOverlay()
            sheet.insets()
            // Compact full-screen sheet: its surface reaches the bottom edge after the Highlight row retired. Read it in the
            // sheet's start gutter: the Interface page scrolls, and a group card can pass under the middle.
            sheet.checkEdges(panel, true, panel, true, left = panel, right = panel, bottomX = 0)
        } finally {
            activity.pause().stop().destroy()
        }
    }

    // Robolectric gives a terminal no Surface to copy. Exercise OverlaySurface's opaque fallback.
    @Implements(className = "io.github.yhzion.velo.ui.theme.BackdropKt")
    class NoBlur {
        companion object { @JvmStatic @Implementation fun getCanBlur(): Boolean = false }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [RemoteIcons::class, NoBlur::class])
    fun copyModeAndSshFollowOnlyTheUnpaddedBottomUntilCopyCloses() {
        connectedPane()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        val light = VeloPalettes.light
        try {
            compose.onNodeWithTag("screen-workspace").assertExists()
            compose.onNodeWithTag("rail-pane-menu").performClick()
            latest().checkFrame(Color.Transparent, true)
            compose.onNodeWithText("Copy mode").performScrollTo().performClick()
            val exit = compose.onNodeWithContentDescription("Exit copy mode").assertIsDisplayed()
            val copy = latest()
            assertTrue(copy.attributes.flags and FLAG_ALT_FOCUSABLE_IM != 0)
            activity.get().window.checkFrame(light.backdrop.surface, true)
            // Over the light workspace every edge takes dark icons, as the copy bar's own does (#1113).
            fun checkCopy(navigation: Boolean, colors: VeloColors = light) {
                copy.checkEdges(Color.Transparent, !colors.dark, colors.overlay.divider, navigation,
                    left = Color.Transparent, right = Color.Transparent, bottomFill = colors.overlay.surface)
            }
            checkCopy(true)
            copy.insets(bottom = 120)
            copy.checkFrame(Color.Transparent, true)
            copy.insets()
            checkCopy(true)

            host.sshQuestions.handle(listOf(SshQuestion(1, "prompt", "ssh://user@example.invalid", "Over Copy")))
            compose.onNodeWithText("Over Copy").assertExists()
            val prompt = latest()
            assertNotSame(copy, prompt)
            assertEquals(0, prompt.attributes.flags and FLAG_ALT_FOCUSABLE_IM)
            prompt.checkFrame(light.scrim, true)
            prompt.insets(ime = 650)
            prompt.checkFrame(light.scrim, true)
            copy.insets(ime = 650)
            copy.checkFrame(Color.Transparent, true)
            prompt.checkFrame(light.scrim, true)
            copy.insets(ime = 4000) // Whole-window IME is ignored by screenSafeDrawing.
            checkCopy(true)
            prompt.checkFrame(light.scrim, true)
            copy.insets()
            prompt.insets()
            resize(activity, 900, 640, copy, prompt)
            checkCopy(true)
            prompt.checkFrame(light.scrim, true)
            copy.insets(left = 126)
            prompt.insets(left = 126)
            checkCopy(true)
            prompt.checkFrame(light.scrim, true)
            copy.insets()
            prompt.insets()
            assertTrue(app.selectAppColorScheme(host.settings, AppColorScheme.Dark))
            checkCopy(false, VeloPalettes.dark)
            prompt.checkFrame(VeloPalettes.dark.scrim, false)
            assertTrue(app.selectAppColorScheme(host.settings, AppColorScheme.Light))
            checkCopy(true)
            prompt.checkFrame(light.scrim, true)

            // Remove the lower window first. The same question now looks onto the workspace.
            exit.performClick().assertDoesNotExist()
            assertSame(prompt, latest())
            assertFalse(copy.decorView.isAttachedToWindow)
            prompt.checkFrame(light.scrim, true)
            host.sshQuestions.handle(emptyList())
            compose.onNodeWithText("Over Copy").assertDoesNotExist()
            activity.get().window.checkFrame(light.backdrop.surface, true)
        } finally {
            host.sshQuestions.handle(emptyList())
            activity.pause().stop().destroy()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun compactSettingsAndItsMenuCoverStartUntilDismissed() {
        SplashSeen.inProcess = true
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        val light = VeloPalettes.light
        try {
            val main = activity.get()
            compose.onNodeWithTag("start-settings-link").performClick()
            compose.onNodeWithTag("settings-nav-workspace").assertExists()
            val sheet = latest()
            main.window.checkEdges(VeloPalettes.dark.sidebar.surface, false)
            // The Interface page is longer since Tint with theme (#1115): its cards can pass under the middle of the bottom edge.
            sheet.checkEdges(light.sheet.surface, true, bottomX = 0)
            compose.onNodeWithTag("settings-nav-workspace").performClick()
            sheet.checkEdges(light.sheet.surface, true, bottomX = 0)
            compose.onNodeWithTag("workspace-undo-close-menu").performScrollTo().performClick()
            val menu = latest()
            assertNotSame(sheet, menu)
            menu.checkEdges(Color.Transparent, true)
            assertTrue(app.selectAppColorScheme(host.settings, AppColorScheme.Dark))
            // The longer Interface page leaves a card under the middle of the bottom edge (#1115): read the page's margin.
            sheet.checkEdges(VeloPalettes.dark.sheet.surface, false, bottomX = 0)
            menu.checkEdges(Color.Transparent, false)
            assertTrue(app.selectAppColorScheme(host.settings, AppColorScheme.Light))
            menu.checkEdges(Color.Transparent, true)
            val openMenu = ShadowDialog.getLatestDialog() as ComponentDialog
            host.sshQuestions.handle(listOf(SshQuestion(1, "prompt", "ssh://user@example.invalid", "Over menu")))
            compose.onNodeWithText("Over menu").assertExists()
            val question = latest()
            assertNotSame(menu, question)
            question.checkEdges(light.scrim, true)
            host.sshQuestions.handle(emptyList())
            compose.onNodeWithText("Over menu").assertDoesNotExist()
            menu.checkEdges(Color.Transparent, true)
            dismissOverlay(openMenu)
            sheet.checkEdges(light.sheet.surface, true, bottomX = 0)
            compose.onNodeWithTag("settings-close").performClick()
            compose.onNodeWithTag("screen-settings").assertDoesNotExist()
            main.window.checkEdges(VeloPalettes.dark.sidebar.surface, false)
            host.sshQuestions.handle(listOf(SshQuestion(2, "prompt", "ssh://user@example.invalid", "Over Start")))
            compose.onNodeWithText("Over Start").assertExists()
            main.checkOverlay(lightBars = false).checkEdges(light.scrim, false)
        } finally {
            host.sshQuestions.handle(emptyList())
            activity.pause().stop().destroy()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w393dp-h894dp-notnight-420dpi", shadows = [RemoteIcons::class])
    fun compactSettingsOverWorkspaceExposesEachPaddedEdgeToTheMenu() {
        SplashSeen.inProcess = true
        host.addRemote("Workspace", "https://workspace.example.invalid")
        assertTrue(app.selectAppColorScheme(host.settings, AppColorScheme.Auto))
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        val light = VeloPalettes.light
        try {
            val main = activity.get()
            compose.onNodeWithTag("screen-workspace").assertExists()
            activity.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("rex://settings/workspace")))
            compose.onNodeWithTag("workspace-undo-close-menu").performScrollTo()
            assertEquals(AppAppearance(AppColorScheme.Auto, false), app.appearance)
            val sheet = latest()
            sheet.insets(top = 70)
            // The bottom is read in the sheet's start gutter: the Interface page scrolls, and a group card can pass under the middle.
            sheet.checkEdges(light.scrim, true, light.sheet.surface, true, bottomX = 0)
            compose.onNodeWithTag("workspace-undo-close-menu").performClick()
            val menu = latest()
            assertNotSame(sheet, menu)
            menu.checkEdges(Color.Transparent, true, Color.Transparent, true)
            sheet.insets(bottom = 90)
            sheet.checkEdges(light.sheet.surface, true, light.scrim, true)
            menu.checkEdges(Color.Transparent, true, Color.Transparent, true)
            sheet.insets(top = 70, bottom = 90)
            sheet.checkEdges(light.scrim, true)
            menu.checkEdges(Color.Transparent, true)
            sheet.insets(ime = 650)
            sheet.checkEdges(light.sheet.surface, true, light.scrim, true)
            menu.checkEdges(Color.Transparent, true, Color.Transparent, true)
            dismissOverlay()
            sheet.insets()
            sheet.checkEdges(light.sheet.surface, true, bottomX = 0)
            compose.onNodeWithTag("settings-close").performClick()
            compose.onNodeWithTag("screen-settings").assertDoesNotExist()
            main.window.checkEdges(light.backdrop.surface, true)
        } finally {
            activity.pause().stop().destroy()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun sshAboveSettingsTracksTheSheetEdgesThroughImeAndRestoresTheSheet() {
        SplashSeen.inProcess = true
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        val light = VeloPalettes.light
        try {
            compose.onNodeWithTag("start-settings-link").performClick()
            compose.onNodeWithTag("settings-nav-workspace").performClick()
            val sheet = latest()
            host.sshQuestions.handle(listOf(SshQuestion(1, "prompt", "ssh://user@example.invalid", "Over Settings")))
            compose.onNodeWithText("Over Settings").assertExists()
            val prompt = latest()
            assertNotSame(sheet, prompt)
            assertEquals(0, prompt.attributes.flags and FLAG_ALT_FOCUSABLE_IM)
            prompt.checkEdges(light.scrim, true)
            val field = compose.onNode(hasSetTextAction()).performTouchInput { click() }.assertIsFocused()
            val y = field.fetchSemanticsNode().boundsInRoot.top
            prompt.insets(ime = 650)
            assertTrue(field.assertIsFocused().fetchSemanticsNode().boundsInRoot.top < y)
            prompt.checkEdges(light.scrim, true)
            sheet.insets(bottom = 90)
            sheet.checkEdges(light.sheet.surface, true, light.scrim, false)
            prompt.checkEdges(light.scrim, true, light.scrim, false)
            prompt.insets()
            assertEquals(y, field.assertIsFocused().fetchSemanticsNode().boundsInRoot.top)
            assertSame(prompt, latest())
            prompt.checkEdges(light.scrim, true, light.scrim, false)
            host.sshQuestions.handle(emptyList())
            compose.onNodeWithText("Over Settings").assertDoesNotExist()
            sheet.checkEdges(light.sheet.surface, true, light.scrim, false)
            sheet.insets()
            sheet.checkEdges(light.sheet.surface, true)
            activity.get().window.checkEdges(VeloPalettes.dark.sidebar.surface, false)
        } finally {
            activity.pause().stop().destroy()
        }
    }

    @Implements(NativePaneOpenRules::class)
    internal class PaneOpening {
        @Implementation fun open(input: PaneOpenInput) = StandInPaneOpenRules().open(input)
    }

    private fun connectedPane(): Pair<HostConnection, UiState> {
        SplashSeen.inProcess = true
        host.settings.saveBackgroundAsked()
        host.settings.saveKeyBar(emptyList()) // No native key layout in the test process.
        host.addRemote("Workspace", "https://workspace.example.invalid")
        val remote = host.saved.single()
        val conn = checkNotNull(host.connectionOf(remote))
        awaitFirstDial(conn)
        val ready = UiState(status = "connected", session = "s", window = "w", focused = "p",
            sessions = listOf(SessionInfo("s", "Work", listOf(TabInfo("w", "shell", block = "p", terminalBlocks = listOf("p"))))),
            windows = listOf(WindowInfo("w", layout = LayoutNode(block = "p"))))
        compose.runOnIdle { conn.publish(ready) }
        return conn to ready
    }

    private fun paneIntent(target: PaneAddress): Intent {
        val remote = host.saved.single()
        compose.runOnIdle { host.setPaneAlert(remote, target, "shell", PaneAlertKind.Done, true) }
        val token = checkNotNull(host.paneAlerts.find(remote.id, target)).token
        return Intent("io.github.yhzion.velo.OPEN_PANE_NOTIFICATION", Uri.parse("velo-pane://open/$token"))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w900dp-h640dp-land-notnight-420dpi", shadows = [RemoteIcons::class, PaneOpening::class, NoBlur::class])
    fun exposedSettingsEdgesFollowTheWorkspaceAndItsLightNotice() {
        val (conn, ready) = connectedPane()
        val activity = Robolectric.buildActivity(MainActivity::class.java, paneIntent(PaneAddress("s", "w", "p"))).setup()
        val light = VeloPalettes.light
        try {
            compose.onNodeWithTag("screen-workspace").assertExists()
            activity.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("rex://settings/workspace")))
            compose.onNodeWithTag("settings-nav-column").assertExists()
            val sheet = latest()
            compose.onNodeWithTag("workspace-undo-close-menu").performScrollTo().performClick()
            val menu = latest()
            assertNotSame(sheet, menu)
            fun checkHost(notice: Boolean) {
                compose.runOnIdle { conn.publish(if (notice) ready.copy(windows = emptyList()) else ready) }
                val missing = compose.onNodeWithText("The original pane is unavailable.")
                if (notice) missing.assertExists() else missing.assertDoesNotExist()
                // The workspace and its notice are both light: every edge keeps dark icons (#1113).
                activity.get().window.checkFrame(if (notice) light.chrome.surface else light.backdrop.surface, true)
                sheet.checkFrame(light.scrim, true)
                menu.checkFrame(Color.Transparent, true)
            }
            for (window in listOf(sheet, menu)) window.insets(top = 60, left = 126)
            checkHost(false)
            checkHost(true)
            for (bar in navigationBars) {
                for (window in listOf(sheet, menu)) window.insets(left = bar.left, right = bar.right, bottom = bar.bottom)
                sheet.checkFrame(light.scrim, true)
                menu.checkFrame(Color.Transparent, true)
            }
            resize(activity, 894, 393, sheet, menu)
            compose.onNodeWithTag("settings-nav-column").assertDoesNotExist()
            for (window in listOf(sheet, menu)) window.insets(top = 60, right = 126)
            activity.get().window.checkFrame(light.chrome.surface, true)
            // Compact full-screen sheet at the reduced height: sheet surface at left/bottom, scrim at top/right. The bottom is
            // read in the sheet's start gutter, clear of the scrolling page's cards.
            sheet.checkEdges(light.scrim, true, light.sheet.surface, true, left = light.sheet.surface, right = light.scrim, bottomX = 0)
            menu.checkFrame(Color.Transparent, true)
            compose.runOnIdle { conn.publish(ready) }
            activity.get().window.checkFrame(light.backdrop.surface, true)
            sheet.checkEdges(light.scrim, true, light.sheet.surface, true, left = light.sheet.surface, right = light.scrim, bottomX = 0)
            menu.checkFrame(Color.Transparent, true)
        } finally {
            activity.pause().stop().destroy()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [RemoteIcons::class, PaneOpening::class])
    fun losingAnOpenedNotificationPaneChangesTheEdgesWithTheWorkspaceNotice() {
        val (conn, ready) = connectedPane()
        val target = PaneAddress("s", "w", "p")
        val intent = paneIntent(target)
        val activity = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        val light = VeloPalettes.light
        try {
            val main = activity.get()
            val notice = compose.onNodeWithText("The original pane is unavailable.")
            compose.onNodeWithTag("screen-workspace").assertExists()
            assertTrue(target.isOpen(conn.state))
            main.window.checkEdges(light.backdrop.surface, true)
            for (missing in listOf(ready.copy(status = "disconnected"), ready.copy(windows = emptyList()))) {
                compose.runOnIdle { conn.publish(missing) }
                notice.assertExists()
                compose.onNodeWithTag("screen-workspace").assertDoesNotExist()
                assertSame(conn, host.active)
                assertFalse(target.isOpen(conn.state))
                main.window.checkEdges(light.chrome.surface, true)
                compose.runOnIdle { conn.publish(ready) }
                compose.onNodeWithTag("screen-workspace").assertExists()
                notice.assertDoesNotExist()
                main.window.checkEdges(light.backdrop.surface, true)
            }
        } finally {
            activity.pause().stop().destroy()
        }
    }

    private fun dismissOverlay(dialog: ComponentDialog = ShadowDialog.getLatestDialog() as ComponentDialog) {
        compose.runOnIdle { dialog.onBackPressedDispatcher.onBackPressed() }
        compose.runOnIdle { assertFalse(dialog.isShowing) }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w900dp-h894dp-notnight-420dpi")
    fun expandedSettingsAndItsMenuKeepTheDarkStartEdgesInDaytimeAuto() {
        SplashSeen.inProcess = true
        assertTrue(app.selectAppColorScheme(host.settings, AppColorScheme.Auto))
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val main = activity.get()
            compose.onNodeWithTag("start-settings-link").performClick()
            compose.onNodeWithTag("settings-nav-column").assertExists()
            assertEquals(AppAppearance(AppColorScheme.Auto, false), app.appearance)
            val sheet = main.checkOverlay(lightBars = false)
            sheet.checkEdges(VeloPalettes.light.scrim, false)
            compose.onNodeWithTag("workspace-undo-close-menu").performScrollTo().performClick()
            val menu = main.checkOverlay(lightBars = false)
            menu.checkEdges(Color.Transparent, false)
            assertNotSame(sheet, menu)
            dismissOverlay()
            host.sshQuestions.handle(listOf(SshQuestion(1, "prompt", "ssh://user@example.invalid", "Over expanded Settings")))
            compose.onNodeWithText("Over expanded Settings").assertExists()
            main.checkOverlay(lightBars = false).checkEdges(VeloPalettes.light.scrim, false)
            host.sshQuestions.handle(emptyList())
            compose.onNodeWithText("Over expanded Settings").assertDoesNotExist()
            sheet.checkEdges(VeloPalettes.light.scrim, false)
            compose.onNodeWithTag("settings-close").performClick()
            compose.onNodeWithTag("screen-settings").assertDoesNotExist()
            compose.onNodeWithTag("start-intro").assertExists()
            compose.runOnIdle { main.checkWindow(lightBars = false) }
        } finally {
            activity.pause().stop().destroy()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun anSshPromptFollowsTheHostEdgesAndKeepsBothIconsAcrossImeChanges() {
        SplashSeen.inProcess = true
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val main = activity.get()
            compose.onNodeWithTag("start-intro").assertExists()
            host.sshQuestions.handle(listOf(SshQuestion(1, "prompt", "ssh://user@example.invalid", "Test prompt")))
            compose.onNodeWithText("Test prompt").assertExists()
            val prompt = main.checkOverlay(lightBars = false)
            assertEquals(0, prompt.attributes.flags and FLAG_ALT_FOCUSABLE_IM)
            val ime = main.getSystemService(InputMethodManager::class.java)!!
            assertFalse(shadowOf(ime).isSoftInputVisible)
            compose.onNode(hasSetTextAction()).performTouchInput { click() }.assertIsFocused()
            compose.runOnIdle {
                ime.showSoftInput(prompt.currentFocus!!, 0)
                assertTrue(shadowOf(ime).isSoftInputVisible)
            }
            assertSame(prompt, main.checkOverlay(lightBars = false))
            compose.runOnIdle {
                ime.hideSoftInputFromWindow(prompt.decorView.windowToken, 0)
                assertFalse(shadowOf(ime).isSoftInputVisible)
            }
            assertSame(prompt, main.checkOverlay(lightBars = false))
            host.sshQuestions.handle(emptyList())
            compose.onNodeWithText("Test prompt").assertDoesNotExist()
            compose.runOnIdle { main.checkWindow(lightBars = false) }

            activity.newIntent(Intent("io.github.yhzion.velo.OPEN_PANE_NOTIFICATION", Uri.parse("velo-pane://open/missing")))
            compose.onNodeWithText("The original pane is unavailable.").assertExists()
            host.sshQuestions.handle(listOf(SshQuestion(2, "prompt", "ssh://user@example.invalid", "Another prompt")))
            compose.onNodeWithText("Another prompt").assertExists()
            val next = main.checkOverlay(lightBars = true)
            assertTrue(app.selectAppColorScheme(host.settings, AppColorScheme.Dark))
            assertSame(next, main.checkOverlay(lightBars = false, dark = true))
            assertTrue(app.selectAppColorScheme(host.settings, AppColorScheme.Light))
            assertSame(next, main.checkOverlay(lightBars = true))
            host.sshQuestions.handle(emptyList())
            compose.onNodeWithText("Another prompt").assertDoesNotExist()
            compose.runOnIdle { main.checkWindow(lightBars = true) }
        } finally {
            activity.pause().stop().destroy()
        }
    }

    @Implements(NativeRemoteIconRules::class)
    class RemoteIcons {
        @Implementation fun parse(value: String, forDevice: Boolean) = FakeRemoteIconRules.Plain.parse(value, forDevice)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [RemoteIcons::class])
    fun theConnectionPopoverOverTheLightWorkspaceKeepsDarkIcons() {
        SplashSeen.inProcess = true
        host.addRemote("Workspace", "https://workspace.example.invalid")
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val main = activity.get()
            compose.onNodeWithTag("screen-workspace").assertExists()
            compose.onNodeWithTag("rail-connection").performClick()
            main.checkOverlay(lightBars = true).checkFrame(VeloPalettes.light.scrim, true)
            dismissOverlay()
            compose.runOnIdle { main.checkWindow(lightBars = true) }
        } finally {
            activity.pause().stop().destroy()
        }
    }
}

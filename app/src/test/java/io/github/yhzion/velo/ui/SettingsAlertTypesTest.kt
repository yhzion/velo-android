package io.github.yhzion.velo.ui

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.content.SharedPreferences
import android.media.AudioManager
import android.provider.Settings as AndroidSettings
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.KeyEvent
import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.ui.unit.height
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.ActivitySound
import io.github.yhzion.velo.PaneAlertKind
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.ui.theme.MinTouch
import io.github.yhzion.velo.ui.theme.sliderFraction
import io.github.yhzion.velo.ui.theme.sliderValue
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Alert types, the page of the alert kinds under the two switches of the Notifications page (#921). A kind's
 * notification and its sound are each dimmed, and take no tap, while the switch above them is off or Android holds
 * that kind back, and what each kind saved stays saved (D5); the page says why over the kinds, with a Change link
 * back to the switch; a sound menu is on only while its kind's sound and all activity sounds are on, and a sound the page
 * played to hear it is the page's own to stop, by its kind. The Notifications page keeps to 620dp at the phone's width
 * whatever Android holds back, the phone and the volume: it says what is held back in one line beside the way to allow it
 * (Android's own question, and, where Velo cannot say whether Android asks again, Android's settings too), and why the sounds
 * are silent in one line that follows the ringer and Do Not Disturb as they change while the page is open.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi", shadows = [ShadowVeloCore::class],
    instrumentedPackages = [CorePackage])
class SettingsAlertTypesTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val audio = app.getSystemService(AudioManager::class.java)
    private lateinit var fake: FakeSettingsHost
    private lateinit var session: SettingsSession
    private lateinit var view: View
    /** The activity the page is composed in: where Android is asked for the permission, and where its answer comes back. */
    private lateinit var activity: Activity
    /** The settings' own lifecycle in the shell: the test moves it as leaving for Android's settings and coming back does. */
    private lateinit var shellLife: LifecycleRegistry
    private var width by mutableIntStateOf(FoldedWidth)
    private var size by mutableStateOf(UiSize.Medium)
    private var pageShown by mutableStateOf(true)
    private val life = TestLifecycle()

    /** What the page was told: each sound picked to hear it, with its kind and volume, and each stop it asked for. */
    private val heard = mutableListOf<Triple<PaneAlertKind, ActivitySound, Float>>()
    private var stops = 0
    private var knob = 0.dp
    private val colours = mutableListOf<Int>()

    /** The page's own lifecycle, as the settings' is: the test moves it as leaving for Android's settings and coming back does. */
    private class TestLifecycle : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }

    /** The settings as [SettingsShellFrame] draws them at [width], here at the text size [size] too (#917's Small). */
    private fun shell(start: SettingsRoute = SettingsRoute(SettingsCategory.Notifications), prepare: FakeSettingsHost.() -> Unit = {}) {
        compose.setContent {
            val base = LocalConfiguration.current
            val config = remember(width) { Configuration(base).apply { screenWidthDp = width; screenHeightDp = ShellHeight } }
            fake = remember { FakeSettingsHost(app).apply(prepare) }
            session = rememberSettingsSession(start)
            view = LocalView.current
            shellLife = LocalLifecycleOwner.current.lifecycle as LifecycleRegistry
            CompositionLocalProvider(
                LocalConfiguration provides config, LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides fake.keyLayoutRules,
                LocalReorderRules provides FakeReorderRules(),
            ) {
                val marks = listOf(VeloTheme.colors.sheet.warning, VeloTheme.colors.sheet.ok, VeloTheme.colors.sheet.danger, VeloTheme.colors.sheet.accent).map { it.toArgb() }
                VeloTheme(size) { colours += marks; Box(Modifier.requiredSize(width.dp, ShellHeight.dp)) { SettingsPanel(fake, onClose = {}, start, session = session) } }
            }
        }
        compose.waitForIdle()
    }

    /** The settings' own lifecycle moves as leaving for Android's settings and coming back does: what was allowed or held back there is read again. */
    private fun shellResumes() {
        compose.runOnIdle { shellLife.currentState = Lifecycle.State.STARTED }
        compose.runOnIdle { shellLife.currentState = Lifecycle.State.RESUMED }
        compose.waitForIdle()
    }

    /** The page [at] alone in a scroll, as the product gives it its place, with the sounds it picks and the stops it asks told to the test. */
    private fun page(at: SettingsLevel? = SettingsLevel.AlertTypes, prepare: FakeSettingsHost.() -> Unit = {}) {
        compose.setContent {
            fake = remember { FakeSettingsHost(app).apply(prepare) }
            session = remember { SettingsSession(SettingsRoute(SettingsCategory.Notifications, at), 0) }
            view = LocalView.current
            activity = LocalContext.current.activity()
            VeloTheme(size) {
                knob = VeloTheme.sizes.sliderKnob
                CompositionLocalProvider(LocalSettingsSession provides session, LocalLifecycleOwner provides life) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        if (pageShown) NotificationSettings(fake,
                            hear = { kind, sound, volume -> heard += Triple(kind, sound, volume) }, stopHearing = { stops++ })
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private tailrec fun Context.activity(): Activity = this as? Activity ?: (this as ContextWrapper).baseContext.activity()

    private fun allow() = shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    private fun hold(kind: PaneAlertKind) =
        manager.createNotificationChannel(NotificationChannel(kind.channel, kind.label, NotificationManager.IMPORTANCE_NONE))
    private fun prefs() = app.getSharedPreferences("fidelity-settings", Context.MODE_PRIVATE)
    private fun id(kind: PaneAlertKind) = alertTagId(kind)
    private fun openAlertTypes() { compose.onNodeWithTag("notifications-alert-types-nav-row").performScrollTo().performClick(); compose.waitForIdle() }

    /** The page's record of having asked Android for the permission, as a request leaves it; or none, as if Velo never asked. */
    private fun askedRecord(asked: Boolean) = app.getSharedPreferences(PermissionAsksPrefs, Context.MODE_PRIVATE).edit().apply {
        if (asked) putBoolean(PermissionAskedKey, true) else remove(PermissionAskedKey)
    }.apply()

    /**
     * Android's answer to the request for the permission the page made last in [activity]: refused ([denied]) or given. It
     * is taken from where the activity keeps the requests it awaits results of, so a request made again after one was
     * answered is found here as its own: a tap that was to ask Android again and asked nothing fails here. A refused
     * answer is what a question dismissed, with neither button pressed, and a refusal with no question both come back as;
     * which one it was, a test says with what the activity explains of the permission before and after.
     */
    private fun androidAnswers(denied: Boolean) {
        val question = shadowOf(activity).nextStartedActivityForResult
        assertNotNull("the page did not ask Android again", question)
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", question.intent.action)
        // Android keeps each request on two lists; the one every started activity is on is read here as well, so that it holds none answered.
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", shadowOf(app).nextStartedActivity.action)
        shadowOf(activity).receiveResult(question.intent, if (denied) Activity.RESULT_CANCELED else Activity.RESULT_OK, null)
        compose.waitForIdle()
    }

    /** What the activity says of the permission: whether Android explains an earlier refusal ([earlierRefusal]), as it does from a first denial. */
    private fun androidExplains(earlierRefusal: Boolean) =
        shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS, earlierRefusal)

    /** The phone's ringer changed while the page is open, as the volume keys change it: Android sets it and says so to whoever listens. */
    private fun ringerChangesTo(mode: Int) {
        audio.ringerMode = mode
        app.sendBroadcast(Intent(AudioManager.RINGER_MODE_CHANGED_ACTION).putExtra(AudioManager.EXTRA_RINGER_MODE, mode))
        compose.waitForIdle()
    }

    /** Do Not Disturb changed while the page is open, as the quick settings change it. */
    private fun doNotDisturbChangesTo(filter: Int) {
        manager.setInterruptionFilter(filter)
        app.sendBroadcast(Intent(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED))
        compose.waitForIdle()
    }

    /** The keys of the saved settings whose value is not what it was in [before]. */
    private fun changed(before: Map<String, Any?>): Set<String> =
        prefs().all.let { now -> (before.keys + now.keys).filter { before[it] != now[it] }.toSet() }

    /** Each kind with its own words: Blocked, Error and Terminal post a notification, Done and Working do not; Error and Working make a sound. */
    private fun Settings.eachKindItsOwn() {
        for (kind in PaneAlertKind.entries) { savePosts(kind, kind == PaneAlertKind.Blocked || kind == PaneAlertKind.Error || kind == PaneAlertKind.Terminal); savePlays(kind, kind == PaneAlertKind.Error || kind == PaneAlertKind.Working) }
    }

    /** A sound picked for [kind] in its menu: the page asks to hear it. */
    private fun pick(kind: PaneAlertKind, sound: ActivitySound) {
        row("alert-${id(kind)}-sound-menu").performClick()
        compose.onNode(isSelectable() and hasText(sound.name)).performClick()
        compose.waitForIdle()
    }

    /** Asserts on the row [part] of every kind in turn, each scrolled into view first. */
    private fun eachRow(part: String, check: SemanticsNodeInteraction.() -> Unit) {
        for (kind in PaneAlertKind.entries) compose.onNodeWithTag("alert-${id(kind)}-$part").performScrollTo().check()
    }

    /** The node keeps a 48dp target to the device pixel, where the assert with a tolerance lets 47.5dp through (#917). */
    private fun SemanticsNodeInteraction.keepsItsTarget() = assertTrue("the node is ${getUnclippedBoundsInRoot().height} high", getUnclippedBoundsInRoot().height >= MinTouch)

    /** The node a tag names, scrolled into view. */
    private fun row(tag: String) = compose.onNodeWithTag(tag).performScrollTo()

    /** What the value of the row [tag] says, as "3 notify · 3 sound". */
    private fun value(tag: String) = compose.onNodeWithTag("$tag-value", useUnmergedTree = true).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }

    /** What the line [tag] says, in the words it is written in: read directly, so that the test does not compare a wording with itself. */
    private fun line(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }

    // The pages (#921).

    @Test fun `the alert types row opens the page of the kinds, each with its dot and its two rows`() {
        allow()
        shell()
        compose.onNodeWithTag("alert-needs-response-notification-row").assertDoesNotExist()
        row("notifications-alert-types-nav-row").performClick()
        compose.waitForIdle()
        assertEquals(SettingsLevel.AlertTypes, session.level)
        compose.onNodeWithTag("settings-page-title").assertTextEquals("Alert types")
        compose.onNodeWithTag("notifications-background-row").assertDoesNotExist()
        // Five dots (G7), each in the colour that marks its kind, as Rex for Mac's badges do: amber, green, red, and the accent twice.
        for ((kind, colour) in PaneAlertKind.entries.zip(listOf(colours[0], colours[1], colours[2], colours[3], colours[3]))) {
            val node = compose.onNodeWithTag("alert-${id(kind)}-dot", useUnmergedTree = true).performScrollTo()
            node.assertWidthIsEqualTo(8.dp).assertHeightIsEqualTo(8.dp)
            val pixels = node.captureToImage().toPixelMap()
            assertEquals("$kind's dot keeps its colour", colour, pixels[pixels.width / 2, pixels.height / 2].toArgb())
            // Two rows per kind (G7), 56 high: its notification and its sound.
            val rows = compose.onAllNodes(isToggleable() and hasAnyAncestor(hasTestTag("alert-${id(kind)}")), useUnmergedTree = true).fetchSemanticsNodes()
            assertEquals("$kind has two rows", 2, rows.size)
            row("alert-${id(kind)}-notification-row").assertHeightIsEqualTo(56.dp)
            row("alert-${id(kind)}-sound-row").assertHeightIsEqualTo(56.dp)
        }
    }

    @Test fun `turning show background notifications off dims the five notification switches and keeps what each kind saved`() {
        allow()
        shell { settings.eachKindItsOwn() }
        val before = prefs().all
        row("notifications-background-row").performClick()
        assertEquals("only the switch itself was written", setOf("activityNotices"), changed(before))
        openAlertTypes()
        eachRow("notification-row") { assertIsNotEnabled() }
        eachRow("sound-row") { assertIsEnabled() }
        // What each kind saved is what its dimmed switch still shows, and a tap on one changes nothing.
        for ((kind, on) in listOf(PaneAlertKind.Blocked to true, PaneAlertKind.Done to false, PaneAlertKind.Error to true, PaneAlertKind.Working to false, PaneAlertKind.Terminal to true)) {
            val switch = row("alert-${id(kind)}-notification-row")
            if (on) switch.assertIsOn() else switch.assertIsOff()
            switch.performTouchInput { click() }
        }
        assertEquals("nothing was written for a kind", setOf("activityNotices"), changed(before))
        // The Terminal kind's notification is on here: it still posts while Velo is in the foreground, and the line says so.
        row("alert-types-notices-note").assertTextEquals("$NoticesOffNote $ForegroundNote")
        compose.onNodeWithTag("alert-types-sounds-note").assertDoesNotExist()
        // The other axis is as it was: a kind's sound can still be switched.
        row("alert-work-completed-sound-row").performClick()
        assertEquals(setOf("activityNotices", "mutedActivityStatuses"), changed(before))
        // The page's Change link goes back to the Notifications page at the switch that changes it.
        row("alert-types-notices-change").performClick()
        compose.waitForIdle()
        assertNull(session.level)
        assertEquals("notifications-background", session.shown.tag)
        row("notifications-background-row").assertIsDisplayed().assertIsOff().performClick()
        // Turned on again, every kind's switch works, with what it saved.
        openAlertTypes()
        eachRow("notification-row") { assertIsEnabled() }
        compose.onNodeWithTag("alert-types-notices-note").assertDoesNotExist()
        row("alert-needs-response-notification-row").assertIsOn()
        row("alert-work-completed-notification-row").assertIsOff()
        row("alert-terminal-notification-row").assertIsOn()
    }

    @Test fun `turning play activity sounds off dims the five sound switches and their menus and keeps what each kind saved`() {
        allow()
        shell { settings.eachKindItsOwn(); settings.saveSound(PaneAlertKind.Done, ActivitySound.Warning) }
        val before = prefs().all
        row("notifications-sounds-row").performClick()
        assertEquals("only the switch itself was written", setOf("activitySounds"), changed(before))
        openAlertTypes()
        eachRow("sound-row") { assertIsNotEnabled() }
        eachRow("notification-row") { assertIsEnabled() }
        for (kind in PaneAlertKind.entries) {
            val menu = row("alert-${id(kind)}-sound-menu")
            menu.assertIsNotEnabled()
            // A screen reader hears why the menu takes no pick (all activity sounds are off, whatever its kind saved), then the sound its kind saved.
            assertEquals(listOf(ActivitySoundsOffState, "Sound: ${fake.settings.soundFor(kind).name}"),
                Speech.saidAt(view, menu.fetchSemanticsNode().id))
        }
        row("alert-types-sounds-note").assertTextEquals(SoundsOffNote)
        compose.onNodeWithTag("alert-types-notices-note").assertDoesNotExist()
        eachRow("sound-row") { performTouchInput { click() } }
        assertEquals("nothing was written for a kind", setOf("activitySounds"), changed(before))
        row("alert-types-sounds-change").performClick()
        compose.waitForIdle()
        assertNull(session.level)
        assertEquals("notifications-sounds", session.shown.tag)
        row("notifications-sounds-row").assertIsDisplayed().assertIsOff().performClick()
        openAlertTypes()
        eachRow("sound-row") { assertIsEnabled() }
        compose.onNodeWithTag("alert-types-sounds-note").assertDoesNotExist()
        row("alert-work-failed-sound-row").assertIsOn()
        row("alert-work-completed-sound-row").assertIsOff()
    }

    @Test fun `with both switches off both axes are dimmed, the page says both, and the row says what still notifies in the foreground`() {
        allow()
        shell { settings.eachKindItsOwn() }
        val before = prefs().all
        row("notifications-background-row").performClick()
        row("notifications-sounds-row").performClick()
        // Not Off: the Terminal kind's notification is on, and still posts while Velo is in the foreground.
        assertEquals("1 in the foreground", value("notifications-alert-types-nav"))
        openAlertTypes()
        eachRow("notification-row") { assertIsNotEnabled() }
        eachRow("sound-row") { assertIsNotEnabled() }
        eachRow("sound-menu") { assertIsNotEnabled() }
        row("alert-types-notices-note").assertTextEquals("$NoticesOffNote $ForegroundNote")
        row("alert-types-sounds-note").assertTextEquals(SoundsOffNote)
        eachRow("notification-row") { performTouchInput { click() } }
        eachRow("sound-row") { performTouchInput { click() } }
        assertEquals("nothing was written for a kind", setOf("activityNotices", "activitySounds"), changed(before))
    }

    @Test fun `with background notifications off and terminal notifications on, the row and the page say that it still notifies in the foreground`() {
        allow()
        shell { settings.savePosts(PaneAlertKind.Terminal, true) }
        val nav = "notifications-alert-types-nav"
        // With the switch on, the Terminal kind's notification is counted with the others', and nothing is said of the foreground.
        assertEquals("4 notify · 3 sound", value(nav))
        row("notifications-background-row").performClick()
        // No kind is posted in the background, but the Terminal kind's notification is posted while Velo is in the foreground, whatever the
        // switch above (AppController's gate): the row does not say Off, and says what still notifies and where.
        assertEquals("3 sound · 1 in the foreground", value(nav))
        // The sounds off too: the Terminal kind alone is left of the summary, and the row still does not say Off.
        row("notifications-sounds-row").performClick()
        assertEquals("1 in the foreground", value(nav))
        openAlertTypes()
        // D5 still dims all five switches, with what each saved shown.
        eachRow("notification-row") { assertIsNotEnabled() }
        row("alert-terminal-notification-row").assertIsOn()
        row("alert-types-notices-note").assertTextEquals("$NoticesOffNote $ForegroundNote")
        // The kind switched off: then nothing would notify, the page's line is the switch's alone, and the row says Off.
        fake.settings.savePosts(PaneAlertKind.Terminal, false)
        compose.waitForIdle()
        row("alert-terminal-notification-row").assertIsOff()
        row("alert-types-notices-note").assertTextEquals(NoticesOffNote)
        assertTrue("nothing would notify in the foreground", foregroundAlerts(fake.settings, HeldBackAlerts.NONE).isEmpty())
        // Switched on again, and held back in Android: nothing notifies anywhere, and neither the page nor the row speaks of the foreground.
        fake.settings.savePosts(PaneAlertKind.Terminal, true)
        hold(PaneAlertKind.Terminal)
        shellResumes()
        row("alert-terminal-notification-row").assertIsNotEnabled().assertIsOn()
        row("alert-types-notices-note").assertTextEquals(NoticesOffNote)
        compose.onNodeWithTag("settings-back").performClick()
        compose.waitForIdle()
        assertNull(session.level)
        assertEquals("Off", value(nav))
        row("notifications-sounds-row").performClick()
        assertEquals("3 sound", value(nav))
    }

    // What Android holds back (#921).

    @Test fun `android not yet allowed to show the notifications dims only the notification switches, and each page says how to change it`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shell { settings.eachKindItsOwn() }
        // Never asked: Android's own question is the way, and the page offers it in a line beside the link.
        row("notifications-permission-note").assertTextEquals("Alerts not allowed yet.")
        compose.onNodeWithTag("notifications-android-settings").assertDoesNotExist()
        assertEquals("2 sound", value("notifications-alert-types-nav"))
        openAlertTypes()
        eachRow("notification-row") { assertIsNotEnabled() }
        eachRow("sound-row") { assertIsEnabled() }
        row("alert-types-notices-note").assertTextEquals("Velo's notifications are not allowed yet.")
        row("alert-types-notices-change").performClick()
        compose.waitForIdle()
        assertNull(session.level)
        assertEquals("notifications-background", session.shown.tag)
        // The link is under that switch, and asks Android.
        row("notifications-allow").assertIsDisplayed().performClick()
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", shadowOf(app).nextStartedActivity.action)
    }

    @Test fun `notifications turned off for the app in android are said with the page that turns them on`() {
        allow()
        shadowOf(manager).setNotificationsEnabled(false)
        shell()
        row("notifications-permission-note").assertTextEquals(AppHeldLine)
        compose.onNodeWithTag("notifications-allow").assertDoesNotExist()
        row("notifications-android-settings").performClick()
        assertEquals(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS, shadowOf(app).nextStartedActivity.action)
        assertTrue("the page is ${contentHeight()} high with its banner", contentHeight() <= 620.dp)
        openAlertTypes()
        eachRow("notification-row") { assertIsNotEnabled() }
        eachRow("sound-row") { assertIsEnabled() }
        row("alert-types-notices-note").assertTextEquals(AppHeldNote)
    }

    @Test fun `kinds android turned off by itself are counted on the notifications page and named on the alert types page`() {
        allow()
        hold(PaneAlertKind.Done)
        shell()
        // Counted in one line, with Android's page for the app, where every kind's channel is.
        assertEquals("Android turned off 1 alert.", line("notifications-permission-note"))
        compose.onNodeWithTag("notifications-allow").assertDoesNotExist()
        hold(PaneAlertKind.Error)
        shellResumes()
        assertEquals("Android turned off 2 alerts.", line("notifications-permission-note"))
        row("notifications-android-settings").performClick()
        assertEquals(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS, shadowOf(app).nextStartedActivity.action)
        assertTrue("the page is ${contentHeight()} high with two kinds held", contentHeight() <= 620.dp)
        assertEquals("1 notify · 3 sound", value("notifications-alert-types-nav"))
        openAlertTypes()
        // Both kinds are named on the page of the kinds, and only their switches are dimmed.
        val said = "Android turned off these alerts: Work completed, Work failed."
        row("alert-work-completed-notification-row").assertIsNotEnabled()
        row("alert-work-failed-notification-row").assertIsNotEnabled()
        row("alert-needs-response-notification-row").assertIsEnabled()
        row("alert-work-started-notification-row").assertIsEnabled()
        row("alert-terminal-notification-row").assertIsEnabled()
        eachRow("sound-row") { assertIsEnabled() }
        row("alert-types-notices-note").assertTextEquals(said)
        // A kind Android lets through can still be switched; a held one cannot.
        row("alert-needs-response-notification-row").performClick()
        assertFalse(fake.settings.posts(PaneAlertKind.Blocked))
        val held = fake.settings.posts(PaneAlertKind.Done)
        row("alert-work-completed-notification-row").performTouchInput { click() }
        assertEquals(held, fake.settings.posts(PaneAlertKind.Done))
        // The other three kinds turned off too: with every kind held, the link is still the app's page, where each of them is.
        for (kind in PaneAlertKind.entries.filter { it != PaneAlertKind.Done && it != PaneAlertKind.Error }) hold(kind)
        shellResumes()
        compose.onNodeWithTag("settings-back").performClick()
        compose.waitForIdle()
        assertEquals("Android turned off 5 alerts.", line("notifications-permission-note"))
        row("notifications-android-settings").performClick()
        assertEquals(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS, shadowOf(app).nextStartedActivity.action)
    }

    @Test fun `where android explains nothing after a request, both ways are offered, allow asks android again, and nothing is said of asking`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        page(at = null)
        row("notifications-permission-note").assertTextEquals("Alerts not allowed yet.")
        compose.onNodeWithTag("notifications-android-settings").assertDoesNotExist()
        row("notifications-allow").performClick()
        // Refused, with nothing explained before it or since: the answer of a question dismissed with neither button pressed, and
        // of a refusal with no question. Whether Android asks again is not for Velo to say, so it says neither and offers both ways.
        androidAnswers(denied = true)
        row("notifications-permission-note").assertTextEquals("Alerts not allowed.")
        row("notifications-allow").assertIsDisplayed()
        row("notifications-android-settings").assertIsDisplayed()
        assertTrue("the page is ${contentHeight()} high with both links", contentHeight() <= 620.dp)
        compose.runOnIdle { session.go(SettingsRoute(SettingsCategory.Notifications, SettingsLevel.AlertTypes)) }
        compose.waitForIdle()
        row("alert-types-notices-note").assertTextEquals("Velo's notifications are not allowed.")
        compose.runOnIdle { session.go(SettingsRoute(SettingsCategory.Notifications)) }
        compose.waitForIdle()
        // Allow asks Android again: the request is found where the first was answered and answered as before, and the page is as it was.
        row("notifications-allow").performClick()
        androidAnswers(denied = true)
        row("notifications-permission-note").assertTextEquals("Alerts not allowed.")
        row("notifications-allow").assertIsDisplayed()
        row("notifications-android-settings").assertIsDisplayed()
        // Android's settings, which allow it however Android answers.
        row("notifications-android-settings").performClick()
        assertEquals(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS, shadowOf(app).nextStartedActivity.action)
        // The record outlives the page: opened again, nothing more is said, and both ways are still offered.
        compose.runOnIdle { pageShown = false }
        compose.waitForIdle()
        compose.runOnIdle { pageShown = true }
        compose.waitForIdle()
        row("notifications-permission-note").assertTextEquals("Alerts not allowed.")
        row("notifications-allow").assertIsDisplayed()
        row("notifications-android-settings").assertIsDisplayed()
        // Given in Android's settings meanwhile: it is not held back any more, and the record is gone with it.
        allow()
        resume()
        compose.onNodeWithTag("notifications-permission-note").assertDoesNotExist()
        assertTrue("the record is gone with what it was kept for", app.getSharedPreferences(PermissionAsksPrefs, Context.MODE_PRIVATE).all.isEmpty())
    }

    @Test fun `a request while android explains an earlier refusal, whose question is dismissed, leaves the page as it was`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        androidExplains(true)
        page(at = null)
        row("notifications-permission-note").assertTextEquals("Alerts not allowed yet.")
        row("notifications-allow").performClick()
        // Dismissed with neither button pressed: the permission is as it was, and Android still explains the refusal before.
        androidAnswers(denied = true)
        row("notifications-permission-note").assertTextEquals("Alerts not allowed yet.")
        row("notifications-allow").assertIsDisplayed()
        compose.onNodeWithTag("notifications-android-settings").assertDoesNotExist()
    }

    @Test fun `android that stops explaining an earlier refusal, with no request made since, leaves both ways and says nothing of asking`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // A first refusal, which Android explains.
        androidExplains(true)
        page(at = null)
        // Its question asked again and dismissed: the permission and Android's explanation are as they were.
        row("notifications-allow").performClick()
        androidAnswers(denied = true)
        row("notifications-permission-note").assertTextEquals("Alerts not allowed yet.")
        compose.onNodeWithTag("notifications-android-settings").assertDoesNotExist()
        // Away from the app, Android's answers to the question are cleared, as resetting the app in its settings does, while the
        // app's own record stays. A second denial reads the same, and Velo does not choose: both ways, nothing said of asking again.
        androidExplains(false)
        resume()
        row("notifications-permission-note").assertTextEquals("Alerts not allowed.")
        row("notifications-allow").assertIsDisplayed()
        row("notifications-android-settings").assertIsDisplayed()
        compose.runOnIdle { session.go(SettingsRoute(SettingsCategory.Notifications, SettingsLevel.AlertTypes)) }
        compose.waitForIdle()
        row("alert-types-notices-note").assertTextEquals("Velo's notifications are not allowed.")
        compose.runOnIdle { session.go(SettingsRoute(SettingsCategory.Notifications)) }
        compose.waitForIdle()
        // Allow asks Android, which answers as it stands.
        row("notifications-allow").performClick()
        androidAnswers(denied = true)
        row("notifications-permission-note").assertTextEquals("Alerts not allowed.")
        row("notifications-android-settings").assertIsDisplayed()
    }

    @Test fun `android that explains an earlier refusal still gets the allow link`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        askedRecord(asked = true)
        shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS, true)
        shell()
        row("notifications-permission-note").assertTextEquals("Alerts not allowed yet.")
        row("notifications-allow").assertIsDisplayed()
        row("notifications-allow").performClick()
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", shadowOf(app).nextStartedActivity.action)
        openAlertTypes()
        row("alert-types-notices-note").assertTextEquals("Velo's notifications are not allowed yet.")
    }

    @Test fun `the record of having asked is kept while the app is away, and cleared once android gives the permission`() {
        val prefs = app.getSharedPreferences(PermissionAsksPrefs, Context.MODE_PRIVATE)
        val question = PermissionQuestion(prefs)
        assertEquals("never asked: Velo has nothing to say of Android's question", PermissionAsk.Open, question.ask(rationale = false))
        // Asked: only that is kept. Android's explaining is Android's own to say, read each time, and nothing of what came
        // of the request is kept, as Android may clear its answers without the record going with them.
        question.noteAsked()
        assertEquals("only that Velo asked is kept", setOf(PermissionAskedKey), prefs.all.keys)
        assertEquals(PermissionAsk.Unclear, PermissionQuestion(prefs).ask(rationale = false))
        assertEquals("asked, and Android explains an earlier refusal", PermissionAsk.Open, PermissionQuestion(prefs).ask(rationale = true))
        PermissionQuestion(prefs).noteGiven()
        assertTrue("the record is gone with the permission", prefs.all.isEmpty())
        assertEquals("given since: a refusal to come is read as a first", PermissionAsk.Open, question.ask(rationale = false))
    }

    // Coming back from Android's settings (#921): what it allowed or silenced is read again as the page resumes.

    /** The page goes to the background and comes back, as it does when Android's settings were opened from it. */
    private fun resume() {
        compose.runOnIdle { life.registry.currentState = Lifecycle.State.STARTED }
        compose.runOnIdle { life.registry.currentState = Lifecycle.State.RESUMED }
        compose.waitForIdle()
    }

    @Test fun `coming back from android's settings shows what it allowed or held back`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        page()
        eachRow("notification-row") { assertIsNotEnabled() }
        row("alert-types-notices-note").assertTextEquals("Velo's notifications are not allowed yet.")
        // The permission is allowed there meanwhile: the page reads Android again as it resumes.
        allow()
        compose.waitForIdle()
        row("alert-needs-response-notification-row").assertIsNotEnabled()
        resume()
        eachRow("notification-row") { assertIsEnabled() }
        compose.onNodeWithTag("alert-types-notices-note").assertDoesNotExist()
        // And taken away again: dimmed once more.
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        resume()
        eachRow("notification-row") { assertIsNotEnabled() }
    }

    @Test fun `the banner of the notifications page leaves as the permission is allowed in android's settings`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        page(at = null)
        row("notifications-permission-note").assertTextEquals("Alerts not allowed yet.")
        allow()
        resume()
        compose.onNodeWithTag("notifications-permission-note").assertDoesNotExist()
        compose.onNodeWithTag("notifications-allow").assertDoesNotExist()
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        resume()
        row("notifications-allow").assertIsDisplayed()
    }

    // The sound menus and the volume (#921).

    @Test fun `a pick is heard only while its sound would be, and a sound picked is stopped when its kind or its page lets it go`() {
        allow()
        page { settings.saveSound(PaneAlertKind.Done, ActivitySound.Success); settings.saveActivityVolume(0.5f) }
        // Nothing of the page's is playing: a kind's sound turned off then stops no sound (one an alert is making is left to finish).
        compose.onNodeWithTag("alert-work-failed-sound-row").performClick()
        assertEquals("no sound is stopped that the page did not play", 0, stops)
        pick(PaneAlertKind.Done, ActivitySound.Ready)
        assertEquals(listOf(Triple(PaneAlertKind.Done, ActivitySound.Ready, 0.5f)), heard)
        assertEquals(ActivitySound.Ready, fake.settings.soundFor(PaneAlertKind.Done))
        // The kind's sound switched off: its menu is off and says so, a tap on it is no pick, and the sound picked is stopped.
        heard.clear()
        row("alert-work-completed-sound-row").performClick()
        assertEquals("the sound picked for the kind is stopped", 1, stops)
        val menu = row("alert-work-completed-sound-menu")
        menu.assertIsNotEnabled()
        assertEquals(KindSoundOffState, Speech.node(view, menu.fetchSemanticsNode().id).stateDescription.toString())
        menu.performTouchInput { click() }
        assertTrue("a tap on the off menu is no pick", heard.isEmpty())
        assertEquals(ActivitySound.Ready, fake.settings.soundFor(PaneAlertKind.Done))
        assertFalse("and turns no switch: the kind's sound stays off", fake.settings.plays(PaneAlertKind.Done))
        // All activity sounds off: every menu is off, and says that instead.
        fake.settings.saveActivitySounds(false)
        compose.waitForIdle()
        for (kind in PaneAlertKind.entries) {
            assertEquals(ActivitySoundsOffState, Speech.node(view, compose.onNodeWithTag("alert-${id(kind)}-sound-menu").fetchSemanticsNode().id).stateDescription.toString())
        }
        compose.onNodeWithTag("alert-needs-response-sound-menu").performScrollTo().performTouchInput { click() }
        assertTrue(heard.isEmpty())
        // Leaving after that sound was stopped stops nothing more.
        compose.runOnIdle { pageShown = false }
        compose.waitForIdle()
        assertEquals("stopped once, not again as the page is left", 1, stops)
    }

    @Test fun `turning off another kind's sound stops no sound, and a later pick moves what is the page's to stop`() {
        allow()
        page { settings.saveSound(PaneAlertKind.Done, ActivitySound.Success); settings.savePlays(PaneAlertKind.Working, true) }
        pick(PaneAlertKind.Done, ActivitySound.Ready)
        // Another kind's sound is turned off: the sound played for Done keeps sounding.
        compose.onNodeWithTag("alert-work-failed-sound-row").performClick()
        assertEquals("no sound is stopped for another kind", 0, stops)
        // A later pick for Working replaces it: from then on that one is the page's to stop, and Done's is not any more.
        pick(PaneAlertKind.Working, ActivitySound.Warning)
        row("alert-work-completed-sound-row").performClick()
        assertEquals("the kind whose pick was replaced stops nothing", 0, stops)
        row("alert-work-started-sound-row").performClick()
        assertEquals("the kind whose pick is sounding is stopped", 1, stops)
        // Leaving the page then stops nothing more.
        compose.runOnIdle { pageShown = false }
        compose.waitForIdle()
        assertEquals(1, stops)
    }

    @Test fun `leaving the page stops the sound it played to hear`() {
        allow()
        page { settings.saveSound(PaneAlertKind.Done, ActivitySound.Success) }
        pick(PaneAlertKind.Done, ActivitySound.Ready)
        assertEquals(1, heard.size)
        // Whatever is still playing of it does not outlive the page.
        compose.runOnIdle { pageShown = false }
        compose.waitForIdle()
        assertEquals("the page's sound is stopped as the page is left", 1, stops)
    }

    @Test fun `leaving the page stops no sound that the page did not play`() {
        allow()
        page()
        compose.runOnIdle { pageShown = false }
        compose.waitForIdle()
        assertEquals(0, stops)
    }

    private var writes = 0
    private val writesListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "activityVolume") writes++ }

    private fun countWrites() = prefs().registerOnSharedPreferenceChangeListener(writesListener)

    /** A hardware key pressed once, as Android delivers it. */
    private fun press(code: Int) = KeyEvent(NativeKeyEvent(0L, 0L, NativeKeyEvent.ACTION_DOWN, code, 0))

    @Test fun `the volume is saved when the move of the slider is over, not at each move of a finger`() {
        allow()
        page(at = null)
        countWrites()
        val slider = compose.onNodeWithTag("notifications-volume-slider")
        // The slider's own geometry: the knob keeps half its size inside each end of the track.
        val track = slider.fetchSemanticsNode().size.width.toFloat()
        val inset = with(compose.density) { knob.toPx() / 2 }
        val at80 = sliderValue(sliderFraction(track * 0.8f, track, inset), 0f..2f, 19)
        slider.performTouchInput {
            down(Offset(width * 0.5f, centerY))
            moveTo(Offset(width * 0.6f, centerY), 16)
            moveTo(Offset(width * 0.8f, centerY), 16)
        }
        compose.waitForIdle()
        assertEquals("nothing is saved while the finger moves", 0, writes)
        assertEquals(1f, fake.settings.activityVolume, 0f)
        assertEquals(volumeValue(at80), compose.onNodeWithTag("notifications-volume-slider").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        slider.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals("saved once, as the finger lifts", 1, writes)
        assertEquals(volumeValue(at80), volumeValue(fake.settings.activityVolume))
        // A tap saves the place it lands on the same way, once.
        val at25 = sliderValue(sliderFraction(track * 0.25f, track, inset), 0f..2f, 19)
        slider.performTouchInput { click(Offset(width * 0.25f, centerY)) }
        compose.waitForIdle()
        assertEquals(2, writes)
        assertEquals(volumeValue(at25), volumeValue(fake.settings.activityVolume))
    }

    @Test fun `the volume's keys move it a tenth at a time from 0 to 200 percent`() {
        allow()
        page(at = null)
        countWrites()
        val slider = compose.onNodeWithTag("notifications-volume-slider")
        slider.performSemanticsAction(SemanticsActions.RequestFocus)
        slider.performKeyPress(press(NativeKeyEvent.KEYCODE_DPAD_RIGHT))
        compose.waitForIdle()
        assertEquals(1, writes)
        assertEquals(volumeValue(1.1f), volumeValue(fake.settings.activityVolume))
        assertEquals(volumeValue(1.1f), compose.onNodeWithTag("notifications-volume-slider").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        // The stops are tenths all the way to 200 %, where one more step changes nothing.
        repeat(9) { slider.performKeyPress(press(NativeKeyEvent.KEYCODE_DPAD_RIGHT)) }
        compose.waitForIdle()
        assertEquals(2f, fake.settings.activityVolume, 0f)
        assertEquals(10, writes)
        slider.performKeyPress(press(NativeKeyEvent.KEYCODE_DPAD_RIGHT))
        compose.waitForIdle()
        assertEquals(10, writes)
        // And back down to 0 %, where the page says the sounds are silent and one more step changes nothing.
        repeat(20) { slider.performKeyPress(press(NativeKeyEvent.KEYCODE_DPAD_LEFT)) }
        compose.waitForIdle()
        assertEquals(0f, fake.settings.activityVolume, 1e-6f)
        assertEquals(30, writes)
        compose.onNodeWithTag("notifications-volume-note").assertTextEquals(ActivitySilence.Zero.words)
        slider.performKeyPress(press(NativeKeyEvent.KEYCODE_DPAD_LEFT))
        compose.waitForIdle()
        assertEquals(30, writes)
        // The range is still 0 to 2, in nineteen steps.
        val range = checkNotNull(slider.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ProgressBarRangeInfo))
        assertEquals(0f..2f, range.range)
        assertEquals(19, range.steps)
    }

    @Test fun `what silences the sounds is read in the order the app gives up in, and each line is found at its setting`() {
        val all = NotificationManager.INTERRUPTION_FILTER_ALL
        val dnd = NotificationManager.INTERRUPTION_FILTER_PRIORITY
        assertNull(activitySilence(1f, AudioManager.RINGER_MODE_NORMAL, all))
        assertEquals(ActivitySilence.Zero, activitySilence(0f, AudioManager.RINGER_MODE_SILENT, dnd))
        assertEquals(ActivitySilence.Vibrate, activitySilence(2f, AudioManager.RINGER_MODE_VIBRATE, dnd))
        assertEquals(ActivitySilence.Muted, activitySilence(1f, AudioManager.RINGER_MODE_SILENT, dnd))
        assertEquals(ActivitySilence.Dnd, activitySilence(1f, AudioManager.RINGER_MODE_NORMAL, dnd))
        assertEquals(ActivitySilence.Dnd, activitySilence(1f, AudioManager.RINGER_MODE_NORMAL, NotificationManager.INTERRUPTION_FILTER_NONE))
        // The search finds each line where it is written (#918): the phone's under Play activity sounds, the volume's under Sound volume.
        val settings = Settings(app.getSharedPreferences("silence-search", Context.MODE_PRIVATE))
        for (silence in ActivitySilence.entries) assertEquals(silence.words, silence.row, searchSettings(silence.words, settings, emptyList(), TailnetState.Off).first().route.setting)
        assertEquals("notifications-sounds", searchSettings("do not disturb", settings, emptyList(), TailnetState.Off).first().route.setting)
    }

    @Test fun `the volume says what keeps the sounds silent, read again as the page comes back`() {
        allow()
        page(at = null)
        compose.onNodeWithTag("notifications-sounds-note").assertDoesNotExist()
        compose.onNodeWithTag("notifications-volume-note").assertDoesNotExist()
        // The phone was silenced in Android's quick settings while the page was away: Do Not Disturb, then the ringer.
        manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        resume()
        row("notifications-sounds-note").assertTextEquals(ActivitySilence.Dnd.words)
        manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
        resume()
        row("notifications-sounds-note").assertTextEquals(ActivitySilence.Vibrate.words)
        audio.ringerMode = AudioManager.RINGER_MODE_SILENT
        resume()
        row("notifications-sounds-note").assertTextEquals(ActivitySilence.Muted.words)
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        resume()
        compose.onNodeWithTag("notifications-sounds-note").assertDoesNotExist()
        // The volume itself is the page's own to read: 0 % says so at once, and before the phone.
        audio.ringerMode = AudioManager.RINGER_MODE_SILENT
        fake.settings.saveActivityVolume(0f)
        compose.waitForIdle()
        compose.onNodeWithTag("notifications-volume-note").assertTextEquals(ActivitySilence.Zero.words)
        compose.onNodeWithTag("notifications-sounds-note").assertDoesNotExist()
        // With activity sounds off there is no volume to speak of.
        fake.settings.saveActivitySounds(false)
        compose.waitForIdle()
        compose.onNodeWithTag("notifications-volume-slider").assertDoesNotExist()
        compose.onNodeWithTag("notifications-volume-note").assertDoesNotExist()
    }

    @Test fun `what keeps the sounds silent follows the ringer and do not disturb as they change while the page is open`() {
        allow()
        page(at = null)
        compose.onNodeWithTag("notifications-sounds-note").assertDoesNotExist()
        // The ringer changes with the volume keys, and Do Not Disturb in the quick settings, while the page is shown: it is neither
        // left nor resumed, and the line is the phone's at once.
        ringerChangesTo(AudioManager.RINGER_MODE_VIBRATE)
        row("notifications-sounds-note").assertTextEquals(ActivitySilence.Vibrate.words)
        ringerChangesTo(AudioManager.RINGER_MODE_SILENT)
        row("notifications-sounds-note").assertTextEquals(ActivitySilence.Muted.words)
        doNotDisturbChangesTo(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        // The ringer is read before Do Not Disturb, as the app's gate gives up.
        row("notifications-sounds-note").assertTextEquals(ActivitySilence.Muted.words)
        ringerChangesTo(AudioManager.RINGER_MODE_NORMAL)
        row("notifications-sounds-note").assertTextEquals(ActivitySilence.Dnd.words)
        // And let ring again: the warning that was true a moment ago leaves.
        doNotDisturbChangesTo(NotificationManager.INTERRUPTION_FILTER_ALL)
        compose.onNodeWithTag("notifications-sounds-note").assertDoesNotExist()
    }

    @Test fun `the phone is listened to only while the page is resumed`() {
        allow()
        page(at = null)
        // The page is away, as in Android's settings, and the phone is silenced meanwhile: nothing listens until it is back, and the
        // phone is read then.
        compose.runOnIdle { life.registry.currentState = Lifecycle.State.STARTED }
        ringerChangesTo(AudioManager.RINGER_MODE_VIBRATE)
        compose.onNodeWithTag("notifications-sounds-note").assertDoesNotExist()
        compose.runOnIdle { life.registry.currentState = Lifecycle.State.RESUMED }
        compose.waitForIdle()
        row("notifications-sounds-note").assertTextEquals(ActivitySilence.Vibrate.words)
        // Gone for good: the page is not composed any more, and what the phone does reaches none of it.
        compose.runOnIdle { pageShown = false }
        compose.waitForIdle()
        ringerChangesTo(AudioManager.RINGER_MODE_SILENT)
        compose.onNodeWithTag("notifications-content").assertDoesNotExist()
    }

    // The row's summary (#921).

    @Test fun `the alert types row counts the kinds that would notify and sound, as the switches stand`() {
        allow()
        shell()
        // By default three kinds post a notification and three make a sound; Work started and Terminal notifications are off.
        assertEquals("3 notify · 3 sound", value("notifications-alert-types-nav"))
        row("notifications-background-row").performClick()
        assertEquals("3 sound", value("notifications-alert-types-nav"))
        row("notifications-background-row").performClick()
        row("notifications-sounds-row").performClick()
        assertEquals("3 notify", value("notifications-alert-types-nav"))
        row("notifications-background-row").performClick()
        assertEquals("Off", value("notifications-alert-types-nav"))
    }

    @Test fun `with every kind switched off the alert types row says Off, though both switches are on`() {
        allow()
        shell { for (kind in PaneAlertKind.entries) { settings.savePosts(kind, false); settings.savePlays(kind, false) } }
        assertEquals("Off", value("notifications-alert-types-nav"))
    }

    // The page kept as the screen folds (H1), and the small text size (#917).

    private fun pageScroll() = compose.onNode(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyDescendant(hasTestTag("alert-types-content")),
    ).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    @Test fun `folding and unfolding keeps the alert types page, its place and what was switched there`() {
        allow()
        shell(SettingsRoute(SettingsCategory.Notifications, SettingsLevel.AlertTypes))
        // The page is scrolled a way down by hand, and a switch of a kind in view there is turned on.
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyDescendant(hasTestTag("alert-types-content")))
            .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 40f) }
        compose.waitForIdle()
        compose.onNodeWithTag("alert-work-started-notification-row").performClick()
        compose.onNodeWithTag("alert-work-started-notification-row").assertIsOn()
        val scrolled = pageScroll()
        assertTrue("the page was scrolled down", scrolled > 0f)
        width = UnfoldedWidth
        compose.waitForIdle()
        compose.onNodeWithTag("settings-back").assertTextContains("Notifications")
        compose.onNodeWithTag("alert-work-started-notification-row").assertIsOn()
        assertEquals(scrolled, pageScroll(), 1f)
        width = FoldedWidth
        compose.waitForIdle()
        compose.onNodeWithTag("settings-page-title").assertTextEquals("Alert types")
        compose.onNodeWithTag("alert-work-started-notification-row").assertIsOn()
        assertEquals(scrolled, pageScroll(), 1f)
    }

    @Test fun `at the small text size every switch, menu and link of the alert types page keeps a 48dp target`() {
        size = UiSize.Small
        allow()
        shell { settings.saveActivitySounds(false); settings.saveActivityNotices(false) }
        openAlertTypes()
        eachRow("notification-row") { keepsItsTarget() }
        eachRow("sound-row") { keepsItsTarget() }
        eachRow("sound-menu") { keepsItsTarget() }
        row("alert-types-notices-change").keepsItsTarget()
        row("alert-types-sounds-change").keepsItsTarget()
    }

    @Test fun `at the small text size the links of the notifications page's banner keep a 48dp target`() {
        size = UiSize.Small
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shell()
        row("notifications-allow").keepsItsTarget()
        // After a request that Android did not explain: both links, each on one line with it.
        askedRecord(asked = true)
        shellResumes()
        row("notifications-allow").keepsItsTarget()
        row("notifications-android-settings").keepsItsTarget()
        // For the app's notifications turned off in Android: the other link alone.
        allow()
        shadowOf(manager).setNotificationsEnabled(false)
        shellResumes()
        compose.onNodeWithTag("notifications-allow").assertDoesNotExist()
        row("notifications-android-settings").keepsItsTarget()
    }

    @Test fun `a screen reader hears a dimmed switch's saved state and why a sound menu takes no pick`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shell { settings.eachKindItsOwn(); settings.saveActivitySounds(false) }
        openAlertTypes()
        for ((kind, on) in listOf(PaneAlertKind.Blocked to true, PaneAlertKind.Done to false)) {
            val info = Speech.node(view, row("alert-${id(kind)}-notification-row").fetchSemanticsNode().id)
            assertFalse(info.isEnabled)
            assertTrue(info.isCheckable)
            assertEquals(on, info.isChecked)
        }
        val menu = row("alert-work-failed-sound-menu")
        assertFalse(Speech.node(view, menu.fetchSemanticsNode().id).isEnabled)
        assertEquals(listOf(ActivitySoundsOffState, "Sound: ${fake.settings.soundFor(PaneAlertKind.Error).name}"), Speech.saidAt(view, menu.fetchSemanticsNode().id))
        // Each Change link is called by the switch it goes to.
        assertEquals(listOf("Change Show background notifications"), Speech.saidAt(view, compose.onNodeWithTag("alert-types-notices-change").fetchSemanticsNode().id))
        assertEquals(listOf("Change Play activity sounds"), Speech.saidAt(view, compose.onNodeWithTag("alert-types-sounds-change").fetchSemanticsNode().id))
    }

    @Test fun `a screen reader hears each link of the banner by what it does`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shell()
        assertEquals(listOf("Allow notifications"), Speech.saidAt(view, compose.onNodeWithTag("notifications-allow").fetchSemanticsNode().id))
        askedRecord(true)
        allow()
        shadowOf(manager).setNotificationsEnabled(false)
        shellResumes()
        assertEquals(listOf("Open Android settings"), Speech.saidAt(view, compose.onNodeWithTag("notifications-android-settings").fetchSemanticsNode().id))
    }

    /**
     * The brightest pixel of the words of the row [tag], in the 40 % of it at its start where its label lies and
     * neither its switch nor its menu: the colour its words are written in.
     */
    private fun inkOf(tag: String): Float {
        val image = row(tag).captureToImage().toPixelMap()
        var brightest = 0f
        for (y in 0 until image.height) for (x in 0 until image.width * 2 / 5) {
            brightest = maxOf(brightest, image[x, y].red + image[x, y].green + image[x, y].blue)
        }
        return brightest
    }

    @Test fun `only the axis that cannot act is dimmed, and only while it cannot`() {
        allow()
        page()
        val notice = "alert-needs-response-notification-row"
        val sound = "alert-needs-response-sound-row"
        val (noticeInk, soundInk) = inkOf(notice) to inkOf(sound)
        assertTrue("the words of a switch that can act are written in the page's bright ink: $noticeInk", noticeInk > 2f && soundInk > 2f)
        // Android takes the permission away while the page is away: the notification row is dimmed, the sound row beside it is as it was.
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        resume()
        assertTrue("the dimmed row is darker than it was: ${inkOf(notice)} against $noticeInk", inkOf(notice) < noticeInk - 0.25f)
        assertEquals("the other axis is not dimmed", soundInk, inkOf(sound), 0.02f)
        // Activity sounds off: the sound row is dimmed in its turn, the notification row beside it is as it was.
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        resume()
        assertEquals(noticeInk, inkOf(notice), 0.02f)
        fake.settings.saveActivitySounds(false)
        compose.waitForIdle()
        assertTrue("the dimmed row is darker than it was: ${inkOf(sound)} against $soundInk", inkOf(sound) < soundInk - 0.25f)
        assertEquals("the other axis is not dimmed", noticeInk, inkOf(notice), 0.02f)
    }

    @Test fun `a search result for a kind's row opens the alert types page at that row, and the page's find opens its top`() {
        allow()
        shell()
        for (setting in listOf("alert-work-completed-sound", "alert-work-completed", "alert-terminal-notification")) {
            compose.runOnIdle { session.go(settingRoute(setting)) }
            compose.waitForIdle()
            assertEquals(SettingsLevel.AlertTypes, session.level)
            compose.onNodeWithTag(setting + if (setting.endsWith("-sound") || setting.endsWith("-notification")) "-row" else "-title").assertIsDisplayed()
            compose.mainClock.autoAdvance = false
            compose.mainClock.advanceTimeBy(3_500)
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            assertNull("the row took the ask", session.shown.tag)
        }
        // The page itself opens at its top, after the walk above left it at its last kind.
        val page = searchSettings("Alert types", fake.settings, emptyList(), TailnetState.Off).first().route
        assertEquals(SettingsRoute(SettingsCategory.Notifications, SettingsLevel.AlertTypes), page)
        compose.runOnIdle { session.go(page) }
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(500)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertNull("the page took its ask for the top", session.top)
        assertEquals(0f, pageScroll(), 0f)
    }

    // The Notifications page on one screen (#921).

    /** The height of the Notifications page as drawn, the whole of it, scrolled or not. */
    private fun contentHeight() = compose.onNodeWithTag("notifications-content", useUnmergedTree = true).getUnclippedBoundsInRoot().height

    @Test fun `the notifications page is at most 620dp high at the phone width, with the permission not given`() {
        // The line with its link is under the first switch, the volume is shown, and the battery is asked for.
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shell()
        assertTrue("the page is ${contentHeight()} high with the banner", contentHeight() <= 620.dp)
    }

    @Test fun `the notifications page is at most 620dp high at the phone width, with a line saying the phone is silent`() {
        allow()
        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
        shell()
        assertTrue("the page is ${contentHeight()} high with the silence line", contentHeight() <= 620.dp)
        row("notifications-sounds-note").assertTextEquals(ActivitySilence.Vibrate.words)
    }

    /**
     * What Android holds back, read by the page as it resumes: the permission not given, never asked for ([permissionGone])
     * or asked for with nothing explained since ([asked]); the app's notifications off; or these [channels] turned off.
     * A channel once turned off stays so: Android's shadow in a test never raises an importance again.
     */
    private fun androidHolds(
        permissionGone: Boolean = false, asked: Boolean = false, appOff: Boolean = false, channels: List<PaneAlertKind> = emptyList(),
    ) {
        if (permissionGone) shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS) else allow()
        askedRecord(asked)
        shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS, false)
        shadowOf(manager).setNotificationsEnabled(!appOff)
        for (kind in channels) hold(kind)
        shellResumes()
    }

    /** How many lines the Notifications page's line of what is held back is drawn on. */
    private fun linesOfTheBanner(): Int {
        val tagged = hasTestTag("notifications-permission-note")
        val text = SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
        val results = mutableListOf<TextLayoutResult>()
        compose.onNode(text and (tagged or hasAnyAncestor(tagged)), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single().lineCount
    }

    /** The height of the Notifications page in every state of Android, the phone and the volume, each with what names it. */
    private fun heightOfEveryState(): List<Pair<String, Dp>> {
        shell()
        val held = listOf<Pair<String, () -> Unit>>(
            "nothing held back" to { androidHolds() },
            "the permission not given" to { androidHolds(permissionGone = true) },
            "the permission asked for and not explained since" to { androidHolds(permissionGone = true, asked = true) },
            "the app's notifications off" to { androidHolds(appOff = true) },
            "one kind turned off" to { androidHolds(channels = listOf(PaneAlertKind.Done)) },
            "two kinds turned off" to { androidHolds(channels = listOf(PaneAlertKind.Done, PaneAlertKind.Error)) },
            "every kind turned off" to { androidHolds(channels = PaneAlertKind.entries) },
        )
        val phones = listOf(
            "ringing" to (AudioManager.RINGER_MODE_NORMAL to NotificationManager.INTERRUPTION_FILTER_ALL),
            "on vibrate" to (AudioManager.RINGER_MODE_VIBRATE to NotificationManager.INTERRUPTION_FILTER_ALL),
            "silent" to (AudioManager.RINGER_MODE_SILENT to NotificationManager.INTERRUPTION_FILTER_ALL),
            "in Do Not Disturb" to (AudioManager.RINGER_MODE_NORMAL to NotificationManager.INTERRUPTION_FILTER_PRIORITY),
        )
        val heights = mutableListOf<Pair<String, Dp>>()
        for ((heldBy, hold) in held) {
            hold()
            // The line beside its link or links stays on one line, whatever is held back.
            if (heldBy != "nothing held back") {
                val lines = linesOfTheBanner()
                println("LINE $size, $heldBy: $lines")
                assertEquals("the line is drawn on more than one line with $heldBy", 1, lines)
            }
            for ((phone, state) in phones) {
                ringerChangesTo(state.first)
                doNotDisturbChangesTo(state.second)
                for (volume in listOf(1f, 0f)) {
                    compose.runOnIdle { fake.settings.saveActivityVolume(volume) }
                    compose.waitForIdle()
                    heights += "$heldBy, the phone $phone, the volume at ${volumeValue(volume)}" to contentHeight()
                }
            }
        }
        return heights
    }

    private fun keepsTo620(at: UiSize) {
        size = at
        val heights = heightOfEveryState()
        println("HEIGHT $size at ${width}dp\n" + heights.joinToString("\n") { "${it.first}: ${it.second}" })
        val over = heights.filter { it.second > 620.dp }
        assertTrue("the page is over 620dp with: $over", over.isEmpty())
    }

    @Test fun `the notifications page keeps to 620dp at the phone width, whatever android holds back, the phone and the volume`() = keepsTo620(UiSize.Medium)

    @Test fun `the notifications page keeps to 620dp at the phone width and the small text size, whatever android holds back, the phone and the volume`() = keepsTo620(UiSize.Small)
}

package io.github.yhzion.velo.ui

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.updates.AppRelease
import io.github.yhzion.velo.updates.ChangeKind
import io.github.yhzion.velo.updates.ChangeSection
import io.github.yhzion.velo.updates.RateLimitedException
import io.github.yhzion.velo.updates.ReleaseChanges
import io.github.yhzion.velo.updates.ReleaseFeed
import io.github.yhzion.velo.updates.UpdateChannel
import io.github.yhzion.velo.updates.UpdateSettings
import io.github.yhzion.velo.updates.apkBytes
import io.github.yhzion.velo.updates.appIdentity
import io.github.yhzion.velo.updates.updateTarget
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers

/**
 * Updates (#923): its check, download and verified APK belong to the open settings, so folding the screen and leaving
 * the page keep them and GitHub is asked once for a channel; a download says how far it is and can be canceled; a
 * channel whose latest release is not newer than this build says which of the two it is, and a check that could not
 * say is read as neither; and what went wrong is written in the red.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class UpdatesStateTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /** This build: an Edge one, by its code, so that a Stable release can be older than it. */
    private val installedCode = 3_000_200L
    private val newer = release("v2.41.0", 3_000_300)
    private val same = release("v2.40.0", installedCode)
    private val older = release("v2.36.0", 2_036_000)
    private val edge = release("v2.40.0-edge.2", 3_000_202, UpdateChannel.Edge)

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var session: SettingsSession
    private lateinit var controller: UpdateController
    private lateinit var fake: FakeSettingsHost
    /** The red the page writes an error in. */
    private var red by mutableStateOf(Color.Unspecified)
    private var width by mutableStateOf(FoldedWidth)
    /** How often GitHub was asked, and what an answer does before it is given. */
    private val checks = AtomicInteger()
    private var answer: () -> Unit = {}
    private val made = mutableListOf<File>()

    @Before fun thisBuild() {
        shadowOf(context.packageManager).installPackage(appIdentity(context, "2.40.0-edge.1", installedCode))
    }

    @After fun cleanUp() { made.forEach { it.delete() } }

    private fun release(tag: String, code: Long, channel: UpdateChannel = UpdateChannel.Stable) = AppRelease(
        tag, code, channel, "https://example.invalid/velo.apk", "a".repeat(64), "https://github.com/yhzion/velo-android/releases",
    )

    /**
     * The download the tests give in place of GitHub's: it tells its [place], then ends at once or waits for [gate].
     * [survivesCancel] is a download on a thread, as the real one reads its bytes: it ends when it ends, whatever
     * was asked of it meanwhile.
     */
    private inner class Download(val survivesCancel: Boolean = false) {
        var place = 0L to -1L
        val gate = CompletableDeferred<Unit>()
        var started = 0
        var ended = 0
        var cancelled = 0
        val file = File.createTempFile("velo-update", ".apk").also { made += it }
        suspend fun fetch(release: AppRelease, progress: (Long, Long) -> Unit): File {
            started++
            progress(place.first, place.second)
            try {
                if (survivesCancel) withContext(NonCancellable) { gate.await() } else gate.await()
            } catch (e: CancellationException) { cancelled++; throw e }
            ended++
            return file
        }
    }

/**
 * The settings at [route], with [releases] what GitHub answers and [download] what it gives. With [plant], Updates'
 * controller is the test's, placed in the session before the page can make its own.
 */
private fun show(
    releases: List<AppRelease>, download: Download = Download(), io: CoroutineContext? = null,
    route: SettingsRoute = SettingsRoute(SettingsCategory.About, SettingsLevel.Updates), plant: Boolean = true,
) {
        compose.setContent {
            val context = LocalContext.current
            val f = remember { FakeSettingsHost(context).apply { this.releases = releases; onCheck = { checks.incrementAndGet(); answer() } } }
            fake = f
            val host = remember { object : SettingsHost by f { override val io: CoroutineContext = io ?: f.io } }
            session = rememberSettingsSession(route)
            if (plant) controller = session.slot(UpdateSlot) {
                UpdateController(context.applicationContext, host, installedCode, session.scope, fetch = download::fetch)
            }
            VeloTheme(UiSize.Medium) {
                red = VeloTheme.surface.dangerText
                SettingsShellFrame(host, f, width, session, start = route)
            }
        }
    }

    private fun button() = compose.onNodeWithTag("download-update-button")

    /**
     * Until [so] holds, with the page drawn meanwhile: a wait that only reads the controller runs none of the page's
     * work, as Robolectric's main thread does nothing until something asks whether it is idle.
     */
    private fun until(so: () -> Boolean) = compose.waitUntil(5_000) {
        compose.onAllNodesWithTag("settings-page-title").fetchSemanticsNodes()
        so()
    }

    /** Until the page's button says [text]. */
    private fun buttonSays(text: String) = until {
        compose.onAllNodes(hasTestTag("download-update-button") and hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun checked() = until { !controller.checking }

    /** The colour the text tagged [tag] is written in. */
    private fun ink(tag: String): Color {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single().layoutInput.style.color
    }

    private fun nothingSays(text: String) = compose.onAllNodesWithText(text, substring = true).assertCountEquals(0)

    @Test fun foldingUnfoldingAndLeavingUpdatesKeepADownloadedApkToInstallAndAskGitHubOnce() {
        val download = Download().apply { gate.complete(Unit) }
        show(listOf(newer), download)
        buttonSays("Download update")
        assertEquals(1, checks.get())
        button().performClick()
        buttonSays("Install update")
        assertEquals(1, download.ended)

        width = UnfoldedWidth
        compose.waitForIdle()
        button().assertTextEquals("Install update")
        width = FoldedWidth
        compose.waitForIdle()
        button().assertTextEquals("Install update")

        compose.onNodeWithTag("settings-back").performClick()
        compose.onNodeWithTag("about-updates-row").assertExists()
        button().assertDoesNotExist()
        compose.onNodeWithTag("about-updates-row").performClick()
        buttonSays("Install update")
        assertEquals("GitHub was asked", 1, checks.get())
        assertEquals("downloads begun", 1, download.started)
    }

    @Test fun aDownloadUnderWayGoesOnWhileAnotherPageIsShown() {
        val download = Download()
        show(listOf(newer), download)
        buttonSays("Download update")
        button().performClick()
        compose.onNodeWithTag("updates-download").assertExists()
        compose.onNodeWithTag("settings-back").performClick()
        compose.onNodeWithTag("updates-download").assertDoesNotExist()
        compose.runOnIdle { download.gate.complete(Unit) }
        compose.waitForIdle()
        compose.onNodeWithTag("about-updates-row").performClick()
        buttonSays("Install update")
        assertEquals(1, download.ended)
        assertEquals(0, download.cancelled)
        assertEquals(1, checks.get())
    }

    @Test fun theDownloadSaysHowFarItIsAndCancelStopsIt() {
        val download = Download().apply { place = 42_000L to 100_000L }
        show(listOf(newer), download)
        buttonSays("Download update")
        button().performClick()
        until { compose.onAllNodesWithTag("updates-download-progress").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("updates-download-progress").assertTextEquals("Downloading and verifying v2.41.0… 42%")
        // While it comes, the download's own line takes the button's place.
        button().assertDoesNotExist()
        compose.onNodeWithTag("updates-cancel-download").assertIsDisplayed()

        compose.onNodeWithTag("updates-cancel-download").performClick()
        compose.onNodeWithTag("updates-download").assertDoesNotExist()
        compose.onNodeWithTag("updates-download-message").assertTextEquals("Download canceled.")
        assertEquals("the download was stopped", 1, download.cancelled)
        buttonSays("Download update")

        // Nothing is held: the download can be begun again, and ends.
        compose.runOnIdle { download.gate.complete(Unit) }
        button().performClick()
        buttonSays("Install update")
        assertEquals(2, download.started)
    }

    @Test fun aLengthTheServerDidNotSayIsShownAsTheBytesSoFarAndNoShare() {
        val locale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            val download = Download().apply { place = 14_680_064L to -1L }
            show(listOf(newer), download)
            buttonSays("Download update")
            button().performClick()
            until { compose.onAllNodesWithTag("updates-download-progress").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("updates-download-progress").assertTextEquals("Downloading and verifying v2.41.0… 14.0 MB so far")
        } finally { Locale.setDefault(locale) }
        assertEquals("Downloading and verifying v2.41.0… 42%", downloadProgressText(42_000, 100_000, "v2.41.0", Locale.US))
        assertEquals("Downloading and verifying v2.41.0… 99%", downloadProgressText(99_999, 100_000, "v2.41.0", Locale.US))
        assertEquals("Verifying v2.41.0…", downloadProgressText(100_000, 100_000, "v2.41.0", Locale.US))
        assertEquals("Downloading and verifying v2.41.0… 0.0 MB so far", downloadProgressText(0, -1, "v2.41.0", Locale.US))
        assertEquals("Downloading and verifying v2.41.0… 1.5 MB so far", downloadProgressText(1_572_864, -1, "v2.41.0", Locale.US))
    }

    @Test fun aChannelWhoseLatestReleaseIsOlderThanThisBuildSaysSoAndOffersNothing() {
        show(listOf(older))
        checked()
        compose.onNodeWithTag("updates-downgrade-note").assertTextEquals(
            "Installed build is newer than the latest Stable release; Android does not downgrade in place")
        compose.onNodeWithTag("new-version-card").assertDoesNotExist()
        button().assertDoesNotExist()
        nothingSays("No newer release")
        assertEquals(ReleaseStanding.Older, controller.standing)

        // Another channel, with a release this build is behind: its card is there and the line is gone.
        compose.runOnIdle { fake.releases = listOf(edge); controller.select(UpdateChannel.Edge) }
        buttonSays("Download update")
        compose.onNodeWithTag("updates-downgrade-note").assertDoesNotExist()
        compose.onNodeWithTag("new-version-title").assertTextContains("2.40.0-edge.2", substring = true)
        assertEquals(2, checks.get())
    }

    @Test fun aChannelWhoseLatestReleaseIsThisBuildSaysThereIsNoNewerRelease() {
        show(listOf(same))
        checked()
        compose.onNodeWithTag("updates-last-checked").assertTextContains("No newer release", substring = true)
        compose.onNodeWithTag("updates-downgrade-note").assertDoesNotExist()
        compose.onNodeWithTag("new-version-card").assertDoesNotExist()
        assertEquals(ReleaseStanding.Same, controller.standing)
    }

    @Test fun aCheckThatCouldNotSayIsWrittenInTheRedAndReadAsNeitherAnswer() {
        answer = { throw IOException("offline") }
        show(emptyList())
        checked()
        compose.onNodeWithTag("updates-last-checked").assertTextEquals("Couldn’t check for updates. Try again later.")
        assertEquals(red, ink("updates-last-checked"))
        nothingSays("No newer release")
        compose.onNodeWithTag("updates-downgrade-note").assertDoesNotExist()
        assertNull(controller.standing)

        // GitHub's limit, in its own words and in the red too.
        answer = { throw RateLimitedException(System.currentTimeMillis() + 3_600_000L) }
        compose.onNodeWithTag("updates-check-now-button").performClick()
        checked()
        compose.onNodeWithTag("updates-last-checked").assertTextContains("GitHub’s hourly limit for update checks is reached.", substring = true)
        assertEquals(red, ink("updates-last-checked"))
    }

    @Test fun aDownloadThatFailsIsWrittenInTheRedWithWhatToDo() {
        show(listOf(newer), Download().apply { gate.completeExceptionally(IOException("cut off")) })
        buttonSays("Download update")
        button().performClick()
        until { compose.onAllNodesWithTag("updates-download-message").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("updates-download-message").assertTextEquals(DOWNLOAD_FAILED)
        assertEquals(red, ink("updates-download-message"))
        buttonSays("Download update")
    }

    @Test fun switchingTheChannelStopsTheLastChannelsDownload() {
        UpdateSettings.select(context, UpdateChannel.Edge)
        val download = Download()
        show(listOf(edge), download)
        buttonSays("Download update")
        button().performClick()
        compose.onNodeWithTag("updates-download").assertExists()

        compose.runOnIdle { fake.releases = listOf(newer); controller.select(UpdateChannel.Stable) }
        checked()
        assertEquals("the Edge download was stopped", 1, download.cancelled)
        compose.onNodeWithTag("updates-download").assertDoesNotExist()
        buttonSays("Download update")
        assertEquals(UpdateChannel.Stable, UpdateSettings.channel(context))
    }

    @Test fun aDownloadThatOutlivesItsChannelChangeShowsNothingOfItself() {
        UpdateSettings.select(context, UpdateChannel.Edge)
        val download = Download(survivesCancel = true)
        show(listOf(edge), download)
        buttonSays("Download update")
        button().performClick()
        compose.onNodeWithTag("updates-download").assertExists()

        compose.runOnIdle { fake.releases = listOf(newer); controller.select(UpdateChannel.Stable) }
        checked()
        compose.onNodeWithTag("updates-download").assertDoesNotExist()
        buttonSays("Download update")
        compose.onNodeWithTag("new-version-title").assertTextContains("2.41.0", substring = true)
        assertEquals(UpdateChannel.Stable, UpdateSettings.channel(context))

        // The Edge download ends now, after its channel was left: none of it is shown.
        compose.runOnIdle { download.gate.complete(Unit) }
        until { download.ended == 1 }
        compose.waitForIdle()
        button().assertTextEquals("Download update")
        assertEquals(2, checks.get())
    }

    @Test fun aCheckStillWaitingWhenTheChannelChangesIsDroppedWithoutEndingTheNewOnesWait() {
        val stableGiven = CountDownLatch(1)
        val stable = CountDownLatch(1)
        val edgeBegun = CountDownLatch(1)
        val edgeGiven = CountDownLatch(1)
        // Stable's answer leaves GitHub's thread for the page's once this opens.
        val stableBack = CountDownLatch(1)
        val answers = AtomicInteger()
        val io = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                thread {
                    block.run()
                    if (answers.incrementAndGet() == 1) stableBack.countDown()
                }
            }
        }
        // Each answer waits on its own thread for the test to let it go: Stable's first, Edge's last.
        answer = {
            if (checks.get() == 1) { stable.await(); stableGiven.countDown() } else { edgeBegun.countDown(); edgeGiven.await() }
        }
        show(listOf(older), io = io)
        compose.waitForIdle()
        compose.onNodeWithTag("updates-last-checked").assertTextEquals("Checking GitHub Releases…")

        compose.runOnIdle { fake.releases = listOf(edge); controller.select(UpdateChannel.Edge) }
        assertTrue("Edge was asked", edgeBegun.await(10, TimeUnit.SECONDS))
        compose.waitForIdle()
        assertEquals(2, checks.get())
        compose.onNodeWithTag("updates-last-checked").assertTextEquals("Checking GitHub Releases…")

        // Stable's answer arrives now, after its channel was left: it is not shown, and Edge's check is still on.
        stable.countDown()
        assertTrue("Stable's answer was given", stableGiven.await(10, TimeUnit.SECONDS))
        assertTrue("and is back on the page's thread", stableBack.await(10, TimeUnit.SECONDS))
        compose.waitForIdle()
        compose.onNodeWithTag("updates-last-checked").assertTextEquals("Checking GitHub Releases…")
        compose.onNodeWithTag("updates-downgrade-note").assertDoesNotExist()
        compose.onNodeWithTag("updates-check-now-button").assertIsNotEnabled()

        edgeGiven.countDown()
        buttonSays("Download update")
        compose.onNodeWithTag("new-version-title").assertTextContains("2.40.0-edge.2", substring = true)
    }

    @Test fun anApkDownloadedBeforeIsOfferedToInstallAgainOnlyWhileItIsStillGood() {
        val bytes = apkBytes()
        val before = AppRelease("v2.6.0", installedCode + 1, UpdateChannel.Stable, ReleaseFeed.apkUrl("v2.6.0")!!,
            MessageDigest.getInstance("SHA-256").digest(bytes).toHexString(), "")
        val file = updateTarget(context.cacheDir, before)
        file.parentFile!!.mkdirs()
        file.writeBytes(bytes)
        shadowOf(context.packageManager).setPackageArchiveInfo(file.path, appIdentity(context, "2.6.0", before.versionCode))
        made += file

        val download = Download()
        show(listOf(before), download)
        buttonSays("Install update")
        assertEquals("nothing was downloaded again", 0, download.started)

        // A byte more in the file: it is no longer the verified release, so the next check offers the download.
        compose.runOnIdle { file.appendBytes(byteArrayOf(0)) }
        compose.onNodeWithTag("updates-check-now-button").performClick()
        buttonSays("Download update")
        assertEquals(2, checks.get())
    }

    @Test fun showAllChangesKeepsATouchTargetAtTheSmallestSize() {
        val changes = listOf(ReleaseChanges(null, listOf(ChangeSection(ChangeKind.Added, (1..6).map { "A change number $it." }))))
        compose.setContent { VeloTheme(UiSize.Small) { WhatsNew(changes) } }
        compose.onNodeWithTag("whats-new-show-all").assertIsDisplayed()
        val height = compose.onNodeWithTag("whats-new-show-all").getUnclippedBoundsInRoot().let { it.bottom - it.top }
        assertTrue("the control is $height high", height >= 48.dp)
        compose.onNodeWithTag("whats-new-show-all").assertHeightIsAtLeast(48.dp)
    }

    @Test fun aboutSaysTheDotAsHomeDoesAndConfirmsACopyOnce() {
        UpdateSettings.record(context, UpdateSettings.channel(context), System.currentTimeMillis(), newer)
        show(emptyList(), route = SettingsRoute(SettingsCategory.About), plant = false)
        compose.waitForIdle()
        compose.onNodeWithTag("about-updates-row").assertContentDescriptionEquals("Update available")

        // Android 13 and later say what was copied themselves.
        compose.onNodeWithTag("about-copy-version").performClick()
        compose.runOnIdle {
            assertNull("a toast beside Android's own confirmation", ShadowToast.getTextOfLatestToast())
            assertTrue(context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString().startsWith("Velo "))
        }

        // Before Android 13 nothing else says it: the toast does.
        val sdk = Build.VERSION.SDK_INT
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 32)
        try {
            compose.onNodeWithTag("about-copy-debug").performClick()
            compose.runOnIdle { assertEquals("Debug info copied", ShadowToast.getTextOfLatestToast()) }
        } finally { ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk) }
    }

    @Test fun aRefusedNotificationPermissionIsWrittenInTheRedWithAWayToAndroidsSettings() {
        show(emptyList())
        checked()
        val activity = fake.context as Activity
        compose.onNodeWithTag("updates-notify-row").performClick()
        // Android is asked for the permission, and refuses it.
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), shadowOf(activity).lastRequestedPermission.requestedPermissions.toList())
        shadowOf(activity).receiveResult(shadowOf(activity).nextStartedActivity, Activity.RESULT_OK,
            Intent().putExtra("android.content.pm.extra.REQUEST_PERMISSIONS_RESULTS", intArrayOf(PackageManager.PERMISSION_DENIED))
                .putExtra("android.content.pm.extra.REQUEST_PERMISSIONS_NAMES", arrayOf(Manifest.permission.POST_NOTIFICATIONS)))
        compose.waitForIdle()
        compose.onNodeWithTag("updates-notify-problem").assertTextEquals("Notifications are blocked. You can still check manually.")
        assertEquals(red, ink("updates-notify-problem"))
        assertFalse(UpdateSettings.enabled(context))

        compose.onNodeWithTag("updates-open-notification-settings").performScrollTo().performClick()
        val opened = shadowOf(activity).nextStartedActivity
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, opened.action)
        assertEquals(context.packageName, opened.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }
}

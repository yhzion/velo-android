package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.updates.AppRelease
import io.github.yhzion.velo.updates.UpdateChannel
import io.github.yhzion.velo.updates.updateInstallation
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class UpdatesInstallTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val release = AppRelease("v2.41.0", 3_000_300, UpdateChannel.Stable, "https://example.invalid/velo.apk", "a".repeat(64), "")
    private lateinit var controller: UpdateController
    private var danger = Color.Unspecified
    private var body = Color.Unspecified

    @Before fun showRelease() {
        val activity = compose.activity
        compose.setContent {
            val host = remember { FakeSettingsHost(activity).apply { releases = listOf(release) } }
            val session = rememberSettingsSession()
            controller = session.slot(UpdateSlot) { UpdateController(activity, host, 3_000_200, session.scope) }
            VeloTheme(UiSize.Medium) {
                danger = VeloTheme.surface.dangerText
                body = VeloTheme.surface.text
                CompositionLocalProvider(LocalSettingsSession provides session) { AppUpdateSettings(host) }
            }
        }
        compose.onNodeWithTag("new-version-card").assertIsDisplayed()
    }

    private fun result(code: Int, digest: String = release.sha256, confirm: Intent? = null) {
        val data = Intent().setIdentifier(digest).putExtra(PackageInstaller.EXTRA_STATUS, code)
        if (confirm != null) data.putExtra(Intent.EXTRA_INTENT, confirm)
        val activity = compose.activity
        compose.runOnIdle { activity.updateInstallation().onResult(activity, data) }
    }

    private fun message(text: String, color: Color) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("updates-download-message").assertIsDisplayed().assertTextEquals(text)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(text, color, layouts.single().layoutInput.style.color)
    }

    @Test fun anInstallThatCannotStartIsAnError() {
        val activity = compose.activity
        val install = compose.runOnIdle { activity.updateInstallation() }
        compose.runOnIdle { install.start(activity, activity.cacheDir.resolve("missing.apk"), release) }
        compose.waitUntil(5_000) { compose.runOnIdle { install.status?.active == false } }
        message("Couldn't start the update. Check for updates and download it again.", danger)
    }

    @Test fun androidInstallFailuresStandOutEvenOverANormalDownloadNotice() {
        compose.runOnIdle { controller.say(UpdateNotice("Ready to install.")) }
        result(PackageInstaller.STATUS_FAILURE_BLOCKED)
        message("Android blocked the update. Check whether Velo is allowed to install apps.", danger)
        result(PackageInstaller.STATUS_FAILURE_STORAGE)
        message("Not enough storage to install the update.", danger)
        result(PackageInstaller.STATUS_FAILURE)
        message("Couldn't install the update. Check for updates and try again.", danger)
        result(PackageInstaller.STATUS_SUCCESS)
        result(PackageInstaller.STATUS_PENDING_USER_ACTION)
        message("Couldn't install the update. Check for updates and try again.", danger)
    }

    @Test fun confirmationCancellationAndSuccessDoNotInheritAnEarlierError() {
        compose.runOnIdle { controller.say(UpdateNotice(DOWNLOAD_FAILED, failed = true)) }
        result(PackageInstaller.STATUS_PENDING_USER_ACTION, confirm = Intent("test.system.confirm"))
        message("Waiting for Android to confirm the update…", body)
        result(PackageInstaller.STATUS_FAILURE_STORAGE, "b".repeat(64))
        message("Waiting for Android to confirm the update…", body)
        result(PackageInstaller.STATUS_FAILURE_ABORTED)
        message("Update canceled.", body)
        result(PackageInstaller.STATUS_SUCCESS)
        message("Update installed.", body)
    }

    @Test fun anotherApksResultChangesNeitherTheNoticeNorItsColor() {
        val other = "b".repeat(64)
        result(PackageInstaller.STATUS_FAILURE_STORAGE, other)
        compose.onNodeWithTag("updates-download-message").assertDoesNotExist()
        compose.runOnIdle { controller.say(UpdateNotice("Download canceled.")) }
        message("Download canceled.", body)
        result(PackageInstaller.STATUS_SUCCESS, other)
        compose.runOnIdle { controller.say(UpdateNotice(DOWNLOAD_FAILED, failed = true)) }
        message(DOWNLOAD_FAILED, danger)
    }
}

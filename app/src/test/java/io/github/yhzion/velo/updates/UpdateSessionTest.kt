package io.github.yhzion.velo.updates

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateSessionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val installer = context.packageManager.packageInstaller

    @Test fun onlyAndroid12AndLaterRequestNoSecondConfirmation() {
        val permissions = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        assertTrue(Manifest.permission.REQUEST_INSTALL_PACKAGES in permissions)
        assertTrue(Manifest.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION in permissions)
        // The shadow does not copy requireUserAction to SessionInfo. Inspect the params sent to createSession.
        val original = Build.VERSION.SDK_INT
        try {
            for ((sdk, expected) in listOf(30 to PackageInstaller.SessionParams.USER_ACTION_UNSPECIFIED,
                31 to PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED, 34 to PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)) {
                ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
                val params = selfUpdateParams(context.packageName, 47)
                assertEquals("SDK $sdk", expected, ReflectionHelpers.getField<Int>(params, "requireUserAction"))
            }
        } finally { ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", original) }
    }

    private fun identity(version: String, code: Long) = PackageInfo().apply {
        packageName = context.packageName
        versionName = version
        longVersionCode = code
        signingInfo = SigningInfo().also { shadowOf(it).setSignatures(arrayOf(Signature(byteArrayOf(1, 2, 3)))) }
    }

    @Test fun commitsTheVerifiedSelfUpdateButNotWithoutPermissionOrWithChangedBytes() {
        val pm = shadowOf(context.packageManager)
        pm.installPackage(identity("2.5.3", 2_005_003))
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                for (lib in listOf("libvelocore.so", "libtailscale.so")) {
                    zip.putNextEntry(ZipEntry("lib/arm64-v8a/$lib")); zip.write(1); zip.closeEntry()
                }
            }
        }.toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
        val release = AppRelease("v2.6.0", 3_000_100, UpdateChannel.Stable, ReleaseFeed.apkUrl("v2.6.0")!!, digest, "")
        val file = updateTarget(context.cacheDir, release)
        file.parentFile!!.mkdirs()
        file.writeBytes(bytes)
        pm.setPackageArchiveInfo(file.path, identity("2.6.0", release.versionCode))
        val callback = PendingIntent.getBroadcast(context, 0, Intent("test.install.result").setPackage(context.packageName), PendingIntent.FLAG_MUTABLE)
        fun install() = runBlocking { UpdateInstaller.install(context, file, release, callback.intentSender) }
        fun commits() = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).broadcastIntents.count { it.action == "test.install.result" }

        val abis = Build.SUPPORTED_ABIS
        try {
            ReflectionHelpers.setStaticField(Build::class.java, "SUPPORTED_ABIS", arrayOf("arm64-v8a"))
            pm.setCanRequestPackageInstalls(false)
            assertThrows(IllegalStateException::class.java) { install() }
            assertTrue(installer.mySessions.isEmpty())
            assertEquals(0, commits())
            pm.setCanRequestPackageInstalls(true)
            // The zip and its identity still pass; only the digest of the bytes staged for install differs.
            file.appendBytes(byteArrayOf(0))
            assertThrows(IllegalArgumentException::class.java) { install() }
            assertTrue(installer.mySessions.isEmpty())
            assertEquals(0, commits())
            file.writeBytes(bytes)
            install()
            assertEquals(1, commits())
            assertEquals(context.packageName, installer.mySessions.single().appPackageName)
        } finally { ReflectionHelpers.setStaticField(Build::class.java, "SUPPORTED_ABIS", abis) }
    }

    @Test fun onlyPendingUserActionOpensAndroidsScreenAndCancellationAllowsRetry() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val update = UpdateInstallation()
        val confirm = Intent("test.system.confirm").setPackage("com.android.packageinstaller")
        fun result(status: Int) = Intent().setIdentifier("a".repeat(64)).putExtra(PackageInstaller.EXTRA_STATUS, status)
            .putExtra(Intent.EXTRA_INTENT, confirm)
        update.onResult(activity, result(PackageInstaller.STATUS_PENDING_USER_ACTION))
        assertTrue(confirm.filterEquals(shadowOf(activity).nextStartedActivity))
        assertTrue(update.status!!.active)
        update.clearFinished()
        assertTrue(update.status!!.active)
        for (code in listOf(PackageInstaller.STATUS_FAILURE_ABORTED, PackageInstaller.STATUS_FAILURE_BLOCKED, PackageInstaller.STATUS_SUCCESS)) {
            update.onResult(activity, result(code))
            assertNull(shadowOf(activity).nextStartedActivity)
            assertFalse(update.status!!.active)
            update.clearFinished()
            assertNull(update.status)
        }
    }
}

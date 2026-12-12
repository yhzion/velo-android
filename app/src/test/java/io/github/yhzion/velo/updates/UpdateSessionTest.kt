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
import java.io.InputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.net.URL
import java.nio.file.Files
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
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

    /** What the update server answers a download: [bytes], saying [length] or leaving it unsaid. */
    private open class Answer(private val bytes: ByteArray, private val length: Long?) :
        HttpsURLConnection(URL("https://github.com/yhzion/velo-android/releases/download/v2.6.0/velo-v2.6.0-arm64-v8a.apk")) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getResponseCode() = 200
        override fun getHeaderField(name: String?): String? =
            if (name.equals("content-length", ignoreCase = true) && length != null) length.toString() else null
        override fun getInputStream(): InputStream = bytes.inputStream()
        override fun getCipherSuite(): String? = null
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate>? = null
    }

    /**
     * [bytes] as release v2.6.0, over this app's 2.5.3: the staged file and the published one both read as that release
     * to the package manager.
     */
    private fun releaseOf(bytes: ByteArray): AppRelease {
        val release = AppRelease("v2.6.0", 3_000_100, UpdateChannel.Stable, ReleaseFeed.apkUrl("v2.6.0")!!,
            MessageDigest.getInstance("SHA-256").digest(bytes).toHexString(), "")
        val pm = shadowOf(context.packageManager)
        pm.installPackage(appIdentity(context, "2.5.3", 2_005_003))
        val target = updateTarget(context.cacheDir, release)
        target.parentFile!!.mkdirs()
        for (file in listOf(File(target.parentFile, "download.partial.apk"), target)) {
            pm.setPackageArchiveInfo(file.path, appIdentity(context, "2.6.0", release.versionCode))
        }
        return release
    }

    /** With this phone an ARM64 one, as a release APK needs. */
    private fun <T> onArm64(block: () -> T): T {
        val abis = Build.SUPPORTED_ABIS
        try {
            ReflectionHelpers.setStaticField(Build::class.java, "SUPPORTED_ABIS", arrayOf("arm64-v8a"))
            return block()
        } finally { ReflectionHelpers.setStaticField(Build::class.java, "SUPPORTED_ABIS", abis) }
    }

    @Test fun aDownloadTellsTheBytesItReadsAndTheLengthTheServerSaid() {
        val bytes = apkBytes()
        val release = releaseOf(bytes)
        val told = mutableListOf<Pair<Long, Long>>()
        val file = onArm64 {
            runBlocking { UpdateInstaller.download(context, release, { read, expected -> told += read to expected }, { Answer(bytes, bytes.size.toLong()) }) }
        }
        assertArrayEquals(bytes, file.readBytes())
        assertTrue("each chunk is told as it is read: $told", told.size > 1)
        assertEquals(told.toString(), told.map { it.first }.sorted(), told.map { it.first })
        assertTrue("every one under the length the server said: $told", told.all { it.second == bytes.size.toLong() })
        assertEquals("the last is the whole file", bytes.size.toLong() to bytes.size.toLong(), told.last())
        assertEquals("the staged part is gone and the verified file is there", listOf(file.name), file.parentFile!!.list()!!.toList())
    }

    @Test fun aServerThatDoesNotSayTheLengthTellsNoLengthAndTheBytesAreStillCounted() {
        val bytes = apkBytes()
        val release = releaseOf(bytes)
        val told = mutableListOf<Pair<Long, Long>>()
        val file = onArm64 { runBlocking { UpdateInstaller.download(context, release, { read, expected -> told += read to expected }, { Answer(bytes, null) }) } }
        assertArrayEquals(bytes, file.readBytes())
        assertTrue(told.toString(), told.all { it.second == -1L })
        assertEquals(bytes.size.toLong(), told.last().first)
    }

    @Test fun aDownloadCanceledUnderwayLeavesNeitherItsStagedPartNorTheFile() {
        val bytes = apkBytes()
        val release = releaseOf(bytes)
        // The server sends its first chunk, holds the next until the download is canceled, then gives all it is asked for.
        val secondBegun = CountDownLatch(1)
        val rest = CountDownLatch(1)
        val sent = AtomicInteger()
        val reads = AtomicInteger()
        val connection = object : Answer(bytes, bytes.size.toLong()) {
            override fun getInputStream(): InputStream = object : InputStream() {
                override fun read(): Int = throw UnsupportedOperationException()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (reads.incrementAndGet() == 2) {
                        secondBegun.countDown()
                        // Held, never for good: a download that asks no more leaves this to end, and the test says so.
                        if (!rest.await(10, TimeUnit.SECONDS)) throw IOException("the test never sent the rest")
                    }
                    val at = sent.get()
                    val n = minOf(len, bytes.size - at)
                    if (n == 0) return -1
                    System.arraycopy(bytes, at, b, off, n)
                    sent.addAndGet(n)
                    return n
                }
            }
        }
        onArm64 {
            runBlocking {
                val first = CompletableDeferred<Unit>()
                val job = launch(Dispatchers.Default) { UpdateInstaller.download(context, release, { _, _ -> first.complete(Unit) }, { connection }) }
                try {
                    withTimeout(10_000) { first.await() }
                    assertTrue("the download was in its second read", secondBegun.await(10, TimeUnit.SECONDS))
                    job.cancel()
                    rest.countDown()
                    withTimeout(10_000) { job.join() }
                    assertTrue(job.isCancelled)
                } finally {
                    rest.countDown()
                    job.cancel()
                }
            }
        }
        val left = updateTarget(context.cacheDir, release).parentFile!!.list()
        assertTrue("the canceled download left ${left?.toList()}", left == null || left.isEmpty())
        // It stopped in the read it was holding, once that was let go: no other began.
        assertTrue("the canceled download read ${sent.get()} of ${bytes.size} bytes", sent.get() <= 2 * 64 * 1024)
        assertEquals("reads begun", 2, reads.get())
    }

    @Test fun aCachedApkCountsAsVerifiedOnlyWhileItIsStillTheWholeSignedNewerRelease() {
        val bytes = apkBytes()
        val release = releaseOf(bytes)
        val pm = shadowOf(context.packageManager)
        val file = updateTarget(context.cacheDir, release)
        assertNull("nothing was downloaded", UpdateInstaller.verifiedUpdate(context, release))
        file.writeBytes(bytes)
        assertEquals("the file a download leaves", file, UpdateInstaller.verifiedUpdate(context, release))
        file.appendBytes(byteArrayOf(0))
        assertNull("a byte more than the release's checksum says", UpdateInstaller.verifiedUpdate(context, release))
        file.writeBytes(bytes)
        pm.setPackageArchiveInfo(file.path, appIdentity(context, "2.6.0", release.versionCode + 1))
        assertNull("another version than the release's", UpdateInstaller.verifiedUpdate(context, release))
        pm.setPackageArchiveInfo(file.path, appIdentity(context, "2.6.0", release.versionCode, signer = 9))
        assertNull("signed by another", UpdateInstaller.verifiedUpdate(context, release))
        pm.setPackageArchiveInfo(file.path, appIdentity(context, "2.6.0", release.versionCode))
        assertEquals(file, UpdateInstaller.verifiedUpdate(context, release))
        Files.delete(file.toPath())
        assertNull(UpdateInstaller.verifiedUpdate(context, release))
    }
}

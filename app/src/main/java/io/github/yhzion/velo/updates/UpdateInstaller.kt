package io.github.yhzion.velo.updates

import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val MAX_APK_BYTES = 256L * 1024 * 1024
private val sha256Hex = Regex("[0-9a-f]{64}")

/** Where [UpdateInstaller.verifiedUpdate] sends the bytes it reads of a cached APK to check its checksum. */
private val nowhere = object : OutputStream() {
    override fun write(b: Int) {}
    override fun write(b: ByteArray, off: Int, len: Int) {}
}

object UpdateInstaller {
    // Serializing writers also lets the next download safely remove a partial left by process death.
    private val writer = Mutex()

    /**
     * Downloads [release]'s APK into the cache and verifies it. [onProgress] is told, on the thread that reads the
     * APK, how many bytes were read and how many the server said it sends (-1 when it did not), so the Updates page
     * shows the download's own progress (#923).
     */
    suspend fun download(context: Context, release: AppRelease, onProgress: (read: Long, expected: Long) -> Unit = { _, _ -> }): File =
        download(context, release, onProgress) { it.toURL().openConnection() as HttpsURLConnection }

    /** [download], reading each address through [open]: GitHub's, or the connection a test gives. */
    internal suspend fun download(
        context: Context, release: AppRelease, onProgress: (read: Long, expected: Long) -> Unit, open: (URI) -> HttpsURLConnection,
    ): File = withContext(Dispatchers.IO) {
        writer.withLock {
            withTimeoutOrNull(5 * 60_000L) {
                requireArm64Device()
                val target = updateTarget(context.cacheDir, release)
                val dir = requireNotNull(target.parentFile)
                check(dir.mkdir() || dir.isDirectory) { "Cannot create the update cache." }
                stageUpdate(target) { partial ->
                    fetchApk(release, partial, { ensureActive() }, onProgress, open)
                    ensureActive()
                    verifyArchive(context, partial, release)
                    ensureActive()
                }
                target
            } ?: throw IOException("The update download timed out.")
        }
    }

    /**
     * The APK an earlier [download] left for [release] in the cache, when it is still there and still passes every
     * check a new one passes and [install] makes of a file: its own place and a whole APK's size, the bytes of the
     * release's checksum, the newer version of this app signed as it is, and its ARM64 libraries. Null when there is
     * no such file and when one fails a check, so a page that would offer to install it again asks this first (#923).
     */
    internal fun verifiedUpdate(context: Context, release: AppRelease): File? = try {
        val file = updateTarget(context.cacheDir, release)
        requireCachedUpdate(context, file, release)
        file.inputStream().use { verifyStream(it, nowhere, -1L, MAX_APK_BYTES, release.sha256) {} }
        verifyArchive(context, file, release)
        file
    } catch (_: Exception) { null }

    /** That [file] is where [release]'s APK is downloaded to and is a whole APK's size, which it returns. */
    private fun requireCachedUpdate(context: Context, file: File, release: AppRelease): Long {
        requireUpdatePath(context.cacheDir, file, release)
        val size = file.length()
        require(size in 1..MAX_APK_BYTES) { "Invalid update size." }
        return size
    }

    /** Called only for an explicit Install update. Android owns the session after commit. */
    internal suspend fun install(context: Context, file: File, release: AppRelease, result: IntentSender) = withContext(Dispatchers.IO) {
        requireArm64Device()
        val size = requireCachedUpdate(context, file, release)
        check(context.packageManager.canRequestPackageInstalls()) { "Velo is not allowed to install updates." }
        verifyArchive(context, file, release)

        val installer = context.packageManager.packageInstaller
        val id = installer.createSession(selfUpdateParams(context.packageName, size))
        var committed = false
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, size).use { output ->
                    file.inputStream().use { input ->
                        // Check the exact bytes handed to Android, not an earlier read of the file.
                        verifyStream(input, output, size, MAX_APK_BYTES, release.sha256) { ensureActive() }
                    }
                    session.fsync(output)
                }
                ensureActive()
                session.commit(result)
                committed = true
            }
        } finally {
            if (!committed) installer.abandonSession(id)
        }
    }
}

internal fun selfUpdateParams(packageName: String, size: Long) =
    PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
        setAppPackageName(packageName)
        setSize(size)
        // Android 11 keeps its normal confirmation. On 12+ Android still has the final say.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
    }

private fun requireArm64Device() {
    require("arm64-v8a" in Build.SUPPORTED_ABIS) { "This update requires an arm64 device." }
}

internal fun updateTarget(cache: File, release: AppRelease): File {
    require(release.apkUrl == ReleaseFeed.apkUrl(release.tag) && sha256Hex.matches(release.sha256)) {
        "Invalid update metadata."
    }
    val dir = File(cache.canonicalFile, "updates")
    require(dir == dir.canonicalFile) { "Invalid update cache directory." }
    // A later download cannot replace a different verified release.
    return File(dir, "${release.sha256}.apk")
}

internal fun requireUpdatePath(cache: File, file: File, release: AppRelease) {
    require(file == updateTarget(cache, release) && file == file.canonicalFile && file.isFile) {
        "The selected file is not the cached update."
    }
}

/** Must run under the single writer lock. PackageManager expects even the staging file to end in .apk. */
internal fun stageUpdate(target: File, writeAndVerify: (File) -> Unit) {
    val partial = File(requireNotNull(target.parentFile), "download.partial.apk")
    Files.deleteIfExists(partial.toPath())
    check(partial.createNewFile()) { "Cannot stage the update." }
    try {
        writeAndVerify(partial)
        Files.move(partial.toPath(), target.toPath(), ATOMIC_MOVE)
    } finally {
        Files.deleteIfExists(partial.toPath())
    }
}

internal fun assetRedirect(from: URI, location: String): URI {
    val next = from.resolve(location)
    require(next.scheme == "https" && next.rawUserInfo == null && (next.port == -1 || next.port == 443) &&
        next.rawFragment == null && (next.host == "release-assets.githubusercontent.com" ||
        next.host == "objects.githubusercontent.com")) { "Untrusted update redirect." }
    return next
}

/** [onProgress] gets the bytes read of the APK and the bytes the server said it sends, as [verifyStream] reads them. */
private fun fetchApk(
    release: AppRelease, partial: File, checkActive: () -> Unit, onProgress: (read: Long, expected: Long) -> Unit,
    open: (URI) -> HttpsURLConnection,
) {
    // updateTarget already checked the initial URL against the exact release and repository.
    var uri = URI(release.apkUrl)
    for (hop in 0..5) {
        checkActive()
        val connection = open(uri)
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("Accept-Encoding", "identity")
            when (connection.responseCode) {
                301, 302, 303, 307, 308 -> uri = assetRedirect(uri, requireNotNull(connection.getHeaderField("Location")) {
                    "The update redirect has no destination."
                })
                200 -> {
                    val length = connection.contentLengthLong
                    connection.inputStream.use { input -> partial.outputStream().use { output ->
                        verifyStream(input, output, length, MAX_APK_BYTES, release.sha256, onProgress, checkActive)
                    } }
                    return
                }
                else -> throw IOException("The update server did not return the APK.")
            }
        } finally {
            connection.disconnect()
        }
    }
    throw IOException("Too many update redirects.")
}

internal fun verifyStream(input: InputStream, output: OutputStream, length: Long, limit: Long,
                         sha256: String, onProgress: (read: Long, expected: Long) -> Unit = { _, _ -> }, checkActive: () -> Unit) {
    require(length == -1L || length in 1..limit) { "Invalid update size." }
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        checkActive()
        val read = input.read(buffer)
        if (read == -1) break
        total += read
        require(total <= limit && (length < 0 || total <= length)) { "Update exceeds its size limit." }
        digest.update(buffer, 0, read)
        output.write(buffer, 0, read)
        onProgress(total, length)
    }
    checkActive()
    require(total > 0 && (length < 0 || total == length)) { "Incomplete update." }
    require(digest.digest().toHexString() == sha256) { "Update checksum does not match." }
}

internal data class UpdateIdentity(val name: String, val version: String?, val code: Long, val signers: Set<String>)

private fun PackageInfo.updateIdentity() = UpdateIdentity(packageName, versionName, longVersionCode,
    signingInfo?.apkContentsSigners?.mapTo(mutableSetOf()) { it.toCharsString() }.orEmpty())

@Suppress("DEPRECATION") // Int flags overloads support API 30–32 as well as newer Android versions.
private fun verifyArchive(context: Context, file: File, release: AppRelease) {
    val pm = context.packageManager
    val flags = PackageManager.GET_SIGNING_CERTIFICATES
    val archive = requireNotNull(pm.getPackageArchiveInfo(file.path, flags)) { "Invalid update APK." }
    val installed = pm.getPackageInfo(context.packageName, flags)
    requireUpdateIdentity(installed.updateIdentity(), archive.updateIdentity(), release)
    requireArm64Payload(file)
}

internal fun requireUpdateIdentity(installed: UpdateIdentity, apk: UpdateIdentity, release: AppRelease) {
    require(apk.name == installed.name) { "Update package does not match this app." }
    require(installed.signers.isNotEmpty() && apk.signers == installed.signers) { "Update signing certificates do not match." }
    require(apk.version == release.tag.removePrefix("v") && apk.code == release.versionCode && apk.code > installed.code) {
        "The APK is not the requested newer version."
    }
}

internal fun requireArm64Payload(file: File) {
    ZipFile(file).use { zip ->
        for (name in listOf("libvelocore.so", "libtailscale.so")) {
            val entry = zip.getEntry("lib/arm64-v8a/$name")
            require(entry != null && !entry.isDirectory && entry.size > 0) { "The update lacks required arm64 libraries." }
        }
    }
}

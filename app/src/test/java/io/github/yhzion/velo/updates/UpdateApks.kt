package io.github.yhzion.velo.updates

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import java.io.ByteArrayOutputStream
import java.security.cert.Certificate
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.robolectric.Shadows.shadowOf

/**
 * An APK as the installer's checks take one, for the tests of a download: both libraries it looks for, and longer
 * than the 64 KiB it reads at a time (random bytes, so the zip does not press them small).
 */
internal fun apkBytes(): ByteArray = ByteArrayOutputStream().also { out ->
    ZipOutputStream(out).use { zip ->
        for (lib in listOf("libvelocore.so", "libtailscale.so")) {
            zip.putNextEntry(ZipEntry("lib/arm64-v8a/$lib"))
            zip.write(ByteArray(90_000).also { Random(7).nextBytes(it) })
            zip.closeEntry()
        }
    }
}.toByteArray()

/** This app as installed, or an APK's archive as the installer reads it: [version] with [code], signed by one certificate. */
internal fun appIdentity(context: Context, version: String, code: Long, signer: Byte = 3): PackageInfo = PackageInfo().apply {
    packageName = context.packageName
    versionName = version
    longVersionCode = code
    signingInfo = SigningInfo().also { shadowOf(it).setSignatures(arrayOf(Signature(byteArrayOf(1, 2, signer)))) }
}

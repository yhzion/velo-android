package io.github.yhzion.velo.updates

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal data class InstallStatus(val digest: String, val message: String, val active: Boolean, val failed: Boolean = false)

internal fun ComponentActivity.updateInstallation() = ViewModelProvider(this)[UpdateInstallation::class.java]

/** The user's install request outlives the Updates page and a configuration change. */
internal class UpdateInstallation : ViewModel() {
    var status by mutableStateOf<InstallStatus?>(null)
        private set

    fun clearFinished() { if (status?.active == false) status = null }

    fun start(activity: Activity, file: File, release: AppRelease) {
        if (status?.active == true) return
        status = InstallStatus(release.sha256, "Installing ${release.tag}…", true)
        viewModelScope.launch {
            try {
                // Only PackageInstaller gets this token. Unlike a broadcast that starts an activity,
                // a result waits for our activity to return if the user has switched away.
                val intent = Intent(activity, activity.javaClass).setIdentifier(release.sha256)
                val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val result = checkNotNull(activity.createPendingResult(RESULT, intent, flags or PendingIntent.FLAG_CANCEL_CURRENT))
                UpdateInstaller.install(activity.applicationContext, file, release, result.intentSender)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                status = InstallStatus(release.sha256, "Couldn't start the update. Check for updates and download it again.", active = false, failed = true)
            }
        }
    }

    /** Only called for our private activity result, never for an incoming launch intent. */
    fun onResult(activity: Activity, data: Intent?) {
        val digest = data?.identifier ?: return
        if (status?.let { it.active && it.digest != digest } == true) return
        val code = data.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = IntentCompat.getParcelableExtra(data, Intent.EXTRA_INTENT, Intent::class.java)
            if (confirm != null) {
                try {
                    activity.startActivity(confirm)
                    status = InstallStatus(digest, "Waiting for Android to confirm the update…", true)
                    return
                } catch (_: android.content.ActivityNotFoundException) { /* Handled below. */ }
                catch (_: SecurityException) { /* The device policy may have changed. */ }
            }
            val id = data.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
            if (id >= 0) {
                try { activity.packageManager.packageInstaller.abandonSession(id) }
                catch (_: SecurityException) { /* Already finalized. */ }
            }
        }
        val message = when (code) {
            PackageInstaller.STATUS_SUCCESS -> "Update installed."
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Update canceled."
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "Android blocked the update. Check whether Velo is allowed to install apps."
            PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough storage to install the update."
            else -> "Couldn't install the update. Check for updates and try again."
        }
        val failed = code != PackageInstaller.STATUS_SUCCESS && code != PackageInstaller.STATUS_FAILURE_ABORTED
        status = InstallStatus(digest, message, active = false, failed = failed)
    }

    companion object {
        // AndroidX activity-result launchers use request codes above 0xffff.
        const val RESULT = 0x564c
    }
}

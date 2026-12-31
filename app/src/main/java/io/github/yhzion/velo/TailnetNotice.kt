package io.github.yhzion.velo

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri

/** What keeps the app's own Tailscale node off the tailnet until the person acts, and what its notification says. */
internal enum class TailnetTrouble(val title: String, val text: String) {
    LogIn("Velo is logged out of Tailscale", "Tap to log in again."),
    Stopped("Velo's Tailscale node stopped", "Tap to see it in Settings."),
    Approval("Velo's Tailscale node needs approval", "The tailnet must approve this device. Tap for details."),
}

/**
 * The trouble [state] is for a node that should be running; null for one that runs, still starts, or failed in another
 * way, such as a status that could not be read, which the next read may mend. Off is trouble only because the caller
 * asks while the node's switch is on: the node closed by itself.
 */
private fun troubleOf(state: TailnetState): TailnetTrouble? = when (state) {
    TailnetState.LoggedOut, is TailnetState.NeedsLogin -> TailnetTrouble.LogIn
    TailnetState.Off, TailnetState.NeedsLogs -> TailnetTrouble.Stopped
    is TailnetState.LockedOut -> TailnetTrouble.Approval
    is TailnetState.Error -> when (state.message) {
        "the node is stopped" -> TailnetTrouble.Stopped
        "waiting for the tailnet admin to approve this device" -> TailnetTrouble.Approval
        else -> null
    }
    TailnetState.Starting, is TailnetState.Running -> null
}

/**
 * The one notification of the app's own Tailscale node: a node that ran needs a login, stopped, or needs approval while
 * Velo is off screen. It opens Settings at the Tailscale page, where the person logs in again, and goes once the node
 * runs again or the person turns it off or logs out. Main thread only.
 */
internal class TailnetNotice(private val context: Context, private val prefs: SharedPreferences) {
    private val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))

    /**
     * The trouble the person was last told of, by this notification or by the screen: it is not told again until the
     * node has run. Kept on the phone, so a new process does not repeat it either.
     */
    private var told: String? = prefs.getString(TOLD, null)
        set(value) {
            field = value
            prefs.edit().putString(TOLD, value).apply()
        }

    /** The node's state is [now]: tell of it, then keep in [Settings.tailnetRan] whether the node runs. */
    fun onState(now: TailnetState, settings: Settings, onScreen: Boolean) {
        tell(now, settings, onScreen)
        if (now is TailnetState.Running) settings.saveTailnetRan(true)
        if (now is TailnetState.NeedsLogin || now == TailnetState.LoggedOut) settings.saveTailnetRan(false)
    }

    /** [Settings.tailnetRan] still says whether the node ran until [now]. */
    private fun tell(now: TailnetState, settings: Settings, onScreen: Boolean) {
        // The kept login goes only when the person logs out; one that expired or was removed stays.
        if (now is TailnetState.Running || !settings.tailnet || !settings.tailnetControlLocked) return clear()
        if (!settings.tailnetRan) return
        val trouble = troubleOf(now) ?: return
        if (trouble.name == told) return
        // On screen Velo shows the state itself, and a notification of an earlier one is out of date.
        if (onScreen) manager.cancel(ID) else if (!post(trouble)) return
        told = trouble.name
    }

    /**
     * The node runs on after the controller is gone, with nothing of Velo on screen: go on telling of it, until the next
     * controller calls [stopWatching].
     */
    fun watchWithoutController(settings: Settings) {
        stopWatching()
        val listener: (TailnetState, TailnetState) -> Unit = { _, now -> onState(now, settings, onScreen = false) }
        watching = listener
        Tailnet.addStateListener(listener)
    }

    /** The node runs, or the person wants it off: nothing is left to tell. */
    fun clear() {
        if (told == null) return
        told = null
        manager.cancel(ID)
    }

    /** False when Android does not let Velo post it. */
    private fun post(trouble: TailnetTrouble): Boolean {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Tailscale", NotificationManager.IMPORTANCE_DEFAULT)
            .apply { description = "When Velo's own Tailscale node needs a login or approval, or stops." })
        val access = notificationAccess(
            api = Build.VERSION.SDK_INT,
            granted = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            appEnabled = manager.areNotificationsEnabled(),
            channelEnabled = manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE,
        )
        if (access != NotificationAccess.Allowed) return false
        val open = PendingIntent.getActivity(context, 0,
            Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(PAGE.toUri()), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(ID, NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_status_blocked)
            .setContentTitle(trouble.title).setContentText(trouble.text).setContentIntent(open).setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS).build())
        return true
    }

    companion object {
        private const val CHANNEL = "tailnet"
        private const val ID = 0x544E
        private const val TOLD = "tailnetNoticeTold"
        /** Settings › Remote Hosts › Tailscale, as a link names it ([io.github.yhzion.velo.ui.rexSettingsRoute]). */
        private const val PAGE = "rex://settings/tailscale"

        /** The listener of the last [watchWithoutController]. */
        private var watching: ((TailnetState, TailnetState) -> Unit)? = null

        fun stopWatching() {
            watching?.let(Tailnet::removeStateListener)
            watching = null
        }
    }
}

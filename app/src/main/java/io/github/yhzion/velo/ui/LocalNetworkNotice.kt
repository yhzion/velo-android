package io.github.yhzion.velo.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.LocalNetworkAccess

/**
 * Said when a remote stands on the phone's local network and Android's leave for it is not given
 * (#716): the reason, in Velo's words, before the system asks its own question.
 */
internal const val LOCAL_NETWORK_MESSAGE =
    "This remote is on this phone's local network. Android asks before an app reaches it."

/** The way to the leave Android 17 wants before the app reaches the phone's local network, as [rememberLocalNetworkAsk] keeps it. */
internal class LocalNetworkAsk internal constructor(
    /** Shows the system's question. Its answer reaches the app, which dials the remotes that waited. */
    val allow: () -> Unit,
    /** Opens the app's page in the system settings, where the leave can be given. */
    val settings: () -> Unit,
    /** Whether the system's question was shown from this screen: the way to the settings is offered beside it then. */
    val asked: () -> Boolean,
)

/**
 * [LocalNetworkAsk] for the screen on screen. A return from the settings with the leave given is
 * read by the app itself when it is back on the phone ([AppController]), which dials what waited.
 */
@Composable
internal fun rememberLocalNetworkAsk(app: AppController): LocalNetworkAsk {
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        asked = true
        app.localNetworkAnswered()
    }
    return remember(request, app, context) {
        LocalNetworkAsk(
            allow = { request.launch(LocalNetworkAccess.PERMISSION) },
            settings = {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            },
            asked = { asked },
        )
    }
}

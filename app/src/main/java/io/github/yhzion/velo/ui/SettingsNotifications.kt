package io.github.yhzion.velo.ui

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.AudioManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.yhzion.velo.ActivitySound
import io.github.yhzion.velo.NotificationAccess
import io.github.yhzion.velo.PaneAlertKind
import io.github.yhzion.velo.PaneNotifications
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.Capsule
import io.github.yhzion.velo.ui.theme.GroupCard
import io.github.yhzion.velo.ui.theme.GroupDivider
import io.github.yhzion.velo.ui.theme.GroupHeader
import io.github.yhzion.velo.ui.theme.MenuButton
import io.github.yhzion.velo.ui.theme.SelectMenu
import io.github.yhzion.velo.ui.theme.SwitchRow
import io.github.yhzion.velo.ui.theme.NavigationRow
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloSlider
import io.github.yhzion.velo.ui.theme.VeloSwitch
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.groupBleed
import io.github.yhzion.velo.ui.theme.groupInset
import io.github.yhzion.velo.ui.theme.saidBy
import io.github.yhzion.velo.ui.theme.saidElsewhere
import io.github.yhzion.velo.ui.theme.textAt
import io.github.yhzion.velo.ui.theme.shownSetting
import io.github.yhzion.velo.ui.theme.MinTouch
import io.github.yhzion.velo.ui.theme.WarningNote
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** A kind of alert in test tags, as the boards name it: its label in lower case with dashes ("needs-response" drops "your"). */
internal fun alertTagId(kind: PaneAlertKind): String = when (kind) {
    PaneAlertKind.Blocked -> "needs-response"
    PaneAlertKind.Done -> "work-completed"
    PaneAlertKind.Error -> "work-failed"
    PaneAlertKind.Working -> "work-started"
    PaneAlertKind.Terminal -> "terminal"
}

/** The activity sound volume as the page says it: 0 % to 200 %, 100 % the sound as recorded. */
fun volumeValue(volume: Float): String = "${(volume * 100).roundToInt()}%"

/**
 * What keeps an activity sound from being heard, as the page says under Sound volume (#921). [row] is the setting a
 * line is about, so the search finds it there; each line is a reason [PaneNotifications.play] plays nothing for. Each
 * is one line at the phone's width, so the page keeps to its 620dp with what Android holds back above it.
 */
internal enum class ActivitySilence(val row: String, val words: String) {
    /** The volume is at its lowest stop. */
    Zero("notifications-volume", "At 0%, activity sounds make no sound."),
    Muted("notifications-sounds", "On silent, activity sounds make no sound."),
    Vibrate("notifications-sounds", "On vibrate, activity sounds make no sound."),
    /** Do Not Disturb lets no notification sound, however the ringer is set. */
    Dnd("notifications-sounds", "Do Not Disturb silences activity sounds."),
}

/** The lines of [ActivitySilence] about the setting whose row is [row], for the search. */
internal fun activitySilenceNotes(row: String): List<String> = ActivitySilence.entries.filter { it.row == row }.map { it.words }

/**
 * What silences the activity sounds at [volume], in the order [PaneNotifications.play] gives up in: the volume, the
 * phone's ringer, then Do Not Disturb. Null where a sound would be heard.
 */
internal fun activitySilence(volume: Float, ringerMode: Int, interruptionFilter: Int): ActivitySilence? = when {
    volume <= 0f -> ActivitySilence.Zero
    ringerMode == AudioManager.RINGER_MODE_VIBRATE -> ActivitySilence.Vibrate
    ringerMode != AudioManager.RINGER_MODE_NORMAL -> ActivitySilence.Muted
    interruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL -> ActivitySilence.Dnd
    else -> null
}

/** The phone's ringer and its Do Not Disturb, as [activitySilence] reads them; read again with nothing changed, it is the same. */
internal data class PhoneSound(val ringerMode: Int, val interruptionFilter: Int) {
    companion object {
        /** A phone that rings and lets notifications sound: what the page holds until it has read the phone. */
        val RINGING = PhoneSound(AudioManager.RINGER_MODE_NORMAL, NotificationManager.INTERRUPTION_FILTER_ALL)

        /** What the phone [context] is on now; a service that is missing is one that lets sound through. */
        fun of(context: Context) = PhoneSound(
            context.getSystemService(AudioManager::class.java)?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL,
            context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL,
        )
    }
}

/**
 * What the Alert types page says while Android holds Velo's notifications back (#921): the permission, while Android
 * still asks for it, once Velo knows it asks no more, and where Velo cannot tell ([PermissionAsk]); and the app's
 * notifications turned off in Android's settings.
 */
internal const val PermissionHeldNote = "Velo's notifications are not allowed yet."
/** The permission once Android explains an earlier refusal no more, the user having denied a second time or told Android not to ask: only its settings allow it. */
internal const val PermissionRefusedNote = "Velo's notifications are not allowed, and Android will not ask again."
/** The permission after a request that came back with no grant and no explanation: whether Android asks again is not for Velo to say. */
internal const val PermissionUnknownNote = "Velo's notifications are not allowed."
internal const val AppHeldNote = "Notifications are off for Velo in Android."

/**
 * What the Notifications page says of the same (#921), each in one line beside the way to allow it, so the page keeps
 * to its 620dp with the line of a silent phone below it too. The kinds Android turned off are counted here and named
 * on the Alert types page. The permission's lines are short enough to keep their one line beside both of its links.
 */
internal const val PermissionAskLine = "Alerts not allowed yet."
/** The permission once Android asks no more, and where Velo cannot tell whether it asks: the same to the user, with one link or two. */
internal const val PermissionHeldLine = "Alerts not allowed."
internal const val AppHeldLine = "Notifications off in Android."
internal fun channelsHeldLine(count: Int) = "Android turned off $count alert${if (count == 1) "" else "s"}."

/**
 * What Velo can say of whether Android would show its own question for the notification permission again (#921).
 * Android asks while the permission was never refused, and after a first refusal, which it then explains to an activity
 * ([Activity.shouldShowRequestPermissionRationale]). Once the user has denied a second time, or told Android not to ask
 * again, it refuses a request at once and explains nothing. A question dismissed, with neither button pressed, changes
 * nothing: Android asks again, and explains nothing there either. So a request that comes back with no grant and no
 * explanation, none having been explained before it, is one of those two, and Velo cannot tell which.
 */
internal enum class PermissionAsk { Asks, Refused, Unknown }

/**
 * What Android holds back from Velo's alerts (#921), by what allows it again: the notification permission, with what
 * Velo can say of whether Android asks for it itself ([ask]), the app's notifications turned off in Android's settings,
 * and each kind whose channel Android turned off by itself. The first two are the whole app's and are read before a
 * kind's own ([notificationAccess]).
 */
internal data class HeldBackAlerts(val permission: Boolean, val ask: PermissionAsk, val app: Boolean, val channels: List<PaneAlertKind>) {
    /** Whether anything is held back. */
    val any: Boolean get() = permission || app || channels.isNotEmpty()

    /** Whether Android's own question is offered: while Android may still ask, which is also where Velo cannot tell that it asks no more. */
    val offersAsk: Boolean get() = permission && ask != PermissionAsk.Refused

    /** Whether Android's settings are offered: once it asks no more, where Velo cannot tell whether it asks, and for what only its settings allow. */
    val offersSettings: Boolean get() = !permission || ask != PermissionAsk.Asks

    /** Whether no notification of [kind] gets through, as Android stands. */
    fun holds(kind: PaneAlertKind): Boolean = permission || app || kind in channels

    /** What is held back, in words, for the Alert types page. */
    val reason: String get() = listOfNotNull(
        when (ask) {
            PermissionAsk.Asks -> PermissionHeldNote
            PermissionAsk.Refused -> PermissionRefusedNote
            PermissionAsk.Unknown -> PermissionUnknownNote
        }.takeIf { permission },
        AppHeldNote.takeIf { app },
        "Android turned off these alerts: ${channels.joinToString { it.label }}.".takeIf { channels.isNotEmpty() },
    ).joinToString(" ")

    /** What the Notifications page says of it, in one line. */
    val line: String get() = when {
        permission -> if (ask == PermissionAsk.Asks) PermissionAskLine else PermissionHeldLine
        app -> AppHeldLine
        else -> channelsHeldLine(channels.size)
    }

    companion object {
        /** Nothing held back: what the page holds until it has asked Android. */
        val NONE = HeldBackAlerts(permission = false, ask = PermissionAsk.Asks, app = false, channels = emptyList())
    }
}

/** What is held back, from each kind's [access] and what Velo can say of whether Android asks for the permission itself ([ask]). */
internal fun heldBackAlerts(access: Map<PaneAlertKind, NotificationAccess>, ask: PermissionAsk): HeldBackAlerts {
    val permission = NotificationAccess.RequestPermission in access.values
    // Whether Android asks is a question of the permission alone: the app's notifications off or a kind's channel turned off is no question.
    return HeldBackAlerts(
        permission = permission,
        ask = if (permission) ask else PermissionAsk.Asks,
        app = NotificationAccess.AppSettings in access.values,
        channels = access.filterValues { it == NotificationAccess.ChannelSettings }.keys.toList(),
    )
}

/**
 * What Velo keeps of its requests for the notification permission, from one run of the app to the next (#921): that it
 * asked, and whether Android explained an earlier refusal as it last did. Android's own saying of the permission is
 * read with the record each time ([ask]), so what the page says follows Android, not the record alone.
 */
internal class PermissionQuestion(private val prefs: SharedPreferences) {
    /** Whether Android's question is known to be shown for a request made now; [rationale] is what the activity says of the permission. */
    fun asks(rationale: Boolean) = rationale || !prefs.getBoolean(PermissionAskedKey, false)

    /** What Velo can say of whether Android asks again ([PermissionAsk]). */
    fun ask(rationale: Boolean): PermissionAsk = when {
        asks(rationale) -> PermissionAsk.Asks
        refused(rationale) -> PermissionAsk.Refused
        else -> PermissionAsk.Unknown
    }

    /** Velo is asking Android now, while the activity says [rationale] of the permission: whether Android then explains an earlier refusal. */
    fun noteAsked(rationale: Boolean) = prefs.edit().putBoolean(PermissionAskedKey, true).putBoolean(PermissionExplainedKey, rationale).apply()

    /**
     * Whether Android asks no more, as its own saying shows: it explained an earlier refusal the last time Velo asked,
     * and explains none now that the permission is still not given. Only the user's second denial, or telling Android not
     * to ask again, takes its explanation away; a question dismissed leaves it on.
     */
    fun refused(rationale: Boolean) = prefs.getBoolean(PermissionExplainedKey, false) && !rationale

    /** Android has given the permission, so what was refused before is history: the next refusal is read anew. */
    fun noteGiven() = prefs.edit().remove(PermissionAskedKey).remove(PermissionExplainedKey).apply()
}

/** Where Velo keeps what it keeps of its requests for the notification permission, and the keys: that it asked, and whether Android then explained an earlier refusal. */
internal const val PermissionAsksPrefs = "notification_permission"
internal const val PermissionAskedKey = "asked"
internal const val PermissionExplainedKey = "explained"

/** The preferences [PermissionQuestion] keeps its record in. */
private fun Context.permissionAsks(): SharedPreferences = getSharedPreferences(PermissionAsksPrefs, Context.MODE_PRIVATE)

/** The activity [this] context is in, if it is in one: only an activity can say whether Android still asks for a permission. */
private tailrec fun Context.activity(): Activity? = this as? Activity ?: (this as? ContextWrapper)?.baseContext?.activity()

/**
 * The kinds whose notification Velo posts while it is in the foreground although Show background notifications is off,
 * as Android lets them through: the Terminal kind's only, whatever the switch above, as
 * [PaneNotifications.deliverTerminal] posts it.
 */
internal fun foregroundAlerts(settings: Settings, held: HeldBackAlerts): List<PaneAlertKind> =
    if (settings.activityNotices) emptyList()
    else listOfNotNull(PaneAlertKind.Terminal.takeIf { settings.posts(it) && !held.holds(it) })

/**
 * What the Alert types row says of the kinds (#921): how many would post a notification while Velo is in the background
 * and how many would make a sound, as their switches, the two of the page and Android stand; then how many still post
 * while Velo is in the foreground with Show background notifications off; "Off" where nothing would.
 */
internal fun alertSummary(settings: Settings, held: HeldBackAlerts): String = listOfNotNull(
    PaneAlertKind.entries.count { settings.posts(it) && settings.activityNotices && !held.holds(it) }.takeIf { it > 0 }?.let { "$it notify" },
    PaneAlertKind.entries.count { settings.plays(it) && settings.activitySounds }.takeIf { it > 0 }?.let { "$it sound" },
    foregroundAlerts(settings, held).takeIf { it.isNotEmpty() }?.let { "${it.size} in the foreground" },
).joinToString(" · ").ifEmpty { "Off" }

/** The line over the alert kinds while Show background notifications is off: nothing is posted while Velo is in the background. */
internal const val NoticesOffNote = "Show background notifications is off, so no alert is posted while Velo is in the background."
/** What that line adds while a kind still posts while Velo is in the foreground ([foregroundAlerts]). */
internal const val ForegroundNote = "Terminal notifications still post while Velo is in the foreground."
/** The line over the alert kinds while Play activity sounds is off. */
internal const val SoundsOffNote = "Play activity sounds is off, so no alert makes a sound."

/**
 * Why one axis of the alert switches cannot be changed now, and the row of the Notifications page that changes it
 * (D5): the notification axis while its switch is off or Android holds alerts back, the sound axis while its switch is off.
 */
internal class AlertBlock(val reason: String, val tag: String) {
    /** The axis's name in the page's test tags. */
    val axis: String get() = if (tag == "notifications-background") "notices" else "sounds"

    /** What a screen reader calls the page's Change link: the setting it goes to. */
    val change: String get() = "Change " + if (tag == "notifications-background") "Show background notifications" else "Play activity sounds"
}

/** The lines over the alert kinds, in the page's order, as the two switches and Android stand. */
internal fun alertBlocks(settings: Settings, held: HeldBackAlerts): List<AlertBlock> = listOfNotNull(
    AlertBlock(
        if (foregroundAlerts(settings, held).isEmpty()) NoticesOffNote else "$NoticesOffNote $ForegroundNote",
        "notifications-background",
    ).takeIf { !settings.activityNotices },
    AlertBlock(held.reason, "notifications-background").takeIf { settings.activityNotices && held.any },
    AlertBlock(SoundsOffNote, "notifications-sounds").takeIf { !settings.activitySounds },
)

/** What the sound menu of an alert says of why it takes no pick while its kind's sound is off. */
internal const val KindSoundOffState = "Off"
/** What every sound menu of the alerts says of why it takes no pick while Play activity sounds is off. */
internal const val ActivitySoundsOffState = "Activity sounds are off"

/** How much may pass between Compose's change-event checks, whose kept copy of a stop decides its move's own event (#220). */
private const val ComposeCheckMs = 100L

/** Where a page's saying is read: the page sets [speech]; the line beside the page's scroll (SettingsScreen) reads it. */
internal class PageSaying {
    var speech by mutableStateOf<ScrollFocusSpeech?>(null)
}

/** Where the page's saying is held, so the line can be composed outside what the page scrolls (#220 review). */
internal val LocalPageSaying = compositionLocalOf { PageSaying() }

/**
 * Says where a key moved focus to when the page had to scroll the control in first (#220). Compose UI 1.13.0 sends no
 * TYPE_VIEW_FOCUSED for a node wholly outside the page's view when it takes focus — its change-event walk compares
 * each node with the copy it kept at its last check, which runs at most every [ComposeCheckMs] ms, and keeps no copy
 * of a node that was off the screen then — so TalkBack is sent nothing for that move. The page does not guess when
 * Compose's check ran or what it kept: it watches the events Compose really sends, through a View.AccessibilityDelegate
 * on the Compose view's parent — every Compose event reaches the parent by ViewParent.requestSendAccessibilityEvent, so
 * a delegate there sees each one before any service does (#220 review). A move's stop is said once a check and a frame
 * have passed with no TYPE_VIEW_FOCUSED since the focus landed: what Compose said itself is not said again, and a move
 * Compose stays silent on is said here, once, when the scroll has shown the stop. When a Compose update starts sending
 * the event — the canary [io.github.yhzion.velo.OffscreenFocusEventTest] fails with it — the watch sees it and the page
 * goes quiet by itself, and this class is to be removed with the fix.
 */
internal class ScrollFocusSpeech(private val uptimeMillis: () -> Long) {
    /** The words of the announcement out now, or null between announcements. */
    class Announced(val id: Long, val words: String)

    /** One key move to say: the stop's key, the words a screen reader would call it, and when its focus landed. */
    class Move(val key: String, val name: String, val at: Long)

    /** The announcement out now, or null between announcements; the line is composed only while it is not null. */
    var announced by mutableStateOf<Announced?>(null)
        private set
    private var nextId = 1L

    /** The move whose window is open, or null: the next move replaces it, its stop losing focus cancels it. */
    var move by mutableStateOf<Move?>(null)
        private set

    /** When Compose last sent a TYPE_VIEW_FOCUSED of its own, on [uptimeMillis]'s clock; 0 before its first. */
    private var composeSaidAt = 0L

    /** The parent whose delegate watches, with the delegate it set and the one that was there before, for [unwatch]. */
    private var watched: Triple<ViewGroup, View.AccessibilityDelegate, View.AccessibilityDelegate?>? = null

    /** Whether the watch is on: without it the page hears no event of Compose's, so it says nothing, as on main. */
    private var watching = false

    /**
     * Watches [view]'s accessibility events at dispatch time, as the tests' LiveSpeech.attach does: the delegate rides
     * on [view]'s parent and chains to the one that was there, so every watcher sees every event. Where the parent is
     * no ViewGroup the watch stays off and the page keeps main's silence rather than speak over Compose.
     */
    fun watch(view: View) {
        val parent = view.parent as? ViewGroup ?: return
        val previous = parent.accessibilityDelegate
        val own = object : View.AccessibilityDelegate() {
            override fun onRequestSendAccessibilityEvent(host: ViewGroup, child: View, event: AccessibilityEvent): Boolean {
                if (child === view && event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) {
                    composeSaidAt = uptimeMillis()
                }
                return previous?.onRequestSendAccessibilityEvent(host, child, event)
                    ?: super.onRequestSendAccessibilityEvent(host, child, event)
            }
        }
        parent.accessibilityDelegate = own
        watched = Triple(parent, own, previous)
        watching = true
    }

    /** Takes the watch off, restoring the delegate the parent had before, and only if it is still the watch's own. */
    fun unwatch() {
        watched?.let { (parent, own, previous) ->
            if (parent.accessibilityDelegate === own) parent.accessibilityDelegate = previous
        }
        watched = null
        watching = false
    }

    /** The focus stop [key]'s modifier: when the stop takes focus, its move opens the window of a page's saying. */
    @Composable
    fun stop(key: String, name: String): Modifier = remember(key, name) {
        Modifier.onFocusChanged { state ->
            if (state.isFocused) {
                move = Move(key, name, uptimeMillis())
            } else if (move?.key == key) {
                move = null
            }
        }
    }

    /**
     * Says [move]'s stop once a check and a frame have passed with no TYPE_VIEW_FOCUSED since the focus landed: a move
     * Compose stayed silent on is the page's to say. A second move within the window replaces this one, and a move
     * Compose spoke cancels the saying. Unwatched, the page says nothing, as on main.
     */
    suspend fun sayWhenComposeStaysQuiet() {
        if (!watching) return
        val m = move ?: return
        delay(ComposeCheckMs)
        withFrameNanos { }
        if (move != m || composeSaidAt >= m.at) return
        announced = Announced(nextId++, m.name)
        move = null
    }

    /** Empties the announcement [said] out, and only while it is the one out now; the page's line calls this. */
    fun clear(said: Announced) {
        if (announced === said) announced = null
    }
}

/**
 * Notifications (canvas SetNotifications block): whether program activity shows notifications and
 * plays sounds, at what volume and whether the phone lets them be heard; the kinds of alert, each
 * with a notification and a sound, on a page of their own ([SettingsLevel.AlertTypes], #921); and
 * staying connected in the background and the battery it needs. Where Android holds notifications
 * back, the page says what and offers the way to allow it: Android's own question while Android
 * asks for the permission, its settings once it asks no more, and both where Velo cannot tell
 * ([PermissionAsk]). A key move the page has to scroll for is said by [ScrollFocusSpeech]'s
 * line ([PageSayingLine]), which SettingsScreen hosts beside the page's scroll (#220). [hear]
 * plays a sound picked to hear it, on a player of its own, so that [stopHearing] ends it and
 * never a sound an alert is making.
 */
@Composable
internal fun NotificationSettings(
    host: SettingsHost, uptimeMillis: () -> Long = SystemClock::uptimeMillis,
    hear: (kind: PaneAlertKind, sound: ActivitySound, volume: Float) -> Unit = host.notifications::preview,
    stopHearing: () -> Unit = host.notifications::stopPreview,
) {
    val context = LocalContext.current
    val system = host.notifications
    val speech = remember(uptimeMillis) { ScrollFocusSpeech(uptimeMillis) }
    // The line reads the saying from outside the page's scroll, where Compose sends a node's coming to itself (#220).
    val saying = LocalPageSaying.current
    DisposableEffect(speech, saying) {
        saying.speech = speech
        onDispose { saying.speech = null }
    }
    // The watch rides on the Compose view's parent while the page is composed: it sees every event Compose sends.
    val view = LocalView.current
    DisposableEffect(speech, view) {
        speech.watch(view)
        onDispose { speech.unwatch() }
    }
    // A move's stop is said once a check and a frame have passed with no focus event from Compose. The watching is
    // collected here rather than read in the body, so a key move does not recompose the page (#220 review).
    LaunchedEffect(speech) {
        snapshotFlow { speech.move }.collectLatest { speech.sayWhenComposeStaysQuiet() }
    }
    // What Android holds back, and whether the phone is silent, are read when the page opens and each time it resumes:
    // coming back from Android's settings shows what was allowed there (#921). While the page is resumed the phone is
    // listened to as well, as Key sounds' gate hears the ringer: a ringer changed with the volume keys, or Do Not
    // Disturb turned on in the quick settings, is on the line at once.
    var heldBack by remember { mutableStateOf(HeldBackAlerts.NONE) }
    var phone by remember { mutableStateOf(PhoneSound.RINGING) }
    val question = remember(context) { PermissionQuestion(context.permissionAsks()) }
    // Only an activity can say whether Android explains an earlier refusal of the permission; the settings are composed in one.
    val activity = remember(context) { context.activity() }
    fun explained() = activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true
    fun refresh() {
        system.createChannels()
        val access = PaneAlertKind.entries.associateWith(system::access)
        // Given since it was refused for good: a refusal to come is read anew.
        if (NotificationAccess.RequestPermission !in access.values) question.noteGiven()
        heldBack = heldBackAlerts(access, question.ask(explained()))
        phone = PhoneSound.of(context)
    }
    // Android's answer, its question or a refusal at once, is read as it comes back.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    LifecycleResumeEffect(Unit) {
        val heard = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = refresh()
        }
        // Registered before the phone is read, so that a change coming in between is not missed.
        ContextCompat.registerReceiver(context, heard, IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION).apply {
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        refresh()
        onPauseOrDispose { context.unregisterReceiver(heard) }
    }
    if (LocalSettingsSession.current?.level == SettingsLevel.AlertTypes) AlertTypesPage(host, heldBack, speech, hear, stopHearing)
    else NotificationsPage(host, heldBack, phone, { question.noteAsked(explained()); permission.launch(it) }, speech)
}

/**
 * The Notifications page (#921): program activity, and staying connected in the background. The kinds of alert are
 * [AlertTypesPage]'s, a row away.
 */
@Composable
private fun NotificationsPage(
    host: SettingsHost, held: HeldBackAlerts, phone: PhoneSound, askPermission: (String) -> Unit, speech: ScrollFocusSpeech,
) {
    val settings = host.settings
    val session = LocalSettingsSession.current
    Column(Modifier.fillMaxWidth().testTag("notifications-content").padding(bottom = VeloTheme.space.s24)) {
        GroupHeader("Program activity", Modifier.testTag("notifications-activity-header"), first = true)
        GroupCard(Modifier.testTag("notifications-activity-group")) {
            SwitchRow("Show background notifications", settings.activityNotices, settings::saveActivityNotices, tag = "notifications-background",
                modifier = speech.stop("notifications-background", "Show background notifications"))
            // What Android holds back is said with the way to allow it, while notifications are wanted.
            if (settings.activityNotices && held.any) HeldBackBanner(held, host.notifications, askPermission, speech)
            GroupDivider()
            SwitchRow("Play activity sounds", settings.activitySounds, settings::saveActivitySounds, tag = "notifications-sounds",
                modifier = speech.stop("notifications-sounds", "Play activity sounds"))
            if (settings.activitySounds) {
                GroupDivider()
                VolumeSetting(settings.activityVolume, settings::saveActivityVolume, speech.stop("notifications-volume", VolumeName),
                    activitySilence(settings.activityVolume, phone.ringerMode, phone.interruptionFilter))
            }
            GroupDivider()
            NavigationRow("Alert types", onClick = { session?.openLevel(SettingsLevel.AlertTypes) }, value = alertSummary(settings, held),
                modifier = speech.stop("notifications-alert-types-nav", "Alert types"), tag = "notifications-alert-types-nav", enabled = session != null)
        }
        GroupHeader("Background", Modifier.testTag("notifications-connection-header"))
        GroupCard(Modifier.testTag("notifications-connection-group")) {
            BackgroundSettings(host,
                speech.stop("notifications-stay-connected", "Stay connected in the background"),
                speech.stop("notifications-battery-row", "Allow background running"))
        }
    }
}

/**
 * What Android holds back from Velo's alerts, in one line with the way to allow it (#921): a line beside a link, so
 * the page keeps to its 620dp with the line of a silent phone below it too. The way is Android's own question while
 * Android may still ask; both that and Android's settings where Velo cannot tell whether it asks, as the question may
 * have been dismissed, which Allow shows again, or refused for good, which only the settings allow; and Android's
 * settings once it asks no more, for the app's notifications turned off there, and for the kinds whose channels it
 * turned off by itself, which are all on the app's page there.
 */
@Composable
private fun HeldBackBanner(held: HeldBackAlerts, system: PaneNotifications, askPermission: (String) -> Unit, speech: ScrollFocusSpeech) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().padding(bottom = VeloTheme.space.s4), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s12),
    ) {
        WarningNote(held.line, Modifier.weight(1f).testTag("notifications-permission-note").saidAsItComes())
        // The links take one place of the row's spacing between them: where there are two, the line keeps its one line beside them.
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (held.offersAsk) VeloButton("Allow", { askPermission(Manifest.permission.POST_NOTIFICATIONS) },
                Modifier.heightIn(min = MinTouch).then(speech.stop("notifications-allow", "Allow notifications")),
                kind = ButtonKind.Text, row = true, tag = "notifications-allow", contentDescription = "Allow notifications")
            if (held.offersSettings) VeloButton("Settings", { context.startActivity(system.appSettingsIntent()) },
                Modifier.heightIn(min = MinTouch).then(speech.stop("notifications-android-settings", "Open Android settings")),
                kind = ButtonKind.Text, row = true, tag = "notifications-android-settings", contentDescription = "Open Android settings")
        }
    }
}

/** Goes back to the Notifications page at the row [tag], as the Alert types page's Change links do. */
private fun SettingsSession.backTo(tag: String) = go(SettingsRoute(SettingsCategory.Notifications, setting = tag))

/**
 * The Alert types page (#921): each kind's notification and sound, and over them a line for each
 * axis that cannot be changed now, with a link back to the switch that changes it (D5). A sound
 * this page played to hear it ends when its kind's sound is turned off or the page is left, on the
 * player of its own that played it; a sound an alert is making at the time is not touched.
 */
@Composable
private fun AlertTypesPage(
    host: SettingsHost, held: HeldBackAlerts, speech: ScrollFocusSpeech,
    hear: (kind: PaneAlertKind, sound: ActivitySound, volume: Float) -> Unit, stopHearing: () -> Unit,
) {
    val settings = host.settings
    val session = LocalSettingsSession.current
    // The kind whose sound this page last asked to hear: only a sound played for it is the page's to stop.
    var hearing by remember { mutableStateOf<PaneAlertKind?>(null) }
    DisposableEffect(Unit) { onDispose { if (hearing != null) stopHearing() } }
    Column(Modifier.fillMaxWidth().testTag("alert-types-content").padding(bottom = VeloTheme.space.s24)) {
        for (block in alertBlocks(settings, held)) {
            AlertBlockNote(block, onChange = if (session == null) null else ({ session.backTo(block.tag) }), speech)
        }
        Column(Modifier.fillMaxWidth().testTag("alert-types"), verticalArrangement = Arrangement.spacedBy(VeloTheme.medium(10.dp))) {
            for (kind in PaneAlertKind.entries) AlertSettings(host, kind, held, speech,
                hear = { k, sound, volume -> hearing = k; hear(k, sound, volume) },
                stopHearing = { if (hearing == kind) { hearing = null; stopHearing() } })
        }
    }
}

/** A line that comes and goes with the phone or with Android (#921): one node, said once as it comes and as it changes. */
private fun Modifier.saidAsItComes(): Modifier = semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }

/**
 * The page's spoken line (#220): there only while an announcement is out, a new node per announcement
 * ([key], as the rail's moved note is), of the least size at the page's view's top-left corner, where it covers no
 * row and takes no touch. It is composed here, beside the page's scroll and not inside it: Compose sends a node's
 * coming as a change of its nearest semantics parent, and a parent inside the scroll is no live region, so a line
 * inside the scroll would come in unheard (probe, #220 review); a scroll of the page cannot re-place it here, so
 * no scroll says its old words again while they are still out.
 */
@Composable
internal fun PageSayingLine() {
    val speech = LocalPageSaying.current.speech ?: return
    val said = speech.announced ?: return
    LaunchedEffect(said) {
        delay(MOVED_NOTE_MS)
        speech.clear(said)
    }
    DisposableEffect(Unit) { onDispose { speech.clear(said) } }
    key(said.id) {
        Box(
            Modifier.size(1.dp).testTag("notifications-focus-speech")
                .semantics { liveRegion = LiveRegionMode.Polite; contentDescription = said.words },
        )
    }
}

/**
 * The activity sounds' volume: its value beside its name, and a slider as wide as the row's words under them.
 * The slider says the name and the value, so a screen reader stops on it alone and hears them once (#200).
 * The value is saved once, when a tap, a drag or a key step is over, not at each move of a finger (#921).
 * [silent], when the phone or the volume itself keeps the sounds from being heard, is said under the slider, in
 * one line, and said again as the phone changes while the page is open.
 */
@Composable
private fun VolumeSetting(volume: Float, onChange: (Float) -> Unit, speech: Modifier, silent: ActivitySilence?) {
    val space = VeloTheme.space
    // Where a finger has moved the slider, until the move is over; null while it is where it was saved.
    var movedTo by remember { mutableStateOf<Float?>(null) }
    val shown = movedTo ?: volume
    val value = volumeValue(shown)
    Row(
        Modifier.groupBleed().shownSetting("notifications-volume").testTag("notifications-volume-row").fillMaxWidth().groupInset().padding(end = space.s4, top = VeloTheme.medium(14.dp)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        val label = "Sound volume"
        Text(label, Modifier.testTag("notifications-volume-label").saidElsewhere(label), style = VeloTheme.type.body, color = VeloTheme.surface.text)
        Text(value, Modifier.testTag("notifications-volume-value").saidElsewhere(value), style = VeloTheme.type.value, color = VeloTheme.surface.secondary)
    }
    VeloSlider(
        shown, { movedTo = it },
        Modifier.fillMaxWidth().then(speech).padding(end = space.s4, bottom = space.s4).testTag("notifications-volume-slider").semantics {
            contentDescription = VolumeName
            stateDescription = value
        },
        valueRange = 0f..2f,
        // Nineteen stops between the ends: steps of 10 % from 0 % to 200 %, each one felt under a finger and the one a key moves by.
        steps = 19,
        onValueChangeFinished = {
            movedTo?.let(onChange)
            movedTo = null
        },
    )
    silent?.let {
        // Said once as it comes and as it changes: the phone was silenced or let ring while the page is open. The 4 under
        // it are what the line of what Android holds back has too: with both on the page, it keeps to its 620dp.
        WarningNote(it.words, Modifier.groupBleed().padding(start = space.s12, end = space.s12, bottom = space.s4).testTag("${it.row}-note").saidAsItComes())
    }
}

/** What the volume slider is called: the label's "Sound volume", of the activity sounds. */
private const val VolumeName = "Activity sound volume"

/**
 * One kind of alert: its name with its colour, whether it posts a notification in the background,
 * and whether it plays a sound, which one (a menu; a pick plays it). A switch that cannot act now
 * is dimmed and takes no tap, and keeps what was saved for it (D5, #921): its notification while
 * Show background notifications is off or Android holds this kind back, its sound while Play
 * activity sounds is off. The sound menu is on only while a pick would be heard, so no pick is
 * swallowed. [stopHearing] ends a sound picked to hear it when the kind's sound is turned off.
 */
@Composable
private fun AlertSettings(
    host: SettingsHost, kind: PaneAlertKind, held: HeldBackAlerts, speech: ScrollFocusSpeech,
    hear: (kind: PaneAlertKind, sound: ActivitySound, volume: Float) -> Unit, stopHearing: () -> Unit,
) {
    val settings = host.settings
    val c = VeloTheme.surface
    val id = alertTagId(kind)
    val words = textAt(15f)
    val ink = VeloTheme.colors.textOnRaised
    val noticeOpen = settings.activityNotices && !held.holds(kind)
    val soundOpen = settings.activitySounds
    GroupCard(Modifier.testTag("alert-$id")) {
        Row(
            // The heading's node takes the row's bounds: set before the row's inset.
            Modifier.groupBleed().shownSetting("alert-$id").testTag("alert-$id-title").fillMaxWidth().heightIn(min = VeloTheme.medium(48.dp))
                .semantics(mergeDescendants = true) { heading() }.groupInset(),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.medium(10.dp)),
        ) {
            Box(Modifier.size(VeloTheme.space.s8).clip(Capsule).background(alertColour(kind)).testTag("alert-$id-dot"))
            Text(kind.label, style = VeloTheme.type.body, fontWeight = FontWeight.Medium, color = c.text)
        }
        GroupDivider()
        val noticeLabel = if (kind == PaneAlertKind.Terminal) "Notification" else "Background notification"
        val noticeDescription = if (kind == PaneAlertKind.Terminal) kind.label else "$noticeLabel, ${kind.label}"
        AlertRow("$id-notification-row", settings.posts(kind), { settings.savePosts(kind, it) }, noticeDescription,
            speech.stop("alert-$id-notification", noticeDescription), enabled = noticeOpen) { description ->
            Text(noticeLabel, Modifier.weight(1f).saidBy(description), style = words, color = if (noticeOpen) ink else c.disabled)
            VeloSwitch(settings.posts(kind), Modifier.testTag("alert-$id-notification-switch"), enabled = noticeOpen)
        }
        GroupDivider()
        val soundDescription = "Activity sound, ${kind.label}"
        // A pick plays its sound, so the menu is on only while that sound would be heard: this kind's and all activity sounds on.
        val canPick = soundOpen && settings.plays(kind)
        // What the menu says of why it takes no pick: this kind's sound is off, or all activity sounds are.
        val whyNot = when {
            canPick -> null
            soundOpen -> KindSoundOffState
            else -> ActivitySoundsOffState
        }
        AlertRow("$id-sound-row", settings.plays(kind), { on ->
            settings.savePlays(kind, on)
            // A sound picked to hear this kind does not outlive the switch that turned the kind off.
            if (!on) stopHearing()
        }, soundDescription, speech.stop("alert-$id-sound", soundDescription), enabled = soundOpen) { description ->
            Text("Activity sound", Modifier.weight(1f).saidBy(description), style = words, color = if (soundOpen) ink else c.disabled)
            var choosing by remember { mutableStateOf(false) }
            val sound = settings.soundFor(kind)
            Box {
                MenuButton(sound.name, { choosing = true },
                    Modifier.heightIn(min = MinTouch).then(speech.stop("alert-$id-menu", "Sound: ${sound.name}")).semantics { if (whyNot != null) stateDescription = whyNot },
                    enabled = canPick, contentDescription = "Sound: ${sound.name}", tag = "alert-$id-sound-menu", small = true)
                SelectMenu(choosing, { choosing = false }, ActivitySound.entries, sound, { it.name }, onPick = {
                    settings.saveSound(kind, it)
                    hear(kind, it, settings.activityVolume)
                })
            }
            VeloSwitch(settings.plays(kind), Modifier.testTag("alert-$id-sound-switch"), enabled = soundOpen)
        }
    }
}

/**
 * The line over the alert kinds that says why one axis of their switches cannot be changed now
 * (#921, D5), and the page's Change link, which goes back to the Notifications page at the switch that
 * changes it; without a session there is no page to go back to, and the line says its reason alone.
 */
@Composable
private fun AlertBlockNote(block: AlertBlock, onChange: (() -> Unit)?, speech: ScrollFocusSpeech) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = VeloTheme.space.s4), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s12),
    ) {
        // Said once as it comes and as it changes: Android let the alerts through, or held them back, while the page is open.
        WarningNote(block.reason, Modifier.weight(1f).testTag("alert-types-${block.axis}-note").saidAsItComes())
        if (onChange != null) VeloButton("Change", onClick = onChange, kind = ButtonKind.Text, row = true,
            modifier = Modifier.heightIn(min = MinTouch).then(speech.stop("alert-types-${block.axis}-change", block.change)),
            tag = "alert-types-${block.axis}-change", contentDescription = block.change)
    }
}

/**
 * A row of an alert, 56 high, its words and controls 10 apart: a tap anywhere but on a menu in it
 * turns its switch; a screen reader says [description], which names the kind. [content] is given
 * the description, to hide the row's words under it ([saidBy]). A page opened at the row's setting
 * (`alert-<tag>` without `-row`, [shownSetting]) brings it into view and marks it. A row that is
 * not [enabled] takes no tap and writes its words in the disabled grey; what it holds is saved on.
 */
@Composable
private fun AlertRow(
    tag: String, checked: Boolean, onChange: (Boolean) -> Unit, description: String, speech: Modifier, enabled: Boolean,
    content: @Composable androidx.compose.foundation.layout.RowScope.(description: String) -> Unit,
) = Row(
    Modifier.groupBleed().shownSetting("alert-${tag.removeSuffix("-row")}").then(speech).testTag("alert-$tag").fillMaxWidth()
        .heightIn(min = VeloTheme.medium(56.dp).coerceAtLeast(MinTouch))
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).semantics { contentDescription = description }
        .groupInset().padding(vertical = VeloTheme.space.s4).padding(end = VeloTheme.space.s4),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.medium(10.dp)),
) { content(description) }

/** The colour that marks a kind of alert, as Rex for Mac's badges do. */
@Composable
private fun alertColour(kind: PaneAlertKind): Color {
    val c = VeloTheme.surface
    return when (kind) {
        PaneAlertKind.Blocked -> c.warning
        PaneAlertKind.Done -> c.ok
        PaneAlertKind.Error -> c.danger
        PaneAlertKind.Working, PaneAlertKind.Terminal -> c.accent
    }
}

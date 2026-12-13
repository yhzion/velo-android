package io.github.yhzion.velo.ui

import io.github.yhzion.velo.ui.theme.textAt
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.Stable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.yhzion.velo.ui.theme.*
import io.github.yhzion.velo.updates.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** What Check for updates automatically says under itself; the search shares the line. */
internal const val AUTO_CHECK_LINE = "When Velo opens, at most every 12 hours"

/** What Notify me about updates says under itself; the search shares the line. */
internal const val NOTIFY_LINE = "An Android notification, even when Velo is closed"
/** What the update checks remember ([UpdateStatus]), kept current while it is on screen. */
@Composable
internal fun rememberUpdateStatus(): UpdateStatus {
    val ctx = LocalContext.current
    var status by remember(ctx) { mutableStateOf(UpdateSettings.status(ctx)) }
    DisposableEffect(ctx) {
        status = UpdateSettings.status(ctx)
        val stop = UpdateSettings.observe(ctx) { status = UpdateSettings.status(ctx) }
        onDispose { stop() }
    }
    return status
}

/** The installed build's version code, for comparing with [rememberUpdateStatus]. */
@Composable
internal fun rememberInstalledCode(): Long {
    val ctx = LocalContext.current
    return remember(ctx) { installedVersionCode(ctx) }
}

/** Whether Settings shows the dot: a release newer than the installed build that the Updates page has not shown. */
@Composable
internal fun updateDot(): Boolean = rememberUpdateStatus().unseen(rememberInstalledCode())

/** The version an update offers ("2.39.1"), or null while the installed build is the newest: the sidebar's update button. */
@Composable
internal fun updateVersion(): String? = rememberUpdateStatus().available(rememberInstalledCode())

/** What the Updates page says when GitHub's limit is used up until [resetAt]. */
internal fun rateLimitText(resetAt: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()) =
    "GitHub's hourly limit for update checks is reached. Try again after ${shortTime(Instant.ofEpochMilli(resetAt).atZone(zone), locale)}."

// Newer locale data puts a narrow no-break space before AM and PM.
private fun shortTime(at: ZonedDateTime, locale: Locale) =
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(at).replace('\u202F', ' ')

/**
 * When the last successful check was, in [zone]: "Last checked: today, 9:41 PM", "yesterday, …",
 * or its date. Null when nothing was checked yet ([at] 0).
 */
internal fun lastCheckedText(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String? {
    if (at <= 0L) return null
    val then = Instant.ofEpochMilli(at).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val day = when (then.toLocalDate()) {
        today -> "today"
        today.minusDays(1) -> "yesterday"
        else -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(then)
    }
    val time = shortTime(then, locale)
    return "Last checked: $day, $time"
}

/**
 * What the page says of the APK of [tag] while it comes and is checked: the share of its bytes that were read when
 * the server said how many it sends, else the megabytes read so far and no share, since nothing here knows how long
 * the whole is. All the bytes of a known length are in before its checks are done, which are then what it says (#923).
 */
internal fun downloadProgressText(received: Long, expected: Long, tag: String, locale: Locale = Locale.getDefault()): String {
    val downloading = "Downloading and verifying $tag…"
    if (expected <= 0L) return "$downloading ${String.format(locale, "%.1f", received / MEGABYTE.toDouble())} MB so far"
    val percent = (received * 100 / expected).coerceIn(0L, 100L)
    return if (percent == 100L) "Verifying $tag…" else "$downloading $percent%"
}

/** What the page says of a download or of an install; a [failed] one is written in the red (#923). */
internal class UpdateNotice(val text: String, val failed: Boolean = false)

/** The Updates page's [UpdateController], kept in the open settings ([SettingsSession.slot]) until they close. */
internal val UpdateSlot = SettingsSlot<UpdateController>("updates")

/**
 * Where the installed build stands to the latest release of the channel a check finished asking: it is behind it, so
 * the page offers a release; even with it; ahead of it, which the page says, since Android installs no older build
 * over a newer one; or the channel has no release (#923).
 */
internal enum class ReleaseStanding { Newer, Same, Older, None }

/**
 * Settings → About → Updates (canvas SetUpdates block): a newer release first, in its card
 * ([ChannelRelease]), or why there is no card when this build is ahead of the channel; then this
 * phone's version; then how Velo checks: automatically, with a notification, on which channel; then
 * when it last checked, and Check for updates.
 */
@Composable
internal fun AppUpdateSettings(host: SettingsHost) {
    val ctx = LocalContext.current
    val session = LocalSettingsSession.current
    val installed = remember(ctx) { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }
    // The check, the download and the verified APK belong to the open settings, not to this page: folding the screen
    // or leaving Updates and coming back keep a finished download, and GitHub is not asked twice for a channel (H1).
    val pageScope = rememberCoroutineScope()
    val controller = session?.slot(UpdateSlot) { UpdateController(ctx.applicationContext, host, installed.longVersionCode, session.scope) }
        ?: remember(ctx, host) { UpdateController(ctx.applicationContext, host, installed.longVersionCode, pageScope) }
    var automatic by remember { mutableStateOf(UpdateSettings.automatic(ctx)) }
    var enabled by remember { mutableStateOf(UpdateSettings.enabled(ctx)) }
    var notice by remember { mutableStateOf<UpdateNotice?>(null) }
    // The update notification was refused: Android's settings are where that is changed.
    var blocked by remember { mutableStateOf(false) }
    fun allowed() = ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    fun toggle(on: Boolean) {
        try {
            val result = UpdateSettings.enable(ctx, on)
            enabled = result == UpdateSchedule.On
            blocked = false
            notice = if (result == UpdateSchedule.Refused) UpdateNotice(SCHEDULE_REFUSED, failed = true) else null
        } catch (_: Exception) { notice = UpdateNotice("Couldn't change the background check schedule.", failed = true) }
    }
    fun pick(next: UpdateChannel) {
        val result = try { controller.select(next) } catch (_: Exception) {
            notice = UpdateNotice("Couldn't change the background check schedule.", failed = true)
            return
        }
        if (result == UpdateSchedule.Unchanged) return
        enabled = result == UpdateSchedule.On
        // A successful retry replaces a schedule error. With notifications off, keep any permission notice.
        if (result == UpdateSchedule.Refused) notice = UpdateNotice(SCHEDULE_REFUSED, failed = true)
        else if (enabled) notice = null
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) toggle(true)
        else {
            notice = UpdateNotice("Notifications are blocked. You can still check manually.", failed = true)
            blocked = true
        }
    }
    // Back from Android's settings with the notification allowed, the refusal is over; whether to be told is still the switch's.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && blocked && allowed()) {
                blocked = false
                notice = UpdateNotice("Notifications are allowed. Turn \"Notify me about updates\" on to be told of a new release.")
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val c = VeloTheme.surface
    val space = VeloTheme.space
    ChannelRelease(controller, host, installed) {
        GroupHeader("This phone", Modifier.testTag("updates-this-phone-header"))
        GroupCard(Modifier.testTag("updates-this-phone-group")) {
            SettingRow("Installed", tag = "updates-installed", labelFills = false) {
                // A value alone keeps the 16 from the border a switch keeps, not a control's 12.
                Text("${installed.versionName} (${installed.longVersionCode})", Modifier.padding(end = VeloTheme.space.s4).testTag("updates-installed-value"),
                    style = VeloTheme.type.value, color = c.secondary)
            }
        }
        GroupHeader("Checking", Modifier.testTag("updates-checking-header"))
        GroupCard(Modifier.testTag("updates-checking-group")) {
            SwitchRow("Check for updates automatically", automatic, { on ->
                UpdateSettings.setAutomatic(ctx, on)
                automatic = UpdateSettings.automatic(ctx)
            }, subtitle = AUTO_CHECK_LINE, tag = "updates-auto-check")
            GroupDivider()
            SwitchRow("Notify me about updates", enabled, { on ->
                if (on && Build.VERSION.SDK_INT >= 33 && !allowed()) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                else toggle(on)
            }, subtitle = NOTIFY_LINE, tag = "updates-notify")
            var choosing by remember { mutableStateOf(false) }
            GroupDivider()
            SettingRow("Channel", tag = "updates-channel", labelFills = false, saidByControl = true) {
                Box {
                    // The channel as the controller holds it, which is seen to change: the button and the menu say the one picked.
                    val channel = controller.channel
                    MenuButton(channel.name, { choosing = true }, contentDescription = "Channel: ${channel.name}", tag = "updates-channel-menu")
                    SelectMenu(choosing, { choosing = false }, UpdateChannel.entries, channel, { it.name }, onPick = ::pick)
                }
            }
            notice?.let {
                Text(it.text, Modifier.padding(bottom = space.s12).testTag("updates-notify-problem"), style = VeloTheme.type.caption,
                    color = if (it.failed) c.dangerText else c.secondary)
            }
            // The refusal is Android's to take back, on its own screen for this app's notifications (#923).
            if (blocked) VeloButton("Open Android settings", {
                if (!openNotificationSettings(ctx)) notice = UpdateNotice("Couldn't open Android's settings. Allow notifications for Velo there.", failed = true)
            }, Modifier.heightIn(min = MinTouch), kind = ButtonKind.Text, icon = rememberVectorPainter(Icons.AutoMirrored.Filled.OpenInNew), iconAtEnd = true,
                tag = "updates-open-notification-settings")
        }
    }
}

/** Opens Android's settings for this app's notifications; false when nothing on the phone takes them. */
private fun openNotificationSettings(context: Context): Boolean = try {
    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    true
} catch (_: ActivityNotFoundException) { false }

/** What a check brings back: the channel's latest release, those newer than this build, and the checked APK of the first of them. */
private class ChannelReleases(val latest: AppRelease?, val newer: List<AppRelease>, val apk: File?)

private const val MEGABYTE = 1_048_576L

/** Why the page could not offer the release's APK to install, in words that say what to do about it. */
internal const val DOWNLOAD_FAILED = "Couldn't download or verify this APK. Check your connection and use a build signed by the same publisher."

/** What the page says when Android took no schedule for the background check, so the update notification stays off (#923). */
internal const val SCHEDULE_REFUSED = "Android didn't accept the background check schedule, so notifications stay off. Try again later."

/**
 * Updates' work while the settings stay open (#923): the check of the selected channel, the download of its release
 * and the APK that passed. A page keeps it in the [SettingsSession] ([UpdateSlot]), so folding the screen, leaving
 * Updates and coming back find a finished download where it was and never ask GitHub again for a channel they asked;
 * a download under way goes on while another page is shown. Its jobs run in the session's [scope] and stop when the
 * settings close. Written on the main thread.
 */
@Stable
internal class UpdateController(
    context: Context,
    private val host: SettingsHost,
    /** The installed build's version code. */
    private val installed: Long,
    private val scope: CoroutineScope,
    /** Brings a release's APK to this phone and checks it, telling [progress] the bytes read and the bytes to read. */
    private val fetch: suspend (release: AppRelease, progress: (read: Long, expected: Long) -> Unit) -> File =
        { release, progress -> UpdateInstaller.download(context, release, progress) },
    /** The APK an earlier [fetch] left for a release, when it is still one; null when there is none. */
    private val kept: (AppRelease) -> File? = { UpdateInstaller.verifiedUpdate(context, it) },
) {
    private val context: Context = context.applicationContext

    /** The channel asked of. It changes as the page's menu does, and the page is told ([select]). */
    var channel by mutableStateOf(UpdateSettings.channel(context))
        private set
    /** A check of the channel is under way. */
    var checking by mutableStateOf(false)
        private set
    /** A check of the channel finished and said what the channel has; false again once the channel changes. */
    var checked by mutableStateOf(false)
        private set
    /** The channel's releases newer than the installed build, newest first: the first is the update the page offers. */
    var releases by mutableStateOf(emptyList<AppRelease>())
        private set
    /** The channel's latest release as the check found it; null when the channel has none. Says nothing until [checked]. */
    var latest by mutableStateOf<AppRelease?>(null)
        private set
    /** Why the last check could not say: no network, GitHub's limit, no ARM64. Null after a check that worked. */
    var problem by mutableStateOf<String?>(null)
        private set
    var lastCheck by mutableStateOf(UpdateSettings.lastCheck(context))
        private set
    /** The offered release's APK, downloaded and checked: the page offers to install it. */
    var verified by mutableStateOf<File?>(null)
        private set
    var downloading by mutableStateOf(false)
        private set
    /** Of the APK under way, the bytes read and the bytes the server said it sends (-1 when it did not). */
    var received by mutableStateOf(0L)
        private set
    var expected by mutableStateOf(-1L)
        private set
    /** What the page says of the download or the install. */
    var notice by mutableStateOf<UpdateNotice?>(null)
        private set

    private var checkJob: Job? = null
    private var downloadJob: Job? = null

    /** A check or a download is under way: the page's buttons wait for it. */
    val busy: Boolean get() = checking || downloading

    /** Where the installed build stands to the channel's latest release; null until a check of the channel finished. */
    val standing: ReleaseStanding?
        get() {
            if (!checked) return null
            val found = latest ?: return ReleaseStanding.None
            return when {
                found.versionCode > installed -> ReleaseStanding.Newer
                found.versionCode == installed -> ReleaseStanding.Same
                else -> ReleaseStanding.Older
            }
        }

    init { check() }

    /**
     * The channel's latest release says where this build stands even when there is no update (#923).
     * Only newer releases are offered and recorded. A check dropped while it read, as the channel
     * changed or it was asked again, writes nothing when its answer comes, its failures included.
     */
    fun check() {
        checkJob?.cancel()
        val asked = channel
        releases = emptyList()
        latest = null
        verified = null
        notice = null
        problem = null
        checked = false
        checking = true
        // Lazy, and started once it is the page's job: begun at once, it could run to its end before it was, and
        // so not know itself as the check whose wait it has to take.
        val started = scope.launch(start = CoroutineStart.LAZY) {
            val mine = coroutineContext[Job]
            try {
                if (!host.installsReleases) { problem = "Release APKs require an ARM64 device."; return@launch }
                val startedAt = System.currentTimeMillis()
                val found = withContext(host.io) {
                    val result = host.channelReleases(asked, installed)
                    ChannelReleases(result.latest, result.newer, result.newer.firstOrNull()?.let(kept))
                }
                if (checkJob !== mine) return@launch
                UpdateSettings.record(context, asked, startedAt, found.newer.firstOrNull())
                latest = found.latest
                releases = found.newer
                // The download made for this release before, when it is still good.
                verified = found.apk
                lastCheck = UpdateSettings.lastCheck(context)
                checked = true
            } catch (e: CancellationException) { throw e }
            catch (limited: RateLimitedException) {
                // The feed stored the limit as the API told it ([UpdateSettings.apiSeen]).
                if (checkJob === mine) problem = rateLimitText(limited.resetAt)
            } catch (_: Exception) { if (checkJob === mine) problem = "Couldn't check for updates. Try again later." }
            finally { if (checkJob === mine) { checking = false; checkJob = null } }
        }
        checkJob = started
        started.start()
    }

    /** Picks another channel: what the last one found, downloaded or is still asking for is dropped, and the new one is checked. */
    fun select(next: UpdateChannel): UpdateSchedule {
        if (next == channel) return UpdateSchedule.Unchanged
        val result = UpdateSettings.select(context, next)
        channel = next
        checkJob?.let { checkJob = null; it.cancel() }
        downloadJob?.let { downloadJob = null; it.cancel() }
        checking = false
        downloading = false
        received = 0
        expected = -1
        verified = null
        notice = null
        lastCheck = UpdateSettings.lastCheck(context)
        check()
        return result
    }

    /** Downloads the release the page offers; [downloading] says it is under way, and [cancelDownload] stops it. */
    fun download() {
        val release = releases.firstOrNull() ?: return
        if (downloadJob != null) return
        verified = null
        notice = null
        received = 0
        expected = -1
        downloading = true
        val meter = Share()
        val started = scope.launch(start = CoroutineStart.LAZY) {
            val mine = coroutineContext[Job]
            try {
                val file = fetch(release) { read, expected -> meter.step(read, expected, mine) }
                // A download dropped as its channel changed, or canceled, can still end: its fetch may finish what it
                // was doing before it sees the cancellation. None of what it brings is kept.
                if (downloadJob !== mine) return@launch
                verified = file
                notice = UpdateNotice("Verified ${release.tag}. Ready to install.")
            } catch (e: CancellationException) { throw e }
            // A read dropped, by Cancel or by a channel change, can still fail once it ends: that failure is not the page's.
            catch (_: Exception) { if (downloadJob === mine) notice = UpdateNotice(DOWNLOAD_FAILED, failed = true) }
            finally { if (downloadJob === mine) { downloading = false; downloadJob = null } }
        }
        downloadJob = started
        started.start()
    }

    /** Stops the download under way: the part of the APK read so far is thrown away, and the page offers the download again. */
    fun cancelDownload() {
        val job = downloadJob ?: return
        downloadJob = null
        job.cancel()
        downloading = false
        received = 0
        expected = -1
        notice = UpdateNotice("Download canceled.")
    }

    /** The page found something to say of the download or the install. */
    fun say(notice: UpdateNotice) { this.notice = notice }

    /**
     * Tells the page where a download is, from the thread that reads the APK: a hundredth of it at a time when its
     * length is known, a megabyte at a time when it is not, so the page is not redrawn for every chunk read. The
     * place reaches the page only while the download it tells of is still the page's ([downloadJob]).
     */
    private inner class Share {
        private var at = -1

        fun step(read: Long, expected: Long, job: Job?) {
            val now = if (expected > 0) (read * 100 / expected).toInt() else (read / MEGABYTE).toInt()
            if (now == at) return
            at = now
            scope.launch { if (downloadJob === job) { received = read; this@UpdateController.expected = expected } }
        }
    }
}

/**
 * The selected channel's release, as [controller] holds it: when one is newer than [installed], a card with its
 * version, what changed since the installed build ([whatsNew]) and the download and install buttons; when this
 * build is ahead of the channel, a line that says why there is no card. Then the [settings]; then the check itself.
 * The controller's check ran as the settings first showed this page, and a release the page shows counts as seen.
 */
@Composable
private fun ChannelRelease(controller: UpdateController, host: SettingsHost, installed: PackageInfo, settings: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val activity = LocalActivity.current as ComponentActivity
    val installation = remember(activity) { activity.updateInstallation() }
    val installStatus = installation.status
    val installing = installStatus?.active == true
    val s = VeloTheme.sizes
    val space = VeloTheme.space
    val colors = VeloTheme.surface
    val candidate = controller.releases.firstOrNull()
    // A release is seen once its card is drawn, not once a check found it: a check that ends while another page is
    // shown is no seeing, and the dot on About and Home waits for the card (#923).
    if (candidate != null) {
        val channel = controller.channel
        LaunchedEffect(candidate.versionCode, channel) { UpdateSettings.seen(ctx, channel, candidate.versionCode) }
    }
    Column(Modifier.fillMaxWidth().testTag("updates-content").padding(top = space.s8, bottom = space.s24)) {
        // Android installs no build over a newer one, which "No newer release" did not say (H11).
        if (controller.standing == ReleaseStanding.Older) Text(
            "Installed build is newer than the latest ${controller.channel.name} release; Android does not downgrade in place",
            Modifier.fillMaxWidth().padding(start = space.s4, end = space.s4, top = space.s4, bottom = space.s4).testTag("updates-downgrade-note"),
            style = VeloTheme.type.value.paragraph(1.45.em), color = colors.text,
        )
        candidate?.let { candidate ->
            RaisedCard(Modifier.testTag("new-version-card"), padding = space.s18 + s.edge) {
                val label = remember(ctx) { ctx.applicationInfo.loadLabel(ctx.packageManager).toString() }
                Column(verticalArrangement = Arrangement.spacedBy(space.s4)) {
                    Eyebrow("NEW VERSION", Modifier.fillMaxWidth().testTag("new-version-eyebrow"))
                    Text("$label ${versionLabel(candidate.tag)}", Modifier.fillMaxWidth().testTag("new-version-title").lineBox(textAt(24f)).semantics { heading() },
                        style = textAt(24f, FontWeight.SemiBold), color = colors.text)
                    Text("You have ${installed.versionName} · ${candidate.channel.name}", Modifier.fillMaxWidth().testTag("new-version-meta").lineBox(textAt(14f)),
                        style = textAt(14f), color = colors.secondary)
                }
                Box(Modifier.fillMaxWidth().height(hairline()).background(colors.divider))
                WhatsNew(whatsNew(controller.releases))
                if (controller.downloading) DownloadUnderWay(controller, candidate)
                else {
                    val install = installStatus?.takeIf { it.digest == candidate.sha256 }
                    val said = install?.message ?: controller.notice?.text
                    val failed = install?.failed ?: (controller.notice?.failed == true)
                    if (said != null) Text(said, Modifier.testTag("updates-download-message"), style = VeloTheme.type.body,
                        color = if (failed) colors.dangerText else colors.text)
                    val file = controller.verified
                    if (file == null) VeloButton("Download update", {
                        installation.clearFinished()
                        controller.download()
                    }, Modifier.fillMaxWidth(), kind = ButtonKind.Primary, enabled = !controller.busy && !installing, icon = rememberVectorPainter(Icons.Default.Download),
                        tag = "download-update-button")
                    else VeloButton("Install update", {
                        if (ctx.packageManager.canRequestPackageInstalls()) {
                            installation.start(activity, file, candidate)
                        } else {
                            installation.clearFinished()
                            controller.say(UpdateNotice("Allow installs from this app, then return and tap Install update."))
                            try { ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))) }
                            catch (_: Exception) { controller.say(UpdateNotice("Allow Velo to install apps in Android settings.", failed = true)) }
                        }
                    }, Modifier.fillMaxWidth(), kind = ButtonKind.Primary, enabled = !controller.busy && !installing, tag = "download-update-button")
                }
                VeloButton("Full release notes on GitHub", {
                    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(candidate.notesUrl))) }
                    catch (_: ActivityNotFoundException) { controller.say(UpdateNotice("No browser available.", failed = true)) }
                }, Modifier.fillMaxWidth(), kind = ButtonKind.Text, icon = rememberVectorPainter(Icons.AutoMirrored.Filled.OpenInNew), iconAtEnd = true,
                    tag = "release-notes-link")
            }
        }
        settings()
        val status = when {
            controller.checking -> "Checking GitHub Releases…"
            controller.problem != null -> controller.problem!!
            // A check that finished: a newer release's card says so itself, and a build ahead of the channel said so above.
            else -> listOfNotNull(if (controller.releases.isEmpty() && controller.standing != ReleaseStanding.Older) "No newer release" else null,
                lastCheckedText(controller.lastCheck, System.currentTimeMillis())).joinToString(" · ")
        }
        Row(
            Modifier.fillMaxWidth().testTag("updates-check-status").padding(start = space.s4, end = space.s4, top = space.s8),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(status, Modifier.weight(1f, fill = false).padding(end = space.s12).testTag("updates-last-checked"), style = VeloTheme.type.caption,
                color = if (controller.problem != null) colors.dangerText else colors.secondary)
            VeloButton("Check for updates", { installation.clearFinished(); controller.check() }, kind = ButtonKind.Text,
                enabled = !controller.busy && !installing && host.installsReleases, tag = "updates-check-now-button")
        }
    }
}

/** The download under way: how far it is, as [downloadProgressText] says, and Cancel. */
@Composable
private fun DownloadUnderWay(controller: UpdateController, release: AppRelease) {
    Row(
        Modifier.fillMaxWidth().testTag("updates-download"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s12),
    ) {
        Text(downloadProgressText(controller.received, controller.expected, release.tag), Modifier.weight(1f).testTag("updates-download-progress"),
            style = VeloTheme.type.body, color = VeloTheme.surface.text)
        VeloButton("Cancel", controller::cancelDownload, Modifier.heightIn(min = MinTouch), kind = ButtonKind.Text, tag = "updates-cancel-download")
    }
}

/** The items "What's new" shows before anyone asks for the rest (#892). */
internal const val WHATS_NEW_COLLAPSED_ITEMS = 4

/**
 * The characters the collapsed items may hold in all (#892). Four short items fit; four 150-character
 * entries do not, and at the largest text size they would push Download update below the screen. The
 * first item is always drawn, so the preview is never empty.
 */
internal const val WHATS_NEW_PREVIEW_CHARS = 400

/**
 * The "Show all N changes" / "Show less" control: a left-aligned row with a triangle that turns
 * over when open, as the approved mockup draws it (#892). It keeps a touch target's height even
 * though its words are one line: 48 at the least, whatever the UI size (#923).
 */
@Composable
private fun ShowAllChanges(expanded: Boolean, total: Int, onToggle: () -> Unit) {
    val accent = VeloTheme.surface.accent
    val kind = if (expanded) "show-less" else "show-all"
    Row(
        Modifier.fillMaxWidth().heightIn(min = VeloTheme.sizes.controlHeight.coerceAtLeast(MinTouch)).clip(rounded(VeloTheme.radii.small))
            .clickable(role = Role.Button, onClickLabel = null, onClick = onToggle)
            .testTag("whats-new-$kind").padding(horizontal = VeloTheme.space.s4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.ArrowDropDown, null, Modifier.size(VeloTheme.medium(20.dp)).rotate(if (expanded) 180f else 0f), tint = accent)
        Text(
            if (expanded) "Show less" else "Show all $total changes",
            Modifier.padding(start = VeloTheme.space.s4),
            style = VeloTheme.type.body, color = accent,
        )
    }
}

/**
 * What "What's new" draws while collapsed: the first [WHATS_NEW_COLLAPSED_ITEMS] items, in feed
 * order, within [WHATS_NEW_PREVIEW_CHARS] characters in all. An item that does not fit ends the
 * preview, so a later release's items are never drawn after an earlier one was skipped; a release
 * or section with nothing to show keeps no heading (#892).
 */
internal fun previewReleases(changes: List<ReleaseChanges>): List<ReleaseChanges> {
    var left = WHATS_NEW_COLLAPSED_ITEMS
    var chars = WHATS_NEW_PREVIEW_CHARS
    var drawn = 0
    val out = ArrayList<ReleaseChanges>()
    for (release in changes) {
        val sections = ArrayList<ChangeSection>()
        var stop = false
        for (section in release.sections) {
            val items = ArrayList<String>()
            for (item in section.items) {
                if (left == 0 || (drawn > 0 && item.length > chars)) {
                    stop = true
                    break
                }
                chars -= item.length
                left--
                drawn++
                items += item
            }
            if (items.isNotEmpty()) sections += ChangeSection(section.kind, items)
            if (stop) break
        }
        if (sections.isNotEmpty()) out += ReleaseChanges(release.heading, sections)
        if (stop) break
    }
    return out
}

/**
 * "What's new": each release's sections and items, under its version when several are newer,
 * then, when the whole list is drawn, a note that every version since the installed one is here.
 * Nothing without notes.
 *
 * A release can list a dozen items, and the card's buttons come after this list: drawn whole,
 * a long changelog pushes Download update below the fold at phone sizes (#892). So only
 * [previewReleases] until someone asks for the rest. The control that asks is drawn where the
 * drawn items end; the progress message and the buttons follow it in both states, and the note
 * follows it when the list is whole. Leaving the page, checking again or switching channel draws
 * the list collapsed again.
 */
@Composable
internal fun WhatsNew(changes: List<ReleaseChanges>) {
    if (changes.isEmpty()) return
    val colors = VeloTheme.surface
    val type = VeloTheme.type
    val total = changes.sumOf { release -> release.sections.sumOf { it.items.size } }
    var expanded by remember { mutableStateOf(false) }
    Text("What's new", Modifier.fillMaxWidth().testTag("whats-new-title").semantics { heading() }, style = type.body, fontWeight = FontWeight.SemiBold, color = colors.text)
    val shown = if (expanded) changes else previewReleases(changes)
    var n = 0
    var drawn = 0
    for (release in shown) {
        release.heading?.let {
            Text(it, Modifier.semantics { heading() }, style = type.header, color = colors.text)
        }
        for (section in release.sections) {
            Column(Modifier.fillMaxWidth().testTag("whats-new-section-${section.kind.title.lowercase()}"), verticalArrangement = Arrangement.spacedBy(VeloTheme.space.s6)) {
                Eyebrow(section.kind.title.uppercase(), Modifier.fillMaxWidth().testTag("whats-new-section-${section.kind.title.lowercase()}-title"), color = colors.secondary)
                for (item in section.items) {
                    n++
                    drawn++
                    Row(Modifier.fillMaxWidth().testTag("whats-new-item-$n"), horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s10)) {
                        Box(Modifier.padding(top = VeloTheme.medium(9.dp)).size(VeloTheme.medium(5.dp)).clip(Capsule).background(colors.accent).clearAndSetSemantics { })
                        Text(item, style = type.value.paragraph(1.45.em), color = colors.text)
                    }
                }
            }
        }
    }
    // A preview can be shorter than the list even when the list has four items or fewer (#892).
    if (expanded || drawn < total) ShowAllChanges(expanded, total) { expanded = !expanded }
    // "Skipped a few versions?" is only true of a list that holds every version; collapsed, the
    // note would claim what the few drawn items do not show (#892).
    if (expanded || drawn >= total) {
        Text("Skipped a few versions? Each one since yours is listed here, newest first.", Modifier.fillMaxWidth().testTag("whats-new-skipped-note"),
            style = type.caption.paragraph(1.5.em), color = colors.secondary)
    }
}

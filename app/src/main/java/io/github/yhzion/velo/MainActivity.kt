package io.github.yhzion.velo

import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ApplicationInfo
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Build
import android.provider.Settings as SystemSettings
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.descendants
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import io.github.yhzion.velo.core.remoteWithUrl
import io.github.yhzion.velo.ui.AppearanceFadeOver
import io.github.yhzion.velo.ui.AppearanceFadeStage
import io.github.yhzion.velo.ui.ConnectRemoteDialog
import io.github.yhzion.velo.ui.FoldInfo
import io.github.yhzion.velo.ui.LocalMacroKeys
import io.github.yhzion.velo.ui.LocalAppearanceFade
import io.github.yhzion.velo.ui.MovePaneModifiers
import io.github.yhzion.velo.ui.PairingConnection
import io.github.yhzion.velo.ui.PairingLinkRefused
import io.github.yhzion.velo.ui.PairingScreen
import io.github.yhzion.velo.ui.PaneShortcutModifiers
import io.github.yhzion.velo.ui.PaneMenuShortcut
import io.github.yhzion.velo.ui.PaneSurfaceView
import io.github.yhzion.velo.ui.SettingsSheet
import io.github.yhzion.velo.ui.SshQuestionDialog
import io.github.yhzion.velo.ui.RexLink
import io.github.yhzion.velo.ui.RexLinks
import io.github.yhzion.velo.ui.asText
import io.github.yhzion.velo.ui.rexLink
import io.github.yhzion.velo.ui.settingsStart
import io.github.yhzion.velo.ui.OpeningView
import io.github.yhzion.velo.ui.Splash
import io.github.yhzion.velo.ui.SplashSeen
import io.github.yhzion.velo.ui.StartColors
import io.github.yhzion.velo.ui.StartOpening
import io.github.yhzion.velo.ui.StartOpeningDelayMs
import io.github.yhzion.velo.ui.StartOpeningSaver
import io.github.yhzion.velo.ui.StartScreen
import io.github.yhzion.velo.ui.openingView
import io.github.yhzion.velo.ui.showSplash
import io.github.yhzion.velo.ui.TailscaleScreen
import io.github.yhzion.velo.ui.BackgroundPrompt
import io.github.yhzion.velo.ui.TerminalInputView
import io.github.yhzion.velo.ui.FadePane
import io.github.yhzion.velo.ui.fadePanes
import io.github.yhzion.velo.ui.metaStateIs
import io.github.yhzion.velo.ui.movePaneDirection
import io.github.yhzion.velo.ui.Workspace
import io.github.yhzion.velo.ui.theme.BackdropSource
import io.github.yhzion.velo.ui.theme.LocalBackdropSource
import io.github.yhzion.velo.ui.theme.LocalKeyLiftBoost
import io.github.yhzion.velo.ui.theme.NativeKeyLiftBoost
import io.github.yhzion.velo.ui.theme.ProvideHaptics
import io.github.yhzion.velo.ui.icon.LocalShellIconTheme
import io.github.yhzion.velo.ui.icon.LocalTabIconColorMode
import io.github.yhzion.velo.ui.theme.SystemBarBackground
import io.github.yhzion.velo.ui.theme.VeloColors
import io.github.yhzion.velo.ui.theme.VeloDialog
import io.github.yhzion.velo.ui.theme.VeloPalettes
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.allowsDarkNavigationIcons
import io.github.yhzion.velo.ui.theme.isLight
import io.github.yhzion.velo.ui.theme.rootColors
import io.github.yhzion.velo.updates.AutoUpdateCheck
import io.github.yhzion.velo.updates.UpdateInstallation
import io.github.yhzion.velo.updates.UpdateSettings
import io.github.yhzion.velo.updates.updateInstallation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val velo get() = application as VeloApplication

    /** The process's one controller: every instance of this activity uses it (see [VeloApplication]). */
    private lateinit var app: AppController
    private lateinit var input: TerminalInputView
    private var fold by mutableStateOf(FoldInfo())
    private val paneMenuShortcut = PaneMenuShortcut()
    private val previousPlaceShortcut = PaneMenuShortcut()
    private val nextPlaceShortcut = PaneMenuShortcut()
    private val undoCloseShortcut = PaneMenuShortcut()
    /** Ctrl+Shift+P, which opens the palette, is followed like the pane picker's F10, by a tracker of its own. */
    private val paletteShortcut = PaneMenuShortcut()
    private val movePaneShortcut = PaneMenuShortcut()
    /**
     * A pane notification's token, a home-screen shortcut's address (#545) or the window id of a `rex://tab` link (#860):
     * each opens its target the same way.
     */
    private val notificationLaunches = PaneNotificationLaunches()
    private var receivedNotification: String? = null
    /** The path of the `rex://settings/…` link the activity's intent brought (#860), which the screens have not opened yet. */
    private var broughtSettingsLink by mutableStateOf<String?>(null)
    /** The activity's intent brought a pairing link (#1329), which the screens have not told the person about yet. */
    private var broughtPairingLink by mutableStateOf(false)
    /** A home-screen shortcut's rules (#545): the core's. */
    private val shortcuts: ShortcutRules = NativeShortcutRules
    /** The cold start's splash is playing over the screens ([showSplash]). */
    private var splash by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        velo.refreshAppearance()
        app = velo.controller.acquire(this)
        // A system font size change makes the activity again while the cores keep running, and the
        // controller read its first scale from the application: this activity's scale is the one.
        app.displayChanged(resources)
        // Keep both bars transparent. The app, including its API 30 overrides, owns
        // icon contrast, so no configuration listener should reapply a device style.
        WindowCompat.enableEdgeToEdge(window)
        input = TerminalInputView(this)
        val received = launchTarget(intent)
        if (received == LaunchTarget.Pairing) forgetLink(intent)
        // A `rex://settings/…` link is no launch the notice shows: Settings opens at its page, below, once.
        val opening = received as? LaunchTarget.Opening
        receivedNotification = opening?.value
        // A restored task may be launched by a new notification or shortcut. Consume a new target,
        // but do not replay an intent the previous activity already finished handling.
        notificationLaunches.restoreFrom(savedInstanceState, opening?.value, opening?.kind ?: LaunchKind.Pane, drafting = app.composing != null)
        // Once per process, and not for a restored activity or a notification: those go straight to their screen.
        splash = showSplash(shownInProcess = SplashSeen.inProcess, restored = savedInstanceState != null,
            deepLink = received != null || intent?.hasExtra(SshQuestionNotices.EXTRA_TARGET) == true)
        SplashSeen.inProcess = true

        val root = FrameLayout(this)
        val initial = velo.appearance.rootColors(app.settings)
        applyWindowColors(root, initial, lightBars = !splash && initial.chrome.isLight)
        // Ask at capture time: switching remote, tab or overview replaces the attached pane views.
        // Compose adds a view to its owner when it is made, so a pane docked by a split comes after
        // a floating one; the stable sort puts the floating panes last, as they are on the screen.
        val backdrop = BackdropSource(window = window, views = { panes(root) })
        root.addView(input, FrameLayout.LayoutParams(1, 1))
        val compose = ComposeView(this).apply {
            setContent {
                // The screens below come and go; this reader of the window's insets stays (#314).
                // Keep it here, above every screen: InsetsReaderInstrumentation tests it placed so.
                HoldWindowInsets()
                val keepScreenOn = app.settings.keepScreenOn
                SideEffect { root.keepScreenOn = keepScreenOn }
                // A switch between Light and Dark fades on this screen while it is resumed (#1116).
                val fade = app.appearanceFade
                AppearanceFadeStage(fade)
                // The marks over the panes take their ink from the terminal look of the appearance's slot, and with Tint with
                // theme on so do the workspace surfaces (#1153, #1115, #1116). Both change with it. Until a switch's pictures
                // of the old look are up, the root keeps the colours of the appearance it leaves, so the window's fill, its
                // bars and every surface change under those pictures; the choice itself is the published one at once.
                val appearance = velo.appearance
                val shown = fade.heldDark?.let { appearance.copy(isDark = it) } ?: appearance
                val look = app.settings.terminalPalettes.activeFor(shown)
                val tint = app.settings.tintWithTheme
                val colors = remember(shown, look, tint) { shown.rootColors(look, tint) }
                CompositionLocalProvider(
                    LocalAppAppearance provides appearance, LocalAppearanceFade provides fade,
                    LocalBackdropSource provides backdrop, LocalKeyLiftBoost provides NativeKeyLiftBoost,
                    LocalTabIconColorMode provides app.settings.tabIconColorMode,
                    LocalShellIconTheme provides app.settings.shellIconTheme,
                ) {
                    VeloTheme(size = app.settings.uiSize, colors = colors) {
                        // The Haptic feedback setting, for the library's own haptics too (#309).
                        ProvideHaptics(app.settings.haptics) {
                            key(notificationLaunches.generation) {
                                val gate = notificationLaunches.token?.let { token ->
                                    val leave = { notificationLaunches.clear() }
                                    // Share links only look among existing connections; shortcuts can offer a connection.
                                    if (notificationLaunches.kind == LaunchKind.RexSession) {
                                        rexSessionGate(app, rexLink(token) as? RexLink.Session, shortcuts.lateMs, leave)
                                    } else if (notificationLaunches.kind == LaunchKind.RexTab) rexTabGate(app, token, shortcuts, leave) else {
                                        // A remote the user disconnected is offered, not opened (#630): Connect lets the launch go on as before.
                                        disconnectedLaunchGate(app, token, notificationLaunches.kind == LaunchKind.Shortcut, shortcuts, leave)
                                            // A shortcut's address names its target itself; a notification's token is looked up.
                                            ?: if (notificationLaunches.kind == LaunchKind.Shortcut) homeShortcutGate(app, token, shortcuts, leave)
                                            else paneNotificationGate(app, token, leave)
                                    }
                                }
                                Screens(root, gate)
                            }
                            // Over the screens, which start under it: the start screen or the workspace is ready when it goes.
                            if (splash) Splash(animatorScale = animatorScale()) { splash = false }
                            // Last, over everything the window draws: the picture of the old look while a switch shows one.
                            AppearanceFadeOver(window) { fadePanesOf(root) }
                        }
                    }
                }
            }
        }
        root.addView(compose, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        // A recreated activity still holds its first intent: what it asked for was done then.
        if (savedInstanceState == null) {
            (received as? LaunchTarget.Settings)?.let { broughtSettingsLink = it.link.asText() }
            // The list of recent apps starts a closed Velo with the intent that first made its task: the link was told then.
            broughtPairingLink = received == LaunchTarget.Pairing && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
            sshQuestionIntent(intent)
            debugIntent(intent)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                WindowInfoTracker.getOrCreate(this@MainActivity).windowLayoutInfo(this@MainActivity).collect { info ->
                    val f = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
                    fold = FoldInfo(
                        tabletop = f != null && f.state == FoldingFeature.State.HALF_OPENED &&
                            f.orientation == FoldingFeature.Orientation.HORIZONTAL,
                        hingeTopPx = f?.bounds?.top ?: 0,
                    )
                    hideSystemBars()
                }
            }
        }
    }

    /** The pane views as the screen stacks them: a docked one under a floating one. */
    private fun panes(root: ViewGroup) =
        root.descendants.filterIsInstance<PaneSurfaceView>().filter { it.isShown }.sortedBy { it.floating }.toList()

    /**
     * The pane views the workspace shows for an appearance switch's picture (#1116), bottom-first as in [panes]; null
     * while the overview or a pinch shows the tab's panes as scaled previews, which cannot be laid under the window's
     * picture at their layout place, so the switch completes at once. A neighbour tab's kept preview panes, drawn
     * off-screen beside the shown one, are left out.
     */
    private fun fadePanesOf(root: ViewGroup): List<FadePane>? {
        val shown = panes(root)
        if (shown.isEmpty()) return emptyList()
        val own = shown.filter { !it.preview }
        return if (own.isEmpty()) null else fadePanes(own)
    }

    @Composable
    private fun Screens(root: FrameLayout, gate: PaneNotificationGate?) {
        var settings by rememberSaveable { mutableStateOf(false) }
        // The `rex://settings/…` link Settings opens at, as the link spells its path ([RexLink.Settings.asText]); null: its start.
        var settingsLink by rememberSaveable { mutableStateOf<String?>(null) }
        // Counts every opening: a link that comes while Settings is open goes to its page, the same link again too (#918).
        var settingsOpening by rememberSaveable { mutableIntStateOf(0) }
        fun openSettings(link: String?) {
            // The offer of a remote added before is not for this request, and not for the next opening of a new screen either.
            app.clearAddedRemoteOffer()
            settingsLink = link
            settingsOpening++
            settings = true
        }
        // A settings link another app's intent brought ([onNewIntent]) opens when the screens are next drawn, once.
        val brought = broughtSettingsLink
        if (brought != null) SideEffect { openSettings(brought); broughtSettingsLink = null }
        // A pairing link was brought, and the dialog that says what to do instead is open.
        var pairingLink by rememberSaveable { mutableStateOf(false) }
        if (broughtPairingLink) SideEffect { pairingLink = true; broughtPairingLink = false }
        var tailscale by rememberSaveable { mutableStateOf(false) }
        var pairing by rememberSaveable { mutableStateOf(false) }
        val paired = app.pairingRemoteId?.let(app::savedConnection)
        // A computer the start screen's Connect saved, while its first connection is under way (step 3).
        // Kept when the activity is made again, as the connection is: else the workspace would take step 3's place.
        var opening by rememberSaveable(stateSaver = StartOpeningSaver) { mutableStateOf<StartOpening?>(null) }
        var openingSlow by remember(opening) { mutableStateOf(false) }
        opening?.let { LaunchedEffect(it) { delay(StartOpeningDelayMs); openingSlow = true } }
        BackHandler(settings && !pairing) { settings = false }
        BackHandler(tailscale && !pairing) { tailscale = false }
        BackHandler(pairing) { pairing = false }
        BackHandler(paired != null) { app.finishPairing() }
        val conn = app.active
        // The remote of an open draft went while the activity was being made again: no workspace shows the draft, so it
        // is closed, and what waited behind it opens.
        val unshown = app.composing
        if (conn == null && unshown != null) SideEffect { app.closeComposer(unshown); notificationLaunches.draftClosed() }
        // Each of these screens takes the workspace's place and its pane views go, which closes
        // no pane: back on the workspace they are shown as they were and take no terminal
        // (`PaneCover`). Told while composing, because the views ask as this composition removes them.
        // Settings open over the screen as a sheet: the workspace stays, and so do its pane views.
        if (pairing || tailscale || paired != null) conn?.cover?.begin()
        val notice = gate != null && (!gate.opened || conn == null)
        val openingView = openingView(opening != null && conn != null, connected = conn?.connected == true,
            failed = conn?.failure != null, slow = openingSlow)
        // The transparent bars look onto the screen, not the IME resize fill. The branded
        // splash and Start stay dark even in Light; the workspace follows the appearance (#1113).
        // Dialogs own their windows.
        val colors = VeloTheme.colors
        val edges = when {
            splash -> VeloPalettes.dark.sidebar
            notice || paired != null || pairing || tailscale -> colors.chrome
            conn == null || openingView != OpeningView.None -> StartColors
            gate?.showWorkspaceNotice == true -> colors.chrome
            else -> colors.backdrop
        }
        WindowColors(root, colors, edges.isLight)
        SystemBarBackground(edges.surface) {
            // Opened, failed, or never saved: the workspace (or the start screen) takes over and a later Connect starts again.
            if (opening != null && openingView == OpeningView.None) SideEffect { opening = null }
            when {
                notice -> PaneNotificationNotice(gate)
                paired != null -> PairingConnection(app, paired, app::finishPairing)
                pairing -> PairingScreen(
                    add = { app.pairRemote("", it) },
                    onDone = { pairing = false; settings = false },
                    onBack = { pairing = false },
                )
                tailscale -> TailscaleScreen(app, onBack = { tailscale = false })
                // No remote connected: none is saved, or the user disconnected each (#630). Log in to the tailnet, pick a
                // server found there, connect a saved one again, or scan a code. The computer picked there stays on the
                // start screen while it opens: at once when it is fast, as step 3 when not.
                conn == null || openingView != OpeningView.None -> StartScreen(
                    app, onAddByQr = { pairing = true }, onSettings = { openSettings(null) },
                    opening = opening.takeIf { openingView == OpeningView.Show }, keep = opening?.url,
                    onConnect = { server ->
                        if (opening == null) {
                            opening = StartOpening(server.name, server.url)
                            app.addRemote(server.name, server.url)
                        }
                    },
                    onCancelOpening = {
                        opening?.let { o -> remoteWithUrl(app.saved, o.url)?.let { app.removeRemote(it.id) } }
                        opening = null
                    },
                )
                else -> CompositionLocalProvider(LocalMacroKeys provides app.settings.macros) {
                    Workspace(app, conn, input, fold, gate, notificationLaunches, settingsOpen = settings,
                        onSettings = { link -> openSettings(link?.asText()) }, onTailscale = { tailscale = true })
                }
            }
            // The settings are made again after the connection screen of a remote they added: at Remotes, where its details are offered.
            if (settings && !notice && !pairing && !tailscale && paired == null) SettingsSheet(app, onClose = { settings = false; app.clearAddedRemoteOffer() },
                start = settingsStart(settingsLink, app.addedRemoteOffer, settingsOpening), startGeneration = settingsOpening)
            // First time a remote is connected: ask whether Velo may stay connected off screen.
            if (!notice && !pairing && !tailscale && paired == null && conn?.connected == true) BackgroundPrompt(app)
            // An SSH login that waits for the user (a host key, a password): over whatever screen is up.
            SshQuestionDialog(app.sshQuestions)
            // A remote the user disconnected was asked for (#630): the offer to connect it, over whatever screen is up.
            app.connectOffer?.let { remote ->
                ConnectRemoteDialog(remote, connect = { app.connectRemote(remote.id, makeActive = true) }, onDismiss = app::dismissConnectOffer)
            }
            // Another app opened Velo with a pairing link: over whatever screen is up, too.
            if (pairingLink) VeloDialog("Pairing link", onDismissRequest = { pairingLink = false }, text = PairingLinkRefused,
                cancelText = null, confirmText = "OK", onConfirm = { pairingLink = false })
        }
    }

    @Composable
    private fun WindowColors(root: FrameLayout, colors: VeloColors, lightBars: Boolean) {
        val lightNavigation = lightBars && allowsDarkNavigationIcons()
        SideEffect { applyWindowColors(root, colors, lightBars, lightNavigation) }
    }

    private fun applyWindowColors(
        root: FrameLayout, colors: VeloColors, lightBars: Boolean,
        lightNavigation: Boolean = lightBars && allowsDarkNavigationIcons(Build.VERSION.SDK_INT, navigationVisible = false),
    ) {
        // Also cover the area exposed between frames during IME resize.
        val fill = colors.chrome.surface.toArgb()
        window.setBackgroundDrawable(ColorDrawable(fill))
        root.setBackgroundColor(fill)
        WindowCompat.getInsetsController(window, window.decorView).run {
            isAppearanceLightStatusBars = lightBars
            isAppearanceLightNavigationBars = lightNavigation
        }
    }

    /** Android's animator duration scale: 0 when animations are off (developer options, or Remove animations in Accessibility). */
    private fun animatorScale(): Float =
        SystemSettings.Global.getFloat(contentResolver, SystemSettings.Global.ANIMATOR_DURATION_SCALE, 1f)

    /**
     * Full screen on both displays: status and navigation bars stay hidden until swiped in.
     * Called again on every fold change, since the system may bring the bars back then, and
     * whenever the window gets the focus ([onWindowFocusChanged]).
     */
    private fun hideSystemBars() {
        val c = WindowCompat.getInsetsController(window, window.decorView)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The surface key bar reads this: another window with the focus (a dialog, a menu, a
        // system dialog) is a covering state, and the bar draws in the window while it lasts (#809).
        if (::app.isInitialized) app.windowFocused = hasFocus
        // The layout info alone did not keep the bars hidden: after a first start the navigation
        // bar stayed on screen, with no fold change to hide it again. Each time the window gets
        // the focus back (first start, another app, a system dialog), the bars are hidden again.
        if (hasFocus) hideSystemBars()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // The shortcuts of the pane picker and the palette stay local while the shown workspace
        // offers them ([dispatchShortcut]); without that they are keys like the others. Other keys
        // go where [hardwareKeyRoute] says: to the pane of the workspace whose terminal input has
        // the focus, nowhere while its connection is down, or to the focused view and the system.
        val fromHardware = event.deviceId > 0 && event.device?.isVirtual == false
        if (::input.isInitialized) {
            val activeWorkspace = input.connection === app.active
            // A Compose text field (the sidebar's Filter) has the focus through the ComposeView,
            // which reports itself as a text editor only while such a field is focused.
            val focus = currentFocus
            val route = hardwareKeyRoute(
                fromHardware = fromHardware,
                systemKey = event.isSystem,
                terminalOwnsFocus = activeWorkspace && input.acceptsFocusedInput,
                panesPaused = activeWorkspace && input.panesPaused(),
                otherEditorFocused = focus != null && focus !== input && focus.onCheckIsTextEditor(),
            )
            if (fromHardware && !event.isSystem) {
                val undo = if (activeWorkspace && event.keyCode == KeyEvent.KEYCODE_Z) input.onUndoCloseShortcut?.invoke() else null
                if (dispatchShortcut(paneMenuShortcut, event, KeyEvent.KEYCODE_F10, if (activeWorkspace) input.onPaneMenuShortcut else null, PaneShortcutModifiers) ||
                    dispatchShortcut(previousPlaceShortcut, event, KeyEvent.KEYCODE_COMMA, if (activeWorkspace) input.onPreviousPlaceShortcut else null, PaneShortcutModifiers) ||
                    dispatchShortcut(nextPlaceShortcut, event, KeyEvent.KEYCODE_PERIOD, if (activeWorkspace) input.onNextPlaceShortcut else null, PaneShortcutModifiers) ||
                    dispatchShortcut(undoCloseShortcut, event, KeyEvent.KEYCODE_Z, undo?.second, PaneShortcutModifiers, owner = undo?.first) ||
                    dispatchShortcut(paletteShortcut, event, KeyEvent.KEYCODE_P, if (activeWorkspace) input.onPaletteShortcut else null, PaneShortcutModifiers) ||
                    dispatchMovePane(event, activeWorkspace)
                ) return true
                // A key that went to a pane when it was pressed is also released there, whatever
                // the route is by then: the input view follows each press it forwarded.
                if (input.dispatchHardwareKey(event, terminalOwnsFocus = route == HardwareKeyRoute.Forward)) return true
            }
            if (route == HardwareKeyRoute.Swallow) return true
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * Ctrl+Alt+Shift+arrow moves the focused pane toward the arrow, while the shown workspace offers that move
     * ([TerminalInputView.onMovePaneShortcut]). With no move possible the arrow is not claimed and goes on to the terminal.
     * The workspace is asked only for a press that may be claimed (its key down with the chord held) and for the key up of
     * a claimed press, which runs the move; any other arrow, and every auto-repeat, costs nothing.
     */
    private fun dispatchMovePane(event: KeyEvent, activeWorkspace: Boolean): Boolean {
        val direction = movePaneDirection(event.keyCode) ?: return false
        val asks = when (event.action) {
            KeyEvent.ACTION_DOWN -> event.repeatCount == 0 && metaStateIs(event.metaState, MovePaneModifiers)
            KeyEvent.ACTION_UP -> movePaneShortcut.holds(event.deviceId, event.downTime)
            else -> false
        }
        val move = if (activeWorkspace && asks) input.onMovePaneShortcut?.invoke(direction) else null
        return dispatchShortcut(movePaneShortcut, event, event.keyCode, move, MovePaneModifiers)
    }

    /**
     * [modifiers] ([PaneShortcutModifiers] or [MovePaneModifiers], with no default so that none is forgotten) plus [keyCode] runs [open], the callback the shown workspace offers for it. [shortcut]
     * claims the key on key down and acts at key up, and a claimed key never reaches the terminal.
     * With no callback the key is not claimed: it takes the usual route ([hardwareKeyRoute]),
     * where it may be forwarded, swallowed or passed on.
     */
    private fun dispatchShortcut(shortcut: PaneMenuShortcut, event: KeyEvent, keyCode: Int, open: (() -> Unit)?, modifiers: Int, owner: Any? = null): Boolean {
        if (event.keyCode != keyCode) return false
        return shortcut.dispatch(
            deviceId = event.deviceId,
            downTime = event.downTime,
            action = event.action,
            repeatCount = event.repeatCount,
            hasShortcutModifiers = metaStateIs(event.metaState, modifiers),
            canceled = event.isCanceled,
            open = open,
            owner = owner,
        )
    }

    override fun onStart() {
        super.onStart()
        // Velo came to the foreground: an automatic update check, if one is due — and at the app's start
        // whatever the interval says. It never waits here.
        AutoUpdateCheck.onForeground(this)
        UpdateSettings.reconcile(this)
        // And the latest Rex Stable, which the remotes' servers are compared with (#620), as often and only while it does.
        app.rexStable.onForeground()
        // A remote that is waiting out a backoff gap: opening the app starts its tries over from the
        // first gap, as a new process's do (#801), also while the background connection kept the
        // core alive.
        app.retryOnForeground()
    }

    override fun onResume() {
        super.onResume()
        velo.refreshAppearance()
        app.resumedActivities++
        input.onActivityResumed()
    }

    // The manifest keeps the activity through a `density` change: the terminals take the new scale here.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        velo.refreshAppearance()
        app.displayChanged(resources)
    }

    override fun onPause() {
        app.resumedActivities--
        input.onActivityPaused()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        notificationLaunches.saveTo(outState, receivedNotification)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION") // PackageInstaller can deliver both a confirmation and a final result.
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == UpdateInstallation.RESULT) updateInstallation().onResult(this, data)
        else super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        when (val target = launchTarget(intent)) {
            is LaunchTarget.Opening -> {
                receivedNotification = target.value
                input.disconnectInput()
                notificationLaunches.open(target.value, target.kind)
            }
            is LaunchTarget.Settings -> broughtSettingsLink = target.link.asText()
            LaunchTarget.Pairing -> {
                forgetLink(intent)
                broughtPairingLink = true
            }
            null -> Unit
        }
        sshQuestionIntent(intent)
        debugIntent(intent)
    }

    /**
     * Keeps [intent] as the activity's without its link: a pairing link's token is for one use, and Android gives an
     * activity's intent to the phone's assistant.
     */
    private fun forgetLink(intent: Intent) = setIntent(Intent(intent).setData(null))

    /**
     * What [intent] asks to open: a pane notification, a home-screen shortcut, or a Rex link
     * to a session, tab or Settings page; or that it brings a pairing link, which opens nothing.
     * Other intents do not start an opening.
     */
    private fun launchTarget(intent: Intent?): LaunchTarget? =
        PaneNotifications.token(intent)?.let { LaunchTarget.Opening(it, LaunchKind.Pane) }
            ?: HomeShortcuts.address(intent, shortcuts)?.let { LaunchTarget.Opening(it, LaunchKind.Shortcut) }
            ?: RexLinks.target(intent)?.let { link ->
                when (link) {
                    is RexLink.Tab -> LaunchTarget.Opening(link.window, LaunchKind.RexTab)
                    is RexLink.Session -> LaunchTarget.Opening(link.url(), LaunchKind.RexSession)
                    is RexLink.Settings -> LaunchTarget.Settings(link)
                }
            }
            ?: LaunchTarget.Pairing.takeIf { RexLinks.bringsPairing(intent) }

    /** "REMOTE needs your answer to connect" was tapped: its remote is shown, with the question if it still waits. */
    private fun sshQuestionIntent(intent: Intent?) {
        intent?.getStringExtra(SshQuestionNotices.EXTRA_TARGET)?.let(app::openSshQuestion)
    }

    /**
     * Debug builds: `am start -n io.github.yhzion.velo/.MainActivity --ez tailnet true|false` switches
     * the app's Tailscale node on or off, `--es tailnetName NAME` renames it, `--ez tailnetLogout
     * true` logs it out; all persist (state, without the login URL, goes to logcat under
     * `velo.tailnet`). The activity is singleTask, so a running one gets the intent here
     * through [onNewIntent]; no flag is needed.
     */
    private fun debugIntent(intent: Intent?) {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0 || intent == null) return
        if (intent.hasExtra("tailnet")) app.setTailnet(intent.getBooleanExtra("tailnet", false))
        intent.getStringExtra("tailnetName")?.let(app::setTailnetName)
        if (intent.getBooleanExtra("tailnetLogout", false)) app.logoutTailnet()
    }

    /**
     * A finishing activity (the user removed the task) takes the controller and its cores with
     * it; one that is only recreated leaves them running for the next instance, whose pane
     * views attach their surfaces again.
     */
    override fun onDestroy() {
        velo.controller.release(this, forGood = isFinishing)
        super.onDestroy()
    }
}

/**
 * Keeps Compose following the window's insets for as long as the composition lives (#314).
 *
 * Compose follows a window's insets, and the insets animations over it, only while something in
 * the composition reads `WindowInsets`. When the last reader leaves and the next one arrives, it
 * starts afresh (foundation-layout 1.13, `WindowInsetsHolder.incrementAccessors`): it forgets the
 * animations that run and the insets it set aside for their end. Each screen here reads the insets
 * for itself, and a change of screen replaces them all at once. If that happens while the bars'
 * hide animation and the input method's show animation run, before the first of them ends, Compose
 * ends with the bars' "no bar" while Android keeps the navigation bar up for the input method's
 * window, and the rail stays under the taskbar (#291). Called above the screens, this reader never
 * leaves: Compose keeps both animations and takes the window's insets when the last one ends.
 *
 * It reads no value, so nothing recomposes for it and nothing moves.
 *
 * Not covered, on Android 11 alone: when an animation Compose was told to prepare is cancelled
 * before it starts, the listener's `run()` sets its mask of running animations to 0 and forgets one
 * of another type that still runs. Covering that would need #291's helper again (the insets asked
 * for after each animation's end), which #314 removed.
 */
@Composable
internal fun HoldWindowInsets() {
    // The getter registers this composition as a reader for as long as it stays; the value is not needed.
    WindowInsets.safeDrawing
}

/**
 * What an intent asks to open ([MainActivity.launchTarget]). [Opening] is a launch the notice shows in the place of
 * the screens ([PaneNotificationLaunches]): [value] is the token or the address, of its [kind]. [Settings] is a
 * `rex://settings/…` link (#860), whose page Settings opens at. [Pairing] is a pairing link (#1329), of which nothing is
 * kept: Velo only says what to do instead.
 */
private sealed interface LaunchTarget {
    data class Opening(val value: String, val kind: LaunchKind) : LaunchTarget
    data class Settings(val link: RexLink.Settings) : LaunchTarget
    data object Pairing : LaunchTarget
}

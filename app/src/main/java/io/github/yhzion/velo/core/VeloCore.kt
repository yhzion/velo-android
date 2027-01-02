package io.github.yhzion.velo.core

import android.view.Surface

/** JNI bridge to libvelocore.so (Zig). sendComposer and shellUpload are worker-only. */
object VeloCore {
    init {
        System.loadLibrary("velocore")
    }

    @JvmStatic external fun start(listener: CoreListener, caDirs: Array<String>, fontScaleDp: Float): Long
    /**
     * What the next hello of [core]'s connection names this phone by: of the running node's [nodeName], the Android
     * [deviceName] and the [model], the first a hello can carry (`native/src/rex/protocol.zig`, `clientLabel`, #640).
     */
    @JvmStatic external fun clientLabel(core: Long, nodeName: String?, deviceName: String?, model: String?)
    /**
     * The name the app looks up before it asks [localNetwork] about the remote at [url]: a `.local` name, or a number
     * written another way than an IP address. Null when the address tells by itself (`native/src/net/LocalNet.zig`,
     * #995). A pure rule that needs no core: use it through io.github.yhzion.velo's NativeLocalNetworkRules.
     */
    @JvmStatic external fun localNetworkLookup(url: String): String?
    /**
     * Whether the remote at [url] stands on the phone's own local network, which Android 17 gates behind a permission
     * (`native/src/net/LocalNet.zig`, #716, #995): [resolved] is what its looked-up name resolved to, one address a
     * line, and [subnets] the phone's networks' addresses as `address/length`, one a line. A pure rule that needs no
     * core: use it through io.github.yhzion.velo's NativeLocalNetworkRules.
     */
    @JvmStatic external fun localNetwork(url: String, resolved: String, subnets: String): Boolean
    /**
     * [reconnectTokens]: what the app kept for the remote, a JSON object of the address that issued each token
     * (`native/src/rex/Tokens.zig`). An address that names no port is tried on more than one, and each gets the
     * token its server issued.
     */
    @JvmStatic external fun connect(core: Long, url: String, reconnectTokens: String?)
    // What a scanned QR code holds (`native/src/net/QrCode.zig`, #659): a pure rule that needs no core.
    /**
     * What one camera frame's QR [codes] come to: the index of the address to take, or below 0 the refusal to
     * show. Use it through io.github.yhzion.velo.ui's RemoteAddressInput.scan.
     */
    @JvmStatic external fun qrCodes(codes: Array<String>): Int
    /**
     * The web links in a [message] a host wrote while its login waits (`native/src/rex/HostLinks.zig`, #1328): the place
     * in the list of the one the Open button opens, below 0 for none, then the start and the end of each link in
     * [message]. A pure rule that needs no core: use it through io.github.yhzion.velo.ui's hostLinks.
     */
    @JvmStatic external fun hostLinks(message: String): IntArray?
    // When the SSH pool's questions are read, and when a first dial waits (`native/src/rex/SshQuestionPoll.zig`,
    // #580): pure rules that need no core. Use them through io.github.yhzion.velo's questionPollMs, firstDialWaits,
    // dialsWhenSshReady and reconnectingSince, which write the values as they cross (`SshQuestionPoll.wire`).
    /**
     * How long until the next read of the SSH pool's questions, in ms; 0 for no read. A remote is one Int of
     * [remotes] (its status's code and flags) and the Long at the same place of [reconnectingSince] (below 0: none).
     */
    @JvmStatic external fun questionPollMs(remotes: IntArray, reconnectingSince: LongArray, asking: Boolean, now: Long): Long
    /** Whether a remote's first dial waits: for the node while [nodeStarting], and an [sshLogin]'s for the SSH pool until [sshReady]. */
    @JvmStatic external fun firstDialWaits(sshLogin: Boolean, nodeStarting: Boolean, sshReady: Boolean): Boolean
    /** Whether the SSH pool, now running, lets a waiting remote dial: an [sshLogin], unless the node it also waits for is [nodeStarting]. */
    @JvmStatic external fun dialsWhenSshReady(sshLogin: Boolean, nodeStarting: Boolean): Boolean
    /** When a remote now in the status of code [status] entered `reconnecting` ([previous] or [now]); below 0 for none, as [previous]. */
    @JvmStatic external fun reconnectingSince(previous: Long, status: Int, now: Long): Long
    /**
     * Of the sidebar's folds in [input], the ones whose remote is still saved and whose session its remote still lists
     * (`native/src/sidebar/Folds.zig`, #668), as JSON; null for input of another shape. A pure rule that needs no core:
     * use it through io.github.yhzion.velo.ui's NativeSidebarFoldRules, which writes and reads the JSON.
     */
    @JvmStatic external fun keptFolds(input: String): String?
    /**
     * A tab row's swipe in the sidebar (`native/src/sidebar/TabSwipe.zig`, #662): the drag of the row [shown] with its
     * buttons moves from [fromPx] to [toPx] (left negative), on a row [widthPx] wide whose reveal point is [revealPx].
     * Answers where letting go leaves the row (hidden 0, buttons 1, close 2) plus four times what is felt (none 0, on 1,
     * off 2). A pure rule that needs no core: use it through io.github.yhzion.velo.ui's NativeTabSwipeRules.
     */
    @JvmStatic external fun tabSwipe(shown: Boolean, fromPx: Float, toPx: Float, revealPx: Float, widthPx: Float): Int
    /**
     * Whether [path] is a full path, the only form of a folder a server starts a session in: from the root, or from a
     * Windows drive's (`fullPath` in `native/src/rex/model.zig`, #1335). A pure rule that needs no core: the settings
     * ask it through [io.github.yhzion.velo.ui.SettingsHost.fullPath].
     */
    @JvmStatic external fun fullPath(path: String): Boolean
    // The key bar's Arrows key (`native/src/input/ArrowStick.zig`, #669): a pure rule that needs no core. Use it through
    // io.github.yhzion.velo.ui's NativeArrowStickRules, which reads the Long it crosses as (`ArrowStick.pack`).
    /**
     * The Arrows key [state] after [event] (down 0, move 1, up 2, cancel 3, due 4) at [nowMillis] (uptime ms), the finger
     * [dx], [dy] px from where it landed, with a dead zone of [slop] px and the hold's timing: [delayMillis] from the
     * finger's leaving the dead zone to the first send, then [verticalMillis] between sends toward Up or Down and
     * [horizontalMillis] between sends toward Left or Right (#792): the key's next state, the arrow to send and the one
     * whose sends end now, and when to ask again if nothing else comes.
     */
    @JvmStatic external fun arrowStick(state: Long, event: Int, dx: Float, dy: Float, slop: Float, nowMillis: Long, delayMillis: Long, verticalMillis: Long, horizontalMillis: Long): Long

    /** The local effects of a terminal event: post (1), sound (2), mark the tab (4). */
    @JvmStatic external fun terminalEffects(bell: Boolean, muted: Boolean): Int
    // The key bar's modifiers (`native/src/input/ModifierLock.zig`, #654): pure rules that need no core. Use them through
    // io.github.yhzion.velo.ui's NativeModifierLockRules, which reads the Long they cross as (`ModifierLock.pack`).
    /**
     * The modifiers [state] after a tap on [key] (Ctrl 0, Alt 1, Shift 2), its finger down at [downMillis] and up at
     * [upMillis]; a second tap that comes down within [doubleTapMillis] of the first's leaving locks it.
     */
    @JvmStatic external fun modifierTap(state: Long, key: Int, downMillis: Long, upMillis: Long, doubleTapMillis: Long): Long
    /** The modifiers [state] after a key used them: the armed ones let go, the locked ones stay. */
    @JvmStatic external fun modifierUsed(state: Long): Long
    /** A macro sent its own keys: end the double tap without consuming the bar's holds. */
    @JvmStatic external fun modifierIntervened(state: Long): Long
    /** The modifiers [state] with only those of [keys] kept: the bit of each one's code. */
    @JvmStatic external fun modifierOnly(state: Long, keys: Int): Long
    @JvmStatic external fun requestState(core: Long)
    /**
     * The app came to the foreground (#801): a core waiting between two tries dials now, and its tries start over from
     * the first gap. A dial in progress, a connected link, a login stopped on a failure retrying cannot fix and a
     * stream's own wait are left alone: no epoch, status or note changes, so nothing is replaced or cleared.
     */
    @JvmStatic external fun wake(core: Long)
    @JvmStatic external fun retireCloses(core: Long): Long
    @JvmStatic external fun destroy(core: Long)
    /** Shows the session. With [openWaiting], a switch of the person's, it opens a tab of it that waits for them. */
    @JvmStatic external fun selectSession(core: Long, sessionId: String, openWaiting: Boolean)
    @JvmStatic external fun command(core: Long, json: String): Long
    @JvmStatic external fun composerTarget(core: Long, session: String, block: String, requirePaste: Boolean): Long
    @JvmStatic external fun invalidateComposer(core: Long)
    /** The files one after another, then the text, with Return after it when [submit] is set: "OK", or "<error> <files sent> <file that failed, -1 for none>". */
    @JvmStatic external fun sendComposer(core: Long, epoch: Long, session: String, block: String, text: String, names: Array<String>, data: Array<ByteArray>, submit: Boolean): String?
    /**
     * A token for one upload to the working directory of a shell's terminal (#1057), with its progress at 0; 0 while another upload's worker runs (one at a time). Take it with [composerTarget] before the upload begins.
     */
    @JvmStatic external fun shellUploadStart(core: Long): Long
    /** Bytes of the current upload's archive the socket took so far. */
    @JvmStatic external fun shellUploadSent(core: Long): Long
    /** Ends the upload of [token]: nothing more is asked of the server for it and no path is typed. Another token's upload goes on. */
    @JvmStatic external fun shellUploadCancel(core: Long, token: Long)
    /**
     * Worker-only, blocking, while it holds [core] alive: [archive] (one USTAR item named [name], of [entries] headers and [size] bytes of file content) goes into the working directory of the shell of the
     * focused pane [block] of [session], under that name and over nothing, and then its quoted path is typed there without Enter. [epoch] is what [composerTarget] gave when the upload began and [token]
     * what [shellUploadStart] gave. Answers `{"status":"ok","path":…}` (path typed), `{"status":"saved","path":…}` (published, typing not confirmed: show where it is, never retry) or
     * `{"status":"error","code":…}` (nothing published; a code such as Canceled, TargetChanged, FileExists, Unsupported, Timeout, or another to show a generic message for), or null when the publish's
     * outcome is unknown: never retry on null.
     */
    @JvmStatic external fun shellUpload(core: Long, epoch: Long, session: String, block: String, token: Long, name: String, archive: ByteArray, entries: Int, size: Int): String?
    /** With expected 0 read the current session scope. Otherwise reserve a worker on precisely that scope. */
    @JvmStatic external fun blockScope(core: Long, session: String, expected: Long): Long
    /** Worker only. A service lives until it fails, loses its target or receives stopBlock. */
    @JvmStatic external fun runBlock(core: Long, token: Long, session: String, request: String, archive: ByteArray?, fd: Int): String?
    @JvmStatic external fun stopBlock(core: Long, token: Long)
    @JvmStatic external fun blockStatus(core: Long, token: Long): String?
    @JvmStatic external fun blockStep(core: Long, token: Long, generation: Long, step: String): Boolean
    @JvmStatic external fun blockPcm(core: Long, token: Long, data: ByteArray, capture: Boolean): Int
    /** [plain] is what the key types with Ctrl, Alt and Meta let go, 0 for a character that came without a key event. */
    @JvmStatic external fun key(core: Long, block: String, keyCode: Int, metaState: Int, unicode: Int, action: Int, plain: Int)
    @JvmStatic external fun sendText(core: Long, block: String, text: String): Boolean
    @JvmStatic external fun paste(core: Long, block: String, text: String, confirmed: Boolean): Boolean
    /** Whether what is typed into [before] is for the pane [after]: the new one asked for while [before] had the focus (#1362). */
    @JvmStatic external fun inputWentOn(core: Long, before: String, after: String): Boolean
    /** The pane that had the focus when a new one was asked for, while what is typed into it is held for that one; else null (#1362). */
    @JvmStatic external fun heldPane(core: Long): String?
    @JvmStatic external fun paneSurface(core: Long, block: String, surface: Surface?, widthPx: Int, heightPx: Int)
    @JvmStatic external fun panePreview(core: Long, block: String, surface: Surface?, widthPx: Int, heightPx: Int, minimized: Boolean)
    @JvmStatic external fun paneResume(core: Long, block: String, surface: Surface?, widthPx: Int, heightPx: Int)
    @JvmStatic external fun paneSuspend(core: Long, block: String)
    /** [live]: a pinch is still changing [scale]; a scale that is not live follows when it settles. */
    @JvmStatic external fun paneScale(core: Long, block: String, scale: Float, live: Boolean)
    @JvmStatic external fun panePan(core: Long, block: String, dxPx: Float, dyPx: Float, xPx: Float, yPx: Float)
    @JvmStatic external fun panePointerScroll(core: Long, block: String, dxPx: Float, dyPx: Float, xPx: Float, yPx: Float)
    @JvmStatic external fun paneFind(core: Long, block: String, needle: String, direction: Int, topInsetPx: Int, options: Int): Long
    @JvmStatic external fun paneCopy(core: Long, block: String, viewport: Boolean): String
    @JvmStatic external fun paneCopyModeKey(core: Long, block: String, key: Int, extend: Boolean): Boolean
    /** Moves the pane's viewport over its local history ([PaneJump.ordinal]); true when it moved. The program gets no input. */
    @JvmStatic external fun paneJump(core: Long, block: String, to: Int): Boolean
    @JvmStatic external fun paneBracketedPaste(core: Long, block: String): Boolean
    @JvmStatic external fun paneClick(core: Long, block: String, x: Float, y: Float): Boolean
    @JvmStatic external fun downloadGeneration(core: Long): Long
    @JvmStatic external fun paneDownloadBegin(core: Long, block: String, path: String, ifNoneMatch: String?, generation: Long): String?
    /**
     * [announced]: the size the server gave in the begin answer, -1 when it gave none. Returns the file's size, or -1
     * when the download was stopped, -2 when it failed or ended early, -3 when the file is larger than announced or
     * than Velo opens.
     */
    @JvmStatic external fun downloadFetch(core: Long, ticket: String, fd: Int, announced: Long, generation: Long): Long
    @JvmStatic external fun downloadRelease(core: Long, ticket: String, generation: Long): Boolean
    @JvmStatic external fun downloadCancel(core: Long)
    /** Blocking: forwards [host]:[port] of the remote to the phone (`Core.forwardOpen`); answers JSON. */
    @JvmStatic external fun forwardOpen(core: Long, block: String, host: String, port: Int): String?
    /**
     * [forwardOpen] for a link Rex was asked to open: its port is one of the machine [rexHost], the server's record of
     * another host, or "" for the server's own (`Core.forwardRequested`). [block] is the shown pane it goes through.
     */
    @JvmStatic external fun forwardRequested(core: Long, block: String, rexHost: String, host: String, port: Int): String?
    /**
     * Blocking: makes a forward the person chose to restore again (`Core.forwardRestore`, #1421), on the phone's
     * [localPort] and no other, and only on the server that says it is [server] ([UiState.serverHostId]). [rexHost] is the
     * server's record of the machine, or "" for the server's own. [forwardRestorable] allows its [ticket] first.
     */
    @JvmStatic external fun forwardRestore(core: Long, ticket: Long, server: String, rexHost: String, host: String, port: Int, localPort: Int): String?
    /** Allows the [forwardRestore] that has [ticket], or with [on] false no more: one being made then relays nothing. */
    @JvmStatic external fun forwardRestorable(core: Long, ticket: Long, on: Boolean)
    @JvmStatic external fun callbackForward(core: Long, call: String, block: String, host: String, port: Int, address: String, pid: Long): String?
    /** Whether the sign-in's forward [id] (`ForwardInfo.id`) still relays. */
    @JvmStatic external fun callbackForwardLive(core: Long, id: String): Boolean
    @JvmStatic external fun callbackReady(core: Long, call: String): Boolean
    /** Blocking: ends the forward [id] (`ForwardInfo.id`), its connections and its tunnel block. */
    @JvmStatic external fun forwardClose(core: Long, id: String)
    /** Blocking: closes the tunnel blocks this client left behind; false when it could not look. */
    @JvmStatic external fun forwardSweep(core: Long): Boolean
    /** Blocking: asks the programs of the pane [block] which ports they listen to (`Core.panePorts`); answers JSON. */
    @JvmStatic external fun panePorts(core: Long, block: String): String?
    /** Blocking: asks what a person can do now with the pane [block] of another creator (`Core.blockActions`, #1388); answers JSON. */
    @JvmStatic external fun blockActions(core: Long, block: String): String?
    /**
     * The ticket of the menu the core keeps for the row of a file browser's pane [block] at its pixel (x, y)
     * (`Core.rowMenuAt`, #1394); 0 when the pane takes none there. Nothing is sent and nothing opens.
     */
    @JvmStatic external fun rowMenuAt(core: Long, block: String, x: Float, y: Float): Long
    /**
     * Blocking: asks the pane's program for the menu of [ticket] (`Core.rowMenu`, #1394); `{"status":"ok","path":…,
     * "rows":[{title,separator,disabledReason?,copyPath?}]}`, `{"status":"none"}` or `{"status":"stale"}`, or null
     * when the core could not answer.
     */
    @JvmStatic external fun rowMenu(core: Long, ticket: Long): String?
    /** Sends the [item]th row's action of the menu [ticket] once (`Core.rowMenuRun`, #1394); false, with nothing sent, for a row below 0, a separator, a disabled row or a menu that is gone. */
    @JvmStatic external fun rowMenuRun(core: Long, ticket: Long, item: Int): Boolean
    /** Forgets the menu [ticket] (`Core.rowMenuClose`, #1394): the view dismissed it, or fell back to its tools. */
    @JvmStatic external fun rowMenuClose(core: Long, ticket: Long)
    /** Whether the menu [ticket] is still its pane's (`Core.rowMenuCurrent`, #1394): its pane, cell and session are the same, also after a `none` answer. */
    @JvmStatic external fun rowMenuCurrent(core: Long, ticket: Long): Boolean
    @JvmStatic external fun paneLink(core: Long, block: String, x: Float, y: Float): String?
    @JvmStatic external fun paneMarkLink(core: Long, block: String, x: Float, y: Float): Boolean
    @JvmStatic external fun paneUnmarkLink(core: Long, block: String)
    /**
     * The images the terminal of the pane [block] holds, in the viewer's order, as
     * `{"generation":n,"images":[{"id":…,"generation":…,"w":…,"h":…,"row":…}, …]}` (`native/src/term/Images.zig`, #1274): a
     * placement at a cell by its row of the document, also once that scrolled into the history; one made of placeholder cells
     * by where it last showed. The generation is the terminal's storage's: it changes whenever the images may have. Null
     * with no such pane.
     */
    @JvmStatic external fun paneImageList(core: Long, block: String): String?
    /** The image the pane [block]'s last frame drew over its pixel (x, y), as `{"id":…,"generation":…}`; null when none did there. */
    @JvmStatic external fun paneImageAt(core: Long, block: String, x: Float, y: Float): String?
    /**
     * One image of the pane [block] for the viewer (`native/src/term/Images.zig`): its width and height as two little-endian u32,
     * then its pixels as straight RGBA, each color beside its alpha, at most [maxSide] px on either side (0: as it is) and 32 MiB in
     * all, the ratio kept. Null when the terminal's storage holds no image of that [id] and [generation]. Blocking, and a large copy: ask
     * off the main thread.
     */
    @JvmStatic external fun paneImagePixels(core: Long, block: String, id: Long, generation: Long, maxSide: Int): ByteArray?
    @JvmStatic external fun paneSelectWord(core: Long, block: String, x: Float, y: Float)
    /** Blocking: moves one end of the selection to pane-local pixel (x, y); answers the range it left. */
    @JvmStatic external fun paneMoveSelectionHandle(core: Long, block: String, start: Boolean, x: Float, y: Float): IntArray?
    /**
     * A step of a mouse's or a trackpad's selection over the pane ([step]: 0 press, 1 drag, 2 release, 3 a row's scroll
     * while held past an edge), at pane-local pixel (x, y); [clicks] of the press choose cell, word or line. Answers bit 0:
     * the pointer made or extended the selection, bit 1 or 2: it is held past the top or the bottom. Local only.
     */
    @JvmStatic external fun panePointerSelect(core: Long, block: String, step: Int, x: Float, y: Float, clicks: Int, extend: Boolean): Int
    @JvmStatic external fun paneSelectionBounds(core: Long, block: String): IntArray?
    @JvmStatic external fun paneSelectedText(core: Long, block: String): String
    @JvmStatic external fun paneHasSelection(core: Long, block: String): Boolean
    @JvmStatic external fun paneSwaps(core: Long, block: String): Long
    /**
     * Which pane of [block] this is: the number changes when the pane of the block is made anew, also while it has
     * drawn no frame yet that a count of frames could go back by (#532). The card of a tab of another session compares
     * it between its looks (#511). 0 for a block with no pane.
     */
    @JvmStatic external fun paneGeneration(core: Long, block: String): Long
    @JvmStatic external fun paneClearSelection(core: Long, block: String)
    @JvmStatic external fun panePreedit(core: Long, block: String, text: String)
    /**
     * The blocks of sessions the core does not show that the app draws now, as
     * `{"blocks":[{"session":"session:…","block":"block:…"}]}`: the whole set, which replaces
     * the one before. The core streams each of them that its session's view draws, also while
     * it is parked, and stops the ones that left the set.
     */
    @JvmStatic external fun demandBlocks(core: Long, json: String)
    /** True once the pane of [block] holds the snapshot of its stream: its latest screen has come (#511). */
    @JvmStatic external fun paneReady(core: Long, block: String): Boolean
}

/** Callbacks from the core, invoked on a core thread. */
interface CoreListener {
    fun onState(gen: Long, full: Boolean, json: String)
    fun onPaneReport(json: String)
    fun onPaneWrite(tag: String, result: String, message: String)
    /** The last lines of a pane's text for the `paneScreen` intent [tag]; "" when they could not be read. */
    fun onPaneScreen(tag: String, text: String)
    /**
     * The shown pane [block] left its newest output for its history ([back]), or is at its newest output again or lost its
     * surface. Told on the thread that moved the pane, main among them, with the core's locks held: it must not call the core.
     */
    fun onPaneScrolled(block: String, back: Boolean) = PaneScrolls.told(this, block, back)
    /**
     * The server made, for a `newWindow` or a `newSession` intent of this phone, the tab [window] of the session
     * [session], or the session itself ([window] is then ""). [tag] is the number the intent was sent with, or -1 when
     * it had none. Told before the state that shows it (#634); a tab made for any other purpose is not told.
     */
    fun onCreated(session: String, window: String, tag: Long)
    /**
     * A link a Rex user asked this phone to open (`UrlOpen.handoff`); the `urlOpened` op answers it (#546).
     * False when the listener cannot read [json]: the core answers the request itself then.
     */
    fun onUrlOpen(json: String): Boolean
    /**
     * An action a Rex user asked this phone to perform, other than a link (`Actions.handoff`): to show one of its sessions, or
     * to open or close the keyboard of the terminal on screen (#803); the `actionPerformed` op answers it. False when the
     * listener cannot read [json]: the core answers the request itself then.
     */
    fun onAction(json: String): Boolean
    /**
     * A question a Rex action asks the person (`Prompt.read`, #657), or `{"call","ended":true}` when it ended
     * without this phone's answer; the `promptAnswered` op answers it. False when the listener cannot read [json]:
     * the core answers the server itself then.
     */
    fun onPrompt(json: String): Boolean
    /** The token the Rex server at [address] issued for this phone (its welcome): it is kept for that address. */
    fun onReconnectToken(address: String, token: String)
    /** [fix]: a one-line command that fixes the failure, for "Copy command" (from the SSH pool); "" when none.
     *  [hop]: the login of the jump host the failure was at (#887); "" when it was the remote's own. */
    fun onError(code: String, message: String, fix: String, hop: String = "")
    /**
     * Runs on a render thread, also after `VeloCore.destroy`: a render thread the core gave up may
     * still call it (#178). Use only app-wide state, never the core or this connection's state.
     * Returns a 4-byte little-endian header (`u16 width`, `i16 offsetX`) followed by A8 (`w*h`) or
     * premultiplied RGBA8888 (`w*h*4`) pixels (#352).
     */
    fun rasterizeGlyph(utf8: ByteArray, bold: Boolean, italic: Boolean, cellW: Int, cellH: Int, columns: Int): ByteArray?
}

/**
 * Where a pane's viewport jumps to over its local history. The native core has the rule (`Pane.Jump`, in this
 * order): a prompt is one the shell marked (OSC 133), and with none that way the viewport stays where it is.
 */
enum class PaneJump { PromptPrevious, PromptNext, Top, Bottom }

/** A step of a mouse's or a trackpad's selection over a pane, in the core's order (`Pane.PointerStep`). */
enum class PointerStep { Press, Drag, Release, Scroll }

/** What a pointer's step left, as the core answers it (`Pane.PointerAnswer.bits`). */
@JvmInline
value class PointerAnswer(private val bits: Int) {
    /** The pointer now down made or extended the selection; at the release, whether it did: a release without one is a click. */
    val selected: Boolean get() = bits and 1 != 0
    /** The pointer is held past the pane's top or bottom: [PointerStep.Scroll] moves the view a row and selects on. */
    val scrolls: Boolean get() = bits and 6 != 0
}

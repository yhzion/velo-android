# Velo: native Android client

Velo is an independent Android client for Rex, with layouts for phones and foldables.
It connects directly to the Rex server, without a bridge process.

## Split of responsibilities

| Layer | Language | Owns |
|---|---|---|
| `native/` → `libvelocore.so` | Zig 0.17.1 (+ C ABI of libghostty-vt 1.1.0, statically linked) | TLS (std.crypto.tls, Android system CAs), WebSocket client, Rex control/data protocol, session/window/layout/block state, events, reconnect/resume, terminal emulation, Kitty images, OpenGL ES 3 rendering, key encoding, selection/copy text, rail side rules, double-tap and shake judgement, motion sensor thread, the live caption's working dots, sidebar remote-tap, reorder, and icon rules |
| `app/` | Kotlin + Jetpack Compose | Activity, Compose screens (start screen, add by QR scan, sidebar, workspace rail, overview, menus, settings), SurfaceView hosting, forwarding touch/keyboard/IME events, persisting settings and the remotes saved on the phone (with each one's reconnect token and last session), one core per saved remote, the app's Tailscale node, glyph rasterization (Android fonts) on request |

Kotlin renders the state the core publishes and sends user intents back. Business logic runs in the
Zig core first and Kotlin acts as the Android wrapper: the rail side rules
(`native/src/input/RailSide.zig`), the rail's double-tap detector
(`native/src/input/DoubleTap.zig`), the horizontal shake detector
(`native/src/input/RailShake.zig`), and its NDK `ASensorManager` thread
(`native/src/sys/shake.zig`) live in `libvelocore.so` behind `RailNative` (`RailNative.kt`), while
Kotlin owns preferences, Compose layout, lifecycle, and haptics (`ui/RailPositionSetting.kt`,
`ui/RailTap.kt`, `ui/RailShake.kt`). Likewise, the sidebar's remote row tap and empty-row rules
(`native/src/sidebar/RemoteTap.zig`, behind `SidebarNative`), its session and remote reorder rules
(`native/src/sidebar/Reorder.zig`, behind `ReorderNative`), and its remote and This Device icon
catalog (`native/src/sidebar/RemoteIcon.zig`, behind `RemoteIconNative`) live in `libvelocore.so`,
while Kotlin owns fold state, drag gesture and layout tracking, drawables, persistence, and Compose
UI (`ui/SidebarModel.kt`, `ui/Reorder.kt`, `ui/SessionOrder.kt`, `ui/RemoteOrder.kt`,
`ui/RemoteIcons.kt`, `ui/Sidebar.kt`, `HostStore.kt`). Where a floating pane may be moved to, the
nine places it snaps to, which axes a finger has gone along in a drag and which it only wavered on (#592),
and a screen reader's step among them (`native/src/rex/FloatMove.zig`,
behind `FloatMoveNative`) are the core's too, and the core fits each move before it asks the server
(`moveLayer`); Kotlin reports the finger on the pane's handle, draws the place and plays the haptic
(`ui/PaneHandle.kt`, `ui/FloatMove.kt`, `ui/PaneArea.kt`). The same file says when a tiled pane
dragged by its handle is off its layout, how far it gives before that and where its floating box
starts under the finger (#573), and the core makes the bounds it asks the server to float the pane
at (`float` with `x` and `y`); Kotlin draws the pull and the pane's picture (`ui/FloatTear.kt`). So are how small and how large a
floating pane may get, the two lines its moving edge snaps to and a screen reader's step among its
sizes (`native/src/rex/FloatResize.zig`, behind `FloatResizeNative`), and the core fits each size
before it asks the server (`resizeLayer`); Kotlin reports the finger on the pane's corner grip and
draws the size (`ui/PaneGrip.kt`, `ui/FloatResize.kt`). The core also keeps the box it asked last
for a layer, and builds the layer's next move or resize on it until the held view is as new as the
server's answer, so that a move and a resize let go one after the other do not undo each other
(`Core.asked`). It has one such request of a layer on its way at a time and sends the next with the
answer: the server takes two that reach it together in either order. Rex protocol I/O, sensor polling, and
parsing run on core-owned Zig threads; Android-specific services such as the app's release checker
run separately in Kotlin.

The live caption's working dots are drawn by the core too (`native/src/sys/Dots.zig`, behind
`DotsNative`): on a surface Kotlin hands over, on a thread of its own with its own EGL context, so
hwui, the main thread and RenderThread are not woken while a program works (#1253). Kotlin keeps
the dots of the sidebar's rows and the overview's cards, which draw into the window
(`ui/TabMarks.kt`).

## Connection (implemented in Zig)

- Address: the server's built-in Tailscale HTTPS URL, e.g. `https://rex.example.ts.net`.
  `rex server tailscale pair` shows it as a QR code holding only the URL. The server admits
  callers by Tailscale identity. The app carries its own tailnet node (libtailscale, see
  "The phone and its remotes"), so it needs no VPN app; while that node runs, every core
  dials through it, otherwise through the system network. At app start the node is
  started first and a connection made while it starts dials only when the node runs
  (`redialOn` in `Tailnet.kt`), or when it stops starting without running, or after 10 s:
  on the system network a tailnet name may not resolve, and the row would read
  "Connection failed" for the node's first seconds. Until then the row reads "Connecting…".
- TLS: `net/TlsClient.zig`, a patched copy of `std.crypto.tls.Client` (every certificate
  that signs another must be a CA within its path length, not counting self-issued
  intermediates; the nameConstraints of every CA in the path, the trusted one included, hold
  for dNSName, iPAddress and directoryName; the server's certificate must allow TLS server
  use in extendedKeyUsage, and no presented certificate may carry an unknown critical
  extension; IP hosts get no SNI and match iPAddress names only; every length a server
  sends, in a certificate or a handshake message, is compared with the bytes that are
  there, because the release core is built ReleaseFast, without the safety checks
  upstream's parser relies on). The roots are every CA of
  `AndroidCAStore`, system and user, which the app copies as PEM into `no_backup/user-cas`
  on every start (`TrustedCas.kt`): the store leaves out the system CAs the user turned off
  and reads the updatable store of Android 14 and later, the app may not read
  `/data/misc/user/0/cacerts-added`, and Android writes DER there. When the store cannot be
  read or holds no system CA, `/system/etc/security/cacerts` stands in: the link
  `no_backup/system-cas` then points at it. The core gets both paths at once and reads them
  when it opens a connection; the copy runs on a thread of its own, and the app's first
  connect waits until it ends, so no connection reads a directory being written. A store that
  does not answer in 5 s gives way: the system directory alone stands in until the store
  answers, and its CAs then replace the stand-in for later connections. SNI and hostname
  verification on.
- WebSocket (RFC 6455) client in Zig: HTTP/1.1 upgrade, masked client frames,
  text/binary/ping/pong/close, fragmentation, no compression.
- Control: `wss://rex.example.ts.net/api/control`, subprotocol `rex.control.v1`, one JSON object per
  text message. Hello (< 512 bytes): `{"type":"hello","api_revision":48,"client":{"kind":
  "app","platform":"other","name":"Velo","version":"…"}}` plus `reconnect_token` when
  resuming. First request `session.bootstrap` with `event_scope:"all"` and
  `data_tickets:[{creator_name:"com.superlogical.terminal",data_ref_id:"terminal",
  subprotocol:"rex.data.terminal.v1"}]`.
- Data: `wss://rex.example.ts.net/api/data`, subprotocol `rex.data.terminal.v1`. HELLO `0x01`+16 ticket
  bytes (base64url, no padding). WELCOME 32 bytes: `0x81`, 16-byte token, 3 zero bytes,
  u32 LE resume ms, u64 LE nonzero nonce. REJECT `0x82`+reason. RESUME `0x02`+token+u64 LE
  consumed byte count.
- Stream: Ghostty snapshot, then program output with Rex APCs
  `ESC _ rex1;<nonce>;<json> ESC \` (`resize`, `theme`, `child_exited`). APCs with another
  nonce are program output.
- Full protocol reference: `GET https://rex.example.ts.net/llms.txt`, which describes the server's own API revision
  (31 on Rex Server 1.0.1, 57 on 1.1.0-preview.1). Velo announces 48 (`protocol.api_revision`) and the connection runs at
  the lower of the two ([native-core.md](native-core.md#the-announced-control-api-revision-626)).
- Move to Session uses [`session.transfer_window`](https://www.superlogical.com/rex/docs/reference/api#sessiontransfer_window), first shipped in [server preview.24](https://dl.superlogical.com/public/changelog/server/0.1.0-preview.24.json). It requires **negotiated** revision 22; a newer server still refuses it on a revision-21 connection.

## JNI contract

One Kotlin class `io.github.yhzion.velo.core.VeloCore` with `@JvmStatic external` methods.
Handles are opaque `Long`s. Every call returns quickly; work happens on core threads.

### Kotlin → core

| Method | Meaning |
|---|---|
| `start(listener: CoreListener, caDirs: Array<String>, fontScaleDp: Float): Long` | Create the core. |
| `connect(core, url: String, reconnectToken: String?)` | Pair/connect to a server URL. |
| `disconnect(core)` / `destroy(core)` | |
| `selectSession(core, sessionId: String, openWaiting: Boolean)` | Show a session. The core is attached to every session of the server, as Rex for Mac is (`session.bootstrap` names them all on a reconnect; a session that appears is attached, one that is destroyed is forgotten), so this sends no `session.detach` and no `session.attach`: the panes of the session shown before go (their blocks are given up with `session.disown_block`, so that none passes to this device, with its size, when its owner leaves), and the new one starts from the view the core followed it with. With `openWaiting`, a switch the person made, the first tab in tab order with a pane that waits for them (reported state `blocked`) is opened with `session.focus_window`, unless the active tab has one. That is decided once, as soon as the tabs and their reports are known, and dropped when the person names a tab or uses a pane first. Called before the first `connect`, it names the session the connection shows, so the server does not pick one (the app does this with the remote's saved session: a shown terminal is taken and sized). |
| `command(core, json: String)` | User intent as JSON, e.g. `{"op":"split","block":"…","dir":"right"}`, `{"op":"float","block":"…"}` (with `"x":0.3,"y":0.1` the pane floats at that place of the tab, at the usual floating size, fitted inside; #573), `{"op":"zoom",…}`, `{"op":"close",…}`, `{"op":"focus",…}`, `{"op":"newWindow"}`, `{"op":"selectWindow","window":"…"}`, `{"op":"sendText","block":"…","text":"…"}`, `{"op":"moveLayer","layer":"…","x":0.1,"y":0.2}` (a floating layer goes to that place of the tab with its size kept, fitted so that the whole box stays inside; #567), `{"op":"resizeLayer","layer":"…","w":0.5,"h":0.4}` (a floating layer gets that size at the place it has, fitted so that the box ends inside the tab; #571). The core maps intents to Rex methods. Two ops report what happened to a pane: `{"op":"fit","block":"…"}` (its surface size has settled, or a pinch on it ended: the terminal is fitted to the pane again) and `{"op":"touch","block":"…"}` (a finger went down on it: the terminal follows this device). Ops that name a session act on any session of the server: `{"op":"newWindow","session":"…"}` and `{"op":"selectWindow","session":"…","window":"…"}` select that session first when it is not the selected one (the state then names the picked tab the active one at once, before the server's view does); `{"op":"closeWindow","session":"…","window":"…"}`, `{"op":"closeSession","session":"…"}`, `{"op":"renameSession","session":"…","label":"…"}`, `{"op":"renameWindow","session":"…","window":"…","label":"…"}`, `{"op":"moveWindow","session":"…","window":"…","before":"…"}` and `{"op":"moveSession","session":"…","before":"…"}` select nothing (an empty label restores the server's name; omitting `before` moves to the end). A close whose target is already gone reports no error. `{"op":"park"}` parks the core: no session selected, and no panes or streams but those of demanded blocks (`demandBlocks`), until `selectSession`, `resumeSession` or an op that selects one; every attachment stays, and every session is followed, so the state goes on listing their `tabs`. `{"op":"fence","prefix":"…"}` (debug builds, before `connect`; it replaces the prefix, and no prefix or `""` is no fence) leaves the core only the sessions whose label starts with the prefix and the ones it created itself: no other session is in the state, nothing attaches or follows one, `selectSession` and ops that name one do nothing, and no request names one, also not a session made later or renamed out of the prefix. With a fence the session named by `selectSession` before `connect` is attached once the session list has arrived, if it is one of them. |
| `demandBlocks(core, json: String)` | The blocks of sessions the core does not show that the app draws now (the cards of other sessions in the overview and the window wheel), as `{"blocks":[{"session":"session:…","block":"block:…"}]}`: the whole set, which replaces the one before. Each terminal block of it that the followed view of its session draws gets a pane and a data stream, whose `data.connect` names the block's own session; a parked core streams them too. A block that left the set stops, and so does one that leaves its session's view while still in the set. Such a pane is looked at only: `panePreview` draws it, nothing is taken or sized for it, no input goes to it, and it is not in the state's `blocks` (its tab's entry in `sessions[].tabs` describes it). A block of the shown session is a pane already: naming it opens no second stream and leaving it out stops none. Showing the session of a demanded block keeps its stream, and so does leaving a session whose block is demanded. The set outlives the control connection. |
| `key(core, block: String, keyCode: Int, metaState: Int, unicode: Int, action: Int)` | Android key event; the core encodes it (libghostty-vt key encoder) and writes to the terminal. `keyCode` is 0 for a character typed without a key, as the soft keyboard types all but letters and digits: the core finds the key. `unicode` is what the key types with `metaState` as it is, 0 for nothing. AltGr is the right Alt bit of `metaState`, without the left one, together with a character in `unicode`. |
| `sendText(core, block: String, text: String): Boolean` | Text typed into the pane's terminal, as the `sendText` intent does. True if queued locally, not an acknowledgement from the remote. |
| `paste(core, block: String, text: String, confirmed: Boolean): Boolean` | Queues a paste under the same live-mode and confirmation checks as the `paste` intent. A refusal returns false. |
| `paneSurface(core, block: String, surface: Surface?, widthPx: Int, heightPx: Int)` | Attach/detach the render surface for a pane. `null` detaches. The first surface of a pane takes its terminal for this device and fits the terminal to the pane; a later one only replaces the surface (send `fit` once the size has settled). |
| `paneScale(core, block: String, scale: Float, live: Boolean)` | Pinch zoom. Local while the pinch lasts; `fit` after it ends resizes the terminal. `live` while the pinch still changes the scale: the pane keeps the glyphs it has and stretches them to the cells. A scale that is not live (the pinch's end sends its last scale again so, and a text size command is one) draws them again at that size, once. The app keeps a pane's scale by its block also while its tab or session is not shown, and sends it again just before the pane's next surface, then asks for one fit at that scale, so a pane remade after its session was away comes back at its size. |
| `panePan(core, block: String, dxPx: Float, dyPx: Float, xPx: Float, yPx: Float)` | A finger drag pans an oversized grid, then scrolls history. A live TUI receives wheel events at the touched cell if it tracks the mouse, or cursor keys if it enables alternate scroll. |
| `panePreview(core, block: String, surface: Surface?, widthPx: Int, heightPx: Int)` | `paneSurface` for a preview (the tab overview): the surface draws the pane exactly as a shown pane's surface does, but the pane is not shown. Nothing is taken and no size is asked for, also not by `fit`, `touch`, a setting or typed input for that block (typed input is still written to the terminal). `null` detaches, as `paneSurface` does. A pane has one surface: `paneSurface` or `panePreview` with the `Surface` it already draws to switches between shown and preview in place (the renderer and its EGL surface stay). `paneSurface` on a preview shows the pane as a first surface does: it takes the terminal unless this device has it and asks for the fit unless it asked for that size last. |
| `paneResume(core, block: String, surface: Surface?, widthPx: Int, heightPx: Int)` | `paneSurface` for a pane that is back where it was shown before: its preview ended on the tab the overview was opened from (cancelled, reversed, or that tab's own card tapped), or its surface is back after `paneSuspend` (the app is on the screen again, or what covered the panes is gone). That is no use of the terminal: nothing is taken, also not from a client that took it meanwhile, and a size is asked for only when the pane's fit changed. A pane that was not shown before is shown as `paneSurface` shows it. |
| `paneSuspend(core, block: String)` | Detach the pane's surface because the app left the screen (the screen went off, another app came to the front). `PaneSurfaceView.surfaceDestroyed` calls it instead of `paneSurface(null)` when the activity is stopped or its window is hidden, and the next surface is attached with `paneResume`: unlocking the phone takes no terminal from the desktop. A shown pane's view calls it too when it goes away because the app's own sidebar or screen covers the workspace (`PaneCover` in `ui/PaneCover.kt`), and the pane's next view attaches with `paneResume`: opening and closing the compact sidebar or Settings takes no terminal either. |
| `paneTouch(core, block: String, action: Int, x: Float, y: Float)` | Selection gestures. |
| `panePointerSelect(core, block: String, step: Int, x: Float, y: Float, clicks: Int, extend: Boolean): Int` | A mouse's or a trackpad's selection, a step at a time (0 press, 1 drag, 2 release, 3 a row's scroll while held past the top or the bottom). The press's clicks choose a cell, a word or a line, and `extend` (Shift) moves the selection's end to the press. Answers bit 0: the pointer made or extended the selection (a release without it is a click); bit 1 or 2: it is held past the top or the bottom. Local: the program gets nothing, also one that tracks the mouse. |
| `paneCopy(core, block: String): String` | Selected text (or screen text). |
| `paneBracketedPaste(core, block: String): Boolean` | Whether a paste into the pane would be framed as a bracketed paste: its terminal has the mode on. The pane menu's Paste asks before it pastes a text with a line break or a control character into a pane without it (`pasteQuestion`). The `{"op":"paste",…}` command reads the mode again when it runs and reports `paste_needs_confirm` for an unconfirmed text that needs the question. False when the pane is unavailable, so such a paste is asked about, never framed unseen. |
| `paneHasSelection(core, block: String): Boolean` | Whether the pane has a selection, which `paneCopy` then copies. A long press on such a pane opens the pane menu without the touch-down that would replace the selection; a move after the press sends it and starts a new selection. A tap on such a pane clears the selection (`paneClearSelection`); a tap on a pane without one sends nothing. |
| `paneSwaps(core, block: String): Long` | How many frames the pane's surfaces have taken: the render thread counts each swap of a frame that drew something new (`Pane.swaps`). The same number again is the same picture on the surface, so the overview draws a preview's last still again instead of copying the surface (`ui/PaneStill.kt`). 0 for no such pane. |
| `paneClearSelection(core, block: String)` | Ends the pane's selection: `paneCopy` copies the screen again. |
| `forwardOpen(core, block: String, host: String, port: Int): String` | Blocking, on an app thread: forwards `host`:`port` of the remote, which a link in the terminal `block` names, to the phone (see "Port forwards"). Answers `{"status":"ok","port":N}` for the phone's `127.0.0.1:N`, or `{"status":"error","code","message"?}` (`too_old` for a server without tunnel blocks, `OtherHost` when the pane runs on another host of the server and Rex made no tunnel there). The port is one of the machine the pane runs on. A forward of the same host and port of the same machine is used again, at once. A new one waits until the link's server said which one it is, or that it does not say, so that the forward names it from its first state (#1421). A server that gives no such word in ten seconds is taken on that link as one that does not say, and a later answer is dropped. One that still waits when the app destroys its connection is not made. |
| `forwardRequested(core, block: String, rexHost: String, host: String, port: Int): String` | `forwardOpen` for a link Rex was asked to open: `block` is the shown pane it goes through, and the port is one of `rexHost`, the server's record of the machine the asking pane runs on, or `""` for the server's own (#1330). |
| `forwardRestore(core, ticket: Long, server: String, rexHost: String, host: String, port: Int, localPort: Int): String` | Blocking: makes a forward the person chose to restore again (#1421). It names no pane. The phone listens on `localPort` or not at all: `port_taken` when that port is in use, `other_port` when the same forward runs on another port of the phone. The link must be to the server whose `host_id` is `server`, else `NotConnected`. `ticket` must be allowed (`forwardRestorable`), else `Canceled`; it is used up. On a link that was not swept yet it does what `forwardSweep` does first. Answers as `forwardOpen`, with the new forward's `id`, after the state that lists the forward; one that runs there already is answered without it. A new one whose answer cannot be handed to the app is ended again. One that is left of another server takes no part: it gives its place to the new one. |
| `forwardRestorable(core, ticket: Long, on: Boolean)` | Allows the one `forwardRestore` that has `ticket`, on the link there is now, or no more. The app gives each try a new number, so taking one back leaves every other try as it is. A link that ends takes back all of them. One that waits for the server's answer when its ticket is taken back ends at once as `Canceled`: it relays nothing and gives the phone's port back. The server can answer after that with a tunnel it made. The core then asks for the session's blocks and closes that tunnel when the list names it as this client's, or names no owner of it. When the answer is there already as the ticket is taken back, the core closes the tunnel at once. In both cases one that another client may have taken is left to the next sweep. |
| `forwardClose(core, id: String)` | Blocking: ends the forward that the state calls `id`, its connections, and its tunnel block. |
| `forwardSweep(core): Boolean` | Blocking: closes the tunnel blocks in the sessions whose `last_owner` is this client and that are no forward of this core: the forwards of an app that was stopped. False when the core could not look. |

### Core → Kotlin (`CoreListener`, called on a core thread; Kotlin posts to main)

| Callback | Meaning |
|---|---|
| `onState(json: String)` | Whole UI model after each change: connection status, server label and account, sessions, selected session, windows (label, icon hint, program glyph, layout tree with block ids, zoom, floating layers: each floating pane's box, its layer's id and, for a layer with a split, the layer's own box and its layout tree, whose dividers the app drags as a tiled split's), focused block, and per block its title, foreground program, program glyph, working directory and reported activity. Every session carries its `tabs`, also the ones that are not selected: `[{id, label, icon?, glyph, panes, active, minimized, block, title, program, cwd, activity, attention, others?, otherGlyphs?}]` in the session's window order, where `block` is the tab's lead block (focused, else first; left out for a tab without panes) and the fields after it describe that block. `panes` does not count minimized panes; `minimized` (also in each entry of `windows`) is true when the tab has at least one, so a tab is one shell and nothing else only when `panes` is 1 and `minimized` is false. A tab of a session that is not selected also carries `layout`, `zoomed`, `floating` and `floatingLayouts`, in the shapes of an entry of `windows`: what the app draws its card from. `tabs` is left out while the session's windows are not known (before the first answer, after a failed read); `[]` means the session has no tabs. A parked core, which selects no session, lists the tabs of every one. `session`, `windows`, `window`, `focused` and `blocks` describe the selected session only and agree with its `tabs`. `forwards` lists the port forwards, `[{id, host, port, localPort, connections, callbackHost?, rexHost?, gone?, server?}]`, where no two forwards of the process have the same `id`, with the other scalars (`status`, `session`, …): a forward that changes sends that group again. When the selected session is destroyed the core selects the next one in the list, else the previous, else none. Kotlin renders it with Compose. |
| `onPaneScrolled(block: String, back: Boolean)` | A shown pane left its live screen for its history, or is back or lost its surface. The button to the newest output shows meanwhile (`ui/PaneScrollButton.kt`). Told on the thread that moved the pane, which may be the main one, with the core's locks held: the app notes it and does not call the core. |
| `onReconnectToken(token: String)` | Persist for next launch. |
| `onError(code: String, message: String, fix: String)` | User-visible error. `fix` is a one-line command that fixes it, for the user to copy (from the SSH pool), or "". |
| `rasterizeGlyph(utf8: ByteArray, bold: Boolean, italic: Boolean, cellW: Int, cellH: Int, columns: Int): ByteArray?` | A bitmap for the atlas: a 4-byte little-endian header (u16 width, i16 offset from the cell's left edge, for an italic glyph's overhang) and then RGBA or A8 pixels; null if the font has no glyph. Called only on atlas misses. |

Box-drawing and block elements (U+2500–U+259F), the sextants (U+1FB00–U+1FB3B) and the octants
(U+1CD00–U+1CDE5 and eight more elsewhere) are drawn by the core as geometry, edge to edge,
never from fonts.

### Program icons

[Interface › Toolbar › Customize tabs › Tab icons](settings-design.md#program-icons) controls
how the phone colours the icons. The core still identifies the program independently.

Each session tab, selected window and block (including a minimized terminal) carries
`glyph`, a program catalog ID or JSON `null`. Both views of a tab use the same lead.
The optional `icon` string still names the program as reported. A terminal running
`nvim` publishes `"icon":"nvim","glyph":"neovim"`. A recognized entry script can
give `node` a more specific glyph without changing its name.

The root program report takes precedence, then the window hint, then the recognized
agent or foreground process. When only a child reports, a recognized agent in the
window or process keeps its identity. An unknown explicit hint has a null glyph.
A block uses its own process and reports, independently of the window hint.

[ProgramGlyph.zig](../native/src/rex/ProgramGlyph.zig) looks up the longest complete
slash-delimited suffix in the [generated index](../native/src/rex/ProgramGlyphs.zig).
Matching folds ASCII A–Z, accepts either path separator, strips a login dash and
`.exe`, and preserves internal spaces. The first catalog entry owns a tie. For
example, command `tart` selects `shell-container`, while the catalog still contains
the separate `tart` ID. The core reads the foreground process, or the child when
there is no foreground process. It checks `invoked_path`, `argv0`, the program name,
`path` and `script` while parsing the reply. Node defers to a specific tool. Only
the resolved ID is retained for display. This adds no server request or path to
the state. Agent classification, notification policy and reply handling are independent.

A split tab outside the selected session carries `otherGlyphs` beside `others` in
layout order, excluding the lead. The arrays keep the same length and positions.
For example, `["gh",null,"docker-compose"]` can have `["github",null,"docker"]`.
A path alone can identify a glyph even when the corresponding name is null.
Both arrays are omitted on single panes and tabs of the selected session, where
the app reads `windows` and `blocks`. A parked core has no selected session.
Snapshots and changed groups use the same representation. A change confined to
a script can update the group even when the process name is unchanged.

## The phone and its remotes

- **This Device** is the phone: the app's own Tailscale node (`Tailnet.kt`,
  `native/src/sys/tailnet.zig`), one per process, with its login kept in the app's files.
  The sidebar shows the configurable node name (`Settings.tailnetName`, falling back to
  “This Device” only when blank) above the remote list, with its address and state.
  Tap it or open Settings › Remote Hosts › This device › Tailscale to rename the node,
  pick its **Sidebar icon** (`Settings.deviceIcon`, parsed by
  `native/src/sidebar/RemoteIcon.zig`, default Phone), or change on/off, login and logout controls.
- **Remotes** are the computers that run Rex. The list (`{id, label, url, icon}`) lives on the
  phone only (`HostStore`, private SharedPreferences), in saved order, which **Move Up**,
  **Move Down** and the sidebar's drag change (`HostStore.moveRemote`; `HostStore.setRemoteIcon`
  sets a row's icon), with each remote's reconnect token
  and last session stored by URL. No server's `hosts.list` is read or written, and
  nothing a server does adds or removes a row.
- **Found on tailnet**: while the node runs it probes its online peers (`GET /llms.txt`
  names Rex) and lists the servers that are not saved; one tap saves one.
- **One core per saved remote** (`RemoteConnections`, `HostConnection`), all connected at
  once. A remote that is off stays as a dimmed row and connects when it comes back: the
  core retries by itself. One remote is active and drawn, even if it goes offline.
  The four most recently active connected remotes show their sessions. Other connected
  remotes show none (`park`): their panes and streams go, and they keep the control link,
  the attachment to every session and the tabs of every session in their state. A card of
  such a remote's tab that is on screen still streams (`wantStreams`, `demandBlocks`). A core without a stream slot starts parked. On
  promotion the app sends `resumeSession` with the last saved session, if any. The core
  checks its current session list and shows the saved session if present, otherwise the
  first one; no attach is sent for a session that is attached already.
- **One client per server.** The cores belong to the process (`VeloApplication`,
  `PerProcess`), not to the activity: starting the activity again or recreating it never
  makes a second connection. Removing the task ends them.
- **Session selection:** a connection requests the session saved for its remote. A debug
  connection with a test prefix starts without attaching any session; it checks the server's
  list and attaches only the sessions matching its prefix and the ones it created itself.

[Interface](settings-design.md#interface) controls UI size and app color scheme under Appearance
and pane padding under Panes. Auto follows Android. Light and Dark override it.
The workspace theme supplies the input pane outline. A focus change moves the outline
without changing the app appearance or terminal palette.
The server supplies each pane's terminal palette. [Terminal › Colors](settings-design.md#colors)
controls text contrast and bold rendering. Fonts and line height belong to Terminal › Typography.

**Pane menu → Compose…** pins a draft to the original host, session and focused pane. Send
types text without adding Enter. It accepts several documents or images, each up to 8 MiB, from
Android's document picker. The core uploads the files one after another, each through
`com.superlogical.terminal.upload_begin` and the `rex.data.bytes.v1` stream, and writes any
draft text after the last file. The server pastes each file's path, followed by a space, into
the pane once that file has arrived. These operations are not atomic: after an error,
check the pane before opening another draft. No write or upload is automatically retried.
An error that the core or the app reports before the first write leaves the draft editable,
to send again. After any other error the draft stays read-only. A draft whose pane changed
or disconnected can be copied to the clipboard. A failed upload stops the send: the files
already sent leave the draft, and the draft names the file that failed.
Each attachment has its own row with its name and Remove. `Attach…` opens the image or file
picker and adds the chosen file after the others.
Only a confirmed send replaces the Send button with a check mark. The dialog then closes.
Closing a draft that holds text or an attachment asks first, with `Keep` and `Discard`.
The key bar groups the saved keys into Modifiers, Editing and Navigation without changing
the stored key names.

**Paste** in the long-press toolbar and in the pane menu sends a clipboard file instead of
text when the clip's first item is a `content:` URI with no text. Any such clip is sent as a
file, even one whose type is `text/*`. The file goes through the
same upload as Compose's attachment (`com.superlogical.terminal.upload_begin`,
`rex.data.bytes.v1`), up to 8 MiB, and the server types its path into the pane without Enter.
It uses the provider's display name when usable, or `clipboard-yyyyMMdd-HHmmss.<ext>`
(omitting the extension when the MIME type maps to none). Only the clip's first item is sent.
The file goes to the focused pane: a Paste from another pane's menu focuses that pane first,
and gives up when the core has not shown it focused within 2 seconds. A focus, tab or
connection change during the read refuses the send, and a read that takes over 60 seconds
ends with an error. A toast shows while the upload runs, and failures appear in the
connection's error notice. An image that the keyboard inserts (#160), for example from Gboard's
clipboard strip, goes the same way: the editor declares `image/*` and common image types in
`EditorInfo.contentMimeTypes`, takes `commitContent`, and holds the read grant until the read ends.
A refused insert answers `false`, so the keyboard may show its own message beside the error notice.

## Port forwards

A tap on a link to the remote's own loopback (`localhost`, `127.0.0.1`, `[::1]`, `0.0.0.0`,
`*.localhost`; `ui/LocalForwards.kt`) opens it in the phone's browser through the remote's Rex connection:

1. The core makes a `com.superlogical.tunnel.dial` block in the selected session
   (`session.new_block`, `{host, port, client_address}`; for a pane on another host of the server
   also that `host` record beside the options, so that the other machine dials) and listens on the phone's
   `127.0.0.1:<the same port>`, or on a free port when that one is taken or below 1024.
   The same port keeps the page's origin, and the cookies and OAuth callbacks tied to it.
2. The app opens the link with its port changed to the one the phone listens on.
3. Each connection the phone accepts gets its own stream: `data.connect` with
   `data_ref_id` `conn:<random>` and `rex.data.bytes.v1`, then `native/src/rex/Tunnel.zig`
   relays it both ways. An empty message is a half-close; a stream closed before both
   halves ended, with any code, resets the other side.

A forward belongs to a machine and a target (#1330): port 3000 of the server and port 3000 of another host
of it are two forwards, with two questions, and the lists call the second one "on another machine". A server
below API revision 48 does not name a pane's host, so there the server's own machine is still dialed.

Only the block's owner may open its streams (the server closes another client's with 4006),
and `data.connect` needs the block's session attached (`session.attach`; `attach_all` is
not enough). A forward takes its block back (`session.own_block`, after `session.attach`
when its session is not one the core is attached to) before its next stream when the link
was lost, its session was detached (a fence), or a stream was refused as not the owner's.

Each host lists its forwards under [Settings › Remote Hosts › Saved](settings-design.md#saved).
Use Stop forwarding on the selected host to end a forward. One whose block or session is gone on the remote (a stream answered
`not_found`) is made again by the next tap on its link, on the same port: the phone's
listener sets `SO_REUSEADDR`, not `SO_REUSEPORT`, so connections in TIME_WAIT do not keep
the port, while another listener still does. While one runs, the background service keeps the process (and its relays)
alive with the browser in front. A core that goes closes its forwards' blocks first: a
control link closed normally ends the client on the server. A process that is killed
leaves them, and `forwardSweep`, which the app runs once on each link,
closes them when the client comes back with its reconnect token.

Each forward in the state names the server it is of (`server`), by the `host_id` that server reports. It does so from
the first state on: no forward is made before its link's server answered that question or let ten seconds pass, but for
a sign-in's, which is never kept. Another server can answer at the same address on a later link. The forwards
of the last one stay listed by the name of their own server, and say that they stopped working (`gone`) once the new one
refuses a stream of theirs: it has no such block. A forward of a server that does not say its `host_id` names none.
The app ends a forward by its `id` and not by its tunnel block, as the blocks of two servers can have the same id.

A forward ends with the process. The person can turn on **Restore automatically** for it (#1421): it ends all the
same, and the app makes a new one on the same port of the phone when it can. `core/SavedForwards.kt` keeps its machine,
host, port and phone port for the server the forward names, not for an address. So whichever saved address reaches the
server finds it, and another server that answers at the address does not. A forward that names no server cannot be kept,
nor can one whose server is no more the last one that any saved remote reached: the list goes then. One port of the
phone is kept for one forward of a server: the one chosen last. **Connect** after **Disconnect** asks an address again
which server it reaches, so `HostStore` keeps the last one apart (`lastServer:<id>`) until an answer comes.

`ForwardRestorer` asks for it with `forwardRestore` when a link's own sweep is over, the server said its `host_id`
and it has a session, and when the state says that the forward's block is `gone`. The core learns that only from a
refused stream, so connections are reset from the loss until the new tunnel is there. A forward is made at most four
times: at once, then 2, 10 and 30 seconds after a failure. The next connection, the person, or a loss after a minute of
running starts the count again. A server whose last session closes and that gets another one does not: until then no
try starts, and the count goes on after it. The tunnel goes in the selected session, or in the first one for a parked core. The
background service stays while a forward is being made again, and its line says so while none is open.

Stopping a forward or turning its switch off forgets it on the server it names, in whichever address's row, and also
when that address is disconnected or reaches another server by then. One that was made again since the person was asked
ends as well (`ForwardInfo.isNow`). Every connection to that server hears of it before the change is
written: a try that waits is dropped, and the ticket of one on its way is taken back. The change is written before the
tap is done, and the person is told when it could not be. A sign-in's temporary forward is never kept.

## Terminal size

A terminal has one size for every client. The device that connected or was used last
decides it: the core takes a terminal (`session.own_block`, mode `take`) when its pane is
first shown on the phone and when the user touches the pane or types into it, and asks
for the columns and rows that fit the pane at its text size
(`com.superlogical.terminal.resize`). The app only reports: a pane's surface, a size that
has settled or a pinch that ended (`fit`), a finger down (`touch`). The rules are in
`native/src/rex/SizeRules.zig` and `docs/native-core.md`. While another client has the
terminal, the phone draws that client's grid and the next touch takes it back. A pane
attached as a preview (the tab overview) takes and asks nothing. Looking is not using: a
pane that comes back as it was, after the overview, after the app left the screen, or
after the app's own sidebar or screen covered the workspace, takes nothing and asks for a
size only when its fit changed.

When the overview is closed, a confirmed tab switch updates both tabs' surface roles
from the same selection in one composition. A local pick awaiting confirmation remains
a preview: moving a card into view alone does not grant it ownership of the terminal.

## Design

The workspace has a backdrop in the app's appearance (black in Dark), rounded pane cards, and a vertical rail (`WorkspaceRail` in
`ui/Rail.kt`) placed at the right edge by default or at the left edge according to
[Interface › Toolbar › Rail position](settings-design.md#toolbar) (Left, Right or Dynamic). Per-pane
actions are available from the “…” button and from the pane's long-press menu. See [Design tokens](design-tokens.md).

`WorkspaceRow` (`ui/Workspace.kt`) lays the row out left to right in any layout direction (its
children keep their own direction), so Left and Right stay physical screen edges. With a right rail
the slots sit in order: pane area, rail (sidebar closed); sidebar, rail (`SidebarPlace.Covers`); or
sidebar, pane area, rail (`SidebarPlace.Beside`). With a left rail the order is: rail, pane area
(closed); rail, sidebar (`Covers`); or rail, sidebar, pane area (`Beside`), so the sidebar opens
next to the rail in both modes. The rail, sidebar, and pane column are each a traversal group read
in row order. `WorkspaceRow` composes the rail in one place and only repositions it on a flip,
keeping rail state and an active window-wheel hold intact while leaving the pane area's width
unchanged. In Dynamic mode, the active switch action decided by `native/src/input/RailSide.zig`
moves the rail (with a `Feel.Confirm` haptic when haptics are on): double-tapping the free
`RailScrubber` strip (`native/src/input/DoubleTap.zig`, which is told every pointer change passively
in `PointerEventPass.Initial` and decides which finger is followed), long-pressing the rail's
sidebar button (`rail-sidebar`), or a horizontal wrist shake (`native/src/input/RailShake.zig` on the
`velo-shake` NDK sensor thread in `native/src/sys/shake.zig`). The sensor is on while the workspace
is resumed and the settings are closed. A shake is dropped while a workspace overlay is open, the
window has lost focus, a finger holds the window wheel or pinches the overview, or any finger is
down on the workspace's window, its system bars, cut-out and outer margin included (an observer
outside the insets and the margin sees it). A finger on the soft keyboard is not seen: the keyboard
is a window of its own. A long press is dropped while the wheel is held or the overview pinched.
`AppController` asks which sensor the device has on a thread of its own at start-up, and until the
answer comes the core counts a sensor as present. The command palette also exposes **Move Rail to
Left** or **Move Rail to Right** (only the move to the other side), which keeps a covering sidebar
open.

The tab overview (`ui/Overview.kt`, `ui/OverviewMotion.kt`) is not a second rendering. The
pane area holds every tab of the session, each in one container; a pane keeps its own
full-size `SurfaceView` and the container is moved and scaled as a whole (a Compose
`graphicsLayer`, which the compositor applies to the surfaces under it). One number,
progress, runs from 0 (the selected tab fills the pane area) to 1 (the tabs stand in a row
of cards); three fingers moved up or down, a pinch that goes on below the smallest text
size, the rail button and the palette all change only that number. Only the tab that fills
the pane area has shown panes; every other pane, and every pane while the overview is open
at all, is attached with `panePreview`, on the same `Surface`, so nothing is taken, sized
or drawn anew. Back on the tab the overview was opened from, the panes that were shown
there are shown again with `paneResume` (`ReturnMark` in `ui/OverviewMotion.kt` decides, per
connection, session, tab and block, once): a terminal another client holds stays that
client's until the pane is touched. The selected tab and two tabs on each side of the one in view keep surfaces;
a tab farther away is a plain card until it comes near. While the row moves (a finger or a
throw changes its scroll), every preview pane is a still (`ui/PaneStill.kt`): its surface is
copied with `PixelCopy` into a picture that the window draws, one pane per frame, and the
surface's own layer is hidden. A pane that has taken no frame since its last still
(`paneSwaps`) is drawn from that still again, without a copy. The surface stays, attached to the view and not to its
visibility (API 34 and later), and so does the core's renderer: at rest the layer shows again
with the core's last frame. SurfaceFlinger then moves and composes the window alone; with more
than two cards' layers moving it composed most frames on the GPU (see [Measuring](perf.md)).
Before API 34 the cards move live. The pane area takes every gesture of
two or more fingers before a pane sees it, and every finger while the overview is open.

Dragging the rail's free strip (`ui/RailScrubber.kt`) turns the same tab cards on the
window-wheel drum (`DrumSpec` in `ui/OverviewMotion.kt`, drawn by `ui/Overview.kt`). With a right
rail the cards shift toward the right edge and each tab's name stands to its card's left, aligned
to the screen's right (`AbsoluteAlignment.CenterRight`). With a left rail (`DrumSpec.railOnLeft`)
the drum mirrors across the pane area's horizontal middle: the cards shift toward the left edge and
each name stands to its card's right, aligned to the screen's left (`AbsoluteAlignment.CenterLeft`),
keeping names clear of the thumb on the rail.

The sidebar (`ui/Sidebar.kt`) follows Rex for Mac: a toolbar (hide sidebar, a dock pin where the
window can dock it beside the panes, on the unfolded Fold upright, matching the palette's Dock and
Undock commands, plus Activity, command palette, and Settings), This Device, one collapsible block
per saved remote (its row, its sessions, and each session's tab rows), servers found on the
tailnet, **Add Remote…**, and a **Filter** field at the bottom.

- **Remote row tap and empty row** (`native/src/sidebar/RemoteTap.zig`, `SidebarNative`): tapping a
  remote's row folds or unfolds what is listed under it whenever the remote is connected or still
  lists sessions, and selects the remote otherwise or when an SSH login waits for an answer; the
  removed active remote takes no tap. Under an unfolded connected remote with no sessions and an
  empty filter, a **New Session** button appears (while filtering hides all sessions, it shows
  "No matching tab").
- **Reordering sessions and remotes** (`native/src/sidebar/Reorder.zig`, `ReorderNative`): each
  session header's `…` menu and each remote row's `…` menu (also Settings › Remote Hosts › Saved and
  screen-reader custom actions) offer **Move Up** and **Move Down** (greyed out at the ends; a
  session's need its remote connected, a remote's work offline too); when Activity and the filter
  are off and the group has at least two rows (and the remote is connected, for sessions), a
  long-press drag lifts a row and shows its siblings folded (a session's tabs, or every remote's
  sessions) without changing their saved fold states, auto-scrolls near the list's top or Filter
  band, and drops it in the chosen slot. Moving a session sends `session.move` (`moveSession`) in
  the server's order; moving a remote updates `HostStore` on the phone only and immediately updates
  streaming rank (`RemoteConnections.move`). After Move Up or Move Down from a menu or a screen
  reader, the list scrolls the moved row into view only when it is outside the view (`keepInView`)
  and keeps the screen reader's focus on it; a drag does not use this rule.
- **Icons** (`native/src/sidebar/RemoteIcon.zig`, `RemoteIconNative`): each remote's `…` menu (in
  the sidebar and Settings › Remote Hosts › Saved) has **Change Icon…** to pick from the 12 icons (default
  Laptop, stored in `Remote.icon`); This Device's icon (default Phone, stored in
  `Settings.deviceIcon`) is picked from **Sidebar icon** on the Tailscale page. The core also gives
  the picker's grid (`gridRows`, `gridColumns`, `gridPlace`), so a screen reader hears 3 rows of 4
  columns and each icon's row and column.

Activity lists every remote's reporting tabs whose program state is not idle, grouped by priority.
The palette filters as you type and Enter runs the first match. A row matches when it holds every typed word,
ignoring case and order; rows that hold the query as typed come first.

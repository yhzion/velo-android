# Velo

An unofficial Android client for the sessions on your Rex server.

<p align="center">
  <picture>
    <source media="(prefers-reduced-motion: reduce)" srcset="docs/media/social-preview.png">
    <img src="docs/media/hero-pinch.gif" width="680" alt="Velo on an unfolded Galaxy Z Fold: the source of a small Node maze game on the left, the game running on the right. In the animation, the finished source prints into an empty pane and a new pane on the right runs it. Two circles mark touch points: they spread fast and the game fills the screen, then pinch in fast and the split returns. The GIF cuts 6 seconds of a 16-second take; the source printout plays at 2x.">
  </picture>
</p>

**Already use Rex?** Install Velo on Android 11 or later, 64-bit ARM.\
[![Download the APK](https://img.shields.io/github/v/release/yhzion/velo-android?style=for-the-badge&label=Download%20APK&color=387344)](https://github.com/yhzion/velo-android/releases/latest)\
[Download the latest APK from Releases](https://github.com/yhzion/velo-android/releases/latest) · [Get&nbsp;started](#get-started)

**No Rex yet?** Rex for macOS and the standalone Rex server for Linux, FreeBSD and Windows are publicly available. [Install Rex](https://www.superlogical.com/rex/docs/installation).

Velo opens the sessions, tabs and panes of your Rex server on the phone. Above, the left pane prints, line by line, the finished source of a maze game that Claude Code wrote in an earlier Rex session, and the right pane runs that same file. Spread two fingers fast on a pane to make it full screen, and pinch in fast to split the tab again. An outline shows where the pane goes before you lift; a slow pinch changes the text size instead.

## Switch panes while one fills the screen

While a pane is full screen, a minimap at the end of the caption shows the tab's panes and which have news. Tap it to pick another pane, or swipe across it for the next one. On a narrow screen, such as a folded phone, it lists the minimized panes last; one you pick opens on this phone alone, and the layout on your other devices stays as it is.

<p align="center">
  <img src="docs/media/minimap.gif" width="680" alt="The game fills the screen, and a map of the tab's two panes, pacman.js and pacman, is open over it. Picking pacman.js fills the screen with the code; a swipe across the minimap brings the game back, and a tap opens the map again.">
</p>

## See what your agents are doing

Turn on the eye in the sidebar to list the busy and finished tabs of every remote in one list: Blocked, Failed, Working and Done. A waiting or failed tab shows what it waits for and its program's message; a working tab shows its program's latest message. A working tab whose program reports how far it is shows a green pie. Tap a row to open its tab and focus the pane that reported.

Long-press a tab in the sidebar, or open a pane's menu, to **Mark as Unread** as a local reminder or **Mark as Read** to clear its dot without opening it.

Choose which panes notify you when a task finishes, needs a reply or fails, and tap the notification to return to that pane. Choose **Mute** in a tab's or pane's menu to silence notifications and sounds for that tab's current and future panes while keeping its marks in the sidebar and activity list; **Unmute** sits in the same place.
In **Settings → Notifications → Program activity → Alert types**, turn on **Notification** under **Terminal notifications** to see messages from programs in the shown session. Expand a notification to see its remote, session and tab. With **Activity sound** on, a program's message plays a sound only when its notification posts and its pane is not visible in the foreground. A bell can ring without posting a notification; with **Notification** on, it marks the tab unless you are viewing the pane in the foreground. In the background, sound requires Android to allow the channel.

A coding agent can also open its own pane for a job and close it when the job is done. Rex's agent skill gives Claude Code and Codex the commands; Velo draws the panes as they come and go.

## Open what the terminal printed

Tap a `localhost` or `127.0.0.1` address that a server printed. Velo asks first, forwards that port from the machine the pane runs on to the phone, and opens the page in your browser. While the forward is open, other apps on the phone can reach that port too. It ends when Velo does, or when you stop it in **Settings → Remote Hosts → Saved**. Turn on **Restore automatically** there for a port you always need: Velo then tries to open it again when it reconnects.

When a server never prints its address, choose **Forward Port…** in the pane's menu (tap the rail's `…` or the pane's handle) or in the command palette. With a complete port list, Velo shows up to eight local listeners and their programs. Tap a listener, or enter a port number. If the list is incomplete or unavailable, enter the port manually. Confirm the port before Velo forwards it.

Tap a file path, and Velo copies that file from the server and hands it to the app your phone uses for its type.

<p align="center">
  <img src="docs/media/forward-address.png" width="370" alt="A pane shows a server's line, Serving HTTP on 127.0.0.1 port 8777. Velo asks Forward port 8777? and offers Cancel and Forward.">
  <img src="docs/media/forward-page.png" width="370" alt="The phone's browser at 127.0.0.1 shows the directory listing of the remote folder, with pacman.js in it.">
</p>

## One layout per shape

Rex keeps the split, so you pick the direction that suits the way you hold the phone. Side by side uses the width of an unfolded Fold, or of any phone turned on its side. Stacked gives each pane the full width when the phone stands upright. Drag the divider to resize either way. A new split starts in the directory of the pane you split from. Fold the phone and the tab moves to the cover screen, where a fast spread fills the screen too.

<p align="center">
  <img src="docs/media/layout-unfolded-stacked.png" width="265" alt="The unfolded Fold held upright: the code pane above the game pane, with the key bar at the bottom.">
  <img src="docs/media/layout-cover-stacked.png" width="225" alt="The same two panes stacked on the folded phone's cover screen.">
  <img src="docs/media/layout-cover-full.png" width="225" alt="On the cover screen, the game pane fills the screen after a spread; the caption says Full Screen 2/2.">
</p>

## Use Rex blocks

Open the command palette and choose **Rex Blocks…**. Check the remote and session at the top. The list depends on what that server offers. **Refresh** reads it again.

- **New Shell** and **File Browser** open tabs. **Open File** asks for a path and shows that file, folder or archive in a split beside the focused pane, without changing it. It needs a server with Rex's file viewer (Rex Server 1.1.0-preview.2 or later). Leave the browser folder empty for home. Use arrows and Enter to navigate. The browser needs a server that advertises a terminal UI (revision 47 or later). Velo doesn't use the revision 49 drag-and-drop API. **Block Actions…** in the menu of a browser's or viewer's pane lists what it can do now, such as another view of the file, line wrapping, a filter or hidden files.
- **Send to Remote** copies a file or folder to an existing remote folder. New-name protection needs Linux and `/usr/bin/python3`. On other hosts, you must explicitly allow replacement. **Save to This Device** retrieves one remote path as a `.tar` archive without unpacking it. A transfer takes one file or folder, up to 256 items and 8 MiB in all, the archive's headers counted. Check the destination before retrying an interrupted transfer.
- **Forward Port** uses the selected shell. **Reverse Forward** lets programs on the remote connect to a TCP port on this phone. Both ends use `127.0.0.1`. Leave the reverse-forward dialog to stop it. A lost link ends relaying but may leave a detached block on the server.
- In **Rex Audio**, start the microphone to send audio to Rex Microphone, or start the speaker to hear Rex Speaker. Select the corresponding device in the remote program. Only sending needs microphone permission. The speaker keeps playing after you leave the dialog or switch sessions, while Velo stays on screen. The microphone stops with the dialog. Putting Velo in the background stops both. Programs on the remote can also ask for this phone's speaker or microphone by themselves once you turn that on in **Settings → Remote Hosts → Permissions**; both are off by default. Use a trusted, encrypted connection.
- **Setup Guide** shows Velo's tips. It shares the current step with other clients viewing the same guide, without changing settings.

## Also in Velo

- A key bar above the on-screen keyboard holds keys such as Ctrl, Esc, Tab and the arrows. Keyboard settings add Space, Shift+Tab, Delete, Paste and an Arrows key that sends all four arrows like a joystick.
- Double-tap Ctrl, Alt or Shift to lock it; tap it once to release it. Macro keys use their own modifiers and interrupt a double tap. To select panes without opening the keyboard, enable **Settings → Keyboard → Software keyboard → Open keyboard from its button only**.
- Paste sends an image or file copied in another app to the remote and types its path into the pane.
- The sidebar lists the sessions and tabs of several Rex servers. Tap a remote row to fold or unfold its sessions (or select it when nothing is listed or an SSH login waits for an answer), and tap **New Session** under an empty connected remote. A folded remote or session stays folded, also after Velo restarts, until you unfold it. Reorder sessions and saved remotes from each row's `…` menu (**Move Up** / **Move Down**, which keep the moved row on screen) or by long-pressing and dragging.
- **Disconnect** in a remote's `…` menu (the sidebar or Settings → Remote Hosts → Saved) closes the connection and keeps the remote, its sessions and your sign-in. Nothing is sent to it until you choose **Connect** in the same menu; its row stays, greyed, and a shortcut or a notification that points to it offers Connect ([disconnect a server](docs/connect.md#disconnect-a-server)).
- If the phone loses its network, disconnected panes say **No network** and their scrollback stays readable. Remotes waiting to retry connect again as soon as a network returns, even on a LAN without Internet.
- Pick an icon for each remote (**Change Icon…** in its `…` menu) or for This Device (**Sidebar icon** under Settings → Remote Hosts → This device → Tailscale).
- Closed a pane, tab or session by mistake? **Undo Close** brings it back with its programs still running: in the notice over the panes right after the close, in the command palette, or with **Ctrl+Shift+Z**. The palette and shortcut also work after closing the last session or returning from This Device, while the same connection still holds the close (about a minute). **Close Other Tabs** and **Close Other Panes** cannot be undone when they close more than one tab or pane.
- The command palette searches sessions and tabs across connected remotes as you type, finding several words in any order, offers **New Session on ›** to pick a remote, and with a hardware keyboard moves focus or full screen to any pane.
- **Previous place** and **Next place** in the palette, or **Ctrl+Shift+,** and **Ctrl+Shift+.** with a hardware keyboard, step back and forward through the tabs, sessions and remotes you opened, also from a notification's tap. A place you open after going back drops the way forward; the list lasts while Velo is running.
- To copy terminal history, press **Ctrl+Shift+F10**, choose a pane, then **Copy mode** (also in the rail’s `…` pane menu, or **Copy Mode** in the command palette for the focused pane). Use arrows or **Page Up / Page Down** to move the highlight and **Home / End** to reach either end of the history; hold **Shift** with any of them to extend it, and **Shift+Up / Shift+Down** take whole lines. **Ctrl+A** selects all of it, and **/** opens **Find in Pane…**: the match it moves to becomes the highlight, and **Esc** goes back to copy mode. Press **Ctrl+C** to copy and **Esc** to return to the terminal. Outside copy mode these keys keep their usual remote behavior. The menu over a finger selection also has **Select All**.
- Scrolled back in a pane? Tap the round down arrow in its lower corner to go to the newest output. The command palette has the same command, **Scroll to Bottom**, for the focused pane.
- With a mouse or trackpad, drag over a pane to select its text, double-click a word or triple-click a line, and Shift-click to extend the selection; dragging past the top or bottom scrolls into the history. A right-click opens **Copy**, **Paste** and **Select All** where the pointer is. The program in the pane sees none of it, even one that uses the mouse; a plain click still clicks.
- In the command palette, **Clear Terminal** clears the focused pane's screen and scrollback, leaving the current line at the top. It preserves the program's modes and does nothing while a full-screen program such as an editor is running. **Reset Terminal** asks first, then clears the screen and scrollback, including the current line, and restores the terminal modes. Neither command stops the program. Each appears only if the connected server supports it.
- A screen reader names each pane, key and tab state.
- Pick OpenMono Nerd for Nerd Font icons in the terminal, or import a Nerd Font of your own ([terminal fonts](docs/fonts.md)).

## Get started

You need a 64-bit ARM phone running Android 11 or later, and a Rex server you can reach. Velo connects to the server; it does not run one. Rex for macOS runs its own Rex server, so a Mac with Rex needs no separate server. On Linux, FreeBSD or Windows, follow the [official installation guide](https://www.superlogical.com/rex/docs/installation) to install the standalone Rex server. The built-in file browser is available in Rex Server 1.1.0 Preview unless the server disables file access.

1. Download `velo-<tag>-arm64-v8a.apk` from [GitHub Releases](https://github.com/yhzion/velo-android/releases/latest) and install it. The `.sha256` file beside it holds the APK's digest.
2. In Rex for macOS, open **Settings → Server → Tailscale** and turn on **Serve over Tailscale**. On a standalone Rex server, run `rex server tailscale on` for the current run, or start the server with `--tailscale`. On Tailscale, the tailnet needs MagicDNS and HTTPS certificates. A self-hosted control server such as Headscale issues none, so there start the server with `rex server run --extra-listen tailnet://:7297`; it serves plain HTTP inside the tailnet. In Velo, tap **Log in to Tailscale**, then **Connect** beside your server. You don't need a separate Tailscale app on the phone.
3. Open the server and select the session and tab you want to continue.

You can also add a server by its `https://` or `ssh://` address, or scan its QR code. Velo does not encrypt `http://`: use it only to a server on your tailnet. The [connection guide](docs/connect.md) covers Tailscale, addresses, SSH, sockets, QR codes and privacy.

Velo checks for updates in **Settings → General → App version → Updates** and verifies each APK's digest, package, version and signing certificate before installation. On Android 12 and later, tapping **Install update** normally needs no second confirmation. [Update the app](docs/updates.md) covers the Stable, Preview and Edge channels and moving from v2.9.17 or earlier.

## Build from source

On x86-64 Linux, use JDK 25, Gradle 9.6.0, Python 3.11 or later, Zig 0.17.1, and the [Go version pinned by the project](native/tailscale/go.mod). Gradle runs `python3` to generate Kotlin theme tokens from [the TOML files](app/theme/) using the standard library. Install the Android SDK and NDK versions listed in the [release workflow](.github/workflows/release.yml), then set `ANDROID_HOME` to your SDK directory.

```sh
gradle :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

[Native architecture](docs/native-architecture.md) · [Signing and releases](docs/releasing.md) · [Issue tracker](https://github.com/yhzion/velo-android/issues)

## License

Velo's original code and assets are licensed under the [MIT License](LICENSE). Third-party components in the source tree and APK retain their own licenses and terms; see [NOTICE](NOTICE) and the license texts in [licenses/](licenses/). The app shows the same texts offline under **Settings → General → About → Open source licenses**.

## Acknowledgements

<img src="docs/brand/velo-hero.webp" width="420" alt="The large black Velo wordmark on the left; a rainbow-coloured baby velociraptor in black sunglasses leans in from the right, one hand at the sunglasses temple, a green terminal prompt glowing on the left lens.">

I built Velo because I wanted to use Rex away from my desk. The name is the velociraptor, a small, fast dinosaur. On your home screen, look for the two panes on a blue background.

Velo exists because of [Rex](https://www.superlogical.com/) and
[Ghostty](https://ghostty.org/). Thank you to Mitchell Hashimoto and the
Rex team for building them, and for kindly allowing this unofficial client
to be shared.

Velo is unofficial, noncommercial, and not affiliated with Superlogical. Rex is only the product Velo connects to; Superlogical does not make, support, or endorse this independent Android client.

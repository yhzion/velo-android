# Changelog

What changes for Velo users in each release. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and releases are listed newest first. Each release's items also appear in Velo before you update; [releasing](docs/releasing.md#write-the-changelog) explains how entries are added.

## Unreleased

## 2.64.0 - 2027-01-03

### Added

- Restore automatically, a switch for each forwarded port in Settings › Remote Hosts: Velo tries to open the port again after a restart or when the remote drops it. It is off at first.

### Fixed

- A forwarded port that no longer works says so in Settings › Remote Hosts, instead of looking open.
- The question before a port is forwarded no longer says that the port stays open after Velo ends.

## 2.63.0 - 2027-01-01

### Changed

- The Sidebar button stays at the bottom of the rail, below the Keyboard button, even when you scroll the other controls.

### Fixed

- The sidebar remembers whether Activity is on, even after you restart Velo.
- In Tab Full Screen, Tab Overview uses the space at the bottom where the tab title was.
- In Tab Full Screen, tapping a pane's handle opens its menu. Before, the menu stayed invisible and blocked the four-finger pinch to exit.

## 2.62.0 - 2027-01-01

### Added

- A notification when Velo's Tailscale node is logged out, stops or needs approval while Velo is off screen. Tap it to open the node's page.
- Switching to a session opens its first tab that waits for you, unless the tab it shows already does.
- A round down arrow in the corner of a pane that is scrolled back goes to the newest output.

### Fixed

- When the server refuses part of a large paste, Velo stops sending the rest and ends the paste, so no text with a hole arrives. What you type afterwards still does.
- A pane scrolled back to older output keeps its place when the connection returns after a longer break, instead of jumping to the newest output.

## 2.61.0 - 2026-12-28

### Added

- On supported Rex servers, long-press or right-click a file or folder in the file browser to see Open, Rename and Copy Path. Opening the menu leaves the current selection in place.

## 2.60.0 - 2026-12-28

### Changed

- Velo's home screen icon now shows the two panes from the startup screen on a blue background instead of a dinosaur.

## 2.59.0 - 2026-12-26

### Added

- The menu of a file browser or file viewer pane has Block Actions…: what Rex can do there now, by name, such as hex view, line wrapping, a filter or hidden files. Before, you had to know its letters.

### Fixed

- A file browser or file viewer of Rex fits its pane, also above the on-screen keyboard. Before, it kept its own size, so text could be cut off and its filter and rename fields were behind the keyboard.
- A message from Rex no longer begins with the same error code twice, as in "conflict: conflict: …".

## 2.58.5 - 2026-12-25

### Fixed

- File browser and file viewer of Rex: a letter or sign typed on the on-screen keyboard or the key bar, such as j, / or ?, now works as the shortcut it is. Before, nothing happened.
- A question from Rex stays open, with what you typed, when Rex asks another one. Before, the first one closed and the action that asked it got no answer.

## 2.58.4 - 2026-12-24

### Fixed

- Insert File, Rex Blocks and Upload to Shell Folder go on when Android restarts the screen, such as after you change the system font size. Before, the file you picked or the open list was gone.
- An open window, a search or a question keeps what you typed when Android restarts the screen, such as after you change the system font size. Before, it closed or lost its text.
- What you type before a new split, floating pane or session has opened goes to it, not to the pane before, as it already did for a new tab.
- A Korean word you have not ended with a space is no longer lost when you open a menu or the sidebar, go to another pane or leave Velo: it stays in its pane.
- A Hangul syllable you are typing as a new tab or pane opens is no longer lost: it goes on in the new one.
- With TalkBack, a pane's handle is read as the pane's menu, which is what a double tap opens. Before, it was read as Move Pane.
- With TalkBack, the reason a path or port in Rex Blocks is refused is read once when it appears, not again after every letter.
- Buttons keep all their words in a very narrow window with the largest text, such as Start microphone in Rex Audio.
- With large text, a menu is wider and shows its commands whole, the notice after a close says what was closed, and the empty find bar says "Find" instead of "Find i…".
- An SSH key being imported is still imported when Android restarts the screen, and a wrong passphrase is still said. Before, the window closed without a word.
- The download of an update goes on when Android restarts the screen, such as after you change the system font size. Before, it was gone and had to begin again.
- A font you import is used even if you leave the Font page before it is read. Before, it was stored but not used, and nothing said so.

## 2.58.3 - 2026-12-24

### Fixed

- Compose keeps your draft, its files and the cursor when Android restarts the screen, such as after you change the system font size. Before, the draft was gone.
- Rex Blocks shows the whole name of each item in a narrow split-screen window or with very large text. Before, the end of a long name was cut.
- Rex Audio in Rex Blocks now says, over Start speaker, that other sound the remote plays may also come out of this phone.

## 2.58.2 - 2026-12-23

### Fixed

- The first letter typed right after New Tab or New Session is no longer lost when it comes just before the new tab is drawn.
- What you type before a new tab has opened goes to that tab, not the one before it. If it does not open within 2 seconds, the text is dropped and you are told.

## 2.58.1 - 2026-12-23

### Fixed

- A new tab, split or floating pane made from a pane that runs on another host of the Rex server now runs on that host too, in the same folder.
- A file a program asks Velo to open comes from the machine that program runs on. Before, a file of the same path on another machine could open.
- Rex Blocks: Open File works while the tab overview is open, and so does Split Auto. The overview closes for it.
- Microphone and speaker in Rex Blocks no longer count one that runs on another host of the server as this server's.

## 2.58.0 - 2026-12-23

### Added

- Rex Blocks has Open File on servers with Rex's file viewer. It shows a remote file or folder in a split beside the focused pane.
- Web links in the message a host sends while its SSH login waits can be tapped, and Open opens the message's only https address in the browser.
- Settings › Interface › Confirm before closing picks when Velo asks before it closes a pane, tab or session: Never, Automatic or Always.
- Settings › Terminal › Default folder picks the folder where sessions made on this phone start, on every remote. Left empty, they start as before.

### Changed

- Closing one pane, tab or session where only idle shells run no longer asks first. To be asked every time, set Confirm before closing to Always.

### Fixed

- Closing a tab asks first when a script runs in its shell, and while Velo shows that its program works, failed or is done.
- Port forwards and Upload to Shell Folder use the machine the pane runs on, also when that is another host of the Rex server. This needs Rex API revision 48.
- A tap on a path such as /home/My Docs/a.txt finds all of it, not one side of the space. A name in small letters, such as my docs/a.txt, is still cut there, in quotes too.
- The sidebar scrolls to a session you just made on this phone, also when you open the sidebar right after.
- Ctrl or Alt on the key bar now works with Space, [, é and other characters typed on the on-screen keyboard in programs that use the Kitty keyboard protocol.
- Hardware keyboard: Ctrl+[, Ctrl+I, Ctrl+M, Ctrl+- and most Ctrl+Shift chords now reach every program. The key bar sends the same: Ctrl+[ is Escape in a shell.
- With Ctrl, Alt or Shift on the key bar, Enter or Tab from a keyboard that types it as text now arrives as that key. Before, nothing was sent.
- Hardware keyboard: with no layout picked, left Alt with E, I, N, U, C, S or ` is now an Alt shortcut, as in bash, and no accent or special letter.
- Hardware keyboard: a character typed with AltGr, such as @ on a French layout, no longer arrives with Escape in front of it.
- A Rex pairing link opened from another app no longer does nothing: Velo says that it cannot pair with it yet, and what to do instead. A tap on one in the terminal says the same.
- The icon of a tab that waits for you or failed is no longer cut at the corners, nor its dot at the top, when it jumps in the sidebar and in Activity.

## 2.57.1 - 2026-12-23

### Changed

- Panes that print colored text or run a full-screen program use less processor time.
- Tabs that show a program working, waiting, failed or done use less processor time.

### Fixed

- Tab icons in the sidebar and in Activity no longer sit too low in their row. In the sidebar, the icon of a tab with four or more panes stays a little below the middle.

## 2.57.0 - 2026-12-23

### Added

- Upload to Shell Folder has Cancel All during a run, and says why it stays open until the upload ends.
- An error too long for its notice opens in full when you tap it, and can be copied.
- When a pane cannot be opened from its notification, Velo says whether the remote is unreachable or slow, and offers Try Again.

### Changed

- A notification or shortcut tapped while the upload dialog is open waits, instead of ending the upload, and opens when you close the dialog.
- Closing Settings asks first when you changed terminal colors and have not saved them.
- Pane search buttons take touches up to 48 dp wide without overlapping each other.

### Fixed

- A tap or scroll beside the divider between two panes now reaches the pane. Dragging across the divider still resizes.
- A reply from a notification that fails now plays the sound you chose for a pane that waits for you.
- The pane search bar no longer cuts its text at large font sizes.
- Activity says that no remote is connected even when a filter is typed.

## 2.56.1 - 2026-12-22

### Removed

- Internal cleanup: 18 declarations nothing reached and one unused test dependency were removed. Nothing changes in the app.

## 2.56.0 - 2026-12-22

### Changed

- Velo no longer connects this phone's speaker and microphone to your remotes by itself. Turn either on in Settings › Remote Hosts › Permissions; both are off until you do.
- Cancel on Play sound? or Send microphone? holds for that session, also after you look at another session or remote. To be asked there again, turn the device's switch off and on.

### Fixed

- Play sound? no longer appears for a program that opens the remote's speaker and plays only silence, such as a muted browser.

## 2.55.0 - 2026-12-22

### Added

- Programs on the remote can use this phone as Rex Microphone and Rex Speaker without opening Rex Blocks.
- Tap an image a program drew (omp, Codex, Claude Code) to open a viewer: pinch or double-tap to zoom, drag to pan, swipe between the pane's images. A long press or right-click offers View image.

### Changed

- A program on the remote asks before this phone plays its sound or sends the microphone; yes lasts only while that program plays or records, and the next program asks again.
- A pane keeps a program's larger pictures in memory (64 MiB per pane, up from 10 MB), so each new picture no longer evicts the earlier ones.

### Fixed

- The answer to a program on the remote ends when that program stops, even while Velo is paused, so the next program asks again before the phone plays sound or sends the microphone.

## 2.54.0 - 2026-12-21

### Changed

- Rex Speaker keeps playing after you leave its page or switch to another session, while Velo stays on screen. Stop it from the command palette or on that page. The microphone still stops with the page.

### Fixed

- With Tint with theme on in Light, minimized windows' capsules and other glass controls take the active look's tint instead of staying white.
- Rex Speaker keeps playing when another app briefly takes the sound, as a dictation app does. It waits and resumes instead of stopping.
- A keyboard trackpad's two-finger swipe scrolls a pane again, instead of selecting its text.

## 2.53.0 - 2026-12-21

### Added

- Open Rex Blocks from the command palette to browse remote files, transfer a file or folder, follow a setup guide, or forward a remote port to this phone.
- On servers with Rex audio, send your microphone or listen to Rex Speaker. Start and stop each separately. Leaving the audio dialog stops both.

### Changed

- In Tab Full Screen, the tab controls sit beside minimized windows at the top right and hide after a moment; tap a pane to show them. Minimized windows that do not fit scroll and fade at the edge.
- The working dots in a tab's caption are drawn by the core instead of the app's drawing pipeline, so a working tab costs the phone about a third less processor time.

## 2.52.0 - 2026-12-20

### Added

- Velo shows and accepts input in terminal-style blocks from newer Rex servers, including the file browser in Rex Server 1.1.0 Preview.

### Changed

- When a Velo update is available, its button appears in the sidebar's action group, just before the Activity eye.
- The APK is about 30 MB smaller to download. Android unpacks the code at install time. Smaller font files offset most of that extra storage and keep the same characters and ligatures.

### Fixed

- After a restart, terminal panes regain focus, fit the screen and refresh their titles and program details. Holding a hardware key sends repeats instead of separate presses.
- Four-finger spreads and pinches still switch Tab Full Screen when the fingers drift together. Spreading also works beside an open sidebar.
- Notify me about updates keeps your On or Off choice even when Android blocks notifications or cannot schedule the background check.

## 2.51.0 - 2026-12-20

### Added

- Tab Full Screen hides the sidebar, rail and keyboard, and stays on across tabs and Tab Overview. Use the rail or spread four fingers to enter. The keyboard can be enabled in Settings.

### Changed

- Tint with theme is on by default unless you turned it off. The terminal look now also tints Settings pages and the modal header.

### Fixed

- With Tint with theme on in Dark, the tab title strip below the panes takes the active terminal look’s tint instead of staying black.
- The selected tab and active rail buttons have a stronger outline, so they are easier to pick out in Light and Dark.
- Android 11's three-button navigation is easier to read in Light. Settings keeps a faint dark strip at the navigation edge even while the buttons are hidden.

## 2.50.0 - 2026-12-20

### Added

- In Settings › Interface › Appearance, Tint with theme gives the sidebar and the workspace surfaces the tint of the terminal look. New installs have it on; turn it on after an update.

### Changed

- Switching the Color scheme between Light and Dark now fades the app and the terminal colors together in a fifth of a second, or switches at once with Remove animations on.

### Fixed

- Programs that ask the terminal for its colors, such as omp, now get the applied Terminal palette instead of the server's dark theme, and terminals you stop showing get the server's colors back.
- The two-row key bar preview in Settings › Keyboard fades its scroll edges into the strip's own colour, not the panes' backdrop.
- With a Terminal palette applied, a fast pinch’s preview outline and a pane move’s place stay visible over the panes in Light, and follow Tint with theme when it is on.
- With Tint with theme, the working dots stay distinct from a waiting dot under warm looks like Linen, and the Tint switch is disabled while Server colors applies.
- Selected tab rows in the sidebar now carry the same thin outline as other selected rows, in Light and Dark and with tint.

## 2.49.3 - 2026-12-19

### Added

- In Settings > Interface > Overview, choose the tab preview layout and show or hide the overview’s New Tab cards and New Session chip on this phone.

### Changed

- In the tab overview, the session strip lights the focused card in row layout and the row nearest the middle in grid layout; grid haptics follow that row.
- The pane caption stays hidden while the tab overview is open.
- In the tab overview, when New Tab cards are hidden, sessions with no tabs add no cards or headers, and the overview says “No tabs in this session” when no cards remain.
- Terminal palette now keeps one look for Light and one for Dark, and switches with the app’s Color scheme.

### Fixed

- The pane handle and the corner grip take their color from the applied terminal palette, so they stay visible over a light palette with the Light color scheme.
- In Light, the strip under the key bar's keys is light like the rest of the app instead of a dark band; the keyboard focus ring stays visible on it.
- Settings › Interface and Open source licenses use the same heading spacing as the other pages.
- The Tailscale switches and the sidebar's This Device row keep a full-size tap target at every size, and the connection state is centered in its row.

## 2.49.2 - 2026-12-19

### Changed

- Settings › Terminal uses the same headings and spacing as the other pages: Terminal palette is a row under Colors, and Cursor has its own group.
- Programs may copy to this phone moves back to Settings › Remote Hosts, under Permissions after your saved remotes.

## 2.49.1 - 2026-12-19

### Changed

- On the rail, Keep screen on now sits below the pane menu and the Keyboard button is at the bottom, below Sidebar.

### Fixed

- In Settings > Terminal, restore the Colors header, glyph preview and Terminal palette spacing and scaling to the app’s design tokens.

## 2.49.0 - 2026-12-19

### Added

- In Settings > Terminal palette, try looks on a sample, tap any color in it to change it, save, rename or delete your own looks, and apply a look with Undo or go back to the previous one later.

### Changed

- Only the pane that takes input now has a focus outline, drawn in the app’s color scheme. The manual highlight color picker has been removed.
- In Light, the sidebar and the space around and between the panes, including behind the overview, are now light too, as in Rex. Dark is unchanged.

## 2.48.0 - 2026-12-18

### Added

- In Settings > Interface > Color scheme, choose Auto, Light or Dark for the app without changing terminal colors.
- Fresh installs use Auto to follow Android’s light or dark theme, while existing installs stay on Dark.

### Fixed

- Rex choice prompts open with the suggested filter. Enter or Go uses the latest completed edit. If the row under your finger changes, lift and tap the new choice to select it.
- Pane lists distinguish resume candidates from programs Rex marks eligible for automatic resume. Removed candidates disappear immediately, and a failed or timed-out check clears the label.

## 2.47.0 - 2026-12-17

### Changed

- Reorganize Settings into Interface, Terminal, Keyboard, Notifications, Remote Hosts and General while keeping existing controls and defaults.

## 2.46.0 - 2026-12-16

### Added

- Open Rex session and tab links on this phone, or copy one from a session or tab menu to share it.
- A remote `rex open` sign-in can forward its callback port temporarily, after you approve it on the phone.
- Compose opens the phone’s photo library directly and shows when the selected photo is still loading.
- On Linux remotes with Python 3 and a supported filesystem, upload files or folders to the current shell folder without replacing existing items. Each upload shows progress and can be canceled.

### Changed

- Discovered servers in the sidebar start collapsed, with a count beside Found on tailnet.
- Add Remote… appears in the regular sidebar, not in Activity.

### Fixed

- The sidebar hides Found on tailnet while the Activity eye is on.

## 2.45.0 - 2026-12-16

### Changed

- Tabs and panes keep the original 2.43 Velo icons and unify all 173 program icons onto one quiet square tile shape with clear badge spacing.
- Improved contrast and small-size legibility across program icons by removing nested plates, double rims, and heavy shadows.
- In Settings > Appearance, Shell icon color now names the text and accent colors directly.

## 2.44.0 - 2026-12-16

### Added

- In Settings > Appearance > Program icons, choose when tabs and panes show color. Shell icons can use the theme's text or accent color.
- Program icons have shaded cards with a narrow rim. When a pane needs attention, its icon can move while the other panes stay in place. Turning off system animations keeps the badge still.
- Tabs, pane captions, Activity, the window wheel and minimized panes now show program icons. When a different pane needs attention, its icon moves to the front of the stack.
- In Settings > About > Open source licenses, search Program and Tailscale logos for each logo's author, sources, changes and license. The credits and redistribution guidance are available offline.

### Fixed

- On foldables, Settings switches between one and two columns when you fold or unfold the screen, keeping the open page and its choices.
- The minimap beside "Full Screen" is drawn on dark glass, so its panes and the full screen one stand out instead of fading into grey.

## 2.43.0 - 2026-12-15

### Changed

- The command palette finds commands, tabs and sessions from several words typed in any order, such as "tab new" for New Tab. Rows that match the words as typed stay first.

## 2.42.3 - 2026-12-15

### Fixed

- On Android 17, a remote inside a VPN's own address range, such as a NetBird, WireGuard or Tailscale peer, connects without asking for local network access.

## 2.42.2 - 2026-12-15

### Changed

- The ring around the Undo Close hold drains smoothly with every frame and is drawn thicker and brighter, so the time left reads at a glance.

## 2.42.1 - 2026-12-15

### Fixed

- On Android 17, remotes reached through another VPN, such as NetBird or WireGuard, connect again instead of staying at Connecting…, and a remote that needs local network access shows its Allow button.

## 2.42.0 - 2026-12-14

### Changed

- Settings now follows the sidebar with simple icons, quieter groups and a clear mark on the open page.
- Short choices show a check. Undo Close lasts and Bold text uses bright colors now open a menu with the current value selected.

### Fixed

- Settings keeps the curves of selected choices aligned at all three sizes. Larger text gets room below labels, and narrow windows switch to one column.

## 2.41.0 - 2026-12-13

### Changed

- Activity and the eye keep up while an agent retitles its tab several times a second: they read each tab's report, not its name.

### Fixed

- Settings: copy toasts and node errors say what failed and what was copied, and the update dot no longer repeats what the row already says.
- Settings: the key feel bar reads as one name, Try your key feel, on the screen and to the screen reader; the Workspace group that holds the screen switch is now Phone.
- After a short link loss, a resumed terminal accepts wheel/cursor scrolling, mouse clicks, and bracketed paste without waiting for the program to redraw.

## 2.40.0 - 2026-12-13

### Added

- While a newer release is available, the sidebar's toolbar holds an Update Velo button that opens the Updates page; it goes when the release is installed.
- Starting the app now checks for updates whatever the interval says; foreground returns still wait 12 hours since the last check.

### Changed

- Settings: the Workspace row Closing last tab is now Session on last tab closed, and its choices read Keep and Close.
- Settings: wording now matches across the pages — imported fonts are deleted, the control-server help says Log out, and the remotes page names Links and questions from Rex.
- Settings: the phone's sound states read alike, page, group and dialog titles use sentence case, and search finds settings by the words the pages use.
- Settings: the Tailscale page is titled Tailscale wherever it opens from, and the volume row and its slider share the name Activity sound volume.

### Fixed

- Settings: the Alert types row counts agree with their number ("1 notification · 3 sounds"), and a failed logout reads "Logout failed." without a doubled colon.
- Settings: the font list spells its built-in group Built-in, and the tap-gestures hint no longer reads as if taps switched the feature on.

## 2.39.0 - 2026-12-13

### Changed

- The rail's free strip is a tab switcher only: a drag turns the window wheel, and it works with a single tab too. Its terminal scroll and the long press are gone.

## 2.38.1 - 2026-12-13

### Fixed

- Settings: Updates now shows installation errors in red so they stand out from progress messages.
- Updates: checking Stable no longer uses GitHub’s hourly request allowance for release history when you already have the latest build or a newer one.
- The X that clears a search in Settings or a filter in the sidebar is easier to tap.
- Updates: if Android throws an error while scheduling notifications for a new channel, Velo keeps the previous channel and shows the error instead of crashing.

## 2.38.0 - 2026-12-13

### Changed

- Keyboard: the key bar, macros, key feel and tap gestures have their own pages. Keys on the bar stay bright. Velo asks before resetting two rows or discarding a macro draft.
- Settings: Appearance opens separate pages for Highlight color and Cursor. Terminal Font limits new imports to 32 MiB and lets you remove imported fonts after confirmation.
- Settings: a saved remote opens its own details page; Add Remote is a short form that keeps what you typed; Forget host key and Stop forwarding ask first; the unused proxy password field is gone.
- Settings: a downloaded update stays ready to install after folding or leaving Updates, with progress and Cancel; Updates says when your build is ahead of its channel; the license list has a search.
- Settings: Notifications says what Android holds back, with the way to allow it, and why the phone is silent; Alert types has its own page, where a kind's switches dim under the switches above.
- Settings: Sound volume of the activity sounds moves in steps of 10 %, from 0 % to 200 %.

### Fixed

- Settings: Hold sidebar button has the same name on screen and when read aloud. Search keeps automation in view as SSH details load. Screen readers no longer repeat search and tab editor headings.

## 2.37.0 - 2026-12-12

### Added

- Ports: the command palette lists the running port forwards of every connected remote, from any session, and closes one, some, or all of them.
- Terminal: Appearance has the cursor's thickness, rounded corners and smooth movement.
- Terminal: bold text can use the theme's bright colors — always, or only in light or dark themes — chosen in Appearance.
- Terminal: a Line height setting in Appearance adds or removes space between the terminal's lines, as a factor of the font's own height.
- Settings: search finds settings by English or Korean name, common words, or the text under them, and opens their page at the setting's row where it has one, or at the setting it waits for.
- Settings: Escape on a hardware keyboard steps back one level at a time.
- Terminal: pane search has Case, Regex and Word options that work together; an invalid pattern is refused in place, and toggling them keeps your query and focus.

### Changed

- Settings: a group's border and the selected option in a row of choices (in popovers too) now stand out clearly; a keyboard-focused slider shows a blue ring; long options wrap at a large text size.
- Terminal: pane search now highlights every match in theme colors, floats its bar over the pane without shrinking it, updates counts without flicker, and keeps your query across panes.
- Settings: window, tab and screen behaviour have a Workspace category; folding or unfolding keeps the open page, its scroll and what was typed.
- Settings: a rex://settings link reaches open Settings, once any dialog open in them is closed.

### Fixed

- Hardware keyboard: dead accent keys now reach Kitty-protocol programs as combining key events and compose the accented letter on the next key.

## 2.36.0 - 2026-12-12

### Added

- Terminal: on a Windows Rex server, Shift+Enter, Ctrl+Enter, Ctrl+Tab and Ctrl+Break now reach console programs such as PowerShell and cmd.

### Changed

- Tailscale: when Tailnet Lock blocks this device, the signing command includes this device's rotation key when known so later key renewals do not lock it out again.

## 2.35.0 - 2026-12-12

### Added

- Remotes: an SSH address has Advanced rows for jump hosts in order and a SOCKS5 or HTTP proxy, in Add Remote and in its details. A proxy's password is never kept.
- Tailscale: when Tailnet Lock keeps this device off the tailnet, Velo says so in Settings, sign-in and Add Remote and lets you copy the signing command.
- Remotes: an SSH address saved with jump hosts is reached through them, in order. Each asks for its own sign-in, and a sign-in that fails names the jump host.
- Remotes: an SSH address saved with a SOCKS5 or HTTP proxy is reached through it, asking for the proxy password when required and never storing it.

### Changed

- A triple click selects the whole line, indentation included, and copying a line selection drops the spaces a program left at the line end.
- Updates: What’s new shows the first few changes with a Show all control, so Download update stays in reach below a long changelog.

### Fixed

- Terminal: resizing a pane full of multi-part emoji, combined characters or links no longer crashes or hangs.

## 2.34.1 - 2026-12-11

### Changed

- The Undo in a notice is the accent's words alone, no longer a rimmed button inside the notice's capsule.

## 2.34.0 - 2026-12-11

### Changed

- The notice after a close shows its Undo's remaining hold as a ring around its close button, and the notices ease in where they appear.
- The hold's ring no longer refills when the notice moves between the pane column and the sidebar.


## 2.33.3 - 2026-12-11

### Fixed

- Remotes: an address with its own port is not left connecting for good when its server takes the connection and never answers: it is tried again on the gaps of a server that is down.
- Balance splits after opening or closing: a notice no longer comes for a split this phone made itself when the connection dropped before the server's answer came.

## 2.33.2 - 2026-12-10

### Added

- Balance splits after opening or closing: a notice says when it evened out a split that came with its own ratio, and that turning the setting off keeps such ratios.

### Fixed

- Remotes: two saved addresses of one server, such as its tailnet address and its name, connect once; the other row says Same server as the other host.

## 2.33.1 - 2026-12-10

### Fixed

- Terminal: a long session that shows many different glyphs, as CJK text and emoji do, no longer takes more and more memory for them; a pane draws its glyphs again when their store is full.
- Bold and italic text keeps its style in the characters your terminal font lacks: they come from a fallback face of that weight and slant, or are emboldened or slanted when no face has it.
- A terminal is not left blank for good when its server takes the connection and never answers: the stream is tried again on the gaps of a server that is down.
- Sextant and octant block characters now draw on every font; on the default font their cells could be blank.
- A rex:// link tapped in the terminal, or opened from the browser, no longer dead-ends: one to a tab selects it and one to a settings page opens Settings there; Velo does not open a pairing link.

## 2.33.0 - 2026-12-10

### Changed

- Undo Close: the notice after a close names what was closed as a move's notice does, without quotes or a period: Closed notes, Closed build.

### Fixed

- Undo Close: the notice after a close has a close button. It hides the notice, and the close can still be undone from the palette or with Ctrl+Shift+Z.

## 2.32.0 - 2026-12-07

### Added

- Compose has "Send and submit": it sends the draft and presses Enter with it in one go, so a long prompt is not left for you to submit by hand.
- Remote Control: `rex do` can also mark or mute a tab, step through the places visited, scroll the pane on screen, list a new tab's shells, start one with a shell, and disconnect a host.
- A pane's row says under its name when its program resumes after a restart, with the program's name, in the pane switcher, the full-screen picker and the palette's pane commands.
- Forward Port: while the dialog is open, a port that starts listening appears and one that stops goes, without opening the dialog again.
- Iosevka is a new bundled terminal font, with its regular, bold, italic and bold italic faces; Hangul still comes from D2Coding.
- Settings › Keyboard has a Joystick part: set how long the Arrows key waits before its first arrow, and how far apart its arrows go toward Up and Down and toward Left and Right.
- Remote Control: `rex do session.select` shows one of a remote's sessions, and Show Keyboard and Hide Keyboard open and close the keyboard, once “Links and questions from Rex” is on for it.
- Links and questions from Rex: `rex open` can now open a file of the remote in its app, or a mail link in the mail app, after asking you first.
- Appearance has Undo Close lasts: Off, 30 seconds, 1 minute (default), 2 or 5 minutes. A close's notice stays while the close can be undone; over a minute needs Rex Server 1.0.2. Off shows no notice.
- Key bar: on the LG Velvet each key draws on a surface of its own, so a key lifts on time; a Keyboard setting turns it off.
- Settings › Tailscale has a Send logs to Tailscale switch, off by default. On, Velo's node sends Tailscale's logs and the tailnet's network flow logs to Tailscale and joins tailnets that need them.
- Tailscale in Settings shows each step of connecting, the relay in use, how many devices are visible, whether UDP works and Tailscale's warnings; after 15 seconds it says Can't connect and why.
- When the tab overview shows its row of cards (not the grid), a mouse wheel or sideways scroll moves through them a notch a card, a trackpad's too while its scroll comes as a wheel's.
- A tilt wheel or a trackpad’s two-finger swipe scrolls a pane sideways when what it shows is wider than the pane, as a finger’s drag does.

### Changed

- A saved server that stays down is tried again further apart: 1, 2, 4, 8, 8, then 30 seconds, then every 2 minutes instead of every 15. A success, Reconnect and opening Velo start over from 1 second.
- A remote that cannot be reached says how far its connection got (nothing answered, the TLS handshake did not finish, the server did not answer the upgrade) and which ports were tried.
- A remote whose name the phone cannot look up is reported as that, instead of as an address where nothing answered.
- A new address that does not answer offers Log in to Tailscale only when a tailnet reaches it: a .ts.net or tailnet name, or a 100.64.0.0/10 address on a phone that had a tailnet.
- Removing an SSH host also forgets the host key you trusted for it, unless another saved host reaches the same computer: the next login there asks you to trust its key again.
- The start screen's first step says Can't connect with the same reason after the same 15 seconds, so a stuck node no longer looks like one about to connect.
- The rules of answering a pane from its notification — which prompts get buttons, the buttons, their keys and the app's check — now run in the core, with the same behaviour.
- The one Links and questions from Rex switch in Settings › Remotes is gone: each remote's details has one now, off by default. Updating with it on turns on every remote saved then.

### Fixed

- New session, tab, split or floating pane: when the connection drops before the answer comes, the request is sent once more if Velo reconnects within two minutes, so the server makes one, not two.
- Key bar: on the LG Velvet a Ctrl, Alt or Shift key lifts on time with the others.
- In the sidebar, a tab now shows a program working, waiting or failed in any of its panes, minimized panes included, not only in the pane the tab is named after.
- Notifications settings: when a Tab press scrolls to a setting, TalkBack now says its name.
- SSH: a login waits up to 5 minutes for the computer after a question or a pending Duo push, so a slow approval works; a question stays until you answer it, and one whose approval never comes stops.
- On the start screen, TalkBack no longer reads the current step's name twice between the step indicator and the card heading.
- Remote Control: a link queued behind a timed-out request no longer opens after Velo is back on the screen.
- Overview: when a card's tab is split, zoomed or a pane closed, its drawn panes no longer go back under the tile: each is covered till its surface draws, and the card waits at the panes that came.
- A card of another session in the tab overview no longer blanks for a moment when the row is rebuilt around another tab.
- In the tab overview, cards you are looking at no longer jump a line when tabs change on another device while your cards stand one per line (small text).
- On a rail whose free strip has no room for a title — a short phone in landscape, or the keyboard up — the window wheel no longer draws a clipped-off title or lens there.
- Tailscale: right after Velo's node starts, "Found on tailnet" looks again for Rex servers every few seconds for half a minute, instead of a minute later.
- In the tab overview, a session with no tabs now shows its New Tab card in the swipeable row with the other sessions' tabs beside it, instead of only the session strip.
- Remotes on the phone's local network connect on Android 17. Velo asks for local network access when you add or open such a remote, and says so on the remote while it is off.
- Remote Control: a link request that waited behind one Velo could not answer yet opens nothing, and one that came before Velo was connected is answered, not left to time out.
- On a short screen such as the LG Velvet in landscape, the rail shows every button, Sidebar included: it hides the tab counter and tightens its gaps, and still scrolls with the keyboard up.
- An Activity row whose pane is still opening no longer pulls you back to its tab once you choose another tab, session or pane.
- A server's client list no longer shows this phone without a name when the device name holds a line break or another control character: the model is sent in its place.

## 2.31.0 - 2026-12-07

### Added

- When a tailnet requires logs that Velo does not send, Settings › Tailscale and the sign-in screen now show a reason you can copy.
- Choose the cursor's shape in Settings › Appearance: Block, Bar or Underline. Force style keeps it when a program such as Vim asks for another.
- You can now sign in to Headscale or another self-hosted Tailscale control server from the sign-in card, and Velo lists the Rex servers on that tailnet.
- You can now log out of Tailscale while Velo’s node is off, without switching it back on.
- Remote Details shows when a connection last ended and why. Settings › About can copy version or debug info without remote names or addresses.
- Mark an unread tab or pane as read from its menu without opening it. The menu switches between Mark as Unread and Mark as Read, and read state stays on this phone.
- Mute a tab from its menu or a pane's menu to silence notifications and sounds for its panes, now and later, while keeping its sidebar and activity marks. Unmute is in the same menu.
- Type in the command palette to find sessions and tabs across every connected remote and jump straight to them, or run New Session on › to pick a remote.
- Copy mode opens from the palette, selects all of a pane's history with Ctrl+A or Select All, takes whole lines with Shift+Up and Shift+Down, and finds text with /.
- Turn on Settings › Remotes › Programs may copy to this phone to let tmux, Neovim or another program in the pane you are viewing copy to the phone's clipboard.
- With a mouse or trackpad, drag to select terminal text (double-click a word, triple-click a line, Shift-click to extend) and right-click for Copy, Paste and Select All.
- Turn on Links and questions from Rex in Settings → Remotes to answer a Rex action's `rex.ui.pick` or `rex.ui.input` question in the command palette; it closes when another device answers first.
- Attach several files to one Compose draft, each with its own Remove, or use Insert Photo… and Insert File… in the palette to upload one and type its path into the focused pane.
- Put an account in a remote's address, as in `https://alice@studio.example`, to save several accounts of one machine. A server that refuses the account says why.
- Settings → Appearance → Closing last tab can close the session with its last tab. It asks first and names the session's tabs, in case another device added one.
- Settings → Appearance → Balance splits after opening or closing evens out a tab's panes after you split or close one on this phone. Other devices' changes stay as they are.
- Close Other Tabs in a tab's menu and Close Other Panes in a pane's menu close the rest after one question that names what closes.
- Copy Pane ID and Rename Pane… in a pane's menu and the palette. A pane's name stays when its program changes the title; an empty name brings the title back.
- New Floating Pane in a pane's menu and the palette opens a shell in a floating window over the tab, in that pane's directory, on servers that support it.
- On a narrow screen such as a folded phone, the full-screen minimap lists minimized panes last. Picking or swiping to one opens it on this phone alone; your other devices' layout stays.
- Place the Arrows key on the key bar from Keyboard settings: one key for all four arrows. Flick it to send one arrow, or hold and slide to repeat it.
- Save shells or commands such as `fish` or `npm run dev` in a remote's Details, then start a tab running one with New Tab with… in a tab's menu or the palette.
- Add New Tab to Home Screen in a remote's or a session's `…` menu pins a shortcut that connects and opens a new tab there. It keeps working after a rename.
- Turn on Terminal notifications in Settings → Notifications to see a program's notification or hear its bell. A bell marks its tab without adding a notification.
- Rex's client list shows the name Tailscale assigned your phone when its built-in node is running. Otherwise it shows the Android device name, or the model if no name is set.
- In the palette, **Clear Terminal** keeps only the current line at the top and does nothing in full-screen programs. **Reset Terminal** asks first, clears all lines and restores modes.
- Double-tap Ctrl, Alt or Shift to lock it until tapped again. A macro between taps won't lock it. With Keyboard › Typing › Open keyboard from its button only, tapping a pane just selects it.

### Changed

- When the phone loses its network, panes say “No network” and keep their scrollback readable. Remotes waiting to retry connect again as soon as a network returns.
- Splitting a pane starts the new pane in the directory of the pane you split from, including floating panes, instead of always in the home directory.
- Closing a shell tab you marked unread, or one waiting for an answer, now asks first. The question for a tab with several panes names the programs running in them.
- Scanning Rex's App Store code or a Rex pairing link no longer adds a remote or gives a vague error: Velo says to scan the address code of `rex server tailscale pair`.
- Remotes and sessions you fold in the sidebar stay folded when you close the sidebar and after Velo restarts, until you unfold them.
- Swiping a tab in the sidebar now shows Rename beside Close. Swipe it all the way across to close it, with Undo Close after.
- Tabs on a Windows computer show the home folder as `~\Projects`, and titles in the sidebar, the overview and the pane caption show their Nerd Font icons, omp's task icon among them.
- A pane you drag by its handle now shows a picture of its screen under your finger, so panes with similar output are easy to tell apart. Panes without one still show their first lines.
- Scrolling the history with a finger or a fling is drawn at your display's full rate, such as 120 Hz, and goes back to 60 Hz when it stops.
- Tapping a row in Activity now focuses the pane that reported (restoring or unzooming it when hidden) instead of only opening its tab, so your keyboard goes straight there.
- The Activity eye at the top of the sidebar is filled in blue while Activity is on, like a switch that is on, so you can tell at a glance that the list shows only activity.

## 2.30.0 - 2026-12-06

### Added

- A pane's menu and the palette have **Forward Port…**: it lists the ports the pane's programs listen on, and the one you pick is forwarded as a tapped `localhost` link is.
- Settings › Appearance › Improve text contrast, on by default: text too close to its background in color is lightened or darkened until it reads.
- Previous place and Next place in the palette, or Ctrl+Shift+, and Ctrl+Shift+. with a hardware keyboard, step back and forward through the tabs, sessions and remotes you visited.

### Changed

- An address without a port now also reaches a server on port 7297: Velo tries 443 first, then 7297, within one timeout. A typed `:443` stays in the address and is tried on 443 alone.

## 2.29.0 - 2026-12-06

### Added

- Disconnect a saved remote from its `…` menu in the sidebar or in Settings → Remotes to stop connecting to it without removing it. Its row stays, greyed, and Connect opens it again.
- Undo Close brings back your last closed pane, tab or session with its programs running. The palette and Ctrl+Shift+Z still work when you return to the workspace, even after closing the last session.

## 2.28.0 - 2026-12-06

### Added

- Settings › Remotes marks a remote whose Rex server is older than the latest Stable, with both versions. Its Details shows the Latest Stable and how to update it there, even while not connected.

### Changed

- With Rex 1.0.2 or later on the remote, a prompt notification reads only the pane's screen: it fetches less and no longer shows lines from before a clear.

### Fixed

- A floating pane you moved or resized, then left for another session and came back to, is now drawn where you put it right away, instead of jumping there a moment later.
- A pane you tore off by its handle, then left for another session and came back to before it floated, is now drawn floating where you let go, instead of tiled until it jumps there.

## 2.27.0 - 2026-12-06

### Fixed

- A session that opened without its tabs because the remote failed to send them now asks for them again when you tap Try Again on its home screen shortcut, or tap the session in the sidebar.
- A session shown without its tabs now gets them: after a lost reply, Try Again or selecting the session or one of its tabs asks again, as do a change on the remote and opening its notifications.
- A floating pane you move, resize or pull off its layout now lands where your finger lifted. A quick drag no longer leaves it short of that spot or past it.
- Dragging a floating pane, its corner, or a pane you pull off its layout along one side no longer snaps the other side into place when your finger wavers.
- A floating pane's place or size that the remote did not take now goes back even while the pane keeps changing. A touch between the panes of a split floating pane no longer reaches the pane below.
- A session no longer stays blank when the remote never answers the request to join it. Velo tells you after about 17 seconds, and selecting the session or one of its tabs asks again.
- A home screen shortcut to a session whose join the remote never answered now offers Try Again instead of leaving it at "Loading…", and opening the shortcut again asks again.
- Floating a pane, switching to another session before the remote answers, and coming back no longer lets Float be asked again for that pane, which the remote refused with an error.
- Keys you type now keep reaching the terminal, a tap in a program that uses the mouse works again, and the sidebar's tabs keep updating when the remote drops a reply while connected.
- A session's tabs that missed an update because the remote's reply came very late now catch up when that reply arrives.
- Moving or resizing a floating pane right after you come back from another session no longer puts it back where it was before your last move or resize there.

## 2.26.0 - 2026-12-05

### Added

- Drag a floating pane's handle to move it inside its tab. It snaps to the edges and the middle, and every device on the session shows the move. A screen reader moves it a place at a time.
- A floating pane split into several panes now has a divider between them. Drag it, or use a screen reader, to change their sizes as in a tiled split.
- Drag the arc at the corner of the selected floating pane to resize it. Its edge snaps to the tab's edge and middle, and every device on the session shows it. A screen reader resizes it by steps.
- Drag a tiled pane's handle to float it. Past a short pull it comes off at the floating size and follows your finger. Let go to place it, as when you move a floating pane.

### Changed

- Swipe left or right with three fingers in the terminal to move one tab in sidebar order, across sessions and connected remotes.

### Fixed
- A tab with a floating pane now dims its tiled panes only while the floating pane takes the keys. A tiled pane you select, and its edge, stay at full strength.
- An SSH remote no longer waits 120 s and fails when Velo starts with its Tailscale node on. Velo asks about a new host key, or goes on past a known one, as soon as the node runs.
- Canceling an SSH question (a host key, a password or a code) now says that you canceled the sign-in. It no longer reads as if the question went unanswered.

## 2.25.0 - 2026-12-05

### Added
- Jump between shell prompts or to either end of a terminal's history from the command palette. In copy mode, Home and End move there, and Shift extends the selection.
- A remote's `…` menu opens Details, which shows the running Rex Server version and the negotiated control API revision.
- Turn on Open links from Rex in Settings → Remotes to let `rex open` on a remote open web links on your phone. Velo asks before it forwards a port for a localhost link.
- Add a session or tab to your home screen from its menu, then open it straight from the shortcut. If the remote is unreachable you can try again, and if the tab is closed you can pick another.

### Fixed
- A mouse wheel, and a trackpad that Android reports as a mouse, now scroll the terminal pane under the pointer.
- A high-resolution mouse wheel turned slowly now scrolls shell history, instead of only nudging the screen.

## 2.24.0 - 2026-12-04

### Added
- Swipe through the tabs of every session on every connected remote in the overview and with the rail's window wheel, in the order of the sidebar. Each card shows its tab's live screen.

### Changed
- Switching between sessions on the same remote is quicker, because Velo now stays connected to all of them.
- The sidebar now lists the tabs of every connected remote, including remotes beyond the four that show live screens at once.

### Fixed
- Velo no longer closes when you long-press the rail in landscape.

## 2.23.0 - 2026-12-04

### Added
- When an SSH host waits for approval elsewhere, you can select and copy its login message.
- Mark a tab or pane as unread to return to it later, without sending a notification.
- Move a running tab to another session on the same remote without restarting its programs.
- Use keyboard copy mode to browse terminal history and select text without sending keys to the remote program.
- Choose separate faces for bold, italic, and bold italic terminal text, or leave each on Automatic.
- Read live output from a minimized terminal on this device while the pane stays minimized on your other devices.
- When a terminal disconnects, read the cause and reconnect above its scrollback.
- If a remote added by QR code or address is unreachable, you can log in to Tailscale and continue connecting to the same remote.

### Fixed
- When you reopen a terminal that has large images in its history, new output and typed text appear sooner on connections to Rex servers that support compression.
- If no camera is available to scan a pairing code, Velo now offers address entry.

## 2.22.0 - 2026-12-03

### Added
- OpenMono and OpenMono Nerd are new bundled terminal fonts. OpenMono Nerd includes the Nerd Font icons for prompts and status lines.

### Changed
- A terminal with a long history shows its current screen before the rest of its scrollback loads, including when you return from another session.

### Fixed
- Switching terminal fonts many times no longer makes Velo run out of memory.

## 2.21.1 - 2026-12-03

### Fixed
- A pane keeps its text size after you visit a tab of another session and come back.
- Minimized pane capsules now show the pane's program icon and live work, progress, waiting, error, or completion status, keeping reports unread until the pane is restored.

## 2.20.1 - 2026-12-02

### Fixed
- Automatic pane alerts no longer disappear when a remote temporarily stops listing a session's tabs.

## 2.20.0 - 2026-12-02

### Added
- In Settings › Keyboard, you can add $, &, > and the F1 through F12 function keys to either key bar layout.

### Changed
- A key at rest, or held down by a latched modifier, is drawn once into an image instead of anew in every frame, so each frame costs less: a working tab uses a fifth less of the phone's processor.
- While a program works in the tab you are watching, its three dots keep moving without redrawing the rest of the screen.

### Fixed
- Dictating with the Typeless floating bubble over Samsung Keyboard or Gboard no longer inserts the same transcript twice in the terminal.

## 2.19.1 - 2026-12-01

### Changed
- The app is smaller to download and install: a release build leaves out the resources it does not use.
- The clock on the rail changes on the minute, instead of being redrawn every fifteen seconds.
- Scrolling the sidebar and the tab overview does less work: a tab tile's highlight is made once per size, not each time the tile is drawn.
- A pane's reports are read off the main thread, so a program that reports several times a second no longer delays what you touch.
- Typing into a terminal is sent as it is, without a command built for each piece of text the keyboard commits.
- The app is smaller: the Tailscale node it carries is built without the parts the app never uses.
- A terminal pane asks the screen for 60 frames a second, so a 120 Hz phone need not run at its full rate to show one.
- The working dots in a tab's caption are redrawn fifteen times a second instead of on every frame, so a working tab uses far less of the phone while nothing else changes.

### Fixed
- In Settings › Keyboard, saved macros and Create macro are rows like the rest of the page, instead of buttons that touched the group's border.

## 2.19.0 - 2026-12-01

### Added
- In Settings › Keyboard, create named macro keys for text, shortcuts, or a sequence such as Ctrl+B followed by M. Add them to either key bar layout.
- Key bar keys are heard as your finger lands and as it lifts, in a sound made on the phone. Only while the phone's sound is on; Settings › Keyboard › Typing › Key sounds turns it off.
- Settings › Keyboard › Typing chooses how keys feel and sound: six key feels, three volumes, a Try it bar to press. It says when a muted phone or a slow audio output keeps the keys silent.

### Changed
- In Settings › Keyboard the page scrolls while you hold a key near its top or bottom, so a key from the end of the list reaches a key bar that is out of view.
- A sidebar row or key bar key you have just lifted no longer scrolls its list on its own: the list scrolls under it only once your finger has moved.

### Removed
- The key bar dials are gone, with the next actions, shell history and permission answers they opened. Dials already on your key bar are taken off it.

### Fixed
- Velo no longer closes as it draws its first key cap in a release build: the keys' grain is found where the app ships it.
- With a screen reader, removing a key from the two-row key bar layout keeps the focus on the key that moved into its place when its column closes up.
- When Ctrl, Alt or Shift latches, its second tick now comes 35 ms after the first, with the latch sound, on phones that report how long their vibrations last.
- A released key's face now rises in the frame its release is felt and heard in, Ctrl, Alt and Shift too, and a held key repeats on an even 60 ms beat.

## 2.18.0 - 2026-11-30

### Added
- Add configurable KeyBar dials for next actions, scrolling, tabs and sessions. Read ordinary CLI choices in the terminal preview and answer linked ACP permissions from the dial.
- Velo keeps a second key bar layout for two rows, with empty cells, apart from the one-row order.

### Changed
- The key bar's keys are drawn as keycaps: a colour for each kind of key, short ESC, CTL and ALT, arrows for Home and End, and a key that goes down the moment you touch it.
- On a narrow upright screen the key bar shows its two-row layout with columns lined up and empty cells left blank; when it is too wide, both rows scroll together.
- Settings › Keyboard arranges the key bar on its preview: long-press a key and drag it to its place, or off the bar to remove it. The Edit order list is gone.
- Key bar keys are felt twice, as your finger lands and as it lifts: heavier keys click harder, Ctrl, Alt and Shift catch as they latch, and a held key ticks as it repeats.
- The two-row key bar layout is arranged in Settings › Keyboard too: drop a key on another to swap them, on an empty cell to move it, or off the bar to remove it.

## 2.17.3 - 2026-11-30

### Changed
- Connections do less background work: the app no longer fetches an unused host list on each connect or keeps unused gesture state for every pane.
- SSH connections use less background overhead, and the release package drops unused code and resources.

## 2.17.2 - 2026-11-30

### Changed
- The app does less work when a program changes a tab's title many times a second: tab names, pane labels and what the screen shows are no longer all rebuilt for every change.
- The tab overview does less work on each frame while its cards move, and turning the window wheel no longer repeats the same calculations for every card.
- Dragging a selection handle asks the terminal once per finger move instead of twice.
- A server's address is read once and remembered, so opening the app and updating the screen do less work.
- Questions from an SSH login are read in the background, so the screen does not wait for them.
- Pane notifications do less work on each report, and a report time that cannot be read no longer stops the alert.

## 2.17.1 - 2026-11-30

### Changed
- New Tab starts the new tab where the focused pane's shell last said it was, as the Rex desktop app reads it, instead of always in the home directory.

### Fixed
- Italic text in the terminal no longer loses the right side of letters such as T, B and M where they lean past their cell.

## 2.17.0 - 2026-11-29

### Added
- Balance Splits, in the command palette and a pane's menu, gives every docked pane of the tab the same area; floating panes keep their size.
- Sidebar tiles now identify Antigravity, Copilot, Cursor, Kiro, Amp, Kimi, Bash, Vim, Node.js, GitHub CLI, fish, Bun and pnpm. Codex shows the OpenAI knot.
- Settings › Appearance › Rail position puts the rail on the left or right edge, or lets you move it between them; the sidebar and the window wheel's names follow it, and the palette moves it too.
- With Rail position set to Dynamic, a double tap on the rail's free strip or a long press on its Sidebar button, as Switch action picks, moves the rail to the other edge.
- In Dynamic, the Shake switch action moves the rail to the other edge once each time you shake the phone side to side, but not while a finger is down or a dialog, a menu or the window wheel is up.
- A connected remote with no sessions shows a New Session button under its row in the sidebar.
- Each remote and This Device can show one of 12 icons: Change Icon… in a remote's menu, or Sidebar icon on This Device's screen. Settings › Remotes shows them too, a laptop until one is chosen.
- Reorder a remote's sessions: Move Up and Move Down in a session's menu or as TalkBack actions, or long-press its header and drag it. Every client sees the new order.
- Reorder your saved remotes: Move Up and Move Down in a remote's menu, in Settings › Remotes or as TalkBack actions, or long-press its row and drag it. The order stays on this phone.
- A screen reader announces the rail's new side when you move it from the command palette or with a Dynamic switch action.

### Changed
- The sidebar's top device row now shows the configurable Tailscale node name instead of the MagicDNS address, in every connection state.
- On Android 12 and later, tapping Install update updates Velo without a second confirmation unless Android requires one.
- A screen reader reads the workspace a part at a time: the sidebar, the panes, then the rail (the rail first when it is on the left), not rows of each at the same height in turn.
- Tapping a remote's row in the sidebar folds or unfolds its sessions, as a session header does. A remote with nothing listed under it is still selected by a tap.
- A screen reader hears the icon dialog's grid as 3 rows of 4 columns and says each icon's row and column, as the screen shows them.
- The rail's connection mark, the capsule over paused panes and the overview's remote names show the remote's chosen icon. The mark dims while connecting and is crossed out when down.

### Fixed
- A waiting tab's scrolling words in the sidebar now use the row's whole title width instead of the width of the tab's name.
- After Move Up or Move Down from a menu or TalkBack, the moved session or remote stays in view in the sidebar, and TalkBack's focus stays on it.
- A screen reader reads the connection state once in the capsule over paused panes, not again from the icon beside it, and still hears it change while input stays paused.
- A screen reader now reads each pane resize divider between the sides it separates, after the preceding pane and its Move button, instead of first in the window.
- TalkBack no longer focuses the whole scrolling page or jumps to the bottom on the Start screen or Settings pages such as Appearance, Keyboard, Notifications and Updates.

## 2.16.2 - 2026-11-28

### Changed
- While the caption under the panes hides for the keyboard, a screen reader hears the tab's name and program with the pane that takes the keys.

### Fixed
- A screen reader reads the start steps, the splash's mark and Appearance's edge preview in their places, not last, and no longer says "Settings categories" or each step's words on their own.
- After GitHub's hourly limit was reached, automatic Preview and Edge update checks resume as soon as a check reaches GitHub again, such as on another network, instead of waiting up to an hour.
- Half-folded on its side with the keyboard up, the caption under the panes now hides where it would cut the key bar, so the key bar stays whole.
- A minimized pane's capsule names its program, such as bash, instead of Terminal, and keeps up with what the pane runs.
- While a pane is moved, the capsule and the screen reader's actions name each tab by its title, as the tab's card does.
- A screen reader says a remote's name and connection, and a tab's name and status, in the sidebar even when the Filter field covers part of the row.
- A screen reader's focus stays on the sidebar's toolbar or This Device as a notice comes and goes in a short sidebar, such as a split screen.
- In landscape with the keyboard up, the sidebar shows the newer of the upload and error notices and keeps them off the Filter field; a long error alone there shows one line, read whole.
- A screen reader now finds every pane the keyboard squeezes to a line, the pane that takes the keys among them, instead of skipping them under the resize handles.
- A split tab of a session other than the one shown now stacks its panes' programs, such as Claude Code, behind its sidebar tile, and its screen reader label names them.
- A screen reader also finds a pane while a split beside it is dragged or its new size is on its way, instead of losing it under the handle for a moment.
- After GitHub's hourly limit, Velo keeps it even when the last request of the hour succeeds or a later page is refused, and a slow check no longer brings back a limit a newer check cleared.
- A screen reader says a session's name in the sidebar even when the Filter field covers part of its header.
- An error notice that waits behind the upload's notice keeps its time until it shows, so it no longer ends unseen during a long upload.
- A screen reader says This Device's state, an Activity group's title and an Activity row with no line under it even when the Filter field covers part of them.

## 2.16.1 - 2026-11-28

### Changed
- On a short screen, such as a phone on its side, the caption under the panes hides while the keyboard is up, so the panes keep more than a line or two. The key bar stays.
- A pane labelled in Rex, such as "server", goes by its label before its program while it has no terminal title: closing it, in the hardware keys' pane picker, the palette, the minimap and capsules.

### Fixed
- A long error notice shows two lines and ends with an ellipsis, so at a large text size it no longer covers the key bar with the keyboard up. A screen reader still reads the whole error.
- Update checks no longer stop when a home network uses up GitHub's hourly limit: stable checks read a small file the next releases carry, and a reached limit says when to try again.

## 2.16.0 - 2026-11-28

### Added
- Keyboard settings offer a Space key for the key bar among the Editing keys, so you can type a space, or Ctrl+Space, without the keyboard.
- The key bar can have Shift+Tab, Delete and Paste keys, chosen in Keyboard settings, and shows Page Up and Page Down as icons. Paste pastes as the pane menu's Paste does.
- A working tab whose program reports how far it is (OSC 7501 progress) shows a green pie on its tile in place of the logo and the working dots, in the sidebar, the overview and under the panes.
- A screen reader says a progress pie's percent with the row, "Working · 30% · …", when it reaches the row, and keeps quiet as the percent changes.

### Changed
- The key bar spans the pane column, rounds as the panes do, and shows Tab, Enter, Shift and Space as icons. On a narrow upright screen its keys wrap into two rows instead of shrinking.
- The key bar's icons are a little larger, and in the Compact pane style the bar keeps a small gap above the keyboard instead of touching it.
- With the eye on, the sidebar lists the busy and finished tabs of every remote in one list: Blocked, Failed, Working, Done. The newest comes first, and a tab that moves slides to its new group.
- In the eye's list a row shows its session and how long ago it changed state, such as now or 7m. A waiting or failed tab shows what it waits for and its program's message in a box under it.
- In the eye's list a working tab shows its program's message in a capsule under it. New words roll up into place, and words too long for the row rest a moment, then scroll.

## 2.15.1 - 2026-11-28

### Changed
- The layers behind a split tab's tile show its other panes' programs, such as Claude Code's orange behind bash, and stand straight above the tile as in Rex for Mac. A screen reader says the mix.

### Fixed
- In landscape with the keyboard up, the sidebar's Filter field keeps its row and a screen reader's focus: the toolbar and This Device scroll with the list. A short sidebar's notices go under it.
- With a keyboard in use, the screen reader no longer jumps back to a control higher up when a list scrolls, so Notifications settings can be read through to the Work started alerts.
- At a large text size, notices no longer cover the key bar. When they do not fit, the upload and error notices wait behind newer ones, Undo stays, and a notice that comes back is not read twice.
- A screen reader says each highlight color in Appearance settings in its place, such as Blue, 2 of 8, instead of out of order.
- A screen reader names each choice of Pane style, Size and Overview, and each highlight color, even when the page's header covers part of it.
- A screen reader says the chosen highlight color once, on its swatch, instead of first beside Highlight color.
- A screen reader says the value of Sound volume and Font size once, on the slider, instead of first on its own and then again with the slider.
- A screen reader names Add Remote… and a server found on the tailnet in the sidebar even when the Filter field covers part of the row.
- A screen reader says a remote's connection in the sidebar once, such as connection failed, instead of saying it again for the dot beside the name.
- A screen reader reaches the program icon in the caption under the panes where it is on the screen, before the tab's name, instead of last after the key bar.
- A pane is named the same way everywhere: closing it, the hardware keys' pane picker and a minimized pane's capsule say zsh or Terminal instead of Block 9ac42573, and a moved pane shows its name.

## 2.15.0 - 2026-11-28

### Added
- While a pane is full screen, the command palette offers Full Screen Pane for each other pane of the tab, so you can switch the full screen pane from a hardware keyboard.
- An image inserted from the keyboard, such as one from Gboard's clipboard strip, is now sent to the remote, and its path is typed into the pane, as Paste does for a copied file.

### Changed
- The command palette's Focus Pane and Full Screen Pane commands name each pane as the minimap's picker does, such as Pane 2 · zsh, so a pane without a title is no longer just Pane 2.
- A pane whose program Velo has not heard of yet is named Terminal in the minimap's picker and the command palette, instead of Tab or an ID the server gave it, such as Block 9ac42573.

### Fixed
- A floating pane made full screen from the menu now shows Full Screen and the minimap in the caption. The minimap draws floating panes over the tab's layout, so you can pick them or swipe to them too.
- With seven or more panes side by side, the full screen minimap's picker no longer cuts off the last ones. It scrolls instead, keeps each pane big enough to tap, and opens on the full screen pane.
- In the full screen minimap's picker, a pane that a floating pane covers, or leaves too narrow to tap, now also shows in a row under the map, where you can tap it.
- The full screen minimap shows which pane is full screen even when a floating pane lies over it.
- The full screen minimap's picker no longer covers the caption on a phone held sideways. It fits the room above the caption, or opens under it where there is more room, and scrolls.
- A pane no longer stays blank, and Velo no longer stops responding, after you come back to it from another app while the keyboard was up.
- The front of a tab's tile in the sidebar shows the program of the pane you have selected, such as zsh beside a Claude Code pane. A report from another pane still puts its dot on the tile.
- A screen reader says each menu button in settings once, such as Sound: Attention, instead of also saying the choice shown. Rows such as Channel no longer say their name again before the button.
- A screen reader also says the alert rows in Notifications settings, the keys in Edit order, Compose's attachment and the SSH key's buttons once, without the words shown.
- A screen reader says each part of a sidebar tab row once: the program and panes, the tab's name, its state and folder. SSH details' Forget buttons are also said once.
- A screen reader says the release found on About's Updates row once, instead of also saying it as the row's state.
- A pane whose drawing gets stuck no longer makes Velo stop responding when you leave the app or the pane closes, and the pane draws again when you come back.
- Upload and error notices now show a whole line in landscape with the keyboard up, and sit under the sidebar's Filter field instead of over it and the rail.
- A screen reader says Compose's Draft field once, instead of saying its name twice.
- In landscape with the keyboard up, two or three notices at once now sit side by side above the key bar, so at the default text size none covers it or runs under the keyboard.
- Notices in the sidebar no longer cover its Filter field with the keyboard up, and a screen reader reads a notice once when the sidebar opens, closes or the keyboard moves it. Error notices say so.

## 2.14.0 - 2026-11-27

### Added
- Spread two fingers fast on a pane to make it full screen, and pinch in fast to split the tab again. An outline shows where the pane goes before you lift; slow pinches still change the text size.
- While a pane is full screen, a minimap at the end of the caption shows the tab's panes and which have news. Tap it to pick another pane, or swipe across it for the next one.

### Changed
- The key bar's keys are now rounded keys of one width that share the bar's whole width, as on a touch bar; a key turns a step lighter while you hold it.

### Fixed
- A screen reader names the keys on the key bar and the Keyboard settings chips in full words: Control, Escape, Page Up, Page Down, Minus, Pipe, Slash and Tilde.
- The This Device dot in the sidebar tells a screen reader the Tailscale settings page's word for the node's state, such as Connected, instead of Node Running.
- The This Device dot also turns orange and says Paused while Android holds the network back, and is blue, not orange, while the node starts, as on the Tailscale settings page.
- The tap gesture menus in Keyboard settings now also say Escape to a screen reader, as the key bar does.
- The Tailscale dot in Remotes settings has the Tailscale settings page's colour in every state, such as blue while the node starts, as the sidebar's dot does.
- While Android holds the network back, the line under This Device in the sidebar says Paused, as its dot does, instead of Running.
- A screen reader says the state of This Device in the sidebar once, in its dot's word, such as Connected, instead of twice.

## 2.13.0 - 2026-11-27

### Added
- Paste now sends an image or file copied in another app, such as a browser, the gallery or a file manager, to the remote and types its path into the pane, as Compose's attachment does.

### Changed
- Swiping through the tab overview is smoother on Android 14 and later: while the cards move, each shows a picture of its panes, and the phone puts the screen together with much less work. The panes are live again as soon as the cards stop.

### Fixed
- A tab running OpenCode is named after its conversation, without the "OC | " that OpenCode puts before the title.

## 2.12.5 - 2026-11-27

### Added
- A tab running OpenCode now shows OpenCode's tile in the sidebar, under the panes, in the overview and on the rail's wheel.

### Changed
- Velo's own code is now compiled ahead of time with the app's profile, as the libraries' code already was. Once Android has compiled the app (usually overnight while charging), screen updates take a few percent less of the main thread's time, and rebuilding the screen after a change takes about a fifth less.

### Fixed
- The command Velo gives to compare a host's SSH key fingerprint now also works in Termux, which keeps its host keys in its own folder instead of /etc/ssh.

## 2.12.4 - 2026-11-27

### Changed
- When Velo finds no Rex server on the tailnet, the start screen now also says to run rex server tailscale on and to turn on the tailnet's MagicDNS and HTTPS certificates.
- When a Rex server lets in only its owner, Velo now says the owner must allow tailnet members, on the start screen and when the server refuses the connection.
- A terminal whose program only changes its title, rings the bell or switches a mode no longer redraws its screen, so the phone does less work while an agent updates its title many times a second.
- A new title no longer rebuilds the whole screen: only the tab's name is drawn again where it is shown. While an agent updates its title, the app's main thread does about a quarter less work.
- Drawing new characters, such as a screen of Korean text or the text at a new size, no longer holds up the terminal: output keeps arriving and the screen keeps answering a finger while the characters are drawn.
- Switching tabs shows the text sooner: characters one tab has drawn are not drawn again for another, or for the same tab when you come back to it. On a slow phone, coming back to a tab drew its text in about 100 ms, and now takes a few.
- After Android closed the app in the background, tabs that were not on screen fill in within a few seconds of the server letting go of the old connection, instead of up to 15 seconds later. Until then they and their overview cards still show an empty terminal, for about two minutes; that wait needs a change on the server.

### Fixed
- A tab whose report names an agent keeps that agent's tile after you have seen the report. Only its dot goes away, so a Claude tab no longer turns back into node once you have looked at it.
- A tab running Gemini CLI now shows Gemini's tile instead of node's, and a search for Gemini in the sidebar finds it.

## 2.12.3 - 2026-11-27

### Fixed
- In the caption under the panes, the tab's tile sits on the title's line, with the usual small gap before the title.
- The tab's name under the panes now follows the UI size you choose in Settings. Pinching a pane no longer makes it larger or smaller.
- The overview's cards and the rail's tab wheel show each program with the same tile as the sidebar, and a tab that waits for you shows its orange dot in the overview too.
- omp and pi tabs show their programs' own marks on their tiles instead of letters.

## 2.12.2 - 2026-11-26

### Security
- A notification you can answer marks its text as the program's report and shows the last lines on the pane's screen. An answer is not sent once another program is in front in the pane.

## 2.12.1 - 2026-11-26

### Security
- A server can no longer close Velo, or make it read memory it should not, by sending a damaged certificate or handshake message when you connect.
- A saved SSH password is sent only to the host whose key accepted it. Forgetting a host key in SSH details also forgets the passwords saved for that host.
- A link that a program in the terminal hides under other text, or under blank space, now shows where it goes and asks before it opens.
- While Velo waits for you to log in to Tailscale, the login address no longer appears in the device log, where someone reading the log could open it before you and log in to their own tailnet.
- A file you tap in the terminal can no longer fill your phone: Velo stops the download once the file is larger than the server said it would be, or larger than 256 MB, and tells you so.
- A tap on a link to the remote's own localhost asks before it forwards a new port to this phone, and a forwarded port serves at most 64 connections at a time.

## 2.12.0 - 2026-11-26

### Added
- On a wide enough screen, such as the unfolded Fold8 held upright, a pin button at the top of the sidebar docks it beside the panes or undocks it.

### Changed
- Settings shows the Tailscale logo, as the start screen does.

### Fixed
- Korean, Chinese and Japanese characters and emoji under the block cursor show in full, not cut in half.

## 2.11.1 - 2026-11-26

### Fixed
- While Velo waits for you to log in in the browser, Cancel takes you back to the login step.
- English typed on the on-screen keyboard reaches the terminal letter by letter, so completion in programs such as Claude Code works while you type.

## 2.11.0 - 2026-11-26

### Added
- A short splash plays when Velo starts. With animations turned off, it shows its last picture without moving.
- When a computer you picked takes a while to open, the start screen shows that it is opening, with Cancel.
- On an unfolded Fold the sidebar can stay beside the panes: choose Dock Sidebar Beside Panes in the command palette.
- The rail shows which tab of the session you are on, such as 2 / 4.

### Changed
- Velo has a refreshed look: new colours, cards, controls and spacing on every screen. Menus no longer dim the screen.
- Tabs in the sidebar show their program's logo, stacked for a tab split into panes, with a dot for a result you have not seen yet.
- Every key of the key bar fits on a phone's screen.
- The start screen shows its three steps with the current one's card, side by side on the unfolded Fold.
- On an unfolded Fold, Settings keeps its categories beside the open page.
- Updates shows what a new version brings and when Velo last checked. Open source licenses lists the program logos.
- Add Remote… is the last row of the saved remotes, and Add Remote scans a QR code from a button in the address field.

### Fixed
- License texts in Open source licenses flow to the width of the screen instead of breaking lines in the middle.

## 2.10.1 - 2026-11-25

### Changed
- Codex tabs show a C on their white tile instead of an X.

## 2.10.0 - 2026-11-25

### Added
- A dot on Settings tells you when an update is ready.
- Velo shows what changed in a new version before you update.
- Settings, About, Open source licenses lists the software Velo is built with and shows each license, offline.

### Changed
- Velo checks for updates automatically. You can turn this off in Settings, About, Updates.

## 2.9.19 - 2026-11-25

### Fixed
- Cells keep the proportions of their font, so Hangul in D2Coding and in imported fonts with narrow letters no longer looks flat.

### Changed
- Releases are now built and published by GitHub Actions.

## 2.9.18 - 2026-11-25

### Added
- The first public build of Velo.

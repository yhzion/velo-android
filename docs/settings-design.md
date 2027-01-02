# Settings design

Settings lists six categories in this order, [Interface](#interface), [Terminal](#terminal), [Keyboard](#keyboard), [Notifications](#notifications), [Remote Hosts](#remote-hosts) and [General](#general). Changes apply immediately unless a dialog asks for confirmation or a page offers Apply. The measurements below describe Compose layout, not physical screen pixels. See [Design tokens](design-tokens.md) for colors, typography, and reusable components.

## Panel and navigation

Settings opens over the current screen and respects safe areas. With both window dimensions at least 600dp and room for both columns, the category list and the open page scroll separately. Interface opens first unless a route selects another page. Tapping outside the sheet closes it. In a smaller window, or when larger text leaves too little space for the page, the list and page take turns. The compact header leaves at least one touch target for scrolling when two targets fit vertically. In very short windows a long page title can end in an ellipsis between the Back and Close buttons. Changing category leaves its subpage. Back goes up one level or closes settings at the top. Close Settings always closes the whole panel.

The sizes below refer to Medium. The original SetNav and Set* boards predate the current controls.

- **Categories.** A 20dp line icon and the name share a single row. The selected page uses the navigation column's selected fill, a semibold label, and a trailing chevron. The keyboard focus outline moves separately. General's update dot continues to signal an unread update.
- **One column.** The list includes a short description and a disclosure chevron on every row. The page header has a back button and a close button. It grows with a wrapping title. The page has 16dp side margins.
- **Two columns.** The sheet has 8dp outer margins and an 820dp width limit. The sidebar starts at 236dp. `settingsListWidth` measures the widest selected title and its symbols, including the update dot. It reserves room in the detail column for switch labels and color choices. Changing categories keeps the divider still. The page has 24dp side margins.

The header, detail page and single-column list use the opaque `sheet` surface. The expanded category column uses `settingsNav`, which shares `sidebar` in Dark and has its own light surface in Light. Menus and confirmations use `overlay`. Group cards use the current surface's `raised` fill. A glass border or small glass control does not make the entire sheet translucent. Use `onAccent` and `onDanger` for text on their respective fills.

### Search and state

**Search** uses the same field as the main sidebar. It sits above the categories in both layouts. `SettingsSearch` matches English and Korean names, synonyms, captions, fixed hints and locations, ranking exact names first. A query is also tried without its spaces against a row's lines without theirs, so a line is worded so that it forms no other key across a word boundary: the Tint with theme note once read “does not apply”, which let a search for “tap” find that row. Results replace the categories, not the open detail on the wide sheet. A hidden choice explains what it needs: **Switch action** goes to **Rail position** until it is Dynamic. Remote settings appear per eligible saved remote (SSH only for routes and host keys), or point to **Add Remote…** when none qualifies. A remote name or address opens that remote's details.

A result or `rex://settings` link opens the destination before scrolling. `Modifier.shownSetting` brings the named row into view and briefly marks it, even on a repeat jump. A page-only jump requests the top instead. The old workspace link opens Interface. Legacy row tags follow their controls. For example, `appearance-capsule-corner` reaches Minimized windows and `appearance-keep-screen-on` reaches General › This device. An incoming link waits for open overlays. Escape dismisses the top overlay first, then clears a visible search, goes up a page, returns from a folded category to Home, or closes Settings.

`SettingsSession` owns the category, level, license and remote IDs, search and pending jumps above the layout split. Its saver restores the route, query and link generation on activity recreation. The saved names `Workspace`, `Remotes` and `About` identify Interface, Remote Hosts and General. An old `Appearance` category restores to Interface. A recognized subpage takes precedence, so Terminal font and Cursor restore under Terminal. A saved Highlight color page or an old `highlight-color` link opens Interface.

The same detail composition moves across the fold. The Tailscale control-server draft, for example, stays with the page. Manual navigation preserves page scroll positions. Session slots keep the Add Remote draft, SSH key form and update controller across page changes. The session scope lets key work and downloads continue off-page, not beyond closing Settings. Slots are not restored by the route saver. A slot made with `retained = true` (the Add Remote draft and the SSH key form) also goes on in the activity Android makes again, in memory only (#1367), and so does what is typed in a page: the control server, a jump host, the default folder.

## Shared controls

Small, Medium (default), and Large use scale factors of 0.72, 0.85, and 1.0. The redesign gives its sizes at Medium: a settings row is 60dp at Medium, so 50.8 at Small and 70.6 at Large; a 20dp inset at Large becomes 14.4, 17, and 20dp. Typesetting stays at least 11sp, line height follows the resulting text size, and Android's font scale still applies. The terminal font size is independent.

| Control | Layout and behavior |
| --- | --- |
| Section and group | Headings align with the row text. Each group uses `raised` and a 12dp radius at Medium. Inset dividers separate its rows. The tap target reaches the sides. |
| Labeled row | `SettingLine` measures the available width. It puts values, summaries and controls below the label when they need their own line. Captions stay with their titles. Slider values keep the entire number together. When space runs short, the Tailscale status, SSH key actions, license badges and the update check button move below the text. Device addresses wrap across lines. |
| Segmented choice | A short set of choices shares one track. A check and a lighter fill identify the selection. When the labels do not fit, the same radio choices form a vertical list. Check space is reserved before selection. |
| Switch | The entire row operates one switch (`SwitchRow`). The track is 51×31dp at Medium; position and color both indicate state. |
| Slider | A 48dp target with a 4dp track and 28dp thumb at Medium. Supports tapping, horizontal dragging, arrow keys, and accessibility value actions. |
| Button | Buttons have a minimum 48dp target; words alone and a row's 44dp button lay out at their drawn height and keep the target through hit testing. Primary actions use an accent fill; a destructive button on a page is a red outline, a removal in a row red words, and a destructive confirmation in a dialog a red fill. Navigation chevrons follow reading direction; terminal keys represent physical directions. |
| Text field | `VeloTextField` keeps its label visible after typing and reports validation errors below the capsule-shaped field. |
| Menu | An inline value and a down chevron open a checked list. The button keeps a 48dp minimum touch target. Menus scroll and move above the button when necessary. Back and outside taps dismiss without choosing. |
| Confirmation | Centered over a scrim, with 8dp outside margin and a maximum width of 386dp at Medium. Content scrolls while Cancel and the confirming button stay at its lower right. Cancel, Back, or an outside tap requests dismissal; editors can ask before discarding a draft. |

### Shape and touch area

`segmentRow` works in device pixels. It measures each label at the current UI size and Android font scale and reserves space for the check and any in-use mark. The preferred visible track is 40dp at Medium. It grows to hold taller text. Round the inset once (3dp at Medium), then subtract twice that inset from the track height to get the selected height. Both backgrounds use `Capsule` and share a center line. Every cell stays at least as wide as its height. This gives the two ends concentric arcs at fractional screen densities.

Every radio target is at least 48dp in both directions. Extra hit space stays outside the visible track. The ripple is clipped to the face. For long menus such as Undo Close lasts and Bold text uses bright colors, the current value opens the list. The saved values and their effects are unchanged.

The [concentric corner guidance](https://developer.apple.com/videos/play/wwdc2025/356/) describes the geometry. Android documents the [percentage shape](https://developer.android.com/reference/kotlin/androidx/compose/foundation/shape/package-summary) and [minimum touch targets](https://developer.android.com/develop/ui/compose/accessibility/api-defaults). `SegmentGeometryTest` covers pixel rounding and fitting. `ControlsEdgesTest` samples points around the rendered arcs and checks keyboard focus.

## Interface

### Appearance

**Size** changes interface typography and spacing. The [terminal font size](#typography) has its own control.

**Color scheme** offers Auto, Light and Dark. Auto follows Android's current light or dark appearance. Choosing Auto clears Velo's app override on Android 12 and later. Light and Dark keep the chosen appearance as the system changes. The workspace sidebar, the space between and around the panes and the overview backdrop follow the chosen appearance too, as they do in Rex for iOS since build 1868 (7 November 2026, #1113); until then Velo kept them dark in Light. The splash and the start screen stay dark. Keycaps retain their colors. The [terminal palette](#colors) follows it with one look for Light and one for Dark (#1116); with **Tint with theme** on, those surfaces take that look's tint (below). Search highlights are independent of this setting.

Velo keeps the saved choice across updates and restores. A fresh install starts on Auto, including a new Android user or work profile that installs an existing package. If no choice is saved, Velo keeps Dark when it detects an upgrade, finds previous Velo data or cannot verify the installation times. The retired `colorScheme` key does not select a mode.

**Tint with theme** says “Workspace and Settings take the look’s tint.” The pane headers, key bar strip, rail, workspace sidebar, backdrop, and Settings sheet take the tint of the terminal look applied to the current appearance. This includes Settings navigation, the detail page and its cards, and the modal header in both layouts. The focused pane's outline follows the tint too. Tint is on by default on a fresh install or after an update if no choice was saved. If you turned it off, the update keeps it off. The choice stays on this phone. With Auto it follows Android, and the other appearance's look is not consulted. While the current appearance uses Server colors, the switch is disabled and shows off; it says “Tint has no effect while this appearance uses Server colors.” The saved choice returns when a look is applied. Settings menus and dialogs, keycaps, and terminal search highlights keep their own colors. [Design tokens](design-tokens.md) gives the rules.

In Dark, the tab title strip below the panes uses the tinted pane chrome; the gaps around it still use the workspace backdrop. In Light the title already lies on the tinted backdrop.

#### Color scheme on devices

Checked for #1107 on 19 and 20 December 2026. The initial matrix used a debug build of `5417e6e6` (2.49.3) under its own id, `io.github.yhzion.velo.appearance`, paired to an isolated local Rex server with sample text. The emulator-only follow-up used `33657948` under the separate id `io.github.yhzion.velo.tintfold`, also with a local sample session. [media/appearance](media/appearance/) holds window-size sheets, start screens, and captures of the system-mode, palette, keyboard and hinge checks.

| Platform | Surfaces | Result |
| --- | --- | --- |
| API 37 fold emulator (Pixel 9 Pro Fold image) | scrcpy virtual displays, then its own display for the hinge and for an inner-landscape rerun with a size and density override | The workspace, sidebar and Settings sheet were checked in Auto, Light and Dark. The saved Auto choice was checked separately in inner landscape: mean rail RGB 228/232/234 under the light system, 31/36/38 after system night mode and at a dark cold start, and 228/232/234 when Android returned to light. The cover-landscape rerun also shows the light → dark → light sequence. On the emulator's own display the workspace kept its choice through folded, half-opened and unfolded states. |
| Galaxy Z Fold8 (Android 17) | scrcpy virtual displays | The workspace, the sidebar and the Settings sheet follow Auto, Light and Dark in all four postures: at a cold start, after a live switch and after switching back. Auto followed Android's dark mode while the app was in front and at the next cold start. |
| API 30 emulator (Pixel 5 image) | scrcpy virtual displays, and its own display under a size and density override for the keyboard and the fixed-choice check | The same, apart from the launch window below. On its own display (cover portrait), the rail's Keyboard button raised the IME on the first press from hidden in Auto, Light and Dark, and a fixed Light or Dark choice held while the system night mode flipped the other way. |
| API 36 emulator (Pixel 5 image, Android 16) | its own display under a size and density override (cover portrait) | A fresh start screen followed Auto, Light and Dark and then paired with the local server. The workspace, sidebar and Settings sheet followed Light and Dark at a cold start, after a live switch and after switching back (rail mean RGB: light 231/235/239 → live switch dark 20/24/26 → restore light; dark the reverse). Auto followed the system: light workspace and Settings sheet under the light system, live switch to dark on system night (19/23/25) and back to light on restore, and a dark cold start under the night setting (20/24/26 settled). |
| API 31–34 emulators (Pixel 5 images, Android 12–14) | their own display under a size and density override (cover portrait), replaying the API 36 tap points | Fresh start screens and pairing ran on each. The workspace, sidebar and Settings sheet followed Auto, Light and Dark at a cold start, after a live switch and after switching back; rail mean RGB matched every state on all four APIs (e.g. API 31 light 231.5/235.5/239.3 → live switch dark 19.2/23.3/25.2 → restore light), and Auto followed the system night toggle and cold-started dark under it. |
| API 35 emulator (Android 15) | its own display under a size and density override (cover portrait), using Lavapipe after two earlier emulator crashes | The paired workspace and Settings sheet followed Auto, Light and Dark across cold starts and live switches. In a separate run with the saved choice checked, Auto's rail changed from 231/235/238 to 21/25/27 when Android turned dark. Fixed Light kept a light rail (231/235/239) with Android dark, and fixed Dark kept a dark rail (21/25/27) with Android light. Under the light system the rail's keyboard button opened the IME from hidden on the first press in all three choices; Back dismissed it. |

A fresh install opened on Auto. An in-place update of the test app with its data cleared, and the app's data without the choice's key, each came up on Dark on the API 37 and API 30 emulators (`api37-start.png`, `api30-start.png`).

**Published upgrade.** On API 35, an in-place update from `2.47.0-edge.1` (before Color scheme) to `2.50.0-edge.1` kept Android's first-install time. Under the light system, the updated build showed Dark selected; a fresh install of the same APK showed Auto selected and a light Settings sheet. The original arm64 release APKs had the same signer and ran through the emulator's native bridge. The check mark and selected cell establish the selection; the accessibility dump did not mark the options selected. [Upgrade and fresh-install captures](media/appearance/api35-published-upgrade.png).

**Dark independent of the terminal palette.** With the Light slot on Paper (a light look) and the Dark slot on Eclipse (a dark look), switching Color scheme left each slot's own look on the panes: white panel background under Light and `#030409` under Dark. Applying a look to the other appearance sent nothing to the panes. (Checked on the API 37 fold emulator with `io.github.yhzion.velo` at 2ebf0943, two panes in one tab, Tint with theme on.)

**Virtual geometry is not a fold.** A scrcpy virtual display gives the app the pixels and the density of a Fold8 posture (cover 1248×1972, inner 1848×2448, each with its rotation, at 360 dpi) and nothing else: no hinge, no `FoldingFeature`, no system bars and no launcher. Each posture on a virtual display was a cold start of its own with the same saved choice, so it shows the choice under that size and not a change of posture. The Fold8's `uiautomator` clips bounds at x = 1848 px, so its two landscape postures kept their dp size with pixels and density scaled together (cover landscape 1775×1123 at 324 dpi, inner landscape 1836×1386 at 270 dpi).

**Emulated hinge transitions** ran on the fold emulator's own display. In Auto, Light and Dark the workspace kept its choice on the inner screen, on the cover screen after the fold, half-opened and after unfolding, in one process (`api37-hinge-auto.png`, `api37-hinge-light.png`, `api37-hinge-dark.png`). Folding shows the keyguard on the cover screen first; there is no credential there and it was dismissed before each capture. This tests the emulator's hinge, not the Fold8's hardware.

**Recreation.** An `ActivityRecord` token can survive a relaunch, so the checks below use the client `Local Activity` identity and `mCurrentConfig`. On the API 37 fold emulator, changing the system font scale (1.0 → 1.25 → 1.0) recreated the activity both times (debug build `2ebf0943`, client identities `af72409` → `c28338e` → `65682c8`, same process). The open Color scheme page was restored after both recreations.

On the same emulator with the separate debug package at `33657948`, changing only the app locale from the default `en-US` to `en-GB` and clearing the override recreated the activity both times (`27ed927` → `bddbf39` → `70e0dc`, same process). The open Interface page and saved Dark choice survived both changes without reopening Settings. In a separate Dark run, the emulated fold, half-open and unfold kept the same client activity identity and the same Settings page. Neither result establishes what happens on the physical Fold8.

With Don't keep activities active on a disposable API 37 Fold emulator, Android reported the activity as `DESTROYED` after Home. Relaunching debug build `33657948` with the `MAIN`/`LAUNCHER` intent created a new client Activity (`f0cb3b2` → `65c3570`) in the same process and restored the open Interface › Color scheme page and saved Dark choice. Writing `always_finish_activities` alone did not activate the mode on that guest; the check ran after rebooting it and confirming `mAlwaysFinishActivities=true`.

**Fixed choices while Android changes.** With Light saved, the workspace and the Settings sheet stayed light while Android turned dark, and with Dark saved they stayed dark while Android turned light (`api37-fixed-under-system-change.png`, inner landscape on the API 37 emulator). On the API 30 emulator's own display (cover portrait) the same held: Light saved with the system in night mode kept a light rail (mean RGB 231, 235, 239), Dark saved with the system in light mode kept a dark rail (20, 24, 26). The same captures on the Fold8 did not complete.

The emulator-only follow-up repeated the fixed-choice check on the API 37 Fold emulator's own displays in portrait and landscape. For each of Light and Dark, the Settings page kept its appearance when Android changed mode on the inner display, while folding to the cover display, and when Android changed mode again on the cover. After closing Settings, the workspace kept the choice on the cover and after unfolding. All 24 sampled Settings and workspace frames matched the saved choice. The client Activity stayed the same across each fold and unfold. [Fixed choices across emulated folds](media/appearance/api37-fold-fixed-choices.png).

**Android 11 differs at the launch window.** From Android 12 the launch window is the system splash on `velo_splash_background`, dark in every choice. On Android 11 it is the theme's window background as the system resolves it: `#F0F2F6` on a light system also when Dark is chosen, so a cold start in Dark shows a light window until the app's first frame. Android 11 has no per-app night mode, so Light and Dark hold through the app's own palette there and not through Android's app override.

**The keyboard belongs to the input method.** Gboard stayed light on the API 37 emulator in every choice, and the Samsung keyboard on the Fold8 was light under a light system in every choice, under a Dark app too. On the Fold8 the keyboard came up on the second press of the rail's Keyboard button, never on the first, and in some postures not at all within three presses (`fold8-ime.gif`, `fold8-ime-cover-portrait.png`). On the API 37 emulator a tap in a pane already raised the keyboard, so the next press of the rail button hid it and the one after raised it again — a toggle rather than a failed first press. On Android 11 scrcpy cannot show a keyboard on a virtual display; on the API 30 emulator's own display (cover portrait), with the keyboard hidden, the first press of the rail's Keyboard button raised the IME on the first press from hidden in Auto, Light and Dark (`mInputShown` false → true in `dumpsys input_method`).

**System bars on display 0.** In the original API 30 and 35 cover portrait captures, the window manager reported both light-bar appearance flags for the app in Light, including fixed Light while Android was dark. The flags request dark icons; they do not prove which glyphs the system draws during a swipe. The transient status bar drew white glyphs on a darkened strip in both appearances: white-to-strip contrast in the Light workspace was 3.51:1 on API 30 and 3.96:1 on API 35. On API 35 the gesture handle drew dark in Light and light in Dark, including fixed choices opposite Android's mode. [Status and API 35 navigation crops](media/appearance/api30-api35-system-bars.png).

The API 30 rerun captured both navigation modes with Auto, Light and Dark under both Android modes. Once revealed, the gesture handle measured 3.41:1 in Light (`#353739` on `#86898F`) and 17.62:1 in Dark (`#EBEBEB` on black). With three-button navigation the Home glyph measured only 1.30:1 and 1.37:1 against the two sampled adjacent backgrounds in Light, and 7.48:1 and 4.19:1 in Dark. These are settled-frame measurements of the system glyph and the rendered background, not a contrast claim for the whole reveal animation or every button. [API 30 navigation crops](media/appearance/api30-navigation-contrast.png); the low-contrast case is tracked in #1212.

The #1212 fix keeps the Android 11 buttons light during immersive reveal. In Light Settings with three-button navigation, a faint, flat shade marks the navigation edge even while the buttons are hidden. It does not move controls or extend to the menu above Settings. On the same API 30 emulator, the three buttons reached at least 3:1 in the sampled workspace and Settings frames, including fixed Light while Android was dark. With Android set to light and three-button navigation enabled, a rail Keyboard tap opened the IME from hidden and Back dismissed it in all three app choices. These are settled emulator observations, not results for all animation frames or physical devices.

**Tint on the fold emulator.** With a separate debug package at `33657948` and a local sample terminal, the same Settings page stayed open from inner display (2076 × 2152) to cover (1080 × 2424). Dark with Harbor drew the title strip and Settings header at `#05111F` on both displays, with `#000000` gaps above and below the strip. Light with Linen drew the title on the `#ECE4D6` backdrop and the header and detail surface at `#F9F1E3`. The light Appearance card stays white; its text and controls use the sheet palette. [Paired Fold captures](media/appearance/fold-emulator-tint.png).

On that build, with Android set to light and the IME enabled for the emulated hardware keyboard, one press of the rail's Keyboard button opened the IME from hidden and Back dismissed it in Auto, Light and Dark on the cover and inner displays, in portrait and landscape (12 sequences). At system font scales 1.0 and 1.3 on the inner display, the chosen Light or Dark cell showed its check, the Tint switch was off and disabled under Server colors, and the address screen showed a focus ring and an inline error for an invalid address without submitting it. These are representative controls, not coverage of every focus or error state. [Settings and address control states](media/appearance/fold-emulator-controls.png).

**Additional Android emulator coverage.** On API 31–36, the cover-landscape, inner-portrait and inner-landscape geometries each matched all 15 Auto, Light and Dark Settings and workspace samples: 270 frames across 18 API and geometry combinations. The samples check the Settings sheet and workspace rail during a system-mode change, at a cold workspace start in system Dark, and after returning to system Light. These were size and density overrides on display 0, not hinge tests. On API 31 and 32 the inner-landscape geometry was scaled to 2040 × 1540 at 300 dpi, preserving the dp size of 2448 × 1848 at 360 dpi. [API 31 and 35 example captures](media/appearance/api31-api35-appearance.png).

Gboard opened from hidden on the first rail Keyboard tap and closed on Back in 78 additional sequences with Android set to Light: three choices in all four geometries on API 31–34 and 36, plus the three geometries outside cover portrait on API 30 and 35. The check used Android's IME visibility and compared screenshots before and after dismissal. The API 30 inner-landscape check used the scaled geometry above with the emulated screen rotated. [API 36 Dark keyboard recording](media/appearance/api36-ime-transition.gif).

**Scope limit:** the final verification used emulators in place of further physical Fold8 testing. The earlier Fold8 virtual-display captures establish the layout at those dimensions, not real posture changes. The emulator results do not establish what happens to the activity on a physical fold, how fixed choices behave when the Fold8 switches system mode, or how touch and Samsung Keyboard work on that device.

### Toolbar

**Rail position** puts the workspace rail on the Left, the Right (default) or Dynamic, which keeps the side it was last moved to; choosing Dynamic from Left or Right keeps the rail on the side it was on. In Dynamic a **Switch action** row picks what moves it: Double tap rail (default), Hold sidebar button or Shake. Without a motion sensor Shake is listed but disabled with "No motion sensor on this phone", and a saved Shake shows as Double tap rail and stays saved. Choosing Left or Right hides **Switch action** without erasing the saved action, and the saved side stays until Dynamic is chosen again, which saves the side the rail is on then; these preferences stay on this phone only. The command palette offers only the move to the other side (**Move Rail to Left** or **Move Rail to Right**), flipping a fixed position to the opposite fixed side and changing only the saved side in Dynamic. The core (`native/src/input/RailSide.zig`) decides the side in use, what a flip saves, the side saved as the position changes, which switch action is active or shown, whether a picked action is saved, and why an action cannot be picked. The app asks which motion sensor the device has off the main thread at start-up; until the answer comes, the core counts a sensor as present, so a saved Shake shows as Shake.

**Customize tabs** opens a page with three groups. **Tab icons** holds the two [program icon menus](#program-icons). **Tab behavior › Overview** arranges tab previews in a Row or Grid. **Closing tabs** controls what happens to the session when its last tab closes.

**Session on last tab closed** is **Keep** (default: the session stays, with no tabs) or **Close**. With Close, closing a session's only tab (from the sidebar, a tab menu, the pane menu, the palette or the overview) closes the session. Where [Confirm before closing](#closing) asks first, it asks the session's question, which counts the tabs that end as the state is while it shows: a tab another device adds meanwhile makes it two, and confirming closes the session. A tab whose program ends never closes its session. This preference stays on this phone only.

**Four-finger full screen** (Customize tabs › Gestures) is on by default. Spread four fingers on the workspace to enter Tab Full Screen and pinch to leave. Switching this off leaves the rail, tab menu and palette commands available. Tab Full Screen keeps its state when switching tabs or opening the overview and does not change a tab's split layout or pane zoom.

#### Program icons

**Show colored icons** and **Shell icon color** are under Interface › Toolbar › Customize tabs › Tab icons. Both
are local to the device. They apply immediately to every connected remote and survive an app
restart. The activity supplies the available width and height before opening the Settings
dialog. Folding or unfolding keeps the current settings page and its selections.

- **Always** uses colour for every pane and tab. It is the default.
- **For active panes** uses colour for the focused pane of the tab on screen. A pane with a
  new report can come to the front without becoming focused.
- **For active tabs** uses colour for every pane in the tab on screen.
- **Never** keeps cards, artwork, the progress pie and badges neutral. The first letter
  stands in for a logo with no permitted neutral edition.

**Default artwork** uses the fitted colours. **Text color** uses the current surface and
text colours. **Accent color** uses the accent for the foreground. This applies to the catalog's
Shell group, including the generic terminal and the shell utilities. Bash, fish and zsh use the selected ink on their classic glass tiles.
Nushell keeps its supplied artwork, with the selected colour on the rim. Neutral
mode takes priority over both overrides. See [the catalog](../tools/rex-icons/README.md).

Layout reserves four layers and adds a count
for larger groups. Android's system animation scale governs motion. OS notification icons
are separate from the tab artwork.

### Panes

**Pane style** selects Comfortable (default) or Compact and updates pane padding.

The workspace outlines the pane that takes input. Changing focus moves the outline and leaves the terminal palette and app appearance unchanged. The keyboard pane picker labels this pane “(focused)”. TalkBack identifies it as the input target and offers **Make input target** on another pane. The theme supplies the outline. Velo leaves the former Highlight color preferences in storage and ignores them.

**Customize panes** groups two choices.

- **Splits & focus › Balance splits after opening or closing** is off by default. On, a split or a pane close made on this phone is followed by **Balance Splits** for that tab once the server shows the new layout. A split, close or divider drag made on another device, and a divider dragged on this phone, are left as they are. When that balance evens out a split that came with a ratio of its own, as another device's `rex split --ratio` makes one, a notice says so and how to keep such a ratio: turn this setting off.
- **Floating windows › Minimized windows** puts the minimized capsules in a corner: **Top left**, **Top right**, **Bottom left** (default) or **Bottom right**; the palette offers **Move Minimized Windows** to each corner. This choice stays on this phone only.

### Closing

**Confirm before closing** is **Never**, **Automatic** (default) or **Always**, as in Rex (#1333). It covers every close of a pane, a tab or a session made on this phone: from the rows and menus of the sidebar and of Activity, the pane menu, the command palette, and the overview's cards and session strip, **Close Other Tabs** and **Close Other Panes** included. What each choice asks about is `closeAsks` in `ui/SidebarModel.kt`; whether a pane's shell is at its prompt is the core's to say (`atPrompt` in [the state](native-core.md)). This preference stays on this phone only.

- **Automatic** closes at once only what Undo Close can bring back and what is known to hold nothing but shells at their prompts. It asks about the rest:
  - a program or a script that runs, also `bash deploy.sh`, which the server calls `bash`;
  - a pane for as long as Velo shows a report of it: working, waiting, failed or done, seen or not;
  - what is marked unread, and minimized panes;
  - two or more tabs or panes that would close together, and a session without tabs, since no undo is offered for those;
  - whatever Velo does not know: a pane that has not answered yet, a tab list that has not arrived, a shell started inside another, a Windows shell, and everything while the remote is not connected.

  A job in the background that reports nothing (`sleep 600 &`) and a script read into the shell itself (`source deploy.sh`) look like an idle prompt, so they close at once.
- **Always** asks every time. **Never** never asks, not even where a close cannot be undone; the line under the setting says that without Undo Close a close is final.

**Undo Close lasts** is **Off**, **30 seconds**, **1 minute** (default), **2 minutes** or **5 minutes**, Rex's range. Each core asks the server to hold a close for that time, so **Undo Close** can be asked for as long as the server keeps the close: the notice after a close stays as long as the close is held, with its Undo Close, and the command stays in the command palette and on its shortcut until the hold ends. A Rex server with control API revision below 33 (the stable 1.0.1 is one; Rex 1.0.2-preview.1 is not) knows only a hold of one minute: there **2 minutes** and **5 minutes** hold a close for a minute, and **30 seconds** holds it for 30 seconds. With **Off** a close shows no notice, **Undo Close** is not in the command palette, and the request asks the server for no hold. This preference is sent to every core (`setting{undoCloseSecs}`); a close already held keeps the time it was sent with.

## Terminal

Terminal has four groups, **Typography**, **Colors**, **Cursor** and **New Sessions**, each a heading over its card with the same spacing as the other categories. **Font**, **Terminal palette** and **Cursor** are rows of their cards that open their own pages.

### Typography

**Font** shows the current family and opens **Terminal font**. **Font size** accepts integers 8–24, with a default of 13. The slider saves the value as it moves and sends the final size to the terminal at the end of the gesture. The preview chooses a sample that fits in two lines at the actual cell size, leaving the next slider in place as line height changes.

**Line height** sets the spacing from 0.9 to 1.5 times normal (default 1.0).

#### Terminal font

Search matches font names by case-insensitive substring; **Monospaced** and **All fonts** filter without changing the selected font. The sample can wrap. It scrolls with the **Import font…** action and results, even in a short window with the keyboard open or enlarged Android text. Select a TTF, OTF, or TTC file in the Android picker. A successful import clears the search, chooses the appropriate filter, and applies the first imported font. A failure shows an error without changing the selection. A sample of the chosen font comes before **Import font…**. The list groups fonts as **Built-in**, **On this device**, and **Imported**, each name in its own font; a note under it says when it draws Korean or was imported. The selected row has a background and check. Loading disables selection and import, and the empty state changes from **Loading fonts…** to **No matching fonts** once loading finishes.

**Text style** chooses Normal or a separate bold, italic or bold italic face. Clear the search to see all matching rows again. Imports are limited to 32 MiB. Deleting an imported font asks for confirmation. Velo removes the file, clears style overrides that use it and restores JetBrains Mono if the normal face came from that file. It sends any changed selection to the terminal.

### Colors

**Terminal palette** is the first row of the Colors card and shows the look panes use in the app's current appearance. It starts at **Server colors** for new and existing installations (older stored “Remote default” entries normalize to it), in both appearances. Each pane keeps the latest theme received from its remote. Applying a look also tells programs that ask the terminal for its colors, as omp does when it starts, so they follow the look; a program that asked only at start-up may need a restart after the look or the appearance changes (#1158). A program that sets its own background keeps it. The sample uses a generic example, labelled **Example colors**. The preview always shows the same synthetic lines, selection, cursor and ANSI swatches. It reads no terminal content.

There is one look for each appearance, Light and Dark (#1116). The page opens on the appearance the app resolves to now. A **Light / Dark** segmented control at the top of the page (at the head of the look list in the wide layout) changes which one is shown, and a line under it names the look of each. **Use this look**, Undo, **Back to** and **Show in use** act on the shown appearance alone; its status line says whether the panes draw with that look now or when the app is in that appearance, and applying a look to the other appearance sends nothing to the panes. When the app's [Color scheme](#appearance) resolves to the other appearance, by the person's choice or by Auto following the system, every connection is given that appearance's look, and a connection that opens later is given it with its other settings.

The look list shows **Server colors** first, then only the saved looks and built-ins of the shown appearance's family: **Dark looks** (Harbor, Orchard, Ember, Eclipse) for Dark and **Light looks** (Linen, Glacier, Petal, Paper) for Light, each under its heading and the saved looks under **Saved on this phone**. A look can be applied only to the appearance of its family, and **Server colors** fits both; while the shown appearance holds Server colors, a note under the list says “Uses the colors the Rex server sends for each pane, which may not match this appearance.” Looks are cards with a small terminal sample. Tap a look to try it on in the pinned large sample without changing panes or saved settings; **Show in use** returns to the applied look. Tap any part of the sample — text, background, cursor, selection, the colored words or the 2 × 8 ANSI strip — to adjust a copy with that role selected. In adjust, each strip color is at least 48 dp wide and tall; where eight do not fit across, such as on a phone in portrait, the strip shows four rows of four. In adjust, the selected role shows its plain-language name and ANSI name, its hex value, contrast status and suggestions: an Original swatch, three darker and three lighter shades, and the same role from other looks. Text (Foreground) below 4.5:1 against the background blocks saving with a circle mark; any other role below 3:1 shows a triangle warning and can still be saved. **Make readable** / **Make clearer** offers a one-tap suggestion. While the hex field has focus, also with the keyboard up in a short window, the role, the reason a value blocks saving or is hard to see and its suggestion stay in view above **Cancel** and **Save…**. **Save…** asks for a name (1–32 characters, unique ignoring case, no leading or trailing spaces); the same name replaces a saved look, another name adds a new one. Saved looks can be renamed or deleted (immediate, with Undo) from their **More options** menu. An edit that turns a light look dark, or the other way round, says **This theme is now Dark** (or **This theme is now Light**) in the editor and saves as **Save as Dark theme** (or **Save as Light theme**); the saved look then joins that family's list, the page follows it there, and an appearance that used its earlier version keeps it.

The eight built-in palettes (Harbor, Orchard, Ember, Eclipse, Linen, Glacier, Petal and Paper) are original Velo color sets. No Rex theme files or third-party palette assets are bundled.

**Use this look** applies and persists the look for the shown appearance, sends it to open and future panes on all connections when that is the app's current appearance, then offers Undo in a snackbar and tags the previous look **Previous**. Whenever a previous look exists, the line under the sample shows a **Back to <previous look name>** link (at least 48 dp; TalkBack says “Back to <name>, the look panes used before”, or “the look Light used before” for the look of the other appearance). It stays after closing Settings and after a restart, and applies the previous snapshot exactly like Undo: persisted first, then sent. When panes use a newer version of the same look, it reads **Back to the earlier version of <name>**. Going back keeps nothing of the look panes used until then: no previous look remains, so if that look was saved again or deleted meanwhile, the colors panes showed are gone. The snackbar's Undo stays as the immediate shortcut. In the wide layout the look's name, **Adjust colors** and **Use this look** stay in view at any window height and the sample and the lines under it scroll between them; while a snackbar shows, the stage ends above it. Editing the look in use keeps panes on the earlier version (status line, card tag and snackbar say so) until you choose **Use this look**, which applies the saved version; this holds after reopening the page, **Show in use**, Undo, or a deleted look put back with Undo. A built-in look a later release has retuned is shown the same way until you choose it again. Applying **Server colors** removes the local override. The local core setting `terminalPalette` carries foreground, background, cursor, selection and ANSI 0–15 as packed RGB integers, or an empty array to clear. Indices 16–255 keep their remote or terminal defaults. Without a local palette a pane's default background and text are 2.48.0's: black and white until both are set by the server's theme or by a program (OSC 10 and 11), and kept as they were when one is unset again (OSC 110/111 or a theme without both). Undo of a local palette returns a pane to the colors it showed before. Programs can still use explicit RGB. Which appearance's look the panes draw with follows the app's [Color scheme](#appearance).

- **Improve text contrast** is on by default. Text whose color contrasts with its cell's background by less than 4.5 to 1 (WCAG 2.2, level AA) is lightened or darkened, whichever change is smaller, until it reads. The background is unchanged, and text that already reads is drawn as the program chose it. The rule is the core's (`native/src/term/Contrast.zig`, setting `textContrast`).
- **Bold text uses bright colors** offers Off (default), Always, In light themes and In dark themes.

### Cursor

The **Cursor** group's row shows the current style and opens the editor (#906).

- **Cursor style** picks Block (default), Bar, or Underline: the cursor's shape where a program asks for none. A program that asks for a shape, like Vim's insert bar, still gets it unless **Force style** (off by default) is on. A change shows in every pane on the next frame.
- **Thickness** sets a fraction of the cell or leaves it at Default. **Rounded corners** starts off. **Smooth movement** starts on; Reduce Motion suppresses the glide without erasing that choice. The page observes the system animator scale and sends the effective cursor setting again when it changes.

### New Sessions

**Default folder** is the folder a session made on this phone starts in, on every remote (#1335): from the sidebar, the overview, the command palette or a home screen shortcut. It is empty by default, and the field then shows **Home folder**: the request names no folder, and the server picks it. The path is saved, without the spaces around it, with the keyboard's Done, when the field loses the focus and when the page is left; until then no core hears it. A new tab still starts where its session's focused pane is.

Only a full path is saved, one that starts with `/` or with a Windows drive such as `C:\`. Any other shows an error under the field, and the folder saved before stays (`fullPath` in `native/src/rex/model.zig`). A server starts the session in the home folder for such a path without a word: it does not put the home folder in for `~`, and the phone does not know that folder. It does the same for a full path that leads to no folder there, which the line under the field says (measured on Rex 1.0.1 and 1.1.0-preview.3). The preference is kept on this phone and sent to every core (`setting{newSessionFolder}`).

## Keyboard

**Bar & shortcuts** opens Key bar and Macros. **Software keyboard** has three switches and opens Key feel & sounds. **Gestures** opens Tap gestures.

- **Open keyboard when a session connects** defaults to off. It opens the keyboard once, not whenever it closes.
- **Open keyboard from its button only** defaults to off, and says "A tap on a pane only selects it." On, a tap on a pane selects it and never shows the keyboard; the rail's Keyboard button still does (#654).
- **Show keyboard in tab full screen** defaults to off. Off hides the terminal's Android keyboard and Velo key bar in full screen. Hardware keyboard input, including composed text, still works, and search fields can still open the Android keyboard. On follows the existing keyboard settings.

### Key bar

- **Layout** is a segmented choice, **One row | Two rows**, above the preview. A small dot in the accent marks the layout this window uses (a screen reader does not read it), and the line under it says "This screen uses one row." or "This screen uses two rows." The core decides it (`KeyLayout.usesGrid`): two rows when the window is taller than wide and the one-row layout does not fit in one row at the minimum cap width; the fit is measured as the workspace's bar measures it (`keyBarOneRowFits`, the same legends and the same bar width). The page opens on the layout the window uses and stays on the one chosen, so an edit that changes which layout the window uses moves the dot and not the editor under the hand.
- **The preview** is the key bar as the workspace draws it (Velo keycaps, [Design tokens](design-tokens.md)), and it is always editable. One row is drawn at the page's width and scrolls sideways if it overflows. Two rows are drawn at the width the workspace last showed them (`twoRowWidth`, dp), or at this window's bar width while none is known; the caption "As on your last two-row screen · N dp" appears only when a width was saved. Columns past that width are dimmed (black 55 %) behind a 2 dp dashed accent line.
- Under the preview the keys the bar can show are drawn as keycaps in the Modifiers, Editing, Navigation and Function keys groups. Editing includes the shell symbols `$`, `&` and `>`. Function keys lists F1 through F12 in order. A key on the bar is fully opaque with a 2dp accent ring and a top-right check badge. A screen reader finds them as checkboxes with their full names ("Control", "Home").
- Hints, in the app's English, under the preview: one row "Long-press a key to move it. Drag it off the bar to remove it."; two rows, while the grid is still derived, "Starts as your one row split in half. Move any key and the two rows are kept on their own."; two rows, once edited, "Drop a key on another to swap them, or on an empty cell to move it. Drag it off the bar to remove it."
- **Split one row again** (two rows, once edited) asks **Split one row again?** before forgetting the saved grid; the two rows follow the one-row order again, split in half, and a polite announcement says "Two rows follow the one-row order again".
- The bar keeps one key at least. The last key has no Remove action; dropping it on the remove zone sends it back to its place with the Remove feel; its checkbox in the list rejects removal with feedback and a spoken and visible reminder to keep at least one key.

| Gesture | One row | Two rows |
| --- | --- | --- |
| Long-press a bar key (Android's long-press timeout) | The key lifts (1.08×, a 2 dp outline in the accent, the red while it is over the remove zone, and a shadow) and follows the finger. The pick up is felt (Lift) | Same. An extra dashed column appears at the right end while a key is held |
| Drag over the bar | The neighbours slide aside to open a slot (150 ms, decelerating) | The key under the finger gets a 2 dp accent outline; letting go swaps the two. Over an empty cell or the extra column the cell shows accent dashes on 14 % accent; letting go moves the key there and leaves its old cell empty. Crossing into another cell is felt (Cross) |
| Drag off the bar | The key list turns into a **Drop to remove** zone (1.5 dp dashes of `#FF6B61` on 10 % `#FF453A`); letting go there removes the key. Anywhere else off the bar the key stays where it was | Same; the cell becomes empty and no other key moves |
| Drag a key from the list onto the bar | Inserted where it is dropped (a key already on the bar moves) | Placed in the cell dropped on; a key there leaves the bar |
| Tap a key in the list | Adds it (`/` first, else before a trailing Backspace, else last) or removes it | Adds it to the first empty cell in reading order, else row 1 of a new column; or removes it, its cell staying empty |
| Hold a key near the bar's side edge | The bar scrolls that way when it overflows | Same, both rows as one block |
| Hold a key near the page's top or bottom edge | The page scrolls under the held key, the sheet's page included | Same |

In both layouts a change of where the key would drop, and coming over or leaving the remove zone, is felt (Cross).

A held key scrolls neither the bar nor the page until the finger has moved a touch slop away from where the key was lifted, so a long press that lands inside an edge band does not slide anything from under a finger that has gone nowhere. Nor does it scroll toward an edge the finger is leaving, so the page never moves against the finger. The core decides both (`Reorder.scrollArmed` and `Reorder.autoScroll`, [native core](native-core.md)); the sidebar's row drag follows the same rules. The page scrolls only as far as the preview and the end of the key list: toward the top until the preview is in view, toward the bottom until the end of the key list is (the remove zone lies over it while a key of the bar is held).

**Screen reader.** Each key of the preview has custom actions: one row **Move earlier** and **Move later** (not at the end it faces), two rows **Move up**, **Move down**, **Move left** and **Move right** (not at the grid's edge); both **Remove** (not on the bar's last key). The two rows are a grid: each key is read with its row and column, and an empty cell reads "Empty, row 1, column 6". After a move a polite announcement names the new place: one row "Tab, position 2 of 12", two rows "Tab, row 2, column 2", the latter read again from the saved grid, since saving trims empty columns. After **Remove** the announcement says "Tab removed" (two rows: "Tab removed, row 2") and the focus goes to the key that took its place, else the key before it, else the heading of the key list. Dragging, tapping the list and every action make the same edits through the core (`KeyLayout.zig`).

### Macros

**Create macro** saves a keycap label and a sequence of text and key combinations. Each of up to 32 steps can be edited, reordered or removed. The key picker is searchable. **Add to key bar** on creation asks to place it on the row and any saved grid; a failed placement leaves the macro saved. Tap a saved macro to edit it. Dismissing a changed draft asks before discarding it. **Delete macro** asks for confirmation. At 32 macros, creation is disabled.

### Key feel & sounds

In order: **Haptic feedback**, **Key sounds** (and, when something keeps the keys silent, a note under it), **Volume**, **Key feel** (six rows), the **Try your key feel** bar and the line under it (#402; boards `SetTyping`, `SetFeelSpec`). What is dimmed, what the notes say and when a change is answered with a tap are decided in the core (`TypingFeel.zig`, [native core](native-core.md)); Kotlin draws what it answers.

- **Haptic feedback** defaults to on, and says "Each key clicks as it goes down and comes back up." The key bar's keys are felt twice, as the finger lands and as it lifts, whether or not the key is sent (a touch that turns into a scroll is felt as it lands and not as it ends). A modifier's catch and release, and each repeat of a held key, have their own feel; the editor feels a key lifted, crossing a cell, dropped and removed. Android's own touch-vibration setting and this switch both have to allow it. The feel on each moment is decided in the core (`KeyFeel.zig`), played with composition primitives where the device plays them and with feedback constants otherwise.
- **Key sounds** defaults to on, and says "Only while your phone's sound is on." Keys are heard only with the app in front, the phone's ringer in normal mode and a key bar on screen (the workspace's, or the Try your key feel bar here).
- **Why the keys are silent.** While Key sounds is on, a note in the warning style (read aloud politely as it appears or changes) sits under it: "Your phone is on vibrate, so keys make no sound.", "Your phone is muted, so keys make no sound.", or, on an output too slow for them, "Paused: this audio output is too slow." A silenced phone is spoken of first; a ringer mode the app has not read, or one Android adds later, says nothing of the phone. With Key sounds off there is no note.
- **Volume** is a segmented choice, **Soft | Medium | Loud** (default Medium; −18, −12 and −6 dB, [the design](superpowers/specs/2026-11-30-keybar-layouts-and-feel-design.md)), saved as `soft`, `medium`, `loud`. It is dimmed (the whole control at 40 %, its choice still shown, no tap) while Key sounds is off.
- **Key feel** is a small heading over six rows, one chosen, as the terminal's fonts are listed: a name and one line each. A key feel sets sound and touch together and is saved as `keySound` (`hand`, `water`, `felt`, `red`, `blue`, `domes`; default Pebbles in hand).

| Key feel | Line |
|---|---|
| Pebbles in hand | Two smooth stones meeting in your palm |
| Pebbles by water | Wet stones touching, clear and round |
| Pebbles on felt | A stone set down on felt, soft and low |
| Red switches | Linear keys, smooth with a soft landing |
| Blue switches | Clicky keys, a crisp snap down and back up |
| Capacitive domes | Domed keys, a deep and rounded thock |

  The rows are radio buttons for a screen reader; the chosen row has the `selected` fill and a tick. While neither Haptic feedback nor Key sounds is on, a line says "Turn on Haptic feedback or Key sounds to choose a feel." and the rows are written in the disabled grey and take no tap (the chosen one keeps its fill and tick).
- **Try your key feel** is the workspace's own key bar (one row whatever the window) with seven keys: Esc, Tab, Ctrl, Up, Space, Enter, Backspace, one of each group, the two keys with a sound of their own, a modifier that latches and two that repeat when held. Every press, release, latch and repeat is seen, felt and heard as on the workspace, from the same moments (`KeyStroke.zig`); nothing is sent to a terminal. Ctrl latches and lets go where the next key would have used it; a double tap locks it until it is tapped again, as on the workspace (#654). The bar's title is a heading, "Try your key feel", which is also how it is spoken; each key is "Try Escape" and so on. The bar is never dimmed: with both senses off its keys still move.
- **The answering tap.** A change is answered at once with one tap of the bar's Tab key, shown going down and, `tap_ms` = 110 ms later, coming back up, felt and heard as far as the senses are on: a feel or a volume picked (the chosen one again too), and Haptic feedback or Key sounds **turned on**. Turning a switch off, picking a feel with both senses off, picking a volume with Key sounds off, and any change while a finger holds that Tab key answer nothing. The tap plays its press and its release whole whatever follows (another pick before it ends), with the feel as set at the moment of the pick; the key's way back up is counted from the moment its release is felt, as a finger's is from its leaving. A sound's preview cannot be taken back, so the release of a tap is never dropped and its feel is played with it; this differs from the canvas on purpose.
- **The line under the bar** says what a press does now: "Press a key to hear and feel it. Nothing is sent to the terminal."; on vibrate "No sound while your phone is on vibrate. Nothing is sent to the terminal."; muted "No sound while your phone is muted. Nothing is sent to the terminal."; on a slow output "No sound while this audio output is too slow. Nothing is sent to the terminal."; with both senses off "Haptic feedback and Key sounds are off, so the keys only move." It is read politely as it changes.

The original Typing board predates the shared group and selection styles. The blue dot on Layout identifies the layout currently in use. The check identifies the layout being edited.

### Key bar: Joystick and Advanced

The Arrows key's hold (#669, #792), in that key's order: **Repeat delay**, **Up and Down**, **Left and Right**. Each is a menu of a few choices with the chosen one's time on the button, and a line under it says what it does:

- **Repeat delay** is how long the key waits after the finger slid out of the key's dead zone before its first arrow: **500 ms** (default: the phone's own long-press timeout, as **Touch and hold delay** in Android's accessibility can lengthen it), **250 ms**, **600 ms** and **900 ms**.
- **Up and Down** and **Left and Right** are how far apart its arrows go while the finger holds toward each side: **60 ms** (default: the interval of every held key of the bar), **120 ms** and **200 ms**. Nothing faster is offered: a held key's sound and haptic are planned on the 60 ms beat, so a send between two places of it would be heard and felt late, on the next.

A sent arrow is heard and felt as a held arrow key's repeat, as before: the hold's first send too, and none of them has a tick of its own. A change reaches the next hold on the key; one in progress keeps the timing it began with. The three are saved as `joystickDelay` (`system`, `short`, `long`, `longest`), `joystickVerticalInterval` and `joystickHorizontalInterval` (`standard`, `slow`, `slowest`), and stay on this phone.

Under **Advanced**, **Draw keys on their own surface** changes how Velo draws key presses and releases. It defaults to on for the LG Velvet and off elsewhere.

### Tap gestures

- **Use tap gestures** defaults to off. When on, Double tap defaults to Tab and Triple tap to Enter. Each can send None, Tab, Enter, Esc, Left, Right, Up, or Down whether or not the key is in the key bar. Assigning Enter shows a warning about sending current terminal input. Double and triple taps preserve the IME's prior open or closed state; a single tap that opens the IME first waits for a possible second tap.
- With both choices set to None, the page warns that no key is assigned.

The saved keys: `keyBar` (the one row, comma-separated; the first start is `/`, Ctrl, Esc, Tab, Left, Down, Up, Right, Backspace), `keyBarGrid` (two rows joined by `;`, an empty cell as an empty field; absent means the one row split in half) and `twoRowWidth`. Existing users keep their one row unchanged.

## Notifications

**Program activity** groups the notification and sound controls with the Alert types page. **Background** holds the connection switch and the conditional Battery row.

- **Show background notifications** is on by default. If Android blocks an enabled alert type, Velo offers the permission prompt or a link to the appropriate app or channel setting. It rechecks when that flow ends.
- **Play activity sounds** is on by default. Volume ranges from 0% to 200%, with a 100% default. Turning off all activity sounds hides the slider but preserves per-kind choices. Preview and playback are subject to system sound mode, Do Not Disturb, and channel settings.
- **Activity sound volume** changes in 10% steps and saves when the adjustment finishes. A note explains silence at zero or when the phone suppresses sound.
- **Stay connected in the background** is initially on, subject to the first-connection choice. When enabled, it explains the quiet running notification and shows the battery optimization action or exemption status. Allowing background connections does not grant notification permission.

### Alert types

**Alert types**, under Program activity, opens this page. A disabled master blocks only its own controls without overwriting the saved choices. Android notification restrictions can also block notices. A banner explains the restriction and **Change** goes back to the relevant setting.

Each alert kind is a group headed by its name and colour, with separate **Background notification** and **Activity sound** switches. For **Terminal notifications**, the first switch says **Notification** because desktop notices can also post in the foreground. The per-kind picker beside the sound switch is enabled when both the global and per-kind sounds are on. It offers Attention, Warning, Error, Success, Ready, and Loading; a pick plays it. **Background** shows the battery as **Unrestricted** with a check, or a row that asks Android to allow background running.

| Alert kind | Notification / sound defaults | Sound preset |
| --- | --- | --- |
| Needs your response | On / on | Attention |
| Work completed | On / on | Success |
| Work failed | On / on | Error |
| Work started | Off / off | Loading |
| Terminal notifications | Off / off | Ready |

## Remote Hosts

### This device

**Tailscale** controls Velo's optional embedded node, which defaults to off. Its row shows the node's state with a coloured dot. The page's card shows the state on a chip and the node's switch, whose line says what turning it off does, or why the node is paused or failed. **This node** shows the name with **Rename**, the **Sidebar icon** with **Change** (opening the 12-icon picker from `native/src/sidebar/RemoteIcon.zig`, default Phone), and, when connected, the addresses, each with a copy button. Login opens a browser; if none can open the URL it can be copied. Renaming the node or logging out requires confirmation because these actions interrupt connections. Other devices are managed in the [Tailscale admin console](https://console.tailscale.com/admin/machines).

On the sign-in card, **Advanced → Control server** selects a self-hosted server. Once signed in, **This node** shows its host read-only and **Other devices** names it instead of linking to Tailscale's admin console. Changing servers requires logging out.

**Log out** appears whenever a sign-in is kept, even with the switch off. If the control server cannot be reached, the sign-in and switch choice stay as they were.

Under the sign-in button, before the first login too, the card has **Send logs to Tailscale**, off by default. Turned on, the node starts again with its sign-in kept and sends Tailscale's logs and the tailnet's network flow logs to Tailscale, which a tailnet with network flow logging requires. Where such a tailnet turned the node away, this card, the start screen and the screen that adds a server say so beside **Turn on**, which turns the switch on.

### SSH

**SSH key**, whose row shows the key's type and fingerprint, opens a separate subpage for the phone's SSH identity. Its card shows the type, fingerprint and line, **Copy install command**, **Copy**, and **Share**. Each imported key shows **Remove**; a tap on it copies its line or copies or shares its install command. **Import key…** is the imported group's last row and says why an import or removal failed. **Replace key…** says under it what it costs.

### Saved

Tap a saved row or choose **Details** (**SSH details** for an SSH remote). The page title is the saved name or, if blank, the address. **Diagnostics** covers server and connection history. **Security & route** appears for SSH; **Forget** asks before removing a host key and saved passwords. **Automation** holds link permissions and **New Tab with**, which rejects blank entries. The sidebar still opens a popover. Back from the details page returns to Remote Hosts.

- **Saved** lists each remote's icon, name and address in saved order, which **Move Up**, **Move Down** and the sidebar's drag change, with **Add Remote…** as the group's last row. The menu is bound to that remote's identity, not the active connection. **Rename…** trims the name and leaves the original intact if canceled. **Change Icon…** opens the 12-icon picker (default Laptop, stored on this phone only). **Move Up** and **Move Down** reorder the saved list on this phone (`native/src/sidebar/Reorder.zig`, greyed out at the ends). **Remove Remote…** confirms removal from this phone without deleting server sessions.
- A saved remote whose Rex server is older than the latest Stable has a third line under its address: a caution dot and `Rex 1.0.0 · 1.0.1 available`, with `(last seen …)` for a remote not connected, read as one item. A server on Stable's commit is never older, whatever version it says; otherwise `major.minor.patch` decide, and a preview of the same or a later version is not older (`native/src/rex/ServerVersion.zig`). A row whose server is current or not known keeps its look and height. A note under the group says when the latest Stable is read ([Update the app](updates.md)). The remote's **Details** shows the server's version, the **Latest Stable**, and the server's own API revision from `server.version`; for a remote not connected, what its server said when last connected, and when the link to it went down. An older server gets a note on how to update it on that device: in the Rex app on a Mac (a server whose platform is `darwin`, so a Mac server installed without the app gets the same note), else by Rex's install guide. Velo has no update button: Rex cannot update a server from another device.
- The remote's **Details** also lists **New Tab with**: shells (such as `fish` or `wsl.exe`) and command lines (such as `npm run dev`) the person adds with a name, moves up or down and removes, kept on this phone by the remote's id and removed with the remote (#672). A tab's menu then offers **New Tab with…** first, which lists them, and the palette has **New Tab with: name** after New Tab; a new tab of the same session runs the entry where New Tab would start. Without entries neither shows anything new.
- An SSH remote’s **Advanced** row keeps the login's jump hosts, in order, and its proxy: a hop is typed as `user@host` (its port is 22 unless it names one) or picked from the saved `ssh://` remotes, and is moved up or down or removed; the proxy is SOCKS5 or HTTP with its host, port and username. A hop follows the address's rules (`core/SshRoute.kt`): one with a password in it, a user or host that starts with `-`, or no user, is refused with its reason, as is a hop already in the chain or the remote's own address; the proxy's host, port and username follow them too (an IPv6 host is taken with or without its brackets; a host with one colon, which is an address with its port, is refused). Invalid settings show **Needs attention**. Kept on this phone by the login's canonical address, so a renamed remote keeps it. A jump host that is another saved remote keeps working after that remote is renamed, and after that remote is disconnected or removed while another saved remote's route still names it: the remotes reached through it stay connected, and its trusted host key and saved password stay for them. Once that remote is removed, its row says it is not saved any more, and when the last saved remote naming it is removed too, its key and password go as any remote's do; removing a remote takes its own record. Velo asks for the proxy password when a proxy requires sign-in. In **Details** the row opens on what is kept and each change is kept at once. The app gives the pool a login's kept route before a connection of it dials (`AppController.pushSshRoute`): Velo connects through any proxy first (#888, SOCKS5 or HTTP CONNECT, resolving the target on the proxy and asking for the proxy password when required, kept in memory only until the login finishes and never stored on disk) and then through the jump hosts, in order (#887). The chain starts at the last jump host connected already, so one before it that is out of reach does not stop the remote. Each hop is signed in to as a login of its own, with the same host key, password and key questions, and a failure names the proxy or jump host. When a jump host's key changed, the remote's **Details** show that host's key, and their Forget forgets it.
- The remote's **Details** also holds **Links and questions from Rex** (#557, where #546 had one switch for every saved remote): off by default, kept on this phone by the remote's id, and removed with the remote. What it allows is described under **Links and questions from Rex** below.
- **Disconnect** (in the saved remote's menu after Details, before the divider and **Remove Remote…**, and in the sidebar's remote menu in the same place) closes the remote's connection and keeps the remote, its reconnect token and its last session (#630). It asks nothing, and the choice survives a restart: nothing is sent to the remote until the user connects it again. A disconnected remote's row is written in the disabled content colour, as a removed remote's sidebar row is, and its menu offers **Connect** in place of Disconnect; the sidebar's row says "Disconnected" and has no New Session. **Connect** opens the remote again without making it the remote the workspace draws.
- **Forwarded ports**: under a remote in **Saved**, each port the phone forwards is a row with the remote's address (`localhost:5173`) and where the phone reaches it, or that it stopped working (`forwardDetail` in `ui/LocalForwards.kt`), with a button that asks before stopping it. The **Forward Port…** command of a pane's menu and of the palette (#633) adds a forward to this list, as a tapped `localhost` link does.
- **Restore automatically** (#1421) is a switch under each forwarded port, off until the person turns it on. On, Velo tries to open a new forward on the same port after it restarts or the remote drops the old one. One that is not open stays in the list: it says that it waits for the remote, or why it could not be opened, and then has a button to try again. The choice belongs to the server, by what it says it is: both addresses of one server show it, and removing the last one forgets it. Turning the switch off or stopping the forward forgets it too. A sign-in's temporary forward has no switch, nor has a forward of a server that does not say what it is, or that no saved remote reaches any more. Two remotes of one name are told apart by their addresses in what a screen reader says of the switch and the buttons.
- **Last connection ended** shows the time and reason for the most recent disconnect in this app process. For a MagicDNS destination, an unavailable built-in node's state at that time appears separately; this does not identify the route or the cause.
- **Add Remote…** accepts a label and an address typed as a hostname, URL, SSH login, or local socket path; the address takes the keys first, and a box under the fields shows the examples `https://rex.example.ts.net` and `ssh://user@rex.example.ts.net`. The QR button sits in the address field. QR codes must hold valid HTTPS URLs; scanning fills the address but does not save the remote until Add is confirmed. Invalid addresses, rejected codes, and duplicates use separate messages. If camera permission is denied, enter the address manually or open Android settings.
  The dialog asks before discarding changes. After adding an SSH remote, Velo offers to open its details for route setup.
- **Links and questions from Rex** (the saved remote's switch, in its **Details**, #557) is off by default for each remote. On, the `rex open` command on that remote opens `http` and `https` links on the phone (`client.url.open`, rules in `native/src/rex/UrlOpen.zig`), as a tap on a link in the terminal does: in the browser, or in the app the phone uses for that link, such as a store page. Every other link is refused, and so are a link-local address (`169.254.x.x`, `fe80::`) and a link with a character that turns the direction of text. A localhost link goes through the same **Forward port N?** question as a tap on one in the terminal, and only for the remote on screen. A `file:` link of the remote, as `rex open report.pdf` sends it, downloads the file as a tap on such a link does and opens the copy in the app the phone uses for its type; a `mailto:` link opens the mail app as written. Each asks first, because another app comes to the front for a link the person did not tap (#791); the file needs the remote on screen, as a forward does, and asks again before an app package, as a tap does. One link opens in three seconds for a remote, and a request that comes sooner is refused. On, a Rex action that calls `rex.ui.pick` or `rex.ui.input` also shows its question in the command palette (`native/src/rex/Prompt.zig`); it takes no key until the person touches it. On too, a Rex action shows one of this remote's sessions on the phone, as a tap in the sidebar does, and opens or closes the keyboard of the terminal on screen (`native/src/rex/Actions.zig`, #803); marks or mutes one of its tabs as the tab menu's items do, steps back and forward through the places visited on the phone and scrolls the pane on screen as the palette's commands do, starts a tab with a saved shell, and disconnects a saved host, on this phone or another, as Disconnect does (#804). Off, Velo answers this remote's requests and questions as not supported. A remote saved while the one switch of #546 was on keeps it on; the one switch is gone.
  - Limits: the rules read the link and ask no name server. A private address (`10.x`, `172.16.x` to `172.31.x`, `192.168.x`) opens as a web link without a question, and so does a name that DNS resolves to the phone's own loopback, such as `127.0.0.1.nip.io`. A page cannot read what such a link returns, but the request is made.

### Permissions

**Programs may copy to this phone** is off by default. It applies to all connections and allows writes to the phone clipboard only. On, a program that copies in the pane on screen and focused, such as tmux or Neovim with OSC 52, puts the text on the phone's clipboard (`clipboard_written`, rules in `native/src/rex/PaneEvents.zig`). A copy in another pane, tab, session or remote changes nothing, not even a large copy of the focused pane that is still being read, and a large copy is written only when it was read to its end. Velo writes nothing while it is not in front, such as under another app or a system dialog. Android 13 and later show their own notice of the copy.

**Programs may play sound on this phone** is off by default. It applies to all connections and is kept on this phone only. On, Velo holds one Rex Speaker stream open for the shown session while the workspace is on screen. On Linux, Rex Speaker is the remote's default output during that time, so a program there reaches this phone unless it picks another device. Velo asks **Play sound?** about each program, and only once sound arrives: a program that opens the speaker and plays silence is not asked about. A yes lasts until the remote says that nothing plays any more, or until ten seconds pass without sound. **Cancel** closes the stream and holds for the session until the person starts the speaker by hand or turns the switch off and on, or until Velo itself starts anew.

**Programs may use this phone's microphone** is off by default. It applies to all connections and is kept on this phone only. On, Velo holds one Rex Microphone stream open for the shown session while the workspace is on screen, and sends nothing on it until the person agrees. Velo asks **Send microphone?** about each program that records. A yes lasts until the remote says that nothing records any more. **Cancel** closes the stream and holds for the session as the speaker's does.

While the speaker's or the microphone's switch is off, Velo opens no stream of that kind by itself and asks nothing about it. **Rex Blocks › Rex Audio** starts a stream by hand whatever the switches say (#1276, #1289).

These switches come after **Saved**. Each saved remote has its own **Links and questions from Rex** switch in its Details › Automation. Velo 2.47 to 2.49 showed the clipboard switch under Terminal (#1081); search still finds that switch by that place.

## General

### App version

Velo's card shows the mark, name, version and a short description. The app name, `versionName`, and `longVersionCode` come from Android's `PackageManager`. **Updates** opens a subpage for channel selection, automatic checks, background update notifications, and manual checks. Updates compare Android version codes, not tag strings. After an APK download passes verification, installation is a separate action. Android 11 asks for confirmation; Android 12 and later usually install without another prompt.

#### Updates

- **Check for updates automatically** is on by default. When Velo comes to the foreground, it checks the selected channel if the last successful check is at least 12 hours old; starting the app checks whatever the interval says. The check runs in the background and never blocks the interface. A failure is silent and waits 15 minutes before the next foreground attempt.
- **Notify me about updates** is off by default and independent of automatic checks. The switch saves your choice even if Android blocks notifications or a background check cannot be scheduled. While on, Velo checks periodically for new releases when Android allows update notifications. The page explains blocks and offers a way to allow notifications or retry scheduling without flipping the switch.
- Every successful check, whether automatic, background, or manual, remembers the newest eligible release it found. A check that started earlier never replaces the result of one that started later. Changing the channel forgets what the previous channel found and saw.
- While that release is newer than the installed build, the **Updates** row under App version shows "X.Y.Z available" until it is installed. The raised dot (`AttentionBadge`) appears on that row, on the sidebar's Settings gear, and on the start screen's **Settings** link until the Updates page has shown the release. While the release is newer than the installed build, the sidebar's toolbar also holds an **Update Velo** button before the settings capsule, which opens the Updates page at once and goes when the release is installed.
- Opening the page checks GitHub Releases. When a newer release exists, the page starts with "Velo X.Y.Z", "You have A.B.C", and **What's new**, followed by **Download update** or **Install update** and **Full release notes on GitHub**. Below that come the installed version, the channel and switches, and the check status with **Check for updates**.
- During download, the status line shows a percentage when the size is known, then **Verifying**. For an unknown size it shows MB received instead. **Cancel** stops the download. Failures use the error color. Blocked update notifications have a link to Android settings.
- When the installed version code exceeds the latest release on the chosen channel, the page explains that Android does not downgrade in place. Equal versions need no download.
- **What's new** lists every eligible release newer than the installed build, newest first, with a small version heading when there are several. Each release shows its New (Added), Changed, Fixed, Removed, and Security sections. The items come from the `<!-- velo-changes -->` … `<!-- /velo-changes -->` block of the release body, as plain text: links keep only their text, at most 12 items per release, each cut to 200 characters. A release without the block adds nothing; with none, the list is absent.

### This device

**Keep screen on while using Velo** is off by default. Turning it on keeps the screen awake while the activity is visible.

### About

**Source code on GitHub** opens the repository.

**Copy version info** copies the app version and build and each saved remote's Rex version in sidebar order. **Copy debug info** adds the device model, Android version, negotiated control API revision and last connection error. Both number the remotes rather than copying names or addresses. Errors use fixed descriptions, not server messages.

#### Open source licenses

**Open source licenses** lists Velo's own MIT license, the full NOTICE, and the third-party software the APK ships, grouped as Velo, Terminal core, Networking, Android, Fonts, and Artwork (program logos and the separate Tailscale sign-in vector). Each row shows the version under the name and the license as a badge. A row opens a page with its badges, a **Project home** link, and the bundled license and notice texts as selectable JetBrains Mono text on the same raised surface as a group. The texts are the files `copyNotices` packages under `assets/notices/`, so the page works offline. Long notices such as the NDK's load a block at a time. **Go modules** lists each linked module; a module opens its own page, and Back returns to the module list. The list is the manifest in `OpenSourceLicenses.kt`; its unit test checks that every listed text exists under `licenses/` and that every file there is listed or is a byte-identical copy of a listed one.

Under **Artwork**, open **Program and Tailscale logos** and search for a program or a
license. Each published edition lists the title, creator, license and source links, required
notices and changes. **Guidance for redistributors** keeps conditions with the artwork.
The bundled license texts and corresponding sources follow. The Tailscale logo on the
login card and in Settings has a separate credit in the collection's notice.

**Search licenses** filters the grouped list. **Search Go modules** filters the nested module list independently. Every word must match the name, version or license, ignoring case. A missing license ID returns to the list.

## Preference keys

These are Android `SharedPreferences` names, not search tags or core setting names. Angle brackets denote variable parts. `velo` holds the following families, including related state that is not a Settings row:

| Area | Keys |
| --- | --- |
| Interface › Appearance | `uiSize`, `appColorScheme` (`auto`, `light`, `dark`), `tintWithTheme` |
| Interface › Toolbar | `railPosition`, `railSwitchAction`, `railOnLeft` |
| Interface › Toolbar › Customize tabs | `tabIconColorMode`, `shellIconTheme`, `overviewLayout`, `lastTabClose` |
| Interface › Panes | `paneStyle` |
| Interface › Toolbar › Customize tabs › Gestures | `fourFingerFullScreen` |
| Retired pane colors, preserved for older versions | `paneHighlight`, `paneHighlightCustom` |
| Interface › Panes › Customize panes | `autoBalanceSplits`, `capsuleCorner` |
| Interface › Closing | `confirmClose` (`never`, `automatic`, `always`), `undoCloseLasts` |
| Terminal › Typography | `fontSize`, `lineHeightScale` |
| Terminal › Typography › Terminal font | `font`, `fontBoldFace`, `fontItalicFace`, `fontBoldItalicFace` |
| Terminal › Colors | `terminalPalettesV1`, `textContrast`, `boldBright` |
| Terminal › Cursor | `cursorStyle`, `forceCursorStyle`, `cursorThickness`, `cursorRounded`, `cursorSmooth` |
| Terminal › New Sessions | `newSessionFolder` |
| General › This device | `keepScreenOn` |
| Sidebar state | `sidebarDocked`, `foldedRemotes`, `foldedSessions` |
| Keyboard › Bar & shortcuts | `keyBar`, `keyBarOrdered`, `keyBarGrid`, `twoRowWidth`, `keyBarSurface` (absent for device default, otherwise `on` or `off`), `keyMacros` (JSON) |
| Keyboard › Bar & shortcuts › Key bar › Joystick | `joystickDelay`, `joystickVerticalInterval`, `joystickHorizontalInterval` |
| Keyboard › Software keyboard | `keepKeyboard`, `keyboardButtonOnly`, `fullScreenKeyboard` |
| Keyboard › Software keyboard › Key feel & sounds | `haptics`, `keySounds`, `keySound`, `keySoundVolume` |
| Keyboard › Gestures › Tap gestures | `tapGestures`, `doubleTapKey`, `tripleTapKey` |
| Notifications › Program activity | `activityNotices`, `activitySounds`, `activityVolume` |
| Notifications › Background | `stayConnected`, `backgroundAsked` |
| Notifications › Program activity › Alert types | `hiddenActivityStatuses`, `mutedActivityStatuses`, `terminalNotice`, `terminalSound`, `activitySound.<PaneAlertKind>` (Blocked, Done, Error, Working or Terminal) |
| Pane alert state | `paneSubscriptions`, `activityRoutes` |
| Remote Hosts › This device › Tailscale | `tailnet`, `tailnetSendLogs`, `tailnetName`, `deviceIcon`, `tailnetRan`, `tailnetControlUrl`, `tailnetControlLocked` (initially inherited from `tailnetRan`), `tailnetMagicDnsSuffix`, `tailnetJoined` |
| Remote Hosts › Saved | `remotes`, `active`, `openLinks:<id>`, `tabStarts:<id>`, `lastServer:<id>`, `sshRoute:<login>`, `savedForwards:<host_id>` |
| Remote Hosts › Permissions | `programCopy`, `offerSpeaker`, `offerMicrophone` |
| Connection and activity state | `pairingRemoteId`, `token:<host>`, `session:<host>`, `activityRead:<host>`, `manualUnread:<host>`, `mutedTabs:<host>` |
| Debug only | `debugFencePrefix` |

`HostStore` keys by remote ID for automation and by normalized address for connection state. Migration retires `home`, `homeUrlOverride`, `hosts`, `hostsHash`, `url`, `token` and the old global `remoteControl`. SSH records migrate out of `velo`. Imported font files and downloaded APKs are not preference values.

| Other store | Keys |
| --- | --- |
| Remote Hosts › SSH › SSH key (`velo-ssh`) | `ssh:public`, `ssh:identity`, `ssh:imported`, `ssh:imported:<id>`, `ssh:imported-public:<id>`, `ssh:imported-comment:<id>` |
| Remote Hosts › Saved, logins and trust (`velo-ssh`) | `ssh:password:<target>`, `ssh:password-hostkey:<target>`, `ssh:hostkey:<hostPort>` |
| Remote Hosts › Saved, server version state (`rex_servers`) | `stable`, `stableRead`, `stableTried`, `seen:<remote>` |
| Android notification prompt (`notification_permission`) | `asked` records a permission request, not Android's answer |
| General › App version › Updates (`app_updates`) | `channel`, `automatic`, `enabled` (background notices), `generation`, `lastCheck`, `lastNotice`, `availableTag`, `availableCode`, `checkStarted`, `seen`, `apiBlockedUntil`, `apiSeenBy`, `announced.<Channel>` |

## Settings migration table (#1068)

The first column records the former paths at `91ef9b10`, checked again at `0ae1b91f`. The second column gives the current locations. [SettingsCatalog](../app/src/main/java/io/github/yhzion/velo/ui/SettingsSearch.kt) and [SettingsSearchReachTest.expected](../app/src/test/java/io/github/yhzion/velo/ui/SettingsSearchReachTest.kt) agree on 89 direct entries and 14 generated alerts. Four program kinds contribute three entries each. Terminal notifications uses its notification switch as the title result, so it contributes two.

- **Baseline (93)** includes Appearance 19, Workspace 8, Keyboard 20, Notifications 20, Remotes 18 and About 8.
- **Current catalog (103)** includes Interface 17, Terminal 15, Keyboard 21, Notifications 20, Remote Hosts 21 and General 9.
- **Additions since baseline.** No catalog entries were added through `0ae1b91f`. Color scheme adds one Interface entry. Tint with theme adds one Interface entry (#1115). The overview's Show New Tab card and Show New Session chip add two Interface entries (#1126). Terminal palette adds one Terminal entry. Highlight color and Custom color have been retired. The sign-in callback wording and temporary sign-in forward label changed within existing remote controls. Restore automatically adds one Remote Hosts entry, which opens the **Saved** group: each forwarded port there has its own switch (#1421). `SettingsNavigationEntries` adds two separate results, Customize tabs and Customize panes. Both open the page at its top. Neither adds a preference.
  Tab Full Screen adds one Interface entry and one Keyboard entry (#1203). The switches for a program's sound and for the microphone add two Remote Hosts entries (#1289). Confirm before closing adds one Interface entry (#1333) and Default folder one Terminal entry (#1335).

Each line in the third column pairs a search title with its normal jump tag or a page top. Several titles share a destination. Paths include section headings. Only the [subpages](#page-routes-and-actions-outside-the-catalog) add a Back step. The [preference keys](#preference-keys) stay in their existing stores, with `velo` as the default. Terminal choices apply across this phone's connections.

| Baseline group | Current destination | Search title → row or page | Scope and preference family | Migration issue |
| --- | --- | --- | --- | --- |
| Appearance › Display | Interface › Appearance | Size → `appearance-size` | Phone, `uiSize` | #1085 |
| New | Interface › Appearance | Color scheme → `appearance-color-scheme` | Phone, `appColorScheme` | New setting |
| New | Interface › Appearance | Tint with theme → `appearance-tint-with-theme` | Phone, `tintWithTheme` | New setting (#1115) |
| Appearance › Display | Interface › Panes | Pane style → `appearance-pane-style` | Phone and terminal padding, `paneStyle` | #1085 |
| Appearance › Display | Theme supplies the focused pane outline | Highlight color and Custom color retired | Phone, `paneHighlight` and `paneHighlightCustom` preserved | #1085 |
| Appearance › Program icons | Interface › Toolbar › Customize tabs › Tab icons | Show colored icons → `appearance-icon-color`<br>Shell icon color → `appearance-shell-theme` | Phone, `tabIconColorMode`, `shellIconTheme` | #1082 |
| Appearance › Terminal | Terminal › Typography | Font → `Font` top<br>Import font… → `font-import-button`<br>Text style → `font-slot` | Terminal faces, `font`, `fontBoldFace`, `fontItalicFace`, `fontBoldItalicFace` and imported files | #1078 |
| Appearance › Terminal | Terminal › Typography | Font size → `appearance-font-size`<br>Line height → `appearance-line-height` | Terminal metrics, `fontSize`, `lineHeightScale` | #1078 |
| New | Terminal › Colors | Terminal palette → `TerminalPalette` top | Phone, `terminalPalettesV1` | New setting |
| Appearance › Terminal | Terminal › Colors | Improve text contrast → `appearance-text-contrast`<br>Bold text uses bright colors → `appearance-bold-bright` | Terminal rendering, `textContrast`, `boldBright` | #1079 |
| Appearance › Terminal | Terminal › Cursor | Cursor → `appearance-cursor-style`<br>Cursor style → `appearance-cursor-style`<br>Force style → `appearance-force-cursor-style`<br>Thickness → `appearance-cursor-thickness`<br>Rounded corners → `appearance-cursor-rounded`<br>Smooth movement → `appearance-cursor-smooth` | Terminal rendering, `cursorStyle`, `forceCursorStyle`, `cursorThickness`, `cursorRounded`, `cursorSmooth` | #1080 |
| Workspace › Layout | Interface › Toolbar › Customize tabs › Tab behavior | Overview → `workspace-overview` | Phone, `overviewLayout` | #1082 |
| Workspace › Layout | Interface › Toolbar | Rail position → `workspace-rail-position`<br>Switch action → `workspace-rail-switch-action` | Phone, `railPosition`, `railSwitchAction`, `railOnLeft` | #1084 |
| Workspace › Layout | Interface › Panes › Customize panes › Floating windows | Minimized windows → `workspace-minimized` | Phone, `capsuleCorner` | #1083 |
| Workspace › Tabs & splits | Interface › Toolbar › Customize tabs › Closing tabs | Session on last tab closed → `workspace-last-tab` | This phone's close policy, `lastTabClose` | #1082 |
| New | Interface › Toolbar › Customize tabs › Gestures | Four-finger full screen → `workspace-four-finger-full-screen` | Phone, `fourFingerFullScreen` | #1203 |
| New | Terminal › New Sessions | Default folder → `terminal-default-folder` | Sessions made on this phone, `newSessionFolder` | New setting (#1335) |
| New | Interface › Closing | Confirm before closing → `workspace-confirm-close` | Closes made on this phone, `confirmClose` | New setting (#1333) |
| Workspace › Tabs & splits | Interface › Closing | Undo Close lasts → `workspace-undo-close` | Tabs and panes, `undoCloseLasts` | #1084 |
| Workspace › Tabs & splits | Interface › Panes › Customize panes › Splits & focus | Balance splits after opening or closing → `workspace-auto-balance` | Splits changed on this phone, `autoBalanceSplits` | #1083 |
| Workspace › Phone | General › This device | Keep screen on while using Velo → `workspace-keep-screen-on` | Phone activity, `keepScreenOn` | #1086 |
| Keyboard › Bar & shortcuts | Keyboard › Bar & shortcuts | Key bar → `keyboard-layout`<br>Layout → `keyboard-layout`<br>Split one row again → `keyboard-split-again`<br>Draw keys on their own surface → `keyboard-bar-surface` | Phone, `keyBar`, `keyBarOrdered`, `keyBarGrid`, `twoRowWidth`, `keyBarSurface` | Keep |
| Keyboard › Bar & shortcuts | Keyboard › Bar & shortcuts | Joystick → `keyboard-joystick-delay`<br>Repeat delay → `keyboard-joystick-delay`<br>Up and Down → `keyboard-joystick-vertical`<br>Left and Right → `keyboard-joystick-horizontal` | Phone, `joystickDelay`, `joystickVerticalInterval`, `joystickHorizontalInterval` | Keep |
| Keyboard › Bar & shortcuts | Keyboard › Bar & shortcuts | Macros → `Macros` top<br>Create macro… → `keyboard-create-macro-row` | Phone, `keyMacros` | Keep |
| Keyboard › Software keyboard | Keyboard › Software keyboard | Open keyboard when a session connects → `keyboard-keep-open`<br>Open keyboard from its button only → `keyboard-button-only` | Phone, `keepKeyboard`, `keyboardButtonOnly` | Keep |
| New | Keyboard › Software keyboard | Show keyboard in tab full screen → `keyboard-in-tab-full-screen` | Phone, `fullScreenKeyboard` | #1203 |
| Keyboard › Software keyboard | Keyboard › Software keyboard | Key feel & sounds → `KeyFeel` top<br>Key feel → `keyboard-feel`<br>Haptic feedback → `keyboard-haptics`<br>Key sounds → `keyboard-key-sounds`<br>Volume → `keyboard-volume` | Phone, `keySound`, `haptics`, `keySounds`, `keySoundVolume` | Keep |
| Keyboard › Gestures | Keyboard › Gestures | Tap gestures → `keyboard-tap-gestures`<br>Double tap → `keyboard-double-tap`<br>Triple tap → `keyboard-triple-tap` | Phone, `tapGestures`, `doubleTapKey`, `tripleTapKey` | Keep |
| Notifications › Program activity | Notifications › Program activity | Show background notifications → `notifications-background`<br>Play activity sounds → `notifications-sounds`<br>Activity sound volume → `notifications-volume`<br>Alert types → `AlertTypes` top | Phone, `activityNotices`, `activitySounds`, `activityVolume` and Android permission | Keep |
| Notifications › Program activity | Notifications › Program activity | Needs your response → `alert-needs-response`<br>Background notification, Needs your response → `alert-needs-response-notification`<br>Activity sound, Needs your response → `alert-needs-response-sound` | Phone, `hiddenActivityStatuses`, `mutedActivityStatuses`, `activitySound.Blocked` | Keep |
| Notifications › Program activity | Notifications › Program activity | Work completed → `alert-work-completed`<br>Background notification, Work completed → `alert-work-completed-notification`<br>Activity sound, Work completed → `alert-work-completed-sound` | Phone, `hiddenActivityStatuses`, `mutedActivityStatuses`, `activitySound.Done` | Keep |
| Notifications › Program activity | Notifications › Program activity | Work failed → `alert-work-failed`<br>Background notification, Work failed → `alert-work-failed-notification`<br>Activity sound, Work failed → `alert-work-failed-sound` | Phone, `hiddenActivityStatuses`, `mutedActivityStatuses`, `activitySound.Error` | Keep |
| Notifications › Program activity | Notifications › Program activity | Work started → `alert-work-started`<br>Background notification, Work started → `alert-work-started-notification`<br>Activity sound, Work started → `alert-work-started-sound` | Phone, `hiddenActivityStatuses`, `mutedActivityStatuses`, `activitySound.Working` | Keep |
| Notifications › Program activity | Notifications › Program activity | Terminal notifications → `alert-terminal-notification`<br>Activity sound, Terminal notifications → `alert-terminal-sound` | Phone, `terminalNotice`, `terminalSound`, `activitySound.Terminal` | Keep |
| Notifications › Background | Notifications › Background | Stay connected in the background → `notifications-stay-connected`<br>Battery → `notifications-battery-row` | Phone, `stayConnected` and Android battery settings | Keep |
| Remotes › This device | Remote Hosts › This device › Tailscale | Tailscale → `Device` top<br>Connect through Velo's own Tailscale node → `tailscale-node`<br>Control server → `tailscale-control-server`<br>Log out → `tailscale-log-out` | Phone client, `tailnet`, `tailnetControlUrl`, `tailnetControlLocked` and node state | #1087 |
| Remotes › This device | Remote Hosts › This device › Tailscale | Send logs to Tailscale → `tailscale-send-logs`<br>Node name → `tailscale-name`<br>Sidebar icon → `tailscale-icon` | Phone client, `tailnetSendLogs`, `tailnetName`, `deviceIcon` | #1087 |
| Remotes › SSH | Remote Hosts › SSH | SSH key → `SshKey` top<br>Import key… → `ssh-import-key`<br>Replace key… → `ssh-replace-key` | Phone identity and imported keys, `velo-ssh` | #1087 |
| Remotes › Saved | Remote Hosts › Saved | Add Remote… → `remotes-add-remote-row` | Phone's saved list, `remotes` | #1087 |
| New | Remote Hosts › Saved | Restore automatically → `remotes-saved` | `savedForwards:<host_id>` | New setting (#1421) |
| Remotes › Saved | Remote Hosts › Saved | Links and questions from Rex → `remote-details-open-links`<br>New Tab with → `remote-details-tab-starts` | Per saved ID, `openLinks:<id>`, `tabStarts:<id>` | #1087 |
| Remotes › Saved | Remote Hosts › Saved | Proxy → `remote-details-advanced`<br>Add jump host → `remote-details-advanced`<br>Jump hosts → `remote-details-advanced` | Per SSH login, `sshRoute:<login>` | #1087 |
| Remotes › Saved | Remote Hosts › Saved | Host key → `remote-details-host-key` | Per SSH host and port, `velo-ssh` key `ssh:hostkey:<hostPort>` | #1087 |
| Remotes › Remote control | Remote Hosts › Permissions | Programs may copy to this phone → `remotes-program-copy` | All remotes, `programCopy` (off by default, writes only) | #1081, #1150 |
| New | Remote Hosts › Permissions | Programs may play sound on this phone → `remotes-program-sound`<br>Programs may use this phone's microphone → `remotes-program-microphone` | All remotes, `offerSpeaker`, `offerMicrophone` (both off by default, phone only) | #1289 |
| About | General › App version › Updates | Updates → `Updates` top<br>Check for updates automatically → `updates-auto-check`<br>Notify me about updates → `updates-notify`<br>Channel → `updates-channel` | Phone, `app_updates` keys `automatic`, `enabled`, `channel` and release state | #1086 |
| About | General › About | Open source licenses → `Licenses` top<br>Source code on GitHub → `about-source`<br>Copy version info → `about-copy-version`<br>Copy debug info → `about-copy-debug` | Bundled notices, browser and redacted reports, no preference | #1086 |

### Page routes and actions outside the catalog

`SettingsLevel` has 16 values, including Terminal palette in place of Highlight color. The middle column names the navigation control on the parent page. Search may jump past it to an individual row. `SettingsSession.Saver` also carries the category, license ID, remote ID, query and link generation.

| Level | Parent control or dynamic row | Current location and behavior |
| --- | --- | --- |
| `CustomizeTabs` | `workspace-customize-tabs` | Interface › Toolbar. Tab icons, Tab behavior and Closing tabs share a single page. |
| `CustomizePanes` | `workspace-customize-panes` | Interface › Panes. Splits & focus and Floating windows share a single page. |
| `Font` | `appearance-font` | Terminal › Typography › Terminal font. Font search, filters, sample, face selection, Android file picker and imported font deletion. |
| `TerminalPalette` | `appearance-terminal-palette` | Terminal › Colors. Local previews, custom colors, Apply and Undo. |
| `Cursor` | `appearance-cursor` | Terminal › Cursor. The summary and the system motion override. |
| `KeyBar` | `keyboard-key-bar-nav` | Keyboard › Bar & shortcuts › Key bar. One- and two-row editing, adding, moving and removing keys and the reset confirmation. |
| `Macros` | `keyboard-macros-nav` | Keyboard › Bar & shortcuts › Macros. Edit or delete saved macros, add text or key combinations and reorder or remove steps. The creation row disables at the limit. |
| `KeyFeel` | `keyboard-key-feel-nav` | Keyboard › Software keyboard › Key feel & sounds. Presets, Try your key feel and the disabled volume state when sounds are off. |
| `TapGestures` | `keyboard-tap-gestures-nav` | Keyboard › Gestures › Tap gestures. Key menus and the Enter warning. |
| `AlertTypes` | `notifications-alert-types-nav` | Notifications › Program activity › Alert types. Sound menus and previews, disabled states and Change links. The parent holds the Android notification and battery links. |
| `Device` | `remotes-tailscale-row` | Remote Hosts › This device › Tailscale. Login, Advanced, connection diagnostics, log and lock recovery, rename, icon selection, address copy and admin console. |
| `SshKey` | `remotes-ssh-key-row` | Remote Hosts › SSH › SSH key. Phone and imported keys, public key and install command copy/share, removal and replacement confirmation. |
| `RemoteDetails` | `saved-remote-open-<name>` | Remote Hosts › Saved. Resolve by `remoteId`, including the post-add SSH setup offer. A missing ID returns to the saved list. |
| `Updates` | `about-updates` | General › App version › Updates. Manual check, release notes, download, cancel, install and Android notification settings. The sidebar shortcut opens this page. |
| `Licenses` | `about-licenses` | General › About › Open source licenses. Group search and access to bundled licenses and notices. |
| `License` | `license-row-<id>` | General › About › Open source licenses. Nested collection search, Project home, selectable text and Back to the parent collection. A missing ID falls back to the list. |

### Placement exceptions and conditional destinations

- **Toolbar.** Rail position and Switch action appear directly under Toolbar. Customize tabs contains the two icon menus, Row/Grid overview and last-tab policy. Confirm before closing and Undo Close also cover panes, so their group, Closing, stands directly on Interface. General › This device holds the screen-on switch.
- **Panes.** Customize panes holds only split balancing and the four minimized-window corners. Pane style changes Comfortable/Compact spacing. The theme supplies the input outline. Mac Pane material and Reflect highlighted edges have no Velo entry. Customize tabs and Customize panes are peer pages under Interface.
- **Keyboard.** All 20 entries remain in their Android groups. The key bar and macros stay together, and Key sounds stays under Key feel & sounds. Mac Shortcuts and Developer contribute no entries.
- **Permissions.** Remote Hosts › Permissions, after Saved, contains the global switches for what programs may do with this phone, each with its explanation: write to its clipboard, play sound on it and use its microphone (#1289). The clipboard switch grants no clipboard read access. Links and questions from Rex stays per remote. M1 placed the clipboard switch under Terminal (#1081); #1150 returned it so that Terminal keeps the shared group spacing within its page budget.

| Conditional search title | When the normal row is unavailable |
| --- | --- |
| Switch action | Jump to `workspace-rail-position` until Dynamic is selected. Without a motion sensor, Double tap rail substitutes for Shake without overwriting the saved action. |
| Split one row again | Jump to `keyboard-layout` until a two-row grid has been edited. Then show the two-row editor. |
| Double tap, Triple tap | Jump to `keyboard-tap-gestures` until gestures are on. |
| Activity sound volume | Jump to `notifications-sounds` until activity sounds are on. |
| Battery | Jump to `notifications-stay-connected` until background connection is on. |
| Log out | Jump to `tailscale-node` until the control server is locked by login. |
| Control server | Keep `tailscale-control-server` on the custom server row if present. Otherwise mark Log out when locked, Advanced when login is offered or the node switch in other states. |

**Saved hosts.** Name and address matches open the matching ID's details. Expand the two per-ID entries for every saved host and the four SSH entries for SSH hosts only. If none qualifies, show the requirement and jump to `remotes-add-remote-row`. These dynamic matches add no catalog titles. Preserve the Add Remote draft, QR scan and SSH route offer. Keep Rename, Change Icon, Move Up, Move Down, Details or SSH details, Disconnect or Connect, and Remove in menu order.

Keep connection and version diagnostics, forwarded ports and Stop forwarding bound to the selected host. Preserve adding, moving and removing saved shell or command entries. SSH details also retain route editing and Forget actions for the server socket, password and host key. Forgetting a host key asks before clearing the key and passwords for that host and port.

## Maintaining the Rex for Mac comparison

Use the last reviewed build as the starting point for each new Mac release. Keep the comparison manual and separate from the app and offline tests.

1. Record the date, installed Rex version and build, macOS version, channel if known and Velo commit. Keep the [Mac Settings reference](https://www.superlogical.com/rex/docs/reference/mac-settings), [Mac release notes](https://www.superlogical.com/rex/changelog?platform=mac) and live observations in separate columns. Record the build each source covers. Mark the comparison incomplete if the app is unavailable.
2. Note the original window, page, search and selection privately for restoration. Leave preferences alone, omit personal values from the record and stop if the user intervenes. Capture the unfiltered sidebar in order, including section breaks.
3. Enter each sidebar name in **Search Settings**. **Filter Shortcuts** searches only the shortcuts editor. Scroll through overlapping pages, deduplicating complete results by area, section, title and detail. Record the unique count and displayed total for each query. Filter by area only when those counts match. If they still differ at the end, mark that query incomplete and leave possible omissions unresolved.
4. Match complete results against the previous build and reference in both directions by area, section and setting name or documented anchor. Preserve root-level settings and sections with no individual anchors. Check the destination title and actual controls for each difference. Walk the pages for unindexed controls. Record visible rows, search-only matches, dynamic actions and owner reports separately. Restore the original page, search, selection and main window when safe.
5. For each difference, record the source, build, condition and evidence. Classify additions, moves, renames, removals and changes in behavior or defaults separately. Investigate a possible rename before declaring a removal. Check deep links independently against [RexLinks](../app/src/main/java/io/github/yhzion/velo/ui/RexLinks.kt). A documentation anchor alone cannot establish an app URL.
6. Record one decision per difference. Move an existing control, investigate separately or leave it unchanged. Give the Velo route and tag or a reason for exclusion, the owning preference and scope, a test and an existing issue where applicable. Classify coverage as covered, partial, candidate, Android-specific alternative, desktop/server only or needs evidence. Update navigation, search, links, instructions and tests together for a move. Keep behavior changes out of placement work.

### Worked example from build 2422

The [#1068 inspection](https://github.com/yhzion/velo-android/issues/1068) on 2026-12-16 compared Rex for Mac 1.0.1 build 2422 on macOS 27.2.1 with Velo `91ef9b10`. The channel was unrecorded. The reference was unversioned and the [1.0.1-preview.3 notes](https://www.superlogical.com/rex/changelog#mac-1.0.1-preview.3) covered build 2420. The counts below describe that review only.

| Evidence | Decision for Velo |
| --- | --- |
| The reference had nine areas, 56 named subsections and 150 setting anchors. All 150 names matched search. The app had ten areas, including Shortcuts. | Record the additional area separately. A search match alone leaves visibility and behavior unverified. |
| Shortcuts included a binding editor and Global actions such as Toggle Visibility and Toggle Quick Terminal. Search also described Configuration actions. | Exclude dynamic actions from preference counts. Leave the Android key bar and macros under Keyboard. Investigate hardware bindings separately. |
| Pane material was visible under Appearance. Reflect highlighted edges appeared only in search under Appearance Effects. Minimum size grouped Padding X and Padding Y. | Record the grouped labels together. Keep Velo's spacing and active edge color under Interface › Panes. Investigate material and reflection separately. |
| The owner reported typing sounds in Developer. Neither the page nor search reproduced the option on this build. | Recheck conditions on a later build. Keep Keyboard › Software keyboard › Key feel & sounds › Key sounds (`keyboard-key-sounds`, device `keySounds`, [TypingSettingsTest](../app/src/test/java/io/github/yhzion/velo/ui/TypingSettingsTest.kt)). |
| Import Theme had a section without an individual setting anchor. | Preserve the section in the comparison. Leave theme import outside the move table. |
| The earlier release comparison identified Default folder for new sessions. Velo's New Tab with saves shells and commands per remote. | Leave `remote-details-tab-starts` in the saved host's details. [TabStartStoreTest](../app/src/test/java/io/github/yhzion/velo/TabStartStoreTest.kt) covers the per-ID store. A working directory requires separate evaluation; it became Terminal › New Sessions › Default folder (#1335). |
| Bold text uses bright colors already existed in Velo. | Move `appearance-bold-bright` to Terminal › Colors (#1079), keeping `boldBright` across connections. Check the route in `SettingsSearchReachTest`. |
| Velo connects to servers and offers a global program-to-phone clipboard write switch. | Keep pairing research in #1058 and clipboard reads in #1059. Move only the existing write permission (#1081). [RemoteControlSettingTest](../app/src/test/java/io/github/yhzion/velo/ui/RemoteControlSettingTest.kt) distinguishes it from per-host automation. |

## Android boundaries

Velo owns its settings, previews, and links to system flows. Android owns permissions, font file selection, notification channels and presentation, battery exemptions, and APK install confirmation. The browser owns Tailscale authentication and administration, and the active input method owns the keyboard. None of those surfaces inherit the settings sheet's tokens.

## Source files

- [Search](../app/src/main/java/io/github/yhzion/velo/ui/SettingsSearch.kt), [session](../app/src/main/java/io/github/yhzion/velo/ui/SettingsSession.kt), [Interface](../app/src/main/java/io/github/yhzion/velo/ui/SettingsWorkspace.kt), [Terminal](../app/src/main/java/io/github/yhzion/velo/ui/SettingsTerminal.kt), [Macros](../app/src/main/java/io/github/yhzion/velo/ui/MacroEditor.kt), [Remote Details](../app/src/main/java/io/github/yhzion/velo/ui/SshDetails.kt)

- [Settings shell](../app/src/main/java/io/github/yhzion/velo/ui/SettingsScreen.kt), [category navigation](../app/src/main/java/io/github/yhzion/velo/ui/SettingsNavigation.kt), [adaptive rows](../app/src/main/java/io/github/yhzion/velo/ui/theme/SettingLine.kt), [segmented choices](../app/src/main/java/io/github/yhzion/velo/ui/theme/Segmented.kt), [what the pages read and change](../app/src/main/java/io/github/yhzion/velo/ui/SettingsHost.kt), [Size and pane appearance](../app/src/main/java/io/github/yhzion/velo/ui/SettingsAppearance.kt), [Keyboard](../app/src/main/java/io/github/yhzion/velo/ui/SettingsKeyboard.kt), [Notifications](../app/src/main/java/io/github/yhzion/velo/ui/SettingsNotifications.kt), [Remote Hosts](../app/src/main/java/io/github/yhzion/velo/ui/SettingsRemotes.kt), [Tailscale](../app/src/main/java/io/github/yhzion/velo/ui/SettingsTailscale.kt), [SSH key](../app/src/main/java/io/github/yhzion/velo/ui/SshKeySettings.kt), [General](../app/src/main/java/io/github/yhzion/velo/ui/SettingsAbout.kt), [terminal font picker](../app/src/main/java/io/github/yhzion/velo/ui/TerminalFontPicker.kt), [background settings](../app/src/main/java/io/github/yhzion/velo/ui/BackgroundSettings.kt), [updates](../app/src/main/java/io/github/yhzion/velo/ui/AppUpdateSettings.kt), [open source licenses](../app/src/main/java/io/github/yhzion/velo/ui/LicenseSettings.kt) and [their manifest](../app/src/main/java/io/github/yhzion/velo/OpenSourceLicenses.kt)
- [Preferences](../app/src/main/java/io/github/yhzion/velo/Settings.kt), [key bar](../app/src/main/java/io/github/yhzion/velo/ui/KeyBar.kt), [key bar editors](../app/src/main/java/io/github/yhzion/velo/ui/KeyBarEditor.kt), [key layout rules](../app/src/main/java/io/github/yhzion/velo/ui/KeyLayoutRules.kt), [key layout core](../native/src/input/KeyLayout.zig), [key feel](../app/src/main/java/io/github/yhzion/velo/ui/KeyFeel.kt), [key feel core](../native/src/input/KeyFeel.zig), [key stroke core](../native/src/input/KeyStroke.zig), [key icons](../app/src/main/java/io/github/yhzion/velo/ui/KeyIcons.kt), [tap gestures](../app/src/main/java/io/github/yhzion/velo/ui/TapGestures.kt)
- [Rail position setting](../app/src/main/java/io/github/yhzion/velo/ui/RailPositionSetting.kt), [rail JNI bridge](../app/src/main/java/io/github/yhzion/velo/RailNative.kt), [rail side rules](../native/src/input/RailSide.zig), [double-tap wrapper](../app/src/main/java/io/github/yhzion/velo/ui/RailTap.kt), [double-tap detector](../native/src/input/DoubleTap.zig), [shake wrapper](../app/src/main/java/io/github/yhzion/velo/ui/RailShake.kt), [shake detector](../native/src/input/RailShake.zig), [shake sensor thread](../native/src/sys/shake.zig)
- [Remote dialogs](../app/src/main/java/io/github/yhzion/velo/ui/HostDialogs.kt), [dialog components](../app/src/main/java/io/github/yhzion/velo/ui/Dialogs.kt), [address input](../app/src/main/java/io/github/yhzion/velo/ui/RemoteAddressInput.kt), [remote icons](../app/src/main/java/io/github/yhzion/velo/ui/RemoteIcons.kt), [icon JNI bridge](../app/src/main/java/io/github/yhzion/velo/RemoteIconNative.kt), [icon catalog](../native/src/sidebar/RemoteIcon.zig), [reorder wrapper](../app/src/main/java/io/github/yhzion/velo/ui/Reorder.kt), [reorder JNI bridge](../app/src/main/java/io/github/yhzion/velo/ReorderNative.kt), [reorder rules](../native/src/sidebar/Reorder.zig)
- [Alert preferences](../app/src/main/java/io/github/yhzion/velo/PaneAlertStore.kt), [Android notifications](../app/src/main/java/io/github/yhzion/velo/PaneNotifications.kt), [background service](../app/src/main/java/io/github/yhzion/velo/BackgroundConnection.kt)
- [Metrics](../app/src/main/java/io/github/yhzion/velo/ui/theme/Metrics.kt), [palette](../app/src/main/java/io/github/yhzion/velo/ui/theme/Tokens.kt), [controls](../app/src/main/java/io/github/yhzion/velo/ui/theme/Controls.kt), [rows and buttons](../app/src/main/java/io/github/yhzion/velo/ui/theme/Components.kt), [fields](../app/src/main/java/io/github/yhzion/velo/ui/theme/Fields.kt), [overlays](../app/src/main/java/io/github/yhzion/velo/ui/theme/Overlays.kt)

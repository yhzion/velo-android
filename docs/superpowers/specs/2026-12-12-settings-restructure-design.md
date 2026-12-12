# Settings IA Restructure, State Retention, and Visual Accessibility (Phases 1–3)

Approved by the owner on 2026-12-12 (Option A 6-category IA, recommended defaults, and G1–G8 visual fidelity guardrails verified against live Jetpack Compose `FidelityCaptureTest` renders on `origin/main` `00d742b8`). Epic: #916.

## Intent

Velo's Settings sheet has solid individual controls and screen-reader fundamentals, but flat expansion without subpages has turned several top-level screens into multi-screen scrolls with high cognitive load. Measured directly from `FidelityCaptureTest` (393dp Fold8 cover width, ~680dp usable viewport, `UiSize.Medium`):

- **Keyboard**: 2,899dp (4.3 screens), zero subpages — 30+ key picker chips (~900dp), `Macros`, `Typing` + 6-row `Key feel` + `Try it` (~950dp), `Joystick` (~290dp), and `Tap gestures` (~230dp) stacked flat.
- **Appearance**: 2,099dp+ (3.1+ screens) — `Interface` mixes 8 behaviour/power rows (`Overview`, `Rail position`, `Minimized windows`, `Closing last tab`, `Undo Close lasts`, `Balance splits`, `Keep screen on`) with visual sizing, `PaneHighlightSettings` expands inline up to 670dp, and `Terminal` now also carries 5 cursor controls landed in #906 (`Cursor style`, `Force style`, `Thickness`, `Rounded corners`, `Smooth movement`), with #907 (`Line Height`) and #908 (`Bold Text Uses Bright Colors`) queued next.
- **Notifications**: 1,549dp (2.3 screens) — 5 alert kinds repeat 3 rows each (15 rows) flat below two master switches.
- **Remotes**: `RemoteDetailsPanel` squeezes server diagnostics, `Last ended`, `Links and questions`, `TabStartsEditor`, `SshRouteSetting`, `SshDetails`, and a scrolling `Done` button into a 386dp `PopoverSurface` (1,076–1,846dp tall).

Adversarial UI/UX review also uncovered 11 High-severity defects: fold/unfold `remember` disposal (H1), an unused `Proxy password` input field (H2), uncoupled Notification master switches (H3), the cramped `RemoteDetailsPanel` popover (H4), two unconfirmed destructive 1-tap actions (`Split one row again`, `Host key → Forget`, H5), no imported font deletion (H6), 42%-dimmed `KeyList` chips failing WCAG AA (H7), stacked/adjacent controls dropping below 48dp at `UiSize.Small` (H8), missing `VeloSlider` keyboard focus ring and Settings `Escape` handling (H9), SV color-box scroll hijacking and silent last-key refusal (H10), and `Updates` downgrade silence plus raw Material3 widgets inside `MacroEditor` (H11).

This design restructures Settings so every top-level category fits in ~1 screen with predictable subpage entry rules, adds global settings search, resolves H1–H11, and enforces visual fidelity guardrails so Velo keeps its established dark Compose design language.

## Goals

- Every top-level category page fits within ~0.5–1.0 screen (≤ 720dp at 393dp `UiSize.Medium`).
- One mental model per category: visual appearance in `Appearance`, window/tab/power behaviour in `Workspace`, input/keybar in `Keyboard`, alerts/background in `Notifications`, hosts/SSH/Tailscale in `Remotes`, app metadata/updates/licenses in `About`.
- One predictable rule for subpages: simple switches and short choices (2–4 options) stay inline; interactive editors, multi-row pickers/lists, and composite detail screens sit behind a `NavigationRow` showing a concise current-value summary.
- Zero-guess findability via `SearchField` at the top of folded Home and the unfolded sidebar, jumping straight to any row (including inside subpages) with `Modifier.shownSetting(tag)`.
- Zero state loss when folding or unfolding Fold8 across the 600dp `expanded` boundary.
- WCAG 2.2 AA text contrast (≥ 4.5:1) on every active control, SC 1.4.11 non-text contrast (≥ 3.0:1) on selection/group/focus states, and ≥ 48dp touch height on stacked/adjacent interactive controls even at `UiSize.Small`.

## Non-goals

- Redesigning Velo's dark visual language, surface palette, or `VeloSwitch` / `GroupCard` aesthetic (see [Visual Fidelity Guardrails](#visual-fidelity-guardrails-g1g8)).
- Adding a light theme to Settings.
- Rewriting `Terminal` core rendering or SSH transport protocols.
- Moving `Key bar` layout logic out of Zig core (`KeyBarLayout`).

## Anti-goals

- Copying HTML prototype chrome drift into Compose (e.g., turning transparent `GroupCard` into raised cards, adding 2-line summaries to the unfolded sidebar, or replacing `< Parent` breadcrumbs with circular buttons).
- Losing user work silently on fold/unfold, accidental dialog dismissal, or single-tap destructive actions.
- Keeping decorative dead inputs (`Proxy password`) or leaving child toggles visually live when a master switch overrides them.

## Visual Fidelity Guardrails (G1–G8)

Established by 1:1 side-by-side capture comparison between real Compose `FidelityCaptureTest` renders (420dpi) and the design prototype. Every implementation leaf MUST obey these guardrails:

| ID | Rule | Rationale |
|---|---|---|
| **G1** | Keep `GroupCard` transparent (`sheet.surface` `#0F1015`), `12dp` radius (`radii.group`), and 1-row horizontal `SettingRow` layouts (`Size`, `Pane style`, `Overview`, `Rail position`, `Minimized windows`, `Closing last tab`). Do NOT switch `GroupCard` to `raised` `#15171D` or stack 2–3 option segments onto two lines. | Preserves Velo's crisp flat density (`rowH` 60dp vs 98.8dp bloat) and exact `Controls` board grammar. |
| **G2** | On folded Home (`chevrons = true`), keep individual bordered category cards (`radii.card` `16dp`, `8dp` gap, `#0F1015` fill). Insert `SearchField` cleanly above the cards; do NOT merge categories into one raised card. | Matches `SetNav` canonical look and preserves clear touch separation between categories. |
| **G3** | On unfolded Settings (`expanded = true`), keep `sizes.sheetList` (`236dp`) **1-line title-only** sidebar rows (`radii.nav` `30dp`, `32dp` icon tiles) plus `1dp` header bottom and sidebar end dividers (`drawBottomLine` / `drawEndLine`). Place `SearchField` at the top of the sidebar and mark the selected category with a `3dp` `#63A2F6` left bar + subtle edge. Do NOT add 2-line summaries to the unfolded sidebar or widen it to 268dp. | Preserves right-pane reading width and avoids visual noise in the persistent navigation rail. |
| **G4** | On unfolded subpages, keep the accent `< Parent` text breadcrumb above `pageTitle` (`SettingsScreen.kt:378–399`). Do NOT replace it with a circular glass Back button. | Explicitly names the parent category above the title, giving stronger spatial orientation. |
| **G5** | Keep sentence-case `GroupHeader` labels (`Interface`, `Program activity`, `Alerts`, `13sp Medium`). Do NOT convert headers to ALL-CAPS. | Matches every other Velo screen. |
| **G6** | Inside the new `Key feel & sounds` subpage, preserve the real controls verbatim: 3-step `Volume` `VeloSegmented` (`Soft / Medium / Loud`), 6 descriptive radio rows (`Pebbles in hand` … `Capacitive domes`), and the 7-key `Try it` bar. Do NOT replace `Volume` with a 0–100% slider or abbreviate `Key feel` into a segmented strip. | Preserves existing audio/haptic semantics and descriptive copy. |
| **G7** | Inside `Terminal Font`, preserve `Text style` menu, `Monospaced / All fonts` filter, live `Aa 00 1Il` preview, and checkmark selection (adding only imported-font delete + search clear `X`). Inside `Alert types`, preserve the 5 colored status dots and compact 2-row-per-alert layout. | Avoids regressing existing capabilities or inflating row counts. |
| **G8** | Preserve filled `VeloSwitch` (`51×31dp`) and inset `VeloSegmented` track geometry. On `KeyList` `onBar` chips, keep the existing top-right check badge, remove `OnBarAlpha = 0.42f` so chips stay 100% opaque, and add a `2dp` `#63A2F6` outer ring. | Solves H7 contrast failure seamlessly inside Velo's keycap grammar without mutating switch style. |

## Approved Decisions

All open design questions were resolved with the owner's approval of Option A and recommended defaults:

| ID | Topic | Approved Decision |
|---|---|---|
| **D1** | Top-level IA | **Option A**: 6 categories — `Appearance`, `Workspace`, `Keyboard`, `Notifications`, `Remotes`, `About`, plus top `SearchField`. |
| **D2** | `Workspace` category icon tint | `CategoryTints.workspace = Color(0xFF7A5212)` (warm bronze; white icon contrast 6.90:1). |
| **D3** | SC 1.4.11 selection & group boundaries | Keep dark surface fills; add `selectedEdge = Color(0xFF9EA2AA)` (5.91:1 on `glass` `#24262B`) 1.5dp ring on selected `VeloSegmented` cells, `3dp` `#63A2F6` left indicator bar (6.64–7.47:1) on unfolded selected sidebar pill, and `groupEdge = Color(0xFF61656E)` (3.25:1 on `#0F1015`) on `GroupCard` borders. |
| **D4** | `AddRemoteDialog` complexity | 1-step lightweight dialog (Label + Address + 48dp QR button). Jump chain, proxy, tab starts, and link settings live on `Remote Details`; offer direct transition into `Remote Details` after adding an SSH remote. |
| **D5** | `Alert types` under OFF master switches | Keep saved per-kind toggles intact in `SharedPreferences`; disable/dim only the blocked axis (notification axis when `activityNotices` is off or OS permission denied; sound axis when `activitySounds` is off), with a top status banner and `Change` shortcut back to `Notifications`. |
| **D6** | `Keep keyboard open` wording | Clarify label/subtitle to reflect actual 1-shot connect behavior (`Open keyboard when a session connects` + subtitle clarifying it does not lock the keyboard open). |
| **D7** | Imported font deletion | Add `Delete` action with confirmation dialog (`Remove imported font?`) on imported rows in `TerminalFontPicker`; if the deleted font is active, fall back to `TerminalFont.JETBRAINS` and call `pushFont()`. |
| **D8** | `#906` Cursor cluster placement | Group all 5 cursor controls (`Cursor style`, `Force style`, `Thickness`, `Rounded corners`, `Smooth movement` + `rememberAnimatorScale` push) behind `Appearance → Terminal → Cursor` `NavigationRow` → `SettingsLevel.Cursor`, keeping `Appearance` under 1 screen (~630dp) with headroom for #907 and #908. |

## Phase 1: Information Architecture & Navigation

### Category Roster and Summaries

| Category | ID | Tint | Summary (folded Home) | Top-level contents | Subpages |
|---|---|---|---|---|---|
| `Appearance` | `appearance` | `#5B4FC4` | `Size, highlight color, font, cursor` | `Display` (`Size`, `Pane style`, `Highlight color` nav); `Terminal` (`Font` nav, `Font size` + preview, `Improve text contrast`, `Cursor` nav) | `Highlight color`, `Terminal Font`, `Cursor` |
| `Workspace` | `workspace` | `#7A5212` | `Overview, rail, closing tabs, screen on` | `Layout` (`Overview` + sub, `Rail position` + conditional `Switch action` + sub, `Minimized windows`); `Tabs & splits` (`Closing last tab` + sub, `Undo Close lasts`, `Balance splits` + sub); `Device` (`Keep screen on while using Velo`) | None |
| `Keyboard` | `keyboard` | `#3E4A5E` | `Key bar, macros, key feel, tap gestures` | `Bar & shortcuts` (`Key bar` nav, `Macros` nav); `Software keyboard` (`Open keyboard when a session connects`, `Open keyboard from its button only`, `Key feel & sounds` nav); `Gestures` (`Tap gestures` nav) | `Key bar` (incl. `Joystick` + `Advanced › Draw keys on their own surface`), `Macros`, `Key feel & sounds`, `Tap gestures` |
| `Notifications` | `notifications` | `#9A3B62` | `Alerts, sounds, background` | `Program activity` (`Show background notifications`, permission banner when blocked, `Play activity sounds`, `Sound volume` + silence note, `Alert types` nav); `Background` (`Stay connected in the background`, `Battery`) | `Alert types` |
| `Remotes` | `remotes` | `#2F6B57` | `Tailscale, SSH key, saved, remote control` | `This Device` (`Tailscale` nav); `SSH` (`SSH key` nav); `Saved` (tappable remote rows → `Remote Details`, `…` quick menu, forwarded ports, `Add Remote`); `Remote Control` (`Programs may copy to this phone` + per-remote links pointer) | `Tailscale`, `SSH key`, `Remote Details` |
| `About` | `about` | `#2F5E9E` | Version + update status | App card, `Updates` nav, `Open source licenses` nav, `Source`, `Copy version info`, `Copy debug info` | `Updates`, `Open source licenses` → `License` |

### `SettingsLevel` Enum and `SettingsRoute`

Extend `SettingsLevel`:
- Existing: `Device("Tailscale")`, `Font("Terminal Font")`, `Updates("Updates")`, `SshKey(SSH_KEY_ROW)`, `Licenses("Open source licenses")`, `License("License")`.
- New: `Highlight("Highlight color")`, `Cursor("Cursor")`, `KeyBar("Key bar")`, `Macros("Macros")`, `KeyFeel("Key feel & sounds")`, `TapGestures("Tap gestures")`, `AlertTypes("Alert types")`, `RemoteDetails("")` (title resolved dynamically from `SettingsRoute.remoteId`).

Add `remoteId: String? = null` to `SettingsRoute`. When `SettingsLevel.License` falls back to the list because a license id is missing, the header title resolves to `"Open source licenses"` rather than `"License"`.

### `NavigationRow` Summary Format

Right-aligned `secondary` (`#8C8F94`, 5.86:1), single line, ellipsized at end, up to 3 ` · `-joined tokens (`Off` when disabled; warning dot `#FF9F0A` paired with explicit text when action is needed). Examples:
- `Highlight color`: 12dp color swatch + `Blue` or `Custom #63A2F6`
- `Cursor`: `Block · Default · Smooth`
- `Key bar`: `Two rows · 12 keys`
- `Macros`: `3 saved` / `None`
- `Key feel & sounds`: `Haptics · Medium · Pebbles in hand`
- `Tap gestures`: `Off` / `2x Tab · 3x Enter`
- `Alert types`: `4 notify · 4 sound` / `Off`

### `RexLinks.kt` Compatibility & `SettingsSearch`

- Extend `shown(category, tag, level = null)` so deep links open the right subpage before scrolling and highlighting via `Modifier.shownSetting(tag)`.
- Preserve every existing `rex://settings/...` slug; alias legacy `appearance-*` tags moved to `Workspace` (`appearance-overview`, `appearance-rail-position`, `appearance-rail-switch-action`, `appearance-capsule-corner`, `appearance-last-tab`, `appearance-undo-close`, `appearance-auto-balance`, `appearance-keep-screen-on`) to their new `workspace-*` tags before lookup.
- Add new slugs: `workspace`, `highlightcolor`, `cursor`, `keybar`, `macros`, `keyfeel`, `tapgestures`, `alerts`.
- Deliver incoming `rex://settings/...` intents even when Settings is already open (`MainActivity.kt:197`).
- `SettingsSearch.kt` maintains a static `List<SettingEntry>` covering every row tag, title, subtitle, category, optional `level`, English + Korean synonyms (`undo`/`되돌리기`, `clipboard`/`클립보드`, `joystick`/`조이스틱`, `proxy`/`프록시`, `battery`/`배터리`, `cursor`/`커서`, `font`/`글꼴`, `macro`/`매크로`, `key feel`/`키감`, `tailscale`/`vpn`), and visibility predicate (`shown`). Hidden conditional rows remain discoverable with a prerequisite hint (`Shown when Rail position is Dynamic`) that jumps to the prerequisite row.

## Phase 2: State Retention & Core UX Fixes

- **H1 (Fold/unfold state loss)**: Unify the Settings detail composable inside `remember { movableContentOf { ... } }` above the `if (expanded)` branch in `SettingsScreen.kt:279,305`. Hoist fold-surviving state (`SettingsSession`: nav stack, search query, `AddRemoteDialog` draft, `PaneHighlightSettings` hex draft, `UpdateController` release check + download job + verified APK, `SshKeyController` passphrase busy state, `Tailscale` form state) above `SettingsLayout`.
- **H2 (Dead `Proxy password` input)**: Remove `VeloTextField(draft.password, ...)` from `SshRouteEditor.kt:194–196`; retain only the concise note explaining Velo prompts when a proxy requires sign-in. Style `"Needs attention"` with `warning` / `dangerText`.
- **H3 (`Notifications` master coupling & silence notes)**: Couple `Alert types` switches strictly to `activityNotices` (plus OS permission) and `activitySounds` (Decision D5). Show explicit reason copy in permission-blocked banners covering all blocked permissions. Add discrete steps, commit `Sound volume` on `onValueChangeFinished`, and display the silence/vibrate/DND/0% note matching `SettingsTyping.kt`.
- **H4 (`RemoteDetails` subpage & lightweight `AddRemoteDialog`)**: Retire the 386dp `RemoteDetailsPanel` popover (`SshDetails.kt:369–399`). Tapping a saved remote row opens `SettingsLevel.RemoteDetails` organized into 3 clean sections: `Diagnostics`, `Security & route` (Host key, Jump hosts, Proxy), and `Automation` (`Links and questions`, `New Tab with` `TabStartsEditor` rejecting blank entries). Streamline `AddRemoteDialog` per Decision D4 and warn before discarding dirty drafts.
- **H5 (Destructive 1-tap confirmations)**: Gate `Split one row again` (`SettingsKeyboard.kt:317–323`) behind `"Reset two-row layout?"` confirmation and SSH `Host key → Forget` (`SshDetails.kt:117,625–645`) behind `"Forget host key and saved passwords?"` confirmation.
- **H6 (Imported font deletion)**: Add `TerminalFonts.deleteImported(id)` and confirmed removal on imported font rows in `TerminalFontPicker` (Decision D7), add search clear `X`, enforce pre-copy file size limit, and surface `FontSizePreview` load failures accessibly.
- **H11 (`Updates` & `MacroEditor`)**: Surface numeric download percentage + explicit `Cancel` button, `dangerText` errors, notification-permission settings link, and an explicit downgrade notice when `installed.versionCode >= latestChannel.versionCode`. Migrate `MacroEditor` (and `RenameDialog`) off Material3 `OutlinedTextField` / `FilterChip` / 65-item flat `DropdownMenu` onto `VeloTextField`, `VeloSegmented`, searchable key picker, `dangerText` error copy, destructive `Delete macro`, dirty-draft guard, and a shortcut to place the saved macro on the Key bar.
- **Additional Medium/Low polish**: Copy confirmation feedback across Tailscale/SSH without Android 13+ double-toasting in About; single actionable Tailscale status card per state + node-restart note on `Send logs`; inline KDF spinner and imported-key affordance in `SshKeySettings`; confirmation/undo on forwarded-port stop; `OneRowPreview` edge fade color match (`KeyBarEditor.kt:784`); accurate docked-sidebar check in `"This screen uses one/two rows"`; single-tap delay note and dual-`None` guard in `Tap gestures`; unified `"Update available"` contentDescription; searchable `OpenSourceLicenseList` (66 entries).

## Phase 3: Accessibility, Contrast, Touch & Keyboard Polish

### Verified WCAG 2.2 Contrast Table (independently re-verified in Python)

| Element | Foreground / Background | Ratio | Standard |
|---|---|---|---|
| `CategoryTints.workspace` tile icon | `#FFFFFF` / `#7A5212` | 6.90:1 | AA ≥ 4.5:1 PASS |
| Unfolded selected sidebar indicator bar | `#63A2F6` / `#0B0C11` (`sidebar.surface`) | 7.47:1 | SC 1.4.11 ≥ 3.0:1 PASS |
| Unfolded selected sidebar indicator bar | `#63A2F6` / `#191A1F` (`sidebar.selected`) | 6.64:1 | SC 1.4.11 ≥ 3.0:1 PASS |
| `VeloSegmented` selected cell edge (`selectedEdge`) | `#9EA2AA` / `#24262B` (`sheet.glass`) | 5.91:1 | SC 1.4.11 ≥ 3.0:1 PASS |
| `GroupCard` border (`groupEdge`) | `#61656E` / `#0F1015` (`sheet.surface`) | 3.25:1 | SC 1.4.11 ≥ 3.0:1 PASS |
| `VeloSlider` keyboard focus ring | `#63A2F6` / `#0F1015` (2dp stroke, 2dp gap) | 7.26:1 | SC 1.4.11 ≥ 3.0:1 PASS |
| `KeyList` `onBar` ring + check badge (100% opaque, H7) | `#63A2F6` ring / `#0F1015`, `#0B0C11` check / `#63A2F6` | 7.26:1 / 7.47:1 | AA & SC 1.4.11 PASS |
| `KeyList` `onBar` legends (100% opaque, replacing 42% dim) | `escape` 5.82:1, `modifier` 5.96:1, `navigation` 11.79:1, `base` 11.09:1 | ≥ 5.82:1 | AA ≥ 4.5:1 PASS |

### Touch Targets, Keyboard Navigation & Gesture Safety

- **H8 (48dp floor at `UiSize.Small`)**: Enforce `heightIn(min = 48.dp)` / `sizeIn(minWidth = 48.dp, minHeight = 48.dp)` on stacked and adjacent controls that currently drop to 33.9–44.0dp: `AddRemoteDialog` QR button (`HostDialogs.kt:114`), stacked Tailscale IPv4/IPv6 copy buttons (`SettingsTailscale.kt:506`), `TerminalFontPicker` font rows (`:256`), `AppUpdateSettings` `Show all changes` (`:293`), `LicenseSettings` `Project home` (`:296`), `MacroEditor` step rows (`:112`), and shared `GroupCard` interactive rows.
- **H9 (`VeloSlider` focus + `Escape` stack)**: Draw `2dp` `#63A2F6` focus ring on `VeloSlider` when focused; handle hardware `Key.Escape` across 5 levels in `SettingsScreen.kt` (active dialog/sheet → active search query → subpage back → folded category back → close Settings).
- **H10 (SV box scroll isolation & last-key refusal)**: Isolate 2D SV square pointer drag from parent vertical scroll and add `LiveRegionMode.Polite` on low-contrast warnings (`PaneHighlightSettings.kt`); provide haptic rejection + spoken/inline guidance (`Keep at least one key on the bar`) when tapping the last key on the Key bar.
- **`SegmentCell` wrapping**: Permit up to 2 lines instead of single-line ellipsis so large `fontScale` (1.5–2.0x) never truncates option labels.

## Delivery & Wave Plan

Every leaf under Epic #916 owns a strictly disjoint set of files so Wave 1 runs in parallel without merge conflicts:

| Wave | Issue | Scope & Exclusive Ownership | Depends on |
|---|---|---|---|
| Wave 0 | #917 (L0) | `Tokens.kt`, `Controls.kt`, `Metrics.kt`, `Components.kt` — Workspace tint, SC 1.4.11 boundaries, 48dp floor, `VeloSlider` focus ring, `SegmentCell` wrapping | — |
| Wave 0 | #918 (L1) | `SettingsScreen.kt`, `SettingsHost.kt`, `SettingsSession.kt`, `SettingsSearch.kt`, `RexLinks.kt`, `MainActivity.kt`, `ic_category_workspace.xml` — 6 categories, `movableContentOf` state retention, `Escape`, search, deep links | #917 |
| Wave 1 | #919 (L2) | `SettingsAppearance.kt`, `SettingsWorkspace.kt`, `PaneHighlightSettings.kt`, `TerminalFontPicker.kt`, `FontSizePreview.kt`, `OverviewLayoutSetting.kt`, `RailPositionSetting.kt`, `CapsuleCornerSetting.kt`, `TerminalFonts.kt` | #917, #918 |
| Wave 1 | #920 (L3) | `SettingsKeyboard.kt`, `KeyBarEditor.kt`, `SettingsTyping.kt`, `MacroEditor.kt` | #917, #918 |
| Wave 1 | #921 (L4) | `SettingsNotifications.kt`, `BackgroundSettings.kt` | #917, #918 |
| Wave 1 | #922 (L5) | `SettingsRemotes.kt`, `SshDetails.kt`, `SshRouteEditor.kt`, `HostDialogs.kt`, `TabStarts.kt`, `SettingsTailscale.kt`, `SshKeySettings.kt`, `Dialogs.kt` | #917, #918 |
| Wave 1 | #923 (L6) | `SettingsAbout.kt`, `AppUpdateSettings.kt`, `LicenseSettings.kt` | #917, #918 |
| Wave 2 | #924 (L7) | `docs/settings-design.md`, `SettingsScenes.kt`, `SettingsScrollFocusTest.kt`, `SettingsShownSettingTest.kt` | #919–#923 |

## Testing & Verification

- Each Wave 0 and Wave 1 leaf runs scoped `:app:testDebugUnitTest` covering its own components, contrast math, state retention across 393dp ↔ 900dp width switches, 48dp hit-box assertions at `UiSize.Small`, and `Escape` dismissal.
- Wave 2 (#924) updates `SettingsScenes`, runs `FidelityCaptureTest` at both 393dp and 900dp, and verifies rendered PNGs against Guardrails G1–G8 plus top-level height ≤ 1.1 screens.
- Device-only verification on Fold8 (cover + unfolded, `fontScale` 2.0, hardware keyboard `Escape`, TalkBack swipe order, SV box vertical scroll feel, Android 13+ clipboard double-toast check) is performed once Wave 2 lands before release tagging.

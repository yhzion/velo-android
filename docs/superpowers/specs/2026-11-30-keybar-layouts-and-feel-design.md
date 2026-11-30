# Key bar: one-row and two-row layouts, Velo keycaps, and press feel

Approved by the owner on 2026-11-30. Design canvas:
https://claude.ai/artifact/VU321m4MNR9uf25HpaqnLs (25 boards; the spec tables are on `Main`,
`Caps`, `Haptics`, `Sound`, `Unity` and `Legends`).

## Intent

Arranging the key bar is hard today. Keys are added by toggling chips, the app decides where a
new key goes, and **Edit order** turns the keys into a vertical list whose arrows move one key
one step. Moving the ninth key to the front takes eight taps; a fully reversed bar of nine
takes 36. The list is vertical while the bar is horizontal, so the user has to map one onto the
other in their head.

Two more needs came up while designing:

- On a narrow upright screen the bar breaks into two rows, and there the owner wants a
  keyboard-like arrangement (an inverted-T of arrows) that does not fit the one-row order.
- The owner treats the key bar as an experience more than a feature: the keys should look like
  a well-made physical device's buttons, and every press should be felt and heard as one
  physical event.

## Goals

- Long-press a key on the settings preview and drag it where it should go; what the preview
  shows is the bar.
- Two saved layouts: a **one-row** order and a **two-row grid**. The bar uses the two-row grid
  whenever it has to show two rows, on any device.
- The two-row grid keeps columns aligned and allows empty cells.
- One Velo keycap look for everyone: flat matte faces, low walls, four function colours.
- Every press is felt twice (down and up) and, with sound allowed, heard as a short natural
  synthesized click; a held repeating key has its own quiet sound.
- Sight, touch and sound start together and carry the same weight.

## Non-goals

- Columns pinned while the rest scrolls.
- Themes, a theme picker, or per-key colours.
- Three or more rows.
- Editing on the workspace's bar (its long press repeats keys).
- Recorded sound files; changing when a key is sent (it stays as today).

## Anti-goals

The work fails, even if it functions, when:

- the senses disagree: a sound before the key moves, a vibration that lags, a heavy-looking key
  with a light sound;
- the same key looks different on different screens (a legend that changes with width);
- the sound reads as "a phone speaker playing a clip" or the repeat sound becomes irritating;
- the bar becomes loud and tiring to look at.

## Approaches considered

| Question | Options | Chosen | Why |
|---|---|---|---|
| Where to drag | On the bar preview; in the vertical list with handles | Bar preview | The result is visible as it is made, and adding and placing become one gesture. |
| What to save separately | By window width class; by the two-row situation | Two-row situation | Folded and unfolded inner screens are both upright, so width/orientation do not separate what the owner sees; "two rows" is exactly what they want to arrange differently. |
| Two-row cells | Aligned grid with empty cells; aligned, no empties; free rows | Aligned with empty cells | Arrow clusters stay aligned whatever the key count, and moving one key never shifts others. |
| Two rows wider than the bar | Scroll both rows together; scroll each row; shrink caps; cap the columns | Together | Keeps the grid aligned; same gesture as the one-row bar. Column caps break on other devices and text sizes. |
| Word legends on narrow caps | Three letters everywhere; abbreviate when narrow; shrink the font; symbols | Three letters everywhere | Consistent on every screen and fits the narrowest cap at one size. |

## Which layout the bar uses

| Situation | Layout |
|---|---|
| Window taller than wide, and the one-row layout does not fit in one row at the minimum cap width | Two-row grid |
| Every other case | One-row layout |
| The chosen layout is wider than the bar | It scrolls sideways; two rows scroll as one block |

- Only the one-row layout decides, so editing the grid never changes which layout is in use.
  Split screen is judged by the window, like everything else.
- The minimum cap width stays `sizes.key` (36 dp at Medium) and the gap `sizes.keyGap` (6 dp). A grid wider than the bar keeps its caps at that least width (wider only where a legend needs it), as an overflowing one-row bar does; the canvas's `Bar` board draws 40 dp for it, an approximation of the drawing.
- Before this work, a bar that does not fit in two rows falls back to one scrolling row; from now on the
  two-row grid scrolls instead.

## Saved data

| Key | Content |
|---|---|
| `keyBar` (existing) | One-row layout, as today. Existing users keep theirs unchanged. |
| `keyBarGrid` (new) | Two-row grid: two rows of equal length, each cell a key name or empty. Absent means "the one-row layout split in half" (first row takes the larger half). |
| `twoRowWidth` (new) | The bar width (dp) the last time the two-row grid was shown. Used for the edge line in Settings. |

- The grid is derived from the one-row layout until the user moves, adds or removes anything in
  the two-row editor; from then on it is saved on its own and keeps its own key set.
- **Split one row again** clears `keyBarGrid`.
- On save, columns empty in both rows are removed.
- A saved key the app no longer offers stays removable, as today.
- The bar keeps one key at least, in both layouts (decided in #383): the core refuses to remove, toggle off or drop off the only key (`rowRemove`, `rowToggle`, `Grid.remove`, `Grid.toggle`).
- A modifier armed on one layout that the next layout lacks lets go (`KeyLayout.keepArmed`, #380), so that a latch nobody can see never reaches the next key.

## Settings › Keyboard › Key bar

- A segmented **Layout: One row | Two rows** above the preview. A dot marks the layout this
  screen uses, and a line under it says "This screen uses one row." or "...two rows."
- The preview is always editable; **Edit order** and the arrow list go away.
- One row is drawn at the settings page's width and scrolls if it overflows. Two rows are drawn
  at `twoRowWidth` (or the current bar width when unknown); columns past that width are dimmed
  (black 55%) behind a 2 dp dashed accent line, with the caption "As on your last two-row
  screen · N dp".
- Below the preview, the keys that can be on the bar, grouped Modifiers / Editing / Navigation,
  drawn as Velo keycaps. A key already on the bar is dimmed to 42% with an accent check badge.

| Gesture | One row | Two rows |
|---|---|---|
| Long-press a bar key (Android long-press timeout) | The key lifts (1.08×, 2 dp accent outline, shadow) and follows the finger | Same; an extra dashed column appears at the right end while dragging |
| Drag over another key | Neighbours slide aside to open a slot (150 ms, decelerate) | That key gets a 2 dp accent outline; dropping swaps the two |
| Drag over an empty cell or the extra column | — | The cell shows accent dashes on 14% accent; dropping moves the key there and leaves its old cell empty |
| Drag off the bar | The key list turns into a "Drop to remove" zone (1.5 dp dashed `#FF6B61` on 10% `#FF453A`); dropping removes it | Same; its cell becomes empty |
| Drag a key from the list onto the bar | Inserted where dropped | Placed in the cell dropped on; a key already there leaves the bar |
| Tap a key in the list | Adds it (today's rule: end, before a trailing Backspace, `/` first) or removes it | Adds it to the first empty cell, else a new column; or removes it |
| Drag near the bar's edge | The bar scrolls that way when it overflows | Same |
| Drag near the page's top or bottom edge | The Keyboard page scrolls under the held key (#392), as far as the preview or the end of the key list | Same |

- Scrolling while a key is held (#392): nothing scrolls, the bar or the page, before the finger has moved a touch slop from where it lifted the key (`Reorder.scrollArmed`); and nothing scrolls toward an edge the finger is leaving, moving more than a quarter of the slop away along the list (`Reorder.autoScroll`'s `drift`), so a list never moves against the finger. The sidebar's row drag follows the same rules.
- Hint lines (English, as the app): one row "Long-press a key to move it. Drag it off the bar
  to remove it."; two rows (start) "Starts as your one row split in half. Move any key and the
  two rows are kept on their own."; two rows "Drop a key on another to swap them, or on an empty
  cell to move it. Drag it off the bar to remove it."
- On the unfolded sheet the same page sits beside the categories (board `SetOpenKeyboard`).
- **Typing** gains **Key sounds** (default on) with "Only while your phone's sound is on.", and
  **Haptic feedback** gets "Each key clicks as it goes down and comes back up." Under them: **Volume** (Soft, Medium, Loud),
  **Key feel** (the six presets, each a name and a line), a **Try it** bar of seven keys, and notes that say when a vibrating or
  muted phone, or a slow audio output, keeps the keys silent. The rows, words and rules are in
  [Settings design](../../settings-design.md#typing) (#402).

### TalkBack

- Each preview key has custom actions: one row "Move earlier", "Move later"; two rows "Move
  up", "Move down", "Move left", "Move right"; both "Remove".
- In the two-row editor empty cells are read, e.g. "Empty, row 1, column 6".
- After a move, a polite announcement names the new place, e.g. "Tab, row 2, column 2", read from the grid as saved (saving trims empty columns, so the column can differ from the one dropped on); in one row "Tab, position 2 of 12".
- After Remove (#393), a polite announcement says "Tab removed", and in the two rows "Tab removed, row 2". The focus goes to the key that took the cell, else the one before it, else the key list's heading. After **Split one row again** it says "Two rows follow the one-row order again" and the focus goes to the first key of the two rows. The bar's last key has no Remove action.
- The key list stays checkboxes. Spoken names stay full words ("Control", "Home").

## Velo keycaps

The canvas boards `Caps` and `Legends` are the reference.

| Group | Keys | Face (top → bottom) | Skirt (top → bottom) | Legend | Contrast |
|---|---|---|---|---|---|
| Escape | Esc | `#F05A2E` → `#E9532A` | `#A93A1A` → `#8F3015` | `#1A0B05` | 5.7 |
| Base | Tab, BackTab, Enter, /, ~, \|, -, Space, Paste, Backspace, Delete | `#303135` → `#2D2E32` | `#1D1E21` → `#18191B` | `#ECECEC` | 11.5 |
| Modifier | Ctrl, Alt, Shift | `#5A5C62` → `#56585E` | `#3C3D42` → `#333438` | `#F4F4F4` | 6.3 |
| Navigation | arrows, Home, End, PgUp, PgDn | `#D4D3CF` → `#CDCCC8` | `#9C9B97` → `#8A8985` | `#1A1A1C` | 11.0 |
| Latched modifier | an armed Ctrl/Alt/Shift | `#86ABF6` → `#7FA6F5` | `#3F5E9C` → `#334E84` | `#0B0C11` | 8.0 |

- Geometry: cap 44 dp high, at least 36 dp wide; skirt radius 6 dp, face radius 4 dp, face 2 dp
  in from the sides. Front wall 3 dp at rest, 1 dp pressed (the face moves down 2 dp). These
  radii replace the concentric 10 dp of #218 for the caps only; the strip keeps 16 dp.
- Face: matte (top-to-bottom lightness differs by 1.2% on a base key, 1.6% on a modifier, 2.2% on Esc and 2.75% on a navigation key; the table's colours are the reference), a 1 dp top light (white 8%, 35% on
  navigation keys) and a 1 dp bottom shade (black 18%); pressed or latched, an inner top shadow
  (black 35%, 2 dp blur) instead. A fine grain overlay (the canvas's own soft-noise tile, laid at 0.5 dp a cell, 7%, overlay blend).
- Strip: `#111214`, 1 dp `#26272B` hairline, 16 dp radius, inner shadow black 60% 2 dp.
- Legends: JetBrains Mono SemiBold 11 sp, centred, following Android's font scale as today; a cap widens to fit its legend (`keyCaps`' label need), and the layout decision uses that measured fit. Only Esc → `ESC`, Ctrl → `CTL` and Alt → `ALT`
  are words (decided in #381: the one-character keys / ~ | - are icons, as the canvas draws them); every other key is an 18 dp icon (stroke 2).
  Home is a north-west arrow into a corner, End a south-east one (paths on `Legends`).
  Measured on the canvas, the narrowest cap leaves 7.8 dp beside a word and 9 dp beside an icon.
- The disabled bar (paused input) draws every cap whole at 40% opacity, face, skirt and legend, and takes no taps (decided in #381: a grey legend on a modifier's face was 1.06 to 1).

## Motion

- Press: the face goes down at once (no animation), in the frame after the touch.
- Release: the face returns in 90 ms with a tiny overshoot (at most 0.3 dp).
- A latched modifier stays down until the next key uses it.
- Nothing slides sideways, scales or flashes on the workspace bar. In Settings, neighbours move
  aside in 150 ms with a decelerating curve; the lifted key scales to 1.08.

## Haptics (press feel)

Felt on touch down and on release, not on click, as it was before this work. `Haptic feedback` (default on) and
Android's touch-vibration setting both gate it.

| Moment | Android 12+ with composition primitives | Fallback |
|---|---|---|
| Finger down on a key | `PRIMITIVE_CLICK` 0.7 | `KEYBOARD_PRESS` |
| Finger down on Esc | `PRIMITIVE_CLICK` 1.0 | `KEYBOARD_PRESS` |
| Finger down on a navigation key | `PRIMITIVE_CLICK` 0.55 | `KEYBOARD_PRESS` |
| Finger down on a modifier | `PRIMITIVE_CLICK` 0.7 | `KEYBOARD_PRESS` |
| Finger up | `PRIMITIVE_TICK` 0.3 | `KEYBOARD_RELEASE` |
| Finger up that latches a modifier (the catch) | `CLICK` 0.8, then `TICK` 0.5 after 35 ms | `TOGGLE_ON` (API 34+), else `KEYBOARD_RELEASE` |
| Finger up that unlatches a modifier | `PRIMITIVE_TICK` 0.6 | `TOGGLE_OFF` (API 34+), else `KEYBOARD_RELEASE` |
| Each repeat of a held key | `PRIMITIVE_LOW_TICK` 0.4 | `CLOCK_TICK` |
| Settings: lift | `PRIMITIVE_THUD` 0.6 | `LONG_PRESS` |
| Settings: cross a cell boundary | `SEGMENT_TICK` | `CLOCK_TICK` |
| Settings: drop / remove | `CONFIRM` / `REJECT` | `CONFIRM` / `LONG_PRESS` |

Numbers are starting values; final strengths are tuned on the Fold 8 and the Velvet.

Recorded after the build (#384, #401):

- The table above is the **Pebbles in hand** preset, the default. Each of the six key feel presets (Pebbles in hand, Pebbles by water, Pebbles on felt, Red switches, Blue switches, Capacitive domes) has its own steps, written `[primitive, scale, start]` in `KeyFeel.zig`'s `specs`, so that touch and sound are one key's. Fallback constants carry no strength and no character, so a device with no primitives feels the same on every preset.
- A step's start is ms after the moment, on the sound's own clock; a null start follows the step before it. Android's composition delay is a pause after the step before, so the core pauses for the start minus what the device says its previous primitive lasts (`getPrimitiveDurations`), at least nothing, and the whole start when it does not say. The catch's second beat therefore lands 35 ms after its click's start when the device can time it. Android 16's delay from the start of the step before is not used: it drops a step that would start before the one before it ends (measured on the emulator, API 37, every primitive 100 ms). On a device whose click outlasts 35 ms the second beat follows right behind.
- The editor adds Lift (`PRIMITIVE_THUD` 0.6, or `LONG_PRESS`) and Remove (`REJECT`, or `LONG_PRESS`); the one-key rule gives a refused remove the Remove feel too.
- A repeating key feels on the same 60 ms beat as the key repeats (the app's `KeyRepeatIntervalMillis`; this document's earlier 55 ms is 60).
- A device may play none of the primitives: the Velvet's vibrator reports an empty `supportedPrimitives` (API 36), so it always plays the constants; the strengths can only be felt on a device that composes (the Fold 8).
- Strengths are tried by name in a debug build (`KeyBarPreviewActivity -e feel press=0.8,latch_delay=40`) and fixed in `specs`; the values here are the ones in `KeyFeel.zig`, and the sheet in the file is the one place to read them.

## Key sounds

A short synthesized sound per press, built at run time by modal synthesis (no recordings). The
`Sound` board plays the same recipes in the browser, and its code (`presets.js`, and `pebble.js`
for the pebbles) is the reference the core's tests compare every number with. The first design
was a bright plate-like "tok"; the owner found it too frivolous ("a pebble, not a plastic click"), so
every sound is now a struck thing, and the choice is one of six presets that set sound and touch
together. `native/src/audio/KeySynth.zig` is the record of the recipes; this section keeps the
numbers that were decided.

- **Presets.** Six, the values of the `keySound` setting: `hand` Pebbles in hand (default), `water`
  Pebbles by water, `felt` Pebbles on felt, `red` Red switches, `blue` Blue switches, `domes`
  Capacitive domes. A preset sets the sound and the haptic profile (`KeyFeel.Preset`, same ids).
- **A voice.** A struck thing is two layers: a short burst of band-limited noise (the surfaces
  meeting) and a few damped sine modes (the thing ringing), both swelling from nothing
  (`rise_ms`) so that nothing clicks except a switch's click. Then tanh saturation, a **300 Hz**
  second-order high-pass (a phone's speaker plays nothing below it and the energy there only
  makes it rattle; under 1% of a voice's energy may sit below it), the family's low-pass, a 10 ms
  squared fade, and normalisation to −3 dBFS. No reverb.
- **Size.** A key's stone is the base stone scaled by a size: frequencies and noise bands divide
  by it, decays and rises multiply by it. Bigger keys are lower and rounder.
- **Natural, not a speaker.** Every press varies pitch ±1.5% and level ±1.5 dB, and alternates
  between two renderings. This is always on and is not a setting. On stereo devices the sound pans
  up to ±20% by the key's place across the bar.
- **Decay scales.** The first design's decay scales (×0.8, ×1.2, ×1.3, ×1.35, which the reference of the time, `canvas/synth.py`, read as scaling the first decay only, and a navigation key's contact band ×1.2) went with it. The pebble and switch recipes have none; the core follows `presets.js` value for value.

| Family | Name | Base f0 | Output low-pass | `trim_db` | Character |
|---|---|---|---|---|---|
| `hand` | Pebbles in hand (default) | 660 Hz | 4.5 kHz | 5.2 | dry, round "tok" |
| `water` | Pebbles by water | 610 Hz | 3.2 kHz | 3.6 | clear note whose pitch eases down |
| `felt` | Pebbles on felt | 560 Hz | 2 kHz | 6.5 | muffled, low "tuk" |
| `red` | Red switches | 1150 Hz | 6 kHz | 7.6 | linear: one hard, clean landing |
| `blue` | Blue switches | 1300 Hz | 7 kHz | 7.9 | clicky: the click at 0 ms, the landing at 6 ms |
| `domes` | Capacitive domes | 520 Hz | 3.8 kHz | 8.2 | one deep, rounded knock; the slider's plastic beside it |

The switches are built from a recording-based survey (`reports/feel-presets-research.md` in the
status folder): the red's body at 1150 Hz (peaks 1.1 to 1.25 kHz and 2 to 3.3 kHz, decay 2 to 6 ms),
the blue's click first (its landing 6 ms later, between the 4.5 and 7 ms the survey measured) and
the click's peak 12 dB under the landing's (the survey's design; the recordings showed 16 to 20), the dome's 520, 832 and 1274 Hz knock with its pitch easing
down 8% over 9 ms. All three keep most of their energy below 2 kHz (15 to 25% above it, where a
real switch has 30 to 55%), because a phone speaker stresses that band and the owner asked for
sounds that are not frivolous.

- **Trim.** `trim_db` makes the six as loud as each other at one volume (the A-weighted energy of
  the base key, equal to within the 0.1 dB the trims are given in).
- **Volume.** Soft, Medium (default) or Loud, in **−18, −12 and −6 dB** from the reference
  board's gain of **0.48** (its 0 dB), applied after each family's trim: gain = 0.48 × 10^((level
  + trim)/20). The owner found the three by ear: the old board's "quiet", −6 dB, was loud to them.
  Not a slider.

| Voice | Length | Level | Key |
|---|---|---|---|
| base | 70 ms | 0 dB | every other key |
| nav | 55 ms | 0 dB | arrows, Home, End, PgUp, PgDn |
| esc | 85 ms | +1 dB | Esc |
| mod_down | 70 ms | 0 dB | Ctrl, Alt, Shift going down |
| mod_latch | 55 ms | −12 dB | a modifier latching as the finger lifts: two small sounds, the second **35 ms** after the first |
| mod_unlatch | 40 ms | −10 dB | a latched modifier letting go |
| space | 90 ms | 0 dB | Space, with a second stone or the stabiliser's wire after it |
| enter | 90 ms | +1 dB | Enter |
| release | 40 ms | −10 dB | any other key's finger up |
| repeat tick A / B | 18 ms | −16 dB, easing to −24 dB over 600 ms | a held key's repeat; B is A's pitch 6% lower; one every 60 ms |

- **Switches.** Blue's click comes first, at 0 ms, the same on every key, because every key has the
  same switch under it; the landing follows at 6 ms and its size follows the key. The click is
  weaker on a repeat tick (0.45×). A wide key's stabiliser wire ticks 7 ms (domes: 8 ms) after
  the landing. No other family has a click.
- **Latch.** The catch's second sound is at 35 ms, the same as the haptic catch's second beat
  (`KeyFeel.latch_delay_ms`), so that the two senses keep one rhythm.
- **Fades and takeovers.** A voice taken over by a new one, or by a change of family, fades out
  in **2.5 ms** instead of cutting, and the stream does not stop when the family changes.
- **Preview.** Trying a sound in Settings plays a base key's press and, **110 ms** later
  (`KeyStroke.tap_ms`, a brisk tap on glass), its lift; the press and the lift are queued together
  so that nothing can stretch the tap.
- **When.** Only with **Key sounds** on, the app in front, the ringer in normal mode (never in
  silent or vibrate, nor before the mode is known), and a key bar on screen or a sound being tried.
  Played as `USAGE_ASSISTANCE_SONIFICATION`, so it follows the system's sonification volume, not
  the media volume.
- **Latency.** A low-latency native output stream (AAudio) is kept open while a key bar is shown
  (or for 2 s after a sound was tried) and closed when not. Sounds are rendered ahead into memory
  when a stream comes up or the family changes.
- **Slow outputs.** A new stream is asked for its output delay (up to five times, 300 ms apart).
  Above **50 ms** (Bluetooth, an output with no fast path) the stream stays open and plays
  nothing, and Settings › Keyboard says so (a note under Key sounds, and the line under the Try it bar) until another output replaces it.

## One event: sight, touch, sound

- All three start from the same touch-down event, aligned to the first frame that shows the
  pressed key (≤ 8.3 ms at 120 Hz). Onset spread target ≤ 5 ms, pass ≤ 10 ms.
- Sound never starts before the visual. Per-device latency offsets (measured on the Fold 8 and
  the Velvet) delay the faster outputs to meet the slowest.
- Weight matches across senses: dark, heavy keys sound lower and click harder; light keys sound
  higher and click softer (table on `Unity`).
- With one sense off, the other two keep the same timing. Repeats keep visual, haptic and sound
  on the same 60 ms beat.
- Verified on the device: 240 fps video, audio recording and accelerometer on one timeline.

## Native first

- Pure Zig under `native/src/input/` with `zig build test`: the layout model (one-row list,
  two-row grid with empties), parsing and writing the saved strings, deriving the grid, every
  edit operation (insert, move, swap, place from the list, remove, tap-add, trim empty
  columns, the TalkBack moves), which layout a window uses, the drop target from a point and
  the cell geometry, each key's group, what happened to each key (`KeyStroke`), which armed modifiers stay armed (`keepArmed`), when a held key may scroll (`Reorder.scrollArmed`), and which feel and sound each event gets.
- Pure Zig under `native/src/audio/`: the synthesizer, the voice mixer and the AAudio stream.
- Kotlin keeps SharedPreferences, Compose drawing and gestures, `Vibrator` calls, `AudioManager`
  ringer state, lifecycle, and JNI wrappers. Robolectric tests use fake rules, as
  `FakeRailRules` does.

## Tests and acceptance

- Zig: every operation and rule above, including grid trim, derive, and serialization round
  trips; the synthesizer's lengths, peak, and absence of energy below 300 Hz.
- Compose/Robolectric: layout selection per window shape; settings gestures; TalkBack actions
  and announcements; no legend wider than its face on the narrowest cap.
- A design-fidelity review against the canvas after each UI PR (separate reviewer).
- On device: the onset measurement; the owner listens to and approves the sounds on the Fold 8.
  The Fold 8 is the owner's daily phone: ask before using it. The Velvet is the test phone.

## Decided after the builder review

| Question | Decision | Why |
|---|---|---|
| A touch on a bar that scrolls | The press answers at touch down on every bar. If the finger moves past the touch slop (a scroll) or the touch is cancelled, the face rises with no release feel or sound and no key is sent. The press is drawn from the cap's own pointer input, not `clickable`'s delayed press state inside a scroll container. | "One event at touch down" comes first; an overflowing bar is the rare case. |
| When a modifier latches | Touch down gives a modifier's plain press; the catch (haptic double and the two small sounds, or the switch's click) plays at finger up, when the latch really happens; unlatch plays at finger up too. | No sound without the state change it stands for. |
| Slow audio outputs | The core estimates output latency at run time from AAudio timestamps. Above 50 ms (Bluetooth, outputs without a low-latency path) key sounds pause; a note under Key sounds says "Paused: this audio output is too slow." and the line under Try it says no sound is heard. They resume on a fast output. | A late click is the mismatch the anti-goals forbid. |
| Devices never measured | Audio latency from the run-time estimate, display latency one frame, haptic latency a default; measured values for the Fold 8 and the Velvet override them. | The app is public; only two phones can be measured. |
| Font scale | Legends follow Android's font scale as today, caps widen to fit them, and the one-row fit is measured with that width in Kotlin. The legend-inside-the-face test runs at font scales 1.0 and 1.3. | Large-text users keep what they have. |
| How the onset is measured | A debug-only measuring mode logs the touch time, the frame's present time, AAudio's output timestamp and the vibration's start in the phone's own accelerometer, and writes the spread per press. Run over adb on the Velvet; on the Fold 8 with the owner's permission. Filming is not required. The owner's final check is by hand. | Repeatable remotely; no owner time beyond the last check. |

## Left to the builder

- Exact easing curves within the limits above; AAudio buffer and sharing settings; the grain
  texture's generation; the Home/End drawables (paths given); how the drag is wired in Compose.
- Fine-tuning of the haptic and sound numbers on the devices, with the owner's sign-off on the
  sounds.

# Measuring Velo on a device

`tools/perf` records Perfetto traces of Velo on an Android device in a few fixed scenes and
summarises them. The core's own sections (`Renderer.*`, `Core.*`, from `native/src/term/Trace.zig`)
show up next to the system's: the scheduler, CPU clocks, Compose and the frame timeline. Use it
to compare two builds under the same conditions.

## Setting up

You need a device on adb with Perfetto (Android 11 or later), a release build of the app,
`rex` on this machine with its server running, and `uv` for the analysis scripts.

1. Build a release APK and sign it with the debug key, so that it replaces a debug install
   without losing its data:

   ```sh
   ANDROID_HOME=$HOME/Android/Sdk gradle :app:assembleRelease
   $ANDROID_HOME/build-tools/36.0.0/apksigner sign --ks ~/.android/debug.keystore \
     --ks-pass pass:android --ks-key-alias androiddebugkey --out velo.apk \
     app/build/outputs/apk/release/app-release-unsigned.apk
   ```

   A release build records the core's sections on a userdebug device. Whether a user build
   records them is not known yet.
2. Point the scripts at the device: `export ADB_SERIAL=<serial or host:port>`. The other
   settings are in `tools/perf/perf.env`.
3. Run `tools/perf/setup.sh`. It makes the session `velo-perf` with five tabs of bash.
4. Open that session once in Velo on the device. Velo opens the session it showed last, so
   it is there after every cold start. Use this session only: the device takes the size of
   the terminals it shows.

## Recording

```sh
tools/perf/scenes.sh base                 # every scene, traces named base-<scene>
tools/perf/scenes.sh new title ascii      # some of them
tools/perf/lowend.sh on                   # big cores off, GPU capped (root); `off` undoes it
```

Each scene starts from a cold start of the app, so the glyph atlases start empty.

| Scene | What runs | What it shows |
|---|---|---|
| `ko2350` | 8 s of random common Hangul, 30 lines a second | glyph atlas misses |
| `prose` | 8 s of Korean text, 30 lines a second | misses as a document has them |
| `ascii` | 8 s of random ASCII, 30 lines a second | the steady state |
| `ansi` | 4 s of words in colors of their own, 30 lines a second, then 4 s of every row but the last painted again, 10 times a second | output full of escape sequences |
| `textsize` | Text Size Larger, then Reset | every glyph drawn again |
| `title` | 30 title changes a second for 8 s | state delivery and Compose |
| `overview` | the tab overview, four swipes each way | the overview's frames |
| `overview-out` | the overview open while every tab prints | one atlas per preview |
| `tabs` | every tab holds its own Korean text; tabs 2, 3, 4, 5 and 1 shown in turn | the atlas a window starts with |

`prose` prints `load.py prose` (words of 380 syllables, the common ones often) unless
`VELO_PERF_TEXT` names a text file. In `title`, the first tab's label (`t1`) names it, so the
new titles are drawn nowhere. To measure a tab named by its title, as an agent's tab is, clear
the label first: `rex window rename -s velo-perf 1 ""`. The taps are for the LG Velvet in landscape
(2460 x 1080 px, 95 columns); `scenes.sh` lists the `PERF_*` variables for another screen.

## Reading

```sh
uv run --with perfetto python tools/perf/analyze.py build/perf/traces/new-title.pftrace
```

| Script | Answers |
|---|---|
| `analyze.py` | sections, misses per frame, swaps, state deliveries, UI frames, CPU per thread |
| `buckets.py` | the render threads' work per 500 ms |
| `top.py TRACE THREAD` | where one thread's time went |
| `contention.py` | the render threads' `Renderer.buildFrame` slices over 10 ms |
| `cpuplace.py` | the cost of one glyph by core kind and clock |
| `compare.py TRACE...` | one line per trace for an A/B table: swaps, CPU per thread, recomposition, missed frames, SurfaceFlinger's GPU compositions, gaps between the window's frames on the screen |
| `composables.py TRACE` | which composables a composition-traced run composed, how often and for how long |
| `firstframe.py TRACE...` | each atlas fill (`Renderer.drawMissing`): how long, glyphs drawn, glyphs from the shared cache |

## Pitfalls

- Compare builds of the same commit, apart from the change. Two builds a few UI commits
  apart differ in Compose time by more than most changes do.
- `adb install -r` refuses a lower version code (`INSTALL_FAILED_VERSION_DOWNGRADE`). Check
  that each install says `Success` before you record.
- Run each build at least twice, alternating. The cold start's order varies: other tabs'
  streams can arrive inside a trace.
- The app runs with JIT after a sideloaded install, until Android compiles it in
  the background with its profiles. `adb shell cmd package compile -m speed-profile -f
  io.github.yhzion.velo` does that at once, and `-m speed` compiles all of it. `--reset`
  undoes either, and deletes the profile the app wrote at its first start: the app writes it
  again only after it is installed again. To measure with the profiles, install, start the
  app, wait 15 s, then compile with `speed-profile`. `dumpsys package dexopt` shows the state
  (`status=`) and where the compiled code is (`location is`).
- The scripts take the app's processes by its package name, or that name and `:` (its own
  processes). Another package whose name only starts the same, such as a test app, is not
  the app.
- The scenes' taps and swipes are for landscape. In portrait the swipes start off the screen
  and the scenes record something else without an error, so `scenes.sh` stops when the app is
  not in landscape. `cmd window user-rotation lock 1` holds landscape. `monkey` unlocks the
  rotation as it ends, so the scripts start the app with `am start`.
- Traces and APKs fill `/tmp` quickly. When the user's quota is full, a signed APK is cut short
  without an error from the signer, and `adb install` fails with `INSTALL_PARSE_FAILED_NOT_APK`.
  Check it with `apksigner verify`.
- A change that removes work from one thread can make others slower: the cores of a cluster
  share one clock, which drops with the cluster's load. Compare CPU cycles, not only time.
- In `overview` and `overview-out`, the overview's cards draw no glyphs (each card shows its
  cursor only) for a minute or two after a cold start: their streams wait for the server to
  let go of the killed process's connections (REJECT `0x02`, `docs/native-core.md`). So these
  scenes do not show what a card's atlas costs.
- A tab next to the one shown has a window of its own already: in `tabs`, the windows that
  start inside the trace depend on when the cold start's tabs got theirs. Compare a scene's
  fills one by one, and its totals only between runs with the same fills.
- `missed` counts the frames the frame timeline blames on the app. A frame that SurfaceFlinger
  makes late is not one of them, though it is as late on the screen: in `overview` it
  composed most frames on the GPU (`gpu`), and the app's frames queued behind them as
  `Buffer Stuffing`. Read `gaps` for what the screen showed: the gaps of more than 25 ms
  between two frames of the window while it moves.

## Results

### 2026-11-27: before any change (Velo 2.12.2, LG Velvet)

The render thread rasterizes a missing glyph through `Canvas.drawText` while it holds the
pane lock.

| Scene | Default | Low-end |
|---|---|---|
| `ko2350`: misses, rasterize total | 2228, 1780 ms | 2261, 1938 ms |
| `ko2350`: builds over 16.7 ms | 35 of 231 | 42 of 243 |
| `textsize`: the longest frame | 44 ms | 86 ms |
| `title`: Compose recomposition | 1381 ms | 2289 ms |
| `title`: app frames that missed their deadline | 75 of 81 | 81 of 84 |
| `overview-out`: first frame of a preview | 65 to 99 ms | about 100 ms |

- One glyph takes 0.2 ms on a big core at 2.1 GHz and about 2 ms on a little core at 600 MHz.
  Compiling the app ahead of time does not change it.
- In `title`, the server sends a title event every 100 ms; each one costs about 17 ms of
  Compose on the main thread. The terminal surface was swapped about 30 times a second,
  although its content did not change.

### 2026-11-27: a frame that draws the same is not swapped

The render thread compares each frame with the one the window shows and skips the swap when
they are the same (`Renderer.drawsShown`). `title`, same commit with and without the change,
three runs each by default and two low-end, mean values:

| | Default before | Default after | Low-end before | Low-end after |
|---|---|---|---|---|
| Terminal surface swaps | 258 | 3 | 242 | 3 |
| Render thread CPU | 643 ms | 162 ms | 796 ms | 116 ms |
| SurfaceFlinger CPU | 2918 ms | 1299 ms | 1975 ms | 862 ms |
| Main thread CPU | 2139 ms | 2355 ms | 3105 ms | 3380 ms |
| App frames that missed their deadline | 77 of 81 | 78 of 81 | 82 of 82 | 81 of 82 |

The four threads use 30 % (default) and 23 % (low-end) less CPU. The main thread does the same
work but takes longer: low-end, it needs the same cycles at a 11 % lower clock; by default, it
runs more often on a little core. The missed frames do not change: they come from Compose
recomposing on every state delivery.

### 2026-11-27: the workspace is composed without the titles

The workspace read the whole state of the connection, so every state delivery composed the
whole screen again: the panes, the rail, the caption. A new title is such a delivery, several
times a second from an agent. The workspace now reads the state without the titles
(`HostConnection.steady`), and what draws a title reads it where it draws it: the caption, the
rail's wheel, the overview's cards while they show, the minimized panes, the pane picker, the
palette and the dialogs. `title`, same commit with and without the change, means of six and two
runs (first tab named by its label) and of four runs each (first tab named by its title):

| | Label before | Label after | Title before | Title after |
|---|---|---|---|---|
| Main thread CPU | 2447 ms | 1801 ms | 2568 ms | 1868 ms |
| Compose recomposition | 1617 ms | 668 ms | 1586 ms | 832 ms |
| Main-thread frames over 16.7 ms | 75 | 4 | 79 | 35 |
| App frames drawn | 84 | 3 | 82 | 82 |
| App frames that missed their deadline | 78 | 3 | 79 | 78 |
| Compose's RenderThread CPU | 546 ms | 34 ms | 518 ms | 584 ms |
| SurfaceFlinger CPU | 1303 ms | 550 ms | 1291 ms | 1178 ms |

- With the label, a title changes nothing on the screen, and the screen draws nothing.
- With the title, the caption and the rail's wheel are composed again for each title, and only
  they (`composables.py`). The frames still miss their deadline: each needs about 10 ms of the
  main thread and 7 ms of RenderThread on the Velvet's little cores at a low clock.

### 2026-11-27: missing glyphs are drawn without the pane lock

A frame that met a glyph missing from the atlas drew it through `Canvas.drawText` while
building the frame, with the pane lock held. The data thread could not write the next output
then, nor the main thread reach the pane. The build now notes the missing glyphs, once each,
and lets the rows that need them wait. `present` draws them without the lock
(`Renderer.drawMissing`), then builds those rows again with it (`Renderer.completeFrame`).
Same commit with and without the change, two runs each (`prose`: one):

| Scene | Lock held, longest | Data thread waited, longest | Render frame, longest |
|---|---|---|---|
| `ko2350` | 47 and 38 → 5.3 and 5.6 ms | 46 and 5.0 → 0.8 and 1.4 ms | 48 and 42 → 38 and 32 ms |
| `prose` | 14 → 3.2 ms | 11 → 5.3 ms | 21 → 57 ms |
| `textsize` | 49 and 45 → 0.5 and 1.2 ms | 4.7 and 1.9 → 0.7 and 1.1 ms | 51 and 47 → 51 and 57 ms |
| `overview-out` | 95 and 32 → 0.7 and 1.6 ms | 57 and 27 → 0.6 and 0.3 ms | 96 and 34 → 37 and 64 ms |

- In `ko2350`, no build holds the lock over 16.7 ms any more (42 and 38 before).
- The render thread's own frames take as long as before: the glyphs are still drawn before
  the frame is shown, so that no cell shows empty.
- The main thread waits less for the panes: frames over 16.7 ms in `overview-out` 9 and 6 → 4
  and 3, the longest main-thread frame in `textsize` 98 → 84 to 86 ms.

### 2026-11-27: the panes share the glyphs drawn

A render thread starts with an empty atlas whenever its pane gets a window: a tab shown, the
tab next to it, an overview card, the app back on the screen. It asked the app's rasterizer
again for every glyph it showed, though another pane had it drawn a moment before. The
rasterizer's bitmaps are now kept for the process (`GlyphCache`, 8 MiB at most), under the
atlas key and the size they were drawn at; a render thread copies what it finds into its own
atlas and asks the rasterizer only for the rest. Another font empties the cache.

`tabs`, same commit with and without the change, two runs each. A fill is one window's atlas
being filled (`firstframe.py`).

| | Default | Big cores off |
|---|---|---|
| Back to tab 1: each window's fill | 48 to 80 → 1.4 to 4.2 ms | 90 to 114 → 2.4 to 5.7 ms |
| Back to tab 1: glyphs drawn again | 177 and 194 → 0 | 177 and 194 → 0 |
| A switch that fills four windows at once: each fill | 120 to 152 → 7 to 66 ms | 166 to 330 → 28 to 110 ms |
| The scene's glyphs drawn | 1158 → 134 and 184 | 1158 → 180 and 181 |

- Windows that fill at the same moment still draw some glyphs twice: each misses what the
  others have not kept yet. The fills of the first run at default clocks came apart, the
  second run's did not (7 to 14 ms against 48 to 66 ms).
- `ko2350` shows one window, which shares nothing: its misses, builds and frames are as before.

### 2026-11-27: Velo's own code is compiled with its profile

The APK carries the libraries' Baseline Profiles, and `profileinstaller` applies them to a
sideloaded install. They cover the libraries; Velo's own composables, connection state and
terminal views were left to the JIT. `app/src/main/baseline-prof.txt` now adds all of Velo's
classes (`io/github/yhzion/velo/**`); the build rewrites the rule through R8's renaming.

Same commit with and without the rule, compiled with `speed-profile` after the app wrote its
profile; `speed` (all of the app compiled) for the ceiling. Two batches of two runs each,
alternating the three states. Main thread CPU and recomposition, in ms:

| Scene | Libraries' profiles | With Velo's rule | All compiled |
|---|---|---|---|
| `title`, first batch: main thread | 1209, 1158 | 1087, 978 | 894, 911 |
| `title`, first batch: recomposition | 386, 360 | 294, 261 | 262, 263 |
| `title`, second batch: main thread | 1138, 1173 | 1092, 1092 | 921, 886 |
| `title`, second batch: recomposition | 363, 379 | 312, 326 | 293, 263 |
| `overview`, second batch: main thread | 2223, 2149 | 2182, 2043 | 1891, 1882 |
| `overview`, second batch: recomposition | 101, 76 | 102, 82 | 67, 61 |
| Compiled code | 5.5 MB | 9.3 MB | 17.0 MB |

- With the rule, `title` takes 5 to 13 % less of the main thread and 14 to 26 % less
  recomposition; `overview` 3 % less of the main thread. All of the app compiled takes 14 to
  22 % less, for 7.7 MB more of compiled code than the rule.
- The rule leaves out the library code that each frame calls a few times. The JIT compiled
  only seven methods in a run of `title`, so that code runs in the interpreter.
- The first batch ran with the Velvet in portrait: another session's test had turned it. The
  `overview` swipes, which have landscape coordinates, then hardly moved the cards, and that
  batch's `overview` (not shown) measured the overview opened and closed.
- Android compiles a sideloaded app with its profiles when the phone is idle, usually
  overnight while charging. Until then, and again after every update, the app runs with the
  JIT, as `verify` does: in that state `title` took 1463 and 1421 ms of the main thread.
- In the first batch, a test app of another session ran beside the runs, with a microphone
  service using about 4 % of one core, in every state alike.

### 2026-11-27: the overview's cards move as stills

In `overview`, in landscape, SurfaceFlinger used about 6 s of CPU in 16 s, more than the app's
main thread and RenderThread together. Each card's pane is a layer of its own, and every
layer that moves is placed again on each frame. With three or four cards' layers on the
screen it composed about 300 of the 500 frames on the GPU (RenderEngine drew the window, the
screen corners and each card's layer); in the workspace and with fewer layers it composed
none there.

Same commit, `NEIGHBOURS` (the tabs on each side that keep surfaces) changed, two runs each:

| `NEIGHBOURS` | SurfaceFlinger | GPU compositions | Main thread | Main-thread frames over 16.7 ms |
|---|---|---|---|---|
| 2 (main) | 6109, 5994 | 303, 296 | 2066, 2054 | 161, 143 |
| 1 | 5829, 5779 | 291, 280 | 2036, 1997 | 131, 146 |
| 0 | 4636, 4524 | 0, 0 | 2372, 2275 | 5, 5 |

The layers out of the screen cost little (1 against 2). The layers moving on the screen cost
the GPU compositions. With 0 every card next to the centred one is a plain card, and the
surfaces come and go as the cards pass the centre: more recomposition and main thread.

So while the row moves, each preview pane is a still (`ui/PaneStill.kt`): a `PixelCopy` of
its surface drawn by the window, and the layer hidden with the surface kept (API 34). Main
against the stills, two runs each, in ms:

| | Main | Stills |
|---|---|---|
| SurfaceFlinger | 6024, 6197 | 4833, 4884 |
| GPU compositions | 293, 313 | 39, 39 |
| Gaps over 25 ms between the window's frames, of the frames while moving | 82 of 481, 66 of 500 | 28 of 580, 36 of 582 |
| Main-thread frames over 16.7 ms | 152, 129 | 11, 17 |
| App frames that missed their deadline (`missed`) | 17, 16 | 35, 35 |
| Main thread | 2014, 2019 | 2580, 2523 |
| RenderThread | 2737, 2909 | 3671, 3556 |
| Recomposition | 86, 63 | 99, 85 |

- SurfaceFlinger takes a fifth less, and the screen skips a vsync about half as often while
  it shows a sixth more frames. On main, RenderThread waited 5.2 and 5.4 s for buffers
  SurfaceFlinger had not released (`dequeueBuffer`); with the stills 2.9 s.
- The app's threads do a quarter more: they draw more frames, copy each pane once a swipe
  (35 copies a run, 5 to 15 ms of RenderThread each, `copySurfaceInto`) and upload the copy. The frames that
  hold a copy or show a layer again are the app's missed frames.
- The panes take turns, one copy and one layer shown again in each frame, those on the screen
  first. All at once (the first version) missed 72 and 62 frames; only the cards on the
  screen, with those out of it live, saved half as much SurfaceFlinger time.
- The surfaces stay: each render thread starts and ends as on main. A pane whose stream came
  late after the cold start drew its first frame within one of the runs.

A pane that has drawn nothing new since its last still needs no copy: the core counts the frames
each pane's surfaces take (`paneSwaps`), and a pane keeps its last still with that count while it
is a preview. Same device, three runs of main and of a copy each swipe, four of a copy only
after a change (the second batch of main and of a copy each swipe could not be installed over
the newer build's version code, and ran it):

| | Main | A copy each swipe | A copy after a change |
|---|---|---|---|
| Copies | 0 | 35, 35, 36 | 6, 6, 6, 6 |
| SurfaceFlinger | 6024, 6197, 6132 | 4833, 4884, 4803 | 4805, 5004, 4852, 4728 |
| GPU compositions | 293, 313, 295 | 39, 39, 39 | 27, 28, 27, 27 |
| Gaps over 25 ms, of the frames while moving | 82/481, 66/500, 77/482 | 28/580, 36/582, 34/583 | 26/584, 25/590, 24/585, 27/582 |
| Main-thread frames over 16.7 ms | 152, 129, 140 | 11, 17, 26 | 2, 1, 4, 6 |
| Main thread | 2014, 2019, 2010 | 2580, 2523, 2503 | 2373, 2309, 2557, 2637 |
| RenderThread | 2737, 2909, 2788 | 3671, 3556, 3506 | 3505, 3496, 3516, 3547 |

- Each pane is copied at the first swipe, and drawn from that still at the next seven. The
  scene's terminals print nothing meanwhile; a pane that does is copied again.
- The copies took 250 ms of RenderThread less as wall time; its CPU did not change much: most
  of a copy is a wait for the GPU.


### 2026-12-01: the working dots are drawn fifteen times a second

While the shown tab's program works, the three dots at the end of its caption (`ui/TabMarks.kt`,
`WorkingDots`) are the only thing that changes on the screen, and they were drawn at the display's
rate: the renderer draws the whole window again for each frame, whatever changed. The phase is now
read from a timer 66 ms apart.

The scene: the shown tab of a session whose program reports `working` (OSC 7501) and prints
nothing, the key bar shown, the sidebar closed, on the LG Velvet (LineageOS, Android 16, 60 Hz) on
AC. The builds were release builds signed with the debug key and installed beside Velo under
another application id, each of the same source with only the phase changed. Each number is one
20 s window: `dumpsys gfxinfo` for the frames, and the CPU ticks of the process's threads for the
CPU.

| Phase read every | Frames | CPU of one core | RenderThread | Main thread |
|---|---:|---:|---:|---:|
| frame (before) | 1336 to 1371 | 93 to 95 % | 13.3 to 14.1 s | 4.4 to 4.7 s |
| 30 ms, frame clock | 672 | 75 % | 10.4 s | 4.1 s |
| 30 ms, timer | 706 | 72 % | 10.5 s | 3.0 s |
| 66 ms, frame clock | 326 | 53 % | 6.7 s | 3.6 s |
| 66 ms, timer | 327 | 46 % | 6.7 s | 2.1 s |
| 125 ms, timer | 175 | 28 % | 3.8 s | 1.4 s |
| 220 ms, timer | 100 | 18 % | 2.0 s | 1.5 s |
| no dots (the program idle) | 1 | 0.1 % | 0.01 s | 0.02 s |

- Three moving dots kept a core busy; with none the process is idle. The CPU time falls less than
  the frames do: under the lighter load the cores run at a lower clock, so a frame takes more CPU
  time (10 ms of the RenderThread at 60 frames a second, 20 at 15). The work follows the frames.
  `simpleperf` could not count cycles on this build of the phone.
- A timer is better than the frame clock (`withFrameNanos`): the frame clock wakes the main thread
  on every vsync, for a frame it then does not draw (main thread 4.1 s against 3.0 s at 30 ms).
- What a frame costs. A trace of 8 s of the unchanged build: 475 frames, `Drawing` 9.8 ms a frame,
  with 110 rectangle fills, 64 rounded rectangles and 12 circles run by the GPU in each, and
  2.8 ms waiting for a buffer. The key bar is most of it: built with an empty key bar, a frame runs
  24 fills and 10 rounded rectangles and takes 7.1 ms on the RenderThread. Drawing each key cap
  once, into a bitmap, would make every frame cheaper, the key lifts of #419 too.

### 2026-12-02: a key cap at rest is drawn from an image made once

Each cap of the key bar was drawn from its primitives in every frame: a blurred shadow, a dark ring,
the skirt's gradient, the face's gradient, two clipped edges, an inset shadow and the grain tile in
the overlay blend. The renderer draws the whole window again for each frame, so the working dots, a
key press, a title that changes and a scroll all paid for nine caps, each time. A cap at rest, or
latched down, is now drawn once into an image when its size is known, and a frame draws that image, a
pixel for a pixel; the primitives are drawn in the frames in which the face moves and while a finger
holds the key (`ui/theme/KeyCapDraw.kt`, `keyCapBody`). `KeyCapLookTest` checks that the image and
the primitives are within two of 255 of each other, at rest and latched, the shadow under the skirt
included.

The scene and the phone are those of the section above, the phase read every 66 ms as shipped and
every frame, to show what one frame costs at the display's rate. The builds were main and this
change. Each number is one 20 s window: `dumpsys gfxinfo` for the frames and the CPU ticks of the
process's threads for the CPU; where two windows were taken, the range is given.

| Build | Phase read every | Frames | CPU of one core | RenderThread | Main thread | Frame, median | Late frames |
|---|---|---:|---:|---:|---:|---:|---:|
| main | 66 ms | 327 | 48 to 49 % | 7.05 to 7.10 s | 2.03 s | 34 to 36 ms | 99 % |
| caps from images | 66 ms | 326 to 330 | 38 % | 4.80 to 4.82 s | 2.22 s | 24 to 25 ms | 86 to 87 % |
| main | frame | 1337 to 1345 | 105 to 110 % | 12.30 to 12.32 s | 6.11 s | 19 ms | 0.1 to 0.2 % |
| caps from images | frame | 1333 to 1342 | 95 to 96 % | 10.68 to 10.79 s | 6.10 s | 16 ms | 0.0 % |

- A frame of the RenderThread costs a third less at 15 frames a second (21.7 against 14.7 ms) and
  an eighth less at 60 (9.2 against 8.1 ms). At the lower rate the cores run at a lower clock, so the
  same drawing takes longer and the caps were a larger share of the frame. The main thread is
  unchanged: it composes and records, and does not draw the caps' pixels.
- At 60 frames a second the median frame is under the display's 16.7 ms only with the images, and
  the frame timeline has no frame that missed its deadline. A trace of 8 s has the RenderThread's
  `DrawFrame` at 10.9 ms a frame (median) against 14.4 ms before, under the trace's own overhead.
- The image is drawn unfiltered (`FilterQuality.None`): it is made where it is drawn, a pixel for a
  pixel. Filtering it made no difference to the cost.
- What is left of a frame is the rest of the window: the still pane, the tab's caption and its
  dots, and the strip under the keys.

### 2026-12-02: the working dots update without redrawing the window

The live pane caption draws its dots on a 50 × 11 px surface on the Velvet. List rows and overview
cards still draw into the window. The two builds used the same colour, spacing and 66 ms timer.
On the same phone, the same terminal reported `working` and then printed nothing. Each build was
measured twice for 20 s. CPU is the change in each process's `utime + stime` divided by elapsed
time, as a percentage of one core. It is not a battery or whole-device power measurement.

| Caption rendering | Velo | SurfaceFlinger | Both processes |
|---|---:|---:|---:|
| In the window (`49883eb`) | 35.4–36.0% | 11.5–12.4% | 46.9–48.5% |
| On its own surface, hardware canvas | 12.1–12.7% | 12.8–13.1% | 24.9–25.8% |

SurfaceFlinger's per-layer buffer counters showed the dots updating at about 15 Hz while the
window and terminal buffers did not change. `gfxinfo` also counts the hardware canvas's frames;
its process-wide total alone cannot tell which surface was redrawn. In screenshots the bright dot
moved through all three positions. All five visible layers used `DEVICE` composition. A software
canvas kept the window still too, but the dots layer used `CLIENT` composition on this phone.

### 2026-12-21: the working dots are drawn by the core

The dots had a surface of their own, but each update was still a frame of hwui, recorded on the
main thread and drawn on RenderThread (`Surface.lockHardwareCanvas()`), for a `drawColor` and three
`drawCircle`. The core draws them now (`native/src/sys/Dots.zig`, behind `DotsNative`): a thread of
its own with its own EGL context on the surface Kotlin hands over, a frame every 66 ms. The main
thread and RenderThread are not woken for them.

The scene is that of the two sections above, on the LG Velvet on AC. Three release builds, each
under another application id and signed with the debug key: of main `1b63b27`, of the change, and
of the change with the thread locking the window's buffer instead of drawing. Windows of 20 s were
taken in turn, main and the change, then the third. CPU is the change in each process's
`utime + stime` over the window. `gfxinfo` counts hwui's frames only, so it says nothing of the
change's.

| Build | Windows | Velo | SurfaceFlinger | Both |
|---|---:|---:|---:|---:|
| main `1b63b27` | 6 | 12.4–13.5% | 12.1–13.0% | 24.5–26.5% |
| The core draws the dots | 3 | 6.2–6.3% | 11.0–11.4% | 17.2–17.7% |
| The core writes a buffer it locks, not drawn in the app | 2 | 4.2–4.3% | 19.1–19.5% | 23.3–23.8% |

- Velo uses half of what it did, and the two processes together about a third less.
- What is left is the cost of showing a new buffer 15 times a second, whoever makes it.
  SurfaceFlinger composes the display again for each one, and the buffer queue's transaction costs
  the app a binder thread 1.1 to 1.3 ms an update, both before and after. Of main's update,
  RenderThread had 4.7 to 4.9 ms and the main thread 1.9 to 2.1 ms; of the change's, the
  `velo-dots` thread has 2.9 to 3.0 ms, for three circles: that is EGL's swap on this phone.
- The third row is the same thread locking the window's buffer and writing the pixels itself
  (`ANativeWindow_lock`, as `Surface.lockCanvas` does), which draws in 1.5 ms. It makes
  SurfaceFlinger compose the layer itself (`CLIENT` in its table of layers), as 2026-12-02 found,
  and costs more on the whole. The core's buffers are composed by the hardware (`DEVICE`).
- The dots are the same. In three screenshots of each build, every pixel of the three dots is
  within 1 of 255 of one coverage model in both: circles 11 px high with their centres 19.5 px
  apart, a pixel covered by its distance from the centre, the accent at the alphas of the wave over
  black. A dot at 45% reads (45, 73, 111) both ways.
- `DotsNativeInstrumentation` reads what the core draws on a surface of an `ImageReader` on the
  phone: the backdrop between the dots, each dot lit and at rest over a cycle, the colours changed
  under the drawing, and no frame after `DotsNative.stop`. Put to background and back three
  times, the app had one `velo-dots` thread in front and none behind.

### 2026-12-23: colored output is written in one piece

The stream filter looks for Rex's own messages (`ESC _`). It stopped at every escape sequence and
gave the bytes before it, the `ESC` and the bytes after it to the pane one by one, and each piece
took the pane lock and woke the render thread (#1318). It now stops only where a message may
start. Release builds of `1bb97038` with and without the change, on the LG Velvet on AC, four runs
each in turn, a pane of 95 columns and 14 rows, the server reached over HTTP through
`adb reverse`. Mean values, and the least and the most of the four runs:

| `ansi` | Before | After |
|---|---:|---:|
| Data thread waited for the lock, total | 52.8 ms (47.6–61.8) | 2.3 ms (0.5–6.2) |
| Data thread waited, longest | 2.0 ms (1.4–3.4) | 1.2 ms (0.3–3.3) |
| Lock held by a build, longest | 7.0 ms (4.5–8.7) | 5.9 ms (4.4–8.0) |
| `DataStream.feed`, total | 179 ms (163–197) | 73 ms (48–85) |
| Data thread CPU | 174 ms (168–180) | 132 ms (93–148) |
| Render thread CPU | 1784 ms (1727–1811) | 1272 ms (900–1427) |
| Render frame, longest | 27.0 ms (25.1–29.0) | 22.1 ms (20.4–23.7) |
| Main-thread frames over 16.7 ms | 2, 2, 2, 2 | 2, 2, 2, 2 |

- `ascii`, which has no escape sequences, is the control: data thread CPU 106 and 106 ms, render
  thread CPU 1838 and 1800 ms.
- The saving is processor time. The main thread's frames did not change, and the longest waits and
  locks of the two builds overlap from run to run.
- A TLS connection was not measured.


## Key press feel

A key press is seen, felt and heard (#386, board Unity). The three are meant to start together, at
the moment the display shows the first frame with the key's face moved: a spread of 10 ms or less
(p90) for a press and for a lift, and no sound before the face. `tools/perf/key-onsets.sh` measures
them on a device, with no sound.

### What is measured

The debug build's key bar preview measures each press (`-e measure on`,
`app/src/debug/.../KeyOnsetMeasure.kt`). Every time is on one clock (CLOCK_MONOTONIC, the one
`System.nanoTime`, Choreographer and AAudio share):

| Time | Where it comes from |
|---|---|
| The touch | the `MotionEvent`'s own time |
| The frame | Choreographer's time of the frame that draws the moved face |
| Seen | the present fence of a transaction applied with that frame's draw (API 34 and up); see below |
| Felt | the accelerometer at its highest rate: the first sample after the vibration was asked for that is further from rest than the noise before it |
| Heard | where the core placed the sound's first frame, by the audio stream's timestamps (`KeySoundNative.onsets`) |

While it measures, the core writes silence (`KeySoundNative.measure`): every frame of the key
sounds' stream is zero whatever plays, and only then may the stream open on a silent phone. The
silence ends only with the stream that wrote it: a stream open or asked for while measuring writes
nothing else until the core has shut it (`KeyGate.Silence`), however soon measuring ends. A
sound's "heard" is AAudio's own estimate of when its first frame reaches the output, not a
recording.

A sound with no plan (every sound in an `off` run) is asked for by the time it is told, in the
preview only, so that the core keeps where it placed it. Placed that way it starts with the next
stretch the stream writes, as a release build's untimed sound does.

"Seen" is when the display shows the frame the moment was told in. That this frame is the first
with the face moved is not measured here: it is what the key cap's way down and up are written to
do (#413, `KeyCapRiseFrameTest`). A frame trace or a high-speed recording would show it.

Each press goes to logcat (`VeloKeyOnset`) and to `key-onsets.csv` in the app's external files,
with its spread (the latest of seen, felt and heard less the earliest) and whether it was heard
before it was seen. `key-onsets-accel.csv` keeps the accelerometer around each vibration, to check
an onset by eye.

### Running it

1. Build the debug build beside the release one, not debuggable, and compile it: a debuggable
   build composes several times slower, and its first frames miss their deadline where a release
   build's do not.

   ```sh
   cat > /tmp/measure.gradle <<'G'
   allprojects {
       pluginManager.withPlugin('com.android.application') {
           android.buildTypes.debug.applicationIdSuffix = '.dev'
           android.buildTypes.debug.debuggable = false
       }
   }
   G
   ANDROID_HOME=$HOME/Android/Sdk gradle --init-script /tmp/measure.gradle :app:assembleDebug
   tools/perf/adb.sh install -r -d app/build/outputs/apk/debug/app-debug.apk
   tools/perf/adb.sh shell cmd package compile -m speed -f io.github.yhzion.velo.dev
   ```

2. Run it with the phone flat and still, once each way:

   ```sh
   export VELO_PKG=io.github.yhzion.velo.dev
   tools/perf/key-onsets.sh off    # each sense as it is told: what a phone the core does not align does
   tools/perf/key-onsets.sh on     # each sense as the core plans it on this phone
   ```

   It presses Escape, Tab, Control and Up 30 times each (`input swipe` on the spot, held 150 ms)
   and holds Backspace for its repeats, then prints a table by key group and moment
   (`tools/perf/key-onsets.py`): the spread, how many were heard first, and the delays the core's
   table is made of. `VELO_PERF_GUARD` can hold a command that must succeed before each batch of
   input (a device lock).

3. A phone's delays go into `measured` in `native/src/input/KeyOnset.zig`, from an `off` run:
   the display's delay for a press and for a lift (`display` in the table: from the frame's time
   to its being seen), the motor's (`motor`: from asking for a vibration to the phone moving) and
   the audio's (`audio` in an `off` run: from asking for a sound to its first frame). Then run
   `on` to check them.

### Which phones are aligned

Only a phone in `measured` is aligned. Its press and its lift are told in the frame that draws
them; the vibration is asked for the motor's start before the moment the frame is shown, and the
sound is placed to be heard then. A hold's repeats keep one 60 ms beat, their vibration and sound
together.

Every other phone, the Fold 8 among them, plays each sense as soon as it is told, as the key bar
did in 2.18.0-edge.3. The owner pressed the bar on the Fold 8 with that build and felt each press
as one event (2026-12-01). The Fold 8 has no numbers here, and gets no correction: a delay taken
from what a phone only says (its expected presentation, its audio stream's estimate) would hold
every vibration and sound back by a frame or two, and a key that is felt later can feel slow. A
phone is aligned once it is measured as above.

### 2026-12-01: LG Velvet (LineageOS, Android 16, 60 Hz)

The release-like build of `feat/386-one-event`, 121 presses and 121 lifts each way.

| | Off: each sense at once | On: aligned |
|---|---|---|
| Press spread p50 / p90 | 24.9 / 31.3 ms | 3.8 / 9.3 ms |
| Presses heard before seen | 121 of 121 | 2 of 121 |
| Lift spread p50 / p90 | 33.5 / 47.1 ms | 18.8 / 23.9 ms |
| Lifts heard before seen | 121 of 121 | 1 of 121 |
| Seen, felt, heard after a press's touch (p50) | 41.8, 17.7, 18.2 ms | 43.8, 46.2, 46.5 ms |
| A hold's sounds apart | 57.7 to 62.8 ms | 60.0 ms, every one |

The delays measured off, which `KeyOnset.zig` holds for the Velvet:

| Delay | Measured | Taken |
|---|---|---|
| A press's frame to its being seen | 29.3 to 32.6 ms; 1 in 60 a frame later | 33 ms |
| A lift's frame to its being seen | 32 ms in most runs, 49 ms in 17 to 36 % | 51 ms |
| Asking for a vibration to the phone moving | 13.1 to 13.5 ms at p50 (8 to 19 from p10 to p90) | 13 ms |
| Asking for a sound to its first frame | 14.1 ms at p50, 15.0 at p90 | 15 ms |

- A press passes: the frame is shown 30 ms after its time, every time but the rare frame that
  misses its deadline. The spread that is left is the motor's own: it starts 8 to 19 ms after it
  is asked. The two presses heard first are two such frames (shown 46 and 49 ms after).
- A lift does not pass. Its first frame (the face's first step back up) misses its deadline in
  17 to 36 % of the runs and is shown a frame later. The taken delay is the later one, so that no
  sound comes before the face; the lifts shown on time are then felt and heard about 17 ms after
  they are seen. Taking the earlier (33 ms) gives a spread of 6.0 / 17.1 ms (p50 / p90) and about
  four lifts in ten heard 16 ms before they are seen.
- Why a lift's frame is late (a trace of six presses): the press's frame is drawn on a big core,
  with the touch's boost; the lift's starts on a small one (1.36 GHz) with no boost, and the
  RenderThread draws the whole window (1080 × 2460) each frame, 11 to 17 ms there against 6 to 7 ms
  on a big core. A lift's frame on time needs less to draw (only the key's damage) or a boost the
  app asks for (`APerformanceHint_notifyWorkloadIncrease`, API 36): #419. Then the Velvet's lift
  delay can come down to its press's.
- A hold's repeats show nothing (the held face does not move). Their sounds are placed exactly
  60 ms apart; their vibrations are asked for 58.4 to 62.0 ms apart, on the main thread's timer.
  The accelerometer cannot tell one repeat's vibration from the next, so the repeats' table uses
  when each was asked for: 12.5 ms before its sound at p50, the motor's start.

### Pitfalls

- The phone's screen times out in a minute; the preview keeps it on while it measures, and the
  script wakes it first. A press on a dark screen measures nothing.
- `cmd media_session volume --set` does not change the alarm or the call volume on the Velvet
  (their least is 1). The key sounds' stream is the system stream (0 and muted on a silent phone)
  and the core writes silence while measuring; neither matters to it.
- `input swipe` with the same start and end makes a press of the given length with moves between.
  A held key's touch slop is not crossed.
- A run of aligned lifts can show more late frames than a run of plain ones (36 % against 17 % on
  2026-12-01). Compare runs of the same build only, and run each twice.

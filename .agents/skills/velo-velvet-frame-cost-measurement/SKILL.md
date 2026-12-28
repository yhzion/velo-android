---
name: velo-velvet-frame-cost-measurement
description: "Measure where a Velo Android frame's cost goes on the LG Velvet (RenderThread and main-thread CPU per frame, SurfaceFlinger's share, GPU op counts, region ablation builds) with an isolated Rex server and a release build under another application id; not for emulator smoke tests or releases."
x-omp-provenance:
  generator: manage_skill
  created: 2026-12-01T16:10:05.315Z
  updated: 2026-12-01T23:27:17.972Z
  sessions:
    - 01a230e8-a7a9-7697-a1a3-04dfdcc2469e
  projects:
    - ~/yhzion/velo-android
---

# Velo frame cost measurement (LG Velvet)

Measure frame cost on the LG Velvet (LineageOS Android 16, 60 Hz): thread CPU, SurfaceFlinger, GPU operations and region ablations. Session-return tracing uses the same isolated setup; install and pinch checks share only the lock.

## Velvet lock

Before any phone command, choose a unique `LABEL` containing only letters, digits and hyphens. This is a session lease, not the `velvet lock` command that puts the screen to sleep.

1. Run `velo-family device take velvet "$LABEL"` and retain the returned owner and generation privately. Stop on failure. Do not take a second legacy lock or remove someone else's lock.
2. Check `velo-family device mine velvet "$OWNER" "$GENERATION"` before device operations, including cleanup. Follow `velo-family device --help`: guard each action on fresh evidence and record the result. A lease grants no permission to install, replace, clear, uninstall or change settings.
3. On every exit restore only your own authorized changes while still holding the lease. Then `velo-family device release velvet "$OWNER" "$GENERATION"`. Report any state you could not restore. Lease-only callers skip the performance setup.

## Isolated performance setup

Use only for frame cost and session-return tracing. **Before** taking the lock, get explicit approval for the device/user, screen and input, exact measurement ID, installation, any planned replacements, pairing, port mapping, settings changes and later removal/restoration. A measurement request, lock, matching signer or measurement suffix grants none of these. Never modify or replace the production app.

With **Velvet lock** held, export `ADB_SERIAL` with the confirmed Velvet serial and set `ADB=tools/perf/adb.sh` from the checkout root. This wrapper ignores forwarded adb server variables. Verify the nonempty serial, `$ADB shell getprop ro.product.model` and intended Android user. Pin the same target for all scripts. Set `PACKAGE=io.github.yhzion.velo.perf` for this workflow only; do not adopt another measurement workflow's app.

### Baseline before any change

- Keep a private run ledger per serial, user and exact ID. Check installed, disabled and retained packages across users. Record absence or the existing `pm path`, UID/install identity, version, APK SHA-256 and signing certificate SHA-256 (`apksigner verify --print-certs` on the installed APK). Unknown state or signer is not absence: stop. Initially `created_by_run=false`.
- Record `$ADB reverse --list`, rotation mode/value, `accelerometer_rotation`, `user_rotation`, wake/lock state, `stay_on_while_plugged_in` and input method/language. Distinguish an absent setting from a failed read. For each authorized change log the prior and confirmed new value; a snapshot alone is not permission to restore.

### Build and install the measurement app

1. In an isolated worktree at the selected revision, use a temporary Gradle init script to set `applicationIdSuffix = '.perf'` and `versionNameSuffix = '-perf'` on the app's release build type. Add the caller's instrumentation before building. With all four `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD` unset, run `gradle --offline --console=plain -I init.perf.gradle :app:assembleRelease`.
2. Set `BT="${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/36.0.0"`. Sign the unsigned APK locally: `"$BT/apksigner" sign --ks ~/.android/debug.keystore --ks-pass pass:android --ks-key-alias androiddebugkey --out x.apk app/build/outputs/apk/release/app-release-unsigned.apk`. An unsigned APK fails with `INSTALL_PARSE_FAILED_NO_CERTIFICATES`.
3. Require exactly `io.github.yhzion.velo.perf` on the `package:` line of `"$BT/aapt" dump badging x.apk`. Verify the approved signing certificate with `"$BT/apksigner" verify --print-certs x.apk` and record the build hash. If already present, stop unless reuse of that exact installed build is explicitly authorized and the signer and APK hash match. Reuse never confers ownership: skip installation and any data-changing setup, reset, re-pairing, replacement or removal. If the scene requires those operations, stop.
4. For a new copy, recheck absence immediately before a **non-replacing** install scoped to the approved user (`-R --user USER_ID` where supported; omitting `-r` alone is not a guarantee). Stop if unsupported or conflicting. Require `Success`, then compare the installed ID, user set, version, signer and APK hash with the intended target and build. Record its install identity and set `created_by_run=true` only after verification. A failed install can leave the previous app on screen.
5. Before each mutation check live identity against the last verified entry. `$ADB install -r --user USER_ID x.apk` is only for approved subsequent builds on this run's own copy with the same signer; repeat the post-install checks and update the ledger. No `pm clear` without separate explicit data-loss permission and a verified run-created copy. Stop on drift or uncertainty. Launch only the verified measurement copy and verify the foreground app.

### Isolated Rex server

- Reserve a free port on both sides (example: 18080). Use a private HOME and state directory with `rex --autostart=false server run --listen http://127.0.0.1:18080 --allow-anonymous --no-fs --restore=false --state-dir <dir>`. Set `SERVER=http://127.0.0.1:18080` and use `rex -S "$SERVER"` for every fixture command. Keep anonymous access on loopback only.
- Use `$ADB reverse --no-rebind tcp:18080 tcp:18080` and stop on conflict, even with an identical mapping. Record the serial and both endpoints as ours only after success and verifying a new mapping absent at baseline. Pair only a new copy with the full HTTP URL; omitting the scheme causes TLS negotiation and `TlsRecordOverflow`. Return the verified app, server URL and reverse mapping to the caller.

### Device guardrails

- Before every input, require `$ADB shell dumpsys activity activities | grep topResumedActivity` to name exactly `io.github.yhzion.velo.perf`, not the production or `.dev` app. Recheck after every install and app switch. Stop on a mismatch.
- If Gboard is in Korean, `input text` turns Latin into Hangul. If authorized, with the input field open use `$ADB shell input keyevent 204` to switch to English. Confirm the change via the spacebar label; never toggle blindly.
- Coordinate wake and unlock with the user. If authorized to keep the screen awake, record `settings get global stay_on_while_plugged_in` before `$ADB shell svc power stayon true` and verify the resulting value.

### Teardown

On every exit, including failure, while still holding the lock, recheck consent, device/user and ownership before cleanup:

- Restore only the input, rotation, power and screen state this run changed, only if still at the values it wrote. Restore the exact previous modes and values, including the original stay-awake bitmask (delete only if originally absent). No unconditional sleep or key toggles. Verify restoration.
- Stop only your fixture sessions and server. Remove only the mapping this run created if still the same serial and endpoints (e.g. `$ADB reverse --remove tcp:18080`); never remove pre-existing or changed mappings.
- `$ADB uninstall --user USER_ID "$PACKAGE"` requires confirmed absence at baseline, `created_by_run=true`, a live match to the last recorded install identity, user set, signer and APK hash, and explicit removal permission. Preserve all other installations and data. Leave uncertain or externally changed state untouched, report any residual changes and finish **Velvet lock**.

## 1. Scenes

- For a dedicated stress build only, set `DotStepMs` in `ui/TabMarks.kt` to `1` before building to advance dots every frame. Keep this temporary edit out of the control and session-return builds.
- Scene session: `rex -S "$SERVER" new scene --shell=none -- <program>`. The program reports `working` via OSC 7501 and prints nothing (so only the dots move). For an idle scene that stops the dots, append an OSC with `state=idle` in the same file.
- Velo reopens the last shown session, so once a scene is open it appears again after an authorized in-run replacement under the install gate above.

## 2. Frame and CPU measurement

- 20 s window: `$ADB shell dumpsys gfxinfo <pkg> reset` -> sleep -> `$ADB shell dumpsys gfxinfo <pkg>` (frame count, janky frames, median).
- Thread CPU: read `/proc/<pid>/task/*/stat` before and after the window. After stripping the PID and parenthesized `comm`, sum fields 12 and 13 of the remainder (`utime` and `stime`, full fields 14 and 15). Match the same TID; `comm` is truncated to 15 characters, e.g. `hzion.velo.perf`.
- Core share = delta ticks / device ticks per second / elapsed seconds. Verify the tick rate (`getconf CLK_TCK` on the device; historically 100). Multiply by 100 for a percentage.
- SurfaceFlinger's share: find the pid with `$ADB shell pidof surfaceflinger` and use the same method; compare against idle.
- Numbers vary with thermal and clock state between sessions (the same build measured 9.2 and 8.0 ms/frame). Compare within one session and interleave control builds.

## 3. Region ablations

Remove one region at a time and read the difference. Dots drive frames, so a dots ablation must only empty the drawing.

- No key bar: in `Workspace.kt`, set `val keyBarShown = ...` to `false`.
- No dots: `TabMarks.kt` draws through two paths — the `WorkingDots` Canvas loop calling `forEachWorkingDot(...) { drawCircle(...) }` (plus its `surfaceBackdrop != null` path via `CaptionDotsSurface`), and the live-caption path `CaptionDotsSurface` -> `drawCaptionDots` calling `canvas.drawCircle`. Both go through private `forEachWorkingDot` (which contains the `repeat(3)` loop invoking `draw(...)`). Disable both paths (for example make `forEachWorkingDot` draw nothing, or guard both call sites); there is no `repeat(3) { drawCircle(...) }` in `WorkingDots`.
- No rail: guard the `RailColumn(...)` call in `Rail.kt` with `if (System.nanoTime() < 0L)`.
- Start each ablation from the same control. Undo only your own measurement edits in the isolated worktree.

## 4. Traces

- With the verified `ADB_SERIAL` exported, run `VELO_PKG="$PACKAGE" VELO_PERF_OUT=<dir> bash tools/perf/trace.sh <name> 8`.
- `uv run --with perfetto python tools/perf/analyze.py <trace>` (do not add `--offline`; perfetto is not cached locally on this host). It reports the median `RenderThread DrawFrame`, `Choreographer#doFrame`, `traversal`, and running time per thread.
- Manual slice breakdown (trace_processor): RenderThread `Drawing`, `flush commands`, `OpsTask::onExecute`, `dequeueBuffer`/`waitForBufferRelease`, `eglSwapBuffersWithDamageKHR`; divide GPU op counts of `FillRectOp`, `CircleOp`, `CircularRRectOp`, `TextureOp`, `AtlasTextOp`, `TriangulatingPathOp`, and `FillRRectOp` by the frame count.
- Composition: read `$ADB shell dumpsys SurfaceFlinger`'s `HWC layers` table (`DEVICE`/`CLIENT`) and `usesClientComposition`. All `DEVICE` means hardware overlay.

## 5. HISTORICAL measurements (2026-12-02, main `49883eb`)

| State | App | SurfaceFlinger | Total |
|---|---:|---:|---:|
| Idle (no dots) | 0 % | 2 % | 2 % |
| Dots at 15 Hz (shipped state) | 38–39 % | 12 % | 50–51 %, ~29 ms/frame |

At 60 Hz: RenderThread 8.0 ms + main 4.3 ms per frame. Regions: key bar (image cap) 1.2 ms, rail 1.4 ms, dots 0 ms, remainder (swap, export, sync, captions, frame, background) 5.4 ms. Main-thread 4.5–5 ms never dropped in any ablation (Compose traversal 2.5 + sync wait 1.0). Each GPU op recorded and executed in ~130 µs.

Conclusion at the time: frame count is the main lever. SurfaceFlinger's share (~7 ms/frame) is not controllable by the app.

## 6. Repository traps

- A CHANGELOG item must be at most 200 UTF-16 units after `- `. `.github/scripts/changelog.sh pr-check origin/main HEAD` inspects only committed content.
- In the `commit` eval tool, shell/eval writes — including sed/python and Python/Node/Bun programs those commands start — are recorded for text files at most 4 MiB that git does not ignore. Unrecorded are other programs (native formatters, codegen, `git`, `cargo`, `bun install`, other-language scripts) and user edits; for those use `show(path)` to list units then `take(path, units)`. If this session's flow already made the commit, `amend=True` replaces it (otherwise only when the user asks).

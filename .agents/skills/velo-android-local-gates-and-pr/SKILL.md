---
name: velo-android-local-gates-and-pr
description: "Local unit tests, instrumentation checks, screenshot evidence, changelog gate, and issue-driven PR conventions for yhzion/velo-android"
x-omp-provenance:
  generator: manage_skill
  created: 2026-11-29T06:57:45.076Z
  updated: 2026-12-13T07:53:57.203Z
  sessions:
    - 01a225e9-a575-7704-b3ed-43076612dc59
    - 01a22803-0e3d-702b-a187-2e469d3381ae
    - 01a22820-bd6e-7617-b4b1-c52af019af06
    - 01a23b2a-6bf2-7580-a8a4-c24f503adf30
    - 01a26e25-dc47-76e3-bf34-2921a47d1761
  projects:
    - ~/yhzion/velo-android
---
# Local gates and issue-driven PRs for Velo


Target: `yhzion/velo-android`, default branch `main`. The shared checkout is read-only. Work and run commands in a dedicated worktree, using absolute paths.

This skill is the general local-gates and issue/PR reference. Canonical owners elsewhere: Velo releases → `velo-android-release`; merged-branch/worktree cleanup → `velo-wt-merged-residue-cleanup`; ad-hoc Robolectric renders → `velo-android-robolectric-ui-render`; mutation harness → `velo-android-kotlin-mutation-proofs`; campaign review dispatch → `~/yhzion/velo-campaign-629/reviews/REVIEW-WORKPOOL.md` and `reviews/bin/rules.md`.

## Request and worker scope

Record `mode` (kind of work), `allowed_actions` (explicit grants) and `stop_after` (last permitted result) for the request **and separately for each role**. Record the absolute tree, branch, one writer per changed path including shared files, and who receives the handoff. Serialize overlaps; transfer ownership only after the writer and its tests stop. Never inherit the team's final permission. Missing or contradictory authority means stop and ask, not a broader default.

On the family workstation register each writer with `velo-family tasks intake` and use `ready` to find candidates. Only a successful atomic `claim` reserves the scope. Supply stable repository identifiers, literal repository-relative paths and the absolute worktree as a resource. Keep the generation from the claim for `return` or `finish` after processes exit. Only the controller may mark verified dependencies finished. The queue is not an approval store. Use `velo-family tasks --help` for the JSON fields.

- **Small wave:** worker edits assigned paths and tests assigned classes; stop at diff and evidence. No commit, push or PR. Only the authorized controller proceeds.
- **Campaign PR:** the assigned builder may test, commit, push its branch and open or update its PR; stop at clean handover per `open-issues/HANDBOOK.md`. A local-only brief stops earlier.
- **Review:** read only the named inputs; stop with the final message. The controller handles review records and any separately authorized merge, comments, issue actions or cleanup. Device access and publication are separate grants.

## Environment (re-measured 2026-12-19; first measured 2026-11-29)

| Item | Value |
|---|---|
| JDK | `/usr/lib/jvm/java-25-openjdk-amd64`. The shell's `JAVA_HOME` points to 17, so specify 25 explicitly. |
| Android SDK | `$HOME/Android/Sdk`. `ANDROID_HOME` and `ANDROID_SDK_ROOT` are empty; `local.properties` exists (gitignored) with `sdk.dir` set to `$HOME/Android/Sdk`. |
| Gradle | 9.6.0; `gradle` on PATH is `~/.local/share/gradle/gradle-9.6.0/bin/gradle`. |
| Native | Zig 0.17.1 (`~/.local/bin/zig`), Go `/usr/local/go/bin/go` (go1.24.0). |
| Git hooks | none |
| Language server | none configured (`lsp status`). |
| CPU | Measure affinity, cgroup quotas and `nproc --all`; a shell reporting `nproc = 1` is not evidence that builds run serially. |

## Gate scheduling and evidence

Apply to **every** local build, including direct commands, mutations and retries. Admission is in this order:

1. Confirm current host capacity and release occupancy using `velo-android-ci-ui-test-stall-attribution` and active jobs. No local Gradle during release tests. At most **one full suite on the host**, counting other sessions and runner work. Never start a full run below 25 GiB available; use the stall skill's calm criteria after pressure. If capacity or release activity is unknown, defer heavy work. Continue independent static investigation and review.
2. Reserve one Gradle execution per worktree, including the worker's own tests, through evidence capture. No concurrent input writer. The three Kotlin slots in `gate.sh` are an upper bound, not three full suites: only scoped tests may take remaining capacity on other trees. Never bypass admission with raw Gradle or stop another session's daemon.
3. Freeze each ready tree as its writer and tests finish. Check shared-checkout status against the baseline, path ownership and conflicts, then admit it independently. Wait for a group only for a shared result. Test a combined tree as well for coupled changes.

From the campaign root use `bash gate.sh <worktree> all`, `kotlin` or `zig` in place of `all`, or `bash gate.sh <worktree> classes <Class> [<Class> ...]`. Retain the unique `GATE evidence:` directory for **each** attempt, even failures. Record its run ID, `metadata.json`, logs and applicable `xml/TEST-*.xml`. `bash open-issues/bin/verify-pr.sh <pr> <worktree-name> <gate-run-id>` inspects a historical `all` run against the clean head; it does **not** authorize reuse.

**One full run per suite and head.** Before a commit run the affected classes and the focused Zig tests. After the push the pull request's own checks run the full suites on that head, so do not run them again here. `ship.sh` takes `CI kotlin: full suite` and `CI zig: full suite` in `gates_ref` and proves each against the live checks. It stops with the reason when CI did not run that suite on this head (no Zig tests without a change under `native/`, no Kotlin tests for a path that its workflow does not list), when the check ran more than once there or had to repeat a test, or when the pull request changes the workflow, its retry scripts or the build files that decide which tests run. Then run only that suite with `gate.sh <worktree> kotlin` or `zig` and give its summary line. A full local run and CI wait for the same Gradle lock, so running both at once saves no time.

**No full run for documents alone.** When a pull request changes nothing but Markdown files and pictures under `docs/`, `.agents/` and `.omp/agents/`, `README.md` and `AGENTS.md`, neither suite runs, in CI or locally: no test or build reads these files. Give `CI kotlin: documents only` and `CI zig: documents only` in `gates_ref`; `ship.sh` proves both from the changed paths and the live checks. One other file ends the exception. `CHANGELOG.md`, `NOTICE` and `licenses/` are published or shipped, and a script or a configuration file is not a document, wherever it lies. Review, approval and the applicable checks stay required.

For other harnesses use a new private directory outside the worktree per run. Before releasing the tree extract only fresh XML, command, scope, times, exit and input/output hashes, then seal the directory against changes. Never overwrite an attempt. The live `app/build/test-results/testDebugUnitTest/` is cleared on rerun; neither that path nor a shared temporary log is proof.

**Fresh by default.** Record full base/head, source tree and file contents (including staged, unstaged, untracked and relevant ignored/generated inputs), resolved dependencies, toolchains and configuration, exact command/flags/classes and effective environment without exposing secrets. Freeze inputs throughout execution and verify before and after; unexplained writes, incomplete capture or differing snapshots invalidate equivalence. Match the final commit to the tested candidate; a matching SHA, tree alone, clean status or cache hit is not enough.

Only reuse a successful, policy-eligible **identical local unit gate** with explicit recorded human approval for that run and verified immutable evidence. The same command and scope must pass the helper's input and integrity checks; if uncertain or refused, run fresh when admitted. A pre-commit run does not automatically count after push. Never substitute a subset for a full suite, or local results for the committed change gate, required remote CI, independent review or required real-device checks.

For optional reuse set `VELO_GATE_INPUTS` to the trusted absolute path of `measure-inputs.py` beside `gate.sh`. `VELO_GATE_INVENTORY` must point to a private controller-owned JSON file outside the checkout. Its `scope` is the exact argument list after the worktree, `tools` and `dependencies` are nonempty arrays of canonical absolute input paths, and `complete` must be true. Only attest completeness for a fully enumerated, stable environment including generated inputs and user configuration. Otherwise omit both variables and run fresh. `VELO_GATE_REUSE` names the authorized run, never an automatic latest match.

## Unit tests (Kotlin)

Even scoped tests must hold `$HOME/.local/state/velo-family/gradle.lock` for the entire run. Scoped runs take a shared lock; full suites and releases take it exclusively. The lock does not replace admission. Prefer `gate.sh ... classes` above. If the path checks fail or the lock is busy, defer and repeat admission before retrying. Never fall back to unlocked Gradle.

For an explicitly authorized direct scoped run after admission, use a new absolute evidence directory `RUN` and repeat `--tests` per class:

```bash
rc=0
(
  state="$HOME/.local/state/velo-family"
  [[ -d $state && -O $state && ! -L $state && ! -L $state/gradle.lock ]] || exit 1
  [[ $(stat -c %a "$state") == 700 ]] || exit 1
  [[ ! -e $state/gradle.lock || ( -f $state/gradle.lock && -O $state/gradle.lock ) ]] || exit 1
  ANDROID_HOME="$HOME/Android/Sdk" JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64 \
    flock -s -n --close "$state/gradle.lock" \
    gradle --offline --console=plain :app:testDebugUnitTest --tests 'io.github.yhzion.velo.updates.*'
) > "$RUN/kotlin.log" 2>&1 || rc=$?
printf 'exit=%s\n' "$rc"
```

- Dependencies and the Robolectric SDK 34 jar are cached, so `--offline` works. HISTORICAL (2026-11-29): a warm cache ran in 5–6 seconds.
- Preserve the actual Gradle exit and extract only this run's XML. Require exit 0, all requested classes accounted for, `tests > skipped` and zero failures and errors. `BUILD SUCCESSFUL` alone is insufficient.
- New Robolectric tests use `@RunWith(RobolectricTestRunner::class)` and `@Config(sdk = [34], application = VeloApplication::class)`. `app/build.gradle.kts` supplies only `robolectricSdk` 34, so another SDK fails with "Unable to locate dependency".
- Compose test `assertExists` and `assertDoesNotExist` are members of `SemanticsNodeInteractionsProvider`, so no import is needed; adding `androidx.compose.ui.test.assertExists` causes "Unresolved reference". `getBoundsInRoot()` returns `DpRect` (compare Dp values; use `.value` for delta comparisons). Copy test imports from existing tests in the same package.

## Unit tests (Zig core)

```bash
(cd native && ~/.local/bin/zig build test --summary all) > "$RUN/zig.log" 2>&1; rc=$?
printf 'exit=%s\n' "$rc"
```

- Use a new `RUN` as above. Require exit 0 and a successful build summary. Record cached steps as cached, never as a fresh test count. HISTORICAL (2026-11-30): first build over 15 minutes, later builds 50–80 seconds.
- When `expectRequest` fails, it prints the request and expected value. If glyphs look identical, suspect a missing quote in the test constant first.

## Change gate

- For a user-visible change under `app/` or `native/`, add or update a `- ` item under `## Unreleased` in `CHANGELOG.md` using a standard subsection. Keep each item within 200 UTF-16 code units after `- ` (`docs/releasing.md`).
- **After committing, before pushing**, pin full base and head IDs and run `bash .github/scripts/changelog.sh pr-check "$base" "$head"` in the change's worktree. It reads Git objects, not working files. Save the result separately. Fix failures and repeat on a new base, head or label decision; a pre-commit unit gate cannot cover it.
- Only when there is no user-visible effect and the PR will carry `skip-changelog`, use `bash .github/scripts/changelog.sh pr-check --skip-entry "$base" "$head"` and pass `--label skip-changelog` at creation. This waives only the entry requirement, not the check.

## Remote checks

Derive required jobs from the applicable `.github/workflows/*.yml` and repository requirements, not a fixed count or the visible rollup. Record the event/action, target ref, draft state, labels, full base and head, and all changed paths (PR merge-base to head; push before to after). Apply `on`, path filters and job `if` conditions. Recompute after synchronization, ready-for-review, label or base changes. A label-only event does not erase requirements from the PR's earlier applicable events.

| Current workflow | PR to main: opened, synchronize, reopened, ready_for_review | Push to main |
|---|---|---|
| `pr-check-android.yml` / `unit-test` | Matching paths, non-draft | Matching paths only |
| `pr-check-native.yml` / `zig-test` | Matching paths, non-draft | Not applicable |
| `pr-check-scripts.yml` / `scripts` | Matching paths, including drafts | Not applicable |
| `pr-check-changelog.yml` / `changelog` | All paths, including drafts; also labeled/unlabeled | Not applicable |

Use the actual filters: some native paths also trigger Android and some app paths trigger scripts. `release.yml` is for release tags, not ordinary main pushes. `unit-absent.py` is conservative for PR Android paths: `absent` requires **both** no matching path and no workflow run for that head. Any doubt, error, unsupported pattern or observed run means `runs`, not a waiver. Never force absence.

Match repository, workflow, event, PR/ref, full head/base and tested merge ref where applicable. Record actual workflow run ID, latest `run_attempt`, job/check ID, status and conclusion; use the newest applicable run, not an earlier green attempt. `gh pr checks --watch` is a hint; inspect Actions runs and jobs, not names alone.

From the campaign root, `bash open-issues/bin/wait-ci.sh <pr> <full-head-SHA>` checks the PR. For the actual main push use `python3 -I open-issues/bin/ci_scope.py --event push --base <before-SHA> --head <after-SHA>` to derive `required`, then match the push runs. A computed list is not execution evidence.

Record **not applicable** only with a proved exclusion; **missing** if required but unseen; **pending** if queued or running; **failed** for a required non-success (including cancelled, timed out, neutral or skipped); **success** only for a matched completed success. Missing, pending, failure, stale or ambiguous evidence blocks progress. A draft cannot ship. Mergeability is neither CI success nor authorization.

## Commit and PR conventions

- Commit subject: `type(scope): English declarative sentence`, e.g. `feat(updates): install updates without a second confirmation on Android 12 and later`. Changelogs and docs are in English.
- PR title: an English sentence without a prefix. Describe the change, name the commit or APK for each local verification claim, and say what was not verified.
- Other sessions work in `~/yhzion/velo-wt/<N>-<slug>` worktrees on `feat/<N>-<slug>` branches.

## Issue-driven flow

Use for one issue-driven PR or once per issue in an independent wave. Apply the role limits above. Opening a PR does not authorize merging it.

1. **Intake:** reuse the issue or, when requested, create one with an English title and `## What`, `## Measured`, `## Cause`, `## To do`. Use `gh issue create --repo yhzion/velo-android --title "..." --label bug --body-file <file>` for a bug, or `enhancement` for an improvement.
2. **Decision:** record the issue owner's `issue_action: close` (resolved) or `issue_action: keep` (stays open) and carry it through every brief, fix round and handoff. Never infer closure from a green check. Stop on ambiguity or a proposed change of decision.
3. **Isolation:** fetch and pin main and create a dedicated worktree, e.g. `git worktree add -b feat/<N>-<slug> <absolute-worktree> origin/main`. Implement and test there. Integrate common changes before final review. For a wave return the frozen diff and evidence to the controller before committing.
4. **Commit:** only as authorized, inspect a fresh `commit.draft(repo="<absolute-worktree>")` and `await d.diff()`; select only owned changes. Use `fixes=N` only for `close`. Include intentional blank lines in `CHANGELOG.md`. Match the committed tree to the tested inputs.
5. **Check:** run **Change gate**. For `keep`, scan every incoming commit subject/body including the final or proposed merge message and the **entire** PR text, including Reviews, for closing references (`fix`, `close`, `resolve` and variants, including qualified issue references). Reject these and any issue-closing ship path. Repeat after edits and immediately before merge.
6. **Submit:** push the checked branch from its worktree (`git push -u origin <branch>`). Use `gh pr create --repo yhzion/velo-android --base main --head <branch> --title "..." --body-file <absolute-path>` with the selected label. Start with `Fixes #N.` for `close`, `Part of #N.` for `keep`. Verify live body, head, base and labels; record **Remote checks**. For an authorized merge use **Merge guard** in `velo-android-sequential-pr-merge`.

## Shared-checkout recovery

This is **not** a shipping route. If work appears in shared main, stop writes, record status and diffs read-only, identify the owners and report the conflict. Preserve other people's changes exactly, including staging and untracked files. With separate recovery approval, move only verified own edits into an isolated worktree by copying the agreed patch there. Leave the shared checkout untouched for its owners; no branch switch, cleanup, stash, reset, restore or conflict resolution there.

HISTORICAL (2026-12-13, PR #975): branching in place and switching back across a peer's `CHANGELOG.md` edits aborted; a three-way switch left an unmerged file. A peer commit also made edit snapshots stale. The old in-place switch and index repair are retired.

## Screenshot evidence without an emulator

Use `velo-android-robolectric-ui-render` for temporary Robolectric render tests and element captures; use `velo-mockup-vs-compose-visual-gap-compare` for `-Pvelo.fidelity.plan`/`-Pvelo.fidelity.screens` fidelity captures. One trap worth repeating: **`captureRoboImage` writes nothing unless `-Pvelo.fidelity.out=<dir>` is supplied**, because `app/build.gradle.kts` sets `roborazzi.test.record=true` only when `fidelityOut` is present. Upload the resulting PNG in a single request to uploads.github.com to embed it in the PR body (see `github-issue-image-attachment`).

## Native core check against a live server (temporary probe)

Method without a phone, first measured 2026-11-30:

1. Copy `native/src/probe.zig` to `native/src/probe_<name>.zig` and duplicate the `probe` step in `build.zig` as a temporary step (only `root_source_file` differs).
2. The probe calls `core.connect(url, null)` and polls the status JSON. Once the desired condition holds, it sends a command such as `core.command("{\"op\":\"newWindow\"}")` and exits after 1–2 seconds.
3. Target is the local VM server (`-- /run/user/1001/rex/server.sock <session label>`; `rex api call server.status` currently reports `api_revision: 52`). Create the probe session with `rex new <label> -c <dir> --json`.
4. Read results from `rex session inspect S --json` (per-window `focused_block_id`) and `rex block call -s S -b B process` (`.foreground.cwd`). `rex window inspect` requires `-s S`.
5. Clean up: `rex kill S`, delete the probe file and the temporary `build.zig` step, and confirm `git diff native/build.zig` is empty.
6. A new session changes the screen of the connected Mac Rex app. Restore it afterward with `rex -C <Mac app client> do session.select session_id=$REX_SESSION`.

## Instrumentation verification and device screenshots

- For a shared AVD, follow only the lock, launch and teardown instructions under **Emulator smoke** in `velo-android-release`. Use the serial of the instance you verified. For paired screenshots use `rex-android-emulator-ab-capture`; for Undroid instrumentation use `undroid16-browser-android-instrumentation`.
- For authorized local instrumentation, install `app/build/outputs/apk/debug/app-debug.apk` and then `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` with `adb -P 5037 -s <serial> install -r -t <apk>`. Require `Success` for both. Stop on a signing mismatch; do not uninstall to resolve it. Run `adb -P 5037 -s <serial> shell am instrument -w io.github.yhzion.velo.test/io.github.yhzion.velo.GlyphRasterizerInstrumentation`.
- `GlyphRasterizerInstrumentation` is an `Instrumentation()`, not JUnit, so it has no runner: the component is `io.github.yhzion.velo.test/io.github.yhzion.velo.GlyphRasterizerInstrumentation`, and `-e class` or `androidx.test.runner.AndroidJUnitRunner` must not be used.
- Emulator fonts may lack U+F120 (Nerd icon). The current `GlyphRasterizerInstrumentation` glyph list includes `\uF120`, so `drawsAsOneThreadWould` can fail with "the reference drew too little" (HISTORICAL: 2.16.2 and the fixed build behaved the same). To reach the remaining checks, temporarily change `glyphs.size - 2` (line 134) to `- 4`, rebuild, and restore it afterward; never commit that change. Some environments pass `sharedSetsKeepNoRasterizer` and stop at `drawsAsOneThreadWould(CASCADIA_CODE)`.
- androidTest compilation cannot read `internal` symbols of the main module (no friend path). Keep test-only code such as wire-format decoders inside the test file, not in main.
- Device screen evidence: start an isolated server with `HOME=<tmp> rex --autostart=false server run --listen http://127.0.0.1:<port> --allow-anonymous --state-dir <tmp>/state --restore=false`, create a test session there, then use `adb -s <serial> reverse --no-rebind tcp:<port> tcp:<port>`. On the test app's first screen choose "Add by QR code or address" → enter the address → Add; dismiss the notification permission dialog with "Not now". A debug build hides every session whose label does not start with its saved `debugFencePrefix`, and a test device keeps that value from earlier runs. Before judging what the app lists, check it: `adb -s <serial> shell run-as io.github.yhzion.velo grep debugFencePrefix shared_prefs/velo.xml` must print nothing or a prefix your sessions carry. A stale value shows "No sessions" after a restart, while sessions made in the same run still appear (#1416). Remove only your own mapping and stop your fixture afterward.
- Sidebar state can move the panel origin between launches. Derive the crop for each scene from `uiautomator dump` SurfaceView bounds or vertical-edge detection. Share only approved, redacted images in the PR.

## Worktree and tool traps

- Relative paths passed to `edit` and `commit.draft()`'s `only()`/`take()` resolve against the session cwd, which may be another checkout. Always pass absolute paths for worktree files.
- `uiautomator dump /dev/tty` appends junk after the XML; slice from `<?xml` to `</hierarchy>` before parsing, or dump to `/data/local/tmp/ui.xml` and `cat` it.
- To measure heap: `adb shell kill -10 <pid>` forces GC; wait 1 second and read the `Java Heap:` line of `dumpsys meminfo io.github.yhzion.velo`. HISTORICAL (2026-12-03, 2.21.1 build 0846896): switching fonts four times in Settings grew it by 29 MB each time.
- When attaching comparison images, compute the row count from the tile count; overflow tiles disappear silently on a fixed-row canvas.
- Decide font switching by pixels: crop the same panel area and compare with `ImageChops.difference`. Select rows by exact font-name text. The sample caption (`"<current font> · N px in the terminal"`) also contains the current font name, so partial matching hits the wrong node.
- Re-compare evidence images pixel-wise before closing or fixing an issue. HISTORICAL: #492's "still D2Coding" label was a misreading; that tile matched JetBrains Mono's start tile pixel-wise. New checks are proven by mutation (HISTORICAL: #502's `drawsAfterEveryFont` initially missed mutations because its pairs were not consecutive selections).
- Copying `.zig-cache` into a worktree can fail with `failed to spawn configure script ".zig-cache/o/<hash>/configurer": FileNotFound` when the global cache matches but local outputs are missing; copy `native/.zig-cache/o/<hash>/` from another worktree (HISTORICAL 2026-12-03: build took 1m45s after copying).
- The bash tool shell keeps environment variables between calls. After `export HOME=/tmp/...` for an isolated rex CLI, restore the real home directory with `export HOME="$(getent passwd "$(id -u)" | cut -d: -f6)"`; otherwise the next gradle call fails with "SDK location not found".
- Do not trust gradle's `BUILD SUCCESSFUL in 1s`; inspect the artifact and compare the APK's `classes*.dex` against the baseline with `cmp`.
- `.github/scripts/test-release-version.sh` and `test-changelog.sh` run directly in this harness; the old `reject` wrapper is no longer needed.

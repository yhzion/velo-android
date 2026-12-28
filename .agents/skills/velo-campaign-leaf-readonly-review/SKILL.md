---
name: velo-campaign-leaf-readonly-review
description: "Independent read-only reviewer procedure for one yhzion/velo-android leaf in the velo-campaign-629 review workflow (current reviews/<n> workpool contract, plus legacy reports/ layout note): proving the reviewed tree, verifying tests from JUnit XML and mutation logs without running builds, measuring capture pixels in memory, and current look traps."
x-omp-provenance:
  generator: manage_skill
  created: 2026-12-06T10:35:44.916Z
  updated: 2026-12-06T10:35:44.916Z
  sessions:
    - 01a24ade-d4f8-77a7-a329-19f3cc9b5663
  projects:
    - ~/yhzion/velo-wt/660-rex-look
---

# Read-only leaf review (velo-android campaign)

One leaf, one independent workpool item: `mode: review`, `allowed_actions: read named inputs and return judgement`, `stop_after: final message`. No inherited builder or controller permissions. Never edit, create or delete files, touch shared main, fetch, post, run builds, tests, emulators or adb, or dispatch subagents. The current layout is `reviews/<n>/`; `reports/` is HISTORICAL.

## Contract owner

- Review dispatch and the verdict contract are owned by `~/yhzion/velo-campaign-629/reviews/REVIEW-WORKPOOL.md` and `~/yhzion/velo-campaign-629/reviews/bin/rules.md`. Follow `rules.md` for the exact answer shape; do not invent a different format.
- Return the complete review in Korean. Start with `head: <full lowercase commit ID actually reviewed>`. End with exactly `판정: 통과` (no P0–P2) or `판정: 수정 필요` (any P0/P1/P2). Only the controller records the unchanged reply and its attempt via `velo-family review record` per `REVIEW-WORKPOOL.md`. Do not recover a verdict from a pane, runner log or queue.
- A round's prompt is `reviews/<n>/<round>-review-prompt.md`, built by `reviews/bin/mk-prompt.sh` from the specific part plus `rules.md`. Inputs in the directory are `<round>-pr.md`, `<round>.diff`, `specific-<round>.md` and, for later rounds, `<round>-since-r<prev>.diff`. The worktree is named in the prompt (commonly `~/yhzion/velo-wt/<n>-<slug>`).
- Do not write `<round>-review.out`, `.meta`, or a `.done` marker yourself; the controller saves your returned review and metadata. The old `reports/<issue>-review.md` plus `reports/<issue>-review.done` convention is HISTORICAL.

## 1. Inputs and reviewed tree

- Use only the assigned absolute worktree and evidence paths. Report any mismatch and withhold claims you cannot verify; never substitute a guessed checkout. HISTORICAL #660: the request named `velo-wt/660-unread-close` while the brief named `velo-wt/660-rex-look`.
- Verify the full base and head IDs and inspect the range using the controller's frozen Git evidence, or permitted read-only `git log`, `git show` and `git diff`. Compare the frozen `git diff <base>...<head>` to `<round>.diff`. Use the controller's frozen inventory for untracked files: a commit diff alone cannot exclude mutation residue. Report missing evidence or drift, not a pass on another tree.
- Check the owner's `issue_action` against the entire PR including Reviews and all incoming commit messages. For `keep`, expect `Part of #n.` and no closing reference; quote any contradiction rather than deciding closure yourself.
- Read the whole diff and the touched code around every hunk before judging. Quote the line you judge. The implementer's words are claims to verify, not facts.

## 2. Verifying test claims without running anything

- Read the **per-run** evidence named in the brief (see **Gate scheduling and evidence** in `velo-android-local-gates-and-pr`). Match the run ID, frozen inputs, head or verified tree mapping, command, scope, exit, timestamps and artifact hashes. If reused, check the human approval and original identical run. In the archived `xml/TEST-*.xml` verify class coverage and suite `timestamp`, `tests > skipped`, `failures = errors = 0` for passing claims; inspect expected failures separately. A later run clears the live Gradle XML directory. Missing, stale or mismatched proof is **not verified**.
- Fix-round evidence under `patches/<n>/` links to those snapshots: final-head summaries, logs, XML, mutation TSV and reports, cross-checks and probes. Use the round's exact paths, not the newest files. Round-specific requirements are in `velo-campaign-review-fix-round`; the generic harness is `velo-android-kotlin-mutation-proofs`.
- In mutation logs, look for `FAILED`, `AssertionError at <Test>.kt:<line>`, and `tests completed, N failed`; compare the failing line with the actual assertion in the test file. Check the mutated `find`/`replace` text against the report's mutation description and confirm all required evidence: every failing test and message, three md5 values (committed blob, pre-mutation file, restored file), XML copies, and final `git status --short`.
- HISTORICAL legacy layout: `/tmp/velo-<issue>-mutate.sh` and `/tmp/velo-<issue>-mut-<X>.log` for old `reports/` leaves; those ephemeral files may be gone and do not replace current `patches/<n>/` evidence.
- Recompute numeric claims such as contrast ratios with the WCAG formula and compare them with the report.

## 3. Capture pixel measurement

Scan in memory with PIL only; do not write files.

- Read token values from `app/theme/dark.toml` (the TOML supplies the surface roles; `app/src/main/java/io/github/yhzion/velo/ui/theme/Tokens.kt` exposes `val dark = bundledDark(...)` and `val light = bundledLight(...)`). For dark sidebar/defaults: surface `#0B0C11`, accent `#63A2F6`, onAccent `#0B0C11`, glass `#24262B`, glassSelected `#3A3D44`.
- Scan rows in the area of interest and print color names and spans (for example `GLASS[691-695] ACCENT[697-714] GLASS[716-720]`) so the badge's inner color and ring color can be distinguished.
- Density is 2.625 (420 dpi); divide pixels by it to convert to dp.
- Compare `screens/p2-<issue>/` PNGs with `/tmp/velo-<issue>-fid/` outputs using `cmp` where the prompt/task names those paths.

## 4. Defect classes and measured traps

- Defect classes: inverted or over-broad caller conditions, vacuous tests, comments/docs/reports contradicting code, silently narrowed scope, changes outside the fence, lifecycle/concurrency, and logic that belongs in Zig. Also follow the prompt's own list.
- Accent badge on an accent cell: HISTORICAL #660 bug and measurement — switching the cell fill from `glassSelected` to `accent` made the `AttentionBadge` dot (`tint = c.accent`) the same color as the cell (1.00:1, down from 4.16:1 before the change), leaving only a 2 dp `glass` ring. This is fixed at current HEAD: `app/src/main/java/io/github/yhzion/velo/ui/theme/Components.kt` now uses `val (dot, ring) = if (lit) c.onAccent to c.accent else c.accent to c.glass`, and `app/src/test/java/io/github/yhzion/velo/fidelity/ActivityEyeFillTest.kt` asserts the lit-eye dot is `onAccent`, not accent. Still measure instead of trusting "the dot stays visible". A real gate gap remains: `app/src/test/java/io/github/yhzion/velo/ui/theme/TokensContrastTest.kt` `markPairs` checks accent dots on `surface`, `selected`, and `glass`, not on `accent`.
- `onAccent` equals dark sidebar `surface` (`#0B0C11`). A pixel test counting the glyph needs its sample circle inside the inset cell (48 dp control, `cellInset` 3 dp, cell radius 21 dp).
- "No board draws this" in `app/src/test/java/io/github/yhzion/velo/fidelity/WorkspaceScenes.kt` is only a comment convention; `tools/fidelity` maps scenes to boards via `metrics.py` `screen_of`, and `tools/fidelity/fidelity.py` skips scenes whose `screen_of` is `None`. Scenes without a board do not break the tool.
- Adding a scene to `FidelityScenes` makes every test iterating its keys render it: `DoubleSpeechTest`, `LeftOutOfOrderTest`, `SettingsScrollFocusTest`, `MenuSpeechTest`. Check the XML timestamps to confirm those runs happened after the scene was added.
- If the issue's "Done when" wording disagrees with the brief's decision (for example "follow (own leaves)"), that is the orchestrator's decision: record it as an observation, not a defect.

## 5. Review output

Follow `rules.md` exactly. The expected Korean structure is:

1. The commit you read and which files you read in full.
2. Defects, each with P0 (wrong or unsafe), P1 (likely bug), P2 (minor), or P3 (nit); `file:line`; the failing scenario and consequence. If none at a level, say so with 0.
3. Each claim in the PR text: true, or in what way it is not.
4. Areas checked with no defect.
5. What you could not verify.
6. Last line exactly `판정: 통과` or `판정: 수정 필요`.

Do not summarize around the review or add extra lines after the verdict. Include measured values in tables where useful.

## Historical legacy layout

Older leaves (for example the 648–673 era) lived under `reports/`: inputs `reports/<issue>.diff`, `briefs/<issue>.md`, `briefs/common.md`, `reports/<issue>.md`; outputs `reports/<issue>-review.md` and marker `reports/<issue>-review.done`. That convention is retired and conflicts with the current `reviews/<n>` contract; do not use it for current leaves.

---
name: velo-pane-search-options-review-gates
description: "Use when implementing or reviewing Velo pane search option masks (PCRE2 engine, narrow status relocation, resource-limit refusal); codifies the measured gates: reserved narrow row + frame wait, limit refusal invariants across scroll/alt-screen, and non-vacuous mutation tests."
x-omp-provenance:
  generator: learn
  created: 2026-12-12T13:05:45.665Z
  updated: 2026-12-12T13:05:45.665Z
  sessions:
    - c7700686-74e1-47af-ae45-2a15571a5d7a
  projects:
    - ~/yhzion/velo-wt/928-search-options
---

# Velo pane search options: review gates

Apply to `yhzion/velo-android` changes that extend `paneFind` (Case=1, Regex=2, Word=4) or touch `PaneSearchBar`/`PaneSearchOptions`.

## Contract

- `paneFind(core, block, needle, direction, topInsetPx, options)`; mask 0 stays libghostty-vt literal, any non-zero mask runs `native/src/term/SearchOptions.zig`.
- Packing unchanged: `-1` unavailable, `-2` invalid regex; bit 62 pending, bits 32..61 count, bits 0..31 one-based newest-first position.
- An empty needle always clears the search. Literal Case must overlap like Ghostty's sliding window (`aaa...` + `aa` = 5). Regex is non-overlapping.

## Narrow status relocation (< 264 dp)

- Reserve the second-row height whenever `query.isNotEmpty()`, not only when the count slot is non-Blank. This covers a retained query on first composition and expanded option chips.
- A non-debounced find must `withFrameNanos { }` before reading `currentInsetPx`, so the measured `onSizeChanged` bar bottom is used. Measured on the 240 dp expanded bar: bar ~102 dp, inset ~290 px at density 2.625.
- Test with `getUnclippedBoundsInRoot`: bar height and `onBarBottomPx` stay identical from Blank to Matches (collapsed and expanded); the query viewport stays at least 65 dp (73.14 dp measured) for `3 of 120`, `No matches`, `Invalid`, `Unavailable`, and `1234 of 56789`, with the status below the field. At 320 dp the status stays within the bar and the query viewport keeps at least 80 dp.

## Resource limits

- On `PCRE2_ERROR_MATCHLIMIT|DEPTHLIMIT|HEAPLIMIT`: increment `limit_hits`, call `clearMatchSegments`, `clearHistoryAnchors`, `clearTrackedSelection`, set `limit_failed`; `step` returns `SearchUnavailable` before any scan.
- `collectViewportHits`, `refreshOptViewportHitsLocked`, and `Pane.syncOptSearchOnWriteLocked` (alt-screen restore) must treat `limit_failed` as unpaintable. Drop a saved primary via `var drop = saved; drop.deinit(gpa);` so the saved lists and four tracked refs are freed; never free the three lists manually.
- `configure` resets the flag on a new needle or mask; mask 0 closes the engine.

## Non-vacuous tests and mutations

- A 6-row pane is one 1024-row chunk; hits publish only after `scanChunkInto` returns. To prove `clearMatchSegments` on limit, write >1024 matching rows below the failing line: removing the clear must fail with `expected 0, found ~1029` (recorded mutation result).
- Alt-screen resurrection test: use the SAME query on both screens (short matching primary line, long failing alternate line), assert `totalMatches() == 0` and no hit after leaving; removing the guard fails with `expected 0, found 1`.
- Narrow reservation mutation: key the row on `state.countSlot != Blank`; the height/inset test must fail.
- Restore proofs by md5 and log every mutation; for the generic mutation harness see `velo-android-kotlin-mutation-proofs`.

## Integration hazards

- Removing temporary test-only parameters can delete an adjacent approved line (the bar's `borderColor = overlay.glassEdge`). Diff the touched call against the prior tree before commit.
- Keep CHANGELOG entries user-facing, at most 200 UTF-16 code units, with no issue number; add PCRE2 to `NOTICE` and `OpenSourceLicenses.kt` when the engine is new.

## Checks

- The full Zig suite once on the pushed head, the focused tests before that. The pull request's own check runs the suite only for a change under `native/`; otherwise use `gate.sh <worktree> zig` (**One full run per suite and head** in `velo-android-local-gates-and-pr`).
- Scoped Gradle classes: `PaneSearchBarTest`, `NativeSignaturesTest`, `RuleWrapperOrderTest`, `OpenSourceLicensesTest`.
- Both Android ABI builds (`arm64-v8a`, `x86_64`) and `llvm-nm -D` on the built library. Static source expectation: 208 `export fn` total — 207 `Java_io_github_yhzion_velo_*` plus `JNI_OnLoad`; 198 live in `native/src/jni.zig` (197 Java exports + `JNI_OnLoad`) and 10 in `native/src/jni_rail.zig` — including `paneFind`, with no pcre2 or ghostty symbol leaks (the version script hides `*` except the JNI prefixes). `llvm-nm` is at `$HOME/Android/Sdk/ndk/30.0.16248370/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-nm`.
- There is no separate bench script; the idle/streaming/adversarial coverage lives in `native/src/term/test_pane.zig:3842-4002`: a 20k-line scan takes 2..6 ticks, idle refresh does zero scans/rows/compiles, streaming never restarts the 20k scan, and a resource-limit refusal returns `SearchUnavailable` repeatedly without rescanning until the query changes.

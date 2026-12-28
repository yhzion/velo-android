---
name: velo-android-parallel-fix-wave-to-prs
description: "Parallel wave of small Velo fixes: dispatch isolated-worktree implementers, validate each PR, and open PRs. Covers shared-checkout contamination, inverted conditions, concurrent Gradle, and Zig cache traps."
x-omp-provenance:
  generator: learn
  created: 2026-11-29T23:27:26.129Z
  updated: 2026-11-29T23:27:26.129Z
  sessions:
    - 01a22822-df80-75df-920b-a07331d57d77
  projects:
    - ~/yhzion/velo-android
---

# Parallel fix wave to PRs (velo-android)

Use for a small batch of independent Velo fixes, not a campaign. For each PR follow **Issue-driven flow**, **Commit and PR conventions** and **Change gate** in `velo-android-local-gates-and-pr`. This skill adds only the coordination steps. For an epic or follow-up rally use `velo-epic-rally-campaign-infra`.

## Procedure

1. **Controller:** record `mode`, `allowed_actions` and `stop_after` for the request and separately for each worker. Here the controller may commit, push and open PRs only as requested; stop at PRs and a conflict report, never merge. Complete intake per issue, including the owner's `issue_action` (`close` or `keep`). Without device evidence, say `Not measured on a device` and identify the inference.
2. Record one writer per changed path (including tests, `CHANGELOG.md` and shared outputs), one dedicated branch and absolute worktree per issue. Serialize overlaps by explicit handoff. Record the initial shared-checkout status read-only; never edit or switch it, or undo someone else's changes.
3. **Worker brief:** `mode: small-wave`, `allowed_actions: edit assigned paths and test assigned classes`, `stop_after: diff and test evidence`. No commit, push, PR, merge or other worktree. Use absolute paths, one `--tests` per class, and **Gate scheduling and evidence** in `velo-android-local-gates-and-pr`. Report when edits and tests have stopped. Campaign builders have a different contract.
4. **As each leaf finishes**, confirm its worker and test processes are done, take exclusive ownership and freeze the diff and inputs. Compare shared status with the baseline; check scope, contamination, conflicts with active changes and host/release capacity. Hold unsafe leaves for the owners; keep independent static review moving. On an admitted tree run the affected Kotlin classes and the focused native checks, preserving each run separately. The full suites run once, on the pushed head (**One full run per suite and head** in `velo-android-local-gates-and-pr`). Never overlap Gradle in one tree.
5. Wait for all relevant leaves only for a joint decision. For cross-cutting changes or coupled tests, also validate their combined tree in a separate integration worktree. Any new edit invalidates the affected checks.
6. Controller resumes **Issue-driven flow** at **Commit** for each validated leaf. Run **Change gate** before **Submit**. Track the PR's actual required runs under **Remote checks**; `gh pr checks <PR> --watch` alone is not proof. Preflight shared paths with `git merge-tree --write-tree --name-only <a> <b>` and report results and blockers.

## Parallel-wave pitfalls

- **Absolute paths:** during the HISTORICAL 2026-11-30 wave, 2 of 9 subagents wrote their first edit into the shared main checkout via relative paths and reverted it themselves. Today, stop and report contamination; see **Shared-checkout recovery** in the local gate skill.
- **Inverted call-site conditions:** in that wave, one implementation whose pure-function tests passed had its call-site condition reversed (`if (!same(...)) return`). Gates passed. Compare the call-site condition and negation side by side with the original code.
- **Concurrent Gradle in one worktree (HISTORICAL):** starting a full gate during the worker's tests failed with `NoSuchFileException …/binary/in-progress-results-generic.bin`. This requires exclusion per worktree, not a barrier across the wave.
- **`--tests` spacing:** `--tests 'A B'` (one space-separated argument) fails with `No tests found`; repeat `--tests` for each class.
- **Zig cache (HISTORICAL 2026-12-19):** the first fresh build took over 15 minutes. Seeding `native/.zig-cache` and `native/zig-pkg` (6.4 GB and 165 MB) reduced `zig build test` to about 60 s and `:app:zigCore_x86_64` to about 105 s. Only use an authorized, stable seed before freezing inputs.
- **`native/src/jni.zig` coverage:** issue #305 is fixed (#748). `pr-check-native.yml` installs NDK 30.0.16248370 and runs `zig build test`, which includes the `check-jni` step analysing `src/jni.zig` (`native/build.zig`). Manual `gradle --offline :app:zigCore_x86_64` plus `nm -D --defined-only app/build/zig/jniLibs/x86_64/libvelocore.so | grep <export>` remains useful for x86_64 emulator artifacts and export checks.
- **Test oracles:** do not write tests that copy the old implementation or compare raw bits. Compare with relative tolerance (`abs(a-e) <= 1e-6f * max(1f, abs(e))`); `Math.cos` and `Math.pow` differ in the last bit across platforms.
- **`gh pr create --body-file`:** a relative path fails after a script `cd`s; resolve it with `realpath` before `cd`.
- **CI duration:** recent `pr-check-android.yml` runs take about 15 minutes each (observed 2026-12-19). HISTORICAL: an earlier version of this skill estimated about 5 minutes for a parallel batch; do not rely on that.

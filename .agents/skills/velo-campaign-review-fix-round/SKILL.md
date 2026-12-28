---
name: velo-campaign-review-fix-round
description: "Use when acting as the builder for a later (fix) round of a yhzion/velo-android campaign leaf after a review ended with `판정: 수정 필요`: reading the full review output, fixing, measuring widths, mutation evidence (three md5s, all failing tests, XML copies), cross-checking previous tests, correcting the PR body, since diffs, and report JSON."
x-omp-provenance:
  generator: learn
  created: 2026-12-12T17:23:06.209Z
  updated: 2026-12-12T17:49:41.811Z
  sessions:
    - 68859c17-313a-4507-a643-b4862e267eca
  projects:
    - ~/yhzion/velo-wt/921-notifications
---

# Campaign leaf fix round (builder)

Use this in the `~/yhzion/velo-campaign-629` campaign after a leaf's review ends with `판정: 수정 필요` and the controller assigns the next round to the same worktree. The original round's artifact contract applies only to that round; the procedure and traps below apply every round. Measured in #921 rounds 3–4 (2026-12-13).

## 1. Starting the round

- Read `~/yhzion/velo-campaign-629/open-issues/HANDBOOK.md` first. The review output `reviews/<n>/<r>-review.out` has lines that `read` truncates at 768 characters; re-read cut lines with `sed -n 'Np' <file> | fold -w 300` (measured lines of 774 and 812 characters in #921 round 3).
- Require a new brief with `mode`, `allowed_actions`, `stop_after`, the owner's unchanged `issue_action` (`close` or `keep`), absolute worktree, branch, sole writer per path and full base and prior head IDs. A campaign fix builder may edit, test, commit, push and update the assigned PR only as granted; stop at handoff, never merge, close or dispatch review. No shared-main edits or switches; leave other work intact.
- Stop on `WORKER_PARKED`, another writer or unexpected changes. Before editing, verify the controller integrated current main (`git merge-base --is-ancestor origin/main HEAD`) and supplied the resulting starting SHA. Return any drift for integration **before** review; never add main during shipping.
- Check for evidence-name collisions first. A round-1 builder may have left `patches/<n>/r3-summary.txt`, `r3-xml/`, `r3.log`, and `mutations-r3.txt`; such files belong to another run. Name this round's files without collisions, such as `r<N>-run-K-*`, `r<N>-final-head-*`, `r<N>-mut-*`, and `r<N>-mutations.*`, and never overwrite old files.

## 2. Measure before changing

Measure width first when a string must stay on one line or a new link is added. `compose.setContent` can run only once per test. To measure several sizes, hold one `mutableStateOf` size and change it via `compose.runOnIdle { size = … }`. Measure candidate text width with `TextMeasurer` and read line count via `SemanticsActions.GetTextLayoutResult`. Keep a copy of that temporary test under `patches/<n>/r<N>-probe-*-src/` and delete it before committing.

## 3. Fixing and tests

- Kotlin backtick test names cannot contain `:` `.` `;` `[` `]` `/` `<` `>` `\`.
- Follow `HANDBOOK.md` §4 and **Gate scheduling and evidence** in `velo-android-local-gates-and-pr`: finish scoped tests, freeze the candidate and pass `bash gate.sh <worktree> classes <Class> ...` from the campaign root and the focused Zig tests **before committing**. No concurrent tests or writers in that tree. Keep immutable per-run evidence, including failures. A class subset is not the full gate: the full suites run once on the pushed head, in the PR's own checks or locally for a suite that CI did not run. A change of documents alone needs neither (**No full run for documents alone** in the same skill).
- Commit with eval's `commit.draft()` in the assigned tree. Split with `d.only(…)` only when each commit is true alone. Match the final committed tree to the tested inputs. On the clean committed head run the previous rounds' class group (`patches/<n>/run-tests.sh <unique-label> <class>…`) and mutations; preserve every run before another starts. Run the separate Git-object **Change gate** after committing and before pushing; save the output with full base/head IDs. Repeat on changed inputs.

## 4. Mutations

For #921 the new fixes needed 2–4 new mutations. Cover every new or changed test; retain previous proofs and rerun any affected or required set on the final head. Use only the clean, exclusively owned worktree before handover.

- Write the list as TSV `(id, file, find, replace, tests)`, encoding multiline values as `\n`. First verify the `find` string occurs exactly once in the file.
- Evidence format rejected by review: only four failing test names, or only `restored=yes`. The script must record for every mutation:
  - every failing test and its message;
  - three md5 values: committed blob, pre-mutation file, restored file;
  - copies of that run's XML (`r<N>-mut-<id>-xml/`) and the log;
  - `git status --short` at the end.
- The generic mutation harness belongs to `velo-android-kotlin-mutation-proofs`; this skill owns the round-specific evidence contract above. For a finding that strengthened a test, cross-check it: apply the mutation to the product file, replace only the test file with the previous round head's version, and run it. The old tests must pass and the new test must fail. Restore both files to their HEAD blobs and record both md5 values.
- If previous-round tests no longer compile against current product code, run the same mutation in the reverse direction: replace the files changed in this round with their previous-round head blobs and run the mutation there (#921 round 4: `r4-cross-check.py`). If all old tests pass, the review's inference is confirmed by execution.

## 5. Deliverables

- Before pushing, inspect all incoming messages (including the final commit) for accidental issue closure. Push only the checked branch normally if authorized. Verify clean local HEAD = remote branch = PR head; record full base, head and tree IDs with the gate evidence. Leave the controller to verify post-push gates, review and CI.
- `reviews/<n>/<r>.diff` is `git diff <recorded-base>...<head>`. For `<r>-since-r<prev>.diff` use `git diff <round-start>..<head>` from the controller's main integration commit, or the previous head if main has not moved. Otherwise the delta includes peers' changes.
- Inherit `issue_action`; never change it in a fix round. Start with `Fixes #<n>.` only for `close`, `Part of #<n>.` for `keep`. Leave `## Reviews` last and empty for the controller. Carry forward What and Tests; add Corrections addressing each claims-vs-evidence item and mutation note with an evidence path. Put unsupported assertions under Not verified. Check the entire proposed and live body (`gh pr view --json body` after an authorized edit). For `keep` reject any closing reference, even inside Reviews or a commit message, and any issue-closing ship path. If unclear, stop for the owner.
- Keep the opening paragraph of `specific-<r>.md` in the handbook format. Re-check quoted line numbers with `sed -n` after the last edit.
- Include `issue_action` and per-run evidence pointers in the assigned builder report JSON. Write a builder `.done` marker only if requested (paths under `/tmp/velo-<epic>/spawns/` are ephemeral). Leave the worktree clean and frozen. The controller alone saves review final messages and metadata per `reviews/REVIEW-WORKPOOL.md`.

## 6. Edit-tool traps

- `edit` `PUT N.=M:` must cover only the lines being changed. If the body repeats the immediately following line (for example a closing brace), include that line in the range or the edit is rejected.
- In the same patch, line numbers remain snapshot-based even if an earlier hunk changes line counts. After partially editing a file, re-read and write again with the new numbers; rewriting a temporary file whole is faster.
- An eval `commit.draft()` result goes stale after the round changes ("Nothing to commit"). Create a fresh `d = await commit.draft()` for every commit.
- If splitting commits, keep the final version in a private, unique file outside the worktree. Never overwrite a peer's change. Gate the complete restored candidate before its final commit and verify its tree again.

## 7. Facts measured in #921 (2026-12-13, HISTORICAL timing; still relevant to current Robolectric 4.18.1 tests)

- Robolectric 4.18.1 `ShadowNotificationManager` stores the channel object as-is and returns that same object from `getNotificationChannel`. Deleting a channel and recreating it with the same id revives the old object, so a new sound is not reflected. The default channel sound is `Settings.System.DEFAULT_NOTIFICATION_URI` (`content://settings/system/notification_sound`), so using a test URI does not distinguish sounds.
- The notification-permission rationale flag follows AOSP `PermissionManagerServiceImpl.shouldShowRequestPermissionRationale`: false when granted or fixed, otherwise `USER_SET`. Dismissing the dialog alone does not change the flag.
- Robolectric 4.18.1 puts an intent started for result into both `startedActivities` and `startedActivitiesForResult`; `nextStartedActivityForResult` and `nextStartedActivity` each pop only the last entry of their own list. In a retry test, reading the second request with `nextStartedActivity` re-reads the already-consumed first request. Read requests with `nextStartedActivityForResult`, also drain `nextStartedActivity`, and only then read a different intent.
- Do not infer a final notification-permission refusal from the app's own record (#921 controller decision, round 4). Android can clear its permission flags independently of the app's record. When the state is ambiguous, show Allow (retry) together with Settings, and neither claim that Android will or will not show the dialog.
- Verify that the notification page banner stays on one line by reading the line count directly through `SemanticsActions.GetTextLayoutResult`. A height cap is only indirect evidence and draw a review finding.

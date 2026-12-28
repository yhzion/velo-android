---
name: velo-epic-rally-campaign-infra
description: "Plan or run a Velo Android epic or follow-up rally, or show the velotop status board. Select the ledger, assign leaves, verify gates and dispatch independent reviews. Stop at the requested stage; shipping requires explicit authorization."
x-omp-provenance:
  generator: learn
  created: 2026-12-10T05:39:19.151Z
  updated: 2026-12-10T05:39:19.151Z
  sessions:
    - 01a25db7-56f2-77b9-a27d-b9f557402712
  projects:
    - ~/yhzion/velo-android
---

# Velo campaign controller

Use the existing campaign at `~/yhzion/velo-campaign-629`. Paths below are relative to that root unless noted. The helpers depend on this location; do not copy them into a worktree.

## Choose the mode and stopping point

| Request | Ledger | Parent reporting |
| --- | --- | --- |
| New epic with numbered leaves | `LEDGER-<epic>.md` | Use the confirmed epic number and its comment file. |
| Follow-up rally for one or more outstanding issues | `LEDGER-followups.md` | No epic by default. Never borrow a parent from an earlier rally. |

**Plan only:** return the ledger name, leaves, dependencies, file ownership, gates and stopping point. Do not write the ledger, create worktrees, dispatch agents, open PRs or ship. Clarify an ambiguous target or permission before acting.

**Execution:** record `mode`, `allowed_actions` and `stop_after` for the request and separately for each leaf and role. Do not copy controller permissions to workers. A local build stops before push; a campaign PR builder may edit, test, commit, push its branch and open/update its PR, then stops at handover. A reviewer stops with the final message. Only the controller may ship, with explicit scope for each of merge, closure, comments and cleanup. Review does not grant permission. Device access and publication require separate requests.

For independent PRs outside a campaign use `velo-android-parallel-fix-wave-to-prs`. For a status report use `zcode-velo-epic-status-audit`. To show the dashboard, use only **Velotop status board** below. Independent review and builder fixes remain separate roles: `velo-campaign-leaf-readonly-review` and `velo-campaign-review-fix-round`.

## Prepare the leaves

1. Read `open-issues/HANDBOOK.md` and `reviews/REVIEW-WORKPOOL.md`. Record the owner's `issue_action: close` (complete resolution) or `issue_action: keep` (stays open) for each issue. Carry it unchanged through briefs, reports, fixes and shipping; ask the owner if undecided.
2. Record one writer per changed path, including shared files. Serialize overlaps and record handoffs. Pin the fetched main commit and assign an absolute dedicated worktree and branch per leaf. Never edit or switch the shared checkout or undo peers' work. Stop on contamination or `WORKER_PARKED`.
3. Resolve authorized builder and independent reviewer kinds from the active catalog at dispatch. Verify the actual model and fallback status; archived examples do not choose the reviewer. Use deterministic helpers for mechanical checks, not additional reviewers.
4. Set `R` to the absolute `reviews/<n>` directory. Adapt `reviews/804/ask-build-1.md` as `ask-build-1.md` there. Include the handbook, scope fields, issue decision, full base, branch, path owners, gates, evidence and final report. Record actual times in the selected ledger.

## Verify each PR head

1. **Prepare before review.** Preflight interacting heads with `git merge-tree --write-tree --name-only <a> <b>`. Integrate current main before the final tests and review, never during shipping. `open-issues/bin/bring-main.sh` can commit and push; use only with those grants and required pre-push checks. Verify both Unreleased entries, main first. Assign code conflicts to one writer; preserve both changes in writer order (e.g. `serverHostId` and `balanceNoticeId` in `test_model.zig`). A new base or head needs new evidence and review.
2. **Handover per tree.** As each builder and its tests finish, freeze inputs. Check shared status against the baseline, scope, conflicts, untracked files, clean local HEAD = remote branch = PR head, current base and noreply authors and committers. Check `<round>-pr.md`, `<round>.diff` and `specific-<round>.md` against those full IDs. Require `Fixes #n.` for `close` or `Part of #n.` for `keep`; `## Reviews` must be last (`reviews-section.sh` replaces that section). Inspect the entire live body including Reviews and all incoming messages through the final commit for unintended closing references.
3. **Gates.** Apply **Gate scheduling and evidence** and **Remote checks** in `velo-android-local-gates-and-pr`. Check host and release first; one full suite host-wide, no local Gradle during release tests, one Gradle per tree. Unknown capacity holds heavy work, not static review. Do not wait for other builders except for joint results; also test coupled changes together.
   - The builder runs `bash gate.sh <wt> classes <Class> ...` and the focused Zig tests before commit and the separate Git-object changelog check after commit. The full Kotlin and Zig suites run once on the pushed head: in the PR's own checks, or with `gate.sh <wt> kotlin` or `zig` for a suite that CI did not run or the ship guard refuses. A change of documents alone needs neither (**No full run for documents alone** in the same skill). Reuse of a local run still needs policy and explicit human approval (handbook §4). Preserve each run's immutable metadata, logs and XML. `classes <Class> ...` narrows investigation and is not full coverage. No substitution for CI, independent judgement or real-device proof.
4. **Review.** Build the prompt with `bash reviews/bin/mk-prompt.sh "$R" <round> "$R/specific-<round>.md"`. Dispatch one independent read-only item at a time per `reviews/REVIEW-WORKPOOL.md`, never the legacy queue. Review can overlap admitted checks on the frozen source using immutable evidence, not mutable build outputs. Check mutation failures and restores; a missing Zig summary alone does not prove a missing restore.
5. **Controller only:** use `velo-family review record` per `reviews/REVIEW-WORKPOOL.md` with the unchanged final reply, full SHA, round and task-wide attempt. Preserve the original `<round>-review.out` and `.meta`. A parsed verdict is not approval. Withhold progression on missing or mismatched evidence, unmet independence, unresolved findings or a retry stop. Never infer a verdict from a pane or log.
6. **Changes requested:** if authorized, quote the review verbatim in `ask-fix-r<r>.md` with the same `issue_action` and explicit builder limits. Wait for that leaf's clean handover; start a new review item on the fresh head. Stop after a pass unless shipping is authorized.

## Authorized shipping and recovery

1. Apply **Merge guard** in `velo-android-sequential-pr-merge`. No draft or unverified job. Record full reviewed head H and full reviewed main base B, not short IDs or whatever is current later. `MERGEABLE` is not approval. Recheck latest required workflow runs and attempts for the pair, review, gates, issue decision and exact authorization.
2. For `close` only, `python3 open-issues/rex-catchup/mk-after-pass.py <n> <pr> <round> <epic-or-dash> "<gate sentence>"` prepares a `Fixes` brief. Inspect it before any separately granted live PR edit. Check `body-final.md`, `reviews-lines.md`, `close.md` and any authorized `epic.md`. For `keep` reject that brief and every closing path. Recheck the final PR including inserted Reviews and all incoming commit messages; stop on unintended closure.
3. The controller alone prepares `VELO_SHIP_RECORD`, a private receipt **outside the worker checkout** per the ship guard. Bind PR, branch, H, B, `issue_action` and approved scope to the human authorization (`approval_ref`), passing review (`review_ref`) and one line per suite (`gates_ref`): `CI kotlin: full suite` and `CI zig: full suite` for what the PR's checks ran, `CI kotlin: documents only` and `CI zig: documents only` for a change of documents alone, otherwise the summary of a successful `gate.sh` run of that suite on H. Keep the original final review unchanged. Export the absolute receipt path plus `VELO_REVIEWED_SHA` = H and `VELO_BASE_SHA` = B (both full commit IDs). Never let a worker supply approval.
4. From the campaign root, outside the worktree, use the appropriate guarded invocation only if all its effects are authorized:
   - `close`: `bash open-issues/bin/ship.sh <pr> <absolute-wt> <branch> <n> "$R/reviews-lines.md" "$R/close.md"` includes closure and cleanup. Append `"<epic>:$R/epic.md"` only for an approved parent comment. When cleanup is authorized as well, first preserve evidence and clear regenerable ignored output, but not `.gradle/`: `cleanup-wt.sh` refuses such output, and refuses for another hour when it is cleared after the merge.
   - `keep`: `bash open-issues/bin/ship.sh <pr> <absolute-wt> <branch> - "$R/reviews-lines.md" -` is merge-only, no numbered issue, epic, closing comment or cleanup. Verify the issue stays open. Direct `ff-merge-wt.sh` is restricted to merge-only `keep` or unlinked PRs with nonempty live `## Reviews`; `close` requires `ship.sh`. Do not reuse the historical `wf_ship.py` (fixed epic 785).
5. `ship.sh` must **not** bring in main. At the update boundary require the same authorized H, B, PR, evidence and permissions; only fast-forward to H conditional on the remote old main ID B. Stop before merge on any drift or missing guard; prepare again, repeat gates and review and renew approval. Never fall back to a plain push.
6. Fetch and verify the recorded update B→H, PR `MERGED`, exact landed commits/tree, changelog, applicable main-push checks, issue state, comments and remaining refs even after `DONE`. On partial failure inspect before retrying; never replay a completed merge or comment. For authorized remaining cleanup follow `velo-wt-merged-residue-cleanup` and use `bash open-issues/bin/cleanup-wt.sh <absolute-wt> <branch> <full-reviewed-head-SHA>` from outside the target. Hold occupancy, changed tips or retained files. Record P3 gaps in the ledger; open follow-ups only if requested.

## Release handoff

Shipping a leaf is not a release. For an explicitly requested Edge release, promotion or direct stable release, use `velo-android-release` and `docs/releasing.md`. Its **Emulator smoke** section owns saved-port discovery and ADB reversal; never reuse a historical port.

## Velotop status board

Open a board only on request. This does not start a campaign, change a ledger or authorize shipping. Choose the wrapper for the requested scope:

- All sessions: `~/yhzion/velo-android-status-all/run.sh` runs `~/yhzion/velo-board/board.py --all`.
- One epic: `~/yhzion/velo-android-status/run.sh` runs the same board with `--dir .` in its status directory.

Verify the wrapper and its status directory first. The board reads `status.env` (`LEDGER`, `RELEASE_RUN`, `RELEASE_TAG`, `REX_SESSION`, `AGENT_PREFIX`), `steps.json` or `stages.json` for steps, and `progress.md` or the ledger for the log. The pane widget needs a live `REX_SESSION`. Do not repoint another session's board.

Set `RUN` to the wrapper's absolute path. Confirm the intended Rex session and anchor block, then open a pane without taking focus:

```sh
rex split -s "$REX_SESSION" -b "$REX_BLOCK" --split=right --label velotop --focus=false --json -- bash "$RUN"
```

Record the returned block ID as `WATCH_BLOCK=<id>` in the board's `watch-block` file. `r` refreshes the board, `t` changes the timeline range and `q` quits the current process. Both wrappers restart it after three seconds.

## Campaign pitfalls

- HISTORICAL (2026-12-10): seven concurrent builders plus fix rounds hit a provider quota. Check the reported reset time and current model availability before redispatching.
- For a repeatable short `waitUntil` failure under load, investigate the test clock rather than extending deadlines. Distinguish it from a host stall.
- For an unrelated `test_pane` render-thread timing failure in CI `zig-test`, check one rerun and three local runs before attributing a shared-runner flake. Do not weaken the test.
- HISTORICAL: in the 2026-12-10 Python eval harness, `workpool.push` and `agent().wait()` were synchronous; awaiting them registered the item and then raised, double-dispatching.
- Gradle test workers left behind by a gate job are normal; do not kill them.

---
name: velo-android-sequential-pr-merge
description: "Prepare overlapping Velo PRs in order, bind each authorized merge to the reviewed head and base, and verify the result before cleanup. Includes silent loss of Unreleased items."
x-omp-provenance:
  generator: manage_skill
  created: 2026-12-01T14:10:07.864Z
  updated: 2026-12-13T08:09:12.379Z
  sessions:
    - 01a230e8-a7a9-7697-a1a3-04dfdcc2469e
    - 01a26e25-dc47-76e3-bf34-2921a47d1761
  projects:
    - ~/yhzion/velo-android
---

# Merge multiple PRs sequentially and clean up (velo-android)

For independent PRs from `velo-android-local-gates-and-pr`. The user normally merges. Record `mode`, `allowed_actions` and `stop_after` for this request and each role: only an explicitly authorized controller may merge. Cleanup, issue closure and comments need their own scope. For stacks see `velo-android-stacked-merge-moved-main`; for campaign shipping see `velo-epic-rally-campaign-infra`.

## 1. Check the real state before merging

- Read actual state with `gh pr view N --json state,mergedAt,mergeable` and `git fetch origin main`. Even if the user says "merged", an OPEN PR on GitHub is not merged (HISTORICAL 2026-12-01 observation: three PRs OPEN, zero merge events).
- Check branch, base, head, draft, issue and actual changed paths. Multiple PRs often insert at the same point under `## Unreleased`. Record a sole writer per path; take over only a clean, unoccupied, dedicated branch worktree. Never switch, pull or edit the shared checkout or disturb someone else's work.

## 2. Prepare and merge in numeric order

Repeat for **every** PR, including the first. Finish verification of the preceding result before freezing the next base.

1. Fetch and record the full current `origin/main` commit **B**. In the PR worktree integrate B **before** final review, even if GitHub predicts a clean merge. If authorized, merge the pinned base into the branch when needed. Inspect `git diff --name-only --diff-filter=U`; stop for a code conflict and assign its writer. For changelog conflicts keep both sets of items exactly once, main first, under the correct Unreleased headings. Check even an automatic resolution against the common ancestor and both sides.
2. Complete the candidate tests and commit the resolution in that tree. Run **Change gate** on the committed objects, push normally and freeze the full PR head **H**. Require the new gates, **Remote checks** and independent verdict on that exact pair per `velo-android-local-gates-and-pr`. A changelog-only resolution is not an exception.

### Merge guard (controller only)

3. Bind the repository, PR, branch, full B and H (not prefixes), expected tree and method to the approval, `issue_action`, independent passing review, full-suite evidence (or the documents-only claim, **No full run for documents alone** in `velo-android-local-gates-and-pr`) and required CI run IDs/latest attempts. Immediately before updating, fetch and compare: open, ready PR targeting main; clean local HEAD = branch tip = remote branch = PR head = H; PR base = remote main = B; B is an ancestor of H. Check all incoming authors and committers, live labels, full body including Reviews and all incoming messages. For `keep`, reject closing keywords and any closing helper. `MERGEABLE`, `CLEAN` or lack of protection proves neither checks nor permission. When cleanup is authorized as well, first preserve evidence and clear regenerable ignored output, but not `.gradle/`: `cleanup-wt.sh` refuses such output, and refuses for another hour when it is cleared after the merge.
4. Use only an authorized operation conditional on the reviewed H and expected old main B at the remote update. For campaign fast-forwards follow **Authorized shipping and recovery** in `velo-epic-rally-campaign-infra`: send exactly H, verify the server-advertised old ID is B and require the server's old-ID comparison. Recheck separate PR/branch state immediately at the boundary; Git does not lock those records. A plain push, head-only match, or an unguarded merge button is insufficient. For a requested merge commit require an equivalent guarded operation with parents B,H and the verified tree; if unavailable, hand off instead of changing methods.
5. Stop **before** merging on any missing evidence, drift or rejected condition. Do not force, bypass, auto-delete the branch, merge main late or retry with refreshed IDs. Return to preparation and renew affected gates, CI, review and authorization. After an uncertain result, inspect remote state before doing anything else.

## 3. Pitfalls (HISTORICAL 2026-12-01 observations)

- Immediately after a push `gh pr merge` failed with stale conflict status (usually 10–30 s). With no branch protection, `mergeStateStatus=UNSTABLE` did not prevent a merge while CI ran. That shortcut is retired, including for `CHANGELOG.md` alone. Shared code such as `TerminalViews.kt` also needs combined verification.
- `--delete-branch` removed a remote branch but left the local branch and worktree. Keep cleanup separate.

## 4. A conflict-free merge can silently drop a peer's Unreleased items (HISTORICAL 2026-12-13, #975/#978)

- When a branch was cut from an old main and another session committed directly to main in between (e.g. `727d76af`), GitHub can merge as `MERGEABLE/CLEAN` **without conflict** while dropping that session's `## Unreleased` items (1 Changed, 2 Fixed) entirely. GitHub's three-way merge follows the branch's changelog shape, so with no conflict the merge alone never reveals the loss.
- The loss surfaced only in the next PR's conflict block: the `<<<<<<< HEAD` side (old branch) still had the peer items, while the `>>>>>>> origin/main` side did not.
- Recovery then was a direct push to unprotected main (`40947567`) restoring the lost items verbatim. This is history, not permission: use a separately authorized repair PR today.
- Prevention: check `git log <branch-cut>..<base> --oneline -- CHANGELOG.md`, list the affected items and compare the entire Unreleased section before and after merging, not just its first lines.

## 5. Post-merge verification and cleanup

1. Fetch main. Check PR `MERGED`, actual PR head and merge ID, remote update and the exact landed commits, tree and changelog. For fast-forward the result must be H; for an approved merge commit verify parents B,H in order and the prepared tree. Verify `git merge-base --is-ancestor <H> origin/main`, no `+` in `git cherry origin/main <H>` and explain any later main commits separately. On mismatch stop the series, preserve evidence and report; do not rewrite main.
2. Evaluate **Remote checks** for the actual main push range, not the PR run list. Verify issue state against `issue_action` and any authorized comments. For coupled changes test the combined result too, in a dedicated worktree under **Gate scheduling and evidence**. HISTORICAL 2026-12-13: Kotlin 4,158 tests in 13m37s, Zig 797/811 with 14 skipped; 4,881 `@Test` annotations on 2026-12-19. These are not pass thresholds.
3. Only for authorized cleanup, follow `velo-wt-merged-residue-cleanup`. Recheck registration, ownership, occupancy, local and remote tips against H and retained files (including ignored outputs). Hold any doubt. From outside the target use `bash open-issues/bin/cleanup-wt.sh <absolute-worktree> <branch> <full-reviewed-head-SHA>` at the campaign root; argument three is H, **not** an abbreviation or a new merge commit. Check what remains. Never force removal or replay a completed merge to retry cleanup.

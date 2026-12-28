---
name: velo-wt-merged-residue-cleanup
description: "Use when cleaning up merged or retired worktrees, branches and velo-wt residue in yhzion/velo-android after 3-lens adversarial verification. Covers holding open PR head branches, preserving closed-PR commits via refs/pull, uncommitted-change decisions, token exposure and reusable scripts."
x-omp-provenance:
  generator: manage_skill
  created: 2026-11-29T15:14:38.061Z
  updated: 2026-12-08T06:28:17.435Z
  sessions:
    - 01a227b1-81b2-7104-b33e-bbf31d6e28f8
    - 01a25450-2c26-71f0-aa16-cd09d23e915c
  projects:
    - ~/yhzion/velo-android
---

# Cleaning up velo-android worktrees, branches and velo-wt residue

## Scope

Use when asked to "clean up merged worktrees/branches (local and remote)", "measure whether it is safe to clean", or "clean up velo-wt" in `~/yhzion/velo-android`. Base is `origin/main`. Sessions in this repository usually delete their own worktree right after merging, so references are often already empty; what remains is under `~/yhzion/velo-wt/` (worktrees, briefs, evidence, probes, APKs). This skill owns Velo-specific cleanup traps; generic multi-repository policy lives in the global `merged-branch-worktree-census-cleanup` and `yhzion-worktree-stale-3lens-audit` skills.

## Registration and occupancy (read-only)

For each candidate path under `~/yhzion/velo-wt`, report its registration, current holders and signs of recent use. This check does not decide what to delete.

1. From the Velo repository, read `git worktree list --porcelain -z`. Match complete absolute paths from the NUL-delimited `worktree ` fields (including spaces). Record HEAD, branch or detached state and locks. Flag ancestors and descendants of registered paths too; an overlapping path is not loose residue.
2. Check `/proc/<pid>/cwd` targets and NUL-separated `/proc/<pid>/cmdline` arguments for the path or its children. Report PIDs, not command lines or secrets. Hold on `WORKER_PARKED`, `.velvet-lock` in the worktree or its shared root, or a Gradle build in the folder within the last hour, except one from before its pull request was merged. Three things show a build, and each one is enough for a hold. The first is the folder's own `.gradle/`: every build renews a file in it, also one started with `gradle -p` from elsewhere or with another Gradle home, so its newest file tells the time. Do not clear it before the check. The second is Gradle's logs, `~/.gradle/daemon/*/daemon-*.out.log`, where each line about a build starts with the time and names the folder in which Gradle was started as `currentDir=`. The last line that names this folder or one below it counts, whatever the same log says about other folders later: a build that ended after the merge is a hold. Hold too when there are no logs at all, when a recent log has no line about a build in any folder, or when a recent file other than `registry.bin*` and `CACHEDIR.TAG` lies there under another name: a new Gradle may write its logs in another way. The third is the time of everything else in the folder. A build that keeps its project cache elsewhere, and was also started elsewhere or with another Gradle home, is in neither record, but it leaves its output here, and clearing that output renews the folder around it. So any file or folder here that changed within the last hour is a hold, whether by a build, an edit or a clearing, except a change from before the merge. Only a run that writes nothing here, such as `help` or a dry run, can go unnoticed. Do not remove locks. The controller checks visible processes, including the caller's cwd; it cannot read the cwd of some processes, but still checks their arguments. Accept a hidden cwd only for the accounts and programs listed under **Campaign controller: one authorized cleanup**; any other means hold. Do not use this check as clearance across isolated PID namespaces or hosts.
3. Hold occupied, locked or ambiguous items. Repeat immediately before removal; stop on changed identity, new activity or incomplete evidence. Return to the caller. A request for inventory or a safety assessment ends with a report.

## Step 1 — Exhaustive reference census

1. Use **Registration and occupancy (read-only)**. For the full Git census, check `git branch -vv`, `git branch -r`, `git ls-remote --heads origin`, `git stash list`, `git rev-parse --git-common-dir` and `git worktree prune --dry-run -v`. Refresh refs before a merge decision; do not prune as part of inventory.
2. In each registered worktree run `git status --porcelain=v1 -b --untracked-files=all --ignored=matching`. Inspect ignored output directories for unique APKs, evidence bundles, canvases and nested repositories. Clean tracked files do not make these disposable.

## Step 2 — Per-item merge decision

- Do not rely on ancestry alone: `git merge-base --is-ancestor <ref> origin/main`.
- Use `git log --oneline origin/main..<ref>` for unmerged commits and `git show --stat <ref>` for changed files.
- Check added lines against main with `git grep -F -c -- '<line>' origin/main` and count ABSENT lines. A file existing on main is not enough if its content differs (`git diff --stat origin/main <ref> -- <path>`).
- Check PR state with `gh pr list --state all --head <branch>` and `gh pr view <n> --json state,mergedAt,isDraft`. CLOSED with `mergedAt:null` is a closed-unmerged PR.

## Step 3 — 3-lens adversarial verification

Check three independent kinds of evidence: (1) code facts — exact commit ancestry and any disputed implementation or test differences; (2) runtime effects — uncommitted changes, artifacts and ref preservation; (3) cost/risk — occupancy, PR state, reusable files and stashes. Use deterministic Git, GitHub and filesystem checks for mechanical facts. If evidence conflicts, hold for the controller to review; similar code on main does not authorize tip deletion.

## Step 4 — Deletion scope decision

| Item | Action |
|---|---|
| PR MERGED | Consider cleanup only after verifying the tip, evidence and occupancy. |
| PR CLOSED without merging | Preserve unless retirement is authorized and the exact commits are retained elsewhere. |
| PR OPEN or DRAFT | Keep the worktree and branch. |
| Dirty, occupied or unique evidence | Hold. Preserve the work and resolve ownership first. |
| Unregistered residue | Classify separately with `velo-wt-loose-residue-cleanup`. Git cleanup approval does not cover loose files. |

- Deleting an open PR's head branch prevents merging until it is restored, so the order is "PR merge -> cleanup".
- For authorized cleanup only, verify the exact tip against `git ls-remote origin 'refs/pull/<n>/head'` and the current branch refs. Do not assume the PR ref includes later local work. Recheck the registration and occupancy, PR state, HEAD and worktree contents just before acting.
- Remove only the confirmed clean, unused worktree with `git worktree remove <path>`. Never force worktree removal or local branch deletion. Use only `git branch -d <branch>` for a merged local branch. Never bypass a refusal, prune unrelated registrations, remove old sessions, delete loose files or drop stashes as part of this operation.

### Campaign controller: one authorized cleanup

From **outside** the target worktree, after the reviewed fast-forward and all required issue/epic actions are independently verified, use the same interface as `ship.sh`:

```bash
bash ~/yhzion/velo-campaign-629/open-issues/bin/cleanup-wt.sh "$WT" "$BRANCH" "$FULL_SHA"
```

Use the canonical absolute path below `~/yhzion/velo-wt`, short branch name (not `refs/heads/...`) and **40 lowercase hex digits from the reviewed merge record**. Never substitute today's branch tip, a prefix or the latest main commit. This is a mutation, not an inventory command. It requires the existing Git checkout, authenticated `gh`, Linux process visibility and Python 3; no extra environment switch. Run only with approval for this exact worktree and its local and remote branch.

- The tool checks the linked checkout, its registration and branch, local and retained tracking tips, both origin destinations, a matching merged PR into main, its preserved pull ref, live main ancestry, the live topic ref and open PRs (head and base). If objects are missing, refresh separately and reassess. A Gradle build after the merge, less than an hour ago, is a hold before anything else in the folder is judged: somebody may still work there, so leave the ignored files alone and come back later. Hold **all** ignored or untracked outputs for review rather than assume even a cache is disposable. The one exception is `.gradle/` while every file in it has a name and place that `cleanup_guard.py` lists as Gradle's own: the tool reads the time of the last build from it and removes it with the worktree, so leave it in place. Evidence has been saved in `.gradle/` before: any other file there is a hold. Moving it out, or clearing any other ignored output, after the merge starts an hour of quiet. So preserve the evidence and clear regenerable output before the merge, when the final checks are done and nobody else works there. Resolve ownership and preserve evidence separately before any new attempt. Local checks are snapshots, not exclusive locks; do not proceed when concurrent writers are possible.
- Linux hides the working directory of some processes. The tool accepts that for system accounts (user IDs below 1000, root included), the login screen's account, and those of the owner's own programs that `cleanup_guard.py` names (login and key services, `nvtop`). Any other hidden process is a hold that names its PID and program. Arguments are checked for all of them. A container that runs as root and mounts the worktree under another path is not noticed: stop it first.
- Recheck before each change. Remove the worktree normally, delete the local branch normally, then, only for an authorized remote deletion, use an exact `--force-with-lease=refs/heads/<branch>:<FULL_SHA>` **with `--delete` only**. This comparison prevents deleting a replacement tip between the last read and the push. No force updates, implicit leases, plain remote deletes or fallback after rejection. This controller-only deletion does not change the implementation worker's push rules.
- Verify absence separately: neither a missing path nor a command failure proves a branch gone. Require a successful registration census, filesystem and local ref checks, and a successful remote listing including main. If everything is already absent, report it as such. If only the remote is already absent, skip its deletion. A missing worktree cannot authorize deletion of remaining branches; stop for separate review.
- Record exit status and verified outcomes for **each** stage. A final `DONE` from a wrapper is not evidence. On a hold, timeout, failed command or failed postcondition, stop and inspect actual remaining state, including whether an uncertain push landed. Report completed, failed and unattempted steps separately. Resume only outstanding authorized work after fresh checks; **never repeat a completed merge, closure, issue comment or epic comment**. Do not rerun the shipping pipeline to repair cleanup.

## Traps

- Never delete the `~/yhzion/velo-wt` directory itself; repository plan docs reference `~/yhzion/velo-wt/.velvet-lock` (the lock file is session-scoped and absent when idle).
- Keep root tools such as `297-watch.sh` and `side-install.gradle`. Distinguish regenerable caches from saved artifacts even under `build/`, `.gradle/`, `.kotlin/`, `native/.zig-cache/` or `native/zig-pkg/`.
- Evidence directories contain `shared_prefs` backups (such as `velvet/orig/velo.xml`) with a plaintext Rex remote login token. Verify directly with `grep -c -E 'name="token:[^"]+">[^<]+' <file>`; an agent's "no secrets" keyword search misses it.
- logcat captures contain account emails and Wi-Fi identifiers.
- Design canvases (`*-canvas/`, `*/canvas/`) are external inputs for `tools/fidelity` and may be the only local copy; preserve them whole.
- Reports cite evidence files by relative path; deleting evidence breaks report images.
- Review reports and unverified lists are the only copies not on GitHub; notify the user before deleting all of them.
- Stash is independent of worktree deletion. Even for a stash whose branch is gone, check line-by-line whether its added lines exist on main before deciding separately to drop it.

## Step 5 — Verification and report

1. Confirm `git worktree list`, `git branch -vv`, `git branch -r`, and `git status -sb` match intent, and `.git/worktrees` has no residue.
2. For each deleted PR, confirm `refs/pull/<n>/head` remains on the remote with the preserved commit OID.
3. Report deletion count, reclaimed size, what was kept, hold reasons, and verification results in a table.

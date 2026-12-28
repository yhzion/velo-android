---
name: velo-android-release
description: "Use for Velo Android release decisions, version advice, publishing and verification: Edge, promotion of a tested Edge commit, or a stable release with its own preparation PR. Examples: '엣지 릴리즈', '설치했어. 정식 릴리즈 해줘', '정식 릴리즈 해줘', '릴리즈는 새로 안 내도 되는 거죠?'"
---

# Velo Android release

Follow `docs/releasing.md` and `.github/workflows/release.yml` in `yhzion/velo-android` (repository ID `1470994129`). Choose one flow below. All three use the same pre-tag checks (§2), run tracking (§6) and public verification (§7).

## 1. Decide: release or not, which flow, which version

| The owner says | Meaning | Flow |
| --- | --- | --- |
| "엣지 릴리즈", "에지 올려줘", or asks for an Edge release | the next Edge prerelease of what merged to `main` | A |
| "설치했어. 정식 릴리즈 해줘" | promote the Edge build the owner installed | B if every §4 precondition holds; otherwise stop and report |
| "정식 릴리즈 해줘" with no tested Edge build of that scope | a stable with its own preparation | C |
| "릴리즈는 새로 안 내도 되는 거죠?", or asks whether a release is needed | a question: answer it from the preflight | none |

A question is never approval, and neither is a request to prepare: only an explicit publish request for a channel tags anything. Never switch flows on your own: when B's preconditions fail, report what differs and wait; C starts only when the owner asks for that scope.

Record **separate fields**: `FLOW=A|B|C`, `CHANNEL=edge|stable|preview`, exact `TAG`, and `TEST_DEVICE=emulator|fold8|none` (record the actual prior device for B). An Edge with its own notes PR or a Fold8 smoke is still A. B promotes only the owner-confirmed production Edge commit. C prepares a new stable. Preview needs explicit agreement, not an inferred flow. Phone access, installation, approval to promote that specific tested build and permission to publish another candidate are distinct. Do not infer any of them from a device test, preparation request, merge or earlier approval.

For each smoke store the full SHA and tree, APK SHA-256, installed package, versionName and versionCode, lease generation, **display ID**, capture IDs and checks/results together. Never transfer evidence to another build or display. `TEST_DEVICE=fold8` uses `velo-android-release-smoke-on-fold8`, including its isolated debug package and nonzero virtual display, not the emulator commands. If the required device is unavailable, stop, do not substitute. A debug smoke cannot establish B.

Run this preflight from your own Velo worktree. A tag can exist without a successful release. Compare `main` to the last publication across channels, not the nearest tag or just Latest. Stop on missing evidence.

```bash
(
set -euo pipefail
R=yhzion/velo-android
git fetch --quiet origin main
last=$(gh api --paginate "repos/$R/releases?per_page=100" | jq -ser '[.[][] | select(.draft == false and .published_at != null)] | max_by(.published_at).tag_name // empty')
stable=$(gh api "repos/$R/releases/latest" --jq .tag_name)
[ -n "$last" ] && [ -n "$stable" ] || { echo "STOP: no published release found"; exit 1; }
since=$(git ls-remote origin "refs/tags/$last^{}" | cut -f1)
[ -n "$since" ] || { echo "STOP: $last has no annotated tag on origin"; exit 1; }
git merge-base --is-ancestor "$since" origin/main
v=$(git show origin/main:VERSION)
echo "main $(git rev-parse origin/main) VERSION $v | last published $last ($since) | Latest stable $stable"
git ls-remote --tags origin "refs/tags/v$v" "refs/tags/v$v-*"
echo "-- commits since $last:"; git log --oneline "$since..origin/main"
echo "-- ## Unreleased:"; git show origin/main:CHANGELOG.md | awk '/^## /{u = ($0 == "## Unreleased"); next} u && NF'
)
```

Record the printed `since` commit, then apply these stop conditions:

- **Nothing changed**: no commit after the last published release and `## Unreleased` is empty. This does not block B, which promotes a commit that is already built.
- **Scope or channel is unclear**: two versions in flight, a patch against a minor, a version the notes do not carry. Ask. An explicit, valid version from the owner overrides the defaults below.
- **The tag exists**: on origin (its `refs/tags/TAG` or `^{}` line), locally, or as a release. Never move or reuse it; read its run (§6).

Version rules. Tags are `vX.Y.Z`, `vX.Y.Z-edge.N` and `vX.Y.Z-preview.N`: lowercase, no leading zeros, `N` from 1; `.github/scripts/release-version.sh` is the authority. The base must be above `2.5.3`. The code is `3,000,035 + run number`, one increasing sequence across channels.

- **Edge**: for a base with no stable tag, use `-edge.1` if there is no Edge tag, otherwise one above the highest numeric Edge suffix, including unpublished tags. Never add Edge to a base with a stable tag. After a stable, default to the next minor `X.(Y+1).0-edge.1`. Inspect the chosen base's remote tags too if it differs from `VERSION`.
- **Stable**: B publishes the tested Edge's base. C uses the prepared base if not yet stable, otherwise the next minor for a feature. For fixes alone agree on a patch `X.Y.(Z+1)` with the owner.
- **Preview**: supported by the workflow, but no precedent in the public releases checked on 2026-12-20. Ask first.

## 2. Rules every flow shares

- **Worktree and identity**: leave the shared checkout alone. Set `V` to the chosen `X.Y.Z` without a suffix. Prepare in a linked worktree `W` under `~/yhzion/velo-wt/`. In eval pass the actual worktree path to `commit.draft(repo=…)`, not a literal shell variable. Check each new commit with `git log -1 --format='%h %an <%ae> / %cn <%ce>'`; the fast-forward scripts require `yhzion <15242292+yhzion@users.noreply.github.com>` as author and committer.
- **Changelog** (`docs/releasing.md`, Write the changelog):
  - One `- ` line per item, a plain sentence a user understands, at most 200 UTF-16 code units after `- ` (counted like Kotlin's `String.length`), under `### Added`, `### Changed`, `### Removed`, `### Fixed`, `### Security` in that order (`changelog.sh order`). A pull request that changes `app/` or `native/` must add or change an item under `## Unreleased` unless it is labelled `skip-changelog`; the length limit runs either way.
  - A preparation moves every `## Unreleased` item under the target `## X.Y.Z - YYYY-MM-DD` (KST), directly below an empty `## Unreleased`. First release of `X.Y.Z`: rename `## Unreleased` and add an empty one above it. Later release of the same `X.Y.Z`: move the items to the **top** of their own subsections in the existing section (never a second section) and add a missing subsection between its neighbours. A prerelease keeps the date; a stable that moves items sets its own day; with nothing to move, the section stays as it is.
  - What's new takes at most 12 items in the order New (Added), Changed, Fixed, Removed, Security. Check what the user will actually see, not just the file order.
  - Before the version's stable, a line may be corrected at the next preparation: merged with an `## Unreleased` item of the **same** subsection only (the merged line goes to the top), or removed with a subsection it leaves empty. From the stable on, that section is never changed.
- **Reconcile after every merge**, even a clean one. Check all incoming changes against the approved scope. Account for each item once in its own subsection under the target version, leave `## Unreleased` empty and keep older stable sections intact. Repeat review and checks on a changed head.
- **One tag, by SHA, alone.** An annotated tag on the exact reviewed commit, pushed as `refs/tags/TAG` and nothing else. Never force, move or delete a tag; never publish a local build (its code would collide with the run sequence).

**Pre-tag gate.** A, B and C all use the [shared guard](../../../.github/scripts/release-guard.py) from a clean detached worktree at the approved destination `SHA`. `TREE` is the reviewed and tested tree. Read the final notes and `VERSION` there. Show the owner the full SHA, tree, exact tag and channel (and §4's tested build for B). Require explicit approval to publish that tuple. Keep the owner's trusted private JSON record `APPROVAL` outside the checkout per `docs/releasing.md` §Authorize one candidate. It contains `action=publish`, `repository=yhzion/velo-android`, `sha`, `tree`, `tag`, `channel`. Never populate approval from a ref, infer it from ship evidence, or amend it to match a changed candidate. A changed SHA, tree, tag or channel requires stopping and obtaining new approval.

1. Check §9 for **every channel**, including retries. For prereleases record nonempty `LATEST_BEFORE` from `gh api repos/yhzion/velo-android/releases/latest --jq .tag_name`. Repeat §1's numeric check for A and every §4 precondition for B. Require the release maintainer's Git identity. Stop on any error or ambiguous evidence.
2. **Only to publish**, run once, supplying the independent candidate values and absolute path to the owner's approval:

```bash
python3 .github/scripts/release-guard.py tag --approval "${APPROVAL:?}" \
  --sha "${SHA:?}" --tree "${TREE:?}" --channel "${CHANNEL:?}" --tag "${TAG:?}"
```

3. The guard checks the approval, origin, checkout, version, changelog, tags, releases and runs. It compares the **live remote main head** with the approved full SHA immediately before creating the annotated tag and again before pushing just its object. It checks the remote object and peeled SHA. Keep the printed object as `TAG_OBJECT` for §§6–7. On drift, uncertainty or failure stop (§9); never retry a push or tag whatever `main` now names. There is no atomic compare of two remote refs here. Keep tag protection enabled. The workflow allows `main` to advance **after** tagging, not replacement of the tag.

## 3. Flow A: Edge prerelease `vX.Y.Z-edge.N`

For changes merged to `main` that the owner wants as an Edge build. One pull request per prerelease: branch `release/$V-edge-notes`, worktree `W=~/yhzion/velo-wt/$V-edge-notes`, made from your own worktree with `git fetch --quiet origin && git worktree add "$W" -b "release/$V-edge-notes" origin/main`.

1. **Notes** per §2. For a new base set `VERSION` to `X.Y.Z` (no `v`, one trailing newline). Check `git -C "$W" diff --check`, `bash "$W/.github/scripts/changelog.sh" order` and `bash "$W/.github/scripts/changelog.sh" section "$V"`.
2. **Pull request**: commit `chore(release): prepare Velo X.Y.Z for the Edge release`, push the preparation branch and open a PR to `main` titled `Prepare Velo X.Y.Z for the Edge release`. Include the notes and an empty `## Reviews` heading. Record its number as `PR`.
3. **Integrate, review, ship and prove** as in §5 steps 3–10. Set `B=release/$V-edge-notes` and use §5's `O` and a private scratch directory `S` outside `W`. Use the approved smoke device when smoke is required. If squash is required, stop rather than changing merge methods or bypassing the guard.
4. **Gate** (§2) with `CHANNEL=edge`, `TAG=v$V-edge.$N` (approved numeric `N` from §1), `SHA=$REVIEWED` and the exact tested `TREE`. Use §5 step 12 for separately authorized cleanup.

## 4. Flow B: stable from the tested Edge commit

Every precondition, or it is not B:

- Set `EDGE_TAG` to the exact owner-confirmed installed and tested production build. Match §7 evidence including the installed version code, APK digest, tag object, run and full commit to the owner's test record and the specific promotion request. Never infer the build from the phone, base version, Latest or newest tag. `gh release view "$EDGE_TAG" --repo yhzion/velo-android --json isDraft,isPrerelease` must show a published prerelease, and its Edge workflow must have succeeded.
- `git fetch --quiet origin main`; set `V=$(git show origin/main:VERSION)`. List `git ls-remote --tags --refs origin "refs/tags/v$V-edge.*" | sort -V -k2` with `pipefail`. Require the highest numeric Edge tag on this base to be `refs/tags/$EDGE_TAG`.
- `git ls-remote origin "refs/tags/$EDGE_TAG^{}"` must return one peeled commit equal to `git rev-parse origin/main`. Set `SHA` to that commit and `TREE=$(git rev-parse "$SHA^{tree}")`. Check the dated section for `V` has items and `## Unreleased` is empty.
- No stable tag `v$V` locally or on origin, no corresponding stable release, and no open PR (`gh pr list --repo yhzion/velo-android --state open`).

Use §2 with `CHANNEL=stable` and `TAG=v$V`. Report why there was no new preparation PR, review, `ship.sh` or smoke: the Edge notes were reviewed, the run tested this commit and the owner tested that build. With no new notes the section keeps its date. The stable tag starts a **new build and version code**, not a relabel of the Edge APK. If anything differs, stop rather than promoting another commit.

HISTORICAL: 2026-12-19 v2.49.3 from the `v2.49.3-edge.2` commit `8f3a7d86`, run 117, code 3000152, about 21 minutes; 2026-12-20 v2.50.0 from the `v2.50.0-edge.1` commit `edf8b481`.

## 5. Flow C: stable with its own preparation pull request

When no tested Edge build of the scope exists. `W=~/yhzion/velo-wt/release-$V`, `B=chore/release-$V`, `S=~/yhzion/velo-wt/release-$V-reviews` (scratch outside the worktree: untracked files die with it), `O=~/yhzion/velo-campaign-629/open-issues/bin`. From your own worktree: `git fetch --quiet origin`; `gh pr list --repo yhzion/velo-android --state open` prints nothing; `git worktree add "$W" -b "$B" origin/main`; `mkdir -p "$S"`.

1. **Notes**: set `VERSION` to `V` with one trailing newline. Prepare the section per §2 and run `order` and `section "$V"` as in A.
2. **Pull request**: commit `chore(release): prepare Velo X.Y.Z`, check identity, `git -C "$W" push -u origin "$B"`, then open `Prepare Velo X.Y.Z for the stable release` against `main`. Record its number as `PR` and include an empty `## Reviews` heading for `ship.sh`.
3. **Integrate**: `bash "$O/bring-main.sh" "$W" "$B"` merges and pushes if needed. Its changelog conflict resolution is for leaf PRs, not proof of a release. Keep both sides, `main` first, then reapply §2. Even after a clean merge, compare subsection and item together:

```bash
(
set -euo pipefail; : "${V:?}" "${W:?}"; cd "$W"; git fetch --quiet origin main
git merge-base --is-ancestor origin/main HEAD
pick() { awk -v v="$V" '/^## /{n=$0; sub(/ - .*/, "", n); u=(n=="## Unreleased" || n=="## " v); h=""; next} /^### /{h=$0} u && /^- /{print h "\t" $0}' | LC_ALL=C sort; }
[ "$(cat VERSION)" = "$V" ]
awk '/^## /{u=($0=="## Unreleased"); next} u && NF{exit 1}' CHANGELOG.md
before=$(git show origin/main:CHANGELOG.md | pick); after=$(pick < CHANGELOG.md)
diff <(printf '%s\n' "$before") <(printf '%s\n' "$after")
)
```

   Treat differences as a stop for review. For a permitted §2 correction, explicitly map the exact old and new lines and obtain independent approval of that exception. Resolve every other difference and repeat. Check ordering separately; sorting compares membership, not placement.
4. **Scope**: use `git -C "$W" log --oneline "$since..HEAD"`, with `since` the last published commit printed in §1. Check all intended leaves are included and no other product changes slipped in. Stop on changed scope.
5. **Tests**: `bash ~/yhzion/velo-campaign-629/gate.sh "$W" classes io.github.yhzion.velo.updates.ChangeNotesTest io.github.yhzion.velo.updates.ReleaseFeedTest io.github.yhzion.velo.updates.UpdateStatusTest io.github.yhzion.velo.updates.UpdateManifestTest io.github.yhzion.velo.ui.WhatsNewCollapseTest io.github.yhzion.velo.ui.UpdatesCardOrderTest`. Require success with zero failures/errors and more tests than skips. This is scoped evidence only. For shipping, the PR's own checks run the full Kotlin suite only when this PR changes `VERSION`: then `gates_ref` takes `CI kotlin: full suite`. When `VERSION` stays as it is (another Edge or the stable release of a version already prepared), run `bash ~/yhzion/velo-campaign-629/gate.sh "$W" kotlin` on this head. The checks run no Zig tests, since no `native/` file changes: always run `bash ~/yhzion/velo-campaign-629/gate.sh "$W" zig` on this head. Keep each local summary for the ship guard.
6. **Independent review in parallel with CI** (§6 for the checks): a read-only reviewer on the exact head, scoped to `VERSION`, heading position, item mapping and date; high effort; resolve the model at runtime with `omp models find` and `ocx models live`; see `rex-minimized-pane-subagent-dispatch`. Its lines go to `$S/reviews-lines.md`.
7. **Smoke** on the same head per §1. For C require the selected device; for A follow the agreed scope. Store the exact tested tree before shipping.
8. **Freeze inputs**: record `REVIEWED` (full PR head) and `BASE` (full `origin/main` integrated in step 3) from the start of review. Require both to be 40 lowercase hex IDs. Check local HEAD, branch, remote branch, PR `headRefOid`, latest checks, review, smoke and gate receipts all match `REVIEWED` and live `main` still equals `BASE`. Drift: stop, integrate separately, repeat steps 3–8 and obtain fresh approval. Never recapture values just to pass the guard.
9. **Ship** only with explicit merge authorization and the controller's private `SHIP_RECORD` (absolute path outside the checkout). Follow the `ship.sh` guard schema: scope PR, branch, base and head, authorization reference and pinned review and gate receipts; merge-only unlinked here. `-` means no issue closure or automatic cleanup. No late merge or `bring-main.sh` inside shipping.

```bash
VELO_REVIEWED_SHA="${REVIEWED:?}" VELO_BASE_SHA="${BASE:?}" VELO_SHIP_RECORD="${SHIP_RECORD:?}" \
  bash "$O/ship.sh" "$PR" "$W" "$B" - "$S/reviews-lines.md" -
```

10. **Prove the fast-forward**: `gh pr view "$PR" --repo yhzion/velo-android --json state,mergeCommit` must show `MERGED` and `mergeCommit.oid == REVIEWED`, and `git rev-parse "$REVIEWED^{tree}"` must equal the recorded `TREE`. On timeout inspect PR and refs before any retry. Any mismatch is a stop, not permission to adopt a different merge.
11. **Gate** per §2 with `CHANNEL=stable`, `TAG=v$V`, `SHA=$REVIEWED` and `TREE` for C (use §3 for A).
12. **Cleanup** only when separately authorized: first check **Registration and occupancy (read-only)** in `velo-wt-merged-residue-cleanup`, then move evidence including untracked reviews and screenshots to `$S`. The tool refuses for an hour after such a move, so do it before step 9 where you can. Require a clean worktree, no other user and both branch tips unchanged at the merged reviewed SHA. From outside `W` use `bash "$O/cleanup-wt.sh" "$W" "$B" "${REVIEWED:?full SHA}"`. Check the result; investigate any refusal, never force removal.

### Emulator smoke

Only with `TEST_DEVICE=emulator`, on a **debug** build of the reviewed head. It is not the production APK, which only §7 checks.

- **Device lease** (also for §8): `velo-family device take DEVICE LABEL` with unique label and `DEVICE=emulator` or `fold8`. Retain owner and generation. Before each install, launch, tap, input or settings operation require exit 0 **and allow** from `velo-family device guard DEVICE OWNER GENERATION ACTION < evidence.json`; record `velo-family device record DEVICE OWNER GENERATION ACTION < outcome.json` per `velo-family device --help`. Never bypass a refusal. On every exit release only your own with `velo-family device release DEVICE OWNER GENERATION`.
- **Launch as a bash service** (`name:`; `nohup` dies with the session job): `$HOME/Android/Sdk/emulator/emulator -avd velo-fold -no-window -no-snapshot-save -no-audio -no-boot-anim -gpu swiftshader_indirect`, ready on the log line `Boot completed` (keep waiting past the first timeout). Record the serial your launch added to `adb devices` (compare with the list before) as `EMU`, and pass `-s "$EMU"` to every adb call.
- **Build** in the worktree, with the shared host Gradle interlock. After the §5 gates assemble `:app:assembleDebug -x tailscale` offline with `--no-daemon` (x86_64 core included). Guard `adb -s "$EMU" install -r` of the verified debug APK under `app/build/outputs/apk/debug/`.
- **Dynamic port**: confirm the test Rex server and its host port (often `127.0.0.1:47301`). Extract only the saved remote port from `adb -s "$EMU" shell run-as io.github.yhzion.velo cat shared_prefs/velo.xml`; never log the preferences. Reverse that port with `adb -s "$EMU" reverse --no-rebind tcp:PORT tcp:47301` for that host port. Never replace a peer's rule.
- **Checks**: `adb -s "$EMU" shell dumpsys package io.github.yhzion.velo | grep -E 'versionName|versionCode'` (a debug code is major×1e6 + minor×1e3 + patch); Reconnect shows `No sessions on …`; New Session opens a pane with prompt and key bar; then what the release's own items describe, on a phone when they need real scrollback.
- **Evidence**: `adb -s "$EMU" shell screencap -p /sdcard/x.png`, then `adb -s "$EMU" pull /sdcard/x.png` (`exec-out screencap` writes corrupt files). A terminal round trip is `input text` (ASCII only) and `keyevent 66`, read from screenshots: the terminal body is not in the accessibility tree. `uiautomator dump /data/local/tmp/ui.xml`, then `adb -s "$EMU" shell cat` of that file; tap the centre of bounds.
- **End**: remove your reverse rule with `adb -s "$EMU" reverse --remove tcp:PORT`, then `adb -s "$EMU" emu kill` only for the emulator you launched. Release the lease.

## 6. Watch the release run

One `release.yml` run per tag push. Check `TAG_OBJECT` still matches the remote and the tag still peels to `SHA`. Find the run by tag **and** commit, never by newest run or title. Use all pages:

```bash
set -euo pipefail
: "${TAG:?}" "${SHA:?full tagged commit}"
gh api --paginate --slurp 'repos/yhzion/velo-android/actions/workflows/release.yml/runs?per_page=100' |
  jq -e --arg tag "$TAG" --arg sha "$SHA" '[.[].workflow_runs[] | select(.event == "push" and .head_branch == $tag and .head_sha == $sha)] | if length == 1 then .[0] | {databaseId:.id, number:.run_number, attempt:.run_attempt, status, conclusion} else error("ambiguous or missing release run") end'
```

- Exactly one run, or stop. `databaseId` is `RUN_ID` for `gh run watch`, `view` and `rerun`; `number` is `RUN_NUMBER`, which makes the code `3,000,035 + number`. A rerun is a new `attempt` of the same run and keeps its number.
- Watch it as a background bash job and `wait` for it: `gh run watch "$RUN_ID" --repo yhzion/velo-android --exit-status`. No sleep-and-check loops.
- §7 starts only when `gh run view "$RUN_ID" --repo yhzion/velo-android --json status,conclusion,number,headSha,attempt` shows `completed`, `success`, the recorded `number` and `SHA`. Failed steps: `gh run view "$RUN_ID" --repo yhzion/velo-android --json jobs --jq '.jobs[] | {name, conclusion, steps: [.steps[] | select(.conclusion == "failure") | .name]}'`, then §9.
- PR checks are separate runs. `changelog` runs on every PR; `CHANGELOG.md` triggers `scripts`, `VERSION` triggers Android `unit-test`, and `native/` triggers `zig-test`. Consult the workflows for other paths. Wait on the latest head with `gh pr checks "$PR" --repo yhzion/velo-android --watch` in the background. A CodeRabbit rate-limit notice is not a gate. A separate `main` push run still in progress does not block tagging if the PR checks passed on that exact SHA.
- HISTORICAL (2026-12-20): Android checks on #1196 and #1218 took about 5 minutes. Release runs 118–120 took 11–12 minutes after #1171 enabled six Gradle forks, down from about 19–22 minutes. Check live run times rather than treating these as deadlines.

## 7. Verify the published release

From a trusted Velo worktree, use `TAG`, `RUN_NUMBER` and the reviewed `SHA` from §6, plus `LATEST_BEFORE` from §2 for prereleases. Use the Android SDK and JDK from §10. If the local verifier differs, use a clean detached worktree at `SHA`. Only metadata uses GitHub authentication; download the assets as a public user.

```bash
(
set -euo pipefail; unset CHANGELOG
: "${TAG:?}" "${TAG_OBJECT:?initial tag object}" "${RUN_NUMBER:?run number from section 6}" "${SHA:?full reviewed commit}" "${ANDROID_HOME:?}" "${JAVA_HOME:?a JDK for apksigner}"
[[ $SHA =~ ^[0-9a-f]{40}$ && $RUN_NUMBER =~ ^[1-9][0-9]*$ ]] || { echo "STOP: SHA or RUN_NUMBER"; exit 1; }
R=yhzion/velo-android; apk="velo-$TAG-arm64-v8a.apk"; ver=${TAG#v}; ver=${ver%%-*}
case $TAG in *-*) pre=true; : "${LATEST_BEFORE:?Latest tag recorded before the push}" ;; *) pre=false ;; esac
top=$(git rev-parse --show-toplevel)
[[ $(git remote get-url origin) =~ ^(https://github\.com/|git@github\.com:)yhzion/velo-android(\.git)?$ ]] || { echo "STOP: not a Velo clone"; exit 1; }
git -C "$top" diff --quiet "$SHA" -- .github/scripts || { echo "STOP: use the tagged release scripts"; exit 1; }
# 1. The tag on origin peels to the expected commit; code and notes come from that commit's files.
[[ $TAG_OBJECT =~ ^[0-9a-f]{40}$ && $(git ls-remote --refs origin "refs/tags/$TAG") == "$TAG_OBJECT"$'\t'"refs/tags/$TAG" ]] || { echo 'STOP: changed tag object'; exit 1; }
peeled=$(git ls-remote origin "refs/tags/$TAG^{}" | cut -f1)
[ "$peeled" = "$SHA" ] || { echo "STOP: $TAG peels to '${peeled:-nothing}', not $SHA"; exit 1; }
git fetch --quiet origin main; git cat-file -e "$SHA^{commit}"
d=$(mktemp -d "${TMPDIR:-/tmp}/velo-verify.XXXXXX"); trap '[ $? = 0 ] || rm -rf -- "$d"' EXIT; cd "$d"
git -C "$top" show "$SHA:CHANGELOG.md" > CHANGELOG.md
code=$(bash "$top/.github/scripts/release-version.sh" "$TAG" "$(git -C "$top" show "$SHA:VERSION")" "$RUN_NUMBER" "$R" | sed -n 's/^RELEASE_VERSION_CODE=//p')
[ "$code" = "$((3000035 + RUN_NUMBER))" ] || { echo "STOP: code is '$code'"; exit 1; }
notes=$(CHANGELOG="$d/CHANGELOG.md" bash "$top/.github/scripts/changelog.sh" body "$ver" "$code")
# 2. The release: name, flags, exactly three uploaded assets, a body that starts with the marker and change block.
rel=$(gh api "repos/$R/releases/tags/$TAG")
jq -e --arg t "$TAG" --argjson pre "$pre" --arg a "$apk" '.tag_name == $t and .name == $t and .draft == false and .prerelease == $pre
  and (.assets | length) == 3 and ([.assets[] | select(.state == "uploaded" and .size > 0) | .name] | sort) == ([$a, $a + ".sha256", "velo-update.json"] | sort)' <<<"$rel" >/dev/null || { echo "STOP: release fields or assets"; exit 1; }
jq -e --arg n "$notes" '.body | gsub("\r\n"; "\n") | (. == $n or startswith($n + "\n")) and ([scan("<!-- android-version-code:")] | length == 1)' <<<"$rel" >/dev/null
# 3. Anonymous downloads; the checksum file is exactly the one line for these bytes.
for f in "$apk" "$apk.sha256" velo-update.json; do curl -fsSL -o "$f" "https://github.com/$R/releases/download/$TAG/$f"; done
digest=$(sha256sum "$apk" | cut -d' ' -f1)
printf '%s  %s\n' "$digest" "$apk" | cmp - "$apk.sha256" || { echo "STOP: $apk.sha256 is not the line for these bytes"; exit 1; }
sha256sum --check --strict "$apk.sha256"
# 4. The repository verifier pins the original signer, package, code, ABI, libraries, fonts and notices.
bash "$top/.github/scripts/verify-public-apk.sh" "$d/$apk" "$TAG" "$RUN_NUMBER" "$SHA"
pkg=$("$ANDROID_HOME/build-tools/36.0.0/aapt2" dump badging "$apk" | grep '^package: ')
[[ $pkg == "package: name='io.github.yhzion.velo' versionCode='$code' versionName='${TAG#v}'"* ]] || { echo "STOP: $pkg"; exit 1; }
# 5. The manifest and its notes.
jq -e --arg t "$TAG" --argjson c "$code" --arg a "$apk" --arg s "$digest" '.tag == $t and .versionCode == $c and .apk == $a and .sha256 == $s' velo-update.json >/dev/null || { echo "STOP: manifest fields"; exit 1; }
[ "$(jq -r .notes velo-update.json)" = "$notes" ] || { echo "STOP: manifest notes differ from ## $ver of $SHA"; exit 1; }
# 6. A stable is Latest and serves its manifest; an Edge leaves the prior stable there, unchanged.
latest=$(gh api "repos/$R/releases/latest" --jq .tag_name)
curl -fsSL -o latest-update.json "https://github.com/$R/releases/latest/download/velo-update.json"
if $pre; then
  [ "$latest" = "$LATEST_BEFORE" ] || { echo "STOP: Latest is $latest, was $LATEST_BEFORE"; exit 1; }
  curl -fsSL -o prior-update.json "https://github.com/$R/releases/download/$latest/velo-update.json"
  cmp latest-update.json prior-update.json; [ "$(jq -r .tag prior-update.json)" = "$latest" ]
else
  [ "$latest" = "$TAG" ] || { echo "STOP: Latest is $latest, not $TAG"; exit 1; }
  cmp velo-update.json latest-update.json
fi
printf 'OK %s commit=%s run=%s code=%s digest=%s\nD=%s CODE=%s\n' "$TAG" "$SHA" "$RUN_NUMBER" "$code" "$digest" "$d" "$code"
)
```

`verify-public-apk.sh` uses `apksigner` and the original release certificate digest, not just the subject name. On success record the printed `D` and `CODE` for §8; the block deletes its temporary files on failure. If the verified copy is gone, verify a fresh download before installing.

## 8. Report, install on request, clean up

- **Report**: the release link `https://github.com/yhzion/velo-android/releases/tag/TAG` and APK link `https://github.com/yhzion/velo-android/releases/download/TAG/velo-TAG-arm64-v8a.apk`, tag and commit, run ID, number and attempt, version code, what §7 verified, every skipped step with its reason, each device's state (installed and verified, or unverified; production or debug build), and what was cleaned up or kept.
- **Each further action needs its own request**: an install on each device, a Telegram receipt, a voice briefing, closing a tab. None follows from another, a send included.
- **Clean up your own resources only**: emulator and lock (§5), worktrees and branches per flow, the §7 directory removed unless the owner wants it kept. Never another session's worktree or the shared checkout.
- **Fold8 production install**, only on specific request and with §5's Fold8 lease, device guard, outcome and release. The wireless debugging port changes. Use `adb devices -l`, never a fixed port. If missing, report it as unverified. Do not scan or reconnect without permission (`finding-adb-port-over-tailscale`). With the verified APK in `D`, select exactly one authorized online device:

```bash
A() { env -u ADB_SERVER_SOCKET -u ANDROID_ADB_SERVER_ADDRESS adb -P 5037 "$@"; }
SERIAL=$(
  set -euo pipefail
  A devices -l | awk '$2 == "device" && /model:SM_F971N( |$)/ {s=$1; n++} END {if (n!=1) exit 1; print s}'
) && [ "$(A -s "$SERIAL" shell getprop ro.product.model | tr -d '\r')" = SM-F971N ] || { unset SERIAL; echo 'STOP: Fold8 unavailable or ambiguous' >&2; }
```

  Stop unless `SERIAL` is set and identifies the requested phone. In that same shell, inspect `A -s "$SERIAL" shell pm path io.github.yhzion.velo`. For an existing installation pull its reported `base.apk` with `A -s "$SERIAL" pull "$BASE_APK" "$D/installed.apk"`; require the §7 signer digest from `apksigner verify --print-certs "$D/installed.apk"`. On error, ambiguous state, downgrade or signature mismatch stop. Never uninstall or erase data. For a confirmed fresh install or compatible update, `A -s "$SERIAL" install -r "$D/velo-$TAG-arm64-v8a.apk"` must succeed. Check `versionCode=$CODE` and `versionName=${TAG#v}` in `A -s "$SERIAL" shell dumpsys package io.github.yhzion.velo`.
- **Telegram receipt** when asked: `telegram-attachment-delivery-receipt-guard` (confirm the recipient while the run is still going, save `TAG.verification.json`, include the release and APK links, send once). Closing the tab afterwards is a separate request. **Voice briefing** when asked: `fold8-voice-briefing`.

## 9. Recovery

Diagnose with `gh run view "$RUN_ID" --repo yhzion/velo-android --log-failed`. Coordinate one release at a time. `release.yml` now serializes **the whole app**, including Stable, Preview, Edge and reruns, with no preemption and `queue: max` (up to 100 pending runs). Neither the queue nor the runner guarantees increasing codes. Before any push or retry inspect **all pages** of `release.yml` runs and releases, including drafts. Wait for other active, waiting or queued releases. Never retry older workflow revisions lacking the guard. Require the unchanged approval, tag object, commit and channel, matching push run and attempt, original tag evidence, and proof that **every** prior attempt skipped release creation. Missing evidence stops publication.

The guard checks each channel's distributed codes, the archive floor `3000035` and public bootstrap `v2.9.18` (`3000036`). A retry keeps the original `3,000,035 + RUN_NUMBER`. It must be **strictly above the maximum across all channels**; never compare only Latest, the nearest tag or the most recent page. A stale run needs a new approved candidate/tag, not a rerun. Only after these checks, explicit retry authorization and resolution of a transient cause use `gh run rerun "$RUN_ID" --failed --repo yhzion/velo-android`.

- **Stall or defect** (`velo-android-ci-ui-test-stall-attribution`): `stall-retry.sh` (#849, #852) runs once more a class whose test failed after 60 s or more; its `::warning::` gives a count, not the class, so read the JUnit report (the first run's stays in `app/build/test-results/testDebugUnitTest-first-run`). A test that failed sooner ended the run and is a defect until its report says otherwise; no automatic retry for a defect. HISTORICAL: runs 101 (2026-12-15) and 109 (2026-12-17) failed short and passed on a plain rerun, which proves nothing about a stall.
- **Offline lint cache loss** (#1164): if signing cannot find `lint-gradle` offline, investigate concurrent cache restores before retrying on a quiet host. The fix restores only into an empty host cache. HISTORICAL (2026-12-19): run 115 took four attempts.
- **Cancelled or partially published**: inspect the run, tag and all release records, including drafts (`gh api --paginate repos/yhzion/velo-android/releases`). A complete release needs §7, not another publish. A draft or incomplete release needs owner intervention: `publish` calls `gh release create`, not repair. Never re-push the tag.
- **Duplicate tag**: compare the local tag object and peeled commit with `git ls-remote origin "refs/tags/$TAG" "refs/tags/$TAG^{}"`. Inspect the matching run (§6); stop if missing or inconsistent.
- **`main` advanced after merge**: stop, show the intervening commits and get approval for a new candidate. Do not substitute the new tip or relax §2 to ancestry. B cannot promote untested changes. For A or C prepare and review the new scope, reconciling the notes even if Git reports no conflict.
- **Runner offline** (`Waiting for a runner to pick up this job`): `gh api repos/yhzion/velo-android/actions/runners -q '.runners[] | {name, status, busy, labels: [.labels[].name]}'`; `velo-ws-release` must be `online` with `self-hosted` and `release` (its unit and registration: `docs/releasing.md`, Release runner, whose roster is a dated snapshot: discover runners with this call).

## 10. Host dependencies and traps

- **Tools**: Bash, `gh` with `api --paginate --slurp`, `git`, `jq`, `curl`, `sha256sum`, `cmp`, Python 3, `unzip`, `ANDROID_HOME=$HOME/Android/Sdk` with build-tools 36.0.0, and JDK 25. Export both SDK and JDK paths. Use `gradle --no-daemon` in worktrees. Device smoke needs `velo-family device`, `adb` and the selected device (the `velo-fold` AVD only for emulator).
- **Campaign scripts**, outside the repository: `~/yhzion/velo-campaign-629/gate.sh` and `~/yhzion/velo-campaign-629/open-issues/bin/` (`bring-main.sh`, `wait-ci.sh`, `ship.sh`, `reviews-section.sh`, `cleanup-wt.sh`). Pass absolute paths; do not assume any helper's working directory.
- **Dated facts**: every number marked HISTORICAL was measured on an earlier release. Measure again before relying on one.
- Deleting the worktree that is the session's cwd makes the bash tool reject every call (`Working directory does not exist`): work through eval `subprocess.run([...], cwd=absolute_path)`. `commit.draft(repo=…)` works on a linked worktree.

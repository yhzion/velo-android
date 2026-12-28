# Android releases

The [release workflow](../.github/workflows/release.yml) builds, signs, verifies and publishes a release when a `v*` tag is pushed to `yhzion/velo-android`, repository ID `1470994129`. It runs in no other repository: a fork, a copy under another name and the private archive (`1462789754`) skip both jobs. The first public release, v2.9.18, was built and signed locally as described [below](#first-public-apk-verify-privately-before-approval); later releases come from the workflow.

## Set up release signing

Prepare a dedicated release keystore and add four repository secrets under **Settings → Secrets and variables → Actions**. Do not use a debug key.

| Secret | Value |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | Keystore file encoded locally as Base64 |
| `RELEASE_STORE_PASSWORD` | Keystore password |
| `RELEASE_KEY_ALIAS` | Alias of the signing key |
| `RELEASE_KEY_PASSWORD` | Password for that key |

Base64 is not encryption. Do not commit the keystore or passwords or use an online encoder. Keep an encrypted offline backup of the keystore and store credentials separately. Losing the key prevents updates signed with the same certificate. Protect `main`, restrict creation of `v*` tags to release maintainers, and protect existing tags from changes and deletion.

## Verify redistribution terms

The source export and release APK include subsets of five families: JetBrains Mono 2.304, Fira Code, Iosevka, OpenMono and OpenMono Nerd. D2Coding Ligature 1.4.0, Cascadia Code and Noto Emoji remain unchanged. To check the subsets against the archives in [font provenance](../app/src/main/assets/fonts/PROVENANCE.txt), install `tools/fonts/requirements.txt` with Python 3.11 or later and run `python3 tools/fonts/subset.py --check <archive-directory>`.

Keep the OFL notices and the MIT notice for the basic Powerline symbols. OpenMono Nerd carries the Nerd Fonts icon sets, each under its own license: keep `licenses/fonts/openmono-nerd/` (the index `NERD-FONTS.md` and the sixteen license texts in its `licenses` folder) beside it. The retired Jetendard composite and its glyph notices stay out of the source tree, not merely excluded from the export, and so does every font and notice the [release verifier](../.github/scripts/verify-apk-notices.py) does not list. Do not add one to the source, the APK, or any bundled fixture; direct users to the [local font import instructions](fonts.md).

Velo uses ZXing Core for [on-device QR scanning](connect.md#qr-scanning-and-privacy). Before publishing, compare the exact signed candidate and its resolved release runtime with [NOTICE](../NOTICE) and the [Android runtime inventory](../licenses/android/RELEASE-RUNTIME.md). Verify the packaged ZXing license and copyright notices and confirm that the APK contains no Barhopper library or barcode models, and that the resolved runtime contains no ML Kit, Play services, or scanner metrics dependencies.

For program artwork, check the [offline catalog and source inventory](../tools/rex-icons/README.md#credits-and-recovery).
The release APK includes the credits in `assets/notices/NOTICE`, the terms in
`assets/notices/third-party/artwork/` and the corresponding sources under `sources/`.
The [APK verifier](../.github/scripts/verify-apk-notices.py) compares those bytes with the
tagged tree. Follow the [bundled instructions](../licenses/artwork/sources/README.txt)
to reproduce the rendered files from the archive.

## Write the changelog

[CHANGELOG.md](../CHANGELOG.md) lists what changes for users, in the [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) style: `## Unreleased` on top, then one `## X.Y.Z - YYYY-MM-DD` section per release, newest first. Under each section, group items under `### Added`, `### Changed`, `### Removed`, `### Fixed` or `### Security`, in this order; no other headings are accepted. Write each item as one `- ` line: a short, plain sentence a user understands, without internal names, links or HTML, at most 200 characters after `- `. Velo shows at most 12 items per release and cuts an item at 200 characters.

A pull request that changes `app/` or `native/` must add or change an item under `## Unreleased`, and every item under `## Unreleased` must stay within 200 characters after `- `; the [changelog check](../.github/workflows/pr-check-changelog.yml) fails otherwise. When users see no difference, such as a refactor or a test, label the pull request `skip-changelog` to skip the entry requirement; the 200-character limit still runs.

## Choose a version and tag

The first stable public release was `v2.9.18`, code `3000036`, public build number `1`. The archive's largest published code was `3000035`, confirmed by its v2.9.17 APK and published release markers (including prereleases). The workflow continues that sequence with its run number: its run 1 was the v2.9.18 tag, which it skipped, so its first release is run 2, code `3000037`. Never publish a code at or below one already distributed.

Put the intended `X.Y.Z` in the root `VERSION`, without a leading `v` or a suffix, and merge it into `main` after review. In the same pull request, prepare the changelog:

1. Rename `## Unreleased` in `CHANGELOG.md` to `## X.Y.Z - YYYY-MM-DD`, with the new version and today's date.
2. Add a new, empty `## Unreleased` section above it.
3. Run `bash .github/scripts/changelog.sh section X.Y.Z` and check the items it prints.

Those steps prepare a version's first release. For a later release of the same `X.Y.Z`, prerelease or stable:

1. Work on the `## X.Y.Z` section that exists already; make no second one.
2. Move the `## Unreleased` items to the top of their subsections, keeping their order, and make a subsection the section does not have between the subsection that comes before it and the one that comes after, in Keep a Changelog's order — Added, Changed, Removed, Fixed, Security; its sixth name, Deprecated, is the one heading the format does not accept.
3. A prerelease keeps the section's date. A stable sets the section's date to the stable's day when items move; with nothing under `## Unreleased`, the section stays as it is, its date included.
4. Leave `## Unreleased` empty.
5. Before the version's stable is published, a line may be corrected in place at the next preparation, so that the notes say what is true for a user of the last stable, in one of two ways. Rewritten where it stands: where an item of the line's own subsection under `## Unreleased` says what the line says, the two are merged into that one line, within the limit above, which stands at the top of the subsection, as in step 2; a line and an item of two subsections are not merged. Or removed, together with a subsection it leaves empty. From the stable on, the section stays as written.

The items go to the top for the prerelease and the stable alike. What's new shows at most 12 items of a release, and not in the file's order: it lists the kinds in the order Added (titled New on screen), Changed, Fixed, Removed and Security, and takes twelve items in that order, so a line's place counts inside its subsection. At `v2.32.0-edge.5` the section held thirteen items, and a line put at the bottom of its `### Fixed` would have been the fourteenth: a user who takes the stable from the last Edge would see none of the stable's own lines in What's new. At the top of its subsection, a line comes before the Edge lines of that subsection. Earlier preparations did not agree on the place; this rule sets one. Run `bash .github/scripts/changelog.sh section X.Y.Z` and read the order it prints, not only the items: the release body keeps the file's order. Run `bash .github/scripts/changelog.sh order` too: it fails when a section's `### ` subsections stand out of that order, when a subsection stands twice, when a heading the format does not accept appears, or when a section of one version stands twice. Only the order in `## 2.9.19` is excepted: it was written after v2.9.19 was published, and a section stays as written from its stable on.

The release workflow fails before signing when `CHANGELOG.md` has no `## X.Y.Z` section with at least one item, and when `bash .github/scripts/changelog.sh order` fails anywhere in the file: it reads `## Unreleased` and the older sections too, on the commit the tag points to. Pull requests merged since the preparation can have changed the file, so run `order` on the commit you are about to tag, right before you tag it. A preview or edge tag uses the section of its base version, so prepare the changelog before the first prerelease too. The base version must be greater than `2.5.3`. You can publish multiple prereleases and then a stable release with the same base version.

Use the original v2.9.17 keystore for package `io.github.yhzion.velo`. The new repository needs the [four owner-provisioned secrets](../dev/public-secrets-howto.md) before any future approved signing workflow is enabled. The initial local candidate does not use GitHub secrets. Do not sign a dirty checkout. A candidate is not approval to change visibility, tag, or publish.

| Channel | Example (`VERSION` = `2.5.4`) | GitHub Release |
| --- | --- | --- |
| Stable | `v2.5.4` | Full release, Latest |
| Preview | `v2.5.4-preview.1` | Prerelease, not Latest |
| Edge | `v2.5.4-edge.2` | Prerelease, not Latest |

Use ASCII decimals without leading zeros. Minor and patch range from 0 to 999; the prerelease number ranges from 1 to 999,999,999. Suffixes are lowercase; other suffixes and `+build` metadata are not accepted.

### Authorize one candidate

Choose the **publication flow** separately from the **test device**. A is Edge; B promotes the exact owner-confirmed tested Edge commit to stable (a new build and code, not a relabel); C prepares a new stable in its own PR. Preview needs its own explicit scope. Neither a preparation PR nor using a Fold8 instead of an emulator changes the flow. Tie smoke evidence to the tested commit, tree, APK digest, package/version/code and display ID. Device use, promotion of that specific tested build and publication of a new candidate are separate decisions.

For a preparation using `ship.sh`, integrate before review. Supply full `VELO_REVIEWED_SHA` and `VELO_BASE_SHA` and the controller's private `VELO_SHIP_RECORD` outside the worktree (schema in the ship guard). The script fast-forwards only those reviewed inputs, never merges late. Drift requires a new integration, review, checks and approval. For separate cleanup pass the full reviewed branch tip as the **third** argument to `cleanup-wt.sh`. Merge approval is not release approval.

After proving what landed, show the owner the exact destination commit, tested tree, tag, channel and final notes. For B, also identify the tested Edge tag, code and digest and confirm its commit is still the latest Edge on this base and the tip of `main`. Obtain explicit permission to publish this candidate. Keep the owner's approval as a private JSON file (mode `0600`, owned by the operator, outside the checkout): `action` = `publish`, `repository` = `yhzion/velo-android`, `channel` = `stable`, `edge` or `preview`, `tag` = the exact tag, `sha` and `tree` = full lowercase 40-hex commit and tree IDs. This is a trusted operator input, not something the workflow can infer from Git. Never derive approval from the current branch or edit it to fit another candidate.

From a clean detached worktree at the approved commit, use the [shared guard](../.github/scripts/release-guard.py) **only to start the authorized release**. Set `APPROVAL` to the absolute approval file path and the other variables to the independently reviewed candidate values. Do not pull and tag a new tip.

```bash
python3 .github/scripts/release-guard.py tag --approval "${APPROVAL:?}" \
  --sha "${SHA:?}" --tree "${TREE:?}" --channel "${CHANNEL:?}" --tag "${TAG:?}"
```

The guard checks origin, approval, checkout, `VERSION`, changelog, existing tags, releases and runs. It reads the live remote `refs/heads/main` immediately before creating the annotated tag on the explicit SHA and again before pushing only that tag object. It checks the remote object and peeled commit afterwards. These reads are not a server-side transaction: keep the tag protections in place. On drift or uncertain push outcome stop, inspect the actual refs and run, and never move, delete or re-push the tag. A changed candidate, tree, tag or channel needs fresh review, testing as applicable and owner approval. After tagging, `main` may advance normally; the tagged commit must remain in its history.

## Android version codes

The version script removes the leading `v` from the tag to produce `versionName`. The workflow uses `3,000,035 + GITHUB_RUN_NUMBER`, the public sequence; the archive used `3,000,000 + GITHUB_RUN_NUMBER`. Each repository has one increasing sequence across channels. A rerun keeps its run number and a new tag push takes the next one, so a failed release leaves a gap in the codes, never a reuse. The Android upper bound is 2,100,000,000.

`release.yml` serializes the **whole run** in one app-wide Actions concurrency group for Stable, Preview and Edge. No run preempts another. `queue: max` retains up to 100 pending runs rather than replacing the previous pending build; do not count on arrival order or unlimited capacity. Coordinate one release at a time and confirm each push got a run. A queued run or rerun can still be too old to publish.

Before `gh release create`, the guard rechecks the annotated tag object, its direct commit and declared channel, the verified APK code against the run number, and the exact push run and attempt. It reads **all pages**, including prereleases and drafts, not just Latest. Each published tag must have the right prerelease flag, one canonical code marker and complete uploaded assets (APK and checksum, plus the manifest from 2.16.1). The first public marker must agree with the bootstrap above. The candidate code must be **strictly greater than the maximum across all three channels**. A successful run without matching release evidence, unreadable or ambiguous history, a draft, an incomplete publication or any existing candidate release blocks creation. The workflow rechecks the live tag immediately before and after creation.

Never retry a complete release; verify it. Reconcile a partial or uncertain one with the owner, including any draft, even if the run failed. Only retry a transient failure of a guarded run with unchanged approval and tag, after proving every prior attempt skipped creation, the initial tag evidence is available and the code is still higher than every distributed code. Otherwise stop; an older workflow revision does not gain these checks on rerun. A stale code needs a newly approved tag, not another attempt.

The build job passes `RELEASE_VERSION_NAME` and `RELEASE_VERSION_CODE` together to both the initial build and the offline signed build. A local build without either variable uses `VERSION` and `major × 1,000,000 + minor × 1,000 + patch`.

## Verify the release

The workflow checks that the tag matches `VERSION` and points to a commit in `main`'s history, then runs native and Android unit tests. It checks that the APK is signed with the key in the secrets, then runs the [public APK verifier](../.github/scripts/verify-public-apk.sh): the original v2.9.17 signer certificate, package name, version and code, ABI and libraries, the allowed font inventory, and every packaged font and notice against the source commit. Then it checksums the final bytes. Before publishing, the workflow checks the checksum, tag object, and `main` ancestry again. The release body starts with the APK's code on its own line, for example `<!-- android-version-code: 3000042 -->`. Then comes the release's changelog section between the lines `<!-- velo-changes -->` and `<!-- /velo-changes -->`, which Velo shows before updating; `bash .github/scripts/changelog.sh body X.Y.Z CODE` prints both. GitHub's generated change notes follow. When editing the body, leave exactly one such marker unchanged and keep the block's `### ` and `- ` lines plain text. v2.9.18 and v2.9.19 were published without the block.

One class can run again there. When its test failed after running 60 s or more, which no test of the suite needs, the workstation's other work stood the test JVM still: a stall of the shared host and not a failure of the code (#849). `stall-retry.sh` then runs that class once more and says so with a warning (#852). A test that failed sooner still ends the release, and the first run's report stays in `app/build/test-results/testDebugUnitTest-first-run`.

Every release also carries `velo-update.json`: its tag, `versionCode`, APK name, the APK's SHA-256 (the one in the `.sha256` asset) and the release body's version marker and change block (`notes`). Velo's stable check reads it from `https://github.com/yhzion/velo-android/releases/latest/download/velo-update.json`, a release download that GitHub's 60-requests-an-hour API limit for one network does not count. Velo uses it only when the redirect names the same stable tag, the marker in its notes gives the same code, and its digest matches the `.sha256` asset; otherwise, and for the Preview and Edge channels, it asks the API as before. When the manifest names a newer release, the Updates page also asks the API once for every newer release's notes, and keeps the manifest's release and notes if that fails. The manifest's notes are those at publication: an edit to the release body does not reach it. Releases before this file was added have none: until the first release with it, the download answers 404 and Velo asks the API. Builds up to 2.16.0 read only the API.

Download the APK and `.sha256` file to the same directory, then run `sha256sum -c "velo-${tag}-arm64-v8a.apk.sha256"` with `tag` set to the downloaded tag. Use `apksigner verify --print-certs` to compare the APK certificate digest with the expected signing certificate. To check only the tag and version rules without a tag or signing key, run `bash .github/scripts/test-release-version.sh`. To test the changelog script, run `bash .github/scripts/test-changelog.sh`.

Run `python3 -B .github/scripts/test-release-guard.py` for the offline approval, tag, distribution and rerun checks.

Run `python3 .github/scripts/test-verify-apk-notices.py` to test the font and notice checks without Android tools or a signing key. The [scripts check](../.github/workflows/pr-check-scripts.yml) exercises the release tooling automatically on pull requests that touch `.github/scripts/`.

If a debug build uses the same package name as the release, Android will not install the release over it because the signatures differ. Record any settings you need before uninstalling the debug build; uninstalling erases its data. Subsequent releases signed with the same release key can update the installation in place.

## Release runner

Both release jobs run on `velo-ws-release`, a self-hosted runner on the yhzion workstation that runs nothing else. On 2026-12-20 the two Linux runners for pull request checks were `velo-ws` and `velo-ws-2`. Check the current roster with `gh api repos/yhzion/velo-android/actions/runners`. With one runner, a tag pushed while checks were running waited behind them (v2.29.0-edge.1 and v2.29.0 on 2026-12-06).

| Runner | Labels | Folder | User service | Jobs |
| --- | --- | --- | --- | --- |
| `velo-ws` | `self-hosted`, `Linux`, `X64` | `~/actions-runner-velo` | `actions-runner-velo.service` | `runs-on: [self-hosted, linux]`: the pull request checks |
| `velo-ws-2` | `self-hosted`, `Linux`, `X64` | `~/actions-runner-velo-2` | `actions-runner-velo-2.service` | the same |
| `velo-ws-release` | `self-hosted`, `release` | `~/actions-runner-velo-release` | `actions-runner-velo-release.service` | `runs-on: [self-hosted, release]`: `release.yml` |
| `velo-mac-1`, `velo-mac-2` | `self-hosted`, `macOS`, `ARM64`, `velo-android` | on the Mac | | none since #740: one went off during a job |

`velo-ws-release` has no `linux` label, so no check lands on it, and the `velo-ws` runners have no `release` label, so no release lands there. Both units set the same variable names, and the runner's `.env` and `.path` are copies of `velo-ws`'s. `ANDROID_HOME` differs: `velo-ws-release` uses `~/Android/Sdk-release`, an SDK holding only what `release.yml` installs, because two `sdkmanager --install` runs must not write to one SDK at the same time.

The workstation's runners share the user's home and its Gradle, Zig and Go caches. Do not give the release runner its own `HOME`.
The release Android test step takes the same exclusive `flock` on `$HOME/.local/state/velo-family/gradle.lock` as the host and PR tests. The 30-minute lock wait is within the build timeout and includes no unlocked fallback. This protects host test resources; the Actions concurrency group controls publication.

Gradle's dependency cache (`~/.gradle/caches/modules-2`) is shared the same way, so a job unpacks the cache saved on GitHub only when the host has none. Unpacked over a cache in use, the archive replaces Gradle's index files under every job running at the time. On 2026-12-19 pull request checks that started during the `v2.49.3-edge.1` run did that three times: the lint tool the run had resolved online was gone before its offline signing step, which failed with "No cached version of com.android.tools.lint:lint-gradle available for offline mode" (#1164).

Zig is shared the same way. `.github/scripts/zig-install.sh` unpacks the checked download once into `~/.local/opt/zig-x86_64-linux-<version>`, and each job puts that folder on `PATH` and sets `ZIG_LIB_DIR` to its `lib`. On 2026-12-07 two test builds of one `zig-test` job deadlocked on the shared cache's libc++ manifests (#740). Zig was unpacked anew into each run's `runner.temp`, new files on every run, which seems to be why the manifests were rewritten each time; one lib folder for every runner ended the hangs. If that folder differs from the download, the job fails instead of overwriting it: remove the folder when no job runs. A job that finds `.verified-<sha256>` of the archive in that folder skips the download and the compare: `zig-install.sh` writes the marker last, once the folder is in place and holds the archive's contents, so a job that dies before that leaves none and the next run takes the full path. The checked Gradle archive is kept once in `~/.local/opt/.toolchains` with a marker named the same way, and each job unpacks its own copy in `runner.temp` (#958). The `velo-ws` units also keep each runner's local Zig cache between runs with a systemd drop-in, `zig-cache.conf` (`ZIG_LOCAL_CACHE_DIR=%h/.cache/zig-local/<runner>`). `actions/cache` stores the dependency cache relative to the work folder, as `../../../../.gradle/caches/modules-2`, and restores it the same way. It lands in `/home/<user>/.gradle` whatever `HOME` is, and a Gradle reading another home would miss it. For the same reason, keep the work folder at `~/<runner folder>/_work`.

To register or replace it, stop the unit, then run in its folder:

```sh
systemctl --user stop actions-runner-velo-release
./config.sh remove --token "$(gh api -X POST repos/yhzion/velo-android/actions/runners/remove-token -q .token)"
./config.sh --unattended --url https://github.com/yhzion/velo-android --name velo-ws-release --work _work \
  --no-default-labels --labels release \
  --token "$(gh api -X POST repos/yhzion/velo-android/actions/runners/registration-token -q .token)"
cp ~/actions-runner-velo/.env ~/actions-runner-velo/.path .
id=$(gh api repos/yhzion/velo-android/actions/runners -q '.runners[] | select(.name == "velo-ws-release").id')
gh api -X POST "repos/yhzion/velo-android/actions/runners/$id/labels" -f 'labels[]=self-hosted'
systemctl --user start actions-runner-velo-release
```

`--no-default-labels` drops `self-hosted` too, so the last API call adds it back. To check it, run `gh api repos/yhzion/velo-android/actions/runners -q '.runners[] | {name, status, busy, labels: [.labels[].name]}'`. It should show `online` with exactly `self-hosted` and `release`. A release job that waits with "Waiting for a runner to pick up this job" means the runner is offline or its labels changed.

## First public APK: verify privately before approval

This is how v2.9.18 was built and published. Later releases come from the workflow; do not publish a local build, as its build number would collide with the workflow's run numbers.

1. On the owner's trusted workstation, use a fresh checkout of the exact reviewed commit with `VERSION` set to the approved release version. Install the toolchains documented for the archive workflow. Run the following with the original keystore path and key alias supplied locally as `keystore` and `key_alias`; `apksigner` prompts for passwords, so do not pass passwords in arguments or put them in the checkout. The signing step does not contact GitHub.

   ```bash
   set -euo pipefail
   umask 077
   commit=$(git rev-parse HEAD)
   test -z "$(git status --porcelain --untracked-files=all)"
   base=$(cat VERSION)
   tag="v$base"
   build=1
   version=$(bash .github/scripts/release-version.sh "$tag" "$base" "$build" yhzion/velo-android)
   sdk="${ANDROID_HOME:?}/build-tools/36.0.0"
   apk="velo-$tag-arm64-v8a.apk"
   out=$(mktemp -d)
   (
     unset RELEASE_STORE_FILE RELEASE_STORE_PASSWORD RELEASE_KEY_ALIAS RELEASE_KEY_PASSWORD
     export RELEASE_VERSION_NAME="${tag#v}" RELEASE_VERSION_CODE="${version##*=}"
     (cd native && zig build test)
     gradle --no-daemon --no-scan -I dev/release-runtime.init.gradle \
       :app:testDebugUnitTest :app:assembleRelease :app:printReleaseRuntime | tee "$out/build.log"
   )
   "$sdk/apksigner" sign --ks "$keystore" --ks-key-alias "$key_alias" --v4-signing-enabled false \
     --out "$out/$apk" app/build/outputs/apk/release/app-release-unsigned.apk
   bash .github/scripts/verify-public-apk.sh "$out/$apk" "$tag" "$build" "$commit"
   (cd "$out" && sha256sum "$apk" > "$apk.sha256")
   read -r digest _ < "$out/$apk.sha256"
   printf 'commit=%s\ntag=%s\nbuild=%s\ncode=%s\napk_sha256=%s\n' \
     "$commit" "$tag" "$build" "${version##*=}" "$digest" > "$out/source.txt"
   printf 'Candidate and build log: %s\n' "$out"
   ```

2. Reconcile that build's dependencies with [NOTICE](../NOTICE) and the [release runtime audit](../licenses/android/RELEASE-RUNTIME.md). Preserve its R8 mapping, native build evidence and runtime inputs with the checksum. Repeat after any source or dependency change. Do not upload the candidate to GitHub to test the feed.
3. Record the approved destination commit, tag, build number, and signed APK SHA-256 together in the owner's approval record, separate from the candidate directory. After approval, create the tag in `yhzion/velo-android` on that exact commit, not on the current default branch tip. Build from the destination checkout: the history-free import has a different commit ID from the archive. Before publishing, set `commit`, `tag`, `build`, and `approved_sha256` from the approval record, not the selected candidate directory. Set `out` to that directory. Run the following as one Bash block:

   ```bash
   set -euo pipefail
   : "${commit:?}" "${tag:?}" "${build:?}" "${out:?}" "${approved_sha256:?}"
   apk="velo-$tag-arm64-v8a.apk"
   refs=$(git ls-remote --exit-code https://github.com/yhzion/velo-android.git \
     "refs/tags/$tag" "refs/tags/$tag^{}")
   target=$(awk -v ref="refs/tags/$tag" '
     $2 == ref { direct=$1 }
     $2 == ref "^{}" { peeled=$1 }
     END { print (peeled ? peeled : direct) }
   ' <<< "$refs")
   test "$target" = "$commit"
   actual=$(sha256sum "$out/$apk")
   test "${actual%% *}" = "$approved_sha256"
   printf '%s  %s\n' "$approved_sha256" "$apk" | cmp - "$out/$apk.sha256"
   bash .github/scripts/verify-public-apk.sh "$out/$apk" "$tag" "$build" "$commit"
   ```

   If either check fails, stop. Publish only the verified `velo-$tag-arm64-v8a.apk` and `velo-$tag-arm64-v8a.apk.sha256` to the existing tag. Add exactly one `<!-- android-version-code: N -->` line with the APK's actual code to the stable release body.

## Cutover check

The archive v2.9.17 binary uses `https://api.github.com/repositories/1462789754/releases`. It accepts web links under the new name, but the numeric ID identifies the old private repository, not the new repository. Users must download the first public APK and install it over the existing app once. Do not uninstall to resolve a signature or downgrade error. The new build checks `https://api.github.com/repos/yhzion/velo-android/releases`.

After the owner authorizes cutover, use an anonymous, logged-out request (no GitHub token or cookies). Request `https://api.github.com/repos/yhzion/velo-android/releases?per_page=100&page=1` with `Accept: application/vnd.github+json`, `X-GitHub-Api-Version: 2022-11-28` and `User-Agent: Velo-Update-Check`; require HTTP 200 without redirects. Check the stable entry is non-draft/non-prerelease, its `html_url` and both exact download URLs are under `https://github.com/yhzion/velo-android/releases/`, both assets are uploaded and nonempty, and the APK digest and sole version marker match the approved APK. Download both assets anonymously and verify the downloaded bytes and original signer again. This live check cannot be done before publication.

#!/usr/bin/env bash
# No Gradle, credentials or network required.
set -euo pipefail
script=$(cd "$(dirname "$0")" && pwd)/changelog.sh
repo=$(cd "$(dirname "$0")/../.." && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
fail() { echo "$1" >&2; exit 1; }
reject() {
  if "$@" >/dev/null 2>&1; then
    fail "Unexpectedly accepted: $*"
  fi
}
expect() {
  local want=$1; shift
  local got
  got=$("$@") || fail "Failed: $*"
  [[ $got == "$want" ]] || fail "Unexpected output of $*:"$'\n'"$got"$'\n'"Expected:"$'\n'"$want"
}

export CHANGELOG=$tmp/CHANGELOG.md
cat > "$CHANGELOG" <<'EOF'
# Changelog

Intro text with a - dash.

## Unreleased

### Added
- New thing.

## 2.9.20 - 2026-12-01

Ignored prose.
### Added
- A dot on Settings tells you when an update is ready.
  continuation lines are ignored
### Fixed
- Hangul no longer looks flat in D2Coding.

## 2.9.19 - 2026-11-25

### Changed

## 2.9.1 - 2026-01-01

### Fixed
- Old fix.

## 2.9.18 - 2026-11-25

### Frobbed
- Unknown heading.

## 2.9.17 - 2026-11-01

- Item before any heading.

## 2.9.16 - 2026-10-01

### Fixed
- An <!-- html comment --> breaks the block.

## 2.9.15 - 2026-09-01
### Fixed
- First.

## 2.9.15 - 2026-09-02
### Fixed
- Duplicate.
EOF

# section: only the ### and - lines of exactly that version.
expect $'### Added\n- A dot on Settings tells you when an update is ready.\n### Fixed\n- Hangul no longer looks flat in D2Coding.' \
  bash "$script" section 2.9.20
expect $'### Added\n- New thing.' bash "$script" section Unreleased
expect $'### Fixed\n- Old fix.' bash "$script" section 2.9.1
reject bash "$script" section 2.9.2     # missing; 2.9.20 and 2.9.1 must not match by prefix
reject bash "$script" section 2.9.19    # no item
reject bash "$script" section 2.9.18    # heading outside the shared format
reject bash "$script" section 2.9.17    # item without a heading
reject bash "$script" section 2.9.16    # would break the release-body block
reject bash "$script" section 2.9.15    # duplicate section
reject bash "$script" section 2.9.20-preview.1
reject bash "$script" section 2x9x20
reject bash "$script" section
CHANGELOG=$tmp/missing.md reject bash "$script" section 2.9.20

# order: every section's ### subsections, ## Unreleased included, in this file's
# order (Added, Changed, Removed, Fixed, Security), none of it twice, no name
# section rejects, and one section of a version. Prose and non-release headings
# are skipped; the names themselves are checked like section checks them.
if out=$(CHANGELOG=$tmp/missing.md bash "$script" order 2>&1); then
  fail "Unexpectedly accepted a missing file"
fi
[[ $out == "changelog.sh: cannot read $tmp/missing.md" ]] ||
  fail "Expected the missing-file error, got:"$'\n'"$out"

# Steps 1-3 applied to a second prerelease make a version's section twice:
# names the section.
cat > "$tmp/repeat.md" <<'EOF'
# Changelog

## Unreleased

## 2.9.20 - 2026-12-02

### Added
- A feature.

## 2.9.20 - 2026-12-01

### Fixed
- A fix.
EOF
if out=$(CHANGELOG=$tmp/repeat.md bash "$script" order 2>&1); then
  fail "Unexpectedly accepted ## 2.9.20 twice"
fi
[[ $out == "changelog.sh: '## 2.9.20' stands twice" ]] ||
  fail "Expected the repeated-section error, got:"$'\n'"$out"

# ### Changed above ### Added, as a script once put it in 2.32.0: names the
# section and the subsection, whole message.
cat > "$tmp/disorder.md" <<'EOF'
# Changelog

## Unreleased

## 2.9.20 - 2026-12-01

### Changed
- A change.

### Added
- A feature.
EOF
if out=$(CHANGELOG=$tmp/disorder.md bash "$script" order 2>&1); then
  fail "Unexpectedly accepted ### Added after ### Changed"
fi
[[ $out == "changelog.sh: '### Added' under '## 2.9.20' comes after '### Changed': use Added, Changed, Removed, Fixed or Security" ]] ||
  fail "Expected the out-of-order error, got:"$'\n'"$out"

# The first prerelease renames ## Unreleased as it stands, so its order is read
# like a released section's.
cat > "$tmp/unreleased-disorder.md" <<'EOF'
# Changelog

## Unreleased

### Fixed
- A fix.

### Added
- A feature.
EOF
if out=$(CHANGELOG=$tmp/unreleased-disorder.md bash "$script" order 2>&1); then
  fail "Unexpectedly accepted ### Added after ### Fixed under ## Unreleased"
fi
[[ $out == "changelog.sh: '### Added' under '## Unreleased' comes after '### Fixed': use Added, Changed, Removed, Fixed or Security" ]] ||
  fail "Expected the Unreleased out-of-order error, got:"$'\n'"$out"

# A subsection standing twice, under a release and under ## Unreleased.
cat > "$tmp/twice.md" <<'EOF'
# Changelog

## Unreleased

## 2.9.20 - 2026-12-01

### Fixed
- A fix.

### Fixed
- Another fix.
EOF
if out=$(CHANGELOG=$tmp/twice.md bash "$script" order 2>&1); then
  fail "Unexpectedly accepted ### Fixed twice"
fi
[[ $out == "changelog.sh: '### Fixed' stands twice under '## 2.9.20'" ]] ||
  fail "Expected the twice error, got:"$'\n'"$out"

cat > "$tmp/unreleased-twice.md" <<'EOF'
# Changelog

## Unreleased

### Fixed
- A fix.

### Fixed
- Another fix.
EOF
if out=$(CHANGELOG=$tmp/unreleased-twice.md bash "$script" order 2>&1); then
  fail "Unexpectedly accepted ### Fixed twice under ## Unreleased"
fi
[[ $out == "changelog.sh: '### Fixed' stands twice under '## Unreleased'" ]] ||
  fail "Expected the Unreleased twice error, got:"$'\n'"$out"

# A name section rejects fails the way it fails there: section 2.32.0 with
# ### Deprecated between Added and Fixed.
cat > "$tmp/deprecated.md" <<'EOF'
# Changelog

## Unreleased

## 2.9.20 - 2026-12-01

### Added
- A feature.

### Deprecated
- A deprecation.

### Fixed
- A fix.
EOF
if out=$(CHANGELOG=$tmp/deprecated.md bash "$script" order 2>&1); then
  fail "Unexpectedly accepted ### Deprecated"
fi
[[ $out == "changelog.sh: '### Deprecated' under '## 2.9.20': use Added, Changed, Removed, Fixed or Security" ]] ||
  fail "Expected the unknown-name error, got:"$'\n'"$out"

# In order passes: the rank may drop between sections (Security, then Added),
# ## Unreleased is read like a released section, 2.9.19 keeps Fixed before
# Changed as written, and 2.9.17 pins the whole order the file accepts. A
# heading that is no version's, with a name section rejects under it, is skipped.
cat > "$tmp/ordered.md" <<'EOF'
# Changelog

## Unreleased

### Added
- A feature.

### Changed
- A change.

## 2.9.19 - 2026-11-25

### Fixed
- A fix.

### Changed
- A change.

## 2.9.18 - 2026-11-24

### Security
- A fix for it.

## 2.9.17 - 2026-11-23

### Added
- A feature.

### Changed
- A change.

### Removed
- A removal.

### Fixed
- A fix.

### Security
- A fix for it.

## Notes

Prose that order skips.

### Frobbed
- Unknown heading under a heading that is no version's.
EOF
CHANGELOG=$tmp/ordered.md bash "$script" order

# Wrong argument count, on a file that would otherwise pass: the usage message.
if out=$(CHANGELOG=$tmp/ordered.md bash "$script" order 2.9.20 2>&1); then
  fail "Unexpectedly accepted order with a version argument"
fi
[[ $out == 'changelog.sh: usage: changelog.sh order' ]] ||
  fail "Expected the usage error, got:"$'\n'"$out"

# body: the version-code marker, then the change block, exactly as the shared format.
expect '<!-- android-version-code: 3000038 -->
<!-- velo-changes -->
### Added
- A dot on Settings tells you when an update is ready.
### Fixed
- Hangul no longer looks flat in D2Coding.
<!-- /velo-changes -->' bash "$script" body 2.9.20 3000038
reject bash "$script" body 2.9.19 3000038
for code in '' 0 01 -1 3e6 '3000038 ' 12345678901; do
  reject bash "$script" body 2.9.20 "$code"
done
reject bash "$script" body 2.9.20

# pr-check: app/ or native/ changes need a change under ## Unreleased.
git=(git -C "$tmp/repo" -c user.name=test -c user.email=test@example.invalid -c commit.gpgsign=false)
git init -q -b main "$tmp/repo"
mkdir -p "$tmp/repo/app" "$tmp/repo/native" "$tmp/repo/docs"
printf '# Changelog\n\n## Unreleased\n\n## 1.0.0 - 2026-01-01\n\n### Added\n- First.\n' > "$tmp/repo/CHANGELOG.md"
echo a > "$tmp/repo/app/a.kt"
"${git[@]}" add -A && "${git[@]}" commit -qm base
base=$("${git[@]}" rev-parse HEAD)
commit() { "${git[@]}" add -A && "${git[@]}" commit -qm "$1" && "${git[@]}" rev-parse HEAD; }
pr_check() { (cd "$tmp/repo" && unset CHANGELOG && bash "$script" pr-check "$@"); }

echo docs > "$tmp/repo/docs/x.md"
docs_only=$(commit docs)
pr_check "$base" "$docs_only"

echo b >> "$tmp/repo/app/a.kt"
app_only=$(commit app)
reject pr_check "$base" "$app_only"

sed -i 's/^## 1.0.0/### Fixed\n- A fix.\n\n## 1.0.0/' "$tmp/repo/CHANGELOG.md"
with_entry=$(commit entry)
pr_check "$base" "$with_entry"

"${git[@]}" checkout -q -b native "$base"
echo z > "$tmp/repo/native/z.zig"
native_only=$(commit native)
reject pr_check "$base" "$native_only"

# A change below Unreleased (an old release) does not count.
sed -i 's/^- First\./- First, reworded./' "$tmp/repo/CHANGELOG.md"
old_entry=$(commit old-entry)
reject pr_check "$base" "$old_entry"

# The diff is taken from the merge base: changes that landed on main meanwhile do not count.
"${git[@]}" checkout -q main
"${git[@]}" checkout -q -b later "$base"
sed -i 's/^## 1.0.0/### Fixed\n- Landed on main.\n\n## 1.0.0/' "$tmp/repo/CHANGELOG.md"
later_main=$(commit later-main)
reject pr_check "$later_main" "$old_entry"
pr_check "$later_main" "$with_entry"

# pr-check rejects items under ## Unreleased over 200 characters (after "- "),
# naming the line and its length, while leaving released sections alone.
"${git[@]}" checkout -q -b limit "$base"
c200=$(printf 'a%.0s' {1..200})
c201="${c200}b"
c250=$(printf 'r%.0s' {1..250})
# 199 ASCII + ellipsis (U+2026, 3 UTF-8 bytes, 1 UTF-16 unit) = 200 UTF-16 units, 202 bytes.
u200="$(printf 'a%.0s' {1..199})…"
u201="${u200}b"
# 198 ASCII + emoji (U+1F600, 4 UTF-8 bytes, 2 UTF-16 units) = 200 UTF-16 units.
# 199 ASCII + emoji = 200 code points, 201 UTF-16 units (Kotlin String.length cuts it).
e200="$(printf 'a%.0s' {1..198})😀"
e201="$(printf 'a%.0s' {1..199})😀"

echo c >> "$tmp/repo/app/a.kt"
printf '# Changelog\n\n## Unreleased\n\n### Changed\n- %s\n\n## 1.0.0 - 2026-01-01\n\n### Added\n- %s\n' \
  "$c200" "$c250" > "$tmp/repo/CHANGELOG.md"
exact_200=$(commit exact-200)
pr_check "$base" "$exact_200"

printf '# Changelog\n\n## Unreleased\n\n### Changed\n- %s\n\n## 1.0.0 - 2026-01-01\n\n### Added\n- %s\n' \
  "$u200" "$c250" > "$tmp/repo/CHANGELOG.md"
utf8_200=$(commit utf8-200)
pr_check "$base" "$utf8_200"

printf '# Changelog\n\n## Unreleased\n\n### Changed\n- %s\n\n## 1.0.0 - 2026-01-01\n\n### Added\n- %s\n' \
  "$c201" "$c250" > "$tmp/repo/CHANGELOG.md"
over_201=$(commit over-201)
if out=$(pr_check "$base" "$over_201" 2>&1); then
  fail "Unexpectedly accepted 201-char Unreleased item"
fi
[[ $out == *'CHANGELOG.md:6'* && $out == *'201'* && $out == *"- $c201"* ]] ||
  fail "Expected line number, length 201, and line text in error, got:"$'\n'"$out"

printf '# Changelog\n\n## Unreleased\n\n### Changed\n- %s\n\n## 1.0.0 - 2026-01-01\n\n### Added\n- %s\n' \
  "$u201" "$c250" > "$tmp/repo/CHANGELOG.md"
utf8_201=$(commit utf8-201)
if out=$(pr_check "$base" "$utf8_201" 2>&1); then
  fail "Unexpectedly accepted 201-char UTF-8 Unreleased item"
fi
[[ $out == *'201'* ]] || fail "Expected character length 201 for UTF-8 item, got:"$'\n'"$out"

printf '# Changelog\n\n## Unreleased\n\n### Changed\n- %s\n\n## 1.0.0 - 2026-01-01\n\n### Added\n- %s\n' \
  "$e200" "$c250" > "$tmp/repo/CHANGELOG.md"
emoji_200=$(commit emoji-200)
pr_check "$base" "$emoji_200"

printf '# Changelog\n\n## Unreleased\n\n### Changed\n- %s\n\n## 1.0.0 - 2026-01-01\n\n### Added\n- %s\n' \
  "$e201" "$c250" > "$tmp/repo/CHANGELOG.md"
emoji_201=$(commit emoji-201)
if out=$(pr_check "$base" "$emoji_201" 2>&1); then
  fail "Unexpectedly accepted 201 UTF-16 unit emoji Unreleased item"
fi
[[ $out == *'CHANGELOG.md:6'* && $out == *'201'* && $out == *"- $e201"* ]] ||
  fail "Expected line number, length 201, and line text for emoji item, got:"$'\n'"$out"

# Even without app/ or native/ changes, a >200-char item under ## Unreleased fails.
"${git[@]}" checkout -q -b changelog-only "$base"
printf '# Changelog\n\n## Unreleased\n\n### Changed\n- %s\n\n## 1.0.0 - 2026-01-01\n\n### Added\n- First.\n' \
  "$c201" > "$tmp/repo/CHANGELOG.md"
changelog_only_long=$(commit changelog-only-long)
reject pr_check "$base" "$changelog_only_long"

# --skip-entry (the skip-changelog label) skips only the entry requirement, not the length limit.
pr_check --skip-entry "$base" "$app_only"
pr_check --skip-entry "$base" "$exact_200"
if out=$(pr_check --skip-entry "$base" "$over_201" 2>&1); then
  fail "Unexpectedly accepted 201-char Unreleased item with --skip-entry"
fi
[[ $out == *'CHANGELOG.md:6'* && $out == *'201'* && $out == *"- $c201"* ]] ||
  fail "Expected line number, length 201, and line text with --skip-entry, got:"$'\n'"$out"
reject pr_check --skip-entry "$base" "$changelog_only_long"
reject pr_check --skip-entry "$base"
reject pr_check --skip-entry "$base" not-a-commit

# UTF-16 counting does not depend on the host locale, and invalid UTF-8 fails loudly.
LC_ALL=C pr_check "$base" "$utf8_200"
LC_ALL=C pr_check "$base" "$emoji_200"
if out=$(LC_ALL=C pr_check "$base" "$emoji_201" 2>&1); then
  fail "Unexpectedly accepted 201 UTF-16 unit emoji item under LC_ALL=C"
fi
[[ $out == *'201'* ]] || fail "Expected length 201 under LC_ALL=C, got:"$'\n'"$out"

printf '# Changelog\n\n## Unreleased\n\n### Changed\n- \xff\n\n## 1.0.0 - 2026-01-01\n\n### Added\n- First.\n' \
  > "$tmp/repo/CHANGELOG.md"
bad_utf8=$(commit bad-utf8)
if out=$(pr_check "$base" "$bad_utf8" 2>&1); then
  fail "Unexpectedly accepted invalid UTF-8 in Unreleased item"
fi
[[ $out == *'valid UTF-8'* ]] || fail "Expected invalid UTF-8 error, got:"$'\n'"$out"

reject pr_check "$base"
reject pr_check "$base" not-a-commit

# The repository's own changelog has the released sections the shared format needs.
CHANGELOG=$repo/CHANGELOG.md bash "$script" section 2.9.19 >/dev/null
CHANGELOG=$repo/CHANGELOG.md bash "$script" section 2.9.18 >/dev/null
CHANGELOG=$repo/CHANGELOG.md bash "$script" order
grep -qx '## Unreleased' "$repo/CHANGELOG.md"
(unset CHANGELOG && bash "$script" section 2.9.19 >/dev/null)
(unset CHANGELOG && bash "$script" order)
echo 'changelog.sh: all checks passed'

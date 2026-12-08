#!/usr/bin/env bash
# Read CHANGELOG.md for the release workflow and the pull request check. No network.
#
#   changelog.sh section VERSION   the ### and - lines of "## VERSION" (X.Y.Z or Unreleased)
#   changelog.sh body VERSION CODE the head of the release body: the version-code marker and the
#                                  <!-- velo-changes --> block the app shows before updating
#   changelog.sh pr-check [--skip-entry] BASE HEAD
#                                  fail when an item under "## Unreleased" is over 200 UTF-16 code
#                                  units, or (unless --skip-entry is given) when app/ or native/
#                                  changed from the merge base of BASE and HEAD to HEAD without
#                                  changing the items under "## Unreleased"
#   changelog.sh order             fail when a section's ### subsections, ## Unreleased
#                                  included, are out of this file's order or one stands twice,
#                                  when a subsection uses a name section rejects, or when a
#                                  version's section stands twice
#
# CHANGELOG overrides the file for section, body and order; pr-check reads CHANGELOG.md from git.
set -euo pipefail
export LC_ALL=C
die() { echo "changelog.sh: $1" >&2; exit 1; }
root=$(cd "$(dirname "$0")/../.." && pwd)
changelog=${CHANGELOG:-$root/CHANGELOG.md}
# Keep in step with MAX_CHANGE_LENGTH in app/src/main/java/io/github/yhzion/velo/updates/ChangeNotes.kt.
max_item_length=200

check_version() {
  local n='(0|[1-9][0-9]{0,8})'
  [[ $1 == Unreleased || $1 =~ ^$n\.$n\.$n$ ]] || die "expected X.Y.Z or Unreleased, not '$1'"
}

# The lines under "## VERSION" or "## VERSION - date", up to the next "## " heading, from stdin.
# Exits 3 unless there is exactly one such section.
lines() {
  awk -v v="$1" '
    /^## / { n = $0; sub(/ - .*/, "", n); inside = (n == "## " v); count += inside; next }
    inside { print }
    END { if (count != 1) exit 3 }'
}

# Only the lines the app reads: "### Section" and "- item".
kept() { grep -E '^(### |- )' || true; }

section() {
  local version=$1 raw line out='' heading='' count=0
  check_version "$version"
  raw=$(lines "$version" < "$changelog") || die "expected exactly one '## $version' section in $changelog"
  while IFS= read -r line; do
    case $line in
      '### '*)
        heading=${line#'### '}
        [[ $heading =~ ^(Added|Changed|Fixed|Removed|Security)$ ]] ||
          die "'$line' under '## $version': use Added, Changed, Removed, Fixed or Security"
        ;;
      '- '*)
        [[ -n $heading ]] || die "'$line' under '## $version' comes before any ### heading"
        [[ ${line#- } == *[![:space:]]* ]] || die "empty item under '## $version'"
        count=$((count + 1))
        ;;
      *) continue ;;
    esac
    # The release body delimits the block with HTML comments.
    [[ $line != *'<!--'* && $line != *'-->'* ]] || die "'$line' under '## $version' contains an HTML comment"
    out+=$line$'\n'
  done <<< "$raw"
  (( count > 0 )) || die "no '- ' item under '## $version'"
  printf '%s' "$out"
}

# This file's order of the "### " subsections, as a rank; empty for any other
# name, which "section" rejects and "order" reports with its section.
order_rank() {
  case $1 in
    Added) echo 1 ;;
    Changed) echo 2 ;;
    Removed) echo 3 ;;
    Fixed) echo 4 ;;
    Security) echo 5 ;;
  esac
}

# Fail when a section's "### " subsections are not in this file's order or one
# stands twice, when a subsection's name is one "section" rejects, or when a
# section of one version stands twice, naming the section and the subsection.
# "## Unreleased" is read like a released section: the first prerelease renames
# it as it stands, so a fault there would reach the release body. "## 2.9.19"
# was written after v2.9.19 was published (this file did not exist at the tag),
# so no release body carried its Fixed before Changed; a published section
# stays as written, and only its order is exempt.
check_section_order() {
  local line name='' heading rank prev='' last=0 dup=' ' sections=' '
  local version_re='^(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})$'
  [[ -r $changelog ]] || die "cannot read $changelog"
  while IFS= read -r line || [[ -n $line ]]; do
    if [[ $line == '## '* ]]; then
      name=${line#'## '}
      name=${name%% - *}
      if [[ $name == Unreleased || $name =~ $version_re ]]; then
        if [[ $sections == *" $name "* ]]; then
          die "'## $name' stands twice"
        fi
        sections="$sections$name "
      fi
      prev=''
      last=0
      dup=' '
      continue
    fi
    [[ $name == Unreleased || $name =~ $version_re ]] || continue
    [[ $line == '### '* ]] || continue
    heading=${line#'### '}
    rank=$(order_rank "$heading")
    if [[ -z $rank ]]; then
      die "'$line' under '## $name': use Added, Changed, Removed, Fixed or Security"
    fi
    if [[ $dup == *" $heading "* ]]; then
      die "'$line' stands twice under '## $name'"
    fi
    dup="$dup$heading "
    if [[ $name == 2.9.19 ]]; then
      prev=$heading
      continue
    fi
    if (( last > rank )); then
      die "'$line' under '## $name' comes after '### $prev': use Added, Changed, Removed, Fixed or Security"
    fi
    last=$rank
    prev=$heading
  done < "$changelog"
}

body() {
  local version=$1 code=$2 items
  [[ $version != Unreleased ]] || die 'a release body needs a released version'
  [[ $code =~ ^[1-9][0-9]{0,9}$ ]] && (( code <= 2100000000 )) || die "'$code' is not an Android versionCode"
  items=$(section "$version")
  printf '<!-- android-version-code: %d -->\n<!-- velo-changes -->\n%s\n<!-- /velo-changes -->\n' "$code" "$items"
}

# Count UTF-16 code units, matching Kotlin's String.length (a character above U+FFFF counts 2).
utf16_length() {
  local bytes
  bytes=$(printf '%s' "$1" | iconv -f UTF-8 -t UTF-16LE | wc -c) || return 1
  printf '%d\n' "$((bytes / 2))"
}

# Fail if any "- " item under "## Unreleased" is over max_item_length UTF-16 units (after "- ").
# Released sections are not checked.
check_unreleased_lengths() {
  local lineno=0 inside=0 line heading item len bad=0 probe
  # Verify iconv encodes BMP as 1 UTF-16 unit and U+10000+ as 2, without a BOM.
  probe=$(utf16_length '…😀') && [[ $probe == 3 ]] || die 'cannot count UTF-16 code units with iconv'
  while IFS= read -r line || [[ -n $line ]]; do
    lineno=$((lineno + 1))
    if [[ $line == '## '* ]]; then
      heading=${line%% - *}
      if [[ $heading == '## Unreleased' ]]; then
        inside=1
      else
        inside=0
      fi
      continue
    fi
    (( inside )) || continue
    [[ $line == '- '* ]] || continue
    item=${line#'- '}
    len=$(utf16_length "$item") || die "CHANGELOG.md:$lineno is not valid UTF-8"
    if (( len > max_item_length )); then
      if (( bad == 0 )); then
        echo "Items under \"## Unreleased\" in CHANGELOG.md must be at most $max_item_length characters (after \"- \"):" >&2
      fi
      printf '  CHANGELOG.md:%d (%d characters): %s\n' "$lineno" "$len" "$line" >&2
      bad=1
    fi
  done
  if (( bad )); then
    echo "Shorten each item so Velo does not cut it off in What's new. See docs/releasing.md." >&2
    exit 1
  fi
}

pr_check() {
  local skip_entry=0
  if [[ ${1:-} == --skip-entry ]]; then
    skip_entry=1
    shift
  fi
  (( $# == 2 )) || die 'usage: changelog.sh pr-check [--skip-entry] BASE HEAD'
  local base=$1 head=$2 merge_base changed before after
  git rev-parse --verify --quiet "$head^{commit}" >/dev/null || die "'$head' is not a commit"
  merge_base=$(git merge-base "$base" "$head") || die "no merge base of '$base' and '$head'"
  { git show "$head:CHANGELOG.md" 2>/dev/null || true; } | check_unreleased_lengths
  if (( skip_entry )); then
    echo 'skip-changelog set: skipping the changelog entry requirement.'
    return
  fi
  changed=$(git diff --name-only "$merge_base" "$head" -- app native)
  if [[ -z $changed ]]; then
    echo 'No changes under app/ or native/: no changelog entry needed.'
    return
  fi
  unreleased() { { git show "$1:CHANGELOG.md" 2>/dev/null || true; } | { lines Unreleased || true; } | kept; }
  before=$(unreleased "$merge_base")
  after=$(unreleased "$head")
  if [[ $before == "$after" ]]; then
    {
      echo 'This change touches app/ or native/ but adds nothing under "## Unreleased" in CHANGELOG.md:'
      sed 's/^/  /' <<< "$changed" | head -n 20
      echo 'Add a short, user-facing "- " item under ### Added, Changed, Removed, Fixed or Security, in this order.'
      echo 'If users see no difference, label the pull request skip-changelog. See docs/releasing.md.'
    } >&2
    exit 1
  fi
  echo 'CHANGELOG.md has a new "## Unreleased" entry.'
}

case ${1:-} in
  section) (( $# == 2 )) || die 'usage: changelog.sh section VERSION'; section "$2" ;;
  body) (( $# == 3 )) || die 'usage: changelog.sh body VERSION CODE'; body "$2" "$3" ;;
  order) (( $# == 1 )) || die 'usage: changelog.sh order'; check_section_order ;;
  pr-check) shift; pr_check "$@" ;;
  *) die 'usage: changelog.sh section VERSION | body VERSION CODE | order | pr-check [--skip-entry] BASE HEAD' ;;
esac

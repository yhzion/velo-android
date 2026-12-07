#!/usr/bin/env bash
# Self-test for zig-install.sh with a small archive in place of Zig's. No zig required.
set -euo pipefail
script=$(cd "$(dirname "$0")" && pwd)/zig-install.sh
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

mkdir -p "$work/src/zig-fake/lib/std"
printf 'zig\n' >"$work/src/zig-fake/zig"
chmod 755 "$work/src/zig-fake/zig"
printf 'std\n' >"$work/src/zig-fake/lib/std/std.zig"
tar -cJf "$work/zig.tar.xz" -C "$work/src" zig-fake
prefix=$work/opt
std=$prefix/zig-fake/lib/std/std.zig

fail() {
  echo "FAIL $1"
  exit 1
}
# The work folders the script leaves in the prefix: none, on success or failure.
leftovers() { find "$prefix" -mindepth 1 -maxdepth 1 -name '.zig-install.*' | wc -l; }
# Runs the script and keeps its status, what it prints and what it says.
install() {
  set +e
  bash "$script" "$1" "$prefix" >"$work/out" 2>"$work/err"
  status=$?
  set -e
}

install "$work/zig.tar.xz"
[[ $status == 0 && $(cat "$work/out") == "$prefix/zig-fake" ]] || fail "a first install prints the folder: $status $(cat "$work/out")"
[[ $(cat "$std") == std && $(cat "$prefix/zig-fake/zig") == zig ]] || fail "a first install unpacks the archive"
[[ $(leftovers) == 0 ]] || fail "a first install leaves a work folder"
echo "ok a first install"

# The folder in place is not unpacked again: its files keep their inode and time.
touch -d @1000000000 "$std"
inode=$(stat -c %i "$std")
install "$work/zig.tar.xz"
[[ $status == 0 && $(cat "$work/out") == "$prefix/zig-fake" ]] || fail "a second install prints the folder: $status $(cat "$work/out")"
[[ $(stat -c %i "$std") == "$inode" && $(stat -c %Y "$std") == 1000000000 ]] || fail "a second install unpacked the folder again"
diff <(cd "$prefix/zig-fake" && find . | sort) <(cd "$work/src/zig-fake" && find . | sort) >/dev/null ||
  fail "a second install changed what the folder holds"
[[ $(leftovers) == 0 ]] || fail "a second install leaves a work folder"
echo "ok the folder in place is kept as it is"

printf 'other\n' >"$std"
install "$work/zig.tar.xz"
[[ $status != 0 && ! -s $work/out ]] || fail "a changed file should fail the install and print no folder: $status"
[[ $(cat "$std") == other ]] || fail "a changed file was overwritten"
grep -q '::error::' "$work/err" || fail "a changed file fails without saying why"
[[ $(leftovers) == 0 ]] || fail "a failed install leaves a work folder"
echo "ok a folder with a changed file is neither used nor overwritten"

printf 'std\n' >"$std"
printf 'extra\n' >"$prefix/zig-fake/lib/extra.zig"
install "$work/zig.tar.xz"
[[ $status != 0 && ! -s $work/out ]] || fail "an extra file should fail the install: $status"
[[ -f $prefix/zig-fake/lib/extra.zig ]] || fail "an extra file was removed"
echo "ok a folder with an extra file is neither used nor overwritten"

rm "$prefix/zig-fake/lib/extra.zig"
chmod a-x "$prefix/zig-fake/zig"
install "$work/zig.tar.xz"
[[ $status != 0 && ! -s $work/out ]] || fail "a zig that is no longer executable should fail the install: $status"
[[ ! -x $prefix/zig-fake/zig ]] || fail "a zig that is no longer executable was changed"
echo "ok a folder whose zig is not executable is neither used nor changed"

chmod a+x "$prefix/zig-fake/zig"
rm "$std"
install "$work/zig.tar.xz"
[[ $status != 0 && ! -s $work/out ]] || fail "a missing file should fail the install: $status"
echo "ok a folder with a missing file is not used"

# An empty folder in place is replaced by the archive's.
rm -r "$prefix/zig-fake"
mkdir "$prefix/zig-fake"
install "$work/zig.tar.xz"
[[ $status == 0 && $(cat "$work/out") == "$prefix/zig-fake" ]] || fail "an empty folder in place should take the archive: $status"
[[ $(cat "$std") == std && -x $prefix/zig-fake/zig ]] || fail "an empty folder in place does not hold the archive's files"
echo "ok an empty folder in place takes the archive's files"

# An archive with two top entries is not a Zig release.
mkdir -p "$work/two/a" "$work/two/b"
tar -cJf "$work/two.tar.xz" -C "$work/two" a b
install "$work/two.tar.xz"
[[ $status != 0 && ! -s $work/out ]] || fail "an archive with two top folders should fail: $status"
[[ ! -e $prefix/a && ! -e $prefix/b ]] || fail "an archive with two top folders was unpacked into the prefix"
[[ $(leftovers) == 0 ]] || fail "a refused archive leaves a work folder"
echo "ok an archive with two top folders is refused"

# Two jobs at once with no folder in place: one puts its copy there, the other finds it the same.
rm -rf "$prefix"
bash "$script" "$work/zig.tar.xz" "$prefix" >"$work/a" 2>"$work/a.err" &
first=$!
bash "$script" "$work/zig.tar.xz" "$prefix" >"$work/b" 2>"$work/b.err" &
second=$!
wait "$first" || fail "the first of two installs at once failed: $(cat "$work/a.err")"
wait "$second" || fail "the second of two installs at once failed: $(cat "$work/b.err")"
[[ $(cat "$work/a") == "$prefix/zig-fake" && $(cat "$work/b") == "$prefix/zig-fake" ]] || fail "two installs at once print different folders"
[[ $(cat "$std") == std && $(leftovers) == 0 ]] || fail "two installs at once leave a broken folder or a work folder"
echo "ok two installs at once"

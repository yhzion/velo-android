#!/usr/bin/env bash
# Unpacks a checked Zig archive once into a folder that every run and every runner of this host
# shares, and prints that folder. A folder that is there already is used as it is, but only when
# it holds exactly what the archive holds.
#
# Zig keeps the libc++ and libc++abi it compiles in the global cache (~/.cache/zig), which every
# runner of the user shares. Their manifests record each source file of the lib folder with its
# size, inode and time. On 2026-12-07 the two test builds of one zig-test job locked those
# manifests in opposite orders and hung until the job's 30-minute limit (#740). Zig was unpacked
# anew into each run's runner.temp, new files on every run, which seems to be why the manifests
# were rewritten each time; one lib folder for every runner (a systemd drop-in then) ended the
# hangs. The workflows put the folder this prints on PATH and set ZIG_LIB_DIR to its lib folder.
#
# Usage: zig-install.sh <archive> <prefix>
# Check the archive first (sha256sum -c). Its one top folder lands in <prefix>. A folder in
# <prefix> that differs is never overwritten, since another job may be using it: remove it when
# no job runs, and the next run unpacks it again.
set -euo pipefail

if (($# != 2)); then
  echo "usage: $0 <archive> <prefix>" >&2
  exit 2
fi
archive=$1
prefix=$2

mkdir -p "$prefix"
# Unpacked beside the folder, on its file system, so that putting it in place is one rename.
work=$(mktemp -d "$prefix/.zig-install.XXXXXX")
trap 'rm -rf "$work"' EXIT
tar -xf "$archive" -C "$work"
mapfile -t tops < <(find "$work" -mindepth 1 -maxdepth 1)
if ((${#tops[@]} != 1)) || [[ ! -d ${tops[0]} ]]; then
  echo "::error::$archive should hold one top folder" >&2
  exit 1
fi
top=${tops[0]}
zig=$prefix/$(basename "$top")

# Whether folder $2 holds what folder $1 holds: the same names, each of the same type and mode
# (zig must stay executable), and the same bytes.
same() {
  diff <(cd "$1" && find . -printf '%M %p\n' | LC_ALL=C sort) <(cd "$2" && find . -printf '%M %p\n' | LC_ALL=C sort) >&2 &&
    diff -rq --no-dereference "$1" "$2" >&2
}

# mv -T renames the folder, and fails when one is there already, put there by an earlier run or
# by another job a moment ago. That one is compared with what the archive holds. An empty folder
# there is replaced, which leaves the archive's files in it: no job can be using an empty one.
if ! mv -T "$top" "$zig" 2>/dev/null; then
  if ! same "$top" "$zig"; then
    echo "::error::$zig is not what $archive holds. Remove it when no job uses it, and run the job again." >&2
    exit 1
  fi
fi
echo "$zig"

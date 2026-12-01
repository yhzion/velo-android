#!/usr/bin/env bash
# Builds libtailscale.so (tsnet as a C library) for one Android ABI.
#
#   native/tailscale/build.sh <abi> <out-dir>      abi: arm64-v8a | x86_64
#
# Run by the Gradle tasks tailscale_<abi>. The libtailscale commit and every Go module
# are pinned by go.mod/go.sum next to this script; the Go toolchain by go.mod's `go` line
# (GOTOOLCHAIN=auto fetches at least that version when the installed Go is older). After
# the first run filled the module cache, the build needs no network.
# Android NDK: ANDROID_NDK_HOME, else the newest under ANDROID_HOME/ndk.
set -euo pipefail

abi=${1:?abi}
out=${2:?out dir}
here=$(cd "$(dirname "$0")" && pwd)

case $abi in
arm64-v8a) goarch=arm64 clang=aarch64-linux-android30-clang ;;
x86_64) goarch=amd64 clang=x86_64-linux-android30-clang ;;
*) echo "unsupported ABI $abi" >&2; exit 2 ;;
esac

ndk=${ANDROID_NDK_HOME:-}
if [[ -z $ndk ]]; then
	sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
	ndk=$(ls -d "$sdk"/ndk/*/ 2>/dev/null | sort -V | tail -1)
fi
cc=${ndk%/}/toolchains/llvm/prebuilt/linux-x86_64/bin/$clang
[[ -x $cc ]] || { echo "Android NDK clang not found: $cc" >&2; exit 1; }

cd "$here"
export GOTOOLCHAIN=auto GOFLAGS=-mod=readonly CGO_ENABLED=1 GOOS=android GOARCH=$goarch CC=$cc
# libtailscale's sources (pinned commit, from the module cache) plus android.go and ssh.go
# (what an Android app needs besides) make one package, built in a scratch copy: `go build
# -overlay` cannot add files to a package under GOMODCACHE. ssh.go's packages rexssh/ and
# sshexport/ come along as subdirectories, so velo/tailscale/... resolves there.
pkg_dir=$(go list -f '{{.Dir}}' github.com/tailscale/libtailscale)
src=$(mktemp -d)
trap 'rm -rf "$src"' EXIT
cp "$pkg_dir"/tailscale.go "$pkg_dir"/fd_linux.go "$pkg_dir"/fd_other.go "$pkg_dir"/tailscale.c "$pkg_dir"/tailscale.h "$src"/
cp "$here"/go.mod "$here"/go.sum "$here"/android.go "$here"/ssh.go "$src"/
cp -R "$here"/rexssh "$here"/sshexport "$src"/
chmod -R u+w "$src"

mkdir -p "$out"
cd "$src"
# What the app's node leaves out, by tailscale.com's ts_omit_* build tags: the features it never
# runs (the SSH server, the web client, Taildrop, Drive, app connectors, ktail, the client
# updater, as the app updates itself) and the packages of the CLI and of other platforms. Kept:
# what the node dials with and what it is diagnosed with (netstack, dns, portmapper, health,
# logtail). ts_omit_serve and ts_omit_acme do not compile at the pinned commit: tsnet.go
# references SetServeConfig and GetCertificate. The set was measured at 27 tags for -133,312 B.
omit=ts_omit_ssh,ts_omit_webclient,ts_omit_taildrop,ts_omit_drive,ts_omit_aws,ts_omit_gro,ts_omit_appconnectors,ts_omit_ktail,ts_omit_clientupdate,ts_omit_completion,ts_omit_completion_scripts,ts_omit_doctor,ts_omit_capture,ts_omit_cliconndiag,ts_omit_colorable,ts_omit_cloud,ts_omit_kube,ts_omit_bird,ts_omit_iptables,ts_omit_dbus,ts_omit_desktop_sessions,ts_omit_favorites,ts_omit_flashappliance,ts_omit_hujsonconf,ts_omit_debugeventbus,ts_omit_debugportmapper,ts_omit_androidbin
# A soname so the loader recognises the library loaded by name with dlopen; 16 KB
# pages (Android 15+) are Go's default alignment on these targets.
go build -buildmode=c-shared -trimpath -buildvcs=false -tags="$omit" \
	-ldflags='-s -w -extldflags=-Wl,-soname,libtailscale.so' -o "$out/libtailscale.so" .
# The header is not needed by the app (native/src/sys/tailnet.zig declares the functions).
rm -f "$out/libtailscale.h"

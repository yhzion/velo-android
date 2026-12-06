//! The ports an address that names none is tried on, and how long trying them may take.
//! The one definition, for the core (`Reach.zig`) and for the app's tailnet discovery
//! (`TailnetNative.candidatePorts`).
const std = @import("std");
const Kind = @import("Endpoint.zig").Kind;

/// 443 first, as for any web server; then 7297, where Tailscale Serve publishes a Rex server
/// by default (the Nix flake's port). The Rex CLI has tried both since 0.1.0-623b2d1.
const https = [_]u16{ 443, 7297 };
const http = [_]u16{80};
const ssh = [_]u16{22};

/// The most ports a locator is tried on.
pub const max = https.len;

/// How long an address that names no port may take to reach one of them, all tries together
/// (`Reach.zig`): one dial through the tailnet node, which was the whole wait for a host
/// that is off.
pub const timeout_ms: u32 = 10_000;

/// The ports a locator of `kind` is tried on when it names none, first to last. None for a
/// Unix socket path: it is tried once, on its path.
pub fn candidates(kind: Kind) []const u16 {
    return switch (kind) {
        .https => &https,
        .http => &http,
        .ssh => &ssh,
        .unix => &.{},
    };
}

/// The port a locator of `kind` names when it names none: its first candidate, and the one
/// left out of an address again (`Endpoint.hostHeader`). 0 for a Unix socket path.
pub fn primary(kind: Kind) u16 {
    const list = candidates(kind);
    return if (list.len == 0) 0 else list[0];
}

/// `candidates` of the kind a locator spells with the scheme `scheme` (`https`, `http`,
/// `ssh`, in any case); none for any other scheme.
pub fn ofScheme(scheme: []const u8) []const u16 {
    if (std.ascii.eqlIgnoreCase(scheme, "https")) return &https;
    if (std.ascii.eqlIgnoreCase(scheme, "http")) return &http;
    if (std.ascii.eqlIgnoreCase(scheme, "ssh")) return &ssh;
    return &.{};
}

test "candidates: an address without a port is tried on 443, then 7297" {
    try std.testing.expectEqualSlices(u16, &.{ 443, 7297 }, candidates(.https));
    try std.testing.expectEqualSlices(u16, &.{80}, candidates(.http));
    try std.testing.expectEqualSlices(u16, &.{22}, candidates(.ssh));
    // A socket path has no port.
    try std.testing.expectEqualSlices(u16, &.{}, candidates(.unix));
}

test "candidates: the port an address names without one is the first tried" {
    try std.testing.expectEqual(@as(u16, 443), primary(.https));
    try std.testing.expectEqual(@as(u16, 80), primary(.http));
    try std.testing.expectEqual(@as(u16, 22), primary(.ssh));
    try std.testing.expectEqual(@as(u16, 0), primary(.unix));
}

test "candidates: by the scheme a locator spells" {
    try std.testing.expectEqualSlices(u16, &.{ 443, 7297 }, ofScheme("https"));
    try std.testing.expectEqualSlices(u16, &.{ 443, 7297 }, ofScheme("HTTPS"));
    try std.testing.expectEqualSlices(u16, &.{80}, ofScheme("http"));
    try std.testing.expectEqualSlices(u16, &.{22}, ofScheme("ssh"));
    try std.testing.expectEqualSlices(u16, &.{}, ofScheme("ftp"));
    try std.testing.expectEqualSlices(u16, &.{}, ofScheme(""));
    // A host is not a scheme.
    try std.testing.expectEqualSlices(u16, &.{}, ofScheme("rex.example.ts.net"));
}

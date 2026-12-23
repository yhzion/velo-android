//! What a QR code scanned on the pairing screens holds (#659): the address of a Rex server, or one
//! of the two other codes Rex shows, which Velo refuses with a sentence of its own. Pure, std only.
//!
//! - An address: an `https://` locator that `Endpoint.parse` accepts, the code of
//!   `rex server tailscale pair`. Only https is taken from a code; a typed address may be more.
//! - A pairing link: `rex://pair?a=…&n=…&t=…`, the code Rex for Mac's "Pair from Another Device"
//!   shows (`server.pairing.open`: a one-time token for five minutes). Velo cannot pair with it.
//! - An install link: an App Store page (`apps.apple.com`, `itunes.apple.com`), as Rex's App Store
//!   code. No Rex server is ever there.
//!
//! Like `Endpoint.parse`, a code is read without the spaces, tabs and line breaks around it, and
//! its scheme and host in any letter case.
const std = @import("std");
const Endpoint = @import("Endpoint.zig");

pub const Kind = enum { other, address, install, pairing };

const blank = " \t\r\n";
const install_hosts = [_][]const u8{ "apps.apple.com", "itunes.apple.com" };

/// What one scanned code holds.
pub fn kind(code: []const u8) Kind {
    const text = std.mem.trim(u8, code, blank);
    const at = std.mem.find(u8, text, "://") orelse return .other;
    const scheme = text[0..at];
    const rest = text[at + 3 ..];
    // The host, without a user, a port, and what follows it.
    var host = rest[0 .. std.mem.findAny(u8, rest, "/?#") orelse rest.len];
    if (std.mem.findScalarLast(u8, host, '@')) |user| host = host[user + 1 ..];
    if (std.mem.findScalar(u8, host, ':')) |port| host = host[0..port];

    if (std.ascii.eqlIgnoreCase(scheme, "rex") and std.ascii.eqlIgnoreCase(host, "pair")) return .pairing;
    const web = std.ascii.eqlIgnoreCase(scheme, "https") or std.ascii.eqlIgnoreCase(scheme, "http");
    // A name may end in the root's dot (`apps.apple.com.`): the same host, so the same install link.
    const name_host = if (std.mem.endsWith(u8, host, ".")) host[0 .. host.len - 1] else host;
    if (web) for (install_hosts) |name| if (std.ascii.eqlIgnoreCase(name_host, name)) return .install;
    const endpoint = Endpoint.parse(text) catch return .other;
    return if (endpoint.kind == .https) .address else .other;
}

/// What one camera frame's codes come to: the first address among them, else the pairing link's
/// refusal, else the install link's, else the plain refusal of a code that holds no address.
pub const Pick = union(enum) {
    address: usize,
    refused: Kind,
};

pub fn pick(codes: []const []const u8) Pick {
    var refused: Kind = .other;
    for (codes, 0..) |code, at| switch (kind(code)) {
        .address => return .{ .address = at },
        .pairing => refused = .pairing,
        .install => if (refused == .other) {
            refused = .install;
        },
        .other => {},
    };
    return .{ .refused = refused };
}

/// [Pick] as it crosses JNI (`qrCodes` in jni.zig, `QrRefusal` in Kotlin's RemoteAddressInput.kt):
/// the address's index, or one of these below 0.
pub const wire = struct {
    pub const other: i32 = -1;
    pub const install: i32 = -2;
    pub const pairing: i32 = -3;

    pub fn code(p: Pick) i32 {
        return switch (p) {
            .address => |at| @intCast(at),
            .refused => |k| switch (k) {
                .install => install,
                .pairing => pairing,
                .other, .address => other,
            },
        };
    }
};

const testing = std.testing;

/// A pairing link as Rex 1.0.1 and 1.0.2-preview.1 write it (their own example, with a made-up token).
const pairing_link = "rex://pair?a=rxAQEgNyZXgtcmVsYXktYS5leGFtcGxlLmNvbTo0NDM&n=studio&t=Xq3vR8pL2mN0aB7cD4eF";
/// Rex's page on the App Store.
const app_store = "https://apps.apple.com/kr/app/rex-by-superlogical/id6813649254";

test "a pairing link is told from an address" {
    try testing.expectEqual(Kind.pairing, kind(pairing_link));
    try testing.expectEqual(Kind.pairing, kind("  REX://PAIR?a=x&n=studio&t=y\r\n"));
    try testing.expectEqual(Kind.pairing, kind("rex://pair"));
    try testing.expectEqual(Kind.pairing, kind("rex://Pair/?t=y"));
    // Other Rex links are no pairing link; neither is a server's own /pair path.
    try testing.expectEqual(Kind.other, kind("rex://settings"));
    try testing.expectEqual(Kind.other, kind("rex://pairing?t=y"));
    try testing.expectEqual(Kind.address, kind("https://studio.tailnet.example/pair?t=y"));
}

test "an App Store link is an install link, whatever its page" {
    try testing.expectEqual(Kind.install, kind(app_store));
    try testing.expectEqual(Kind.install, kind("https://apps.apple.com/app/id6813649254"));
    try testing.expectEqual(Kind.install, kind(" HTTPS://Apps.Apple.COM/us/app/rex/id6813649254?uo=4 "));
    try testing.expectEqual(Kind.install, kind("https://itunes.apple.com/app/id6813649254"));
    try testing.expectEqual(Kind.install, kind("http://apps.apple.com/app/id6813649254"));
    try testing.expectEqual(Kind.install, kind("https://apps.apple.com:443"));
    // Only those hosts: another Apple page, or a name that merely contains one, may be a server.
    try testing.expectEqual(Kind.address, kind("https://apple.com"));
    try testing.expectEqual(Kind.address, kind("https://apps.apple.com.example"));
}

test "an App Store host ending in the root's dot, or in capitals, is still an install link" {
    try testing.expectEqual(Kind.install, kind("https://apps.apple.com./app/id6813649254"));
    try testing.expectEqual(Kind.install, kind("https://itunes.apple.com./app/id6813649254"));
    try testing.expectEqual(Kind.install, kind("https://APPS.apple.com./app/id6813649254"));
    try testing.expectEqual(Kind.install, kind("https://ITUNES.APPLE.COM/app/id6813649254"));
    try testing.expectEqual(Kind.install, kind("https://apps.apple.com.:443/app/id6813649254"));
    // A name that ends in the root's dot but is another host may still be a server.
    try testing.expectEqual(Kind.address, kind("https://apps.apple.com.example./app"));
}

test "the code of rex server tailscale pair is an address" {
    try testing.expectEqual(Kind.address, kind("https://studio.tailnet-1234.ts.net"));
    try testing.expectEqual(Kind.address, kind(" HTTPS://STUDIO.tailnet-1234.ts.net:443/ \n"));
    try testing.expectEqual(Kind.address, kind("https://100.64.0.7:8443"));
    try testing.expectEqual(Kind.address, kind("https://[fd7a:115c::7]"));
}

test "other text is neither" {
    for ([_][]const u8{
        "",                "   ",             "Just some text", "studio.tailnet.example",
        "http://studio",   "ssh://me@studio", "/tmp/rex.sock",  "unix:///tmp/rex.sock",
        "https://me:pw@h", "https://",        "https://host:0", "itms-apps://apps.apple.com/app/id1",
    }) |code| try testing.expectEqual(Kind.other, kind(code));
}

test "an address in the frame wins, then a pairing link, then an install link" {
    try testing.expectEqual(Pick{ .address = 2 }, pick(&.{ pairing_link, app_store, "https://studio.example", "https://second.example" }));
    try testing.expectEqual(Pick{ .refused = .pairing }, pick(&.{ app_store, pairing_link }));
    try testing.expectEqual(Pick{ .refused = .pairing }, pick(&.{ pairing_link, app_store }));
    try testing.expectEqual(Pick{ .refused = .install }, pick(&.{ "Just some text", app_store, "ftp://h" }));
    try testing.expectEqual(Pick{ .refused = .other }, pick(&.{ "Just some text", "http://h" }));
    try testing.expectEqual(Pick{ .refused = .other }, pick(&.{}));
}

/// The frames the JVM tests' stand-in answers for `qrCodes` (`QrCodesTable` in app/src/test,
/// fidelity/), read from this file, one row to a line in this shape, and nothing else; the test
/// below checks each against [pick]. So a stand-in cannot answer what the rule does not. The codes
/// hold no `"`, and no `\` but in `\r` and `\n`.
const stand_in = struct {
    const frames = [_]struct { codes: []const []const u8, pick: i32 }{
        .{ .codes = &.{"https://apps.apple.com/kr/app/rex-by-superlogical/id6813649254"}, .pick = -2 },
        .{ .codes = &.{"https://itunes.apple.com/app/id6813649254"}, .pick = -2 },
        .{ .codes = &.{"rex://pair?a=rxAQEgNyZXgtcmVsYXktYS5leGFtcGxlLmNvbTo0NDM&n=studio&t=Xq3vR8pL2mN0aB7cD4eF"}, .pick = -3 },
        .{ .codes = &.{"rex://pair"}, .pick = -3 },
        .{ .codes = &.{"rex://pair?a=x&n=studio&t=y"}, .pick = -3 },
        .{ .codes = &.{"REX://PAIR?a=x&n=studio&t=y"}, .pick = -3 },
        .{ .codes = &.{"rex://Pair/?t=y"}, .pick = -3 },
        .{ .codes = &.{"rex://pair/x?t=y"}, .pick = -3 },
        .{ .codes = &.{"rex://pair#t=y"}, .pick = -3 },
        .{ .codes = &.{"rex://user@pair?t=y"}, .pick = -3 },
        .{ .codes = &.{"rex://pair:443/?t=y"}, .pick = -3 },
        .{ .codes = &.{"  REX://PAIR?a=x&n=studio&t=y\r\n"}, .pick = -3 },
        .{ .codes = &.{"rex://pairing?t=y"}, .pick = -1 },
        .{ .codes = &.{"rex://x/pair?t=y"}, .pick = -1 },
        .{ .codes = &.{"rex:pair?t=y"}, .pick = -1 },
        .{ .codes = &.{"rex://unknown/path"}, .pick = -1 },
        .{ .codes = &.{" rex://unknown/path"}, .pick = -1 },
        .{ .codes = &.{"rex://tab"}, .pick = -1 },
        .{ .codes = &.{"rex://session/bad"}, .pick = -1 },
        .{ .codes = &.{ "https://apps.apple.com/kr/app/rex-by-superlogical/id6813649254", "rex://pair?a=x&n=studio&t=y" }, .pick = -3 },
        .{ .codes = &.{ "Just some text", "https://apps.apple.com/kr/app/rex-by-superlogical/id6813649254" }, .pick = -2 },
        .{ .codes = &.{ "rex://pair?a=x&n=studio&t=y", "https://apps.apple.com/app/id6813649254", "https://studio.tailnet-1234.ts.net" }, .pick = 2 },
        .{ .codes = &.{"https://studio.tailnet-1234.ts.net"}, .pick = 0 },
        .{ .codes = &.{"https://workstation.tailnet.example"}, .pick = 0 },
        .{ .codes = &.{" HTTPS://Workstation.Tailnet.Example/pair?x=1#top "}, .pick = 0 },
        .{ .codes = &.{"https://workstation.example.net:8443"}, .pick = 0 },
        .{ .codes = &.{"https://new.example.net:443/"}, .pick = 0 },
        .{ .codes = &.{ "Just some text", "https://FIRST.example.net:443/pair", "https://second.example.net" }, .pick = 1 },
        .{ .codes = &.{ "Just some text", "new.example.net:443/" }, .pick = -1 },
        .{ .codes = &.{"https://fixture.example.ts.net"}, .pick = 0 },
        .{ .codes = &.{ "workstation.example", "https://workstation.example" }, .pick = 1 },
        .{ .codes = &.{ "https://workstation.example", "workstation.example" }, .pick = 0 },
        .{ .codes = &.{"workstation.example"}, .pick = -1 },
        .{ .codes = &.{"http://127.0.0.1:7890"}, .pick = -1 },
        .{ .codes = &.{"/tmp/rex.sock"}, .pick = -1 },
        .{ .codes = &.{"https://me:pw@h"}, .pick = -1 },
        .{ .codes = &.{"ssh://alice@studio.example"}, .pick = -1 },
        .{ .codes = &.{"https://host.example.net:"}, .pick = -1 },
        .{ .codes = &.{"https://host.example.net:abc"}, .pick = -1 },
        .{ .codes = &.{"https://host.example.net:0"}, .pick = -1 },
        .{ .codes = &.{"https://host.example.net:65536"}, .pick = -1 },
        .{ .codes = &.{"ftp://host.example.net"}, .pick = -1 },
        .{ .codes = &.{"ssh://host.example.net"}, .pick = -1 },
        .{ .codes = &.{"https://-user@host.example.net"}, .pick = -1 },
        .{ .codes = &.{"https:///host.example.net"}, .pick = -1 },
        .{ .codes = &.{"host example"}, .pick = -1 },
        .{ .codes = &.{"unix://tmp/rex.sock"}, .pick = -1 },
        .{ .codes = &.{"https://[2001:db8::1"}, .pick = -1 },
    };
};

test "the JVM tests' stand-in answers as the rule does" {
    for (stand_in.frames) |row| try testing.expectEqual(row.pick, wire.code(pick(row.codes)));
}

//! Whether a remote's address is on the phone's own local network (#716). Pure, std only.
//!
//! Android 17 stops an app's traffic to the phone's own local network until the person allows it
//! (`ACCESS_LOCAL_NETWORK`), and a TCP connection that waits for the leave only times out. So the
//! app asks before it dials such a remote, and says on the remote why it does not connect.
//!
//! The rule reads the address alone: it cannot know where a name resolves, so it judges addresses
//! written as numbers, and the names that say they are local (`.local`, which Android gates too).
//! The loopback (`localhost`, 127.0.0.0/8, ::1), a Unix socket and every public address are
//! reached without the leave. A tailnet remote is saved under its name, so it is not judged by
//! the addresses the tailnet gives it.
const std = @import("std");
const testing = std.testing;
const Endpoint = @import("Endpoint.zig");

/// Whether the remote saved at [address] stands on the phone's local network: what the app asks
/// the leave for before it dials. An address that is no server locator is not local.
pub fn local(address: []const u8) bool {
    const endpoint = Endpoint.parse(address) catch return false;
    // A Unix socket is a file on a machine the phone already reached, often through ssh.
    if (endpoint.kind == .unix) return false;
    return localHost(endpoint.host);
}

/// Whether [host], as `Endpoint.parse` gives it (a name, four decimal numbers, or an IPv6
/// address without its brackets), is on the phone's local network.
pub fn localHost(host: []const u8) bool {
    // The zone of a link-local address (`fe80::1%wlan0`) names the phone's own interface.
    const name = if (std.mem.indexOfScalar(u8, host, '%')) |zone| host[0..zone] else host;
    if (name.len == 0) return false;
    // An IPv4 address written behind the IPv6 prefix that maps it (`::ffff:192.168.1.20`).
    if (std.ascii.startsWithIgnoreCase(name, "::ffff:") and std.mem.indexOfScalar(u8, name, '.') != null) {
        return localHost(name["::ffff:".len..]);
    }
    if (std.mem.indexOfScalar(u8, name, ':') != null) return local6(name);
    if (quad(name)) |q| return local4(q);
    // A number written another way than four decimal numbers (`10.1`, `0x0a.0.0.1`,
    // `2130706433`): a browser reads it as an address, and it may well be a local one. One
    // number alone is the address as a whole; the other spellings are asked for unless they
    // start as the loopback's (`127.`).
    const last = if (std.mem.lastIndexOfScalar(u8, name, '.')) |dot| name[dot + 1 ..] else name;
    if (last.len > 0 and std.ascii.isDigit(last[0])) {
        if (std.mem.indexOfScalar(u8, name, '.') == null) {
            const value = std.fmt.parseInt(u32, name, 10) catch return true;
            return local4(.{ @truncate(value >> 24), @truncate(value >> 16), @truncate(value >> 8), @truncate(value) });
        }
        return !std.mem.startsWith(u8, name, "127.");
    }
    // `localhost` and what stands under it are the loopback; `.local` is mDNS, on the local network.
    if (std.ascii.eqlIgnoreCase(name, "localhost") or std.ascii.endsWithIgnoreCase(name, ".localhost")) return false;
    return std.ascii.endsWithIgnoreCase(name, ".local");
}

/// The private networks (10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16) and the link-local
/// 169.254.0.0/16. The loopback (127.0.0.0/8), this network (0.0.0.0/8) and the rest are not.
fn local4(q: [4]u8) bool {
    return q[0] == 10 or
        (q[0] == 172 and q[1] >= 16 and q[1] <= 31) or
        (q[0] == 192 and q[1] == 168) or
        (q[0] == 169 and q[1] == 254);
}

/// The link-local blocks fe80::/10 and the unique local ones fc00::/7, by the first group.
fn local6(name: []const u8) bool {
    const end = std.mem.indexOfScalar(u8, name, ':') orelse name.len;
    const first = std.fmt.parseInt(u16, name[0..end], 16) catch return false;
    return (first & 0xffc0) == 0xfe80 or (first & 0xfe00) == 0xfc00;
}

/// `a.b.c.d`, each from 0 to 255, written in decimal digits.
fn quad(host: []const u8) ?[4]u8 {
    var out: [4]u8 = undefined;
    var n: usize = 0;
    var it = std.mem.splitScalar(u8, host, '.');
    while (it.next()) |part| : (n += 1) {
        if (n == 4 or part.len == 0 or part.len > 3) return null;
        for (part) |b| if (!std.ascii.isDigit(b)) return null;
        out[n] = std.fmt.parseInt(u8, part, 10) catch return null;
    }
    return if (n == 4) out else null;
}

test "the private networks and the link-local one are local, in every kind of address" {
    try testing.expect(local("http://192.168.1.20:8080"));
    try testing.expect(local("http://10.0.2.2:47301"));
    try testing.expect(local("https://172.16.0.5"));
    try testing.expect(local("https://172.31.255.254:7297/"));
    try testing.expect(local("http://169.254.169.254"));
    try testing.expect(local("ssh://alice@192.168.1.5:2222"));
    try testing.expect(local("https://alice@10.1.2.3"));
    // Without its scheme, and with what follows the host.
    try testing.expect(local("192.168.1.20:8080"));
    try testing.expect(local("http://192.168.1.20:8080/pair?t=y#z"));
    try testing.expect(local("  http://10.0.0.1  "));
}

test "the loopback, the tailnet's name, a public address and a Unix socket are not local" {
    try testing.expect(!local("http://127.0.0.1:47301"));
    try testing.expect(!local("http://localhost:8080"));
    try testing.expect(!local("http://[::1]:8080"));
    try testing.expect(!local("http://127.1"));
    try testing.expect(!local("https://studio.example.ts.net"));
    try testing.expect(!local("ssh://me@studio.example.ts.net"));
    try testing.expect(!local("http://100.64.0.1:8080"));
    try testing.expect(!local("http://8.8.8.8"));
    try testing.expect(!local("https://172.32.0.1"));
    try testing.expect(!local("https://172.15.0.1"));
    try testing.expect(!local("https://192.169.0.1"));
    try testing.expect(!local("http://169.253.0.1"));
    try testing.expect(!local("unix:///run/user/1000/rex/server.sock"));
    // A name that only ends as `.local`, or starts as the loopback's.
    try testing.expect(!local("http://localhost.example.com"));
    try testing.expect(!local("http://rex.localhost"));
}

test "a name that says it is local is local" {
    try testing.expect(local("http://rex.local:8080"));
    try testing.expect(local("http://REX.LOCAL"));
    try testing.expect(local("ssh://me@studio.local"));
    try testing.expect(!local("http://local"));
    try testing.expect(!local("http://rex.local.example.com"));
}

test "IPv6: link-local and unique local addresses are local, the rest are not" {
    try testing.expect(local("http://[fe80::1]:8080"));
    try testing.expect(local("http://[febf::ffff]"));
    try testing.expect(local("http://[fd12:3456::1]:8080"));
    try testing.expect(local("http://[FC00::1]"));
    try testing.expect(local("http://[::ffff:192.168.1.20]:8080"));
    try testing.expect(!local("http://[2001:db8::1]:8080"));
    try testing.expect(!local("http://[::1]:8080"));
    try testing.expect(!local("http://[::ffff:8.8.8.8]"));
}

test "a number written another way is asked for, unless it is the loopback" {
    try testing.expect(local("http://10.1"));
    try testing.expect(local("http://0x0a.0.0.1"));
    try testing.expect(local("http://3232235777"));
    try testing.expect(!local("http://2130706433"));
    try testing.expect(!local("http://0"));
    try testing.expect(!local("http://0.0.0.0"));
}

test "what is no server address is not local" {
    try testing.expect(!local(""));
    try testing.expect(!local("garbage with no host"));
    try testing.expect(!local("http://"));
    try testing.expect(!local("http://[bad::address"));
}

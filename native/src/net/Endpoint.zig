//! Server locators as the desktop app accepts them: `https` (any port, DNS name or IP),
//! `http`, a Unix socket path, and `ssh`. Parsing is pure and depends on std only.
//! Whether a kind can be connected to is the caller's decision, not the parser's.
//!
//! An `https` or `http` locator may name an account before its host (`https://alice@host`),
//! as the official clients take it: a login server hands the connection to that account's
//! Rex server. Each connection offers it as a second WebSocket protocol (`WebSocket.zig`).
const std = @import("std");
const ports_mod = @import("Ports.zig");

pub const Kind = enum { https, http, unix, ssh };

pub const ParseError = error{
    Empty,
    Whitespace,
    Password,
    NoHost,
    NoUser,
    NotAbsolute,
    UnsupportedScheme,
    Malformed,
    /// The account of an `https` or `http` locator is not a passwd-style name (`validAccount`).
    BadAccount,
};

pub const Endpoint = struct {
    kind: Kind,
    /// A slice of the input. IPv6 addresses come without brackets.
    host: []const u8 = "",
    /// The port the locator names; when it names none, the first it is tried on (443, 80 or
    /// 22: `Ports.primary`); 0 for unix.
    port: u16 = 0,
    /// The locator names its port (`rex.example.ts.net:8443`): it is used as it is. One that
    /// names none is tried on the ports of its kind, one at a time (`Reach.zig`).
    port_named: bool = false,
    /// unix only, verbatim.
    path: []const u8 = "",
    /// ssh: the login. https and http: the account, "" for none (`validAccount`).
    user: []const u8 = "",

    /// Room for the longest `hostHeader`: 253-byte name or 45-byte IPv6 in brackets, plus `:65535`.
    pub const max_host_header = 270;

    /// `host`, `host:port` (the port only when it is not the one the address has without
    /// it, `Ports.primary`), `[v6]:port`; "localhost" for unix and ssh (whose stream ends
    /// at the server's Unix socket on the remote host).
    pub fn hostHeader(self: Endpoint, buf: *[max_host_header]u8) []const u8 {
        if (self.kind == .unix or self.kind == .ssh) return "localhost";
        var w: std.Io.Writer = .fixed(buf);
        const v6 = std.mem.findScalar(u8, self.host, ':') != null;
        if (v6) w.writeByte('[') catch unreachable;
        w.writeAll(self.host) catch unreachable;
        if (v6) w.writeByte(']') catch unreachable;
        if (self.port != ports_mod.primary(self.kind)) w.print(":{d}", .{self.port}) catch unreachable;
        return w.buffered();
    }

    /// Room for the longest `atPort` writes: the scheme, an account and `@`, a 253-byte name
    /// or a 45-byte IPv6 address in brackets, and `:65535`.
    pub const max_address = 270 + max_account + 1;

    /// The endpoint as a locator that names `port`: `https://h:7297`, `http://[v6]:8080`,
    /// `https://alice@h:7297`. For `https` and `http`, the kinds whose port is part of the address.
    pub fn atPort(self: Endpoint, buf: []u8, port: u16) []const u8 {
        var w: std.Io.Writer = .fixed(buf);
        w.print("{s}://", .{@tagName(self.kind)}) catch unreachable;
        if (self.user.len > 0) w.print("{s}@", .{self.user}) catch unreachable;
        const v6 = std.mem.findScalar(u8, self.host, ':') != null;
        if (v6) w.writeByte('[') catch unreachable;
        w.writeAll(self.host) catch unreachable;
        if (v6) w.writeByte(']') catch unreachable;
        w.print(":{d}", .{port}) catch unreachable;
        return w.buffered();
    }

    /// Same server: kind, host (ASCII case-insensitive), port, path, user.
    pub fn same(a: Endpoint, b: Endpoint) bool {
        return a.kind == b.kind and
            std.ascii.eqlIgnoreCase(a.host, b.host) and
            a.port == b.port and
            std.mem.eql(u8, a.path, b.path) and
            std.mem.eql(u8, a.user, b.user);
    }
};

/// `host:port` as Go's `net.JoinHostPort` writes it, NUL-terminated: for the tailnet
/// dialer, which splits it again with `net.SplitHostPort`.
/// IPv6 hosts go in brackets: `fd7a::1:8443` would not split.
pub fn joinHostPort(buf: []u8, host: []const u8, port: u16) error{NoSpaceLeft}![:0]u8 {
    if (std.mem.findScalar(u8, host, ':') != null) {
        return std.fmt.bufPrintSentinel(buf, "[{s}]:{d}", .{ host, port }, 0);
    }
    return std.fmt.bufPrintSentinel(buf, "{s}:{d}", .{ host, port }, 0);
}

const max_name = 253;
const max_v6 = 45;
/// The longest account: a login name of the systems Rex runs on (`LOGIN_NAME_MAX` less its NUL).
pub const max_account = 255;

/// Parse one locator. The result points into `text`.
pub fn parse(text: []const u8) ParseError!Endpoint {
    const trimmed = std.mem.trim(u8, text, " \t\r\n");
    if (trimmed.len == 0) return error.Empty;
    if (trimmed[0] == '/') return .{ .kind = .unix, .path = trimmed };

    var kind: Kind = .https;
    var rest = trimmed;
    if (std.mem.find(u8, trimmed, "://")) |at| {
        const scheme = trimmed[0..at];
        rest = trimmed[at + 3 ..];
        if (std.ascii.eqlIgnoreCase(scheme, "https")) {
            kind = .https;
        } else if (std.ascii.eqlIgnoreCase(scheme, "http")) {
            kind = .http;
        } else if (std.ascii.eqlIgnoreCase(scheme, "ssh")) {
            kind = .ssh;
        } else if (std.ascii.eqlIgnoreCase(scheme, "unix")) {
            if (rest.len == 0 or rest[0] != '/') return error.NotAbsolute;
            return .{ .kind = .unix, .path = rest };
        } else {
            return error.UnsupportedScheme;
        }
    }
    if (std.mem.findAny(u8, trimmed, " \t\r\n") != null) return error.Whitespace;

    // Path, query and fragment mean nothing for http(s); ssh takes none.
    var authority = rest;
    if (std.mem.findAny(u8, rest, "/?#")) |end| {
        if (kind == .ssh) return error.Malformed;
        authority = rest[0..end];
    }

    var user: []const u8 = "";
    if (std.mem.findScalar(u8, authority, '@')) |at| {
        const info = authority[0..at];
        if (std.mem.findScalar(u8, info, ':') != null) return error.Password;
        if (kind != .ssh and !validAccount(info)) return error.BadAccount;
        user = info;
        authority = authority[at + 1 ..];
    }
    if (kind == .ssh and user.len == 0) return error.NoUser;

    var host: []const u8 = undefined;
    var port_text: ?[]const u8 = null;
    if (authority.len > 0 and authority[0] == '[') {
        const close = std.mem.findScalar(u8, authority, ']') orelse return error.Malformed;
        host = authority[1..close];
        const tail = authority[close + 1 ..];
        if (tail.len > 0) {
            if (tail[0] != ':') return error.Malformed;
            port_text = tail[1..];
        }
        if (host.len == 0) return error.NoHost;
        if (!validIpv6(host)) return error.Malformed;
    } else {
        if (std.mem.findScalar(u8, authority, ':')) |colon| {
            host = authority[0..colon];
            port_text = authority[colon + 1 ..];
        } else {
            host = authority;
        }
        if (host.len == 0) return error.NoHost;
        if (!validName(host)) return error.Malformed;
    }

    const port = if (port_text) |p| try parsePort(p) else ports_mod.primary(kind);
    return .{ .kind = kind, .host = host, .port = port, .port_named = port_text != null, .user = user };
}

fn parsePort(text: []const u8) ParseError!u16 {
    if (text.len == 0 or text.len > 5) return error.Malformed;
    for (text) |ch| if (!std.ascii.isDigit(ch)) return error.Malformed;
    const port = std.fmt.parseInt(u16, text, 10) catch return error.Malformed;
    if (port == 0) return error.Malformed;
    return port;
}

/// Letters, digits, `.`, `-`, `_`: what the core accepted before locators. Covers dotted IPv4.
fn validName(host: []const u8) bool {
    if (host.len > max_name) return false;
    for (host) |ch| {
        if (!std.ascii.isAlphanumeric(ch) and ch != '.' and ch != '-' and ch != '_') return false;
    }
    return true;
}

/// An account as the official CLI takes it: a passwd-style name of ASCII letters, digits, `_`,
/// `-` and `.`, not empty, not starting with `-`. Its case is kept.
pub fn validAccount(account: []const u8) bool {
    if (account.len == 0 or account.len > max_account or account[0] == '-') return false;
    for (account) |ch| {
        if (!std.ascii.isAlphanumeric(ch) and ch != '.' and ch != '-' and ch != '_') return false;
    }
    return true;
}

fn validIpv6(host: []const u8) bool {
    if (host.len > max_v6) return false;
    if (std.mem.findScalar(u8, host, ':') == null) return false;
    for (host) |ch| {
        if (!std.ascii.isHex(ch) and ch != ':' and ch != '.') return false;
    }
    return true;
}

//! The rules for `client.url.open`: the action a Rex user performs to open a web link on this
//! phone, as `rex open URL` does (#546). Pure decisions, no I/O and no clock: the core reports
//! what the server asked and what it knows of the session, and does what `decide` returns.
//! The app opens the link or asks the person, and `outcome` words its answer for the server.
//!
//! The server passes a request on from any of its clients (`client.perform`), and it checks
//! neither the session nor the block the request names. So the rules are narrow:
//!
//! - The person turns the action on first (Settings → Remotes). Until then every request is
//!   answered `not_supported` at once: the server asks a client that declared nothing, and a
//!   request without an answer keeps `rex open` waiting for ten seconds.
//! - Only `http` and `https` links open. A link the browser could read in another way than
//!   these rules do is refused, not guessed at: a user name before the host, a backslash, a
//!   host with characters beyond ASCII letters, digits, `-`, `.` and `_`, an address that is
//!   not four decimal numbers, an IPv6 address other than `[::1]`, a link-local address, a
//!   character that turns the direction of text.
//! - A request that names a session or a pane this core does not have is refused. One that
//!   names neither passes: the check is one of consistency, and the switch is the gate.
//! - A link to the remote's own loopback is forwarded first, as a tap on one is, so it needs
//!   a pane of the remote on screen. The app asks the person before it makes a new forward.
//! - One link opens in `quiet_ms`: a request that comes sooner is held back (`Pace`).
//! - Nothing opens for a request that came while Velo was off the phone's screen, or whose
//!   caller stopped waiting before the phone read it (`Gate`, #559).
//!
//! What the rules do not see: they read the link and ask no name server. A private address
//! (`10.x`, `172.16.x` to `172.31.x`, `192.168.x`) opens as a web link, and so does a name
//! that DNS resolves to the phone's own loopback (`127.0.0.1.nip.io`).

const std = @import("std");
const json = std.json;
const Allocator = std.mem.Allocator;

/// The action's name, as bindings and `client.perform` use it.
pub const action = "client.url.open";

/// The `client.keymap` payload that declares the action. The server keeps the list for
/// `client.inspect`, and checks a request's `args` against the schema before it passes it on.
pub const keymap_payload =
    \\{"actions":[{"name":"client.url.open","kind":"client","title":"Open URL",
    \\"description":"Opens a web link on this phone. A localhost link is forwarded first.",
    \\"category":"App","keywords":"open url link web browser page address http https",
    \\"args":{"type":"object","properties":{"url":{"type":"string",
    \\"description":"The link to open, an http or https URL, such as https://example.com."}},
    \\"required":["url"]}}]}
;

/// A link longer than this is refused.
pub const max_url_bytes = 8192;
/// The longest host name DNS allows.
const max_host_bytes = 253;

/// Why an action was not performed, as `client.reply` names it.
pub const Code = enum { not_supported, refused, internal };

pub const Refusal = struct { code: Code, message: []const u8 };

/// A link to the remote's own loopback. `host` is as the link writes it, an IPv6 address in
/// its brackets; `rest` is the path, query and fragment. They point into the link.
pub const Loopback = struct {
    secure: bool,
    host: []const u8,
    port: u16,
    rest: []const u8,

    pub fn scheme(self: Loopback) []const u8 {
        return if (self.secure) "https" else "http";
    }
};

pub const Target = union(enum) {
    /// A web link: the phone opens it as written, in its browser or the app it uses for the link.
    web,
    /// The app forwards the port to the phone and opens the link there.
    loopback: Loopback,
};

pub const Read = union(enum) {
    target: Target,
    /// Why the link does not open.
    refused: []const u8,
};

const only_web = "Velo opens http and https links only.";
const bad_host = "The link's host has a character Velo does not accept. Write an international name in its xn-- form.";
const bad_port = "The link's port is not a number from 1 to 65535.";
const link_local = "Velo opens no link-local address (169.254.x.x, fe80::).";

/// What `url` is to the phone. Refuses every link the rules do not open.
pub fn read(url: []const u8) Read {
    if (url.len == 0) return .{ .refused = "The link is empty." };
    if (url.len > max_url_bytes) return .{ .refused = "The link is longer than 8192 bytes." };
    for (url) |b| {
        if (b <= ' ' or b == 0x7f) return .{ .refused = "The link has a space or a control character." };
        // A browser reads a backslash as a slash, so the host it opens could be another.
        if (b == '\\') return .{ .refused = "The link has a backslash." };
    }
    // A web link too: a link that means such a character writes it percent-encoded, and a raw
    // one only changes how the link reads to a person, in the forward question or a browser.
    if (hasDirectionMark(url)) return .{ .refused = "The link has a character that turns the direction of text." };
    const colon = std.mem.indexOfScalar(u8, url, ':') orelse return .{ .refused = only_web };
    const secure = if (std.ascii.eqlIgnoreCase(url[0..colon], "https"))
        true
    else if (std.ascii.eqlIgnoreCase(url[0..colon], "http"))
        false
    else
        return .{ .refused = only_web };
    const after = url[colon + 1 ..];
    if (!std.mem.startsWith(u8, after, "//")) return .{ .refused = "The link has no host." };
    const from = after[2..];
    const authority = from[0 .. std.mem.indexOfAny(u8, from, "/?#") orelse from.len];
    const rest = from[authority.len..];
    // `https://bank.example@evil.example/` opens evil.example.
    if (std.mem.indexOfScalar(u8, authority, '@') != null) return .{ .refused = "The link has a user name before its host." };

    var host = authority;
    var port_text: ?[]const u8 = null;
    if (std.mem.startsWith(u8, authority, "[")) {
        const close = std.mem.indexOfScalar(u8, authority, ']') orelse return .{ .refused = bad_host };
        host = authority[0 .. close + 1];
        const tail = authority[close + 1 ..];
        if (tail.len > 0) {
            if (tail[0] != ':') return .{ .refused = bad_host };
            port_text = tail[1..];
        }
        if (linkLocal6(host)) return .{ .refused = link_local };
        // The phone's browser reads other spellings of the loopback too (`[0:0:0:0:0:0:0:1]`,
        // `[::ffff:127.0.0.1]`): none is told apart here, so none opens.
        if (!std.mem.eql(u8, host, "[::1]")) return .{ .refused = "Velo opens an IPv6 address only as [::1]." };
    } else if (std.mem.indexOfScalar(u8, authority, ':')) |at| {
        host = authority[0..at];
        port_text = authority[at + 1 ..];
    }
    const port: u16 = if (port_text) |text| readPort(text) orelse return .{ .refused = bad_port } else if (secure) 443 else 80;

    if (host.len == 0) return .{ .refused = "The link has no host." };
    if (host[0] == '[') return .{ .target = .{ .loopback = .{ .secure = secure, .host = host, .port = port, .rest = rest } } };
    if (host.len > max_host_bytes) return .{ .refused = bad_host };
    var label_start: usize = 0;
    for (host, 0..) |b, i| {
        if (b == '.') {
            // No empty label: not at the start, not twice in a row, not at the end.
            if (i == label_start or i + 1 == host.len) return .{ .refused = bad_host };
            label_start = i + 1;
        } else if (!std.ascii.isAlphanumeric(b) and b != '-' and b != '_') return .{ .refused = bad_host };
    }
    // A browser reads a host whose last label is a number as an IPv4 address in any of its
    // old spellings (`127.1`, `2130706433`, `0x7f.0.0.1`): only four decimal numbers open.
    const last = host[label_start..];
    const numeric = std.ascii.isDigit(last[0]) and (allDigits(last) or std.ascii.startsWithIgnoreCase(last, "0x"));
    const quad: ?[4]u8 = if (numeric) dottedQuad(host) orelse return .{ .refused = "Write the link's address as four decimal numbers, such as 127.0.0.1." } else null;
    // A link-local address reaches only a device on the network the phone stands on, such as
    // a tethered machine or a metadata service (`169.254.169.254`): no page on the web is
    // written with one. Private addresses open (see the top).
    if (quad) |q| if (q[0] == 169 and q[1] == 254) return .{ .refused = link_local };
    const loopback = if (quad) |q|
        q[0] == 127 or std.mem.eql(u8, &q, &.{ 0, 0, 0, 0 })
    else
        std.ascii.eqlIgnoreCase(host, "localhost") or
            (host.len > ".localhost".len and std.ascii.endsWithIgnoreCase(host, ".localhost"));
    if (!loopback) return .{ .target = .web };
    return .{ .target = .{ .loopback = .{ .secure = secure, .host = host, .port = port, .rest = rest } } };
}

fn allDigits(text: []const u8) bool {
    for (text) |b| if (!std.ascii.isDigit(b)) return false;
    return text.len > 0;
}

/// One to five digits that name a port; a link that writes `:` writes its port.
fn readPort(text: []const u8) ?u16 {
    if (text.len == 0 or text.len > 5 or !allDigits(text)) return null;
    const value = std.fmt.parseInt(u32, text, 10) catch return null;
    return if (value >= 1 and value <= 65535) @intCast(value) else null;
}

/// `a.b.c.d`, each from 0 to 255 without a leading zero (a browser reads `010` as 8).
fn dottedQuad(host: []const u8) ?[4]u8 {
    var out: [4]u8 = undefined;
    var n: usize = 0;
    var it = std.mem.splitScalar(u8, host, '.');
    while (it.next()) |part| : (n += 1) {
        if (n == 4 or part.len == 0 or part.len > 3 or !allDigits(part)) return null;
        if (part.len > 1 and part[0] == '0') return null;
        out[n] = std.fmt.parseInt(u8, part, 10) catch return null;
    }
    return if (n == 4) out else null;
}

/// `[fe80::…]` to `[febf::…]`, the link-local addresses (fe80::/10), by their first group.
fn linkLocal6(host: []const u8) bool {
    if (host.len < 6 or !std.ascii.startsWithIgnoreCase(host, "[fe") or host[5] != ':') return false;
    return std.mem.indexOfScalar(u8, "89abAB", host[3]) != null and std.ascii.isHex(host[4]);
}

/// Whether `text` (UTF-8) holds a character that sets the direction of the text around it:
/// U+061C, U+200E, U+200F, U+202A to U+202E, U+2066 to U+2069 (Unicode `Bidi_Control`).
fn hasDirectionMark(text: []const u8) bool {
    for (text, 0..) |b, i| switch (b) {
        0xd8 => if (i + 1 < text.len and text[i + 1] == 0x9c) return true,
        0xe2 => if (i + 2 < text.len) {
            const last = text[i + 2];
            switch (text[i + 1]) {
                0x80 => if (last == 0x8e or last == 0x8f or (last >= 0xaa and last <= 0xae)) return true,
                0x81 => if (last >= 0xa6 and last <= 0xa9) return true,
                else => {},
            }
        },
        else => {},
    };
    return false;
}

/// The quiet time after a link, in milliseconds: one link opens in it.
pub const quiet_ms = 3000;

/// The pace of the links one remote's requests open. A request that comes within `quiet_ms`
/// of a link that opened is held back, and so is one that comes within `quiet_ms` of a
/// request held back: a loop of requests opens one link, not one every few seconds. Velo
/// beside another app in split screen stays on screen, so nothing else would stop the loop.
pub const Pace = struct {
    /// When the last link opened or the last request was held back, in milliseconds on a
    /// clock that only goes forward.
    last_ms: ?i64 = null,

    /// A request at `now_ms` comes within the quiet time.
    pub fn soon(self: Pace, now_ms: i64) bool {
        const last = self.last_ms orelse return false;
        return now_ms - last < quiet_ms;
    }

    /// A link opened at `now_ms`, or a request was held back then.
    pub fn mark(self: *Pace, now_ms: i64) void {
        self.last_ms = now_ms;
    }
};

/// Whether a request the core reads is one its caller still waits for, asked of a phone that
/// had Velo on its screen (#559).
///
/// A request carries no time, and the server does not take one back: when its caller's wait
/// runs out (ten seconds for `rex open`) the client "isn't told, so it may still perform the
/// action later". And the core may read a request long after the server sent it. Android
/// holds back the network of an app behind another one, the server's TCP sends the request
/// again and again, and the phone reads it once Velo is in front, seconds after the caller
/// gave up. The time the core read it says nothing of its age.
///
/// What the core can lean on is the order the server writes in. A mark is a request the core
/// sends for its answer alone: the answer comes after everything the server sent this client
/// before it read the mark. So:
///
/// - While Velo is off the screen, as the app says, a request is refused (`there`).
/// - When Velo comes to the screen over a link that is up, the core sends a mark (`screen`).
///   A request read before the mark's answer may have been asked while Velo was away: refused.
///   A mark that could not be sent is sent again when the next request is read (`again`).
/// - A request that would open a link stays with the core, which sends a mark after it
///   (`check`). The server says when a request ends (`client_performed`, to a connection with
///   the event scope `all`), and it sends the next request only then. If neither comes before
///   the mark's answer, the caller still waited when the server read the mark: the app gets
///   the request (`answered`). Else it is over, and nothing opens (`over`).
pub const Gate = struct {
    /// Velo is on the phone's screen, as the app says. A host that never says so opens nothing.
    shown: bool = false,
    /// The mark sent when Velo came to the screen, until the server answers it.
    settling: ?u64 = null,
    /// The mark sent after the request the core keeps, until the server answers it.
    checking: ?u64 = null,
    /// The mark of Velo coming to the screen could not be sent: another is to be sent (`again`).
    owed: bool = false,
    /// The last mark given out. Marks only count up, also across links.
    last: u64 = 0,

    pub const Answer = enum {
        /// No mark the gate waits for, as one from before the link dropped.
        none,
        /// What the server sent while Velo was away has been read.
        settled,
        /// The request the core keeps was not over when the server read its mark.
        checked,
    };

    /// The app says Velo is on the phone's screen, or not. `link`: the core can send a request
    /// now. Returns the mark to send. A link that comes up later carries nothing from before.
    pub fn screen(self: *Gate, shown: bool, link: bool) ?u64 {
        if (shown == self.shown) return null;
        self.shown = shown;
        self.owed = false;
        self.settling = if (shown and link) self.next() else null;
        return self.settling;
    }

    /// A request read now was asked of a phone with Velo on its screen.
    pub fn there(self: Gate) bool {
        return self.shown and self.settling == null;
    }

    /// The core keeps a request that would open a link. Returns the mark to send after it. A
    /// request kept before is over: the server sends one at a time.
    pub fn check(self: *Gate) u64 {
        self.checking = self.next();
        return self.checking.?;
    }

    /// The server answered `mark`.
    pub fn answered(self: *Gate, mark: u64) Answer {
        if (self.settling == mark) {
            self.settling = null;
            return .settled;
        }
        if (self.checking == mark) {
            self.checking = null;
            return .checked;
        }
        return .none;
    }

    /// The request the core keeps is over: the server said so, sent the next one, or the mark
    /// could not be sent.
    pub fn over(self: *Gate) void {
        self.checking = null;
    }

    /// The mark of Velo coming to the screen could not be sent. What the server sent while
    /// Velo was away may still be on its way, so Velo stays not there until another mark is
    /// answered (`again`).
    pub fn unsent(self: *Gate, mark: u64) void {
        if (self.settling == mark) self.owed = true;
    }

    /// The mark to send in place of one that could not be sent, if one is owed. The core asks
    /// when it reads a request: that request is read before this mark's answer, so it is refused.
    pub fn again(self: *Gate) ?u64 {
        if (!self.owed) return null;
        self.owed = false;
        self.settling = self.next();
        return self.settling;
    }

    /// The link dropped: its marks get no answer, and the server answered for this client.
    pub fn linkLost(self: *Gate) void {
        self.settling = null;
        self.checking = null;
        self.owed = false;
    }

    fn next(self: *Gate) u64 {
        self.last += 1;
        return self.last;
    }
};

/// The answer for a request read while Velo was away, or before the core knew what the server
/// sent meanwhile.
pub const was_away: Refusal = .{ .code = .refused, .message = "Velo was not on the phone's screen when the request came, so the link did not open. Bring Velo to the front, then ask again." };

/// The answer for a request the server said was over before the phone read it.
pub const too_late: Refusal = .{ .code = .refused, .message = "Velo read the request after its caller stopped waiting, so the link did not open. Ask again." };

/// What the core knows of the session and the pane a request names. The check is one of
/// consistency, not of who asks: the server passes both on unchecked, and a request that
/// leaves both out passes.
pub const Context = enum {
    /// The request names neither, as one from outside a Rex terminal.
    unnamed,
    /// This core has the session, and the pane when the request names one and the core has read the session's panes.
    known,
    /// This core has no such session: another client's, or one outside the debug fence.
    unknown_session,
    /// The session has no such pane, or the request names a pane without its session.
    unknown_pane,
};

/// What the core reports with a request.
pub const Facts = struct {
    /// The person turned the action on (Settings → Remotes).
    enabled: bool,
    /// The app takes requests: a host without one, such as the probe, opens nothing.
    listening: bool = true,
    context: Context,
    /// A pane of this remote is on screen: a forward goes through its session.
    pane: bool,
    /// The request comes within the quiet time (`Pace.soon`).
    soon: bool = false,
    /// The request was asked of a phone with Velo on its screen (`Gate.there`).
    there: bool,
};

pub const Verdict = union(enum) {
    /// The app opens the link (`handoff`), and its answer follows (`outcome`).
    open: Target,
    refuse: Refusal,
    /// Refused for its pace alone: the quiet time starts anew (`Pace.mark`).
    hold: Refusal,
};

const turned_off = "Opening links from Rex is turned off on this phone. Turn it on in Velo's Settings → Remotes.";
const held_back = std.fmt.comptimePrint("Velo opens one link in {d} seconds. Wait that long, then ask again.", .{quiet_ms / 1000});

/// The answer for a request the app did not take: the handoff did not reach it, or it could
/// not read it.
pub const untaken: Refusal = .{ .code = .internal, .message = "Velo could not open the link." };

/// What the core does with a request to perform `name` on `url` (null: the request's `args`
/// hold no `url` string).
pub fn decide(name: []const u8, url: ?[]const u8, facts: Facts) Verdict {
    if (!std.mem.eql(u8, name, action)) return refuse(.not_supported, "Velo does not perform this action.");
    if (!facts.enabled) return refuse(.not_supported, turned_off);
    if (!facts.listening) return refuse(.not_supported, "This client opens no links.");
    switch (facts.context) {
        .unnamed, .known => {},
        .unknown_session => return refuse(.refused, "The request names a session that Velo does not have on this phone."),
        .unknown_pane => return refuse(.refused, "The request names a pane that Velo does not have on this phone."),
    }
    const text = url orelse return refuse(.refused, "The request has no url.");
    switch (read(text)) {
        .refused => |why| return refuse(.refused, why),
        .target => |target| {
            if (target == .loopback and !facts.pane)
                return refuse(.refused, "Velo forwards a localhost link through the remote on its screen. Open this remote in Velo first.");
            // Nothing opens for a request that came while Velo was away, and it starts no quiet time.
            if (!facts.there) return .{ .refuse = was_away };
            // Last: only a request that would open a link counts for the pace.
            if (facts.soon) return .{ .hold = .{ .code = .refused, .message = held_back } };
            return .{ .open = target };
        },
    }
}

fn refuse(code: Code, message: []const u8) Verdict {
    return .{ .refuse = .{ .code = code, .message = message } };
}

/// What the app hears of a request it opens, as JSON: `{"call","url"}`, and for a loopback
/// link `"loopback":{"scheme","host","port","rest"}` with the host in lower case and
/// `"block"`, the pane of the remote the forward is made for.
pub fn handoff(gpa: Allocator, call: []const u8, url: []const u8, target: Target, pane: ?[]const u8) Allocator.Error![]u8 {
    var host_buf: [max_host_bytes]u8 = undefined;
    return switch (target) {
        .web => json.Stringify.valueAlloc(gpa, .{ .call = call, .url = url }, .{}),
        .loopback => |l| json.Stringify.valueAlloc(gpa, .{
            .call = call,
            .url = url,
            .loopback = .{ .scheme = l.scheme(), .host = std.ascii.lowerString(&host_buf, l.host), .port = l.port, .rest = l.rest },
            .block = pane orelse "",
        }, .{}),
    };
}

/// How the app's try to open a link ended.
pub const Outcome = enum {
    /// The browser has the link.
    opened,
    /// The person answered the forward question with Cancel.
    declined,
    /// Velo is not on the phone's screen: Android lets no app behind another open a browser.
    /// Or the remote left it under the forward question, which nobody can answer then.
    away,
    /// Another link question is on the phone's screen: it is not replaced under the person's finger.
    busy,
    /// The app's own look at the switch found it off.
    off,
    /// No app on the phone opens web links.
    no_app,
    /// Android refused the launch.
    blocked,
    /// The forward was not made; the app says why.
    forward_failed,
};

/// The answer for the server: null when the link opened, else why not. `detail` is the app's
/// own words for `forward_failed`. An outcome the rules do not know counts as a failure.
pub fn outcome(name: []const u8, detail: []const u8) ?Refusal {
    const how = std.meta.stringToEnum(Outcome, name) orelse return untaken;
    return switch (how) {
        .opened => null,
        .declined => .{ .code = .refused, .message = "The person at the phone declined to forward the port." },
        .away => .{ .code = .refused, .message = "Velo, or the remote the link is forwarded from, is not on the phone's screen, so the link did not open." },
        .busy => .{ .code = .refused, .message = "The phone is showing another question about a link. Answer it, then ask again." },
        .off => .{ .code = .not_supported, .message = turned_off },
        .no_app => .{ .code = .internal, .message = "No app on the phone opens web links." },
        .blocked => .{ .code = .internal, .message = "The phone did not let Velo open the link." },
        .forward_failed => .{ .code = .internal, .message = if (detail.len > 0) detail else "Velo could not forward the port to the phone." },
    };
}

// --------------------------------------------------------------------------- tests

const testing = std.testing;

fn expectWeb(url: []const u8) !void {
    const got = read(url);
    if (got != .target or got.target != .web) {
        std.debug.print("not a web link: {s}\n", .{url});
        return error.TestUnexpectedResult;
    }
}

fn expectRefused(url: []const u8) !void {
    if (read(url) != .refused) {
        std.debug.print("not refused: {s}\n", .{url});
        return error.TestUnexpectedResult;
    }
}

fn expectLoopback(url: []const u8, secure: bool, host: []const u8, port: u16, rest: []const u8) !void {
    const got = read(url);
    if (got != .target or got.target != .loopback) {
        std.debug.print("not a loopback link: {s}\n", .{url});
        return error.TestUnexpectedResult;
    }
    const l = got.target.loopback;
    try testing.expectEqual(secure, l.secure);
    try testing.expectEqualStrings(host, l.host);
    try testing.expectEqual(port, l.port);
    try testing.expectEqualStrings(rest, l.rest);
}

test "UrlOpen: http and https links open as written" {
    try expectWeb("https://example.com");
    try expectWeb("https://example.com/login?next=%2Fa&x=1#top");
    try expectWeb("http://example.com:8080/");
    try expectWeb("HTTPS://Example.COM/A");
    try expectWeb("https://xn--9n2bp8q.example/");
    try expectWeb("https://my_host.internal-net.example/");
    try expectWeb("http://192.168.0.10:3000/");
    try expectWeb("http://10.0.0.1");
    // A name that only holds the word.
    try expectWeb("https://localhost.example.com/");
    try expectWeb("https://notlocalhost/");
    try expectWeb("https://127.example.com/");
    // Beside the link-local addresses, and a name that only starts as one.
    try expectWeb("http://169.253.0.1/");
    try expectWeb("http://169.255.0.1/");
    try expectWeb("http://169.254.example.com/");
    try expectWeb("https://fe80.example.com/");
}

test "UrlOpen: a private address and a name that resolves to the loopback open as web links" {
    // What the rules do not see (the top of the file): they read the link, not the network.
    try expectWeb("http://10.0.2.2:8080/");
    try expectWeb("http://172.16.0.1/");
    try expectWeb("http://192.168.0.1/");
    try expectWeb("http://127.0.0.1.nip.io:8080/");
    try expectWeb("http://localtest.me/");
}

test "UrlOpen: a link-local address is refused" {
    for ([_][]const u8{
        "http://169.254.169.254/latest/meta-data/",
        "http://169.254.0.1:8080/",
        "https://169.254.255.255/",
        "http://[fe80::1]/",
        "http://[FE80::1]:8080/",
        "http://[fe80::1%25wlan0]/",
        "http://[fe9a::1]/",
        "http://[feBF:1::2]/",
    }) |url| try testing.expectEqualStrings(link_local, read(url).refused);
    // Not link-local, and refused as every IPv6 address but [::1] is.
    for ([_][]const u8{ "http://[fec0::1]/", "http://[fe7f::1]/", "http://[fe8::1]/", "http://[fe80]/" }) |url| {
        try expectRefused(url);
        try testing.expect(!std.mem.eql(u8, link_local, read(url).refused));
    }
}

test "UrlOpen: a character that turns the direction of text is refused" {
    // Each one of Bidi_Control, in a loopback link's path and in a web link's.
    const marks = [_][]const u8{
        "\u{061c}", "\u{200e}", "\u{200f}", "\u{202a}", "\u{202b}", "\u{202c}", "\u{202d}", "\u{202e}",
        "\u{2066}", "\u{2067}", "\u{2068}", "\u{2069}",
    };
    inline for (marks) |mark| {
        try expectRefused("http://localhost:22/" ++ mark ++ "txt.exe");
        try expectRefused("http://localhost:22/a?b=" ++ mark);
        try expectRefused("http://localhost:22/#" ++ mark ++ "a");
        try expectRefused("https://example.com/" ++ mark ++ "gpj.exe");
        try expectRefused("http://[::1]:8000/" ++ mark);
    }
    try testing.expectEqualStrings("The link has a character that turns the direction of text.", read("http://localhost:22/\u{202e}").refused);
    // Their neighbours, other text from right to left, and the percent-encoded mark pass.
    try expectLoopback("http://localhost:22/\u{200d}", false, "localhost", 22, "/\u{200d}");
    try expectLoopback("http://localhost:22/\u{2065}", false, "localhost", 22, "/\u{2065}");
    try expectLoopback("http://localhost:22/\u{206a}", false, "localhost", 22, "/\u{206a}");
    try expectLoopback("http://localhost:22/\u{202f}", false, "localhost", 22, "/\u{202f}");
    try expectLoopback("http://localhost:22/\u{05e9}\u{0644}", false, "localhost", 22, "/\u{05e9}\u{0644}");
    try expectLoopback("http://localhost:22/%E2%80%AE", false, "localhost", 22, "/%E2%80%AE");
    try expectWeb("https://example.com/\u{d55c}\u{ae00}");
    // A link that ends inside such a character holds none.
    try expectWeb("https://example.com/\xe2\x80");
    try expectWeb("https://example.com/\xd8");
}

test "UrlOpen: every other scheme is refused" {
    for ([_][]const u8{
        "intent://example.com/#Intent;scheme=https;package=com.android.chrome;end",
        "intent:#Intent;action=android.intent.action.CALL;end",
        "file:///sdcard/Download/a.apk",
        "file://localhost/etc/passwd",
        "content://com.android.contacts/contacts/1",
        "javascript:alert(1)",
        "JavaScript://example.com/%0aalert(1)",
        "data:text/html,<script>alert(1)</script>",
        "mailto:a@b.com",
        "tel:+821012345678",
        "sms:+821012345678",
        "ssh://me@host",
        "market://details?id=x",
        "about:blank",
        "chrome://settings",
        "blob:https://example.com/1",
        "view-source:https://example.com",
        "ftp://example.com/a",
        "ws://example.com/",
        "httpx://example.com/",
        "htt://example.com/",
        "example.com",
        "/home/me/a.html",
        "//example.com/",
        "",
    }) |url| try expectRefused(url);
    try testing.expectEqualStrings(only_web, read("intent://example.com/#Intent;end").refused);
    try testing.expectEqualStrings(only_web, read("javascript:alert(1)").refused);
}

test "UrlOpen: a link the browser could read another way is refused" {
    for ([_][]const u8{
        // No host.
        "http:example.com",
        "http:/example.com",
        "http://",
        "http:///a",
        "https://:443/",
        // A user name before the host.
        "https://bank.example@evil.example/",
        "https://user:pw@example.com/",
        "http://localhost@evil.example/",
        // A backslash, a space, a control character.
        "https://example.com\\@evil.example/",
        "http:\\\\example.com",
        "https://example.com/a b",
        "https://example.com/\n",
        " https://example.com/",
        "https://example.com/\x00",
        "https://example.com/\x7f",
        // Hosts beyond the plain characters.
        "https://exam%70le.com/",
        "http://%6cocalhost:5173/",
        "http://\xef\xbd\x8cocalhost:5173/",
        "https://\xed\x95\x9c\xea\xb8\x80.example/",
        "https://example.com./",
        "https://.example.com/",
        "https://a..b/",
        "http://localhost./",
        "https://exa$mple.com/",
        // Ports.
        "http://example.com:/",
        "http://example.com:0/",
        "http://example.com:65536/",
        "http://example.com:80a/",
        "http://example.com:-1/",
        "http://example.com:000080/",
        "http://a:b:c/",
        // Addresses in the old spellings.
        "http://2130706433/",
        "http://127.1/",
        "http://127.0.1/",
        "http://0x7f.0.0.1/",
        "http://0x7f000001/",
        "http://0177.0.0.1/",
        "http://127.0.0.01/",
        "http://256.0.0.1/",
        "http://1.2.3.4.5/",
        "http://127.0.0.0x1/",
        // IPv6 other than [::1].
        "http://[::ffff:127.0.0.1]/",
        "http://[0:0:0:0:0:0:0:1]/",
        "http://[2001:db8::1]/",
        "http://[::1/",
        "http://[::1]x/",
        "http://[::1]:x/",
        "http://[::1%25lo]/",
    }) |url| try expectRefused(url);
    var long: [max_url_bytes + 1]u8 = undefined;
    @memset(&long, 'a');
    @memcpy(long[0.."https://e.com/".len], "https://e.com/");
    try expectRefused(&long);
    try expectWeb(long[0..max_url_bytes]);
}

test "UrlOpen: a link to the remote's loopback names its host, port and rest" {
    try expectLoopback("http://localhost:5173/", false, "localhost", 5173, "/");
    try expectLoopback("http://localhost", false, "localhost", 80, "");
    try expectLoopback("https://localhost/cb?code=1#x", true, "localhost", 443, "/cb?code=1#x");
    try expectLoopback("HTTP://LocalHost:3000/a", false, "LocalHost", 3000, "/a");
    try expectLoopback("http://app.localhost:8080", false, "app.localhost", 8080, "");
    try expectLoopback("http://127.0.0.1:8000/x", false, "127.0.0.1", 8000, "/x");
    try expectLoopback("http://127.1.2.3:9/", false, "127.1.2.3", 9, "/");
    try expectLoopback("http://0.0.0.0:4000/", false, "0.0.0.0", 4000, "/");
    try expectLoopback("http://[::1]:5173/a?b", false, "[::1]", 5173, "/a?b");
    try expectLoopback("http://[::1]", false, "[::1]", 80, "");
    try expectLoopback("http://localhost:1?x", false, "localhost", 1, "?x");
    try expectLoopback("http://localhost:65535#f", false, "localhost", 65535, "#f");
    // The bare suffix is no name.
    try expectRefused("http://.localhost/");
}

fn on(context: Context, pane: bool) Facts {
    return .{ .enabled = true, .context = context, .pane = pane, .there = true };
}

fn soon(context: Context, pane: bool) Facts {
    return .{ .enabled = true, .context = context, .pane = pane, .soon = true, .there = true };
}

fn expectRefusal(code: Code, got: Verdict) !void {
    try testing.expect(got == .refuse);
    try testing.expectEqual(code, got.refuse.code);
    try testing.expect(got.refuse.message.len > 0);
}

test "UrlOpen: nothing opens until the person turns the action on" {
    const off: Facts = .{ .enabled = false, .context = .known, .pane = true, .there = true };
    try expectRefusal(.not_supported, decide(action, "https://example.com/", off));
    try testing.expectEqualStrings(turned_off, decide(action, "https://example.com/", off).refuse.message);
    try expectRefusal(.not_supported, decide(action, "http://localhost:5173/", off));
    // Not even the reason a link would be refused for.
    try expectRefusal(.not_supported, decide(action, "javascript:alert(1)", off));
    try testing.expect(decide(action, "https://example.com/", on(.known, true)) == .open);
}

test "UrlOpen: an action Velo does not perform is not supported, on or off" {
    for ([_]bool{ false, true }) |enabled| {
        const facts: Facts = .{ .enabled = enabled, .context = .known, .pane = true, .there = true };
        try expectRefusal(.not_supported, decide("pane.split", null, facts));
        try expectRefusal(.not_supported, decide("client.url.openx", "https://example.com/", facts));
        try expectRefusal(.not_supported, decide("", "https://example.com/", facts));
    }
    // A host that takes no requests.
    try expectRefusal(.not_supported, decide(action, "https://example.com/", .{ .enabled = true, .listening = false, .context = .known, .pane = true, .there = true }));
}

test "UrlOpen: a request names a session and a pane this phone has, or neither" {
    try testing.expect(decide(action, "https://example.com/", on(.known, false)) == .open);
    try testing.expect(decide(action, "https://example.com/", on(.unnamed, false)) == .open);
    try expectRefusal(.refused, decide(action, "https://example.com/", on(.unknown_session, true)));
    try expectRefusal(.refused, decide(action, "https://example.com/", on(.unknown_pane, true)));
    try expectRefusal(.refused, decide(action, "http://localhost:5173/", on(.unknown_session, true)));
}

test "UrlOpen: a refused link and a request without one are refused" {
    try expectRefusal(.refused, decide(action, null, on(.known, true)));
    try expectRefusal(.refused, decide(action, "intent://x/#Intent;end", on(.known, true)));
    try expectRefusal(.refused, decide(action, "file:///etc/passwd", on(.known, true)));
    try expectRefusal(.refused, decide(action, "content://media/1", on(.known, true)));
    try expectRefusal(.refused, decide(action, "javascript:alert(1)", on(.known, true)));
    try testing.expectEqualStrings(only_web, decide(action, "javascript:alert(1)", on(.known, true)).refuse.message);
}

test "UrlOpen: a loopback link needs a pane of the remote on screen" {
    const open = decide(action, "http://localhost:5173/", on(.known, true));
    try testing.expect(open == .open and open.open == .loopback);
    try testing.expectEqual(@as(u16, 5173), open.open.loopback.port);
    try expectRefusal(.refused, decide(action, "http://localhost:5173/", on(.known, false)));
    try expectRefusal(.refused, decide(action, "http://127.0.0.1:8000/", on(.unnamed, false)));
    try expectRefusal(.refused, decide(action, "http://[::1]:8000/", on(.unnamed, false)));
    // From outside a Rex terminal it goes through the pane on screen.
    try testing.expect(decide(action, "http://localhost:5173/", on(.unnamed, true)) == .open);
}

test "UrlOpen: one link opens in the quiet time, and a request held back starts it anew" {
    var pace: Pace = .{};
    // Before any link.
    try testing.expect(!pace.soon(0));
    try testing.expect(!pace.soon(1_000_000));
    pace.mark(10_000);
    try testing.expect(pace.soon(10_000));
    try testing.expect(pace.soon(10_000 + quiet_ms - 1));
    try testing.expect(!pace.soon(10_000 + quiet_ms));

    // Velo beside another app in split screen stays on screen, and a loop asks ten times a
    // second for a minute: the first link opens, and every other request is held back.
    pace = .{};
    var opened: usize = 0;
    var now: i64 = 500;
    while (now < 60_500) : (now += 100) {
        if (pace.soon(now)) pace.mark(now) else {
            opened += 1;
            pace.mark(now);
        }
    }
    try testing.expectEqual(@as(usize, 1), opened);
    // The loop ended: after the quiet time the next link opens.
    try testing.expect(pace.soon(now + quiet_ms - 200));
    try testing.expect(!pace.soon(now - 100 + quiet_ms));
}

test "UrlOpen: a request within the quiet time is held back, when it would open a link" {
    const web = decide(action, "https://example.com/", soon(.known, true));
    try testing.expect(web == .hold);
    try testing.expectEqual(Code.refused, web.hold.code);
    try testing.expectEqualStrings("Velo opens one link in 3 seconds. Wait that long, then ask again.", web.hold.message);
    try testing.expect(decide(action, "http://localhost:5173/", soon(.known, true)) == .hold);
    try testing.expect(decide(action, "https://example.com/", soon(.unnamed, false)) == .hold);

    // A request that opens nothing does not count: its own reason answers it.
    try expectRefusal(.not_supported, decide(action, "https://example.com/", .{ .enabled = false, .context = .known, .pane = true, .soon = true, .there = true }));
    try expectRefusal(.not_supported, decide("pane.split", null, soon(.known, true)));
    try expectRefusal(.refused, decide(action, "https://example.com/", soon(.unknown_session, true)));
    try expectRefusal(.refused, decide(action, "javascript:alert(1)", soon(.known, true)));
    try expectRefusal(.refused, decide(action, "http://169.254.169.254/", soon(.known, true)));
    try expectRefusal(.refused, decide(action, null, soon(.known, true)));
    try expectRefusal(.refused, decide(action, "http://localhost:5173/", soon(.known, false)));
}

/// A request that came while Velo was away, or before the core knew what the server sent meanwhile.
fn away(context: Context, pane: bool) Facts {
    return .{ .enabled = true, .context = context, .pane = pane, .there = false };
}

test "UrlOpen: a request that came while Velo was away opens nothing and starts no quiet time" {
    const web = decide(action, "https://example.com/", away(.known, true));
    try expectRefusal(.refused, web);
    try testing.expectEqualStrings(was_away.message, web.refuse.message);
    try expectRefusal(.refused, decide(action, "http://localhost:5173/", away(.known, true)));
    try expectRefusal(.refused, decide(action, "https://example.com/", away(.unnamed, false)));
    // Within the quiet time too: refused for being away, not held back.
    var late = away(.known, true);
    late.soon = true;
    try testing.expect(decide(action, "https://example.com/", late) == .refuse);
    // Every other answer is the same as with Velo on screen.
    try testing.expectEqualStrings(only_web, decide(action, "javascript:alert(1)", away(.known, true)).refuse.message);
    try expectRefusal(.not_supported, decide("pane.split", null, away(.known, true)));
    try expectRefusal(.not_supported, decide(action, "https://example.com/", .{ .enabled = false, .context = .known, .pane = true, .there = false }));
}

test "UrlOpen: a host that never said Velo is on screen is not there" {
    var gate: Gate = .{};
    try testing.expect(!gate.there());
    // On screen before the link is up: nothing came over it yet, so there is nothing to wait for.
    try testing.expect(gate.screen(true, false) == null);
    try testing.expect(gate.there());
    // Said again, nothing changes.
    try testing.expect(gate.screen(true, true) == null);
    try testing.expect(gate.there());
}

test "UrlOpen: Velo is there again once the server answered the mark sent when it came to the screen" {
    var gate: Gate = .{};
    try testing.expect(gate.screen(true, true) != null);
    try testing.expectEqual(Gate.Answer.settled, gate.answered(gate.last));
    try testing.expect(gate.there());

    // Behind another app, and back: what the server sent meanwhile is read before the mark's answer.
    try testing.expect(gate.screen(false, true) == null);
    try testing.expect(!gate.there());
    const mark = gate.screen(true, true).?;
    try testing.expect(!gate.there());
    try testing.expectEqual(Gate.Answer.none, gate.answered(mark - 1));
    try testing.expect(!gate.there());
    try testing.expectEqual(Gate.Answer.settled, gate.answered(mark));
    try testing.expect(gate.there());
    try testing.expectEqual(Gate.Answer.none, gate.answered(mark));

    // Away again before the answer: the answer changes nothing, and the next time needs its own mark.
    _ = gate.screen(false, true);
    const second = gate.screen(true, true).?;
    _ = gate.screen(false, true);
    try testing.expectEqual(Gate.Answer.none, gate.answered(second));
    try testing.expect(!gate.there());
    const third = gate.screen(true, true).?;
    try testing.expect(third > second);
    try testing.expectEqual(Gate.Answer.none, gate.answered(second));
    try testing.expect(!gate.there());
    try testing.expectEqual(Gate.Answer.settled, gate.answered(third));
    try testing.expect(gate.there());
}

test "UrlOpen: a dropped link ends what the gate waits for" {
    var gate: Gate = .{};
    _ = gate.screen(true, false);
    _ = gate.screen(false, true);
    const mark = gate.screen(true, true).?;
    const kept = gate.check();
    gate.linkLost();
    // The new link carries nothing from before: Velo is there, and the old marks mean nothing.
    try testing.expect(gate.there());
    try testing.expectEqual(Gate.Answer.none, gate.answered(mark));
    try testing.expectEqual(Gate.Answer.none, gate.answered(kept));
}

test "UrlOpen: a mark that could not be sent leaves Velo not there until another is answered" {
    var gate: Gate = .{};
    try testing.expectEqual(@as(?u64, null), gate.again());
    const unsent = gate.screen(true, true).?;
    gate.unsent(unsent);
    // What the server sent while Velo was away may still be on its way: nothing opens.
    try testing.expect(!gate.there());
    const again = gate.again().?;
    try testing.expect(again != unsent);
    try testing.expectEqual(@as(?u64, null), gate.again());
    try testing.expect(!gate.there());
    try testing.expectEqual(Gate.Answer.none, gate.answered(unsent));
    try testing.expectEqual(Gate.Answer.settled, gate.answered(again));
    try testing.expect(gate.there());

    // Velo left meanwhile, or the link dropped: no mark is owed.
    gate.unsent(gate.screen(false, true) orelse 0);
    gate.unsent(gate.screen(true, true).?);
    _ = gate.screen(false, true);
    try testing.expectEqual(@as(?u64, null), gate.again());
    gate.unsent(gate.screen(true, true).?);
    gate.linkLost();
    try testing.expectEqual(@as(?u64, null), gate.again());
    try testing.expect(gate.there());
    // A mark that is no longer the one waited for.
    const first = gate.check();
    gate.unsent(first);
    try testing.expectEqual(@as(?u64, null), gate.again());
}

test "UrlOpen: a kept request goes to the app when the server answers its mark, unless it is over" {
    var gate: Gate = .{};
    _ = gate.screen(true, false);

    const first = gate.check();
    try testing.expectEqual(Gate.Answer.checked, gate.answered(first));
    try testing.expectEqual(Gate.Answer.none, gate.answered(first));

    // The server said the request ended (its caller's wait ran out): the answer finds nothing kept.
    const second = gate.check();
    gate.over();
    try testing.expectEqual(Gate.Answer.none, gate.answered(second));

    // A newer request takes the place of the kept one, and only its own mark counts.
    const third = gate.check();
    const fourth = gate.check();
    try testing.expect(fourth > third);
    try testing.expectEqual(Gate.Answer.none, gate.answered(third));
    try testing.expectEqual(Gate.Answer.checked, gate.answered(fourth));

    // Velo went behind another app meanwhile: the caller of a request that is checked hears "away".
    const fifth = gate.check();
    _ = gate.screen(false, true);
    try testing.expectEqual(Gate.Answer.checked, gate.answered(fifth));
    try testing.expect(!gate.there());
}

test "UrlOpen: the declared action is one the server can read" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const root = try json.parseFromSliceLeaky(json.Value, arena.allocator(), keymap_payload, .{});
    const actions = root.object.get("actions").?.array.items;
    try testing.expectEqual(@as(usize, 1), actions.len);
    try testing.expectEqualStrings(action, actions[0].object.get("name").?.string);
    try testing.expectEqualStrings("client", actions[0].object.get("kind").?.string);
    const args = actions[0].object.get("args").?.object;
    try testing.expectEqualStrings("url", args.get("required").?.array.items[0].string);
    try testing.expectEqualStrings("string", args.get("properties").?.object.get("url").?.object.get("type").?.string);
}

test "UrlOpen: the app hears the call, the link, and a loopback link's parts" {
    const gpa = testing.allocator;
    const web = try handoff(gpa, "7", "https://example.com/a?b=\"1\"", .web, null);
    defer gpa.free(web);
    try testing.expectEqualStrings("{\"call\":\"7\",\"url\":\"https://example.com/a?b=\\\"1\\\"\"}", web);

    const url = "HTTP://LocalHost:5173/x?y#z";
    const local = try handoff(gpa, "8", url, read(url).target, "block:a");
    defer gpa.free(local);
    try testing.expectEqualStrings(
        "{\"call\":\"8\",\"url\":\"HTTP://LocalHost:5173/x?y#z\",\"loopback\":{\"scheme\":\"http\",\"host\":\"localhost\",\"port\":5173,\"rest\":\"/x?y#z\"},\"block\":\"block:a\"}",
        local,
    );
}

test "UrlOpen: each outcome has its answer for the server" {
    try testing.expect(outcome("opened", "") == null);
    try testing.expectEqual(Code.refused, outcome("declined", "").?.code);
    try testing.expectEqual(Code.refused, outcome("away", "").?.code);
    try testing.expectEqual(Code.refused, outcome("busy", "").?.code);
    // The app found the switch off: the answer of a request that came with it off.
    try testing.expectEqual(Code.not_supported, outcome("off", "").?.code);
    try testing.expectEqualStrings(turned_off, outcome("off", "").?.message);
    try testing.expectEqual(Code.internal, outcome("no_app", "").?.code);
    try testing.expectEqual(Code.internal, outcome("blocked", "").?.code);
    const failed = outcome("forward_failed", "The remote is not connected.").?;
    try testing.expectEqual(Code.internal, failed.code);
    try testing.expectEqualStrings("The remote is not connected.", failed.message);
    try testing.expect(outcome("forward_failed", "").?.message.len > 0);
    // An outcome a newer app might send is never a success.
    try testing.expectEqual(Code.internal, outcome("opened_twice", "").?.code);
    try testing.expectEqual(Code.internal, outcome("", "").?.code);
    try testing.expectEqual(untaken, outcome("", "").?);
}

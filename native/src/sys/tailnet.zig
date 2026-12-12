//! The app's own Tailscale node: one per process, shared by every core. It is
//! libtailscale (tsnet as a C library, native/tailscale/), loaded with dlopen on the
//! first start so a process that never runs the node never loads the Go runtime.
//!
//! While the node is Running, every `Conn` of every core dials through it (`dialer`);
//! otherwise connections use the system network. Its log goes to logcat.
//!
//! Lifecycle: `start` and `stop` are serialized and synchronous. `start` returns once
//! tsnet has started (`tailscale_start`; login and Running come later, see `statusJson`),
//! and `stop` returns once the node is closed, so two nodes never share the state
//! directory. There is no `tailscale_up` thread: libtailscale's close of a node whose up
//! has not returned drops the handle without closing the node.
const std = @import("std");
const jni = @import("jni.zig");
const conn_mod = @import("../net/Conn.zig");
const Dialer = conn_mod.Dialer;
const endpoint = @import("../net/Endpoint.zig");

const Sd = c_int;

/// How long a Running status counts as evidence for dialing through the node.
const running_fresh_ms = 5_000;
/// The longest a dial through the node takes (`net/Conn.zig` asks for no more).
const dial_timeout_ms: u32 = conn_mod.dial_timeout_ms;

/// libtailscale's C API (tailscale.h) plus native/tailscale/android.go.
const Api = struct {
    new: *const fn () callconv(.c) Sd,
    set_dir: *const fn (Sd, [*:0]const u8) callconv(.c) c_int,
    set_hostname: *const fn (Sd, [*:0]const u8) callconv(.c) c_int,
    set_control_url: *const fn (Sd, [*:0]const u8) callconv(.c) c_int,
    set_logfd: *const fn (Sd, c_int) callconv(.c) c_int,
    start: *const fn (Sd) callconv(.c) c_int,
    close: *const fn (Sd) callconv(.c) c_int,
    status_json: *const fn (Sd, *?[*:0]u8) callconv(.c) c_int,
    errmsg: *const fn (Sd, [*]u8, usize) callconv(.c) c_int,
    // android.go
    setenv: *const fn ([*:0]const u8, [*:0]const u8) callconv(.c) c_int,
    dial_timeout: *const fn (Sd, [*:0]const u8, c_int, *c_int) callconv(.c) c_int,
    logout: *const fn (Sd) callconv(.c) c_int,
    https_get: *const fn (Sd, [*:0]const u8, c_int, *c_int, *?[*:0]u8) callconv(.c) c_int,
    lock_status_json: *const fn (Sd, *?[*:0]u8) callconv(.c) c_int,

    fn load() !Api {
        const lib = std.c.dlopen("libtailscale.so", .{ .NOW = true }) orelse {
            jni.log(.err, "tailnet: dlopen libtailscale.so: {s}", .{std.mem.span(std.c.dlerror() orelse "?")});
            return error.TailscaleLibraryMissing;
        };
        var out: Api = undefined;
        inline for (comptime std.meta.fieldNames(Api)) |name| {
            const symbol = std.c.dlsym(lib, "tailscale_" ++ name) orelse return error.TailscaleLibraryMissing;
            @field(out, name) = @ptrCast(@alignCast(symbol));
        }
        return out;
    }

    /// The node's last error, NUL-terminated in `buf`.
    fn lastError(self: Api, sd: Sd, buf: []u8) []const u8 {
        if (self.errmsg(sd, buf.ptr, buf.len) != 0) return "unknown error";
        return std.mem.sliceTo(buf, 0);
    }
};

/// Serializes start and stop (held across the libtailscale calls).
var life_lock: std.c.pthread_mutex_t = .{};
/// Guards the variables below (held only briefly).
var lock: std.c.pthread_mutex_t = .{};
var api: ?Api = null;
/// The started node; null while stopped.
var node: ?Sd = null;
/// Published under `lock` with the handle, before status or traffic can observe it.
var logout_only = false;
/// Monotonic ms of the last status that showed Running; null when the last did not.
var running_at: ?i64 = null;
/// Write end of the pipe whose reader copies the node's log to logcat.
var log_fd: c_int = -1;

/// Start the node with its state in `dir` (created if missing) under `hostname`, sending
/// its logs to Tailscale or not (`send_logs`, the person's switch, see `NodeEnv`).
/// Returns once tsnet has started; it reaches the tailnet in the background (login
/// may be needed). error.AlreadyStarted when a node runs.
pub fn start(dir: [:0]const u8, hostname: [:0]const u8, control_url: [:0]const u8, only_for_logout: bool, send_logs: bool) !void {
    _ = std.c.pthread_mutex_lock(&life_lock);
    defer _ = std.c.pthread_mutex_unlock(&life_lock);
    if (current(.lifecycle) != null) return error.AlreadyStarted;
    if (api == null) api = try Api.load();
    const a = api.?;
    if (log_fd < 0) log_fd = startLogPipe();

    // The parent (the app's files directory) exists; an existing node directory is fine.
    _ = std.c.mkdir(dir, 0o700);
    const env: NodeEnv = .{ .dir = dir, .send_logs = send_logs };
    if (!env.apply(a.setenv)) return error.TailscaleConfig;
    const sd = a.new();
    var buf: [256]u8 = undefined;
    if (a.set_dir(sd, dir) != 0 or a.set_hostname(sd, hostname) != 0 or
        !setControlUrl(sd, control_url, a.set_control_url))
    {
        var shown: [256]u8 = undefined;
        jni.log(.err, "tailnet: configure: {s}", .{redactUrls(&shown, a.lastError(sd, &buf))});
        _ = a.close(sd);
        return error.TailscaleConfig;
    }
    if (log_fd >= 0) {
        // libtailscale wraps the descriptor it is given in a Go file of the node's own.
        const fd = std.c.dup(log_fd);
        if (fd >= 0) _ = a.set_logfd(sd, fd);
    }
    if (a.start(sd) != 0) {
        // A failed tsnet start has closed what it opened; the handle is dropped.
        var shown: [256]u8 = undefined;
        jni.log(.err, "tailnet: start: {s}", .{redactUrls(&shown, a.lastError(sd, &buf))});
        _ = a.close(sd);
        return error.TailscaleStart;
    }
    publishNode(sd, only_for_logout);
}

/// The environment the node is started with. The library reads it at each start, through
/// the copy of the environment Go took when it loaded (`tailscale_setenv`).
const NodeEnv = struct {
    /// The node's directory, where tailscaled keeps its own log state (the sockstat log).
    dir: [:0]const u8,
    /// The person's switch "Send logs to Tailscale" (#787). Off, the node sends nothing to
    /// Tailscale, and a tailnet with network flow logging turned on turns it away.
    send_logs: bool,

    /// Whether the library took every variable. [setenv] is its `tailscale_setenv`.
    fn apply(self: NodeEnv, setenv: @FieldType(Api, "setenv")) bool {
        // The log state would otherwise look for a system or cache directory, find none in
        // an app sandbox and panic, so the directory is given whether logs go to Tailscale
        // or not.
        // No network map from the disk: with one the node says Running within milliseconds of
        // its start, before it has spoken to the tailnet, with every peer missing or stale. A
        // dial then finds no peer for the name and goes out on the system network (measured on
        // a test device: the connection arrived from the VPN's node, not this one), and the first
        // sweep sees no server. Without it Running means the map came from the control plane.
        //
        // The environment is the library's for the life of the process, so a start with the
        // switch on clears what a start with it off left. The library cannot remove a variable:
        // the value is made empty, which tailscale.com v1.104.1 reads as none, as it reads this
        // one only through `envknob.Bool` (`NoLogsNoSupport`).
        const no_logs: [*:0]const u8 = if (self.send_logs) "" else "true";
        return setenv("TS_LOGS_DIR", self.dir.ptr) == 0 and setenv("TS_NO_LOGS_NO_SUPPORT", no_logs) == 0 and
            setenv("TS_USE_CACHED_NETMAP", "false") == 0;
    }
};

test "node environment: the switch off sends no logs to Tailscale, and the log directory comes with it" {
    var library: FakeLibrary = .{};
    const dir = "/data/user/0/io.github.yhzion.velo/files/tailscale";
    try std.testing.expect((NodeEnv{ .dir = dir, .send_logs = false }).apply(library.begin()));
    try std.testing.expectEqualStrings("true", library.valueOf("TS_NO_LOGS_NO_SUPPORT").?);
    try std.testing.expectEqualStrings(dir, library.valueOf("TS_LOGS_DIR").?);
    try std.testing.expectEqualStrings("false", library.valueOf("TS_USE_CACHED_NETMAP").?);
}

test "node environment: the switch on sends them, and the log directory comes with it too" {
    // A library of its own: nothing it was given before, as a fresh start.
    var library: FakeLibrary = .{};
    const dir = "/data/user/0/io.github.yhzion.velo/files/tailscale";
    try std.testing.expect((NodeEnv{ .dir = dir, .send_logs = true }).apply(library.begin()));
    try std.testing.expectEqualStrings("", library.valueOf("TS_NO_LOGS_NO_SUPPORT").?);
    try std.testing.expectEqualStrings(dir, library.valueOf("TS_LOGS_DIR").?);
    try std.testing.expectEqualStrings("false", library.valueOf("TS_USE_CACHED_NETMAP").?);
}

test "node environment: a node started again with the switch on clears what the start with it off left" {
    // The environment is the library's for the life of the process: the second start must clear the first's value.
    var library: FakeLibrary = .{};
    const dir = "/data/user/0/io.github.yhzion.velo/files/tailscale";
    try std.testing.expect((NodeEnv{ .dir = dir, .send_logs = false }).apply(library.begin()));
    try std.testing.expectEqualStrings("true", library.valueOf("TS_NO_LOGS_NO_SUPPORT").?);
    try std.testing.expect((NodeEnv{ .dir = dir, .send_logs = true }).apply(library.begin()));
    try std.testing.expectEqualStrings("", library.valueOf("TS_NO_LOGS_NO_SUPPORT").?);

    // And off again, in the same process.
    try std.testing.expect((NodeEnv{ .dir = dir, .send_logs = false }).apply(library.begin()));
    try std.testing.expectEqualStrings("true", library.valueOf("TS_NO_LOGS_NO_SUPPORT").?);
}

test "node environment: a variable the library does not take fails the start" {
    var library: FakeLibrary = .{ .refused = "TS_NO_LOGS_NO_SUPPORT" };
    const dir = "/data/user/0/io.github.yhzion.velo/files/tailscale";
    try std.testing.expect(!(NodeEnv{ .dir = dir, .send_logs = true }).apply(library.begin()));
}

/// What the library was given, as its process keeps it: a later start adds to it.
const FakeLibrary = struct {
    names: [12][]const u8 = undefined,
    values: [12][]const u8 = undefined,
    count: usize = 0,
    /// The variable the library refuses to take.
    refused: []const u8 = "",

    /// The instance `setenv` writes to: the library's call takes no context.
    var writing: *FakeLibrary = undefined;

    const Setenv = *const fn ([*:0]const u8, [*:0]const u8) callconv(.c) c_int;

    /// What the library was given this scenario, as a process of its own has: [self] takes it.
    fn begin(self: *FakeLibrary) Setenv {
        writing = self;
        return record;
    }

    /// `tailscale_setenv`.
    fn record(name: [*:0]const u8, value: [*:0]const u8) callconv(.c) c_int {
        const library = writing;
        library.names[library.count] = std.mem.span(name);
        library.values[library.count] = std.mem.span(value);
        library.count += 1;
        return if (std.mem.eql(u8, std.mem.span(name), library.refused)) 1 else 0;
    }

    /// The value given last.
    fn valueOf(self: *const FakeLibrary, name: []const u8) ?[]const u8 {
        var i = self.count;
        while (i > 0) {
            i -= 1;
            if (std.mem.eql(u8, self.names[i], name)) return self.values[i];
        }
        return null;
    }
};

fn publishNode(sd: Sd, only_for_logout: bool) void {
    _ = std.c.pthread_mutex_lock(&lock);
    node = sd;
    logout_only = only_for_logout;
    running_at = null;
    _ = std.c.pthread_mutex_unlock(&lock);
}

fn setControlUrl(sd: Sd, url: [:0]const u8, setter: @FieldType(Api, "set_control_url")) bool {
    return url.len == 0 or setter(sd, url.ptr) == 0;
}

test "control URL: leave the default alone, pass a custom origin before start, propagate rejection" {
    const fake = struct {
        fn set(sd: Sd, url: [*:0]const u8) callconv(.c) c_int {
            return if (sd == 3 and std.mem.eql(u8, std.mem.span(url), "https://hs.example:9443")) 0 else 1;
        }
    };
    try std.testing.expect(setControlUrl(3, "", fake.set));
    try std.testing.expect(setControlUrl(3, "https://hs.example:9443", fake.set));
    try std.testing.expect(!setControlUrl(4, "https://hs.example:9443", fake.set));
}

/// Close the node and wait until it is closed. Connections it carries end; new ones use
/// the system network. The login stays in the node's directory (see `logout`).
pub fn stop() void {
    _ = std.c.pthread_mutex_lock(&life_lock);
    defer _ = std.c.pthread_mutex_unlock(&life_lock);
    _ = std.c.pthread_mutex_lock(&lock);
    const sd = node;
    node = null;
    running_at = null;
    _ = std.c.pthread_mutex_unlock(&lock);
    if (sd) |s| _ = api.?.close(s);
}

/// Log the node out of the tailnet; it then needs a new login. Error message (static or
/// in `buf`) on failure.
pub fn logout(buf: []u8) ?[]const u8 {
    _ = std.c.pthread_mutex_lock(&life_lock);
    defer _ = std.c.pthread_mutex_unlock(&life_lock);
    const sd = current(.lifecycle) orelse return "the node is not running";
    if (api.?.logout(sd) != 0) return api.?.lastError(sd, buf);
    _ = std.c.pthread_mutex_lock(&lock);
    running_at = null;
    _ = std.c.pthread_mutex_unlock(&lock);
    return null;
}

/// The node's status for the app as JSON: `{}` when stopped, else
/// `{"statusError":"…" (only when unreadable), "status": <ipnstate.Status>}`. Caller frees.
pub fn statusJson(gpa: std.mem.Allocator) ![]u8 {
    const sd = current(.lifecycle) orelse return gpa.dupe(u8, "{}");
    const a = api.?;
    var raw: ?[*:0]u8 = null;
    var buf: [256]u8 = undefined;
    const status: []const u8 = if (a.status_json(sd, &raw) == 0 and raw != null) std.mem.span(raw.?) else "null";
    defer if (raw) |r| std.c.free(r);
    const status_error: []const u8 = if (raw == null) a.lastError(sd, &buf) else "";
    noteStatus(sd, status);

    var out: std.Io.Writer.Allocating = .init(gpa);
    errdefer out.deinit();
    const w = &out.writer;
    try w.writeAll("{");
    if (status_error.len > 0) try w.print("\"statusError\":{f},", .{std.json.fmt(status_error, .{})});
    try w.print("\"status\":{s}}}", .{status});
    return out.toOwnedSlice();
}

/// The node's Tailnet Lock status from the local API (`tka/status`) as JSON:
/// `{"node_key":"…","public_key":"…"}` (empty strings when absent), or null when the node is
/// not running or the read fails (#902). Caller frees.
pub fn lockStatusJson(gpa: std.mem.Allocator) ?[]u8 {
    const sd = current(.lifecycle) orelse return null;
    const a = api orelse return null;
    return readLockStatusJson(gpa, sd, a.lock_status_json);
}

fn readLockStatusJson(gpa: std.mem.Allocator, sd: Sd, read: @FieldType(Api, "lock_status_json")) ?[]u8 {
    var raw: ?[*:0]u8 = null;
    const rc = read(sd, &raw);
    defer if (raw) |r| std.c.free(r);
    if (rc != 0 or raw == null) return null;
    return gpa.dupe(u8, std.mem.span(raw.?)) catch null;
}

test "lockStatusJson: returns null when stopped, copies JSON on success, and drops failed reads" {
    defer {
        node = null;
        running_at = null;
        logout_only = false;
    }
    node = null;
    try std.testing.expectEqual(@as(?[]u8, null), lockStatusJson(std.testing.allocator));

    const fake = struct {
        fn dupC(text: []const u8) ?[*:0]u8 {
            const mem = std.c.malloc(text.len + 1) orelse return null;
            const dst: [*]u8 = @ptrCast(mem);
            @memcpy(dst[0..text.len], text);
            dst[text.len] = 0;
            return @ptrCast(dst);
        }
        fn ok(sd: Sd, out: *?[*:0]u8) callconv(.c) c_int {
            if (sd != 9) return 1;
            out.* = dupC("{\"node_key\":\"nodekey:aa\",\"public_key\":\"tlpub:bb\"}");
            return 0;
        }
        fn fail(_: Sd, out: *?[*:0]u8) callconv(.c) c_int {
            out.* = dupC("ignored");
            return 1;
        }
        fn empty(_: Sd, out: *?[*:0]u8) callconv(.c) c_int {
            out.* = null;
            return 0;
        }
    };
    const got = readLockStatusJson(std.testing.allocator, 9, fake.ok) orelse return error.TestUnexpectedResult;
    defer std.testing.allocator.free(got);
    try std.testing.expectEqualStrings("{\"node_key\":\"nodekey:aa\",\"public_key\":\"tlpub:bb\"}", got);
    try std.testing.expectEqual(@as(?[]u8, null), readLockStatusJson(std.testing.allocator, 9, fake.fail));
    try std.testing.expectEqual(@as(?[]u8, null), readLockStatusJson(std.testing.allocator, 9, fake.empty));
}

/// GET `url` (http or https, on the tailnet) through the node. The body when the answer
/// is 200, else null. Caller frees.
pub fn get200(gpa: std.mem.Allocator, url: [:0]const u8, timeout_ms: u31) ?[]u8 {
    const sd = current(.traffic) orelse return null;
    var status: c_int = 0;
    var raw: ?[*:0]u8 = null;
    const rc = api.?.https_get(sd, url, timeout_ms, &status, &raw);
    defer if (raw) |r| std.c.free(r);
    if (rc != 0 or status != 200 or raw == null) return null;
    return gpa.dupe(u8, std.mem.span(raw.?)) catch null;
}

/// The dialer every core uses.
pub fn dialer() Dialer {
    return .{ .dial = dial };
}

/// The node's handle while it is Running, by a status at most `running_fresh_ms` old
/// (read again here when older); null otherwise. A node that left Running (logged out,
/// key expired, no network) would hold a dial until its timeout instead of letting it
/// use the system network.
pub fn runningNode() ?Sd {
    const sd = current(.traffic) orelse return null;
    if (!runningFresh(sd)) {
        refreshStatus(sd);
        if (!runningFresh(sd)) return null;
    }
    return sd;
}

fn dial(_: ?*anyopaque, host: []const u8, port: u16, timeout_ms: u32) anyerror!?std.posix.fd_t {
    // Through the node only while it is Running. The dial gives up after `timeout_ms`,
    // and never takes longer than `dial_timeout_ms`.
    const sd = runningNode() orelse return null;

    var addr_buf: [std.Io.net.HostName.max_len + 10]u8 = undefined;
    const addr = endpoint.joinHostPort(&addr_buf, host, port) catch return error.UnknownHostName;
    var fd: c_int = -1;
    const a = api.?;
    if (a.dial_timeout(sd, addr, @intCast(@min(timeout_ms, dial_timeout_ms)), &fd) != 0) {
        var buf: [256]u8 = undefined;
        jni.log(.warn, "tailnet: dial {s}: {s}", .{ addr, a.lastError(sd, &buf) });
        return error.TailnetDialFailed;
    }
    return fd;
}

fn current(use: enum { lifecycle, traffic }) ?Sd {
    _ = std.c.pthread_mutex_lock(&lock);
    defer _ = std.c.pthread_mutex_unlock(&lock);
    if (use == .traffic and logout_only) return null;
    return node;
}

/// Read the node's status only to update `running_at`.
fn refreshStatus(sd: Sd) void {
    var raw: ?[*:0]u8 = null;
    if (api.?.status_json(sd, &raw) != 0 or raw == null) return noteStatus(sd, "");
    defer std.c.free(raw.?);
    noteStatus(sd, std.mem.span(raw.?));
}

fn noteStatus(sd: Sd, status: []const u8) void {
    const running = std.mem.find(u8, status, "\"BackendState\":\"Running\"") != null;
    _ = std.c.pthread_mutex_lock(&lock);
    defer _ = std.c.pthread_mutex_unlock(&lock);
    if (node != sd) return;
    running_at = if (running) nowMs() else null;
}

fn runningFresh(sd: Sd) bool {
    _ = std.c.pthread_mutex_lock(&lock);
    defer _ = std.c.pthread_mutex_unlock(&lock);
    if (node != sd) return false;
    const at = running_at orelse return false;
    return nowMs() - at <= running_fresh_ms;
}

test "logout-only node never carries traffic, even when Running" {
    defer {
        node = null;
        running_at = null;
        logout_only = false;
    }
    publishNode(7, true);
    try std.testing.expectEqual(@as(?Sd, 7), current(.lifecycle));
    try std.testing.expectEqual(null, current(.traffic));
    noteStatus(7, "{\"BackendState\":\"Running\"}");
    try std.testing.expectEqual(null, runningNode());
    try std.testing.expectEqual(null, get200(std.testing.allocator, "https://peer.example", 100));

    publishNode(8, false);
    noteStatus(8, "{\"BackendState\":\"Running\"}");
    try std.testing.expectEqual(@as(?Sd, 8), runningNode());
}

fn nowMs() i64 {
    var ts: std.c.timespec = undefined;
    if (std.c.clock_gettime(.MONOTONIC, &ts) != 0) return 0;
    return @as(i64, ts.sec) * 1000 + @divTrunc(@as(i64, ts.nsec), 1_000_000);
}

/// A pipe whose reader thread copies each line to logcat. Returns the write end, or -1.
/// The process's stderr goes there too: Android discards it, and it is where the Go
/// runtime writes a panic before it aborts.
fn startLogPipe() c_int {
    var fds: [2]c_int = undefined;
    if (std.c.pipe(&fds) != 0) return -1;
    const thread = std.Thread.spawn(.{}, logMain, .{fds[0]}) catch {
        _ = std.c.close(fds[0]);
        _ = std.c.close(fds[1]);
        return -1;
    };
    thread.detach();
    _ = std.c.dup2(fds[1], 2);
    return fds[1];
}

/// `line` with each URL (`http://` or `https://` up to the next blank) replaced by `<url>`,
/// written to `out`, which must be as long as `line` (the result never is longer). The node
/// writes the login URL to its log in three places (tsnet's login loop, which goes to stderr,
/// and two lines of the control client), and whoever opens it first can log the node in to
/// their own tailnet, while logcat is readable over adb and lands in shared bug reports.
fn redactUrls(out: []u8, line: []const u8) []const u8 {
    const marker = "<url>";
    var n: usize = 0;
    var i: usize = 0;
    while (i < line.len) {
        const rest = line[i..];
        if (std.ascii.startsWithIgnoreCase(rest, "http://") or std.ascii.startsWithIgnoreCase(rest, "https://")) {
            @memcpy(out[n..][0..marker.len], marker);
            n += marker.len;
            i += std.mem.findAny(u8, rest, " \t\r") orelse rest.len;
        } else {
            out[n] = line[i];
            n += 1;
            i += 1;
        }
    }
    return out[0..n];
}

fn logMain(fd: c_int) void {
    @import("pane").Trace.nameThread("velo-tslog", "");
    var buf: [4096]u8 = undefined;
    var shown: [4096]u8 = undefined;
    var len: usize = 0;
    var dropping_line = false;
    while (true) {
        if (len == buf.len) {
            // Never log a fragment: a URL or its token may straddle the boundary.
            dropping_line = true;
            len = 0;
        }
        const n = std.c.read(fd, buf[len..].ptr, buf.len - len);
        if (n <= 0) return;
        len += @intCast(n);
        var start_at: usize = 0;
        while (std.mem.findScalarPos(u8, buf[0..len], start_at, '\n')) |nl| {
            if (!dropping_line) jni.log(.debug, "tailscale: {s}", .{redactUrls(&shown, buf[start_at..nl])});
            dropping_line = false;
            start_at = nl + 1;
        }
        std.mem.copyForwards(u8, &buf, buf[start_at..len]);
        len -= start_at;
    }
}

test "redactUrls: the login URL of the node's own log lines does not reach logcat" {
    var buf: [256]u8 = undefined;
    // The lines tailscale.com v1.104.4 writes with the URL: tsnet's login loop (to stderr, so
    // with a date), and control's "AuthURL is" and "control says to open URL".
    try std.testing.expectEqualStrings(
        "2026/11/26 10:00:00 To start this tsnet server, restart with TS_AUTHKEY set, or go to: <url>",
        redactUrls(&buf, "2026/11/26 10:00:00 To start this tsnet server, restart with TS_AUTHKEY set, or go to: https://login.tailscale.com/a/1a2b3c4d5e6f"),
    );
    try std.testing.expectEqualStrings("control: AuthURL is <url>", redactUrls(&buf, "control: AuthURL is https://login.tailscale.com/a/1a2b3c4d5e6f"));
    try std.testing.expectEqualStrings(
        // A URL ends at a blank, so the ";" after it goes too: better that than a URL cut short.
        "netmap: control says to open URL <url> no popBrowser func",
        redactUrls(&buf, "netmap: control says to open URL https://login.tailscale.com/a/1a2b3c4d5e6f; no popBrowser func"),
    );
}

test "redactUrls: a plain http URL and every URL on a line go; a line without one stays" {
    var buf: [256]u8 = undefined;
    try std.testing.expectEqualStrings("a <url> b <url>", redactUrls(&buf, "a http://login.example/x b https://login.example/y"));
    try std.testing.expectEqualStrings("register at <url>", redactUrls(&buf, "register at HtTpS://hs.example/register/sample"));
    try std.testing.expectEqualStrings("<url>", redactUrls(&buf, "https://x"));
    try std.testing.expectEqualStrings("magicsock: 3 peers, derp home is 1", redactUrls(&buf, "magicsock: 3 peers, derp home is 1"));
    try std.testing.expectEqualStrings("", redactUrls(&buf, ""));
    // The scheme word alone is not a URL.
    try std.testing.expectEqualStrings("https is a scheme", redactUrls(&buf, "https is a scheme"));
}

test "redactUrls: the result is never longer than the line, so a buffer of the line's size is enough" {
    var buf: [7]u8 = undefined;
    try std.testing.expectEqualStrings("<url>", redactUrls(&buf, "http://"));
}

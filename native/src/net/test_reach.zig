//! Host tests for net/Reach.zig: the addresses a locator that names no port is tried on,
//! which of them is kept, the one timeout they share (`Ports.zig`), and what bounds a
//! locator with one address (#870). Run:
//!   zig test native/src/net/test_reach.zig -lc
//! The addresses here are `http` ones whose two ports a `Dialer` hands out, each to a
//! server of the test: nothing unprivileged can listen on 443, and no port is left to this
//! host's network. The last test goes through TLS as the core does: it needs `openssl` and
//! `python3` on PATH (testdata/tls_chains.sh makes the chain, a python3 script serves it).
const std = @import("std");
const testing = std.testing;
const gpa = testing.allocator;
const io = testing.io;
const conn_mod = @import("Conn.zig");
const endpoint_mod = @import("Endpoint.zig");
const reach_mod = @import("Reach.zig");
const ws = @import("WebSocket.zig");
const ScratchDir = @import("test_net.zig").ScratchDir;

const WebSocket = ws.WebSocket;
const path = "/api/control";
const subprotocol = "rex.control.v1";
/// What a Rex server of these tests answers the hello with: under 126 bytes, one frame.
const welcome = "{\"type\":\"welcome\",\"protocol\":\"rex.control.v1\",\"client\":{\"id\":\"client:test\"},\"reconnect_token\":\"\"}";

/// One timeout of a selection in these tests: short, so that they end quickly. An address
/// that says nothing for half of it gives way to the next.
const timeout_ms: u32 = 600;
const silent_ms: u32 = timeout_ms / 2;
/// The time of a dial through TLS that has an answer to wait for: it ends as the answer comes, so a busy machine, where
/// the handshake alone can take longer than `timeout_ms`, gets the time it needs (#1375).
const answered_ms: u32 = 10 * timeout_ms;
/// The same where the first address stays silent: half of it is waited out.
const half_waited_ms: u32 = 4 * timeout_ms;
/// The two ports of the `http` addresses here: the one `http://127.0.0.1` has, and 17297
/// standing in for 7297.
const port_a: u16 = 80;
const port_b: u16 = 17297;
/// A locator that names no port: `port_a`, then `port_b` (`twoPorts`).
const locator = "http://127.0.0.1";

// ---- The addresses ----

fn expectAddresses(expected: []const []const u8, actual: []const []const u8) !void {
    try testing.expectEqual(expected.len, actual.len);
    for (expected, actual) |want, got| try testing.expectEqualStrings(want, got);
}

test "addresses: an https address that names no port is itself, then the same host on 7297" {
    var out: reach_mod.Addresses = .{};
    try reach_mod.addresses("https://rex.example.ts.net", null, &out);
    try expectAddresses(&.{ "https://rex.example.ts.net", "https://rex.example.ts.net:7297" }, out.all());
    // A bare host is tried as it was given first; the later address spells the scheme out.
    try reach_mod.addresses("rex.example.ts.net", null, &out);
    try expectAddresses(&.{ "rex.example.ts.net", "https://rex.example.ts.net:7297" }, out.all());
    try reach_mod.addresses("HTTPS://Rex.Example.ts.net/", null, &out);
    try expectAddresses(&.{ "HTTPS://Rex.Example.ts.net/", "https://Rex.Example.ts.net:7297" }, out.all());
    try reach_mod.addresses("https://[2001:db8::1]/", null, &out);
    try expectAddresses(&.{ "https://[2001:db8::1]/", "https://[2001:db8::1]:7297" }, out.all());
}

test "addresses: an address that names its port, http, ssh and a socket path have the one address" {
    var out: reach_mod.Addresses = .{};
    // 443 typed is 443 alone: the next port is tried for an address that names none.
    for ([_][]const u8{ "https://rex.example.ts.net:443", "https://rex.example.ts.net:8443", "http://127.0.0.1", "ssh://me@rex.example.ts.net", "/tmp/rex.sock", "unix:///tmp/rex.sock" }) |one| {
        try reach_mod.addresses(one, null, &out);
        try expectAddresses(&.{one}, out.all());
    }
    try testing.expectError(error.BadLocator, reach_mod.addresses("ftp://h", null, &out));
}

// ---- Servers and the network ----

/// What a server of these tests does with its one connection.
const Behaviour = enum {
    /// Takes the connection and says nothing.
    silent,
    /// A server that is not Rex: the upgrade gets a 404.
    refuse,
    /// Completes the upgrade and says nothing after the hello.
    mute,
    /// Says something that is not a welcome.
    other,
    /// Rex: the welcome after the hello.
    rex,
    /// Rex, whose welcome comes after twice the test's timeout.
    late,
    /// Rex, whose welcome comes after half the test's timeout: late, within the reach's time.
    slow,
    /// Rex, which says "later" twice the test's timeout after its welcome.
    rex_and_later,
};

fn readSome(fd: std.posix.fd_t, out: []u8) ?usize {
    const n = std.c.read(fd, out.ptr, out.len);
    return if (n <= 0) null else @intCast(n);
}

fn writeAll(fd: std.posix.fd_t, bytes: []const u8) void {
    var rest = bytes;
    while (rest.len > 0) {
        const n = std.c.write(fd, rest.ptr, rest.len);
        if (n <= 0) return;
        rest = rest[@intCast(n)..];
    }
}

/// Reads until the other end closes.
fn drain(fd: std.posix.fd_t) void {
    var byte: [1]u8 = undefined;
    while (readSome(fd, &byte)) |_| {}
}

/// One unmasked text frame (under 126 bytes), as a server sends it.
fn sendText(fd: std.posix.fd_t, text: []const u8) void {
    var frame: [2 + 125]u8 = undefined;
    frame[0] = 0x81;
    frame[1] = @intCast(text.len);
    @memcpy(frame[2..][0..text.len], text);
    writeAll(fd, frame[0 .. 2 + text.len]);
}

/// A connected TCP socket to 127.0.0.1:`port`.
fn connectTo(port: u16) !std.Io.net.Stream {
    const address: std.Io.net.IpAddress = .{ .ip4 = .loopback(port) };
    return address.connect(io, .{ .mode = .stream });
}

/// A server on 127.0.0.1 for one connection, on its own thread: it plays `behaviour` and
/// keeps the first frame it was sent, the hello. Gives up after 5 s when no client comes.
const Peer = struct {
    server: std.Io.net.Server,
    behaviour: Behaviour,
    thread: std.Thread = undefined,
    hello: [256]u8 = undefined,
    hello_len: usize = 0,

    fn start(self: *Peer, behaviour: Behaviour) !void {
        const address: std.Io.net.IpAddress = .{ .ip4 = .loopback(0) };
        self.* = .{ .server = try address.listen(io, .{}), .behaviour = behaviour };
        errdefer self.server.deinit(io);
        self.thread = try std.Thread.spawn(.{}, run, .{self});
    }

    fn run(self: *Peer) void {
        self.serve() catch {};
    }

    fn serve(self: *Peer) !void {
        var fds = [_]std.posix.pollfd{.{ .fd = self.server.socket.handle, .events = std.posix.POLL.IN, .revents = 0 }};
        if ((std.posix.poll(&fds, 5000) catch 0) == 0) return;
        const stream = self.server.accept(io) catch return;
        defer stream.close(io);
        return self.serveOn(stream.socket.handle);
    }

    /// Plays `behaviour` on the connected socket `fd`: the connection `serve` took, or the
    /// stream a login handed over (`Login`). The socket is closed by whoever gave it.
    fn serveOn(self: *Peer, fd: std.posix.fd_t) !void {
        // A read gives up after 5 s, so a client a test lost track of cannot hold the thread.
        const patience = std.posix.timeval{ .sec = 5, .usec = 0 };
        std.posix.setsockopt(fd, std.posix.SOL.SOCKET, std.posix.SO.RCVTIMEO, std.mem.asBytes(&patience)) catch {};
        if (self.behaviour == .silent) return drain(fd);

        // The upgrade request.
        var head: [4096]u8 = undefined;
        var head_len: usize = 0;
        while (std.mem.find(u8, head[0..head_len], "\r\n\r\n") == null) {
            const n = readSome(fd, head[head_len..]) orelse return;
            head_len += n;
        }
        if (self.behaviour == .refuse) return writeAll(fd, "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n");
        var key: []const u8 = "";
        var lines = std.mem.splitSequence(u8, head[0..head_len], "\r\n");
        while (lines.next()) |line| {
            const name = "Sec-WebSocket-Key:";
            if (std.ascii.startsWithIgnoreCase(line, name)) key = std.mem.trim(u8, line[name.len..], " ");
        }
        var accept: [28]u8 = undefined;
        ws.acceptKey(key, &accept);
        var response: [256]u8 = undefined;
        writeAll(fd, try std.fmt.bufPrint(&response, "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: {s}\r\nSec-WebSocket-Protocol: {s}\r\n\r\n", .{ &accept, subprotocol }));

        // The hello: one masked frame.
        var frame: [1024]u8 = undefined;
        var frame_len: usize = 0;
        while (true) {
            if (frame_len >= 2) {
                if (ws.decodeHeader(frame[0..frame_len])) |header| {
                    const len: usize = @intCast(header.len);
                    if (frame_len >= header.header_len + len) {
                        const payload = frame[header.header_len..][0..len];
                        for (payload, 0..) |*byte, i| byte.* ^= header.mask[i & 3];
                        @memcpy(self.hello[0..len], payload);
                        self.hello_len = len;
                        break;
                    }
                }
            }
            const n = readSome(fd, frame[frame_len..]) orelse return;
            frame_len += n;
        }

        switch (self.behaviour) {
            .mute => drain(fd),
            .rex => {
                sendText(fd, welcome);
                drain(fd);
            },
            .other => {
                sendText(fd, "{\"type\":\"other\"}");
                drain(fd);
            },
            .late => {
                std.Io.sleep(io, .fromMilliseconds(2 * timeout_ms), .awake) catch {};
                sendText(fd, welcome);
                drain(fd);
            },
            .slow => {
                std.Io.sleep(io, .fromMilliseconds(silent_ms), .awake) catch {};
                sendText(fd, welcome);
                drain(fd);
            },
            .rex_and_later => {
                sendText(fd, welcome);
                std.Io.sleep(io, .fromMilliseconds(2 * timeout_ms), .awake) catch {};
                sendText(fd, "later");
                drain(fd);
            },
            .silent, .refuse => unreachable,
        }
    }

    /// Waits for the server thread and closes the listener; returns the hello it kept
    /// ("" when no client came: the thread's wait is ended by a connection of the test).
    fn finish(self: *Peer) []const u8 {
        var fds = [_]std.posix.pollfd{.{ .fd = self.server.socket.handle, .events = std.posix.POLL.IN, .revents = 0 }};
        if ((std.posix.poll(&fds, 0) catch 0) == 0) {
            if (connectTo(self.server.socket.address.getPort())) |wake| wake.close(io) else |_| {}
        }
        self.thread.join();
        self.server.deinit(io);
        return self.hello[0..self.hello_len];
    }
};

/// Stands in for the app's SSH pool (`sys/ssh.zig`), which gives a login no time of the
/// core's own: a question waits for the user as long as its dialog is up (#786). A dial
/// waits `login_ms`, the user's answer, then hands out one end of a socketpair whose other
/// end plays Rex (`Peer.serveOn`) from a thread of its own.
const Login = struct {
    login_ms: u32 = 0,
    /// The Rex behind the stream.
    rex: Peer = .{ .server = undefined, .behaviour = .rex },
    thread: ?std.Thread = null,

    fn net(self: *Login, reach_timeout_ms: u32) reach_mod.Net {
        return .{ .ssh = .{ .ctx = self, .dial = dial }, .reach_timeout_ms = reach_timeout_ms };
    }

    fn dial(ctx: ?*anyopaque, _: []const u8, problem: *conn_mod.SshProblem) anyerror!std.posix.fd_t {
        const self: *Login = @ptrCast(@alignCast(ctx.?));
        problem.* = .{};
        std.Io.sleep(io, .fromMilliseconds(self.login_ms), .awake) catch {};
        var fds: [2]std.posix.fd_t = undefined;
        if (std.c.socketpair(std.posix.AF.UNIX, std.posix.SOCK.STREAM, 0, &fds) != 0) return error.SystemResources;
        self.thread = std.Thread.spawn(.{}, serve, .{ &self.rex, fds[1] }) catch |err| {
            _ = std.c.close(fds[0]);
            _ = std.c.close(fds[1]);
            return err;
        };
        return fds[0];
    }

    /// Rex on its end of the stream, which is closed when the connection ends.
    fn serve(rex: *Peer, fd: std.posix.fd_t) void {
        defer _ = std.c.close(fd);
        rex.serveOn(fd) catch {};
    }

    /// Waits for Rex, once the connection ended; the hello it kept.
    fn finish(self: *Login) []const u8 {
        if (self.thread) |t| t.join();
        self.thread = null;
        return self.rex.hello[0..self.rex.hello_len];
    }
};

/// The ports `twoPorts` hands out, as `Network.ports` last said.
var two_ports = [2]u16{ port_a, port_b };

/// The two ports of the addresses here, whichever the kind (the core's own rule gives
/// `http` one port).
fn twoPorts(_: endpoint_mod.Kind) []const u16 {
    return &two_ports;
}

/// Stands in for the network where it comes to ports: each port asked for is recorded,
/// with the time the dial was given, and answered as the test said. No port is left to
/// this host's network, which may hold a real 443 or 7297.
const Network = struct {
    const What = union(enum) {
        /// Nothing listens there.
        closed,
        /// A connection to a server of the test, on 127.0.0.1.
        server: u16,
        /// As the tailnet node's dial to a peer that is off: it gives up after the time it
        /// was given.
        off,
        /// The host's name does not resolve: the phone's own failure.
        no_name,
    };

    what: [2]What = .{ .closed, .closed },
    /// The ports of the two addresses; the defaults are those of `locator`.
    ports: [2]u16 = .{ port_a, port_b },
    asked: [8]u16 = undefined,
    given: [8]u32 = undefined,
    asked_len: usize = 0,

    fn net(self: *Network) reach_mod.Net {
        two_ports = self.ports;
        return .{ .dialer = .{ .ctx = self, .dial = dial }, .candidates = twoPorts, .reach_timeout_ms = timeout_ms };
    }

    /// The ports asked for so far, in order.
    fn askedPorts(self: *const Network) []const u16 {
        return self.asked[0..self.asked_len];
    }

    fn dial(ctx: ?*anyopaque, _: []const u8, port: u16, given_ms: u32) anyerror!?std.posix.fd_t {
        const self: *Network = @ptrCast(@alignCast(ctx.?));
        self.asked[self.asked_len] = port;
        self.given[self.asked_len] = given_ms;
        self.asked_len += 1;
        const what: What = for (self.ports, self.what) |known, plan| {
            if (known == port) break plan;
        } else return error.ConnectionRefused;
        switch (what) {
            .closed => return error.ConnectionRefused,
            .no_name => return error.UnknownHostName,
            .off => {
                std.Io.sleep(io, .fromMilliseconds(given_ms), .awake) catch {};
                return error.TailnetDialFailed;
            },
            .server => |port_of_server| return (try connectTo(port_of_server)).socket.handle,
        }
    }
};

/// The protocol's greeting as these tests make it: "hello", then the welcome, which the
/// address must answer with to be kept. It counts the addresses it greeted, and keeps
/// the hooks a core has (`Handshake.connected`, `released`, `stopped`: `owned`).
const Greeting = struct {
    greeted: usize = 0,
    /// The connection `connected` was given, until `released` had it back.
    taken: ?*WebSocket = null,
    released: bool = false,
    /// Whether the owner gave up (`stopped`).
    stop: std.atomic.Value(bool) = .init(false),

    fn handshake(self: *Greeting) reach_mod.Handshake {
        return .{ .ctx = self, .path = path, .subprotocol = subprotocol, .greet = greet };
    }

    /// `handshake`, with the hooks by which a core ends a greeting (`Core.endGreeting`).
    fn owned(self: *Greeting) reach_mod.Handshake {
        var made = self.handshake();
        made.connected = connected;
        made.released = forget;
        made.stopped = stopped;
        return made;
    }

    fn greet(ctx: ?*anyopaque, sock: *WebSocket, _: []const u8) anyerror!void {
        const self: *Greeting = @ptrCast(@alignCast(ctx.?));
        self.greeted += 1;
        try sock.sendText("hello");
        const first = (try sock.recv()) orelse return error.ClosedBeforeAnswer;
        if (!std.mem.eql(u8, first.data, welcome)) return error.NotWelcome;
    }

    fn connected(ctx: ?*anyopaque, sock: *WebSocket) void {
        const self: *Greeting = @ptrCast(@alignCast(ctx.?));
        self.taken = sock;
    }

    fn forget(ctx: ?*anyopaque, sock: *WebSocket) void {
        const self: *Greeting = @ptrCast(@alignCast(ctx.?));
        self.released = self.taken == sock;
        self.taken = null;
    }

    fn stopped(ctx: ?*anyopaque) bool {
        const self: *Greeting = @ptrCast(@alignCast(ctx.?));
        return self.stop.load(.acquire);
    }
};

/// The boot clock now, in ms.
fn now() conn_mod.Deadline {
    return conn_mod.afterMs(io, 0);
}

/// That `waited` ms are about what the test expects: at least `least`, long before `most`.
fn expectWaited(waited: i64, least: i64, most: i64) !void {
    if (waited < least or waited >= most) {
        std.debug.print("waited {d} ms, not between {d} and {d}\n", .{ waited, least, most });
        return error.TestUnexpectedResult;
    }
}

/// The failure of a `dial` that was to fail. One that reached an address instead says so,
/// drops the connection and is an error.
fn theFailure(result: reach_mod.Result) !reach_mod.Failure {
    switch (result) {
        .failed => |failure| return failure,
        .reached => |reached| {
            std.debug.print("reached {s}, where nothing was to answer\n", .{reached.address});
            reached.ws.deinit();
            return error.TestUnexpectedResult;
        },
    }
}

/// The address reached by a `dial` that was to reach one. One that failed instead says
/// how, and is an error.
fn theReached(result: reach_mod.Result) !reach_mod.Reached {
    switch (result) {
        .reached => |reached| return reached,
        .failed => |failure| {
            var text: [reach_mod.Failure.sentence_len]u8 = undefined;
            std.debug.print("failed ({s}, {s}), where an address was to answer: {s}\n", .{ @errorName(failure.err), @tagName(failure.stage), failure.sentence(&text) orelse "" });
            return error.TestUnexpectedResult;
        },
    }
}

// ---- Which address is kept ----

test "the first address that answers is kept, and the next is asked only when it did not" {
    // Rex answers on the first address: it is kept at once, and the next is never asked.
    {
        var rex: Peer = undefined;
        try rex.start(.rex);
        errdefer _ = rex.finish();
        var net = Network{ .what = .{ .{ .server = rex.server.socket.address.getPort() }, .closed } };
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        const result = reach_mod.dial(gpa, io, locator, net.net(), greeting.handshake(), null, &found);
        try testing.expect(result == .reached);
        const reached = result.reached;
        errdefer reached.ws.deinit();
        try testing.expectEqualStrings(locator, reached.address);
        try testing.expectEqualSlices(u16, &.{port_a}, net.askedPorts());
        reached.ws.deinit();
        try testing.expectEqualStrings("hello", rex.finish());
    }

    // The first address does not answer as Rex does: the next is asked, and kept when it is Rex.
    var refusing: Peer = undefined;
    try refusing.start(.refuse);
    defer _ = refusing.finish();
    var mute: Peer = undefined;
    try mute.start(.mute);
    defer _ = mute.finish();
    var other: Peer = undefined;
    try other.start(.other);
    defer _ = other.finish();
    var silent: Peer = undefined;
    try silent.start(.silent);
    defer _ = silent.finish();
    const misses = [_]struct { name: []const u8, what: Network.What, waited_at_least: i64 }{
        .{ .name = "nothing listens", .what = .closed, .waited_at_least = 0 },
        .{ .name = "a web server", .what = .{ .server = refusing.server.socket.address.getPort() }, .waited_at_least = 0 },
        .{ .name = "mute after the upgrade", .what = .{ .server = mute.server.socket.address.getPort() }, .waited_at_least = silent_ms - 150 },
        .{ .name = "not a welcome", .what = .{ .server = other.server.socket.address.getPort() }, .waited_at_least = 0 },
        .{ .name = "silent", .what = .{ .server = silent.server.socket.address.getPort() }, .waited_at_least = silent_ms - 150 },
    };
    for (misses) |miss| {
        errdefer std.debug.print("first address: {s}\n", .{miss.name});
        var rex: Peer = undefined;
        try rex.start(.rex);
        errdefer _ = rex.finish();
        var net = Network{ .what = .{ miss.what, .{ .server = rex.server.socket.address.getPort() } } };
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        const started = now();
        const result = reach_mod.dial(gpa, io, locator, net.net(), greeting.handshake(), null, &found);
        try testing.expect(result == .reached);
        const reached = result.reached;
        errdefer reached.ws.deinit();
        // An address that says nothing gives way after half the time, not before.
        try expectWaited(now() - started, miss.waited_at_least, 4 * timeout_ms);
        try testing.expectEqualStrings("http://127.0.0.1:17297", reached.address);
        try testing.expectEqualSlices(u16, &.{ port_a, port_b }, net.askedPorts());
        reached.ws.deinit();
        try testing.expectEqualStrings("hello", rex.finish());
    }
}

test "the kept connection is no longer bound: it waits for its server as long as it takes" {
    var refusing: Peer = undefined;
    try refusing.start(.refuse);
    defer _ = refusing.finish();
    var slow: Peer = undefined;
    try slow.start(.rex_and_later);
    errdefer _ = slow.finish();
    var net = Network{ .what = .{ .{ .server = refusing.server.socket.address.getPort() }, .{ .server = slow.server.socket.address.getPort() } } };
    var greeting: Greeting = .{};
    var found: reach_mod.Addresses = .{};
    const result = reach_mod.dial(gpa, io, locator, net.net(), greeting.handshake(), null, &found);
    try testing.expect(result == .reached);
    const reached = result.reached;
    errdefer reached.ws.deinit();
    try testing.expect(reached.ws.conn.?.bound == null);
    // Twice the timeout of silence, which a bound connection would not have waited out.
    const later = (try reached.ws.recv()).?;
    try testing.expectEqualStrings("later", later.data);
    reached.ws.deinit();
    try testing.expectEqualStrings("hello", slow.finish());
}

// ---- A locator with one address (#870) ----

/// The address that names its port here: the one `http://127.0.0.1` has on `port_b`.
const one_address = "http://127.0.0.1:17297";

test "a locator with one address is given up at the reach's time too: a server that takes the connection and never answers the upgrade" {
    // An address that names its port, although the ports here are two.
    {
        var silent: Peer = undefined;
        try silent.start(.silent);
        defer _ = silent.finish();
        var net = Network{ .what = .{ .closed, .{ .server = silent.server.socket.address.getPort() } } };
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        const started = now();
        const failure = try theFailure(reach_mod.dial(gpa, io, one_address, net.net(), greeting.handshake(), null, &found));
        try testing.expectEqual(@as(anyerror, error.Timeout), failure.err);
        try testing.expectEqual(conn_mod.Stage.upgrade, failure.stage);
        try testing.expect(!failure.in_greet);
        try testing.expectEqual(@as(usize, 0), greeting.greeted);
        // The address is the one that was tried, and the only one.
        try testing.expectEqualStrings(one_address, failure.address);
        try expectAddresses(&.{one_address}, failure.tried);
        try testing.expectEqualSlices(u16, &.{port_b}, net.askedPorts());
        // The dial was given what the bound leaves, the reach's own time, not a dial's ten seconds.
        try testing.expect(net.given[0] > timeout_ms - 50 and net.given[0] <= timeout_ms);
        try expectWaited(now() - started, timeout_ms - 150, 2 * timeout_ms);
        var text: [reach_mod.Failure.sentence_len]u8 = undefined;
        try testing.expectEqualStrings("the server at 127.0.0.1:17297 did not answer the upgrade (Timeout)", failure.sentence(&text).?);
    }
    // An http address without a port, by the core's own rule: 80 alone, the same.
    {
        var silent: Peer = undefined;
        try silent.start(.silent);
        defer _ = silent.finish();
        var net = Network{ .what = .{ .{ .server = silent.server.socket.address.getPort() }, .closed } };
        var plain = net.net();
        plain.candidates = null;
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        const started = now();
        const failure = try theFailure(reach_mod.dial(gpa, io, locator, plain, greeting.handshake(), null, &found));
        try testing.expectEqual(@as(anyerror, error.Timeout), failure.err);
        try testing.expectEqualStrings(locator, failure.address);
        try expectAddresses(&.{locator}, failure.tried);
        try testing.expectEqualSlices(u16, &.{80}, net.askedPorts());
        try expectWaited(now() - started, timeout_ms - 150, 2 * timeout_ms);
        var text: [reach_mod.Failure.sentence_len]u8 = undefined;
        try testing.expectEqualStrings("the server at 127.0.0.1:80 did not answer the upgrade (Timeout)", failure.sentence(&text).?);
    }
    // A socket path, on the system network: its server never takes the connection.
    {
        var scratch: ScratchDir = .{};
        try scratch.init();
        defer scratch.deinit();
        var text: [96]u8 = undefined;
        const sock_path = try std.fmt.bufPrint(&text, "{s}/rex.sock", .{scratch.path()});
        const address = try std.Io.net.UnixAddress.init(sock_path);
        var listener = try address.listen(io, .{});
        defer listener.deinit(io);
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        const started = now();
        const failure = try theFailure(reach_mod.dial(gpa, io, sock_path, .{ .reach_timeout_ms = timeout_ms }, greeting.handshake(), null, &found));
        try testing.expectEqual(@as(anyerror, error.Timeout), failure.err);
        try testing.expectEqual(conn_mod.Stage.upgrade, failure.stage);
        try testing.expectEqualStrings(sock_path, failure.address);
        try expectAddresses(&.{sock_path}, failure.tried);
        try expectWaited(now() - started, timeout_ms - 150, 2 * timeout_ms);
    }
}

test "a locator with one address is given up at the reach's time to the end of its greeting: a welcome that comes later is not waited for, and one within it is kept" {
    // Rex, whose welcome comes after twice the reach's time: the dial ends at the time, in the greeting.
    {
        var late: Peer = undefined;
        try late.start(.late);
        errdefer _ = late.finish();
        var net = Network{ .what = .{ .closed, .{ .server = late.server.socket.address.getPort() } } };
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        const started = now();
        const failure = try theFailure(reach_mod.dial(gpa, io, one_address, net.net(), greeting.handshake(), null, &found));
        try testing.expectEqual(@as(anyerror, error.Timeout), failure.err);
        try testing.expect(failure.in_greet);
        try testing.expectEqual(@as(usize, 1), greeting.greeted);
        try expectAddresses(&.{one_address}, failure.tried);
        try expectWaited(now() - started, timeout_ms - 150, 2 * timeout_ms);
        var text: [reach_mod.Failure.sentence_len]u8 = undefined;
        try testing.expectEqualStrings("the server at 127.0.0.1:17297 did not answer the greeting (Timeout)", failure.sentence(&text).?);
        // The hello was had: only its answer was late.
        try testing.expectEqualStrings("hello", late.finish());
    }
    // Rex, whose welcome comes after half the reach's time: kept, and no longer bound from then.
    {
        var slow: Peer = undefined;
        try slow.start(.slow);
        errdefer _ = slow.finish();
        var net = Network{ .what = .{ .closed, .{ .server = slow.server.socket.address.getPort() } } };
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        const started = now();
        const reached = try theReached(reach_mod.dial(gpa, io, one_address, net.net(), greeting.handshake(), null, &found));
        errdefer reached.ws.deinit();
        // Late, within the reach's time: waited for.
        try expectWaited(now() - started, silent_ms - 150, 2 * timeout_ms);
        try testing.expectEqualStrings(one_address, reached.address);
        // The bound ended at the answer: the kept connection waits for its server as long as it takes.
        try testing.expect(reached.ws.conn.?.bound == null);
        reached.ws.deinit();
        try testing.expectEqualStrings("hello", slow.finish());
    }
}

test "an ssh login is not given up at the reach's time: a login longer than it still reaches its server" {
    // A login that asked its question and waits for the user, as the pool does (#786): twice
    // the reach's time here. A bound taken before the login would be up when the stream came,
    // and the Rex server behind it, which answers at once, would be said not to have answered
    // the upgrade.
    var login: Login = .{ .login_ms = 2 * timeout_ms };
    var problem: conn_mod.SshProblem = .{};
    var greeting: Greeting = .{};
    var found: reach_mod.Addresses = .{};
    const started = now();
    const reached = try theReached(reach_mod.dial(gpa, io, "ssh://me@rex.example", login.net(timeout_ms), greeting.handshake(), &problem, &found));
    errdefer reached.ws.deinit();
    try testing.expectEqualStrings("ssh://me@rex.example", reached.address);
    // The login was no failure, and explained none.
    try testing.expectEqualStrings("", problem.code());
    try expectWaited(now() - started, 2 * timeout_ms - 150, 4 * timeout_ms);
    try testing.expectEqual(@as(usize, 1), greeting.greeted);
    reached.ws.deinit();
    try testing.expectEqualStrings("hello", login.finish());
}

test "several addresses are as before: one that takes the connection and says nothing gives way at its share of the time, and the next is reached" {
    var silent: Peer = undefined;
    try silent.start(.silent);
    defer _ = silent.finish();
    var rex: Peer = undefined;
    try rex.start(.rex);
    errdefer _ = rex.finish();
    var net = Network{ .what = .{ .{ .server = silent.server.socket.address.getPort() }, .{ .server = rex.server.socket.address.getPort() } } };
    var greeting: Greeting = .{};
    var found: reach_mod.Addresses = .{};
    const started = now();
    const reached = try theReached(reach_mod.dial(gpa, io, locator, net.net(), greeting.handshake(), null, &found));
    errdefer reached.ws.deinit();
    try testing.expectEqualStrings("http://127.0.0.1:17297", reached.address);
    try testing.expectEqualSlices(u16, &.{ port_a, port_b }, net.askedPorts());
    // The address that says nothing has half the time, not the whole: each dial is given half
    // (what is left of it, for the second: a few ms less).
    try testing.expect(net.given[0] > silent_ms - 50 and net.given[0] <= silent_ms);
    try testing.expect(net.given[1] > silent_ms - 50 and net.given[1] <= silent_ms);
    try expectWaited(now() - started, silent_ms - 150, 2 * timeout_ms);
    try testing.expectEqual(@as(usize, 1), greeting.greeted);
    reached.ws.deinit();
    try testing.expectEqualStrings("hello", rex.finish());
}

// ---- What is reported, and the one timeout ----

test "when no address answers, the last failure is the one reported, unless it only says that nothing listens" {
    // Both are web servers: the last one's refusal.
    {
        var first: Peer = undefined;
        try first.start(.refuse);
        defer _ = first.finish();
        var second: Peer = undefined;
        try second.start(.refuse);
        defer _ = second.finish();
        var net = Network{ .what = .{ .{ .server = first.server.socket.address.getPort() }, .{ .server = second.server.socket.address.getPort() } } };
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        const failure = (reach_mod.dial(gpa, io, locator, net.net(), greeting.handshake(), null, &found)).failed;
        try testing.expectEqual(@as(anyerror, error.UpgradeRejected), failure.err);
        try testing.expectEqual(@as(u16, 404), failure.http_status);
        try testing.expect(!failure.in_greet);
    }
    // Nothing listens on either.
    {
        var net = Network{};
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        const failure = (reach_mod.dial(gpa, io, locator, net.net(), greeting.handshake(), null, &found)).failed;
        try testing.expectEqual(@as(anyerror, error.ConnectionRefused), failure.err);
        try testing.expectEqualSlices(u16, &.{ port_a, port_b }, net.askedPorts());
    }
    // The first address stays silent, and nothing listens on the second: the silence is what went wrong.
    {
        var silent: Peer = undefined;
        try silent.start(.silent);
        defer _ = silent.finish();
        var net = Network{ .what = .{ .{ .server = silent.server.socket.address.getPort() }, .closed } };
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        const failure = (reach_mod.dial(gpa, io, locator, net.net(), greeting.handshake(), null, &found)).failed;
        try testing.expectEqual(@as(anyerror, error.Timeout), failure.err);
    }
    // The first address says something that is not a welcome; nothing listens on the second.
    {
        var other: Peer = undefined;
        try other.start(.other);
        defer _ = other.finish();
        var net = Network{ .what = .{ .{ .server = other.server.socket.address.getPort() }, .closed } };
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        const failure = (reach_mod.dial(gpa, io, locator, net.net(), greeting.handshake(), null, &found)).failed;
        try testing.expectEqual(@as(anyerror, error.NotWelcome), failure.err);
        try testing.expect(failure.in_greet);
    }
}

test "all tries share one timeout: a host that never answers is given up after it, not after twice" {
    // Both addresses take the connection and say nothing.
    {
        var first: Peer = undefined;
        try first.start(.silent);
        defer _ = first.finish();
        var second: Peer = undefined;
        try second.start(.silent);
        defer _ = second.finish();
        var net = Network{ .what = .{ .{ .server = first.server.socket.address.getPort() }, .{ .server = second.server.socket.address.getPort() } } };
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        const started = now();
        const result = reach_mod.dial(gpa, io, locator, net.net(), greeting.handshake(), null, &found);
        try testing.expectEqual(@as(anyerror, error.Timeout), result.failed.err);
        try testing.expectEqualSlices(u16, &.{ port_a, port_b }, net.askedPorts());
        try expectWaited(now() - started, timeout_ms - 150, 2 * timeout_ms);
    }
    // As through the tailnet node, a peer that is off: each dial is given half the time.
    {
        var net = Network{ .what = .{ .off, .off } };
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        const started = now();
        const result = reach_mod.dial(gpa, io, locator, net.net(), greeting.handshake(), null, &found);
        try testing.expectEqual(@as(anyerror, error.TailnetDialFailed), result.failed.err);
        try testing.expectEqualSlices(u16, &.{ port_a, port_b }, net.askedPorts());
        // Each dial is given half the time (what is left of it, for the second: a few ms less).
        try testing.expect(net.given[0] > silent_ms - 50 and net.given[0] <= silent_ms);
        try testing.expect(net.given[1] > silent_ms - 50 and net.given[1] <= silent_ms);
        try expectWaited(now() - started, timeout_ms - 150, 2 * timeout_ms);
    }
}

test "a failure that is the phone's own ends the tries: no other address is asked" {
    var rex: Peer = undefined;
    try rex.start(.rex);
    errdefer _ = rex.finish();
    var net = Network{ .what = .{ .no_name, .{ .server = rex.server.socket.address.getPort() } } };
    var greeting: Greeting = .{};
    var found: reach_mod.Addresses = .{};
    const result = reach_mod.dial(gpa, io, locator, net.net(), greeting.handshake(), null, &found);
    try testing.expectEqual(@as(anyerror, error.UnknownHostName), result.failed.err);
    try testing.expectEqual(conn_mod.Stage.dial, result.failed.stage);
    try testing.expectEqualSlices(u16, &.{port_a}, net.askedPorts());
    // The address was never tried: the phone could not name it, and no port was.
    var text: [reach_mod.Failure.sentence_len]u8 = undefined;
    try testing.expectEqualStrings("the phone could not look up the name of 127.0.0.1:80 (UnknownHostName)", result.failed.sentence(&text).?);
    try testing.expectEqualStrings("", rex.finish());
}

test "a name the phone cannot look up in time is not an address that did not answer" {
    // The system network, with none of the time left: the lookup runs out before any port is
    // connected, as on a phone whose DNS gets no answer, and the name is not had in time on
    // the second port either. No address answered, because none was asked.
    //
    // Each lookup runs on a thread of its own (`Lookup.zig`), which the waiter leaves when
    // its time is up; the thread drops the answer and frees itself once the resolver
    // answers. The lookups are given the page allocator, so that one still resolving when
    // this test ends is not the test's leak.
    const net = reach_mod.Net{ .candidates = twoPorts, .reach_timeout_ms = 0 };
    var greeting: Greeting = .{};
    var found: reach_mod.Addresses = .{};
    const got = reach_mod.dial(std.heap.page_allocator, io, "http://rex.example.ts.net", net, greeting.handshake(), null, &found).failed;
    try testing.expectEqual(@as(anyerror, error.NameLookupTimedOut), got.err);
    try testing.expectEqual(conn_mod.Stage.dial, got.stage);
    try testing.expectEqualStrings("http://rex.example.ts.net:17297", got.address);
    try expectAddresses(&.{ "http://rex.example.ts.net", "http://rex.example.ts.net:17297" }, got.tried);
    var text: [reach_mod.Failure.sentence_len]u8 = undefined;
    try testing.expectEqualStrings("the phone could not look up the name of rex.example.ts.net:17297 (NameLookupTimedOut); port 80 was tried too", got.sentence(&text).?);
}

test "a stop while an address is greeted is obeyed at once: the owner has the connection back, and no other address is asked" {
    var mute: Peer = undefined;
    try mute.start(.mute);
    defer _ = mute.finish();
    var rex: Peer = undefined;
    try rex.start(.rex);
    errdefer _ = rex.finish();
    var net = Network{ .what = .{ .{ .server = mute.server.socket.address.getPort() }, .{ .server = rex.server.socket.address.getPort() } } };
    var greeting: Greeting = .{};
    var found: reach_mod.Addresses = .{};
    // The owner gives up while the first address has the hello and says nothing (as
    // `Core.destroy` does while the welcome is waited for): it shuts the connection it
    // was told of down, and says it stopped.
    const Owner = struct {
        fn giveUp(owner: *Greeting) void {
            while (@atomicLoad(?*WebSocket, &owner.taken, .acquire) == null) std.Io.sleep(io, .fromMilliseconds(5), .awake) catch {};
            std.Io.sleep(io, .fromMilliseconds(20), .awake) catch {};
            owner.stop.store(true, .release);
            owner.taken.?.conn.?.shutdown();
        }
    };
    const owner = try std.Thread.spawn(.{}, Owner.giveUp, .{&greeting});
    const started = now();
    const result = reach_mod.dial(gpa, io, locator, net.net(), greeting.owned(), null, &found);
    owner.join();
    try testing.expectEqual(@as(anyerror, error.Canceled), result.failed.err);
    // Given back before it was dropped, long before the address's share of the time, and
    // the Rex on the next address is not asked: what is reached after a stop is not kept.
    try testing.expect(greeting.released and greeting.taken == null);
    try testing.expectEqualSlices(u16, &.{port_a}, net.askedPorts());
    try expectWaited(now() - started, 0, silent_ms - 150);
    try testing.expectEqualStrings("", rex.finish());
}

// ---- What the failure says: how far the connection got (#798) ----

/// `Failure.sentence` of the failure `dial` returned for `locator` over `net`, and the
/// failure itself.
const Said = struct { failure: reach_mod.Failure, sentence: []const u8 };

fn dialAndSay(net: reach_mod.Net, at: []const u8, text: *[reach_mod.Failure.sentence_len]u8, found: *reach_mod.Addresses) Said {
    var greeting: Greeting = .{};
    const failure = (reach_mod.dial(gpa, io, at, net, greeting.handshake(), null, found)).failed;
    return .{ .failure = failure, .sentence = failure.sentence(text) orelse "" };
}

test "a failure says how far the connection got, at which port, and which other port was tried" {
    // An `https` address that names none of its ports (`Ports.candidates`).
    const at = "https://rex.example.ts.net";
    const second = "https://rex.example.ts.net:7297";
    var text: [reach_mod.Failure.sentence_len]u8 = undefined;

    // Nothing listens on either port: the last address's refusal, which names the first.
    {
        var net = Network{ .ports = .{ 443, 7297 } };
        var found: reach_mod.Addresses = .{};
        const got = dialAndSay(net.net(), at, &text, &found);
        try testing.expectEqual(@as(anyerror, error.ConnectionRefused), got.failure.err);
        try testing.expectEqual(conn_mod.Stage.dial, got.failure.stage);
        try testing.expectEqualStrings(second, got.failure.address);
        try expectAddresses(&.{ at, second }, got.failure.tried);
        try testing.expectEqualStrings("nothing answered at rex.example.ts.net:7297 (ConnectionRefused); port 443 was tried too", got.sentence);
    }
    // An address that names its port is tried once: there is no other port to tell of.
    {
        var net = Network{};
        var found: reach_mod.Addresses = .{};
        const got = dialAndSay(net.net(), "https://rex.example.com:8443", &text, &found);
        try testing.expectEqual(conn_mod.Stage.dial, got.failure.stage);
        try testing.expectEqualStrings("nothing answered at rex.example.com:8443 (ConnectionRefused)", got.sentence);
        try expectAddresses(&.{"https://rex.example.com:8443"}, got.failure.tried);
    }
    // As through the tailnet node, a peer that is off: each dial gives up at its share of
    // the time.
    {
        var net = Network{ .ports = .{ 443, 7297 }, .what = .{ .off, .off } };
        var found: reach_mod.Addresses = .{};
        const got = dialAndSay(net.net(), at, &text, &found);
        try testing.expectEqual(@as(anyerror, error.TailnetDialFailed), got.failure.err);
        try testing.expectEqual(conn_mod.Stage.dial, got.failure.stage);
        try testing.expectEqualStrings("nothing answered at rex.example.ts.net:7297 (TailnetDialFailed); port 443 was tried too", got.sentence);
    }

    // A server of these tests speaks no TLS. The first address takes the connection and
    // does not answer the upgrade; nothing listens on the second: connected, and no further.
    var expected: [128]u8 = undefined;
    {
        var silent: Peer = undefined;
        try silent.start(.silent);
        defer _ = silent.finish();
        var net = Network{ .what = .{ .{ .server = silent.server.socket.address.getPort() }, .closed } };
        var found: reach_mod.Addresses = .{};
        const got = dialAndSay(net.net(), locator, &text, &found);
        try testing.expectEqual(@as(anyerror, error.Timeout), got.failure.err);
        try testing.expectEqual(conn_mod.Stage.upgrade, got.failure.stage);
        try testing.expect(!got.failure.in_greet);
        try testing.expectEqualStrings(locator, got.failure.address);
        try testing.expectEqualStrings(try std.fmt.bufPrint(&expected, "the server at 127.0.0.1:{d} did not answer the upgrade (Timeout); port {d} was tried too", .{ port_a, port_b }), got.sentence);
    }
    // The first address completes the upgrade and says nothing after the hello: the server
    // was reached, and its greeting is what did not finish.
    {
        var mute: Peer = undefined;
        try mute.start(.mute);
        defer _ = mute.finish();
        var net = Network{ .what = .{ .{ .server = mute.server.socket.address.getPort() }, .closed } };
        var found: reach_mod.Addresses = .{};
        const got = dialAndSay(net.net(), locator, &text, &found);
        try testing.expectEqual(@as(anyerror, error.Timeout), got.failure.err);
        try testing.expect(got.failure.in_greet);
        try testing.expectEqualStrings(try std.fmt.bufPrint(&expected, "the server at 127.0.0.1:{d} did not answer the greeting (Timeout); port {d} was tried too", .{ port_a, port_b }), got.sentence);
    }
}

test "a failure that says nothing of an address has no sentence, and one at a socket path or an IPv6 address names it as it is" {
    var text: [reach_mod.Failure.sentence_len]u8 = undefined;
    // Nothing was dialed, the phone itself failed (which no address is to blame for), the
    // owner stopped, or the greeting failed for a reason the core tells in its own words.
    for ([_]reach_mod.Failure{
        .{ .err = error.BadLocator },
        .{ .err = error.NoCaCertificates },
        .{ .err = error.Canceled },
        .{ .err = error.OutOfMemory, .stage = .dial, .address = "https://h", .tried = &.{"https://h"} },
        .{ .err = error.ProcessFdQuotaExceeded, .stage = .dial, .address = "https://h" },
        .{ .err = error.SystemResources, .stage = .tls, .address = "https://h" },
        .{ .err = error.SystemFdQuotaExceeded, .stage = .upgrade, .address = "https://h" },
        .{ .err = error.NotWelcome, .stage = .upgrade, .address = "https://h", .in_greet = true },
        .{ .err = error.ConnectionClosed, .stage = .upgrade, .address = "https://h", .in_greet = true },
    }) |failure| try testing.expect(failure.sentence(&text) == null);
    const both = [_][]const u8{ "https://rex.example.ts.net", "https://rex.example.ts.net:7297" };
    // A name that does not resolve, the path of a socket, an IPv6 address in brackets, a
    // host without its account, and the first port of an address that names none: the other
    // port is told when the address that said more is not the last one tried. A name the
    // phone could not look up names the other port only when an earlier address was tried
    // first (#798).
    const cases = [_]struct { failure: reach_mod.Failure, said: []const u8 }{
        .{ .failure = .{ .err = error.Timeout, .stage = .upgrade, .address = both[0], .tried = &both }, .said = "the server at rex.example.ts.net:443 did not answer the upgrade (Timeout); port 7297 was tried too" },
        .{ .failure = .{ .err = error.Timeout, .stage = .upgrade, .address = both[0], .tried = &both, .in_greet = true }, .said = "the server at rex.example.ts.net:443 did not answer the greeting (Timeout); port 7297 was tried too" },
        .{ .failure = .{ .err = error.UnknownHostName, .stage = .dial, .address = "https://h" }, .said = "the phone could not look up the name of h:443 (UnknownHostName)" },
        .{ .failure = .{ .err = error.TemporaryNameServerFailure, .stage = .dial, .address = "https://h" }, .said = "the phone could not look up the name of h:443 (TemporaryNameServerFailure)" },
        .{ .failure = .{ .err = error.NameServerFailure, .stage = .dial, .address = "https://h" }, .said = "the phone could not look up the name of h:443 (NameServerFailure)" },
        .{ .failure = .{ .err = error.NameLookupTimedOut, .stage = .dial, .address = "https://h" }, .said = "the phone could not look up the name of h:443 (NameLookupTimedOut)" },
        .{ .failure = .{ .err = error.UnknownHostName, .stage = .dial, .address = both[1], .tried = &both }, .said = "the phone could not look up the name of rex.example.ts.net:7297 (UnknownHostName); port 443 was tried too" },
        .{ .failure = .{ .err = error.FileNotFound, .stage = .dial, .address = "/tmp/rex.sock" }, .said = "nothing answered at /tmp/rex.sock (FileNotFound)" },
        .{ .failure = .{ .err = error.ConnectionRefused, .stage = .dial, .address = "https://[2001:db8::1]" }, .said = "nothing answered at [2001:db8::1]:443 (ConnectionRefused)" },
        .{ .failure = .{ .err = error.CertificateHostMismatch, .stage = .tls, .address = "https://alice@studio.example" }, .said = "the TLS handshake with studio.example:443 did not finish (CertificateHostMismatch)" },
        .{ .failure = .{ .err = error.BadHandshake, .stage = .upgrade, .address = "http://192.0.2.29:7890" }, .said = "the server at 192.0.2.29:7890 did not answer the upgrade (BadHandshake)" },
    };
    for (cases) |case| try testing.expectEqualStrings(case.said, case.failure.sentence(&text).?);
}

// ---- A bound connection on the system network ----

/// A listener that never takes a connection. Its accept queue holds one, so a further
/// connection to the port is never answered: a host that is off, on loopback.
const Silent = struct {
    server: std.Io.net.Server,
    /// The connection that fills the accept queue. Nothing ever answers it.
    filler: ?std.Io.net.Stream = null,

    fn start() !Silent {
        const address: std.Io.net.IpAddress = .{ .ip4 = .loopback(0) };
        var server = try address.listen(io, .{ .kernel_backlog = 0 });
        errdefer server.deinit(io);
        return .{ .server = server, .filler = try connectTo(server.socket.address.getPort()) };
    }

    fn port(self: *const Silent) u16 {
        return self.server.socket.address.getPort();
    }

    fn stop(self: *Silent) void {
        if (self.filler) |filler| filler.close(io);
        self.server.deinit(io);
    }
};

/// A bound made now: one timeout.
fn boundNow() conn_mod.Limits {
    return .{ .until = conn_mod.afterMs(io, timeout_ms) };
}

test "on the system network a bound connection is made as any other, and one that is never answered ends at its bound" {
    // A server that answers: the dial and the reads are made within the bound, and the
    // connection is as good as any once the bound is lifted.
    {
        var slow: Peer = undefined;
        try slow.start(.rex_and_later);
        errdefer _ = slow.finish();
        var text: [64]u8 = undefined;
        const at = try std.fmt.bufPrint(&text, "http://127.0.0.1:{d}", .{slow.server.socket.address.getPort()});
        const sock = try WebSocket.connectWithOptions(gpa, io, at, path, subprotocol, .{ .limits = boundNow() }, .{});
        errdefer sock.deinit();
        try testing.expectEqual(@as(u16, 101), sock.status_code);
        try sock.sendText("hello");
        try testing.expectEqualStrings(welcome, (try sock.recv()).?.data);
        try testing.expect(sock.conn.?.bound != null);
        sock.conn.?.unlimit();
        try testing.expect(sock.conn.?.bound == null);
        // Twice the timeout of silence, which a bound connection would not have waited out.
        try testing.expectEqualStrings("later", (try sock.recv()).?.data);
        sock.deinit();
        try testing.expectEqualStrings("hello", slow.finish());
    }
    // A connection that is never answered ends at the bound, not at the kernel's own time,
    // and says that its dial is as far as it got.
    {
        var silent = try Silent.start();
        defer silent.stop();
        var text: [64]u8 = undefined;
        const at = try std.fmt.bufPrint(&text, "http://127.0.0.1:{d}", .{silent.port()});
        const started = now();
        var stage: conn_mod.Stage = .upgrade;
        try testing.expectError(error.Timeout, WebSocket.connectWithOptions(gpa, io, at, path, subprotocol, .{ .limits = boundNow() }, .{ .stage_out = &stage }));
        try testing.expectEqual(conn_mod.Stage.dial, stage);
        try expectWaited(now() - started, timeout_ms - 150, 2 * timeout_ms);
    }
}

// ---- A bound connection's writes: no server, one end of a socketpair ----

/// Hands a connection one end of a socketpair whose buffer is as small as the kernel
/// allows, and keeps the other: no server, a transport that takes only so much.
const Pair = struct {
    peer: std.posix.fd_t = -1,

    fn net(self: *Pair) conn_mod.Net {
        return .{ .dialer = .{ .ctx = self, .dial = dial } };
    }

    fn dial(ctx: ?*anyopaque, _: []const u8, _: u16, _: u32) anyerror!?std.posix.fd_t {
        const self: *Pair = @ptrCast(@alignCast(ctx.?));
        var fds: [2]std.posix.fd_t = undefined;
        if (std.c.socketpair(std.posix.AF.UNIX, std.posix.SOCK.STREAM, 0, &fds) != 0) return error.SystemResources;
        const small: c_int = 4096;
        std.posix.setsockopt(fds[0], std.posix.SOL.SOCKET, std.posix.SO.SNDBUF, std.mem.asBytes(&small)) catch {};
        self.peer = fds[1];
        return fds[0];
    }

    fn close(self: *Pair) void {
        if (self.peer != -1) _ = std.c.close(self.peer);
        self.peer = -1;
    }
};

/// Writes `bytes` through `conn` on its own thread: whether the write ended with an error,
/// once it ended (`done`). A write that waits for ever never sets it.
const Write = struct {
    conn: *conn_mod.Conn,
    bytes: []const u8,
    done: std.atomic.Value(bool) = .init(false),
    failed: bool = false,
    thread: ?std.Thread = null,

    fn start(self: *Write) !void {
        self.thread = try std.Thread.spawn(.{}, run, .{self});
    }

    fn run(self: *Write) void {
        self.conn.writer().writeAll(self.bytes) catch {
            self.failed = true;
        };
        self.done.store(true, .release);
    }
};

/// Reads up to `expected` bytes from `fd` on its own thread, for as long as they take
/// to come: `got` is what came (`owned`, to free).
const Taker = struct {
    fd: std.posix.fd_t,
    expected: usize,
    owned: []u8 = &.{},
    got: []const u8 = &.{},
    thread: ?std.Thread = null,

    fn start(self: *Taker) !void {
        self.owned = try gpa.alloc(u8, self.expected);
        self.thread = try std.Thread.spawn(.{}, run, .{self});
    }

    fn run(self: *Taker) void {
        var total: usize = 0;
        while (total < self.expected) {
            const n = std.c.read(self.fd, self.owned.ptr + total, self.expected - total);
            if (n <= 0) break;
            total += @intCast(n);
        }
        self.got = self.owned[0..total];
    }
};

test "a bound connection's write waits for room no longer than its bound, through the socket's own write" {
    var pair = Pair{};
    defer pair.close();
    var net = pair.net();
    net.limits = .{ .until = conn_mod.afterMs(io, timeout_ms) };
    const conn = try conn_mod.Conn.openExplained(gpa, io, "http://127.0.0.1:7890", net, null, null);
    // More than the socket takes while nothing reads its other end: the bound ends the
    // write, where a write that waited for the socket would wait for ever.
    const bytes = try gpa.alloc(u8, 256 * 1024);
    defer gpa.free(bytes);
    @memset(bytes, 'x');
    var write = Write{ .conn = conn, .bytes = bytes };
    try write.start();
    const started = now();
    var waited: u32 = 0;
    while (!write.done.load(.acquire)) : (waited += 10) {
        // Still waiting: the bound is not kept. The connection is left alone, as is the thread.
        if (waited >= 4 * timeout_ms) return error.TestUnexpectedResult;
        try std.Io.sleep(io, .fromMilliseconds(10), .awake);
    }
    if (write.thread) |t| t.join();
    try testing.expect(write.failed);
    try testing.expectEqual(@as(anyerror, error.Timeout), conn.writeError());
    try expectWaited(now() - started, timeout_ms - 150, 2 * timeout_ms);
    conn.deinit();
}

test "a bound connection's write sends every byte in order while its other end takes them" {
    var pair = Pair{};
    defer pair.close();
    var net = pair.net();
    net.limits = .{ .until = conn_mod.afterMs(io, 5 * timeout_ms) };
    const conn = try conn_mod.Conn.openExplained(gpa, io, "http://127.0.0.1:7890", net, null, null);
    const w = conn.writer();
    // What the socket's buffer holds, then more than it has room for in one `drain`:
    // the buffered bytes, then two slices, the last one three times.
    const fill = try gpa.alloc(u8, w.buffer.len - 5);
    defer gpa.free(fill);
    @memset(fill, 'f');
    const tail = "HEAD" ++ "ab" ++ "ab" ++ "ab";
    var taker = Taker{ .fd = pair.peer, .expected = fill.len + tail.len };
    try taker.start();
    defer {
        if (taker.thread) |t| t.join();
        gpa.free(taker.owned);
    }
    try w.writeAll(fill);
    try testing.expectEqual(@as(usize, tail.len), try w.writeSplat(&.{ "HEAD", "ab" }, 3));
    try conn.flush();
    if (taker.thread) |t| t.join();
    taker.thread = null;
    // Every byte arrived, once, in order.
    try testing.expectEqual(fill.len + tail.len, taker.got.len);
    try testing.expect(std.mem.eql(u8, taker.got[0..fill.len], fill));
    try testing.expectEqualStrings(tail, taker.got[fill.len..]);
    conn.deinit();
}

// ---- Through TLS, as the core reaches an https address ----

const chains_script = @embedFile("testdata/tls_chains.sh");

/// A server on TLS for one connection. python3's `ssl` module presents tls_chains.sh's
/// `valid` chain (argv[1] its certificate, argv[2] its key, argv[3] the chain after it when
/// it has an intermediate) and plays argv[4]: `rex` answers the WebSocket upgrade of the
/// control path as a Rex server does and sends argv[5] after the hello; `refuse` answers a
/// 404; `mute` completes the upgrade and says nothing; `silent` takes the connection and
/// answers no TLS. It prints `ACCEPT 127.0.0.1:PORT` once it listens and `HOST <value>` for
/// the request, and ends with the connection.
const tls_server_script =
    \\import base64, hashlib, os, socket, ssl, sys, tempfile
    \\
    \\def hold(sock):
    \\    try:
    \\        while sock.recv(4096):
    \\            pass
    \\    except Exception:
    \\        pass
    \\
    \\cert, key, issuers, behaviour, answer = sys.argv[1:6]
    \\chain = open(cert).read() + (open(issuers).read() if os.path.exists(issuers) else "")
    \\combined = tempfile.NamedTemporaryFile("w", suffix=".pem", delete=False)
    \\combined.write(chain)
    \\combined.close()
    \\context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    \\context.load_cert_chain(combined.name, key)
    \\os.unlink(combined.name)
    \\listener = socket.socket()
    \\listener.bind(("127.0.0.1", 0))
    \\listener.listen(1)
    \\print("ACCEPT 127.0.0.1:%d" % listener.getsockname()[1], flush=True)
    \\conn, _ = listener.accept()
    \\listener.close()
    \\conn.settimeout(10)
    \\if behaviour == "silent":
    \\    hold(conn)
    \\    sys.exit(0)
    \\try:
    \\    tls = context.wrap_socket(conn, server_side=True)
    \\    head = b""
    \\    while b"\r\n\r\n" not in head:
    \\        data = tls.recv(4096)
    \\        if not data:
    \\            sys.exit(0)
    \\        head += data
    \\except Exception:
    \\    sys.exit(0)
    \\lines = head.split(b"\r\n")
    \\host = next((line[5:].strip() for line in lines if line.lower().startswith(b"host:")), b"?")
    \\print("HOST " + host.decode(), flush=True)
    \\try:
    \\    if behaviour == "refuse":
    \\        tls.sendall(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n")
    \\    else:
    \\        headers = {}
    \\        for line in lines[1:]:
    \\            if b":" in line:
    \\                name, value = line.split(b":", 1)
    \\                headers[name.strip().lower()] = value.strip()
    \\        accept = base64.b64encode(hashlib.sha1(headers[b"sec-websocket-key"] + b"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").digest())
    \\        tls.sendall(b"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "
    \\                  + accept + b"\r\nSec-WebSocket-Protocol: " + headers[b"sec-websocket-protocol"] + b"\r\n\r\n")
    \\        if behaviour != "mute":
    \\            tls.recv(4096)
    \\            text = answer.encode() if behaviour == "rex" else b'{"type":"other"}'
    \\            tls.sendall(bytes([0x81, len(text)]) + text)
    \\except Exception:
    \\    pass
    \\hold(tls)
;

/// tls_chains.sh's chains into `dir`: its `valid` chain is for `localhost` and `127.0.0.1`
/// (test_tls.zig checks them), with its root in `dir/ca`.
fn makeChains(dir: []const u8) !void {
    const result = try std.process.run(gpa, io, .{ .argv = &.{ "sh", "-c", chains_script, "sh", dir } });
    defer gpa.free(result.stdout);
    defer gpa.free(result.stderr);
    if (!result.term.success()) {
        std.debug.print("tls_chains.sh failed ({f}):\n{s}\n", .{ result.term, result.stderr });
        return error.ChainsScriptFailed;
    }
}

/// Whether `fd` has something to read, or has ended, within 5 s.
fn readableWithin(fd: std.posix.fd_t) bool {
    var fds = [_]std.posix.pollfd{.{ .fd = fd, .events = std.posix.POLL.IN, .revents = 0 }};
    return (std.posix.poll(&fds, 5000) catch 0) > 0;
}

/// A server on TLS for one connection (`tls_server_script`), with the chains of `dir`.
const TlsServer = struct {
    child: std.process.Child,
    port: u16 = 0,

    fn start(self: *TlsServer, dir: []const u8, behaviour: []const u8) !void {
        var paths: [3][96]u8 = undefined;
        const cert = try std.fmt.bufPrint(&paths[0], "{s}/valid.pem", .{dir});
        const key = try std.fmt.bufPrint(&paths[1], "{s}/valid.key", .{dir});
        const issuers = try std.fmt.bufPrint(&paths[2], "{s}/valid.issuers.pem", .{dir});
        self.* = .{ .child = try std.process.spawn(io, .{
            .argv = &.{ "python3", "-c", tls_server_script, cert, key, issuers, behaviour, welcome },
            .stdin = .ignore,
            .stdout = .pipe,
            .stderr = .ignore,
        }) };
        errdefer self.child.kill(io);
        // "ACCEPT 127.0.0.1:PORT" once it listens.
        var buffer: [256]u8 = undefined;
        var reader = self.child.stdout.?.readerStreaming(io, &buffer);
        while (try reader.interface.takeDelimiter('\n')) |line| {
            if (!std.mem.startsWith(u8, line, "ACCEPT ")) continue;
            const colon = std.mem.lastIndexOfScalar(u8, line, ':') orelse continue;
            self.port = try std.fmt.parseInt(u16, line[colon + 1 ..], 10);
            return;
        }
        return error.ServerDidNotListen;
    }

    /// What the server printed once it had answered, read after the connection ended (it
    /// ends with the connection): a `HOST` line. The reading stops after 5 s of silence.
    fn readBack(self: *TlsServer, out: []u8) ![]const u8 {
        var buffer: [256]u8 = undefined;
        var reader = self.child.stdout.?.readerStreaming(io, &buffer);
        const input = self.child.stdout.?.handle;
        var len: usize = 0;
        while (readableWithin(input)) {
            const byte = reader.interface.takeByte() catch break;
            if (len == out.len) break;
            out[len] = byte;
            len += 1;
        }
        return out[0..len];
    }

    fn stop(self: *TlsServer) void {
        self.child.kill(io);
    }
};

test "https: an address without a port reaches Rex on 7297 over TLS, and a 443 that does not answer leaves it the time" {
    var scratch: ScratchDir = .{};
    try scratch.init();
    defer scratch.deinit();
    try makeChains(scratch.path());
    var ca_buffer: [96]u8 = undefined;
    const ca = try std.fmt.bufPrint(&ca_buffer, "{s}/ca", .{scratch.path()});
    var log: [256]u8 = undefined;
    const tls_locator = "https://localhost";
    const first = 443;
    const second = 7297;

    // Rex on 443: kept at once, its certificate checked for the locator's host. 7297 is not asked.
    {
        var rex: TlsServer = undefined;
        try rex.start(scratch.path(), "rex");
        defer rex.stop();
        var net = Network{ .ports = .{ first, second }, .what = .{ .{ .server = rex.port }, .closed } };
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        var tls_net = net.net();
        tls_net.ca_dirs = &.{ca};
        tls_net.reach_timeout_ms = answered_ms;
        const result = reach_mod.dial(gpa, io, tls_locator, tls_net, greeting.handshake(), null, &found);
        try testing.expect(result == .reached);
        const reached = result.reached;
        errdefer reached.ws.deinit();
        try testing.expectEqualStrings(tls_locator, reached.address);
        try testing.expectEqualSlices(u16, &.{first}, net.askedPorts());
        reached.ws.deinit();
        try testing.expectEqualStrings("HOST localhost\n", try rex.readBack(&log));
    }

    // 443 takes the connection and answers no TLS; Rex is on 7297: reached within the one
    // timeout, by the same host name, with its port written out.
    {
        var silent: TlsServer = undefined;
        try silent.start(scratch.path(), "silent");
        defer silent.stop();
        var rex: TlsServer = undefined;
        try rex.start(scratch.path(), "rex");
        defer rex.stop();
        var net = Network{ .ports = .{ first, second }, .what = .{ .{ .server = silent.port }, .{ .server = rex.port } } };
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        var tls_net = net.net();
        tls_net.ca_dirs = &.{ca};
        tls_net.reach_timeout_ms = half_waited_ms;
        const started = now();
        const result = reach_mod.dial(gpa, io, tls_locator, tls_net, greeting.handshake(), null, &found);
        try testing.expect(result == .reached);
        const reached = result.reached;
        errdefer reached.ws.deinit();
        try expectWaited(now() - started, half_waited_ms / 2 - 150, 2 * half_waited_ms);
        try testing.expectEqualStrings("https://localhost:7297", reached.address);
        try testing.expectEqualSlices(u16, &.{ first, second }, net.askedPorts());
        reached.ws.deinit();
        try testing.expectEqualStrings("HOST localhost:7297\n", try rex.readBack(&log));
        try testing.expectEqualStrings("", try silent.readBack(&log));
    }

    // 443 is a web server that is not Rex; Rex is on 7297: each is asked once.
    {
        var web: TlsServer = undefined;
        try web.start(scratch.path(), "refuse");
        defer web.stop();
        var rex: TlsServer = undefined;
        try rex.start(scratch.path(), "rex");
        defer rex.stop();
        var net = Network{ .ports = .{ first, second }, .what = .{ .{ .server = web.port }, .{ .server = rex.port } } };
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        var tls_net = net.net();
        tls_net.ca_dirs = &.{ca};
        tls_net.reach_timeout_ms = answered_ms;
        const result = reach_mod.dial(gpa, io, tls_locator, tls_net, greeting.handshake(), null, &found);
        try testing.expect(result == .reached);
        const reached = result.reached;
        errdefer reached.ws.deinit();
        try testing.expectEqualStrings("https://localhost:7297", reached.address);
        try testing.expectEqualSlices(u16, &.{ first, second }, net.askedPorts());
        reached.ws.deinit();
        try testing.expectEqualStrings("HOST localhost\n", try web.readBack(&log));
        try testing.expectEqualStrings("HOST localhost:7297\n", try rex.readBack(&log));
    }

    // Both complete the upgrade and never answer: given up after the one timeout.
    {
        var web: TlsServer = undefined;
        try web.start(scratch.path(), "mute");
        defer web.stop();
        var other: TlsServer = undefined;
        try other.start(scratch.path(), "mute");
        defer other.stop();
        var net = Network{ .ports = .{ first, second }, .what = .{ .{ .server = web.port }, .{ .server = other.port } } };
        var greeting: Greeting = .{};
        var found: reach_mod.Addresses = .{};
        var tls_net = net.net();
        tls_net.ca_dirs = &.{ca};
        const started = now();
        const result = reach_mod.dial(gpa, io, tls_locator, tls_net, greeting.handshake(), null, &found);
        try testing.expectEqual(@as(anyerror, error.Timeout), result.failed.err);
        try testing.expectEqualSlices(u16, &.{ first, second }, net.askedPorts());
        try expectWaited(now() - started, silent_ms - 150, 2 * timeout_ms);
    }
}

test "https: a failure over TLS says whether the TLS handshake finished" {
    var scratch: ScratchDir = .{};
    try scratch.init();
    defer scratch.deinit();
    try makeChains(scratch.path());
    var ca_buffer: [96]u8 = undefined;
    const ca = try std.fmt.bufPrint(&ca_buffer, "{s}/ca", .{scratch.path()});
    var text: [reach_mod.Failure.sentence_len]u8 = undefined;
    const first = 443;
    const second = 7297;

    // 443 takes the connection and answers no TLS: the handshake ran out of its time, and
    // the failure is that address's although 7297, where nothing listens, was asked last.
    {
        var silent: TlsServer = undefined;
        try silent.start(scratch.path(), "silent");
        defer silent.stop();
        var net = Network{ .ports = .{ first, second }, .what = .{ .{ .server = silent.port }, .closed } };
        var found: reach_mod.Addresses = .{};
        var tls_net = net.net();
        tls_net.ca_dirs = &.{ca};
        const got = dialAndSay(tls_net, "https://localhost", &text, &found);
        try testing.expectEqual(@as(anyerror, error.Timeout), got.failure.err);
        try testing.expectEqual(conn_mod.Stage.tls, got.failure.stage);
        try testing.expectEqualStrings("the TLS handshake with localhost:443 did not finish (Timeout); port 7297 was tried too", got.sentence);
        try testing.expectEqualSlices(u16, &.{ first, second }, net.askedPorts());
    }
    // The server's certificate is for another host: the handshake fails on it, before any upgrade.
    {
        var rex: TlsServer = undefined;
        try rex.start(scratch.path(), "rex");
        defer rex.stop();
        var net = Network{ .ports = .{ first, second }, .what = .{ .{ .server = rex.port }, .closed } };
        var found: reach_mod.Addresses = .{};
        var tls_net = net.net();
        tls_net.ca_dirs = &.{ca};
        tls_net.reach_timeout_ms = answered_ms;
        const got = dialAndSay(tls_net, "https://studio.example", &text, &found);
        try testing.expectEqual(@as(anyerror, error.CertificateHostMismatch), got.failure.err);
        try testing.expectEqual(conn_mod.Stage.tls, got.failure.stage);
        try testing.expectEqualStrings("the TLS handshake with studio.example:443 did not finish (CertificateHostMismatch); port 7297 was tried too", got.sentence);
        // It got no upgrade to answer.
        var log: [256]u8 = undefined;
        try testing.expectEqualStrings("", try rex.readBack(&log));
    }
}

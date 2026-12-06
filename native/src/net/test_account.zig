//! Host tests for an account in an `https` or `http` locator (#641): what `Endpoint.parse`
//! takes, the addresses it is tried on, what each connection offers on the wire, how the
//! server's answer is checked, and what a server that refuses the account says.
//! The servers here are on 127.0.0.1: each records the upgrade request it got.
const std = @import("std");
const testing = std.testing;
const gpa = testing.allocator;
const io = testing.io;
const ep = @import("Endpoint.zig");
const reach_mod = @import("Reach.zig");
const ws = @import("WebSocket.zig");

const Endpoint = ep.Endpoint;
const WebSocket = ws.WebSocket;

// ---- The account in an address ----

test "account: an https or http address takes a passwd-style account, as the official CLI does" {
    const rows = [_]struct { input: []const u8, kind: ep.Kind, host: []const u8, port: u16, user: []const u8 }{
        .{ .input = "https://alice@host", .kind = .https, .host = "host", .port = 443, .user = "alice" },
        // Case is kept.
        .{ .input = "https://Alice-2@host:8443", .kind = .https, .host = "host", .port = 8443, .user = "Alice-2" },
        .{ .input = "http://x_y@10.0.0.2", .kind = .http, .host = "10.0.0.2", .port = 80, .user = "x_y" },
        .{ .input = "https://alice.smith@[2001:db8::1]:8443/x", .kind = .https, .host = "2001:db8::1", .port = 8443, .user = "alice.smith" },
        .{ .input = "alice@studio.example", .kind = .https, .host = "studio.example", .port = 443, .user = "alice" },
        .{ .input = "https://" ++ @as([255]u8, @splat('a')) ++ "@host", .kind = .https, .host = "host", .port = 443, .user = &@as([255]u8, @splat('a')) },
        // Without an account, as before.
        .{ .input = "https://host", .kind = .https, .host = "host", .port = 443, .user = "" },
    };
    for (rows) |row| {
        errdefer std.debug.print("parse({s})\n", .{row.input});
        const got = try ep.parse(row.input);
        try testing.expectEqual(row.kind, got.kind);
        try testing.expectEqualStrings(row.host, got.host);
        try testing.expectEqual(row.port, got.port);
        try testing.expectEqualStrings(row.user, got.user);
    }
}

test "account: one that is no passwd-style name is refused, a password as before" {
    const rows = [_]struct { input: []const u8, err: ep.ParseError }{
        .{ .input = "https://-x@host", .err = error.BadAccount },
        .{ .input = "https://@host", .err = error.BadAccount },
        .{ .input = "http://@host", .err = error.BadAccount },
        .{ .input = "https://a%2Bb@host", .err = error.BadAccount },
        .{ .input = "https://a+b@host", .err = error.BadAccount },
        .{ .input = "https://al ice@host", .err = error.Whitespace },
        .{ .input = "https://" ++ @as([256]u8, @splat('a')) ++ "@host", .err = error.BadAccount },
        .{ .input = "https://alice:secret@host", .err = error.Password },
        .{ .input = "https://alice:@host", .err = error.Password },
        // The host after it is checked as before.
        .{ .input = "https://alice@", .err = error.NoHost },
        .{ .input = "https://alice@bad!host", .err = error.Malformed },
        .{ .input = "https://alice@bob@host", .err = error.Malformed },
    };
    for (rows) |row| {
        errdefer std.debug.print("parse({s})\n", .{row.input});
        try testing.expectError(row.err, ep.parse(row.input));
    }
}

test "account: an ssh login keeps its own rules" {
    try testing.expectEqualStrings("me", (try ep.parse("ssh://me@host")).user);
    try testing.expectError(error.NoUser, ep.parse("ssh://@host"));
    try testing.expectError(error.Password, ep.parse("ssh://me:pw@host"));
    // The account rule is not the login's: the SSH pool judges a login.
    try testing.expectEqualStrings("a%2Bb", (try ep.parse("ssh://a%2Bb@host")).user);
}

test "account: two accounts of one host are two servers" {
    const alice = try ep.parse("https://alice@host");
    try testing.expect(!Endpoint.same(alice, try ep.parse("https://bob@host")));
    try testing.expect(!Endpoint.same(alice, try ep.parse("https://host")));
    try testing.expect(!Endpoint.same(alice, try ep.parse("https://Alice@host")));
    try testing.expect(Endpoint.same(alice, try ep.parse("HTTPS://alice@HOST:443/")));
}

test "account: the later ports of an address keep its account" {
    var out: reach_mod.Addresses = .{};
    try reach_mod.addresses("https://alice@rex.example.ts.net", null, &out);
    try testing.expectEqual(@as(usize, 2), out.all().len);
    try testing.expectEqualStrings("https://alice@rex.example.ts.net", out.all()[0]);
    try testing.expectEqualStrings("https://alice@rex.example.ts.net:7297", out.all()[1]);
    try reach_mod.addresses("Alice-2@[2001:db8::1]", null, &out);
    try testing.expectEqualStrings("https://Alice-2@[2001:db8::1]:7297", out.all()[1]);
    // The longest account and name fit the room an address has.
    const longest = "https://" ++ @as([255]u8, @splat('a')) ++ "@" ++ @as([253]u8, @splat('h'));
    try reach_mod.addresses(longest, null, &out);
    try testing.expectEqualStrings(longest ++ ":7297", out.all()[1]);
    try testing.expectEqualStrings((try ep.parse(longest)).user, (try ep.parse(out.all()[1])).user);
}

// ---- A server that records the upgrade request ----

/// What `Recorder` answers the upgrade with.
const Answer = union(enum) {
    /// `101`, selecting this protocol ("" for no `Sec-WebSocket-Protocol`).
    accept: []const u8,
    /// This status line and body, with a `Content-Length` when `length` is set.
    refuse: struct { status: []const u8, body: []const u8, length: bool = true },
    /// Nothing: the connection is closed.
    hang_up,
};

/// A server on 127.0.0.1 for one connection, on its own thread: it keeps the upgrade
/// request's head and answers it as told. Gives up after 5 s when no client comes.
pub const Recorder = struct {
    server: std.Io.net.Server,
    answer: Answer,
    thread: std.Thread = undefined,
    head: [4096]u8 = undefined,
    head_len: usize = 0,

    pub fn start(self: *Recorder, answer: Answer) !void {
        const address: std.Io.net.IpAddress = .{ .ip4 = .loopback(0) };
        self.* = .{ .server = try address.listen(io, .{}), .answer = answer };
        errdefer self.server.deinit(io);
        self.thread = try std.Thread.spawn(.{}, run, .{self});
    }

    pub fn port(self: *const Recorder) u16 {
        return self.server.socket.address.getPort();
    }

    fn run(self: *Recorder) void {
        self.serve() catch {};
    }

    fn serve(self: *Recorder) !void {
        var fds = [_]std.posix.pollfd{.{ .fd = self.server.socket.handle, .events = std.posix.POLL.IN, .revents = 0 }};
        if ((std.posix.poll(&fds, 5000) catch 0) == 0) return;
        const stream = self.server.accept(io) catch return;
        defer stream.close(io);
        const fd = stream.socket.handle;
        const patience = std.posix.timeval{ .sec = 5, .usec = 0 };
        std.posix.setsockopt(fd, std.posix.SOL.SOCKET, std.posix.SO.RCVTIMEO, std.mem.asBytes(&patience)) catch {};
        while (std.mem.find(u8, self.head[0..self.head_len], "\r\n\r\n") == null) {
            const n = std.c.read(fd, self.head[self.head_len..].ptr, self.head.len - self.head_len);
            if (n <= 0) return;
            self.head_len += @intCast(n);
        }
        var response: [4096 + 256]u8 = undefined;
        const written = switch (self.answer) {
            .hang_up => return,
            .refuse => |refusal| if (refusal.length)
                try std.fmt.bufPrint(&response, "HTTP/1.1 {s}\r\nContent-Type: application/json\r\nContent-Length: {d}\r\n\r\n{s}", .{ refusal.status, refusal.body.len, refusal.body })
            else
                try std.fmt.bufPrint(&response, "HTTP/1.1 {s}\r\nContent-Type: application/json\r\n\r\n{s}", .{ refusal.status, refusal.body }),
            .accept => |protocol| accept: {
                var accept: [28]u8 = undefined;
                ws.acceptKey(header(self.request(), "Sec-WebSocket-Key") orelse "", &accept);
                var w: std.Io.Writer = .fixed(&response);
                try w.print("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: {s}\r\n", .{&accept});
                if (protocol.len > 0) try w.print("Sec-WebSocket-Protocol: {s}\r\n", .{protocol});
                try w.writeAll("\r\n");
                break :accept w.buffered();
            },
        };
        var rest = written;
        while (rest.len > 0) {
            const n = std.c.write(fd, rest.ptr, rest.len);
            if (n <= 0) return;
            rest = rest[@intCast(n)..];
        }
        // Held until the client closes, so that the client reads all of it.
        var byte: [1]u8 = undefined;
        while (std.c.read(fd, &byte, 1) > 0) {}
    }

    pub fn request(self: *const Recorder) []const u8 {
        return self.head[0..self.head_len];
    }

    /// Waits for the server thread, closes the listener, returns the request's head.
    pub fn finish(self: *Recorder) []const u8 {
        self.thread.join();
        self.server.deinit(io);
        return self.request();
    }
};

/// The value of the header `name` in the request head `head`, null when it has none.
pub fn header(head: []const u8, name: []const u8) ?[]const u8 {
    var lines = std.mem.splitSequence(u8, head, "\r\n");
    while (lines.next()) |line| {
        if (line.len > name.len and line[name.len] == ':' and std.ascii.startsWithIgnoreCase(line, name))
            return std.mem.trim(u8, line[name.len + 1 ..], " ");
    }
    return null;
}

/// `locator` with the port of `server`: `http://alice@127.0.0.1:PORT`.
fn at(buf: []u8, account: []const u8, server: *const Recorder) ![]const u8 {
    if (account.len == 0) return std.fmt.bufPrint(buf, "http://127.0.0.1:{d}", .{server.port()});
    return std.fmt.bufPrint(buf, "http://{s}@127.0.0.1:{d}", .{ account, server.port() });
}

/// Connects to `server` as `account` ("" for none) and returns the request it got. The
/// connection must succeed.
fn upgrade(server: *Recorder, account: []const u8, path: []const u8, subprotocol: []const u8, options: WebSocket.Options) ![]const u8 {
    var text: [128]u8 = undefined;
    const locator = try at(&text, account, server);
    const result = WebSocket.connectWithOptions(gpa, io, locator, path, subprotocol, .{}, options);
    if (result) |sock| {
        sock.close();
        sock.deinit();
    } else |_| {}
    const head = server.finish();
    _ = try result;
    return head;
}

// ---- What a connection offers ----

test "account: the control connection offers the account after its protocol, and nothing else changes" {
    var server: Recorder = undefined;
    try server.start(.{ .accept = "rex.control.v1" });
    const port = server.port();
    const head = try upgrade(&server, "alice", "/api/control", "rex.control.v1", .{});
    try testing.expectEqualStrings("rex.control.v1,rex.as.alice", header(head, "Sec-WebSocket-Protocol").?);
    // The account is not in the Host header nor the path, and no credentials go with it.
    var host: [32]u8 = undefined;
    try testing.expectEqualStrings(try std.fmt.bufPrint(&host, "127.0.0.1:{d}", .{port}), header(head, "Host").?);
    try testing.expectStringStartsWith(head, "GET /api/control HTTP/1.1\r\n");
    try testing.expect(header(head, "Authorization") == null);

    var cased: Recorder = undefined;
    try cased.start(.{ .accept = "rex.control.v1" });
    try testing.expectEqualStrings("rex.control.v1,rex.as.Alice-2", header(try upgrade(&cased, "Alice-2", "/api/control", "rex.control.v1", .{}), "Sec-WebSocket-Protocol").?);
}

test "account: without an account the upgrade request is byte for byte as before" {
    var server: Recorder = undefined;
    try server.start(.{ .accept = "rex.control.v1" });
    const port = server.port();
    const head = try upgrade(&server, "", "/api/control", "rex.control.v1", .{});
    var expected: [512]u8 = undefined;
    try testing.expectEqualStrings(try std.fmt.bufPrint(&expected, "GET /api/control HTTP/1.1\r\n" ++
        "Host: 127.0.0.1:{d}\r\n" ++
        "Upgrade: websocket\r\n" ++
        "Connection: Upgrade\r\n" ++
        "Sec-WebSocket-Key: {s}\r\n" ++
        "Sec-WebSocket-Version: 13\r\n" ++
        "Sec-WebSocket-Protocol: rex.control.v1\r\n\r\n", .{ port, header(head, "Sec-WebSocket-Key").? }), head);
}

test "account: a data connection offers the account after its own protocol" {
    var server: Recorder = undefined;
    try server.start(.{ .accept = "rex.data.terminal.v1" });
    const head = try upgrade(&server, "alice", "/api/data", "rex.data.terminal.v1", .{ .offer_deflate = true });
    try testing.expectStringStartsWith(head, "GET /api/data HTTP/1.1\r\n");
    try testing.expectEqualStrings("rex.data.terminal.v1,rex.as.alice", header(head, "Sec-WebSocket-Protocol").?);
    try testing.expect(header(head, "Sec-WebSocket-Extensions") != null);

    var bytes: Recorder = undefined;
    try bytes.start(.{ .accept = "rex.data.bytes.v1" });
    try testing.expectEqualStrings("rex.data.bytes.v1,rex.as.bob", header(try upgrade(&bytes, "bob", "/api/data", "rex.data.bytes.v1", .{}), "Sec-WebSocket-Protocol").?);
}

test "account: the server must select the first protocol offered, never the account" {
    const answers = [_]struct { selected: []const u8, err: ?anyerror }{
        .{ .selected = "rex.control.v1", .err = null },
        .{ .selected = "rex.as.alice", .err = error.BadSubprotocol },
        .{ .selected = "rex.control.v1,rex.as.alice", .err = error.BadSubprotocol },
        .{ .selected = "", .err = error.BadSubprotocol },
    };
    for (answers) |answer| {
        errdefer std.debug.print("selected '{s}'\n", .{answer.selected});
        var server: Recorder = undefined;
        try server.start(.{ .accept = answer.selected });
        const got = upgrade(&server, "alice", "/api/control", "rex.control.v1", .{});
        if (answer.err) |err| try testing.expectError(err, got) else _ = try got;
    }
}

// ---- What a server that refuses says ----

const not_permitted = "{\"error\":\"anonymous may not act as bob\",\"code\":\"account_not_permitted\"}\n";

test "account: a refused upgrade keeps the body the server said it with" {
    var server: Recorder = undefined;
    try server.start(.{ .refuse = .{ .status = "403 Forbidden", .body = not_permitted } });
    var status: u16 = 0;
    var refusal: ws.Refusal = .{};
    try testing.expectError(error.UpgradeRejected, upgrade(&server, "bob", "/api/control", "rex.control.v1", .{ .status_out = &status, .refusal_out = &refusal }));
    try testing.expectEqual(@as(u16, 403), status);
    try testing.expectEqualStrings(not_permitted, refusal.body());
}

test "account: a body without a length, or longer than is kept, is not kept" {
    {
        var server: Recorder = undefined;
        try server.start(.{ .refuse = .{ .status = "403 Forbidden", .body = not_permitted, .length = false } });
        var refusal: ws.Refusal = .{};
        refusal.len = 3;
        try testing.expectError(error.UpgradeRejected, upgrade(&server, "bob", "/api/control", "rex.control.v1", .{ .refusal_out = &refusal }));
        try testing.expectEqualStrings("", refusal.body());
    }
    var server: Recorder = undefined;
    const long = "{\"error\":\"" ++ @as([ws.Refusal.max_body]u8, @splat('x')) ++ "\"}";
    try server.start(.{ .refuse = .{ .status = "403 Forbidden", .body = long } });
    var refusal: ws.Refusal = .{};
    try testing.expectError(error.UpgradeRejected, upgrade(&server, "bob", "/api/control", "rex.control.v1", .{ .refusal_out = &refusal }));
    try testing.expectEqualStrings("", refusal.body());
}

// ---- Reaching a locator that names no port ----

/// Hands out the two ports of `http://alice@127.0.0.1`: 80, where nothing listens, and
/// 17297, which is `server`.
const TwoPorts = struct {
    server: u16,
    asked: [4]u16 = undefined,
    asked_len: usize = 0,

    const ports = [_]u16{ 80, 17297 };

    fn candidates(_: ep.Kind) []const u16 {
        return &ports;
    }

    fn net(self: *TwoPorts) reach_mod.Net {
        return .{ .dialer = .{ .ctx = self, .dial = dial }, .candidates = candidates, .reach_timeout_ms = 2000 };
    }

    fn dial(ctx: ?*anyopaque, _: []const u8, port: u16, _: u32) anyerror!?std.posix.fd_t {
        const self: *TwoPorts = @ptrCast(@alignCast(ctx.?));
        self.asked[self.asked_len] = port;
        self.asked_len += 1;
        if (port != 17297) return error.ConnectionRefused;
        const address: std.Io.net.IpAddress = .{ .ip4 = .loopback(self.server) };
        return (try address.connect(io, .{ .mode = .stream })).socket.handle;
    }
};

fn greetNothing(_: ?*anyopaque, _: *WebSocket, _: []const u8) anyerror!void {}

test "account: the port tried next offers the account too, and the address kept names it" {
    var server: Recorder = undefined;
    try server.start(.{ .accept = "rex.control.v1" });
    var two: TwoPorts = .{ .server = server.port() };
    var found: reach_mod.Addresses = .{};
    const result = reach_mod.dial(gpa, io, "http://alice@127.0.0.1", two.net(), .{ .path = "/api/control", .subprotocol = "rex.control.v1", .greet = greetNothing }, null, &found);
    if (result == .reached) {
        result.reached.ws.close();
        result.reached.ws.deinit();
    }
    const head = server.finish();
    try testing.expect(result == .reached);
    try testing.expectEqualSlices(u16, &.{ 80, 17297 }, two.asked[0..two.asked_len]);
    // The connections that follow dial this address: they offer the account as well.
    try testing.expectEqualStrings("http://alice@127.0.0.1:17297", result.reached.address);
    try testing.expectEqualStrings("rex.control.v1,rex.as.alice", header(head, "Sec-WebSocket-Protocol").?);
}

test "account: what the server said with its refusal is the failure's" {
    var server: Recorder = undefined;
    try server.start(.{ .refuse = .{ .status = "403 Forbidden", .body = not_permitted } });
    var text: [128]u8 = undefined;
    var found: reach_mod.Addresses = .{};
    const result = reach_mod.dial(gpa, io, try at(&text, "bob", &server), .{}, .{ .path = "/api/control", .subprotocol = "rex.control.v1", .greet = greetNothing }, null, &found);
    if (result == .reached) result.reached.ws.deinit();
    _ = server.finish();
    try testing.expect(result == .failed);
    try testing.expectEqual(error.UpgradeRejected, result.failed.err);
    try testing.expectEqual(@as(u16, 403), result.failed.http_status);
    try testing.expectEqualStrings(not_permitted, result.failed.refusal.body());
}

//! Reaching the server of a locator (`Endpoint.zig`) that names no port. Such a locator
//! is tried on its addresses one at a time (`Ports.zig`; the first is the locator itself),
//! and the first whose handshake completes is kept. All tries share one time: an address
//! that fails gives way to the next at once, and one that says nothing gives way at its
//! share of the time at the latest, so that a server on the next is still reached.
//! A locator with one address (one that names its port, a socket path) has the whole time
//! for its own connection (#870). An `ssh` login is the exception, and is not bound: its
//! login waits for the user (#786).
//!
//! Only the control connection of the core chooses (`rex/Core.zig`): the connections that
//! follow dial the address it reached, which names a port.
const std = @import("std");
const conn_mod = @import("Conn.zig");
const endpoint_mod = @import("Endpoint.zig");
const ports_mod = @import("Ports.zig");
const ws_mod = @import("WebSocket.zig");

const Endpoint = endpoint_mod.Endpoint;
const WebSocket = ws_mod.WebSocket;
pub const Net = conn_mod.Net;
pub const SshProblem = conn_mod.SshProblem;

/// The addresses a locator is tried on, in order. The later ones are written into `spare`.
/// A caller of `dial` keeps one for as long as it uses the address that was reached.
pub const Addresses = struct {
    list: [ports_mod.max][]const u8 = undefined,
    spare: [ports_mod.max][Endpoint.max_address]u8 = undefined,
    len: usize = 0,

    pub fn all(self: *const Addresses) []const []const u8 {
        return self.list[0..self.len];
    }
};

/// `locator` and, when it is an `http(s)` address that names no port, the same scheme, account
/// and host with each later port of its kind written out: `https://h`, `https://h:7297`,
/// `https://alice@h:7297`. The ports are `of` when given, else `Ports.candidates`. error.BadLocator
/// when it does not parse.
pub fn addresses(locator: []const u8, of: ?*const fn (kind: endpoint_mod.Kind) []const u16, out: *Addresses) error{BadLocator}!void {
    const endpoint = endpoint_mod.parse(locator) catch return error.BadLocator;
    out.list[0] = locator;
    out.len = 1;
    // An address that names its port, an ssh login and a socket path have no other.
    if (endpoint.port_named or (endpoint.kind != .https and endpoint.kind != .http)) return;
    const ports = if (of) |candidates| candidates(endpoint.kind) else ports_mod.candidates(endpoint.kind);
    for (ports[@min(ports.len, 1)..], 1..) |port, i| {
        if (i == out.list.len) break;
        out.list[i] = endpoint.atPort(&out.spare[i], port);
        out.len = i + 1;
    }
}

/// What is asked of each address: the WebSocket upgrade of `path` with `subprotocol`
/// (`WebSocket.connectWithOptions`), then the protocol's own greeting on it.
pub const Handshake = struct {
    ctx: ?*anyopaque = null,
    path: []const u8,
    subprotocol: []const u8,
    /// The protocol's handshake on the upgraded `ws` to `address`. The connection is bound
    /// by the address's share of the time until `dial` returns. An error: the address is
    /// not kept.
    greet: *const fn (ctx: ?*anyopaque, ws: *WebSocket, address: []const u8) anyerror!void,
    /// `ws` is connected and about to be greeted: the owner of `ctx` takes note of it, so
    /// that it can end the greeting at once by shutting the connection down. Optional.
    connected: ?*const fn (ctx: ?*anyopaque, ws: *WebSocket) void = null,
    /// `ws` is not greeted any more, and is about to be dropped: the owner of `ctx`
    /// forgets it. Always before the greeting that failed, and before `ws` is freed;
    /// never for a connection that is kept. Optional.
    released: ?*const fn (ctx: ?*anyopaque, ws: *WebSocket) void = null,
    /// The owner of `ctx` gave up on the connection (it was replaced, or the owner
    /// ends): what is reached from now on is not kept. Optional.
    stopped: ?*const fn (ctx: ?*anyopaque) bool = null,
};

/// An address that answered.
pub const Reached = struct {
    ws: *WebSocket,
    /// Into the `Addresses` given to `dial`, which the caller keeps while it uses this.
    address: []const u8,
};

/// Why no address answered.
pub const Failure = struct {
    err: anyerror,
    /// How far the address got when it failed (`Conn.Stage`); `none` when it was not dialed.
    stage: conn_mod.Stage = .none,
    /// The address that failed, and every address that was tried (the failed one among
    /// them): into the `Addresses` given to `dial`, which the caller keeps while it reads
    /// this.
    address: []const u8 = "",
    tried: []const []const u8 = &.{},
    /// The HTTP status of an upgrade the address's server rejected (`error.UpgradeRejected`).
    http_status: u16 = 0,
    /// What the server said with that rejection, when it said something (`WebSocket.Refusal`).
    refusal: ws_mod.Refusal = .{},
    /// The address connected, and its greeting failed.
    in_greet: bool = false,

    /// Room for the longest `sentence`: an address, the stage, an error's name and the
    /// other ports.
    pub const sentence_len = endpoint_mod.Endpoint.max_address + 160;

    /// The failure in words for the person, on one line: the stage that did not finish,
    /// at the address it did not finish at (the name that could not be looked up, where the
    /// address was never tried); the error's name; and the other ports that were tried.
    /// Written into `buf`. Null when the failure says nothing of an address: nothing was
    /// dialed, the phone itself failed (`phoneFailure`), or the greeting failed for another
    /// reason than its time, which the core tells in its own words.
    pub fn sentence(self: *const Failure, buf: []u8) ?[]const u8 {
        var w: std.Io.Writer = .fixed(buf);
        const told = self.write(&w) catch return null;
        return if (told) w.buffered() else null;
    }

    /// `sentence` into `w`; false when there is none.
    fn write(self: *const Failure, w: *std.Io.Writer) std.Io.Writer.Error!bool {
        if (phoneFailure(self.err)) return false;
        if (self.in_greet) {
            // The server was reached; only its silence is a stage. What else went wrong in
            // the greeting is told by the core (`Core.connectRefused`).
            if (self.err != error.Timeout) return false;
            try w.writeAll("the server at ");
            try self.writeAddress(w);
            try w.writeAll(" did not answer the greeting");
        } else switch (self.stage) {
            .none => return false,
            .dial => {
                // The name is looked up on the way to the address (`Conn.connectTcp`), so a
                // lookup that failed, or ran out of its time, never tried the address: it is
                // the phone's, not the server's, and saying that nothing answered there
                // would blame the server.
                if (nameFailure(self.err)) {
                    try w.writeAll("the phone could not look up the name of ");
                } else {
                    try w.writeAll("nothing answered at ");
                }
                try self.writeAddress(w);
            },
            .tls => {
                try w.writeAll("the TLS handshake with ");
                try self.writeAddress(w);
                try w.writeAll(" did not finish");
            },
            .upgrade => {
                try w.writeAll("the server at ");
                try self.writeAddress(w);
                try w.writeAll(" did not answer the upgrade");
            },
        }
        try w.print(" ({s})", .{@errorName(self.err)});
        for (self.tried) |other| {
            if (std.mem.eql(u8, other, self.address)) continue;
            const port = (endpoint_mod.parse(other) catch continue).port;
            try w.print("; port {d} was tried too", .{port});
        }
        return true;
    }

    /// The address that failed as a person reads it: its host and port for an `https` or
    /// `http` address, the socket's path for one.
    fn writeAddress(self: *const Failure, w: *std.Io.Writer) std.Io.Writer.Error!void {
        const endpoint = endpoint_mod.parse(self.address) catch return w.writeAll(self.address);
        if (endpoint.kind != .https and endpoint.kind != .http) return w.writeAll(self.address);
        // A parsed host is a name of at most 253 bytes or an IPv6 address of at most 45.
        var buffer: [endpoint_mod.Endpoint.max_host_header]u8 = undefined;
        const at = endpoint_mod.joinHostPort(&buffer, endpoint.host, endpoint.port) catch return error.WriteFailed;
        try w.writeAll(at);
    }
};

/// Whether a failure is the phone's own, which no address is to blame for: `Failure.sentence`
/// says nothing of the address then.
fn phoneFailure(err: anyerror) bool {
    return switch (err) {
        error.OutOfMemory,
        error.ProcessFdQuotaExceeded,
        error.SystemFdQuotaExceeded,
        error.SystemResources,
        => true,
        else => false,
    };
}

/// Whether the failure is the phone's lookup of the host's name: there was no address for
/// it, or none came in the time the lookup had. `Failure.sentence` says that instead of
/// blaming the address; another port is named only when one was tried before it.
fn nameFailure(err: anyerror) bool {
    return switch (err) {
        error.UnknownHostName,
        error.TemporaryNameServerFailure,
        error.NameServerFailure,
        error.NameLookupTimedOut,
        => true,
        else => false,
    };
}

pub const Result = union(enum) { reached: Reached, failed: Failure };

/// Try the addresses of `locator` (`addresses`, written into `found`, which the caller
/// keeps while it uses the address reached) until one answers. `problem` gets the SSH
/// pool's explanation of a failure (`Conn.openExplained`).
///
/// Every address shares one time (`Net.reach_timeout_ms`): the one before the last ends
/// at its share of the time at the latest when it says nothing (half, of two), and the
/// last one has what is left of the whole time. So a server on a later address is
/// reached although the first one took the connection and kept silent, and a host that
/// is off is reported after the one time, not one per address.
///
/// A locator with one address has the whole time for its own connection too (#870): a
/// server there that takes the connection and never answers is given up at it, where it
/// was waited for forever. An `ssh` login is not bound: the login waits for the user as
/// long as a question's dialog is up, and for the host for minutes after it (#786), and a
/// bound taken before the login would be up when the stream came.
///
/// When no address answers, the failure is the last one's, unless it only says that nothing
/// listens there (`ConnectionRefused`) and an earlier address said more: then that one.
/// Whichever it is says how far its address got, and every address that was tried
/// (`Failure.sentence`). When the owner stopped (`Handshake.stopped`), it is error.Canceled.
pub fn dial(gpa: std.mem.Allocator, io: std.Io, locator: []const u8, net: Net, handshake: Handshake, problem: ?*SshProblem, found: *Addresses) Result {
    addresses(locator, net.candidates, found) catch |err| return .{ .failed = .{ .err = err } };
    const list = found.all();
    // The last address ends when the whole time is up; an earlier one at its share at the latest.
    const until = conn_mod.afterMs(io, net.reach_timeout_ms);

    // An `ssh` login has the one address of its locator (`addresses`).
    const login = if (endpoint_mod.parse(locator)) |endpoint| endpoint.kind == .ssh else |_| false;
    var said: ?Failure = null;
    for (list, 0..) |address, i| {
        if (givenUp(handshake)) return .{ .failed = .{ .err = error.Canceled } };
        const last = i + 1 == list.len;
        const only = list.len == 1;
        var try_net = net;
        const share = net.reach_timeout_ms / @as(u32, @intCast(list.len)) * @as(u32, @intCast(i + 1));
        // An `ssh` login is made without a bound: the login is the pool's own wait for the host
        // and for the user (#786), and is no measure of the server behind the stream.
        try_net.limits = if (login) null else .{ .until = if (last) until else @min(until, conn_mod.afterMs(io, share)) };
        var status: u16 = 0;
        var refusal: ws_mod.Refusal = .{};
        var scratch: SshProblem = .{};
        var stage: conn_mod.Stage = .none;
        const failure: Failure = made: {
            const ws = WebSocket.connectWithOptions(gpa, io, address, handshake.path, handshake.subprotocol, try_net, .{
                .status_out = &status,
                .problem_out = if (only) problem else &scratch,
                .refusal_out = &refusal,
                .stage_out = &stage,
            }) catch |err| break :made .{ .err = err, .stage = stage, .address = address, .http_status = status, .refusal = refusal };
            if (handshake.connected) |take| take(handshake.ctx, ws);
            if (givenUp(handshake)) {
                drop(handshake, ws);
                return .{ .failed = .{ .err = error.Canceled } };
            }
            handshake.greet(handshake.ctx, ws, address) catch |err| {
                drop(handshake, ws);
                break :made .{ .err = err, .stage = stage, .address = address, .in_greet = true };
            };
            if (ws.conn) |conn| conn.unlimit();
            return .{ .reached = .{ .ws = ws, .address = address } };
        };
        if (failure.err != error.ConnectionRefused) said = failure;
        // The last address, or a failure that is the phone's own.
        if (last or !movesOn(failure.err)) {
            var reported = said orelse failure;
            reported.tried = list[0 .. i + 1];
            return .{ .failed = reported };
        }
    }
    unreachable;
}

/// The connection that is not kept: its owner forgets it (`Handshake.released`), then it
/// is dropped.
fn drop(handshake: Handshake, ws: *WebSocket) void {
    if (handshake.released) |forget| forget(handshake.ctx, ws);
    ws.deinit();
}

/// Whether the owner gave up on the connection (`Handshake.stopped`).
fn givenUp(handshake: Handshake) bool {
    const stopped = handshake.stopped orelse return false;
    return stopped(handshake.ctx);
}

/// Whether the next address is tried after one failed with `err`: it is, unless the
/// failure is the phone's own, which no other address mends (no memory, no trust store,
/// no name for the host).
fn movesOn(err: anyerror) bool {
    return switch (err) {
        error.OutOfMemory,
        error.NoCaCertificates,
        error.UnknownHostName,
        error.TemporaryNameServerFailure,
        error.NameServerFailure,
        error.BadLocator,
        error.ProcessFdQuotaExceeded,
        error.SystemFdQuotaExceeded,
        error.SystemResources,
        => false,
        else => true,
    };
}

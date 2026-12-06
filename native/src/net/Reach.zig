//! Reaching the server of a locator (`Endpoint.zig`) that names no port. Such a locator
//! is tried on its addresses one at a time (`Ports.zig`; the first is the locator itself),
//! and the first whose handshake completes is kept. All tries share one time: an address
//! that fails gives way to the next at once, and one that says nothing gives way at its
//! share of the time at the latest, so that a server on the next is still reached.
//! A locator that names its port, an `ssh` login and a socket path have one address, and
//! are connected as they always were.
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
    /// The HTTP status of an upgrade the address's server rejected (`error.UpgradeRejected`).
    http_status: u16 = 0,
    /// What the server said with that rejection, when it said something (`WebSocket.Refusal`).
    refusal: ws_mod.Refusal = .{},
    /// The address connected, and its greeting failed.
    in_greet: bool = false,
};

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
/// When no address answers, the failure is the last one's, unless it only says that nothing
/// listens there (`ConnectionRefused`) and an earlier address said more: then that one.
/// When the owner stopped (`Handshake.stopped`), it is error.Canceled.
pub fn dial(gpa: std.mem.Allocator, io: std.Io, locator: []const u8, net: Net, handshake: Handshake, problem: ?*SshProblem, found: *Addresses) Result {
    addresses(locator, net.candidates, found) catch |err| return .{ .failed = .{ .err = err } };
    const list = found.all();
    // The last address ends when the whole time is up; an earlier one at its share at the latest.
    const until = conn_mod.afterMs(io, net.reach_timeout_ms);

    var said: ?Failure = null;
    for (list, 0..) |address, i| {
        if (givenUp(handshake)) return .{ .failed = .{ .err = error.Canceled } };
        const last = i + 1 == list.len;
        const only = list.len == 1;
        var try_net = net;
        const share = net.reach_timeout_ms / @as(u32, @intCast(list.len)) * @as(u32, @intCast(i + 1));
        try_net.limits = if (only) null else .{ .until = if (last) until else @min(until, conn_mod.afterMs(io, share)) };
        var status: u16 = 0;
        var refusal: ws_mod.Refusal = .{};
        var scratch: SshProblem = .{};
        const failure: Failure = made: {
            const ws = WebSocket.connectWithOptions(gpa, io, address, handshake.path, handshake.subprotocol, try_net, .{
                .status_out = &status,
                .problem_out = if (only) problem else &scratch,
                .refusal_out = &refusal,
            }) catch |err| break :made .{ .err = err, .http_status = status, .refusal = refusal };
            if (handshake.connected) |take| take(handshake.ctx, ws);
            if (givenUp(handshake)) {
                drop(handshake, ws);
                return .{ .failed = .{ .err = error.Canceled } };
            }
            handshake.greet(handshake.ctx, ws, address) catch |err| {
                drop(handshake, ws);
                break :made .{ .err = err, .in_greet = true };
            };
            if (ws.conn) |conn| conn.unlimit();
            return .{ .reached = .{ .ws = ws, .address = address } };
        };
        if (failure.err != error.ConnectionRefused) said = failure;
        // The last address, or a failure that is the phone's own.
        if (last or !movesOn(failure.err)) return .{ .failed = said orelse failure };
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

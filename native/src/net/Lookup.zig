//! Resolving a host's name within a time. `getaddrinfo` blocks for as long as the resolver
//! takes and cannot be interrupted, so a connection that has a deadline (`Conn.Limits`)
//! makes its lookup on a thread of its own and waits no longer than until then. A lookup
//! that cannot be made, in memory or as a thread, fails: a name is never resolved without
//! a bound on behalf of a bounded connection.
const std = @import("std");

/// When a bounded wait is up: a time on the boot clock, in milliseconds (`afterMs`).
pub const Deadline = i64;

/// The time `ms` milliseconds from now.
pub fn afterMs(io: std.Io, ms: u32) Deadline {
    return nowMs(io) + ms;
}

/// Milliseconds from now until `deadline`: 0 once it has passed.
pub fn msUntil(io: std.Io, deadline: Deadline) i32 {
    return @intCast(@min(@max(deadline - nowMs(io), 0), std.math.maxInt(i32)));
}

fn nowMs(io: std.Io) i64 {
    return std.Io.Clock.boot.now(io).toMilliseconds();
}

/// What `getaddrinfo` found for a host: the list (freed by whoever owns it, with
/// `release`), or why nothing came.
pub const Resolved = struct { first: ?*std.c.addrinfo = null, failure: ?anyerror = null };

/// Drop a resolved list nobody takes.
pub fn release(found: Resolved) void {
    if (found.first) |first| std.c.freeaddrinfo(first);
}

/// Resolve `host` for a stream socket. Names are resolved by libc: std's own resolver
/// reads /etc/resolv.conf, which Android does not have (netd resolves names there, and
/// only bionic talks to it). Blocking for as long as the resolver takes.
pub fn resolve(host: []const u8) Resolved {
    var name: [std.Io.net.HostName.max_len + 1]u8 = undefined;
    if (host.len == 0 or host.len >= name.len) return .{ .failure = error.UnknownHostName };
    @memcpy(name[0..host.len], host);
    name[host.len] = 0;

    const hints: std.c.addrinfo = .{
        .flags = .{},
        .family = std.posix.AF.UNSPEC,
        .socktype = std.posix.SOCK.STREAM,
        .protocol = 0,
        .addrlen = 0,
        .canonname = null,
        .addr = null,
        .next = null,
    };
    var list: ?*std.c.addrinfo = null;
    const rc = std.c.getaddrinfo(@ptrCast(&name), null, &hints, &list);
    if (@backingInt(rc) != 0) return .{ .failure = switch (rc) {
        .AGAIN => error.TemporaryNameServerFailure,
        .NONAME, .NODATA => error.UnknownHostName,
        .MEMORY => error.OutOfMemory,
        else => error.NameServerFailure,
    } };
    return .{ .first = list };
}

/// Makes the lookup's thread: `std.Thread.SpawnError` when it cannot.
pub const Spawn = *const fn (*Lookup) std.Thread.SpawnError!void;
/// Drops an answer nobody takes (`release`).
pub const Drop = *const fn (Resolved) void;

/// `resolve(host)` waited for no longer than until `deadline`: error.NameLookupTimedOut
/// then, which no connection's own timeout shares, and the thread drops what the resolver
/// finds. A host that cannot be a name gives `resolve`'s answer at once. Without memory for
/// the lookup, or when its thread cannot be made, that failure is returned instead: the name
/// is not resolved without a bound.
pub fn bounded(gpa: std.mem.Allocator, io: std.Io, host: []const u8, deadline: Deadline) Resolved {
    return waitFor(gpa, io, host, deadline, spawnThread, release);
}

/// `bounded` with the maker of the lookup's thread and the dropper of a late answer given.
pub fn waitFor(gpa: std.mem.Allocator, io: std.Io, host: []const u8, deadline: Deadline, spawn: Spawn, drop: Drop) Resolved {
    if (host.len == 0 or host.len >= std.Io.net.HostName.max_len + 1) return resolve(host);
    const lookup = gpa.create(Lookup) catch |err| return .{ .failure = err };
    lookup.* = .{ .gpa = gpa, .drop = drop };
    @memcpy(lookup.name[0..host.len], host);
    lookup.name[host.len] = 0;
    spawn(lookup) catch |err| {
        gpa.destroy(lookup);
        return .{ .failure = err };
    };
    while (true) {
        if (lookup.state.load(.acquire) == 1) return lookup.take();
        if (msUntil(io, deadline) == 0) {
            // Done in the meantime, the answer is taken as any other.
            if (lookup.state.cmpxchgStrong(0, 2, .acq_rel, .acquire) != null) return lookup.take();
            return .{ .failure = error.NameLookupTimedOut };
        }
        std.Io.sleep(io, .fromMilliseconds(5), .awake) catch {};
    }
}

fn spawnThread(lookup: *Lookup) std.Thread.SpawnError!void {
    const thread = try std.Thread.spawn(.{}, Lookup.run, .{lookup});
    thread.detach();
}

/// One name resolution on a thread of its own (`bounded`). Exactly one of the two frees
/// it, the one that moves `state` off 0: the thread once it is done (the waiter takes the
/// answer and frees), or the waiter that gave up (the thread drops the answer and frees
/// then).
pub const Lookup = struct {
    gpa: std.mem.Allocator,
    /// The host, NUL-terminated.
    name: [std.Io.net.HostName.max_len + 1]u8 = undefined,
    /// 0 while the resolver runs, 1 once it is done, 2 once the waiter gave up.
    state: std.atomic.Value(u8) = .init(0),
    first: ?*std.c.addrinfo = null,
    failure: ?anyerror = null,
    drop: Drop = release,

    /// The thread: resolves, then publishes.
    pub fn run(self: *Lookup) void {
        self.publish(resolve(std.mem.sliceTo(&self.name, 0)));
    }

    /// The resolver's answer is `found`. While the waiter still waits, that becomes the
    /// lookup's answer, which the waiter takes (and frees the lookup). Once the waiter
    /// gave up nobody takes it: the answer is dropped, and the thread frees the lookup.
    pub fn publish(self: *Lookup, found: Resolved) void {
        self.first = found.first;
        self.failure = found.failure;
        // Published. The waiter frees once it sees that; it gave up already if not.
        if (self.state.cmpxchgStrong(0, 1, .acq_rel, .acquire) == null) return;
        self.drop(found);
        self.gpa.destroy(self);
    }

    /// The thread's answer, of a lookup that is done: the caller frees nothing else.
    pub fn take(self: *Lookup) Resolved {
        const found = Resolved{ .first = self.first, .failure = self.failure };
        self.gpa.destroy(self);
        return found;
    }
};

// ---- tests -------------------------------------------------------------------------------

const testing = std.testing;
const tested = testing.allocator;

/// A spawn that refuses, and counts.
fn refusing(_: *Lookup) std.Thread.SpawnError!void {
    refused += 1;
    return error.SystemResources;
}
var refused: usize = 0;

/// A dropper that counts.
fn countingDrop(_: Resolved) void {
    dropped += 1;
}
var dropped: usize = 0;

test "bounded: a host that is no name fails at once, without a thread" {
    refused = 0;
    const too_long = comptime name: {
        var text: [std.Io.net.HostName.max_len + 2]u8 = undefined;
        @memset(&text, 'a');
        break :name text;
    };
    const found = waitFor(tested, testing.io, &too_long, afterMs(testing.io, 5000), refusing, countingDrop);
    try testing.expectEqual(@as(anyerror, error.UnknownHostName), found.failure.?);
    try testing.expectEqual(@as(?*std.c.addrinfo, null), found.first);
    try testing.expectEqual(@as(usize, 0), refused);
}

test "bounded: without a thread the name is not resolved without a bound" {
    refused = 0;
    const found = waitFor(tested, testing.io, "127.0.0.1", afterMs(testing.io, 5000), refusing, countingDrop);
    try testing.expectEqual(@as(anyerror, error.SystemResources), found.failure.?);
    try testing.expectEqual(@as(?*std.c.addrinfo, null), found.first);
    try testing.expectEqual(@as(usize, 1), refused);
}

test "bounded: a name resolves within its bound, and the answer is the caller's" {
    const found = bounded(tested, testing.io, "127.0.0.1", afterMs(testing.io, 5000));
    const list = found.first orelse return error.TestUnexpectedResult;
    defer std.c.freeaddrinfo(list);
    try testing.expectEqual(@as(i32, std.posix.AF.INET), list.family);
}

test "bounded: a deadline that passed is kept, and the answer that comes late is dropped" {
    dropped = 0;
    const found = waitFor(tested, testing.io, "127.0.0.1", afterMs(testing.io, 0) - 1, spawnThread, countingDrop);
    try testing.expectEqual(@as(anyerror, error.NameLookupTimedOut), found.failure.?);
    try testing.expectEqual(@as(?*std.c.addrinfo, null), found.first);
    // The thread's answer is nobody's: it is dropped once it comes.
    var waited: u32 = 0;
    while (dropped == 0) : (waited += 5) {
        if (waited >= 5000) return error.TestUnexpectedResult;
        try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
    }
    try testing.expectEqual(@as(usize, 1), dropped);
}

test "lookup: the waiter that still waits gets the answer; one that gave up left it to the thread" {
    const Tally = struct {
        var calls: usize = 0;
        var got: ?*std.c.addrinfo = null;
        fn drop(found: Resolved) void {
            calls += 1;
            got = found.first;
        }
    };
    var list: std.c.addrinfo = .{
        .flags = .{},
        .family = std.posix.AF.INET,
        .socktype = std.posix.SOCK.STREAM,
        .protocol = 0,
        .addrlen = 0,
        .canonname = null,
        .addr = null,
        .next = null,
    };
    Tally.calls = 0;

    // The waiter gave up already: the thread's answer is dropped and the lookup freed.
    const late = try tested.create(Lookup);
    late.* = .{ .gpa = tested, .state = .init(2), .drop = Tally.drop };
    late.publish(.{ .first = &list });
    try testing.expectEqual(@as(usize, 1), Tally.calls);
    try testing.expectEqual(@as(?*std.c.addrinfo, &list), Tally.got);

    // The waiter still waits: the answer is its, nothing is dropped, and it frees the lookup.
    const live = try tested.create(Lookup);
    live.* = .{ .gpa = tested, .drop = Tally.drop };
    live.publish(.{ .first = &list });
    try testing.expectEqual(@as(usize, 1), Tally.calls);
    try testing.expectEqual(@as(u8, 1), live.state.load(.acquire));
    const found = live.take();
    try testing.expectEqual(@as(?*std.c.addrinfo, &list), found.first);
}

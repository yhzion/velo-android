//! When the app reads the SSH pool's questions, and when a remote's first dial waits (#580).
//! Pure decisions, no I/O and no clock: the app's timer asks how long to wait before the next
//! read of the pool's question queue, and the app's connections ask whether their first dial
//! waits. The app keeps the timer, reads the clock and makes the calls (Kotlin `SshQuestions.kt`,
//! `AppController`).
//!
//! The SSH pool asks every question of a login through a queue the app reads: a host key, known
//! or not (the app answers a known one from its store), a password, a keyboard-interactive
//! prompt. A question nobody answers waits for the user as long as its dialog is up (#786); the
//! pool ends it only with its login. So the queue is read often
//! while a login may ask: while an SSH login dials for the first time, for a while after it
//! lost its link, and while the user has a question on screen. It is read seldom while SSH
//! logins only fail and retry, and not at all when nothing can ask.
//!
//! A first dial waits while the app's node starts, and an SSH login's also until the SSH pool
//! runs: a dial before would fail and wait for the core's retry. A login that waits has not
//! dialed and asks nothing, so the poll leaves it out, and the app asks the poll again when
//! the wait ends (#569).
//!
//! The values cross JNI as numbers (`wire`): a remote as one Int of bits and the Long time it
//! entered `reconnecting`, a status as its code, a time as a Long that is below 0 for none, and
//! the poll as a Long that is 0 for no read.

const std = @import("std");

/// A remote's status as these rules read it: the core's status (`model.Status`) by name. Its
/// code is what crosses JNI; a status these rules do not name (`error` among them) is `other`.
pub const Status = enum(u3) {
    /// `error`, or any status these rules do not name: the core retries, or it stopped.
    other = 0,
    /// The core's first state, before it dials.
    idle = 1,
    /// The core dials (also while the first dial waits: the app's row reads it so).
    connecting = 2,
    connected = 3,
    /// The link dropped after a login worked; the core keeps this status through its retries.
    reconnecting = 4,
};

/// A saved remote as the question poll sees it.
pub const Remote = struct {
    /// Its address is an SSH login (`ssh://`): only an SSH login asks questions.
    ssh: bool,
    status: Status,
    /// It stopped on a failure retrying cannot fix (the user declined a question, the host
    /// refused the password, ...): nothing dials it before the user's Reconnect.
    stopped: bool = false,
    /// Its first dial waits for the app's node or the SSH pool to start: it has not dialed yet.
    waiting: bool = false,
    /// When it entered `reconnecting` (`reconnectingSince`), on the clock the poll's `now` is
    /// read on; null when it is not reconnecting, or the time is not known.
    reconnecting_since: ?i64 = null,
};

/// How often the queue is read while an SSH login dials or a question waits, in ms.
pub const poll_ms: u32 = 300;
/// How often the queue is read while SSH logins only fail and retry, in ms. The core keeps
/// `error` or `reconnecting` through its next dial, so a retry is not seen; a saved password or
/// host key still answers it within seconds, as a question waits until the app answers it.
pub const slow_poll_ms: u32 = 5_000;
/// How long after a login lost its link the queue is still read every `poll_ms`, in ms: each new
/// login asks about the host key, and maybe a saved password answers it, so neither waits the
/// slow read.
pub const relogin_poll_ms: i64 = 30_000;

/// How often one remote wants the queue read; a later value wins over an earlier one.
const Need = enum(u2) { none, slow, fast };

/// What `remote` wants of the poll at `now`.
fn need(remote: Remote, now: i64) Need {
    if (!remote.ssh or remote.status == .connected or remote.waiting or remote.stopped) return .none;
    return switch (remote.status) {
        // Its first dial since it was connected: an unknown host key or a password is asked now.
        .idle, .connecting => .fast,
        .reconnecting => if (remote.reconnecting_since) |since|
            (if (now -| since < relogin_poll_ms) .fast else .slow)
        else
            .slow,
        .other, .connected => .slow,
    };
}

/// The poll over remotes given one at a time (`add`): `ms` is what `pollMs` gives for all of
/// them. JNI reads the remotes in pieces, so no list of them is made.
pub const Poll = struct {
    most: Need = .none,

    /// Count `remote` in, at `now`.
    pub fn add(p: *Poll, remote: Remote, now: i64) void {
        p.most = @enumFromInt(@max(@intFromEnum(p.most), @intFromEnum(need(remote, now))));
    }

    /// How long until the next read, in ms, while the user is `asking` (a question is on screen)
    /// or not; null: no read.
    pub fn ms(p: Poll, asking: bool) ?u32 {
        // A question on screen is followed until the pool drops it.
        if (asking) return poll_ms;
        return switch (p.most) {
            .fast => poll_ms,
            .slow => slow_poll_ms,
            .none => null,
        };
    }
};

/// How long until the next read of the pool's questions, in ms; null: no read. Every `poll_ms`
/// while the user is `asking` or an SSH login dials for the first time since it was connected
/// (`connecting`, `idle`), and for `relogin_poll_ms` after one lost its link (`reconnecting`
/// since its `reconnecting_since`, on the clock of `now`). Every `slow_poll_ms` while SSH logins
/// only fail and retry. No read when every SSH login is connected, stopped until Reconnect, or
/// waiting to start: then nothing can ask.
pub fn pollMs(remotes: []const Remote, asking: bool, now: i64) ?u32 {
    var poll: Poll = .{};
    for (remotes) |remote| poll.add(remote, now);
    return poll.ms(asking);
}

/// Whether a remote's first dial waits: for the app's node, which is starting (`node_starting`),
/// or, for an `ssh` login, for the SSH pool to start (`ssh_ready` false). A dial before the pool
/// runs would read "SSH is still starting" and wait for the core's retry.
pub fn firstDialWaits(ssh: bool, node_starting: bool, ssh_ready: bool) bool {
    return node_starting or (ssh and !ssh_ready);
}

/// Whether the SSH pool, now running, lets a waiting remote dial: an `ssh` login, unless the node
/// it also waits for is starting (`node_starting`; its start dials it).
pub fn dialsWhenSshReady(ssh: bool, node_starting: bool) bool {
    return ssh and !node_starting;
}

/// When a remote now in `status` entered `reconnecting`: `previous` while it stays there, `now`
/// when it just went there, null once it left. The core keeps `reconnecting` through its
/// retries, so the time is that of the link's drop.
pub fn reconnectingSince(previous: ?i64, status: Status, now: i64) ?i64 {
    return if (status == .reconnecting) previous orelse now else null;
}

/// How the values cross JNI (`VeloCore.questionPollMs` and the rest, `jni.zig`; Kotlin
/// `SshQuestions.kt` writes them). A time is on a clock that never reads below 0
/// (`SystemClock.elapsedRealtime`).
pub const wire = struct {
    /// A remote's bits: its status's code in the low three, and a flag each for `ssh`, `stopped`
    /// and `waiting`.
    pub const status_bits: i32 = 0b111;
    pub const ssh_bit: i32 = 1 << 3;
    pub const stopped_bit: i32 = 1 << 4;
    pub const waiting_bit: i32 = 1 << 5;
    /// No time: what crosses for null.
    pub const no_time: i64 = -1;
    /// No read: what crosses for a null poll. An interval of 0 would mean nothing else.
    pub const no_poll: i64 = 0;

    /// The remote of `bits` that entered `reconnecting` at `since` (below 0: none).
    pub fn remote(bits: i32, since: i64) Remote {
        return .{
            .ssh = bits & ssh_bit != 0,
            .status = status(bits & status_bits),
            .stopped = bits & stopped_bit != 0,
            .waiting = bits & waiting_bit != 0,
            .reconnecting_since = time(since),
        };
    }

    /// The status of `code`; `other` for a code these rules do not know.
    pub fn status(code: i32) Status {
        if (code < 0 or code > std.math.maxInt(u3)) return .other;
        return std.enums.fromInt(Status, @as(u3, @intCast(code))) orelse .other;
    }

    /// The time `value`; null below 0.
    pub fn time(value: i64) ?i64 {
        return if (value < 0) null else value;
    }

    /// What crosses for the time `t`.
    pub fn timeCode(t: ?i64) i64 {
        return t orelse no_time;
    }

    /// What crosses for the poll `interval`.
    pub fn pollCode(interval: ?u32) i64 {
        return interval orelse no_poll;
    }

    /// How many remotes `pollOver` reads from the arrays at a time, onto the stack: the timer
    /// asks every 300 ms while a login dials, and the rule needs no list of them.
    pub const piece = 16;

    /// What crosses for the poll over the remotes of two arrays as JNI holds them, `n_bits` Ints
    /// of bits and `n_since` Long times, while the user is `asking` or not, at `now`: one remote
    /// for each place both arrays hold. `arrays` hands them over a piece at a time (jni.zig reads
    /// a Java array's region): `arrays.bits(at, out)` fills `out` with the bits of the remotes
    /// from `at` on, and `arrays.times(at, out)` with their times.
    pub fn pollOver(arrays: anytype, n_bits: usize, n_since: usize, asking: bool, now: i64) i64 {
        const n = @min(n_bits, n_since);
        var poll: Poll = .{};
        var bits: [piece]i32 = undefined;
        var since: [piece]i64 = undefined;
        var at: usize = 0;
        while (at < n) {
            const k = @min(piece, n - at);
            arrays.bits(at, bits[0..k]);
            arrays.times(at, since[0..k]);
            for (bits[0..k], since[0..k]) |b, s| poll.add(remote(b, s), now);
            at += k;
        }
        return pollCode(poll.ms(asking));
    }
};

const testing = std.testing;

// The cases below are SshQuestionsTest's before #580, case for case, where the Kotlin rules were
// tested: an ssh:// login is `ssh`, an https:// address is not, and a remote stopped on
// "declined" (a failure retrying cannot fix) is `stopped`.

/// An SSH login that dials for the first time: the Kotlin tests' `dialing`.
const dialing: Remote = .{ .ssh = true, .status = .connecting };
/// An https:// remote that dials: never an SSH question.
const https: Remote = .{ .ssh = false, .status = .connecting };

fn with(r: Remote, status: Status) Remote {
    var out = r;
    out.status = status;
    return out;
}

test "the poll intervals are 300 ms, 5 s, and 300 ms for 30 s after a link dropped" {
    try testing.expectEqual(@as(u32, 300), poll_ms);
    try testing.expectEqual(@as(u32, 5_000), slow_poll_ms);
    try testing.expectEqual(@as(i64, 30_000), relogin_poll_ms);
}

test "nothing is read while no SSH login can ask" {
    try testing.expectEqual(@as(?u32, null), pollMs(&.{}, false, 0));
    try testing.expectEqual(@as(?u32, null), pollMs(&.{https}, false, 0));
}

test "the queue is read every 300 ms while an SSH login dials for the first time" {
    try testing.expectEqual(@as(?u32, poll_ms), pollMs(&.{ https, dialing }, false, 0));
    try testing.expectEqual(@as(?u32, poll_ms), pollMs(&.{with(dialing, .idle)}, false, 0));
    // One that dials is enough, whatever the others do.
    try testing.expectEqual(@as(?u32, poll_ms), pollMs(&.{ with(dialing, .other), dialing }, false, 0));
}

test "the queue is read every 5 s while SSH logins only fail and retry" {
    // Between the core's retries (it keeps "error" or "reconnecting" through the next dial): a saved answer still goes in time.
    try testing.expectEqual(@as(?u32, slow_poll_ms), pollMs(&.{with(dialing, .other)}, false, 0));
    try testing.expectEqual(@as(?u32, slow_poll_ms), pollMs(&.{with(dialing, .reconnecting)}, false, 0));
}

test "nothing is read while every SSH login is connected, stopped or waiting to start" {
    try testing.expectEqual(@as(?u32, null), pollMs(&.{with(dialing, .connected)}, false, 0));
    var stopped = with(dialing, .other);
    stopped.stopped = true;
    try testing.expectEqual(@as(?u32, null), pollMs(&.{stopped}, false, 0));
    // Waiting for the pool or the node to start: nothing dials yet (#569: the app asks again once the wait ends).
    var waiting = dialing;
    waiting.waiting = true;
    try testing.expectEqual(@as(?u32, null), pollMs(&.{waiting}, false, 0));
    try testing.expectEqual(@as(?u32, null), pollMs(&.{with(waiting, .idle)}, false, 0));
}

test "a question on screen is read every 300 ms until the pool drops it" {
    var stopped = with(dialing, .other);
    stopped.stopped = true;
    try testing.expectEqual(@as(?u32, poll_ms), pollMs(&.{stopped}, true, 0));
    try testing.expectEqual(@as(?u32, poll_ms), pollMs(&.{}, true, 0));
}

test "a login that lost its link is read every 300 ms while it logs in again" {
    // Each new login asks about the host key, and a saved password may answer it: read every
    // 300 ms for the first 30 s after the link dropped, so neither waits 5 s.
    const dropped: Remote = .{ .ssh = true, .status = .reconnecting, .reconnecting_since = 1_000 };
    try testing.expectEqual(@as(?u32, poll_ms), pollMs(&.{dropped}, false, 1_000));
    try testing.expectEqual(@as(?u32, poll_ms), pollMs(&.{dropped}, false, 1_000 + relogin_poll_ms - 1));
    try testing.expectEqual(@as(?u32, slow_poll_ms), pollMs(&.{dropped}, false, 1_000 + relogin_poll_ms));
    var unknown = dropped;
    unknown.reconnecting_since = null;
    try testing.expectEqual(@as(?u32, slow_poll_ms), pollMs(&.{unknown}, false, 1_000));
    // Only while it is still reconnecting, and not when it stopped for good.
    try testing.expectEqual(@as(?u32, slow_poll_ms), pollMs(&.{with(dropped, .other)}, false, 1_000));
    var stopped = dropped;
    stopped.stopped = true;
    try testing.expectEqual(@as(?u32, null), pollMs(&.{stopped}, false, 1_000));
    // A pending question is read often whenever.
    try testing.expectEqual(@as(?u32, poll_ms), pollMs(&.{dropped}, true, 1_000 + 10 * relogin_poll_ms));
}

test "the time a remote entered reconnecting is kept while it stays there" {
    try testing.expectEqual(@as(?i64, null), reconnectingSince(null, .connected, 5));
    try testing.expectEqual(@as(?i64, 5), reconnectingSince(null, .reconnecting, 5));
    try testing.expectEqual(@as(?i64, 5), reconnectingSince(5, .reconnecting, 9_000));
    try testing.expectEqual(@as(?i64, null), reconnectingSince(5, .connected, 9_000));
    try testing.expectEqual(@as(?i64, null), reconnectingSince(5, .other, 9_000));
    // Dialing for the first time is not reconnecting.
    try testing.expectEqual(@as(?i64, null), reconnectingSince(null, .idle, 5));
    try testing.expectEqual(@as(?i64, null), reconnectingSince(null, .connecting, 5));
}

test "a first dial waits for the starting node, and an SSH login's for the pool too" {
    try testing.expect(!firstDialWaits(false, false, false));
    try testing.expect(firstDialWaits(false, true, true));
    try testing.expect(firstDialWaits(true, false, false));
    try testing.expect(!firstDialWaits(true, false, true));
    // A cold start with the node on: an SSH login waits for both.
    try testing.expect(firstDialWaits(true, true, false));
    try testing.expect(firstDialWaits(true, true, true));
}

test "the pool's start dials a waiting SSH login, unless the node it also waits for is starting" {
    try testing.expect(dialsWhenSshReady(true, false));
    try testing.expect(!dialsWhenSshReady(true, true));
    try testing.expect(!dialsWhenSshReady(false, false));
}

test "the poll over remotes added one by one is the poll of all of them" {
    const lists = [_][]const Remote{
        &.{},
        &.{https},
        &.{ https, dialing },
        &.{with(dialing, .other)},
        &.{ with(dialing, .connected), with(dialing, .reconnecting) },
    };
    for (lists) |remotes| {
        for ([_]bool{ false, true }) |asking| {
            var poll: Poll = .{};
            for (remotes) |r| poll.add(r, 0);
            try testing.expectEqual(pollMs(remotes, asking, 0), poll.ms(asking));
        }
    }
}

test "a remote crosses JNI as one Int of bits and the time it entered reconnecting" {
    const w = wire;
    try testing.expectEqual(Remote{ .ssh = true, .status = .connecting }, w.remote(@intFromEnum(Status.connecting) | w.ssh_bit, w.no_time));
    try testing.expectEqual(
        Remote{ .ssh = false, .status = .reconnecting, .stopped = true, .waiting = true, .reconnecting_since = 1_000 },
        w.remote(@intFromEnum(Status.reconnecting) | w.stopped_bit | w.waiting_bit, 1_000),
    );
    try testing.expectEqual(Remote{ .ssh = false, .status = .other }, w.remote(0, -5));
    // The bits do not overlap, and the status takes the low three.
    try testing.expectEqual(@as(i32, 0b111), w.status_bits);
    try testing.expectEqual(@as(i32, 0), w.status_bits & (w.ssh_bit | w.stopped_bit | w.waiting_bit));
    try testing.expectEqual(@as(i32, 0), w.ssh_bit & (w.stopped_bit | w.waiting_bit));
    try testing.expectEqual(@as(i32, 0), w.stopped_bit & w.waiting_bit);
}

test "each status crosses JNI as its code, and a code these rules do not know is other" {
    for (std.enums.values(Status)) |s| try testing.expectEqual(s, wire.status(@intFromEnum(s)));
    try testing.expectEqual(Status.other, wire.status(5));
    try testing.expectEqual(Status.other, wire.status(7));
    try testing.expectEqual(Status.other, wire.status(-1));
    // Bits above the status's do not change it.
    try testing.expectEqual(Status.idle, wire.remote(@intFromEnum(Status.idle) | wire.waiting_bit, wire.no_time).status);
}

test "a time below 0 crosses JNI as none, and none as -1" {
    try testing.expectEqual(@as(i64, -1), wire.no_time);
    try testing.expectEqual(@as(?i64, null), wire.time(-1));
    try testing.expectEqual(@as(?i64, null), wire.time(std.math.minInt(i64)));
    try testing.expectEqual(@as(?i64, 0), wire.time(0));
    try testing.expectEqual(@as(?i64, 9_000), wire.time(9_000));
    try testing.expectEqual(wire.no_time, wire.timeCode(null));
    try testing.expectEqual(@as(i64, 5), wire.timeCode(5));
}

test "no read crosses JNI as 0, an interval as its ms" {
    try testing.expectEqual(@as(i64, 0), wire.no_poll);
    try testing.expectEqual(wire.no_poll, wire.pollCode(null));
    try testing.expectEqual(@as(i64, 300), wire.pollCode(poll_ms));
    try testing.expectEqual(@as(i64, 5_000), wire.pollCode(slow_poll_ms));
}

/// Arrays as JNI hands them to `wire.pollOver`, from slices: each piece read is kept, and a read
/// past an array's end stops the test in any build mode (the VM would throw).
const TestArrays = struct {
    bits_of: []const i32,
    since_of: []const i64,
    reads: *std.ArrayList([2]usize),

    pub fn bits(a: TestArrays, at: usize, out: []i32) void {
        if (at + out.len > a.bits_of.len) @panic("a read past the end of the bits");
        a.reads.append(testing.allocator, .{ at, out.len }) catch @panic("out of memory");
        @memcpy(out, a.bits_of[at..][0..out.len]);
    }

    pub fn times(a: TestArrays, at: usize, out: []i64) void {
        if (at + out.len > a.since_of.len) @panic("a read past the end of the times");
        @memcpy(out, a.since_of[at..][0..out.len]);
    }
};

/// `wire.pollOver` over `bits` and `since`; `pieces` gets each piece read, as (at, len).
fn pollOverTest(bits: []const i32, since: []const i64, asking: bool, now: i64, pieces: *std.ArrayList([2]usize)) i64 {
    return wire.pollOver(TestArrays{ .bits_of = bits, .since_of = since, .reads = pieces }, bits.len, since.len, asking, now);
}

fn Quiet(comptime n: usize) type {
    return struct { bits: [n]i32, since: [n]i64 };
}

/// `n` remotes that want no read, `slow` (an SSH login that fails and retries) at `at` if given.
fn quietRemotes(comptime n: usize, at: ?usize) Quiet(n) {
    var out: Quiet(n) = undefined;
    for (&out.bits, &out.since) |*b, *s| {
        b.* = @intFromEnum(Status.connecting); // an https remote that dials: never a read
        s.* = wire.no_time;
    }
    if (n > 0) if (at) |i| {
        out.bits[i] = @intFromEnum(Status.connecting) | wire.ssh_bit;
    };
    return out;
}

test "JNI reads the remotes 16 at a time, and the poll is the poll of all of them" {
    try testing.expectEqual(@as(usize, 16), wire.piece);
    const counts = [_]usize{ 0, 1, 16, 17, 33 };
    inline for (counts) |n| {
        var pieces: std.ArrayList([2]usize) = .empty;
        defer pieces.deinit(testing.allocator);
        // An SSH login that dials, last: the whole of the last piece is read.
        const r = quietRemotes(n, if (n == 0) null else n - 1);
        const want = wire.pollCode(pollMs(&blk: {
            var all: [n]Remote = undefined;
            for (&all, r.bits, r.since) |*x, b, s| x.* = wire.remote(b, s);
            break :blk all;
        }, false, 0));
        try testing.expectEqual(want, pollOverTest(&r.bits, &r.since, false, 0, &pieces));
        try testing.expectEqual(@as(i64, if (n == 0) wire.no_poll else poll_ms), want);
        // The pieces cover each remote once, in order, none longer than `piece`.
        var next: usize = 0;
        for (pieces.items) |p| {
            try testing.expectEqual(next, p[0]);
            try testing.expect(p[1] > 0 and p[1] <= wire.piece);
            next += p[1];
        }
        try testing.expectEqual(n, next);
        try testing.expectEqual((n + wire.piece - 1) / wire.piece, pieces.items.len);
    }
}

test "JNI reads one remote for each place both arrays hold" {
    var pieces: std.ArrayList([2]usize) = .empty;
    defer pieces.deinit(testing.allocator);
    // The SSH login that dials is past the shorter array: it is not read, and nothing past its end is.
    const r = quietRemotes(20, 18);
    try testing.expectEqual(wire.no_poll, pollOverTest(&r.bits, r.since[0..17], false, 0, &pieces));
    try testing.expectEqual(wire.no_poll, pollOverTest(r.bits[0..17], &r.since, false, 0, &pieces));
    try testing.expectEqual(@as(i64, poll_ms), pollOverTest(&r.bits, r.since[0..19], false, 0, &pieces));
    try testing.expectEqual(@as(i64, poll_ms), pollOverTest(r.bits[0..19], &r.since, false, 0, &pieces));
    // No remotes at all, or no times: no read, unless the user is asking.
    try testing.expectEqual(wire.no_poll, pollOverTest(&r.bits, &.{}, false, 0, &pieces));
    try testing.expectEqual(@as(i64, poll_ms), pollOverTest(&.{}, &r.since, true, 0, &pieces));
}

test "JNI finds a remote that wants reads in the second or third piece" {
    var pieces: std.ArrayList([2]usize) = .empty;
    defer pieces.deinit(testing.allocator);
    // A fast one at each place of the second piece and the one of the third.
    for ([_]usize{ 16, 20, 31, 32 }) |at| {
        var r = quietRemotes(33, at);
        try testing.expectEqual(@as(i64, poll_ms), pollOverTest(&r.bits, &r.since, false, 0, &pieces));
        // Only slow there (a login that fails and retries): the slow read, from that piece too.
        r.bits[at] = @intFromEnum(Status.other) | wire.ssh_bit;
        try testing.expectEqual(@as(i64, slow_poll_ms), pollOverTest(&r.bits, &r.since, false, 0, &pieces));
        // A login that lost its link in that piece: its time crosses from the same place.
        r.bits[at] = @intFromEnum(Status.reconnecting) | wire.ssh_bit;
        r.since[at] = 1_000;
        try testing.expectEqual(@as(i64, poll_ms), pollOverTest(&r.bits, &r.since, false, 1_000 + relogin_poll_ms - 1, &pieces));
        try testing.expectEqual(@as(i64, slow_poll_ms), pollOverTest(&r.bits, &r.since, false, 1_000 + relogin_poll_ms, &pieces));
    }
}

/// The answers the JVM tests' stand-ins for these rules give, as the values cross JNI (#585).
/// Kotlin's `SshRulesTable` (app/src/test, fidelity/) reads these rows from this file, one to a
/// line in this shape, and answers nothing else; the test below checks each against the rule. So
/// a stand-in cannot answer what the rule does not.
const stand_in = struct {
    /// questionPollMs(remotes, reconnectingSince, asking, now): the poll, at any `now`.
    const polls = [_]struct { remotes: []const i32, since: []const i64, asking: bool, ms: i64 }{
        .{ .remotes = &.{}, .since = &.{}, .asking = false, .ms = 0 },
        .{ .remotes = &.{}, .since = &.{}, .asking = true, .ms = 300 },
        // One SSH login (8) that waits (32) to start, as idle (1) or connecting (2).
        .{ .remotes = &.{41}, .since = &.{-1}, .asking = false, .ms = 0 },
        .{ .remotes = &.{42}, .since = &.{-1}, .asking = false, .ms = 0 },
        // One SSH login that dials, as idle or connecting.
        .{ .remotes = &.{9}, .since = &.{-1}, .asking = false, .ms = 300 },
        .{ .remotes = &.{10}, .since = &.{-1}, .asking = false, .ms = 300 },
        // One SSH login that connected (3).
        .{ .remotes = &.{11}, .since = &.{-1}, .asking = false, .ms = 0 },
        // One SSH login that failed and retries (`error`: no status the rules name): the slow read.
        .{ .remotes = &.{8}, .since = &.{-1}, .asking = false, .ms = 5000 },
    };
    /// firstDialWaits(sshLogin, nodeStarting, sshReady) = waits, for every input.
    const first_dial_waits = [_][4]bool{
        .{ false, false, false, false },
        .{ false, false, true, false },
        .{ false, true, false, true },
        .{ false, true, true, true },
        .{ true, false, false, true },
        .{ true, false, true, false },
        .{ true, true, false, true },
        .{ true, true, true, true },
    };
    /// dialsWhenSshReady(sshLogin, nodeStarting) = dials, for every input.
    const dials_when_ssh_ready = [_][3]bool{
        .{ false, false, false },
        .{ false, true, false },
        .{ true, false, true },
        .{ true, true, false },
    };
    /// reconnectingSince(previous, status, now) = since, at any `now`.
    const reconnecting_since = [_][3]i64{
        .{ -1, 0, -1 },
        .{ -1, 1, -1 },
        .{ -1, 2, -1 },
        .{ -1, 3, -1 },
    };
};

/// The times the stand-ins' rows are checked at: they answer at any.
const any_now = [_]i64{ 0, 1_000, relogin_poll_ms, std.math.maxInt(i64) };

test "the JVM tests' stand-ins answer as the rules do" {
    for (stand_in.polls) |row| {
        try testing.expectEqual(row.remotes.len, row.since.len);
        for (any_now) |now| {
            var pieces: std.ArrayList([2]usize) = .empty;
            defer pieces.deinit(testing.allocator);
            try testing.expectEqual(row.ms, pollOverTest(row.remotes, row.since, row.asking, now, &pieces));
        }
    }
    for (stand_in.first_dial_waits) |row| try testing.expectEqual(row[3], firstDialWaits(row[0], row[1], row[2]));
    for (stand_in.dials_when_ssh_ready) |row| try testing.expectEqual(row[2], dialsWhenSshReady(row[0], row[1]));
    for (stand_in.reconnecting_since) |row| for (any_now) |now| {
        try testing.expectEqual(row[2], wire.timeCode(reconnectingSince(wire.time(row[0]), wire.status(@intCast(row[1])), now)));
    };
}

test "the stand-ins answer the two dial rules for every input" {
    // So the default stand-in is these rules, not a guess of them.
    var seen_waits: [8]bool = @splat(false);
    for (stand_in.first_dial_waits) |row| seen_waits[@as(usize, @intFromBool(row[0])) * 4 + @as(usize, @intFromBool(row[1])) * 2 + @intFromBool(row[2])] = true;
    try testing.expectEqual(@as([8]bool, @splat(true)), seen_waits);
    try testing.expectEqual(@as(usize, 8), stand_in.first_dial_waits.len);
    var seen_dials: [4]bool = @splat(false);
    for (stand_in.dials_when_ssh_ready) |row| seen_dials[@as(usize, @intFromBool(row[0])) * 2 + @intFromBool(row[1])] = true;
    try testing.expectEqual(@as([4]bool, @splat(true)), seen_dials);
    try testing.expectEqual(@as(usize, 4), stand_in.dials_when_ssh_ready.len);
}

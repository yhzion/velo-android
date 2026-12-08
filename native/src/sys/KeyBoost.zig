//! The boost a key's lift is drawn with (#419): a performance-hint session over the UI thread and
//! the RenderThread, told as a finger leaves the key, so that the lift's first frame runs as a
//! press's does. On the Velvet a press's frame is drawn on a big core, with the touch's boost, and
//! a lift's first frame starts on a little core at its lowest clock, with none: 11 to 17 ms there
//! against 6 to 7 ms on a big core, and the frame misses its deadline in a fifth to a third of the
//! lifts (docs/perf.md, "Key press feel"). `APerformanceHint_notifyWorkloadIncrease` (the NDK's
//! android/performance_hint.h, API 36) asks for that boost as the face starts to rise.
//!
//! `APerformanceHint_getManager` and `APerformanceHint_createSession` are libandroid's since API 33
//! and `APerformanceHint_notifyWorkloadIncrease` since API 36, and the app runs from API 30: linked
//! in, the missing symbols would stop libvelocore loading on API 30 to 32, so the three are found
//! with dlsym at the first press instead. On a phone that has no hint sessions the session is
//! refused once and the boost is nothing, as it is for HWUI's own sessions, which HWUI never
//! opened for this app; nothing else happens, and nothing costs anything after the refusal.
//!
//! Kotlin calls `start` as a finger lands on a key (`KeyCapPress.down`), while the touch's boost
//! covers the making of the session, and `increase` as it lifts (`KeyCapPress.rise`). The calls
//! come on the main thread, one at a time; the lock keeps a `start` of one thread apart from
//! another's, as ssh.zig's `load` keeps the library's load apart.
const std = @import("std");
const jni = @import("jni.zig");

const Manager = opaque {};
const Session = opaque {};

/// `android/performance_hint.h`, each dlsym'd (the header comment says why).
const GetManager = *const fn () callconv(.c) ?*Manager;
const CreateSession = *const fn (manager: *Manager, thread_ids: [*]const u32, size: usize, target_duration_nanos: i64) callconv(.c) ?*Session;
const NotifyWorkloadIncrease = *const fn (session: *Session, cpu: bool, gpu: bool, identifier: [*:0]const u8) callconv(.c) c_int;

/// The session's threads: the UI thread, then every RenderThread the process has, as many as this.
/// A window that went away can leave a tid behind that the phone refuses, so a session that fails
/// with them is asked again over the UI thread alone.
const max_threads = 5;

var lock: std.c.pthread_mutex_t = .{};
var session: ?*Session = null;

/// A phone without hint sessions: `start` is refused once and never asked again.
var refused = false;

/// Makes the session over the UI thread `ui_tid` and the RenderThread(s), whose work is to fit
/// `frame_period_nanos`, the first time it is asked; whether a session stands after it.
pub fn start(ui_tid: i32, frame_period_nanos: i64) bool {
    _ = std.c.pthread_mutex_lock(&lock);
    defer _ = std.c.pthread_mutex_unlock(&lock);
    if (session != null) return true;
    if (refused) return false;
    refused = true; // every way out of here but one leaves nothing to ask for again

    const lib = std.c.dlopen("libandroid.so", .{ .NOW = true }) orelse {
        jni.log(.info, "key boost: no libandroid.so: {s}", .{std.mem.span(std.c.dlerror() orelse "?")});
        return false;
    };
    const get_manager: GetManager = @ptrCast(@alignCast(std.c.dlsym(lib, "APerformanceHint_getManager") orelse {
        jni.log(.info, "key boost: no APerformanceHint_getManager: no hint sessions on this phone", .{});
        return false;
    }));
    const create: CreateSession = @ptrCast(@alignCast(std.c.dlsym(lib, "APerformanceHint_createSession") orelse {
        jni.log(.info, "key boost: no APerformanceHint_createSession: no hint sessions on this phone", .{});
        return false;
    }));
    increase_fn = @ptrCast(@alignCast(std.c.dlsym(lib, "APerformanceHint_notifyWorkloadIncrease") orelse {
        jni.log(.info, "key boost: no APerformanceHint_notifyWorkloadIncrease: below API 36, nothing to ask", .{});
        return false;
    }));
    // libandroid.so stays loaded in the app process whatever this handle says, so the symbols
    // outlive it.
    _ = std.c.dlclose(lib);

    const manager = get_manager() orelse {
        jni.log(.info, "key boost: no hint session manager on this phone", .{});
        return false;
    };

    var tids: [max_threads]u32 = undefined;
    tids[0] = @intCast(ui_tid);
    var n: usize = 1 + renderThreadTids(tids[1..]);
    session = create(manager, &tids, n, frame_period_nanos);
    if (session == null and n > 1) {
        // A tid that left the process (a window's RenderThread gone with its window): the UI thread
        // alone still names this process.
        n = 1;
        session = create(manager, &tids, n, frame_period_nanos);
    }
    if (session == null) {
        jni.log(.info, "key boost: the phone refused the session, boostless", .{});
        return false;
    }
    refused = false;
    jni.log(.info, "key boost: session over {d} threads, target {d} ns", .{ n, frame_period_nanos });
    return true;
}

/// `APerformanceHint_notifyWorkloadIncrease`, found by `start`.
var increase_fn: ?NotifyWorkloadIncrease = null;

/// Whether the first hint's answer was logged: the one look at what the phone does with the ask.
var first_ask_logged = false;

/// The finger left: the lift's frames are to run as a press's. False with no session, or when the
/// phone rate-limited the hint (EBUSY), which costs nothing.
pub fn increase() bool {
    _ = std.c.pthread_mutex_lock(&lock);
    defer _ = std.c.pthread_mutex_unlock(&lock);
    const notify = increase_fn orelse return false;
    const s = session orelse return false;
    // cpu and gpu: the frame is drawn on both; the renderer's draw commands and their execution.
    const rc = notify(s, true, true, "velo-key-lift");
    if (!first_ask_logged) {
        first_ask_logged = true;
        jni.log(.info, "key boost: hint asked, rc={d}", .{rc});
    }
    return rc == 0;
}

/// The tids of the threads named RenderThread, up to `out`'s length: a window that never opened one
/// gives none. The oldest first, as /proc/self/task lists them.
fn renderThreadTids(out: []u32) usize {
    // The scan runs once, at the session's making: an io of its own is not kept after it.
    var threaded = std.Io.Threaded.init(std.heap.c_allocator, .{});
    defer threaded.deinit();
    const io = threaded.io();
    var tasks = std.Io.Dir.openDirAbsolute(io, "/proc/self/task", .{ .iterate = true }) catch return 0;
    defer tasks.close(io);
    var it = tasks.iterate();
    var n: usize = 0;
    while (it.next(io) catch null) |entry| {
        if (n == out.len) return n;
        var path: [64]u8 = undefined;
        const sub = std.fmt.bufPrint(&path, "{s}/comm", .{entry.name}) catch continue;
        var comm = tasks.openFile(io, sub, .{}) catch continue;
        defer comm.close(io);
        var buf: [64]u8 = undefined;
        const read = comm.readPositionalAll(io, &buf, 0) catch continue;
        const name = std.mem.sliceTo(buf[0..read], '\n');
        if (std.mem.eql(u8, name, "RenderThread")) {
            out[n] = std.fmt.parseInt(u32, entry.name, 10) catch continue;
            n += 1;
        }
    }
    return n;
}

test "KeyBoost: a phone with no libandroid refuses the session once and the boost is nothing" {
    // The host test build has no libandroid.so; on a phone without hint sessions the symbols are
    // missing instead, and this is the same refusal.
    try std.testing.expectEqual(false, start(1, 16_666_666));
    try std.testing.expectEqual(false, start(1, 16_666_666));
    try std.testing.expectEqual(false, increase());
}

test "KeyBoost: renderThreadTids reads the RenderThreads of the test process itself, or none" {
    var tids: [max_threads]u32 = undefined;
    const n = renderThreadTids(&tids);
    try std.testing.expect(n <= max_threads);
    for (tids[0..n]) |tid| {
        var buf: [64]u8 = undefined;
        const path = try std.fmt.bufPrint(&buf, "/proc/self/task/{d}/comm", .{tid});
        var comm = try std.Io.Dir.openFileAbsolute(std.testing.io, path, .{});
        defer comm.close(std.testing.io);
        var name: [64]u8 = undefined;
        const read = try comm.readPositionalAll(std.testing.io, &name, 0);
        try std.testing.expectEqualStrings("RenderThread", std.mem.sliceTo(name[0..read], '\n'));
    }
}

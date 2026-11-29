//! The shake that moves the Dynamic rail (#301), felt on a thread of the core: it reads the NDK
//! sensor queue (`ASensorManager`) on its own `ALooper`, turns each sample into screen axes and
//! hands it to `input/RailShake.zig`'s `Detector`. Only a completed shake reaches Kotlin, as one
//! `onShake()` call on the listener `start` was given: the samples, about fifty a second, never
//! cross into the JVM. jni.zig exposes `sensorKind`, `start`, `rotate` and `stop` to Kotlin
//! (io.github.yhzion.velo.RailNative).
//!
//! One thread at most, for the process. `start` returns once the thread has the sensor on (or
//! could not turn it on); `stop` turns the sensor off, wakes the thread's looper, and joins it.
//! The JNI calls come from the main thread, and the lock keeps a start and a stop apart.
const std = @import("std");
const jni = @import("jni.zig");
const Trace = @import("pane").Trace;
const shake = @import("../input/RailShake.zig");

const c = jni.c;
const Env = jni.Env;

const ASensorManager = opaque {};
const ASensor = opaque {};
const ASensorEventQueue = opaque {};
const ALooper = opaque {};

/// `ASensorEvent` of the NDK's android/sensor.h (version 104): the sample's values are `data`.
const ASensorEvent = extern struct {
    version: i32,
    sensor: i32,
    type: i32,
    reserved0: i32,
    timestamp: i64,
    data: [16]f32,
    flags: u32,
    reserved1: [3]i32,
};

comptime {
    // The NDK puts `sizeof(ASensorEvent)` in `version`; a layout that drifts from it reads garbage.
    std.debug.assert(@sizeOf(ASensorEvent) == 104);
}

extern "android" fn ASensorManager_getInstanceForPackage(package_name: ?[*:0]const u8) ?*ASensorManager;
extern "android" fn ASensorManager_getDefaultSensor(manager: *ASensorManager, sensor_type: c_int) ?*const ASensor;
extern "android" fn ASensorManager_createEventQueue(manager: *ASensorManager, looper: *ALooper, ident: c_int, callback: ?*const anyopaque, data: ?*anyopaque) ?*ASensorEventQueue;
extern "android" fn ASensorManager_destroyEventQueue(manager: *ASensorManager, queue: *ASensorEventQueue) c_int;
extern "android" fn ASensorEventQueue_registerSensor(queue: *ASensorEventQueue, sensor: *const ASensor, sampling_period_us: i32, max_batch_report_latency_us: i64) c_int;
extern "android" fn ASensorEventQueue_disableSensor(queue: *ASensorEventQueue, sensor: *const ASensor) c_int;
extern "android" fn ASensorEventQueue_getEvents(queue: *ASensorEventQueue, events: [*]ASensorEvent, count: usize) isize;
extern "android" fn ALooper_prepare(opts: c_int) ?*ALooper;
extern "android" fn ALooper_acquire(looper: *ALooper) void;
extern "android" fn ALooper_release(looper: *ALooper) void;
extern "android" fn ALooper_wake(looper: *ALooper) void;
extern "android" fn ALooper_pollOnce(timeout_ms: c_int, out_fd: ?*c_int, out_events: ?*c_int, out_data: ?*?*anyopaque) c_int;

/// `ASENSOR_TYPE_ACCELEROMETER`: acceleration with gravity in it.
const type_accelerometer: i32 = 1;
/// `ASENSOR_TYPE_LINEAR_ACCELERATION`: acceleration with gravity taken out by the device.
const type_linear_acceleration: i32 = 10;
/// `ALOOPER_PREPARE_ALLOW_NON_CALLBACKS`: the queue has no callback, so `ALooper_pollOnce`
/// returns its `ident` when samples wait.
const allow_non_callbacks: c_int = 1;
const ALOOPER_POLL_ERROR: c_int = -4;
/// What `ALooper_pollOnce` returns when the queue has samples.
const queue_ident: c_int = 1;
/// Time between samples asked of the sensor, in µs. derived: #301's ~20 ms
/// (`SENSOR_DELAY_GAME`); peaks assumed 150–300 ms apart get 7–15 samples each, and 50 Hz stays
/// below the 200 Hz Android 12+ grants without HIGH_SAMPLING_RATE_SENSORS.
const sample_interval_us: i32 = 20 * std.time.us_per_ms;
/// Longest the sensor may hold samples back to deliver them together, in µs: none, so a shake
/// is felt as it happens.
const no_batching_us: i64 = 0;
/// Samples read from the queue at once. derived: 20 ms samples and a thread woken for each
/// batch; 16 holds 320 ms of samples if the thread was late.
const batch_len = 16;

/// Which sensor a shake is felt with: the code `RailNative.shakeSensor()` returns.
pub const Kind = enum(u8) {
    none = 0,
    linear_acceleration = 1,
    accelerometer = 2,

    /// The NDK sensor type the kind reads; null for none.
    fn sensorType(kind: Kind) ?i32 {
        return switch (kind) {
            .none => null,
            .linear_acceleration => type_linear_acceleration,
            .accelerometer => type_accelerometer,
        };
    }
};

/// The sensor to use: linear acceleration when the device has it (gravity already out), else
/// the accelerometer through `GravityFilter`, else none.
pub fn choose(has_linear: bool, has_accelerometer: bool) Kind {
    if (has_linear) return .linear_acceleration;
    if (has_accelerometer) return .accelerometer;
    return .none;
}

/// A screen rotation of Android's `Display.getRotation()` (0-3); any other value is 0.
pub fn rotationOf(value: i32) u2 {
    return std.math.cast(u2, value) orelse 0;
}

/// The package the sensor manager is asked for: the process name in `cmdline` (the bytes of
/// /proc/self/cmdline, NUL-separated), without a `:name` of a process of its own. An app's main
/// process is named for its package. Null when there is none.
pub fn packageOf(cmdline: []const u8) ?[]const u8 {
    const name = cmdline[0 .. std.mem.findScalar(u8, cmdline, 0) orelse cmdline.len];
    const package = name[0 .. std.mem.findScalar(u8, name, ':') orelse name.len];
    return if (package.len == 0) null else package;
}

/// One sample's way from the sensor to the detector, the thread's state between samples.
pub const Feel = struct {
    kind: Kind,
    filter: shake.GravityFilter = .{},
    detector: shake.Detector = .{},

    /// Feeds one sample of the kind's sensor, in device axes and m/s², taken at `t_ns` with the
    /// screen at `rotation`. True when it completes a shake. The accelerometer's gravity is taken
    /// out in device axes, where it stays put while the screen turns.
    pub fn sample(self: *Feel, rotation: u2, x: f32, y: f32, z: f32, t_ns: i64) bool {
        const linear: [3]f32 = switch (self.kind) {
            .none => return false,
            .linear_acceleration => .{ x, y, z },
            .accelerometer => self.filter.apply(x, y, z, t_ns),
        };
        const screen = shake.toScreen(rotation, linear[0], linear[1]);
        return self.detector.offer(screen[0], screen[1], linear[2], t_ns);
    }
};

/// Guards everything below. Held for a whole `start` or `stop`; the thread takes it only to say
/// it is ready.
var lock: std.c.pthread_mutex_t = .{};
var ready_cv: std.c.pthread_cond_t = .{};

/// The running thread, with what `stop` needs to end it; null when none runs.
var running: ?Running = null;
/// The screen rotation samples are turned by (`Display.getRotation()`); `rotate` sets it.
var turn_now = std.atomic.Value(u8).init(0);
/// Set by `stop` before it wakes the looper: the thread ends at its next wake.
var stopping = std.atomic.Value(bool).init(false);

const Running = struct {
    thread: std.Thread,
    /// Global reference to the listener.
    listener: c.jobject,
    /// The thread's own looper, with a reference `stop` releases after the join.
    looper: *ALooper,
};

/// What the thread says once it has the sensor on, or could not.
const Ready = struct {
    done: bool = false,
    looper: ?*ALooper = null,
};

/// The sensor manager and the default sensor of `kind`'s type.
fn sensorOf(manager: *ASensorManager, kind: Kind) ?*const ASensor {
    return ASensorManager_getDefaultSensor(manager, kind.sensorType() orelse return null);
}

/// The sensor manager for this app's package (read from /proc/self/cmdline), or for the caller's
/// own UID when the name cannot be read.
fn sensorManager() ?*ASensorManager {
    var buf: [256]u8 = @splat(0);
    var len: usize = 0;
    const fd = std.c.open("/proc/self/cmdline", .{ .ACCMODE = .RDONLY, .CLOEXEC = true });
    if (fd >= 0) {
        defer _ = std.c.close(fd);
        // One byte stays NUL, which ends the name a full buffer cut.
        const n = std.c.read(fd, &buf, buf.len - 1);
        if (n > 0) len = @intCast(n);
    }
    const package = packageOf(buf[0..len]) orelse return ASensorManager_getInstanceForPackage(null);
    buf[package.len] = 0;
    return ASensorManager_getInstanceForPackage(buf[0..package.len :0]);
}

fn kindOf(m: *ASensorManager) Kind {
    return choose(sensorOf(m, .linear_acceleration) != null, sensorOf(m, .accelerometer) != null);
}

/// The sensor a shake is felt with on this device (`choose`).
pub fn sensorKind() Kind {
    return kindOf(sensorManager() orelse return .none);
}

/// Starts the thread that feels shakes with the screen at `screen_rotation`, calling `onShake()`
/// on `listener` once for each. A thread already running is stopped first. It returns once the
/// sensor is on (a few ms of binder calls on the thread). False when the device has no motion
/// sensor, the listener has no `onShake()`, or the sensor would not turn on.
pub fn start(env: Env, listener: c.jobject, screen_rotation: c.jint) bool {
    if (listener == null) return false;
    _ = std.c.pthread_mutex_lock(&lock);
    defer _ = std.c.pthread_mutex_unlock(&lock);
    stopLocked(env);

    const m = sensorManager() orelse return false;
    const kind = kindOf(m);
    const sensor = sensorOf(m, kind) orelse return false;
    const on_shake = jni.methodId(env, listener, "onShake", "()V") catch return false;
    const global = jni.newGlobalRef(env, listener) orelse return false;

    turn_now.store(rotationOf(screen_rotation), .release);
    stopping.store(false, .release);
    var ready: Ready = .{};
    const thread = std.Thread.spawn(.{}, run, .{ m, sensor, kind, global, on_shake, &ready }) catch {
        jni.deleteGlobalRef(env, global);
        return false;
    };
    while (!ready.done) _ = std.c.pthread_cond_wait(&ready_cv, &lock);
    const looper = ready.looper orelse {
        thread.join();
        jni.deleteGlobalRef(env, global);
        return false;
    };
    running = .{ .thread = thread, .listener = global, .looper = looper };
    return true;
}

/// Turns samples by `screen_rotation` from the next one on.
pub fn rotate(screen_rotation: c.jint) void {
    turn_now.store(rotationOf(screen_rotation), .release);
}

/// Stops the thread and turns the sensor off; nothing when none runs. No `onShake()` comes after.
pub fn stop(env: Env) void {
    _ = std.c.pthread_mutex_lock(&lock);
    defer _ = std.c.pthread_mutex_unlock(&lock);
    stopLocked(env);
}

fn stopLocked(env: Env) void {
    const r = running orelse return;
    running = null;
    stopping.store(true, .release);
    ALooper_wake(r.looper);
    r.thread.join();
    ALooper_release(r.looper);
    jni.deleteGlobalRef(env, r.listener);
}

/// Says to `start`, waiting under the lock, what came of turning the sensor on.
fn tellReady(ready: *Ready, looper: ?*ALooper) void {
    _ = std.c.pthread_mutex_lock(&lock);
    defer _ = std.c.pthread_mutex_unlock(&lock);
    ready.looper = looper;
    ready.done = true;
    _ = std.c.pthread_cond_broadcast(&ready_cv);
}

/// The thread: its looper and queue, the sensor on, then a wait for each batch of samples until
/// `stop` wakes it. `ready` lives on `start`'s stack: it is not touched after `tellReady`.
fn run(m: *ASensorManager, sensor: *const ASensor, kind: Kind, listener: c.jobject, on_shake: c.jmethodID, ready: *Ready) void {
    Trace.nameThread("velo-", "shake");
    const looper = ALooper_prepare(allow_non_callbacks) orelse return tellReady(ready, null);
    const queue = ASensorManager_createEventQueue(m, looper, queue_ident, null, null) orelse return tellReady(ready, null);
    defer _ = ASensorManager_destroyEventQueue(m, queue);
    // One binder call turns the sensor on at its rate (API 26), where enabling it and then
    // setting the rate took two.
    if (ASensorEventQueue_registerSensor(queue, sensor, sample_interval_us, no_batching_us) < 0) return tellReady(ready, null);
    defer _ = ASensorEventQueue_disableSensor(queue, sensor);
    // `stop` wakes this looper from its own thread and releases it after the join.
    ALooper_acquire(looper);
    tellReady(ready, looper);

    const env = jni.attach();
    if (env == null) jni.log(.err, "shake: no JNIEnv; shakes are felt and not told", .{});
    var feel: Feel = .{ .kind = kind };
    const sensor_type = kind.sensorType().?;
    var events: [batch_len]ASensorEvent = undefined;
    while (!stopping.load(.acquire)) {
        const id = ALooper_pollOnce(-1, null, null, null);
        if (id == ALOOPER_POLL_ERROR) {
            jni.log(.err, "shake: ALooper_pollOnce failed; shakes stop until the next start", .{});
            break;
        }
        // Any result may also be a wake: the loop's test sees a stop either way.
        if (id != queue_ident) continue;
        while (!stopping.load(.acquire)) {
            const n = ASensorEventQueue_getEvents(queue, &events, events.len);
            if (n <= 0) break;
            const turn: u2 = @intCast(turn_now.load(.acquire) & 3);
            for (events[0..@intCast(n)]) |*event| {
                if (event.type != sensor_type) continue;
                if (!feel.sample(turn, event.data[0], event.data[1], event.data[2], event.timestamp)) continue;
                if (env) |e| _ = jni.callVoid(e, listener, on_shake, &.{});
            }
        }
    }
}

test "choose: linear acceleration first, then the accelerometer, else none" {
    try std.testing.expectEqual(Kind.linear_acceleration, choose(true, true));
    try std.testing.expectEqual(Kind.linear_acceleration, choose(true, false));
    try std.testing.expectEqual(Kind.accelerometer, choose(false, true));
    try std.testing.expectEqual(Kind.none, choose(false, false));
    // The codes RailNative.shakeSensor() gives Kotlin.
    try std.testing.expectEqual(@as(u8, 0), @backingInt(Kind.none));
    try std.testing.expectEqual(@as(u8, 1), @backingInt(Kind.linear_acceleration));
    try std.testing.expectEqual(@as(u8, 2), @backingInt(Kind.accelerometer));
    try std.testing.expectEqual(@as(?i32, 10), Kind.linear_acceleration.sensorType());
    try std.testing.expectEqual(@as(?i32, 1), Kind.accelerometer.sensorType());
    try std.testing.expectEqual(@as(?i32, null), Kind.none.sensorType());
}

test "rotationOf: Display.getRotation()'s four values, anything else upright" {
    for (0..4) |r| try std.testing.expectEqual(@as(u2, @intCast(r)), rotationOf(@intCast(r)));
    try std.testing.expectEqual(@as(u2, 0), rotationOf(4));
    try std.testing.expectEqual(@as(u2, 0), rotationOf(-1));
}

test "packageOf: the process name without a process suffix" {
    try std.testing.expectEqualStrings("io.github.yhzion.velo", packageOf("io.github.yhzion.velo\x00").?);
    try std.testing.expectEqualStrings("io.github.yhzion.velo", packageOf("io.github.yhzion.velo:remote\x00\x00").?);
    try std.testing.expectEqualStrings("io.github.yhzion.velo", packageOf("io.github.yhzion.velo").?);
    try std.testing.expectEqual(@as(?[]const u8, null), packageOf(""));
    try std.testing.expectEqual(@as(?[]const u8, null), packageOf("\x00"));
    try std.testing.expectEqual(@as(?[]const u8, null), packageOf(":x\x00"));
}

/// One out-and-back flick of 240 ms at 14 m/s², 20 ms apart, as `input/RailShake.zig`'s tests
/// make it: from rest out about 4 cm and back (`a = A cos ωt`), so three peaks (+, -, +).
fn testFlick() [12]f32 {
    var out: [12]f32 = undefined;
    for (&out, 0..) |*slot, i| {
        const phase = 2.0 * std.math.pi * (@as(f64, @floatFromInt(i)) + 0.5) / 12.0;
        slot.* = 14.0 * @as(f32, @floatCast(@cos(phase)));
    }
    return out;
}

/// The device-axis samples of a flick along the screen's X axis with the screen at `turn`, 20 ms
/// apart, gravity `g` in device axes added, fed to `feel`. How many shakes it felt.
fn feelScreenShake(feel: *Feel, turn: u2, g: [3]f32, t0_ns: i64) usize {
    // The device axis that is the screen's +X at each rotation (toScreen's inverse).
    const along: [2]f32 = switch (turn) {
        0 => .{ 1, 0 },
        1 => .{ 0, -1 },
        2 => .{ -1, 0 },
        3 => .{ 0, 1 },
    };
    var felt: usize = 0;
    var t_ns = t0_ns;
    // Still first, so the accelerometer's filter has its gravity.
    for (0..5) |_| {
        if (feel.sample(turn, g[0], g[1], g[2], t_ns)) felt += 1;
        t_ns += 20 * std.time.ns_per_ms;
    }
    for (testFlick()) |a| {
        if (feel.sample(turn, g[0] + a * along[0], g[1] + a * along[1], g[2], t_ns)) felt += 1;
        t_ns += 20 * std.time.ns_per_ms;
    }
    return felt;
}

test "Feel.sample: a screen-horizontal flick is felt once at every rotation, from either sensor" {
    const g: f32 = 9.81;
    for (0..4) |r| {
        const turn: u2 = @intCast(r);
        // Gravity along the screen's -Y in device axes, the device held upright at that rotation.
        const gravity: [3]f32 = switch (turn) {
            0 => .{ 0, g, 0 },
            1 => .{ g, 0, 0 },
            2 => .{ 0, -g, 0 },
            3 => .{ -g, 0, 0 },
        };
        var linear: Feel = .{ .kind = .linear_acceleration };
        try std.testing.expectEqual(@as(usize, 1), feelScreenShake(&linear, turn, .{ 0, 0, 0 }, 0));
        var raw: Feel = .{ .kind = .accelerometer };
        try std.testing.expectEqual(@as(usize, 1), feelScreenShake(&raw, turn, gravity, 0));
    }
}

test "Feel.sample: a flick along the screen's Y axis is not felt, nor anything without a sensor" {
    // Turned a quarter, the device's X axis is the screen's Y: a flick along it is vertical.
    var feel: Feel = .{ .kind = .linear_acceleration };
    var felt: usize = 0;
    var t_ns: i64 = 0;
    for (testFlick()) |a| {
        if (feel.sample(1, a, 0, 0, t_ns)) felt += 1;
        t_ns += 20 * std.time.ns_per_ms;
    }
    try std.testing.expectEqual(@as(usize, 0), felt);

    var none: Feel = .{ .kind = .none };
    try std.testing.expectEqual(@as(usize, 0), feelScreenShake(&none, 0, .{ 0, 0, 0 }, 0));
}

test "Feel.sample: the accelerometer's gravity stays out when the screen turns" {
    // Upright at rotation 0, then the screen reported turned while the device lies the same way:
    // gravity was taken out in device axes, so the turn alone feels nothing.
    var feel: Feel = .{ .kind = .accelerometer };
    var t_ns: i64 = 0;
    for (0..50) |i| {
        const turn: u2 = if (i < 25) 0 else 1;
        try std.testing.expect(!feel.sample(turn, 0, 9.81, 0, t_ns));
        t_ns += 20 * std.time.ns_per_ms;
    }
}

test "Feel.sample: a move to one side and stop is not felt from either sensor" {
    // 15 cm along the screen's X axis in 250 ms, rest to rest (`a = 2πD / T² · sin(2πt / T)`,
    // peaks of ~15 m/s²), upright at rotation 0. Only two peaks, and the accelerometer's gravity
    // filter adds no third as the estimate settles back after the move.
    const g: f32 = 9.81;
    for ([_]Kind{ .linear_acceleration, .accelerometer }) |kind| {
        var feel: Feel = .{ .kind = kind };
        const gy: f32 = if (kind == .accelerometer) g else 0;
        var t_ms: i64 = 0;
        while (t_ms <= 2000) : (t_ms += 20) {
            const t: f64 = @as(f64, @floatFromInt(t_ms)) / 1000.0;
            const a: f32 = if (t < 0.1 or t > 0.35) 0 else @floatCast(2.0 * std.math.pi * 0.15 / (0.25 * 0.25) * @sin(2.0 * std.math.pi * (t - 0.1) / 0.25));
            try std.testing.expect(!feel.sample(0, a, gy, 0, t_ms * std.time.ns_per_ms));
        }
    }
}

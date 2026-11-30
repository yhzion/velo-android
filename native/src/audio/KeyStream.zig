//! The key sounds' output (#385): one AAudio stream in the low-latency performance mode, with
//! the usage "assistance sonification", fed by `KeyPlayer.zig` from its data callback. jni.zig
//! exposes `open`, `close`, `play`, `repeatTick`, `currentState`, `framesRendered` and `report`
//! to Kotlin (io.github.yhzion.velo.KeySoundNative).
//!
//! Threads:
//! - Any thread asks: `open` and `close` only note what is wanted and wake the stream's thread,
//!   so they return at once (they are fit for the main thread). `play` and `repeatTick` queue a
//!   command; a lock serialises them, since the queue takes one producer.
//! - The stream's thread ("velo-keysound"), one for the process, started by the first `open`:
//!   it alone opens, starts, stops and closes the stream, and renders the voices (`Bank`) once
//!   for each sample rate a stream came up with. Opening and closing a stream wait on the audio
//!   service, and rendering the voices takes tens of milliseconds.
//! - AAudio's real-time thread runs `onData`: `KeyPlayer.fill`, with no lock and no allocation.
//! - AAudio runs `onError` when the stream is cut off (the output device went away), on a
//!   thread of its own or on the real-time thread once its last callback is done. AAudio
//!   forbids closing a stream there, so it only marks the stream lost and wakes the stream's
//!   thread, which closes it and opens another on the device that is there now.
//!
//! A stream that cannot open (no output device, as on an emulator started without audio) leaves
//! the state `failed` and is tried again at the next `open`. Nothing here is fatal.
//!
//! Only the pure parts are tested on the host (`nextStep`, `latencyMicros`, the report's
//! order and the state's codes): the rest needs libaaudio.
const std = @import("std");
const jni = @import("../sys/jni.zig");
const Trace = @import("pane").Trace;
const KeySynth = @import("KeySynth.zig");
const KeyPlayer = @import("KeyPlayer.zig");

const gpa = std.heap.c_allocator;

// ---- AAudio (the NDK's aaudio/AAudio.h, API 26) ----

const AAudioStreamBuilder = opaque {};
const AAudioStream = opaque {};
const DataCallback = *const fn (stream: *AAudioStream, user: ?*anyopaque, audio: ?*anyopaque, frames: i32) callconv(.c) i32;
const ErrorCallback = *const fn (stream: *AAudioStream, user: ?*anyopaque, err: i32) callconv(.c) void;

extern "aaudio" fn AAudio_createStreamBuilder(builder: *?*AAudioStreamBuilder) i32;
extern "aaudio" fn AAudio_convertResultToText(result: i32) [*:0]const u8;
extern "aaudio" fn AAudioStreamBuilder_setDirection(builder: *AAudioStreamBuilder, direction: i32) void;
extern "aaudio" fn AAudioStreamBuilder_setPerformanceMode(builder: *AAudioStreamBuilder, mode: i32) void;
extern "aaudio" fn AAudioStreamBuilder_setUsage(builder: *AAudioStreamBuilder, usage: i32) void;
extern "aaudio" fn AAudioStreamBuilder_setContentType(builder: *AAudioStreamBuilder, content_type: i32) void;
extern "aaudio" fn AAudioStreamBuilder_setFormat(builder: *AAudioStreamBuilder, format: i32) void;
extern "aaudio" fn AAudioStreamBuilder_setChannelCount(builder: *AAudioStreamBuilder, channels: i32) void;
extern "aaudio" fn AAudioStreamBuilder_setDataCallback(builder: *AAudioStreamBuilder, callback: DataCallback, user: ?*anyopaque) void;
extern "aaudio" fn AAudioStreamBuilder_setErrorCallback(builder: *AAudioStreamBuilder, callback: ErrorCallback, user: ?*anyopaque) void;
extern "aaudio" fn AAudioStreamBuilder_openStream(builder: *AAudioStreamBuilder, stream: *?*AAudioStream) i32;
extern "aaudio" fn AAudioStreamBuilder_delete(builder: *AAudioStreamBuilder) i32;
extern "aaudio" fn AAudioStream_requestStart(stream: *AAudioStream) i32;
extern "aaudio" fn AAudioStream_requestStop(stream: *AAudioStream) i32;
extern "aaudio" fn AAudioStream_waitForStateChange(stream: *AAudioStream, input_state: i32, next_state: *i32, timeout_ns: i64) i32;
extern "aaudio" fn AAudioStream_close(stream: *AAudioStream) i32;
extern "aaudio" fn AAudioStream_getSampleRate(stream: *AAudioStream) i32;
extern "aaudio" fn AAudioStream_getChannelCount(stream: *AAudioStream) i32;
extern "aaudio" fn AAudioStream_getFormat(stream: *AAudioStream) i32;
extern "aaudio" fn AAudioStream_getPerformanceMode(stream: *AAudioStream) i32;
extern "aaudio" fn AAudioStream_getFramesPerBurst(stream: *AAudioStream) i32;
extern "aaudio" fn AAudioStream_getBufferSizeInFrames(stream: *AAudioStream) i32;
extern "aaudio" fn AAudioStream_setBufferSizeInFrames(stream: *AAudioStream, frames: i32) i32;
extern "aaudio" fn AAudioStream_getBufferCapacityInFrames(stream: *AAudioStream) i32;
extern "aaudio" fn AAudioStream_getXRunCount(stream: *AAudioStream) i32;
extern "aaudio" fn AAudioStream_getFramesWritten(stream: *AAudioStream) i64;
extern "aaudio" fn AAudioStream_getTimestamp(stream: *AAudioStream, clock: std.c.clockid_t, frame_position: *i64, time_ns: *i64) i32;

const aaudio_ok: i32 = 0;
const direction_output: i32 = 0;
const format_pcm_float: i32 = 2;
const performance_mode_low_latency: i32 = 12;
/// `AAUDIO_USAGE_ASSISTANCE_SONIFICATION`: sounds that accompany the user's own touches. It
/// follows the system's volume for such sounds, not the media volume.
const usage_assistance_sonification: i32 = 13;
const content_type_sonification: i32 = 4;
const callback_result_continue: i32 = 0;
const stream_state_stopping: i32 = 9;

/// Channels asked of the device. It may give another count: `KeyPlayer.fill` writes any.
const channels_wanted: i32 = 2;
/// Bursts the stream's buffer holds. derived: two is the least that rides out a late callback
/// without a gap (one being played, one ready); each burst more is that much more delay.
const buffer_bursts: i32 = 2;
/// Longest wait for a stopping stream before it is closed anyway, in ns.
const stop_wait_ns: i64 = 300 * std.time.ns_per_ms;

// ---- What the stream reports ----

/// The codes `KeySoundNative.state()` gives.
pub const State = enum(u8) {
    /// No stream, and none wanted (or none asked for yet).
    closed = 0,
    /// The stream plays.
    open = 1,
    /// A stream was wanted and would not open or start.
    failed = 2,
};

/// What the running stream says of itself, for measuring delay. Every number is 0 with no
/// stream, and `latency_us` is `no_latency` until the stream has a timestamp to give.
pub const Report = struct {
    state: State = .closed,
    sample_rate: i32 = 0,
    channels: i32 = 0,
    /// Frames the device takes at a time: the size of a callback's buffer in the low-latency mode.
    frames_per_burst: i32 = 0,
    /// Frames the stream's buffer holds before a write waits: `buffer_bursts` bursts when granted.
    buffer_frames: i32 = 0,
    buffer_capacity_frames: i32 = 0,
    /// The performance mode granted (12 is low latency, 10 none).
    performance_mode: i32 = 0,
    /// Times the buffer ran dry or overflowed since the stream started.
    xruns: i32 = 0,
    /// Estimated time from a frame being written to being heard, in µs.
    latency_us: i32 = no_latency,

    /// How many Ints `ints` gives: one for each field.
    pub const int_count = 9;

    /// The report as the Ints `KeySoundNative.report()` gives, in the order of the fields.
    pub fn ints(self: Report) [int_count]i32 {
        return .{
            @backingInt(self.state),
            self.sample_rate,
            self.channels,
            self.frames_per_burst,
            self.buffer_frames,
            self.buffer_capacity_frames,
            self.performance_mode,
            self.xruns,
            self.latency_us,
        };
    }
};

/// `Report.latency_us` when the delay is not known.
pub const no_latency: i32 = -1;

/// The output delay in µs: how long after it is written a frame is heard. The stream said frame
/// `at_frame` was heard at `at_ns`; by `now_ns` playback has moved on at `sample_rate`, and
/// every frame of the `frames_written` not heard yet is still waiting. Null when the numbers
/// make no delay (no rate, or a clock that ran backwards past the write).
pub fn latencyMicros(frames_written: i64, at_frame: i64, at_ns: i64, now_ns: i64, sample_rate: i32) ?i32 {
    if (sample_rate <= 0) return null;
    const rate: f64 = @floatFromInt(sample_rate);
    // A clock read before the timestamp counts as no time passed.
    const elapsed_s = @as(f64, @floatFromInt(@max(0, now_ns -| at_ns))) / std.time.ns_per_s;
    const heard = @as(f64, @floatFromInt(at_frame)) + elapsed_s * rate;
    const waiting = @as(f64, @floatFromInt(frames_written)) - heard;
    if (!(waiting >= 0.0)) return null;
    const micros = waiting / rate * std.time.us_per_s;
    if (micros >= std.math.maxInt(i32)) return std.math.maxInt(i32);
    return @intFromFloat(@round(micros));
}

// ---- State ----

/// Guards `wanted`, `dirty` and `serving`; the stream's thread sleeps on `wake` under it.
var lock: std.c.pthread_mutex_t = .{};
var wake: std.c.pthread_cond_t = .{};
/// Whether a stream is wanted: the last of `open` and `close`.
var wanted = false;
/// Set by whoever changes what the stream's thread acts on, with `wake` signalled.
var dirty = false;
/// Whether the stream's thread was started.
var serving = false;

/// Guards `stream` and `facts`: held to read them (`report`) and to change them, so a report
/// never asks a stream that is being closed.
var stream_lock: std.c.pthread_mutex_t = .{};
var stream: ?*AAudioStream = null;
var facts: Report = .{};

/// One producer at a time into the player's queue.
var produce_lock: std.c.pthread_mutex_t = .{};
var player: KeyPlayer.Player = .{};

/// Channels of the running stream, for `onData`. Written before the stream starts.
var channel_count = std.atomic.Value(u32).init(0);
var state = std.atomic.Value(State).init(.closed);
/// Counts the streams opened; `onError` gets the count of its stream as its user data.
var generation: usize = 0;
/// The newest `generation` `onError` reported lost; 0 for none. Only ever raised, so a late
/// report about an older stream cannot hide one about the current stream.
var lost_generation = std.atomic.Value(usize).init(0);

/// The voices at the rate of the last stream. The stream's thread alone touches it, and only
/// with no stream open; it is kept across streams of the same rate.
var bank: ?KeySynth.Bank = null;

// ---- Any thread ----

/// Asks for the stream. It opens on the stream's thread, soon after; `currentState` tells.
pub fn open() void {
    want(true);
}

/// Asks for no stream. It closes on the stream's thread, soon after.
pub fn close() void {
    want(false);
}

fn want(value: bool) void {
    _ = std.c.pthread_mutex_lock(&lock);
    defer _ = std.c.pthread_mutex_unlock(&lock);
    wanted = value;
    dirty = true;
    if (!serving) {
        // No thread yet and none needed to close nothing. A thread that could not be made left
        // the state failed: with no stream wanted, it is closed.
        if (!value) return state.store(.closed, .release);
        const thread = std.Thread.spawn(.{}, serve, .{}) catch {
            jni.log(.err, "keysound: no thread for the stream; key sounds stay off", .{});
            state.store(.failed, .release);
            return;
        };
        thread.detach();
        serving = true;
    }
    _ = std.c.pthread_cond_signal(&wake);
}

/// Queues the voice with code `voice_code` for a key at `bar_position` across the bar (0 to 1).
/// False when nothing will sound: no stream, an unknown code, or a full queue.
pub fn play(voice_code: i32, bar_position: f32) bool {
    _ = std.c.pthread_mutex_lock(&produce_lock);
    defer _ = std.c.pthread_mutex_unlock(&produce_lock);
    return player.play(voice_code, bar_position);
}

/// Queues a repeat tick `elapsed_ms` into the hold; `second` is true for every other tick.
pub fn repeatTick(elapsed_ms: f32, second: bool, bar_position: f32) bool {
    _ = std.c.pthread_mutex_lock(&produce_lock);
    defer _ = std.c.pthread_mutex_unlock(&produce_lock);
    return player.repeatTick(elapsed_ms, second, bar_position);
}

pub fn currentState() State {
    return state.load(.acquire);
}

/// Frames the data callback has written since the process began: it grows while a stream plays,
/// silence included.
pub fn framesRendered() u64 {
    return player.frames.load(.monotonic);
}

/// What the stream says of itself now: a few reads of the stream's own counters and its last
/// timestamp, under the lock that keeps the stream from being closed meanwhile. That lock is
/// held only briefly, never across an open or a close.
pub fn report() Report {
    _ = std.c.pthread_mutex_lock(&stream_lock);
    defer _ = std.c.pthread_mutex_unlock(&stream_lock);
    var out = facts;
    out.state = currentState();
    const s = stream orelse return out;
    out.buffer_frames = AAudioStream_getBufferSizeInFrames(s);
    out.xruns = AAudioStream_getXRunCount(s);
    var at_frame: i64 = 0;
    var at_ns: i64 = 0;
    if (AAudioStream_getTimestamp(s, .MONOTONIC, &at_frame, &at_ns) == aaudio_ok) {
        var now: std.c.timespec = undefined;
        if (std.c.clock_gettime(.MONOTONIC, &now) == 0) {
            const now_ns = @as(i64, now.sec) * std.time.ns_per_s + @as(i64, now.nsec);
            out.latency_us = latencyMicros(AAudioStream_getFramesWritten(s), at_frame, at_ns, now_ns, out.sample_rate) orelse no_latency;
        }
    }
    return out;
}

// ---- The stream's thread ----

/// What the stream's thread does when it wakes: close the stream it has, open a new one, both
/// (a stream that was lost is replaced), or neither.
pub const Step = struct { shut: bool, start: bool };

/// The thread's next step from three facts: whether a stream is wanted (`want_open`), whether
/// one is open (`is_open`), and whether the open one was reported lost (`lost`).
pub fn nextStep(want_open: bool, is_open: bool, lost: bool) Step {
    const shut_it = is_open and (!want_open or lost);
    return .{ .shut = shut_it, .start = want_open and (!is_open or shut_it) };
}

fn serve() void {
    Trace.nameThread("velo-", "keysound");
    _ = std.c.pthread_mutex_lock(&lock);
    while (true) {
        while (!dirty) _ = std.c.pthread_cond_wait(&wake, &lock);
        dirty = false;
        const want_open = wanted;
        _ = std.c.pthread_mutex_unlock(&lock);

        const step = nextStep(want_open, stream != null, lost_generation.load(.acquire) == generation);
        if (step.shut) shut();
        if (step.start) {
            if (!start()) state.store(.failed, .release);
        } else if (!want_open) {
            state.store(.closed, .release);
        }

        _ = std.c.pthread_mutex_lock(&lock);
    }
}

/// Opens a stream on the device that is there now and starts it. False when it would not; the
/// reason is logged.
fn start() bool {
    var made: ?*AAudioStreamBuilder = null;
    const built = AAudio_createStreamBuilder(&made);
    const builder = made orelse return refused("no stream builder", built);
    generation += 1;
    AAudioStreamBuilder_setDirection(builder, direction_output);
    AAudioStreamBuilder_setPerformanceMode(builder, performance_mode_low_latency);
    AAudioStreamBuilder_setUsage(builder, usage_assistance_sonification);
    AAudioStreamBuilder_setContentType(builder, content_type_sonification);
    AAudioStreamBuilder_setFormat(builder, format_pcm_float);
    AAudioStreamBuilder_setChannelCount(builder, channels_wanted);
    // The sample rate is left to the device: its own rate needs no resampler, which would add delay.
    AAudioStreamBuilder_setDataCallback(builder, onData, null);
    AAudioStreamBuilder_setErrorCallback(builder, onError, @ptrFromInt(generation));
    var opened: ?*AAudioStream = null;
    const result = AAudioStreamBuilder_openStream(builder, &opened);
    _ = AAudioStreamBuilder_delete(builder);
    const s = opened orelse return refused("the stream would not open", result);
    if (result != aaudio_ok) {
        _ = AAudioStream_close(s);
        return refused("the stream would not open", result);
    }

    const rate = AAudioStream_getSampleRate(s);
    const channels = AAudioStream_getChannelCount(s);
    const format = AAudioStream_getFormat(s);
    if (format != format_pcm_float or channels < 1 or rate < KeySynth.min_sample_rate or rate > KeySynth.max_sample_rate) {
        jni.log(.err, "keysound: the device gave format {d}, {d} channels at {d} Hz; key sounds stay off", .{ format, channels, rate });
        _ = AAudioStream_close(s);
        return false;
    }
    const burst = AAudioStream_getFramesPerBurst(s);
    if (burst > 0) _ = AAudioStream_setBufferSizeInFrames(s, burst * buffer_bursts);

    // The voices at this stream's rate: rendered here, off every thread that draws or plays.
    if (bank) |*old| {
        if (old.sample_rate != rate) {
            old.deinit(gpa);
            bank = null;
        }
    }
    if (bank == null) {
        bank = KeySynth.Bank.init(gpa, @intCast(rate), KeySynth.default_seed) catch {
            jni.log(.err, "keysound: the voices could not be rendered at {d} Hz; key sounds stay off", .{rate});
            _ = AAudioStream_close(s);
            return false;
        };
    }

    channel_count.store(@intCast(channels), .release);
    player.attach(&bank.?);
    {
        _ = std.c.pthread_mutex_lock(&stream_lock);
        defer _ = std.c.pthread_mutex_unlock(&stream_lock);
        stream = s;
        facts = .{
            .sample_rate = rate,
            .channels = channels,
            .frames_per_burst = burst,
            .buffer_frames = AAudioStream_getBufferSizeInFrames(s),
            .buffer_capacity_frames = AAudioStream_getBufferCapacityInFrames(s),
            .performance_mode = AAudioStream_getPerformanceMode(s),
        };
    }
    const started = AAudioStream_requestStart(s);
    if (started != aaudio_ok) {
        shut();
        return refused("the stream would not start", started);
    }
    state.store(.open, .release);
    jni.log(.info, "keysound: stream open, {d} Hz, {d} channels, burst {d}, buffer {d} of {d} frames, performance mode {d}", .{
        rate, channels, burst, facts.buffer_frames, facts.buffer_capacity_frames, facts.performance_mode,
    });
    return true;
}

fn refused(what: []const u8, result: i32) bool {
    jni.log(.warn, "keysound: {s}: {s}; key sounds stay off until the next open", .{ what, std.mem.span(AAudio_convertResultToText(result)) });
    return false;
}

/// Stops and closes the stream. After it returns no callback runs, and the player holds no bank.
fn shut() void {
    const s = taken: {
        _ = std.c.pthread_mutex_lock(&stream_lock);
        defer _ = std.c.pthread_mutex_unlock(&stream_lock);
        const s = stream;
        stream = null;
        facts = .{};
        break :taken s;
    } orelse return;
    // Presses are refused from here on; the callback may still run until the close returns.
    // Under the producers' lock, so that a press already past its check has queued its command
    // by now: `detach` clears it below, and it cannot turn up later in the next stream.
    {
        _ = std.c.pthread_mutex_lock(&produce_lock);
        defer _ = std.c.pthread_mutex_unlock(&produce_lock);
        player.live.store(false, .release);
    }
    if (AAudioStream_requestStop(s) == aaudio_ok) {
        var next: i32 = 0;
        _ = AAudioStream_waitForStateChange(s, stream_state_stopping, &next, stop_wait_ns);
    }
    _ = AAudioStream_close(s);
    player.detach();
    state.store(.closed, .release);
    jni.log(.info, "keysound: stream closed", .{});
}

// ---- AAudio's threads ----

/// The real-time thread: no lock, no allocation, nothing that waits.
fn onData(_: *AAudioStream, _: ?*anyopaque, audio: ?*anyopaque, frames: i32) callconv(.c) i32 {
    const channels: usize = channel_count.load(.acquire);
    const data = audio orelse return callback_result_continue;
    if (frames <= 0 or channels == 0) return callback_result_continue;
    const out: [*]f32 = @ptrCast(@alignCast(data));
    player.fill(out[0 .. @as(usize, @intCast(frames)) * channels], channels);
    return callback_result_continue;
}

/// AAudio's error thread: the stream was cut off (the device went away), or failed some other
/// way. The stream may not be stopped or closed here; the stream's thread does it.
fn onError(_: *AAudioStream, user: ?*anyopaque, err: i32) callconv(.c) void {
    jni.log(.warn, "keysound: the stream failed: {s}; it is opened again", .{std.mem.span(AAudio_convertResultToText(err))});
    _ = lost_generation.fetchMax(@intFromPtr(user), .acq_rel);
    _ = std.c.pthread_mutex_lock(&lock);
    defer _ = std.c.pthread_mutex_unlock(&lock);
    dirty = true;
    _ = std.c.pthread_cond_signal(&wake);
}

// ---- Unit tests ----

const testing = std.testing;

test "KeyStream: the stream's thread opens, closes or replaces the stream as wanted" {
    const Case = struct { want_open: bool, is_open: bool, lost: bool, shut: bool, start: bool };
    const cases = [_]Case{
        // Nothing wanted, nothing there: nothing to do. A loss reported with no stream is stale.
        .{ .want_open = false, .is_open = false, .lost = false, .shut = false, .start = false },
        .{ .want_open = false, .is_open = false, .lost = true, .shut = false, .start = false },
        // No longer wanted: closed, lost or not, and not opened again.
        .{ .want_open = false, .is_open = true, .lost = false, .shut = true, .start = false },
        .{ .want_open = false, .is_open = true, .lost = true, .shut = true, .start = false },
        // Wanted and not there (never opened, or the last try failed): opened.
        .{ .want_open = true, .is_open = false, .lost = false, .shut = false, .start = true },
        .{ .want_open = true, .is_open = false, .lost = true, .shut = false, .start = true },
        // Wanted and playing: left alone. A wake for nothing must not restart it.
        .{ .want_open = true, .is_open = true, .lost = false, .shut = false, .start = false },
        // Wanted and cut off (the device went away): replaced.
        .{ .want_open = true, .is_open = true, .lost = true, .shut = true, .start = true },
    };
    for (cases) |c| {
        const step = nextStep(c.want_open, c.is_open, c.lost);
        try testing.expectEqual(c.shut, step.shut);
        try testing.expectEqual(c.start, step.start);
    }
}

test "KeyStream: the output delay is what was written and not yet heard" {
    // At 48 kHz: frame 48000 was heard at t = 1 s. Now is that same instant, and 48960 frames
    // are written: 960 wait, which is 20 ms.
    try testing.expectEqual(@as(?i32, 20_000), latencyMicros(48_960, 48_000, 1_000_000_000, 1_000_000_000, 48_000));
    // 5 ms later playback has moved 240 frames on: 720 wait, 15 ms.
    try testing.expectEqual(@as(?i32, 15_000), latencyMicros(48_960, 48_000, 1_000_000_000, 1_005_000_000, 48_000));
    // Nothing waits: no delay.
    try testing.expectEqual(@as(?i32, 0), latencyMicros(48_000, 48_000, 1_000_000_000, 1_000_000_000, 48_000));
    // Another rate: 441 frames at 44.1 kHz are 10 ms.
    try testing.expectEqual(@as(?i32, 10_000), latencyMicros(441, 0, 0, 0, 44_100));
    // A slow output: 9600 frames, 200 ms.
    try testing.expectEqual(@as(?i32, 200_000), latencyMicros(9_600, 0, 0, 0, 48_000));
}

test "KeyStream: numbers that make no delay give none" {
    try testing.expectEqual(@as(?i32, null), latencyMicros(100, 0, 0, 0, 0));
    try testing.expectEqual(@as(?i32, null), latencyMicros(100, 0, 0, 0, -48_000));
    // More heard than written (a timestamp from before a restart).
    try testing.expectEqual(@as(?i32, null), latencyMicros(100, 200, 0, 0, 48_000));
    // A clock that went backwards counts as no time passed.
    try testing.expectEqual(@as(?i32, 20_000), latencyMicros(960, 0, 2_000, 1_000, 48_000));
    // Absurdly much is capped, not wrapped.
    try testing.expectEqual(@as(?i32, std.math.maxInt(i32)), latencyMicros(std.math.maxInt(i64), 0, 0, 0, 16_000));
}

test "KeyStream: the report crosses to Kotlin as Ints in the order of its fields" {
    const r: Report = .{
        .state = .open,
        .sample_rate = 48_000,
        .channels = 2,
        .frames_per_burst = 96,
        .buffer_frames = 192,
        .buffer_capacity_frames = 1_024,
        .performance_mode = 12,
        .xruns = 3,
        .latency_us = 12_345,
    };
    try testing.expectEqualSlices(i32, &.{ 1, 48_000, 2, 96, 192, 1_024, 12, 3, 12_345 }, &r.ints());
    try testing.expectEqualSlices(i32, &.{ 0, 0, 0, 0, 0, 0, 0, 0, -1 }, &(Report{}).ints());
    // The codes KeySoundNative.state() gives.
    try testing.expectEqual(@as(u8, 0), @backingInt(State.closed));
    try testing.expectEqual(@as(u8, 1), @backingInt(State.open));
    try testing.expectEqual(@as(u8, 2), @backingInt(State.failed));
}

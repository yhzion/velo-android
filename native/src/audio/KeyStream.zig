//! The key sounds' output (#385): one AAudio stream in the low-latency performance mode, with
//! the usage "assistance sonification", fed by `KeyPlayer.zig` from its data callback. jni.zig
//! exposes `open`, `close`, `play`, `repeatTick`, `setFamily`, `setVolume`, `preview`,
//! `currentState`, `framesRendered` and `report` to Kotlin
//! (io.github.yhzion.velo.KeySoundNative).
//!
//! Threads:
//! - Any thread asks: `open`, `close`, `setFamily` and `preview` only note what is wanted and
//!   wake the stream's thread, so they return at once (they are fit for the main thread).
//!   `play` and `repeatTick` queue a command; a lock serialises them, since the queue takes one
//!   producer. `setVolume` stores a value the audio thread reads.
//! - The stream's thread ("velo-keysound"), one for the process, started by the first `open`:
//!   it alone opens, starts, stops and closes the stream, and renders the voices (`Bank`) of the
//!   one family wanted, once for each sample rate a stream came up with. Opening and closing a
//!   stream wait on the audio service, and rendering the voices takes tens of milliseconds.
//!   When another family is wanted while a stream plays, the stream goes on: this thread renders
//!   the new voices and offers them to the callback, which takes them at the start of its next
//!   run and lets what was sounding fade out on the old ones. This thread frees the old ones
//!   only once the callback reads none but the new (`changeVoices`).
//! - AAudio's real-time thread runs `onData`: `KeyPlayer.fill`, with no lock and no allocation.
//! - AAudio runs `onError` when the stream is cut off (the output device went away), on a
//!   thread of its own or on the real-time thread once its last callback is done. AAudio
//!   forbids closing a stream there, so it only marks the stream lost and wakes the stream's
//!   thread, which closes it and opens another on the device that is there now.
//!
//! A stream that cannot open (no output device, as on an emulator started without audio) leaves
//! the state `failed` and is tried again at the next `open`. Nothing here is fatal.
//!
//! A stream whose output is too slow to belong to a press (#385: above 50 ms; Bluetooth, or an
//! output with no fast path) stays open and plays nothing: the stream's thread asks a new
//! stream for its delay a few times (`KeyGate.judge`), and on a slow one the state is `slow`
//! and every press is refused. A stream is new again when the output device changes: AAudio
//! cuts the old one off, and the one opened in its place is asked afresh.
//!
//! Only the parts that need no stream are tested on the host (`nextStep`, `afterChange`,
//! `playsAnother`, `bankFits`, `voicesFor`, `changeVoices`, `settleVoices`, `tapInto`, a paused
//! stream refusing a press, `preview` waking the thread, `latencyMicros`, the report's order and
//! the state's codes): the rest needs libaaudio. The judging itself is `KeyGate.Judging`,
//! tested there.
const std = @import("std");
const jni = @import("../sys/jni.zig");
const Trace = @import("pane").Trace;
const KeySynth = @import("KeySynth.zig");
const KeyMixer = @import("KeyMixer.zig");
const KeyPlayer = @import("KeyPlayer.zig");
const KeyGate = @import("KeyGate.zig");
const key_feel = @import("../input/KeyFeel.zig");
const key_stroke = @import("../input/KeyStroke.zig");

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
/// Longest wait for the callback to take new voices, and then again to be done with the old
/// ones, in ms. derived: a callback comes every burst, 2 to 20 ms on the devices measured, and
/// the old voices fade for 2.5 ms; one that has not come for a quarter of a second is not
/// coming, and the stream is replaced instead.
const change_wait_ms: u32 = 250;

// ---- What the stream reports ----

/// The codes `KeySoundNative.state()` gives.
pub const State = enum(u8) {
    /// No stream, and none wanted (or none asked for yet).
    closed = 0,
    /// The stream plays.
    open = 1,
    /// A stream was wanted and would not open or start.
    failed = 2,
    /// The stream is open and its output is too slow: it plays nothing.
    slow = 3,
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

/// Guards `wanted`, `family_wanted`, `preview_wanted`, `dirty`, `serving` and `silence` (but its
/// `stream`, the stream's thread's own); the stream's thread sleeps on `wake` under it.
var lock: std.c.pthread_mutex_t = .{};
var wake: std.c.pthread_cond_t = .{};
/// Whether a stream is wanted: the last of `open` and `close`.
var wanted = false;
/// Whose voices the stream plays: the last `setFamily`.
var family_wanted: KeySynth.Family = .default;
/// A `preview` the stream's thread has not played yet.
var preview_wanted = false;
/// Set by whoever changes what the stream's thread acts on, with `wake` signalled.
var dirty = false;
/// Whether the stream's thread was started.
var serving = false;
/// Whether the stream writes silence for a phone being measured (#386, `measure`). The player's
/// `silent` follows it: set at once when measuring begins, and cleared by the stream's thread
/// alone, which knows whether the stream that wrote silence is still open.
var silence: KeyGate.Silence = .{};

/// Guards `stream` and `facts`: held to read them (`report`) and to change them, so a report
/// never asks a stream that is being closed.
var stream_lock: std.c.pthread_mutex_t = .{};
var stream: ?*AAudioStream = null;
var facts: Report = .{};

/// Guards `player.record_onsets` and serializes producers into the player's queue.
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

/// Whether the open stream's output is too slow to play on (`judging.paused`, for the other
/// threads). Written by the stream's thread, read by whoever presses.
var paused = std.atomic.Value(bool).init(false);
/// The judging of the open stream; the default with none. The stream's thread alone touches it.
var judging: KeyGate.Judging = .{};
/// When the stream is next asked for its delay, on the monotonic clock, in ns.
var judge_at_ns: i64 = 0;
/// The same time for the other threads (#414): when the open stream is next due to be asked for
/// its delay, on the monotonic clock, in ns; 0 when no judgement is pending (none, or judged).
/// Written by the stream's thread, read by whoever shows the verdict.
var judge_due_ns = std.atomic.Value(i64).init(0);

/// The voices: `banks[active]` holds the ones the stream plays (one family's, at its rate), kept
/// across streams they fit; the other slot is empty but while `changeVoices` hands new ones
/// over. The stream's thread alone touches them.
var banks: [2]?KeySynth.Bank = .{ null, null };
var active: usize = 0;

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
    silence.want(value);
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

/// Asks for the voices of the family with code `family_code` (`KeySynth.Family`'s). A stream that
/// is playing another family gets them on the stream's thread, soon after, without stopping;
/// with none open the next one starts with them. False for an unknown code, which changes
/// nothing.
pub fn setFamily(family_code: i32) bool {
    const family = KeySynth.Family.fromCode(family_code) orelse return false;
    _ = std.c.pthread_mutex_lock(&lock);
    defer _ = std.c.pthread_mutex_unlock(&lock);
    if (family_wanted == family) return true;
    family_wanted = family;
    // With no thread there is no stream to replace: the first `open` reads the family.
    if (serving) {
        dirty = true;
        _ = std.c.pthread_cond_signal(&wake);
    }
    return true;
}

/// Plays at the volume with code `volume_code` (`KeyMixer.Volume`'s) from the next press on.
/// False for an unknown code, which changes nothing.
pub fn setVolume(volume_code: i32) bool {
    const volume = KeyMixer.Volume.fromCode(volume_code) orelse return false;
    player.setVolume(volume);
    return true;
}

/// Plays the sound that is picked once, as a quick tap of a base key in the middle of the bar:
/// its press, and its lift `KeyStroke.tap_ms` later. The stream's thread plays it, soon after:
/// once the stream wanted is open and has the voices wanted, so a sound picked a moment ago is
/// the one heard. Nothing sounds with no stream, or on one too slow.
pub fn preview() void {
    _ = std.c.pthread_mutex_lock(&lock);
    defer _ = std.c.pthread_mutex_unlock(&lock);
    // With no thread there is no stream, and none is on its way.
    if (!serving) return;
    preview_wanted = true;
    dirty = true;
    _ = std.c.pthread_cond_signal(&wake);
}

/// Queues the voice with code `voice_code` for a key at `bar_position` across the bar (0 to 1).
/// False when nothing will sound: no stream, one too slow, an unknown code, or a full queue.
pub fn play(voice_code: i32, bar_position: f32) bool {
    if (paused.load(.acquire)) return false;
    _ = std.c.pthread_mutex_lock(&produce_lock);
    defer _ = std.c.pthread_mutex_unlock(&produce_lock);
    return player.play(voice_code, bar_position);
}

/// Queues a repeat tick `elapsed_ms` into the hold; `second` is true for every other tick.
pub fn repeatTick(elapsed_ms: f32, second: bool, bar_position: f32) bool {
    if (paused.load(.acquire)) return false;
    _ = std.c.pthread_mutex_lock(&produce_lock);
    defer _ = std.c.pthread_mutex_unlock(&produce_lock);
    return player.repeatTick(elapsed_ms, second, bar_position);
}

/// `play`, for a voice whose first frame is to be heard at `at_ns` (CLOCK_MONOTONIC): a key's
/// moment its face and vibration start at too (#386, `KeyOnset.zig`).
pub fn playAt(voice_code: i32, bar_position: f32, at_ns: i64) bool {
    if (paused.load(.acquire)) return false;
    _ = std.c.pthread_mutex_lock(&produce_lock);
    defer _ = std.c.pthread_mutex_unlock(&produce_lock);
    return player.playAt(voice_code, bar_position, at_ns);
}

/// `repeatTick`, for a tick to be heard at `at_ns`: on its hold's beat (#386).
pub fn repeatTickAt(elapsed_ms: f32, second: bool, bar_position: f32, at_ns: i64) bool {
    if (paused.load(.acquire)) return false;
    _ = std.c.pthread_mutex_lock(&produce_lock);
    defer _ = std.c.pthread_mutex_unlock(&produce_lock);
    return player.repeatTickAt(elapsed_ms, second, bar_position, at_ns);
}

/// Measuring (#386): while `on`, every frame written is silence, whatever plays and however
/// loud, and the stream may open past the setting and the ringer (`KeyGate.streamWanted`), so
/// that a phone that must make no sound is measured for when its sounds would be heard. Silence
/// starts at once. It ends only with the stream that wrote it (`KeyGate.Silence`): a stream asked
/// to close a moment before measuring ends is still open, and plays on until its thread shuts it.
pub fn measure(on: bool) void {
    _ = std.c.pthread_mutex_lock(&lock);
    defer _ = std.c.pthread_mutex_unlock(&lock);
    silence.measure(on, wanted);
    if (on) player.setSilent(true);
    // Mark requests at enqueue, not at render: a callback can take keys from either side
    // of a measurement change in one fill. The queue publishes the mark with each command.
    {
        _ = std.c.pthread_mutex_lock(&produce_lock);
        defer _ = std.c.pthread_mutex_unlock(&produce_lock);
        player.record_onsets = on;
    }
    if (serving) {
        // The thread latches silence on an open stream, or lifts it once none is open.
        dirty = true;
        _ = std.c.pthread_cond_signal(&wake);
    } else {
        // No thread, so no stream.
        silence.settle(false);
        player.setSilent(silence.writesSilence());
    }
}

/// Whether the phone is being measured (`measure`): the stream may open past the setting and the
/// ringer, and every frame it writes is silence.
pub fn measuring() bool {
    _ = std.c.pthread_mutex_lock(&lock);
    defer _ = std.c.pthread_mutex_unlock(&lock);
    return silence.asked;
}

/// After the stream's thread has opened or shut what is wanted, under `lock`: whether the
/// stream writes silence, from what is open now.
fn settleSilence() void {
    silence.settle(stream != null);
    player.setSilent(silence.writesSilence());
}

/// Copies the last timestamped sounds requested while measuring and their placements into `out`.
/// Returns the number copied; ending measurement does not erase earlier entries.
pub fn onsetsInto(out: []KeyPlayer.Onset) usize {
    return player.onsetsInto(out);
}

/// A tap with no finger into `p`: a base key's press in the middle of the bar now, and its lift
/// `KeyStroke.tap_ms` later. False when the press was refused (no stream, or a full queue).
pub fn tapInto(p: *KeyPlayer.Player) bool {
    const middle: f32 = 0.5;
    if (!p.play(@backingInt(KeySynth.Voice.base), middle)) return false;
    _ = p.playAfter(@backingInt(KeySynth.Voice.release), middle, @floatFromInt(key_stroke.tap_ms));
    return true;
}

pub fn currentState() State {
    return state.load(.acquire);
}

/// In how many ms to read `currentState` again to see how the open stream was judged (#414):
/// just after the next judgement is due while one is pending, and at a slower pace when the
/// stream is judged, since a stream that is cut off and opened anew (the output changed) is
/// judged anew with nothing to tell. The rule is `KeyGate.readAfterMs`.
pub fn readAfterMillis() u32 {
    const due = judge_due_ns.load(.acquire);
    if (due == 0) return KeyGate.readAfterMs(null);
    return KeyGate.readAfterMs(@divTrunc(due -| monotonicNs(), std.time.ns_per_ms));
}

/// Frames the data callback has written since the process began: it grows while a stream plays,
/// silence included.
pub fn framesRendered() u64 {
    return player.frames.load(.monotonic);
}

/// Voices the data callback has started since the process began: one for each press, lift and
/// repeat tick that reached it.
pub fn voicesStarted() u64 {
    return player.voices.load(.monotonic);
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
/// (a stream that was lost is replaced), hand the running stream other voices, or nothing.
pub const Step = struct {
    shut: bool,
    start: bool,
    /// The stream stays, and gets the voices of the family wanted (`changeVoices`). Never with
    /// `shut` or `start`: a stream that is opened starts with the family wanted.
    change: bool = false,
};

/// The thread's next step from four facts: whether a stream is wanted (`want_open`), whether
/// one is open (`is_open`), whether the open one was reported lost (`lost`), and whether it plays
/// another family than the one wanted (`stale`).
pub fn nextStep(want_open: bool, is_open: bool, lost: bool, stale: bool) Step {
    const shut_it = is_open and (!want_open or lost);
    return .{
        .shut = shut_it,
        .start = want_open and (!is_open or shut_it),
        .change = is_open and !shut_it and stale,
    };
}

/// Whether a stream plays another family than the one `picked`: `playing` is the family of the
/// voices it has, null with none rendered yet (the next stream starts with the one picked).
pub fn playsAnother(playing: ?KeySynth.Family, picked: KeySynth.Family) bool {
    return if (playing) |family| family != picked else false;
}

/// Whether voices rendered at `have_rate` for `have_family` are the ones a stream at `rate`
/// wants for `family`: both must match, or they are rendered again.
pub fn bankFits(have_rate: u32, have_family: KeySynth.Family, rate: i32, family: KeySynth.Family) bool {
    return rate >= 0 and have_rate == @as(u32, @intCast(rate)) and have_family == family;
}

/// The voices of `family` at `rate` in `slot`: the ones it holds when they fit, or else new ones
/// rendered in their place (tens of milliseconds). On an error the slot is left empty. Only
/// with no stream running: a callback could be reading what is freed here.
pub fn voicesFor(allocator: std.mem.Allocator, slot: *?KeySynth.Bank, rate: i32, family: KeySynth.Family) KeySynth.Error!*const KeySynth.Bank {
    if (slot.*) |*old| {
        if (bankFits(old.sample_rate, old.family, rate, family)) return old;
        old.deinit(allocator);
        slot.* = null;
    }
    if (rate < 0) return error.InvalidSampleRate;
    slot.* = try KeySynth.Bank.init(allocator, @intCast(rate), family, KeySynth.default_seed);
    return &slot.*.?;
}

/// How `changeVoices` left the two slots.
pub const Change = enum {
    /// The stream plays the new voices: `live.*` is their slot, and the old ones are freed.
    changed,
    /// Nothing changed, because the callback never came for the new voices: the old ones are
    /// in their slot, the other is empty. The caller replaces the stream.
    kept,
    /// Nothing changed, because the new voices could not be rendered (no memory): the slots are
    /// as `kept` leaves them. The caller replaces the stream, which most likely fails the same
    /// way and leaves the state `failed`.
    unrendered,
    /// The callback took the new voices and did not say it was done with the old ones: both
    /// slots are full and either may be read. The caller stops the stream, so that no callback
    /// runs, and then calls `settleVoices`.
    unsettled,
};

/// Gives the running stream the voices of `family`, without stopping it. `slots[live.*]` holds
/// the voices `p` plays and the other slot is empty. The new ones are rendered at the same rate
/// into the empty slot (tens of milliseconds, on this thread) and offered to the callback, which
/// takes them at the start of its next run and fades out what was sounding on the old ones.
/// This thread looks every millisecond, for up to `wait_ms` for the callback to come and as
/// long again for that fade, and frees the old voices only once the callback reads none but the
/// new.
pub fn changeVoices(
    allocator: std.mem.Allocator,
    slots: *[2]?KeySynth.Bank,
    live: *usize,
    p: *KeyPlayer.Player,
    family: KeySynth.Family,
    wait_ms: u32,
) Change {
    return changeVoicesWaiting(allocator, slots, live, p, family, Sleeper{ .wait_ms = wait_ms });
}

/// How `changeVoices` waits for the callback: by sleeping. A test waits its own way.
const Sleeper = struct {
    wait_ms: u32,

    fn awaitPlays(self: Sleeper, p: *const KeyPlayer.Player, bank: *const KeySynth.Bank) bool {
        return awaitPlaysFor(p, bank, self.wait_ms);
    }
};

/// `changeVoices`, waiting as `waiter.awaitPlays(p, bank)` does: it returns whether `p` reads
/// `bank` and no other, when it does or when it has waited long enough.
fn changeVoicesWaiting(
    allocator: std.mem.Allocator,
    slots: *[2]?KeySynth.Bank,
    live: *usize,
    p: *KeyPlayer.Player,
    family: KeySynth.Family,
    waiter: anytype,
) Change {
    const spare = 1 - live.*;
    const old = &(slots[live.*] orelse return .unrendered);
    std.debug.assert(slots[spare] == null);
    slots[spare] = KeySynth.Bank.init(allocator, old.sample_rate, family, KeySynth.default_seed) catch return .unrendered;
    const fresh = &slots[spare].?;

    p.change(fresh);
    if (!waiter.awaitPlays(p, fresh)) {
        // Not taken in time, and taken back before the callback could: the new voices were
        // never read.
        if (p.withdraw(fresh)) {
            fresh.deinit(allocator);
            slots[spare] = null;
            return .kept;
        }
        // It could not be taken back: the callback took it in that instant, and may be fading
        // the old voices out. It is done within a few milliseconds, if it still runs.
        if (!waiter.awaitPlays(p, fresh)) return .unsettled;
    }
    // The callback reads the new voices and no others, and its runs do not overlap: the last
    // one that read the old voices is over.
    settleVoices(allocator, slots, live);
    return .changed;
}

/// Looks every millisecond, until `wait_ms` have passed, whether `p` reads `bank` and no other.
/// The time is the clock's, not a count of sleeps: a sleep may last longer than it was asked to.
fn awaitPlaysFor(p: *const KeyPlayer.Player, bank: *const KeySynth.Bank, wait_ms: u32) bool {
    const from_ns = monotonicNs();
    // A clock that could not be read gives no time to wait by: one look, and no wait.
    if (from_ns == std.math.maxInt(i64)) return p.plays(bank);
    const until_ns = from_ns +| @as(i64, wait_ms) * std.time.ns_per_ms;
    while (!p.plays(bank) and monotonicNs() < until_ns) {
        const millisecond: std.c.timespec = .{ .sec = 0, .nsec = std.time.ns_per_ms };
        _ = std.c.nanosleep(&millisecond, null);
    }
    return p.plays(bank);
}

/// The monotonic clock, in ns; a clock that cannot be read says the end of time, so that
/// whoever waits on it stops waiting.
fn monotonicNs() i64 {
    var now: std.c.timespec = undefined;
    if (std.c.clock_gettime(.MONOTONIC, &now) != 0) return std.math.maxInt(i64);
    return @as(i64, now.sec) * std.time.ns_per_s + @as(i64, now.nsec);
}

/// What the stream's thread does after `changeVoices`: nothing more when the voices changed;
/// otherwise the stream is replaced, as a lost one is. `settle` (the voices the callback took
/// are kept, `settleVoices`) comes after the stream is shut, so that no callback reads the old
/// ones as they are freed, and before whether a stream is still wanted is asked again.
pub const AfterChange = struct { shut: bool, settle: bool, again: bool };

pub fn afterChange(how: Change) AfterChange {
    return switch (how) {
        .changed => .{ .shut = false, .settle = false, .again = false },
        .kept, .unrendered => .{ .shut = true, .settle = false, .again = true },
        .unsettled => .{ .shut = true, .settle = true, .again = true },
    };
}

/// Both slots are full, and no callback reads the old voices (`slots[live.*]`) any more: they
/// are freed, and `live.*` becomes the slot of the new ones.
pub fn settleVoices(allocator: std.mem.Allocator, slots: *[2]?KeySynth.Bank, live: *usize) void {
    const spare = 1 - live.*;
    std.debug.assert(slots[spare] != null);
    if (slots[live.*]) |*old| old.deinit(allocator);
    slots[live.*] = null;
    live.* = spare;
}

/// Waits on `wake`, with `lock` held, for a signal or at most `ms` milliseconds.
fn waitFor(ms: u32) void {
    var until: std.c.timespec = undefined;
    if (std.c.clock_gettime(.REALTIME, &until) != 0) return;
    const ns: u64 = @as(u64, @intCast(until.nsec)) + @as(u64, ms % 1000) * std.time.ns_per_ms;
    until.sec += @intCast(ms / 1000 + ns / std.time.ns_per_s);
    until.nsec = @intCast(ns % std.time.ns_per_s);
    _ = std.c.pthread_cond_timedwait(&wake, &lock, &until);
}

/// How long the stream's thread may sleep before the stream is due to be asked for its delay,
/// in ms: at least 1, so that a time already past is waited out by the shortest sleep.
fn untilJudged() u32 {
    const left_ms = @divTrunc(judge_at_ns -| monotonicNs(), std.time.ns_per_ms);
    return @intCast(std.math.clamp(left_ms, 1, KeyGate.judge_wait_ms));
}

fn serve() void {
    Trace.nameThread("velo-", "keysound");
    _ = std.c.pthread_mutex_lock(&lock);
    while (true) {
        // Asleep until something is wanted; with a stream not judged yet, at most until it is
        // time to ask it for its delay. That time is a point on the clock: being woken for
        // something else does not put it off.
        while (!dirty) {
            if (!judging.pending()) {
                _ = std.c.pthread_cond_wait(&wake, &lock);
            } else if (monotonicNs() >= judge_at_ns) {
                break;
            } else {
                waitFor(untilJudged());
            }
        }
        dirty = false;
        const want_open = wanted;
        const family = family_wanted;
        const previewing = preview_wanted;
        preview_wanted = false;
        const quiet = silence;
        _ = std.c.pthread_mutex_unlock(&lock);

        // A stream that wrote silence for a measured phone is never made audible: asked for
        // again with nothing measured, it is shut and opened afresh below.
        if (quiet.shuts(stream != null)) shut();

        // An open stream plays from `banks[active]`, so its family is the stream's.
        const stale = playsAnother(if (banks[active]) |b| b.family else null, family);
        const step = nextStep(want_open, stream != null, lost_generation.load(.acquire) == generation, stale);
        if (step.change) {
            const how = changeVoices(gpa, &banks, &active, &player, family, change_wait_ms);
            switch (how) {
                .changed => jni.log(.info, "keysound: the stream plays the {s} voices now", .{@tagName(family)}),
                .kept, .unsettled => jni.log(.warn, "keysound: the stream did not take the {s} voices; it is replaced", .{@tagName(family)}),
                .unrendered => jni.log(.err, "keysound: the {s} voices could not be rendered; the stream is replaced", .{@tagName(family)}),
            }
            const next = afterChange(how);
            if (next.shut) shut();
            // With the stream closed no callback reads either bank: the new one is kept.
            if (next.settle) settleVoices(gpa, &banks, &active);
            if (next.again) {
                // What is wanted may have changed while the voices were tried: it is read anew,
                // and a stream is opened only if one is still wanted.
                _ = std.c.pthread_mutex_lock(&lock);
                dirty = true;
                // A preview that waited for these voices waits for the stream that replaces
                // this one.
                preview_wanted = preview_wanted or previewing;
                continue;
            }
        }
        if (step.shut) shut();
        if (step.start) {
            // Silent from its first callback when it opens for a measured phone.
            if (quiet.opensSilent()) player.setSilent(true);
            if (!start(family)) state.store(.failed, .release);
        } else if (!want_open) {
            state.store(.closed, .release);
        }
        if (stream != null and judging.pending() and monotonicNs() >= judge_at_ns) judgeStream();

        _ = std.c.pthread_mutex_lock(&lock);
        settleSilence();
        // After the stream and its voices are what is wanted: the sound picked is the one heard.
        // Not on a stream that is no longer wanted (the phone was silenced while the voices
        // were made): it closes at the next turn, and must not sound first.
        if (previewing and wanted and state.load(.acquire) == .open) {
            _ = std.c.pthread_mutex_lock(&produce_lock);
            defer _ = std.c.pthread_mutex_unlock(&produce_lock);
            _ = tapInto(&player);
        }
    }
}

/// Opens a stream on the device that is there now and starts it with the voices of `family`.
/// False when it would not; the reason is logged.
fn start(family: KeySynth.Family) bool {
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

    // The family's voices at this stream's rate: rendered here, off every thread that draws or
    // plays, and with no stream running that could be reading the old ones.
    const voices = voicesFor(gpa, &banks[active], rate, family) catch {
        jni.log(.err, "keysound: the {s} voices could not be rendered at {d} Hz; key sounds stay off", .{ @tagName(family), rate });
        _ = AAudioStream_close(s);
        return false;
    };

    channel_count.store(@intCast(channels), .release);
    player.attach(voices);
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
    // Not judged yet: it plays, and is asked for its delay shortly.
    judging = KeyGate.Judging.begin();
    judge_at_ns = monotonicNs() +| @as(i64, KeyGate.judge_wait_ms) * std.time.ns_per_ms;
    judge_due_ns.store(judge_at_ns, .release);
    paused.store(judging.paused, .release);
    state.store(.open, .release);
    jni.log(.info, "keysound: stream open, {s} voices, {d} Hz, {d} channels, burst {d}, buffer {d} of {d} frames, performance mode {d}", .{
        @tagName(family), rate, channels, burst, facts.buffer_frames, facts.buffer_capacity_frames, facts.performance_mode,
    });
    return true;
}

fn refused(what: []const u8, result: i32) bool {
    jni.log(.warn, "keysound: {s}: {s}; key sounds stay off until the next open", .{ what, std.mem.span(AAudio_convertResultToText(result)) });
    return false;
}

/// Asks the open stream for its output delay and acts on the verdict (`KeyGate.judge`): a slow
/// one pauses the sounds for as long as this stream lasts.
fn judgeStream() void {
    const latency_us = report().latency_us;
    const verdict = judging.take(latency_us);
    paused.store(judging.paused, .release);
    judge_at_ns = monotonicNs() +| @as(i64, KeyGate.judge_wait_ms) * std.time.ns_per_ms;
    // The verdict is in the state before the time says that nothing is pending: whoever reads
    // after that time sees the verdict.
    switch (verdict) {
        .again => {},
        .fast => jni.log(.info, "keysound: output delay {d} us; key sounds play", .{latency_us}),
        .slow => {
            state.store(.slow, .release);
            jni.log(.warn, "keysound: output delay {d} us is too slow; key sounds pause on this output", .{latency_us});
        },
    }
    judge_due_ns.store(if (judging.pending()) judge_at_ns else 0, .release);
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
    silence.shut();
    judging = .{};
    judge_due_ns.store(0, .release);
    paused.store(judging.paused, .release);
    state.store(.closed, .release);
    // The two counts run on from stream to stream: what they were at the last close, taken from
    // these, is what this stream did.
    jni.log(.info, "keysound: stream closed; {d} voices started and {d} frames written since the process began", .{ voicesStarted(), framesRendered() });
}

// ---- AAudio's threads ----

/// The real-time thread: no lock, no allocation, nothing that waits.
fn onData(s: *AAudioStream, _: ?*anyopaque, audio: ?*anyopaque, frames: i32) callconv(.c) i32 {
    const channels: usize = channel_count.load(.acquire);
    const data = audio orelse return callback_result_continue;
    if (frames <= 0 or channels == 0) return callback_result_continue;
    const out: [*]f32 = @ptrCast(@alignCast(data));
    player.fillAt(out[0 .. @as(usize, @intCast(frames)) * channels], channels, firstHeardNs(s));
    return callback_result_continue;
}

/// When the first frame of the buffer a data callback fills is heard (CLOCK_MONOTONIC ns), from
/// the stream's last timestamp; null until the stream has one. The frames written so far are this
/// buffer's first frame's position: AAudio counts a callback's frames once it returns. Only
/// `AAudioStream_get*` calls, which AAudio allows in a data callback.
fn firstHeardNs(s: *AAudioStream) ?i64 {
    var at_frame: i64 = 0;
    var at_ns: i64 = 0;
    if (AAudioStream_getTimestamp(s, .MONOTONIC, &at_frame, &at_ns) != aaudio_ok) return null;
    const rate = AAudioStream_getSampleRate(s);
    if (rate <= 0) return null;
    return KeyPlayer.heardAt(AAudioStream_getFramesWritten(s), at_frame, at_ns, @intCast(rate));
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

test "KeyStream: the stream's thread opens, closes or replaces the stream, or hands it other voices" {
    const Case = struct { want_open: bool, is_open: bool, lost: bool, stale: bool = false, shut: bool, start: bool, change: bool = false };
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
        // Wanted and playing another family than the one picked: it goes on, with other voices.
        .{ .want_open = true, .is_open = true, .lost = false, .stale = true, .shut = false, .start = false, .change = true },
        // Cut off as well: replaced, and the new stream starts with the family picked.
        .{ .want_open = true, .is_open = true, .lost = true, .stale = true, .shut = true, .start = true },
        // Another family picked with no stream open: nothing to hand over. The next stream, when
        // one is wanted, starts with it.
        .{ .want_open = false, .is_open = false, .lost = false, .stale = true, .shut = false, .start = false },
        .{ .want_open = false, .is_open = false, .lost = true, .stale = true, .shut = false, .start = false },
        .{ .want_open = true, .is_open = false, .lost = false, .stale = true, .shut = false, .start = true },
        .{ .want_open = true, .is_open = false, .lost = true, .stale = true, .shut = false, .start = true },
        // No longer wanted and stale: closed, with no voices rendered for a stream that goes.
        .{ .want_open = false, .is_open = true, .lost = false, .stale = true, .shut = true, .start = false },
        .{ .want_open = false, .is_open = true, .lost = true, .stale = true, .shut = true, .start = false },
    };
    // Every combination of the four facts is in the table.
    try testing.expectEqual(@as(usize, 16), cases.len);
    for (cases, 0..) |a, i| for (cases[i + 1 ..]) |b| {
        try testing.expect(a.want_open != b.want_open or a.is_open != b.is_open or a.lost != b.lost or a.stale != b.stale);
    };
    for (cases) |c| {
        const step = nextStep(c.want_open, c.is_open, c.lost, c.stale);
        try testing.expectEqual(c.shut, step.shut);
        try testing.expectEqual(c.start, step.start);
        try testing.expectEqual(c.change, step.change);
        // Voices are handed to a stream that stays, never to one that goes or comes.
        try testing.expect(!(step.change and (step.shut or step.start)));
    }
}

test "KeyStream: the voices are kept for a stream of the same rate and family, and rendered again for any other" {
    try testing.expect(bankFits(48_000, .hand, 48_000, .hand));
    try testing.expect(bankFits(44_100, .felt, 44_100, .felt));
    // Another rate (the output device changed), another family (the owner picked one), or both.
    try testing.expect(!bankFits(48_000, .hand, 44_100, .hand));
    try testing.expect(!bankFits(48_000, .hand, 48_000, .water));
    try testing.expect(!bankFits(48_000, .hand, 44_100, .felt));
    // A rate no stream has.
    try testing.expect(!bankFits(48_000, .hand, -48_000, .hand));
}

test "KeyStream: a stream gets the voices of the family wanted, rendered once" {
    var slot: ?KeySynth.Bank = null;
    defer if (slot) |*b| b.deinit(testing.allocator);

    // Nothing yet: rendered for the family and the rate asked.
    const felt = try voicesFor(testing.allocator, &slot, 48_000, .felt);
    try testing.expectEqual(KeySynth.Family.felt, felt.family);
    try testing.expectEqual(@as(u32, 48_000), felt.sample_rate);
    var reference = try KeySynth.Bank.init(testing.allocator, 48_000, .felt, KeySynth.default_seed);
    defer reference.deinit(testing.allocator);
    try testing.expectEqualSlices(f32, reference.samples(.base, 0), felt.samples(.base, 0));

    // The same again (the stream was lost and reopened): the same samples, not rendered again.
    const kept = felt.storage.ptr;
    const again = try voicesFor(testing.allocator, &slot, 48_000, .felt);
    try testing.expectEqual(kept, again.storage.ptr);

    // Another family: its voices take the place of the old ones.
    const water = try voicesFor(testing.allocator, &slot, 48_000, .water);
    try testing.expectEqual(KeySynth.Family.water, water.family);
    try testing.expect(!std.mem.eql(f32, reference.samples(.base, 0), water.samples(.base, 0)));

    // Another rate: rendered again at it.
    const slower = try voicesFor(testing.allocator, &slot, 44_100, .water);
    try testing.expectEqual(@as(u32, 44_100), slower.sample_rate);
    try testing.expectEqual(KeySynth.sampleCount(44_100, 70), slower.samples(.base, 0).len);

    // A rate the voices cannot be rendered at: an error, and nothing is left to play from.
    try testing.expectError(error.InvalidSampleRate, voicesFor(testing.allocator, &slot, 8_000, .water));
    try testing.expectEqual(@as(?KeySynth.Bank, null), slot);
    try testing.expectError(error.InvalidSampleRate, voicesFor(testing.allocator, &slot, -1, .water));
}

/// A pause between two callbacks, or two presses, of a test's threads: they leave the processor
/// to the thread that renders the voices.
fn pause() void {
    const tenth_of_a_millisecond: std.c.timespec = .{ .sec = 0, .nsec = 100 * std.time.ns_per_us };
    _ = std.c.nanosleep(&tenth_of_a_millisecond, null);
}

/// The callback of a stream, for a test: fills until told to stop.
fn fillUntil(p: *KeyPlayer.Player, stop: *std.atomic.Value(bool)) void {
    var out: [96 * 2]f32 = undefined;
    while (!stop.load(.acquire)) {
        p.fill(&out, 2);
        pause();
    }
}

/// Presses a key again and again, so that a change always finds a voice sounding.
fn pressUntil(p: *KeyPlayer.Player, stop: *std.atomic.Value(bool)) void {
    while (!stop.load(.acquire)) {
        _ = p.play(@backingInt(KeySynth.Voice.space), 0.5);
        pause();
    }
}

test "KeyStream: a running stream gets another family's voices, and the old ones are freed only then" {
    var slots: [2]?KeySynth.Bank = .{ null, null };
    defer for (&slots) |*slot| if (slot.*) |*b| b.deinit(testing.allocator);
    var live: usize = 0;
    slots[live] = try KeySynth.Bank.init(testing.allocator, 44_100, .hand, KeySynth.default_seed);

    var p: KeyPlayer.Player = .{};
    p.attach(&slots[live].?);
    var stop = std.atomic.Value(bool).init(false);
    const callback = try std.Thread.spawn(.{}, fillUntil, .{ &p, &stop });
    const presser = std.Thread.spawn(.{}, pressUntil, .{ &p, &stop }) catch |err| {
        stop.store(true, .release);
        callback.join();
        return err;
    };
    var joined = false;
    defer if (!joined) {
        stop.store(true, .release);
        callback.join();
        presser.join();
    };

    // The callback runs, with voices sounding: it takes the new voices, fades the old ones out,
    // and the new are the ones in the live slot.
    try testing.expectEqual(Change.changed, changeVoices(testing.allocator, &slots, &live, &p, .water, 2_000));
    try testing.expectEqual(@as(usize, 1), live);
    try testing.expectEqual(@as(?KeySynth.Bank, null), slots[0]);
    try testing.expectEqual(KeySynth.Family.water, slots[1].?.family);
    // At the stream's rate, not the default one.
    try testing.expectEqual(@as(u32, 44_100), slots[1].?.sample_rate);
    try testing.expect(p.plays(&slots[1].?));

    // And back again, into the slot that was freed.
    try testing.expectEqual(Change.changed, changeVoices(testing.allocator, &slots, &live, &p, .felt, 2_000));
    try testing.expectEqual(@as(usize, 0), live);
    try testing.expectEqual(@as(?KeySynth.Bank, null), slots[1]);
    try testing.expectEqual(KeySynth.Family.felt, slots[0].?.family);
    try testing.expect(p.plays(&slots[0].?));

    // The callback stops coming (the stream stalled): the new voices are not taken, nothing
    // changes, and what was rendered for nothing is freed. The test allocator would tell of a
    // leak, and of the old voices freed twice.
    stop.store(true, .release);
    callback.join();
    presser.join();
    joined = true;
    try testing.expectEqual(Change.kept, changeVoices(testing.allocator, &slots, &live, &p, .hand, 5));
    try testing.expectEqual(@as(usize, 0), live);
    try testing.expectEqual(@as(?KeySynth.Bank, null), slots[1]);
    try testing.expectEqual(KeySynth.Family.felt, slots[0].?.family);
    // The offer was taken back: a callback that came now would not find it.
    var out: [16]f32 = undefined;
    p.fill(&out, 2);
    try testing.expect(p.plays(&slots[0].?));

    // No voices to change from: nothing is rendered, and nothing is offered.
    var none: [2]?KeySynth.Bank = .{ null, null };
    var none_live: usize = 0;
    try testing.expectEqual(Change.unrendered, changeVoices(testing.allocator, &none, &none_live, &p, .hand, 5));
    try testing.expectEqual(@as(?KeySynth.Bank, null), none[1]);

    // No memory for the new voices: nothing changed, and the old ones still play.
    var failing = std.testing.FailingAllocator.init(testing.allocator, .{ .fail_index = 0 });
    try testing.expectEqual(Change.unrendered, changeVoices(failing.allocator(), &slots, &live, &p, .water, 5));
    try testing.expectEqual(@as(usize, 0), live);
    try testing.expectEqual(@as(?KeySynth.Bank, null), slots[1]);
    try testing.expectEqual(KeySynth.Family.felt, slots[0].?.family);
    try testing.expect(p.plays(&slots[0].?));
}

test "KeyStream: a wait for the callback ends by the clock" {
    var bank = try KeySynth.Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);
    var other = try KeySynth.Bank.init(testing.allocator, 48_000, .felt, KeySynth.default_seed);
    defer other.deinit(testing.allocator);
    var p: KeyPlayer.Player = .{};
    p.attach(&bank);
    // Already so: no wait at all, even one of no time.
    try testing.expect(awaitPlaysFor(&p, &bank, 0));
    // Never so: the wait lasts what it was given, and not several times that.
    const before = monotonicNs();
    try testing.expect(!awaitPlaysFor(&p, &other, 20));
    const waited_ms = @divTrunc(monotonicNs() - before, std.time.ns_per_ms);
    try testing.expect(waited_ms >= 20);
    try testing.expect(waited_ms < 2_000);
}

test "KeyStream: after a change that did not take, the stream is shut first, settled if it must be, and asked for anew" {
    try testing.expectEqual(AfterChange{ .shut = false, .settle = false, .again = false }, afterChange(.changed));
    // The callback never came, or there was no memory: nothing to settle, the old voices are
    // the only ones.
    try testing.expectEqual(AfterChange{ .shut = true, .settle = false, .again = true }, afterChange(.kept));
    try testing.expectEqual(AfterChange{ .shut = true, .settle = false, .again = true }, afterChange(.unrendered));
    // The callback holds both: stopped first, then the new ones are kept.
    try testing.expectEqual(AfterChange{ .shut = true, .settle = true, .again = true }, afterChange(.unsettled));
    // Voices are never settled under a running callback, and a stream that was shut is always
    // asked for anew.
    for (std.enums.values(Change)) |how| {
        const next = afterChange(how);
        try testing.expect(!next.settle or next.shut);
        try testing.expectEqual(next.shut, next.again);
    }
}

test "KeyStream: voices the callback took and never finished with are settled once the stream is stopped" {
    var slots: [2]?KeySynth.Bank = .{ null, null };
    defer for (&slots) |*slot| if (slot.*) |*b| b.deinit(testing.allocator);
    var live: usize = 0;
    slots[0] = try KeySynth.Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    slots[1] = try KeySynth.Bank.init(testing.allocator, 48_000, .felt, KeySynth.default_seed);

    // A callback that took the offer with a voice sounding and then stopped coming, part of the
    // way through the fade: it reads both banks, so neither is the only one played.
    var p: KeyPlayer.Player = .{};
    p.attach(&slots[0].?);
    try testing.expect(p.play(@backingInt(KeySynth.Voice.space), 0.5));
    var out: [32 * 2]f32 = undefined;
    p.fill(&out, 2);
    p.change(&slots[1].?);
    p.fill(&out, 2);
    try testing.expect(!p.plays(&slots[0].?));
    try testing.expect(!p.plays(&slots[1].?));
    // Too late to take the offer back, and the wait for the fade runs out.
    try testing.expect(!p.withdraw(&slots[1].?));
    try testing.expect(!awaitPlaysFor(&p, &slots[1].?, 3));

    // The stream's thread stops the stream (no callback runs from here), then keeps the new.
    p.detach();
    settleVoices(testing.allocator, &slots, &live);
    try testing.expectEqual(@as(usize, 1), live);
    try testing.expectEqual(@as(?KeySynth.Bank, null), slots[0]);
    try testing.expectEqual(KeySynth.Family.felt, slots[1].?.family);
    // The next stream finds them: nothing is rendered again.
    const kept = slots[1].?.storage.ptr;
    const voices = try voicesFor(testing.allocator, &slots[live], 48_000, .felt);
    try testing.expectEqual(kept, voices.storage.ptr);
}

/// A callback that comes for the new voices only in the instant the wait for it runs out: the
/// first wait ends with them taken and a voice still fading on the old ones. `then_done` is what
/// the second wait finds: the fade done (the callback went on running) or not (it stopped).
const LateCallback = struct {
    then_done: bool,
    waits: usize = 0,

    fn awaitPlays(self: *LateCallback, p: *KeyPlayer.Player, bank: *const KeySynth.Bank) bool {
        self.waits += 1;
        var burst: [32 * 2]f32 = undefined;
        if (self.waits == 1) {
            // Took the offer, 32 frames into a 120-frame fade: both banks are read.
            p.fill(&burst, 2);
            return false;
        }
        if (self.then_done) for (0..4) |_| p.fill(&burst, 2);
        return p.plays(bank);
    }
};

test "KeyStream: voices taken as the wait ran out are kept, and the old ones freed only once their fade is done" {
    for ([_]bool{ true, false }) |then_done| {
        var slots: [2]?KeySynth.Bank = .{ null, null };
        defer for (&slots) |*slot| if (slot.*) |*b| b.deinit(testing.allocator);
        var live: usize = 0;
        slots[0] = try KeySynth.Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);

        var p: KeyPlayer.Player = .{};
        p.attach(&slots[0].?);
        try testing.expect(p.play(@backingInt(KeySynth.Voice.space), 0.5));
        var out: [32 * 2]f32 = undefined;
        p.fill(&out, 2);

        var late: LateCallback = .{ .then_done = then_done };
        const how = changeVoicesWaiting(testing.allocator, &slots, &live, &p, .felt, &late);
        try testing.expectEqual(@as(usize, 2), late.waits);
        if (then_done) {
            // The callback went on: the fade ended, the old voices are freed, the new are live.
            try testing.expectEqual(Change.changed, how);
            try testing.expectEqual(@as(usize, 1), live);
            try testing.expectEqual(@as(?KeySynth.Bank, null), slots[0]);
            try testing.expect(p.plays(&slots[1].?));
        } else {
            // It stopped mid-fade: it may read either bank, so neither is freed and the old slot
            // is still the live one. The stream's thread stops the stream before it settles.
            try testing.expectEqual(Change.unsettled, how);
            try testing.expectEqual(@as(usize, 0), live);
            try testing.expectEqual(KeySynth.Family.hand, slots[0].?.family);
            try testing.expectEqual(KeySynth.Family.felt, slots[1].?.family);
            try testing.expect(!p.plays(&slots[0].?));
            try testing.expect(!p.plays(&slots[1].?));
            // Both are whole: the callback, were it to come back, reads live memory.
            p.fill(&out, 2);
            p.detach();
            settleVoices(testing.allocator, &slots, &live);
            try testing.expectEqual(@as(usize, 1), live);
            try testing.expectEqual(@as(?KeySynth.Bank, null), slots[0]);
        }
    }
}

test "KeyStream: an unknown family or volume is refused" {
    try testing.expect(!setVolume(-1));
    try testing.expect(!setVolume(@intCast(KeyMixer.Volume.count)));
    try testing.expect(!setFamily(-1));
    try testing.expect(!setFamily(@intCast(KeySynth.Family.count)));
    // Refused, so nothing changed.
    try testing.expectEqual(KeyMixer.Volume.default, player.volume.load(.acquire));
    try testing.expectEqual(KeySynth.Family.default, family_wanted);

    // A known volume is the player's from then on; a known family is the one the next stream
    // starts with. No thread is started for either, and with none there is nobody to wake.
    try testing.expect(setVolume(@backingInt(KeyMixer.Volume.loud)));
    try testing.expectEqual(KeyMixer.Volume.loud, player.volume.load(.acquire));
    try testing.expect(setFamily(@backingInt(KeySynth.Family.felt)));
    try testing.expectEqual(KeySynth.Family.felt, family_wanted);
    try testing.expect(!serving);
    try testing.expect(!dirty);
    try testing.expect(setVolume(@backingInt(KeyMixer.Volume.default)));
    try testing.expect(setFamily(@backingInt(KeySynth.Family.default)));
    try testing.expect(!dirty);
}

test "KeyStream: picking another family wakes the stream's thread, and picking the same one does not" {
    // As if the stream's thread were there, asleep: nothing waits on the condition here, and a
    // signal nobody waits for is lost.
    serving = true;
    defer {
        serving = false;
        dirty = false;
        family_wanted = .default;
    }
    try testing.expectEqual(KeySynth.Family.hand, family_wanted);

    // The family already wanted: nothing for the thread to do.
    try testing.expect(setFamily(@backingInt(KeySynth.Family.hand)));
    try testing.expect(!dirty);
    // Another: the thread is told there is something to act on.
    try testing.expect(setFamily(@backingInt(KeySynth.Family.water)));
    try testing.expectEqual(KeySynth.Family.water, family_wanted);
    try testing.expect(dirty);
    // An unknown one changes nothing and wakes nobody.
    dirty = false;
    try testing.expect(!setFamily(99));
    try testing.expect(!dirty);
    try testing.expectEqual(KeySynth.Family.water, family_wanted);
}

test "KeyStream: a stream plays another family when its voices are not the ones wanted" {
    for (KeySynth.Family.all) |playing| {
        for (KeySynth.Family.all) |picked| {
            try testing.expectEqual(playing != picked, playsAnother(playing, picked));
        }
        // No voices rendered yet: nothing to change. The stream that opens starts with them.
        try testing.expect(!playsAnother(null, playing));
    }
}

test "KeyStream: the catch's second sound lands with the haptic catch's second pulse" {
    // Two constants in two places, heard and felt as one event (#386 tunes them together).
    try testing.expectEqual(@as(f64, @floatFromInt(key_feel.latch_delay_ms)), KeySynth.latch_second_ms);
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
    try testing.expectEqual(@as(u8, 3), @backingInt(State.slow));
}

test "KeyStream: a tap with no finger is a base key's press and its lift a tap's time later" {
    var bank = try KeySynth.Bank.init(testing.allocator, 48_000, .water, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);
    var p: KeyPlayer.Player = .{ .mixer = KeyMixer.Mixer.init(.{ .vary = false }) };

    // No stream: refused, and nothing is queued for a stream that opens later.
    try testing.expect(!tapInto(&p));
    p.attach(&bank);
    try testing.expectEqual(@as(?KeyPlayer.Command, null), p.queue.pop());

    try testing.expect(tapInto(&p));
    try testing.expectEqual(@as(u16, 110), key_stroke.tap_ms);
    const lift_at: usize = 48 * 110;
    var out: [(48 * 110 + 480) * 2]f32 = undefined;
    p.fill(&out, 2);
    const centre = KeyMixer.panGains(0.0);
    const press_gain = KeyMixer.masterGain(.water, .medium) * centre.left;
    const lift_gain = press_gain * KeyMixer.dbToGain(KeySynth.Voice.release.nominalLevelDb());
    const base = bank.samples(.base, 0);
    const release = bank.samples(.release, 0);
    for (0..out.len / 2) |i| {
        const press = if (i < base.len) base[i] * press_gain else 0.0;
        const lift = if (i >= lift_at) release[i - lift_at] * lift_gain else 0.0;
        // In the middle of the bar: the same in both channels.
        try testing.expectApproxEqAbs(press + lift, out[i * 2], 1e-6);
        try testing.expectApproxEqAbs(press + lift, out[i * 2 + 1], 1e-6);
    }
    // The press is over before the lift starts: the two are heard apart.
    try testing.expect(base.len < lift_at);
}

test "KeyStream: a stream too slow refuses every press, and a preview with no thread wakes nobody" {
    // A stream that plays: the player takes presses.
    var bank = try KeySynth.Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);
    player.attach(&bank);
    defer {
        player.detach();
        paused.store(false, .release);
    }
    var out: [32 * 2]f32 = undefined;
    const before = voicesStarted();
    try testing.expect(play(@backingInt(KeySynth.Voice.base), 0.5));
    try testing.expect(repeatTick(0.0, false, 0.5));
    player.fill(&out, 2);
    try testing.expectEqual(before + 2, voicesStarted());

    // Judged too slow: the same presses are refused, and none is queued for later.
    paused.store(true, .release);
    try testing.expect(!play(@backingInt(KeySynth.Voice.base), 0.5));
    try testing.expect(!repeatTick(0.0, false, 0.5));
    player.fill(&out, 2);
    try testing.expectEqual(before + 2, voicesStarted());

    // Another stream, not judged slow: taken again.
    paused.store(false, .release);
    try testing.expect(play(@backingInt(KeySynth.Voice.base), 0.5));
    player.fill(&out, 2);
    try testing.expectEqual(before + 3, voicesStarted());
    // With no stream at all, refused by the player.
    player.detach();
    try testing.expect(!play(@backingInt(KeySynth.Voice.base), 0.5));

    // No thread, so no stream to play a preview on: nothing is left waiting for one.
    try testing.expect(!serving);
    preview();
    try testing.expect(!preview_wanted);
    try testing.expect(!dirty);
    // With the thread there, it is told.
    serving = true;
    defer {
        serving = false;
        dirty = false;
        preview_wanted = false;
    }
    preview();
    try testing.expect(preview_wanted);
    try testing.expect(dirty);
}

test "KeyStream: the app is told when to read the verdict by the judgement that is due, and a judged stream is looked at again" {
    defer judge_due_ns.store(0, .release);
    // No judgement pending (no stream, or judged): the settled pace.
    judge_due_ns.store(0, .release);
    try testing.expectEqual(KeyGate.settled_look_ms, readAfterMillis());
    // A judgement due in a while: read just after it, never later than the next try.
    judge_due_ns.store(monotonicNs() +| 200 * std.time.ns_per_ms, .release);
    const soon = readAfterMillis();
    try testing.expect(soon > KeyGate.read_slack_ms and soon <= 200 + KeyGate.read_slack_ms);
    // Past due: the slack alone.
    judge_due_ns.store(monotonicNs() -| 50 * std.time.ns_per_ms, .release);
    try testing.expectEqual(KeyGate.read_slack_ms, readAfterMillis());
}

test "KeyStream: with no stream's thread, measuring is the player's silence at once" {
    try testing.expect(!serving);
    defer measure(false);
    try testing.expect(!measuring());
    measure(true);
    try testing.expect(measuring());
    try testing.expect(player.silent.load(.acquire));
    measure(false);
    try testing.expect(!measuring());
    try testing.expect(!player.silent.load(.acquire));
}

test "KeyStream: only measured presses and held ticks are recorded, but the stream stays silent until shut" {
    // As if the stream's thread were there with a stream open: nothing waits on the condition
    // here, and the stream is a stand-in nothing calls.
    var bank = try KeySynth.Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);
    serving = true;
    stream = @ptrFromInt(0x1000);
    player.attach(&bank);
    defer {
        stream = null;
        serving = false;
        dirty = false;
        wanted = false;
        silence = .{};
        player = .{};
    }
    // `open` and `close` as they leave things for the thread (calling them here would bring in the
    // thread itself, and AAudio with it).
    wanted = true;
    silence.want(true);
    const voice = @backingInt(KeySynth.Voice.base);
    const first: i64 = std.time.ns_per_s;
    const ms = std.time.ns_per_ms;
    var out: [240 * 2]f32 = undefined;
    var kept: [KeyPlayer.onset_slots]KeyPlayer.Onset = undefined;
    // The callback takes the ordinary and measured keys together. All four must start;
    // only the measured pair belongs in the history.
    const initial_voices = voicesStarted();
    try testing.expect(playAt(voice, 0.5, first));
    try testing.expect(repeatTickAt(0, false, 0.5, first + ms));
    measure(true);
    _ = std.c.pthread_mutex_lock(&lock);
    settleSilence();
    _ = std.c.pthread_mutex_unlock(&lock);
    try testing.expect(player.silent.load(.acquire));
    try testing.expect(playAt(voice, 0.5, first + 2 * ms));
    try testing.expect(repeatTickAt(600, true, 0.5, first + 3 * ms));
    player.fillAt(&out, 2, first);
    try testing.expectEqual(initial_voices + 4, voicesStarted());
    for (out) |s| try testing.expectEqual(@as(f32, 0.0), s);
    const measured = [_]KeyPlayer.Onset{
        .{ .asked = first + 2 * ms, .heard = first + 2 * ms },
        .{ .asked = first + 3 * ms, .heard = first + 3 * ms },
    };
    try testing.expectEqualSlices(KeyPlayer.Onset, &measured, kept[0..onsetsInto(&kept)]);
    // Requested while measuring, but the callback will not consume these until after it ends.
    const next = first + 5 * ms;
    try testing.expect(playAt(voice, 0.5, next));
    try testing.expect(repeatTickAt(700, false, 0.5, next + ms));

    // The measuring screen goes: the close is asked for, then measuring ends (KeyBarPreview).
    wanted = false;
    silence.want(false);
    measure(false);
    try testing.expect(!measuring());
    try testing.expect(dirty);
    try testing.expect(player.silent.load(.acquire));
    // The thread's turn before it has shut the stream.
    _ = std.c.pthread_mutex_lock(&lock);
    settleSilence();
    _ = std.c.pthread_mutex_unlock(&lock);
    try testing.expect(player.silent.load(.acquire));
    try testing.expect(playAt(voice, 0.5, next + 2 * ms));
    try testing.expect(repeatTickAt(800, true, 0.5, next + 3 * ms));
    const before = voicesStarted();
    player.fillAt(&out, 2, next);
    try testing.expectEqual(before + 4, voicesStarted());
    for (out) |s| try testing.expectEqual(@as(f32, 0.0), s);
    const all_measured = measured ++ [_]KeyPlayer.Onset{
        .{ .asked = next, .heard = next },
        .{ .asked = next + ms, .heard = next + ms },
    };
    try testing.expectEqualSlices(KeyPlayer.Onset, &all_measured, kept[0..onsetsInto(&kept)]);
    // Once it is shut, the next stream is heard.
    stream = null;
    silence.shut();
    _ = std.c.pthread_mutex_lock(&lock);
    settleSilence();
    _ = std.c.pthread_mutex_unlock(&lock);
    try testing.expect(!player.silent.load(.acquire));
}

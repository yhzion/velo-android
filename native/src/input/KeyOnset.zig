//! When each sense of a key's moment starts (#386, board Unity): the face seen, the vibration felt
//! and the sound heard of one press, or one lift, begin together, at the moment the display shows
//! the first frame with the face moved. The face cannot be drawn any sooner than that frame, so the
//! two faster senses wait for it: the vibration is asked for that much ahead of the moment as the
//! motor takes to start, and the sound is placed so that its first frame is heard at the moment.
//!
//! Each device is slow in its own way, and the rule takes three delays (`Delays`): from a frame's
//! time to the display showing it, from asking for a vibration to the motor moving the phone, and
//! from asking for a sound to the earliest it can be heard. Phones measured on (`measured`) give
//! theirs; any other takes what it says at run time (the display's expected presentation, the
//! audio stream's own estimate) and, for what it cannot say, a default.
//!
//! A moment with no frame to show it (a held key's repeat, a click with no finger) keeps its two
//! senses together on a beat: each repeat is due one repeat interval after the one before, counted
//! from the first, and its vibration and its sound start a fixed lead after it, whenever the
//! repeat was told.
//!
//! The rule never asks which senses are on: with sounds off, or haptics off, the others start at
//! the very same moment.
//!
//! Pure, std only. Every time is in ns on one clock, the one Android's `System.nanoTime`,
//! Choreographer's frames and AAudio's `CLOCK_MONOTONIC` timestamps share.
const std = @import("std");

pub const ns_per_ms: i64 = std.time.ns_per_ms;

/// What a device takes, in ns, for each sense to start.
pub const Delays = struct {
    /// From a frame's time (the vsync Choreographer starts it at) to the display showing it.
    display: i64,
    /// From asking for a vibration to the motor moving the phone.
    haptic: i64,
    /// From asking for a sound to the earliest moment its first frame can be heard: the wait for
    /// the next audio callback and the output's own delay.
    audio: i64,

    /// How long before a moment the slower of the two others must be asked for.
    pub fn lead(self: Delays) i64 {
        return @max(self.haptic, self.audio);
    }
};

/// The delays measured on one phone (`Build.DEVICE`), in ns; null for one not measured there.
pub const Measured = struct {
    device: []const u8,
    display: ?i64 = null,
    haptic: ?i64 = null,
    audio: ?i64 = null,
};

/// The phones measured on (docs/perf.md, "Key press feel"). measured: 2026-12-01 on the Velvet.
pub const measured = [_]Measured{
    // LG Velvet (caymanlm), LineageOS, Android 16 (API 36), 60 Hz.
    .{ .device = "caymanlm", .display = 33 * ns_per_ms, .haptic = 12 * ns_per_ms },
};

/// From asking for a vibration to the motor moving, on a phone never measured. derived: the
/// vibrator service's own path and an LRA's start, about a dozen milliseconds on Android phones.
pub const default_haptic: i64 = 12 * ns_per_ms;

/// From asking for a sound to hearing it on a phone that has said nothing of its audio stream yet
/// (no key sound has played in this run). derived: a low-latency output's delay (10 to 15 ms on
/// the phones measured) and one callback's wait.
pub const default_audio: i64 = 20 * ns_per_ms;

/// The most an audio stream's estimate is taken at: past it, the key sounds pause on that output
/// (`KeyGate.slow_latency_us`), and it holds back nothing.
pub const max_audio: i64 = 50 * ns_per_ms;

/// The most a display's expected presentation is taken at, in frames: past it, the expectation is
/// taken not to be the frame's. derived: a frame is shown two or three frames after it starts.
pub const max_display_frames: i64 = 5;

/// What the app knows at run time, each in ns.
pub const Seen = struct {
    /// The display's frame period.
    frame_period: i64,
    /// How long after its time the display expects to show the frame being made (Choreographer's
    /// expected presentation time less its frame time, API 33 and up); null where not said.
    present_after: ?i64 = null,
    /// The audio stream's last estimate of the time from asking for a sound to hearing it; null
    /// where no stream has said yet.
    audio: ?i64 = null,
};

/// The delays of `device` (`Build.DEVICE`): what was measured there, else what the device says at
/// run time (`seen`), else the defaults. A display that says nothing is taken to show a frame one
/// frame period after its time.
pub fn delays(device: []const u8, seen: Seen) Delays {
    const period = @max(seen.frame_period, 0);
    const said_display: ?i64 = if (seen.present_after) |p|
        (if (p > 0 and p <= max_display_frames * @max(period, 1)) p else null)
    else
        null;
    const said_audio: ?i64 = if (seen.audio) |a| (if (a >= 0) @min(a, max_audio) else null) else null;
    var d: Delays = .{
        .display = said_display orelse period,
        .haptic = default_haptic,
        .audio = said_audio orelse default_audio,
    };
    if (find(device)) |m| {
        if (m.display) |v| d.display = v;
        if (m.haptic) |v| d.haptic = v;
        if (m.audio) |v| d.audio = v;
    }
    return d;
}

/// The phone measured as `device`, if it was.
pub fn find(device: []const u8) ?Measured {
    for (measured) |m| if (std.mem.eql(u8, m.device, device)) return m;
    return null;
}

/// When the three senses of a moment start, each in ns.
pub const Plan = struct {
    /// When the face is seen, the vibration felt and the sound heard.
    onset: i64,
    /// When to ask for the vibration: `onset` less the motor's start.
    haptic: i64,
    /// When the sound's first frame is to be heard: `onset`.
    sound: i64,

    fn at(onset: i64, d: Delays) Plan {
        return .{ .onset = onset, .haptic = onset -| d.haptic, .sound = onset };
    }
};

/// A moment a frame shows (a press, a lift, a touch taken away), planned at `now` in the callback
/// of the frame whose time is `frame`, the first that draws it: the moment the display shows that
/// frame, or, where a sense cannot start that soon, as soon as the slower of the two can.
pub fn framed(now: i64, frame: i64, d: Delays) Plan {
    return Plan.at(@max(frame +| d.display, now +| d.lead()), d);
}

/// A moment no frame shows, due at `due` (a repeat's place on its beat, a click's time) and
/// planned at `now`: `slack` after the slower sense could start from when it was due, so that a
/// moment told up to `slack` late still lands on its beat. Told later than that, its senses start
/// together as soon as they can.
pub fn unframed(now: i64, due: i64, slack: i64, d: Delays) Plan {
    const lead = d.lead();
    return Plan.at(@max(due +| lead +| @max(slack, 0), now +| lead), d);
}

/// The repeats of a held key are this far apart, in ms: the app's `KeyRepeatIntervalMillis`, and
/// the key sounds' (`KeyMixer.repeat_interval_ms`).
pub const repeat_interval_ms: i64 = 60;

/// Where the repeat with 0-based `index` falls on the beat of a hold whose first repeat was at
/// `first` (ns).
pub fn beat(first: i64, index: u32) i64 {
    return first +| @as(i64, index) * repeat_interval_ms * ns_per_ms;
}

// ---- Across JNI ----

/// Numbers a plan crosses JNI as: onset, haptic, sound.
pub const plan_len = 3;

/// "Not said", for `present_after` and `audio` as they cross JNI.
pub const unknown: i64 = -1;

/// `framed` (`is_framed`) or `unframed` with the delays of `device`, from values as they cross
/// JNI: `at` is the frame's time or the beat, `present_after` and `audio` are `unknown` where not
/// said. A moment no frame shows takes one frame period of slack.
pub fn planCodes(device: []const u8, is_framed: bool, now: i64, at: i64, frame_period: i64, present_after: i64, audio: i64) [plan_len]i64 {
    const d = delays(device, .{
        .frame_period = frame_period,
        .present_after = if (present_after == unknown) null else present_after,
        .audio = if (audio == unknown) null else audio,
    });
    const p = if (is_framed) framed(now, at, d) else unframed(now, at, frame_period, d);
    return .{ p.onset, p.haptic, p.sound };
}

// ---- Tests ----

const testing = std.testing;
const ms = ns_per_ms;

/// A 60 Hz display's frame period, as Choreographer gives it.
const period_60: i64 = 16_666_667;

test "a phone never measured takes what it says at run time" {
    const d = delays("generic", .{ .frame_period = 8_333_333, .present_after = 21 * ms, .audio = 17 * ms });
    try testing.expectEqual(Delays{ .display = 21 * ms, .haptic = default_haptic, .audio = 17 * ms }, d);
}

test "a phone never measured that says nothing: one frame, and the defaults" {
    const d = delays("generic", .{ .frame_period = period_60 });
    try testing.expectEqual(Delays{ .display = period_60, .haptic = default_haptic, .audio = default_audio }, d);
}

test "what a measured phone was measured at overrides what it says" {
    const velvet = find("caymanlm").?;
    const d = delays("caymanlm", .{ .frame_period = period_60, .present_after = 50 * ms, .audio = 15 * ms });
    try testing.expectEqual(velvet.display.?, d.display);
    try testing.expectEqual(velvet.haptic.?, d.haptic);
    // Its audio delay was not measured apart from the stream's own estimate: the estimate stands.
    try testing.expectEqual(@as(?i64, null), velvet.audio);
    try testing.expectEqual(15 * ms, d.audio);
}

test "every measured phone is named once and gives sane delays" {
    for (measured, 0..) |m, i| {
        for (measured[i + 1 ..]) |other| try testing.expect(!std.mem.eql(u8, m.device, other.device));
        if (m.display) |v| try testing.expect(v > 0 and v <= 100 * ms);
        if (m.haptic) |v| try testing.expect(v >= 0 and v <= 100 * ms);
        if (m.audio) |v| try testing.expect(v >= 0 and v <= max_audio);
    }
}

test "what a phone says that cannot be so is not taken" {
    // An expected presentation before the frame, at it, or far past it is no frame's.
    for ([_]i64{ -3 * ms, 0, max_display_frames * period_60 + 1 }) |bad| {
        try testing.expectEqual(period_60, delays("generic", .{ .frame_period = period_60, .present_after = bad }).display);
    }
    try testing.expectEqual(max_display_frames * period_60, delays("generic", .{ .frame_period = period_60, .present_after = max_display_frames * period_60 }).display);
    // An audio estimate past the slow output's line holds back no more than that line.
    try testing.expectEqual(max_audio, delays("generic", .{ .frame_period = period_60, .audio = 300 * ms }).audio);
    // A negative one is none.
    try testing.expectEqual(default_audio, delays("generic", .{ .frame_period = period_60, .audio = -5 }).audio);
}

test "a press: all three start as the display shows its frame" {
    const d: Delays = .{ .display = 33 * ms, .haptic = 12 * ms, .audio = 16 * ms };
    const frame: i64 = 1_000 * ms;
    const p = framed(frame + 1 * ms, frame, d);
    try testing.expectEqual(frame + 33 * ms, p.onset);
    try testing.expectEqual(p.onset, p.sound);
    try testing.expectEqual(p.onset - 12 * ms, p.haptic);
}

test "a press on a display faster than a sense: the slower sense sets the moment, never before the frame is shown" {
    // A 120 Hz display that shows a frame 9 ms after its time, a motor slow to start.
    const d: Delays = .{ .display = 9 * ms, .haptic = 25 * ms, .audio = 16 * ms };
    const now: i64 = 500 * ms;
    const p = framed(now, now, d);
    try testing.expectEqual(now + 25 * ms, p.onset);
    try testing.expectEqual(now, p.haptic);
    try testing.expect(p.sound >= now + d.display);
    // The sound never starts before the face is seen.
    for ([_]i64{ 0, 5, 9, 20, 40 }) |display_ms| {
        for ([_]i64{ 0, 12, 30 }) |haptic_ms| {
            const dd: Delays = .{ .display = display_ms * ms, .haptic = haptic_ms * ms, .audio = 16 * ms };
            const pp = framed(now + 2 * ms, now, dd);
            try testing.expect(pp.sound >= now + dd.display);
            try testing.expect(pp.haptic >= now + 2 * ms);
            try testing.expect(pp.sound >= now + 2 * ms + dd.audio);
        }
    }
}

test "with the sounds off, the face and the vibration keep their moment" {
    // Sounds on: the stream has said its delay. Off: no stream, so nothing said. The rule takes no
    // fact of which senses are on; the delay it is given is all that differs.
    for ([_][]const u8{ "caymanlm", "generic" }) |device| {
        const on = delays(device, .{ .frame_period = period_60, .present_after = 30 * ms, .audio = 15 * ms });
        const off = delays(device, .{ .frame_period = period_60, .present_after = 30 * ms });
        const frame: i64 = 4_000 * ms;
        const a = framed(frame + 1 * ms, frame, on);
        const b = framed(frame + 1 * ms, frame, off);
        try testing.expectEqual(a.onset, b.onset);
        try testing.expectEqual(a.haptic, b.haptic);
    }
}

test "repeats keep one beat, their two senses together, however late each is told" {
    const d: Delays = .{ .display = 33 * ms, .haptic = 12 * ms, .audio = 16 * ms };
    const first: i64 = 2_000 * ms;
    var last: ?Plan = null;
    for (0..20) |i| {
        const due = beat(first, @intCast(i));
        // Told up to a frame late, as a timer on a busy thread is.
        const late = @as(i64, @intCast((i * 7) % 16)) * ms;
        const p = unframed(due + late, due, period_60, d);
        try testing.expectEqual(due + 16 * ms + period_60, p.onset);
        try testing.expectEqual(p.onset, p.sound);
        try testing.expectEqual(p.onset - 12 * ms, p.haptic);
        if (last) |l| try testing.expectEqual(repeat_interval_ms * ms, p.onset - l.onset);
        last = p;
    }
}

test "a repeat told later than its slack starts as soon as both senses can, still together" {
    const d: Delays = .{ .display = 33 * ms, .haptic = 12 * ms, .audio = 16 * ms };
    const due: i64 = 3_000 * ms;
    const now = due + 40 * ms;
    const p = unframed(now, due, period_60, d);
    try testing.expectEqual(now + 16 * ms, p.onset);
    try testing.expectEqual(p.onset - 12 * ms, p.haptic);
    try testing.expect(p.haptic >= now);
}

test "the repeat interval is the app's and the key sounds'" {
    try testing.expectEqual(@as(i64, @import("../audio/KeyMixer.zig").repeat_interval_ms), repeat_interval_ms);
    try testing.expectEqual(@as(i64, 7), beat(7, 0));
    try testing.expectEqual(7 + 3 * 60 * ms, beat(7, 3));
}

test "planCodes: as it crosses JNI" {
    const framed_codes = planCodes("generic", true, 1_001 * ms, 1_000 * ms, period_60, 30 * ms, 14 * ms);
    try testing.expectEqual([plan_len]i64{ 1_030 * ms, 1_030 * ms - default_haptic, 1_030 * ms }, framed_codes);
    // Not said: one frame, the default audio delay.
    const plain = planCodes("generic", true, 1_000 * ms, 1_000 * ms, period_60, unknown, unknown);
    try testing.expectEqual(@max(1_000 * ms + period_60, 1_000 * ms + default_audio), plain[0]);
    // A moment no frame shows takes a frame period of slack.
    const repeat = planCodes("generic", false, 2_000 * ms, 2_000 * ms, period_60, unknown, 14 * ms);
    try testing.expectEqual(2_000 * ms + 14 * ms + period_60, repeat[0]);
    try testing.expectEqual(repeat[0] - default_haptic, repeat[1]);
}

test "far times saturate instead of wrapping" {
    const d: Delays = .{ .display = 33 * ms, .haptic = 12 * ms, .audio = 16 * ms };
    const max = std.math.maxInt(i64);
    const p = framed(max - 1, max - 1, d);
    try testing.expectEqual(max, p.onset);
    try testing.expectEqual(max - 12 * ms, p.haptic);
    try testing.expectEqual(max, beat(max - 5, 1000));
}

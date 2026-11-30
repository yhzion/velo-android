//! When each sense of a key's moment starts (#386, board Unity): the face seen, the vibration felt
//! and the sound heard of one press, or one lift, begin together, at the moment the display shows
//! the first frame with the face moved. The face cannot be drawn any sooner than that frame, so the
//! two faster senses wait for it: the vibration is asked for that much ahead of the moment as the
//! motor takes to start, and the sound is placed so that its first frame is heard at the moment.
//!
//! Each phone is slow in its own way, and the rule takes three delays (`Delays`), measured on it:
//! from a frame's time to the display showing it, from asking for a vibration to the motor moving
//! the phone, and from asking for a sound to the earliest it can be heard. Only a phone measured
//! on (`measured`) is aligned. Any other plays each sense as soon as it is told, as the key bar
//! always did: its owner felt the Fold 8's press as one event that way (2026-12-01), and a delay
//! taken from what a phone merely says could make every key feel late (docs/perf.md, "Key press
//! feel").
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

/// What a phone takes, in ns, for each sense to start.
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

/// The delays measured on one phone, named by its `Build.DEVICE`.
pub const Measured = struct {
    device: []const u8,
    delays: Delays,
};

/// The phones measured on (docs/perf.md, "Key press feel"). measured: 2026-12-01.
pub const measured = [_]Measured{
    // LG Velvet (caymanlm), LineageOS, Android 16 (API 36), 60 Hz.
    .{ .device = "caymanlm", .delays = .{ .display = 33 * ns_per_ms, .haptic = 12 * ns_per_ms, .audio = 16 * ns_per_ms } },
};

/// The delays measured on `device` (`Build.DEVICE`); null for a phone never measured, whose
/// senses each start as soon as they are told.
pub fn delaysOf(device: []const u8) ?Delays {
    for (measured) |m| if (std.mem.eql(u8, m.device, device)) return m.delays;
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

/// The plan of a moment on `device`, from values as they cross JNI; null for a phone never
/// measured. `is_framed`: a frame shows it, whose time is `at`; otherwise it is due on a beat
/// whose first is `at`, `repeat_index` repeats in (0 for a click), and takes one `frame_period` of
/// slack.
pub fn planCodes(device: []const u8, is_framed: bool, now: i64, at: i64, repeat_index: i32, frame_period: i64) ?[plan_len]i64 {
    const d = delaysOf(device) orelse return null;
    const p = if (is_framed)
        framed(now, at, d)
    else
        unframed(now, beat(at, @intCast(@max(repeat_index, 0))), frame_period, d);
    return .{ p.onset, p.haptic, p.sound };
}

// ---- Tests ----

const testing = std.testing;
const ms = ns_per_ms;

/// A 60 Hz display's frame period, as Choreographer gives it.
const period_60: i64 = 16_666_667;

test "only a measured phone is aligned; any other starts each sense as it is told" {
    try testing.expect(delaysOf("caymanlm") != null);
    for ([_][]const u8{ "generic", "", "q7q", "CAYMANLM", "caymanlm " }) |device| {
        try testing.expectEqual(@as(?Delays, null), delaysOf(device));
        try testing.expectEqual(@as(?[plan_len]i64, null), planCodes(device, true, 1, 1, 0, period_60));
        try testing.expectEqual(@as(?[plan_len]i64, null), planCodes(device, false, 1, 1, 3, period_60));
    }
}

test "every measured phone is named once and was measured at sane delays" {
    for (measured, 0..) |m, i| {
        for (measured[i + 1 ..]) |other| try testing.expect(!std.mem.eql(u8, m.device, other.device));
        try testing.expect(m.delays.display > 0 and m.delays.display <= 100 * ms);
        try testing.expect(m.delays.haptic >= 0 and m.delays.haptic <= 100 * ms);
        // Past 50 ms the key sounds pause on an output (`KeyGate`): no aligned phone is that slow.
        try testing.expect(m.delays.audio >= 0 and m.delays.audio <= 50 * ms);
    }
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
    // A display that shows a frame 9 ms after its time, a motor slow to start.
    const d: Delays = .{ .display = 9 * ms, .haptic = 25 * ms, .audio = 16 * ms };
    const now: i64 = 500 * ms;
    const p = framed(now, now, d);
    try testing.expectEqual(now + 25 * ms, p.onset);
    try testing.expectEqual(now, p.haptic);
    // Whatever the delays, the sound never starts before the face is seen, and no sense is asked
    // for before the plan is made.
    for ([_]i64{ 0, 5, 9, 20, 40 }) |display_ms| {
        for ([_]i64{ 0, 12, 30 }) |haptic_ms| {
            for ([_]i64{ 0, 16, 45 }) |audio_ms| {
                const dd: Delays = .{ .display = display_ms * ms, .haptic = haptic_ms * ms, .audio = audio_ms * ms };
                const pp = framed(now + 2 * ms, now, dd);
                try testing.expect(pp.sound >= now + dd.display);
                try testing.expect(pp.haptic >= now + 2 * ms);
                try testing.expect(pp.sound >= now + 2 * ms + dd.audio);
                try testing.expectEqual(pp.onset - dd.haptic, pp.haptic);
            }
        }
    }
}

test "a frame planned late, past the moment it is shown: the senses start as soon as both can" {
    const d: Delays = .{ .display = 33 * ms, .haptic = 12 * ms, .audio = 16 * ms };
    const frame: i64 = 2_000 * ms;
    const now = frame + 30 * ms;
    const p = framed(now, frame, d);
    try testing.expectEqual(now + 16 * ms, p.onset);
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
    const velvet = delaysOf("caymanlm").?;
    const press = planCodes("caymanlm", true, 1_001 * ms, 1_000 * ms, 0, period_60).?;
    try testing.expectEqual([plan_len]i64{ 1_000 * ms + velvet.display, 1_000 * ms + velvet.display - velvet.haptic, 1_000 * ms + velvet.display }, press);
    // The third repeat of a hold whose first was at 2 s: on its beat, a frame period of slack.
    const repeat = planCodes("caymanlm", false, 2_121 * ms, 2_000 * ms, 2, period_60).?;
    const due = 2_000 * ms + 2 * repeat_interval_ms * ms;
    try testing.expectEqual(due + velvet.lead() + period_60, repeat[0]);
    try testing.expectEqual(repeat[0] - velvet.haptic, repeat[1]);
    try testing.expectEqual(repeat[0], repeat[2]);
    // A negative index is the first.
    try testing.expectEqual(planCodes("caymanlm", false, 5, 5, 0, period_60), planCodes("caymanlm", false, 5, 5, -4, period_60));
}

test "far times saturate instead of wrapping" {
    const d: Delays = .{ .display = 33 * ms, .haptic = 12 * ms, .audio = 16 * ms };
    const max = std.math.maxInt(i64);
    const p = framed(max - 1, max - 1, d);
    try testing.expectEqual(max, p.onset);
    try testing.expectEqual(max - 12 * ms, p.haptic);
    try testing.expectEqual(max, beat(max - 5, 1000));
    try testing.expectEqual(max, unframed(max - 1, max - 1, period_60, d).onset);
}

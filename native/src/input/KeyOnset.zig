//! When each sense of a key's moment starts (#386, board Unity): the face seen, the vibration felt
//! and the sound heard of one press, or one lift, begin together, at the moment the display shows
//! the first frame with the face moved. The face cannot be drawn any sooner than that frame, so the
//! two faster senses wait for it: the vibration is asked for that much ahead of the moment as the
//! motor takes to start, and the sound is placed so that its first frame is heard at the moment.
//!
//! Each phone is slow in its own way, and the rule takes its delays (`Delays`), measured on it:
//! from a frame's time to the display showing it (for a press, and for a lift, whose frames run
//! on as the face comes back up), from asking for a vibration to the motor moving the phone, and
//! from asking for a sound to the earliest it can be heard. Only a phone measured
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
    /// From a frame's time (the vsync Choreographer starts it at) to the display showing it, for
    /// the frame that draws a press: one frame drawn while the finger lands.
    press_display: i64,
    /// The same for the frame that draws a lift: the first of the face's way back up, a run of
    /// frames that can keep the display one frame further behind.
    lift_display: i64,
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
    // LG Velvet (caymanlm), LineageOS, Android 16 (API 36), 60 Hz. A press is shown two frames
    // after its frame's time (29.3 to 32.6 ms; 1 in 60 misses its deadline and is shown a frame
    // later); a lift two frames after in most runs and three in 17 to 36 % (its first frame
    // misses its deadline: 48.7 to 50.4 ms). Each is taken just past the latest of its usual
    // frames, the lift's at three, so that no sound comes before the face. The vibration's start
    // is its median (13.1 to 13.5 ms); the sound's, its 90th percentile (15.0 ms).
    .{ .device = "caymanlm", .delays = .{ .press_display = 33 * ns_per_ms, .lift_display = 51 * ns_per_ms, .haptic = 13 * ns_per_ms, .audio = 15 * ns_per_ms } },
};

/// The delays measured on `device` (`Build.DEVICE`); null for a phone never measured, whose
/// senses each start as soon as they are told.
pub fn delaysOf(device: []const u8) ?Delays {
    for (measured) |m| if (std.mem.eql(u8, m.device, device)) return m.delays;
    return null;
}

/// The delays of a phone whose key bar draws on a surface of its own (#809): a lift's first
/// frame is then drawn as a press's frame is — one bar-sized frame on the surface's own
/// renderer, measured on the Velvet at the press's 32 to 33 ms — and the run of frames that
/// kept the display a frame further behind (the lift's measured 46 to 51 ms) does not happen.
/// The lift is planned at the press's display time, so its senses start when its face is seen.
pub fn onSurface(d: Delays) Delays {
    return .{ .press_display = d.press_display, .lift_display = d.press_display, .haptic = d.haptic, .audio = d.audio };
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

/// What a frame shows of a key: its press, or its lift (a finger's leaving, a touch taken away).
pub const Shown = enum(u8) {
    /// No frame shows it: a repeat, a click with no finger.
    none = 0,
    press = 1,
    lift = 2,
};

/// A moment a frame shows (`shown`: a press or a lift), planned at `now` in the callback of the
/// frame whose time is `frame`, the first that draws it: the moment the display shows that frame,
/// or, where a sense cannot start that soon, as soon as the slower of the two can.
pub fn framed(now: i64, frame: i64, shown: Shown, d: Delays) Plan {
    const display = if (shown == .lift) d.lift_display else d.press_display;
    return Plan.at(@max(frame +| display, now +| d.lead()), d);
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
/// measured. `bar_surface` says whether the key bar that shows the moment draws on a surface of
/// its own (#809): a lift is then planned at the press's display time. `shown` is a `Shown` code:
/// a press or a lift is shown by a frame whose time is `at`; anything else is due on a beat whose
/// first is `at`, `repeat_index` repeats in (0 for a click), and takes one `frame_period` of slack.
pub fn planCodes(device: []const u8, bar_surface: bool, shown: i32, now: i64, at: i64, repeat_index: i32, frame_period: i64) ?[plan_len]i64 {
    const measured_delays = delaysOf(device) orelse return null;
    const d = if (bar_surface) onSurface(measured_delays) else measured_delays;
    const kind = std.enums.fromInt(Shown, shown) orelse .none;
    const p = if (kind != .none)
        framed(now, at, kind, d)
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
        for ([_]i32{ 0, 1, 2 }) |shown| try testing.expectEqual(@as(?[plan_len]i64, null), planCodes(device, false, shown, 1, 1, 3, period_60));
        for ([_]i32{ 0, 1, 2 }) |shown| try testing.expectEqual(@as(?[plan_len]i64, null), planCodes(device, true, shown, 1, 1, 3, period_60));
    }
}

test "every measured phone is named once and was measured at sane delays" {
    for (measured, 0..) |m, i| {
        for (measured[i + 1 ..]) |other| try testing.expect(!std.mem.eql(u8, m.device, other.device));
        try testing.expect(m.delays.press_display > 0 and m.delays.press_display <= 100 * ms);
        try testing.expect(m.delays.lift_display > 0 and m.delays.lift_display <= 100 * ms);
        try testing.expect(m.delays.haptic >= 0 and m.delays.haptic <= 100 * ms);
        // Past 50 ms the key sounds pause on an output (`KeyGate`): no aligned phone is that slow.
        try testing.expect(m.delays.audio >= 0 and m.delays.audio <= 50 * ms);
    }
}

test "a press and a lift: all three start as the display shows the frame" {
    const d: Delays = .{ .press_display = 30 * ms, .lift_display = 49 * ms, .haptic = 12 * ms, .audio = 16 * ms };
    const frame: i64 = 1_000 * ms;
    const p = framed(frame + 1 * ms, frame, .press, d);
    try testing.expectEqual(frame + 30 * ms, p.onset);
    try testing.expectEqual(p.onset, p.sound);
    try testing.expectEqual(p.onset - 12 * ms, p.haptic);
    const l = framed(frame + 1 * ms, frame, .lift, d);
    try testing.expectEqual(frame + 49 * ms, l.onset);
    try testing.expectEqual(l.onset - 12 * ms, l.haptic);
}

test "a press on a display faster than a sense: the slower sense sets the moment, never before the frame is shown" {
    // A display that shows a frame 9 ms after its time, a motor slow to start.
    const d: Delays = .{ .press_display = 9 * ms, .lift_display = 9 * ms, .haptic = 25 * ms, .audio = 16 * ms };
    const now: i64 = 500 * ms;
    const p = framed(now, now, .press, d);
    try testing.expectEqual(now + 25 * ms, p.onset);
    try testing.expectEqual(now, p.haptic);
    // Whatever the delays, the sound never starts before the face is seen, and no sense is asked
    // for before the plan is made.
    for ([_]i64{ 0, 5, 9, 20, 40 }) |display_ms| {
        for ([_]i64{ 0, 12, 30 }) |haptic_ms| {
            for ([_]i64{ 0, 16, 45 }) |audio_ms| {
                const dd: Delays = .{ .press_display = display_ms * ms, .lift_display = (display_ms + 17) * ms, .haptic = haptic_ms * ms, .audio = audio_ms * ms };
                for ([_]Shown{ .press, .lift }) |shown| {
                    const pp = framed(now + 2 * ms, now, shown, dd);
                    try testing.expect(pp.sound >= now + (if (shown == .lift) dd.lift_display else dd.press_display));
                    try testing.expect(pp.haptic >= now + 2 * ms);
                    try testing.expect(pp.sound >= now + 2 * ms + dd.audio);
                    try testing.expectEqual(pp.onset - dd.haptic, pp.haptic);
                }
            }
        }
    }
}

test "a frame planned late, past the moment it is shown: the senses start as soon as both can" {
    const d: Delays = .{ .press_display = 30 * ms, .lift_display = 49 * ms, .haptic = 12 * ms, .audio = 16 * ms };
    const frame: i64 = 2_000 * ms;
    const now = frame + 30 * ms;
    const p = framed(now, frame, .press, d);
    try testing.expectEqual(now + 16 * ms, p.onset);
}

test "repeats keep one beat, their two senses together, however late each is told" {
    const d: Delays = .{ .press_display = 30 * ms, .lift_display = 49 * ms, .haptic = 12 * ms, .audio = 16 * ms };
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
    const d: Delays = .{ .press_display = 30 * ms, .lift_display = 49 * ms, .haptic = 12 * ms, .audio = 16 * ms };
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
    const press = planCodes("caymanlm", false, @backingInt(Shown.press), 1_001 * ms, 1_000 * ms, 0, period_60).?;
    try testing.expectEqual([plan_len]i64{ 1_000 * ms + velvet.press_display, 1_000 * ms + velvet.press_display - velvet.haptic, 1_000 * ms + velvet.press_display }, press);
    const lift = planCodes("caymanlm", false, @backingInt(Shown.lift), 1_001 * ms, 1_000 * ms, 0, period_60).?;
    try testing.expectEqual(1_000 * ms + velvet.lift_display, lift[0]);
    // The third repeat of a hold whose first was at 2 s: on its beat, a frame period of slack.
    const repeat = planCodes("caymanlm", false, @backingInt(Shown.none), 2_121 * ms, 2_000 * ms, 2, period_60).?;
    const due = 2_000 * ms + 2 * repeat_interval_ms * ms;
    try testing.expectEqual(due + velvet.lead() + period_60, repeat[0]);
    try testing.expectEqual(repeat[0] - velvet.haptic, repeat[1]);
    try testing.expectEqual(repeat[0], repeat[2]);
    // A negative index is the first; a code that is no `Shown` is shown by no frame.
    try testing.expectEqual(planCodes("caymanlm", false, 0, 5, 5, 0, period_60), planCodes("caymanlm", false, 0, 5, 5, -4, period_60));
    try testing.expectEqual(planCodes("caymanlm", false, 0, 5, 5, 0, period_60), planCodes("caymanlm", false, 9, 5, 5, 0, period_60));
    try testing.expectEqual(planCodes("caymanlm", true, 0, 5, 5, 0, period_60), planCodes("caymanlm", true, 0, 5, 5, -4, period_60));
}

test "far times saturate instead of wrapping" {
    const d: Delays = .{ .press_display = 30 * ms, .lift_display = 49 * ms, .haptic = 12 * ms, .audio = 16 * ms };
    const max = std.math.maxInt(i64);
    const p = framed(max - 1, max - 1, .press, d);
    try testing.expectEqual(max, p.onset);
    try testing.expectEqual(max - 12 * ms, p.haptic);
    try testing.expectEqual(max, beat(max - 5, 1000));
    try testing.expectEqual(max, unframed(max - 1, max - 1, period_60, d).onset);
}

test "the Velvet's lift is taken a frame after its press: a lift's first frame there is often a frame late" {
    // docs/perf.md, "Key press feel": no sound before the face outranks a tight spread (#419).
    const velvet = delaysOf("caymanlm").?;
    try testing.expect(velvet.lift_display >= velvet.press_display + 16 * ms);
}

test "on the surface a lift is planned at the press's display time, and a press is as it was" {
    // #809: with the bar on its surface, the Velvet's lift frame is on time at the press's two
    // frames, and the extra frame the in-window bar needs is not taken.
    const velvet = delaysOf("caymanlm").?;
    const frame: i64 = 1_000 * ms;
    const surface_lift = planCodes("caymanlm", true, @backingInt(Shown.lift), frame + 1 * ms, frame, 0, period_60).?;
    try testing.expectEqual(frame + velvet.press_display, surface_lift[0]);
    try testing.expectEqual(surface_lift[0] - velvet.haptic, surface_lift[1]);
    try testing.expectEqual(surface_lift[0], surface_lift[2]);
    // Without the surface, the measured lift's own, later time stands.
    const window_lift = planCodes("caymanlm", false, @backingInt(Shown.lift), frame + 1 * ms, frame, 0, period_60).?;
    try testing.expectEqual(frame + velvet.lift_display, window_lift[0]);
    // A press does not change with the bar's surface, and a repeat keeps its beat.
    for ([_]bool{ false, true }) |surface| {
        const press = planCodes("caymanlm", surface, @backingInt(Shown.press), frame + 1 * ms, frame, 0, period_60).?;
        try testing.expectEqual(frame + velvet.press_display, press[0]);
        const repeat = planCodes("caymanlm", surface, @backingInt(Shown.none), frame + 7 * ms, frame, 1, period_60).?;
        try testing.expectEqual(frame + repeat_interval_ms * ms + velvet.lead() + period_60, repeat[0]);
    }
}

test "every measured phone draws its lift as fast as its press on a surface of its own" {
    // The surface rule takes a lift's display time from the press's, on every phone, so that a
    // surface bar nowhere plans a sound or a feel past the face's own frame.
    for (measured) |m| try testing.expectEqual(m.delays.press_display, onSurface(m.delays).lift_display);
    const d: Delays = .{ .press_display = 31 * ms, .lift_display = 48 * ms, .haptic = 13 * ms, .audio = 15 * ms };
    const surfaced = onSurface(d);
    try testing.expectEqual(d.press_display, surfaced.press_display);
    try testing.expectEqual(d.haptic, surfaced.haptic);
    try testing.expectEqual(d.audio, surfaced.audio);
}

test "a slack below zero is none: a repeat never comes before its beat's own lead" {
    const d: Delays = .{ .press_display = 30 * ms, .lift_display = 49 * ms, .haptic = 12 * ms, .audio = 16 * ms };
    const due: i64 = 3_000 * ms;
    try testing.expectEqual(unframed(due, due, 0, d), unframed(due, due, -10 * ms, d));
}

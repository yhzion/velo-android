//! Horizontal wrist shake detection for flipping the Dynamic rail (#301), from screen-aligned
//! linear acceleration samples. Pure state machine and signal helpers, with no I/O, no clock
//! and no global state: the caller feeds timestamped samples and acts when `Detector.offer`
//! returns true.
//!
//! A peak is a run of dominant horizontal samples of one sign (`|ax|` at least
//! `Config.threshold` and at least `Config.dominance_ratio` times each of `|ay|` and `|az|`). A
//! shake completes on its third peak, the signs alternating (+, -, + or -, +, -), each peak
//! within `Config.reversal_window_ns` of the one before. After a trigger the detector stays quiet
//! for `Config.cooldown_ns`, and longer while the shake goes on: the quiet ends only once `|ax|`
//! has stayed below the threshold for `Config.settle_ns`, so a shake kept up flips the rail once.
//! Devices without `TYPE_LINEAR_ACCELERATION` pass raw `TYPE_ACCELEROMETER` samples through
//! `GravityFilter` first, and rotate device axes into screen axes with `toScreen`.
const std = @import("std");

/// Tuning thresholds and time windows for `Detector`. #301 gives the windows; the acceleration
/// figures below are assumptions, not measurements, and are to be tuned on a device.
pub const Config = struct {
    /// Minimum `|ax|` in m/s² for a horizontal peak: about 1 g of linear acceleration. Assumed,
    /// not measured: ordinary hand motion and transit vibration taken to stay near 2–6 m/s², and
    /// a deliberate wrist flick to reach 12–25 m/s².
    threshold: f32 = 10.0,
    /// Minimum ratio of `|ax|` to each of `|ay|` and `|az|` for a sample to count as horizontal.
    /// derived: atan(1 / 1.5) = 33.7°, so the acceleration stays within ~34° of the screen's X
    /// axis. That this accepts natural wrist tilt and rejects diagonal motion, walking bumps and
    /// Z-axis taps is an assumption.
    dominance_ratio: f32 = 1.5,
    /// Maximum time in ns from the last sample of one peak to the first of the next. derived:
    /// #301 specifies ~350–400 ms. Assumed: a quick wrist flick reverses within ~150–300 ms.
    reversal_window_ns: i64 = 400 * std.time.ns_per_ms,
    /// Shortest quiet in ns after a trigger, during which no sample can start or complete another
    /// shake. derived: #301 specifies ~700–800 ms, so the wrist's follow-through does not flip the
    /// rail back.
    cooldown_ns: i64 = 750 * std.time.ns_per_ms,
    /// How long in ns `|ax|` must stay below `threshold` before the quiet after a trigger can
    /// end: each sample of the quiet that reaches it, dominant or not, moves the end to its own
    /// time plus this. derived: equal to `reversal_window_ns`, the longest still gap `offer`
    /// allows inside one shake, so a gap that ends the quiet is one that would also end a shake.
    /// The #309 review proposed 300–400 ms; the long end keeps a slow 2 Hz shake, whose peaks
    /// come every 250 ms, well inside it.
    settle_ns: i64 = 400 * std.time.ns_per_ms,
};

/// Alternating peaks a shake needs. derived: any move from rest to rest has an acceleration
/// peak where it starts and an opposite one where it stops, so moving the phone once to one side
/// (handing it to the other hand, putting it down) also shows two. Only going out and coming back
/// shows a third: the middle peak is the stop at the far end. The cost is about half a swing:
/// a 3 Hz shake is felt ~170 ms later than on its second peak.
const shake_peaks = 3;

/// State machine that detects a horizontal back-and-forth wrist shake from screen-aligned linear
/// acceleration samples in m/s².
pub const Detector = struct {
    config: Config = .{},
    /// Sign of the latest peak of the shake under way: 1 for +X, -1 for -X.
    sign: i8 = 0,
    /// Alternating peaks of the shake under way, 0 when none is.
    peaks: u8 = 0,
    /// Timestamp in ns of the latest dominant sample of the latest peak.
    peak_at_ns: i64 = 0,
    /// Timestamp in ns of the latest sample offered, or null before the first.
    latest_ns: ?i64 = null,
    /// Timestamp in ns the quiet after the last trigger lasts until, or null when not quiet.
    quiet_until_ns: ?i64 = null,

    /// Consumes one screen-aligned linear acceleration sample (`ax`, `ay`, `az` in m/s²) taken
    /// at `t_ns` ns, and returns true if this sample completes a horizontal shake.
    ///
    /// A sample with a NaN or infinite value, or stamped before the latest one, is dropped and
    /// changes nothing. Android stamps a sensor's samples in increasing order, so one that goes
    /// back is out of place, and the motion around it is judged as if it never came.
    pub fn offer(self: *Detector, ax: f32, ay: f32, az: f32, t_ns: i64) bool {
        if (!std.math.isFinite(ax) or !std.math.isFinite(ay) or !std.math.isFinite(az)) return false;
        if (self.latest_ns) |latest| {
            if (t_ns < latest) return false;
        }
        self.latest_ns = t_ns;

        const abs_x = @abs(ax);
        if (self.quiet_until_ns) |until| {
            if (t_ns < until) {
                // The shake goes on: the quiet lasts until it has been still for settle_ns.
                if (abs_x >= self.config.threshold) {
                    self.quiet_until_ns = @max(until, t_ns +| self.config.settle_ns);
                }
                return false;
            }
            self.quiet_until_ns = null;
        }

        if (self.peaks != 0 and t_ns -| self.peak_at_ns > self.config.reversal_window_ns) {
            self.peaks = 0;
        }
        const horizontal = abs_x > 0.0 and
            abs_x >= self.config.threshold and
            abs_x >= @abs(ay) * self.config.dominance_ratio and
            abs_x >= @abs(az) * self.config.dominance_ratio;
        if (!horizontal) return false;

        const sign: i8 = if (ax > 0.0) 1 else -1;
        // The window is measured from the latest sample of the peak, so a long peak keeps it.
        if (self.peaks != 0 and sign == self.sign) {
            self.peak_at_ns = t_ns;
            return false;
        }
        self.sign = sign;
        self.peaks += 1;
        self.peak_at_ns = t_ns;
        if (self.peaks < shake_peaks) return false;

        self.peaks = 0;
        self.quiet_until_ns = t_ns +| self.config.cooldown_ns;
        return true;
    }

    /// Clears any shake under way, the quiet and the latest time so the detector starts fresh.
    pub fn reset(self: *Detector) void {
        self.* = .{ .config = self.config };
    }
};

/// First-order high-pass filter that strips static gravity from raw `TYPE_ACCELEROMETER` samples
/// on devices without `TYPE_LINEAR_ACCELERATION` (#301).
///
/// The gravity estimate is seeded from the first sample so a resting device reads zero immediately
/// in any orientation, then tracks slow orientation changes using `exp(-dt / tau_ns)` so its
/// cutoff stays invariant across different sampling intervals.
pub const GravityFilter = struct {
    /// Low-pass time constant in ns for the gravity estimate. Assumed 300 ms: quick enough to
    /// follow the phone being turned, slow enough to leave a shake. Computed from it: a ~0.53 Hz
    /// cutoff (`alpha = exp(-20 / 300) ≈ 0.94` at 50 Hz), and, for samples 20 ms apart, the first
    /// half-cycle of a shake that starts from rest keeps 79–86% of its peak at 2.5–4 Hz (0.79 at
    /// 2.5 Hz, 0.82 at 3 Hz, 0.86 at 4 Hz).
    tau_ns: i64 = 300 * std.time.ns_per_ms,
    initialized: bool = false,
    gravity: [3]f32 = .{ 0, 0, 0 },
    last_t_ns: i64 = 0,

    /// Removes the estimated gravity vector from one raw accelerometer sample in m/s² taken at
    /// `t_ns` ns, returning linear acceleration `{ ax, ay, az }`.
    pub fn apply(self: *GravityFilter, ax: f32, ay: f32, az: f32, t_ns: i64) [3]f32 {
        if (!std.math.isFinite(ax) or !std.math.isFinite(ay) or !std.math.isFinite(az)) {
            return .{ 0, 0, 0 };
        }
        if (!self.initialized) {
            self.gravity = .{ ax, ay, az };
            self.last_t_ns = t_ns;
            self.initialized = true;
            return .{ 0, 0, 0 };
        }
        if (t_ns <= self.last_t_ns) {
            return .{ ax - self.gravity[0], ay - self.gravity[1], az - self.gravity[2] };
        }
        const dt_ns = t_ns -| self.last_t_ns;
        self.last_t_ns = t_ns;
        const alpha: f32 = if (self.tau_ns <= 0) 0.0 else blk: {
            const dt: f64 = @floatFromInt(dt_ns);
            const tau: f64 = @floatFromInt(self.tau_ns);
            break :blk @floatCast(@exp(-dt / tau));
        };
        const take: f32 = 1.0 - alpha;
        self.gravity[0] = alpha * self.gravity[0] + take * ax;
        self.gravity[1] = alpha * self.gravity[1] + take * ay;
        self.gravity[2] = alpha * self.gravity[2] + take * az;
        return .{ ax - self.gravity[0], ay - self.gravity[1], az - self.gravity[2] };
    }

    /// Clears the gravity estimate so the next sample seeds it again.
    pub fn reset(self: *GravityFilter) void {
        self.initialized = false;
        self.gravity = .{ 0, 0, 0 };
        self.last_t_ns = 0;
    }
};

/// Rotates a device-frame sensor pair `(x, y)` into screen-aligned axes `{ screen_x, screen_y }`
/// for Android `Display.getRotation()` values: 0 (0°), 1 (90°), 2 (180°) and 3 (270°).
pub fn toScreen(rotation: u2, x: f32, y: f32) [2]f32 {
    return switch (rotation) {
        0 => .{ x, y },
        1 => .{ -y, x },
        2 => .{ -x, -y },
        3 => .{ y, -x },
    };
}

const test_step_ns: i64 = 20 * std.time.ns_per_ms;
const test_ms: i64 = std.time.ns_per_ms;
const test_gravity: f32 = 9.81;

/// One out-and-back flick along the screen's X axis in 240 ms, as samples 20 ms apart. From rest
/// the phone goes out about 4 cm and comes back (`x = A(1 - cos ωt) / ω²`, so `a = A cos ωt`):
/// the acceleration peaks at `amplitude` as it sets off, at `-amplitude` as it turns at the far
/// end, and at `amplitude` again as it stops where it began (the other way round when negative).
fn testFlick(amplitude: f32) [12]f32 {
    var out: [12]f32 = undefined;
    for (&out, 0..) |*slot, i| {
        const phase = 2.0 * std.math.pi * (@as(f64, @floatFromInt(i)) + 0.5) / 12.0;
        slot.* = amplitude * @as(f32, @floatCast(@cos(phase)));
    }
    return out;
}

/// A motion of the phone along the screen's X axis from rest, as acceleration in m/s².
const TestMotion = union(enum) {
    /// Side to side, kept up for `seconds` from `start_s`, then still: the phone swings out and
    /// back at `hz`, `amplitude` at the ends of each swing (`a = A cos ωt`, as in `testFlick`).
    /// 14 m/s² at 3 Hz swings about 8 cm.
    shake: struct { start_s: f64 = 0, seconds: f64, hz: f64 = 3.0, amplitude: f64 = 14.0 },
    /// Once to one side and stopped: `distance_m` (negative for -X) in `seconds` from `start_s`,
    /// rest to rest (`a = 2πD / T² · sin(2πt / T)`). The phone does not come back, but the
    /// acceleration still peaks each way: as it sets off and as it stops. 15 cm in 250 ms peaks
    /// at about 15 m/s².
    move: struct { start_s: f64 = 0, seconds: f64, distance_m: f64 },

    fn at(motion: TestMotion, t_s: f64) f64 {
        switch (motion) {
            .shake => |s| {
                const t = t_s - s.start_s;
                if (t < 0 or t > s.seconds) return 0;
                return s.amplitude * @cos(2.0 * std.math.pi * s.hz * t);
            },
            .move => |m| {
                const t = t_s - m.start_s;
                if (t < 0 or t > m.seconds) return 0;
                return 2.0 * std.math.pi * m.distance_m / (m.seconds * m.seconds) * @sin(2.0 * std.math.pi * t / m.seconds);
            },
        }
    }
};

/// What a fresh detector felt of `motions`, added together and sampled every 20 ms from 0 to
/// `end_ms`: how many shakes, when the first and the last, and the largest `|ax|` it was given.
const TestRun = struct { count: usize = 0, first_ms: ?i64 = null, last_ms: ?i64 = null, peak: f32 = 0 };

fn testRun(motions: []const TestMotion, end_ms: i64) TestRun {
    var detector: Detector = .{};
    var run: TestRun = .{};
    var t_ms: i64 = 0;
    while (t_ms <= end_ms) : (t_ms += 20) {
        const t_s = @as(f64, @floatFromInt(t_ms)) / 1000.0;
        var a: f64 = 0;
        for (motions) |m| a += m.at(t_s);
        const ax: f32 = @floatCast(a);
        run.peak = @max(run.peak, @abs(ax));
        if (detector.offer(ax, 0.0, 0.0, t_ms * test_ms)) {
            run.count += 1;
            if (run.first_ms == null) run.first_ms = t_ms;
            run.last_ms = t_ms;
        }
    }
    return run;
}

test "triggers once on one out-and-back flick, either way first, on its third peak" {
    var detector: Detector = .{};
    var felt: [12]bool = @splat(false);
    var t_ns: i64 = 0;

    // Out along +X and back, with mild off-axis wrist tilt.
    for (testFlick(14.0), &felt) |ax, *f| {
        f.* = detector.offer(ax, 2.0, 1.5, t_ns);
        t_ns += test_step_ns;
    }
    // Felt on the last sample: the stop back where it began is the third peak.
    var expected: [12]bool = @splat(false);
    expected[11] = true;
    try std.testing.expectEqual(expected, felt);

    // Out along -X and back triggers once after reset.
    detector.reset();
    var triggers: usize = 0;
    for (testFlick(-14.0)) |ax| {
        if (detector.offer(ax, -2.0, 1.0, t_ns)) triggers += 1;
        t_ns += test_step_ns;
    }
    try std.testing.expectEqual(@as(usize, 1), triggers);
}

test "a move out and back is a shake; a move to one side and stop is not" {
    // Out and back 10 cm in 400 ms: peaks of ~12 m/s² at 0, 200 and 400 ms.
    const out_back = testRun(&.{.{ .shake = .{ .seconds = 0.4, .hz = 2.5, .amplitude = 0.05 * std.math.pow(f64, 2.0 * std.math.pi * 2.5, 2) } }}, 1500);
    try std.testing.expectEqual(@as(usize, 1), out_back.count);

    // 15 cm to one side in 250 ms and stopped, either way: peaks of ~15 m/s², well over the
    // threshold, but only two of them.
    for ([_]f64{ 0.15, -0.15 }) |d| {
        const one_way = testRun(&.{.{ .move = .{ .seconds = 0.25, .distance_m = d } }}, 1500);
        try std.testing.expect(one_way.peak > 15.0);
        try std.testing.expectEqual(@as(usize, 0), one_way.count);
    }

    // Moved back a second later: two moves, each with its two peaks, too far apart to be one.
    const there_and_later_back = testRun(&.{
        .{ .move = .{ .seconds = 0.25, .distance_m = 0.15 } },
        .{ .move = .{ .start_s = 1.0, .seconds = 0.25, .distance_m = -0.15 } },
    }, 2500);
    try std.testing.expectEqual(@as(usize, 0), there_and_later_back.count);

    // Moved straight back: out and back, so a shake.
    const there_and_back = testRun(&.{
        .{ .move = .{ .seconds = 0.25, .distance_m = 0.15 } },
        .{ .move = .{ .start_s = 0.26, .seconds = 0.25, .distance_m = -0.15 } },
    }, 1500);
    try std.testing.expectEqual(@as(usize, 1), there_and_back.count);
}

test "rejects vertical Y-axis walking oscillation and Z-axis taps" {
    var detector: Detector = .{};
    var t_ns: i64 = 0;

    // Two seconds of 2 Hz Y-axis walking oscillation (14 m/s²) with small lateral sway.
    for (0..100) |i| {
        const phase = 2.0 * std.math.pi * 2.0 * @as(f64, @floatFromInt(i * 20)) / 1000.0;
        const ay: f32 = 14.0 * @as(f32, @floatCast(@sin(phase)));
        const ax: f32 = 3.0 * @as(f32, @floatCast(@sin(phase)));
        try std.testing.expect(!detector.offer(ax, ay, 1.0, t_ns));
        t_ns += test_step_ns;
    }

    // Sharp back-and-forth Z-axis taps with slight X bleed.
    for (testFlick(16.0)) |az| {
        try std.testing.expect(!detector.offer(2.5, 1.0, az, t_ns));
        t_ns += test_step_ns;
    }

    // Diagonal out-and-back (|ax| == |ay|) fails horizontal dominance.
    for (testFlick(14.0)) |a| {
        try std.testing.expect(!detector.offer(a, a, 0.0, t_ns));
        t_ns += test_step_ns;
    }
}

test "rejects single bumps, peaks too far apart, and sub-threshold motion" {
    var detector: Detector = .{};
    var t_ns: i64 = 0;

    // Single horizontal knock with no opposing peak.
    for ([_]f32{ 4.0, 12.0, 15.0, 11.0, 5.0, 1.0, -2.0, 0.0, 0.0 }) |ax| {
        try std.testing.expect(!detector.offer(ax, 0.0, 0.0, t_ns));
        t_ns += test_step_ns;
    }

    // A third peak 420 ms after the second, past the 400 ms reversal window, starts a new shake.
    detector.reset();
    const start_ns: i64 = 1000 * test_ms;
    try std.testing.expect(!detector.offer(13.0, 0.0, 0.0, start_ns));
    try std.testing.expect(!detector.offer(-13.0, 0.0, 0.0, start_ns + 200 * test_ms));
    var wait_ms: i64 = 220;
    while (wait_ms < 620) : (wait_ms += 20) {
        try std.testing.expect(!detector.offer(0.0, 0.0, 0.0, start_ns + wait_ms * test_ms));
    }
    try std.testing.expect(!detector.offer(13.0, 0.0, 0.0, start_ns + 620 * test_ms));

    // Exactly 400 ms after the second it is still the same shake.
    detector.reset();
    const edge_ns: i64 = 3000 * test_ms;
    try std.testing.expect(!detector.offer(13.0, 0.0, 0.0, edge_ns));
    try std.testing.expect(!detector.offer(-13.0, 0.0, 0.0, edge_ns + 200 * test_ms));
    try std.testing.expect(detector.offer(13.0, 0.0, 0.0, edge_ns + 600 * test_ms));

    // Full out-and-back flick staying below the 10 m/s² threshold.
    detector.reset();
    t_ns = 5000 * test_ms;
    for (testFlick(9.5)) |ax| {
        try std.testing.expect(!detector.offer(ax, 0.0, 0.0, t_ns));
        t_ns += test_step_ns;
    }
}

test "measures the reversal window from the last sample of a peak" {
    // A long push along +X, dominant from 0 to 300 ms. The next peak comes 380 ms after the
    // push's last sample and 680 ms after its first: still within the window, so one shake.
    var detector: Detector = .{};
    var t_ms: i64 = 0;
    while (t_ms <= 300) : (t_ms += 20) try std.testing.expect(!detector.offer(12.0, 0.0, 0.0, t_ms * test_ms));
    while (t_ms < 680) : (t_ms += 20) try std.testing.expect(!detector.offer(0.0, 0.0, 0.0, t_ms * test_ms));
    try std.testing.expect(!detector.offer(-12.0, 0.0, 0.0, 680 * test_ms));
    try std.testing.expect(detector.offer(12.0, 0.0, 0.0, 800 * test_ms));
}

test "a shake kept up for 0.5 to 2 s moves the rail once" {
    // The #309 review's waveforms: 14 m/s² at 3 Hz, kept up for each time below, then still.
    for ([_]f64{ 0.5, 0.75, 1.0, 1.25, 1.5, 2.0 }) |seconds| {
        const run = testRun(&.{.{ .shake = .{ .seconds = seconds } }}, 4000);
        try std.testing.expectEqual(@as(usize, 1), run.count);
        // Felt on the third peak, in the first half second.
        try std.testing.expect(run.first_ms.? < 500);
    }
}

test "after a still pause, a fresh shake moves the rail again" {
    // Kept up for 2 s, still for 500 ms (longer than settle_ns), then shaken again: felt twice.
    const again = testRun(&.{
        .{ .shake = .{ .seconds = 2.0 } },
        .{ .shake = .{ .start_s = 2.5, .seconds = 0.5 } },
    }, 4000);
    try std.testing.expectEqual(@as(usize, 2), again.count);
    try std.testing.expect(again.last_ms.? > 2500);

    // Still for 300 ms only, shorter than settle_ns: to the detector the same shake goes on.
    const paused = testRun(&.{
        .{ .shake = .{ .seconds = 2.0 } },
        .{ .shake = .{ .start_s = 2.3, .seconds = 1.0 } },
    }, 4000);
    try std.testing.expectEqual(@as(usize, 1), paused.count);
}

test "stays quiet for cooldown_ns after a trigger; all three peaks of the next come after it" {
    var detector: Detector = .{};
    var t_ns: i64 = 0;
    var felt_ns: ?i64 = null;
    for (testFlick(14.0)) |ax| {
        if (detector.offer(ax, 0.0, 0.0, t_ns)) felt_ns = t_ns;
        t_ns += test_step_ns;
    }
    const felt = felt_ns orelse return error.TestExpectedTrigger;

    // Still past settle_ns, then a second flick 500 ms after the first was felt: inside
    // cooldown_ns, so it is not felt.
    while (t_ns < felt + 500 * test_ms) : (t_ns += test_step_ns) {
        try std.testing.expect(!detector.offer(0.0, 0.0, 0.0, t_ns));
    }
    var last_loud_ns: i64 = 0;
    for (testFlick(14.0)) |ax| {
        try std.testing.expect(!detector.offer(ax, 0.0, 0.0, t_ns));
        if (@abs(ax) >= detector.config.threshold) last_loud_ns = t_ns;
        t_ns += test_step_ns;
    }

    // Its loud samples moved the end of the quiet to settle_ns after the last of them.
    while (t_ns < last_loud_ns + detector.config.settle_ns) : (t_ns += test_step_ns) {
        try std.testing.expect(!detector.offer(0.0, 0.0, 0.0, t_ns));
    }
    // Two peaks after the quiet are not yet a shake; the third completes it.
    try std.testing.expect(!detector.offer(14.0, 0.0, 0.0, t_ns));
    try std.testing.expect(!detector.offer(-14.0, 0.0, 0.0, t_ns + 100 * test_ms));
    try std.testing.expect(detector.offer(14.0, 0.0, 0.0, t_ns + 200 * test_ms));
}

test "drops NaN and infinite samples without breaking or starting a shake" {
    const nan = std.math.nan(f32);
    const inf = std.math.inf(f32);
    const bad = [_][3]f32{ .{ nan, 0, 0 }, .{ inf, 0, 0 }, .{ 0, -inf, 0 }, .{ 12, 0, nan } };

    // A bad sample 10 ms after each sample of a flick: the flick is still felt once.
    var detector: Detector = .{};
    var triggers: usize = 0;
    var t_ns: i64 = 0;
    for (testFlick(14.0), 0..) |ax, i| {
        if (detector.offer(ax, 0.0, 0.0, t_ns)) triggers += 1;
        const b = bad[i % bad.len];
        try std.testing.expect(!detector.offer(b[0], b[1], b[2], t_ns + 10 * test_ms));
        t_ns += test_step_ns;
    }
    try std.testing.expectEqual(@as(usize, 1), triggers);

    // An infinite X is no peak: had it been one, the next two would complete a shake.
    detector.reset();
    const t0: i64 = 5000 * test_ms;
    try std.testing.expect(!detector.offer(inf, 0.0, 0.0, t0));
    try std.testing.expect(!detector.offer(-12.0, 0.0, 0.0, t0 + 100 * test_ms));
    try std.testing.expect(!detector.offer(12.0, 0.0, 0.0, t0 + 200 * test_ms));
    try std.testing.expect(detector.offer(-12.0, 0.0, 0.0, t0 + 300 * test_ms));
}

test "drops a sample stamped before the latest one" {
    // After the flick's second peak, a +X peak stamped 60 ms back: taken, it would be the third
    // peak and complete the shake early. Dropped, the flick is felt on its own third peak.
    var detector: Detector = .{};
    var felt: [12]bool = @splat(false);
    var t_ns: i64 = 1000 * test_ms;
    for (testFlick(14.0), &felt, 0..) |ax, *f, i| {
        f.* = detector.offer(ax, 0.0, 0.0, t_ns);
        if (i == 6) try std.testing.expect(!detector.offer(14.0, 0.0, 0.0, t_ns - 60 * test_ms));
        t_ns += test_step_ns;
    }
    var expected: [12]bool = @splat(false);
    expected[11] = true;
    try std.testing.expectEqual(expected, felt);

    // Still until 3 s, then a whole shake stamped a second back: none of it is felt.
    while (t_ns <= 3000 * test_ms) : (t_ns += test_step_ns) {
        try std.testing.expect(!detector.offer(0.0, 0.0, 0.0, t_ns));
    }
    for ([_]f32{ 14.0, -14.0, 14.0 }, 0..) |ax, i| {
        try std.testing.expect(!detector.offer(ax, 0.0, 0.0, (2000 + @as(i64, @intCast(i)) * 100) * test_ms));
    }
    // Time going on from the latest sample, a shake is felt as ever.
    try std.testing.expect(!detector.offer(14.0, 0.0, 0.0, 3100 * test_ms));
    try std.testing.expect(!detector.offer(-14.0, 0.0, 0.0, 3200 * test_ms));
    try std.testing.expect(detector.offer(14.0, 0.0, 0.0, 3300 * test_ms));
}

test "gravity filter removes static gravity in portrait and landscape" {
    // Portrait resting: gravity along +Y.
    var portrait: GravityFilter = .{};
    var t_ns: i64 = 0;
    for (0..25) |_| {
        const lin = portrait.apply(0.0, test_gravity, 0.0, t_ns);
        try std.testing.expectApproxEqAbs(@as(f32, 0.0), lin[0], 0.01);
        try std.testing.expectApproxEqAbs(@as(f32, 0.0), lin[1], 0.01);
        try std.testing.expectApproxEqAbs(@as(f32, 0.0), lin[2], 0.01);
        t_ns += test_step_ns;
    }

    // Landscape resting: gravity along +X.
    var landscape: GravityFilter = .{};
    t_ns = 0;
    for (0..25) |_| {
        const lin = landscape.apply(test_gravity, 0.0, 0.0, t_ns);
        try std.testing.expectApproxEqAbs(@as(f32, 0.0), lin[0], 0.01);
        try std.testing.expectApproxEqAbs(@as(f32, 0.0), lin[1], 0.01);
        try std.testing.expectApproxEqAbs(@as(f32, 0.0), lin[2], 0.01);
        t_ns += test_step_ns;
    }

    // Rotating from portrait to landscape settles back near zero without triggering a shake.
    var detector: Detector = .{};
    var last: [3]f32 = .{ 0, 0, 0 };
    t_ns = 25 * test_step_ns;
    for (0..85) |_| {
        last = portrait.apply(-test_gravity, 0.0, 0.0, t_ns);
        try std.testing.expect(!detector.offer(last[0], last[1], last[2], t_ns));
        t_ns += test_step_ns;
    }
    try std.testing.expect(@abs(last[0]) < 0.05);
    try std.testing.expect(@abs(last[1]) < 0.05);
    try std.testing.expect(@abs(last[2]) < 0.05);

    // Time-constant scaling matches across different sample intervals (10 ms vs 40 ms).
    var fast: GravityFilter = .{};
    var slow: GravityFilter = .{};
    _ = fast.apply(0.0, test_gravity, 0.0, 0);
    _ = slow.apply(0.0, test_gravity, 0.0, 0);
    var fast_out: [3]f32 = .{ 0, 0, 0 };
    for (1..25) |i| {
        fast_out = fast.apply(test_gravity, 0.0, 0.0, @as(i64, @intCast(i)) * 10 * std.time.ns_per_ms);
    }
    var slow_out: [3]f32 = .{ 0, 0, 0 };
    for (1..7) |i| {
        slow_out = slow.apply(test_gravity, 0.0, 0.0, @as(i64, @intCast(i)) * 40 * std.time.ns_per_ms);
    }
    try std.testing.expectApproxEqAbs(fast_out[0], slow_out[0], 0.01);
    try std.testing.expectApproxEqAbs(fast_out[1], slow_out[1], 0.01);

    // An out-and-back flick on top of static gravity triggers in both portrait and landscape.
    for ([_][2]f32{ .{ 0.0, test_gravity }, .{ test_gravity, 0.0 } }) |g| {
        var filter: GravityFilter = .{};
        var d: Detector = .{};
        var sample_ns: i64 = 0;
        for (0..5) |_| {
            const lin = filter.apply(g[0], g[1], 0.0, sample_ns);
            try std.testing.expect(!d.offer(lin[0], lin[1], lin[2], sample_ns));
            sample_ns += test_step_ns;
        }
        var triggers: usize = 0;
        for (testFlick(14.0)) |shake_x| {
            const lin = filter.apply(g[0] + shake_x, g[1], 0.0, sample_ns);
            if (d.offer(lin[0], lin[1], lin[2], sample_ns)) triggers += 1;
            sample_ns += test_step_ns;
        }
        try std.testing.expectEqual(@as(usize, 1), triggers);
    }
}

test "toScreen maps device sensor axes to screen axes for all four rotations" {
    try std.testing.expectEqual([2]f32{ 3.0, 5.0 }, toScreen(0, 3.0, 5.0));
    try std.testing.expectEqual([2]f32{ -5.0, 3.0 }, toScreen(1, 3.0, 5.0));
    try std.testing.expectEqual([2]f32{ -3.0, -5.0 }, toScreen(2, 3.0, 5.0));
    try std.testing.expectEqual([2]f32{ 5.0, -3.0 }, toScreen(3, 3.0, 5.0));

    // In every orientation, static gravity maps to screen +Y and a screen-horizontal flick
    // passes through GravityFilter and triggers Detector once.
    const Cases = struct { rotation: u2, gx: f32, gy: f32, sx_dir: [2]f32 };
    for ([_]Cases{
        .{ .rotation = 0, .gx = 0.0, .gy = test_gravity, .sx_dir = .{ 1.0, 0.0 } },
        .{ .rotation = 1, .gx = test_gravity, .gy = 0.0, .sx_dir = .{ 0.0, -1.0 } },
        .{ .rotation = 2, .gx = 0.0, .gy = -test_gravity, .sx_dir = .{ -1.0, 0.0 } },
        .{ .rotation = 3, .gx = -test_gravity, .gy = 0.0, .sx_dir = .{ 0.0, 1.0 } },
    }) |case| {
        const rest_screen = toScreen(case.rotation, case.gx, case.gy);
        try std.testing.expectApproxEqAbs(@as(f32, 0.0), rest_screen[0], 1e-5);
        try std.testing.expectApproxEqAbs(test_gravity, rest_screen[1], 1e-5);

        var filter: GravityFilter = .{};
        var detector: Detector = .{};
        var t_ns: i64 = 0;
        for (0..5) |_| {
            const s = toScreen(case.rotation, case.gx, case.gy);
            const lin = filter.apply(s[0], s[1], 0.0, t_ns);
            try std.testing.expect(!detector.offer(lin[0], lin[1], lin[2], t_ns));
            t_ns += test_step_ns;
        }
        var triggers: usize = 0;
        for (testFlick(14.0)) |a| {
            const dev_x = case.gx + a * case.sx_dir[0];
            const dev_y = case.gy + a * case.sx_dir[1];
            const s = toScreen(case.rotation, dev_x, dev_y);
            const lin = filter.apply(s[0], s[1], 0.0, t_ns);
            if (detector.offer(lin[0], lin[1], lin[2], t_ns)) triggers += 1;
            t_ns += test_step_ns;
        }
        try std.testing.expectEqual(@as(usize, 1), triggers);
    }
}

test "gravity filter: NaN and infinite samples read zero and leave the estimate alone" {
    const nan = std.math.nan(f32);
    const inf = std.math.inf(f32);
    var filter: GravityFilter = .{};
    _ = filter.apply(0.0, test_gravity, 0.0, 0);
    var t_ns: i64 = test_step_ns;
    for ([_][3]f32{ .{ nan, 0, 0 }, .{ 0, inf, 0 }, .{ 0, 0, -inf } }) |b| {
        try std.testing.expectEqual([3]f32{ 0, 0, 0 }, filter.apply(b[0], b[1], b[2], t_ns));
        t_ns += test_step_ns;
    }
    // Resting again reads zero: the estimate and its time were not touched.
    const rest = filter.apply(0.0, test_gravity, 0.0, t_ns);
    for (rest) |v| try std.testing.expectApproxEqAbs(@as(f32, 0.0), v, 1e-5);

    // A bad first sample does not seed the estimate: the first good one does.
    var fresh: GravityFilter = .{};
    try std.testing.expectEqual([3]f32{ 0, 0, 0 }, fresh.apply(nan, test_gravity, 0.0, 0));
    try std.testing.expectEqual([3]f32{ 0, 0, 0 }, fresh.apply(0.0, test_gravity, 0.0, test_step_ns));
    const next = fresh.apply(0.0, test_gravity, 0.0, 2 * test_step_ns);
    for (next) |v| try std.testing.expectApproxEqAbs(@as(f32, 0.0), v, 1e-5);
}

test "gravity filter: uneven intervals and a long gap follow the time constant" {
    // The phone turned from portrait to landscape at once. The estimate closes in on the new
    // gravity by exp(-elapsed / tau) whatever the intervals, so uneven ones end where even do.
    const uneven_ms = [_]i64{ 5, 35, 10, 50, 20, 80, 15, 25 }; // 240 ms in all
    var uneven: GravityFilter = .{};
    _ = uneven.apply(0.0, test_gravity, 0.0, 0);
    var t_ns: i64 = 0;
    var uneven_out: [3]f32 = .{ 0, 0, 0 };
    for (uneven_ms) |dt| {
        t_ns += dt * test_ms;
        uneven_out = uneven.apply(test_gravity, 0.0, 0.0, t_ns);
    }
    var even: GravityFilter = .{};
    _ = even.apply(0.0, test_gravity, 0.0, 0);
    var even_out: [3]f32 = .{ 0, 0, 0 };
    for (1..13) |i| even_out = even.apply(test_gravity, 0.0, 0.0, @as(i64, @intCast(i)) * test_step_ns);
    const left: f32 = test_gravity * @as(f32, @floatCast(@exp(-240.0 / 300.0)));
    try std.testing.expectApproxEqAbs(left, uneven_out[0], 1e-3);
    try std.testing.expectApproxEqAbs(-left, uneven_out[1], 1e-3);
    try std.testing.expectApproxEqAbs(even_out[0], uneven_out[0], 1e-3);
    try std.testing.expectApproxEqAbs(even_out[1], uneven_out[1], 1e-3);

    // A long gap, as when a batch comes late: 5 s on, the estimate has the new gravity, so the
    // first sample after the gap reads near zero instead of a 1 g jolt, and is no shake.
    var gap: GravityFilter = .{};
    var detector: Detector = .{};
    for (0..3) |i| {
        const ns = @as(i64, @intCast(i)) * test_step_ns;
        const lin = gap.apply(0.0, test_gravity, 0.0, ns);
        try std.testing.expect(!detector.offer(lin[0], lin[1], lin[2], ns));
    }
    const after_ns: i64 = 5040 * test_ms;
    const after = gap.apply(test_gravity, 0.0, 0.0, after_ns);
    try std.testing.expect(@abs(after[0]) < 1e-3);
    try std.testing.expect(@abs(after[1]) < 1e-3);
    try std.testing.expect(!detector.offer(after[0], after[1], after[2], after_ns));
}

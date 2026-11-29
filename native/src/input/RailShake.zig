//! Horizontal wrist shake detection for flipping the Dynamic rail (#301), from screen-aligned
//! linear acceleration samples. Pure state machine and signal helpers, with no I/O, no clock
//! and no global state: the caller feeds timestamped samples and acts when `Detector.offer`
//! returns true.
//!
//! A shake completes when a dominant horizontal peak (`|ax|` at least `Config.threshold` and at
//! least `Config.dominance_ratio` times each of `|ay|` and `|az|`) is followed by an opposing
//! dominant horizontal peak within `Config.reversal_window_ns`. Samples inside
//! `Config.cooldown_ns` after a trigger are ignored so follow-through motion does not flip the
//! rail back. Devices without `TYPE_LINEAR_ACCELERATION` pass raw `TYPE_ACCELEROMETER` samples
//! through `GravityFilter` first, and rotate device axes into screen axes with `toScreen`.
const std = @import("std");

/// Tuning thresholds and time windows for `Detector`.
pub const Config = struct {
    /// Minimum `|ax|` in m/s² for a horizontal peak. derived: about 1 g of linear acceleration,
    /// above ordinary hand motion and transit vibration (2–6 m/s²) and below a deliberate wrist
    /// flick (12–25 m/s²).
    threshold: f32 = 10.0,
    /// Minimum ratio of `|ax|` to each of `|ay|` and `|az|` for a sample to count as horizontal.
    /// derived: keeps acceleration within ~34° of the screen's X axis, accepting natural wrist
    /// tilt while rejecting diagonal motion, vertical walking bumps and Z-axis taps.
    dominance_ratio: f32 = 1.5,
    /// Maximum time in ns between opposing horizontal peaks. derived: #301 specifies ~350–400 ms;
    /// a quick back-and-forth wrist flick reverses within ~150–300 ms, while a single knock
    /// leaves no opposing peak in time.
    reversal_window_ns: i64 = 400 * std.time.ns_per_ms,
    /// Quiet period in ns after a trigger during which samples cannot arm or complete another
    /// shake. derived: #301 specifies ~700–800 ms, long enough for the wrist's follow-through to
    /// settle before a deliberate second flip.
    cooldown_ns: i64 = 750 * std.time.ns_per_ms,
};

/// State machine that detects a horizontal back-and-forth wrist shake from screen-aligned linear
/// acceleration samples in m/s².
pub const Detector = struct {
    config: Config = .{},
    /// Sign of the pending first horizontal peak: 1 for +X, -1 for -X, 0 when idle.
    pending_sign: i8 = 0,
    /// Timestamp in ns of the latest dominant peak matching `pending_sign`.
    pending_at_ns: i64 = 0,
    /// Timestamp in ns of the last completed shake, or null before the first trigger.
    last_trigger_ns: ?i64 = null,

    /// Creates a detector with the given `config`.
    pub fn init(config: Config) Detector {
        return .{ .config = config };
    }

    /// Consumes one screen-aligned linear acceleration sample (`ax`, `ay`, `az` in m/s²) taken
    /// at `t_ns` ns, and returns true if this sample completes a horizontal shake.
    pub fn offer(self: *Detector, ax: f32, ay: f32, az: f32, t_ns: i64) bool {
        if (!std.math.isFinite(ax) or !std.math.isFinite(ay) or !std.math.isFinite(az)) return false;

        if (self.last_trigger_ns) |last| {
            if (t_ns >= last and (t_ns -| last) < self.config.cooldown_ns) {
                self.pending_sign = 0;
                return false;
            }
        }

        const abs_x = @abs(ax);
        const abs_y = @abs(ay);
        const abs_z = @abs(az);
        const horizontal = abs_x > 0.0 and
            abs_x >= self.config.threshold and
            abs_x >= abs_y * self.config.dominance_ratio and
            abs_x >= abs_z * self.config.dominance_ratio;

        if (!horizontal) {
            if (self.pending_sign != 0 and
                (t_ns < self.pending_at_ns or (t_ns -| self.pending_at_ns) > self.config.reversal_window_ns))
            {
                self.pending_sign = 0;
            }
            return false;
        }

        const sign: i8 = if (ax > 0.0) 1 else -1;
        if (self.pending_sign == 0 or
            t_ns < self.pending_at_ns or
            (t_ns -| self.pending_at_ns) > self.config.reversal_window_ns)
        {
            self.pending_sign = sign;
            self.pending_at_ns = t_ns;
            return false;
        }
        if (self.pending_sign == sign) {
            self.pending_at_ns = t_ns;
            return false;
        }

        self.pending_sign = 0;
        self.last_trigger_ns = t_ns;
        return true;
    }

    /// Clears any pending peak and cooldown so the detector starts fresh.
    pub fn reset(self: *Detector) void {
        self.pending_sign = 0;
        self.pending_at_ns = 0;
        self.last_trigger_ns = null;
    }
};

/// First-order high-pass filter that strips static gravity from raw `TYPE_ACCELEROMETER` samples
/// on devices without `TYPE_LINEAR_ACCELERATION` (#301).
///
/// The gravity estimate is seeded from the first sample so a resting device reads zero immediately
/// in any orientation, then tracks slow orientation changes using `exp(-dt / tau_ns)` so its
/// cutoff stays invariant across different sampling intervals.
pub const GravityFilter = struct {
    /// Low-pass time constant in ns for the gravity estimate. derived: 300 ms (~0.53 Hz cutoff,
    /// `alpha ≈ 0.94` at 50 Hz) strips static gravity and slow orientation changes while preserving
    /// ~88% of a 2.5–4 Hz wrist shake's first half-cycle across varying sample rates.
    tau_ns: i64 = 300 * std.time.ns_per_ms,
    initialized: bool = false,
    gravity: [3]f32 = .{ 0, 0, 0 },
    last_t_ns: i64 = 0,

    /// Creates a gravity filter with the given time constant in ns.
    pub fn init(tau_ns: i64) GravityFilter {
        return .{ .tau_ns = tau_ns };
    }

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
const test_gravity: f32 = 9.81;

/// One full cycle of a horizontal wrist flick at 20 ms intervals: peaks at `+amplitude` and
/// `-amplitude` (or reversed when `amplitude` is negative) within 240 ms.
fn testShakeWave(amplitude: f32) [12]f32 {
    var out: [12]f32 = undefined;
    for (&out, 0..) |*slot, i| {
        const phase = 2.0 * std.math.pi * (@as(f64, @floatFromInt(i)) + 0.5) / 12.0;
        slot.* = amplitude * @as(f32, @floatCast(@sin(phase)));
    }
    return out;
}

test "triggers once on a clean horizontal X-axis reversal" {
    var detector: Detector = .{};
    var triggers: usize = 0;
    var t_ns: i64 = 0;

    // Positive-then-negative horizontal flick with mild off-axis wrist tilt.
    for (testShakeWave(14.0)) |ax| {
        if (detector.offer(ax, 2.0, 1.5, t_ns)) triggers += 1;
        t_ns += test_step_ns;
    }
    try std.testing.expectEqual(@as(usize, 1), triggers);

    // Opposite direction (negative-then-positive) triggers once after reset.
    detector.reset();
    triggers = 0;
    for (testShakeWave(-14.0)) |ax| {
        if (detector.offer(ax, -2.0, 1.0, t_ns)) triggers += 1;
        t_ns += test_step_ns;
    }
    try std.testing.expectEqual(@as(usize, 1), triggers);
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
    for (testShakeWave(16.0)) |az| {
        try std.testing.expect(!detector.offer(2.5, 1.0, az, t_ns));
        t_ns += test_step_ns;
    }

    // Diagonal shake (|ax| == |ay|) fails horizontal dominance.
    for (testShakeWave(14.0)) |a| {
        try std.testing.expect(!detector.offer(a, a, 0.0, t_ns));
        t_ns += test_step_ns;
    }
}

test "rejects single bumps without reversal and sub-threshold motion" {
    var detector: Detector = .{};
    var t_ns: i64 = 0;

    // Single horizontal knock with no opposing peak.
    for ([_]f32{ 4.0, 12.0, 15.0, 11.0, 5.0, 1.0, -2.0, 0.0, 0.0 }) |ax| {
        try std.testing.expect(!detector.offer(ax, 0.0, 0.0, t_ns));
        t_ns += test_step_ns;
    }

    // Opposing peak arriving past the 400 ms reversal window (420 ms after the +X peak).
    detector.reset();
    const start_ns: i64 = 1000 * std.time.ns_per_ms;
    try std.testing.expect(!detector.offer(13.0, 0.0, 0.0, start_ns));
    var wait_ms: i64 = 20;
    while (wait_ms <= 400) : (wait_ms += 20) {
        try std.testing.expect(!detector.offer(0.0, 0.0, 0.0, start_ns + wait_ms * std.time.ns_per_ms));
    }
    try std.testing.expect(!detector.offer(-13.0, 0.0, 0.0, start_ns + 420 * std.time.ns_per_ms));

    // Full back-and-forth horizontal shake staying below the 10 m/s² threshold.
    detector.reset();
    t_ns = 2000 * std.time.ns_per_ms;
    for (testShakeWave(9.5)) |ax| {
        try std.testing.expect(!detector.offer(ax, 0.0, 0.0, t_ns));
        t_ns += test_step_ns;
    }
}

test "suppresses repeats during cooldown and triggers again afterward" {
    var detector: Detector = .{};
    var t_ns: i64 = 0;
    var first_trigger_ns: ?i64 = null;

    for (testShakeWave(14.0)) |ax| {
        if (detector.offer(ax, 0.0, 0.0, t_ns)) first_trigger_ns = t_ns;
        t_ns += test_step_ns;
    }
    const trigger_ns = first_trigger_ns orelse return error.TestExpectedTrigger;

    // Repeated shakes inside the 750 ms cooldown window are suppressed.
    while (t_ns < trigger_ns + detector.config.cooldown_ns) : (t_ns += test_step_ns) {
        const phase = @mod(@divTrunc(t_ns - trigger_ns, test_step_ns), 4);
        const ax: f32 = if (phase < 2) 15.0 else -15.0;
        try std.testing.expect(!detector.offer(ax, 0.0, 0.0, t_ns));
    }

    // A lone pulse right after cooldown ends cannot pair with a peak that fell inside cooldown.
    try std.testing.expect(!detector.offer(14.0, 0.0, 0.0, t_ns));
    t_ns += test_step_ns;

    // Completing a fresh reversal after cooldown triggers again.
    try std.testing.expect(detector.offer(-14.0, 0.0, 0.0, t_ns));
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

    // A horizontal shake on top of static gravity triggers in both portrait and landscape.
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
        for (testShakeWave(14.0)) |shake_x| {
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

    // In every orientation, static gravity maps to screen +Y and a screen-horizontal shake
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
        for (testShakeWave(14.0)) |a| {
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

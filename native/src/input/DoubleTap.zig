//! Double-tap judgment for the rail's free strip. Pure decisions with no I/O, no clock,
//! and no global state: the caller feeds each pointer's change as the platform reports it,
//! with millisecond timestamps, and acts on the `Result` that `Detector.feed` returns. The
//! detector also decides which pointer's touches are the taps (`Detector.feed`), so the
//! caller passes changes as they are and judges none.
//!
//! This detector observes touches passively and never consumes them. Existing gestures
//! on the strip (single-finger vertical pane scrolling, scroll fling capture, and the
//! long-press window wheel) run on their own schedules without delay or interference.
//!
//! A double tap succeeds only when two clean single taps follow each other within the
//! configured time and distance bounds. Each tap must lift before the long-press timeout
//! and stay within the touch slop of its own press position throughout the hold. The
//! second press must land no sooner than the double-tap minimum time and no later than the
//! double-tap timeout after the first release, and within the double-tap slop of the first
//! press position. Drags, long presses, multi-touch
//! gestures, cancellations, and out-of-bounds second taps are rejected; after a rejection,
//! the next press starts a fresh first tap.

const std = @import("std");

/// Thresholds for judging a double tap.
///
/// The defaults follow Android's `ViewConfiguration` constants (300 ms double-tap timeout,
/// 40 ms double-tap minimum time, 100 dp double-tap slop, 8 dp touch slop, and 400 ms
/// long-press timeout) with the pixel
/// fields expressed at baseline density (1 px/dp). At runtime the app passes the device's
/// own scaled values.
pub const Config = struct {
    /// Maximum time in ms from the first tap's release to the second tap's press.
    double_tap_timeout_ms: i64 = 300,
    /// Minimum time in ms from the first tap's release to the second tap's press
    /// (`DOUBLE_TAP_MIN_TIME`). A sooner press is a screen reporting one contact as two, not
    /// a second tap.
    double_tap_min_time_ms: i64 = 40,
    /// Maximum Euclidean distance in px from the first tap's press to the second tap's press.
    double_tap_slop_px: f32 = 100,
    /// Maximum Euclidean distance in px a finger may move from its press position during a tap.
    touch_slop_px: f32 = 8,
    /// Hold duration in ms at which a press becomes a long press and is no longer a clean tap.
    long_press_timeout_ms: i64 = 400,
};

/// One touch sample in strip coordinates, with the caller's monotonic timestamp in ms.
pub const Point = struct {
    x: f32,
    y: f32,
    t_ms: i64,
};

/// What a pointer did in a touch event, as the platform reports it (`Change`). Its code is
/// what crosses JNI (`changeFromCode`).
pub const ChangeKind = enum(i32) {
    /// It went down.
    down = 0,
    /// It stays down: it moved, or another pointer of the same event changed.
    move = 1,
    /// It lifted.
    up = 2,
};

/// One pointer's change in a touch event on the strip, as the platform reports it
/// (`Detector.feed`).
pub const Change = struct {
    kind: ChangeKind,
    /// The pointer's id: the same for one finger from its press to its lift.
    pointer: i64,
    /// Where the pointer is, in strip coordinates, at the event's time.
    at: Point,
    /// How many pointers of the event are down after it, this one included.
    pressed: i32,
    /// Whether a handler before the strip already took this change. A lift so taken is the
    /// gesture taken away (the platform reports a cancel this way), not a tap's lift.
    consumed: bool,
};

/// The touch events of the followed pointer that `Detector.step` judges, as `Detector.feed`
/// reads them from the changes.
pub const Event = union(enum) {
    /// The primary pointer went down at this point.
    down: Point,
    /// The primary pointer moved to this point while held.
    move: Point,
    /// The primary pointer lifted at this point.
    up: Point,
    /// The gesture was cancelled by the system or a parent handler.
    cancel,
    /// Another pointer joined the gesture (multi-touch).
    extra_pointer,
};

/// Outcome of one call to `Detector.step`.
pub const Result = enum {
    /// No double tap completed on this event.
    none,
    /// A clean second tap just lifted within the double-tap bounds.
    double_tap,
};

/// Stateful double-tap detector for one touch surface. Default initialization starts idle
/// with no pending tap and no pointer followed.
pub const Detector = struct {
    state: State = .idle,
    /// The pointer whose press, moves and lift are the taps (`feed`), or null between them.
    followed: ?i64 = null,

    const State = union(enum) {
        idle,
        first_down: Point,
        waiting_second: struct {
            first_down: Point,
            first_up_ms: i64,
        },
        second_down: Point,
    };

    /// Reads one pointer's [change] as the event it is for the taps, and steps by it (`step`).
    /// A pointer that lands alone (`pressed` 1) while none is followed is followed: its press,
    /// moves and lift are the tap's, and its lift that a handler before the strip took
    /// (`consumed`) is a `cancel`. A pointer that lands while another is down, the followed
    /// one or one left down after it lifted, is another finger joined (`extra_pointer`), and
    /// the followed one stays. Any other pointer's moves and lift are no event.
    pub fn feed(self: *Detector, cfg: Config, change: Change) Result {
        const ev = self.read(change) orelse return .none;
        return self.step(cfg, ev);
    }

    fn read(self: *Detector, change: Change) ?Event {
        switch (change.kind) {
            .down => {
                if (self.followed != null or change.pressed != 1) return .extra_pointer;
                self.followed = change.pointer;
                return .{ .down = change.at };
            },
            .move, .up => {
                const followed = self.followed orelse return null;
                if (followed != change.pointer) return null;
                if (change.kind == .move) return .{ .move = change.at };
                self.followed = null;
                return if (change.consumed) .cancel else .{ .up = change.at };
            },
        }
    }

    /// Advance the detector by one touch event of the followed pointer under `cfg`. Returns
    /// `.double_tap` only on the clean release of a qualifying second tap, then resets to idle.
    pub fn step(self: *Detector, cfg: Config, ev: Event) Result {
        switch (self.state) {
            .idle => switch (ev) {
                .down => |p| self.state = .{ .first_down = p },
                .move, .up, .cancel, .extra_pointer => {},
            },
            .first_down => |down| switch (ev) {
                .down => |p| self.state = .{ .first_down = p },
                .move => |p| {
                    if (!withinTap(down, p, cfg)) self.state = .idle;
                },
                .up => |p| {
                    if (withinTap(down, p, cfg)) {
                        self.state = .{ .waiting_second = .{
                            .first_down = down,
                            .first_up_ms = p.t_ms,
                        } };
                    } else {
                        self.state = .idle;
                    }
                },
                .cancel, .extra_pointer => self.state = .idle,
            },
            .waiting_second => |first| switch (ev) {
                .down => |p| {
                    if (withinGap(first.first_up_ms, p.t_ms, cfg.double_tap_min_time_ms, cfg.double_tap_timeout_ms) and
                        withinDistance(first.first_down, p, cfg.double_tap_slop_px))
                    {
                        self.state = .{ .second_down = p };
                    } else {
                        // Too late, too far, or too soon: this press starts a fresh first tap.
                        // A press sooner than the minimum time is the same contact bounced, so
                        // it takes the first tap's place and the bounce counts as one tap. It
                        // is judged as a tap itself (slop and hold), which skipping it would
                        // not do; Android's GestureDetector also starts over on it.
                        self.state = .{ .first_down = p };
                    }
                },
                .move, .up => {},
                .cancel, .extra_pointer => self.state = .idle,
            },
            .second_down => |down| switch (ev) {
                .down => |p| self.state = .{ .first_down = p },
                .move => |p| {
                    if (!withinTap(down, p, cfg)) self.state = .idle;
                },
                .up => |p| {
                    self.state = .idle;
                    if (withinTap(down, p, cfg)) return .double_tap;
                },
                .cancel, .extra_pointer => self.state = .idle,
            },
        }
        return .none;
    }
};

fn withinTap(down: Point, now: Point, cfg: Config) bool {
    return withinHold(down.t_ms, now.t_ms, cfg.long_press_timeout_ms) and
        withinDistance(down, now, cfg.touch_slop_px);
}

fn withinHold(down_ms: i64, now_ms: i64, limit_ms: i64) bool {
    if (now_ms < down_ms or limit_ms <= 0) return false;
    return (@as(i128, now_ms) - @as(i128, down_ms)) < @as(i128, limit_ms);
}

fn withinGap(first_up_ms: i64, second_down_ms: i64, min_ms: i64, max_ms: i64) bool {
    if (second_down_ms < first_up_ms or min_ms < 0 or max_ms < 0) return false;
    const gap = @as(i128, second_down_ms) - @as(i128, first_up_ms);
    return gap >= @as(i128, min_ms) and gap <= @as(i128, max_ms);
}

fn withinDistance(a: Point, b: Point, limit_px: f32) bool {
    if (!(limit_px >= 0)) return false;
    const dx: f64 = @as(f64, b.x) - @as(f64, a.x);
    const dy: f64 = @as(f64, b.y) - @as(f64, a.y);
    const limit: f64 = @as(f64, limit_px);
    return (dx * dx + dy * dy) <= (limit * limit);
}

// ---- Codes that cross JNI (`RailNative.tapStep`) ----

/// The change a kind code (`ChangeKind`: down 0, move 1, up 2) and the pointer's values
/// stand for. An unknown code is null: the caller skips it, so a newer app never feeds the
/// detector a guess.
pub fn changeFromCode(kind: i32, pointer: i64, x: f32, y: f32, t_ms: i64, pressed: i32, consumed: bool) ?Change {
    const k = std.enums.fromInt(ChangeKind, kind) orelse return null;
    return .{ .kind = k, .pointer = pointer, .at = .{ .x = x, .y = y, .t_ms = t_ms }, .pressed = pressed, .consumed = consumed };
}

/// The code of a `Result` as it crosses JNI: none 0, double tap 1.
pub fn resultCode(r: Result) i32 {
    return switch (r) {
        .none => 0,
        .double_tap => 1,
    };
}

const testing = std.testing;

fn tap(d: *Detector, cfg: Config, x: f32, y: f32, down_ms: i64, up_ms: i64) Result {
    const r1 = d.step(cfg, .{ .down = .{ .x = x, .y = y, .t_ms = down_ms } });
    std.debug.assert(r1 == .none);
    return d.step(cfg, .{ .up = .{ .x = x, .y = y, .t_ms = up_ms } });
}

fn expectCleanDoubleTap(d: *Detector, cfg: Config, x: f32, y: f32, start_ms: i64) !void {
    try testing.expectEqual(Result.none, tap(d, cfg, x, y, start_ms, start_ms + 50));
    try testing.expectEqual(Result.double_tap, tap(d, cfg, x, y, start_ms + 140, start_ms + 190));
}

test "accepts a clean double tap within touch slop, double-tap slop, and timeouts" {
    const cfg: Config = .{};

    // Exact same position.
    var d: Detector = .{};
    try testing.expectEqual(Result.none, d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 0 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .up = .{ .x = 20, .y = 100, .t_ms = 60 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 160 } }));
    try testing.expectEqual(Result.double_tap, d.step(cfg, .{ .up = .{ .x = 20, .y = 100, .t_ms = 220 } }));

    // Minor jitter within touch_slop_px during each tap and offset within double_tap_slop_px.
    d = .{};
    try testing.expectEqual(Result.none, d.step(cfg, .{ .down = .{ .x = 10, .y = 100, .t_ms = 0 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .move = .{ .x = 15, .y = 105, .t_ms = 20 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .up = .{ .x = 10, .y = 108, .t_ms = 399 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .down = .{ .x = 10, .y = 200, .t_ms = 699 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .move = .{ .x = 18, .y = 200, .t_ms = 750 } }));
    try testing.expectEqual(Result.double_tap, d.step(cfg, .{ .up = .{ .x = 10, .y = 208, .t_ms = 1098 } }));
}

test "a single tap alone produces no double tap" {
    const cfg: Config = .{};
    var d: Detector = .{};
    try testing.expectEqual(Result.none, d.step(cfg, .{ .down = .{ .x = 30, .y = 120, .t_ms = 10 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .move = .{ .x = 31, .y = 122, .t_ms = 30 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .up = .{ .x = 31, .y = 122, .t_ms = 70 } }));
}

test "rejects a drag during the first or second tap" {
    const cfg: Config = .{};

    // Vertical scroll drag during the first tap.
    var d: Detector = .{};
    try testing.expectEqual(Result.none, d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 0 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .move = .{ .x = 20, .y = 109, .t_ms = 20 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .up = .{ .x = 20, .y = 140, .t_ms = 60 } }));
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 120, 170));

    // Moving past touch slop and returning to the origin before lifting still rejects the tap.
    d = .{};
    try testing.expectEqual(Result.none, d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 0 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .move = .{ .x = 20, .y = 115, .t_ms = 20 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .move = .{ .x = 20, .y = 100, .t_ms = 40 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .up = .{ .x = 20, .y = 100, .t_ms = 60 } }));
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 120, 170));

    // Diagonal movement whose Euclidean distance exceeds touch_slop_px (sqrt(72) > 8).
    d = .{};
    try testing.expectEqual(Result.none, d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 0 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .up = .{ .x = 26, .y = 106, .t_ms = 50 } }));
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 120, 170));

    // Drag during the second tap.
    d = .{};
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 0, 50));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 120 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .move = .{ .x = 20, .y = 112, .t_ms = 150 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .up = .{ .x = 20, .y = 112, .t_ms = 180 } }));
}

test "rejects a long press on the first or second tap" {
    const cfg: Config = .{};

    // First tap held until the long-press timeout (400 ms).
    var d: Detector = .{};
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 0, 400));
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 450, 500));

    // Second tap held until the long-press timeout (400 ms).
    d = .{};
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 0, 50));
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 150, 550));

    // Move event arriving at the long-press timeout already rejects the tap.
    d = .{};
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 0, 50));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 150 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .move = .{ .x = 20, .y = 100, .t_ms = 550 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .up = .{ .x = 20, .y = 100, .t_ms = 560 } }));
}

test "rejects multi-touch gestures with extra_pointer" {
    const cfg: Config = .{};

    // Extra pointer during the first tap.
    var d: Detector = .{};
    try testing.expectEqual(Result.none, d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 0 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .extra_pointer));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .up = .{ .x = 20, .y = 100, .t_ms = 50 } }));
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 120, 170));

    // Extra pointer while waiting for the second tap.
    d = .{};
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 0, 50));
    try testing.expectEqual(Result.none, d.step(cfg, .extra_pointer));
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 120, 170));

    // Extra pointer during the second tap.
    d = .{};
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 0, 50));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 120 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .extra_pointer));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .up = .{ .x = 20, .y = 100, .t_ms = 170 } }));
}

test "rejects cancelled gestures" {
    const cfg: Config = .{};

    // Cancelled during the first tap.
    var d: Detector = .{};
    try testing.expectEqual(Result.none, d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 0 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .cancel));
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 100, 150));

    // Cancelled between taps.
    d = .{};
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 0, 50));
    try testing.expectEqual(Result.none, d.step(cfg, .cancel));
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 120, 170));

    // Cancelled during the second tap.
    d = .{};
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 0, 50));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 120 } }));
    try testing.expectEqual(Result.none, d.step(cfg, .cancel));
    try testing.expectEqual(Result.none, d.step(cfg, .{ .up = .{ .x = 20, .y = 100, .t_ms = 170 } }));
}

test "rejects a second tap outside double_tap_timeout_ms and treats it as a new first tap" {
    const cfg: Config = .{};
    var d: Detector = .{};
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 0, 50));
    // Gap is 301 ms > 300 ms: rejected as a double tap with the first tap.
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 351, 400));
    // That late tap started a fresh first tap, so a prompt follow-up completes a double tap.
    try testing.expectEqual(Result.double_tap, tap(&d, cfg, 20, 100, 500, 550));
}

test "rejects a second tap outside double_tap_slop_px and treats it as a new first tap" {
    const cfg: Config = .{};
    var d: Detector = .{};
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 0, 50));
    // Distance is 101 px > 100 px: rejected as a double tap with the first tap.
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 201, 150, 200));
    // That out-of-range tap started a fresh first tap at the new spot.
    try testing.expectEqual(Result.double_tap, tap(&d, cfg, 20, 201, 300, 350));
}

test "rejects a second press sooner than double_tap_min_time_ms and treats it as a new first tap" {
    const cfg: Config = .{};

    // Gap is 39 ms < 40 ms: not a second tap.
    var d: Detector = .{};
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 0, 50));
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 89, 120));
    // That press took the first tap's place, so a prompt follow-up completes a double tap.
    try testing.expectEqual(Result.double_tap, tap(&d, cfg, 20, 100, 200, 240));

    // Gap is exactly 40 ms: a second tap.
    d = .{};
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 0, 50));
    try testing.expectEqual(Result.double_tap, tap(&d, cfg, 20, 100, 90, 120));

    // A contact the screen bounced (down 0, up 15, down 20, up 30) is one tap, not a double tap.
    d = .{};
    try testing.expectEqual(Result.none, tap(&d, cfg, 30, 300, 0, 15));
    try testing.expectEqual(Result.none, tap(&d, cfg, 30, 300, 20, 30));
    // The bounced contact counts as the first tap of the next double tap.
    try testing.expectEqual(Result.double_tap, tap(&d, cfg, 30, 300, 130, 170));

    // A negative minimum time is invalid configuration: no double tap.
    const bad_min: Config = .{ .double_tap_min_time_ms = -1 };
    d = .{};
    try testing.expectEqual(Result.none, tap(&d, bad_min, 20, 100, 0, 50));
    try testing.expectEqual(Result.none, tap(&d, bad_min, 20, 100, 150, 200));

    // A zero minimum time accepts a second press at the very moment of the first release.
    const no_min: Config = .{ .double_tap_min_time_ms = 0 };
    d = .{};
    try testing.expectEqual(Result.none, tap(&d, no_min, 20, 100, 0, 50));
    try testing.expectEqual(Result.double_tap, tap(&d, no_min, 20, 100, 50, 90));
}

test "accepts a fresh double tap immediately after every rejection kind" {
    const cfg: Config = .{};

    // After a scroll drag.
    {
        var d: Detector = .{};
        _ = d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 0 } });
        _ = d.step(cfg, .{ .move = .{ .x = 20, .y = 140, .t_ms = 30 } });
        _ = d.step(cfg, .{ .up = .{ .x = 20, .y = 160, .t_ms = 60 } });
        try expectCleanDoubleTap(&d, cfg, 20, 160, 120);
    }

    // After a long press.
    {
        var d: Detector = .{};
        try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 0, 450));
        try expectCleanDoubleTap(&d, cfg, 20, 100, 500);
    }

    // After multi-touch, both with and without a trailing up event.
    {
        var d: Detector = .{};
        _ = d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 0 } });
        _ = d.step(cfg, .extra_pointer);
        _ = d.step(cfg, .{ .up = .{ .x = 20, .y = 100, .t_ms = 40 } });
        try expectCleanDoubleTap(&d, cfg, 20, 100, 100);

        d = .{};
        _ = d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 0 } });
        _ = d.step(cfg, .extra_pointer);
        try expectCleanDoubleTap(&d, cfg, 20, 100, 100);
    }

    // After cancel.
    {
        var d: Detector = .{};
        _ = d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 0 } });
        _ = d.step(cfg, .cancel);
        try expectCleanDoubleTap(&d, cfg, 20, 100, 100);
    }

    // After a spoiled second tap (drag, long press, extra_pointer, cancel).
    {
        var d: Detector = .{};
        _ = tap(&d, cfg, 20, 100, 0, 50);
        _ = d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 120 } });
        _ = d.step(cfg, .{ .move = .{ .x = 20, .y = 130, .t_ms = 150 } });
        _ = d.step(cfg, .{ .up = .{ .x = 20, .y = 130, .t_ms = 180 } });
        try expectCleanDoubleTap(&d, cfg, 20, 100, 240);

        d = .{};
        _ = tap(&d, cfg, 20, 100, 0, 50);
        try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 120, 520));
        try expectCleanDoubleTap(&d, cfg, 20, 100, 600);

        d = .{};
        _ = tap(&d, cfg, 20, 100, 0, 50);
        _ = d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 120 } });
        _ = d.step(cfg, .extra_pointer);
        try expectCleanDoubleTap(&d, cfg, 20, 100, 200);

        d = .{};
        _ = tap(&d, cfg, 20, 100, 0, 50);
        _ = d.step(cfg, .{ .down = .{ .x = 20, .y = 100, .t_ms = 120 } });
        _ = d.step(cfg, .cancel);
        try expectCleanDoubleTap(&d, cfg, 20, 100, 200);
    }

    // After a second tap outside distance, a fresh double tap back at the first spot succeeds.
    {
        var d: Detector = .{};
        try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 0, 50));
        try testing.expectEqual(Result.none, tap(&d, cfg, 20, 260, 120, 170));
        try expectCleanDoubleTap(&d, cfg, 20, 100, 230);
    }
}

test "a triple tap fires double_tap once and a fourth tap completes a second double tap" {
    const cfg: Config = .{};
    var d: Detector = .{};
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 0, 40));
    try testing.expectEqual(Result.double_tap, tap(&d, cfg, 20, 100, 100, 140));
    try testing.expectEqual(Result.none, tap(&d, cfg, 20, 100, 200, 240));
    try testing.expectEqual(Result.double_tap, tap(&d, cfg, 20, 100, 300, 340));
}

test "respects scaled Config values and rejects non-monotonic timestamps or invalid config" {
    // Device scaled at 3 px/dp: 24 px touch slop, 300 px double-tap slop.
    const scaled: Config = .{
        .double_tap_timeout_ms = 250,
        .double_tap_slop_px = 300,
        .touch_slop_px = 24,
        .long_press_timeout_ms = 500,
    };
    var d: Detector = .{};
    try testing.expectEqual(Result.none, d.step(scaled, .{ .down = .{ .x = 0, .y = 0, .t_ms = 0 } }));
    try testing.expectEqual(Result.none, d.step(scaled, .{ .move = .{ .x = 0, .y = 20, .t_ms = 100 } }));
    try testing.expectEqual(Result.none, d.step(scaled, .{ .up = .{ .x = 0, .y = 20, .t_ms = 450 } }));
    try testing.expectEqual(Result.none, d.step(scaled, .{ .down = .{ .x = 0, .y = 250, .t_ms = 700 } }));
    try testing.expectEqual(Result.double_tap, d.step(scaled, .{ .up = .{ .x = 0, .y = 270, .t_ms = 800 } }));

    // Backwards timestamps never produce a double tap.
    d = .{};
    try testing.expectEqual(Result.none, tap(&d, .{}, 10, 10, 100, 90));
    try testing.expectEqual(Result.none, tap(&d, .{}, 10, 10, 120, 150));

    d = .{};
    try testing.expectEqual(Result.none, tap(&d, .{}, 10, 10, 100, 150));
    try testing.expectEqual(Result.none, tap(&d, .{}, 10, 10, 140, 180));

    // Invalid (NaN or negative) configuration values reject cleanly.
    const bad_slop: Config = .{ .touch_slop_px = std.math.nan(f32) };
    d = .{};
    try testing.expectEqual(Result.none, tap(&d, bad_slop, 0, 0, 0, 50));
    try testing.expectEqual(Result.none, tap(&d, bad_slop, 0, 0, 100, 150));

    const zero_long_press: Config = .{ .long_press_timeout_ms = 0 };
    d = .{};
    try testing.expectEqual(Result.none, tap(&d, zero_long_press, 0, 0, 0, 0));
    try testing.expectEqual(Result.none, tap(&d, zero_long_press, 0, 0, 50, 50));
}

test "kind codes read back as their changes and an unknown code is skipped" {
    const at: Point = .{ .x = 1, .y = 2, .t_ms = 3 };
    try testing.expectEqual(Change{ .kind = .down, .pointer = 7, .at = at, .pressed = 1, .consumed = false }, changeFromCode(0, 7, 1, 2, 3, 1, false).?);
    try testing.expectEqual(Change{ .kind = .move, .pointer = 8, .at = at, .pressed = 2, .consumed = true }, changeFromCode(1, 8, 1, 2, 3, 2, true).?);
    try testing.expectEqual(Change{ .kind = .up, .pointer = 9, .at = at, .pressed = 0, .consumed = false }, changeFromCode(2, 9, 1, 2, 3, 0, false).?);
    for ([_]i32{ 3, 4, 5, -1 }) |code| try testing.expectEqual(@as(?Change, null), changeFromCode(code, 0, 0, 0, 0, 1, false));
    try testing.expectEqual(@as(i32, 0), resultCode(.none));
    try testing.expectEqual(@as(i32, 1), resultCode(.double_tap));
}

test "a clean double tap fed as codes gives the double tap code" {
    const cfg: Config = .{};
    var d: Detector = .{};
    const steps = [_]struct { kind: i32, t: i64, pressed: i32, want: i32 }{
        .{ .kind = 0, .t = 0, .pressed = 1, .want = 0 },
        .{ .kind = 2, .t = 50, .pressed = 0, .want = 0 },
        .{ .kind = 9, .t = 60, .pressed = 1, .want = 0 },
        .{ .kind = 0, .t = 150, .pressed = 1, .want = 0 },
        .{ .kind = 2, .t = 200, .pressed = 0, .want = 1 },
    };
    for (steps) |s| {
        const got = if (changeFromCode(s.kind, 0, 20, 100, s.t, s.pressed, false)) |change| resultCode(d.feed(cfg, change)) else 0;
        try testing.expectEqual(s.want, got);
    }
}

// ---- Which pointer's touches are the taps (`Detector.feed`) ----

/// One pointer's change at (20, y) and time t.
fn touchOf(kind: ChangeKind, pointer: i64, y: f32, t: i64, pressed: i32) Change {
    return .{ .kind = kind, .pointer = pointer, .at = .{ .x = 20, .y = y, .t_ms = t }, .pressed = pressed, .consumed = false };
}

/// A tap of [pointer] alone at (20, 100), from down_ms to up_ms.
fn feedTap(d: *Detector, cfg: Config, pointer: i64, down_ms: i64, up_ms: i64) Result {
    std.debug.assert(d.feed(cfg, touchOf(.down, pointer, 100, down_ms, 1)) == .none);
    return d.feed(cfg, touchOf(.up, pointer, 100, up_ms, 0));
}

test "feed: one finger's two clean taps are a double tap, whatever its id" {
    const cfg: Config = .{};
    var d: Detector = .{};
    try testing.expectEqual(Result.none, feedTap(&d, cfg, 3, 0, 50));
    try testing.expectEqual(Result.double_tap, feedTap(&d, cfg, 9, 150, 200));
    try testing.expectEqual(@as(?i64, null), d.followed);
}

test "feed: a finger that lands alone is followed until it lifts" {
    const cfg: Config = .{};
    var d: Detector = .{};
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.down, 4, 100, 0, 1)));
    try testing.expectEqual(@as(?i64, 4), d.followed);
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.move, 4, 102, 10, 1)));
    try testing.expectEqual(@as(?i64, 4), d.followed);
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.up, 4, 102, 40, 0)));
    try testing.expectEqual(@as(?i64, null), d.followed);
}

test "feed: a second finger is another finger joined, and its moves and lift are nothing" {
    const cfg: Config = .{};
    var d: Detector = .{};
    // Finger 0 down, finger 1 joins (the event holds both), 1 lifts, then 0 lifts.
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.down, 0, 100, 0, 1)));
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.move, 0, 100, 20, 2)));
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.down, 1, 140, 20, 2)));
    try testing.expect(d.state == .idle);
    try testing.expectEqual(@as(?i64, 0), d.followed);
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.move, 1, 160, 30, 2)));
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.up, 1, 160, 40, 1)));
    try testing.expectEqual(@as(?i64, 0), d.followed);
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.up, 0, 100, 60, 0)));
    try testing.expectEqual(@as(?i64, null), d.followed);
    // The spoiled gesture leaves nothing behind: a prompt clean double tap is one.
    try testing.expectEqual(Result.none, feedTap(&d, cfg, 0, 100, 150));
    try testing.expectEqual(Result.double_tap, feedTap(&d, cfg, 0, 250, 300));
}

test "feed: a finger left down makes the next taps other fingers until every finger is up" {
    const cfg: Config = .{};
    var d: Detector = .{};
    // Finger 0 goes down, finger 1 joins, 0 lifts; with 1 still down, finger 2 taps twice.
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.down, 0, 100, 0, 1)));
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.down, 1, 220, 10, 2)));
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.up, 0, 100, 20, 1)));
    try testing.expectEqual(@as(?i64, null), d.followed);
    for ([_]i64{ 70, 210 }) |t| {
        try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.down, 2, 100, t, 2)));
        try testing.expectEqual(@as(?i64, null), d.followed);
        try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.up, 2, 100, t + 40, 1)));
    }
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.up, 1, 220, 280, 0)));
    // Every finger is up: a finger down alone is followed again.
    try testing.expectEqual(Result.none, feedTap(&d, cfg, 2, 400, 440));
    try testing.expectEqual(Result.double_tap, feedTap(&d, cfg, 2, 540, 580));
}

test "feed: a lift a handler before the strip took is a cancel" {
    const cfg: Config = .{};
    var d: Detector = .{};
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.down, 0, 100, 0, 1)));
    var taken = touchOf(.up, 0, 100, 30, 0);
    taken.consumed = true;
    try testing.expectEqual(Result.none, d.feed(cfg, taken));
    try testing.expect(d.state == .idle);
    try testing.expectEqual(@as(?i64, null), d.followed);

    // Taken on the second tap's lift, it is no double tap either.
    d = .{};
    try testing.expectEqual(Result.none, feedTap(&d, cfg, 0, 0, 50));
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.down, 0, 100, 150, 1)));
    taken = touchOf(.up, 0, 100, 200, 0);
    taken.consumed = true;
    try testing.expectEqual(Result.none, d.feed(cfg, taken));

    // A taken move is still a move: only a lift is read as a cancel.
    d = .{};
    try testing.expectEqual(Result.none, feedTap(&d, cfg, 0, 0, 50));
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.down, 0, 100, 150, 1)));
    var moved = touchOf(.move, 0, 103, 170, 1);
    moved.consumed = true;
    try testing.expectEqual(Result.none, d.feed(cfg, moved));
    try testing.expectEqual(Result.double_tap, d.feed(cfg, touchOf(.up, 0, 103, 200, 0)));
}

test "feed: a still finger's moves, which another pointer's change brings, judge as a held tap" {
    const cfg: Config = .{};
    var d: Detector = .{};
    try testing.expectEqual(Result.none, feedTap(&d, cfg, 0, 0, 50));
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.down, 0, 100, 150, 1)));
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.move, 0, 100, 160, 1)));
    try testing.expectEqual(Result.double_tap, d.feed(cfg, touchOf(.up, 0, 100, 200, 0)));
    // Still past the long-press timeout, it is no tap.
    try testing.expectEqual(Result.none, feedTap(&d, cfg, 0, 300, 350));
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.down, 0, 100, 450, 1)));
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.move, 0, 100, 850, 1)));
    try testing.expectEqual(Result.none, d.feed(cfg, touchOf(.up, 0, 100, 860, 0)));
}

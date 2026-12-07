//! One rule for a pull past an end (#524, epic #504): the rail's window wheel (#304) and the
//! overview's row (#508) both let a finger pull past a first and a last place, and both feel
//! the end once per pull, again only once the pull has come back. The two grew up apart in
//! Kotlin and differ in what coming back means: the wheel's finger need only come back within
//! a fixed margin of the end, even a little past it; the row must come back inside the end as
//! far as it had pulled, so a finger that trembles at the end feels it once. `Rearm` holds
//! both, and each caller hands the rule its own; the rest is one: felt once at each end, the
//! pull counted past the end it pulled alone, and a release leaving nothing owed.
//!
//! Pure: the caller keeps the rule's state (`EndPull`) and hands it back each step.

const std = @import("std");

/// How a pull that was felt lets itself be felt again.
pub const Rearm = union(enum) {
    /// The pull need only come back within this much of the end, even a little past it (the wheel's).
    within: f32,
    /// The pull must come back inside the end, as far as it had pulled (the row's).
    as_far_as_pulled,
};

/// The state of one pull past an end, in the caller's unit (the wheel's windows, the row's px).
pub const EndPull = struct {
    /// How far the pull stands past the end it pulled, signed toward that end. The row's counts
    /// for no more than twice the way to the end's feel, so that coming back twice the feel's
    /// distance at most arms the end again.
    pulled: f32 = 0,
    /// The end was felt for this pull, and the pull has not come back yet.
    felt: bool = false,

    /// A release in the pulled position, or a new gesture on the same state: nothing is owed.
    pub fn released(self: *EndPull) void {
        self.* = .{};
    }

    /// One step of the pull. `over` is how far past the end the pull now is, signed toward that
    /// end (0 between the ends); `back` is how far inside the end it has come, from the end it
    /// had pulled (0 while it stands past). The end is felt once `threshold` past it. Returns
    /// whether the end is felt by this step.
    pub fn step(self: *EndPull, over: f32, back: f32, threshold: f32, rearm: Rearm) bool {
        switch (rearm) {
            .within => |margin| {
                // The finger need only come back within `margin` of the end line, even a little
                // past it: the rule reads where the finger is, not how far it had pulled.
                if (@abs(over) < margin) self.felt = false;
                if (!self.felt and @abs(over) > threshold) {
                    self.felt = true;
                    return true;
                }
                return false;
            },
            .as_far_as_pulled => {
                // Back inside: come back as far as the pull had gone past, and the end is owed nothing.
                if (over == 0) {
                    if (self.pulled == 0 or back >= @abs(self.pulled)) {
                        self.pulled = 0;
                        self.felt = false;
                    }
                    return false;
                }
                // The other end is another pull.
                if (self.pulled != 0 and std.math.sign(self.pulled) != std.math.sign(over)) {
                    self.pulled = 0;
                    self.felt = false;
                }
                self.pulled = std.math.clamp(self.pulled + over, -threshold * 2, threshold * 2);
                if (!self.felt and @abs(self.pulled) >= threshold) {
                    self.felt = true;
                    return true;
                }
                return false;
            },
        }
    }
};

// ---- tests ----

const testing = std.testing;

/// The wheel's rule at an end of `threshold` 0.35 and margin 0.1, as `WindowWheel.drag` hands it.
const wheel_rearm: Rearm = .{ .within = 0.1 };
const wheel_threshold: f32 = 0.35;

/// The row's rule at an end of `threshold` 10 px, as `OverviewState.endPull` hands it.
const row_rearm: Rearm = .as_far_as_pulled;
const row_threshold: f32 = 10;

test "a pull that stops before the end is not felt" {
    // The wheel: the finger stops a tenth short of the feel's 0.35.
    var wheel: EndPull = .{};
    try testing.expect(!wheel.step(0.2, 0, wheel_threshold, wheel_rearm));
    try testing.expect(!wheel.step(0.25, 0, wheel_threshold, wheel_rearm));
    try testing.expect(!wheel.step(0.3, 0, wheel_threshold, wheel_rearm));
    try testing.expect(!wheel.felt);

    // The row: the pull stands 8 px past, under the 10 px it takes.
    var row: EndPull = .{};
    try testing.expect(!row.step(5, 0, row_threshold, row_rearm));
    try testing.expect(!row.step(3, 0, row_threshold, row_rearm));
    try testing.expect(!row.felt);
}

test "the end is felt once past it, and not again while the pull stands there" {
    // The wheel: felt past 0.35, and further pull feels nothing more.
    var wheel: EndPull = .{};
    try testing.expect(!wheel.step(0.3, 0, wheel_threshold, wheel_rearm));
    try testing.expect(wheel.step(0.4, 0, wheel_threshold, wheel_rearm));
    try testing.expect(!wheel.step(0.6, 0, wheel_threshold, wheel_rearm));
    try testing.expect(!wheel.step(1.2, 0, wheel_threshold, wheel_rearm));
    try testing.expect(wheel.felt);

    // The row: felt past 10 px, and the pull counts no more than twice the way, felt once all the same.
    var row: EndPull = .{};
    try testing.expect(!row.step(7, 0, row_threshold, row_rearm));
    try testing.expect(row.step(6, 0, row_threshold, row_rearm));
    try testing.expect(!row.step(8, 0, row_threshold, row_rearm));
    try testing.expect(!row.step(14, 0, row_threshold, row_rearm));
    try testing.expect(row.felt);

    // The wheel at the threshold's exact distance is not felt yet: past it, not on it.
    var edge: EndPull = .{};
    try testing.expect(!edge.step(0.35, 0, wheel_threshold, wheel_rearm));
    try testing.expect(edge.step(0.36, 0, wheel_threshold, wheel_rearm));
}

test "both ends are felt, each on its own pull" {
    var wheel: EndPull = .{};
    try testing.expect(wheel.step(-0.4, 0, wheel_threshold, wheel_rearm));
    try testing.expect(!wheel.step(-0.6, 0, wheel_threshold, wheel_rearm));

    var row: EndPull = .{};
    try testing.expect(!row.step(-6, 0, row_threshold, row_rearm));
    try testing.expect(row.step(-8, 0, row_threshold, row_rearm));
    try testing.expect(!row.step(-7, 0, row_threshold, row_rearm));
}

test "the wheel's end is felt again once the finger has come back within its margin, not before" {
    var wheel: EndPull = .{};
    try testing.expect(wheel.step(0.4, 0, wheel_threshold, wheel_rearm));
    // Come back to a fifth past the end: still too far, the pull is felt once.
    try testing.expect(!wheel.step(0.2, 0, wheel_threshold, wheel_rearm));
    try testing.expect(wheel.felt);
    // Out again without having come back: nothing.
    try testing.expect(!wheel.step(0.5, 0, wheel_threshold, wheel_rearm));
    // Exactly on the margin is not within it yet.
    try testing.expect(!wheel.step(0.1, 0, wheel_threshold, wheel_rearm));
    try testing.expect(wheel.felt);
    try testing.expect(!wheel.step(0.4, 0, wheel_threshold, wheel_rearm));
    // Within the margin, even a little past the line: the pull has come back.
    try testing.expect(!wheel.step(0.09, 0, wheel_threshold, wheel_rearm));
    try testing.expect(!wheel.felt);
    try testing.expect(wheel.step(0.4, 0, wheel_threshold, wheel_rearm));
}

test "the row's end is felt again once the row has come back as far as it pulled, and not before" {
    var row: EndPull = .{};
    try testing.expect(row.step(12, 0, row_threshold, row_rearm));
    // A finger that trembles at the end: a px back keeps the pull owed.
    try testing.expect(!row.step(0, 1, row_threshold, row_rearm));
    try testing.expect(row.felt);
    try testing.expect(!row.step(12, 0, row_threshold, row_rearm));
    // Back inside by less than the pull: still owed, and out again feels nothing.
    try testing.expect(!row.step(0, 5, row_threshold, row_rearm));
    try testing.expect(!row.step(12, 0, row_threshold, row_rearm));
    // Back as far as the pull had counted by now (12 and 12 again, kept at twice the feel's 10):
    // the end is felt by the next pull anew.
    try testing.expect(!row.step(0, 20, row_threshold, row_rearm));
    try testing.expect(!row.felt);
    try testing.expect(row.step(12, 0, row_threshold, row_rearm));
}

test "the row's pull counts no more than twice the way to the feel" {
    var row: EndPull = .{};
    try testing.expect(row.step(12, 0, row_threshold, row_rearm));
    try testing.expect(!row.step(14, 0, row_threshold, row_rearm));
    try testing.expect(!row.step(14, 0, row_threshold, row_rearm));
    // Twice the 10 px is all the pull counts: coming back 21 px is as far as it pulled.
    try testing.expect(!row.step(0, 21, row_threshold, row_rearm));
    try testing.expect(!row.felt);
    try testing.expect(row.step(12, 0, row_threshold, row_rearm));
}

test "a pull at the row's other end is another pull" {
    // Felt past the last card, then pulled past the first: the pull starts anew, felt by that step.
    var row: EndPull = .{};
    try testing.expect(row.step(12, 0, row_threshold, row_rearm));
    try testing.expect(row.step(-12, 0, row_threshold, row_rearm));
    try testing.expect(!row.step(-12, 0, row_threshold, row_rearm));
}

test "the wheel's other end is not another pull: only coming back within the margin re-arms" {
    // The wheel has no other-end reset: the rule reads where the finger now stands, and cannot
    // know whether it crossed the middle. A drag to the far end feels nothing while `felt`
    // stands, at the far end as anywhere; the far end is felt again only once a step has come
    // back within the margin and armed the pull anew.
    var wheel: EndPull = .{};
    try testing.expect(wheel.step(0.4, 0, wheel_threshold, wheel_rearm));
    try testing.expect(!wheel.step(-0.4, 0, wheel_threshold, wheel_rearm));
    try testing.expect(!wheel.step(-0.5, 0, wheel_threshold, wheel_rearm));
    try testing.expect(wheel.felt);
    // A step within the margin (here all the way inside): the pull is armed anew.
    try testing.expect(!wheel.step(0, 0, wheel_threshold, wheel_rearm));
    try testing.expect(!wheel.felt);
    try testing.expect(wheel.step(-0.4, 0, wheel_threshold, wheel_rearm));
}

test "a release in the pulled position leaves the next pull felt anew" {
    var row: EndPull = .{};
    try testing.expect(row.step(12, 0, row_threshold, row_rearm));
    row.released();
    try testing.expect(!row.felt);
    try testing.expectEqual(@as(f32, 0), row.pulled);
    try testing.expect(row.step(12, 0, row_threshold, row_rearm));

    var wheel: EndPull = .{};
    try testing.expect(wheel.step(0.4, 0, wheel_threshold, wheel_rearm));
    wheel.released();
    try testing.expect(wheel.step(0.4, 0, wheel_threshold, wheel_rearm));
}

test "the row feels the end the step the pull reaches the threshold, counted pull by pull" {
    // The pull adds up over steps while the finger stands past the end.
    var row: EndPull = .{};
    try testing.expect(!row.step(4, 0, row_threshold, row_rearm));
    try testing.expect(!row.step(4, 0, row_threshold, row_rearm));
    try testing.expect(!row.step(1, 0, row_threshold, row_rearm));
    try testing.expect(row.step(1, 0, row_threshold, row_rearm));
    // On the threshold's exact distance it is felt: past it, not on the way to it.
    var edge: EndPull = .{};
    try testing.expect(!edge.step(4, 0, row_threshold, row_rearm));
    try testing.expect(edge.step(6, 0, row_threshold, row_rearm));
}

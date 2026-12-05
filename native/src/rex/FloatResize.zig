//! Resizing a floating layer (#571): how small and how large it may get, the two lines its
//! moving edge snaps to, and a screen reader's step among its sizes.
//!
//! A floating layer's bounds are `[x, y, w, h]`, fractions of its window (FloatMove.zig). A
//! resize by the corner grip keeps x and y, the corner opposite the grip, and changes w and
//! h. Each axis is judged alone: a box that starts at `origin` may be from `least` long, the
//! size below which its handle and its grip would share a touch and its terminal is of no
//! use, to `most(origin)` long, where it ends at the window's end edge. Its moving edge has
//! two stops there: the window's middle line and its end edge. The server has no least size
//! of its own (it takes a box 1e-12 long), so the least is this rule alone: a drag makes no
//! box smaller than it, and a box that is smaller already keeps its size until the finger
//! takes it larger (`drag`).
//!
//! Pure decisions, no I/O and no state. The core fits a size before it sends it
//! (`Core.resizeLayer`). The app reports the finger and draws what `drag` gives, and asks
//! `step` for a screen reader's resize (jni.zig, FloatResizeNative).

const std = @import("std");
const float_move = @import("FloatMove.zig");

/// A line the moving edge of a box snaps to.
pub const Stop = enum(u1) {
    /// The middle line of the window: the box ends at a half.
    middle = 0,
    /// The end edge of the window: the box is as long as it may be.
    end = 1,
};

/// Two sizes no farther apart than this are the same one, as two positions are.
pub const near: f64 = float_move.near;

/// The least width of a floating pane, in dp: its handle (48 dp wide, in the middle) and its
/// grip (48 dp, at the end corner) are apart, and a terminal has some twenty columns.
pub const least_width: f64 = 160;
/// The least height of a floating pane, in dp: its grip (48 dp) lies below the strip of its
/// handle (48 dp from the top), and a terminal has a few rows.
pub const least_height: f64 = 120;

/// Where the middle line is.
const half: f64 = 0.5;

/// The greatest size of a box that starts at `origin`: the box then ends at 1, as the server
/// adds the two. The sum is the one `FloatMove.last` judges, with the two the other way round.
pub fn most(origin: f64) f64 {
    return float_move.last(origin);
}

/// The least size on an axis `extent` px long, as a fraction of it: `least_height` dp on the
/// way down (`down`), `least_width` dp on the way across, where a dp is `density` px. The
/// whole axis when that is shorter, or is not known.
pub fn least(extent: f64, density: f64, down: bool) f64 {
    if (!(extent > 0) or !(density > 0)) return 1;
    const dp: f64 = if (down) least_height else least_width;
    return @min(dp * density / extent, 1);
}

/// The least size a box that starts at `origin` may have: `least_size`, or all the room it
/// has where that is less.
fn low(origin: f64, least_size: f64) f64 {
    if (!(least_size > 0)) return 0;
    return @min(least_size, most(origin));
}

/// `size` kept where the box is no smaller than the least and ends inside the window.
pub fn fit(origin: f64, size: f64, least_size: f64) f64 {
    const lo = low(origin, least_size);
    if (std.math.isNan(size)) return lo;
    return std.math.clamp(size, lo, most(origin));
}

/// The size that puts the moving edge of a box that starts at `origin` on `stop`. Null for
/// the middle line when the box cannot end there: it starts past it, or would be smaller
/// than the least.
pub fn at(stop: Stop, origin: f64, least_size: f64) ?f64 {
    const hi = most(origin);
    switch (stop) {
        .end => return hi,
        .middle => {
            const size = half - origin;
            if (!(size >= low(origin, least_size)) or !(size > 0) or size > hi) return null;
            return size;
        },
    }
}

const stops = [_]Stop{ .middle, .end };

/// The stop nearest to a box `size` long and no farther from it than `reach`; the earlier one
/// of two as near.
fn within(origin: f64, size: f64, least_size: f64, reach: f64) ?Stop {
    var best: ?Stop = null;
    var best_distance = reach;
    for (stops) |stop| {
        const there = at(stop, origin, least_size) orelse continue;
        const distance = @abs(size - there);
        if (distance < best_distance or (best == null and distance <= best_distance)) {
            best = stop;
            best_distance = distance;
        }
    }
    return best;
}

/// The stop the moving edge of a box `size` long is on, null off both.
pub fn stopAt(origin: f64, size: f64, least_size: f64) ?Stop {
    return within(origin, size, least_size, near);
}

/// `size` fitted, and on the nearest stop when that is no farther than `reach`. The reach is
/// never more than an eighth of the way from the least to the most, as a move's is of its
/// room, so that most of the way is free.
pub fn snap(origin: f64, size: f64, least_size: f64, reach: f64) f64 {
    const fitted = fit(origin, size, least_size);
    if (!(reach > 0)) return fitted;
    const span = most(origin) - low(origin, least_size);
    const stop = within(origin, fitted, least_size, @min(reach, span / 8)) orelse return fitted;
    return at(stop, origin, least_size).?;
}

/// The size a finger's drag of the grip gives a box that starts at `origin` and was `size`
/// long: the finger has travelled `travel` px along the axis, which is `extent` px long, and
/// a stop takes the edge from `reach` px away (`snap`). `mirrored`: the axis is drawn from
/// its end (the x axis in a right-to-left layout), where the grip is at the left and the
/// finger's way to the right makes the box smaller.
///
/// `went`: the finger has gone along the axis in this drag, the one rule a move has
/// (`FloatMove.gone`, #592): it is past the touch slop there, or was before. The axis it
/// has not gone along keeps `size`, to the bit: a drag across is not a change of the
/// height, whatever the least and the stops are. A finger that goes across wavers, and a
/// box that began within reach of a stop and off it stays off it. From the moment the axis
/// is gone the size is the whole travel from the one it was, and the edge snaps as on any
/// drag: it jumps by the slop there, once, and does not go back when the finger comes back
/// within the slop. And a box that was smaller than the least (another client's, or the
/// area got short: with the keyboard up the least may be all the room) is not brought up
/// to it at a touch. It follows the finger from the size it was, gets no smaller, and is a
/// box like any other from the least on.
pub fn drag(origin: f64, size: f64, travel: f64, extent: f64, reach: f64, went: bool, least_size: f64, mirrored: bool) f64 {
    if (!(extent > 0) or !std.math.isFinite(travel)) return fit(origin, size, least_size);
    if (!went) return if (size > 0 and size <= most(origin)) size else fit(origin, size, least_size);
    const way = travel / extent;
    const to = size + (if (mirrored) -way else way);
    const lo = low(origin, least_size);
    if (size > 0 and size < lo and to < lo) return @max(size, to);
    return snap(origin, to, least_size, reach / extent);
}

/// The size one step gives a box `size` long: the next of its sizes that is larger
/// (`larger`) or smaller. Its sizes are the least, the one that ends at the middle line and
/// the most. `size` itself, to the bit, when none is farther that way.
pub fn step(origin: f64, size: f64, least_size: f64, larger: bool) f64 {
    const lo = low(origin, least_size);
    const middle = at(.middle, origin, least_size);
    const hi = most(origin);
    if (larger) {
        if (lo > size + near) return lo;
        if (middle) |m| if (m > size + near) return m;
        if (hi > size + near) return hi;
        return size;
    }
    if (hi < size - near) return hi;
    if (middle) |m| if (m < size - near) return m;
    if (lo < size - near and lo > 0) return lo;
    return size;
}

/// One side of `sized`: `size` tidied, on a stop when the Float the app holds of that stop
/// is what it is, and no longer than the room. Null when no size is left.
fn side(origin: f64, size: f64) ?f64 {
    const hi = most(origin);
    var to = float_move.tidy(size);
    if (to > hi or @abs(to - hi) <= near) {
        to = hi;
    } else if (@abs(origin + to - half) <= near and half - origin > 0) {
        to = half - origin;
    }
    return if (to > 0) to else null;
}

/// The bounds that give a layer with `bounds` the size (`w`, `h`): the place as the server
/// gave it, the size tidied, on its stop and inside the window. Null when a side has no
/// size, which the server refuses.
pub fn sized(bounds: [4]f64, w: f64, h: f64) ?[4]f64 {
    return .{ bounds[0], bounds[1], side(bounds[0], w) orelse return null, side(bounds[1], h) orelse return null };
}

// ---- tests ----

const testing = std.testing;

fn expectNear(want: f64, got: f64) !void {
    try testing.expectApproxEqAbs(want, got, 1e-12);
}

/// What `drag` gives a finger that is `travel` px along an axis it had not gone along before: the first question of a drag.
fn dragFirst(origin: f64, size: f64, travel: f64, extent: f64, reach: f64, slop: f64, least_size: f64, mirrored: bool) f64 {
    return drag(origin, size, travel, extent, reach, float_move.gone(false, travel, slop), least_size, mirrored);
}

test "most: the box ends at 1 and never past it, as the server adds the two" {
    try expectNear(0.85, most(0.15));
    try testing.expectEqual(@as(f64, 1), most(0));
    try testing.expectEqual(@as(f64, 0), most(1));
    try testing.expectEqual(@as(f64, 0), most(std.math.nan(f64)));
    var origin: f64 = 0;
    while (origin < 1) : (origin += 0.000937) {
        const hi = most(origin);
        try testing.expect(hi > 0);
        try testing.expect(origin + hi <= 1);
        try testing.expect(1 - (origin + hi) < 1e-15);
    }
    // Origins whose `1 - origin` rounds up.
    for ([_]f64{ 1.0 / 3.0, 0.1, 0.7, 0.35, 0.192952, 0.15000000596046448 }) |o| try testing.expect(o + most(o) <= 1);
}

test "least: the same dp on a long axis and a short one" {
    // 160 dp of 800 px at a density of 2 is 320 px, 0.4 of the axis.
    try expectNear(0.4, least(800, 2, false));
    try expectNear(0.3, least(800, 2, true));
    // With the keyboard up the area is short: the least is the same dp, a larger share.
    try expectNear(0.6, least(400, 2, true));
    // An axis shorter than the least: all of it.
    try testing.expectEqual(@as(f64, 1), least(200, 2, true));
    try testing.expectEqual(@as(f64, 1), least(240, 2, true));
    // An axis or a density that is not known.
    try testing.expectEqual(@as(f64, 1), least(0, 2, false));
    try testing.expectEqual(@as(f64, 1), least(800, 0, false));
    try testing.expectEqual(@as(f64, 1), least(std.math.nan(f64), 2, false));
    try testing.expectEqual(@as(f64, 1), least(800, std.math.nan(f64), false));
}

test "least: the handle and the grip of the least pane share no touch" {
    // The handle's strip is 48 dp from the top and its target 48 dp wide in the middle; the grip is 48 dp at the end corner.
    try testing.expect(least_height >= 48 + 48);
    try testing.expect(least_width / 2 + 48.0 / 2.0 <= least_width - 48);
}

test "fit: from the least to the window's end edge" {
    try testing.expectEqual(@as(f64, 0.5), fit(0.15, 0.5, 0.2));
    try testing.expectEqual(@as(f64, 0.2), fit(0.15, 0.05, 0.2));
    try testing.expectEqual(@as(f64, 0.2), fit(0.15, -3, 0.2));
    try testing.expectEqual(most(0.15), fit(0.15, 0.9, 0.2));
    try testing.expectEqual(most(0.15), fit(0.15, std.math.inf(f64), 0.2));
    try testing.expectEqual(@as(f64, 0.2), fit(0.15, std.math.nan(f64), 0.2));
    // The least does not fit after the origin: the box has all the room, and no other size.
    try testing.expectEqual(most(0.9), fit(0.9, 0.01, 0.2));
    try testing.expectEqual(most(0.9), fit(0.9, 0.5, 0.2));
    // No least: any size down to none.
    try testing.expectEqual(@as(f64, 0), fit(0.15, -1, 0));
    try testing.expectEqual(@as(f64, 0), fit(0.15, -1, std.math.nan(f64)));
}

test "at: the middle line and the end edge" {
    try expectNear(0.35, at(.middle, 0.15, 0.2).?);
    try expectNear(0.85, at(.end, 0.15, 0.2).?);
    try testing.expectEqual(most(0.15), at(.end, 0.15, 0.2).?);
    // A box that starts past the middle, or at it, cannot end there.
    try testing.expectEqual(@as(?f64, null), at(.middle, 0.6, 0.2));
    try testing.expectEqual(@as(?f64, null), at(.middle, 0.5, 0));
    // Nor one that would be smaller than the least.
    try testing.expectEqual(@as(?f64, null), at(.middle, 0.4, 0.2));
    try expectNear(0.2, at(.middle, 0.3, 0.2).?);
}

test "stopAt: a stop, or none off them" {
    try testing.expectEqual(Stop.middle, stopAt(0.15, 0.35, 0.2).?);
    try testing.expectEqual(Stop.end, stopAt(0.15, 0.85, 0.2).?);
    // The Floats the app holds of them.
    try testing.expectEqual(Stop.middle, stopAt(@as(f32, 0.15), @as(f32, 0.35), 0.2).?);
    try testing.expectEqual(Stop.end, stopAt(@as(f32, 0.15), @as(f32, 0.85), 0.2).?);
    try testing.expectEqual(@as(?Stop, null), stopAt(0.15, 0.7, 0.2));
    try testing.expectEqual(@as(?Stop, null), stopAt(0.15, 0.3502, 0.2));
    // The least is no stop.
    try testing.expectEqual(@as(?Stop, null), stopAt(0.15, 0.2, 0.2));
    // Past the middle there is the end alone.
    try testing.expectEqual(@as(?Stop, null), stopAt(0.6, 0.1, 0.05));
    try testing.expectEqual(Stop.end, stopAt(0.6, most(0.6), 0.05).?);
}

test "snap: a stop takes the edge from its reach, and from no farther" {
    // From 0.15: the least 0.2, the middle at 0.35, the end at 0.85.
    try testing.expectEqual(at(.middle, 0.15, 0.2).?, snap(0.15, 0.33, 0.2, 0.03));
    try testing.expectEqual(at(.middle, 0.15, 0.2).?, snap(0.15, 0.37, 0.2, 0.03));
    try testing.expectEqual(at(.end, 0.15, 0.2).?, snap(0.15, 0.83, 0.2, 0.03));
    try testing.expectEqual(@as(f64, 0.3), snap(0.15, 0.3, 0.2, 0.03));
    try testing.expectEqual(@as(f64, 0.6), snap(0.15, 0.6, 0.2, 0.03));
    // Past an end is that end; the least holds and takes nothing to it.
    try testing.expectEqual(at(.end, 0.15, 0.2).?, snap(0.15, 3, 0.2, 0.03));
    try testing.expectEqual(@as(f64, 0.2), snap(0.15, -3, 0.2, 0.03));
    try testing.expectEqual(@as(f64, 0.22), snap(0.15, 0.22, 0.2, 0.03));
    // No reach, no snap.
    try testing.expectEqual(@as(f64, 0.34), snap(0.15, 0.34, 0.2, 0));
    try testing.expectEqual(@as(f64, 0.34), snap(0.15, 0.34, 0.2, std.math.nan(f64)));
}

test "snap: the reach is an eighth of the way at most" {
    // From 0.6 with a least of 0.32: sizes from 0.32 to 0.4, and a reach of 0.01 at most.
    try testing.expectEqual(@as(f64, 0.385), snap(0.6, 0.385, 0.32, 0.03));
    try testing.expectEqual(most(0.6), snap(0.6, 0.391, 0.32, 0.03));
    // The least takes all the room: one size.
    try testing.expectEqual(most(0.9), snap(0.9, 0.05, 0.2, 0.03));
}

test "drag: the size follows the finger, from the least to the end, onto the stops" {
    // An axis 1000 px long, a reach of 30 px, a least of 200 px, a box from 0.15 that was 0.7 long.
    try testing.expectEqual(@as(f64, 0.7), dragFirst(0.15, 0.7, 0, 1000, 30, 0, 0.2, false));
    try expectNear(0.75, dragFirst(0.15, 0.7, 50, 1000, 30, 0, 0.2, false));
    try expectNear(0.6, dragFirst(0.15, 0.7, -100, 1000, 30, 0, 0.2, false));
    try testing.expectEqual(most(0.15), dragFirst(0.15, 0.7, 125, 1000, 30, 0, 0.2, false));
    try testing.expectEqual(most(0.15), dragFirst(0.15, 0.7, 4000, 1000, 30, 0, 0.2, false));
    try testing.expectEqual(at(.middle, 0.15, 0.2).?, dragFirst(0.15, 0.7, -330, 1000, 30, 0, 0.2, false));
    try testing.expectEqual(@as(f64, 0.2), dragFirst(0.15, 0.7, -4000, 1000, 30, 0, 0.2, false));
    // Mirrored, the finger's way to the left makes the box larger.
    try expectNear(0.75, dragFirst(0.15, 0.7, -50, 1000, 30, 0, 0.2, true));
    try testing.expectEqual(@as(f64, 0.2), dragFirst(0.15, 0.7, 4000, 1000, 30, 0, 0.2, true));
    // An axis with no length, or a travel that is no number, changes nothing.
    try testing.expectEqual(@as(f64, 0.7), dragFirst(0.15, 0.7, 50, 0, 30, 0, 0.2, false));
    try testing.expectEqual(@as(f64, 0.7), dragFirst(0.15, 0.7, std.math.nan(f64), 1000, 30, 0, 0.2, false));
}

test "drag: the axis the finger has not gone along keeps its size, and a box below the least is not brought up to it at a touch" {
    // The keyboard is up on a phone held sideways: the area is 300 px tall at a density of 2.625 (114 dp), less than the
    // least, so the least is all the room. The box starts at 0.3 and is 0.5 tall.
    const short = least(300, 2.625, true);
    try testing.expectEqual(@as(f64, 1), short);
    // The finger goes across alone: the height is the one it was, to the bit, and not all the room.
    try testing.expectEqual(@as(f64, 0.5), dragFirst(0.3, 0.5, 0, 300, 31.5, 0, short, false));
    // With no slop said, a finger that goes a few px down and up has gone: the height goes with it, and no farther.
    try expectNear(0.51, dragFirst(0.3, 0.5, 3, 300, 31.5, 0, short, false));
    try testing.expectEqual(@as(f64, 0.5), dragFirst(0.3, 0.5, -3, 300, 31.5, 0, short, false));
    // It grows with the finger to all the room, and gets no smaller than it was.
    try expectNear(0.6, dragFirst(0.3, 0.5, 30, 300, 31.5, 0, short, false));
    try testing.expectEqual(most(0.3), dragFirst(0.3, 0.5, 60, 300, 31.5, 0, short, false));
    try testing.expectEqual(most(0.3), dragFirst(0.3, 0.5, 900, 300, 31.5, 0, short, false));
    try testing.expectEqual(@as(f64, 0.5), dragFirst(0.3, 0.5, -900, 300, 31.5, 0, short, false));
    // A box another client made 0.05 tall, on an area 2000 px tall where the least is 0.1575.
    const lo = least(2000, 2.625, true);
    try expectNear(0.1575, lo);
    try testing.expectEqual(@as(f64, 0.05), dragFirst(0.15, 0.05, 0, 2000, 31.5, 0, lo, false));
    try expectNear(0.06, dragFirst(0.15, 0.05, 20, 2000, 31.5, 0, lo, false));
    try testing.expectEqual(@as(f64, 0.05), dragFirst(0.15, 0.05, -20, 2000, 31.5, 0, lo, false));
    try expectNear(0.06, dragFirst(0.15, 0.05, -20, 2000, 31.5, 0, lo, true));
    // From the least on it is a box like any other: it follows the finger, and a stop takes its edge.
    try expectNear(0.2, dragFirst(0.15, 0.05, 300, 2000, 31.5, 0, lo, false));
    try testing.expectEqual(at(.middle, 0.15, lo).?, dragFirst(0.15, 0.05, 590, 2000, 31.5, 0, lo, false));
    try testing.expectEqual(most(0.15), dragFirst(0.15, 0.05, 9000, 2000, 31.5, 0, lo, false));
    // A box in its range that begins within reach of a stop and off it (another client's size): it stays so
    // while the finger has not gone along the axis. With no slop said that is a travel of 0 alone, and a travel of
    // one px puts its edge on the stop, whichever way the px went. The app says its touch slop (the next test).
    try testing.expectEqual(@as(f64, 0.34), dragFirst(0.15, 0.34, 0, 1000, 30, 0, 0.2, false));
    try testing.expectEqual(at(.middle, 0.15, 0.2).?, dragFirst(0.15, 0.34, 1, 1000, 30, 0, 0.2, false));
    try testing.expectEqual(at(.middle, 0.15, 0.2).?, dragFirst(0.15, 0.34, -1, 1000, 30, 0, 0.2, false));
    // A size that is none is fitted, as before.
    try testing.expectEqual(@as(f64, 0.2), dragFirst(0.15, 0, 0, 1000, 30, 0, 0.2, false));
    try testing.expectEqual(@as(f64, 0.2), dragFirst(0.15, std.math.nan(f64), 0, 1000, 30, 0, 0.2, false));
}

test "drag: an axis the finger only wavers on keeps its size, and no stop takes its edge (#592)" {
    // The px case the review probed: an axis 1000 px long, a reach of 30 px, a least of 200 px, a box from 0.15 that
    // was 0.34 long, 10 px short of the middle line. With the touch slop of 8 px (a dp is a px) a px either way is
    // no change, where it was a jump of 10 px onto the stop.
    const middle = at(.middle, 0.15, 0.2).?;
    try testing.expectEqual(@as(f64, 0.34), dragFirst(0.15, 0.34, 1, 1000, 30, 8, 0.2, false));
    try testing.expectEqual(@as(f64, 0.34), dragFirst(0.15, 0.34, -1, 1000, 30, 8, 0.2, false));
    try testing.expectEqual(@as(f64, 0.34), dragFirst(0.15, 0.34, 8, 1000, 30, 8, 0.2, false));
    try testing.expectEqual(@as(f64, 0.34), dragFirst(0.15, 0.34, -8, 1000, 30, 8, 0.2, false));
    try testing.expectEqual(@as(f64, 0.34), dragFirst(0.15, 0.34, -8, 1000, 30, 8, 0.2, true));
    // Past the slop the finger has gone along the axis: the stop takes the edge from its reach, the same reach as
    // ever, toward it and away.
    try testing.expectEqual(middle, dragFirst(0.15, 0.34, 9, 1000, 30, 8, 0.2, false));
    try testing.expectEqual(middle, dragFirst(0.15, 0.34, -9, 1000, 30, 8, 0.2, false));
    try testing.expectEqual(middle, dragFirst(0.15, 0.34, 9, 1000, 30, 8, 0.2, true));
    try testing.expectEqual(middle, dragFirst(0.15, 0.34, 39, 1000, 30, 8, 0.2, false));
    try expectNear(0.381, dragFirst(0.15, 0.34, 41, 1000, 30, 8, 0.2, false));
    try expectNear(0.319, dragFirst(0.15, 0.34, -21, 1000, 30, 8, 0.2, false));
    // A drag whose first travel is within the slop: the size it was.
    try testing.expectEqual(@as(f64, 0.34), dragFirst(0.15, 0.34, -5, 1000, 30, 8, 0.2, false));
    // A box whose edge is on a stop leaves it where it did without a slop: past the reach.
    for ([_]f64{ 0, 8 }) |slop| {
        try testing.expectEqual(middle, dragFirst(0.15, middle, 5, 1000, 30, slop, 0.2, false));
        try testing.expectEqual(middle, dragFirst(0.15, middle, 20, 1000, 30, slop, 0.2, false));
        try testing.expectEqual(middle, dragFirst(0.15, middle, -29, 1000, 30, slop, 0.2, false));
        try expectNear(0.381, dragFirst(0.15, middle, 31, 1000, 30, slop, 0.2, false));
        try expectNear(0.319, dragFirst(0.15, middle, -31, 1000, 30, slop, 0.2, false));
    }
    // A denser screen: 2.625 px a dp, a slop of 21 px and a reach of 31.5 px on an area 2000 px tall, where the least
    // is 0.1575. The box from 0.15 was 0.34 tall, 20 px short of the middle line.
    const lo = least(2000, 2.625, true);
    try testing.expectEqual(@as(f64, 0.34), dragFirst(0.15, 0.34, 21, 2000, 31.5, 21, lo, false));
    try testing.expectEqual(@as(f64, 0.34), dragFirst(0.15, 0.34, -21, 2000, 31.5, 21, lo, false));
    try testing.expectEqual(at(.middle, 0.15, lo).?, dragFirst(0.15, 0.34, 22, 2000, 31.5, 21, lo, false));
    try expectNear(0.329, dragFirst(0.15, 0.34, -22, 2000, 31.5, 21, lo, false));
    // A box below the least keeps its size through a waver too, and follows the finger from the slop on.
    try testing.expectEqual(@as(f64, 0.05), dragFirst(0.15, 0.05, 20, 2000, 31.5, 21, lo, false));
    try testing.expectEqual(@as(f64, 0.05), dragFirst(0.15, 0.05, -20, 2000, 31.5, 21, lo, false));
    try expectNear(0.065, dragFirst(0.15, 0.05, 30, 2000, 31.5, 21, lo, false));
    try testing.expectEqual(@as(f64, 0.05), dragFirst(0.15, 0.05, -30, 2000, 31.5, 21, lo, false));
    // With the keyboard up the least is all the room: a waver does not bring the box up to it.
    const short = least(300, 2.625, true);
    try testing.expectEqual(@as(f64, 0.5), dragFirst(0.3, 0.5, 3, 300, 31.5, 21, short, false));
    try testing.expectEqual(@as(f64, 0.5), dragFirst(0.3, 0.5, -21, 300, 31.5, 21, short, false));
    try expectNear(0.6, dragFirst(0.3, 0.5, 30, 300, 31.5, 21, short, false));
    // A size that is none is fitted within the slop as at 0, and a box longer than its room is brought in.
    try testing.expectEqual(@as(f64, 0.2), dragFirst(0.15, 0, 3, 1000, 30, 8, 0.2, false));
    try testing.expectEqual(@as(f64, 0.2), dragFirst(0.15, std.math.nan(f64), 3, 1000, 30, 8, 0.2, false));
    try testing.expectEqual(most(0.15), dragFirst(0.15, 0.95, 3, 1000, 30, 8, 0.2, false));
}

/// One drag of the grip along one axis as the app asks it: it keeps what `FloatMove.gone` said and says it again.
/// `comes` counts the stops the edge came onto, each of which the app feels as a step.
const Walk = struct {
    origin: f64 = 0.15,
    size: f64,
    extent: f64,
    reach: f64,
    slop: f64,
    least_size: f64,
    went: bool = false,
    stop: ?Stop,
    comes: usize = 0,

    fn begin(size: f64, extent: f64, reach: f64, slop: f64, least_size: f64) Walk {
        return .{ .size = size, .extent = extent, .reach = reach, .slop = slop, .least_size = least_size, .stop = stopAt(0.15, size, least_size) };
    }

    fn to(walk: *Walk, travel: f64) f64 {
        walk.went = float_move.gone(walk.went, travel, walk.slop);
        const size = drag(walk.origin, walk.size, travel, walk.extent, walk.reach, walk.went, walk.least_size, false);
        const stop = stopAt(walk.origin, size, walk.least_size);
        if (stop != null and stop != walk.stop) walk.comes += 1;
        walk.stop = stop;
        return size;
    }
};

test "drag: an axis once gone stays gone, so a finger that wavers around the slop takes the edge over once (#592)" {
    // The review's probe: a dp is 2 px, an axis 1000 px long, a reach of 24 px, a slop of 16 px and a least of 200 px,
    // a box from 0.15, and a finger that goes across while it sags on this axis: 16, 17, 16, 17 px.
    const middle = at(.middle, 0.15, 0.2).?;
    // The box was 10 px short of the middle line. Its edge goes over to it once, is felt once, and stays.
    var walk = Walk.begin(0.34, 1000, 24, 16, 0.2);
    for ([_]f64{ 0, 8, 15, 16 }) |travel| try testing.expectEqual(@as(f64, 0.34), walk.to(travel));
    try testing.expect(!walk.went);
    for ([_]f64{ 17, 16, 17, 16, 17, 16, 15, 3, 0, -3, 18, 30 }) |travel| try testing.expectEqual(middle, walk.to(travel));
    try testing.expectEqual(@as(usize, 1), walk.comes);
    try testing.expect(walk.went);
    // 30 px short of it: the same, with a jump of 30 px, once.
    walk = Walk.begin(0.32, 1000, 24, 16, 0.2);
    try testing.expectEqual(@as(f64, 0.32), walk.to(16));
    for ([_]f64{ 17, 16, 17, 16, 17 }) |travel| try testing.expectEqual(middle, walk.to(travel));
    try testing.expectEqual(@as(usize, 1), walk.comes);
    // No stop near: the size jumps by the slop, once, and follows the finger from there px by px. It is never the size
    // it was again while the finger is off where it went down.
    walk = Walk.begin(0.6, 1000, 24, 16, 0.2);
    try testing.expectEqual(@as(f64, 0.6), walk.to(16));
    try expectNear(0.617, walk.to(17));
    try expectNear(0.616, walk.to(16));
    try expectNear(0.617, walk.to(17));
    try expectNear(0.616, walk.to(16));
    try expectNear(0.608, walk.to(8));
    try expectNear(0.599, walk.to(-1));
    try testing.expectEqual(@as(usize, 0), walk.comes);
    try expectNear(0.6, walk.to(0));
    // A denser screen, 2.625 px a dp: a slop of 21 px and a reach of 31.5 px on an area 2000 px tall.
    const lo = least(2000, 2.625, true);
    walk = Walk.begin(0.34, 2000, 31.5, 21, lo);
    try testing.expectEqual(@as(f64, 0.34), walk.to(21));
    for ([_]f64{ 22, 21, 22, 21, 20, 22 }) |travel| try testing.expectEqual(at(.middle, 0.15, lo).?, walk.to(travel));
    try testing.expectEqual(@as(usize, 1), walk.comes);
    // A box below the least follows the finger from the moment the axis is gone, and gets no smaller.
    walk = Walk.begin(0.05, 2000, 31.5, 21, lo);
    try testing.expectEqual(@as(f64, 0.05), walk.to(20));
    try expectNear(0.065, walk.to(30));
    try expectNear(0.06, walk.to(20));
    try testing.expectEqual(@as(f64, 0.05), walk.to(-20));
    // The next drag knows nothing of this one: it begins with no axis gone.
    walk = Walk.begin(0.34, 1000, 24, 16, 0.2);
    try testing.expectEqual(@as(f64, 0.34), walk.to(16));
    try testing.expectEqual(@as(usize, 0), walk.comes);
}

test "drag: the axis that is not gone keeps its size whatever its travel is said to be" {
    try testing.expectEqual(@as(f64, 0.34), drag(0.15, 0.34, 300, 1000, 30, false, 0.2, false));
    try testing.expectEqual(@as(f64, 0.34), drag(0.15, 0.34, -300, 1000, 30, false, 0.2, true));
    try testing.expectEqual(@as(f64, 0.05), drag(0.15, 0.05, 300, 1000, 30, false, 0.2, false));
    // A size that is none, and one longer than its room, are fitted, as before.
    try testing.expectEqual(@as(f64, 0.2), drag(0.15, 0, 300, 1000, 30, false, 0.2, false));
    try testing.expectEqual(most(0.15), drag(0.15, 0.95, -300, 1000, 30, false, 0.2, false));
}

test "drag: a move and a resize take the same travel for a finger that has gone along the axis (#592)" {
    // One rule (`FloatMove.gone`): with no reach and no least, a box moves or changes its size exactly where the
    // finger has gone along the axis, for every travel around the slop and for every slop, and from then on.
    for ([_]f64{ 0, 8, 16, 21 }) |slop| {
        var travel: f64 = -40;
        while (travel <= 40) : (travel += 0.5) {
            const has = float_move.gone(false, travel, slop);
            try testing.expectEqual(has, @abs(travel) > slop);
            try testing.expectEqual(has, float_move.drag(0.1, 0.5, travel, 1000, 0, has, false) != 0.1);
            try testing.expectEqual(has, drag(0.1, 0.5, travel, 1000, 0, has, 0, false) != 0.5);
            // Once gone, both follow the travel, whichever side of the slop it is.
            try testing.expectEqual(travel != 0, float_move.drag(0.1, 0.5, travel, 1000, 0, float_move.gone(true, travel, slop), false) != 0.1);
            try testing.expectEqual(travel != 0, drag(0.1, 0.5, travel, 1000, 0, float_move.gone(true, travel, slop), 0, false) != 0.5);
        }
    }
}

test "step: the least, the middle and the end, one at a time" {
    const lo = 0.2;
    const middle = at(.middle, 0.15, lo).?;
    const end = most(0.15);
    try testing.expectEqual(end, step(0.15, 0.7, lo, true));
    try testing.expectEqual(middle, step(0.15, 0.7, lo, false));
    try testing.expectEqual(@as(f64, lo), step(0.15, middle, lo, false));
    try testing.expectEqual(end, step(0.15, middle, lo, true));
    try testing.expectEqual(middle, step(0.15, lo, lo, true));
    try testing.expectEqual(middle, step(0.15, 0.25, lo, true));
    try testing.expectEqual(@as(f64, lo), step(0.15, 0.25, lo, false));
    // At the last size that way: the size itself, to the bit, so that the app sees no step.
    try testing.expectEqual(end, step(0.15, end, lo, true));
    try testing.expectEqual(@as(f64, lo), step(0.15, lo, lo, false));
    const held: f64 = @as(f32, 0.85);
    try testing.expectEqual(held, step(@as(f32, 0.15), held, lo, true));
    try testing.expectEqual(middle, step(0.15, held, lo, false));
    // Past the middle line: the least and the end.
    try testing.expectEqual(most(0.6), step(0.6, 0.1, 0.1, true));
    try testing.expectEqual(@as(f64, 0.1), step(0.6, most(0.6), 0.1, false));
    // A box smaller than the least (another client's, or the area got short) grows to it, and gets no smaller.
    try testing.expectEqual(@as(f64, lo), step(0.15, 0.05, lo, true));
    try testing.expectEqual(@as(f64, 0.05), step(0.15, 0.05, lo, false));
    // No room for the least: one size.
    try testing.expectEqual(most(0.9), step(0.9, most(0.9), lo, true));
    try testing.expectEqual(most(0.9), step(0.9, most(0.9), lo, false));
}

test "step: a size the app holds as a Float is the size it stands for, whichever way the Float rounds" {
    // The app asks with Floats, and holds what it was given as one: below the double it stands for, or above it.
    var below: usize = 0;
    var above: usize = 0;
    var i: usize = 0;
    while (i < 400) : (i += 1) {
        const origin: f64 = @as(f32, @floatFromInt(i)) / 1000;
        const lo: f64 = @as(f32, 0.05);
        const end: f64 = @as(f32, @floatCast(most(origin)));
        const middle: f64 = @as(f32, @floatCast(at(.middle, origin, lo).?));
        if (end < most(origin)) below += 1 else if (end > most(origin)) above += 1;
        // At the end there is nothing larger, and the next smaller is the middle, not the end again.
        try testing.expectEqual(end, step(origin, end, lo, true));
        try testing.expectEqual(at(.middle, origin, lo).?, step(origin, end, lo, false));
        // From the middle the next are the end and the least, not the middle again.
        try testing.expectEqual(most(origin), step(origin, middle, lo, true));
        try testing.expectEqual(lo, step(origin, middle, lo, false));
        try testing.expectEqual(Stop.end, stopAt(origin, end, lo).?);
        try testing.expectEqual(Stop.middle, stopAt(origin, middle, lo).?);
    }
    // Both ways were met.
    try testing.expect(below > 0);
    try testing.expect(above > 0);
}

test "sized: the place as it was, the size tidied, on its stop and inside the window" {
    const bounds = [4]f64{ 0.15, 0.15, 0.7, 0.7 };
    try testing.expectEqual([4]f64{ 0.15, 0.15, 0.5, 0.4 }, sized(bounds, 0.5, 0.4).?);
    // A Float's tail goes: 0.6f is asked as 0.6.
    try testing.expectEqual([4]f64{ 0.15, 0.15, 0.6, 0.25 }, sized(bounds, @as(f32, 0.6), @as(f32, 0.25)).?);
    // The end as the app's Float holds it, and anything past it, is the end the server takes.
    const end = sized(bounds, @as(f32, 0.85), 7).?;
    try testing.expectEqual(most(0.15), end[2]);
    try testing.expectEqual(most(0.15), end[3]);
    try testing.expect(end[0] + end[2] <= 1);
    try testing.expect(end[1] + end[3] <= 1);
    // The middle as the app's Float holds it ends at the half.
    const middle = sized(bounds, @as(f32, 0.35), 0.4).?;
    try expectNear(0.5, middle[0] + middle[2]);
    try testing.expectEqual(half - 0.15, middle[2]);
    // A place the server gave to more digits stays, and its stops are its own.
    const third = [4]f64{ 1.0 / 3.0, 0.192952, 0.25, 0.25 };
    const to = sized(third, 0.166667, 0.807048).?;
    try testing.expectEqual(@as(f64, 1.0 / 3.0), to[0]);
    try testing.expectEqual(half - 1.0 / 3.0, to[2]);
    try testing.expectEqual(most(0.192952), to[3]);
    // An end that six decimal places fall short of is still the end: from two thirds the room is a third.
    const far = [4]f64{ 2.0 / 3.0, 2.0 / 3.0, 0.2, 0.2 };
    const all = sized(far, @as(f32, @floatCast(most(2.0 / 3.0))), 0.333333).?;
    try testing.expectEqual(most(2.0 / 3.0), all[2]);
    try testing.expectEqual(most(2.0 / 3.0), all[3]);
    // No size is none.
    try testing.expectEqual(@as(?[4]f64, null), sized(bounds, 0, 0.4));
    try testing.expectEqual(@as(?[4]f64, null), sized(bounds, 0.4, -1));
    try testing.expectEqual(@as(?[4]f64, null), sized(bounds, 0.0000001, 0.4));
}

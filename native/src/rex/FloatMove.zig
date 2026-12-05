//! Moving a floating layer (#567): how far it may go, the nine places it snaps to, and a
//! screen reader's step among them.
//!
//! A floating layer's bounds are `[x, y, w, h]`, fractions of its window, and the server
//! keeps only bounds that lie inside the window: it refuses an `x + w` or a `y + h` above 1
//! by as little as 1e-8. A move changes x and y and keeps the size. Each axis is judged
//! alone: a box `size` long may start anywhere from 0 to `last(size)`, and has three places
//! there, its start, its centre and its end. Two axes make the nine places. A finger's drag
//! moves the box along the axes the finger has gone along (`gone`): one it only wavered on
//! keeps where it began (#592), and one it has gone along once is gone for the whole drag.
//!
//! Pure decisions, no I/O and no state. The core fits a move before it sends it
//! (`Core.moveLayer`). The app reports the finger and draws what `drag` gives, and asks
//! `step` and `settle` for a screen reader's move (jni.zig, FloatMoveNative).
//!
//! A tiled pane comes off its layout by a pull of its handle (#573) and is a floating
//! pane's move from there: `torn` says when it is off, `give` how it moves before that,
//! `under` where its box starts under the finger, and `tornTo` the bounds its
//! `session.float_block` asks for.

const std = @import("std");

/// A place of a box on one axis.
pub const Place = enum(u2) {
    start = 0,
    centre = 1,
    end = 2,

    /// The same place on an axis drawn the other way round (the x axis in a right-to-left layout).
    pub fn mirror(place: Place) Place {
        return switch (place) {
            .start => .end,
            .centre => .centre,
            .end => .start,
        };
    }
};

const places = [_]Place{ .start, .centre, .end };

/// Two positions no farther apart than this are the same one. The server's place comes
/// back to the app as a Float, and a tenth of a pixel of a window 1000 px long is nothing
/// a move is for.
pub const near: f64 = 1e-4;

/// The greatest start of a box `size` long: the box then ends at 1, as the server adds the
/// two. 0 for a box that fills the axis or more, and for a size that is no number.
pub fn last(size: f64) f64 {
    if (!(size < 1)) return 0;
    if (!(size > 0)) return 1;
    var hi = 1 - size;
    // A guard, which does not run while doubles round to nearest: `1 - size` is then within
    // 2^-54 of the difference, and `hi + size` rounds to 1. It keeps the box from ending
    // past 1 whatever the arithmetic does.
    while (hi > 0 and hi + size > 1) hi = std.math.nextAfter(f64, hi, 0);
    return hi;
}

/// `position` kept where the whole box is on the axis: from 0 to `last(size)`.
pub fn fit(position: f64, size: f64) f64 {
    if (std.math.isNan(position)) return 0;
    return std.math.clamp(position, 0, last(size));
}

/// Where a box `size` long starts at `place`.
pub fn at(place: Place, size: f64) f64 {
    const hi = last(size);
    return switch (place) {
        .start => 0,
        .centre => hi / 2,
        .end => hi,
    };
}

/// The place nearest to `position` and no farther from it than `reach`; the earlier one of
/// two as near.
fn within(position: f64, size: f64, reach: f64) ?Place {
    var best: ?Place = null;
    var best_distance = reach;
    for (places) |place| {
        const distance = @abs(position - at(place, size));
        if (distance < best_distance or (best == null and distance <= best_distance)) {
            best = place;
            best_distance = distance;
        }
    }
    return best;
}

/// The place a box `size` long is at when it starts at `position`, null between places. A
/// box with no room to move is at its centre: it is at all three at once.
pub fn placeAt(position: f64, size: f64) ?Place {
    if (last(size) <= near) return .centre;
    return within(position, size, near);
}

/// `position` fitted, and on the nearest place when that is no farther than `reach`. The
/// reach is never more than an eighth of the room, so that between two places at least
/// half the way is free.
pub fn snap(position: f64, size: f64, reach: f64) f64 {
    const fitted = fit(position, size);
    if (!(reach > 0)) return fitted;
    const place = within(fitted, size, @min(reach, last(size) / 8)) orelse return fitted;
    return at(place, size);
}

/// Whether a finger has gone along an axis in the drag it is on: it `was` (once gone the
/// axis stays gone until the finger lifts), or it is `travel` px from where it went down
/// there, either way, and that is farther than `slop` px. The slop is the touch slop, how
/// far a finger that means to stay wavers, and what a press must pass to be a drag at all.
/// An axis the finger has not gone along keeps where it began, for a move and for a resize
/// alike (`drag`, `FloatResize.drag`, #592): a drag across is no move down, and no place
/// and no stop takes the box there. With no slop said (0, or no number) any travel but 0
/// has gone. A travel that is no number has gone nowhere.
///
/// The app keeps what this said of each axis of a drag and says it again as `was`, as it
/// does for a pane torn off (`torn`). So an axis is gone at one moment of a drag and not
/// each time the finger passes the slop: a finger that wavers around the slop would
/// otherwise take the box from where it began to its travel and back at each px.
pub fn gone(was: bool, travel: f64, slop: f64) bool {
    if (was) return true;
    if (!std.math.isFinite(travel)) return false;
    return @abs(travel) > (if (slop > 0) slop else 0);
}

/// Where a finger's drag puts a box `size` long that started at `origin`: the finger has
/// travelled `travel` px along the axis, which is `extent` px long, and a place takes the
/// box from `reach` px away (`snap`). `mirrored`: the axis is drawn from its end (the x
/// axis in a right-to-left layout), so the finger's way is the other way round.
///
/// `went`: the finger has gone along the axis in this drag (`gone`). An axis it has not
/// gone along keeps the box where it began, fitted and on no place it was not on: a box
/// that began within reach of a place and off it stays off it while the finger goes the
/// other way. From the moment the axis is gone the box is the whole travel from where it
/// began, and snaps as on any drag: it jumps by the slop there, once, and does not go
/// back when the finger comes back within the slop. A box that began on a place leaves it
/// where it did, at the reach, which is past the slop (12 dp to 8); only where the room is
/// under eight slops is the reach the shorter, and the box leaves at the slop.
pub fn drag(origin: f64, size: f64, travel: f64, extent: f64, reach: f64, went: bool, mirrored: bool) f64 {
    if (!(extent > 0) or !went or !std.math.isFinite(travel)) return fit(origin, size);
    const way = travel / extent;
    return snap(origin + (if (mirrored) -way else way), size, reach / extent);
}

/// Where one step takes a box `size` long from `position`: to the next place toward the
/// end (`forward`) or toward the start, the last one that way when none is farther.
pub fn step(position: f64, size: f64, forward: bool) f64 {
    const from = fit(position, size);
    if (forward) {
        for ([_]Place{ .centre, .end }) |place| if (at(place, size) > from + near) return at(place, size);
        return at(.end, size);
    }
    for ([_]Place{ .centre, .start }) |place| if (at(place, size) < from - near) return at(place, size);
    return at(.start, size);
}

/// `placeAt` as the screen shows it: on a `mirrored` axis the start is at the far side.
pub fn placeOnScreen(position: f64, size: f64, mirrored: bool) ?Place {
    const place = placeAt(position, size) orelse return null;
    return if (mirrored) place.mirror() else place;
}

/// `step` by a direction of the screen: `to_far` is to the right or down, which on a
/// `mirrored` axis is toward the start.
pub fn stepOnScreen(position: f64, size: f64, to_far: bool, mirrored: bool) f64 {
    return step(position, size, to_far != mirrored);
}

/// The place nearest to `position`, as where the box starts there: where the other axis
/// of a step goes, so that a step always ends on one of the nine.
pub fn settle(position: f64, size: f64) f64 {
    return at(within(fit(position, size), size, std.math.inf(f64)).?, size);
}

/// `value` to six decimal places, which is what a Float holds of a fraction: the app's
/// 0.15 is asked of the server as 0.15, not as the Float's 0.15000000596046448.
pub fn tidy(value: f64) f64 {
    return @round(value * 1e6) / 1e6;
}

/// The bounds that move a layer with `bounds` to (`x`, `y`): the place tidied and fitted on
/// each axis, the size as the server gave it.
pub fn moved(bounds: [4]f64, x: f64, y: f64) [4]f64 {
    return .{ fit(tidy(x), bounds[2]), fit(tidy(y), bounds[3]), bounds[2], bounds[3] };
}

// ---- tearing a tiled pane off its layout (#573) ----

/// The box of a pane floated with no place said (the menu's Float, a stash): the usual
/// floating size at the centre of both axes.
pub const floated: [4]f64 = .{ 0.15, 0.15, 0.7, 0.7 };

/// The usual floating size, the same each way: what a pane torn off its layout is drawn at
/// and asked for.
pub const floated_size: f64 = floated[2];

/// How far a finger pulls a tiled pane's handle before the pane comes off its layout, in dp.
pub const tear_dp: f64 = 24;

/// The share of a pull a pane moves at first while it has not come off: how hard a thing
/// resists a pull it does not follow, as a card of the overview does
/// (`RESISTANCE`, ui/OverviewMotion.kt).
pub const resistance: f64 = 0.55;

/// Whether a pulled pane is off its layout: it `was` (once off it stays off until the
/// finger lifts), or the finger is farther than `tear_dp` from where it went down. The
/// finger is (`dx`, `dy`) px from there, on a screen of `density` px a dp.
pub fn torn(was: bool, dx: f64, dy: f64, density: f64) bool {
    if (was) return true;
    if (!(density > 0)) return false;
    return std.math.hypot(dx, dy) > tear_dp * density;
}

/// How far a pane that has not come off moves with the finger along one axis, in px: a
/// notice that it will. The finger is `along` px away on this axis and `across` px on the
/// other. The pane moves less and less and never `limit` px or more, which is the gap
/// around it: it does not reach the pane beside it.
pub fn give(along: f64, across: f64, limit: f64) f64 {
    const pull = std.math.hypot(along, across);
    if (!(pull > 0) or !std.math.isFinite(pull) or !(limit > 0)) return 0;
    const way = limit * (1 - 1 / (pull * resistance / limit + 1));
    return along / pull * way;
}

/// Where a box `size` long starts when a finger holds it, before it is fitted (`drag`
/// fits it): the finger is at `finger` px on an axis `extent` px long, and holds the box
/// `along` of its length from its start (0.5 is its middle) and `inset` px farther, as
/// the finger's px run. `mirrored`: the axis is drawn from its end (the x axis in a
/// right-to-left layout), where the finger's px run the other way.
pub fn under(finger: f64, extent: f64, size: f64, along: f64, inset: f64, mirrored: bool) f64 {
    if (!(extent > 0) or !std.math.isFinite(finger) or !std.math.isFinite(inset)) return 0;
    const held = finger - inset;
    return (if (mirrored) extent - held else held) / extent - size * along;
}

/// The bounds a pane torn off to (`x`, `y`) is floated with: the usual floating size, the
/// place tidied and fitted as a move's is (`moved`).
pub fn tornTo(x: f64, y: f64) [4]f64 {
    return moved(floated, x, y);
}

// ---- tests ----

const testing = std.testing;

fn expectNear(want: f64, got: f64) !void {
    try testing.expectApproxEqAbs(want, got, 1e-12);
}

test "last: the box ends at 1 and never past it, as the server adds the two" {
    try expectNear(0.3, last(0.7));
    try testing.expectEqual(@as(f64, 0.5), last(0.5));
    // Every size a view can hold: the sum is the one the server makes, and it refuses one above 1.
    var size: f64 = 0.001;
    while (size < 1) : (size += 0.000937) {
        const hi = last(size);
        try testing.expect(hi >= 0);
        try testing.expect(hi + size <= 1);
        // And no farther from the end than rounding takes it.
        try testing.expect(1 - (hi + size) < 1e-15);
    }
    // Sizes whose `1 - size` is rounded: the sum is 1 all the same. None of them needs the
    // step down in `last`, which is a guard and not what this holds.
    for ([_]f64{ 1.0 / 3.0, 0.1, 0.7, 0.35, 0.44999999999999996, 0.699999988079071 }) |s| try testing.expect(last(s) + s <= 1);
}

test "last: a box with no room, and a size that is none" {
    try testing.expectEqual(@as(f64, 0), last(1));
    try testing.expectEqual(@as(f64, 0), last(1.5));
    try testing.expectEqual(@as(f64, 0), last(std.math.nan(f64)));
    try testing.expectEqual(@as(f64, 1), last(0));
    try testing.expectEqual(@as(f64, 1), last(-0.2));
}

test "fit: the whole box stays on the axis" {
    try testing.expectEqual(@as(f64, 0.2), fit(0.2, 0.7));
    try testing.expectEqual(@as(f64, 0), fit(-0.4, 0.7));
    try testing.expectEqual(last(0.7), fit(0.31, 0.7));
    try testing.expectEqual(last(0.7), fit(std.math.inf(f64), 0.7));
    try testing.expectEqual(@as(f64, 0), fit(-std.math.inf(f64), 0.7));
    try testing.expectEqual(@as(f64, 0), fit(std.math.nan(f64), 0.7));
    try testing.expectEqual(@as(f64, 0), fit(0.5, 1));
}

test "at: the start, the centre and the end of the room" {
    try testing.expectEqual(@as(f64, 0), at(.start, 0.7));
    try expectNear(0.15, at(.centre, 0.7));
    try expectNear(0.3, at(.end, 0.7));
    // The server's first place for a floated pane is the centre of both axes.
    try testing.expectEqual(Place.centre, placeAt(0.15, 0.7).?);
}

test "placeAt: a place, or none between them" {
    try testing.expectEqual(Place.start, placeAt(0, 0.7).?);
    try testing.expectEqual(Place.end, placeAt(0.3, 0.7).?);
    // The Float the app holds of a place is that place.
    try testing.expectEqual(Place.centre, placeAt(@as(f32, 0.15), 0.7).?);
    try testing.expectEqual(Place.end, placeAt(@as(f32, 0.3), @as(f32, 0.7)).?);
    try testing.expectEqual(@as(?Place, null), placeAt(0.1, 0.7));
    try testing.expectEqual(@as(?Place, null), placeAt(0.1502, 0.7));
    // No room: the box is at its centre.
    try testing.expectEqual(Place.centre, placeAt(0, 1).?);
    try testing.expectEqual(Place.centre, placeAt(0, 0.99995).?);
}

test "Place.mirror: the ends change, the centre stays" {
    try testing.expectEqual(Place.end, Place.start.mirror());
    try testing.expectEqual(Place.centre, Place.centre.mirror());
    try testing.expectEqual(Place.start, Place.end.mirror());
}

test "snap: a place takes the box from its reach, and from no farther" {
    // Room 0.3: places at 0, 0.15 and 0.3.
    try testing.expectEqual(@as(f64, 0), snap(0.02, 0.7, 0.03));
    try testing.expectEqual(at(.centre, 0.7), snap(0.13, 0.7, 0.03));
    try testing.expectEqual(at(.centre, 0.7), snap(0.17, 0.7, 0.03));
    try testing.expectEqual(at(.end, 0.7), snap(0.28, 0.7, 0.03));
    try testing.expectEqual(@as(f64, 0.08), snap(0.08, 0.7, 0.03));
    try testing.expectEqual(@as(f64, 0.22), snap(0.22, 0.7, 0.03));
    // Past an end is that end.
    try testing.expectEqual(@as(f64, 0), snap(-0.5, 0.7, 0.03));
    try testing.expectEqual(at(.end, 0.7), snap(0.9, 0.7, 0.03));
    // No reach, no snap.
    try testing.expectEqual(@as(f64, 0.02), snap(0.02, 0.7, 0));
    try testing.expectEqual(@as(f64, 0.02), snap(0.02, 0.7, -1));
    try testing.expectEqual(@as(f64, 0.02), snap(0.02, 0.7, std.math.nan(f64)));
}

test "snap: the reach is an eighth of the room at most, so half the way is free" {
    // Room 0.08: a reach of 0.03 would leave nothing between the places. It is 0.01.
    const size = 0.92;
    try testing.expectEqual(@as(f64, 0), snap(0.009, size, 0.03));
    try testing.expectEqual(@as(f64, 0.015), snap(0.015, size, 0.03));
    try testing.expectEqual(@as(f64, 0.025), snap(0.025, size, 0.03));
    try testing.expectEqual(at(.centre, size), snap(0.031, size, 0.03));
    try testing.expectEqual(at(.end, size), snap(0.075, size, 0.03));
}

test "drag: the box follows the finger, in the room, onto the places" {
    // An axis 1000 px long, a reach of 30 px, a box that started at the centre, along an axis the finger has gone along.
    const origin = at(.centre, 0.7);
    try testing.expectEqual(origin, drag(origin, 0.7, 0, 1000, 30, true, false));
    try testing.expectEqual(origin, drag(origin, 0.7, 25, 1000, 30, true, false));
    try expectNear(0.2, drag(origin, 0.7, 50, 1000, 30, true, false));
    try expectNear(0.1, drag(origin, 0.7, -50, 1000, 30, true, false));
    try testing.expectEqual(at(.end, 0.7), drag(origin, 0.7, 125, 1000, 30, true, false));
    try testing.expectEqual(at(.end, 0.7), drag(origin, 0.7, 4000, 1000, 30, true, false));
    try testing.expectEqual(@as(f64, 0), drag(origin, 0.7, -4000, 1000, 30, true, false));
    // Mirrored, the finger's way to the right is the way to the start.
    try expectNear(0.1, drag(origin, 0.7, 50, 1000, 30, true, true));
    try testing.expectEqual(@as(f64, 0), drag(origin, 0.7, 140, 1000, 30, true, true));
    // An axis with no length, or a travel that is no number, moves nothing.
    try testing.expectEqual(@as(f64, 0.2), drag(0.2, 0.7, 50, 0, 30, true, false));
    try testing.expectEqual(@as(f64, 0.2), drag(0.2, 0.7, std.math.nan(f64), 1000, 30, true, false));
    try testing.expectEqual(@as(f64, 0.2), drag(0.2, 0.7, std.math.inf(f64), 1000, 30, true, false));
}

test "gone: past the slop, either way, and from then on" {
    // A dp is 2 px: the touch slop is 16 px.
    try testing.expect(!gone(false, 0, 16));
    try testing.expect(!gone(false, 1, 16));
    try testing.expect(!gone(false, -1, 16));
    try testing.expect(!gone(false, 16, 16));
    try testing.expect(!gone(false, -16, 16));
    try testing.expect(gone(false, 16.5, 16));
    try testing.expect(gone(false, -16.5, 16));
    try testing.expect(gone(false, 4000, 16));
    // No slop said: any travel but 0, however short (the app's px are fractions).
    try testing.expect(!gone(false, 0, 0));
    try testing.expect(gone(false, 0.25, 0));
    try testing.expect(gone(false, -0.25, 0));
    try testing.expect(gone(false, 1, -3));
    try testing.expect(gone(false, 1, std.math.nan(f64)));
    // A slop without end, and a travel that is no number: gone nowhere.
    try testing.expect(!gone(false, 4000, std.math.inf(f64)));
    try testing.expect(!gone(false, std.math.nan(f64), 16));
    try testing.expect(!gone(false, std.math.inf(f64), 16));
    try testing.expect(!gone(false, -std.math.inf(f64), 0));
    // An axis that was gone is gone, wherever the finger is now and whatever the slop.
    try testing.expect(gone(true, 0, 16));
    try testing.expect(gone(true, 16, 16));
    try testing.expect(gone(true, -3, 16));
    try testing.expect(gone(true, 4000, 16));
    try testing.expect(gone(true, 5, std.math.inf(f64)));
    try testing.expect(gone(true, std.math.nan(f64), 16));
}

/// What `drag` gives a finger that is `travel` px along an axis it had not gone along before: the first question of a drag.
fn dragFirst(origin: f64, size: f64, travel: f64, extent: f64, reach: f64, slop: f64, mirrored: bool) f64 {
    return drag(origin, size, travel, extent, reach, gone(false, travel, slop), mirrored);
}

test "drag: an axis the finger has not gone along keeps where it began, and no place takes it (#592)" {
    // A dp is 2 px: an axis 1000 px long, a reach of 24 px and a slop of 16 px. The box began
    // 10 px before the centre, within its reach and off it (another client's place).
    const centre = at(.centre, 0.7);
    try testing.expectEqual(@as(f64, 0.14), dragFirst(0.14, 0.7, 0, 1000, 24, 16, false));
    // The finger goes along the other axis and wavers on this one, toward the place and away.
    try testing.expectEqual(@as(f64, 0.14), dragFirst(0.14, 0.7, 1, 1000, 24, 16, false));
    try testing.expectEqual(@as(f64, 0.14), dragFirst(0.14, 0.7, -1, 1000, 24, 16, false));
    try testing.expectEqual(@as(f64, 0.14), dragFirst(0.14, 0.7, 16, 1000, 24, 16, false));
    try testing.expectEqual(@as(f64, 0.14), dragFirst(0.14, 0.7, -16, 1000, 24, 16, false));
    try testing.expectEqual(@as(f64, 0.14), dragFirst(0.14, 0.7, 16, 1000, 24, 16, true));
    // Whatever the travel is said to be: the axis is not gone, so the box is where it began.
    try testing.expectEqual(@as(f64, 0.14), drag(0.14, 0.7, 300, 1000, 24, false, false));
    // Past the slop it has gone: the box is the whole travel from where it began, and the
    // place takes it from its reach, the same reach as ever.
    try testing.expectEqual(centre, dragFirst(0.14, 0.7, 17, 1000, 24, 16, false));
    try testing.expectEqual(centre, dragFirst(0.14, 0.7, 33, 1000, 24, 16, false));
    try expectNear(0.175, dragFirst(0.14, 0.7, 35, 1000, 24, 16, false));
    try expectNear(0.123, dragFirst(0.14, 0.7, -17, 1000, 24, 16, false));
    try expectNear(0.123, dragFirst(0.14, 0.7, 17, 1000, 24, 16, true));
    // A box that began on a place leaves it where it did without a slop: past the reach.
    for ([_]f64{ 0, 16 }) |slop| {
        try testing.expectEqual(centre, dragFirst(centre, 0.7, 12, 1000, 24, slop, false));
        try testing.expectEqual(centre, dragFirst(centre, 0.7, 20, 1000, 24, slop, false));
        try testing.expectEqual(centre, dragFirst(centre, 0.7, 23, 1000, 24, slop, false));
        try expectNear(0.175, dragFirst(centre, 0.7, 25, 1000, 24, slop, false));
        try expectNear(0.125, dragFirst(centre, 0.7, -25, 1000, 24, slop, false));
    }
    // A denser screen has a longer slop in px: 21 px at 2.625 px a dp, where the reach is 31.5 px.
    try testing.expectEqual(@as(f64, 0.14), dragFirst(0.14, 0.7, 21, 2000, 31.5, 21, false));
    try testing.expectEqual(@as(f64, 0.14), dragFirst(0.14, 0.7, -21, 2000, 31.5, 21, false));
    try testing.expectEqual(centre, dragFirst(0.14, 0.7, 22, 2000, 31.5, 21, false));
    try expectNear(0.129, dragFirst(0.14, 0.7, -22, 2000, 31.5, 21, false));
    // Where it began is fitted all the same: a box that began outside (a pane torn off near an
    // edge, `under`) is brought in, and on no place it only is near.
    try testing.expectEqual(@as(f64, 0), dragFirst(-0.3, 0.7, 3, 1000, 24, 16, false));
    try testing.expectEqual(last(0.7), dragFirst(0.9, 0.7, -3, 1000, 24, 16, false));
    try testing.expectEqual(@as(f64, 0.01), dragFirst(0.01, 0.7, 3, 1000, 24, 16, false));
    // No slop said: any travel but 0 has gone, and 0 has not.
    try testing.expectEqual(@as(f64, 0.14), dragFirst(0.14, 0.7, 0, 1000, 24, 0, false));
    try testing.expectEqual(centre, dragFirst(0.14, 0.7, 0.5, 1000, 24, 0, false));
    try testing.expectEqual(centre, dragFirst(0.14, 0.7, -0.5, 1000, 24, 0, false));
    try testing.expectEqual(centre, dragFirst(0.14, 0.7, 1, 1000, 24, std.math.nan(f64), false));
}

/// One drag of a finger along one axis as the app asks it: it keeps what `gone` said and says it again. `comes` counts
/// the places the box came onto, each of which the app feels as a step.
const Walk = struct {
    origin: f64,
    size: f64 = 0.7,
    extent: f64,
    reach: f64,
    slop: f64,
    went: bool = false,
    place: ?Place,
    comes: usize = 0,

    fn begin(origin: f64, extent: f64, reach: f64, slop: f64) Walk {
        return .{ .origin = origin, .extent = extent, .reach = reach, .slop = slop, .place = placeAt(origin, 0.7) };
    }

    fn to(walk: *Walk, travel: f64) f64 {
        walk.went = gone(walk.went, travel, walk.slop);
        const box = drag(walk.origin, walk.size, travel, walk.extent, walk.reach, walk.went, false);
        const place = placeAt(box, walk.size);
        if (place != null and place != walk.place) walk.comes += 1;
        walk.place = place;
        return box;
    }
};

test "drag: an axis once gone stays gone, so a finger that wavers around the slop takes the box over once (#592)" {
    // The review's probe: a dp is 2 px, an axis 1000 px long, a reach of 24 px and a slop of 16 px, and a finger
    // that goes along the other axis while it sags on this one: 16, 17, 16, 17 px.
    const centre = at(.centre, 0.7);
    // The box began 10 px before the centre place. It goes over to it once, is felt once, and stays.
    var walk = Walk.begin(0.14, 1000, 24, 16);
    for ([_]f64{ 0, 8, 15, 16 }) |travel| try testing.expectEqual(@as(f64, 0.14), walk.to(travel));
    try testing.expect(!walk.went);
    for ([_]f64{ 17, 16, 17, 16, 17, 16, 15, 3, 0, -3, 18, 30 }) |travel| try testing.expectEqual(centre, walk.to(travel));
    try testing.expectEqual(@as(usize, 1), walk.comes);
    // Back at no travel the box is not where it began: it is a drag's box, which the place takes from its reach.
    try testing.expect(walk.went);
    // The box began 30 px before the place: the same, with a jump of 30 px, once.
    walk = Walk.begin(0.12, 1000, 24, 16);
    try testing.expectEqual(@as(f64, 0.12), walk.to(16));
    for ([_]f64{ 17, 16, 17, 16, 17 }) |travel| try testing.expectEqual(centre, walk.to(travel));
    try testing.expectEqual(@as(usize, 1), walk.comes);
    // No place near: the box jumps by the slop, once, and follows the finger from there px by px. It is never where it
    // began again while the finger is off it.
    walk = Walk.begin(0.05, 1000, 24, 16);
    try testing.expectEqual(@as(f64, 0.05), walk.to(16));
    try expectNear(0.067, walk.to(17));
    try expectNear(0.066, walk.to(16));
    try expectNear(0.067, walk.to(17));
    try expectNear(0.066, walk.to(16));
    try expectNear(0.058, walk.to(8));
    try expectNear(0.049, walk.to(-1));
    try testing.expectEqual(@as(usize, 0), walk.comes);
    // The way back to where the finger went down is the box where it began, as the travel says.
    try expectNear(0.05, walk.to(0));
    // A denser screen, 2.625 px a dp: a slop of 21 px and a reach of 31.5 px on an axis 2000 px long.
    walk = Walk.begin(0.14, 2000, 31.5, 21);
    try testing.expectEqual(@as(f64, 0.14), walk.to(21));
    for ([_]f64{ 22, 21, 22, 21, 20, 22 }) |travel| try testing.expectEqual(centre, walk.to(travel));
    try testing.expectEqual(@as(usize, 1), walk.comes);
    // The next drag knows nothing of this one: it begins with no axis gone.
    walk = Walk.begin(0.14, 1000, 24, 16);
    try testing.expectEqual(@as(f64, 0.14), walk.to(16));
    try testing.expectEqual(@as(usize, 0), walk.comes);
}

test "step: one place at a time, and no farther than the last" {
    const start = at(.start, 0.7);
    const centre = at(.centre, 0.7);
    const end = at(.end, 0.7);
    try testing.expectEqual(centre, step(start, 0.7, true));
    try testing.expectEqual(end, step(centre, 0.7, true));
    try testing.expectEqual(end, step(end, 0.7, true));
    try testing.expectEqual(centre, step(end, 0.7, false));
    try testing.expectEqual(start, step(centre, 0.7, false));
    try testing.expectEqual(start, step(start, 0.7, false));
    // From between two places: the next one that way.
    try testing.expectEqual(centre, step(0.05, 0.7, true));
    try testing.expectEqual(start, step(0.05, 0.7, false));
    try testing.expectEqual(end, step(0.2, 0.7, true));
    try testing.expectEqual(centre, step(0.2, 0.7, false));
    // The Float the app holds of a place steps as the place does.
    try testing.expectEqual(end, step(@as(f32, 0.15), 0.7, true));
    try testing.expectEqual(start, step(@as(f32, 0.15), 0.7, false));
    // A Float below its place steps on from it, not onto it again: the centre of a box a
    // third long rounds down as a Float, and so does the 0.333333 the server gives back.
    const third: f64 = @as(f32, 1.0 / 3.0);
    const held: f32 = @floatCast(at(.centre, third));
    try testing.expect(held < at(.centre, third));
    try testing.expectEqual(at(.end, third), step(held, third, true));
    try testing.expectEqual(at(.end, third), step(@as(f32, 0.333333), third, true));
    try testing.expectEqual(at(.start, third), step(held, third, false));
    // No room: nowhere to go.
    try testing.expectEqual(@as(f64, 0), step(0, 1, true));
    try testing.expectEqual(@as(f64, 0), step(0, 1, false));
}

test "placeOnScreen and stepOnScreen: a mirrored axis has its start at the far side" {
    const end = at(.end, 0.7);
    try testing.expectEqual(Place.start, placeOnScreen(0, 0.7, false).?);
    try testing.expectEqual(Place.end, placeOnScreen(0, 0.7, true).?);
    try testing.expectEqual(Place.start, placeOnScreen(end, 0.7, true).?);
    try testing.expectEqual(Place.centre, placeOnScreen(at(.centre, 0.7), 0.7, true).?);
    try testing.expectEqual(@as(?Place, null), placeOnScreen(0.1, 0.7, true));
    // To the right: toward the end, and mirrored toward the start.
    try testing.expectEqual(at(.centre, 0.7), stepOnScreen(0, 0.7, true, false));
    try testing.expectEqual(@as(f64, 0), stepOnScreen(0, 0.7, true, true));
    try testing.expectEqual(at(.centre, 0.7), stepOnScreen(end, 0.7, true, true));
    try testing.expectEqual(at(.centre, 0.7), stepOnScreen(0, 0.7, false, true));
    try testing.expectEqual(@as(f64, 0), stepOnScreen(0, 0.7, false, false));
}

test "settle: the nearest place" {
    try testing.expectEqual(at(.start, 0.7), settle(0.07, 0.7));
    try testing.expectEqual(at(.centre, 0.7), settle(0.08, 0.7));
    try testing.expectEqual(at(.centre, 0.7), settle(0.22, 0.7));
    try testing.expectEqual(at(.end, 0.7), settle(0.23, 0.7));
    try testing.expectEqual(at(.end, 0.7), settle(7, 0.7));
    try testing.expectEqual(@as(f64, 0), settle(0.4, 1));
}

test "moved: the place tidied and fitted, the size as it was" {
    const bounds = [4]f64{ 0.15, 0.15, 0.7, 0.7 };
    try testing.expectEqual([4]f64{ 0.1, 0.2, 0.7, 0.7 }, moved(bounds, 0.1, 0.2));
    // A Float's tail goes: 0.15f is asked as 0.15.
    try testing.expectEqual([4]f64{ 0.15, 0.05, 0.7, 0.7 }, moved(bounds, @as(f32, 0.15), @as(f32, 0.05)));
    // Out of range comes in, and the end is one the server takes.
    const out = moved(bounds, -3, 0.9);
    try testing.expectEqual(@as(f64, 0), out[0]);
    try testing.expectEqual(last(0.7), out[1]);
    try testing.expect(out[1] + out[3] <= 1);
    // The size is not rounded: a third stays the server's third.
    const third = [4]f64{ 0, 0, 1.0 / 3.0, 0.25 };
    const far = moved(third, 1, 1);
    try testing.expectEqual(@as(f64, 1.0 / 3.0), far[2]);
    try testing.expect(far[0] + far[2] <= 1);
    try testing.expectEqual(@as(f64, 0.75), far[1]);
}

test "floated: the usual size at the centre of both axes" {
    try testing.expectEqual(@as(f64, 0.7), floated_size);
    try testing.expectEqual(floated[2], floated[3]);
    try testing.expectEqual(Place.centre, placeAt(floated[0], floated[2]).?);
    try testing.expectEqual(Place.centre, placeAt(floated[1], floated[3]).?);
}

test "torn: past the threshold, any way, and off from then on" {
    // A dp is 2 px: the threshold is 48 px.
    try testing.expect(!torn(false, 0, 0, 2));
    try testing.expect(!torn(false, 48, 0, 2));
    try testing.expect(torn(false, 48.5, 0, 2));
    try testing.expect(torn(false, 0, -49, 2));
    // The distance, not an axis: 34 and 34 px are 48.08 px.
    try testing.expect(!torn(false, 33, 33, 2));
    try testing.expect(torn(false, 34, 34, 2));
    try testing.expect(torn(false, -34, 34, 2));
    // A denser screen has a longer way in px.
    try testing.expect(!torn(false, 60, 0, 3));
    try testing.expect(torn(false, 73, 0, 3));
    // Once off, the finger may come back: the pane stays off.
    try testing.expect(torn(true, 0, 0, 2));
    try testing.expect(torn(true, 10, -3, 2));
    // No density, or a travel that is no number, tears nothing.
    try testing.expect(!torn(false, 500, 0, 0));
    try testing.expect(!torn(false, 500, 0, std.math.nan(f64)));
    try testing.expect(!torn(false, std.math.nan(f64), 0, 2));
}

test "give: with the finger, less and less, and never the gap" {
    // A gap of 16 px. At first the pane moves the share `resistance` of the pull.
    try testing.expectEqual(@as(f64, 0), give(0, 0, 16));
    try expectNear(0.55 / (0.55 / 16.0 + 1.0), give(1, 0, 16));
    // 16 * (1 - 1 / (48 * 0.55 / 16 + 1)) at the threshold of a 2 px dp.
    try expectNear(16.0 * (1.0 - 1.0 / 2.65), give(48, 0, 16));
    // The way of the finger: back, and on the other axis.
    try expectNear(-give(48, 0, 16), give(-48, 0, 16));
    try testing.expectEqual(@as(f64, 0), give(0, 48, 16));
    // Both axes share the one way: a pull of (30, 40) is one of 50.
    const way = give(50, 0, 16);
    try expectNear(way * 0.6, give(30, 40, 16));
    try expectNear(way * 0.8, give(40, 30, 16));
    // More pull, more give, and never the gap.
    var pull: f64 = 1;
    var before: f64 = 0;
    while (pull < 100000) : (pull *= 3) {
        const now = give(pull, 0, 16);
        try testing.expect(now > before);
        try testing.expect(now < 16);
        before = now;
    }
    // No gap, or a pull that is no number, gives nothing.
    try testing.expectEqual(@as(f64, 0), give(48, 0, 0));
    try testing.expectEqual(@as(f64, 0), give(48, 0, -4));
    try testing.expectEqual(@as(f64, 0), give(48, 0, std.math.nan(f64)));
    try testing.expectEqual(@as(f64, 0), give(std.math.nan(f64), 0, 16));
    try testing.expectEqual(@as(f64, 0), give(std.math.inf(f64), 0, 16));
}

test "under: the held point of the box is under the finger" {
    // An axis 1000 px long and a box 0.7 long, held at its middle: under a finger at 500 px
    // the box is centred.
    try expectNear(0.15, under(500, 1000, 0.7, 0.5, 0, false));
    // 20 px farther along than the middle: the box starts 20 px sooner.
    try expectNear(0.13, under(500, 1000, 0.7, 0.5, 20, false));
    // Held 32 px below its start (a handle under the top edge): the box starts 32 px above the finger.
    try expectNear(0.368, under(400, 1000, 0.7, 0, 32, false));
    // Not fitted: a finger near an edge puts the start outside, and `drag` brings the box in
    // while the finger still holds the same point once it is back.
    try expectNear(-0.3, under(50, 1000, 0.7, 0.5, 0, false));
    try testing.expectEqual(@as(f64, 0), drag(under(50, 1000, 0.7, 0.5, 0, false), 0.7, 0, 1000, 0, true, false));
    try expectNear(0.1, drag(under(50, 1000, 0.7, 0.5, 0, false), 0.7, 400, 1000, 0, true, false));
    try expectNear(under(450, 1000, 0.7, 0.5, 0, false), drag(under(50, 1000, 0.7, 0.5, 0, false), 0.7, 400, 1000, 0, true, false));
    // Mirrored, the start is at the far side: a finger at 300 px is 700 px from it, and px
    // farther along the finger's way are px sooner on the axis.
    try expectNear(0.35, under(300, 1000, 0.7, 0.5, 0, true));
    try expectNear(0.37, under(300, 1000, 0.7, 0.5, 20, true));
    // A travel follows on from it as a move's does, mirrored too.
    try expectNear(under(350, 1000, 0.7, 0.5, 0, true), drag(under(300, 1000, 0.7, 0.5, 0, true), 0.7, 50, 1000, 0, true, true));
    // An axis with no length, or a finger that is no number, is the start.
    try testing.expectEqual(@as(f64, 0), under(500, 0, 0.7, 0.5, 0, false));
    try testing.expectEqual(@as(f64, 0), under(std.math.nan(f64), 1000, 0.7, 0.5, 0, false));
    try testing.expectEqual(@as(f64, 0), under(500, 1000, 0.7, 0.5, std.math.inf(f64), false));
}

test "tornTo: the usual floating size at the place, tidied and fitted" {
    try testing.expectEqual([4]f64{ 0.1, 0.2, 0.7, 0.7 }, tornTo(0.1, 0.2));
    // A Float's tail goes.
    try testing.expectEqual([4]f64{ 0.15, 0.05, 0.7, 0.7 }, tornTo(@as(f32, 0.15), @as(f32, 0.05)));
    // Out of range comes in, and the box ends at 1 as the server adds the two.
    const out = tornTo(-3, 0.9);
    try testing.expectEqual(@as(f64, 0), out[0]);
    try testing.expectEqual(last(0.7), out[1]);
    try testing.expect(out[1] + out[3] <= 1);
    try testing.expectEqual(@as(f64, 0), tornTo(std.math.nan(f64), 0)[0]);
}

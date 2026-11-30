//! The sidebar's reorder rules, shared by a remote's sessions (#316) and the saved remotes
//! (#317): Move Up and Move Down, the slot a lifted row lands in while it is dragged, the
//! move a drop makes, and when a row may be lifted at all. Pure, std only: a row is its index
//! in the order of its siblings (0 is the first), and a move names the row it goes before by
//! its index in the order it leaves, or the end, as `session.move` names `before_session_id`.
//! Kotlin reports the gesture and draws the rows; these rules decide.

const std = @import("std");

/// Where a moved row goes: just before the row at `before` of the order it leaves, or after
/// every row (`end`).
pub const Place = union(enum) {
    before: usize,
    end,
};

/// Move Up (toward index 0, `up`) or Move Down of the row at `index` among `len` rows: where
/// it goes. Null at the end it faces, and for an index outside the order.
pub fn step(len: usize, index: usize, up: bool) ?Place {
    if (index >= len) return null;
    if (up) return if (index == 0) null else .{ .before = index - 1 };
    if (index + 1 >= len) return null;
    // One place down is before the row after the next one, or the end past it.
    return if (index + 2 < len) .{ .before = index + 2 } else .end;
}

/// The move a drop makes: the row at `moving` lands at index `target` of the order after the
/// move. Null when that is its own place, so that nothing is sent, and for an index outside
/// the order.
pub fn before(len: usize, moving: usize, target: usize) ?Place {
    if (moving >= len or target >= len or target == moving) return null;
    // Up: it takes the target's place, before the row there. Down: it follows the target's
    // row, so it goes before the next one, or to the end.
    if (target < moving) return .{ .before = target };
    return if (target + 1 < len) .{ .before = target + 1 } else .end;
}

/// The order after the row at `moving` goes to `place`, as the indices of the order it
/// leaves, written to `out` (`len` of them; `out.len` must be `len`). The server's rule:
/// the row leaves its place, then goes before the row `place` names, or last. A `place` that
/// names the row itself, or no row, leaves the order as it is.
pub fn moved(out: []usize, moving: usize, place: Place) void {
    const len = out.len;
    for (out, 0..) |*o, i| o.* = i;
    if (moving >= len) return;
    const at: usize = switch (place) {
        .end => len,
        .before => |b| if (b >= len or b == moving) return else b,
    };
    var w: usize = 0;
    for (0..len) |i| {
        if (i == moving) continue;
        if (i == at) {
            out[w] = moving;
            w += 1;
        }
        out[w] = i;
        w += 1;
    }
    if (at == len) out[w] = moving;
}

/// One row of a group as it lay when a row was lifted, in px along the list.
pub const Row = struct { top: f32, height: f32 };

/// Where the middle of the lifted row (`rows[lifted]`) is when it lands at index `target`:
/// above its own place it takes the top of the row there, below it the bottom.
fn middleAt(rows: []const Row, lifted: usize, target: usize) f32 {
    const half = rows[lifted].height / 2;
    const row = rows[target];
    return if (target <= lifted) row.top + half else row.top + row.height - half;
}

/// The index the lifted row (`rows[lifted]`) lands at while its middle is at `middle`: the
/// place whose middle is nearest. `rows` are the group's rows in order as they lay when it
/// was lifted, the lifted one among them. The slot moves on from `current`, the one shown
/// now, only once the middle is a quarter of the lifted row's height past the half-way
/// point to the next place, and back only as far past it the other way, so that a finger
/// that rests on the boundary does not make it flicker. A jump of several places moves it
/// as far at once. Empty rows give 0, and a lifted index outside them keeps `current`.
pub fn slot(rows: []const Row, lifted: usize, current: usize, middle: f32) usize {
    if (rows.len == 0) return 0;
    var at = @min(current, rows.len - 1);
    if (lifted >= rows.len) return at;
    const margin = rows[lifted].height / 4;
    while (at + 1 < rows.len and middle > (middleAt(rows, lifted, at) + middleAt(rows, lifted, at + 1)) / 2 + margin) at += 1;
    while (at > 0 and middle < (middleAt(rows, lifted, at - 1) + middleAt(rows, lifted, at)) / 2 - margin) at -= 1;
    return at;
}

/// `middle` kept within the group: the lifted row (`rows[lifted]`) follows the finger from
/// its first place to its last and no farther. Empty rows, or a lifted index outside them,
/// give `middle` as it is.
pub fn within(rows: []const Row, lifted: usize, middle: f32) f32 {
    if (lifted >= rows.len) return middle;
    const first = middleAt(rows, lifted, 0);
    const last = middleAt(rows, lifted, rows.len - 1);
    return std.math.clamp(middle, @min(first, last), @max(first, last));
}

/// Whether a lifted row or key may scroll its list yet. It may not until the finger has
/// moved: a long press that lands inside an edge band would otherwise slide the list from
/// under a finger that has not gone anywhere. `armed` is what this gave before; the finger
/// is `dx`, `dy` from where the row was lifted, and `slop` is how far a touch may wander
/// and still be a press. Once it has moved that far the lift stays armed, wherever the
/// finger goes next, back to where it began included.
pub fn scrollArmed(armed: bool, dx: f32, dy: f32, slop: f32) bool {
    if (armed) return true;
    return dx * dx + dy * dy >= slop * slop;
}

/// How much of the touch slop the finger may come along the list within a moment and still
/// be at rest: a held finger wanders a little, and that is not a move away from an edge.
const rest_part: f32 = 0.25;

/// How far the list scrolls this frame while a lifted row is held with the finger at `y`:
/// toward its start (negative) within `edge` of the list's `top`, toward its end within
/// `edge` of its `bottom` (the top of the Filter band), faster the nearer the edge, up to
/// `max` at or past it; 0 between. A list too short for both bands takes the nearer edge.
/// It never scrolls past the group's places, `first` its top and `last` its bottom: toward
/// the start once the group's top is in view, toward the end once its bottom is, and the
/// last step goes only as far as the group's end is from the edge. Nothing scrolls before
/// the lift is `armed` (`scrollArmed`): the finger has to move first.
///
/// Nor does the list scroll toward an edge the finger is leaving, which would move it
/// against the finger: `drift` is how far the finger has come along the list in the last
/// moment (the caller's: about a tenth of a second), below 0 toward the start, and more
/// than a part of `slop` away from the edge whose band it is in is leaving it. At rest
/// there, or moving toward the edge or across the list, it scrolls as said.
pub fn autoScroll(armed: bool, drift: f32, slop: f32, y: f32, top: f32, bottom: f32, edge: f32, max: f32, first: f32, last: f32) f32 {
    if (!armed) return 0;
    if (!(edge > 0) or !(max > 0) or !(bottom > top)) return 0;
    const rest = @max(slop, 0) * rest_part;
    const from_top = y - top;
    const from_bottom = bottom - y;
    if (from_top < edge and from_top <= from_bottom) {
        if (drift > rest) return 0;
        return if (first >= top) 0 else @max(-max * depth(from_top, edge), first - top);
    }
    if (from_bottom < edge) {
        if (drift < -rest) return 0;
        return if (last <= bottom) 0 else @min(max * depth(from_bottom, edge), last - bottom);
    }
    return 0;
}

/// How deep into a band of width `edge` a point `inside` from its outer edge is: 0 at its
/// inner edge, 1 at or past its outer edge.
fn depth(inside: f32, edge: f32) f32 {
    return std.math.clamp(1 - inside / edge, 0, 1);
}

/// Whether a long press may lift a row of a group of `count` rows: not while Activity is on
/// (it lists tabs, not the group), not while the filter has text (it hides rows that are
/// still places), not while the order cannot be kept (`keepable`: a session needs its
/// remote's connection, a remote never does), and not with one row, which has nowhere to go.
/// Move Up and Move Down still work on the whole order while the filter has text.
pub fn liftable(activity: bool, filtering: bool, keepable: bool, count: usize) bool {
    return !activity and !filtering and keepable and count > 1;
}

/// How the list shows a row that Move Up or Move Down moved (#334), from the menu or a screen
/// reader's action: it stays where it is while it is wholly in view, else the list scrolls as
/// little as shows it, its top at the view's top when it went above (`top`), its bottom at the
/// view's bottom when it went below (`bottom`). A row taller than the view shows its top. A
/// drag keeps its row under the finger and never asks.
pub const Keep = enum(u8) { stay, top, bottom };

/// The `Keep` of a moved row whose top is `top` px along the list after the move, `height` px
/// tall, in a view from `view_top` to `view_bottom` (the Filter band's top). A row the list did
/// not lay out lies before it (`top` of minus infinity) or after it (plus infinity), with the
/// height it had, or no number (NaN) when it was never laid out: below the view it then shows its
/// top, the one edge it can be put at without a height. A view with no height, or a top that is
/// no number, stays.
pub fn keepInView(top: f32, height: f32, view_top: f32, view_bottom: f32) Keep {
    if (!(view_bottom > view_top)) return .stay;
    if (top < view_top) return .top;
    if (std.math.isNan(height)) return if (top >= view_bottom) .top else .stay;
    if (top + height > view_bottom) return if (height > view_bottom - view_top) .top else .bottom;
    return .stay;
}

// --- tests ------------------------------------------------------------------------------

const testing = std.testing;

test "step: one place up or down, nothing past the ends" {
    // Four rows a b c d.
    try testing.expectEqual(@as(?Place, null), step(4, 0, true));
    try testing.expectEqual(@as(?Place, .{ .before = 0 }), step(4, 1, true));
    try testing.expectEqual(@as(?Place, .{ .before = 2 }), step(4, 3, true));
    // b down goes before d; c down goes to the end; d has no place down.
    try testing.expectEqual(@as(?Place, .{ .before = 3 }), step(4, 1, false));
    try testing.expectEqual(@as(?Place, .end), step(4, 2, false));
    try testing.expectEqual(@as(?Place, null), step(4, 3, false));
    try testing.expectEqual(@as(?Place, .{ .before = 2 }), step(4, 0, false));
}

test "step: one row, no rows and an index outside the order" {
    try testing.expectEqual(@as(?Place, null), step(1, 0, true));
    try testing.expectEqual(@as(?Place, null), step(1, 0, false));
    try testing.expectEqual(@as(?Place, null), step(0, 0, true));
    try testing.expectEqual(@as(?Place, null), step(0, 0, false));
    try testing.expectEqual(@as(?Place, null), step(3, 3, true));
    try testing.expectEqual(@as(?Place, null), step(3, 7, false));
    // Two rows: each has the one move toward the other.
    try testing.expectEqual(@as(?Place, .end), step(2, 0, false));
    try testing.expectEqual(@as(?Place, .{ .before = 0 }), step(2, 1, true));
}

test "before: the move a drop makes, none at its own place" {
    // b (1) of a b c d.
    try testing.expectEqual(@as(?Place, null), before(4, 1, 1));
    try testing.expectEqual(@as(?Place, .{ .before = 0 }), before(4, 1, 0));
    try testing.expectEqual(@as(?Place, .{ .before = 3 }), before(4, 1, 2));
    try testing.expectEqual(@as(?Place, .end), before(4, 1, 3));
    // The last row up to the first, the first down to the last.
    try testing.expectEqual(@as(?Place, .{ .before = 0 }), before(4, 3, 0));
    try testing.expectEqual(@as(?Place, .end), before(4, 0, 3));
    // Outside the order, and an empty one.
    try testing.expectEqual(@as(?Place, null), before(4, 4, 0));
    try testing.expectEqual(@as(?Place, null), before(4, 0, 4));
    try testing.expectEqual(@as(?Place, null), before(0, 0, 0));
    try testing.expectEqual(@as(?Place, null), before(1, 0, 0));
}

test "moved: the order after a move, by the server's rule" {
    var out: [4]usize = undefined;
    moved(&out, 1, .{ .before = 3 });
    try testing.expectEqualSlices(usize, &.{ 0, 2, 1, 3 }, &out);
    moved(&out, 1, .end);
    try testing.expectEqualSlices(usize, &.{ 0, 2, 3, 1 }, &out);
    moved(&out, 3, .{ .before = 0 });
    try testing.expectEqualSlices(usize, &.{ 3, 0, 1, 2 }, &out);
    moved(&out, 2, .{ .before = 1 });
    try testing.expectEqualSlices(usize, &.{ 0, 2, 1, 3 }, &out);
    // Before itself, or before the row after it: its own place.
    moved(&out, 2, .{ .before = 2 });
    try testing.expectEqualSlices(usize, &.{ 0, 1, 2, 3 }, &out);
    moved(&out, 2, .{ .before = 3 });
    try testing.expectEqualSlices(usize, &.{ 0, 1, 2, 3 }, &out);
    // A row or a place outside the order changes nothing.
    moved(&out, 4, .end);
    try testing.expectEqualSlices(usize, &.{ 0, 1, 2, 3 }, &out);
    moved(&out, 0, .{ .before = 9 });
    try testing.expectEqualSlices(usize, &.{ 0, 1, 2, 3 }, &out);
    var none: [0]usize = .{};
    moved(&none, 0, .end);
}

test "moved: each step and drop lands where it says" {
    // Every move `step` and `before` give lands the row one place over, or at the target.
    var out: [5]usize = undefined;
    for (0..5) |i| {
        if (step(5, i, true)) |p| {
            moved(&out, i, p);
            try testing.expectEqual(i, out[i - 1]);
        }
        if (step(5, i, false)) |p| {
            moved(&out, i, p);
            try testing.expectEqual(i, out[i + 1]);
        }
        for (0..5) |t| if (before(5, i, t)) |p| {
            moved(&out, i, p);
            try testing.expectEqual(i, out[t]);
        };
    }
}

/// Four session headers of 44 from y 100, as a drag folds them.
const headers = [_]Row{
    .{ .top = 100, .height = 44 },
    .{ .top = 144, .height = 44 },
    .{ .top = 188, .height = 44 },
    .{ .top = 232, .height = 44 },
};

test "slot: the nearest place, a quarter row past the boundary" {
    // b (1) lifted, its middle at 166 (its own place). The boundary with c's place is at 188.
    try testing.expectEqual(@as(usize, 1), slot(&headers, 1, 1, 166));
    try testing.expectEqual(@as(usize, 1), slot(&headers, 1, 1, 188));
    try testing.expectEqual(@as(usize, 1), slot(&headers, 1, 1, 199));
    try testing.expectEqual(@as(usize, 2), slot(&headers, 1, 1, 199.5));
    // Back from c's place: only a quarter row above the boundary.
    try testing.expectEqual(@as(usize, 2), slot(&headers, 1, 2, 188));
    try testing.expectEqual(@as(usize, 2), slot(&headers, 1, 2, 177));
    try testing.expectEqual(@as(usize, 1), slot(&headers, 1, 2, 176.5));
    // Up to a's place: the boundary at 144.
    try testing.expectEqual(@as(usize, 1), slot(&headers, 1, 1, 133.5));
    try testing.expectEqual(@as(usize, 0), slot(&headers, 1, 1, 132.5));
}

test "slot: a jump of several places, the ends and past them" {
    try testing.expectEqual(@as(usize, 3), slot(&headers, 0, 0, 254));
    try testing.expectEqual(@as(usize, 3), slot(&headers, 0, 0, 900));
    try testing.expectEqual(@as(usize, 0), slot(&headers, 3, 3, 122));
    try testing.expectEqual(@as(usize, 0), slot(&headers, 3, 3, -900));
    // A slot shown past the rows starts from the last.
    try testing.expectEqual(@as(usize, 3), slot(&headers, 3, 9, 254));
}

test "slot: rows of other heights, as remotes with a note line" {
    // a 56, b 72 (two lines), c 56; a (56) lifted. Its places' middles: 128, 200 (b's bottom
    // less 28) and 256, so the boundaries are at 164 and 228, and a quarter row is 14.
    const rows = [_]Row{ .{ .top = 100, .height = 56 }, .{ .top = 156, .height = 72 }, .{ .top = 228, .height = 56 } };
    try testing.expectEqual(@as(usize, 0), slot(&rows, 0, 0, 164 + 14));
    try testing.expectEqual(@as(usize, 1), slot(&rows, 0, 0, 164 + 14.5));
    try testing.expectEqual(@as(usize, 1), slot(&rows, 0, 1, 228 + 14));
    try testing.expectEqual(@as(usize, 2), slot(&rows, 0, 1, 228 + 14.5));
}

test "slot: one row, no rows and a lifted index outside them" {
    const one = [_]Row{.{ .top = 0, .height = 44 }};
    try testing.expectEqual(@as(usize, 0), slot(&one, 0, 0, 500));
    try testing.expectEqual(@as(usize, 0), slot(&.{}, 0, 0, 10));
    try testing.expectEqual(@as(usize, 2), slot(&headers, 7, 2, 100));
}

test "within: the lifted row stays among its group" {
    try testing.expectEqual(@as(f32, 122), within(&headers, 1, 40));
    try testing.expectEqual(@as(f32, 254), within(&headers, 1, 400));
    try testing.expectEqual(@as(f32, 190), within(&headers, 1, 190));
    try testing.expectEqual(@as(f32, 70), within(&.{}, 0, 70));
    try testing.expectEqual(@as(f32, 70), within(&headers, 4, 70));
}

test "scrollArmed: not before the finger has moved a touch slop, and for good after" {
    // Lifted and still, or wandering less than a press may.
    try testing.expect(!scrollArmed(false, 0, 0, 8));
    try testing.expect(!scrollArmed(false, 5, 5, 8));
    try testing.expect(!scrollArmed(false, -7.9, 0, 8));
    // The slop reached, any way the finger went.
    try testing.expect(scrollArmed(false, 8, 0, 8));
    try testing.expect(scrollArmed(false, 0, -8, 8));
    try testing.expect(scrollArmed(false, -6, 6, 8));
    // Armed once, armed wherever the finger is now.
    try testing.expect(scrollArmed(true, 0, 0, 8));
    try testing.expect(scrollArmed(true, 1, -1, 8));
    // No slop to speak of: any touch has moved that far.
    try testing.expect(scrollArmed(false, 0, 0, 0));
}

test "autoScroll: nothing before the lift is armed, the same step after" {
    const a: f32 = -300;
    const z: f32 = 900;
    // At the very edge, inside each band, and past it: still 0 while the finger has not moved.
    for ([_]f32{ -30, 0, 28, 572, 600, 640 }) |y| try testing.expectEqual(@as(f32, 0), autoScroll(false, 0, 8, y, 0, 600, 56, 20, a, z));
    // Armed, the steps are the ones the bands always gave.
    try testing.expectEqual(@as(f32, -20), autoScroll(true, 0, 8, 0, 0, 600, 56, 20, a, z));
    try testing.expectEqual(@as(f32, -10), autoScroll(true, 0, 8, 28, 0, 600, 56, 20, a, z));
    try testing.expectEqual(@as(f32, 10), autoScroll(true, 0, 8, 572, 0, 600, 56, 20, a, z));
    try testing.expectEqual(@as(f32, 20), autoScroll(true, 0, 8, 640, 0, 600, 56, 20, a, z));
    // A lift whose finger moved the slop and came back scrolls where it rests.
    const armed = scrollArmed(scrollArmed(false, 0, 9, 8), 0, 0, 8);
    try testing.expectEqual(@as(f32, 20), autoScroll(armed, 0, 8, 600, 0, 600, 56, 20, a, z));
}

test "autoScroll: not toward an edge the finger is leaving, again once it rests" {
    const a: f32 = -300;
    const z: f32 = 900;
    // In the bottom band and moving up, away from it: the list does not move down against the finger.
    try testing.expectEqual(@as(f32, 0), autoScroll(true, -30, 8, 572, 0, 600, 56, 20, a, z));
    try testing.expectEqual(@as(f32, 0), autoScroll(true, -3, 8, 590, 0, 600, 56, 20, a, z));
    // It stops there: the steps are the band's again.
    try testing.expectEqual(@as(f32, 10), autoScroll(true, 0, 8, 572, 0, 600, 56, 20, a, z));
    // A held finger wanders less than a part of the slop: that is rest too.
    try testing.expectEqual(@as(f32, 10), autoScroll(true, -2, 8, 572, 0, 600, 56, 20, a, z));
    // Moving down, toward the edge, it scrolls.
    try testing.expectEqual(@as(f32, 10), autoScroll(true, 30, 8, 572, 0, 600, 56, 20, a, z));
    // The top band, the other way round: leaving it is moving down.
    try testing.expectEqual(@as(f32, 0), autoScroll(true, 30, 8, 28, 0, 600, 56, 20, a, z));
    try testing.expectEqual(@as(f32, -10), autoScroll(true, 0, 8, 28, 0, 600, 56, 20, a, z));
    try testing.expectEqual(@as(f32, -10), autoScroll(true, 2, 8, 28, 0, 600, 56, 20, a, z));
    try testing.expectEqual(@as(f32, -10), autoScroll(true, -30, 8, 28, 0, 600, 56, 20, a, z));
    // Past the edge and still leaving it: no scroll either.
    try testing.expectEqual(@as(f32, 0), autoScroll(true, -30, 8, 640, 0, 600, 56, 20, a, z));
    // With no slop to speak of, any move away is leaving.
    try testing.expectEqual(@as(f32, 0), autoScroll(true, -0.5, 0, 572, 0, 600, 56, 20, a, z));
    try testing.expectEqual(@as(f32, 10), autoScroll(true, 0, 0, 572, 0, 600, 56, 20, a, z));
    // Between the bands a move changes nothing: there is nothing to scroll there.
    try testing.expectEqual(@as(f32, 0), autoScroll(true, -30, 8, 300, 0, 600, 56, 20, a, z));
    // A lift that is not armed scrolls nothing, at rest or moving toward the edge.
    try testing.expectEqual(@as(f32, 0), autoScroll(false, 30, 8, 572, 0, 600, 56, 20, a, z));
}

test "autoScroll: within 56 of the top or the Filter band, faster at the edge" {
    // A list from 0 to 600, the Filter band's top at 600; a group from -300 to 900, out of view both ways.
    const a: f32 = -300;
    const z: f32 = 900;
    try testing.expectEqual(@as(f32, 0), autoScroll(true, 0, 8, 300, 0, 600, 56, 20, a, z));
    try testing.expectEqual(@as(f32, 0), autoScroll(true, 0, 8, 56, 0, 600, 56, 20, a, z));
    try testing.expectEqual(@as(f32, -10), autoScroll(true, 0, 8, 28, 0, 600, 56, 20, a, z));
    try testing.expectEqual(@as(f32, -20), autoScroll(true, 0, 8, 0, 0, 600, 56, 20, a, z));
    try testing.expectEqual(@as(f32, -20), autoScroll(true, 0, 8, -30, 0, 600, 56, 20, a, z));
    try testing.expectEqual(@as(f32, 10), autoScroll(true, 0, 8, 572, 0, 600, 56, 20, a, z));
    try testing.expectEqual(@as(f32, 20), autoScroll(true, 0, 8, 640, 0, 600, 56, 20, a, z));
    try testing.expectEqual(@as(f32, 0), autoScroll(true, 0, 8, 544, 0, 600, 56, 20, a, z));
    // Too short for both bands: the nearer edge.
    try testing.expectEqual(@as(f32, -10), autoScroll(true, 0, 8, 28, 0, 80, 56, 20, a, z));
    try testing.expectEqual(@as(f32, 10), autoScroll(true, 0, 8, 52, 0, 80, 56, 20, a, z));
    // Nothing for a list with no height, no band or no speed.
    try testing.expectEqual(@as(f32, 0), autoScroll(true, 0, 8, 0, 0, 0, 56, 20, a, z));
    try testing.expectEqual(@as(f32, 0), autoScroll(true, 0, 8, 0, 0, 600, 0, 20, a, z));
    try testing.expectEqual(@as(f32, 0), autoScroll(true, 0, 8, 0, 0, 600, 56, 0, a, z));
}

test "autoScroll: not past the group's places" {
    // The group's top in view: no scroll toward the start; its bottom still below the band.
    try testing.expectEqual(@as(f32, 0), autoScroll(true, 0, 8, 0, 0, 600, 56, 20, 0, 900));
    try testing.expectEqual(@as(f32, 0), autoScroll(true, 0, 8, 10, 0, 600, 56, 20, 120, 900));
    try testing.expectEqual(@as(f32, 20), autoScroll(true, 0, 8, 600, 0, 600, 56, 20, 120, 900));
    // The group's bottom in view: no scroll toward the end; its top still above the list.
    try testing.expectEqual(@as(f32, 0), autoScroll(true, 0, 8, 600, 0, 600, 56, 20, -300, 600));
    try testing.expectEqual(@as(f32, 0), autoScroll(true, 0, 8, 590, 0, 600, 56, 20, -300, 420));
    try testing.expectEqual(@as(f32, -20), autoScroll(true, 0, 8, 0, 0, 600, 56, 20, -300, 420));
    // A group wholly in view never scrolls.
    try testing.expectEqual(@as(f32, 0), autoScroll(true, 0, 8, 0, 0, 600, 56, 20, 100, 300));
    try testing.expectEqual(@as(f32, 0), autoScroll(true, 0, 8, 600, 0, 600, 56, 20, 100, 300));
}

test "autoScroll: the last step stops at the group's end, not past it" {
    // The group's top 5 above the list's: a step toward the start goes those 5, not the band's 20 or 10.
    try testing.expectEqual(@as(f32, -5), autoScroll(true, 0, 8, 0, 0, 600, 56, 20, -5, 900));
    try testing.expectEqual(@as(f32, -5), autoScroll(true, 0, 8, 28, 0, 600, 56, 20, -5, 900));
    // Farther than a step: the band's speed.
    try testing.expectEqual(@as(f32, -10), autoScroll(true, 0, 8, 28, 0, 600, 56, 20, -12, 900));
    // The group's bottom 5 below the Filter band: a step toward the end goes those 5.
    try testing.expectEqual(@as(f32, 5), autoScroll(true, 0, 8, 600, 0, 600, 56, 20, -300, 605));
    try testing.expectEqual(@as(f32, 5), autoScroll(true, 0, 8, 572, 0, 600, 56, 20, -300, 605));
    try testing.expectEqual(@as(f32, 10), autoScroll(true, 0, 8, 572, 0, 600, 56, 20, -300, 612));
    // Step by step, the list never shows past the group's ends: each step's group end, scrolled, stays at the edge.
    var first: f32 = -37;
    while (autoScroll(true, 0, 8, 0, 0, 600, 56, 20, first, 900) != 0) first -= autoScroll(true, 0, 8, 0, 0, 600, 56, 20, first, 900);
    try testing.expectEqual(@as(f32, 0), first);
    var last: f32 = 637;
    while (autoScroll(true, 0, 8, 600, 0, 600, 56, 20, -300, last) != 0) last -= autoScroll(true, 0, 8, 600, 0, 600, 56, 20, -300, last);
    try testing.expectEqual(@as(f32, 600), last);
}

test "liftable: not with Activity, a filter, no connection or one row" {
    try testing.expect(liftable(false, false, true, 2));
    try testing.expect(!liftable(true, false, true, 4));
    try testing.expect(!liftable(false, true, true, 4));
    try testing.expect(!liftable(false, false, false, 4));
    try testing.expect(!liftable(false, false, true, 1));
    try testing.expect(!liftable(false, false, true, 0));
}

test "keepInView: a row wholly in view stays, at its edges too" {
    // A view from 0 to 600, the Filter band's top at 600.
    try testing.expectEqual(Keep.stay, keepInView(100, 56, 0, 600));
    try testing.expectEqual(Keep.stay, keepInView(0, 56, 0, 600));
    try testing.expectEqual(Keep.stay, keepInView(544, 56, 0, 600));
}

test "keepInView: above the view its top, below it its bottom" {
    // Partly above or wholly above: the top goes to the view's top.
    try testing.expectEqual(Keep.top, keepInView(-1, 56, 0, 600));
    try testing.expectEqual(Keep.top, keepInView(-400, 56, 0, 600));
    // Partly under the Filter band or wholly below: the bottom goes to the band's top.
    try testing.expectEqual(Keep.bottom, keepInView(545, 56, 0, 600));
    try testing.expectEqual(Keep.bottom, keepInView(900, 56, 0, 600));
    // A view that starts lower than the list's top.
    try testing.expectEqual(Keep.top, keepInView(90, 56, 100, 600));
    try testing.expectEqual(Keep.stay, keepInView(100, 56, 100, 600));
}

test "keepInView: a row the list did not lay out, and a row taller than the view" {
    const inf = std.math.inf(f32);
    try testing.expectEqual(Keep.top, keepInView(-inf, 56, 0, 600));
    try testing.expectEqual(Keep.bottom, keepInView(inf, 56, 0, 600));
    // Taller than the view: its top shows, from above or below.
    try testing.expectEqual(Keep.top, keepInView(700, 640, 0, 600));
    try testing.expectEqual(Keep.top, keepInView(inf, 640, 0, 600));
    try testing.expectEqual(Keep.top, keepInView(-50, 640, 0, 600));
    // Its top in view but its bottom under the band: still its top, the least it can show.
    try testing.expectEqual(Keep.top, keepInView(10, 640, 0, 600));
}

test "keepInView: a row of no known height shows its top" {
    const inf = std.math.inf(f32);
    const nan = std.math.nan(f32);
    try testing.expectEqual(Keep.top, keepInView(inf, nan, 0, 600));
    try testing.expectEqual(Keep.top, keepInView(-inf, nan, 0, 600));
    try testing.expectEqual(Keep.top, keepInView(600, nan, 0, 600));
    try testing.expectEqual(Keep.stay, keepInView(100, nan, 0, 600));
}

test "keepInView: no view, or no number, stays" {
    try testing.expectEqual(Keep.stay, keepInView(-400, 56, 0, 0));
    try testing.expectEqual(Keep.stay, keepInView(-400, 56, 600, 0));
    try testing.expectEqual(Keep.stay, keepInView(std.math.nan(f32), 56, 0, 600));
    try testing.expectEqual(Keep.stay, keepInView(-400, 56, 0, std.math.nan(f32)));
}

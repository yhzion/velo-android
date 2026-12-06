//! The swipe of a tab row in the sidebar (#309, #662): what a horizontal drag means, and what
//! the finger feels on its way. A left swipe past the reveal point shows Rename and Close at the
//! row's end; one that goes on past the full point closes the tab when it is let go there; a right
//! swipe past the reveal point hides the buttons; a shorter drag leaves the row as it was.
//!
//! Pure, no I/O and no state: the app keeps whether the row shows its buttons and where the drag
//! is, draws the row and runs the close. A drag is in px, left negative.
//!
//! The full point is 60 % of the row's width (`full_fraction`), and never nearer than twice the
//! reveal point. It is a distance the finger travels, not where the buttons end: the two buttons
//! take about 65 % of a 304 dp row (a 320 dp sidebar), but a swipe meant to show them needs only
//! pass the reveal point, so it stops well short of 60 %; and a thumb from the row's end still
//! reaches 60 % in one stroke. A row whose width is not known yet never closes.
//!
//! The values cross JNI as one code (`code`): the place's code plus four times the feel's.

const std = @import("std");

/// Where a drag leaves the row if it is let go now. Its code is what crosses JNI.
pub const Place = enum(u8) {
    /// No buttons.
    hidden = 0,
    /// Rename and Close at the row's end.
    buttons = 1,
    /// Letting go closes the tab.
    close = 2,
};

/// What the finger feels as the drag moves. Its code is what crosses JNI.
pub const Feel = enum(u8) {
    none = 0,
    /// A point crossed toward closing: the buttons would show, or the tab would close.
    on = 1,
    /// A point crossed back: the buttons would go, or the tab would no longer close.
    off = 2,
};

/// The row a drag is on.
pub const Row = struct {
    /// It shows its buttons from an earlier swipe.
    shown: bool,
    /// How far a drag goes to show or hide the buttons, in px (40 dp).
    reveal: f32,
    /// The row's width in px; 0 while it is not known.
    width: f32,
};

/// The full point's share of the row's width.
pub const full_fraction: f32 = 0.6;

/// How far left a drag goes to close the tab, in px; infinity for a row whose width is not known.
pub fn fullPoint(row: Row) f32 {
    if (!(row.width > 0)) return std.math.inf(f32);
    return @max(row.width * full_fraction, row.reveal * 2);
}

/// Where a drag of `drag` px leaves `row` if it is let go now.
pub fn place(row: Row, drag: f32) Place {
    if (drag <= -fullPoint(row)) return .close;
    if (drag <= -row.reveal) return .buttons;
    if (drag >= row.reveal) return .hidden;
    // Too short to be meant, either way.
    return if (row.shown) .buttons else .hidden;
}

/// What the finger feels as the drag on `row` goes from `before` to `after` px: each point it
/// crosses toward closing is felt as `.on`, each it crosses back as `.off`.
pub fn feel(row: Row, before: f32, after: f32) Feel {
    const was = @intFromEnum(place(row, before));
    const now = @intFromEnum(place(row, after));
    if (now > was) return .on;
    if (now < was) return .off;
    return .none;
}

/// A drag's move from `from` to `to` px on `row`: where it leaves the row and what is felt.
pub const Step = struct { place: Place, feel: Feel };

pub fn step(row: Row, from: f32, to: f32) Step {
    return .{ .place = place(row, to), .feel = feel(row, from, to) };
}

/// The code of `s` as it crosses JNI: the place's code plus four times the feel's.
pub fn code(s: Step) u8 {
    return @intFromEnum(s.place) | (@as(u8, @intFromEnum(s.feel)) << 2);
}

const testing = std.testing;

// A sidebar row 500 px wide, with 40 dp at 2.5x: the reveal point at 100 px, the full point at 300 px.
const hiding: Row = .{ .shown = false, .reveal = 100, .width = 500 };
const showing: Row = .{ .shown = true, .reveal = 100, .width = 500 };

test "TabSwipe: a short swipe leaves the row as it was" {
    try testing.expectEqual(Place.hidden, place(hiding, -60));
    try testing.expectEqual(Place.hidden, place(hiding, 60));
    try testing.expectEqual(Place.buttons, place(showing, -60));
    try testing.expectEqual(Place.buttons, place(showing, 60));
    try testing.expectEqual(Feel.none, feel(hiding, 0, -99));
}

test "TabSwipe: a left swipe past the reveal point shows the buttons" {
    try testing.expectEqual(Place.buttons, place(hiding, -100));
    try testing.expectEqual(Place.buttons, place(hiding, -299));
    // Already shown, a further left swipe short of the full point keeps them.
    try testing.expectEqual(Place.buttons, place(showing, -250));
}

test "TabSwipe: a right swipe past the reveal point hides the buttons" {
    try testing.expectEqual(Place.hidden, place(showing, 100));
    try testing.expectEqual(Place.hidden, place(hiding, 400));
}

test "TabSwipe: a swipe past the full point closes on release" {
    try testing.expectEqual(@as(f32, 300), fullPoint(hiding));
    try testing.expectEqual(Place.close, place(hiding, -300));
    try testing.expectEqual(Place.close, place(hiding, -500));
    try testing.expectEqual(Place.close, place(showing, -320));
}

test "TabSwipe: going back before release does not close" {
    // Past the full point and back short of it: the buttons show.
    try testing.expectEqual(Place.buttons, step(hiding, -400, -250).place);
    // Back short of the reveal point too: nothing.
    try testing.expectEqual(Place.hidden, step(hiding, -400, -40).place);
}

test "TabSwipe: the crossings are felt at both points, each way" {
    try testing.expectEqual(Feel.on, feel(hiding, -90, -110));
    try testing.expectEqual(Feel.on, feel(hiding, -290, -310));
    try testing.expectEqual(Feel.off, feel(hiding, -310, -290));
    try testing.expectEqual(Feel.off, feel(hiding, -110, -90));
    // One move over both points is felt once.
    try testing.expectEqual(Feel.on, feel(hiding, -50, -400));
    // Shown: a right swipe past the reveal point would hide the buttons.
    try testing.expectEqual(Feel.off, feel(showing, 90, 110));
    // Between the points nothing is crossed.
    try testing.expectEqual(Feel.none, feel(hiding, -120, -280));
    try testing.expectEqual(Feel.none, feel(hiding, -320, -490));
}

test "TabSwipe: the full point is never nearer than twice the reveal point, and an unknown width never closes" {
    const narrow: Row = .{ .shown = false, .reveal = 100, .width = 250 };
    try testing.expectEqual(@as(f32, 200), fullPoint(narrow));
    try testing.expectEqual(Place.buttons, place(narrow, -180));
    const unknown: Row = .{ .shown = false, .reveal = 100, .width = 0 };
    try testing.expectEqual(Place.buttons, place(unknown, -10_000));
    const nan: Row = .{ .shown = false, .reveal = 100, .width = std.math.nan(f32) };
    try testing.expectEqual(Place.buttons, place(nan, -10_000));
}

test "TabSwipe: the code as it crosses JNI" {
    try testing.expectEqual(@as(u8, 0), code(step(hiding, 0, -10)));
    try testing.expectEqual(@as(u8, 1 + 4 * 1), code(step(hiding, -90, -110)));
    try testing.expectEqual(@as(u8, 2 + 4 * 1), code(step(hiding, -290, -310)));
    try testing.expectEqual(@as(u8, 1 + 4 * 2), code(step(hiding, -310, -290)));
    try testing.expectEqual(@as(u8, 0 + 4 * 2), code(step(showing, 90, 110)));
}

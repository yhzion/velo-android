//! What happened to a key of the key bar, from what the bar tells as it happens (#384): a finger
//! came down on the key, left it, or its touch was taken away, and the bar sent the key, by a hold
//! or not. The one source of each key's moments: the feel plays them (`KeyFeel.zig`), and a key's
//! sound (#385) and the alignment of the senses (#386) take the same moments.
//!
//! Pure, std only, no state of its own: the caller keeps one `State` per key and passes it back.
//! A finger's key is told as it lands and as it leaves, and not again as the bar sends it after
//! that; each key a hold sends is a repeat; a key sent with no finger (a screen reader's or a
//! keyboard's click) is told once, as a click. A touch taken away tells only that.
const std = @import("std");

/// Where a key's stroke is. Codes cross JNI as these numbers.
pub const State = enum(u8) {
    /// No finger on the key, and nothing of a stroke left over.
    idle = 0,
    /// A finger holds the key, and the bar has not sent it.
    held = 1,
    /// A finger holds the key, and a hold sent it: no send follows the finger's leaving.
    held_sent = 2,
    /// The finger just left the key, and the bar sends it next: that send is not told again.
    released = 3,
};

/// What the bar told. Codes cross JNI as these numbers.
pub const Event = enum(u8) {
    /// A finger came down on the key.
    down = 0,
    /// The finger left the screen on the key.
    up = 1,
    /// The touch became a scroll, left the key or was taken away.
    cancel = 2,
    /// The bar sent the key, not repeated.
    sent = 3,
    /// The bar sent the key again: a hold repeats it.
    sent_repeat = 4,
};

/// What happened. Codes cross JNI as these numbers, and are the same in `KeyFeel.Moment`.
pub const Moment = enum(u8) {
    down = 0,
    up = 1,
    cancel = 2,
    repeat = 3,
    click = 4,
};

/// How long a quick tap holds a key, in ms: the time from the finger landing to its leaving.
/// A press and its lift played with no finger (the settings' preview of a key sound) are this
/// far apart, as the design's Try your key feel bar has them. derived: a brisk tap on glass.
pub const tap_ms: u16 = 110;

/// A key's next state, and what happened, if anything is told.
pub const Step = struct {
    state: State,
    moment: ?Moment,
};

/// What `event` on a key in `state` makes happen. `repeats`: whether a hold repeats the key (a
/// hold sends it at the long-press timeout, then at each repeat).
pub fn step(state: State, event: Event, repeats: bool) Step {
    return switch (event) {
        .down => .{ .state = .held, .moment = .down },
        // A send already came while the finger held it: none follows.
        .up => .{ .state = if (state == .held_sent) .idle else .released, .moment = .up },
        .cancel => .{ .state = .idle, .moment = .cancel },
        .sent_repeat => .{ .state = if (state == .held) .held_sent else state, .moment = .repeat },
        .sent => switch (state) {
            // The send that follows the finger's leaving: told already, as it left.
            .released => .{ .state = .idle, .moment = null },
            // A hold's first send. A key that does not repeat is never sent while held: that send
            // is a screen reader's or a keyboard's click.
            .held => if (repeats) .{ .state = .held_sent, .moment = .repeat } else .{ .state = .held, .moment = .click },
            .held_sent, .idle => .{ .state = state, .moment = .click },
        },
    };
}

/// A step as it crosses JNI: the state's code in bits 0-7, and the moment's code + 1 in bits 8-15
/// (0 when nothing is told).
pub fn pack(s: Step) i32 {
    const moment: i32 = if (s.moment) |m| @as(i32, @intFromEnum(m)) + 1 else 0;
    return @as(i32, @intFromEnum(s.state)) | (moment << 8);
}

/// `step` from codes as they cross JNI: an unknown state is idle; an unknown event changes
/// nothing and tells nothing.
pub fn stepCodes(state: i32, event: i32, repeats: bool) i32 {
    const s = std.enums.fromInt(State, state) orelse .idle;
    const e = std.enums.fromInt(Event, event) orelse return pack(.{ .state = s, .moment = null });
    return pack(step(s, e, repeats));
}

// ---- Tests ----

const testing = std.testing;

fn expectStep(state: State, moment: ?Moment, got: Step) !void {
    try testing.expectEqual(Step{ .state = state, .moment = moment }, got);
}

/// The moments of `events` on one key, from idle, and the state it ends in.
fn run(events: []const Event, repeats: bool, out: []?Moment) State {
    var s: State = .idle;
    for (events, 0..) |e, i| {
        const r = step(s, e, repeats);
        out[i] = r.moment;
        s = r.state;
    }
    return s;
}

test "the whole table" {
    const S = State;
    const cases = [_]struct { S, Event, bool, S, ?Moment }{
        // A finger lands: from anywhere, held.
        .{ .idle, .down, false, .held, .down },
        .{ .held, .down, true, .held, .down },
        .{ .held_sent, .down, true, .held, .down },
        .{ .released, .down, false, .held, .down },
        // It leaves: the send that follows is not told, unless a hold sent it already.
        .{ .held, .up, false, .released, .up },
        .{ .held, .up, true, .released, .up },
        .{ .held_sent, .up, true, .idle, .up },
        .{ .idle, .up, false, .released, .up },
        .{ .released, .up, false, .released, .up },
        // Taken away: nothing more of this stroke.
        .{ .idle, .cancel, false, .idle, .cancel },
        .{ .held, .cancel, true, .idle, .cancel },
        .{ .held_sent, .cancel, true, .idle, .cancel },
        .{ .released, .cancel, false, .idle, .cancel },
        // Sent: after the finger left, nothing; while held, a hold's first send or someone else's click.
        .{ .released, .sent, false, .idle, null },
        .{ .released, .sent, true, .idle, null },
        .{ .held, .sent, true, .held_sent, .repeat },
        .{ .held, .sent, false, .held, .click },
        .{ .held_sent, .sent, true, .held_sent, .click },
        .{ .idle, .sent, false, .idle, .click },
        .{ .idle, .sent, true, .idle, .click },
        // Repeated: always a repeat.
        .{ .held, .sent_repeat, true, .held_sent, .repeat },
        .{ .held_sent, .sent_repeat, true, .held_sent, .repeat },
        .{ .idle, .sent_repeat, true, .idle, .repeat },
        .{ .released, .sent_repeat, true, .released, .repeat },
    };
    for (cases) |c| try expectStep(c[3], c[4], step(c[0], c[1], c[2]));
    // Every state meets every event in the table: 4 states × 5 events.
    var seen: [4][5]bool = @splat(@splat(false));
    for (cases) |c| seen[@intFromEnum(c[0])][@intFromEnum(c[1])] = true;
    for (seen) |row| for (row) |b| try testing.expect(b);
}

test "a tap: down and up, and nothing as the key is sent after it" {
    var out: [3]?Moment = undefined;
    try testing.expectEqual(State.idle, run(&.{ .down, .up, .sent }, false, &out));
    try testing.expectEqualSlices(?Moment, &.{ .down, .up, null }, &out);
}

test "a hold: down, a repeat for each send, and up with no send after it" {
    var out: [5]?Moment = undefined;
    try testing.expectEqual(State.idle, run(&.{ .down, .sent, .sent_repeat, .sent_repeat, .up }, true, &out));
    try testing.expectEqualSlices(?Moment, &.{ .down, .repeat, .repeat, .repeat, .up }, &out);
    // A screen reader's click on it afterwards is a click.
    try testing.expectEqual(Moment.click, step(.idle, .sent, true).moment.?);
}

test "a touch that turns into a scroll: down and cancel, nothing sent" {
    var out: [2]?Moment = undefined;
    try testing.expectEqual(State.idle, run(&.{ .down, .cancel }, true, &out));
    try testing.expectEqualSlices(?Moment, &.{ .down, .cancel }, &out);
}

test "a keyboard's click while a finger holds a key that does not repeat is a click" {
    var out: [4]?Moment = undefined;
    try testing.expectEqual(State.idle, run(&.{ .down, .sent, .up, .sent }, false, &out));
    try testing.expectEqualSlices(?Moment, &.{ .down, .click, .up, null }, &out);
}

test "pack and stepCodes" {
    try testing.expectEqual(@as(i32, 1 | (1 << 8)), pack(.{ .state = .held, .moment = .down }));
    try testing.expectEqual(@as(i32, 0), pack(.{ .state = .idle, .moment = null }));
    try testing.expectEqual(@as(i32, 3 | (2 << 8)), stepCodes(1, 1, false));
    try testing.expectEqual(@as(i32, 2 | (4 << 8)), stepCodes(1, 3, true));
    // An unknown state is idle; an unknown event changes and tells nothing.
    try testing.expectEqual(@as(i32, 0 | (5 << 8)), stepCodes(9, 3, false));
    try testing.expectEqual(@as(i32, 2), stepCodes(2, 9, true));
}

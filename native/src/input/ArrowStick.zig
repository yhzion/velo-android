//! The key bar's Arrows key (#669): one key for the four arrows, held like a joystick. Where the
//! finger lands on the key is the stick's centre, and while the finger stays within the dead zone
//! around that point nothing is sent. Slid out of it, the finger points to the arrow of the larger
//! axis of its offset. Held there, the key sends that arrow as a held arrow key does: once the
//! hold's delay after the finger left the dead zone, then once each interval, and Up and Down and
//! Left and Right have their own (#792, the settings' Repeat delay and intervals; the 60 ms of
//! every held key until the person chooses). Slid to another arrow, it sends
//! that one from the next place on the beat; back in the dead zone, it stops, and the next slide
//! out of it is a new hold. A finger that lifts outside the dead zone sends the arrow it lifts
//! toward, once, as a tap of that arrow key sends it, unless that arrow is the last one the hold
//! sent: before the hold sent anything that is a flick, and after a turn to an arrow the beat had
//! no place for yet, it is the turn's one send.
//!
//! The centre is the landing point and not the key's own: a fingertip covers most of a 44 dp cap,
//! so a finger that lands off the middle has not pointed anywhere yet, and a tap anywhere on the
//! key sends nothing.
//!
//! Pure, std only, no state of its own: the caller keeps its key's `State` and passes it back with
//! each event (as it crosses JNI, `pack`), with the finger's offset from where it landed and the
//! dead zone's radius in px on one scale, the time in ms on a clock that only goes forward, and the
//! hold's delay and its two intervals in ms (the settings' Joystick part, #792; until the person
//! chooses, Android's long-press timeout and the 60 ms of every held key). While the finger points
//! to an arrow, a step names when to tell `due` if nothing else comes first (`Step.wake`).
const std = @import("std");

/// The interval the key bar gives a hold until the person chooses another (#792): the 60 ms of every
/// held key of the bar, which its sounds and haptics follow. The settings' default is this.
pub const repeat_interval_ms = @import("KeyOnset.zig").repeat_interval_ms;

/// The hold's timing, in ms: how long after the finger leaves the dead zone the first arrow goes,
/// and then how far apart the arrows go, Up and Down apart from Left and Right (#792). The settings'
/// Joystick part gives them; until the person chooses, `delay_ms` is Android's long-press timeout and
/// both intervals are `repeat_interval_ms`.
pub const Timing = struct {
    /// From the finger's leaving the dead zone to the first send: the settings' Repeat delay.
    delay_ms: i64,
    /// From each send to the next while the finger points up or down: the settings' Up and Down interval.
    vertical_ms: i64,
    /// The same while it points left or right: the settings' Left and Right interval.
    horizontal_ms: i64,

    /// The interval of `arrow`'s axis.
    pub fn interval(self: Timing, arrow: Arrow) i64 {
        return switch (arrow) {
            .up, .down => self.vertical_ms,
            .left, .right => self.horizontal_ms,
        };
    }
};

/// An arrow the key sends. Codes cross JNI as these numbers, 0 for none.
pub const Arrow = enum(u3) {
    up = 1,
    down = 2,
    left = 3,
    right = 4,
};

/// What the bar tells. Codes cross JNI as these numbers.
pub const Event = enum(u3) {
    /// A finger landed on the key: the point the offsets after it are counted from.
    down = 0,
    /// The finger moved.
    move = 1,
    /// The finger left the screen.
    up = 2,
    /// The touch was taken away.
    cancel = 3,
    /// The time the last step named (`Step.wake`) came, and nothing else did.
    due = 4,
};

/// The Arrows key of one bar.
pub const State = struct {
    /// Whether a finger is on the key.
    touching: bool = false,
    /// The arrow the finger points to; null within the dead zone.
    toward: ?Arrow = null,
    /// Whether the hold sent `toward` since the finger came to it: those sends end as it leaves.
    running: bool = false,
    /// The last arrow the hold sent since the finger last left the dead zone: a lift toward it sends
    /// nothing more, a lift toward another sends that one.
    last: ?Arrow = null,
    /// When the hold sends next, in ms, if the finger points to an arrow then: the hold's delay after
    /// the finger left the dead zone, then one interval after each send.
    due_ms: i64 = 0,
};

/// The key's next state, and what to do now.
pub const Step = struct {
    state: State,
    /// The arrow to send now.
    send: ?Arrow = null,
    /// Whether `send` is sent as a tap of its key sends it, as the finger lifts (a flick, or a turn
    /// the hold had not sent yet), rather than a hold's.
    flick: bool = false,
    /// The arrow whose run of sends ends now: the hold sent it, and the finger left it, lifted or
    /// was taken away.
    stop: ?Arrow = null,

    /// When to tell `due` if nothing else comes first, in ms: while the finger points to an arrow,
    /// when the hold sends it next.
    pub fn wake(self: Step) ?i64 {
        const s = self.state;
        return if (s.touching and s.toward != null) s.due_ms else null;
    }
};

/// The arrow a finger `dx`, `dy` px from where it landed points to (y grows downward), with a dead
/// zone of `slop` px around that point: none within it, its edge too; else the arrow of the larger
/// axis, and sideways on a diagonal itself.
pub fn toward(dx: f32, dy: f32, slop: f32) ?Arrow {
    // Also none for an offset that is not a number.
    if (!(dx * dx + dy * dy > slop * slop)) return null;
    if (@abs(dx) >= @abs(dy)) return if (dx > 0) .right else .left;
    return if (dy > 0) .down else .up;
}

/// What `event` on the key in state `s` makes happen, at `now_ms`, the finger `dx`, `dy` px from
/// where it landed, with a dead zone of `slop` px and the hold's `timing`.
pub fn step(s: State, event: Event, dx: f32, dy: f32, slop: f32, now_ms: i64, timing: Timing) Step {
    switch (event) {
        // A landing with a touch still on the key (its end never told) ends that touch's run.
        .down => return .{ .state = .{ .touching = true }, .stop = running(s) },
        .cancel => return .{ .state = .{}, .stop = running(s) },
        .up => {
            if (!s.touching) return .{ .state = .{} };
            const to = toward(dx, dy, slop);
            const once = to != null and to != s.last;
            return .{ .state = .{}, .stop = running(s), .send = if (once) to else null, .flick = once };
        },
        .move => {
            if (!s.touching) return .{ .state = s };
            const to = toward(dx, dy, slop);
            if (to == s.toward) return holdSends(s, now_ms, timing);
            var next = s;
            next.toward = to;
            next.running = false;
            if (to == null) {
                // Back in the dead zone: the hold stops, and the next slide out is a new one.
                next.last = null;
            } else if (s.toward == null) {
                // Out of the dead zone: a new hold, which sends the delay from now.
                next.due_ms = now_ms +| @max(timing.delay_ms, 0);
            }
            // From one arrow to another, the hold goes on: the new arrow is sent when the old one
            // would have been.
            var out = holdSends(next, now_ms, timing);
            out.stop = running(s);
            return out;
        },
        .due => return if (s.touching) holdSends(s, now_ms, timing) else .{ .state = s },
    }
}

/// The arrow whose run of sends goes on in `s`, if any.
fn running(s: State) ?Arrow {
    return if (s.running) s.toward else null;
}

/// The hold sends the arrow the finger points to if its time came. A send within
/// `min(interval, repeat_interval_ms)` of its time keeps the beat; a later one (the caller was late,
/// or the finger came to an arrow after its time went by) starts the beat anew from now: the places
/// missed are skipped, never sent all at once. The send is on the arrow's own interval: a turn from
/// Right to Up goes on at Up and Down's. A slow interval does not widen the 60 ms grace, so a busy
/// stretch on a 120 or 200 ms hold never fires two arrows back to back.
fn holdSends(s: State, now_ms: i64, timing: Timing) Step {
    const arrow = s.toward orelse return .{ .state = s };
    if (now_ms < s.due_ms) return .{ .state = s };
    // A beat of no length would ask to be told again at once, for ever: the least is 1 ms.
    const interval = @max(timing.interval(arrow), 1);
    const place = if (now_ms -| s.due_ms < @min(interval, repeat_interval_ms)) s.due_ms else now_ms;
    var next = s;
    next.due_ms = place +| interval;
    next.running = true;
    next.last = arrow;
    return .{ .state = next, .send = arrow };
}

// ---- Across JNI ----

/// The least and the most time `pack` keeps: 48 bits.
const min_time: i64 = -(1 << 47);
const max_time: i64 = (1 << 47) - 1;

fn arrowBits(a: ?Arrow) i64 {
    return if (a) |x| @intFromEnum(x) else 0;
}

fn arrowOf(bits: i64) ?Arrow {
    return std.enums.fromInt(Arrow, bits & 7);
}

/// A step as it crosses JNI. The state: the arrow the finger points to in bits 0-2 (an `Arrow`
/// code, 0 for none), whether a finger is on the key in bit 3, `running` in bit 4, `last` in bits
/// 5-7, and `due_ms` from bit 16, as a signed number (kept within 48 bits). What to do now: the
/// arrow to send in bits 8-10, whether it is sent as a tap in bit 11, the arrow whose sends end in
/// bits 12-14, and in bit 15 whether there is a wake, which is then `due_ms`.
pub fn pack(st: Step) i64 {
    const s = st.state;
    var bits: i64 = arrowBits(s.toward);
    if (s.touching) bits |= 1 << 3;
    if (s.running) bits |= 1 << 4;
    bits |= arrowBits(s.last) << 5;
    bits |= arrowBits(st.send) << 8;
    if (st.flick) bits |= 1 << 11;
    bits |= arrowBits(st.stop) << 12;
    if (st.wake() != null) bits |= 1 << 15;
    return (std.math.clamp(s.due_ms, min_time, max_time) << 16) | bits;
}

/// The state a packed step leaves; what it told is not read.
pub fn unpack(code: i64) State {
    return .{
        .toward = arrowOf(code),
        .touching = code & (1 << 3) != 0,
        .running = code & (1 << 4) != 0,
        .last = arrowOf(code >> 5),
        .due_ms = code >> 16,
    };
}

/// `step` on values as they cross JNI: an unknown event changes nothing and tells nothing.
pub fn stepCode(state: i64, event: i32, dx: f32, dy: f32, slop: f32, now_ms: i64, delay_ms: i64, vertical_ms: i64, horizontal_ms: i64) i64 {
    const s = unpack(state);
    const e = std.enums.fromInt(Event, event) orelse return pack(.{ .state = s });
    return pack(step(s, e, dx, dy, slop, now_ms, .{ .delay_ms = delay_ms, .vertical_ms = vertical_ms, .horizontal_ms = horizontal_ms }));
}

// ---- Tests ----

const testing = std.testing;

/// The dead zone the tests use: Android's touch dead_zone of 8 dp at 420 dpi (2.625 px per dp).
const dead_zone: f32 = 21;
/// The long-press timeout the tests use: Android's default, which is the settings' Repeat delay until it is changed.
const hold: i64 = 400;
/// The hold the tests use unless one gives its own: the long-press timeout, and the 60 ms of every held key both ways.
const default_timing: Timing = .{ .delay_ms = hold, .vertical_ms = repeat_interval_ms, .horizontal_ms = repeat_interval_ms };

/// One key told events as a bar tells them, keeping what it sent.
const Stick = struct {
    state: State = .{},
    /// The hold's timing; the tests' default unless a test gives its own.
    timing: Timing = default_timing,
    sends: [64]Arrow = undefined,
    times: [64]i64 = undefined,
    flicks: usize = 0,
    n: usize = 0,

    fn at(self: *Stick, event: Event, dx: f32, dy: f32, now: i64) Step {
        const out = step(self.state, event, dx, dy, dead_zone, now, self.timing);
        self.state = out.state;
        if (out.send) |a| {
            self.sends[self.n] = a;
            self.times[self.n] = now;
            self.n += 1;
            if (out.flick) self.flicks += 1;
        }
        return out;
    }

    /// When the key asks to be told `due` next.
    fn wake(self: Stick) ?i64 {
        return (Step{ .state = self.state }).wake();
    }

    /// Tells `due` at each wake up to `until`, as the bar's timer does while nothing moves.
    fn wait(self: *Stick, until: i64) void {
        while (self.wake()) |w| {
            if (w > until) return;
            _ = self.at(.due, 0, 0, w);
        }
    }

    fn sent(self: *const Stick) []const Arrow {
        return self.sends[0..self.n];
    }
};

test "ArrowStick: within the dead zone nothing is sent, by a hold or a lift" {
    var k: Stick = .{};
    _ = k.at(.down, 0, 0, 1000);
    // Inside, and on the edge itself (21 px straight right).
    for ([_][2]f32{ .{ 5, 5 }, .{ -14, 15 }, .{ 21, 0 }, .{ 0, -21 } }) |o| {
        const out = k.at(.move, o[0], o[1], 1100);
        try testing.expectEqual(@as(?Arrow, null), out.send);
        try testing.expectEqual(@as(?i64, null), out.wake());
    }
    k.wait(5000);
    const lift = k.at(.up, 10, -10, 5000);
    try testing.expectEqual(@as(?Arrow, null), lift.send);
    try testing.expectEqual(@as(usize, 0), k.n);
    // A tap: down and up where it landed.
    _ = k.at(.down, 0, 0, 6000);
    _ = k.at(.up, 0, 0, 6050);
    try testing.expectEqual(@as(usize, 0), k.n);
}

test "ArrowStick: a flick up sends one Up as its finger lifts" {
    var k: Stick = .{};
    _ = k.at(.down, 0, 0, 0);
    const out = k.at(.move, 2, -30, 16);
    try testing.expectEqual(@as(?Arrow, null), out.send);
    // It would send at the long-press timeout after it left the dead zone.
    try testing.expectEqual(@as(?i64, 16 + hold), out.wake());
    _ = k.at(.move, 3, -60, 32);
    const lift = k.at(.up, 4, -80, 48);
    try testing.expectEqual(@as(?Arrow, .up), lift.send);
    try testing.expect(lift.flick);
    try testing.expectEqualSlices(Arrow, &.{.up}, k.sent());
    // Nothing more after it.
    try testing.expectEqual(@as(?i64, null), lift.wake());
    k.wait(10_000);
    try testing.expectEqual(@as(usize, 1), k.n);
    // A finger that lands and lifts away with no move between is a flick too.
    _ = k.at(.down, 0, 0, 20_000);
    try testing.expectEqual(@as(?Arrow, .up), k.at(.up, 0, -50, 20_030).send);
    // Just before the long-press timeout, still a flick: the hold has sent nothing yet.
    _ = k.at(.down, 0, 0, 30_000);
    _ = k.at(.move, 0, -50, 30_000);
    const late = k.at(.up, 0, -50, 30_000 + hold - 1);
    try testing.expect(late.flick);
    try testing.expectEqual(@as(usize, 3), k.flicks);
}

test "ArrowStick: a hold to the right sends Right at the long-press timeout, then each repeat interval" {
    var k: Stick = .{};
    _ = k.at(.down, 0, 0, 1000);
    try testing.expectEqual(@as(?Arrow, null), k.at(.move, 40, 3, 1010).send);
    k.wait(1010 + hold - 1);
    try testing.expectEqual(@as(usize, 0), k.n);
    k.wait(1010 + hold + 4 * repeat_interval_ms);
    try testing.expectEqualSlices(Arrow, &.{ .right, .right, .right, .right, .right }, k.sent());
    try testing.expectEqual(@as(i64, 1010 + hold), k.times[0]);
    for (1..k.n) |i| try testing.expectEqual(@as(i64, @import("KeyOnset.zig").repeat_interval_ms), k.times[i] - k.times[i - 1]);
    try testing.expectEqual(@as(usize, 0), k.flicks);
    // Moving within the arrow sends nothing of its own, and keeps the beat.
    const next = k.times[k.n - 1] + repeat_interval_ms;
    try testing.expectEqual(@as(?Arrow, null), k.at(.move, 90, -10, next - 5).send);
    try testing.expectEqual(@as(?i64, next), k.wake());
    // A timer a little late keeps its place on the beat; one later than an interval starts it anew,
    // and the places it missed are not sent.
    _ = k.at(.due, 0, 0, next + 10);
    try testing.expectEqual(@as(?i64, next + repeat_interval_ms), k.wake());
    _ = k.at(.due, 0, 0, next + repeat_interval_ms + 90);
    try testing.expectEqual(@as(?i64, next + 2 * repeat_interval_ms + 90), k.wake());
    try testing.expectEqual(@as(usize, 7), k.n);
    // The lift sends nothing more: the hold sent already. Its run ends.
    const lift = k.at(.up, 90, -10, next + 200);
    try testing.expectEqual(@as(?Arrow, null), lift.send);
    try testing.expectEqual(@as(?Arrow, .right), lift.stop);
    try testing.expectEqual(@as(usize, 7), k.n);
}

test "ArrowStick: sliding to another arrow switches to it at the next place on the beat" {
    var k: Stick = .{};
    _ = k.at(.down, 0, 0, 0);
    _ = k.at(.move, 50, 0, 0);
    k.wait(hold + repeat_interval_ms);
    try testing.expectEqualSlices(Arrow, &.{ .right, .right }, k.sent());
    // Up, between two places: Right's run ends, and Up comes on the next place.
    const turn = k.at(.move, 0, -50, hold + repeat_interval_ms + 10);
    try testing.expectEqual(@as(?Arrow, .right), turn.stop);
    try testing.expectEqual(@as(?Arrow, null), turn.send);
    try testing.expectEqual(@as(?i64, hold + 2 * repeat_interval_ms), turn.wake());
    k.wait(hold + 3 * repeat_interval_ms);
    try testing.expectEqualSlices(Arrow, &.{ .right, .right, .up, .up }, k.sent());
    // Down, straight across the dead zone's far side: Up's run ends in turn.
    try testing.expectEqual(@as(?Arrow, .up), k.at(.move, 0, 50, hold + 3 * repeat_interval_ms + 1).stop);

    // Before the hold sent anything, a turn keeps the hold's time and ends no run.
    var t: Stick = .{};
    _ = t.at(.down, 0, 0, 0);
    _ = t.at(.move, 50, 0, 10);
    const early = t.at(.move, 0, -50, 200);
    try testing.expectEqual(@as(?Arrow, null), early.stop);
    try testing.expectEqual(@as(?i64, 10 + hold), early.wake());
    t.wait(10 + hold);
    try testing.expectEqualSlices(Arrow, &.{.up}, t.sent());
}

test "ArrowStick: a lift right after a turn sends the arrow turned to once, and a lift on the held one nothing more" {
    // Right held and sent, then up, then lifted before Up's place on the beat: one Up, as a tap of it.
    var k: Stick = .{};
    _ = k.at(.down, 0, 0, 0);
    _ = k.at(.move, 50, 0, 0);
    k.wait(hold + repeat_interval_ms);
    try testing.expectEqualSlices(Arrow, &.{ .right, .right }, k.sent());
    _ = k.at(.move, 0, -50, hold + repeat_interval_ms + 10);
    const lift = k.at(.up, 0, -50, hold + repeat_interval_ms + 30);
    try testing.expectEqual(@as(?Arrow, .up), lift.send);
    try testing.expect(lift.flick);
    // Right's run ended at the turn, so the lift ends none.
    try testing.expectEqual(@as(?Arrow, null), lift.stop);
    try testing.expectEqual(@as(?i64, null), lift.wake());
    try testing.expectEqualSlices(Arrow, &.{ .right, .right, .up }, k.sent());
    k.wait(10_000);
    try testing.expectEqual(@as(usize, 3), k.n);

    // Right held and sent, lifted still on Right between two places: nothing more.
    var r: Stick = .{};
    _ = r.at(.down, 0, 0, 0);
    _ = r.at(.move, 50, 0, 0);
    r.wait(hold + repeat_interval_ms);
    const still = r.at(.up, 50, 0, hold + repeat_interval_ms + 30);
    try testing.expectEqual(@as(?Arrow, null), still.send);
    try testing.expectEqual(@as(?Arrow, .right), still.stop);
    try testing.expectEqual(@as(usize, 2), r.n);

    // Right sent, a turn to Up and back to Right before Up's place: Right was the last sent, so nothing.
    var b: Stick = .{};
    _ = b.at(.down, 0, 0, 0);
    _ = b.at(.move, 50, 0, 0);
    b.wait(hold);
    _ = b.at(.move, 0, -50, hold + 10);
    _ = b.at(.move, 50, 0, hold + 20);
    try testing.expectEqual(@as(?Arrow, null), b.at(.up, 50, 0, hold + 30).send);
    try testing.expectEqualSlices(Arrow, &.{.right}, b.sent());
}

test "ArrowStick: back in the dead zone the hold stops, and a slide out again is a new hold" {
    var k: Stick = .{};
    _ = k.at(.down, 0, 0, 0);
    _ = k.at(.move, 50, 0, 0);
    k.wait(hold + repeat_interval_ms);
    try testing.expectEqual(@as(usize, 2), k.n);
    const back = k.at(.move, 3, 2, hold + repeat_interval_ms + 10);
    try testing.expectEqual(@as(?Arrow, .right), back.stop);
    try testing.expectEqual(@as(?i64, null), back.wake());
    k.wait(10_000);
    try testing.expectEqual(@as(usize, 2), k.n);
    // Out again: a hold of its own, which waits a long-press timeout ...
    const out = k.at(.move, 50, 0, 10_000);
    try testing.expectEqual(@as(?Arrow, null), out.send);
    try testing.expectEqual(@as(?i64, 10_000 + hold), out.wake());
    // ... and so lifted before it, a flick.
    const lift = k.at(.up, 50, 0, 10_100);
    try testing.expectEqual(@as(?Arrow, .right), lift.send);
    try testing.expect(lift.flick);
    // A lift in the dead zone after a hold sends nothing.
    var c: Stick = .{};
    _ = c.at(.down, 0, 0, 0);
    _ = c.at(.move, 50, 0, 0);
    c.wait(hold);
    _ = c.at(.move, 0, 0, hold + 10);
    try testing.expectEqual(@as(?Arrow, null), c.at(.up, 0, 0, hold + 20).send);
    try testing.expectEqual(@as(usize, 1), c.n);
}

test "ArrowStick: the larger axis wins near a diagonal" {
    try testing.expectEqual(@as(?Arrow, .right), toward(20, -19, dead_zone));
    try testing.expectEqual(@as(?Arrow, .up), toward(19, -20, dead_zone));
    try testing.expectEqual(@as(?Arrow, .left), toward(-20, 19, dead_zone));
    try testing.expectEqual(@as(?Arrow, .down), toward(-19, 20, dead_zone));
    // On a diagonal itself, sideways.
    try testing.expectEqual(@as(?Arrow, .right), toward(30, 30, dead_zone));
    try testing.expectEqual(@as(?Arrow, .left), toward(-30, -30, dead_zone));
    // Not a number points nowhere.
    try testing.expectEqual(@as(?Arrow, null), toward(std.math.nan(f32), 40, dead_zone));
    // A hold just right of the diagonal sends Right; just past it, Up.
    var k: Stick = .{};
    _ = k.at(.down, 0, 0, 0);
    _ = k.at(.move, 40, -39, 0);
    k.wait(hold);
    _ = k.at(.move, 39, -40, hold + 1);
    k.wait(hold + repeat_interval_ms);
    try testing.expectEqualSlices(Arrow, &.{ .right, .up }, k.sent());
}

test "ArrowStick: a touch taken away ends the hold and sends nothing" {
    var k: Stick = .{};
    _ = k.at(.down, 0, 0, 0);
    _ = k.at(.move, -50, 0, 0);
    k.wait(hold);
    const gone = k.at(.cancel, 0, 0, hold + 10);
    try testing.expectEqual(@as(?Arrow, .left), gone.stop);
    try testing.expectEqual(@as(?Arrow, null), gone.send);
    try testing.expectEqual(State{}, gone.state);
    // Taken away before it sent: nothing at all, and no flick at a later lift.
    _ = k.at(.down, 0, 0, 1000);
    _ = k.at(.move, -50, 0, 1000);
    const early = k.at(.cancel, 0, 0, 1100);
    try testing.expectEqual(@as(?Arrow, null), early.stop);
    try testing.expectEqual(@as(?Arrow, null), k.at(.up, -50, 0, 1200).send);
    try testing.expectEqual(@as(usize, 1), k.n);
    // A move or a due with no finger on the key does nothing.
    try testing.expectEqual(@as(?Arrow, null), k.at(.move, 80, 0, 5000).send);
    try testing.expectEqual(@as(?Arrow, null), k.at(.due, 0, 0, 9000).send);
}

test "ArrowStick: a step crosses JNI whole, in the bits the app reads" {
    var k: Stick = .{};
    _ = k.at(.down, 0, 0, 1000);
    _ = k.at(.move, 50, 0, 1000);
    const first = step(k.state, .due, 0, 0, dead_zone, 1000 + hold, default_timing);
    const code = pack(first);
    try testing.expectEqual(first.state, unpack(code));
    // Right (4) last sent in bits 5-7 and sent now in bits 8-10, no flick, no stop, and a wake at the
    // next place, from bit 16.
    try testing.expectEqual(@as(i64, 4), (code >> 5) & 7);
    try testing.expectEqual(@as(i64, 4), (code >> 8) & 7);
    try testing.expectEqual(@as(i64, 0), (code >> 11) & 1);
    try testing.expectEqual(@as(i64, 0), (code >> 12) & 7);
    try testing.expectEqual(@as(i64, 1), (code >> 15) & 1);
    try testing.expectEqual(@as(i64, 1000 + hold + repeat_interval_ms), code >> 16);
    // The same through the codes, from the state packed before it.
    try testing.expectEqual(code, stepCode(pack(.{ .state = k.state }), @intFromEnum(Event.due), 0, 0, dead_zone, 1000 + hold, hold, repeat_interval_ms, repeat_interval_ms));
    // A flick up (1) lifted: bit 11, and nothing to wake for.
    const flick = stepCode(stepCode(stepCode(0, 0, 0, 0, dead_zone, 0, hold, repeat_interval_ms, repeat_interval_ms), 1, 0, -50, dead_zone, 10, hold, repeat_interval_ms, repeat_interval_ms), 2, 0, -50, dead_zone, 20, hold, repeat_interval_ms, repeat_interval_ms);
    try testing.expectEqual(@as(i64, 1), (flick >> 8) & 7);
    try testing.expectEqual(@as(i64, 1), (flick >> 11) & 1);
    try testing.expectEqual(@as(i64, 0), (flick >> 15) & 1);
    // A run ended: Left (3) in bits 12-14.
    const left = stepCode(pack(.{ .state = .{ .touching = true, .toward = .left, .running = true, .last = .left, .due_ms = 500 } }), 3, 0, 0, dead_zone, 480, hold, repeat_interval_ms, repeat_interval_ms);
    try testing.expectEqual(@as(i64, 3), (left >> 12) & 7);
    // An unknown event changes nothing and tells nothing.
    const held = pack(.{ .state = k.state });
    try testing.expectEqual(held, stepCode(held, 9, 80, 0, dead_zone, 99_999, hold, repeat_interval_ms, repeat_interval_ms));
    try testing.expectEqual(held, stepCode(held, -1, 80, 0, dead_zone, 99_999, hold, repeat_interval_ms, repeat_interval_ms));
    // Times before 0 cross too; times past 48 bits are kept at its end.
    try testing.expectEqual(@as(i64, -5), unpack(pack(.{ .state = .{ .due_ms = -5 } })).due_ms);
    try testing.expectEqual(max_time, unpack(pack(.{ .state = .{ .due_ms = std.math.maxInt(i64) } })).due_ms);
}

test "ArrowStick: another delay and another interval move the whole hold (#792)" {
    // A delay of 250 ms and an interval of 120 ms: the first send, then one each 120 ms.
    var k: Stick = .{ .timing = .{ .delay_ms = 250, .vertical_ms = 120, .horizontal_ms = 120 } };
    _ = k.at(.down, 0, 0, 0);
    const out = k.at(.move, 50, 0, 10);
    try testing.expectEqual(@as(?i64, 10 + 250), out.wake());
    k.wait(10 + 250);
    try testing.expectEqual(@as(usize, 1), k.n);
    try testing.expectEqual(@as(i64, 10 + 250), k.times[0]);
    k.wait(10 + 250 + 3 * 120);
    try testing.expectEqualSlices(Arrow, &.{ .right, .right, .right, .right }, k.sent());
    for (1..k.n) |i| try testing.expectEqual(@as(i64, 120), k.times[i] - k.times[i - 1]);
    // A timer a little late keeps its place on the beat; one at or past the 60 ms grace starts it anew.
    const next = k.times[k.n - 1] + 120;
    _ = k.at(.due, 0, 0, next + 10);
    try testing.expectEqual(@as(?i64, next + 120), k.wake());
    _ = k.at(.due, 0, 0, next + 120 + 130);
    try testing.expectEqual(@as(?i64, next + 120 + 130 + 120), k.wake());
    try testing.expectEqual(@as(usize, 6), k.n);
}

test "ArrowStick: each axis keeps its own interval, and a turn goes on at the new axis's (#792)" {
    // Up and Down 120 ms apart, Left and Right 200: the hold sends Right each 200 ms, then Up each 120 ms from the next
    // place of the beat it turned on.
    var k: Stick = .{ .timing = .{ .delay_ms = 400, .vertical_ms = 120, .horizontal_ms = 200 } };
    _ = k.at(.down, 0, 0, 0);
    try testing.expectEqual(@as(?i64, 400), k.at(.move, 50, 0, 0).wake());
    k.wait(400 + 2 * 200);
    try testing.expectEqualSlices(Arrow, &.{ .right, .right, .right }, k.sent());
    for (1..k.n) |i| try testing.expectEqual(@as(i64, 200), k.times[i] - k.times[i - 1]);
    // Up, at the next place of the beat: Right's run ends there, and Up's own interval starts from the send after it.
    const turn = k.at(.move, 0, -50, 400 + 2 * 200 + 10);
    try testing.expectEqual(@as(?Arrow, .right), turn.stop);
    try testing.expectEqual(@as(?i64, 400 + 3 * 200), turn.wake());
    k.wait(400 + 3 * 200 + 2 * 120);
    try testing.expectEqualSlices(Arrow, &.{ .right, .right, .right, .up, .up, .up }, k.sent());
    try testing.expectEqual(@as(i64, 400 + 3 * 200), k.times[3]);
    for (4..k.n) |i| try testing.expectEqual(@as(i64, 120), k.times[i] - k.times[i - 1]);
    // And Left and Right's interval is not Up and Down's either: back to Right, each 200 ms again.
    _ = k.at(.move, 50, 0, 400 + 3 * 200 + 2 * 120 + 5);
    k.wait(400 + 3 * 200 + 2 * 120 + 2 * 200);
    try testing.expectEqualSlices(Arrow, &.{ .right, .right, .right, .up, .up, .up, .right, .right }, k.sent());
}

test "ArrowStick: with a slow interval a due sends one arrow, and a late one skips the places it missed (#792)" {
    // The slowest interval the settings offer, 200 ms: a list must move one item for each send, never more. A due sends
    // exactly one arrow, and a timer woken at or past the 60 ms grace starts the beat anew from now — not at the places
    // it could not send, which would burst the list past the item the finger was on, and not 10 ms after the send the
    // busy stretch was late for.
    var k: Stick = .{ .timing = .{ .delay_ms = 900, .vertical_ms = 200, .horizontal_ms = 200 } };
    _ = k.at(.down, 0, 0, 0);
    try testing.expectEqual(@as(?i64, 100 + 900), k.at(.move, 0, 50, 100).wake());
    // On time: one send, the next a whole interval on.
    _ = k.at(.due, 0, 0, 1_000);
    try testing.expectEqual(@as(usize, 1), k.n);
    try testing.expectEqual(@as(?i64, 1_200), k.wake());
    // 10 ms late, within the 60 ms grace: still one send, and the beat keeps its place.
    _ = k.at(.due, 0, 0, 1_210);
    try testing.expectEqual(@as(usize, 2), k.n);
    try testing.expectEqual(@as(?i64, 1_400), k.wake());
    // Exactly 60 ms late, at the edge of the grace: one send now, and the beat starts anew from now.
    _ = k.at(.due, 0, 0, 1_460);
    try testing.expectEqual(@as(usize, 3), k.n);
    try testing.expectEqual(@as(i64, 1_460), k.times[2]);
    try testing.expectEqual(@as(?i64, 1_660), k.wake());
    // 190 ms late, within the 200 ms interval but past the 60 ms grace: one send now, and the next a whole interval from
    // it, never the 10 ms the place 1_660 would have given.
    _ = k.at(.due, 0, 0, 1_850);
    try testing.expectEqual(@as(usize, 4), k.n);
    try testing.expectEqual(@as(i64, 1_850), k.times[3]);
    try testing.expectEqual(@as(?i64, 2_050), k.wake());
    // 500 ms late, past whole places: one send, and the places 2_050, 2_250 and 2_450 are not sent.
    _ = k.at(.due, 0, 0, 2_550);
    try testing.expectEqual(@as(usize, 5), k.n);
    try testing.expectEqual(@as(?i64, 2_750), k.wake());
    try testing.expectEqualSlices(Arrow, &.{ .down, .down, .down, .down, .down }, k.sent());
    // With a 200 ms interval and 60 ms grace, no two sends come closer than 140 ms.
    for (1..k.n) |i| try testing.expect(k.times[i] - k.times[i - 1] >= 200 - repeat_interval_ms);
}

//! Which feel each touch of the key bar and each moment of its editor gets (#384). A key is felt
//! twice, like a real key: as the finger lands and as it lifts. Pure, std only, no state: the
//! caller names the event and what the device can play, and plays the answer as it is told
//! (Kotlin: `KeyFeelNative`, `ui/KeyFeel.kt`).
//!
//! The table has two columns (board `Haptics`). The rich one is a composition of Android's
//! primitives, or for the editor a newer feedback constant; it plays on Android 12 (API 31) and
//! up when the device can play every primitive of the row. The plain one is a feedback constant
//! played through the view (`performHapticFeedback`), which a device without primitives, or an
//! older Android, plays instead. A constant newer than the API in use stands down to an older
//! one (`Constant.standIn`).
//!
//! Every strength is in `strengths`, the one place to tune them, with the latch's delay
//! (`latch_delay_ms`). The numbers are the issue's starting values: heavier-looking keys click
//! harder (board `Unity`).
const std = @import("std");
const key_layout = @import("KeyLayout.zig");
const key_stroke = @import("KeyStroke.zig");

/// What a key does (`KeyLayout.zig`): its weight decides how hard its press clicks.
pub const Group = key_layout.Group;

/// What happened: a key's moments (`KeyStroke.Moment`, the same codes) and the editor's. Codes
/// cross JNI as these numbers.
pub const Moment = enum(u8) {
    /// A finger came down on a key.
    down = 0,
    /// The finger left the screen on the key.
    up = 1,
    /// The touch became a scroll or was taken away: no key is sent, nothing is felt.
    cancel = 2,
    /// A held key sent itself again: at the long-press timeout, then at each repeat.
    repeat = 3,
    /// A screen reader or a keyboard clicked the key: no finger came down or left, so the
    /// stroke is felt once, as its finger up would be for a modifier, as its press otherwise.
    click = 4,
    /// Keyboard settings: a long press lifted a key.
    lift = 5,
    /// Keyboard settings: the lifted key crossed into another cell.
    cross = 6,
    /// Keyboard settings: the key was dropped in place.
    drop = 7,
    /// Keyboard settings: the key was dropped off the bar.
    remove = 8,

    /// The moment of a key's stroke (`KeyStroke.zig`).
    pub fn ofStroke(m: key_stroke.Moment) Moment {
        return @enumFromInt(@intFromEnum(m));
    }
};

comptime {
    // A key's moments keep their names and codes here.
    for (std.enums.values(key_stroke.Moment)) |m| {
        const here = Moment.ofStroke(m);
        if (!std.mem.eql(u8, @tagName(here), @tagName(m))) @compileError("KeyStroke.Moment." ++ @tagName(m) ++ " is not KeyFeel.Moment." ++ @tagName(here));
    }
}

/// Android's composition primitives (`VibrationEffect.Composition.PRIMITIVE_*`): their codes.
pub const Primitive = enum(u8) {
    click = 1,
    thud = 2,
    tick = 7,
    low_tick = 8,

    /// The device's support as Kotlin asks it once: bit `code` set for each supported primitive.
    pub fn bit(p: Primitive) u32 {
        return @as(u32, 1) << @intCast(@intFromEnum(p));
    }
};

/// Android's feedback constants (`HapticFeedbackConstants.*`): their codes.
pub const Constant = enum(u8) {
    long_press = 0,
    keyboard_press = 3,
    clock_tick = 4,
    keyboard_release = 7,
    confirm = 16,
    reject = 17,
    toggle_on = 21,
    toggle_off = 22,
    segment_tick = 26,

    /// The API that added it.
    pub fn since(k: Constant) u16 {
        return switch (k) {
            .long_press => 3,
            .clock_tick => 21,
            .keyboard_press, .keyboard_release => 27,
            .confirm, .reject => 30,
            .toggle_on, .toggle_off, .segment_tick => 34,
        };
    }

    /// The constant to play on API `sdk`: itself, or below its API the older one that stands in.
    pub fn standIn(k: Constant, sdk: u16) Constant {
        if (sdk >= k.since()) return k;
        return switch (k) {
            .toggle_on, .toggle_off => .keyboard_release,
            .segment_tick => .clock_tick,
            else => k,
        };
    }
};

/// The named strengths of the table, so that a debug build can try others by name (`tuned`).
/// Codes and names cross JNI.
pub const Strength = enum(u8) {
    press = 0,
    press_escape = 1,
    press_navigation = 2,
    press_modifier = 3,
    release = 4,
    catch_click = 5,
    catch_tick = 6,
    unlatch = 7,
    repeat = 8,
    lift = 9,
};

/// Every strength, 0 to 1 of the primitive's own scale: the one place to tune them. Starting
/// values from #384 and board `Haptics`, to be tuned by hand on the Fold 8 and the Velvet.
pub const strengths = std.EnumArray(Strength, f32).init(.{
    .press = 0.7,
    .press_escape = 1.0,
    .press_navigation = 0.55,
    .press_modifier = 0.7,
    .release = 0.3,
    .catch_click = 0.8,
    .catch_tick = 0.5,
    .unlatch = 0.6,
    .repeat = 0.4,
    .lift = 0.6,
});

/// How long after the catch's click its tick follows, in ms: a latch catching.
pub const latch_delay_ms: u16 = 35;

/// The first API the rich column plays on (Android 12): the primitives `thud` and `low_tick`
/// came in 31, and the board names Android 12.
pub const rich_since: u16 = 31;

/// One primitive of a composition, `delay_ms` after the one before it.
pub const Step = struct {
    primitive: Primitive,
    strength: Strength,
    delay_ms: u16 = 0,

    pub fn scale(s: Step) f32 {
        return strengths.get(s.strength);
    }
};

/// What to play: nothing, a feedback constant through the view, or a composition.
pub const Answer = union(enum) {
    none,
    constant: Constant,
    compose: []const Step,
};

/// A row of the table: its rich column (primitives, or a newer constant) and its plain one.
const Row = struct {
    rich: union(enum) { none, steps: []const Step, constant: Constant },
    plain: ?Constant,
};

const press_steps = [_]Step{.{ .primitive = .click, .strength = .press }};
const press_escape_steps = [_]Step{.{ .primitive = .click, .strength = .press_escape }};
const press_navigation_steps = [_]Step{.{ .primitive = .click, .strength = .press_navigation }};
const press_modifier_steps = [_]Step{.{ .primitive = .click, .strength = .press_modifier }};
const release_steps = [_]Step{.{ .primitive = .tick, .strength = .release }};
const catch_steps = [_]Step{
    .{ .primitive = .click, .strength = .catch_click },
    .{ .primitive = .tick, .strength = .catch_tick, .delay_ms = latch_delay_ms },
};
const unlatch_steps = [_]Step{.{ .primitive = .tick, .strength = .unlatch }};
const repeat_steps = [_]Step{.{ .primitive = .low_tick, .strength = .repeat }};
const lift_steps = [_]Step{.{ .primitive = .thud, .strength = .lift }};

comptime {
    // `pack` carries two steps at most.
    for (.{ press_steps, press_escape_steps, press_navigation_steps, press_modifier_steps, release_steps, catch_steps, unlatch_steps, repeat_steps, lift_steps }) |steps|
        if (steps.len > 2) @compileError("a composition of more than two steps does not cross JNI");
}

fn press(g: Group) Row {
    const steps: []const Step = switch (g) {
        .escape => &press_escape_steps,
        .base => &press_steps,
        .navigation => &press_navigation_steps,
        .modifier => &press_modifier_steps,
    };
    return .{ .rich = .{ .steps = steps }, .plain = .keyboard_press };
}

/// A modifier's finger up: it latches (the catch) unless it was `latched` already (it lets go).
fn toggle(latched: bool) Row {
    return if (latched)
        .{ .rich = .{ .steps = &unlatch_steps }, .plain = .toggle_off }
    else
        .{ .rich = .{ .steps = &catch_steps }, .plain = .toggle_on };
}

/// The row of `moment` on a key of group `g`; `latched` is whether a modifier was latched before
/// the finger left (it toggles as the finger leaves).
fn row(g: Group, moment: Moment, latched: bool) Row {
    return switch (moment) {
        .down => press(g),
        .up => if (g == .modifier) toggle(latched) else .{ .rich = .{ .steps = &release_steps }, .plain = .keyboard_release },
        .cancel => .{ .rich = .none, .plain = null },
        .repeat => .{ .rich = .{ .steps = &repeat_steps }, .plain = .clock_tick },
        .click => if (g == .modifier) toggle(latched) else press(g),
        .lift => .{ .rich = .{ .steps = &lift_steps }, .plain = .long_press },
        .cross => .{ .rich = .{ .constant = .segment_tick }, .plain = .clock_tick },
        .drop => .{ .rich = .{ .constant = .confirm }, .plain = .confirm },
        .remove => .{ .rich = .{ .constant = .reject }, .plain = .long_press },
    };
}

/// Whether the device plays every primitive of `steps` (`supported`: `Primitive.bit`s).
fn plays(steps: []const Step, supported: u32) bool {
    for (steps) |s| if (supported & s.primitive.bit() == 0) return false;
    return true;
}

/// What a device on API `sdk` that plays the primitives in `supported` (`Primitive.bit`s) plays
/// for `moment` on a key of group `g`. `latched`: whether the key, a modifier, was latched
/// before this moment. A row whose rich column is a constant plays it on a device that composes
/// at all (plays `click`), as the board's column says.
pub fn feel(g: Group, moment: Moment, latched: bool, sdk: u16, supported: u32) Answer {
    const r = row(g, moment, latched);
    if (sdk >= rich_since) switch (r.rich) {
        .none => {},
        .steps => |steps| if (plays(steps, supported)) return .{ .compose = steps },
        .constant => |k| if (supported & Primitive.click.bit() != 0) return .{ .constant = k.standIn(sdk) },
    };
    const k = r.plain orelse return .none;
    return .{ .constant = k.standIn(sdk) };
}

// ---- Across JNI ----

/// The longest `pack`: a kind and two steps of four.
pub const packed_max = 1 + 2 * 4;

/// `answer` as it crosses JNI, into `out`; gives how many are used. `[0]` is nothing,
/// `[1, constant]` a feedback constant, and `[2, …]` a composition: four for each step, its
/// primitive, its scale in thousandths, its delay in ms and its `Strength` code.
pub fn pack(answer: Answer, out: *[packed_max]i32) usize {
    switch (answer) {
        .none => {
            out[0] = 0;
            return 1;
        },
        .constant => |k| {
            out[0] = 1;
            out[1] = @intFromEnum(k);
            return 2;
        },
        .compose => |steps| {
            out[0] = 2;
            var n: usize = 1;
            for (steps) |s| {
                out[n..][0..4].* = .{ @intFromEnum(s.primitive), @intFromFloat(@round(s.scale() * 1000)), s.delay_ms, @intFromEnum(s.strength) };
                n += 4;
            }
            return n;
        },
    }
}

/// The answer to codes as they cross JNI: an unknown group is `base`, every other key's; an
/// unknown moment, or an API below 0, is nothing.
pub fn feelCodes(group: i32, moment: i32, latched: bool, sdk: i32, supported: i32) Answer {
    const g = std.enums.fromInt(Group, group) orelse .base;
    const m = std.enums.fromInt(Moment, moment) orelse return .none;
    const api = std.math.cast(u16, sdk) orelse return .none;
    return feel(g, m, latched, api, @bitCast(supported));
}

// ---- Tests ----

const testing = std.testing;

const all_primitives = Primitive.click.bit() | Primitive.thud.bit() | Primitive.tick.bit() | Primitive.low_tick.bit();

fn expectSteps(expected: []const struct { Primitive, f32, u16 }, answer: Answer) !void {
    const steps = switch (answer) {
        .compose => |s| s,
        else => return error.TestExpectedCompose,
    };
    try testing.expectEqual(expected.len, steps.len);
    for (expected, steps) |e, s| {
        try testing.expectEqual(e[0], s.primitive);
        try testing.expectApproxEqAbs(e[1], s.scale(), 1e-6);
        try testing.expectEqual(e[2], s.delay_ms);
    }
}

fn expectConstant(expected: Constant, answer: Answer) !void {
    try testing.expectEqual(Answer{ .constant = expected }, answer);
}

test "down: a click as hard as the key looks heavy, the plain keyboard press without primitives" {
    const cases = [_]struct { Group, f32 }{ .{ .escape, 1.0 }, .{ .base, 0.7 }, .{ .modifier, 0.7 }, .{ .navigation, 0.55 } };
    for (cases) |case| for ([_]bool{ false, true }) |latched| {
        try expectSteps(&.{.{ .click, case[1], 0 }}, feel(case[0], .down, latched, 34, all_primitives));
        try expectConstant(.keyboard_press, feel(case[0], .down, latched, 34, 0));
        try expectConstant(.keyboard_press, feel(case[0], .down, latched, 30, all_primitives));
    };
}

test "up: a light tick for every key but a modifier, the keyboard release without primitives" {
    for ([_]Group{ .escape, .base, .navigation }) |g| for ([_]bool{ false, true }) |latched| {
        try expectSteps(&.{.{ .tick, 0.3, 0 }}, feel(g, .up, latched, 31, all_primitives));
        try expectConstant(.keyboard_release, feel(g, .up, latched, 31, Primitive.click.bit()));
    };
}

test "up on a modifier: the catch as it latches, one tick as it lets go" {
    try expectSteps(&.{ .{ .click, 0.8, 0 }, .{ .tick, 0.5, 35 } }, feel(.modifier, .up, false, 34, all_primitives));
    try expectSteps(&.{.{ .tick, 0.6, 0 }}, feel(.modifier, .up, true, 34, all_primitives));
    // Without primitives: the toggle constants from 34, the keyboard release below.
    try expectConstant(.toggle_on, feel(.modifier, .up, false, 34, 0));
    try expectConstant(.toggle_off, feel(.modifier, .up, true, 34, 0));
    try expectConstant(.keyboard_release, feel(.modifier, .up, false, 33, 0));
    try expectConstant(.keyboard_release, feel(.modifier, .up, true, 30, all_primitives));
    // The catch needs both primitives: a device without the tick plays the constant.
    try expectConstant(.toggle_on, feel(.modifier, .up, false, 34, Primitive.click.bit()));
}

test "cancel: nothing, whatever the key and the device" {
    for (std.enums.values(Group)) |g| for ([_]bool{ false, true }) |latched| for ([_]u16{ 30, 31, 34, 37 }) |sdk| {
        try testing.expectEqual(Answer.none, feel(g, .cancel, latched, sdk, all_primitives));
        try testing.expectEqual(Answer.none, feel(g, .cancel, latched, sdk, 0));
    };
}

test "repeat: a low tick from Android 12, the clock's tick before it or without the primitive" {
    for (std.enums.values(Group)) |g| {
        try expectSteps(&.{.{ .low_tick, 0.4, 0 }}, feel(g, .repeat, false, 31, all_primitives));
        // API 30 has no low tick: the plain column, whatever the device says.
        try expectConstant(.clock_tick, feel(g, .repeat, false, 30, all_primitives));
        try expectConstant(.clock_tick, feel(g, .repeat, false, 34, all_primitives & ~Primitive.low_tick.bit()));
    }
}

test "click with no finger: a modifier toggles as at its finger up, any other key presses" {
    try expectSteps(&.{ .{ .click, 0.8, 0 }, .{ .tick, 0.5, 35 } }, feel(.modifier, .click, false, 34, all_primitives));
    try expectSteps(&.{.{ .tick, 0.6, 0 }}, feel(.modifier, .click, true, 34, all_primitives));
    try expectSteps(&.{.{ .click, 1.0, 0 }}, feel(.escape, .click, false, 34, all_primitives));
    try expectConstant(.keyboard_press, feel(.base, .click, false, 34, 0));
}

test "the editor: a thud to lift, a segment tick per cell, confirm to drop, reject to remove" {
    for (std.enums.values(Group)) |g| {
        try expectSteps(&.{.{ .thud, 0.6, 0 }}, feel(g, .lift, false, 31, all_primitives));
        try expectConstant(.long_press, feel(g, .lift, false, 31, all_primitives & ~Primitive.thud.bit()));
        try expectConstant(.long_press, feel(g, .lift, false, 30, all_primitives));
        try expectConstant(.segment_tick, feel(g, .cross, false, 34, all_primitives));
        // Composing below 34, the segment tick is unknown: the clock's tick stands in.
        try expectConstant(.clock_tick, feel(g, .cross, false, 33, all_primitives));
        try expectConstant(.clock_tick, feel(g, .cross, false, 34, 0));
        try expectConstant(.confirm, feel(g, .drop, false, 34, all_primitives));
        try expectConstant(.confirm, feel(g, .drop, false, 30, 0));
        try expectConstant(.reject, feel(g, .remove, false, 31, all_primitives));
        try expectConstant(.long_press, feel(g, .remove, false, 34, 0));
        try expectConstant(.long_press, feel(g, .remove, false, 30, all_primitives));
    }
}

test "every answer plays on the API it is given" {
    for (std.enums.values(Group)) |g| for (std.enums.values(Moment)) |m| for ([_]bool{ false, true }) |latched|
        for ([_]u16{ 30, 31, 33, 34, 37 }) |sdk| for ([_]u32{ 0, Primitive.click.bit(), all_primitives }) |supported| {
            switch (feel(g, m, latched, sdk, supported)) {
                .none => try testing.expectEqual(Moment.cancel, m),
                .constant => |k| try testing.expect(k.since() <= sdk),
                .compose => |steps| {
                    try testing.expect(sdk >= rich_since);
                    try testing.expect(plays(steps, supported));
                },
            }
        };
}

test "the strengths are scales of 0 to 1, and the latch's tick follows 35 ms after its click" {
    for (std.enums.values(Strength)) |s| {
        const v = strengths.get(s);
        try testing.expect(v > 0 and v <= 1);
    }
    try testing.expectEqual(@as(u16, 35), latch_delay_ms);
    try testing.expectEqual(@as(u16, 0), catch_steps[0].delay_ms);
    try testing.expectEqual(latch_delay_ms, catch_steps[1].delay_ms);
}

test "the codes are Android's" {
    try testing.expectEqual(@as(u8, 1), @intFromEnum(Primitive.click));
    try testing.expectEqual(@as(u8, 2), @intFromEnum(Primitive.thud));
    try testing.expectEqual(@as(u8, 7), @intFromEnum(Primitive.tick));
    try testing.expectEqual(@as(u8, 8), @intFromEnum(Primitive.low_tick));
    try testing.expectEqual(@as(u32, 0b1_1000_0110), all_primitives);
}

test "pack: the kind, then the constant or four for each step" {
    var out: [packed_max]i32 = undefined;
    try testing.expectEqualSlices(i32, &.{0}, out[0..pack(.none, &out)]);
    try testing.expectEqualSlices(i32, &.{ 1, 7 }, out[0..pack(.{ .constant = .keyboard_release }, &out)]);
    try testing.expectEqualSlices(i32, &.{ 2, 1, 800, 0, 5, 7, 500, 35, 6 }, out[0..pack(feel(.modifier, .up, false, 34, all_primitives), &out)]);
    try testing.expectEqualSlices(i32, &.{ 2, 1, 550, 0, 2 }, out[0..pack(feel(.navigation, .down, false, 34, all_primitives), &out)]);
}

test "feelCodes: an unknown group is a base key, an unknown moment or API is nothing" {
    try testing.expectEqual(feel(.base, .down, false, 34, all_primitives), feelCodes(99, 0, false, 34, @bitCast(all_primitives)));
    try testing.expectEqual(Answer.none, feelCodes(1, 99, false, 34, @bitCast(all_primitives)));
    try testing.expectEqual(Answer.none, feelCodes(1, 0, false, -1, @bitCast(all_primitives)));
    try expectConstant(.keyboard_press, feelCodes(0, 0, false, 34, 0));
}

test "API 31 to 33: the catch and the let-go compose, the plain toggles stand down" {
    for ([_]u16{ 31, 32, 33 }) |sdk| {
        try expectSteps(&.{ .{ .click, 0.8, 0 }, .{ .tick, 0.5, 35 } }, feel(.modifier, .up, false, sdk, all_primitives));
        try expectSteps(&.{.{ .tick, 0.6, 0 }}, feel(.modifier, .up, true, sdk, all_primitives));
        try expectConstant(.keyboard_release, feel(.modifier, .up, true, sdk, Primitive.click.bit()));
    }
    // A device with the click and no tick lets go with the toggle constant.
    try expectConstant(.toggle_off, feel(.modifier, .up, true, 34, Primitive.click.bit()));
}

test "click with no finger on a navigation key or a modifier, and up on API 30" {
    try expectSteps(&.{.{ .click, 0.55, 0 }}, feel(.navigation, .click, false, 34, all_primitives));
    try expectConstant(.toggle_on, feel(.modifier, .click, false, 34, 0));
    try expectConstant(.keyboard_release, feel(.modifier, .click, true, 33, 0));
    try expectConstant(.keyboard_release, feel(.base, .up, false, 30, all_primitives));
}

test "a key's moments are the stroke's, code for code" {
    for (std.enums.values(key_stroke.Moment)) |m|
        try testing.expectEqual(@as(u8, @intFromEnum(m)), @intFromEnum(Moment.ofStroke(m)));
}

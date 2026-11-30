//! Which feel each touch of the key bar and each moment of its editor gets (#384, #401). A key is
//! felt twice, like a real key: as the finger lands and as it lifts. Pure, std only, no state: the
//! caller names the preset, the event and what the device can play, and plays the answer as it is
//! told (Kotlin: `KeyFeelNative`, `ui/KeyFeel.kt`).
//!
//! Each key feel preset (`Preset`: the pebbles and the switches the settings offer) feels its own
//! way, so that touch and sound feel like one key (#401). The table has two columns (board
//! `Haptics`). The rich one is a composition of Android's primitives, or for the editor a newer
//! feedback constant; it plays on Android 12 (API 31) and up when the device can play every
//! primitive of the row. The plain one is a feedback constant played through the view
//! (`performHapticFeedback`), which a device without primitives, or an older Android, plays
//! instead. A constant carries no strength and no character, so the plain column is the same for
//! every preset. A constant newer than the API in use stands down to an older one
//! (`Constant.standIn`).
//!
//! Every preset's steps are in `specs`, the one place to tune them: the reference's numbers
//! (`sound-presets/presets.js`, `haptic(id, moment, group)`), to be tuned by hand on the device
//! (#386). A step starts at a time on the sound's own clock (`Step.start_ms`), so a second beat
//! lands with the sound's; `pack` turns that into Android's delay (`delayOf`): a pause after the
//! step before ends, its length taken off, or from Android 16 a time after it starts when the
//! device did not say how long it lasts.
const std = @import("std");
const key_layout = @import("KeyLayout.zig");
const key_stroke = @import("KeyStroke.zig");

/// What a key does (`KeyLayout.zig`): its weight decides how hard its press clicks.
pub const Group = key_layout.Group;

/// A key feel preset: what a key sounds and feels like (#401). The names are the stored setting's
/// values (`keySound`), the codes cross JNI.
pub const Preset = enum(u8) {
    /// Pebbles in hand: dry and round, one crisp click (#384's table as it was).
    hand = 0,
    /// Pebbles by water: the same click, a step gentler everywhere.
    water = 1,
    /// Pebbles on felt: muffled and low, only the low tick.
    felt = 2,
    /// Red switches: linear, one light and clean landing.
    red = 3,
    /// Blue switches: the jacket's snap, then the landing right behind it.
    blue = 4,
    /// Capacitive domes: a soft knock with a low tail.
    domes = 5,

    /// The preset of a setting nobody changed.
    pub const default: Preset = .hand;
};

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

    /// Where its length sits in a device's `lengths`: one byte each, in ms.
    pub fn lengthShift(p: Primitive) u5 {
        return switch (p) {
            .click => 0,
            .thud => 8,
            .tick => 16,
            .low_tick => 24,
        };
    }

    /// How long the device plays it, in ms, from `lengths` (`Vibrator.getPrimitiveDurations`, a
    /// byte each at `lengthShift`); 0 when the device did not say.
    pub fn lengthIn(p: Primitive, lengths: u32) u16 {
        return @as(u8, @truncate(lengths >> p.lengthShift()));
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

/// The name of each step of a row, so that a debug build can try other strengths by name
/// (`-e feel`), whatever the preset. Codes and names cross JNI.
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
    /// A press's second step (Blue switches' landing, Capacitive domes' tail).
    follow = 10,
    follow_escape = 11,
    follow_navigation = 12,
    follow_modifier = 13,
};

/// When the catch's second step starts, in ms after its first: a latch catching. The sound's
/// catch lands its second stone at the same time (`LATCH_SECOND_MS` of the reference).
pub const latch_delay_ms: u16 = 35;

/// The first API the rich column plays on (Android 12): the primitives `thud` and `low_tick`
/// came in 31, and the board names Android 12.
pub const rich_since: u16 = 31;

/// The first API whose compositions take a delay from the start of the step before (Android 16,
/// `Composition.DELAY_TYPE_RELATIVE_START_OFFSET`), not only a pause after it ends.
pub const from_start_since: u16 = 36;

/// One primitive of a composition.
pub const Step = struct {
    primitive: Primitive,
    /// 0 to 1 of the primitive's own scale.
    scale: f32,
    /// When it starts, in ms after the moment: the clock of the sound's layers (`at_ms`), so
    /// that a second beat lands with the sound's. Null: right behind the step before it, as one
    /// longer pulse.
    start_ms: ?u16,
    strength: Strength,
};

/// What to play: nothing, a feedback constant through the view, or a composition.
pub const Answer = union(enum) {
    none,
    constant: Constant,
    compose: []const Step,
};

// ---- The presets' steps ----

/// One step as the reference writes it: `[primitive, scale, start]`, a null start for 'after'.
const Beat = struct { Primitive, f32, ?u16 };
const Beats = []const Beat;

/// A preset's steps for each moment, as the reference's `haptic(id, moment, group)` gives them:
/// a press by key group, the rest the same on every key.
const Spec = struct {
    /// A finger lands on a key.
    down: struct { escape: Beats, base: Beats, modifier: Beats, navigation: Beats },
    /// It leaves a key that is not a modifier.
    up: Beats,
    /// It leaves a modifier, which catches.
    latch: Beats,
    /// It leaves a modifier, which lets go.
    unlatch: Beats,
    /// A held key sends itself again.
    repeat: Beats,
};

/// Every preset's steps: the one place to tune them. The reference's numbers, as they are
/// (`sound-presets/presets.js`); the strengths are tuned by hand on the device (#386).
const specs = std.EnumArray(Preset, Spec).init(.{
    // Dry and round: one crisp click, harder on heavier keys.
    .hand = .{
        .down = .{ .escape = &.{.{ .click, 1.0, 0 }}, .base = &.{.{ .click, 0.7, 0 }}, .modifier = &.{.{ .click, 0.7, 0 }}, .navigation = &.{.{ .click, 0.55, 0 }} },
        .up = &.{.{ .tick, 0.3, 0 }},
        .latch = &.{ .{ .click, 0.8, 0 }, .{ .tick, 0.5, latch_delay_ms } },
        .unlatch = &.{.{ .tick, 0.6, 0 }},
        .repeat = &.{.{ .low_tick, 0.4, 0 }},
    },
    // Clear and soft: the same click, a step gentler everywhere.
    .water = .{
        .down = .{ .escape = &.{.{ .click, 0.9, 0 }}, .base = &.{.{ .click, 0.6, 0 }}, .modifier = &.{.{ .click, 0.6, 0 }}, .navigation = &.{.{ .click, 0.45, 0 }} },
        .up = &.{.{ .tick, 0.25, 0 }},
        .latch = &.{ .{ .click, 0.7, 0 }, .{ .tick, 0.45, latch_delay_ms } },
        .unlatch = &.{.{ .tick, 0.5, 0 }},
        .repeat = &.{.{ .low_tick, 0.35, 0 }},
    },
    // Muffled and low: no edge at all, only the low tick.
    .felt = .{
        .down = .{ .escape = &.{.{ .low_tick, 1.0, 0 }}, .base = &.{.{ .low_tick, 0.75, 0 }}, .modifier = &.{.{ .low_tick, 0.75, 0 }}, .navigation = &.{.{ .low_tick, 0.55, 0 }} },
        .up = &.{.{ .low_tick, 0.3, 0 }},
        .latch = &.{ .{ .low_tick, 0.8, 0 }, .{ .low_tick, 0.5, latch_delay_ms } },
        .unlatch = &.{.{ .low_tick, 0.6, 0 }},
        .repeat = &.{.{ .low_tick, 0.3, 0 }},
    },
    // Linear: nothing on the way down, one light, clean landing.
    .red = .{
        .down = .{ .escape = &.{.{ .click, 0.75, 0 }}, .base = &.{.{ .click, 0.5, 0 }}, .modifier = &.{.{ .click, 0.5, 0 }}, .navigation = &.{.{ .click, 0.4, 0 }} },
        .up = &.{.{ .tick, 0.2, 0 }},
        .latch = &.{ .{ .click, 0.6, 0 }, .{ .tick, 0.4, latch_delay_ms } },
        .unlatch = &.{.{ .tick, 0.45, 0 }},
        .repeat = &.{.{ .tick, 0.25, 0 }},
    },
    // Clicky: the jacket's snap, then the landing right behind it, as the sound has them.
    .blue = .{
        .down = .{
            .escape = &.{ .{ .tick, 0.7, 0 }, .{ .click, 1.0, null } },
            .base = &.{ .{ .tick, 0.6, 0 }, .{ .click, 0.7, null } },
            .modifier = &.{ .{ .tick, 0.6, 0 }, .{ .click, 0.7, null } },
            .navigation = &.{ .{ .tick, 0.5, 0 }, .{ .click, 0.5, null } },
        },
        .up = &.{.{ .tick, 0.35, 0 }},
        .latch = &.{ .{ .click, 0.8, 0 }, .{ .tick, 0.6, latch_delay_ms } },
        .unlatch = &.{.{ .tick, 0.6, 0 }},
        .repeat = &.{.{ .tick, 0.35, 0 }},
    },
    // Deep and round: a soft knock with a low tail, and a crisper tick as the slider comes up.
    .domes = .{
        .down = .{
            .escape = &.{ .{ .click, 0.6, 0 }, .{ .low_tick, 0.8, null } },
            .base = &.{ .{ .click, 0.45, 0 }, .{ .low_tick, 0.6, null } },
            .modifier = &.{ .{ .click, 0.45, 0 }, .{ .low_tick, 0.6, null } },
            .navigation = &.{ .{ .click, 0.35, 0 }, .{ .low_tick, 0.45, null } },
        },
        .up = &.{.{ .tick, 0.35, 0 }},
        .latch = &.{ .{ .low_tick, 0.9, 0 }, .{ .tick, 0.45, latch_delay_ms } },
        .unlatch = &.{.{ .low_tick, 0.6, 0 }},
        .repeat = &.{.{ .low_tick, 0.35, 0 }},
    },
});

/// A preset's rows, its steps named (`Strength`).
const Profile = struct {
    down: std.EnumArray(Group, []const Step),
    up: []const Step,
    latch: []const Step,
    unlatch: []const Step,
    repeat: []const Step,
};

/// `beats` as steps, the first named `names[0]`, the second `names[1]`. A composition starts
/// with the moment: the sound never starts before the feel. A key's moments use the short
/// primitives alone (click, tick, low tick): a thud outlasts a key's sound.
fn named(comptime beats: Beats, comptime names: []const Strength) []const Step {
    return comptime steps: {
        for (beats) |b| if (b[0] == .thud) @compileError("a key's moment plays no thud");
        // `pack` carries two steps at most.
        if (beats.len == 0 or beats.len > 2) @compileError("a composition is one or two steps");
        var out: [beats.len]Step = undefined;
        for (beats, 0..) |b, i| {
            if (i == 0 and b[2] != 0) @compileError("a composition starts with its moment");
            if (!(b[1] > 0 and b[1] <= 1)) @compileError("a scale is more than 0 and at most 1");
            out[i] = .{ .primitive = b[0], .scale = b[1], .start_ms = b[2], .strength = names[i] };
        }
        const final = out;
        break :steps &final;
    };
}

/// Each preset's rows (`specs`, named).
const profiles = profiles: {
    var all: std.EnumArray(Preset, Profile) = undefined;
    for (std.enums.values(Preset)) |id| {
        const s = specs.get(id);
        all.set(id, .{
            .down = std.EnumArray(Group, []const Step).init(.{
                .escape = named(s.down.escape, &.{ .press_escape, .follow_escape }),
                .base = named(s.down.base, &.{ .press, .follow }),
                .modifier = named(s.down.modifier, &.{ .press_modifier, .follow_modifier }),
                .navigation = named(s.down.navigation, &.{ .press_navigation, .follow_navigation }),
            }),
            .up = named(s.up, &.{.release}),
            .latch = named(s.latch, &.{ .catch_click, .catch_tick }),
            .unlatch = named(s.unlatch, &.{.unlatch}),
            .repeat = named(s.repeat, &.{.repeat}),
        });
    }
    break :profiles all;
};

/// The editor's lift: the same for every preset (#384).
const lift_steps = [_]Step{.{ .primitive = .thud, .scale = 0.6, .start_ms = 0, .strength = .lift }};

// ---- The table ----

/// A row of the table: its rich column (primitives, or a newer constant) and its plain one.
const Row = struct {
    rich: union(enum) { none, steps: []const Step, constant: Constant },
    plain: ?Constant,
};

fn press(p: *const Profile, g: Group) Row {
    return .{ .rich = .{ .steps = p.down.get(g) }, .plain = .keyboard_press };
}

/// A modifier's finger up: it latches (the catch) unless it was `latched` already (it lets go).
fn toggle(p: *const Profile, latched: bool) Row {
    return if (latched)
        .{ .rich = .{ .steps = p.unlatch }, .plain = .toggle_off }
    else
        .{ .rich = .{ .steps = p.latch }, .plain = .toggle_on };
}

/// The row of `moment` on a key of group `g` in `preset`; `latched` is whether a modifier was
/// latched before the finger left (it toggles as the finger leaves).
fn row(preset: Preset, g: Group, moment: Moment, latched: bool) Row {
    const p = profiles.getPtrConst(preset);
    return switch (moment) {
        .down => press(p, g),
        .up => if (g == .modifier) toggle(p, latched) else .{ .rich = .{ .steps = p.up }, .plain = .keyboard_release },
        .cancel => .{ .rich = .none, .plain = null },
        .repeat => .{ .rich = .{ .steps = p.repeat }, .plain = .clock_tick },
        .click => if (g == .modifier) toggle(p, latched) else press(p, g),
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
/// for `moment` on a key of group `g` in `preset`. `latched`: whether the key, a modifier, was
/// latched before this moment. A row whose rich column is a constant plays it on a device that
/// composes at all (plays `click`), as the board's column says.
pub fn feel(preset: Preset, g: Group, moment: Moment, latched: bool, sdk: u16, supported: u32) Answer {
    const r = row(preset, g, moment, latched);
    if (sdk >= rich_since) switch (r.rich) {
        .none => {},
        .steps => |steps| if (plays(steps, supported)) return .{ .compose = steps },
        .constant => |k| if (supported & Primitive.click.bit() != 0) return .{ .constant = k.standIn(sdk) },
    };
    const k = r.plain orelse return .none;
    return .{ .constant = k.standIn(sdk) };
}

/// How Android counts a step's delay (`Composition.DELAY_TYPE_*`: the codes are Android's).
pub const DelayType = enum(u8) {
    /// A pause after the step before ends (`DELAY_TYPE_PAUSE`, every API).
    pause = 0,
    /// A time after the step before starts (`DELAY_TYPE_RELATIVE_START_OFFSET`, API 36).
    from_start = 1,
};

/// Android's delay before a step: `ms`, counted as `type` says.
pub const Delay = struct { ms: u16, type: DelayType = .pause };

/// Android's delay before step `i` of `steps` on API `sdk`, for a device whose primitives last
/// `lengths` (`Primitive.lengthIn`, 0 when it did not say), so that each step starts when it says
/// (`Step.start_ms`). A step with a start pauses for what is left once the step before has
/// played, never less than nothing. When the device did not say how long the step before lasts,
/// Android 16 and up counts from its start instead (the device knows); below it the step waits
/// its whole start. A step without a start comes right behind.
///
/// Counting from the start only then: Android drops a step that would start before the one
/// before it ends (measured on the emulator, API 37, whose primitives all last 100 ms: the
/// catch's tick at 35 ms from the start never played). A pause never drops one: on such a
/// device the tick comes late, right behind.
pub fn delayOf(steps: []const Step, i: usize, sdk: u16, lengths: u32) Delay {
    var begin: u32 = 0; // when the step before starts, ms after the moment
    var end: u32 = 0; // when the step before ends
    var delay: Delay = .{ .ms = 0 };
    for (steps[0 .. i + 1], 0..) |s, n| {
        const at = s.start_ms orelse {
            // Right behind the step before.
            begin = end;
            end = begin + s.primitive.lengthIn(lengths);
            delay = .{ .ms = 0 };
            continue;
        };
        if (n > 0 and sdk >= from_start_since and steps[n - 1].primitive.lengthIn(lengths) == 0) {
            const ms = at -| begin;
            begin += ms;
            delay = .{ .ms = @intCast(ms), .type = .from_start };
        } else {
            const ms = at -| end;
            begin = end + ms;
            delay = .{ .ms = @intCast(@min(ms, std.math.maxInt(u16))) };
        }
        end = begin + s.primitive.lengthIn(lengths);
    }
    return delay;
}

// ---- Across JNI ----

/// How many a step takes in `pack`.
pub const packed_step = 5;

/// The longest `pack`: a kind and two steps.
pub const packed_max = 1 + 2 * packed_step;

/// `answer` as it crosses JNI for a device on API `sdk` whose primitives last `lengths`
/// (`Primitive.lengthIn`), into `out`; gives how many are used. `[0]` is nothing,
/// `[1, constant]` a feedback constant, and `[2, …]` a composition: five for each step, its
/// primitive, its scale in thousandths, Android's delay before it in ms and how that counts
/// (`delayOf`, `DelayType`), and its `Strength` code.
pub fn pack(answer: Answer, sdk: u16, lengths: u32, out: *[packed_max]i32) usize {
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
            for (steps, 0..) |s, i| {
                const d = delayOf(steps, i, sdk, lengths);
                out[n..][0..packed_step].* = .{ @intFromEnum(s.primitive), @intFromFloat(@round(s.scale * 1000)), d.ms, @intFromEnum(d.type), @intFromEnum(s.strength) };
                n += packed_step;
            }
            return n;
        },
    }
}

/// The answer to codes as they cross JNI: an unknown preset is the default, an unknown group is
/// `base`, every other key's; an unknown moment, or an API below 0, is nothing.
pub fn feelCodes(preset: i32, group: i32, moment: i32, latched: bool, sdk: i32, supported: i32) Answer {
    const p = std.enums.fromInt(Preset, preset) orelse Preset.default;
    const g = std.enums.fromInt(Group, group) orelse .base;
    const m = std.enums.fromInt(Moment, moment) orelse return .none;
    const api = std.math.cast(u16, sdk) orelse return .none;
    return feel(p, g, m, latched, api, @bitCast(supported));
}

// ---- Tests ----

const testing = std.testing;

const all_primitives = Primitive.click.bit() | Primitive.thud.bit() | Primitive.tick.bit() | Primitive.low_tick.bit();

/// What a device says of its primitives' lengths, in ms.
fn lengthsOf(click: u8, thud: u8, tick: u8, low_tick: u8) u32 {
    return @as(u32, click) | @as(u32, thud) << 8 | @as(u32, tick) << 16 | @as(u32, low_tick) << 24;
}

fn expectSteps(expected: []const struct { Primitive, f32, ?u16 }, answer: Answer) !void {
    const steps = switch (answer) {
        .compose => |s| s,
        else => return error.TestExpectedCompose,
    };
    try testing.expectEqual(expected.len, steps.len);
    for (expected, steps) |e, s| {
        try testing.expectEqual(e[0], s.primitive);
        try testing.expectApproxEqAbs(e[1], s.scale, 1e-6);
        try testing.expectEqual(e[2], s.start_ms);
    }
}

fn expectConstant(expected: Constant, answer: Answer) !void {
    try testing.expectEqual(Answer{ .constant = expected }, answer);
}

/// The reference's table (`sound-presets/presets.js`, `haptic(id, moment, group)`), number for
/// number, written out again here and not read from `specs`: the two must agree.
const reference = [_]struct { Preset, Spec }{
    .{ .hand, .{
        .down = .{ .escape = &.{.{ .click, 1.0, 0 }}, .base = &.{.{ .click, 0.7, 0 }}, .modifier = &.{.{ .click, 0.7, 0 }}, .navigation = &.{.{ .click, 0.55, 0 }} },
        .up = &.{.{ .tick, 0.3, 0 }},
        .latch = &.{ .{ .click, 0.8, 0 }, .{ .tick, 0.5, 35 } },
        .unlatch = &.{.{ .tick, 0.6, 0 }},
        .repeat = &.{.{ .low_tick, 0.4, 0 }},
    } },
    .{ .water, .{
        .down = .{ .escape = &.{.{ .click, 0.9, 0 }}, .base = &.{.{ .click, 0.6, 0 }}, .modifier = &.{.{ .click, 0.6, 0 }}, .navigation = &.{.{ .click, 0.45, 0 }} },
        .up = &.{.{ .tick, 0.25, 0 }},
        .latch = &.{ .{ .click, 0.7, 0 }, .{ .tick, 0.45, 35 } },
        .unlatch = &.{.{ .tick, 0.5, 0 }},
        .repeat = &.{.{ .low_tick, 0.35, 0 }},
    } },
    .{ .felt, .{
        .down = .{ .escape = &.{.{ .low_tick, 1.0, 0 }}, .base = &.{.{ .low_tick, 0.75, 0 }}, .modifier = &.{.{ .low_tick, 0.75, 0 }}, .navigation = &.{.{ .low_tick, 0.55, 0 }} },
        .up = &.{.{ .low_tick, 0.3, 0 }},
        .latch = &.{ .{ .low_tick, 0.8, 0 }, .{ .low_tick, 0.5, 35 } },
        .unlatch = &.{.{ .low_tick, 0.6, 0 }},
        .repeat = &.{.{ .low_tick, 0.3, 0 }},
    } },
    .{ .red, .{
        .down = .{ .escape = &.{.{ .click, 0.75, 0 }}, .base = &.{.{ .click, 0.5, 0 }}, .modifier = &.{.{ .click, 0.5, 0 }}, .navigation = &.{.{ .click, 0.4, 0 }} },
        .up = &.{.{ .tick, 0.2, 0 }},
        .latch = &.{ .{ .click, 0.6, 0 }, .{ .tick, 0.4, 35 } },
        .unlatch = &.{.{ .tick, 0.45, 0 }},
        .repeat = &.{.{ .tick, 0.25, 0 }},
    } },
    .{ .blue, .{
        .down = .{ .escape = &.{ .{ .tick, 0.7, 0 }, .{ .click, 1.0, null } }, .base = &.{ .{ .tick, 0.6, 0 }, .{ .click, 0.7, null } }, .modifier = &.{ .{ .tick, 0.6, 0 }, .{ .click, 0.7, null } }, .navigation = &.{ .{ .tick, 0.5, 0 }, .{ .click, 0.5, null } } },
        .up = &.{.{ .tick, 0.35, 0 }},
        .latch = &.{ .{ .click, 0.8, 0 }, .{ .tick, 0.6, 35 } },
        .unlatch = &.{.{ .tick, 0.6, 0 }},
        .repeat = &.{.{ .tick, 0.35, 0 }},
    } },
    .{ .domes, .{
        .down = .{ .escape = &.{ .{ .click, 0.6, 0 }, .{ .low_tick, 0.8, null } }, .base = &.{ .{ .click, 0.45, 0 }, .{ .low_tick, 0.6, null } }, .modifier = &.{ .{ .click, 0.45, 0 }, .{ .low_tick, 0.6, null } }, .navigation = &.{ .{ .click, 0.35, 0 }, .{ .low_tick, 0.45, null } } },
        .up = &.{.{ .tick, 0.35, 0 }},
        .latch = &.{ .{ .low_tick, 0.9, 0 }, .{ .tick, 0.45, 35 } },
        .unlatch = &.{.{ .low_tick, 0.6, 0 }},
        .repeat = &.{.{ .low_tick, 0.35, 0 }},
    } },
};

fn expectBeats(expected: Beats, answer: Answer) !void {
    const steps = switch (answer) {
        .compose => |s| s,
        else => return error.TestExpectedCompose,
    };
    try testing.expectEqual(expected.len, steps.len);
    for (expected, steps) |e, s| {
        try testing.expectEqual(e[0], s.primitive);
        try testing.expectEqual(e[1], s.scale);
        try testing.expectEqual(e[2], s.start_ms);
    }
}

test "every preset is the reference's, step for step, on every key" {
    try testing.expectEqual(std.enums.values(Preset).len, reference.len);
    for (reference, std.enums.values(Preset)) |ref, preset| {
        try testing.expectEqual(preset, ref[0]);
        const r = ref[1];
        for (std.enums.values(Group)) |g| {
            const down = switch (g) {
                .escape => r.down.escape,
                .base => r.down.base,
                .modifier => r.down.modifier,
                .navigation => r.down.navigation,
            };
            try expectBeats(down, feel(preset, g, .down, false, 34, all_primitives));
            // A click with no finger presses as a finger does, but on a modifier.
            if (g != .modifier) try expectBeats(down, feel(preset, g, .click, false, 34, all_primitives));
            if (g != .modifier) try expectBeats(r.up, feel(preset, g, .up, false, 34, all_primitives));
            try expectBeats(r.repeat, feel(preset, g, .repeat, false, 34, all_primitives));
        }
        try expectBeats(r.latch, feel(preset, .modifier, .up, false, 34, all_primitives));
        try expectBeats(r.unlatch, feel(preset, .modifier, .up, true, 34, all_primitives));
        try expectBeats(r.latch, feel(preset, .modifier, .click, false, 34, all_primitives));
        try expectBeats(r.unlatch, feel(preset, .modifier, .click, true, 34, all_primitives));
    }
}

test "each step is named for a debug build's tuning, whatever the preset" {
    for (std.enums.values(Preset)) |preset| {
        const p = profiles.get(preset);
        const presses = [_]struct { Group, Strength, Strength }{
            .{ .escape, .press_escape, .follow_escape },     .{ .base, .press, .follow },
            .{ .modifier, .press_modifier, .follow_modifier }, .{ .navigation, .press_navigation, .follow_navigation },
        };
        for (presses) |c| for (p.down.get(c[0]), 0..) |s, i|
            try testing.expectEqual(if (i == 0) c[1] else c[2], s.strength);
        try testing.expectEqual(Strength.release, p.up[0].strength);
        try testing.expectEqual(Strength.catch_click, p.latch[0].strength);
        try testing.expectEqual(Strength.catch_tick, p.latch[1].strength);
        try testing.expectEqual(Strength.unlatch, p.unlatch[0].strength);
        try testing.expectEqual(Strength.repeat, p.repeat[0].strength);
    }
}

test "without primitives every preset plays the same constants, the reference's fallback" {
    // HAPTIC_FALLBACK: down KEYBOARD_PRESS, up KEYBOARD_RELEASE, latch TOGGLE_ON, unlatch
    // TOGGLE_OFF, repeat CLOCK_TICK.
    for (std.enums.values(Preset)) |preset| for ([_]u32{ 0, Primitive.thud.bit() }) |supported| {
        for (std.enums.values(Group)) |g| {
            try expectConstant(.keyboard_press, feel(preset, g, .down, false, 34, supported));
            try expectConstant(.clock_tick, feel(preset, g, .repeat, false, 34, supported));
            if (g != .modifier) try expectConstant(.keyboard_release, feel(preset, g, .up, false, 34, supported));
            // Below Android 12, whatever the device says.
            try expectConstant(.keyboard_press, feel(preset, g, .down, false, 30, all_primitives));
        }
        try expectConstant(.toggle_on, feel(preset, .modifier, .up, false, 34, supported));
        try expectConstant(.toggle_off, feel(preset, .modifier, .up, true, 34, supported));
        // Below API 34 the toggles stand down to the keyboard release.
        try expectConstant(.keyboard_release, feel(preset, .modifier, .up, false, 33, supported));
    };
}

test "a device without one of a row's primitives plays the row's constant" {
    // Pebbles on felt is the low tick alone; Capacitive domes press with a click and a low tick.
    const no_low_tick = all_primitives & ~Primitive.low_tick.bit();
    try expectConstant(.keyboard_press, feel(.felt, .base, .down, false, 34, no_low_tick));
    try expectConstant(.keyboard_press, feel(.domes, .escape, .down, false, 34, no_low_tick));
    try expectConstant(.toggle_on, feel(.domes, .modifier, .up, false, 34, no_low_tick));
    // Blue switches press with a tick and a click.
    try expectConstant(.keyboard_press, feel(.blue, .base, .down, false, 34, Primitive.click.bit()));
    try expectSteps(&.{ .{ .tick, 0.6, 0 }, .{ .click, 0.7, null } }, feel(.blue, .base, .down, false, 34, Primitive.click.bit() | Primitive.tick.bit()));
}

test "every composition starts with its moment: the sound never starts before the feel" {
    for (std.enums.values(Preset)) |preset| for (std.enums.values(Group)) |g| for (std.enums.values(Moment)) |m| for ([_]bool{ false, true }) |latched| {
        switch (feel(preset, g, m, latched, 34, all_primitives)) {
            .compose => |steps| {
                try testing.expectEqual(@as(?u16, 0), steps[0].start_ms);
                for ([_]u16{ 34, 36 }) |sdk| try testing.expectEqual(Delay{ .ms = 0 }, delayOf(steps, 0, sdk, lengthsOf(12, 20, 6, 10)));
            },
            else => {},
        }
    };
}

test "the catch's second step starts 35 ms after its first, with the sound's second stone" {
    try testing.expectEqual(@as(u16, 35), latch_delay_ms);
    const lengths = [_]u32{ 0, lengthsOf(12, 20, 6, 10), lengthsOf(34, 40, 30, 35), lengthsOf(100, 100, 100, 100) };
    for (std.enums.values(Preset)) |preset| for (lengths) |l| {
        const steps = feel(preset, .modifier, .up, false, 34, all_primitives).compose;
        try testing.expectEqual(@as(?u16, latch_delay_ms), steps[1].start_ms);
        const first = steps[0].primitive.lengthIn(l);
        if (first == 0) {
            // The device did not say: from Android 16, 35 ms after the first starts; below it, all 35 ms.
            for ([_]u16{ 36, 37 }) |sdk| try testing.expectEqual(Delay{ .ms = 35, .type = .from_start }, delayOf(steps, 1, sdk, l));
            for ([_]u16{ 31, 34, 35 }) |sdk| try testing.expectEqual(Delay{ .ms = 35 }, delayOf(steps, 1, sdk, l));
            continue;
        }
        // Otherwise, on every API, the pause is what is left of 35 ms once the first step has played.
        for ([_]u16{ 31, 34, 35, 36, 37 }) |sdk| {
            if (first > 35) {
                try testing.expectEqual(Delay{ .ms = 0 }, delayOf(steps, 1, sdk, l));
                continue;
            }
            try testing.expectEqual(Delay{ .ms = 35 - first }, delayOf(steps, 1, sdk, l));
            try testing.expectEqual(@as(u32, latch_delay_ms), first + delayOf(steps, 1, sdk, l).ms);
        }
    };
}

test "a press's second step plays right behind its first: Blue's tick then click, the domes' click then low tick" {
    const l = lengthsOf(12, 20, 6, 10);
    for (std.enums.values(Group)) |g| {
        const blue = feel(.blue, g, .down, false, 34, all_primitives).compose;
        try testing.expectEqual(Primitive.tick, blue[0].primitive);
        try testing.expectEqual(Primitive.click, blue[1].primitive);
        for ([_]u16{ 34, 36 }) |sdk| try testing.expectEqual(Delay{ .ms = 0 }, delayOf(blue, 1, sdk, l));
        const domes = feel(.domes, g, .down, false, 34, all_primitives).compose;
        try testing.expectEqual(Primitive.click, domes[0].primitive);
        try testing.expectEqual(Primitive.low_tick, domes[1].primitive);
        for ([_]u16{ 34, 36 }) |sdk| try testing.expectEqual(Delay{ .ms = 0 }, delayOf(domes, 1, sdk, l));
    }
}

test "a first step longer than the beat leaves no pause, never a negative one, and never drops the second" {
    const steps = feel(.hand, .modifier, .up, false, 34, all_primitives).compose;
    for ([_]u16{ 35, 36, 37 }) |sdk| {
        try testing.expectEqual(Delay{ .ms = 0 }, delayOf(steps, 1, sdk, lengthsOf(60, 0, 0, 0)));
        try testing.expectEqual(Delay{ .ms = 0 }, delayOf(steps, 1, sdk, lengthsOf(35, 0, 0, 0)));
        try testing.expectEqual(Delay{ .ms = 1 }, delayOf(steps, 1, sdk, lengthsOf(34, 0, 0, 0)));
    }
    // The emulator says 100 ms for every primitive. Counted from the click's start, Android dropped
    // the tick; a pause plays it, right behind.
    try testing.expectEqual(Delay{ .ms = 0 }, delayOf(steps, 1, 37, lengthsOf(100, 100, 100, 100)));
    // Only the length of the step before counts: a tick the device did not time changes nothing.
    try testing.expectEqual(Delay{ .ms = 23 }, delayOf(steps, 1, 37, lengthsOf(12, 0, 0, 0)));
    try testing.expectEqual(Delay{ .ms = 35, .type = .from_start }, delayOf(steps, 1, 37, lengthsOf(0, 0, 6, 0)));
}

test "the delay types are Android's" {
    // Composition.DELAY_TYPE_PAUSE and DELAY_TYPE_RELATIVE_START_OFFSET.
    try testing.expectEqual(@as(u8, 0), @intFromEnum(DelayType.pause));
    try testing.expectEqual(@as(u8, 1), @intFromEnum(DelayType.from_start));
    try testing.expectEqual(@as(u16, 36), from_start_since);
}

test "a primitive's length is its byte of what the device says" {
    const l = lengthsOf(12, 20, 6, 255);
    try testing.expectEqual(@as(u16, 12), Primitive.click.lengthIn(l));
    try testing.expectEqual(@as(u16, 20), Primitive.thud.lengthIn(l));
    try testing.expectEqual(@as(u16, 6), Primitive.tick.lengthIn(l));
    try testing.expectEqual(@as(u16, 255), Primitive.low_tick.lengthIn(l));
    for (std.enums.values(Primitive)) |p| try testing.expectEqual(@as(u16, 0), p.lengthIn(0));
}

test "the default preset is Pebbles in hand, #384's table as it was" {
    try testing.expectEqual(Preset.hand, Preset.default);
    try testing.expectEqual(@as(u8, 0), @intFromEnum(Preset.default));
}

test "down: a click as hard as the key looks heavy, the plain keyboard press without primitives" {
    const cases = [_]struct { Group, f32 }{ .{ .escape, 1.0 }, .{ .base, 0.7 }, .{ .modifier, 0.7 }, .{ .navigation, 0.55 } };
    for (cases) |case| for ([_]bool{ false, true }) |latched| {
        try expectSteps(&.{.{ .click, case[1], 0 }}, feel(.hand, case[0], .down, latched, 34, all_primitives));
        try expectConstant(.keyboard_press, feel(.hand, case[0], .down, latched, 34, 0));
        try expectConstant(.keyboard_press, feel(.hand, case[0], .down, latched, 30, all_primitives));
    };
}

test "up: a light tick for every key but a modifier, the keyboard release without primitives" {
    for ([_]Group{ .escape, .base, .navigation }) |g| for ([_]bool{ false, true }) |latched| {
        try expectSteps(&.{.{ .tick, 0.3, 0 }}, feel(.hand, g, .up, latched, 31, all_primitives));
        try expectConstant(.keyboard_release, feel(.hand, g, .up, latched, 31, Primitive.click.bit()));
    };
}

test "up on a modifier: the catch as it latches, one tick as it lets go" {
    try expectSteps(&.{ .{ .click, 0.8, 0 }, .{ .tick, 0.5, 35 } }, feel(.hand, .modifier, .up, false, 34, all_primitives));
    try expectSteps(&.{.{ .tick, 0.6, 0 }}, feel(.hand, .modifier, .up, true, 34, all_primitives));
    // Without primitives: the toggle constants from 34, the keyboard release below.
    try expectConstant(.toggle_on, feel(.hand, .modifier, .up, false, 34, 0));
    try expectConstant(.toggle_off, feel(.hand, .modifier, .up, true, 34, 0));
    try expectConstant(.keyboard_release, feel(.hand, .modifier, .up, false, 33, 0));
    try expectConstant(.keyboard_release, feel(.hand, .modifier, .up, true, 30, all_primitives));
    // The catch needs both primitives: a device without the tick plays the constant.
    try expectConstant(.toggle_on, feel(.hand, .modifier, .up, false, 34, Primitive.click.bit()));
}

test "cancel: nothing, whatever the preset, the key and the device" {
    for (std.enums.values(Preset)) |preset| for (std.enums.values(Group)) |g| for ([_]bool{ false, true }) |latched| for ([_]u16{ 30, 31, 34, 37 }) |sdk| {
        try testing.expectEqual(Answer.none, feel(preset, g, .cancel, latched, sdk, all_primitives));
        try testing.expectEqual(Answer.none, feel(preset, g, .cancel, latched, sdk, 0));
    };
}

test "repeat: a low tick from Android 12, the clock's tick before it or without the primitive" {
    for (std.enums.values(Group)) |g| {
        try expectSteps(&.{.{ .low_tick, 0.4, 0 }}, feel(.hand, g, .repeat, false, 31, all_primitives));
        // API 30 has no low tick: the plain column, whatever the device says.
        try expectConstant(.clock_tick, feel(.hand, g, .repeat, false, 30, all_primitives));
        try expectConstant(.clock_tick, feel(.hand, g, .repeat, false, 34, all_primitives & ~Primitive.low_tick.bit()));
    }
}

test "click with no finger: a modifier toggles as at its finger up, any other key presses" {
    try expectSteps(&.{ .{ .click, 0.8, 0 }, .{ .tick, 0.5, 35 } }, feel(.hand, .modifier, .click, false, 34, all_primitives));
    try expectSteps(&.{.{ .tick, 0.6, 0 }}, feel(.hand, .modifier, .click, true, 34, all_primitives));
    try expectSteps(&.{.{ .click, 1.0, 0 }}, feel(.hand, .escape, .click, false, 34, all_primitives));
    try expectConstant(.keyboard_press, feel(.hand, .base, .click, false, 34, 0));
}

test "the editor: a thud to lift, a segment tick per cell, confirm to drop, reject to remove, in every preset" {
    for (std.enums.values(Preset)) |preset| for (std.enums.values(Group)) |g| {
        try expectSteps(&.{.{ .thud, 0.6, 0 }}, feel(preset, g, .lift, false, 31, all_primitives));
        try expectConstant(.long_press, feel(preset, g, .lift, false, 31, all_primitives & ~Primitive.thud.bit()));
        try expectConstant(.long_press, feel(preset, g, .lift, false, 30, all_primitives));
        try expectConstant(.segment_tick, feel(preset, g, .cross, false, 34, all_primitives));
        // Composing below 34, the segment tick is unknown: the clock's tick stands in.
        try expectConstant(.clock_tick, feel(preset, g, .cross, false, 33, all_primitives));
        try expectConstant(.clock_tick, feel(preset, g, .cross, false, 34, 0));
        try expectConstant(.confirm, feel(preset, g, .drop, false, 34, all_primitives));
        try expectConstant(.confirm, feel(preset, g, .drop, false, 30, 0));
        try expectConstant(.reject, feel(preset, g, .remove, false, 31, all_primitives));
        try expectConstant(.long_press, feel(preset, g, .remove, false, 34, 0));
        try expectConstant(.long_press, feel(preset, g, .remove, false, 30, all_primitives));
    };
}

test "every answer plays on the API it is given" {
    for (std.enums.values(Preset)) |preset| for (std.enums.values(Group)) |g| for (std.enums.values(Moment)) |m| for ([_]bool{ false, true }) |latched|
        for ([_]u16{ 30, 31, 33, 34, 37 }) |sdk| for ([_]u32{ 0, Primitive.click.bit(), all_primitives }) |supported| {
            switch (feel(preset, g, m, latched, sdk, supported)) {
                .none => try testing.expectEqual(Moment.cancel, m),
                .constant => |k| try testing.expect(k.since() <= sdk),
                .compose => |steps| {
                    try testing.expect(sdk >= rich_since);
                    try testing.expect(plays(steps, supported));
                },
            }
        };
}

test "every scale is more than 0 and at most 1" {
    for (std.enums.values(Preset)) |preset| for (std.enums.values(Group)) |g| for (std.enums.values(Moment)) |m| for ([_]bool{ false, true }) |latched| {
        switch (feel(preset, g, m, latched, 34, all_primitives)) {
            .compose => |steps| for (steps) |s| try testing.expect(s.scale > 0 and s.scale <= 1),
            else => {},
        }
    };
}

test "the codes are Android's" {
    try testing.expectEqual(@as(u8, 1), @intFromEnum(Primitive.click));
    try testing.expectEqual(@as(u8, 2), @intFromEnum(Primitive.thud));
    try testing.expectEqual(@as(u8, 7), @intFromEnum(Primitive.tick));
    try testing.expectEqual(@as(u8, 8), @intFromEnum(Primitive.low_tick));
    try testing.expectEqual(@as(u32, 0b1_1000_0110), all_primitives);
}

test "pack: the kind, then the constant or five for each step, its delay timed for the device" {
    var out: [packed_max]i32 = undefined;
    try testing.expectEqualSlices(i32, &.{0}, out[0..pack(.none, 34, 0, &out)]);
    try testing.expectEqualSlices(i32, &.{ 1, 7 }, out[0..pack(.{ .constant = .keyboard_release }, 34, 0, &out)]);
    const catches = feel(.hand, .modifier, .up, false, 34, all_primitives);
    // A device that did not say how long its click lasts: the catch's tick waits the whole 35 ms.
    try testing.expectEqualSlices(i32, &.{ 2, 1, 800, 0, 0, 5, 7, 500, 35, 0, 6 }, out[0..pack(catches, 34, 0, &out)]);
    // A click of 12 ms: 23 ms more, so the tick still starts 35 ms after the click.
    try testing.expectEqualSlices(i32, &.{ 2, 1, 800, 0, 0, 5, 7, 500, 23, 0, 6 }, out[0..pack(catches, 34, lengthsOf(12, 20, 6, 10), &out)]);
    // The same on Android 16; there, a device that did not say counts 35 ms from the click's start.
    try testing.expectEqualSlices(i32, &.{ 2, 1, 800, 0, 0, 5, 7, 500, 23, 0, 6 }, out[0..pack(catches, 36, lengthsOf(12, 20, 6, 10), &out)]);
    try testing.expectEqualSlices(i32, &.{ 2, 1, 800, 0, 0, 5, 7, 500, 35, 1, 6 }, out[0..pack(catches, 36, 0, &out)]);
    try testing.expectEqualSlices(i32, &.{ 2, 1, 550, 0, 0, 2 }, out[0..pack(feel(.hand, .navigation, .down, false, 34, all_primitives), 34, 0, &out)]);
    // Blue switches: the tick, then the click right behind it.
    try testing.expectEqualSlices(i32, &.{ 2, 7, 600, 0, 0, 0, 1, 700, 0, 0, 10 }, out[0..pack(feel(.blue, .base, .down, false, 36, all_primitives), 36, lengthsOf(12, 20, 6, 10), &out)]);
}

test "feelCodes: an unknown preset is the default, an unknown group a base key, an unknown moment or API nothing" {
    try testing.expectEqual(feel(.hand, .base, .down, false, 34, all_primitives), feelCodes(0, 99, 0, false, 34, @bitCast(all_primitives)));
    try testing.expectEqual(feel(.hand, .escape, .down, false, 34, all_primitives), feelCodes(99, 0, 0, false, 34, @bitCast(all_primitives)));
    try testing.expectEqual(feel(.hand, .escape, .down, false, 34, all_primitives), feelCodes(-1, 0, 0, false, 34, @bitCast(all_primitives)));
    try testing.expectEqual(feel(.domes, .navigation, .down, false, 34, all_primitives), feelCodes(5, 3, 0, false, 34, @bitCast(all_primitives)));
    try testing.expectEqual(Answer.none, feelCodes(0, 1, 99, false, 34, @bitCast(all_primitives)));
    try testing.expectEqual(Answer.none, feelCodes(0, 1, 0, false, -1, @bitCast(all_primitives)));
    try expectConstant(.keyboard_press, feelCodes(4, 0, 0, false, 34, 0));
}

test "API 31 to 33: the catch and the let-go compose, the plain toggles stand down" {
    for ([_]u16{ 31, 32, 33 }) |sdk| {
        try expectSteps(&.{ .{ .click, 0.8, 0 }, .{ .tick, 0.5, 35 } }, feel(.hand, .modifier, .up, false, sdk, all_primitives));
        try expectSteps(&.{.{ .tick, 0.6, 0 }}, feel(.hand, .modifier, .up, true, sdk, all_primitives));
        try expectConstant(.keyboard_release, feel(.hand, .modifier, .up, true, sdk, Primitive.click.bit()));
    }
    // A device with the click and no tick lets go with the toggle constant.
    try expectConstant(.toggle_off, feel(.hand, .modifier, .up, true, 34, Primitive.click.bit()));
}

test "click with no finger on a navigation key or a modifier, and up on API 30" {
    try expectSteps(&.{.{ .click, 0.55, 0 }}, feel(.hand, .navigation, .click, false, 34, all_primitives));
    try expectConstant(.toggle_on, feel(.hand, .modifier, .click, false, 34, 0));
    try expectConstant(.keyboard_release, feel(.hand, .modifier, .click, true, 33, 0));
    try expectConstant(.keyboard_release, feel(.hand, .base, .up, false, 30, all_primitives));
}

test "a key's moments are the stroke's, code for code" {
    for (std.enums.values(key_stroke.Moment)) |m|
        try testing.expectEqual(@as(u8, @intFromEnum(m)), @intFromEnum(Moment.ofStroke(m)));
}

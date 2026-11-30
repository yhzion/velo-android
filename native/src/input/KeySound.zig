//! Which sound each moment of a key's stroke makes (#385). A key is heard as it is felt
//! (`KeyFeel.zig`): at the same moments (`KeyStroke.zig`), a press as the finger lands and a
//! lift as it leaves, a modifier's catch as it latches, a grain at each repeat of a held key.
//! Pure, std only, no state: the caller names the key and the moment and plays the answer
//! (Kotlin: `KeySoundNative.voice`, read by `NativeKeySoundCore.sound` in `KeySounds.kt`). A
//! held key's run of repeat grains is a value the caller keeps for the key and passes back
//! (`tick`).
//!
//! The stone a key plays is its group's (`KeyLayout.group`), but for the two keys that have a
//! stone of their own, Space and Enter.
const std = @import("std");
const key_layout = @import("KeyLayout.zig");
const key_stroke = @import("KeyStroke.zig");
const key_feel = @import("KeyFeel.zig");
const KeySynth = @import("../audio/KeySynth.zig");

pub const Voice = KeySynth.Voice;
pub const Moment = key_stroke.Moment;

/// Which stone a key plays as it goes down.
pub const Stone = enum {
    base,
    navigation,
    escape,
    modifier,
    space,
    enter,

    /// The stone of the key named `name`: Space's and Enter's own, or else its group's.
    pub fn of(name: []const u8) Stone {
        if (std.mem.eql(u8, name, "Space")) return .space;
        if (std.mem.eql(u8, name, "Enter")) return .enter;
        return switch (key_layout.group(name)) {
            .escape => .escape,
            .base => .base,
            .modifier => .modifier,
            .navigation => .navigation,
        };
    }

    /// The voice of this stone touching down.
    fn press(s: Stone) Voice {
        return switch (s) {
            .base => .base,
            .navigation => .nav,
            .escape => .esc,
            .modifier => .mod_down,
            .space => .space,
            .enter => .enter,
        };
    }
};

/// What a moment sounds like.
pub const Sound = union(enum) {
    /// Nothing is heard.
    none,
    /// One voice, at its own level.
    voice: Voice,
    /// A repeat grain: the player picks between the two and sets the level by how long the key
    /// has been held (`KeyMixer.triggerRepeatAt`).
    tick,
};

/// A modifier's finger up: it latches (the catch) unless it was `latched` already (it lets go).
fn toggle(latched: bool) Sound {
    return .{ .voice = if (latched) .mod_unlatch else .mod_latch };
}

/// The sound of `moment` on a key that plays `stone`; `latched` is whether the key, a modifier,
/// was latched before the moment (it toggles as the finger leaves).
pub fn sound(stone: Stone, moment: Moment, latched: bool) Sound {
    return switch (moment) {
        .down => .{ .voice = stone.press() },
        .up => if (stone == .modifier) toggle(latched) else .{ .voice = .release },
        // The touch became a scroll or was taken away: no key is sent, nothing is heard.
        .cancel => .none,
        .repeat => .tick,
        // A screen reader's or a keyboard's click: no finger came down or left, so the stroke is
        // heard once, as its finger up would be for a modifier, as its press otherwise.
        .click => if (stone == .modifier) toggle(latched) else .{ .voice = stone.press() },
    };
}

/// A key with no run of repeat grains: what the caller passes to `tick` for the first one.
pub const no_hold: i64 = -1;

/// One repeat grain of a held key: the run as the caller keeps it for the next one, how long
/// ago the run's first grain was, and whether this is the second of a pair (grain B).
pub const Tick = struct { hold: i64, elapsed_ms: f32, second: bool };

/// The repeat grain a held key makes at `now_ms` (any clock that only goes forward, in ms),
/// given its run so far: `hold` is what the last `tick` of this key gave, or `no_hold` for a
/// key that starts one. The grains alternate from the first, and each tells how long ago the
/// first was, which is what they get quieter by. The caller forgets a key's run when anything
/// but another repeat happens to it (`sound` gives `.tick` for nothing else).
///
/// The run is one number: the time of its first grain, and whether the next is the second of
/// a pair, in the lowest bit. A value that is no run is taken as none.
pub fn tick(hold: i64, now_ms: i64) Tick {
    const now = @max(now_ms, 0);
    // The time is kept in 62 bits: a clock that far on wraps the run to a new one, harmlessly.
    const since: i64 = if (hold >= 0) hold >> 1 else now;
    const second = hold >= 0 and (hold & 1) == 1;
    const elapsed: i64 = @max(now -| since, 0);
    return .{
        .hold = ((since & (std.math.maxInt(i64) >> 1)) << 1) | @as(i64, if (second) 0 else 1),
        .elapsed_ms = @floatFromInt(elapsed),
        .second = second,
    };
}

/// `Sound.none` as it crosses JNI.
pub const code_none: i32 = -1;
/// `Sound.tick` as it crosses JNI.
pub const code_tick: i32 = -2;

/// A sound as it crosses JNI: a voice's own code (`KeySynth.Voice`, 0 and up), `code_none` or
/// `code_tick`.
pub fn pack(s: Sound) i32 {
    return switch (s) {
        .none => code_none,
        .voice => |v| @backingInt(v),
        .tick => code_tick,
    };
}

/// `sound` for the key named `name`, from a moment's code as it crosses JNI
/// (`KeyStroke.Moment`'s): an unknown moment, and one of the key bar's editor
/// (`KeyFeel.Moment`), is heard as nothing.
pub fn soundCode(name: []const u8, moment: i32, latched: bool) i32 {
    const m = std.enums.fromInt(Moment, moment) orelse return code_none;
    return pack(sound(Stone.of(name), m, latched));
}

// ---- Tests ----

const testing = std.testing;

test "KeySound: a key's stone is Space's or Enter's own, or else its group's" {
    const cases = [_]struct { []const u8, Stone }{
        .{ "Space", .space },
        .{ "Enter", .enter },
        .{ "Esc", .escape },
        .{ "Ctrl", .modifier },
        .{ "Alt", .modifier },
        .{ "Shift", .modifier },
        .{ "Left", .navigation },
        .{ "Down", .navigation },
        .{ "Up", .navigation },
        .{ "Right", .navigation },
        .{ "Home", .navigation },
        .{ "End", .navigation },
        .{ "PgUp", .navigation },
        .{ "PgDn", .navigation },
        .{ "Tab", .base },
        .{ "Backspace", .base },
        .{ "Delete", .base },
        .{ "Paste", .base },
        .{ "/", .base },
        .{ "F13", .base },
        // A key the app does not know, and names that only look like the two.
        .{ "", .base },
        .{ "space", .base },
        .{ "Enter ", .base },
    };
    for (cases) |c| try testing.expectEqual(c[1], Stone.of(c[0]));
}

test "KeySound: the whole table: each stone at each moment" {
    const V = Voice;
    const Row = struct { stone: Stone, down: V, up: V, up_latched: V, click: V, click_latched: V };
    const rows = [_]Row{
        .{ .stone = .base, .down = .base, .up = .release, .up_latched = .release, .click = .base, .click_latched = .base },
        .{ .stone = .navigation, .down = .nav, .up = .release, .up_latched = .release, .click = .nav, .click_latched = .nav },
        .{ .stone = .escape, .down = .esc, .up = .release, .up_latched = .release, .click = .esc, .click_latched = .esc },
        // A modifier sounds like any key going down; it latches, with its catch, or lets go as
        // the finger lifts. A click of it has only that second half.
        .{ .stone = .modifier, .down = .mod_down, .up = .mod_latch, .up_latched = .mod_unlatch, .click = .mod_latch, .click_latched = .mod_unlatch },
        .{ .stone = .space, .down = .space, .up = .release, .up_latched = .release, .click = .space, .click_latched = .space },
        .{ .stone = .enter, .down = .enter, .up = .release, .up_latched = .release, .click = .enter, .click_latched = .enter },
    };
    try testing.expectEqual(std.enums.values(Stone).len, rows.len);
    for (rows, std.enums.values(Stone)) |row, stone| {
        try testing.expectEqual(stone, row.stone);
        for ([_]bool{ false, true }) |latched| {
            // Going down never depends on the latch; a touch taken away is silent; a repeat is a grain.
            try testing.expectEqual(Sound{ .voice = row.down }, sound(stone, .down, latched));
            try testing.expectEqual(Sound.none, sound(stone, .cancel, latched));
            try testing.expectEqual(Sound.tick, sound(stone, .repeat, latched));
        }
        try testing.expectEqual(Sound{ .voice = row.up }, sound(stone, .up, false));
        try testing.expectEqual(Sound{ .voice = row.up_latched }, sound(stone, .up, true));
        try testing.expectEqual(Sound{ .voice = row.click }, sound(stone, .click, false));
        try testing.expectEqual(Sound{ .voice = row.click_latched }, sound(stone, .click, true));
    }
}

test "KeySound: a key is heard at the moments it is felt, and only then" {
    // The haptic table (`KeyFeel.feel`) on a phone that plays every primitive: whatever the key
    // feel picked, a key's group and its latch, a moment with a feel has a sound and a moment
    // with none has none.
    const every_primitive: u32 = 0xFFFF_FFFF;
    const names = [_][]const u8{ "Tab", "Left", "Esc", "Ctrl", "Space", "Enter" };
    for (std.enums.values(key_feel.Preset)) |preset| {
        for (names) |name| {
            for (std.enums.values(Moment)) |moment| {
                for ([_]bool{ false, true }) |latched| {
                    const felt = key_feel.feel(preset, key_layout.group(name), key_feel.Moment.ofStroke(moment), latched, 36, every_primitive);
                    const heard = sound(Stone.of(name), moment, latched);
                    try testing.expectEqual(felt == .none, heard == .none);
                }
            }
        }
    }
}

test "KeySound: the key feel a setting names is one sound and one feel of the same name and code" {
    // One setting (`keySound`) picks both: the sound family (`KeySynth.Family`) and the feel
    // (`KeyFeel.Preset`). A name one of them does not know would be heard as one preset and
    // felt as another.
    const families = std.enums.values(KeySynth.Family);
    const presets = std.enums.values(key_feel.Preset);
    try testing.expectEqual(presets.len, families.len);
    for (families, presets) |family, preset| {
        try testing.expectEqualStrings(@tagName(preset), @tagName(family));
        try testing.expectEqual(@as(u8, @backingInt(preset)), @as(u8, @backingInt(family)));
    }
    try testing.expectEqualStrings(@tagName(key_feel.Preset.default), @tagName(KeySynth.Family.default));
}

test "KeySound: a held key's grains alternate from the first and tell how long ago it was" {
    // The hold's first send, then one every 60 ms as the key bar's clock has them, one late.
    var hold = no_hold;
    const at = [_]i64{ 10_380, 10_440, 10_500, 10_563, 10_620 };
    const elapsed = [_]f32{ 0, 60, 120, 183, 240 };
    for (at, elapsed, 0..) |now, want, n| {
        const t = tick(hold, now);
        try testing.expectEqual(want, t.elapsed_ms);
        try testing.expectEqual(n % 2 == 1, t.second);
        try testing.expect(t.hold != no_hold and t.hold >= 0);
        hold = t.hold;
    }

    // A key that starts a run, whenever: its first grain is a first grain.
    for ([_]i64{ 0, 1, 59, 123_456_789 }) |now| {
        const first = tick(no_hold, now);
        try testing.expectEqual(@as(f32, 0), first.elapsed_ms);
        try testing.expect(!first.second);
        // And the one after it, 60 ms on, is the second of the pair.
        const next = tick(first.hold, now + 60);
        try testing.expectEqual(@as(f32, 60), next.elapsed_ms);
        try testing.expect(next.second);
    }

    // Two keys held at once each keep their own run.
    const left = tick(no_hold, 1_000);
    const back = tick(no_hold, 1_030);
    try testing.expect(left.hold != back.hold);
    try testing.expectEqual(@as(f32, 60), tick(left.hold, 1_060).elapsed_ms);
    try testing.expectEqual(@as(f32, 30), tick(back.hold, 1_060).elapsed_ms);

    // A clock that went back, or a time below zero: no time has passed, and nothing breaks.
    const run = tick(no_hold, 5_000);
    try testing.expectEqual(@as(f32, 0), tick(run.hold, 4_000).elapsed_ms);
    try testing.expectEqual(@as(f32, 0), tick(no_hold, -7).elapsed_ms);
    try testing.expectEqual(@as(f32, 5), tick(tick(no_hold, -7).hold, 5).elapsed_ms);
    // A value that is no run is taken as none: a first grain.
    for ([_]i64{ -2, std.math.minInt(i64) }) |junk| {
        const t = tick(junk, 9_000);
        try testing.expectEqual(@as(f32, 0), t.elapsed_ms);
        try testing.expect(!t.second);
    }
    // Far along a hold, and far along the clock: still finite, still alternating.
    const late = tick(tick(no_hold, 0).hold, std.math.maxInt(i64));
    try testing.expect(std.math.isFinite(late.elapsed_ms) and late.elapsed_ms > 0);
    try testing.expect(late.second);
    const far = tick(no_hold, std.math.maxInt(i64) >> 2);
    try testing.expect(far.hold >= 0);
    try testing.expectEqual(@as(f32, 60), tick(far.hold, (std.math.maxInt(i64) >> 2) + 60).elapsed_ms);
    try testing.expectEqual(@as(i64, -1), no_hold);
}

test "KeySound: over JNI a voice is its code, and nothing and a grain have codes of their own" {
    try testing.expectEqual(@as(i32, -1), code_none);
    try testing.expectEqual(@as(i32, -2), code_tick);
    try testing.expectEqual(@as(i32, @backingInt(Voice.esc)), soundCode("Esc", @backingInt(Moment.down), false));
    try testing.expectEqual(@as(i32, @backingInt(Voice.release)), soundCode("Esc", @backingInt(Moment.up), false));
    try testing.expectEqual(@as(i32, @backingInt(Voice.mod_latch)), soundCode("Ctrl", @backingInt(Moment.up), false));
    try testing.expectEqual(@as(i32, @backingInt(Voice.mod_unlatch)), soundCode("Ctrl", @backingInt(Moment.up), true));
    try testing.expectEqual(@as(i32, @backingInt(Voice.space)), soundCode("Space", @backingInt(Moment.click), false));
    try testing.expectEqual(code_tick, soundCode("Backspace", @backingInt(Moment.repeat), false));
    try testing.expectEqual(code_none, soundCode("Backspace", @backingInt(Moment.cancel), false));
    // The editor's moments (lift 5, cross 6, drop 7, remove 8) and codes that are no moment.
    for ([_]i32{ 5, 6, 7, 8, 9, -1, 255, std.math.maxInt(i32) }) |code| {
        try testing.expectEqual(code_none, soundCode("Tab", code, false));
    }
    // Every code a voice crosses with is one a key press may ask the player for: no tick.
    for (std.enums.values(Stone)) |stone| {
        for (std.enums.values(Moment)) |moment| {
            for ([_]bool{ false, true }) |latched| {
                switch (sound(stone, moment, latched)) {
                    .voice => |v| try testing.expect(v != .tick_a and v != .tick_b),
                    .none, .tick => {},
                }
            }
        }
    }
}

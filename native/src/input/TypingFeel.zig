//! What the Typing group of Settings › Keyboard shows and answers with (#402, boards SetTyping,
//! SetFeelSpec): which of its controls are dimmed, what it says of a phone or an audio output
//! that keeps the key sounds silent, what the line under the Try your key feel bar says, and whether a
//! change of setting is answered with one tap of the bar's Tab key.
//!
//! Pure, std only, no state. The phone's ringer mode is `AudioManager.getRingerMode()` as the
//! gate of the key sounds reads it (`audio/KeyGate.zig`), and whether the output is too slow is
//! what the stream was judged (`KeyGate.Judging`): the note and the gate judge by the same
//! facts, so the group never says the keys sound while the gate keeps them silent.
const std = @import("std");
const key_gate = @import("../audio/KeyGate.zig");
const key_stroke = @import("KeyStroke.zig");

/// Android's `AudioManager.RINGER_MODE_SILENT`.
pub const ringer_silent: i32 = 0;
/// Android's `AudioManager.RINGER_MODE_VIBRATE`.
pub const ringer_vibrate: i32 = 1;

/// What the group says under Key sounds of what keeps them silent: the phone, or the audio
/// output. Codes cross JNI as these numbers.
pub const Note = enum(u8) {
    /// Nothing: the phone rings on an output fast enough, its mode is not known yet, or Key
    /// sounds is off.
    none = 0,
    /// "Your phone is on vibrate, so keys make no sound."
    vibrate = 1,
    /// "Your phone is muted, so keys make no sound."
    muted = 2,
    /// "Paused: this audio output is too slow."
    paused = 3,
};

/// What the line under the Try your key feel bar says. Codes cross JNI as these numbers.
pub const Hint = enum(u8) {
    /// "Press a key to hear and feel it. Nothing is sent to the terminal."
    press = 0,
    /// "No sound while your phone is on vibrate. Nothing is sent to the terminal."
    vibrate = 1,
    /// "No sound while your phone is muted. Nothing is sent to the terminal."
    muted = 2,
    /// "Haptic feedback and Key sounds are off, so the keys only move."
    only_move = 3,
    /// "No sound while this audio output is too slow. Nothing is sent to the terminal."
    paused = 4,
};

/// The group as it is shown.
pub const Group = struct {
    /// Volume cannot be chosen: there is no key sound to set the loudness of.
    volume_dimmed: bool,
    /// The key feels cannot be chosen, and a line says why: a feel is a sound and a haptic, and
    /// neither is on.
    feel_dimmed: bool,
    note: Note,
    hint: Hint,
};

/// The group with Haptic feedback `haptics`, Key sounds `key_sounds`, the phone's ringer in
/// `ringer_mode`, and the key sounds' stream judged too slow or not (`output_slow`; false with
/// no stream). The Try your key feel bar is never dimmed: with both senses off its keys still move, and
/// the hint says so.
pub fn group(haptics: bool, key_sounds: bool, ringer_mode: i32, output_slow: bool) Group {
    const note = silenced(key_sounds, ringer_mode, output_slow);
    return .{
        .volume_dimmed = !key_sounds,
        .feel_dimmed = !haptics and !key_sounds,
        .note = note,
        .hint = if (!haptics and !key_sounds) .only_move else switch (note) {
            .none => .press,
            .vibrate => .vibrate,
            .muted => .muted,
            .paused => .paused,
        },
    };
}

/// What keeps the key sounds silent, said only while Key sounds is on. A phone on vibrate or
/// muted comes first, and only a mode that was read is spoken of: a mode this does not know
/// says nothing of the phone. Otherwise an output too slow for key sounds pauses them.
fn silenced(key_sounds: bool, ringer_mode: i32, output_slow: bool) Note {
    if (!key_sounds) return .none;
    return switch (ringer_mode) {
        ringer_vibrate => .vibrate,
        ringer_silent => .muted,
        else => if (output_slow) .paused else .none,
    };
}

/// A group as it crosses JNI: `volume_dimmed` in bit 0, `feel_dimmed` in bit 1, the note's code
/// in bits 2-3, the hint's in bits 4-6.
pub fn pack(g: Group) i32 {
    return @as(i32, @intFromBool(g.volume_dimmed)) |
        (@as(i32, @intFromBool(g.feel_dimmed)) << 1) |
        (@as(i32, @intFromEnum(g.note)) << 2) |
        (@as(i32, @intFromEnum(g.hint)) << 4);
}

/// What was changed in the group. Codes cross JNI as these numbers.
pub const Change = enum(u8) {
    /// A key feel was picked, the chosen one again too.
    feel = 0,
    /// A loudness was picked, the chosen one again too.
    volume = 1,
    /// Haptic feedback was switched.
    haptics = 2,
    /// Key sounds was switched.
    key_sounds = 3,
};

/// How long after it went down the Tab key of an answering tap comes back up, in ms (board
/// SetTyping `tapMs`): the press and the release are seen, felt and heard this far apart. It is
/// the quick tap the sound's preview plays (`KeyStroke.tap_ms`), so the three keep one beat.
pub const tap_ms: u16 = key_stroke.tap_ms;

/// Whether `change` is answered with one tap of the Try your key feel bar's Tab key, seen, and felt and
/// heard as far as the senses are on. `on`: what a switch was turned to (a pick passes true).
/// `haptics`, `key_sounds`: the two switches after the change. `tab_held`: a finger holds the
/// bar's Tab key, which then answers for itself.
///
/// A pick answers; a switch answers as it is turned on and says nothing as it is turned off; a
/// pick of a dimmed control (it takes no tap, so this is a screen reader's or a test's) answers
/// nothing.
pub fn tap(change: Change, on: bool, haptics: bool, key_sounds: bool, tab_held: bool) bool {
    if (tab_held) return false;
    return switch (change) {
        .feel => haptics or key_sounds,
        .volume => key_sounds,
        .haptics, .key_sounds => on,
    };
}

/// `group` as it crosses JNI.
pub fn groupCodes(haptics: bool, key_sounds: bool, ringer_mode: i32, output_slow: bool) i32 {
    return pack(group(haptics, key_sounds, ringer_mode, output_slow));
}

/// `tap` from a code as it crosses JNI: an unknown change answers nothing.
pub fn tapCodes(change: i32, on: bool, haptics: bool, key_sounds: bool, tab_held: bool) bool {
    const ch = std.enums.fromInt(Change, change) orelse return false;
    return tap(ch, on, haptics, key_sounds, tab_held);
}

// ---- Tests ----

const testing = std.testing;
const ringer_normal = key_gate.ringer_normal;
const ringer_unknown = key_gate.ringer_unknown;

test "the ringer modes are Android's, and the gate's" {
    try testing.expectEqual(@as(i32, 0), ringer_silent);
    try testing.expectEqual(@as(i32, 1), ringer_vibrate);
    try testing.expectEqual(@as(i32, 2), ringer_normal);
}

test "the board's five states (SetFeelSpec, the states table)" {
    // Both on, the phone rings: everything can be chosen, nothing is said of the phone.
    try testing.expectEqual(Group{ .volume_dimmed = false, .feel_dimmed = false, .note = .none, .hint = .press }, group(true, true, ringer_normal, false));
    // Both on, the phone on vibrate, then muted: the note and the hint say why nothing is heard.
    try testing.expectEqual(Group{ .volume_dimmed = false, .feel_dimmed = false, .note = .vibrate, .hint = .vibrate }, group(true, true, ringer_vibrate, false));
    try testing.expectEqual(Group{ .volume_dimmed = false, .feel_dimmed = false, .note = .muted, .hint = .muted }, group(true, true, ringer_silent, false));
    // Key sounds off: Volume is dimmed, whatever the phone is set to; the feels stay.
    for ([_]i32{ ringer_normal, ringer_vibrate, ringer_silent, ringer_unknown }) |mode| {
        try testing.expectEqual(Group{ .volume_dimmed = true, .feel_dimmed = false, .note = .none, .hint = .press }, group(true, false, mode, false));
    }
    // Haptic feedback off, Key sounds on: nothing is dimmed.
    try testing.expectEqual(Group{ .volume_dimmed = false, .feel_dimmed = false, .note = .none, .hint = .press }, group(false, true, ringer_normal, false));
    // Both off: Volume and the feels are dimmed, and the keys only move.
    for ([_]i32{ ringer_normal, ringer_vibrate, ringer_silent, ringer_unknown }) |mode| {
        try testing.expectEqual(Group{ .volume_dimmed = true, .feel_dimmed = true, .note = .none, .hint = .only_move }, group(false, false, mode, false));
    }
}

test "Volume is dimmed exactly while Key sounds is off; the feels exactly while both are off" {
    for ([_]bool{ false, true }) |haptics| {
        for ([_]bool{ false, true }) |sounds| {
            for ([_]i32{ ringer_silent, ringer_vibrate, ringer_normal, ringer_unknown, 3, -7 }) |mode| {
                const g = group(haptics, sounds, mode, false);
                try testing.expectEqual(!sounds, g.volume_dimmed);
                try testing.expectEqual(!haptics and !sounds, g.feel_dimmed);
            }
        }
    }
}

test "the phone is spoken of only while Key sounds is on, and only of a mode that keeps them silent" {
    // Haptic feedback changes nothing of the note.
    for ([_]bool{ false, true }) |haptics| {
        try testing.expectEqual(Note.vibrate, group(haptics, true, ringer_vibrate, false).note);
        try testing.expectEqual(Note.muted, group(haptics, true, ringer_silent, false).note);
        try testing.expectEqual(Note.none, group(haptics, true, ringer_normal, false).note);
        // Not read yet, or a mode Android adds later: nothing is claimed of the phone.
        try testing.expectEqual(Note.none, group(haptics, true, ringer_unknown, false).note);
        try testing.expectEqual(Note.none, group(haptics, true, 3, false).note);
        try testing.expectEqual(Note.none, group(haptics, true, std.math.minInt(i32), false).note);
        // Key sounds off: the phone's mode is not why the keys are silent.
        try testing.expectEqual(Note.none, group(haptics, false, ringer_vibrate, false).note);
        try testing.expectEqual(Note.none, group(haptics, false, ringer_silent, false).note);
    }
}

test "an output too slow pauses the key sounds: said while Key sounds is on and the phone is not what silences them" {
    for ([_]bool{ false, true }) |haptics| {
        // The phone rings, or its mode is not one that silences: the output is why nothing is heard.
        for ([_]i32{ ringer_normal, ringer_unknown, 3, -7 }) |mode| {
            try testing.expectEqual(Note.paused, group(haptics, true, mode, true).note);
            try testing.expectEqual(Hint.paused, group(haptics, true, mode, true).hint);
        }
        // A silent phone comes first: nothing would be heard on a fast output either.
        try testing.expectEqual(Note.vibrate, group(haptics, true, ringer_vibrate, true).note);
        try testing.expectEqual(Hint.vibrate, group(haptics, true, ringer_vibrate, true).hint);
        try testing.expectEqual(Note.muted, group(haptics, true, ringer_silent, true).note);
        try testing.expectEqual(Hint.muted, group(haptics, true, ringer_silent, true).hint);
        // Key sounds off: no sound is paused.
        for ([_]i32{ ringer_silent, ringer_vibrate, ringer_normal, ringer_unknown }) |mode| {
            try testing.expectEqual(Note.none, group(haptics, false, mode, true).note);
        }
    }
    try testing.expectEqual(Hint.press, group(true, false, ringer_normal, true).hint);
    try testing.expectEqual(Hint.only_move, group(false, false, ringer_normal, true).hint);
    // What is dimmed does not follow the output.
    for ([_]bool{ false, true }) |haptics| {
        for ([_]bool{ false, true }) |sounds| {
            const fast = group(haptics, sounds, ringer_normal, false);
            const slow = group(haptics, sounds, ringer_normal, true);
            try testing.expectEqual(fast.volume_dimmed, slow.volume_dimmed);
            try testing.expectEqual(fast.feel_dimmed, slow.feel_dimmed);
        }
    }
}

test "the hint follows the note, unless neither sense is on" {
    // With the sound alone on, a silent phone leaves nothing to hear: the hint says so.
    try testing.expectEqual(Hint.vibrate, group(false, true, ringer_vibrate, false).hint);
    try testing.expectEqual(Hint.muted, group(false, true, ringer_silent, false).hint);
    try testing.expectEqual(Hint.press, group(false, true, ringer_unknown, false).hint);
    // With the haptics alone on, the phone's mode is not spoken of.
    try testing.expectEqual(Hint.press, group(true, false, ringer_silent, false).hint);
    try testing.expectEqual(Hint.only_move, group(false, false, ringer_silent, false).hint);
}

test "the note and the hint of every state" {
    const modes = [_]i32{ ringer_silent, ringer_vibrate, ringer_normal, ringer_unknown, 3, -7 };
    // By (haptics, key sounds), then by the ringer mode in the order of `modes`.
    const Want = struct { haptics: bool, sounds: bool, notes: [modes.len]Note, hints: [modes.len]Hint };
    const table = [_]Want{
        .{ .haptics = true, .sounds = true, .notes = .{ .muted, .vibrate, .none, .none, .none, .none }, .hints = .{ .muted, .vibrate, .press, .press, .press, .press } },
        .{ .haptics = false, .sounds = true, .notes = .{ .muted, .vibrate, .none, .none, .none, .none }, .hints = .{ .muted, .vibrate, .press, .press, .press, .press } },
        .{ .haptics = true, .sounds = false, .notes = @splat(.none), .hints = @splat(.press) },
        .{ .haptics = false, .sounds = false, .notes = @splat(.none), .hints = @splat(.only_move) },
    };
    for (table) |want| {
        for (modes, 0..) |mode, i| {
            const g = group(want.haptics, want.sounds, mode, false);
            try testing.expectEqual(want.notes[i], g.note);
            try testing.expectEqual(want.hints[i], g.hint);
        }
    }
}

test "a group crosses JNI in seven bits" {
    try testing.expectEqual(@as(i32, 0), pack(.{ .volume_dimmed = false, .feel_dimmed = false, .note = .none, .hint = .press }));
    try testing.expectEqual(@as(i32, 0b01), pack(.{ .volume_dimmed = true, .feel_dimmed = false, .note = .none, .hint = .press }));
    try testing.expectEqual(@as(i32, 0b10), pack(.{ .volume_dimmed = false, .feel_dimmed = true, .note = .none, .hint = .press }));
    try testing.expectEqual(@as(i32, 0b0100), pack(.{ .volume_dimmed = false, .feel_dimmed = false, .note = .vibrate, .hint = .press }));
    try testing.expectEqual(@as(i32, 0b1000), pack(.{ .volume_dimmed = false, .feel_dimmed = false, .note = .muted, .hint = .press }));
    try testing.expectEqual(@as(i32, 0b01_0000), pack(.{ .volume_dimmed = false, .feel_dimmed = false, .note = .none, .hint = .vibrate }));
    try testing.expectEqual(@as(i32, 0b10_0000), pack(.{ .volume_dimmed = false, .feel_dimmed = false, .note = .none, .hint = .muted }));
    try testing.expectEqual(@as(i32, 0b11_0011), pack(.{ .volume_dimmed = true, .feel_dimmed = true, .note = .none, .hint = .only_move }));
    try testing.expectEqual(@as(i32, 0b1100), pack(.{ .volume_dimmed = false, .feel_dimmed = false, .note = .paused, .hint = .press }));
    try testing.expectEqual(@as(i32, 0b100_0000), pack(.{ .volume_dimmed = false, .feel_dimmed = false, .note = .none, .hint = .paused }));
    // No two groups share a packing: every note with every hint and both flags.
    var seen: [128]bool = @splat(false);
    for (std.enums.values(Note)) |note| {
        for (std.enums.values(Hint)) |hint| {
            for ([_]bool{ false, true }) |volume| {
                for ([_]bool{ false, true }) |feel| {
                    const code: usize = @intCast(pack(.{ .volume_dimmed = volume, .feel_dimmed = feel, .note = note, .hint = hint }));
                    try testing.expect(!seen[code]);
                    seen[code] = true;
                }
            }
        }
    }
    try testing.expectEqual(@as(i32, 0b10_1000), groupCodes(true, true, ringer_silent, false));
    try testing.expectEqual(@as(i32, 0b100_1100), groupCodes(true, true, ringer_normal, true));
    try testing.expectEqual(@as(i32, 0b01_0100), groupCodes(false, true, ringer_vibrate, false));
    try testing.expectEqual(@as(i32, 0b11_0011), groupCodes(false, false, ringer_vibrate, false));
}

test "a pick answers with a tap; a switch answers as it is turned on, and not as it is turned off" {
    // A feel or a loudness picked, the chosen one again too (`on` says nothing of a pick).
    try testing.expect(tap(.feel, true, true, true, false));
    try testing.expect(tap(.feel, false, true, true, false));
    try testing.expect(tap(.volume, true, true, true, false));
    // A feel is a haptic too: it answers with the sound off, and with the haptics off.
    try testing.expect(tap(.feel, true, true, false, false));
    try testing.expect(tap(.feel, true, false, true, false));
    // A loudness answers with the haptics off: the tap is heard.
    try testing.expect(tap(.volume, true, false, true, false));
    // A switch turned on: with the other one on or off (every sense that is on answers).
    try testing.expect(tap(.haptics, true, true, true, false));
    try testing.expect(tap(.haptics, true, true, false, false));
    try testing.expect(tap(.key_sounds, true, true, true, false));
    try testing.expect(tap(.key_sounds, true, false, true, false));
    // A switch turned off: nothing, whatever is left on.
    try testing.expect(!tap(.haptics, false, false, true, false));
    try testing.expect(!tap(.haptics, false, false, false, false));
    try testing.expect(!tap(.key_sounds, false, true, false, false));
    try testing.expect(!tap(.key_sounds, false, false, false, false));
}

test "a pick of a dimmed control answers nothing" {
    // Volume while Key sounds is off.
    try testing.expect(!tap(.volume, true, true, false, false));
    try testing.expect(!tap(.volume, true, false, false, false));
    // A feel while both are off.
    try testing.expect(!tap(.feel, true, false, false, false));
    // It agrees with what the group dims, in every state.
    for ([_]bool{ false, true }) |haptics| {
        for ([_]bool{ false, true }) |sounds| {
            const g = group(haptics, sounds, ringer_normal, false);
            try testing.expectEqual(!g.volume_dimmed, tap(.volume, true, haptics, sounds, false));
            try testing.expectEqual(!g.feel_dimmed, tap(.feel, true, haptics, sounds, false));
        }
    }
}

test "a finger on the Tab key answers for itself: no tap is added to it" {
    for (std.enums.values(Change)) |change| {
        try testing.expect(!tap(change, true, true, true, true));
    }
}

test "codes: an unknown change answers nothing" {
    try testing.expect(tapCodes(0, true, true, true, false));
    try testing.expect(tapCodes(1, true, true, true, false));
    try testing.expect(tapCodes(2, true, true, true, false));
    try testing.expect(tapCodes(3, true, true, true, false));
    try testing.expect(!tapCodes(2, false, true, true, false));
    try testing.expect(!tapCodes(4, true, true, true, false));
    try testing.expect(!tapCodes(-1, true, true, true, false));
    // The codes are the enum's, in the order Kotlin lists them.
    try testing.expectEqual(@as(u8, 0), @intFromEnum(Change.feel));
    try testing.expectEqual(@as(u8, 1), @intFromEnum(Change.volume));
    try testing.expectEqual(@as(u8, 2), @intFromEnum(Change.haptics));
    try testing.expectEqual(@as(u8, 3), @intFromEnum(Change.key_sounds));
}

test "the answering tap comes back up 110 ms after it went down (board SetTyping tapMs), the sound's own quick tap" {
    try testing.expectEqual(@as(u16, 110), tap_ms);
    try testing.expectEqual(key_stroke.tap_ms, tap_ms);
}

//! Input for a block of another creator drawn as a terminal (#1220), as its `block.event` takes
//! it: an Android key event named the way `client.key` names keys, and typed text split into the
//! runs it pastes and the keys it presses. Such a block reads no bytes encoded for a terminal,
//! so none are made here. Pure: no I/O.

const std = @import("std");
const protocol = @import("protocol.zig");
const Keys = @import("pane").Keys;

// android.view.KeyEvent meta state bits.
const meta_shift: i32 = 0x1;
const meta_alt: i32 = 0x2;
const meta_alt_right: i32 = 0x20;
const meta_shift_right: i32 = 0x80;
const meta_ctrl: i32 = 0x1000;
const meta_ctrl_right: i32 = 0x4000;
const meta_meta: i32 = 0x10000;
const meta_meta_right: i32 = 0x40000;
const meta_caps_lock: i32 = 0x100000;
const meta_num_lock: i32 = 0x200000;

/// android.view.KeyCharacterMap.COMBINING_ACCENT: `unicode` of a dead key.
const combining_accent: u32 = 0x8000_0000;

/// The modifier names in the order `client.key` joins them, with the Android meta bit of each.
const mod_names = [_]struct { i32, []const u8 }{
    .{ meta_shift, "shift" },
    .{ meta_ctrl, "ctrl" },
    .{ meta_alt, "alt" },
    .{ meta_meta, "super" },
    .{ meta_caps_lock, "caps_lock" },
    .{ meta_num_lock, "num_lock" },
    .{ meta_shift_right, "shift_side" },
    .{ meta_ctrl_right, "ctrl_side" },
    .{ meta_alt_right, "alt_side" },
    .{ meta_meta_right, "super_side" },
};

/// The longest `mods`: every name, joined.
pub const max_mods = blk: {
    var n: usize = mod_names.len - 1;
    for (mod_names) |m| n += m[1].len;
    break :blk n;
};

/// What `client.key` calls the modifiers of Android's `meta` state, joined with `+`; "" for
/// none. A lock named means the lock is on; a `_side` name, that the right-hand key of the pair
/// is held. The result lives in `buf`.
pub fn mods(buf: *[max_mods]u8, meta: i32) []const u8 {
    var n: usize = 0;
    for (mod_names) |m| {
        if (meta & m[0] == 0) continue;
        if (n > 0) {
            buf[n] = '+';
            n += 1;
        }
        @memcpy(buf[n..][0..m[1].len], m[1]);
        n += m[1].len;
    }
    return buf[0..n];
}

/// The physical key of Android key code `code`, named after its W3C KeyboardEvent code in
/// snake_case as `client.key` takes it, with what a US layout types on it without shift (0 for
/// none). A key `client.key` has no name for is `unidentified`.
pub fn physical(code: i32) struct { name: []const u8, unshifted: u21 } {
    if (code >= 29 and code <= 54) {
        const i: usize = @intCast(code - 29);
        return .{ .name = letter_keys[i], .unshifted = @intCast('a' + i) };
    }
    if (code >= 7 and code <= 16) {
        const i: usize = @intCast(code - 7);
        return .{ .name = digit_keys[i], .unshifted = @intCast('0' + i) };
    }
    if (code >= 131 and code <= 142) return .{ .name = function_keys[@intCast(code - 131)], .unshifted = 0 };
    if (code >= 144 and code <= 153) return .{ .name = numpad_keys[@intCast(code - 144)], .unshifted = 0 };
    return switch (code) {
        19 => .{ .name = "arrow_up", .unshifted = 0 },
        20 => .{ .name = "arrow_down", .unshifted = 0 },
        21 => .{ .name = "arrow_left", .unshifted = 0 },
        22 => .{ .name = "arrow_right", .unshifted = 0 },
        24 => .{ .name = "audio_volume_up", .unshifted = 0 },
        25 => .{ .name = "audio_volume_down", .unshifted = 0 },
        26 => .{ .name = "power", .unshifted = 0 },
        55 => .{ .name = "comma", .unshifted = ',' },
        56 => .{ .name = "period", .unshifted = '.' },
        57 => .{ .name = "alt_left", .unshifted = 0 },
        58 => .{ .name = "alt_right", .unshifted = 0 },
        59 => .{ .name = "shift_left", .unshifted = 0 },
        60 => .{ .name = "shift_right", .unshifted = 0 },
        61 => .{ .name = "tab", .unshifted = 0 },
        62 => .{ .name = "space", .unshifted = ' ' },
        65 => .{ .name = "launch_mail", .unshifted = 0 },
        66 => .{ .name = "enter", .unshifted = 0 },
        67 => .{ .name = "backspace", .unshifted = 0 },
        68 => .{ .name = "backquote", .unshifted = '`' },
        69 => .{ .name = "minus", .unshifted = '-' },
        70 => .{ .name = "equal", .unshifted = '=' },
        71 => .{ .name = "bracket_left", .unshifted = '[' },
        72 => .{ .name = "bracket_right", .unshifted = ']' },
        73 => .{ .name = "backslash", .unshifted = '\\' },
        74 => .{ .name = "semicolon", .unshifted = ';' },
        75 => .{ .name = "quote", .unshifted = '\'' },
        76 => .{ .name = "slash", .unshifted = '/' },
        82 => .{ .name = "context_menu", .unshifted = 0 },
        84 => .{ .name = "browser_search", .unshifted = 0 },
        85 => .{ .name = "media_play_pause", .unshifted = 0 },
        86 => .{ .name = "media_stop", .unshifted = 0 },
        87 => .{ .name = "media_track_next", .unshifted = 0 },
        88 => .{ .name = "media_track_previous", .unshifted = 0 },
        92 => .{ .name = "page_up", .unshifted = 0 },
        93 => .{ .name = "page_down", .unshifted = 0 },
        111 => .{ .name = "escape", .unshifted = 0 },
        112 => .{ .name = "delete", .unshifted = 0 },
        113 => .{ .name = "control_left", .unshifted = 0 },
        114 => .{ .name = "control_right", .unshifted = 0 },
        115 => .{ .name = "caps_lock", .unshifted = 0 },
        116 => .{ .name = "scroll_lock", .unshifted = 0 },
        117 => .{ .name = "meta_left", .unshifted = 0 },
        118 => .{ .name = "meta_right", .unshifted = 0 },
        119 => .{ .name = "fn", .unshifted = 0 },
        120 => .{ .name = "print_screen", .unshifted = 0 },
        121 => .{ .name = "pause", .unshifted = 0 },
        122 => .{ .name = "home", .unshifted = 0 },
        123 => .{ .name = "end", .unshifted = 0 },
        124 => .{ .name = "insert", .unshifted = 0 },
        125 => .{ .name = "browser_forward", .unshifted = 0 },
        129 => .{ .name = "eject", .unshifted = 0 },
        143 => .{ .name = "num_lock", .unshifted = 0 },
        154 => .{ .name = "numpad_divide", .unshifted = 0 },
        155 => .{ .name = "numpad_multiply", .unshifted = 0 },
        156 => .{ .name = "numpad_subtract", .unshifted = 0 },
        157 => .{ .name = "numpad_add", .unshifted = 0 },
        158 => .{ .name = "numpad_decimal", .unshifted = 0 },
        159 => .{ .name = "numpad_comma", .unshifted = 0 },
        160 => .{ .name = "numpad_enter", .unshifted = 0 },
        161 => .{ .name = "numpad_equal", .unshifted = 0 },
        162 => .{ .name = "numpad_paren_left", .unshifted = 0 },
        163 => .{ .name = "numpad_paren_right", .unshifted = 0 },
        164 => .{ .name = "audio_volume_mute", .unshifted = 0 },
        174 => .{ .name = "browser_favorites", .unshifted = 0 },
        210 => .{ .name = "launch_app_2", .unshifted = 0 },
        213 => .{ .name = "non_convert", .unshifted = 0 },
        214 => .{ .name = "convert", .unshifted = 0 },
        215 => .{ .name = "kana_mode", .unshifted = 0 },
        216 => .{ .name = "intl_yen", .unshifted = 0 },
        217 => .{ .name = "intl_ro", .unshifted = 0 },
        223 => .{ .name = "sleep", .unshifted = 0 },
        224 => .{ .name = "wake_up", .unshifted = 0 },
        259 => .{ .name = "help", .unshifted = 0 },
        277 => .{ .name = "cut", .unshifted = 0 },
        278 => .{ .name = "copy", .unshifted = 0 },
        279 => .{ .name = "paste", .unshifted = 0 },
        285 => .{ .name = "browser_refresh", .unshifted = 0 },
        else => .{ .name = "unidentified", .unshifted = 0 },
    };
}

const letter_keys = blk: {
    var names: [26][]const u8 = undefined;
    for (&names, 0..) |*name, i| name.* = std.fmt.comptimePrint("key_{c}", .{@as(u8, 'a' + i)});
    break :blk names;
};
const digit_keys = blk: {
    var names: [10][]const u8 = undefined;
    for (&names, 0..) |*name, i| name.* = std.fmt.comptimePrint("digit_{d}", .{i});
    break :blk names;
};
const numpad_keys = blk: {
    var names: [10][]const u8 = undefined;
    for (&names, 0..) |*name, i| name.* = std.fmt.comptimePrint("numpad_{d}", .{i});
    break :blk names;
};
const function_keys = blk: {
    var names: [12][]const u8 = undefined;
    for (&names, 0..) |*name, i| name.* = std.fmt.comptimePrint("f{d}", .{i + 1});
    break :blk names;
};

/// The memory a key's `mods` and `text` live in.
pub const Scratch = struct {
    mods: [max_mods]u8 = undefined,
    text: [4]u8 = undefined,
};

/// What `action` (Android's: 0 down, 1 up, 2 repeat) is to `client.key`; null for another.
pub fn action(android: u8) ?[]const u8 {
    return switch (android) {
        0 => "press",
        1 => "release",
        2 => "repeat",
        else => null,
    };
}

/// The `client.key` fields of an Android key event: `code` and `meta` as the key event has them,
/// `unicode` what it types (`KeyEvent.getUnicodeChar`), `act` from `action`. A character typed
/// without a key (`code` 0) and with a modifier names the key that types it, as a terminal's does
/// (#1326). A release types no text. A dead key types none either: it starts a composition, with
/// the letter it makes to come.
pub fn key(scratch: *Scratch, code: i32, meta: i32, unicode: u32, act: []const u8) protocol.BlockKey {
    const char = Keys.typedChar(code, meta, unicode);
    const chord: Keys.Chord = (if (code == 0) Keys.chordOf(char, meta) else null) orelse
        .{ .code = code, .unshifted = physical(code).unshifted, .meta = meta };
    const held = mods(&scratch.mods, chord.meta);
    const dead = unicode & combining_accent != 0;
    const types = !dead and !std.mem.eql(u8, act, "release");
    const text: []const u8 = if (types) typed(&scratch.text, char) else "";
    return .{
        .key = physical(chord.code).name,
        .mods = held,
        .consumed_mods = if (text.len > 0) consumed(chord.meta, unicode) else "",
        .text = text,
        .unshifted_codepoint = @intCast(chord.unshifted),
        .composing = dead,
        .action = act,
    };
}

/// The modifiers of `meta` the layout used for the character `unicode`, as the terminal's own key
/// encoding counts them: Shift, and right Alt that typed it (#1327).
fn consumed(meta: i32, unicode: u32) []const u8 {
    const shift = meta & meta_shift != 0;
    if (Keys.altGrTyped(meta, unicode)) return if (shift) "shift+alt" else "alt";
    return if (shift) "shift" else "";
}

/// `unicode` as UTF-8 in `buf`, when it is a character a key types; "" for a control character,
/// a surrogate or no character.
fn typed(buf: *[4]u8, unicode: u32) []const u8 {
    if (unicode < 0x20 or unicode == 0x7f or (unicode >= 0x80 and unicode < 0xa0) or unicode > 0x10FFFF) return "";
    const cp: u21 = @intCast(unicode);
    const n = std.unicode.utf8Encode(cp, buf) catch return "";
    return buf[0..n];
}

/// A key typed text stands for (`client.key` names, `+` joined): `mods` make it, and where it types
/// `text`, the layout used them for that.
pub const Named = struct { key: []const u8, mods: []const u8 = "", unshifted: u21 = 0, text: []const u8 = "" };

/// One part of typed text: a run that goes as a paste, or a key it presses.
pub const Step = union(enum) { text: []const u8, key: Named };

/// How the characters `run` go. One alone is the key that types it: a block reads its shortcuts from
/// keys, and takes a paste only while a text field of its own is open (#1384). More of them, and one
/// that an input method composes, are text.
fn runStep(run: []const u8) Step {
    const len = std.unicode.utf8ByteSequenceLength(run[0]) catch return .{ .text = run };
    if (len != run.len) return .{ .text = run };
    const chord = Keys.typedBy(std.unicode.utf8Decode(run) catch return .{ .text = run }) orelse return .{ .text = run };
    return .{ .key = .{
        .key = physical(chord.code).name,
        .mods = if (chord.meta & meta_shift != 0) "shift" else "",
        .unshifted = @intCast(chord.unshifted),
        .text = run,
    } };
}

/// Whether `text` can be typed into such a block (`Typed`): it holds no terminal sequence (ESC
/// with more after it) and no control character a key does not type.
pub fn typable(text: []const u8) bool {
    for (text, 0..) |byte, i| switch (byte) {
        0x1b => if (text.len > 1) return false,
        0x00, 0x1c...0x1f => return false,
        // U+0080 to U+009F, the C1 control characters, in UTF-8.
        0xc2 => if (i + 1 < text.len and text[i + 1] >= 0x80 and text[i + 1] <= 0x9f) return false,
        else => {},
    };
    return true;
}

/// Typed text, in order: each run of characters as one paste, a character alone as its key
/// (`runStep`), and each control character as the key that types it: Return for CR, LF or CR LF, Tab,
/// Backspace for DEL and BS, Escape for a lone ESC, and Ctrl with its letter for the others. Read only
/// text that is `typable`: any other control character is passed over.
pub const Typed = struct {
    text: []const u8,
    at: usize = 0,

    pub fn next(it: *Typed) ?Step {
        while (it.at < it.text.len) {
            const start = it.at;
            while (it.at < it.text.len and !control(it.text[it.at])) it.at += 1;
            if (it.at > start) return runStep(it.text[start..it.at]);
            const byte = it.text[it.at];
            it.at += 1;
            switch (byte) {
                '\r' => {
                    if (it.at < it.text.len and it.text[it.at] == '\n') it.at += 1;
                    return .{ .key = .{ .key = "enter" } };
                },
                '\n' => return .{ .key = .{ .key = "enter" } },
                '\t' => return .{ .key = .{ .key = "tab" } },
                0x08, 0x7f => return .{ .key = .{ .key = "backspace" } },
                0x1b => return .{ .key = .{ .key = "escape" } },
                0x01...0x07, 0x0b, 0x0c, 0x0e...0x1a => return .{ .key = .{
                    .key = letter_keys[byte - 1],
                    .mods = "ctrl",
                    .unshifted = @as(u21, 'a') + (byte - 1),
                } },
                else => {},
            }
        }
        return null;
    }

    fn control(byte: u8) bool {
        return byte < 0x20 or byte == 0x7f;
    }
};

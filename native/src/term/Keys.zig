//! Android KeyEvent → libghostty-vt key event mapping.
const c = @import("c");

/// android.view.KeyEvent meta state bits.
pub const META_SHIFT_ON: i32 = 0x1;
pub const META_ALT_ON: i32 = 0x2;
pub const META_CTRL_ON: i32 = 0x1000;
pub const META_META_ON: i32 = 0x10000;
pub const META_CAPS_LOCK_ON: i32 = 0x100000;
pub const META_NUM_LOCK_ON: i32 = 0x200000;

/// android.view.KeyCharacterMap.COMBINING_ACCENT and COMBINING_ACCENT_MASK.
/// Android declares no KEYCODE_DEAD_*; a dead key on a hardware keyboard
/// delivers its physical key code and sets COMBINING_ACCENT on the value
/// returned by KeyEvent.getUnicodeChar(meta), with the low 31 bits carrying
/// the spacing accent from AOSP KeyCharacterMap.sCombiningToAccent (#910).
pub const COMBINING_ACCENT: u32 = 0x8000_0000;
pub const COMBINING_ACCENT_MASK: u32 = 0x7FFF_FFFF;

/// android.view.KeyEvent key codes used here.
pub const KEYCODE_0: i32 = 7;
pub const KEYCODE_9: i32 = 16;
pub const KEYCODE_DPAD_UP: i32 = 19;
pub const KEYCODE_DPAD_DOWN: i32 = 20;
pub const KEYCODE_DPAD_LEFT: i32 = 21;
pub const KEYCODE_DPAD_RIGHT: i32 = 22;
pub const KEYCODE_A: i32 = 29;
pub const KEYCODE_Z: i32 = 54;
pub const KEYCODE_COMMA: i32 = 55;
pub const KEYCODE_PERIOD: i32 = 56;
pub const KEYCODE_TAB: i32 = 61;
pub const KEYCODE_SPACE: i32 = 62;
pub const KEYCODE_ENTER: i32 = 66;
pub const KEYCODE_DEL: i32 = 67;
pub const KEYCODE_GRAVE: i32 = 68;
pub const KEYCODE_MINUS: i32 = 69;
pub const KEYCODE_EQUALS: i32 = 70;
pub const KEYCODE_LEFT_BRACKET: i32 = 71;
pub const KEYCODE_RIGHT_BRACKET: i32 = 72;
pub const KEYCODE_BACKSLASH: i32 = 73;
pub const KEYCODE_SEMICOLON: i32 = 74;
pub const KEYCODE_APOSTROPHE: i32 = 75;
pub const KEYCODE_SLASH: i32 = 76;
pub const KEYCODE_PAGE_UP: i32 = 92;
pub const KEYCODE_PAGE_DOWN: i32 = 93;
pub const KEYCODE_ESCAPE: i32 = 111;
pub const KEYCODE_FORWARD_DEL: i32 = 112;
pub const KEYCODE_BREAK: i32 = 121;
pub const KEYCODE_MOVE_HOME: i32 = 122;
pub const KEYCODE_MOVE_END: i32 = 123;
pub const KEYCODE_INSERT: i32 = 124;
pub const KEYCODE_F1: i32 = 131;
pub const KEYCODE_F12: i32 = 142;
pub const KEYCODE_NUMPAD_ENTER: i32 = 160;

pub const Mapped = struct {
    key: c.GhosttyKey,
    /// Unshifted US-layout code point for printable keys, 0 otherwise.
    unshifted: u32 = 0,
};

pub fn mapKey(code: i32) Mapped {
    if (code >= KEYCODE_A and code <= KEYCODE_Z) {
        const i: u32 = @intCast(code - KEYCODE_A);
        return .{ .key = @intCast(c.GHOSTTY_KEY_A + @as(c_int, @intCast(i))), .unshifted = 'a' + i };
    }
    if (code >= KEYCODE_0 and code <= KEYCODE_9) {
        const i: u32 = @intCast(code - KEYCODE_0);
        return .{ .key = @intCast(c.GHOSTTY_KEY_DIGIT_0 + @as(c_int, @intCast(i))), .unshifted = '0' + i };
    }
    if (code >= KEYCODE_F1 and code <= KEYCODE_F12)
        return .{ .key = @intCast(c.GHOSTTY_KEY_F1 + (code - KEYCODE_F1)) };
    const k: c_int, const u: u32 = switch (code) {
        KEYCODE_DPAD_UP => .{ c.GHOSTTY_KEY_ARROW_UP, 0 },
        KEYCODE_DPAD_DOWN => .{ c.GHOSTTY_KEY_ARROW_DOWN, 0 },
        KEYCODE_DPAD_LEFT => .{ c.GHOSTTY_KEY_ARROW_LEFT, 0 },
        KEYCODE_DPAD_RIGHT => .{ c.GHOSTTY_KEY_ARROW_RIGHT, 0 },
        KEYCODE_COMMA => .{ c.GHOSTTY_KEY_COMMA, ',' },
        KEYCODE_PERIOD => .{ c.GHOSTTY_KEY_PERIOD, '.' },
        KEYCODE_TAB => .{ c.GHOSTTY_KEY_TAB, 0 },
        KEYCODE_SPACE => .{ c.GHOSTTY_KEY_SPACE, ' ' },
        KEYCODE_ENTER, KEYCODE_NUMPAD_ENTER => .{ c.GHOSTTY_KEY_ENTER, 0 },
        KEYCODE_DEL => .{ c.GHOSTTY_KEY_BACKSPACE, 0 },
        KEYCODE_GRAVE => .{ c.GHOSTTY_KEY_BACKQUOTE, '`' },
        KEYCODE_MINUS => .{ c.GHOSTTY_KEY_MINUS, '-' },
        KEYCODE_EQUALS => .{ c.GHOSTTY_KEY_EQUAL, '=' },
        KEYCODE_LEFT_BRACKET => .{ c.GHOSTTY_KEY_BRACKET_LEFT, '[' },
        KEYCODE_RIGHT_BRACKET => .{ c.GHOSTTY_KEY_BRACKET_RIGHT, ']' },
        KEYCODE_BACKSLASH => .{ c.GHOSTTY_KEY_BACKSLASH, '\\' },
        KEYCODE_SEMICOLON => .{ c.GHOSTTY_KEY_SEMICOLON, ';' },
        KEYCODE_APOSTROPHE => .{ c.GHOSTTY_KEY_QUOTE, '\'' },
        KEYCODE_SLASH => .{ c.GHOSTTY_KEY_SLASH, '/' },
        KEYCODE_PAGE_UP => .{ c.GHOSTTY_KEY_PAGE_UP, 0 },
        KEYCODE_PAGE_DOWN => .{ c.GHOSTTY_KEY_PAGE_DOWN, 0 },
        KEYCODE_ESCAPE => .{ c.GHOSTTY_KEY_ESCAPE, 0 },
        KEYCODE_FORWARD_DEL => .{ c.GHOSTTY_KEY_DELETE, 0 },
        KEYCODE_BREAK => .{ c.GHOSTTY_KEY_PAUSE, 0 },
        KEYCODE_MOVE_HOME => .{ c.GHOSTTY_KEY_HOME, 0 },
        KEYCODE_MOVE_END => .{ c.GHOSTTY_KEY_END, 0 },
        KEYCODE_INSERT => .{ c.GHOSTTY_KEY_INSERT, 0 },
        else => .{ c.GHOSTTY_KEY_UNIDENTIFIED, 0 },
    };
    return .{ .key = @intCast(k), .unshifted = u };
}

pub fn mapMods(meta: i32) c.GhosttyMods {
    var m: c_int = 0;
    if (meta & META_SHIFT_ON != 0) m |= c.GHOSTTY_MODS_SHIFT;
    if (meta & META_CTRL_ON != 0) m |= c.GHOSTTY_MODS_CTRL;
    if (meta & META_ALT_ON != 0) m |= c.GHOSTTY_MODS_ALT;
    if (meta & META_META_ON != 0) m |= c.GHOSTTY_MODS_SUPER;
    if (meta & META_CAPS_LOCK_ON != 0) m |= c.GHOSTTY_MODS_CAPS_LOCK;
    if (meta & META_NUM_LOCK_ON != 0) m |= c.GHOSTTY_MODS_NUM_LOCK;
    return @intCast(m);
}

pub fn mapAction(action: u8) c.GhosttyKeyAction {
    return @intCast(switch (action) {
        1 => c.GHOSTTY_KEY_ACTION_RELEASE,
        2 => c.GHOSTTY_KEY_ACTION_REPEAT,
        else => c.GHOSTTY_KEY_ACTION_PRESS,
    });
}

/// The Unicode combining diacritical mark (U+0300–U+036F) for an Android dead
/// key's `unicode` value, or null when `unicode` is not a dead accent (#910).
///
/// AOSP KeyCharacterMap.get() remaps 28 combining marks through
/// sCombiningToAccent and ORs COMBINING_ACCENT (0x80000000); this reverses
/// that table (matching KeyCharacterMap.sAccentToCombining) and also accepts
/// a raw combining diacritic in U+0300–U+036F from a layout outside AOSP's
/// remap table.
pub fn deadCombining(unicode: u32) ?u21 {
    if (unicode & COMBINING_ACCENT != 0) {
        const accent = unicode & COMBINING_ACCENT_MASK;
        return switch (accent) {
            0x02CB, '`' => 0x0300, // combining grave accent
            0x00B4, '\'' => 0x0301, // combining acute accent
            0x02C6, '^' => 0x0302, // combining circumflex accent
            0x02DC, '~' => 0x0303, // combining tilde
            0x00AF => 0x0304, // combining macron
            0x02D8 => 0x0306, // combining breve
            0x02D9 => 0x0307, // combining dot above
            0x00A8, '"' => 0x0308, // combining diaeresis
            0x02C0 => 0x0309, // combining hook above
            0x02DA => 0x030A, // combining ring above
            0x02DD => 0x030B, // combining double acute accent
            0x02C7 => 0x030C, // combining caron
            0x02BB => 0x0312, // combining turned comma above
            0x1FBD => 0x0313, // combining comma above
            0x02BD => 0x0314, // combining reversed comma above
            0x02BC => 0x0315, // combining comma above right
            '.' => 0x0323, // combining dot below
            0x00B8 => 0x0327, // combining cedilla
            0x02DB => 0x0328, // combining ogonek
            0x02CC => 0x0329, // combining vertical line below
            0x02CD => 0x0331, // combining macron below
            '-' => 0x0335, // combining short stroke overlay
            else => if (accent >= 0x20 and accent != 0x7f and accent <= 0x10FFFF and (accent < 0xD800 or accent > 0xDFFF))
                @intCast(accent)
            else
                null,
        };
    }
    if (unicode >= 0x0300 and unicode <= 0x036F) return @intCast(unicode);
    return null;
}

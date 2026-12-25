//! Android KeyEvent → libghostty-vt key event mapping.
const std = @import("std");
const c = @import("c");

/// android.view.KeyEvent meta state bits.
pub const META_SHIFT_ON: i32 = 0x1;
pub const META_ALT_ON: i32 = 0x2;
/// The side of a held Alt, set beside META_ALT_ON.
pub const META_ALT_LEFT_ON: i32 = 0x10;
pub const META_ALT_RIGHT_ON: i32 = 0x20;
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

/// Whether right Alt typed the character `unicode`, as AltGr does: it is then no Alt to the program (#1327).
/// Android gives a character with right Alt held only when the keyboard's layout names one for it (AOSP
/// KeyCharacterMap::matchesMetaState). The English (US) layout names none, so its right Alt comes with 0 and
/// stays Alt. Android's default map, used while no layout is picked, names ç, ß and dead accents for either Alt.
/// Left Alt always stays Alt, beside right Alt too. A dead key types no character: its Alt is told, for a program
/// to tell it from a typed accent.
pub fn altGrTyped(meta: i32, unicode: u32) bool {
    return unicode != 0 and unicode & COMBINING_ACCENT == 0 and meta & (META_ALT_LEFT_ON | META_ALT_RIGHT_ON) == META_ALT_RIGHT_ON;
}

/// The character of a key event that counts. `unicode` is what the key types with the modifiers held, `plain` what it
/// types with Ctrl, Alt and Meta let go, 0 for a character that came without a key event. Left Alt alone chooses
/// none (#1344): it is a modifier to the program, and Android's default map, used while no layout is picked, names ç,
/// ß and dead accents for either Alt. The key then goes as on the English (US) layout, which names none for Alt.
pub fn eventChar(meta: i32, unicode: u32, plain: u32) u32 {
    const left_alt = meta & (META_ALT_ON | META_ALT_RIGHT_ON) == META_ALT_ON;
    return if (left_alt and plain != 0) 0 else unicode;
}

/// The character of a Ctrl chord for which Ghostty's encoder has no byte that a program without Kitty's protocol
/// reads: it writes nothing when Android gives no character because of Ctrl, and `CSI u` when the key bar gives one
/// (#1339). Null for any other key, which goes as the encoder has it. `char` is `typedChar`'s, `plain` as in
/// `eventChar`: the layout's own character counts before the one of a US keyboard, unless it is no ASCII one, as ü
/// on the German [ key. With Alt the encoder writes ESC and the key, so only [, I and M need this there.
pub fn ctrlChar(code: i32, meta: i32, char: u32, plain: u32) ?u8 {
    if (meta & META_CTRL_ON == 0 or meta & META_META_ON != 0) return null;
    const shift = meta & META_SHIFT_ON != 0;
    const typed = if (char < 0x20) typed: {
        if (shift and plain != 0 and appChord(code)) return null;
        const us = usChar(code, shift) orelse return null;
        // The encoder has the byte of the other keys, by the US key, and only without Shift.
        if (!shift and std.mem.indexOfScalar(u8, "`-=[;',.im", us) == null) return null;
        const own = ascii(plain) orelse break :typed us;
        // A letter key that types a sign, as the Greek Q types : with Shift, goes as its letter, as it does without Shift.
        break :typed if (std.ascii.isAlphabetic(us) and !std.ascii.isAlphabetic(own)) us else own;
    } else ascii(char) orelse return null;
    if (meta & META_ALT_ON != 0 and (shift or std.mem.indexOfScalar(u8, "[iImM", typed) == null)) return null;
    return typed;
}

/// The keys whose Ctrl+Shift chord the app takes itself (`dispatchKeyEvent` of MainActivity.kt): undo the last close,
/// the palette, the previous and the next place. Such a chord comes here when the app has nothing to do for it, and
/// must not suspend a program for a close that cannot be undone. It sends what it sent before #1339, nothing. A macro's
/// chord never goes to the app, and has no `plain`.
fn appChord(code: i32) bool {
    return code == KEYCODE_A + 'z' - 'a' or code == KEYCODE_A + 'p' - 'a' or code == KEYCODE_COMMA or code == KEYCODE_PERIOD;
}

/// What xterm sends for Ctrl with the ASCII character `char`: a control byte, or the character itself where there is
/// none, as for Ctrl+-. Ctrl+? is DEL, as Ghostty has it.
pub fn ctrlByte(char: u8) u8 {
    return switch (char) {
        ' ', '@'...'~' => char & 0x1F,
        '2' => 0,
        '3'...'7' => char - '3' + 0x1B,
        '8', '?' => 0x7F,
        '/' => 0x1F,
        else => char,
    };
}

fn ascii(char: u32) ?u8 {
    return if (char >= 0x20 and char < 0x7F) @intCast(char) else null;
}

/// What the key `code` types on a US keyboard; null for a key that types no visible character or space.
fn usChar(code: i32, shift: bool) ?u8 {
    if (code >= KEYCODE_A and code <= KEYCODE_Z) return @as(u8, if (shift) 'A' else 'a') + @as(u8, @intCast(code - KEYCODE_A));
    for (us_keys) |k| if (k[0] == code) return ascii(if (shift) k[2] else k[1]);
    return null;
}

/// What the keys of a US keyboard type without Shift and with it, but for the letters.
const us_keys = [_]struct { i32, u8, u8 }{
    .{ KEYCODE_0, '0', ')' },
    .{ KEYCODE_0 + 1, '1', '!' },
    .{ KEYCODE_0 + 2, '2', '@' },
    .{ KEYCODE_0 + 3, '3', '#' },
    .{ KEYCODE_0 + 4, '4', '$' },
    .{ KEYCODE_0 + 5, '5', '%' },
    .{ KEYCODE_0 + 6, '6', '^' },
    .{ KEYCODE_0 + 7, '7', '&' },
    .{ KEYCODE_0 + 8, '8', '*' },
    .{ KEYCODE_0 + 9, '9', '(' },
    .{ KEYCODE_GRAVE, '`', '~' },
    .{ KEYCODE_MINUS, '-', '_' },
    .{ KEYCODE_EQUALS, '=', '+' },
    .{ KEYCODE_LEFT_BRACKET, '[', '{' },
    .{ KEYCODE_RIGHT_BRACKET, ']', '}' },
    .{ KEYCODE_BACKSLASH, '\\', '|' },
    .{ KEYCODE_SEMICOLON, ';', ':' },
    .{ KEYCODE_APOSTROPHE, '\'', '"' },
    .{ KEYCODE_COMMA, ',', '<' },
    .{ KEYCODE_PERIOD, '.', '>' },
    .{ KEYCODE_SLASH, '/', '?' },
    .{ KEYCODE_SPACE, ' ', ' ' },
    .{ KEYCODE_TAB, '\t', '\t' },
    .{ KEYCODE_ENTER, '\r', '\r' },
    .{ KEYCODE_ENTER, '\n', '\n' },
};

/// A key and the modifiers held with it, as a program is told them.
pub const Chord = struct {
    /// android.view.KeyEvent key code, 0 for a character that no US key types.
    code: i32,
    /// What the key types without Shift, 0 for a key that types no text.
    unshifted: u32,
    meta: i32,
};

/// The key of a character that came without a key code: the soft keyboard sends one with letters and digits only
/// (#1326). It is the key that types the character on a US keyboard, with Shift where it takes Shift. A character
/// that no US key types stands for itself, a capital by its small letter, so that its Ctrl or Alt is told. Null for
/// text: a character without a modifier, one that Shift alone made and no US key types, and one that an input
/// method composes. `char` is `typedChar`'s.
pub fn chordOf(char: u32, meta: i32) ?Chord {
    const held = meta & (META_SHIFT_ON | META_CTRL_ON | META_ALT_ON | META_META_ON);
    if (held == 0) return null;
    if (usChord(char, meta)) |chord| return chord;
    // A letter's case tells no Shift, as when it comes with its key code.
    return if (held == META_SHIFT_ON or composed(char)) null else ownChord(smallLetter(char), meta);
}

/// The key that types the character `char` with nothing else held, for a character typed without a key event that a
/// program is to read as a key (#1384): the same keys as `chordOf`, with Shift for a capital too, as a keyboard types
/// it. Null for what an input method composes, and for no character.
pub fn typedBy(char: u32) ?Chord {
    if (usChord(char, 0)) |chord| return chord;
    const small = smallLetter(char);
    return if (composed(char)) null else ownChord(small, if (small == char) 0 else META_SHIFT_ON);
}

/// The key of a US keyboard that types `char`, but for the letters, with Shift added to `meta` where it takes Shift.
fn usChord(char: u32, meta: i32) ?Chord {
    for (us_keys) |k| {
        const code, const plain, const shifted = k;
        if (char != plain and char != shifted) continue;
        const shift = if (char == plain) 0 else META_SHIFT_ON;
        return .{ .code = code, .unshifted = mapKey(code).unshifted, .meta = meta | shift };
    }
    return null;
}

/// The key of the small letter `small`, or of a character that no US key types, which stands for itself.
fn ownChord(small: u32, meta: i32) ?Chord {
    return switch (small) {
        // No character: a control, half of a surrogate pair, or more than Unicode has.
        0...0x1F, 0x7F...0x9F, 0xD800...0xDFFF, 0x110000...0xFFFFFFFF => null,
        'a'...'z' => .{ .code = KEYCODE_A + @as(i32, @intCast(small - 'a')), .unshifted = small, .meta = meta },
        else => .{ .code = 0, .unshifted = small, .meta = meta },
    };
}

/// The character a key event types: `unicode`, but for a full-width one that came without a key code and with Ctrl
/// or Alt, as a Chinese or Japanese keyboard types it. That is its ASCII one, for Ctrl+ｃ to be Ctrl+C (#1326).
pub fn typedChar(code: i32, meta: i32, unicode: u32) u32 {
    if (code != 0 or meta & (META_CTRL_ON | META_ALT_ON) == 0) return unicode;
    return switch (unicode) {
        0x3000 => ' ',
        0xFF01...0xFF5E => unicode - 0xFEE0,
        else => unicode,
    };
}

/// The small letter of a capital: ASCII, Latin-1, Latin Extended-A, Greek and Cyrillic, as Unicode pairs them.
/// Any other character as it is.
fn smallLetter(char: u32) u32 {
    return switch (char) {
        'A'...'Z', 0xC0...0xD6, 0xD8...0xDE => char + 0x20, // 0xD7 is the multiplication sign
        // Latin Extended-A: a capital is even up to Ķ and from Ŋ to Ŷ, and odd between them and after.
        0x130 => 'i', // İ, on the Turkish i key; ı after it is a letter of its own
        0x100...0x12F, 0x132...0x137, 0x14A...0x177 => char | 1,
        0x139...0x148, 0x179...0x17E => char + (char & 1),
        0x178 => 0xFF, // Ÿ
        // Greek
        0x386 => 0x3AC,
        0x388...0x38A => char + 0x25,
        0x38C => 0x3CC,
        0x38E, 0x38F => char + 0x3F,
        0x391...0x3A1, 0x3A3...0x3AB => char + 0x20,
        // Cyrillic
        0x400...0x40F => char + 0x50,
        0x410...0x42F => char + 0x20,
        0x460...0x481, 0x48A...0x4BF, 0x4D0...0x52F => char | 1,
        0x4C0 => 0x4CF,
        0x4C1...0x4CE => char + (char & 1),
        else => char,
    };
}

/// Whether an input method composes the character: Hangul, kana, bopomofo and Han, as `composesInPlace` of
/// TerminalComposition.kt reads them.
fn composed(unicode: u32) bool {
    return switch (unicode) {
        0x1100...0x11FF, // Hangul jamo
        0x2E80...0x2FDF, // Han radicals
        0x3005...0x3007,
        0x3021...0x3029,
        0x3038...0x303B, // Han marks and numerals
        0x3040...0x31FF, // kana, bopomofo, Hangul compatibility jamo
        0x3400...0x4DBF, // Han
        0x4E00...0x9FFF, // Han
        0xA960...0xA97F, // Hangul jamo
        0xAC00...0xD7FF, // Hangul syllables and jamo
        0xF900...0xFAFF, // Han
        0xFF66...0xFFDC, // halfwidth kana and Hangul
        0x20000...0x3FFFF, // Han
        => true,
        else => false,
    };
}

pub fn mapAction(action: u8) c.GhosttyKeyAction {
    return @intCast(switch (action) {
        1 => c.GHOSTTY_KEY_ACTION_RELEASE,
        2 => c.GHOSTTY_KEY_ACTION_REPEAT,
        else => c.GHOSTTY_KEY_ACTION_PRESS,
    });
}

/// The Unicode combining diacritical mark for an Android dead key's `unicode`
/// value, or null when `unicode` is not flagged with COMBINING_ACCENT (#910).
///
/// AOSP KeyCharacterMap.get() remaps 28 combining marks through
/// sCombiningToAccent and ORs COMBINING_ACCENT (0x80000000); this reverses
/// that table (matching KeyCharacterMap.sAccentToCombining). An unflagged
/// combining mark in U+0300–U+036F is ordinary layout text, not a dead key.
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
    return null;
}

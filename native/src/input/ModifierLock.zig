//! The key bar's modifiers, Ctrl, Alt and Shift (#654). A tap arms one for the next key; a second
//! tap on the same one within the double-tap timeout locks it, and it then goes with every key
//! until a tap lets it go. A key the bar or a keyboard sends uses what is armed and lets it go;
//! what is locked stays.
//!
//! Pure, std only, no state of its own: the caller keeps one `State` for its bar and passes it
//! back with each change (as it crosses JNI, `pack`), with the times in ms, on a clock that only
//! goes forward, at which each tap's finger came down and left, and the double-tap timeout
//! (Android's `ViewConfiguration`, 300 ms). As Android judges a double tap, the second press must
//! come within the timeout of the first release.
const std = @import("std");

/// A modifier of the key bar. Codes cross JNI as these numbers.
pub const Key = enum(u2) {
    ctrl = 0,
    alt = 1,
    shift = 2,
};

/// How a modifier goes with the keys. Codes cross JNI as these numbers.
pub const Hold = enum(u2) {
    /// It goes with no key.
    idle = 0,
    /// It goes with the next key, which lets it go.
    armed = 1,
    /// It goes with every key until a tap lets it go.
    locked = 2,
};

/// A set of modifiers as it crosses JNI: the bit of each one's code.
pub const Keys = u3;

fn bit(key: Key) Keys {
    return @as(Keys, 1) << @intFromEnum(key);
}

/// The modifiers of one bar.
pub const State = struct {
    /// Each modifier's hold, at its code.
    holds: [3]Hold = @splat(.idle),
    /// The last tap, which a second one on the same modifier soon after makes a double tap: its
    /// modifier, and when its finger left. None after a key used the modifiers, and after a tap
    /// that locked or unlocked one.
    first: ?Key = null,
    first_ms: i64 = 0,

    pub fn of(s: State, key: Key) Hold {
        return s.holds[@intFromEnum(key)];
    }
};

/// The modifiers after a tap on `key` whose finger came down at `down_ms` and left at `up_ms`. A
/// locked one lets go. A tap that comes down within `timeout_ms` of the last tap's leaving, on the
/// same modifier, locks it, whatever that tap did (it armed the modifier, or let an armed one go).
/// Any other tap arms an idle modifier and lets an armed one go, and may be the first of a double
/// tap. A tap with no finger (a screen reader's) comes down and leaves at the same time.
pub fn tap(s: State, key: Key, down_ms: i64, up_ms: i64, timeout_ms: i64) State {
    var next = s;
    const i = @intFromEnum(key);
    next.first = null;
    if (s.holds[i] == .locked) {
        next.holds[i] = .idle;
        return next;
    }
    if (s.first) |f| {
        // A clock that went back is no second tap.
        const since = down_ms -| s.first_ms;
        if (f == key and since >= 0 and since <= timeout_ms) {
            next.holds[i] = .locked;
            return next;
        }
    }
    next.holds[i] = if (s.holds[i] == .idle) .armed else .idle;
    next.first = key;
    next.first_ms = up_ms;
    return next;
}

/// Any intervening key ends a possible double tap. A macro uses its own modifiers, so this
/// alone is its transition: the holds still belong to the next ordinary key.
pub fn intervened(s: State) State {
    return .{ .holds = s.holds };
}

/// The modifiers after a key used them: the armed ones let go, the locked ones stay. A tap after
/// it is a first tap again: Ctrl, C and Ctrl soon after arms Ctrl for the next key, and locks
/// nothing.
pub fn used(s: State) State {
    var next = intervened(s);
    for (&next.holds) |*h| {
        if (h.* == .armed) h.* = .idle;
    }
    return next;
}

/// The modifiers with only those in `keep` kept: a layout that no longer shows a modifier lets it
/// go, armed or locked, so that it does not reach the next key unseen (#380).
pub fn only(s: State, keep: Keys) State {
    var next = s;
    for (&next.holds, 0..) |*h, i| {
        if (keep & bit(@enumFromInt(i)) == 0) h.* = .idle;
    }
    if (next.first) |f| {
        if (keep & bit(f) == 0) next.first = null;
    }
    return next;
}

/// The time of the first tap as `pack` keeps it: 55 bits, so that a packed state is never below 0.
const time_mask: u64 = (1 << 55) - 1;

/// A state as it crosses JNI: each modifier's hold in two bits from bit 2 × its code (Ctrl in bits
/// 0-1, Alt in 2-3, Shift in 4-5), the first tap's modifier code + 1 in bits 6-7 (0 for none), and
/// that tap's time in ms from bit 8. A time before 0 is kept as 0; one past 2^55 ms wraps.
pub fn pack(s: State) i64 {
    var code: u64 = 0;
    for (s.holds, 0..) |h, i| code |= @as(u64, @intFromEnum(h)) << @intCast(2 * i);
    if (s.first) |f| {
        code |= (@as(u64, @intFromEnum(f)) + 1) << 6;
        code |= (@as(u64, @intCast(@max(s.first_ms, 0))) & time_mask) << 8;
    }
    return @bitCast(code);
}

/// The state `pack` gave as `code`: a hold code no hold has is idle.
pub fn unpack(code: i64) State {
    const u: u64 = @bitCast(code);
    var s: State = .{};
    for (&s.holds, 0..) |*h, i| h.* = std.enums.fromInt(Hold, (u >> @intCast(2 * i)) & 3) orelse .idle;
    const f = (u >> 6) & 3;
    if (f != 0) {
        s.first = @as(Key, @enumFromInt(f - 1));
        s.first_ms = @intCast((u >> 8) & time_mask);
    }
    return s;
}

/// `tap` on values as they cross JNI: an unknown modifier changes nothing.
pub fn tapCode(state: i64, key: i32, down_ms: i64, up_ms: i64, timeout_ms: i64) i64 {
    const k = std.enums.fromInt(Key, key) orelse return state;
    return pack(tap(unpack(state), k, down_ms, up_ms, timeout_ms));
}

/// `used` on a value as it crosses JNI.
pub fn usedCode(state: i64) i64 {
    return pack(used(unpack(state)));
}

/// `only` on values as they cross JNI: bits of `keep` past the three modifiers are ignored.
pub fn onlyCode(state: i64, keep: i32) i64 {
    return pack(only(unpack(state), @truncate(@as(u32, @bitCast(keep)))));
}

// ---- Tests ----

const testing = std.testing;

/// The double-tap timeout the tests use: Android's default.
const timeout: i64 = 300;

fn expectHolds(ctrl: Hold, alt: Hold, shift: Hold, s: State) !void {
    try testing.expectEqualSlices(Hold, &.{ ctrl, alt, shift }, &s.holds);
}

/// A tap whose finger comes down and leaves at `ms`.
fn at(s: State, key: Key, ms: i64) State {
    return tap(s, key, ms, ms, timeout);
}

test "ModifierLock: a tap arms a modifier and a later one lets it go" {
    var s: State = .{};
    s = at(s, .ctrl, 1000);
    try expectHolds(.armed, .idle, .idle, s);
    s = at(s, .ctrl, 1000 + timeout + 1);
    try expectHolds(.idle, .idle, .idle, s);
}

test "ModifierLock: a second tap within the timeout locks the modifier" {
    const armed = at(.{}, .ctrl, 1000);
    try expectHolds(.locked, .idle, .idle, at(armed, .ctrl, 1120));
    // At the timeout itself still, and on a second tap at the same moment.
    try expectHolds(.locked, .idle, .idle, at(armed, .ctrl, 1000 + timeout));
    try expectHolds(.locked, .idle, .idle, at(armed, .ctrl, 1000));
    // The timeout given is the one judged by.
    try expectHolds(.idle, .idle, .idle, tap(armed, .ctrl, 1120, 1120, 100));
}

test "ModifierLock: the second press is judged from the first release, as Android judges a double tap" {
    // The first tap held from 0 to 80 ms.
    const armed = tap(.{}, .ctrl, 0, 80, timeout);
    // The second comes down at the timeout after that release: locked, however long it is held.
    try expectHolds(.locked, .idle, .idle, tap(armed, .ctrl, 80 + timeout, 2000, timeout));
    // A millisecond later: a single tap, which lets the armed Ctrl go.
    try expectHolds(.idle, .idle, .idle, tap(armed, .ctrl, 81 + timeout, 81 + timeout, timeout));
    // A press before the first release (a clock that went back) is no second tap.
    try expectHolds(.idle, .idle, .idle, tap(armed, .ctrl, 50, 90, timeout));
    // The next double tap counts from the release of the tap that began it.
    const again = tap(tap(armed, .ctrl, 1000, 1010, timeout), .ctrl, 5000, 5400, timeout);
    try expectHolds(.armed, .idle, .idle, again);
    try expectHolds(.locked, .idle, .idle, tap(again, .ctrl, 5400 + timeout, 5800, timeout));
}

test "ModifierLock: a tap after the timeout only arms, and it may begin a double tap" {
    var s = at(.{}, .alt, 0);
    // Past the timeout: a single tap, which lets the armed Alt go.
    s = at(s, .alt, timeout + 1);
    try expectHolds(.idle, .idle, .idle, s);
    // Long after: a single tap again, which arms it.
    s = at(s, .alt, 5000);
    try expectHolds(.idle, .armed, .idle, s);
    // A tap that let an armed modifier go is a first tap too: two quick taps lock whatever came before.
    s = at(s, .alt, 9000);
    try expectHolds(.idle, .idle, .idle, s);
    s = at(s, .alt, 9100);
    try expectHolds(.idle, .locked, .idle, s);
}

test "ModifierLock: a used key lets the armed modifiers go and keeps the locked ones" {
    var s = at(.{}, .ctrl, 0);
    s = at(s, .ctrl, 100);
    s = at(s, .shift, 200);
    try expectHolds(.locked, .idle, .armed, s);
    s = used(s);
    try expectHolds(.locked, .idle, .idle, s);
    // And for every key after it: C, then D, both with Ctrl.
    s = used(s);
    try expectHolds(.locked, .idle, .idle, s);
}

test "ModifierLock: a key between two taps makes the second a first tap" {
    var s = at(.{}, .ctrl, 0);
    s = used(s);
    try expectHolds(.idle, .idle, .idle, s);
    // Ctrl, C, and Ctrl again soon after: Ctrl is armed for the next key, not locked.
    s = at(s, .ctrl, 150);
    try expectHolds(.armed, .idle, .idle, s);
}

test "ModifierLock: an intervening macro breaks the double tap without consuming any holds" {
    const locked_alt = at(at(.{}, .alt, 0), .alt, 50);
    const armed_ctrl = at(locked_alt, .ctrl, 100);
    const after_macro = intervened(armed_ctrl);
    try expectHolds(.armed, .locked, .idle, after_macro);
    // A single tap on an armed Ctrl releases it. Without the break it would lock instead.
    try testing.expectEqual(Hold.idle, at(after_macro, .ctrl, 150).of(.ctrl));
}

test "ModifierLock: a tap on a locked modifier unlocks it, and begins no double tap" {
    var s = at(.{}, .shift, 0);
    s = at(s, .shift, 100);
    try expectHolds(.idle, .idle, .locked, s);
    // Unlocked however soon it comes.
    s = at(s, .shift, 150);
    try expectHolds(.idle, .idle, .idle, s);
    try testing.expectEqual(@as(?Key, null), s.first);
    // The tap after the unlock arms; a third quick one locks again.
    s = at(s, .shift, 200);
    try expectHolds(.idle, .idle, .armed, s);
    s = at(s, .shift, 250);
    try expectHolds(.idle, .idle, .locked, s);
    // Long after, a tap still unlocks.
    try expectHolds(.idle, .idle, .idle, at(s, .shift, 100_000));
}

test "ModifierLock: two modifiers are independent" {
    // Ctrl locked, then Alt double-tapped too, then Shift armed: each holds as it was tapped.
    var s = at(.{}, .ctrl, 0);
    s = at(s, .ctrl, 50);
    s = at(s, .alt, 100);
    s = at(s, .alt, 150);
    s = at(s, .shift, 200);
    try expectHolds(.locked, .locked, .armed, s);
    // Unlocking one leaves the others.
    s = at(s, .alt, 1000);
    try expectHolds(.locked, .idle, .armed, s);
    // A tap on another modifier in between: the next tap on the first is a single one.
    var t = at(.{}, .ctrl, 0);
    t = at(t, .alt, 50);
    t = at(t, .ctrl, 100);
    try expectHolds(.idle, .armed, .idle, t);
}

test "ModifierLock: a clock that went back is no second tap" {
    const armed = at(.{}, .ctrl, 1000);
    try expectHolds(.idle, .idle, .idle, at(armed, .ctrl, 900));
}

test "ModifierLock: only keeps the modifiers named, armed or locked" {
    var s = at(.{}, .ctrl, 0);
    s = at(s, .ctrl, 50);
    s = at(s, .alt, 100);
    s = at(s, .shift, 200);
    try expectHolds(.locked, .armed, .armed, s);
    const kept = only(s, bit(.ctrl) | bit(.shift));
    try expectHolds(.locked, .idle, .armed, kept);
    // The first tap stays with its modifier: Shift kept, a quick second tap on it locks it.
    try expectHolds(.locked, .idle, .locked, at(kept, .shift, 250));
    // A modifier let go forgets its tap: its next tap only arms.
    const dropped = only(s, bit(.ctrl));
    try expectHolds(.locked, .idle, .idle, dropped);
    try expectHolds(.locked, .idle, .armed, at(dropped, .shift, 250));
    try expectHolds(.idle, .idle, .idle, only(s, 0));
}

test "ModifierLock: pack and unpack" {
    try testing.expectEqual(@as(i64, 0), pack(.{}));
    const s = at(at(at(.{}, .ctrl, 0), .ctrl, 10), .shift, 1234);
    // Ctrl locked (2) in bits 0-1, Shift armed (1) in bits 4-5, Shift + 1 in bits 6-7, 1234 from bit 8.
    try testing.expectEqual(@as(i64, 2 | (1 << 4) | (3 << 6) | (1234 << 8)), pack(s));
    try testing.expectEqual(s, unpack(pack(s)));
    // A time before 0 is kept as 0; a hold code no hold has is idle.
    try testing.expectEqual(@as(i64, 1 | (1 << 6)), pack(at(.{}, .ctrl, -5)));
    try expectHolds(.idle, .armed, .idle, unpack(3 | (1 << 2)));
    try testing.expect(pack(at(.{}, .alt, std.math.maxInt(i64))) >= 0);
}

test "ModifierLock: the codes as they cross JNI" {
    // Down at 900, up at 1000: the tap is kept with the time its finger left.
    const armed = tapCode(0, 0, 900, 1000, timeout);
    try testing.expectEqual(@as(i64, 1 | (1 << 6) | (1000 << 8)), armed);
    try testing.expectEqual(@as(i64, 2), tapCode(armed, 0, 1100, 1180, timeout));
    try testing.expectEqual(@as(i64, 2), usedCode(2 | (1 << 2)));
    try testing.expectEqual(@as(i64, 1 << 4), onlyCode(2 | (1 << 4), 0b100));
    // An unknown modifier changes nothing; bits past the three in a set are ignored.
    try testing.expectEqual(armed, tapCode(armed, 3, 1100, 1100, timeout));
    try testing.expectEqual(armed, tapCode(armed, -1, 1100, 1100, timeout));
    try testing.expectEqual(@as(i64, 2), onlyCode(2, -8 | 1));
}

//! The colour a terminal cell's text is drawn in when the program's is too close to the
//! cell's background to read (setting `textContrast`, #653): dark grey on black, the dim text
//! of `ls` and of agents' output, on a phone in daylight.
//!
//! Text that contrasts with its background by `minimum` or more (the WCAG 2.x ratio) is drawn
//! as the program chose it. Other text is mixed with white, or with black, until it does:
//! whichever way is the shorter, as Ghostty's `minimum-contrast` moves a colour's lightness.
//! The background is never changed.
//!
//! Pure, std only, no state. The renderer draws each cell's text with `text`
//! (`Renderer.buildRow`). Its tests are in the file (`zig build test -Dtest-filter="text contrast"`).

const std = @import("std");

/// The least contrast text must have with its background to be left as it is: the ratio WCAG
/// 2.2 asks of text, 4.5 to 1. White or black has more than that with any colour, so one way
/// always gets there.
pub const minimum: f32 = 4.5;

/// The contrast ratio of two colours (WCAG 2.x): 1 for one colour, 21 for black and white.
pub fn contrast(a: [3]u8, b: [3]u8) f32 {
    return ratio(luminance(a), luminance(b));
}

/// The colour `fg` is drawn in on a background of `bg`: itself when it contrasts with `bg` by
/// `minimum` or more, else the nearest colour to it on the way to white, or on the way to
/// black, that does. A tie between the two ways goes to the lighter colour.
pub fn text(fg: [3]u8, bg: [3]u8) [3]u8 {
    const bg_lum = luminance(bg);
    if (ratio(luminance(fg), bg_lum) >= minimum) return fg;
    const lighter = toward(fg, 255, bg_lum);
    const darker = toward(fg, 0, bg_lum);
    // A way that gets there beats one that ends short of it.
    if (lighter.reads != darker.reads) return if (lighter.reads) lighter.color else darker.color;
    return if (lighter.moved <= darker.moved) lighter.color else darker.color;
}

/// Relative luminance (WCAG 2.x): 0 for black, 1 for white.
pub fn luminance(color: [3]u8) f32 {
    return 0.2126 * linear[color[0]] + 0.7152 * linear[color[1]] + 0.0722 * linear[color[2]];
}

/// The ratio of two luminances, the greater over the lesser, as WCAG 2.x counts them.
fn ratio(a: f32, b: f32) f32 {
    return (@max(a, b) + 0.05) / (@min(a, b) + 0.05);
}

/// Each 8-bit sRGB value as light, the way WCAG 2.x reads it.
const linear: [256]f32 = blk: {
    @setEvalBranchQuota(200_000);
    var table: [256]f32 = undefined;
    for (&table, 0..) |*v, i| {
        const c = @as(f32, @floatFromInt(i)) / 255;
        v.* = if (c <= 0.04045) c / 12.92 else std.math.pow(f32, (c + 0.055) / 1.055, 2.4);
    }
    break :blk table;
};

/// Where a way from a colour ends: the first colour on it that reads, or its last when none
/// does, and how far that is from where it started.
const Way = struct { color: [3]u8, moved: u32, reads: bool };

/// The way from `fg` to `to` (255, white: lighter; 0, black: darker) on a background of
/// luminance `bg_lum`. Its colours are `fg` mixed with `to`, by every share of 255 in turn,
/// each no darker (or no lighter) than the last, so the first that reads is found by halving.
fn toward(fg: [3]u8, to: u8, bg_lum: f32) Way {
    const end = mixed(fg, to, 255);
    if (ratio(luminance(end), bg_lum) < minimum) return .{ .color = end, .moved = distance(fg, end), .reads = false };
    var unread: u16 = 0;
    var first: u16 = 255;
    while (first - unread > 1) {
        const k = (unread + first) / 2;
        if (ratio(luminance(mixed(fg, to, k)), bg_lum) >= minimum) first = k else unread = k;
    }
    const color = mixed(fg, to, first);
    return .{ .color = color, .moved = distance(fg, color), .reads = true };
}

/// `fg` with the share `k` of 255 of `to` in it, each channel to the nearest: `fg` at 0, `to`
/// at 255.
fn mixed(fg: [3]u8, to: u8, k: u16) [3]u8 {
    var out: [3]u8 = undefined;
    const share: u32 = k;
    for (fg, &out) |c, *o| o.* = @intCast((@as(u32, c) * (255 - share) + @as(u32, to) * share + 127) / 255);
    return out;
}

/// How far one colour is from another: the squared distance of their channels.
fn distance(a: [3]u8, b: [3]u8) u32 {
    var sum: u32 = 0;
    for (a, b) |x, y| {
        const d: i32 = @as(i32, x) - y;
        sum += @intCast(d * d);
    }
    return sum;
}

// ------------------------------------------------------------------ tests

/// What the text of `fg` is drawn in on `bg` says: it reads there, and no colour on either way
/// from `fg` that reads is nearer to `fg` than it is.
fn expectReadsNearest(fg: [3]u8, bg: [3]u8, after: [3]u8) !void {
    const bg_lum = luminance(bg);
    try std.testing.expect(ratio(luminance(after), bg_lum) >= minimum);
    const moved = distance(fg, after);
    for ([_]u8{ 255, 0 }) |to| {
        var k: u16 = 1;
        while (k <= 255) : (k += 1) {
            const color = mixed(fg, to, k);
            if (ratio(luminance(color), bg_lum) >= minimum) try std.testing.expect(distance(fg, color) >= moved);
        }
    }
}

test "text contrast: black and white are 21 apart, and a colour 1 from itself" {
    try std.testing.expectApproxEqAbs(@as(f32, 21), contrast(.{ 0, 0, 0 }, .{ 255, 255, 255 }), 1e-4);
    try std.testing.expectApproxEqAbs(@as(f32, 21), contrast(.{ 255, 255, 255 }, .{ 0, 0, 0 }), 1e-4);
    try std.testing.expectEqual(@as(f32, 1), contrast(.{ 20, 20, 20 }, .{ 20, 20, 20 }));
    // Dark grey on black, the dim text the setting is for, is next to nothing.
    try std.testing.expect(contrast(.{ 20, 20, 20 }, .{ 0, 0, 0 }) < 1.2);
    // The least grey that reads on black, and the one below it.
    try std.testing.expect(contrast(.{ 117, 117, 117 }, .{ 0, 0, 0 }) >= minimum);
    try std.testing.expect(contrast(.{ 116, 116, 116 }, .{ 0, 0, 0 }) < minimum);
}

test "text contrast: text too close to its background is moved until it reads" {
    const Case = struct { fg: [3]u8, bg: [3]u8, after: [3]u8 };
    const cases = [_]Case{
        // Dark grey on black (`printf '\e[38;2;20;20;20m dim\e[0m'`): lighter, to the least grey that reads.
        .{ .fg = .{ 20, 20, 20 }, .bg = .{ 0, 0, 0 }, .after = .{ 117, 117, 117 } },
        // One step short of the minimum is moved one step.
        .{ .fg = .{ 116, 116, 116 }, .bg = .{ 0, 0, 0 }, .after = .{ 117, 117, 117 } },
        // On a dark grey, and on its own colour: there is no darker way that reads.
        .{ .fg = .{ 20, 20, 20 }, .bg = .{ 60, 60, 60 }, .after = .{ 166, 166, 166 } },
        .{ .fg = .{ 20, 20, 20 }, .bg = .{ 20, 20, 20 }, .after = .{ 126, 126, 126 } },
        // Dim text on a light background: darker.
        .{ .fg = .{ 170, 170, 170 }, .bg = .{ 200, 200, 200 }, .after = .{ 84, 84, 84 } },
        .{ .fg = .{ 250, 250, 250 }, .bg = .{ 255, 255, 255 }, .after = .{ 118, 118, 118 } },
        // A background in the middle: both ways get there, and the shorter one wins. A tie
        // between them goes to the lighter colour.
        .{ .fg = .{ 20, 20, 20 }, .bg = .{ 118, 118, 118 }, .after = .{ 4, 4, 4 } },
        .{ .fg = .{ 128, 128, 128 }, .bg = .{ 118, 118, 118 }, .after = .{ 4, 4, 4 } },
        .{ .fg = .{ 129, 129, 129 }, .bg = .{ 118, 118, 118 }, .after = .{ 254, 254, 254 } },
        .{ .fg = .{ 220, 220, 220 }, .bg = .{ 118, 118, 118 }, .after = .{ 254, 254, 254 } },
        // xterm's blue, red and magenta on black (the last a hair short of the minimum), and
        // text on a coloured background.
        .{ .fg = .{ 0, 0, 238 }, .bg = .{ 0, 0, 0 }, .after = .{ 97, 97, 244 } },
        .{ .fg = .{ 205, 0, 0 }, .bg = .{ 0, 0, 0 }, .after = .{ 216, 54, 54 } },
        .{ .fg = .{ 205, 0, 205 }, .bg = .{ 0, 0, 0 }, .after = .{ 206, 3, 206 } },
        .{ .fg = .{ 60, 0, 0 }, .bg = .{ 0, 0, 40 }, .after = .{ 144, 110, 110 } },
    };
    for (cases) |case| {
        const after = text(case.fg, case.bg);
        try std.testing.expectEqual(case.after, after);
        try expectReadsNearest(case.fg, case.bg, after);
        // Drawn in that colour, the same rule finds nothing to do.
        try std.testing.expectEqual(after, text(after, case.bg));
    }
}

test "text contrast: a colour that already reads is drawn unchanged" {
    const Case = struct { fg: [3]u8, bg: [3]u8 };
    const cases = [_]Case{
        .{ .fg = .{ 255, 255, 255 }, .bg = .{ 0, 0, 0 } },
        .{ .fg = .{ 0, 0, 0 }, .bg = .{ 255, 255, 255 } },
        // xterm's white, and the least grey that reads.
        .{ .fg = .{ 229, 229, 229 }, .bg = .{ 0, 0, 0 } },
        .{ .fg = .{ 117, 117, 117 }, .bg = .{ 0, 0, 0 } },
        // xterm's green, yellow and cyan on black.
        .{ .fg = .{ 0, 205, 0 }, .bg = .{ 0, 0, 0 } },
        .{ .fg = .{ 205, 205, 0 }, .bg = .{ 0, 0, 0 } },
        .{ .fg = .{ 0, 205, 205 }, .bg = .{ 0, 0, 0 } },
        // Black on each of them, as inverse video draws them.
        .{ .fg = .{ 0, 0, 0 }, .bg = .{ 0, 205, 205 } },
        .{ .fg = .{ 0, 0, 0 }, .bg = .{ 205, 205, 0 } },
        // A search hit's text on its colour.
        .{ .fg = .{ 25, 20, 8 }, .bg = .{ 255, 198, 64 } },
    };
    for (cases) |case| try std.testing.expectEqual(case.fg, text(case.fg, case.bg));
}

test "text contrast: greys on grey and colored backgrounds each end in the nearest color that reads" {
    // Greys on grey, and on coloured, backgrounds.
    const backgrounds = [_][3]u8{
        .{ 0, 0, 0 },       .{ 40, 40, 40 },    .{ 110, 110, 110 }, .{ 118, 118, 118 },
        .{ 125, 125, 125 }, .{ 200, 200, 200 }, .{ 255, 255, 255 }, .{ 0, 0, 80 },
        .{ 120, 0, 0 },     .{ 0, 60, 0 },
    };
    for (backgrounds) |bg| {
        var level: u16 = 0;
        while (level <= 255) : (level += 5) {
            const grey: [3]u8 = @splat(@intCast(level));
            const after = text(grey, bg);
            // White or black reads on every background here, so one way always got there.
            try std.testing.expect(contrast(after, bg) >= minimum);
            try expectReadsNearest(grey, bg, after);
        }
    }
}

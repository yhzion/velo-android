//! Procedural box drawing (U+2500–U+257F), block elements (U+2580–U+259F), and the sextants
//! (U+1FB00–U+1FB3B) and octants (U+1CD00–U+1CDE5) of Symbols for Legacy Computing and of its
//! supplement, with the eight octant patterns those blocks place elsewhere (#857).
//! Glyphs are rasterized into an A8 coverage bitmap exactly one cell (or two
//! cells for wide) in size, so the quads tile edge to edge with no gaps between
//! rows or columns. Fonts are never consulted for any of them.
const std = @import("std");

pub const Kind = enum { none, lines, dash, arc, diagonal, block, mosaic };

/// Line weights per direction, packed as 0xURDL (0 none, 1 light, 2 heavy, 3 double).
/// Generated from Ghostty's src/font/sprite/draw/box.zig.
const line_table = [128]u16{
    0x0101, 0x0202, 0x1010, 0x2020, 0x0000, 0x0000, 0x0000, 0x0000,
    0x0000, 0x0000, 0x0000, 0x0000, 0x0110, 0x0210, 0x0120, 0x0220,
    0x0011, 0x0012, 0x0021, 0x0022, 0x1100, 0x1200, 0x2100, 0x2200,
    0x1001, 0x1002, 0x2001, 0x2002, 0x1110, 0x1210, 0x2110, 0x1120,
    0x2120, 0x2210, 0x1220, 0x2220, 0x1011, 0x1012, 0x2011, 0x1021,
    0x2021, 0x2012, 0x1022, 0x2022, 0x0111, 0x0112, 0x0211, 0x0212,
    0x0121, 0x0122, 0x0221, 0x0222, 0x1101, 0x1102, 0x1201, 0x1202,
    0x2101, 0x2102, 0x2201, 0x2202, 0x1111, 0x1112, 0x1211, 0x1212,
    0x2111, 0x1121, 0x2121, 0x2112, 0x2211, 0x1122, 0x1221, 0x2212,
    0x1222, 0x2122, 0x2221, 0x2222, 0x0000, 0x0000, 0x0000, 0x0000,
    0x0303, 0x3030, 0x0310, 0x0130, 0x0330, 0x0013, 0x0031, 0x0033,
    0x1300, 0x3100, 0x3300, 0x1003, 0x3001, 0x3003, 0x1310, 0x3130,
    0x3330, 0x1013, 0x3031, 0x3033, 0x0313, 0x0131, 0x0333, 0x1303,
    0x3101, 0x3303, 0x1313, 0x3131, 0x3333, 0x0000, 0x0000, 0x0000,
    0x0000, 0x0000, 0x0000, 0x0000, 0x0001, 0x1000, 0x0100, 0x0010,
    0x0002, 0x2000, 0x0200, 0x0020, 0x0201, 0x1020, 0x0102, 0x2010,
};

/// BLOCK SEXTANT-n fills the sextants its name lists: one bit per sextant, read from the
/// left, the first bit being sextant 1. `octant_table` is the same for the octants, 1 to
/// 8. The rows follow the names in UnicodeData.txt in code point order; a comment gives the
/// code point of the row's first entry and the digits of each entry's name (#857).
const sextant_table = [60]u8{
    0b100000, 0b010000, 0b110000, 0b001000, 0b101000, 0b011000, 0b111000, 0b000100, // U+1FB00: 1 2 12 3 13 23 123 4
    0b100100, 0b010100, 0b110100, 0b001100, 0b101100, 0b011100, 0b111100, 0b000010, // U+1FB08: 14 24 124 34 134 234 1234 5
    0b100010, 0b010010, 0b110010, 0b001010, 0b011010, 0b111010, 0b000110, 0b100110, // U+1FB10: 15 25 125 35 235 1235 45 145
    0b010110, 0b110110, 0b001110, 0b101110, 0b011110, 0b111110, 0b000001, 0b100001, // U+1FB18: 245 1245 345 1345 2345 12345 6 16
    0b010001, 0b110001, 0b001001, 0b101001, 0b011001, 0b111001, 0b000101, 0b100101, // U+1FB20: 26 126 36 136 236 1236 46 146
    0b110101, 0b001101, 0b101101, 0b011101, 0b111101, 0b000011, 0b100011, 0b010011, // U+1FB28: 1246 346 1346 2346 12346 56 156 256
    0b110011, 0b001011, 0b101011, 0b011011, 0b111011, 0b000111, 0b100111, 0b010111, // U+1FB30: 1256 356 1356 2356 12356 456 1456 2456
    0b110111, 0b001111, 0b101111, 0b011111, // U+1FB38: 12456 3456 13456 23456
};

const octant_table = [230]u8{
    0b00100000, 0b01100000, 0b11100000, 0b00010000, 0b10010000, 0b11010000, 0b00110000, 0b10110000, // U+1CD00: 3 23 123 4 14 124 34 134
    0b01110000, 0b00001000, 0b10001000, 0b01001000, 0b11001000, 0b10101000, 0b01101000, 0b11101000, // U+1CD08: 234 5 15 25 125 135 235 1235
    0b00011000, 0b10011000, 0b01011000, 0b11011000, 0b00111000, 0b10111000, 0b01111000, 0b11111000, // U+1CD10: 45 145 245 1245 345 1345 2345 12345
    0b00000100, 0b10000100, 0b01000100, 0b11000100, 0b00100100, 0b10100100, 0b01100100, 0b11100100, // U+1CD18: 6 16 26 126 36 136 236 1236
    0b10010100, 0b01010100, 0b11010100, 0b00110100, 0b10110100, 0b01110100, 0b11110100, 0b00001100, // U+1CD20: 146 246 1246 346 1346 2346 12346 56
    0b10001100, 0b01001100, 0b11001100, 0b00101100, 0b10101100, 0b01101100, 0b11101100, 0b00011100, // U+1CD28: 156 256 1256 356 1356 2356 12356 456
    0b10011100, 0b01011100, 0b11011100, 0b00111100, 0b10111100, 0b01111100, 0b10000010, 0b01000010, // U+1CD30: 1456 2456 12456 3456 13456 23456 17 27
    0b11000010, 0b00100010, 0b10100010, 0b01100010, 0b11100010, 0b00010010, 0b10010010, 0b01010010, // U+1CD38: 127 37 137 237 1237 47 147 247
    0b11010010, 0b00110010, 0b10110010, 0b01110010, 0b11110010, 0b10001010, 0b01001010, 0b11001010, // U+1CD40: 1247 347 1347 2347 12347 157 257 1257
    0b00101010, 0b01101010, 0b11101010, 0b00011010, 0b10011010, 0b11011010, 0b00111010, 0b10111010, // U+1CD48: 357 2357 12357 457 1457 12457 3457 13457
    0b01111010, 0b00000110, 0b10000110, 0b01000110, 0b11000110, 0b00100110, 0b10100110, 0b01100110, // U+1CD50: 23457 67 167 267 1267 367 1367 2367
    0b11100110, 0b00010110, 0b10010110, 0b01010110, 0b11010110, 0b00110110, 0b10110110, 0b01110110, // U+1CD58: 12367 467 1467 2467 12467 3467 13467 23467
    0b11110110, 0b00001110, 0b10001110, 0b01001110, 0b11001110, 0b00101110, 0b10101110, 0b01101110, // U+1CD60: 123467 567 1567 2567 12567 3567 13567 23567
    0b11101110, 0b00011110, 0b10011110, 0b01011110, 0b11011110, 0b00111110, 0b10111110, 0b01111110, // U+1CD68: 123567 4567 14567 24567 124567 34567 134567 234567
    0b11111110, 0b10000001, 0b01000001, 0b11000001, 0b00100001, 0b10100001, 0b01100001, 0b11100001, // U+1CD70: 1234567 18 28 128 38 138 238 1238
    0b00010001, 0b10010001, 0b01010001, 0b11010001, 0b00110001, 0b10110001, 0b01110001, 0b11110001, // U+1CD78: 48 148 248 1248 348 1348 2348 12348
    0b00001001, 0b10001001, 0b01001001, 0b11001001, 0b00101001, 0b10101001, 0b01101001, 0b11101001, // U+1CD80: 58 158 258 1258 358 1358 2358 12358
    0b00011001, 0b10011001, 0b01011001, 0b11011001, 0b00111001, 0b10111001, 0b01111001, 0b11111001, // U+1CD88: 458 1458 2458 12458 3458 13458 23458 123458
    0b10000101, 0b01000101, 0b11000101, 0b00100101, 0b01100101, 0b11100101, 0b00010101, 0b10010101, // U+1CD90: 168 268 1268 368 2368 12368 468 1468
    0b11010101, 0b00110101, 0b10110101, 0b01110101, 0b00001101, 0b10001101, 0b01001101, 0b11001101, // U+1CD98: 12468 3468 13468 23468 568 1568 2568 12568
    0b00101101, 0b10101101, 0b01101101, 0b11101101, 0b00011101, 0b10011101, 0b01011101, 0b11011101, // U+1CDA0: 3568 13568 23568 123568 4568 14568 24568 124568
    0b00111101, 0b10111101, 0b01111101, 0b11111101, 0b10000011, 0b01000011, 0b11000011, 0b00100011, // U+1CDA8: 34568 134568 234568 1234568 178 278 1278 378
    0b10100011, 0b01100011, 0b11100011, 0b00010011, 0b10010011, 0b01010011, 0b11010011, 0b00110011, // U+1CDB0: 1378 2378 12378 478 1478 2478 12478 3478
    0b10110011, 0b01110011, 0b11110011, 0b00001011, 0b10001011, 0b01001011, 0b11001011, 0b00101011, // U+1CDB8: 13478 23478 123478 578 1578 2578 12578 3578
    0b10101011, 0b01101011, 0b11101011, 0b00011011, 0b10011011, 0b01011011, 0b11011011, 0b00111011, // U+1CDC0: 13578 23578 123578 4578 14578 24578 124578 34578
    0b10111011, 0b01111011, 0b11111011, 0b00000111, 0b10000111, 0b01000111, 0b11000111, 0b00100111, // U+1CDC8: 134578 234578 1234578 678 1678 2678 12678 3678
    0b10100111, 0b01100111, 0b11100111, 0b00010111, 0b10010111, 0b01010111, 0b11010111, 0b00110111, // U+1CDD0: 13678 23678 123678 4678 14678 24678 124678 34678
    0b10110111, 0b01110111, 0b11110111, 0b10001111, 0b01001111, 0b11001111, 0b00101111, 0b01101111, // U+1CDD8: 134678 234678 1234678 15678 25678 125678 35678 235678
    0b11101111, 0b00011111, 0b10011111, 0b11011111, 0b10111111, 0b01111111, // U+1CDE0: 1235678 45678 145678 1245678 1345678 2345678
};

/// The eight octant patterns that stand outside U+1CD00–U+1CDE5 and outside the block elements,
/// each with the octants it fills, bits as in `octant_table`. The standard gives each a name of
/// its own, which says which quarters of the height and which half of the width it fills. With
/// them and the block elements every octant pattern but the full block is drawn here, so none is
/// left to a font (#857).
const other_octants = [_]struct { cp: u32, parts: u8 }{
    .{ .cp = 0x1CEA0, .parts = 0b00000001 }, // RIGHT HALF LOWER ONE QUARTER BLOCK: octant 8
    .{ .cp = 0x1CEA3, .parts = 0b00000010 }, // LEFT HALF LOWER ONE QUARTER BLOCK: octant 7
    .{ .cp = 0x1CEA8, .parts = 0b10000000 }, // LEFT HALF UPPER ONE QUARTER BLOCK: octant 1
    .{ .cp = 0x1CEAB, .parts = 0b01000000 }, // RIGHT HALF UPPER ONE QUARTER BLOCK: octant 2
    .{ .cp = 0x1FB82, .parts = 0b11000000 }, // UPPER ONE QUARTER BLOCK: octants 1 2
    .{ .cp = 0x1FB85, .parts = 0b11111100 }, // UPPER THREE QUARTERS BLOCK: octants 1 2 3 4 5 6
    .{ .cp = 0x1FBE6, .parts = 0b00101000 }, // MIDDLE LEFT ONE QUARTER BLOCK: octants 3 5
    .{ .cp = 0x1FBE7, .parts = 0b00010100 }, // MIDDLE RIGHT ONE QUARTER BLOCK: octants 4 6
};

/// The octants a code point fills: those its BLOCK OCTANT-n name lists in U+1CD00–U+1CDE5, or
/// those of `other_octants`. Null for any other code point.
fn octantParts(cp: u32) ?u8 {
    if (cp >= 0x1CD00 and cp <= 0x1CDE5) return octant_table[cp - 0x1CD00];
    for (other_octants) |octant| if (octant.cp == cp) return octant.parts;
    return null;
}

/// The parts of a mosaic, and how many it has: six for a sextant, eight for an octant.
const Mosaic = struct { parts: u8, count: u4 };

/// The mosaic a code point fills: the sextants its BLOCK SEXTANT-n name lists, or its octants.
/// Null for any other code point.
fn mosaicOf(cp: u32) ?Mosaic {
    if (cp >= 0x1FB00 and cp <= 0x1FB3B) return .{ .parts = sextant_table[cp - 0x1FB00], .count = 6 };
    if (octantParts(cp)) |parts| return .{ .parts = parts, .count = 8 };
    return null;
}

pub fn isProcedural(cp: u32) bool {
    return (cp >= 0x2500 and cp <= 0x259F) or mosaicOf(cp) != null;
}

pub fn kind(cp: u32) Kind {
    if (!isProcedural(cp)) return .none;
    if (cp < 0x2500 or cp > 0x259F) return .mosaic;
    if (cp >= 0x2580) return .block;
    return switch (cp) {
        0x2504...0x250B, 0x254C...0x254F => .dash,
        0x256D...0x2570 => .arc,
        0x2571...0x2573 => .diagonal,
        else => .lines,
    };
}

/// Weights (up, right, down, left) for `.lines` code points.
pub fn lineWeights(cp: u32) [4]u2 {
    if (cp < 0x2500 or cp >= 0x2580) return .{ 0, 0, 0, 0 };
    const v = line_table[cp - 0x2500];
    return .{ @intCast(v >> 12 & 3), @intCast(v >> 8 & 3), @intCast(v >> 4 & 3), @intCast(v & 3) };
}

const Canvas = struct {
    px: []u8,
    w: i32,
    h: i32,

    fn rect(c: Canvas, x0: i32, y0: i32, x1: i32, y1: i32, v: u8) void {
        const ax = std.math.clamp(@min(x0, x1), 0, c.w);
        const bx = std.math.clamp(@max(x0, x1), 0, c.w);
        const ay = std.math.clamp(@min(y0, y1), 0, c.h);
        const by = std.math.clamp(@max(y0, y1), 0, c.h);
        var y = ay;
        while (y < by) : (y += 1) {
            var x = ax;
            while (x < bx) : (x += 1) {
                const i: usize = @intCast(y * c.w + x);
                c.px[i] = @max(c.px[i], v);
            }
        }
    }

    fn fill(c: Canvas, x0: f32, y0: f32, x1: f32, y1: f32) void {
        c.rect(@intFromFloat(@round(x0)), @intFromFloat(@round(y0)), @intFromFloat(@round(x1)), @intFromFloat(@round(y1)), 255);
    }
};

/// Rasterize `cp` into `out` (len >= w*h), A8 coverage. Returns false when the
/// code point is not procedural.
pub fn render(cp: u32, out: []u8, w: u32, h: u32) bool {
    if (!isProcedural(cp) or w == 0 or h == 0) return false;
    const c: Canvas = .{ .px = out[0 .. w * h], .w = @intCast(w), .h = @intCast(h) };
    @memset(c.px, 0);
    const light: i32 = @max(1, @as(i32, @intFromFloat(@round(@as(f32, @floatFromInt(h)) / 16.0))));
    switch (kind(cp)) {
        .lines => lines(c, lineWeights(cp), light),
        .dash => dash(c, cp, light),
        .arc => arc(c, cp, light),
        .diagonal => diagonal(c, cp, light),
        .block => block(c, cp),
        .mosaic => if (mosaicOf(cp)) |m| mosaic(c, m),
        .none => return false,
    }
    return true;
}

fn lines(c: Canvas, wt: [4]u2, light: i32) void {
    const up, const right, const down, const left = wt;
    const heavy = light * 2;
    const cx = @divFloor(c.w, 2);
    const cy = @divFloor(c.h, 2);
    const thick = struct {
        fn t(x: u2, l: i32, hv: i32) i32 {
            return switch (x) {
                0 => 0,
                1 => l,
                2 => hv,
                3 => l,
            };
        }
    }.t;
    // Double lines sit `light` away from the center on each side.
    const gap = light;
    // Extent of the horizontal / vertical strokes at the center so joins meet.
    const hv_w = @max(thick(up, light, heavy), thick(down, light, heavy));
    const hh_w = @max(thick(left, light, heavy), thick(right, light, heavy));
    const any_dbl_v = up == 3 or down == 3;
    const any_dbl_h = left == 3 or right == 3;
    const v_half: i32 = if (any_dbl_v) gap + light else @divFloor(hv_w + 1, 2);
    const h_half: i32 = if (any_dbl_h) gap + light else @divFloor(hh_w + 1, 2);

    // Vertical arms.
    inline for (.{ .{ up, true }, .{ down, false } }) |arm| {
        const wgt: u2 = arm[0];
        if (wgt != 0) {
            const y0: i32 = if (arm[1]) 0 else cy - h_half;
            const y1: i32 = if (arm[1]) cy + h_half + light else c.h;
            if (wgt == 3) {
                const ya: i32 = if (arm[1]) 0 else (if (any_dbl_h) cy - gap else cy - h_half);
                const yb: i32 = if (arm[1]) (if (any_dbl_h) cy + gap + light else cy + h_half + light) else c.h;
                c.rect(cx - gap - light, if (arm[1]) 0 else (if (any_dbl_h) cy + gap else ya), cx - gap, if (arm[1]) (if (any_dbl_h) cy - gap + light else yb) else c.h, 255);
                c.rect(cx + gap, ya, cx + gap + light, yb, 255);
            } else {
                const t = thick(wgt, light, heavy);
                c.rect(cx - @divFloor(t, 2), y0, cx - @divFloor(t, 2) + t, y1, 255);
            }
        }
    }
    // Horizontal arms.
    inline for (.{ .{ left, true }, .{ right, false } }) |arm| {
        const wgt: u2 = arm[0];
        if (wgt != 0) {
            const x0: i32 = if (arm[1]) 0 else cx - v_half;
            const x1: i32 = if (arm[1]) cx + v_half + light else c.w;
            if (wgt == 3) {
                const xa: i32 = if (arm[1]) 0 else (if (any_dbl_v) cx - gap else cx - v_half);
                const xb: i32 = if (arm[1]) (if (any_dbl_v) cx + gap + light else cx + v_half + light) else c.w;
                c.rect(if (arm[1]) 0 else (if (any_dbl_v) cx + gap else xa), cy - gap - light, if (arm[1]) (if (any_dbl_v) cx - gap + light else xb) else c.w, cy - gap, 255);
                c.rect(xa, cy + gap, xb, cy + gap + light, 255);
            } else {
                const t = thick(wgt, light, heavy);
                c.rect(x0, cy - @divFloor(t, 2), x1, cy - @divFloor(t, 2) + t, 255);
            }
        }
    }
}

fn dash(c: Canvas, cp: u32, light: i32) void {
    const heavy = (cp & 1) == 1;
    const t: i32 = if (heavy) light * 2 else light;
    const count: i32 = switch (cp) {
        0x2504...0x2507 => 3,
        0x2508...0x250B => 4,
        else => 2,
    };
    const vertical = switch (cp) {
        0x2506, 0x2507, 0x250A, 0x250B, 0x254E, 0x254F => true,
        else => false,
    };
    const len = if (vertical) c.h else c.w;
    // Each segment owns len/count pixels; the gap is centered so dashes tile across cells.
    var i: i32 = 0;
    while (i < count) : (i += 1) {
        const s = @divFloor(len * i, count);
        const e = @divFloor(len * (i + 1), count);
        const g = @max(1, @divFloor(e - s, 4));
        const a = s + @divFloor(g, 2);
        const b = e - (g - @divFloor(g, 2));
        if (vertical) {
            const cx = @divFloor(c.w, 2) - @divFloor(t, 2);
            c.rect(cx, a, cx + t, b, 255);
        } else {
            const cy = @divFloor(c.h, 2) - @divFloor(t, 2);
            c.rect(a, cy, b, cy + t, 255);
        }
    }
}

/// ╭ ╮ ╯ ╰: a quarter circle joining the two cell-edge midpoints, with straight
/// tails so the stroke reaches the cell edges exactly.
fn arc(c: Canvas, cp: u32, light: i32) void {
    const w: f32 = @floatFromInt(c.w);
    const h: f32 = @floatFromInt(c.h);
    const t: f32 = @floatFromInt(light);
    const cx = @as(f32, @floatFromInt(@divFloor(c.w, 2))) - @as(f32, @floatFromInt(@divFloor(light, 2))) + t / 2;
    const cy = @as(f32, @floatFromInt(@divFloor(c.h, 2))) - @as(f32, @floatFromInt(@divFloor(light, 2))) + t / 2;
    const r = @min(w, h) / 2;
    // Arc center offset toward the open quadrant.
    const right = cp == 0x256D or cp == 0x2570; // ╭ ╰ go right
    const down = cp == 0x256D or cp == 0x256E; // ╭ ╮ go down
    const ox: f32 = if (right) cx + r else cx - r;
    const oy: f32 = if (down) cy + r else cy - r;
    var y: i32 = 0;
    while (y < c.h) : (y += 1) {
        var x: i32 = 0;
        while (x < c.w) : (x += 1) {
            const fx = @as(f32, @floatFromInt(x)) + 0.5;
            const fy = @as(f32, @floatFromInt(y)) + 0.5;
            const dx = fx - ox;
            const dy = fy - oy;
            // Restrict to the quadrant facing the cell center.
            const in_q = (if (right) dx <= 0 else dx >= 0) and (if (down) dy <= 0 else dy >= 0);
            if (!in_q) continue;
            const d = @abs(@sqrt(dx * dx + dy * dy) - r);
            const cov = std.math.clamp(t / 2 + 0.5 - d, 0, 1);
            if (cov > 0) {
                const i: usize = @intCast(y * c.w + x);
                c.px[i] = @max(c.px[i], @as(u8, @intFromFloat(cov * 255)));
            }
        }
    }
    // Straight tails from the arc ends to the cell edges.
    const half = t / 2;
    if (right) c.fill(ox, cy - half, w, cy + half) else c.fill(0, cy - half, ox, cy + half);
    if (down) c.fill(cx - half, oy, cx + half, h) else c.fill(cx - half, 0, cx + half, oy);
}

fn diagonal(c: Canvas, cp: u32, light: i32) void {
    const w: f32 = @floatFromInt(c.w);
    const h: f32 = @floatFromInt(c.h);
    const t: f32 = @floatFromInt(light);
    const len = @sqrt(w * w + h * h);
    var y: i32 = 0;
    while (y < c.h) : (y += 1) {
        var x: i32 = 0;
        while (x < c.w) : (x += 1) {
            const fx = @as(f32, @floatFromInt(x)) + 0.5;
            const fy = @as(f32, @floatFromInt(y)) + 0.5;
            // ╲: from (0,0) to (w,h); ╱: from (w,0) to (0,h).
            const d1 = @abs(h * fx - w * fy) / len;
            const d2 = @abs(h * (w - fx) - w * fy) / len;
            var d: f32 = std.math.inf(f32);
            if (cp == 0x2572 or cp == 0x2573) d = @min(d, d1);
            if (cp == 0x2571 or cp == 0x2573) d = @min(d, d2);
            const cov = std.math.clamp(t / 2 + 0.5 - d, 0, 1);
            const i: usize = @intCast(y * c.w + x);
            c.px[i] = @max(c.px[i], @as(u8, @intFromFloat(cov * 255)));
        }
    }
}

fn block(c: Canvas, cp: u32) void {
    const w = c.w;
    const h = c.h;
    const e8h = struct {
        fn f(n: i32, total: i32) i32 {
            return @divFloor(total * n, 8);
        }
    }.f;
    const hx = @divFloor(w, 2);
    const hy = @divFloor(h, 2);
    switch (cp) {
        0x2580 => c.rect(0, 0, w, hy, 255), // upper half
        0x2581...0x2588 => c.rect(0, h - e8h(@intCast(cp - 0x2580), h), w, h, 255), // lower n/8
        0x2589...0x258F => c.rect(0, 0, e8h(@intCast(8 - (cp - 0x2588)), w), h, 255), // left n/8
        0x2590 => c.rect(hx, 0, w, h, 255), // right half
        0x2591 => c.rect(0, 0, w, h, 64), // light shade
        0x2592 => c.rect(0, 0, w, h, 128), // medium shade
        0x2593 => c.rect(0, 0, w, h, 191), // dark shade
        0x2594 => c.rect(0, 0, w, e8h(1, h), 255), // upper 1/8
        0x2595 => c.rect(w - e8h(1, w), 0, w, h, 255), // right 1/8
        0x2596...0x259F => {
            // Quadrants: bit 0 UL, 1 UR, 2 LL, 3 LR.
            const q: u4 = switch (cp) {
                0x2596 => 0b0100,
                0x2597 => 0b1000,
                0x2598 => 0b0001,
                0x2599 => 0b1101,
                0x259A => 0b1001,
                0x259B => 0b0111,
                0x259C => 0b1011,
                0x259D => 0b0010,
                0x259E => 0b0110,
                0x259F => 0b1110,
                else => 0,
            };
            if (q & 1 != 0) c.rect(0, 0, hx, hy, 255);
            if (q & 2 != 0) c.rect(hx, 0, w, hy, 255);
            if (q & 4 != 0) c.rect(0, hy, hx, h, 255);
            if (q & 8 != 0) c.rect(hx, hy, w, h, 255);
        },
        else => {},
    }
}

/// A sextant or an octant: the parts its name lists (#857). A mosaic is two columns wide and
/// three rows tall, four for an octant, and its parts are numbered from the upper left along the
/// rows. The parts are rectangles, as the bundled Iosevka and Cascadia Code and the standard's
/// reference glyphs draw them, so a mosaic reads the same whatever the font. They share the cell
/// out in whole pixels along shared seams, as the quadrants of U+2596–U+259F do, so neighbouring
/// cells meet without a hairline gap or a doubled edge at any cell size.
fn mosaic(c: Canvas, m: Mosaic) void {
    const count = m.count;
    const rows: i32 = if (count == 8) 4 else 3;
    const hx = @divFloor(c.w, 2);
    var part: u4 = 1;
    while (part <= count) : (part += 1) {
        if (m.parts >> @intCast(count - part) & 1 == 0) continue;
        const row = (part - 1) / 2;
        const left = part & 1 == 1;
        c.rect(if (left) 0 else hx, @divFloor(c.h * row, rows), if (left) hx else c.w, @divFloor(c.h * (row + 1), rows), 255);
    }
}

//! Host tests (no EGL). Run:
//!   zig translate-c native/src/c.h -I ~/.cache/libghostty-vt/1.1.0/host/include -lc > /tmp/c.zig
//!   zig test --dep c -Mroot=native/src/term/test_pane.zig -Mc=/tmp/c.zig \
//!     -L ~/.cache/libghostty-vt/1.1.0/host/lib -lghostty-vt -lc
const std = @import("std");
const P = @import("Pane.zig");
const Renderer = @import("Renderer.zig");
const Pane = P.Pane;
const BoxDraw = P.BoxDraw;
const Atlas = P.Atlas;
const Keys = @import("Keys.zig");
const Host = @import("test_host.zig");
const Unmapping = Host.Unmapping;
const sleepNs = Host.sleepNs;
const c = @import("c");

const stream = @embedFile("testdata/stream.bin");

fn noGlyph(_: *anyopaque, _: []const u8, _: bool, _: bool, _: u32, _: u32, _: u32) ?P.GlyphBitmap {
    return null;
}

var dummy: u8 = 0;
/// A glyph source with no reference count: it outlives every render thread.
const no_glyphs: P.GlyphSource = .{ .ctx = &dummy, .rasterize = noGlyph };
fn newPane() !*Pane {
    return Pane.create(std.testing.allocator, no_glyphs);
}

/// Strip Rex APCs (`ESC _ rex1;… ESC \`) like Core does.
fn stripRex(out: []u8, in: []const u8) []u8 {
    var n: usize = 0;
    var i: usize = 0;
    while (i < in.len) {
        if (std.mem.startsWith(u8, in[i..], "\x1b_rex1;")) {
            const end = std.mem.indexOfPos(u8, in, i, "\x1b\\") orelse in.len - 2;
            i = end + 2;
            continue;
        }
        out[n] = in[i];
        n += 1;
        i += 1;
    }
    return out[0..n];
}

test "snapshot restore from captured Rex stream" {
    const p = try newPane();
    defer p.destroy();
    // Partial input must ask for more data.
    try std.testing.expectError(error.NeedMoreData, p.restoreSnapshot(stream[0 .. stream.len / 3]));
    const g0 = p.generation();
    const used = try p.restoreSnapshot(stream);
    try std.testing.expect(used > 0 and used <= stream.len);
    try std.testing.expect(p.generation() > g0);
    // The restored terminal carries Velo's picture storage limit, not the library default: it is the
    // terminal the pane writes to from then on.
    var limit: u64 = 0;
    try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_terminal_get(p.term, c.GHOSTTY_TERMINAL_DATA_KITTY_IMAGE_STORAGE_LIMIT, &limit));
    try std.testing.expectEqual(P.image_storage_limit, limit);

    var buf: [4096]u8 = undefined;
    p.write(stripRex(&buf, stream[used..]));
    const text = try p.copyText(std.testing.allocator);
    defer std.testing.allocator.free(text);
    try std.testing.expect(std.mem.indexOf(u8, text, "ok") != null);
    try std.testing.expect(std.mem.indexOf(u8, text, "┌─┐") != null);

    // A second snapshot replaces the terminal state.
    p.write("REPLACED-ME");
    _ = try p.restoreSnapshot(stream);
    const t2 = try p.copyText(std.testing.allocator);
    defer std.testing.allocator.free(t2);
    try std.testing.expect(std.mem.indexOf(u8, t2, "REPLACED-ME") == null);
}

test "a restored snapshot keeps the chosen cursor style where the program asked for none" {
    const p = try newPane();
    defer p.destroy();
    p.setCursorStyle(.bar, false);
    _ = try p.restoreSnapshot(stream);
    var state: c.GhosttyRenderState = null;
    try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_render_state_new(null, &state));
    defer c.ghostty_render_state_free(state);
    try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_render_state_update(state, p.term));
    var cur: c.GhosttyRenderStateCursor = .{ .size = @sizeOf(c.GhosttyRenderStateCursor) };
    try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_render_state_get(state, c.GHOSTTY_RENDER_STATE_DATA_CURSOR, &cur));
    try std.testing.expectEqual(@as(c.GhosttyCursorStyle, c.GHOSTTY_CURSOR_STYLE_BAR), cur.visual_style);
}

fn drawnCursorStyle(p: *Pane) !c.GhosttyCursorStyle {
    var state: c.GhosttyRenderState = null;
    try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_render_state_new(null, &state));
    defer c.ghostty_render_state_free(state);
    try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_render_state_update(state, p.term));
    var cur: c.GhosttyRenderStateCursor = .{ .size = @sizeOf(c.GhosttyRenderStateCursor) };
    try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_render_state_get(state, c.GHOSTTY_RENDER_STATE_DATA_CURSOR, &cur));
    return cur.visual_style;
}

test "a cursor style chosen on the alternate screen shows on the primary screen after it" {
    const p = try newPane();
    defer p.destroy();
    p.write("\x1b[?1049h");
    p.setCursorStyle(.bar, false);
    p.write("\x1b[?1049l");
    try std.testing.expectEqual(@as(c.GhosttyCursorStyle, c.GHOSTTY_CURSOR_STYLE_BAR), try drawnCursorStyle(p));
}

test "a cursor shape the program chose stays after a screen switch with a new chosen style" {
    const p = try newPane();
    defer p.destroy();
    p.write("\x1b[2 q\x1b[?1049h");
    p.setCursorStyle(.bar, false);
    p.write("\x1b[?1049l");
    try std.testing.expectEqual(@as(c.GhosttyCursorStyle, c.GHOSTTY_CURSOR_STYLE_BLOCK), try drawnCursorStyle(p));
}

test "one write that leaves the alternate screen and enters it again shows the chosen cursor style (#1318)" {
    const p = try newPane();
    defer p.destroy();
    p.write("\x1b[?1049h");
    p.setCursorStyle(.bar, false);
    p.write("\x1b[?1049l\x1b[?1049h");
    try std.testing.expectEqual(@as(c.GhosttyCursorStyle, c.GHOSTTY_CURSOR_STYLE_BAR), try drawnCursorStyle(p));
}

test "a restored alternate screen left and entered again in one write shows the chosen cursor style (#1318)" {
    // The restore gives the chosen style to the active screen alone, here the alternate one.
    var snapshot: [*c]u8 = null;
    var len: usize = 0;
    {
        const other = try newPane();
        defer other.destroy();
        other.write("\x1b[?1049h");
        try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_snapshot_encode_alloc(other.term, null, &snapshot, &len));
    }
    defer c.ghostty_free(null, snapshot, len);
    const restored = try newPane();
    defer restored.destroy();
    restored.setCursorStyle(.bar, false);
    _ = try restored.restoreSnapshot(snapshot[0..len]);
    restored.write("\x1b[?1049l\x1b[?1049h");
    try std.testing.expectEqual(@as(c.GhosttyCursorStyle, c.GHOSTTY_CURSOR_STYLE_BAR), try drawnCursorStyle(restored));
}

/// A pane with the server's side of a 20 x 4 terminal.
fn serverPane() !*Pane {
    const p = try newPane();
    p.resize(20, 4, 6, 12);
    return p;
}

/// A pane whose surface shows a 20 x 4 grid of 6 x 12 px cells.
fn readerPane() !*Pane {
    const p = try newPane();
    p.setFontSizePx(10); // cell 6x12
    p.surface_w = 120;
    p.surface_h = 48;
    return p;
}

fn writeRows(p: *Pane, from: usize, to: usize) !void {
    var buf: [32]u8 = undefined;
    for (from..to) |i| p.write(try std.fmt.bufPrint(&buf, "row {d}\r\n", .{i}));
}

/// What a new data stream of `server` starts with. The caller frees it.
fn snapshotOf(server: *Pane) ![]u8 {
    var bytes: [*c]u8 = null;
    var len: usize = 0;
    try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_snapshot_encode_alloc(server.term, null, &bytes, &len));
    defer c.ghostty_free(null, bytes, len);
    return std.testing.allocator.dupe(u8, bytes[0..len]);
}

fn restoreFrom(server: *Pane, reader: *Pane) !void {
    const bytes = try snapshotOf(server);
    defer std.testing.allocator.free(bytes);
    reader.beginSnapshot();
    _ = try reader.restoreSnapshot(bytes);
}

fn expectViewport(p: *Pane, expected: []const u8) !void {
    const text = try p.viewportText(std.testing.allocator);
    defer std.testing.allocator.free(text);
    try std.testing.expectEqualStrings(expected, text);
}

test "scroll place: a new snapshot keeps the lines being read, and later output does not move them" {
    const server = try serverPane();
    defer server.destroy();
    const reader = try readerPane();
    defer reader.destroy();
    try writeRows(server, 0, 100);
    try restoreFrom(server, reader);
    _ = reader.pan(0, 57 * 12, 0, 0);
    try expectViewport(reader, "row 40\nrow 41\nrow 42\nrow 43");
    try restoreFrom(server, reader);
    try expectViewport(reader, "row 40\nrow 41\nrow 42\nrow 43");
    try writeRows(reader, 100, 110);
    try expectViewport(reader, "row 40\nrow 41\nrow 42\nrow 43");
}

test "scroll place: a new snapshot with newer output keeps the lines being read, from READY on" {
    const server = try serverPane();
    defer server.destroy();
    const reader = try readerPane();
    defer reader.destroy();
    try writeRows(server, 0, 100);
    try restoreFrom(server, reader);
    _ = reader.pan(0, 57 * 12, 0, 0);
    try writeRows(server, 100, 130);
    const bytes = try snapshotOf(server);
    defer std.testing.allocator.free(bytes);
    reader.beginSnapshot();
    try reader.restoreScreen(bytes);
    try expectViewport(reader, "row 40\nrow 41\nrow 42\nrow 43");
    _ = try reader.restoreSnapshot(bytes);
    try expectViewport(reader, "row 40\nrow 41\nrow 42\nrow 43");
    // The newer output is there.
    try std.testing.expect(reader.jump(.bottom));
    try expectViewport(reader, "row 127\nrow 128\nrow 129");
}

test "scroll place: lines that repeat are told apart by the lines around them" {
    const before = try serverPane();
    defer before.destroy();
    const reader = try readerPane();
    defer reader.destroy();
    try writeRows(before, 0, 30);
    for (0..30) |_| before.write("same\r\n");
    try writeRows(before, 30, 60);
    try restoreFrom(before, reader);
    _ = reader.pan(0, 47 * 12, 0, 0);
    try std.testing.expectEqual(@as(u64, 40), scrollOffset(reader));
    // The server let go of the ten oldest rows, and the same lines came once more.
    const after = try serverPane();
    defer after.destroy();
    try writeRows(after, 10, 30);
    for (0..30) |_| after.write("same\r\n");
    try writeRows(after, 30, 60);
    for (0..30) |_| after.write("same\r\n");
    try writeRows(after, 60, 70);
    try restoreFrom(after, reader);
    try std.testing.expectEqual(@as(u64, 30), scrollOffset(reader));
}

test "scroll place: a pane at the bottom stays at the bottom and follows the output" {
    const server = try serverPane();
    defer server.destroy();
    const reader = try readerPane();
    defer reader.destroy();
    try writeRows(server, 0, 100);
    try restoreFrom(server, reader);
    try writeRows(server, 100, 130);
    try restoreFrom(server, reader);
    try expectViewport(reader, "row 127\nrow 128\nrow 129");
    try writeRows(reader, 130, 140);
    try expectViewport(reader, "row 137\nrow 138\nrow 139");
}

test "scroll place: lines that are gone leave the oldest ones on screen" {
    // The oldest row the server still has: two of the four rows on screen, then none of them.
    for ([_]usize{ 42, 90, 150 }) |oldest| {
        const before = try serverPane();
        defer before.destroy();
        const reader = try readerPane();
        defer reader.destroy();
        try writeRows(before, 0, 100);
        try restoreFrom(before, reader);
        _ = reader.pan(0, 57 * 12, 0, 0);
        const after = try serverPane();
        defer after.destroy();
        try writeRows(after, oldest, 200);
        try restoreFrom(after, reader);
        var buf: [64]u8 = undefined;
        try expectViewport(reader, try std.fmt.bufPrint(&buf, "row {d}\nrow {d}\nrow {d}\nrow {d}", .{ oldest, oldest + 1, oldest + 2, oldest + 3 }));
    }
}

test "scroll place: a snapshot of another size keeps the line being read" {
    // Ten columns divide every line into two rows; forty leave each one row.
    for ([_][2]u16{ .{ 10, 6 }, .{ 40, 3 } }) |size| {
        const server = try serverPane();
        defer server.destroy();
        const reader = try readerPane();
        defer reader.destroy();
        var buf: [32]u8 = undefined;
        for (0..100) |i| server.write(try std.fmt.bufPrint(&buf, "line {d:0>3} abcdefgh\r\n", .{i}));
        try restoreFrom(server, reader);
        _ = reader.pan(0, 57 * 12, 0, 0);
        server.resize(size[0], size[1], 6, 12);
        for (100..110) |i| server.write(try std.fmt.bufPrint(&buf, "line {d:0>3} abcdefgh\r\n", .{i}));
        try restoreFrom(server, reader);
        reader.surface_w = @as(u32, size[0]) * 6;
        reader.surface_h = @as(u32, size[1]) * 12;
        try expectViewport(reader, "line 040 abcdefgh\nline 041 abcdefgh\nline 042 abcdefgh");
    }
}

test "scroll place: the alternate screen has none to keep" {
    const server = try serverPane();
    defer server.destroy();
    const reader = try readerPane();
    defer reader.destroy();
    try writeRows(server, 0, 100);
    try restoreFrom(server, reader);
    _ = reader.pan(0, 57 * 12, 0, 0);
    server.write("\x1b[?1049h\x1b[Hfull screen");
    try restoreFrom(server, reader);
    try expectViewport(reader, "full screen");
    // Back from it, the new terminal shows the live screen.
    server.write("\x1b[?1049l");
    try restoreFrom(server, reader);
    try expectViewport(reader, "row 97\nrow 98\nrow 99");
}

/// What a pane told the watcher of its viewport: how often since the last look, and the last of it.
const ScrollTold = struct {
    times: usize = 0,
    back: bool = false,

    fn watch(self: *ScrollTold) Pane.ScrollWatch {
        return .{ .ctx = self, .block = "block:a", .tell = tell };
    }

    fn tell(ctx: *anyopaque, block: []const u8, back: bool) void {
        const self: *ScrollTold = @ptrCast(@alignCast(ctx));
        std.debug.assert(std.mem.eql(u8, block, "block:a"));
        self.times += 1;
        self.back = back;
    }

    /// One change since the last look, to `back`.
    fn expectOne(self: *ScrollTold, back: bool) !void {
        try std.testing.expectEqual(@as(usize, 1), self.times);
        try std.testing.expectEqual(back, self.back);
        self.times = 0;
    }

    fn expectNone(self: *const ScrollTold) !void {
        try std.testing.expectEqual(@as(usize, 0), self.times);
    }
};

/// A shown 20 x 4 pane at the newest of a hundred rows.
fn hundredRows() !*Pane {
    const p = try readerPane();
    errdefer p.destroy();
    p.resize(20, 4, 6, 12);
    try writeRows(p, 0, 100);
    return p;
}

test "scrolled back: every way to move the viewport tells once that it left the live screen, and once that it is back" {
    var told: ScrollTold = .{};
    const p = try hundredRows();
    defer p.destroy();
    p.watchScroll(told.watch());
    try told.expectNone();
    // A finger, further back, and past the end.
    _ = p.pan(0, 36, 0, 0);
    try told.expectOne(true);
    _ = p.pan(0, 12, 0, 0);
    try told.expectNone();
    _ = p.pan(0, -120, 0, 0);
    try told.expectOne(false);
    // A wheel.
    _ = p.pointerScrollBy(0, 36, 0, 0);
    try told.expectOne(true);
    _ = p.pointerScrollBy(0, -120, 0, 0);
    try told.expectOne(false);
    // A jump.
    _ = p.jump(.top);
    try told.expectOne(true);
    _ = p.jump(.bottom);
    try told.expectOne(false);
    // Copy mode's keys.
    _ = p.copyModeKey(0, false);
    try told.expectNone();
    _ = p.copyModeKey(Keys.KEYCODE_PAGE_UP, false);
    try told.expectOne(true);
    _ = p.copyModeKey(Keys.KEYCODE_ESCAPE, false);
    try told.expectOne(false);
    // A search's match.
    _ = try findComplete(p, "row 40", 0);
    try told.expectOne(true);
    _ = try p.find("", 0, 0, 0);
    _ = p.jump(.bottom);
    try told.expectOne(false);
    // A mouse's drag held past the top.
    _ = p.pointerSelect(.press, 1, 1 * 12 + 6, 1, false);
    _ = p.pointerSelect(.drag, 1, -20, 1, false);
    try told.expectNone();
    _ = p.pointerSelect(.scroll, 1, -20, 1, false);
    try told.expectOne(true);
}

test "scrolled back: output keeps it, and the alternate screen, a cleared history and a taller grid end it" {
    var told: ScrollTold = .{};
    const p = try hundredRows();
    defer p.destroy();
    p.watchScroll(told.watch());
    _ = p.pan(0, 36, 0, 0);
    try told.expectOne(true);
    try writeRows(p, 100, 110);
    try told.expectNone();
    p.write("\x1b[?1049h");
    try told.expectOne(false);
    // The main screen is where it was left.
    p.write("\x1b[?1049l");
    try told.expectOne(true);
    p.write("\x1b[3J");
    try told.expectOne(false);
    // Nothing to scroll back to.
    _ = p.pan(0, 36, 0, 0);
    _ = p.jump(.top);
    try told.expectNone();
    try writeRows(p, 0, 20);
    _ = p.jump(.top);
    try told.expectOne(true);
    // Every row fits the grid.
    p.resize(20, 200, 6, 12);
    try told.expectOne(false);
}

test "scrolled back: a new snapshot that keeps the place tells nothing, and one on the alternate screen ends it" {
    var told: ScrollTold = .{};
    const server = try serverPane();
    defer server.destroy();
    const reader = try readerPane();
    defer reader.destroy();
    try writeRows(server, 0, 100);
    try restoreFrom(server, reader);
    reader.watchScroll(told.watch());
    _ = reader.pan(0, 57 * 12, 0, 0);
    try told.expectOne(true);
    try restoreFrom(server, reader);
    try told.expectNone();
    server.write("\x1b[?1049h");
    try restoreFrom(server, reader);
    try told.expectOne(false);
}

test "scrolled back: it ends with the pane's surface, and the next watcher hears it at once" {
    var told: ScrollTold = .{};
    const p = try hundredRows();
    defer p.destroy();
    p.watchScroll(told.watch());
    _ = p.jump(.top);
    try told.expectOne(true);
    p.detachSurface();
    try told.expectOne(false);
    // No surface: no one hears the viewport move.
    _ = p.jump(.bottom);
    _ = p.jump(.top);
    try told.expectNone();
    p.watchScroll(told.watch());
    try told.expectOne(true);
}

test "write after restore, title, copyText" {
    const p = try newPane();
    defer p.destroy();
    _ = try p.restoreSnapshot(stream);
    p.resize(80, 24, 8, 16);
    const g = p.generation();
    p.write("\x1b]2;hello title\x07\x1b[2J\x1b[Hfirst line\r\nsecond \x1b[1mbold\x1b[0m");
    try std.testing.expect(p.generation() > g);
    var tb: [64]u8 = undefined;
    try std.testing.expectEqualStrings("hello title", p.title(&tb).?);
    const text = try p.copyText(std.testing.allocator);
    defer std.testing.allocator.free(text);
    try std.testing.expectEqualStrings("first line\nsecond bold", std.mem.trim(u8, text, "\n "));
}

test "selection then copyText returns selection" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    p.write("\x1b[2J\x1b[Habcdef ghijkl");
    // Select col 0..2 on row 0.
    p.selectWord(1, 2);
    _ = p.moveSelectionHandle(false, 2 * 6 + 5, 2);
    const text = try p.copyText(std.testing.allocator);
    defer std.testing.allocator.free(text);
    try std.testing.expectEqualStrings("abc", text);
}

test "copy mode pages through local history and copies the real tracked selection" {
    const p = try newPane();
    defer p.destroy();
    p.resize(12, 2, 1, 1);
    p.setFontSizePx(10);
    p.surface_w = 72;
    p.surface_h = 24;
    // Mouse reporting would turn a touch scroll into remote input.
    p.write("\x1b[?1000hfirst\r\nsecond\r\nthird\r\nfourth\r\nfifth\r\nsixth");
    try std.testing.expect(p.copyModeKey(0, false));
    try expectSelected(p, "f");
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_PAGE_UP, false));
    try expectSelected(p, "t");
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_PAGE_UP, false));
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_DPAD_RIGHT, true));
    try expectSelected(p, "fi");
    try std.testing.expect(p.selectionBounds() != null);
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_DPAD_DOWN, true));
    try expectSelected(p, "first\nsecond");
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_PAGE_DOWN, false));
    try expectSelected(p, "o");
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_DPAD_LEFT, true));
    try expectSelected(p, "fo");
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_DPAD_UP, true));
    try expectSelected(p, "third\nfourth");
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_ESCAPE, false));
    try std.testing.expectEqual(@as(u64, 4), scrollOffset(p));
    try expectSelected(p, "");
}

fn expectSelected(p: *Pane, expected: []const u8) !void {
    const text = try p.selectedText(std.testing.allocator);
    defer std.testing.allocator.free(text);
    try std.testing.expectEqualStrings(expected, text);
}

test "copy mode: Select All takes the whole kept history and the screen, with the cursor at its end" {
    const p = try newPane();
    defer p.destroy();
    p.resize(12, 2, 1, 1);
    p.setFontSizePx(10);
    p.surface_w = 72;
    p.surface_h = 24;
    p.write("\x1b[?1000hfirst\r\nsecond\r\nthird\r\nfourth\r\nfifth\r\nsixth");
    try std.testing.expect(p.copyModeKey(0, false));
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_PAGE_UP, false));
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_PAGE_UP, false));
    try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_A, false));
    try expectSelected(p, "first\nsecond\nthird\nfourth\nfifth\nsixth");
    // The view follows the cursor to the end; the anchor is the first row and the cursor the last.
    try std.testing.expectEqual(@as(u64, 4), scrollOffset(p));
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_DPAD_UP, true));
    try expectSelected(p, "first\nsecond\nthird\nfourth\nfifth");
    // A finger selection's Select All takes the same range and leaves the view where it was.
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_ESCAPE, false));
    _ = p.jump(.top);
    try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
    p.selectWord(1, 2);
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_A, false));
    try expectSelected(p, "first\nsecond\nthird\nfourth\nfifth\nsixth");
    try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
}

test "copy mode: Select All keeps the first row's leading spaces and reaches a blank last screen row" {
    const p = try newPane();
    defer p.destroy();
    p.resize(12, 3, 1, 1);
    p.setFontSizePx(10);
    p.surface_w = 72;
    p.surface_h = 36;
    p.write("\x1b[?1000h  indented\r\nb\r\nc\r\nd\r\n");
    try std.testing.expect(p.copyModeKey(0, false));
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_PAGE_UP, false));
    try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_A, false));
    // The copied text drops the trailing blank row, but not the first row's indentation.
    try expectSelected(p, "  indented\nb\nc\nd");
    // The cursor is on the blank last screen row, so the view follows it to the very bottom (rows 2 to 4).
    try std.testing.expectEqual(@as(u64, 2), scrollOffset(p));
}

test "copy mode: Shift with Up or Down takes whole lines, and the next move keeps the cursor's column" {
    const p = try newPane();
    defer p.destroy();
    p.resize(12, 4, 1, 1);
    p.setFontSizePx(10);
    p.surface_w = 72;
    p.surface_h = 48;
    p.write("\x1b[?1000halpha one\r\nbeta two\r\ngamma\r\ndelta");
    try std.testing.expect(p.copyModeKey(0, false));
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_DPAD_RIGHT, false));
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_DPAD_RIGHT, false));
    try expectSelected(p, "p");
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_DPAD_DOWN, true));
    try expectSelected(p, "alpha one\nbeta two");
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_DPAD_DOWN, true));
    try expectSelected(p, "alpha one\nbeta two\ngamma");
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_DPAD_UP, true));
    try expectSelected(p, "alpha one\nbeta two");
    // The cursor was in column 2 of "beta two", not at the row's edge.
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_DPAD_RIGHT, false));
    try expectSelected(p, "a");
    // Upward, the anchor's row is whole too.
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_DPAD_UP, true));
    try expectSelected(p, "alpha one\nbeta two");
    // Shift with Left or Right still moves by a character.
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_ESCAPE, false));
    try std.testing.expect(p.copyModeKey(0, false));
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_DPAD_RIGHT, true));
    try expectSelected(p, "al");
}

test "copy mode: a find puts the cursor on the match and shows it; outside copy mode it selects nothing" {
    const p = try newPane();
    defer p.destroy();
    p.resize(12, 2, 1, 1);
    p.setFontSizePx(10);
    p.surface_w = 72;
    p.surface_h = 24;
    p.write("\x1b[?1000hneedle here\r\nb\r\nc\r\nd\r\ne\r\nf");
    try std.testing.expect(p.copyModeKey(0, false));
    try expectSelected(p, "e");
    try std.testing.expectEqual(@as(u32, 1), (try findComplete(p, "here", 0)).count);
    const hit = p.search_hit.?;
    try std.testing.expectEqual(@as(u16, 7), hit.start.x);
    try std.testing.expectEqual(@as(u32, 0), hit.start.y);
    try expectSelected(p, "h");
    try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
    try std.testing.expect(p.selectionBounds() != null);
    // The search closes and the cursor stays: Shift goes on from the match.
    _ = try p.find("", 0, 0, 0);
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_DPAD_RIGHT, true));
    try expectSelected(p, "he");
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_ESCAPE, false));
    _ = try findComplete(p, "needle", 1);
    try std.testing.expect(!p.hasSelection());
}

/// Three commands of a shell that marks its prompts (OSC 133 A, B, C), four rows each, on a
/// 12 x 3 grid: the prompts are rows 0, 4 and 8 of the history and the last one, row 12, is live.
fn writeMarkedShell(p: *Pane) void {
    p.resize(12, 3, 1, 1);
    for ([_][]const u8{ "one", "two", "three" }) |cmd| {
        p.write("\x1b]133;A\x07$ \x1b]133;B\x07");
        p.write(cmd);
        p.write("\r\n\x1b]133;C\x07out a\r\nout b\r\nout c\r\n");
    }
    p.write("\x1b]133;A\x07$ \x1b]133;B\x07");
}

test "jump: previous and next go from one marked prompt to the next, and stop at the ends" {
    const p = try newPane();
    defer p.destroy();
    writeMarkedShell(p);
    const live = scrollOffset(p);
    try std.testing.expectEqual(@as(u64, 10), live);
    try std.testing.expect(p.jump(.prompt_previous));
    try std.testing.expectEqual(@as(u64, 8), scrollOffset(p));
    try std.testing.expect(p.jump(.prompt_previous));
    try std.testing.expectEqual(@as(u64, 4), scrollOffset(p));
    try std.testing.expect(p.jump(.prompt_previous));
    try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
    // No older prompt: the viewport stays on the first one.
    try std.testing.expect(!p.jump(.prompt_previous));
    try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
    try std.testing.expect(p.jump(.prompt_next));
    try std.testing.expectEqual(@as(u64, 4), scrollOffset(p));
    try std.testing.expect(p.jump(.prompt_next));
    try std.testing.expectEqual(@as(u64, 8), scrollOffset(p));
    // The newest prompt is on the live screen, which the viewport returns to.
    try std.testing.expect(p.jump(.prompt_next));
    try std.testing.expectEqual(live, scrollOffset(p));
    try std.testing.expect(!p.jump(.prompt_next));
    try std.testing.expectEqual(live, scrollOffset(p));
}

test "jump: a prompt jump from between two prompts goes to the nearer one that way" {
    const p = try newPane();
    defer p.destroy();
    writeMarkedShell(p);
    p.setFontSizePx(10); // cell 6x12
    p.surface_h = 36;
    _ = p.pan(0, 48, 0, 0); // four rows back: row 6, inside the second command's output
    try std.testing.expectEqual(@as(u64, 6), scrollOffset(p));
    try std.testing.expect(p.jump(.prompt_previous));
    try std.testing.expectEqual(@as(u64, 4), scrollOffset(p));
    _ = p.pan(0, -24, 0, 0);
    try std.testing.expectEqual(@as(u64, 6), scrollOffset(p));
    try std.testing.expect(p.jump(.prompt_next));
    try std.testing.expectEqual(@as(u64, 8), scrollOffset(p));
}

/// A 12 x 10 grid of 6 x 12 px cells on a surface three rows tall: the pan goes from 0 to 84 px.
fn tallGrid(p: *Pane) void {
    p.resize(12, 10, 1, 1);
    p.setFontSizePx(10); // cell 6x12
    p.surface_w = 72;
    p.surface_h = 36;
}

test "jump: with no prompt marked, a prompt jump keeps the row, the pan and the scroll offset" {
    const p = try newPane();
    defer p.destroy();
    tallGrid(p);
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("$ line\r\n");
    _ = p.pan(0, 30, 0, 0); // 2.5 rows back
    p.pan_y = 40;
    const row = scrollOffset(p);
    try std.testing.expect(row != 0 and row != 91);
    const off = p.scrollOffsetPx();
    try std.testing.expect(off != 0);
    p.wake = false;
    try std.testing.expect(!p.jump(.prompt_previous));
    try std.testing.expect(!p.jump(.prompt_next));
    try std.testing.expectEqual(row, scrollOffset(p));
    try std.testing.expectEqual(@as(f32, 40), p.pan_y);
    try std.testing.expectEqual(off, p.scrollOffsetPx());
    try std.testing.expect(!p.wake);
}

/// One marked prompt on a 12 x 3 grid, with `before` rows of output above it and `after` below.
/// With `output_marked` the shell also sends OSC 133;C where the output starts, so the rows
/// below the prompt are not part of it. Without it they are the prompt's continuation lines,
/// which reach the live screen.
fn writeOnePrompt(p: *Pane, before: usize, after: usize, output_marked: bool) void {
    p.resize(12, 3, 1, 1);
    var i: usize = 0;
    while (i < before) : (i += 1) p.write("out\r\n");
    p.write("\x1b]133;A\x07$ \x1b]133;B\x07cmd");
    if (output_marked) p.write("\x1b]133;C\x07");
    i = 0;
    while (i < after) : (i += 1) p.write("\r\nout");
}

test "jump: one prompt at the top of the history: previous goes to it, and next leaves it only when the output is not marked" {
    for ([_]bool{ false, true }) |output_marked| {
        const p = try newPane();
        defer p.destroy();
        writeOnePrompt(p, 0, 10, output_marked);
        const live = scrollOffset(p);
        try std.testing.expectEqual(@as(u64, 8), live);
        try std.testing.expect(!p.jump(.prompt_next));
        try std.testing.expectEqual(live, scrollOffset(p));
        try std.testing.expect(p.jump(.prompt_previous));
        try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
        try std.testing.expect(!p.jump(.prompt_previous));
        try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
        if (output_marked) {
            // Nothing is below the prompt: the viewport stays on it.
            try std.testing.expect(!p.jump(.prompt_next));
            try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
            try std.testing.expect(p.jump(.bottom));
        } else {
            // The prompt's lines reach the live screen, which is what comes next.
            try std.testing.expect(p.jump(.prompt_next));
        }
        try std.testing.expectEqual(live, scrollOffset(p));
    }
}

test "jump: one prompt in the middle of the history is reached from either side" {
    for ([_]bool{ false, true }) |output_marked| {
        const p = try newPane();
        defer p.destroy();
        writeOnePrompt(p, 5, 5, output_marked);
        const live = scrollOffset(p);
        try std.testing.expectEqual(@as(u64, 8), live);
        try std.testing.expect(p.jump(.prompt_previous));
        try std.testing.expectEqual(@as(u64, 5), scrollOffset(p));
        try std.testing.expect(!p.jump(.prompt_previous));
        try std.testing.expectEqual(@as(u64, 5), scrollOffset(p));
        try std.testing.expect(p.jump(.top));
        try std.testing.expect(p.jump(.prompt_next));
        try std.testing.expectEqual(@as(u64, 5), scrollOffset(p));
        if (output_marked) {
            // Nothing is below the prompt: the viewport stays on it.
            try std.testing.expect(!p.jump(.prompt_next));
            try std.testing.expectEqual(@as(u64, 5), scrollOffset(p));
            try std.testing.expect(p.jump(.bottom));
        } else {
            // The prompt's lines reach the live screen, which is what comes next.
            try std.testing.expect(p.jump(.prompt_next));
            try std.testing.expect(!p.jump(.prompt_next));
        }
        try std.testing.expectEqual(live, scrollOffset(p));
    }
}

test "jump: one prompt on the live screen is where the next jump returns to, and the output is followed" {
    const p = try newPane();
    defer p.destroy();
    writeOnePrompt(p, 10, 0, false);
    const live = scrollOffset(p);
    try std.testing.expectEqual(@as(u64, 8), live);
    try std.testing.expect(!p.jump(.prompt_previous));
    try std.testing.expect(!p.jump(.prompt_next));
    try std.testing.expectEqual(live, scrollOffset(p));
    try std.testing.expect(p.jump(.top));
    try std.testing.expect(p.jump(.prompt_next));
    try std.testing.expectEqual(live, scrollOffset(p));
    // Neither a jump that went nowhere nor the one back to the live screen holds the viewport.
    try std.testing.expect(!p.jump(.prompt_next));
    p.write("\r\nout\r\nout");
    try std.testing.expectEqual(live + 2, scrollOffset(p));
}

test "jump: top is the oldest row and bottom the live screen, each without a scroll offset" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    p.surface_h = 288;
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    const live = scrollOffset(p);
    _ = p.pan(0, 30, 0, 0); // 2.5 rows back
    try std.testing.expect(p.jump(.top));
    try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
    try std.testing.expect(!p.jump(.top));
    _ = p.pan(0, -30, 0, 0);
    try std.testing.expect(p.scrollOffsetPx() != 0);
    try std.testing.expect(p.jump(.bottom));
    try std.testing.expectEqual(live, scrollOffset(p));
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
    try std.testing.expect(!p.jump(.bottom));
}

test "jump: the alternate screen has no history to move over" {
    const p = try newPane();
    defer p.destroy();
    writeMarkedShell(p);
    p.write("\x1b[?1049hfull screen");
    const row = scrollOffset(p);
    for ([_]Pane.Jump{ .prompt_previous, .prompt_next, .top, .bottom }) |to| {
        try std.testing.expect(!p.jump(to));
        try std.testing.expectEqual(row, scrollOffset(p));
    }
}

test "jump: top with no history leaves the viewport following the output" {
    const p = try newPane();
    defer p.destroy();
    p.resize(12, 3, 1, 1);
    p.write("one\r\ntwo");
    try std.testing.expect(!p.jump(.top));
    p.write("\r\nthree\r\nfour\r\nfive\r\nsix");
    // Six rows on a grid of three: the live screen starts at row 3.
    try std.testing.expectEqual(@as(u64, 3), scrollOffset(p));
}

test "jump: a cursor reveal that was waiting does not undo a jump into the history" {
    const p = try newPane();
    defer p.destroy();
    tallGrid(p);
    var i: usize = 0;
    while (i < 30) : (i += 1) p.write("line\r\n");
    p.pan_y = 84;
    p.reveal_ready_cursor = true; // a restored screen the render thread has not framed yet
    try std.testing.expect(p.jump(.top));
    try std.testing.expectEqual(@as(f32, 0), p.pan_y);
    // The next frame.
    p.lock.lock();
    p.clampPanLocked();
    p.lock.unlock();
    try std.testing.expectEqual(@as(f32, 0), p.pan_y);
}

test "jump: on a grid taller than the surface, top and bottom go to its ends from the same row too" {
    const p = try newPane();
    defer p.destroy();
    tallGrid(p);
    // No history: the oldest row and the live screen are the same viewport.
    p.write("first\x1b[10;1Hlast");
    p.pan_y = 84;
    p.wake = false;
    try std.testing.expect(p.jump(.top));
    try std.testing.expectEqual(@as(f32, 0), p.pan_y);
    try std.testing.expect(p.wake);
    p.wake = false;
    try std.testing.expect(!p.jump(.top));
    try std.testing.expect(!p.wake);
    try std.testing.expect(p.jump(.bottom));
    try std.testing.expectEqual(@as(f32, 84), p.pan_y);
    try std.testing.expect(p.wake);
    try std.testing.expect(!p.jump(.bottom));
    // With a history: the live screen panned to its first rows, then drawn off its row.
    var i: usize = 0;
    while (i < 30) : (i += 1) p.write("\r\nline");
    const live = scrollOffset(p);
    p.pan_y = 0;
    try std.testing.expect(p.jump(.bottom));
    try std.testing.expectEqual(live, scrollOffset(p));
    try std.testing.expectEqual(@as(f32, 84), p.pan_y);
    p.scroll_off = 4;
    try std.testing.expect(p.jump(.bottom));
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
    try std.testing.expectEqual(@as(f32, 84), p.pan_y);
    // The oldest row, panned to the grid's last rows.
    try std.testing.expect(p.jump(.top));
    p.pan_y = 84;
    try std.testing.expect(p.jump(.top));
    try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
    try std.testing.expectEqual(@as(f32, 0), p.pan_y);
}

test "jump: top on a padded grid with no surface height leaves the pan where it is" {
    const p = try newPane();
    defer p.destroy();
    tallGrid(p);
    p.setPaddingPx(8);
    p.surface_h = 0; // a pane no surface has been attached to
    p.write("first\x1b[10;1Hlast");
    p.wake = false;
    // The cell would be framed inside the padding, but there is no surface to frame it in.
    try std.testing.expect(!p.jump(.top));
    try std.testing.expectEqual(@as(f32, 0), p.pan_y);
    try std.testing.expect(!p.wake);
}

test "copy mode: Home and End move to the ends of the history, and Shift extends the selection there" {
    const p = try newPane();
    defer p.destroy();
    p.resize(12, 2, 1, 1);
    p.setFontSizePx(10);
    p.surface_w = 72;
    p.surface_h = 24;
    p.write("first\r\nsecond\r\nthird\r\nfourth\r\nfifth\r\nsixth");
    const live = scrollOffset(p);
    try std.testing.expect(p.copyModeKey(0, false));
    try expectSelected(p, "f"); // of "fifth", the first visible row
    // A plain Home moves the cursor to the first cell of the oldest row, and the viewport with it.
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_MOVE_HOME, false));
    try expectSelected(p, "f");
    try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
    // Shift+End keeps that anchor: everything to the end of the last row with text.
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_MOVE_END, true));
    try expectSelected(p, "first\nsecond\nthird\nfourth\nfifth\nsixth");
    try std.testing.expectEqual(live, scrollOffset(p));
    // From the middle, Shift+Home extends backwards to the first cell.
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_PAGE_UP, false));
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_MOVE_HOME, true));
    try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
    const back = try p.selectedText(std.testing.allocator);
    defer std.testing.allocator.free(back);
    try std.testing.expect(std.mem.startsWith(u8, back, "first\nsecond\n"));
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_ESCAPE, false));
    try std.testing.expectEqual(live, scrollOffset(p));
    try expectSelected(p, "");
}

test "word and both handles follow wrapped cells in padded, panned surface pixels" {
    const p = try newPane();
    defer p.destroy();
    p.resize(6, 3, 1, 1);
    p.setFontSizePx(10); // 6 x 12 px
    p.setPaddingPx(4);
    p.surface_w = 38;
    p.surface_h = 40;
    _ = p.pan(-2, -2, 0, 0); // grid origin (2, 2)
    p.write("a abcd한 z\r\nnext"); // abcd ends at the wrap; 한 spans the first two cells below
    p.selectWord(10, 16); // second half of 한
    try expectSelected(p, "abcd한");
    try std.testing.expectEqual([4]i32{ 14, 14, 14, 26 }, p.selectionBounds().?);
    const start_grip = p.moveSelectionHandle(true, 6, 16); // start on wide owner
    try expectSelected(p, "한");
    try std.testing.expectEqual(start_grip, p.selectionBounds());
    const moved = p.moveSelectionHandle(false, 12, 28); // through hard newline, ending at 'e'
    try expectSelected(p, "한 z\nne");
    try std.testing.expectEqual([4]i32{ 2, 26, 14, 38 }, moved.?);
    try std.testing.expectEqual(moved, p.selectionBounds());
    const crossed = p.moveSelectionHandle(false, 3, 3); // crossed start: collapse to the whole wide glyph
    try expectSelected(p, "한");
    try std.testing.expectEqual([4]i32{ 2, 26, 14, 26 }, crossed.?);
    try std.testing.expectEqual(crossed, p.selectionBounds());
}

test "a handle move answers with the range it left and nothing without a selection" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.resize(10, 2, 1, 1);
    p.surface_w = 60;
    p.surface_h = 24;
    p.write("one two");
    try std.testing.expect(p.moveSelectionHandle(false, 7, 14) == null);
    p.selectWord(7, 2);
    const before = p.selectionBounds();
    // No cell under the pointer: the range is the one left in place.
    try std.testing.expectEqual(before, p.moveSelectionHandle(false, std.math.nan(f32), 14));
    try std.testing.expectEqual(before, p.selectionBounds());
    const moved = p.moveSelectionHandle(false, 7, 14); // onto the row below
    try std.testing.expectEqual([4]i32{ 0, 12, 12, 24 }, moved.?);
    try std.testing.expectEqual(moved, p.selectionBounds());
    try expectSelected(p, "one two");
}

test "a blank press clears the selection without copying the screen" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.setPaddingPx(2);
    p.surface_w = 160;
    p.surface_h = 48;
    p.write("data  \u{3000}here");
    for ([_]f32{ 27, 45, 110, 0 }) |blank_x| { // space, wide space tail, unwritten cell, margin
        p.selectWord(3, 4);
        try std.testing.expect(p.hasSelection());
        p.selectWord(blank_x, 4);
        try std.testing.expect(!p.hasSelection());
        try std.testing.expect(p.selectionBounds() == null);
        try expectSelected(p, "");
    }
}

test "a wide character wrapped past the margin has handles on its glyph, not its spacer" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.resize(4, 2, 6, 12);
    p.surface_w = 24;
    p.surface_h = 24;
    p.write("ab 한 x"); // unused last column on row 0; 한 starts row 1
    p.selectWord(20, 2);
    try expectSelected(p, "한");
    try std.testing.expectEqual([4]i32{ 0, 24, 12, 24 }, p.selectionBounds().?);
    _ = p.moveSelectionHandle(true, 20, 14); // crossed end; still selects all of 한
    try expectSelected(p, "한");
    _ = p.moveSelectionHandle(true, 1, 2);
    _ = p.moveSelectionHandle(false, 20, 2); // spacer maps to the full wrapped glyph
    try expectSelected(p, "ab 한");
    try std.testing.expectEqual([4]i32{ 0, 12, 12, 24 }, p.selectionBounds().?);
}

test "selection tracks history and edits the viewport rather than the active grid" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.resize(10, 2, 1, 1);
    p.surface_w = 60;
    p.surface_h = 24;
    p.write("one\r\ntwo");
    p.selectWord(7, 2);
    p.write("\r\nthree");
    try std.testing.expect(p.selectionBounds() == null);
    try expectSelected(p, "one");
    _ = p.pan(0, 12, 0, 0);
    try std.testing.expectEqual([4]i32{ 0, 12, 18, 12 }, p.selectionBounds().?);
    _ = p.moveSelectionHandle(false, 7, 14);
    try expectSelected(p, "one\ntw");
    p.selectWord(7, 14);
    try expectSelected(p, "two");
    _ = try p.restoreSnapshot(stream);
    _ = p.moveSelectionHandle(true, 0, 0);
    try std.testing.expect(p.selectionBounds() == null);
    try expectSelected(p, "");
}

test "hasSelection: says whether copyText copies a selection or the screen" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    p.write("\x1b[2J\x1b[Habcdef ghijkl");
    // No selection: the text of the screen is all that copyText can give.
    try std.testing.expect(!p.hasSelection());
    p.selectWord(1, 2);
    try std.testing.expect(p.hasSelection());
    // Selecting a blank cell clears the selection.
    p.selectWord(6 * 6 + 1, 2);
    try std.testing.expect(!p.hasSelection());
    const text = try p.copyText(std.testing.allocator);
    defer std.testing.allocator.free(text);
    try std.testing.expectEqualStrings("abcdef ghijkl", text);
}

test "clearSelection: the selection goes and copyText copies the screen again" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    p.write("\x1b[2J\x1b[Habcdef ghijkl");
    p.selectWord(1, 2);
    try std.testing.expect(p.hasSelection());
    p.clearSelection();
    try std.testing.expect(!p.hasSelection());
    const text = try p.copyText(std.testing.allocator);
    defer std.testing.allocator.free(text);
    try std.testing.expectEqualStrings("abcdef ghijkl", text);
    // Without a selection it changes nothing.
    p.clearSelection();
    try std.testing.expect(!p.hasSelection());
}

test "theme does not crash" {
    const p = try newPane();
    defer p.destroy();
    p.setTheme(.{ .foreground = .{ 1, 2, 3 }, .background = .{ 4, 5, 6 }, .palette = &.{.{ 1, .{ 255, 0, 0 } }} });
}

test "layoutPreedit: Hangul takes two cells, Latin one, from the cursor" {
    var cells: [8]P.PreeditCell = undefined;
    const placed = P.layoutPreedit("안a녕", 3, 80, false, null, &cells);
    try std.testing.expectEqual(@as(usize, 3), placed.len);
    try std.testing.expectEqualStrings("안", placed[0].utf8);
    try std.testing.expectEqual(@as(u16, 3), placed[0].col);
    try std.testing.expectEqual(@as(u8, 2), placed[0].span);
    try std.testing.expectEqual(@as(u16, 5), placed[1].col);
    try std.testing.expectEqual(@as(u8, 1), placed[1].span);
    try std.testing.expectEqual(@as(u16, 6), placed[2].col);
    try std.testing.expectEqual(@as(u8, 2), placed[2].span);
}

test "layoutPreedit: a character that would cross the right edge, and what follows, is not placed" {
    var cells: [8]P.PreeditCell = undefined;
    // Columns 7 and 8 of 10 take 가; 나 would need 9 and 10, and the grid ends at 9.
    const placed = P.layoutPreedit("가나a", 7, 10, false, null, &cells);
    try std.testing.expectEqual(@as(usize, 1), placed.len);
    try std.testing.expectEqualStrings("가", placed[0].utf8);
    try std.testing.expectEqual(@as(usize, 0), P.layoutPreedit("가", 9, 10, false, null, &cells).len);
    try std.testing.expectEqual(@as(usize, 0), P.layoutPreedit("\xff", 0, 10, false, null, &cells).len);
}

test "layoutPreedit: an emoji outside the CJK blocks is wide, and a mark draws with its base" {
    var cells: [8]P.PreeditCell = undefined;
    const rocket = P.layoutPreedit("🚀한", 0, 80, false, null, &cells);
    try std.testing.expectEqual(@as(usize, 2), rocket.len);
    try std.testing.expectEqual(@as(u8, 2), rocket[0].span);
    try std.testing.expectEqual(@as(u16, 2), rocket[1].col);
    // e and a combining acute accent are one cell, drawn together.
    const accent = P.layoutPreedit("e\u{301}x", 0, 80, false, null, &cells);
    try std.testing.expectEqual(@as(usize, 2), accent.len);
    try std.testing.expectEqualStrings("e\u{301}", accent[0].utf8);
    try std.testing.expectEqual(@as(u16, 1), accent[1].col);
}

test "layoutPreedit: the composition takes the cells the terminal gives the same text" {
    const samples = [_][]const u8{ "🚀한", "안a녕", "👍🏽a", "e\u{301}x", "가✌️나", "🇰🇷한", "ｱ한" };
    for ([_]bool{ false, true }) |clustered| for (samples) |text| {
        const p = try newPane();
        defer p.destroy();
        if (clustered) p.write("\x1b[?2027h");
        p.write(text);
        var x: u16 = 0;
        _ = c.ghostty_terminal_get(p.term, c.GHOSTTY_TERMINAL_DATA_CURSOR_X, &x);
        var cells: [16]P.PreeditCell = undefined;
        const placed = P.layoutPreedit(text, 0, 80, clustered, null, &cells);
        const last = placed[placed.len - 1];
        std.testing.expectEqual(x, last.col + last.span) catch |e| {
            std.debug.print("{s} (mode 2027 {}): terminal {d}, preedit {d}\n", .{ text, clustered, x, last.col + last.span });
            return e;
        };
    };
}

test "layoutPreedit: only a joining cluster redraws its grid cell" {
    const Case = struct {
        prefix: []const u8,
        suffix: []const u8,
        merged: ?[]const u8,
        hidden: bool = false,
        legacy_span: ?u8 = null,
    };
    const cases = [_]Case{
        .{ .prefix = "✌", .suffix = "\u{fe0f}x", .merged = "✌️" },
        .{ .prefix = "👍", .suffix = "🏽x", .merged = "👍🏽" },
        .{ .prefix = "⌚", .suffix = "\u{fe0e}x", .merged = "⌚\u{fe0e}" },
        .{ .prefix = "🇰🇷", .suffix = "🇦x", .merged = null },
        .{ .prefix = "✌", .suffix = "x", .merged = null },
        .{ .prefix = "✌", .suffix = "\u{fe0f}x", .merged = null, .hidden = true },
        // A variation selector printed with 2027 off was stored, not applied.
        .{ .prefix = "❤\u{fe0f}", .legacy_span = 1, .suffix = "\u{301}x", .merged = "❤\u{fe0f}\u{301}" },
        .{ .prefix = "⌚\u{fe0e}", .legacy_span = 2, .suffix = "\u{301}x", .merged = "⌚\u{fe0e}\u{301}" },
        // A new spacing mark really does widen the stored narrow cell.
        .{ .prefix = "❤\u{fe0f}", .legacy_span = 1, .suffix = "\u{903}x", .merged = "❤\u{fe0f}\u{903}" },
    };
    for (cases) |sample| {
        const p = try newPane();
        defer p.destroy();
        p.write(if (sample.legacy_span != null) "\x1b[?2027l" else "\x1b[?2027h");
        if (sample.hidden) p.write("\x1b[8m");
        p.write(sample.prefix);
        if (sample.hidden) p.write("\x1b[0m");
        var x: u16 = undefined;
        try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_terminal_get(p.term, c.GHOSTTY_TERMINAL_DATA_CURSOR_X, &x));
        if (sample.legacy_span) |span| {
            try std.testing.expectEqual(@as(u16, span), x);
            p.write("\x1b[?2027h");
        }
        var grid: P.PreeditGrid = .{ .term = p.term, .row = 0, .cursor_x = x };
        var cells: [4]P.PreeditCell = undefined;
        const placed = P.layoutPreedit(sample.suffix, x, 80, true, &grid, &cells);
        try std.testing.expect(placed.len > 0);
        if (sample.merged) |merged| {
            try std.testing.expectEqualStrings(merged, placed[0].utf8);
            try std.testing.expectEqual(@as(u16, 0), placed[0].col);
        } else try std.testing.expect(placed[0].col >= x);
        if (sample.hidden) try std.testing.expectEqual(@as(usize, 1), placed.len);

        // Commit only after layout so it cannot see the new grid. Compare every
        // emitted glyph to the actual cell contents and width at its predicted column.
        p.write(sample.suffix);
        for (placed) |cell| {
            var ref: c.GhosttyGridRef = .{};
            const pt: c.GhosttyPoint = .{ .tag = c.GHOSTTY_POINT_TAG_VIEWPORT, .value = .{ .coordinate = .{ .x = cell.col, .y = 0 } } };
            try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_terminal_grid_ref(p.term, pt, &ref));
            var raw: c.GhosttyCell = undefined;
            var wide: c.GhosttyCellWide = undefined;
            try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_grid_ref_cell(&ref, &raw));
            try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_cell_get(raw, c.GHOSTTY_CELL_DATA_WIDE, &wide));
            try std.testing.expectEqual(@as(c.GhosttyCellWide, if (cell.span == 1) c.GHOSTTY_CELL_WIDE_NARROW else c.GHOSTTY_CELL_WIDE_WIDE), wide);
            var points: [8]u32 = undefined;
            var count: usize = undefined;
            try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_grid_ref_graphemes(&ref, &points, points.len, &count));
            var it = (try std.unicode.Utf8View.init(cell.utf8)).iterator();
            for (points[0..count]) |cp| try std.testing.expectEqual(cp, @as(u32, it.nextCodepoint() orelse return error.MissingCodepoint));
            try std.testing.expect(it.nextCodepoint() == null);
        }
        try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_terminal_get(p.term, c.GHOSTTY_TERMINAL_DATA_CURSOR_X, &x));
        const last = placed[placed.len - 1];
        try std.testing.expectEqual(x, last.col + last.span);
        try std.testing.expectEqualStrings("x", last.utf8);
    }
}

test "layoutPreedit: atlas keys distinguish suffixes beyond byte 79 and preserve short keys" {
    var atlas = Atlas.Atlas.init(std.testing.allocator);
    defer atlas.deinit();
    var buf: Renderer.GlyphKeyBuffer = undefined;
    var glyph: [81]u8 = undefined;
    glyph[0] = 'a';
    for (0..40) |i| @memcpy(glyph[1 + 2 * i ..][0..2], "\u{301}");
    _ = try atlas.put(Atlas.makeKey(&buf, &glyph, .{}), null, 0, 0, 0);
    @memcpy(glyph[79..], "\u{300}");
    try std.testing.expect(atlas.get(Atlas.makeKey(&buf, &glyph, .{})) == null);
    @memcpy(glyph[79..], "\u{301}");
    try std.testing.expect(atlas.get(Atlas.makeKey(&buf, &glyph, .{})) != null);
    try std.testing.expectEqualStrings("a\x01", Atlas.makeKey(&buf, "a", .{ .bold = true }));
}

test "setPreedit: stores the composition, cut at a whole code point, and wakes the renderer only on a change" {
    const p = try newPane();
    defer p.destroy();
    p.wake = false;
    try std.testing.expect(p.setPreedit("한"));
    try std.testing.expect(p.setPreedit("한글"));
    p.setPreeditVisible(true);
    try std.testing.expectEqualStrings("한글", p.preeditLocked());
    try std.testing.expect(p.wake);
    p.wake = false;
    _ = p.setPreedit("한글");
    try std.testing.expect(!p.wake);
    _ = p.setPreedit("");
    try std.testing.expectEqualStrings("", p.preeditLocked());
    try std.testing.expect(p.wake);
    // The cap is 256 bytes. 86 syllables of three bytes are 258: the 256th byte falls inside
    // the 86th, which goes whole, so 255 remain. One-byte text keeps all 256.
    var long: [258]u8 = undefined;
    for (0..86) |i| @memcpy(long[i * 3 ..][0..3], "가");
    _ = p.setPreedit(&long);
    p.setPreeditVisible(true);
    try std.testing.expectEqual(@as(usize, 255), p.preeditLocked().len);
    try std.testing.expect(std.unicode.utf8ValidateSlice(p.preeditLocked()));
    @memset(&long, 'a');
    _ = p.setPreedit(&long);
    p.setPreeditVisible(true);
    try std.testing.expectEqual(@as(usize, P.preedit_cap), p.preeditLocked().len);
    // Deleting the clipped suffix changes the IME input, even though every stored byte matches.
    try std.testing.expect(p.setPreedit(long[0..P.preedit_cap]));
    try std.testing.expectEqualStrings("", p.preeditLocked());
}

test "setPreedit: a composition is drawn only once the remote says it echoes typed text" {
    const p = try newPane();
    defer p.destroy();
    // A new composition waits for the answer: a password prompt must not show it even briefly.
    try std.testing.expect(p.setPreedit("ㅎ"));
    try std.testing.expectEqualStrings("", p.preeditLocked());
    p.setPreeditVisible(false);
    _ = p.setPreedit("하");
    try std.testing.expectEqualStrings("", p.preeditLocked());
    p.setPreeditVisible(true);
    try std.testing.expectEqualStrings("하", p.preeditLocked());
    // Even the next edit within this same composition needs fresh permission.
    try std.testing.expect(p.setPreedit("한"));
    try std.testing.expectEqualStrings("", p.preeditLocked());
    _ = p.setPreedit("");
    try std.testing.expect(p.setPreedit("ㄱ"));
    try std.testing.expectEqualStrings("", p.preeditLocked());
}

fn scrollOffset(p: *Pane) u64 {
    var bar: c.GhosttyTerminalScrollbar = .{};
    _ = c.ghostty_terminal_get(p.term, c.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &bar);
    return bar.offset;
}

test "pan: a downward drag scrolls back one row per cell height and keeps the remainder" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    p.surface_h = 288; // the 24-row grid fits, so a vertical drag only scrolls
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    const bottom = scrollOffset(p);
    try std.testing.expect(bottom > 5);

    _ = p.pan(0, 30, 0, 0); // 2.5 rows
    try std.testing.expectEqual(bottom - 2, scrollOffset(p));
    _ = p.pan(0, 6, 0, 0); // completes the third row
    try std.testing.expectEqual(bottom - 3, scrollOffset(p));
    _ = p.pan(0, -36, 0, 0);
    try std.testing.expectEqual(bottom, scrollOffset(p));
}

test "pan: a grid taller than the surface moves before scrollback does" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12, 24 rows = 288 px
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    const bottom = scrollOffset(p);
    p.surface_h = 188; // 100 px of the grid hidden below

    _ = p.pan(0, -60, 0, 0); // finger moves up, later rows come into view
    try std.testing.expectEqual(@as(f32, 60), p.pan_y);
    try std.testing.expectEqual(bottom, scrollOffset(p));
    _ = p.pan(0, -1000, 0, 0); // the last row is reachable; the rest of the drag has nowhere to go
    try std.testing.expectEqual(@as(f32, 100), p.pan_y);
    try std.testing.expectEqual(bottom, scrollOffset(p));

    _ = p.pan(0, 124, 0, 0); // back to the grid's top, then two rows into scrollback
    try std.testing.expectEqual(@as(f32, 0), p.pan_y);
    try std.testing.expectEqual(bottom - 2, scrollOffset(p));

    _ = p.pan(0, -60, 0, 0);
    p.setScale(0.5, false); // cell 3x6: the grid fits again
    try std.testing.expectEqual(@as(f32, 0), p.pan_y);
}

test "pan: sideways only when the grid is wider than the surface, clamped at both ends" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12, 80 columns = 480 px
    p.setPaddingPx(10); // content width 500

    p.surface_w = 600;
    _ = p.pan(-50, 0, 0, 0);
    try std.testing.expectEqual(@as(f32, 0), p.pan_x);

    p.surface_w = 300; // 200 px hidden
    _ = p.pan(-50, 0, 0, 0); // finger moves left, later columns come into view
    try std.testing.expectEqual(@as(f32, 50), p.pan_x);
    _ = p.pan(-1000, 0, 0, 0);
    try std.testing.expectEqual(@as(f32, 200), p.pan_x);
    _ = p.pan(1000, 0, 0, 0);
    try std.testing.expectEqual(@as(f32, 0), p.pan_x);
}

test "pointer scroll: sideways moves a grid wider than the surface, both ways at once, and keeps the history's part" {
    const p = try historyPane();
    defer p.destroy();
    p.setPaddingPx(10); // cell 6x12, 80 columns = 480 px, content 500
    p.surface_w = 300; // 200 px hidden

    // As a finger's drag: the finger moving left (a tilt wheel turned right) shows later columns, clamped at both ends.
    try std.testing.expect(p.pointerScrollBy(-50, 0, 0, 0) == null);
    try std.testing.expectEqual(@as(f32, 50), p.pan_x);
    _ = p.pointerScrollBy(-1000, 0, 0, 0);
    try std.testing.expectEqual(@as(f32, 200), p.pan_x);
    _ = p.pointerScrollBy(1000, 0, 0, 0);
    try std.testing.expectEqual(@as(f32, 0), p.pan_x);

    // Sideways alone leaves the history's place and what a slow wheel kept off the row.
    const bottom = scrollOffset(p);
    _ = p.pointerScroll(5, 0, 0); // at the newest line, 5 px towards older rows: kept
    try settle(p);
    try std.testing.expectEqual(@as(?f32, 5), p.pointer_off);
    _ = p.pointerScrollBy(-30, 0, 0, 0);
    try std.testing.expectEqual(@as(f32, 30), p.pan_x);
    try std.testing.expectEqual(bottom, scrollOffset(p));
    try std.testing.expectEqual(@as(?f32, 5), p.pointer_off);

    // Both ways at once: the sideways part is the grid's, the other the history's.
    _ = p.pointerScrollBy(-20, 48, 0, 0); // 20 px to the later columns; 5 kept and 43 px, four rows towards the older ones
    try std.testing.expectEqual(@as(f32, 50), p.pan_x);
    try std.testing.expectEqual(bottom - 4, scrollOffset(p));
}

test "pan: a drag of 2.5 rows is 2 rows and half a row's offset, and a drag back returns to the row" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    p.surface_h = 288;
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    const bottom = scrollOffset(p);

    _ = p.pan(0, 30, 0, 0);
    try std.testing.expectEqual(bottom - 2, scrollOffset(p));
    try std.testing.expectEqual(@as(f32, 6), p.scrollOffsetPx());
    try std.testing.expectEqual(@as(i32, 0), Pane.scrollRows(6, 12)); // half a row stays on this side
    try std.testing.expectEqual(@as(i32, 1), Pane.scrollRows(6.02, 12)); // a hair past half is the next row
    try std.testing.expectEqual(@as(i32, 0), Pane.scrollRows(-6, 12));
    try std.testing.expectEqual(@as(i32, -1), Pane.scrollRows(-6.02, 12));
    _ = p.pan(0, -6, 0, 0);
    try std.testing.expectEqual(bottom - 2, scrollOffset(p));
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
}

test "pan: the origin carries the offset" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.surface_h = 288;
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    _ = p.pan(0, 4, 0, 0);
    const at = p.originLocked();
    try std.testing.expectEqual(@as(f32, 4), at.y);
}

test "pan: a drag past either end leaves no offset" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.surface_h = 288;
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    _ = p.pan(0, -7, 0, 0); // at the newest line, pulling up
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
    while (scrollOffset(p) > 0) _ = p.pan(0, 240, 0, 0); // to the oldest line
    try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
    _ = p.pan(0, 5, 0, 0); // at the oldest line, pulling down
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
}

test "pan: the offset goes when the pane is resized, rescaled or restored" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.surface_h = 288;
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    _ = p.pan(0, 7, 0, 0);
    try std.testing.expect(p.scrollOffsetPx() != 0);
    p.setScale(0.5, false);
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
}

test "pan: the offset goes with the font size, the padding and a restored snapshot" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.surface_h = 288;
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    _ = p.pan(0, 7, 0, 0);
    try std.testing.expect(p.scrollOffsetPx() != 0);
    p.setFontSizePx(11);
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
    _ = p.pan(0, 7, 0, 0);
    try std.testing.expect(p.scrollOffsetPx() != 0);
    p.setPaddingPx(4);
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
    _ = p.pan(0, 7, 0, 0);
    try std.testing.expect(p.scrollOffsetPx() != 0);
    _ = try p.restoreSnapshot(stream);
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
}

test "pan: a selection picks the cells where they are drawn, with the offset" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    p.surface_h = 288;
    var i: usize = 0;
    while (i < 30) : (i += 1) p.write("line\r\n"); // history: without it the place cannot leave its rows
    p.write("ab\r\ncd");
    _ = p.pan(0, 4, 0, 0); // the rows are drawn 4 px lower
    const o = p.originLocked();
    try std.testing.expectEqual(@as(f32, 4), o.y);
    // 'ab' is drawn 4 px lower, in the second row from the bottom: narrow selection to 'b'.
    p.selectWord(7, 4 + 22 * 12 + 11);
    _ = p.moveSelectionHandle(true, 7, 4 + 22 * 12 + 11);
    try expectSelected(p, "b");
}

test "pan: asked a thousand times inside the wait, the step wants no frame and the offset stays" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.surface_h = 288;
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    _ = p.pan(0, 4, 0, 0);
    const t0 = P.monoNow();
    const ms = std.time.ns_per_ms;
    var wanted: usize = 0;
    var asks: usize = 0;
    while (asks < 1000) : (asks += 1) {
        if (p.scrollStep(t0 + 100 * ms)) wanted += 1;
    }
    try std.testing.expectEqual(@as(f32, 4), p.scrollOffsetPx()); // it rests by the clock, never because frames passed
    try std.testing.expectEqual(@as(usize, 0), wanted); // and wants no frame while it waits
}

test "pan: the offset rests on rows 150 ms after the last pan, over 100 ms" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.surface_h = 288;
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    _ = p.pan(0, 4, 0, 0);
    const t0 = P.monoNow();
    const ms = std.time.ns_per_ms;
    try std.testing.expect(!p.scrollStep(t0 + 100 * ms)); // it waits for the 150 ms, and wants no frame meanwhile
    try std.testing.expectEqual(@as(f32, 4), p.scrollOffsetPx());
    try std.testing.expect(p.scrollStep(t0 + 150 * ms + 50 * ms)); // easing: each frame asks for the next
    const midway = p.scrollOffsetPx();
    try std.testing.expect(midway > 0 and midway < 4);
    try std.testing.expect(!p.scrollStep(t0 + 150 * ms + 100 * ms));
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
}

test "pan: a pan during the settle goes on from where it is" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.surface_h = 288;
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    _ = p.pan(0, 4, 0, 0);
    const t0 = P.monoNow();
    _ = p.scrollStep(t0 + 200 * std.time.ns_per_ms); // easing
    _ = p.pan(0, 1, 0, 0); // the finger again, while it eases
    try std.testing.expect(p.scrollOffsetPx() >= 2.5 and p.scrollOffsetPx() <= 3.2); // from where it was (2), not from 0 or 4
    const t1 = P.monoNow();
    try std.testing.expect(!p.scrollStep(t1)); // and the wait starts over: no frame until it is due
    try std.testing.expect(p.scrollStep(t1 + 200 * std.time.ns_per_ms)); // then it eases on, from there
    const onward = p.scrollOffsetPx();
    try std.testing.expect(onward > 0 and onward < 3);
}

test "pan: a clock that stands still while the offset eases ends the settle by its frame cap" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.surface_h = 288;
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    _ = p.pan(0, 4, 0, 0);
    const t0 = P.monoNow();
    var wanted = true;
    var frames: usize = 0;
    const ms = std.time.ns_per_ms;
    const stuck = t0 + 200 * ms; // 50 ms into the easing, for good
    while (wanted and frames < 100) : (frames += 1) wanted = p.scrollStep(stuck); // time stands still
    try std.testing.expect(!wanted);
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
}

test "pan: the render thread waits only until the offset's settle is due" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.surface_h = 288;
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    const t0 = P.monoNow();
    const ms: u64 = std.time.ns_per_ms;
    try std.testing.expectEqual(@as(?u64, null), p.scrollWait(t0)); // at rest nothing is due
    _ = p.pan(0, 4, 0, 0);
    const t1 = P.monoNow();
    const left = p.scrollWait(t1 + 100 * ms).?;
    try std.testing.expect(left > 49 * ms and left <= 50 * ms); // the time left of the 150 ms wait
    try std.testing.expectEqual(@as(?u64, 0), p.scrollWait(t1 + 150 * ms)); // due now
    _ = p.scrollStep(t1 + 200 * ms); // easing: every frame is due at once
    try std.testing.expectEqual(@as(?u64, 0), p.scrollWait(t1 + 200 * ms));
    _ = p.scrollStep(t1 + 250 * ms); // rested
    try std.testing.expectEqual(@as(?u64, null), p.scrollWait(t1 + 300 * ms));
}

/// A pane of 12 px rows with a hundred lines of history, the grid fitting its surface.
fn historyPane() !*Pane {
    const p = try newPane();
    p.setFontSizePx(10); // cell 6x12
    p.surface_h = 288;
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    return p;
}

/// Well past the wait and the settle since the last pan: the picture is back on its rows.
fn settle(p: *Pane) !void {
    _ = p.scrollStep(P.monoNow() + 400 * std.time.ns_per_ms);
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
}

test "pointer scroll: parts under half a row, each after the last has settled, add up to rows both ways" {
    const p = try historyPane();
    defer p.destroy();
    const bottom = scrollOffset(p);
    // 5 px a part, of 12 px rows: twelve parts are five rows.
    for (0..12) |_| {
        try std.testing.expect(p.pointerScroll(5, 0, 0) == null);
        try settle(p);
    }
    try std.testing.expectEqual(bottom - 5, scrollOffset(p));
    for (0..12) |_| {
        _ = p.pointerScroll(-5, 0, 0);
        try settle(p);
    }
    try std.testing.expectEqual(bottom, scrollOffset(p));
}

test "pan: a finger's parts under half a row, each after the last has settled, scroll no row" {
    const p = try historyPane();
    defer p.destroy();
    const bottom = scrollOffset(p);
    for (0..12) |_| {
        _ = p.pan(0, 5, 0, 0);
        try std.testing.expectEqual(@as(f32, 5), p.scrollOffsetPx());
        try settle(p); // let go, the pane is on the nearer row: the one it was on
    }
    try std.testing.expectEqual(bottom, scrollOffset(p));
}

test "pointer scroll: the picture moves and settles as under a finger, and the next part goes on from where the last left the place" {
    const p = try historyPane();
    defer p.destroy();
    const bottom = scrollOffset(p);
    const ms = std.time.ns_per_ms;
    _ = p.pointerScroll(4, 0, 0);
    try std.testing.expectEqual(@as(f32, 4), p.scrollOffsetPx());
    const t0 = P.monoNow();
    try std.testing.expect(!p.scrollStep(t0 + 100 * ms)); // the same wait
    try std.testing.expect(p.scrollStep(t0 + 200 * ms)); // and the same easing
    try std.testing.expect(p.scrollOffsetPx() > 0 and p.scrollOffsetPx() < 4);
    _ = p.pointerScroll(1, 0, 0); // while it eases: from 4, not from where the picture is
    try std.testing.expectEqual(@as(f32, 5), p.scrollOffsetPx());
    try settle(p);
    _ = p.pointerScroll(2, 0, 0); // 7 px: past half a row
    try std.testing.expectEqual(bottom - 1, scrollOffset(p));
    try std.testing.expectEqual(@as(f32, -5), p.scrollOffsetPx());
}

test "pointer scroll: notches of a row's part keep their sum however far apart" {
    const p = try historyPane();
    defer p.destroy();
    const bottom = scrollOffset(p);
    // 44 px a notch, 3 2/3 rows: the nearer row each time, so 4, 3 and 4 rows, 11 for the three.
    _ = p.pointerScroll(44, 0, 0);
    try std.testing.expectEqual(bottom - 4, scrollOffset(p));
    try settle(p);
    _ = p.pointerScroll(44, 0, 0);
    try std.testing.expectEqual(bottom - 7, scrollOffset(p));
    try settle(p);
    _ = p.pointerScroll(44, 0, 0);
    try std.testing.expectEqual(bottom - 11, scrollOffset(p));
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
}

test "pointer scroll: a turn the other way takes back what the last one left" {
    const p = try historyPane();
    defer p.destroy();
    _ = p.pointerScroll(36, 0, 0); // three rows back, away from both ends
    const at = scrollOffset(p);
    _ = p.pointerScroll(5, 0, 0);
    try settle(p);
    _ = p.pointerScroll(-5, 0, 0); // back where it began
    try settle(p);
    _ = p.pointerScroll(-5, 0, 0);
    try settle(p);
    try std.testing.expectEqual(at, scrollOffset(p)); // 5 px the other way: no row yet
    _ = p.pointerScroll(-5, 0, 0);
    try std.testing.expectEqual(at + 1, scrollOffset(p));
}

test "pointer scroll: a finger's drag starts from the picture, and drops what the pointer left" {
    const p = try historyPane();
    defer p.destroy();
    const bottom = scrollOffset(p);
    _ = p.pointerScroll(5, 0, 0);
    try settle(p);
    _ = p.pan(0, 5, 0, 0); // 5 px from the row the pane rests on, not 10
    try std.testing.expectEqual(@as(f32, 5), p.scrollOffsetPx());
    try std.testing.expectEqual(bottom, scrollOffset(p));
    try settle(p);
    _ = p.pointerScroll(5, 0, 0); // and the pointer starts over after it
    try std.testing.expectEqual(@as(f32, 5), p.scrollOffsetPx());
    try std.testing.expectEqual(bottom, scrollOffset(p));
}

test "pointer scroll: before a finger's drag has settled it goes on from the picture" {
    const p = try historyPane();
    defer p.destroy();
    _ = p.pan(0, 4, 0, 0);
    _ = p.pointerScroll(1, 0, 0);
    try std.testing.expectEqual(@as(f32, 5), p.scrollOffsetPx());
}

test "pointer scroll: what a grid taller than the surface takes whole leaves the history's part as it is" {
    const p = try historyPane();
    defer p.destroy();
    const bottom = scrollOffset(p);
    p.surface_h = 188; // 100 px of the grid hidden below
    _ = p.pointerScroll(5, 0, 0); // the grid is at its top: the history's
    try std.testing.expectEqual(@as(f32, 5), p.scrollOffsetPx());
    try settle(p);
    _ = p.pointerScroll(-3, 0, 0); // the grid moves, and the picture stays on its rows
    try std.testing.expectEqual(@as(f32, 3), p.pan_y);
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
    _ = p.pointerScroll(8, 0, 0); // 3 px back to the grid's top, and 5 more of the history: 10 with the first
    try std.testing.expectEqual(@as(f32, 0), p.pan_y);
    try std.testing.expectEqual(bottom - 1, scrollOffset(p));
}

test "pointer scroll: an end of the history keeps nothing of a turn past it" {
    const p = try historyPane();
    defer p.destroy();
    const bottom = scrollOffset(p);
    for (0..3) |_| {
        _ = p.pointerScroll(-5, 0, 0); // at the newest line, towards later rows
        try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx());
    }
    _ = p.pointerScroll(5, 0, 0); // nothing to take back first
    try std.testing.expectEqual(@as(f32, 5), p.scrollOffsetPx());
    try settle(p);
    _ = p.pointerScroll(5, 0, 0);
    try std.testing.expectEqual(bottom - 1, scrollOffset(p));
    while (scrollOffset(p) > 0) _ = p.pointerScroll(240, 0, 0); // to the oldest line
    try settle(p);
    _ = p.pointerScroll(5, 0, 0);
    try settle(p);
    _ = p.pointerScroll(-5, 0, 0);
    try std.testing.expectEqual(@as(f32, -5), p.scrollOffsetPx());
}

test "pointer scroll: a jump, a copy mode key, other cells and a restored snapshot drop what it left" {
    const p = try historyPane();
    defer p.destroy();
    const bottom = scrollOffset(p);
    _ = p.pointerScroll(36, 0, 0);
    _ = p.pointerScroll(5, 0, 0);
    try settle(p);
    try std.testing.expect(p.jump(.bottom)); // Scroll to Bottom
    _ = p.pointerScroll(5, 0, 0);
    try std.testing.expectEqual(@as(f32, 5), p.scrollOffsetPx());
    try std.testing.expectEqual(bottom, scrollOffset(p));
    try settle(p);
    try std.testing.expect(p.jump(.top));
    _ = p.pointerScroll(-5, 0, 0);
    try std.testing.expectEqual(@as(f32, -5), p.scrollOffsetPx());
    try std.testing.expectEqual(@as(u64, 0), scrollOffset(p));
    try settle(p);

    try std.testing.expect(p.copyModeKey(0, false));
    try std.testing.expectEqual(@as(?f32, null), p.pointer_off);
    // In copy mode a wheel goes on, and Esc is the end of it: it leaves no part behind.
    _ = p.pointerScroll(5, 0, 0);
    try std.testing.expect(p.pointer_off != null);
    try std.testing.expect(p.copyModeKey(Keys.KEYCODE_ESCAPE, false));
    try std.testing.expectEqual(@as(?f32, null), p.pointer_off);

    _ = p.pointerScroll(5, 0, 0);
    try settle(p);
    p.resize(40, 20, 6, 12); // the server divides the lines anew
    try std.testing.expectEqual(@as(?f32, null), p.pointer_off);
    _ = p.pointerScroll(5, 0, 0);
    try settle(p);
    p.setFontSizePx(11); // cell 7x14: 10 px would be a row
    p.surface_h = 400; // the taller grid fits
    _ = p.pointerScroll(5, 0, 0);
    try std.testing.expectEqual(@as(f32, 5), p.scrollOffsetPx());
    try settle(p);
    p.setPaddingPx(4);
    try std.testing.expectEqual(@as(?f32, null), p.pointer_off);
    _ = p.pointerScroll(5, 0, 0);
    try settle(p);
    p.setScale(0.5, false);
    try std.testing.expectEqual(@as(?f32, null), p.pointer_off);
    p.setScale(1, false);
    _ = p.pointerScroll(5, 0, 0);
    try settle(p);
    _ = try p.restoreSnapshot(stream);
    try std.testing.expectEqual(@as(?f32, null), p.pointer_off);
}

test "pointer scroll: a find that moves the viewport drops what it left" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    p.surface_h = 288;
    var buf: [32]u8 = undefined;
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write(try std.fmt.bufPrint(&buf, "row {d}\r\n", .{i}));
    _ = p.pointerScroll(5, 0, 0); // at the newest line, 5 px towards older rows: kept
    try settle(p);
    try std.testing.expectEqual(@as(?f32, 5), p.pointer_off);
    const before = scrollOffset(p);
    _ = try p.find("row 7", -1, 0, 0);
    try std.testing.expect(scrollOffset(p) != before); // the match is far off the screen
    try std.testing.expectEqual(@as(?f32, null), p.pointer_off);
    const found = scrollOffset(p);
    _ = p.pointerScroll(2, 0, 0); // 2 px alone are no row
    try std.testing.expectEqual(found, scrollOffset(p));
}

test "pointer scroll: a program that takes the mouse and the alternate screen get whole rows, and the history's part does not outlast them" {
    const p = try historyPane();
    defer p.destroy();
    const bottom = scrollOffset(p);
    _ = p.pointerScroll(5, 0, 0);
    try settle(p);
    p.write("\x1b[?1049h\x1b[?1007h");
    try std.testing.expect(p.pointerScroll(6, 4, 4) == null); // half a row waits unseen, as a finger's does
    try std.testing.expectEqualStrings("\x1b[A", p.pointerScroll(6, 4, 4).?.event.cursor);
    p.write("\x1b[?1049l");
    _ = p.pointerScroll(5, 0, 0); // back in the history: 5 px, not 10
    try std.testing.expectEqual(@as(f32, 5), p.scrollOffsetPx());
    try std.testing.expectEqual(bottom, scrollOffset(p));
    try settle(p);
    p.write("\x1b[?1000h");
    const wheel = p.pointerScroll(24, 15, 39).?;
    try std.testing.expectEqual(@as(u16, 2), wheel.count);
    try std.testing.expectEqual(@as(i8, -1), wheel.event.wheel.delta_y);
    try std.testing.expectEqual(@as(?f32, null), p.pointer_off);
}

test "pan: a selection in the band above the viewport selects the row it shows" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    p.surface_h = 288;
    var line: [3]u8 = undefined;
    var i: usize = 0;
    while (i < 30) : (i += 1) {
        line = .{ 'a' + @as(u8, @intCast(i % 26)), '\r', '\n' };
        p.write(&line);
    }
    _ = p.pan(0, 24, 0, 0); // two rows back: the viewport's top is line 5 ('f')
    _ = p.pan(0, 4, 0, 0); // and 4 px lower: the band above the viewport shows line 4 ('e')
    p.selectWord(1, 1);
    try expectSelected(p, "e");
}

test "pan: a selection in the band below the viewport selects the row it shows" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    p.surface_h = 288;
    var line: [3]u8 = undefined;
    var i: usize = 0;
    while (i < 30) : (i += 1) {
        line = .{ 'a' + @as(u8, @intCast(i % 26)), '\r', '\n' };
        p.write(&line);
    }
    _ = p.pan(0, 24, 0, 0); // two rows back: the viewport's last row is line 28 ('c')
    _ = p.pan(0, -4, 0, 0); // and 4 px higher: the band below the viewport shows line 29 ('d')
    p.selectWord(1, 285);
    try expectSelected(p, "d");
}

test "pan: a selection handle dragged below the grid holds at the last row" {
    const p = try newPane();
    defer p.destroy();
    p.resize(6, 3, 1, 1); // a 6x3 grid: the last row is one drag away
    p.setFontSizePx(10); // cell 6x12
    p.write("ab\r\ncd\r\nlast");
    // A selection on "ab" (row 0, drawn at y 0..12).
    p.selectWord(1, 1);
    try expectSelected(p, "ab");
    // The end handle, dragged below the grid, extends to the last row's last cell.
    _ = p.moveSelectionHandle(false, 20, 400);
    try expectSelected(p, "ab\ncd\nlast");
}

test "pan: a selection handle in the band above the viewport extends to the row it shows" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    p.surface_h = 288;
    var line: [3]u8 = undefined;
    var i: usize = 0;
    while (i < 30) : (i += 1) {
        line = .{ 'a' + @as(u8, @intCast(i % 26)), '\r', '\n' };
        p.write(&line);
    }
    _ = p.pan(0, 24, 0, 0); // two rows back: the viewport's top is line 5 ('f')
    _ = p.pan(0, 4, 0, 0); // and 4 px lower: the band above shows line 4 ('e')
    p.selectWord(1, 10);
    try expectSelected(p, "f");
    _ = p.moveSelectionHandle(true, 1, 1); // the start handle, in the band above: the row it shows
    try expectSelected(p, "e\nf");
}

test "pan: a thousand ordinary frames of an unchanged size leave the offset alone" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.surface_h = 288;
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    _ = p.pan(0, 4, 0, 0);
    var frames: usize = 0;
    while (frames < 1000) : (frames += 1) {
        try std.testing.expectEqual(.keep, Renderer.retakeSize(640, 400, 640, 400, false));
        try std.testing.expectEqual(@as(f32, 4), p.scrollOffsetPx()); // the frame keeps it
    }
}

test "fitGrid: the cells that fit the surface less the padding on both sides" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    try std.testing.expectEqual(Pane.Fit{ .cols = 100, .rows = 30, .cell_w = 6, .cell_h = 12 }, p.fitGrid(600, 360));
    // A partial cell at the right or bottom edge does not count.
    try std.testing.expectEqual(Pane.Fit{ .cols = 100, .rows = 30, .cell_w = 6, .cell_h = 12 }, p.fitGrid(605, 371));

    // 10 px on every side: 580 x 340 px are left for the grid.
    p.setPaddingPx(10);
    try std.testing.expectEqual(Pane.Fit{ .cols = 96, .rows = 28, .cell_w = 6, .cell_h = 12 }, p.fitGrid(600, 360));
    // Half pixels count on both sides: 2 x 10.5 leaves 579 px, 96 columns and a rest.
    p.setPaddingPx(10.5);
    try std.testing.expectEqual(@as(u16, 96), p.fitGrid(600, 360).cols);
    try std.testing.expectEqual(@as(u16, 96), p.fitGrid(597, 360).cols);
    try std.testing.expectEqual(@as(u16, 95), p.fitGrid(596, 360).cols);
}

test "fitGrid: the pinch scale and the line height change the cell, and so the grid" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    p.setScale(2, false); // cell 12x24
    try std.testing.expectEqual(Pane.Fit{ .cols = 50, .rows = 15, .cell_w = 12, .cell_h = 24 }, p.fitGrid(600, 360));
    p.setScale(0.5, false); // cell 3x6
    try std.testing.expectEqual(Pane.Fit{ .cols = 200, .rows = 60, .cell_w = 3, .cell_h = 6 }, p.fitGrid(600, 360));
    p.setScale(1, false);
    p.setFont(1.5); // cell 6x15
    try std.testing.expectEqual(Pane.Fit{ .cols = 100, .rows = 24, .cell_w = 6, .cell_h = 15 }, p.fitGrid(600, 360));
}

test "fitGrid: a surface smaller than one cell, or than its padding, is 1 x 1" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    try std.testing.expectEqual(Pane.Fit{ .cols = 1, .rows = 1, .cell_w = 6, .cell_h = 12 }, p.fitGrid(5, 11));
    try std.testing.expectEqual(Pane.Fit{ .cols = 1, .rows = 1, .cell_w = 6, .cell_h = 12 }, p.fitGrid(0, 0));
    // The padding alone is wider than the surface.
    p.setPaddingPx(256);
    try std.testing.expectEqual(Pane.Fit{ .cols = 1, .rows = 1, .cell_w = 6, .cell_h = 12 }, p.fitGrid(300, 500));
    try std.testing.expectEqual(@as(u16, 1), p.fitGrid(512 + 6, 512 + 12).cols);
    try std.testing.expectEqual(@as(u16, 2), p.fitGrid(512 + 12, 512 + 24).rows);
    // More cells than a terminal can have.
    p.setPaddingPx(0);
    p.setFontSizePx(4);
    p.setScale(0.25, false); // cell 1x2
    try std.testing.expectEqual(@as(u16, 65535), p.fitGrid(1_000_000, 10).cols);
}

test "selection maps through padding and pan to the cell under the finger" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    p.setPaddingPx(10);
    p.surface_w = 300;
    p.write("\x1b[2J\x1b[Habcdef ghijkl");
    _ = p.pan(-12, 0, 0, 0); // grid origin moves to x = 10 - 12 = -2
    // Column c (index 2) spans x = 10..16. Select from c to e.
    p.selectWord(11, 12);
    _ = p.moveSelectionHandle(true, 11, 12);
    _ = p.moveSelectionHandle(false, -2 + 4 * 6 + 5, 12);
    const text = try p.copyText(std.testing.allocator);
    defer std.testing.allocator.free(text);
    try std.testing.expectEqualStrings("cde", text);
}

test "encodeKey" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;
    try std.testing.expectEqualStrings("\r", p.encodeKey(&out, Keys.KEYCODE_ENTER, 0, 0, 0));
    try std.testing.expectEqualStrings("\x03", p.encodeKey(&out, Keys.KEYCODE_A + 2, Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[A", p.encodeKey(&out, Keys.KEYCODE_DPAD_UP, 0, 0, 0));
    try std.testing.expectEqualStrings("a", p.encodeKey(&out, Keys.KEYCODE_A, 0, 'a', 0));
    try std.testing.expectEqualStrings("A", p.encodeKey(&out, Keys.KEYCODE_A, Keys.META_SHIFT_ON, 'A', 0));
    try std.testing.expectEqualStrings("\x1ba", p.encodeKey(&out, Keys.KEYCODE_A, Keys.META_ALT_ON, 'a', 0));
    try std.testing.expectEqualStrings("\x7f", p.encodeKey(&out, Keys.KEYCODE_DEL, 0, 0, 0));
    try std.testing.expectEqualStrings("\t", p.encodeKey(&out, Keys.KEYCODE_TAB, 0, 0, 0));
    try std.testing.expectEqualStrings("\x1b", p.encodeKey(&out, Keys.KEYCODE_ESCAPE, 0, 0, 0));
    const function_keys = [_][]const u8{
        "\x1bOP",   "\x1bOQ",   "\x1bOR",   "\x1bOS",   "\x1b[15~", "\x1b[17~",
        "\x1b[18~", "\x1b[19~", "\x1b[20~", "\x1b[21~", "\x1b[23~", "\x1b[24~",
    };
    for (function_keys, 0..) |expected, index| {
        const code = Keys.KEYCODE_F1 + @as(i32, @intCast(index));
        try std.testing.expectEqualStrings(expected, p.encodeKey(&out, code, 0, 0, 0));
    }
    try std.testing.expectEqualStrings("\x1b[1;5C", p.encodeKey(&out, Keys.KEYCODE_DPAD_RIGHT, Keys.META_CTRL_ON, 0, 0));
    // The key bar's Space (#213) is sent with its character; with none it would type nothing.
    try std.testing.expectEqualStrings(" ", p.encodeKey(&out, Keys.KEYCODE_SPACE, 0, ' ', 0));
    try std.testing.expectEqualStrings(" ", p.encodeKey(&out, Keys.KEYCODE_SPACE, Keys.META_SHIFT_ON, ' ', 0));
    try std.testing.expectEqualStrings("\x00", p.encodeKey(&out, Keys.KEYCODE_SPACE, Keys.META_CTRL_ON, ' ', 0));
    try std.testing.expectEqualStrings("\x1b ", p.encodeKey(&out, Keys.KEYCODE_SPACE, Keys.META_ALT_ON, ' ', 0));
    try std.testing.expectEqualStrings("", p.encodeKey(&out, Keys.KEYCODE_A, 0, 'a', 1));
    // Application cursor mode (DECCKM) is honored.
    p.write("\x1b[?1h");
    try std.testing.expectEqualStrings("\x1bOA", p.encodeKey(&out, Keys.KEYCODE_DPAD_UP, 0, 0, 0));
}

test "encodeKey: mode 9001 encodes the five Rex keys as win32 records, and off uses legacy or Kitty" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;
    const ctrl_shift = Keys.META_CTRL_ON | Keys.META_SHIFT_ON;

    // With mode 9001 off, the five keys keep their legacy encoding.
    try std.testing.expectEqualStrings("\x1b[27;5;13~", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[27;2;13~", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_SHIFT_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[27;5;9~", p.encodeKey(&out, Keys.KEYCODE_TAB, Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("", p.encodeKey(&out, Keys.KEYCODE_BREAK, 0, 0, 0));
    try std.testing.expectEqualStrings("", p.encodeKey(&out, Keys.KEYCODE_BREAK, Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("\x01", p.encodeKey(&out, Keys.KEYCODE_A, ctrl_shift, 0, 0));
    try std.testing.expectEqualStrings("\x01", p.encodeKey(&out, Keys.KEYCODE_A, ctrl_shift, 'A', 0));
    try std.testing.expectEqualStrings("", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_CTRL_ON, 0, 1));

    // Kitty keyboard mode with mode 9001 off: Enter, Tab and letters stay as before,
    // while mapping KEYCODE_BREAK to Pause (#901) also emits Kitty 57362u records.
    p.write("\x1b[>1u");
    try std.testing.expectEqualStrings("\x1b[13;5u", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[13;2u", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_SHIFT_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[9;5u", p.encodeKey(&out, Keys.KEYCODE_TAB, Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[97;6u", p.encodeKey(&out, Keys.KEYCODE_A, ctrl_shift, 0, 0));
    try std.testing.expectEqualStrings("\x1b[57362u", p.encodeKey(&out, Keys.KEYCODE_BREAK, 0, 0, 0));
    try std.testing.expectEqualStrings("\x1b[57362;5u", p.encodeKey(&out, Keys.KEYCODE_BREAK, Keys.META_CTRL_ON, 0, 0));
    p.write("\x1b[<u");

    // Mode 9001 on: each of the five Rex keys encodes as a win32 key record
    // (`CSI Vk ; Sc ; Uc ; Kd ; Cs ; Rc _`), matching libghostty-vt 1.1.0.
    p.write("\x1b[?9001h");
    // Ctrl+Enter: VK_RETURN(13), sc 28, LF(10), left_ctrl(8).
    try std.testing.expectEqualStrings("\x1b[13;28;10;1;8;1_", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[13;28;10;1;8;1_", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_CTRL_ON, '\n', 0));
    try std.testing.expectEqualStrings("\x1b[13;28;10;1;8;1_", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_CTRL_ON, 0, 2));
    try std.testing.expectEqualStrings("\x1b[13;28;10;0;8;1_", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_CTRL_ON, 0, 1));
    // Shift+Enter: VK_RETURN(13), sc 28, CR(13), shift(16).
    try std.testing.expectEqualStrings("\x1b[13;28;13;1;16;1_", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_SHIFT_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[13;28;13;1;16;1_", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_SHIFT_ON, '\r', 0));
    try std.testing.expectEqualStrings("\x1b[13;28;13;0;16;1_", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_SHIFT_ON, 0, 1));
    // Ctrl+Tab: VK_TAB(9), sc 15, uc 0, left_ctrl(8).
    try std.testing.expectEqualStrings("\x1b[9;15;0;1;8;1_", p.encodeKey(&out, Keys.KEYCODE_TAB, Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[9;15;0;1;8;1_", p.encodeKey(&out, Keys.KEYCODE_TAB, Keys.META_CTRL_ON, '\t', 0));
    try std.testing.expectEqualStrings("\x1b[9;15;0;0;8;1_", p.encodeKey(&out, Keys.KEYCODE_TAB, Keys.META_CTRL_ON, 0, 1));
    // Ctrl+Break: VK_CANCEL(3), sc 0x46(70), uc 3, enhanced(256)|left_ctrl(8)=264;
    // Pause alone stays VK_PAUSE(19), sc 69, uc 0, cs 0.
    try std.testing.expectEqualStrings("\x1b[19;69;0;1;0;1_", p.encodeKey(&out, Keys.KEYCODE_BREAK, 0, 0, 0));
    try std.testing.expectEqualStrings("\x1b[3;70;3;1;264;1_", p.encodeKey(&out, Keys.KEYCODE_BREAK, Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[3;70;3;0;264;1_", p.encodeKey(&out, Keys.KEYCODE_BREAK, Keys.META_CTRL_ON, 0, 1));
    // Ctrl+Shift+letter: VK_A(65), sc 30, uc 1, shift(16)|left_ctrl(8)=24, with or without unicode.
    try std.testing.expectEqualStrings("\x1b[65;30;1;1;24;1_", p.encodeKey(&out, Keys.KEYCODE_A, ctrl_shift, 0, 0));
    try std.testing.expectEqualStrings("\x1b[65;30;1;1;24;1_", p.encodeKey(&out, Keys.KEYCODE_A, ctrl_shift, 'A', 0));
    try std.testing.expectEqualStrings("\x1b[65;30;1;0;24;1_", p.encodeKey(&out, Keys.KEYCODE_A, ctrl_shift, 0, 1));
    try std.testing.expectEqualStrings("\x1b[67;46;3;1;24;1_", p.encodeKey(&out, Keys.KEYCODE_A + 2, ctrl_shift, 0, 0));

    // Kitty keyboard flags take precedence while mode 9001 stays set, and
    // popping Kitty resumes win32 records.
    p.write("\x1b[>1u");
    try std.testing.expectEqualStrings("\x1b[13;5u", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[97;6u", p.encodeKey(&out, Keys.KEYCODE_A, ctrl_shift, 0, 0));
    p.write("\x1b[<u");
    try std.testing.expectEqualStrings("\x1b[13;28;10;1;8;1_", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_CTRL_ON, 0, 0));

    // Mode 9001 off again: `set_from_terminal` resets the option, so keys
    // return to legacy and Kitty bytes and releases produce nothing.
    p.write("\x1b[?9001l");
    try std.testing.expectEqualStrings("\x1b[27;5;13~", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[27;2;13~", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_SHIFT_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[27;5;9~", p.encodeKey(&out, Keys.KEYCODE_TAB, Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("", p.encodeKey(&out, Keys.KEYCODE_BREAK, Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("\x01", p.encodeKey(&out, Keys.KEYCODE_A, ctrl_shift, 0, 0));
    try std.testing.expectEqualStrings("\x01", p.encodeKey(&out, Keys.KEYCODE_A, ctrl_shift, 'A', 0));
    try std.testing.expectEqualStrings("A", p.encodeKey(&out, Keys.KEYCODE_A, Keys.META_SHIFT_ON, 'A', 0));
    try std.testing.expectEqualStrings(" ", p.encodeKey(&out, Keys.KEYCODE_SPACE, Keys.META_SHIFT_ON, ' ', 0));
    try std.testing.expectEqualStrings("", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_CTRL_ON, 0, 1));
    p.write("\x1b[>1u");
    try std.testing.expectEqualStrings("\x1b[13;5u", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[57362u", p.encodeKey(&out, Keys.KEYCODE_BREAK, 0, 0, 0));
    try std.testing.expectEqualStrings("\x1b[57362;5u", p.encodeKey(&out, Keys.KEYCODE_BREAK, Keys.META_CTRL_ON, 0, 0));
}

test "encodeKey: Kitty mode with mode 9001 off encodes Pause as 57362u" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;
    p.write("\x1b[>1u");
    try std.testing.expectEqualStrings("\x1b[57362u", p.encodeKey(&out, Keys.KEYCODE_BREAK, 0, 0, 0));
}

test "encodeKey: dead keys report combining code points under Kitty and emit nothing in legacy or win32" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;
    const dead_grave = Keys.COMBINING_ACCENT | 0x02CB;
    const dead_acute = Keys.COMBINING_ACCENT | 0x00B4;
    const dead_circumflex = Keys.COMBINING_ACCENT | 0x02C6;
    const dead_tilde = Keys.COMBINING_ACCENT | 0x02DC;
    const dead_diaeresis = Keys.COMBINING_ACCENT | 0x00A8;
    const dead_cedilla = Keys.COMBINING_ACCENT | 0x00B8;

    // Legacy mode: dead keys emit nothing (including Shift and AltGr dead keys),
    // and the composed letter on the next key is sent once as UTF-8.
    try std.testing.expectEqualStrings("", p.encodeKey(&out, Keys.KEYCODE_GRAVE, 0, dead_grave, 0));
    try std.testing.expectEqualStrings("", p.encodeKey(&out, Keys.KEYCODE_0 + 6, Keys.META_SHIFT_ON, dead_circumflex, 0));
    try std.testing.expectEqualStrings("", p.encodeKey(&out, Keys.KEYCODE_RIGHT_BRACKET, Keys.META_ALT_ON, dead_tilde, 0));
    try std.testing.expectEqualStrings("â", p.encodeKey(&out, Keys.KEYCODE_A, 0, 0x00E2, 0));

    // Mode 9001 without Kitty: dead keys emit nothing, and the composed letter emits one record.
    p.write("\x1b[?9001h");
    try std.testing.expectEqualStrings("", p.encodeKey(&out, Keys.KEYCODE_0 + 6, Keys.META_SHIFT_ON, dead_circumflex, 0));
    try std.testing.expectEqualStrings("\x1b[65;30;226;1;0;1_", p.encodeKey(&out, Keys.KEYCODE_A, 0, 0x00E2, 0));
    p.write("\x1b[?9001l");

    // Kitty disambiguate mode: each dead key reports its Unicode combining code point as CSI <cp> u.
    p.write("\x1b[>1u");
    try std.testing.expectEqualStrings("\x1b[768u", p.encodeKey(&out, Keys.KEYCODE_GRAVE, 0, dead_grave, 0));
    try std.testing.expectEqualStrings("\x1b[769u", p.encodeKey(&out, Keys.KEYCODE_APOSTROPHE, 0, dead_acute, 0));
    try std.testing.expectEqualStrings("\x1b[770u", p.encodeKey(&out, 0, 0, dead_circumflex, 0));
    try std.testing.expectEqualStrings("\x1b[770;2u", p.encodeKey(&out, Keys.KEYCODE_0 + 6, Keys.META_SHIFT_ON, dead_circumflex, 0));
    try std.testing.expectEqualStrings("\x1b[771;2u", p.encodeKey(&out, Keys.KEYCODE_GRAVE, Keys.META_SHIFT_ON, dead_tilde, 0));
    try std.testing.expectEqualStrings("\x1b[776;2u", p.encodeKey(&out, Keys.KEYCODE_APOSTROPHE, Keys.META_SHIFT_ON, dead_diaeresis, 0));
    try std.testing.expectEqualStrings("\x1b[807u", p.encodeKey(&out, 0, 0, dead_cedilla, 0));
    // Additional AOSP accents.
    try std.testing.expectEqualStrings("\x1b[772u", p.encodeKey(&out, 0, 0, Keys.COMBINING_ACCENT | 0x00AF, 0));
    try std.testing.expectEqualStrings("\x1b[778u", p.encodeKey(&out, 0, 0, Keys.COMBINING_ACCENT | 0x02DA, 0));
    try std.testing.expectEqualStrings("\x1b[780u", p.encodeKey(&out, 0, 0, Keys.COMBINING_ACCENT | 0x02C7, 0));
    try std.testing.expectEqualStrings("\x1b[808u", p.encodeKey(&out, 0, 0, Keys.COMBINING_ACCENT | 0x02DB, 0));
    try std.testing.expectEqualStrings("\x1b[803u", p.encodeKey(&out, 0, 0, Keys.COMBINING_ACCENT | '.', 0));
    try std.testing.expectEqualStrings("\x1b[821u", p.encodeKey(&out, 0, 0, Keys.COMBINING_ACCENT | '-', 0));
    try std.testing.expectEqualStrings("\x1b[770u", p.encodeKey(&out, 0, 0, Keys.COMBINING_ACCENT | '^', 0));
    // Release is suppressed without report_events, and the composed letter still arrives as UTF-8.
    try std.testing.expectEqualStrings("", p.encodeKey(&out, Keys.KEYCODE_0 + 6, Keys.META_SHIFT_ON, dead_circumflex, 1));
    try std.testing.expectEqualStrings("â", p.encodeKey(&out, Keys.KEYCODE_A, 0, 0x00E2, 0));
    p.write("\x1b[<u");

    // Kitty report_events: press, repeat and release all report the combining code point.
    p.write("\x1b[>3u");
    try std.testing.expectEqualStrings("\x1b[770;2u", p.encodeKey(&out, Keys.KEYCODE_0 + 6, Keys.META_SHIFT_ON, dead_circumflex, 0));
    try std.testing.expectEqualStrings("\x1b[770;2:2u", p.encodeKey(&out, Keys.KEYCODE_0 + 6, Keys.META_SHIFT_ON, dead_circumflex, 2));
    try std.testing.expectEqualStrings("\x1b[770;2:3u", p.encodeKey(&out, Keys.KEYCODE_0 + 6, Keys.META_SHIFT_ON, dead_circumflex, 1));
    p.write("\x1b[<u");

    // Kitty report_alternates: unidentified dead key reports no spurious base layout key from KEYCODE_6.
    p.write("\x1b[>5u");
    try std.testing.expectEqualStrings("\x1b[770;2u", p.encodeKey(&out, Keys.KEYCODE_0 + 6, Keys.META_SHIFT_ON, dead_circumflex, 0));
    p.write("\x1b[<u");

    // Kitty report_all + report_associated: dead key carries no text, and the composed letter carries â (226).
    p.write("\x1b[>25u");
    try std.testing.expectEqualStrings("\x1b[770;2u", p.encodeKey(&out, Keys.KEYCODE_0 + 6, Keys.META_SHIFT_ON, dead_circumflex, 0));
    try std.testing.expectEqualStrings("\x1b[97;;226u", p.encodeKey(&out, Keys.KEYCODE_A, 0, 0x00E2, 0));
    p.write("\x1b[<u");

    // Popped back to legacy: dead circumflex emits nothing again.
    try std.testing.expectEqualStrings("", p.encodeKey(&out, Keys.KEYCODE_0 + 6, Keys.META_SHIFT_ON, dead_circumflex, 0));
    // Invalid COMBINING_ACCENT values (empty or surrogate) are ignored.
    try std.testing.expectEqual(@as(?u21, null), Keys.deadCombining(Keys.COMBINING_ACCENT));
    try std.testing.expectEqual(@as(?u21, null), Keys.deadCombining(Keys.COMBINING_ACCENT | 0xD800));
}

test "encodeKey: unflagged combining marks stay ordinary text in legacy and Kitty" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;

    // Only COMBINING_ACCENT marks a dead key (#910); raw U+0300–U+036F without
    // the flag keeps the pre-change text path.
    try std.testing.expectEqual(@as(?u21, null), Keys.deadCombining(0x0300));
    try std.testing.expectEqual(@as(?u21, null), Keys.deadCombining(0x0305));
    try std.testing.expectEqual(@as(?u21, null), Keys.deadCombining(0x036F));

    // Legacy mode: raw U+0305 reaches the program as its own UTF-8 bytes (\xcc\x85),
    // and the next 'a' stays 'a'.
    try std.testing.expectEqualStrings("\xcc\x85", p.encodeKey(&out, 0, 0, 0x0305, 0));
    try std.testing.expectEqualStrings("a", p.encodeKey(&out, Keys.KEYCODE_A, 0, 'a', 0));

    // Kitty disambiguate mode: raw U+0305 keeps its plain-text UTF-8 path (not CSI 773 u).
    p.write("\x1b[>1u");
    try std.testing.expectEqualStrings("\xcc\x85", p.encodeKey(&out, 0, 0, 0x0305, 0));
    try std.testing.expectEqualStrings("a", p.encodeKey(&out, Keys.KEYCODE_A, 0, 'a', 0));
    p.write("\x1b[<u");

    // Kitty report_all + report_associated: raw U+0305 on a physical key reports that key
    // with U+0305 (773) as associated text rather than an unidentified dead-key CSI 773 u.
    p.write("\x1b[>25u");
    try std.testing.expectEqualStrings("\x1b[96;;773u", p.encodeKey(&out, Keys.KEYCODE_GRAVE, 0, 0x0305, 0));
    p.write("\x1b[<u");
}

test "encodeKey: Kitty mode with mode 9001 off encodes Ctrl+Break as 57362;5u" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;
    p.write("\x1b[>1u");
    try std.testing.expectEqualStrings("\x1b[57362;5u", p.encodeKey(&out, Keys.KEYCODE_BREAK, Keys.META_CTRL_ON, 0, 0));
}

test "encodeKey: win32 modifier bits follow libghostty-vt's ControlKeyState table" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;
    p.write("\x1b[?9001h");

    // Cs bits from libghostty-vt ControlKeyState: left_alt=2, left_ctrl=8,
    // shift=16, num_lock=32, caps_lock=128, enhanced=256.
    try std.testing.expectEqualStrings("\x1b[65;30;97;1;0;1_", p.encodeKey(&out, Keys.KEYCODE_A, 0, 'a', 0));
    try std.testing.expectEqualStrings("\x1b[65;30;1;1;8;1_", p.encodeKey(&out, Keys.KEYCODE_A, Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[65;30;65;1;16;1_", p.encodeKey(&out, Keys.KEYCODE_A, Keys.META_SHIFT_ON, 'A', 0));
    try std.testing.expectEqualStrings("\x1b[65;30;1;1;24;1_", p.encodeKey(&out, Keys.KEYCODE_A, Keys.META_CTRL_ON | Keys.META_SHIFT_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[65;30;97;1;2;1_", p.encodeKey(&out, Keys.KEYCODE_A, Keys.META_ALT_ON, 'a', 0));
    try std.testing.expectEqualStrings("\x1b[13;28;0;1;26;1_", p.encodeKey(&out, Keys.KEYCODE_ENTER, Keys.META_CTRL_ON | Keys.META_SHIFT_ON | Keys.META_ALT_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[65;30;65;1;128;1_", p.encodeKey(&out, Keys.KEYCODE_A, Keys.META_CAPS_LOCK_ON, 'A', 0));
    try std.testing.expectEqualStrings("\x1b[65;30;97;1;32;1_", p.encodeKey(&out, Keys.KEYCODE_A, Keys.META_NUM_LOCK_ON, 'a', 0));
    try std.testing.expectEqualStrings("\x1b[3;70;3;1;264;1_", p.encodeKey(&out, Keys.KEYCODE_BREAK, Keys.META_CTRL_ON, 0, 0));
}

test "encodeKey: a text-only key event still goes out as text while mode 9001 is on" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;

    try std.testing.expectEqualStrings("a", p.encodeKey(&out, 0, 0, 'a', 0));
    try std.testing.expectEqualStrings("한", p.encodeKey(&out, 0, 0, 0xD55C, 0));

    p.write("\x1b[?9001h");
    // Unidentified key carrying text (committed text with no physical key code)
    // and composed text on a function key go out verbatim as UTF-8.
    try std.testing.expectEqualStrings("a", p.encodeKey(&out, 0, 0, 'a', 0));
    try std.testing.expectEqualStrings("한", p.encodeKey(&out, 0, 0, 0xD55C, 0));
    try std.testing.expectEqualStrings("한", p.encodeKey(&out, Keys.KEYCODE_ENTER, 0, 0xD55C, 0));
    try std.testing.expectEqualStrings("", p.encodeKey(&out, 0, 0, 'a', 1));
}

test "encodeKey: Space, [, / and shifted characters typed without a key keep Ctrl and Alt, as their keys do (#1326)" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;
    const ctrl = Keys.META_CTRL_ON;
    const alt = Keys.META_ALT_ON | Keys.META_ALT_LEFT_ON;

    // The soft keyboard sends such a character with key code 0. What it types with Ctrl or Alt armed: the legacy
    // bytes, which go by the character, Kitty's, and the win32 record. The last two are what the character's key
    // on a US keyboard sends, with Shift for a character that Shift makes on it.
    const cases = [_]struct { char: u8, meta: i32, legacy: []const u8, kitty: []const u8, win32: []const u8 }{
        .{ .char = ' ', .meta = ctrl, .legacy = "\x00", .kitty = "\x1b[32;5u", .win32 = "\x1b[32;57;32;1;8;1_" },
        .{ .char = ' ', .meta = alt, .legacy = "\x1b ", .kitty = "\x1b[32;3u", .win32 = "\x1b[32;57;32;1;2;1_" },
        .{ .char = '[', .meta = ctrl, .legacy = "\x1b", .kitty = "\x1b[91;5u", .win32 = "\x1b[219;26;27;1;8;1_" },
        .{ .char = '[', .meta = alt, .legacy = "\x1b[", .kitty = "\x1b[91;3u", .win32 = "\x1b[219;26;91;1;2;1_" },
        .{ .char = '/', .meta = ctrl, .legacy = "\x1f", .kitty = "\x1b[47;5u", .win32 = "\x1b[191;53;0;1;8;1_" },
        .{ .char = '/', .meta = alt, .legacy = "\x1b/", .kitty = "\x1b[47;3u", .win32 = "\x1b[191;53;47;1;2;1_" },
        .{ .char = '?', .meta = ctrl, .legacy = "\x7f", .kitty = "\x1b[47;6u", .win32 = "\x1b[191;53;0;1;24;1_" },
        .{ .char = '?', .meta = alt, .legacy = "\x1b?", .kitty = "\x1b[47;4u", .win32 = "\x1b[191;53;63;1;18;1_" },
        .{ .char = '{', .meta = ctrl, .legacy = "\x1b", .kitty = "\x1b[91;6u", .win32 = "\x1b[219;26;0;1;24;1_" },
        .{ .char = '!', .meta = ctrl, .legacy = "!", .kitty = "\x1b[49;6u", .win32 = "\x1b[49;2;0;1;24;1_" },
        .{ .char = '@', .meta = ctrl, .legacy = "\x00", .kitty = "\x1b[50;6u", .win32 = "\x1b[50;3;0;1;24;1_" },
    };
    for (cases) |k| try std.testing.expectEqualStrings(k.legacy, p.encodeKey(&out, 0, k.meta, k.char, 0));
    p.write("\x1b[>1u");
    for (cases) |k| try std.testing.expectEqualStrings(k.kitty, p.encodeKey(&out, 0, k.meta, k.char, 0));
    p.write("\x1b[<u\x1b[?9001h");
    for (cases) |k| try std.testing.expectEqualStrings(k.win32, p.encodeKey(&out, 0, k.meta, k.char, 0));
    p.write("\x1b[?9001l");

    // Every other character of a US keyboard: what its key sends with Ctrl on a hardware keyboard, where Android
    // gives no character.
    p.write("\x1b[>1u");
    var by_key: [64]u8 = undefined;
    for ("0123456789`-=[]\\;',./", ")!@#$%^&*(~_+{}|:\"<>?") |plain, shifted| {
        var code: i32 = Keys.KEYCODE_0;
        while (Keys.mapKey(code).unshifted != plain) code += 1;
        try std.testing.expectEqualStrings(p.encodeKey(&by_key, code, ctrl, 0, 0), p.encodeKey(&out, 0, ctrl, plain, 0));
        try std.testing.expectEqualStrings(p.encodeKey(&by_key, code, ctrl | Keys.META_SHIFT_ON, 0, 0), p.encodeKey(&out, 0, ctrl, shifted, 0));
    }
    p.write("\x1b[<u");

    // A keyboard that types Enter or Tab as a character sends it so too: with a modifier it is the key, in every mode.
    try std.testing.expectEqualStrings("\x1b[27;5;13~", p.encodeKey(&out, 0, ctrl, '\n', 0));
    try std.testing.expectEqualStrings("\x1b[27;2;13~", p.encodeKey(&out, 0, Keys.META_SHIFT_ON, '\r', 0));
    try std.testing.expectEqualStrings("\x1b\t", p.encodeKey(&out, 0, alt, '\t', 0));
    p.write("\x1b[>1u");
    try std.testing.expectEqualStrings("\x1b[13;5u", p.encodeKey(&out, 0, ctrl, '\n', 0));
    try std.testing.expectEqualStrings("\x1b[9;3u", p.encodeKey(&out, 0, alt, '\t', 0));
    p.write("\x1b[<u");

    // Shift alone made the character: it is typed. Asked for every key as an escape code, it is its key's code.
    p.write("\x1b[>1u");
    try std.testing.expectEqualStrings("{", p.encodeKey(&out, 0, Keys.META_SHIFT_ON, '{', 0));
    p.write("\x1b[<u\x1b[>25u");
    try std.testing.expectEqualStrings("\x1b[91;2;123u", p.encodeKey(&out, 0, Keys.META_SHIFT_ON, '{', 0));
    p.write("\x1b[<u");

    // A program that asks for releases gets the key's.
    p.write("\x1b[>3u");
    try std.testing.expectEqualStrings("\x1b[32;5u", p.encodeKey(&out, 0, ctrl, ' ', 0));
    try std.testing.expectEqualStrings("\x1b[32;5:3u", p.encodeKey(&out, 0, ctrl, ' ', 1));
}

test "encodeKey: a character no US key types keeps Ctrl and Alt under Kitty (#1326)" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;
    const ctrl = Keys.META_CTRL_ON;
    const alt = Keys.META_ALT_ON | Keys.META_ALT_LEFT_ON;

    try std.testing.expectEqualStrings("\x1b[233;5u", p.encodeKey(&out, 0, ctrl, 'é', 0));
    try std.testing.expectEqualStrings("\x1b€", p.encodeKey(&out, 0, alt, '€', 0));
    p.write("\x1b[>3u");
    try std.testing.expectEqualStrings("\x1b[233;5u", p.encodeKey(&out, 0, ctrl, 'é', 0));
    try std.testing.expectEqualStrings("\x1b[233;5:3u", p.encodeKey(&out, 0, ctrl, 'é', 1));
    try std.testing.expectEqualStrings("\x1b[8364;3u", p.encodeKey(&out, 0, alt, '€', 0));
    try std.testing.expectEqualStrings("\x1b[1089;5u", p.encodeKey(&out, 0, ctrl, 'с', 0)); // Cyrillic
    try std.testing.expectEqualStrings("\x1b[233;9u", p.encodeKey(&out, 0, Keys.META_META_ON, 'é', 0));
    p.write("\x1b[<u");
    // What is no character stands for nothing.
    for ([_]u32{ 0, 0x1F, 0x7F, 0x9F, 0xD800, 0xDFFF, 0x110000, Keys.COMBINING_ACCENT, 0xFFFFFFFF }) |none| {
        try std.testing.expectEqual(null, Keys.chordOf(none, ctrl));
    }
    // A win32 record names a key: such a character goes as text, as it did.
    p.write("\x1b[?9001h");
    try std.testing.expectEqualStrings("é", p.encodeKey(&out, 0, ctrl, 'é', 0));
}

test "encodeKey: letters, composed text and text without a modifier are as they were (#1326)" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;
    const ctrl = Keys.META_CTRL_ON;
    const key_c = Keys.KEYCODE_A + 2;

    // A letter brings its key code. Its case tells the program no Shift.
    try std.testing.expectEqualStrings("\x03", p.encodeKey(&out, key_c, ctrl, 'c', 0));
    // Legacy tells Alt with any character, one that an input method composes too.
    try std.testing.expectEqualStrings("\x1b한", p.encodeKey(&out, 0, Keys.META_ALT_ON, '한', 0));
    p.write("\x1b[>1u");
    try std.testing.expectEqualStrings("\x1b[99;5u", p.encodeKey(&out, key_c, ctrl, 'c', 0));
    try std.testing.expectEqualStrings("\x1b[99;5u", p.encodeKey(&out, key_c, ctrl, 'C', 0));
    // What an input method composes is text with a modifier armed too: Hangul, kana, bopomofo and Han.
    for ([_][]const u8{ "한", "ㅎ", "\u{1112}", "\u{A960}", "\u{D7B0}", "\u{FFA1}", "か", "ボ", "ㇰ", "\u{FF76}", "ㄅ", "ㆠ", "漢", "㐀", "⺀", "\u{F900}", "𠀀", "々", "〆", "〇", "〡", "〩", "〸", "〻" }) |text| {
        const char = try std.unicode.utf8Decode(text);
        try std.testing.expectEqualStrings(text, p.encodeKey(&out, 0, ctrl, char, 0));
    }
    p.write("\x1b[<u");
    // Asked for every key as an escape code: text without a modifier, and a letter that Shift alone made, are text.
    p.write("\x1b[>25u");
    try std.testing.expectEqualStrings(" ", p.encodeKey(&out, 0, 0, ' ', 0));
    try std.testing.expectEqualStrings("é", p.encodeKey(&out, 0, 0, 'é', 0));
    try std.testing.expectEqualStrings("É", p.encodeKey(&out, 0, Keys.META_SHIFT_ON, 'É', 0));
}

test "encodeKey: a character typed with AltGr goes alone, and right Alt that types none stays Alt (#1327)" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;
    const alt_gr = Keys.META_ALT_ON | Keys.META_ALT_RIGHT_ON;
    const left_alt = Keys.META_ALT_ON | Keys.META_ALT_LEFT_ON;
    const key_c = Keys.KEYCODE_A + 2;
    const key_e = Keys.KEYCODE_A + 4;
    const dead_tilde = Keys.COMBINING_ACCENT | 0x02DC;

    // AZERTY: AltGr+0 is @, AltGr+E is €. The program gets the character, without ESC.
    try std.testing.expectEqualStrings("@", p.encodeKey(&out, Keys.KEYCODE_0, alt_gr, '@', 0));
    try std.testing.expectEqualStrings("€", p.encodeKey(&out, key_e, alt_gr, '€', 0));
    try std.testing.expectEqualStrings("@", p.encodeKey(&out, Keys.KEYCODE_0, alt_gr, '@', 2));
    try std.testing.expectEqualStrings("É", p.encodeKey(&out, key_e, alt_gr | Keys.META_SHIFT_ON, 'É', 0));
    // The Russian layout names - for right Alt too, to be typed among the Latin letters that AltGr types there.
    try std.testing.expectEqualStrings("-", p.encodeKey(&out, Keys.KEYCODE_MINUS, alt_gr, '-', 0));
    // A US layout names nothing for right Alt, and Android gives no character: it stays Alt.
    try std.testing.expectEqualStrings("\x1b0", p.encodeKey(&out, Keys.KEYCODE_0, alt_gr, 0, 0));
    // Left Alt stays Alt, with a character of its own too (Android's Generic layout: Alt+C is ç), and beside right Alt.
    try std.testing.expectEqualStrings("\x1bç", p.encodeKey(&out, key_c, left_alt, 'ç', 0));
    try std.testing.expectEqualStrings("\x1bç", p.encodeKey(&out, key_c, left_alt | alt_gr, 'ç', 0));
    // With Ctrl held Android gives no character: the key goes with both. A layout that names one leaves Ctrl with it.
    try std.testing.expectEqualStrings("\x1b0", p.encodeKey(&out, Keys.KEYCODE_0, alt_gr | Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("\x00", p.encodeKey(&out, Keys.KEYCODE_0, alt_gr | Keys.META_CTRL_ON, '@', 0));
    // A dead key typed with AltGr still types nothing by itself.
    try std.testing.expectEqualStrings("", p.encodeKey(&out, Keys.KEYCODE_0 + 2, alt_gr, dead_tilde, 0));

    // modifyOtherKeys 2 tells every modifier it is given.
    p.write("\x1b[>4;2m");
    try std.testing.expectEqualStrings("@", p.encodeKey(&out, Keys.KEYCODE_0, alt_gr, '@', 0));
    p.write("\x1b[>4;0m");

    // Kitty: typed as text. The release tells no Alt either, whether AltGr is still held or was let go first.
    p.write("\x1b[>3u");
    try std.testing.expectEqualStrings("@", p.encodeKey(&out, Keys.KEYCODE_0, alt_gr, '@', 0));
    try std.testing.expectEqualStrings("€", p.encodeKey(&out, key_e, alt_gr, '€', 0));
    try std.testing.expectEqualStrings("@", p.encodeKey(&out, Keys.KEYCODE_0, alt_gr, '@', 2));
    try std.testing.expectEqualStrings("\x1b[48;1:3u", p.encodeKey(&out, Keys.KEYCODE_0, alt_gr, '@', 1));
    try std.testing.expectEqualStrings("\x1b[48;1:3u", p.encodeKey(&out, Keys.KEYCODE_0, 0, 'à', 1));
    // A Shift held with AltGr is still told there.
    try std.testing.expectEqualStrings("\x1b[101;2:3u", p.encodeKey(&out, key_e, alt_gr | Keys.META_SHIFT_ON, 'É', 1));
    try std.testing.expectEqualStrings("\x1b[48;3u", p.encodeKey(&out, Keys.KEYCODE_0, alt_gr, 0, 0));
    try std.testing.expectEqualStrings("\x1b[99;3u", p.encodeKey(&out, key_c, left_alt, 'ç', 0));
    try std.testing.expectEqualStrings("\x1b[48;7u", p.encodeKey(&out, Keys.KEYCODE_0, alt_gr | Keys.META_CTRL_ON, 0, 0));
    try std.testing.expectEqualStrings("\x1b[48;5u", p.encodeKey(&out, Keys.KEYCODE_0, alt_gr | Keys.META_CTRL_ON, '@', 0));
    p.write("\x1b[<u");
    // Asked for every key as an escape code, with its text.
    p.write("\x1b[>25u");
    try std.testing.expectEqualStrings("\x1b[48;;64u", p.encodeKey(&out, Keys.KEYCODE_0, alt_gr, '@', 0));
    p.write("\x1b[<u");

    // win32: a program reads left Alt with a character as a shortcut, so the record names no Alt.
    p.write("\x1b[?9001h");
    try std.testing.expectEqualStrings("\x1b[48;11;64;1;0;1_", p.encodeKey(&out, Keys.KEYCODE_0, alt_gr, '@', 0));
    try std.testing.expectEqualStrings("\x1b[48;11;48;1;2;1_", p.encodeKey(&out, Keys.KEYCODE_0, alt_gr, 0, 0));
    try std.testing.expectEqualStrings("", p.encodeKey(&out, Keys.KEYCODE_0 + 2, alt_gr, dead_tilde, 0));
}

test "encodeEvent: a Ctrl chord Android gives no character for sends xterm's byte, as from the key bar (#1339)" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;
    const ctrl = Keys.META_CTRL_ON;
    const shift = Keys.META_SHIFT_ON;
    const alt = Keys.META_ALT_ON | Keys.META_ALT_LEFT_ON;
    const key_c = Keys.KEYCODE_A + 2;
    const key_i = Keys.KEYCODE_A + 8;
    const key_m = Keys.KEYCODE_A + 12;

    // The key, its character without Ctrl, the byte of a plain shell, and what modifyOtherKeys 2 tells.
    const cases = [_]struct { code: i32, meta: i32, char: u8, plain: []const u8, other: []const u8 }{
        .{ .code = Keys.KEYCODE_LEFT_BRACKET, .meta = ctrl, .char = '[', .plain = "\x1b", .other = "\x1b[27;5;91~" },
        .{ .code = key_i, .meta = ctrl, .char = 'i', .plain = "\t", .other = "\x1b[27;5;105~" },
        .{ .code = key_m, .meta = ctrl, .char = 'm', .plain = "\r", .other = "\x1b[27;5;109~" },
        .{ .code = key_m, .meta = ctrl | Keys.META_CAPS_LOCK_ON, .char = 'M', .plain = "\r", .other = "\x1b[27;5;77~" },
        .{ .code = Keys.KEYCODE_MINUS, .meta = ctrl, .char = '-', .plain = "-", .other = "\x1b[27;5;45~" },
        .{ .code = Keys.KEYCODE_MINUS, .meta = ctrl | shift, .char = '_', .plain = "\x1f", .other = "\x1b[27;6;95~" },
        .{ .code = Keys.KEYCODE_0 + 2, .meta = ctrl | shift, .char = '@', .plain = "\x00", .other = "\x1b[27;6;64~" },
        .{ .code = Keys.KEYCODE_0 + 6, .meta = ctrl | shift, .char = '^', .plain = "\x1e", .other = "\x1b[27;6;94~" },
        .{ .code = key_c, .meta = ctrl | shift, .char = 'C', .plain = "\x03", .other = "\x1b[27;6;67~" },
        .{ .code = Keys.KEYCODE_SLASH, .meta = ctrl | shift, .char = '?', .plain = "\x7f", .other = "\x1b[27;6;63~" },
        .{ .code = Keys.KEYCODE_GRAVE, .meta = ctrl | shift, .char = '~', .plain = "\x1e", .other = "\x1b[27;6;126~" },
        .{ .code = Keys.KEYCODE_SPACE, .meta = ctrl | shift, .char = ' ', .plain = "\x00", .other = "\x1b[27;6;32~" },
        .{ .code = Keys.KEYCODE_0 + 3, .meta = ctrl | shift, .char = '#', .plain = "#", .other = "\x1b[27;6;35~" },
    };
    for ([_]bool{ false, true }) |other_keys| {
        if (other_keys) p.write("\x1b[>4;2m");
        for (cases) |k| {
            const sent = if (other_keys) k.other else k.plain;
            // The hardware key, a macro, which knows no layout, and the key bar.
            try std.testing.expectEqualStrings(sent, p.encodeEvent(&out, k.code, k.meta, 0, k.char, 0));
            try std.testing.expectEqualStrings(sent, p.encodeEvent(&out, k.code, k.meta, 0, k.char, 2));
            try std.testing.expectEqualStrings("", p.encodeEvent(&out, k.code, k.meta, 0, k.char, 1));
            if (k.meta & Keys.META_CAPS_LOCK_ON == 0) try std.testing.expectEqualStrings(sent, p.encodeKey(&out, k.code, k.meta, 0, 0));
            try std.testing.expectEqualStrings(sent, p.encodeKey(&out, k.code, k.meta, k.char, 0));
        }
        // What the encoder has a byte for stays, by the US key: AZERTY's 6 key types - without Shift.
        try std.testing.expectEqualStrings("\x03", p.encodeEvent(&out, key_c, ctrl, 0, 'c', 0));
        try std.testing.expectEqualStrings("\x1e", p.encodeEvent(&out, Keys.KEYCODE_0 + 6, ctrl, 0, '-', 0));
        // A chord of the app's own that it had no use for: Ctrl+Shift+Z suspends no program.
        for ([_]struct { i32, u8 }{
            .{ Keys.KEYCODE_A + 25, 'Z' }, .{ Keys.KEYCODE_A + 15, 'P' },
            .{ Keys.KEYCODE_COMMA, '<' },  .{ Keys.KEYCODE_PERIOD, '>' },
        }) |own| try std.testing.expectEqualStrings("", p.encodeEvent(&out, own[0], ctrl | shift, 0, own[1], 0));
        // A macro's chord never goes to the app.
        try std.testing.expectEqualStrings(if (other_keys) "\x1b[27;6;90~" else "\x1a", p.encodeEvent(&out, Keys.KEYCODE_A + 25, ctrl | shift, 0, 0, 0));
        try std.testing.expectEqualStrings("\x1a", p.encodeEvent(&out, Keys.KEYCODE_A + 25, ctrl, 0, 'z', 0));
        // Meta makes another chord, which had no bytes and has none.
        try std.testing.expectEqualStrings("", p.encodeEvent(&out, key_i, ctrl | Keys.META_META_ON, 0, 'i', 0));
    }
    // With Alt, modifyOtherKeys 2 keeps ESC and the key.
    try std.testing.expectEqualStrings("\x1bi", p.encodeEvent(&out, key_i, ctrl | alt, 0, 'i', 0));
    p.write("\x1b[>4;0m");
    for ([_]i32{ alt, Keys.META_ALT_ON | Keys.META_ALT_RIGHT_ON }) |either| {
        try std.testing.expectEqualStrings("\x1b\x1b", p.encodeEvent(&out, Keys.KEYCODE_LEFT_BRACKET, ctrl | either, 0, '[', 0));
        try std.testing.expectEqualStrings("\x1b\t", p.encodeEvent(&out, key_i, ctrl | either, 0, 'i', 0));
        try std.testing.expectEqualStrings("\x1b\r", p.encodeEvent(&out, key_m, ctrl | either, 0, 'm', 0));
        // Any other key with both sends what it did.
        try std.testing.expectEqualStrings("\x1b-", p.encodeEvent(&out, Keys.KEYCODE_MINUS, ctrl | either, 0, '-', 0));
        try std.testing.expectEqualStrings("\x1bi", p.encodeEvent(&out, key_i, ctrl | shift | either, 0, 'I', 0));
    }
    try std.testing.expectEqualStrings("\x1b\x1b", p.encodeKey(&out, 0, ctrl | alt, '[', 0));
    try std.testing.expectEqualStrings("\x1b[45;7u", p.encodeKey(&out, 0, ctrl | alt, '-', 0));

    // The Greek Q key types ; and :, and is Q with Ctrl.
    try std.testing.expectEqualStrings("\x11", p.encodeEvent(&out, Keys.KEYCODE_A + 16, ctrl | shift, 0, ':', 0));
    // The layout's own character counts before the US one: AZERTY's Shift+2 types 2. One that is no ASCII character,
    // as ü or a dead accent on the [ key, leaves the US one.
    try std.testing.expectEqualStrings("\x00", p.encodeEvent(&out, Keys.KEYCODE_0 + 2, ctrl | shift, 0, '2', 0));
    try std.testing.expectEqualStrings(")", p.encodeEvent(&out, Keys.KEYCODE_MINUS, ctrl, 0, ')', 0));
    try std.testing.expectEqualStrings("\x1b", p.encodeEvent(&out, Keys.KEYCODE_LEFT_BRACKET, ctrl, 0, 'ü', 0));
    try std.testing.expectEqualStrings("\x1b", p.encodeEvent(&out, Keys.KEYCODE_LEFT_BRACKET, ctrl, 0, Keys.COMBINING_ACCENT | 0x02C6, 0));

    // Kitty's protocol and win32 records name the key, as they did.
    p.write("\x1b[>3u");
    try std.testing.expectEqualStrings("\x1b[91;5u", p.encodeEvent(&out, Keys.KEYCODE_LEFT_BRACKET, ctrl, 0, '[', 0));
    try std.testing.expectEqualStrings("\x1b[99;6:3u", p.encodeEvent(&out, key_c, ctrl | shift, 0, 'C', 1));
    p.write("\x1b[<u\x1b[?9001h");
    try std.testing.expectEqualStrings("\x1b[73;23;9;1;8;1_", p.encodeEvent(&out, key_i, ctrl, 0, 'i', 0));
}

test "encodeEvent: left Alt chooses no character, and right Alt does (#1344)" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;
    const left = Keys.META_ALT_ON | Keys.META_ALT_LEFT_ON;
    const right = Keys.META_ALT_ON | Keys.META_ALT_RIGHT_ON;
    const key_c = Keys.KEYCODE_A + 2;
    const key_u = Keys.KEYCODE_A + 20;
    const umlaut = Keys.COMBINING_ACCENT | 0x00A8;

    // Android's default map: Alt+U is a dead diaeresis and Alt+C is ç, for either Alt.
    try std.testing.expectEqualStrings("\x1bu", p.encodeEvent(&out, key_u, left, umlaut, 'u', 0));
    try std.testing.expectEqualStrings("\x1bu", p.encodeEvent(&out, key_u, left, umlaut, 'u', 2));
    try std.testing.expectEqualStrings("\x1bc", p.encodeEvent(&out, key_c, left, 'ç', 'c', 0));
    try std.testing.expectEqualStrings("\x1b`", p.encodeEvent(&out, Keys.KEYCODE_GRAVE, left, Keys.COMBINING_ACCENT | 0x02CB, '`', 0));
    // An Alt that names no side is no AltGr.
    try std.testing.expectEqualStrings("\x1bu", p.encodeEvent(&out, key_u, Keys.META_ALT_ON, umlaut, 'u', 0));
    // Right Alt, and both.
    try std.testing.expectEqualStrings("", p.encodeEvent(&out, key_u, right, umlaut, 'u', 0));
    try std.testing.expectEqualStrings("ç", p.encodeEvent(&out, key_c, right, 'ç', 'c', 0));
    try std.testing.expectEqualStrings("\x1bç", p.encodeEvent(&out, key_c, left | right, 'ç', 'c', 0));
    // An accent without Alt.
    try std.testing.expectEqualStrings("", p.encodeEvent(&out, Keys.KEYCODE_APOSTROPHE, 0, Keys.COMBINING_ACCENT | 0xB4, 0, 0));

    p.write("\x1b[>3u");
    try std.testing.expectEqualStrings("\x1b[117;3u", p.encodeEvent(&out, key_u, left, umlaut, 'u', 0));
    try std.testing.expectEqualStrings("\x1b[117;3:2u", p.encodeEvent(&out, key_u, left, umlaut, 'u', 2));
    try std.testing.expectEqualStrings("\x1b[117;3:3u", p.encodeEvent(&out, key_u, left, umlaut, 'u', 1));
    try std.testing.expectEqualStrings("\x1b[776;3u", p.encodeEvent(&out, key_u, right, umlaut, 'u', 0));
}

test "encodeKey: a dead key typed with AltGr keeps its Alt, as it types no character (#1327)" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;
    const alt_gr = Keys.META_ALT_ON | Keys.META_ALT_RIGHT_ON;
    const dead_tilde = Keys.COMBINING_ACCENT | 0x02DC;
    // French AltGr+2. Without the Alt a program takes the code for a typed accent.
    p.write("\x1b[>3u");
    try std.testing.expectEqualStrings("\x1b[771;3u", p.encodeKey(&out, Keys.KEYCODE_0 + 2, alt_gr, dead_tilde, 0));
    try std.testing.expectEqualStrings("\x1b[771;3:2u", p.encodeKey(&out, Keys.KEYCODE_0 + 2, alt_gr, dead_tilde, 2));
    try std.testing.expectEqualStrings("\x1b[771;3:3u", p.encodeKey(&out, Keys.KEYCODE_0 + 2, alt_gr, dead_tilde, 1));
}

test "encodeKey: a capital typed without a key goes by the letter its key types without Shift (#1326)" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;
    const ctrl = Keys.META_CTRL_ON;
    p.write("\x1b[>1u");
    try std.testing.expectEqualStrings("\x1b[233;6u", p.encodeKey(&out, 0, ctrl | Keys.META_SHIFT_ON, 'É', 0));
    try std.testing.expectEqualStrings("\x1b[1089;5u", p.encodeKey(&out, 0, ctrl, 'С', 0)); // Cyrillic
    p.write("\x1b[<u");

    // Each a capital and its small letter: the ends of every range, and the pairs that keep to no rule.
    const pairs = [_][2]u21{
        .{ 'À', 'à' },
        .{ 'Ö', 'ö' },
        .{ 'Ø', 'ø' },
        .{ 'Þ', 'þ' },
        .{ 'Ā', 'ā' },
        .{ 'Į', 'į' },
        .{ 'İ', 'i' },
        .{ 'Ĳ', 'ĳ' },
        .{ 'Ķ', 'ķ' },
        .{ 'Ĺ', 'ĺ' },
        .{ 'Ň', 'ň' },
        .{ 'Ŋ', 'ŋ' },
        .{ 'Ŷ', 'ŷ' },
        .{ 'Ÿ', 'ÿ' },
        .{ 'Ź', 'ź' },
        .{ 'Ž', 'ž' },
        .{ 'Ά', 'ά' },
        .{ 'Έ', 'έ' },
        .{ 'Ί', 'ί' },
        .{ 'Ό', 'ό' },
        .{ 'Ύ', 'ύ' },
        .{ 'Ώ', 'ώ' },
        .{ 'Α', 'α' },
        .{ 'Ρ', 'ρ' },
        .{ 'Σ', 'σ' },
        .{ 'Ϋ', 'ϋ' },
        .{ 'Ѐ', 'ѐ' },
        .{ 'Џ', 'џ' },
        .{ 'А', 'а' },
        .{ 'Я', 'я' },
        .{ 'Ѡ', 'ѡ' },
        .{ 'Ҁ', 'ҁ' },
        .{ 'Ҋ', 'ҋ' },
        .{ 'Ҿ', 'ҿ' },
        .{ 'Ӏ', 'ӏ' },
        .{ 'Ӂ', 'ӂ' },
        .{ 'Ӎ', 'ӎ' },
        .{ 'Ӑ', 'ӑ' },
        .{ 'Ԯ', 'ԯ' },
    };
    for (pairs) |pair| for (pair) |char| {
        try std.testing.expectEqual(@as(u32, pair[1]), Keys.chordOf(char, ctrl).?.unshifted);
    };
    // No capital: a sign among the letters, and small letters without a pair.
    for ([_]u21{ '×', '÷', 'ß', 'ı', 'ĸ', 'ŉ', 'ſ', 'ς', '҂', '€' }) |char| {
        try std.testing.expectEqual(@as(u32, char), Keys.chordOf(char, ctrl).?.unshifted);
    }
}

test "encodeKey: a full-width character typed without a key is its ASCII one with Ctrl or Alt (#1326)" {
    const p = try newPane();
    defer p.destroy();
    var out: [64]u8 = undefined;
    var ascii: [64]u8 = undefined;
    const ctrl = Keys.META_CTRL_ON;
    const alt = Keys.META_ALT_ON | Keys.META_ALT_LEFT_ON;
    // Legacy gets the bytes of the ASCII one: Ctrl+ｃ interrupts.
    try std.testing.expectEqualStrings("\x03", p.encodeKey(&out, 0, ctrl, 'ｃ', 0));
    try std.testing.expectEqualStrings("\x03", p.encodeKey(&out, 0, ctrl, 'Ｃ', 0));
    try std.testing.expectEqualStrings("\x0b", p.encodeKey(&out, 0, ctrl, 'ｋ', 0));
    try std.testing.expectEqualStrings("\x00", p.encodeKey(&out, 0, ctrl, 0x3000, 0));
    try std.testing.expectEqualStrings("\x00", p.encodeKey(&out, 0, ctrl, '＠', 0));
    try std.testing.expectEqualStrings("\x1b[", p.encodeKey(&out, 0, alt, '［', 0));
    try std.testing.expectEqualStrings("\x1b ", p.encodeKey(&out, 0, alt, 0x3000, 0));
    // A key that came types what it types.
    try std.testing.expectEqualStrings("\x1b［", p.encodeKey(&out, Keys.KEYCODE_LEFT_BRACKET, alt, '［', 0));

    for ([_][2][]const u8{ .{ "", "" }, .{ "\x1b[>1u", "\x1b[<u" }, .{ "\x1b[>25u", "\x1b[<u" }, .{ "\x1b[?9001h", "\x1b[?9001l" } }) |mode| {
        p.write(mode[0]);
        for ([_]i32{ ctrl, alt }) |meta| {
            try std.testing.expectEqualStrings(p.encodeKey(&ascii, 0, meta, ' ', 0), p.encodeKey(&out, 0, meta, 0x3000, 0));
            for (0x21..0x7F) |char| {
                const wide: u32 = @intCast(char + 0xFEE0);
                // An ASCII letter brings its key code.
                const code: i32 = if (std.ascii.isAlphabetic(@intCast(char))) Keys.KEYCODE_A + std.ascii.toLower(@intCast(char)) - 'a' else 0;
                try std.testing.expectEqualStrings(p.encodeKey(&ascii, code, meta, @intCast(char), 0), p.encodeKey(&out, 0, meta, wide, 0));
            }
        }
        // Without Ctrl or Alt it is the text it is.
        try std.testing.expectEqualStrings("［", p.encodeKey(&out, 0, 0, '［', 0));
        try std.testing.expectEqualStrings("［", p.encodeKey(&out, 0, Keys.META_SHIFT_ON, '［', 0));
        try std.testing.expectEqualStrings("\u{3000}", p.encodeKey(&out, 0, Keys.META_SHIFT_ON, 0x3000, 0));
        p.write(mode[1]);
    }
}

var window_a: u8 = 0;
var window_b: u8 = 0;

test "attachStep: the same window keeps the renderer, another one replaces it, none ends it" {
    const a: *anyopaque = &window_a;
    const b: *anyopaque = &window_b;
    const Action = P.AttachAction;

    // The window the pane draws to already: nothing is torn down.
    try std.testing.expectEqual(Action.keep, P.attachStep(a, true, a));
    // Another window, or the first one.
    try std.testing.expectEqual(Action.replace, P.attachStep(a, true, b));
    try std.testing.expectEqual(Action.replace, P.attachStep(null, true, a));
    // The same window, but its renderer has ended: keeping it would keep a dead surface.
    try std.testing.expectEqual(Action.replace, P.attachStep(a, false, a));
    try std.testing.expectEqual(Action.replace, P.attachStep(a, false, b));
    // No window.
    try std.testing.expectEqual(Action.detach, P.attachStep(a, true, null));
    try std.testing.expectEqual(Action.detach, P.attachStep(a, false, null));
    try std.testing.expectEqual(Action.detach, P.attachStep(null, true, null));
}

test "attachRefs: the pane ends with one reference to the window it draws to and no other" {
    const Refs = P.AttachRefs;
    // In place: the pane has its reference already, so the one passed in is given up.
    try std.testing.expectEqual(Refs{ .current = .held, .incoming = .released }, P.attachRefs(.keep, true, false));
    // A new renderer runs: it draws to the window passed in, whose reference is the pane's now.
    try std.testing.expectEqual(Refs{ .current = .released, .incoming = .held }, P.attachRefs(.replace, true, false));
    // A new renderer that does not start draws to nothing: both are given up.
    try std.testing.expectEqual(Refs{ .current = .released, .incoming = .released }, P.attachRefs(.replace, false, false));
    // No window: there is none passed in, and the pane's own is given up.
    try std.testing.expectEqual(P.Ref.released, P.attachRefs(.detach, true, false).current);
    try std.testing.expectEqual(P.Ref.released, P.attachRefs(.detach, true, false).incoming);
}

test "attachRefs: the window of a render thread the pane gave up stays with that thread" {
    const Refs = P.AttachRefs;
    // #159: the thread's EGL surface is still on the window it drew to, so the pane keeps out
    // of that reference; the thread gives it up if it ever ends. The one passed in is as before.
    try std.testing.expectEqual(Refs{ .current = .thread, .incoming = .held }, P.attachRefs(.replace, true, true));
    try std.testing.expectEqual(Refs{ .current = .thread, .incoming = .released }, P.attachRefs(.replace, false, true));
    try std.testing.expectEqual(P.Ref.thread, P.attachRefs(.detach, true, true).current);
    try std.testing.expectEqual(P.Ref.released, P.attachRefs(.detach, true, true).incoming);
}

/// References the panes of a test gave up, by window.
const Released = struct {
    var a: usize = 0;
    var b: usize = 0;
    /// The pane whose render thread must have ended before any reference is given up.
    var joined: ?*Pane = null;
    /// References given up while that pane still had a render thread.
    var under_thread: usize = 0;

    fn count(window: *anyopaque) void {
        if (window == @as(*anyopaque, &window_a)) a += 1;
        if (window == @as(*anyopaque, &window_b)) b += 1;
        if (joined) |p| if (p.thread != null) {
            under_thread += 1;
        };
    }
    fn watch() void {
        a = 0;
        b = 0;
        joined = null;
        under_thread = 0;
        P.host_release = count;
    }
    fn expect(want_a: usize, want_b: usize) !void {
        try std.testing.expectEqual(want_a, a);
        try std.testing.expectEqual(want_b, b);
    }
};

test "attach references: every attach gives up what attachRefs says, once" {
    Released.watch();
    defer P.host_release = null;
    const p = try newPane();
    defer p.destroy();

    // A first window whose renderer does not start (the host cannot start one).
    try std.testing.expectError(error.Unsupported, p.attachSurface(&window_a, 300, 200));
    try Released.expect(1, 0);

    // In place, as if a renderer drew to window_a: the reference passed in is one too
    // many. The tab overview does this for every pane when it opens and when it closes.
    p.window = &window_a;
    try p.attachSurface(&window_a, 300, 200);
    try Released.expect(2, 0);
    try p.attachSurface(&window_a, 320, 240);
    try Released.expect(3, 0);
    try std.testing.expectEqual(@as(?*anyopaque, &window_a), p.window);

    // Another window whose renderer does not start: the pane's own and the one passed in.
    try std.testing.expectError(error.Unsupported, p.attachSurface(&window_b, 300, 200));
    try Released.expect(4, 1);
    try std.testing.expectEqual(@as(?*anyopaque, null), p.window);

    // Detach: the pane's own; a pane without a window has none.
    p.window = &window_b;
    p.detachSurface();
    try Released.expect(4, 2);
    p.detachSurface();
    try Released.expect(4, 2);
}

test "attach in place: the window the pane draws to takes the size and nothing else changes" {
    const p = try newPane();
    defer p.destroy();
    // The host cannot start a renderer, so a first window is refused and changes nothing.
    try std.testing.expectError(error.Unsupported, p.attachSurface(&window_a, 300, 200));
    try std.testing.expectEqual(@as(?*anyopaque, null), p.window);

    // As if a renderer drew to window_a.
    p.window = &window_a;
    p.setFontSizePx(10); // cell 6x12, 80 columns = 480 px
    p.surface_w = 300;
    p.surface_h = 200;
    p.setScale(2, false);
    _ = p.pan(-50, -30, 0, 0);
    const pan_x = p.pan_x;
    const pan_y = p.pan_y;
    try std.testing.expect(pan_x > 0 and pan_y > 0);

    // The same window and size again (a preview becomes the shown pane, or back): the
    // renderer is woken and nothing else changes.
    p.wake = false;
    p.present_due = false;
    try p.attachSurface(&window_a, 300, 200);
    try std.testing.expect(p.wake);
    try std.testing.expect(p.present_due); // drawn even when it draws what the window shows
    try std.testing.expectEqual(@as(?*anyopaque, &window_a), p.window);
    try std.testing.expectEqual(@as(f32, 2), p.scale);
    try std.testing.expectEqual(pan_x, p.pan_x);
    try std.testing.expectEqual(pan_y, p.pan_y);
    try std.testing.expectEqual(@as(u8, 0), p.settle_frames);

    // Another size for the same window is taken without a new renderer, which then draws
    // until the window hands out buffers of that size.
    try p.attachSurface(&window_a, 320, 240);
    try std.testing.expectEqual(P.frames_after_resize, p.settle_frames);
    try std.testing.expectEqual(@as(u32, 320), p.surface_w);
    try std.testing.expectEqual(@as(u32, 240), p.surface_h);
    try std.testing.expectEqual(@as(?*anyopaque, &window_a), p.window);

    p.detachSurface();
    try std.testing.expectEqual(@as(?*anyopaque, null), p.window);
}

test "attach: another window, or a renderer that failed, starts again" {
    const p = try newPane();
    defer p.destroy();
    // As if a renderer drew to window_a. Starting again is what the host cannot do.
    p.window = &window_a;
    try std.testing.expectError(error.Unsupported, p.attachSurface(&window_b, 300, 200));
    try std.testing.expectEqual(@as(?*anyopaque, null), p.window);

    // The same window again, but its renderer gave up: in place would keep a dead surface.
    p.window = &window_a;
    p.render_failed = true;
    try std.testing.expectError(error.Unsupported, p.attachSurface(&window_a, 300, 200));
    try std.testing.expectEqual(@as(?*anyopaque, null), p.window);
    try std.testing.expect(!p.render_failed);
}

/// A render thread's drawing for `Renderer.run`: what `build` and `present` answer is
/// given, and the pane is told to quit with the last build.
const FakeDraw = struct {
    pane: *Pane,
    /// What each `build` answers, in order.
    builds: []const bool,
    /// The `present` that fails, counted from 0.
    present_fails_at: ?usize = null,
    /// Terminal output arrives during every build, so the pane has work again.
    output: bool = true,
    built: usize = 0,
    presented: usize = 0,
    /// `settle_frames` as each build found it.
    settle: [8]u8 = @splat(0),
    /// Its thread has ended (`drawMain`).
    ended: std.atomic.Value(bool) = .init(false),

    /// With the pane lock held, as the renderer's own.
    pub fn build(f: *FakeDraw) bool {
        const i = f.built;
        f.built += 1;
        f.settle[i] = f.pane.settle_frames;
        if (f.output) f.pane.wake = true;
        if (f.built == f.builds.len) f.pane.quit = true;
        return f.builds[i];
    }

    pub fn present(f: *FakeDraw) bool {
        const i = f.presented;
        f.presented += 1;
        return f.present_fails_at != i;
    }
};

/// `Renderer.run` on the test's own thread, with a link that no pane gives up.
fn runHere(p: *Pane, draw: anytype) void {
    var link: P.RenderLink = .{ .gpa = std.testing.allocator, .window = &window_a, .glyphs = no_glyphs };
    Renderer.run(p, &link, draw);
}

test "render loop: a window that does not take a frame ends the loop" {
    const p = try newPane();
    defer p.destroy();
    var draw: FakeDraw = .{ .pane = p, .builds = &.{ true, true, true, true }, .present_fails_at = 1 };
    runHere(p, &draw);
    // The frame that failed was the last one built: nothing is drawn to a dead surface.
    try std.testing.expectEqual(@as(usize, 2), draw.built);
    try std.testing.expectEqual(@as(usize, 2), draw.presented);
    try std.testing.expect(p.render_failed);
    // It ended by itself, not because the pane asked.
    try std.testing.expect(!p.quit);
}

test "render loop: frames after a resize count only when drawn" {
    const p = try newPane();
    defer p.destroy();
    // A build that fails inside the frames after a resize does not spend one of them.
    p.settle_frames = P.frames_after_resize;
    var draw: FakeDraw = .{ .pane = p, .builds = &.{ true, false, false, true, true, true } };
    runHere(p, &draw);
    try std.testing.expectEqualSlices(u8, &.{ 3, 2, 2, 2, 1, 0 }, draw.settle[0..draw.built]);
    try std.testing.expectEqual(@as(usize, 4), draw.presented);
    try std.testing.expectEqual(@as(u8, 0), p.settle_frames);
    try std.testing.expect(!p.render_failed);

    // Nor does it make the thread draw again on its own: with nothing else to draw the
    // thread waits, and the frames are still owed.
    p.quit = false;
    p.wake = true;
    p.settle_frames = P.frames_after_resize;
    var idle: FakeDraw = .{ .pane = p, .builds = &.{false}, .output = false };
    runHere(p, &idle);
    try std.testing.expect(!p.wake);
    try std.testing.expectEqual(P.frames_after_resize, p.settle_frames);

    // A frame that was drawn does: the thread draws the next one without being asked.
    p.quit = false;
    p.wake = true;
    var one: FakeDraw = .{ .pane = p, .builds = &.{true}, .output = false };
    runHere(p, &one);
    try std.testing.expect(p.wake);
    try std.testing.expectEqual(P.frames_after_resize - 1, p.settle_frames);
}

/// Wakes a pane after 2 s unless told the loop has returned: a loop that waits for a wake
/// that never comes would hang the test.
const Watchdog = struct {
    pane: *Pane,
    finished: std.atomic.Value(bool) = .init(false),
    fired: std.atomic.Value(bool) = .init(false),

    fn watch(w: *Watchdog) void {
        while (!w.finished.load(.acquire)) {
            // Two seconds without the loop returning: the deadline is not waking it, so this does.
            var waited: u32 = 0;
            while (!w.finished.load(.acquire) and waited < 400) : (waited += 1) {
                // A raw sleep: the test clock is not for a thread of its own, and this one only counts.
                var ts: std.c.timespec = .{ .sec = 0, .nsec = 5 * std.time.ns_per_ms };
                _ = std.c.nanosleep(&ts, null);
            }
            if (w.finished.load(.acquire)) return;
            w.fired.store(true, .release);
            w.pane.lock.lock();
            w.pane.wake = true;
            w.pane.lock.signal();
            w.pane.lock.unlock();
        }
    }
};

/// A pane with 100 lines of history, its offset waiting to rest after a drag of 4 px.
fn paneWaitingToRest() !*Pane {
    const p = try newPane();
    errdefer p.destroy();
    p.setFontSizePx(10);
    p.surface_h = 288;
    var i: usize = 0;
    while (i < 100) : (i += 1) p.write("line\r\n");
    _ = p.pan(0, 4, 0, 0);
    return p;
}

test "render loop: while the scroll offset waits to rest, the thread sleeps until that is due" {
    const p = try paneWaitingToRest();
    defer p.destroy();
    var watchdog: Watchdog = .{ .pane = p };
    const thread = try std.Thread.spawn(.{}, Watchdog.watch, .{&watchdog});
    // No output, so nothing else wakes the thread: the offset's settle is due 150 ms after the pan.
    var draw: FakeDraw = .{ .pane = p, .builds = &.{ true, true, true }, .output = false };
    runHere(p, &draw);
    watchdog.finished.store(true, .release);
    thread.join();
    try std.testing.expect(!watchdog.fired.load(.acquire)); // woken by the clock, not by the watchdog
    try std.testing.expectEqual(@as(usize, 3), draw.built);
    try std.testing.expectEqual(@as(usize, 3), draw.presented);
}

test "render loop: a frame that could not be built does not make the thread try again for the offset" {
    const p = try paneWaitingToRest();
    defer p.destroy();
    var draw: FakeDraw = .{ .pane = p, .builds = &.{false} };
    runHere(p, &draw);
    try std.testing.expectEqual(@as(usize, 1), draw.built);
    try std.testing.expectEqual(@as(f32, 0), p.scrollOffsetPx()); // the offset rests with the frame
}

/// The body of a render thread with a drawing of the test's, for `Pane.startThread`: the loop,
/// then the link's last act, as `Renderer.threadMain` has them without EGL. `D` says when the
/// thread has ended (`ended`), after that last act.
fn drawMain(comptime D: type) fn (*Pane, *P.RenderLink, *D) void {
    return struct {
        fn main(p: *Pane, link: *P.RenderLink, d: *D) void {
            Renderer.run(p, link, d);
            link.end();
            d.ended.store(true, .release);
        }
    }.main;
}

/// Wait up to `ms` for a thread to say it has ended.
fn waitEnded(ended: *const std.atomic.Value(bool), ms: u32) bool {
    for (0..ms) |_| {
        if (ended.load(.acquire)) return true;
        std.Io.sleep(std.testing.io, .fromMilliseconds(1), .awake) catch {};
    }
    return ended.load(.acquire);
}

/// Start a render thread on `window_a` whose first frame the window does not take, and
/// wait until it has said so.
fn startFailingRenderer(p: *Pane, draw: *FakeDraw) !void {
    draw.* = .{ .pane = p, .builds = &.{ true, true, true, true }, .present_fails_at = 0 };
    try p.startThread(&window_a, 300, 200, drawMain(FakeDraw), .{draw});
    // About 5 s: a loop that ends without saying so must fail the test, not hang it.
    for (0..5000) |_| {
        p.lock.lock();
        const failed = p.render_failed;
        p.lock.unlock();
        if (failed) return;
        std.Io.sleep(std.testing.io, .fromMilliseconds(1), .awake) catch {};
    }
    return error.TestUnexpectedResult;
}

test "a render thread that ended by itself is joined by the next attach or detach" {
    Released.watch();
    defer P.host_release = null;
    const p = try newPane();
    defer p.destroy();
    var draw: FakeDraw = undefined;
    // A window released under a render thread that is not joined yet would be freed
    // under its EGL surface: every reference here goes after the join.
    Released.joined = p;
    defer Released.joined = null;

    // The same window again: not in place, the thread is joined and a new renderer asked
    // for (which the host cannot start, so both references are given up).
    try startFailingRenderer(p, &draw);
    try std.testing.expectEqual(P.AttachAction.replace, P.attachStep(p.window, !p.render_failed, &window_a));
    try std.testing.expectError(error.Unsupported, p.attachSurface(&window_a, 300, 200));
    try std.testing.expectEqual(@as(?std.Thread, null), p.thread);
    try std.testing.expectEqual(@as(usize, 1), draw.built);
    try std.testing.expectEqual(@as(?*anyopaque, null), p.window);
    try std.testing.expect(!p.render_failed);
    try Released.expect(2, 0);

    // Detach: joined, and the pane's reference given up once.
    try startFailingRenderer(p, &draw);
    p.detachSurface();
    try std.testing.expectEqual(@as(?std.Thread, null), p.thread);
    try std.testing.expectEqual(@as(usize, 1), draw.built);
    try std.testing.expect(!p.render_failed);
    try Released.expect(3, 0);
    try std.testing.expectEqual(@as(usize, 0), Released.under_thread);
}

/// A drawing whose `present` does not return until the test lets it go, as a swap stuck in
/// the platform (#117).
const StuckDraw = struct {
    lock: P.Lock = .{},
    /// `present` was called and waits.
    stuck: bool = false,
    let_go: bool = false,
    /// Its thread has ended (`drawMain`).
    ended: std.atomic.Value(bool) = .init(false),

    pub fn build(_: *StuckDraw) bool {
        return true;
    }

    pub fn present(d: *StuckDraw) bool {
        d.lock.lock();
        defer d.lock.unlock();
        d.stuck = true;
        d.lock.signal();
        while (!d.let_go) d.lock.wait();
        return true;
    }

    /// Wait until `present` is stuck, 5 s at most.
    fn waitStuck(d: *StuckDraw) !void {
        d.lock.lock();
        defer d.lock.unlock();
        for (0..500) |_| {
            if (d.stuck) return;
            _ = d.lock.timedWait(10 * std.time.ns_per_ms);
        }
        if (!d.stuck) return error.TestUnexpectedResult;
    }

    fn letGo(d: *StuckDraw) void {
        d.lock.lock();
        defer d.lock.unlock();
        d.let_go = true;
        d.lock.signal();
    }

    /// Whatever the test found: let `present` go and give the thread time to end, so that the
    /// thread does not outlive the test's stack.
    fn finish(d: *StuckDraw) void {
        d.letGo();
        _ = waitEnded(&d.ended, 5000);
    }
};

/// A drawing that draws the frame it is woken for and then waits for the next, as a renderer
/// with nothing more to draw.
const IdleDraw = struct {
    presented: std.atomic.Value(usize) = .init(0),
    /// Its thread has ended (`drawMain`).
    ended: std.atomic.Value(bool) = .init(false),

    pub fn build(_: *IdleDraw) bool {
        return true;
    }

    pub fn present(d: *IdleDraw) bool {
        _ = d.presented.fetchAdd(1, .release);
        return true;
    }

    /// Wait until a frame went to the window, 5 s at most.
    fn waitPresented(d: *IdleDraw) !void {
        for (0..5000) |_| {
            if (d.presented.load(.acquire) > 0) return;
            std.Io.sleep(std.testing.io, .fromMilliseconds(1), .awake) catch {};
        }
        return error.TestUnexpectedResult;
    }
};

/// Detach a pane whose render thread is stuck (`StuckDraw`) and say how long the detach took.
/// A detach that waits for the thread for good would hang the test: past the bound and 3 s
/// more, the stuck drawing is let go, and the test fails.
fn detachStuck(p: *Pane, stuck: *StuckDraw) !i128 {
    const Guard = struct {
        stuck: *StuckDraw,
        done: std.atomic.Value(bool) = .init(false),
        fired: std.atomic.Value(bool) = .init(false),

        fn run(g: *@This()) void {
            const deadline = P.monoNow() + P.stop_wait_ns + 3 * std.time.ns_per_s;
            while (!g.done.load(.acquire)) {
                if (P.monoNow() >= deadline) {
                    g.fired.store(true, .release);
                    g.stuck.letGo();
                    return;
                }
                var ts: std.c.timespec = .{ .sec = 0, .nsec = 5 * std.time.ns_per_ms };
                _ = std.c.nanosleep(&ts, null);
            }
        }
    };
    var guard: Guard = .{ .stuck = stuck };
    const thread = try std.Thread.spawn(.{}, Guard.run, .{&guard});
    const start = P.monoNow();
    p.detachSurface();
    const waited = P.monoNow() - start;
    guard.done.store(true, .release);
    thread.join();
    // The detach waited until the thread was let go: it would have waited for good.
    if (guard.fired.load(.acquire)) return error.TestUnexpectedResult;
    return waited;
}

const ms_ns = std.time.ns_per_ms;

/// No give-up of late (`P.give_up_until_ns`): a test that gives a thread up clears it before and
/// after, so that its give-up shortens no other test's wait.
fn noBurst() void {
    P.give_up_until_ns.store(0, .monotonic);
}

test "Lock.waitUntil: the deadline is a time on the monotonic clock" {
    // #159: the wait for a render thread must not grow when the wall clock steps back. A wait
    // that read the deadline on the wall clock would find it long past, and return at once.
    var l: P.Lock = .{};
    l.lock();
    defer l.unlock();
    const start = P.monoNow();
    while (!l.waitUntil(start + 50 * ms_ns)) {} // nothing signals: only a spurious wake comes back
    try std.testing.expect(P.monoNow() - start >= 50 * ms_ns);
    // A deadline already past returns at once.
    const past = P.monoNow();
    try std.testing.expect(l.waitUntil(past - ms_ns));
    try std.testing.expect(P.monoNow() - past < 50 * ms_ns);
}

/// Counts the lines a pane's wait writes when its thread is late to leave (`P.host_late_leave`),
/// and when the last came. The wait runs on the test's thread.
const LateLeave = struct {
    var lines: usize = 0;
    var at: i128 = 0;

    fn count(_: *anyopaque) void {
        lines += 1;
        at = P.monoNow();
    }
    fn watch() void {
        lines = 0;
        at = 0;
        P.host_late_leave = count;
    }
};

/// The thread's side of a link for the tests below. It is inside the pane from the start (the
/// test enters for it), leaves after `inside_ns` and says when, then ends once the test is done
/// with the link, or 1 s after it left: a wait that misses the leave then ends, and the test fails
/// instead of hanging. Given up, it frees the link as it ends.
const Leaver = struct {
    link: *P.RenderLink,
    inside_ns: u64,
    /// When it left (`monoNow`); 0 while it is inside.
    left: std.atomic.Value(i64) = .init(0),
    looked: std.atomic.Value(bool) = .init(false),

    fn run(v: *Leaver) void {
        sleepNs(v.inside_ns);
        const left = P.monoNow();
        v.left.store(@intCast(left), .release);
        v.link.leave();
        while (!v.looked.load(.acquire) and P.monoNow() < left + std.time.ns_per_s) sleepNs(ms_ns);
        v.link.end();
    }
};

test "render link: a thread inside the pane when the wait runs out is given up only once it leaves" {
    // #159: a pane freed under a thread that reads it would be a use after free. A thread in the
    // pane waits there for the pane's lock and the build, so the wait for it to leave is short.
    LateLeave.watch();
    defer P.host_late_leave = null;
    const link = try P.RenderLink.create(std.testing.allocator, &window_a, no_glyphs);
    try std.testing.expect(link.enter());
    var leaver: Leaver = .{ .link = link, .inside_ns = 100 * ms_ns };
    const thread = try std.Thread.spawn(.{}, Leaver.run, .{&leaver});
    const ended = link.waitEnd(20 * ms_ns);
    const returned = P.monoNow();
    const left = leaver.left.load(.acquire);
    // Given up, it never enters again.
    const entered = left != 0 and link.enter();
    leaver.looked.store(true, .release);
    thread.join();
    if (ended) link.destroy(); // not given up: the link is the test's
    try std.testing.expect(!ended);
    try std.testing.expect(left != 0 and returned >= left); // not at 20 ms, while it was inside
    try std.testing.expect(returned - left < 250 * ms_ns); // its leave wakes the wait
    try std.testing.expect(!entered);
    try std.testing.expectEqual(@as(usize, 0), LateLeave.lines);
}

test "render link: a wait for a thread long to leave the pane says so once, while it is inside" {
    // #159: past the bound, the wait for a thread inside the pane has no end of its own. One that
    // goes on shows in the log, before the thread leaves.
    LateLeave.watch();
    defer P.host_late_leave = null;
    const link = try P.RenderLink.create(std.testing.allocator, &window_a, no_glyphs);
    try std.testing.expect(link.enter());
    const bound = 20 * ms_ns;
    var leaver: Leaver = .{ .link = link, .inside_ns = bound + P.leave_late_ns + 400 * ms_ns };
    const start = P.monoNow();
    const thread = try std.Thread.spawn(.{}, Leaver.run, .{&leaver});
    const ended = link.waitEnd(bound);
    const left = leaver.left.load(.acquire);
    leaver.looked.store(true, .release);
    thread.join();
    if (ended) link.destroy();
    try std.testing.expect(!ended);
    try std.testing.expectEqual(@as(usize, 1), LateLeave.lines);
    try std.testing.expect(LateLeave.at >= start + bound + P.leave_late_ns); // not before
    try std.testing.expect(LateLeave.at < left); // while it was still inside
}

test "render link: a thread that ends within the wait is not given up" {
    var link: P.RenderLink = .{ .gpa = std.testing.allocator, .window = &window_a, .glyphs = no_glyphs };
    const Ender = struct {
        fn run(l: *P.RenderLink) void {
            var ts: std.c.timespec = .{ .sec = 0, .nsec = 20 * ms_ns };
            _ = std.c.nanosleep(&ts, null);
            l.end();
        }
    };
    const thread = try std.Thread.spawn(.{}, Ender.run, .{&link});
    const start = P.monoNow();
    const ended = link.waitEnd(2000 * ms_ns);
    const waited = P.monoNow() - start;
    thread.join();
    try std.testing.expect(ended);
    try std.testing.expect(waited < 1000 * ms_ns); // at its end, not at the bound
}

test "a render thread that ends in time is joined, and its window given up after it ended" {
    // #159 changes nothing here: the detach waits for the thread and joins it, as before.
    Released.watch();
    defer P.host_release = null;
    const p = try newPane();
    defer p.destroy();
    Released.joined = p;
    defer Released.joined = null;
    var draw: IdleDraw = .{};
    try p.startThread(&window_a, 300, 200, drawMain(IdleDraw), .{&draw});
    try draw.waitPresented();

    const start = P.monoNow();
    p.detachSurface();
    try std.testing.expect(P.monoNow() - start < P.stop_wait_ns / 2);
    try std.testing.expect(draw.ended.load(.acquire)); // joined: it had ended when the detach returned
    try std.testing.expectEqual(@as(?std.Thread, null), p.thread);
    try Released.expect(1, 0);
    try std.testing.expectEqual(@as(usize, 0), Released.under_thread);
}

test "a render thread stuck in the platform is given up after the bound, and its pane can be freed" {
    // #159: main waits in a detach with Core.lock held (`surfaceDestroyed`), and velo-control does
    // when the server closes a pane. A thread stuck in a swap (#117) must stop neither for good.
    Released.watch();
    defer P.host_release = null;
    noBurst();
    defer noBurst();
    var unmapping: Unmapping = .{};
    const p = try Pane.create(unmapping.allocator(), .{ .ctx = &dummy, .rasterize = noGlyph });
    var freed = false;
    defer if (!freed) p.destroy();
    var stuck: StuckDraw = .{};
    try p.startThread(&window_a, 300, 200, drawMain(StuckDraw), .{&stuck});
    defer stuck.finish();
    try stuck.waitStuck();

    const waited = try detachStuck(p, &stuck);
    try std.testing.expect(waited >= P.stop_wait_ns);
    try std.testing.expect(waited < P.stop_wait_ns + 500 * ms_ns);
    try std.testing.expectEqual(@as(?std.Thread, null), p.thread);
    try std.testing.expectEqual(@as(?*anyopaque, null), p.window);
    // The thread's EGL surface is still on its window: the pane keeps out of that reference.
    try Released.expect(0, 0);

    // The pane goes while the thread is still stuck, as when the server closes it.
    p.destroy();
    freed = true;
    // The swap returns at last. The thread ends without the freed pane, whose pages are gone (a
    // touch would fault), and gives up its window's reference itself, once. The link it shared
    // with the pane is its to free: nothing is left allocated.
    stuck.letGo();
    try std.testing.expect(waitEnded(&stuck.ended, 5000));
    try Released.expect(1, 0);
    try std.testing.expectEqual(@as(usize, 0), unmapping.live.load(.monotonic));
}

test "render threads stuck at once cost one bound and a short wait for each pane stopped after" {
    // #159: `HostConnection.destroy` and Core's sweep of closed panes stop the panes one after
    // another, and #117's sync of the whole window can leave several threads stuck at once. A
    // bound for each would add up to an ANR (5 s): after a give-up, a stop waits briefly.
    Released.watch();
    defer P.host_release = null;
    noBurst();
    defer noBurst();
    var stuck: [3]StuckDraw = @splat(.{});
    var panes: [3]*Pane = undefined;
    var made: usize = 0;
    var started: usize = 0;
    defer for (panes[0..made]) |p| p.destroy();
    defer for (stuck[0..started]) |*s| s.finish();
    for (&panes, &stuck) |*p, *s| {
        p.* = try newPane();
        made += 1;
        try p.*.startThread(&window_a, 300, 200, drawMain(StuckDraw), .{s});
        started += 1;
        try s.waitStuck();
    }

    var waited: [3]i128 = undefined;
    for (panes, &stuck, &waited) |p, *s, *w| w.* = try detachStuck(p, s);
    // The first is given up after the bound, as a pane alone.
    try std.testing.expect(waited[0] >= P.stop_wait_ns);
    // Each one after it still has its chance to end, a short one.
    for (waited[1..]) |w| {
        try std.testing.expect(w >= P.burst_wait_ns);
        try std.testing.expect(w < P.burst_wait_ns + 300 * ms_ns);
    }
    try std.testing.expect(waited[0] + waited[1] + waited[2] < P.stop_wait_ns + 3 * P.burst_wait_ns + 500 * ms_ns);
    // Each thread keeps its window's reference until it ends.
    try Released.expect(0, 0);
}

test "after giving a render thread up, a pane starts and stops the next one as usual, untouched by it" {
    Released.watch();
    defer P.host_release = null;
    noBurst();
    defer noBurst();
    const p = try newPane();
    defer p.destroy();
    var stuck: StuckDraw = .{};
    try p.startThread(&window_a, 300, 200, drawMain(StuckDraw), .{&stuck});
    defer stuck.finish();
    try stuck.waitStuck();
    _ = try detachStuck(p, &stuck);

    // The next attach starts a new thread, on another window.
    var next: IdleDraw = .{};
    try p.startThread(&window_b, 300, 200, drawMain(IdleDraw), .{&next});
    try next.waitPresented();

    // The thread given up ends now, while the test holds the pane's lock: one that took the
    // lock again would not end.
    p.lock.lock();
    stuck.letGo();
    const ended = waitEnded(&stuck.ended, 1000);
    p.lock.unlock();
    try std.testing.expect(ended);
    try Released.expect(1, 0); // its own window's reference, from the thread

    // The new thread runs on as it did, and stops at once when asked.
    try std.testing.expect(!p.render_failed);
    try std.testing.expect(!next.ended.load(.acquire));
    const start = P.monoNow();
    p.detachSurface();
    try std.testing.expect(P.monoNow() - start < P.stop_wait_ns / 2);
    try std.testing.expect(next.ended.load(.acquire));
    try Released.expect(1, 1);
}

/// A stop waits `burst_wait_ns`, as one right after another give-up: the tests below give threads
/// up and need not wait the whole bound for it. Clear it with `noBurst`.
fn burst() void {
    P.give_up_until_ns.store(@intCast(P.monoNow() + P.stop_wait_ns), .monotonic);
}

const CountedSource = Host.CountedSource;

fn sourceRefs(source: *CountedSource) u32 {
    return source.refs.count.load(.monotonic);
}

test "glyph source: a render thread that ends in time holds a reference to it until it is joined" {
    // #178: the core (jni.zig's `Handle`) holds the source's first reference, and the link of
    // each render thread one more.
    var unmapping: Unmapping = .{};
    var watch: CountedSource.Watch = .{};
    const source = try CountedSource.create(unmapping.allocator(), &watch);
    var dropped = false;
    defer if (!dropped) source.refs.drop();
    const p = try Pane.create(unmapping.allocator(), source.source());
    var freed = false;
    defer if (!freed) p.destroy();
    var draw: IdleDraw = .{};
    try p.startThread(&window_a, 300, 200, drawMain(IdleDraw), .{&draw});
    try draw.waitPresented();
    try std.testing.expectEqual(@as(u32, 2), sourceRefs(source));

    p.detachSurface();
    try std.testing.expect(draw.ended.load(.acquire)); // joined
    try std.testing.expectEqual(@as(u32, 1), sourceRefs(source));

    // The core goes: its panes, then its own reference, the last one.
    p.destroy();
    freed = true;
    try std.testing.expectEqual(@as(usize, 0), watch.freesNow());
    source.refs.drop();
    dropped = true;
    try std.testing.expectEqual(@as(usize, 1), watch.freesNow());
    try std.testing.expectEqual(@as(usize, 0), unmapping.live.load(.monotonic));
}

test "glyph source: a render thread given up keeps its reference until it ends, before the core goes" {
    // #178: a thread given up may still call the source. When it ends, the core's reference is
    // the last one, and the core frees the source when it goes.
    noBurst();
    defer noBurst();
    var unmapping: Unmapping = .{};
    var watch: CountedSource.Watch = .{};
    const source = try CountedSource.create(unmapping.allocator(), &watch);
    var dropped = false;
    defer if (!dropped) source.refs.drop();
    const p = try Pane.create(unmapping.allocator(), source.source());
    var freed = false;
    defer if (!freed) p.destroy();
    var stuck: StuckDraw = .{};
    try p.startThread(&window_a, 300, 200, drawMain(StuckDraw), .{&stuck});
    defer stuck.finish();
    try stuck.waitStuck();
    burst();
    _ = try detachStuck(p, &stuck);
    try std.testing.expect(!stuck.ended.load(.acquire)); // given up
    try std.testing.expectEqual(@as(u32, 2), sourceRefs(source));

    stuck.letGo();
    try std.testing.expect(waitEnded(&stuck.ended, 5000));
    try std.testing.expectEqual(@as(u32, 1), sourceRefs(source));
    try std.testing.expectEqual(@as(usize, 0), watch.freesNow());

    p.destroy();
    freed = true;
    source.refs.drop();
    dropped = true;
    try std.testing.expectEqual(@as(usize, 1), watch.freesNow());
    try std.testing.expectEqual(@as(usize, 0), unmapping.live.load(.monotonic));
}

test "glyph source: a render thread given up frees the source when it ends, after the core went" {
    // #178: a disconnect gives the thread up, frees the core and drops the core's reference. The
    // source then lives on for the thread alone, and the thread frees it as it ends.
    noBurst();
    defer noBurst();
    var unmapping: Unmapping = .{};
    var watch: CountedSource.Watch = .{};
    const source = try CountedSource.create(unmapping.allocator(), &watch);
    var dropped = false;
    defer if (!dropped) source.refs.drop();
    const p = try Pane.create(unmapping.allocator(), source.source());
    var freed = false;
    defer if (!freed) p.destroy();
    var stuck: StuckDraw = .{};
    try p.startThread(&window_a, 300, 200, drawMain(StuckDraw), .{&stuck});
    defer stuck.finish();
    try stuck.waitStuck();
    burst();
    _ = try detachStuck(p, &stuck);
    try std.testing.expect(!stuck.ended.load(.acquire)); // given up

    p.destroy();
    freed = true;
    source.refs.drop();
    dropped = true;
    try std.testing.expectEqual(@as(usize, 0), watch.freesNow());
    try std.testing.expectEqual(@as(u32, 1), sourceRefs(source));

    stuck.letGo();
    try std.testing.expect(waitEnded(&stuck.ended, 5000));
    try std.testing.expectEqual(@as(usize, 1), watch.freesNow());
    try std.testing.expectEqual(@as(usize, 0), unmapping.live.load(.monotonic));
}

test "box drawing classification and geometry" {
    try std.testing.expectEqual(BoxDraw.Kind.lines, BoxDraw.kind(0x2502));
    try std.testing.expectEqual([4]u2{ 1, 0, 1, 0 }, BoxDraw.lineWeights(0x2502));
    try std.testing.expectEqual(BoxDraw.Kind.arc, BoxDraw.kind(0x256D));
    try std.testing.expectEqual(BoxDraw.Kind.block, BoxDraw.kind(0x2588));
    try std.testing.expectEqual(BoxDraw.Kind.none, BoxDraw.kind('a'));
    try std.testing.expectEqual([4]u2{ 3, 3, 3, 3 }, BoxDraw.lineWeights(0x256C));

    const w = 10;
    const h = 20;
    var px: [w * h]u8 = undefined;
    // │ spans top to bottom row.
    try std.testing.expect(BoxDraw.render(0x2502, &px, w, h));
    try std.testing.expect(px[w / 2] == 255 and px[(h - 1) * w + w / 2] == 255);
    try std.testing.expect(px[0] == 0);
    // ─ spans left to right edge.
    _ = BoxDraw.render(0x2500, &px, w, h);
    try std.testing.expect(px[(h / 2) * w] == 255 and px[(h / 2) * w + w - 1] == 255);
    // ╭ reaches right edge and bottom edge, not top-left.
    _ = BoxDraw.render(0x256D, &px, w, h);
    try std.testing.expect(px[(h / 2) * w + w - 1] > 0);
    try std.testing.expect(px[(h - 1) * w + w / 2] > 0);
    try std.testing.expect(px[0] == 0);
    // █ fills everything, ▀ only the top half.
    _ = BoxDraw.render(0x2588, &px, w, h);
    for (px) |v| try std.testing.expectEqual(@as(u8, 255), v);
    _ = BoxDraw.render(0x2580, &px, w, h);
    try std.testing.expect(px[0] == 255 and px[(h - 1) * w] == 0);
}

/// The digits of every BLOCK SEXTANT-n and BLOCK OCTANT-n name in UnicodeData.txt, in code
/// point order from U+1FB00 and from U+1CD00: the parts each code point names (#857).
const sextant_names =
    \\1 2 12 3 13 23 123 4 14 24 124 34 134 234 1234 5 15 25 125 35 235 1235 45 145 245 1245 345 1345
    \\2345 12345 6 16 26 126 36 136 236 1236 46 146 1246 346 1346 2346 12346 56 156 256 1256 356 1356
    \\2356 12356 456 1456 2456 12456 3456 13456 23456
;

const octant_names =
    \\3 23 123 4 14 124 34 134 234 5 15 25 125 135 235 1235 45 145 245 1245 345 1345 2345 12345 6 16
    \\26 126 36 136 236 1236 146 246 1246 346 1346 2346 12346 56 156 256 1256 356 1356 2356 12356 456
    \\1456 2456 12456 3456 13456 23456 17 27 127 37 137 237 1237 47 147 247 1247 347 1347 2347 12347
    \\157 257 1257 357 2357 12357 457 1457 12457 3457 13457 23457 67 167 267 1267 367 1367 2367 12367
    \\467 1467 2467 12467 3467 13467 23467 123467 567 1567 2567 12567 3567 13567 23567 123567 4567
    \\14567 24567 124567 34567 134567 234567 1234567 18 28 128 38 138 238 1238 48 148 248 1248 348
    \\1348 2348 12348 58 158 258 1258 358 1358 2358 12358 458 1458 2458 12458 3458 13458 23458 123458
    \\168 268 1268 368 2368 12368 468 1468 12468 3468 13468 23468 568 1568 2568 12568 3568 13568 23568
    \\123568 4568 14568 24568 124568 34568 134568 234568 1234568 178 278 1278 378 1378 2378 12378 478
    \\1478 2478 12478 3478 13478 23478 123478 578 1578 2578 12578 3578 13578 23578 123578 4578 14578
    \\24578 124578 34578 134578 234578 1234578 678 1678 2678 12678 3678 13678 23678 123678 4678 14678
    \\24678 124678 34678 134678 234678 1234678 15678 25678 125678 35678 235678 1235678 45678 145678
    \\1245678 1345678 2345678
;

/// Whether `names`, the digits of one of those names, lists part `part`.
fn namesPart(names: []const u8, part: u8) bool {
    return std.mem.indexOfScalar(u8, names, '0' + part) != null;
}

/// The place in `names` of the entry whose digits are `digits`.
fn indexOfNames(names: []const u8, digits: []const u8) ?usize {
    var it = std.mem.tokenizeAny(u8, names, " \n");
    var index: usize = 0;
    while (it.next()) |entry| : (index += 1) {
        if (std.mem.eql(u8, entry, digits)) return index;
    }
    return null;
}

/// Whether the mosaic `names` lists is the one painted in `px`, a cell `w` by `h` that is two
/// columns wide and `rows` tall. A pixel is painted to the full where its part is named and not
/// at all where it is not. A pixel's part is the one its middle lies in, except that a pixel an
/// ideal dividing line passes through, or that begins at one, belongs to the part below or to
/// the right of the line: the rule the half blocks and the quadrants cut a cell by.
fn mosaicPaintedAs(px: []const u8, w: i32, h: i32, rows: i32, names: []const u8) bool {
    var y: i32 = 0;
    while (y < h) : (y += 1) {
        // Each ideal line above the pixel's bottom edge is one row of the mosaic crossed.
        var row: usize = 0;
        for (1..@as(usize, @intCast(rows))) |line| {
            if (h * @as(i32, @intCast(line)) < (y + 1) * rows) row = line;
        }
        var x: i32 = 0;
        while (x < w) : (x += 1) {
            const column: usize = @intFromBool(2 * (x + 1) > w);
            const part: u8 = @intCast(2 * row + column + 1);
            if ((px[@intCast(y * w + x)] == 255) != namesPart(names, part)) return false;
        }
    }
    return true;
}

/// The first pixel of the row `y` of `px`, a cell `w` wide, that is painted to the full, and the
/// first after it that is not: where a glyph's paint starts and ends, `w` for both when the row
/// is not painted at all.
fn paintSpan(px: []const u8, w: i32, y: i32) [2]i32 {
    var x: i32 = 0;
    while (x < w and px[@intCast(y * w + x)] != 255) : (x += 1) {}
    const first = x;
    while (x < w and px[@intCast(y * w + x)] == 255) : (x += 1) {}
    return .{ first, x };
}

/// `paintSpan` of the column `x` of a cell `h` tall.
fn paintSpanOfColumn(px: []const u8, w: i32, h: i32, x: i32) [2]i32 {
    var y: i32 = 0;
    while (y < h and px[@intCast(y * w + x)] != 255) : (y += 1) {}
    const first = y;
    while (y < h and px[@intCast(y * w + x)] == 255) : (y += 1) {}
    return .{ first, y };
}

test "every sextant and octant is procedural and fills the parts its name lists, at any cell size" {
    const Set = struct { names: []const u8, first: u32, rows: i32 };
    const sizes = [_][2]i32{ .{ 10, 20 }, .{ 13, 27 }, .{ 24, 49 }, .{ 7, 13 }, .{ 33, 53 } };
    var px: [64 * 64]u8 = undefined;
    for ([_]Set{
        .{ .names = sextant_names, .first = 0x1FB00, .rows = 3 },
        .{ .names = octant_names, .first = 0x1CD00, .rows = 4 },
    }) |set| {
        var it = std.mem.tokenizeAny(u8, set.names, " \n");
        var index: usize = 0;
        while (it.next()) |names| : (index += 1) {
            const cp = set.first + @as(u32, @intCast(index));
            errdefer std.debug.print("U+{X:0>5}, named {s}\n", .{ cp, names });
            try std.testing.expect(BoxDraw.isProcedural(cp));
            try std.testing.expectEqual(BoxDraw.Kind.mosaic, BoxDraw.kind(cp));
            for (sizes) |size| {
                const w: u32 = @intCast(size[0]);
                const h: u32 = @intCast(size[1]);
                try std.testing.expect(BoxDraw.render(cp, &px, w, h));
                try std.testing.expect(mosaicPaintedAs(&px, size[0], size[1], set.rows, names));
            }
        }
        // The names reach the end of the range: the code point after the last is no mosaic.
        try std.testing.expect(!BoxDraw.isProcedural(set.first + @as(u32, @intCast(index))));
    }
}

test "sextants and octants that name every part of the mosaic between them paint each pixel of a cell exactly once, on the seams of the half blocks" {
    const Set = struct { names: []const u8, first: u32, parts: u8, paired: usize };
    const sizes = [_][2]i32{ .{ 10, 20 }, .{ 13, 27 }, .{ 24, 49 }, .{ 7, 13 } };
    var a: [64 * 64]u8 = undefined;
    var b: [64 * 64]u8 = undefined;
    for ([_]Set{
        // Every sextant has its complement among the sextants; 224 of the 230 octants do.
        .{ .names = sextant_names, .first = 0x1FB00, .parts = 6, .paired = 60 },
        .{ .names = octant_names, .first = 0x1CD00, .parts = 8, .paired = 224 },
    }) |set| {
        var paired: usize = 0;
        var it = std.mem.tokenizeAny(u8, set.names, " \n");
        var index: usize = 0;
        while (it.next()) |names| : (index += 1) {
            // The parts the name leaves out.
            var rest: [8]u8 = undefined;
            var n: usize = 0;
            for (1..@as(usize, set.parts) + 1) |part| {
                if (!namesPart(names, @intCast(part))) {
                    rest[n] = '0' + @as(u8, @intCast(part));
                    n += 1;
                }
            }
            const other = indexOfNames(set.names, rest[0..n]) orelse continue;
            paired += 1;
            const cp = set.first + @as(u32, @intCast(index));
            const other_cp = set.first + @as(u32, @intCast(other));
            for (sizes) |size| {
                const w: u32 = @intCast(size[0]);
                const h: u32 = @intCast(size[1]);
                const count: usize = @intCast(w * h);
                errdefer std.debug.print("U+{X:0>5} and U+{X:0>5}, {d} by {d}\n", .{ cp, other_cp, size[0], size[1] });
                try std.testing.expect(BoxDraw.render(cp, &a, w, h));
                try std.testing.expect(BoxDraw.render(other_cp, &b, w, h));
                for (a[0..count], b[0..count]) |pa, pb| try std.testing.expect((pa == 255) != (pb == 255));
            }
        }
        try std.testing.expectEqual(set.paired, paired);
    }

    // The seams are those of the half blocks at an odd width and an odd height: a part that
    // reaches the left or the right edge of the cell stops where U+258C and U+2590 stop, and
    // the middle of the octants is where U+2580 stops.
    for ([_][2]i32{ .{ 7, 13 }, .{ 9, 21 }, .{ 13, 27 }, .{ 21, 45 }, .{ 33, 53 } }) |size| {
        errdefer std.debug.print("{d} by {d}\n", .{ size[0], size[1] });
        const w: u32 = @intCast(size[0]);
        const h: u32 = @intCast(size[1]);
        const right = [2]i32{ @divFloor(size[0], 2), size[0] };
        const lower = [2]i32{ 0, @divFloor(size[1], 2) };
        var left_px: [64 * 64]u8 = undefined;
        var right_px: [64 * 64]u8 = undefined;
        var upper_px: [64 * 64]u8 = undefined;
        var mosaic_px: [64 * 64]u8 = undefined;
        try std.testing.expect(BoxDraw.render(0x258C, &left_px, w, h));
        try std.testing.expect(BoxDraw.render(0x2590, &right_px, w, h));
        try std.testing.expect(BoxDraw.render(0x2580, &upper_px, w, h));
        var y: i32 = 0;
        while (y < size[1]) : (y += 1) {
            try std.testing.expectEqual([2]i32{ 0, right[0] }, paintSpan(&left_px, size[0], y));
            try std.testing.expectEqual(right, paintSpan(&right_px, size[0], y));
        }
        for ([_]i32{ 0, size[0] - 1 }) |x| try std.testing.expectEqual(lower, paintSpanOfColumn(&upper_px, size[0], size[1], x));
        // One tile of each of the six sextants and of the eight octants, and the two quarters of
        // the middle. Wherever one of them reaches an edge of the cell, it stops where the half
        // block of that edge stops.
        for ([_]u32{
            0x1FB00, 0x1FB01, 0x1FB03, 0x1FB07, 0x1FB0F, 0x1FB1E, 0x1CD00, 0x1CD03,
            0x1CD09, 0x1CD18, 0x1CEA8, 0x1CEAB, 0x1CEA3, 0x1CEA0, 0x1FBE6, 0x1FBE7,
        }) |cp| {
            try std.testing.expect(BoxDraw.render(cp, &mosaic_px, w, h));
            y = 0;
            while (y < size[1]) : (y += 1) {
                const span = paintSpan(&mosaic_px, size[0], y);
                if (span[0] == size[0]) continue; // nothing in this row
                if (span[0] == 0) try std.testing.expectEqual(paintSpan(&left_px, size[0], y), span);
                if (span[1] == size[0]) try std.testing.expectEqual(paintSpan(&right_px, size[0], y), span);
            }
        }
        // BLOCK OCTANT-34: the second row of the octants, whose lower edge is the cell's middle.
        try std.testing.expect(BoxDraw.render(0x1CD06, &mosaic_px, w, h));
        for ([_]i32{ 0, size[0] - 1 }) |x| {
            const upper = paintSpanOfColumn(&upper_px, size[0], size[1], x);
            try std.testing.expectEqual(upper[1], paintSpanOfColumn(&mosaic_px, size[0], size[1], x)[1]);
        }
    }
}

test "the code points beside the sextants and the octants are left to the font, and U+2500–U+259F is as before" {
    var px: [16]u8 = @splat(0xEE);
    for ([_]u32{
        0x1CCFC, 0x1CDE6, 0x1CE9F, 0x1CEA1, 0x1CEA2, 0x1CEA4, 0x1CEA9, 0x1CEAA, 0x1CEAC, 0x1CEB0,
        0x1FAFF, 0x1FB3C, 0x1FB81, 0x1FB83, 0x1FB84, 0x1FB86, 0x1FBE4, 0x1FBE5, 0x1FBE8, 0x25A0,
        'a',
    }) |cp| {
        try std.testing.expect(!BoxDraw.isProcedural(cp));
        try std.testing.expectEqual(BoxDraw.Kind.none, BoxDraw.kind(cp));
        try std.testing.expect(!BoxDraw.render(cp, &px, 4, 4));
    }
    try std.testing.expectEqualSlices(u8, &@as([16]u8, @splat(0xEE)), &px); // nothing was written

    var cp: u32 = 0x2500;
    while (cp <= 0x259F) : (cp += 1) {
        try std.testing.expect(BoxDraw.isProcedural(cp));
        const kind = BoxDraw.kind(cp);
        try std.testing.expect(kind != .none and kind != .mosaic);
        try std.testing.expect(BoxDraw.render(cp, &px, 4, 4));
    }
    try std.testing.expect(!BoxDraw.isProcedural(0x24FF));
}

/// The eight octant patterns that stand outside U+1CD00–U+1CDE5 and outside the block elements,
/// each with the octants its name in UnicodeData.txt says (#857), and the block elements whose
/// shape is whole octants, each with those.
const other_octants = [_]struct { cp: u32, octants: []const u8 }{
    .{ .cp = 0x1CEA0, .octants = "8" }, // RIGHT HALF LOWER ONE QUARTER BLOCK
    .{ .cp = 0x1CEA3, .octants = "7" }, // LEFT HALF LOWER ONE QUARTER BLOCK
    .{ .cp = 0x1CEA8, .octants = "1" }, // LEFT HALF UPPER ONE QUARTER BLOCK
    .{ .cp = 0x1CEAB, .octants = "2" }, // RIGHT HALF UPPER ONE QUARTER BLOCK
    .{ .cp = 0x1FB82, .octants = "12" }, // UPPER ONE QUARTER BLOCK
    .{ .cp = 0x1FB85, .octants = "123456" }, // UPPER THREE QUARTERS BLOCK
    .{ .cp = 0x1FBE6, .octants = "35" }, // MIDDLE LEFT ONE QUARTER BLOCK
    .{ .cp = 0x1FBE7, .octants = "46" }, // MIDDLE RIGHT ONE QUARTER BLOCK
};

const octant_blocks = [_]struct { cp: u32, octants: []const u8 }{
    .{ .cp = 0x2580, .octants = "1234" }, // UPPER HALF BLOCK
    .{ .cp = 0x2582, .octants = "78" }, // LOWER ONE QUARTER BLOCK
    .{ .cp = 0x2584, .octants = "5678" }, // LOWER HALF BLOCK
    .{ .cp = 0x2586, .octants = "345678" }, // LOWER THREE QUARTERS BLOCK
    .{ .cp = 0x258C, .octants = "1357" }, // LEFT HALF BLOCK
    .{ .cp = 0x2590, .octants = "2468" }, // RIGHT HALF BLOCK
    .{ .cp = 0x2596, .octants = "57" }, // QUADRANT LOWER LEFT
    .{ .cp = 0x2597, .octants = "68" }, // QUADRANT LOWER RIGHT
    .{ .cp = 0x2598, .octants = "13" }, // QUADRANT UPPER LEFT
    .{ .cp = 0x2599, .octants = "135678" }, // QUADRANT UPPER LEFT AND LOWER LEFT AND LOWER RIGHT
    .{ .cp = 0x259A, .octants = "1368" }, // QUADRANT UPPER LEFT AND LOWER RIGHT
    .{ .cp = 0x259B, .octants = "123457" }, // QUADRANT UPPER LEFT AND UPPER RIGHT AND LOWER LEFT
    .{ .cp = 0x259C, .octants = "123468" }, // QUADRANT UPPER LEFT AND UPPER RIGHT AND LOWER RIGHT
    .{ .cp = 0x259D, .octants = "24" }, // QUADRANT UPPER RIGHT
    .{ .cp = 0x259E, .octants = "2457" }, // QUADRANT UPPER RIGHT AND LOWER LEFT
    .{ .cp = 0x259F, .octants = "245678" }, // QUADRANT UPPER RIGHT AND LOWER LEFT AND LOWER RIGHT
};

test "the eight octant patterns outside the octant block are procedural and fill the octants their names say" {
    const sizes = [_][2]i32{ .{ 10, 20 }, .{ 13, 27 }, .{ 24, 49 }, .{ 7, 13 }, .{ 33, 53 } };
    var px: [64 * 64]u8 = undefined;
    for (other_octants) |other| {
        errdefer std.debug.print("U+{X:0>5}, octants {s}\n", .{ other.cp, other.octants });
        try std.testing.expect(BoxDraw.isProcedural(other.cp));
        try std.testing.expectEqual(BoxDraw.Kind.mosaic, BoxDraw.kind(other.cp));
        for (sizes) |size| {
            const w: u32 = @intCast(size[0]);
            const h: u32 = @intCast(size[1]);
            try std.testing.expect(BoxDraw.render(other.cp, &px, w, h));
            try std.testing.expect(mosaicPaintedAs(&px, size[0], size[1], 4, other.octants));
        }
    }
}

test "the octant names, the eight others and the block elements cover every octant pattern but the full block once" {
    const pattern = struct {
        /// The octants a name lists, one bit each.
        fn of(octants: []const u8) usize {
            var bits: usize = 0;
            for (octants) |digit| bits |= @as(usize, 1) << @intCast(digit - '1');
            return bits;
        }
    }.of;
    var seen: [256]bool = @splat(false);
    var it = std.mem.tokenizeAny(u8, octant_names, " \n");
    while (it.next()) |names| {
        const bits = pattern(names);
        try std.testing.expect(!seen[bits]);
        seen[bits] = true;
    }
    for (other_octants) |other| {
        errdefer std.debug.print("U+{X:0>5}, octants {s}\n", .{ other.cp, other.octants });
        const bits = pattern(other.octants);
        try std.testing.expect(!seen[bits]);
        seen[bits] = true;
        try std.testing.expect(BoxDraw.isProcedural(other.cp));
    }
    for (octant_blocks) |element| {
        errdefer std.debug.print("U+{X:0>5}, octants {s}\n", .{ element.cp, element.octants });
        const bits = pattern(element.octants);
        try std.testing.expect(!seen[bits]);
        seen[bits] = true;
        try std.testing.expect(BoxDraw.isProcedural(element.cp));
        try std.testing.expectEqual(BoxDraw.Kind.block, BoxDraw.kind(element.cp));
    }
    // Every pattern but the empty one and the full block, which is U+2588.
    var covered: usize = 0;
    for (seen) |s| {
        if (s) covered += 1;
    }
    try std.testing.expectEqual(@as(usize, 254), covered);
    try std.testing.expect(!seen[0] and !seen[255]);
}

test "atlas packs A8 and RGBA, negative entries, page growth" {
    var a = Atlas.Atlas.init(std.testing.allocator);
    defer a.deinit();
    var kb: [32]u8 = undefined;
    const a8 = @as([8 * 16]u8, @splat(1));
    const s1 = try a.put(Atlas.makeKey(&kb, "x", .{}), &a8, 8, 16, -2);
    try std.testing.expect(!s1.color and !s1.empty());
    // The bearing stays with the slot (#352).
    try std.testing.expectEqual(@as(i16, -2), a.get(Atlas.makeKey(&kb, "x", .{})).?.offset_x);
    const rgba = @as([8 * 16 * 4]u8, @splat(2));
    const s2 = try a.put(Atlas.makeKey(&kb, "x", .{ .bold = true }), &rgba, 8, 16, 0);
    try std.testing.expect(s2.color);
    _ = try a.put(Atlas.makeKey(&kb, "?", .{}), null, 8, 16, 0);
    try std.testing.expect(a.get(Atlas.makeKey(&kb, "?", .{})).?.empty());
    try std.testing.expect(a.get(Atlas.makeKey(&kb, "x", .{})).?.x == s1.x);
    var big: [200 * 200]u8 = undefined;
    @memset(&big, 3);
    var i: usize = 0;
    while (i < 40) : (i += 1) {
        var nb: [8]u8 = undefined;
        const name = try std.fmt.bufPrint(&nb, "g{d}", .{i});
        _ = try a.put(Atlas.makeKey(&kb, name, .{}), &big, 200, 200, 0);
    }
    try std.testing.expect(a.mask.pages.items.len >= 2);
}

test "reader formats only visible cells independently of the selection" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.resize(12, 2, 6, 12);
    p.surface_w = 12 * 6;
    p.surface_h = 2 * 12;
    p.write("offscreen\r\nfirst line\r\nsecond line");
    p.selectWord(1, 2);
    _ = p.moveSelectionHandle(false, 17, 2);
    const text = try p.viewportText(std.testing.allocator);
    defer std.testing.allocator.free(text);
    try std.testing.expectEqualStrings("first line\nsecond line", text);
    const selected = try p.copyText(std.testing.allocator);
    defer std.testing.allocator.free(selected);
    try std.testing.expectEqualStrings("fir", selected);
    p.surface_w = 3 * 6;
    const clipped = try p.viewportText(std.testing.allocator);
    defer std.testing.allocator.free(clipped);
    try std.testing.expectEqualStrings("fir\nsec", clipped);
}

fn expectReaderText(p: *Pane, expected: []const u8) !void {
    const text = try p.viewportText(std.testing.allocator);
    defer std.testing.allocator.free(text);
    try std.testing.expectEqualStrings(expected, text);
}

test "reader replaces concealed cells with spaces of the visible width" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    p.surface_w = 12 * 6;
    p.surface_h = 12;
    p.write("A\x1b[8mHIDDEN⚡\x1b[28mB");
    try expectReaderText(p, "A        B");
    p.surface_w = 2 * 6;
    p.pan_x = 8 * 6; // Only the second cell of the concealed wide glyph is visible.
    try expectReaderText(p, " B");
}

test "reader joins soft wraps only when the full width is visible" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.resize(6, 2, 6, 12);
    p.surface_h = 2 * 12;
    p.write("abcdefGHI");
    p.surface_w = 6 * 6;
    try expectReaderText(p, "abcdefGHI");
    p.surface_w = 3 * 6;
    try expectReaderText(p, "abc\nGHI");
}

test "reader stops before a wide character wrapped below the surface" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.resize(3, 2, 6, 12);
    p.surface_w = 3 * 6;
    p.write("1A⚡Z");
    p.surface_h = 12;
    try expectReaderText(p, "1A");
    p.surface_h = 2 * 12;
    try expectReaderText(p, "1A⚡Z");
}

test "pan: mouse reporting uses touched cells on either screen, ahead of alternate scroll" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // cell 6x12
    p.setPaddingPx(3);
    p.surface_w = 486;
    p.surface_h = 294;
    p.write("\x1b[?1000h");
    const main = p.pan(0, 24, 15, 39).?;
    try std.testing.expectEqual(@as(u16, 2), main.count);
    try std.testing.expectEqual(@as(u16, 2), main.event.wheel.x);
    try std.testing.expectEqual(@as(u16, 3), main.event.wheel.y);
    try std.testing.expectEqual(@as(i8, -1), main.event.wheel.delta_y);
    p.write("\x1b[?1049h\x1b[?1007h");
    const alt = p.pan(0, -12, 1000, -5).?;
    try std.testing.expectEqual(@as(i8, 1), alt.event.wheel.delta_y);
    try std.testing.expectEqual(@as(u16, 79), alt.event.wheel.x);
    try std.testing.expectEqual(@as(u16, 0), alt.event.wheel.y);
}

test "pan: alternate scroll honors the application's cursor keys and opt-out" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10);
    p.surface_h = 288;
    p.write("\x1b[?1049h\x1b[?1007h");
    try std.testing.expect(p.pan(0, 6, 4, 4) == null);
    try std.testing.expectEqualStrings("\x1b[A", p.pan(0, 6, 4, 4).?.event.cursor);
    p.write("\x1b[?1h");
    try std.testing.expectEqualStrings("\x1bOB", p.pan(0, -12, 4, 4).?.event.cursor);
    p.write("\x1b[?1007l");
    try std.testing.expect(p.pan(0, 12, 4, 4) == null);
    p.write("\x1b[?1049l\x1b[?1007h");
    try std.testing.expect(p.pan(0, 12, 4, 4) == null);
}

fn findComplete(pane: *Pane, query: []const u8, direction: i32) !P.SearchResult {
    return findCompleteOpts(pane, query, direction, 0, 0);
}

fn findCompleteWithInset(pane: *Pane, query: []const u8, direction: i32, top_inset_px: f32) !P.SearchResult {
    return findCompleteOpts(pane, query, direction, top_inset_px, 0);
}

fn findCompleteOpts(pane: *Pane, query: []const u8, direction: i32, top_inset_px: f32, options: u32) !P.SearchResult {
    return (try findCompleteCountTicks(pane, query, direction, top_inset_px, options)).result;
}

fn findCompleteCountTicks(pane: *Pane, query: []const u8, direction: i32, top_inset_px: f32, options: u32) !struct { result: P.SearchResult, ticks: u32 } {
    var result = try pane.find(query, direction, top_inset_px, options);
    var ticks: u32 = 1;
    for (0..1000) |_| {
        if (!result.pending) return .{ .result = result, .ticks = ticks };
        result = try pane.find(query, 0, top_inset_px, options);
        ticks += 1;
    }
    return error.SearchTimedOut;
}

test "find traverses history and live grid, wraps Korean, preserves hard lines and isolates panes" {
    const pane = try newPane();
    defer pane.destroy();
    const other = try newPane();
    defer other.destroy();
    pane.resize(12, 4, 6, 12);
    pane.write("1234567890한글\r\n");
    for (0..100) |_| pane.write("line\r\n");
    pane.write("한글\r\nhard\r\nbreak");
    other.write("한글");
    try std.testing.expectEqual(@as(u32, 2), (try findComplete(pane, "한글", 0)).count);
    try std.testing.expectEqual(@as(u32, 2), (try findComplete(pane, "한글", 1)).position);
    const hit = pane.search_hit.?;
    try std.testing.expect(hit.start.y < hit.end.y);
    try std.testing.expect(other.search_hit == null);
    try std.testing.expect(!pane.hasSelection());
    try std.testing.expectEqual(@as(u32, 1), (try findComplete(pane, "한글", -1)).position);
    try std.testing.expectEqual(@as(u32, 2), (try findComplete(pane, "한글", -1)).position);
    try std.testing.expectEqual(@as(u32, 0), (try findComplete(pane, "hardbreak", 0)).count);
    try std.testing.expect(pane.search_hit == null);
    pane.write("\r\n한글");
    try std.testing.expectEqual(@as(u32, 3), (try findComplete(pane, "한글", 0)).count);
    pane.write("\x1b[?1049h");
    try std.testing.expectEqual(@as(u32, 0), (try findComplete(pane, "한글", 0)).count);
    pane.write("\x1b[?1049l");
    try std.testing.expectEqual(@as(u32, 3), (try findComplete(pane, "한글", 0)).count);
    _ = try pane.restoreSnapshot(stream);
    try std.testing.expect(pane.search == null and pane.search_hit == null);
    _ = try findComplete(pane, "hello", 0);
    _ = try pane.find("", 0, 0, 0);
    try std.testing.expect(pane.search == null and pane.search_hit == null and pane.search_hits.items.len == 0);
}

test "find collects viewport hits across scrollback and live grid, excludes off-viewport hits, and clears on empty needle and restore (#911)" {
    const pane = try newPane();
    defer pane.destroy();
    pane.setFontSizePx(10); // 6x12 cells
    pane.resize(16, 6, 6, 12);
    pane.surface_w = 96;
    pane.surface_h = 72;
    // Row 0 is pushed far above the viewport (off-viewport 4th hit).
    pane.write("hit zero\r\n");
    for (0..20) |_| pane.write("filler\r\n");
    // Rows 21, 23 sit in scrollback while scrolled up 2 rows; row 25 sits on the live grid.
    pane.write("hit one\r\nplain\r\nhit two\r\nplain\r\nhit three\r\ntail\r\nbottom");
    // Scroll up 2 rows so the 6-row viewport covers rows 21..26 (both scrollback and live grid).
    _ = pane.pan(0, 24, 0, 0);

    const res = try findComplete(pane, "hit", 0);
    try std.testing.expectEqual(@as(u32, 4), res.count);
    try std.testing.expectEqual(@as(usize, 3), pane.search_hits.items.len);
    const active = pane.search_hit.?;
    var active_in_list = false;
    for (pane.search_hits.items) |h| {
        // Off-viewport row 0 must not appear in the drawn viewport list.
        try std.testing.expect(h.start.y >= 21);
        if (std.meta.eql(h, active)) active_in_list = true;
    }
    try std.testing.expect(active_in_list);

    // Empty needle clears both the active hit and the viewport hit list.
    _ = try pane.find("", 0, 0, 0);
    try std.testing.expect(pane.search == null and pane.search_hit == null and pane.search_hits.items.len == 0);

    // Snapshot restore also clears both.
    _ = try findComplete(pane, "hit", 0);
    try std.testing.expect(pane.search_hit != null and pane.search_hits.items.len > 0);
    _ = try pane.restoreSnapshot(stream);
    try std.testing.expect(pane.search == null and pane.search_hit == null and pane.search_hits.items.len == 0);
}

test "find keeps the selected match below the search bar's top inset (#911)" {
    // Case 1: unzoomed grid with scrollback above the match — terminal viewport scrolls up to clear the bar.
    const pane = try newPane();
    defer pane.destroy();
    pane.setFontSizePx(10); // 6x12 cells
    pane.resize(16, 6, 6, 12);
    pane.surface_w = 96;
    pane.surface_h = 72;
    var buf: [32]u8 = undefined;
    for (0..40) |i| {
        if (i == 20) pane.write("target row\r\n") else pane.write(try std.fmt.bufPrint(&buf, "line {d}\r\n", .{i}));
    }
    // Without top inset, selecting the match in scrollback puts it at viewport row 0.
    _ = try findCompleteWithInset(pane, "target", 1, 0);
    try std.testing.expectEqual(@as(u64, 20), scrollOffset(pane));
    // With a 24 px top inset (2 rows), the viewport scrolls up 2 rows so row 20 lands at viewport row 2 (y = 24 px).
    _ = try pane.find("", 0, 0, 0);
    _ = try findCompleteWithInset(pane, "target", 1, 24);
    try std.testing.expectEqual(@as(u64, 18), scrollOffset(pane));
    const hit_y_px = pane.pad + @as(f32, @floatFromInt(pane.search_hit.?.start.y - scrollOffset(pane))) * 12 - pane.pan_y;
    try std.testing.expect(hit_y_px >= 24);

    // Case 2: zoomed-in grid taller than the surface — pan_y moves up so the match clears the inset.
    const zoomed = try newPane();
    defer zoomed.destroy();
    zoomed.setFontSizePx(10); // 6x12 cells
    zoomed.resize(16, 10, 6, 12);
    zoomed.surface_w = 96;
    zoomed.surface_h = 60; // grid is 120 px tall > 60 px surface
    for (0..10) |i| {
        if (i > 0) zoomed.write("\r\n");
        if (i == 6) zoomed.write("zoomhit") else zoomed.write(try std.fmt.bufPrint(&buf, "z {d}", .{i}));
    }
    zoomed.pan_y = 60; // row 6 is at y = 72 - 60 = 12 px, underneath a 24 px bar
    _ = try findCompleteWithInset(zoomed, "zoomhit", 1, 24);
    try std.testing.expectEqual(@as(f32, 48), zoomed.pan_y);
}

test "find survives terminal writes, throttles writes deterministically, and re-feeds on find (#911)" {
    const pane = try newPane();
    defer pane.destroy();
    pane.setFontSizePx(10); // 6x12 cells
    pane.resize(20, 6, 6, 12);
    pane.surface_w = 120;
    pane.surface_h = 72;
    pane.write("first err\r\n");

    const initial = try findComplete(pane, "err", 0);
    try std.testing.expectEqual(@as(u32, 1), initial.count);
    try std.testing.expectEqual(@as(u32, 1), initial.position);
    const first_hit = pane.search_hit.?;
    try std.testing.expectEqual(@as(usize, 1), pane.search_hits.items.len);

    // Pin inside the 100 ms throttle window deterministically: search survives and does not resync.
    pane.search_sync_ns = P.monoNow() + 60 * std.time.ns_per_s;
    pane.write("second err\r\n");
    try std.testing.expect(pane.search != null);
    try std.testing.expect(pane.search_sync_pending);
    try std.testing.expectEqual(first_hit, pane.search_hit.?);
    try std.testing.expectEqual(@as(usize, 1), pane.search_hits.items.len);

    // Once past the 100 ms throttle window, a write resyncs viewport hits and clears pending.
    pane.search_sync_ns = 1;
    pane.write("third err\r\n");
    try std.testing.expect(!pane.search_sync_pending);
    try std.testing.expectEqual(first_hit, pane.search_hit.?);
    try std.testing.expectEqual(@as(usize, 3), pane.search_hits.items.len);

    // A burst tail throttled inside the window is picked up by the next `find` (idle refresh).
    pane.search_sync_ns = P.monoNow() + 60 * std.time.ns_per_s;
    pane.write("fourth err\r\n");
    try std.testing.expect(pane.search_sync_pending);
    const refreshed = try findComplete(pane, "err", 0);
    try std.testing.expect(!pane.search_sync_pending);
    try std.testing.expectEqual(@as(u32, 4), refreshed.count);
    try std.testing.expectEqual(@as(u32, 4), refreshed.position);
    try std.testing.expectEqual(first_hit, pane.search_hit.?);
    try std.testing.expectEqual(@as(usize, 4), pane.search_hits.items.len);
}

test "find refreshes hit coordinates on resize, alt-screen switch, and throttled overwrite, and does nothing with no live search (#911)" {
    // (c) No refresh runs when no search is live.
    const idle = try newPane();
    defer idle.destroy();
    idle.resize(16, 4, 6, 12);
    idle.write("needle here\r\n");
    idle.resize(8, 4, 6, 12);
    try std.testing.expectEqual(@as(i128, 0), idle.search_sync_ns);
    try std.testing.expect(idle.search == null and idle.search_hit == null and idle.search_hits.items.len == 0);

    // (b1) Resize reflows "needle" onto row 1: sync updates `search_hits` onto row 1 and leaves
    // `search_hit == null` (never stale on row 0, and never stealing selection before `find`).
    const pane = try newPane();
    defer pane.destroy();
    pane.setFontSizePx(10); // 6x12 cells
    pane.resize(20, 6, 6, 12);
    pane.surface_w = 120;
    pane.surface_h = 72;
    pane.write("0123456789needle");
    _ = try findComplete(pane, "needle", 0);
    try std.testing.expectEqual(@as(u32, 0), pane.search_hit.?.start.y);
    try std.testing.expectEqual(@as(u16, 10), pane.search_hit.?.start.x);

    // Narrowing to 10 cols pushes "needle" onto row 1 col 0..5.
    pane.resize(10, 6, 6, 12);
    try std.testing.expect(pane.search_hit == null);
    try std.testing.expectEqual(@as(usize, 1), pane.search_hits.items.len);
    for (pane.search_hits.items) |h| {
        try std.testing.expectEqual(@as(u32, 1), h.start.y);
        try std.testing.expectEqual(@as(u16, 0), h.start.x);
        try std.testing.expect(!h.contains(10, 0));
    }
    // Subsequent `find` with direction 0 selects and reveals the reflowed match.
    const after_resize = try findComplete(pane, "needle", 0);
    try std.testing.expectEqual(@as(u32, 1), after_resize.count);
    try std.testing.expectEqual(@as(u32, 1), after_resize.position);
    try std.testing.expectEqual(@as(u32, 1), pane.search_hit.?.start.y);
    try std.testing.expectEqual(@as(u16, 0), pane.search_hit.?.start.x);

    // (b2) Alternate-screen switch clears primary hits immediately without waiting for `find`.
    pane.write("\x1b[?1049h");
    try std.testing.expect(pane.search_hit == null);
    try std.testing.expectEqual(@as(usize, 0), pane.search_hits.items.len);
    // Switching back restores primary hits immediately.
    pane.write("\x1b[?1049l");
    try std.testing.expect(pane.search_hit != null);
    try std.testing.expectEqual(@as(usize, 1), pane.search_hits.items.len);

    // (b3) In-place row overwrite after the throttle window clears the stale hit on `write`.
    pane.search_sync_ns = 1; // simulate >= 100 ms elapsed since last sync
    pane.write("\rplain     ");
    try std.testing.expect(pane.search_hit == null);
    try std.testing.expectEqual(@as(usize, 0), pane.search_hits.items.len);
}

test "find counts what each screen holds after one write that switched the screen and back (#1318)" {
    for ([_]u32{ 0, P.search_opt_case }) |options| {
        const pane = try newPane();
        defer pane.destroy();
        pane.resize(20, 6, 6, 12);
        pane.write("needle");
        try std.testing.expectEqual(@as(u32, 1), (try findCompleteOpts(pane, "needle", 0, 0, options)).count);

        // To the alternate screen and back: the primary screen's match stays found and shown.
        pane.write("\x1b[?1049hneedle needle\x1b[?1049l");
        try std.testing.expect(pane.search_hit != null);
        try std.testing.expectEqual(@as(usize, 1), pane.search_hits.items.len);
        try std.testing.expectEqual(@as(u32, 1), (try findCompleteOpts(pane, "needle", 0, 0, options)).count);

        // From the alternate screen to the primary, which gets a second match, and back. The old
        // highlight may stay until this `find`, as after any overwrite.
        pane.write("\x1b[?1049h\x1b[Hneedle needle");
        try std.testing.expectEqual(@as(u32, 2), (try findCompleteOpts(pane, "needle", 0, 0, options)).count);
        pane.write("\x1b[?1049l\r\nneedle\x1b[?1049h");
        try std.testing.expectEqual(@as(u32, 0), (try findCompleteOpts(pane, "needle", 0, 0, options)).count);
        try std.testing.expect(pane.search_hit == null and pane.search_hits.items.len == 0);
        pane.write("\x1b[?1049l");
        try std.testing.expectEqual(@as(u32, 2), (try findCompleteOpts(pane, "needle", 0, 0, options)).count);
        try std.testing.expectEqual(@as(usize, 2), pane.search_hits.items.len);

        // A full reset drops the alternate screen; the same write makes a new one.
        pane.write("\x1b[?1049h\x1b[Hneedle");
        try std.testing.expectEqual(@as(u32, 1), (try findCompleteOpts(pane, "needle", 0, 0, options)).count);
        pane.write("\x1bcneedle\x1b[?1049h");
        try std.testing.expectEqual(@as(u32, 0), (try findCompleteOpts(pane, "needle", 0, 0, options)).count);
        pane.write("\x1b[?1049l");
        try std.testing.expectEqual(@as(u32, 1), (try findCompleteOpts(pane, "needle", 0, 0, options)).count);
    }
}

test "background search sync leaves selection null so find still navigates and reveals the first match (#911)" {
    const pane = try newPane();
    defer pane.destroy();
    pane.setFontSizePx(10); // 6x12 cells
    pane.resize(20, 6, 6, 12);
    pane.surface_w = 120;
    pane.surface_h = 72;
    pane.write("initial\r\n");

    // Start a live search before any match exists (`selected == false`).
    try std.testing.expectEqual(@as(u32, 0), (try findComplete(pane, "deepmatch", 0)).count);
    try std.testing.expect(pane.search != null and pane.search_hit == null);

    // Push "deepmatch" deep into scrollback off the viewport, then force a sync via resize.
    pane.write("deepmatch\r\n");
    for (0..30) |_| pane.write("filler\r\n");
    const bottom_offset = scrollOffset(pane);
    try std.testing.expect(bottom_offset > 10);
    pane.resize(20, 6, 6, 12);
    // Forced sync must NOT steal selection or scroll the viewport.
    try std.testing.expect(pane.search_hit == null);
    try std.testing.expectEqual(bottom_offset, scrollOffset(pane));

    // Next `find` with direction 0 navigates to and reveals the first match in scrollback.
    const found = try findComplete(pane, "deepmatch", 0);
    try std.testing.expectEqual(@as(u32, 1), found.count);
    try std.testing.expectEqual(@as(u32, 1), found.position);
    const hit = pane.search_hit.?;
    const revealed_offset = scrollOffset(pane);
    try std.testing.expect(revealed_offset < bottom_offset);
    try std.testing.expect(hit.start.y >= revealed_offset and hit.start.y < revealed_offset + 6);
}

test "find options: toggling all eight option masks on one logical line yields exact expected counts and returns to mask 0 cleanly (#928)" {
    const pane = try newPane();
    defer pane.destroy();
    pane.resize(80, 6, 6, 12);
    pane.write("E.r e.r e.r xE.r E.r_ E.r끝 e.r7 e.r7 e.r7 Err Err Err Err err err err err err xErr xErr xErr xErr xErr xErr xerr xerr xerr xerr xerr xerr xerr");

    const expected = [_]u32{ 9, 4, 31, 14, 3, 1, 12, 5 };
    for (expected, 0..) |want, mask| {
        const res = try findCompleteOpts(pane, "E.r", 0, 0, @intCast(mask));
        try std.testing.expectEqual(want, res.count);
        try std.testing.expect(!res.pending);
        if (want > 0) {
            try std.testing.expectEqual(@as(u32, 1), res.position);
            try std.testing.expect(pane.search_hit != null);
        }
    }
    // Returning to mask 0 with the same query leaves no stale options state.
    const back = try findCompleteOpts(pane, "E.r", 0, 0, 0);
    try std.testing.expectEqual(@as(u32, 9), back.count);
    try std.testing.expect(!pane.opt_search.active);
    try std.testing.expect(pane.search != null);
}

test "find options: literal Case overlaps matches identically to mask 0 on lowercase ASCII and Hangul (#928)" {
    const pane = try newPane();
    defer pane.destroy();
    pane.resize(40, 6, 6, 12);
    pane.write("aaaaaa\r\nbanana\r\n가가가가\r\n");

    const queries = [_]struct { needle: []const u8, expected: u32 }{
        .{ .needle = "aa", .expected = 5 },
        .{ .needle = "ana", .expected = 2 },
        .{ .needle = "가가", .expected = 3 },
    };
    for (queries) |q| {
        const r0 = try findCompleteOpts(pane, q.needle, 0, 0, 0);
        try std.testing.expectEqual(q.expected, r0.count);
        var hits0: [8]P.SearchHit = undefined;
        hits0[0] = pane.search_hit.?;
        for (1..r0.count) |k| {
            _ = try findCompleteOpts(pane, q.needle, 1, 0, 0);
            hits0[k] = pane.search_hit.?;
        }
        _ = try pane.find("", 0, 0, 0);

        const r1 = try findCompleteOpts(pane, q.needle, 0, 0, P.search_opt_case);
        try std.testing.expectEqual(r0.count, r1.count);
        try std.testing.expectEqual(hits0[0], pane.search_hit.?);
        for (1..r1.count) |k| {
            _ = try findCompleteOpts(pane, q.needle, 1, 0, P.search_opt_case);
            try std.testing.expectEqual(hits0[k], pane.search_hit.?);
        }
        _ = try pane.find("", 0, 0, P.search_opt_case);
    }

    // Regex stays standard PCRE2 non-overlapping ("aa" on "aaaaaa" -> 3 matches).
    const r_re = try findCompleteOpts(pane, "aa", 0, 0, P.search_opt_regex | P.search_opt_case);
    try std.testing.expectEqual(@as(u32, 3), r_re.count);
}

test "find options: backslash-C is rejected at compile time on Hangul and clearing or turning Regex off recovers (#928)" {
    const pane = try newPane();
    defer pane.destroy();
    pane.resize(30, 4, 6, 12);
    pane.write("한글 \\C literal\r\n");

    // `\C` must be rejected at compile time (PCRE2_NEVER_BACKSLASH_C) so UTF-8 code units are never split.
    try std.testing.expectError(error.InvalidPattern, pane.find("\\C", 0, 0, P.search_opt_regex));
    try std.testing.expect(pane.search_hit == null and pane.search_hits.items.len == 0);
    try std.testing.expectError(error.InvalidPattern, pane.find("\\C", 0, 0, P.search_opt_regex | P.search_opt_word));
    try std.testing.expect(pane.search_hit == null and pane.search_hits.items.len == 0);

    // Turning Regex off recovers immediately and finds literal `\C`.
    const lit = try findCompleteOpts(pane, "\\C", 0, 0, P.search_opt_case);
    try std.testing.expectEqual(@as(u32, 1), lit.count);
    try std.testing.expect(pane.search_hit != null);

    // Clearing after invalid `\C` also recovers cleanly.
    try std.testing.expectError(error.InvalidPattern, pane.find("\\C", 0, 0, P.search_opt_regex));
    const cleared = try pane.find("", 0, 0, P.search_opt_regex);
    try std.testing.expectEqual(@as(u32, 0), cleared.count);
    try std.testing.expect(!pane.opt_search.active);
}

test "find options: case-sensitive literal and regex respect ASCII and Korean text while case-off folds case (#928)" {
    const pane = try newPane();
    defer pane.destroy();
    pane.resize(40, 8, 6, 12);
    pane.write("Error error ERROR\r\n한글Error 한글error\r\ncafé CAFÉ\r\n");

    // Literal + Case: exact UTF-8 bytes only.
    const lit_case = try findCompleteOpts(pane, "Error", 0, 0, P.search_opt_case);
    try std.testing.expectEqual(@as(u32, 2), lit_case.count);
    try std.testing.expectEqual(@as(u32, 1), lit_case.position);
    // Newest match is "한글Error" on row 1 (한 at 0..1, 글 at 2..3, Error at 4..8).
    try std.testing.expectEqual(@as(u32, 1), pane.search_hit.?.start.y);
    try std.testing.expectEqual(@as(u16, 4), pane.search_hit.?.start.x);
    try std.testing.expectEqual(@as(u16, 8), pane.search_hit.?.end.x);

    const lit_kr = try findCompleteOpts(pane, "한글Error", 0, 0, P.search_opt_case);
    try std.testing.expectEqual(@as(u32, 1), lit_kr.count);
    try std.testing.expectEqual(@as(u16, 0), pane.search_hit.?.start.x);
    try std.testing.expectEqual(@as(u16, 8), pane.search_hit.?.end.x);

    // Literal + Word (case off): ASCII folds case, matching Error/error/ERROR on row 0.
    const lit_ci_word = try findCompleteOpts(pane, "error", 0, 0, P.search_opt_word);
    try std.testing.expectEqual(@as(u32, 3), lit_ci_word.count);

    // Regex without Case: case-insensitive including Unicode café / CAFÉ.
    const re_ci = try findCompleteOpts(pane, "café", 0, 0, P.search_opt_regex);
    try std.testing.expectEqual(@as(u32, 2), re_ci.count);
    // Regex + Case: exact case only.
    const re_cs = try findCompleteOpts(pane, "café", 0, 0, P.search_opt_regex | P.search_opt_case);
    try std.testing.expectEqual(@as(u32, 1), re_cs.count);
}

test "find options: regex supports grouping, alternation, classes, quantifiers, escapes, anchors, and backreferences (#928)" {
    const pane = try newPane();
    defer pane.destroy();
    pane.resize(60, 10, 6, 12);
    pane.write("start foo1 bar2 foo3\r\n");
    pane.write("ver 12.345 and 6.7 end\r\n");
    pane.write("abbc abbbc abbbbbc\r\n");
    pane.write("dup-dup ok-no tag-tag\r\n");

    // Grouping + alternation.
    try std.testing.expectEqual(@as(u32, 2), (try findCompleteOpts(pane, "(foo|bar)(1|2)", 0, 0, P.search_opt_regex)).count);
    // Character classes + escapes.
    try std.testing.expectEqual(@as(u32, 2), (try findCompleteOpts(pane, "\\d+\\.\\d+", 0, 0, P.search_opt_regex)).count);
    // Quantifiers.
    try std.testing.expectEqual(@as(u32, 2), (try findCompleteOpts(pane, "ab{2,3}c", 0, 0, P.search_opt_regex)).count);
    // Anchors on logical lines.
    try std.testing.expectEqual(@as(u32, 1), (try findCompleteOpts(pane, "^start", 0, 0, P.search_opt_regex)).count);
    try std.testing.expectEqual(@as(u32, 0), (try findCompleteOpts(pane, "^foo1", 0, 0, P.search_opt_regex)).count);
    try std.testing.expectEqual(@as(u32, 1), (try findCompleteOpts(pane, "end$", 0, 0, P.search_opt_regex)).count);
    try std.testing.expectEqual(@as(u32, 0), (try findCompleteOpts(pane, "ver$", 0, 0, P.search_opt_regex)).count);
    // Backreferences.
    try std.testing.expectEqual(@as(u32, 2), (try findCompleteOpts(pane, "(\\w+)-\\1", 0, 0, P.search_opt_regex)).count);
    // Hard line breaks are never crossed by regex.
    try std.testing.expectEqual(@as(u32, 0), (try findCompleteOpts(pane, "foo3.*ver", 0, 0, P.search_opt_regex)).count);
    try std.testing.expectEqual(@as(u32, 0), (try findCompleteOpts(pane, "foo3\\nver", 0, 0, P.search_opt_regex)).count);
}

test "find options: malformed regex returns InvalidPattern, clears hits, stays stable on idle refresh, and recovers (#928)" {
    const pane = try newPane();
    defer pane.destroy();
    pane.resize(30, 6, 6, 12);
    pane.write("alpha beta [unclosed\r\n");

    // Seed a valid hit first so we prove invalid syntax clears stale hits and selection.
    try std.testing.expectEqual(@as(u32, 1), (try findCompleteOpts(pane, "alpha", 0, 0, P.search_opt_case)).count);
    try std.testing.expect(pane.search_hit != null);
    try std.testing.expectEqual(@as(usize, 1), pane.search_hits.items.len);

    // Unclosed bracket rejected, never treated as a literal (even though "[unclosed" is on screen).
    try std.testing.expectError(error.InvalidPattern, pane.find("[unclosed", 0, 0, P.search_opt_regex));
    try std.testing.expect(pane.search_hit == null);
    try std.testing.expectEqual(@as(usize, 0), pane.search_hits.items.len);

    // Repeated idle refreshes with the malformed pattern do zero scan and zero recompile.
    const scans_before = pane.opt_search.stats.scan_calls;
    const rows_before = pane.opt_search.stats.rows_scanned;
    const compiles_before = pane.opt_search.stats.compile_count;
    for (0..5) |_| {
        try std.testing.expectError(error.InvalidPattern, pane.find("[unclosed", 0, 0, P.search_opt_regex));
    }
    try std.testing.expectEqual(scans_before, pane.opt_search.stats.scan_calls);
    try std.testing.expectEqual(rows_before, pane.opt_search.stats.rows_scanned);
    try std.testing.expectEqual(compiles_before, pane.opt_search.stats.compile_count);

    // Syntax that would break naive word-wrapping (`a)(b`) is still rejected with Regex | Word.
    try std.testing.expectError(error.InvalidPattern, pane.find("a)(b", 0, 0, P.search_opt_regex | P.search_opt_word));
    try std.testing.expect(pane.search_hit == null);

    // Empty needle clears even when options bits are still set.
    const cleared = try pane.find("", 0, 0, P.search_opt_case | P.search_opt_regex | P.search_opt_word);
    try std.testing.expectEqual(@as(u32, 0), cleared.count);
    try std.testing.expectEqual(@as(u32, 0), cleared.position);
    try std.testing.expect(!cleared.pending);
    try std.testing.expect(!pane.opt_search.active);

    // Fixing the pattern recovers cleanly.
    try std.testing.expectError(error.InvalidPattern, pane.find("(abc", 0, 0, P.search_opt_regex));
    const recovered = try findCompleteOpts(pane, "beta", 0, 0, P.search_opt_regex);
    try std.testing.expectEqual(@as(u32, 1), recovered.count);
    try std.testing.expect(pane.search_hit != null);
}

test "find options: zero-width regex patterns terminate cleanly on ASCII and Hangul and respect Word on both sides (#928)" {
    const pane = try newPane();
    defer pane.destroy();
    pane.resize(20, 6, 6, 12);
    pane.write("ab\r\n한글");

    // `^` matches once per non-empty logical line.
    const caret = try findCompleteOpts(pane, "^", 0, 0, P.search_opt_regex);
    try std.testing.expectEqual(@as(u32, 2), caret.count);
    try std.testing.expectEqual(@as(u32, 1), pane.search_hit.?.start.y);
    try std.testing.expectEqual(@as(u16, 0), pane.search_hit.?.start.x);

    // `a*` on "ab" (matches "a" at 0..1, "" at 1, "" at 2) and "한글" (matches "" at 0, 3, 6 -> 3 codepoint boundaries).
    const astar = try findCompleteOpts(pane, "a*", 0, 0, P.search_opt_regex);
    try std.testing.expectEqual(@as(u32, 6), astar.count);

    // `\b` on "ab" (2) and "한글" (2) -> 4 total.
    const wb = try findCompleteOpts(pane, "\\b", 0, 0, P.search_opt_regex);
    try std.testing.expectEqual(@as(u32, 4), wb.count);

    // Zero-width match with Word checks BOTH sides: on " a ", zero-width `^` matches at 0
    // (edge + space), while on "a" it is rejected because right side is 'a' (a word code point).
    const wp = try newPane();
    defer wp.destroy();
    wp.resize(20, 4, 6, 12);
    wp.write(" a \r\na");
    const zw_word = try findCompleteOpts(wp, "^", 0, 0, P.search_opt_regex | P.search_opt_word);
    try std.testing.expectEqual(@as(u32, 1), zw_word.count);
    try std.testing.expectEqual(@as(u32, 0), wp.search_hit.?.start.y);
}

test "find options: word boundaries handle identifiers, punctuation, Hangul, line edges, and soft wraps (#928)" {
    const pane = try newPane();
    defer pane.destroy();
    pane.resize(12, 10, 6, 12);
    pane.write("foo_bar1\r\n");
    pane.write("(foo) foo!\r\n");
    pane.write("한글! a한글 한글1\r\n");
    pane.write("한글,끝 한글_\r\n");
    // Soft-wrapped word: "123456789 " (10 cols) + "한" (cols 10..11) + "글단어!" (wrapped next row).
    pane.write("123456789 한글단어!");

    try std.testing.expectEqual(@as(u32, 2), (try findCompleteOpts(pane, "foo", 0, 0, P.search_opt_word)).count);
    try std.testing.expectEqual(@as(u32, 1), (try findCompleteOpts(pane, "foo_bar1", 0, 0, P.search_opt_word)).count);
    // "한글" matches "한글!" (row 2) and "한글,끝" (row 3), NOT "a한글", "한글1", "한글_", or "한글단어!".
    try std.testing.expectEqual(@as(u32, 2), (try findCompleteOpts(pane, "한글", 0, 0, P.search_opt_word)).count);
    // Soft-wrapped "한글단어" spans a soft wrap and passes Word (space before, '!' after).
    const wrapped = try findCompleteOpts(pane, "한글단어", 0, 0, P.search_opt_word);
    try std.testing.expectEqual(@as(u32, 1), wrapped.count);
    try std.testing.expect(pane.search_hit.?.start.y < pane.search_hit.?.end.y);
    // Regex + Word alternation prefers a longer whole-word branch ("foobar") over partial ("foo").
    const alt = try newPane();
    defer alt.destroy();
    alt.resize(30, 4, 6, 12);
    alt.write("foobar");
    const alt_res = try findCompleteOpts(alt, "foo|foobar", 0, 0, P.search_opt_regex | P.search_opt_word);
    try std.testing.expectEqual(@as(u32, 1), alt_res.count);
    try std.testing.expectEqual(@as(u16, 0), alt.search_hit.?.start.x);
    try std.testing.expectEqual(@as(u16, 5), alt.search_hit.?.end.x);
}

test "find options: wide Unicode cells, spacer-head soft wraps, graphemes, and carriage-return overwrites map to exact cells (#928)" {
    // Wide cells in the middle of a match: 'A'(0) '한'(1..2) 'B'(3) '글'(4..5) 'C'(6).
    const pane = try newPane();
    defer pane.destroy();
    pane.resize(20, 6, 6, 12);
    pane.write("A한B글C\r\n");
    pane.write("e\u{0301}x\r\n");
    // Carriage return overwrites the left half of '한' with 'X', leaving 'X', ' ', '글'(2..3).
    pane.write("한글\rX");

    const wide_res = try findCompleteOpts(pane, "한B글", 0, 0, P.search_opt_case);
    try std.testing.expectEqual(@as(u32, 1), wide_res.count);
    try std.testing.expectEqual(@as(u32, 0), pane.search_hit.?.start.y);
    try std.testing.expectEqual(@as(u16, 1), pane.search_hit.?.start.x);
    try std.testing.expectEqual(@as(u16, 4), pane.search_hit.?.end.x);

    // Grapheme cluster ("e\u{0301}" occupies cell 0, 'x' occupies cell 1).
    const gr_res = try findCompleteOpts(pane, "e\u{0301}x", 0, 0, P.search_opt_case);
    try std.testing.expectEqual(@as(u32, 1), gr_res.count);
    try std.testing.expectEqual(@as(u32, 1), pane.search_hit.?.start.y);
    try std.testing.expectEqual(@as(u16, 0), pane.search_hit.?.start.x);
    try std.testing.expectEqual(@as(u16, 1), pane.search_hit.?.end.x);

    // Carriage-return partial wide overwrite: 'X'(0) ' '(1) '글'(2..3) on row 2.
    const cr_res = try findCompleteOpts(pane, "X 글", 0, 0, P.search_opt_case);
    try std.testing.expectEqual(@as(u32, 1), cr_res.count);
    try std.testing.expectEqual(@as(u32, 2), pane.search_hit.?.start.y);
    try std.testing.expectEqual(@as(u16, 0), pane.search_hit.?.start.x);
    try std.testing.expectEqual(@as(u16, 2), pane.search_hit.?.end.x);

    // Spacer-head wrap: on 5 cols, "abcd" fills 0..3, col 4 is spacer_head, '한' starts at (0, 1).
    const wrap = try newPane();
    defer wrap.destroy();
    wrap.resize(5, 4, 6, 12);
    wrap.write("abcd한글");
    const sh_res = try findCompleteOpts(wrap, "cd한", 0, 0, P.search_opt_case);
    try std.testing.expectEqual(@as(u32, 1), sh_res.count);
    try std.testing.expectEqual(@as(u16, 2), wrap.search_hit.?.start.x);
    try std.testing.expectEqual(@as(u32, 0), wrap.search_hit.?.start.y);
    try std.testing.expectEqual(@as(u16, 0), wrap.search_hit.?.end.x);
    try std.testing.expectEqual(@as(u32, 1), wrap.search_hit.?.end.y);

    // Long wrapped line (2000+ chars across 25+ rows).
    const long_pane = try newPane();
    defer long_pane.destroy();
    long_pane.resize(40, 8, 6, 12);
    long_pane.write("HEAD");
    for (0..500) |_| long_pane.write("abcd");
    long_pane.write("TAIL");
    const long_res = try findCompleteOpts(long_pane, "HEAD|TAIL", 0, 0, P.search_opt_regex | P.search_opt_case);
    try std.testing.expectEqual(@as(u32, 2), long_res.count);
    // Newest is TAIL at row 50 (2004 / 40 = 50, col 4..7).
    try std.testing.expectEqual(@as(u32, 50), long_pane.search_hit.?.start.y);
    try std.testing.expectEqual(@as(u16, 4), long_pane.search_hit.?.start.x);
    try std.testing.expectEqual(@as(u16, 7), long_pane.search_hit.?.end.x);
}

test "find options: navigation, wrapping, top inset, copy mode, alt-screen, resize, and snapshot restore match mask 0 (#928)" {
    const pane = try newPane();
    defer pane.destroy();
    pane.setFontSizePx(10); // 6x12 cells
    pane.resize(20, 6, 6, 12);
    pane.surface_w = 120;
    pane.surface_h = 72;
    var buf: [32]u8 = undefined;
    for (0..40) |i| {
        if (i == 5) pane.write("TargetAlpha\r\n") else if (i == 20) pane.write("TargetBeta\r\n") else if (i == 38) pane.write("TargetGamma\r\n") else pane.write(try std.fmt.bufPrint(&buf, "row {d}\r\n", .{i}));
    }

    // Newest-first ordering & wrap: position 1 = row 38, 2 = row 20, 3 = row 5.
    const opts = P.search_opt_regex | P.search_opt_case;
    const first = try findCompleteOpts(pane, "Target[A-Z][a-z]+", 0, 24, opts);
    try std.testing.expectEqual(@as(u32, 3), first.count);
    try std.testing.expectEqual(@as(u32, 1), first.position);
    try std.testing.expectEqual(@as(u32, 38), pane.search_hit.?.start.y);

    // Next (direction 1) moves to older row 20 and respects 24 px top inset (2 rows -> offset 18).
    const second = try findCompleteOpts(pane, "Target[A-Z][a-z]+", 1, 24, opts);
    try std.testing.expectEqual(@as(u32, 2), second.position);
    try std.testing.expectEqual(@as(u32, 20), pane.search_hit.?.start.y);
    try std.testing.expectEqual(@as(u64, 18), scrollOffset(pane));
    try std.testing.expectEqual(@as(usize, 1), pane.search_hits.items.len);

    // Next -> row 5 (pos 3), Next wraps -> row 38 (pos 1), Prev wraps -> row 5 (pos 3).
    try std.testing.expectEqual(@as(u32, 3), (try findCompleteOpts(pane, "Target[A-Z][a-z]+", 1, 0, opts)).position);
    try std.testing.expectEqual(@as(u32, 5), pane.search_hit.?.start.y);
    try std.testing.expectEqual(@as(u32, 1), (try findCompleteOpts(pane, "Target[A-Z][a-z]+", 1, 0, opts)).position);
    try std.testing.expectEqual(@as(u32, 3), (try findCompleteOpts(pane, "Target[A-Z][a-z]+", -1, 0, opts)).position);

    // Copy mode places cursor on match; clearing with options set keeps copy-mode cursor.
    try std.testing.expect(pane.copyModeKey(0, false));
    _ = try findCompleteOpts(pane, "TargetBeta", 0, 0, P.search_opt_case);
    try expectSelected(pane, "T");
    _ = try pane.find("", 0, 0, P.search_opt_case | P.search_opt_word);
    try std.testing.expect(!pane.opt_search.active);
    try std.testing.expect(pane.search_hit == null and pane.search_hits.items.len == 0);
    try std.testing.expect(pane.copyModeKey(Keys.KEYCODE_DPAD_RIGHT, true));
    try expectSelected(pane, "Ta");
    try std.testing.expect(pane.copyModeKey(Keys.KEYCODE_ESCAPE, false));

    // Alternate-screen switch clears primary hits immediately and restores them on return.
    _ = try findCompleteOpts(pane, "TargetGamma", 0, 0, P.search_opt_case);
    try std.testing.expect(pane.search_hit != null and pane.search_hits.items.len == 1);
    pane.write("\x1b[?1049h");
    try std.testing.expect(pane.search_hit == null and pane.search_hits.items.len == 0);
    try std.testing.expectEqual(@as(u32, 0), (try findCompleteOpts(pane, "TargetGamma", 0, 0, P.search_opt_case)).count);
    pane.write("\x1b[?1049l");
    try std.testing.expect(pane.search_hit != null and pane.search_hits.items.len == 1);
    try std.testing.expectEqual(@as(u32, 1), (try findCompleteOpts(pane, "TargetGamma", 0, 0, P.search_opt_case)).count);

    // Resize clears stale hits immediately; subsequent find locates reflowed coordinates.
    pane.resize(10, 6, 6, 12);
    try std.testing.expect(pane.search_hit == null and pane.search_hits.items.len == 0);
    const after_resize = try findCompleteOpts(pane, "TargetGamma", 0, 0, P.search_opt_case);
    try std.testing.expectEqual(@as(u32, 1), after_resize.count);
    try std.testing.expect(pane.search_hit.?.start.y < pane.search_hit.?.end.y);

    // Snapshot restore tears down options search completely.
    _ = try pane.restoreSnapshot(stream);
    try std.testing.expect(!pane.opt_search.active);
    try std.testing.expect(pane.search_hit == null and pane.search_hits.items.len == 0);
}

test "find options: idle refresh does zero scan or compile work, writes do not scan scrollback, and streaming never restarts a 20k scan (#928)" {
    const pane = try newPane();
    defer pane.destroy();
    pane.resize(80, 24, 6, 12);
    const unlimited: usize = std.math.maxInt(usize);
    try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_terminal_set(pane.term, c.GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_BYTES, &unlimited));
    // Populate 20,000 logical lines (one hit every 100 lines = 200 matches), batched into 16 KiB
    // writes so setup does not spend 20k separate lock/bump roundtrips.
    var batch: std.ArrayList(u8) = .empty;
    defer batch.deinit(std.testing.allocator);
    var line_buf: [96]u8 = undefined;
    for (0..20_000) |i| {
        const line = if (i % 100 == 0)
            try std.fmt.bufPrint(&line_buf, "line {d:0>5} TargetWord 한글\r\n", .{i})
        else
            try std.fmt.bufPrint(&line_buf, "line {d:0>5} filler_text_0123456789\r\n", .{i});
        try batch.appendSlice(std.testing.allocator, line);
        if (batch.items.len >= 16_384) {
            pane.write(batch.items);
            batch.clearRetainingCapacity();
        }
    }
    if (batch.items.len > 0) pane.write(batch.items);
    var total_rows: usize = 0;
    try std.testing.expectEqual(c.GHOSTTY_SUCCESS, c.ghostty_terminal_get(pane.term, c.GHOSTTY_TERMINAL_DATA_TOTAL_ROWS, &total_rows));
    try std.testing.expect(total_rows >= 20_000);
    // Tick-count enforcement on 20k lines for Case, Regex, Word, and Combined:
    // must be chunked (> 1 tick) yet small (<= 6 ticks so Kotlin's 120ms poll stays fast).
    const cases = [_]struct { query: []const u8, opts: u32, want: u32 }{
        .{ .query = "TargetWord", .opts = P.search_opt_case, .want = 200 },
        .{ .query = "Target[A-Za-z]+", .opts = P.search_opt_regex, .want = 200 },
        .{ .query = "targetword", .opts = P.search_opt_word, .want = 200 },
        .{ .query = "Target[A-Z][a-z]+", .opts = P.search_opt_case | P.search_opt_regex | P.search_opt_word, .want = 200 },
    };
    for (cases) |tc| {
        const run = try findCompleteCountTicks(pane, tc.query, 0, 0, tc.opts);
        try std.testing.expectEqual(tc.want, run.result.count);
        try std.testing.expect(!run.result.pending);
        try std.testing.expect(run.ticks >= 2 and run.ticks <= 6);
    }

    // Unchanged idle refresh must perform ZERO scan work and ZERO recompilation.
    const scans_idle = pane.opt_search.stats.scan_calls;
    const rows_idle = pane.opt_search.stats.rows_scanned;
    const compiles_idle = pane.opt_search.stats.compile_count;
    for (0..10) |_| {
        const idle_res = try pane.find("Target[A-Z][a-z]+", 0, 0, P.search_opt_case | P.search_opt_regex | P.search_opt_word);
        try std.testing.expectEqual(@as(u32, 200), idle_res.count);
        try std.testing.expect(!idle_res.pending);
    }
    try std.testing.expectEqual(scans_idle, pane.opt_search.stats.scan_calls);
    try std.testing.expectEqual(rows_idle, pane.opt_search.stats.rows_scanned);
    try std.testing.expectEqual(compiles_idle, pane.opt_search.stats.compile_count);

    // Terminal writes must NOT scan scrollback in the write path, and a post-write find must only
    // scan the active + newly scrolled tail (not rescan all 20,000 rows) without recompiling.
    pane.write("streamed TargetWord one\r\nstreamed TargetWord two\r\n");
    try std.testing.expectEqual(scans_idle, pane.opt_search.stats.scan_calls);
    try std.testing.expectEqual(rows_idle, pane.opt_search.stats.rows_scanned);
    const after_stream = try findCompleteCountTicks(pane, "Target[A-Z][a-z]+", 0, 0, P.search_opt_case | P.search_opt_regex | P.search_opt_word);
    try std.testing.expectEqual(@as(u32, 202), after_stream.result.count);
    try std.testing.expectEqual(@as(u32, 1), after_stream.ticks);
    try std.testing.expect(pane.opt_search.stats.rows_scanned - rows_idle < 200);
    try std.testing.expectEqual(compiles_idle, pane.opt_search.stats.compile_count);

    // Streaming writes arriving between EVERY pending tick must NOT starve or restart a 20k scan.
    const restarts_before = pane.opt_search.stats.full_restarts;
    var res = try pane.find("TargetWord", 0, 0, P.search_opt_case | P.search_opt_word);
    try std.testing.expect(res.pending);
    var stream_ticks: u32 = 1;
    while (res.pending) {
        pane.write("mid-scan TargetWord\r\n");
        res = try pane.find("TargetWord", 0, 0, P.search_opt_case | P.search_opt_word);
        stream_ticks += 1;
        if (stream_ticks > 10) return error.SearchStarved;
    }
    try std.testing.expectEqual(restarts_before, pane.opt_search.stats.full_restarts);
    try std.testing.expect(stream_ticks >= 2 and stream_ticks <= 6);
    try std.testing.expectEqual(@as(u32, 202 + (stream_ticks - 1)), res.count);
}

test "find options: a resource limit makes the search unavailable, clears hits, and recovers (#928)" {
    const pane = try newPane();
    defer pane.destroy();
    pane.resize(80, 6, 6, 12);
    pane.write("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa!\r\n");
    // More than one 1024-row chunk of matches below the failing line: the earlier chunk's hits are
    // accumulated before the failing chunk, so clearing them at the limit is observable.
    for (0..1100) |_| pane.write("aaaa\r\n");

    // Lower match limit through the deterministic test seam for fast proof, then also verify the
    // production limit. A limit must not be reported as "No matches": it is unavailable.
    pane.opt_search.limits.match_limit = 5_000;
    const hits_before = pane.opt_search.stats.limit_hits;
    try std.testing.expectError(error.SearchUnavailable, pane.find("(a+)+$", 0, 0, P.search_opt_regex));
    try std.testing.expect(pane.opt_search.stats.limit_hits > hits_before);
    try std.testing.expect(pane.search_hit == null and pane.search_hits.items.len == 0);
    // Repeating the refused pattern is stable, does not rescan (no retry spin), and leaves no
    // partial segments for a scroll to paint.
    const scans_after_refusal = pane.opt_search.stats.scan_calls;
    try std.testing.expectError(error.SearchUnavailable, pane.find("(a+)+$", 0, 0, P.search_opt_regex));
    try std.testing.expectEqual(scans_after_refusal, pane.opt_search.stats.scan_calls);
    try std.testing.expectEqual(@as(usize, 0), pane.opt_search.totalMatches());
    _ = pane.pan(0, 24, 0, 0);
    try std.testing.expectError(error.SearchUnavailable, pane.find("(a+)+$", 0, 0, P.search_opt_regex));
    try std.testing.expect(pane.search_hit == null and pane.search_hits.items.len == 0);
    try std.testing.expectEqual(@as(usize, 0), pane.opt_search.totalMatches());

    const hits_before2 = pane.opt_search.stats.limit_hits;
    pane.opt_search.limits.match_limit = 50_000; // production default
    try std.testing.expectError(error.SearchUnavailable, pane.find("(a|aa)+$", 0, 0, P.search_opt_regex));
    try std.testing.expect(pane.opt_search.stats.limit_hits > hits_before2);
    try std.testing.expect(pane.search_hit == null and pane.search_hits.items.len == 0);

    // A query change recovers with real hits on the same pane.
    const recovered = try findCompleteOpts(pane, "a+!", 0, 0, P.search_opt_regex);
    try std.testing.expectEqual(@as(u32, 1), recovered.count);
    try std.testing.expect(pane.search_hit != null);
    // And mask 0 still runs the Ghostty engine afterwards.
    const plain = try findComplete(pane, "!", 0);
    try std.testing.expectEqual(@as(u32, 1), plain.count);

    // Compile limits reject excessive nesting and overlong patterns cleanly as InvalidPattern.
    var nested: [200]u8 = undefined;
    @memset(nested[0..100], '(');
    @memset(nested[100..200], ')');
    try std.testing.expectError(error.InvalidPattern, pane.find(&nested, 0, 0, P.search_opt_regex));

    var overlong: [5000]u8 = undefined;
    @memset(&overlong, 'a');
    try std.testing.expectError(error.InvalidPattern, pane.find(&overlong, 0, 0, P.search_opt_regex));
}

test "find options: a refusal on the alternate screen does not restore the primary highlight (#928)" {
    const pane = try newPane();
    defer pane.destroy();
    pane.resize(80, 6, 6, 12);
    pane.write("aaaa");
    // The same query matches the short primary line and blows up on the long alternate line, so the
    // saved primary segments survive until the refusal (a new needle would clear them in configure).
    const primary = try findCompleteOpts(pane, "(a+)+$", 0, 0, P.search_opt_regex);
    try std.testing.expectEqual(@as(u32, 1), primary.count);
    try std.testing.expect(pane.search_hit != null and pane.search_hits.items.len == 1);

    // A refusal on the alternate screen must not bring the saved primary segments back as a hit.
    pane.write("\x1b[?1049h");
    pane.write("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa!\r\n");
    pane.write("x");
    try std.testing.expectError(error.SearchUnavailable, pane.find("(a+)+$", 0, 0, P.search_opt_regex));
    try std.testing.expect(pane.search_hit == null);
    pane.write("\x1b[?1049l");
    try std.testing.expect(pane.search_hit == null and pane.search_hits.items.len == 0);
    try std.testing.expectEqual(@as(usize, 0), pane.opt_search.totalMatches());

    // The refusal stands until the query changes, then a real search recovers.
    try std.testing.expectError(error.SearchUnavailable, pane.find("(a+)+$", 0, 0, P.search_opt_regex));
    const recovered = try findCompleteOpts(pane, "aaaa", 0, 0, P.search_opt_regex);
    try std.testing.expectEqual(@as(u32, 1), recovered.count);
}

test {
    _ = @import("test_links.zig");
    // The pane's images: the list, a tap's hit and the pixels (#1274).
    _ = P.Images;
    _ = @import("test_images.zig");
    // The renderer's own tests (its GL-free part).
    _ = Renderer;
    _ = @import("Trace.zig");
    _ = @import("GlyphCache.zig");
    // The colour text too close to its background is drawn in, and its tests (#653).
    _ = @import("Contrast.zig");
}

/// A 20×3 grid of 6×12 px cells. `tapCell` taps the middle of a cell.
fn linkPane() !*Pane {
    const p = try newPane();
    p.setFontSizePx(10);
    p.resize(20, 3, 6, 12);
    p.surface_w = 120;
    p.surface_h = 36;
    return p;
}

fn tapCell(x: u16, y: u16) [2]f32 {
    return .{ @as(f32, @floatFromInt(x)) * 6 + 3, @as(f32, @floatFromInt(y)) * 12 + 6 };
}

fn expectLinkAt(p: *Pane, at: [2]f32, kind: P.LinkKind, target: []const u8) !P.Link {
    const link = (try p.linkAt(std.testing.allocator, at[0], at[1])) orelse return error.NoLink;
    errdefer link.deinit(std.testing.allocator);
    try std.testing.expectEqual(kind, link.kind);
    try std.testing.expectEqualStrings(target, link.target);
    return link;
}

test "a tap on a URL that wraps onto the next row finds the whole URL" {
    const p = try linkPane();
    defer p.destroy();
    p.write("see https://example.com/abc"); // "com/abc" wraps onto row 1
    const link = try expectLinkAt(p, tapCell(2, 1), .url, "https://example.com/abc");
    defer link.deinit(std.testing.allocator);
    try std.testing.expectEqual(@as(u16, 4), link.start.x);
    try std.testing.expectEqual(@as(u32, 0), link.start.y);
    try std.testing.expectEqual(@as(u16, 6), link.end.x);
    try std.testing.expectEqual(@as(u32, 1), link.end.y);
    const first = try expectLinkAt(p, tapCell(5, 0), .url, "https://example.com/abc");
    first.deinit(std.testing.allocator);
}

/// A tap on each of `cells` finds the file `target`, which the pane shows from the cell `start` to the cell `end`.
fn expectFileAt(p: *Pane, cells: []const [2]u16, target: []const u8, start: [2]u16, end: [2]u16) !void {
    for (cells) |cell| {
        const link = try expectLinkAt(p, tapCell(cell[0], cell[1]), .file, target);
        defer link.deinit(std.testing.allocator);
        try std.testing.expectEqual(start, .{ link.start.x, @as(u16, @intCast(link.start.y)) });
        try std.testing.expectEqual(end, .{ link.end.x, @as(u16, @intCast(link.end.y)) });
    }
}

test "a tap on a spaced path that wraps finds the whole path" {
    const Case = struct { text: []const u8, cells: []const [2]u16, target: []const u8, start: [2]u16, end: [2]u16 };
    for ([_]Case{
        // The space inside a row, in its last cell and in the first cell of the next.
        .{ .text = "cat /home/me/My Docs/a.txt", .cells = &.{ .{ 5, 0 }, .{ 15, 0 }, .{ 17, 0 }, .{ 2, 1 } }, .target = "/home/me/My Docs/a.txt", .start = .{ 4, 0 }, .end = .{ 5, 1 } },
        .{ .text = "see /home/me/Office Docs/a.txt", .cells = &.{ .{ 6, 0 }, .{ 19, 0 }, .{ 3, 1 } }, .target = "/home/me/Office Docs/a.txt", .start = .{ 4, 0 }, .end = .{ 9, 1 } },
        .{ .text = "see /home/me/Project Docs/a.txt", .cells = &.{ .{ 6, 0 }, .{ 0, 1 }, .{ 3, 1 } }, .target = "/home/me/Project Docs/a.txt", .start = .{ 4, 0 }, .end = .{ 10, 1 } },
        // A wide letter that does not fit leaves a blank cell, which is no space of the name.
        .{ .text = "/home/me/My Docs/한글.txt", .cells = &.{ .{ 0, 0 }, .{ 3, 1 } }, .target = "/home/me/My Docs/한글.txt", .start = .{ 0, 0 }, .end = .{ 5, 1 } },
        // The closing quote is on the next row.
        .{ .text = "cat: '/home/me/My File.txt': No such file or directory", .cells = &.{ .{ 7, 0 }, .{ 17, 0 }, .{ 2, 1 } }, .target = "/home/me/My File.txt", .start = .{ 6, 0 }, .end = .{ 5, 1 } },
        // Alone on its line, which the pane fills with blanks.
        .{ .text = "/home/me/Team Meeting Notes.pdf", .cells = &.{ .{ 1, 0 }, .{ 13, 0 }, .{ 9, 1 } }, .target = "/home/me/Team Meeting Notes.pdf", .start = .{ 0, 0 }, .end = .{ 10, 1 } },
    }) |case| {
        const p = try linkPane();
        defer p.destroy();
        p.write(case.text);
        try expectFileAt(p, case.cells, case.target, case.start, case.end);
        // The underline covers the same cells, the space among them.
        for (case.cells) |cell| {
            try std.testing.expect(p.markLink(tapCell(cell[0], cell[1])[0], tapCell(cell[0], cell[1])[1]));
            const mark = p.link_mark orelse return error.NoMark;
            try std.testing.expectEqual(case.start, .{ mark.start.x, @as(u16, @intCast(mark.start.y)) });
            try std.testing.expectEqual(case.end, .{ mark.end.x, @as(u16, @intCast(mark.end.y)) });
        }
    }
}

test "the end of a line and a wrap between two paths do not make them one" {
    const p = try linkPane();
    defer p.destroy();
    p.write("see /home/me/Office\r\nDocs/a.txt");
    try expectFileAt(p, &.{ .{ 6, 0 }, .{ 18, 0 } }, "/home/me/Office", .{ 4, 0 }, .{ 18, 0 });
    try expectFileAt(p, &.{ .{ 0, 1 }, .{ 9, 1 } }, "Docs/a.txt", .{ 0, 1 }, .{ 9, 1 });
    p.write("\x1b[2J\x1b[Hcp /home/me/app src/a.kt"); // wraps after "src/"
    try expectFileAt(p, &.{.{ 5, 0 }}, "/home/me/app", .{ 3, 0 }, .{ 14, 0 });
    try expectFileAt(p, &.{ .{ 17, 0 }, .{ 1, 1 } }, "src/a.kt", .{ 16, 0 }, .{ 3, 1 });
    p.write("\x1b[2J\x1b[H/home/me/Docs2/a.kt"); // one blank to the edge
    try expectFileAt(p, &.{ .{ 3, 0 }, .{ 18, 0 } }, "/home/me/Docs2/a.kt", .{ 0, 0 }, .{ 18, 0 });
    try std.testing.expect((try p.linkAt(std.testing.allocator, tapCell(19, 0)[0], tapCell(19, 0)[1])) == null);
}

test "a tap off any link finds none" {
    const p = try linkPane();
    defer p.destroy();
    p.write("see https://example.com x");
    try std.testing.expect((try p.linkAt(std.testing.allocator, tapCell(1, 0)[0], tapCell(1, 0)[1])) == null);
    try std.testing.expect((try p.linkAt(std.testing.allocator, tapCell(10, 2)[0], tapCell(10, 2)[1])) == null);
    try std.testing.expect((try p.linkAt(std.testing.allocator, 500, 6)) == null);
}

test "an OSC 8 hyperlink is the link of every cell it covers" {
    const p = try linkPane();
    defer p.destroy();
    p.write("\x1b]8;;https://docs.example/x\x1b\\click here\x1b]8;;\x1b\\ plain");
    const link = try expectLinkAt(p, tapCell(7, 0), .url, "https://docs.example/x");
    defer link.deinit(std.testing.allocator);
    try std.testing.expectEqual(@as(u16, 0), link.start.x);
    try std.testing.expectEqual(@as(u16, 9), link.end.x);
    try std.testing.expect((try p.linkAt(std.testing.allocator, tapCell(13, 0)[0], tapCell(13, 0)[1])) == null);
}

test "an OSC 8 file link and a loopback link are told apart" {
    const p = try linkPane();
    defer p.destroy();
    p.write("\x1b]8;;file://host/home/me/a.png\x1b\\a.png\x1b]8;;\x1b\\ \x1b]8;;http://localhost:5173/\x1b\\app\x1b]8;;\x1b\\");
    const file = try expectLinkAt(p, tapCell(1, 0), .file, "file://host/home/me/a.png");
    file.deinit(std.testing.allocator);
    const local = try expectLinkAt(p, tapCell(7, 0), .localhost, "http://localhost:5173/");
    local.deinit(std.testing.allocator);
}

test "a link tells whether a program set it and whether its text shows its target" {
    const p = try linkPane();
    defer p.destroy();
    // Row 0: a hyperlink under other text. Row 1: one on blank cells. Row 2: a URL in the text.
    p.write("\x1b]8;;https://evil.example/x\x1b\\click here\x1b]8;;\x1b\\\r\n");
    p.write("\x1b]8;;https://evil.example/y\x1b\\    \x1b]8;;\x1b\\\r\n");
    p.write("see https://x.com/a");
    const hidden = try expectLinkAt(p, tapCell(7, 0), .url, "https://evil.example/x");
    hidden.deinit(std.testing.allocator);
    try std.testing.expect(hidden.set and !hidden.shown);
    const blank = try expectLinkAt(p, tapCell(2, 1), .url, "https://evil.example/y");
    blank.deinit(std.testing.allocator);
    try std.testing.expect(blank.set and !blank.shown);
    const read = try expectLinkAt(p, tapCell(6, 2), .url, "https://x.com/a");
    read.deinit(std.testing.allocator);
    try std.testing.expect(!read.set and read.shown);
}

test "a hyperlink a program set on its own target shows it, also over a wrap" {
    const p = try linkPane();
    defer p.destroy();
    // 22 cells on a 20 column grid: the last two wrap onto row 1.
    p.write("\x1b]8;;https://docs.example/a\x1b\\https://docs.example/a\x1b]8;;\x1b\\\r\n");
    // Another target under text that reads as a URL.
    p.write("\x1b]8;;https://evil.example/\x1b\\https://x.com/\x1b]8;;\x1b\\");
    const same = try expectLinkAt(p, tapCell(1, 1), .url, "https://docs.example/a");
    same.deinit(std.testing.allocator);
    try std.testing.expect(same.set and same.shown);
    const other = try expectLinkAt(p, tapCell(3, 2), .url, "https://evil.example/");
    other.deinit(std.testing.allocator);
    try std.testing.expect(other.set and !other.shown);
}

test "a path reports its line, and a bare loopback address gets http" {
    const p = try linkPane();
    defer p.destroy();
    p.write("src/a.kt:12 x\r\non localhost:3000.");
    const path = try expectLinkAt(p, tapCell(2, 0), .file, "src/a.kt");
    defer path.deinit(std.testing.allocator);
    try std.testing.expectEqual(@as(u32, 12), path.line);
    try std.testing.expectEqual(@as(u16, 10), path.end.x);
    const local = try expectLinkAt(p, tapCell(5, 1), .localhost, "http://localhost:3000");
    local.deinit(std.testing.allocator);
}

test "a marked link is the pane's link mark until it is cleared" {
    const p = try linkPane();
    defer p.destroy();
    p.write("see https://example.com/abc");
    try std.testing.expect(!p.markLink(tapCell(1, 0)[0], tapCell(1, 0)[1]));
    try std.testing.expect(p.link_mark == null);
    try std.testing.expect(p.markLink(tapCell(2, 1)[0], tapCell(2, 1)[1]));
    const mark = p.link_mark orelse return error.NoMark;
    try std.testing.expect(mark.contains(4, 0) and mark.contains(19, 0) and mark.contains(6, 1));
    try std.testing.expect(!mark.contains(3, 0) and !mark.contains(7, 1));
    p.unmarkLink();
    try std.testing.expect(p.link_mark == null);
}

test "a URL over many rows is found whole from any of its rows" {
    const p = try linkPane();
    defer p.destroy();
    var url: [400]u8 = undefined;
    @memcpy(url[0..14], "https://x.com/");
    @memset(url[14..], 'a');
    p.write(&url); // 20 rows of 20 columns; the last 3 are on screen
    const link = try expectLinkAt(p, tapCell(5, 1), .url, &url);
    link.deinit(std.testing.allocator);
}

test "a URL longer than the rows read around a tap is no link rather than a cut one" {
    const p = try linkPane();
    defer p.destroy();
    var url: [20 * 80]u8 = undefined;
    @memcpy(url[0..14], "https://x.com/");
    @memset(url[14..], 'a');
    p.write(&url);
    // Drag the history down until the URL's first row, with its scheme, is the top row.
    _ = p.pan(0, 12 * 100, 0, 0);
    const top = (try p.linkAt(std.testing.allocator, tapCell(5, 0)[0], tapCell(5, 0)[1]));
    defer if (top) |link| link.deinit(std.testing.allocator);
    try std.testing.expect(top == null);
}

test "a long OSC 8 hyperlink keeps its whole target" {
    // Ghostty's OSC parser takes up to 2048 bytes, "8;;" included: a longer link never exists.
    const p = try linkPane();
    defer p.destroy();
    var uri: [2040]u8 = undefined;
    @memcpy(uri[0..14], "https://x.com/");
    @memset(uri[14..], 'b');
    var buf: [2100]u8 = undefined;
    const seq = try std.fmt.bufPrint(&buf, "\x1b]8;;{s}\x1b\\click here\x1b]8;;\x1b\\", .{uri});
    p.write(seq);
    const link = try expectLinkAt(p, tapCell(2, 0), .url, &uri);
    link.deinit(std.testing.allocator);
}

test "a pane scrolled back into history has no cell for a click" {
    const p = try linkPane();
    defer p.destroy();
    p.write("1\r\n2\r\n3\r\n4\r\n5\r\n6\r\n7\r\n8");
    p.write("\x1b[?1000h");
    try std.testing.expect(p.mouseCell(tapCell(1, 1)[0], tapCell(1, 1)[1]) != null);
    p.write("\x1b[?1000l");
    _ = p.pan(0, 24, 0, 0); // two rows back into history
    p.write("\x1b[?1000h");
    // The program counts rows from the bottom; the rows on screen are older ones.
    try std.testing.expect(p.mouseCell(tapCell(1, 1)[0], tapCell(1, 1)[1]) == null);
}

test "liveCell: the cell under a point and its grid need no program taking the mouse (#1394)" {
    const p = try linkPane();
    defer p.destroy();
    p.write("alpha one\r\nbeta two\r\ngamma");
    const tap = tapCell(1, 1);
    // Nothing takes the mouse: a click's requirement, not a long press's.
    try std.testing.expect(p.mouseCell(tap[0], tap[1]) == null);
    const cell = p.liveCell(tap[0], tap[1]) orelse return error.NoCell;
    try std.testing.expectEqual(Pane.LiveCell{ .x = 1, .y = 1, .cols = 20, .rows = 3 }, cell);
    // The grid's size is part of the cell: the same place in a resized grid is another cell.
    try std.testing.expect(!cell.eql(.{ .x = cell.x, .y = cell.y, .cols = 21, .rows = cell.rows }));
    try std.testing.expect(!cell.eql(.{ .x = cell.x, .y = cell.y, .cols = cell.cols, .rows = 4 }));
    // The far corner of the last cell is in it; past the grid, and a point that is no place,
    // are not.
    try std.testing.expectEqual(Pane.LiveCell{ .x = 19, .y = 2, .cols = 20, .rows = 3 }, p.liveCell(119.99, 35.99).?);
    try std.testing.expect(p.liveCell(120, 6) == null);
    try std.testing.expect(p.liveCell(6, 36) == null);
    try std.testing.expect(p.liveCell(-0.5, 6) == null);
    try std.testing.expect(p.liveCell(6, -1) == null);
    try std.testing.expect(p.liveCell(std.math.nan(f32), 6) == null);
    try std.testing.expect(p.liveCell(6, std.math.inf(f32)) == null);
}

test "liveCell: scrolled back into history is no cell, and the live bottom is again (#1394)" {
    const p = try linkPane();
    defer p.destroy();
    p.write("1\r\n2\r\n3\r\n4\r\n5\r\n6\r\n7\r\n8");
    const tap = tapCell(1, 1);
    try std.testing.expect(p.liveCell(tap[0], tap[1]) != null);
    _ = p.pan(0, 24, 0, 0); // two rows back into history
    // The rows on screen are older ones, not rows of the live list.
    try std.testing.expect(p.liveCell(tap[0], tap[1]) == null);
    _ = p.pan(0, -24, 0, 0);
    try std.testing.expect(p.liveCell(tap[0], tap[1]) != null);
}

test "liveCell: the margin is no cell, and a panned grid moves its cells with it (#1394)" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // 6 x 12 px
    p.resize(6, 3, 1, 1);
    p.setPaddingPx(4);
    p.surface_w = 38;
    p.surface_h = 40;
    // Grid origin (4, 4): the margin before it is no cell.
    try std.testing.expectEqual(Pane.LiveCell{ .x = 0, .y = 0, .cols = 6, .rows = 3 }, p.liveCell(4, 4).?);
    try std.testing.expectEqual(Pane.LiveCell{ .x = 1, .y = 1, .cols = 6, .rows = 3 }, p.liveCell(13, 22).?);
    try std.testing.expect(p.liveCell(3.99, 10) == null);
    try std.testing.expect(p.liveCell(10, 3.99) == null);
    _ = p.pan(-2, -2, 0, 0); // grid origin (2, 2)
    try std.testing.expectEqual(Pane.LiveCell{ .x = 0, .y = 0, .cols = 6, .rows = 3 }, p.liveCell(4, 4).?);
    try std.testing.expectEqual(Pane.LiveCell{ .x = 1, .y = 1, .cols = 6, .rows = 3 }, p.liveCell(11, 20).?);
    try std.testing.expect(p.liveCell(1.99, 10) == null);
    try std.testing.expect(p.liveCell(10, 1.99) == null);
}

test "liveCell: a resized grid reports its new size, and a point past its edge is no cell (#1394)" {
    const p = try newPane();
    defer p.destroy();
    p.setFontSizePx(10); // 6 x 12 px
    p.resize(20, 3, 6, 12);
    p.surface_w = 120;
    p.surface_h = 36;
    try std.testing.expectEqual(Pane.LiveCell{ .x = 19, .y = 2, .cols = 20, .rows = 3 }, p.liveCell(119, 35).?);
    p.resize(12, 2, 6, 12);
    try std.testing.expectEqual(Pane.LiveCell{ .x = 11, .y = 1, .cols = 12, .rows = 2 }, p.liveCell(71, 23).?);
    // The last column and the last row of the grid before are past the grid now.
    try std.testing.expect(p.liveCell(72, 23) == null);
    try std.testing.expect(p.liveCell(71, 24) == null);
}

/// A pane of `cols` × `rows` cells of 6 × 12 px, its surface just the grid, showing `text`.
fn pointerPane(cols: u16, rows: u16, text: []const u8) !*Pane {
    const p = try newPane();
    errdefer p.destroy();
    p.resize(cols, rows, 1, 1);
    p.setFontSizePx(10); // cell 6x12
    p.surface_w = @as(u32, cols) * 6;
    p.surface_h = @as(u32, rows) * 12;
    p.write(text);
    return p;
}

/// The surface point in the middle of cell (col, row) of a 6 × 12 px grid at the surface's corner.
fn cellAt(col: f32, row: f32) [2]f32 {
    return .{ col * 6 + 3, row * 12 + 6 };
}

test "pointer select: a press alone selects nothing, and its drag selects from its cell over three lines" {
    // A program that takes the mouse: what the pointer selects stays in the pane all the same.
    const p = try pointerPane(12, 4, "\x1b[?1000halpha one\r\nbeta two\r\ngamma\r\ndelta");
    defer p.destroy();
    const a = cellAt(0, 0);
    try std.testing.expectEqual(Pane.PointerAnswer{}, p.pointerSelect(.press, a[0], a[1], 1, false));
    try std.testing.expect(!p.hasSelection());
    // Over the last cell of "gamma", past its middle.
    try std.testing.expect(p.pointerSelect(.drag, 4 * 6 + 5, 2 * 12 + 6, 1, false).selected);
    try expectSelected(p, "alpha one\nbeta two\ngamma");
    // Back up a line, then on: the press's cell is the anchor all along.
    _ = p.pointerSelect(.drag, 4 * 6 + 5, 1 * 12 + 6, 1, false);
    try expectSelected(p, "alpha one\nbeta ");
    _ = p.pointerSelect(.drag, 4 * 6 + 5, 2 * 12 + 6, 1, false);
    try expectSelected(p, "alpha one\nbeta two\ngamma");
    const done = p.pointerSelect(.release, 4 * 6 + 5, 2 * 12 + 6, 1, false);
    try std.testing.expect(done.selected);
    try std.testing.expect(done.scroll == null);
    try expectSelected(p, "alpha one\nbeta two\ngamma");
    // A press and a release where it went down are a click: nothing selected, the release says so.
    const b = cellAt(2, 3);
    _ = p.pointerSelect(.press, b[0], b[1], 1, false);
    try std.testing.expect(!p.pointerSelect(.release, b[0], b[1], 1, false).selected);
}

test "pointer select: two clicks select the word and drag by words, three the line and drag by lines" {
    const p = try pointerPane(12, 4, "alpha one\r\nbeta two\r\ngamma\r\ndelta");
    defer p.destroy();
    const beta = cellAt(1, 1);
    try std.testing.expect(p.pointerSelect(.press, beta[0], beta[1], 2, false).selected);
    try expectSelected(p, "beta");
    const two = cellAt(6, 1);
    _ = p.pointerSelect(.drag, two[0], two[1], 2, false);
    try expectSelected(p, "beta two");
    try std.testing.expect(p.pointerSelect(.release, two[0], two[1], 2, false).selected);

    const gamma = cellAt(2, 2);
    try std.testing.expect(p.pointerSelect(.press, gamma[0], gamma[1], 3, false).selected);
    try expectSelected(p, "gamma");
    const delta = cellAt(1, 3);
    _ = p.pointerSelect(.drag, delta[0], delta[1], 3, false);
    try expectSelected(p, "gamma\ndelta");
    try std.testing.expect(p.pointerSelect(.release, delta[0], delta[1], 3, false).selected);
}

test "pointer select: a triple click keeps a line's indentation and drops its trailing spaces" {
    const p = try pointerPane(12, 3, "  gamma  \r\ndelta");
    defer p.destroy();
    const gamma = cellAt(4, 0);
    try std.testing.expect(p.pointerSelect(.press, gamma[0], gamma[1], 3, false).selected);
    try expectSelected(p, "  gamma");
    _ = p.pointerSelect(.release, gamma[0], gamma[1], 3, false);
}

test "pointer select: a line's copy and a triple click at its row survive a taller line height" {
    const p = try pointerPane(12, 4, "alpha one\r\nbeta two\r\ngamma\r\ndelta");
    defer p.destroy();
    // A line's gesture on the second row selects that line at the font's line height: cells 6 x 12.
    const beta = cellAt(1, 1);
    try std.testing.expect(p.pointerSelect(.press, beta[0], beta[1], 3, false).selected);
    try expectSelected(p, "beta two");
    try std.testing.expect(p.pointerSelect(.release, beta[0], beta[1], 3, false).selected);

    // A taller line height resizes every cell, as a changed `fontLineHeight` does (Pane.setFont).
    p.setFont(1.5);
    p.lock.lock();
    const cell = p.cellSizeLocked();
    p.lock.unlock();
    try std.testing.expectEqual(@as(u32, 6), cell.w);
    try std.testing.expectEqual(@as(u32, 15), cell.h);
    // The line the gesture selected is still the text a copy takes.
    try expectSelected(p, "beta two");

    // A triple click at y = 28 is row 2 at the font's 12 px cells ("gamma") and row 1 at the new 15 px ones ("beta two"),
    // so a hit test that kept the old cell height would select the wrong line.
    const at = [2]f32{ beta[0], 28 };
    try std.testing.expect(p.pointerSelect(.press, at[0], at[1], 3, false).selected);
    try expectSelected(p, "beta two");
    _ = p.pointerSelect(.release, at[0], at[1], 3, false);
}

test "pointer select: moving a line selection's start keeps the copy trimmed" {
    const p = try pointerPane(12, 3, "  gamma  \r\ndelta");
    defer p.destroy();
    const gamma = cellAt(4, 0);
    try std.testing.expect(p.pointerSelect(.press, gamma[0], gamma[1], 3, false).selected);
    const g = cellAt(2, 0);
    _ = p.moveSelectionHandle(true, g[0], g[1]);
    try expectSelected(p, "gamma");
    _ = p.pointerSelect(.release, gamma[0], gamma[1], 3, false);
}

test "pointer select: a Shift press before the line and its drag keep the line's copy trimmed" {
    const p = try pointerPane(12, 3, "top\r\n  gamma  \r\nend");
    defer p.destroy();
    const gamma = cellAt(4, 1);
    try std.testing.expect(p.pointerSelect(.press, gamma[0], gamma[1], 3, false).selected);
    // Shift in front of the line: the line's end becomes the fixed end, and the drag moves the front on.
    const top = cellAt(0, 0);
    _ = p.pointerSelect(.press, top[0], top[1], 1, true);
    _ = p.pointerSelect(.drag, top[0], top[1], 1, false);
    _ = p.pointerSelect(.release, top[0], top[1], 1, false);
    try expectSelected(p, "top\n  gamma");
}

test "pointer select: an end handle put back on its cell keeps the line's copy trimmed" {
    const p = try pointerPane(12, 3, "  gamma  \r\ndelta");
    defer p.destroy();
    const gamma = cellAt(4, 0);
    try std.testing.expect(p.pointerSelect(.press, gamma[0], gamma[1], 3, false).selected);
    const end = cellAt(11, 0);
    _ = p.moveSelectionHandle(false, end[0], end[1]);
    try expectSelected(p, "  gamma");
    _ = p.pointerSelect(.release, gamma[0], gamma[1], 3, false);
}

test "pointer select: moving the end handle past the line copies the spaces it covers" {
    const p = try pointerPane(12, 3, "  gamma  \r\ndelta");
    defer p.destroy();
    const gamma = cellAt(4, 0);
    try std.testing.expect(p.pointerSelect(.press, gamma[0], gamma[1], 3, false).selected);
    const later = cellAt(1, 1);
    _ = p.moveSelectionHandle(false, later[0], later[1]);
    try expectSelected(p, "  gamma  \nde");
    _ = p.pointerSelect(.release, gamma[0], gamma[1], 3, false);
}

test "pointer select: Shift moves the selection's end on the clicked side to the cell, and its drag moves it on" {
    const p = try pointerPane(12, 4, "alpha one\r\nbeta two\r\ngamma\r\ndelta");
    defer p.destroy();
    // Without a selection Shift selects nothing: a press as any other.
    const g = cellAt(0, 2);
    try std.testing.expect(!p.pointerSelect(.press, g[0], g[1], 1, true).selected);
    _ = p.pointerSelect(.release, g[0], g[1], 1, true);
    try std.testing.expect(!p.hasSelection());

    p.selectWord(cellAt(6, 1)[0], cellAt(6, 1)[1]); // "two"
    try expectSelected(p, "two");
    const after = cellAt(2, 3);
    try std.testing.expect(p.pointerSelect(.press, after[0], after[1], 1, true).selected);
    try expectSelected(p, "two\ngamma\ndel");
    const further = cellAt(4, 3);
    _ = p.pointerSelect(.drag, further[0], further[1], 1, true);
    try expectSelected(p, "two\ngamma\ndelta");
    try std.testing.expect(p.pointerSelect(.release, further[0], further[1], 1, true).selected);

    // Before the selection: its last cell stays and its first goes to the cell.
    const before = cellAt(6, 0);
    try std.testing.expect(p.pointerSelect(.press, before[0], before[1], 1, true).selected);
    try expectSelected(p, "one\nbeta two\ngamma\ndelta");
    _ = p.pointerSelect(.release, before[0], before[1], 1, true);
}

test "pointer select: held past the top, the view moves a row a step into the history and the press's cell stays the anchor" {
    const p = try pointerPane(12, 2, "first\r\nsecond\r\nthird\r\nfourth\r\nfifth\r\nsixth");
    defer p.destroy();
    try std.testing.expectEqual(@as(u64, 4), scrollOffset(p));
    // From the end of "sixth" to the first cell of "fifth": no scroll yet.
    _ = p.pointerSelect(.press, 4 * 6 + 5, 1 * 12 + 6, 1, false);
    const inside = p.pointerSelect(.drag, 1, 6, 1, false);
    try std.testing.expect(inside.selected and inside.scroll == null);
    try expectSelected(p, "fifth\nsixth");
    // Above the pane: it asks to scroll up, and each step moves the view a row and selects on.
    const above = p.pointerSelect(.drag, 1, -20, 1, false);
    try std.testing.expect(above.scroll.? == .up);
    try std.testing.expectEqual(@as(i32, 3), above.bits());
    _ = p.pointerSelect(.scroll, 1, -20, 1, false);
    try std.testing.expectEqual(@as(u64, 3), scrollOffset(p));
    try expectSelected(p, "fourth\nfifth\nsixth");
    const step = p.pointerSelect(.scroll, 1, -20, 1, false);
    try std.testing.expectEqual(@as(u64, 2), scrollOffset(p));
    try std.testing.expect(step.scroll.? == .up);
    try expectSelected(p, "third\nfourth\nfifth\nsixth");
    // The anchor is off the screen now, and the selection still ends on it.
    try std.testing.expect(p.selectionBounds() == null);
    // Back inside, the scroll stops and the selection stays the view's.
    const back = p.pointerSelect(.drag, 1, 6, 1, false);
    try std.testing.expect(back.scroll == null);
    try std.testing.expect(p.pointerSelect(.release, 1, 6, 1, false).selected);
    try expectSelected(p, "third\nfourth\nfifth\nsixth");
    // Past the bottom it asks to scroll down.
    _ = p.pointerSelect(.press, 1, 6, 1, false);
    try std.testing.expect(p.pointerSelect(.drag, 1, 40, 1, false).scroll.? == .down);
    try std.testing.expectEqual(@as(i32, 5), (Pane.PointerAnswer{ .selected = true, .scroll = .down }).bits());
}

test "pointer select: within a pixel of the bottom the drag asks to scroll down, as within a pixel of the top it asks up" {
    const p = try pointerPane(12, 2, "first\r\nsecond\r\nthird\r\nfourth\r\nfifth\r\nsixth");
    defer p.destroy();
    const h: f32 = 2 * 12;
    _ = p.pointerSelect(.press, 4 * 6 + 5, 1 * 12 + 6, 1, false);
    // The top band: on the first row, a pixel from the top scrolls; a pixel and a half does not.
    try std.testing.expect(p.pointerSelect(.drag, 1, 1, 1, false).scroll.? == .up);
    try std.testing.expect(p.pointerSelect(.drag, 1, 1.5, 1, false).scroll == null);
    _ = p.pointerSelect(.drag, 1, 1, 1, false);
    _ = p.pointerSelect(.scroll, 1, 1, 1, false);
    try std.testing.expectEqual(@as(u64, 3), scrollOffset(p));
    // The bottom band is the same: on the last row, inside the pane, a pixel from the bottom scrolls.
    try std.testing.expect(p.pointerSelect(.drag, 1, h - 1.5, 1, false).scroll == null);
    try expectSelected(p, "fifth\nsixth");
    try std.testing.expect(p.pointerSelect(.drag, 1, h - 1, 1, false).scroll.? == .down);
    // Its step moves the view a row down and selects there, and the hold goes on asking.
    const step = p.pointerSelect(.scroll, 1, h - 1, 1, false);
    try std.testing.expectEqual(@as(u64, 4), scrollOffset(p));
    try std.testing.expect(step.selected and step.scroll.? == .down);
    try expectSelected(p, "sixth");
    try std.testing.expect(p.pointerSelect(.release, 1, h - 1, 1, false).selected);
}

test "pointer select: the program switching screens mid-drag ends the drag, and no selection of the old screen shows" {
    const p = try pointerPane(12, 2, "first\r\nsecond\r\nthird\r\nfourth");
    defer p.destroy();
    _ = p.pointerSelect(.press, 5 * 6 + 5, 1 * 12 + 6, 1, false);
    try std.testing.expect(p.pointerSelect(.drag, 1, 6, 1, false).selected);
    try expectSelected(p, "third\nfourth");
    try std.testing.expect(p.pointerSelect(.drag, 1, -20, 1, false).scroll.? == .up);
    // The program enters the alternate screen between two moves of a drag held past the top.
    p.write("\x1b[?1049h\x1b[Halt one\r\nalt two");
    try std.testing.expect(!p.hasSelection());
    try std.testing.expect(!p.pointerSelect(.drag, cellAt(3, 1)[0], cellAt(3, 1)[1], 1, false).selected);
    try std.testing.expect(!p.hasSelection());
    // The edge timer's next step finds the drag over: no row, no more steps asked for.
    const tick = p.pointerSelect(.scroll, 1, -20, 1, false);
    try std.testing.expect(!tick.selected and tick.scroll == null);
    try std.testing.expect(!p.hasSelection());
    try std.testing.expectEqual(Pane.PointerAnswer{}, p.pointerSelect(.drag, cellAt(5, 1)[0], cellAt(5, 1)[1], 1, false));
    try std.testing.expect(!p.pointerSelect(.release, cellAt(5, 1)[0], cellAt(5, 1)[1], 1, false).selected);
    // Back on the main screen, nothing of the drag is selected there either.
    p.write("\x1b[?1049l");
    try std.testing.expect(!p.hasSelection());

    // The other way: a drag on the alternate screen, which the program leaves mid-drag.
    p.write("\x1b[?1049h\x1b[2J\x1b[Halt one\r\nalt two");
    _ = p.pointerSelect(.press, cellAt(0, 0)[0], cellAt(0, 0)[1], 1, false);
    try std.testing.expect(p.pointerSelect(.drag, 2 * 6 + 5, 1 * 12 + 6, 1, false).selected);
    try expectSelected(p, "alt one\nalt");
    p.write("\x1b[?1049l");
    try std.testing.expect(!p.hasSelection());
    try std.testing.expectEqual(Pane.PointerAnswer{}, p.pointerSelect(.drag, 4 * 6 + 5, 1 * 12 + 6, 1, false));
    try std.testing.expect(!p.hasSelection());
    try std.testing.expect(!p.pointerSelect(.release, 4 * 6 + 5, 1 * 12 + 6, 1, false).selected);
    // A new press there selects as ever.
    _ = p.pointerSelect(.press, 5 * 6 + 5, 1 * 12 + 6, 1, false);
    try std.testing.expect(p.pointerSelect(.drag, 1, 6, 1, false).selected);
    try expectSelected(p, "third\nfourth");
    _ = p.pointerSelect(.release, 1, 6, 1, false);
}

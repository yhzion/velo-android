//! Host tests for the pure parts of Core and DataStream, and for the parts that need
//! no server: applying a recorded terminal stream to a pane, and the core's lifecycle.
//! Runs through native/src/tests.zig (`cd native && zig build test`).
//! The `live:` tests need a reachable Rex server and are skipped without VELO_URL. They
//! create and destroy sessions labelled `velo-size-test` or `velo-test-core-*`, and
//! change no other. (A core follows every session: it reads the view of the others.)
const std = @import("std");
const pane = @import("pane");
/// libghostty-vt's C API, to encode a snapshot as the server does.
const vt = @import("c");
const core_mod = @import("Core.zig");
const ds = @import("DataStream.zig");
const model = @import("model.zig");
const protocol = @import("protocol.zig");
const rules = @import("SizeRules.zig");
const ws_mod = @import("../net/WebSocket.zig");
const test_net = @import("../net/test_net.zig");
const endpoint_mod = @import("../net/Endpoint.zig");
const tokens_mod = @import("Tokens.zig");

const testing = std.testing;
const Core = core_mod.Core;

const view_json = @embedFile("testdata/view.json");
const view_floating_json = @embedFile("testdata/view_floating.json");
const stream_bin = @embedFile("testdata/stream.bin");

// Blocks of the recorded views.
const block_a = "block:00000000-0000-7000-a000-000000000005"; // focused
const block_b = "block:00000000-0000-7000-a000-000000000010";
const block_d = "block:00000000-0000-7000-a000-000000000008"; // floating in view_floating

test "keyAction maps Android KeyEvent actions" {
    try testing.expectEqual(@as(?u8, 0), core_mod.keyAction(0)); // ACTION_DOWN
    try testing.expectEqual(@as(?u8, 1), core_mod.keyAction(1)); // ACTION_UP
    try testing.expectEqual(@as(?u8, 2), core_mod.keyAction(2)); // ACTION_MULTIPLE → repeat
    try testing.expectEqual(@as(?u8, null), core_mod.keyAction(3));
    try testing.expectEqual(@as(?u8, null), core_mod.keyAction(255));
}

test "a REJECT for a connection the server still holds is tried again within 4 s, not 15 s" {
    // The server holds this client's connection to the block: a killed process of the app left
    // it, and the server lets go only once it stops answering pings.
    try testing.expectEqual(ds.AfterReject.wait_busy, ds.afterReject(protocol.reject_busy, false));
    // A refused RESUME starts over with a new ticket; any other reason backs off as before.
    try testing.expectEqual(ds.AfterReject.start_over, ds.afterReject(protocol.reject_busy, true));
    try testing.expectEqual(ds.AfterReject.start_over, ds.afterReject(0x01, true));
    for ([_]u8{ 0x01, 0x03, 0x04, 0x05, 0x06, 0x07, 0x99 }) |reason| {
        try testing.expectEqual(ds.AfterReject.back_off, ds.afterReject(reason, false));
    }
    const expected = [_]u32{ 1000, 2000, 4000, 4000, 4000 };
    for (expected, 0..) |ms, attempt| try testing.expectEqual(ms, ds.busyBackoffMs(@intCast(attempt)));
    try testing.expectEqual(@as(u32, 4000), ds.busyBackoffMs(std.math.maxInt(u32)));
}

test "backoff goes from 1 s to 15 s" {
    const expected = [_]u32{ 1000, 2000, 4000, 8000, 15_000, 15_000, 15_000 };
    for (expected, 0..) |ms, attempt| {
        try testing.expectEqual(ms, core_mod.backoffMs(@intCast(attempt)));
    }
    try testing.expectEqual(@as(u32, 15_000), core_mod.backoffMs(31));
    try testing.expectEqual(@as(u32, 15_000), core_mod.backoffMs(32));
    try testing.expectEqual(@as(u32, 15_000), core_mod.backoffMs(std.math.maxInt(u32)));
    // Never decreases.
    var previous: u32 = 0;
    for (0..40) |attempt| {
        const ms = core_mod.backoffMs(@intCast(attempt));
        try testing.expect(ms >= previous);
        previous = ms;
    }
}

test "writeChunkLen never cuts a UTF-8 sequence" {
    try testing.expectEqual(@as(usize, 5), core_mod.writeChunkLen("hello", 8));
    try testing.expectEqual(@as(usize, 5), core_mod.writeChunkLen("hello", 5));
    try testing.expectEqual(@as(usize, 3), core_mod.writeChunkLen("hello", 3));
    // "a한b": 'a', 3 bytes of U+D55C, 'b'.
    const text = "a\xed\x95\x9cb";
    try testing.expectEqual(@as(usize, 1), core_mod.writeChunkLen(text, 1));
    try testing.expectEqual(@as(usize, 1), core_mod.writeChunkLen(text, 2));
    try testing.expectEqual(@as(usize, 1), core_mod.writeChunkLen(text, 3));
    try testing.expectEqual(@as(usize, 4), core_mod.writeChunkLen(text, 4));
    try testing.expectEqual(@as(usize, 5), core_mod.writeChunkLen(text, 5));
    // Bytes that are not UTF-8 still make progress.
    try testing.expectEqual(@as(usize, 2), core_mod.writeChunkLen("\x80\x80\x80\x80", 2));
}

fn parseView(arena: std.mem.Allocator, text: []const u8) !model.View {
    const value = try std.json.parseFromSliceLeaky(std.json.Value, arena, text, .{});
    return model.parseView(arena, value);
}

test "dockAnchor picks the focused tiled block of the block's window" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const view = try parseView(arena.allocator(), view_floating_json);

    // The floating block docks beside the focused tiled block.
    try testing.expectEqualStrings(block_a, core_mod.dockAnchor(&view, block_d).?);
    // A block of no window has no anchor.
    try testing.expectEqual(@as(?model.Id, null), core_mod.dockAnchor(&view, "block:unknown"));
}

test "dockAnchor never returns the block itself" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const view = try parseView(arena.allocator(), view_json);

    // The focused block is tiled: docking it falls back to the first other leaf.
    const anchor = core_mod.dockAnchor(&view, block_a).?;
    try testing.expect(!std.mem.eql(u8, anchor, block_a));
    // Another tiled block docks beside the focused one.
    try testing.expectEqualStrings(block_a, core_mod.dockAnchor(&view, block_b).?);
}

test "dockAnchor falls back to the first tiled block when focus is not tiled" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    var view = try parseView(arena.allocator(), view_floating_json);
    // Focus on the floating block itself.
    view.windows[0].focused = block_d;
    const anchor = core_mod.dockAnchor(&view, block_d).?;
    try testing.expect(!std.mem.eql(u8, anchor, block_d));
    // A window whose only tiled block is the one asked about has no anchor.
    var leaf: model.Layout = .{ .block = block_d };
    view.windows[0].layout = &leaf;
    try testing.expectEqual(@as(?model.Id, null), core_mod.dockAnchor(&view, block_d));
    // Nor has a window without a tiled layout.
    view.windows[0].layout = null;
    try testing.expectEqual(@as(?model.Id, null), core_mod.dockAnchor(&view, block_d));
}

// ------------------------------------------------------------ stream → pane

fn noGlyph(_: *anyopaque, _: []const u8, _: bool, _: bool, _: u32, _: u32, _: u32) ?pane.GlyphBitmap {
    return null;
}

var glyph_ctx: u8 = 0;
const no_glyphs: pane.GlyphSource = .{ .ctx = &glyph_ctx, .rasterize = noGlyph };

/// Channel nonce of the Rex messages in stream.bin.
fn fixtureNonce() !u64 {
    const intro = "\x1b_rex1;";
    const start = (std.mem.find(u8, stream_bin, intro) orelse return error.NoRexMessage) + intro.len;
    const end = std.mem.findScalarPos(u8, stream_bin, start, ';') orelse return error.NoRexMessage;
    return std.fmt.parseUnsigned(u64, stream_bin[start..end], 10);
}

fn expectFixtureScreen(p: *pane.Pane) !void {
    const text = try p.copyText(testing.allocator);
    defer testing.allocator.free(text);
    try testing.expect(std.mem.find(u8, text, "corelane stream fixture") != null);
    try testing.expect(std.mem.find(u8, text, "after-foreign-apc") != null);
    try testing.expect(std.mem.find(u8, text, "tail line") != null);
    // Rex's own message never reaches the terminal as text.
    try testing.expect(std.mem.find(u8, text, "rex1") == null);
    var buf: [64]u8 = undefined;
    try testing.expectEqualStrings("corelane-title", p.title(&buf).?);
}

test "Consumer restores the snapshot and applies the stream, in any chunking" {
    const nonce = try fixtureNonce();
    for ([_]usize{ stream_bin.len, 1, 7, 64, 1000 }) |chunk| {
        const p = try pane.Pane.create(testing.allocator, no_glyphs);
        defer p.destroy();
        var consumer: ds.Consumer = .init(testing.allocator, p);
        defer consumer.deinit();
        consumer.begin(nonce);

        var offset: usize = 0;
        var restored_at: ?usize = null;
        while (offset < stream_bin.len) {
            const end = @min(offset + chunk, stream_bin.len);
            try consumer.feed(stream_bin[offset..end]);
            offset = end;
            if (restored_at == null and consumer.restored) restored_at = offset;
        }

        try testing.expect(consumer.restored);
        // The decoder gets the snapshot once, when its last record is in, even when record
        // headers are cut between chunks (#352).
        try testing.expectEqual(@as(u32, 1), consumer.restore_tries);
        // Every stream byte counts for RESUME, the snapshot included.
        try testing.expectEqual(@as(u64, stream_bin.len), consumer.consumed);
        // The snapshot buffer is released once it is in the pane.
        try testing.expectEqual(@as(usize, 0), consumer.snapshot.items.len);
        // The snapshot is complete before the first Rex message.
        const first_message = std.mem.find(u8, stream_bin, "\x1b_rex1;").?;
        try testing.expect(restored_at.? <= first_message + chunk);
        try expectFixtureScreen(p);
    }
}

/// A snapshot of a terminal with `lines` lines of output, most of them scrollback, encoded
/// as the server encodes one. The caller frees it.
fn bigSnapshot(lines: usize) ![]u8 {
    return markedSnapshot(lines, "scrollback");
}

/// `bigSnapshot` with `word` in place of "scrollback" in every line.
fn markedSnapshot(lines: usize, word: []const u8) ![]u8 {
    var term: vt.GhosttyTerminal = null;
    if (vt.ghostty_terminal_new(null, &term, 80, 24) != vt.GHOSTTY_SUCCESS) return error.OutOfMemory;
    defer vt.ghostty_terminal_free(term);
    // Don't let Ghostty's default one-page scrollback budget evict the start of the fixture.
    const max_bytes: usize = 8 * 1024 * 1024;
    try testing.expectEqual(vt.GHOSTTY_SUCCESS, vt.ghostty_terminal_set(term, vt.GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_BYTES, &max_bytes));
    var buf: [96]u8 = undefined;
    for (0..lines) |i| {
        const line = try std.fmt.bufPrint(&buf, "{d:0>6} \x1b[3{d}m{s} line\x1b[0m of the snapshot test\r\n", .{ i, i % 7, word });
        vt.ghostty_terminal_vt_write(term, line.ptr, line.len);
    }
    var len: usize = 0;
    _ = vt.ghostty_snapshot_encode_buf(term, null, 0, &len);
    const out = try testing.allocator.alloc(u8, len);
    errdefer testing.allocator.free(out);
    if (vt.ghostty_snapshot_encode_buf(term, out.ptr, out.len, &len) != vt.GHOSTTY_SUCCESS) return error.Encode;
    return out[0..len];
}

/// Locate the two phases in a real encoded fixture; this is not used to decode the test result.
fn snapshotReadyEnd(bytes: []const u8) !usize {
    var f: ds.Framing = .{};
    try testing.expect(try f.complete(bytes, bytes.len));
    try testing.expect(f.ready_end > 0 and f.ready_end < bytes.len);
    return f.ready_end;
}

test "READY cursor framing is not wheel input and FINISH respects a user pan" {
    const snapshot = try bigSnapshot(48); // cursor is on the last of 24 rows
    defer testing.allocator.free(snapshot);
    const end = try snapshotReadyEnd(snapshot);
    const p = try pane.Pane.create(testing.allocator, no_glyphs);
    defer p.destroy();
    var c: ds.Consumer = .init(testing.allocator, p);
    defer c.deinit();
    c.begin(1);
    const h = p.cellSizeLocked().h;
    p.surface_h = 4 * h;
    p.surface_w = 200;
    try c.feed(snapshot[0..end]);
    p.write("\x1b[?1000h"); // a stray vertical delta would become wheel input
    try testing.expect(p.pan(-10, 0, 0, 0) == null);
    try testing.expectEqual(@as(f32, 10), p.pan_x);
    const framed: f32 = @floatFromInt(20 * h);
    try testing.expectEqual(framed, p.pan_y);
    const dy: f32 = @floatFromInt(2 * h);
    try testing.expect(p.pan(0, dy, 0, 0) == null);
    try c.feed(snapshot[end..]);
    p.clampPanLocked();
    try testing.expectEqual(framed - dy, p.pan_y);
}

test "pending READY cursor survives FINISH before layout but not a new HELLO" {
    const snapshot = try bigSnapshot(48);
    defer testing.allocator.free(snapshot);
    const end = try snapshotReadyEnd(snapshot);
    for ([_]bool{ false, true }) |new_stream| {
        const p = try pane.Pane.create(testing.allocator, no_glyphs);
        defer p.destroy();
        var c: ds.Consumer = .init(testing.allocator, p);
        defer c.deinit();
        c.begin(1);
        try c.feed(snapshot[0..end]);
        if (new_stream) c.begin(2);
        try c.feed(if (new_stream) snapshot else snapshot[end..]);
        const h = p.cellSizeLocked().h;
        p.surface_h = 4 * h;
        p.clampPanLocked();
        const expected: f32 = if (new_stream) 0 else @floatFromInt(20 * h);
        try testing.expectEqual(expected, p.pan_y);
    }
}

test "Consumer shows the current screen once at READY and keeps the whole history and live suffix at FINISH" {
    const snapshot = try markedSnapshot(600, "numbered");
    defer testing.allocator.free(snapshot);
    const end = try snapshotReadyEnd(snapshot);
    const p = try pane.Pane.create(testing.allocator, no_glyphs);
    defer p.destroy();
    var c: ds.Consumer = .init(testing.allocator, p);
    defer c.deinit();
    c.begin(1);
    const before = p.generation();
    // The last byte of READY is in a different WebSocket message. A partial record
    // changes nothing; when it completes, only the validated screen becomes visible.
    try c.feed(snapshot[0 .. end - 1]);
    try testing.expectEqual(before, p.generation());
    try c.feed(snapshot[end - 1 .. end]);
    const shown = p.generation();
    try testing.expect(shown > before);
    try testing.expect(!c.restored);
    try testing.expectEqual(@as(u64, end), c.consumed);
    const early = try p.copyText(testing.allocator);
    defer testing.allocator.free(early);
    try testing.expect(std.mem.find(u8, early, "000599 numbered line") != null);
    try testing.expect(std.mem.find(u8, early, "000000 numbered line") == null);

    // A RESUME continues exactly here without begin(). History arriving before FINISH
    // is buffered, never replayed into the screen and never mistaken for live output.
    var pos = end;
    while (pos < snapshot.len - 1) {
        const next = @min(pos + 512, snapshot.len - 1);
        try c.feed(snapshot[pos..next]);
        pos = next;
    }
    try testing.expectEqual(shown, p.generation());
    try testing.expect(!c.restored);
    const live = "live-after-finish\r\n";
    const last = try std.mem.concat(testing.allocator, u8, &.{ snapshot[pos..], live });
    defer testing.allocator.free(last);
    try c.feed(last);
    try testing.expect(c.restored);
    try testing.expectEqual(@as(u64, snapshot.len + live.len), c.consumed);
    const full = try p.copyText(testing.allocator);
    defer testing.allocator.free(full);
    try testing.expect(std.mem.find(u8, full, "000000 numbered line") != null);
    try testing.expectEqual(@as(usize, 600), std.mem.count(u8, full, "numbered line"));
    try testing.expectEqual(@as(usize, 1), std.mem.count(u8, full, "live-after-finish"));
}

test "Consumer skips early decoding if FINISH is in the same message as READY" {
    const snapshot = try markedSnapshot(200, "same-feed");
    defer testing.allocator.free(snapshot);
    const p = try pane.Pane.create(testing.allocator, no_glyphs);
    defer p.destroy();
    var c: ds.Consumer = .init(testing.allocator, p);
    defer c.deinit();
    c.begin(1);
    const before = p.generation();
    try c.feed(snapshot);
    try testing.expect(c.restored);
    // No redundant screen replacement to wake the renderer before the full one.
    try testing.expectEqual(before + 1, p.generation());
}

test "Consumer never publishes an early screen with a bad checksum" {
    const snapshot = try markedSnapshot(200, "bad-prefix");
    defer testing.allocator.free(snapshot);
    const end = try snapshotReadyEnd(snapshot);
    snapshot[end - 1] ^= 0xff; // Final CRC byte of the empty READY marker.
    const p = try pane.Pane.create(testing.allocator, no_glyphs);
    defer p.destroy();
    var c: ds.Consumer = .init(testing.allocator, p);
    defer c.deinit();
    c.begin(1);
    const before = p.generation();
    try testing.expectError(error.InvalidSnapshot, c.feed(snapshot[0..end]));
    try testing.expectEqual(before, p.generation());
    try testing.expect(!c.restored);
    try testing.expectEqual(@as(u32, 0), c.restore_tries);
}

test "Consumer decodes a large snapshot once, however many chunks it comes in (#352)" {
    const lines = 600;
    const snapshot = try bigSnapshot(lines);
    defer testing.allocator.free(snapshot);
    const chunk = 1024;
    // It really comes in many pieces (the snapshot's pages make it some 100 KB).
    try testing.expect(snapshot.len / chunk >= 40);
    const p = try pane.Pane.create(testing.allocator, no_glyphs);
    defer p.destroy();
    var consumer: ds.Consumer = .init(testing.allocator, p);
    defer consumer.deinit();
    consumer.begin(1);
    var offset: usize = 0;
    while (offset < snapshot.len) {
        const end = @min(offset + chunk, snapshot.len);
        try consumer.feed(snapshot[offset..end]);
        offset = end;
    }
    try testing.expect(consumer.restored);
    // Each try decodes the buffer from its start: one per chunk grows with the square of its length.
    try testing.expectEqual(@as(u32, 1), consumer.restore_tries);
    const text = try p.copyText(testing.allocator);
    defer testing.allocator.free(text);
    var last: [32]u8 = undefined;
    try testing.expect(std.mem.find(u8, text, try std.fmt.bufPrint(&last, "{d:0>6} scrollback line", .{lines - 1})) != null);
}

test "Consumer ends a snapshot whose record claims more than the limit, before buffering it (#352)" {
    const p = try pane.Pane.create(testing.allocator, no_glyphs);
    defer p.destroy();
    var consumer: ds.Consumer = .init(testing.allocator, p);
    defer consumer.deinit();
    consumer.begin(1);
    // A broken length: the record would end some 4 GB in.
    const envelope = "GHOSTSNP\x01\x00";
    const header = "\x01\x00" ++ "\xf0\xff\xff\xff" ++ "crc!";
    try testing.expectError(error.SnapshotTooLarge, consumer.feed(envelope ++ header ++ "payload"));
    try testing.expectEqual(@as(u32, 0), consumer.restore_tries);
}

test "Consumer refuses a damaged FINISH even after showing a valid READY" {
    const snapshot = try markedSnapshot(300, "damaged");
    defer testing.allocator.free(snapshot);
    // FINISH is an empty record; damage its CRC, not its framing.
    snapshot[snapshot.len - 1] ^= 0xff;
    const p = try pane.Pane.create(testing.allocator, no_glyphs);
    defer p.destroy();
    var consumer: ds.Consumer = .init(testing.allocator, p);
    defer consumer.deinit();
    consumer.begin(1);
    var result: anyerror!void = {};
    var offset: usize = 0;
    while (offset < snapshot.len) : (offset = @min(offset + 1024, snapshot.len)) {
        result = consumer.feed(snapshot[offset..@min(offset + 1024, snapshot.len)]);
        result catch break;
    }
    // With FINISH in, a decoder that wants more has met a broken record: the stream starts over.
    try testing.expectError(error.InvalidSnapshot, result);
    try testing.expect(!consumer.restored);
    try testing.expectEqual(@as(u32, 1), consumer.restore_tries);
}

test "Consumer drops a half-received snapshot when a new stream begins (#352)" {
    const first = try markedSnapshot(300, "first");
    defer testing.allocator.free(first);
    const second = try markedSnapshot(300, "second");
    defer testing.allocator.free(second);
    const p = try pane.Pane.create(testing.allocator, no_glyphs);
    defer p.destroy();
    var consumer: ds.Consumer = .init(testing.allocator, p);
    defer consumer.deinit();

    consumer.begin(1);
    try consumer.feed(first[0..try snapshotReadyEnd(first)]);
    const shownFirst = try p.copyText(testing.allocator);
    defer testing.allocator.free(shownFirst);
    try testing.expect(std.mem.find(u8, shownFirst, "000299 first line") != null);
    try testing.expect(!consumer.restored);
    // The connection dropped and could not be resumed: a new ticket, a new HELLO.
    consumer.begin(2);
    try testing.expectEqual(@as(usize, 0), consumer.snapshot.capacity);
    const secondReady = try snapshotReadyEnd(second);
    try consumer.feed(second[0..secondReady]);
    const shownSecond = try p.copyText(testing.allocator);
    defer testing.allocator.free(shownSecond);
    try testing.expect(std.mem.find(u8, shownSecond, "000299 second line") != null);
    try testing.expect(std.mem.find(u8, shownSecond, "first line") == null);
    try testing.expect(!consumer.restored);
    var offset = secondReady;
    while (offset < second.len) {
        const end = @min(offset + 1024, second.len);
        try consumer.feed(second[offset..end]);
        offset = end;
    }
    try testing.expect(consumer.restored);
    try testing.expectEqual(@as(u32, 1), consumer.restore_tries);
    const text = try p.copyText(testing.allocator);
    defer testing.allocator.free(text);
    try testing.expect(std.mem.find(u8, text, "second line") != null);
    try testing.expect(std.mem.find(u8, text, "first line") == null);
}

test "Framing leaves a snapshot it does not know to the decoder" {
    var framing: ds.Framing = .{};
    // Not yet ten bytes: no envelope to judge.
    try testing.expect(!try framing.complete("GHOSTSN", 1 << 20));
    // Version 2 is not known here: every call says "try the decoder".
    try testing.expect(try framing.complete("GHOSTSNP\x02\x00", 1 << 20));
    try testing.expect(try framing.complete("GHOSTSNP\x02\x00more", 1 << 20));
    try testing.expectEqual(@as(usize, 0), framing.ready_end);

    // Version 1: a record that is not FINISH, then FINISH with its payload split.
    var v1: ds.Framing = .{};
    const envelope = "GHOSTSNP\x01\x00";
    const terminal = "\x01\x00" ++ "\x03\x00\x00\x00" ++ "crc!" ++ "abc";
    const finish = "\x06\x00" ++ "\x02\x00\x00\x00" ++ "crc!" ++ "xy";
    const whole = envelope ++ terminal ++ finish;
    try testing.expect(!try v1.complete(envelope ++ terminal, 1 << 20));
    try testing.expect(!try v1.complete(whole[0 .. whole.len - 1], 1 << 20));
    try testing.expect(try v1.complete(whole, 1 << 20));
    try testing.expectEqual(@as(usize, 0), v1.ready_end);
    // The same records against a limit they exceed.
    var small: ds.Framing = .{};
    try testing.expectError(error.SnapshotTooLarge, small.complete(whole, whole.len - 1));
    // Headers cut between calls: nothing is read until all ten bytes of one are in.
    var split: ds.Framing = .{};
    try testing.expect(!try split.complete(whole[0 .. envelope.len + 4], 1 << 20));
    try testing.expect(!try split.complete(whole[0 .. envelope.len + terminal.len + 3], 1 << 20));
    try testing.expect(try split.complete(whole, 1 << 20));
}

test "Consumer.begin starts over with a new snapshot" {
    const nonce = try fixtureNonce();
    const p = try pane.Pane.create(testing.allocator, no_glyphs);
    defer p.destroy();
    var consumer: ds.Consumer = .init(testing.allocator, p);
    defer consumer.deinit();

    // Feeding before a stream began is refused and counts nothing.
    try testing.expectError(error.StreamNotStarted, consumer.feed("x"));
    try testing.expectEqual(@as(u64, 0), consumer.consumed);

    consumer.begin(nonce);
    try consumer.feed(stream_bin);
    try consumer.feed("extra line\r\n");
    try testing.expectEqual(@as(u64, stream_bin.len + 12), consumer.consumed);

    // A new stream (new ticket + HELLO) sends a fresh snapshot.
    consumer.begin(nonce);
    try testing.expect(!consumer.restored);
    try testing.expectEqual(@as(u64, 0), consumer.consumed);
    try consumer.feed(stream_bin[0..100]);
    try testing.expect(!consumer.restored);
    try consumer.feed(stream_bin[100..]);
    try testing.expect(consumer.restored);
    try testing.expectEqual(@as(u64, stream_bin.len), consumer.consumed);

    const text = try p.copyText(testing.allocator);
    defer testing.allocator.free(text);
    try testing.expect(std.mem.find(u8, text, "corelane stream fixture") != null);
    try testing.expect(std.mem.find(u8, text, "extra line") == null);
}

test "Consumer passes Rex messages with another nonce to the terminal" {
    const p = try pane.Pane.create(testing.allocator, no_glyphs);
    defer p.destroy();
    var consumer: ds.Consumer = .init(testing.allocator, p);
    defer consumer.deinit();
    // With a nonce the fixture does not use, its resize is program output: an APC the
    // terminal ignores. The stream still applies.
    consumer.begin((try fixtureNonce()) +% 1);
    try consumer.feed(stream_bin);
    try testing.expect(consumer.restored);
    const text = try p.copyText(testing.allocator);
    defer testing.allocator.free(text);
    try testing.expect(std.mem.find(u8, text, "corelane stream fixture") != null);
}

// ------------------------------------------------------------ core lifecycle

const Recorder = struct {
    lock: pane.Lock = .{},
    states: std.ArrayList([]u8) = .empty,
    wire_states: bool = false,
    last_gen: u64 = 0,
    last_full: bool = false,
    errors: std.ArrayList([]u8) = .empty,
    /// The message of each error, in the order of `errors`.
    messages: std.ArrayList([]u8) = .empty,
    /// The fix of each error ("" for none), in the order of `errors`.
    fixes: std.ArrayList([]u8) = .empty,
    tokens: usize = 0,
    /// Each token with the address that issued it, as `onReconnectToken` reported it.
    token_notes: std.ArrayList(struct { address: []u8, token: []u8 }) = .empty,
    reports: std.ArrayList([]u8) = .empty,
    writes: std.ArrayList(struct { tag: []u8, result: Core.PaneWriteResult, has_message: bool }) = .empty,
    screens: std.ArrayList(struct { tag: []u8, text: []u8 }) = .empty,
    /// Each session, or tab of one, the core told it made (`Host.onCreated`), in order: the session's id, the tab's ("" for a session), and the number the intent was sent with (-1 when it had none).
    created: std.ArrayList(struct { session: []u8, window: []u8, tag: i64 }) = .empty,

    fn deinit(self: *Recorder) void {
        const gpa = testing.allocator;
        for (self.screens.items) |s| {
            gpa.free(s.tag);
            gpa.free(s.text);
        }
        self.screens.deinit(gpa);
        for (self.created.items) |c| {
            gpa.free(c.session);
            gpa.free(c.window);
        }
        self.created.deinit(gpa);
        for (self.states.items) |s| gpa.free(s);
        for (self.errors.items) |s| gpa.free(s);
        for (self.messages.items) |s| gpa.free(s);
        for (self.fixes.items) |s| gpa.free(s);
        for (self.reports.items) |r| gpa.free(r);
        for (self.writes.items) |w| gpa.free(w.tag);
        self.writes.deinit(gpa);
        self.reports.deinit(gpa);
        self.states.deinit(gpa);
        self.errors.deinit(gpa);
        self.messages.deinit(gpa);
        self.fixes.deinit(gpa);
        for (self.token_notes.items) |note| {
            gpa.free(note.address);
            gpa.free(note.token);
        }
        self.token_notes.deinit(gpa);
    }

    fn host(self: *Recorder) core_mod.Host {
        return .{ .ctx = self, .onState = onState, .onPaneReport = onPaneReport, .onPaneWrite = onPaneWrite, .onPaneScreen = onPaneScreen, .onCreated = onCreated, .onReconnectToken = onToken, .onError = onError, .glyphs = no_glyphs };
    }

    fn onPaneScreen(ctx: *anyopaque, tag: []const u8, text: []const u8) void {
        const self: *Recorder = @ptrCast(@alignCast(ctx));
        self.lock.lock();
        defer self.lock.unlock();
        const gpa = testing.allocator;
        const tag_copy = gpa.dupe(u8, tag) catch @panic("out of memory");
        const text_copy = gpa.dupe(u8, text) catch @panic("out of memory");
        self.screens.append(gpa, .{ .tag = tag_copy, .text = text_copy }) catch @panic("out of memory");
    }

    /// Consume the one answer for this `paneScreen`.
    fn expectPaneScreen(self: *Recorder, tag: []const u8, text: []const u8) !void {
        try testing.expectEqual(1, self.screens.items.len);
        const s = self.screens.pop().?;
        defer testing.allocator.free(s.tag);
        defer testing.allocator.free(s.text);
        try testing.expectEqualStrings(tag, s.tag);
        try testing.expectEqualStrings(text, s.text);
    }

    fn onCreated(ctx: *anyopaque, session: []const u8, window: []const u8, tag: ?i64) void {
        const self: *Recorder = @ptrCast(@alignCast(ctx));
        self.lock.lock();
        defer self.lock.unlock();
        const gpa = testing.allocator;
        const session_copy = gpa.dupe(u8, session) catch @panic("out of memory");
        const window_copy = gpa.dupe(u8, window) catch @panic("out of memory");
        self.created.append(gpa, .{ .session = session_copy, .window = window_copy, .tag = tag orelse -1 }) catch @panic("out of memory");
    }

    /// Consume the one tab, or session, the core told it made, and the number it was asked with.
    fn expectCreated(self: *Recorder, session: []const u8, window: []const u8, tag: i64) !void {
        try testing.expectEqual(1, self.created.items.len);
        const c = self.created.pop().?;
        defer testing.allocator.free(c.session);
        defer testing.allocator.free(c.window);
        try testing.expectEqualStrings(session, c.session);
        try testing.expectEqualStrings(window, c.window);
        try testing.expectEqual(tag, c.tag);
    }

    fn onState(ctx: *anyopaque, gen: u64, snapshot: []const u8, patch: ?[]const u8) void {
        const self: *Recorder = @ptrCast(@alignCast(ctx));
        self.lock.lock();
        defer self.lock.unlock();
        self.last_gen = gen;
        self.last_full = patch == null;
        const text = if (self.wire_states) patch orelse snapshot else snapshot;
        const copy = testing.allocator.dupe(u8, text) catch return;
        self.states.append(testing.allocator, copy) catch testing.allocator.free(copy);
    }

    fn onPaneReport(ctx: *anyopaque, text: []const u8) void {
        const self: *Recorder = @ptrCast(@alignCast(ctx));
        const copy = testing.allocator.dupe(u8, text) catch return;
        self.reports.append(testing.allocator, copy) catch testing.allocator.free(copy);
    }

    fn onPaneWrite(ctx: *anyopaque, tag: []const u8, result: Core.PaneWriteResult, message: []const u8) void {
        const self: *Recorder = @ptrCast(@alignCast(ctx));
        self.lock.lock();
        defer self.lock.unlock();
        const copy = testing.allocator.dupe(u8, tag) catch @panic("out of memory");
        self.writes.append(testing.allocator, .{ .tag = copy, .result = result, .has_message = message.len != 0 }) catch @panic("out of memory");
    }

    // Consume the one completion for this command. A prior answer with the same tag cannot satisfy it.
    fn expectPaneWrite(self: *Recorder, tag: []const u8, result: Core.PaneWriteResult) !void {
        try testing.expectEqual(0, self.reports.items.len);
        try testing.expectEqual(1, self.writes.items.len);
        const w = self.writes.pop().?;
        defer testing.allocator.free(w.tag);
        try testing.expectEqualStrings(tag, w.tag);
        try testing.expectEqual(result, w.result);
        try testing.expectEqual(result != .sent, w.has_message);
    }

    fn onToken(ctx: *anyopaque, address: []const u8, token: []const u8) void {
        const self: *Recorder = @ptrCast(@alignCast(ctx));
        self.lock.lock();
        defer self.lock.unlock();
        self.tokens += 1;
        const gpa = testing.allocator;
        const copy = gpa.dupe(u8, address) catch @panic("out of memory");
        const text = gpa.dupe(u8, token) catch @panic("out of memory");
        self.token_notes.append(gpa, .{ .address = copy, .token = text }) catch @panic("out of memory");
    }

    fn onError(ctx: *anyopaque, code: []const u8, message: []const u8, fix: []const u8) void {
        const self: *Recorder = @ptrCast(@alignCast(ctx));
        self.lock.lock();
        defer self.lock.unlock();
        const gpa = testing.allocator;
        const code_copy = gpa.dupe(u8, code) catch @panic("out of memory");
        const message_copy = gpa.dupe(u8, message) catch @panic("out of memory");
        const fix_copy = gpa.dupe(u8, fix) catch @panic("out of memory");
        self.errors.append(gpa, code_copy) catch @panic("out of memory");
        self.messages.append(gpa, message_copy) catch @panic("out of memory");
        self.fixes.append(gpa, fix_copy) catch @panic("out of memory");
    }

    /// Wait up to `ms` for at least `n` errors.
    fn waitErrors(self: *Recorder, n: usize, ms: u32) !void {
        var waited: u32 = 0;
        while (true) : (waited += 10) {
            self.lock.lock();
            const have = self.errors.items.len;
            self.lock.unlock();
            if (have >= n) return;
            if (waited >= ms) return error.Timeout;
            try std.Io.sleep(testing.io, .fromMilliseconds(10), .awake);
        }
    }

    fn errorCount(self: *Recorder) usize {
        self.lock.lock();
        defer self.lock.unlock();
        return self.errors.items.len;
    }

    /// Whether any published state had `"status":"STATUS"`.
    fn sawStatus(self: *Recorder, comptime status: []const u8) bool {
        self.lock.lock();
        defer self.lock.unlock();
        for (self.states.items) |state| {
            if (std.mem.find(u8, state, "\"status\":\"" ++ status ++ "\"") != null) return true;
        }
        return false;
    }

    /// Code, message and fix of error `i`, copied into `arena`.
    fn errorAt(self: *Recorder, arena: std.mem.Allocator, i: usize) !struct { code: []const u8, message: []const u8, fix: []const u8 } {
        self.lock.lock();
        defer self.lock.unlock();
        if (i >= self.errors.items.len) return error.NoError;
        return .{
            .code = try arena.dupe(u8, self.errors.items[i]),
            .message = try arena.dupe(u8, self.messages.items[i]),
            .fix = try arena.dupe(u8, self.fixes.items[i]),
        };
    }

    fn lastValue(self: *Recorder, arena: std.mem.Allocator, name: []const u8) !std.json.Value {
        self.lock.lock();
        defer self.lock.unlock();
        if (self.states.items.len == 0) return error.NoState;
        const text = self.states.items[self.states.items.len - 1];
        const value = try std.json.parseFromSliceLeaky(std.json.Value, arena, text, .{ .allocate = .alloc_always });
        return model.get(value, name) orelse error.NoField;
    }

    fn lastString(self: *Recorder, arena: std.mem.Allocator, name: []const u8) ![]const u8 {
        return model.str(try self.lastValue(arena, name)) orelse error.NoField;
    }

    fn lastStatus(self: *Recorder, arena: std.mem.Allocator) ![]const u8 {
        return self.lastString(arena, "status");
    }
};

test "Core: a change of status does not resend the pane catalog" {
    var recorder: Recorder = .{ .wire_states = true };
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    var gate: Gate = .{};
    const core = try Core.create(testing.allocator, recorder.host(), gate.net(), 1);
    defer core.destroy();
    defer gate.set(false);
    core.connect("ftp://not-a-server", null);
    try testing.expect(recorder.last_full);
    try testing.expectEqual(@as(u64, 1), recorder.last_gen);
    _ = try recorder.lastValue(arena.allocator(), "sessions");
    core.connect("https://rex.example.ts.net", null);
    try testing.expectEqualStrings("connecting", try recorder.lastStatus(arena.allocator()));
    try testing.expectError(error.NoField, recorder.lastValue(arena.allocator(), "sessions"));
    try testing.expect(!recorder.last_full);
    try testing.expectEqual(@as(u64, 2), recorder.last_gen);
    core.connect("https://rex.example.ts.net", null); // unchanged: no new generation
    try testing.expectEqual(@as(u64, 2), recorder.last_gen);
    core.requestState();
    try testing.expect(recorder.last_full);
    try testing.expectEqual(@as(u64, 3), recorder.last_gen);
    _ = try recorder.lastValue(arena.allocator(), "sessions");
}

test "Core: create and destroy without a connection" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 2.5);
    // Calls for blocks and sessions the core does not know are no-ops.
    core.key("block:none", 66, 0, 0, 0);
    core.paneScale("block:none", 2, false);
    core.panePan("block:none", 4, -3, 8, 9);
    core.panePointerScroll("block:none", -3, 8, 9);
    core.paneSurface("block:none", null, 0, 0);
    try testing.expectError(error.UnknownBlock, core.paneCopy(testing.allocator, "block:none"));
    try testing.expect(!core.paneReady("block:none"));
    core.destroy();
    // Nothing changed, so nothing was published.
    try testing.expectEqual(@as(usize, 0), recorder.states.items.len);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a locator the core does not connect to is an error state" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();

    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    core.connect("ftp://rex.example.ts.net:8080", null);
    // connect publishes on the calling thread.
    try testing.expectEqualStrings("error", try recorder.lastStatus(arena.allocator()));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try testing.expectEqualStrings("bad_url", recorder.errors.items[0]);

    core.destroy();
    try testing.expectEqual(@as(usize, 0), recorder.tokens);
}

test "Core: connect accepts every desktop locator" {
    var scratch: test_net.ScratchDir = .{};
    try scratch.init();
    defer scratch.deinit();
    var text: [96]u8 = undefined;
    // A socket path of this test only: nothing can answer on it.
    const socket_path = try std.fmt.bufPrint(&text, "{s}/rex.sock", .{scratch.path()});

    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    var gate: Gate = .{};
    const core = try Core.create(testing.allocator, recorder.host(), gate.net(), 1);
    defer core.destroy();
    // Before `destroy`, which waits for a connect in progress.
    defer gate.set(false);

    const accepted = [_][]const u8{
        "http://127.0.0.1:7890",
        "https://rex.fixture.example",
        "rex.example.ts.net:8443",
        socket_path,
        "  HTTPS://Rex.Example.ts.net:8443/ ",
        "ssh://me@h",
    };
    for (accepted, 0..) |locator, i| {
        core.connect(locator, null);
        try testing.expectEqualStrings("connecting", try recorder.lastStatus(arena.allocator()));
        // The locator as given, trimmed.
        try testing.expectEqualStrings(std.mem.trim(u8, locator, " "), try recorder.lastString(arena.allocator(), "server"));
        // No connection is ever made. The first locator (plain TCP: no CA bundle to load
        // first) takes the control thread into the closed gate before the next connect,
        // and the gate is its only way back, so it never takes up the later ones.
        if (i == 0) try gate.waitEntered(1, 5000);
    }
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);

    core.connect("ftp://h", null);
    try testing.expectEqualStrings("error", try recorder.lastStatus(arena.allocator()));
    const ftp = try recorder.errorAt(arena.allocator(), 0);
    try testing.expectEqualStrings("bad_url", ftp.code);
    try testing.expectEqualStrings("Velo doesn't support ftp:// server addresses.", ftp.message);
}

test "Core: a refused locator explains why it was refused" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();

    const cases = [_]struct { locator: []const u8, code: []const u8, message: []const u8 }{
        .{ .locator = "", .code = "bad_url", .message = "Enter a server address." },
        .{ .locator = " \t\n", .code = "bad_url", .message = "Enter a server address." },
        .{ .locator = "https://rex example.ts.net", .code = "bad_url", .message = "Use spaces only in Unix socket paths, not in server URLs." },
        .{ .locator = "https://me:pw@rex.example.ts.net", .code = "bad_url", .message = "Remove the password from the server address." },
        // A password is refused as such, even in an ssh locator.
        .{ .locator = "ssh://me:pw@h", .code = "bad_url", .message = "Remove the password from the server address." },
        .{ .locator = "https://:8443", .code = "bad_url", .message = "Enter the hostname or IP address of the server." },
        .{ .locator = "unix://tmp/rex.sock", .code = "bad_url", .message = "Use a full Unix socket path starting with /, for example /tmp/rex.sock." },
        .{ .locator = "FTP://h", .code = "bad_url", .message = "Velo doesn't support ftp:// server addresses." },
        .{ .locator = "wss://rex.example.ts.net", .code = "bad_url", .message = "Velo doesn't support wss:// server addresses." },
        .{ .locator = "https://rex.example.ts.net:0", .code = "bad_url", .message = "Check the format of the server address." },
        .{ .locator = "https://user@rex.example.ts.net", .code = "bad_url", .message = "Check the format of the server address." },
        .{ .locator = "ssh://h", .code = "no_user", .message = "Missing SSH username in ssh://h. For example: ssh://user@h." },
        // An ssh locator without a host lacks the host first.
        .{ .locator = "ssh://", .code = "bad_url", .message = "Enter the hostname or IP address of the server." },
        .{ .locator = "ssh://:2222", .code = "bad_url", .message = "Enter the hostname or IP address of the server." },
        // Nor is a user suggested for a host or port that is no good.
        .{ .locator = "ssh://bad!host", .code = "bad_url", .message = "Check the format of the server address." },
        .{ .locator = "ssh://[", .code = "bad_url", .message = "Check the format of the server address." },
        .{ .locator = "ssh://h:99999", .code = "bad_url", .message = "Check the format of the server address." },
    };
    for (cases, 0..) |case, i| {
        core.connect(case.locator, null);
        try testing.expectEqualStrings("error", try recorder.lastStatus(arena.allocator()));
        const got = try recorder.errorAt(arena.allocator(), i);
        testing.expectEqualStrings(case.code, got.code) catch |err| {
            std.debug.print("locator '{s}'\n", .{case.locator});
            return err;
        };
        testing.expectEqualStrings(case.message, got.message) catch |err| {
            std.debug.print("locator '{s}'\n", .{case.locator});
            return err;
        };
        // A refusal has no command to copy.
        try testing.expectEqualStrings("", got.fix);
    }
}

/// Stands in for the app's SSH pool. `hold`: every dial waits for `release` first.
const SshFake = struct {
    lock: pane.Lock = .{},
    hold: bool = false,
    released: bool = false,
    problem: ?struct { code: []const u8, sentence: []const u8, fix: []const u8 } = null,
    /// What a dial does after the hold:
    /// - `fail`: fails, explained by `problem` when there is one.
    /// - `hang_up`: fills `problem` all the same, then hands out a socket whose far end
    ///   is closed (the dial worked, the upgrade fails).
    /// - `serve_first`: the first dial hands out a socket to `serveOneConnection`; the
    ///   later ones fail as `fail` does.
    mode: enum { fail, hang_up, serve_first } = .fail,
    /// The `serveOneConnection` thread of `serve_first`; joined by `finish`.
    server: ?std.Thread = null,
    /// Calls of `dial` so far, including those held.
    entered: usize = 0,
    /// The locator of the last dial.
    locator: [64]u8 = undefined,
    locator_len: usize = 0,

    fn net(self: *SshFake) core_mod.Net {
        return .{ .ssh = .{ .ctx = self, .dial = dial } };
    }

    fn dial(ctx: ?*anyopaque, locator: []const u8, problem: *core_mod.SshProblem) anyerror!std.posix.fd_t {
        const self: *SshFake = @ptrCast(@alignCast(ctx.?));
        self.lock.lock();
        defer self.lock.unlock();
        self.entered += 1;
        @memcpy(self.locator[0..locator.len], locator);
        self.locator_len = locator.len;
        while (self.hold and !self.released) self.lock.wait();
        if (self.mode == .serve_first and self.entered == 1) {
            const fds = try socketPair();
            self.server = std.Thread.spawn(.{}, serveOneConnection, .{fds[1]}) catch |err| {
                _ = std.c.close(fds[0]);
                _ = std.c.close(fds[1]);
                return err;
            };
            return fds[0];
        }
        if (self.problem) |p| problem.set(p.code, p.sentence, p.fix);
        if (self.mode == .hang_up) {
            const fds = try socketPair();
            _ = std.c.close(fds[1]);
            return fds[0];
        }
        return error.SshDialFailed;
    }

    fn dials(self: *SshFake) usize {
        self.lock.lock();
        defer self.lock.unlock();
        return self.entered;
    }

    /// Join the server thread of `serve_first`, if one started.
    fn finish(self: *SshFake) void {
        self.lock.lock();
        const server = self.server;
        self.server = null;
        self.lock.unlock();
        if (server) |t| t.join();
    }

    fn release(self: *SshFake) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.released = true;
        self.lock.signal();
    }

    /// Hold the dials from now on, until `release`.
    fn holdDials(self: *SshFake) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.hold = true;
        self.released = false;
    }

    /// Wait up to `ms` for `n` calls of `dial`; the locator of the last one.
    fn waitEntered(self: *SshFake, n: usize, ms: u32) ![]const u8 {
        var waited: u32 = 0;
        while (true) : (waited += 5) {
            self.lock.lock();
            const have = self.entered;
            self.lock.unlock();
            if (have >= n) return self.locator[0..self.locator_len];
            if (waited >= ms) return error.Timeout;
            try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
        }
    }
};

fn socketPair() ![2]std.posix.fd_t {
    var fds: [2]std.posix.fd_t = undefined;
    if (std.c.socketpair(std.posix.AF.UNIX, std.posix.SOCK.STREAM, 0, &fds) != 0) return error.SystemResources;
    return fds;
}

/// The server end of one control connection on a socket: reads what the core sends and
/// writes frames the way a Rex server does.
const RexWire = struct {
    fd: std.posix.fd_t,
    buf: [16 * 1024]u8 = undefined,
    len: usize = 0,

    fn fill(self: *RexWire) !void {
        if (self.len == self.buf.len) return error.TooLong;
        const n = std.c.read(self.fd, self.buf[self.len..].ptr, self.buf.len - self.len);
        if (n <= 0) return error.EndOfStream;
        self.len += @intCast(n);
    }

    fn drop(self: *RexWire, n: usize) void {
        std.mem.copyForwards(u8, &self.buf, self.buf[n..self.len]);
        self.len -= n;
    }

    fn writeAll(self: *RexWire, bytes: []const u8) !void {
        var rest = bytes;
        while (rest.len > 0) {
            const n = std.c.write(self.fd, rest.ptr, rest.len);
            if (n <= 0) return error.WriteFailed;
            rest = rest[@intCast(n)..];
        }
    }

    /// Read the upgrade request and accept it.
    fn upgrade(self: *RexWire) !void {
        while (std.mem.find(u8, self.buf[0..self.len], "\r\n\r\n") == null) try self.fill();
        const head_len = std.mem.find(u8, self.buf[0..self.len], "\r\n\r\n").? + 4;
        var key: []const u8 = "";
        var lines = std.mem.splitSequence(u8, self.buf[0..head_len], "\r\n");
        while (lines.next()) |line| {
            const name = "Sec-WebSocket-Key:";
            if (std.ascii.startsWithIgnoreCase(line, name)) key = std.mem.trim(u8, line[name.len..], " ");
        }
        var accept: [28]u8 = undefined;
        ws_mod.acceptKey(key, &accept);
        self.drop(head_len);
        var response: [256]u8 = undefined;
        try self.writeAll(try std.fmt.bufPrint(&response, "HTTP/1.1 101 Switching Protocols\r\n" ++
            "Upgrade: websocket\r\n" ++
            "Connection: Upgrade\r\n" ++
            "Sec-WebSocket-Accept: {s}\r\n" ++
            "Sec-WebSocket-Protocol: {s}\r\n\r\n", .{ &accept, protocol.control_protocol }));
    }

    /// The payload of the next frame the core sends, unmasked, into `out`.
    fn frame(self: *RexWire, out: []u8) ![]u8 {
        while (true) {
            if (ws_mod.decodeHeader(self.buf[0..self.len])) |header| {
                const len: usize = @intCast(header.len);
                if (header.header_len + len <= self.len) {
                    if (len > out.len) return error.TooLong;
                    for (out[0..len], self.buf[header.header_len..][0..len], 0..) |*o, b, i| o.* = b ^ header.mask[i & 3];
                    self.drop(header.header_len + len);
                    return out[0..len];
                }
            }
            try self.fill();
        }
    }

    /// One unmasked text frame.
    fn sendText(self: *RexWire, text: []const u8) !void {
        var header: [4]u8 = .{ 0x81, 0, 0, 0 };
        if (text.len < 126) {
            header[1] = @intCast(text.len);
            try self.writeAll(header[0..2]);
        } else {
            header[1] = 126;
            std.mem.writeInt(u16, header[2..4], @intCast(text.len), .big);
            try self.writeAll(&header);
        }
        try self.writeAll(text);
    }
};

/// Plays a Rex server for one control connection on `fd`: the upgrade, the welcome, an
/// answer to the bootstrap with no sessions; then hangs up once the core sends its next
/// request (it took the answer).
fn serveOneConnection(fd: std.posix.fd_t) void {
    defer _ = std.c.close(fd);
    serveBootstrap(fd) catch {};
}

fn serveBootstrap(fd: std.posix.fd_t) !void {
    var wire: RexWire = .{ .fd = fd };
    try wire.upgrade();
    var message: [4096]u8 = undefined;
    _ = try wire.frame(&message); // hello
    try wire.sendText("{\"type\":\"welcome\",\"protocol\":\"rex.control.v1\",\"client\":{\"id\":\"client:ssh-test\",\"reconnect_token\":\"\"},\"api_revision\":18}");
    const request = try wire.frame(&message);
    const parsed = try std.json.parseFromSlice(struct { id: []const u8 }, testing.allocator, request, .{ .ignore_unknown_fields = true });
    defer parsed.deinit();
    var reply: [512]u8 = undefined;
    try wire.sendText(try std.fmt.bufPrint(&reply, "{{\"type\":\"response\",\"id\":\"{s}\",\"payload\":{{\"attach_all\":{{\"sessions\":[]}},\"selected_session\":null,\"data_tickets\":[]}}}}", .{parsed.value.id}));
    _ = try wire.frame(&message); // the core's next request: it is connected
}

test "Core: connect accepts ssh locators" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    var fake: SshFake = .{ .hold = true };
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();
    // Before `destroy`, which waits for the dial in progress.
    defer fake.release();

    core.connect(" ssh://me@h:2222 ", null);
    try testing.expectEqualStrings("connecting", try recorder.lastStatus(arena.allocator()));
    try testing.expectEqualStrings("ssh://me@h:2222", try recorder.lastString(arena.allocator(), "server"));
    // The control thread asks the ssh dialer for the locator, trimmed.
    try testing.expectEqualStrings("ssh://me@h:2222", try fake.waitEntered(1, 5000));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: ssh without a user reports no_user" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    var fake: SshFake = .{};
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    const cases = [_]struct { locator: []const u8, message: []const u8 }{
        .{ .locator = "ssh://h", .message = "Missing SSH username in ssh://h. For example: ssh://user@h." },
        .{ .locator = " SSH://h:2222 ", .message = "Missing SSH username in SSH://h:2222. For example: ssh://user@h." },
        .{ .locator = "ssh://@h", .message = "Missing SSH username in ssh://@h. For example: ssh://user@h." },
        .{ .locator = "ssh://[fd7a::1]:22", .message = "Missing SSH username in ssh://[fd7a::1]:22. For example: ssh://user@[fd7a::1]." },
    };
    for (cases, 0..) |case, i| {
        core.connect(case.locator, null);
        try testing.expectEqualStrings("error", try recorder.lastStatus(arena.allocator()));
        const got = try recorder.errorAt(arena.allocator(), i);
        try testing.expectEqualStrings("no_user", got.code);
        try testing.expectEqualStrings(case.message, got.message);
        try testing.expectEqualStrings("", got.fix);
    }
    // Refused before any dial.
    try testing.expectEqual(@as(usize, 0), fake.entered);
}

test "Core: an ssh dial failure reports the pool's code, sentence and fix" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const sentence = "Velo couldn't find Rex on h.";
    var fake: SshFake = .{ .problem = .{ .code = "not_installed", .sentence = sentence, .fix = "rex server install ssh://me@h" } };
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    core.connect("ssh://me@h", null);
    try recorder.waitErrors(1, 5000);
    const got = try recorder.errorAt(arena.allocator(), 0);
    try testing.expectEqualStrings("not_installed", got.code);
    try testing.expectEqualStrings(sentence, got.message);
    try testing.expectEqualStrings("rex server install ssh://me@h", got.fix);
}

test "Core: an ssh dial failure without a problem keeps the connect_failed note" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    var fake: SshFake = .{};
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    core.connect("ssh://me@h", null);
    try recorder.waitErrors(1, 5000);
    const got = try recorder.errorAt(arena.allocator(), 0);
    try testing.expectEqualStrings("connect_failed", got.code);
    try testing.expectEqualStrings("could not reach the server (SshDialFailed)", got.message);
    try testing.expectEqualStrings("", got.fix);
}

const declined = "Velo ended the connection attempt without an answer to the SSH prompt.";

test "Core: an ssh failure retrying cannot fix stops until Reconnect" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    var fake: SshFake = .{ .problem = .{ .code = "declined", .sentence = declined, .fix = "" } };
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    core.connect("ssh://me@h", null);
    try recorder.waitErrors(1, 5000);
    // Backing off would have dialed again after 1 s, and after 2 s more.
    try std.Io.sleep(testing.io, .fromMilliseconds(2500), .awake);
    try testing.expectEqual(@as(usize, 1), fake.dials());
    try testing.expectEqual(@as(usize, 1), recorder.errorCount());
    const got = try recorder.errorAt(arena.allocator(), 0);
    try testing.expectEqualStrings("declined", got.code);
    try testing.expectEqualStrings(declined, got.message);
    try testing.expectEqualStrings("error", try recorder.lastStatus(arena.allocator()));

    // Reconnect (the same locator) dials once more, and stops again.
    core.connect("ssh://me@h", null);
    _ = try fake.waitEntered(2, 5000);
    try recorder.waitErrors(2, 5000);
    try std.Io.sleep(testing.io, .fromMilliseconds(1500), .awake);
    try testing.expectEqual(@as(usize, 2), fake.dials());
    try testing.expectEqual(@as(usize, 2), recorder.errorCount());
    try testing.expectEqualStrings("error", try recorder.lastStatus(arena.allocator()));
}

test "Core: an ssh failure retrying cannot fix is reported after a first connection too" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const changed = "Verify the new SSH fingerprint with the host administrator.";
    var fake: SshFake = .{
        .mode = .serve_first,
        .problem = .{ .code = "host_key_changed", .sentence = changed, .fix = "ssh-keygen -lf \"$PREFIX\"/etc/ssh/ssh_host_ed25519_key.pub" },
    };
    defer fake.finish();
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    // The first connection reaches a bootstrap, then the server hangs up; the next dial
    // (after 1 s) fails for good.
    core.connect("ssh://me@h", null);
    try recorder.waitErrors(2, 8000);
    try testing.expect(recorder.sawStatus("connected"));
    try std.Io.sleep(testing.io, .fromMilliseconds(2500), .awake);
    try testing.expectEqual(@as(usize, 2), fake.dials());
    try testing.expectEqual(@as(usize, 2), recorder.errorCount());
    const drop = try recorder.errorAt(arena.allocator(), 0);
    try testing.expectEqualStrings("link_interrupted", drop.code);
    try testing.expect(drop.message.len > 0);
    const got = try recorder.errorAt(arena.allocator(), 1);
    try testing.expectEqualStrings("host_key_changed", got.code);
    try testing.expectEqualStrings(changed, got.message);
    try testing.expectEqualStrings("ssh-keygen -lf \"$PREFIX\"/etc/ssh/ssh_host_ed25519_key.pub", got.fix);
    // Not `reconnecting`: nothing will reconnect until the user does.
    try testing.expectEqualStrings("error", try recorder.lastStatus(arena.allocator()));

    core.connect("ssh://me@h", null);
    _ = try fake.waitEntered(3, 5000);
}

test "Core: the ssh failures retrying cannot fix" {
    for ([_][]const u8{
        "declined",  "host_key_changed", "password_refused", "key_refused",         "not_installed",
        "malformed", "no_user",          "ssh_unavailable",  "no_common_algorithm", "login_refused",
    }) |code| try testing.expect(core_mod.permanentFailure(code));
    for ([_][]const u8{ "unreachable", "not_ssh", "closed_before_login", "ssh_not_ready", "internal", "" }) |code| {
        try testing.expect(!core_mod.permanentFailure(code));
    }
}

test "Core: a transient ssh failure backs off and retries" {
    for ([_][]const u8{ "unreachable", "ssh_not_ready" }) |code| {
        var recorder: Recorder = .{};
        defer recorder.deinit();
        var arena: std.heap.ArenaAllocator = .init(testing.allocator);
        defer arena.deinit();
        var fake: SshFake = .{ .problem = .{ .code = code, .sentence = "Velo couldn't reach h on port 22.", .fix = "" } };
        const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
        defer core.destroy();

        core.connect("ssh://me@h", null);
        // The second dial comes after the first backoff (1 s).
        _ = try fake.waitEntered(2, 5000);
        try recorder.waitErrors(1, 5000);
        const got = try recorder.errorAt(arena.allocator(), 0);
        try testing.expectEqualStrings(code, got.code);
        try testing.expectEqualStrings("error", try recorder.lastStatus(arena.allocator()));
    }
}

test "Core: a dial that works and an upgrade that fails is connect_failed, without the dialer's problem" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    var fake: SshFake = .{
        .mode = .hang_up,
        .problem = .{ .code = "not_installed", .sentence = "Velo couldn't find Rex on h.", .fix = "rex server install ssh://me@h" },
    };
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    core.connect("ssh://me@h", null);
    try recorder.waitErrors(1, 5000);
    const got = try recorder.errorAt(arena.allocator(), 0);
    try testing.expectEqualStrings("connect_failed", got.code);
    try testing.expectStringStartsWith(got.message, "could not reach the server (");
    try testing.expectEqualStrings("", got.fix);
}

/// A data stream owner whose control connection stopped until `allow`. It has no
/// tickets: a stream that needs one ends.
const StoppedOwner = struct {
    lock: pane.Lock = .{},
    allowed: bool = false,
    exited: bool = false,

    fn owner(self: *StoppedOwner) ds.Owner {
        return .{ .ctx = self, .ticket = ticket, .title = title, .exited = onExited, .may_dial = mayDial };
    }

    fn ticket(_: *anyopaque, _: *[ds.max_ticket_len]u8) ds.Ticket {
        return .gone;
    }

    fn title(_: *anyopaque, _: []const u8) void {}

    fn onExited(ctx: *anyopaque) void {
        const self: *StoppedOwner = @ptrCast(@alignCast(ctx));
        self.lock.lock();
        defer self.lock.unlock();
        self.exited = true;
    }

    fn mayDial(ctx: *anyopaque) bool {
        const self: *StoppedOwner = @ptrCast(@alignCast(ctx));
        self.lock.lock();
        defer self.lock.unlock();
        return self.allowed;
    }

    fn allow(self: *StoppedOwner) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.allowed = true;
    }

    fn waitExited(self: *StoppedOwner, ms: u32) !void {
        var waited: u32 = 0;
        while (true) : (waited += 5) {
            self.lock.lock();
            const done = self.exited;
            self.lock.unlock();
            if (done) return;
            if (waited >= ms) return error.Timeout;
            try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
        }
    }
};

test "DataStream: no dial while the owner's control connection is stopped" {
    var fake: SshFake = .{};
    var owner: StoppedOwner = .{};
    const p = try pane.Pane.create(testing.allocator, no_glyphs);
    defer p.destroy();
    // A well-formed ticket (16 bytes, base64url), so that only the owner holds the dial back.
    const ticket = "AAAAAAAAAAAAAAAAAAAAAA";
    const stream = try ds.DataStream.start(testing.allocator, testing.io, "ssh://me@h", fake.net(), p, ticket, owner.owner());

    // Through the first backoff (1 s): the stream waits instead of dialing.
    try std.Io.sleep(testing.io, .fromMilliseconds(1500), .awake);
    try testing.expectEqual(@as(usize, 0), fake.dials());

    // Reconnected: the stream dials again (woken, as a reattach does).
    owner.allow();
    stream.restart();
    _ = try fake.waitEntered(1, 5000);
    stream.stop();
    try owner.waitExited(5000);
    stream.destroy();
}

/// A bootstrap answer that attaches `session:a` with the terminal `term_block` and a data
/// ticket for it: the core opens the block's data stream, which may dial at once without
/// asking for a ticket.
fn bootstrapWithTicket(core: *Core) !void {
    const id = registerBootstrap(core);
    var buf: [1024]u8 = undefined;
    try receiveFmt(core,
        \\{{"type":"response","id":"{d}","payload":{{"attach_all":{{"sessions":[{{"session_id":"session:a","label":"a"}}]}},
        \\"attached_sessions":[{{"session":{{"session_id":"session:a","label":"a"}},"view":{s}}}],
        \\"data_tickets":[{{"block_id":"{s}","ticket":"AAAAAAAAAAAAAAAAAAAAAA"}}]}}}}
    , .{ id, try sizeView(&buf, 1, null), term_block });
}

/// Wait up to `ms` until the core's connection is stopped (`Core.stopped`).
fn waitStopped(core: *Core, ms: u32) !void {
    var waited: u32 = 0;
    while (true) : (waited += 5) {
        core.lock.lock();
        const stopped = core.stopped == core.epoch;
        core.lock.unlock();
        if (stopped) return;
        if (waited >= ms) return error.Timeout;
        try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
    }
}

/// A host whose `onError`, for the first note, has a bootstrap answer with a data ticket
/// arrive on another thread (as the receive loop's would) and counts the dials the new
/// data stream makes while the note is delivered.
const DialsDuringNote = struct {
    fake: *SshFake,
    /// Set before the core connects.
    core: ?*Core = null,
    lock: pane.Lock = .{},
    notes: usize = 0,
    feeder: ?std.Thread = null,
    /// The dials made while the first note was delivered; null until it was.
    dials: ?usize = null,

    fn host(self: *DialsDuringNote) core_mod.Host {
        return .{ .ctx = self, .onState = onState, .onReconnectToken = onToken, .onError = onError, .glyphs = no_glyphs };
    }

    fn onState(_: *anyopaque, _: u64, _: []const u8, _: ?[]const u8) void {}

    fn onToken(_: *anyopaque, _: []const u8, _: []const u8) void {}

    fn onError(ctx: *anyopaque, _: []const u8, _: []const u8, _: []const u8) void {
        const self: *DialsDuringNote = @ptrCast(@alignCast(ctx));
        self.lock.lock();
        self.notes += 1;
        const first = self.notes == 1;
        self.lock.unlock();
        if (!first) return;
        const before = self.fake.dials();
        // Its `receive` delivers after this note (the host lock); the stream starts before.
        const feeder = std.Thread.spawn(.{}, feed, .{self.core.?}) catch @panic("spawn");
        // A stream that may dial does so at once.
        var waited: u32 = 0;
        while (self.fake.dials() == before and waited < 1000) : (waited += 10) {
            std.Io.sleep(testing.io, .fromMilliseconds(10), .awake) catch {};
        }
        self.lock.lock();
        defer self.lock.unlock();
        self.feeder = feeder;
        self.dials = self.fake.dials() - before;
    }

    fn feed(core: *Core) void {
        bootstrapWithTicket(core) catch @panic("bootstrap answer");
    }

    /// Wait up to `ms` for the first note; the dials made while it was delivered.
    fn waitDials(self: *DialsDuringNote, ms: u32) !usize {
        var waited: u32 = 0;
        while (true) : (waited += 10) {
            self.lock.lock();
            const dials = self.dials;
            self.lock.unlock();
            if (dials) |n| return n;
            if (waited >= ms) return error.Timeout;
            try std.Io.sleep(testing.io, .fromMilliseconds(10), .awake);
        }
    }

    fn join(self: *DialsDuringNote) void {
        self.lock.lock();
        const feeder = self.feeder;
        self.feeder = null;
        self.lock.unlock();
        if (feeder) |t| t.join();
    }
};

test "Core: a stop is recorded before its note, so no data stream dials while the note is delivered" {
    var fake: SshFake = .{ .problem = .{ .code = "declined", .sentence = declined, .fix = "" } };
    var witness: DialsDuringNote = .{ .fake = &fake };
    const core = try Core.create(testing.allocator, witness.host(), fake.net(), 1);
    defer core.destroy();
    witness.core = core;
    // Before `destroy`: the feeder uses the core.
    defer witness.join();

    core.connect("ssh://me@h", null);
    try testing.expectEqual(@as(usize, 0), try witness.waitDials(5000));
    // Only the control connection dialed.
    try testing.expectEqual(@as(usize, 1), fake.dials());
}

test "Core: a stopped core's data stream does not dial until Reconnect" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var fake: SshFake = .{ .problem = .{ .code = "declined", .sentence = declined, .fix = "" } };
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();
    // Before `destroy`, which waits for the dials in progress.
    defer fake.release();

    core.connect("ssh://me@h", null);
    try recorder.waitErrors(1, 5000);
    try waitStopped(core, 5000);
    try bootstrapWithTicket(core);
    const stream = blk: {
        core.lock.lock();
        defer core.lock.unlock();
        break :blk core.entries.get(term_block).?.stream.?;
    };

    // Woken (as a reattach does) and through the first backoff (1 s): the stream holds
    // its ticket and does not dial.
    stream.restart();
    try std.Io.sleep(testing.io, .fromMilliseconds(1500), .awake);
    try testing.expectEqual(@as(usize, 1), fake.dials());

    // Reconnect: the stream dials again. Dials are held from here, so that the control
    // connection does not stop the core again before the stream dials.
    fake.holdDials();
    core.connect("ssh://me@h", null);
    _ = try fake.waitEntered(2, 5000);
    stream.restart();
    _ = try fake.waitEntered(3, 5000);
}

test "Core: without an ssh dialer an ssh locator needs the native library" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();

    core.connect("ssh://me@h", null);
    try recorder.waitErrors(1, 5000);
    const got = try recorder.errorAt(arena.allocator(), 0);
    try testing.expectEqualStrings("ssh_unavailable", got.code);
    try testing.expectEqualStrings("SSH needs the app's native library.", got.message);
    try testing.expectEqualStrings("", got.fix);
}

fn sessionCount(core: *Core) usize {
    core.lock.lock();
    defer core.lock.unlock();
    return core.sessions.items.len;
}

test "Core: switching to the same server in another spelling keeps the model" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var gate: Gate = .{};
    const core = try Core.create(testing.allocator, recorder.host(), gate.net(), 1);
    defer core.destroy();
    // Before `destroy`, which waits for a connect in progress. No connection is ever made.
    defer gate.set(false);

    core.connect("https://rex.example.ts.net", null);
    const id = registerBootstrap(core);
    try receiveFmt(core,
        \\{{"type":"response","id":"{d}","payload":{{"attach_all":{{"sessions":[
        \\{{"session_id":"session:a","label":"a"}},{{"session_id":"session:b","label":"b"}}]}},
        \\"selected_session":null,"data_tickets":[]}}}}
    , .{id});
    try testing.expectEqual(@as(usize, 2), sessionCount(core));

    core.connect("HTTPS://REX.example.ts.net:443", null);
    try testing.expectEqual(@as(usize, 2), sessionCount(core));

    // Another port is another server.
    core.connect("https://rex.example.ts.net:8443", null);
    try testing.expectEqual(@as(usize, 0), sessionCount(core));
}

/// Answers one WebSocket upgrade on a listening socket the way a Rex server does, and
/// keeps the request it read. Gives up after 5 s when no client comes.
const UpgradeServer = struct {
    server: std.Io.net.Server,
    thread: std.Thread = undefined,
    request: [2048]u8 = undefined,
    len: usize = 0,

    fn start(self: *UpgradeServer) !void {
        self.thread = try std.Thread.spawn(.{}, run, .{self});
    }

    fn run(self: *UpgradeServer) void {
        var fds = [_]std.posix.pollfd{.{ .fd = self.server.socket.handle, .events = std.posix.POLL.IN, .revents = 0 }};
        if ((std.posix.poll(&fds, 5000) catch 0) == 0) return;
        const stream = self.server.accept(testing.io) catch return;
        defer stream.close(testing.io);
        var read_buffer: [1024]u8 = undefined;
        var reader = stream.reader(testing.io, &read_buffer);
        var key: []const u8 = "";
        while (true) {
            const line = reader.interface.takeDelimiterInclusive('\n') catch return;
            if (line.len > self.request.len - self.len) return;
            const kept = self.request[self.len..][0..line.len];
            @memcpy(kept, line);
            self.len += line.len;
            const name = "Sec-WebSocket-Key:";
            if (std.ascii.startsWithIgnoreCase(kept, name)) key = std.mem.trim(u8, kept[name.len..], " \r\n");
            if (std.mem.eql(u8, kept, "\r\n")) break;
        }
        var accept: [28]u8 = undefined;
        ws_mod.acceptKey(key, &accept);
        var write_buffer: [512]u8 = undefined;
        var writer = stream.writer(testing.io, &write_buffer);
        writer.interface.print("HTTP/1.1 101 Switching Protocols\r\n" ++
            "Upgrade: websocket\r\n" ++
            "Connection: Upgrade\r\n" ++
            "Sec-WebSocket-Accept: {s}\r\n" ++
            "Sec-WebSocket-Protocol: {s}\r\n\r\n", .{ &accept, protocol.control_protocol }) catch return;
        writer.interface.flush() catch return;
    }

    /// Waits for the server thread, closes the listening socket, returns the request.
    fn finish(self: *UpgradeServer) []const u8 {
        self.thread.join();
        self.server.deinit(testing.io);
        return self.request[0..self.len];
    }
};

test "a control socket over a unix path completes the WebSocket upgrade" {
    var scratch: test_net.ScratchDir = .{};
    try scratch.init();
    defer scratch.deinit();
    var text: [96]u8 = undefined;
    const path = try std.fmt.bufPrint(&text, "{s}/rex.sock", .{scratch.path()});
    const address = try std.Io.net.UnixAddress.init(path);
    var server: UpgradeServer = .{ .server = try address.listen(testing.io, .{}) };
    server.start() catch |err| {
        server.server.deinit(testing.io);
        return err;
    };

    const result = ws_mod.WebSocket.connect(testing.allocator, testing.io, path, "/api/control", protocol.control_protocol, .{});
    const request = server.finish();
    const sock = try result;
    defer sock.deinit();
    try testing.expectEqual(@as(u16, 101), sock.status_code);
    try testing.expectStringStartsWith(request, "GET /api/control HTTP/1.1\r\nHost: localhost\r\n");
}

test "Core: a missing socket path reports an error and keeps retrying" {
    var scratch: test_net.ScratchDir = .{};
    try scratch.init();
    defer scratch.deinit();
    var text: [96]u8 = undefined;
    const path = try std.fmt.bufPrint(&text, "{s}/none.sock", .{scratch.path()});

    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();
    core.connect(path, null);

    // The first attempt fails at once; the status line has words for it.
    try recorder.waitErrors(1, 2000);
    const first = try recorder.errorAt(arena.allocator(), 0);
    try testing.expectEqualStrings("connect_failed", first.code);
    try testing.expect(first.message.len > 0);
    const status = try recorder.lastStatus(arena.allocator());
    try testing.expect(std.mem.eql(u8, status, "error") or std.mem.eql(u8, status, "connecting"));
    // After the backoff (1 s) it tries again.
    try recorder.waitErrors(2, 5000);
}

/// The error note of the first attempt to connect to `path`.
fn firstConnectError(arena: std.mem.Allocator, path: []const u8) !struct { code: []const u8, message: []const u8 } {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();
    core.connect(path, null);
    try recorder.waitErrors(1, 2000);
    const first = try recorder.errorAt(arena, 0);
    return .{ .code = first.code, .message = first.message };
}

test "Core: a socket path too long for this phone is named in the error note" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const too_long = "/tmp/" ++ @as([99]u8, @splat('a')) ++ ".sock";
    comptime std.debug.assert(too_long.len == 109);
    const first = try firstConnectError(arena.allocator(), too_long);
    try testing.expectEqualStrings("connect_failed", first.code);
    try testing.expectEqualStrings("The socket path is too long for this phone: it must be at most 108 bytes.", first.message);

    // 108 bytes fit (`sockaddr_un` needs no terminating zero): the socket is just not there.
    const longest = "/tmp/" ++ @as([98]u8, @splat('a')) ++ ".sock";
    comptime std.debug.assert(longest.len == 108);
    const missing = try firstConnectError(arena.allocator(), longest);
    try testing.expectEqualStrings("connect_failed", missing.code);
    try testing.expectEqualStrings("could not reach the server (FileNotFound)", missing.message);
}

// ---- A locator that names no port (#632): its control connection tries more than one address ----

/// The ports of the two addresses of `http://127.0.0.1` in these tests: the one it has, and
/// one standing in for 7297.
const own_port: u16 = 80;
const later_port: u16 = 17297;
var two_ports = [2]u16{ own_port, later_port };

/// The rule of these tests: two ports for a kind, so that an `http` address is tried on two
/// (only an `https` one is, by `net/Ports.zig`).
fn twoPorts(_: endpoint_mod.Kind) []const u16 {
    return &two_ports;
}

/// Synthetic tickets of these tests (`protocol.dataHello`: 16 bytes, base64url), spelled
/// so that each tells its issuer: the last byte is 0 for the first address and 0x40 for
/// the second, the first byte 0 for a stream and 4 for a download. The Rex servers of an
/// address issue theirs: `own_*` on the first address, `later_*` on the second. No server
/// issued the stranger.
const own_ticket = "AAAAAAAAAAAAAAAAAAAAAA";
const later_ticket = "AAAAAAAAAAAAAAAAAAAAAQ";
const own_download = "BAAAAAAAAAAAAAAAAAAAAA";
const later_download = "BAAAAAAAAAAAAAAAAAAAAQ";
const stranger_ticket = "CAAAAAAAAAAAAAAAAAAAAA";

/// The 16 bytes a ticket spells, as the hello of a data connection carries them.
fn ticketBytes(ticket: []const u8) [16]u8 {
    var hello: [17]u8 = undefined;
    protocol.dataHello(ticket, &hello) catch unreachable;
    return hello[1..17].*;
}

/// Tickets each address's data connections are remembered by.
const ticket_most = 16;

/// The upgrade request of either protocol's path, accepted with the subprotocol the
/// client asked for: true for a control connection, false for a data connection.
fn upgradeAny(wire: *RexWire) !bool {
    while (std.mem.find(u8, wire.buf[0..wire.len], "\r\n\r\n") == null) try wire.fill();
    const head_len = std.mem.find(u8, wire.buf[0..wire.len], "\r\n\r\n").? + 4;
    const head = wire.buf[0..head_len];
    const key_header = "Sec-WebSocket-Key:";
    const protocol_header = "Sec-WebSocket-Protocol:";
    var key: []const u8 = "";
    var asked: []const u8 = protocol.control_protocol;
    var lines = std.mem.splitSequence(u8, head, "\r\n");
    while (lines.next()) |line| {
        if (std.ascii.startsWithIgnoreCase(line, key_header)) key = std.mem.trim(u8, line[key_header.len..], " ");
        if (std.ascii.startsWithIgnoreCase(line, protocol_header)) asked = std.mem.trim(u8, line[protocol_header.len..], " ");
    }
    const control = std.mem.startsWith(u8, head, "GET /api/control ");
    var accept: [28]u8 = undefined;
    ws_mod.acceptKey(key, &accept);
    var response: [256]u8 = undefined;
    const written = try std.fmt.bufPrint(&response, "HTTP/1.1 101 Switching Protocols\r\n" ++
        "Upgrade: websocket\r\n" ++
        "Connection: Upgrade\r\n" ++
        "Sec-WebSocket-Accept: {s}\r\n" ++
        "Sec-WebSocket-Protocol: {s}\r\n\r\n", .{ &accept, asked });
    wire.drop(head_len);
    try wire.writeAll(written);
    return control;
}

/// Plays a Rex server for one connection on `fd`, for the address `at` of `fake`.
///
/// A control connection (the upgrade of `/api/control`) has its hello kept, and gets a
/// welcome carrying `fake.token`; when the address is `.mute`, that is all it gets, and
/// the connection is held until the core closes it. Else its requests are answered until
/// then (`PortFake.answer`).
///
/// A data connection (the upgrade of `/api/data`) is a download's, whose ticket is
/// recorded for the address before it is closed, or a stream's (`PortFake.serveData`).
fn serveOn(fd: std.posix.fd_t, fake: *PortFake, at: usize) !void {
    var wire: RexWire = .{ .fd = fd };
    const control = try upgradeAny(&wire);
    var message: [8192]u8 = undefined;
    const first = try wire.frame(&message);
    if (!control) return fake.serveData(&wire, at, first);
    fake.noteControl(at);
    {
        fake.lock.lock();
        defer fake.lock.unlock();
        const kept = fake.hello[at][0..@min(first.len, fake.hello[at].len)];
        @memcpy(kept, first[0..kept.len]);
        fake.hello_len[at] = kept.len;
    }
    if (fake.what[at] == .mute) {
        var byte: [1]u8 = undefined;
        while (std.c.read(fd, &byte, 1) > 0) {}
        fake.noteEnded(at);
        return;
    }
    try wire.sendText(try std.fmt.bufPrint(message[0..256], "{{\"type\":\"welcome\",\"protocol\":\"rex.control.v1\",\"client\":{{\"id\":\"client:test\",\"reconnect_token\":\"{s}\"}},\"api_revision\":22}}", .{fake.token}));
    while (true) {
        const request = wire.frame(&message) catch return;
        fake.answer(&wire, at, request) catch return;
    }
}

/// Plays a Rex server for one connection on `fd`, for the address `at` of `fake`
/// (`serveOn`). Closes the connection.
fn serveControl(fd: std.posix.fd_t, fake: *PortFake, at: usize) void {
    defer _ = std.c.close(fd);
    serveOn(fd, fake, at) catch {};
}

/// Stands in for the network of a locator that names no port: each port of its addresses is
/// answered as the test said, and every dial is recorded.
const PortFake = struct {
    const What = enum {
        /// Nothing listens there.
        closed,
        /// A Rex server (`serveOn`) for each connection, which keeps the first hello.
        rex,
        /// The connection's upgrade is completed and its hello kept, then nothing is said.
        mute,
        /// The connection is taken and nothing is said.
        silent,
    };

    /// [0]: the address as given (`own_port`); [1]: the same with `later_port`.
    what: [2]What = .{ .closed, .closed },
    /// How long the locator may take to reach an address, all tries together.
    timeout_ms: u32 = 400,
    /// The token the Rex servers' welcome carries.
    token: []const u8 = "",
    /// Whether a control connection's bootstrap shows the terminal `term_block` of
    /// `session:a`, with a data ticket of the address.
    sessions: bool = false,
    /// The tickets each address's servers issue: for `data.connect` and for a download.
    tickets: [2][]const u8 = .{ own_ticket, later_ticket },
    downloads: [2][]const u8 = .{ own_download, later_download },
    lock: pane.Lock = .{},
    asked: [64]u16 = undefined,
    asked_len: usize = 0,
    /// The hello each address's Rex server kept.
    hello: [2][512]u8 = undefined,
    hello_len: [2]usize = .{ 0, 0 },
    /// The tickets (`ticketBytes`) each address's data connections were opened with,
    /// first to last, and how many there were.
    data: [2][ticket_most][16]u8 = undefined,
    data_len: [2]usize = .{ 0, 0 },
    /// What each of them was: `protocol.data_hello`, or `data_resume` (opened with a token).
    kinds: [2][ticket_most]u8 = undefined,
    /// The resume token each address's server issues in its data welcome.
    resume_marks: [2]u8 = .{ 0x11, 0x22 },
    /// Whether a `.mute` address's connection was closed.
    ended: [2]bool = .{ false, false },
    /// How many control connections each address took.
    controls: [2]usize = .{ 0, 0 },
    servers: [4]?std.Thread = .{ null, null, null, null },
    /// The ends of the silent connections, held so that they stay open.
    silent_peers: [2]?std.posix.fd_t = .{ null, null },

    fn net(self: *PortFake) core_mod.Net {
        two_ports = .{ own_port, later_port };
        return .{ .dialer = .{ .ctx = self, .dial = dial }, .candidates = twoPorts, .reach_timeout_ms = self.timeout_ms };
    }

    /// What each address answers from now on.
    fn set(self: *PortFake, what: [2]What) void {
        self.lock.lock();
        self.what = what;
        self.lock.unlock();
    }

    /// The ports asked for so far, in order.
    fn askedPorts(self: *PortFake) []const u16 {
        self.lock.lock();
        defer self.lock.unlock();
        return self.asked[0..self.asked_len];
    }

    /// Wait up to `ms` for `n` dials.
    fn waitAsked(self: *PortFake, n: usize, ms: u32) !void {
        var waited: u32 = 0;
        while (self.askedPorts().len < n) : (waited += 5) {
            if (waited >= ms) return error.Timeout;
            try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
        }
    }

    /// The hello the Rex server of the address `at` kept, copied into `arena` ("" when none did).
    fn helloAt(self: *PortFake, at: usize, arena: std.mem.Allocator) ![]const u8 {
        self.lock.lock();
        defer self.lock.unlock();
        return arena.dupe(u8, self.hello[at][0..self.hello_len[at]]);
    }

    /// Wait up to `ms` for the Rex server of the address `at` to have the hello.
    fn waitHello(self: *PortFake, at: usize, ms: u32) !void {
        var waited: u32 = 0;
        while (true) : (waited += 5) {
            {
                self.lock.lock();
                defer self.lock.unlock();
                if (self.hello_len[at] > 0) return;
            }
            if (waited >= ms) return error.Timeout;
            try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
        }
    }

    /// Wait up to `ms` for a data connection of the address `at` to have been opened with
    /// `ticket`.
    fn waitTicket(self: *PortFake, at: usize, ticket: [16]u8, ms: u32) !void {
        var waited: u32 = 0;
        while (!self.sent(at, ticket)) : (waited += 10) {
            if (waited >= ms) return error.Timeout;
            try std.Io.sleep(testing.io, .fromMilliseconds(10), .awake);
        }
    }

    /// How many data connections of the address `at` were opened with `ticket`.
    fn count(self: *PortFake, at: usize, ticket: [16]u8) usize {
        var total: usize = 0;
        for (self.sentTickets(at)) |kept| {
            if (std.mem.eql(u8, &kept, &ticket)) total += 1;
        }
        return total;
    }

    /// Wait up to `ms` for `n` data connections of the address `at` to have been opened
    /// with `ticket`.
    fn waitCount(self: *PortFake, at: usize, ticket: [16]u8, n: usize, ms: u32) !void {
        var waited: u32 = 0;
        while (self.count(at, ticket) < n) : (waited += 10) {
            if (waited >= ms) return error.Timeout;
            try std.Io.sleep(testing.io, .fromMilliseconds(10), .awake);
        }
    }

    fn noteControl(self: *PortFake, at: usize) void {
        self.lock.lock();
        self.controls[at] += 1;
        self.lock.unlock();
    }

    /// Wait up to `ms` for `n` control connections of the address `at`.
    fn waitControls(self: *PortFake, at: usize, n: usize, ms: u32) !void {
        var waited: u32 = 0;
        while (true) : (waited += 10) {
            {
                self.lock.lock();
                defer self.lock.unlock();
                if (self.controls[at] >= n) return;
            }
            if (waited >= ms) return error.Timeout;
            try std.Io.sleep(testing.io, .fromMilliseconds(10), .awake);
        }
    }

    /// Whether a data connection of the address `at` was opened with `ticket`.
    fn sent(self: *PortFake, at: usize, ticket: [16]u8) bool {
        for (self.sentTickets(at)) |kept| if (std.mem.eql(u8, &kept, &ticket)) return true;
        return false;
    }

    /// The tickets the address `at`'s data connections were opened with, first to last
    /// (the first `ticket_most`; `data_len` says how many there were).
    fn sentTickets(self: *PortFake, at: usize) []const [16]u8 {
        self.lock.lock();
        defer self.lock.unlock();
        return self.data[at][0..@min(self.data_len[at], ticket_most)];
    }

    fn recordData(self: *PortFake, at: usize, frame: []const u8) void {
        if (frame.len < 17) return;
        self.lock.lock();
        defer self.lock.unlock();
        const n = self.data_len[at];
        self.data_len[at] = n + 1;
        if (n < ticket_most) {
            self.data[at][n] = frame[1..17].*;
            self.kinds[at][n] = frame[0];
        }
    }

    /// The kinds of the data connections of the address `at`, as `sentTickets` lists them.
    fn sentKinds(self: *PortFake, at: usize) []const u8 {
        self.lock.lock();
        defer self.lock.unlock();
        return self.kinds[at][0..@min(self.data_len[at], ticket_most)];
    }

    /// How many data connections of either address were opened with a token (resumed).
    fn resumes(self: *PortFake) usize {
        var total: usize = 0;
        for (0..2) |at| {
            for (self.sentKinds(at)) |kind| {
                if (kind == protocol.data_resume) total += 1;
            }
        }
        return total;
    }

    /// One data connection of the address `at` (`serveOn`). A download's hello is recorded
    /// and the connection closed. A stream's hello is answered with a welcome whose
    /// resume token tells the address, and the connection is held until the core closes
    /// it; a resume is recorded and refused, so that the stream starts over.
    fn serveData(self: *PortFake, wire: *RexWire, at: usize, first: []const u8) !void {
        self.recordData(at, first);
        if (first.len < 17) return;
        if (first[0] != protocol.data_hello) return sendFrame(wire, binary, &.{ protocol.data_reject, 1 });
        if (std.mem.eql(u8, first[1..17], &ticketBytes(self.downloads[at]))) return;
        var welcome: [32]u8 = @splat(0);
        welcome[0] = protocol.data_welcome;
        @memset(welcome[1..17], self.resume_marks[at]);
        std.mem.writeInt(u32, welcome[20..24], 60_000, .little);
        std.mem.writeInt(u64, welcome[24..32], 1, .little);
        try sendFrame(wire, binary, &welcome);
        while (true) wire.fill() catch return;
    }

    fn noteEnded(self: *PortFake, at: usize) void {
        self.lock.lock();
        self.ended[at] = true;
        self.lock.unlock();
    }

    /// Wait up to `ms` for the `.mute` address `at`'s connection to be closed.
    fn waitEnded(self: *PortFake, at: usize, ms: u32) !void {
        var waited: u32 = 0;
        while (true) : (waited += 5) {
            {
                self.lock.lock();
                defer self.lock.unlock();
                if (self.ended[at]) return;
            }
            if (waited >= ms) return error.Timeout;
            try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
        }
    }

    /// One control request answered, by the address `at`'s server: a bootstrap (with
    /// `sessions`), a ticket of the address for `data.connect` and for a download, and
    /// nothing for the rest.
    fn answer(self: *PortFake, wire: *RexWire, at: usize, request: []const u8) !void {
        const Request = struct { id: []const u8 = "", method: []const u8 = "" };
        const parsed = try std.json.parseFromSlice(Request, testing.allocator, request, .{ .ignore_unknown_fields = true });
        defer parsed.deinit();
        const method = parsed.value.method;
        const id = parsed.value.id;
        var view: [1024]u8 = undefined;
        var reply: [4096]u8 = undefined;
        const text = if (!std.mem.eql(u8, method, protocol.methods.bootstrap))
            try std.fmt.bufPrint(&reply, "{{\"type\":\"response\",\"id\":\"{s}\",\"payload\":{{}}}}", .{id})
        else if (!self.sessions)
            try std.fmt.bufPrint(&reply, "{{\"type\":\"response\",\"id\":\"{s}\",\"payload\":{{\"attach_all\":{{\"sessions\":[]}},\"selected_session\":null,\"data_tickets\":[]}}}}", .{id})
        else
            try std.fmt.bufPrint(&reply, "{{\"type\":\"response\",\"id\":\"{s}\",\"payload\":{{\"attach_all\":{{\"sessions\":[{{\"session_id\":\"session:a\",\"label\":\"a\"}}]}},\"attached_sessions\":[{{\"session\":{{\"session_id\":\"session:a\",\"label\":\"a\"}},\"view\":{s}}}],\"data_tickets\":[{{\"block_id\":\"{s}\",\"ticket\":\"{s}\"}}]}}}}", .{ id, try sizeView(&view, 1, null), term_block, self.tickets[at] });
        const with_ticket = std.mem.eql(u8, method, protocol.methods.dataConnect) or std.mem.eql(u8, method, protocol.methods.downloadBegin);
        if (!with_ticket) return wire.sendText(text);
        const issued = if (std.mem.eql(u8, method, protocol.methods.dataConnect)) self.tickets[at] else self.downloads[at];
        try wire.sendText(try std.fmt.bufPrint(&reply, "{{\"type\":\"response\",\"id\":\"{s}\",\"payload\":{{\"ticket\":\"{s}\",\"expires_in_ms\":60000,\"path\":\"/tmp/x\",\"name\":\"x\",\"size\":1,\"version\":\"v\"}}}}", .{ id, issued }));
    }

    fn dial(ctx: ?*anyopaque, _: []const u8, port: u16, _: u32) anyerror!?std.posix.fd_t {
        const self: *PortFake = @ptrCast(@alignCast(ctx.?));
        const at: usize = if (port == later_port) 1 else 0;
        self.lock.lock();
        defer self.lock.unlock();
        if (self.asked_len < self.asked.len) {
            self.asked[self.asked_len] = port;
            self.asked_len += 1;
        }
        switch (self.what[at]) {
            .closed => return error.ConnectionRefused,
            .rex, .mute => {
                const fds = try socketPair();
                errdefer _ = std.c.close(fds[0]);
                const thread = std.Thread.spawn(.{}, serveControl, .{ fds[1], self, at }) catch |err| {
                    _ = std.c.close(fds[1]);
                    return err;
                };
                for (&self.servers) |*slot| {
                    if (slot.* == null) {
                        slot.* = thread;
                        return fds[0];
                    }
                }
                thread.detach();
                return fds[0];
            },
            .silent => {
                const fds = try socketPair();
                if (self.silent_peers[at]) |old| _ = std.c.close(old);
                self.silent_peers[at] = fds[1];
                return fds[0];
            },
        }
    }

    /// Joins the servers and closes the silent ends. After the core is destroyed: each
    /// server holds its connection until the core closes it.
    fn finish(self: *PortFake) void {
        self.lock.lock();
        const servers = self.servers;
        self.servers = .{ null, null, null, null };
        const silent = self.silent_peers;
        self.silent_peers = .{ null, null };
        self.lock.unlock();
        for (silent) |peer| {
            if (peer) |fd| _ = std.c.close(fd);
        }
        for (servers) |server| if (server) |thread| thread.join();
    }
};

/// Wait up to `ms` for the core to have published the status `connected`.
fn waitConnected(recorder: *Recorder, ms: u32) !void {
    var waited: u32 = 0;
    while (!recorder.sawStatus("connected")) : (waited += 10) {
        if (waited >= ms) return error.Timeout;
        try std.Io.sleep(testing.io, .fromMilliseconds(10), .awake);
    }
}

/// What `core` keeps for the remote: the address the control connection reached, and the
/// tokens by the address that issued each (both copied into `arena`; the tokens as text).
fn reachedAndTokens(core: *Core, arena: std.mem.Allocator) !struct { reached: ?[]const u8, tokens: ?[]const u8 } {
    core.lock.lock();
    defer core.lock.unlock();
    return .{
        .reached = if (core.reached) |reached| try arena.dupe(u8, reached) else null,
        .tokens = if (core.token) |tokens| try arena.dupe(u8, tokens) else null,
    };
}

const own_address = "http://127.0.0.1";
const later_address = "http://127.0.0.1:17297";

test "Core: an address that names no port reaches Rex on its second address, which gets its own token alone" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    var fake: PortFake = .{ .what = .{ .closed, .rex }, .token = "synthetic-issued-on-17297" };
    defer fake.finish();
    const own_tokens = try tokens_mod.with(testing.allocator, null, own_address, "synthetic-own");
    defer testing.allocator.free(own_tokens);
    const tokens = try tokens_mod.with(testing.allocator, own_tokens, later_address, "synthetic-17297");
    defer testing.allocator.free(tokens);
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    core.connect(own_address, tokens);

    try waitConnected(&recorder, 5000);
    try testing.expectEqualSlices(u16, &.{ own_port, later_port }, fake.askedPorts());
    // The hello on the second address carried that address's token, and no other.
    const hello = try fake.helloAt(1, a);
    try testing.expect(std.mem.indexOf(u8, hello, "\"reconnect_token\":\"synthetic-17297\"") != null);
    try testing.expect(std.mem.indexOf(u8, hello, "synthetic-own") == null);
    try testing.expectEqual(@as(usize, 0), (try fake.helloAt(0, a)).len);

    // The welcome's token is handed over for the address that issued it, and kept for it:
    // the next connection to either address carries what that address's server issued.
    try testing.expectEqual(@as(usize, 1), recorder.tokens);
    try testing.expectEqualStrings(later_address, recorder.token_notes.items[0].address);
    try testing.expectEqualStrings("synthetic-issued-on-17297", recorder.token_notes.items[0].token);
    const kept = try reachedAndTokens(core, a);
    try testing.expectEqualStrings(later_address, kept.reached.?);
    const own_kept = (try tokens_mod.get(testing.allocator, kept.tokens, own_address)).?;
    defer testing.allocator.free(own_kept);
    try testing.expectEqualStrings("synthetic-own", own_kept);
    const later_kept = (try tokens_mod.get(testing.allocator, kept.tokens, later_address)).?;
    defer testing.allocator.free(later_kept);
    try testing.expectEqualStrings("synthetic-issued-on-17297", later_kept);
}

test "Core: Rex on the first address is kept at once, with that address's token, and the next is not asked" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    var fake: PortFake = .{ .what = .{ .rex, .rex }, .token = "synthetic-issued-on-own" };
    defer fake.finish();
    const own_tokens = try tokens_mod.with(testing.allocator, null, own_address, "synthetic-own");
    defer testing.allocator.free(own_tokens);
    const tokens = try tokens_mod.with(testing.allocator, own_tokens, later_address, "synthetic-17297");
    defer testing.allocator.free(tokens);
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    core.connect(own_address, tokens);

    try waitConnected(&recorder, 5000);
    try testing.expectEqualSlices(u16, &.{own_port}, fake.askedPorts());
    // The hello carried the token of the remote's own address, and no other.
    const hello = try fake.helloAt(0, a);
    try testing.expect(std.mem.indexOf(u8, hello, "\"reconnect_token\":\"synthetic-own\"") != null);
    try testing.expect(std.mem.indexOf(u8, hello, "synthetic-17297") == null);
    try testing.expectEqual(@as(usize, 0), (try fake.helloAt(1, a)).len);
    try testing.expectEqual(@as(usize, 1), recorder.tokens);
    try testing.expectEqualStrings(own_address, recorder.token_notes.items[0].address);
    try testing.expectEqualStrings("synthetic-issued-on-own", recorder.token_notes.items[0].token);
    const kept = try reachedAndTokens(core, a);
    try testing.expectEqualStrings(own_address, kept.reached.?);
}

test "Core: a first address that says nothing gives way to the second within the one timeout" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    var fake: PortFake = .{ .what = .{ .silent, .rex }, .token = "synthetic-issued-on-17297" };
    defer fake.finish();
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    const started = ds.nowMs(testing.io);
    core.connect(own_address, null);
    try waitConnected(&recorder, 5000);
    const waited = ds.nowMs(testing.io) - started;

    // Not before the first address's share of the time (half the timeout), and well within
    // two timeouts.
    try testing.expect(waited >= 150 and waited < 1000);
    try testing.expectEqualSlices(u16, &.{ own_port, later_port }, fake.askedPorts());
    const kept = try reachedAndTokens(core, a);
    try testing.expectEqualStrings(later_address, kept.reached.?);
}

test "Core: a data stream dials the address the control connection reached, and no other" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var fake: PortFake = .{ .what = .{ .closed, .rex }, .token = "synthetic-issued-on-17297" };
    defer fake.finish();
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    core.connect(own_address, null);
    try waitConnected(&recorder, 5000);

    // A terminal block with a ticket: its stream dials at once, to the address that answered.
    try bootstrapWithTicket(core);
    try fake.waitAsked(3, 5000);
    try testing.expectEqualSlices(u16, &.{ own_port, later_port, later_port }, fake.askedPorts()[0..3]);
}

test "Core: when no address answers, the failure noted is the last address's, and nothing is reached" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    var fake: PortFake = .{ .what = .{ .closed, .closed } };
    defer fake.finish();
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    core.connect(own_address, null);
    try recorder.waitErrors(1, 5000);
    const first = try recorder.errorAt(a, 0);
    try testing.expectEqualStrings("connect_failed", first.code);
    try testing.expectEqualStrings("could not reach the server (ConnectionRefused)", first.message);
    try testing.expectEqualSlices(u16, &.{ own_port, later_port }, fake.askedPorts()[0..2]);
    const kept = try reachedAndTokens(core, a);
    try testing.expect(kept.reached == null);
}

/// Wait up to `ms` until the control connection of `core` reaches `address`.
fn waitReached(core: *Core, address: []const u8, ms: u32) !void {
    var waited: u32 = 0;
    while (true) : (waited += 10) {
        {
            core.lock.lock();
            defer core.lock.unlock();
            const reached = core.reached orelse "";
            if (std.mem.eql(u8, reached, address)) return;
        }
        if (waited >= ms) return error.Timeout;
        try std.Io.sleep(testing.io, .fromMilliseconds(10), .awake);
    }
}

/// Ends the control connection of `core` as a lost link does (its socket is shut down):
/// the core connects again.
fn dropControl(core: *Core) void {
    core.lock.lock();
    defer core.lock.unlock();
    if (core.ws) |w| if (w.conn) |conn| conn.shutdown();
}

/// Wait up to `ms` until the control connection of `core` has its bootstrap done
/// (`Core.ready`): requests are answered from then on.
fn waitReady(core: *Core, ms: u32) !void {
    var waited: u32 = 0;
    while (true) : (waited += 10) {
        {
            core.lock.lock();
            defer core.lock.unlock();
            if (core.ready) return;
        }
        if (waited >= ms) return error.Timeout;
        try std.Io.sleep(testing.io, .fromMilliseconds(10), .awake);
    }
}

/// Set once `Core.destroy` returned on the helper thread of `destroyWithin`.
var destroy_done: std.atomic.Value(bool) = .init(false);

/// `core.destroy()` on a thread of its own: how long it took, within `ms`. Past that,
/// error.Timeout, and the thread is left alone (a destroy that does not return is what
/// the test is after).
fn destroyWithin(core: *Core, ms: u32) !u32 {
    destroy_done.store(false, .release);
    const Killer = struct {
        fn run(target: *Core) void {
            target.destroy();
            destroy_done.store(true, .release);
        }
    };
    const killer = try std.Thread.spawn(.{}, Killer.run, .{core});
    var waited: u32 = 0;
    while (!destroy_done.load(.acquire)) : (waited += 10) {
        if (waited >= ms) return error.Timeout;
        try std.Io.sleep(testing.io, .fromMilliseconds(10), .awake);
    }
    killer.join();
    return waited;
}

test "Core: a stream's ticket reaches the address that issued it alone, and follows the address the control connection reaches" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var fake: PortFake = .{ .what = .{ .closed, .rex }, .sessions = true, .token = "synthetic-issued-on-17297" };
    defer fake.finish();
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    core.connect(own_address, null);
    try waitConnected(&recorder, 5000);
    // The bootstrap of the second address carried its own ticket for the terminal: the
    // stream's hello has it, and goes to that address alone.
    try fake.waitTicket(1, ticketBytes(later_ticket), 5000);

    // The remote answers on the first address from now on, and the link is lost. The
    // stream asks the new control connection for a ticket, and dials that connection's
    // address with it: the ticket of an address never reaches the other.
    fake.set(.{ .rex, .rex });
    dropControl(core);
    try waitReached(core, own_address, 8000);
    try fake.waitTicket(0, ticketBytes(own_ticket), 10000);
    try expectIssuedBy(&fake, 0);
    try expectIssuedBy(&fake, 1);
}

/// Every data connection of the address `at` carried what that address's servers issue and
/// nothing else: their stream ticket (`data.connect`, the view), their resume token, or
/// their download ticket.
fn expectIssuedBy(fake: *PortFake, at: usize) !void {
    const marks = [_][16]u8{ ticketBytes(fake.tickets[at]), @splat(fake.resume_marks[at]), ticketBytes(fake.downloads[at]) };
    for (fake.sentTickets(at)) |kept| {
        var issued = false;
        for (marks) |mark| {
            if (std.mem.eql(u8, &kept, &mark)) issued = true;
        }
        if (!issued) {
            std.debug.print("a data connection of address {d} carried what another address issued\n", .{at});
            return error.TestUnexpectedResult;
        }
    }
    // Every data connection is among those checked.
    try testing.expect(fake.data_len[at] <= ticket_most);
}

/// The first byte of an unmasked binary WebSocket frame (fin, opcode 2).
const binary: u8 = 0x82;

/// One unmasked frame: `first` is its first byte.
fn sendFrame(wire: *RexWire, first: u8, payload: []const u8) !void {
    var header: [4]u8 = .{ first, 0, 0, 0 };
    if (payload.len < 126) {
        header[1] = @intCast(payload.len);
        try wire.writeAll(header[0..2]);
    } else {
        header[1] = 126;
        std.mem.writeInt(u16, header[2..4], @intCast(payload.len), .big);
        try wire.writeAll(&header);
    }
    try wire.writeAll(payload);
}

/// As the core does for a link that may have died: the stream of `block` drops its
/// connection and reconnects now (`DataStream.restart`).
fn restartStream(core: *Core, block: []const u8) void {
    core.lock.lock();
    defer core.lock.unlock();
    if (core.entries.get(block)) |entry| if (entry.stream) |stream| stream.restart();
}

test "Core: a stream resumes with its token on the address that issued it, and starts over on the address the control connection reaches" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var fake: PortFake = .{ .what = .{ .closed, .rex }, .sessions = true, .token = "synthetic-issued-on-17297" };
    defer fake.finish();
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    core.connect(own_address, null);
    try waitConnected(&recorder, 5000);
    // The stream's hello reaches the second address, which answers a resume token of its
    // own. The stream has it well before the remote moves.
    try fake.waitTicket(1, ticketBytes(later_ticket), 5000);
    try std.Io.sleep(testing.io, .fromMilliseconds(500), .awake);

    // The remote answers on the first address from now on, and the link is lost. The
    // stream still holds its connection to the second address: resumed, it resumes there,
    // with that address's token. Refused, it starts over with a ticket of the new control
    // connection, which goes to that connection's address.
    fake.set(.{ .rex, .rex });
    dropControl(core);
    try waitReached(core, own_address, 8000);
    try waitReady(core, 8000);
    // The core restarts the pane's stream for the new control connection: made sure it resumed.
    var tries: u32 = 0;
    while (fake.resumes() == 0 and tries < 3) : (tries += 1) {
        try std.Io.sleep(testing.io, .fromMilliseconds(200), .awake);
        restartStream(core, term_block);
    }
    try fake.waitTicket(0, ticketBytes(own_ticket), 10000);

    // A resume was made, and every data connection carried what its address's servers issue.
    try testing.expect(fake.resumes() > 0);
    try expectIssuedBy(&fake, 0);
    try expectIssuedBy(&fake, 1);
}

/// An allocator over another that refuses every allocation of `refused` bytes while
/// `armed`: what fails then is the memory for something of that size, as the address a
/// connection reached.
const SizeRefuser = struct {
    backing: std.mem.Allocator,
    refused: usize,
    armed: std.atomic.Value(bool) = .init(false),
    refusals: std.atomic.Value(usize) = .init(0),

    fn allocator(self: *SizeRefuser) std.mem.Allocator {
        return .{ .ptr = self, .vtable = &.{ .alloc = SizeRefuser.alloc, .resize = SizeRefuser.resize, .remap = SizeRefuser.remap, .free = SizeRefuser.free } };
    }

    fn alloc(ctx: *anyopaque, len: usize, alignment: std.mem.Alignment, ret_addr: usize) ?[*]u8 {
        const self: *SizeRefuser = @ptrCast(@alignCast(ctx));
        if (self.armed.load(.acquire) and len == self.refused) {
            _ = self.refusals.fetchAdd(1, .monotonic);
            return null;
        }
        return self.backing.rawAlloc(len, alignment, ret_addr);
    }

    fn resize(ctx: *anyopaque, memory: []u8, alignment: std.mem.Alignment, new_len: usize, ret_addr: usize) bool {
        const self: *SizeRefuser = @ptrCast(@alignCast(ctx));
        return self.backing.rawResize(memory, alignment, new_len, ret_addr);
    }

    fn remap(ctx: *anyopaque, memory: []u8, alignment: std.mem.Alignment, new_len: usize, ret_addr: usize) ?[*]u8 {
        const self: *SizeRefuser = @ptrCast(@alignCast(ctx));
        return self.backing.rawRemap(memory, alignment, new_len, ret_addr);
    }

    fn free(ctx: *anyopaque, memory: []u8, alignment: std.mem.Alignment, ret_addr: usize) void {
        const self: *SizeRefuser = @ptrCast(@alignCast(ctx));
        self.backing.rawFree(memory, alignment, ret_addr);
    }
};

test "Core: a download ticket goes to the address that issued it, whatever the control connection reaches later" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var fake: PortFake = .{ .what = .{ .closed, .rex }, .sessions = true, .token = "synthetic-issued-on-17297" };
    defer fake.finish();
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    core.connect(own_address, null);
    try waitConnected(&recorder, 5000);
    const generation = core.downloadGeneration();
    const begun = try core.downloadBegin(testing.allocator, term_block, "/tmp/x", null, generation);
    defer testing.allocator.free(begun);
    // The ticket the second address's server issued, which reaches that address alone.
    try testing.expect(std.mem.indexOf(u8, begun, later_download) != null);
    _ = core.downloadFetch(later_download, -1, null, generation) catch {};
    try fake.waitCount(1, ticketBytes(later_download), 1, 5000);
    // A ticket no connection here issued goes nowhere.
    try testing.expectError(error.Canceled, core.downloadFetch(stranger_ticket, -1, null, generation));
    try core.downloadRelease(stranger_ticket, generation);

    // The link is lost and the remote answers on the first address from now on: the
    // ticket the second address issued still goes there, and nowhere else.
    fake.set(.{ .rex, .rex });
    dropControl(core);
    try fake.waitControls(0, 1, 8000);
    try waitReached(core, own_address, 8000);
    try waitReady(core, 8000);
    _ = core.downloadFetch(later_download, -1, null, generation) catch {};
    try fake.waitCount(1, ticketBytes(later_download), 2, 5000);
    // A download asked now gets the new connection's ticket, and it goes to its address.
    const again = try core.downloadBegin(testing.allocator, term_block, "/tmp/x", null, generation);
    defer testing.allocator.free(again);
    try testing.expect(std.mem.indexOf(u8, again, own_download) != null);
    _ = core.downloadFetch(own_download, -1, null, generation) catch {};
    try fake.waitTicket(0, ticketBytes(own_download), 5000);

    // No ticket ever reached an address other than the one that issued it, and none that
    // nobody issued.
    try expectIssuedBy(&fake, 0);
    try expectIssuedBy(&fake, 1);
    try testing.expect(!fake.sent(0, ticketBytes(stranger_ticket)) and !fake.sent(1, ticketBytes(stranger_ticket)));
}

test "Core: asked to connect again, or reconnected to the same address, a download ticket keeps going to the address that issued it" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var fake: PortFake = .{ .what = .{ .closed, .rex }, .sessions = true, .token = "synthetic-issued-on-17297" };
    defer fake.finish();
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    core.connect(own_address, null);
    try waitConnected(&recorder, 5000);
    const generation = core.downloadGeneration();
    const begun = try core.downloadBegin(testing.allocator, term_block, "/tmp/x", null, generation);
    defer testing.allocator.free(begun);
    try testing.expect(std.mem.indexOf(u8, begun, later_download) != null);
    _ = core.downloadFetch(later_download, -1, null, generation) catch {};
    try fake.waitCount(1, ticketBytes(later_download), 1, 5000);

    // Asked to connect to the same remote again: nothing is reached until the new
    // connection answered. The ticket still goes where it was issued, never to the
    // address without a port.
    core.connect(own_address, null);
    _ = core.downloadFetch(later_download, -1, null, generation) catch {};
    try fake.waitCount(1, ticketBytes(later_download), 2, 5000);
    try fake.waitControls(1, 2, 8000);
    try waitReady(core, 8000);

    // A reconnect to the same address, as before #632: the ticket is used as it was.
    dropControl(core);
    try fake.waitControls(1, 3, 8000);
    try waitReady(core, 8000);
    _ = core.downloadFetch(later_download, -1, null, generation) catch {};
    try fake.waitCount(1, ticketBytes(later_download), 3, 5000);
    try testing.expect(!fake.sent(0, ticketBytes(later_download)));
}

test "Core: without memory for the address that issued a download ticket, the ticket opens no connection" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var fake: PortFake = .{ .what = .{ .closed, .rex }, .sessions = true, .token = "synthetic-issued-on-17297" };
    defer fake.finish();
    // Allocations of the reached address's size are refused from the download on.
    var refusing = SizeRefuser{ .backing = testing.allocator, .refused = later_address.len };
    const core = try Core.create(refusing.allocator(), recorder.host(), fake.net(), 1);
    defer core.destroy();

    core.connect(own_address, null);
    try waitConnected(&recorder, 5000);
    const generation = core.downloadGeneration();
    refusing.armed.store(true, .release);
    defer refusing.armed.store(false, .release);
    const begun = try core.downloadBegin(testing.allocator, term_block, "/tmp/x", null, generation);
    defer testing.allocator.free(begun);
    // The app got the server's ticket. The core could not keep the address that issued
    // it, so the ticket is sent nowhere.
    try testing.expect(std.mem.indexOf(u8, begun, later_download) != null);
    try testing.expect(refusing.refusals.load(.acquire) > 0);
    try testing.expectError(error.Canceled, core.downloadFetch(later_download, -1, null, generation));
    try core.downloadRelease(later_download, generation);
    try testing.expect(!fake.sent(1, ticketBytes(later_download)));
}

test "Core: without memory for the address a connection reached, it is not served" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    var fake: PortFake = .{ .what = .{ .closed, .rex }, .token = "synthetic-issued-on-17297" };
    defer fake.finish();
    // Every allocation of the address's size fails: the one that would keep where the
    // connection reached.
    var refusing = SizeRefuser{ .backing = testing.allocator, .refused = later_address.len, .armed = .init(true) };
    const core = try Core.create(refusing.allocator(), recorder.host(), fake.net(), 1);
    defer core.destroy();

    core.connect(own_address, null);
    try recorder.waitErrors(1, 5000);
    const first = try recorder.errorAt(arena.allocator(), 0);
    try testing.expectEqualStrings("connect_failed", first.code);
    try testing.expectEqualStrings("out of memory", first.message);
    try testing.expect(refusing.refusals.load(.acquire) > 0);
    // No connection is served and no address is reached: nothing dials with a ticket of
    // this connection.
    core.lock.lock();
    const served = core.ws != null or core.reached != null;
    core.lock.unlock();
    try testing.expect(!served);
    try testing.expect(!recorder.sawStatus("connected"));
}

test "Core: a destroy while an address says nothing after the hello is obeyed at once" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    // One address (it names its port), which is greeted and never answers: nothing ends
    // the wait for the welcome but the core itself.
    var fake: PortFake = .{ .what = .{ .closed, .mute } };
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    core.connect(later_address, null);
    try fake.waitHello(1, 5000);
    const waited = destroyWithin(core, 3000) catch |err| {
        // Not returned: the core and its servers are left alone, as they would be.
        return err;
    };
    try testing.expect(waited < 1000);
    fake.finish();
}

test "Core: a connect while an address says nothing after the hello ends that greeting, and the new one reaches its address" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var fake: PortFake = .{ .what = .{ .closed, .mute } };
    defer fake.finish();
    const core = try Core.create(testing.allocator, recorder.host(), fake.net(), 1);
    defer core.destroy();

    core.connect(later_address, null);
    try fake.waitHello(1, 5000);
    // Another address of the remote, whose first port answers at once.
    fake.set(.{ .rex, .mute });
    core.connect(own_address, null);
    try waitReached(core, own_address, 5000);
    // The greeting that was replaced is closed, not left until it would time out.
    try fake.waitEnded(1, 1000);
}

test "Core: commands without a connection report errors and settings apply" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();

    // Settings never need the server and never fail.
    core.command("{\"op\":\"setting\",\"key\":\"fontSize\",\"value\":15}");
    core.command("{\"op\":\"setting\",\"key\":\"paneStyle\",\"value\":\"cards\"}");
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try testing.expectEqual(@as(f32, 15), core.font_sp);

    core.command("{\"op\":\"newWindow\"}");
    core.command("{\"op\":\"newSession\"}");
    core.command("{\"op\":\"bogus\"}");
    core.command("not json");
    try testing.expectEqual(@as(usize, 4), recorder.errors.items.len);
    try testing.expectEqualStrings("not_connected", recorder.errors.items[0]);
    try testing.expectEqualStrings("not_connected", recorder.errors.items[1]);
    try testing.expectEqualStrings("bad_request", recorder.errors.items[2]);
    try testing.expectEqualStrings("bad_request", recorder.errors.items[3]);
}

test "Core: the text contrast setting reaches every pane, and a pane made later takes it (#653)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try withTwoTerminals(&recorder);
    defer core.destroy();

    // On, as the app's switch is by default; off, every pane hears it.
    for ([_][]const u8{ term_block, "block:u" }) |block| try testing.expect(core.entries.get(block).?.pane.text_contrast);
    core.command("{\"op\":\"setting\",\"key\":\"textContrast\",\"value\":false}");
    for ([_][]const u8{ term_block, "block:u" }) |block| try testing.expect(!core.entries.get(block).?.pane.text_contrast);

    // Session b is attached and followed; shown, each of its blocks is a pane made now.
    try answerAttach(core, try viewOfB(a, 3));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try viewOfB(a, 3));
    core.selectSession("session:b");
    for ([_][]const u8{ "block:b1", "block:b2", "block:b3", "block:b4" }) |block| {
        try testing.expect(hasPane(core, block));
        try testing.expect(!core.entries.get(block).?.pane.text_contrast);
    }

    // A value that is not a yes or a no changes nothing; on again, every pane hears it.
    core.command("{\"op\":\"setting\",\"key\":\"textContrast\",\"value\":\"off\"}");
    try testing.expect(!core.text_contrast);
    core.command("{\"op\":\"setting\",\"key\":\"textContrast\",\"value\":true}");
    try testing.expect(core.text_contrast);
    for ([_][]const u8{ "block:b1", "block:b2", "block:b3", "block:b4" }) |block| try testing.expect(core.entries.get(block).?.pane.text_contrast);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: detach without a connection clears the selection" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();

    core.selectSession("session:a");
    try testing.expectEqualStrings("session:a", try recorder.lastString(arena.allocator(), "session"));
    core.command("{\"op\":\"park\"}");
    try testing.expect(try recorder.lastValue(arena.allocator(), "session") == .null);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

// ------------------------------------------- core handlers without a server
//
// Seam: `Core.receive` feeds control message text through the receive loop's own
// dispatch (`handleIncoming` → `handleResponse`/`handleEvent`). The test registers the
// bootstrap request in `pending` itself, as `serve` does after the welcome; every later
// request is queued by the core in `outbox` (no writer thread runs without a link).

/// A core that took a bootstrap answer with sessions `session:a` and `session:b` and no
/// panes. `selected_session` is null, so the core picks `session:a` itself.
fn bootstrapped(recorder: *Recorder) !*Core {
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    errdefer core.destroy();
    const id = registerBootstrap(core);
    try receiveFmt(core,
        \\{{"type":"response","id":"{d}","payload":{{"attach_all":{{"sessions":[
        \\{{"session_id":"session:a","label":"a"}},{{"session_id":"session:b","label":"b"}}]}},
        \\"selected_session":null,"data_tickets":[]}}}}
    , .{id});
    return core;
}

test "window transfer needs a connection at revision 22, whatever Velo announces (#624)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();

    const bootstrap = "{\"attach_all\":{\"sessions\":[{\"session_id\":\"session:a\",\"label\":\"a\"}]}}";
    // The welcome is lowered to the server's revision: 21 below the gate, 22 on it, 31 and 37 above.
    for ([_]struct { i64, bool }{ .{ 21, false }, .{ 22, true }, .{ 31, true }, .{ 37, true } }) |case| {
        core.lock.lock();
        core.linkEnded();
        core.lock.unlock();
        try receiveFmt(core,
            \\{{"type":"welcome","protocol":"rex.control.v1","client":{{"id":"client:me"}},"api_revision":{d},"api_server_revision":{d}}}
        , .{ case[0], case[0] });
        try answer(core, registerBootstrap(core), bootstrap);
        try testing.expectEqual(case[0], (try recorder.lastValue(a, "controlApiRevision")).integer);
        try testing.expectEqual(case[1], (try recorder.lastValue(a, "canTransferWindow")).bool);
    }
}

/// Register a `session.bootstrap` request the way `serve` does; returns its id.
fn registerBootstrap(core: *Core) u64 {
    core.lock.lock();
    defer core.lock.unlock();
    const id = core.next_id;
    core.next_id += 1;
    core.pending.put(core.gpa, id, .bootstrap) catch unreachable;
    return id;
}

test "server diagnostics follow the current welcome and never require a version reply to connect" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();

    const bootstrap = "{\"attach_all\":{\"sessions\":[{\"session_id\":\"session:a\",\"label\":\"a\"}]}}";
    core.receive(
        \\{"type":"welcome","protocol":"rex.control.v1","client":{"id":"client:me"},"api_revision":22,"api_server_revision":31}
    );
    try answer(core, registerBootstrap(core), bootstrap);
    try testing.expectEqualStrings("connected", try recorder.lastString(a, "status"));
    try testing.expectEqual(@as(i64, 22), (try recorder.lastValue(a, "controlApiRevision")).integer);
    try testing.expect(try recorder.lastValue(a, "serverVersion") == .null);
    try testing.expect(try recorder.lastValue(a, "serverCommit") == .null);
    try testing.expect(try recorder.lastValue(a, "serverApiRevision") == .null);
    try testing.expect(try recorder.lastValue(a, "serverPlatform") == .null);
    // What every server checked answers (#620): its commit, its own API revision and its platform too.
    try answer(core, try requestId(core, protocol.methods.serverVersion, ""),
        \\{"rex_version":"1.0.1","platform":"darwin_arm64","commit":"fd6318a2a8b1aeb29f554dc25d55aaaa8febbdb0","built_at":"2026-12-03T16:50:04Z","dirty":false,"api_revision":31}
    );
    try testing.expectEqualStrings("1.0.1", try recorder.lastString(a, "serverVersion"));
    try testing.expectEqualStrings("fd6318a2a8b1aeb29f554dc25d55aaaa8febbdb0", try recorder.lastString(a, "serverCommit"));
    try testing.expectEqualStrings("darwin_arm64", try recorder.lastString(a, "serverPlatform"));
    try testing.expectEqual(@as(i64, 31), (try recorder.lastValue(a, "serverApiRevision")).integer);
    // The negotiated revision is the one Velo sent, not the server's.
    try testing.expectEqual(@as(i64, 22), (try recorder.lastValue(a, "controlApiRevision")).integer);

    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    core.receive(
        \\{"type":"welcome","protocol":"rex.control.v1","client":{"id":"client:me"},"api_server_revision":18}
    );
    try answer(core, registerBootstrap(core), bootstrap);
    const version_request = try requestId(core, protocol.methods.serverVersion, "");
    try answerError(core, version_request, "method_not_found");
    try testing.expect(try recorder.lastValue(a, "serverVersion") == .null);
    try testing.expect(try recorder.lastValue(a, "serverCommit") == .null);
    try testing.expect(try recorder.lastValue(a, "serverApiRevision") == .null);
    try testing.expect(try recorder.lastValue(a, "serverPlatform") == .null);
    try testing.expect(try recorder.lastValue(a, "controlApiRevision") == .null);
    try testing.expectEqualStrings("connected", try recorder.lastString(a, "status"));
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 0), recorder.errorCount());
}

fn receiveFmt(core: *Core, comptime fmt: []const u8, args: anytype) !void {
    const text = try std.fmt.allocPrint(testing.allocator, fmt, args);
    defer testing.allocator.free(text);
    core.receive(text);
    try expectAwaitedHeld(core);
}

/// The requests the core times (`Core.awaited`) are its marks' (#613): each is on its way
/// (`Core.pending`) for a mark that stands, and each mark that stands has its one. A time
/// that outlived its mark would wake the writer, ask for the list and give up a request
/// nothing waits for; a mark without one would wait for a lost answer for ever. Checked
/// after every message a test hands the core (`receiveFmt`) and every writer's turn
/// (`watchAt`).
fn expectAwaitedHeld(core: *Core) !void {
    if (awaitedBroken(core)) |why| {
        std.debug.print("awaited: {s}\n", .{why});
        return error.AwaitedNotHeld;
    }
}

/// What breaks `expectAwaitedHeld`, if anything.
fn awaitedBroken(core: *Core) ?[]const u8 {
    core.lock.lock();
    defer core.lock.unlock();
    var views: usize = 0;
    for (core.awaited.keys(), core.awaited.values()) |id, wait| {
        if (wait.id != id) return "a time under another request's id";
        const p = core.pending.get(id) orelse return "a time of a request not on its way";
        switch (p) {
            .view => |gen| {
                if (gen != core.select_gen or !core.view_inflight) return "a time of a view request nothing waits for";
                views += 1;
            },
            .attach => |session| {
                const state = core.attached.get(session) orelse return "a time of an attach of a session forgotten";
                if (state != .asked) return "a time of an attach answered or given up";
            },
            .write => |serial| {
                const entry = entryWithSerial(core, serial) orelse return "a time of a write of a pane gone";
                if (!entry.write_inflight) return "a time of a write answered or given up";
            },
            .take => |serial| {
                const entry = entryWithSerial(core, serial) orelse return "a time of a take of a pane gone";
                if (!entry.size.take_inflight) return "a time of a take answered, given up or counted for nothing";
            },
            .lead_process, .lead_status => |serial| {
                const lead = leadWithSerial(core, serial) orelse return "a time of a read of a lead gone";
                const r = if (p == .lead_process) lead.process else lead.status;
                if (!r.inflight) return "a time of a lead's read answered or given up";
            },
            .lead_title => |q| {
                const lead = leadWithSerial(core, q.serial) orelse return "a time of a title read of a lead gone";
                if (!lead.title_refresh.inflight) return "a time of a lead's title read answered or given up";
            },
            .follow_view => |session| {
                const follow = core.follows.get(session) orelse return "a time of a view request of a session followed no more";
                if (!follow.inflight) return "a time of a followed session's view request answered or given up";
            },
            else => return "a time of a request the core does not time",
        }
    }
    if (core.view_inflight and views != 1) return "a view request on its way without its one time";
    var it = core.attached.iterator();
    while (it.next()) |kv| {
        if (kv.value_ptr.* != .asked) continue;
        var n: usize = 0;
        for (core.awaited.keys()) |id| {
            const p = core.pending.get(id).?;
            if (p == .attach and std.mem.eql(u8, p.attach, kv.key_ptr.*)) n += 1;
        }
        if (n != 1) return "an attach on its way without its one time";
    }
    var entries = core.entries.valueIterator();
    while (entries.next()) |e| {
        if (e.*.write_inflight and timesOf(core, .write, e.*.serial) != 1) return "a write on its way without its one time";
        if (e.*.size.take_inflight and timesOf(core, .take, e.*.serial) != 1) return "a take on its way without its one time";
    }
    for ([_]*@TypeOf(core.leads){ &core.leads, &core.stashed, &core.beside }) |map| {
        var leads = map.valueIterator();
        while (leads.next()) |l| {
            const lead = l.*;
            if (lead.process.inflight and timesOf(core, .lead_process, lead.serial) != 1) return "a lead's process read without its one time";
            if (lead.status.inflight and timesOf(core, .lead_status, lead.serial) != 1) return "a lead's status read without its one time";
            if (lead.title_refresh.inflight and timesOf(core, .lead_title, lead.serial) != 1) return "a lead's title read without its one time";
        }
    }
    var follows = core.follows.valueIterator();
    while (follows.next()) |f| {
        if (!f.*.inflight) continue;
        var n: usize = 0;
        for (core.awaited.keys()) |id| {
            const p = core.pending.get(id) orelse continue;
            if (p == .follow_view and std.mem.eql(u8, p.follow_view, f.*.session)) n += 1;
        }
        if (n != 1) return "a followed session's view request without its one time";
    }
    // A late answer kept (#613): untimed, at most one of a view, and only while that view, or
    // that follow, is.
    var lates: usize = 0;
    var kept = core.pending.iterator();
    while (kept.next()) |kv| switch (kv.value_ptr.*) {
        .late_view => |gen| {
            lates += 1;
            if (core.awaited.contains(kv.key_ptr.*)) return "a late answer kept and timed";
            if (gen != core.select_gen or core.view == null) return "a late answer kept of a view gone";
        },
        .late_follow => |session| {
            if (core.awaited.contains(kv.key_ptr.*)) return "a late answer kept and timed";
            _ = core.follows.get(session) orelse return "a late answer kept of a session followed no more";
            var n: usize = 0;
            var others = core.pending.valueIterator();
            while (others.next()) |q| {
                if (q.* == .late_follow and std.mem.eql(u8, q.late_follow, session)) n += 1;
            }
            if (n != 1) return "two late answers kept of one followed session";
        },
        else => {},
    };
    if (lates > 1) return "two late answers kept of the shown session";
    return null;
}

/// How many late answers the core keeps (`Pending.late_view`, `late_follow`).
fn lateKept(core: *Core) usize {
    core.lock.lock();
    defer core.lock.unlock();
    var n: usize = 0;
    var it = core.pending.valueIterator();
    while (it.next()) |p| {
        if (p.* == .late_view or p.* == .late_follow) n += 1;
    }
    return n;
}

/// The lead block with `serial` (`Core.leads`, `stashed` or `beside`), under the core's lock.
fn leadWithSerial(core: *Core, serial: u64) ?@TypeOf(core.leads.get("").?) {
    for ([_]*@TypeOf(core.leads){ &core.leads, &core.stashed, &core.beside }) |map| {
        var it = map.valueIterator();
        while (it.next()) |l| if (l.*.serial == serial) return l.*;
    }
    return null;
}

/// The pane with `serial`, under the core's lock.
fn entryWithSerial(core: *Core, serial: u64) ?@TypeOf(core.entries.get("").?) {
    var it = core.entries.valueIterator();
    while (it.next()) |e| if (e.*.serial == serial) return e.*;
    return null;
}

/// How many timed requests of kind `tag` name `serial`, under the core's lock.
fn timesOf(core: *Core, comptime tag: anytype, serial: u64) usize {
    var n: usize = 0;
    for (core.awaited.keys()) |id| {
        const p = core.pending.get(id) orelse continue;
        if (p != tag) continue;
        const of = @field(p, @tagName(tag));
        if ((if (@TypeOf(of) == u64) of else of.serial) == serial) n += 1;
    }
    return n;
}

/// Id of the one pending request of kind `tag`; null when there is none.
fn pendingId(core: *Core, tag: anytype) !?u64 {
    core.lock.lock();
    defer core.lock.unlock();
    var found: ?u64 = null;
    var it = core.pending.iterator();
    while (it.next()) |kv| if (std.meta.activeTag(kv.value_ptr.*) == tag) {
        if (found != null) return error.SeveralPending;
        found = kv.key_ptr.*;
    };
    return found;
}

/// Id of the pending `session.attach` of the session the core shows. (The core also
/// asks to attach every other session it lists, so there may be several pending.)
fn shownAttachId(core: *Core) !u64 {
    core.lock.lock();
    defer core.lock.unlock();
    const shown = core.selected orelse return error.NoAttachRequest;
    var it = core.pending.iterator();
    while (it.next()) |kv| {
        if (kv.value_ptr.* == .attach and std.mem.eql(u8, kv.value_ptr.attach, shown)) return kv.key_ptr.*;
    }
    return error.NoAttachRequest;
}

/// Queued requests for `method`.
fn queued(core: *Core, method: []const u8) usize {
    core.lock.lock();
    defer core.lock.unlock();
    var buf: [64]u8 = undefined;
    const needle = std.fmt.bufPrint(&buf, "\"method\":\"{s}\"", .{method}) catch unreachable;
    var n: usize = 0;
    for (core.outbox.items) |text| {
        if (std.mem.find(u8, text, needle) != null) n += 1;
    }
    return n;
}

test "Core: a parked core shows no session on a session.list answer" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const core = try bootstrapped(&recorder);
    defer core.destroy();

    try testing.expectEqualStrings("connected", try recorder.lastStatus(arena.allocator()));
    try testing.expectEqualStrings("session:a", try recorder.lastString(arena.allocator(), "session"));
    // Both listed sessions are attached: the shown one and the other.
    try testing.expectEqual(@as(usize, 2), queued(core, "session.attach"));

    core.command("{\"op\":\"park\"}");
    try testing.expect(try recorder.lastValue(arena.allocator(), "session") == .null);
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));

    // A session event asks for the list; its answer must not pick a session. The new
    // session is attached, parked or not.
    core.receive("{\"type\":\"event\",\"seq\":2,\"payload\":{\"type\":\"session_created\",\"payload\":{\"session_id\":\"session:c\"}}}");
    const list_id = (try pendingId(core, .list)) orelse return error.NoListRequest;
    try receiveFmt(core,
        \\{{"type":"response","id":"{d}","payload":{{"sessions":[{{"session_id":"session:a","label":"a"}},
        \\{{"session_id":"session:b","label":"b"}},{{"session_id":"session:c","label":"c"}}]}}}}
    , .{list_id});
    try testing.expect(try recorder.lastValue(arena.allocator(), "session") == .null);
    try testing.expectEqual(@as(usize, 3), model.items(try recorder.lastValue(arena.allocator(), "sessions")).len);
    try testing.expectEqual(@as(usize, 3), queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:c"));

    // Selecting a session shows it; its attach is on its way already.
    core.selectSession("session:b");
    try testing.expectEqualStrings("session:b", try recorder.lastString(arena.allocator(), "session"));
    try testing.expectEqual(@as(usize, 3), queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a park while session.create is pending keeps the created session from being shown" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try bootstrapped(&recorder);
    defer core.destroy();

    core.command("{\"op\":\"newSession\"}");
    const id = (try pendingId(core, .create_session)) orelse return error.NoCreateRequest;
    core.command("{\"op\":\"park\"}");
    const attaches = queued(core, "session.attach");
    try answer(core, id, "{\"session_id\":\"session:new\"}");

    try testing.expect(core.selected == null);
    try testing.expect(!core.auto_pick);
    // Its `session_created` attaches it, as any session; the answer does not.
    try testing.expectEqual(attaches, queued(core, "session.attach"));
}

test "Core: an initially parked bootstrap opens no pane until the remote is promoted" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();

    core.command("{\"op\":\"park\"}");
    try testing.expect((try bootstrapKindLocked(core)) == .none);
    // Even a bootstrap reply carrying a terminal view must leave the core parked.
    try bootstrapAgain(core, null);
    try testing.expect(core.ready);
    try testing.expect(core.selected == null);
    try testing.expectEqual(@as(usize, 0), core.live_streams);
    try testing.expectEqual(@as(usize, 0), counts(core).panes);
    // Parked, it stays attached to the session the reply attached and attaches the other.
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    try testing.expect(attachedTo(core, "session:a"));
    try testing.expectEqual(@as(usize, 0), queuedFor(core, "session.attach", "session:a"));
    try expectRequest(core, "session.attach", "{\"session_id\":\"session:b\"}");

    // Promoted: the session whose attach is on its way is shown by that answer.
    core.command("{\"op\":\"resumeSession\",\"session\":\"session:b\"}");
    try testing.expectEqualStrings("session:b", core.selected.?);
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:b"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
}

test "Core: promotion after the saved session was destroyed attaches the first remaining session" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    core.command("{\"op\":\"park\"}");
    try sessionEvent(core, "session:b", "session_destroyed", "{}");

    // Main still has the old snapshot and names b. The core has already removed it.
    core.command("{\"op\":\"resumeSession\",\"session\":\"session:b\"}");
    try testing.expectEqualStrings("session:a", core.selected.?);
    // a was asked for once, when the core first showed it; b before it was destroyed.
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:a"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:b"));

    // If the last session also disappears, promotion survives until the list fills.
    core.command("{\"op\":\"park\"}");
    try sessionEvent(core, "session:a", "session_destroyed", "{}");
    core.command("{\"op\":\"resumeSession\"}");
    try testing.expect(core.selected == null);
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    try answerList(core, arena.allocator(), &.{ "c", "d" });
    try testing.expectEqualStrings("session:c", core.selected.?);
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:c"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:d"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
}

test "Core: a parked core that reconnects shows nothing and keeps every attachment" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const core = try bootstrapped(&recorder);
    defer core.destroy();

    try testing.expect((try bootstrapKindLocked(core)) == .sessions);
    core.command("{\"op\":\"park\"}");
    // The next connection's bootstrap names the sessions it knows, in list order.
    {
        const text = try bootstrapText(core);
        defer testing.allocator.free(text);
        try testing.expect(std.mem.find(u8, text, "\"attach_session_ids\":[\"session:a\",\"session:b\"]") != null);
    }

    // A server that chose a session to show all the same: the core stays attached to it
    // and shows none.
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    const id = registerBootstrap(core);
    try receiveFmt(core,
        \\{{"type":"response","id":"{d}","payload":{{"attach_all":{{"sessions":[
        \\{{"session_id":"session:a","label":"a"}},{{"session_id":"session:b","label":"b"}}]}},
        \\"selected_session":{{"session":{{"session_id":"session:b","label":"b"}},
        \\"view":{{"session_id":"session:b","label":"b","revision":1,"windows":[]}}}},"data_tickets":[]}}}}
    , .{id});
    try testing.expectEqualStrings("connected", try recorder.lastStatus(arena.allocator()));
    try testing.expect(try recorder.lastValue(arena.allocator(), "session") == .null);
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    try testing.expect(attachedTo(core, "session:b"));
    // The one the answer did not attach is asked for.
    try expectRequest(core, "session.attach", "{\"session_id\":\"session:a\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, "session.attach"));

    // Without a detach the server's pick is shown.
    core.connect("ftp://other", null);
    try testing.expect((try bootstrapKindLocked(core)) == .pick);
}

test "Core: a session selected before connecting is the one the bootstrap names" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var gate: Gate = .{};
    const core = try Core.create(testing.allocator, recorder.host(), gate.net(), 1);
    defer core.destroy();
    // Before `destroy`, which waits for a connect in progress. No connection is ever made.
    defer gate.set(false);

    core.selectSession("session:b");
    core.connect("https://rex.example.ts.net", null);
    {
        core.lock.lock();
        defer core.lock.unlock();
        try testing.expectEqualStrings("session:b", core.selected orelse "");
        try testing.expect((try bootstrapKindLocked(core)) == .sessions);
    }

    // Another server has other sessions: the selection does not go with the core.
    core.connect("https://other.example.ts.net", null);
    core.lock.lock();
    defer core.lock.unlock();
    try testing.expect((try bootstrapKindLocked(core)) == .pick);
}

// ------------------------------------------------- terminal size: the rules

const fit_a: rules.Size = .{ .cols = 100, .rows = 30, .cell_w = 8, .cell_h = 16 };
const fit_b: rules.Size = .{ .cols = 50, .rows = 15, .cell_w = 16, .cell_h = 32 };

fn expectActions(take: bool, ask: ?rules.Size, got: rules.Actions) !void {
    try testing.expectEqual(take, got.take);
    try testing.expectEqual(ask, got.resize);
}

fn commandFmt(core: *Core, comptime fmt: []const u8, args: anytype) !void {
    const text = try std.fmt.allocPrint(testing.allocator, fmt, args);
    defer testing.allocator.free(text);
    core.command(text);
}

test "size rules: the first surface takes the block and asks for the fit; a later surface sends nothing" {
    var s: rules.State = .{};
    try expectActions(true, fit_a, s.step(.surface, fit_a, true));
    // The view changed size (keyboard, rotation, fold): the app reports the settled size
    // with `fit`, so the frames of the animation ask for nothing.
    try expectActions(false, null, s.step(.surface, fit_b, true));
    try expectActions(false, null, s.step(.surface, fit_a, true));
    try expectActions(false, fit_b, s.step(.fit, fit_b, true));
}

test "size rules: no take when this client is the owner" {
    var s: rules.State = .{ .owned = true };
    try expectActions(false, fit_a, s.step(.surface, fit_a, true));
    try expectActions(false, null, s.step(.used, fit_a, true));
    // Shown again after a tab switch: still the owner, and the server holds the size.
    try expectActions(false, null, s.step(.hidden, null, true));
    try expectActions(false, null, s.step(.surface, fit_a, true));
}

test "size rules: fit asks only when the size changed, and only for a shown pane" {
    var s: rules.State = .{ .owned = true };
    // Not shown yet: nothing to fit.
    try expectActions(false, null, s.step(.fit, fit_a, true));
    try expectActions(false, fit_a, s.step(.surface, fit_a, true));
    try expectActions(false, null, s.step(.fit, fit_a, true));
    try expectActions(false, null, s.step(.fit, fit_a, true));
    // A finished pinch gave another cell size.
    try expectActions(false, fit_b, s.step(.fit, fit_b, true));
    try expectActions(false, null, s.step(.fit, fit_b, true));
    // Back to the first size: that is a change again.
    try expectActions(false, fit_a, s.step(.fit, fit_a, true));
    // Only the cell size differs: the terminal reports px sizes to its programs.
    var wider = fit_a;
    wider.cell_w += 1;
    try expectActions(false, wider, s.step(.fit, wider, true));
    // A surface without an area has nothing to ask for; the ask waits for one.
    try expectActions(false, null, s.step(.fit, null, true));
    try expectActions(false, null, s.step(.online, null, true));
    try expectActions(false, fit_b, s.step(.surface, fit_b, true));
    try expectActions(false, null, s.step(.fit, fit_b, true));
    try expectActions(false, wider, s.step(.fit, wider, true));
    // Hidden: a setting changes nothing on the server; shown again, the new fit is asked.
    try expectActions(false, null, s.step(.hidden, null, true));
    try expectActions(false, null, s.step(.fit, fit_b, true));
    try expectActions(false, fit_b, s.step(.surface, fit_b, true));
}

test "size rules: one take in flight, however much is typed" {
    var s: rules.State = .{};
    try expectActions(true, fit_a, s.step(.surface, fit_a, true));
    // Keys typed before the answer.
    for (0..20) |_| try expectActions(false, null, s.step(.used, fit_a, true));
    // The answer names this client: nothing more to take.
    s.take_inflight = false;
    s.owned = true;
    try expectActions(false, null, s.step(.used, fit_a, true));
    // An answer that failed (the block closed on the way) leaves the next key to try.
    s.owned = false;
    try expectActions(true, null, s.step(.used, fit_a, true));
    try expectActions(false, null, s.step(.used, fit_a, true));
}

test "size rules: a touch when another client owns takes the block and asks for nothing" {
    var s: rules.State = .{};
    try expectActions(true, fit_a, s.step(.surface, fit_a, true));
    s.take_inflight = false;
    s.owned = true;
    // The desktop took the block.
    s.owned = false;
    // The server applies the size this client asked for last.
    try expectActions(true, null, s.step(.used, fit_a, true));
}

test "size rules: a reconnect sends nothing; the next fit asks again" {
    var s: rules.State = .{};
    try expectActions(true, fit_a, s.step(.surface, fit_a, true));
    s.linkLost();
    // Offline: input is dropped and takes nothing.
    try expectActions(false, null, s.step(.used, fit_a, false));
    // Connected again. Another client may own the block by now: still nothing.
    try expectActions(false, null, s.step(.online, fit_a, true));
    try expectActions(false, null, s.step(.online, fit_a, true));
    // The same size as before the drop is asked for again.
    try expectActions(false, fit_a, s.step(.fit, fit_a, true));
    try expectActions(false, null, s.step(.fit, fit_a, true));
    // A take that was in flight when the link dropped does not block the next one.
    try expectActions(true, null, s.step(.used, fit_a, true));
}

test "size rules: a pane shown or fitted while offline is sent with the connection" {
    var s: rules.State = .{};
    try expectActions(false, null, s.step(.surface, fit_a, false));
    try expectActions(false, null, s.step(.fit, fit_b, false));
    try expectActions(true, fit_b, s.step(.online, fit_b, true));
    try expectActions(false, null, s.step(.online, fit_b, true));

    // Hidden again before the connection is back: nothing is owed.
    var gone: rules.State = .{};
    try expectActions(false, null, gone.step(.surface, fit_a, false));
    try expectActions(false, null, gone.step(.hidden, null, false));
    try expectActions(false, null, gone.step(.online, null, true));

    // A fit that could not be sent is not lost.
    var shown: rules.State = .{ .owned = true };
    try expectActions(false, fit_a, shown.step(.surface, fit_a, true));
    shown.linkLost();
    try expectActions(false, null, shown.step(.fit, fit_b, false));
    try expectActions(false, fit_b, shown.step(.online, fit_b, true));
}

test "size rules: a take after a reconnect asks for the size the server may not hold" {
    var s: rules.State = .{};
    try expectActions(true, fit_a, s.step(.surface, fit_a, true));
    s.take_inflight = false;
    s.linkLost();
    try expectActions(false, null, s.step(.online, fit_a, true));
    try expectActions(true, fit_a, s.step(.used, fit_a, true));
}

test "size rules: a surface without an area shows nothing; the first one with an area does" {
    var s: rules.State = .{};
    // `surfaceChanged(0, 0)`: no take, no ask, and the pane is not shown.
    try expectActions(false, null, s.step(.surface, null, true));
    try testing.expect(!s.shown);
    // A `fit` meanwhile sends nothing and uses nothing up.
    try expectActions(false, null, s.step(.fit, null, true));
    try expectActions(false, null, s.step(.surface, null, true));
    // The first real size is the show: one take, one ask.
    try expectActions(true, fit_a, s.step(.surface, fit_a, true));
    try expectActions(false, null, s.step(.surface, fit_a, true));
    try expectActions(false, null, s.step(.fit, fit_a, true));

    // Shown, then resized to nothing and back: a fit asked for meanwhile waits for the
    // area and goes out with it, once.
    try expectActions(false, null, s.step(.surface, null, true));
    try testing.expect(s.shown);
    try expectActions(false, null, s.step(.fit, null, true));
    try expectActions(false, fit_b, s.step(.surface, fit_b, true));
    try expectActions(false, null, s.step(.fit, fit_b, true));
    // Without a fit in between, the surface coming back sends nothing.
    try expectActions(false, null, s.step(.surface, null, true));
    try expectActions(false, null, s.step(.surface, fit_a, true));
    try expectActions(false, fit_a, s.step(.fit, fit_a, true));
}

test "size rules: a pane shown again while a take is in flight keeps its take" {
    var s: rules.State = .{};
    try expectActions(true, fit_a, s.step(.surface, fit_a, true));
    try expectActions(false, null, s.step(.hidden, null, true));
    // One take is in flight: no second one yet, and the show is not forgotten.
    try expectActions(false, null, s.step(.surface, fit_a, true));
    try expectActions(false, null, s.step(.fit, fit_a, true));
    // The answer names this client: the show has what it wanted.
    s.take_inflight = false;
    s.owned = true;
    try expectActions(false, null, s.step(.answered, fit_a, true));
    try expectActions(false, null, s.step(.online, fit_a, true));

    // The same, but another client took the block before the answer: take again, once.
    var lost: rules.State = .{};
    try expectActions(true, fit_a, lost.step(.surface, fit_a, true));
    try expectActions(false, null, lost.step(.hidden, null, true));
    try expectActions(false, null, lost.step(.surface, fit_a, true));
    lost.take_inflight = false;
    try expectActions(true, null, lost.step(.answered, fit_a, true));
    try expectActions(false, null, lost.step(.answered, fit_a, true));

    // Hidden again before the answer: nothing is owed.
    var gone: rules.State = .{};
    try expectActions(true, fit_a, gone.step(.surface, fit_a, true));
    try expectActions(false, null, gone.step(.hidden, null, true));
    try expectActions(false, null, gone.step(.surface, fit_a, true));
    try expectActions(false, null, gone.step(.hidden, null, true));
    gone.take_inflight = false;
    try expectActions(false, null, gone.step(.answered, null, true));

    // A refused take is not sent again by itself, whatever was pending.
    var refused: rules.State = .{};
    try expectActions(true, fit_a, refused.step(.surface, fit_a, true));
    try expectActions(false, null, refused.step(.hidden, null, true));
    try expectActions(false, null, refused.step(.surface, fit_a, true));
    refused.take_inflight = false;
    try expectActions(false, null, refused.step(.refused, fit_a, true));
    try expectActions(false, null, refused.step(.online, fit_a, true));
    // The next use tries.
    try expectActions(true, null, refused.step(.used, fit_a, true));
}

test "size rules: a preview is not shown, and using it takes nothing" {
    // A shown pane becomes a preview: nothing is sent, and nothing is owed.
    var s: rules.State = .{};
    try expectActions(true, fit_a, s.step(.surface, fit_a, true));
    s.take_inflight = false;
    s.owned = true;
    try expectActions(false, null, s.step(.preview, fit_a, true));
    try testing.expect(!s.shown);
    try expectActions(false, null, s.step(.fit, fit_b, true));
    try expectActions(false, null, s.step(.online, fit_b, true));
    // Another client took the block meanwhile: touching or typing on a preview takes nothing.
    s.owned = false;
    try expectActions(false, null, s.step(.used, fit_a, true));
    try expectActions(false, null, s.step(.preview, fit_a, true));
    try expectActions(false, null, s.step(.used, fit_a, true));
    // Shown again in place: as a first surface, a take; the size is the one asked last.
    try expectActions(true, null, s.step(.surface, fit_a, true));
    s.take_inflight = false;
    s.owned = true;
    // And with another fit, the owner asks for it without a take.
    try expectActions(false, null, s.step(.preview, fit_a, true));
    try expectActions(false, fit_b, s.step(.surface, fit_b, true));

    // A pane that was never shown: a preview, then its first surface as a shown pane.
    var first: rules.State = .{};
    try expectActions(false, null, first.step(.preview, fit_a, true));
    try expectActions(false, null, first.step(.used, fit_a, true));
    try expectActions(false, null, first.step(.fit, fit_a, true));
    try expectActions(true, fit_a, first.step(.surface, fit_a, true));

    // Its surface goes away: a pane without a surface, which a use takes as before.
    var gone: rules.State = .{};
    try expectActions(false, null, gone.step(.preview, fit_a, true));
    try expectActions(false, null, gone.step(.hidden, null, true));
    try expectActions(true, null, gone.step(.used, null, true));

    // A take owed when the pane became a preview is dropped with it.
    var owed: rules.State = .{};
    try expectActions(false, null, owed.step(.surface, fit_a, false));
    try expectActions(false, null, owed.step(.preview, fit_a, false));
    try expectActions(false, null, owed.step(.online, fit_a, true));
    var inflight: rules.State = .{};
    try expectActions(true, fit_a, inflight.step(.surface, fit_a, true));
    try expectActions(false, null, inflight.step(.hidden, null, true));
    try expectActions(false, null, inflight.step(.surface, fit_a, true));
    try expectActions(false, null, inflight.step(.preview, fit_a, true));
    inflight.take_inflight = false;
    try expectActions(false, null, inflight.step(.answered, fit_a, true));
}

test "size rules: back from a preview on the pane that was shown claims nothing" {
    // The pane was shown, and another client has taken its block since.
    var s: rules.State = .{};
    try expectActions(true, fit_a, s.step(.surface, fit_a, true));
    s.take_inflight = false;
    try expectActions(false, null, s.step(.preview, fit_a, true));
    // Back on it with nothing changed: no take and no size.
    try expectActions(false, null, s.step(.resumed, fit_a, true));
    try testing.expect(s.shown);
    // It is shown as it was: a fit asks, and only a use takes.
    try expectActions(false, fit_b, s.step(.fit, fit_b, true));
    try expectActions(true, null, s.step(.used, fit_b, true));

    // The fit changed while it was a preview: the new size is asked, nothing is taken.
    var resized: rules.State = .{};
    try expectActions(true, fit_a, resized.step(.surface, fit_a, true));
    resized.take_inflight = false;
    try expectActions(false, null, resized.step(.preview, fit_a, true));
    try expectActions(false, fit_b, resized.step(.resumed, fit_b, true));
    try expectActions(false, null, resized.step(.fit, fit_b, true));

    // A pane that was never shown has nothing to come back to: its first surface.
    var first: rules.State = .{};
    try expectActions(false, null, first.step(.preview, fit_a, true));
    try expectActions(true, fit_a, first.step(.resumed, fit_a, true));

    // Nor has one whose surface went away while it was a preview.
    var gone: rules.State = .{};
    try expectActions(true, fit_a, gone.step(.surface, fit_a, true));
    gone.take_inflight = false;
    try expectActions(false, null, gone.step(.preview, fit_a, true));
    try expectActions(false, null, gone.step(.hidden, null, true));
    try expectActions(false, null, gone.step(.preview, fit_a, true));
    try expectActions(true, null, gone.step(.resumed, fit_a, true));

    // A return is used once: shown by the take rules since, the pane is a preview that
    // was shown again, and that return is its own.
    var once: rules.State = .{};
    try expectActions(true, fit_a, once.step(.surface, fit_a, true));
    once.take_inflight = false;
    try expectActions(false, null, once.step(.preview, fit_a, true));
    try expectActions(false, null, once.step(.resumed, fit_a, true));
    try expectActions(false, null, once.step(.hidden, null, true));
    try expectActions(true, null, once.step(.resumed, fit_a, true));

    // A take that was still owed when the preview began is owed again, and no other.
    var owed: rules.State = .{};
    try expectActions(false, null, owed.step(.surface, fit_a, false));
    try expectActions(false, null, owed.step(.preview, fit_a, false));
    try expectActions(false, null, owed.step(.online, fit_a, true));
    try expectActions(false, null, owed.step(.resumed, fit_a, false));
    try expectActions(true, fit_a, owed.step(.online, fit_a, true));

    // Without an area there is nothing to show: the pane is not shown, as by a surface.
    var flat: rules.State = .{};
    try expectActions(true, fit_a, flat.step(.surface, fit_a, true));
    flat.take_inflight = false;
    try expectActions(false, null, flat.step(.preview, fit_a, true));
    try expectActions(false, null, flat.step(.resumed, null, true));
    try testing.expect(!flat.shown);
    try expectActions(true, null, flat.step(.surface, fit_a, true));
}

test "size rules: a pane whose surface went away with the app comes back as it was" {
    // Shown, then the screen goes off and another client takes the terminal.
    var s: rules.State = .{};
    try expectActions(true, fit_a, s.step(.surface, fit_a, true));
    s.take_inflight = false;
    try expectActions(false, null, s.step(.suspended, null, true));
    try testing.expect(!s.shown);
    try expectActions(false, null, s.step(.fit, fit_a, true));
    // Awake again with nothing changed: no take and no size.
    try expectActions(false, null, s.step(.resumed, fit_a, true));
    try testing.expect(s.shown);
    // Shown as it was: only a use takes.
    try expectActions(true, null, s.step(.used, fit_a, true));

    // The pane area changed meanwhile (the phone was folded): the size is asked, nothing is taken.
    var folded: rules.State = .{};
    try expectActions(true, fit_a, folded.step(.surface, fit_a, true));
    folded.take_inflight = false;
    try expectActions(false, null, folded.step(.suspended, null, true));
    try expectActions(false, fit_b, folded.step(.resumed, fit_b, true));

    // The link dropped while the screen was off: the size is asked again, still no take.
    var dropped: rules.State = .{};
    try expectActions(true, fit_a, dropped.step(.surface, fit_a, true));
    dropped.take_inflight = false;
    try expectActions(false, null, dropped.step(.suspended, null, true));
    dropped.linkLost();
    try expectActions(false, null, dropped.step(.online, null, true));
    try expectActions(false, fit_a, dropped.step(.resumed, fit_a, true));

    // The overview was open when the screen went off: back, the pane is a preview again,
    // and closing the overview on its tab still claims nothing.
    var overview: rules.State = .{};
    try expectActions(true, fit_a, overview.step(.surface, fit_a, true));
    overview.take_inflight = false;
    try expectActions(false, null, overview.step(.preview, fit_a, true));
    try expectActions(false, null, overview.step(.suspended, null, true));
    try expectActions(false, null, overview.step(.preview, fit_a, true));
    try expectActions(false, null, overview.step(.resumed, fit_a, true));

    // The pane was closed while the app was away: nothing to come back to.
    var closed: rules.State = .{};
    try expectActions(true, fit_a, closed.step(.surface, fit_a, true));
    closed.take_inflight = false;
    try expectActions(false, null, closed.step(.suspended, null, true));
    try expectActions(false, null, closed.step(.hidden, null, true));
    try expectActions(true, null, closed.step(.resumed, fit_a, true));

    // A pane that was never shown is shown by its first surface, with its take.
    var first: rules.State = .{};
    try expectActions(false, null, first.step(.suspended, null, true));
    try expectActions(true, fit_a, first.step(.resumed, fit_a, true));
}

test "size rules: a pane the app's own sidebar or screen covered comes back as it was" {
    // Shown, and another device owns the terminal. The compact sidebar or Settings takes
    // the workspace's place: the pane's view goes, which the app reports as `suspended`.
    var s: rules.State = .{};
    try expectActions(true, fit_a, s.step(.surface, fit_a, true));
    s.take_inflight = false;
    try testing.expect(!s.owned);
    try expectActions(false, null, s.step(.suspended, null, true));
    try testing.expect(!s.shown);
    // Shown again with the size it had: no take and no size.
    try expectActions(false, null, s.step(.resumed, fit_a, true));
    try testing.expect(s.shown);
    // Looking was no use; typing in the pane is, and takes as before.
    try expectActions(true, null, s.step(.used, fit_a, true));

    // The window was rotated or folded under the cover: the size is asked for, as for a
    // shown pane whose size changes, and nothing is taken.
    var turned: rules.State = .{};
    try expectActions(true, fit_a, turned.step(.surface, fit_a, true));
    turned.take_inflight = false;
    try expectActions(false, null, turned.step(.suspended, null, true));
    try expectActions(false, fit_b, turned.step(.resumed, fit_b, true));
    try expectActions(false, null, turned.step(.fit, fit_b, true));
    try expectActions(true, null, turned.step(.used, fit_b, true));

    // Covered a second time: each return is its own, and each claims nothing.
    var twice: rules.State = .{};
    try expectActions(true, fit_a, twice.step(.surface, fit_a, true));
    twice.take_inflight = false;
    try expectActions(false, null, twice.step(.suspended, null, true));
    try expectActions(false, null, twice.step(.resumed, fit_a, true));
    try expectActions(false, null, twice.step(.suspended, null, true));
    try expectActions(false, null, twice.step(.resumed, fit_a, true));

    // Another tab was picked under the cover, and this one again later: a pane that the app
    // does not report as back is shown by the take rules.
    var picked: rules.State = .{};
    try expectActions(true, fit_a, picked.step(.surface, fit_a, true));
    picked.take_inflight = false;
    try expectActions(false, null, picked.step(.suspended, null, true));
    try expectActions(true, null, picked.step(.surface, fit_a, true));

    // This device owns the terminal: the same, and the changed size is the owner's.
    var mine: rules.State = .{};
    try expectActions(true, fit_a, mine.step(.surface, fit_a, true));
    mine.take_inflight = false;
    mine.owned = true;
    try expectActions(false, null, mine.step(.suspended, null, true));
    try expectActions(false, null, mine.step(.resumed, fit_a, true));
    try expectActions(false, null, mine.step(.suspended, null, true));
    try expectActions(false, fit_b, mine.step(.resumed, fit_b, true));
}

// ------------------------------------------- terminal size: the core's wiring

const term_block = "block:t";
const me = "client:me";
const other = "client:other";

/// A `session.view` of `session:a` with one terminal block owned by `owner`.
fn sizeView(buf: []u8, revision: u32, owner: ?[]const u8) ![]const u8 {
    var owner_buf: [64]u8 = undefined;
    const owner_field = if (owner) |o| try std.fmt.bufPrint(&owner_buf, ",\"owner\":\"{s}\"", .{o}) else "";
    return std.fmt.bufPrint(buf,
        \\{{"session_id":"session:a","label":"a","revision":{d},"active_window_id":"window:w","windows":[
        \\{{"window_id":"window:w","label":"w","focused_block_id":"{s}","layers":[{{"layer_id":"layer:l",
        \\"kind":"tiled","bounds":[0,0,1,1],"layout":{{"rect":[0,0,1,1],"block_id":"{s}"}},
        \\"blocks":[{{"block_id":"{s}","creator_name":"com.superlogical.terminal"{s}}}]}}]}}]}}
    , .{ revision, term_block, term_block, term_block, owner_field });
}

/// A bootstrapped core that is `client:me` and attached `session:a`, whose view has
/// the terminal `block:t` owned by `owner`. Its font is 13 px with a cell of 8 x 16 px.
fn withTerminal(recorder: *Recorder, owner: ?[]const u8) !*Core {
    const core = try bootstrapped(recorder);
    errdefer core.destroy();
    core.receive("{\"type\":\"welcome\",\"protocol\":\"rex.control.v1\",\"client\":{\"id\":\"" ++ me ++ "\",\"reconnect_token\":\"\"},\"api_revision\":18}");
    const id = try shownAttachId(core);
    var buf: [1024]u8 = undefined;
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"client_id\":\"" ++ me ++ "\",\"view\":{s}}}}}", .{ id, try sizeView(&buf, 1, owner) });
    return core;
}

test "Core: a held TUI snapshot cannot send scroll input until the data stream is live" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const entry = core.entries.get(term_block).?;
    // The test control socket is ready throughout. Only the data socket changes.
    const stream = entry.stream.?;
    stream.live_snapshot.store(false, .release);
    entry.pane.setFontSizePx(10);
    entry.pane.surface_h = 288;
    entry.pane.write("\x1b[?1049h\x1b[?1007h");
    core.panePan(term_block, 0, 12, 30, 30);
    try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.terminalWrite));
    entry.pane.write("\x1b[?1000h");
    core.panePan(term_block, 0, 12, 30, 30);
    try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.blockEvent));
    stream.live_snapshot.store(true, .release);
    core.panePan(term_block, 0, 24, 30, 30);
    try testing.expectEqual(@as(usize, 2), queued(core, protocol.methods.blockEvent));
}

test "Core: a pointer's scroll is wheel reports to a program that takes the mouse, and rows of the history otherwise" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const entry = core.entries.get(term_block).?;
    entry.pane.setFontSizePx(10); // cell 6x12
    entry.pane.surface_h = 288;
    var i: usize = 0;
    while (i < 100) : (i += 1) entry.pane.write("line\r\n");
    var bar: vt.GhosttyTerminalScrollbar = .{};
    _ = vt.ghostty_terminal_get(entry.pane.term, vt.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &bar);
    const bottom = bar.offset;
    // Two parts under half a row, the second after the first has settled: a row of the history, and nothing sent.
    core.panePointerScroll(term_block, 5, 30, 30);
    _ = entry.pane.scrollStep(pane.monoNow() + 400 * std.time.ns_per_ms);
    core.panePointerScroll(term_block, 5, 30, 30);
    _ = vt.ghostty_terminal_get(entry.pane.term, vt.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &bar);
    try testing.expectEqual(bottom - 1, bar.offset);
    try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.blockEvent));
    entry.pane.write("\x1b[?1000h");
    entry.stream.?.live_snapshot.store(true, .release);
    core.panePointerScroll(term_block, 24, 30, 30);
    try testing.expectEqual(@as(usize, 2), queued(core, protocol.methods.blockEvent));
}

test "Core: copy mode selects history locally; normal Page Up and Shift+Right still write" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const entry = core.entries.get(term_block).?;
    entry.stream.?.live_snapshot.store(true, .release);
    entry.pane.resize(12, 2, 1, 1);
    entry.pane.write("\x1b[?1000holder\r\noutput\r\nlive");
    try testing.expect(core.paneCopyModeKey(term_block, 0, false));
    try testing.expect(core.paneCopyModeKey(term_block, 92, false)); // Page Up
    try testing.expect(core.paneCopyModeKey(term_block, 22, true)); // Shift+Right
    const copied = try core.paneSelectedText(testing.allocator, term_block);
    defer testing.allocator.free(copied);
    try testing.expectEqualStrings("ol", copied);
    try testing.expect(core.paneCopyModeKey(term_block, 111, false)); // Escape
    try testing.expectEqual(0, queued(core, protocol.methods.terminalWrite));
    try testing.expectEqual(0, queued(core, protocol.methods.blockEvent));
    core.key(term_block, 92, 0, 0, 0);
    try expectQueued(core, protocol.methods.terminalWrite, "[5~");
    core.key(term_block, 22, 1, 0, 0);
    // The second write waits for the first one's ACK.
    try testing.expectEqualStrings("\x1b[1;2C", entry.input.items);
}

test "Core: a jump moves the local viewport and writes nothing; Home and Shift+End still write" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const entry = core.entries.get(term_block).?;
    entry.stream.?.live_snapshot.store(true, .release);
    entry.pane.resize(12, 2, 1, 1);
    // Mouse reporting would turn a touch scroll into remote input.
    entry.pane.write("\x1b[?1000h\x1b]133;A\x07$ older\r\noutput\r\n\x1b]133;A\x07$ newer\r\noutput\r\nlive");
    try testing.expect(core.paneJump(term_block, 0)); // previous prompt
    try testing.expect(core.paneJump(term_block, 2)); // top
    try testing.expect(!core.paneJump(term_block, 2)); // already there
    try testing.expect(core.paneJump(term_block, 1)); // next prompt
    try testing.expect(core.paneJump(term_block, 3)); // bottom
    try testing.expect(!core.paneJump(term_block, 4)); // no such jump
    try testing.expect(!core.paneJump("block:none", 3));
    try testing.expectEqual(0, queued(core, protocol.methods.terminalWrite));
    try testing.expectEqual(0, queued(core, protocol.methods.blockEvent));
    // Copy mode's Home and End are its own: outside it they are the program's keys.
    try testing.expect(core.paneCopyModeKey(term_block, 0, false));
    try testing.expect(core.paneCopyModeKey(term_block, 122, false)); // Home
    try testing.expect(core.paneCopyModeKey(term_block, 123, true)); // Shift+End
    try testing.expect(core.paneCopyModeKey(term_block, 111, false)); // Escape
    try testing.expectEqual(0, queued(core, protocol.methods.terminalWrite));
    core.key(term_block, 122, 0, 0, 0);
    try expectQueued(core, protocol.methods.terminalWrite, "[H");
    core.key(term_block, 123, 1, 0, 0);
    // The second write waits for the first one's ACK.
    try testing.expectEqualStrings("\x1b[1;2F", entry.input.items);
}

test "composer accepts literal Unicode, separates a file, and frames LF/tab only in paste mode" {
    const gpa = testing.allocator;
    const plain = try protocol.composerInput(gpa, "look Ω", true, false);
    defer gpa.free(plain);
    try testing.expectEqualStrings("look Ω ", plain);
    const paste = try protocol.composerInput(gpa, "line\n\ttwo", false, true);
    defer gpa.free(paste);
    try testing.expectEqualStrings("\x1b[200~line\n\ttwo\x1b[201~", paste);
    try testing.expectError(error.PasteModeRequired, protocol.composerInput(gpa, "line\ntwo", false, false));
    for ([_][]const u8{ "\r", "\x00", "\x7f", "\u{9b}201~", "end\x1b[201~" }) |bad|
        try testing.expectError(error.ControlCharacter, protocol.composerInput(gpa, bad, false, true));
}

test "composer reads the terminal's current paste mode and rejects a superseded target" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const epoch = core.composerTarget("session:a", term_block, false);
    try testing.expect(epoch != 0);
    try testing.expectEqual(@as(u64, 0), core.composerTarget("session:b", term_block, false));
    core.lock.lock();
    const terminal = core.entries.get(term_block).?.pane;
    core.lock.unlock();
    try testing.expect(!terminal.bracketedPaste());
    try testing.expectEqual(@as(u64, 0), core.composerTarget("session:a", term_block, true));
    terminal.write("\x1b[?2004h");
    try testing.expect(terminal.bracketedPaste());
    terminal.write("\x1b[?2004l");
    try testing.expect(!terminal.bracketedPaste());
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    // Found before anything is written: a name of its own, so the app need not warn of a partial write.
    try testing.expectError(error.TargetChangedBeforeWrite, core.sendComposer(epoch, "session:a", term_block, "no", null, null));
    try testing.expectError(error.TargetChangedBeforeWrite, core.sendComposer(0, "session:a", term_block, "no", null, null));
}

test "composer upload_begin uses one canonical ref, basename and exact size under args" {
    const p = try protocol.uploadBegin(testing.allocator, "s", "b", @splat(0), "cat.png", 12);
    defer testing.allocator.free(p);
    try testing.expectEqualStrings("{\"session_id\":\"s\",\"block_id\":\"b\",\"args\":{\"ref\":\"upload:00000000-0000-4000-8000-000000000000\",\"name\":\"cat.png\",\"size\":12}}", p);
    for ([_][]const u8{ "", "../x", "a\\b", ".", "..", "a\nb", "a\u{9b}" }) |bad| try testing.expectError(error.BadFileName, protocol.validateUploadName(bad));
}

test "composer confirms only an exact matching write; a dropped link abandons the request" {
    const Worker = struct {
        err: ?anyerror = null,
        fn send(w: *@This(), core: *Core, generation: u64) void {
            core.sendComposer(generation, "session:a", term_block, "ok", null, null) catch |err| {
                w.err = err;
            };
        }
    };
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const generation = core.composerTarget("session:a", term_block, false);
    for ([_]?anyerror{ null, error.Unconfirmed, error.ServerRefused, error.TargetChanged }, 0..) |want, i| {
        var worker: Worker = .{};
        {
            const t = try std.Thread.spawn(.{}, Worker.send, .{ &worker, core, generation });
            defer t.join();
            const id = for (0..200) |_| {
                if (try pendingId(core, .composer)) |id| break id;
                try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
            } else return error.NoComposerRequest;
            try testing.expectError(error.InputBusy, core.sendComposer(generation, "session:a", term_block, "again", null, null));
            switch (i) {
                0 => try answer(core, id, "{\"bytes_written\":2}"),
                1 => try answer(core, id, "{\"bytes_written\":1}"),
                2 => try answerError(core, id, "conflict"),
                else => {
                    core.lock.lock();
                    core.linkEnded();
                    core.lock.unlock();
                    try answer(core, id, "{\"bytes_written\":2}");
                },
            }
        }
        try testing.expectEqual(want, worker.err);
        try testing.expect((try pendingId(core, .composer)) == null);
    }
}

/// Turn bracketed paste on in the terminal of `block`, as its program would, and say its
/// snapshot is live, as the stream's thread does after the first data (no data socket
/// runs in a host test).
fn bracketedPasteOn(core: *Core, block: []const u8) void {
    core.lock.lock();
    defer core.lock.unlock();
    const entry = core.entries.get(block).?;
    entry.pane.write("\x1b[?2004h");
    entry.stream.?.live_snapshot.store(true, .release);
}

/// Paste `text` into a new core's terminal, whose bracketed paste is
/// `bracketed`. `want` is the bytes of the one terminal write this queues; null is no write
/// and the error `paste_needs_confirm`.
fn expectPaste(bracketed: bool, text: []const u8, confirmed: bool, want: ?[]const u8) !void {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    if (bracketed) bracketedPasteOn(core, term_block);
    try testing.expectEqual(want != null, core.paste(term_block, text, confirmed));

    const bytes = want orelse {
        try testing.expectEqual(@as(usize, 0), queued(core, terminal_write));
        try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
        return testing.expectEqualStrings("paste_needs_confirm", recorder.errors.items[0]);
    };
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try testing.expectEqual(@as(usize, 1), queued(core, terminal_write));
    const request = try lastQueued(core, terminal_write);
    defer testing.allocator.free(request);
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const root = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(), request, .{});
    const args = model.get(model.get(root, "payload").?, "args").?;
    try testing.expectEqualStrings(bytes, model.str(model.get(args, "data")).?);
}

test "Core: a paste is framed for a terminal with bracketed paste, and the text cannot end the paste itself" {
    try expectPaste(true, "ls\n\tpwd\n", false, "\x1b[200~ls\n\tpwd\n\x1b[201~");
    try expectPaste(true, "ls\x1b[201~\nrm -r x\n", false, "\x1b[200~ls\nrm -r x\n\x1b[201~");
    // Taking the end mark out must not join the bytes around it into another one.
    try expectPaste(true, "ls\x1b[20\x1b[201~1~\nrm -r x\n", false, "\x1b[200~ls\nrm -r x\n\x1b[201~");
    // The terminal's mode decides, not the answer: a confirmed paste is framed all the same.
    try expectPaste(true, "ls\npwd\n", true, "\x1b[200~ls\npwd\n\x1b[201~");
}

test "Core: without bracketed paste a text of one line is written as it is" {
    try expectPaste(false, "echo Ω\tdone", false, "echo Ω\tdone");
}

test "Core: without bracketed paste a text with a line break or a control character is written only when confirmed" {
    for ([_][]const u8{ "ls\npwd\n", "ls\r", "ls\x1b[A", "\x00", "ls\x7f", "ls\u{9b}A" }) |text| {
        try expectPaste(false, text, false, null);
        try expectPaste(false, text, true, text);
    }
}

test "Core: a paste for a block the core does not mirror is held to the rule without bracketed paste" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    // No pane, so no mode to read: a line break still waits for the confirmation.
    core.command("{\"op\":\"paste\",\"block\":\"block:none\",\"text\":\"ls\\npwd\",\"confirmed\":false}");
    try testing.expectEqual(@as(usize, 0), queued(core, terminal_write));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try testing.expectEqualStrings("paste_needs_confirm", recorder.errors.items[0]);
    // What may be written goes to the server, which knows the block, as `sendText` does.
    core.command("{\"op\":\"paste\",\"block\":\"block:none\",\"text\":\"ls\",\"confirmed\":false}");
    try expectRequest(core, terminal_write, "{\"session_id\":\"session:a\",\"block_id\":\"block:none\",\"args\":{\"data\":\"ls\"}}");
}

test "Core: the app is told a terminal has bracketed paste only while its snapshot is live" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    try testing.expect(!core.paneBracketedPaste(term_block));
    bracketedPasteOn(core, term_block);
    try testing.expect(core.paneBracketedPaste(term_block));
    try testing.expect(!core.paneBracketedPaste("block:none"));
    // A stream that reconnects shows a held picture: its mode may be the old program's.
    core.lock.lock();
    core.entries.get(term_block).?.stream.?.restart();
    core.lock.unlock();
    try testing.expect(!core.paneBracketedPaste(term_block));
}

test "Core: the app is told whether a pane has a selection" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    core.lock.lock();
    core.entries.get(term_block).?.pane.write("\x1b[2J\x1b[Habcdef ghijkl");
    core.lock.unlock();
    try testing.expect(!core.paneHasSelection(term_block));
    core.paneSelectWord(term_block, 1, 1);
    try testing.expect(core.paneHasSelection(term_block));
    try testing.expect(!core.paneHasSelection("block:none"));
    // A tap on the pane clears it.
    core.paneClearSelection(term_block);
    try testing.expect(!core.paneHasSelection(term_block));
    core.paneClearSelection("block:none");
}

test "Core: the app reads how many frames a pane's surfaces have taken" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    try testing.expectEqual(@as(u64, 0), core.paneSwaps(term_block));
    // The render thread counts each swap; two of them here.
    core.lock.lock();
    const swaps = &core.entries.get(term_block).?.pane.swaps;
    core.lock.unlock();
    _ = swaps.fetchAdd(1, .monotonic);
    _ = swaps.fetchAdd(1, .monotonic);
    try testing.expectEqual(@as(u64, 2), core.paneSwaps(term_block));
    try testing.expectEqual(@as(u64, 0), core.paneSwaps("block:none"));
}

test "range edits and selection-only copy stay on the requested block" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const p = core.entries.get(term_block).?.pane;
    p.setPaddingPx(0);
    p.setFontSizePx(10);
    p.surface_w = 120;
    p.surface_h = 48;
    p.write("left right");
    core.paneSelectWord(term_block, 32, 3);
    core.paneSelectWord("block:none", 1, 1);
    // An unknown block has no range to answer with.
    try testing.expect(core.paneMoveSelectionHandle("block:none", true, 1, 1) == null);
    try testing.expect(core.paneSelectionBounds("block:none") == null);
    try testing.expectError(error.UnknownBlock, core.paneSelectedText(testing.allocator, "block:none"));
    try testing.expectEqual([4]i32{ 30, 12, 60, 12 }, core.paneSelectionBounds(term_block).?);
    // The move answers with the range it left: the end pulled back onto 'r'.
    const moved = core.paneMoveSelectionHandle(term_block, false, 32, 3);
    try testing.expect(!std.meta.eql(moved.?, [4]i32{ 30, 12, 60, 12 }));
    try testing.expectEqual(core.paneSelectionBounds(term_block), moved);
    core.paneSelectWord(term_block, 32, 3);
    try testing.expectEqual([4]i32{ 30, 12, 60, 12 }, core.paneSelectionBounds(term_block).?);
    _ = core.paneMoveSelectionHandle(term_block, true, 19, 3);
    const text = try core.paneSelectedText(testing.allocator, term_block);
    defer testing.allocator.free(text);
    try testing.expectEqualStrings("t right", text);
    _ = core.paneMoveSelectionHandle(term_block, false, 26, 3); // include the written space
    const spaced = try core.paneSelectedText(testing.allocator, term_block);
    defer testing.allocator.free(spaced);
    try testing.expectEqualStrings("t ", spaced);
    core.paneClearSelection(term_block);
    const empty = try core.paneSelectedText(testing.allocator, term_block);
    defer testing.allocator.free(empty);
    try testing.expectEqualStrings("", empty);
}

test "Core: a pointer's selection sends the program nothing, also one that takes the mouse" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const entry = core.entries.get(term_block).?;
    // A live stream and mouse reporting on: a wheel here would be the program's (below).
    entry.stream.?.live_snapshot.store(true, .release);
    entry.pane.setPaddingPx(0);
    entry.pane.setFontSizePx(10); // cell 6x12
    entry.pane.resize(12, 4, 1, 1);
    entry.pane.surface_w = 72;
    entry.pane.surface_h = 48;
    entry.pane.write("\x1b[?1000h\x1b[2J\x1b[Halpha one\r\nbeta two\r\ngamma");
    // Press, drag over three lines, release; then a double click's word.
    try testing.expectEqual(@as(i32, 0), core.panePointerSelect(term_block, 0, 1, 6, 1, false));
    try testing.expectEqual(@as(i32, 1), core.panePointerSelect(term_block, 1, 4 * 6 + 5, 2 * 12 + 6, 1, false));
    try testing.expectEqual(@as(i32, 1), core.panePointerSelect(term_block, 2, 4 * 6 + 5, 2 * 12 + 6, 1, false));
    const text = try core.paneSelectedText(testing.allocator, term_block);
    defer testing.allocator.free(text);
    try testing.expectEqualStrings("alpha one\nbeta two\ngamma", text);
    try testing.expectEqual(@as(i32, 1), core.panePointerSelect(term_block, 0, 7, 18, 2, false));
    try testing.expectEqual(@as(i32, 1), core.panePointerSelect(term_block, 2, 7, 18, 2, false));
    try testing.expectError(error.NothingQueued, lastQueued(core, protocol.methods.blockEvent));
    try testing.expectError(error.NothingQueued, lastQueued(core, protocol.methods.terminalWrite));
    // The same pane does send the program a mouse report: a wheel's.
    core.panePointerScroll(term_block, 24, 30, 30);
    const wheel = try lastQueued(core, protocol.methods.blockEvent);
    testing.allocator.free(wheel);
}

/// Stands in for an ANativeWindow: host builds never touch it.
var fake_window: u8 = 0;

/// The last queued request for `method`. Caller frees.
fn lastQueued(core: *Core, method: []const u8) ![]u8 {
    core.lock.lock();
    defer core.lock.unlock();
    var buf: [64]u8 = undefined;
    const needle = try std.fmt.bufPrint(&buf, "\"method\":\"{s}\"", .{method});
    var i = core.outbox.items.len;
    while (i > 0) {
        i -= 1;
        if (std.mem.find(u8, core.outbox.items[i], needle) != null) return testing.allocator.dupe(u8, core.outbox.items[i]);
    }
    return error.NothingQueued;
}

fn expectLastResize(core: *Core, comptime args: []const u8) !void {
    const text = try lastQueued(core, protocol.methods.terminalResize);
    defer testing.allocator.free(text);
    const want = "\"payload\":{\"session_id\":\"session:a\",\"block_id\":\"" ++ term_block ++ "\",\"args\":{" ++ args ++ "}}";
    if (std.mem.find(u8, text, want) == null) {
        std.debug.print("resize request\n  {s}\nlacks\n  {s}\n", .{ text, want });
        return error.TestExpectedEqual;
    }
}

/// Answer the pending `session.own_block` with `owner` as the block's owner.
fn answerTake(core: *Core, owner: []const u8) !void {
    const id = (try pendingId(core, .take)) orelse return error.NoTakeRequest;
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"blocks\":[{{\"block_id\":\"" ++ term_block ++ "\",\"owner\":\"{s}\"}}]}}}}", .{ id, owner });
}

fn ownerChanged(core: *Core, owner: []const u8) !void {
    try receiveFmt(core,
        \\{{"type":"event","seq":40,"payload":{{"type":"session_event","payload":{{"session_id":"session:a",
        \\"event":{{"type":"block_owner_changed","payload":{{"block_id":"{s}","owner":"{s}","reason":"take"}}}}}}}}}}
    , .{ term_block, owner });
}

const own_block = protocol.methods.ownBlock;
const resize = protocol.methods.terminalResize;

test "Core: the first surface takes the block and asks for the fit; a resized surface waits for fit" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, other);
    defer core.destroy();

    // Attaching alone claims nothing.
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), queued(core, resize));

    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    const take = try lastQueued(core, own_block);
    defer testing.allocator.free(take);
    try testing.expect(std.mem.find(u8, take, "\"payload\":{\"session_id\":\"session:a\",\"block_ids\":[\"" ++ term_block ++ "\"],\"mode\":\"take\"}") != null);
    try expectLastResize(core, "\"columns\":125,\"rows\":37,\"cell_width_px\":8,\"cell_height_px\":16");
    {
        // The take is queued before the size. (The pane's data stream queues its own
        // `data.connect` at any time, so only the order of the two is checked.)
        core.lock.lock();
        defer core.lock.unlock();
        var take_at: ?usize = null;
        var size_at: ?usize = null;
        for (core.outbox.items, 0..) |text, i| {
            if (std.mem.find(u8, text, own_block) != null) take_at = i;
            if (std.mem.find(u8, text, resize) != null) size_at = i;
        }
        try testing.expect(take_at.? < size_at.?);
    }

    // The view changes size (keyboard animation): every frame replaces the surface.
    core.paneSurface(term_block, &fake_window, 1000, 500);
    core.paneSurface(term_block, &fake_window, 1000, 400);
    core.paneSurface(term_block, &fake_window, 800, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));

    // The app reports the settled size.
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, resize));
    try expectLastResize(core, "\"columns\":100,\"rows\":37,\"cell_width_px\":8,\"cell_height_px\":16");
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, resize));

    // A pinch changes the scale many times; only its end asks.
    core.paneScale(term_block, 1.3, true);
    core.paneScale(term_block, 1.7, true);
    core.paneScale(term_block, 2, true);
    core.paneScale(term_block, 2, false);
    try testing.expectEqual(@as(usize, 2), queued(core, resize));
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 3), queued(core, resize));
    try expectLastResize(core, "\"columns\":50,\"rows\":18,\"cell_width_px\":16,\"cell_height_px\":32");

    // A block the core does not know is ignored.
    core.command("{\"op\":\"fit\",\"block\":\"block:none\"}");
    core.command("{\"op\":\"touch\",\"block\":\"block:none\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 3), queued(core, resize));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: no take for a block this client owns; a setting asks where the fit changed" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();

    core.paneSurface(term_block, &fake_window, 1000, 600);
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    core.key(term_block, 66, 0, 0, 0); // KEYCODE_ENTER
    core.command("{\"op\":\"sendText\",\"block\":\"" ++ term_block ++ "\",\"text\":\"ls\"}");
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));

    // 20 px on every side: 960 x 560 px for cells of 8 x 16.
    core.command("{\"op\":\"setting\",\"key\":\"display\",\"value\":{\"pxPerSp\":1,\"panePaddingPx\":20}}");
    try testing.expectEqual(@as(usize, 2), queued(core, resize));
    try expectLastResize(core, "\"columns\":120,\"rows\":35,\"cell_width_px\":8,\"cell_height_px\":16");
    // The same values again change nothing.
    core.command("{\"op\":\"setting\",\"key\":\"display\",\"value\":{\"pxPerSp\":1,\"panePaddingPx\":20}}");
    core.command("{\"op\":\"setting\",\"key\":\"fontSize\",\"value\":13}");
    core.command("{\"op\":\"setting\",\"key\":\"fontLineHeight\",\"value\":1.2}");
    try testing.expectEqual(@as(usize, 2), queued(core, resize));
    core.command("{\"op\":\"setting\",\"key\":\"fontSize\",\"value\":26}");
    try testing.expectEqual(@as(usize, 3), queued(core, resize));
    try expectLastResize(core, "\"columns\":60,\"rows\":17,\"cell_width_px\":16,\"cell_height_px\":32");

    // A pane that is not shown asks for nothing; shown again it asks for its new fit.
    core.paneSurface(term_block, null, 0, 0);
    core.command("{\"op\":\"setting\",\"key\":\"fontSize\",\"value\":13}");
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 3), queued(core, resize));
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 4), queued(core, resize));
    try expectLastResize(core, "\"columns\":120,\"rows\":35,\"cell_width_px\":8,\"cell_height_px\":16");
    // Hidden and shown with nothing changed: the server holds the size.
    core.paneSurface(term_block, null, 0, 0);
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 4), queued(core, resize));
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: the cursor setting reaches every pane, and a malformed one changes nothing" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const p = core.entries.get(term_block).?.pane;
    const block: vt.GhosttyCursorStyle = vt.GHOSTTY_CURSOR_STYLE_BLOCK;
    const bar: vt.GhosttyCursorStyle = vt.GHOSTTY_CURSOR_STYLE_BAR;
    try testing.expectEqual(block, p.shownCursorStyle(block));

    core.command("{\"op\":\"setting\",\"key\":\"cursor\",\"value\":{\"style\":\"bar\",\"force\":true}}");
    // Forced: a program's block gives way to the chosen bar.
    try testing.expectEqual(bar, p.shownCursorStyle(block));
    try testing.expectEqual(pane.CursorStyle.bar, core.cursor_style);

    // An unknown shape or a missing force is ignored.
    core.command("{\"op\":\"setting\",\"key\":\"cursor\",\"value\":{\"style\":\"comet\",\"force\":false}}");
    core.command("{\"op\":\"setting\",\"key\":\"cursor\",\"value\":{\"style\":\"underline\"}}");
    try testing.expectEqual(bar, p.shownCursorStyle(block));

    // Not forced: the program's own shape is drawn.
    core.command("{\"op\":\"setting\",\"key\":\"cursor\",\"value\":{\"style\":\"underline\",\"force\":false}}");
    try testing.expectEqual(block, p.shownCursorStyle(block));
    try testing.expectEqual(pane.CursorStyle.underline, core.cursor_style);
    try testing.expect(!core.cursor_force);
}

test "Core: a new display scale fits every pane once, at its new font size and padding" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();

    core.command("{\"op\":\"setting\",\"key\":\"fontSize\",\"value\":13}");
    core.command("{\"op\":\"setting\",\"key\":\"display\",\"value\":{\"pxPerSp\":1,\"panePaddingPx\":10}}");
    core.paneSurface(term_block, &fake_window, 1000, 600);
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    const before = queued(core, resize);
    // The display's scale doubled (Display size): cells of 16 x 32 px for the same 13 sp, and
    // 20 px of padding on every side, so 960 x 560 px. One resize, not one for each value.
    core.command("{\"op\":\"setting\",\"key\":\"display\",\"value\":{\"pxPerSp\":2,\"panePaddingPx\":20}}");
    try testing.expectEqual(before + 1, queued(core, resize));
    try expectLastResize(core, "\"columns\":60,\"rows\":17,\"cell_width_px\":16,\"cell_height_px\":32");
    // The same scale again asks for nothing; one that is not a number or is missing a value is ignored.
    core.command("{\"op\":\"setting\",\"key\":\"display\",\"value\":{\"pxPerSp\":2,\"panePaddingPx\":20}}");
    core.command("{\"op\":\"setting\",\"key\":\"display\",\"value\":{\"pxPerSp\":0,\"panePaddingPx\":20}}");
    core.command("{\"op\":\"setting\",\"key\":\"display\",\"value\":{\"pxPerSp\":1}}");
    try testing.expectEqual(before + 1, queued(core, resize));
}

test "Core: input takes a block another client owns, with one take in flight" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, other);
    defer core.destroy();

    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    // Typing before the answer sends no second take.
    core.key(term_block, 66, 0, 0, 0);
    try testing.expect(core.sendText(term_block, "ls"));
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try answerTake(core, me);
    core.key(term_block, 66, 0, 0, 0);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));

    // The desktop takes the block; each kind of use takes it back, and asks for no size.
    try ownerChanged(core, other);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    core.key(term_block, 66, 0, 0, 0);
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));
    core.key(term_block, 66, 0, 0, 1); // key up: no bytes, no use
    try answerTake(core, me);

    try ownerChanged(core, other);
    try testing.expect(core.sendText(term_block, "ls"));
    try testing.expectEqual(@as(usize, 3), queued(core, own_block));
    try answerTake(core, me);

    try ownerChanged(core, other);
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 4), queued(core, own_block));

    // A refused take is no error for the user and is not sent again by itself.
    const id = (try pendingId(core, .take)) orelse return error.NoTakeRequest;
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"error\":{{\"code\":\"bad_request\",\"message\":\"no such block\",\"status\":400}}}}", .{id});
    try testing.expectEqual(@as(usize, 4), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    // The next use tries again.
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 5), queued(core, own_block));

    // Through all of it the size was asked for once.
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
}

test "Core: a surface with a zero axis shows nothing; the first real size takes and asks once" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, other);
    defer core.destroy();

    // `surfaceChanged(0, 0)`, then a zero in one axis.
    core.paneSurface(term_block, &fake_window, 0, 0);
    core.paneSurface(term_block, &fake_window, 800, 0);
    core.paneSurface(term_block, &fake_window, 0, 600);
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), queued(core, resize));
    // A `fit` while there is no area sends nothing and uses nothing up.
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    core.command("{\"op\":\"setting\",\"key\":\"fontSize\",\"value\":13}");
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), queued(core, resize));

    // The first size with an area is the show.
    core.paneSurface(term_block, &fake_window, 800, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    try expectLastResize(core, "\"columns\":100,\"rows\":37,\"cell_width_px\":8,\"cell_height_px\":16");
    core.paneSurface(term_block, &fake_window, 800, 600);
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));

    // A shown pane that collapses to nothing and comes back: the fit waits for the area.
    core.paneSurface(term_block, &fake_window, 0, 0);
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 2), queued(core, resize));
    try expectLastResize(core, "\"columns\":125,\"rows\":37,\"cell_width_px\":8,\"cell_height_px\":16");
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a take answer decides the owner: none listed is this client, another client is not" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, other);
    defer core.destroy();

    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));

    // The answer names a different client: it took the block right after. Not owned.
    try answerTake(core, other);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    // The next touch sends one take, and the keys after it none.
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));
    for (0..10) |_| core.key(term_block, 66, 0, 0, 0);
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));

    // `blocks: null`: the take succeeded, so this client is the owner. No take per key.
    const null_id = (try pendingId(core, .take)) orelse return error.NoTakeRequest;
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"blocks\":null}}}}", .{null_id});
    for (0..10) |_| core.key(term_block, 66, 0, 0, 0);
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));

    // The same for an answer that lists other blocks only, or no payload at all.
    try ownerChanged(core, other);
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 3), queued(core, own_block));
    const other_id = (try pendingId(core, .take)) orelse return error.NoTakeRequest;
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"blocks\":[{{\"block_id\":\"block:else\",\"owner\":\"" ++ other ++ "\"}}]}}}}", .{other_id});
    core.key(term_block, 66, 0, 0, 0);
    try testing.expectEqual(@as(usize, 3), queued(core, own_block));

    try ownerChanged(core, other);
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 4), queued(core, own_block));
    const bare_id = (try pendingId(core, .take)) orelse return error.NoTakeRequest;
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\"}}", .{bare_id});
    core.key(term_block, 66, 0, 0, 0);
    try testing.expectEqual(@as(usize, 4), queued(core, own_block));

    // Through all of it the size was asked for once.
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a pane hidden and shown within one take round trip is taken when the answer says it must" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, other);
    defer core.destroy();

    core.paneSurface(term_block, &fake_window, 1000, 600);
    core.paneSurface(term_block, null, 0, 0);
    core.paneSurface(term_block, &fake_window, 1000, 600);
    // One take in flight; the second show waits for its answer.
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    // Another client took the block before the answer: the second show takes it.
    try answerTake(core, other);
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));
    try answerTake(core, me);
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));

    // The usual case: the answer names this client and nothing more goes out.
    try ownerChanged(core, other);
    core.paneSurface(term_block, null, 0, 0);
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 3), queued(core, own_block));
    core.paneSurface(term_block, null, 0, 0);
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try answerTake(core, me);
    try testing.expectEqual(@as(usize, 3), queued(core, own_block));

    // A refusal does not send the pending take.
    try ownerChanged(core, other);
    core.paneSurface(term_block, null, 0, 0);
    core.paneSurface(term_block, &fake_window, 1000, 600);
    core.paneSurface(term_block, null, 0, 0);
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 4), queued(core, own_block));
    const id = (try pendingId(core, .take)) orelse return error.NoTakeRequest;
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"error\":{{\"code\":\"bad_request\",\"message\":\"no such block\",\"status\":400}}}}", .{id});
    try testing.expectEqual(@as(usize, 4), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a refused resize is no error and the next fit asks again" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();

    core.paneSurface(term_block, &fake_window, 1000, 600);
    const id = (try pendingId(core, .resize)) orelse return error.NoResizeRequest;
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"error\":{{\"code\":\"conflict\",\"message\":\"busy\",\"status\":409}}}}", .{id});
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, resize));
    // An accepted one is not repeated.
    const again = (try pendingId(core, .resize)) orelse return error.NoResizeRequest;
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{}}}}", .{again});
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, resize));
}

/// Drop the control connection and bootstrap a new one that attached `session:a` with
/// `block:t` owned by `owner`.
fn reconnect(core: *Core, owner: ?[]const u8) !void {
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    try bootstrapAgain(core, owner);
}

fn bootstrapAgain(core: *Core, owner: ?[]const u8) !void {
    const id = registerBootstrap(core);
    var buf: [1024]u8 = undefined;
    try receiveFmt(core,
        \\{{"type":"response","id":"{d}","payload":{{"attach_all":{{"sessions":[
        \\{{"session_id":"session:a","label":"a"}},{{"session_id":"session:b","label":"b"}}]}},
        \\"attached_sessions":[{{"session":{{"session_id":"session:a","label":"a"}},"view":{s}}}],"data_tickets":[]}}}}
    , .{ id, try sizeView(&buf, 2, owner) });
}

test "Core: a reconnect claims nothing and the next fit asks again" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, other);
    defer core.destroy();

    core.paneSurface(term_block, &fake_window, 1000, 600);
    try answerTake(core, me);

    // The server gave the block to the desktop while the phone was away. The pane is
    // still shown: nothing is claimed and nothing is asked.
    try reconnect(core, other);
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), queued(core, resize));
    // Nor when the server restored the block.
    try reconnect(core, me);
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), queued(core, resize));

    // The same size as before the drop is asked for again, once.
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    try expectLastResize(core, "\"columns\":125,\"rows\":37,\"cell_width_px\":8,\"cell_height_px\":16");
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));

    // A take that was in flight when the link dropped does not block the next one.
    try reconnect(core, other);
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try reconnect(core, other);
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a pane shown while the link is down is taken and sized when it is back" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, other);
    defer core.destroy();

    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    // The app comes back to the front during the reconnect.
    core.paneSurface(term_block, &fake_window, 1000, 600);
    core.key(term_block, 66, 0, 0, 0);
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), queued(core, resize));

    try bootstrapAgain(core, other);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    try expectLastResize(core, "\"columns\":125,\"rows\":37,\"cell_width_px\":8,\"cell_height_px\":16");
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: the owner is read from the view and from block_owner_changed" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    // A block this client made is its own from the start (`create`).
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));

    // Another session's event about a block of the same id changes nothing.
    try receiveFmt(core,
        \\{{"type":"event","seq":41,"payload":{{"type":"session_event","payload":{{"session_id":"session:b",
        \\"event":{{"type":"block_owner_changed","payload":{{"block_id":"{s}","owner":"{s}"}}}}}}}}}}
    , .{ term_block, other });
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));

    // No owner at all (the owner left and nobody stood in line): a touch takes.
    try receiveFmt(core,
        \\{{"type":"event","seq":42,"payload":{{"type":"session_event","payload":{{"session_id":"session:a",
        \\"event":{{"type":"block_owner_changed","payload":{{"block_id":"{s}","previous":"{s}","reason":"disown"}}}}}}}}}}
    , .{ term_block, me });
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try answerTake(core, me);

    // A newer view that names another owner: the next touch takes again.
    core.receive("{\"type\":\"event\",\"seq\":43,\"payload\":{\"type\":\"session_event\",\"payload\":{\"session_id\":\"session:a\",\"event\":{\"type\":\"session_view_changed\",\"payload\":{\"revision\":5}}}}}");
    const view_id = (try pendingId(core, .view)) orelse return error.NoViewRequest;
    var buf: [1024]u8 = undefined;
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{s}}}", .{ view_id, try sizeView(&buf, 5, other) });
    // The view alone sends nothing.
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

// ------------------------------------------- terminal size: preview surfaces

const other_block = "block:u";
const terminal_write = protocol.methods.terminalWrite;

/// Queued requests for `method` that name `block`.
fn queuedFor(core: *Core, method: []const u8, block: []const u8) usize {
    core.lock.lock();
    defer core.lock.unlock();
    var method_buf: [64]u8 = undefined;
    var block_buf: [64]u8 = undefined;
    const method_needle = std.fmt.bufPrint(&method_buf, "\"method\":\"{s}\"", .{method}) catch unreachable;
    const block_needle = std.fmt.bufPrint(&block_buf, "\"{s}\"", .{block}) catch unreachable;
    var n: usize = 0;
    for (core.outbox.items) |text| {
        if (std.mem.find(u8, text, method_needle) != null and std.mem.find(u8, text, block_needle) != null) n += 1;
    }
    return n;
}

/// Queued requests for every method but `method`. (A pane's data stream queues its own
/// `data.connect` at any time, so a count of everything is not stable.)
fn queuedApart(core: *Core, method: []const u8) usize {
    core.lock.lock();
    defer core.lock.unlock();
    var buf: [64]u8 = undefined;
    const needle = std.fmt.bufPrint(&buf, "\"method\":\"{s}\"", .{method}) catch unreachable;
    var n: usize = 0;
    for (core.outbox.items) |text| {
        if (std.mem.find(u8, text, needle) == null) n += 1;
    }
    return n;
}

/// Like `withTerminal`, with the terminals `block:t` and `block:u` side by side, both
/// owned by this client.
fn withTwoTerminals(recorder: *Recorder) !*Core {
    const core = try bootstrapped(recorder);
    errdefer core.destroy();
    core.receive("{\"type\":\"welcome\",\"protocol\":\"rex.control.v1\",\"client\":{\"id\":\"" ++ me ++ "\",\"reconnect_token\":\"\"},\"api_revision\":18}");
    const id = try shownAttachId(core);
    const view =
        \\{"session_id":"session:a","label":"a","revision":1,"active_window_id":"window:w","windows":[
        \\{"window_id":"window:w","label":"w","focused_block_id":"block:t","layers":[{"layer_id":"layer:l",
        \\"kind":"tiled","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"split":{"direction":"horizontal","ratio":0.5,
        \\"before":{"rect":[0,0,0.5,1],"block_id":"block:t"},"after":{"rect":[0.5,0,0.5,1],"block_id":"block:u"}}},
        \\"blocks":[{"block_id":"block:t","creator_name":"com.superlogical.terminal","owner":"client:me"},
        \\{"block_id":"block:u","creator_name":"com.superlogical.terminal","owner":"client:me"}]}]}]}
    ;
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"client_id\":\"" ++ me ++ "\",\"view\":{s}}}}}", .{ id, view });
    return core;
}

test "Core: a shown pane that becomes a preview sends nothing, and neither does a fit for it" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, other);
    defer core.destroy();

    core.paneSurface(term_block, &fake_window, 1000, 600);
    try answerTake(core, me);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));

    // The overview opens: the same surface, now a preview.
    core.panePreview(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    // A fit for another size (a pinch ended on it) asks for nothing while it is a preview.
    core.paneScale(term_block, 2, false);
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    core.panePreview(term_block, &fake_window, 1000, 500);
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a preview shown in place takes a block another client owns, and none this client owns" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, other);
    defer core.destroy();

    core.paneSurface(term_block, &fake_window, 1000, 600);
    try answerTake(core, me);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));

    // Into the overview and back with nothing changed: this client is the owner and the
    // server holds the size, so nothing is sent.
    core.panePreview(term_block, &fake_window, 1000, 600);
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));

    // The desktop takes the block while the pane is a preview: that sends nothing.
    core.panePreview(term_block, &fake_window, 1000, 600);
    try ownerChanged(core, other);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    // Shown in place: a take, as for a first surface, and no size the server holds already.
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    const take = try lastQueued(core, own_block);
    defer testing.allocator.free(take);
    try testing.expect(std.mem.find(u8, take, "\"payload\":{\"session_id\":\"session:a\",\"block_ids\":[\"" ++ term_block ++ "\"],\"mode\":\"take\"}") != null);
    try answerTake(core, me);

    // The fit changed while it was a preview (a pinch): shown again, the new one is asked.
    core.panePreview(term_block, &fake_window, 1000, 600);
    core.paneScale(term_block, 2, false);
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));
    try testing.expectEqual(@as(usize, 2), queued(core, resize));
    try expectLastResize(core, "\"columns\":62,\"rows\":18,\"cell_width_px\":16,\"cell_height_px\":32");
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: back from a preview on the pane that was shown takes nothing from another client" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, other);
    defer core.destroy();

    core.paneSurface(term_block, &fake_window, 1000, 600);
    try answerTake(core, me);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));

    // The desktop takes the terminal, then the overview opens and closes on the same tab.
    try ownerChanged(core, other);
    core.panePreview(term_block, &fake_window, 1000, 600);
    core.paneResume(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));

    // The pane is shown again: a touch on it takes the terminal, as before.
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    try answerTake(core, me);

    // The pane area changed while the overview was open: the size is asked, without a take.
    try ownerChanged(core, other);
    core.panePreview(term_block, &fake_window, 1000, 600);
    core.paneResume(term_block, &fake_window, 1000, 300);
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));
    try testing.expectEqual(@as(usize, 2), queued(core, resize));

    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a pane that was never shown is not resumed but shown, with its take" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, other);
    defer core.destroy();

    core.panePreview(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));
    core.paneResume(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a pane back after the screen was off takes nothing from another client" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, other);
    defer core.destroy();

    core.paneSurface(term_block, &fake_window, 1000, 600);
    try answerTake(core, me);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));

    // The desktop takes the terminal; the phone's screen goes off and comes back.
    try ownerChanged(core, other);
    core.paneSuspend(term_block);
    core.paneResume(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));

    // A touch on the pane takes the terminal, as before.
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a pane back from under the app's own sidebar or screen takes nothing and asks only for a changed size" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, other);
    defer core.destroy();

    core.paneSurface(term_block, &fake_window, 1000, 600);
    try answerTake(core, me);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));

    // Another device takes the terminal. The compact sidebar opens and closes: the pane's
    // view goes and a new one comes, with the size the pane had.
    try ownerChanged(core, other);
    core.paneSuspend(term_block);
    core.paneResume(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));

    // Settings opens and the window is rotated before it closes: the new size is asked for,
    // and the terminal stays the other device's.
    core.paneSuspend(term_block);
    core.paneResume(term_block, &fake_window, 1000, 300);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 2), queued(core, resize));

    // A key typed into the pane takes the terminal, as before.
    core.command("{\"op\":\"sendText\",\"block\":\"" ++ term_block ++ "\",\"text\":\"x\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));
    try testing.expectEqual(@as(usize, 2), queued(core, resize));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a setting asks for the shown pane and not for the preview beside it" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTwoTerminals(&recorder);
    defer core.destroy();

    // Both panes are shown, then the second one becomes a preview (its tab leaves the
    // workspace for a card).
    core.paneSurface(term_block, &fake_window, 1000, 600);
    core.paneSurface(other_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), queuedFor(core, resize, term_block));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, resize, other_block));
    core.panePreview(other_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 2), queued(core, resize));

    core.command("{\"op\":\"setting\",\"key\":\"fontSize\",\"value\":26}");
    try testing.expectEqual(@as(usize, 3), queued(core, resize));
    try testing.expectEqual(@as(usize, 2), queuedFor(core, resize, term_block));
    try expectLastResize(core, "\"columns\":62,\"rows\":18,\"cell_width_px\":16,\"cell_height_px\":32");
    core.command("{\"op\":\"setting\",\"key\":\"display\",\"value\":{\"pxPerSp\":1,\"panePaddingPx\":20}}");
    core.command("{\"op\":\"setting\",\"key\":\"fontLineHeight\",\"value\":1.5}");
    try testing.expectEqual(@as(usize, 4), queuedFor(core, resize, term_block));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, resize, other_block));
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: on a pane that is only a preview, touch and fit queue nothing and typing queues only the write" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, other);
    defer core.destroy();

    core.panePreview(term_block, &fake_window, 1000, 600);
    const before = queuedApart(core, protocol.methods.dataConnect);
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    core.command("{\"op\":\"setting\",\"key\":\"fontSize\",\"value\":26}");
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), queued(core, resize));
    try testing.expectEqual(@as(usize, 0), queued(core, terminal_write));

    // Typed text reaches the terminal without claiming it: the write and nothing else.
    // (One write per block is in flight, so the key waits for the text's answer.)
    core.command("{\"op\":\"sendText\",\"block\":\"" ++ term_block ++ "\",\"text\":\"ls\"}");
    core.key(term_block, 66, 0, 0, 0); // KEYCODE_ENTER
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), queued(core, resize));
    try testing.expectEqual(@as(usize, 1), queued(core, terminal_write));
    const write = try lastQueued(core, terminal_write);
    defer testing.allocator.free(write);
    try testing.expect(std.mem.find(u8, write, "\"payload\":{\"session_id\":\"session:a\",\"block_id\":\"" ++ term_block ++ "\",\"args\":{\"data\":\"ls\"}}") != null);
    try testing.expectEqual(before + 1, queuedApart(core, protocol.methods.dataConnect));

    // Its first surface as a shown pane is the show: one take, one size.
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    try expectLastResize(core, "\"columns\":62,\"rows\":18,\"cell_width_px\":16,\"cell_height_px\":32");
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a preview surface taken away leaves a pane without a surface, as paneSurface does" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();

    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    // A shown pane loses its surface through panePreview: not shown any more.
    core.panePreview(term_block, null, 0, 0);
    core.paneScale(term_block, 2, false);
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, resize));
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 2), queued(core, resize));

    // A preview loses its surface: the pane is not a preview any more, so a touch for it
    // takes the block as for any pane without a surface.
    core.panePreview(term_block, &fake_window, 1000, 600);
    try ownerChanged(core, other);
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));
    core.panePreview(term_block, null, 0, 0);
    core.command("{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 2), queued(core, resize));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

// --------------------------------------------- sessions, tabs and their intents
//
// The core is attached to the selected session and follows the view of every other one.
// These tests answer its requests by hand; blocks are terminals only where a test needs
// what a terminal reports (a terminal of the selected session gets a pane and a stream).

const Tab = struct { window: []const u8, label: []const u8 = "w", blocks: []const []const u8, focused: ?[]const u8 = null };

/// A `session.view` value: each tab holds its blocks in one tiled layer.
fn tabsView(a: std.mem.Allocator, session: []const u8, revision: i64, active: ?[]const u8, tabs: []const Tab, terminal: bool) ![]u8 {
    var out: std.ArrayList(u8) = .empty;
    try out.print(a, "{{\"session_id\":\"{s}\",\"label\":\"x\",\"revision\":{d}", .{ session, revision });
    if (active) |w| try out.print(a, ",\"active_window_id\":\"{s}\"", .{w});
    try out.appendSlice(a, ",\"windows\":[");
    for (tabs, 0..) |t, i| {
        if (i > 0) try out.append(a, ',');
        try out.print(a, "{{\"window_id\":\"{s}\",\"label\":\"{s}\"", .{ t.window, t.label });
        if (t.focused) |f| try out.print(a, ",\"focused_block_id\":\"{s}\"", .{f});
        try out.appendSlice(a, ",\"layers\":[{\"layer_id\":\"layer:l\",\"kind\":\"tiled\",\"bounds\":[0,0,1,1],\"layout\":null,\"blocks\":[");
        for (t.blocks, 0..) |b, j| {
            if (j > 0) try out.append(a, ',');
            try out.print(a, "{{\"block_id\":\"{s}\",\"label\":\"shell\"{s}}}", .{ b, if (terminal) ",\"creator_name\":\"com.superlogical.terminal\"" else "" });
        }
        try out.appendSlice(a, "]}]}");
    }
    try out.appendSlice(a, "]}");
    return out.toOwnedSlice(a);
}

/// Requests queued since the link came up.
fn sent(core: *Core) usize {
    core.lock.lock();
    defer core.lock.unlock();
    return core.outbox.items.len;
}

/// Id of the newest queued request for `method` whose text holds `needle`.
fn requestId(core: *Core, method: []const u8, needle: []const u8) !u64 {
    core.lock.lock();
    defer core.lock.unlock();
    var buf: [96]u8 = undefined;
    const wanted = try std.fmt.bufPrint(&buf, "\"method\":\"{s}\"", .{method});
    var i = core.outbox.items.len;
    while (i > 0) {
        i -= 1;
        const text = core.outbox.items[i];
        if (std.mem.find(u8, text, wanted) == null or std.mem.find(u8, text, needle) == null) continue;
        const start = (std.mem.find(u8, text, "\"id\":\"") orelse continue) + 6;
        const end = std.mem.findScalarPos(u8, text, start, '"') orelse continue;
        return std.fmt.parseUnsigned(u64, text[start..end], 10);
    }
    return error.NoSuchRequest;
}

fn answer(core: *Core, id: u64, payload: []const u8) !void {
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{s}}}", .{ id, payload });
}

fn answerError(core: *Core, id: u64, code: []const u8) !void {
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"error\":{{\"code\":\"{s}\",\"message\":\"no\",\"status\":404}}}}", .{ id, code });
}

/// An event of `session`, as the server wraps it.
fn sessionEvent(core: *Core, session: []const u8, kind: []const u8, payload: []const u8) !void {
    try receiveFmt(core,
        \\{{"type":"event","seq":50,"payload":{{"type":"session_event","payload":{{"session_id":"{s}",
        \\"event":{{"type":"{s}","payload":{s}}}}}}}}}
    , .{ session, kind, payload });
}

fn blockEvent(core: *Core, session: []const u8, block: []const u8, name: []const u8, payload: []const u8) !void {
    var buf: [512]u8 = undefined;
    const text = try std.fmt.bufPrint(&buf, "{{\"block_id\":\"{s}\",\"creator_name\":\"com.superlogical.terminal\",\"name\":\"{s}\",\"payload\":{s}}}", .{ block, name, payload });
    try sessionEvent(core, session, "block_event", text);
}

/// The newest queued request for `method` is exactly this one.
fn expectRequest(core: *Core, comptime method: []const u8, comptime payload: []const u8) !void {
    const text = try lastQueued(core, method);
    defer testing.allocator.free(text);
    const want = "\"method\":\"" ++ method ++ "\",\"payload\":" ++ payload ++ "}";
    if (!std.mem.endsWith(u8, text, want)) {
        std.debug.print("request\n  {s}\ndoes not end with\n  {s}\n", .{ text, want });
        return error.TestExpectedEqual;
    }
}

/// `newWindow` asked the pane whose request text holds `needle` where its shell is, and made
/// no tab yet: the tab comes with the answer. `made` is how many `session.new_window`
/// requests were queued before.
fn expectAsk(core: *Core, needle: []const u8, made: usize) !void {
    try testing.expectEqual(made, queued(core, "session.new_window"));
    _ = try requestId(core, pwd_method, needle);
}

/// The last requests queued are for these methods, in this order.
fn expectTail(core: *Core, methods: []const []const u8) !void {
    core.lock.lock();
    defer core.lock.unlock();
    const items = core.outbox.items;
    try testing.expect(items.len >= methods.len);
    for (methods, items[items.len - methods.len ..]) |method, text| {
        var buf: [96]u8 = undefined;
        const wanted = try std.fmt.bufPrint(&buf, "\"method\":\"{s}\"", .{method});
        if (std.mem.find(u8, text, wanted) == null) {
            std.debug.print("expected {s}, queued {s}\n", .{ method, text });
            return error.TestExpectedEqual;
        }
    }
}

/// The `tabs` of `session` in the state published last; none when the state has no
/// `tabs` for it (see `knowsTabs`).
fn tabsOf(recorder: *Recorder, a: std.mem.Allocator, session: []const u8) ![]const std.json.Value {
    for (model.items(try recorder.lastValue(a, "sessions"))) |s| {
        if (std.mem.eql(u8, model.str(model.get(s, "id")) orelse "", session)) return model.items(model.get(s, "tabs"));
    }
    return error.NoSuchSession;
}

/// Whether the state published last has `tabs` for `session`: left out while its windows
/// are not known, a list (also an empty one) once they are.
fn knowsTabs(recorder: *Recorder, a: std.mem.Allocator, session: []const u8) !bool {
    for (model.items(try recorder.lastValue(a, "sessions"))) |s| {
        if (!std.mem.eql(u8, model.str(model.get(s, "id")) orelse "", session)) continue;
        const tabs = model.get(s, "tabs") orelse return false;
        try testing.expect(tabs == .array);
        return true;
    }
    return error.NoSuchSession;
}

fn field(v: std.json.Value, name: []const u8) []const u8 {
    return model.str(model.get(v, name)) orelse "<none>";
}

const view_method = protocol.methods.sessionView;
const process_method = protocol.methods.terminalProcess;
const pwd_method = protocol.methods.terminalPwd;

test "Core: a selected terminal's process supplies the same tab and window icon hint" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();

    const tabs = try tabsOf(&recorder, a, "session:a");
    try testing.expect(model.get(tabs[0], "icon") == null);
    try answer(core, try requestId(core, process_method, "\"" ++ term_block ++ "\""),
        \\{"last_exit":null,"child":{"name":"bash","path":"/usr/bin/bash"},
        \\"foreground":{"name":"nvim","path":"/usr/bin/nvim","cwd":"/fixture/home"},"home":"/fixture/home"}
    );

    const tab = (try tabsOf(&recorder, a, "session:a"))[0];
    const window = (try recorder.lastValue(a, "windows")).array.items[0];
    try testing.expectEqualStrings("nvim", field(tab, "program"));
    for ([_]std.json.Value{ tab, window }) |item| {
        try testing.expectEqualStrings("nvim", field(item, "icon"));
        try testing.expectEqualStrings("w", field(item, "label"));
    }
}

test "Core: a new tab starts where the focused pane's shell last reported it was" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const shell = "{\"session_id\":\"session:a\",\"layout\":{\"block\":{\"flavor\":\"com.superlogical.terminal.shell\"";
    const term = "\"" ++ term_block ++ "\"";

    // The pane is asked first. With no report and nothing known, the server starts in the home directory.
    core.command("{\"op\":\"newWindow\"}");
    try expectAsk(core, term, 0);
    try answer(core, try requestId(core, pwd_method, term), "{}");
    try expectRequest(core, "session.new_window", shell ++ "}},\"focus\":true}");

    // With no report, the directory the tab shows as ~/… goes absolute: the server does not expand `~`.
    try answer(core, try requestId(core, process_method, term),
        \\{"last_exit":null,"foreground":{"name":"zsh","cwd":"/fixture/home/src/app"},"home":"/fixture/home"}
    );
    core.command("{\"op\":\"newWindow\"}");
    try answer(core, try requestId(core, pwd_method, term), "{}");
    try expectRequest(core, "session.new_window", shell ++ ",\"options\":{\"cwd\":\"/fixture/home/src/app\"}}},\"focus\":true}");

    // A report as a file URL is decoded, and wins over what the tab shows.
    core.command("{\"op\":\"newWindow\"}");
    try answer(core, try requestId(core, pwd_method, term),
        \\{"pwd":"file://localhost/fixture/home/my%20docs","owner":{"pid":7,"name":"zsh"}}
    );
    try expectRequest(core, "session.new_window", shell ++ ",\"options\":{\"cwd\":\"/fixture/home/my docs\"}}},\"focus\":true}");

    // A program that moved itself elsewhere: the shell's report says where the tab starts,
    // as in the desktop app (#354).
    try blockEvent(core, "session:a", term_block, "process_changed", "{\"generation\":2}");
    try answer(core, try requestId(core, process_method, term),
        \\{"foreground":{"name":"python3","cwd":"/srv/app"},"home":"/fixture/home"}
    );
    core.command("{\"op\":\"newWindow\"}");
    try answer(core, try requestId(core, pwd_method, term), "{\"pwd\":\"/fixture/home/src/app\"}");
    try expectRequest(core, "session.new_window", shell ++ ",\"options\":{\"cwd\":\"/fixture/home/src/app\"}}},\"focus\":true}");

    // A pane that cannot answer any more: its tab's directory is sent all the same.
    core.command("{\"op\":\"newWindow\"}");
    try answerError(core, try requestId(core, pwd_method, term), "not_found");
    try expectRequest(core, "session.new_window", shell ++ ",\"options\":{\"cwd\":\"/srv/app\"}}},\"focus\":true}");
    try testing.expectEqual(@as(usize, 5), queued(core, "session.new_window"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a new tab in a followed session starts where that session's active tab is" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();

    // The lead of `window:b2`, the active tab of `session:b`, is `block:b3`.
    try answer(core, try requestId(core, process_method, "\"block:b3\""),
        \\{"foreground":{"name":"vim","cwd":"/home/alice/notes"},"home":"/home/alice"}
    );
    // Another tab's answer without `home` keeps the home already known, so `~` still expands.
    try answer(core, try requestId(core, process_method, "\"block:b1\""),
        \\{"foreground":{"name":"zsh","cwd":"/srv"}}
    );
    // Its pane is asked first, before the session is selected, which ends its follow.
    // The session is attached already: showing it detaches and attaches nothing.
    core.command("{\"op\":\"newWindow\",\"session\":\"session:b\"}");
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:b"));
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try expectAsk(core, "\"block:b3\"", 0);
    try answer(core, try requestId(core, pwd_method, "\"block:b3\""), "{}");
    try expectRequest(core, "session.new_window", "{\"session_id\":\"session:b\",\"layout\":{\"block\":{\"flavor\":\"com.superlogical.terminal.shell\",\"options\":{\"cwd\":\"/home/alice/notes\"}}},\"focus\":true}");
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: the tab the newWindow intent made is told to the app by the id its answer named (#634)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();

    // Asked at once, where the focused pane is no terminal: nothing is told before the answer. Without a number, -1 is told.
    core.command("{\"op\":\"newWindow\"}");
    const at_once = try requestId(core, "session.new_window", "\"session:a\"");
    try testing.expectEqual(@as(usize, 0), recorder.created.items.len);
    try answer(core, at_once, "{\"window_id\":\"window:a9\",\"block_ids\":[\"block:a9\"]}");
    try recorder.expectCreated("session:a", "window:a9", -1);

    // The pane is asked first, and the tab comes with that answer: told then, not when the pane answered.
    core.command("{\"op\":\"newWindow\",\"session\":\"session:b\",\"tag\":41}");
    try expectAsk(core, "\"block:b3\"", 1);
    try answer(core, try requestId(core, pwd_method, "\"block:b3\""), "{}");
    const asked = try requestId(core, "session.new_window", "\"session:b\"");
    try testing.expectEqual(@as(usize, 0), recorder.created.items.len);
    try answer(core, asked, "{\"window_id\":\"window:b9\",\"block_ids\":[\"block:b9\"]}");
    try recorder.expectCreated("session:b", "window:b9", 41);

    // Refused: the error is the app's, and no tab is.
    core.command("{\"op\":\"newWindow\",\"session\":\"session:a\",\"tag\":42}");
    try answerError(core, try requestId(core, "session.new_window", "\"session:a\""), "internal");
    try testing.expectEqual(@as(usize, 0), recorder.created.items.len);
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
}

test "Core: a link that ends before the answer tells of no tab, and keeps none (#634)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();

    core.command("{\"op\":\"newWindow\"}");
    try testing.expect(try pendingId(core, .new_tab) != null);
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    try testing.expect(try pendingId(core, .new_tab) == null);
    try testing.expectEqual(@as(usize, 0), recorder.created.items.len);
}

test "Core: the session the newSession intent made is told to the app by the id its answer named (#634)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try bootstrapped(&recorder);
    defer core.destroy();

    core.command("{\"op\":\"newSession\",\"tag\":7}");
    const id = (try pendingId(core, .create_session)) orelse return error.NoCreateRequest;
    try testing.expectEqual(@as(usize, 0), recorder.created.items.len);
    try answer(core, id, "{\"session_id\":\"session:new\"}");
    try recorder.expectCreated("session:new", "", 7);

    // Parked when its answer came: not shown, and still the session the person made.
    core.command("{\"op\":\"newSession\",\"tag\":8}");
    core.command("{\"op\":\"park\"}");
    try answer(core, (try pendingId(core, .create_session)) orelse return error.NoCreateRequest, "{\"session_id\":\"session:later\"}");
    try testing.expect(core.selected == null);
    try recorder.expectCreated("session:later", "", 8);

    // Refused: an error, and no session told.
    core.command("{\"op\":\"newSession\",\"tag\":9}");
    try answerError(core, (try pendingId(core, .create_session)) orelse return error.NoCreateRequest, "internal");
    try testing.expectEqual(@as(usize, 0), recorder.created.items.len);
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
}

test "Core: a new tab right after selecting a followed session starts where that session's active tab is" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();

    try answer(core, try requestId(core, process_method, "\"block:b3\""),
        \\{"foreground":{"name":"vim","cwd":"/home/alice/notes"},"home":"/home/alice"}
    );
    // Selecting the session makes the followed view its own: its panes start from what
    // its tabs knew.
    core.selectSession("session:b");
    core.command("{\"op\":\"newWindow\"}");
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:b"));
    try expectAsk(core, "\"block:b3\"", 0);
    try answer(core, try requestId(core, pwd_method, "\"block:b3\""), "{}");
    try expectRequest(core, "session.new_window", "{\"session_id\":\"session:b\",\"layout\":{\"block\":{\"flavor\":\"com.superlogical.terminal.shell\",\"options\":{\"cwd\":\"/home/alice/notes\"}}},\"focus\":true}");
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

/// `bootstrapped`, with the attach of `session:a` answered (one tab, `window:a1`, whose
/// block `block:a1` is no terminal), and the attach and the view of `session:b` answered:
/// three tabs of terminals, `window:b2` active with two panes and the focus on `block:b3`.
fn following(recorder: *Recorder, a: std.mem.Allocator) !*Core {
    const core = try bootstrapped(recorder);
    errdefer core.destroy();
    const attach_id = try requestId(core, "session.attach", "\"session:a\"");
    const own = try tabsView(a, "session:a", 1, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{"block:a1"}, .focused = "block:a1" }}, false);
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"client_id\":\"client:me\",\"view\":{s}}}}}", .{ attach_id, own });
    const followed = try tabsView(a, "session:b", 7, "window:b2", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"} },
        .{ .window = "window:b2", .label = "editor", .blocks = &.{ "block:b2", "block:b3" }, .focused = "block:b3" },
        .{ .window = "window:b3", .blocks = &.{"block:b4"} },
    }, true);
    try answerAttach(core, followed);
    try answer(core, try requestId(core, view_method, "\"session:b\""), followed);
    return core;
}

fn counts(core: *Core) struct { follows: usize, leads: usize, panes: usize, beside: usize } {
    core.lock.lock();
    defer core.lock.unlock();
    return .{ .follows = core.follows.count(), .leads = core.leads.count(), .panes = core.entries.count(), .beside = core.beside.count() };
}

/// 2026-11-20T10:00:00Z in epoch milliseconds.
const at_1000: i64 = 1795168800_000;

fn report(a: std.mem.Allocator, records: []const u8) !core_mod.Report {
    const text = try std.fmt.allocPrint(a, "{{\"records\":[{s}]}}", .{records});
    return core_mod.worstActivity(try std.json.parseFromSliceLeaky(std.json.Value, a, text, .{}));
}

test "worstActivity: the most urgent state, since the earliest record that carries it" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const none: ?i64 = null;

    // The time is the one of the record that decides the state, not the newest or the
    // oldest of all: the program that waits is what the row times.
    var r = try report(a,
        \\{"id":"a","state":"working","updated_at":"2026-11-20T09:00:00Z"},
        \\{"id":"b","state":"blocked","updated_at":"2026-11-20T10:03:00Z"},
        \\{"id":"c","state":"done","updated_at":"2026-11-20T10:05:00Z"}
    );
    try testing.expectEqual(model.Activity.blocked, r.activity);
    try testing.expectEqual(@as(?i64, at_1000 + 180_000), r.since);
    // The same with the urgent record first.
    r = try report(a,
        \\{"state":"blocked","updated_at":"2026-11-20T10:03:00Z"},
        \\{"state":"working","updated_at":"2026-11-20T09:00:00Z"}
    );
    try testing.expectEqual(@as(?i64, at_1000 + 180_000), r.since);

    // Several records in that state: the earliest, in whatever order and on whatever
    // clock they are written (19:05+09:00 is 10:05Z).
    r = try report(a,
        \\{"id":"a","state":"working","updated_at":"2026-11-20T19:05:00+09:00"},
        \\{"id":"b","state":"working","updated_at":"2026-11-20T10:00:00.250Z"},
        \\{"id":"c","state":"working","updated_at":"2026-11-20T10:03:00Z"}
    );
    try testing.expectEqual(model.Activity.working, r.activity);
    try testing.expectEqual(@as(?i64, at_1000 + 250), r.since);
    // One of them without a time that can be read: the others still say since when.
    r = try report(a,
        \\{"id":"a","state":"working"},
        \\{"id":"b","state":"working","updated_at":"2026-11-20T10:03:00Z"},
        \\{"id":"c","state":"working","updated_at":"yesterday"}
    );
    try testing.expectEqual(@as(?i64, at_1000 + 180_000), r.since);

    // The urgent record has no time: none, rather than the time of a lesser record.
    r = try report(a,
        \\{"state":"working","updated_at":"2026-11-20T10:00:00Z"},
        \\{"state":"error","updated_at":"soon"}
    );
    try testing.expectEqual(model.Activity.@"error", r.activity);
    try testing.expectEqual(none, r.since);
    r = try report(a, "{\"state\":\"done\",\"updated_at\":12}");
    try testing.expectEqual(model.Activity.done, r.activity);
    try testing.expectEqual(none, r.since);

    // Idle, an unknown state and no record at all time nothing.
    r = try report(a,
        \\{"state":"idle","updated_at":"2026-11-20T10:00:00Z"},
        \\{"state":"paused","updated_at":"2026-11-20T10:00:00Z"}
    );
    try testing.expectEqual(model.Activity.idle, r.activity);
    try testing.expectEqual(none, r.since);
    try testing.expectEqual(core_mod.Report{}, try report(a, ""));
    try testing.expectEqual(core_mod.Report{}, core_mod.worstActivity(.null));
}

test "Core: selected and followed tab metadata from the Rex terminal methods" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    try answer(core, try requestId(core, view_method, "\"session:b\""), try tabsView(a, "session:b", 3, "window:b1", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"}, .focused = "block:b1" },
    }, true));

    // An example Rex payload with only the fields used here.
    // Its version-named process is deliberately indistinguishable from the control.
    for ([_][]const u8{ "session:a", "session:b" }, [_][]const u8{ term_block, "block:b1" }) |session, block| {
        const target = try std.fmt.allocPrint(a, "\"{s}\"", .{block});
        try answer(core, try requestId(core, process_method, target),
            \\{"foreground":{"name":"2.1.329","path":"/fixture/bin/2.1.329","invoked_path":"/fixture/bin/2.1.329","argv0":"/fixture/bin/2.1.329"}}
        );
        try blockEvent(core, session, block, "title_changed", "{\"title\":\"Example Claude terminal\"}");
        // A slower initial title query must not undo the OSC event.
        try answer(core, try requestId(core, protocol.methods.terminalTitle, target), "{\"title\":\"stale\"}");
        try answer(core, try requestId(core, protocol.methods.terminalProgramStatus, target),
            \\{"records":[{"id":"worker","state":"working","app":"claude-code","effective_app":"claude-code","title":"Example Claude thread · Deployment check"}]}
        );
        var tab = (try tabsOf(&recorder, a, session))[0];
        try testing.expectEqualStrings("claude", field(tab, "icon"));
        try testing.expectEqualStrings("2.1.329", field(tab, "program"));
        if (std.mem.eql(u8, session, "session:a")) {
            // A pane of the selected session names its program as a tab does, so a layer behind a tile can (#217).
            const info = model.get(try recorder.lastValue(a, "blocks"), block).?;
            try testing.expectEqualStrings("claude", field(info, "icon"));
        }
        try testing.expectEqualStrings("Example Claude terminal", field(tab, "title"));
        try testing.expectEqualStrings("Example Claude thread · Deployment check", field(tab, "statusTitle"));

        try blockEvent(core, session, block, "program_status_changed", "{}");
        try answer(core, try requestId(core, protocol.methods.terminalProgramStatus, target),
            \\{"records":[{"id":"worker","state":"working","effective_app":"omp","title":"Renamed thread"}]}
        );
        tab = (try tabsOf(&recorder, a, session))[0];
        try testing.expectEqualStrings("omp", field(tab, "icon"));
        try testing.expectEqualStrings("Renamed thread", field(tab, "statusTitle"));
        for ([_][]const u8{ "Checking patch", "Running tests" }) |summary| {
            try blockEvent(core, session, block, "program_status_changed", "{}");
            const response = try std.fmt.allocPrint(a, "{{\"records\":[{{\"state\":\"working\",\"msg\":\"{s}\"}}]}}", .{summary});
            try answer(core, try requestId(core, protocol.methods.terminalProgramStatus, target), response);
            tab = (try tabsOf(&recorder, a, session))[0];
            try testing.expect(model.get(tab, "statusTitle") == null);
            try testing.expectEqualStrings(summary, field(tab, "statusSummary"));
            if (std.mem.eql(u8, session, "session:a")) {
                const info = model.get(try recorder.lastValue(a, "blocks"), block).?;
                try testing.expectEqualStrings(summary, field(info, "statusSummary"));
            }
        }
        // OSC 7501 progress reaches the tab and the pane while the program works, and leaves with the report (#250).
        try blockEvent(core, session, block, "program_status_changed", "{}");
        try answer(core, try requestId(core, protocol.methods.terminalProgramStatus, target),
            \\{"records":[{"state":"working","progress":30,"msg":"Indexing files"}]}
        );
        tab = (try tabsOf(&recorder, a, session))[0];
        try testing.expectEqual(@as(i64, 30), model.int(model.get(tab, "progress")).?);
        if (std.mem.eql(u8, session, "session:a")) {
            const info = model.get(try recorder.lastValue(a, "blocks"), block).?;
            try testing.expectEqual(@as(i64, 30), model.int(model.get(info, "progress")).?);
        }
        try blockEvent(core, session, block, "program_status_changed", "{}");
        try answer(core, try requestId(core, protocol.methods.terminalProgramStatus, target),
            \\{"records":[{"state":"working","progress":70,"msg":"Indexing files"}]}
        );
        tab = (try tabsOf(&recorder, a, session))[0];
        try testing.expectEqual(@as(i64, 70), model.int(model.get(tab, "progress")).?);
        try blockEvent(core, session, block, "program_status_changed", "{}");
        try answer(core, try requestId(core, protocol.methods.terminalProgramStatus, target),
            \\{"records":[{"state":"done","msg":"Indexed"}]}
        );
        tab = (try tabsOf(&recorder, a, session))[0];
        try testing.expect(model.get(tab, "progress") == null);
        try blockEvent(core, session, block, "program_status_removed", "{}");
        try answer(core, try requestId(core, protocol.methods.terminalProgramStatus, target), "{\"records\":[]}");
        tab = (try tabsOf(&recorder, a, session))[0];
        try testing.expectEqualStrings("2.1.329", field(tab, "icon"));
        if (std.mem.eql(u8, session, "session:a")) {
            const info = model.get(try recorder.lastValue(a, "blocks"), block).?;
            try testing.expectEqualStrings("2.1.329", field(info, "icon"));
        }
        try testing.expect(model.get(tab, "statusTitle") == null);
        try testing.expect(model.get(tab, "statusSummary") == null);
        try testing.expect(model.get(tab, "reportedIdle") == null);
    }
}

test "Core: a session switch refreshes the status still pending on the old pane" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const status = protocol.methods.terminalProgramStatus;
    try answer(core, try requestId(core, process_method, term_block), "{\"foreground\":{\"name\":\"codex\"}}");
    try answer(core, try requestId(core, status, term_block), "{\"records\":[{\"state\":\"working\"}]}");
    try blockEvent(core, "session:a", term_block, "program_status_changed", "{}");
    const pane_request = try requestId(core, status, term_block);
    core.selectSession("session:b");
    const tab = (try tabsOf(&recorder, a, "session:a"))[0];
    try testing.expectEqualStrings("codex", field(tab, "program"));
    try testing.expectEqualStrings("working", field(tab, "activity"));
    const lead_request = try requestId(core, status, term_block);
    try testing.expect(lead_request > pane_request);
    const done = "{\"records\":[{\"state\":\"done\"}]}";
    try answer(core, pane_request, done);
    try answer(core, lead_request, done);
    try testing.expectEqualStrings("done", field((try tabsOf(&recorder, a, "session:a"))[0], "activity"));
}

test "Core: a late working response cannot restart the selected tab's completed task" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const method = protocol.methods.terminalProgramStatus;
    const first = try requestId(core, method, term_block);
    try blockEvent(core, "session:a", term_block, "program_status_changed", "{}");
    const second = try requestId(core, method, term_block);
    try testing.expect(second > first);
    try answer(core, second, "{\"records\":[{\"state\":\"done\",\"title\":\"Ready to review\"}]}");
    try answer(core, first, "{\"records\":[{\"state\":\"working\",\"title\":\"Building\"}]}");
    const tab = (try tabsOf(&recorder, arena.allocator(), "session:a"))[0];
    try testing.expectEqualStrings("done", field(tab, "activity"));
    try testing.expectEqualStrings("Ready to review", field(tab, "statusTitle"));
}

test "Core: a dropped selected title change recovers the final title without its spinner" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const method = protocol.methods.terminalTitle;
    const initial = try requestId(core, method, term_block);
    try blockEvent(core, "session:a", term_block, "title_changed", "{\"title\":\"⠋ Build\"}");
    try testing.expectEqualStrings("⠋ Build", field((try tabsOf(&recorder, a, "session:a"))[0], "title"));

    try receiveFmt(core,
        \\{{"type":"event","seq":60,"payload":{{"type":"event_dropped","payload":{{"event_type":"block_event",
        \\"session_id":"session:a","block_id":"{s}","block_event_name":"title_changed","size":70000}}}}}}
    , .{term_block});
    const recovery = try requestId(core, method, term_block);
    try testing.expect(recovery > initial);
    try answer(core, recovery, "{\"title\":\"Build\"}");
    try answer(core, initial, "{\"title\":\"⠋ Build\"}");
    try testing.expectEqualStrings("Build", field((try tabsOf(&recorder, a, "session:a"))[0], "title"));
    const info = model.get(try recorder.lastValue(a, "blocks"), term_block).?;
    try testing.expectEqualStrings("Build", field(info, "title"));
}

test "Core: a session switch during lost title recovery removes the old Codex spinner" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const method = protocol.methods.terminalTitle;
    try answer(core, try requestId(core, process_method, term_block), "{\"foreground\":{\"name\":\"codex\"}}");
    const initial = try requestId(core, method, term_block);
    try blockEvent(core, "session:a", term_block, "title_changed", "{\"title\":\"⠋ Build\"}");
    try testing.expectEqualStrings("⠋ Build", field((try tabsOf(&recorder, a, "session:a"))[0], "title"));

    try receiveFmt(core,
        \\{{"type":"event","seq":60,"payload":{{"type":"event_dropped","payload":{{"event_type":"block_event",
        \\"session_id":"session:a","block_id":"{s}","block_event_name":"title_changed","size":70000}}}}}}
    , .{term_block});
    const recovery = try requestId(core, method, term_block);
    try testing.expect(recovery > initial);
    core.selectSession("session:b");
    const lead_request = try requestId(core, method, term_block);
    try testing.expect(lead_request > recovery);
    try answer(core, lead_request, "{\"title\":\"Build\"}");
    try answer(core, recovery, "{\"title\":\"⠋ Old\"}");
    try testing.expectEqualStrings("Build", field((try tabsOf(&recorder, a, "session:a"))[0], "title"));
}

test "Core: a working cargo child leaves the Codex conversation identity on the tab" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const status = protocol.methods.terminalProgramStatus;
    try blockEvent(core, "session:a", term_block, "title_changed", "{\"title\":\"⠋ Build\"}");

    // Codex can be identified by the root report even while cargo is in the foreground.
    try answer(core, try requestId(core, process_method, term_block), "{\"foreground\":{\"name\":\"cargo\"}}");
    try answer(core, try requestId(core, status, term_block),
        \\{"records":[{"id":"worker","app":"cargo","state":"working","msg":"Compiling"},
        \\{"app":"codex","state":"idle"}]}
    );
    var tab = (try tabsOf(&recorder, a, "session:a"))[0];
    try testing.expectEqualStrings("codex", field(tab, "icon"));
    try testing.expectEqualStrings("working", field(tab, "activity"));
    try testing.expectEqualStrings("Compiling", field(tab, "statusSummary"));

    // The process can also identify Codex when only its child reports a status.
    try blockEvent(core, "session:a", term_block, "process_changed", "{}");
    try answer(core, try requestId(core, process_method, term_block), "{\"foreground\":{\"name\":\"node\",\"argv0\":\"/bin/codex\"}}");
    try blockEvent(core, "session:a", term_block, "program_status_changed", "{}");
    try answer(core, try requestId(core, status, term_block), "{\"records\":[{\"id\":\"worker\",\"app\":\"cargo\",\"state\":\"working\"}]}");
    tab = (try tabsOf(&recorder, a, "session:a"))[0];
    try testing.expectEqualStrings("codex", field(tab, "icon"));
    try testing.expectEqualStrings("working", field(tab, "activity"));
    try testing.expectEqualStrings("⠋ Build", field(tab, "title"));
    try testing.expect(model.get(tab, "statusTitle") == null);
}

test "Core: an explicit empty terminal title supersedes a stale selected or followed view" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    for ([_][]const u8{ "session:a", "session:b" }, [_][]const u8{ "block:a", "block:b" }, 0..) |session, block, i| {
        const view = try std.fmt.allocPrint(a,
            \\{{"session_id":"{s}","revision":1,"windows":[{{"window_id":"w","layers":[{{"kind":"tiled","blocks":[
            \\{{"block_id":"{s}","creator_name":"com.superlogical.terminal","title":"⠋ Old thread","label":"shell"}}]}}]}}]}}
        , .{ session, block });
        if (i == 0) {
            const id = try shownAttachId(core);
            try answer(core, id, try std.fmt.allocPrint(a, "{{\"client_id\":\"client:me\",\"view\":{s}}}", .{view}));
        } else {
            try answer(core, try requestId(core, view_method, session), view);
        }
        const before = (try tabsOf(&recorder, a, session))[0];
        try testing.expectEqualStrings("⠋ Old thread", field(before, "title"));
        try blockEvent(core, session, block, "title_changed", "{\"title\":\"\"}");
        try answer(core, try requestId(core, protocol.methods.terminalTitle, block), "{\"title\":\"⠋ Old thread\"}");
        const after = (try tabsOf(&recorder, a, session))[0];
        try testing.expectEqualStrings("shell", field(after, "title"));
        try testing.expect(model.boolean(model.get(after, "titleIsLabel")).?);
        if (i == 0) {
            const info = model.get(try recorder.lastValue(a, "blocks"), block).?;
            try testing.expectEqualStrings("shell", field(info, "title"));
            try testing.expect(model.boolean(model.get(info, "titleIsLabel")).?);
        }
    }
}

test "Core: an updated report time is published even when the activity stays the same" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const status_method = protocol.methods.terminalProgramStatus;

    // A followed session: the lead of its tab.
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    try answer(core, try requestId(core, view_method, "\"session:b\""), try tabsView(a, "session:b", 3, "window:b1", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"}, .focused = "block:b1" },
    }, true));
    try answer(core, try requestId(core, status_method, "\"block:b1\""),
        \\{"records":[{"id":"","state":"working","updated_at":"2026-11-20T10:00:00Z"}]}
    );
    var tab = (try tabsOf(&recorder, a, "session:b"))[0];
    try testing.expectEqualStrings("working", field(tab, "activity"));
    try testing.expectEqual(@as(?i64, at_1000), model.int(model.get(tab, "since")));

    // The program reports the same state again later, so the row counts from that report.
    try blockEvent(core, "session:b", "block:b1", "program_status_changed", "{\"id\":\"\"}");
    try answer(core, try requestId(core, status_method, "\"block:b1\""),
        \\{"records":[{"id":"","state":"working","updated_at":"2026-11-20T10:03:00Z"}]}
    );
    tab = (try tabsOf(&recorder, a, "session:b"))[0];
    try testing.expectEqual(@as(?i64, at_1000 + 180_000), model.int(model.get(tab, "since")));
    // The same answer once more publishes nothing.
    const published = recorder.states.items.len;
    try blockEvent(core, "session:b", "block:b1", "program_status_changed", "{\"id\":\"\"}");
    try answer(core, try requestId(core, status_method, "\"block:b1\""),
        \\{"records":[{"id":"","state":"working","updated_at":"2026-11-20T10:03:00Z"}]}
    );
    try testing.expectEqual(published, recorder.states.items.len);

    // A status refresh with an invalid timestamp clears the previously displayed time.
    try blockEvent(core, "session:b", "block:b1", "program_status_changed", "{\"id\":\"\"}");
    try answer(core, try requestId(core, status_method, "\"block:b1\""),
        \\{"records":[{"state":"working","updated_at":"unknown"}]}
    );
    tab = (try tabsOf(&recorder, a, "session:b"))[0];
    try testing.expectEqualStrings("working", field(tab, "activity"));
    try testing.expect(model.get(tab, "since") == null);

    // Its record is removed: idle, and no time left over.
    try blockEvent(core, "session:b", "block:b1", "program_status_removed", "{\"id\":\"\"}");
    try answer(core, try requestId(core, status_method, "\"block:b1\""), "{\"records\":[]}");
    tab = (try tabsOf(&recorder, a, "session:b"))[0];
    try testing.expectEqualStrings("idle", field(tab, "activity"));
    try testing.expect(model.get(tab, "since") == null);

    // The selected session: the block of the pane and the tab that it leads agree.
    try answer(core, try requestId(core, status_method, "\"" ++ term_block ++ "\""),
        \\{"records":[{"id":"x","state":"blocked","updated_at":"2026-11-20T19:03:00+09:00"},
        \\{"id":"y","state":"blocked","updated_at":"2026-11-20T10:00:00Z"}]}
    );
    const own = (try recorder.lastValue(a, "blocks")).object.get(term_block).?;
    try testing.expectEqualStrings("blocked", field(own, "activity"));
    try testing.expectEqual(@as(?i64, at_1000), model.int(model.get(own, "since")));
    tab = (try tabsOf(&recorder, a, "session:a"))[0];
    try testing.expectEqualStrings("blocked", field(tab, "activity"));
    try testing.expectEqual(@as(?i64, at_1000), model.int(model.get(tab, "since")));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "neighbour: the next session, else the previous, else none" {
    const three = [_]model.Session{ .{ .id = "s:a", .label = "" }, .{ .id = "s:b", .label = "" }, .{ .id = "s:c", .label = "" } };
    try testing.expectEqualStrings("s:b", core_mod.neighbour(&three, "s:a").?);
    try testing.expectEqualStrings("s:c", core_mod.neighbour(&three, "s:b").?);
    try testing.expectEqualStrings("s:b", core_mod.neighbour(&three, "s:c").?);
    try testing.expectEqual(@as(?model.Id, null), core_mod.neighbour(three[0..1], "s:a"));
    try testing.expectEqual(@as(?model.Id, null), core_mod.neighbour(&three, "s:gone"));
    try testing.expectEqual(@as(?model.Id, null), core_mod.neighbour(&.{}, "s:a"));
}

test "Core: the state lists every session's tabs, one session selected and the others followed" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    {
        const fresh = try bootstrapped(&recorder);
        defer fresh.destroy();
        // One attach for each session; one view request, for the one that is not shown.
        try testing.expectEqual(@as(usize, 2), queued(fresh, "session.attach"));
        try testing.expectEqual(@as(usize, 1), queuedFor(fresh, view_method, "session:b"));
        try testing.expectEqual(@as(usize, 0), queuedFor(fresh, view_method, "session:a"));
        // Until the answers arrive the tabs are not known: the state has none to show.
        try testing.expect(!try knowsTabs(&recorder, a, "session:a"));
        try testing.expect(!try knowsTabs(&recorder, a, "session:b"));
    }

    var second: Recorder = .{};
    defer second.deinit();
    const followed = try following(&second, a);
    defer followed.destroy();

    try testing.expectEqualStrings("session:a", try second.lastString(a, "session"));
    const own = try tabsOf(&second, a, "session:a");
    try testing.expectEqual(@as(usize, 1), own.len);
    try testing.expectEqualStrings("window:a1", field(own[0], "id"));
    try testing.expectEqual(true, model.boolean(model.get(own[0], "active")).?);
    try testing.expectEqualStrings("block:a1", field(own[0], "block"));
    // The top-level fields are the selected session's and agree with its tabs.
    try testing.expectEqualStrings("window:a1", try second.lastString(a, "window"));
    try testing.expectEqualStrings("block:a1", try second.lastString(a, "focused"));
    try testing.expectEqual(@as(usize, 1), model.items(try second.lastValue(a, "windows")).len);
    try testing.expectEqual(@as(usize, 1), (try second.lastValue(a, "blocks")).object.count());

    var tabs = try tabsOf(&second, a, "session:b");
    try testing.expectEqual(@as(usize, 3), tabs.len);
    try testing.expectEqualStrings("window:b1", field(tabs[0], "id"));
    try testing.expectEqualStrings("window:b2", field(tabs[1], "id"));
    try testing.expectEqualStrings("window:b3", field(tabs[2], "id"));
    try testing.expectEqualStrings("editor", field(tabs[1], "label"));
    try testing.expectEqual(@as(i64, 2), model.int(model.get(tabs[1], "panes")).?);
    try testing.expectEqual(false, model.boolean(model.get(tabs[0], "active")).?);
    try testing.expectEqual(true, model.boolean(model.get(tabs[1], "active")).?);
    try testing.expectEqualStrings("block:b1", field(tabs[0], "block"));
    try testing.expectEqualStrings("block:b3", field(tabs[1], "block"));

    // The lead block of each tab is asked about once; the pane beside it only what it runs,
    // for the tile's layer behind (#226).
    inline for (.{ protocol.methods.terminalProgramStatus, protocol.methods.terminalTitle }) |method| {
        try testing.expectEqual(@as(usize, 3), queued(followed, method));
        try testing.expectEqual(@as(usize, 0), queuedFor(followed, method, "block:b2"));
        try testing.expectEqual(@as(usize, 1), queuedFor(followed, method, "block:b3"));
    }
    try testing.expectEqual(@as(usize, 4), queued(followed, process_method));
    try testing.expectEqual(@as(usize, 1), queuedFor(followed, process_method, "block:b2"));
    try testing.expectEqual(@as(usize, 1), queuedFor(followed, process_method, "block:b3"));
    try answer(followed, try requestId(followed, process_method, "\"block:b3\""),
        \\{"last_exit":null,"child":{"name":"zsh","cwd":"/home/alice"},"foreground":{"name":"vim","cwd":"/home/alice/notes"},"home":"/home/alice"}
    );
    try answer(followed, try requestId(followed, protocol.methods.terminalProgramStatus, "\"block:b3\""), "{\"records\":[{\"state\":\"working\"},{\"id\":\"x\",\"state\":\"blocked\"}]}");
    try answer(followed, try requestId(followed, protocol.methods.terminalTitle, "\"block:b3\""), "{\"title\":\"notes.md\"}");
    tabs = try tabsOf(&second, a, "session:b");
    try testing.expectEqualStrings("vim", field(tabs[1], "program"));
    try testing.expectEqualStrings("~/notes", field(tabs[1], "cwd"));
    try testing.expectEqualStrings("notes.md", field(tabs[1], "title"));
    try testing.expectEqualStrings("blocked", field(tabs[1], "activity"));
    try testing.expectEqualStrings("", field(tabs[0], "program"));

    // Followed sessions have no pane, and their blocks are not in `blocks`.
    try testing.expectEqual(@as(usize, 0), counts(followed).panes);
    try testing.expectEqual(@as(usize, 3), counts(followed).leads);
    try testing.expectEqual(@as(usize, 1), counts(followed).beside);
    try testing.expectEqual(@as(usize, 1), (try second.lastValue(a, "blocks")).object.count());

    // Another client closes a tab, renames one, moves one and adds one: one event, one
    // view request, and the state follows.
    try sessionEvent(followed, "session:b", "session_view_changed", "{\"revision\":9}");
    try testing.expectEqual(@as(usize, 2), queuedFor(followed, view_method, "session:b"));
    try answer(followed, try requestId(followed, view_method, "\"session:b\""), try tabsView(a, "session:b", 9, "window:b9", &.{
        .{ .window = "window:b3", .label = "logs", .blocks = &.{"block:b4"} },
        .{ .window = "window:b1", .blocks = &.{"block:b1"} },
        .{ .window = "window:b9", .blocks = &.{"block:b9"} },
    }, true));
    tabs = try tabsOf(&second, a, "session:b");
    try testing.expectEqual(@as(usize, 3), tabs.len);
    try testing.expectEqualStrings("window:b3", field(tabs[0], "id"));
    try testing.expectEqualStrings("logs", field(tabs[0], "label"));
    try testing.expectEqualStrings("window:b1", field(tabs[1], "id"));
    try testing.expectEqualStrings("window:b9", field(tabs[2], "id"));
    try testing.expectEqual(true, model.boolean(model.get(tabs[2], "active")).?);
    // The closed tab's lead and the pane beside it are forgotten; only the new one is asked about.
    try testing.expectEqual(@as(usize, 3), counts(followed).leads);
    try testing.expectEqual(@as(usize, 0), counts(followed).beside);
    try testing.expectEqual(@as(usize, 5), queued(followed, process_method));
    try testing.expectEqual(@as(usize, 1), queuedFor(followed, process_method, "block:b9"));
    try testing.expectEqualStrings("session:a", try second.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 2), queued(followed, "session.attach"));
    try testing.expectEqual(@as(usize, 0), second.errors.items.len);
}

/// A core that took a bootstrap answer listing `session:<name>` for each name, with
/// `selected_session` null: it picks the first itself.
fn bootstrappedList(recorder: *Recorder, a: std.mem.Allocator, names: []const []const u8) !*Core {
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    errdefer core.destroy();
    var list: std.ArrayList(u8) = .empty;
    for (names, 0..) |name, i| {
        if (i > 0) try list.append(a, ',');
        try list.print(a, "{{\"session_id\":\"session:{s}\",\"label\":\"{s}\"}}", .{ name, name });
    }
    const id = registerBootstrap(core);
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"attach_all\":{{\"sessions\":[{s}]}},\"selected_session\":null,\"data_tickets\":[]}}}}", .{ id, list.items });
    return core;
}

test "Core: confirmed last pane closes only the named block and keeps its scope" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();

    const last_pane =
        \\{"op":"closeLastPane","session":"session:a","window":"window:a1","block":"block:a1"}
    ;
    core.command(last_pane);
    try expectRequest(core, protocol.methods.closeBlock,
        \\{"session_id":"session:a","block_id":"block:a1","keep_last":false}
    );

    core.command(
        \\{"op":"close","block":"block:a1"}
    );
    try expectRequest(core, protocol.methods.closeBlock,
        \\{"session_id":"session:a","block_id":"block:a1","keep_last":true}
    );

    const before = queued(core, protocol.methods.closeBlock);
    core.command(
        \\{"op":"closeLastPane","session":"session:a","window":"window:a1","block":"block:gone"}
    );
    core.command(
        \\{"op":"closeLastPane","session":"session:a","window":"window:gone","block":"block:a1"}
    );
    core.command(
        \\{"op":"closeLastPane","session":"session:b","window":"window:b1","block":"block:b1"}
    );
    try sessionEvent(core, "session:a", "session_view_changed",
        \\{"revision":2}
    );
    const updated = try tabsView(a, "session:a", 2, "window:a1", &.{
        .{ .window = "window:a1", .blocks = &.{ "block:a1", "block:new" } },
    }, false);
    try answer(core, (try pendingId(core, .view)) orelse return error.NoViewRequest, updated);
    core.command(last_pane);
    try testing.expectEqual(before, queued(core, protocol.methods.closeBlock));
    try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.closeWindow));
}

test "Core: released border sends its two subtree anchors and local ratio" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const core = try following(&recorder, arena.allocator());
    defer core.destroy();
    core.command(
        \\{"op":"resizePane","before":"block:a1","after":"block:a2","direction":"vertical","ratio":0.625}
    );
    const text = try lastQueued(core, protocol.methods.resizePane);
    defer testing.allocator.free(text);
    const envelope = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(), text, .{});
    const payload = model.get(envelope, "payload").?;
    try testing.expectEqualStrings("session:a", field(payload, "session_id"));
    try testing.expectEqualStrings("block:a1", field(payload, "before_block_id"));
    try testing.expectEqualStrings("block:a2", field(payload, "after_block_id"));
    try testing.expectEqualStrings("vertical", field(payload, "direction"));
    try testing.expectEqual(@as(f64, 0.625), model.num(model.get(payload, "ratio")).?);
}

test "transferWindow checks the host and both sessions, then refreshes both views without selecting or recreating" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const core = try following(&recorder, arena.allocator());
    defer core.destroy();
    const move =
        \\{"op":"transferWindow","session":"session:b","window":"window:b2","to":"session:a"}
    ;
    const method = protocol.methods.transferWindow;
    core.receive("{\"type\":\"welcome\",\"protocol\":\"rex.control.v1\",\"api_revision\":21,\"client\":{\"id\":\"client:me\"}}");
    core.command(move);
    try testing.expectEqualStrings("unsupported", recorder.errors.items[0]);
    core.receive("{\"type\":\"welcome\",\"protocol\":\"rex.control.v1\",\"api_revision\":22,\"client\":{\"id\":\"client:me\"}}");
    for ([_][]const u8{
        \\{"op":"transferWindow","session":"session:b","window":"window:b2","to":"session:b"}
        ,
        \\{"op":"transferWindow","session":"session:b","window":"window:b2","to":"session:outside"}
        ,
        \\{"op":"transferWindow","session":"session:a","window":"window:b2","to":"session:b"}
        ,
    }) |invalid| core.command(invalid);
    try testing.expectEqual(@as(usize, 4), recorder.errorCount());
    try testing.expectEqual(@as(usize, 0), queued(core, method));
    core.command(move);
    try expectRequest(core, method,
        \\{"session_id":"session:b","window_id":"window:b2","to_session_id":"session:a"}
    );
    const views = queued(core, view_method);
    try answer(core, try requestId(core, method, "session:b"), "{\"revision\":8,\"to_revision\":2}");
    try testing.expectEqual(views + 2, queued(core, view_method));
    try testing.expectEqualStrings("session:a", try recorder.lastString(arena.allocator(), "session"));
    try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.closeWindow));
    try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.newWindow));
    core.command(move);
    try answerError(core, try requestId(core, method, "session:b"), "conflict");
    try testing.expectEqualStrings("conflict", recorder.errors.items[4]);
    try testing.expectEqual(views + 2, queued(core, view_method));
}

test "Core: the tab and session intents send these requests" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();

    // Closing and renaming name their session: nothing is selected or attached for them.
    core.command("{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}");
    try expectRequest(core, "session.close_window", "{\"session_id\":\"session:b\",\"window_id\":\"window:b1\"}");
    core.command("{\"op\":\"closeSession\",\"session\":\"session:b\"}");
    try expectRequest(core, "session.destroy", "{\"session_id\":\"session:b\"}");
    core.command("{\"op\":\"renameSession\",\"session\":\"session:b\",\"label\":\"work\"}");
    try expectRequest(core, "session.set_label", "{\"session_id\":\"session:b\",\"label\":\"work\"}");
    core.command("{\"op\":\"renameWindow\",\"session\":\"session:b\",\"window\":\"window:b1\",\"label\":\"logs\"}");
    try expectRequest(core, "session.set_window_label", "{\"session_id\":\"session:b\",\"window_id\":\"window:b1\",\"label\":\"logs\"}");
    // An empty label restores the server's own name.
    core.command("{\"op\":\"renameWindow\",\"session\":\"session:b\",\"window\":\"window:b1\",\"label\":\"\"}");
    try expectRequest(core, "session.set_window_label", "{\"session_id\":\"session:b\",\"window_id\":\"window:b1\",\"label\":\"\"}");
    // A session that is not selected moves as it is: the bootstrap lets the connection move any.
    core.command("{\"op\":\"moveSession\",\"session\":\"session:b\",\"before\":\"session:a\"}");
    try expectRequest(core, "session.move", "{\"session_id\":\"session:b\",\"before_session_id\":\"session:a\"}");
    core.command("{\"op\":\"moveSession\",\"session\":\"session:a\"}");
    try expectRequest(core, "session.move", "{\"session_id\":\"session:a\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, "session.move"));
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 2), queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));

    // Without `session`, and with the selected one, the tab ops act where they did before.
    const new_tab_a = "{\"session_id\":\"session:a\",\"layout\":{\"block\":{\"flavor\":\"com.superlogical.terminal.shell\"}},\"focus\":true}";
    core.command("{\"op\":\"newWindow\"}");
    try expectRequest(core, "session.new_window", new_tab_a);
    core.command("{\"op\":\"newWindow\",\"session\":\"session:a\"}");
    try expectRequest(core, "session.new_window", new_tab_a);
    try testing.expectEqual(@as(usize, 2), queued(core, "session.new_window"));
    core.command("{\"op\":\"selectWindow\",\"window\":\"window:a1\"}");
    try expectRequest(core, "session.focus_window", "{\"session_id\":\"session:a\",\"window_id\":\"window:a1\"}");
    core.command("{\"op\":\"selectWindow\",\"session\":\"session:a\",\"window\":\"window:a1\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, "session.focus_window"));
    try testing.expectEqual(@as(usize, 2), queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));

    // A new tab in another session: that session is selected first, then the lead of its
    // active tab is asked where its shell is, before the tab is made. Both sessions stay
    // attached: nothing is detached, nothing attached again.
    const made = queued(core, "session.new_window");
    core.command("{\"op\":\"newWindow\",\"session\":\"session:b\"}");
    try expectAsk(core, "\"block:b3\"", made);
    try testing.expectEqual(@as(usize, 2), queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    try answer(core, try requestId(core, pwd_method, "\"block:b3\""), "{}");
    try expectRequest(core, "session.new_window", "{\"session_id\":\"session:b\",\"layout\":{\"block\":{\"flavor\":\"com.superlogical.terminal.shell\"}},\"focus\":true}");
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: the session intents without a connection report not_connected" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();
    const intents = [_][]const u8{
        "{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}",
        "{\"op\":\"closeSession\",\"session\":\"session:b\"}",
        "{\"op\":\"renameSession\",\"session\":\"session:b\",\"label\":\"work\"}",
        "{\"op\":\"renameWindow\",\"session\":\"session:b\",\"window\":\"window:b1\",\"label\":\"logs\"}",
        "{\"op\":\"newWindow\",\"session\":\"session:b\"}",
        "{\"op\":\"selectWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}",
        "{\"op\":\"moveSession\",\"session\":\"session:b\",\"before\":\"session:a\"}",
    };
    for (intents) |text| core.command(text);
    try testing.expectEqual(intents.len, recorder.errors.items.len);
    for (recorder.errors.items) |code| try testing.expectEqualStrings("not_connected", code);
    // Nothing was selected for a command that could not be sent.
    try testing.expectEqual(@as(usize, 0), recorder.states.items.len);
}

test "Core: selectWindow in another session ends on that tab, whichever the server runs first" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    // The view the core asks for with the focus: read before the focus ran (tab b2 shown),
    // or after it.
    const before = try tabsView(a, "session:b", 7, "window:b2", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"} },
        .{ .window = "window:b2", .blocks = &.{ "block:b2", "block:b3" }, .focused = "block:b3" },
        .{ .window = "window:b3", .blocks = &.{"block:b4"} },
    }, false);
    const after = try tabsView(a, "session:b", 8, "window:b3", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"} },
        .{ .window = "window:b2", .blocks = &.{ "block:b2", "block:b3" }, .focused = "block:b3" },
        .{ .window = "window:b3", .blocks = &.{"block:b4"} },
    }, false);

    for ([_]bool{ true, false }) |view_first| {
        var recorder: Recorder = .{};
        defer recorder.deinit();
        const core = try following(&recorder, a);
        defer core.destroy();
        const attaches = queued(core, "session.attach");
        const views = queuedFor(core, view_method, "session:b");

        // The session is attached already: its view is read once, and the focus is sent
        // with it. Nothing is detached and nothing attached.
        core.command("{\"op\":\"selectWindow\",\"session\":\"session:b\",\"window\":\"window:b3\"}");
        try testing.expectEqual(views + 1, queuedFor(core, view_method, "session:b"));
        try expectRequest(core, "session.focus_window", "{\"session_id\":\"session:b\",\"window_id\":\"window:b3\"}");
        try testing.expectEqual(attaches, queued(core, "session.attach"));
        try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
        try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
        // It is shown at once from the view the core followed it with, on the picked tab.
        try testing.expectEqualStrings("window:b3", try recorder.lastString(a, "window"));
        // Both sessions keep their rows meanwhile, and the one left costs no request.
        try testing.expectEqual(@as(usize, 1), (try tabsOf(&recorder, a, "session:a")).len);
        try testing.expectEqual(@as(usize, 3), (try tabsOf(&recorder, a, "session:b")).len);
        try testing.expectEqual(@as(usize, 0), queuedFor(core, view_method, "session:a"));

        const view_id = (try pendingId(core, .view)) orelse return error.NoViewRequest;
        const focus_id = try requestId(core, "session.focus_window", "\"window:b3\"");
        if (view_first) {
            // The server read the view, then ran the focus: its event says so.
            try answer(core, view_id, before);
            try testing.expectEqualStrings("window:b3", try recorder.lastString(a, "window"));
            try sessionEvent(core, "session:b", "active_window_changed", "{\"window_id\":\"window:b3\"}");
            try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":8}");
            try answer(core, focus_id, "{\"revision\":8}");
            try testing.expectEqual(views + 2, queuedFor(core, view_method, "session:b"));
            try answer(core, (try pendingId(core, .view)) orelse return error.NoViewRequest, after);
        } else {
            // The focus ran first; its event overtakes the view's answer, which holds the change.
            try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":8}");
            try answer(core, focus_id, "{\"revision\":8}");
            try answer(core, view_id, after);
        }
        try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
        try testing.expectEqualStrings("window:b3", try recorder.lastString(a, "window"));
        const tabs = try tabsOf(&recorder, a, "session:b");
        try testing.expectEqual(true, model.boolean(model.get(tabs[2], "active")).?);
        try testing.expectEqual(false, model.boolean(model.get(tabs[1], "active")).?);
        // The session shown before is followed from the view its panes had.
        try testing.expectEqual(@as(usize, 1), (try tabsOf(&recorder, a, "session:a")).len);
        try testing.expectEqual(@as(usize, 0), queuedFor(core, view_method, "session:a"));
        try testing.expectEqual(@as(usize, 1), counts(core).follows);
        try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    }
}

test "Core: destroying the selected session selects the next one, else the previous, else none" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrappedList(&recorder, a, &.{ "a", "b", "c", "d" });
    defer core.destroy();
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));

    // A session that is not selected goes away: the selection stays.
    core.receive("{\"type\":\"event\",\"seq\":5,\"payload\":{\"type\":\"session_destroyed\",\"payload\":{\"session_id\":\"session:d\"}}}");
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 3), model.items(try recorder.lastValue(a, "sessions")).len);
    // Every listed session was asked for once, at the bootstrap answer: from here on a
    // session that is shown costs no attach, and none is ever detached.
    const attaches = queued(core, "session.attach");
    try testing.expectEqual(@as(usize, 4), attaches);

    // This client closes the selected session `b`: the next one, `c`, is selected.
    core.selectSession("session:b");
    core.command("{\"op\":\"closeSession\",\"session\":\"session:b\"}");
    try expectRequest(core, "session.destroy", "{\"session_id\":\"session:b\"}");
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try sessionEvent(core, "session:b", "session_destroyed", "{\"session_id\":\"session:b\"}");
    try testing.expectEqualStrings("session:c", try recorder.lastString(a, "session"));
    try testing.expectEqual(attaches, queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 2), model.items(try recorder.lastValue(a, "sessions")).len);
    try answer(core, (try pendingId(core, .close)) orelse return error.NoCloseRequest, "{}");

    // Another client destroys `c`, the last in the list: the previous one, `a`.
    core.receive("{\"type\":\"event\",\"seq\":9,\"payload\":{\"type\":\"session_destroyed\",\"payload\":{\"session_id\":\"session:c\"}}}");
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    try testing.expectEqual(attaches, queued(core, "session.attach"));

    // The only session left goes: none is selected, and nothing is attached for it.
    try sessionEvent(core, "session:a", "session_destroyed", "{\"session_id\":\"session:a\"}");
    try testing.expect(try recorder.lastValue(a, "session") == .null);
    try testing.expectEqual(@as(usize, 0), model.items(try recorder.lastValue(a, "sessions")).len);
    try testing.expectEqual(attaches, queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    try testing.expectEqual(@as(usize, 0), attachments(core));
    try testing.expectEqual(@as(usize, 0), counts(core).follows);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: park stops everything for the core but its attachments, and selectSession brings it back" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    try testing.expectEqual(@as(usize, 1), counts(core).follows);
    try testing.expectEqual(@as(usize, 3), counts(core).leads);

    core.command("{\"op\":\"park\"}");
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    try testing.expectEqual(@as(usize, 2), attachments(core));
    try testing.expect(try recorder.lastValue(a, "session") == .null);
    try testing.expect(try recorder.lastValue(a, "window") == .null);
    try testing.expectEqual(@as(usize, 0), model.items(try recorder.lastValue(a, "windows")).len);
    try testing.expectEqual(@as(usize, 0), (try recorder.lastValue(a, "blocks")).object.count());
    // The sessions stay listed with their tabs: a parked core follows them all, the one
    // shown until now from the view it held (#518). No pane is left, so no stream.
    try testing.expectEqual(@as(usize, 2), model.items(try recorder.lastValue(a, "sessions")).len);
    try testing.expectEqual(@as(usize, 1), (try tabsOf(&recorder, a, "session:a")).len);
    try testing.expectEqual(@as(usize, 3), (try tabsOf(&recorder, a, "session:b")).len);
    const parked = counts(core);
    try testing.expectEqual(@as(usize, 2), parked.follows);
    try testing.expectEqual(@as(usize, 3), parked.leads);
    try testing.expectEqual(@as(usize, 0), parked.panes);

    // A change of a session costs a parked core what it costs a core that shows another
    // session: one view request. The view of the session shown until now was not asked
    // for again by parking.
    const quiet = sent(core);
    const views_a = queuedFor(core, view_method, "session:a");
    const views_b = queuedFor(core, view_method, "session:b");
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":20}");
    try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":20}");
    try sessionEvent(core, "session:b", "window_label_changed", "{\"window_id\":\"window:b1\",\"label\":\"x\"}");
    try testing.expectEqual(quiet + 2, sent(core));
    try testing.expectEqual(views_a + 1, queuedFor(core, view_method, "session:a"));
    try testing.expectEqual(views_b + 1, queuedFor(core, view_method, "session:b"));
    core.receive("{\"type\":\"event\",\"seq\":60,\"payload\":{\"type\":\"session_created\",\"payload\":{\"session_id\":\"session:c\"}}}");
    try answer(core, (try pendingId(core, .list)) orelse return error.NoListRequest,
        \\{"sessions":[{"session_id":"session:a","label":"a"},{"session_id":"session:b","label":"b"},{"session_id":"session:c","label":"c"}]}
    );
    // A new session is attached and followed, parked or not: that, the list and its view.
    try testing.expectEqual(quiet + 5, sent(core));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:c"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:c"));
    try testing.expect(try recorder.lastValue(a, "session") == .null);
    try testing.expectEqual(@as(usize, 3), counts(core).follows);
    try testing.expectEqual(@as(usize, 0), queued(core, "data.connect"));

    // Back: the session is attached still and its view is held, so its panes are there at
    // once. The view is read once more for the change the core heard of while parked.
    core.selectSession("session:b");
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 4), counts(core).panes);
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:b"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    try testing.expectEqual(views_b + 2, queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(views_a + 1, queuedFor(core, view_method, "session:a"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:c"));
    try testing.expectEqual(@as(usize, 2), counts(core).follows);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "undo close: a close that finds its target gone reports no error" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    undoWelcome(core, 31);

    // Measured: a window closed twice answers `not_found`, a destroyed session `session_not_found`.
    core.command("{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}");
    // Neither a pending close nor a refused one offers Undo.
    try testing.expectEqual(false, model.boolean(try recorder.lastValue(a, "undoCloseAvailable")).?);
    try answerError(core, (try pendingId(core, .close)) orelse return error.NoCloseRequest, "not_found");
    core.command("{\"op\":\"closeSession\",\"session\":\"session:b\"}");
    try answerError(core, (try pendingId(core, .close)) orelse return error.NoCloseRequest, "session_not_found");
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try testing.expectEqual(false, model.boolean(try recorder.lastValue(a, "undoCloseAvailable")).?);
    // The status stays `connected`.
    try testing.expectEqualStrings("connected", try recorder.lastStatus(a));

    // Any other failure of a close is the user's to know, and so is a rename that fails.
    core.command("{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}");
    try answerError(core, (try pendingId(core, .close)) orelse return error.NoCloseRequest, "conflict");
    core.command("{\"op\":\"renameWindow\",\"session\":\"session:b\",\"window\":\"window:gone\",\"label\":\"x\"}");
    try answerError(core, try requestId(core, "session.set_window_label", "\"window:gone\""), "not_found");
    try testing.expectEqual(@as(usize, 2), recorder.errors.items.len);
    try testing.expectEqualStrings("conflict", recorder.errors.items[0]);
    try testing.expectEqualStrings("not_found", recorder.errors.items[1]);
}

test "Core: another session's owner change and process change touch its tab only" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    // `session:a` is selected and its terminal `block:t` is shown and owned by this client.
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    try answer(core, try requestId(core, view_method, "\"session:b\""), try tabsView(a, "session:b", 3, "window:b1", &.{
        .{ .window = "window:b1", .blocks = &.{ "block:b1", "block:b2" }, .focused = "block:b1" },
    }, true));
    core.paneSurface(term_block, &fake_window, 1000, 600);
    const takes = queued(core, own_block);
    const sizes = queued(core, resize);
    try testing.expectEqual(@as(usize, 1), sizes);
    try testing.expectEqual(@as(usize, 1), counts(core).panes);

    // An owner change in the other session, even one that names this session's block.
    try sessionEvent(core, "session:b", "block_owner_changed", "{\"block_id\":\"block:b1\",\"owner\":\"" ++ other ++ "\",\"reason\":\"take\"}");
    try sessionEvent(core, "session:b", "block_owner_changed", "{\"block_id\":\"" ++ term_block ++ "\",\"owner\":\"" ++ other ++ "\",\"reason\":\"take\"}");
    {
        core.lock.lock();
        defer core.lock.unlock();
        try testing.expect(core.entries.get(term_block).?.size.owned);
    }

    // Its lead terminal was asked about once, when the view arrived.
    var buf: [256]u8 = undefined;
    const session_b = try std.fmt.bufPrint(&buf, "\"session_id\":\"session:b\",\"block_id\":\"block:b1\"", .{});
    try testing.expectEqual(@as(usize, 1), queuedFor(core, process_method, "block:b1"));
    try answer(core, try requestId(core, process_method, session_b),
        \\{"last_exit":null,"foreground":{"name":"zsh","cwd":"/home/alice"},"home":"/home/alice"}
    );
    const shell_tab = (try tabsOf(&recorder, a, "session:b"))[0];
    try testing.expectEqualStrings("zsh", field(shell_tab, "program"));
    try testing.expectEqualStrings("zsh", field(shell_tab, "icon"));
    // It runs another program: one request, for that block.
    try blockEvent(core, "session:b", "block:b1", "process_changed", "{\"generation\":2}");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, process_method, "block:b1"));
    // More events while that request is out are answered by one more, not one each.
    try blockEvent(core, "session:b", "block:b1", "process_changed", "{\"generation\":3}");
    try blockEvent(core, "session:b", "block:b1", "process_changed", "{\"generation\":4}");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, process_method, "block:b1"));
    // A pane beside the lead is asked only what it runs, for the tile's layer behind (#226):
    // once with the view, once more when its process changes, never about its report or title.
    try testing.expectEqual(@as(usize, 1), queuedFor(core, process_method, "block:b2"));
    try blockEvent(core, "session:b", "block:b2", "process_changed", "{\"generation\":2}");
    try testing.expectEqual(@as(usize, 1), queuedFor(core, process_method, "block:b2"));
    try answer(core, try requestId(core, process_method, "\"block:b2\""), "{\"foreground\":{\"name\":\"claude\"}}");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, process_method, "block:b2"));
    try blockEvent(core, "session:b", "block:b2", "program_status_changed", "{\"id\":\"\"}");
    try blockEvent(core, "session:b", "block:b2", "title_changed", "{\"title\":\"x\"}");
    try testing.expectEqual(@as(usize, 0), queuedFor(core, protocol.methods.terminalProgramStatus, "block:b2"));
    try testing.expectEqual(@as(usize, 0), queuedFor(core, protocol.methods.terminalTitle, "block:b2"));
    try blockEvent(core, "session:b", "block:b1", "title_changed", "{\"title\":\"make test\"}");
    try blockEvent(core, "session:b", "block:b1", "program_status_changed", "{\"id\":\"\"}");
    try answer(core, try requestId(core, protocol.methods.terminalProgramStatus, "\"block:b1\""), "{\"records\":[{\"state\":\"working\"}]}");

    try answer(core, try requestId(core, process_method, session_b),
        \\{"last_exit":null,"foreground":{"name":"make","cwd":"/srv/app"},"home":"/home/alice"}
    );
    // The events that came meanwhile: one more request.
    try testing.expectEqual(@as(usize, 3), queuedFor(core, process_method, "block:b1"));

    const tab = (try tabsOf(&recorder, a, "session:b"))[0];
    try testing.expectEqualStrings("make", field(tab, "program"));
    try testing.expectEqualStrings("make", field(tab, "icon"));
    try testing.expectEqualStrings("/srv/app", field(tab, "cwd"));
    try testing.expectEqualStrings("make test", field(tab, "title"));
    try testing.expectEqualStrings("working", field(tab, "activity"));

    // Nothing of it reached the size rules or a pane.
    try testing.expectEqual(takes, queued(core, own_block));
    try testing.expectEqual(sizes, queued(core, resize));
    try testing.expectEqual(@as(usize, 0), queuedFor(core, own_block, "block:b1"));
    try testing.expectEqual(@as(usize, 0), queuedFor(core, resize, "block:b1"));
    try testing.expectEqual(@as(usize, 0), queuedFor(core, protocol.methods.dataConnect, "block:b1"));
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    const blocks = (try recorder.lastValue(a, "blocks")).object;
    try testing.expectEqual(@as(usize, 1), blocks.count());
    try testing.expect(blocks.get(term_block) != null);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: thirty sessions cost one view request each at the start and one per change after it" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    var names: [30][]const u8 = undefined;
    for (&names, 0..) |*name, i| name.* = try std.fmt.allocPrint(a, "s{d:0>2}", .{i});
    const core = try bootstrappedList(&recorder, a, &names);
    defer core.destroy();

    // One attach for each session, and one view request for each that is not shown.
    try testing.expectEqual(@as(usize, 30), queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 29), queued(core, view_method));
    for (names[1..]) |name| try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, try std.fmt.allocPrint(a, "session:{s}", .{name})));
    try testing.expectEqual(@as(usize, 0), queuedFor(core, view_method, "session:s00"));

    // A list answer with the same sessions (the silence probe, an event) repeats nothing.
    var list: std.ArrayList(u8) = .empty;
    for (names, 0..) |name, i| {
        if (i > 0) try list.append(a, ',');
        try list.print(a, "{{\"session_id\":\"session:{s}\",\"label\":\"{s}\"}}", .{ name, name });
    }
    core.receive("{\"type\":\"event\",\"seq\":3,\"payload\":{\"type\":\"session_moved\",\"payload\":{\"session_id\":\"session:s04\"}}}");
    try answer(core, (try pendingId(core, .list)) orelse return error.NoListRequest, try std.fmt.allocPrint(a, "{{\"sessions\":[{s}]}}", .{list.items}));
    try testing.expectEqual(@as(usize, 29), queued(core, view_method));
    try testing.expectEqual(@as(usize, 30), queued(core, "session.attach"));
    // A new session is attached once and read once.
    core.receive("{\"type\":\"event\",\"seq\":4,\"payload\":{\"type\":\"session_created\",\"payload\":{\"session_id\":\"session:new\"}}}");
    try answer(core, (try pendingId(core, .list)) orelse return error.NoListRequest, try std.fmt.allocPrint(a, "{{\"sessions\":[{s},{{\"session_id\":\"session:new\",\"label\":\"new\"}}]}}", .{list.items}));
    try testing.expectEqual(@as(usize, 30), queued(core, view_method));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:new"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:new"));

    // The events scope `all` adds, and kinds this client does not know: no request.
    const before = sent(core);
    core.receive("{\"type\":\"event\",\"seq\":5,\"payload\":{\"type\":\"client_joined\",\"payload\":{\"client_id\":\"client:x\"}}}");
    core.receive("{\"type\":\"event\",\"seq\":6,\"payload\":{\"type\":\"client_changed\",\"payload\":{\"client_id\":\"client:x\"}}}");
    core.receive("{\"type\":\"event\",\"seq\":7,\"payload\":{\"type\":\"client_left\",\"payload\":{\"client_id\":\"client:x\"}}}");
    core.receive("{\"type\":\"event\",\"seq\":8,\"payload\":{\"type\":\"client_performed\",\"payload\":{\"client_id\":\"client:x\",\"action\":\"y\"}}}");
    try sessionEvent(core, "session:s17", "client_connected", "{\"client_id\":\"client:x\"}");
    try sessionEvent(core, "session:s17", "block_created", "{\"block_id\":\"block:n\"}");
    try sessionEvent(core, "session:s17", "window_created", "{\"window_id\":\"window:n\",\"label\":\"n\"}");
    try sessionEvent(core, "session:s17", "active_window_changed", "{\"window_id\":\"window:n\"}");
    try sessionEvent(core, "session:s17", "some_future_event", "{}");
    try testing.expectEqual(before, sent(core));

    // One change in one session: one view request, for that session.
    try answer(core, try requestId(core, view_method, "\"session:s17\""), try tabsView(a, "session:s17", 4, "window:1", &.{.{ .window = "window:1", .blocks = &.{"block:1"} }}, false));
    try sessionEvent(core, "session:s17", "session_view_changed", "{\"revision\":5}");
    try testing.expectEqual(before + 1, sent(core));
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:s17"));
    // Events that come while it is out are compared with its answer.
    try sessionEvent(core, "session:s17", "session_view_changed", "{\"revision\":6}");
    try sessionEvent(core, "session:s17", "session_view_changed", "{\"revision\":7}");
    // One the view already holds asks for nothing.
    try sessionEvent(core, "session:s17", "session_view_changed", "{\"revision\":3}");
    try testing.expectEqual(before + 1, sent(core));
    // The answer is older than the newest revision named: one more read; then none.
    try answer(core, try requestId(core, view_method, "\"session:s17\""), try tabsView(a, "session:s17", 5, "window:1", &.{.{ .window = "window:1", .blocks = &.{"block:1"} }}, false));
    try testing.expectEqual(before + 2, sent(core));
    try answer(core, try requestId(core, view_method, "\"session:s17\""), try tabsView(a, "session:s17", 7, "window:1", &.{
        .{ .window = "window:1", .blocks = &.{"block:1"} },
        .{ .window = "window:2", .blocks = &.{"block:2"} },
    }, false));
    try testing.expectEqual(before + 2, sent(core));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:s17")).len);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: after a reconnect the sessions and their tabs come back without the user" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();

    {
        core.lock.lock();
        defer core.lock.unlock();
        core.linkEnded();
    }
    // The rows stay while the link is down.
    try testing.expectEqual(@as(usize, 3), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(@as(usize, 0), sent(core));

    // The bootstrap of the next connection names every session, the selected one first.
    {
        const text = try bootstrapText(core);
        defer testing.allocator.free(text);
        try testing.expect(std.mem.find(u8, text, "\"attach_session_ids\":[\"session:a\",\"session:b\"]") != null);
    }
    const id = registerBootstrap(core);
    const own = try tabsView(a, "session:a", 2, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{"block:a1"}, .focused = "block:a1" }}, false);
    try receiveFmt(core,
        \\{{"type":"response","id":"{d}","payload":{{"attach_all":{{"sessions":[
        \\{{"session_id":"session:a","label":"a"}},{{"session_id":"session:b","label":"b"}}]}},
        \\"attached_sessions":[{{"session":{{"session_id":"session:a","label":"a"}},"view":{s}}}],"data_tickets":[]}}}}
    , .{ id, own });
    try testing.expectEqualStrings("connected", try recorder.lastStatus(a));
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    // The answer attached the selected session only (say, the other was not there for a
    // moment): the other is asked for.
    try testing.expectEqual(@as(usize, 0), queuedFor(core, "session.attach", "session:a"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:b"));
    // The other session is read again: a tab closed while the link was down goes.
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:b"));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try tabsView(a, "session:b", 12, "window:b2", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"} },
        .{ .window = "window:b2", .label = "editor", .blocks = &.{ "block:b2", "block:b3" }, .focused = "block:b3" },
    }, true));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    // What the lead blocks and the pane beside one run may have changed meanwhile: each is
    // asked once more.
    try testing.expectEqual(@as(usize, 3), queued(core, process_method));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, process_method, "block:b2"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, process_method, "block:b3"));
    try testing.expectEqual(@as(usize, 0), queuedFor(core, protocol.methods.terminalTitle, "block:b2"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: tabs are left out until a session's windows are known; a session without windows lists none" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrapped(&recorder);
    defer core.destroy();

    // (1) Before the views arrive.
    try testing.expect(!try knowsTabs(&recorder, a, "session:a"));
    try testing.expect(!try knowsTabs(&recorder, a, "session:b"));

    // (2) The view request of the followed session fails: still unknown, and no error.
    try answerError(core, try requestId(core, view_method, "\"session:b\""), "internal");
    try testing.expect(!try knowsTabs(&recorder, a, "session:b"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);

    // Known and empty: `[]`, for the selected session and for a followed one.
    const attach_id = try shownAttachId(core);
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"client_id\":\"client:me\",\"view\":{s}}}}}", .{
        attach_id, try tabsView(a, "session:a", 1, null, &.{}, false),
    });
    try testing.expect(try knowsTabs(&recorder, a, "session:a"));
    try testing.expectEqual(@as(usize, 0), (try tabsOf(&recorder, a, "session:a")).len);
    try testing.expect(!try knowsTabs(&recorder, a, "session:b"));
    // The next change of the followed session is read, and it has no windows.
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":4}");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try tabsView(a, "session:b", 4, null, &.{}, true));
    try testing.expect(try knowsTabs(&recorder, a, "session:b"));
    try testing.expectEqual(@as(usize, 0), (try tabsOf(&recorder, a, "session:b")).len);

    // (3) Parked: what is known stays known, as a parked core follows every session (#518).
    core.command("{\"op\":\"park\"}");
    try testing.expectEqual(@as(usize, 0), (try tabsOf(&recorder, a, "session:a")).len);
    try testing.expectEqual(@as(usize, 0), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

/// The three tabs of `session:b` that `following` answers with, at `revision`.
fn viewOfB(a: std.mem.Allocator, revision: i64) ![]u8 {
    return tabsView(a, "session:b", revision, "window:b2", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"} },
        .{ .window = "window:b2", .label = "editor", .blocks = &.{ "block:b2", "block:b3" }, .focused = "block:b3" },
        .{ .window = "window:b3", .blocks = &.{"block:b4"} },
    }, true);
}

test "Core: an attach answered session_not_found reports nothing and the first listed session is shown" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrappedList(&recorder, a, &.{ "a", "b", "c" });
    defer core.destroy();

    // `b` went while this client did not see it: the user taps its row.
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:a"));
    try answerError(core, try requestId(core, "session.attach", "\"session:b\""), "session_not_found");
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    // Its row goes at once and nothing is selected until the list answers.
    try testing.expectEqual(@as(usize, 2), model.items(try recorder.lastValue(a, "sessions")).len);
    try testing.expect(try recorder.lastValue(a, "session") == .null);
    try testing.expectEqualStrings("connected", try recorder.lastStatus(a));
    try answer(core, (try pendingId(core, .list)) orelse return error.NoListRequest,
        \\{"sessions":[{"session_id":"session:a","label":"a"},{"session_id":"session:c","label":"c"}]}
    );
    // As for a saved session that is gone: the first listed one. Each was asked for once,
    // when the bootstrap listed it.
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:a"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:c"));
    try testing.expect(!attachedTo(core, "session:b"));
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: an attach the server refuses is reported and no other session is shown" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrappedList(&recorder, a, &.{ "a", "b", "c" });
    defer core.destroy();

    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 3), queued(core, "session.attach"));
    try answerError(core, try requestId(core, "session.attach", "\"session:b\""), "conflict");
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try testing.expectEqualStrings("conflict", recorder.errors.items[0]);
    // The session is still there; none is selected and none is shown in its place.
    try testing.expectEqual(@as(usize, 3), model.items(try recorder.lastValue(a, "sessions")).len);
    try testing.expect(try recorder.lastValue(a, "session") == .null);
    try testing.expectEqual(@as(usize, 3), queued(core, "session.attach"));
    // Nor by the next list answer.
    core.receive("{\"type\":\"event\",\"seq\":2,\"payload\":{\"type\":\"session_moved\",\"payload\":{\"session_id\":\"session:b\"}}}");
    try answer(core, (try pendingId(core, .list)) orelse return error.NoListRequest,
        \\{"sessions":[{"session_id":"session:a","label":"a"},{"session_id":"session:b","label":"b"},{"session_id":"session:c","label":"c"}]}
    );
    // The refused one is not asked for again on its own. With no session shown, every
    // listed one is followed (#518).
    try testing.expectEqual(@as(usize, 3), queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 3), counts(core).follows);
    // The user picks another one.
    core.selectSession("session:c");
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:c"));
    try testing.expectEqualStrings("session:c", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
}

// ------------------------------------------ a shown session's screen, asked again (#558)
//
// Showing a session asks for its view, and that request can fail. Selecting the shown
// session again asks for it once more while the core holds no view of it and none is on
// its way; it asks nothing while one is, or once it has one.

/// The two tabs of `session:b` the tests below answer with, at `revision`. No terminals:
/// nothing streams.
fn screenOfB(a: std.mem.Allocator, revision: i64) ![]u8 {
    return tabsView(a, "session:b", revision, "window:b1", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"}, .focused = "block:b1" },
        .{ .window = "window:b2", .blocks = &.{"block:b2"} },
    }, false);
}

/// `bootstrapped`, with `session:a` shown with its one tab and then `session:b` selected.
/// The view `session:b` was followed with failed to come, so the view its selection asked
/// for is the one that can bring its tabs: that request is left unanswered.
fn showingWithoutScreen(recorder: *Recorder, a: std.mem.Allocator) !*Core {
    const core = try bootstrapped(recorder);
    errdefer core.destroy();
    try answerAttach(core, try tabsView(a, "session:a", 1, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{"block:a1"}, .focused = "block:a1" }}, false));
    try answerAttach(core, try screenOfB(a, 7));
    try answerError(core, try requestId(core, view_method, "\"session:b\""), "internal");
    core.selectSession("session:b");
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try testing.expect(!try knowsTabs(recorder, a, "session:b"));
    // The follow's request, then the selection's.
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    return core;
}

test "Core: a shown session whose screen request failed asks for it again when it is selected again (#558)" {
    // The server's error, and its session_not_found for a session it still lists.
    for ([_][]const u8{ "internal", "session_not_found" }) |code| {
        var recorder: Recorder = .{};
        defer recorder.deinit();
        var arena: std.heap.ArenaAllocator = .init(testing.allocator);
        defer arena.deinit();
        const a = arena.allocator();
        const core = try showingWithoutScreen(&recorder, a);
        defer core.destroy();

        try answerError(core, try requestId(core, view_method, "\"session:b\""), code);
        // Shown without its tabs, and nothing asks for them on its own.
        try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
        try testing.expect(!try knowsTabs(&recorder, a, "session:b"));
        try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));

        // Selected again (the shortcut's Try Again, a tap on its header): asked once more.
        core.selectSession("session:b");
        try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
        // A tap while that one is on its way adds nothing, before its answer or after it.
        core.selectSession("session:b");
        try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 8));
        try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
        try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
        try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
        // The failure was reported once; session_not_found is left to the session's own event.
        const reported: usize = if (std.mem.eql(u8, code, "internal")) 1 else 0;
        try testing.expectEqual(reported, recorder.errors.items.len);
    }
}

test "Core: taps on a shown session without its screen ask for it one request at a time (#558)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingWithoutScreen(&recorder, a);
    defer core.destroy();

    // Not answered yet (a slow server, or a link that died without a word): a tap, and
    // another, wait for the request on its way.
    core.selectSession("session:b");
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    try answerError(core, try requestId(core, view_method, "\"session:b\""), "internal");

    // Three taps after the failure: one request.
    core.selectSession("session:b");
    core.selectSession("session:b");
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    // It fails too: the next tap asks again.
    try answerError(core, try requestId(core, view_method, "\"session:b\""), "internal");
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 4), queuedFor(core, view_method, "session:b"));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 8));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    // With its screen held, a tap asks nothing.
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 4), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 2), recorder.errors.items.len);
}

test "Core: a shown session whose screen request the link took with it gets its screen from the next connection (#558)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingWithoutScreen(&recorder, a);
    defer core.destroy();

    {
        core.lock.lock();
        defer core.lock.unlock();
        core.linkEnded();
    }
    // While the link is down a tap asks nothing.
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 0), sent(core));
    // The next connection's bootstrap names the shown session first, and its answer
    // brings that session's view.
    {
        const text = try bootstrapText(core);
        defer testing.allocator.free(text);
        try testing.expect(std.mem.find(u8, text, "\"attach_session_ids\":[\"session:b\"") != null);
    }
    try receiveFmt(core,
        \\{{"type":"response","id":"{d}","payload":{{"attach_all":{{"sessions":[
        \\{{"session_id":"session:a","label":"a"}},{{"session_id":"session:b","label":"b"}}]}},
        \\"attached_sessions":[{{"session":{{"session_id":"session:b","label":"b"}},"view":{s}}}],"data_tickets":[]}}}}
    , .{ registerBootstrap(core), try screenOfB(a, 9) });
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(@as(usize, 0), queuedFor(core, view_method, "session:b"));
}

test "Core: a screen asked for again that comes after the selection moved on covers no other session (#558)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingWithoutScreen(&recorder, a);
    defer core.destroy();

    try answerError(core, try requestId(core, view_method, "\"session:b\""), "internal");
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    const late = try requestId(core, view_method, "\"session:b\"");

    // The user shows `session:a` before the answer comes: it is dropped, and `session:a`
    // keeps its own tab.
    core.selectSession("session:a");
    try answer(core, late, try screenOfB(a, 8));
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    try testing.expectEqualStrings("window:a1", try recorder.lastString(a, "window"));
    const own = try tabsOf(&recorder, a, "session:a");
    try testing.expectEqual(@as(usize, 1), own.len);
    try testing.expectEqualStrings("window:a1", field(own[0], "id"));

    // Back on `session:b`, and away and back once more before the answer: only the
    // request of the last selection is taken.
    core.selectSession("session:b");
    const stale = try requestId(core, view_method, "\"session:b\"");
    core.selectSession("session:a");
    core.selectSession("session:b");
    const last = try requestId(core, view_method, "\"session:b\"");
    try testing.expect(stale != last);
    try answer(core, stale, try screenOfB(a, 8));
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try testing.expect(!try knowsTabs(&recorder, a, "session:b"));
    try answer(core, last, try screenOfB(a, 9));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqualStrings("window:b1", try recorder.lastString(a, "window"));
}

test "Core: a shown session selected again while its attach is on its way asks nothing more (#558)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    try answerAttach(core, try tabsView(a, "session:a", 1, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{"block:a1"}, .focused = "block:a1" }}, false));

    // `session:b`'s attach is not answered yet: shown, it waits for that answer. (The
    // follow's own view request, sent with the list, is not the selection's.)
    try testing.expect(!attachedTo(core, "session:b"));
    const follow_views = queuedFor(core, view_method, "session:b");
    core.selectSession("session:b");
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try testing.expect(!try knowsTabs(&recorder, a, "session:b"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:b"));
    try testing.expectEqual(follow_views, queuedFor(core, view_method, "session:b"));
    // Selected again, twice: no second attach, and no view the attach answer brings anyway.
    core.selectSession("session:b");
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:b"));
    try testing.expectEqual(follow_views, queuedFor(core, view_method, "session:b"));

    try answerAttach(core, try screenOfB(a, 7));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

/// What a fenced core that showed `session:m1` with a pane asks for across a reconnect,
/// with the shown session selected `taps` times while its attach is answered no more
/// (`resume_pending`: the panes and the view of the last connection stay meanwhile).
const Resumed = struct { attaches_before: usize, views_before: usize, attaches: usize, views: usize, panes: usize };

fn resumedWithTaps(recorder: *Recorder, a: std.mem.Allocator, taps: usize) !Resumed {
    const core = try fencedList(recorder, a, null, &.{ "m1", "x1" });
    defer core.destroy();
    core.receive("{\"type\":\"welcome\",\"protocol\":\"rex.control.v1\",\"client\":{\"id\":\"" ++ me ++ "\",\"reconnect_token\":\"\"},\"api_revision\":18}");
    var buf: [1024]u8 = undefined;
    try answerAttach(core, try std.mem.replaceOwned(u8, a, try sizeView(&buf, 1, me), "session:a", "session:m1"));
    core.paneSurface(term_block, &fake_window, 1000, 600);
    {
        core.lock.lock();
        defer core.lock.unlock();
        core.linkEnded();
    }
    try answerFencedBootstrap(core, a, &.{ "m1", "x1" });
    try testing.expectEqualStrings("session:m1", try recorder.lastString(a, "session"));
    for (0..taps) |_| core.selectSession("session:m1");
    const before: Resumed = .{
        .attaches_before = queuedFor(core, "session.attach", "session:m1"),
        .views_before = queuedFor(core, view_method, "session:m1"),
        .attaches = 0,
        .views = 0,
        .panes = 0,
    };
    try answerAttach(core, try std.mem.replaceOwned(u8, a, try sizeView(&buf, 2, other), "session:a", "session:m1"));
    return .{
        .attaches_before = before.attaches_before,
        .views_before = before.views_before,
        .attaches = queuedFor(core, "session.attach", "session:m1"),
        .views = queuedFor(core, view_method, "session:m1"),
        .panes = counts(core).panes,
    };
}

test "Core: the shown session selected again while a fenced reconnect resumes it asks nothing the resume does not (#558)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    var plain_recorder: Recorder = .{};
    defer plain_recorder.deinit();
    const plain = try resumedWithTaps(&plain_recorder, a, 0);
    var tapped_recorder: Recorder = .{};
    defer tapped_recorder.deinit();
    const tapped = try resumedWithTaps(&tapped_recorder, a, 3);

    // The core still holds the last connection's view: the taps send nothing, and the
    // resume's one attach brings the view.
    try testing.expectEqual(@as(usize, 1), tapped.attaches_before);
    try testing.expectEqual(@as(usize, 0), tapped.views_before);
    // After its answer the core asks for what it asks for without the taps, and no more.
    try testing.expectEqual(plain, tapped);
    try testing.expectEqual(@as(usize, 1), tapped.panes);
    try testing.expectEqual(@as(usize, 0), tapped_recorder.errors.items.len);
}

// ------------------------------------------ a shown session left without its screen (#600)
//
// The rest of the ways a shown session could stay without its view: a follow's view that
// comes after the session's own request failed, a change event while the core holds no
// view, and a view request whose answer never comes.

/// Whether the core holds a view of the selected session of its own (not a follow's).
fn holdsView(core: *Core) bool {
    core.lock.lock();
    defer core.lock.unlock();
    return core.view != null;
}

/// `bootstrapped`, `session:a` shown, then `session:b` selected while the view its follow
/// asked for is still on its way. Returns the follow's request; the selection's own is the
/// newest `session.view` of `session:b`.
fn selectedBeforeItsFollow(recorder: *Recorder, a: std.mem.Allocator, core: *Core) !u64 {
    try answerAttach(core, try tabsView(a, "session:a", 1, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{"block:a1"}, .focused = "block:a1" }}, false));
    try answerAttach(core, try screenOfB(a, 7));
    const follow = try requestId(core, view_method, "\"session:b\"");
    core.selectSession("session:b");
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try testing.expect(!holdsView(core));
    try testing.expect(follow != try requestId(core, view_method, "\"session:b\""));
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    return follow;
}

test "Core: a follow's view that comes after the shown session's own request failed becomes its view (#600)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    const follow = try selectedBeforeItsFollow(&recorder, a, core);

    try answerError(core, try requestId(core, view_method, "\"session:b\""), "internal");
    try testing.expect(!holdsView(core));
    // The follow's answer comes: its view is the session's own now, as when a session is
    // selected with a followed view, and the view is read once for its owners.
    try answer(core, follow, try screenOfB(a, 7));
    try testing.expect(holdsView(core));
    try testing.expectEqualStrings("window:b1", try recorder.lastString(a, "window"));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 7));
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a follow's view that comes while the shown session's own request is on its way is its view at once (#600)" {
    for ([_]bool{ false, true }) |own_fails| {
        var recorder: Recorder = .{};
        defer recorder.deinit();
        var arena: std.heap.ArenaAllocator = .init(testing.allocator);
        defer arena.deinit();
        const a = arena.allocator();
        const core = try bootstrapped(&recorder);
        defer core.destroy();
        const follow = try selectedBeforeItsFollow(&recorder, a, core);
        const own = try requestId(core, view_method, "\"session:b\"");

        // Installed, and no second request: the own one is still on its way.
        try answer(core, follow, try screenOfB(a, 8));
        try testing.expect(holdsView(core));
        try testing.expectEqualStrings("window:b1", try recorder.lastString(a, "window"));
        try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));

        if (own_fails) {
            // Its failure is reported, and the view stays.
            try answerError(core, own, "internal");
            try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
        } else {
            // An own answer older than the installed view is dropped as any older update
            // is (`applyView`): nothing is installed under the floating layers' memory
            // that is older than what it was settled against.
            try answer(core, own, try tabsView(a, "session:b", 7, "window:b2", &.{
                .{ .window = "window:b1", .blocks = &.{"block:b1"}, .focused = "block:b1" },
                .{ .window = "window:b2", .blocks = &.{"block:b2"} },
            }, false));
            try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
        }
        try testing.expect(holdsView(core));
        try testing.expectEqualStrings("window:b1", try recorder.lastString(a, "window"));
        try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
        try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
        try expectAwaitedHeld(core);
    }
}

test "Core: a follow's view that comes while the shown session's attach is on its way waits for that answer (#600)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    try answerAttach(core, try tabsView(a, "session:a", 1, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{"block:a1"}, .focused = "block:a1" }}, false));
    const follow = try requestId(core, view_method, "\"session:b\"");
    const views = queuedFor(core, view_method, "session:b");
    core.selectSession("session:b");
    try testing.expect(!attachedTo(core, "session:b"));

    // The attach answer brings the view: the follow's is not taken, and nothing is asked.
    try answer(core, follow, try screenOfB(a, 7));
    try testing.expect(!holdsView(core));
    try testing.expectEqual(views, queuedFor(core, view_method, "session:b"));
    try answerAttach(core, try screenOfB(a, 7));
    try testing.expect(holdsView(core));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(views, queuedFor(core, view_method, "session:b"));
    try expectAwaitedHeld(core);
}

test "Core: a change event of the shown session asks for its view when the core holds none and its attach was answered (#600)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingWithoutScreen(&recorder, a);
    defer core.destroy();
    try answerError(core, try requestId(core, view_method, "\"session:b\""), "internal");
    try testing.expect(!holdsView(core));

    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":9}");
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    // Another change while that request is on its way asks nothing now.
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":10}");
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 10));
    try testing.expect(holdsView(core));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    // One request at a time: at most the one the change during the request asks for.
    try testing.expect(queuedFor(core, view_method, "session:b") <= 4);
    try expectAwaitedHeld(core);
}

test "Core: a change event of the shown session whose attach is on its way waits for that answer (#600)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    try answerAttach(core, try tabsView(a, "session:a", 1, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{"block:a1"}, .focused = "block:a1" }}, false));
    const follow_views = queuedFor(core, view_method, "session:b");
    core.selectSession("session:b");
    try testing.expect(!attachedTo(core, "session:b"));

    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":9}");
    try testing.expectEqual(follow_views, queuedFor(core, view_method, "session:b"));
    // The attach answer is older than the change: its view is read once more.
    try answerAttach(core, try screenOfB(a, 7));
    try testing.expect(holdsView(core));
    try testing.expectEqual(follow_views + 1, queuedFor(core, view_method, "session:b"));
    try expectAwaitedHeld(core);
}

/// The selected session's view request has been on its way for `ms`. `passed`: an answer to
/// a request sent after it came that long ago, so the server read the view request; null:
/// none came. The link brought a message just now, so it is not quiet. Returns now.
fn ageView(core: *Core, ms: i64, passed: ?i64) i64 {
    core.lock.lock();
    defer core.lock.unlock();
    const now = ds.nowMs(core.io);
    const wait = awaitedView(core) orelse unreachable;
    wait.sent_ms = now - ms;
    wait.passed_ms = if (passed) |p| now - p else null;
    core.last_rx_ms = now;
    return now;
}

/// The time of the selected session's view request on its way (`Core.awaited`), under the
/// core's lock; null with none.
fn awaitedView(core: *Core) ?*core_mod.Awaited {
    for (core.awaited.keys(), core.awaited.values()) |id, *wait| {
        const p = core.pending.get(id) orelse continue;
        if (p == .view and p.view == core.select_gen) return wait;
    }
    return null;
}

/// The time of the attach of `session` on its way (`Core.awaited`), under the core's lock;
/// null with none.
fn awaitedAttach(core: *Core, session: []const u8) ?*core_mod.Awaited {
    for (core.awaited.keys(), core.awaited.values()) |id, *wait| {
        const p = core.pending.get(id) orelse continue;
        if (p == .attach and std.mem.eql(u8, p.attach, session)) return wait;
    }
    return null;
}

/// One turn of the writer with nothing to send at `now` (`writerMain`), then the delivery
/// of what came of it, as the writer releases the lock.
fn watchAt(core: *Core, now: i64) core_mod.Watch {
    core.lock.lock();
    const step = core.watchLink(now);
    core.lock.unlock();
    core.requestState();
    if (awaitedBroken(core)) |why| std.debug.panic("awaited after the writer's turn: {s}", .{why});
    return step;
}

/// Whether the writer, at `now`, only waits for the link: no time of a view request.
fn waitsForLinkOnly(core: *Core, now: i64) bool {
    const step = watchAt(core, now);
    return step == .wait and step.wait > core_mod.view_lost_ms;
}

/// A thread that waits on the core's lock as the writer does, and tells how long it waited.
const Waiter = struct {
    const limit_ms = 20_000;
    ready: bool = false,
    waited: i64 = limit_ms,

    fn wait(self: *Waiter, core: *Core) void {
        core.lock.lock();
        defer core.lock.unlock();
        self.ready = true;
        const start = ds.nowMs(core.io);
        ds.timedWait(&core.lock, limit_ms);
        self.waited = ds.nowMs(core.io) - start;
    }
};

/// How long the writer waits for the view request at `now`, as it adds to its wait.
fn viewLostIn(core: *Core, now: i64) ?i64 {
    core.lock.lock();
    defer core.lock.unlock();
    if (!core.view_inflight) return null;
    const wait = awaitedView(core) orelse return null;
    return wait.lostIn(now);
}

/// The revision of the view of the selected session the core holds; null without one.
fn heldRevision(core: *Core) ?i64 {
    core.lock.lock();
    defer core.lock.unlock();
    return if (core.view) |v| v.revision else null;
}

/// A message this client does not read: the link talks, nothing else.
fn chatter(core: *Core) !void {
    try receiveFmt(core, "{{\"type\":\"nothing_this_client_reads\"}}", .{});
}

const list_of_a_and_b =
    \\{"sessions":[{"session_id":"session:a","label":"a"},{"session_id":"session:b","label":"b"}]}
;

/// `showingWithoutScreen`, then `session:b`'s view at revision 7 comes, and a change to
/// revision 9 asks for it again: that request is left unanswered.
fn showingAnUpdate(recorder: *Recorder, a: std.mem.Allocator) !*Core {
    const core = try showingWithoutScreen(recorder, a);
    errdefer core.destroy();
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 7));
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":9}");
    try testing.expectEqual(@as(?i64, 7), heldRevision(core));
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    return core;
}

test "Core: a shown session's view request the server read but did not answer is given up after its time, as a failed one (#600)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingWithoutScreen(&recorder, a);
    defer core.destroy();
    const old = try requestId(core, view_method, "\"session:b\"");

    // A moment before its time it is waited for, the writer waking at its time, and a tap
    // asks nothing.
    var now = ageView(core, core_mod.view_lost_ms - 1, 10_000);
    try testing.expectEqual(core_mod.Watch{ .wait = 1 }, watchAt(core, now));
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));

    // At its time, with the server's answer to a later request a moment old, the view's
    // own may still be behind it: nothing is asked, and the writer wakes when it is not.
    now = ageView(core, core_mod.view_lost_ms, 500);
    try testing.expectEqual(core_mod.Watch{ .wait = core_mod.view_after_ms - 500 }, watchAt(core, now));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);

    // At its time, that answer long gone by, it is given up as a failed one is: reported,
    // and nothing waits for it.
    now = ageView(core, core_mod.view_lost_ms, 10_000);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try testing.expectEqualStrings("no_answer", recorder.errors.items[0]);
    try testing.expect(waitsForLinkOnly(core, now));
    try testing.expect(!holdsView(core));
    try testing.expect(!try knowsTabs(&recorder, a, "session:b"));

    // Its answer, should it come now, is dropped.
    try answer(core, old, try screenOfB(a, 8));
    try testing.expect(!holdsView(core));
    try testing.expect(!try knowsTabs(&recorder, a, "session:b"));
    // Selected again (the shortcut's Try Again, a tap on its header): asked again, and
    // that answer is taken.
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 9));
    try testing.expect(holdsView(core));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    // With the view held nothing is timed.
    try testing.expect(waitsForLinkOnly(core, ds.nowMs(core.io)));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a view request the server is not known to have read asks for the list at its time, and is given up only a while after that answer (#600)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingWithoutScreen(&recorder, a);
    defer core.destroy();
    const lists = queuedFor(core, "session.list", "id");
    const own = try requestId(core, view_method, "\"session:b\"");

    // A moment before its time nothing is asked: the writer wakes at it.
    var now = ageView(core, core_mod.view_lost_ms - 1, null);
    try testing.expectEqual(core_mod.Watch{ .wait = 1 }, watchAt(core, now));
    try testing.expectEqual(lists, queuedFor(core, "session.list", "id"));

    // At its time no answer to a later request came, only one to a request sent before
    // it: the server may not have read it yet (a stalled link). The list is asked, once.
    try answerError(core, own - 1, "not_found");
    now += 1;
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now));
    try testing.expectEqual(lists + 1, queuedFor(core, "session.list", "id"));
    try testing.expect(waitsForLinkOnly(core, now + 10_000));
    try testing.expectEqual(lists + 1, queuedFor(core, "session.list", "id"));
    try chatter(core);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);

    // Its answer: the server read the view request too. That answer may still be a moment
    // behind it. It wakes the writer, which waits for nothing else then.
    var waiter: Waiter = .{};
    {
        const t = try std.Thread.spawn(.{}, Waiter.wait, .{ &waiter, core });
        defer t.join();
        while (true) {
            core.lock.lock();
            const ready = waiter.ready;
            core.lock.unlock();
            if (ready) break;
            try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
        }
        try answer(core, try requestId(core, "session.list", "\"id\""), list_of_a_and_b);
    }
    try testing.expect(waiter.waited < Waiter.limit_ms / 2);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    now = ds.nowMs(core.io);
    const left = viewLostIn(core, now) orelse return error.TestExpectedTimed;
    try testing.expect(left > core_mod.view_after_ms - 1_000 and left <= core_mod.view_after_ms);
    try testing.expectEqual(core_mod.Watch{ .wait = left }, watchAt(core, now));
    // That while gone: given up, and a tap asks again.
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now + left));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try testing.expectEqualStrings("no_answer", recorder.errors.items[0]);
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    // That request is timed afresh: at its time the list is asked again.
    now = ageView(core, core_mod.view_lost_ms, null);
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now));
    try testing.expectEqual(lists + 2, queuedFor(core, "session.list", "id"));
    try expectAwaitedHeld(core);
}

test "Core: a link back from a stall brings the events made meanwhile before the view's answer, and the answer is taken (#600)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingWithoutScreen(&recorder, a);
    defer core.destroy();
    const own = try requestId(core, view_method, "\"session:b\"");

    const now = ageView(core, 20_000, null);
    try chatter(core);
    try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":3}");
    // The writer's turn: the list is asked, nothing given up.
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try answer(core, own, try screenOfB(a, 8));
    try testing.expect(holdsView(core));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a link back from a stall brings the events made meanwhile before an update's answer, and the update is taken (#600)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingAnUpdate(&recorder, a);
    defer core.destroy();
    const update = try requestId(core, view_method, "\"session:b\"");

    const now = ageView(core, 20_000, null);
    try chatter(core);
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try answer(core, update, try screenOfB(a, 9));
    try testing.expectEqual(@as(?i64, 9), heldRevision(core));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a lost update of a held view is reported nowhere, and the next change asks again (#600)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingAnUpdate(&recorder, a);
    defer core.destroy();

    // The screen is there: given up without a word, and nothing is timed any more.
    const now = ageView(core, core_mod.view_lost_ms, 5_000);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try testing.expectEqual(@as(?i64, 7), heldRevision(core));
    try testing.expect(waitsForLinkOnly(core, now));
    // The next change asks again, though the revision it knew of is still ahead of the view.
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":10}");
    try testing.expectEqual(@as(usize, 4), queuedFor(core, view_method, "session:b"));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 10));
    try testing.expectEqual(@as(?i64, 10), heldRevision(core));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a held view whose update was lost is asked for again when its session is selected again, once (#600)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingAnUpdate(&recorder, a);
    defer core.destroy();
    // While the update is on its way a tap asks nothing.
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));

    // Lost: revision 9 is known, the view is at 7. A tap (the shortcut's Try Again, the
    // session in the sidebar) asks for it again, once.
    const now = ageView(core, core_mod.view_lost_ms, 5_000);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 4), queuedFor(core, view_method, "session:b"));
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 4), queuedFor(core, view_method, "session:b"));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 9));
    try testing.expectEqual(@as(?i64, 9), heldRevision(core));
    // The view is what the server last said: a tap asks nothing.
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 4), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a message that comes before a view request's time leaves it waited for (#600)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingWithoutScreen(&recorder, a);
    defer core.destroy();

    _ = ageView(core, core_mod.view_lost_ms - 2_000, 5_000);
    try chatter(core);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    // The answer comes in its time: taken, and nothing is timed any more.
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 8));
    try testing.expect(holdsView(core));
    try testing.expectEqual(@as(?i64, null), viewLostIn(core, ds.nowMs(core.io)));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a session left before its view request's time keeps no time of it (#600)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingWithoutScreen(&recorder, a);
    defer core.destroy();
    _ = ageView(core, 10_000, 5_000);

    // `session:a` is shown again: its own request is timed from now, and nothing the
    // server answered before it counts for it.
    core.selectSession("session:a");
    const now = ds.nowMs(core.io);
    const left = viewLostIn(core, now) orelse return error.TestExpectedTimed;
    try testing.expect(left > core_mod.view_lost_ms - 5_000 and left <= core_mod.view_lost_ms);
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now + core_mod.view_lost_ms));
    try answer(core, try requestId(core, view_method, "\"session:a\""), try tabsView(a, "session:a", 2, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{"block:a1"}, .focused = "block:a1" }}, false));
    try testing.expectEqual(@as(?i64, null), viewLostIn(core, now));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

// ----------------------------------------------- an attach whose answer is lost (#602)
//
// A `session.attach` whose answer never comes while the link lives is given up as a view
// request is (#600, `Awaited`): its entry goes back to refused, as after an error answer, so
// that nothing asks again by itself and selecting the session asks again. A shown session
// stays selected and is told as a view request's loss is; one not shown says nothing.

const attach_method = protocol.methods.attach;
const lost_ms = core_mod.Awaited.lost_ms;
const after_ms = core_mod.Awaited.after_ms;

/// `bootstrapped` with `session:a` shown: the attach of `session:b` its bootstrap asked for
/// is left unanswered. `read`: the server answered a request sent after it (the bootstrap's
/// last, `server.version`), so it is known to have read the attach.
fn attachUnanswered(recorder: *Recorder, a: std.mem.Allocator, read: bool) !*Core {
    const core = try bootstrapped(recorder);
    errdefer core.destroy();
    try answerAttach(core, try tabsView(a, "session:a", 1, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{"block:a1"}, .focused = "block:a1" }}, false));
    // The view `session:b` is followed with is answered, with a failure that keeps nothing
    // (#613): only the attach is left without its answer, and `session:b`'s tabs unknown.
    try answerError(core, try requestId(core, view_method, "\"session:b\""), "internal");
    const attach = try requestId(core, attach_method, "\"session:b\"");
    const later = try requestId(core, protocol.methods.serverVersion, "");
    try testing.expect(later > attach);
    if (read) try answer(core, later, "{\"rex_version\":\"1.0.1\",\"api_revision\":31}");
    try testing.expect(!attachedTo(core, "session:b"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    return core;
}

/// The link brought a message at `now`, a time the writer is asked about: it is not quiet then.
fn talkedAt(core: *Core, now: i64) void {
    core.lock.lock();
    defer core.lock.unlock();
    core.last_rx_ms = now;
}

test "Core: a shown session's attach the server read but did not answer is given up after its time, and selecting it again asks again (#602)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const since = ds.nowMs(testing.io);
    const core = try attachUnanswered(&recorder, a, true);
    defer core.destroy();
    const old = try requestId(core, attach_method, "\"session:b\"");
    const ready = ds.nowMs(core.io);

    // Shown, it waits for that answer: a tap asks nothing, and the writer wakes at its time.
    core.selectSession("session:b");
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, attach_method, "session:b"));
    const early = watchAt(core, since + lost_ms - 1);
    try testing.expect(early == .wait and early.wait <= ready - since + 1);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);

    // At its time it is given up, and told as a lost view request is. The session stays
    // selected without its screen, and nothing is timed any more.
    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try testing.expectEqualStrings("no_answer", recorder.errors.items[0]);
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try testing.expect(!attachedTo(core, "session:b"));
    try testing.expect(!try knowsTabs(&recorder, a, "session:b"));
    talkedAt(core, now);
    try testing.expect(waitsForLinkOnly(core, now));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, attach_method, "session:b"));

    // Selected again (its row, its pane notification): asked again.
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, attach_method, "session:b"));
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, attach_method, "session:b"));
    // The lost answer, should it come now, is dropped; the new one is taken.
    try answer(core, old, try std.fmt.allocPrint(a, "{{\"client_id\":\"client:me\",\"view\":{s}}}", .{try screenOfB(a, 8)}));
    try testing.expect(!attachedTo(core, "session:b"));
    try testing.expect(!try knowsTabs(&recorder, a, "session:b"));
    try answerAttach(core, try screenOfB(a, 9));
    try testing.expect(attachedTo(core, "session:b"));
    try testing.expect(holdsView(core));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    // Answered: nothing is timed.
    talkedAt(core, now);
    try testing.expect(waitsForLinkOnly(core, now));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: an attach of a session not shown that was lost is given up without a word, is not asked again by a list, and is asked when the session is selected (#602)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachUnanswered(&recorder, a, true);
    defer core.destroy();
    const old = try requestId(core, attach_method, "\"session:b\"");

    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    try testing.expect(!attachedTo(core, "session:b"));
    // Its answer, should it come now, is dropped.
    try answer(core, old, try std.fmt.allocPrint(a, "{{\"client_id\":\"client:me\",\"view\":{s}}}", .{try screenOfB(a, 8)}));
    try testing.expect(!attachedTo(core, "session:b"));
    // A list answer does not ask for it again.
    core.receive("{\"type\":\"event\",\"seq\":2,\"payload\":{\"type\":\"session_moved\",\"payload\":{\"session_id\":\"session:b\"}}}");
    try answer(core, (try pendingId(core, .list)) orelse return error.NoListRequest, list_of_a_and_b);
    try testing.expectEqual(@as(usize, 1), queuedFor(core, attach_method, "session:b"));

    // Selected later: asked again, and that answer shows it.
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, attach_method, "session:b"));
    try answerAttach(core, try screenOfB(a, 9));
    try testing.expect(attachedTo(core, "session:b"));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: attaches the server is not known to have read ask for one list at their time, all of them, and are given up after its answer (#602)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    // A first connection to a server with four sessions: each is asked to attach, `a` shown.
    const core = try bootstrappedList(&recorder, a, &.{ "a", "b", "c", "d" });
    defer core.destroy();
    try testing.expectEqual(@as(usize, 4), queued(core, attach_method));
    const lists = queuedFor(core, "session.list", "id");

    // At their time one list goes, for them all, and no other after it.
    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now));
    try testing.expectEqual(lists + 1, queuedFor(core, "session.list", "id"));
    try testing.expect(watchAt(core, now + 1_000) != .sent);
    try testing.expectEqual(lists + 1, queuedFor(core, "session.list", "id"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);

    // Its answer: the server read them all. A while after it they are given up together;
    // only the shown one is told.
    try answer(core, try requestId(core, "session.list", "\"id\""),
        \\{"sessions":[{"session_id":"session:a","label":"a"},{"session_id":"session:b","label":"b"},{"session_id":"session:c","label":"c"},{"session_id":"session:d","label":"d"}]}
    );
    try testing.expectEqual(@as(usize, 4), queued(core, attach_method));
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now + 1_000 + after_ms));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try testing.expectEqualStrings("no_answer", recorder.errors.items[0]);
    try testing.expectEqual(@as(usize, 0), attachedCount(core));
    talkedAt(core, now + 1_000 + after_ms);
    try testing.expect(waitsForLinkOnly(core, now + 1_000 + after_ms));
    try testing.expectEqual(@as(usize, 4), queued(core, attach_method));
    try expectAwaitedHeld(core);
}

test "Core: a request that comes due after a list went out after it asks no list of its own (#602)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachUnanswered(&recorder, a, false);
    defer core.destroy();
    const attach_sent = ds.nowMs(core.io);
    // A view request of the shown session goes later: its time comes later.
    try std.Io.sleep(testing.io, .fromMilliseconds(50), .awake);
    const views = queuedFor(core, view_method, "session:a");
    const view_before = ds.nowMs(core.io);
    try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":9}");
    const view_sent = ds.nowMs(core.io);
    try testing.expectEqual(views + 1, queuedFor(core, view_method, "session:a"));
    try testing.expect(view_before > attach_sent);
    const lists = queuedFor(core, "session.list", "id");

    // The attach's time: a list goes. The view request's time is not yet.
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, attach_sent + lost_ms));
    try testing.expectEqual(lists + 1, queuedFor(core, "session.list", "id"));
    // The view request's time: the list went after it, and its answer tells of both.
    try testing.expect(watchAt(core, view_sent + lost_ms) != .sent);
    try testing.expectEqual(lists + 1, queuedFor(core, "session.list", "id"));
    try answerList(core, a, &.{ "a", "b" });
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, view_sent + lost_ms + after_ms));
    // Neither is told: the session the attach is of is not shown, and the view is held.
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try testing.expect(!attachedTo(core, "session:b"));
    try testing.expectEqual(@as(?i64, 1), heldRevision(core));
    try expectAwaitedHeld(core);
}

test "Core: a link back from a stall brings the events made meanwhile before the attach's answer, and the answer is taken (#602)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachUnanswered(&recorder, a, false);
    defer core.destroy();
    core.selectSession("session:b");
    const lists = queuedFor(core, "session.list", "id");

    const now = ds.nowMs(core.io) + 20_000;
    try chatter(core);
    try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":3}");
    // The writer's turn: the list is asked, nothing given up.
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now));
    try testing.expectEqual(lists + 1, queuedFor(core, "session.list", "id"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try answerAttach(core, try screenOfB(a, 8));
    try testing.expect(attachedTo(core, "session:b"));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

/// The attach of `session` on its way has been for `ms`. `passed`: an answer to a request
/// sent after it came that long ago, so the server read it; null: none came. The link
/// brought a message just now, so it is not quiet. Returns now.
fn ageAttach(core: *Core, session: []const u8, ms: i64, passed: ?i64) !i64 {
    core.lock.lock();
    defer core.lock.unlock();
    const now = ds.nowMs(core.io);
    const state = core.attached.get(session) orelse return error.NotAsked;
    if (state != .asked) return error.NotAsked;
    const wait = awaitedAttach(core, session) orelse return error.NotAsked;
    wait.sent_ms = now - ms;
    wait.passed_ms = if (passed) |p| now - p else null;
    core.last_rx_ms = now;
    return now;
}

test "Core: an attach the server read a moment ago is waited for a while more, the writer waking for it (#602)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachUnanswered(&recorder, a, false);
    defer core.destroy();
    core.selectSession("session:b");

    // A moment before its time: the writer wakes at it.
    var now = try ageAttach(core, "session:b", lost_ms - 1, 10_000);
    try testing.expectEqual(core_mod.Watch{ .wait = 1 }, watchAt(core, now));
    // At its time, with the server's answer to a later request a moment old, its own may
    // still be behind it: nothing is asked, and the writer wakes when it is not.
    now = try ageAttach(core, "session:b", lost_ms, 500);
    try testing.expectEqual(core_mod.Watch{ .wait = after_ms - 500 }, watchAt(core, now));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    now = try ageAttach(core, "session:b", lost_ms, after_ms);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try testing.expect(!attachedTo(core, "session:b"));
    try expectAwaitedHeld(core);
}

test "Core: the server's answer that tells, past an attach's time, that it read the attach wakes the writer (#602)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachUnanswered(&recorder, a, false);
    defer core.destroy();
    core.selectSession("session:b");

    // Past its time and not known to be read: the list is asked, and then nothing is timed.
    var now = try ageAttach(core, "session:b", 20_000, null);
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now));
    try testing.expect(waitsForLinkOnly(core, now));
    var waiter: Waiter = .{};
    {
        const t = try std.Thread.spawn(.{}, Waiter.wait, .{ &waiter, core });
        defer t.join();
        while (true) {
            core.lock.lock();
            const ready = waiter.ready;
            core.lock.unlock();
            if (ready) break;
            try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
        }
        try answer(core, try requestId(core, "session.list", "\"id\""), list_of_a_and_b);
    }
    try testing.expect(waiter.waited < Waiter.limit_ms / 2);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    now = ds.nowMs(core.io);
    talkedAt(core, now);
    const step = watchAt(core, now);
    try testing.expect(step == .wait and step.wait > after_ms - 1_000 and step.wait <= after_ms);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now + step.wait));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a list asked at one attach's time counts for the attaches sent before it whose time has not come (#602)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrappedList(&recorder, a, &.{ "a", "b", "c" });
    defer core.destroy();
    const lists = queuedFor(core, "session.list", "id");
    _ = try ageAttach(core, "session:c", lost_ms - 5_000, null);
    _ = try ageAttach(core, "session:a", lost_ms - 5_000, null);
    const now = try ageAttach(core, "session:b", lost_ms, null);

    // `session:b`'s time: a list goes, after all three.
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now));
    try testing.expectEqual(lists + 1, queuedFor(core, "session.list", "id"));
    // The others' time: that list's answer tells of them too, so none goes for them.
    try testing.expect(watchAt(core, now + 5_000) != .sent);
    try testing.expectEqual(lists + 1, queuedFor(core, "session.list", "id"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a fenced core whose resuming attach is lost keeps its panes and their input waiting without a word, and selecting the session again resumes them (#602)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try fencedList(&recorder, a, null, &.{ "m1", "x1" });
    defer core.destroy();
    core.receive("{\"type\":\"welcome\",\"protocol\":\"rex.control.v1\",\"client\":{\"id\":\"" ++ me ++ "\",\"reconnect_token\":\"\"},\"api_revision\":18}");
    var buf: [1024]u8 = undefined;
    try answerAttach(core, try std.mem.replaceOwned(u8, a, try sizeView(&buf, 1, me), "session:a", "session:m1"));
    core.paneSurface(term_block, &fake_window, 1000, 600);
    {
        core.lock.lock();
        defer core.lock.unlock();
        core.linkEnded();
    }
    try answerFencedBootstrap(core, a, &.{ "m1", "x1" });
    try testing.expect(holdsView(core));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, attach_method, "session:m1"));
    // Typed while the resuming attach is on its way: kept on the pane. A change meanwhile
    // waits for that answer too (`view_again`), so no view request is on its way.
    core.command("{\"op\":\"sendText\",\"block\":\"" ++ term_block ++ "\",\"text\":\"first\"}");
    try sessionEvent(core, "session:m1", "session_view_changed", "{\"revision\":9}");
    try testing.expectEqual(@as(usize, 0), queuedFor(core, view_method, "session:m1"));

    // The resuming attach is lost. The last connection's view and panes stay, waiting for
    // an attach answer; the screen shows, so nothing is said, as for a view request (#600).
    const now = try ageAttach(core, "session:m1", lost_ms, after_ms);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try testing.expect(!attachedTo(core, "session:m1"));
    try testing.expect(holdsView(core));
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    // What is typed now waits too: nothing is written, nor a stream started, for a session
    // the core does not know to be attached.
    core.key(term_block, 66, 0, 0, 0); // KEYCODE_ENTER
    try testing.expectEqual(@as(usize, 0), queued(core, terminal_write));
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));
    try testing.expectEqual(@as(u32, 0), streamRestarts(core, term_block));

    // Selected again: asked once more, with the view held. The attach comes first, though a
    // newer revision is known: a view request would only wait for it (`view_again`).
    core.selectSession("session:m1");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, attach_method, "session:m1"));
    try testing.expectEqual(@as(usize, 0), queuedFor(core, view_method, "session:m1"));
    core.selectSession("session:m1");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, attach_method, "session:m1"));
    // Its answer resumes the panes, as the first one's would have: the stream starts again
    // once, and what was typed meanwhile is written, after the pane is taken.
    try answerAttach(core, try std.mem.replaceOwned(u8, a, try sizeView(&buf, 2, other), "session:a", "session:m1"));
    try testing.expect(attachedTo(core, "session:m1"));
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    try testing.expectEqual(@as(u32, 1), streamRestarts(core, term_block));
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, terminal_write));
    try expectRequest(core, terminal_write, "{\"session_id\":\"session:m1\",\"block_id\":\"" ++ term_block ++ "\",\"args\":{\"data\":\"first\\r\"}}");
    // The change it waited for is read now, once.
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:m1"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: an attach and a view request of the shown session lost at one time are told once (#602)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachUnanswered(&recorder, a, true);
    defer core.destroy();
    // Shown while its attach is on its way; a change of a tab's name asks for its view.
    core.selectSession("session:b");
    const views = queuedFor(core, view_method, "session:b");
    try sessionEvent(core, "session:b", "window_label_changed", "{\"window_id\":\"window:b1\",\"label\":\"x\"}");
    try testing.expectEqual(views + 1, queuedFor(core, view_method, "session:b"));
    try testing.expect(!holdsView(core));

    // Both are lost in one turn of the writer: one notice.
    _ = try ageAttach(core, "session:b", lost_ms, after_ms);
    const now = ageView(core, lost_ms, after_ms);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try testing.expectEqualStrings("no_answer", recorder.errors.items[0]);
    // Selected again, the attach is asked, whose answer brings the view.
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, attach_method, "session:b"));
    try answerAttach(core, try screenOfB(a, 8));
    try testing.expect(holdsView(core));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a session left while its attach is on its way is given up without a word, and asked again when selected (#602)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachUnanswered(&recorder, a, true);
    defer core.destroy();
    core.selectSession("session:b");
    core.selectSession("session:a");
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, attach_method, "session:b"));

    // Not shown at its time: given up as one not shown is, without a word.
    const now = try ageAttach(core, "session:b", lost_ms, after_ms);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    try testing.expect(attachedTo(core, "session:a"));
    try testing.expect(!attachedTo(core, "session:b"));
    // Selected again: asked again, and its answer shows it.
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, attach_method, "session:b"));
    try answerAttach(core, try screenOfB(a, 8));
    try testing.expect(attachedTo(core, "session:b"));
    try testing.expect(holdsView(core));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a change of the shown session whose attach was given up asks for nothing, and the attach asked again reads it (#602)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachUnanswered(&recorder, a, true);
    defer core.destroy();
    core.selectSession("session:b");
    const now = try ageAttach(core, "session:b", lost_ms, after_ms);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);

    // A change while given up: nothing is asked by itself.
    const views = queuedFor(core, view_method, "session:b");
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":9}");
    try testing.expectEqual(views, queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, attach_method, "session:b"));
    // Selected again: the attach's answer is older than that change, so the view is read.
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, attach_method, "session:b"));
    try answerAttach(core, try screenOfB(a, 8));
    try testing.expect(holdsView(core));
    try testing.expectEqual(views + 1, queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

// ------------------------------------- a tab of the shown session picked (#600, #602)
//
// The sidebar's tab row of the shown session sends `selectWindow`, not `selectSession`. It
// asks again for what the shown session lacks as selecting the session does: its view
// request lost or failed, an update of its view lost, its attach lost or refused. With
// nothing lost, or a request on its way, it asks for nothing but the tab.

const focus_method = protocol.methods.focusWindow;

/// The tab row of `session:b`'s tab `window:b1` tapped in the sidebar.
fn pickTabOfB(core: *Core) void {
    core.command("{\"op\":\"selectWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}");
}

test "Core: a tab of the shown session picked after its view request was lost asks for the view again, once (#600)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingWithoutScreen(&recorder, a);
    defer core.destroy();
    const now = ageView(core, core_mod.view_lost_ms, 10_000);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expect(!holdsView(core));

    pickTabOfB(core);
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, focus_method, "window:b1"));
    pickTabOfB(core);
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 2), queuedFor(core, focus_method, "window:b1"));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 9));
    try testing.expect(holdsView(core));
    try expectAwaitedHeld(core);
}

test "Core: a tab of the shown session picked after an update of its view was lost asks for it again, once (#600)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingAnUpdate(&recorder, a);
    defer core.destroy();
    // While the update is on its way: the tab only.
    pickTabOfB(core);
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, focus_method, "window:b1"));

    const now = ageView(core, core_mod.view_lost_ms, 5_000);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    pickTabOfB(core);
    try testing.expectEqual(@as(usize, 4), queuedFor(core, view_method, "session:b"));
    pickTabOfB(core);
    try testing.expectEqual(@as(usize, 4), queuedFor(core, view_method, "session:b"));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 9));
    try testing.expectEqual(@as(?i64, 9), heldRevision(core));
    // The view is what the server last said: the tab only.
    pickTabOfB(core);
    try testing.expectEqual(@as(usize, 4), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 4), queuedFor(core, focus_method, "window:b1"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a tab of the shown session picked after its attach was lost asks for the attach again, once (#602)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachUnanswered(&recorder, a, true);
    defer core.destroy();
    core.selectSession("session:b");
    // While the attach is on its way: the tab only.
    pickTabOfB(core);
    try testing.expectEqual(@as(usize, 1), queuedFor(core, attach_method, "session:b"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, focus_method, "window:b1"));

    const now = try ageAttach(core, "session:b", lost_ms, after_ms);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    pickTabOfB(core);
    try testing.expectEqual(@as(usize, 2), queuedFor(core, attach_method, "session:b"));
    pickTabOfB(core);
    try testing.expectEqual(@as(usize, 2), queuedFor(core, attach_method, "session:b"));
    try testing.expectEqual(@as(usize, 3), queuedFor(core, focus_method, "window:b1"));
    try answerAttach(core, try screenOfB(a, 8));
    try testing.expect(attachedTo(core, "session:b"));
    try testing.expect(holdsView(core));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a tab of the shown session picked by its id alone asks again as well (#602)" {
    // An overview card and the palette's Go to Tab name the tab only.
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachUnanswered(&recorder, a, true);
    defer core.destroy();
    core.selectSession("session:b");
    const now = try ageAttach(core, "session:b", lost_ms, after_ms);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    core.command("{\"op\":\"selectWindow\",\"window\":\"window:b1\"}");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, attach_method, "session:b"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, focus_method, "window:b1"));
    try answerAttach(core, try screenOfB(a, 8));
    try testing.expect(holdsView(core));
    try expectAwaitedHeld(core);
}

test "Core: a tab of the shown session picked while nothing was lost asks for the tab only (#600, #602)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    // Its view request on its way.
    const core = try showingWithoutScreen(&recorder, a);
    defer core.destroy();
    pickTabOfB(core);
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, attach_method, "session:b"));
    // Its view held and current.
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 7));
    try testing.expectEqual(@as(?i64, 7), heldRevision(core));
    pickTabOfB(core);
    pickTabOfB(core);
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, attach_method, "session:b"));
    try testing.expectEqual(@as(usize, 3), queuedFor(core, focus_method, "window:b1"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

// ------------------------------- a pane write, a take or a refresh whose answer is lost (#613)
//
// More requests keep a mark while their answers are on their way. Each is timed as a view
// request is (`Awaited`) and given up by its rule when its answer is lost on a link that
// lives: a pane's write as sent (the server read it, and answers a write as soon as it holds
// it), a take as a refused one, a tab's refresh and a followed session's view by reading
// again when something changed meanwhile. None is told, and none is sent again by itself.

/// `withTerminal` owned by `owner`, with `session:b`'s attach and followed view answered:
/// nothing is timed but what a test sends.
fn quietTerminal(recorder: *Recorder, a: std.mem.Allocator, owner: []const u8) !*Core {
    const core = try withTerminal(recorder, owner);
    errdefer core.destroy();
    try answerAttach(core, try screenOfB(a, 7));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 7));
    try testing.expectEqual(@as(usize, 0), timedCount(core));
    return core;
}

/// How many requests on their way the core times (`Core.awaited`).
fn timedCount(core: *Core) usize {
    core.lock.lock();
    defer core.lock.unlock();
    return core.awaited.count();
}

/// How many requests of kind `tag` (a `Pending` tag) the core times.
fn timedOf(core: *Core, tag: anytype) usize {
    core.lock.lock();
    defer core.lock.unlock();
    var n: usize = 0;
    for (core.awaited.keys()) |id| {
        if (core.pending.get(id)) |p| if (std.meta.activeTag(p) == tag) {
            n += 1;
        };
    }
    return n;
}

const writes_ls = "\"data\":\"ls\"";

test "Core: a pane's write the server read but did not answer is given up as sent: what was typed meanwhile goes on, and nothing is said (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try quietTerminal(&recorder, a, me);
    defer core.destroy();
    try testing.expect(core.sendText(term_block, "ls"));
    const first = try requestId(core, terminal_write, writes_ls);
    // Typed while it is on its way: kept on the pane.
    try testing.expect(core.sendText(term_block, " -l"));
    try testing.expectEqual(@as(usize, 1), queued(core, terminal_write));
    const lists = queuedFor(core, "session.list", "id");

    // At its time the server is not known to have read it: one list is asked.
    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now));
    try testing.expectEqual(lists + 1, queuedFor(core, "session.list", "id"));
    try answerList(core, a, &.{ "a", "b" });
    try testing.expectEqual(@as(usize, 1), queued(core, terminal_write));

    // A while after that answer it is given up as sent: it is not written again, what was
    // typed meanwhile is, and nothing is said.
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now + after_ms));
    try testing.expectEqual(@as(usize, 2), queued(core, terminal_write));
    try expectRequest(core, terminal_write, "{\"session_id\":\"session:a\",\"block_id\":\"" ++ term_block ++ "\",\"args\":{\"data\":\" -l\"}}");
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);

    // Its answer, should it come now, is dropped: the next write is still on its way, and
    // what is typed waits for that one's answer.
    try answer(core, first, "{\"bytes_written\":2}");
    try testing.expect(core.sendText(term_block, "x"));
    try testing.expectEqual(@as(usize, 2), queued(core, terminal_write));
    try answer(core, try requestId(core, terminal_write, "\"data\":\" -l\""), "{\"bytes_written\":3}");
    try testing.expectEqual(@as(usize, 3), queued(core, terminal_write));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a link back from a stall brings the events made meanwhile before a write's answer, and the answer is taken (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try quietTerminal(&recorder, a, me);
    defer core.destroy();
    try testing.expect(core.sendText(term_block, "ls"));
    const first = try requestId(core, terminal_write, writes_ls);
    try testing.expect(core.sendText(term_block, " -l"));
    const lists = queuedFor(core, "session.list", "id");

    const now = ds.nowMs(core.io) + 20_000;
    try chatter(core);
    try sessionEvent(core, "session:b", "session_label_changed", "{}");
    // The writer's turn: the list is asked, nothing given up.
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now));
    try testing.expectEqual(lists + 2, queuedFor(core, "session.list", "id"));
    try testing.expectEqual(@as(usize, 1), queued(core, terminal_write));
    // The write's answer comes after them: taken, and what was typed goes on.
    try answer(core, first, "{\"bytes_written\":2}");
    try testing.expectEqual(@as(usize, 2), queued(core, terminal_write));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a write on its way of a pane that goes is timed no more (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try quietTerminal(&recorder, a, me);
    defer core.destroy();
    try testing.expect(core.sendText(term_block, "ls"));
    try testing.expectEqual(@as(usize, 1), timedCount(core));

    // Another session is shown: the pane goes, and its write's time with it. (Its tab's
    // lead block is read now, timed as such.)
    core.selectSession("session:b");
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 8));
    try testing.expect(!hasPane(core, term_block));
    try testing.expectEqual(@as(usize, 0), timedOf(core, .write));
    try expectAwaitedHeld(core);
}

test "Core: the requests on their way when the link drops are timed no more (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try quietTerminal(&recorder, a, me);
    defer core.destroy();
    try testing.expect(core.sendText(term_block, "ls"));
    try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":9}");
    try testing.expectEqual(@as(usize, 2), timedCount(core));

    {
        core.lock.lock();
        defer core.lock.unlock();
        core.linkEnded();
    }
    try testing.expectEqual(@as(usize, 0), timedCount(core));
    try expectAwaitedHeld(core);
    try testing.expect(waitsForLinkOnly(core, ds.nowMs(core.io)));
    try expectAwaitedHeld(core);
}

test "Core: a core that turns to another server times nothing of the last one (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    // A first connection to a server with three sessions: their attaches are on their way.
    const core = try bootstrappedList(&recorder, a, &.{ "a", "b", "c" });
    defer core.destroy();
    try testing.expect(timedCount(core) >= 3);

    core.connect("ftp://not-a-server", null);
    try testing.expectEqual(@as(usize, 0), timedCount(core));
    try expectAwaitedHeld(core);
}

const touch_term = "{\"op\":\"touch\",\"block\":\"" ++ term_block ++ "\"}";

/// Whether the pane of `block` is this client's and its take on its way.
fn takeState(core: *Core, block: []const u8) struct { owned: bool, taking: bool } {
    core.lock.lock();
    defer core.lock.unlock();
    const entry = core.entries.get(block).?;
    return .{ .owned = entry.size.owned, .taking = entry.size.take_inflight };
}

test "Core: a take the server read but did not answer is given up as a refused one: nothing takes again by itself, and a touch takes (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try quietTerminal(&recorder, a, other);
    defer core.destroy();
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    const first = (try pendingId(core, .take)) orelse return error.NoTakeRequest;
    // A use while it is on its way takes nothing more.
    core.command(touch_term);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));

    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now));
    try answerList(core, a, &.{ "a", "b" });
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now + after_ms));
    // As refused: nothing is sent by itself, and nothing is said.
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try testing.expect(!takeState(core, term_block).taking);

    // The next use takes again: a touch, as a finger on the pane sends.
    core.command(touch_term);
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));
    // The lost answer, should it come now, is dropped: the new take is still on its way,
    // and the pane is not this client's until its answer.
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"blocks\":[{{\"block_id\":\"" ++ term_block ++ "\",\"owner\":\"" ++ me ++ "\"}}]}}}}", .{first});
    try testing.expect(!takeState(core, term_block).owned);
    try testing.expect(takeState(core, term_block).taking);
    try answerTake(core, me);
    try testing.expect(takeState(core, term_block).owned);
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a take on its way of a pane that goes on watched is timed no more, and its write still is (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try quietTerminal(&recorder, a, other);
    defer core.destroy();
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expect(core.sendText(term_block, "ls"));
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, terminal_write));
    try testing.expectEqual(@as(usize, 2), timedCount(core));

    // The app keeps the block streamed, and another session is shown: the pane is only
    // looked at from here on. Its take counts for nothing (`givenUp`); its write is still on
    // its way.
    demand(core, "{\"session\":\"session:a\",\"block\":\"" ++ term_block ++ "\"}");
    core.selectSession("session:b");
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 8));
    try testing.expect(watched(core, term_block));
    try testing.expectEqual(@as(usize, 0), timedOf(core, .take));
    try testing.expectEqual(@as(usize, 1), timedOf(core, .write));
    try expectAwaitedHeld(core);
    try answer(core, try requestId(core, terminal_write, writes_ls), "{\"bytes_written\":2}");
    try testing.expectEqual(@as(usize, 0), timedOf(core, .write));
    try expectAwaitedHeld(core);
}

test "Core: a take lost while its pane was shown again owes nothing once given up: a fit takes nothing, a touch does (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try quietTerminal(&recorder, a, other);
    defer core.destroy();
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    // Hidden and shown again while the take is on its way: a take is owed after it.
    core.paneSurface(term_block, null, 0, 0);
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));

    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now));
    try answerList(core, a, &.{ "a", "b" });
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now + after_ms));
    // Given up as a refused one, which owes nothing: a fit takes nothing by itself.
    core.command("{\"op\":\"fit\",\"block\":\"" ++ term_block ++ "\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    core.command(touch_term);
    try testing.expectEqual(@as(usize, 2), queued(core, own_block));
    try expectAwaitedHeld(core);
}

const read_status = protocol.methods.terminalProgramStatus;
const read_title = protocol.methods.terminalTitle;

/// `quietTerminal` owned by this client, then `session:b`'s view changes to one tab led by
/// the terminal `block:b1`: its process, status and title are asked, and left unanswered.
fn followedLead(recorder: *Recorder, a: std.mem.Allocator) !*Core {
    const core = try quietTerminal(recorder, a, me);
    errdefer core.destroy();
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":8}");
    try answer(core, try requestId(core, view_method, "\"session:b\""), try tabsView(a, "session:b", 8, "window:b1", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"}, .focused = "block:b1" },
    }, true));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, process_method, "block:b1"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, read_status, "block:b1"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, read_title, "block:b1"));
    return core;
}

const b1 = "\"block_id\":\"block:b1\"";
const runs_vim = "{\"last_exit\":null,\"foreground\":{\"name\":\"vim\",\"cwd\":\"/home/alice\"},\"home\":\"/home/alice\"}";
const runs_zsh = "{\"last_exit\":null,\"foreground\":{\"name\":\"zsh\",\"cwd\":\"/home/alice\"},\"home\":\"/home/alice\"}";

test "Core: a tab's refresh whose answer is lost is given up, and read again for a change that came meanwhile (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try followedLead(&recorder, a);
    defer core.destroy();
    const first = try requestId(core, process_method, b1);
    // The reads sent after it are answered: the server read it too.
    try answer(core, try requestId(core, read_status, b1), "{\"programs\":[]}");
    try answer(core, try requestId(core, read_title, b1), "{\"title\":\"shell\"}");
    // What it runs changes while the read is on its way: marked, not asked.
    try blockEvent(core, "session:b", "block:b1", "process_changed", "{\"generation\":2}");
    try testing.expectEqual(@as(usize, 1), queuedFor(core, process_method, "block:b1"));

    // A moment before its time it is waited for; at its time it is given up, no list asked.
    const lists = queuedFor(core, "session.list", "id");
    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expect(watchAt(core, now - 1_000) == .wait);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(lists, queuedFor(core, "session.list", "id"));
    // Given up: read again, once, for the change; nothing is said.
    try testing.expectEqual(@as(usize, 2), queuedFor(core, process_method, "block:b1"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);

    // The lost answer, should it come now, is dropped: the tab does not take it, and a change
    // marks the read on its way.
    try answer(core, first, runs_vim);
    try testing.expect(!std.mem.eql(u8, "vim", field((try tabsOf(&recorder, a, "session:b"))[0], "program")));
    try blockEvent(core, "session:b", "block:b1", "process_changed", "{\"generation\":3}");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, process_method, "block:b1"));
    try answer(core, try requestId(core, process_method, b1), runs_zsh);
    try testing.expectEqualStrings("zsh", field((try tabsOf(&recorder, a, "session:b"))[0], "program"));
    try testing.expectEqual(@as(usize, 3), queuedFor(core, process_method, "block:b1"));
    try expectAwaitedHeld(core);
}

test "Core: a tab's refresh lost with nothing changed meanwhile asks nothing, and the next change asks (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try followedLead(&recorder, a);
    defer core.destroy();
    try answer(core, try requestId(core, process_method, b1), runs_zsh);
    try answer(core, try requestId(core, read_title, b1), "{\"title\":\"shell\"}");

    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, read_status, "block:b1"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    // Nothing is timed now.
    talkedAt(core, now);
    try testing.expect(waitsForLinkOnly(core, now));
    // The next change asks, as for a read that was answered.
    try blockEvent(core, "session:b", "block:b1", "program_status_changed", "{}");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, read_status, "block:b1"));
    try expectAwaitedHeld(core);
}

test "Core: the refreshes on their way of a tab that closes are timed no more (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try followedLead(&recorder, a);
    defer core.destroy();
    try testing.expectEqual(@as(usize, 3), timedCount(core));

    // The tab closes: its lead goes, and the times of its reads with it.
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":9}");
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 9));
    try testing.expectEqual(@as(usize, 0), timedCount(core));
    try expectAwaitedHeld(core);
    const later = ds.nowMs(core.io) + lost_ms;
    talkedAt(core, later);
    try testing.expect(waitsForLinkOnly(core, later));
    try expectAwaitedHeld(core);
}

/// `bootstrapped` with `session:a` shown and both attaches answered: the view `session:b` is
/// followed with is on its way, and left unanswered. Returns its request id.
fn followUnanswered(recorder: *Recorder, a: std.mem.Allocator, core: *Core) !u64 {
    try answerAttach(core, try tabsView(a, "session:a", 1, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{"block:a1"}, .focused = "block:a1" }}, false));
    try answerAttach(core, try screenOfB(a, 7));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:b"));
    try testing.expect(!try knowsTabs(recorder, a, "session:b"));
    return requestId(core, view_method, "\"session:b\"");
}

test "Core: a followed session's view request whose answer is lost is given up, and read again for a change that came meanwhile (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    const first = try followUnanswered(&recorder, a, core);
    // A change while it is on its way: its answer would have been compared with it.
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":9}");
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:b"));

    // The attaches sent after it are answered: at its time it is given up, no list asked.
    const lists = queuedFor(core, "session.list", "id");
    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expect(watchAt(core, now - 1_000) == .wait);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(lists, queuedFor(core, "session.list", "id"));
    // Given up: read again, once, for the change; nothing is said.
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);

    // The lost answer, should it come now, brings the tabs it holds, and asks nothing: the
    // request on its way asks for the change. Its answer brings the newer tabs.
    try answer(core, first, try screenOfB(a, 8));
    try testing.expect(try knowsTabs(&recorder, a, "session:b"));
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 9));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a followed session's view request lost with nothing changed meanwhile asks nothing, and the next change asks (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    _ = try followUnanswered(&recorder, a, core);

    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    talkedAt(core, now);
    try testing.expect(waitsForLinkOnly(core, now));
    // The next change asks, and its answer brings the tabs.
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":9}");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 9));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    try expectAwaitedHeld(core);
}

test "Core: a followed session's view request on its way is timed no more when the session goes (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    _ = try followUnanswered(&recorder, a, core);
    try testing.expectEqual(@as(usize, 1), timedOf(core, .follow_view));

    // `session:b` leaves the list: it is followed no more, and its request's time goes.
    core.receive("{\"type\":\"event\",\"seq\":2,\"payload\":{\"type\":\"session_moved\",\"payload\":{\"session_id\":\"session:a\"}}}");
    try answer(core, (try pendingId(core, .list)) orelse return error.NoListRequest,
        \\{"sessions":[{"session_id":"session:a","label":"a"}]}
    );
    try testing.expectEqual(@as(usize, 0), timedOf(core, .follow_view));
    try expectAwaitedHeld(core);
}

test "Core: the late answer to a followed session's view request given up before its first view came brings its tabs (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    const first = try followUnanswered(&recorder, a, core);

    // Given up with nothing changed meanwhile: nothing is asked, and nothing is said. The
    // follow has no view, so nothing else would bring its tabs until the next change.
    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 1), lateKept(core));
    talkedAt(core, now);
    try testing.expect(waitsForLinkOnly(core, now));

    // The answer comes after all: the session's tabs show, and nothing more is asked.
    try answer(core, first, try screenOfB(a, 8));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(@as(usize, 0), lateKept(core));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a followed session's view request given up is asked again by the next list (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    const first = try followUnanswered(&recorder, a, core);
    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:b"));

    // A list, as any that follows its sessions: the view given up was not read on this
    // connection, so it is asked again.
    core.receive("{\"type\":\"event\",\"seq\":2,\"payload\":{\"type\":\"session_moved\",\"payload\":{\"session_id\":\"session:b\"}}}");
    try answerList(core, a, &.{ "a", "b" });
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    // Its answer brings the tabs; the lost one, should it come after, changes nothing.
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 9));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(@as(usize, 0), lateKept(core));
    try answer(core, first, try screenOfB(a, 8));
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: the late answer to the view a shown session was followed with becomes its view as the answer would have (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    // `session:b` attached and selected; its own view request fails (told), and the view its
    // follow asked for before is lost: given up without a word.
    const follow = try selectedBeforeItsFollow(&recorder, a, core);
    try answerError(core, try requestId(core, view_method, "\"session:b\""), "internal");
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 1), lateKept(core));
    try testing.expect(!holdsView(core));

    // It comes after all: as its answer would have, it is the session's view at once, and
    // the session asks for its own (#600).
    try answer(core, follow, try screenOfB(a, 8));
    try testing.expect(holdsView(core));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 0), lateKept(core));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

// ------------------------------- the late answer to a request given up without a word (#613)
//
// A view request given up while a view is held (the shown session's, a followed session's)
// told nobody: its answer, should it come after all, is taken as an update, and a view
// older than the one held is dropped as ever. It clears no mark: a request sent after it
// waits for its own answer. A request given up with a word (`no_answer`) keeps its late
// answer dropped, so that what was said and what is shown agree.

/// Whether the shown session's view request is on its way.
fn viewAsked(core: *Core) bool {
    core.lock.lock();
    defer core.lock.unlock();
    return core.view_inflight;
}

test "Core: the late answer to a held view's update given up without a word is taken (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingAnUpdate(&recorder, a);
    defer core.destroy();
    const old = try requestId(core, view_method, "\"session:b\"");
    const now = ageView(core, core_mod.view_lost_ms, 5_000);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(?i64, 7), heldRevision(core));

    // Its answer comes after all: the screen takes it, and nothing is said or asked.
    try testing.expectEqual(@as(usize, 1), lateKept(core));
    const views = queuedFor(core, view_method, "session:b");
    try answer(core, old, try screenOfB(a, 9));
    try testing.expectEqual(@as(?i64, 9), heldRevision(core));
    try testing.expectEqual(@as(usize, 0), lateKept(core));
    try testing.expectEqual(views, queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    talkedAt(core, now);
    try testing.expect(waitsForLinkOnly(core, now));
    try expectAwaitedHeld(core);
}

test "Core: the late answer to a view request given up leaves the one sent after it on its way (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingAnUpdate(&recorder, a);
    defer core.destroy();
    const old = try requestId(core, view_method, "\"session:b\"");
    const now = ageView(core, core_mod.view_lost_ms, 5_000);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    // The next change asks again.
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":10}");
    try testing.expectEqual(@as(usize, 4), queuedFor(core, view_method, "session:b"));
    const next = try requestId(core, view_method, "\"session:b\"");

    // The old answer comes: taken, and the new request is still waited for and timed.
    try answer(core, old, try screenOfB(a, 9));
    try testing.expectEqual(@as(?i64, 9), heldRevision(core));
    try testing.expect(viewAsked(core));
    try testing.expectEqual(@as(usize, 1), timedOf(core, .view));
    // The new answer is taken as ever; then nothing is waited for.
    try answer(core, next, try screenOfB(a, 10));
    try testing.expectEqual(@as(?i64, 10), heldRevision(core));
    try testing.expect(!viewAsked(core));
    try testing.expectEqual(@as(usize, 0), timedOf(core, .view));
    try testing.expectEqual(@as(usize, 4), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: a change while a view request was on its way asks nothing more once that request is given up and its late answer comes (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingAnUpdate(&recorder, a);
    defer core.destroy();
    const old = try requestId(core, view_method, "\"session:b\"");
    // A change while it is on its way: its answer would have asked once more.
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":10}");
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    const now = ageView(core, core_mod.view_lost_ms, 5_000);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));

    // The late answer, older than the change known, asks for it once.
    try answer(core, old, try screenOfB(a, 9));
    try testing.expectEqual(@as(?i64, 9), heldRevision(core));
    try testing.expectEqual(@as(usize, 4), queuedFor(core, view_method, "session:b"));
    // Its answer holds the change: nothing more is asked.
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 10));
    try testing.expectEqual(@as(?i64, 10), heldRevision(core));
    try testing.expect(!viewAsked(core));
    try testing.expectEqual(@as(usize, 4), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: the late answer to the view request a session shown from its follow sent is taken (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    // Shown from the view it was followed with (`adopt`), which asks the server's once.
    core.selectSession("session:b");
    try testing.expectEqual(@as(?i64, 7), heldRevision(core));
    const old = (try pendingId(core, .view)) orelse return error.NoViewRequest;

    // That answer is lost: given up without a word, and the followed view stays shown.
    const now = ageView(core, core_mod.view_lost_ms, 5_000);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try testing.expectEqual(@as(?i64, 7), heldRevision(core));
    // It comes after all, newer: taken.
    try answer(core, old, try tabsView(a, "session:b", 9, "window:b1", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"} },
    }, false));
    try testing.expectEqual(@as(?i64, 9), heldRevision(core));
    try testing.expectEqual(@as(usize, 1), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: the late answer to a followed session's view request given up is taken (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    // `session:b` changes: its view is asked again, and that answer is lost.
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":9}");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    const old = try requestId(core, view_method, "\"session:b\"");
    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now));
    try answerList(core, a, &.{ "a", "b" });
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now + after_ms));
    // Given up: read again for the revision it knows of.
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    const next = try requestId(core, view_method, "\"session:b\"");

    // The old answer comes after all: the tabs take it; the new request is still on its way.
    try answer(core, old, try tabsView(a, "session:b", 9, "window:b1", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"} },
    }, true));
    try testing.expectEqual(@as(usize, 1), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(@as(usize, 1), timedOf(core, .follow_view));
    try answer(core, next, try tabsView(a, "session:b", 9, "window:b1", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"} },
    }, true));
    try testing.expectEqual(@as(usize, 0), timedOf(core, .follow_view));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: the answer to a request sent after a view request given up forgets the late answer (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingAnUpdate(&recorder, a);
    defer core.destroy();
    const old = try requestId(core, view_method, "\"session:b\"");
    const now = ageView(core, core_mod.view_lost_ms, 5_000);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":10}");
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 10));
    try testing.expectEqual(@as(usize, 0), lateKept(core));
    // The old answer, newer still (the server read it last), is dropped all the same.
    try answer(core, old, try screenOfB(a, 11));
    try testing.expectEqual(@as(?i64, 10), heldRevision(core));
    try expectAwaitedHeld(core);
}

test "Core: a late answer older than the view held changes nothing (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingAnUpdate(&recorder, a);
    defer core.destroy();
    const old = try requestId(core, view_method, "\"session:b\"");
    const now = ageView(core, core_mod.view_lost_ms, 5_000);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try answer(core, old, try screenOfB(a, 6));
    try testing.expectEqual(@as(?i64, 7), heldRevision(core));
    try testing.expectEqual(@as(usize, 0), lateKept(core));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: the late answer of a link that dropped is not taken (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingAnUpdate(&recorder, a);
    defer core.destroy();
    const old = try requestId(core, view_method, "\"session:b\"");
    const now = ageView(core, core_mod.view_lost_ms, 5_000);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 1), lateKept(core));
    {
        core.lock.lock();
        defer core.lock.unlock();
        core.linkEnded();
    }
    try testing.expectEqual(@as(usize, 0), lateKept(core));
    // Request ids go on from link to link: the old one names nothing now.
    const held = heldRevision(core);
    try answer(core, old, try screenOfB(a, 9));
    try testing.expectEqual(held, heldRevision(core));
    try expectAwaitedHeld(core);
}

test "Core: another session shown forgets the late answer of the one shown before (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingAnUpdate(&recorder, a);
    defer core.destroy();
    const now = ageView(core, core_mod.view_lost_ms, 5_000);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 1), lateKept(core));
    core.selectSession("session:a");
    try testing.expectEqual(@as(usize, 0), lateKept(core));
    try expectAwaitedHeld(core);
}

/// `following`, then a change of `session:b` whose view request's answer is lost: given up,
/// its late answer kept, and the view read again. Returns the id of the request lost.
fn followLost(core: *Core, a: std.mem.Allocator) !u64 {
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":9}");
    const old = try requestId(core, view_method, "\"session:b\"");
    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now));
    try answerList(core, a, &.{ "a", "b" });
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now + after_ms));
    try testing.expectEqual(@as(usize, 1), lateKept(core));
    return old;
}

test "Core: a session followed no more, or shown from its follow, forgets its late answer (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    {
        const core = try following(&recorder, a);
        defer core.destroy();
        _ = try followLost(core, a);
        // Shown: its follow's view is the shown one's now, which asks the server's itself.
        core.selectSession("session:b");
        try testing.expectEqual(@as(usize, 0), lateKept(core));
        try expectAwaitedHeld(core);
    }
    {
        const core = try following(&recorder, a);
        defer core.destroy();
        _ = try followLost(core, a);
        // It leaves the list: followed no more.
        core.receive("{\"type\":\"event\",\"seq\":2,\"payload\":{\"type\":\"session_moved\",\"payload\":{\"session_id\":\"session:a\"}}}");
        try answer(core, (try pendingId(core, .list)) orelse return error.NoListRequest,
            \\{"sessions":[{"session_id":"session:a","label":"a"}]}
        );
        try testing.expectEqual(@as(usize, 0), lateKept(core));
        try expectAwaitedHeld(core);
    }
}

test "Core: the answer to a followed session's view request sent after one given up forgets the late answer (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    const old = try followLost(core, a);
    try answer(core, try requestId(core, view_method, "\"session:b\""), try tabsView(a, "session:b", 9, "window:b1", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"} },
    }, true));
    try testing.expectEqual(@as(usize, 0), lateKept(core));
    // The old answer, newer still, is dropped all the same.
    try answer(core, old, try tabsView(a, "session:b", 11, "window:b1", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"} },
        .{ .window = "window:b2", .blocks = &.{"block:b2"} },
    }, true));
    try testing.expectEqual(@as(usize, 1), (try tabsOf(&recorder, a, "session:b")).len);
    try expectAwaitedHeld(core);
}

test "Core: of two view requests given up in a row only the later one's late answer is taken (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try showingAnUpdate(&recorder, a);
    defer core.destroy();
    const first = try requestId(core, view_method, "\"session:b\"");
    var now = ageView(core, core_mod.view_lost_ms, 5_000);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":10}");
    const second = try requestId(core, view_method, "\"session:b\"");
    now = ageView(core, core_mod.view_lost_ms, 5_000);
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 1), lateKept(core));
    // The first one's answer is dropped; the second one's is taken.
    try answer(core, first, try screenOfB(a, 9));
    try testing.expectEqual(@as(?i64, 7), heldRevision(core));
    try answer(core, second, try screenOfB(a, 10));
    try testing.expectEqual(@as(?i64, 10), heldRevision(core));
    try testing.expectEqual(@as(usize, 0), lateKept(core));
    try expectAwaitedHeld(core);
}

// ------------------------------- an attach and a followed view lost together (#602, #613)
//
// `attachUnanswered` answers the view `session:b` is followed with, so that the #602 tests time the attach alone.
// A server that loses answers may lose that one too: then both are given up, and what the user sees is #602's.

/// `attachUnanswered` as it was before #613: `session:b`'s attach and the view it is followed with are both left
/// without their answers, and the server answered a request sent after them.
fn attachAndFollowUnanswered(recorder: *Recorder, a: std.mem.Allocator) !*Core {
    const core = try bootstrapped(recorder);
    errdefer core.destroy();
    try answerAttach(core, try tabsView(a, "session:a", 1, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{"block:a1"}, .focused = "block:a1" }}, false));
    const follow = try requestId(core, view_method, "\"session:b\"");
    const attach = try requestId(core, attach_method, "\"session:b\"");
    const later = try requestId(core, protocol.methods.serverVersion, "");
    try testing.expect(follow < attach and attach < later);
    try answer(core, later, "{\"rex_version\":\"1.0.1\",\"api_revision\":31}");
    try testing.expectEqual(@as(usize, 1), timedOf(core, .follow_view));
    try testing.expectEqual(@as(usize, 1), timedOf(core, .attach));
    return core;
}

test "Core: a shown session whose attach and followed view are both lost is told once, stays selected, and is asked again when selected again (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachAndFollowUnanswered(&recorder, a);
    defer core.destroy();
    const old = try requestId(core, attach_method, "\"session:b\"");
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);

    // At their time both are given up in one turn: told once, as #602 tells a lost attach. The session stays
    // selected without its screen, and nothing is timed any more.
    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try testing.expectEqualStrings("no_answer", recorder.errors.items[0]);
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try testing.expect(!attachedTo(core, "session:b"));
    try testing.expect(!try knowsTabs(&recorder, a, "session:b"));
    // Only the follow's late answer is kept: nothing was said of it. The attach's was told.
    try testing.expectEqual(@as(usize, 1), lateKept(core));
    talkedAt(core, now);
    try testing.expect(waitsForLinkOnly(core, now));

    // Selected again: asked again. The lost attach answer, should it come now, is dropped; the new one is taken.
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, attach_method, "session:b"));
    try answer(core, old, try std.fmt.allocPrint(a, "{{\"client_id\":\"client:me\",\"view\":{s}}}", .{try screenOfB(a, 8)}));
    try testing.expect(!attachedTo(core, "session:b"));
    try answerAttach(core, try screenOfB(a, 9));
    try testing.expect(attachedTo(core, "session:b"));
    try testing.expect(holdsView(core));
    // The session shown from its own attach is followed no more: its late answer is forgotten.
    try testing.expectEqual(@as(usize, 0), lateKept(core));
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:b")).len);
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try expectAwaitedHeld(core);
}

test "Core: the late answer to a followed view of a shown session whose attach was given up does not make it attached (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    // `session:b` is followed with a view (revision 7), its attach on its way; a change asks for its view again.
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    try answerAttach(core, try tabsView(a, "session:a", 1, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{"block:a1"}, .focused = "block:a1" }}, false));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try screenOfB(a, 7));
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":9}");
    const followed = try requestId(core, view_method, "\"session:b\"");
    core.selectSession("session:b");
    try testing.expect(!holdsView(core));

    // Both the attach and that view request are lost: the attach is given up as refused and told; the view request
    // keeps its late answer (a view is held) and is read again.
    const now = ds.nowMs(core.io) + lost_ms;
    try testing.expectEqual(core_mod.Watch.sent, watchAt(core, now));
    try answerList(core, a, &.{ "a", "b" });
    try testing.expectEqual(core_mod.Watch.deliver, watchAt(core, now + after_ms));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try testing.expectEqualStrings("no_answer", recorder.errors.items[0]);
    try testing.expect(!attachedTo(core, "session:b"));
    try testing.expectEqual(@as(usize, 1), lateKept(core));
    const again = try requestId(core, view_method, "\"session:b\"");
    try testing.expect(again != followed);

    // The late answer comes, then the new one: the follow takes them, and the session is still not attached, holds no
    // view of its own, and is told nothing more.
    try answer(core, followed, try screenOfB(a, 9));
    try answer(core, again, try screenOfB(a, 9));
    try testing.expect(!attachedTo(core, "session:b"));
    try testing.expect(!holdsView(core));
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    // Selected again: the attach is asked again.
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, attach_method, "session:b"));
    try expectAwaitedHeld(core);
}

test "Core: a session that left the list without a destroy event is no longer followed" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    const held = counts(core);
    try testing.expectEqual(@as(usize, 1), held.follows);
    try testing.expectEqual(@as(usize, 3), held.leads);

    // The destroy event was lost (a link that dropped, an event too large): only the
    // list says so.
    core.receive("{\"type\":\"event\",\"seq\":2,\"payload\":{\"type\":\"session_moved\",\"payload\":{\"session_id\":\"session:a\"}}}");
    try answer(core, (try pendingId(core, .list)) orelse return error.NoListRequest,
        \\{"sessions":[{"session_id":"session:a","label":"a"}]}
    );
    const left = counts(core);
    try testing.expectEqual(@as(usize, 0), left.follows);
    try testing.expectEqual(@as(usize, 0), left.leads);
    try testing.expectEqual(@as(usize, 1), model.items(try recorder.lastValue(a, "sessions")).len);
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    // Nothing more is asked about it, whatever still arrives for it.
    const before = sent(core);
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":9}");
    try blockEvent(core, "session:b", "block:b3", "process_changed", "{\"generation\":2}");
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

/// An `event_dropped` for an event of `session:b`.
fn droppedEvent(core: *Core, event_type: []const u8, rest: []const u8) !void {
    try receiveFmt(core,
        \\{{"type":"event","seq":60,"payload":{{"type":"event_dropped","payload":{{"event_type":"{s}",
        \\"session_id":"session:b","size":70000{s}}}}}}}
    , .{ event_type, rest });
}

test "Core: a dropped event of a followed session reads its view again, and its lead block when it names one" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:b"));

    // The event that was too large to send would have changed the view.
    try droppedEvent(core, "session_view_changed", "");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 0), queuedFor(core, view_method, "session:a"));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try viewOfB(a, 7));

    // A dropped block event of a lead block: that terminal is asked about again.
    for ([_][]const u8{ "block:b1", "block:b3", "block:b4" }) |block| {
        for ([_][]const u8{ process_method, protocol.methods.terminalProgramStatus, protocol.methods.terminalTitle }) |method| {
            try answer(core, try requestId(core, method, try std.fmt.allocPrint(a, "\"{s}\"", .{block})), "{}");
        }
    }
    try testing.expectEqual(@as(usize, 1), queuedFor(core, process_method, "block:b3"));
    try droppedEvent(core, "block_event", ",\"block_id\":\"block:b3\",\"creator_name\":\"com.superlogical.terminal\",\"block_event_name\":\"process_changed\"");
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 2), queuedFor(core, process_method, "block:b3"));
    try testing.expectEqual(@as(usize, 2), queuedFor(core, protocol.methods.terminalProgramStatus, "block:b3"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, process_method, "block:b1"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a burst of events of a followed session costs at most two requests of each kind" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    const status_method = protocol.methods.terminalProgramStatus;
    const title_method = protocol.methods.terminalTitle;
    const methods = [_][]const u8{ process_method, status_method, title_method };
    const b3 = "\"block:b3\"";
    // The first answers about the lead terminals are in.
    for ([_][]const u8{ "block:b1", "block:b3", "block:b4" }) |block| {
        for (methods) |method| try answer(core, try requestId(core, method, try std.fmt.allocPrint(a, "\"{s}\"", .{block})), "{}");
    }
    const burst = 200;
    const start = sent(core);
    const published = recorder.states.items.len;

    // A terminal that starts and ends programs faster than the server answers, a view
    // that changes as fast, and events too large to send.
    for (0..burst) |i| {
        try blockEvent(core, "session:b", "block:b3", "process_changed", "{\"generation\":2}");
        try blockEvent(core, "session:b", "block:b3", "program_status_changed", "{\"id\":\"x\"}");
        try sessionEvent(core, "session:b", "session_view_changed", try std.fmt.allocPrint(a, "{{\"revision\":{d}}}", .{8 + i}));
        try droppedEvent(core, "block_event", ",\"block_id\":\"block:b3\",\"creator_name\":\"com.superlogical.terminal\",\"block_event_name\":\"title_changed\"");
    }
    // One request of each kind is out, whatever the number of events; no state yet.
    try testing.expectEqual(start + 4, sent(core));
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    for (methods) |method| try testing.expectEqual(@as(usize, 2), queuedFor(core, method, "block:b3"));
    try testing.expectEqual(published, recorder.states.items.len);

    // Each answer is followed by one more request, for what came meanwhile.
    try answer(core, try requestId(core, view_method, "\"session:b\""), try viewOfB(a, 100));
    for (methods) |method| try answer(core, try requestId(core, method, b3), "{}");
    try testing.expectEqual(start + 8, sent(core));
    try testing.expectEqual(@as(usize, 3), queuedFor(core, view_method, "session:b"));
    for (methods) |method| try testing.expectEqual(@as(usize, 3), queuedFor(core, method, "block:b3"));

    // And those answers by none.
    try answer(core, try requestId(core, view_method, "\"session:b\""), try viewOfB(a, 8 + burst));
    for (methods) |method| try answer(core, try requestId(core, method, b3), "{}");
    try testing.expectEqual(start + 8, sent(core));
    // 800 events, 8 requests, and the state was published for the views only.
    try testing.expect(recorder.states.items.len <= published + 2);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a view change of a followed session that the view held already has asks nothing" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    // The view of `session:b` held is revision 7.
    const core = try following(&recorder, a);
    defer core.destroy();
    const before = sent(core);

    // Events can arrive out of revision order, and after the view that holds them.
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":7}");
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":5}");
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:b"));
    // A newer one is read.
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":8}");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(before + 1, sent(core));
}

test "Core: back to the session shown before, the session left keeps the view its panes had" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();

    // a -> b: shown from the view it was followed with, which the server's view confirms;
    // then `b` gets a fourth tab while it is shown.
    core.selectSession("session:b");
    const three = try tabsView(a, "session:b", 7, "window:b2", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"} },
        .{ .window = "window:b2", .blocks = &.{ "block:b2", "block:b3" }, .focused = "block:b3" },
        .{ .window = "window:b3", .blocks = &.{"block:b4"} },
    }, false);
    try answer(core, (try pendingId(core, .view)) orelse return error.NoViewRequest, three);
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":9}");
    try answer(core, (try pendingId(core, .view)) orelse return error.NoViewRequest, try tabsView(a, "session:b", 9, "window:b5", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"} },
        .{ .window = "window:b2", .blocks = &.{ "block:b2", "block:b3" }, .focused = "block:b3" },
        .{ .window = "window:b3", .blocks = &.{"block:b4"} },
        .{ .window = "window:b5", .blocks = &.{"block:b5"} },
    }, false));
    try testing.expectEqual(@as(usize, 4), (try tabsOf(&recorder, a, "session:b")).len);
    const views = queuedFor(core, view_method, "session:b");

    // b -> a: `b` shows its four tabs at once, from the view its panes had, and costs no
    // request.
    core.selectSession("session:a");
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    const tabs = try tabsOf(&recorder, a, "session:b");
    try testing.expectEqual(@as(usize, 4), tabs.len);
    try testing.expectEqual(true, model.boolean(model.get(tabs[3], "active")).?);
    try testing.expectEqual(views, queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    try testing.expectEqual(@as(usize, 1), (try tabsOf(&recorder, a, "session:a")).len);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a saved session that is gone at the bootstrap gives way to the first listed session" {
    // Measured: a bootstrap that names a session which no longer exists succeeds, with
    // `attached_sessions` empty or absent and `selected_session` null. The neighbour rule
    // needs the place the session had in the list, which this connection never saw, so
    // the core takes the first listed session, as it does with nothing saved.
    for ([_][]const u8{ "\"attached_sessions\":[],", "" }) |attached| {
        var recorder: Recorder = .{};
        defer recorder.deinit();
        var arena: std.heap.ArenaAllocator = .init(testing.allocator);
        defer arena.deinit();
        const a = arena.allocator();
        const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
        defer core.destroy();

        core.selectSession("session:gone");
        try testing.expect((try bootstrapKindLocked(core)) == .sessions);
        const id = registerBootstrap(core);
        try receiveFmt(core,
            \\{{"type":"response","id":"{d}","payload":{{"attach_all":{{"sessions":[
            \\{{"session_id":"session:a","label":"a"}},{{"session_id":"session:b","label":"b"}}]}},
            \\{s}"selected_session":null,"data_tickets":[]}}}}
        , .{ id, attached });

        try testing.expectEqualStrings("connected", try recorder.lastStatus(a));
        try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
        try testing.expectEqual(@as(usize, 2), queued(core, "session.attach"));
        try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:a"));
        try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
        // The other listed session is attached too, and followed.
        try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:b"));
        try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:b"));

        // The next list answer attaches nothing more.
        core.receive("{\"type\":\"event\",\"seq\":2,\"payload\":{\"type\":\"session_moved\",\"payload\":{\"session_id\":\"session:b\"}}}");
        try answer(core, (try pendingId(core, .list)) orelse return error.NoListRequest,
            \\{"sessions":[{"session_id":"session:a","label":"a"},{"session_id":"session:b","label":"b"}]}
        );
        try testing.expectEqual(@as(usize, 2), queued(core, "session.attach"));
        try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
        try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    }
}

// ------------------------------------------------------------------ the fence
//
// With `{"op":"fence","prefix":P}` a session exists for the core only when its label
// starts with P or the core created it. In these tests P is `mine-`: `session:m1` is
// labelled `mine-m1`, and a session without the prefix is labelled as it is named.

/// Queued requests whose text holds `needle` (an id in quotes).
fn naming(core: *Core, needle: []const u8) usize {
    core.lock.lock();
    defer core.lock.unlock();
    var n: usize = 0;
    for (core.outbox.items) |text| {
        if (std.mem.find(u8, text, needle) != null) n += 1;
    }
    return n;
}

fn sessionIds(recorder: *Recorder, a: std.mem.Allocator) ![]const u8 {
    var out: std.ArrayList(u8) = .empty;
    for (model.items(try recorder.lastValue(a, "sessions"))) |s| {
        if (out.items.len > 0) try out.append(a, ' ');
        try out.appendSlice(a, field(s, "id"));
    }
    return out.items;
}

/// The bootstrap request the core would send now.
fn bootstrapText(core: *Core) ![]u8 {
    core.lock.lock();
    defer core.lock.unlock();
    const wanted = try core.bootstrapWanted(testing.allocator);
    defer wanted.deinit(testing.allocator);
    return protocol.bootstrap(testing.allocator, wanted);
}

/// Which kind of bootstrap the core would send now. Takes the lock.
fn bootstrapKind(core: *Core) !std.meta.Tag(protocol.Attach) {
    core.lock.lock();
    defer core.lock.unlock();
    return bootstrapKindLocked(core);
}

fn bootstrapKindLocked(core: *Core) !std.meta.Tag(protocol.Attach) {
    const wanted = try core.bootstrapWanted(testing.allocator);
    defer wanted.deinit(testing.allocator);
    return wanted;
}

const fence_prefix = "mine-";

/// A `sessions` array: `session:<name>` for each name, labelled `mine-<name>` when the
/// name starts with `m`, else `<name>`.
fn labelled(a: std.mem.Allocator, names: []const []const u8) ![]const u8 {
    var list: std.ArrayList(u8) = .empty;
    for (names, 0..) |name, i| {
        if (i > 0) try list.append(a, ',');
        try list.print(a, "{{\"session_id\":\"session:{s}\",\"label\":\"{s}{s}\"}}", .{ name, if (name[0] == 'm') fence_prefix else "", name });
    }
    return list.items;
}

/// A core fenced to `mine-` before it connects, that took a bootstrap answer listing
/// `names` (see `labelled`) with nothing attached. `selected`: named before the connect.
fn fencedList(recorder: *Recorder, a: std.mem.Allocator, selected: ?[]const u8, names: []const []const u8) !*Core {
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    errdefer core.destroy();
    core.command("{\"op\":\"fence\",\"prefix\":\"" ++ fence_prefix ++ "\"}");
    if (selected) |s| core.selectSession(s);
    try answerFencedBootstrap(core, a, names);
    return core;
}

fn answerFencedBootstrap(core: *Core, a: std.mem.Allocator, names: []const []const u8) !void {
    const id = registerBootstrap(core);
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"attach_all\":{{\"sessions\":[{s}]}},\"attached_sessions\":[],\"selected_session\":null,\"data_tickets\":[]}}}}", .{ id, try labelled(a, names) });
}

/// Answer the newest `session.list` request with `names`.
fn answerList(core: *Core, a: std.mem.Allocator, names: []const []const u8) !void {
    try answer(core, try requestId(core, "session.list", "\"id\""), try std.fmt.allocPrint(a, "{{\"sessions\":[{s}]}}", .{try labelled(a, names)}));
}

/// Answer the newest `session.attach` of the session `view` is of with `view`.
fn answerAttach(core: *Core, view: []const u8) !void {
    const start = (std.mem.find(u8, view, "\"session_id\":\"") orelse return error.NoSessionInView) + 14;
    const end = std.mem.findScalarPos(u8, view, start, '"') orelse return error.NoSessionInView;
    const id = try requestId(core, "session.attach", view[start - 1 .. end + 1]);
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"client_id\":\"client:me\",\"view\":{s}}}}}", .{ id, view });
}

/// Whether the core holds an answered attachment of `session` on this connection.
fn attachedTo(core: *Core, session: []const u8) bool {
    core.lock.lock();
    defer core.lock.unlock();
    const state = core.attached.get(session) orelse return false;
    return state == .attached;
}

/// The sessions the core holds an answered attachment of.
fn attachedCount(core: *Core) usize {
    core.lock.lock();
    defer core.lock.unlock();
    var n: usize = 0;
    var it = core.attached.valueIterator();
    while (it.next()) |state| {
        if (state.* == .attached) n += 1;
    }
    return n;
}

/// The sessions the core is attached to or has asked to attach.
fn attachments(core: *Core) usize {
    core.lock.lock();
    defer core.lock.unlock();
    return core.attached.count();
}

test "fence: the first listed session lacks the prefix, so the pick takes the second; the state leaves the others out" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try fencedList(&recorder, a, null, &.{ "x1", "m1", "x2", "m2" });
    defer core.destroy();

    // The two that exist for this core are attached, and only they.
    try testing.expectEqual(@as(usize, 2), queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:m1"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:m2"));
    try testing.expectEqualStrings("session:m1", try recorder.lastString(a, "session"));
    // Neither of the others is in the state, or followed, or named in any request.
    try testing.expectEqualStrings("session:m1 session:m2", try sessionIds(&recorder, a));
    try testing.expectEqual(@as(usize, 1), counts(core).follows);
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:m2"));
    try testing.expectEqual(@as(usize, 0), naming(core, "\"session:x1\""));
    try testing.expectEqual(@as(usize, 0), naming(core, "\"session:x2\""));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "fence: the neighbour of a destroyed session skips sessions without the prefix in both directions, and is none when no other is left" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    // Server order: m1 x1 m2 x2 m3.
    const core = try fencedList(&recorder, a, null, &.{ "m1", "x1", "m2", "x2", "m3" });
    defer core.destroy();
    try testing.expectEqualStrings("session:m1", try recorder.lastString(a, "session"));

    // Forwards: after `m2` comes `x2`; the next that exists is `m3`.
    core.selectSession("session:m2");
    try sessionEvent(core, "session:m2", "session_destroyed", "{\"session_id\":\"session:m2\"}");
    try testing.expectEqualStrings("session:m3", try recorder.lastString(a, "session"));
    // Each of the three was asked for once, when the list came: no attach now.
    try testing.expectEqual(@as(usize, 3), queued(core, "session.attach"));
    // Backwards: `m3` is the last; before it come `x2` and `x1`, then `m1`.
    try sessionEvent(core, "session:m3", "session_destroyed", "{\"session_id\":\"session:m3\"}");
    try testing.expectEqualStrings("session:m1", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 3), queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    // No other is left: none.
    const attaches = queued(core, "session.attach");
    try sessionEvent(core, "session:m1", "session_destroyed", "{\"session_id\":\"session:m1\"}");
    try testing.expect(try recorder.lastValue(a, "session") == .null);
    try testing.expectEqual(attaches, queued(core, "session.attach"));
    // The list answer still names the two others: nothing is picked from it.
    try answerList(core, a, &.{ "x1", "x2" });
    try testing.expectEqual(attaches, queued(core, "session.attach"));
    try testing.expectEqualStrings("", try sessionIds(&recorder, a));
    try testing.expectEqual(@as(usize, 0), naming(core, "\"session:x1\""));
    try testing.expectEqual(@as(usize, 0), naming(core, "\"session:x2\""));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "fence: with a fence the bootstrap asks for attach none, also with a selection" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();
    const pick = "{\"event_scope\":\"all\",\"data_tickets\":";
    const none = "{\"event_scope\":\"all\",\"attach_session_ids\":[],\"data_tickets\":";
    const named = "{\"event_scope\":\"all\",\"attach_session_ids\":[\"session:m1\"],";
    const Step = struct { do: []const u8, select: bool = false, want: []const u8 };
    const steps = [_]Step{
        // No fence: the server picks, or the selection is named, as before.
        .{ .do = "", .want = pick },
        .{ .do = "{\"op\":\"fence\",\"prefix\":\"\"}", .want = pick },
        .{ .do = "{\"op\":\"fence\"}", .want = pick },
        // A fence: no label is known at the bootstrap, so none is attached by it.
        .{ .do = "{\"op\":\"fence\",\"prefix\":\"mine-\"}", .want = none },
        .{ .do = "", .select = true, .want = none },
        // Lifted with the selection kept: it is named again.
        .{ .do = "{\"op\":\"fence\",\"prefix\":\"\"}", .want = named },
        .{ .do = "{\"op\":\"fence\",\"prefix\":\"mine-\"}", .want = none },
    };
    for (steps) |step| {
        if (step.do.len > 0) core.command(step.do);
        if (step.select) core.selectSession("session:m1");
        const text = try bootstrapText(core);
        defer testing.allocator.free(text);
        if (!std.mem.startsWith(u8, text, step.want)) {
            std.debug.print("after `{s}` the bootstrap is\n  {s}\nwanted\n  {s}\n", .{ step.do, text, step.want });
            return error.TestExpectedEqual;
        }
    }
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "fence: the selection is attached after the list when it has the prefix, and replaced by a pick when it has not" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    {
        var recorder: Recorder = .{};
        defer recorder.deinit();
        const core = try fencedList(&recorder, a, "session:m2", &.{ "x1", "m1", "m2" });
        defer core.destroy();
        try testing.expectEqual(@as(usize, 2), queued(core, "session.attach"));
        try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:m2"));
        try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:m1"));
        try testing.expectEqualStrings("session:m2", try recorder.lastString(a, "session"));
        try testing.expectEqualStrings("session:m1 session:m2", try sessionIds(&recorder, a));
        try testing.expectEqual(@as(usize, 0), naming(core, "\"session:x1\""));
        try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    }
    // The saved session is one of the others, or is gone: the first that exists.
    for ([_][]const u8{ "session:x1", "session:gone" }) |saved| {
        var recorder: Recorder = .{};
        defer recorder.deinit();
        const core = try fencedList(&recorder, a, saved, &.{ "x1", "m1", "m2" });
        defer core.destroy();
        try testing.expectEqual(@as(usize, 2), queued(core, "session.attach"));
        try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:m1"));
        try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:m2"));
        try testing.expectEqualStrings("session:m1", try recorder.lastString(a, "session"));
        try testing.expectEqual(@as(usize, 0), naming(core, "\"session:x1\""));
        try testing.expectEqual(@as(usize, 0), naming(core, "\"session:gone\""));
        try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    }
}

test "fence: a session the bootstrap answer reports attached is detached before it has a pane, unless it exists for the core" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    var buf: [1024]u8 = undefined;
    // `session:a` with the terminal `block:t`.
    const view = try sizeView(&buf, 1, null);

    for ([_][]const u8{ "selected_session", "attached" }) |how| {
        for ([_][]const u8{ "a", fence_prefix ++ "a" }) |label| {
            var recorder: Recorder = .{};
            defer recorder.deinit();
            const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
            defer core.destroy();
            core.command("{\"op\":\"fence\",\"prefix\":\"" ++ fence_prefix ++ "\"}");
            const entry = try std.fmt.allocPrint(a, "{{\"session\":{{\"session_id\":\"session:a\",\"label\":\"{s}\"}},\"view\":{s}}}", .{ label, view });
            const selected = std.mem.eql(u8, how, "selected_session");
            const id = registerBootstrap(core);
            try receiveFmt(core,
                \\{{"type":"response","id":"{d}","payload":{{"attach_all":{{"sessions":[
                \\{{"session_id":"session:a","label":"{s}"}},{{"session_id":"session:m1","label":"mine-m1"}}]}},
                \\"attached_sessions":[{s}],"selected_session":{s},"data_tickets":[]}}}}
            , .{ id, label, if (selected) "" else entry, if (selected) entry else "null" });

            if (std.mem.startsWith(u8, label, fence_prefix)) {
                // One of this core's: kept, with its pane.
                try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
                try testing.expectEqual(@as(usize, 1), counts(core).panes);
                try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
            } else {
                try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.detach", "session:a"));
                try testing.expectEqual(@as(usize, 1), naming(core, "\"session:a\""));
                try testing.expectEqual(@as(usize, 0), counts(core).panes);
                try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.dataConnect));
                try testing.expectEqualStrings("session:m1", try sessionIds(&recorder, a));
                try testing.expectEqualStrings("session:m1", try recorder.lastString(a, "session"));
                try expectRequest(core, "session.attach", "{\"session_id\":\"session:m1\"}");
            }
            try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
        }
    }
}

test "fence: a session made later by someone else, without the prefix, is never listed, attached or followed, and its events cause no request" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try fencedList(&recorder, a, null, &.{"m1"});
    defer core.destroy();
    try testing.expectEqualStrings("session:m1", try recorder.lastString(a, "session"));
    const before = sent(core);
    const states = recorder.states.items.len;

    // The owner makes a session while the app runs, and works in it.
    core.receive("{\"type\":\"event\",\"seq\":70,\"payload\":{\"type\":\"session_created\",\"payload\":{\"session\":{\"session_id\":\"session:x9\",\"label\":\"brave-shoal\"}}}}");
    try sessionEvent(core, "session:x9", "session_view_changed", "{\"revision\":9}");
    try blockEvent(core, "session:x9", "block:x1", "process_changed", "{\"generation\":2}");
    try blockEvent(core, "session:x9", "block:x1", "title_changed", "{\"title\":\"secret\"}");
    try sessionEvent(core, "session:x9", "session_label_changed", "{\"label\":\"renamed\"}");
    try sessionEvent(core, "session:x9", "window_label_changed", "{\"window_id\":\"window:x1\",\"label\":\"w\"}");
    try sessionEvent(core, "session:x9", "block_owner_changed", "{\"block_id\":\"block:x1\",\"owner\":\"client:other\",\"reason\":\"take\"}");
    try receiveFmt(core, "{{\"type\":\"event\",\"seq\":61,\"payload\":{{\"type\":\"event_dropped\",\"payload\":{{\"event_type\":\"block_event\",\"session_id\":\"session:x9\",\"size\":70000}}}}}}", .{});
    core.receive("{\"type\":\"event\",\"seq\":62,\"payload\":{\"type\":\"session_moved\",\"payload\":{\"session_id\":\"session:x9\"}}}");
    try testing.expectEqual(before, sent(core));

    // Nothing the user does through the core reaches it.
    core.selectSession("session:x9");
    const intents = [_][]const u8{
        "{\"op\":\"closeSession\",\"session\":\"session:x9\"}",
        "{\"op\":\"closeWindow\",\"session\":\"session:x9\",\"window\":\"window:x1\"}",
        "{\"op\":\"renameSession\",\"session\":\"session:x9\",\"label\":\"mine-now\"}",
        "{\"op\":\"renameWindow\",\"session\":\"session:x9\",\"window\":\"window:x1\",\"label\":\"mine\"}",
        "{\"op\":\"newWindow\",\"session\":\"session:x9\"}",
        "{\"op\":\"selectWindow\",\"session\":\"session:x9\",\"window\":\"window:x1\"}",
    };
    for (intents) |text| core.command(text);
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(@as(usize, 0), naming(core, "\"session:x9\""));
    // Nothing changed for the user either: the selection, the state, no error.
    try testing.expectEqual(states, recorder.states.items.len);
    try testing.expectEqualStrings("session:m1", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);

    // The session shown is closed: the newer session is no neighbour and no pick.
    core.receive("{\"type\":\"event\",\"seq\":63,\"payload\":{\"type\":\"session_destroyed\",\"payload\":{\"session_id\":\"session:m1\"}}}");
    try answerList(core, a, &.{"x9"});
    try testing.expect(try recorder.lastValue(a, "session") == .null);
    try testing.expectEqualStrings("", try sessionIds(&recorder, a));
    try testing.expectEqual(@as(usize, 1), queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 0), naming(core, "\"session:x9\""));
    // Its destruction is nothing to this core either.
    const quiet = sent(core);
    core.receive("{\"type\":\"event\",\"seq\":64,\"payload\":{\"type\":\"session_destroyed\",\"payload\":{\"session_id\":\"session:x9\"}}}");
    try testing.expectEqual(quiet, sent(core));
    // The same intent on one of this core's sessions is sent.
    core.receive("{\"type\":\"event\",\"seq\":71,\"payload\":{\"type\":\"session_created\",\"payload\":{\"session\":{\"session_id\":\"session:m2\",\"label\":\"mine-m2\"}}}}");
    try answerList(core, a, &.{ "x9", "m2" });
    core.command("{\"op\":\"renameWindow\",\"session\":\"session:m2\",\"window\":\"window:1\",\"label\":\"w\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, "session.set_window_label"));
    try testing.expectEqual(@as(usize, 0), naming(core, "\"session:x9\""));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "without a fence command, create and reattach need no creation history" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();
    try answer(core, registerBootstrap(core), "{\"attach_all\":{\"sessions\":[]}}");

    core.command("{\"op\":\"newSession\"}");
    try answer(core, (try pendingId(core, .create_session)) orelse return error.NoCreateRequest, "{\"session_id\":\"session:a\"}");
    try expectRequest(core, "session.attach", "{\"session_id\":\"session:a\"}");
    {
        core.lock.lock();
        defer core.lock.unlock();
        try testing.expect(core.made.capacity() == 0);
        core.linkEnded();
        const wanted = try core.bootstrapWanted(testing.allocator);
        defer wanted.deinit(testing.allocator);
        try testing.expect(wanted == .sessions);
        try testing.expectEqualStrings("session:a", wanted.sessions[0]);
    }
    try bootstrapAgain(core, null);
    try testing.expectEqualStrings("session:a", core.selected.?);
}

test "fence: reattach recognizes sessions created before setting the prefix and while it was lifted" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();
    core.command("{\"op\":\"fence\",\"prefix\":\"\"}"); // Debug app with no configured prefix.
    try answerFencedBootstrap(core, a, &.{ "m1", "m2", "x1" });
    core.command("{\"op\":\"newSession\"}");
    try answer(core, (try pendingId(core, .create_session)) orelse return error.NoCreateRequest, "{\"session_id\":\"session:new\"}");

    core.command("{\"op\":\"fence\",\"prefix\":\"mine-\"}");
    try answerList(core, a, &.{ "m1", "m2", "x1", "new" });
    try testing.expectEqualStrings("session:m1 session:m2 session:new", try sessionIds(&recorder, a));

    // Create while the fence is lifted, then replace it and drop the link. 'm1'
    // matches the new prefix and comes first, so a fresh pick cannot pass for reattach.
    core.command("{\"op\":\"fence\"}");
    try answerList(core, a, &.{ "m1", "m2", "x1", "new" });
    try testing.expectEqualStrings("session:m1 session:m2 session:x1 session:new", try sessionIds(&recorder, a));
    core.command("{\"op\":\"newSession\"}");
    try answer(core, (try pendingId(core, .create_session)) orelse return error.NoCreateRequest, "{\"session_id\":\"session:later\"}");
    core.command("{\"op\":\"fence\",\"prefix\":\"mine-m1\"}"); // m2 matched the old prefix but not this one.
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    try answerFencedBootstrap(core, a, &.{ "m1", "m2", "x1", "new", "later" });
    try testing.expectEqualStrings("session:m1 session:new session:later", try sessionIds(&recorder, a));
    // The session shown before is shown again, and every one that exists is attached.
    try testing.expectEqualStrings("session:later", try recorder.lastString(a, "session"));
    for ([_][]const u8{ "session:later", "session:m1", "session:new" }) |session| try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", session));
    try testing.expectEqual(@as(usize, 0), naming(core, "\"session:m2\""));
    try testing.expectEqual(@as(usize, 0), naming(core, "\"session:x1\""));
}

test "fence: a session this core created is kept although its label lacks the prefix" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try fencedList(&recorder, a, null, &.{ "m1", "x1" });
    defer core.destroy();

    // The `+` of the sidebar: the server names the new session itself.
    core.command("{\"op\":\"newSession\"}");
    core.receive("{\"type\":\"event\",\"seq\":70,\"payload\":{\"type\":\"session_created\",\"payload\":{\"session\":{\"session_id\":\"session:new\",\"label\":\"quiet-meadow\"}}}}");
    try answer(core, (try pendingId(core, .create_session)) orelse return error.NoCreateRequest, "{\"session_id\":\"session:new\",\"initial_windows\":[]}");
    try expectRequest(core, "session.attach", "{\"session_id\":\"session:new\"}");
    try testing.expectEqualStrings("session:new", try recorder.lastString(a, "session"));
    // It is in the list, with its label, and stays there.
    try answer(core, try requestId(core, "session.list", "\"id\""),
        \\{"sessions":[{"session_id":"session:m1","label":"mine-m1"},{"session_id":"session:x1","label":"x1"},{"session_id":"session:new","label":"quiet-meadow"}]}
    );
    try testing.expectEqualStrings("session:m1 session:new", try sessionIds(&recorder, a));
    try testing.expectEqualStrings("session:new", try recorder.lastString(a, "session"));
    // The session shown before stays attached; a new label of its own detaches nothing.
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    try sessionEvent(core, "session:new", "session_label_changed", "{\"label\":\"calm-river\"}");
    try testing.expectEqualStrings("session:new", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    // Its intents are sent; the other session without the prefix stays out.
    core.command("{\"op\":\"closeSession\",\"session\":\"session:new\"}");
    try expectRequest(core, "session.destroy", "{\"session_id\":\"session:new\"}");
    try testing.expectEqual(@as(usize, 0), naming(core, "\"session:x1\""));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "fence: the selected session is renamed out of the prefix: it is detached and the core picks as after a destroy; a rename into it brings a session in" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try fencedList(&recorder, a, "session:m2", &.{ "m1", "m2", "x1", "m3" });
    defer core.destroy();
    // `m2` is shown, with the terminal `block:t`; `m1` and `m3` are attached too, and followed.
    var buf: [1024]u8 = undefined;
    try answerAttach(core, try std.mem.replaceOwned(u8, a, try sizeView(&buf, 1, null), "session:a", "session:m2"));
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    try testing.expectEqual(@as(usize, 2), counts(core).follows);
    // The pane's stream requests its initial ticket on another thread. Count it before
    // measuring what the rename sends; otherwise a pre-rename ticket looks like a leak.
    for (0..200) |_| {
        if (queuedFor(core, protocol.methods.dataConnect, "session:m2") != 0) break;
        try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
    } else return error.MissingInitialTicketRequest;
    const about = naming(core, "\"session:m2\"");

    // Someone renames it. One more request names it, the detach; then it does not exist.
    try sessionEvent(core, "session:m2", "session_label_changed", "{\"label\":\"taken-over\"}");
    try testing.expectEqual(about + 1, naming(core, "\"session:m2\""));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.detach", "session:m2"));
    try testing.expectEqual(@as(usize, 0), counts(core).panes);
    // The next in order is `x1`, which does not exist: `m3`.
    try testing.expectEqualStrings("session:m3", try recorder.lastString(a, "session"));
    try testing.expectEqualStrings("session:m1 session:m3", try sessionIds(&recorder, a));
    try expectRequest(core, "session.attach", "{\"session_id\":\"session:m3\"}");
    const quiet = sent(core);
    try sessionEvent(core, "session:m2", "session_view_changed", "{\"revision\":40}");
    core.selectSession("session:m2");
    try testing.expectEqual(quiet, sent(core));

    // A followed session renamed out of the prefix is forgotten too, by the event: it is
    // detached, which is all it costs...
    try sessionEvent(core, "session:m1", "session_label_changed", "{\"label\":\"gone-away\"}");
    try testing.expectEqualStrings("session:m3", try sessionIds(&recorder, a));
    try testing.expectEqual(quiet + 1, sent(core));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.detach", "session:m1"));
    // ...and a session renamed into the prefix starts to exist: the list is read.
    try sessionEvent(core, "session:x1", "session_label_changed", "{\"label\":\"mine-x1\"}");
    try testing.expectEqual(quiet + 2, sent(core));
    try answer(core, try requestId(core, "session.list", "\"id\""),
        \\{"sessions":[{"session_id":"session:m1","label":"gone-away"},{"session_id":"session:m2","label":"taken-over"},
        \\{"session_id":"session:x1","label":"mine-x1"},{"session_id":"session:m3","label":"mine-m3"}]}
    );
    try testing.expectEqualStrings("session:x1 session:m3", try sessionIds(&recorder, a));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:x1"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:x1"));
    try testing.expectEqualStrings("session:m3", try recorder.lastString(a, "session"));

    // Without the event (lost, or before the list): the list answer decides the same.
    try answerAttach(core, try tabsView(a, "session:m3", 1, null, &.{}, false));
    core.receive("{\"type\":\"event\",\"seq\":80,\"payload\":{\"type\":\"session_moved\",\"payload\":{\"session_id\":\"session:m3\"}}}");
    try answer(core, try requestId(core, "session.list", "\"id\""),
        \\{"sessions":[{"session_id":"session:x1","label":"mine-x1"},{"session_id":"session:m3","label":"theirs"}]}
    );
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.detach", "session:m3"));
    try testing.expectEqualStrings("session:x1", try recorder.lastString(a, "session"));
    try testing.expectEqualStrings("session:x1", try sessionIds(&recorder, a));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "fence: reattach restarts the retained stream once and queues ownership before the first write" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try fencedList(&recorder, a, null, &.{ "m1", "x1" });
    defer core.destroy();
    core.receive("{\"type\":\"welcome\",\"protocol\":\"rex.control.v1\",\"client\":{\"id\":\"" ++ me ++ "\",\"reconnect_token\":\"\"},\"api_revision\":18}");
    var buf: [1024]u8 = undefined;
    const view = try std.mem.replaceOwned(u8, a, try sizeView(&buf, 1, me), "session:a", "session:m1");
    const reattached = try std.mem.replaceOwned(u8, a, try sizeView(&buf, 2, other), "session:a", "session:m1");
    try answerAttach(core, view);
    core.paneSurface(term_block, &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 1), counts(core).panes);

    {
        core.lock.lock();
        defer core.lock.unlock();
        core.linkEnded();
    }
    try answerFencedBootstrap(core, a, &.{ "m1", "x1" });
    // The pane was not thrown away, and the session is attached again, once.
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    try testing.expectEqual(@as(usize, 1), queued(core, "session.attach"));
    try expectRequest(core, "session.attach", "{\"session_id\":\"session:m1\"}");
    try testing.expectEqualStrings("session:m1", try recorder.lastString(a, "session"));

    // Keep the two inputs on this pane while the server's attach answer is held.
    core.command("{\"op\":\"sendText\",\"block\":\"" ++ term_block ++ "\",\"text\":\"first\"}");
    core.key(term_block, 66, 0, 0, 0); // KEYCODE_ENTER
    try sessionEvent(core, "session:m1", "session_view_changed", "{\"revision\":3}");
    try blockEvent(core, "session:m1", term_block, "process_changed", "{\"generation\":2}");
    try testing.expectEqual(@as(usize, 0), queued(core, own_block));
    try testing.expectEqual(@as(usize, 0), queued(core, terminal_write));
    try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.dataConnect));
    try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.terminalProcess));
    try testing.expectEqual(@as(usize, 0), queuedFor(core, view_method, "session:m1"));
    try testing.expectEqual(@as(u32, 0), streamRestarts(core, term_block));

    const attach_id = try requestId(core, "session.attach", "session:m1");
    try answerAttach(core, reattached);
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    try testing.expectEqual(@as(u32, 1), streamRestarts(core, term_block));
    try testing.expectEqual(@as(usize, 1), queued(core, protocol.methods.terminalProcess));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, "session:m1"));
    try testing.expectEqual(@as(usize, 1), queued(core, own_block));
    try testing.expectEqual(@as(usize, 1), queued(core, terminal_write));
    const take_id = try requestId(core, own_block, "\"session_id\":\"session:m1\"");
    const write_id = try requestId(core, terminal_write, "\"session_id\":\"session:m1\"");
    try testing.expect(attach_id < take_id and take_id < write_id);
    try expectRequest(core, own_block, "{\"session_id\":\"session:m1\",\"block_ids\":[\"" ++ term_block ++ "\"],\"mode\":\"take\"}");
    try expectRequest(core, terminal_write, "{\"session_id\":\"session:m1\",\"block_id\":\"" ++ term_block ++ "\",\"args\":{\"data\":\"first\\r\"}}");

    try answerTake(core, me);
    try answer(core, write_id, "{\"bytes_written\":6}");
    // Duplicate response: the pending request is gone.
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"view\":{s}}}}}", .{ attach_id, reattached });
    try testing.expectEqual(@as(usize, 1), queued(core, terminal_write));
    try testing.expectEqual(@as(u32, 1), streamRestarts(core, term_block));
    try testing.expectEqual(@as(usize, 0), naming(core, "\"session:x1\""));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

fn streamRestarts(core: *Core, block: []const u8) u32 {
    core.lock.lock();
    defer core.lock.unlock();
    return core.entries.get(block).?.stream.?.restarts.load(.monotonic);
}

test "fence: a superseded reattach drops the old pane's buffered input" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try fencedList(&recorder, a, "session:m1", &.{ "m1", "m2" });
    defer core.destroy();
    var buf: [1024]u8 = undefined;
    const view = try sizeView(&buf, 1, null);
    const first = try std.mem.replaceOwned(u8, a, view, "session:a", "session:m1");
    const second = try std.mem.replaceOwned(u8, a, view, "session:a", "session:m2");
    try answerAttach(core, first);
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    try answerFencedBootstrap(core, a, &.{ "m1", "m2" });
    const old_id = try requestId(core, "session.attach", "session:m1");
    core.command("{\"op\":\"sendText\",\"block\":\"" ++ term_block ++ "\",\"text\":\"old session\"}");

    // Reuse the block id in the new view to check that the buffer belongs to the
    // old entry, even when the new session has an entry under the same key.
    core.selectSession("session:m2");
    const new_id = try requestId(core, "session.attach", "session:m2");
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"view\":{s}}}}}", .{ new_id, second });
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"view\":{s}}}}}", .{ old_id, first });
    try testing.expectEqualStrings("session:m2", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 0), queued(core, terminal_write));
    try testing.expectEqual(@as(u32, 0), streamRestarts(core, term_block));

    core.command("{\"op\":\"sendText\",\"block\":\"" ++ term_block ++ "\",\"text\":\"new session\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, terminal_write));
    try expectRequest(core, terminal_write, "{\"session_id\":\"session:m2\",\"block_id\":\"" ++ term_block ++ "\",\"args\":{\"data\":\"new session\"}}");
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "fence: no prefix changes nothing" {
    var plain: Recorder = .{};
    defer plain.deinit();
    var fenced: Recorder = .{};
    defer fenced.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    const one = try following(&plain, a);
    defer one.destroy();
    const two = try Core.create(testing.allocator, fenced.host(), .{}, 1);
    defer two.destroy();
    two.command("{\"op\":\"fence\",\"prefix\":\"\"}");
    const id = registerBootstrap(two);
    try receiveFmt(two,
        \\{{"type":"response","id":"{d}","payload":{{"attach_all":{{"sessions":[
        \\{{"session_id":"session:a","label":"a"}},{{"session_id":"session:b","label":"b"}}]}},
        \\"selected_session":null,"data_tickets":[]}}}}
    , .{id});
    try answerAttach(two, try tabsView(a, "session:a", 1, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{"block:a1"}, .focused = "block:a1" }}, false));
    try answer(two, try requestId(two, view_method, "\"session:b\""), try viewOfB(a, 7));
    // Sent again while connected, in both spellings: still nothing.
    two.command("{\"op\":\"fence\"}");
    two.command("{\"op\":\"fence\",\"prefix\":\"\"}");

    // The same requests, in the same order, and the same state.
    one.lock.lock();
    two.lock.lock();
    defer one.lock.unlock();
    defer two.lock.unlock();
    try testing.expectEqual(one.outbox.items.len, two.outbox.items.len);
    for (one.outbox.items, two.outbox.items) |x, y| try testing.expectEqualStrings(x, y);
    try testing.expectEqualStrings(plain.states.items[plain.states.items.len - 1], fenced.states.items[fenced.states.items.len - 1]);
    try testing.expectEqual(@as(usize, 0), fenced.errors.items.len);
}

// ------------------------------------------------- terminal size: live server

const live_label = "velo-size-test";

fn liveUrl() ![]const u8 {
    const value = std.mem.span(std.c.getenv("VELO_URL") orelse return error.SkipZigTest);
    return if (value.len == 0) error.SkipZigTest else value;
}

/// A control connection that sends one request at a time and waits for its answer.
const Live = struct {
    sock: *ws_mod.WebSocket,
    arena: std.heap.ArenaAllocator,
    client_id: []const u8 = "",
    next_id: u64 = 1,
    /// When set (after `open`), the sessions of this test are those whose label starts
    /// with it, instead of those labelled `live_label`.
    prefix: ?[]const u8 = null,
    /// While set, `call` counts the events of this session it reads past in `seen`.
    watch: ?[]const u8 = null,
    seen: Seen = .{},

    fn owns(self: *const Live, label: []const u8) bool {
        return if (self.prefix) |p| std.mem.startsWith(u8, label, p) else std.mem.eql(u8, label, live_label);
    }

    fn open(self: *Live, url: []const u8) !void {
        const gpa = testing.allocator;
        self.* = .{
            .sock = try ws_mod.WebSocket.connect(gpa, testing.io, url, "/api/control", protocol.control_protocol, .{}),
            .arena = .init(gpa),
        };
        errdefer self.close();
        const hello = try protocol.hello(gpa, "size-test", null);
        defer gpa.free(hello);
        try self.sock.sendText(hello);
        const first = (try self.sock.recv()) orelse return error.ClosedBeforeWelcome;
        switch (try protocol.parse(self.arena.allocator(), first.data)) {
            .welcome => |w| self.client_id = w.client_id,
            else => return error.NoWelcome,
        }
        try testing.expect(self.client_id.len > 0);
    }

    fn close(self: *Live) void {
        self.sock.close();
        self.sock.deinit();
        self.arena.deinit();
    }

    /// Send `method` with `payload` (freed here) and return its result, which lives until
    /// `close`. An error answer fails the call.
    fn call(self: *Live, method: []const u8, payload: std.mem.Allocator.Error![]u8) !std.json.Value {
        const gpa = testing.allocator;
        const args = try payload;
        defer gpa.free(args);
        const id = self.next_id;
        self.next_id += 1;
        const text = try protocol.request(gpa, id, method, args);
        defer gpa.free(text);
        try self.sock.sendText(text);
        while (true) {
            const message = (try self.sock.recv()) orelse return error.ClosedBeforeAnswer;
            if (message.opcode != .text) continue;
            switch (protocol.parse(self.arena.allocator(), message.data) catch continue) {
                .response => |r| if (r.id == id) {
                    if (r.err) |e| {
                        std.debug.print("{s} failed: {s} ({s})\n", .{ method, e.code, e.message });
                        return error.LiveCallFailed;
                    }
                    return r.payload orelse .null;
                },
                .event => |e| if (self.watch) |w| {
                    if (std.mem.eql(u8, e.session orelse "", w)) self.seen.count(e.kind, model.str(model.get(e.payload, "name")) orelse "");
                },
                else => {},
            }
        }
    }

    fn none() std.mem.Allocator.Error![]u8 {
        return &.{};
    }

    /// Fails unless `session` is on the server with this test's label. The server has
    /// sessions in use: no request of these tests may name one of them.
    fn mine(self: *Live, session: []const u8) !void {
        const list = try self.call("session.list", none());
        for (model.items(model.get(list, "sessions"))) |s| {
            if (!std.mem.eql(u8, model.str(model.get(s, "session_id")) orelse "", session)) continue;
            const label = model.str(model.get(s, "label")) orelse "";
            if (self.owns(label)) return;
            std.debug.print("REFUSED: {s} is labelled '{s}', not '{s}'\n", .{ session, label, self.prefix orelse live_label });
            return error.NotMySession;
        }
        std.debug.print("REFUSED: {s} is not on the server\n", .{session});
        return error.NotMySession;
    }

    /// `call` for a request that names `session`: sent only when the session is `mine`.
    fn callOn(self: *Live, session: []const u8, method: []const u8, payload: std.mem.Allocator.Error![]u8) !std.json.Value {
        self.mine(session) catch |err| {
            if (payload) |text| testing.allocator.free(text) else |_| {}
            return err;
        };
        return self.call(method, payload);
    }

    /// Destroy sessions an earlier run of these tests left behind.
    fn sweep(self: *Live) !void {
        const list = try self.call("session.list", none());
        for (model.items(model.get(list, "sessions"))) |s| {
            if (!self.owns(model.str(model.get(s, "label")) orelse "")) continue;
            self.destroy(model.str(model.get(s, "session_id")) orelse continue);
        }
    }

    const Created = struct { session: []const u8, block: []const u8 };

    /// A new session with one shell, attached. The caller destroys it on every path.
    fn create(self: *Live) !Created {
        return self.createLabelled(live_label);
    }

    fn createLabelled(self: *Live, label: []const u8) !Created {
        if (!self.owns(label)) return error.NotMySession;
        const made = try self.call(protocol.methods.createSession, protocol.createSession(testing.allocator, label));
        const session = model.str(model.get(made, "session_id")) orelse return error.NoSession;
        errdefer self.destroy(session);
        const windows = model.items(model.get(made, "initial_windows"));
        const blocks = if (windows.len > 0) model.items(model.get(windows[0], "block_ids")) else &.{};
        const block = if (blocks.len > 0) model.str(blocks[0]) orelse return error.NoBlock else return error.NoBlock;
        _ = try self.callOn(session, "session.attach", protocol.sessionView(testing.allocator, session));
        return .{ .session = session, .block = block };
    }

    fn destroy(self: *Live, session: []const u8) void {
        const gpa = testing.allocator;
        // Only an attached connection may destroy a session.
        _ = self.callOn(session, "session.attach", protocol.sessionView(gpa, session)) catch {};
        _ = self.callOn(session, "session.destroy", protocol.sessionView(gpa, session)) catch |err|
            std.debug.print("LEFT BEHIND: {s} ({s}) on the server: {s}\n", .{ session, live_label, @errorName(err) });
    }

    fn has(self: *Live, session: []const u8) !bool {
        const list = try self.call("session.list", none());
        for (model.items(model.get(list, "sessions"))) |s| {
            if (std.mem.eql(u8, model.str(model.get(s, "session_id")) orelse "", session)) return true;
        }
        return false;
    }

    /// `destroy`, for a session the test may have closed itself.
    fn remove(self: *Live, session: []const u8) void {
        if (self.has(session) catch true) self.destroy(session);
    }

    const TerminalSize = struct { cols: i64, rows: i64, cell_w: i64, cell_h: i64, owner: ?[]const u8 };

    fn size(self: *Live, session: []const u8, block: []const u8) !TerminalSize {
        const v = try self.callOn(session, "com.superlogical.terminal.size", protocol.blockCall(testing.allocator, session, block));
        return .{
            .cols = model.int(model.get(v, "columns")) orelse return error.NoColumns,
            .rows = model.int(model.get(v, "rows")) orelse return error.NoRows,
            .cell_w = model.int(model.get(v, "cell_width_px")) orelse 0,
            .cell_h = model.int(model.get(v, "cell_height_px")) orelse 0,
            .owner = model.str(model.get(v, "owner")),
        };
    }

    /// Wait until the terminal has this size and owner; fails with the last answer.
    fn expectSize(self: *Live, session: []const u8, block: []const u8, cols: i64, rows: i64, owner: ?[]const u8) !TerminalSize {
        var last: TerminalSize = undefined;
        for (0..100) |_| {
            last = try self.size(session, block);
            const same_owner = if (owner) |o| (if (last.owner) |l| std.mem.eql(u8, l, o) else false) else last.owner == null;
            if (last.cols == cols and last.rows == rows and same_owner) return last;
            try std.Io.sleep(testing.io, .fromMilliseconds(100), .awake);
        }
        std.debug.print("terminal is {d}x{d} owned by {s}; expected {d}x{d} owned by {s}\n", .{
            last.cols, last.rows, last.owner orelse "nobody", cols, rows, owner orelse "nobody",
        });
        return error.TestExpectedEqual;
    }
};

/// Holds back a core's connections until the test has named the session to attach, so
/// that its bootstrap never asks the server to pick one (the server's pick is a session
/// in use). A test that ends before that refuses the connection instead.
const Gate = struct {
    lock: pane.Lock = .{},
    state: enum { closed, open, refused } = .closed,
    /// Calls of `dial` so far, including those held at the gate.
    entered: usize = 0,

    fn net(self: *Gate) core_mod.Net {
        return .{ .dialer = .{ .ctx = self, .dial = dial } };
    }

    fn dial(ctx: ?*anyopaque, _: []const u8, _: u16, _: u32) anyerror!?std.posix.fd_t {
        const self: *Gate = @ptrCast(@alignCast(ctx.?));
        self.lock.lock();
        defer self.lock.unlock();
        self.entered += 1;
        while (self.state == .closed) self.lock.wait();
        // Null: connect on the system network.
        return if (self.state == .open) null else error.GateRefused;
    }

    fn set(self: *Gate, open: bool) void {
        self.lock.lock();
        defer self.lock.unlock();
        if (self.state != .closed) return;
        self.state = if (open) .open else .refused;
        self.lock.signal();
    }

    /// Wait up to `ms` for `n` calls of `dial`.
    fn waitEntered(self: *Gate, n: usize, ms: u32) !void {
        var waited: u32 = 0;
        while (true) : (waited += 5) {
            self.lock.lock();
            const have = self.entered;
            self.lock.unlock();
            if (have >= n) return;
            if (waited >= ms) return error.Timeout;
            try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
        }
    }
};

/// Fails unless `core` is set to attach `session` and nothing else, ever, and `session`
/// carries this test's label. Checked before every action that makes the core send.
fn expectCoreOn(core: *Core, desk: *Live, session: []const u8) !void {
    try desk.mine(session);
    core.lock.lock();
    defer core.lock.unlock();
    try testing.expectEqualStrings(session, core.selected orelse "");
    try testing.expect(!core.auto_pick);
}

test "live: own a new session's terminal and resize it to 100x30" {
    const url = try liveUrl();
    const gpa = testing.allocator;
    var client: Live = undefined;
    try client.open(url);
    defer client.close();
    try client.sweep();

    const made = try client.create();
    defer client.destroy(made.session);
    const block = made.block;

    // The blocks of a new session have no owner.
    const before = try client.size(made.session, block);
    try testing.expectEqual(@as(?[]const u8, null), before.owner);

    const taken = try client.callOn(made.session, protocol.methods.ownBlock, protocol.ownBlock(gpa, made.session, block));
    const blocks = model.items(model.get(taken, "blocks"));
    try testing.expectEqual(@as(usize, 1), blocks.len);
    try testing.expectEqualStrings(block, model.str(model.get(blocks[0], "block_id")).?);
    try testing.expectEqualStrings(client.client_id, model.str(model.get(blocks[0], "owner")).?);

    _ = try client.callOn(made.session, protocol.methods.terminalResize, protocol.terminalResize(gpa, made.session, block, 100, 30, 9, 18));
    const after = try client.expectSize(made.session, block, 100, 30, client.client_id);
    try testing.expectEqual(@as(i64, 9), after.cell_w);
    try testing.expectEqual(@as(i64, 18), after.cell_h);
}

test "live: a pane the core shows sizes its terminal, and a touch takes it back from another client" {
    const url = try liveUrl();
    const gpa = testing.allocator;
    // Stands in for the desktop app.
    var desk: Live = undefined;
    try desk.open(url);
    defer desk.close();
    try desk.sweep();

    const made = try desk.create();
    defer desk.destroy(made.session);
    const block = made.block;

    var recorder: Recorder = .{};
    defer recorder.deinit();
    var gate: Gate = .{};
    const core = try Core.create(gpa, recorder.host(), gate.net(), 1);
    defer core.destroy();
    // Before `destroy`, which waits for a connect in progress.
    defer gate.set(false);
    // As a debug build of the app: no other session of the server exists for the core.
    core.command("{\"op\":\"fence\",\"prefix\":\"" ++ live_label ++ "\"}");
    core.connect(url, null);
    core.selectSession(made.session);
    {
        // If the session goes away the core attaches none, instead of the first listed.
        core.lock.lock();
        defer core.lock.unlock();
        core.auto_pick = false;
    }
    try expectCoreOn(core, &desk, made.session);
    gate.set(true);

    for (0..200) |_| {
        if (core.paneReady(block)) break;
        try std.Io.sleep(testing.io, .fromMilliseconds(100), .awake);
    } else return error.PaneNotReady;

    core.lock.lock();
    const phone = gpa.dupe(u8, core.client_id);
    core.lock.unlock();
    const phone_id = try phone;
    defer gpa.free(phone_id);
    try testing.expect(phone_id.len > 0);
    try testing.expect(!std.mem.eql(u8, phone_id, desk.client_id));

    // Attached, not shown: the core claimed nothing and asked for nothing.
    const untouched = try desk.size(made.session, block);
    try testing.expectEqual(@as(?[]const u8, null), untouched.owner);
    try testing.expect(untouched.cols != 125 or untouched.rows != 37);

    // The pane becomes shown: 1000 x 600 px of 8 x 16 px cells.
    try expectCoreOn(core, &desk, made.session);
    core.paneSurface(block, &fake_window, 1000, 600);
    const fitted = try desk.expectSize(made.session, block, 125, 37, phone_id);
    try testing.expectEqual(@as(i64, 8), fitted.cell_w);
    try testing.expectEqual(@as(i64, 16), fitted.cell_h);

    // The view settles at another size.
    try expectCoreOn(core, &desk, made.session);
    core.paneSurface(block, &fake_window, 800, 480);
    try commandFmt(core, "{{\"op\":\"fit\",\"block\":\"{s}\"}}", .{block});
    _ = try desk.expectSize(made.session, block, 100, 30, phone_id);

    // The desktop is used: it takes the block and the terminal has its size.
    _ = try desk.callOn(made.session, protocol.methods.ownBlock, protocol.ownBlock(gpa, made.session, block));
    _ = try desk.callOn(made.session, protocol.methods.terminalResize, protocol.terminalResize(gpa, made.session, block, 90, 25, 10, 20));
    _ = try desk.expectSize(made.session, block, 90, 25, desk.client_id);

    // The phone is used again: the take alone brings back the size it asked for last.
    try expectCoreOn(core, &desk, made.session);
    try commandFmt(core, "{{\"op\":\"touch\",\"block\":\"{s}\"}}", .{block});
    _ = try desk.expectSize(made.session, block, 100, 30, phone_id);

    recorder.lock.lock();
    defer recorder.lock.unlock();
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

// ------------------------------------------- sessions and tabs: live server

const core_prefix = "velo-test-core-";

/// What the published state must say about one session.
const LiveWant = struct {
    session: []const u8,
    gone: bool = false,
    tabs: ?usize = null,
    selected: ?bool = null,
    label: ?[]const u8 = null,
    /// Label of its first tab.
    first_tab: ?[]const u8 = null,
    /// Its first tab names the program of its lead terminal.
    program: bool = false,

    /// The session's tabs when the state says all of it.
    fn holds(want: LiveWant, root: std.json.Value) ?[]const std.json.Value {
        const entry = for (model.items(model.get(root, "sessions"))) |s| {
            if (std.mem.eql(u8, model.str(model.get(s, "id")) orelse "", want.session)) break s;
        } else return if (want.gone) &.{} else null;
        if (want.gone) return null;
        const tabs = model.items(model.get(entry, "tabs"));
        if (want.tabs) |n| if (tabs.len != n) return null;
        if (want.selected) |yes| if (std.mem.eql(u8, model.str(model.get(root, "session")) orelse "", want.session) != yes) return null;
        if (want.label) |l| if (!std.mem.eql(u8, model.str(model.get(entry, "label")) orelse "", l)) return null;
        if (want.first_tab) |l| if (tabs.len == 0 or !std.mem.eql(u8, field(tabs[0], "label"), l)) return null;
        if (want.program) if (tabs.len == 0 or model.str(model.get(tabs[0], "program")) == null or field(tabs[0], "program").len == 0) return null;
        return tabs;
    }
};

/// The state published last, parsed into `a`.
fn lastState(recorder: *Recorder, a: std.mem.Allocator) !std.json.Value {
    recorder.lock.lock();
    defer recorder.lock.unlock();
    if (recorder.states.items.len == 0) return error.NoState;
    return std.json.parseFromSliceLeaky(std.json.Value, a, recorder.states.items[recorder.states.items.len - 1], .{ .allocate = .alloc_always });
}

/// Wait until the published state says `want`; returns the session's tabs (in `a`).
fn expectLive(recorder: *Recorder, a: std.mem.Allocator, want: LiveWant) ![]const std.json.Value {
    var scratch: std.heap.ArenaAllocator = .init(testing.allocator);
    defer scratch.deinit();
    for (0..300) |_| {
        _ = scratch.reset(.retain_capacity);
        const seen = if (lastState(recorder, scratch.allocator())) |root| want.holds(root) != null else |_| false;
        if (seen) if (want.holds(try lastState(recorder, a))) |tabs| return tabs;
        try std.Io.sleep(testing.io, .fromMilliseconds(100), .awake);
    }
    recorder.lock.lock();
    defer recorder.lock.unlock();
    const states = recorder.states.items;
    std.debug.print("the state never said {any} of {s}; last state:\n{s}\n", .{ want, want.session, if (states.len > 0) states[states.len - 1] else "(none)" });
    return error.TestExpectedEqual;
}

/// If its session goes away the core attaches none, instead of a neighbour: on this
/// server the neighbours are sessions in use. A command that selects a session lifts it.
fn pin(core: *Core) void {
    core.lock.lock();
    defer core.lock.unlock();
    core.auto_pick = false;
}

/// A command that names `session`: sent only when the session carries this test's label.
fn liveCommand(core: *Core, desk: *Live, session: []const u8, comptime fmt: []const u8, args: anytype) !void {
    try desk.mine(session);
    try commandFmt(core, fmt, args);
    pin(core);
}

/// Label prefix of sessions that stand in for someone else's on the test server: made
/// and removed by the desk, never to be named by the core under test.
const live_other = "velo-test-cx-";

/// Fence the core under test to this test's label prefix, as a debug build of the app
/// does, before the connection opens: the core then names no other session of the
/// server, not even to read a view.
fn fenceOthers(core: *Core) void {
    core.command("{\"op\":\"fence\",\"prefix\":\"" ++ core_prefix ++ "\"}");
}

// Opt in only with a disposable Rex server's Unix socket (not the user's VELO_URL).
test "live transferWindow publishes the same tab and block under the destination" {
    const url = std.mem.span(std.c.getenv("VELO_TRANSFER_TEST_SOCKET") orelse return error.SkipZigTest);
    if (!std.fs.path.isAbsolute(url)) return error.ExpectedIsolatedSocket;
    const gpa = testing.allocator;
    var arena: std.heap.ArenaAllocator = .init(gpa);
    defer arena.deinit();
    const a = arena.allocator();
    var desk: Live = undefined;
    try desk.open(url);
    defer desk.close();
    desk.prefix = core_prefix;
    const from = try desk.createLabelled(core_prefix ++ "transfer-source");
    defer desk.remove(from.session);
    const to = try desk.createLabelled(core_prefix ++ "transfer-target");
    defer desk.remove(to.session);
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try Core.create(gpa, recorder.host(), .{}, 1);
    defer core.destroy();
    fenceOthers(core);
    core.selectSession(from.session);
    core.connect(url, null);
    const source = try expectLive(&recorder, a, .{ .session = from.session, .tabs = 1, .selected = true });
    _ = try expectLive(&recorder, a, .{ .session = to.session, .tabs = 1 });
    const window = field(source[0], "id");
    try desk.mine(to.session);
    try liveCommand(core, &desk, from.session, "{{\"op\":\"transferWindow\",\"session\":\"{s}\",\"window\":\"{s}\",\"to\":\"{s}\"}}", .{ from.session, window, to.session });
    _ = try expectLive(&recorder, a, .{ .session = from.session, .tabs = 0, .selected = true });
    const destination = try expectLive(&recorder, a, .{ .session = to.session, .tabs = 2, .selected = false });
    try testing.expectEqualStrings(window, field(destination[1], "id"));
    try testing.expectEqualStrings(from.block, field(destination[1], "block"));
    try testing.expectEqual(@as(usize, 0), recorder.errorCount());
}

test "live: the core lists every session's tabs; tabs and sessions are made, renamed and closed by session" {
    const url = try liveUrl();
    const gpa = testing.allocator;
    var arena: std.heap.ArenaAllocator = .init(gpa);
    defer arena.deinit();
    const a = arena.allocator();
    // Makes the sessions, guards every request by their label, and cleans up.
    var desk: Live = undefined;
    try desk.open(url);
    defer desk.close();
    desk.prefix = core_prefix;
    try desk.sweep();

    // Stands in for a session in use: listed first, without this test's prefix, and
    // never to be named by the core under test. (The desk makes and removes it.)
    desk.prefix = live_other;
    try desk.sweep();
    const off = try desk.createLabelled(live_other ++ "in-use");
    defer {
        desk.prefix = live_other;
        desk.remove(off.session);
    }
    desk.prefix = core_prefix;
    const one = try desk.createLabelled(core_prefix ++ "a");
    defer desk.remove(one.session);
    const two = try desk.createLabelled(core_prefix ++ "b");
    defer desk.remove(two.session);

    var recorder: Recorder = .{};
    defer recorder.deinit();
    var gate: Gate = .{};
    const core = try Core.create(gpa, recorder.host(), gate.net(), 1);
    defer core.destroy();
    // Before `destroy`, which waits for a connect in progress.
    defer gate.set(false);
    fenceOthers(core);
    std.debug.print("fenced out: {s}\nmade: {s} {s}\n", .{ off.session, one.session, two.session });
    core.connect(url, null);
    core.selectSession(one.session);
    pin(core);
    try expectCoreOn(core, &desk, one.session);
    gate.set(true);

    // Both sessions with their one tab and its program: the first is attached, the
    // second only followed.
    const own = try expectLive(&recorder, a, .{ .session = one.session, .tabs = 1, .selected = true, .program = true });
    const first = try expectLive(&recorder, a, .{ .session = two.session, .tabs = 1, .selected = false, .program = true });
    try testing.expectEqualStrings(one.block, field(own[0], "block"));
    try testing.expectEqualStrings(two.block, field(first[0], "block"));
    try testing.expectEqual(@as(?i64, 1), model.int(model.get(first[0], "panes")));
    try testing.expectEqual(true, model.boolean(model.get(first[0], "active")).?);

    // Two more tabs in the second session: it becomes the selected one.
    try liveCommand(core, &desk, two.session, "{{\"op\":\"newWindow\",\"session\":\"{s}\"}}", .{two.session});
    _ = try expectLive(&recorder, a, .{ .session = two.session, .tabs = 2, .selected = true });
    try liveCommand(core, &desk, two.session, "{{\"op\":\"newWindow\",\"session\":\"{s}\"}}", .{two.session});
    const three = try expectLive(&recorder, a, .{ .session = two.session, .tabs = 3, .selected = true });
    _ = try expectLive(&recorder, a, .{ .session = one.session, .tabs = 1, .selected = false, .program = true });
    // One tab is active, a new one, and the top-level fields are this session's.
    var active: ?[]const u8 = null;
    for (three) |tab| if (model.boolean(model.get(tab, "active")) orelse false) {
        try testing.expectEqual(@as(?[]const u8, null), active);
        active = field(tab, "id");
    };
    try testing.expect(active != null);
    try testing.expect(!std.mem.eql(u8, active.?, field(first[0], "id")));
    try testing.expectEqualStrings(field(first[0], "id"), field(three[0], "id"));
    try testing.expectEqualStrings(active.?, try recorder.lastString(a, "window"));
    try testing.expectEqual(@as(usize, 3), model.items(try recorder.lastValue(a, "windows")).len);

    // Back to the first session by its tab; the second is followed again.
    try liveCommand(core, &desk, one.session, "{{\"op\":\"selectWindow\",\"session\":\"{s}\",\"window\":\"{s}\"}}", .{ one.session, field(own[0], "id") });
    _ = try expectLive(&recorder, a, .{ .session = one.session, .tabs = 1, .selected = true });
    _ = try expectLive(&recorder, a, .{ .session = two.session, .tabs = 3, .selected = false });

    // A tab of the session that is not selected closes.
    try liveCommand(core, &desk, two.session, "{{\"op\":\"closeWindow\",\"session\":\"{s}\",\"window\":\"{s}\"}}", .{ two.session, field(three[1], "id") });
    const left = try expectLive(&recorder, a, .{ .session = two.session, .tabs = 2, .selected = false });
    try testing.expectEqualStrings(field(three[0], "id"), field(left[0], "id"));
    try testing.expectEqualStrings(field(three[2], "id"), field(left[1], "id"));

    // New names reach the state; the session keeps this test's prefix.
    try liveCommand(core, &desk, two.session, "{{\"op\":\"renameWindow\",\"session\":\"{s}\",\"window\":\"{s}\",\"label\":\"velo tab\"}}", .{ two.session, field(left[0], "id") });
    _ = try expectLive(&recorder, a, .{ .session = two.session, .tabs = 2, .first_tab = "velo tab" });
    try liveCommand(core, &desk, two.session, "{{\"op\":\"renameSession\",\"session\":\"{s}\",\"label\":\"" ++ core_prefix ++ "renamed\"}}", .{two.session});
    _ = try expectLive(&recorder, a, .{ .session = two.session, .label = core_prefix ++ "renamed", .first_tab = "velo tab" });

    // The session that is not selected closes; the selected one stays.
    try liveCommand(core, &desk, two.session, "{{\"op\":\"closeSession\",\"session\":\"{s}\"}}", .{two.session});
    _ = try expectLive(&recorder, a, .{ .session = two.session, .gone = true });
    _ = try expectLive(&recorder, a, .{ .session = one.session, .tabs = 1, .selected = true });
    // The selected one closes: pinned, the core selects none.
    try liveCommand(core, &desk, one.session, "{{\"op\":\"closeSession\",\"session\":\"{s}\"}}", .{one.session});
    _ = try expectLive(&recorder, a, .{ .session = one.session, .gone = true });
    try testing.expectEqual(@as(?[]const u8, null), model.str(recorder.lastValue(a, "session") catch .null));
    try testing.expect(!try desk.has(one.session));
    try testing.expect(!try desk.has(two.session));

    // The session without the prefix: selecting it and closing it through the core does
    // nothing, and no state ever listed it.
    core.selectSession(off.session);
    try commandFmt(core, "{{\"op\":\"closeSession\",\"session\":\"{s}\"}}", .{off.session});
    try commandFmt(core, "{{\"op\":\"newWindow\",\"session\":\"{s}\"}}", .{off.session});
    pin(core);
    try std.Io.sleep(testing.io, .fromMilliseconds(500), .awake);
    desk.prefix = live_other;
    try testing.expect(try desk.has(off.session));
    const view = try desk.callOn(off.session, protocol.methods.sessionView, protocol.sessionView(gpa, off.session));
    try testing.expectEqual(@as(usize, 1), model.items(model.get(view, "windows")).len);

    recorder.lock.lock();
    defer recorder.lock.unlock();
    for (recorder.states.items) |state| try testing.expect(std.mem.find(u8, state, off.session) == null);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

/// Events of one session, by what the core does with them.
const Seen = struct {
    process: usize = 0,
    status: usize = 0,
    title: usize = 0,
    view: usize = 0,
    other: usize = 0,

    fn count(self: *Seen, kind: []const u8, name: []const u8) void {
        const slot = if (std.mem.eql(u8, kind, "session_view_changed"))
            &self.view
        else if (!std.mem.eql(u8, kind, "block_event"))
            &self.other
        else if (std.mem.eql(u8, name, "process_changed"))
            &self.process
        else if (std.mem.startsWith(u8, name, "program_status_"))
            &self.status
        else if (std.mem.eql(u8, name, "title_changed"))
            &self.title
        else
            &self.other;
        slot.* += 1;
    }

    fn total(self: Seen) usize {
        return self.process + self.status + self.title + self.view + self.other;
    }
};

const Cost = struct { requests: u64, states: usize };

fn costNow(core: *Core, recorder: *Recorder) Cost {
    core.lock.lock();
    const requests = core.next_id;
    core.lock.unlock();
    recorder.lock.lock();
    defer recorder.lock.unlock();
    return .{ .requests = requests, .states = recorder.states.items.len };
}

test "live: a loud terminal of a session that is not selected costs the core no more requests than it sends events" {
    const url = try liveUrl();
    const gpa = testing.allocator;
    var arena: std.heap.ArenaAllocator = .init(gpa);
    defer arena.deinit();
    const a = arena.allocator();
    var desk: Live = undefined;
    try desk.open(url);
    defer desk.close();
    desk.prefix = core_prefix;

    const quiet = try desk.createLabelled(core_prefix ++ "quiet");
    defer desk.remove(quiet.session);
    const loud = try desk.createLabelled(core_prefix ++ "loud");
    defer desk.remove(loud.session);

    var recorder: Recorder = .{};
    defer recorder.deinit();
    var gate: Gate = .{};
    const core = try Core.create(gpa, recorder.host(), gate.net(), 1);
    defer core.destroy();
    defer gate.set(false);
    fenceOthers(core);
    core.connect(url, null);
    core.selectSession(quiet.session);
    pin(core);
    try expectCoreOn(core, &desk, quiet.session);
    gate.set(true);
    _ = try expectLive(&recorder, a, .{ .session = quiet.session, .tabs = 1, .selected = true, .program = true });
    _ = try expectLive(&recorder, a, .{ .session = loud.session, .tabs = 1, .selected = false, .program = true });

    // Output only, then 300 short programs one after another.
    const loads = [_][]const u8{ "seq 1 300000\n", "for i in $(seq 1 300); do /bin/echo -n; done\n" };
    for (loads) |load| {
        // Nothing of the start is still on its way: the shells have settled and the core
        // has sent nothing for a second and a half.
        var idle: usize = 0;
        var sent_before: u64 = 0;
        for (0..200) |_| {
            core.lock.lock();
            const waiting = core.pending.count();
            const next = core.next_id;
            core.lock.unlock();
            idle = if (waiting == 0 and next == sent_before) idle + 1 else 0;
            sent_before = next;
            if (idle >= 15) break;
            try std.Io.sleep(testing.io, .fromMilliseconds(100), .awake);
        }
        const before = costNow(core, &recorder);
        desk.watch = loud.session;
        desk.seen = .{};
        _ = try desk.callOn(loud.session, protocol.methods.terminalWrite, protocol.terminalWrite(gpa, loud.session, loud.block, load));
        // Until the terminal has said nothing for a second, at least three seconds.
        var still: usize = 0;
        var last: usize = 0;
        for (0..200) |i| {
            try std.Io.sleep(testing.io, .fromMilliseconds(100), .awake);
            _ = try desk.call("session.list", Live.none());
            const now = desk.seen.total();
            still = if (now == last) still + 1 else 0;
            last = now;
            if (i >= 30 and still >= 10) break;
        }
        desk.watch = null;
        const after = costNow(core, &recorder);
        const seen = desk.seen;
        const requests = after.requests - before.requests;
        std.debug.print("loud terminal `{s}`: events process={d} status={d} title={d} view={d} other={d}; the core sent {d} requests and published {d} states\n", .{
            std.mem.trimEnd(u8, load, "\n"), seen.process, seen.status, seen.title, seen.view, seen.other, requests, after.states - before.states,
        });
        try testing.expect(requests <= seen.process + seen.status + seen.view);
    }

    recorder.lock.lock();
    defer recorder.lock.unlock();
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "pane subscription resyncs non-lead records on reconnect before delivering live events" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const core = try following(&recorder, arena.allocator());
    defer core.destroy();
    const record =
        \\{"id":"worker","record":{"state":"blocked","kind":"question","updated_at":"2026-11-20T10:03:00Z","title":"Release review","msg":"Which branch ships?"}}
    ;
    try blockEvent(core, "session:b", "block:b2", "program_status_changed", record);
    try testing.expectEqual(0, recorder.reports.items.len);
    core.command(watch_b2);
    try answer(core, (try pendingId(core, .pane_baseline)).?, "{\"records\":[]}");
    const start = sent(core);
    try blockEvent(core, "session:a", "block:b2", "program_status_changed", record);
    try testing.expectEqual(1, recorder.reports.items.len);
    try blockEvent(core, "session:b", "block:b2", "program_status_changed", record);
    try testing.expectEqual(2, recorder.reports.items.len);
    try testing.expectEqual(start, sent(core));

    try reconnect(core, me);
    const baseline_id = (try pendingId(core, .pane_baseline)).?;
    try testing.expectEqual(baseline_id, try requestId(core, protocol.methods.terminalProgramStatus, "\"block:b2\""));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try tabsView(arena.allocator(), "session:b", 8, "window:b2", &.{
        .{ .window = "window:b2", .blocks = &.{ "block:b2", "block:b3" }, .focused = "block:b3" },
    }, true));
    try blockEvent(core, "session:b", "block:b2", "program_status_changed",
        \\{"id":"worker","record":{"state":"working","updated_at":"2026-11-20T10:02:00Z"}}
    );
    try blockEvent(core, "session:b", "block:b2", "program_status_changed", record);
    try testing.expectEqual(2, recorder.reports.items.len);
    try answer(core, baseline_id,
        \\{"records":[{"id":"worker","state":"blocked","updated_at":"2026-11-20T10:03:00Z","message":"private"}]}
    );
    try testing.expectEqual(3, recorder.reports.items.len);
    const baseline = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(), recorder.reports.items[2], .{});
    const observed = model.items(model.get(baseline, "baseline"))[0];
    try testing.expectEqualStrings("worker", field(observed, "id"));
    try testing.expectEqualStrings("blocked", field(observed, "state"));
    try testing.expectEqualStrings("2026-11-20T10:03:00Z", field(observed, "updatedAt"));
    try testing.expect(model.get(observed, "message") == null);
    const pending = model.items(model.get(baseline, "pending"));
    try testing.expectEqual(2, pending.len);
    try testing.expectEqualStrings("working", field(pending[0], "state"));
    const live = pending[1];
    try testing.expectEqualStrings("window:b2", field(model.get(live, "target").?, "window"));
    try testing.expectEqualStrings("blocked", field(live, "state"));
    try testing.expectEqualStrings("question", field(live, "kind"));
    try testing.expectEqualStrings("Release review", field(live, "title"));
    try testing.expectEqualStrings("Which branch ships?", field(live, "msg"));
    try testing.expectEqual(0, recorder.writes.items.len);
}

const watch_b2 =
    \\{"op":"paneWatches","panes":[{"session":"session:b","window":"window:b2","block":"block:b2"}]}
;

test "parked alerts check the latest tab and discard moved or unsubscribed panes" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    core.command(watch_b2);
    try answer(core, (try pendingId(core, .pane_baseline)).?, "{\"records\":[]}");
    core.command("{\"op\":\"park\"}");
    const at_original = try tabsView(a, "session:b", 7, "window:b2", &.{.{ .window = "window:b2", .blocks = &.{"block:b2"} }}, true);
    const moved = try tabsView(a, "session:b", 8, "window:b1", &.{.{ .window = "window:b1", .blocks = &.{"block:b2"} }}, true);
    const removed = "{\"ids\":[\"worker\"]}";
    // A parked core follows the session (#518): the view it holds places the pane, and
    // the alert costs no request.
    const quiet = sent(core);
    try blockEvent(core, "session:b", "block:b2", "program_status_removed", removed);
    try testing.expectEqual(2, recorder.reports.items.len);
    try testing.expectEqual(quiet, sent(core));
    try testing.expect((try pendingId(core, .pane_location)) == null);

    // The session changed and its view is on its way: the alert waits for the pane's place.
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":8}");
    try blockEvent(core, "session:b", "block:b2", "program_status_changed", "{\"record\":{\"state\":\"blocked\"}}");
    try answer(core, (try pendingId(core, .pane_location)).?, at_original);
    try testing.expectEqual(2, recorder.reports.items.len);
    try answer(core, (try pendingId(core, .pane_location)).?, moved);
    try testing.expectEqual(2, recorder.reports.items.len);

    try blockEvent(core, "session:b", "block:b2", "program_status_removed", removed);
    const pending = (try pendingId(core, .pane_location)).?;
    core.command("{\"op\":\"paneWatches\",\"panes\":[]}");
    try answer(core, pending, at_original);
    try testing.expectEqual(2, recorder.reports.items.len);
    try testing.expectEqual(0, counts(core).panes);
}

test "restorePane only restores the layer holding the exact hidden target" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    const attach_id = try shownAttachId(core);
    try answer(core, attach_id,
        \\{"view":{"session_id":"session:a","revision":1,"windows":[{"window_id":"w","layers":[
        \\{"kind":"floating","state":"minimized","layer_id":"layer:r","blocks":[{"block_id":"right"}]}]}]}}
    );
    core.command(
        \\{"op":"paneWatches","panes":[{"session":"session:a","window":"w","block":"right"}]}
    );
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const windows = model.items(try recorder.lastValue(arena.allocator(), "windows"));
    const hidden = model.items(model.get(windows[0], "minimizedBlocks"));
    try testing.expectEqual(1, hidden.len);
    try testing.expectEqualStrings("right", model.str(hidden[0]).?);
    const before = sent(core);
    core.command("{\"op\":\"restorePane\",\"session\":\"session:b\",\"window\":\"w\",\"block\":\"right\"}");
    core.command("{\"op\":\"restorePane\",\"session\":\"session:a\",\"window\":\"moved\",\"block\":\"right\"}");
    core.command("{\"op\":\"restorePane\",\"session\":\"session:a\",\"window\":\"w\",\"block\":\"gone\"}");
    try testing.expectEqual(before, sent(core));
    core.command("{\"op\":\"restorePane\",\"session\":\"session:a\",\"window\":\"w\",\"block\":\"right\"}");
    try expectRequest(core, "session.set_layer_state", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:r\",\"state\":\"normal\",\"focus\":false}");
    try testing.expectEqual(before + 1, sent(core));
}

const stash_tiled_a = "{\"kind\":\"tiled\",\"layer_id\":\"layer:t\",\"layout\":{\"block_id\":\"a\"},\"blocks\":[{\"block_id\":\"a\"}]}";

/// A bootstrapped core whose selected session `session:a` has one tab `w` made of `layers`
/// (the text between the brackets of `layers`).
fn stashView(recorder: *Recorder, comptime layers: []const u8) !*Core {
    const core = try bootstrapped(recorder);
    errdefer core.destroy();
    try answer(core, try shownAttachId(core), "{\"view\":{\"session_id\":\"session:a\",\"revision\":1,\"windows\":[{\"window_id\":\"w\",\"layers\":[" ++ layers ++ "]}]}}");
    return core;
}

const float_f_b = "{\"kind\":\"floating\",\"layer_id\":\"layer:f\",\"bounds\":[0.15,0.15,0.7,0.7],\"layout\":{\"block_id\":\"b\"},\"blocks\":[{\"block_id\":\"b\"}]}";

test "minimizePane minimizes a floating pane's layer" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    const before = sent(core);
    core.command("{\"op\":\"minimizePane\",\"block\":\"b\"}");
    try expectRequest(core, "session.set_layer_state", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:f\",\"state\":\"minimized\"}");
    try testing.expectEqual(before + 1, sent(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

const stash_tiled_ab =
    "{\"kind\":\"tiled\",\"layer_id\":\"layer:t\",\"layout\":{\"split\":{\"direction\":\"horizontal\",\"ratio\":0.5," ++
    "\"before\":{\"block_id\":\"a\"},\"after\":{\"block_id\":\"b\"}}},\"blocks\":[{\"block_id\":\"a\"},{\"block_id\":\"b\"}]}";

test "minimizePane floats a tiled pane, then minimizes the layer its answer names" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command("{\"op\":\"minimizePane\",\"block\":\"b\"}");
    try expectRequest(core, "session.float_block", "{\"session_id\":\"session:a\",\"block_id\":\"b\",\"bounds\":[0.15,0.15,0.7,0.7]}");
    const before = sent(core);
    try answer(core, (try pendingId(core, .stash_floated)).?, "{\"layer_id\":\"layer:n\",\"revision\":5}");
    try expectRequest(core, "session.set_layer_state", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:n\",\"state\":\"minimized\"}");
    try testing.expectEqual(before + 1, sent(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "minimizePane leaves the pane floating and says so when the answer names no layer" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command("{\"op\":\"minimizePane\",\"block\":\"b\"}");
    const before = sent(core);
    try answer(core, (try pendingId(core, .stash_floated)).?, "{\"revision\":5}");
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(1, recorder.errors.items.len);
    try testing.expectEqualStrings("internal", recorder.errors.items[0]);
}

test "minimizePane sends nothing after a failed float" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command("{\"op\":\"minimizePane\",\"block\":\"b\"}");
    const before = sent(core);
    try answerError(core, (try pendingId(core, .stash_floated)).?, "not_found");
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(1, recorder.errors.items.len);
    try testing.expectEqualStrings("not_found", recorder.errors.items[0]);
}

test "minimizePane refuses the tab's last pane on screen" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++
        ",{\"kind\":\"floating\",\"state\":\"minimized\",\"layer_id\":\"layer:m\",\"blocks\":[{\"block_id\":\"b\"}]}");
    defer core.destroy();
    const before = sent(core);
    core.command("{\"op\":\"minimizePane\",\"block\":\"a\"}");
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(1, recorder.errors.items.len);
    try testing.expectEqualStrings("bad_request", recorder.errors.items[0]);

    var floats_rec: Recorder = .{};
    defer floats_rec.deinit();
    const floats = try stashView(&floats_rec, "{\"kind\":\"tiled\",\"layer_id\":\"layer:t\",\"layout\":null,\"blocks\":[]}," ++
        "{\"kind\":\"floating\",\"layer_id\":\"layer:f\",\"bounds\":[0.15,0.15,0.7,0.7],\"layout\":{\"split\":{\"direction\":\"horizontal\"," ++
        "\"ratio\":0.5,\"before\":{\"block_id\":\"b\"},\"after\":{\"block_id\":\"c\"}}},\"blocks\":[{\"block_id\":\"b\"},{\"block_id\":\"c\"}]}");
    defer floats.destroy();
    const floats_before = sent(floats);
    floats.command("{\"op\":\"minimizePane\",\"block\":\"b\"}");
    try testing.expectEqual(floats_before, sent(floats));
    try testing.expectEqual(1, floats_rec.errors.items.len);
}

test "restorePane with focus raises the layer" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++
        ",{\"kind\":\"floating\",\"state\":\"minimized\",\"layer_id\":\"layer:r\",\"blocks\":[{\"block_id\":\"right\"}]}");
    defer core.destroy();
    core.command("{\"op\":\"restorePane\",\"session\":\"session:a\",\"window\":\"w\",\"block\":\"right\",\"focus\":true}");
    try expectRequest(core, "session.set_layer_state", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:r\",\"state\":\"normal\",\"focus\":true}");
}

test "minimizeFloating minimizes every floating layer, and shows every minimized one" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b ++
        ",{\"kind\":\"floating\",\"layer_id\":\"layer:f2\",\"bounds\":[0.1,0.1,0.5,0.5],\"layout\":{\"block_id\":\"c\"},\"blocks\":[{\"block_id\":\"c\"}]}");
    defer core.destroy();
    const before = sent(core);
    core.command("{\"op\":\"minimizeFloating\",\"window\":\"w\",\"minimize\":true}");
    try testing.expectEqual(before + 2, sent(core));
    try testing.expectEqual(2, queued(core, "session.set_layer_state"));
    try expectRequest(core, "session.set_layer_state", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:f2\",\"state\":\"minimized\"}");
    core.command("{\"op\":\"minimizeFloating\",\"window\":\"gone\",\"minimize\":true}");
    try testing.expectEqual(before + 2, sent(core));

    // A view with two blocks in one minimized layer: one request.
    var reader: Recorder = .{};
    defer reader.deinit();
    const shown = try stashView(&reader, stash_tiled_a ++
        ",{\"kind\":\"floating\",\"state\":\"minimized\",\"layer_id\":\"layer:m1\",\"blocks\":[{\"block_id\":\"d\"},{\"block_id\":\"e\"}]}");
    defer shown.destroy();
    const shown_before = sent(shown);
    shown.command("{\"op\":\"minimizeFloating\",\"window\":\"w\",\"minimize\":false}");
    try expectRequest(shown, "session.set_layer_state", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:m1\",\"state\":\"normal\",\"focus\":false}");
    try testing.expectEqual(shown_before + 1, sent(shown));
}

test "minimizeFloating minimizes nothing without a tiled pane" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, "{\"kind\":\"tiled\",\"layer_id\":\"layer:t\",\"layout\":null,\"blocks\":[]}," ++ float_f_b);
    defer core.destroy();
    const before = sent(core);
    core.command("{\"op\":\"minimizeFloating\",\"window\":\"w\",\"minimize\":true}");
    try testing.expectEqual(before, sent(core));
}

test "float asks for the usual place, and for the place a torn-off pane was let go at" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, "{\"kind\":\"tiled\",\"layer_id\":\"layer:t\",\"layout\":{\"split\":{\"direction\":\"horizontal\",\"ratio\":0.5,\"before\":{\"block_id\":\"a\"},\"after\":{\"block_id\":\"b\"}}},\"blocks\":[{\"block_id\":\"a\"},{\"block_id\":\"b\"}]}");
    defer core.destroy();
    const before = sent(core);
    // The menu's Float says no place.
    core.command("{\"op\":\"float\",\"block\":\"b\"}");
    try expectRequest(core, "session.float_block", "{\"session_id\":\"session:a\",\"block_id\":\"b\",\"bounds\":[0.15,0.15,0.7,0.7]}");
    try testing.expectEqual(before + 1, sent(core));
    // Each is answered before the next: a pane's second float is not sent while its first is on the way.
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), "{\"layer_id\":\"layer:f\"}");
    // A pane torn off by its handle (#573) says where its box starts: one request, with the usual size there.
    core.command("{\"op\":\"float\",\"block\":\"b\",\"x\":0.3,\"y\":0.021804}");
    try expectRequest(core, "session.float_block", "{\"session_id\":\"session:a\",\"block_id\":\"b\",\"bounds\":[0.3,0.021804,0.7,0.7]}");
    try testing.expectEqual(before + 2, sent(core));
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), "{\"layer_id\":\"layer:f\"}");
    // The app holds the place as a Float: its tail is not asked of the server.
    core.command("{\"op\":\"float\",\"block\":\"b\",\"x\":0.15000000596046448,\"y\":0.05000000074505806}");
    try expectRequest(core, "session.float_block", "{\"session_id\":\"session:a\",\"block_id\":\"b\",\"bounds\":[0.15,0.05,0.7,0.7]}");
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), "{\"layer_id\":\"layer:f\"}");
    // A place outside the window comes inside it: the server refuses a box that ends past 1.
    core.command("{\"op\":\"float\",\"block\":\"b\",\"x\":-1,\"y\":2}");
    try expectRequest(core, "session.float_block", "{\"session_id\":\"session:a\",\"block_id\":\"b\",\"bounds\":[0,0.30000000000000004,0.7,0.7]}");
    try testing.expectEqual(before + 4, sent(core));
    try testing.expectEqual(0, recorder.errors.items.len);
    // Half a place is no command.
    core.command("{\"op\":\"float\",\"block\":\"b\",\"x\":0.2}");
    try testing.expectEqual(before + 4, sent(core));
    try testing.expectEqual(1, recorder.errors.items.len);
}

test "moveLayer sends the layer's new place with the size the server gave it" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    const before = sent(core);
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.1,\"y\":0.2}");
    try expectRequest(core, "session.resize_layer", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:f\",\"bounds\":[0.1,0.2,0.7,0.7]}");
    try testing.expectEqual(before + 1, sent(core));
    // The server answers it: a layer has one request on its way at a time (#571).
    try answer(core, try requestId(core, "session.resize_layer", "[0.1,0.2,0.7,0.7]"), "{\"revision\":2}");
    // The app holds a place as a Float: its tail is not asked of the server.
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.15000000596046448,\"y\":0.05000000074505806}");
    try expectRequest(core, "session.resize_layer", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:f\",\"bounds\":[0.15,0.05,0.7,0.7]}");
    try testing.expectEqual(before + 2, sent(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "moveLayer brings a place outside the window inside it" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    // The end of the room is 1 - 0.7 as a double holds it: the box then ends at 1, not past it.
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":-1,\"y\":2}");
    try expectRequest(core, "session.resize_layer", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:f\",\"bounds\":[0,0.30000000000000004,0.7,0.7]}");
    // The server answers it: a layer has one request on its way at a time (#571).
    try answer(core, try requestId(core, "session.resize_layer", "[0,0.30000000000000004,0.7,0.7]"), "{\"revision\":2}");
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.31,\"y\":0}");
    try expectRequest(core, "session.resize_layer", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:f\",\"bounds\":[0.30000000000000004,0,0.7,0.7]}");
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "moveLayer sends nothing for the place the layer is at, or a layer the view does not float" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b ++
        ",{\"kind\":\"floating\",\"layer_id\":\"layer:m\",\"state\":\"minimized\",\"bounds\":[0,0,0.5,0.5],\"layout\":{\"block_id\":\"m\"},\"blocks\":[{\"block_id\":\"m\"}]}" ++
        ",{\"kind\":\"floating\",\"layer_id\":\"layer:n\",\"layout\":{\"block_id\":\"n\"},\"blocks\":[{\"block_id\":\"n\"}]}");
    defer core.destroy();
    const before = sent(core);
    // Where it is, also as the Float the app holds of it.
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.15,\"y\":0.15}");
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.15000000596046448,\"y\":0.15000000596046448}");
    // The tiled layer, a minimized one, one the server gave no box, one that is gone, and no layer.
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:t\",\"x\":0,\"y\":0}");
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:m\",\"x\":0.2,\"y\":0.2}");
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:n\",\"x\":0.2,\"y\":0.2}");
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:gone\",\"x\":0,\"y\":0}");
    core.command("{\"op\":\"moveLayer\",\"layer\":\"\",\"x\":0,\"y\":0}");
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "moveLayer moves a layer with a split as one box, and the state names each pane's layer and box" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b ++
        ",{\"kind\":\"floating\",\"layer_id\":\"layer:s\",\"bounds\":[0.1,0.2,0.8,0.4]," ++
        "\"layout\":{\"rect\":[0.1,0.2,0.8,0.4],\"split\":{\"direction\":\"horizontal\",\"ratio\":0.5," ++
        "\"before\":{\"rect\":[0.1,0.2,0.4,0.4],\"block_id\":\"x\"},\"after\":{\"rect\":[0.5,0.2,0.4,0.4],\"block_id\":\"y\"}}}," ++
        "\"blocks\":[{\"block_id\":\"x\"},{\"block_id\":\"y\"}]}");
    defer core.destroy();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const windows = model.items(try recorder.lastValue(arena.allocator(), "windows"));
    const floating = model.items(model.get(windows[0], "floating"));
    try testing.expectEqual(3, floating.len);
    // A layer of one pane: the pane's box is the layer's, and is not said twice.
    try testing.expectEqualStrings("layer:f", model.str(model.get(floating[0], "layer")).?);
    try testing.expect(model.get(floating[0], "box") == null);
    for (floating[1..], [_]f64{ 0.1, 0.5 }) |half, x| {
        try testing.expectEqualStrings("layer:s", model.str(model.get(half, "layer")).?);
        try testing.expectApproxEqAbs(x, model.num(model.get(half, "x")).?, 1e-6);
        const box = model.items(model.get(half, "box"));
        try testing.expectEqual(4, box.len);
        for (box, [_]f64{ 0.1, 0.2, 0.8, 0.4 }) |got, want| try testing.expectApproxEqAbs(want, model.num(got).?, 1e-6);
    }
    // The move is the layer's: its own size, and its own room (1 - 0.8 as a double holds it).
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:s\",\"x\":0.5,\"y\":0}");
    try expectRequest(core, "session.resize_layer", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:s\",\"bounds\":[0.19999999999999996,0,0.8,0.4]}");
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "resizeLayer sends the layer's new size at the place the server gave it" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    const before = sent(core);
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.5,\"h\":0.4}");
    try expectRequest(core, "session.resize_layer", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:f\",\"bounds\":[0.15,0.15,0.5,0.4]}");
    try testing.expectEqual(before + 1, sent(core));
    // The server answers it: a layer has one request on its way at a time (#571).
    try answer(core, try requestId(core, "session.resize_layer", "[0.15,0.15,0.5,0.4]"), "{\"revision\":2}");
    // The app holds a size as a Float: its tail is not asked of the server.
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.6000000238418579,\"h\":0.25}");
    try expectRequest(core, "session.resize_layer", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:f\",\"bounds\":[0.15,0.15,0.6,0.25]}");
    try testing.expectEqual(before + 2, sent(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "resizeLayer keeps the box inside the window, and on the lines its edge snaps to" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    // Past the end edge, and the end as the app's Float holds it (0.85f): the box ends at 1, not past it.
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":3,\"h\":0.8500000238418579}");
    try expectRequest(core, "session.resize_layer", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:f\",\"bounds\":[0.15,0.15,0.85,0.85]}");
    // The server answers it: a layer has one request on its way at a time (#571).
    try answer(core, try requestId(core, "session.resize_layer", "[0.15,0.15,0.85,0.85]"), "{\"revision\":2}");
    // The middle line as the app's Float holds it (0.35f): the box ends at a half.
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.3499999940395355,\"h\":0.7}");
    try expectRequest(core, "session.resize_layer", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:f\",\"bounds\":[0.15,0.15,0.35,0.7]}");
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "resizeLayer sends nothing for the size the layer has, a size of nothing, or a layer the view does not float" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b ++
        ",{\"kind\":\"floating\",\"layer_id\":\"layer:m\",\"state\":\"minimized\",\"bounds\":[0,0,0.5,0.5],\"layout\":{\"block_id\":\"m\"},\"blocks\":[{\"block_id\":\"m\"}]}" ++
        ",{\"kind\":\"floating\",\"layer_id\":\"layer:n\",\"layout\":{\"block_id\":\"n\"},\"blocks\":[{\"block_id\":\"n\"}]}");
    defer core.destroy();
    const before = sent(core);
    // The size it has, also as the Float the app holds of it.
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.7,\"h\":0.7}");
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.699999988079071,\"h\":0.699999988079071}");
    // A size that tidies to none.
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.0000001,\"h\":0.5}");
    // The tiled layer, a minimized one, one the server gave no box, one that is gone, and no layer.
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:t\",\"w\":0.5,\"h\":0.5}");
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:m\",\"w\":0.2,\"h\":0.2}");
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:n\",\"w\":0.2,\"h\":0.2}");
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:gone\",\"w\":0.5,\"h\":0.5}");
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"\",\"w\":0.5,\"h\":0.5}");
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "resizeLayer resizes a layer with a split as one box" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b ++
        ",{\"kind\":\"floating\",\"layer_id\":\"layer:s\",\"bounds\":[0.1,0.2,0.8,0.4]," ++
        "\"layout\":{\"rect\":[0.1,0.2,0.8,0.4],\"split\":{\"direction\":\"horizontal\",\"ratio\":0.5," ++
        "\"before\":{\"rect\":[0.1,0.2,0.4,0.4],\"block_id\":\"x\"},\"after\":{\"rect\":[0.5,0.2,0.4,0.4],\"block_id\":\"y\"}}}," ++
        "\"blocks\":[{\"block_id\":\"x\"},{\"block_id\":\"y\"}]}");
    defer core.destroy();
    // The resize is the layer's: its own place, and its own room (1 - 0.1 and 1 - 0.2 as a double holds them).
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:s\",\"w\":0.6,\"h\":2}");
    try expectRequest(core, "session.resize_layer", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:s\",\"bounds\":[0.1,0.2,0.6,0.8]}");
    // The server answers it: a layer has one request on its way at a time (#571).
    try answer(core, try requestId(core, "session.resize_layer", "[0.1,0.2,0.6,0.8]"), "{\"revision\":2}");
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:s\",\"w\":2,\"h\":0.4}");
    try expectRequest(core, "session.resize_layer", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:s\",\"bounds\":[0.1,0.2,0.9,0.4]}");
    try testing.expectEqual(0, recorder.errors.items.len);
}

/// The floating layer `layer:f` of pane `b` with `bounds` (the text between its brackets).
fn floatF(comptime bounds: []const u8) []const u8 {
    return "{\"kind\":\"floating\",\"layer_id\":\"layer:f\",\"bounds\":[" ++ bounds ++ "],\"layout\":{\"block_id\":\"b\"},\"blocks\":[{\"block_id\":\"b\"}]}";
}

/// The server tells of `revision` of `session:a`, and the core reads the view: one tab `w` made of `layers`.
fn floatViewAt(core: *Core, comptime revision: []const u8, comptime layers: []const u8) !void {
    try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":" ++ revision ++ "}");
    try answer(core, (try pendingId(core, .view)) orelse return error.NoViewRequest, "{\"session_id\":\"session:a\",\"revision\":" ++ revision ++ ",\"windows\":[{\"window_id\":\"w\",\"layers\":[" ++ layers ++ "]}]}");
}

/// How many layers the core keeps a box of: one asked and not yet shown, or one whose answer has not come.
fn askedBoxes(core: *Core) usize {
    core.lock.lock();
    defer core.lock.unlock();
    return core.asked.count();
}

const move_f = "{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.05,\"y\":0.25}";
const resize_f = "{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.5,\"h\":0.4}";
const resize_layer = "session.resize_layer";

/// The newest `session.resize_layer` queued gives `layer:f` these `bounds` (the text between their brackets).
fn expectBoxF(core: *Core, comptime bounds: []const u8) !void {
    try expectRequest(core, resize_layer, "{\"session_id\":\"session:a\",\"layer_id\":\"layer:f\",\"bounds\":[" ++ bounds ++ "]}");
}

/// The server answers the `session.resize_layer` that asked `bounds` (with their brackets).
fn answerBox(core: *Core, bounds: []const u8, payload: []const u8) !void {
    try answer(core, try requestId(core, resize_layer, bounds), payload);
}

/// `layer:f`'s request has been on its way for `ms`.
fn ageBoxF(core: *Core, ms: i64) void {
    core.lock.lock();
    defer core.lock.unlock();
    core.asked.getPtr("layer:f").?.wait.sent_ms -= ms;
}

test "a resize let go before a move's answer waits for it, and keeps the place the move asked (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    try expectBoxF(core, "0.05,0.25,0.7,0.7");
    // The server takes two requests that reach it together in either order (the later one first in 170 of 200
    // pairs, Rex 1.0.0-snapshot.2913), and the earlier one's box would then be the layer's. So the resize waits.
    core.command(resize_f);
    try testing.expectEqual(1, queued(core, resize_layer));
    // The move is answered: the resize goes now, with the place the move asked and not the one the view still has.
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
    try testing.expectEqual(2, queued(core, resize_layer));
    try expectBoxF(core, "0.05,0.25,0.5,0.4");
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a move let go before a resize's answer waits for it, and keeps the size the resize asked (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(resize_f);
    try expectBoxF(core, "0.15,0.15,0.5,0.4");
    core.command(move_f);
    try testing.expectEqual(1, queued(core, resize_layer));
    try answerBox(core, "[0.15,0.15,0.5,0.4]", "{\"revision\":2}");
    try testing.expectEqual(2, queued(core, resize_layer));
    try expectBoxF(core, "0.05,0.25,0.5,0.4");
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "of the boxes let go while a request of a layer is on its way, the last alone is asked, when the answer comes (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    // Each builds on the one before it, and none is sent.
    core.command(resize_f);
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.2,\"y\":0.2}");
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.3,\"h\":0.3}");
    try testing.expectEqual(1, queued(core, resize_layer));
    try testing.expectEqual(1, askedBoxes(core));
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
    try testing.expectEqual(2, queued(core, resize_layer));
    try expectBoxF(core, "0.2,0.2,0.3,0.3");
    // Nothing waits behind that one: its answer sends nothing, and its view ends what is kept.
    try answerBox(core, "[0.2,0.2,0.3,0.3]", "{\"revision\":3}");
    try testing.expectEqual(2, queued(core, resize_layer));
    try testing.expectEqual(1, askedBoxes(core));
    try floatViewAt(core, "3", stash_tiled_a ++ "," ++ comptime floatF("0.2,0.2,0.3,0.3"));
    try testing.expectEqual(2, queued(core, resize_layer));
    try testing.expectEqual(0, askedBoxes(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a box asked of a layer is what its next request builds on until a view is as new as its answer (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    try testing.expectEqual(0, askedBoxes(core));
    core.command(move_f);
    try testing.expectEqual(1, askedBoxes(core));
    // The server took it at revision 2, and the held view is at 1: the box is kept.
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
    try testing.expectEqual(1, askedBoxes(core));
    // No request of the layer is on its way: the next one goes at once.
    core.command(resize_f);
    try expectBoxF(core, "0.05,0.25,0.5,0.4");
    try answerBox(core, "[0.05,0.25,0.5,0.4]", "{\"revision\":3}");
    // The view of the move alone is older than the resize's answer: the size asked is still the one to build on.
    try floatViewAt(core, "2", stash_tiled_a ++ "," ++ comptime floatF("0.05,0.25,0.7,0.7"));
    try testing.expectEqual(1, askedBoxes(core));
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.2,\"y\":0.2}");
    try expectBoxF(core, "0.2,0.2,0.5,0.4");
    try answerBox(core, "[0.2,0.2,0.5,0.4]", "{\"revision\":4}");
    // A view as new as the last answer shows the box: nothing is kept, and the view is built on again.
    try floatViewAt(core, "4", stash_tiled_a ++ "," ++ comptime floatF("0.2,0.2,0.5,0.4"));
    try testing.expectEqual(0, askedBoxes(core));
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.3,\"h\":0.3}");
    try expectBoxF(core, "0.2,0.2,0.3,0.3");
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a view does not send the box that waits behind a request, whatever it shows: the answer does (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    core.command(resize_f);
    // The move's view comes before its answer. A view tells of no request: another client may have given the layer
    // that box, with the move still on its way to the server.
    try floatViewAt(core, "2", stash_tiled_a ++ "," ++ comptime floatF("0.05,0.25,0.7,0.7"));
    try testing.expectEqual(1, queued(core, resize_layer));
    try testing.expectEqual(1, askedBoxes(core));
    // The answer names the revision the view is at: the resize goes, and is the one waited for now.
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
    try expectBoxF(core, "0.05,0.25,0.5,0.4");
    try testing.expectEqual(2, queued(core, resize_layer));
    try testing.expectEqual(1, askedBoxes(core));
    // And a view of the first box does not end the wait for the second's answer: a move then waits behind it.
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.2,\"y\":0.2}");
    try testing.expectEqual(2, queued(core, resize_layer));
    try answerBox(core, "[0.05,0.25,0.5,0.4]", "{\"revision\":3}");
    try expectBoxF(core, "0.2,0.2,0.5,0.4");
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a move back to the place the view has waits while another place is on its way, and a place asked already is no request (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    const before = sent(core);
    core.command(move_f);
    // The same place again: it is asked already.
    core.command(move_f);
    try testing.expectEqual(before + 1, sent(core));
    // Back where the view still has the layer: the server is on its way elsewhere, so this is a move. It waits.
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.15,\"y\":0.15}");
    try testing.expectEqual(before + 1, sent(core));
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
    try expectBoxF(core, "0.15,0.15,0.7,0.7");
    try testing.expectEqual(before + 2, sent(core));
    // So for a size.
    core.command(resize_f);
    core.command(resize_f);
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.7,\"h\":0.7}");
    try testing.expectEqual(before + 2, sent(core));
    // The size let go last is the one on its way: nothing waits any more, and the answer sends nothing.
    try answerBox(core, "[0.15,0.15,0.7,0.7]", "{\"revision\":3}");
    try testing.expectEqual(before + 2, sent(core));
    try testing.expectEqual(1, askedBoxes(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a box that waited and was then let go as the one on its way is not asked twice (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.2,\"y\":0.2}");
    // Back to the place that is on its way: the server is about to have it.
    core.command(move_f);
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
    try testing.expectEqual(1, queued(core, resize_layer));
    // The box kept is the answered one: a resize builds on it, and goes at once.
    core.command(resize_f);
    try expectBoxF(core, "0.05,0.25,0.5,0.4");
    try testing.expectEqual(2, queued(core, resize_layer));
}

test "a box the server refused is not kept, and the one that waited behind it is asked as it is (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    try answerError(core, try requestId(core, resize_layer, "[0.05,0.25,0.7,0.7]"), "bad_request");
    try testing.expectEqual(0, askedBoxes(core));
    try testing.expectEqual(1, recorder.errors.items.len);
    // The layer is where the view has it.
    core.command(resize_f);
    try expectBoxF(core, "0.15,0.15,0.5,0.4");
    // A refusal is an answer: the move that waited goes now, as it was let go.
    core.command(move_f);
    try testing.expectEqual(2, queued(core, resize_layer));
    try answerError(core, try requestId(core, resize_layer, "[0.15,0.15,0.5,0.4]"), "bad_request");
    try testing.expectEqual(2, recorder.errors.items.len);
    try testing.expectEqual(3, queued(core, resize_layer));
    try expectBoxF(core, "0.05,0.25,0.5,0.4");
    try testing.expectEqual(1, askedBoxes(core));
}

test "a box is not kept past an answer that names no revision, or one the held view is as new as (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{}");
    try testing.expectEqual(0, askedBoxes(core));
    // The view comes before the answer: the box waits for the answer, which the view is as new as.
    core.command(resize_f);
    try floatViewAt(core, "2", stash_tiled_a ++ "," ++ comptime floatF("0.15,0.15,0.5,0.4"));
    try testing.expectEqual(1, askedBoxes(core));
    try answerBox(core, "[0.15,0.15,0.5,0.4]", "{\"revision\":2}");
    try testing.expectEqual(0, askedBoxes(core));
    // The server had the box already (another client gave it): its answer names the revision the view is at, and no view follows.
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.3,\"y\":0.3}");
    try answerBox(core, "[0.3,0.3,0.5,0.4]", "{\"revision\":2}");
    try testing.expectEqual(0, askedBoxes(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "another client's box does not change the one that waits; in a view as new as the answer it is the one built on (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    core.command(resize_f);
    // Another client's box, which the server took before this device's move: the view shows it, and the server is
    // still on its way to the place asked. The resize waits on, as it was let go.
    try floatViewAt(core, "2", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.1,0.6,0.6"));
    try testing.expectEqual(1, queued(core, resize_layer));
    try testing.expectEqual(1, askedBoxes(core));
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":3}");
    try expectBoxF(core, "0.05,0.25,0.5,0.4");
    try answerBox(core, "[0.05,0.25,0.5,0.4]", "{\"revision\":4}");
    // Another client's box after this device's: the view is newer than the answer, and its box is the layer's.
    try floatViewAt(core, "5", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.1,0.6,0.6"));
    try testing.expectEqual(0, askedBoxes(core));
    core.command(resize_f);
    try expectBoxF(core, "0.3,0.1,0.5,0.4");
    try testing.expectEqual(0, recorder.errors.items.len);
}

const float_f_minimized = "{\"kind\":\"floating\",\"layer_id\":\"layer:f\",\"state\":\"minimized\",\"bounds\":[0.15,0.15,0.7,0.7],\"layout\":{\"block_id\":\"b\"},\"blocks\":[{\"block_id\":\"b\"}]}";

test "a view that floats the layer no more ends the box that waits and the box whose answer came, not the wait for an answer (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    core.command(resize_f);
    // Another client minimized the layer: the resize that waited is no request any more. The move is still on its way.
    try floatViewAt(core, "2", stash_tiled_a ++ "," ++ float_f_minimized);
    try testing.expectEqual(1, askedBoxes(core));
    // It is back, and the move is answered: the resize was dropped when the layer went, and is not asked now.
    try floatViewAt(core, "3", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.1,0.6,0.6"));
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":4}");
    try testing.expectEqual(1, queued(core, resize_layer));
    try testing.expectEqual(1, askedBoxes(core));
    try floatViewAt(core, "4", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.1,0.6,0.6"));
    try testing.expectEqual(0, askedBoxes(core));
    // A move again, not answered while the layer goes and comes back: a resize waits behind it, as any does.
    core.command(move_f);
    try testing.expectEqual(2, queued(core, resize_layer));
    try floatViewAt(core, "5", stash_tiled_a ++ "," ++ float_f_minimized);
    try floatViewAt(core, "6", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.1,0.6,0.6"));
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.4,\"h\":0.4}");
    try testing.expectEqual(2, queued(core, resize_layer));
    // Minimized again: that one is dropped too, and the answer to the move sends nothing and leaves nothing.
    try floatViewAt(core, "7", stash_tiled_a ++ "," ++ float_f_minimized);
    try answerBox(core, "[0.05,0.25,0.6,0.6]", "{\"revision\":9}");
    try testing.expectEqual(2, queued(core, resize_layer));
    try testing.expectEqual(0, askedBoxes(core));
    // Back again: the view's box is built on, and the request goes at once.
    try floatViewAt(core, "10", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.1,0.6,0.6"));
    core.command(resize_f);
    try expectBoxF(core, "0.3,0.1,0.5,0.4");
    try testing.expectEqual(3, queued(core, resize_layer));
    // A box whose answer came, and which waits for its view, goes with a layer that is gone.
    try answerBox(core, "[0.3,0.1,0.5,0.4]", "{\"revision\":20}");
    try testing.expectEqual(1, askedBoxes(core));
    try floatViewAt(core, "11", stash_tiled_a);
    try testing.expectEqual(0, askedBoxes(core));
    // And with one the server gives no box: a layer with a split whose panes alone have a place.
    try floatViewAt(core, "12", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.1,0.6,0.6"));
    core.command(move_f);
    try answerBox(core, "[0.05,0.25,0.6,0.6]", "{\"revision\":30}");
    try testing.expectEqual(1, askedBoxes(core));
    try floatViewAt(core, "13", stash_tiled_a ++ ",{\"kind\":\"floating\",\"layer_id\":\"layer:f\",\"layout\":{\"split\":{\"direction\":\"horizontal\",\"ratio\":0.5," ++
        "\"before\":{\"block_id\":\"b\",\"rect\":[0.1,0.1,0.3,0.6]},\"after\":{\"block_id\":\"c\",\"rect\":[0.4,0.1,0.3,0.6]}}},\"blocks\":[{\"block_id\":\"b\"},{\"block_id\":\"c\"}]}");
    try testing.expect(draws(core, "layer:f"));
    try testing.expectEqual(0, askedBoxes(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

/// Whether the held view has a pane of the floating layer `layer`.
fn draws(core: *Core, layer: []const u8) bool {
    core.lock.lock();
    defer core.lock.unlock();
    const view = core.view orelse return false;
    for (view.windows) |w| for (w.floating) |f| {
        if (std.mem.eql(u8, f.layer, layer)) return true;
    };
    return false;
}

test "the box that waits is dropped with the session, the box asked kept for a view of it, and the answer waited for there and back (#571, #618)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    // A box whose answer came, and which waits for its view: the app shows no session any more, and it is kept for
    // a view of session:a (#618).
    core.command(move_f);
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
    try testing.expectEqual(1, askedBoxes(core));
    core.command("{\"op\":\"park\"}");
    try testing.expectEqual(1, askedBoxes(core));
    // Shown again, from the view the core held, which is older than the answer: the layer is drawn where that view
    // has it, and the next request builds on the box the move asked.
    core.selectSession("session:a");
    try testing.expect(draws(core, "layer:f"));
    // A request on its way and one behind it: another session is shown. The one behind is dropped.
    core.command(resize_f);
    try expectBoxF(core, "0.05,0.25,0.5,0.4");
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.2,\"y\":0.2}");
    try testing.expectEqual(2, queued(core, resize_layer));
    core.selectSession("session:b");
    try testing.expectEqual(1, askedBoxes(core));
    // Back, and the answer comes: the move that waited went with the session, and is not asked now.
    core.selectSession("session:a");
    try testing.expect(draws(core, "layer:f"));
    try answerBox(core, "[0.05,0.25,0.5,0.4]", "{\"revision\":3}");
    try testing.expectEqual(2, queued(core, resize_layer));
    // A request on its way, there and back before its answer: it is still on its way to the server, so a move waits behind it.
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.4,\"h\":0.4}");
    try expectBoxF(core, "0.05,0.25,0.4,0.4");
    core.selectSession("session:b");
    core.selectSession("session:a");
    try testing.expect(draws(core, "layer:f"));
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.3,\"y\":0.3}");
    try testing.expectEqual(3, queued(core, resize_layer));
    try answerBox(core, "[0.05,0.25,0.4,0.4]", "{\"revision\":4}");
    try expectBoxF(core, "0.3,0.3,0.4,0.4");
    try testing.expectEqual(4, queued(core, resize_layer));
    // Its answer comes while another session is shown: the resize that waited behind it was dropped with the session,
    // and the box asked is kept for a view of session:a (#618).
    core.command(resize_f);
    core.selectSession("session:b");
    try testing.expectEqual(1, askedBoxes(core));
    try answerBox(core, "[0.3,0.3,0.4,0.4]", "{\"revision\":5}");
    try testing.expectEqual(4, queued(core, resize_layer));
    try testing.expectEqual(1, askedBoxes(core));
    // Back on the older view, a resize keeps the place that box asked.
    core.selectSession("session:a");
    core.command(resize_f);
    try expectBoxF(core, "0.3,0.3,0.5,0.4");
    try testing.expectEqual(5, queued(core, resize_layer));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a layer waits for the answer to its own request, not for another layer's (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b ++
        ",{\"kind\":\"floating\",\"layer_id\":\"layer:g\",\"bounds\":[0.2,0.2,0.4,0.4],\"layout\":{\"block_id\":\"c\"},\"blocks\":[{\"block_id\":\"c\"}]}");
    defer core.destroy();
    core.command(move_f);
    // Another layer's request goes at once: the two are not one layer's.
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:g\",\"x\":0.1,\"y\":0.1}");
    try expectRequest(core, resize_layer, "{\"session_id\":\"session:a\",\"layer_id\":\"layer:g\",\"bounds\":[0.1,0.1,0.4,0.4]}");
    try testing.expectEqual(2, queued(core, resize_layer));
    try testing.expectEqual(2, askedBoxes(core));
    core.command(resize_f);
    // Its answer is not the first layer's: the resize waits on.
    try answerBox(core, "[0.1,0.1,0.4,0.4]", "{\"revision\":2}");
    try testing.expectEqual(2, queued(core, resize_layer));
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":3}");
    try expectBoxF(core, "0.05,0.25,0.5,0.4");
    try testing.expectEqual(3, queued(core, resize_layer));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "an answer that has not come while a silent link would have been dropped is waited for no more (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    core.command(resize_f);
    // Almost that long: a move still waits behind the request.
    ageBoxF(core, core_mod.link_dead_ms - 5_000);
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.2,\"y\":0.2}");
    try testing.expectEqual(1, queued(core, resize_layer));
    try testing.expectEqual(1, askedBoxes(core));
    // That long, on a link that still talks: the server answers every request, so this answer is lost. What waited
    // goes with it (the screen went back to the server's box when it was counted as lost, #675), and the next box builds
    // on the view and goes.
    ageBoxF(core, 5_000);
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.3,\"y\":0.3}");
    try expectBoxF(core, "0.3,0.3,0.7,0.7");
    try testing.expectEqual(2, queued(core, resize_layer));
    // The lost answer, should it come after all, is of no request the core waits for.
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
    try testing.expectEqual(2, queued(core, resize_layer));
    try testing.expectEqual(1, askedBoxes(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "an answer that comes after all, when it was waited for no more, sends no box that waited (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    core.command(resize_f);
    try testing.expectEqual(1, queued(core, resize_layer));
    // The move's answer is 60 s late, and no move or resize of the layer came meanwhile.
    ageBoxF(core, core_mod.link_dead_ms + 10_000);
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
    // The resize let go a minute ago is not asked now: the screen has shown the server's box since.
    try testing.expectEqual(1, queued(core, resize_layer));
    // The answer itself is taken as any: the move is the layer's box, and the next request builds on it, not on the
    // view that is older, and not on the size that was dropped.
    try testing.expectEqual(1, askedBoxes(core));
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.6,\"h\":0.7}");
    try expectBoxF(core, "0.05,0.25,0.6,0.7");
    try testing.expectEqual(2, queued(core, resize_layer));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "the request a box that waited goes out as is timed from when it went, not from the request before it (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    core.command(resize_f);
    // The move's answer comes late, but while it is waited for: the resize goes now.
    ageBoxF(core, core_mod.link_dead_ms - 1_000);
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
    try expectBoxF(core, "0.05,0.25,0.5,0.4");
    // Two seconds on, the resize is not lost: a move waits behind it.
    ageBoxF(core, 2_000);
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.2,\"y\":0.2}");
    try testing.expectEqual(2, queued(core, resize_layer));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a box is not kept past the link it was asked on (#571)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    core.command(resize_f);
    try testing.expectEqual(1, askedBoxes(core));
    // The link drops: the server may never have had the move, and its answer comes no more. The resize that waited
    // goes with it: nothing is asked again on the next link, as nothing else is.
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    try testing.expectEqual(0, askedBoxes(core));
}

test "a pane floated at a place keeps no box: its layer is moved and resized from the view that first shows it (#573)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command("{\"op\":\"float\",\"block\":\"b\",\"x\":0.3,\"y\":0.021804}");
    try expectRequest(core, "session.float_block", "{\"session_id\":\"session:a\",\"block_id\":\"b\",\"bounds\":[0.3,0.021804,0.7,0.7]}");
    // The new layer has no id before the server names it: no box is kept for it, under any name.
    try testing.expectEqual(0, askedBoxes(core));
    const before = sent(core);
    // Nor can it be moved or resized yet, whatever the app says: the held view floats no such layer.
    core.command(move_f);
    core.command(resize_f);
    try testing.expectEqual(before, sent(core));
    // The answer names the layer, and the view is still the old one: nothing changes.
    try answer(core, try requestId(core, "session.float_block", "[0.3,0.021804,0.7,0.7]"), "{\"layer_id\":\"layer:f\",\"revision\":2}");
    try testing.expectEqual(0, askedBoxes(core));
    core.command(move_f);
    core.command(resize_f);
    try testing.expectEqual(before, sent(core));
    // The view shows the layer where the pane was let go: its first resize keeps that place, its first move its size.
    try floatViewAt(core, "2", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.021804,0.7,0.7"));
    const shown = sent(core);
    core.command(resize_f);
    try expectRequest(core, resize_layer, "{\"session_id\":\"session:a\",\"layer_id\":\"layer:f\",\"bounds\":[0.3,0.021804,0.5,0.4]}");
    // And from there it is a layer as any other: the server took the size, the view is still the older one, and the
    // move then builds on the size asked (#571).
    try answer(core, try requestId(core, resize_layer, "[0.3,0.021804,0.5,0.4]"), "{\"revision\":3}");
    core.command(move_f);
    try expectRequest(core, resize_layer, "{\"session_id\":\"session:a\",\"layer_id\":\"layer:f\",\"bounds\":[0.05,0.25,0.5,0.4]}");
    try testing.expectEqual(shown + 2, sent(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

/// How many panes the core notes as asked to float and not yet shown so.
fn floatingNoted(core: *Core) usize {
    core.lock.lock();
    defer core.lock.unlock();
    return core.floating.count();
}

const float_b = "{\"op\":\"float\",\"block\":\"b\"}";
const float_b_at = "{\"op\":\"float\",\"block\":\"b\",\"x\":0.3,\"y\":0.021804}";
const float_block = "session.float_block";
const floated_b = "{\"layer_id\":\"layer:f\",\"revision\":2}";

test "a pane asked to float is asked for no second time until a view is as new as the answer (#573)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(float_b_at);
    const once = sent(core);
    // The app has the pane tiled still and its menu offers Float: neither way sends a request the server refuses.
    core.command(float_b);
    core.command(float_b_at);
    try testing.expectEqual(once, sent(core));
    // Another pane's float is its own.
    core.command("{\"op\":\"float\",\"block\":\"a\"}");
    try expectRequest(core, float_block, "{\"session_id\":\"session:a\",\"block_id\":\"a\",\"bounds\":[0.15,0.15,0.7,0.7]}");
    try testing.expectEqual(once + 1, sent(core));
    // The server took it, and the view is the older one still.
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), floated_b);
    core.command(float_b);
    try testing.expectEqual(once + 1, sent(core));
    try testing.expectEqual(2, floatingNoted(core));
    // The view floats the pane: nothing is noted of it. The other pane's answer is still to come.
    try floatViewAt(core, "2", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.021804,0.7,0.7"));
    try testing.expectEqual(1, floatingNoted(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a pane is asked to float again once its first float is over another way (#573)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    // Refused: the error is told, and the pane may be asked again.
    core.command(float_b_at);
    try answerError(core, try requestId(core, float_block, "\"block_id\":\"b\""), "bad_request");
    try testing.expectEqual(0, floatingNoted(core));
    try testing.expectEqual(1, recorder.errors.items.len);
    var before = sent(core);
    core.command(float_b);
    try testing.expectEqual(before + 1, sent(core));
    // Taken, and a view as new as the answer tiles the pane all the same (another client docked it back).
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), floated_b);
    try testing.expectEqual(1, floatingNoted(core));
    try floatViewAt(core, "2", stash_tiled_ab);
    try testing.expectEqual(0, floatingNoted(core));
    before = sent(core);
    core.command(float_b);
    try testing.expectEqual(before + 1, sent(core));
    // An answer that names no revision tells of no view to wait for.
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), "{\"layer_id\":\"layer:f\"}");
    try testing.expectEqual(0, floatingNoted(core));
}

test "a pane asked to float is noted no longer than its view and its link (#573)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    // A view of something else comes before the answer: the pane is tiled in it, and stays noted.
    core.command(float_b_at);
    try floatViewAt(core, "3", stash_tiled_ab);
    try testing.expectEqual(1, floatingNoted(core));
    // The answer is older than the held view, which tiles the pane: no view to come shows it floating.
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), floated_b);
    try testing.expectEqual(0, floatingNoted(core));
    // The view floats the pane before the answer comes: the request is on its way still, and its answer ends the note.
    core.command(float_b_at);
    try testing.expectEqual(1, floatingNoted(core));
    const late = try requestId(core, float_block, "\"block_id\":\"b\"");
    try floatViewAt(core, "4", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.021804,0.7,0.7"));
    try testing.expectEqual(1, floatingNoted(core));
    // Of a pane the held view does not tile nothing is kept, whatever revision the answer names.
    try answer(core, late, "{\"layer_id\":\"layer:f\",\"revision\":9}");
    try testing.expectEqual(0, floatingNoted(core));
    // The link drops: the answer comes no more.
    try floatViewAt(core, "5", stash_tiled_ab);
    core.command(float_b_at);
    try testing.expectEqual(1, floatingNoted(core));
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    try testing.expectEqual(0, floatingNoted(core));
}

test "a pane whose float was answered stays noted while no session is shown, until a view of its session (#573, #607)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(float_b_at);
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), floated_b);
    try testing.expectEqual(1, floatingNoted(core));
    // The app shows no session any more: no view says the pane floats, and the session's view held on the way back may not.
    core.command("{\"op\":\"park\"}");
    try testing.expectEqual(1, floatingNoted(core));
    core.selectSession("session:a");
    try floatViewAt(core, "2", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.021804,0.7,0.7"));
    try testing.expectEqual(0, floatingNoted(core));
}

/// The float of pane `b` has been on its way for `ms`.
fn ageFloatB(core: *Core, ms: i64) void {
    core.lock.lock();
    defer core.lock.unlock();
    core.floating.getPtr("b").?.wait.sent_ms -= ms;
}

const minimize_b = "{\"op\":\"minimizePane\",\"block\":\"b\"}";

test "a float whose answer has not come while a silent link would have been dropped is waited for no more (#597)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(float_b_at);
    // Views of other changes keep coming, and each tiles the pane: the link talks, and the answer does not come.
    try floatViewAt(core, "2", stash_tiled_ab);
    try floatViewAt(core, "3", stash_tiled_ab);
    // Almost that long: the pane is asked already, by its menu and by its handle.
    ageFloatB(core, core_mod.link_dead_ms - 5_000);
    core.command(float_b);
    core.command(float_b_at);
    try testing.expectEqual(1, queuedFor(core, float_block, "b"));
    // That long: the server answers every request, so this answer is lost, and the pane is asked again.
    ageFloatB(core, 5_000);
    core.command(float_b);
    try testing.expectEqual(2, queuedFor(core, float_block, "b"));
    try testing.expectEqual(1, floatingNoted(core));
    // The second request is timed from when it went.
    core.command(float_b);
    try testing.expectEqual(2, queuedFor(core, float_block, "b"));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "the late answer to a pane's earlier float does not end the note of its later one (#597)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(float_b_at);
    const first = try requestId(core, float_block, "\"block_id\":\"b\"");
    ageFloatB(core, core_mod.link_dead_ms);
    core.command(float_b);
    const second = try requestId(core, float_block, "\"block_id\":\"b\"");
    try testing.expect(first != second);
    // The first answer comes after all. It is not the answer the pane waits for: a third request would be refused.
    try answer(core, first, floated_b);
    try testing.expectEqual(1, floatingNoted(core));
    core.command(float_b);
    try testing.expectEqual(2, queuedFor(core, float_block, "b"));
    // The second request's refusal is the one that ends the note.
    try answerError(core, second, "bad_request");
    try testing.expectEqual(0, floatingNoted(core));
    core.command(float_b);
    try testing.expectEqual(3, queuedFor(core, float_block, "b"));
}

test "a float on its way is waited for there and back: the pane is not asked again in the session's older view (#597)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(float_b_at);
    const asked = try requestId(core, float_block, "\"block_id\":\"b\"");
    // No session is shown, then another one, then the first again from the view the core held, which tiles the pane.
    core.command("{\"op\":\"park\"}");
    try testing.expectEqual(1, floatingNoted(core));
    core.selectSession("session:b");
    try testing.expectEqual(1, floatingNoted(core));
    core.selectSession("session:a");
    core.command(float_b);
    core.command(float_b_at);
    try testing.expectEqual(1, queuedFor(core, float_block, "b"));
    // The answer comes there: the pane waits for the view that floats it, as if the session had been shown throughout.
    try answer(core, asked, floated_b);
    try testing.expectEqual(1, floatingNoted(core));
    try floatViewAt(core, "2", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.021804,0.7,0.7"));
    try testing.expectEqual(0, floatingNoted(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

/// A float of `b` in `session:a`, then `session:b` shown (its view tiles nothing), then the float's answer
/// (revision 2): what the core notes of the pane is still to be ended by a view of `session:a`.
fn floatAnsweredAway(core: *Core) !void {
    core.command(float_b_at);
    const asked = try requestId(core, float_block, "\"block_id\":\"b\"");
    core.selectSession("session:b");
    try answer(core, (try pendingId(core, .attach)).?, "{\"view\":{\"session_id\":\"session:b\",\"revision\":1,\"windows\":[]}}");
    try answer(core, asked, floated_b);
}

test "a float answered while another session is shown is not asked again on its session's older view (#607)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    // Another session's view is not the one to tell whether the pane floats: its revision is not this answer's.
    try floatAnsweredAway(core);
    try testing.expectEqual(1, floatingNoted(core));
    // Back on session:a before its follow read a newer view: the held view is revision 1, which tiles the pane.
    core.selectSession("session:a");
    try testing.expectEqual(1, heldRevision(core));
    core.command(float_b);
    core.command(float_b_at);
    core.command(minimize_b);
    try testing.expectEqual(1, queuedFor(core, float_block, "b"));
    try testing.expectEqual(0, recorder.errors.items.len);
    // The session's view as new as the answer ends the note, and a Float on a later view that tiles the pane again goes out.
    try floatViewAt(core, "2", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.021804,0.7,0.7"));
    try testing.expectEqual(0, floatingNoted(core));
    try floatViewAt(core, "3", stash_tiled_ab);
    core.command(float_b);
    try testing.expectEqual(2, queuedFor(core, float_block, "b"));
}

test "a float answered while another session is shown ends with the newer view its follow read meanwhile (#607)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    try floatAnsweredAway(core);
    try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":2}");
    try answer(core, try requestId(core, "session.view", "\"session_id\":\"session:a\""), "{\"session_id\":\"session:a\",\"revision\":2,\"windows\":[{\"window_id\":\"w\",\"layers\":[" ++ stash_tiled_a ++ "," ++ comptime floatF("0.3,0.021804,0.7,0.7") ++ "]}]}");
    core.selectSession("session:a");
    try testing.expectEqual(2, heldRevision(core));
    try testing.expectEqual(0, floatingNoted(core));
    // The view floats the pane: the app offers no Float for it, and nothing more went out.
    try testing.expectEqual(1, queuedFor(core, float_block, "b"));
}

test "a float answered away ends when its session's view tiles the pane no more, and when its session is gone (#607)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    {
        // The pane was closed meanwhile: the view held on the way back has it no more.
        const core = try stashView(&recorder, stash_tiled_ab);
        defer core.destroy();
        try floatAnsweredAway(core);
        try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":3}");
        try answer(core, try requestId(core, "session.view", "\"session_id\":\"session:a\""), "{\"session_id\":\"session:a\",\"revision\":3,\"windows\":[{\"window_id\":\"w\",\"layers\":[" ++ stash_tiled_a ++ "]}]}");
        core.selectSession("session:a");
        try testing.expectEqual(0, floatingNoted(core));
    }
    {
        // The session is destroyed before it is shown again.
        const core = try stashView(&recorder, stash_tiled_ab);
        defer core.destroy();
        try floatAnsweredAway(core);
        try sessionEvent(core, "session:a", "session_destroyed", "{}");
        try testing.expectEqual(0, floatingNoted(core));
    }
    {
        // The list has it no more (its destruction missed, or outside the fence).
        const core = try stashView(&recorder, stash_tiled_ab);
        defer core.destroy();
        try floatAnsweredAway(core);
        core.receive("{\"type\":\"event\",\"seq\":60,\"payload\":{\"type\":\"session_moved\",\"payload\":{\"session_id\":\"session:b\"}}}");
        try answer(core, (try pendingId(core, .list)) orelse return error.NoListRequest, "{\"sessions\":[{\"session_id\":\"session:b\",\"label\":\"b\"}]}");
        try testing.expectEqual(0, floatingNoted(core));
    }
}

test "a float answered away is no note for the pane once another session holds it: Float there goes out (#607)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    {
        // The pane's tab went to session:b meanwhile, and session:b tiles it: Float there is asked.
        const core = try stashView(&recorder, stash_tiled_ab);
        defer core.destroy();
        try floatAnsweredAway(core);
        try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":5}");
        try answer(core, (try pendingId(core, .view)) orelse return error.NoViewRequest, "{\"session_id\":\"session:b\",\"revision\":5,\"windows\":[{\"window_id\":\"w\",\"layers\":[" ++ stash_tiled_ab ++ "]}]}");
        try testing.expectEqual(0, floatingNoted(core));
        core.command(float_b);
        try testing.expectEqual(2, queuedFor(core, float_block, "b"));
        try testing.expectEqual(0, recorder.errors.items.len);
    }
    {
        // A note of session:a is not one of session:b: a Float asked in session:b is sent, and is noted there.
        const core = try stashView(&recorder, stash_tiled_ab);
        defer core.destroy();
        core.command(float_b_at);
        core.selectSession("session:b");
        try answer(core, (try pendingId(core, .attach)).?, "{\"view\":{\"session_id\":\"session:b\",\"revision\":5,\"windows\":[{\"window_id\":\"w\",\"layers\":[" ++ stash_tiled_ab ++ "]}]}}");
        core.command(float_b);
        try testing.expectEqual(2, queuedFor(core, float_block, "b"));
        core.command(float_b);
        try testing.expectEqual(2, queuedFor(core, float_block, "b"));
    }
}

test "the answer to a float that comes while no session is shown keeps the note until the session's own view (#607)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(float_b_at);
    core.command("{\"op\":\"park\"}");
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), "{\"layer_id\":\"layer:f\",\"revision\":9}");
    try testing.expectEqual(1, floatingNoted(core));
    core.selectSession("session:a");
    core.command(float_b);
    try testing.expectEqual(1, queuedFor(core, float_block, "b"));
    try floatViewAt(core, "9", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.021804,0.7,0.7"));
    try testing.expectEqual(0, floatingNoted(core));
}

test "a refused float, or one answered without a revision, ends while another session is shown (#607)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(float_b_at);
    core.selectSession("session:b");
    try answer(core, (try pendingId(core, .attach)).?, "{\"view\":{\"session_id\":\"session:b\",\"revision\":1,\"windows\":[]}}");
    try answerError(core, try requestId(core, float_block, "\"block_id\":\"b\""), "bad_request");
    try testing.expectEqual(0, floatingNoted(core));
    core.selectSession("session:a");
    core.command(float_b);
    try testing.expectEqual(2, queuedFor(core, float_block, "b"));
    core.selectSession("session:b");
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), "{\"layer_id\":\"layer:f\"}");
    try testing.expectEqual(0, floatingNoted(core));
}

/// `session:b` shown, with a view that floats nothing once it is attached: `session:a` is followed, and its view
/// held there is the one shown when it is selected again.
fn showSessionB(core: *Core) !void {
    core.selectSession("session:b");
    if (try pendingId(core, .attach)) |attach| try answer(core, attach, "{\"view\":{\"session_id\":\"session:b\",\"revision\":1,\"windows\":[]}}");
}

test "a move answered while another session is shown is what a resize builds on back on its session's older view (#618)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    try expectBoxF(core, "0.05,0.25,0.7,0.7");
    // Away before the answer, which comes there: the held view is session:b's, and does not float the layer.
    try showSessionB(core);
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
    // Back on session:a before its follow read a newer view: the held view is revision 1, with the layer where it was.
    core.selectSession("session:a");
    try testing.expectEqual(1, heldRevision(core));
    try testing.expect(draws(core, "layer:f"));
    // A resize then keeps the place the move asked, and not the one that view still has: the server would put the
    // layer back there.
    core.command(resize_f);
    try testing.expectEqual(2, queued(core, resize_layer));
    try expectBoxF(core, "0.05,0.25,0.5,0.4");
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a resize answered before another session is shown is what a move builds on back on its session's older view (#618)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(resize_f);
    try expectBoxF(core, "0.15,0.15,0.5,0.4");
    // Answered on session:a, whose view is older than the answer: the box waits for that view, and the user leaves.
    try answerBox(core, "[0.15,0.15,0.5,0.4]", "{\"revision\":2}");
    try showSessionB(core);
    core.selectSession("session:a");
    try testing.expectEqual(1, heldRevision(core));
    // A move then keeps the size the resize asked.
    core.command(move_f);
    try testing.expectEqual(2, queued(core, resize_layer));
    try expectBoxF(core, "0.05,0.25,0.5,0.4");
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a box answered while no session is shown is what the layer's next request builds on back on its session (#618)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    core.command("{\"op\":\"park\"}");
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
    core.selectSession("session:a");
    try testing.expectEqual(1, heldRevision(core));
    core.command(resize_f);
    try expectBoxF(core, "0.05,0.25,0.5,0.4");
    try testing.expectEqual(0, recorder.errors.items.len);
}

/// A move of `layer:f` in `session:a`, answered at revision 2 while `session:b` is shown: what the core keeps of the
/// layer is to be ended by what tells of `session:a`.
fn boxAnsweredAway(core: *Core) !void {
    core.command(move_f);
    try showSessionB(core);
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
}

test "a box answered away ends with a view of its session as new as the answer, or one that floats the layer no more (#618)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    {
        // The follow read the view of the move meanwhile: back on session:a, that view is built on.
        const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
        defer core.destroy();
        try boxAnsweredAway(core);
        try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":2}");
        try answer(core, try requestId(core, "session.view", "\"session_id\":\"session:a\""), "{\"session_id\":\"session:a\",\"revision\":2,\"windows\":[{\"window_id\":\"w\",\"layers\":[" ++ stash_tiled_a ++ "," ++ comptime floatF("0.3,0.3,0.6,0.6") ++ "]}]}");
        core.selectSession("session:a");
        try testing.expectEqual(2, heldRevision(core));
        try testing.expectEqual(0, askedBoxes(core));
        core.command(resize_f);
        try expectBoxF(core, "0.3,0.3,0.5,0.4");
    }
    {
        // Back on the older view, and then the view of the move: nothing is kept.
        const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
        defer core.destroy();
        try boxAnsweredAway(core);
        core.selectSession("session:a");
        try testing.expectEqual(1, askedBoxes(core));
        try floatViewAt(core, "2", stash_tiled_a ++ "," ++ comptime floatF("0.05,0.25,0.7,0.7"));
        try testing.expectEqual(0, askedBoxes(core));
    }
    {
        // The layer was closed meanwhile: the view held on the way back floats it no more.
        const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
        defer core.destroy();
        try boxAnsweredAway(core);
        try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":3}");
        try answer(core, try requestId(core, "session.view", "\"session_id\":\"session:a\""), "{\"session_id\":\"session:a\",\"revision\":3,\"windows\":[{\"window_id\":\"w\",\"layers\":[" ++ stash_tiled_a ++ "]}]}");
        core.selectSession("session:a");
        try testing.expectEqual(0, askedBoxes(core));
    }
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a box answered away ends with its session gone from the list (#618)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    {
        // The session is destroyed before it is shown again.
        const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
        defer core.destroy();
        try boxAnsweredAway(core);
        try testing.expectEqual(1, askedBoxes(core));
        try sessionEvent(core, "session:a", "session_destroyed", "{}");
        try testing.expectEqual(0, askedBoxes(core));
    }
    {
        // The list has it no more (its destruction missed, or outside the fence).
        const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
        defer core.destroy();
        try boxAnsweredAway(core);
        core.receive("{\"type\":\"event\",\"seq\":60,\"payload\":{\"type\":\"session_moved\",\"payload\":{\"session_id\":\"session:b\"}}}");
        try answer(core, (try pendingId(core, .list)) orelse return error.NoListRequest, "{\"sessions\":[{\"session_id\":\"session:b\",\"label\":\"b\"}]}");
        try testing.expectEqual(0, askedBoxes(core));
    }
    try testing.expectEqual(0, recorder.errors.items.len);
}

/// `session:b`'s view at `revision` has `layer:f` at `bounds`: the layer's tab went there from `session:a`.
fn layerWentToB(core: *Core, comptime revision: []const u8, comptime bounds: []const u8) !void {
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":" ++ revision ++ "}");
    try answer(core, (try pendingId(core, .view)) orelse return error.NoViewRequest, "{\"session_id\":\"session:b\",\"revision\":" ++ revision ++ ",\"windows\":[{\"window_id\":\"w\",\"layers\":[" ++ stash_tiled_a ++ "," ++ comptime floatF(bounds) ++ "]}]}");
}

test "a layer whose tab went to the session shown is moved and resized there, its request on its way waited for (#618)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    {
        // A move in session:a is on its way when the layer's tab shows up in session:b, which is shown.
        const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
        defer core.destroy();
        core.command(move_f);
        try showSessionB(core);
        try layerWentToB(core, "5", "0.15,0.15,0.7,0.7");
        // A resize there waits for the move's answer, as any request of the layer does, and keeps the place it asked.
        core.command(resize_f);
        try testing.expectEqual(1, queued(core, resize_layer));
        try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":6}");
        try testing.expectEqual(2, queued(core, resize_layer));
        try expectRequest(core, resize_layer, "{\"session_id\":\"session:b\",\"layer_id\":\"layer:f\",\"bounds\":[0.05,0.25,0.5,0.4]}");
        // Its answer is waited for by session:b's views, as a box asked in the session shown is.
        try answerBox(core, "[0.05,0.25,0.5,0.4]", "{\"revision\":7}");
        try testing.expectEqual(1, askedBoxes(core));
        core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.2,\"y\":0.2}");
        try expectRequest(core, resize_layer, "{\"session_id\":\"session:b\",\"layer_id\":\"layer:f\",\"bounds\":[0.2,0.2,0.5,0.4]}");
        try answerBox(core, "[0.2,0.2,0.5,0.4]", "{\"revision\":8}");
        try layerWentToB(core, "8", "0.2,0.2,0.5,0.4");
        try testing.expectEqual(0, askedBoxes(core));
        try testing.expectEqual(0, recorder.errors.items.len);
    }
    {
        // A move in session:a answered while session:b is shown, and then the tab goes there: the box of session:a
        // is over, and a move and a resize in session:b go at once, on session:b's view.
        const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
        defer core.destroy();
        try boxAnsweredAway(core);
        try testing.expectEqual(1, askedBoxes(core));
        try layerWentToB(core, "5", "0.3,0.3,0.6,0.6");
        try testing.expectEqual(0, askedBoxes(core));
        core.command(move_f);
        try expectRequest(core, resize_layer, "{\"session_id\":\"session:b\",\"layer_id\":\"layer:f\",\"bounds\":[0.05,0.25,0.6,0.6]}");
        try testing.expectEqual(2, queued(core, resize_layer));
        try testing.expectEqual(0, recorder.errors.items.len);
    }
    {
        // Revisions are each session's own: session:b's view ends the box of session:a however old it is next to
        // that box's answer, and the move there goes on session:b's view.
        const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
        defer core.destroy();
        core.command(move_f);
        try showSessionB(core);
        try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":9}");
        try layerWentToB(core, "3", "0.3,0.3,0.6,0.6");
        try testing.expectEqual(0, askedBoxes(core));
        core.command(move_f);
        try expectRequest(core, resize_layer, "{\"session_id\":\"session:b\",\"layer_id\":\"layer:f\",\"bounds\":[0.05,0.25,0.6,0.6]}");
        try testing.expectEqual(0, recorder.errors.items.len);
    }
}

test "a box refused, or answered without a revision, while another session is shown is kept no more (#618)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    try showSessionB(core);
    try answerError(core, try requestId(core, resize_layer, "[0.05,0.25,0.7,0.7]"), "bad_request");
    try testing.expectEqual(0, askedBoxes(core));
    core.selectSession("session:a");
    core.command(resize_f);
    try expectBoxF(core, "0.15,0.15,0.5,0.4");
    try showSessionB(core);
    try answerBox(core, "[0.15,0.15,0.5,0.4]", "{}");
    try testing.expectEqual(0, askedBoxes(core));
}

test "the box that waits behind a request is dropped away, and the answer that comes back on the session sends nothing (#618)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    core.command(resize_f);
    try showSessionB(core);
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
    try testing.expectEqual(1, queued(core, resize_layer));
    // The move asked is kept, not the resize that waited: back on session:a, a resize goes on the move's place.
    core.selectSession("session:a");
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.4,\"h\":0.4}");
    try expectBoxF(core, "0.05,0.25,0.4,0.4");
    try testing.expectEqual(0, recorder.errors.items.len);
}

/// One turn of the writer with nothing to send (`writerMain`), and the release of the lock that follows it: what
/// the turn changed is published, and nothing else is asked for. A message this client does not read stands in for
/// the release the writer makes after `.deliver`, which publishes only a state that changed.
fn writerTurn(core: *Core) core_mod.Watch {
    core.lock.lock();
    const step = core.watchLink(ds.nowMs(core.io));
    core.lock.unlock();
    chatter(core) catch unreachable;
    return step;
}

/// Where the state published last draws the pane `block` of tab `w` (`x,y,w,h`), and its layer's box: `box`, else
/// the pane's own.
const Drawn = struct { pane: [4]f64, layer: [4]f64 };

fn drawnPane(recorder: *Recorder, block: []const u8) !Drawn {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const root = try lastState(recorder, arena.allocator());
    for (model.items(model.get(root, "windows"))) |w| {
        if (!std.mem.eql(u8, model.str(model.get(w, "id")) orelse "", "w")) continue;
        for (model.items(model.get(w, "floating"))) |f| {
            if (!std.mem.eql(u8, model.str(model.get(f, "block")) orelse "", block)) continue;
            var own: [4]f64 = undefined;
            inline for (.{ "x", "y", "w", "h" }, 0..) |name, i| own[i] = model.num(model.get(f, name)) orelse return error.NoPlace;
            var layer = own;
            const box = model.items(model.get(f, "box"));
            if (box.len == 4) for (box, 0..) |v, i| {
                layer[i] = model.num(v) orelse return error.NoPlace;
            };
            return .{ .pane = own, .layer = layer };
        }
    }
    return error.NotDrawn;
}

/// The state published last draws `layer:f`, a layer of pane `b` alone, at `want`.
fn expectDrawnF(recorder: *Recorder, want: [4]f64) !void {
    const drawn = try drawnPane(recorder, "b");
    for (want, drawn.layer) |w, d| try testing.expectApproxEqAbs(w, d, 1e-6);
    for (want, drawn.pane) |w, d| try testing.expectApproxEqAbs(w, d, 1e-6);
}

test "back on its session's older view, a layer is drawn at the box a move answered away asked, and its view changes nothing (#675)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    try showSessionB(core);
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
    core.selectSession("session:a");
    try testing.expectEqual(1, heldRevision(core));
    // The view held is the follow's, with the layer at 0.15,0.15: the layer is drawn where the move put it.
    try expectDrawnF(&recorder, .{ 0.05, 0.25, 0.7, 0.7 });
    // The resize right away grows it from there, and it is drawn so while its request is on its way.
    core.command(resize_f);
    try expectBoxF(core, "0.05,0.25,0.5,0.4");
    try expectDrawnF(&recorder, .{ 0.05, 0.25, 0.5, 0.4 });
    // Answered, and then the view of it: the state draws the same box, and is published no more for it.
    try answerBox(core, "[0.05,0.25,0.5,0.4]", "{\"revision\":3}");
    try expectDrawnF(&recorder, .{ 0.05, 0.25, 0.5, 0.4 });
    try floatViewAt(core, "3", stash_tiled_a ++ "," ++ comptime floatF("0.05,0.25,0.5,0.4"));
    try testing.expectEqual(0, askedBoxes(core));
    try expectDrawnF(&recorder, .{ 0.05, 0.25, 0.5, 0.4 });
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "back on its session's older view, a layer is drawn at the size a resize asked before leaving, and a move keeps it (#675)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(resize_f);
    try answerBox(core, "[0.15,0.15,0.5,0.4]", "{\"revision\":2}");
    try showSessionB(core);
    core.selectSession("session:a");
    try testing.expectEqual(1, heldRevision(core));
    try expectDrawnF(&recorder, .{ 0.15, 0.15, 0.5, 0.4 });
    core.command(move_f);
    try expectDrawnF(&recorder, .{ 0.05, 0.25, 0.5, 0.4 });
    try answerBox(core, "[0.05,0.25,0.5,0.4]", "{\"revision\":3}");
    try floatViewAt(core, "3", stash_tiled_a ++ "," ++ comptime floatF("0.05,0.25,0.5,0.4"));
    try expectDrawnF(&recorder, .{ 0.05, 0.25, 0.5, 0.4 });
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "back on its session before the answer, a layer is drawn at the box on its way, and the server's when it is refused (#675)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    try showSessionB(core);
    core.selectSession("session:a");
    try expectDrawnF(&recorder, .{ 0.05, 0.25, 0.7, 0.7 });
    try answerError(core, try requestId(core, resize_layer, "[0.05,0.25,0.7,0.7]"), "bad_request");
    try testing.expectEqual(0, askedBoxes(core));
    try expectDrawnF(&recorder, .{ 0.15, 0.15, 0.7, 0.7 });
    // The refusal is told, as any is.
    try testing.expectEqual(1, recorder.errors.items.len);
}

test "a box refused away, or kept no more, is not drawn back on its session (#675)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    {
        // Refused while session:b is shown.
        const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
        defer core.destroy();
        core.command(move_f);
        try showSessionB(core);
        try answerError(core, try requestId(core, resize_layer, "[0.05,0.25,0.7,0.7]"), "bad_request");
        core.selectSession("session:a");
        try expectDrawnF(&recorder, .{ 0.15, 0.15, 0.7, 0.7 });
    }
    {
        // Its answer lost: the writer wakes at that time, and its turn draws the server's box again. Nothing else
        // tells of it on a quiet session, and a resize begun on the box drawn would build on the view's.
        const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
        defer core.destroy();
        core.command(move_f);
        try showSessionB(core);
        core.selectSession("session:a");
        ageBoxF(core, core_mod.link_dead_ms - 5_000);
        const step = writerTurn(core);
        try testing.expect(step == .wait and step.wait <= 5_000);
        try expectDrawnF(&recorder, .{ 0.05, 0.25, 0.7, 0.7 });
        ageBoxF(core, 6_000);
        // The link talking says nothing of the box: the box asked is still drawn until the writer's turn.
        try chatter(core);
        try expectDrawnF(&recorder, .{ 0.05, 0.25, 0.7, 0.7 });
        try testing.expect(writerTurn(core) == .deliver);
        try expectDrawnF(&recorder, .{ 0.15, 0.15, 0.7, 0.7 });
        try testing.expectEqual(0, askedBoxes(core));
    }
    {
        // Another client moved the layer since the answer: the view as new as it draws the server's box.
        const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
        defer core.destroy();
        try boxAnsweredAway(core);
        core.selectSession("session:a");
        try expectDrawnF(&recorder, .{ 0.05, 0.25, 0.7, 0.7 });
        try floatViewAt(core, "4", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.3,0.6,0.6"));
        try expectDrawnF(&recorder, .{ 0.3, 0.3, 0.6, 0.6 });
    }
    {
        // A view older than the answer draws the box still.
        const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
        defer core.destroy();
        core.command(move_f);
        try showSessionB(core);
        try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":3}");
        core.selectSession("session:a");
        try floatViewAt(core, "2", stash_tiled_a ++ "," ++ comptime floatF("0.15,0.15,0.7,0.7"));
        try testing.expectEqual(1, askedBoxes(core));
        try expectDrawnF(&recorder, .{ 0.05, 0.25, 0.7, 0.7 });
    }
    // The refusal of the first is told, as any is.
    try testing.expectEqual(1, recorder.errors.items.len);
}

test "a layer moved on its session is drawn at the box asked while its request is on its way (#675)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    try expectDrawnF(&recorder, .{ 0.05, 0.25, 0.7, 0.7 });
    // A resize let go meanwhile waits behind the move, and is drawn already: it is what the layer's next request builds on.
    core.command(resize_f);
    try testing.expectEqual(1, queued(core, resize_layer));
    try expectDrawnF(&recorder, .{ 0.05, 0.25, 0.5, 0.4 });
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a layer whose tab went to the session shown is drawn at that session's box while a move of the other is on its way (#675)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    try showSessionB(core);
    // Revisions are each session's own: session:b's view is drawn as it is, the move of session:a on its way or not.
    try layerWentToB(core, "5", "0.3,0.3,0.6,0.6");
    try testing.expectEqual(1, askedBoxes(core));
    try expectDrawnF(&recorder, .{ 0.3, 0.3, 0.6, 0.6 });
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":6}");
    try testing.expectEqual(0, askedBoxes(core));
    try expectDrawnF(&recorder, .{ 0.3, 0.3, 0.6, 0.6 });
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "the panes of a layer with a split are drawn in the box asked, each where it is in the layer (#675)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const split = "{\"kind\":\"floating\",\"layer_id\":\"layer:f\",\"bounds\":[0.1,0.1,0.6,0.6],\"layout\":{\"split\":{\"direction\":\"horizontal\",\"ratio\":0.5," ++
        "\"before\":{\"block_id\":\"b\",\"rect\":[0.1,0.1,0.3,0.6]},\"after\":{\"block_id\":\"c\",\"rect\":[0.4,0.1,0.3,0.6]}}},\"blocks\":[{\"block_id\":\"b\"},{\"block_id\":\"c\"}]}";
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ split);
    defer core.destroy();
    core.command("{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.2,\"y\":0.3}");
    try expectBoxF(core, "0.2,0.3,0.6,0.6");
    try showSessionB(core);
    try answerBox(core, "[0.2,0.3,0.6,0.6]", "{\"revision\":2}");
    core.selectSession("session:a");
    for ([_][]const u8{ "b", "c" }, [_][4]f64{ .{ 0.2, 0.3, 0.3, 0.6 }, .{ 0.5, 0.3, 0.3, 0.6 } }) |block, want| {
        const drawn = try drawnPane(&recorder, block);
        for ([4]f64{ 0.2, 0.3, 0.6, 0.6 }, drawn.layer) |w, d| try testing.expectApproxEqAbs(w, d, 1e-6);
        for (want, drawn.pane) |w, d| try testing.expectApproxEqAbs(w, d, 1e-6);
    }
    try testing.expectEqual(0, recorder.errors.items.len);
}

/// What the state published last draws of pane `block` in tab `w`: whether its tiled layout holds it, and where it
/// floats with whether its layer is named.
const TornDrawn = struct { tiled: bool, box: ?[4]f64 = null, named: bool = false };

fn layoutNames(node: std.json.Value, block: []const u8) bool {
    if (model.str(model.get(node, "block"))) |id| return std.mem.eql(u8, id, block);
    const first = model.get(node, "first") orelse return false;
    const second = model.get(node, "second") orelse return false;
    return layoutNames(first, block) or layoutNames(second, block);
}

fn tornDrawn(recorder: *Recorder, block: []const u8) !TornDrawn {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const root = try lastState(recorder, arena.allocator());
    for (model.items(model.get(root, "windows"))) |w| {
        if (!std.mem.eql(u8, model.str(model.get(w, "id")) orelse "", "w")) continue;
        var out: TornDrawn = .{ .tiled = if (model.get(w, "layout")) |l| l != .null and layoutNames(l, block) else false };
        for (model.items(model.get(w, "floating"))) |f| {
            if (!std.mem.eql(u8, model.str(model.get(f, "block")) orelse "", block)) continue;
            var box: [4]f64 = undefined;
            inline for (.{ "x", "y", "w", "h" }, 0..) |name, i| box[i] = model.num(model.get(f, name)) orelse return error.NoPlace;
            out.box = box;
            out.named = model.get(f, "layer") != null;
        }
        return out;
    }
    return error.NoTab;
}

/// The state published last draws pane `b` tiled, and not floating.
fn expectTiledB(recorder: *Recorder) !void {
    const drawn = try tornDrawn(recorder, "b");
    try testing.expect(drawn.tiled);
    try testing.expect(drawn.box == null);
}

/// The state published last draws pane `b` floating at `want` and not tiled, its layer `named` or not.
fn expectTornB(recorder: *Recorder, want: [4]f64, named: bool) !void {
    const drawn = try tornDrawn(recorder, "b");
    try testing.expect(!drawn.tiled);
    const box = drawn.box orelse return error.NotFloating;
    for (want, box) |w, d| try testing.expectApproxEqAbs(w, d, 1e-6);
    try testing.expectEqual(named, drawn.named);
}

/// Where `float_b_at` tears pane `b` to.
const torn_b: [4]f64 = .{ 0.3, 0.021804, 0.7, 0.7 };

test "back on its session before the answer, a pane torn off there is drawn floating where it was torn to, and its view changes nothing (#680)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(float_b_at);
    try showSessionB(core);
    core.selectSession("session:a");
    try testing.expectEqual(1, heldRevision(core));
    // The view held is the follow's, which tiles the pane: it is drawn where it was torn to, its layer not yet named.
    try expectTornB(&recorder, torn_b, false);
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), floated_b);
    try expectTornB(&recorder, torn_b, false);
    // The view of it draws the same box, now with its layer, which a move and a resize name.
    try floatViewAt(core, "2", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.021804,0.7,0.7"));
    try testing.expectEqual(0, floatingNoted(core));
    try expectTornB(&recorder, torn_b, true);
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a pane torn off and answered away is drawn floating back on its session's older view (#680)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    try floatAnsweredAway(core);
    core.selectSession("session:a");
    try testing.expectEqual(1, heldRevision(core));
    try expectTornB(&recorder, torn_b, false);
    // A view older than the answer still tiles it: drawn floating still.
    try floatViewAt(core, "1", stash_tiled_ab);
    try expectTornB(&recorder, torn_b, false);
    try floatViewAt(core, "2", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.021804,0.7,0.7"));
    try expectTornB(&recorder, torn_b, true);
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a pane floated from its menu is drawn at the usual floating place back on its session (#680)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(float_b);
    try showSessionB(core);
    core.selectSession("session:a");
    try expectTornB(&recorder, .{ 0.15, 0.15, 0.7, 0.7 }, false);
}

test "a pane torn off on its session is drawn as the view has it until the view: the app draws the tear (#680)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(float_b_at);
    // The state is published for anything else meanwhile: the pane is still tiled in it.
    core.requestState();
    try expectTiledB(&recorder);
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), floated_b);
    core.requestState();
    try expectTiledB(&recorder);
    try floatViewAt(core, "2", stash_tiled_a ++ "," ++ comptime floatF("0.3,0.021804,0.7,0.7"));
    try expectTornB(&recorder, torn_b, true);
    // Away and back, then tiled again by a later view: torn off once more on the session, it is the app's tear again.
    try showSessionB(core);
    core.selectSession("session:a");
    try floatViewAt(core, "3", stash_tiled_ab);
    try expectTiledB(&recorder);
    core.command(float_b_at);
    try testing.expectEqual(2, queuedFor(core, float_block, "b"));
    core.requestState();
    try expectTiledB(&recorder);
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a tear refused, away or back on its session, is drawn tiled (#680)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    {
        // Refused while session:b is shown.
        const core = try stashView(&recorder, stash_tiled_ab);
        defer core.destroy();
        core.command(float_b_at);
        try showSessionB(core);
        try answerError(core, try requestId(core, float_block, "\"block_id\":\"b\""), "bad_request");
        core.selectSession("session:a");
        try expectTiledB(&recorder);
    }
    {
        // Refused back on session:a: the state is published again, tiled.
        const core = try stashView(&recorder, stash_tiled_ab);
        defer core.destroy();
        core.command(float_b_at);
        try showSessionB(core);
        core.selectSession("session:a");
        try expectTornB(&recorder, torn_b, false);
        try answerError(core, try requestId(core, float_block, "\"block_id\":\"b\""), "bad_request");
        try testing.expectEqual(0, floatingNoted(core));
        try expectTiledB(&recorder);
    }
    {
        // Answered without a revision.
        const core = try stashView(&recorder, stash_tiled_ab);
        defer core.destroy();
        core.command(float_b_at);
        try showSessionB(core);
        core.selectSession("session:a");
        try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), "{\"layer_id\":\"layer:f\"}");
        try expectTiledB(&recorder);
    }
    // The refusals are told, as any is.
    try testing.expectEqual(2, recorder.errors.items.len);
}

test "a tear whose answer is lost is drawn tiled at the writer's turn at that time (#680)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(float_b_at);
    try showSessionB(core);
    core.selectSession("session:a");
    ageFloatB(core, core_mod.link_dead_ms - 5_000);
    const step = writerTurn(core);
    try testing.expect(step == .wait and step.wait <= 5_000);
    try expectTornB(&recorder, torn_b, false);
    ageFloatB(core, 6_000);
    try chatter(core);
    try expectTornB(&recorder, torn_b, false);
    try testing.expect(writerTurn(core) == .deliver);
    try testing.expectEqual(0, floatingNoted(core));
    try expectTiledB(&recorder);
    // And it may be torn off again.
    core.command(float_b_at);
    try testing.expectEqual(2, queuedFor(core, float_block, "b"));
}

test "a tear whose answer is lost is drawn tiled by any state published from that time (#680)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(float_b_at);
    try showSessionB(core);
    core.selectSession("session:a");
    try expectTornB(&recorder, torn_b, false);
    ageFloatB(core, core_mod.link_dead_ms);
    // Published before the writer's turn forgets it: the view's tiled pane is drawn already.
    core.requestState();
    try expectTiledB(&recorder);
}

test "a pane drawn torn off has no layer to move or resize, and is not asked to float again (#680)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(float_b_at);
    try showSessionB(core);
    core.selectSession("session:a");
    try expectTornB(&recorder, torn_b, false);
    const before = sent(core);
    core.command("{\"op\":\"moveLayer\",\"layer\":\"\",\"x\":0.05,\"y\":0.25}");
    core.command("{\"op\":\"resizeLayer\",\"layer\":\"\",\"w\":0.5,\"h\":0.4}");
    core.command(float_b);
    core.command(float_b_at);
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a pane torn off a nested split is drawn with its split folded into the pane beside it, as the server does (#680)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const abc =
        "{\"kind\":\"tiled\",\"layer_id\":\"layer:t\",\"layout\":{\"split\":{\"direction\":\"horizontal\",\"ratio\":0.4," ++
        "\"before\":{\"block_id\":\"a\"},\"after\":{\"split\":{\"direction\":\"vertical\",\"ratio\":0.3,\"before\":{\"block_id\":\"b\"},\"after\":{\"block_id\":\"c\"}}}}}," ++
        "\"blocks\":[{\"block_id\":\"a\"},{\"block_id\":\"b\"},{\"block_id\":\"c\"}]}";
    const core = try stashView(&recorder, abc);
    defer core.destroy();
    core.command(float_b_at);
    try showSessionB(core);
    core.selectSession("session:a");
    try expectTornB(&recorder, torn_b, false);
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const root = try lastState(&recorder, arena.allocator());
    const layout = for (model.items(model.get(root, "windows"))) |w| {
        if (std.mem.eql(u8, model.str(model.get(w, "id")) orelse "", "w")) break model.get(w, "layout").?;
    } else return error.NoTab;
    try testing.expectApproxEqAbs(0.4, model.num(model.get(layout, "ratio")).?, 1e-6);
    try testing.expectEqualStrings("a", model.str(model.get(model.get(layout, "first").?, "block")).?);
    try testing.expectEqualStrings("c", model.str(model.get(model.get(layout, "second").?, "block")).?);
}

test "a pane torn off whose tab went to another session is drawn there as that session's view has it (#680)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(float_b_at);
    // Before the answer the tab went to session:b, which is shown: its view tiles the pane, and its revisions are its own.
    core.selectSession("session:b");
    try answer(core, (try pendingId(core, .attach)).?, "{\"view\":{\"session_id\":\"session:b\",\"revision\":1,\"windows\":[{\"window_id\":\"w\",\"layers\":[" ++ stash_tiled_ab ++ "]}]}}");
    try testing.expectEqual(1, floatingNoted(core));
    try expectTiledB(&recorder);
}

/// The tab `w` of the state published last: its zoomed pane, and the blocks of its floating panes, in order (in `a`).
fn drawnTab(recorder: *Recorder, a: std.mem.Allocator) !struct { zoomed: ?[]const u8, floating: []const []const u8, layout: std.json.Value } {
    const root = try lastState(recorder, a);
    for (model.items(model.get(root, "windows"))) |w| {
        if (!std.mem.eql(u8, model.str(model.get(w, "id")) orelse "", "w")) continue;
        var blocks: std.ArrayList([]const u8) = .empty;
        for (model.items(model.get(w, "floating"))) |f| try blocks.append(a, model.str(model.get(f, "block")) orelse "");
        return .{ .zoomed = model.str(model.get(w, "zoomed")), .floating = blocks.items, .layout = model.get(w, "layout") orelse .null };
    }
    return error.NoTab;
}

/// A bootstrapped core whose selected session `session:a` has one tab `w` of the tiled layer `tiled`, with `zoomed`
/// zoomed in it.
fn zoomedView(recorder: *Recorder, comptime tiled: []const u8, comptime zoomed: []const u8) !*Core {
    const core = try bootstrapped(recorder);
    errdefer core.destroy();
    try answer(core, try shownAttachId(core), "{\"view\":{\"session_id\":\"session:a\",\"revision\":1,\"windows\":[{\"window_id\":\"w\",\"zoomed_block_id\":\"" ++ zoomed ++ "\",\"layers\":[" ++ tiled ++ "]}]}}");
    return core;
}

test "a zoomed pane torn off is drawn floating back on its session, with its tab zoomed no more, as the server does (#680)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try zoomedView(&recorder, stash_tiled_ab, "b");
    defer core.destroy();
    core.command(float_b);
    try showSessionB(core);
    core.selectSession("session:a");
    try expectTornB(&recorder, .{ 0.15, 0.15, 0.7, 0.7 }, false);
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const tab = try drawnTab(&recorder, arena.allocator());
    try testing.expect(tab.zoomed == null);
}

test "a pane torn off a tab with another pane zoomed floats over it back on its session, as the server does (#680)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try zoomedView(&recorder, stash_tiled_ab, "a");
    defer core.destroy();
    core.command(float_b);
    try showSessionB(core);
    core.selectSession("session:a");
    try expectTornB(&recorder, .{ 0.15, 0.15, 0.7, 0.7 }, false);
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const tab = try drawnTab(&recorder, arena.allocator());
    try testing.expectEqualStrings("a", tab.zoomed.?);
}

test "two panes torn off one tab are drawn floating in the order they were asked, the later on top (#680)" {
    const abc =
        "{\"kind\":\"tiled\",\"layer_id\":\"layer:t\",\"layout\":{\"split\":{\"direction\":\"horizontal\",\"ratio\":0.4," ++
        "\"before\":{\"block_id\":\"a\"},\"after\":{\"split\":{\"direction\":\"vertical\",\"ratio\":0.3,\"before\":{\"block_id\":\"b\"},\"after\":{\"block_id\":\"c\"}}}}}," ++
        "\"blocks\":[{\"block_id\":\"a\"},{\"block_id\":\"b\"},{\"block_id\":\"c\"}]}";
    const float_c = "{\"op\":\"float\",\"block\":\"c\",\"x\":0.1,\"y\":0.1}";
    for ([_][2][]const u8{ .{ float_b_at, float_c }, .{ float_c, float_b_at } }, [_][2][]const u8{ .{ "b", "c" }, .{ "c", "b" } }) |ops, want| {
        var recorder: Recorder = .{};
        defer recorder.deinit();
        const core = try stashView(&recorder, abc);
        defer core.destroy();
        core.command(ops[0]);
        core.command(ops[1]);
        try showSessionB(core);
        core.selectSession("session:a");
        var arena: std.heap.ArenaAllocator = .init(testing.allocator);
        defer arena.deinit();
        const tab = try drawnTab(&recorder, arena.allocator());
        try testing.expectEqual(2, tab.floating.len);
        try testing.expectEqualStrings(want[0], tab.floating[0]);
        try testing.expectEqualStrings(want[1], tab.floating[1]);
        // Both left the layout: the pane beside them is the tab's.
        try testing.expectEqualStrings("a", model.str(model.get(tab.layout, "block")) orelse "");
    }
}

test "a pane floated to be stashed is drawn as the view has it back on its session (#680)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(minimize_b);
    try showSessionB(core);
    core.selectSession("session:a");
    try expectTiledB(&recorder);
}

test "a pane asked to float is not asked again to be floated and minimized, nor the other way round (#597)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    // Torn off, and Float and Minimize from its menu before the answer: the server would refuse the second request.
    core.command(float_b_at);
    core.command(minimize_b);
    try testing.expectEqual(1, queuedFor(core, float_block, "b"));
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), floated_b);
    core.command(minimize_b);
    try testing.expectEqual(1, queuedFor(core, float_block, "b"));
    try testing.expectEqual(0, queued(core, "session.set_layer_state"));
    // A view as new as the answer tiles the pane all the same: Float and Minimize floats it, once, and is noted as a float is.
    try floatViewAt(core, "2", stash_tiled_ab);
    core.command(minimize_b);
    core.command(minimize_b);
    core.command(float_b);
    core.command(float_b_at);
    try testing.expectEqual(2, queuedFor(core, float_block, "b"));
    try testing.expectEqual(1, floatingNoted(core));
    // Its answer minimizes the layer, and the pane waits for the view that tiles it no more.
    try answer(core, (try pendingId(core, .stash_floated)).?, "{\"layer_id\":\"layer:n\",\"revision\":3}");
    try expectRequest(core, "session.set_layer_state", "{\"session_id\":\"session:a\",\"layer_id\":\"layer:n\",\"state\":\"minimized\"}");
    try testing.expectEqual(1, floatingNoted(core));
    try floatViewAt(core, "4", stash_tiled_a);
    try testing.expectEqual(0, floatingNoted(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a refused Float and Minimize leaves the pane to be asked again (#597)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    core.command(minimize_b);
    try testing.expectEqual(1, floatingNoted(core));
    try answerError(core, (try pendingId(core, .stash_floated)).?, "bad_request");
    try testing.expectEqual(0, floatingNoted(core));
    try testing.expectEqual(1, recorder.errors.items.len);
    core.command(float_b);
    try testing.expectEqual(2, queuedFor(core, float_block, "b"));
}

test "a view at the very revision a float's answer names is as new as the answer (#597)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_ab);
    defer core.destroy();
    // The held view is the one the answer names, and tiles the pane: no view to come shows it floating.
    core.command(float_b_at);
    try floatViewAt(core, "2", stash_tiled_ab);
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), floated_b);
    try testing.expectEqual(0, floatingNoted(core));
    // And the other way round: the answer first, then the view at its revision.
    core.command(float_b_at);
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), "{\"layer_id\":\"layer:f\",\"revision\":3}");
    try testing.expectEqual(1, floatingNoted(core));
    try floatViewAt(core, "3", stash_tiled_ab);
    try testing.expectEqual(0, floatingNoted(core));
}

test "a pane tiled in a tab that is not the view's first stays noted until a view floats it (#597)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    const tab_w = "{\"window_id\":\"w\",\"layers\":[" ++ stash_tiled_a ++ "]}";
    const tiled_cb = "{\"kind\":\"tiled\",\"layer_id\":\"layer:u\",\"layout\":{\"split\":{\"direction\":\"horizontal\",\"ratio\":0.5," ++
        "\"before\":{\"block_id\":\"c\"},\"after\":{\"block_id\":\"b\"}}},\"blocks\":[{\"block_id\":\"c\"},{\"block_id\":\"b\"}]}";
    const tiled_c = "{\"kind\":\"tiled\",\"layer_id\":\"layer:u\",\"layout\":{\"block_id\":\"c\"},\"blocks\":[{\"block_id\":\"c\"}]}";
    try answer(core, try shownAttachId(core), "{\"view\":{\"session_id\":\"session:a\",\"revision\":1,\"windows\":[" ++ tab_w ++
        ",{\"window_id\":\"v\",\"layers\":[" ++ tiled_cb ++ "]}]}}");
    // The pane is in the second tab. Its answer is newer than the held view, which tiles it there.
    core.command(float_b);
    try answer(core, try requestId(core, float_block, "\"block_id\":\"b\""), floated_b);
    try testing.expectEqual(1, floatingNoted(core));
    core.command(float_b);
    try testing.expectEqual(1, queuedFor(core, float_block, "b"));
    // The view floats it in that tab.
    try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":2}");
    try answer(core, (try pendingId(core, .view)) orelse return error.NoViewRequest, "{\"session_id\":\"session:a\",\"revision\":2,\"windows\":[" ++ tab_w ++
        ",{\"window_id\":\"v\",\"layers\":[" ++ tiled_c ++ "," ++ float_f_b ++ "]}]}");
    try testing.expectEqual(0, floatingNoted(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a box let go just before its request's answer counts as lost is dropped with the ones let go long before (#597)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try stashView(&recorder, stash_tiled_a ++ "," ++ float_f_b);
    defer core.destroy();
    core.command(move_f);
    // 49.9 s on the move is still waited for, so the resize waits behind it.
    ageBoxF(core, core_mod.link_dead_ms - 100);
    core.command(resize_f);
    try testing.expectEqual(1, queued(core, resize_layer));
    // 50.1 s: the answer comes, lost by then. The core does not keep when a box was let go, so the resize of 0.2 s
    // ago goes the way of one let go a minute ago, and is not asked.
    ageBoxF(core, 200);
    try answerBox(core, "[0.05,0.25,0.7,0.7]", "{\"revision\":2}");
    try testing.expectEqual(1, queued(core, resize_layer));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "restoring a floating-only pane creates one tab, moves the pane, and cleans only the temporary anchor" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    try answer(core, try shownAttachId(core),
        \\{"view":{"session_id":"session:a","revision":1,"windows":[{"window_id":"w","layers":[
        \\{"kind":"tiled","layer_id":"layer:t","layout":null,"blocks":[]},
        \\{"kind":"floating","layer_id":"layer:f","bounds":[0.15,0.15,0.7,0.7],
        \\"layout":{"block_id":"block:original"},"blocks":[{"block_id":"block:original"}]}]}]}}
    );

    const restore =
        \\{"op":"restoreInNewTab","block":"block:original"}
    ;
    core.command(restore);
    core.command(restore);
    try testing.expectEqual(1, queued(core, "session.new_window"));
    const create_id = (try pendingId(core, .dock_tab_created)).?;
    try answer(core, create_id,
        \\{"window_id":"window:new","block_ids":["block:temporary"],"revision":2}
    );
    try expectRequest(core, "session.move_block",
        \\{"session_id":"session:a","block_id":"block:original","anchor_block_id":"block:temporary","direction":"horizontal","side":"after"}
    );
    try testing.expectEqual(0, queued(core, "block.close"));
    const move_id = (try pendingId(core, .dock_tab_moved)).?;
    try answer(core, move_id,
        \\{"created_split_id":"split:temporary","revision":3}
    );
    try expectRequest(core, "block.close",
        \\{"session_id":"session:a","block_id":"block:temporary","keep_last":false}
    );
    try expectRequest(core, "session.focus_block",
        \\{"session_id":"session:a","block_id":"block:original"}
    );
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a failed float restoration closes only its unused anchor and never focuses another pane" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    try answer(core, try shownAttachId(core),
        \\{"view":{"session_id":"session:a","revision":1,"windows":[{"window_id":"w","layers":[
        \\{"kind":"floating","layer_id":"layer:f","bounds":[0.15,0.15,0.7,0.7],
        \\"layout":{"block_id":"block:original"},"blocks":[{"block_id":"block:original"}]}]}]}}
    );
    core.command(
        \\{"op":"restoreInNewTab","block":"block:original"}
    );
    try answer(core, (try pendingId(core, .dock_tab_created)).?,
        \\{"window_id":"window:new","block_ids":["block:temporary"],"revision":2}
    );
    try answerError(core, (try pendingId(core, .dock_tab_moved)).?, "not_found");
    try expectRequest(core, "block.close",
        \\{"session_id":"session:a","block_id":"block:temporary","keep_last":false}
    );
    try testing.expectEqual(0, queued(core, "session.focus_block"));
    try testing.expectEqualStrings("not_found", recorder.errors.items[0]);
}

// ------------------------------------------------------------- moving panes

/// Three tabs, in this order: `window:ab` splits `block:a` | `block:b` at 0.3, `window:d`
/// holds only `block:d` (labelled "logs" by its owner), and `window:c` holds `block:c` and
/// floats `block:f`.
const move_windows =
    \\"windows":[
    \\{"window_id":"window:ab","label":"ab","layers":[{"kind":"tiled","layer_id":"layer:ab","layout":
    \\{"split":{"direction":"horizontal","ratio":0.3,"before":{"block_id":"block:a"},"after":{"block_id":"block:b"}}},
    \\"blocks":[{"block_id":"block:a"},{"block_id":"block:b"}]}]},
    \\{"window_id":"window:d","label":"logs","layers":[
    \\{"kind":"tiled","layer_id":"layer:d","layout":{"block_id":"block:d"},"blocks":[{"block_id":"block:d"}]}]},
    \\{"window_id":"window:c","label":"c","layers":[
    \\{"kind":"tiled","layer_id":"layer:c","layout":{"block_id":"block:c"},"blocks":[{"block_id":"block:c"}]},
    \\{"kind":"floating","layer_id":"layer:f","bounds":[0.15,0.15,0.7,0.7],"layout":{"block_id":"block:f"},
    \\"blocks":[{"block_id":"block:f"}]}]}]}
;

/// The tabs of `move_windows` after `block:d` moved to the right of `block:c`: its tab closed.
const moved_d_windows =
    \\"windows":[
    \\{"window_id":"window:ab","label":"ab","layers":[{"kind":"tiled","layer_id":"layer:ab","layout":
    \\{"split":{"direction":"horizontal","ratio":0.3,"before":{"block_id":"block:a"},"after":{"block_id":"block:b"}}},
    \\"blocks":[{"block_id":"block:a"},{"block_id":"block:b"}]}]},
    \\{"window_id":"window:c","label":"c","layers":[{"kind":"tiled","layer_id":"layer:c","layout":
    \\{"split":{"direction":"horizontal","ratio":0.5,"before":{"block_id":"block:c"},"after":{"block_id":"block:d"}}},
    \\"blocks":[{"block_id":"block:c"},{"block_id":"block:d"}]},
    \\{"kind":"floating","layer_id":"layer:f","bounds":[0.15,0.15,0.7,0.7],"layout":{"block_id":"block:f"},
    \\"blocks":[{"block_id":"block:f"}]}]}]}
;

/// A `session.view` of `session:a` at `revision` with these tabs.
fn moveView(comptime revision: []const u8, comptime windows: []const u8) []const u8 {
    return "{\"session_id\":\"session:a\",\"label\":\"a\",\"revision\":" ++ revision ++ "," ++ windows;
}

/// A core attached to `session:a`, holding `move_windows` at revision 4.
fn withMoveView(recorder: *Recorder) !*Core {
    const core = try bootstrapped(recorder);
    errdefer core.destroy();
    try answer(core, try shownAttachId(core), "{\"view\":" ++ comptime moveView("4", move_windows) ++ "}");
    return core;
}

/// The server announces a new revision of `session:a` and answers the view request it causes.
fn viewChanged(core: *Core, comptime revision: []const u8, comptime windows: []const u8) !void {
    try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":" ++ revision ++ "}");
    try answer(core, (try pendingId(core, .view)) orelse return error.NoViewRequest, comptime moveView(revision, windows));
}

/// Answer the newest `method` request for `block` with `revision`, then the focus that follows it.
fn completeMove(core: *Core, comptime method: []const u8, comptime block: []const u8, comptime revision: []const u8) !void {
    const needle = "\"block_id\":\"" ++ block ++ "\"";
    try answer(core, try requestId(core, method, needle), "{\"created_split_id\":\"split:x\",\"revision\":" ++ revision ++ "}");
    try answer(core, try requestId(core, "session.focus_block", needle), "{\"revision\":" ++ revision ++ "}");
}

test "movePane sends move_block with the direction and side of each dir, then focus_block" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withMoveView(&recorder);
    defer core.destroy();

    inline for (.{
        .{ "left", "\"direction\":\"horizontal\",\"side\":\"before\"" },
        .{ "right", "\"direction\":\"horizontal\",\"side\":\"after\"" },
        .{ "above", "\"direction\":\"vertical\",\"side\":\"before\"" },
        .{ "below", "\"direction\":\"vertical\",\"side\":\"after\"" },
    }) |case| {
        core.command("{\"op\":\"movePane\",\"block\":\"block:a\",\"anchor\":\"block:c\",\"dir\":\"" ++ case[0] ++ "\"}");
        try expectRequest(core, "session.move_block", "{\"session_id\":\"session:a\",\"block_id\":\"block:a\",\"anchor_block_id\":\"block:c\"," ++ case[1] ++ "}");
    }
    try testing.expectEqual(4, queued(core, "session.move_block"));
    // The pane is focused only once its move is done, so that its tab shows.
    try testing.expectEqual(0, queued(core, "session.focus_block"));
    try answer(core, try requestId(core, "session.move_block", "\"direction\":\"vertical\",\"side\":\"after\""),
        \\{"created_split_id":"split:x","revision":5}
    );
    try expectRequest(core, "session.focus_block",
        \\{"session_id":"session:a","block_id":"block:a"}
    );
    try testing.expectEqual(1, queued(core, "session.focus_block"));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "movePane refuses a pane that left the view, a floating anchor, and the same pane" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withMoveView(&recorder);
    defer core.destroy();

    const before = sent(core);
    const refused = [_][]const u8{
        \\{"op":"movePane","block":"block:gone","anchor":"block:c","dir":"left"}
        ,
        \\{"op":"movePane","block":"block:a","anchor":"block:gone","dir":"left"}
        ,
        \\{"op":"movePane","block":"block:a","anchor":"block:f","dir":"left"}
        ,
        \\{"op":"movePane","block":"block:a","anchor":"block:a","dir":"left"}
        ,
    };
    for (refused, 1..) |op, n| {
        core.command(op);
        try testing.expectEqual(n, recorder.errors.items.len);
        try testing.expectEqualStrings("conflict", recorder.errors.items[n - 1]);
    }
    try testing.expectEqual(0, queued(core, "session.move_block"));
    try testing.expectEqual(before, sent(core));
}

test "swapPanes sends swap_blocks then focus_block" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withMoveView(&recorder);
    defer core.destroy();

    // The other pane may float: the server swaps blocks of any layer.
    core.command(
        \\{"op":"swapPanes","block":"block:a","other":"block:f"}
    );
    try expectRequest(core, "session.swap_blocks",
        \\{"session_id":"session:a","block_id":"block:a","other_block_id":"block:f"}
    );
    try testing.expectEqual(0, queued(core, "session.focus_block"));
    try answer(core, try requestId(core, "session.swap_blocks", "block:a"), "{\"revision\":5}");
    try expectRequest(core, "session.focus_block",
        \\{"session_id":"session:a","block_id":"block:a"}
    );

    const before = sent(core);
    core.command(
        \\{"op":"swapPanes","block":"block:a","other":"block:a"}
    );
    core.command(
        \\{"op":"swapPanes","block":"block:a","other":"block:gone"}
    );
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(2, recorder.errors.items.len);
    for (recorder.errors.items) |code| try testing.expectEqualStrings("conflict", code);
}

test "moveToNewTab moves a tiled pane out of a tab that keeps another pane" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withMoveView(&recorder);
    defer core.destroy();

    core.command(
        \\{"op":"moveToNewTab","block":"block:a"}
    );
    try testing.expectEqual(1, queued(core, "session.new_window"));
    _ = try requestId(core, "session.new_window", "\"focus\":false,\"layout\"");
    _ = try requestId(core, "session.new_window", "Temporary dock anchor");
    try answer(core, (try pendingId(core, .dock_tab_created)).?,
        \\{"window_id":"window:new","block_ids":["block:temporary"],"revision":5}
    );
    try expectRequest(core, "session.move_block",
        \\{"session_id":"session:a","block_id":"block:a","anchor_block_id":"block:temporary","direction":"horizontal","side":"after"}
    );
    try testing.expectEqual(0, queued(core, "block.close"));
    try answer(core, (try pendingId(core, .dock_tab_moved)).?,
        \\{"created_split_id":"split:temporary","revision":6}
    );
    try expectRequest(core, "block.close",
        \\{"session_id":"session:a","block_id":"block:temporary","keep_last":false}
    );
    try expectRequest(core, "session.focus_block",
        \\{"session_id":"session:a","block_id":"block:a"}
    );
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "Core: a tab made to move a pane out to it is not told as one the person asked for (#634)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withMoveView(&recorder);
    defer core.destroy();

    core.command(
        \\{"op":"moveToNewTab","block":"block:a"}
    );
    try answer(core, (try pendingId(core, .dock_tab_created)).?,
        \\{"window_id":"window:new","block_ids":["block:temporary"],"revision":5}
    );
    try answer(core, (try pendingId(core, .dock_tab_moved)).?,
        \\{"created_split_id":"split:temporary","revision":6}
    );
    // The tab was made and its answer read (the pane moved into it), and the app is told of none.
    try testing.expectEqual(@as(usize, 0), recorder.created.items.len);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "moveToNewTab refuses the only tiled pane of a tab" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withMoveView(&recorder);
    defer core.destroy();

    const before = sent(core);
    core.command(
        \\{"op":"moveToNewTab","block":"block:d"}
    );
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(1, recorder.errors.items.len);
    try testing.expectEqualStrings("conflict", recorder.errors.items[0]);
}

test "undoMove beside sends move_block with the old ratio" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withMoveView(&recorder);
    defer core.destroy();

    // `block:a` leaves its 0.3 split with `block:b` for the right of `block:c`.
    core.command(
        \\{"op":"movePane","block":"block:a","anchor":"block:c","dir":"right"}
    );
    try completeMove(core, "session.move_block", "block:a", "5");
    core.command(
        \\{"op":"undoMove","kind":"beside","block":"block:a","anchor":"block:b","dir":"left","ratio":0.3}
    );
    try expectRequest(core, "session.move_block",
        \\{"session_id":"session:a","block_id":"block:a","anchor_block_id":"block:b","direction":"horizontal","side":"before","ratio":0.3}
    );
    try testing.expectEqual(0, recorder.errors.items.len);

    // An Undo has no redo, however its answers come back.
    try completeMove(core, "session.move_block", "block:a", "6");
    const before = sent(core);
    core.command(
        \\{"op":"undoMove","kind":"beside","block":"block:a","anchor":"block:c","dir":"right","ratio":0.5}
    );
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(1, recorder.errors.items.len);
    try testing.expectEqualStrings("conflict", recorder.errors.items[0]);
}

test "undoMove is refused after another revision" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withMoveView(&recorder);
    defer core.destroy();

    const undo =
        \\{"op":"undoMove","kind":"swap","block":"block:a","other":"block:f"}
    ;
    // No move has completed yet: there is nothing to undo.
    var before = sent(core);
    core.command(undo);
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(1, recorder.errors.items.len);

    core.command(
        \\{"op":"swapPanes","block":"block:a","other":"block:f"}
    );
    try completeMove(core, "session.swap_blocks", "block:a", "5");
    // Another client changed the session after the swap.
    try viewChanged(core, "6", move_windows);
    before = sent(core);
    core.command(undo);
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(2, recorder.errors.items.len);
    for (recorder.errors.items) |code| try testing.expectEqualStrings("conflict", code);
}

test "undoMove is refused after a session switch" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withMoveView(&recorder);
    defer core.destroy();

    core.command(
        \\{"op":"swapPanes","block":"block:a","other":"block:f"}
    );
    try completeMove(core, "session.swap_blocks", "block:a", "5");
    // The owner looks at another session and comes back. The session is still at the revision the swap ended
    // with, so only the switch can refuse the Undo: the last move was in the view the switch dropped.
    core.selectSession("session:b");
    try answerAttach(core, "{\"session_id\":\"session:b\",\"label\":\"b\",\"revision\":1,\"windows\":[]}");
    core.selectSession("session:a");
    try answerAttach(core, comptime moveView("5", move_windows));
    const before = sent(core);
    core.command(
        \\{"op":"undoMove","kind":"swap","block":"block:a","other":"block:f"}
    );
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(1, queued(core, "session.swap_blocks"));
    try testing.expectEqual(1, recorder.errors.items.len);
    try testing.expectEqualStrings("conflict", recorder.errors.items[0]);
}

test "undoMove retab rebuilds the tab with its label and place" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withMoveView(&recorder);
    defer core.destroy();

    // `block:d` was the only pane of its tab, which closes when it moves.
    core.command(
        \\{"op":"movePane","block":"block:d","anchor":"block:c","dir":"right"}
    );
    try completeMove(core, "session.move_block", "block:d", "5");
    try viewChanged(core, "5", moved_d_windows);

    core.command(
        \\{"op":"undoMove","kind":"retab","block":"block:d","label":"logs","before":"window:c"}
    );
    try testing.expectEqual(1, queued(core, "session.new_window"));
    try answer(core, (try pendingId(core, .dock_tab_created)).?,
        \\{"window_id":"window:new","block_ids":["block:temporary"],"revision":6}
    );
    try expectRequest(core, "session.move_block",
        \\{"session_id":"session:a","block_id":"block:d","anchor_block_id":"block:temporary","direction":"horizontal","side":"after"}
    );
    try testing.expectEqual(0, queued(core, "session.set_window_label"));
    try testing.expectEqual(0, queued(core, "session.move_window"));
    try answer(core, (try pendingId(core, .dock_tab_moved)).?,
        \\{"created_split_id":"split:temporary","revision":7}
    );
    try expectTail(core, &.{ "block.close", "session.focus_block", "session.set_window_label", "session.move_window" });
    try expectRequest(core, "session.set_window_label",
        \\{"session_id":"session:a","window_id":"window:new","label":"logs"}
    );
    try expectRequest(core, "session.move_window",
        \\{"session_id":"session:a","window_id":"window:new","before_window_id":"window:c"}
    );
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a pane move is not replayed after a reconnect" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withMoveView(&recorder);
    defer core.destroy();

    core.command(
        \\{"op":"movePane","block":"block:a","anchor":"block:c","dir":"right"}
    );
    try testing.expectEqual(1, queued(core, "session.move_block"));

    // The link drops before the answer; a new connection attaches the same session.
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    try receiveFmt(core,
        \\{{"type":"response","id":"{d}","payload":{{"attach_all":{{"sessions":[
        \\{{"session_id":"session:a","label":"a"}},{{"session_id":"session:b","label":"b"}}]}},
        \\"attached_sessions":[{{"session":{{"session_id":"session:a","label":"a"}},"view":{s}}}],"data_tickets":[]}}}}
    , .{ registerBootstrap(core), comptime moveView("4", move_windows) });
    try testing.expectEqual(0, queued(core, "session.move_block"));
    try testing.expectEqual(0, queued(core, "session.focus_block"));

    // No move completed on this connection: there is nothing to undo.
    const before = sent(core);
    core.command(
        \\{"op":"undoMove","kind":"beside","block":"block:a","anchor":"block:b","dir":"left","ratio":0.3}
    );
    try testing.expectEqual(before, sent(core));
    try testing.expectEqual(1, recorder.errors.items.len);
    try testing.expectEqualStrings("conflict", recorder.errors.items[0]);
}

// ------------------------------------------------------------- moving tabs

test "moveWindow sends move_window before a tab, or to the end" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withMoveView(&recorder);
    defer core.destroy();

    core.command(
        \\{"op":"moveWindow","session":"session:a","window":"window:c","before":"window:ab"}
    );
    try expectRequest(core, "session.move_window",
        \\{"session_id":"session:a","window_id":"window:c","before_window_id":"window:ab"}
    );
    core.command(
        \\{"op":"moveWindow","session":"session:a","window":"window:ab"}
    );
    try expectRequest(core, "session.move_window",
        \\{"session_id":"session:a","window_id":"window:ab"}
    );
    try testing.expectEqual(2, queued(core, "session.move_window"));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a moved tab's newer revision asks for the view once" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withMoveView(&recorder);
    defer core.destroy();

    const views = queued(core, "session.view");
    core.command(
        \\{"op":"moveWindow","session":"session:a","window":"window:c","before":"window:ab"}
    );
    try answer(core, (try pendingId(core, .window_moved)).?, "{\"revision\":5}");
    try testing.expectEqual(views + 1, queued(core, "session.view"));
    try answer(core, (try pendingId(core, .view)) orelse return error.NoViewRequest, comptime moveView("5", move_windows));
    // The server's own event for the same revision adds nothing: the view is current.
    try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":5}");
    try testing.expectEqual(views + 1, queued(core, "session.view"));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a moved tab's unchanged revision asks for nothing" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withMoveView(&recorder);
    defer core.destroy();

    const views = queued(core, "session.view");
    core.command(
        \\{"op":"moveWindow","session":"session:a","window":"window:c","before":"window:ab"}
    );
    try answer(core, (try pendingId(core, .window_moved)).?, "{\"revision\":4}");
    try testing.expectEqual(views, queued(core, "session.view"));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "moving a tab of a followed session asks for its view" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();

    try testing.expectEqual(1, queuedFor(core, view_method, "session:b"));
    core.command(
        \\{"op":"moveWindow","session":"session:b","window":"window:b3","before":"window:b1"}
    );
    try expectRequest(core, "session.move_window",
        \\{"session_id":"session:b","window_id":"window:b3","before_window_id":"window:b1"}
    );
    try answer(core, (try pendingId(core, .window_moved)).?, "{\"revision\":8}");
    try testing.expectEqual(2, queuedFor(core, view_method, "session:b"));
    try testing.expectEqual(0, queuedFor(core, view_method, "session:a"));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "a refused tab move is reported" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withMoveView(&recorder);
    defer core.destroy();

    const views = queued(core, "session.view");
    core.command(
        \\{"op":"moveWindow","session":"session:a","window":"window:c","before":"window:ab"}
    );
    try answerError(core, (try pendingId(core, .window_moved)).?, "not_found");
    try testing.expectEqual(1, recorder.errors.items.len);
    try testing.expectEqualStrings("not_found", recorder.errors.items[0]);
    try testing.expectEqual(views, queued(core, "session.view"));
}

// ------------------------------------------------------------- paneWrite

const blocked_question =
    \\{"records":[{"id":"claude","state":"blocked","kind":"question","updated_at":"2026-11-21T09:00:00.000Z"}]}
;

test "paneWrite checks the status, then writes to a session that is not selected" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    core.command(
        \\{"op":"paneWrite","tag":"n1","session":"session:b","block":"block:b2","text":"2",
        \\"expect":{"id":"claude","kind":"question","updatedAt":"2026-11-21T09:00:00Z"}}
    );
    // Nothing is written before the check answers.
    try testing.expectEqual(0, queued(core, protocol.methods.terminalWrite));
    try expectRequest(core, protocol.methods.terminalProgramStatus,
        \\{"session_id":"session:b","block_id":"block:b2"}
    );
    try answer(core, (try pendingId(core, .pane_write_check)).?, blocked_question);
    try expectRequest(core, protocol.methods.terminalWrite,
        \\{"session_id":"session:b","block_id":"block:b2","args":{"data":"2"}}
    );
    const write_id = (try pendingId(core, .pane_write)).?;
    try testing.expectEqual(0, recorder.writes.items.len);
    try answer(core, write_id, "{\"bytes_written\":1}");
    try recorder.expectPaneWrite("n1", .sent);
    // A duplicate server response must not deliver a second completion on either callback.
    try answer(core, write_id, "{\"bytes_written\":1}");
    try testing.expectEqual(0, recorder.writes.items.len);
    try testing.expectEqual(0, recorder.reports.items.len);
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "paneWrite writes while the core is parked" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    core.command("{\"op\":\"park\"}");
    try testing.expect(try recorder.lastValue(a, "session") == .null);
    // `sendText` has no session to write to now.
    core.command("{\"op\":\"sendText\",\"block\":\"block:a1\",\"text\":\"x\"}");
    try testing.expectEqual(0, queued(core, protocol.methods.terminalWrite));
    core.command(
        \\{"op":"paneWrite","tag":"n2","session":"session:a","block":"block:a1","text":"y",
        \\"expect":{"id":"claude","kind":"question","updatedAt":"2026-11-21T09:00:00.000Z"}}
    );
    try answer(core, (try pendingId(core, .pane_write_check)).?, blocked_question);
    try expectRequest(core, protocol.methods.terminalWrite,
        \\{"session_id":"session:a","block_id":"block:a1","args":{"data":"y"}}
    );
    try testing.expectEqual(1, queued(core, protocol.methods.terminalWrite));
    try answer(core, (try pendingId(core, .pane_write)).?, "{\"bytes_written\":1}");
    try recorder.expectPaneWrite("n2", .sent);
}

test "paneWrite writes nothing when the prompt changed or the link is down" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    const request =
        \\{"op":"paneWrite","tag":"t","session":"session:b","block":"block:b2","text":"1",
        \\"expect":{"id":"claude","kind":"permission","updatedAt":"2026-11-21T09:00:00Z"}}
    ;
    const answers = [_][]const u8{
        // Another kind, another time, done, another record, no record.
        \\{"records":[{"id":"claude","state":"blocked","kind":"question","updated_at":"2026-11-21T09:00:00Z"}]}
        ,
        \\{"records":[{"id":"claude","state":"blocked","kind":"permission","updated_at":"2026-11-21T09:00:05Z"}]}
        ,
        \\{"records":[{"id":"claude","state":"done","kind":"permission","updated_at":"2026-11-21T09:00:00Z"}]}
        ,
        \\{"records":[{"id":"codex","state":"blocked","kind":"permission","updated_at":"2026-11-21T09:00:00Z"}]}
        ,
        \\{"records":[]}
    };
    for (answers) |status| {
        core.command(request);
        try answer(core, (try pendingId(core, .pane_write_check)).?, status);
        try recorder.expectPaneWrite("t", .changed);
    }
    try testing.expectEqual(0, queued(core, protocol.methods.terminalWrite));

    core.command(request);
    try answerError(core, (try pendingId(core, .pane_write_check)).?, "not_found");
    try recorder.expectPaneWrite("t", .not_sent);

    // A check in flight when the link drops writes nothing, and nothing waits for the next link.
    core.command(request);
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    core.command("{\"op\":\"fit\",\"block\":\"none\"}");
    try recorder.expectPaneWrite("t", .not_sent);
    core.command(request);
    try recorder.expectPaneWrite("t", .not_sent);
    try testing.expectEqual(0, sent(core));
}

test "paneWrite reports a write the server did not confirm" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    const request =
        \\{"op":"paneWrite","tag":"u","session":"session:b","block":"block:b2","text":"망고\r",
        \\"expect":{"id":"claude","kind":"question"}}
    ;
    core.command(request);
    // Without a time only the record, its state and its kind are compared.
    try answer(core, (try pendingId(core, .pane_write_check)).?,
        \\{"records":[{"id":"claude","state":"blocked","kind":"question","updated_at":"2026-11-21T09:09:09Z"}]}
    );
    try answer(core, (try pendingId(core, .pane_write)).?, "{\"bytes_written\":3}");
    try recorder.expectPaneWrite("u", .unconfirmed);
    core.command(request);
    try answer(core, (try pendingId(core, .pane_write_check)).?, blocked_question);
    try answerError(core, (try pendingId(core, .pane_write)).?, "internal");
    try recorder.expectPaneWrite("u", .unconfirmed);
}

/// A blocked permission record as a server that names the reporting pane's owner sends it.
const blocked_owned =
    \\{"records":[{"id":"","state":"blocked","kind":"permission","updated_at":"2026-11-21T09:00:00Z",
    \\"app":"claude-code","effective_app":"claude-code","owner":{"pid":4242,"name":"2.1.332"}}]}
;
const owned_request =
    \\{"op":"paneWrite","tag":"o","session":"session:b","block":"block:b2","text":"1",
    \\"expect":{"id":"","kind":"permission","updatedAt":"2026-11-21T09:00:00Z"}}
;

test "paneWrite writes only while the record's owner is still the pane's foreground process (#32)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    const process = protocol.methods.terminalProcess;
    const before = queuedFor(core, process, "block:b2");

    // The owner is in front: the pane's processes are asked for, then the answer is written.
    core.command(owned_request);
    try answer(core, (try pendingId(core, .pane_write_check)).?, blocked_owned);
    try testing.expectEqual(0, queued(core, protocol.methods.terminalWrite));
    try testing.expectEqual(before + 1, queuedFor(core, process, "block:b2"));
    try expectRequest(core, process,
        \\{"session_id":"session:b","block_id":"block:b2"}
    );
    try answer(core, try requestId(core, process, "block:b2"),
        \\{"child":{"pid":4000,"name":"zsh"},"foreground":{"pid":4242,"name":"2.1.332"}}
    );
    try expectRequest(core, protocol.methods.terminalWrite,
        \\{"session_id":"session:b","block_id":"block:b2","args":{"data":"1"}}
    );
    try answer(core, (try pendingId(core, .pane_write)).?, "{\"bytes_written\":1}");
    try recorder.expectPaneWrite("o", .sent);

    // Another program is in front now (the shell again, or one started later): nothing is written.
    core.command(owned_request);
    try answer(core, (try pendingId(core, .pane_write_check)).?, blocked_owned);
    try answer(core, try requestId(core, process, "block:b2"),
        \\{"child":{"pid":4000,"name":"zsh"},"foreground":{"pid":4000,"name":"zsh"}}
    );
    try recorder.expectPaneWrite("o", .changed);

    // The processes could not be read: nothing is written, and the answer can be given again.
    core.command(owned_request);
    try answer(core, (try pendingId(core, .pane_write_check)).?, blocked_owned);
    try answerError(core, try requestId(core, process, "block:b2"), "internal");
    try recorder.expectPaneWrite("o", .not_sent);

    // The link drops while the processes are asked for: nothing was written.
    core.command(owned_request);
    try answer(core, (try pendingId(core, .pane_write_check)).?, blocked_owned);
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    core.command("{\"op\":\"fit\",\"block\":\"none\"}");
    try recorder.expectPaneWrite("o", .not_sent);
    try testing.expectEqual(0, sent(core));
}

test "paneWrite keeps the check of the record alone when the server names no owner or no foreground process (#32)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    const process = protocol.methods.terminalProcess;
    const before = queuedFor(core, process, "block:b2");

    // No owner in the record (an older server): written without asking for the processes.
    core.command(owned_request);
    try answer(core, (try pendingId(core, .pane_write_check)).?,
        \\{"records":[{"id":"","state":"blocked","kind":"permission","updated_at":"2026-11-21T09:00:00Z"}]}
    );
    try testing.expectEqual(before, queuedFor(core, process, "block:b2"));
    try answer(core, (try pendingId(core, .pane_write)).?, "{\"bytes_written\":1}");
    try recorder.expectPaneWrite("o", .sent);

    // An owner, and a server that cannot tell which process is in front: written.
    core.command(owned_request);
    try answer(core, (try pendingId(core, .pane_write_check)).?, blocked_owned);
    try answer(core, try requestId(core, process, "block:b2"),
        \\{"child":{"pid":4000,"name":"zsh"},"last_exit":null}
    );
    try answer(core, (try pendingId(core, .pane_write)).?, "{\"bytes_written\":1}");
    try recorder.expectPaneWrite("o", .sent);
}

test "ownerPid and ownerInFront: the record's owner against the pane's foreground process (#32)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const status = try std.json.parseFromSliceLeaky(std.json.Value, a,
        \\{"records":[{"id":"build","state":"working","owner":{"pid":7,"name":"make"}},
        \\{"id":"","state":"blocked","owner":{"pid":4242,"name":"2.1.332"}},
        \\{"id":"old","state":"blocked"},{"id":"odd","state":"blocked","owner":{"pid":"4242"}}]}
    , .{});
    try testing.expectEqual(@as(?i64, 4242), core_mod.ownerPid("", status));
    try testing.expectEqual(@as(?i64, 7), core_mod.ownerPid("build", status));
    try testing.expectEqual(@as(?i64, null), core_mod.ownerPid("old", status));
    try testing.expectEqual(@as(?i64, null), core_mod.ownerPid("odd", status));
    try testing.expectEqual(@as(?i64, null), core_mod.ownerPid("none", status));

    const front = try std.json.parseFromSliceLeaky(std.json.Value, a,
        \\{"child":{"pid":4000},"foreground":{"pid":4242}}
    , .{});
    try testing.expect(core_mod.ownerInFront(4242, front));
    try testing.expect(!core_mod.ownerInFront(4000, front));
    // No foreground process in the answer: nothing to compare with.
    try testing.expect(core_mod.ownerInFront(4242, try std.json.parseFromSliceLeaky(std.json.Value, a, "{\"child\":{\"pid\":4242}}", .{})));
    try testing.expect(core_mod.ownerInFront(4242, .null));
}

// ------------------------------------------------------------- paneScreen

const screen_request =
    \\{"op":"paneScreen","tag":"s","session":"session:b","block":"block:b2"}
;

test "paneScreen reads the last lines of a pane no view shows, in a session that is not selected (#32)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));

    // All of the text fits in the answer: its last lines, without the blank ones.
    core.command(screen_request);
    try expectRequest(core, protocol.methods.terminalFormat, live_screen_format);
    try answer(core, (try pendingId(core, .pane_screen)).?,
        \\{"content":"$ make\n\nDo you want to proceed?\n  1. Yes\n  2. No\n\n\n","total":50,"eof":true}
    );
    try recorder.expectPaneScreen("s", "$ make\nDo you want to proceed?\n1. Yes\n2. No");

    // More text than fits: the answer names it, and its end is read from where the last
    // bytes start. The line the read starts inside of is left out.
    core.command(screen_request);
    try answer(core, (try pendingId(core, .pane_screen)).?,
        \\{"content":"1\n2\n3","id":7,"total":20000}
    );
    try expectRequest(core, protocol.methods.terminalBlobRead,
        \\{"session_id":"session:b","block_id":"block:b2","args":{"id":7,"offset":11808,"max_bytes":49152}}
    );
    try answer(core, (try pendingId(core, .pane_screen_tail)).?,
        \\{"id":7,"data":"f a cut line\nDo you want to proceed?\n  1. Yes\n","total":20000,"eof":true}
    );
    try recorder.expectPaneScreen("s", "Do you want to proceed?\n1. Yes");
    try testing.expectEqual(0, recorder.errors.items.len);
}

/// The `terminal.format` of a `paneScreen`: only the live screen (#624). A server below API
/// revision 37 ignores `area` and answers with the scrollback and the screen.
const live_screen_format =
    \\{"session_id":"session:b","block_id":"block:b2","args":{"trim":true,"max_bytes":8192,"area":{"from":{"tag":"active","x":0,"y":0}}}}
;

/// Ask for the screen of `screen_request`, answer it with `content` (all of the text), and
/// expect `lines`.
fn expectScreenOf(core: *Core, recorder: *Recorder, content: []const u8, lines: []const u8) !void {
    core.command(screen_request);
    try expectRequest(core, protocol.methods.terminalFormat, live_screen_format);
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    var reply: std.Io.Writer.Allocating = .init(arena.allocator());
    try std.json.Stringify.value(.{ .content = content, .total = content.len, .eof = true }, .{}, &reply.writer);
    try answer(core, (try pendingId(core, .pane_screen)).?, reply.written());
    try recorder.expectPaneScreen("s", lines);
}

test "paneScreen asks for the live screen and reads the answer the same way whether area was honoured or not (#624)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();

    // A full screen of a program that draws its choices below the cursor. It has more lines
    // with text than a notification shows, so the screen alone (API 37) and the scrollback
    // with the screen (an older server) give the same lines.
    const tui = "$ claude\n● Update(main.zig)\n╭───────────────╮\n│ Edit main.zig │\n╰───────────────╯\n" ++
        "Do you want to make this edit?\n❯ 1. Yes\n  2. Yes, allow all edits\n  3. No\n\nEsc to cancel\n\n";
    const tui_lines = "$ claude\n● Update(main.zig)\nEdit main.zig\nDo you want to make this edit?\n" ++
        "❯ 1. Yes\n2. Yes, allow all edits\n3. No\nEsc to cancel";
    try expectScreenOf(core, &recorder, tui, tui_lines);
    try expectScreenOf(core, &recorder, "$ seq 1 3\n1\n2\n3\n" ++ tui, tui_lines);

    // Just after `clear`, the screen holds two lines. With area honoured only those two are
    // left; an older server still sends the lines above them, which no longer show.
    const cleared = "$ make\nDo you want to proceed?\n\n\n\n\n\n\n";
    try expectScreenOf(core, &recorder, cleared, "$ make\nDo you want to proceed?");
    try expectScreenOf(core, &recorder, "old 1\nold 2\n" ++ cleared, "old 1\nold 2\n$ make\nDo you want to proceed?");
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "paneScreen answers with no lines when the text cannot be read (#32)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();

    core.command(screen_request);
    try answerError(core, (try pendingId(core, .pane_screen)).?, "not_found");
    try recorder.expectPaneScreen("s", "");

    // More text remains and the server does not say how long it is (an older server).
    core.command(screen_request);
    try answer(core, (try pendingId(core, .pane_screen)).?, "{\"content\":\"1\\n2\",\"id\":7}");
    try recorder.expectPaneScreen("s", "");

    // The read of the end fails, or does not reach the end.
    core.command(screen_request);
    try answer(core, (try pendingId(core, .pane_screen)).?, "{\"content\":\"1\",\"id\":7,\"total\":20000}");
    try answerError(core, (try pendingId(core, .pane_screen_tail)).?, "not_found");
    try recorder.expectPaneScreen("s", "");
    core.command(screen_request);
    try answer(core, (try pendingId(core, .pane_screen)).?, "{\"content\":\"1\",\"id\":7,\"total\":20000}");
    try answer(core, (try pendingId(core, .pane_screen_tail)).?, "{\"id\":7,\"data\":\"x\\ny\\n\",\"total\":20000,\"eof\":false}");
    try recorder.expectPaneScreen("s", "");

    // The link drops while the text is asked for, and nothing waits for the next link.
    core.command(screen_request);
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    core.command("{\"op\":\"fit\",\"block\":\"none\"}");
    try recorder.expectPaneScreen("s", "");
    core.command(screen_request);
    try recorder.expectPaneScreen("s", "");
    try testing.expectEqual(0, sent(core));
    try testing.expectEqual(0, recorder.errors.items.len);
}

test "live: paneScreen reads the last lines of a terminal the core has no pane of (#32)" {
    const url = try liveUrl();
    const gpa = testing.allocator;
    var arena: std.heap.ArenaAllocator = .init(gpa);
    defer arena.deinit();
    const a = arena.allocator();
    var desk: Live = undefined;
    try desk.open(url);
    defer desk.close();
    desk.prefix = core_prefix;

    const near = try desk.createLabelled(core_prefix ++ "screen-near");
    defer desk.remove(near.session);
    const far = try desk.createLabelled(core_prefix ++ "screen-far");
    defer desk.remove(far.session);

    var recorder: Recorder = .{};
    defer recorder.deinit();
    var gate: Gate = .{};
    const core = try Core.create(gpa, recorder.host(), gate.net(), 1);
    defer core.destroy();
    defer gate.set(false);
    fenceOthers(core);
    core.connect(url, null);
    core.selectSession(near.session);
    pin(core);
    try expectCoreOn(core, &desk, near.session);
    gate.set(true);
    _ = try expectLive(&recorder, a, .{ .session = far.session, .tabs = 1, .selected = false, .program = true });

    // More text than one answer holds, so that the end is read apart; then the lines to find.
    _ = try desk.callOn(far.session, protocol.methods.terminalWrite, protocol.terminalWrite(gpa, far.session, far.block, "seq 1 3000; printf 'velo %s\\n  1. Yes\\n' screen-check\n"));
    for (0..100) |_| {
        try std.Io.sleep(testing.io, .fromMilliseconds(100), .awake);
        try liveCommand(core, &desk, far.session, "{{\"op\":\"paneScreen\",\"tag\":\"live\",\"session\":\"{s}\",\"block\":\"{s}\"}}", .{ far.session, far.block });
        const text = for (0..50) |_| {
            core.command("{\"op\":\"fit\",\"block\":\"none\"}");
            recorder.lock.lock();
            const got = recorder.screens.pop();
            recorder.lock.unlock();
            if (got) |s| {
                gpa.free(s.tag);
                break s.text;
            }
            try std.Io.sleep(testing.io, .fromMilliseconds(20), .awake);
        } else return error.NoScreenAnswer;
        defer gpa.free(text);
        // The shell's prompt may follow; the printed lines are among the last ones, in order.
        if (std.mem.find(u8, text, "velo screen-check\n1. Yes")) |_| return;
    }
    return error.TestExpectedEqual;
}

test "screenTail: the last lines with text, without frames, each of a bounded length (#32)" {
    const expectLines = struct {
        fn call(want: []const u8, text: []const u8, whole: bool) !void {
            const got = try core_mod.screenTail(testing.allocator, text, whole);
            defer testing.allocator.free(got);
            try testing.expectEqualStrings(want, got);
        }
    }.call;
    try expectLines("", "", true);
    try expectLines("", "\n \n\t\n", true);
    try expectLines("one", "one", true);
    // A read that starts inside a line leaves that line out.
    try expectLines("", "one", false);
    try expectLines("two", "one\r\ntwo\r\n", false);
    // At most `screen_lines` lines, the last ones, in the order of the screen.
    try testing.expectEqual(8, core_mod.screen_lines);
    try expectLines("3\n4\n5\n6\n7\n8\n9\n10", "1\n2\n3\n\n4\n5\n6\n7\n8\n9\n10\n\n", true);
    // A frame's rules are no lines, and its sides are no part of one.
    try expectLines("Bash command\nrm -rf build\nDo you want to proceed?\n❯ 1. Yes",
        \\╭──────────────────────────╮
        \\│ Bash command             │
        \\│   rm -rf build           │
        \\│ Do you want to proceed?  │
        \\│ ❯ 1. Yes                 │
        \\╰──────────────────────────╯
    , true);
    // A long line is cut at a character, and says so.
    try testing.expectEqual(120, core_mod.screen_line_bytes);
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    // `n` times "가", which is three bytes.
    const ga = struct {
        fn call(arena_gpa: std.mem.Allocator, n: usize) ![]const u8 {
            const out = try arena_gpa.alloc(u8, n * 3);
            for (0..n) |i| @memcpy(out[i * 3 ..][0..3], "가");
            return out;
        }
    }.call;
    try expectLines(try std.mem.concat(a, u8, &.{ "x\n", try ga(a, 40), "…" }), try std.mem.concat(a, u8, &.{ "x\n", try ga(a, 50) }), true);
    try expectLines(try ga(a, 40), try ga(a, 40), true);
    try expectLines(try std.mem.concat(a, u8, &.{ "a", try ga(a, 39), "…" }), try std.mem.concat(a, u8, &.{ "a", try ga(a, 40) }), true);
}

const PromptCheck = struct {
    mode: u64,
    process: u64,

    fn latest(core: *Core) !PromptCheck {
        return .{
            .mode = try requestId(core, protocol.methods.terminalInputMode, term_block),
            .process = try requestId(core, protocol.methods.terminalProcess, term_block),
        };
    }
};

const readline_mode = "{\"echo\":false,\"canonical\":false,\"signals\":true}";
const silent_mode = "{\"echo\":false,\"canonical\":true,\"signals\":true}";
const echo_mode = "{\"echo\":true,\"canonical\":true,\"signals\":true}";
const bash_process = "{\"foreground\":{\"name\":\"bash\"}}";

test "preedit: readline may draw; silent reads, password programs and unusable replies may not" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const view = core.entries.get(term_block).?.pane;
    const Case = struct { mode: []const u8, proc: []const u8 = bash_process, visible: bool = false };
    for ([_]Case{
        .{ .mode = readline_mode, .visible = true },
        .{ .mode = echo_mode, .visible = true },
        .{ .mode = silent_mode },
        .{ .mode = readline_mode, .proc = "{\"foreground\":{\"name\":\"sudo\"},\"child\":{\"name\":\"bash\"}}" },
        .{ .mode = echo_mode, .proc = "{\"foreground\":{\"name\":\"passwd\"}}" },
        .{ .mode = "{}" },
        .{ .mode = "{\"echo\":\"false\",\"canonical\":true}" },
        .{ .mode = readline_mode, .proc = "{\"foreground\":null,\"child\":{\"name\":\"bash\"}}" },
        .{ .mode = readline_mode, .proc = "{\"foreground\":{\"name\":\"\"}}" },
    }) |case| {
        core.panePreedit(term_block, "한");
        const check = try PromptCheck.latest(core);
        try answer(core, check.mode, case.mode);
        try testing.expectEqualStrings("", view.preeditLocked());
        try answer(core, check.process, case.proc);
        try testing.expectEqualStrings(if (case.visible) "한" else "", view.preeditLocked());
        core.panePreedit(term_block, "");
    }
    for ([_][]const u8{ "not_found", "method_not_found", "internal" }) |code| {
        core.panePreedit(term_block, "안");
        const check = try PromptCheck.latest(core);
        try answer(core, check.process, bash_process);
        try answerError(core, check.mode, code);
        try testing.expectEqualStrings("", view.preeditLocked());
        core.panePreedit(term_block, "");
    }
}

test "preedit: coalesced edits, process changes and reconnects cannot reuse a stale permission" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const view = core.entries.get(term_block).?.pane;
    core.panePreedit(term_block, "ㅎ");
    const first = try PromptCheck.latest(core);
    core.panePreedit(term_block, "하");
    core.panePreedit(term_block, "한");
    try testing.expectEqual(first, try PromptCheck.latest(core));
    try answer(core, first.process, bash_process);
    try answer(core, first.mode, readline_mode);
    try testing.expectEqualStrings("", view.preeditLocked());
    const latest = try PromptCheck.latest(core);
    try testing.expect(latest.mode > first.mode);
    try answer(core, latest.mode, readline_mode);
    try answer(core, latest.process, bash_process);
    try testing.expectEqualStrings("한", view.preeditLocked());
    // A second client can move Bash from its line editor into read -s without changing PID.
    core.panePreedit(term_block, "한국");
    try testing.expectEqualStrings("", view.preeditLocked());
    const silent = try PromptCheck.latest(core);
    try answer(core, silent.process, bash_process);
    try answer(core, silent.mode, silent_mode);
    try testing.expectEqualStrings("", view.preeditLocked());
    // A foreground change invalidates even a stationary composition.
    try blockEvent(core, "session:a", term_block, "process_changed", "{}");
    const back = try PromptCheck.latest(core);
    try answer(core, back.mode, readline_mode);
    try answer(core, back.process, bash_process);
    try testing.expectEqualStrings("한국", view.preeditLocked());
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    try testing.expectEqualStrings("", view.preeditLocked());
    try bootstrapAgain(core, me);
    const restored = try PromptCheck.latest(core);
    try answer(core, restored.process, bash_process);
    try answer(core, restored.mode, readline_mode);
    try testing.expectEqualStrings("한국", view.preeditLocked());
    // Finish and start another composition before the old pair returns.
    core.panePreedit(term_block, "한국어");
    const late = try PromptCheck.latest(core);
    core.panePreedit(term_block, "");
    core.panePreedit(term_block, "ㅁ");
    const next = try PromptCheck.latest(core);
    try answer(core, late.process, bash_process);
    try answer(core, late.mode, readline_mode);
    try testing.expectEqualStrings("", view.preeditLocked());
    try answer(core, next.mode, readline_mode);
    try answerError(core, next.process, "internal");
    try testing.expectEqualStrings("", view.preeditLocked());
}

test "Core: the app reads the link under a finger as JSON and can underline it" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    core.lock.lock();
    const term = core.entries.get(term_block).?.pane;
    term.write("\x1b[2J\x1b[Hsee https://example.com/a src/b.kt:7");
    const cs = term.cellSizeLocked();
    const origin = term.originLocked();
    core.lock.unlock();
    const Tap = struct {
        fn x(o: f32, w: u32, col: u32) f32 {
            return o + @as(f32, @floatFromInt(col * w + w / 2));
        }
    };
    const row0 = origin.y + @as(f32, @floatFromInt(cs.h / 2));

    const url = (try core.paneLink(testing.allocator, term_block, Tap.x(origin.x, cs.w, 6), row0)) orelse return error.NoLink;
    defer testing.allocator.free(url);
    try testing.expectEqualStrings("{\"kind\":\"url\",\"target\":\"https://example.com/a\",\"line\":0,\"col\":0,\"set\":false,\"shown\":true}", url);
    const path = (try core.paneLink(testing.allocator, term_block, Tap.x(origin.x, cs.w, 28), row0)) orelse return error.NoLink;
    defer testing.allocator.free(path);
    try testing.expectEqualStrings("{\"kind\":\"file\",\"target\":\"src/b.kt\",\"line\":7,\"col\":0,\"set\":false,\"shown\":true}", path);
    try testing.expect((try core.paneLink(testing.allocator, term_block, Tap.x(origin.x, cs.w, 1), row0)) == null);
    try testing.expect((try core.paneLink(testing.allocator, "block:none", Tap.x(origin.x, cs.w, 6), row0)) == null);

    try testing.expect(core.paneMarkLink(term_block, Tap.x(origin.x, cs.w, 6), row0));
    try testing.expect(term.link_mark != null);
    core.paneUnmarkLink(term_block);
    try testing.expect(term.link_mark == null);
    try testing.expect(!core.paneMarkLink(term_block, Tap.x(origin.x, cs.w, 1), row0));
    try testing.expect(!core.paneMarkLink("block:none", 0, 0));
    core.paneUnmarkLink("block:none");

    // A hyperlink a program set under other text says so.
    core.lock.lock();
    term.write("\x1b[2J\x1b[H\x1b]8;;https://evil.example/\x1b\\click\x1b]8;;\x1b\\");
    core.lock.unlock();
    const set = (try core.paneLink(testing.allocator, term_block, Tap.x(origin.x, cs.w, 2), row0)) orelse return error.NoLink;
    defer testing.allocator.free(set);
    try testing.expectEqualStrings("{\"kind\":\"url\",\"target\":\"https://evil.example/\",\"line\":0,\"col\":0,\"set\":true,\"shown\":false}", set);
}

test "Core: a tap on a pane whose program takes the mouse is a left click at the tapped cell" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const entry = core.entries.get(term_block).?;
    entry.stream.?.live_snapshot.store(true, .release);
    core.lock.lock();
    entry.pane.setFontSizePx(10);
    const cs = entry.pane.cellSizeLocked();
    const origin = entry.pane.originLocked();
    core.lock.unlock();
    const x = origin.x + @as(f32, @floatFromInt(3 * cs.w + cs.w / 2));
    const y = origin.y + @as(f32, @floatFromInt(1 * cs.h + cs.h / 2));

    // A shell does not take the mouse: the tap is the app's own, and nothing is sent.
    try testing.expect(!core.paneClick(term_block, x, y));
    try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.blockEvent));

    entry.pane.write("\x1b[?1000h\x1b[?1006h");
    try testing.expect(core.paneClick(term_block, x, y));
    try testing.expectEqual(@as(usize, 2), queued(core, protocol.methods.blockEvent));
    core.lock.lock();
    const items = core.outbox.items;
    const press = items[items.len - 2];
    const release = items[items.len - 1];
    core.lock.unlock();
    for ([_][]const u8{ press, release }) |text| {
        try testing.expect(std.mem.find(u8, text, "\"type\":\"mouse\"") != null);
        try testing.expect(std.mem.find(u8, text, "\"button\":\"left\"") != null);
        try testing.expect(std.mem.find(u8, text, "\"x\":3,\"y\":1") != null);
    }
    try testing.expect(std.mem.find(u8, press, "\"action\":\"press\"") != null);
    try testing.expect(std.mem.find(u8, release, "\"action\":\"release\"") != null);

    // In the margin there is no cell to click, and an unknown pane takes nothing.
    try testing.expect(!core.paneClick(term_block, -50, y));
    try testing.expect(!core.paneClick("block:none", x, y));
    try testing.expectEqual(@as(usize, 2), queued(core, protocol.methods.blockEvent));
}

test "Core: a held TUI snapshot sends no click until the data stream is live" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const entry = core.entries.get(term_block).?;
    const stream = entry.stream.?;
    entry.pane.write("\x1b[?1000h");
    stream.live_snapshot.store(false, .release);
    try testing.expect(!core.paneClick(term_block, 30, 30));
    try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.blockEvent));
    stream.live_snapshot.store(true, .release);
    try testing.expect(core.paneClick(term_block, 30, 30));
    try testing.expectEqual(@as(usize, 2), queued(core, protocol.methods.blockEvent));
}

test "Core: a tap on a terminal this device has not taken, or is taking, clicks nothing" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    // Another client sized the terminal: the tap takes it and refits the program, so a click
    // at the old layout's cell would land on something else.
    const core = try withTerminal(&recorder, "client:someone-else");
    defer core.destroy();
    const entry = core.entries.get(term_block).?;
    entry.stream.?.live_snapshot.store(true, .release);
    entry.pane.write("\x1b[?1000h");
    try testing.expect(!core.paneClick(term_block, 30, 30));
    core.lock.lock();
    entry.size.owned = true;
    entry.size.take_inflight = true;
    core.lock.unlock();
    try testing.expect(!core.paneClick(term_block, 30, 30));
    try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.blockEvent));
    core.lock.lock();
    entry.size.take_inflight = false;
    core.lock.unlock();
    try testing.expect(core.paneClick(term_block, 30, 30));
}

test "Core: download_begin is asked for the pane's file, and the answer reaches the app as JSON" {
    const Worker = struct {
        answer: ?[]u8 = null,
        err: ?anyerror = null,
        if_none_match: ?[]const u8 = null,
        fn begin(w: *@This(), core: *Core) void {
            w.answer = core.downloadBegin(testing.allocator, term_block, "src/a.kt", w.if_none_match, core.downloadGeneration()) catch |err| blk: {
                w.err = err;
                break :blk null;
            };
        }
    };
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const cases = [_]struct { match: ?[]const u8, reply: []const u8, err: bool, want: []const u8 }{
        .{
            .match = null,
            .reply = "{\"ticket\":\"AAECAwQFBgcICQoLDA0ODw\",\"expires_in_ms\":30000,\"path\":\"/home/me/src/a.kt\",\"name\":\"a.kt\",\"size\":12,\"modified_at\":\"2026-11-22T00:00:00Z\",\"version\":\"v1\"}",
            .err = false,
            .want = "{\"status\":\"ok\",\"ticket\":\"AAECAwQFBgcICQoLDA0ODw\",\"path\":\"/home/me/src/a.kt\",\"name\":\"a.kt\",\"size\":12,\"version\":\"v1\"}",
        },
        .{
            .match = "v1",
            .reply = "{\"not_modified\":true,\"path\":\"/home/me/src/a.kt\",\"name\":\"a.kt\",\"size\":12,\"modified_at\":\"2026-11-22T00:00:00Z\",\"version\":\"v1\"}",
            .err = false,
            .want = "{\"status\":\"not_modified\",\"path\":\"/home/me/src/a.kt\",\"name\":\"a.kt\",\"size\":12,\"version\":\"v1\"}",
        },
        .{ .match = null, .reply = "not_found", .err = true, .want = "{\"status\":\"error\",\"code\":\"not_found\",\"message\":\"no\"}" },
    };
    for (cases) |case| {
        var worker: Worker = .{ .if_none_match = case.match };
        {
            const t = try std.Thread.spawn(.{}, Worker.begin, .{ &worker, core });
            defer t.join();
            const id = for (0..200) |_| {
                if (try pendingId(core, .download)) |id| break id;
                try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
            } else return error.NoDownloadRequest;
            const request = try lastQueued(core, protocol.methods.downloadBegin);
            defer testing.allocator.free(request);
            try testing.expect(std.mem.find(u8, request, "\"path\":\"src/a.kt\"") != null);
            try testing.expect(std.mem.find(u8, request, "\"ref\":\"download:") != null);
            try testing.expectEqual(case.match != null, std.mem.find(u8, request, "\"if_none_match\":\"v1\"") != null);
            if (case.err) try answerError(core, id, case.reply) else try answer(core, id, case.reply);
        }
        try testing.expectEqual(@as(?anyerror, null), worker.err);
        const got = worker.answer orelse return error.NoAnswer;
        defer testing.allocator.free(got);
        try testing.expectEqualStrings(case.want, got);
        try testing.expect((try pendingId(core, .download)) == null);
    }
    try testing.expectError(error.UnknownBlock, core.downloadBegin(testing.allocator, "block:none", "a", null, core.downloadGeneration()));
}

test "Core: a cancel or a lost link ends a download_begin that waits for its answer" {
    const Worker = struct {
        err: ?anyerror = null,
        generation: u64,
        fn begin(w: *@This(), core: *Core) void {
            if (core.downloadBegin(testing.allocator, term_block, "a.png", null, w.generation)) |got| testing.allocator.free(got) else |err| w.err = err;
        }
    };
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    for ([_]anyerror{ error.Canceled, error.NotConnected }) |want| {
        var worker: Worker = .{ .generation = core.downloadGeneration() };
        {
            const t = try std.Thread.spawn(.{}, Worker.begin, .{ &worker, core });
            defer t.join();
            for (0..200) |_| {
                if (try pendingId(core, .download) != null) break;
                try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
            } else return error.NoDownloadRequest;
            if (want == error.Canceled) core.downloadCancel() else {
                core.lock.lock();
                core.linkEnded();
                core.lock.unlock();
            }
        }
        try testing.expectEqual(@as(?anyerror, want), worker.err);
        try testing.expect((try pendingId(core, .download)) == null);
    }
}

test "Core: a cancel before download_begin asks, such as one between a download's steps, still counts" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const generation = core.downloadGeneration();
    core.downloadCancel();
    try testing.expectError(error.Canceled, core.downloadBegin(testing.allocator, term_block, "a.png", null, generation));
    try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.downloadBegin));
    try testing.expectError(error.Canceled, core.downloadFetch("AAECAwQFBgcICQoLDA0ODw", 1, null, generation));
}

// ------------------------------------------------------------ port forwards (#226)

/// A port of the loopback address that nothing listens on now.
fn freePort() !u16 {
    var address: std.Io.net.IpAddress = .{ .ip4 = .loopback(0) };
    var listener = try address.listen(testing.io, .{});
    defer listener.deinit(testing.io);
    return listener.socket.address.getPort();
}

fn connectLoopback(port: u16) !std.Io.net.Stream {
    var address: std.Io.net.IpAddress = .{ .ip4 = .loopback(port) };
    return address.connect(testing.io, .{ .mode = .stream });
}

/// The id of the one request the core waits for on another thread (`Pending.ask`), once
/// it is there. It must be the newest queued `method`.
fn waitAsk(core: *Core, method: []const u8) !u64 {
    for (0..400) |_| {
        if (try pendingId(core, .ask)) |id| {
            const text = lastQueued(core, method) catch return error.WrongRequest;
            defer testing.allocator.free(text);
            var buf: [32]u8 = undefined;
            if (std.mem.find(u8, text, try std.fmt.bufPrint(&buf, "\"id\":\"{d}\"", .{id})) == null) return error.WrongRequest;
            return id;
        }
        try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
    }
    return error.NoRequest;
}

/// Waits for the request `method` that another thread waits on, checks that it holds
/// `part`, and answers it with `payload`. Checked first: the answer lets the core go on.
fn answerAsk(core: *Core, method: []const u8, part: []const u8, payload: []const u8) !void {
    const id = try waitAsk(core, method);
    try expectQueued(core, method, part);
    try answer(core, id, payload);
}

fn expectQueued(core: *Core, method: []const u8, part: []const u8) !void {
    const text = try lastQueued(core, method);
    defer testing.allocator.free(text);
    if (std.mem.find(u8, text, part) == null) {
        std.debug.print("{s} lacks {s}\n", .{ text, part });
        return error.TestUnexpectedResult;
    }
}

const ForwardWorker = struct {
    port: u16,
    answer: ?[]u8 = null,
    err: ?anyerror = null,

    fn open(w: *ForwardWorker, core: *Core) void {
        w.answer = core.forwardOpen(testing.allocator, term_block, "localhost", w.port) catch |err| blk: {
            w.err = err;
            break :blk null;
        };
    }

    fn deinit(w: *ForwardWorker) void {
        if (w.answer) |a| testing.allocator.free(a);
    }
};

/// Opens a forward of `localhost:port`, whose block the server names `block:fwd`.
fn openForward(core: *Core, port: u16) !void {
    var worker: ForwardWorker = .{ .port = port };
    defer worker.deinit();
    {
        const t = try std.Thread.spawn(.{}, ForwardWorker.open, .{ &worker, core });
        defer t.join();
        try answer(core, try waitAsk(core, "session.new_block"), "{\"block_id\":\"block:fwd\",\"revision\":1}");
    }
    if (worker.err) |err| return err;
}

/// The forwards in the last state.
fn lastForwards(recorder: *Recorder, arena: std.mem.Allocator) ![]std.json.Value {
    const value = try recorder.lastValue(arena, "forwards");
    if (value != .array) return error.NotAnArray;
    return value.array.items;
}

/// Waits until the last state says the first forward relays `count` connections.
fn waitConnections(recorder: *Recorder, count: i64) !void {
    for (0..400) |_| {
        var arena: std.heap.ArenaAllocator = .init(testing.allocator);
        defer arena.deinit();
        const forwards = try lastForwards(recorder, arena.allocator());
        if (forwards.len > 0 and model.int(model.get(forwards[0], "connections")) == count) return;
        try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
    }
    return error.ConnectionsNotReported;
}

/// A browser's connection to the forward asks for a stream of its block; the refused
/// stream resets the connection.
fn expectRefusedStream(core: *Core, recorder: *Recorder, port: u16) !void {
    const browser = try connectLoopback(port);
    defer browser.close(testing.io);
    const id = try waitAsk(core, protocol.methods.dataConnect);
    // Read before the answer: none comes before it, so this is the request of `id`.
    try expectQueued(core, protocol.methods.dataConnect, "\"block_id\":\"block:fwd\",\"data_ref_id\":\"conn:");
    try expectQueued(core, protocol.methods.dataConnect, "\"subprotocol\":\"rex.data.bytes.v1\"");
    try waitConnections(recorder, 1);
    try answerError(core, id, "internal");
    var buffer: [16]u8 = undefined;
    var data: [1][]u8 = .{&buffer};
    try testing.expectError(error.ConnectionResetByPeer, browser.read(testing.io, &data));
    try waitConnections(recorder, 0);
}

test "Core: a forward makes a dial tunnel for the link's host and port, and listens on that port of the phone" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const port = try freePort();

    var worker: ForwardWorker = .{ .port = port };
    defer worker.deinit();
    {
        const t = try std.Thread.spawn(.{}, ForwardWorker.open, .{ &worker, core });
        defer t.join();
        const id = try waitAsk(core, "session.new_block");
        try expectQueued(core, "session.new_block", try std.fmt.allocPrint(arena.allocator(),
            \\"payload":{{"session_id":"session:a","flavor":"com.superlogical.tunnel.dial","options":{{"host":"localhost","port":{d},"client_address":"127.0.0.1:{d}"}}}}
        , .{ port, port }));
        try answer(core, id, "{\"block_id\":\"block:fwd\",\"revision\":1}");
    }
    try testing.expectEqual(@as(?anyerror, null), worker.err);
    const ok = try std.fmt.allocPrint(arena.allocator(), "{{\"status\":\"ok\",\"port\":{d}}}", .{port});
    try testing.expectEqualStrings(ok, worker.answer.?);

    const forwards = try lastForwards(&recorder, arena.allocator());
    try testing.expectEqual(@as(usize, 1), forwards.len);
    try testing.expectEqualStrings("block:fwd", model.str(model.get(forwards[0], "block")).?);
    try testing.expectEqualStrings("localhost", model.str(model.get(forwards[0], "host")).?);
    try testing.expectEqual(@as(?i64, port), model.int(model.get(forwards[0], "port")));
    try testing.expectEqual(@as(?i64, port), model.int(model.get(forwards[0], "localPort")));
    try testing.expectEqual(@as(?i64, 0), model.int(model.get(forwards[0], "connections")));

    // A second tap on the same link uses the same forward.
    const made = queued(core, "session.new_block");
    const again = try core.forwardOpen(testing.allocator, term_block, "localhost", port);
    defer testing.allocator.free(again);
    try testing.expectEqualStrings(ok, again);
    try testing.expectEqual(made, queued(core, "session.new_block"));

    try expectRefusedStream(core, &recorder, port);

    // Closing it closes its block and stops listening.
    try core.forwardClose("block:fwd");
    try expectQueued(core, protocol.methods.closeBlock, "\"block_id\":\"block:fwd\"");
    try testing.expectEqual(@as(usize, 0), (try lastForwards(&recorder, arena.allocator())).len);
    try testing.expectError(error.ConnectionRefused, connectLoopback(port));
}

test "Core: a server without tunnel blocks is too old to forward ports, and the phone's port is given back" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const port = try freePort();
    var worker: ForwardWorker = .{ .port = port };
    defer worker.deinit();
    {
        const t = try std.Thread.spawn(.{}, ForwardWorker.open, .{ &worker, core });
        defer t.join();
        try answerError(core, try waitAsk(core, "session.new_block"), "not_found");
    }
    try testing.expectEqualStrings("{\"status\":\"error\",\"code\":\"too_old\",\"message\":\"This remote's Rex server is too old to forward ports.\"}", worker.answer.?);
    try testing.expectError(error.ConnectionRefused, connectLoopback(port));
}

test "Core: a port another program holds on the phone is replaced by a free one" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    var address: std.Io.net.IpAddress = .{ .ip4 = .loopback(0) };
    var taken = try address.listen(testing.io, .{});
    defer taken.deinit(testing.io);
    const port = taken.socket.address.getPort();

    try openForward(core, port);
    const forwards = try lastForwards(&recorder, arena.allocator());
    const local: u16 = @intCast(model.int(model.get(forwards[0], "localPort")).?);
    try testing.expect(local != port and local != 0);
    try expectQueued(core, "session.new_block", try std.fmt.allocPrint(arena.allocator(), "\"client_address\":\"127.0.0.1:{d}\"", .{local}));
    try expectRefusedStream(core, &recorder, local);
}

/// The id of one of the requests the core waits for on other threads.
fn anyAsk(core: *Core) !u64 {
    core.lock.lock();
    defer core.lock.unlock();
    var it = core.pending.iterator();
    while (it.next()) |kv| if (std.meta.activeTag(kv.value_ptr.*) == .ask) return kv.key_ptr.*;
    return error.NoRequest;
}

fn waitQueued(core: *Core, method: []const u8, count: usize) !void {
    for (0..400) |_| {
        if (queued(core, method) == count) return;
        try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
    }
    return error.NotQueued;
}

test "Core: a forward serves a limited number of connections at a time and resets the ones above it" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const port = try freePort();
    try openForward(core, port);
    const max = core_mod.forward_connections_max;
    const asked = queued(core, protocol.methods.dataConnect);

    // As many as it serves, each waiting for its stream.
    var browsers: [max]std.Io.net.Stream = undefined;
    var open: usize = 0;
    defer for (browsers[0..open]) |b| b.close(testing.io);
    while (open < max) : (open += 1) browsers[open] = try connectLoopback(port);
    try waitConnections(&recorder, max);
    try waitQueued(core, protocol.methods.dataConnect, asked + max);

    // One more is reset at once: it asks for no stream, and the earlier ones stay.
    {
        const extra = try connectLoopback(port);
        defer extra.close(testing.io);
        var buffer: [16]u8 = undefined;
        var data: [1][]u8 = .{&buffer};
        try testing.expectError(error.ConnectionResetByPeer, extra.read(testing.io, &data));
    }
    try testing.expectEqual(asked + max, queued(core, protocol.methods.dataConnect));
    try waitConnections(&recorder, max);

    // When one of them ends, the next connection is served again.
    try answerError(core, try anyAsk(core), "internal");
    try waitConnections(&recorder, max - 1);
    const next = try connectLoopback(port);
    defer next.close(testing.io);
    try waitQueued(core, protocol.methods.dataConnect, asked + max + 1);
    try waitConnections(&recorder, max);
}

test "Core: after a lost link a forward takes its block again before it asks for a stream" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const port = try freePort();
    try openForward(core, port);
    try reconnect(core, me);

    const browser = try connectLoopback(port);
    defer browser.close(testing.io);
    try answerAsk(core, protocol.methods.ownBlock, "{\"session_id\":\"session:a\",\"block_ids\":[\"block:fwd\"],\"mode\":\"take\"}", "{\"blocks\":[{\"block_id\":\"block:fwd\",\"owner\":\"client:me\"}]}");
    try answerError(core, try waitAsk(core, protocol.methods.dataConnect), "internal");
    try waitConnections(&recorder, 0);

    // Taken once per link.
    const takes = queued(core, protocol.methods.ownBlock);
    try expectRefusedStream(core, &recorder, port);
    try testing.expectEqual(takes, queued(core, protocol.methods.ownBlock));
}

test "Core: a forward of a session that is shown no more keeps its block" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const port = try freePort();
    try openForward(core, port);
    // The session stays attached when another one is shown: the block is not taken again
    // and the session is not attached again (#505).
    core.selectSession("session:b");
    const takes = queued(core, protocol.methods.ownBlock);
    const attaches = queuedFor(core, "session.attach", "session:a");

    const browser = try connectLoopback(port);
    defer browser.close(testing.io);
    try answerError(core, try waitAsk(core, protocol.methods.dataConnect), "internal");
    try waitConnections(&recorder, 0);
    try testing.expectEqual(takes, queued(core, protocol.methods.ownBlock));
    try testing.expectEqual(attaches, queuedFor(core, "session.attach", "session:a"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
}

test "Core: the sweep closes the tunnel blocks this client left behind, and only those" {
    const Sweeper = struct {
        err: ?anyerror = null,
        fn run(w: *@This(), core: *Core) void {
            core.forwardSweep() catch |err| {
                w.err = err;
            };
        }
    };
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    try openForward(core, try freePort());

    var sweeper: Sweeper = .{};
    {
        const t = try std.Thread.spawn(.{}, Sweeper.run, .{ &sweeper, core });
        defer t.join();
        try answerAsk(core, "session.list_blocks", "\"payload\":{\"session_id\":\"session:a\"}",
            \\{"blocks":[{"block_id":"block:t","creator_name":"com.superlogical.terminal","flavor":"com.superlogical.terminal.shell"},
            \\{"block_id":"block:fwd","creator_name":"com.superlogical.tunnel","flavor":"com.superlogical.tunnel.dial"},
            \\{"block_id":"block:old","creator_name":"com.superlogical.tunnel","flavor":"com.superlogical.tunnel.dial"},
            \\{"block_id":"block:theirs","creator_name":"com.superlogical.tunnel","flavor":"com.superlogical.tunnel.dial"},
            \\{"block_id":"block:listen","creator_name":"com.superlogical.tunnel","flavor":"com.superlogical.tunnel.listen"}]}
        );
        try answerAsk(core, "com.superlogical.tunnel.info", "\"block_id\":\"block:old\"", "{\"flavor\":\"dial\",\"target\":\"localhost:3000\",\"last_owner\":\"client:me\",\"connections\":0}");
        try answerAsk(core, "com.superlogical.tunnel.info", "\"block_id\":\"block:theirs\"", "{\"flavor\":\"dial\",\"target\":\"localhost:3000\",\"last_owner\":\"client:other\",\"connections\":0}");
        try answerAsk(core, "session.list_blocks", "\"payload\":{\"session_id\":\"session:b\"}", "{\"blocks\":[]}");
    }
    try testing.expectEqual(@as(?anyerror, null), sweeper.err);
    try testing.expectEqual(@as(usize, 2), queued(core, "com.superlogical.tunnel.info"));
    try testing.expectEqual(@as(usize, 1), queued(core, protocol.methods.closeBlock));
    try expectQueued(core, protocol.methods.closeBlock, "\"block_id\":\"block:old\"");
}

test "Core: a core that goes closes the blocks of its forwards first" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    const port = try freePort();
    openForward(core, port) catch |err| {
        core.destroy();
        return err;
    };
    const Destroyer = struct {
        fn run(c: *Core) void {
            c.destroy();
        }
    };
    const t = try std.Thread.spawn(.{}, Destroyer.run, .{core});
    defer t.join();
    // Closing its link ends this client on the server: nothing would know the blocks as its own.
    // The core is freed once the answer arrives: nothing reads it after.
    try answerAsk(core, protocol.methods.closeBlock, "\"block_id\":\"block:fwd\"", "{\"block_id\":\"block:fwd\",\"revision\":2}");
}

/// The id of the request `method` that another thread waits for, among several such.
fn waitAskFor(core: *Core, method: []const u8, part: []const u8) !u64 {
    var buf: [64]u8 = undefined;
    const needle = try std.fmt.bufPrint(&buf, "\"method\":\"{s}\"", .{method});
    for (0..400) |_| {
        core.lock.lock();
        defer core.lock.unlock();
        var it = core.pending.iterator();
        while (it.next()) |kv| {
            if (kv.value_ptr.* != .ask) continue;
            var id_buf: [32]u8 = undefined;
            const id_part = try std.fmt.bufPrint(&id_buf, "\"id\":\"{d}\"", .{kv.key_ptr.*});
            for (core.outbox.items) |text| {
                if (std.mem.find(u8, text, id_part) != null and std.mem.find(u8, text, needle) != null and std.mem.find(u8, text, part) != null)
                    return kv.key_ptr.*;
            }
        }
        core.lock.unlock();
        std.Io.sleep(testing.io, .fromMilliseconds(5), .awake) catch {};
        core.lock.lock();
    }
    return error.NoRequest;
}

test "Core: a forward whose block is gone on the remote is made again by the next tap" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const port = try freePort();
    try openForward(core, port);
    {
        const browser = try connectLoopback(port);
        defer browser.close(testing.io);
        try answerError(core, try waitAsk(core, protocol.methods.dataConnect), "not_found");
        try waitConnections(&recorder, 0);
    }
    var worker: ForwardWorker = .{ .port = port };
    defer worker.deinit();
    {
        const t = try std.Thread.spawn(.{}, ForwardWorker.open, .{ &worker, core });
        defer t.join();
        try answer(core, try waitAsk(core, "session.new_block"), "{\"block_id\":\"block:again\",\"revision\":2}");
    }
    // On the same port: the old forward gave it back first.
    try testing.expectEqualStrings(try std.fmt.allocPrint(arena.allocator(), "{{\"status\":\"ok\",\"port\":{d}}}", .{port}), worker.answer.?);
    const forwards = try lastForwards(&recorder, arena.allocator());
    try testing.expectEqual(@as(usize, 1), forwards.len);
    try testing.expectEqualStrings("block:again", model.str(model.get(forwards[0], "block")).?);
}

test "Core: the sweep leaves a block that became a forward while it asked about it" {
    const Sweeper = struct {
        err: ?anyerror = null,
        fn run(w: *@This(), core: *Core) void {
            core.forwardSweep() catch |err| {
                w.err = err;
            };
        }
    };
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    var sweeper: Sweeper = .{};
    const t = try std.Thread.spawn(.{}, Sweeper.run, .{ &sweeper, core });
    defer t.join();
    try answer(core, try waitAsk(core, "session.list_blocks"),
        \\{"blocks":[{"block_id":"block:fwd","creator_name":"com.superlogical.tunnel","flavor":"com.superlogical.tunnel.dial"}]}
    );
    const info = try waitAskFor(core, "com.superlogical.tunnel.info", "block:fwd");
    // Meanwhile a tap makes a forward, whose new block is the one asked about.
    var worker: ForwardWorker = .{ .port = try freePort() };
    defer worker.deinit();
    {
        const opener = try std.Thread.spawn(.{}, ForwardWorker.open, .{ &worker, core });
        defer opener.join();
        try answer(core, try waitAskFor(core, "session.new_block", "tunnel.dial"), "{\"block_id\":\"block:fwd\",\"revision\":1}");
    }
    try answer(core, info, "{\"flavor\":\"dial\",\"target\":\"localhost:3000\",\"last_owner\":\"client:me\",\"connections\":0}");
    try answer(core, try waitAskFor(core, "session.list_blocks", "session:b"), "{\"blocks\":[]}");
    try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.closeBlock));
}

test "Core: a listener takes its port again while the last one's connections wait out TIME_WAIT" {
    const io = testing.io;
    const port = try freePort();
    var first = try core_mod.listenLoopback(port);
    try testing.expectEqual(port, first.socket.address.getPort());
    {
        const browser = try connectLoopback(port);
        defer browser.close(io);
        // The phone's side ends first, as after a remote's keep-alive ran out: its socket waits.
        const accepted = try first.accept(io);
        accepted.close(io);
        var buffer: [8]u8 = undefined;
        var data: [1][]u8 = .{&buffer};
        try testing.expectEqual(@as(usize, 0), try browser.read(io, &data));
    }
    first.deinit(io);
    var second = try core_mod.listenLoopback(port);
    defer second.deinit(io);
    try testing.expectEqual(port, second.socket.address.getPort());
    // A listener still keeps its port: another forward gets a free one.
    var third = try core_mod.listenLoopback(port);
    defer third.deinit(io);
    try testing.expect(third.socket.address.getPort() != port);
}

// ------------------------------------------------- port forwards: live server

/// A web server on this machine's loopback, which is the remote's here. Each connection's
/// request is read to its end (the browser's half-close), then answered with a body that
/// names it, long enough to take many messages, and closed.
const LiveWeb = struct {
    listener: std.Io.net.Server,
    tasks: std.Io.Group = .init,
    const body_len = 300 * 1024;

    fn start(self: *LiveWeb) !void {
        var address: std.Io.net.IpAddress = .{ .ip4 = .loopback(0) };
        self.* = .{ .listener = try address.listen(testing.io, .{}) };
        try self.tasks.concurrent(testing.io, accept, .{self});
    }

    fn port(self: *const LiveWeb) u16 {
        return self.listener.socket.address.getPort();
    }

    fn stop(self: *LiveWeb) void {
        self.tasks.cancel(testing.io);
        self.listener.deinit(testing.io);
    }

    fn accept(self: *LiveWeb) std.Io.Cancelable!void {
        while (true) {
            const conn = self.listener.accept(testing.io) catch |err| switch (err) {
                error.Canceled => return error.Canceled,
                else => return,
            };
            self.tasks.concurrent(testing.io, serve, .{conn}) catch conn.close(testing.io);
        }
    }

    fn serve(conn: std.Io.net.Stream) void {
        defer conn.close(testing.io);
        var request: [512]u8 = undefined;
        var got: usize = 0;
        while (true) {
            var data: [1][]u8 = .{request[got..]};
            const n = conn.read(testing.io, &data) catch return;
            if (n == 0) break;
            got += n;
            if (got == request.len) return;
        }
        var buffer: [4096]u8 = undefined;
        var w = conn.writer(testing.io, &buffer);
        w.interface.print("HTTP/1.0 200 OK\r\n\r\nyou asked: {s}\n", .{std.mem.trimEnd(u8, request[0..got], "\r\n")}) catch return;
        w.interface.splatByteAll('.', body_len) catch return;
        w.interface.flush() catch return;
    }
};

/// What a browser gets for `request` from `port` of this machine: it sends the request,
/// half-closes, and reads to the end.
fn browse(port: u16, request: []const u8) ![]u8 {
    const conn = try connectLoopback(port);
    defer conn.close(testing.io);
    var buffer: [256]u8 = undefined;
    var w = conn.writer(testing.io, &buffer);
    try w.interface.writeAll(request);
    try w.interface.flush();
    try conn.shutdown(testing.io, .send);
    var page: std.ArrayList(u8) = .empty;
    errdefer page.deinit(testing.allocator);
    while (true) {
        var chunk: [16 * 1024]u8 = undefined;
        var data: [1][]u8 = .{&chunk};
        const n = try conn.read(testing.io, &data);
        if (n == 0) return page.toOwnedSlice(testing.allocator);
        try page.appendSlice(testing.allocator, chunk[0..n]);
    }
}

fn expectPage(page: []const u8, request: []const u8) !void {
    const head = try std.fmt.allocPrint(testing.allocator, "HTTP/1.0 200 OK\r\n\r\nyou asked: {s}\n", .{request});
    defer testing.allocator.free(head);
    try testing.expect(std.mem.startsWith(u8, page, head));
    try testing.expectEqual(head.len + LiveWeb.body_len, page.len);
}

/// A core of the server at `url` that shows `session`, once its terminal `block` is a pane.
fn liveForwardCore(recorder: *Recorder, url: []const u8, session: []const u8, block: []const u8, token: ?[]const u8) !*Core {
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    errdefer core.destroy();
    core.command("{\"op\":\"fence\",\"prefix\":\"" ++ live_label ++ "\"}");
    core.selectSession(session);
    core.connect(url, token);
    for (0..300) |_| {
        core.lock.lock();
        const shown = core.ready and core.entries.contains(block);
        core.lock.unlock();
        if (shown) return core;
        try std.Io.sleep(testing.io, .fromMilliseconds(50), .awake);
    }
    return error.NotConnected;
}

/// The tunnel blocks of `session`.
fn liveTunnels(desk: *Live, session: []const u8) !usize {
    const listed = try desk.callOn(session, protocol.methods.listBlocks, protocol.sessionView(testing.allocator, session));
    var n: usize = 0;
    for (model.items(model.get(listed, "blocks"))) |b| {
        if (std.mem.eql(u8, model.str(model.get(b, "flavor")) orelse "", protocol.tunnel_dial)) n += 1;
    }
    return n;
}

test "live: a forward relays browsers to a web server on the remote's loopback, and its close closes the block" {
    const url = try liveUrl();
    const gpa = testing.allocator;
    var desk: Live = undefined;
    try desk.open(url);
    defer desk.close();
    try desk.sweep();
    const made = try desk.create();
    defer desk.destroy(made.session);
    var web: LiveWeb = undefined;
    try web.start();
    defer web.stop();

    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try liveForwardCore(&recorder, url, made.session, made.block, null);
    defer core.destroy();
    const opened = try core.forwardOpen(gpa, made.block, "127.0.0.1", web.port());
    defer gpa.free(opened);
    const parsed = try std.json.parseFromSlice(struct { status: []const u8, port: u16 }, gpa, opened, .{});
    defer parsed.deinit();
    try testing.expectEqualStrings("ok", parsed.value.status);
    // The web server holds its own port here, so the phone side listens on another.
    try testing.expect(parsed.value.port != web.port());
    try testing.expectEqual(@as(usize, 1), try liveTunnels(&desk, made.session));

    // Two browsers at once.
    const Browser = struct {
        request: []const u8,
        page: ?[]u8 = null,
        err: ?anyerror = null,
        fn run(b: *@This(), port: u16) void {
            b.page = browse(port, b.request) catch |err| blk: {
                b.err = err;
                break :blk null;
            };
        }
    };
    var browsers = [_]Browser{ .{ .request = "GET /a" }, .{ .request = "GET /b" } };
    {
        var threads: [2]std.Thread = undefined;
        for (&browsers, &threads) |*b, *t| t.* = try std.Thread.spawn(.{}, Browser.run, .{ b, parsed.value.port });
        for (threads) |t| t.join();
    }
    for (browsers) |b| {
        defer if (b.page) |p| gpa.free(p);
        try testing.expectEqual(@as(?anyerror, null), b.err);
        try expectPage(b.page.?, b.request);
    }

    var arena: std.heap.ArenaAllocator = .init(gpa);
    defer arena.deinit();
    const forwards = try lastForwards(&recorder, arena.allocator());
    try core.forwardClose(model.str(model.get(forwards[0], "block")).?);
    try expectNoTunnels(&desk, made.session);
    try testing.expectError(error.ConnectionRefused, connectLoopback(parsed.value.port));
}

/// Waits until `session` has no tunnel block: the core sends a block's close and goes on.
fn expectNoTunnels(desk: *Live, session: []const u8) !void {
    for (0..100) |_| {
        if (try liveTunnels(desk, session) == 0) return;
        try std.Io.sleep(testing.io, .fromMilliseconds(50), .awake);
    }
    return error.TunnelLeft;
}

test "live: a core that comes back as the same client sweeps the block of the forward it left" {
    const url = try liveUrl();
    const gpa = testing.allocator;
    var desk: Live = undefined;
    try desk.open(url);
    defer desk.close();
    try desk.sweep();
    const made = try desk.create();
    defer desk.destroy(made.session);
    var web: LiveWeb = undefined;
    try web.start();
    defer web.stop();

    var before: Recorder = .{};
    defer before.deinit();
    const first = try liveForwardCore(&before, url, made.session, made.block, null);
    gpa.free(first.forwardOpen(gpa, made.block, "127.0.0.1", web.port()) catch |err| {
        first.destroy();
        return err;
    });
    first.lock.lock();
    const token = gpa.dupe(u8, first.token orelse "");
    // A stopped app: its connection drops without a close, which would end its client.
    if (first.ws) |w| if (w.conn) |c| c.shutdown();
    first.lock.unlock();
    // Its port goes, its block stays.
    first.destroy();
    const kept = try token;
    defer gpa.free(kept);
    try testing.expect(kept.len > 0);
    try testing.expectEqual(@as(usize, 1), try liveTunnels(&desk, made.session));

    var after: Recorder = .{};
    defer after.deinit();
    const second = try liveForwardCore(&after, url, made.session, made.block, kept);
    defer second.destroy();
    try second.forwardSweep();
    try expectNoTunnels(&desk, made.session);
}

test "live: a core that goes leaves no block of its forwards" {
    const url = try liveUrl();
    var desk: Live = undefined;
    try desk.open(url);
    defer desk.close();
    try desk.sweep();
    const made = try desk.create();
    defer desk.destroy(made.session);
    var web: LiveWeb = undefined;
    try web.start();
    defer web.stop();

    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try liveForwardCore(&recorder, url, made.session, made.block, null);
    testing.allocator.free(core.forwardOpen(testing.allocator, made.block, "127.0.0.1", web.port()) catch |err| {
        core.destroy();
        return err;
    });
    try testing.expectEqual(@as(usize, 1), try liveTunnels(&desk, made.session));
    core.destroy();
    try expectNoTunnels(&desk, made.session);
}

/// Whether a thread of this process is named `name` (Linux keeps it in /proc/self/task/<tid>/comm).
/// The core's threads name themselves as they start, so this waits up to five seconds
/// (the host can be loaded); it returns as soon as the name is there.
fn threadNamed(name: []const u8) !bool {
    for (0..500) |_| {
        var dir = try std.Io.Dir.openDirAbsolute(testing.io, "/proc/self/task", .{ .iterate = true });
        defer dir.close(testing.io);
        var it = dir.iterate();
        while (try it.next(testing.io)) |entry| {
            var path_buf: [64]u8 = undefined;
            const path = try std.fmt.bufPrint(&path_buf, "{s}/comm", .{entry.name});
            var buf: [32]u8 = undefined;
            const comm = dir.readFile(testing.io, path, &buf) catch continue;
            if (std.mem.eql(u8, std.mem.trimEnd(u8, comm, "\n"), name)) return true;
        }
        try std.Io.sleep(testing.io, .fromMilliseconds(10), .awake);
    }
    return false;
}

test "Core: its threads carry names a trace tells apart, a pane's with the end of its block id (#339)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    try testing.expect(try threadNamed("velo-control"));
    // `block:t`: what follows `block:`, at most its last four bytes.
    try testing.expect(try threadNamed("velo-data-t"));
}

/// `session:a` at `revision`: the terminal `block:t` tiled and the terminal `block:m` in
/// a floating layer, drawn or `minimized`.
fn stashedView(buf: []u8, revision: u32, minimized: bool) ![]const u8 {
    return std.fmt.bufPrint(buf,
        \\{{"session_id":"session:a","label":"a","revision":{d},"active_window_id":"window:w","windows":[
        \\{{"window_id":"window:w","label":"w","focused_block_id":"block:t","layers":[{{"layer_id":"layer:l",
        \\"kind":"tiled","bounds":[0,0,1,1],"layout":{{"rect":[0,0,1,1],"block_id":"block:t"}},
        \\"blocks":[{{"block_id":"block:t","creator_name":"com.superlogical.terminal"}}]}},
        \\{{"layer_id":"layer:m","kind":"floating",{s}"bounds":[0.1,0.1,0.5,0.5],"layout":{{"block_id":"block:m"}},
        \\"blocks":[{{"block_id":"block:m","creator_name":"com.superlogical.terminal"}}]}}]}}]}}
    , .{ revision, if (minimized) "\"state\":\"minimized\"," else "" });
}

/// A bootstrapped core that is `client:me` and attached `session:a` as `stashedView` says.
fn withStashed(recorder: *Recorder, minimized: bool) !*Core {
    const core = try bootstrapped(recorder);
    errdefer core.destroy();
    core.receive("{\"type\":\"welcome\",\"protocol\":\"rex.control.v1\",\"client\":{\"id\":\"" ++ me ++ "\",\"reconnect_token\":\"\"},\"api_revision\":18}");
    const id = try shownAttachId(core);
    var buf: [1024]u8 = undefined;
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"client_id\":\"" ++ me ++ "\",\"view\":{s}}}}}", .{ id, try stashedView(&buf, 1, minimized) });
    return core;
}

/// The view of `session:a` moved to `revision`, as `stashedView` says.
fn stashedUpdate(core: *Core, revision: u32, minimized: bool) !void {
    var event: [32]u8 = undefined;
    try sessionEvent(core, "session:a", "session_view_changed", try std.fmt.bufPrint(&event, "{{\"revision\":{d}}}", .{revision}));
    var buf: [1024]u8 = undefined;
    try answer(core, (try pendingId(core, .view)) orelse return error.NoViewRequest, try stashedView(&buf, revision, minimized));
}

fn blockOf(recorder: *Recorder, a: std.mem.Allocator, block: []const u8) !std.json.Value {
    return model.get(try recorder.lastValue(a, "blocks"), block) orelse error.NoSuchBlock;
}

test "Core: a minimized terminal of the selected session is asked what it runs, with no pane, and named by it (#233)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try withStashed(&recorder, true);
    defer core.destroy();
    const status_method = protocol.methods.terminalProgramStatus;
    const title_method = protocol.methods.terminalTitle;
    // Three requests, as a pane's; no pane and no data stream.
    for ([_][]const u8{ process_method, status_method, title_method }) |method| {
        try testing.expectEqual(@as(usize, 1), queuedFor(core, method, "block:m"));
    }
    try testing.expect(core.entries.get("block:m") == null);
    try testing.expect(core.entries.get("block:t") != null);

    try answer(core, try requestId(core, process_method, "\"block:m\""), "{\"foreground\":{\"name\":\"bash\"},\"cwd\":\"/home/me\"}");
    try testing.expectEqualStrings("bash", field(try blockOf(&recorder, a, "block:m"), "program"));

    // Its events keep it current, one request each.
    try blockEvent(core, "session:a", "block:m", "process_changed", "{}");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, process_method, "block:m"));
    try answer(core, try requestId(core, process_method, "\"block:m\""), "{\"foreground\":{\"name\":\"vim\"}}");
    try testing.expectEqualStrings("vim", field(try blockOf(&recorder, a, "block:m"), "program"));
    const before = sent(core);
    try blockEvent(core, "session:a", "block:m", "title_changed", "{\"title\":\"vim README.md\"}");
    try testing.expectEqual(before, sent(core));
    try testing.expectEqualStrings("vim README.md", field(try blockOf(&recorder, a, "block:m"), "title"));
    try answer(core, try requestId(core, status_method, "\"block:m\""), "{\"records\":[]}");
    try blockEvent(core, "session:a", "block:m", "program_status_changed", "{}");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, status_method, "block:m"));

    // Events sent while the link was down are gone: a new connection asks again.
    try answer(core, try requestId(core, status_method, "\"block:m\""), "{\"records\":[]}");
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    const id = registerBootstrap(core);
    var buf: [1024]u8 = undefined;
    try receiveFmt(core,
        \\{{"type":"response","id":"{d}","payload":{{"attach_all":{{"sessions":[
        \\{{"session_id":"session:a","label":"a"}},{{"session_id":"session:b","label":"b"}}]}},
        \\"attached_sessions":[{{"session":{{"session_id":"session:a","label":"a"}},"view":{s}}}],"data_tickets":[]}}}}
    , .{ id, try stashedView(&buf, 2, true) });
    // The outbox started empty with the new connection.
    for ([_][]const u8{ process_method, status_method, title_method }) |method| {
        try testing.expectEqual(@as(usize, 1), queuedFor(core, method, "block:m"));
    }
    try testing.expectEqualStrings("vim", field(try blockOf(&recorder, a, "block:m"), "program"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: local viewing of a minimized terminal never takes, resizes, restores or writes to it" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withStashed(&recorder, true);
    defer core.destroy();

    const block = "block:m";
    core.minimizedPreview(block, &fake_window, 600, 400);
    try testing.expect(core.entries.get(block).?.minimized_preview);
    try stashedUpdate(core, 2, true);
    core.paneSurface(block, null, 0, 0);
    core.paneSuspend(block);
    core.key(block, 66, 0, 0, 0);
    core.command("{\"op\":\"fit\",\"block\":\"block:m\"}");
    core.command("{\"op\":\"sendText\",\"block\":\"block:m\",\"text\":\"x\"}");
    for ([_][]const u8{ own_block, resize, terminal_write, "session.set_layer_state" }) |method| {
        try testing.expectEqual(@as(usize, 0), queued(core, method));
    }

    core.minimizedPreview(block, null, 0, 0);
    try testing.expect(core.entries.get(block) == null);
    try testing.expect(core.stashed.contains(block));
    core.minimizedPreview(block, &fake_window, 600, 400);
    try stashedUpdate(core, 3, false);
    core.minimizedPreview(block, null, 0, 0);
    try testing.expect(!core.entries.get(block).?.minimized_preview);
}

test "Core: a pane minimized and shown again keeps its program, and minimizing it asks nothing (#233)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try withStashed(&recorder, false);
    defer core.destroy();
    const methods = [_][]const u8{ process_method, protocol.methods.terminalProgramStatus, protocol.methods.terminalTitle };
    const answers = [_][]const u8{ "{\"foreground\":{\"name\":\"bash\"}}", "{\"records\":[]}", "{\"title\":\"\"}" };
    for (methods, answers) |method, payload| try answer(core, try requestId(core, method, "\"block:m\""), payload);
    try testing.expectEqualStrings("bash", field(try blockOf(&recorder, a, "block:m"), "program"));

    try stashedUpdate(core, 2, true);
    try testing.expect(core.entries.get("block:m") == null);
    for (methods) |method| try testing.expectEqual(@as(usize, 1), queuedFor(core, method, "block:m"));
    try testing.expectEqualStrings("bash", field(try blockOf(&recorder, a, "block:m"), "program"));

    // Shown again: its pane starts from what the capsule said, and asks as a new pane does.
    try stashedUpdate(core, 3, false);
    try testing.expect(core.entries.get("block:m") != null);
    try testing.expectEqualStrings("bash", field(try blockOf(&recorder, a, "block:m"), "program"));
    for (methods) |method| try testing.expectEqual(@as(usize, 2), queuedFor(core, method, "block:m"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a session switch drops the minimized panes it followed (#233)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withStashed(&recorder, true);
    defer core.destroy();
    try answer(core, try requestId(core, process_method, "\"block:t\""), "{\"foreground\":{\"name\":\"zsh\"}}");
    try testing.expectEqual(@as(usize, 1), core.stashed.count());
    core.selectSession("session:b");
    try testing.expectEqual(@as(usize, 0), core.stashed.count());
    // Session a is followed now: its tab's lead block is `block:t`, which keeps what its pane knew.
    const lead = core.leads.get("block:t").?;
    try testing.expectEqualStrings("zsh", lead.program);
    // A late answer about the minimized pane reaches no other block.
    try answer(core, try requestId(core, process_method, "\"block:m\""), "{\"foreground\":{\"name\":\"bash\"}}");
    try testing.expectEqualStrings("zsh", core.leads.get("block:t").?.program);
    try testing.expect(core.leads.get("block:m") == null);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a pane minimized while the link was down asks again on the new connection (#233)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try withStashed(&recorder, false);
    defer core.destroy();
    const methods = [_][]const u8{ process_method, protocol.methods.terminalProgramStatus, protocol.methods.terminalTitle };
    const answers = [_][]const u8{ "{\"foreground\":{\"name\":\"vim\"}}", "{\"records\":[]}", "{\"title\":\"\"}" };
    for (methods, answers) |method, payload| try answer(core, try requestId(core, method, "\"block:m\""), payload);

    // Meanwhile vim ended and the pane was minimized elsewhere; its events are gone.
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    const id = registerBootstrap(core);
    var buf: [1024]u8 = undefined;
    try receiveFmt(core,
        \\{{"type":"response","id":"{d}","payload":{{"attach_all":{{"sessions":[
        \\{{"session_id":"session:a","label":"a"}},{{"session_id":"session:b","label":"b"}}]}},
        \\"attached_sessions":[{{"session":{{"session_id":"session:a","label":"a"}},"view":{s}}}],"data_tickets":[]}}}}
    , .{ id, try stashedView(&buf, 2, true) });
    try testing.expect(core.entries.get("block:m") == null);
    for (methods) |method| try testing.expectEqual(@as(usize, 1), queuedFor(core, method, "block:m"));
    try answer(core, try requestId(core, process_method, "\"block:m\""), "{\"foreground\":{\"name\":\"bash\"}}");
    try testing.expectEqualStrings("bash", field(try blockOf(&recorder, a, "block:m"), "program"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a pane beside a followed tab's lead is asked only what it runs, and names the tile's layer behind (#226)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    // `session:b`'s tab `window:b2` draws `block:b2` beside its lead `block:b3`.
    const core = try following(&recorder, a);
    defer core.destroy();
    const status_method = protocol.methods.terminalProgramStatus;
    const title_method = protocol.methods.terminalTitle;
    try testing.expectEqual(@as(usize, 1), queuedFor(core, process_method, "block:b2"));
    try testing.expectEqual(@as(usize, 0), queuedFor(core, status_method, "block:b2"));
    try testing.expectEqual(@as(usize, 0), queuedFor(core, title_method, "block:b2"));
    // Until it answers, the layer behind is not known.
    var tab = (try tabsOf(&recorder, a, "session:b"))[1];
    try testing.expectEqual(@as(usize, 1), model.items(model.get(tab, "others")).len);
    try testing.expect(model.items(model.get(tab, "others"))[0] == .null);

    try answer(core, try requestId(core, process_method, "\"block:b2\""), "{\"foreground\":{\"name\":\"claude\",\"cwd\":\"/srv\"}}");
    try answer(core, try requestId(core, process_method, "\"block:b3\""), "{\"foreground\":{\"name\":\"zsh\"}}");
    tab = (try tabsOf(&recorder, a, "session:b"))[1];
    try testing.expectEqualStrings("zsh", field(tab, "icon"));
    try testing.expectEqualStrings("claude", model.str(model.items(model.get(tab, "others"))[0]).?);
    // A tab of one pane has no layer behind.
    try testing.expect(model.get((try tabsOf(&recorder, a, "session:b"))[0], "others") == null);
    // Nor do its blocks join the selected session's.
    try testing.expectEqual(@as(usize, 1), (try recorder.lastValue(a, "blocks")).object.count());

    // Focus moves to it: it becomes the lead and is asked as one, starting from what it ran;
    // the lead it replaces steps aside with its program, and is not asked again.
    try sessionEvent(core, "session:b", "session_view_changed", "{\"revision\":8}");
    try answer(core, try requestId(core, view_method, "\"session:b\""), try tabsView(a, "session:b", 8, "window:b2", &.{
        .{ .window = "window:b1", .blocks = &.{"block:b1"} },
        .{ .window = "window:b2", .label = "editor", .blocks = &.{ "block:b2", "block:b3" }, .focused = "block:b2" },
        .{ .window = "window:b3", .blocks = &.{"block:b4"} },
    }, true));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, status_method, "block:b2"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, title_method, "block:b2"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, process_method, "block:b3"));
    tab = (try tabsOf(&recorder, a, "session:b"))[1];
    try testing.expectEqualStrings("block:b2", field(tab, "block"));
    try testing.expectEqualStrings("claude", field(tab, "icon"));
    try testing.expectEqualStrings("zsh", model.str(model.items(model.get(tab, "others"))[0]).?);
    try testing.expectEqual(@as(usize, 3), counts(core).leads);
    try testing.expectEqual(@as(usize, 1), counts(core).beside);

    // A dropped event of the pane beside asks what it runs again; nothing else.
    const before = sent(core);
    try droppedEvent(core, "block_event", ",\"block_id\":\"block:b3\",\"creator_name\":\"com.superlogical.terminal\",\"block_event_name\":\"program_status_changed\"");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, process_method, "block:b3"));
    // The one report request it had was asked while it was the lead.
    try testing.expectEqual(@as(usize, 1), queuedFor(core, status_method, "block:b3"));
    // The view read again, and the process.
    try testing.expectEqual(before + 2, sent(core));

    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a pane handed over beside a lead names what it runs now, not the app its pane last reported (#226)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    try answerAttach(core, try tabsView(a, "session:a", 1, "window:a1", &.{
        .{ .window = "window:a1", .blocks = &.{ "block:t1", "block:t2" }, .focused = "block:t1" },
    }, true));
    const status = protocol.methods.terminalProgramStatus;
    // `block:t2` runs Claude Code installed natively, which only its report names.
    try answer(core, try requestId(core, process_method, "\"block:t2\""), "{\"foreground\":{\"name\":\"2.1.329\"}}");
    try answer(core, try requestId(core, status, "\"block:t2\""), "{\"records\":[{\"state\":\"working\",\"app\":\"claude-code\"}]}");
    // Another session is shown: `block:t2` is followed beside its tab's lead, by what it runs.
    core.selectSession("session:b");
    try answerAttach(core, try tabsView(a, "session:b", 3, "window:b1", &.{.{ .window = "window:b1", .blocks = &.{"block:b1"} }}, false));
    try testing.expectEqual(@as(usize, 1), counts(core).beside);
    try testing.expect(core.beside.get("block:t2").?.tab_report.app.len == 0);
    // Claude Code ends and the shell runs again: no report is asked, and none is left over.
    try blockEvent(core, "session:a", "block:t2", "program_status_removed", "{}");
    try blockEvent(core, "session:a", "block:t2", "process_changed", "{\"generation\":2}");
    try answer(core, try requestId(core, process_method, "\"block:t2\""), "{\"foreground\":{\"name\":\"zsh\"}}");
    const tab = (try tabsOf(&recorder, a, "session:a"))[0];
    try testing.expectEqualStrings("zsh", model.str(model.items(model.get(tab, "others"))[0]).?);
    try testing.expectEqual(@as(usize, 1), queuedFor(core, status, "block:t2"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

// --- Balance Splits (#324) ---------------------------------------------------------------

/// `A | (B / (C | D))` as four `Split Auto`s leave it: a half at each split.
const halving_layout =
    \\{"split":{"direction":"horizontal","ratio":0.5,"before":{"block_id":"block:a"},"after":
    \\{"split":{"direction":"vertical","ratio":0.5,"before":{"block_id":"block:b"},"after":
    \\{"split":{"direction":"horizontal","ratio":0.5,"before":{"block_id":"block:c"},"after":{"block_id":"block:d"}}}}}}}
;

/// A core attached to `session:a`, whose one tab `window:w` holds `layout` in its tiled layer.
/// `window_extra` goes after the tab's label (`,"zoomed_block_id":…`), `layers_extra` after
/// the tiled layer (`,{"kind":"floating",…}`).
fn withBalanceView(recorder: *Recorder, layout: []const u8, window_extra: []const u8, layers_extra: []const u8) !*Core {
    const core = try bootstrapped(recorder);
    errdefer core.destroy();
    core.receive("{\"type\":\"welcome\",\"protocol\":\"rex.control.v1\",\"client\":{\"id\":\"" ++ me ++ "\",\"reconnect_token\":\"\"},\"api_revision\":18}");
    const id = try shownAttachId(core);
    try receiveFmt(core,
        \\{{"type":"response","id":"{d}","payload":{{"client_id":"client:me","view":{{"session_id":"session:a","label":"a","revision":1,
        \\"active_window_id":"window:w","windows":[{{"window_id":"window:w","label":"w"{s},"layers":[{{"layer_id":"layer:l","kind":"tiled",
        \\"bounds":[0,0,1,1],"layout":{s},"blocks":[]}}{s}]}}]}}}}}}
    , .{ id, window_extra, layout, layers_extra });
    return core;
}

const SentResize = struct { before: []const u8, after: []const u8, direction: []const u8, ratio: f64 };

/// The payloads of every queued `session.resize_pane`, in the order they went out.
fn sentResizes(core: *Core, a: std.mem.Allocator) ![]SentResize {
    core.lock.lock();
    defer core.lock.unlock();
    const needle = "\"method\":\"" ++ protocol.methods.resizePane ++ "\"";
    var out: std.ArrayList(SentResize) = .empty;
    for (core.outbox.items) |text| {
        if (std.mem.find(u8, text, needle) == null) continue;
        const envelope = try std.json.parseFromSliceLeaky(std.json.Value, a, try a.dupe(u8, text), .{});
        const payload = model.get(envelope, "payload").?;
        try out.append(a, .{
            .before = field(payload, "before_block_id"),
            .after = field(payload, "after_block_id"),
            .direction = field(payload, "direction"),
            .ratio = model.num(model.get(payload, "ratio")).?,
        });
    }
    return out.toOwnedSlice(a);
}

test "Core: balanceSplits sends one resize per uneven border of the tab" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const core = try withBalanceView(&recorder, halving_layout, "", "");
    defer core.destroy();

    core.command("{\"op\":\"balanceSplits\",\"window\":\"window:w\"}");
    const sent_now = try sentResizes(core, arena.allocator());
    try testing.expectEqual(@as(usize, 2), sent_now.len);
    try testing.expectEqualStrings("block:a", sent_now[0].before);
    try testing.expectEqualStrings("block:b", sent_now[0].after);
    try testing.expectEqualStrings("horizontal", sent_now[0].direction);
    try testing.expectApproxEqAbs(@as(f64, 0.25), sent_now[0].ratio, 1e-9);
    try testing.expectEqualStrings("block:b", sent_now[1].before);
    try testing.expectEqualStrings("block:c", sent_now[1].after);
    try testing.expectEqualStrings("vertical", sent_now[1].direction);
    try testing.expectApproxEqAbs(@as(f64, 1.0 / 3.0), sent_now[1].ratio, 1e-9);
}

test "Core: balanceSplits sends nothing for a zoomed tab, an unknown tab or a balanced one" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    {
        const core = try withBalanceView(&recorder, halving_layout, ",\"zoomed_block_id\":\"block:a\"", "");
        defer core.destroy();
        core.command("{\"op\":\"balanceSplits\",\"window\":\"window:w\"}");
        try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.resizePane));
    }
    {
        const core = try withBalanceView(&recorder, halving_layout, "", "");
        defer core.destroy();
        core.command("{\"op\":\"balanceSplits\",\"window\":\"window:gone\"}");
        try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.resizePane));
    }
    {
        const balanced =
            \\{"split":{"direction":"horizontal","ratio":0.25,"before":{"block_id":"block:a"},"after":
            \\{"split":{"direction":"vertical","ratio":0.3333333,"before":{"block_id":"block:b"},"after":
            \\{"split":{"direction":"horizontal","ratio":0.5,"before":{"block_id":"block:c"},"after":{"block_id":"block:d"}}}}}}}
        ;
        const core = try withBalanceView(&recorder, balanced, "", "");
        defer core.destroy();
        core.command("{\"op\":\"balanceSplits\",\"window\":\"window:w\"}");
        try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.resizePane));
    }
}

test "Core: balanceSplits leaves floating panes out" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    // Uneven, so a floating pane counted as a third pane would move the border to a third
    // or two thirds, and a tab skipped for its floating pane would send nothing.
    const tiled =
        \\{"split":{"direction":"horizontal","ratio":0.7,"before":{"block_id":"block:a"},"after":{"block_id":"block:b"}}}
    ;
    const floating = ",{\"kind\":\"floating\",\"layer_id\":\"layer:f\",\"bounds\":[0.1,0.1,0.5,0.5],\"layout\":{\"block_id\":\"block:f\"},\"blocks\":[{\"block_id\":\"block:f\"}]}";
    const core = try withBalanceView(&recorder, tiled, "", floating);
    defer core.destroy();
    core.command("{\"op\":\"balanceSplits\",\"window\":\"window:w\"}");
    const sent_now = try sentResizes(core, arena.allocator());
    try testing.expectEqual(@as(usize, 1), sent_now.len);
    try testing.expectEqualStrings("block:a", sent_now[0].before);
    try testing.expectEqualStrings("block:b", sent_now[0].after);
    try testing.expectEqualStrings("horizontal", sent_now[0].direction);
    try testing.expectApproxEqAbs(@as(f64, 0.5), sent_now[0].ratio, 1e-9);
}

// ------------------------------------------------ every session stays attached (#505)

const s1_view_tabs = [_]Tab{.{ .window = "window:p1", .blocks = &.{"block:p1"}, .focused = "block:p1" }};
const s2_view_tabs = [_]Tab{
    .{ .window = "window:q1", .blocks = &.{"block:q1"}, .focused = "block:q1" },
    .{ .window = "window:q2", .blocks = &.{"block:q2"}, .focused = "block:q2" },
};
const s3_view_tabs = [_]Tab{.{ .window = "window:r1", .blocks = &.{"block:r1"}, .focused = "block:r1" }};

/// A bootstrap answer that lists s1, s2 and s3 and reports `attached` (each as
/// `{"session":…,"view":…}`) in `attached_sessions`, or as `selected_session` when the
/// server picked.
fn answerBootstrapOf(core: *Core, a: std.mem.Allocator, picked: ?[]const u8, attached: []const []const u8) !void {
    const id = registerBootstrap(core);
    var list: std.ArrayList(u8) = .empty;
    for (attached, 0..) |view, i| {
        if (i > 0) try list.append(a, ',');
        try list.print(a, "{{\"view\":{s}}}", .{view});
    }
    const selected = if (picked) |view| try std.fmt.allocPrint(a, "{{\"view\":{s}}}", .{view}) else "null";
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{{\"attach_all\":{{\"sessions\":[{s}]}},\"selected_session\":{s},\"attached_sessions\":[{s}],\"data_tickets\":[]}}}}", .{ id, try labelled(a, &.{ "s1", "s2", "s3" }), selected, list.items });
}

/// A core on its first connection to a server with s1 (one terminal tab), s2 (two) and s3
/// (one): the server picked s1, the core attached s2 and s3 and read the view of s2. The
/// view of s3 is still on its way.
fn attachedToAll(recorder: *Recorder, a: std.mem.Allocator) !*Core {
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    errdefer core.destroy();
    try answerBootstrapOf(core, a, try tabsView(a, "session:s1", 1, "window:p1", &s1_view_tabs, true), &.{});
    try answerAttach(core, try tabsView(a, "session:s2", 4, "window:q1", &s2_view_tabs, true));
    try answerAttach(core, try tabsView(a, "session:s3", 2, "window:r1", &s3_view_tabs, true));
    try answer(core, try requestId(core, view_method, "\"session:s2\""), try tabsView(a, "session:s2", 4, "window:q1", &s2_view_tabs, true));
    return core;
}

fn hasPane(core: *Core, block: []const u8) bool {
    core.lock.lock();
    defer core.lock.unlock();
    return core.entries.contains(block);
}

test "Core: bootstrap attaches every listed session" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();

    // A first connection knows no session: the server picks the one to show.
    try testing.expect((try bootstrapKind(core)) == .pick);
    try answerBootstrapOf(core, a, try tabsView(a, "session:s1", 1, "window:p1", &s1_view_tabs, true), &.{});

    // The two it listed and did not attach are asked for; the one it attached is not.
    try testing.expectEqual(@as(usize, 0), queuedFor(core, "session.attach", "session:s1"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:s2"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:s3"));
    try testing.expect(attachedTo(core, "session:s1"));
    try testing.expect(!attachedTo(core, "session:s2"));

    try answerAttach(core, try tabsView(a, "session:s2", 4, "window:q1", &s2_view_tabs, true));
    try answerAttach(core, try tabsView(a, "session:s3", 2, "window:r1", &s3_view_tabs, true));
    for ([_][]const u8{ "session:s1", "session:s2", "session:s3" }) |s| try testing.expect(attachedTo(core, s));
    try testing.expectEqual(@as(usize, 3), attachments(core));

    // Only the shown session has panes: an attach answer of another one makes none.
    try testing.expectEqualStrings("session:s1", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    try testing.expect(hasPane(core, "block:p1"));

    // A list answer asks for nothing again.
    try sessionEvent(core, "session:s2", "session_moved", "{}");
    try answerList(core, a, &.{ "s2", "s1", "s3" });
    try testing.expectEqual(@as(usize, 2), queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
}

test "Core: a reconnect bootstraps every known session" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    core.selectSession("session:s2");

    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    // The attachments were the old connection's.
    try testing.expectEqual(@as(usize, 0), attachments(core));

    // One request names them all: the shown session first, then the others in list order.
    const text = try bootstrapText(core);
    defer testing.allocator.free(text);
    try testing.expect(std.mem.find(u8, text, "\"attach_session_ids\":[\"session:s2\",\"session:s1\",\"session:s3\"]") != null);

    try answerBootstrapOf(core, a, null, &.{
        try tabsView(a, "session:s2", 5, "window:q1", &s2_view_tabs, true),
        try tabsView(a, "session:s1", 1, "window:p1", &s1_view_tabs, true),
        try tabsView(a, "session:s3", 2, "window:r1", &s3_view_tabs, true),
    });
    // Every one is attached by the answer: none is asked for one by one.
    try testing.expectEqual(@as(usize, 0), queued(core, "session.attach"));
    for ([_][]const u8{ "session:s1", "session:s2", "session:s3" }) |s| try testing.expect(attachedTo(core, s));
    // The shown session is the one shown before, with its panes.
    try testing.expectEqualStrings("session:s2", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 2), counts(core).panes);
    try testing.expect(hasPane(core, "block:q1") and hasPane(core, "block:q2"));
}

test "Core: selecting an attached session sends no detach or attach" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    const attaches = queued(core, "session.attach");
    const views = queuedFor(core, view_method, "session:s2");

    core.selectSession("session:s2");
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    try testing.expectEqual(attaches, queued(core, "session.attach"));
    try testing.expectEqualStrings("session:s2", try recorder.lastString(a, "session"));
    // Its panes are there at once, from the view the core followed it with, and the panes
    // of the session shown before are gone.
    try testing.expectEqual(@as(usize, 2), counts(core).panes);
    try testing.expect(hasPane(core, "block:q1") and hasPane(core, "block:q2"));
    try testing.expect(!hasPane(core, "block:p1"));
    try testing.expectEqualStrings("window:q1", try recorder.lastString(a, "window"));
    // The server's view confirms the followed one: one request, whose answer changes nothing here.
    try testing.expectEqual(views + 1, queuedFor(core, view_method, "session:s2"));
    try answer(core, try requestId(core, view_method, "\"session:s2\""), try tabsView(a, "session:s2", 4, "window:q1", &s2_view_tabs, true));
    try testing.expectEqual(@as(usize, 2), counts(core).panes);
    try testing.expectEqual(views + 1, queuedFor(core, view_method, "session:s2"));
    // s1 is followed from what its panes knew, s3 as before.
    try testing.expectEqual(@as(usize, 2), counts(core).follows);
    try testing.expectEqual(@as(usize, 1), (try tabsOf(&recorder, a, "session:s1")).len);

    // A session whose view was not read yet: its panes come with the view, and still
    // nothing is attached or detached.
    core.selectSession("session:s3");
    try testing.expectEqualStrings("session:s3", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 0), counts(core).panes);
    try answer(core, try requestId(core, view_method, "\"session:s3\""), try tabsView(a, "session:s3", 2, "window:r1", &s3_view_tabs, true));
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    try testing.expect(hasPane(core, "block:r1"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    try testing.expectEqual(attaches, queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 3), attachments(core));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: selecting a session whose attach is on its way waits for that answer" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();
    try answerBootstrapOf(core, a, try tabsView(a, "session:s1", 1, "window:p1", &s1_view_tabs, true), &.{});

    core.selectSession("session:s2");
    // Asked for once, by the bootstrap answer: the selection does not ask again.
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:s2"));
    try testing.expectEqual(@as(usize, 0), counts(core).panes);
    try answerAttach(core, try tabsView(a, "session:s2", 4, "window:q1", &s2_view_tabs, true));
    try testing.expectEqual(@as(usize, 2), counts(core).panes);
    try testing.expect(attachedTo(core, "session:s2"));
}

test "Core: a new session is attached" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();

    core.receive("{\"type\":\"event\",\"seq\":60,\"payload\":{\"type\":\"session_created\",\"payload\":{\"session\":{\"session_id\":\"session:s4\",\"label\":\"s4\"}}}}");
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:s4"));
    // The list answer that follows gives its place and does not ask again.
    try answerList(core, a, &.{ "s1", "s2", "s3", "s4" });
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:s4"));
    try answerAttach(core, try tabsView(a, "session:s4", 1, "window:t1", &.{.{ .window = "window:t1", .blocks = &.{"block:t1"} }}, true));
    try testing.expect(attachedTo(core, "session:s4"));
    // It is attached, not shown.
    try testing.expectEqualStrings("session:s1", try recorder.lastString(a, "session"));
    try testing.expect(!hasPane(core, "block:t1"));

    // One the event did not name is attached when the list holds it.
    core.receive("{\"type\":\"event\",\"seq\":61,\"payload\":{\"type\":\"session_created\",\"payload\":{}}}");
    try answerList(core, a, &.{ "s1", "s2", "s3", "s4", "s5" });
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:s5"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
}

test "Core: a destroyed session is forgotten" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    const attaches = queued(core, "session.attach");

    try sessionEvent(core, "session:s2", "session_destroyed", "{}");
    try testing.expect(!attachedTo(core, "session:s2"));
    try testing.expectEqual(@as(usize, 2), attachments(core));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));

    // The shown session goes: its neighbour is shown, attached as it is already.
    try sessionEvent(core, "session:s1", "session_destroyed", "{}");
    try testing.expectEqualStrings("session:s3", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 1), attachments(core));
    try testing.expectEqual(attaches, queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));

    // One whose `session_destroyed` was missed leaves with the list.
    try answerList(core, a, &.{"s9"});
    try answerAttach(core, try tabsView(a, "session:s9", 1, null, &.{}, true));
    try testing.expect(attachedTo(core, "session:s9"));
    try sessionEvent(core, "session:s3", "session_moved", "{}");
    try answerList(core, a, &.{"s3"});
    try testing.expect(!attachedTo(core, "session:s9"));
    try testing.expect(attachedTo(core, "session:s3"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
}

test "Core: parking keeps the attachments" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    const attaches = queued(core, "session.attach");

    core.command("{\"op\":\"park\"}");
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
    try testing.expect(try recorder.lastValue(a, "session") == .null);
    try testing.expectEqual(@as(usize, 0), counts(core).panes);
    // Every session is followed while none is shown (#518).
    try testing.expectEqual(@as(usize, 3), counts(core).follows);
    try testing.expectEqual(@as(usize, 3), attachments(core));

    // Unparked: the last session's panes come back at once, from the view the core
    // followed it with, and no attach is sent. The server's view confirms it.
    core.command("{\"op\":\"resumeSession\",\"session\":\"session:s1\"}");
    try testing.expectEqualStrings("session:s1", try recorder.lastString(a, "session"));
    try testing.expectEqual(attaches, queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    try answer(core, try requestId(core, view_method, "\"session:s1\""), try tabsView(a, "session:s1", 1, "window:p1", &s1_view_tabs, true));
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    try testing.expect(hasPane(core, "block:p1"));

    // A parked core that reconnects attaches every session again and shows none.
    core.command("{\"op\":\"park\"}");
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    const text = try bootstrapText(core);
    defer testing.allocator.free(text);
    try testing.expect(std.mem.find(u8, text, "\"attach_session_ids\":[\"session:s1\",\"session:s2\",\"session:s3\"]") != null);
    try answerBootstrapOf(core, a, null, &.{
        try tabsView(a, "session:s1", 1, "window:p1", &s1_view_tabs, true),
        try tabsView(a, "session:s2", 4, "window:q1", &s2_view_tabs, true),
        try tabsView(a, "session:s3", 2, "window:r1", &s3_view_tabs, true),
    });
    try testing.expect(try recorder.lastValue(a, "session") == .null);
    try testing.expectEqual(@as(usize, 0), counts(core).panes);
    try testing.expectEqual(@as(usize, 3), attachments(core));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.attach"));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
}

// ------------------------------------------------- what the review of #505 found

/// `session:b`'s view with the terminal `block:u` owned by `owner`.
fn ownedViewOfB(a: std.mem.Allocator, revision: u32, owner: []const u8) ![]u8 {
    var buf: [1024]u8 = undefined;
    const v = try sizeView(&buf, revision, owner);
    const b = try std.mem.replaceOwned(u8, a, v, "session:a", "session:b");
    return std.mem.replaceOwned(u8, a, b, term_block, "block:u");
}

test "Core: a pane made from a followed view takes its terminal, whatever owner that view named" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try withTerminal(&recorder, other);
    defer core.destroy();

    // b is attached and followed; when its view was read, this client owned block:u.
    try answerAttach(core, try ownedViewOfB(a, 3, me));
    try answer(core, try requestId(core, view_method, "\"session:b\""), try ownedViewOfB(a, 3, me));
    // Another client takes block:u while b is not shown: not kept for a followed session.
    try sessionEvent(core, "session:b", "block_owner_changed", "{\"block_id\":\"block:u\",\"owner\":\"" ++ other ++ "\",\"reason\":\"take\"}");

    core.selectSession("session:b");
    try testing.expect(hasPane(core, "block:u"));
    const takes = queued(core, own_block);
    // The pane gets its surface before the server's view comes back: it is taken, as
    // a shown pane this client may not own is.
    core.paneSurface("block:u", &fake_window, 1000, 600);
    try testing.expectEqual(takes + 1, queued(core, own_block));
    // The server's view names the other owner; nothing more is asked for it.
    try answer(core, (try pendingId(core, .view)) orelse return error.NoViewRequest, try ownedViewOfB(a, 4, other));
    try testing.expectEqual(takes + 1, queued(core, own_block));
}

test "Core: a forward whose stream is refused as not attached attaches its session again" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const port = try freePort();
    try openForward(core, port);
    try testing.expect(attachedTo(core, "session:a"));
    {
        // The server says this connection is not attached, whatever the core holds.
        const browser = try connectLoopback(port);
        defer browser.close(testing.io);
        try answerError(core, try waitAsk(core, protocol.methods.dataConnect), "conflict");
        try waitConnections(&recorder, 0);
    }
    for (0..400) |_| {
        if (!attachedTo(core, "session:a")) break;
        try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
    }
    try testing.expect(!attachedTo(core, "session:a"));

    // The next connection attaches the session, takes the block, then asks for a stream.
    const browser = try connectLoopback(port);
    defer browser.close(testing.io);
    try answerAsk(core, "session.attach", "\"payload\":{\"session_id\":\"session:a\"}", "{\"client_id\":\"client:me\",\"view\":{\"session_id\":\"session:a\",\"revision\":3,\"windows\":[]}}");
    try answer(core, try waitAsk(core, protocol.methods.ownBlock), "{\"blocks\":[{\"block_id\":\"block:fwd\",\"owner\":\"client:me\"}]}");
    try answerError(core, try waitAsk(core, protocol.methods.dataConnect), "internal");
    try waitConnections(&recorder, 0);
    try testing.expect(attachedTo(core, "session:a"));
}

test "Core: a forward that attaches a session whose attach is on its way leaves no time of that attach (#613)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const port = try freePort();
    try openForward(core, port);
    {
        // The server says this connection is not attached: the core forgets the attachment.
        const browser = try connectLoopback(port);
        defer browser.close(testing.io);
        try answerError(core, try waitAsk(core, protocol.methods.dataConnect), "conflict");
        try waitConnections(&recorder, 0);
    }
    for (0..400) |_| {
        if (!attachedTo(core, "session:a")) break;
        try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
    }
    try testing.expect(!attachedTo(core, "session:a"));
    // A list asks the attaches again on the control connection (`session:a`'s, and
    // `session:b`'s, never attached): on their way, timed.
    core.receive("{\"type\":\"event\",\"seq\":2,\"payload\":{\"type\":\"session_moved\",\"payload\":{\"session_id\":\"session:a\"}}}");
    try answerList(core, a, &.{ "a", "b" });
    try testing.expectEqual(@as(usize, 2), timedOf(core, .attach));

    // The forward's next stream attaches `session:a` itself: attached, the core's attach of
    // it is waited for no more, and its time goes. `session:b`'s stays.
    const browser = try connectLoopback(port);
    defer browser.close(testing.io);
    try answerAsk(core, "session.attach", "\"payload\":{\"session_id\":\"session:a\"}", "{\"client_id\":\"client:me\",\"view\":{\"session_id\":\"session:a\",\"revision\":3,\"windows\":[]}}");
    try answer(core, try waitAsk(core, protocol.methods.ownBlock), "{\"blocks\":[{\"block_id\":\"block:fwd\",\"owner\":\"client:me\"}]}");
    try answerError(core, try waitAsk(core, protocol.methods.dataConnect), "internal");
    try waitConnections(&recorder, 0);
    try testing.expect(attachedTo(core, "session:a"));
    try testing.expectEqual(@as(usize, 1), timedOf(core, .attach));
    try expectAwaitedHeld(core);
}

test "Core: after a bootstrap that failed, the next one names the shown session only" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    const all = "\"attach_session_ids\":[\"session:s1\",\"session:s2\",\"session:s3\"]";

    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    {
        const text = try bootstrapText(core);
        defer testing.allocator.free(text);
        try testing.expect(std.mem.find(u8, text, all) != null);
    }
    // The server refuses it, say for one of the sessions it names: the link is dropped.
    try answerError(core, registerBootstrap(core), "internal");
    core.lock.lock();
    try testing.expect(core.drop_link);
    core.linkEnded();
    core.lock.unlock();
    {
        // As before #505: the shown session alone.
        const text = try bootstrapText(core);
        defer testing.allocator.free(text);
        try testing.expect(std.mem.find(u8, text, "\"attach_session_ids\":[\"session:s1\"]") != null);
    }
    // It answers: the others are attached one by one, where one refusal costs one session.
    try answerBootstrapOf(core, a, null, &.{try tabsView(a, "session:s1", 1, "window:p1", &s1_view_tabs, true)});
    try testing.expectEqual(@as(usize, 0), queuedFor(core, "session.attach", "session:s1"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:s2"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, "session.attach", "session:s3"));

    // The connection after that one names them all again.
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    const text = try bootstrapText(core);
    defer testing.allocator.free(text);
    try testing.expect(std.mem.find(u8, text, all) != null);
}

const disown_block = protocol.methods.disownBlock;

test "Core: a session that is shown no more gives up its panes' terminals and stays attached" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    try testing.expectEqual(@as(usize, 0), queued(core, disown_block));

    // Another session is shown: the panes of the one before leave the line for their
    // terminals, so that none passes to this client when its owner leaves.
    core.selectSession("session:s2");
    try expectRequest(core, disown_block, "{\"session_id\":\"session:s1\",\"block_ids\":[\"block:p1\"]}");
    try testing.expect(attachedTo(core, "session:s1"));

    // Parking does the same for the session it stops showing, every pane in one request.
    core.command("{\"op\":\"park\"}");
    try expectRequest(core, disown_block, "{\"session_id\":\"session:s2\",\"block_ids\":[\"block:q1\",\"block:q2\"]}");
    try testing.expectEqual(@as(usize, 2), queued(core, disown_block));
    try testing.expectEqual(@as(usize, 3), attachments(core));

    // Nothing is shown now: showing a session gives up nothing.
    core.command("{\"op\":\"resumeSession\",\"session\":\"session:s3\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, disown_block));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
}

test "Core: the panes of a destroyed session are not given up" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();

    try sessionEvent(core, "session:s1", "session_destroyed", "{}");
    try testing.expectEqualStrings("session:s2", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 0), queued(core, disown_block));
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
}

// ------------------------------------- a tab picked in another session (#517)

const b_tabs = [_]Tab{
    .{ .window = "window:b1", .blocks = &.{"block:b1"} },
    .{ .window = "window:b2", .label = "editor", .blocks = &.{ "block:b2", "block:b3" }, .focused = "block:b3" },
    .{ .window = "window:b3", .blocks = &.{"block:b4"} },
};

test "Core: a tab picked in another session is the active one at once" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    // `session:b` is followed with tab b2 active.
    const core = try following(&recorder, a);
    defer core.destroy();
    const views = queuedFor(core, view_method, "session:b");

    core.command("{\"op\":\"selectWindow\",\"session\":\"session:b\",\"window\":\"window:b3\"}");
    // Before any answer: the session is shown on the picked tab, not on the one it had.
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try testing.expectEqualStrings("window:b3", try recorder.lastString(a, "window"));
    {
        const tabs = try tabsOf(&recorder, a, "session:b");
        try testing.expectEqual(true, model.boolean(model.get(tabs[2], "active")).?);
        try testing.expectEqual(false, model.boolean(model.get(tabs[1], "active")).?);
    }
    const view_id = (try pendingId(core, .view)) orelse return error.NoViewRequest;
    const focus_id = try requestId(core, "session.focus_window", "\"window:b3\"");

    // A view the server read before it ran the focus names the old tab: not taken back.
    try answer(core, view_id, try tabsView(a, "session:b", 7, "window:b2", &b_tabs, true));
    try testing.expectEqualStrings("window:b3", try recorder.lastString(a, "window"));

    // The focus answer names the revision that holds it: that view is read, with no event.
    try answer(core, focus_id, "{\"revision\":8}");
    try testing.expectEqual(views + 2, queuedFor(core, view_method, "session:b"));
    try testing.expectEqualStrings("window:b3", try recorder.lastString(a, "window"));
    // From that view on the server's word counts: here another client went to b1 since.
    try answer(core, (try pendingId(core, .view)) orelse return error.NoViewRequest, try tabsView(a, "session:b", 8, "window:b1", &b_tabs, true));
    try testing.expectEqualStrings("window:b1", try recorder.lastString(a, "window"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a tab picked right after another in that session is the active one at once too" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();

    core.command("{\"op\":\"selectWindow\",\"session\":\"session:b\",\"window\":\"window:b3\"}");
    const first = try requestId(core, "session.focus_window", "\"window:b3\"");
    // The first pick is not settled: the next one, in the session now shown, replaces it.
    core.command("{\"op\":\"selectWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}");
    try testing.expectEqualStrings("window:b1", try recorder.lastString(a, "window"));
    // The answer of the first focus says nothing of the second pick.
    try answer(core, first, "{\"revision\":8}");
    try testing.expectEqualStrings("window:b1", try recorder.lastString(a, "window"));
    try answer(core, try requestId(core, "session.focus_window", "\"window:b1\""), "{\"revision\":9}");
    try testing.expectEqualStrings("window:b1", try recorder.lastString(a, "window"));
}

test "Core: a refused pick of a tab goes back to the tab the server names" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();

    core.command("{\"op\":\"selectWindow\",\"session\":\"session:b\",\"window\":\"window:b3\"}");
    try testing.expectEqualStrings("window:b3", try recorder.lastString(a, "window"));
    const view_id = (try pendingId(core, .view)) orelse return error.NoViewRequest;

    // At once, from the view it holds: no request is needed to know the tab.
    try answerError(core, try requestId(core, "session.focus_window", "\"window:b3\""), "not_found");
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try testing.expectEqualStrings("window:b2", try recorder.lastString(a, "window"));
    // The view on its way says the same.
    try answer(core, view_id, try tabsView(a, "session:b", 7, "window:b2", &b_tabs, true));
    try testing.expectEqualStrings("window:b2", try recorder.lastString(a, "window"));
    const tabs = try tabsOf(&recorder, a, "session:b");
    try testing.expectEqual(true, model.boolean(model.get(tabs[1], "active")).?);
    try testing.expectEqual(false, model.boolean(model.get(tabs[2], "active")).?);
}

// ------------------------------------- blocks of other sessions, streamed on demand (#506)

/// Replace the set of demanded blocks: `blocks` are `{"session":…,"block":…}` objects.
fn demand(core: *Core, comptime blocks: []const u8) void {
    core.demandBlocks("{\"blocks\":[" ++ blocks ++ "]}");
}

const demand_q1 = "{\"session\":\"session:s2\",\"block\":\"block:q1\"}";

/// Queued `data.connect` requests for `block` that name `session`.
fn connects(core: *Core, session: []const u8, block: []const u8) usize {
    core.lock.lock();
    defer core.lock.unlock();
    var session_buf: [96]u8 = undefined;
    var block_buf: [96]u8 = undefined;
    const session_needle = std.fmt.bufPrint(&session_buf, "\"session_id\":\"{s}\"", .{session}) catch unreachable;
    const block_needle = std.fmt.bufPrint(&block_buf, "\"block_id\":\"{s}\"", .{block}) catch unreachable;
    var n: usize = 0;
    for (core.outbox.items) |text| {
        if (std.mem.find(u8, text, "\"method\":\"data.connect\"") == null) continue;
        if (std.mem.find(u8, text, session_needle) != null and std.mem.find(u8, text, block_needle) != null) n += 1;
    }
    return n;
}

/// The stream of `block` asks for its ticket on its own thread: wait for the request.
fn waitConnect(core: *Core, session: []const u8, block: []const u8) !void {
    for (0..400) |_| {
        if (connects(core, session, block) > 0) return;
        try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
    }
    return error.NoDataConnect;
}

/// Stream threads end on their own time after a stop: wait for `count` to be left.
fn waitStreams(core: *Core, count: usize) !void {
    for (0..400) |_| {
        core.lock.lock();
        const live = core.live_streams;
        core.lock.unlock();
        if (live == count) return;
        try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
    }
    return error.StreamsStillLive;
}

fn streamOf(core: *Core, block: []const u8) ?*ds.DataStream {
    core.lock.lock();
    defer core.lock.unlock();
    return (core.entries.get(block) orelse return null).stream;
}

/// The block is streamed for the app to look at only: no pane of the shown session.
fn watched(core: *Core, block: []const u8) bool {
    core.lock.lock();
    defer core.lock.unlock();
    return core.entries.get(block).?.watched;
}

/// A newer view of s2 arrives for the core that follows it.
fn s2ViewChanged(core: *Core, a: std.mem.Allocator, revision: i64, tabs: []const Tab) !void {
    try receiveFmt(core,
        \\{{"type":"event","seq":70,"payload":{{"type":"session_event","payload":{{"session_id":"session:s2",
        \\"event":{{"type":"session_view_changed","payload":{{"revision":{d}}}}}}}}}}}
    , .{revision});
    try answer(core, try requestId(core, view_method, "\"session:s2\""), try tabsView(a, "session:s2", revision, "window:q1", tabs, true));
}

test "Core: a demanded block of another session streams" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    const asked = queuedApart(core, "data.connect");

    demand(core, demand_q1);
    // A pane and a stream for that block only, beside the shown session's.
    try testing.expectEqual(@as(usize, 2), counts(core).panes);
    try testing.expect(hasPane(core, "block:q1") and hasPane(core, "block:p1"));
    try testing.expect(!hasPane(core, "block:q2"));
    try testing.expect(watched(core, "block:q1") and !watched(core, "block:p1"));
    // Its ticket is asked for in its own session.
    try waitConnect(core, "session:s2", "block:q1");
    try testing.expectEqual(@as(usize, 0), connects(core, "session:s1", "block:q1"));
    // The shown session is the same, and the state names no block of another session.
    try testing.expectEqualStrings("session:s1", try recorder.lastString(a, "session"));
    try testing.expect(model.get(try recorder.lastValue(a, "blocks"), "block:q1") == null);
    try testing.expectEqualStrings("block:q1", field((try tabsOf(&recorder, a, "session:s2"))[0], "block"));

    // Looking at it claims nothing: no take, no size, no block request, and no input.
    core.panePreview("block:q1", &fake_window, 1000, 600);
    core.paneSurface("block:q1", &fake_window, 1000, 600);
    core.command("{\"op\":\"touch\",\"block\":\"block:q1\"}");
    core.key("block:q1", 29, 0, 'a', 0);
    try testing.expect(!core.sendText("block:q1", "ls\n"));
    try testing.expectEqual(asked, queuedApart(core, "data.connect"));

    // The same set again changes nothing.
    const stream = streamOf(core, "block:q1").?;
    demand(core, demand_q1);
    try testing.expect(streamOf(core, "block:q1").? == stream);
    try testing.expectEqual(@as(u32, 0), streamRestarts(core, "block:q1"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a block no longer demanded stops" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();

    demand(core, demand_q1 ++ ",{\"session\":\"session:s2\",\"block\":\"block:q2\"}");
    try testing.expectEqual(@as(usize, 3), counts(core).panes);
    try waitStreams(core, 3);

    // The set is the whole demand: what it leaves out stops.
    demand(core, "{\"session\":\"session:s2\",\"block\":\"block:q2\"}");
    try testing.expect(!hasPane(core, "block:q1") and hasPane(core, "block:q2"));
    try waitStreams(core, 2);

    demand(core, "");
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    try testing.expect(hasPane(core, "block:p1"));
    try waitStreams(core, 1);
    // What does not read as a set changes nothing.
    demand(core, demand_q1);
    core.demandBlocks("{\"blocks\":");
    core.demandBlocks("[]");
    try testing.expect(hasPane(core, "block:q1"));
}

test "Core: a demanded block of the shown session is not doubled" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    const stream = streamOf(core, "block:p1").?;
    const requests = queuedApart(core, "data.connect");

    demand(core, "{\"session\":\"session:s1\",\"block\":\"block:p1\"}");
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    try testing.expect(streamOf(core, "block:p1").? == stream);
    try testing.expect(!watched(core, "block:p1"));
    try waitStreams(core, 1);

    // Leaving the set does not stop a pane of the shown session.
    demand(core, "");
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    try testing.expect(streamOf(core, "block:p1").? == stream);
    try testing.expectEqual(@as(u32, 0), streamRestarts(core, "block:p1"));
    try testing.expect(model.get(try recorder.lastValue(a, "blocks"), "block:p1") != null);
    try testing.expectEqual(requests, queuedApart(core, "data.connect"));
}

test "Core: selecting a session whose block is demanded keeps the stream" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();

    demand(core, demand_q1);
    const stream = streamOf(core, "block:q1").?;
    try waitConnect(core, "session:s2", "block:q1");
    const asked_q1 = queuedFor(core, process_method, "block:q1");

    core.selectSession("session:s2");
    // The stream that ran goes on: the block is a pane of the shown session now.
    try testing.expectEqual(@as(usize, 2), counts(core).panes);
    try testing.expect(streamOf(core, "block:q1").? == stream);
    try testing.expectEqual(@as(u32, 0), streamRestarts(core, "block:q1"));
    try testing.expect(!watched(core, "block:q1") and !watched(core, "block:q2"));
    try testing.expect(!hasPane(core, "block:p1"));
    // As a pane it is asked about like one made now, and the state names it.
    try testing.expectEqual(asked_q1 + 1, queuedFor(core, process_method, "block:q1"));
    const pane_process = try requestId(core, process_method, "\"block:q1\"");
    try testing.expect(model.get(try recorder.lastValue(a, "blocks"), "block:q1") != null);
    // The view the server confirms it with changes nothing.
    try answer(core, try requestId(core, view_method, "\"session:s2\""), try tabsView(a, "session:s2", 4, "window:q1", &s2_view_tabs, true));
    try testing.expect(streamOf(core, "block:q1").? == stream);
    try testing.expectEqual(@as(u32, 0), streamRestarts(core, "block:q1"));
    // It takes input as any pane of the shown session.
    try testing.expect(core.sendText("block:q1", "ls\n"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, terminal_write, "block:q1"));

    // Back to s1 while it is still demanded: it is looked at only again, on the same stream.
    core.selectSession("session:s1");
    try testing.expect(streamOf(core, "block:q1").? == stream);
    try testing.expect(watched(core, "block:q1"));
    try testing.expect(!hasPane(core, "block:q2"));
    try testing.expect(model.get(try recorder.lastValue(a, "blocks"), "block:q1") == null);
    try testing.expectEqualStrings("block:q1", field((try tabsOf(&recorder, a, "session:s2"))[0], "block"));
    // Its tab shows what its lead hears from here on, not what the pane held: an answer
    // to what the pane asked while it was shown publishes nothing.
    try answer(core, pane_process, "{\"foreground\":{\"name\":\"vim\"}}");
    try testing.expect(std.mem.find(u8, field((try tabsOf(&recorder, a, "session:s2"))[0], "program"), "vim") == null);
    try blockEvent(core, "session:s2", "block:q1", "title_changed", "{\"title\":\"renamed\"}");
    try testing.expectEqualStrings("renamed", field((try tabsOf(&recorder, a, "session:s2"))[0], "title"));
    try testing.expect(!core.sendText("block:q1", "ls\n"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, terminal_write, "block:q1"));
    try testing.expectEqual(@as(u32, 0), streamRestarts(core, "block:q1"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a demanded block that leaves its view stops" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();

    demand(core, demand_q1);
    try testing.expect(hasPane(core, "block:q1"));
    try waitStreams(core, 2);

    // Its tab closed: the stream goes although the app has not taken its demand back.
    try s2ViewChanged(core, a, 5, s2_view_tabs[1..]);
    try testing.expect(!hasPane(core, "block:q1"));
    try waitStreams(core, 1);

    // A demand for a block its session's view does not draw opens nothing.
    demand(core, demand_q1 ++ ",{\"session\":\"session:s2\",\"block\":\"block:nowhere\"},{\"session\":\"session:s3\",\"block\":\"block:r1\"}");
    try testing.expectEqual(@as(usize, 1), counts(core).panes);

    // The view of s3 arrives: its demanded block starts. The tab of s2 is back: so does that one.
    try answer(core, try requestId(core, view_method, "\"session:s3\""), try tabsView(a, "session:s3", 2, "window:r1", &s3_view_tabs, true));
    try testing.expect(hasPane(core, "block:r1"));
    try s2ViewChanged(core, a, 6, &s2_view_tabs);
    try testing.expect(hasPane(core, "block:q1"));
    try testing.expectEqual(@as(usize, 3), counts(core).panes);

    // A destroyed session takes its demanded blocks with it.
    try sessionEvent(core, "session:s2", "session_destroyed", "{}");
    try testing.expect(!hasPane(core, "block:q1"));
    try testing.expect(hasPane(core, "block:r1") and hasPane(core, "block:p1"));
    try waitStreams(core, 2);
}

test "Core: a parked core streams a demanded block" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();

    core.command("{\"op\":\"park\"}");
    try testing.expectEqual(@as(usize, 0), counts(core).panes);
    try waitStreams(core, 0);

    demand(core, demand_q1);
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    try testing.expect(watched(core, "block:q1"));
    try waitConnect(core, "session:s2", "block:q1");
    // Still parked: no session is shown.
    try testing.expect(try recorder.lastValue(a, "session") == .null);
    const stream = streamOf(core, "block:q1").?;

    // Shown again on that session: the stream goes on.
    core.command("{\"op\":\"resumeSession\",\"session\":\"session:s2\"}");
    try testing.expectEqual(@as(usize, 2), counts(core).panes);
    try testing.expect(streamOf(core, "block:q1").? == stream);
    try testing.expect(!watched(core, "block:q1"));

    // Parked again while it is demanded: only that block goes on streaming.
    core.command("{\"op\":\"park\"}");
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    try testing.expect(streamOf(core, "block:q1").? == stream);
    try testing.expect(watched(core, "block:q1"));
    try testing.expectEqual(@as(u32, 0), streamRestarts(core, "block:q1"));

    demand(core, "");
    try testing.expectEqual(@as(usize, 0), counts(core).panes);
    try waitStreams(core, 0);
    try testing.expectEqual(@as(usize, 0), queued(core, "session.detach"));
}

test "Core: a parked core's state lists the tabs of each session, and no stream opens (#518)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    try waitConnect(core, "session:s1", "block:p1");

    core.command("{\"op\":\"park\"}");
    // Every session is followed, the one shown until now from what its panes knew.
    try testing.expectEqual(@as(usize, 3), counts(core).follows);
    try testing.expectEqual(@as(usize, 0), counts(core).panes);
    try testing.expectEqual(@as(usize, 1), (try tabsOf(&recorder, a, "session:s1")).len);
    try testing.expectEqual(@as(usize, 2), (try tabsOf(&recorder, a, "session:s2")).len);
    try testing.expect(!try knowsTabs(&recorder, a, "session:s3"));
    try answer(core, try requestId(core, view_method, "\"session:s3\""), try tabsView(a, "session:s3", 2, "window:r1", &s3_view_tabs, true));
    try testing.expectEqual(@as(usize, 1), (try tabsOf(&recorder, a, "session:s3")).len);

    // A parked core that connects reads every view again, and opens no stream.
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    try answerBootstrapOf(core, a, null, &.{
        try tabsView(a, "session:s1", 1, "window:p1", &s1_view_tabs, true),
        try tabsView(a, "session:s2", 4, "window:q1", &s2_view_tabs, true),
        try tabsView(a, "session:s3", 2, "window:r1", &s3_view_tabs, true),
    });
    for ([_][]const u8{ "session:s1", "session:s2", "session:s3" }) |s| try testing.expectEqual(@as(usize, 1), queuedFor(core, view_method, s));
    try testing.expect(try recorder.lastValue(a, "session") == .null);
    try testing.expectEqual(@as(usize, 0), counts(core).panes);
    try testing.expectEqual(@as(usize, 0), queued(core, "data.connect"));
    try waitStreams(core, 0);
}

test "Core: a demanded block's stream starts again with a new connection, in its own session" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    demand(core, demand_q1);
    const stream = streamOf(core, "block:q1").?;

    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    // The demand and its pane outlive the link, as the panes of the shown session do.
    try testing.expect(streamOf(core, "block:q1").? == stream);
    try answerBootstrapOf(core, a, null, &.{
        try tabsView(a, "session:s1", 1, "window:p1", &s1_view_tabs, true),
        try tabsView(a, "session:s2", 4, "window:q1", &s2_view_tabs, true),
        try tabsView(a, "session:s3", 2, "window:r1", &s3_view_tabs, true),
    });
    try testing.expect(streamOf(core, "block:q1").? == stream);
    try testing.expectEqual(@as(u32, 1), streamRestarts(core, "block:q1"));
    try testing.expectEqual(@as(u32, 1), streamRestarts(core, "block:p1"));
    try testing.expect(watched(core, "block:q1"));
    try waitConnect(core, "session:s2", "block:q1");
    try testing.expectEqual(@as(usize, 0), connects(core, "session:s1", "block:q1"));
}

test "Core: a demanded block is never taken or sized, and is taken once its session is shown" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    demand(core, demand_q1);

    // Whatever the app does with the pane it looks at: a preview, a surface of its own, a
    // touch, a fit, a setting that fits every pane.
    core.panePreview("block:q1", &fake_window, 1000, 600);
    core.command("{\"op\":\"touch\",\"block\":\"block:q1\"}");
    core.command("{\"op\":\"fit\",\"block\":\"block:q1\"}");
    core.command("{\"op\":\"setting\",\"key\":\"fontSize\",\"value\":20}");
    core.paneSurface("block:q1", &fake_window, 1000, 600);
    core.command("{\"op\":\"touch\",\"block\":\"block:q1\"}");
    core.command("{\"op\":\"fit\",\"block\":\"block:q1\"}");
    core.paneResume("block:q1", &fake_window, 900, 600);
    try testing.expectEqual(@as(usize, 0), queuedFor(core, own_block, "block:q1"));
    try testing.expectEqual(@as(usize, 0), queuedFor(core, resize, "block:q1"));

    // Its session is shown: the pane, which has a surface, is taken and sized as one shown now.
    core.selectSession("session:s2");
    try testing.expectEqual(@as(usize, 1), queuedFor(core, own_block, "block:q1"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, resize, "block:q1"));
    try testing.expectEqual(@as(usize, 0), queuedFor(core, own_block, "block:q2"));

    // Looked at only again: nothing more is taken or sized.
    core.selectSession("session:s1");
    core.command("{\"op\":\"touch\",\"block\":\"block:q1\"}");
    core.command("{\"op\":\"fit\",\"block\":\"block:q1\"}");
    core.paneSurface("block:q1", &fake_window, 800, 600);
    try testing.expectEqual(@as(usize, 1), queuedFor(core, own_block, "block:q1"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, resize, "block:q1"));
}

test "Core: a demanded block asks for no ticket before its session is attached" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();
    // The server picked s1; the attach of s2 is on its way, and its view is read already.
    try answerBootstrapOf(core, a, try tabsView(a, "session:s1", 1, "window:p1", &s1_view_tabs, true), &.{});
    try answer(core, try requestId(core, view_method, "\"session:s2\""), try tabsView(a, "session:s2", 4, "window:q1", &s2_view_tabs, true));
    try testing.expect(!attachedTo(core, "session:s2"));

    demand(core, demand_q1);
    try testing.expect(hasPane(core, "block:q1"));
    // The shown session's pane asks at once; the demanded one waits for its session.
    try waitConnect(core, "session:s1", "block:p1");
    try std.Io.sleep(testing.io, .fromMilliseconds(150), .awake);
    try testing.expectEqual(@as(usize, 0), queuedFor(core, "data.connect", "block:q1"));

    try answerAttach(core, try tabsView(a, "session:s2", 4, "window:q1", &s2_view_tabs, true));
    // Its stream tries again by itself (after a second at first).
    for (0..1000) |_| {
        if (connects(core, "session:s2", "block:q1") > 0) break;
        try std.Io.sleep(testing.io, .fromMilliseconds(5), .awake);
    } else return error.NoDataConnect;
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: giving up a session's panes names no block of another session, and names a pane that stays watched" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    try answer(core, try requestId(core, view_method, "\"session:s3\""), try tabsView(a, "session:s3", 2, "window:r1", &s3_view_tabs, true));

    demand(core, demand_q1);
    try waitConnect(core, "session:s2", "block:q1");

    // s1 is shown no more: the watched block is of s2, and was never taken.
    core.selectSession("session:s3");
    try expectRequest(core, disown_block, "{\"session_id\":\"session:s1\",\"block_ids\":[\"block:p1\"]}");
    try testing.expectEqual(@as(usize, 1), queued(core, disown_block));
    try testing.expect(watched(core, "block:q1"));

    // s2 is shown, then shown no more: its pane that goes on being looked at is given up
    // with the other, as it may have been taken while it was a pane.
    core.selectSession("session:s2");
    try expectRequest(core, disown_block, "{\"session_id\":\"session:s3\",\"block_ids\":[\"block:r1\"]}");
    try testing.expect(!watched(core, "block:q1"));
    core.selectSession("session:s1");
    try expectRequest(core, disown_block, "{\"session_id\":\"session:s2\",\"block_ids\":[\"block:q1\",\"block:q2\"]}");
    try testing.expect(watched(core, "block:q1"));
    try testing.expect(!hasPane(core, "block:q2"));

    // Parked, the core goes on looking at the block. The next session it shows and
    // parks again gives up its own pane only.
    core.command("{\"op\":\"park\"}");
    try testing.expect(watched(core, "block:q1"));
    const given = queued(core, disown_block);
    core.selectSession("session:s3");
    try testing.expectEqual(given, queued(core, disown_block));
    core.command("{\"op\":\"park\"}");
    try testing.expectEqual(given + 1, queued(core, disown_block));
    try expectRequest(core, disown_block, "{\"session_id\":\"session:s3\",\"block_ids\":[\"block:r1\"]}");
}

// ------------------------------------------------- what the review of #506 found

test "size rules: a block given up is taken and sized again when its pane is shown, also by a resume" {
    // Shown, taken and sized; its overview opens; the block is given up; the overview
    // closes on its tab. Without the block given up that is no take (`resumed`).
    var s: rules.State = .{};
    try expectActions(true, fit_a, s.step(.surface, fit_a, true));
    s.owned = true;
    s.take_inflight = false;
    _ = s.step(.preview, fit_a, true);
    var kept = s;
    try expectActions(false, null, kept.step(.resumed, fit_a, true));
    s.givenUp();
    try expectActions(false, null, s.step(.fit, fit_a, false));
    try expectActions(true, fit_a, s.step(.resumed, fit_a, true));

    // Its surface stayed: the take and the size are owed, and go out once they can.
    var shown: rules.State = .{};
    try expectActions(true, fit_a, shown.step(.surface, fit_a, true));
    shown.givenUp();
    try expectActions(false, null, shown.step(.fit, fit_a, false));
    try expectActions(true, fit_a, shown.step(.online, fit_a, true));

    // A pane without a surface owes nothing until it has one.
    var hidden: rules.State = .{ .owned = true, .asked = fit_a };
    hidden.givenUp();
    try expectActions(false, null, hidden.step(.online, null, true));
    try expectActions(true, fit_a, hidden.step(.surface, fit_a, true));
}

test "Core: a pane given up while its block is demanded is taken and sized again when its session is shown" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();

    // q1 is a pane of the shown session, taken and sized; q2 too, on a surface that stays.
    core.selectSession("session:s2");
    core.paneSurface("block:q1", &fake_window, 1000, 600);
    core.paneSurface("block:q2", &fake_window, 1000, 600);
    try answer(core, try requestId(core, own_block, "\"block:q1\""), "{}");
    try answer(core, try requestId(core, own_block, "\"block:q2\""), "{}");
    try testing.expectEqual(@as(usize, 1), queuedFor(core, own_block, "block:q1"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, resize, "block:q1"));
    // The overview opens on q1, and the app draws both as cards from here on.
    core.panePreview("block:q1", &fake_window, 1000, 600);
    demand(core, demand_q1 ++ ",{\"session\":\"session:s2\",\"block\":\"block:q2\"}");

    // Another session is shown: both are given up, and looked at only.
    core.selectSession("session:s1");
    try expectRequest(core, disown_block, "{\"session_id\":\"session:s2\",\"block_ids\":[\"block:q1\",\"block:q2\"]}");
    try testing.expect(watched(core, "block:q1") and watched(core, "block:q2"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, own_block, "block:q1"));

    // s2 is shown again. q2 has its surface: taken and sized at once, as a pane made now.
    core.selectSession("session:s2");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, own_block, "block:q2"));
    try testing.expectEqual(@as(usize, 2), queuedFor(core, resize, "block:q2"));
    // q1 is a preview still: the overview closes on its tab, which is no return to a
    // pane this client holds, since it gave the block up.
    try testing.expectEqual(@as(usize, 1), queuedFor(core, own_block, "block:q1"));
    core.paneResume("block:q1", &fake_window, 1000, 600);
    try testing.expectEqual(@as(usize, 2), queuedFor(core, own_block, "block:q1"));
    try testing.expectEqual(@as(usize, 2), queuedFor(core, resize, "block:q1"));
}

test "Core: the answer to a take of a pane that went on watched is not the answer to the take of its show again" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    // q2 is a pane of the shown session, its take on its way; the app draws it as a card.
    core.selectSession("session:s2");
    core.paneSurface("block:q2", &fake_window, 1000, 600);
    const old = try requestId(core, own_block, "\"block:q2\"");
    demand(core, "{\"session\":\"session:s2\",\"block\":\"block:q2\"}");

    // Another session is shown, then s2 again: q2 is taken again, as a pane made now.
    core.selectSession("session:s1");
    try testing.expect(watched(core, "block:q2"));
    core.selectSession("session:s2");
    try testing.expectEqual(@as(usize, 2), queuedFor(core, own_block, "block:q2"));
    const new = try requestId(core, own_block, "\"block:q2\"");
    try testing.expect(new != old);

    // The first take's answer comes: it answers nothing the pane waits for now.
    try answer(core, old, "{\"blocks\":[{\"block_id\":\"block:q2\",\"owner\":\"client:other\"}]}");
    try testing.expect(takeState(core, "block:q2").taking);
    try expectAwaitedHeld(core);
    // The second's decides.
    try answer(core, new, "{}");
    try testing.expect(!takeState(core, "block:q2").taking);
    try testing.expect(takeState(core, "block:q2").owned);
    try expectAwaitedHeld(core);
}

/// A newer view of `session` arrives, whether the core shows or follows it.
fn viewOfChanged(core: *Core, a: std.mem.Allocator, comptime session: []const u8, revision: i64, active: []const u8, tabs: []const Tab) !void {
    try receiveFmt(core,
        \\{{"type":"event","seq":71,"payload":{{"type":"session_event","payload":{{"session_id":"{s}",
        \\"event":{{"type":"session_view_changed","payload":{{"revision":{d}}}}}}}}}}}
    , .{ session, revision });
    try answer(core, try requestId(core, view_method, "\"" ++ session ++ "\""), try tabsView(a, session, revision, active, tabs, true));
}

test "Core: a pane the shown session draws stays its pane when the demand names another session for it" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();

    // The tab of p1 is on its way to s2: the view of s2 has it already, that of s1 still.
    const q1_and_p1 = [_]Tab{
        .{ .window = "window:q1", .blocks = &.{"block:q1"}, .focused = "block:q1" },
        .{ .window = "window:p1", .blocks = &.{"block:p1"}, .focused = "block:p1" },
    };
    try viewOfChanged(core, a, "session:s2", 5, "window:q1", &q1_and_p1);
    const stream = streamOf(core, "block:p1").?;
    demand(core, "{\"session\":\"session:s2\",\"block\":\"block:p1\"}");
    try testing.expect(!watched(core, "block:p1"));
    try testing.expect(core.sendText("block:p1", "ls\n"));

    // s2 does not keep it after all: the pane of the shown session is not lost.
    try viewOfChanged(core, a, "session:s2", 6, "window:q1", &s2_view_tabs);
    try testing.expect(hasPane(core, "block:p1"));
    try testing.expect(!watched(core, "block:p1"));

    // It does move: s1 draws it no more, and s2's view, which does, keeps it looked at.
    try viewOfChanged(core, a, "session:s2", 7, "window:q1", &q1_and_p1);
    const other_tab = [_]Tab{.{ .window = "window:p2", .blocks = &.{"block:p2"}, .focused = "block:p2" }};
    try viewOfChanged(core, a, "session:s1", 2, "window:p2", &other_tab);
    try testing.expect(watched(core, "block:p1"));
    try testing.expect(streamOf(core, "block:p1").? == stream);
    try testing.expect(!core.sendText("block:p1", "ls\n"));
    try testing.expect(hasPane(core, "block:p2") and !watched(core, "block:p2"));
}

test "Core: a drag on a watched pane scrolls what it holds and sends nothing" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    demand(core, demand_q1);

    // Its program asked for the mouse wheel, and its stream is live.
    const entry = core.entries.get("block:q1").?;
    entry.stream.?.live_snapshot.store(true, .release);
    entry.pane.setFontSizePx(10);
    entry.pane.surface_h = 288;
    entry.pane.write("\x1b[?1049h\x1b[?1007h\x1b[?1000h");
    core.panePan("block:q1", 0, 24, 30, 30);
    try testing.expectEqual(@as(usize, 0), queued(core, protocol.methods.blockEvent));
    try testing.expectEqual(@as(usize, 0), queuedFor(core, terminal_write, "block:q1"));

    // As a pane of the shown session the same drag is the program's.
    core.selectSession("session:s2");
    core.panePan("block:q1", 0, 24, 30, 30);
    try testing.expect(queued(core, protocol.methods.blockEvent) > 0);
}

test "Core: a ticket refused for a watched block is not reported; one for a pane is" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    demand(core, demand_q1);
    try waitConnect(core, "session:s2", "block:q1");
    try waitConnect(core, "session:s1", "block:p1");

    try answerError(core, try requestId(core, "data.connect", "\"block:q1\""), "internal");
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try answerError(core, try requestId(core, "data.connect", "\"block:p1\""), "internal");
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
}

test "Core: input a pane had not sent is dropped when it becomes watched" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    demand(core, demand_q1);
    core.selectSession("session:s2");

    // One write is on its way; what is typed meanwhile waits for its answer.
    try testing.expect(core.sendText("block:q1", "first"));
    try testing.expect(core.sendText("block:q1", "second"));
    try testing.expectEqual(@as(usize, 1), queuedFor(core, terminal_write, "block:q1"));
    const write = try requestId(core, terminal_write, "\"block:q1\"");

    core.selectSession("session:s1");
    try testing.expect(watched(core, "block:q1"));
    core.selectSession("session:s2");
    // The answer lets the next write go: there is none, typed for a pane that is no more.
    try answer(core, write, "{}");
    try testing.expectEqual(@as(usize, 1), queuedFor(core, terminal_write, "block:q1"));
    try testing.expect(core.sendText("block:q1", "third"));
    try testing.expectEqual(@as(usize, 2), queuedFor(core, terminal_write, "block:q1"));
}

test "Core: a title from the stream of a watched block is not its pane's" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();
    demand(core, demand_q1);

    const stream = streamOf(core, "block:q1").?;
    stream.owner.title(stream.owner.ctx, "from the stream");
    {
        core.lock.lock();
        defer core.lock.unlock();
        try testing.expect(core.entries.get("block:q1").?.title == null);
    }
    try testing.expect(std.mem.find(u8, field((try tabsOf(&recorder, a, "session:s2"))[0], "title"), "from the stream") == null);

    // The pane of the shown session takes it, as any pane does.
    core.selectSession("session:s2");
    stream.owner.title(stream.owner.ctx, "from the stream");
    try testing.expectEqualStrings("from the stream", field(model.get(try recorder.lastValue(a, "blocks"), "block:q1").?, "title"));
}

test "Core: a pane whose tab went to the session shown next is that session's pane, on the same stream" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try attachedToAll(&recorder, a);
    defer core.destroy();

    // The tab of p1 is on its way from s1, which is shown, to s2: both views have it, and
    // the app draws it as a card of s2.
    const q1_and_p1 = [_]Tab{
        .{ .window = "window:q1", .blocks = &.{"block:q1"}, .focused = "block:q1" },
        .{ .window = "window:p1", .blocks = &.{"block:p1"}, .focused = "block:p1" },
    };
    try viewOfChanged(core, a, "session:s2", 5, "window:q1", &q1_and_p1);
    const stream = streamOf(core, "block:p1").?;
    demand(core, "{\"session\":\"session:s2\",\"block\":\"block:p1\"}");
    try testing.expect(!watched(core, "block:p1"));

    core.selectSession("session:s2");
    try testing.expect(!watched(core, "block:p1"));
    try testing.expect(streamOf(core, "block:p1").? == stream);
    try testing.expectEqual(@as(u32, 0), streamRestarts(core, "block:p1"));
    {
        core.lock.lock();
        defer core.lock.unlock();
        // A ticket its stream asks for from here on names s2, which draws it.
        try testing.expectEqualStrings("session:s2", core.entries.get("block:p1").?.session);
    }
    try testing.expect(model.get(try recorder.lastValue(a, "blocks"), "block:p1") != null);
    try testing.expect(core.sendText("block:p1", "ls\n"));
}

// ------------------------------------------------------- client actions (#546)

const url_open = @import("UrlOpen.zig");
const reply_method = protocol.methods.clientReply;
const keymap_method = protocol.methods.clientKeymap;

/// What the core handed its host to open, in order. One test at a time uses it.
const UrlTaker = struct {
    var handed: std.ArrayList([]u8) = .empty;
    /// False: the host takes no link, as an app that cannot read the handoff.
    var takes: bool = true;

    fn take(_: *anyopaque, text: []const u8) bool {
        const gpa = testing.allocator;
        if (!takes) return false;
        handed.append(gpa, gpa.dupe(u8, text) catch @panic("out of memory")) catch @panic("out of memory");
        return true;
    }

    fn reset() void {
        for (handed.items) |text| testing.allocator.free(text);
        handed.deinit(testing.allocator);
        handed = .empty;
        takes = true;
    }

    fn last() ?[]const u8 {
        return if (handed.items.len == 0) null else handed.items[handed.items.len - 1];
    }
};

/// A core that shows `session:a` with the terminal `block:t`, whose host takes links. With
/// `on` the person turned remote control on.
fn withUrlTaker(recorder: *Recorder, on: bool) !*Core {
    UrlTaker.reset();
    const core = try withTerminal(recorder, me);
    core.host.onUrlOpen = UrlTaker.take;
    if (on) core.command("{\"op\":\"setting\",\"key\":\"remoteControl\",\"value\":true}");
    // Velo is on the phone's screen, and the server answered the mark of its coming there.
    try onScreen(core, true);
    return core;
}

/// The app says Velo is on the phone's screen or left it; the server answers the mark the core sends for it.
fn onScreen(core: *Core, shown: bool) !void {
    core.command(if (shown) "{\"op\":\"setting\",\"key\":\"onScreen\",\"value\":true}" else "{\"op\":\"setting\",\"key\":\"onScreen\",\"value\":false}");
    try answerMark(core);
}

/// The server answers the mark the core waits for, if any (`UrlOpen.Gate`).
fn answerMark(core: *Core) !void {
    const id = lastMark(core) orelse return;
    try answer(core, id, "{\"principal\":{\"kind\":\"tailscale\"}}");
}

/// The mark the core sent last and still waits for. An older one may wait beside it: its
/// answer means nothing any more.
fn lastMark(core: *Core) ?u64 {
    core.lock.lock();
    defer core.lock.unlock();
    var found: ?u64 = null;
    var it = core.pending.iterator();
    while (it.next()) |kv| if (kv.value_ptr.* == .url_mark) {
        if (found == null or kv.key_ptr.* > found.?) found = kv.key_ptr.*;
    };
    return found;
}

/// An answer that carries the count of the events the server had sent when it made it.
fn answerAt(core: *Core, id: u64, seq: i64) !void {
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"seq\":{d},\"payload\":{{}}}}", .{ id, seq });
}

/// A `client_performed` event: the request `requester` made of the client `target` ended as `outcome`.
fn performEnded(core: *Core, target: []const u8, requester: []const u8, outcome: []const u8) !void {
    try performEndedAt(core, 10, target, requester, url_open.action, outcome);
}

/// The same as the server's event `seq`, for the action `name`.
fn performEndedAt(core: *Core, seq: i64, target: []const u8, requester: []const u8, name: []const u8, outcome: []const u8) !void {
    try receiveFmt(core,
        \\{{"type":"event","seq":{d},"payload":{{"type":"client_performed","payload":{{"client_id":"{s}",
        \\"action":"{s}","requester":{{"client_id":"{s}","info":{{"kind":"cli","name":"rex"}}}},
        \\"outcome":"{s}","error":{{"code":"{s}","message":"Velo 2.0.0 did not answer within 10s"}}}}}}}}
    , .{ seq, target, name, requester, outcome, outcome });
}

/// The server says that the request this client just refused ended, as it does after each answer.
fn refusalEnded(core: *Core) !void {
    try performEnded(core, "client:me", "client:cli", "refused");
}

/// A `client_perform_requested` event as the server sends it for `rex open`, to no session.
/// `context` is the request's `session_id` and `block_id` members, each with its comma.
fn performRequested(core: *Core, call: []const u8, name: []const u8, args: []const u8, context: []const u8) !void {
    try performRequestedAt(core, 9, call, name, args, context);
}

/// The same as the server's event `seq`.
fn performRequestedAt(core: *Core, seq: i64, call: []const u8, name: []const u8, args: []const u8, context: []const u8) !void {
    try receiveFmt(core,
        \\{{"type":"event","seq":{d},"payload":{{"type":"client_perform_requested","payload":{{"call_id":"{s}",
        \\"action":"{s}","args":{s},"origin":"cli",{s}"requester":{{"client_id":"client:cli",
        \\"info":{{"kind":"cli","platform":"linux","name":"rex","version":"1.0.0"}},
        \\"principal":{{"kind":"peer","transport":"unix","display":"uid 1001"}}}}}}}}}}
    , .{ seq, call, name, args, context });
}

/// The core reads a request to open `url`, the server's event `seq`.
fn openReadAt(core: *Core, seq: i64, call: []const u8, comptime url: []const u8) !void {
    try performRequestedAt(core, seq, call, url_open.action, "{\"url\":\"" ++ url ++ "\"}", from_pane);
}

const from_pane = "\"session_id\":\"session:a\",\"block_id\":\"" ++ term_block ++ "\",";

/// A request to open `url`, read while its caller waits: the server answers the mark sent after it.
fn openRequested(core: *Core, call: []const u8, comptime url: []const u8, context: []const u8) !void {
    try openRead(core, call, url, context);
    try answerMark(core);
}

/// The core reads a request to open `url`. Whether its caller still waits is not known yet.
fn openRead(core: *Core, call: []const u8, comptime url: []const u8, context: []const u8) !void {
    try performRequested(core, call, url_open.action, "{\"url\":\"" ++ url ++ "\"}", context);
}

/// The quiet time after a link is over (`UrlOpen.quiet_ms`).
fn quietPassed(core: *Core) void {
    core.lock.lock();
    defer core.lock.unlock();
    if (core.url_pace.last_ms) |*last| last.* -= url_open.quiet_ms;
}

fn paceMark(core: *Core) ?i64 {
    core.lock.lock();
    defer core.lock.unlock();
    return core.url_pace.last_ms;
}

/// The newest `client.reply` is the one for `call`, with `code` (null: performed).
fn expectReply(core: *Core, comptime call: []const u8, comptime code: ?[]const u8) !void {
    const text = try lastQueued(core, reply_method);
    defer testing.allocator.free(text);
    const want = if (code) |c|
        "\"payload\":{\"call_id\":\"" ++ call ++ "\",\"error\":{\"code\":\"" ++ c ++ "\",\"message\":\""
    else
        "\"payload\":{\"call_id\":\"" ++ call ++ "\",\"result\":null}}";
    if (std.mem.find(u8, text, want) == null) {
        std.debug.print("reply\n  {s}\nlacks\n  {s}\n", .{ text, want });
        return error.TestExpectedEqual;
    }
}

test "Core: with remote control off a perform request is answered not_supported at once" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, false);
    defer core.destroy();
    defer UrlTaker.reset();

    // Nothing is declared, and the server asks all the same.
    try testing.expectEqual(@as(usize, 0), queued(core, keymap_method));
    try openRequested(core, "1", "https://example.com/", from_pane);
    try expectReply(core, "1", "not_supported");
    try expectQueued(core, reply_method, "turned off on this phone");
    try openRequested(core, "2", "http://localhost:5173/", from_pane);
    try expectReply(core, "2", "not_supported");
    try performRequested(core, "3", "pane.split", "{\"direction\":\"right\"}", from_pane);
    try expectReply(core, "3", "not_supported");
    try testing.expectEqual(@as(usize, 3), queued(core, reply_method));
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);

    // Without a call there is nothing to answer.
    try receiveFmt(core, "{{\"type\":\"event\",\"seq\":9,\"payload\":{{\"type\":\"client_perform_requested\",\"payload\":{{\"action\":\"{s}\"}}}}}}", .{url_open.action});
    try testing.expectEqual(@as(usize, 3), queued(core, reply_method));
}

test "Core: turning remote control on declares client.url.open, once per connection" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    try testing.expectEqual(@as(usize, 1), queued(core, keymap_method));
    try expectQueued(core, keymap_method, "\"payload\":{\"actions\":[{\"name\":\"client.url.open\",\"kind\":\"client\"");
    core.command("{\"op\":\"setting\",\"key\":\"remoteControl\",\"value\":true}");
    try testing.expectEqual(@as(usize, 1), queued(core, keymap_method));

    // Off declares nothing more, and each request is answered by this client.
    core.command("{\"op\":\"setting\",\"key\":\"remoteControl\",\"value\":false}");
    try testing.expectEqual(@as(usize, 1), queued(core, keymap_method));
    try openRequested(core, "1", "https://example.com/", from_pane);
    try expectReply(core, "1", "not_supported");

    // A new connection declares again, when the switch is on then.
    try reconnect(core, me);
    try testing.expectEqual(@as(usize, 0), queued(core, keymap_method));
    core.command("{\"op\":\"setting\",\"key\":\"remoteControl\",\"value\":true}");
    try testing.expectEqual(@as(usize, 1), queued(core, keymap_method));
    try reconnect(core, me);
    try testing.expectEqual(@as(usize, 1), queued(core, keymap_method));
}

test "Core: a core told before it connects declares with its bootstrap" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();
    core.command("{\"op\":\"setting\",\"key\":\"remoteControl\",\"value\":true}");
    try testing.expectEqual(@as(usize, 0), queued(core, keymap_method));
    try bootstrapAgain(core, me);
    try testing.expectEqual(@as(usize, 1), queued(core, keymap_method));
}

test "Core: a web link goes to the app, and the app's answer to the server" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    try openRequested(core, "1", "https://example.com/a?b=1", from_pane);
    try testing.expectEqualStrings("{\"call\":\"1\",\"url\":\"https://example.com/a?b=1\"}", UrlTaker.last().?);
    // The server waits until the browser has the link.
    try testing.expectEqual(@as(usize, 0), queued(core, reply_method));
    core.command("{\"op\":\"urlOpened\",\"call\":\"1\",\"outcome\":\"opened\"}");
    try expectReply(core, "1", null);
    // One answer for one call.
    core.command("{\"op\":\"urlOpened\",\"call\":\"1\",\"outcome\":\"opened\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, reply_method));

    // From outside a Rex terminal: no session, no pane.
    quietPassed(core);
    try openRequested(core, "2", "http://example.com:8080/", "");
    try testing.expectEqualStrings("{\"call\":\"2\",\"url\":\"http://example.com:8080/\"}", UrlTaker.last().?);
    core.command("{\"op\":\"urlOpened\",\"call\":\"2\",\"outcome\":\"no_app\"}");
    try expectReply(core, "2", "internal");
    core.command("{\"op\":\"urlOpened\",\"call\":\"3\",\"outcome\":\"opened\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, reply_method));

    // The phone shows another app. The answer for a call that is over still said a link opened.
    quietPassed(core);
    try openRequested(core, "4", "https://example.com/", from_pane);
    core.command("{\"op\":\"urlOpened\",\"call\":\"4\",\"outcome\":\"away\"}");
    try expectReply(core, "4", "refused");
    try expectQueued(core, reply_method, "not on the phone's screen");
}

test "Core: links that are not web links are refused and never reach the app" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    try openRequested(core, "1", "intent://example.com/#Intent;scheme=https;end", from_pane);
    try expectReply(core, "1", "refused");
    try expectQueued(core, reply_method, "Velo opens http and https links only.");
    try openRequested(core, "2", "file:///sdcard/Download/a.apk", from_pane);
    try expectReply(core, "2", "refused");
    try openRequested(core, "3", "content://com.android.contacts/contacts/1", from_pane);
    try expectReply(core, "3", "refused");
    try openRequested(core, "4", "javascript:alert(1)", from_pane);
    try expectReply(core, "4", "refused");
    try openRequested(core, "5", "https://bank.example@evil.example/", from_pane);
    try expectReply(core, "5", "refused");
    // The server checks the arguments of a declared action; a request without the link is refused too.
    try performRequested(core, "6", url_open.action, "{}", from_pane);
    try expectReply(core, "6", "refused");
    try performRequested(core, "7", url_open.action, "{\"url\":7}", from_pane);
    try expectReply(core, "7", "refused");
    // An action Velo does not perform.
    try performRequested(core, "8", "client.file.open", "{\"path\":\"a\"}", from_pane);
    try expectReply(core, "8", "not_supported");
    try testing.expectEqual(@as(usize, 8), queued(core, reply_method));
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
}

test "Core: a request that names a session or a pane this core does not have is refused" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    try openRequested(core, "1", "https://example.com/", "\"session_id\":\"session:elsewhere\",\"block_id\":\"" ++ term_block ++ "\",");
    try expectReply(core, "1", "refused");
    try expectQueued(core, reply_method, "names a session");
    try openRequested(core, "2", "https://example.com/", "\"session_id\":\"session:a\",\"block_id\":\"block:elsewhere\",");
    try expectReply(core, "2", "refused");
    try expectQueued(core, reply_method, "names a pane");
    // A pane without its session.
    try openRequested(core, "3", "https://example.com/", "\"block_id\":\"" ++ term_block ++ "\",");
    try expectReply(core, "3", "refused");
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);

    // The session alone, and a pane of a session whose panes the core has not read.
    try openRequested(core, "4", "https://example.com/", "\"session_id\":\"session:a\",");
    try testing.expectEqual(@as(usize, 1), UrlTaker.handed.items.len);
    try openRequested(core, "5", "https://example.com/", "\"session_id\":\"session:b\",\"block_id\":\"block:unseen\",");
    try testing.expectEqual(@as(usize, 2), UrlTaker.handed.items.len);

    // A view that is behind may not have a new pane yet: the pane is not looked for.
    try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":9}");
    try openRequested(core, "6", "https://example.com/", "\"session_id\":\"session:a\",\"block_id\":\"block:new\",");
    try testing.expectEqual(@as(usize, 3), UrlTaker.handed.items.len);
    try testing.expectEqual(@as(usize, 3), queued(core, reply_method));
}

test "Core: a fenced core refuses a request from a session outside its fence" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    UrlTaker.reset();
    defer UrlTaker.reset();
    const core = try Core.create(testing.allocator, recorder.host(), .{}, 1);
    defer core.destroy();
    core.host.onUrlOpen = UrlTaker.take;
    core.command("{\"op\":\"fence\",\"prefix\":\"t546-\"}");
    core.command("{\"op\":\"setting\",\"key\":\"remoteControl\",\"value\":true}");
    const id = registerBootstrap(core);
    try receiveFmt(core,
        \\{{"type":"response","id":"{d}","payload":{{"attach_all":{{"sessions":[
        \\{{"session_id":"session:mine","label":"t546-a"}},{{"session_id":"session:theirs","label":"work"}}]}},
        \\"selected_session":null,"data_tickets":[]}}}}
    , .{id});
    try onScreen(core, true);

    try openRequested(core, "1", "https://example.com/", "\"session_id\":\"session:theirs\",");
    try expectReply(core, "1", "refused");
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    try openRequested(core, "2", "https://example.com/", "\"session_id\":\"session:mine\",");
    try testing.expectEqual(@as(usize, 1), UrlTaker.handed.items.len);
}

test "Core: a localhost link goes to the app with the pane its forward is made through" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    try openRequested(core, "1", "http://LocalHost:5173/cb?code=1", from_pane);
    try testing.expectEqualStrings(
        "{\"call\":\"1\",\"url\":\"http://LocalHost:5173/cb?code=1\",\"loopback\":{\"scheme\":\"http\",\"host\":\"localhost\",\"port\":5173,\"rest\":\"/cb?code=1\"},\"block\":\"" ++ term_block ++ "\"}",
        UrlTaker.last().?,
    );
    // The person allowed the forward, and the browser has the link.
    core.command("{\"op\":\"urlOpened\",\"call\":\"1\",\"outcome\":\"opened\"}");
    try expectReply(core, "1", null);

    // The person declined it.
    quietPassed(core);
    try openRequested(core, "2", "http://127.0.0.1:8000/", from_pane);
    core.command("{\"op\":\"urlOpened\",\"call\":\"2\",\"outcome\":\"declined\"}");
    try expectReply(core, "2", "refused");
    try expectQueued(core, reply_method, "declined to forward the port");

    // The forward was not made: the app's own words go to the asking client.
    try openRequested(core, "3", "http://[::1]:8000/", from_pane);
    core.command("{\"op\":\"urlOpened\",\"call\":\"3\",\"outcome\":\"forward_failed\",\"detail\":\"Velo could not listen on a port of this phone.\"}");
    try expectReply(core, "3", "internal");
    try expectQueued(core, reply_method, "Velo could not listen on a port of this phone.");

    // A request that names no pane, or one of another session, goes through the pane on screen.
    try openRequested(core, "4", "http://localhost:3000/", "");
    try testing.expect(std.mem.endsWith(u8, UrlTaker.last().?, ",\"block\":\"" ++ term_block ++ "\"}"));
    try openRequested(core, "5", "http://localhost:3000/", "\"session_id\":\"session:b\",\"block_id\":\"block:unseen\",");
    try testing.expect(std.mem.endsWith(u8, UrlTaker.last().?, ",\"block\":\"" ++ term_block ++ "\"}"));
}

test "Core: a parked core refuses a localhost link and still opens a web link" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    // Another remote is on the phone's screen.
    core.command("{\"op\":\"park\"}");
    try openRequested(core, "1", "http://localhost:5173/", from_pane);
    try expectReply(core, "1", "refused");
    try expectQueued(core, reply_method, "Open this remote in Velo first.");
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    try openRequested(core, "2", "https://example.com/", from_pane);
    try testing.expectEqual(@as(usize, 1), UrlTaker.handed.items.len);
}

test "Core: a dropped link ends the request the app holds" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    try openRequested(core, "1", "http://localhost:5173/", from_pane);
    try testing.expectEqual(@as(usize, 1), UrlTaker.handed.items.len);
    // The server answers the asking client itself (`client_unavailable`).
    try reconnect(core, me);
    core.command("{\"op\":\"urlOpened\",\"call\":\"1\",\"outcome\":\"opened\"}");
    try testing.expectEqual(@as(usize, 0), queued(core, reply_method));

    // While the link is down nothing can be answered, and nothing is handed on.
    {
        core.lock.lock();
        defer core.lock.unlock();
        core.linkEnded();
    }
    core.command("{\"op\":\"urlOpened\",\"call\":\"1\",\"outcome\":\"declined\"}");
    try testing.expectEqual(@as(usize, 0), queued(core, reply_method));
}

test "Core: a newer request takes the place of the one the app holds" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    // The server gave up on the first (its caller's wait ran out) and sent the next.
    try openRequested(core, "1", "http://localhost:5173/", from_pane);
    try openRequested(core, "2", "http://localhost:5174/", from_pane);
    try testing.expectEqual(@as(usize, 2), UrlTaker.handed.items.len);
    core.command("{\"op\":\"urlOpened\",\"call\":\"1\",\"outcome\":\"opened\"}");
    try testing.expectEqual(@as(usize, 0), queued(core, reply_method));
    core.command("{\"op\":\"urlOpened\",\"call\":\"2\",\"outcome\":\"declined\"}");
    try expectReply(core, "2", "refused");
    try testing.expectEqual(@as(usize, 1), queued(core, reply_method));
}

test "Core: a host that takes no links answers not_supported" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    core.command("{\"op\":\"setting\",\"key\":\"remoteControl\",\"value\":true}");
    try openRequested(core, "1", "https://example.com/", from_pane);
    try expectReply(core, "1", "not_supported");
}

test "Core: a loop of requests opens one link, and the next opens after the quiet time" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    // Velo beside another app in split screen: it stays on screen, so the app opens each link it gets.
    try testing.expect(paceMark(core) == null);
    try openRequested(core, "1", "https://example.com/1", from_pane);
    core.command("{\"op\":\"urlOpened\",\"call\":\"1\",\"outcome\":\"opened\"}");
    try expectReply(core, "1", null);
    try testing.expect(paceMark(core) != null);
    inline for (.{ "2", "3", "4", "5", "6" }) |call| {
        try openRequested(core, call, "https://example.com/" ++ call, from_pane);
        try expectReply(core, call, "refused");
        try expectQueued(core, reply_method, "Velo opens one link in 3 seconds.");
    }
    // A localhost link is held back before its question.
    try openRequested(core, "7", "http://localhost:5173/", from_pane);
    try expectReply(core, "7", "refused");
    try expectQueued(core, reply_method, "Velo opens one link in 3 seconds.");
    try testing.expectEqual(@as(usize, 1), UrlTaker.handed.items.len);
    try testing.expectEqual(@as(usize, 7), queued(core, reply_method));

    // A request held back starts the quiet time anew: the loop gets no link while it goes on.
    {
        core.lock.lock();
        defer core.lock.unlock();
        core.url_pace.last_ms.? -= url_open.quiet_ms - 1000;
    }
    const before = paceMark(core).?;
    try openRequested(core, "8", "https://example.com/8", from_pane);
    try expectReply(core, "8", "refused");
    try testing.expect(paceMark(core).? >= before + url_open.quiet_ms - 1000);
    try testing.expectEqual(@as(usize, 1), UrlTaker.handed.items.len);

    // The loop ended: the next link opens.
    quietPassed(core);
    try openRequested(core, "9", "https://example.com/9", from_pane);
    try testing.expectEqualStrings("{\"call\":\"9\",\"url\":\"https://example.com/9\"}", UrlTaker.last().?);
    try testing.expectEqual(@as(usize, 2), UrlTaker.handed.items.len);
}

test "Core: only a link that opened starts the quiet time" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    // Declined, away, and a request refused for its link: the next request is not held back.
    try openRequested(core, "1", "http://localhost:5173/", from_pane);
    core.command("{\"op\":\"urlOpened\",\"call\":\"1\",\"outcome\":\"declined\"}");
    try openRequested(core, "2", "https://example.com/", from_pane);
    core.command("{\"op\":\"urlOpened\",\"call\":\"2\",\"outcome\":\"away\"}");
    try openRequested(core, "3", "javascript:alert(1)", from_pane);
    try expectReply(core, "3", "refused");
    try testing.expect(paceMark(core) == null);
    try openRequested(core, "4", "https://example.com/", from_pane);
    try testing.expectEqual(@as(usize, 3), UrlTaker.handed.items.len);
    core.command("{\"op\":\"urlOpened\",\"call\":\"4\",\"outcome\":\"opened\"}");
    const opened = paceMark(core).?;

    // Within the quiet time a request that opens nothing gets its own answer and does not start it anew.
    {
        core.lock.lock();
        defer core.lock.unlock();
        core.url_pace.last_ms.? -= 1000;
    }
    try openRequested(core, "5", "file:///etc/passwd", from_pane);
    try expectQueued(core, reply_method, "Velo opens http and https links only.");
    core.command("{\"op\":\"setting\",\"key\":\"remoteControl\",\"value\":false}");
    try openRequested(core, "6", "https://example.com/", from_pane);
    try expectReply(core, "6", "not_supported");
    try testing.expectEqual(opened - 1000, paceMark(core).?);

    // The quiet time outlasts a new connection.
    core.command("{\"op\":\"setting\",\"key\":\"remoteControl\",\"value\":true}");
    try reconnect(core, me);
    try testing.expectEqual(opened - 1000, paceMark(core).?);
}

test "Core: a link the app does not take is answered internal at once" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    // The handoff did not reach the app, or the app could not read it.
    UrlTaker.takes = false;
    try openRequested(core, "1", "https://example.com/", from_pane);
    try expectReply(core, "1", "internal");
    try expectQueued(core, reply_method, "Velo could not open the link.");
    try testing.expectEqual(@as(usize, 1), queued(core, reply_method));
    // The call is over, and no link opened: nothing is held back.
    core.command("{\"op\":\"urlOpened\",\"call\":\"1\",\"outcome\":\"declined\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, reply_method));
    try testing.expect(paceMark(core) == null);

    UrlTaker.takes = true;
    try openRequested(core, "2", "http://localhost:5173/", from_pane);
    try testing.expectEqual(@as(usize, 1), UrlTaker.handed.items.len);
    core.command("{\"op\":\"urlOpened\",\"call\":\"2\",\"outcome\":\"opened\"}");
    try expectReply(core, "2", null);
}

test "Core: the app's own look at the switch answers not_supported" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    try openRequested(core, "1", "https://example.com/", from_pane);
    core.command("{\"op\":\"urlOpened\",\"call\":\"1\",\"outcome\":\"off\"}");
    try expectReply(core, "1", "not_supported");
    try expectQueued(core, reply_method, "turned off on this phone");
    try testing.expect(paceMark(core) == null);
}

test "Core: a request read while Velo is behind another app opens nothing (#559)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    try onScreen(core, false);
    try openRequested(core, "1", "https://example.com/", from_pane);
    try expectReply(core, "1", "refused");
    try expectQueued(core, reply_method, "not on the phone's screen when the request came");
    try refusalEnded(core);
    try openRequested(core, "2", "http://localhost:5173/", from_pane);
    try expectReply(core, "2", "refused");
    try refusalEnded(core);
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    // Refused for being away, which starts no quiet time.
    try testing.expect(paceMark(core) == null);
    // The other answers do not change.
    try openRequested(core, "3", "javascript:alert(1)", from_pane);
    try expectQueued(core, reply_method, "Velo opens http and https links only.");
    try refusalEnded(core);
    // Nothing is sent for a mark while Velo is away: none could be answered in time to matter.
    try testing.expectEqual(@as(?u64, null), lastMark(core));

    // In front again, and the server answered the mark: the next request opens.
    try onScreen(core, true);
    try openRequested(core, "4", "https://example.com/4", from_pane);
    try testing.expectEqualStrings("{\"call\":\"4\",\"url\":\"https://example.com/4\"}", UrlTaker.last().?);
}

test "Core: a request the server sent while Velo was away is refused when it is read late (#559)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    // Velo goes behind another app. Android holds its network back, and the server's request
    // waits on the way while `rex open` runs out of its ten seconds.
    try onScreen(core, false);
    // Velo comes forward: the core sends a mark, and reads what waited before the mark's answer.
    core.command("{\"op\":\"setting\",\"key\":\"onScreen\",\"value\":true}");
    const mark = lastMark(core).?;
    try openRead(core, "19", "https://example.com/late", from_pane);
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    try expectReply(core, "19", "refused");
    try expectQueued(core, reply_method, "not on the phone's screen when the request came");
    try performEnded(core, "client:me", "client:cli", "timeout");
    // The mark's answer: all the server sent while Velo was away has been read.
    try answer(core, mark, "{}");
    try answerMark(core);
    try openRequested(core, "21", "https://example.com/now", from_pane);
    try testing.expectEqualStrings("{\"call\":\"21\",\"url\":\"https://example.com/now\"}", UrlTaker.last().?);
}

test "Core: a request that waited in the server's line while Velo was away opens nothing (#559)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    // Two requests while Velo is behind another app. The server sends the first, which waits
    // on the way, and keeps the second in its line until the first ends.
    try onScreen(core, false);
    core.command("{\"op\":\"setting\",\"key\":\"onScreen\",\"value\":true}");
    const came = lastMark(core).?;
    try openRead(core, "1", "https://example.com/first", from_pane);
    try expectReply(core, "1", "refused");
    // The mark of coming to the screen is answered: the server made no other request before it.
    try answer(core, came, "{}");
    try testing.expectEqual(@as(?u64, null), lastMark(core));
    // The server reads the refusal, says the first ended, and sends the second. Only now the
    // core sends a mark: one sent with the refusal is answered before the second is made (measured).
    try refusalEnded(core);
    const first = lastMark(core).?;
    try openRead(core, "2", "http://localhost:5173/", from_pane);
    try expectReply(core, "2", "refused");
    try expectQueued(core, reply_method, "not on the phone's screen when the request came");
    try answer(core, first, "{}");
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    // The second ended and none follows. The line is empty when this mark is answered.
    try refusalEnded(core);
    const second = lastMark(core).?;
    try testing.expect(second > first);
    try openRead(core, "3", "https://example.com/before-the-answer", from_pane);
    try expectReply(core, "3", "refused");
    try answer(core, second, "{}");
    try refusalEnded(core);
    try answerMark(core);
    // No request since the last mark: nothing more is sent, and a request asked now opens.
    try testing.expectEqual(@as(?u64, null), lastMark(core));
    try refusalEnded(core);
    try testing.expectEqual(@as(?u64, null), lastMark(core));
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    try testing.expect(paceMark(core) == null);
    try openRequested(core, "4", "https://example.com/now", from_pane);
    try testing.expectEqualStrings("{\"call\":\"4\",\"url\":\"https://example.com/now\"}", UrlTaker.last().?);
}

test "Core: with a server that does not say when a request ends, a mark follows each request read while Velo was not there (#559)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    try onScreen(core, false);
    core.command("{\"op\":\"setting\",\"key\":\"onScreen\",\"value\":true}");
    const came = lastMark(core).?;
    try openRead(core, "1", "https://example.com/first", from_pane);
    try expectReply(core, "1", "refused");
    try answer(core, came, "{}");
    // The next request, and no word that the first ended: the core does not wait for one again.
    try openRead(core, "2", "https://example.com/second", from_pane);
    try expectReply(core, "2", "refused");
    const mark = lastMark(core).?;
    try answer(core, mark, "{}");
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    try openRequested(core, "3", "https://example.com/now", from_pane);
    try testing.expectEqualStrings("{\"call\":\"3\",\"url\":\"https://example.com/now\"}", UrlTaker.last().?);
}

test "Core: a request sent while Velo was away, over a link not ready when Velo came forward, opens nothing (#559)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    // Velo is behind another app. The link drops, and the core sends the bootstrap of a new one.
    try onScreen(core, false);
    core.lock.lock();
    core.linkEnded();
    core.lock.unlock();
    const id = registerBootstrap(core);
    // Velo comes forward before the core read the bootstrap's answer: no mark can be sent.
    core.command("{\"op\":\"setting\",\"key\":\"onScreen\",\"value\":true}");
    try testing.expectEqual(@as(?u64, null), lastMark(core));
    var buf: [1024]u8 = undefined;
    try receiveFmt(core,
        \\{{"type":"response","id":"{d}","payload":{{"attach_all":{{"sessions":[
        \\{{"session_id":"session:a","label":"a"}},{{"session_id":"session:b","label":"b"}}]}},
        \\"attached_sessions":[{{"session":{{"session_id":"session:a","label":"a"}},"view":{s}}}],"data_tickets":[]}}}}
    , .{ id, try sizeView(&buf, 2, me) });
    // The link is ready, and the mark goes out.
    const mark = lastMark(core).?;
    // The request the server sent while Velo was away, read now. Its caller still waits.
    try openRead(core, "30", "https://example.com/asked-while-away", from_pane);
    try expectReply(core, "30", "refused");
    try expectQueued(core, reply_method, "not on the phone's screen when the request came");
    try answer(core, mark, "{}");
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    try refusalEnded(core);
    try answerMark(core);
    try openRequested(core, "31", "https://example.com/now", from_pane);
    try testing.expectEqualStrings("{\"call\":\"31\",\"url\":\"https://example.com/now\"}", UrlTaker.last().?);
}

test "Core: a request the server made before it read the mark is refused when it is read after the mark's answer (#559)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    try onScreen(core, false);
    core.command("{\"op\":\"setting\",\"key\":\"onScreen\",\"value\":true}");
    // The answer counts twelve events, and comes before the twelfth: the request.
    try answerAt(core, lastMark(core).?, 12);
    try openReadAt(core, 12, "1", "https://example.com/made-before");
    try expectReply(core, "1", "refused");
    try expectQueued(core, reply_method, "not on the phone's screen when the request came");
    try performEndedAt(core, 13, "client:me", "client:cli", url_open.action, "refused");
    try answerAt(core, lastMark(core).?, 13);
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    // A request the server made after it read the mark.
    try openReadAt(core, 14, "2", "https://example.com/made-after");
    try answerAt(core, lastMark(core).?, 14);
    try testing.expectEqualStrings("{\"call\":\"2\",\"url\":\"https://example.com/made-after\"}", UrlTaker.last().?);
}

test "Core: a kept request waits for the events the server made before it answered the mark (#559)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    // The mark's answer counts seven events, and the core has read five: the answer came
    // before two events the server made earlier. The seventh says the caller's wait ran out.
    try openReadAt(core, 5, "1", "https://example.com/stalled");
    try answerAt(core, lastMark(core).?, 7);
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    try testing.expectEqual(@as(usize, 0), queued(core, reply_method));
    try performEndedAt(core, 6, "client:other", "client:cli", url_open.action, "timeout");
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    try performEndedAt(core, 7, "client:me", "client:cli", url_open.action, "timeout");
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    try expectReply(core, "1", "refused");
    try expectQueued(core, reply_method, "after its caller stopped waiting");

    // None of the events on their way ends the request: the app gets it when the last is read.
    try openReadAt(core, 8, "2", "https://example.com/waited");
    try answerAt(core, lastMark(core).?, 10);
    try performEndedAt(core, 9, "client:other", "client:cli", url_open.action, "timeout");
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    try performEndedAt(core, 10, "client:me", "client:else", url_open.action, "performed");
    try testing.expectEqualStrings("{\"call\":\"2\",\"url\":\"https://example.com/waited\"}", UrlTaker.last().?);
    try testing.expectEqual(@as(usize, 1), UrlTaker.handed.items.len);
}

test "Core: a mark that could not be sent keeps a late request from opening (#559)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    try onScreen(core, false);
    // Velo comes forward, and the core could not send its mark (out of memory).
    {
        core.lock.lock();
        defer core.lock.unlock();
        core.url_gate.unsent(core.url_gate.screen(true, true).?);
    }
    try testing.expectEqual(@as(?u64, null), lastMark(core));
    // What waited on the way while Velo was away is refused, and the core sends the mark now.
    try openRead(core, "19", "https://example.com/late", from_pane);
    try expectReply(core, "19", "refused");
    try expectQueued(core, reply_method, "not on the phone's screen when the request came");
    const mark = lastMark(core).?;
    try openRead(core, "20", "https://example.com/late-too", from_pane);
    try expectReply(core, "20", "refused");
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);

    try answer(core, mark, "{}");
    try answerMark(core);
    try openRequested(core, "21", "https://example.com/now", from_pane);
    try testing.expectEqualStrings("{\"call\":\"21\",\"url\":\"https://example.com/now\"}", UrlTaker.last().?);
}

test "Core: an error answers a mark, and another action's end leaves the kept request (#559)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    // A server without `server.whoami` answers the mark with an error: its place is what counts.
    try openRead(core, "1", "https://example.com/1", from_pane);
    try performEndedAt(core, 10, "client:me", "client:cli", "client.other", "timeout");
    try testing.expectEqual(@as(usize, 0), queued(core, reply_method));
    try answerError(core, lastMark(core).?, "not_found");
    try testing.expectEqualStrings("{\"call\":\"1\",\"url\":\"https://example.com/1\"}", UrlTaker.last().?);

    // And the mark of Velo coming to the screen.
    core.command("{\"op\":\"urlOpened\",\"call\":\"1\",\"outcome\":\"opened\"}");
    quietPassed(core);
    core.command("{\"op\":\"setting\",\"key\":\"onScreen\",\"value\":false}");
    core.command("{\"op\":\"setting\",\"key\":\"onScreen\",\"value\":true}");
    try answerError(core, lastMark(core).?, "not_found");
    try openRead(core, "2", "https://example.com/2", from_pane);
    try answerError(core, lastMark(core).?, "not_found");
    try testing.expectEqualStrings("{\"call\":\"2\",\"url\":\"https://example.com/2\"}", UrlTaker.last().?);
}

test "Core: a dropped link ends the marks and the request the core keeps (#559)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    // The link drops while the core waits for the mark of Velo coming to the screen, and for
    // the end of a request it refused.
    try onScreen(core, false);
    core.command("{\"op\":\"setting\",\"key\":\"onScreen\",\"value\":true}");
    try openRead(core, "1", "https://example.com/late", from_pane);
    try expectReply(core, "1", "refused");
    try reconnect(core, me);
    try testing.expectEqual(@as(?u64, null), lastMark(core));
    // The new link was made with Velo on the screen: its first request opens.
    try openRequested(core, "2", "https://example.com/2", from_pane);
    try testing.expectEqualStrings("{\"call\":\"2\",\"url\":\"https://example.com/2\"}", UrlTaker.last().?);

    // It drops while the core keeps a request: nothing is kept over it.
    core.command("{\"op\":\"urlOpened\",\"call\":\"2\",\"outcome\":\"opened\"}");
    quietPassed(core);
    try openRead(core, "3", "https://example.com/3", from_pane);
    try reconnect(core, me);
    {
        core.lock.lock();
        defer core.lock.unlock();
        try testing.expect(core.url_kept == null);
        try testing.expect(core.url_gate.checking == null);
        try testing.expectEqual(@as(i64, 0), core.event_seq);
    }
    try testing.expectEqual(@as(usize, 1), UrlTaker.handed.items.len);
}

test "Core: a request whose caller stopped waiting before the phone read it opens nothing (#559)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    // Velo is on screen and the network stalls. The request and the word that it timed out
    // are read together, later.
    try openRead(core, "1", "https://example.com/stalled", from_pane);
    // Nothing reaches the app until the server answers the mark sent after the request.
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    try testing.expectEqual(@as(usize, 0), queued(core, reply_method));
    const mark = (try pendingId(core, .url_mark)).?;
    try performEnded(core, "client:me", "client:cli", "timeout");
    try answer(core, mark, "{}");
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    // Answered in case the caller waits after all; the server drops an answer to a call that is over.
    try expectReply(core, "1", "refused");
    try expectQueued(core, reply_method, "after its caller stopped waiting");
    try testing.expect(paceMark(core) == null);

    // The same for a localhost link: no question is raised.
    try openRead(core, "2", "http://localhost:5173/", from_pane);
    try performEnded(core, "client:me", "client:cli", "timeout");
    try answerMark(core);
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);

    // Another client's request ended, or one of this client from another requester: not this one.
    try openRead(core, "3", "https://example.com/3", from_pane);
    try performEnded(core, "client:other", "client:cli", "timeout");
    try performEnded(core, "client:me", "client:else", "performed");
    try answerMark(core);
    try testing.expectEqualStrings("{\"call\":\"3\",\"url\":\"https://example.com/3\"}", UrlTaker.last().?);
    core.command("{\"op\":\"urlOpened\",\"call\":\"3\",\"outcome\":\"opened\"}");
    try expectReply(core, "3", null);
    // The server's word that the request the app answered ended changes nothing.
    try performEnded(core, "client:me", "client:cli", "performed");
    try testing.expectEqual(@as(usize, 3), queued(core, reply_method));
}

test "Core: a newer request says the one the core keeps is over (#559)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    // The server sends one request at a time: the second comes only after the first ended.
    try openRead(core, "1", "https://example.com/1", from_pane);
    const first = lastMark(core).?;
    try openRead(core, "2", "https://example.com/2", from_pane);
    // The first mark's answer hands nothing on, and the second request waits for its own.
    try answer(core, first, "{}");
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    try answerMark(core);
    try testing.expectEqual(@as(usize, 1), UrlTaker.handed.items.len);
    try testing.expectEqualStrings("{\"call\":\"2\",\"url\":\"https://example.com/2\"}", UrlTaker.last().?);
    // The first is answered all the same: the server drops an answer to a call that ended.
    try testing.expectEqual(@as(usize, 1), queued(core, reply_method));
    try expectReply(core, "1", "refused");
    try expectQueued(core, reply_method, "after its caller stopped waiting");

    // A request the core answers itself ends the kept one as well.
    quietPassed(core);
    core.command("{\"op\":\"urlOpened\",\"call\":\"2\",\"outcome\":\"opened\"}");
    quietPassed(core);
    try openRead(core, "3", "https://example.com/3", from_pane);
    try openRead(core, "4", "javascript:alert(1)", from_pane);
    try answerMark(core);
    try testing.expectEqual(@as(usize, 1), UrlTaker.handed.items.len);
}

test "Core: a request read before the link dropped is not handed on after it is back (#559)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    try openRead(core, "1", "https://example.com/1", from_pane);
    const mark = (try pendingId(core, .url_mark)).?;
    // The link drops before the mark's answer: the server answered the caller itself.
    try reconnect(core, me);
    try testing.expect((try pendingId(core, .url_mark)) == null);
    // An answer with the old mark's id, as a later request of the new link may get, hands nothing on.
    try answer(core, mark, "{}");
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    try testing.expectEqual(@as(usize, 0), queued(core, reply_method));

    // The new link carries nothing from before: Velo stayed on screen, and the next request opens.
    try openRequested(core, "2", "https://example.com/2", from_pane);
    try testing.expectEqualStrings("{\"call\":\"2\",\"url\":\"https://example.com/2\"}", UrlTaker.last().?);

    // The link drops while Velo is away and comes back while it is away: still refused.
    try onScreen(core, false);
    try reconnect(core, me);
    quietPassed(core);
    try openRequested(core, "3", "https://example.com/3", from_pane);
    try expectReply(core, "3", "refused");
    try testing.expectEqual(@as(usize, 1), UrlTaker.handed.items.len);
}

test "Core: Velo leaving the screen before the mark's answer refuses the kept request (#559)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withUrlTaker(&recorder, true);
    defer core.destroy();
    defer UrlTaker.reset();

    try openRead(core, "1", "https://example.com/1", from_pane);
    core.command("{\"op\":\"setting\",\"key\":\"onScreen\",\"value\":false}");
    try answerMark(core);
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
    try expectReply(core, "1", "refused");
    try expectQueued(core, reply_method, "not on the phone's screen when the request came");
}

test "Core: a host that never said Velo is on screen opens nothing (#559)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    UrlTaker.reset();
    defer UrlTaker.reset();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    core.host.onUrlOpen = UrlTaker.take;
    core.command("{\"op\":\"setting\",\"key\":\"remoteControl\",\"value\":true}");
    try openRequested(core, "1", "https://example.com/", from_pane);
    try expectReply(core, "1", "refused");
    try testing.expectEqual(@as(usize, 0), UrlTaker.handed.items.len);
}

// ------------------------------------------------------------ ports a pane's programs listen on (#633)

const ports_method = protocol.methods.terminalPorts;

/// The server refuses the request `id` with `code`, its `message` and its HTTP-like `status`.
fn refusePorts(core: *Core, id: u64, code: []const u8, message: []const u8, status: i64) !void {
    try receiveFmt(core, "{{\"type\":\"response\",\"id\":\"{d}\",\"error\":{{\"code\":\"{s}\",\"message\":\"{s}\",\"status\":{d}}}}}", .{ id, code, message, status });
}

/// Asks the ports of the pane `term_block` on a thread of its own, as the app does (`VeloCore.panePorts`).
const PortsWorker = struct {
    answer: ?[]u8 = null,
    err: ?anyerror = null,

    fn ask(w: *PortsWorker, core: *Core) void {
        w.answer = core.panePorts(testing.allocator, term_block) catch |err| blk: {
            w.err = err;
            break :blk null;
        };
    }

    fn deinit(w: *PortsWorker) void {
        if (w.answer) |a| testing.allocator.free(a);
    }
};

test "Core: the ports a pane's programs listen on are asked for its session and block alone, and each comes with its program" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();

    var worker: PortsWorker = .{};
    defer worker.deinit();
    {
        const t = try std.Thread.spawn(.{}, PortsWorker.ask, .{ &worker, core });
        defer t.join();
        const id = try waitAsk(core, ports_method);
        // The pane's session and block, and no other field.
        try expectRequest(core, ports_method, "{\"session_id\":\"session:a\",\"block_id\":\"block:t\"}");
        // What a server answered on 2026-12-06 for two python servers of one pane, with fields Velo does not read.
        try answer(core, id,
            \\{"status":"ok","server":"rex","ports":[
            \\{"port":18765,"address":"127.0.0.1","protocol":"tcp","first_seen_at":"2026-12-06T02:21:15Z","pid":690984,"inode":1},
            \\{"port":18766,"address":"0.0.0.0","protocol":"tcp","first_seen_at":"2026-12-06T02:21:15Z","pid":690985}],
            \\"processes":[
            \\{"pid":690984,"user_id":1001,"user":"feel_so_good","name":"python3.14","path":"/usr/bin/python3.14","invoked_path":"/usr/bin/python3","argv0":"python3","cwd":"/home/feel_so_good"},
            \\{"pid":690985,"user_id":1001,"name":"python3.14","path":"/usr/bin/python3.14","argv0":"python3","cwd":"/home/feel_so_good","environ":null}]}
        );
    }
    try testing.expectEqual(@as(?anyerror, null), worker.err);
    // The program is named as the server says to label a port: with no `script`, `argv0` before `name`.
    try testing.expectEqualStrings(
        "{\"status\":\"ok\",\"ports\":[{\"port\":18765,\"address\":\"127.0.0.1\",\"target\":\"127.0.0.1\",\"process\":\"python3\"},{\"port\":18766,\"address\":\"0.0.0.0\",\"target\":\"127.0.0.1\",\"process\":\"python3\"}],\"total\":2}",
        worker.answer.?,
    );
    try testing.expect((try pendingId(core, .ask)) == null);
}

test "Core: a ports answer is read defensively: a port without its program still lists, one endpoint once, and only what a tunnel can relay" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();

    // A complete inventory: a program on a wildcard and on the loopback of one port (a Vite server on `node`), a UDP port, a
    // port with no pid, one whose process the server could not describe, one bound to an address no forward reaches,
    // and entries that name no port Velo can forward.
    var complete: PortsWorker = .{};
    defer complete.deinit();
    {
        const t = try std.Thread.spawn(.{}, PortsWorker.ask, .{ &complete, core });
        defer t.join();
        try answer(core, try waitAsk(core, ports_method),
            \\{"status":"ok","ports":[
            \\{"port":8000,"address":"0.0.0.0","protocol":"tcp","pid":7},
            \\{"port":8000,"address":"127.0.0.1","protocol":"tcp","pid":7},
            \\{"port":5353,"address":"0.0.0.0","protocol":"udp","pid":9},
            \\{"port":9000,"address":"::1","protocol":"tcp"},
            \\{"port":9100,"address":"127.0.0.1","protocol":"tcp","pid":8},
            \\{"port":9101,"address":"192.168.1.5","protocol":"tcp","pid":8},
            \\{"port":0,"protocol":"tcp"},{"port":65536,"protocol":"tcp"},{"address":"127.0.0.1","protocol":"tcp"},
            \\{"port":80,"protocol":"sctp"},{"port":443}],
            \\"processes":[{"pid":7,"name":"node","path":"/opt/homebrew/Cellar/node/25.1.0/bin/node","argv0":"node",
            \\"script":"/Users/m/app/node_modules/.bin/vite","cwd":"/Users/m/app"}]}
        );
    }
    try testing.expectEqual(@as(?anyerror, null), complete.err);
    // `script` names the program before `argv0` and `name` do, by the last part of its path. A wildcard bind reaches
    // its family's loopback, one endpoint is listed once, and a bind no supported target reaches is left out.
    try testing.expectEqualStrings(
        "{\"status\":\"ok\",\"ports\":[{\"port\":8000,\"address\":\"0.0.0.0\",\"target\":\"127.0.0.1\",\"process\":\"vite\"},{\"port\":9000,\"address\":\"::1\",\"target\":\"::1\",\"process\":\"\"},{\"port\":9100,\"address\":\"127.0.0.1\",\"target\":\"127.0.0.1\",\"process\":\"\"}],\"total\":3}",
        complete.answer.?,
    );

    // A partial inventory may omit a competing loopback bind for this wildcard.
    const partial = try std.json.parseFromSlice(std.json.Value, testing.allocator,
        \\{"status":"partial","ports":[{"port":8765,"protocol":"tcp","address":"0.0.0.0","pid":1}],"processes":[{"pid":1,"name":"python3"}]}
    , .{});
    defer partial.deinit();
    const withheld = protocol.portsAnswer(testing.allocator, partial.value);
    try testing.expectEqualStrings("partial", withheld.status);
    try testing.expectEqual(@as(usize, 0), withheld.ports.len);

    // A reply that did not fit in one message may miss a port, as a partial look may. No process was named.
    var cut: PortsWorker = .{};
    defer cut.deinit();
    {
        const t = try std.Thread.spawn(.{}, PortsWorker.ask, .{ &cut, core });
        defer t.join();
        try answer(core, try waitAsk(core, ports_method),
            \\{"status":"ok","truncated":true,"id":5,"ports":[{"port":8080,"address":"127.0.0.1","protocol":"tcp","pid":1}]}
        );
    }
    try testing.expectEqualStrings("{\"status\":\"partial\",\"ports\":[],\"total\":0}", cut.answer.?);

    // A server that cannot list ports for the terminal says so.
    var unsupported: PortsWorker = .{};
    defer unsupported.deinit();
    {
        const t = try std.Thread.spawn(.{}, PortsWorker.ask, .{ &unsupported, core });
        defer t.join();
        try answer(core, try waitAsk(core, ports_method), "{\"status\":\"unsupported\",\"ports\":[{\"port\":8000,\"protocol\":\"tcp\",\"address\":\"::1\"}],\"processes\":[]}");
    }
    try testing.expectEqualStrings("{\"status\":\"unsupported\",\"ports\":[],\"total\":0}", unsupported.answer.?);

    // A word Velo does not know is read as a partial look, as the server's notes say to.
    var tomorrow: PortsWorker = .{};
    defer tomorrow.deinit();
    {
        const t = try std.Thread.spawn(.{}, PortsWorker.ask, .{ &tomorrow, core });
        defer t.join();
        try answer(core, try waitAsk(core, ports_method), "{\"status\":\"tomorrow\",\"ports\":[{\"port\":22,\"address\":\"::1\",\"protocol\":\"tcp\"}]}");
    }
    try testing.expectEqualStrings("{\"status\":\"partial\",\"ports\":[],\"total\":0}", tomorrow.answer.?);
    try testing.expect((try pendingId(core, .ask)) == null);
}

test "Core: a ports answer that refuses says whether the pane is gone or the server is too old, and a lost link is no list" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();

    // A pane the server is asked about but no longer has.
    var gone: PortsWorker = .{};
    defer gone.deinit();
    {
        const t = try std.Thread.spawn(.{}, PortsWorker.ask, .{ &gone, core });
        defer t.join();
        try refusePorts(core, try waitAsk(core, ports_method), "not_found", "block not found: block:t", 404);
    }
    try testing.expectEqual(@as(?anyerror, null), gone.err);
    try testing.expectEqualStrings("{\"status\":\"error\",\"code\":\"not_found\",\"message\":\"block not found: block:t\"}", gone.answer.?);

    // A connection below the method's revision (15): the server names what it needs.
    var old: PortsWorker = .{};
    defer old.deinit();
    {
        const t = try std.Thread.spawn(.{}, PortsWorker.ask, .{ &old, core });
        defer t.join();
        try refusePorts(core, try waitAsk(core, ports_method), "revision_too_low", "needs API revision 15", 400);
    }
    try testing.expectEqualStrings("{\"status\":\"error\",\"code\":\"revision_too_low\",\"message\":\"needs API revision 15\"}", old.answer.?);

    // A pane this remote does not show is not asked for: nothing is sent.
    try testing.expectError(error.UnknownBlock, core.panePorts(testing.allocator, "block:elsewhere"));
    try testing.expectEqual(@as(usize, 2), queued(core, ports_method));

    // The link drops under the question: no list is made up, and nothing waits for an answer.
    var lost: PortsWorker = .{};
    defer lost.deinit();
    {
        const t = try std.Thread.spawn(.{}, PortsWorker.ask, .{ &lost, core });
        defer t.join();
        _ = try waitAsk(core, ports_method);
        core.lock.lock();
        core.linkEnded();
        core.lock.unlock();
    }
    try testing.expectEqual(@as(?anyerror, error.NotConnected), lost.err);
    try testing.expect(lost.answer == null);
    try testing.expect((try pendingId(core, .ask)) == null);
}

test "Core: a ports answer keeps one port number on two addresses as two endpoints, each to its own bind, and maps a wildcard to its family's loopback" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();

    var worker: PortsWorker = .{};
    defer worker.deinit();
    {
        const t = try std.Thread.spawn(.{}, PortsWorker.ask, .{ &worker, core });
        defer t.join();
        // Two programs share 8080, one on each loopback of the remote: a forward of `localhost:8080` may reach the other.
        try answer(core, try waitAsk(core, ports_method),
            \\{"status":"ok","ports":[
            \\{"port":8080,"address":"127.0.0.1","protocol":"tcp","pid":1},
            \\{"port":8080,"address":"::1","protocol":"tcp","pid":2},
            \\{"port":8081,"address":"::","protocol":"tcp","pid":3},
            \\{"port":8082,"address":"127.0.0.2","protocol":"tcp","pid":4},
            \\{"port":8083,"address":"192.168.1.5","protocol":"tcp","pid":5},
            \\{"port":8083,"address":"fe80::1%1","protocol":"tcp","pid":5},
            \\{"port":99,"address":"127.999.0.1","protocol":"tcp"},
            \\{"port":8084,"address":"0.0.0.0","protocol":"tcp","pid":6},
            \\{"port":8084,"address":"127.0.0.1","protocol":"tcp","pid":7}],
            \\"processes":[{"pid":1,"name":"node"},{"pid":2,"name":"redis-server"},{"pid":3,"name":"postgres"},
            \\{"pid":4,"name":"caddy"},{"pid":5,"name":"other"},{"pid":6,"name":"first"},{"pid":7,"name":"second"}]}
        );
    }
    try testing.expectEqual(@as(?anyerror, null), worker.err);
    try testing.expectEqualStrings(
        "{\"status\":\"ok\",\"ports\":[" ++
            "{\"port\":8080,\"address\":\"127.0.0.1\",\"target\":\"127.0.0.1\",\"process\":\"node\"}," ++
            "{\"port\":8080,\"address\":\"::1\",\"target\":\"::1\",\"process\":\"redis-server\"}," ++
            "{\"port\":8081,\"address\":\"::\",\"target\":\"::1\",\"process\":\"postgres\"}," ++
            "{\"port\":8082,\"address\":\"127.0.0.2\",\"target\":\"127.0.0.2\",\"process\":\"caddy\"}],\"total\":4}",
        worker.answer.?,
    );
}

test "Core: a ports answer hands the app at most eight endpoints and counts the rest" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();

    // Thirty endpoints of one program.
    var reply: std.ArrayList(u8) = .empty;
    defer reply.deinit(testing.allocator);
    try reply.appendSlice(testing.allocator, "{\"status\":\"ok\",\"ports\":[");
    for (0..30) |i| {
        if (i > 0) try reply.append(testing.allocator, ',');
        const entry = try std.fmt.allocPrint(testing.allocator, "{{\"port\":{d},\"address\":\"127.0.0.1\",\"protocol\":\"tcp\",\"pid\":1}}", .{31000 + i});
        defer testing.allocator.free(entry);
        try reply.appendSlice(testing.allocator, entry);
    }
    try reply.appendSlice(testing.allocator, "],\"processes\":[{\"pid\":1,\"name\":\"many\"}]}");

    var worker: PortsWorker = .{};
    defer worker.deinit();
    {
        const t = try std.Thread.spawn(.{}, PortsWorker.ask, .{ &worker, core });
        defer t.join();
        try answer(core, try waitAsk(core, ports_method), reply.items);
    }
    try testing.expectEqual(@as(?anyerror, null), worker.err);
    const got = worker.answer.?;
    // The first eight, in the server's order, and the count of all of them.
    try testing.expect(std.mem.startsWith(u8, got, "{\"status\":\"ok\",\"ports\":[{\"port\":31000,\"address\":\"127.0.0.1\",\"target\":\"127.0.0.1\",\"process\":\"many\"}"));
    try testing.expect(std.mem.endsWith(u8, got, "{\"port\":31007,\"address\":\"127.0.0.1\",\"target\":\"127.0.0.1\",\"process\":\"many\"}],\"total\":30}"));
    try testing.expect(std.mem.indexOf(u8, got, "31008") == null);
    try testing.expectEqual(@as(usize, 8), std.mem.count(u8, got, "\"port\":"));
}

test "ports inventory over the scan limit does not offer an unchecked prefix" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    var text: std.ArrayList(u8) = .empty;
    try text.appendSlice(a, "{\"status\":\"ok\",\"ports\":[{\"port\":8765,\"protocol\":\"tcp\",\"address\":\"127.0.0.1\"}");
    for (0..4096) |_| try text.appendSlice(a, ",null");
    try text.appendSlice(a, "]}");
    const payload = try std.json.parseFromSliceLeaky(std.json.Value, a, text.items, .{});
    const result = protocol.portsAnswer(a, payload);
    try testing.expectEqualStrings("partial", result.status);
    try testing.expectEqual(@as(usize, 0), result.ports.len);
}

test "ports: an occupied phone port opens and stops the forward at its returned port" {
    var occupied = try core_mod.listenLoopback(0);
    defer occupied.deinit(testing.io);
    const port = occupied.socket.address.getPort();
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    var worker: ForwardWorker = .{ .port = port };
    defer worker.deinit();
    {
        const thread = try std.Thread.spawn(.{}, ForwardWorker.open, .{ &worker, core });
        defer thread.join();
        try answer(core, try waitAsk(core, "session.new_block"), "{\"block_id\":\"block:fwd\"}");
    }
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const result = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(), worker.answer.?, .{});
    const local: u16 = @intCast(model.int(model.get(result, "port")).?);
    try testing.expect(local != port and local != 0);
    const list = try lastForwards(&recorder, arena.allocator());
    try testing.expectEqual(@as(?i64, local), model.int(model.get(list[0], "localPort")));
    try testing.expectError(error.UnknownBlock, core.forwardOpen(testing.allocator, "block:missing", "localhost", port));
    try expectRefusedStream(core, &recorder, local);
    try core.forwardClose(model.str(model.get(list[0], "block")).?);
    try testing.expectEqual(@as(usize, 0), (try lastForwards(&recorder, arena.allocator())).len);
}

// ------------------------------------------------------- undo a close on the server (#631)
//
// A close a person made goes out with `undoable: true`: the server keeps what it closed
// running, out of every view, for `client.undo_close`, on the same control connection. The
// core keeps the last such close alone, and the state says whether an undo can be asked for
// (`undoCloseAvailable`). The closes Velo makes itself are final and keep nothing. The event
// and answer shapes are the ones measured on 1.0.1 and 1.0.2-preview.1 at hello 22.

const undo_method = protocol.methods.clientUndoClose;

fn undoWelcome(core: *Core, comptime revision: u8) void {
    core.receive(std.fmt.comptimePrint("{{\"type\":\"welcome\",\"protocol\":\"rex.control.v1\",\"client\":{{\"id\":\"client:me\"}},\"api_revision\":{d}}}", .{revision}));
}

/// A core that shows `session:a` and follows `session:b` and `session:c`, each with one tab
/// of one pane.
fn threeShown(recorder: *Recorder, a: std.mem.Allocator) !*Core {
    const core = try bootstrappedList(recorder, a, &.{ "a", "b", "c" });
    errdefer core.destroy();
    undoWelcome(core, 37);
    const own = try tabsView(a, "session:a", 1, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{"block:a1"}, .focused = "block:a1" }}, false);
    try answerAttach(core, own);
    // A session that is not shown is followed: its view is read once its attach is answered.
    inline for (.{ "b", "c" }) |name| {
        const session = "session:" ++ name;
        const tab = "window:" ++ name ++ "1";
        const block = "block:" ++ name ++ "1";
        const view = try tabsView(a, session, 1, tab, &.{.{ .window = tab, .blocks = &.{block}, .focused = block }}, false);
        try answerAttach(core, view);
        try answer(core, try requestId(core, view_method, "\"session_id\":\"" ++ session ++ "\""), view);
    }
    return core;
}

/// Whether the state published last says an undo can be asked for (#631).
fn undoOffered(recorder: *Recorder, a: std.mem.Allocator) !bool {
    return model.boolean(try recorder.lastValue(a, "undoCloseAvailable")) orelse error.NoFlag;
}

/// What the core keeps for an undo (#631), copied into `a`; null when nothing is kept.
fn keptClose(core: *Core, a: std.mem.Allocator) !?struct { session: []const u8, blocks: [][]const u8, destroyed: bool, shown: bool, asked: bool } {
    core.lock.lock();
    defer core.lock.unlock();
    const kept = core.kept_close orelse return null;
    const blocks = try a.alloc([]const u8, kept.blocks.items.len);
    for (blocks, kept.blocks.items) |*out, id| out.* = try a.dupe(u8, id);
    return .{ .session = try a.dupe(u8, kept.session), .blocks = blocks, .destroyed = kept.destroyed, .shown = kept.shown, .asked = kept.undo_request != 0 };
}

/// The core keeps a close of `session` that follows `blocks` and destroyed no session, and
/// was not undone yet; with a null `session`, nothing is kept.
fn expectKept(core: *Core, a: std.mem.Allocator, session: ?[]const u8, blocks: []const []const u8) !void {
    const kept = try keptClose(core, a);
    if (session == null) return try testing.expect(kept == null);
    try testing.expect(kept != null);
    try testing.expectEqualStrings(session.?, kept.?.session);
    try testing.expect(!kept.?.destroyed and !kept.?.asked);
    try testing.expectEqual(blocks.len, kept.?.blocks.len);
    for (blocks, kept.?.blocks) |want, got| try testing.expectEqualStrings(want, got);
}

test "undo close (#631): each close a person makes carries undoable, and the last one is what an undo asks for" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    undoWelcome(core, 31);
    defer core.destroy();
    try testing.expectEqual(false, try undoOffered(&recorder, a));
    try expectKept(core, a, null, &.{});

    // A tab of a session that is not shown: kept with each block the followed view draws in it.
    try confirmedClose(core, "{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b2\"}");
    try expectRequest(core, "session.close_window",
        \\{"session_id":"session:b","window_id":"window:b2","undoable":true}
    );
    try testing.expectEqual(true, try undoOffered(&recorder, a));
    try expectKept(core, a, "session:b", &.{ "block:b2", "block:b3" });
    // Another tab takes its place: one undo at a time.
    try confirmedClose(core, "{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}");
    try expectRequest(core, "session.close_window",
        \\{"session_id":"session:b","window_id":"window:b1","undoable":true}
    );
    try expectKept(core, a, "session:b", &.{"block:b1"});

    // A session: kept alone, as the server names no block for what it holds of one.
    try confirmedClose(core, "{\"op\":\"closeSession\",\"session\":\"session:b\"}");
    try expectRequest(core, "session.destroy",
        \\{"session_id":"session:b","undoable":true}
    );
    try testing.expectEqual(true, try undoOffered(&recorder, a));
    {
        const kept = (try keptClose(core, a)).?;
        try testing.expectEqualStrings("session:b", kept.session);
        try testing.expect(kept.destroyed and !kept.shown and !kept.asked);
        try testing.expectEqual(@as(usize, 0), kept.blocks.len);
    }

    // The last pane of a tab of the shown session, and a pane of it.
    try confirmedClose(core, "{\"op\":\"closeLastPane\",\"session\":\"session:a\",\"window\":\"window:a1\",\"block\":\"block:a1\"}");
    try expectRequest(core, protocol.methods.closeBlock,
        \\{"session_id":"session:a","block_id":"block:a1","keep_last":false,"undoable":true}
    );
    try expectKept(core, a, "session:a", &.{"block:a1"});
    try confirmedClose(core, "{\"op\":\"close\",\"block\":\"block:a1\"}");
    try expectRequest(core, protocol.methods.closeBlock,
        \\{"session_id":"session:a","block_id":"block:a1","keep_last":true,"undoable":true}
    );
    try expectKept(core, a, "session:a", &.{"block:a1"});
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "undo close (#631): the undo goes out once on the same connection, and the answer ends it" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    undoWelcome(core, 20);
    defer core.destroy();
    try confirmedClose(core, "{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b2\"}");
    try undoPublished(core, &recorder, a);
    try expectRequest(core, undo_method, "{}");
    // Asked for: offered no more, whatever the answer.
    try testing.expectEqual(false, try undoOffered(&recorder, a));
    try testing.expect((try keptClose(core, a)).?.asked);
    try undoPublished(core, &recorder, a);
    try testing.expectEqual(@as(usize, 1), queued(core, undo_method));

    // Measured on 1.0.1: the answer names what came back, with the ids the close took.
    try answer(core, try requestId(core, undo_method, "\"id\""),
        \\{"session_id":"session:b","window_id":"window:b2","block_id":"block:b3"}
    );
    try expectKept(core, a, null, &.{});
    try testing.expectEqual(false, try undoOffered(&recorder, a));
    // Nothing kept: nothing is sent, and nothing is said.
    try undoPublished(core, &recorder, a);
    try testing.expectEqual(@as(usize, 1), queued(core, undo_method));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "undo close (#631): not_found changes nothing and says nothing, and a close the server refuses keeps nothing" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    undoWelcome(core, 31);
    defer core.destroy();
    // Measured on 1.0.1: with nothing to undo the call fails with `not_found`, 404.
    try confirmedClose(core, "{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}");
    try undoPublished(core, &recorder, a);
    try answerError(core, try requestId(core, undo_method, "\"id\""), "not_found");
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectKept(core, a, null, &.{});
    try testing.expectEqual(false, try undoOffered(&recorder, a));

    // Any other failure of the undo is the user's to know.
    try confirmedClose(core, "{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}");
    try undoPublished(core, &recorder, a);
    try answerError(core, try requestId(core, undo_method, "\"id\""), "internal");
    try testing.expectEqual(@as(usize, 1), recorder.errors.items.len);
    try testing.expectEqualStrings("internal", recorder.errors.items[0]);
    try expectKept(core, a, null, &.{});

    // A close the server did not make closed nothing: there is nothing to bring back.
    core.command("{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}");
    try testing.expectEqual(false, try undoOffered(&recorder, a));
    try answerError(core, try requestId(core, "session.close_window", "\"window_id\":\"window:b1\""), "conflict");
    try expectKept(core, a, null, &.{});
    try testing.expectEqual(@as(usize, 2), recorder.errors.items.len);
}

test "undo close (#631): the block_closed of each kept block ends the undo with the last, and its session's end ends it" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    undoWelcome(core, 31);
    defer core.destroy();
    try confirmedClose(core, "{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b2\"}");
    // A block the server does not hold for the undo, and a kept one of another session: neither says the hold ended.
    try sessionEvent(core, "session:b", "block_closed", "{\"block_id\":\"block:b1\"}");
    try sessionEvent(core, "session:a", "block_closed", "{\"block_id\":\"block:b2\"}");
    try testing.expectEqual(true, try undoOffered(&recorder, a));
    try expectKept(core, a, "session:b", &.{ "block:b2", "block:b3" });
    // Measured on 1.0.1 at hello 22: `{block_id}` alone, 60 s after the close.
    try sessionEvent(core, "session:b", "block_closed", "{\"block_id\":\"block:b2\"}");
    try testing.expectEqual(true, try undoOffered(&recorder, a));
    try expectKept(core, a, "session:b", &.{"block:b3"});
    try sessionEvent(core, "session:b", "block_closed", "{\"block_id\":\"block:b3\"}");
    try testing.expectEqual(false, try undoOffered(&recorder, a));
    try expectKept(core, a, null, &.{});

    // Another session going ends nothing of a kept pane; its own session going does.
    try confirmedClose(core, "{\"op\":\"close\",\"block\":\"block:a1\"}");
    core.receive("{\"type\":\"event\",\"seq\":5,\"payload\":{\"type\":\"session_destroyed\",\"payload\":{\"session_id\":\"session:b\"}}}");
    try testing.expectEqual(true, try undoOffered(&recorder, a));
    core.receive("{\"type\":\"event\",\"seq\":6,\"payload\":{\"type\":\"session_destroyed\",\"payload\":{\"session_id\":\"session:a\"}}}");
    try testing.expectEqual(false, try undoOffered(&recorder, a));
    try expectKept(core, a, null, &.{});
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "undo close (#631): the destroyed session shown comes back attached to no client: the undo asks for the list, which attaches it and shows it again" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    undoWelcome(core, 31);
    defer core.destroy();
    const own = try tabsView(a, "session:a", 1, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{"block:a1"}, .focused = "block:a1" }}, false);
    try confirmedClose(core, "{\"op\":\"closeSession\",\"session\":\"session:a\"}");
    try testing.expect((try keptClose(core, a)).?.shown);
    // Destroyed to every client all the same: the next session is shown. Its event is not the end of the hold.
    core.receive("{\"type\":\"event\",\"seq\":5,\"payload\":{\"type\":\"session_destroyed\",\"payload\":{\"session_id\":\"session:a\"}}}");
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try testing.expectEqual(true, try undoOffered(&recorder, a));
    try answer(core, try requestId(core, "session.list", "\"id\""), "{\"sessions\":[{\"session_id\":\"session:b\",\"label\":\"b\"}]}");
    // No session is left to follow: the one other is the session shown now.
    try testing.expectEqual(@as(usize, 0), counts(core).follows);

    try undoPublished(core, &recorder, a);
    try answer(core, try requestId(core, undo_method, "\"id\""), "{\"session_id\":\"session:a\",\"window_id\":\"window:a1\",\"block_id\":\"block:a1\"}");
    // Measured: at revision 22 no event says the session is back. The list is asked for, and its answer attaches it.
    const attaches = queuedFor(core, "session.attach", "session:a");
    try answer(core, try requestId(core, "session.list", "\"id\""), "{\"sessions\":[{\"session_id\":\"session:a\",\"label\":\"a\"},{\"session_id\":\"session:b\",\"label\":\"b\"}]}");
    try testing.expectEqual(attaches + 1, queuedFor(core, "session.attach", "session:a"));
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    try answerAttach(core, own);
    try testing.expectEqualStrings("window:a1", try recorder.lastString(a, "window"));
    try testing.expectEqual(@as(usize, 1), counts(core).follows);
    try testing.expectEqual(@as(usize, 1), queued(core, undo_method));
    try expectKept(core, a, null, &.{});
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "undo close (#631): a destroyed session that was not shown comes back listed and attached, and the shown one stays" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    undoWelcome(core, 31);
    defer core.destroy();
    try confirmedClose(core, "{\"op\":\"closeSession\",\"session\":\"session:b\"}");
    try testing.expect(!(try keptClose(core, a)).?.shown);
    core.receive("{\"type\":\"event\",\"seq\":5,\"payload\":{\"type\":\"session_destroyed\",\"payload\":{\"session_id\":\"session:b\"}}}");
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    try testing.expectEqual(true, try undoOffered(&recorder, a));
    try answer(core, try requestId(core, "session.list", "\"id\""), "{\"sessions\":[{\"session_id\":\"session:a\",\"label\":\"a\"}]}");
    try testing.expectEqual(@as(usize, 0), counts(core).follows);

    try undoPublished(core, &recorder, a);
    try answer(core, try requestId(core, undo_method, "\"id\""), "{\"session_id\":\"session:b\",\"window_id\":\"window:b1\",\"block_id\":\"block:b1\"}");
    const attaches = queuedFor(core, "session.attach", "session:b");
    try answer(core, try requestId(core, "session.list", "\"id\""), "{\"sessions\":[{\"session_id\":\"session:a\",\"label\":\"a\"},{\"session_id\":\"session:b\",\"label\":\"b\"}]}");
    try testing.expectEqual(attaches + 1, queuedFor(core, "session.attach", "session:b"));
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 1), counts(core).follows);
    try expectKept(core, a, null, &.{});
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "undo close (#631): a dropped link ends what can be undone, and the next connection has nothing to undo" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    undoWelcome(core, 37);
    defer core.destroy();
    try confirmedClose(core, "{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}");
    try testing.expectEqual(true, try undoOffered(&recorder, a));
    // Measured: the history of closes is the control connection's, and a new one has none.
    try reconnect(core, me);
    try testing.expectEqual(false, try undoOffered(&recorder, a));
    try expectKept(core, a, null, &.{});
    try undoPublished(core, &recorder, a);
    try testing.expectEqual(@as(usize, 0), queued(core, undo_method));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "undo close (#631): a pane that comes back gets its pane and its data stream again" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try withTerminal(&recorder, me);
    undoWelcome(core, 31);
    defer core.destroy();
    try waitQueued(core, protocol.methods.dataConnect, 1);
    try testing.expectEqual(@as(usize, 1), counts(core).panes);

    // The pane goes, as the server's view says once the close is held for the undo.
    try confirmedClose(core, "{\"op\":\"close\",\"block\":\"block:t\"}");
    try expectRequest(core, protocol.methods.closeBlock,
        \\{"session_id":"session:a","block_id":"block:t","keep_last":true,"undoable":true}
    );
    try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":2}");
    try answer(core, (try pendingId(core, .view)).?, try tabsView(a, "session:a", 2, null, &.{}, true));
    try testing.expectEqual(@as(usize, 0), counts(core).panes);

    // The undo brings the pane back where it was: the view names it again, and the new pane asks for its stream.
    try undoPublished(core, &recorder, a);
    try answer(core, try requestId(core, undo_method, "\"id\""), "{\"session_id\":\"session:a\",\"window_id\":\"window:w\",\"block_id\":\"block:t\"}");
    try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":3}");
    try answer(core, (try pendingId(core, .view)).?, try tabsView(a, "session:a", 3, "window:w", &.{.{ .window = "window:w", .blocks = &.{"block:t"}, .focused = "block:t" }}, true));
    try testing.expectEqual(@as(usize, 1), counts(core).panes);
    try waitQueued(core, protocol.methods.dataConnect, 2);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "undo close (#631): the closes Velo makes itself are final, and keep nothing for an undo" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    {
        const core = try withTerminal(&recorder, me);
        undoWelcome(core, 37);
        defer core.destroy();
        try openForward(core, try freePort());
        // Closing the forward closes its tunnel block.
        try core.forwardClose("block:fwd");
        try expectRequest(core, protocol.methods.closeBlock,
            \\{"session_id":"session:a","block_id":"block:fwd","keep_last":true}
        );
        try testing.expectEqual(false, try undoOffered(&recorder, a));
        try expectKept(core, a, null, &.{});

        // So does the sweep of the tunnel blocks this client left behind.
        try openForward(core, try freePort());
        const Sweeper = struct {
            err: ?anyerror = null,
            fn run(w: *@This(), c: *Core) void {
                c.forwardSweep() catch |err| {
                    w.err = err;
                };
            }
        };
        var sweeper: Sweeper = .{};
        {
            const t = try std.Thread.spawn(.{}, Sweeper.run, .{ &sweeper, core });
            defer t.join();
            try answerAsk(core, "session.list_blocks", "\"payload\":{\"session_id\":\"session:a\"}",
                \\{"blocks":[{"block_id":"block:t","creator_name":"com.superlogical.terminal","flavor":"com.superlogical.terminal.shell"},
                \\{"block_id":"block:fwd","creator_name":"com.superlogical.tunnel","flavor":"com.superlogical.tunnel.dial"},
                \\{"block_id":"block:old","creator_name":"com.superlogical.tunnel","flavor":"com.superlogical.tunnel.dial"}]}
            );
            try answerAsk(core, "com.superlogical.tunnel.info", "\"block_id\":\"block:old\"", "{\"flavor\":\"dial\",\"target\":\"localhost:3000\",\"last_owner\":\"client:me\",\"connections\":0}");
            try answerAsk(core, "session.list_blocks", "\"payload\":{\"session_id\":\"session:b\"}", "{\"blocks\":[]}");
        }
        try testing.expectEqual(@as(?anyerror, null), sweeper.err);
        try expectRequest(core, protocol.methods.closeBlock,
            \\{"session_id":"session:a","block_id":"block:old","keep_last":true}
        );
        try testing.expectEqual(@as(usize, 2), queued(core, protocol.methods.closeBlock));
        try testing.expectEqual(false, try undoOffered(&recorder, a));
        try expectKept(core, a, null, &.{});
    }

    // The temporary anchor of a tab a pane moved to.
    var second: Recorder = .{};
    defer second.deinit();
    const core = try bootstrapped(&second);
    undoWelcome(core, 37);
    defer core.destroy();
    try answer(core, try shownAttachId(core),
        \\{"view":{"session_id":"session:a","revision":1,"windows":[{"window_id":"w","layers":[
        \\{"kind":"floating","layer_id":"layer:f","bounds":[0.15,0.15,0.7,0.7],
        \\"layout":{"block_id":"block:original"},"blocks":[{"block_id":"block:original"}]}]}]}}
    );
    core.command(
        \\{"op":"restoreInNewTab","block":"block:original"}
    );
    try answer(core, (try pendingId(core, .dock_tab_created)).?,
        \\{"window_id":"window:new","block_ids":["block:temporary"],"revision":2}
    );
    try answer(core, (try pendingId(core, .dock_tab_moved)).?,
        \\{"created_split_id":"split:temporary","revision":3}
    );
    try expectRequest(core, protocol.methods.closeBlock,
        \\{"session_id":"session:a","block_id":"block:temporary","keep_last":false}
    );
    try testing.expectEqual(false, try undoOffered(&second, a));
}

test "undo close (#631): the payloads are the ones both servers take, and the answer names what came back" {
    try testing.checkAllAllocationFailures(testing.allocator, buildUndoClose, .{});
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    // Measured on 1.0.1 and 1.0.2-preview.1 at hello 22.
    const measured = try std.json.parseFromSliceLeaky(std.json.Value, a, "{\"session_id\":\"session:s\",\"window_id\":\"window:w\",\"block_id\":\"block:b\"}", .{});
    const back = protocol.undoCloseAnswer(measured).?;
    try testing.expectEqualStrings("session:s", back.session);
    try testing.expectEqualStrings("window:w", back.window);
    try testing.expectEqualStrings("block:b", back.block);
    // An answer that names not all three says nothing came back.
    try testing.expect(protocol.undoCloseAnswer(.null) == null);
    try testing.expect(protocol.undoCloseAnswer(try std.json.parseFromSliceLeaky(std.json.Value, a, "{\"session_id\":\"session:s\",\"block_id\":\"block:b\"}", .{})) == null);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"undoClose\"}") == .unknown);
    try testing.expectEqual(@as(u64, 17), (try protocol.parseIntent(a, "{\"op\":\"undoClose\",\"request\":17}")).undo_close);
}

/// The payloads of every close and of the undo, as `checkAllAllocationFailures` builds them.
fn buildUndoClose(gpa: std.mem.Allocator) !void {
    const plain_pane = try protocol.closeBlock(gpa, "session:s", "block:b");
    defer gpa.free(plain_pane);
    const plain_last = try protocol.closeBlockAllowLast(gpa, "session:s", "block:b");
    defer gpa.free(plain_last);
    const plain_tab = try protocol.closeWindow(gpa, "session:s", "window:w");
    defer gpa.free(plain_tab);
    const plain_session = try protocol.destroySession(gpa, "session:s");
    defer gpa.free(plain_session);
    const kept_pane = try protocol.blockClose(gpa, "session:s", "block:b", true, .boolean);
    defer gpa.free(kept_pane);
    const kept_last = try protocol.blockClose(gpa, "session:s", "block:b", false, .boolean);
    defer gpa.free(kept_last);
    const kept_tab = try protocol.windowClose(gpa, "session:s", "window:w", .boolean);
    defer gpa.free(kept_tab);
    const kept_session = try protocol.sessionDestroy(gpa, "session:s", .boolean);
    defer gpa.free(kept_session);
    const undo = try protocol.clientUndoClose(gpa);
    defer gpa.free(undo);

    // The plain ones are the closes Velo makes itself; only a person's carry `undoable`.
    try testing.expectEqualStrings("{\"session_id\":\"session:s\",\"block_id\":\"block:b\",\"keep_last\":true}", plain_pane);
    try testing.expectEqualStrings("{\"session_id\":\"session:s\",\"block_id\":\"block:b\",\"keep_last\":false}", plain_last);
    try testing.expectEqualStrings("{\"session_id\":\"session:s\",\"window_id\":\"window:w\"}", plain_tab);
    try testing.expectEqualStrings("{\"session_id\":\"session:s\"}", plain_session);
    try testing.expectEqualStrings("{\"session_id\":\"session:s\",\"block_id\":\"block:b\",\"keep_last\":true,\"undoable\":true}", kept_pane);
    try testing.expectEqualStrings("{\"session_id\":\"session:s\",\"block_id\":\"block:b\",\"keep_last\":false,\"undoable\":true}", kept_last);
    try testing.expectEqualStrings("{\"session_id\":\"session:s\",\"window_id\":\"window:w\",\"undoable\":true}", kept_tab);
    try testing.expectEqualStrings("{\"session_id\":\"session:s\",\"undoable\":true}", kept_session);
    try testing.expectEqualStrings("{}", undo);
    try testing.expectEqualStrings("client.undo_close", undo_method);
}

// ------------------------------------------------ undo a close: live server (#631)
//
// Opt in with a disposable Rex server's `VELO_URL`, never the user's own: the session it
// makes is labelled for this test, and the core is fenced to that label. Skipped without.

/// Wait until the state says an undo can be asked for, or that none can (#631).
fn expectUndoOffered(recorder: *Recorder, a: std.mem.Allocator, want: bool) !void {
    for (0..300) |_| {
        if (try undoOffered(recorder, a) == want) return;
        try std.Io.sleep(testing.io, .fromMilliseconds(100), .awake);
    }
    return error.TestExpectedEqual;
}

/// Whether the state published last names pane `block` of the shown tab (#631).
fn paneListed(recorder: *Recorder, scratch: std.mem.Allocator, block: []const u8) !bool {
    const blocks = model.get(try lastState(recorder, scratch), "blocks") orelse return false;
    return blocks == .object and blocks.object.get(block) != null;
}

/// Wait until the shown tab names pane `block`, or no longer does (#631).
fn expectPaneListed(recorder: *Recorder, block: []const u8, want: bool) !void {
    var scratch: std.heap.ArenaAllocator = .init(testing.allocator);
    defer scratch.deinit();
    for (0..300) |_| {
        _ = scratch.reset(.retain_capacity);
        if (try paneListed(recorder, scratch.allocator(), block) == want) return;
        try std.Io.sleep(testing.io, .fromMilliseconds(100), .awake);
    }
    return error.TestExpectedEqual;
}

/// The second pane of the shown tab, beside `first`, once the state names it; in `a` (#631).
fn paneBesides(recorder: *Recorder, a: std.mem.Allocator, first: []const u8) ![]const u8 {
    var scratch: std.heap.ArenaAllocator = .init(testing.allocator);
    defer scratch.deinit();
    for (0..300) |_| {
        _ = scratch.reset(.retain_capacity);
        const found = blk: {
            const blocks = model.get(try lastState(recorder, scratch.allocator()), "blocks") orelse break :blk null;
            if (blocks != .object) break :blk null;
            for (blocks.object.keys()) |id| if (!std.mem.eql(u8, id, first)) break :blk id;
            break :blk null;
        };
        if (found) |id| return try a.dupe(u8, id);
        try std.Io.sleep(testing.io, .fromMilliseconds(100), .awake);
    }
    return error.NoSecondPane;
}

/// Wait until the pane of `block` shows a screen that changes, as one does under a running
/// program; its text then (the caller frees it). An empty pane, or a still one, fails (#631).
fn changingScreen(core: *Core, block: []const u8) ![]u8 {
    const gpa = testing.allocator;
    var text: ?[]u8 = null;
    for (0..300) |_| {
        if (core.paneReady(block)) {
            const seen = try core.paneCopy(gpa, block);
            if (std.mem.count(u8, seen, "\n") >= 3) {
                text = seen;
                break;
            }
            gpa.free(seen);
        }
        try std.Io.sleep(testing.io, .fromMilliseconds(100), .awake);
    }
    const first = text orelse return error.BlankPane;
    errdefer gpa.free(first);
    try std.Io.sleep(testing.io, .fromMilliseconds(800), .awake);
    const later = try core.paneCopy(gpa, block);
    defer gpa.free(later);
    if (std.mem.eql(u8, first, later)) return error.StillScreen;
    return first;
}

/// The pid of the shell of pane `block`, as the server reports it (#631). Measured: the
/// foreground changes with every command the shell runs, its own process stays.
fn shellPid(desk: *Live, session: []const u8, block: []const u8) !?i64 {
    const process = try desk.callOn(session, protocol.methods.terminalProcess, protocol.blockCall(testing.allocator, session, block));
    return model.int(model.get(model.get(process, "child") orelse return null, "pid"));
}

test "live: undo close brings a closed pane and a closed session back as they were, their programs running and their screens updating (#631)" {
    const url = try liveUrl();
    const gpa = testing.allocator;
    var arena: std.heap.ArenaAllocator = .init(gpa);
    defer arena.deinit();
    const a = arena.allocator();
    // Makes the session, guards every request by its label, and cleans up.
    var desk: Live = undefined;
    try desk.open(url);
    defer desk.close();
    desk.prefix = core_prefix;
    const made = try desk.createLabelled(core_prefix ++ "undo-close");
    defer desk.remove(made.session);

    var recorder: Recorder = .{};
    defer recorder.deinit();
    var gate: Gate = .{};
    const core = try Core.create(gpa, recorder.host(), gate.net(), 1);
    defer core.destroy();
    // Before `destroy`, which waits for a connect in progress.
    defer gate.set(false);
    fenceOthers(core);
    core.connect(url, null);
    core.selectSession(made.session);
    pin(core);
    try expectCoreOn(core, &desk, made.session);
    gate.set(true);
    _ = try expectLive(&recorder, a, .{ .session = made.session, .tabs = 1, .selected = true, .program = true });
    const window = try recorder.lastString(a, "window");

    // A second pane runs a shell loop that keeps printing, so its screen changes under it.
    try liveCommand(core, &desk, made.session, "{{\"op\":\"split\",\"block\":\"{s}\",\"dir\":\"right\"}}", .{made.block});
    const loop = try paneBesides(&recorder, a, made.block);
    try std.Io.sleep(testing.io, .fromMilliseconds(800), .awake);
    try commandFmt(core, "{{\"op\":\"sendText\",\"block\":\"{s}\",\"text\":\"while true; do date +%s%N; sleep 0.2; done\\r\"}}", .{loop});
    const running = try changingScreen(core, loop);
    defer gpa.free(running);
    // The loop runs in the pane's shell: that it is the same process says the program went on.
    const shell = try shellPid(&desk, made.session, loop);
    try testing.expect(shell != null);

    // The person closes the pane: the server keeps it out of the view, for an undo.
    try liveCommand(core, &desk, made.session, "{{\"op\":\"close\",\"block\":\"{s}\"}}", .{loop});
    try expectUndoOffered(&recorder, a, true);
    try expectPaneListed(&recorder, loop, false);
    // Undo Close: the same pane is back in its tab, its program still running.
    try undoPublished(core, &recorder, a);
    try expectUndoOffered(&recorder, a, false);
    try expectPaneListed(&recorder, loop, true);
    try testing.expectEqualStrings(window, try recorder.lastString(a, "window"));
    const back = try changingScreen(core, loop);
    defer gpa.free(back);
    try testing.expectEqual(shell, try shellPid(&desk, made.session, loop));

    // The person closes the session: it comes back shown again, its panes still running.
    try liveCommand(core, &desk, made.session, "{{\"op\":\"closeSession\",\"session\":\"{s}\"}}", .{made.session});
    try expectUndoOffered(&recorder, a, true);
    _ = try expectLive(&recorder, a, .{ .session = made.session, .gone = true });
    try undoPublished(core, &recorder, a);
    try expectUndoOffered(&recorder, a, false);
    _ = try expectLive(&recorder, a, .{ .session = made.session, .tabs = 1, .selected = true, .program = true });
    try expectPaneListed(&recorder, loop, true);
    const still = try changingScreen(core, loop);
    defer gpa.free(still);
    // Measured: no client is attached to the session that came back, the desk's connection
    // included, and a request that names an unattached session's pane is a `conflict`.
    _ = try desk.callOn(made.session, protocol.methods.attach, protocol.sessionView(gpa, made.session));
    try testing.expectEqual(shell, try shellPid(&desk, made.session, loop));
    try testing.expectEqualStrings(window, try recorder.lastString(a, "window"));
    try testing.expectEqual(@as(usize, 0), recorder.errorCount());
}

test "undo close (#631): the answer of an undo asked for one close leaves the close made after it, and still asks for the session it brought back" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try threeShown(&recorder, a);
    defer core.destroy();

    // The shown session is destroyed and asked back. Before the answer the person closes in another session.
    try confirmedClose(core, "{\"op\":\"closeSession\",\"session\":\"session:a\"}");
    core.receive("{\"type\":\"event\",\"seq\":5,\"payload\":{\"type\":\"session_destroyed\",\"payload\":{\"session_id\":\"session:a\"}}}");
    try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
    try undoPublished(core, &recorder, a);
    try confirmedClose(core, "{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}");
    try expectKept(core, a, "session:b", &.{"block:b1"});
    try answer(core, try requestId(core, undo_method, "\"id\""), "{\"session_id\":\"session:a\",\"window_id\":\"window:a1\",\"block_id\":\"block:a1\"}");
    // The later close is kept and offered as it was. The session that came back is asked for again, and shown again.
    try expectKept(core, a, "session:b", &.{"block:b1"});
    try testing.expectEqual(true, try undoOffered(&recorder, a));
    const attaches = queuedFor(core, "session.attach", "session:a");
    try answer(core, try requestId(core, "session.list", "\"id\""), "{\"sessions\":[{\"session_id\":\"session:a\",\"label\":\"a\"},{\"session_id\":\"session:b\",\"label\":\"b\"},{\"session_id\":\"session:c\",\"label\":\"c\"}]}");
    try testing.expectEqual(attaches + 1, queuedFor(core, "session.attach", "session:a"));
    try testing.expectEqualStrings("session:a", try recorder.lastString(a, "session"));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "undo close (#631): an undo answered not_found after another close leaves that close as it was" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    undoWelcome(core, 37);
    defer core.destroy();
    try confirmedClose(core, "{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b2\"}");
    try undoPublished(core, &recorder, a);
    try confirmedClose(core, "{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}");
    try answerError(core, try requestId(core, undo_method, "\"id\""), "not_found");
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    try expectKept(core, a, "session:b", &.{"block:b1"});
    try testing.expectEqual(true, try undoOffered(&recorder, a));
    // The later close is still asked back on its own.
    try undoPublished(core, &recorder, a);
    try testing.expectEqual(@as(usize, 2), queued(core, undo_method));
}

test "undo close (#631): a session brought back is not shown again when the person chose another session meanwhile" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try threeShown(&recorder, a);
    defer core.destroy();
    try confirmedClose(core, "{\"op\":\"closeSession\",\"session\":\"session:a\"}");
    core.receive("{\"type\":\"event\",\"seq\":5,\"payload\":{\"type\":\"session_destroyed\",\"payload\":{\"session_id\":\"session:a\"}}}");
    try undoPublished(core, &recorder, a);
    // The person moves away: a session they chose, not the one the core picked after the destroy.
    core.selectSession("session:c");
    try testing.expectEqualStrings("session:c", try recorder.lastString(a, "session"));
    try answer(core, try requestId(core, undo_method, "\"id\""), "{\"session_id\":\"session:a\",\"window_id\":\"window:a1\",\"block_id\":\"block:a1\"}");
    const attaches = queuedFor(core, "session.attach", "session:a");
    try answer(core, try requestId(core, "session.list", "\"id\""), "{\"sessions\":[{\"session_id\":\"session:a\",\"label\":\"a\"},{\"session_id\":\"session:b\",\"label\":\"b\"},{\"session_id\":\"session:c\",\"label\":\"c\"}]}");
    // Listed and attached again; the session the person chose stays shown.
    try testing.expectEqual(attaches + 1, queuedFor(core, "session.attach", "session:a"));
    try testing.expectEqualStrings("session:c", try recorder.lastString(a, "session"));
    try expectKept(core, a, null, &.{});
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "undo close (#631): a kept close the server says nothing of ends with its hold, once" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    undoWelcome(core, 37);
    // The session is listed but its attach has not brought a view. No block ID can end this hold.
    try confirmedClose(core, "{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}");
    try expectKept(core, a, "session:b", &.{});
    const now = ds.nowMs(core.io);
    core.lock.lock();
    core.kept_close.?.sent_ms = now - core_mod.undo_hold_ms + 500;
    core.lock.unlock();
    try testing.expectEqual(@as(i64, 500), core.watchLink(now).wait);
    try testing.expectEqual(true, try undoOffered(&recorder, a));
    // The writer wakes for the hold's end: said once, and nothing is kept to wake for again.
    core.lock.lock();
    core.kept_close.?.sent_ms = now - core_mod.undo_hold_ms;
    core.lock.unlock();
    try testing.expect(core.watchLink(now) == .deliver);
    try expectKept(core, a, null, &.{});
    try testing.expect(core.watchLink(now) == .wait);
    core.requestState();
    try testing.expectEqual(false, try undoOffered(&recorder, a));
    try undoPublished(core, &recorder, a);
    try testing.expectEqual(@as(usize, 0), queued(core, undo_method));
}

test "undo close (#631): negotiated revision gates the offer and selects the server's hold field" {
    inline for (.{ 19, 20, 32, 33, 37 }) |rev| {
        var recorder: Recorder = .{};
        defer recorder.deinit();
        var arena: std.heap.ArenaAllocator = .init(testing.allocator);
        defer arena.deinit();
        const core = try bootstrapped(&recorder);
        defer core.destroy();
        undoWelcome(core, rev);
        const receipt = core.commandWithReceipt("{\"op\":\"closeSession\",\"session\":\"session:b\"}");
        if (rev >= 20) try answer(core, receipt, "{}");
        const extra = if (rev < 20) "" else if (rev < 33) ",\"undoable\":true" else ",\"undoable_for_secs\":60";
        try expectRequest(core, "session.destroy", "{\"session_id\":\"session:b\"" ++ extra ++ "}");
        try testing.expectEqual(rev >= 20, try undoOffered(&recorder, arena.allocator()));
        try undoPublished(core, &recorder, arena.allocator());
        try testing.expectEqual(@as(usize, @intFromBool(rev >= 20)), queued(core, undo_method));
    }
}

fn confirmedClose(core: *Core, text: []const u8) !void {
    const request = core.commandWithReceipt(text);
    try testing.expect(request != 0);
    try answer(core, request, "{}");
}

fn undoPublished(core: *Core, recorder: *Recorder, a: std.mem.Allocator) !void {
    const id = model.int(try recorder.lastValue(a, "undoCloseId")).?;
    // Even a stale positive receipt must send nothing when there is no longer a hold.
    try commandFmt(core, "{{\"op\":\"undoClose\",\"request\":{d}}}", .{if (id == 0) @as(i64, 1) else id});
}

test "undo close receipt: a refused last pane close cannot borrow a prior close, even across reconnect" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try following(&recorder, a);
    defer core.destroy();
    undoWelcome(core, 31);
    const first = core.commandWithReceipt("{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}");
    try testing.expect(first > 0);
    try answer(core, first, "{}");
    try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":2}");
    try answer(core, (try pendingId(core, .view)).?, try tabsView(a, "session:a", 2, "window:a1", &.{.{ .window = "window:a1", .blocks = &.{ "block:a1", "block:new" } }}, false));
    const before = queued(core, protocol.methods.closeBlock);
    try testing.expectEqual(0, core.commandWithReceipt("{\"op\":\"closeLastPane\",\"session\":\"session:a\",\"window\":\"window:a1\",\"block\":\"block:a1\"}"));
    try testing.expectEqual(before, queued(core, protocol.methods.closeBlock));
    try testing.expectEqual(0, core.commandWithReceipt("{\"op\":\"focus\",\"block\":\"block:a1\"}"));
    try testing.expectEqual(@as(i64, @intCast(first)), model.int(try recorder.lastValue(a, "undoCloseId")).?);
    try reconnect(core, me);
    undoWelcome(core, 31);
    const current = core.commandWithReceipt("{\"op\":\"closeSession\",\"session\":\"session:b\"}");
    try testing.expect(current > first);
    try answer(core, current, "{}");
    try commandFmt(core, "{{\"op\":\"undoClose\",\"request\":{d}}}", .{first});
    try testing.expectEqual(0, queued(core, undo_method));
    try commandFmt(core, "{{\"op\":\"undoClose\",\"request\":{d}}}", .{current});
    try expectRequest(core, undo_method, "{}");
}

test "undo close receipt: explicitly picking the automatic session or its tab wins over the restored list" {
    for (0..3) |pick_order| {
        var recorder: Recorder = .{};
        defer recorder.deinit();
        var arena: std.heap.ArenaAllocator = .init(testing.allocator);
        defer arena.deinit();
        const a = arena.allocator();
        const core = try following(&recorder, a);
        defer core.destroy();
        undoWelcome(core, 37);
        try confirmedClose(core, "{\"op\":\"closeSession\",\"session\":\"session:a\"}");
        core.receive("{\"type\":\"event\",\"seq\":5,\"payload\":{\"type\":\"session_destroyed\",\"payload\":{\"session_id\":\"session:a\"}}}");
        try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
        try undoPublished(core, &recorder, a);
        // Same shape as releasing the rail wheel on the tab that is already shown.
        const pick = "{\"op\":\"selectWindow\",\"window\":\"window:b2\"}";
        const focuses = queued(core, protocol.methods.focusWindow);
        if (pick_order == 0) core.command(pick);
        try answer(core, try requestId(core, undo_method, "\"id\""), "{\"session_id\":\"session:a\",\"window_id\":\"window:a1\",\"block_id\":\"block:a1\"}");
        if (pick_order == 1) core.command(pick);
        if (pick_order == 2) core.selectSession("session:b");
        const attaches = queuedFor(core, "session.attach", "session:a");
        try answer(core, try requestId(core, "session.list", "\"id\""), "{\"sessions\":[{\"session_id\":\"session:a\",\"label\":\"a\"},{\"session_id\":\"session:b\",\"label\":\"b\"}]}");
        try testing.expectEqual(attaches + 1, queuedFor(core, "session.attach", "session:a"));
        try testing.expectEqualStrings("session:b", try recorder.lastString(a, "session"));
        try testing.expectEqualStrings("window:b2", try recorder.lastString(a, "window"));
        try testing.expectEqual(focuses + @intFromBool(pick_order != 2), queued(core, protocol.methods.focusWindow));
    }
}

test "undo close: the server must confirm a close before a targetless undo can be sent" {
    const close_a = "{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}";
    const close_b = "{\"op\":\"close\",\"block\":\"block:a1\"}";
    for ([_]enum { refused, accepted, reversed, expired, disconnected, freed }{ .refused, .accepted, .reversed, .expired, .disconnected, .freed }) |scenario| {
        var recorder: Recorder = .{};
        defer recorder.deinit();
        var arena: std.heap.ArenaAllocator = .init(testing.allocator);
        defer arena.deinit();
        const a = arena.allocator();
        const core = try following(&recorder, a);
        defer core.destroy();
        undoWelcome(core, 31);
        const first = core.commandWithReceipt(close_a);
        if (scenario != .reversed) try answer(core, first, "{}");
        const second = core.commandWithReceipt(close_b);
        try testing.expect(second > first and first != 0);
        try testing.expectEqual(1, queued(core, protocol.methods.closeBlock));
        try testing.expectEqual(0, model.int(try recorder.lastValue(a, "undoCloseId")).?);
        for ([_]u64{ first, second }) |id| try commandFmt(core, "{{\"op\":\"undoClose\",\"request\":{d}}}", .{id});
        try testing.expectEqual(0, queued(core, undo_method));
        switch (scenario) {
            .refused => try answerError(core, second, "not_found"),
            .accepted => try answer(core, second, "{}"),
            .reversed => {
                try answer(core, second, "{}");
                try answer(core, first, "{}");
            },
            .expired => {
                core.lock.lock();
                core.kept_close.?.sent_ms -= core_mod.undo_hold_ms;
                core.lock.unlock();
                try answerError(core, second, "conflict");
            },
            .disconnected => {
                try reconnect(core, me);
                try answer(core, second, "{}"); // Old link's answer no longer has a pending entry.
            },
            .freed => {
                try sessionEvent(core, "session:b", "block_closed", "{\"block_id\":\"block:b1\"}");
                try answerError(core, second, "conflict");
            },
        }
        const want = switch (scenario) { .refused => first, .accepted, .reversed => second, else => 0 };
        try testing.expectEqual(@as(i64, @intCast(want)), model.int(try recorder.lastValue(a, "undoCloseId")).?);
        for ([_]u64{ first, second }) |id| if (id != want) {
            try commandFmt(core, "{{\"op\":\"undoClose\",\"request\":{d}}}", .{id});
        };
        try testing.expectEqual(0, queued(core, undo_method));
        if (want != 0) {
            try commandFmt(core, "{{\"op\":\"undoClose\",\"request\":{d}}}", .{want});
            try testing.expectEqual(1, queued(core, undo_method));
        }
    }
}

test "undo close history: success is published while a newer close waits and survives loss of the link" {
    for ([_]bool{ false, true }) |success| {
        var recorder: Recorder = .{};
        defer recorder.deinit();
        var arena: std.heap.ArenaAllocator = .init(testing.allocator);
        defer arena.deinit();
        const a = arena.allocator();
        const core = try following(&recorder, a);
        defer core.destroy();
        undoWelcome(core, 31);
        const b = core.commandWithReceipt("{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b1\"}");
        const c = core.commandWithReceipt("{\"op\":\"closeWindow\",\"session\":\"session:b\",\"window\":\"window:b2\"}");
        if (success) try answer(core, b, "{}") else try answerError(core, b, "conflict");
        const expected: i64 = if (success) @intCast(b) else 0;
        try commandFmt(core, "{{\"op\":\"undoClose\",\"request\":{d}}}", .{b});
        try testing.expectEqual(0, queued(core, undo_method));
        try testing.expectEqual(0, model.int(try recorder.lastValue(a, "undoCloseId")).?);
        try testing.expectEqual(expected, model.int(try recorder.lastValue(a, "confirmedCloseId")).?);
        if (success) try testing.expectEqual(b, core.retireCloses());
        try reconnect(core, me);
        try answer(core, c, "{}"); // A late answer from the lost control link.
        core.requestState(); // Full replacement may be all the UI observes.
        try testing.expectEqual(expected, model.int(try recorder.lastValue(a, "confirmedCloseId")).?);
        try testing.expectEqual(@as(i64, @intCast(c)), model.int(try recorder.lastValue(a, "settledCloseId")).?);
        try testing.expectEqual(false, try undoOffered(&recorder, a));
    }
}

// A program's copy (OSC 52, #650): the phone's clipboard hears only the shown, focused pane.

const clipboard_read = protocol.methods.clipboardRead;
const program_copy_on = "{\"op\":\"setting\",\"key\":\"programCopy\",\"value\":true}";

/// Two shown terminals, `block:t` focused, with `programCopy` as given.
fn copying(recorder: *Recorder, on: bool) !*Core {
    const core = try withTwoTerminals(recorder);
    errdefer core.destroy();
    core.paneSurface(term_block, &fake_window, 1000, 600);
    core.paneSurface(other_block, &fake_window, 1000, 600);
    if (on) core.command(program_copy_on);
    return core;
}

fn expectCopies(recorder: *Recorder, copies: []const []const u8) !void {
    try testing.expectEqual(copies.len, recorder.reports.items.len);
    for (copies, recorder.reports.items) |text, got| {
        const want = try std.json.Stringify.valueAlloc(testing.allocator, .{ .copy = text }, .{});
        defer testing.allocator.free(want);
        try testing.expectEqualStrings(want, got);
    }
}

/// The newest `clipboard_read` asked for copy `id` from `offset`.
fn readAt(core: *Core, id: u32, offset: usize) !u64 {
    var buf: [96]u8 = undefined;
    const needle = try std.fmt.bufPrint(&buf, "\"args\":{{\"id\":{d},\"offset\":{d}}}", .{ id, offset });
    return requestId(core, clipboard_read, needle);
}

test "Core: a program's copy with its text reaches the phone from the shown, focused pane, and only with programCopy on" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try copying(&recorder, false);
    defer core.destroy();
    const hello = "{\"text\":\"Hello\",\"id\":1,\"bytes\":5}";

    try blockEvent(core, "session:a", term_block, "clipboard_written", hello);
    try expectCopies(&recorder, &.{});

    core.command(program_copy_on);
    try blockEvent(core, "session:a", term_block, "clipboard_written", hello);
    try expectCopies(&recorder, &.{"Hello"});

    // A pane on screen that is not focused.
    try blockEvent(core, "session:a", other_block, "clipboard_written", "{\"text\":\"beside\",\"id\":2,\"bytes\":6}");
    // A session this core does not show.
    try blockEvent(core, "session:b", "block:b2", "clipboard_written", "{\"text\":\"away\",\"id\":3,\"bytes\":4}");
    // The focused pane, no longer on screen.
    core.paneSurface(term_block, null, 0, 0);
    try blockEvent(core, "session:a", term_block, "clipboard_written", "{\"text\":\"hidden\",\"id\":4,\"bytes\":6}");
    try expectCopies(&recorder, &.{"Hello"});
    try testing.expectEqual(@as(usize, 0), queued(core, clipboard_read));

    core.paneSurface(term_block, &fake_window, 1000, 600);
    core.command("{\"op\":\"setting\",\"key\":\"programCopy\",\"value\":false}");
    try blockEvent(core, "session:a", term_block, "clipboard_written", hello);
    try expectCopies(&recorder, &.{"Hello"});
}

test "Core: a copy notice without text is read to its end by UTF-8 bytes before it reaches the phone" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try copying(&recorder, true);
    defer core.destroy();

    // 8 bytes: two three-byte characters, then two one-byte ones.
    try blockEvent(core, "session:a", term_block, "clipboard_written", "{\"id\":7,\"bytes\":8}");
    try expectRequest(core, clipboard_read,
        \\{"session_id":"session:a","block_id":"block:t","args":{"id":7,"offset":0}}
    );
    try answer(core, try readAt(core, 7, 0), "{\"id\":7,\"data\":\"日本\",\"total\":8,\"eof\":false}");
    try expectCopies(&recorder, &.{});
    // The next offset counts the bytes returned (6), not the characters (2).
    try expectRequest(core, clipboard_read,
        \\{"session_id":"session:a","block_id":"block:t","args":{"id":7,"offset":6}}
    );
    try answer(core, try readAt(core, 7, 6), "{\"id\":7,\"data\":\"ok\",\"total\":8,\"eof\":true}");
    try expectCopies(&recorder, &.{"日本ok"});
    try testing.expectEqual(@as(usize, 2), queued(core, clipboard_read));
}

test "Core: a copy read that fails, does not match, ends early, loses the pane or is replaced writes nothing; a background pane's copy leaves it alone" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try copying(&recorder, true);
    defer core.destroy();
    const Case = struct { id: u32, reply: []const u8 };
    const bad = [_]Case{
        .{ .id = 10, .reply = "{\"id\":99,\"data\":\"abcd\",\"total\":4,\"eof\":true}" },
        .{ .id = 11, .reply = "{\"id\":11,\"data\":\"abcd\",\"total\":5,\"eof\":true}" },
        .{ .id = 12, .reply = "{\"id\":12,\"data\":\"ab\",\"total\":4,\"eof\":true}" },
        .{ .id = 13, .reply = "{\"id\":13,\"data\":\"abcd\",\"total\":4,\"eof\":false}" },
    };
    for (bad) |case| {
        try receiveFmt(core,
            \\{{"type":"event","seq":50,"payload":{{"type":"session_event","payload":{{"session_id":"session:a",
            \\"event":{{"type":"block_event","payload":{{"block_id":"block:t","creator_name":"com.superlogical.terminal",
            \\"name":"clipboard_written","payload":{{"id":{d},"bytes":4}}}}}}}}}}}}
        , .{case.id});
        const before = queued(core, clipboard_read);
        try answer(core, try readAt(core, case.id, 0), case.reply);
        try testing.expectEqual(before, queued(core, clipboard_read));
    }
    try blockEvent(core, "session:a", term_block, "clipboard_written", "{\"id\":14,\"bytes\":4}");
    try answerError(core, try readAt(core, 14, 0), "not_found");
    try expectCopies(&recorder, &.{});

    // The pane leaves the screen while its copy is read.
    try blockEvent(core, "session:a", term_block, "clipboard_written", "{\"id\":15,\"bytes\":4}");
    core.paneSurface(term_block, null, 0, 0);
    try answer(core, try readAt(core, 15, 0), "{\"id\":15,\"data\":\"abcd\",\"total\":4,\"eof\":true}");
    core.paneSurface(term_block, &fake_window, 1000, 600);
    // The switch goes off while a copy is read.
    try blockEvent(core, "session:a", term_block, "clipboard_written", "{\"id\":16,\"bytes\":4}");
    core.command("{\"op\":\"setting\",\"key\":\"programCopy\",\"value\":false}");
    try answer(core, try readAt(core, 16, 0), "{\"id\":16,\"data\":\"abcd\",\"total\":4,\"eof\":true}");
    try expectCopies(&recorder, &.{});

    // A newer copy arrives mid-read: the older one's answer is not written, the newer one is.
    core.command(program_copy_on);
    try blockEvent(core, "session:a", term_block, "clipboard_written", "{\"id\":20,\"bytes\":4}");
    const old = try readAt(core, 20, 0);
    try blockEvent(core, "session:a", term_block, "clipboard_written", "{\"id\":21,\"bytes\":3}");
    try answer(core, old, "{\"id\":20,\"data\":\"abcd\",\"total\":4,\"eof\":true}");
    try expectCopies(&recorder, &.{});
    try answer(core, try readAt(core, 21, 0), "{\"id\":21,\"data\":\"new\",\"total\":3,\"eof\":true}");
    try expectCopies(&recorder, &.{"new"});

    // Copies from a pane that is not focused change nothing: the focused pane's read goes on and is written.
    try blockEvent(core, "session:a", term_block, "clipboard_written", "{\"id\":30,\"bytes\":4}");
    const focused = try readAt(core, 30, 0);
    const reads = queued(core, clipboard_read);
    try blockEvent(core, "session:a", other_block, "clipboard_written", "{\"text\":\"side\",\"id\":31,\"bytes\":4}");
    try blockEvent(core, "session:a", other_block, "clipboard_written", "{\"id\":32,\"bytes\":4}");
    try testing.expectEqual(reads, queued(core, clipboard_read));
    try answer(core, focused, "{\"id\":30,\"data\":\"abcd\",\"total\":4,\"eof\":true}");
    try expectCopies(&recorder, &.{ "new", "abcd" });
}

test "Core: a pane made after the cursor setting draws the chosen cursor style, forced" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    core.command("{\"op\":\"setting\",\"key\":\"cursor\",\"value\":{\"style\":\"bar\",\"force\":true}}");
    try testing.expect(!hasPane(core, other_block));

    // A split adds `block:u` beside `block:t`: its pane is made now, after the setting.
    try sessionEvent(core, "session:a", "session_view_changed", "{\"revision\":2}");
    const view_id = (try pendingId(core, .view)) orelse return error.NoViewRequest;
    try answer(core, view_id,
        \\{"session_id":"session:a","label":"a","revision":2,"active_window_id":"window:w","windows":[
        \\{"window_id":"window:w","label":"w","focused_block_id":"block:t","layers":[{"layer_id":"layer:l",
        \\"kind":"tiled","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"split":{"direction":"horizontal","ratio":0.5,
        \\"before":{"rect":[0,0,0.5,1],"block_id":"block:t"},"after":{"rect":[0.5,0,0.5,1],"block_id":"block:u"}}},
        \\"blocks":[{"block_id":"block:t","creator_name":"com.superlogical.terminal","owner":"client:me"},
        \\{"block_id":"block:u","creator_name":"com.superlogical.terminal","owner":"client:me"}]}]}]}
    );
    try testing.expect(hasPane(core, other_block));
    const p = core.entries.get(other_block).?.pane;
    // Forced: a program's block gives way to the chosen bar in the new pane too.
    const block: vt.GhosttyCursorStyle = vt.GHOSTTY_CURSOR_STYLE_BLOCK;
    const bar: vt.GhosttyCursorStyle = vt.GHOSTTY_CURSOR_STYLE_BAR;
    try testing.expectEqual(bar, p.shownCursorStyle(block));
}

test "Core: a new split starts where the anchor pane's shell last reported it was (#646)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    const term = "\"" ++ term_block ++ "\"";
    const split_method = protocol.methods.newSplit;
    const prefix = "{\"session_id\":\"session:a\",\"anchor_id\":" ++ term ++ ",";
    const shell = "\"layout\":{\"block\":{\"flavor\":\"com.superlogical.terminal.shell\"";

    // The pane is asked first. With no report and nothing known, the server starts in the home directory.
    core.command("{\"op\":\"split\",\"block\":" ++ term ++ ",\"dir\":\"right\"}");
    try testing.expectEqual(@as(usize, 0), queued(core, split_method));
    try answer(core, try requestId(core, pwd_method, term), "{}");
    try expectRequest(core, split_method, prefix ++ "\"direction\":\"horizontal\",\"side\":\"after\"," ++ shell ++ "}},\"focus\":true}");

    // A pwd error with nothing known still splits without cwd and reports no error.
    core.command("{\"op\":\"split\",\"block\":" ++ term ++ ",\"dir\":\"below\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, split_method));
    try answerError(core, try requestId(core, pwd_method, term), "not_found");
    try expectRequest(core, split_method, prefix ++ "\"direction\":\"vertical\",\"side\":\"after\"," ++ shell ++ "}},\"focus\":true}");

    // With no report, the directory Velo keeps as ~/… goes absolute: the server does not expand `~`.
    try answer(core, try requestId(core, process_method, term),
        \\{"last_exit":null,"foreground":{"name":"zsh","cwd":"/fixture/home/src/app"},"home":"/fixture/home"}
    );
    core.command("{\"op\":\"split\",\"block\":" ++ term ++ ",\"dir\":\"left\"}");
    try testing.expectEqual(@as(usize, 2), queued(core, split_method));
    try answer(core, try requestId(core, pwd_method, term), "{}");
    try expectRequest(core, split_method, prefix ++ "\"direction\":\"horizontal\",\"side\":\"before\"," ++ shell ++ ",\"options\":{\"cwd\":\"/fixture/home/src/app\"}}},\"focus\":true}");

    // A plain reported path wins over what Velo keeps for the pane.
    core.command("{\"op\":\"split\",\"block\":" ++ term ++ ",\"dir\":\"right\"}");
    try answer(core, try requestId(core, pwd_method, term), "{\"pwd\":\"/tmp\"}");
    try expectRequest(core, split_method, prefix ++ "\"direction\":\"horizontal\",\"side\":\"after\"," ++ shell ++ ",\"options\":{\"cwd\":\"/tmp\"}}},\"focus\":true}");

    // A report as a file URL is decoded and wins over the kept directory.
    core.command("{\"op\":\"split\",\"block\":" ++ term ++ ",\"dir\":\"above\"}");
    try answer(core, try requestId(core, pwd_method, term),
        \\{"pwd":"file://localhost/tmp/my%20dir","owner":{"pid":7,"name":"zsh"}}
    );
    try expectRequest(core, split_method, prefix ++ "\"direction\":\"vertical\",\"side\":\"before\"," ++ shell ++ ",\"options\":{\"cwd\":\"/tmp/my dir\"}}},\"focus\":true}");

    // A pane whose pwd call fails falls back to its kept directory and reports no error.
    core.command("{\"op\":\"split\",\"block\":" ++ term ++ ",\"dir\":\"below\"}");
    try answerError(core, try requestId(core, pwd_method, term), "not_found");
    try expectRequest(core, split_method, prefix ++ "\"direction\":\"vertical\",\"side\":\"after\"," ++ shell ++ ",\"options\":{\"cwd\":\"/fixture/home/src/app\"}}},\"focus\":true}");
    try testing.expectEqual(@as(usize, 6), queued(core, split_method));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "Core: a split uses an unfocused or floating anchor's directory and skips pwd for an unknown pane (#646)" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    const core = try bootstrapped(&recorder);
    defer core.destroy();
    const split_method = protocol.methods.newSplit;
    const shell = "\"layout\":{\"block\":{\"flavor\":\"com.superlogical.terminal.shell\"";

    // Focused tiled terminal `block:a`, unfocused tiled terminal `block:b`, non-terminal `block:web`,
    // and floating terminal `block:f`.
    try answer(core, try shownAttachId(core),
        \\{"view":{"session_id":"session:a","revision":1,"active_window_id":"w","windows":[
        \\ {"window_id":"w","focused_block_id":"block:a","layers":[
        \\  {"kind":"tiled","layer_id":"layer:t","bounds":[0,0,1,1],
        \\   "layout":{"rect":[0,0,1,1],"split":{"direction":"horizontal","ratio":0.5,
        \\    "before":{"rect":[0,0,0.5,1],"block_id":"block:a"},
        \\    "after":{"rect":[0.5,0,0.5,1],"split":{"direction":"vertical","ratio":0.5,
        \\     "before":{"rect":[0.5,0,0.5,0.5],"block_id":"block:b"},
        \\     "after":{"rect":[0.5,0.5,0.5,0.5],"block_id":"block:web"}}}}},
        \\   "blocks":[
        \\    {"block_id":"block:a","creator_name":"com.superlogical.terminal"},
        \\    {"block_id":"block:b","creator_name":"com.superlogical.terminal"},
        \\    {"block_id":"block:web","creator_name":"com.example.browser"}]},
        \\  {"kind":"floating","layer_id":"layer:f","bounds":[0.15,0.15,0.7,0.7],
        \\   "layout":{"rect":[0.15,0.15,0.7,0.7],"block_id":"block:f"},
        \\   "blocks":[{"block_id":"block:f","creator_name":"com.superlogical.terminal"}]}]}]}}
    );
    try answer(core, try requestId(core, process_method, "\"block:a\""),
        \\{"foreground":{"name":"zsh","cwd":"/home/alice/a"},"home":"/home/alice"}
    );
    try answer(core, try requestId(core, process_method, "\"block:b\""),
        \\{"foreground":{"name":"zsh","cwd":"/home/alice/b"},"home":"/home/alice"}
    );
    try answer(core, try requestId(core, process_method, "\"block:f\""),
        \\{"foreground":{"name":"zsh","cwd":"/tmp/float"},"home":"/home/alice"}
    );

    // Splitting the unfocused pane asks its own pwd and falls back to its own directory, not the focused pane's.
    core.command("{\"op\":\"split\",\"block\":\"block:b\",\"dir\":\"below\"}");
    try testing.expectEqual(@as(usize, 0), queued(core, split_method));
    try testing.expectError(error.NoSuchRequest, requestId(core, pwd_method, "\"block:a\""));
    try answer(core, try requestId(core, pwd_method, "\"block:b\""), "{}");
    try expectRequest(core, split_method, "{\"session_id\":\"session:a\",\"anchor_id\":\"block:b\",\"direction\":\"vertical\",\"side\":\"after\"," ++ shell ++ ",\"options\":{\"cwd\":\"/home/alice/b\"}}},\"focus\":true}");

    // Splitting a floating pane asks its pwd and uses what it answers.
    core.command("{\"op\":\"split\",\"block\":\"block:f\",\"dir\":\"right\"}");
    try testing.expectEqual(@as(usize, 1), queued(core, split_method));
    try answer(core, try requestId(core, pwd_method, "\"block:f\""), "{\"pwd\":\"/tmp\"}");
    try expectRequest(core, split_method, "{\"session_id\":\"session:a\",\"anchor_id\":\"block:f\",\"direction\":\"horizontal\",\"side\":\"after\"," ++ shell ++ ",\"options\":{\"cwd\":\"/tmp\"}}},\"focus\":true}");

    // A non-terminal block and an unknown block skip pwd and split immediately without cwd.
    const pwd_count = queued(core, pwd_method);
    core.command("{\"op\":\"split\",\"block\":\"block:web\",\"dir\":\"right\"}");
    try expectRequest(core, split_method, "{\"session_id\":\"session:a\",\"anchor_id\":\"block:web\",\"direction\":\"horizontal\",\"side\":\"after\"," ++ shell ++ "}},\"focus\":true}");
    core.command("{\"op\":\"split\",\"block\":\"block:missing\",\"dir\":\"left\"}");
    try expectRequest(core, split_method, "{\"session_id\":\"session:a\",\"anchor_id\":\"block:missing\",\"direction\":\"horizontal\",\"side\":\"before\"," ++ shell ++ "}},\"focus\":true}");
    try testing.expectEqual(pwd_count, queued(core, pwd_method));

    // A dropped link while pwd is in flight frees the pending split and sends nothing stale.
    core.command("{\"op\":\"split\",\"block\":\"block:f\",\"dir\":\"above\"}");
    const stale_id = try requestId(core, pwd_method, "\"block:f\"");
    try reconnect(core, me);
    try answer(core, stale_id, "{\"pwd\":\"/tmp\"}");
    try testing.expectEqual(@as(usize, 0), queued(core, split_method));
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

// ------------------------------------------------------- reset terminal (#647)

const reset_method = protocol.methods.terminalReset;
const creators_method = protocol.methods.listCreators;

/// What a server answers whose terminal gives its blocks `reset` (the shape of Stable 1.0.1's
/// `block_creator.list`, shortened).
const creators_with_reset =
    \\{"creators":[{"name":"com.superlogical.fs","title":"Files","api":{"events":{},"methods":{"download_begin":{}}}},
    \\{"name":"com.superlogical.terminal","title":"Terminal","api":{"events":{},"methods":{"title":{},"reset":{"description":"Reset the terminal to its starting state and clear the screen and scrollback."}}}}]}
;

/// A server whose terminals cannot be reset.
const creators_without_reset =
    \\{"creators":[{"name":"com.superlogical.terminal","title":"Terminal","api":{"events":{},"methods":{"title":{}}}}]}
;

/// Wait up to 10 s for the published state to say whether Reset Terminal is offered.
fn expectResetOffered(recorder: *Recorder, a: std.mem.Allocator, want: bool) !void {
    for (0..200) |_| {
        if ((model.boolean(try recorder.lastValue(a, "canResetTerminal")) orelse !want) == want) return;
        try std.Io.sleep(testing.io, .fromMilliseconds(50), .awake);
    }
    std.debug.print("canResetTerminal never said {}\n", .{want});
    return error.TestExpectedEqual;
}

/// A core with `session:a` shown whose server's terminal gives `reset`: Reset Terminal is offered.
fn resetOfferedCore(recorder: *Recorder, a: std.mem.Allocator) !*Core {
    const core = try withTerminal(recorder, me);
    errdefer core.destroy();
    const asked = (try pendingId(core, .creators)) orelse return error.NoCreatorsRequest;
    try answer(core, asked, creators_with_reset);
    try expectResetOffered(recorder, a, true);
    return core;
}

/// What the phone holds for the pane `block`: its scrollback, its cursor and two modes.
const PaneFacts = struct {
    /// Rows above the live screen.
    scrollback: usize = 0,
    x: u16 = 0,
    y: u16 = 0,
    rows: u16 = 0,
    /// Insert mode (ANSI 4) and mouse reporting (DEC 1000): a program turns them on, a shell
    /// does not touch them, and a reset puts them back.
    insert: bool = false,
    mouse: bool = false,
};

fn paneFacts(core: *Core, block: []const u8) PaneFacts {
    core.lock.lock();
    const entry = core.entries.get(block) orelse {
        core.lock.unlock();
        return .{};
    };
    const p = entry.pane;
    core.lock.unlock();
    p.lock.lock();
    defer p.lock.unlock();
    var f: PaneFacts = .{};
    _ = vt.ghostty_terminal_get(p.term, vt.GHOSTTY_TERMINAL_DATA_SCROLLBACK_ROWS, &f.scrollback);
    _ = vt.ghostty_terminal_get(p.term, vt.GHOSTTY_TERMINAL_DATA_CURSOR_X, &f.x);
    _ = vt.ghostty_terminal_get(p.term, vt.GHOSTTY_TERMINAL_DATA_CURSOR_Y, &f.y);
    _ = vt.ghostty_terminal_get(p.term, vt.GHOSTTY_TERMINAL_DATA_ROWS, &f.rows);
    var insert: vt.GhosttyTerminalModeConfig = .{ .mode = vt.ghostty_mode_new(4, true), .value = false };
    var mouse: vt.GhosttyTerminalModeConfig = .{ .mode = vt.ghostty_mode_new(1000, false), .value = false };
    f.insert = vt.ghostty_terminal_get(p.term, vt.GHOSTTY_TERMINAL_DATA_MODE, &insert) == vt.GHOSTTY_SUCCESS and insert.value;
    f.mouse = vt.ghostty_terminal_get(p.term, vt.GHOSTTY_TERMINAL_DATA_MODE, &mouse) == vt.GHOSTTY_SUCCESS and mouse.value;
    return f;
}

/// The pane's text once nothing has changed it for a second (its program printed its prompt and
/// waits). The caller frees it.
fn waitQuiet(core: *Core, block: []const u8) ![]u8 {
    const gpa = testing.allocator;
    var last: ?[]u8 = null;
    var still: usize = 0;
    for (0..300) |_| {
        const seen = try core.paneCopy(gpa, block);
        const same = if (last) |l| std.mem.eql(u8, l, seen) else false;
        if (last) |l| gpa.free(l);
        last = seen;
        still = if (same) still + 1 else 0;
        if (still >= 10) return seen;
        try std.Io.sleep(testing.io, .fromMilliseconds(100), .awake);
    }
    if (last) |l| gpa.free(l);
    return error.NeverSettled;
}

test "resetTerminal (#647): offered once the server's terminal creator says reset, then sent for the pane under the method's own name" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try withTerminal(&recorder, me);
    defer core.destroy();
    // Bootstrap asked what the server makes blocks with. Until it answers, Reset Terminal is not offered.
    try expectResetOffered(&recorder, a, false);
    const asked = (try pendingId(core, .creators)) orelse return error.NoCreatorsRequest;
    const list = try lastQueued(core, creators_method);
    defer testing.allocator.free(list);
    try testing.expect(std.mem.endsWith(u8, list, "\"method\":\"" ++ creators_method ++ "\"}"));
    try answer(core, asked, creators_with_reset);
    try expectResetOffered(&recorder, a, true);

    // The pane of the selected session, the method's name, and nothing else.
    try commandFmt(core, "{{\"op\":\"resetTerminal\",\"block\":\"{s}\"}}", .{term_block});
    try expectRequest(core, reset_method, "{\"session_id\":\"session:a\",\"block_id\":\"block:t\"}");
    // The server reset its terminal: no error, and the item stays.
    try answer(core, (try pendingId(core, .reset_terminal)).?, "{}");
    try expectResetOffered(&recorder, a, true);
    try testing.expect((try pendingId(core, .reset_terminal)) == null);
    // A pane that is gone while its request was on its way closed: nothing is reported.
    try commandFmt(core, "{{\"op\":\"resetTerminal\",\"block\":\"{s}\"}}", .{term_block});
    try answerError(core, (try pendingId(core, .reset_terminal)).?, "not_found");
    try expectResetOffered(&recorder, a, true);
    try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
}

test "resetTerminal (#647): a server without the method, or too old for the request, has no Reset Terminal from then on" {
    for ([_][]const u8{ "method_not_found", "revision_too_low" }) |code| {
        var recorder: Recorder = .{};
        defer recorder.deinit();
        var arena: std.heap.ArenaAllocator = .init(testing.allocator);
        defer arena.deinit();
        const a = arena.allocator();
        const core = try resetOfferedCore(&recorder, a);
        defer core.destroy();
        try commandFmt(core, "{{\"op\":\"resetTerminal\",\"block\":\"{s}\"}}", .{term_block});
        try answerError(core, (try pendingId(core, .reset_terminal)).?, code);
        try expectResetOffered(&recorder, a, false);
        // Nothing is reported: the palette leaves the item out.
        try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    }
}

test "resetTerminal (#647): another refusal of the request is reported, and the item stays" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try resetOfferedCore(&recorder, a);
    defer core.destroy();
    try commandFmt(core, "{{\"op\":\"resetTerminal\",\"block\":\"{s}\"}}", .{term_block});
    try answerError(core, (try pendingId(core, .reset_terminal)).?, "conflict");
    try expectResetOffered(&recorder, a, true);
    try recorder.waitErrors(1, 1000);
    const err = try recorder.errorAt(a, 0);
    try testing.expectEqualStrings("conflict", err.code);
}

test "resetTerminal (#647): a server whose creator list names no reset, or that has no list, offers none" {
    for ([_][]const u8{ creators_without_reset, "{\"creators\":[]}", "{}" }) |creators| {
        var recorder: Recorder = .{};
        defer recorder.deinit();
        var arena: std.heap.ArenaAllocator = .init(testing.allocator);
        defer arena.deinit();
        const a = arena.allocator();
        const core = try withTerminal(&recorder, me);
        defer core.destroy();
        try answer(core, (try pendingId(core, .creators)).?, creators);
        try expectResetOffered(&recorder, a, false);
        try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    }
    {
        // An older server has no `block_creator.list` at all: no error, and nothing offered.
        var recorder: Recorder = .{};
        defer recorder.deinit();
        var arena: std.heap.ArenaAllocator = .init(testing.allocator);
        defer arena.deinit();
        const a = arena.allocator();
        const core = try withTerminal(&recorder, me);
        defer core.destroy();
        try answerError(core, (try pendingId(core, .creators)).?, "method_not_found");
        try expectResetOffered(&recorder, a, false);
        try testing.expectEqual(@as(usize, 0), recorder.errors.items.len);
    }
}

test "resetTerminal (#647): a link that ends offers nothing until the next bootstrap's list says so again" {
    var recorder: Recorder = .{};
    defer recorder.deinit();
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const core = try resetOfferedCore(&recorder, a);
    defer core.destroy();

    try reconnect(core, me);
    // Asked again on the new connection, and not offered until it answers.
    try expectResetOffered(&recorder, a, false);
    const asked = (try pendingId(core, .creators)) orelse return error.NoCreatorsRequest;
    try answer(core, asked, creators_without_reset);
    try expectResetOffered(&recorder, a, false);

    try reconnect(core, me);
    try answer(core, (try pendingId(core, .creators)).?, creators_with_reset);
    try expectResetOffered(&recorder, a, true);
}

test "resetTerminal (#647): an op without its block is unknown" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    try std.testing.expectEqualStrings("block:t", (try protocol.parseIntent(a, "{\"op\":\"resetTerminal\",\"block\":\"block:t\"}")).reset_terminal);
    try std.testing.expect(try protocol.parseIntent(a, "{\"op\":\"resetTerminal\"}") == .unknown);
}

test "terminalHasMethod (#647): reads the terminal creator's methods, and nothing else" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const with = try std.json.parseFromSliceLeaky(std.json.Value, a, creators_with_reset, .{});
    try std.testing.expect(protocol.terminalHasMethod(with, "reset"));
    try std.testing.expect(protocol.terminalHasMethod(with, "title"));
    try std.testing.expect(!protocol.terminalHasMethod(with, "write"));
    const without = try std.json.parseFromSliceLeaky(std.json.Value, a, creators_without_reset, .{});
    try std.testing.expect(!protocol.terminalHasMethod(without, "reset"));
    // Another creator's `reset` is not the terminal's; a method that is not an object is none.
    const elsewhere = try std.json.parseFromSliceLeaky(std.json.Value, a, "{\"creators\":[{\"name\":\"com.superlogical.fs\",\"api\":{\"methods\":{\"reset\":{}}}},{\"name\":\"com.superlogical.terminal\",\"api\":{\"methods\":{\"reset\":null}}}]}", .{});
    try std.testing.expect(!protocol.terminalHasMethod(elsewhere, "reset"));
    try std.testing.expect(!protocol.terminalHasMethod(.null, "reset"));
    try std.testing.expect(!protocol.terminalHasMethod(try std.json.parseFromSliceLeaky(std.json.Value, a, "{\"creators\":\"none\"}", .{}), "reset"));
}

/// Label prefix of the sessions the live test of #647 makes and destroys on a disposable server.
const qa_prefix = "velo-qa-647-";

test "live: Reset Terminal puts the modes back and clears the screen and the scrollback while the program goes on (#647)" {
    const url = try liveUrl();
    const gpa = testing.allocator;
    var arena: std.heap.ArenaAllocator = .init(gpa);
    defer arena.deinit();
    const a = arena.allocator();
    // Makes the session, guards every request by its label, and cleans up.
    var desk: Live = undefined;
    try desk.open(url);
    defer desk.close();
    desk.prefix = qa_prefix;
    try desk.sweep();
    const made = try desk.createLabelled(qa_prefix ++ "reset");
    defer desk.remove(made.session);

    var recorder: Recorder = .{};
    defer recorder.deinit();
    var gate: Gate = .{};
    const core = try Core.create(gpa, recorder.host(), gate.net(), 1);
    defer core.destroy();
    // Before `destroy`, which waits for a connect in progress.
    defer gate.set(false);
    core.command("{\"op\":\"fence\",\"prefix\":\"" ++ qa_prefix ++ "\"}");
    core.connect(url, null);
    core.selectSession(made.session);
    pin(core);
    try expectCoreOn(core, &desk, made.session);
    gate.set(true);
    _ = try expectLive(&recorder, a, .{ .session = made.session, .tabs = 1, .selected = true, .program = true });
    for (0..200) |_| {
        if (core.paneReady(made.block)) break;
        try std.Io.sleep(testing.io, .fromMilliseconds(100), .awake);
    } else return error.PaneNotReady;
    // The server's terminal creator gives `reset` (1.0.1 and 1.0.2-preview.1 do): Reset Terminal is offered.
    try expectResetOffered(&recorder, a, true);
    const shell = try shellPid(&desk, made.session, made.block);
    try std.testing.expect(shell != null);

    // The shell printed its first prompt and waits: typed earlier, the line is echoed by the
    // terminal itself and the starting shell never runs it (measured on 1.0.1).
    const first = try waitQuiet(core, made.block);
    gpa.free(first);
    for (0..300) |_| {
        const text = try core.paneCopy(gpa, made.block);
        defer gpa.free(text);
        if (text.len > 0) break;
        try std.Io.sleep(testing.io, .fromMilliseconds(100), .awake);
    } else return error.NoPrompt;

    // As after `cat` of a long file: more lines than the screen has rows, then the prompt on its
    // last row. A program also left two modes changed: insert mode and mouse reporting.
    _ = try desk.callOn(made.session, protocol.methods.terminalWrite, protocol.terminalWrite(gpa, made.session, made.block, "printf 'VELO-QA-647-SENTINEL\\n'; seq 1 60; printf '\\033[4h\\033[?1000h'\r"));
    const before = try waitQuiet(core, made.block);
    defer gpa.free(before);
    // The command ran: its output, not only the echoed line.
    try std.testing.expect(std.mem.indexOf(u8, before, "VELO-QA-647-SENTINEL\n1\n2\n3\n") != null);
    const facts = paneFacts(core, made.block);
    try std.testing.expect(facts.scrollback > 0);
    try std.testing.expectEqual(@as(u16, facts.rows - 1), facts.y);
    try std.testing.expect(facts.insert and facts.mouse);

    try liveCommand(core, &desk, made.session, "{{\"op\":\"resetTerminal\",\"block\":\"{s}\"}}", .{made.block});

    // The server puts its terminal back and sends the reset on the stream; the pane follows: the
    // scrollback that was there is gone, and so are the two modes the program left on.
    var after = paneFacts(core, made.block);
    for (0..100) |_| {
        after = paneFacts(core, made.block);
        if (after.scrollback == 0 and !after.insert and !after.mouse) break;
        try std.Io.sleep(testing.io, .fromMilliseconds(100), .awake);
    } else return error.NotReset;
    try std.testing.expectEqual(@as(u16, 0), after.x);
    try std.testing.expectEqual(@as(u16, 0), after.y);
    const empty = try waitQuiet(core, made.block);
    defer gpa.free(empty);
    try std.testing.expectEqualStrings("", empty);
    // The server's terminal is back at its modes' defaults too.
    const modes = try desk.callOn(made.session, "com.superlogical.terminal.modes", protocol.blockCall(gpa, made.session, made.block));
    for (model.items(model.get(modes, "modes"))) |m| {
        const number = model.int(model.get(m, "number")) orelse continue;
        if (number != 4 and number != 1000) continue;
        try std.testing.expect(!(model.boolean(model.get(m, "set")) orelse false));
    }
    // The program kept running: it is the same shell, and it answers on the empty screen.
    try std.testing.expectEqual(shell, try shellPid(&desk, made.session, made.block));
    _ = try desk.callOn(made.session, protocol.methods.terminalWrite, protocol.terminalWrite(gpa, made.session, made.block, "echo VELO-QA-$((647+1))-AFTER-RESET\r"));
    for (0..300) |_| {
        const text = try core.paneCopy(gpa, made.block);
        defer gpa.free(text);
        if (std.mem.indexOf(u8, text, "VELO-QA-648-AFTER-RESET") != null) break;
        try std.Io.sleep(testing.io, .fromMilliseconds(100), .awake);
    } else return error.ShellDidNotAnswer;
    try std.testing.expectEqual(@as(usize, 0), recorder.errorCount());
}

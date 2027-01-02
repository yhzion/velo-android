//! Host tests for the Model unit: `zig test native/src/rex/test_model.zig`.

const std = @import("std");
const json = std.json;
const testing = std.testing;
const model = @import("model.zig");
const protocol = @import("protocol.zig");
const float_move = @import("FloatMove.zig");
const StreamFilter = @import("StreamFilter.zig");
const block_keys = @import("BlockKeys.zig");

const welcome_json = @embedFile("testdata/welcome.json");
const bootstrap_json = @embedFile("testdata/bootstrap.json");
const events_jsonl = @embedFile("testdata/events.jsonl");
const view_json = @embedFile("testdata/view.json");
const view_floating_json = @embedFile("testdata/view_floating.json");
const stream_bin = @embedFile("testdata/stream.bin");

const session_id = "session:00000000-0000-7000-9000-000000000004";
const window_id = "window:00000000-0000-7000-a000-000000000006";
const block_a = "block:00000000-0000-7000-a000-000000000005";
/// The `idempotency_key` the builders are given here: 16 bytes in hex, as long as a key
/// the core makes (`protocol.create_key_len`).
const create_key = "0f1e2d3c4b5a69788796a5b4c3d2e1f0";
const block_b = "block:00000000-0000-7000-a000-000000000010";
const block_c = "block:00000000-0000-7000-9000-00000000000a";
const block_d = "block:00000000-0000-7000-a000-000000000008";

fn parseValue(arena: std.mem.Allocator, text: []const u8) !json.Value {
    return json.parseFromSliceLeaky(json.Value, arena, text, .{});
}

fn expectStr(v: json.Value, name: []const u8, expected: []const u8) !void {
    const got = model.str(model.get(v, name)) orelse {
        std.debug.print("missing string field '{s}'\n", .{name});
        return error.TestExpectedEqual;
    };
    try testing.expectEqualStrings(expected, got);
}

fn expectFields(v: json.Value, names: []const []const u8) !void {
    try testing.expect(v == .object);
    try testing.expectEqual(names.len, v.object.count());
    for (names) |name| {
        if (v.object.get(name) == null) {
            std.debug.print("missing field '{s}'\n", .{name});
            return error.TestExpectedEqual;
        }
    }
}

fn expectNum(v: ?json.Value, expected: f64) !void {
    try testing.expectApproxEqAbs(expected, model.num(v) orelse return error.TestExpectedEqual, 1e-6);
}

fn leafCount(layout: ?*const model.Layout) usize {
    const l = layout orelse return 0;
    return switch (l.*) {
        .block => 1,
        .split => |s| leafCount(s.first) + leafCount(s.second),
    };
}

// --- model.parseView ------------------------------------------------------------------

test "parseView: view.json split ids, directions, ratios and blocks" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    const view = try model.parseView(a, try parseValue(a, view_json));
    try testing.expectEqualStrings(session_id, view.session);
    try testing.expectEqualStrings("corelane-fixture", view.label);
    try testing.expectEqual(@as(i64, 9), view.revision);
    try testing.expectEqualStrings(window_id, view.active_window.?);
    try testing.expectEqual(@as(usize, 1), view.windows.len);

    const w = view.windows[0];
    try testing.expectEqualStrings(window_id, w.id);
    try testing.expectEqualStrings("Window 00000006", w.label);
    try testing.expectEqualStrings(block_a, w.focused.?);
    try testing.expectEqual(@as(?model.Id, null), w.zoomed);
    try testing.expectEqual(@as(usize, 0), w.floating.len);

    // horizontal root: [vertical: [horizontal: a | b] / c] | d
    const root = w.layout.?.split;
    try testing.expectEqualStrings("split:00000000-0000-7000-a000-000000000009", root.id);
    try testing.expectEqual(false, root.column);
    try testing.expectApproxEqAbs(@as(f32, 0.5), root.ratio, 1e-6);
    try testing.expectEqualStrings(block_d, root.second.block);

    const left = root.first.split;
    try testing.expectEqualStrings("split:00000000-0000-7000-8000-00000000000b", left.id);
    try testing.expectEqual(true, left.column);
    try testing.expectApproxEqAbs(@as(f32, 0.5), left.ratio, 1e-6);
    try testing.expectEqualStrings(block_c, left.second.block);

    const top = left.first.split;
    try testing.expectEqualStrings("split:00000000-0000-7000-b000-000000000011", top.id);
    try testing.expectEqual(false, top.column);
    try testing.expectApproxEqAbs(@as(f32, 0.5), top.ratio, 1e-6);
    try testing.expectEqualStrings(block_a, top.first.block);
    try testing.expectEqualStrings(block_b, top.second.block);

    try testing.expectEqual(@as(usize, 4), leafCount(w.layout));
    try testing.expectEqual(@as(usize, 4), w.blocks.len);
    for (w.blocks) |b| {
        try testing.expect(b.terminal);
        try testing.expectEqualStrings("shell", b.label);
        try testing.expectEqual(@as(?model.Id, null), b.owner);
    }
    try testing.expectEqualStrings(block_a, w.blocks[0].id);
}

test "parseView: view_floating.json yields one Floating with the layer bounds" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    const view = try model.parseView(a, try parseValue(a, view_floating_json));
    const w = view.windows[0];
    try testing.expectEqual(@as(usize, 1), w.floating.len);
    const f = w.floating[0];
    try testing.expectEqualStrings(block_d, f.block);
    try testing.expectEqualStrings("layer:00000000-0000-4000-8000-0000000000f1", f.layer);
    try testing.expectApproxEqAbs(@as(f32, 0.2), f.x, 1e-6);
    try testing.expectApproxEqAbs(@as(f32, 0.15), f.y, 1e-6);
    try testing.expectApproxEqAbs(@as(f32, 0.5), f.w, 1e-6);
    try testing.expectApproxEqAbs(@as(f32, 0.6), f.h, 1e-6);
    // The layer's box as the server gave it, not as a Float holds it: a move keeps this size.
    try testing.expectEqual([4]f64{ 0.2, 0.15, 0.5, 0.6 }, f.bounds.?);
    // A layer of one pane has no divider, so no layout of its own (#572).
    try testing.expectEqual(@as(usize, 0), w.floating_layouts.len);

    // The tiled layer holds the other three blocks; the floating one is not in the layout.
    try testing.expectEqual(@as(usize, 3), leafCount(w.layout));
    try testing.expectEqual(true, w.layout.?.split.column);
    try testing.expectEqual(false, w.layout.?.split.first.split.column);
    try testing.expectEqual(@as(usize, 4), w.blocks.len);
    try testing.expectEqual(@as(?model.Id, null), w.zoomed); // "zoomed_block_id": null
}

test "parseView: independent tiled and floating zoom fields and Velo's single focused zoom" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    // Independent offline inputs, not observations of a server applying zoom requests.
    // The first ID is what belongs behind the floats. Only the second reaches Window.zoomed.
    const layers = try parseValue(a,
        \\[{"kind":"tiled","layer_id":"base","layout":{"block_id":"t","rect":[0,0,1,1]},"blocks":[{"block_id":"t"}]},
        \\ {"kind":"floating","layer_id":"front","bounds":[0.1,0.2,0.5,0.4],"layout":{"block_id":"f","rect":[0.1,0.2,0.5,0.4]},"blocks":[{"block_id":"f"}]}]
    );
    const Case = struct { tiled: ?[]const u8, focused_zoom: ?[]const u8, focus: []const u8 };
    for ([_]Case{
        .{ .tiled = null, .focused_zoom = null, .focus = "t" },
        .{ .tiled = "t", .focused_zoom = "t", .focus = "t" },
        .{ .tiled = "t", .focused_zoom = null, .focus = "f" },
        .{ .tiled = "t", .focused_zoom = "f", .focus = "f" },
        .{ .tiled = null, .focused_zoom = "f", .focus = "f" },
        .{ .tiled = null, .focused_zoom = "t", .focus = "t" }, // older view
    }) |case| {
        const input = .{
            .window_id = "w",
            .focused_block_id = case.focus,
            .tiled_zoomed_block_id = case.tiled,
            .zoomed_block_id = case.focused_zoom,
            .layers = layers,
        };
        const text = try std.json.Stringify.valueAlloc(a, .{ .session_id = "s", .windows = .{input} }, .{ .emit_null_optional_fields = false });
        const raw = try parseValue(a, text);
        const window = model.items(model.get(raw, "windows"))[0];
        try testing.expectEqualDeep(case.tiled, model.str(model.get(window, "tiled_zoomed_block_id")));
        const view = try model.parseView(a, raw);
        const w = view.windows[0];
        try testing.expectEqualStrings(case.focus, w.focused.?);
        try testing.expectEqualDeep(case.focused_zoom, w.zoomed);
        try testing.expectEqualStrings("t", w.layout.?.block);
        try testing.expectEqualStrings("f", w.floating[0].block);
        try testing.expectEqual([4]f64{ 0.1, 0.2, 0.5, 0.4 }, w.floating[0].bounds.?);
        const state = try parseValue(a, try model.stateJson(a, .{
            .status = .connected,
            .server = "fixture",
            .sessions = &.{},
            .session = "s",
            .view = &view,
            .blocks = &.empty,
        }));
        const published = model.items(model.get(state, "windows"))[0];
        try testing.expectEqualDeep(case.focused_zoom, model.str(model.get(published, "zoomed")));
        try testing.expectEqual(@as(usize, 1), model.items(model.get(published, "floating")).len);
    }
    for ([_][]const u8{ "t", "f" }) |block| {
        for ([_]bool{ false, true }) |zoom| {
            const request = try parseValue(a, try protocol.zoomBlock(a, "s", block, zoom));
            try expectFields(request, &.{ "session_id", "block_id", "zoom" });
            try expectStr(request, "session_id", "s");
            try expectStr(request, "block_id", block);
            try testing.expect(model.boolean(model.get(request, "zoom")) == zoom);
        }
    }
}

test "parseView: minimized layers, split floating layers, owners, unknown values" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    const text =
        \\{"revision":3,"session_id":"session:s","windows":[
        \\ {"window_id":"window:w","zoomed_block_id":"block:t","layers":[
        \\  {"layer_id":"layer:t","kind":"tiled","bounds":[0,0,1,1],
        \\   "layout":{"rect":[0,0,1,1],"split":{"direction":"diagonal","ratio":0.25,
        \\     "before":{"rect":[0,0,0.25,1],"block_id":"block:t"},
        \\     "after":{"rect":[0.25,0,0.75,1],"block_id":"block:u"}}},
        \\   "blocks":[{"block_id":"block:t","creator_name":"com.superlogical.terminal","owner":"client:c"},
        \\             {"block_id":"block:u","label":"web","creator_name":"com.example.browser"}]},
        \\  {"layer_id":"layer:m","kind":"floating","state":"minimized","bounds":[0,0,0.5,0.5],
        \\   "layout":{"rect":[0,0,0.5,0.5],"block_id":"block:m"},"blocks":[{"block_id":"block:m"}]},
        \\  {"layer_id":"layer:f","kind":"popup","bounds":[0.1,0.1,0.8,0.4],
        \\   "layout":{"rect":[0.1,0.1,0.8,0.4],"split":{"direction":"horizontal","ratio":0.5,
        \\     "before":{"rect":[0.1,0.1,0.4,0.4],"block_id":"block:x"},
        \\     "after":{"rect":[0.5,0.1,0.4,0.4],"block_id":"block:y"}}},
        \\   "blocks":[{"block_id":"block:x"},{"block_id":"block:y"}]},
        \\  {"layer_id":"layer:e","kind":"floating","bounds":[0,0,1,1],"layout":null,"blocks":null}
        \\ ]}]}
    ;
    const view = try model.parseView(a, try parseValue(a, text));
    try testing.expectEqual(@as(?model.Id, null), view.active_window);
    try testing.expectEqualStrings("", view.label);
    const w = view.windows[0];
    try testing.expectEqualStrings("block:t", w.zoomed.?);
    try testing.expectEqual(@as(?model.Id, null), w.focused);

    // Unknown direction draws as horizontal.
    try testing.expectEqual(false, w.layout.?.split.column);
    try testing.expectApproxEqAbs(@as(f32, 0.25), w.layout.?.split.ratio, 1e-6);

    // Minimized layer skipped; unknown kind is floating; one Floating per leaf rect.
    try testing.expectEqual(@as(usize, 2), w.floating.len);
    try testing.expectEqualStrings("block:x", w.floating[0].block);
    try testing.expectEqualStrings("layer:f", w.floating[0].layer);
    try testing.expectApproxEqAbs(@as(f32, 0.4), w.floating[0].w, 1e-6);
    try testing.expectEqualStrings("block:y", w.floating[1].block);
    try testing.expectApproxEqAbs(@as(f32, 0.5), w.floating[1].x, 1e-6);
    // Both panes of the split carry their layer's box, not their own.
    for (w.floating) |f| try testing.expectEqual([4]f64{ 0.1, 0.1, 0.8, 0.4 }, f.bounds.?);
    // The split layer's tree goes along, for its divider (#572); the empty layer has none.
    try testing.expectEqual(@as(usize, 1), w.floating_layouts.len);
    try testing.expectEqualStrings("layer:f", w.floating_layouts[0].layer);
    const tree = w.floating_layouts[0].layout.split;
    try testing.expectEqual(false, tree.column);
    try testing.expectApproxEqAbs(@as(f32, 0.5), tree.ratio, 1e-6);
    try testing.expectEqualStrings("block:x", tree.first.block);
    try testing.expectEqualStrings("block:y", tree.second.block);

    try testing.expectEqual(@as(usize, 4), w.blocks.len);
    try testing.expect(w.blocks[0].terminal);
    try testing.expectEqualStrings("client:c", w.blocks[0].owner.?);
    try testing.expect(!w.blocks[1].terminal);
    try testing.expectEqualStrings("web", w.blocks[1].label);

    try testing.expectError(error.InvalidView, model.parseView(a, try parseValue(a, "[]")));
    try testing.expectError(error.InvalidView, model.parseView(a, try parseValue(a, "{\"revision\":1}")));
}

// --- model.stateJson ------------------------------------------------------------------

test "stateSnapshot: whole changed groups reconstruct the next state" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const view = try model.parseView(a, try parseValue(a, view_json));
    const old_label = view.windows[0].label;
    const escaped = "line\n\"},{\"blocks\":{},\\end";
    var infos: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    try infos.put(a, block_b, .{ .title = escaped });
    const base: model.UiState = .{
        .status = .connected,
        .server = "rex",
        .session = session_id,
        .sessions = &.{},
        .view = &view,
        .blocks = &.empty,
    };
    const previous = try model.stateSnapshot(testing.allocator, base);
    defer previous.deinit(testing.allocator);
    var scratch: std.ArrayList(u8) = .empty;
    defer scratch.deinit(testing.allocator);

    // Each bit independently changes one group. Include disjoint groups to exercise
    // joining fragments whose original neighbours are not in the patch.
    const groups = [_][]const []const u8{
        &.{ "status", "server", "account", "canTransferWindow", "canNewFloating", "canClearTerminal", "canResetTerminal", "canUploadToShellFolder", "undoCloseAvailable", "undoCloseId", "settledCloseId", "confirmedCloseId", "balanceNoticeId", "serverVersion", "controlApiRevision", "serverCommit", "serverApiRevision", "serverPlatform", "serverHostId", "serverInstanceId", "session", "window", "focused", "forwards" },
        &.{"sessions"},
        &.{"windows"},
        &.{"blocks"},
    };
    for (0..16) |mask| {
        var state = base;
        if (mask & 1 != 0) state.session = null;
        if (mask & 2 != 0) state.sessions = &.{.{ .id = session_id, .label = escaped }};
        view.windows[0].label = if (mask & 4 != 0) escaped else old_label;
        if (mask & 8 != 0) state.blocks = &infos;
        const current = try model.stateSnapshot(testing.allocator, state);
        defer current.deinit(testing.allocator);

        var no_memory = std.heap.FixedBufferAllocator.init(&.{});
        const fast_path = mask == 0 or mask == 15;
        const patch = try current.delta(previous, if (fast_path) no_memory.allocator() else testing.allocator, &scratch);
        if (mask == 0) {
            try testing.expect(patch == null);
            continue;
        }
        const text = patch orelse return error.TestExpectedEqual;
        if (mask == 15) {
            try testing.expect(text.ptr == current.text.ptr);
            try testing.expectEqual(current.text.len, text.len);
        } else {
            try testing.expect(text.ptr == scratch.items.ptr);
        }
        const change = try parseValue(a, text);
        try testing.expect(change == .object);
        var count: usize = 0;
        for (groups, 0..) |fields, i| {
            if (mask & (@as(usize, 1) << @intCast(i)) == 0) continue;
            count += fields.len;
            for (fields) |field| try testing.expect(change.object.contains(field));
        }
        try testing.expectEqual(count, change.object.count());
        if (mask & 1 != 0) try testing.expect(change.object.get("session").? == .null);

        var reconstructed = try parseValue(a, previous.text);
        var it = change.object.iterator();
        while (it.next()) |entry| try reconstructed.object.put(a, entry.key_ptr.*, entry.value_ptr.*);
        const expected = try parseValue(a, current.text);
        try testing.expectEqualStrings(try json.Stringify.valueAlloc(a, expected, .{}), try json.Stringify.valueAlloc(a, reconstructed, .{}));
    }
}

test "stateJson: view.json round-trips as the JSON UiState.kt decodes" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    const view = try model.parseView(a, try parseValue(a, view_json));
    var infos: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    try infos.put(a, block_b, .{ .title = "vim \"notes\"", .program = "vim", .cwd = "~/notes", .activity = .blocked, .since = at_1003 });
    const sessions = [_]model.Session{
        .{ .id = "session:other", .label = "work" },
        .{ .id = session_id, .label = "corelane-fixture" },
    };

    const text = try model.stateJson(testing.allocator, .{
        .status = .connected,
        .server = "rex.test.example",
        .account = "alice",
        .sessions = &sessions,
        .session = session_id,
        .view = &view,
        .blocks = &infos,
    });
    defer testing.allocator.free(text);

    const root = try parseValue(a, text);
    try expectFields(root, &.{ "status", "server", "account", "canTransferWindow", "canNewFloating", "canClearTerminal", "canResetTerminal", "canUploadToShellFolder", "undoCloseAvailable", "undoCloseId", "settledCloseId", "confirmedCloseId", "balanceNoticeId", "serverVersion", "controlApiRevision", "serverCommit", "serverApiRevision", "serverPlatform", "serverHostId", "serverInstanceId", "forwards", "sessions", "session", "windows", "window", "focused", "blocks" });
    try expectStr(root, "status", "connected");
    try expectStr(root, "server", "rex.test.example");
    try expectStr(root, "account", "alice");
    try expectStr(root, "session", session_id);
    try expectStr(root, "window", window_id);
    try expectStr(root, "focused", block_a);
    // No balance has been told of (#859).
    try expectNum(model.get(root, "balanceNoticeId"), 0);

    const s = model.items(model.get(root, "sessions"));
    try testing.expectEqual(@as(usize, 2), s.len);
    // No view is named for either session here: neither has `tabs`.
    try expectFields(s[0], &.{ "id", "label" });
    try expectFields(s[1], &.{ "id", "label" });
    try expectStr(s[1], "id", session_id);
    try expectStr(s[1], "label", "corelane-fixture");

    const windows = model.items(model.get(root, "windows"));
    try testing.expectEqual(@as(usize, 1), windows.len);
    try expectFields(windows[0], &.{ "id", "label", "glyph", "layout", "zoomed", "minimized", "floating" });
    try testing.expectEqual(false, model.boolean(model.get(windows[0], "minimized")).?);
    try expectStr(windows[0], "id", window_id);
    try expectStr(windows[0], "label", "Window 00000006");
    try testing.expect(model.get(windows[0], "zoomed").? == .null);
    try testing.expectEqual(@as(usize, 0), model.items(model.get(windows[0], "floating")).len);

    // "row" = Rex horizontal (side by side), "column" = Rex vertical.
    const layout = model.get(windows[0], "layout").?;
    try expectFields(layout, &.{ "dir", "ratio", "first", "second" });
    try expectStr(layout, "dir", "row");
    try expectNum(model.get(layout, "ratio"), 0.5);
    const second = model.get(layout, "second").?;
    try expectFields(second, &.{"block"});
    try expectStr(second, "block", block_d);
    const first = model.get(layout, "first").?;
    try expectStr(first, "dir", "column");
    try expectStr(model.get(first, "second").?, "block", block_c);
    const nested = model.get(first, "first").?;
    try expectStr(nested, "dir", "row");
    try expectStr(model.get(nested, "first").?, "block", block_a);
    try expectStr(model.get(nested, "second").?, "block", block_b);

    const blocks = model.get(root, "blocks").?;
    try testing.expectEqual(@as(usize, 4), blocks.object.count());
    const plain = blocks.object.get(block_a).?;
    try expectFields(plain, &.{ "glyph", "titleIsLabel", "title", "program", "cwd", "activity" });
    try testing.expect(model.get(plain, "glyph").? == .null);
    try expectStr(plain, "title", "shell"); // falls back to the label
    try expectStr(plain, "program", "");
    try expectStr(plain, "activity", "idle");
    const waiting = blocks.object.get(block_b).?;
    try expectStr(waiting, "title", "vim \"notes\""); // reported title
    try expectStr(waiting, "program", "vim");
    try expectStr(waiting, "cwd", "~/notes");
    try expectStr(waiting, "activity", "blocked");
    // Since when it waits; an idle block names no time.
    try expectFields(waiting, &.{ "icon", "glyph", "title", "program", "cwd", "activity", "since" });
    // Its program names it, as a tab's lead pane is named (#217).
    try expectStr(waiting, "icon", "vim");
    try expectStr(waiting, "glyph", "vim");
    try testing.expectEqual(@as(?i64, at_1003), model.int(model.get(waiting, "since")));
}

test "tildePath writes the home directory as ~ and leaves other paths alone" {
    var buf: [64]u8 = undefined;
    try testing.expectEqualStrings("~/src/app", model.tildePath(&buf, "/home/alice/src/app", "/home/alice"));
    try testing.expectEqualStrings("~", model.tildePath(&buf, "/home/alice", "/home/alice"));
    // Another account whose name starts the same way is not under this home.
    try testing.expectEqualStrings("/home/alice2/x", model.tildePath(&buf, "/home/alice2/x", "/home/alice"));
    try testing.expectEqualStrings("/etc", model.tildePath(&buf, "/etc", "/home/alice"));
    try testing.expectEqualStrings("/etc", model.tildePath(&buf, "/etc", ""));
    try testing.expectEqualStrings("/etc", model.tildePath(&buf, "/etc", "/"));
}

test "absolutePath reads a leading ~ as the home directory, the inverse of tildePath" {
    var buf: [64]u8 = undefined;
    try testing.expectEqualStrings("/home/alice/src/app", model.absolutePath(&buf, "~/src/app", "/home/alice").?);
    try testing.expectEqualStrings("/home/alice", model.absolutePath(&buf, "~", "/home/alice").?);
    var shown: [64]u8 = undefined;
    const tilde = model.tildePath(&shown, "/home/alice/src/app", "/home/alice");
    try testing.expectEqualStrings("/home/alice/src/app", model.absolutePath(&buf, tilde, "/home/alice").?);
    // A path that is already absolute goes as it is.
    try testing.expectEqualStrings("/etc", model.absolutePath(&buf, "/etc", "/home/alice").?);
    // Nothing the server can start in: no home, nothing to send, or `~` naming another account.
    try testing.expect(model.absolutePath(&buf, "~/src", "") == null);
    try testing.expect(model.absolutePath(&buf, "~/src", "relative") == null);
    try testing.expect(model.absolutePath(&buf, "", "/home/alice") == null);
    try testing.expect(model.absolutePath(&buf, "~root", "/home/alice") == null);
    // Too long for the buffer.
    try testing.expect(model.absolutePath(buf[0..8], "~/src/app", "/home/alice") == null);
}

test "reportedPath takes a plain path and decodes a file URL from a pwd answer" {
    try testing.expectEqualStrings("com.superlogical.terminal.pwd", protocol.methods.terminalPwd);
    var buf: [64]u8 = undefined;
    // A plain path is the answer itself.
    try testing.expectEqualStrings("/home/alice/notes", model.reportedPath(&buf, "/home/alice/notes").?);
    // A file URL, as OSC 7 reports one: the authority names the machine the shell runs on and
    // is skipped, and escapes are decoded.
    try testing.expectEqualStrings("/home/alice/notes", model.reportedPath(&buf, "file:///home/alice/notes").?);
    try testing.expectEqualStrings("/home/alice/my docs", model.reportedPath(&buf, "file://localhost/home/alice/my%20docs").?);
    try testing.expectEqualStrings("/home/alice/project", model.reportedPath(&buf, "file://workstation.local/home/alice/project").?);
    try testing.expectEqualStrings("/srv/a%b", model.reportedPath(&buf, "file:///srv/a%25b").?);
    // Nothing the server can start in: no report, another scheme, a URL without a path, a
    // relative path, a broken escape.
    try testing.expect(model.reportedPath(&buf, "") == null);
    try testing.expect(model.reportedPath(&buf, "file://elsewhere") == null);
    try testing.expect(model.reportedPath(&buf, "file://") == null);
    try testing.expect(model.reportedPath(&buf, "https://example.com/x") == null);
    try testing.expect(model.reportedPath(&buf, "relative/path") == null);
    try testing.expect(model.reportedPath(&buf, "file:///home/alice%2") == null);
    try testing.expect(model.reportedPath(&buf, "file:///home/alice%zz") == null);
    // A decoded URL too long for the buffer.
    try testing.expect(model.reportedPath(buf[0..8], "file:///home/alice/notes") == null);
}

/// 2026-11-20T10:03:00Z in epoch milliseconds.
const at_1003: i64 = 1795168980_000;

test "parseRfc3339Ms: Z, numeric offsets and fractions give the same instant in epoch milliseconds" {
    const parse = model.parseRfc3339Ms;
    try testing.expectEqual(@as(?i64, at_1003), parse("2026-11-20T10:03:00Z"));
    try testing.expectEqual(@as(?i64, at_1003), parse("2026-11-20t10:03:00z"));
    try testing.expectEqual(@as(?i64, at_1003), parse("2026-11-20 10:03:00+00:00"));
    // The same instant on other clocks, east and west of UTC and across midnight.
    try testing.expectEqual(@as(?i64, at_1003), parse("2026-11-20T19:03:00+09:00"));
    try testing.expectEqual(@as(?i64, at_1003), parse("2026-11-20T05:33:00-04:30"));
    try testing.expectEqual(@as(?i64, at_1003), parse("2026-11-21T00:03:00+14:00"));
    try testing.expectEqual(@as(?i64, at_1003), parse("2026-11-19T22:03:00-12:00"));
    // Fractions of any length are cut to milliseconds.
    try testing.expectEqual(@as(?i64, at_1003 + 500), parse("2026-11-20T10:03:00.5Z"));
    try testing.expectEqual(@as(?i64, at_1003 + 250), parse("2026-11-20T19:03:00.25+09:00"));
    try testing.expectEqual(@as(?i64, at_1003 + 7), parse("2026-11-20T10:03:00.007Z"));
    try testing.expectEqual(@as(?i64, at_1003 + 123), parse("2026-11-20T10:03:00.123456789Z"));
    try testing.expectEqual(@as(?i64, at_1003 + 999), parse("2026-11-20T10:03:00.9999-00:00"));
    // The calendar: the epoch, the second before it, a leap day and a leap second.
    try testing.expectEqual(@as(?i64, 0), parse("1970-01-01T00:00:00Z"));
    try testing.expectEqual(@as(?i64, -1000), parse("1969-12-31T23:59:59Z"));
    try testing.expectEqual(@as(?i64, 1709208000_000), parse("2024-02-29T12:00:00Z"));
    try testing.expectEqual(@as(?i64, 951782400_000), parse("2000-02-29T00:00:00Z"));
    try testing.expectEqual(@as(?i64, 1483228800_000), parse("2016-12-31T23:59:60Z"));
}

test "parseRfc3339Ms: what is not an RFC 3339 timestamp is no time" {
    for ([_][]const u8{
        "",
        "now",
        "1795168980000",
        "2026-11-20",
        "2026-11-20T10:03:00", // no offset: whose clock?
        "2026-11-20T10:03Z",
        "2026-11-20T10:03:00.Z",
        "2026-11-20T10:03:00.5",
        "2026-11-20T10:03:00+0900",
        "2026-11-20T10:03:00+09",
        "2026-11-20T10:03:00+24:00",
        "2026-11-20T10:03:00+09:60",
        "2026-11-20T10:03:00Zx",
        "2026-11-20T10:03:00ZZ",
        " 2026-11-20T10:03:00Z",
        "2026/11/20T10:03:00Z",
        "2026-11-20T10.03.00Z",
        "+026-11-20T10:03:00Z",
        "2_26-11-20T10:03:00Z",
        "2026-11-20T10:03:00.5_Z",
        "2026-11-20T10:03:00-0:30",
        "2026-1_-20T10:03:00Z",
        "2026-00-20T10:03:00Z",
        "2026-13-20T10:03:00Z",
        "2026-11-00T10:03:00Z",
        "2026-11-31T10:03:00Z",
        "2026-02-29T10:03:00Z", // not a leap year
        "1900-02-29T10:03:00Z", // nor this one
        "2026-11-20T24:00:00Z",
        "2026-11-20T10:60:00Z",
        "2026-11-20T10:03:61Z",
        "2026-11-20T23:59:60Z", // leap seconds occur at the end of a UTC month
    }) |text| {
        if (model.parseRfc3339Ms(text)) |ms| {
            std.debug.print("'{s}' was read as {d}\n", .{ text, ms });
            return error.TestExpectedEqual;
        }
    }
}

test "Activity.parse treats unknown and missing states as idle" {
    try testing.expectEqual(model.Activity.blocked, model.Activity.parse("blocked"));
    try testing.expectEqual(model.Activity.@"error", model.Activity.parse("error"));
    try testing.expectEqual(model.Activity.working, model.Activity.parse("working"));
    try testing.expectEqual(model.Activity.idle, model.Activity.parse("paused"));
    try testing.expectEqual(model.Activity.idle, model.Activity.parse(null));
}

test "stateJson: view_floating.json emits the floating entry and blocks map" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    const view = try model.parseView(a, try parseValue(a, view_floating_json));
    const infos: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    const text = try model.stateJson(testing.allocator, .{
        .status = .reconnecting,
        .server = "",
        .sessions = &.{},
        .session = session_id,
        .view = &view,
        .blocks = &infos,
    });
    defer testing.allocator.free(text);

    // Fractions print as the shortest decimal, not as widened f32 noise.
    try testing.expect(std.mem.find(u8, text, "\"x\":0.2,\"y\":0.15,\"w\":0.5,\"h\":0.6") != null);

    const root = try parseValue(a, text);
    try expectStr(root, "status", "reconnecting");
    const w = model.items(model.get(root, "windows"))[0];
    const layout = model.get(w, "layout").?;
    try expectStr(layout, "dir", "column");
    try expectStr(model.get(layout, "first").?, "dir", "row");

    const floating = model.items(model.get(w, "floating"));
    try testing.expectEqual(@as(usize, 1), floating.len);
    // Its layer, and no `box`: the layer's box is this pane's.
    try expectFields(floating[0], &.{ "block", "x", "y", "w", "h", "layer" });
    try expectStr(floating[0], "block", block_d);
    try expectStr(floating[0], "layer", "layer:00000000-0000-4000-8000-0000000000f1");
    try expectNum(model.get(floating[0], "x"), 0.2);
    try expectNum(model.get(floating[0], "y"), 0.15);
    try expectNum(model.get(floating[0], "w"), 0.5);
    try expectNum(model.get(floating[0], "h"), 0.6);

    const blocks = model.get(root, "blocks").?;
    try testing.expectEqual(@as(usize, 4), blocks.object.count());
    try testing.expect(blocks.object.get(block_d) != null);
}

test "stateJson: no view, every status, invalid UTF-8 and allocation failure" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const infos: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;

    inline for (.{ "idle", "connecting", "connected", "reconnecting", "error" }) |name| {
        const text = try model.stateJson(testing.allocator, .{
            .status = @field(model.Status, name),
            .server = "bad \xff name",
            .sessions = &.{},
            .session = null,
            .view = null,
            .blocks = &infos,
        });
        defer testing.allocator.free(text);
        const root = try parseValue(a, text);
        try expectStr(root, "status", name);
        try expectStr(root, "server", "bad \u{FFFD} name");
        try testing.expect(model.get(root, "session").? == .null);
        try testing.expect(model.get(root, "window").? == .null);
        try testing.expect(model.get(root, "focused").? == .null);
        try testing.expectEqual(@as(usize, 0), model.items(model.get(root, "windows")).len);
        try testing.expectEqual(@as(usize, 0), model.get(root, "blocks").?.object.count());
    }

    const view = try model.parseView(a, try parseValue(a, view_floating_json));
    try testing.checkAllAllocationFailures(testing.allocator, stateJsonOnce, .{ &view, &infos });
}

fn stateJsonOnce(gpa: std.mem.Allocator, view: *const model.View, infos: *const std.StringHashMapUnmanaged(model.BlockInfo)) !void {
    const text = try model.stateJson(gpa, .{
        .status = .connected,
        .server = "s",
        .sessions = &.{.{ .id = "session:x", .label = "x" }},
        .session = "session:x",
        .view = view,
        .blocks = infos,
    });
    gpa.free(text);
}

test "stateJson: every session lists its tabs with their lead block" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    // One tab with one shell.
    const one = try model.parseView(a, try parseValue(a,
        \\{"session_id":"session:one","label":"one","revision":3,"active_window_id":"window:1","windows":[
        \\{"window_id":"window:1","label":"Window 11111111","icon":"ssh","focused_block_id":"block:1","layers":[
        \\{"layer_id":"layer:1","kind":"tiled","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"block_id":"block:1"},
        \\"blocks":[{"block_id":"block:1","label":"shell","creator_name":"com.superlogical.terminal"}]}]}]}
    ));
    // Three tabs: a split with a floating pane (focus on the second block), the active
    // tab without a focused block, and a tab with no blocks at all.
    const three = try model.parseView(a, try parseValue(a,
        \\{"session_id":"session:three","label":"three","revision":8,"active_window_id":"window:b","windows":[
        \\{"window_id":"window:a","label":"editor","icon":"claude","focused_block_id":"block:a2","layers":[
        \\{"layer_id":"layer:a","kind":"tiled","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"split":{
        \\"split_id":"split:a","direction":"horizontal","ratio":0.5,
        \\"before":{"rect":[0,0,0.5,1],"block_id":"block:a1"},"after":{"rect":[0.5,0,0.5,1],"block_id":"block:a2"}}},
        \\"blocks":[{"block_id":"block:a1","label":"shell","creator_name":"com.superlogical.terminal"},
        \\{"block_id":"block:a2","label":"shell","creator_name":"com.superlogical.terminal"}]},
        \\{"layer_id":"layer:f","kind":"floating","bounds":[0.1,0.1,0.5,0.5],"layout":{"rect":[0.1,0.1,0.5,0.5],"block_id":"block:a3"},
        \\"blocks":[{"block_id":"block:a3","label":"shell","creator_name":"com.superlogical.terminal"}]}]},
        \\{"window_id":"window:b","label":"Window bbbbbbbb","icon":" ","layers":[
        \\{"layer_id":"layer:b","kind":"tiled","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"block_id":"block:b1"},
        \\"blocks":[{"block_id":"block:b1","label":"shell","creator_name":"com.superlogical.terminal"}]}]},
        \\{"window_id":"window:c","label":"empty","layers":[
        \\{"layer_id":"layer:c","kind":"tiled","bounds":[0,0,1,1],"layout":null,"blocks":[]}]},
        \\{"window_id":"window:d","label":"hidden","focused_block_id":"block:d1","layers":[
        \\{"layer_id":"layer:d","kind":"floating","state":"minimized","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"block_id":"block:d1"},
        \\"blocks":[{"block_id":"block:d1","label":"shell","creator_name":"com.superlogical.terminal"}]}]}]}
    ));
    // A session whose windows are known: it has none.
    const bare = try model.parseView(a, try parseValue(a,
        \\{"session_id":"session:bare","label":"bare","revision":1,"windows":[]}
    ));

    // `one` is the selected session: its blocks come from the panes. `three` is followed.
    var panes: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    // A time left over from a state that ended is not published with an idle block.
    try panes.put(a, "block:1", .{ .title = "alice@mac:~", .program = "zsh", .cwd = "~", .since = at_1003 });
    var leads: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    try leads.put(a, "block:a2", .{ .title = "claude", .program = "node", .cwd = "~/src/app", .activity = .blocked, .since = at_1003 });
    try leads.put(a, "block:b1", .{ .program = "/usr/bin/vim", .cwd = "/etc", .activity = .working });

    const sessions = [_]model.Session{
        .{ .id = "session:one", .label = "one", .view = &one },
        .{ .id = "session:three", .label = "three", .view = &three },
        .{ .id = "session:new", .label = "new" }, // its view has not arrived
        .{ .id = "session:bare", .label = "bare", .view = &bare },
    };
    const text = try model.stateJson(testing.allocator, .{
        .status = .connected,
        .server = "rex.test.example",
        .sessions = &sessions,
        .session = "session:one",
        .view = &one,
        .blocks = &panes,
        .leads = &leads,
    });
    defer testing.allocator.free(text);

    // The exact text of the selected session's entry: field names and their order.
    try testing.expect(std.mem.find(u8, text, "{\"id\":\"session:one\",\"label\":\"one\",\"tabs\":[" ++
        "{\"id\":\"window:1\",\"label\":\"Window 11111111\",\"icon\":\"ssh\",\"glyph\":null,\"panes\":1,\"terminalBlocks\":[\"block:1\"],\"active\":true,\"minimized\":false,\"block\":\"block:1\"," ++
        "\"title\":\"alice@mac:~\",\"program\":\"zsh\",\"cwd\":\"~\",\"activity\":\"idle\"}]}") != null);

    const root = try parseValue(a, text);
    const list = model.items(model.get(root, "sessions"));
    try testing.expectEqual(@as(usize, 4), list.len);
    for (list[0..2]) |s| try expectFields(s, &.{ "id", "label", "tabs" });
    try testing.expectEqual(@as(usize, 1), model.items(model.get(list[0], "tabs")).len);
    // Unknown windows: no `tabs` at all. Known and none: an empty list.
    try expectFields(list[2], &.{ "id", "label" });
    try expectFields(list[3], &.{ "id", "label", "tabs" });
    try testing.expect(model.get(list[3], "tabs").? == .array);
    try testing.expectEqual(@as(usize, 0), model.items(model.get(list[3], "tabs")).len);
    try testing.expect(std.mem.find(u8, text, "{\"id\":\"session:new\",\"label\":\"new\"}") != null);
    try testing.expect(std.mem.find(u8, text, "{\"id\":\"session:bare\",\"label\":\"bare\",\"tabs\":[]}") != null);

    const tabs = model.items(model.get(list[1], "tabs"));
    try testing.expectEqual(@as(usize, 4), tabs.len);
    const full = [_][]const u8{ "id", "label", "icon", "glyph", "panes", "terminalBlocks", "active", "minimized", "block", "title", "program", "cwd", "activity" };
    // A tab of a session that is not shown says how it places its panes (#506).
    const shape = [_][]const u8{ "layout", "zoomed", "floating" };

    // Window order; tiled and floating blocks both count; the lead is the focused block.
    try expectFields(tabs[0], &(full ++ shape ++ .{ "since", "others", "otherGlyphs" }));
    try expectStr(tabs[0], "id", "window:a");
    // Its other panes in layout order, the tiled one then the floating one: neither is known (#226).
    const others = model.items(model.get(tabs[0], "others"));
    try testing.expectEqual(@as(usize, 2), others.len);
    for (others) |o| try testing.expect(o == .null);
    try expectStr(tabs[0], "label", "editor");
    try expectStr(tabs[0], "icon", "claude");
    try expectStr(tabs[0], "glyph", "claude");
    try expectNum(model.get(tabs[0], "panes"), 3);
    try testing.expectEqual(false, model.boolean(model.get(tabs[0], "active")).?);
    try expectStr(tabs[0], "block", "block:a2");
    try expectStr(tabs[0], "title", "claude");
    try expectStr(tabs[0], "program", "node");
    try expectStr(tabs[0], "cwd", "~/src/app");
    try expectStr(tabs[0], "activity", "blocked");
    // `since` stands beside the state it times, as epoch milliseconds.
    try testing.expect(std.mem.find(u8, text, "\"activity\":\"blocked\",\"since\":1795168980000,") != null);

    // Without a focused block the lead is the first; without a title its label stands in.
    // Its program works and the server gave no time: `since` is left out.
    try expectFields(tabs[1], &(full ++ shape ++ .{"titleIsLabel"}));
    try expectStr(tabs[1], "id", "window:b");
    try expectStr(tabs[1], "icon", "vim");
    try expectStr(tabs[1], "glyph", "vim");
    try expectNum(model.get(tabs[1], "panes"), 1);
    try testing.expectEqual(true, model.boolean(model.get(tabs[1], "active")).?);
    try expectStr(tabs[1], "block", "block:b1");
    try expectStr(tabs[1], "title", "shell");
    try expectStr(tabs[1], "program", "/usr/bin/vim");
    try expectStr(tabs[1], "cwd", "/etc");
    try expectStr(tabs[1], "activity", "working");

    // A tab without blocks names no lead block.
    try expectFields(tabs[2], &(shape ++ .{ "id", "label", "glyph", "panes", "terminalBlocks", "active", "minimized", "title", "program", "cwd", "activity" }));
    try expectStr(tabs[2], "id", "window:c");
    try expectNum(model.get(tabs[2], "panes"), 0);
    try testing.expectEqual(false, model.boolean(model.get(tabs[2], "active")).?);
    try expectStr(tabs[2], "title", "");
    // Minimized layers are not counted: a tab with nothing else shows no pane and no lead.
    try expectFields(tabs[3], &(shape ++ .{ "id", "label", "glyph", "panes", "terminalBlocks", "active", "minimized", "title", "program", "cwd", "activity" }));
    try expectStr(tabs[3], "id", "window:d");
    try expectNum(model.get(tabs[3], "panes"), 0);
    try expectStr(tabs[3], "title", "");

    // The selected session's top-level fields agree with its tabs.
    try expectStr(root, "session", "session:one");
    try expectStr(root, "window", "window:1");
    try expectStr(root, "focused", "block:1");
    const top = model.get(root, "blocks").?.object.get("block:1").?;
    const tab = model.items(model.get(list[0], "tabs"))[0];
    const window = model.items(model.get(root, "windows"))[0];
    try expectStr(window, "id", "window:1");
    try expectStr(window, "label", "Window 11111111");
    try expectStr(window, "icon", "ssh");
    // This unrecognized window hint overrides the program only for the window and tab.
    try testing.expect(model.get(window, "glyph").? == .null);
    try testing.expect(model.get(tab, "glyph").? == .null);
    try expectStr(top, "glyph", "zsh");
    inline for (.{ "title", "program", "cwd", "activity" }) |name| try expectStr(top, name, model.str(model.get(tab, name)).?);
    // Blocks of the other sessions are not in `blocks`.
    try testing.expectEqual(@as(usize, 1), model.get(root, "blocks").?.object.count());
}

test "stateJson: minimized tells an empty tab, one whose panes are all minimized, a mixed one and a plain shell apart" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const shell = "\"creator_name\":\"com.superlogical.terminal\"";
    const text_view =
        \\{"session_id":"session:s","label":"s","revision":3,"active_window_id":"window:mixed","windows":[
        \\{"window_id":"window:empty","label":"empty","layers":[
        \\{"layer_id":"layer:e","kind":"tiled","bounds":[0,0,1,1],"layout":null,"blocks":[]}]},
        \\{"window_id":"window:hidden","label":"hidden","layers":[
        \\{"layer_id":"layer:h0","kind":"tiled","bounds":[0,0,1,1],"layout":null,"blocks":[]},
        \\{"layer_id":"layer:h1","kind":"floating","state":"minimized","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"block_id":"block:h1"},
        \\"blocks":[{"block_id":"block:h1","label":"shell",
    ++ shell ++
        \\}]}]},
        \\{"window_id":"window:mixed","label":"mixed","focused_block_id":"block:m1","layers":[
        \\{"layer_id":"layer:m0","kind":"tiled","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"block_id":"block:m1"},
        \\"blocks":[{"block_id":"block:m1","label":"shell",
    ++ shell ++
        \\}]},
        \\{"layer_id":"layer:m1","kind":"floating","state":"minimized","bounds":[0.1,0.1,0.5,0.5],"layout":{"rect":[0.1,0.1,0.5,0.5],"block_id":"block:m2"},
        \\"blocks":[{"block_id":"block:m2","label":"build",
    ++ shell ++
        \\}]},
        \\{"layer_id":"layer:m2","kind":"floating","state":"minimized","bounds":[0,0,1,1],"layout":null,"blocks":[]}]},
        \\{"window_id":"window:plain","label":"plain","layers":[
        \\{"layer_id":"layer:p0","kind":"tiled","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"block_id":"block:p1"},
        \\"blocks":[{"block_id":"block:p1","label":"shell",
    ++ shell ++
        \\}]},
        \\{"layer_id":"layer:p1","kind":"floating","state":"minimized","bounds":[0,0,1,1],"layout":null,"blocks":[]}]}]}
    ;
    const view = try model.parseView(a, try parseValue(a, text_view));
    try testing.expectEqual(false, view.windows[0].minimized);
    try testing.expectEqual(true, view.windows[1].minimized);
    try testing.expectEqual(true, view.windows[2].minimized);
    // A minimized layer that holds no block hides nothing.
    try testing.expectEqual(false, view.windows[3].minimized);

    var none: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    const Case = struct { id: []const u8, panes: f64, minimized: bool, block: ?[]const u8 };
    const cases = [_]Case{
        .{ .id = "window:empty", .panes = 0, .minimized = false, .block = null },
        .{ .id = "window:hidden", .panes = 0, .minimized = true, .block = null },
        // The visible shell is counted and leads; the program that runs unseen is flagged.
        .{ .id = "window:mixed", .panes = 1, .minimized = true, .block = "block:m1" },
        .{ .id = "window:plain", .panes = 1, .minimized = false, .block = "block:p1" },
    };
    // As the selected session, and as a followed one: the same tabs either way.
    for ([_]bool{ true, false }) |selected| {
        const sessions = [_]model.Session{.{ .id = "session:s", .label = "s", .view = &view }};
        const text = try model.stateJson(testing.allocator, .{
            .status = .connected,
            .server = "rex.test.example",
            .sessions = &sessions,
            .session = if (selected) "session:s" else null,
            .view = if (selected) &view else null,
            .blocks = &none,
            .leads = &none,
        });
        defer testing.allocator.free(text);
        const root = try parseValue(a, text);
        const tabs = model.items(model.get(model.items(model.get(root, "sessions"))[0], "tabs"));
        try testing.expectEqual(cases.len, tabs.len);
        for (cases, tabs) |want, tab| {
            try expectStr(tab, "id", want.id);
            try expectNum(model.get(tab, "panes"), want.panes);
            try testing.expect(model.get(tab, "minimized").? == .bool);
            try testing.expectEqual(want.minimized, model.boolean(model.get(tab, "minimized")).?);
            try testing.expectEqualStrings(want.block orelse "<none>", model.str(model.get(tab, "block")) orelse "<none>");
        }
        // The same value in both places: the tab and the selected session's window.
        const windows = model.items(model.get(root, "windows"));
        try testing.expectEqual(if (selected) cases.len else 0, windows.len);
        if (selected) for (windows, cases) |w, want| {
            try expectStr(w, "id", want.id);
            try testing.expectEqual(want.minimized, model.boolean(model.get(w, "minimized")).?);
        };
        if (selected) {
            // The mixed tab, as text: one pane, a hidden one, in both places.
            try testing.expect(std.mem.find(u8, text, "{\"id\":\"window:mixed\",\"label\":\"mixed\",\"glyph\":null,\"panes\":1,\"terminalBlocks\":[\"block:m1\",\"block:m2\"],\"active\":true,\"minimized\":true,\"block\":\"block:m1\",") != null);
            try testing.expect(std.mem.find(u8, text, "\"zoomed\":null,\"minimized\":true,\"minimizedBlocks\":[\"block:m2\"],\"minimizedLayers\":[[\"block:m2\"]],\"floating\":[]}") != null);
            // The drawing is as before: the hidden block is in no layout and no floating list,
            // but it is named in the blocks map.
            try testing.expect(model.get(root, "blocks").?.object.contains("block:m2"));
            try testing.expectEqual(@as(usize, 0), model.items(model.get(windows[2], "floating")).len);
        }
    }
}

test "stateJson: every minimized pane is named, grouped by layer, with its block info" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const view = try model.parseView(a, try parseValue(a,
        \\{"session_id":"session:s","label":"s","revision":3,"active_window_id":"w","windows":[
        \\{"window_id":"w","label":"w","focused_block_id":"a","layers":[
        \\{"layer_id":"layer:t","kind":"tiled","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"block_id":"a"},
        \\"blocks":[{"block_id":"a","title":"ta","creator_name":"com.superlogical.terminal"}]},
        \\{"layer_id":"layer:m1","kind":"floating","state":"minimized","bounds":[0.1,0.1,0.5,0.5],"layout":{"rect":[0.1,0.1,0.5,0.5],"block_id":"b"},
        \\"blocks":[{"block_id":"b","title":"tb","creator_name":"com.superlogical.terminal"}]},
        \\{"layer_id":"layer:m2","kind":"floating","state":"minimized","bounds":[0.1,0.1,0.5,0.5],"layout":{"rect":[0.1,0.1,0.5,0.5],"split":{"direction":"horizontal","ratio":0.5,
        \\"before":{"rect":[0.1,0.1,0.25,0.5],"block_id":"c"},"after":{"rect":[0.35,0.1,0.25,0.5],"block_id":"d"}}},
        \\"blocks":[{"block_id":"c","title":"tc"},{"block_id":"d","title":"td"}]}]}]}
    ));
    var none: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    const sessions = [_]model.Session{.{ .id = "session:s", .label = "s", .view = &view }};
    const text = try model.stateJson(testing.allocator, .{
        .status = .connected,
        .server = "rex.test.example",
        .sessions = &sessions,
        .session = "session:s",
        .view = &view,
        .blocks = &none,
        .leads = &none,
    });
    defer testing.allocator.free(text);
    const root = try parseValue(a, text);
    const w = model.items(model.get(root, "windows"))[0];
    try testing.expectEqual(true, model.boolean(model.get(w, "minimized")).?);
    const flat = model.items(model.get(w, "minimizedBlocks"));
    try testing.expectEqual(@as(usize, 3), flat.len);
    for ([_][]const u8{ "b", "c", "d" }, flat) |want, got| try testing.expectEqualStrings(want, model.str(got).?);
    const layers = model.items(model.get(w, "minimizedLayers"));
    try testing.expectEqual(@as(usize, 2), layers.len);
    const first = model.items(layers[0]);
    try testing.expectEqual(@as(usize, 1), first.len);
    try testing.expectEqualStrings("b", model.str(first[0]).?);
    const second = model.items(layers[1]);
    try testing.expectEqual(@as(usize, 2), second.len);
    try testing.expectEqualStrings("c", model.str(second[0]).?);
    try testing.expectEqualStrings("d", model.str(second[1]).?);
    const blocks = model.get(root, "blocks").?;
    try expectStr(model.get(blocks, "a").?, "title", "ta");
    try expectStr(model.get(blocks, "b").?, "title", "tb");
    try expectStr(model.get(blocks, "c").?, "title", "tc");
    try expectStr(model.get(blocks, "d").?, "title", "td");
    // A window with nothing minimized writes neither list.
    const lone = try model.parseView(a, try parseValue(a,
        \\{"session_id":"session:s","label":"s","revision":3,"windows":[
        \\{"window_id":"w","label":"w","layers":[
        \\{"layer_id":"layer:t","kind":"tiled","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"block_id":"a"},"blocks":[{"block_id":"a"}]}]}]}
    ));
    const plain = try model.stateJson(testing.allocator, .{
        .status = .connected,
        .server = "rex.test.example",
        .sessions = &.{},
        .session = "session:s",
        .view = &lone,
        .blocks = &none,
    });
    defer testing.allocator.free(plain);
    try testing.expect(std.mem.find(u8, plain, "minimizedBlocks") == null);
    try testing.expect(std.mem.find(u8, plain, "minimizedLayers") == null);
}

// --- protocol.parse -------------------------------------------------------------------

test "parse: welcome.json" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const msg = try protocol.parse(arena.allocator(), welcome_json);
    try testing.expectEqualStrings("client:00000000-0000-7000-b000-00000000000c", msg.welcome.client_id);
    try testing.expectEqualStrings("REDACTED", msg.welcome.reconnect_token);
    try testing.expectEqual(@as(?i64, 18), msg.welcome.api_revision);
}

test "parse: bootstrap.json response with the attached session view and data tickets" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    const msg = try protocol.parse(a, bootstrap_json);
    const r = msg.response;
    try testing.expectEqual(@as(u64, 1), r.id);
    try testing.expectEqual(@as(i64, 0), r.seq);
    try testing.expect(r.err == null);
    const payload = r.payload.?;

    const sessions = model.items(model.get(model.get(payload, "attach_all").?, "sessions"));
    try testing.expectEqual(@as(usize, 3), sessions.len);
    try expectStr(sessions[2], "session_id", session_id);
    try expectStr(sessions[2], "label", "corelane-fixture");
    try testing.expect(model.get(payload, "selected_session").? == .null);

    const attached = model.items(model.get(payload, "attached_sessions"));
    try testing.expectEqual(@as(usize, 1), attached.len);
    const view = try model.parseView(a, model.get(attached[0], "view").?);
    try testing.expectEqualStrings(session_id, view.session);
    try testing.expectEqual(@as(i64, 5), view.revision);
    try testing.expectEqual(@as(usize, 3), view.windows[0].blocks.len);
    try testing.expectEqual(@as(usize, 3), leafCount(view.windows[0].layout));
    try testing.expectEqual(false, view.windows[0].layout.?.split.column);
    try testing.expectEqual(true, view.windows[0].layout.?.split.first.split.column);

    const tickets = model.items(model.get(payload, "data_tickets"));
    try testing.expectEqual(@as(usize, 3), tickets.len);
    for (tickets, view.windows[0].blocks) |t, b| {
        try expectStr(t, "session_id", session_id);
        try expectStr(t, "block_id", b.id);
        try expectStr(t, "data_ref_id", "terminal");
        try expectStr(t, "subprotocol", "rex.data.terminal.v1");
        try testing.expect(model.str(model.get(t, "ticket")) != null);
    }
}

test "parse: every line of events.jsonl, session_event unwrapped" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    var lines = std.mem.tokenizeScalar(u8, events_jsonl, '\n');
    var count: i64 = 0;
    var view_changes: usize = 0;
    var block_events: usize = 0;
    while (lines.next()) |line| {
        count += 1;
        const msg = try protocol.parse(a, line);
        const ev = msg.event;
        try testing.expectEqual(count, ev.seq);
        try testing.expect(!std.mem.eql(u8, ev.kind, "session_event"));
        try testing.expect(std.mem.startsWith(u8, ev.session.?, "session:"));
        try testing.expect(ev.payload == .object);

        if (std.mem.eql(u8, ev.kind, "session_view_changed")) {
            view_changes += 1;
            try testing.expect(model.int(model.get(ev.payload, "revision")).? >= 6);
        } else if (std.mem.eql(u8, ev.kind, "block_event")) {
            block_events += 1;
            try expectStr(ev.payload, "creator_name", "com.superlogical.terminal");
            try expectStr(ev.payload, "name", "process_changed");
        }
        switch (count) {
            3 => {
                try testing.expectEqualStrings("session_label_changed", ev.kind);
                try testing.expectEqualStrings(session_id, ev.session.?);
                try expectStr(ev.payload, "label", "corelane-fixture2");
            },
            4 => {
                try testing.expectEqualStrings("session_view_changed", ev.kind);
                try testing.expectEqual(@as(i64, 6), model.int(model.get(ev.payload, "revision")).?);
            },
            11 => {
                try testing.expectEqualStrings("block_created", ev.kind);
                try expectStr(ev.payload, "block_id", block_b);
            },
            12 => try testing.expectEqualStrings("block_owner_changed", ev.kind),
            else => {},
        }
    }
    try testing.expectEqual(@as(i64, 36), count);
    try testing.expectEqual(@as(usize, 4), view_changes);
    try testing.expectEqual(@as(usize, 2), block_events);
}

test "parse: errors, server events, unknown types, copies out of the input" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    const failed = try protocol.parse(a,
        \\{"type":"response","id":"2","seq":7,"error":{"code":"not_found","message":"block not found","status":404}}
    );
    try testing.expectEqual(@as(u64, 2), failed.response.id);
    try testing.expectEqual(@as(i64, 7), failed.response.seq);
    try testing.expect(failed.response.payload == null);
    try testing.expectEqualStrings("not_found", failed.response.err.?.code);
    try testing.expectEqualStrings("block not found", failed.response.err.?.message);
    try testing.expectEqual(@as(i64, 404), failed.response.err.?.status);

    // A server-level event is not wrapped and names no session.
    const created = try protocol.parse(a,
        \\{"type":"event","seq":1,"payload":{"type":"session_created","payload":{"session":{"session_id":"session:n","label":"work"}}}}
    );
    try testing.expectEqualStrings("session_created", created.event.kind);
    try testing.expectEqual(@as(?model.Id, null), created.event.session);
    try expectStr(model.get(created.event.payload, "session").?, "label", "work");

    try testing.expect(try protocol.parse(a, "{\"type\":\"future\",\"x\":1}") == .other);
    try testing.expect(try protocol.parse(a, "{\"type\":\"response\",\"id\":\"abc\",\"seq\":0}") == .other);
    try testing.expectError(error.InvalidMessage, protocol.parse(a, "[1]"));
    try testing.expectError(error.UnsupportedProtocol, protocol.parse(a, "{\"type\":\"welcome\",\"protocol\":\"rex.control.v2\"}"));
    try testing.expect(std.meta.isError(protocol.parse(a, "{\"type\":")));

    // The WebSocket buffer is reused after recv(); results must not point into it.
    const buf = try testing.allocator.dupe(u8, welcome_json);
    const msg = try protocol.parse(a, buf);
    @memset(buf, 'x');
    testing.allocator.free(buf);
    try testing.expectEqualStrings("REDACTED", msg.welcome.reconnect_token);
}

// --- protocol builders ----------------------------------------------------------------

test "terminalFormat: area only for the live screen (#624)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    try testing.expectEqualStrings(
        \\{"session_id":"session:a","block_id":"block:a","args":{"trim":true,"max_bytes":100}}
    , try protocol.terminalFormat(a, "session:a", "block:a", 100, .all));
    try testing.expectEqualStrings(
        \\{"session_id":"session:a","block_id":"block:a","args":{"trim":true,"max_bytes":100,"area":{"from":{"tag":"active","x":0,"y":0}}}}
    , try protocol.terminalFormat(a, "session:a", "block:a", 100, .live_screen));
}

test "the announced revision is the one a block's host is told from, and what a block presents stays at its own (#1330)" {
    try testing.expectEqual(48, protocol.block_host_revision);
    try testing.expectEqual(47, protocol.block_ui_revision);
    try testing.expectEqual(protocol.block_host_revision, protocol.api_revision);
}

test "hello: under 512 bytes, announces the shipped api_revision (#624, #1220)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    // 37 for terminal.format's area (#624); window transfer still needs only 22.
    try testing.expectEqual(37, protocol.format_area_revision);
    try testing.expectEqual(22, protocol.transfer_revision);
    const plain = try protocol.hello(a, "0.1.0", null, null);
    try testing.expect(plain.len < 512);
    try testing.expect(std.mem.find(u8, plain, std.fmt.comptimePrint("\"api_revision\":{d}", .{protocol.api_revision})) != null);
    const root = try parseValue(a, plain);
    try expectFields(root, &.{ "type", "api_revision", "client" });
    try expectStr(root, "type", "hello");
    try testing.expectEqual(@as(i64, protocol.api_revision), model.int(model.get(root, "api_revision")).?);
    const client = model.get(root, "client").?;
    try expectFields(client, &.{ "kind", "platform", "name", "version" });
    try expectStr(client, "kind", "app");
    try expectStr(client, "platform", "other");
    try expectStr(client, "name", "Velo");
    try expectStr(client, "version", "0.1.0");

    const resumed = try protocol.hello(a, "0.1.0", "AAECAwQFBgcICQoLDA0ODw", null);
    try testing.expect(resumed.len < 512);
    try expectStr(try parseValue(a, resumed), "reconnect_token", "AAECAwQFBgcICQoLDA0ODw");

    // An absurd version is cut on a character boundary; the hello stays under the limit.
    var long_version: [801]u8 = undefined;
    long_version[0] = 'v';
    for (0..400) |i| long_version[1 + i * 2 ..][0..2].* = "\u{00e9}".*;
    const long = try protocol.hello(a, &long_version, "tok", null);
    try testing.expect(long.len < 512);
    const version = model.str(model.get(model.get(try parseValue(a, long), "client").?, "version")).?;
    try testing.expectEqual(@as(usize, 63), version.len);
    try testing.expect(std.unicode.utf8ValidateSlice(version));

    const huge_token: [500]u8 = @splat('t');
    try testing.expectError(error.HelloTooLarge, protocol.hello(a, "0.1.0", &huge_token, "tablet"));
}

test "hello: omitted labels preserve the unlabeled wire bytes" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const original = std.fmt.comptimePrint(
        \\{{"type":"hello","api_revision":{d},"reconnect_token":"resume","client":{{"kind":"app","platform":"other","name":"Velo","version":"fixture"}}}}
    , .{protocol.api_revision});
    const huge: [512]u8 = @splat('x');
    for ([_]?[]const u8{ null, "", "line\nbreak", "tab\there", "nul\x00here", "del\x7f", "c1\u{85}", "broken\xff", &huge }) |label| {
        try testing.expectEqualStrings(original, try protocol.hello(a, "fixture", "resume", label));
    }
}

test "hello: escaped label and reconnect token fit at 511 bytes, not 512" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const token = "fixture\\resume";
    const plain = try protocol.hello(a, "v", token, null);
    const prefix = "  reader \"A\"\\";
    const suffix = "📱";
    const sample = try protocol.hello(a, "v", token, prefix ++ suffix);
    var buf: [512]u8 = @splat('x');
    const padding = 511 - sample.len;
    @memcpy(buf[0..prefix.len], prefix);
    const end = prefix.len + padding + suffix.len;
    @memcpy(buf[end - suffix.len .. end], suffix);
    const fits = try protocol.hello(a, "v", token, buf[0..end]);
    try testing.expectEqual(@as(usize, 511), fits.len);
    const root = try parseValue(a, fits);
    try expectStr(root, "reconnect_token", token);
    try expectStr(model.get(root, "client").?, "label", buf[0..end]);

    // Move the four-byte character one byte later. Never send a partial prefix.
    buf[end - suffix.len] = 'x';
    @memcpy(buf[end + 1 - suffix.len .. end + 1], suffix);
    try testing.expectEqualStrings(plain, try protocol.hello(a, "v", token, buf[0 .. end + 1]));
}

test "client label: the node's first DNS label, else the device name as it is, else the model (#640)" {
    try testing.expectEqualStrings("velo-1", protocol.clientLabel("velo-1.tailnet.example.", "My phone", "Fixture Model").?);
    try testing.expectEqualStrings("velo", protocol.clientLabel("velo", "My phone", "Fixture Model").?);
    try testing.expectEqualStrings("bench-reader", protocol.clientLabel("bench-reader.", null, null).?);

    // No node, or one whose name has no label to send: the device name is sent as it is, spaces included.
    for ([_]?[]const u8{ null, "", ".tailnet.example.", "   .velo" }) |node| {
        try testing.expectEqualStrings("  My phone  ", protocol.clientLabel(node, "  My phone  ", "Fixture Model").?);
    }

    // A device name that is missing or blank: the model.
    for ([_]?[]const u8{ null, "", "   ", "\u{00a0}" }) |device| {
        try testing.expectEqualStrings("Fixture Model", protocol.clientLabel(null, device, "Fixture Model").?);
    }

    // A name a hello cannot carry is passed over like a blank one, where the hello would carry no label at all.
    const huge: [512]u8 = @splat('x');
    for ([_][]const u8{ "line\nbreak", "tab\there", "nul\x00here", "del\x7f", "c1\u{85}", "broken\xff", &huge }) |bad| {
        try testing.expectEqualStrings("Fixture Model", protocol.clientLabel(null, bad, "Fixture Model").?);
        try testing.expectEqualStrings("My phone", protocol.clientLabel(bad, "My phone", "Fixture Model").?);
    }

    // Nothing that can be carried: no label.
    try testing.expect(protocol.clientLabel(null, null, null) == null);
    try testing.expect(protocol.clientLabel("line\nbreak", "", " \u{00a0}") == null);
}

test "request: string id, method, raw payload" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    const text = try protocol.request(a, 7, protocol.methods.sessionView, try protocol.sessionView(a, session_id));
    try testing.expectEqualStrings(
        "{\"type\":\"request\",\"id\":\"7\",\"method\":\"session.view\",\"payload\":{\"session_id\":\"" ++ session_id ++ "\"}}",
        text,
    );
    const bare = try parseValue(a, try protocol.request(a, std.math.maxInt(u64), "server.status", ""));
    try expectFields(bare, &.{ "type", "id", "method" });
    try expectStr(bare, "id", "18446744073709551615");
}

test "payload builders: documented field names" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    {
        const p = try parseValue(a, try protocol.bootstrap(a, .{ .sessions = &.{session_id} }));
        try expectFields(p, &.{ "event_scope", "attach_session_ids", "data_tickets" });
        // `all`: the block events of the sessions the core does not show arrive too.
        try expectStr(p, "event_scope", "all");
        const ids = model.items(model.get(p, "attach_session_ids"));
        try testing.expectEqual(@as(usize, 1), ids.len);
        try testing.expectEqualStrings(session_id, ids[0].string);
        // Every session the core knows, in the order given (#505).
        const several = try protocol.bootstrap(a, .{ .sessions = &.{ "session:b", "session:a", "session:c" } });
        try testing.expect(std.mem.find(u8, several, "\"attach_session_ids\":[\"session:b\",\"session:a\",\"session:c\"]") != null);
        const tickets = model.items(model.get(p, "data_tickets"));
        try testing.expectEqual(@as(usize, 1), tickets.len);
        try expectFields(tickets[0], &.{ "creator_name", "data_ref_id", "subprotocol" });
        try expectStr(tickets[0], "creator_name", "com.superlogical.terminal");
        try expectStr(tickets[0], "data_ref_id", "terminal");
        try expectStr(tickets[0], "subprotocol", "rex.data.terminal.v1");

        // No session named: the server picks one (selected_session).
        const auto = try parseValue(a, try protocol.bootstrap(a, .pick));
        try expectFields(auto, &.{ "event_scope", "data_tickets" });

        // An empty list attaches none.
        const none = try protocol.bootstrap(a, .none);
        try testing.expect(std.mem.find(u8, none, "\"attach_session_ids\":[]") != null);
        const parsed = try parseValue(a, none);
        try expectFields(parsed, &.{ "event_scope", "attach_session_ids", "data_tickets" });
        try testing.expectEqual(@as(usize, 0), model.items(model.get(parsed, "attach_session_ids")).len);
    }
    {
        const p = try parseValue(a, try protocol.sessionView(a, session_id));
        try expectFields(p, &.{"session_id"});
        try expectStr(p, "session_id", session_id);
    }
    {
        const p = try parseValue(a, try protocol.dataConnect(a, session_id, block_a));
        try expectFields(p, &.{ "session_id", "block_id", "data_ref_id", "subprotocol" });
        try expectStr(p, "session_id", session_id);
        try expectStr(p, "block_id", block_a);
        try expectStr(p, "data_ref_id", "terminal");
        try expectStr(p, "subprotocol", "rex.data.terminal.v1");
    }
    inline for (.{
        .{ .left, "horizontal", "before" }, .{ .right, "horizontal", "after" },
        .{ .above, "vertical", "before" },  .{ .below, "vertical", "after" },
    }) |case| {
        const p = try parseValue(a, try protocol.newSplit(a, session_id, null, block_a, case[0], null, create_key));
        try expectFields(p, &.{ "session_id", "anchor_id", "direction", "side", "idempotency_key", "layout", "focus" });
        try expectStr(p, "session_id", session_id);
        try expectStr(p, "anchor_id", block_a);
        try expectStr(p, "direction", case[1]);
        try expectStr(p, "side", case[2]);
        try expectStr(p, "idempotency_key", create_key);
        try testing.expectEqual(true, model.boolean(model.get(p, "focus")).?);
        const block = model.get(model.get(p, "layout").?, "block").?;
        try expectFields(block, &.{"flavor"});
        try expectStr(block, "flavor", "com.superlogical.terminal.shell");
    }
    {
        // With a directory the shell starts there, keeping session, anchor, direction and side.
        const with_cwd = try protocol.newSplit(a, session_id, null, block_a, .below, "/tmp", create_key);
        try testing.expectEqualStrings(
            "{\"session_id\":\"" ++ session_id ++ "\",\"anchor_id\":\"" ++ block_a ++
                "\",\"direction\":\"vertical\",\"side\":\"after\"," ++
                "\"idempotency_key\":\"" ++ create_key ++ "\"," ++
                "\"layout\":{\"block\":{\"flavor\":\"com.superlogical.terminal.shell\",\"options\":{\"cwd\":\"/tmp\"}}},\"focus\":true}",
            with_cwd,
        );
        const p = try parseValue(a, with_cwd);
        try expectFields(p, &.{ "session_id", "anchor_id", "direction", "side", "idempotency_key", "layout", "focus" });
        const block = model.get(model.get(p, "layout").?, "block").?;
        try expectFields(block, &.{ "flavor", "options" });
        try expectStr(block, "flavor", "com.superlogical.terminal.shell");
        try expectStr(model.get(block, "options").?, "cwd", "/tmp");
        // Without a directory the payload is byte for byte the plain form.
        try testing.expectEqualStrings(
            "{\"session_id\":\"" ++ session_id ++ "\",\"anchor_id\":\"" ++ block_a ++
                "\",\"direction\":\"vertical\",\"side\":\"after\"," ++
                "\"idempotency_key\":\"" ++ create_key ++ "\"," ++
                "\"layout\":{\"block\":{\"flavor\":\"com.superlogical.terminal.shell\"}},\"focus\":true}",
            try protocol.newSplit(a, session_id, null, block_a, .below, null, create_key),
        );
    }
    {
        const p = try parseValue(a, try protocol.floatBlock(a, session_id, block_a, float_move.floated));
        try expectFields(p, &.{ "session_id", "block_id", "bounds" });
        try expectStr(p, "block_id", block_a);
        const bounds = model.items(model.get(p, "bounds"));
        try testing.expectEqual(@as(usize, 4), bounds.len);
        for (bounds, [_]f64{ 0.15, 0.15, 0.7, 0.7 }) |got, want| try expectNum(got, want);
    }
    {
        // A pane torn off to a place (#573): the bounds as given, each the shortest decimal of its double.
        const text = try protocol.floatBlock(a, session_id, block_a, .{ 0.3, 0.021804, 0.7, 0.7 });
        try testing.expect(std.mem.indexOf(u8, text, "\"bounds\":[0.3,0.021804,0.7,0.7]") != null);
        const end = try protocol.floatBlock(a, session_id, block_a, float_move.tornTo(1, 0));
        try testing.expect(std.mem.indexOf(u8, end, "\"bounds\":[0.30000000000000004,0,0.7,0.7]") != null);
    }
    {
        const text = try protocol.resizeLayer(a, session_id, "layer:f", .{ 0.1, 0.30000000000000004, 1.0 / 3.0, 0.7 });
        // Each number is the shortest decimal that reads back as the same double.
        try testing.expect(std.mem.endsWith(u8, text, "\"bounds\":[0.1,0.30000000000000004,0.3333333333333333,0.7]}"));
        const p = try parseValue(a, text);
        try expectFields(p, &.{ "session_id", "layer_id", "bounds" });
        try expectStr(p, "session_id", session_id);
        try expectStr(p, "layer_id", "layer:f");
    }
    {
        const p = try parseValue(a, try protocol.moveBlock(a, session_id, block_a, block_b));
        try expectFields(p, &.{ "session_id", "block_id", "anchor_block_id", "direction", "side" });
        try expectStr(p, "block_id", block_a);
        try expectStr(p, "anchor_block_id", block_b);
        try expectStr(p, "direction", "horizontal");
        try expectStr(p, "side", "after");
    }
    inline for (.{ true, false }) |zoom| {
        const p = try parseValue(a, try protocol.zoomBlock(a, session_id, block_a, zoom));
        try expectFields(p, &.{ "session_id", "block_id", "zoom" });
        try expectStr(p, "block_id", block_a);
        try testing.expectEqual(zoom, model.boolean(model.get(p, "zoom")).?);
    }
    {
        const p = try parseValue(a, try protocol.closeBlock(a, session_id, block_a));
        try expectFields(p, &.{ "session_id", "block_id", "keep_last" });
        try expectStr(p, "block_id", block_a);
        try testing.expectEqual(true, model.boolean(model.get(p, "keep_last")).?);
    }
    {
        const p = try parseValue(a, try protocol.focusBlock(a, session_id, block_a));
        try expectFields(p, &.{ "session_id", "block_id" });
        try expectStr(p, "session_id", session_id);
        try expectStr(p, "block_id", block_a);
    }
    {
        const p = try parseValue(a, try protocol.newWindow(a, session_id, null, create_key));
        try expectFields(p, &.{ "session_id", "idempotency_key", "layout", "focus" });
        const block = model.get(model.get(p, "layout").?, "block").?;
        try expectFields(block, &.{"flavor"});
        try expectStr(block, "flavor", "com.superlogical.terminal.shell");
        try testing.expectEqual(true, model.boolean(model.get(p, "focus")).?);
    }
    {
        // With a directory the shell starts there; the server takes an absolute path only.
        const p = try parseValue(a, try protocol.newWindow(a, session_id, "/srv/app", create_key));
        const block = model.get(model.get(p, "layout").?, "block").?;
        try expectFields(block, &.{ "flavor", "options" });
        try expectStr(model.get(block, "options").?, "cwd", "/srv/app");
        try testing.expectEqual(true, model.boolean(model.get(p, "focus")).?);
    }
    {
        const p = try parseValue(a, try protocol.createSession(a, "work", null, create_key));
        try expectFields(p, &.{ "label", "idempotency_key", "initial_windows" });
        try expectStr(p, "label", "work");
        const windows = model.items(model.get(p, "initial_windows"));
        try testing.expectEqual(@as(usize, 1), windows.len);
        const layout = model.get(windows[0], "layout").?;
        try expectStr(model.get(layout, "block").?, "flavor", "com.superlogical.terminal.shell");
    }
    {
        // No label: the server picks the name; the shell window is still requested.
        const p = try parseValue(a, try protocol.createSession(a, null, null, create_key));
        try expectFields(p, &.{ "idempotency_key", "initial_windows" });
        try testing.expectEqual(@as(usize, 1), model.items(model.get(p, "initial_windows")).len);
    }
    {
        // Without a folder the request is, byte for byte, the one before there was a Default folder (#1335).
        try testing.expectEqualStrings(
            "{\"label\":\"work\",\"idempotency_key\":\"" ++ create_key ++
                "\",\"initial_windows\":[{\"layout\":{\"block\":{\"flavor\":\"com.superlogical.terminal.shell\"}}}]}",
            try protocol.createSession(a, "work", null, create_key),
        );
        // With one the session's shell starts there, in the options a new tab's block has. A folder is
        // written as it was typed: the root, a space, quotes, backslashes, letters outside ASCII.
        const Folder = struct { typed: []const u8, written: []const u8 };
        for ([_]Folder{
            .{ .typed = "/srv/work", .written = "/srv/work" },
            .{ .typed = "/", .written = "/" },
            .{ .typed = "/srv/my folder", .written = "/srv/my folder" },
            .{ .typed = "/srv/a\"b\\c/한글", .written = "/srv/a\\\"b\\\\c/한글" },
            .{ .typed = "C:\\Users\\me\\src", .written = "C:\\\\Users\\\\me\\\\src" },
        }) |folder| for ([_]?[]const u8{ null, "work" }) |label| try testing.expectEqualStrings(
            try std.mem.concat(a, u8, &.{
                "{",
                if (label == null) "" else "\"label\":\"work\",",
                "\"idempotency_key\":\"" ++ create_key ++
                    "\",\"initial_windows\":[{\"layout\":{\"block\":{\"flavor\":\"com.superlogical.terminal.shell\",\"options\":{\"cwd\":\"",
                folder.written,
                "\"}}}}]}",
            }),
            try protocol.createSession(a, label, folder.typed, create_key),
        );
    }
    {
        const p = try parseValue(a, try protocol.focusWindow(a, session_id, window_id));
        try expectFields(p, &.{ "session_id", "window_id" });
        try expectStr(p, "window_id", window_id);
    }
    {
        const typed = "echo \"hi\"\r\x1b[A \u{d55c}\u{ae00}\n";
        const p = try parseValue(a, try protocol.terminalWrite(a, session_id, block_a, typed));
        try expectFields(p, &.{ "session_id", "block_id", "args" });
        try expectStr(p, "session_id", session_id);
        try expectStr(p, "block_id", block_a);
        try expectFields(model.get(p, "args").?, &.{"data"});
        try expectStr(model.get(p, "args").?, "data", typed);
    }
    {
        // Exact text: the requests that close and rename.
        try testing.expectEqualStrings(
            "{\"session_id\":\"" ++ session_id ++ "\",\"window_id\":\"" ++ window_id ++ "\"}",
            try protocol.closeWindow(a, session_id, window_id),
        );
        try testing.expectEqualStrings("{\"session_id\":\"" ++ session_id ++ "\"}", try protocol.destroySession(a, session_id));
        try testing.expectEqualStrings(
            "{\"session_id\":\"" ++ session_id ++ "\",\"label\":\"work \\\"2\\\"\"}",
            try protocol.setSessionLabel(a, session_id, "work \"2\""),
        );
        try testing.expectEqualStrings(
            "{\"session_id\":\"" ++ session_id ++ "\",\"window_id\":\"" ++ window_id ++ "\",\"label\":\"logs\"}",
            try protocol.setWindowLabel(a, session_id, window_id, "logs"),
        );
        // An empty label is sent as is: the server restores its own name.
        try testing.expectEqualStrings(
            "{\"session_id\":\"" ++ session_id ++ "\",\"window_id\":\"" ++ window_id ++ "\",\"label\":\"\"}",
            try protocol.setWindowLabel(a, session_id, window_id, ""),
        );
        // A session moves before another, or to the end with no `before_session_id`.
        try testing.expectEqualStrings(
            "{\"session_id\":\"" ++ session_id ++ "\",\"before_session_id\":\"session:b\"}",
            try protocol.moveSession(a, session_id, "session:b"),
        );
        try testing.expectEqualStrings("{\"session_id\":\"" ++ session_id ++ "\"}", try protocol.moveSession(a, session_id, null));
    }
    {
        // Exact text: the server reads these names, and `mode` must be `take`.
        try testing.expectEqualStrings(
            "{\"session_id\":\"" ++ session_id ++ "\",\"block_ids\":[\"" ++ block_a ++ "\"],\"mode\":\"take\"}",
            try protocol.ownBlock(a, session_id, block_a),
        );
        try testing.expectEqualStrings(
            "{\"session_id\":\"" ++ session_id ++ "\",\"block_id\":\"" ++ block_a ++
                "\",\"args\":{\"columns\":100,\"rows\":30,\"cell_width_px\":17,\"cell_height_px\":34}}",
            try protocol.terminalResize(a, session_id, block_a, 100, 30, 17, 34),
        );
        // The server refuses 0 for any of the four: the smallest request is 1.
        const least = try parseValue(a, try protocol.terminalResize(a, session_id, block_a, 0, 0, 0, 0));
        const args = model.get(least, "args").?;
        try expectFields(args, &.{ "columns", "rows", "cell_width_px", "cell_height_px" });
        inline for (.{ "columns", "rows", "cell_width_px", "cell_height_px" }) |name| try expectNum(model.get(args, name), 1);
        const most = try parseValue(a, try protocol.terminalResize(a, session_id, block_a, 65535, 65535, 65535, 65535));
        try expectNum(model.get(model.get(most, "args").?, "columns"), 65535);
    }

    try testing.expectEqualStrings("session.bootstrap", protocol.methods.bootstrap);
    try testing.expectEqualStrings("session.view", protocol.methods.sessionView);
    try testing.expectEqualStrings("data.connect", protocol.methods.dataConnect);
    try testing.expectEqualStrings("session.new_split", protocol.methods.newSplit);
    try testing.expectEqualStrings("session.float_block", protocol.methods.floatBlock);
    try testing.expectEqualStrings("session.resize_layer", protocol.methods.resizeLayer);
    try testing.expectEqualStrings("session.move_block", protocol.methods.moveBlock);
    try testing.expectEqualStrings("session.zoom_block", protocol.methods.zoomBlock);
    try testing.expectEqualStrings("block.close", protocol.methods.closeBlock);
    try testing.expectEqualStrings("session.focus_block", protocol.methods.focusBlock);
    try testing.expectEqualStrings("session.new_window", protocol.methods.newWindow);
    try testing.expectEqualStrings("session.focus_window", protocol.methods.focusWindow);
    try testing.expectEqualStrings("session.close_window", protocol.methods.closeWindow);
    try testing.expectEqualStrings("session.destroy", protocol.methods.destroySession);
    try testing.expectEqualStrings("session.set_label", protocol.methods.setSessionLabel);
    try testing.expectEqualStrings("session.set_window_label", protocol.methods.setWindowLabel);
    try testing.expectEqualStrings("com.superlogical.terminal.title", protocol.methods.terminalTitle);
    try testing.expectEqualStrings("session.create", protocol.methods.createSession);
    try testing.expectEqualStrings("com.superlogical.terminal.write", protocol.methods.terminalWrite);
    try testing.expectEqualStrings("session.own_block", protocol.methods.ownBlock);
    try testing.expectEqualStrings("com.superlogical.terminal.resize", protocol.methods.terminalResize);
}

test "builders survive allocation failure without leaking" {
    try testing.checkAllAllocationFailures(testing.allocator, buildAll, .{});
}

fn buildAll(gpa: std.mem.Allocator) !void {
    const payload = try protocol.newSplit(gpa, session_id, null, block_a, .below, "/tmp", create_key);
    defer gpa.free(payload);
    const req = try protocol.request(gpa, 3, protocol.methods.newSplit, payload);
    defer gpa.free(req);
    const hello = try protocol.hello(gpa, "0.1.0", "token", "fixture");
    defer gpa.free(hello);
    const typed: [600]u8 = @splat('x');
    const write = try protocol.terminalWrite(gpa, session_id, block_a, &typed);
    defer gpa.free(write);
    const boot = try protocol.bootstrap(gpa, .{ .sessions = &.{session_id} });
    defer gpa.free(boot);
    const create = try protocol.createSession(gpa, "work", null, create_key);
    defer gpa.free(create);
    const close = try protocol.closeWindow(gpa, session_id, window_id);
    defer gpa.free(close);
    const destroy = try protocol.destroySession(gpa, session_id);
    defer gpa.free(destroy);
    const relabel = try protocol.setSessionLabel(gpa, session_id, "work");
    defer gpa.free(relabel);
    const retitle = try protocol.setWindowLabel(gpa, session_id, window_id, "logs");
    defer gpa.free(retitle);
    const own = try protocol.ownBlock(gpa, session_id, block_a);
    defer gpa.free(own);
    const resize = try protocol.terminalResize(gpa, session_id, block_a, 100, 30, 17, 34);
    defer gpa.free(resize);
    const tunnel = try protocol.newTunnel(gpa, session_id, "host:b", "localhost", 8080, 47111, create_key);
    defer gpa.free(tunnel);
}

// --- data handshake -------------------------------------------------------------------

test "dataHello: 22-char base64url ticket gives 0x01 + 16 bytes" {
    var out: [17]u8 = undefined;
    try protocol.dataHello("AAECAwQFBgcICQoLDA0ODw", &out);
    try testing.expectEqualSlices(u8, &.{ 0x01, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15 }, &out);

    // URL-safe alphabet: '-' and '_' are digits 62 and 63.
    try protocol.dataHello("-_-_-_-_-_-_-_-_-_-_-w", &out);
    try testing.expectEqual(@as(u8, 0x01), out[0]);
    try testing.expectEqual(@as(u8, 0xfb), out[1]);

    try testing.expectError(error.InvalidTicket, protocol.dataHello("AAECAwQFBgcICQoLDA0O", &out));
    try testing.expectError(error.InvalidTicket, protocol.dataHello("AAECAwQFBgcICQoLDA0ODw==", &out));
    try testing.expectError(error.InvalidTicket, protocol.dataHello("AAECAwQFBgcICQoLDA0O+/", &out));
    try testing.expectError(error.InvalidTicket, protocol.dataHello("", &out));
}

test "dataResume: 0x02 + token + consumed u64 LE" {
    var token: [16]u8 = undefined;
    for (&token, 0..) |*b, i| b.* = @intCast(0xa0 + i);
    var out: [25]u8 = undefined;
    protocol.dataResume(token, 0x0102030405060708, &out);
    try testing.expectEqual(@as(u8, 0x02), out[0]);
    try testing.expectEqualSlices(u8, &token, out[1..17]);
    try testing.expectEqualSlices(u8, &.{ 8, 7, 6, 5, 4, 3, 2, 1 }, out[17..25]);
}

test "parseDataHandshake: 32-byte 0x81 welcome and 2-byte 0x82 reject" {
    var welcome: [32]u8 = @splat(0);
    welcome[0] = 0x81;
    for (welcome[1..17], 0..) |*b, i| b.* = @intCast(i + 1);
    std.mem.writeInt(u32, welcome[20..24], 60000, .little);
    std.mem.writeInt(u64, welcome[24..32], 17992251057005343352, .little);

    const w = protocol.parseDataHandshake(&welcome).welcome;
    try testing.expectEqualSlices(u8, &.{ 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16 }, &w.token);
    try testing.expectEqual(@as(u32, 60000), w.resume_ms);
    try testing.expectEqual(@as(u64, 17992251057005343352), w.nonce);

    try testing.expectEqual(@as(u8, 0x02), protocol.parseDataHandshake(&.{ 0x82, 0x02 }).reject);

    try testing.expect(protocol.parseDataHandshake(welcome[0..31]) == .invalid);
    try testing.expect(protocol.parseDataHandshake(&(welcome ++ [1]u8{0})) == .invalid);
    var zero_nonce = welcome;
    @memset(zero_nonce[24..32], 0);
    try testing.expect(protocol.parseDataHandshake(&zero_nonce) == .invalid);
    try testing.expect(protocol.parseDataHandshake(&.{0x82}) == .invalid);
    try testing.expect(protocol.parseDataHandshake(&.{ 0x01, 0x02 }) == .invalid);
    try testing.expect(protocol.parseDataHandshake("") == .invalid);
}

// --- intents --------------------------------------------------------------------------

test "parseIntent: every op Kotlin sends" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    inline for ([_]protocol.SplitDirection{ .left, .right, .above, .below }) |direction| {
        const intent = try protocol.parseIntent(a, "{\"op\":\"split\",\"block\":\"block:a\",\"dir\":\"" ++ @tagName(direction) ++ "\"}");
        try testing.expectEqualStrings("block:a", intent.split.block);
        try testing.expectEqual(direction, intent.split.direction);
    }
    const fallback = try protocol.parseIntent(a, "{\"op\":\"split\",\"block\":\"block:a\"}");
    try testing.expectEqual(protocol.SplitDirection.right, fallback.split.direction);

    const floated = (try protocol.parseIntent(a, "{\"op\":\"float\",\"block\":\"block:a\"}")).float;
    try testing.expectEqualStrings("block:a", floated.block);
    try testing.expectEqual(@as(?[2]f64, null), floated.at);
    // With the place a finger let go of it at (#573).
    const torn = (try protocol.parseIntent(a, "{\"op\":\"float\",\"block\":\"block:a\",\"x\":0.25,\"y\":0}")).float;
    try testing.expectEqualStrings("block:a", torn.block);
    try testing.expectEqual([2]f64{ 0.25, 0 }, torn.at.?);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"float\",\"block\":\"block:a\",\"x\":0.25}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"float\",\"block\":\"block:a\",\"y\":0.25}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"float\",\"block\":\"block:a\",\"x\":\"left\",\"y\":0}") == .unknown);
    // A place that is no number of the window: JSON has no such literal, and a number too large for a double reads as one.
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"float\",\"block\":\"block:a\",\"x\":1e999,\"y\":0}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"float\",\"block\":\"block:a\",\"x\":0,\"y\":-1e999}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"float\",\"x\":0.25,\"y\":0}") == .unknown);
    try testing.expectEqualStrings("block:a", (try protocol.parseIntent(a, "{\"op\":\"dock\",\"block\":\"block:a\"}")).dock);
    try testing.expectEqualStrings("block:a", (try protocol.parseIntent(a, "{\"op\":\"zoom\",\"block\":\"block:a\"}")).zoom);
    try testing.expectEqualStrings("block:a", (try protocol.parseIntent(a, "{\"op\":\"unzoom\",\"block\":\"block:a\"}")).unzoom);
    try testing.expectEqualStrings("block:a", (try protocol.parseIntent(a, "{\"op\":\"close\",\"block\":\"block:a\"}")).close);
    try testing.expectEqualStrings("block:a", (try protocol.parseIntent(a, "{\"op\":\"focus\",\"block\":\"block:a\"}")).focus);
    try testing.expectEqualStrings("block:a", (try protocol.parseIntent(a, "{\"op\":\"fit\",\"block\":\"block:a\"}")).fit);
    try testing.expectEqualStrings("block:a", (try protocol.parseIntent(a, "{\"op\":\"touch\",\"block\":\"block:a\"}")).touch);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"fit\"}") == .unknown);
    const layer_move = (try protocol.parseIntent(a, "{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.25,\"y\":0}")).move_layer;
    try testing.expectEqualStrings("layer:f", layer_move.layer);
    try testing.expectEqual(@as(f64, 0.25), layer_move.x);
    try testing.expectEqual(@as(f64, 0), layer_move.y);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":0.25}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"moveLayer\",\"x\":0.25,\"y\":0}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"moveLayer\",\"layer\":\"layer:f\",\"x\":\"left\",\"y\":0}") == .unknown);
    const layer_size = (try protocol.parseIntent(a, "{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.5,\"h\":0.25}")).resize_layer;
    try testing.expectEqualStrings("layer:f", layer_size.layer);
    try testing.expectEqual(@as(f64, 0.5), layer_size.w);
    try testing.expectEqual(@as(f64, 0.25), layer_size.h);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.5}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"resizeLayer\",\"w\":0.5,\"h\":0.25}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0,\"h\":0.25}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":0.5,\"h\":-1}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"resizeLayer\",\"layer\":\"layer:f\",\"w\":\"wide\",\"h\":0.25}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"touch\"}") == .unknown);
    // Without `session` the tab ops act on the selected session, as before.
    const tab_new = try protocol.parseIntent(a, "{\"op\":\"newWindow\"}");
    try testing.expect(tab_new.new_window.session == null);
    const tab_new_in = try protocol.parseIntent(a, "{\"op\":\"newWindow\",\"session\":\"session:s\"}");
    try testing.expectEqualStrings("session:s", tab_new_in.new_window.session.?);
    const session_new = try protocol.parseIntent(a, "{\"op\":\"newSession\"}");
    try testing.expect(session_new.new_session.label == null);
    const session_named = try protocol.parseIntent(a, "{\"op\":\"newSession\",\"label\":\"work\"}");
    try testing.expectEqualStrings("work", session_named.new_session.label.?);
    const tab = try protocol.parseIntent(a, "{\"op\":\"selectWindow\",\"window\":\"window:w\"}");
    try testing.expectEqualStrings("window:w", tab.select_window.window);
    try testing.expect(tab.select_window.session == null);
    const tab_in = try protocol.parseIntent(a, "{\"op\":\"selectWindow\",\"session\":\"session:s\",\"window\":\"window:w\"}");
    try testing.expectEqualStrings("window:w", tab_in.select_window.window);
    try testing.expectEqualStrings("session:s", tab_in.select_window.session.?);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"selectWindow\",\"session\":\"session:s\"}") == .unknown);

    const close_tab = try protocol.parseIntent(a, "{\"op\":\"closeWindow\",\"session\":\"session:s\",\"window\":\"window:w\"}");
    try testing.expectEqualStrings("session:s", close_tab.close_window.session);
    try testing.expectEqualStrings("window:w", close_tab.close_window.window);
    try testing.expectEqualStrings("session:s", (try protocol.parseIntent(a, "{\"op\":\"closeSession\",\"session\":\"session:s\"}")).close_session);
    const rename = try protocol.parseIntent(a, "{\"op\":\"renameSession\",\"session\":\"session:s\",\"label\":\"work\"}");
    try testing.expectEqualStrings("session:s", rename.rename_session.session);
    try testing.expectEqualStrings("work", rename.rename_session.label);
    const retitle = try protocol.parseIntent(a, "{\"op\":\"renameWindow\",\"session\":\"session:s\",\"window\":\"window:w\",\"label\":\"\"}");
    try testing.expectEqualStrings("session:s", retitle.rename_window.session);
    try testing.expectEqualStrings("window:w", retitle.rename_window.window);
    try testing.expectEqualStrings("", retitle.rename_window.label);
    const move_tab = try protocol.parseIntent(a, "{\"op\":\"moveWindow\",\"session\":\"session:s\",\"window\":\"window:w\",\"before\":\"window:v\"}");
    try testing.expectEqualStrings("session:s", move_tab.move_window.session);
    try testing.expectEqualStrings("window:w", move_tab.move_window.window);
    try testing.expectEqualStrings("window:v", move_tab.move_window.before.?);
    const move_tab_last = try protocol.parseIntent(a, "{\"op\":\"moveWindow\",\"session\":\"session:s\",\"window\":\"window:w\"}");
    try testing.expect(move_tab_last.move_window.before == null);
    const move_session = try protocol.parseIntent(a, "{\"op\":\"moveSession\",\"session\":\"session:s\",\"before\":\"session:t\"}");
    try testing.expectEqualStrings("session:s", move_session.move_session.session);
    try testing.expectEqualStrings("session:t", move_session.move_session.before.?);
    const move_session_last = try protocol.parseIntent(a, "{\"op\":\"moveSession\",\"session\":\"session:s\",\"before\":null}");
    try testing.expectEqualStrings("session:s", move_session_last.move_session.session);
    try testing.expect(move_session_last.move_session.before == null);
    // Closing, renaming and moving never guess their target.
    for ([_][]const u8{
        "{\"op\":\"moveWindow\",\"session\":\"session:s\"}",
        "{\"op\":\"moveWindow\",\"window\":\"window:w\"}",
        "{\"op\":\"moveSession\",\"before\":\"session:t\"}",
        "{\"op\":\"closeWindow\",\"window\":\"window:w\"}",
        "{\"op\":\"closeWindow\",\"session\":\"session:s\"}",
        "{\"op\":\"closeSession\"}",
        "{\"op\":\"renameSession\",\"session\":\"session:s\"}",
        "{\"op\":\"renameSession\",\"label\":\"work\"}",
        "{\"op\":\"renameWindow\",\"session\":\"session:s\",\"label\":\"logs\"}",
        "{\"op\":\"renameWindow\",\"session\":\"session:s\",\"window\":\"window:w\"}",
    }) |text| try testing.expect(try protocol.parseIntent(a, text) == .unknown);

    const send = try protocol.parseIntent(a, "{\"op\":\"sendText\",\"block\":\"block:a\",\"text\":\"ls -la\\n\\u001b[A\"}");
    try testing.expectEqualStrings("block:a", send.send_text.block);
    try testing.expectEqualStrings("ls -la\n\x1b[A", send.send_text.text);

    const paste = try protocol.parseIntent(a, "{\"op\":\"paste\",\"block\":\"block:a\",\"text\":\"ls\\npwd\",\"confirmed\":true}");
    try testing.expectEqualStrings("block:a", paste.paste.block);
    try testing.expectEqualStrings("ls\npwd", paste.paste.text);
    try testing.expect(paste.paste.confirmed);
    // A paste that does not say it was confirmed was not.
    try testing.expect(!(try protocol.parseIntent(a, "{\"op\":\"paste\",\"block\":\"block:a\",\"text\":\"ls\",\"confirmed\":false}")).paste.confirmed);
    try testing.expect(!(try protocol.parseIntent(a, "{\"op\":\"paste\",\"block\":\"block:a\",\"text\":\"ls\"}")).paste.confirmed);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"paste\",\"block\":\"block:a\",\"confirmed\":true}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"paste\",\"text\":\"ls\",\"confirmed\":true}") == .unknown);

    // The setting envelope preserves the type of the value, even for an unrecognised key.
    const string = try protocol.parseIntent(a, "{\"op\":\"setting\",\"key\":\"example\",\"value\":\"sample\"}");
    try testing.expectEqualStrings("example", string.setting.key);
    try testing.expectEqualStrings("sample", string.setting.value.string);
    const font = try protocol.parseIntent(a, "{\"op\":\"setting\",\"key\":\"fontSize\",\"value\":13.5}");
    try testing.expectEqualStrings("fontSize", font.setting.key);
    try expectNum(font.setting.value, 13.5);
    const font_int = try protocol.parseIntent(a, "{\"op\":\"setting\",\"key\":\"fontSize\",\"value\":14}");
    try expectNum(font_int.setting.value, 14);
    const flag = try protocol.parseIntent(a, "{\"op\":\"setting\",\"key\":\"paneStyle\",\"value\":true}");
    try testing.expectEqual(true, flag.setting.value.bool);

    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"park\"}") == .park);
    try testing.expectEqualStrings("velo-test-3-", (try protocol.parseIntent(a, "{\"op\":\"fence\",\"prefix\":\"velo-test-3-\"}")).fence);
    // No prefix, or an empty one: no fence.
    try testing.expectEqualStrings("", (try protocol.parseIntent(a, "{\"op\":\"fence\",\"prefix\":\"\"}")).fence);
    try testing.expectEqualStrings("", (try protocol.parseIntent(a, "{\"op\":\"fence\"}")).fence);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"fence\",\"prefix\":3}") == .unknown);

    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"teleport\",\"block\":\"block:a\"}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"float\"}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "{\"op\":\"split\",\"block\":\"block:a\",\"dir\":\"up\"}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "{\"block\":\"block:a\"}") == .unknown);
    try testing.expect(try protocol.parseIntent(a, "[]") == .unknown);
    try testing.expect(std.meta.isError(protocol.parseIntent(a, "{\"op\":")));
}

// --- StreamFilter ---------------------------------------------------------------------

const Collector = struct {
    gpa: std.mem.Allocator,
    bytes: std.ArrayList(u8) = .empty,
    messages: std.ArrayList(StreamFilter.RexMessage) = .empty,
    /// Position in `bytes` at which each message arrived.
    offsets: std.ArrayList(usize) = .empty,
    /// How often `Sink.bytes` was called: each call is one `Pane.write` in the app.
    calls: usize = 0,

    fn deinit(self: *Collector) void {
        for (self.messages.items) |m| switch (m) {
            .theme => |t| self.gpa.free(t.palette),
            else => {},
        };
        self.bytes.deinit(self.gpa);
        self.messages.deinit(self.gpa);
        self.offsets.deinit(self.gpa);
    }

    fn sink(self: *Collector) StreamFilter.Sink {
        return .{ .ctx = self, .bytes = onBytes, .message = onMessage };
    }

    fn onBytes(ctx: *anyopaque, data: []const u8) void {
        const self: *Collector = @ptrCast(@alignCast(ctx));
        self.calls += 1;
        self.bytes.appendSlice(self.gpa, data) catch @panic("out of memory");
    }

    fn onMessage(ctx: *anyopaque, msg: StreamFilter.RexMessage) void {
        const self: *Collector = @ptrCast(@alignCast(ctx));
        var copy = msg;
        switch (copy) {
            // The palette is only valid during the callback.
            .theme => |*t| t.palette = self.gpa.dupe(StreamFilter.PaletteEntry, t.palette) catch @panic("out of memory"),
            else => {},
        }
        self.messages.append(self.gpa, copy) catch @panic("out of memory");
        self.offsets.append(self.gpa, self.bytes.items.len) catch @panic("out of memory");
    }
};

/// Feed `data` in chunks of `chunk` bytes (0 = all at once).
fn run(out: *Collector, nonce: u64, data: []const u8, chunk: usize) void {
    var filter: StreamFilter.StreamFilter = .init(out.gpa, nonce);
    defer filter.deinit();
    if (chunk == 0) return filter.feed(data, out.sink());
    var i: usize = 0;
    while (i < data.len) : (i += chunk) filter.feed(data[i..@min(i + chunk, data.len)], out.sink());
}

fn expectSame(a: *const Collector, b: *const Collector) !void {
    try testing.expectEqualSlices(u8, a.bytes.items, b.bytes.items);
    try testing.expectEqualDeep(a.messages.items, b.messages.items);
    try testing.expectEqualSlices(usize, a.offsets.items, b.offsets.items);
}

const rex_intro = "\x1b_rex1;";

/// The post-snapshot part of stream.bin and the channel nonce it carries.
fn fixtureStream() !struct { post: []const u8, nonce: u64, first_apc_len: usize } {
    const start = std.mem.find(u8, stream_bin, rex_intro) orelse return error.NoRexMessage;
    const post = stream_bin[start..];
    const digits_end = std.mem.findScalarPos(u8, post, rex_intro.len, ';') orelse return error.NoRexMessage;
    const nonce = try std.fmt.parseUnsigned(u64, post[rex_intro.len..digits_end], 10);
    const end = (std.mem.find(u8, post, "\x1b\\") orelse return error.NoRexMessage) + 2;
    return .{ .post = post, .nonce = nonce, .first_apc_len = end };
}

test "StreamFilter: stream.bin in 1-byte chunks and as one chunk" {
    const fx = try fixtureStream();
    try testing.expect(std.mem.startsWith(u8, stream_bin, "GHOSTSNP"));
    try testing.expect(fx.nonce != 0);
    // Program output follows the resize message in the fixture.
    const program = fx.post[fx.first_apc_len..];
    try testing.expect(program.len > 0);

    var whole: Collector = .{ .gpa = testing.allocator };
    defer whole.deinit();
    run(&whole, fx.nonce, fx.post, 0);

    var single: Collector = .{ .gpa = testing.allocator };
    defer single.deinit();
    run(&single, fx.nonce, fx.post, 1);

    try expectSame(&whole, &single);

    try testing.expectEqual(@as(usize, 1), whole.messages.items.len);
    const resize = whole.messages.items[0].resize;
    try testing.expectEqual(@as(u16, 80), resize.cols);
    try testing.expectEqual(@as(u16, 24), resize.rows);
    try testing.expectEqual(@as(u32, 8), resize.cell_w_px);
    try testing.expectEqual(@as(u32, 16), resize.cell_h_px);
    // The resize arrives before any program byte.
    try testing.expectEqual(@as(usize, 0), whole.offsets.items[0]);

    // Everything after the channel's own APC is program output, byte for byte. That
    // includes the APC the program printed with another nonce.
    try testing.expectEqualSlices(u8, program, whole.bytes.items);
    try testing.expect(std.mem.find(u8, whole.bytes.items, "corelane ") != null);
    try testing.expect(std.mem.find(u8, whole.bytes.items, "\x1b_rex1;12345;{\"type\":\"resize\",\"cols\":1,\"rows\":1}\x1b\\") != null);
    try testing.expect(std.mem.find(u8, whole.bytes.items, "\x1b]0;corelane-title\x07") != null);

    // Every other chunk size agrees too.
    for ([_]usize{ 2, 3, 5, 7, 13, 64, 1000 }) |chunk| {
        var other: Collector = .{ .gpa = testing.allocator };
        defer other.deinit();
        run(&other, fx.nonce, fx.post, chunk);
        try expectSame(&whole, &other);
    }
}

test "StreamFilter: an APC with a different nonce passes through as bytes" {
    const fx = try fixtureStream();
    const foreign = "\x1b_rex1;12345;{\"type\":\"resize\",\"cols\":132,\"rows\":50}\x1b\\";
    const data = "before" ++ foreign ++ "after";

    for ([_]usize{ 0, 1, 4 }) |chunk| {
        var out: Collector = .{ .gpa = testing.allocator };
        defer out.deinit();
        run(&out, fx.nonce, data, chunk);
        try testing.expectEqual(@as(usize, 0), out.messages.items.len);
        try testing.expectEqualStrings(data, out.bytes.items);
    }

    // The same bytes are a message on the channel that owns nonce 12345.
    var own: Collector = .{ .gpa = testing.allocator };
    defer own.deinit();
    run(&own, 12345, data, 1);
    try testing.expectEqualStrings("beforeafter", own.bytes.items);
    try testing.expectEqual(@as(u16, 132), own.messages.items[0].resize.cols);
    try testing.expectEqual(@as(usize, "before".len), own.offsets.items[0]);

    // A nonce that only shares a prefix with the channel's is foreign as well.
    var prefix: Collector = .{ .gpa = testing.allocator };
    defer prefix.deinit();
    const near = "\x1b_rex1;123456;{\"type\":\"child_exited\",\"exit_code\":1}\x1b\\";
    run(&prefix, 12345, near, 1);
    try testing.expectEqual(@as(usize, 0), prefix.messages.items.len);
    try testing.expectEqualStrings(near, prefix.bytes.items);
}

test "StreamFilter: theme, child_exited, unknown types and broken sequences" {
    const nonce: u64 = 18446744073709551615;
    const p = "\x1b_rex1;18446744073709551615;";
    const data = "a" ++
        p ++ "{\"type\":\"theme\",\"foreground\":\"#d6deeb\",\"background\":\"011627\",\"cursor\":\"\"," ++
        "\"palette\":[\"1=#ef5350\",\"255=00ff7F\",\"0=101112\",\"256=ffffff\",\"x\",\"1=#EF5351\"],\"scheme\":\"dark\"}\x1b\\" ++
        "b" ++
        p ++ "{\"type\":\"child_exited\",\"exit_code\":130}\x1b\\" ++
        "c" ++
        p ++ "{\"type\":\"future_thing\",\"x\":1}\x1b\\" ++ // unknown type: dropped
        "d" ++
        p ++ "not json\x1b\\" ++ // malformed message: dropped
        "e" ++
        p ++ "{\"type\":\"resize\"\x1b[0m" ++ // cut short by another escape: program bytes
        "f\x1b" ++ "\x1b_rex" ++ "g\x1b_" ++ // look-alike starts
        p ++ "{\"type\":\"resize\",\"cols\":100,\"rows\":30,\"cell_width_px\":0,\"cell_height_px\":0,\"owner\":\"client:c\"}\x1b\\" ++
        "h" ++ p ++ "{\"type\":\"theme\"}\x1b\\" ++
        p; // unterminated at the end of the input: held back
    const expected_bytes = "abcde" ++ p ++ "{\"type\":\"resize\"\x1b[0m" ++ "f\x1b\x1b_rexg\x1b_h";

    var whole: Collector = .{ .gpa = testing.allocator };
    defer whole.deinit();
    run(&whole, nonce, data, 0);

    try testing.expectEqualStrings(expected_bytes, whole.bytes.items);
    try testing.expectEqual(@as(usize, 4), whole.messages.items.len);

    const theme = whole.messages.items[0].theme;
    try testing.expectEqual(@as(?[3]u8, .{ 0xd6, 0xde, 0xeb }), theme.foreground);
    try testing.expectEqual(@as(?[3]u8, .{ 0x01, 0x16, 0x27 }), theme.background);
    try testing.expectEqual(@as(?[3]u8, null), theme.cursor);
    try testing.expectEqualDeep(@as([]const StreamFilter.PaletteEntry, &.{
        .{ 0, .{ 0x10, 0x11, 0x12 } },
        .{ 1, .{ 0xef, 0x53, 0x51 } }, // the later entry for an index wins
        .{ 255, .{ 0x00, 0xff, 0x7f } },
    }), theme.palette);
    try testing.expectEqual(@as(usize, 1), whole.offsets.items[0]);

    try testing.expectEqual(@as(i32, 130), whole.messages.items[1].child_exited);
    try testing.expectEqual(@as(usize, 2), whole.offsets.items[1]);

    const resize = whole.messages.items[2].resize;
    try testing.expectEqual(@as(u16, 100), resize.cols);
    try testing.expectEqual(@as(u16, 30), resize.rows);
    try testing.expectEqual(@as(u32, 0), resize.cell_w_px);

    // A theme without colors resets everything to the built-in ones.
    const reset = whole.messages.items[3].theme;
    try testing.expectEqual(@as(?[3]u8, null), reset.foreground);
    try testing.expectEqual(@as(usize, 0), reset.palette.len);

    // Every split of the input into two chunks gives the same result.
    for (1..data.len) |cut| {
        var two: Collector = .{ .gpa = testing.allocator };
        defer two.deinit();
        var filter: StreamFilter.StreamFilter = .init(testing.allocator, nonce);
        defer filter.deinit();
        filter.feed(data[0..cut], two.sink());
        filter.feed(data[cut..], two.sink());
        try expectSame(&whole, &two);
    }

    var single: Collector = .{ .gpa = testing.allocator };
    defer single.deinit();
    run(&single, nonce, data, 1);
    try expectSame(&whole, &single);
}

test "StreamFilter: no byte is lost when the message cannot be buffered" {
    const data = "x\x1b_rex1;7;{\"type\":\"resize\",\"cols\":80,\"rows\":24}\x1b\\y";
    var failing: testing.FailingAllocator = .init(testing.allocator, .{ .fail_index = 0 });

    var out: Collector = .{ .gpa = testing.allocator };
    defer out.deinit();
    var filter: StreamFilter.StreamFilter = .init(failing.allocator(), 7);
    defer filter.deinit();
    filter.feed(data, out.sink());

    try testing.expectEqual(@as(usize, 0), out.messages.items.len);
    try testing.expectEqualStrings(data, out.bytes.items);
}

test "StreamFilter: a chunk's program output between two messages is one call (#1318)" {
    const p = "\x1b_rex1;7;";
    const resize = p ++ "{\"type\":\"resize\",\"cols\":80,\"rows\":24}\x1b\\";
    const row = "\x1b[38;5;12mword\x1b[0m \x1b[1mbold\x1b[0m\r\n";
    const colored = "\x1b[?25l\x1b[H" ++ row ++ row ++ row ++ "\x1b[?25h";

    var out: Collector = .{ .gpa = testing.allocator };
    defer out.deinit();
    run(&out, 7, colored ++ resize ++ colored, 0);
    try testing.expectEqual(@as(usize, 2), out.calls);
    try testing.expectEqualStrings(colored ++ colored, out.bytes.items);
    try testing.expectEqualSlices(usize, &.{colored.len}, out.offsets.items);

    // An ESC right before a message is output; the one after it starts the message.
    var lone: Collector = .{ .gpa = testing.allocator };
    defer lone.deinit();
    run(&lone, 7, "\x1b[31ma\x1b" ++ resize ++ "b\x1b[0mc", 0);
    try testing.expectEqual(@as(usize, 2), lone.calls);
    try testing.expectEqualStrings("\x1b[31ma\x1bb\x1b[0mc", lone.bytes.items);
    try testing.expectEqual(@as(usize, 1), lone.messages.items.len);
    try testing.expectEqualSlices(usize, &.{"\x1b[31ma\x1b".len}, lone.offsets.items);

    // An ESC that ends a chunk waits for the next one: the message it starts is still one.
    var split: Collector = .{ .gpa = testing.allocator };
    defer split.deinit();
    var filter: StreamFilter.StreamFilter = .init(testing.allocator, 7);
    defer filter.deinit();
    filter.feed("\x1b[31ma" ++ resize[0..1], split.sink());
    filter.feed(resize[1..], split.sink());
    try testing.expectEqual(@as(usize, 1), split.calls);
    try testing.expectEqualStrings("\x1b[31ma", split.bytes.items);
    try testing.expectEqual(@as(usize, 1), split.messages.items.len);
}

test "stateJson: a forward is listed with the phone's port among the scalars" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const forwards = [_]model.ForwardInfo{.{ .block = "block:fwd", .host = "localhost", .port = 5173, .local_port = 41000, .connections = 2 }};
    const snapshot = try model.stateSnapshot(testing.allocator, .{
        .status = .connected,
        .server = "rex",
        .session = null,
        .sessions = &.{},
        .view = null,
        .blocks = &.empty,
        .forwards = &forwards,
    });
    defer snapshot.deinit(testing.allocator);
    try testing.expect(std.mem.find(u8, snapshot.text, "\"forwards\":[{\"block\":\"block:fwd\",\"host\":\"localhost\",\"port\":5173,\"localPort\":41000,\"connections\":2}]") != null);
    // A change of a forward alone sends the scalars again, not the sessions or the panes.
    const before = try model.stateSnapshot(testing.allocator, .{ .status = .connected, .server = "rex", .session = null, .sessions = &.{}, .view = null, .blocks = &.empty });
    defer before.deinit(testing.allocator);
    var scratch: std.ArrayList(u8) = .empty;
    defer scratch.deinit(testing.allocator);
    const patch = (try snapshot.delta(before, testing.allocator, &scratch)).?;
    const change = try parseValue(a, patch);
    try testing.expect(change.object.contains("forwards") and change.object.contains("status"));
    try testing.expect(!change.object.contains("sessions") and !change.object.contains("blocks"));
}

test "stateJson: a forward made on another host names it (#1330)" {
    const forwards = [_]model.ForwardInfo{.{ .block = "block:fwd", .host = "localhost", .port = 5173, .local_port = 41000, .connections = 0, .rex_host = "host:b" }};
    const text = try model.stateJson(testing.allocator, .{
        .status = .connected,
        .server = "rex",
        .session = null,
        .sessions = &.{},
        .view = null,
        .blocks = &.empty,
        .forwards = &forwards,
    });
    defer testing.allocator.free(text);
    try testing.expect(std.mem.find(u8, text, "\"forwards\":[{\"block\":\"block:fwd\",\"host\":\"localhost\",\"port\":5173,\"localPort\":41000,\"connections\":0,\"rexHost\":\"host:b\"}]") != null);
}

test "stateJson: a forward says that its block is gone, and which server it is of, only when it is so (#1421)" {
    const forwards = [_]model.ForwardInfo{
        .{ .block = "block:a", .host = "localhost", .port = 5173, .local_port = 5173, .connections = 0, .gone = true, .server = "host-here" },
        .{ .block = "block:b", .host = "localhost", .port = 3000, .local_port = 3000, .connections = 0 },
    };
    const text = try model.stateJson(testing.allocator, .{
        .status = .connected,
        .server = "rex",
        .session = null,
        .sessions = &.{},
        .view = null,
        .blocks = &.empty,
        .forwards = &forwards,
    });
    defer testing.allocator.free(text);
    try testing.expect(std.mem.find(u8, text, "\"localPort\":5173,\"connections\":0,\"gone\":true,\"server\":\"host-here\"}") != null);
    try testing.expect(std.mem.find(u8, text, "\"localPort\":3000,\"connections\":0}") != null);
}

test "stateJson: a tab of another session names its other panes' programs in layout order (#226)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const shell = "\"creator_name\":\"com.superlogical.terminal\"";
    // Four panes: c | (a above f), with the focus on `a`; the layer's list is in another
    // order. `w` floats and is not a terminal.
    const other = try model.parseView(a, try parseValue(a, "{\"session_id\":\"session:o\",\"label\":\"o\",\"revision\":2,\"windows\":[" ++
        "{\"window_id\":\"window:s\",\"label\":\"split\",\"focused_block_id\":\"block:a\",\"layers\":[" ++
        "{\"layer_id\":\"layer:t\",\"kind\":\"tiled\",\"bounds\":[0,0,1,1],\"layout\":{\"rect\":[0,0,1,1],\"split\":{" ++
        "\"split_id\":\"split:1\",\"direction\":\"horizontal\",\"ratio\":0.5," ++
        "\"before\":{\"rect\":[0,0,0.5,1],\"block_id\":\"block:c\"}," ++
        "\"after\":{\"rect\":[0.5,0,0.5,1],\"split\":{\"split_id\":\"split:2\",\"direction\":\"vertical\",\"ratio\":0.5," ++
        "\"before\":{\"rect\":[0.5,0,0.5,0.5],\"block_id\":\"block:a\"},\"after\":{\"rect\":[0.5,0.5,0.5,0.5],\"block_id\":\"block:f\"}}}}}," ++
        "\"blocks\":[{\"block_id\":\"block:f\",\"label\":\"shell\"," ++ shell ++ "},{\"block_id\":\"block:a\",\"label\":\"shell\"," ++ shell ++ "}," ++
        "{\"block_id\":\"block:c\",\"label\":\"shell\"," ++ shell ++ "}]}," ++
        "{\"layer_id\":\"layer:w\",\"kind\":\"floating\",\"bounds\":[0.1,0.1,0.5,0.5],\"layout\":{\"rect\":[0.1,0.1,0.5,0.5],\"block_id\":\"block:w\"}," ++
        "\"blocks\":[{\"block_id\":\"block:w\",\"label\":\"web\"}]}]}]}"));
    const own = try model.parseView(a, try parseValue(a, "{\"session_id\":\"session:me\",\"label\":\"me\",\"revision\":1,\"windows\":[]}"));
    var panes: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    var leads: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    try leads.put(a, "block:a", .{ .program = "zsh" });
    // What a pane beside the lead is asked: its process only, so its agent or its program.
    try leads.put(a, "block:c", .{ .program = "node", .agent = "opencode" });
    // `block:f` has not answered yet.
    const sessions = [_]model.Session{
        .{ .id = "session:me", .label = "me", .view = &own },
        .{ .id = "session:o", .label = "o", .view = &other },
    };
    const text = try model.stateJson(testing.allocator, .{
        .status = .connected,
        .server = "rex.test.example",
        .sessions = &sessions,
        .session = "session:me",
        .view = &own,
        .blocks = &panes,
        .leads = &leads,
    });
    defer testing.allocator.free(text);
    const root = try parseValue(a, text);
    const tab = model.items(model.get(model.items(model.get(root, "sessions"))[1], "tabs"))[0];
    try expectStr(tab, "icon", "zsh");
    try expectNum(model.get(tab, "panes"), 4);
    // c, then f (the lead `a` is the face), then the floating `w`, which runs no terminal.
    const others = model.items(model.get(tab, "others"));
    try testing.expectEqual(@as(usize, 3), others.len);
    try testing.expectEqualStrings("opencode", model.str(others[0]).?);
    try testing.expect(others[1] == .null);
    try testing.expect(others[2] == .null);
    const glyphs = model.items(model.get(tab, "otherGlyphs"));
    try testing.expectEqual(others.len, glyphs.len);
    try testing.expectEqualStrings("opencode", model.str(glyphs[0]).?);
    try testing.expect(glyphs[1] == .null and glyphs[2] == .null);
}

test "stateJson: atPrompt marks a pane at its shell's prompt, and a tab when every pane it draws is (#1333)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const shell = ",\"creator_name\":\"com.superlogical.terminal\"}";
    const view = try model.parseView(a, try parseValue(a, "{\"session_id\":\"s\",\"label\":\"s\",\"revision\":1,\"windows\":[" ++
        "{\"window_id\":\"both\",\"layers\":[{\"kind\":\"tiled\",\"blocks\":[{\"block_id\":\"b1\"" ++ shell ++ ",{\"block_id\":\"b2\"" ++ shell ++ "]}]}," ++
        "{\"window_id\":\"one of two\",\"layers\":[{\"kind\":\"tiled\",\"blocks\":[{\"block_id\":\"o1\"" ++ shell ++ ",{\"block_id\":\"o2\"" ++ shell ++ "]}]}," ++
        "{\"window_id\":\"empty\",\"layers\":[{\"kind\":\"tiled\",\"blocks\":[]}]}," ++
        // A minimized pane is not drawn: the tab's `minimized` says that it has one.
        "{\"window_id\":\"stash\",\"layers\":[{\"kind\":\"tiled\",\"blocks\":[{\"block_id\":\"s1\"" ++ shell ++ "]}," ++
        "{\"kind\":\"floating\",\"state\":\"minimized\",\"layer_id\":\"h\",\"blocks\":[{\"block_id\":\"h1\"" ++ shell ++ ",{\"block_id\":\"h2\"" ++ shell ++ "]}]}]}"));
    var infos: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    for ([_][]const u8{ "b1", "b2", "o1", "s1", "h1" }) |id| try infos.put(a, id, .{ .program = "zsh", .at_prompt = true });
    // Its name alone says no more than that a shell is in front.
    for ([_][]const u8{ "o2", "h2" }) |id| try infos.put(a, id, .{ .program = "zsh" });

    for ([_]bool{ true, false }) |selected| {
        const text = try model.stateJson(testing.allocator, .{
            .status = .connected,
            .server = "rex.test.example",
            .sessions = &.{.{ .id = "s", .label = "s", .view = &view }},
            .session = if (selected) "s" else null,
            .view = if (selected) &view else null,
            .blocks = if (selected) &infos else &.empty,
            .leads = if (selected) null else &infos,
        });
        defer testing.allocator.free(text);
        // Said where it is so, and left out everywhere else.
        try testing.expect(std.mem.find(u8, text, "\"atPrompt\":false") == null);
        const root = try parseValue(a, text);
        const tabs = model.items(model.get(model.items(model.get(root, "sessions"))[0], "tabs"));
        try testing.expectEqual(@as(usize, 4), tabs.len);
        for (tabs, [_]bool{ true, false, false, true }) |tab, want| try testing.expectEqual(want, model.get(tab, "atPrompt") != null);
        const blocks = model.get(root, "blocks").?;
        for ([_][]const u8{ "b1", "b2", "o1", "s1", "h1" }) |id| {
            const block = model.get(blocks, id) orelse if (selected) return error.NoSuchBlock else continue;
            try testing.expectEqual(true, model.boolean(model.get(block, "atPrompt")).?);
        }
        for ([_][]const u8{ "o2", "h2" }) |id| if (model.get(blocks, id)) |block| try testing.expect(model.get(block, "atPrompt") == null);
    }
}

test "glyph: parked, selected and patch state retain unknown slots and process-only matches" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const view = try model.parseView(a, try parseValue(a,
        \\{"session_id":"s","label":"s","revision":1,"active_window_id":"w","windows":[
        \\{"window_id":"w","label":"w","focused_block_id":"n","layers":[
        \\{"kind":"tiled","blocks":[{"block_id":"n","creator_name":"com.superlogical.terminal"},
        \\{"block_id":"g","creator_name":"com.superlogical.terminal"},{"block_id":"?","creator_name":"com.superlogical.terminal"},
        \\{"block_id":"d","creator_name":"com.superlogical.terminal"}]},
        \\{"kind":"floating","state":"minimized","layer_id":"h","blocks":[{"block_id":"m","creator_name":"com.superlogical.terminal"}]}]}]}
    ));
    var panes: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    try panes.put(a, "n", .{ .program = "nvim" });
    try panes.put(a, "g", .{ .program = "gh" });
    try panes.put(a, "d", .{ .program = "docker-compose" });
    try panes.put(a, "m", .{ .program = "delta", .process_glyph = "zed-delta" });
    const state: model.UiState = .{
        .status = .connected,
        .server = "rex",
        .sessions = &.{.{ .id = "s", .label = "s", .view = &view }},
        .session = null,
        .view = null,
        .blocks = &.empty,
        .leads = &panes,
    };
    const parked = try model.stateSnapshot(a, state);
    try testing.expect(std.mem.find(u8, parked.text,
        \\"icon":"nvim","glyph":"neovim"
    ) != null);
    try testing.expect(std.mem.find(u8, parked.text,
        \\"others":["gh",null,"docker-compose"],"otherGlyphs":["github",null,"docker"]
    ) != null);

    // There need not even be a name in the process reply. A path can identify a glyph
    // without adding anything to the legacy icon or others fields.
    try panes.put(a, "?", .{ .process_glyph = "pi" });
    const known = try model.stateSnapshot(a, state);
    var scratch: std.ArrayList(u8) = .empty;
    const diff = (try known.delta(parked, a, &scratch)).?;
    try expectFields(try parseValue(a, diff), &.{"sessions"});
    try testing.expect(std.mem.find(u8, diff,
        \\"others":["gh",null,"docker-compose"],"otherGlyphs":["github","pi","docker"]
    ) != null);
    var selected = state;
    selected.view = &view;
    selected.session = "s";
    selected.blocks = &panes;
    selected.leads = null;
    const full = try model.stateSnapshot(a, selected);
    const root = try parseValue(a, full.text);
    try testing.expect(std.mem.find(u8, full.text, "otherGlyphs") == null);
    try testing.expect(std.mem.find(u8, full.text, "others") == null);
    try expectStr(model.items(model.get(root, "windows"))[0], "glyph", "neovim");
    const blocks = model.get(root, "blocks").?;
    try expectStr(model.get(blocks, "m").?, "glyph", "zed-delta");
    try expectStr(model.get(blocks, "?").?, "glyph", "pi");
    try testing.expect(model.get(model.get(blocks, "?").?, "icon") == null);

    // A different loader on the same focused process updates all three visible groups.
    panes.getPtr("n").?.* = .{ .program = "node", .process_glyph = "copilot" };
    const loader = try model.stateSnapshot(a, selected);
    panes.getPtr("n").?.process_glyph = "pi";
    const next = try model.stateSnapshot(a, selected);
    const patch = try parseValue(a, (try next.delta(loader, a, &scratch)).?);
    try expectFields(patch, &.{ "sessions", "windows", "blocks" });
    const tab = model.items(model.get(model.items(model.get(patch, "sessions"))[0], "tabs"))[0];
    for ([_]json.Value{ tab, model.items(model.get(patch, "windows"))[0], model.get(model.get(patch, "blocks").?, "n").? }) |item| {
        try expectStr(item, "icon", "node");
        try expectStr(item, "glyph", "pi");
    }
    try testing.expect(try next.delta(next, a, &scratch) == null);
}

test "stateJson: other session's tab carries its layout, zoom and floating layers" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const shell = "\"creator_name\":\"com.superlogical.terminal\"";
    // One tab: c | (a above f), zoomed on `a`, with `w` floating; a second tab without panes.
    const windows = "{\"window_id\":\"window:s\",\"label\":\"split\",\"focused_block_id\":\"block:a\",\"zoomed_block_id\":\"block:a\",\"layers\":[" ++
        "{\"layer_id\":\"layer:t\",\"kind\":\"tiled\",\"bounds\":[0,0,1,1],\"layout\":{\"rect\":[0,0,1,1],\"split\":{" ++
        "\"split_id\":\"split:1\",\"direction\":\"horizontal\",\"ratio\":0.25," ++
        "\"before\":{\"rect\":[0,0,0.25,1],\"block_id\":\"block:c\"}," ++
        "\"after\":{\"rect\":[0.25,0,0.75,1],\"split\":{\"split_id\":\"split:2\",\"direction\":\"vertical\",\"ratio\":0.5," ++
        "\"before\":{\"rect\":[0.25,0,0.75,0.5],\"block_id\":\"block:a\"},\"after\":{\"rect\":[0.25,0.5,0.75,0.5],\"block_id\":\"block:f\"}}}}}," ++
        "\"blocks\":[{\"block_id\":\"block:f\",\"label\":\"shell\"," ++ shell ++ "},{\"block_id\":\"block:a\",\"label\":\"shell\"," ++ shell ++ "}," ++
        "{\"block_id\":\"block:c\",\"label\":\"shell\"," ++ shell ++ "}]}," ++
        "{\"layer_id\":\"layer:w\",\"kind\":\"floating\",\"bounds\":[0.125,0.25,0.5,0.5],\"layout\":{\"rect\":[0.125,0.25,0.5,0.5],\"block_id\":\"block:w\"}," ++
        "\"blocks\":[{\"block_id\":\"block:w\",\"label\":\"shell\"," ++ shell ++ "}]}]}," ++
        "{\"window_id\":\"window:e\",\"label\":\"empty\",\"layers\":[]}";
    const other = try model.parseView(a, try parseValue(a, "{\"session_id\":\"session:o\",\"label\":\"o\",\"revision\":2,\"windows\":[" ++ windows ++ "]}"));
    const own = try model.parseView(a, try parseValue(a, "{\"session_id\":\"session:me\",\"label\":\"me\",\"revision\":1,\"windows\":[" ++ windows ++ "]}"));
    var panes: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    const sessions = [_]model.Session{
        .{ .id = "session:me", .label = "me", .view = &own },
        .{ .id = "session:o", .label = "o", .view = &other },
    };
    const text = try model.stateJson(testing.allocator, .{
        .status = .connected,
        .server = "rex.test.example",
        .sessions = &sessions,
        .session = "session:me",
        .view = &own,
        .blocks = &panes,
    });
    defer testing.allocator.free(text);
    const root = try parseValue(a, text);
    const mine = model.items(model.get(model.items(model.get(root, "sessions"))[0], "tabs"));
    const tabs = model.items(model.get(model.items(model.get(root, "sessions"))[1], "tabs"));
    const shown = model.items(model.get(root, "windows"));
    try testing.expectEqual(@as(usize, 2), tabs.len);

    // The same views: the tab of the other session says what the shown session's window says.
    for (tabs, shown) |tab, window| {
        for ([_][]const u8{ "layout", "zoomed", "floating" }) |name| {
            const of_tab = try std.json.Stringify.valueAlloc(a, model.get(tab, name).?, .{});
            const of_window = try std.json.Stringify.valueAlloc(a, model.get(window, name).?, .{});
            try testing.expectEqualStrings(of_window, of_tab);
        }
    }
    // And that is the tab's own: the split, the zoomed pane and the floating pane's place.
    const layout = model.get(tabs[0], "layout").?;
    try expectStr(layout, "dir", "row");
    try expectNum(model.get(layout, "ratio"), 0.25);
    try expectStr(model.get(layout, "first").?, "block", "block:c");
    const second = model.get(layout, "second").?;
    try expectStr(second, "dir", "column");
    try expectStr(model.get(second, "first").?, "block", "block:a");
    try expectStr(model.get(second, "second").?, "block", "block:f");
    try expectStr(tabs[0], "zoomed", "block:a");
    const floating = model.items(model.get(tabs[0], "floating"));
    try testing.expectEqual(@as(usize, 1), floating.len);
    try expectStr(floating[0], "block", "block:w");
    try expectNum(model.get(floating[0], "x"), 0.125);
    try expectNum(model.get(floating[0], "y"), 0.25);
    try expectNum(model.get(floating[0], "w"), 0.5);
    try expectNum(model.get(floating[0], "h"), 0.5);
    // A tab without panes: no layout, nothing zoomed, nothing floating.
    try testing.expect(model.get(tabs[1], "layout").? == .null);
    try testing.expect(model.get(tabs[1], "zoomed").? == .null);
    try testing.expectEqual(@as(usize, 0), model.items(model.get(tabs[1], "floating")).len);

    // The shown session's tabs leave them out: the app reads its `windows`.
    for (mine) |tab| for ([_][]const u8{ "layout", "zoomed", "floating" }) |name| try testing.expect(model.get(tab, name) == null);
}

test "stateJson: a floating layer with a split carries its layout, a layer of one pane none (#572)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const shell = "\"creator_name\":\"com.superlogical.terminal\"";
    // A tiled pane `t`; a floating layer `s` of `x` beside (`y` above `z`); a floating layer `o` of one pane;
    // a floating split without a layer id.
    const windows = "{\"window_id\":\"window:w\",\"label\":\"w\",\"layers\":[" ++
        "{\"layer_id\":\"layer:t\",\"kind\":\"tiled\",\"bounds\":[0,0,1,1],\"layout\":{\"rect\":[0,0,1,1],\"block_id\":\"block:t\"}," ++
        "\"blocks\":[{\"block_id\":\"block:t\"," ++ shell ++ "}]}," ++
        "{\"layer_id\":\"layer:s\",\"kind\":\"floating\",\"bounds\":[0.1,0.2,0.6,0.5],\"layout\":{\"rect\":[0.1,0.2,0.6,0.5],\"split\":{" ++
        "\"split_id\":\"split:1\",\"direction\":\"horizontal\",\"ratio\":0.3," ++
        "\"before\":{\"rect\":[0.1,0.2,0.18,0.5],\"block_id\":\"block:x\"}," ++
        "\"after\":{\"rect\":[0.28,0.2,0.42,0.5],\"split\":{\"split_id\":\"split:2\",\"direction\":\"vertical\",\"ratio\":0.7," ++
        "\"before\":{\"rect\":[0.28,0.2,0.42,0.35],\"block_id\":\"block:y\"},\"after\":{\"rect\":[0.28,0.55,0.42,0.15],\"block_id\":\"block:z\"}}}}}," ++
        "\"blocks\":[{\"block_id\":\"block:x\"," ++ shell ++ "},{\"block_id\":\"block:y\"," ++ shell ++ "},{\"block_id\":\"block:z\"," ++ shell ++ "}]}," ++
        "{\"layer_id\":\"layer:o\",\"kind\":\"floating\",\"bounds\":[0.5,0.5,0.4,0.4],\"layout\":{\"rect\":[0.5,0.5,0.4,0.4],\"block_id\":\"block:o\"}," ++
        "\"blocks\":[{\"block_id\":\"block:o\"," ++ shell ++ "}]}," ++
        "{\"kind\":\"floating\",\"bounds\":[0,0,0.5,0.5],\"layout\":{\"rect\":[0,0,0.5,0.5],\"split\":{\"direction\":\"vertical\",\"ratio\":0.5," ++
        "\"before\":{\"rect\":[0,0,0.5,0.25],\"block_id\":\"block:p\"},\"after\":{\"rect\":[0,0.25,0.5,0.25],\"block_id\":\"block:q\"}}}," ++
        "\"blocks\":[{\"block_id\":\"block:p\"," ++ shell ++ "},{\"block_id\":\"block:q\"," ++ shell ++ "}]}]}";
    const own = try model.parseView(a, try parseValue(a, "{\"session_id\":\"session:me\",\"label\":\"me\",\"revision\":1,\"windows\":[" ++ windows ++ "]}"));
    const other = try model.parseView(a, try parseValue(a, "{\"session_id\":\"session:o\",\"label\":\"o\",\"revision\":1,\"windows\":[" ++ windows ++ "]}"));
    // Only the layer with an id and a split has a layout: one pane has no divider, and the app tells layers apart by id.
    try testing.expectEqual(@as(usize, 1), own.windows[0].floating_layouts.len);
    var panes: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    const sessions = [_]model.Session{
        .{ .id = "session:me", .label = "me", .view = &own },
        .{ .id = "session:o", .label = "o", .view = &other },
    };
    const text = try model.stateJson(testing.allocator, .{
        .status = .connected,
        .server = "rex.test.example",
        .sessions = &sessions,
        .session = "session:me",
        .view = &own,
        .blocks = &panes,
    });
    defer testing.allocator.free(text);
    const root = try parseValue(a, text);
    const window = model.items(model.get(root, "windows"))[0];
    const layouts = model.items(model.get(window, "floatingLayouts"));
    try testing.expectEqual(@as(usize, 1), layouts.len);
    try expectFields(layouts[0], &.{ "layer", "layout" });
    try expectStr(layouts[0], "layer", "layer:s");
    // The tree as a tiled `layout` is written: the divider's two sides, its direction and its ratio.
    const tree = model.get(layouts[0], "layout").?;
    try expectStr(tree, "dir", "row");
    try expectNum(model.get(tree, "ratio"), 0.3);
    try expectStr(model.get(tree, "first").?, "block", "block:x");
    const second = model.get(tree, "second").?;
    try expectStr(second, "dir", "column");
    try expectNum(model.get(second, "ratio"), 0.7);
    try expectStr(model.get(second, "first").?, "block", "block:y");
    try expectStr(model.get(second, "second").?, "block", "block:z");
    // The panes are still each in `floating`, where the server puts them.
    try testing.expectEqual(@as(usize, 6), model.items(model.get(window, "floating")).len);

    // The other session's tab says the same, for its card (#506).
    const tab = model.items(model.get(model.items(model.get(root, "sessions"))[1], "tabs"))[0];
    const of_tab = try std.json.Stringify.valueAlloc(a, model.get(tab, "floatingLayouts").?, .{});
    const of_window = try std.json.Stringify.valueAlloc(a, model.get(window, "floatingLayouts").?, .{});
    try testing.expectEqualStrings(of_window, of_tab);
}

test "stateJson: no floatingLayouts while no floating layer has a split (#572)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const view = try model.parseView(a, try parseValue(a, view_floating_json));
    var panes: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    const sessions = [_]model.Session{.{ .id = view.session, .label = view.label, .view = &view }};
    const text = try model.stateJson(testing.allocator, .{
        .status = .connected,
        .server = "rex.test.example",
        .sessions = &sessions,
        .session = view.session,
        .view = &view,
        .blocks = &panes,
    });
    defer testing.allocator.free(text);
    const window = model.items(model.get(try parseValue(a, text), "windows"))[0];
    try testing.expectEqual(@as(usize, 1), model.items(model.get(window, "floating")).len);
    try testing.expect(model.get(window, "floatingLayouts") == null);
}

test "parseView: a floating layer with a split and no box of its own has no tree (#594)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    // Rex gives every floating layer `bounds`. One with neither `bounds` nor a `rect` at its layout's root has only
    // its panes' places: the app would lay the tree out in the first pane's box.
    const panes = "\"split\":{\"direction\":\"horizontal\",\"ratio\":0.5," ++
        "\"before\":{\"rect\":[0.1,0.1,0.3,0.6],\"block_id\":\"block:x\"},\"after\":{\"rect\":[0.4,0.1,0.3,0.6],\"block_id\":\"block:y\"}}";
    const blocks = "\"blocks\":[{\"block_id\":\"block:x\"},{\"block_id\":\"block:y\"}]";
    const view = try model.parseView(a, try parseValue(a, "{\"session_id\":\"session:s\",\"revision\":1,\"windows\":[{\"window_id\":\"window:w\",\"layers\":[" ++
        "{\"layer_id\":\"layer:n\",\"kind\":\"floating\",\"layout\":{" ++ panes ++ "}," ++ blocks ++ "}," ++
        "{\"layer_id\":\"layer:r\",\"kind\":\"floating\",\"layout\":{\"rect\":[0.1,0.1,0.6,0.6]," ++ panes ++ "}," ++ blocks ++ "}]}]}"));
    const w = view.windows[0];
    // The panes of both are drawn, each where the server puts it.
    try testing.expectEqual(@as(usize, 4), w.floating.len);
    try testing.expectEqual(@as(?[4]f64, null), w.floating[0].bounds);
    try testing.expectEqual(@as(?[4]f64, null), w.floating[1].bounds);
    try testing.expectApproxEqAbs(@as(f32, 0.4), w.floating[1].x, 1e-6);
    // The tree goes along for the layer whose layout names its box, and for that one alone.
    try testing.expectEqual(@as(usize, 1), w.floating_layouts.len);
    try testing.expectEqualStrings("layer:r", w.floating_layouts[0].layer);
    try testing.expectEqual([4]f64{ 0.1, 0.1, 0.6, 0.6 }, w.floating[2].bounds.?);
}

test "tildePath and absolutePath shorten a Windows home with its backslash and read it back (#670)" {
    var buf: [64]u8 = undefined;
    var back: [64]u8 = undefined;
    const home = "C:\\Users\\me";
    const shown = model.tildePath(&buf, "C:\\Users\\me\\Projects", home);
    try testing.expectEqualStrings("~\\Projects", shown);
    try testing.expectEqualStrings("C:\\Users\\me\\Projects", model.absolutePath(&back, shown, home).?);
    try testing.expectEqualStrings("~", model.tildePath(&buf, "C:\\Users\\me", home));
    try testing.expectEqualStrings("C:\\Users\\me", model.absolutePath(&back, "~", home).?);
    // Another account whose name starts the same way is not under this home.
    try testing.expectEqualStrings("C:\\Users\\meow\\x", model.tildePath(&buf, "C:\\Users\\meow\\x", home));
    try testing.expectEqualStrings("C:\\Users\\meow", model.tildePath(&buf, "C:\\Users\\meow", home));
    // The separator stays as the host wrote it.
    try testing.expectEqualStrings("~/x", model.tildePath(&buf, "C:\\Users\\me/x", home));
    try testing.expectEqualStrings("C:\\Users\\me/x", model.absolutePath(&back, "~/x", home).?);
    try testing.expectEqualStrings("~\\x", model.tildePath(&buf, "C:/Users/me\\x", "C:/Users/me"));
    // A home that ends in its separator reads as the same directory, both ways.
    try testing.expectEqualStrings("~\\Projects", model.tildePath(&buf, "C:\\Users\\me\\Projects", "C:\\Users\\me\\"));
    try testing.expectEqualStrings("C:\\Users\\me\\Projects", model.absolutePath(&back, "~\\Projects", "C:\\Users\\me\\").?);
    // A share is a Windows home too.
    try testing.expectEqualStrings("~\\src", model.tildePath(&buf, "\\\\srv\\home\\me\\src", "\\\\srv\\home\\me"));
    try testing.expectEqualStrings("\\\\srv\\home\\me\\src", model.absolutePath(&back, "~\\src", "\\\\srv\\home\\me").?);
    // A drive with no root after it is not a place to start in.
    try testing.expect(model.absolutePath(&back, "~\\x", "C:") == null);
}

test "tildePath and absolutePath keep a backslash a POSIX home's name character (#670)" {
    var buf: [64]u8 = undefined;
    var back: [64]u8 = undefined;
    try testing.expectEqualStrings("~/x", model.tildePath(&buf, "/home/me/x", "/home/me"));
    try testing.expectEqualStrings("/home/me/x", model.absolutePath(&back, "~/x", "/home/me").?);
    // `me\x` is a sibling of `me` on a POSIX host, and `~\x` names no directory there.
    try testing.expectEqualStrings("/home/me\\x", model.tildePath(&buf, "/home/me\\x", "/home/me"));
    try testing.expect(model.absolutePath(&back, "~\\x", "/home/me") == null);
    // The root stays the root.
    try testing.expectEqualStrings("/etc", model.tildePath(&buf, "/etc", "/"));
}

/// Texts typed as the folder of new sessions, and whether each is a full path (`model.fullPath`). The
/// JVM tests' stand-in for the rule is held to these rows too (`FullPathStandInTest` in app/src/test
/// reads them from here).
const full_paths = [_]struct { path: []const u8, full: bool }{
    .{ .path = "/", .full = true },
    .{ .path = "/srv/work", .full = true },
    .{ .path = "/srv/work/", .full = true },
    .{ .path = "/srv/my folder", .full = true },
    .{ .path = "/srv/a\"b\\c/한글", .full = true },
    .{ .path = "C:\\", .full = true },
    .{ .path = "C:\\Users\\me\\src", .full = true },
    .{ .path = "d:/work", .full = true },
    .{ .path = "", .full = false },
    .{ .path = " /srv", .full = false },
    .{ .path = "~", .full = false },
    .{ .path = "~/src", .full = false },
    .{ .path = "$HOME/src", .full = false },
    .{ .path = "src", .full = false },
    .{ .path = "./src", .full = false },
    .{ .path = "../src", .full = false },
    .{ .path = "file:///srv", .full = false },
    .{ .path = "C", .full = false },
    .{ .path = "C:", .full = false },
    .{ .path = "C:src", .full = false },
    .{ .path = "1:\\src", .full = false },
    .{ .path = "\\src", .full = false },
    .{ .path = "\\\\server\\share", .full = false },
    .{ .path = "/srv/one\n/srv/two", .full = false },
    .{ .path = "/srv\t", .full = false },
    .{ .path = "/srv\x7f", .full = false },
};

test "fullPath: a path from the root or from a drive's, and no other text a server would start in the home folder for (#1335)" {
    for (full_paths) |row| testing.expectEqual(row.full, model.fullPath(row.path)) catch |err| {
        std.debug.print("path: {s}\n", .{row.path});
        return err;
    };
    // As long as a system opens one, and a byte more.
    var long: [std.fs.max_path_bytes]u8 = @splat('a');
    long[0] = '/';
    try testing.expect(model.fullPath(long[0 .. long.len - 1]));
    try testing.expect(!model.fullPath(&long));
}

test "a create's key is its 16 random bytes in lowercase hex, and two makes differ (#796)" {
    const low = protocol.createKey(.{ 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15 });
    const high = protocol.createKey(.{ 15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1, 0 });
    try testing.expectEqual(@as(usize, protocol.create_key_len), low.len);
    try testing.expectEqual(@as(usize, 16 * 2), low.len);
    try testing.expectEqualStrings("000102030405060708090a0b0c0d0e0f", &low);
    try testing.expectEqualStrings("0f0e0d0c0b0a09080706050403020100", &high);
}

test "every create builder writes the idempotency_key it is given, and only that member more (#796)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const bounds: [4]f64 = .{ 0.15, 0.15, 0.7, 0.7 };
    const Case = struct { name: []const u8, payload: []const u8, fields: []const []const u8 };
    const cases = [_]Case{
        .{ .name = "session.create", .payload = try protocol.createSession(a, "work", null, create_key), .fields = &.{ "label", "idempotency_key", "initial_windows" } },
        .{ .name = "session.create without a label", .payload = try protocol.createSession(a, null, null, create_key), .fields = &.{ "idempotency_key", "initial_windows" } },
        .{ .name = "session.create in a folder", .payload = try protocol.createSession(a, null, "/srv", create_key), .fields = &.{ "idempotency_key", "initial_windows" } },
        .{ .name = "session.new_window", .payload = try protocol.newWindow(a, session_id, null, create_key), .fields = &.{ "session_id", "idempotency_key", "layout", "focus" } },
        .{ .name = "session.new_window with a start", .payload = try protocol.newWindowWith(a, session_id, null, "/srv", .{ .shell = "fish" }, create_key), .fields = &.{ "session_id", "idempotency_key", "layout", "focus" } },
        .{ .name = "session.new_split", .payload = try protocol.newSplit(a, session_id, null, block_a, .below, null, create_key), .fields = &.{ "session_id", "anchor_id", "direction", "side", "idempotency_key", "layout", "focus" } },
        .{ .name = "session.new_layer", .payload = try protocol.newLayer(a, session_id, null, window_id, bounds, null, create_key), .fields = &.{ "session_id", "window_id", "bounds", "idempotency_key", "layout", "focus" } },
        .{ .name = "session.new_layer of the method check", .payload = try protocol.newLayerCheck(a, bounds, create_key), .fields = &.{ "session_id", "bounds", "idempotency_key", "layout", "focus" } },
        .{ .name = "session.new_window of a dock tab", .payload = try protocol.newDockTab(a, session_id, create_key), .fields = &.{ "session_id", "idempotency_key", "focus", "layout" } },
        .{ .name = "session.new_block of a tunnel", .payload = try protocol.newTunnel(a, session_id, null, "localhost", 8080, 47111, create_key), .fields = &.{ "session_id", "flavor", "idempotency_key", "options" } },
    };
    for (cases) |case| {
        errdefer std.debug.print("{s}: {s}\n", .{ case.name, case.payload });
        const p = try parseValue(a, case.payload);
        try expectFields(p, case.fields);
        try expectStr(p, "idempotency_key", create_key);
    }
    // The key is the caller's: another one is written as it is.
    try testing.expect(std.mem.indexOf(
        u8,
        try protocol.createSession(a, null, null, "ffffffffffffffffffffffffffffffff"),
        "\"idempotency_key\":\"ffffffffffffffffffffffffffffffff\"",
    ) != null);
}

// ------------------------------------------- blocks of other creators (#1220)

/// A revision-47 view: Rex's own terminal `block:t`, whose `ui` names `terminal`; the file
/// browser `block:p` of another creator, whose `ui` names a kind Velo does not know before
/// `terminal`; the speaker `block:s`, which presents no interface; a terminal block `block:e`
/// whose `ui` is empty; a terminal block `block:m` whose `ui` names only an unknown kind; an older
/// server's terminal `block:o` with no `ui`; and, in a minimized layer, the browser `block:h`,
/// unavailable, and the speaker `block:k`, with `ui` naming no terminal.
const view_with_plugins =
    \\{"session_id":"session:a","label":"a","revision":3,"active_window_id":"window:w","windows":[
    \\{"window_id":"window:w","label":"w","focused_block_id":"block:t","layers":[
    \\{"layer_id":"layer:l","kind":"tiled","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"block_id":"block:t"},"blocks":[
    \\{"block_id":"block:t","creator_name":"com.superlogical.terminal","label":"shell","ui":["terminal"]},
    \\{"block_id":"block:p","creator_name":"com.superlogical.fs","label":"browser","ui":["map","terminal"]},
    \\{"block_id":"block:s","creator_name":"com.superlogical.audio","label":"speaker"},
    \\{"block_id":"block:e","creator_name":"com.superlogical.terminal","label":"shell","ui":[]},
    \\{"block_id":"block:m","creator_name":"com.superlogical.terminal","label":"shell","ui":["map"]},
    \\{"block_id":"block:o","creator_name":"com.superlogical.terminal","label":"shell"}]},
    \\{"layer_id":"layer:min","state":"minimized","kind":"floating","bounds":[0.1,0.1,0.5,0.5],"blocks":[
    \\{"block_id":"block:h","creator_name":"com.superlogical.fs","label":"browser","ui":["terminal"],
    \\"availability":{"state":"unavailable","reason":"plugin_crashed","message":"  the plugin crashed  ","retry_at":"2026-12-20T10:00:00Z"}},
    \\{"block_id":"block:k","creator_name":"com.superlogical.audio","label":"speaker","ui":["audio"]}]}]}]}
;

fn drawnBlock(view: model.View, id: []const u8) !model.Block {
    for (view.windows) |w| for (w.blocks) |b| if (std.mem.eql(u8, b.id, id)) return b;
    return error.NoSuchBlock;
}

fn hiddenBlock(view: model.View, id: []const u8) !model.HiddenBlock {
    for (view.windows) |w| for (w.hidden) |h| if (std.mem.eql(u8, h.id, id)) return h;
    return error.NoSuchBlock;
}

test "parseView: a block is drawn as a terminal when its ui names one, and takes terminal methods only of Rex's own creator (#1220)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const view = try model.parseView(a, try parseValue(a, view_with_plugins));

    // Rex's own terminal: drawn as one, and the terminal methods are its.
    const shell = try drawnBlock(view, "block:t");
    try testing.expect(shell.terminal and shell.shellApi());
    // Another creator's block with `terminal` after a kind Velo does not know: drawn as a
    // terminal all the same, but it takes none of the terminal methods.
    const browser = try drawnBlock(view, "block:p");
    try testing.expect(browser.terminal);
    try testing.expect(!browser.shellApi());
    try testing.expect(browser.unavailable == null);
    // No interface at all, or an interface Velo does not know, is no terminal, whichever the creator.
    const speaker = try drawnBlock(view, "block:s");
    try testing.expect(!speaker.terminal and !speaker.shellApi());
    const empty = try drawnBlock(view, "block:e");
    try testing.expect(!empty.terminal and !empty.shellApi());
    const unknown = try drawnBlock(view, "block:m");
    try testing.expect(!unknown.terminal and !unknown.shellApi());
    // An older server names no `ui`: the creator decides, as before.
    const older = try drawnBlock(view, "block:o");
    try testing.expect(older.terminal and older.shellApi());

    // The minimized layer is read the same way, and says what keeps its browser unavailable.
    const crashed = try hiddenBlock(view, "block:h");
    try testing.expect(crashed.terminal and !crashed.shellApi());
    try testing.expectEqualStrings("the plugin crashed", crashed.unavailable.?);
    const muted = try hiddenBlock(view, "block:k");
    try testing.expect(!muted.terminal and !muted.shellApi());
    try testing.expect(muted.unavailable == null);
}

/// A view whose drawn layer holds the one block a row menu is asked of, and those it is not
/// (#1394): the file creator's browser `block:b`, under its browser flavor, `ui` naming a kind
/// Velo does not know before `terminal`; `block:o`, that creator's block under its other flavor;
/// `block:s`, the short form of the flavor; `block:f`, no flavor at all; `block:u`, the browser
/// flavor with no `ui`; `block:n`, the browser flavor whose `ui` is empty; `block:c`, the browser
/// flavor of a creator one letter off; `block:l`, a terminal of Rex's own creator that is only
/// labeled a browser; and Rex's own `block:t`. In a minimized layer, the browser `block:h` and
/// the browser flavor `block:m`, whose `ui` names no terminal.
const view_with_browsers =
    \\{"session_id":"session:a","label":"a","revision":3,"active_window_id":"window:w","windows":[
    \\{"window_id":"window:w","label":"w","focused_block_id":"block:b","layers":[
    \\{"layer_id":"layer:l","kind":"tiled","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"block_id":"block:b"},"blocks":[
    \\{"block_id":"block:b","creator_name":"com.superlogical.fs","flavor":"com.superlogical.fs.browser","label":"browser","ui":["map","terminal"]},
    \\{"block_id":"block:o","creator_name":"com.superlogical.fs","flavor":"com.superlogical.fs.fs","label":"browser","ui":["terminal"]},
    \\{"block_id":"block:s","creator_name":"com.superlogical.fs","flavor":"fs.browser","label":"browser","ui":["terminal"]},
    \\{"block_id":"block:f","creator_name":"com.superlogical.fs","label":"browser","ui":["terminal"]},
    \\{"block_id":"block:u","creator_name":"com.superlogical.fs","flavor":"com.superlogical.fs.browser","label":"browser"},
    \\{"block_id":"block:n","creator_name":"com.superlogical.fs","flavor":"com.superlogical.fs.browser","label":"browser","ui":[]},
    \\{"block_id":"block:c","creator_name":"com.superlogical.fsx","flavor":"com.superlogical.fs.browser","label":"browser","ui":["terminal"]},
    \\{"block_id":"block:l","creator_name":"com.superlogical.terminal","flavor":"com.superlogical.terminal.shell","label":"browser","ui":["terminal"]},
    \\{"block_id":"block:t","creator_name":"com.superlogical.terminal","label":"shell","ui":["terminal"]}]},
    \\{"layer_id":"layer:min","state":"minimized","kind":"floating","bounds":[0.1,0.1,0.5,0.5],"blocks":[
    \\{"block_id":"block:h","creator_name":"com.superlogical.fs","flavor":"com.superlogical.fs.browser","label":"browser","ui":["terminal"]},
    \\{"block_id":"block:m","creator_name":"com.superlogical.fs","flavor":"com.superlogical.fs.browser","label":"browser","ui":["map"]}]}]}]}
;

test "parseView: a block has a row menu only as the file creator's browser flavor drawn as a terminal, minimized or not (#1394)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const view = try model.parseView(a, try parseValue(a, view_with_browsers));

    const browser = try drawnBlock(view, "block:b");
    try testing.expect(browser.browser);
    try testing.expect(browser.terminal);
    try testing.expect(!browser.shellApi());
    // Another flavor of that creator, the short flavor, no flavor, no terminal `ui`, another
    // creator, or a label that says browser: none has a row menu.
    for ([_][]const u8{ "block:o", "block:s", "block:f", "block:u", "block:n", "block:c", "block:l", "block:t" }) |id| {
        const b = try drawnBlock(view, id);
        try testing.expect(!b.browser);
    }
    // A minimized browser is read the same way, and keeps it as the block the app names; the
    // minimized browser flavor without a terminal `ui` never has it.
    const hidden = try hiddenBlock(view, "block:h");
    try testing.expect(hidden.browser);
    try testing.expect(hidden.asBlock().browser);
    try testing.expect(!(try hiddenBlock(view, "block:m")).browser);
}

test "parseView: an unavailable block is told by its message, else its reason, else in plain words (#1220)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const cases = [_]struct { availability: []const u8, want: ?[]const u8 }{
        .{ .availability = "", .want = null },
        .{ .availability = ",\"availability\":null", .want = null },
        .{ .availability = ",\"availability\":{\"state\":\"starting\",\"reason\":\"plugin_starting\"}", .want = "plugin_starting" },
        .{ .availability = ",\"availability\":{\"state\":\"gone_fishing\",\"reason\":\"   \",\"message\":\"\"}", .want = "unavailable" },
        .{ .availability = ",\"availability\":\"down\"", .want = "unavailable" },
    };
    for (cases) |case| {
        const text = try std.fmt.allocPrint(a,
            \\{{"session_id":"session:a","windows":[{{"window_id":"window:w","layers":[{{"kind":"tiled",
            \\"layout":{{"block_id":"block:p"}},"blocks":[{{"block_id":"block:p","creator_name":"com.superlogical.fs","ui":["terminal"]{s}}}]}}]}}]}}
        , .{case.availability});
        const view = try model.parseView(a, try parseValue(a, text));
        const got = (try drawnBlock(view, "block:p")).unavailable;
        if (case.want) |want| try testing.expectEqualStrings(want, got.?) else try testing.expect(got == null);
    }
}

test "stateJson: a pane says terminalUi, terminalApi and unavailableReason only away from Rex's own terminal's defaults (#1220)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const view = try model.parseView(a, try parseValue(a, view_with_plugins));
    const infos: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    const sessions = [_]model.Session{.{ .id = "session:a", .label = "a", .view = &view }};
    const text = try model.stateJson(a, .{
        .status = .connected,
        .server = "rex.test.example",
        .sessions = &sessions,
        .session = "session:a",
        .view = &view,
        .blocks = &infos,
    });
    const root = try parseValue(a, text);
    const blocks = model.get(root, "blocks").?;
    const fields = [_][]const u8{ "terminalUi", "terminalApi", "unavailableReason" };

    // Rex's own terminals, new and old, read as they always did: none of the three.
    for ([_][]const u8{ "block:t", "block:o" }) |id| {
        const pane = blocks.object.get(id).?;
        for (fields) |name| try testing.expect(model.get(pane, name) == null);
    }
    // The browser is drawn as a terminal but takes no terminal methods.
    const browser = blocks.object.get("block:p").?;
    try testing.expect(model.get(browser, "terminalUi") == null);
    try testing.expectEqual(false, model.boolean(model.get(browser, "terminalApi")).?);
    try testing.expect(model.get(browser, "unavailableReason") == null);
    // The speaker and the terminal block with no terminal interface are neither.
    for ([_][]const u8{ "block:s", "block:e", "block:m", "block:k" }) |id| {
        const pane = blocks.object.get(id).?;
        try testing.expectEqual(false, model.boolean(model.get(pane, "terminalUi")).?);
        try testing.expectEqual(false, model.boolean(model.get(pane, "terminalApi")).?);
    }
    // The minimized browser says why it is unavailable.
    const crashed = blocks.object.get("block:h").?;
    try expectStr(crashed, "unavailableReason", "the plugin crashed");
    try testing.expectEqual(false, model.boolean(model.get(crashed, "terminalApi")).?);

    // A tab's terminalBlocks lists what is drawn as a terminal, not what takes terminal methods.
    const tab = model.items(model.get(model.items(model.get(root, "sessions"))[0], "tabs"))[0];
    var listed: std.ArrayList([]const u8) = .empty;
    for (model.items(model.get(tab, "terminalBlocks"))) |id| try listed.append(a, model.str(id).?);
    const want = [_][]const u8{ "block:t", "block:p", "block:o", "block:h" };
    try testing.expectEqual(want.len, listed.items.len);
    for (want, listed.items) |w, got| try testing.expectEqualStrings(w, got);
}

// ------------------------------------------- panes of another host (#1330)

/// A view at revision 48: `block:a` on the server's own machine; `block:b` on another host, and
/// beside it a floating `block:f`, a minimized `block:m`; `block:i`, which only says which machine
/// it runs as; `block:n` and `block:e`, whose `host` says nothing.
const view_with_hosts =
    \\{"session_id":"session:a","label":"a","revision":3,"active_window_id":"window:w","windows":[
    \\{"window_id":"window:w","label":"w","focused_block_id":"block:a","layers":[
    \\{"layer_id":"layer:l","kind":"tiled","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"block_id":"block:a"},"blocks":[
    \\{"block_id":"block:a","creator_name":"com.superlogical.terminal"},
    \\{"block_id":"block:b","creator_name":"com.superlogical.terminal","host_id":"0e9d6c1f-4a3b-4a52-9c85-2f6d3f6f2f10","host":"host:b"},
    \\{"block_id":"block:i","creator_name":"com.superlogical.terminal","host_id":"0e9d6c1f-4a3b-4a52-9c85-2f6d3f6f2f10"},
    \\{"block_id":"block:n","creator_name":"com.superlogical.terminal","host":null},
    \\{"block_id":"block:e","creator_name":"com.superlogical.terminal","host":""}]},
    \\{"layer_id":"layer:f","kind":"floating","bounds":[0.1,0.1,0.5,0.5],"layout":{"rect":[0,0,1,1],"block_id":"block:f"},"blocks":[
    \\{"block_id":"block:f","creator_name":"com.superlogical.terminal","host":"host:f"}]},
    \\{"layer_id":"layer:min","state":"minimized","kind":"floating","bounds":[0.1,0.1,0.5,0.5],"blocks":[
    \\{"block_id":"block:m","creator_name":"com.superlogical.terminal","host":"host:m"}]}]}]}
;

/// Which pane of `view_with_hosts` runs where; null for the server's own machine.
const panes_with_hosts = [_]struct { block: []const u8, host: ?[]const u8 }{
    .{ .block = "block:a", .host = null },
    .{ .block = "block:b", .host = "host:b" },
    .{ .block = "block:i", .host = null },
    .{ .block = "block:n", .host = null },
    .{ .block = "block:e", .host = null },
    .{ .block = "block:f", .host = "host:f" },
    .{ .block = "block:m", .host = "host:m" },
};

test "parseView: a pane's host is its server's record of it, drawn, floating or minimized, and nothing else says one (#1330)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const view = try model.parseView(a, try parseValue(a, view_with_hosts));
    for (panes_with_hosts) |pane| {
        errdefer std.debug.print("{s}\n", .{pane.block});
        const block = model.findBlock(&view, pane.block).?;
        if (pane.host) |record| try testing.expectEqualStrings(record, block.host.?) else try testing.expect(block.host == null);
    }
    // A minimized pane is found through its drawn form, which keeps the host.
    try testing.expectEqualStrings("host:m", (try hiddenBlock(view, "block:m")).host.?);
}

test "stateJson: a pane of another host names it, and one of the server's own machine says nothing (#1330)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const view = try model.parseView(a, try parseValue(a, view_with_hosts));
    const infos: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
    const sessions = [_]model.Session{.{ .id = "session:a", .label = "a", .view = &view }};
    const text = try model.stateJson(a, .{
        .status = .connected,
        .server = "rex.test.example",
        .sessions = &sessions,
        .session = "session:a",
        .view = &view,
        .blocks = &infos,
    });
    const blocks = model.get(try parseValue(a, text), "blocks").?;
    for (panes_with_hosts) |pane| {
        errdefer std.debug.print("{s}\n", .{pane.block});
        const listed = blocks.object.get(pane.block).?;
        if (pane.host) |record| try expectStr(listed, "rexHost", record) else try testing.expect(model.get(listed, "rexHost") == null);
    }
}

test "a create for a pane of another host names it at the top, and one for the server's own machine is as it always was (#1330)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const start = "{\"session_id\":\"" ++ session_id ++ "\"";
    const tunnel = ",\"flavor\":\"com.superlogical.tunnel.dial\",\"idempotency_key\":\"" ++ create_key ++
        "\",\"options\":{\"host\":\"localhost\",\"port\":8080,\"client_address\":\"127.0.0.1:47111\"}}";
    const files = ",\"flavor\":\"com.superlogical.fs.fs\",\"label\":\"Velo upload\",\"options\":{\"working_dir\":\"/srv\"}}";
    const helper = ",\"flavor\":\"com.superlogical.terminal.shell\",\"label\":\"Velo upload\",\"options\":{\"shell\":\"none\",\"command\":[\"true\"]," ++
        "\"cwd\":\"/srv\",\"login\":false,\"exit\":{\"on_completion\":false,\"quick_exit_threshold_ms\":0}}}";
    inline for (.{ .{ null, "" }, .{ "host:b", ",\"host\":\"host:b\"" } }) |case| {
        const rex_host: ?[]const u8, const named = case;
        try testing.expectEqualStrings(start ++ named ++ tunnel, try protocol.newTunnel(a, session_id, rex_host, "localhost", 8080, 47111, create_key));
        try testing.expectEqualStrings(start ++ named ++ files, try protocol.newFsBlock(a, session_id, rex_host, "/srv"));
        try testing.expectEqualStrings(start ++ named ++ helper, try protocol.newHelper(a, session_id, rex_host, "/srv", &.{"true"}));
    }
}

test "block.event: a key carries every field client.key names, in its order, and a paste carries its text as it is (#1220)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    // The arrow key a file browser was driven with on a 1.1.0-preview.1 server.
    try testing.expectEqualStrings(
        \\{"session_id":"session:a","block_id":"block:p","event":{"type":"key","payload":{"key":"arrow_down","mods":"","consumed_mods":"","text":"","unshifted_codepoint":0,"composing":false,"action":"press"}}}
    , try protocol.blockKey(a, "session:a", "block:p", .{ .key = "arrow_down", .mods = "", .consumed_mods = "", .text = "", .unshifted_codepoint = 0, .composing = false, .action = "press" }));
    // Never wrapped in paste marks, and a line break stays one.
    try testing.expectEqualStrings(
        \\{"session_id":"session:a","block_id":"block:p","event":{"type":"paste","payload":{"text":"one\ntwo"}}}
    , try protocol.blockPaste(a, "session:a", "block:p", "one\ntwo"));
    try testing.expectEqualStrings(
        \\{"session_id":"session:a","block_id":"block:p","event":{"type":"focus","payload":{"action":"out"}}}
    , try protocol.blockFocus(a, "session:a", "block:p", false));
}

test "BlockKeys: Android key events are named as client.key names them (#1220)" {
    var scratch: block_keys.Scratch = .{};
    // KEYCODE_DPAD_DOWN, nothing held.
    var k = block_keys.key(&scratch, 20, 0, 0, "press");
    try testing.expectEqualStrings("arrow_down", k.key);
    try testing.expectEqualStrings("", k.mods);
    try testing.expectEqualStrings("", k.text);
    try testing.expectEqual(@as(u21, 0), k.unshifted_codepoint);
    // Shift with KEYCODE_A types `A`: shift is held and is what the layout used; a is what the key types without it.
    k = block_keys.key(&scratch, 29, 0x1 | 0x40, 'A', "press");
    try testing.expectEqualStrings("key_a", k.key);
    try testing.expectEqualStrings("shift", k.mods);
    try testing.expectEqualStrings("shift", k.consumed_mods);
    try testing.expectEqualStrings("A", k.text);
    try testing.expectEqual(@as(u21, 'a'), k.unshifted_codepoint);
    // Letting it go types nothing.
    k = block_keys.key(&scratch, 29, 0x1 | 0x40, 'A', "release");
    try testing.expectEqualStrings("", k.text);
    try testing.expectEqualStrings("", k.consumed_mods);
    // Right Ctrl with C, Num Lock on: in the server's order, with the side named last.
    k = block_keys.key(&scratch, 31, 0x1000 | 0x4000 | 0x200000, 0, "press");
    try testing.expectEqualStrings("key_c", k.key);
    try testing.expectEqualStrings("ctrl+num_lock+ctrl_side", k.mods);
    try testing.expectEqualStrings("", k.text);
    // A dead key starts a composition and types nothing yet.
    k = block_keys.key(&scratch, 75, 0, 0x8000_0000 | 0x00B4, "press");
    try testing.expectEqualStrings("quote", k.key);
    try testing.expect(k.composing);
    try testing.expectEqualStrings("", k.text);
    // A key with no name of its own still types what it types.
    k = block_keys.key(&scratch, 0, 0, 0xAC00, "press");
    try testing.expectEqualStrings("unidentified", k.key);
    try testing.expectEqualStrings("\u{AC00}", k.text);
    try testing.expectEqualStrings("repeat", block_keys.action(2).?);
    try testing.expect(block_keys.action(3) == null);
}

test "BlockKeys: a character typed without a key and with a modifier names the key that types it (#1326)" {
    var scratch: block_keys.Scratch = .{};
    const ctrl: i32 = 0x1000 | 0x2000;
    // Ctrl armed on the key bar, Space on the soft keyboard.
    var k = block_keys.key(&scratch, 0, ctrl, ' ', "press");
    try testing.expectEqualStrings("space", k.key);
    try testing.expectEqualStrings("ctrl", k.mods);
    try testing.expectEqualStrings("", k.consumed_mods);
    try testing.expectEqualStrings(" ", k.text);
    try testing.expectEqual(@as(u21, ' '), k.unshifted_codepoint);
    // `?` is Shift with the slash key, which used that Shift for it.
    k = block_keys.key(&scratch, 0, ctrl, '?', "press");
    try testing.expectEqualStrings("slash", k.key);
    try testing.expectEqualStrings("shift+ctrl", k.mods);
    try testing.expectEqualStrings("shift", k.consumed_mods);
    try testing.expectEqualStrings("?", k.text);
    try testing.expectEqual(@as(u21, '/'), k.unshifted_codepoint);
    // Letting it go names the same key.
    k = block_keys.key(&scratch, 0, ctrl, '?', "release");
    try testing.expectEqualStrings("slash", k.key);
    try testing.expectEqualStrings("shift+ctrl", k.mods);
    try testing.expectEqualStrings("", k.consumed_mods);
    // Enter typed as a character is the Enter key.
    k = block_keys.key(&scratch, 0, ctrl, '\n', "press");
    try testing.expectEqualStrings("enter", k.key);
    try testing.expectEqualStrings("", k.text);
    try testing.expectEqual(@as(u21, 0), k.unshifted_codepoint);
    // A character with no key of its own says which it is, for the modifier to go with it.
    k = block_keys.key(&scratch, 0, ctrl, 'é', "press");
    try testing.expectEqualStrings("unidentified", k.key);
    try testing.expectEqualStrings("ctrl", k.mods);
    try testing.expectEqualStrings("é", k.text);
    try testing.expectEqual(@as(u21, 'é'), k.unshifted_codepoint);
    // A full-width character is its ASCII one.
    k = block_keys.key(&scratch, 0, ctrl, '？', "press");
    try testing.expectEqualStrings("slash", k.key);
    try testing.expectEqualStrings("shift+ctrl", k.mods);
    try testing.expectEqualStrings("shift", k.consumed_mods);
    try testing.expectEqualStrings("?", k.text);
    k = block_keys.key(&scratch, 0, ctrl, 'ｃ', "press");
    try testing.expectEqualStrings("key_c", k.key);
    // Hangul stays text.
    k = block_keys.key(&scratch, 0, ctrl, 0xD55C, "press");
    try testing.expectEqualStrings("unidentified", k.key);
    try testing.expectEqualStrings("한", k.text);
    try testing.expectEqual(@as(u21, 0), k.unshifted_codepoint);
}

test "BlockKeys: right Alt that typed the character is used up by it, and any other Alt is not (#1327)" {
    var scratch: block_keys.Scratch = .{};
    const alt_gr: i32 = 0x2 | 0x20;
    // AZERTY: AltGr+0 is @. Alt is held, and is what the layout used for it.
    for ([_][]const u8{ "press", "repeat" }) |act| {
        const k = block_keys.key(&scratch, 7, alt_gr, '@', act);
        try testing.expectEqualStrings("digit_0", k.key);
        try testing.expectEqualStrings("alt+alt_side", k.mods);
        try testing.expectEqualStrings("alt", k.consumed_mods);
        try testing.expectEqualStrings("@", k.text);
    }
    // With Shift both are used; Ctrl never is.
    try testing.expectEqualStrings("shift+alt", block_keys.key(&scratch, 33, alt_gr | 0x1, 'É', "press").consumed_mods);
    try testing.expectEqualStrings("alt", block_keys.key(&scratch, 7, alt_gr | 0x1000, '@', "press").consumed_mods);
    // Nothing is used up where nothing is typed: a release, a dead key, and right Alt on a US layout, which types none.
    try testing.expectEqualStrings("", block_keys.key(&scratch, 7, alt_gr, '@', "release").consumed_mods);
    try testing.expectEqualStrings("", block_keys.key(&scratch, 9, alt_gr, 0x8000_0000 | 0x02DC, "press").consumed_mods);
    try testing.expectEqualStrings("", block_keys.key(&scratch, 7, alt_gr, 0, "press").consumed_mods);
    // Left Alt stays Alt, also with a character of its own.
    try testing.expectEqualStrings("", block_keys.key(&scratch, 31, 0x2 | 0x10, 'ç', "press").consumed_mods);
}

test "BlockKeys: a character typed alone is the key that types it, and longer or composed text stays text (#1384)" {
    const Want = struct { []const u8, []const u8, []const u8, u21 };
    for ([_]Want{
        .{ "j", "key_j", "", 'j' },
        // As a keyboard types them, with the Shift they take.
        .{ "G", "key_g", "shift", 'g' },
        .{ "?", "slash", "shift", '/' },
        .{ "/", "slash", "", '/' },
        .{ "2", "digit_2", "", '2' },
        .{ " ", "space", "", ' ' },
        // No key of a US keyboard types these: they say which they are.
        .{ "é", "unidentified", "", 'é' },
        .{ "É", "unidentified", "shift", 'é' },
        .{ "\u{1F600}", "unidentified", "", 0x1F600 },
    }) |w| {
        const typed, const key, const mods, const unshifted = w;
        var steps: block_keys.Typed = .{ .text = typed };
        const named = steps.next().?.key;
        try testing.expectEqualStrings(key, named.key);
        try testing.expectEqualStrings(mods, named.mods);
        try testing.expectEqual(unshifted, named.unshifted);
        try testing.expectEqualStrings(typed, named.text);
        try testing.expect(steps.next() == null);
    }
    // A Hangul syllable, a jamo, a Han character; two letters; a letter with a combining accent.
    for ([_][]const u8{ "한", "ㅓ", "漢", "jj", "e\u{301}" }) |text| {
        var steps: block_keys.Typed = .{ .text = text };
        try testing.expectEqualStrings(text, steps.next().?.text);
        try testing.expect(steps.next() == null);
    }
}

test "BlockKeys: typed text pastes its runs and presses the keys of its control characters, and a terminal sequence is not typable (#1220)" {
    const text = "ls\r\nx\ty\x7f\x03";
    try testing.expect(block_keys.typable(text));
    var steps: block_keys.Typed = .{ .text = text };
    const Want = union(enum) { text: []const u8, key: struct { []const u8, []const u8, []const u8 } };
    // A character with only control characters beside it is its key too, as in a macro of `j` and Return (#1384).
    const want = [_]Want{
        .{ .text = "ls" },                    .{ .key = .{ "enter", "", "" } },
        .{ .key = .{ "key_x", "", "x" } },    .{ .key = .{ "tab", "", "" } },
        .{ .key = .{ "key_y", "", "y" } },    .{ .key = .{ "backspace", "", "" } },
        .{ .key = .{ "key_c", "ctrl", "" } },
    };
    for (want) |w| {
        const step = steps.next() orelse return error.TestExpectedEqual;
        switch (w) {
            .text => |expected| try testing.expectEqualStrings(expected, step.text),
            .key => |named| {
                try testing.expectEqualStrings(named[0], step.key.key);
                try testing.expectEqualStrings(named[1], step.key.mods);
                try testing.expectEqualStrings(named[2], step.key.text);
            },
        }
    }
    try testing.expect(steps.next() == null);
    // Escape alone is the Escape key.
    try testing.expect(block_keys.typable("\x1b"));
    var escape: block_keys.Typed = .{ .text = "\x1b" };
    try testing.expectEqualStrings("escape", escape.next().?.key.key);
    try testing.expect(escape.next() == null);
    // Keys a terminal encodes, and controls no key types, are not typed as text.
    try testing.expect(!block_keys.typable("\x1b[A"));
    try testing.expect(!block_keys.typable("a\x1bb"));
    try testing.expect(!block_keys.typable("nul\x00"));
    try testing.expect(!block_keys.typable("c1\u{85}"));
    try testing.expect(block_keys.typable("한글 text"));
}

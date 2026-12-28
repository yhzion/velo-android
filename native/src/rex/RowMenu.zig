//! What a person can do with one row of another creator's file browser (#1394), for the menu the
//! pane shows where a finger rests: read from what the block answers to its method
//! `com.superlogical.fs.menu`, asked at a cell of its grid. Older servers can refuse the method;
//! the core then answers `none`. Pure: no I/O.
//!
//! - Every row runs one of three known actions (`open_entry`, `rename`, `copy_path`), each on the
//!   same absolute path. Whatever else the block lists is left out. A known action whose arguments
//!   are not exactly one absolute path, or one on another path than the first, makes the whole
//!   menu unsupported (`read` gives null): Velo shows one target and never mixes two.
//! - Titles come from a fixed table per action, not from the block, so no title can stand in for
//!   another action. The app shows `path` as its base name, plain.
//! - A row with `disabled_reason` set, even to an empty string, cannot run: `action` gives null.
//! - Separators stay between rows only: none leads, trails or follows another.
//! - `request` is the `payload` of the `menu_method` request, the cell under `args.at`. `action` is
//!   the `payload` of the one `client.action` request the core sends for a row of a shown menu;
//!   nothing here sends, keys or clicks.

const std = @import("std");
const json = std.json;
const Allocator = std.mem.Allocator;
const Value = json.Value;
const model = @import("model.zig");
const get = model.get;
const str = model.str;

/// The method that asks a file browser what a person can do with the row at a cell of its grid.
pub const menu_method = "com.superlogical.fs.menu";

/// The creator whose actions `action` words: `<creator>.<name>`.
const creator = "com.superlogical.fs";

/// The most items a reply may list, separators and rows left out counted; more is unsupported.
pub const max_items = 16;

/// One row of the menu as the app shows it. Its place among `Menu.rows` is what `action` takes.
pub const Row = struct {
    title: []const u8 = "",
    separator: bool = false,
    /// Set, even to an empty string, when the row cannot run now: the block's reason.
    disabledReason: ?[]const u8 = null,
    /// The row is Copy Path, which the app answers by copying `Menu.path` itself (#1394).
    copyPath: bool = false,
};

/// A menu read from a reply. Everything in it lives in the arena `read` was given.
pub const Menu = struct {
    /// The absolute path every action is on.
    path: []const u8,
    rows: []const Row,
    /// For each row the short name of its action, null for a separator. Never shown: `action`
    /// words a request from it and `path` only.
    actions: []const ?[]const u8,
};

/// The actions Velo runs, each with the title its row shows whatever the block calls it.
const Known = struct { name: []const u8, title: []const u8 };
const known = [_]Known{
    .{ .name = "open_entry", .title = "Open" },
    .{ .name = "rename", .title = "Rename" },
    .{ .name = "copy_path", .title = "Copy Path" },
};

fn knownAction(name: []const u8) ?Known {
    for (known) |entry| if (std.mem.eql(u8, entry.name, name)) return entry;
    return null;
}

/// The menu in the answer `payload` of `menu_method` (`{"items":[...]}`), or null when the block
/// lists nothing Velo runs or anything Velo cannot read as one menu. Everything lives in `arena`.
pub fn read(arena: Allocator, payload: []const u8) !?Menu {
    const value = json.parseFromSliceLeaky(Value, arena, payload, .{ .allocate = .alloc_always }) catch return null;
    const listed = model.items(get(value, "items"));
    if (listed.len > max_items) return null;
    var rows: std.ArrayList(Row) = .empty;
    var actions: std.ArrayList(?[]const u8) = .empty;
    var path: ?[]const u8 = null;
    for (listed) |item| {
        if (model.boolean(get(item, "separator")) orelse false) {
            // Between rows only: none leads or follows another; one that trails goes below.
            if (rows.items.len == 0 or rows.items[rows.items.len - 1].separator) continue;
            try rows.append(arena, .{ .separator = true });
            try actions.append(arena, null);
            continue;
        }
        if (get(item, "items") != null or (model.boolean(get(item, "destructive")) orelse false)) continue;
        const entry = knownAction(str(get(item, "action")) orelse continue) orelse continue;
        const args = get(item, "args") orelse return null;
        if (args != .object or args.object.count() != 1) return null;
        const target = str(args.object.get("path") orelse return null) orelse return null;
        if (!absolute(target)) return null;
        if (path) |first| {
            if (!std.mem.eql(u8, first, target)) return null;
        } else path = target;
        const reason: ?[]const u8 = if (get(item, "disabled_reason")) |v| str(v) orelse "" else null;
        try rows.append(arena, .{
            .title = entry.title,
            .disabledReason = reason,
            .copyPath = std.mem.eql(u8, entry.name, "copy_path"),
        });
        try actions.append(arena, entry.name);
    }
    while (rows.items.len > 0 and rows.items[rows.items.len - 1].separator) {
        _ = rows.pop();
        _ = actions.pop();
    }
    const first = path orelse return null;
    return .{ .path = first, .rows = rows.items, .actions = actions.items };
}

/// Whether `path` is one absolute path on a Unix host or a Windows one: from the root (`/work`),
/// a drive (`C:\work`, `C:/work`) or a share (`\\host\work`, `//host/work`), in plain characters.
fn absolute(path: []const u8) bool {
    if (path.len == 0) return false;
    for (path) |c| if (c < 0x20 or c == 0x7f) return false;
    switch (path[0]) {
        '/' => return true,
        '\\' => return path.len >= 2 and path[1] == '\\',
        else => {},
    }
    return path.len >= 3 and std.ascii.isAlphabetic(path[0]) and path[1] == ':' and (path[2] == '/' or path[2] == '\\');
}

/// The `payload` of the `menu_method` request for the cell (`x`, `y`) of the block's grid. Owned by `gpa`.
pub fn request(gpa: Allocator, session: []const u8, block: []const u8, x: u16, y: u16) ![]u8 {
    return json.Stringify.valueAlloc(gpa, .{ .session_id = session, .block_id = block, .args = .{ .at = .{ .x = x, .y = y } } }, .{});
}

/// The `payload` of the one `client.action` request for row `item` of a shown `menu`. Null for a
/// separator, a row that cannot run now, or a row the menu does not have: nothing is sent. Owned by `gpa`.
pub fn action(gpa: Allocator, menu: Menu, item: u32, session: []const u8, block: []const u8) !?[]u8 {
    if (item >= menu.rows.len or item >= menu.actions.len) return null;
    const short = menu.actions[item] orelse return null;
    if (menu.rows[item].disabledReason != null) return null;
    const name = try std.mem.concat(gpa, u8, &.{ creator, ".", short });
    defer gpa.free(name);
    return try json.Stringify.valueAlloc(gpa, .{ .session_id = session, .block_id = block, .action = name, .args = .{ .path = menu.path } }, .{});
}

const testing = std.testing;

/// The `items` of the snapshot's `menu.distinct_cell` reply (1.1.0-snapshot.3930).
const snapshot_items =
    \\{"items":[{"title":"Open","action":"open_entry","args":{"path":"/work/home/work/zeta.txt"}},
    \\{"title":"Rename","action":"rename","args":{"path":"/work/home/work/zeta.txt"}},
    \\{"separator":true},
    \\{"title":"Copy Path","action":"copy_path","args":{"path":"/work/home/work/zeta.txt"}}]}
;

fn unsupported(a: Allocator, payload: []const u8) !void {
    const menu = try read(a, payload);
    try testing.expect(menu == null);
}

test "RowMenu: the snapshot's reply is one path and four rows, the separator third and Copy Path last (#1394 N2)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const menu = (try read(arena.allocator(), snapshot_items)).?;
    try testing.expectEqualStrings("/work/home/work/zeta.txt", menu.path);
    try testing.expectEqual(@as(usize, 4), menu.rows.len);
    try testing.expectEqual(@as(usize, 4), menu.actions.len);
    try testing.expectEqualStrings("Open", menu.rows[0].title);
    try testing.expectEqualStrings("open_entry", menu.actions[0].?);
    try testing.expectEqualStrings("Rename", menu.rows[1].title);
    try testing.expectEqualStrings("rename", menu.actions[1].?);
    try testing.expect(menu.rows[2].separator);
    try testing.expect(menu.actions[2] == null);
    try testing.expectEqualStrings("Copy Path", menu.rows[3].title);
    try testing.expectEqualStrings("copy_path", menu.actions[3].?);
    try testing.expect(menu.rows[3].copyPath);
    for (menu.rows[0..3]) |row| try testing.expect(!row.copyPath);
    for (menu.rows) |row| try testing.expect(row.disabledReason == null);
}

test "RowMenu: a known action on a path that is not one absolute path, or on a second path, makes the menu unsupported (#1394 N2)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    for ([_][]const u8{
        "{\"items\":[{\"action\":\"rename\",\"args\":{\"path\":\"work/zeta.txt\"}}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":{\"path\":\"./zeta.txt\"}}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":{\"path\":\"~/zeta.txt\"}}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":{\"path\":\"\"}}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":{\"path\":7}}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":{\"path\":null}}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":{\"path\":[\"/t/zeta.txt\"]}}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":{\"path\":\"/t/zeta.txt\",\"other\":1}}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":{\"other\":\"/t/zeta.txt\"}}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":{}}]}",
        "{\"items\":[{\"action\":\"rename\"}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":{\"path\":\"/a\"},\"destructive\":true}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":{\"path\":\"/a\"},\"items\":[]}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":null}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":\"/t/zeta.txt\"}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":[\"/t/zeta.txt\"]}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":{\"path\":\"/t/a\\nb\"}}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":{\"path\":\"C:zeta.txt\"}}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":{\"path\":\"\\\\zeta.txt\"}}]}",
        "{\"items\":[{\"action\":\"open_entry\",\"args\":{\"path\":\"/t/zeta.txt\"}},{\"action\":\"rename\",\"args\":{\"path\":\"/t/beta.txt\"}}]}",
        "{\"items\":[{\"action\":\"rename\",\"args\":{\"path\":\"/t/zeta.txt\"}},{\"separator\":true},{\"action\":\"copy_path\",\"args\":{\"path\":\"/t/zeta.txt/\"}}]}",
    }) |payload| try unsupported(a, payload);
}

test "RowMenu: a list of more than 16 items, nothing to run, or an answer that is no list is unsupported (#1394 N2)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const row: []const u8 = "{\"action\":\"rename\",\"args\":{\"path\":\"/t/zeta.txt\"}}";
    const items: [17][]const u8 = @splat(row);
    for ([_]usize{ 16, 17 }) |count| {
        const payload = try std.fmt.allocPrint(a, "{{\"items\":[{s}]}}", .{try std.mem.join(a, ",", items[0..count])});
        const menu = try read(a, payload);
        if (count == 16) try testing.expectEqual(@as(usize, 16), menu.?.rows.len) else try testing.expect(menu == null);
    }
    for ([_][]const u8{
        "{}",                                                         "{\"items\":null}", "{\"items\":\"rename\"}",             "[]",                                                                                               "null", "not json", "",
        "{\"error\":{\"code\":\"method_not_found\",\"status\":404}}", "{\"items\":[]}",   "{\"items\":[{\"separator\":true}]}", "{\"items\":[{\"action\":\"delete\",\"args\":{\"path\":\"/t/zeta.txt\"}},{\"action\":\"close\"}]}",
    }) |payload| try unsupported(a, payload);
}

test "RowMenu: actions Velo does not run are left out, and separators stay between rows only (#1394 N2)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const open = "{\"action\":\"open_entry\",\"args\":{\"path\":\"/t/zeta.txt\"}}";
    const rename = "{\"action\":\"rename\",\"args\":{\"path\":\"/t/zeta.txt\"}}";
    const parts = [_][]const u8{
        "\"x\"",                                                                           "7",
        open,                                                                              "{\"separator\":true}",
        "{\"action\":\"com.superlogical.fs.rename\",\"args\":{\"path\":\"/t/zeta.txt\"}}", "{\"action\":\"delete\",\"args\":{\"path\":\"/t/zeta.txt\"}}",
        "{\"action\":\"submenu\",\"args\":{\"path\":\"/t/zeta.txt\"}}",                    "{\"title\":\"Rename\"}",
        "{\"action\":7}",                                                                  "{\"separator\":\"yes\"}",
        rename,                                                                            "{\"separator\":true}",
        "{\"separator\":true}",                                                            "{\"separator\":true,\"action\":\"rename\",\"args\":{\"path\":\"/t/zeta.txt\"}}",
        "{\"action\":\"copy_path\",\"args\":{\"path\":\"/t/zeta.txt\"}}",                  "{\"separator\":true}",
    };
    const menu = (try read(a, try std.mem.concat(a, u8, &.{ "{\"items\":[", try std.mem.join(a, ",", &parts), "]}" }))).?;
    try testing.expectEqual(@as(usize, 5), menu.rows.len);
    try testing.expectEqualStrings("open_entry", menu.actions[0].?);
    try testing.expectEqualStrings("rename", menu.actions[2].?);
    try testing.expectEqualStrings("copy_path", menu.actions[4].?);
    for ([_]u32{ 1, 3 }) |item| {
        try testing.expect(menu.rows[item].separator and menu.actions[item] == null);
        try testing.expect((try action(testing.allocator, menu, item, "s", "block:p")) == null);
    }
}

test "RowMenu: titles are the action's own, and a disabled reason, even empty, keeps the row from running (#1394 N2, N6)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const menu = (try read(arena.allocator(),
        \\{"items":[{"title":"Delete everything","action":"open_entry","args":{"path":"C:\\work\\zeta.txt"}},
        \\{"title":"","action":"rename","args":{"path":"C:\\work\\zeta.txt"},"disabled_reason":""},
        \\{"action":"copy_path","args":{"path":"C:\\work\\zeta.txt"},"disabled_reason":"Not yours to copy"},
        \\{"action":"open_entry","args":{"path":"C:\\work\\zeta.txt"},"disabled_reason":null},
        \\{"action":"rename","args":{"path":"C:\\work\\zeta.txt"},"disabled_reason":3}]}
    )).?;
    try testing.expectEqual(@as(usize, 5), menu.rows.len);
    try testing.expectEqualStrings("Open", menu.rows[0].title);
    try testing.expect(menu.rows[0].disabledReason == null);
    try testing.expectEqualStrings("Rename", menu.rows[1].title);
    try testing.expectEqualStrings("", menu.rows[1].disabledReason.?);
    try testing.expectEqualStrings("Copy Path", menu.rows[2].title);
    try testing.expectEqualStrings("Not yours to copy", menu.rows[2].disabledReason.?);
    try testing.expect(menu.rows[2].copyPath);
    try testing.expectEqualStrings("", menu.rows[3].disabledReason.?);
    try testing.expectEqualStrings("", menu.rows[4].disabledReason.?);
    for ([_]u32{ 1, 2, 3, 4 }) |item| try testing.expect((try action(testing.allocator, menu, item, "s", "block:p")) == null);
    const got = (try action(testing.allocator, menu, 0, "s", "block:p")).?;
    defer testing.allocator.free(got);
    try testing.expectEqualStrings("{\"session_id\":\"s\",\"block_id\":\"block:p\",\"action\":\"com.superlogical.fs.open_entry\",\"args\":{\"path\":\"C:\\\\work\\\\zeta.txt\"}}", got);
}

test "RowMenu: one absolute path as a Unix or a Windows host words it, and no other (#1394 N2)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    for ([_][]const u8{ "/t/zeta.txt", "/", "//host/work/zeta.txt", "C:\\work\\zeta.txt", "C:/work/zeta.txt", "C:\\", "\\\\host\\work\\zeta.txt", "/t/제타.txt" }) |p| {
        const payload = try std.fmt.allocPrint(a, "{{\"items\":[{{\"action\":\"rename\",\"args\":{{\"path\":{s}}}}}]}}", .{try json.Stringify.valueAlloc(a, p, .{})});
        try testing.expectEqualStrings(p, (try read(a, payload)).?.path);
    }
    for ([_][]const u8{ "zeta.txt", "./zeta.txt", "../zeta.txt", "C:zeta.txt", "\\zeta.txt", "C:", "~/zeta.txt", "/t/zeta\u{7f}", "/t/\tzeta.txt", "" }) |p| {
        const payload = try std.fmt.allocPrint(a, "{{\"items\":[{{\"action\":\"rename\",\"args\":{{\"path\":{s}}}}}]}}", .{try json.Stringify.valueAlloc(a, p, .{})});
        try unsupported(a, payload);
    }
}

test "RowMenu: the request is the method's payload with the cell under args.at, nested, and nothing else (#1394 N1)" {
    const got = try request(testing.allocator, "s", "block:p", 1, 7);
    defer testing.allocator.free(got);
    try testing.expectEqualStrings("{\"session_id\":\"s\",\"block_id\":\"block:p\",\"args\":{\"at\":{\"x\":1,\"y\":7}}}", got);
    const edge = try request(testing.allocator, "s", "b", 0, 65535);
    defer testing.allocator.free(edge);
    try testing.expectEqualStrings("{\"session_id\":\"s\",\"block_id\":\"b\",\"args\":{\"at\":{\"x\":0,\"y\":65535}}}", edge);
}

test "RowMenu: one action request carries the full name and the menu's path; a separator or a row the menu lacks sends nothing (#1394 N6)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const menu = (try read(a, snapshot_items)).?;
    for ([_]struct { item: u32, name: []const u8 }{ .{ .item = 0, .name = "open_entry" }, .{ .item = 1, .name = "rename" }, .{ .item = 3, .name = "copy_path" } }) |row| {
        const got = (try action(testing.allocator, menu, row.item, "s", "block:p")).?;
        defer testing.allocator.free(got);
        const expected = try std.fmt.allocPrint(a, "{{\"session_id\":\"s\",\"block_id\":\"block:p\",\"action\":\"com.superlogical.fs.{s}\",\"args\":{{\"path\":\"/work/home/work/zeta.txt\"}}}}", .{row.name});
        try testing.expectEqualStrings(expected, got);
    }
    for ([_]u32{ 2, 4, std.math.maxInt(u32) }) |item| try testing.expect((try action(testing.allocator, menu, item, "s", "block:p")) == null);
}

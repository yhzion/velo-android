//! What a person can do with a block of another creator now (#1388), for the pane menu's Block
//! Actions: read from what the block answers to its method `shortcuts` and what the server says
//! of its methods in `session.describe_block`. Pure: no I/O.

const std = @import("std");
const model = @import("model.zig");
const Allocator = std.mem.Allocator;
const Value = std.json.Value;
const get = model.get;
const str = model.str;

/// The method that lists what a block can do now. Rex's file browser and file viewer have it,
/// the viewer from 1.1.0-preview.4 on.
pub const list_method = "shortcuts";

/// The most items a menu gets: Rex's own blocks list about twenty actions, and a plugin may answer anything.
const max_actions = 64;

/// One item of the menu. The app sends `method` and `args` back as they are (`blockAction`), or,
/// where `press` is set, types that character into the block instead.
pub const Action = struct {
    title: []const u8,
    /// The method's full name, `<creator>.<method>`.
    method: []const u8,
    args: ?Value = null,
    /// The method needs an argument the action does not bring. Its key opens the text field in
    /// the block where the person types it.
    press: ?[]const u8 = null,
    /// It turns something on or off, and that is on now.
    checked: bool = false,
    /// Why it cannot be done now, in the block's words.
    disabledReason: ?[]const u8 = null,
};

/// The full name of the described block's `list_method`; null for a block that has none.
pub fn listMethod(arena: Allocator, described: Value) !?[]const u8 {
    const creator = str(get(get(described, "block") orelse .null, "creator_name")) orelse return null;
    if ((get(methodsOf(described), list_method) orelse .null) != .object) return null;
    return try fullName(arena, creator, list_method);
}

/// The items for a menu, in the block's order, of what it `listed`. Left out are the actions a
/// menu has no use for (`needless`) and those that need an argument no key asks for.
pub fn read(arena: Allocator, described: Value, listed: Value) ![]const Action {
    const creator = str(get(get(described, "block") orelse .null, "creator_name")) orelse return &.{};
    const methods = methodsOf(described);
    var out: std.ArrayList(Action) = .empty;
    for (model.items(get(listed, "actions"))) |item| {
        if (out.items.len == max_actions) break;
        const method = str(get(item, "method")) orelse continue;
        const title = str(get(item, "title")) orelse continue;
        const keys = model.items(get(item, "keys"));
        if (title.len == 0 or needless(method, keys)) continue;
        const args: ?Value = if (get(item, "args")) |a| (if (a == .object) a else null) else null;
        const press = if (complete(get(methods, method) orelse .null, args)) null else typedKey(keys) orelse continue;
        const reason = str(get(item, "disabled_reason")) orelse "";
        try out.append(arena, .{
            .title = title,
            .method = try fullName(arena, creator, method),
            .args = args,
            .press = press,
            .checked = model.boolean(get(item, "checked")) orelse false,
            .disabledReason = if (reason.len > 0) reason else null,
        });
    }
    return out.items;
}

fn methodsOf(described: Value) Value {
    return get(get(described, "api") orelse .null, "methods") orelse .null;
}

fn fullName(arena: Allocator, creator: []const u8, method: []const u8) ![]const u8 {
    return std.mem.concat(arena, u8, &.{ creator, ".", method });
}

/// Whether a menu has no use for the action. It closes the block, which the pane menu does; it is
/// the list itself; or it moves by a step: it scrolls, turns a page, or moves the selection as an
/// arrow does. A finger and the key bar do that, and a menu that closes at each step does not.
/// Going to an end stays, as the key bar has no Home or End by default, and so does the viewer's
/// Next File, which has a key of its own.
fn needless(method: []const u8, keys: []const Value) bool {
    for ([_][]const u8{ "close", list_method }) |name| if (std.mem.eql(u8, method, name)) return true;
    for ([_][]const u8{ "scroll_up", "scroll_down", "scroll_left", "scroll_right", "page_", "half_page_" }) |start| if (std.mem.startsWith(u8, method, start)) return true;
    if (!std.mem.startsWith(u8, method, "select_")) return false;
    for (keys) |key| for ([_][]const u8{ "up", "down" }) |name| {
        if (std.mem.eql(u8, str(key) orelse "", name)) return true;
    };
    return false;
}

/// Whether `args` hold everything the described `method` requires.
fn complete(method: Value, args: ?Value) bool {
    for (model.items(get(get(method, "input_schema") orelse .null, "required"))) |name| {
        if (get(args orelse .null, str(name) orelse continue) == null) return false;
    }
    return true;
}

/// The first of `keys` that is a character typed alone. The others are named, such as `tab`, or
/// held with a modifier, such as `ctrl+c`.
fn typedKey(keys: []const Value) ?[]const u8 {
    for (keys) |key| {
        const name = str(key) orelse continue;
        const length = std.unicode.utf8CountCodepoints(name) catch continue;
        if (length == 1 and name[0] > ' ' and name[0] != 0x7f) return name;
    }
    return null;
}

const testing = std.testing;

/// `api.methods` as 1.1.0-preview.4 and 1.1.0-snapshot.3811 describe them at revision 48, cut to what is read.
const described_fs =
    \\{"block":{"block_id":"block:p","creator_name":"com.superlogical.fs"},"api":{"methods":{
    \\"shortcuts":{"input_schema":{"type":"object"}},"open_entry":{"input_schema":{"type":"object"}},
    \\"filter":{"input_schema":{"type":"object","required":["text"]}},"go_to":{"input_schema":{"type":"object","required":["path"]}},
    \\"toggle_hidden":{},"select_next":{},"close":{}}}}
;

fn expectActions(described: []const u8, listed: []const u8, expected: []const u8) !void {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const items = try read(a, try std.json.parseFromSliceLeaky(Value, a, described, .{}), try std.json.parseFromSliceLeaky(Value, a, listed, .{}));
    try testing.expectEqualStrings(expected, try std.json.Stringify.valueAlloc(a, items, .{ .emit_null_optional_fields = false }));
}

test "BlockActions: the browser's list keeps its order and leaves out closing, single steps, the list itself and what no key can ask for (#1388)" {
    try expectActions(described_fs,
        \\{"actions":[{"method":"open_entry","title":"Open","description":"Enter a folder.","keys":["enter"]},
        \\{"method":"go_to","title":"Go to Folder"},
        \\{"method":"select_next","title":"Select Next Item","keys":["j","down"]},
        \\{"method":"select_first","title":"Select First Item","keys":["g","home"]},
        \\{"method":"select_previous","title":"Select Previous Item","keys":["k","up"]},
        \\{"method":"select_last","title":"Select Last Item","keys":["G","end"]},
        \\{"method":"page_down","title":"Page Down","keys":["pgdown"]},
        \\{"method":"filter","title":"Filter This Folder","keys":["/"]},
        \\{"method":"toggle_hidden","title":"Toggle Hidden Files","keys":["."],"checked":true},
        \\{"method":"close","title":"Close File Browser","keys":["q"]},
        \\{"method":"shortcuts","title":"Keyboard Shortcuts","keys":["?"]}]}
    ,
        \\[{"title":"Open","method":"com.superlogical.fs.open_entry","checked":false},{"title":"Select First Item","method":"com.superlogical.fs.select_first","checked":false},{"title":"Select Last Item","method":"com.superlogical.fs.select_last","checked":false},{"title":"Filter This Folder","method":"com.superlogical.fs.filter","press":"/","checked":false},{"title":"Toggle Hidden Files","method":"com.superlogical.fs.toggle_hidden","checked":true}]
    );
}

test "BlockActions: the viewer's files and the ends of a file stay, and scrolling goes (#1388)" {
    try expectActions(
        \\{"block":{"creator_name":"com.superlogical.viewer"},"api":{"methods":{"shortcuts":{},"show_view":{"input_schema":{"required":["view"]}}}}}
    ,
        \\{"actions":[{"action":"select_next","method":"select_next","title":"Next File","keys":["]"]},
        \\{"method":"half_page_up","title":"Half Page Up","keys":["ctrl+u"]},{"method":"scroll_down","title":"Scroll Down","keys":["j","down"]},{"method":"scroll_to_top","title":"Go to Start","keys":["g","home"]},
        \\{"method":"show_view","title":"Show View"},{"method":"next_view","title":"Next View","keys":["tab"]}]}
    ,
        \\[{"title":"Next File","method":"com.superlogical.viewer.select_next","checked":false},{"title":"Go to Start","method":"com.superlogical.viewer.scroll_to_top","checked":false},{"title":"Next View","method":"com.superlogical.viewer.next_view","checked":false}]
    );
}

test "BlockActions: arguments an action brings go with it, and its reason not to run is kept (#1388)" {
    try expectActions(described_fs,
        \\{"actions":[{"method":"go_to","title":"Go to Downloads","args":{"path":"~/Downloads"}},
        \\{"method":"filter","title":"Filter","args":{"other":1},"keys":["ctrl+f","space","é"]},
        \\{"method":"open_entry","title":"Open","disabled_reason":"Nothing is selected."},
        \\{"method":"toggle_hidden","title":"Toggle Hidden Files","disabled_reason":"","args":null}]}
    ,
        \\[{"title":"Go to Downloads","method":"com.superlogical.fs.go_to","args":{"path":"~/Downloads"},"checked":false},{"title":"Filter","method":"com.superlogical.fs.filter","args":{"other":1},"press":"é","checked":false},{"title":"Open","method":"com.superlogical.fs.open_entry","checked":false,"disabledReason":"Nothing is selected."},{"title":"Toggle Hidden Files","method":"com.superlogical.fs.toggle_hidden","checked":false}]
    );
}

test "BlockActions: an answer without a list, or with items Velo cannot read, gives none of them (#1388)" {
    for ([_][]const u8{ "{}", "{\"actions\":null}", "[]", "{\"actions\":[1,{\"method\":\"open_entry\"},{\"title\":\"Open\"},{\"method\":\"open_entry\",\"title\":\"\"}]}" }) |listed| {
        try expectActions(described_fs, listed, "[]");
    }
    try expectActions("{\"api\":{}}", "{\"actions\":[{\"method\":\"open_entry\",\"title\":\"Open\"}]}", "[]");
}

test "BlockActions: a list without end gives a menu of 64 items (#1388)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const entries: [100][]const u8 = @splat("{\"method\":\"open_entry\",\"title\":\"Open\"}");
    const listed = try std.mem.concat(a, u8, &.{ "{\"actions\":[", try std.mem.join(a, ",", &entries), "]}" });
    const items = try read(a, try std.json.parseFromSliceLeaky(Value, a, described_fs, .{}), try std.json.parseFromSliceLeaky(Value, a, listed, .{}));
    try testing.expectEqual(@as(usize, 64), items.len);
}

test "BlockActions: a block without the method has no list to ask for (#1388)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    try testing.expectEqualStrings("com.superlogical.fs.shortcuts", (try listMethod(a, try std.json.parseFromSliceLeaky(Value, a, described_fs, .{}))).?);
    for ([_][]const u8{
        "{\"block\":{\"creator_name\":\"com.example.game\"},\"api\":{\"methods\":{\"score\":{}}}}",
        "{\"block\":{\"creator_name\":\"com.example.game\"}}",
        "{\"api\":{\"methods\":{\"shortcuts\":{}}}}",
    }) |text| try testing.expect(try listMethod(a, try std.json.parseFromSliceLeaky(Value, a, text, .{})) == null);
}

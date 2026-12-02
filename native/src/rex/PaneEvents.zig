const std = @import("std");
const model = @import("model.zig");
const json = std.json;

const Target = model.PaneAddress;

pub const Watch = struct {
    target: Target,
    serial: u64,
    baseline_pending: bool = false,
    location_pending: bool = false,
    revision: i64 = -1,
    // Live records wait in wire order for the baseline or the location check.
    reports: std.ArrayList([]u8) = .empty,

    pub fn reset(self: *Watch, gpa: std.mem.Allocator) void {
        for (self.reports.items) |r| gpa.free(r);
        self.reports.deinit(gpa);
        self.* = .{ .target = self.target, .serial = self.serial };
    }
};

pub const Watches = struct {
    targets: json.Parsed([]const Target),
    items: []Watch,

    pub fn init(gpa: std.mem.Allocator, value: json.Value) !Watches {
        const targets = try json.parseFromValue([]const Target, gpa, value, .{});
        errdefer targets.deinit();
        const items = try targets.arena.allocator().alloc(Watch, targets.value.len);
        for (items, targets.value) |*w, t| w.* = .{ .target = t, .serial = 0 };
        return .{ .targets = targets, .items = items };
    }

    pub fn deinit(self: Watches, gpa: std.mem.Allocator) void {
        for (self.items) |*w| w.reset(gpa);
        self.targets.deinit();
    }
};

pub fn same(a: Target, b: Target) bool {
    return std.mem.eql(u8, a.session, b.session) and std.mem.eql(u8, a.window, b.window) and std.mem.eql(u8, a.block, b.block);
}

fn agent(record: json.Value) ?[]const u8 {
    const app = model.str(model.get(record, "app")) orelse "";
    return if (app.len > 0) app else model.str(model.get(record, "effective_app"));
}

pub fn report(gpa: std.mem.Allocator, target: Target, event: json.Value) !?[]u8 {
    if (!std.mem.eql(u8, model.str(model.get(event, "creator_name")) orelse "", model.terminal_creator)) return null;
    const name = model.str(model.get(event, "name")) orelse return null;
    const data = model.get(event, "payload") orelse return null;
    if (std.mem.eql(u8, name, "program_status_changed")) {
        const record = model.get(data, "record") orelse return null;
        const state = model.str(model.get(record, "state")) orelse return null;
        return try json.Stringify.valueAlloc(gpa, .{
            .target = target,
            .id = model.str(model.get(data, "id")) orelse model.str(model.get(record, "id")) orelse "",
            .state = state,
            .kind = model.str(model.get(record, "kind")),
            .agent = agent(record),
            .updatedAt = model.str(model.get(record, "updated_at")),
            // What the work is and how it goes, for the notification's text.
            .title = model.str(model.get(record, "title")),
            .msg = model.str(model.get(record, "msg")),
        }, .{});
    }
    if (std.mem.eql(u8, name, "program_status_removed")) {
        const ids = model.get(data, "ids") orelse return null;
        if (ids != .array) return null;
        return try json.Stringify.valueAlloc(gpa, .{ .target = target, .removed = ids }, .{});
    }
    return null;
}

/// The initial snapshot also supplies the per-pane status badge.
/// Each record sends only these fields: what else it says stays on the host.
pub fn baseline(gpa: std.mem.Allocator, target: Target, records: json.Value, pending: []const []u8) ![]u8 {
    const Record = struct {
        id: []const u8,
        state: []const u8,
        updatedAt: ?[]const u8,
        kind: ?[]const u8,
        agent: ?[]const u8,
        // As a live report sends them (`report`): null where the record has none.
        title: ?[]const u8,
        msg: ?[]const u8,
    };
    var seen: std.ArrayList(Record) = .empty;
    defer seen.deinit(gpa);
    for (model.items(records)) |record| {
        try seen.append(gpa, .{
            .id = model.str(model.get(record, "id")) orelse "",
            .state = model.str(model.get(record, "state")) orelse continue,
            .kind = model.str(model.get(record, "kind")),
            .agent = agent(record),
            .updatedAt = model.str(model.get(record, "updated_at")),
            .title = model.str(model.get(record, "title")),
            .msg = model.str(model.get(record, "msg")),
        });
    }
    var arena: std.heap.ArenaAllocator = .init(gpa);
    defer arena.deinit();
    const live = try arena.allocator().alloc(json.Value, pending.len);
    for (pending, live) |report_json, *item|
        item.* = try json.parseFromSliceLeaky(json.Value, arena.allocator(), report_json, .{});
    return json.Stringify.valueAlloc(gpa, .{ .target = target, .baseline = seen.items, .pending = live }, .{});
}

pub fn contains(view: *const model.View, target: Target) bool {
    if (!std.mem.eql(u8, view.session, target.session)) return false;
    for (view.windows) |w| {
        if (!std.mem.eql(u8, w.id, target.window)) continue;
        for (w.blocks) |b| if (std.mem.eql(u8, b.id, target.block)) return true;
        for (w.hidden) |b| if (std.mem.eql(u8, b.id, target.block)) return true;
    }
    return false;
}

const testing = std.testing;
const test_target: Target = .{ .session = "session:a", .window = "window:a", .block = "block:a" };

fn parseTest(a: std.mem.Allocator, text: []const u8) !json.Value {
    return json.parseFromSliceLeaky(json.Value, a, text, .{});
}

/// [name] is sent, as [want] or as null: one shape whether the record has the text or not.
fn expectText(record: json.Value, name: []const u8, want: ?[]const u8) !void {
    const got = model.get(record, name) orelse return error.TestExpectedField;
    if (want) |w| try testing.expectEqualStrings(w, model.str(got) orelse return error.TestExpectedString) else try testing.expect(got == .null);
}

test "a snapshot sends the title and msg of each of its records, and null where a record has none" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const records = try parseTest(a,
        \\[{"id":"plan","state":"working","updated_at":"2026-12-01T10:00:00Z","app":"claude-code","title":"Draft plan","msg":"Reading notes"},
        \\{"id":"ask","state":"blocked","kind":"question","title":"Release review","msg":"Which branch ships?"},
        \\{"id":"bare","state":"done"},
        \\{"id":"odd","state":"error","title":7,"msg":null},
        \\{"id":"stateless","title":"Not a record the app keeps"}]
    );
    const sent = try baseline(testing.allocator, test_target, records, &.{});
    defer testing.allocator.free(sent);
    const out = try parseTest(a, sent);
    const seen = model.items(model.get(out, "baseline"));
    // A record without a state is not sent, words or not.
    try testing.expectEqual(4, seen.len);
    const cases = [_]struct { []const u8, ?[]const u8, ?[]const u8 }{
        .{ "plan", "Draft plan", "Reading notes" },
        .{ "ask", "Release review", "Which branch ships?" },
        .{ "bare", null, null },
        // Text that is no string is none.
        .{ "odd", null, null },
    };
    for (seen, cases) |record, case| {
        try testing.expectEqualStrings(case[0], model.str(model.get(record, "id")).?);
        try expectText(record, "title", case[1]);
        try expectText(record, "msg", case[2]);
    }
    try testing.expectEqualStrings("claude-code", model.str(model.get(seen[0], "agent")).?);
    try testing.expectEqualStrings("2026-12-01T10:00:00Z", model.str(model.get(seen[0], "updatedAt")).?);
    try testing.expectEqualStrings("question", model.str(model.get(seen[1], "kind")).?);
}

test "a snapshot record sends only the fields the app reads" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const records = try parseTest(a,
        \\[{"id":"ask","state":"blocked","kind":"question","app":"claude-code","updated_at":"2026-12-01T10:00:00Z",
        \\"title":"Release review","msg":"Which branch ships?","message":"private","cwd":"/home/someone/secret","progress":40,"pid":7}]
    );
    const sent = try baseline(testing.allocator, test_target, records, &.{});
    defer testing.allocator.free(sent);
    const entry = model.items(model.get(try parseTest(a, sent), "baseline"))[0];
    const fields = [_][]const u8{ "id", "state", "updatedAt", "kind", "agent", "title", "msg" };
    try testing.expectEqual(fields.len, entry.object.count());
    for (fields) |name| try testing.expect(entry.object.contains(name));
    try testing.expect(std.mem.indexOf(u8, sent, "private") == null);
    try testing.expect(std.mem.indexOf(u8, sent, "/home/someone") == null);
}

test "a live report sends the record's title and msg, null where it has none, and nothing else it says" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const worded = try parseTest(a,
        \\{"creator_name":"com.superlogical.terminal","name":"program_status_changed","payload":{"id":"ask","record":
        \\{"state":"blocked","kind":"question","updated_at":"2026-12-01T10:00:00Z","title":"Release review","msg":"Which branch ships?","message":"private"}}}
    );
    const bare = try parseTest(a,
        \\{"creator_name":"com.superlogical.terminal","name":"program_status_changed","payload":{"id":"plan","record":{"state":"done"}}}
    );
    const first = (try report(testing.allocator, test_target, worded)).?;
    defer testing.allocator.free(first);
    const second = (try report(testing.allocator, test_target, bare)).?;
    defer testing.allocator.free(second);
    const live = try parseTest(a, first);
    try expectText(live, "title", "Release review");
    try expectText(live, "msg", "Which branch ships?");
    try testing.expect(model.get(live, "message") == null);
    const plain = try parseTest(a, second);
    try expectText(plain, "title", null);
    try expectText(plain, "msg", null);

    // The live reports that waited for the snapshot go with it as they were sent, in wire order.
    const records = try parseTest(a,
        \\[{"id":"ask","state":"blocked","kind":"question","updated_at":"2026-12-01T10:00:00Z","title":"Release review","msg":"Which branch ships?"},
        \\{"id":"plan","state":"done"}]
    );
    const sent = try baseline(testing.allocator, test_target, records, &.{ first, second });
    defer testing.allocator.free(sent);
    const out = try parseTest(a, sent);
    const pending = model.items(model.get(out, "pending"));
    try testing.expectEqual(2, pending.len);
    try testing.expectEqualStrings("ask", model.str(model.get(pending[0], "id")).?);
    try expectText(pending[0], "title", "Release review");
    try expectText(pending[0], "msg", "Which branch ships?");
    try testing.expectEqualStrings("plan", model.str(model.get(pending[1], "id")).?);
    try expectText(pending[1], "title", null);
    try expectText(pending[1], "msg", null);
    const seen = model.items(model.get(out, "baseline"));
    try testing.expectEqual(2, seen.len);
    try expectText(seen[0], "title", "Release review");
    try expectText(seen[1], "title", null);
}

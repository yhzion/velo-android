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

pub const TerminalEvent = enum { bell, desktop_notification };

pub const TerminalNotice = struct {
    kind: TerminalEvent,
    block: []const u8,
    title: []const u8,
    body: []const u8,

    pub fn parse(kind: TerminalEvent, event: json.Value) ?TerminalNotice {
        if (!std.mem.eql(u8, model.str(model.get(event, "creator_name")) orelse "", model.terminal_creator)) return null;
        const block = model.str(model.get(event, "block_id")) orelse return null;
        const data = model.get(event, "payload") orelse return null;
        if (data != .object) return null;
        const title = model.str(model.get(data, "title")) orelse "";
        const body = model.str(model.get(data, "body")) orelse "";
        if (kind == .desktop_notification and title.len == 0 and body.len == 0) return null;
        return .{ .kind = kind, .block = block, .title = title, .body = body };
    }

    pub fn window(self: TerminalNotice, view: model.View) ?[]const u8 {
        for (view.windows) |w| {
            for (w.blocks) |b| if (std.mem.eql(u8, b.id, self.block)) return w.id;
            for (w.hidden) |b| if (std.mem.eql(u8, b.id, self.block)) return w.id;
        }
        return null;
    }

    pub fn report(self: TerminalNotice, gpa: std.mem.Allocator, session: []const u8, tab: []const u8) ![]u8 {
        const target: Target = .{ .session = session, .window = tab, .block = self.block };
        return switch (self.kind) {
            .bell => json.Stringify.valueAlloc(gpa, .{ .target = target, .terminal = self.kind }, .{}),
            .desktop_notification => json.Stringify.valueAlloc(gpa, .{ .target = target, .terminal = self.kind, .title = self.title, .msg = self.body }, .{}),
        };
    }
};

/// Only live intervals are kept, independent of tab moves and program-status watches.
pub const TerminalAlerts = struct {
    const Interval = struct { block: []const u8, kind: TerminalEvent, until: i64 };
    intervals: std.ArrayList(Interval) = .empty,
    pending: std.ArrayList(TerminalNotice) = .empty,

    pub fn admit(self: *TerminalAlerts, gpa: std.mem.Allocator, notice: TerminalNotice, now: i64) !bool {
        var i: usize = 0;
        while (i < self.intervals.items.len) {
            const interval = self.intervals.items[i];
            if (now >= interval.until) {
                gpa.free(self.intervals.swapRemove(i).block);
                continue;
            }
            if (interval.kind == notice.kind and std.mem.eql(u8, interval.block, notice.block)) return false;
            i += 1;
        }
        try self.intervals.ensureUnusedCapacity(gpa, 1);
        self.intervals.appendAssumeCapacity(.{ .block = try gpa.dupe(u8, notice.block), .kind = notice.kind, .until = now + 100 });
        return true;
    }

    // NotificationCompat limits each text field to 5,120 UTF-16 units. Keep whole code points.
    fn notificationText(text: []const u8) []const u8 {
        const limit = 5120;
        if (text.len <= limit) return text;
        var it = std.unicode.Utf8View.initUnchecked(text).iterator(); // parsed JSON strings
        var units: usize = 0;
        while (it.nextCodepointSlice()) |cp| {
            units += if (cp.len == 4) @as(usize, 2) else 1;
            if (units > limit) return text[0 .. it.i - cp.len];
        }
        return text;
    }

    pub fn hold(self: *TerminalAlerts, gpa: std.mem.Allocator, notice: TerminalNotice) !void {
        const title = try gpa.dupe(u8, if (notice.kind == .bell) "" else notificationText(notice.title));
        errdefer gpa.free(title);
        const body = try gpa.dupe(u8, if (notice.kind == .bell) "" else notificationText(notice.body));
        errdefer gpa.free(body);
        // Move the replacement to the end so surviving events keep their wire order.
        for (self.pending.items, 0..) |old, i| {
            if (old.kind != notice.kind or !std.mem.eql(u8, old.block, notice.block)) continue;
            _ = self.pending.orderedRemove(i);
            gpa.free(old.title);
            gpa.free(old.body);
            self.pending.appendAssumeCapacity(.{ .kind = old.kind, .block = old.block, .title = title, .body = body });
            return;
        }
        try self.pending.ensureUnusedCapacity(gpa, 1);
        self.pending.appendAssumeCapacity(.{ .kind = notice.kind, .block = try gpa.dupe(u8, notice.block), .title = title, .body = body });
    }

    pub fn freeHeld(gpa: std.mem.Allocator, notice: TerminalNotice) void {
        gpa.free(notice.block);
        gpa.free(notice.title);
        gpa.free(notice.body);
    }

    pub fn reset(self: *TerminalAlerts, gpa: std.mem.Allocator) void {
        for (self.pending.items) |notice| freeHeld(gpa, notice);
        self.pending.clearAndFree(gpa);
        for (self.intervals.items) |interval| gpa.free(interval.block);
        self.intervals.clearAndFree(gpa);
    }
};

/// Local effects before the person's notification and sound switches. Tab mute preserves marks.
pub fn terminalEffects(bell: bool, muted: bool) u8 {
    const post = 1;
    const sound = 2;
    const mark = 4;
    return if (bell) (if (muted) mark else mark | sound) else (if (muted) 0 else post | sound);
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
pub fn baseline(gpa: std.mem.Allocator, target: Target, records: json.Value, pending: []const []u8) ![]u8 {
    const Record = struct { id: []const u8, state: []const u8, updatedAt: ?[]const u8, kind: ?[]const u8, agent: ?[]const u8 };
    var seen: std.ArrayList(Record) = .empty;
    defer seen.deinit(gpa);
    for (model.items(records)) |record| {
        try seen.append(gpa, .{
            .id = model.str(model.get(record, "id")) orelse "",
            .state = model.str(model.get(record, "state")) orelse continue,
            .kind = model.str(model.get(record, "kind")),
            .agent = agent(record),
            .updatedAt = model.str(model.get(record, "updated_at")),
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

// Keep even an all-ASCII copy comfortably below Android's Binder transaction budget
// after conversion to UTF-16. Nothing over the limit reaches the phone, even in part.
pub const max_copy_bytes = 256 * 1024;

/// A program's copy without its text (`clipboard_written` with `id` and `bytes`), read with
/// `clipboard_read` until its end. Offsets count the UTF-8 bytes the answers returned.
pub const ClipboardRead = struct {
    /// The serial of the entry the copy came from.
    entry: u64,
    id: i64,
    total: usize,
    data: std.ArrayList(u8) = .empty,
    /// The `clipboard_read` on its way; null between answers.
    request: ?u64 = null,

    /// The read for a copy notice; null for one without a positive id, an empty one, or one
    /// over `max_copy_bytes`.
    pub fn notice(entry: u64, payload: json.Value) ?ClipboardRead {
        const id = model.int(model.get(payload, "id")) orelse return null;
        const total = model.int(model.get(payload, "bytes")) orelse return null;
        if (id <= 0 or total <= 0 or total > max_copy_bytes) return null;
        return .{ .entry = entry, .id = id, .total = @intCast(total) };
    }

    /// Take one answer. True at the end of the copy, with every byte read. An answer for
    /// another copy, of another total, an empty or overlong chunk, or an end that does not
    /// fall on the copy's last byte is an error: the copy is not to be written.
    pub fn append(self: *ClipboardRead, gpa: std.mem.Allocator, reply: json.Value) !bool {
        if (model.int(model.get(reply, "id")) != self.id or model.int(model.get(reply, "total")) != @as(i64, @intCast(self.total)))
            return error.InvalidCopy;
        const data = model.str(model.get(reply, "data")) orelse return error.InvalidCopy;
        const eof = model.boolean(model.get(reply, "eof")) orelse return error.InvalidCopy;
        if (data.len == 0 or data.len > self.total - self.data.items.len) return error.InvalidCopy;
        if (eof != (self.data.items.len + data.len == self.total)) return error.InvalidCopy;
        try self.data.appendSlice(gpa, data);
        return eof;
    }

    pub fn deinit(self: *ClipboardRead, gpa: std.mem.Allocator) void {
        self.data.deinit(gpa);
    }
};

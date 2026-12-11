const std = @import("std");
const events = @import("PaneEvents.zig");
const Core = @import("Core.zig").Core;
const pane = @import("pane");
const t = std.testing;

const Fixture = struct {
    core: *Core,
    reports: std.ArrayList([]const u8) = .empty,

    fn start(f: *Fixture) !void {
        f.* = .{ .core = undefined };
        f.core = try Core.create(t.allocator, .{ .ctx = f, .onPaneReport = reported, .onState = state, .onError = err, .onReconnectToken = token, .glyphs = .{ .ctx = f, .rasterize = glyph } }, .{}, 1);
    }
    fn deinit(f: *Fixture) void {
        f.core.destroy();
        for (f.reports.items) |r| t.allocator.free(r);
        f.reports.deinit(t.allocator);
    }
    fn reported(ctx: *anyopaque, r: []const u8) void {
        const f: *Fixture = @ptrCast(@alignCast(ctx));
        f.reports.append(t.allocator, t.allocator.dupe(u8, r) catch unreachable) catch unreachable;
    }
    fn state(_: *anyopaque, _: u64, _: []const u8, _: ?[]const u8) void {}
    fn err(_: *anyopaque, _: []const u8, _: []const u8, _: []const u8, _: []const u8) void {}
    fn token(_: *anyopaque, _: []const u8, _: []const u8) void {}
    fn glyph(_: *anyopaque, _: []const u8, _: bool, _: bool, _: u32, _: u32, _: u32) ?pane.GlyphBitmap {
        return null;
    }

    fn bootstrap(f: *Fixture, comptime selected: []const u8) !void {
        const core = f.core;
        core.lock.lock();
        const id = core.next_id;
        core.next_id += 1;
        core.pending.put(core.gpa, id, .bootstrap) catch unreachable;
        core.lock.unlock();
        try f.answer(id, "{\"attach_all\":{\"sessions\":[{\"session_id\":\"s\"},{\"session_id\":\"other\"}]},\"selected_session\":" ++ selected ++ "}");
    }
    fn answer(f: *Fixture, id: u64, payload: []const u8) !void {
        const wire = try std.fmt.allocPrint(t.allocator, "{{\"type\":\"response\",\"id\":\"{d}\",\"payload\":{s}}}", .{ id, payload });
        defer t.allocator.free(wire);
        f.core.receive(wire);
    }
    fn pendingId(f: *Fixture, comptime tag: []const u8) !u64 {
        f.core.lock.lock();
        defer f.core.lock.unlock();
        var it = f.core.pending.iterator();
        while (it.next()) |kv| {
            if (kv.value_ptr.* != @field(std.meta.Tag(@TypeOf(kv.value_ptr.*)), tag)) continue;
            if (comptime std.mem.eql(u8, tag, "attach")) if (!std.mem.eql(u8, kv.value_ptr.attach, "s")) continue;
            return kv.key_ptr.*;
        }
        return error.NoPendingRequest;
    }
    fn event(f: *Fixture, comptime session: []const u8, comptime kind: []const u8, comptime payload: []const u8) void {
        f.core.receive("{\"type\":\"event\",\"seq\":50,\"payload\":{\"type\":\"session_event\",\"payload\":{\"session_id\":\"" ++ session ++ "\",\"event\":{\"type\":\"" ++ kind ++ "\",\"payload\":" ++ payload ++ "}}}}");
    }
    fn block(f: *Fixture, comptime session: []const u8, comptime id: []const u8, comptime name: []const u8, comptime data: []const u8) void {
        f.event(session, "block_event", "{\"block_id\":\"" ++ id ++ "\",\"creator_name\":\"com.superlogical.terminal\",\"name\":\"" ++ name ++ "\",\"payload\":" ++ data ++ "}");
    }
    fn expectReport(f: *Fixture, tab: []const u8, id: []const u8, kind: []const u8, title: ?[]const u8, body: ?[]const u8) !void {
        try t.expectEqual(1, f.reports.items.len);
        try f.expectNextReport(tab, id, kind, title, body);
    }
    fn expectNextReport(f: *Fixture, tab: []const u8, id: []const u8, kind: []const u8, title: ?[]const u8, body: ?[]const u8) !void {
        const r = f.reports.orderedRemove(0);
        defer t.allocator.free(r);
        const Report = struct { target: @import("model.zig").PaneAddress, terminal: []const u8, title: ?[]const u8 = null, msg: ?[]const u8 = null };
        const parsed = try std.json.parseFromSlice(Report, t.allocator, r, .{});
        defer parsed.deinit();
        const v = parsed.value;
        try t.expectEqualStrings("s", v.target.session);
        try t.expectEqualStrings(tab, v.target.window);
        try t.expectEqualStrings(id, v.target.block);
        try t.expectEqualStrings(kind, v.terminal);
        if (body) |msg| {
            try t.expectEqualStrings(title.?, v.title.?);
            try t.expectEqualStrings(msg, v.msg.?);
        }
    }
};

fn view(comptime revision: []const u8, comptime tab: []const u8, comptime block: []const u8) []const u8 {
    return "{\"session_id\":\"s\",\"revision\":" ++ revision ++ ",\"windows\":[{\"window_id\":\"" ++ tab ++ "\",\"layers\":[{\"kind\":\"tiled\",\"blocks\":[{\"block_id\":\"" ++ block ++ "\",\"creator_name\":\"com.superlogical.terminal\"}]}]}]}";
}
const first = view("1", "build", "shell");
const attached = "{\"session_id\":\"s\",\"view\":" ++ first ++ "}";

test "terminal alert is live only on the shown session, without pane watches" {
    var f: Fixture = undefined;
    try f.start();
    defer f.deinit();
    try f.bootstrap(attached);
    try t.expect(f.core.follows.contains("other"));
    f.core.lock.lock();
    f.core.resume_pending = true;
    f.core.lock.unlock();
    f.block("s", "shell", "bell", "{}");
    try t.expectEqual(0, f.reports.items.len);
    f.core.lock.lock();
    f.core.resume_pending = false;
    f.core.lock.unlock();
    f.block("other", "shell", "bell", "{}");
    f.block("elsewhere", "shell", "bell", "{}");
    try t.expectEqual(0, f.reports.items.len);
    f.block("s", "shell", "desktop_notification", "{\"title\":\"\",\"body\":\"Done9\"}");
    try f.expectReport("build", "shell", "desktop_notification", "", "Done9");
    f.block("s", "shell", "bell", "{}");
    try f.expectReport("build", "shell", "bell", null, null);
    f.core.command("{\"op\":\"park\"}");
    f.block("s", "shell", "desktop_notification", "{\"body\":\"parked\"}");
    try t.expectEqual(0, f.reports.items.len);
}

test "terminal alert resolves a new pane on attach and during refresh only once" {
    var f: Fixture = undefined;
    try f.start();
    defer f.deinit();
    try f.bootstrap("null");
    f.block("s", "shell", "bell", "{}");
    try t.expectEqual(0, f.reports.items.len);
    try f.answer(try f.pendingId("attach"), attached);
    try f.expectReport("build", "shell", "bell", null, null);
    f.event("s", "session_view_changed", "{\"revision\":2}");
    const id = try f.pendingId("view");
    f.block("s", "shell", "desktop_notification", "{\"title\":\"Build\",\"body\":\"known\"}");
    try f.expectReport("build", "shell", "desktop_notification", "Build", "known");
    f.block("s", "new", "desktop_notification", "{\"title\":null,\"body\":\"split\"}");
    f.block("s", "gone", "bell", "{}");
    try t.expectEqual(0, f.reports.items.len);
    try f.answer(id, view("2", "new tab", "new"));
    try f.expectReport("new tab", "new", "desktop_notification", "", "split");
    f.event("s", "session_view_changed", "{\"revision\":3}");
    try f.answer(try f.pendingId("view"), view("3", "later", "gone"));
    try t.expectEqual(0, f.reports.items.len);
    f.event("s", "session_view_changed", "{\"revision\":4}");
    try f.answer(try f.pendingId("view"), view("4", "moved", "new"));
    f.block("s", "new", "bell", "{}");
    try f.expectReport("moved", "new", "bell", null, null);
}

test "terminal alert holds only the latest notice per block and name" {
    var f: Fixture = undefined;
    try f.start();
    defer f.deinit();
    try f.bootstrap("null");
    f.block("s", "shell", "desktop_notification", "{\"body\":\"old\"}");
    f.block("s", "shell", "bell", "{}");
    // Start a second pacing window without sleeping.
    f.core.lock.lock();
    for (f.core.terminal_alerts.intervals.items) |*interval| interval.until = 0;
    f.core.lock.unlock();
    f.block("s", "shell", "bell", "{}");
    f.block("s", "shell", "desktop_notification", "{\"body\":\"latest\"}");
    try t.expectEqual(0, f.reports.items.len);
    try f.answer(try f.pendingId("attach"), attached);
    try t.expectEqual(2, f.reports.items.len);
    try f.expectNextReport("build", "shell", "bell", null, null);
    try f.expectReport("build", "shell", "desktop_notification", "", "latest");
}

test "terminal alert bounds held title and body without splitting a character" {
    var f: Fixture = undefined;
    try f.start();
    defer f.deinit();
    try f.bootstrap("null");
    const prefix: [5119]u8 = @splat('x');
    const title = prefix ++ "界"; // One UTF-16 unit still fits; its UTF-8 takes three bytes.
    f.block("s", "shell", "desktop_notification", "{\"title\":\"" ++ title ++ "!\",\"body\":\"" ++ prefix ++ "🚀!\"}");
    try f.answer(try f.pendingId("attach"), attached);
    try f.expectReport("build", "shell", "desktop_notification", title, &prefix);
}

test "terminal alert keeps missing blocks until the newest known view" {
    var f: Fixture = undefined;
    try f.start();
    defer f.deinit();
    try f.bootstrap(attached);
    f.event("s", "session_view_changed", "{\"revision\":2}");
    const in_flight = try f.pendingId("view");
    f.event("s", "session_view_changed", "{\"revision\":3}");
    f.block("s", "first", "desktop_notification", "{\"body\":\"early\"}");
    f.block("s", "second", "desktop_notification", "{\"body\":\"late\"}");
    f.block("s", "absent", "bell", "{}");
    try f.answer(in_flight, view("2", "one", "first"));
    try f.expectReport("one", "first", "desktop_notification", "", "early");
    try f.answer(try f.pendingId("view"), view("3", "two", "second"));
    try f.expectReport("two", "second", "desktop_notification", "", "late");
    f.event("s", "session_view_changed", "{\"revision\":4}");
    try f.answer(try f.pendingId("view"), view("4", "three", "absent"));
    try t.expectEqual(0, f.reports.items.len);
}

test "terminal alert reconnect starts a fresh interval for the same pane" {
    var f: Fixture = undefined;
    try f.start();
    defer f.deinit();
    try f.bootstrap(attached);
    f.block("s", "shell", "bell", "{}");
    try f.expectReport("build", "shell", "bell", null, null);
    // Keep the interval live regardless of how long this test thread is descheduled.
    f.core.lock.lock();
    f.core.terminal_alerts.intervals.items[0].until = std.math.maxInt(i64);
    f.core.lock.unlock();
    f.block("s", "shell", "bell", "{}");
    try t.expectEqual(0, f.reports.items.len);
    f.core.lock.lock();
    f.core.linkEnded();
    f.core.lock.unlock();
    f.block("s", "shell", "bell", "{}");
    try t.expectEqual(0, f.reports.items.len);
    try f.bootstrap(attached);
    f.block("s", "shell", "bell", "{}");
    try f.expectReport("build", "shell", "bell", null, null);
}

test "terminal alert rejects empty desktop text without pacing out the next notice" {
    var f: Fixture = undefined;
    try f.start();
    defer f.deinit();
    try f.bootstrap(attached);
    f.block("s", "shell", "desktop_notification", "{\"title\":\"\"}");
    f.block("s", "shell", "desktop_notification", "{\"body\":\"\"}");
    f.block("s", "shell", "desktop_notification", "{\"body\":\"yes\"}");
    try f.expectReport("build", "shell", "desktop_notification", "", "yes");
}

test "terminal alert limits a loop of bells to one per 100 ms" {
    var alerts: events.TerminalAlerts = .{};
    defer alerts.reset(t.allocator);
    const bell: events.TerminalNotice = .{ .kind = .bell, .block = "shell", .title = "", .body = "" };
    var rings: usize = 0;
    for (0..100) |ms| {
        if (try alerts.admit(t.allocator, bell, @intCast(ms))) rings += 1;
    }
    try t.expectEqual(1, rings);
    try t.expect(try alerts.admit(t.allocator, bell, 100));
}

test "terminal alert never posts for a bell and mute silences both events without losing the bell mark" {
    try t.expectEqual(6, events.terminalEffects(true, false));
    try t.expectEqual(4, events.terminalEffects(true, true));
    try t.expectEqual(3, events.terminalEffects(false, false));
    try t.expectEqual(0, events.terminalEffects(false, true));
}

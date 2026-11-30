//! A live record for a recommendation. Notification compatibility is handled separately.
const std = @import("std");
const model = @import("model.zig");
const meta = @import("TabMetadata.zig");
const Value = std.json.Value;

pub const Record = struct {
    id: []const u8,
    state: []const u8,
    kind: ?[]const u8,
    updatedAt: []const u8,
    agent: []const u8,
    owner: i64,
    message: []const u8,
};

/// Accept only an unambiguous, current record. Never combine a child's options with a root's identity.
pub fn record(payload: Value) ?Record {
    const records = model.items(model.get(payload, "records"));
    if (records.len != 1) return null;
    const r = records[0];
    const at = model.str(model.get(r, "updated_at")) orelse return null;
    if (model.parseRfc3339Ms(at) == null) return null;
    const owner = model.int(model.get(model.get(r, "owner") orelse return null, "pid")) orelse return null;
    if (owner <= 0) return null;
    const app = model.str(model.get(r, "app"));
    const family = if (app != null and app.?.len > 0) app.? else model.str(model.get(r, "effective_app")) orelse return null;
    const msg = model.str(model.get(r, "msg")) orelse "";
    if (msg.len > 8192) return null;
    return .{
        .id = model.str(model.get(r, "id")) orelse "",
        .state = model.str(model.get(r, "state")) orelse return null,
        .kind = model.str(model.get(r, "kind")),
        .updatedAt = at,
        .agent = meta.agent(family) orelse return null,
        .owner = owner,
        .message = msg,
    };
}

pub const Guard = struct { epoch: i64, revision: i64, owner: i64, state: []const u8, agent: []const u8 };

pub fn same(r: Record, guard: Guard, id: []const u8, kind: ?[]const u8, at: ?[]const u8) bool {
    return r.owner == guard.owner and std.mem.eql(u8, r.id, id) and std.mem.eql(u8, r.updatedAt, at orelse return false) and
        ((r.kind == null) == (kind == null)) and std.mem.eql(u8, r.kind orelse "", kind orelse "") and
        std.mem.eql(u8, r.state, guard.state) and std.mem.eql(u8, r.agent, guard.agent);
}

pub fn foreground(payload: Value, guard: Guard) bool {
    const fg = model.get(payload, "foreground") orelse return false;
    return (model.int(model.get(fg, "pid")) orelse return false) == guard.owner and
        std.mem.eql(u8, meta.processAgent(fg) orelse return false, guard.agent);
}

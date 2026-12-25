//! The rules for a question a Rex action puts to the person on the phone (#657). An action in
//! the server's configuration file that calls `rex.ui.input` or `rex.ui.pick` waits for an
//! answer, and the server asks every app that can show the question with a
//! `client_prompt_requested` event (an app at control API revision 17 or later; up to
//! 1.1.0-preview.4, one that shows no other question). Pure decisions, no I/O: the core reports
//! what the server asked and what it knows of the phone, and does what `read` returns. The app
//! shows the question in the command palette and hands the person's answer back; `reply` checks it
//! and words the `client.reply`.
//!
//! - The person turns the action on for a remote first (its Details in Velo, #557). Until then
//!   every question is answered `not_supported` at once, which takes only this phone out of it:
//!   the other apps keep showing it.
//! - A question asked while Velo was not on the phone's screen is answered `not_supported` too
//!   (`UrlOpen.Gate.there`), as a link asked for then opens nothing: nobody sees it, and the
//!   server would not ask this phone the next question while it holds one.
//! - A question of a kind Velo does not know, or one it cannot read, is answered `not_supported`.
//! - The phone shows one question, and a newer one never takes its place: the person may be about
//!   to answer it, and the server would wait for its answer in vain (#1385). The newer one is
//!   answered `conflict`, which tells its action that the phone is busy.
//! - The first answer from any device ends the question everywhere. Another device's answer comes
//!   as `client_prompt_ended` for this phone's call: the app closes the question, and an answer
//!   given after that is not sent. At its `timeout_ms` the server stops waiting: the core closes
//!   the question then itself (`left`), whatever the server says after.
//! - The core checks an answer against the question before it sends it, as the server does: one
//!   item of a single pick, any of a multiple pick in the question's order, typed text only for an
//!   input or a pick that allows it. An answer that does not fit is not sent, and the question
//!   stays open.

const std = @import("std");
const json = std.json;
const Allocator = std.mem.Allocator;
const model = @import("model.zig");
const protocol = @import("protocol.zig");

/// What a question asks for (`prompt.kind`).
pub const Kind = enum { input, pick };

/// The question this phone shows, as much of it as an answer is checked against. Owned.
pub const Open = struct {
    call: []u8,
    kind: Kind,
    multiple: bool,
    allow_other: bool,
    /// The ids of the items of a pick, in the question's order.
    ids: [][]u8,
    /// When the server stops waiting (`timeout_ms` after the question came, `ds.nowMs`); null: no time.
    due_ms: ?i64,

    pub fn deinit(self: Open, gpa: Allocator) void {
        for (self.ids) |id| gpa.free(id);
        gpa.free(self.ids);
        gpa.free(self.call);
    }
};

/// What the core knows of the phone when a question comes.
pub const Facts = struct {
    /// The person turned the action on for this remote (its Details in Velo).
    enabled: bool,
    /// The app shows questions: a host without them, such as the probe, shows none.
    listening: bool = true,
    /// The question was asked of a phone with Velo on its screen (`UrlOpen.Gate.there`).
    there: bool,
    /// The phone shows a question of this remote.
    asking: bool = false,
    /// When the question came (`ds.nowMs`).
    now_ms: i64,
};

pub const Verdict = union(enum) {
    /// The event has no call: there is nothing to answer.
    ignore,
    /// Answer with this error: this phone does not show the question.
    refuse: protocol.ReplyError,
    /// The app shows the question (`handoff`), and the core keeps `open` for its answer.
    show: struct { open: Open, handoff: []u8 },
};

pub const turned_off = unsupported("Questions from Rex are turned off for this remote. Turn on Links and questions from Rex in this remote's details in Velo.");
pub const away = unsupported("Velo was not on the phone's screen when the question came.");
pub const untaken = unsupported("Velo could not show the question.");
/// Rex 1.0.1 to 1.1.0-preview.4 tell the action `failed` with this message, and later ones `busy`; for `not_supported`
/// all tell it that no app can show questions (measured, #1385).
pub const busy: protocol.ReplyError = .{ .code = "conflict", .message = "The phone is showing another question from Rex. Answer it, then ask again." };
const unknown_kind = unsupported("Velo does not show this kind of question.");
const unreadable = unsupported("Velo could not read the question.");

fn unsupported(message: []const u8) protocol.ReplyError {
    return .{ .code = "not_supported", .message = message };
}

/// What the core does with a `client_prompt_requested` event's `payload`. The handoff and the
/// kept question are allocated with `gpa`; the caller owns them.
pub fn read(gpa: Allocator, payload: json.Value, facts: Facts) Allocator.Error!Verdict {
    const call = model.str(model.get(payload, "call_id")) orelse return .ignore;
    if (!facts.enabled) return .{ .refuse = turned_off };
    if (!facts.listening) return .{ .refuse = untaken };
    const prompt = model.get(payload, "prompt") orelse return .{ .refuse = unreadable };
    const kind = std.meta.stringToEnum(Kind, model.str(model.get(prompt, "kind")) orelse "") orelse return .{ .refuse = unknown_kind };
    const title = model.str(model.get(prompt, "title")) orelse return .{ .refuse = unreadable };
    const multiple = kind == .pick and (model.boolean(model.get(prompt, "multiple")) orelse false);
    const allow_other = kind == .pick and !multiple and (model.boolean(model.get(prompt, "allow_other")) orelse false);

    const listed: []const json.Value = if (kind == .pick) switch (model.get(prompt, "items") orelse json.Value.null) {
        .array => |a| a.items,
        .null => &.{},
        else => return .{ .refuse = unreadable },
    } else &.{};
    const items = try gpa.alloc(Item, listed.len);
    defer gpa.free(items);
    for (listed, items) |value, *item| item.* = .{
        .id = model.str(model.get(value, "id")) orelse return .{ .refuse = unreadable },
        .title = model.str(model.get(value, "title")) orelse return .{ .refuse = unreadable },
        .subtitle = model.str(model.get(value, "subtitle")),
        .icon = model.str(model.get(value, "icon")),
        .detail = model.str(model.get(value, "detail")),
        .selected = multiple and (model.boolean(model.get(value, "selected")) orelse false),
    };
    // Nothing is shown off screen, but a question that cannot be shown at all says so first.
    if (!facts.there) return .{ .refuse = away };
    if (facts.asking) return .{ .refuse = busy };

    const handed = try json.Stringify.valueAlloc(gpa, Handoff{
        .call = call,
        .action = model.str(model.get(payload, "action")),
        .kind = @tagName(kind),
        .title = title,
        .placeholder = model.str(model.get(prompt, "placeholder")),
        .value = model.str(model.get(prompt, "value")),
        .confirm = model.str(model.get(prompt, "confirm")),
        .multiple = multiple,
        .allowOther = allow_other,
        .items = items,
    }, .{ .emit_null_optional_fields = false });
    errdefer gpa.free(handed);

    const ids = try gpa.alloc([]u8, items.len);
    var made: usize = 0;
    errdefer {
        for (ids[0..made]) |id| gpa.free(id);
        gpa.free(ids);
    }
    for (items, ids) |item, *id| {
        id.* = try gpa.dupe(u8, item.id);
        made += 1;
    }
    const owned_call = try gpa.dupe(u8, call);
    const due_ms = if (model.int(model.get(payload, "timeout_ms"))) |wait| facts.now_ms +| @max(wait, 0) else null;
    return .{ .show = .{
        .open = .{ .call = owned_call, .kind = kind, .multiple = multiple, .allow_other = allow_other, .ids = ids, .due_ms = due_ms },
        .handoff = handed,
    } };
}

const Item = struct {
    id: []const u8,
    title: []const u8,
    subtitle: ?[]const u8,
    icon: ?[]const u8,
    detail: ?[]const u8,
    selected: bool,
};

/// What the app hears of a question it shows: `{"call","action"?,"kind","title","placeholder"?,
/// "value"?,"confirm"?,"multiple","allowOther","items":[{"id","title","subtitle"?,"icon"?,
/// "detail"?,"selected"}]}`. `ended` (`{"call","ended":true}`) closes it.
const Handoff = struct {
    call: []const u8,
    action: ?[]const u8,
    kind: []const u8,
    title: []const u8,
    placeholder: ?[]const u8,
    value: ?[]const u8,
    confirm: ?[]const u8,
    multiple: bool,
    allowOther: bool,
    items: []const Item,
};

/// What the app hears when the question `call` ended without its answer: it closes it.
pub fn ended(gpa: Allocator, call: []const u8) Allocator.Error![]u8 {
    return json.Stringify.valueAlloc(gpa, .{ .call = call, .ended = true }, .{});
}

/// How long the server still waits for the answer to `open` at `now`: 0 once its time is over,
/// null for a question without a time.
pub fn left(open: Open, now: i64) ?i64 {
    const due = open.due_ms orelse return null;
    return @max(0, due - now);
}

/// The `client.reply` payload for the person's `answer` to the question `open`, or null when
/// the answer does not fit the question: exactly one of `{"text"}`, `{"ids"}`,
/// `{"cancelled":true}`, as the question takes it.
pub fn reply(gpa: Allocator, open: Open, answer: json.Value) Allocator.Error!?[]u8 {
    if (answer != .object) return null;
    const text = answer.object.get("text");
    const chosen = answer.object.get("ids");
    const cancelled = answer.object.get("cancelled");
    const given = @as(u8, @intFromBool(text != null)) + @intFromBool(chosen != null) + @intFromBool(cancelled != null);
    if (given != 1) return null;
    if (cancelled) |c| {
        if (c != .bool or !c.bool) return null;
        return try protocol.clientPromptReply(gpa, open.call, .cancelled);
    }
    if (text) |t| {
        if (t != .string or !(open.kind == .input or open.allow_other)) return null;
        return try protocol.clientPromptReply(gpa, open.call, .{ .text = t.string });
    }
    if (open.kind != .pick or chosen.? != .array) return null;
    const list = chosen.?.array.items;
    // Each id once, and one the question offered.
    const marks = try gpa.alloc(bool, open.ids.len);
    defer gpa.free(marks);
    @memset(marks, false);
    for (list) |value| {
        if (value != .string) return null;
        const at = indexOf(open.ids, value.string) orelse return null;
        if (marks[at]) return null;
        marks[at] = true;
    }
    if (!open.multiple and list.len != 1) return null;
    // In the order the question listed them.
    const ordered = try gpa.alloc([]const u8, list.len);
    defer gpa.free(ordered);
    var n: usize = 0;
    for (open.ids, marks) |id, marked| if (marked) {
        ordered[n] = id;
        n += 1;
    };
    return try protocol.clientPromptReply(gpa, open.call, .{ .ids = ordered });
}

fn indexOf(ids: []const []u8, id: []const u8) ?usize {
    for (ids, 0..) |known, i| if (std.mem.eql(u8, known, id)) return i;
    return null;
}

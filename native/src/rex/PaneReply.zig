//! A pane notification's reply rules (#32, #303, from `PaneReply.kt`): whether a prompt can be
//! answered from its notification at all, the buttons a phone and a watch get, the keys an answer
//! writes, and the check of the app's own record before it writes. Only prompts whose keys were
//! measured get a plan: a Claude Code question whose choices its message lists, and a Claude Code
//! or Codex permission request. omp's menu takes no number keys and its message lists no choices,
//! so the place of its free answer is not known; Codex questions were not measured.
//!
//! Pure: nothing is kept between calls. The app hands the plan it keeps and its own record, and
//! acts on the answer.

const std = @import("std");
const Allocator = std.mem.Allocator;

/// The programs whose prompts were measured (`ReplyAgent`).
pub const Agent = enum { claude, codex };

/// How a prompt can be answered (`ReplyPlan`): a Claude question's listed choices, where the
/// reply field's free answer goes after them, or a permission request.
pub const Plan = union(enum) {
    /// The message's choices; "Type something" is the entry after them.
    question: []const []const u8,
    permission: Agent,
};

/// A notification button's intent action (`ReplyAction`).
pub const Action = enum { answer, approve, deny };

/// What the app's own record of the pane says of an answer before it is sent (`ReplyCheck`).
pub const Check = enum(u8) {
    /// The record is the one the notification was made for.
    same = 0,
    /// The record is another report of the prompt, or of another kind.
    changed = 1,
    /// The program is no longer blocked.
    not_blocked = 2,
    /// The app has no record to compare: only the server's check decides.
    unknown = 3,
};

/// A notification button: `choices` for the reply field of an answer. `choice` is a button that
/// answers with that one choice, without a reply field: a watch's.
pub const Button = struct {
    action: Action,
    label: []const u8,
    authentication_required: bool = false,
    choices: ?[]const []const u8 = null,
    choice: ?[]const u8 = null,
};

/// The writes of an answer, in order, and the words the notification shows for it.
pub const Keys = struct {
    writes: []const []const u8,
    shown: []const u8,
};

const ESC = "\x1b";

// ---- the input shapes (JSON) ----

const PlanIn = struct {
    kind: []const u8,
    reason: ?[]const u8 = null,
    agent: ?[]const u8 = null,
    choices: ?[]const []const u8 = null,
    updated_at: ?[]const u8 = null,
};

const PlanWire = struct {
    kind: []const u8,
    choices: ?[]const []const u8 = null,
    agent: ?[]const u8 = null,
};

const KeysIn = struct {
    plan: PlanWire,
    action: []const u8,
    text: ?[]const u8 = null,
};

const SeenIn = struct {
    state: ?[]const u8 = null,
    kind: ?[]const u8 = null,
    updated_at: ?[]const u8 = null,
};

const CheckIn = struct {
    seen: ?SeenIn = null,
    reason: ?[]const u8 = null,
    updated_at: ?[]const u8 = null,
};

const ButtonOut = struct {
    action: []const u8,
    label: []const u8,
    auth: bool = false,
    choices: ?[]const []const u8 = null,
    choice: ?[]const u8 = null,
};

fn agentOf(text: ?[]const u8) ?Agent {
    const name = text orelse return null;
    return std.meta.stringToEnum(Agent, name);
}

fn planOf(kind: []const u8, reason: ?[]const u8, agent: ?[]const u8, choices: ?[]const []const u8, updated_at: ?[]const u8) ?Plan {
    if (!std.mem.eql(u8, kind, "blocked") or updated_at == null or updated_at.?.len == 0) return null;
    const who = agentOf(agent) orelse return null;
    const why = reason orelse return null;
    if (std.mem.eql(u8, why, "question")) {
        if (who != .claude) return null;
        return .{ .question = choices orelse return null };
    }
    if (std.mem.eql(u8, why, "permission")) return .{ .permission = who };
    return null;
}

fn planWireOf(wire: PlanWire) ?Plan {
    if (std.mem.eql(u8, wire.kind, "question")) return .{ .question = wire.choices orelse return null };
    if (!std.mem.eql(u8, wire.kind, "permission")) return null;
    return .{ .permission = agentOf(wire.agent) orelse return null };
}

/// The plan for a notification of `kind` with the program's `reason`, from `agent` (its hint as
/// `TabAgent.from` reads it), with the `choices` its message lists. Only a blocked status record
/// with a report time gets one: without it the answer could not be checked against the prompt
/// that is up. `kind` is the `PaneAlertKind`'s name in lower case.
pub fn plan(gpa: Allocator, input: []const u8) !?[]u8 {
    const parsed = try std.json.parseFromSlice(PlanIn, gpa, input, .{ .ignore_unknown_fields = true });
    defer parsed.deinit();
    const in = parsed.value;
    const found = planOf(in.kind, in.reason, in.agent, in.choices, in.updated_at) orelse return null;
    return switch (found) {
        .question => |choices| try std.json.Stringify.valueAlloc(gpa, .{ .kind = "question", .choices = choices }, .{}),
        .permission => |agent| try std.json.Stringify.valueAlloc(gpa, .{ .kind = "permission", .agent = @tagName(agent) }, .{}),
    };
}

fn buttonsOf(gpa: Allocator, found: Plan) ![]u8 {
    var list: std.ArrayList(ButtonOut) = .empty;
    defer list.deinit(gpa);
    switch (found) {
        .question => |choices| try list.append(gpa, .{ .action = "answer", .label = "Answer", .choices = choices }),
        .permission => {
            try list.append(gpa, .{ .action = "approve", .label = "Approve", .auth = true });
            try list.append(gpa, .{ .action = "deny", .label = "Deny" });
        },
    }
    return std.json.Stringify.valueAlloc(gpa, .{ .buttons = list.items }, .{});
}

/// The buttons of the plan: a question's reply field, or a permission's approve (which runs a
/// command, so it waits for the phone's unlock) and deny. Empty for no plan.
pub fn buttons(gpa: Allocator, input: []const u8) ![]u8 {
    const parsed = std.json.parseFromSlice(PlanWire, gpa, input, .{ .ignore_unknown_fields = true }) catch
        return std.json.Stringify.valueAlloc(gpa, .{ .buttons = &[_]ButtonOut{} }, .{});
    defer parsed.deinit();
    const found = planWireOf(parsed.value) orelse return std.json.Stringify.valueAlloc(gpa, .{ .buttons = &[_]ButtonOut{} }, .{});
    return buttonsOf(gpa, found);
}

fn wearOf(gpa: Allocator, found: Plan) ![]u8 {
    switch (found) {
        .question => |choices| {
            var list: std.ArrayList(ButtonOut) = .empty;
            defer list.deinit(gpa);
            for (choices) |choice| try list.append(gpa, .{ .action = "answer", .label = choice, .choice = choice });
            try list.append(gpa, .{ .action = "answer", .label = "Answer" });
            return std.json.Stringify.valueAlloc(gpa, .{ .buttons = list.items }, .{});
        },
        .permission => return buttonsOf(gpa, found),
    }
}

/// The buttons a watch shows, in place of `buttons`: a question's choices each as a button of its
/// own, then the reply field for a free answer. A watch does not show a reply field's choices.
pub fn wear(gpa: Allocator, input: []const u8) ![]u8 {
    const parsed = std.json.parseFromSlice(PlanWire, gpa, input, .{ .ignore_unknown_fields = true }) catch
        return std.json.Stringify.valueAlloc(gpa, .{ .buttons = &[_]ButtonOut{} }, .{});
    defer parsed.deinit();
    const found = planWireOf(parsed.value) orelse return std.json.Stringify.valueAlloc(gpa, .{ .buttons = &[_]ButtonOut{} }, .{});
    return wearOf(gpa, found);
}

/// `text` as one line the terminal takes as typed (`cleanAnswer`): line breaks and tabs become a
/// space and other control characters go. The code adds the Enter that submits.
pub fn clean(gpa: Allocator, text: []const u8) ![]u8 {
    var out: std.ArrayList(u8) = .empty;
    defer out.deinit(gpa);
    var i: usize = 0;
    var in_break = false;
    while (i < text.len) {
        const b = text[i];
        if (b == '\r' or b == '\n' or b == '\t') {
            if (!in_break) try out.append(gpa, ' ');
            in_break = true;
            i += 1;
            continue;
        }
        if (b == 0xe2 and i + 2 < text.len and text[i + 1] == 0x80 and (text[i + 2] == 0xa8 or text[i + 2] == 0xa9)) {
            if (!in_break) try out.append(gpa, ' ');
            in_break = true;
            i += 3;
            continue;
        }
        in_break = false;
        // The controls left: C0 and C1 (`[\u0000-\u001f\u007f-\u009f]`).
        if (b < 0x20 or b == 0x7f) {
            i += 1;
            continue;
        }
        if (b == 0xc2 and i + 1 < text.len and text[i + 1] >= 0x80 and text[i + 1] <= 0x9f) {
            i += 2;
            continue;
        }
        try out.append(gpa, b);
        i += 1;
    }
    // `trim`: the whitespace ends go. Kotlin's `cleanAnswer` trimmed with `String.trim()`, which
    // reads a character as whitespace when `Character.isWhitespace` or `Character.isSpaceChar`
    // says so: the union of the two, so the non-breaking spaces U+00A0, U+2007 and U+202F go too
    // (#818). The line breaks and the controls are gone by now, turned into spaces or dropped.
    var start: usize = 0;
    while (spaceLen(out.items, start)) |len| start += len;
    var end: usize = out.items.len;
    while (end > start) {
        const from = spaceBefore(out.items, end) orelse break;
        end = from;
    }
    return gpa.dupe(u8, out.items[start..end]);
}

/// The byte length of a whitespace character at `i`, null otherwise.
fn spaceLen(text: []const u8, i: usize) ?usize {
    if (i >= text.len) return null;
    const b = text[i];
    if (b == ' ') return 1;
    if (b == 0xc2 and i + 1 < text.len and text[i + 1] == 0xa0) return 2; // U+00A0
    if (b == 0xe1 and i + 2 < text.len and text[i + 1] == 0x9a and text[i + 2] == 0x80) return 3; // U+1680
    if (b == 0xe2 and i + 2 < text.len and text[i + 1] == 0x80) {
        const third = text[i + 2];
        if (third <= 0x8a or third == 0xaf) return 3; // U+2000-200A (the union keeps U+2007), U+202F
    }
    if (b == 0xe2 and i + 2 < text.len and text[i + 1] == 0x81 and text[i + 2] == 0x9f) return 3; // U+205F
    if (b == 0xe3 and i + 2 < text.len and text[i + 1] == 0x80 and text[i + 2] == 0x80) return 3; // U+3000
    return null;
}

/// The start of a whitespace character that ends at `end`, null otherwise.
fn spaceBefore(text: []const u8, end: usize) ?usize {
    if (end == 0) return null;
    const b = text[end - 1];
    if (b == ' ') return end - 1;
    if (end >= 2 and text[end - 2] == 0xc2 and b == 0xa0) return end - 2;
    if (end >= 3 and text[end - 3] == 0xe1 and text[end - 2] == 0x9a and b == 0x80) return end - 3;
    if (end >= 3 and text[end - 3] == 0xe2 and text[end - 2] == 0x80) {
        if (b <= 0x8a or b == 0xaf) return end - 3;
    }
    if (end >= 3 and text[end - 3] == 0xe2 and text[end - 2] == 0x81 and b == 0x9f) return end - 3;
    if (end >= 3 and text[end - 3] == 0xe3 and text[end - 2] == 0x80 and b == 0x80) return end - 3;
    return null;
}

fn keysOf(gpa: Allocator, found: Plan, action: Action, text: ?[]const u8) !?[]u8 {
    switch (found) {
        .question => |choices| {
            if (action != .answer) return null;
            const answer = try clean(gpa, text orelse "");
            defer gpa.free(answer);
            if (answer.len == 0) return null;
            const choice = for (choices, 0..) |listed, i| {
                const shown = try clean(gpa, listed);
                defer gpa.free(shown);
                if (std.mem.eql(u8, shown, answer)) break i;
            } else null;
            if (choice) |index| {
                const number = try std.fmt.allocPrint(gpa, "{d}", .{index + 1});
                defer gpa.free(number);
                return try std.json.Stringify.valueAlloc(gpa, .{ .writes = [_][]const u8{number}, .shown = choices[index] }, .{});
            }
            const number = try std.fmt.allocPrint(gpa, "{d}", .{choices.len + 1});
            defer gpa.free(number);
            const submit = try std.fmt.allocPrint(gpa, "{s}\r", .{answer});
            defer gpa.free(submit);
            return try std.json.Stringify.valueAlloc(gpa, .{ .writes = [_][]const u8{ number, submit }, .shown = answer }, .{});
        },
        .permission => |agent| return switch (action) {
            .approve => try std.json.Stringify.valueAlloc(gpa, .{ .writes = [_][]const u8{if (agent == .claude) "1" else "y"}, .shown = "Approved" }, .{}),
            .deny => try std.json.Stringify.valueAlloc(gpa, .{ .writes = [_][]const u8{ESC}, .shown = "Denied" }, .{}),
            .answer => null,
        },
    }
}

/// The keys that answer `plan` with `action` and, for an answer, the reply `text`. Null when
/// there is nothing to send.
/// - Claude question: a choice is its number, no Enter. Other text is the number of "Type
///   something", then the text and Enter, as two writes.
/// - Claude permission: Approve is 1 ("Yes"); Deny is Esc, since the place of "No" varies.
/// - Codex permission: Approve is y ("Yes, proceed"); Deny is Esc.
pub fn keys(gpa: Allocator, input: []const u8) !?[]u8 {
    const parsed = try std.json.parseFromSlice(KeysIn, gpa, input, .{ .ignore_unknown_fields = true });
    defer parsed.deinit();
    const in = parsed.value;
    const found = planWireOf(in.plan) orelse return null;
    const action = std.meta.stringToEnum(Action, in.action) orelse return null;
    return keysOf(gpa, found, action, in.text);
}

fn checkOf(state: ?[]const u8, kind: ?[]const u8, seen_updated_at: ?[]const u8, reason: ?[]const u8, updated_at: ?[]const u8) Check {
    const now_state = state orelse return .unknown;
    if (!std.mem.eql(u8, now_state, "blocked")) return .not_blocked;
    if (kind) |seen_kind| {
        const why = reason orelse return .changed;
        if (!std.mem.eql(u8, seen_kind, why)) return .changed;
    } else if (reason != null) return .changed;
    const was = if (updated_at) |text| instant(text) else null;
    const now = if (seen_updated_at) |text| instant(text) else null;
    if (was == null or now == null) {
        if (updated_at == null and seen_updated_at == null) return .same;
        if (updated_at != null and seen_updated_at != null and std.mem.eql(u8, updated_at.?, seen_updated_at.?)) return .same;
        return .unknown;
    }
    return if (was.? == now.?) .same else .changed;
}

/// Compare the app's latest record of the pane (`seen`) with the notification's `reason` and
/// `updated_at`. A known change stops the answer at once; the core then checks the server's
/// status again before it writes.
pub fn check(input: []const u8) Check {
    // The caller never sends text it cannot read; a `check` of one that is not is the recordless answer.
    var buf: [1024]u8 = undefined;
    var fba = std.heap.FixedBufferAllocator.init(&buf);
    const parsed = std.json.parseFromSliceLeaky(CheckIn, fba.allocator(), input, .{ .ignore_unknown_fields = true }) catch return .unknown;
    const seen = parsed.seen;
    return checkOf(
        if (seen) |s| s.state else null,
        if (seen) |s| s.kind else null,
        if (seen) |s| s.updated_at else null,
        parsed.reason,
        parsed.updated_at,
    );
}

/// An instant as nanoseconds since the epoch, for `Instant.parse`'s shape:
/// `YYYY-MM-DDTHH:MM:SS[.fraction](Z|±HH:MM)`. Null for anything else.
fn instant(text: []const u8) ?i128 {
    if (text.len < 20) return null;
    const year = digits(text[0..4]) orelse return null;
    if (text[4] != '-') return null;
    const month = digits(text[5..7]) orelse return null;
    if (text[7] != '-') return null;
    const day = digits(text[8..10]) orelse return null;
    if (text[10] != 'T') return null;
    const hour = digits(text[11..13]) orelse return null;
    if (text[13] != ':') return null;
    const minute = digits(text[14..16]) orelse return null;
    if (text[16] != ':') return null;
    const second = digits(text[17..19]) orelse return null;
    var i: usize = 19;
    var nanos: i128 = 0;
    if (i < text.len and text[i] == '.') {
        i += 1;
        const start = i;
        while (i < text.len and i - start < 9 and text[i] >= '0' and text[i] <= '9') : (i += 1) {
            nanos = nanos * 10 + (text[i] - '0');
        }
        if (i == start) return null;
        var pad: usize = i - start;
        while (pad < 9) : (pad += 1) nanos *= 10;
    }
    if (i >= text.len) return null;
    var offset: i128 = 0;
    if (text[i] == 'Z') {
        if (i + 1 != text.len) return null;
    } else {
        const sign: i128 = if (text[i] == '-') -1 else if (text[i] == '+') 1 else return null;
        if (i + 6 != text.len) return null;
        const off_hour = digits(text[i + 1 .. i + 3]) orelse return null;
        if (text[i + 3] != ':') return null;
        const off_minute = digits(text[i + 4 .. i + 6]) orelse return null;
        offset = sign * (off_hour * 3600 + off_minute * 60);
    }
    const days = daysFromCivil(year, month, day);
    const seconds: i128 = days * 86400 + hour * 3600 + minute * 60 + second - offset;
    return seconds * 1_000_000_000 + nanos;
}

fn digits(text: []const u8) ?i128 {
    var value: i128 = 0;
    for (text) |b| {
        if (b < '0' or b > '9') return null;
        value = value * 10 + (b - '0');
    }
    return value;
}

/// The days since 1970-01-01 of a civil date (Howard Hinnant's `days_from_civil`).
fn daysFromCivil(year: i128, month: i128, day: i128) i128 {
    const y = if (month <= 2) year - 1 else year;
    const era = @divFloor(y, 400);
    const yoe = y - era * 400;
    const doy = @divFloor(153 * (month + (if (month > 2) @as(i128, -3) else @as(i128, 9))) + 2, 5) + day - 1;
    const doe = yoe * 365 + @divFloor(yoe, 4) - @divFloor(yoe, 100) + doy;
    return era * 146_097 + doe - 719_468;
}

// ---- tests ----

const testing = std.testing;

const claude: ?[]const u8 = "claude";
const codex: ?[]const u8 = "codex";
const at = "2026-11-21T09:00:00Z";
const choices_ab = [_][]const u8{ "A", "B" };

test "only measured prompts get a plan" {
    try testing.expect(planOf("blocked", "question", "claude", &choices_ab, at) != null);
    try testing.expect(planOf("blocked", "permission", "claude", null, at) != null);
    try testing.expect(planOf("blocked", "permission", "codex", null, at) != null);
    // A Claude question without listed choices, omp, Codex questions, nothing, other kinds and no report time.
    try testing.expect(planOf("blocked", "question", "claude", null, at) == null);
    try testing.expect(planOf("blocked", "question", "codex", &choices_ab, at) == null);
    try testing.expect(planOf("blocked", "permission", "omp", null, at) == null);
    try testing.expect(planOf("blocked", "question", null, &choices_ab, at) == null);
    try testing.expect(planOf("blocked", "auth", "claude", null, at) == null);
    try testing.expect(planOf("blocked", null, "claude", null, at) == null);
    try testing.expect(planOf("done", "permission", "claude", null, at) == null);
    try testing.expect(planOf("error", "permission", "codex", null, at) == null);
    try testing.expect(planOf("working", "permission", "claude", null, at) == null);
    try testing.expect(planOf("blocked", "permission", "claude", null, null) == null);
    try testing.expect(planOf("blocked", "permission", "claude", null, "") == null);

    const question = planOf("blocked", "question", "claude", &choices_ab, at).?;
    try testing.expectEqualStrings("A", question.question[0]);
}

test "every resolved agent reads its own alias-free code" {
    try testing.expectEqual(Plan{ .permission = .claude }, planOf("blocked", "permission", "claude", null, at).?);
    try testing.expectEqual(Plan{ .permission = .codex }, planOf("blocked", "permission", "codex", null, at).?);
    try testing.expect(agentOf("omp") == null);
    try testing.expect(agentOf(null) == null);
}

test "the phone gets the reply field or approve and deny" {
    const answered = try buttonsOf(testing.allocator, .{ .question = &choices_ab });
    defer testing.allocator.free(answered);
    try testing.expect(std.mem.find(u8, answered, "\"action\":\"answer\"") != null);
    try testing.expect(std.mem.find(u8, answered, "\"label\":\"Answer\"") != null);
    try testing.expect(std.mem.find(u8, answered, "\"choices\":[\"A\",\"B\"]") != null);
    try testing.expect(std.mem.find(u8, answered, "Approve") == null);

    const permission = try buttonsOf(testing.allocator, .{ .permission = .claude });
    defer testing.allocator.free(permission);
    try testing.expect(std.mem.find(u8, permission, "\"action\":\"approve\"") != null);
    try testing.expect(std.mem.find(u8, permission, "\"auth\":true") != null);
    try testing.expect(std.mem.find(u8, permission, "\"action\":\"deny\"") != null);
    try testing.expect(std.mem.find(u8, permission, "\"auth\":false") != null);
    try testing.expect(std.mem.find(u8, permission, "choices") != null);
}

test "a watch gets each choice as a plain answer button, then the reply field" {
    const answer: Plan = .{ .question = &choices_ab };
    const worn = try wearOf(testing.allocator, answer);
    defer testing.allocator.free(worn);
    try testing.expect(std.mem.find(u8, worn, "\"label\":\"A\"") != null);
    try testing.expect(std.mem.find(u8, worn, "\"choice\":\"A\"") != null);
    try testing.expect(std.mem.find(u8, worn, "\"label\":\"Answer\"") != null);
    try testing.expect(std.mem.find(u8, worn, "\"choices\":[") == null);

    const permission = try wearOf(testing.allocator, .{ .permission = .claude });
    defer testing.allocator.free(permission);
    const plain = try buttonsOf(testing.allocator, .{ .permission = .claude });
    defer testing.allocator.free(plain);
    try testing.expectEqualStrings(plain, permission);
}

test "an empty plan has no buttons" {
    const none = try buttons(testing.allocator, "{\"kind\":\"other\"}");
    defer testing.allocator.free(none);
    try testing.expect(std.mem.find(u8, none, "\"buttons\":[]") != null);
    const worn = try wear(testing.allocator, "not json");
    defer testing.allocator.free(worn);
    try testing.expect(std.mem.find(u8, worn, "\"buttons\":[]") != null);
}

test "answers become the measured keys" {
    const listed: Plan = .{ .question = &[_][]const u8{ "Red", "Green", "Blue" } };
    const green = (try keysOf(testing.allocator, listed, .answer, "Green")).?;
    defer testing.allocator.free(green);
    try testing.expect(std.mem.find(u8, green, "\"writes\":[\"2\"]") != null);
    try testing.expect(std.mem.find(u8, green, "\"shown\":\"Green\"") != null);

    const blue = (try keysOf(testing.allocator, listed, .answer, " Blue\n")).?;
    defer testing.allocator.free(blue);
    try testing.expect(std.mem.find(u8, blue, "\"writes\":[\"3\"]") != null);

    // A free answer: "Type something" is the entry after the choices, then the text and Enter.
    const mango = (try keysOf(testing.allocator, listed, .answer, "망고")).?;
    defer testing.allocator.free(mango);
    try testing.expect(std.mem.find(u8, mango, "\"writes\":[\"4\",\"망고\\r\"]") != null);
    try testing.expect(std.mem.find(u8, mango, "\"shown\":\"망고\"") != null);

    try testing.expect(try keysOf(testing.allocator, listed, .answer, " \n ") == null);
    try testing.expect(try keysOf(testing.allocator, listed, .answer, null) == null);
    try testing.expect(try keysOf(testing.allocator, listed, .approve, null) == null);

    const claude_yes = (try keysOf(testing.allocator, .{ .permission = .claude }, .approve, null)).?;
    defer testing.allocator.free(claude_yes);
    try testing.expect(std.mem.find(u8, claude_yes, "\"writes\":[\"1\"]") != null);
    const denied = (try keysOf(testing.allocator, .{ .permission = .codex }, .deny, null)).?;
    defer testing.allocator.free(denied);
    try testing.expect(std.mem.find(u8, denied, "\"writes\":[\"\\u001b\"]") != null);
    const codex_yes = (try keysOf(testing.allocator, .{ .permission = .codex }, .approve, null)).?;
    defer testing.allocator.free(codex_yes);
    try testing.expect(std.mem.find(u8, codex_yes, "\"writes\":[\"y\"]") != null);
    try testing.expect(try keysOf(testing.allocator, .{ .permission = .codex }, .answer, "y") == null);
}

test "answers lose control characters and line breaks" {
    const one = try clean(testing.allocator, "one\ntwo\r\nthree");
    defer testing.allocator.free(one);
    try testing.expectEqualStrings("one two three", one);
    const tab = try clean(testing.allocator, "a\tb");
    defer testing.allocator.free(tab);
    try testing.expectEqualStrings("a b", tab);
    // Control characters go; what remains is printable text, which only types itself.
    const escape = try clean(testing.allocator, "rm\x1b -rf\x03");
    defer testing.allocator.free(escape);
    try testing.expectEqualStrings("rm -rf", escape);
    const bracket = try clean(testing.allocator, "\x1b[2K");
    defer testing.allocator.free(bracket);
    try testing.expectEqualStrings("[2K", bracket);
    const separators = try clean(testing.allocator, "x\u{2028}y\u{85}");
    defer testing.allocator.free(separators);
    try testing.expectEqualStrings("x y", separators);
    const korean = try clean(testing.allocator, "  한글 답\x07 ");
    defer testing.allocator.free(korean);
    try testing.expectEqualStrings("한글 답", korean);
    // Unicode spaces at the ends go, the no-break space among them, as the old `trim()` read them.
    const spaces = try clean(testing.allocator, "\u{3000}a\u{2003} \u{a0}");
    defer testing.allocator.free(spaces);
    try testing.expectEqualStrings("a", spaces);
    // An answer that is only control characters sends nothing.
    try testing.expect(try keysOf(testing.allocator, .{ .question = &choices_ab }, .answer, "\x1b\x03") == null);
}

test "an answer's ends lose the non-breaking spaces and the separators the old trim lost" {
    // `String.trim()` of `cleanAnswer` read a character as whitespace when `Character.isWhitespace`
    // or `Character.isSpaceChar` said so; the union keeps the non-breaking spaces at the ends from
    // surviving (#818).
    const nbsp = try clean(testing.allocator, "\u{a0}b\u{a0}");
    defer testing.allocator.free(nbsp);
    try testing.expectEqualStrings("b", nbsp);
    const figure = try clean(testing.allocator, "\u{2007}c\u{2007}");
    defer testing.allocator.free(figure);
    try testing.expectEqualStrings("c", figure);
    const narrow = try clean(testing.allocator, "\u{202f}d\u{202f}");
    defer testing.allocator.free(narrow);
    try testing.expectEqualStrings("d", narrow);
    // The line and paragraph separators become spaces above, and the information separators go
    // with the controls; nothing of them stays at an end.
    const separators = try clean(testing.allocator, "\u{2028}e\u{2029}");
    defer testing.allocator.free(separators);
    try testing.expectEqualStrings("e", separators);
    const infos = try clean(testing.allocator, "\u{b}f\u{1c}");
    defer testing.allocator.free(infos);
    try testing.expectEqualStrings("f", infos);
    // An answer of non-breaking spaces alone sends nothing, as it did before #783.
    try testing.expect(try keysOf(testing.allocator, .{ .question = &choices_ab }, .answer, "\u{a0}\u{202f}") == null);
}

test "the app's record stops a changed prompt" {
    const same = "{\"seen\":{\"state\":\"blocked\",\"kind\":\"question\",\"updated_at\":\"2026-11-21T09:00:00Z\"},\"reason\":\"question\",\"updated_at\":\"2026-11-21T09:00:00Z\"}";
    try testing.expectEqual(Check.same, check(same));
    const later = "{\"seen\":{\"state\":\"blocked\",\"kind\":\"question\",\"updated_at\":\"2026-11-21T09:00:01Z\"},\"reason\":\"question\",\"updated_at\":\"2026-11-21T09:00:00Z\"}";
    try testing.expectEqual(Check.changed, check(later));
    const other_kind = "{\"seen\":{\"state\":\"blocked\",\"kind\":\"question\",\"updated_at\":\"2026-11-21T09:00:00Z\"},\"reason\":\"permission\",\"updated_at\":\"2026-11-21T09:00:00Z\"}";
    try testing.expectEqual(Check.changed, check(other_kind));
    const done = "{\"seen\":{\"state\":\"done\",\"kind\":\"question\",\"updated_at\":\"2026-11-21T09:00:00Z\"},\"reason\":\"question\",\"updated_at\":\"2026-11-21T09:00:00Z\"}";
    try testing.expectEqual(Check.not_blocked, check(done));
    const clear = "{\"seen\":{\"state\":\"clear\",\"kind\":\"question\",\"updated_at\":\"2026-11-21T09:00:00Z\"},\"reason\":\"question\",\"updated_at\":\"2026-11-21T09:00:00Z\"}";
    try testing.expectEqual(Check.not_blocked, check(clear));
    try testing.expectEqual(Check.unknown, check("{}"));
    try testing.expectEqual(Check.unknown, check("{\"reason\":\"question\",\"updated_at\":\"2026-11-21T09:00:00Z\"}"));
    const no_time = "{\"seen\":{\"state\":\"blocked\",\"kind\":\"question\"},\"reason\":\"question\",\"updated_at\":\"2026-11-21T09:00:00Z\"}";
    try testing.expectEqual(Check.unknown, check(no_time));
    // No kind on either side is none to compare, not a change: the times still decide.
    const unkinded = "{\"seen\":{\"state\":\"blocked\",\"updated_at\":\"2026-11-21T09:00:00Z\"},\"updated_at\":\"2026-11-21T09:00:00Z\"}";
    try testing.expectEqual(Check.same, check(unkinded));
    const empty_kind = "{\"seen\":{\"state\":\"blocked\",\"kind\":\"\",\"updated_at\":\"2026-11-21T09:00:00Z\"},\"updated_at\":\"2026-11-21T09:00:00Z\"}";
    try testing.expectEqual(Check.changed, check(empty_kind));
}

test "instants compare as the instant, whatever the offset or fraction" {
    try testing.expectEqual(instant("2026-11-21T09:00:00Z"), instant("2026-11-21T09:00:00.000Z"));
    try testing.expectEqual(instant("2026-11-21T10:00:00+01:00"), instant("2026-11-21T09:00:00Z"));
    try testing.expect(instant("2026-11-21") == null);
    try testing.expect(instant("2026-11-21T09:00:00") == null);
    try testing.expect(instant("2026-11-21T09:00:00.Z") == null);
}

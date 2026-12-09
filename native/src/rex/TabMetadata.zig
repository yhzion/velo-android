//! Display metadata from the terminal's process and program_status methods.
const std = @import("std");
const model = @import("model.zig");

pub fn agent(value: []const u8) ?[]const u8 {
    const base = std.fs.path.basenameWindows(value);
    const name = if (std.ascii.endsWithIgnoreCase(base, ".exe")) base[0 .. base.len - 4] else base;
    const aliases = .{
        .{ "claude", "claude" },      .{ "claude-code", "claude" },
        .{ "codex", "codex" },        .{ "codex-cli", "codex" },
        .{ "openai-codex", "codex" }, .{ "pi", "pi" },
        .{ "pi-coding-agent", "pi" }, .{ "omp", "omp" },
        .{ "oh-my-pi", "omp" },       .{ "gemini", "gemini" },
        .{ "gemini-cli", "gemini" },  .{ "opencode", "opencode" },
        .{ "agy", "antigravity" },    .{ "antigravity", "antigravity" },
        .{ "copilot", "copilot" },    .{ "github-copilot", "copilot" },
        .{ "cursor", "cursor" },      .{ "cursor-agent", "cursor" },
        .{ "kiro", "kiro" },          .{ "kiro-cli", "kiro" },
        .{ "kiro-cli-chat", "kiro" }, .{ "amp", "amp" },
        .{ "kimi", "kimi" },          .{ "kimi-cli", "kimi" },
    };
    inline for (aliases) |pair| if (std.ascii.eqlIgnoreCase(name, pair[0])) return pair[1];
    return null;
}

pub fn processAgent(proc: std.json.Value) ?[]const u8 {
    // An agent run by an interpreter such as node shows up only in script.
    for ([_][]const u8{ "invoked_path", "argv0", "name", "path", "script" }) |field| {
        const path = model.str(model.get(proc, field)) orelse continue;
        if (agent(path)) |id| return id;
        // Native Claude installs resolve the executable symlink to a version number.
        if (std.mem.find(u8, path, "/.local/share/claude/versions/") != null) return "claude";
        if (std.mem.find(u8, path, "/.local/share/cursor-agent/versions/") != null) return "cursor";
        // A package's entry script can be named cli.js even when its interpreter is node.
        const packages = .{
            .{ "/node_modules/@anthropic-ai/claude-code/", "claude" },
            .{ "/node_modules/@openai/codex/", "codex" },
            .{ "/node_modules/@mariozechner/pi-coding-agent/", "pi" },
            .{ "/node_modules/@earendil-works/pi-coding-agent/", "pi" },
            .{ "/node_modules/@oh-my-pi/pi-coding-agent/", "omp" },
            .{ "/node_modules/@github/copilot/", "copilot" },
            .{ "/node_modules/@ampcode/cli/", "amp" },
            .{ "/node_modules/@sourcegraph/amp/", "amp" },
            .{ "/node_modules/@google/gemini-cli/", "gemini" },
        };
        inline for (packages) |pair| if (std.mem.find(u8, path, pair[0]) != null) return pair[1];
    }
    return null;
}

/// pnpm can run as Node with only the entry script identifying the foreground tool.
pub fn program(proc: std.json.Value) []const u8 {
    const name = string(proc, "name");
    if (!std.ascii.eqlIgnoreCase(name, "node") and !std.ascii.eqlIgnoreCase(name, "node.exe")) return name;
    const script = string(proc, "script");
    const base = std.fs.path.basenameWindows(script);
    if (std.ascii.eqlIgnoreCase(base, "pnpm") or std.ascii.eqlIgnoreCase(base, "pnpm.cjs")) return "pnpm";
    return name;
}

/// The name of the program a restart of the terminal runs again, from a
/// `com.superlogical.terminal.program_resume_records` result (#800): that of the record marked
/// `chosen`, and "" when none is. The server marks the one record a restart would resume and
/// leaves `chosen` out of the others, so a list without it resumes nothing.
/// Only this is read: a record's command and variables can hold secrets, such as a token
/// passed as a flag, so none of them is kept.
pub fn resumeProgram(result: std.json.Value) []const u8 {
    for (model.items(model.get(result, "records"))) |record| {
        if (model.boolean(model.get(record, "chosen")) == true) return string(record, "program");
    }
    return "";
}

test "a resume record is named by the program it marks as chosen, and only by that" {
    var arena: std.heap.ArenaAllocator = .init(std.testing.allocator);
    defer arena.deinit();
    // The shape measured on Rex Server 1.0.2-preview.2.
    const chosen_second = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(),
        \\{"records":[{"owner":{"pid":3497780,"name":"bash"},"program":"htop","reported_at":"2026-12-08T11:56:42Z"},
        \\{"owner":{"pid":3497781,"name":"bash"},"program":"claude","cwd":"/tmp/800-resume","reported_at":"2026-12-08T11:56:43Z",
        \\ "chosen":true,"untrusted_reason":"no_rule","command":["claude","--resume","demo-session"]}]}
    , .{});
    try std.testing.expectEqualStrings("claude", resumeProgram(chosen_second));
    for ([_][2][]const u8{
        .{ "{\"records\":[{\"program\":\"a\",\"chosen\":false},{\"program\":\"b\"}]}", "" },
        .{ "{\"records\":[{\"owner\":{\"pid\":1,\"name\":\"zsh\"},\"program\":\"vim\",\"reported_at\":\"2026-12-08T11:56:43Z\"}]}", "" },
        .{ "{\"records\":[{\"program\":\"a\"},{\"program\":\"b\",\"chosen\":true}]}", "b" },
        .{ "{\"records\":[]}", "" },
        .{ "{}", "" },
        .{ "null", "" },
        .{ "{\"records\":\"none\"}", "" },
        .{ "{\"records\":[{\"owner\":{\"pid\":1,\"name\":\"zsh\"},\"reported_at\":\"2026-12-08T11:56:43Z\",\"command\":[\"ls\"]}]}", "" },
    }) |case| {
        const result = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(), case[0], .{});
        try std.testing.expectEqualStrings(case[1], resumeProgram(result));
    }
}

test "pnpm's Node entry identifies the tool" {
    var arena: std.heap.ArenaAllocator = .init(std.testing.allocator);
    defer arena.deinit();
    const proc = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(),
        \\{"name":"node","script":"/usr/lib/node_modules/pnpm/bin/pnpm.cjs"}
    , .{});
    try std.testing.expectEqualStrings("pnpm", program(proc));
}

const Kind = enum { permission, question, auth };

pub const Details = struct {
    app: []const u8 = "",
    app_from_child: bool = false,
    title: []const u8 = "",
    summary: []const u8 = "",
    kind: ?Kind = null,
    reported_idle: bool = false,
    /// How far a working or blocked program says it is, 0 to 100; null when it did not say.
    progress: ?u8 = null,

    /// The root names the conversation. A child can supply its own identity and
    /// reason for attention. The server resolves inherited identities in effective_app.
    pub fn read(result: std.json.Value, activity: model.Activity, since: ?i64) Details {
        var root: std.json.Value = .null;
        var selected: std.json.Value = .null;
        // The first progress of a record in the shown state, the root's first: the record selected is the one
        // reported longest ago, which a record that reports its progress seldom is.
        var shared_progress: ?u8 = null;
        for (model.items(model.get(result, "records"))) |r| {
            const state = std.meta.stringToEnum(model.Activity, string(r, "state")) orelse continue;
            if (string(r, "id").len == 0) root = r;
            if (state == activity and shared_progress == null) shared_progress = percent(model.get(r, "progress"));
            if (state != activity or selected != .null) continue;
            if (since) |ms| {
                if (model.parseRfc3339Ms(string(r, "updated_at")) != ms) continue;
            }
            selected = r;
        }
        const root_app = first(string(root, "app"), string(root, "effective_app"));
        const app = first(root_app, first(string(selected, "app"), string(selected, "effective_app")));
        return .{
            .app = agent(app) orelse app,
            .app_from_child = root_app.len == 0 and app.len > 0 and string(selected, "id").len > 0,
            .title = first(string(root, "title"), string(selected, "title")),
            .summary = first(string(selected, "msg"), string(root, "msg")),
            .kind = if (activity == .blocked) std.meta.stringToEnum(Kind, string(selected, "kind")) else null,
            .reported_idle = activity == .idle and selected != .null,
            .progress = if (activity == .working or activity == .blocked)
                percent(model.get(selected, "progress")) orelse shared_progress
            else
                null,
        };
    }

    /// Entry and Lead own their strings independently of the response and each other.
    pub fn replace(self: *Details, gpa: std.mem.Allocator, next: Details) !bool {
        if (self.kind == next.kind and self.reported_idle == next.reported_idle and self.app_from_child == next.app_from_child and
            self.progress == next.progress and
            std.mem.eql(u8, self.app, next.app) and std.mem.eql(u8, self.title, next.title) and
            std.mem.eql(u8, self.summary, next.summary)) return false;
        const app = try gpa.dupe(u8, next.app);
        errdefer gpa.free(app);
        const title = try gpa.dupe(u8, next.title);
        errdefer gpa.free(title);
        const summary = try gpa.dupe(u8, next.summary);
        self.deinit(gpa);
        self.* = next;
        self.app = app;
        self.title = title;
        self.summary = summary;
        return true;
    }

    pub fn deinit(self: Details, gpa: std.mem.Allocator) void {
        gpa.free(self.app);
        gpa.free(self.title);
        gpa.free(self.summary);
    }
};

fn string(record: std.json.Value, key: []const u8) []const u8 {
    return model.str(model.get(record, key)) orelse "";
}

/// The server allows up to 255 (OSC 7501 rev 0.4); a share past 100 is a whole one.
fn percent(value: ?std.json.Value) ?u8 {
    const n = model.int(value) orelse return null;
    return if (n < 0) null else @intCast(@min(n, 100));
}

fn first(value: []const u8, fallback: []const u8) []const u8 {
    return if (value.len > 0) value else fallback;
}

test "agent identity uses a launcher name or installed package, never a version or conversation text" {
    var arena: std.heap.ArenaAllocator = .init(std.testing.allocator);
    defer arena.deinit();
    for ([_]struct { []const u8, ?[]const u8 }{
        .{ "{\"name\":\"2.1.329\",\"invoked_path\":\"/usr/bin/claude\"}", "claude" },
        .{ "{\"name\":\"2.1.329\",\"path\":\"/home/u/.local/share/claude/versions/2.1.329\"}", "claude" },
        .{ "{\"name\":\"node\",\"argv0\":\"/bin/codex\"}", "codex" },
        .{ "{\"name\":\"bun\",\"path\":\"/bin/omp\"}", "omp" },
        .{ "{\"name\":\"node\",\"argv0\":\"/lib/node_modules/@mariozechner/pi-coding-agent/dist/cli.js\"}", "pi" },
        .{ "{\"name\":\"pi\",\"path\":\"/bin/node\"}", "pi" },
        .{ "{\"name\":\"bash\",\"script\":\"/home/u/.local/bin/agy\"}", "antigravity" },
        .{ "{\"name\":\"agy\"}", "antigravity" },
        .{ "{\"name\":\"bash\",\"cwd\":\"/work/antigravity\"}", null },
        .{ "{\"name\":\"agent\",\"path\":\"/home/u/.local/share/cursor-agent/versions/v/agent\"}", "cursor" },
        .{ "{\"name\":\"agent\",\"path\":\"/usr/bin/agent\"}", null },
        .{ "{\"name\":\"node\",\"script\":\"/usr/lib/node_modules/@github/copilot/index.js\"}", "copilot" },
        .{ "{\"name\":\"kiro-cli-chat.exe\"}", "kiro" },
        // Gemini CLI runs under node, so only the script names it: a bin link or the package's entry.
        .{ "{\"name\":\"node\",\"path\":\"/bin/node\",\"argv0\":\"node\",\"script\":\"/usr/local/bin/gemini\"}", "gemini" },
        .{ "{\"name\":\"node\",\"argv0\":\"node\",\"script\":\"/lib/node_modules/@google/gemini-cli/bundle/gemini.js\"}", "gemini" },
        .{ "{\"name\":\"gemini-cli\",\"path\":\"/bin/node\"}", "gemini" },
        .{ "{\"name\":\"2.1.329\",\"path\":\"/bin/2.1.329\"}", null },
        .{ "{\"name\":\"node\",\"cwd\":\"/work/codex\",\"path\":\"/bin/node\"}", null },
        .{ "{\"name\":\"node\",\"argv0\":\"node\",\"script\":\"/work/gemini/index.js\"}", null },
        .{ "{\"name\":\"python3\",\"script\":\"/home/u/bin/pi.py\"}", null },
        // OpenCode is its own executable, which its npm package installs as bin/opencode.exe on every platform.
        .{ "{\"name\":\"opencode.exe\",\"argv0\":\"opencode\",\"invoked_path\":\"/home/u/lib/node_modules/.bin/opencode\",\"path\":\"/home/u/lib/node_modules/opencode-ai/bin/opencode.exe\"}", "opencode" },
        .{ "{\"name\":\"opencode.exe\",\"argv0\":\"oc\",\"path\":\"/home/u/lib/node_modules/opencode-ai/bin/opencode.exe\"}", "opencode" },
        .{ "{\"name\":\"node\",\"argv0\":\"node\",\"cwd\":\"/work/opencode\",\"script\":\"/work/opencode/index.js\"}", null },
    }) |case| {
        const proc = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(), case[0], .{});
        try std.testing.expectEqualStrings(case[1] orelse "", processAgent(proc) orelse "");
    }
}

test "the conversation title and the reason for attention can come from different records" {
    var arena: std.heap.ArenaAllocator = .init(std.testing.allocator);
    defer arena.deinit();
    const response = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(),
        \\{"records":[{"id":"worker","state":"blocked","kind":"question","effective_app":"pi","title":"Worker"},
        \\{"state":"idle","app":"pi","title":"Release review"}]}
    , .{});
    const details = Details.read(response, .blocked, null);
    try std.testing.expectEqualStrings("pi", details.app);
    try std.testing.expectEqualStrings("Release review", details.title);
    try std.testing.expectEqual(Kind.question, details.kind.?);
    try std.testing.expect(!details.reported_idle);
    try std.testing.expect(Details.read(response, .idle, null).reported_idle);
}

test "a working or blocked record's progress is a share of 100, and other states carry none" {
    var arena: std.heap.ArenaAllocator = .init(std.testing.allocator);
    defer arena.deinit();
    for ([_]struct { []const u8, model.Activity, ?u8 }{
        .{ "{\"records\":[{\"state\":\"working\",\"progress\":30}]}", .working, 30 },
        .{ "{\"records\":[{\"state\":\"blocked\",\"progress\":50}]}", .blocked, 50 },
        .{ "{\"records\":[{\"state\":\"working\",\"progress\":0}]}", .working, 0 },
        .{ "{\"records\":[{\"state\":\"working\",\"progress\":255}]}", .working, 100 },
        .{ "{\"records\":[{\"state\":\"working\",\"progress\":null}]}", .working, null },
        .{ "{\"records\":[{\"state\":\"working\"}]}", .working, null },
        .{ "{\"records\":[{\"state\":\"done\",\"progress\":80}]}", .done, null },
        // The record shown is the worst; a child at work does not lend its progress to a root that waits.
        .{ "{\"records\":[{\"state\":\"blocked\"},{\"id\":\"build\",\"state\":\"working\",\"progress\":40}]}", .blocked, null },
        .{ "{\"records\":[{\"state\":\"idle\"},{\"id\":\"build\",\"state\":\"working\",\"progress\":40}]}", .working, 40 },
    }) |case| {
        const response = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(), case[0], .{});
        try std.testing.expectEqual(case[2], Details.read(response, case[1], null).progress);
    }
}

test "a working root without progress lends the selection to a working child's progress, whichever reported first" {
    var arena: std.heap.ArenaAllocator = .init(std.testing.allocator);
    defer arena.deinit();
    const t1 = "2026-11-28T04:00:01Z";
    const t2 = "2026-11-28T04:00:02Z";
    // The core selects the record reported longest ago (its `since`). Whether that is the root or the child, the pie
    // shows the child's progress, so it does not come and go as each reports in turn.
    for ([_][2][]const u8{ .{ t1, t2 }, .{ t2, t1 } }) |times| {
        const text = try std.fmt.allocPrint(arena.allocator(),
            \\{{"records":[{{"state":"working","msg":"Thinking","updated_at":"{s}"}},{{"id":"build","state":"working","progress":40,"updated_at":"{s}"}}]}}
        , .{ times[0], times[1] });
        const response = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(), text, .{});
        const since = @min(model.parseRfc3339Ms(times[0]).?, model.parseRfc3339Ms(times[1]).?);
        try std.testing.expectEqual(@as(?u8, 40), Details.read(response, .working, since).progress);
    }
    // A child's own progress beats the root's when the child is the one selected.
    const both = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(),
        \\{"records":[{"state":"working","progress":10,"updated_at":"2026-11-28T04:00:02Z"},{"id":"build","state":"working","progress":40,"updated_at":"2026-11-28T04:00:01Z"}]}
    , .{});
    try std.testing.expectEqual(@as(?u8, 40), Details.read(both, .working, model.parseRfc3339Ms(t1).?).progress);
}

test "a new progress alone is a change" {
    const gpa = std.testing.allocator;
    var details: Details = .{};
    defer details.deinit(gpa);
    try std.testing.expect(try details.replace(gpa, .{ .progress = 30 }));
    try std.testing.expect(!try details.replace(gpa, .{ .progress = 30 }));
    try std.testing.expect(try details.replace(gpa, .{ .progress = 70 }));
    try std.testing.expect(try details.replace(gpa, .{}));
}

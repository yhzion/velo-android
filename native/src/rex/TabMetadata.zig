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

/// Resolve while the process response still holds its paths. Keep only a static ID.
/// A Node executable is the last resort when a loader or entry script names the tool.
/// The existing program() handles pnpm.cjs and the name published to the app.
pub fn processGlyph(proc: std.json.Value, program_name: []const u8) ?[]const u8 {
    var interpreter: ?[]const u8 = null;
    for ([_][]const u8{ string(proc, "invoked_path"), string(proc, "argv0"), program_name, string(proc, "path"), string(proc, "script") }) |path| {
        const glyph = @import("ProgramGlyph.zig").command(path) orelse continue;
        if (!std.mem.eql(u8, glyph, "node")) return glyph;
        interpreter = glyph;
    }
    return interpreter;
}

/// Whether a `com.superlogical.terminal.process` answer shows a shell at its own prompt, so that closing the
/// terminal ends no program (#1333). The program in front has to be a shell, and the terminal's own: the process the
/// terminal started (`child`), or the first shell under it, as under macOS's `login`. A script is a shell too, but one
/// under the shell it was typed in, or the command its terminal was started with. That one is told by its `argv0`: Rex
/// starts its own shells as login shells (`-zsh`). A shell started inside a shell reads as a script does, and an answer
/// that leaves out any of this is no prompt.
pub fn atPrompt(result: std.json.Value) bool {
    if (model.get(result, "last_exit")) |exited| if (exited != .null) return false;
    const child = model.int(model.get(model.get(result, "child") orelse .null, "pid")) orelse return false;
    const front = model.get(result, "foreground") orelse return false;
    if (!isShell(string(front, "name"))) return false;
    if (model.str(model.get(front, "argv0"))) |argv0| if (!std.mem.startsWith(u8, argv0, "-")) return false;
    if (model.int(model.get(front, "pid")) == child) return true;
    // Nearest first, ending with the child; left out when the way up to it is not known.
    const above = model.items(model.get(result, "ancestors"));
    for (above) |process| if (isShell(string(process, "name"))) return false;
    return above.len > 0 and model.int(model.get(above[above.len - 1], "pid")) == child;
}

/// `pwsh` is a shell to sit at, though an upload does not go to one (`ShellUpload.knownShell`).
fn isShell(name: []const u8) bool {
    var buf: [16]u8 = undefined;
    const file = std.mem.trimStart(u8, std.fs.path.basenameWindows(name), "-");
    if (file.len > buf.len) return false;
    const shell = std.ascii.lowerString(&buf, file);
    return std.mem.eql(u8, shell, "pwsh") or @import("ShellUpload.zig").knownShell(shell);
}

test "a shell at its own prompt is told from every program in front, a script too (#1333)" {
    var arena: std.heap.ArenaAllocator = .init(std.testing.allocator);
    defer arena.deinit();
    // The answers measured on Rex Server 1.0.1 and 1.1.0-preview.3, without their paths; `login` is the API page's.
    const zsh = "{\"pid\":10,\"name\":\"zsh\",\"argv0\":\"-zsh\"}";
    const login = "{\"pid\":9,\"name\":\"login\"}";
    const script = "{\"pid\":42,\"name\":\"bash\",\"argv0\":\"bash\"}";
    for ([_]struct { bool, []const u8 }{
        .{ true, "{\"last_exit\":null,\"child\":" ++ zsh ++ ",\"foreground\":" ++ zsh ++ "}" },
        // macOS starts the shell under `login`.
        .{ true, "{\"last_exit\":null,\"child\":" ++ login ++ ",\"foreground\":" ++ zsh ++ ",\"ancestors\":[" ++ login ++ "]}" },
        // An `argv0` that could not be read says nothing against the shell.
        .{ true, "{\"child\":{\"pid\":10,\"name\":\"zsh\"},\"foreground\":{\"pid\":10,\"name\":\"zsh\"}}" },
        .{ true, "{\"child\":{\"pid\":10,\"name\":\"-zsh\"},\"foreground\":{\"pid\":10,\"name\":\"-zsh\"}}" },
        .{ true, "{\"child\":{\"pid\":10,\"name\":\"/bin/BASH\"},\"foreground\":{\"pid\":10,\"name\":\"/bin/BASH\"}}" },
        .{ true, "{\"child\":{\"pid\":10,\"name\":\"pwsh\"},\"foreground\":{\"pid\":10,\"name\":\"pwsh\"}}" },

        // `bash deploy.sh` at the prompt, as `./deploy.sh` and a shell started in the shell; then under `login`, and
        // with no `argv0`.
        .{ false, "{\"child\":" ++ zsh ++ ",\"foreground\":" ++ script ++ ",\"ancestors\":[" ++ zsh ++ "]}" },
        .{ false, "{\"child\":" ++ login ++ ",\"foreground\":" ++ script ++ ",\"ancestors\":[" ++ zsh ++ "," ++ login ++ "]}" },
        .{ false, "{\"child\":{\"pid\":10,\"name\":\"zsh\"},\"foreground\":{\"pid\":42,\"name\":\"bash\"},\"ancestors\":[{\"pid\":10,\"name\":\"zsh\"}]}" },
        // `(sleep 60; true)`: a copy of the shell itself, with its `argv0`.
        .{ false, "{\"child\":" ++ zsh ++ ",\"foreground\":{\"pid\":42,\"name\":\"zsh\",\"argv0\":\"-zsh\"},\"ancestors\":[" ++ zsh ++ "]}" },
        // A terminal started with `sh -c 'sleep 60; true'`, as New Tab With a command does: its own child, and no login shell.
        .{ false, "{\"child\":{\"pid\":10,\"name\":\"dash\",\"argv0\":\"sh\"},\"foreground\":{\"pid\":10,\"name\":\"dash\",\"argv0\":\"sh\"}}" },
        .{ false, "{\"child\":" ++ zsh ++ ",\"foreground\":{\"pid\":42,\"name\":\"vim\",\"argv0\":\"vim\"},\"ancestors\":[" ++ zsh ++ "]}" },
        .{ false, "{\"child\":{\"pid\":10,\"name\":\"vim\"},\"foreground\":{\"pid\":10,\"name\":\"vim\"}}" },
        .{ false, "{\"child\":{\"pid\":10,\"name\":\"longer-than-any-shell\"},\"foreground\":{\"pid\":10,\"name\":\"longer-than-any-shell\"}}" },

        // Not known: no program in front, none at all, a shell that ended, one whose way up to the terminal's own
        // child is left out or leads elsewhere, one without a process ID.
        .{ false, "{\"last_exit\":null,\"child\":" ++ zsh ++ "}" },
        .{ false, "{\"last_exit\":null,\"child\":" ++ zsh ++ ",\"foreground\":null}" },
        .{ false, "{\"last_exit\":null,\"foreground\":" ++ zsh ++ "}" },
        .{ false, "{\"last_exit\":{\"exit_code\":0}}" },
        .{ false, "{\"last_exit\":{\"exit_code\":0},\"child\":" ++ zsh ++ ",\"foreground\":" ++ zsh ++ "}" },
        .{ false, "{\"child\":" ++ login ++ ",\"foreground\":" ++ zsh ++ "}" },
        .{ false, "{\"child\":" ++ login ++ ",\"foreground\":" ++ zsh ++ ",\"ancestors\":[{\"pid\":8,\"name\":\"login\"}]}" },
        .{ false, "{\"child\":{\"name\":\"zsh\"},\"foreground\":{\"name\":\"zsh\"}}" },
        .{ false, "null" },
    }) |case| {
        const result = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(), case[1], .{});
        std.testing.expectEqual(case[0], atPrompt(result)) catch |err| {
            std.debug.print("{s}\n", .{case[1]});
            return err;
        };
    }
}

test "glyph: process-only fields, entry scripts and display matches cannot confer agent identity" {
    var arena: std.heap.ArenaAllocator = .init(std.testing.allocator);
    defer arena.deinit();
    for ([_][2][]const u8{
        .{ "{\"name\":\"node\",\"script\":\"/tools/pnpm/bin/pnpm.cjs\"}", "pnpm" },
        .{ "{\"name\":\"NODE.EXE\",\"argv0\":\"node\",\"script\":\"C:\\\\apps\\\\copilot\\\\npm-loader.js\"}", "copilot" },
        .{ "{\"name\":\"nodejs\",\"script\":\"/srv/pi-coding-agent/dist/cli.js\"}", "pi" },
        .{ "{\"invoked_path\":\"/usr/bin/node\",\"script\":\"/home/pi-coding-agent/dist/bundle/cli.js\"}", "pi" },
        .{ "{\"name\":\"node\",\"script\":\"/work/notcopilot/npm-loader.js\"}", "node" },
        .{ "{\"name\":\"node\",\"script\":\"/work/server.js\",\"argv\":[\"codex\"]}", "node" },
        .{ "{\"path\":\"/apps/Delta.app/Contents/MacOS/delta\",\"name\":\"delta\"}", "zed-delta" },
        .{ "{\"argv0\":\"-zsh\"}", "zsh" },
        .{ "{\"invoked_path\":\"C:\\\\apps\\\\nvim.exe\",\"name\":\"wrapper\"}", "neovim" },
        .{ "{\"name\":\"agent\"}", "cursor" },
    }) |case| {
        const p = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(), case[0], .{});
        try std.testing.expectEqualStrings(case[1], processGlyph(p, program(p)).?);
        try std.testing.expect(processAgent(p) == null);
    }
    const other = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(),
        \\{"name":"unknown","invoked_path":false,"script":5,"args":["nvim"],"command":"codex","title":"git"}
    , .{});
    try std.testing.expect(processGlyph(other, program(other)) == null);
}

/// Display metadata only. The server chooses the candidate and separately decides whether
/// it trusts it for automatic resume. Never read command, reported_command, env or paths.
pub const ResumeRecord = struct {
    program: []const u8 = "",
    eligible: bool = false,

    /// Borrows only the chosen record's program name. An older result without trust
    /// evidence can name a candidate, but cannot establish eligibility.
    pub fn read(result: std.json.Value) ResumeRecord {
        var chosen: ?std.json.Value = null;
        for (model.items(model.get(result, "records"))) |record| {
            if (model.boolean(model.get(record, "chosen")) != true) continue;
            if (chosen != null) return .{}; // ambiguous selection
            chosen = record;
        }
        const record = chosen orelse return .{};
        const name = string(record, "program");
        if (std.mem.trim(u8, name, " \t\r\n").len == 0) return .{};
        return .{
            .program = name,
            .eligible = model.boolean(model.get(record, "trusted")) == true and model.get(record, "untrusted_reason") == null,
        };
    }
};

test "a resume record is named by the program it marks as chosen, and only by that" {
    var arena: std.heap.ArenaAllocator = .init(std.testing.allocator);
    defer arena.deinit();
    // The shape measured on Rex Server 1.0.2-preview.2.
    const chosen_second = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(),
        \\{"records":[{"owner":{"pid":3497780,"name":"bash"},"program":"htop","reported_at":"2026-12-08T11:56:42Z"},
        \\{"owner":{"pid":3497781,"name":"bash"},"program":"claude","cwd":"/tmp/800-resume","reported_at":"2026-12-08T11:56:43Z",
        \\ "chosen":true,"untrusted_reason":"no_rule","command":["claude","--resume","demo-session"]}]}
    , .{});
    try std.testing.expectEqualStrings("claude", ResumeRecord.read(chosen_second).program);
    try std.testing.expect(!ResumeRecord.read(chosen_second).eligible);
    for ([_][2][]const u8{
        .{ "{\"records\":[{\"program\":\"a\",\"chosen\":false},{\"program\":\"b\"}]}", "" },
        .{ "{\"records\":[{\"owner\":{\"pid\":1,\"name\":\"zsh\"},\"program\":\"vim\",\"reported_at\":\"2026-12-08T11:56:43Z\"}]}", "" },
        .{ "{\"records\":[{\"program\":\"a\"},{\"program\":\"b\",\"chosen\":true}]}", "b" },
        .{ "{\"records\":[{\"program\":\"a\",\"trusted\":true}]}", "" },
        .{ "{\"records\":[{\"program\":\"a\",\"chosen\":true,\"trusted\":false}]}", "a" },
        .{ "{\"records\":[{\"program\":\"a\",\"chosen\":true,\"trusted\":\"true\"}]}", "a" },
        .{ "{\"records\":[{\"program\":\"a\",\"chosen\":true,\"trusted\":true,\"untrusted_reason\":\"unknown\"}]}", "a" },
        .{ "{\"records\":[{\"chosen\":true,\"trusted\":true,\"command\":[\"hidden\"]}]}", "" },
        .{ "{\"records\":[{\"chosen\":true,\"trusted\":true,\"program\":\"  \"}]}", "" },
        .{ "{\"records\":[{\"program\":\"a\",\"chosen\":true,\"trusted\":true},{\"program\":\"b\",\"chosen\":true}]}", "" },
        .{ "{\"records\":[]}", "" },
        .{ "{}", "" },
        .{ "null", "" },
        .{ "{\"records\":\"none\"}", "" },
        .{ "{\"records\":[{\"owner\":{\"pid\":1,\"name\":\"zsh\"},\"reported_at\":\"2026-12-08T11:56:43Z\",\"command\":[\"ls\"]}]}", "" },
    }) |case| {
        const result = try std.json.parseFromSliceLeaky(std.json.Value, arena.allocator(), case[0], .{});
        try std.testing.expectEqualStrings(case[1], ResumeRecord.read(result).program);
        try std.testing.expect(!ResumeRecord.read(result).eligible);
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
